package com.tt66yy.reader.data.repository

import com.tt66yy.reader.data.local.AuthSessionState
import com.tt66yy.reader.data.local.CacheCleanSummary
import com.tt66yy.reader.data.local.CacheDashboardStats
import com.tt66yy.reader.data.local.CacheMaintenanceManager
import com.tt66yy.reader.data.local.CachePolicyConfig
import com.tt66yy.reader.data.local.ImageSaver
import com.tt66yy.reader.data.local.SettingsPreferences
import com.tt66yy.reader.data.local.ThumbnailStore
import com.tt66yy.reader.data.local.WebDavConfig
import com.tt66yy.reader.data.model.AuthorSearchResult
import com.tt66yy.reader.data.model.BoardPageResult
import com.tt66yy.reader.data.model.BoardTodayCount
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.BtResourceItem
import com.tt66yy.reader.data.model.DomainPingResult
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.MirrorDiscoveryResult
import com.tt66yy.reader.data.model.SearchResult
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.network.BtDownloadResult
import com.tt66yy.reader.data.network.BtDownloadStage
import com.tt66yy.reader.data.network.BtTorrentDownloader
import com.tt66yy.reader.data.network.CaptchaFetchResult
import com.tt66yy.reader.data.network.DomainManager
import com.tt66yy.reader.data.network.LoginProbeResult
import com.tt66yy.reader.data.network.LoginSubmitResult
import com.tt66yy.reader.data.network.LoginVerifyResult
import com.tt66yy.reader.data.network.T66yAuthClient
import com.tt66yy.reader.data.network.T66yHttpClient
import com.tt66yy.reader.data.parser.BoardParser
import com.tt66yy.reader.data.parser.MirrorDiscoveryParser
import com.tt66yy.reader.data.parser.SearchParser
import com.tt66yy.reader.data.parser.ThreadDetailParser
import com.tt66yy.reader.data.webdav.WebDavClient
import com.tt66yy.reader.data.webdav.WebDavTestResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 统一数据仓库（终版整合）：
 * - 全动态两跳镜像管理（抓新覆盖替换 + 并发测速自动切入最快镜像 + 冷启动/故障转移静默刷新）；
 * - 版块列表 SWR 内存缓存 + 当前版块独占视口追随预览预取；
 * - 三模态帖子详情解析与 >= 20,000 字完整楼层无缝切片续载；
 * - 原生草榴登录态持久化与真实单版块搜索；
 * - BT 三步穿透取种 + 飞牛 WebDAV 归档 + 本地 Download 回退；
 * - 看图单图保存（优先复用 Coil 3 磁盘缓存）+ 1GB 留新清旧缓存统计与清理。
 */
class T66yRepository(
    private val domainManager: DomainManager,
    private val httpClient: T66yHttpClient,
    private val mirrorDiscoveryParser: MirrorDiscoveryParser,
    private val boardParser: BoardParser,
    private val threadDetailParser: ThreadDetailParser,
    private val searchParser: SearchParser,
    private val previewPrefetchManager: PreviewPrefetchManager,
    val thumbnailStore: ThumbnailStore,
    private val authClient: T66yAuthClient,
    private val webDavClient: WebDavClient,
    private val btTorrentDownloader: BtTorrentDownloader,
    private val imageSaver: ImageSaver,
    private val settingsPreferences: SettingsPreferences,
    private val cacheMaintenanceManager: CacheMaintenanceManager,
) {
    private data class CachedBoardPage(
        val result: BoardPageResult,
        val cachedAtMs: Long,
    )

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mirrorRefreshMutex = Mutex()
    private val lastFailoverRefreshAttemptMs = AtomicLong(0L)
    private val boardPageCache = ConcurrentHashMap<String, CachedBoardPage>()

    val domainState: StateFlow<DomainState> = domainManager.domainState
    val customUserAgent: StateFlow<String> = domainManager.customUserAgent
    val effectiveUserAgent: String
        get() = domainManager.effectiveUserAgent
    val inFlightPreviewTids: StateFlow<Set<String>> = previewPrefetchManager.inFlightTidsFlow
    val authSessionFlow: Flow<AuthSessionState> = settingsPreferences.authSessionFlow
    val webDavConfigFlow: Flow<WebDavConfig> = settingsPreferences.webDavConfigFlow
    val cachePolicyFlow: Flow<CachePolicyConfig> = settingsPreferences.cachePolicyFlow

    init {
        httpClient.onFailoverTriggered = {
            triggerBackgroundMirrorRefreshDebounced()
        }
    }

    suspend fun switchDomain(rawUrl: String): String {
        val switched = domainManager.switchBaseUrl(rawUrl)
        boardPageCache.clear()
        return switched
    }

    suspend fun addCustomDomain(rawUrl: String): String? {
        val added = domainManager.addCustomDomain(rawUrl)
        if (added != null) {
            boardPageCache.clear()
        }
        return added
    }

    suspend fun pingCurrentDomain(): DomainPingResult =
        httpClient.pingDomain(domainManager.currentBaseUrl)

    suspend fun pingDomain(baseUrl: String): DomainPingResult =
        httpClient.pingDomain(baseUrl)

    /**
     * 执行两跳动态抓镜像 -> 覆盖替换旧池 -> 并发测速并自动切换至延迟最低的可用镜像。
     */
    suspend fun discoverAndSaveMirrors(): MirrorDiscoveryResult {
        if (!mirrorRefreshMutex.tryLock()) {
            return MirrorDiscoveryResult(
                discoveredDomains = domainManager.domainState.value.discoveredMirrors,
                sourceUrl = domainManager.currentBaseUrl,
                hopSummary = "镜像刷新正在进行中…",
                updatedHint = null,
            )
        }
        return try {
            val result = mirrorDiscoveryParser.discoverMirrors()
            if (result.discoveredDomains.isNotEmpty()) {
                val fastestMirror = pickFastestReachableMirror(result.discoveredDomains)
                val targetActive = fastestMirror ?: result.discoveredDomains.first()
                domainManager.replaceDiscoveredMirrors(
                    mirrors = result.discoveredDomains,
                    newActiveBaseUrl = targetActive,
                )
                boardPageCache.clear()
            }
            result
        } finally {
            mirrorRefreshMutex.unlock()
        }
    }

    /**
     * App 冷启动静默刷新：若动态镜像池为空或距离上次刷新超过 12 小时，后台抓新并切换最快镜像。
     */
    suspend fun autoRefreshMirrorsIfNeeded() {
        if (domainManager.shouldAutoRefreshMirrors()) {
            discoverAndSaveMirrors()
        }
    }

    private fun triggerBackgroundMirrorRefreshDebounced() {
        val now = System.currentTimeMillis()
        val prev = lastFailoverRefreshAttemptMs.get()
        if (now - prev < FAILOVER_REFRESH_DEBOUNCE_MS) return
        if (lastFailoverRefreshAttemptMs.compareAndSet(prev, now)) {
            backgroundScope.launch {
                runCatching { discoverAndSaveMirrors() }
            }
        }
    }

    private suspend fun pickFastestReachableMirror(mirrors: List<String>): String? = coroutineScope {
        if (mirrors.isEmpty()) return@coroutineScope null
        val results = mirrors.map { mirror ->
            async(Dispatchers.IO) {
                runCatching { httpClient.pingDomain(mirror) }.getOrNull()
            }
        }.awaitAll().filterNotNull()

        results
            .filter { it.reachable }
            .minByOrNull { it.durationMs }
            ?.baseUrl
    }

    // ==================== 版块列表与视口预取 ====================

    fun getCachedBoardPage(board: BoardType, page: Int = 1): BoardPageResult? {
        val key = buildBoardCacheKey(domainManager.currentBaseUrl, board.fid, page)
        val cached = boardPageCache[key] ?: return null
        val isFresh = (System.currentTimeMillis() - cached.cachedAtMs) <= BOARD_CACHE_TTL_MS
        return if (isFresh) cached.result else {
            boardPageCache.remove(key)
            null
        }
    }

    suspend fun fetchBoardPage(
        board: BoardType,
        page: Int = 1,
        forceRefresh: Boolean = false,
    ): BoardPageResult {
        domainManager.awaitInitialized()
        if (!forceRefresh) {
            getCachedBoardPage(board, page)?.let { return it }
        }
        val fresh = boardParser.fetchBoardPage(board = board, page = page)
        if (fresh.threads.isNotEmpty()) {
            val effectiveBase = domainManager.currentBaseUrl
            val key = buildBoardCacheKey(effectiveBase, board.fid, page)
            boardPageCache[key] = CachedBoardPage(
                result = fresh,
                cachedAtMs = System.currentTimeMillis(),
            )
        }
        return fresh
    }

    suspend fun fetchBoardTodayCounts(): List<BoardTodayCount> =
        boardParser.fetchBoardTodayCounts()

    fun observePreviews(tids: List<String>): Flow<Map<String, ThreadPreview>> =
        previewPrefetchManager.observePreviews(tids)

    fun observeAvailableThumbnailTids(tids: List<String>): Flow<Set<String>> =
        previewPrefetchManager.observeAvailableThumbnailTids(tids)

    fun startBoardPrefetchSession(fid: Int, page: Int, threads: List<ThreadSummary>) {
        previewPrefetchManager.startBoardSession(fid, page, threads)
    }

    fun onBoardViewportChanged(
        fid: Int,
        page: Int,
        firstVisibleIndex: Int,
        lastVisibleIndex: Int,
        threads: List<ThreadSummary>,
    ) {
        previewPrefetchManager.onViewportChanged(fid, page, firstVisibleIndex, lastVisibleIndex, threads)
    }

    fun cancelPreviewPrefetch() {
        previewPrefetchManager.cancelPending()
    }

    // ==================== 三模态详情与无缝切片 ====================

    suspend fun fetchThreadDetail(thread: ThreadSummary): ThreadDetail {
        val cachedUid = previewPrefetchManager.getCachedAuthorUid(thread.tid)
        return threadDetailParser.fetchThreadDetail(
            tid = thread.tid,
            fid = thread.fid,
            relativeUrl = thread.relativeUrl,
            fallbackTitle = thread.title,
            fallbackAuthor = thread.author,
            fallbackReplyCount = thread.replyCount,
            cachedAuthorUid = cachedUid,
        )
    }

    suspend fun loadNextAuthorChunk(detail: ThreadDetail): ThreadDetail =
        threadDetailParser.loadNextAuthorChunk(detail = detail)

    suspend fun searchInBoard(
        fid: Int,
        keyword: String,
        page: Int = 1,
        sid: String? = null,
    ): SearchResult = searchParser.searchInBoard(
        fid = fid,
        keyword = keyword,
        page = page,
        sid = sid,
    )

    suspend fun searchByAuthor(
        author: String,
        page: Int = 1,
        sid: String? = null,
        nextPageUrl: String? = null,
    ): AuthorSearchResult = searchParser.searchByAuthor(
        author = author,
        page = page,
        sid = sid,
        nextPageUrl = nextPageUrl,
    )

    // ==================== 单图保存与 BT 一键取种 ====================

    suspend fun saveImageToGallery(
        imageUrl: String,
        threadTitle: String,
        imageIndex: Int,
    ): Result<String> = imageSaver.saveImageToGallery(
        imageUrl = imageUrl,
        threadTitle = threadTitle,
        imageIndex = imageIndex,
    )

    suspend fun downloadBtTorrent(
        item: BtResourceItem,
        onStageChange: (BtDownloadStage) -> Unit,
    ): BtDownloadResult = btTorrentDownloader.downloadAndDeliver(
        item = item,
        onStageChange = onStageChange,
    )

    // ==================== 原生登录态与飞牛 WebDAV ====================

    suspend fun probeLoginPage(): LoginProbeResult = authClient.probeLoginPage()

    suspend fun refreshLoginCaptcha(): CaptchaFetchResult = authClient.fetchCaptchaImage()

    suspend fun loginT66y(
        username: String,
        password: String,
        question: String = "0",
        answer: String = "",
        gdcode: String = "",
    ): LoginSubmitResult = authClient.login(
        username = username,
        password = password,
        question = question,
        answer = answer,
        gdcode = gdcode,
    )

    suspend fun logoutT66y() {
        authClient.logout()
    }

    suspend fun importCookieLogin(rawCookie: String): LoginSubmitResult =
        authClient.importCookieLogin(rawCookie)

    suspend fun setCustomUserAgent(rawUa: String): String =
        domainManager.setCustomUserAgent(rawUa)

    suspend fun verifyLoginStatus(baseUrl: String = domainManager.currentBaseUrl): LoginVerifyResult =
        authClient.verifyLoginStatus(baseUrl)

    suspend fun saveAndTestWebDav(config: WebDavConfig): WebDavTestResult {
        settingsPreferences.saveWebDavConfig(config)
        return webDavClient.testConnection(config)
    }

    // ==================== 1GB 留新清旧缓存维护 ====================

    suspend fun collectCacheStats(incompleteCountInCurrentList: Int): CacheDashboardStats =
        cacheMaintenanceManager.collectStats(incompleteCountInCurrentList)

    suspend fun setCacheRetentionDays(days: Int) {
        settingsPreferences.setCacheRetentionDays(days)
    }

    suspend fun setImageCacheMaxMb(maxMb: Int) {
        settingsPreferences.setImageCacheMaxMb(maxMb)
    }

    suspend fun cleanExpiredCacheOnly(): CacheCleanSummary =
        cacheMaintenanceManager.runRetentionAndCapMaintenance()

    suspend fun clearAllCaches(): CacheCleanSummary {
        previewPrefetchManager.cancelPending()
        boardPageCache.clear()
        return cacheMaintenanceManager.clearAllCaches()
    }

    private fun buildBoardCacheKey(baseUrl: String, fid: Int, page: Int): String =
        "${baseUrl.trimEnd('/').lowercase()}|$fid|$page"

    companion object {
        private const val BOARD_CACHE_TTL_MS = 5L * 60L * 1000L
        private const val FAILOVER_REFRESH_DEBOUNCE_MS = 5L * 60L * 1000L
    }
}
