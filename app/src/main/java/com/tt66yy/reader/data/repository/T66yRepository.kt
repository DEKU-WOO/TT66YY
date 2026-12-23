package com.tt66yy.reader.data.repository

import android.content.Context
import android.os.SystemClock
import com.tt66yy.reader.data.local.AuthSessionState
import com.tt66yy.reader.data.local.CacheCleanSummary
import com.tt66yy.reader.data.local.CacheDashboardStats
import com.tt66yy.reader.data.local.CacheMaintenanceManager
import com.tt66yy.reader.data.local.CachePolicyConfig
import com.tt66yy.reader.data.local.HistoryDao
import com.tt66yy.reader.data.local.HistoryDateCount
import com.tt66yy.reader.data.local.HistoryEntity
import com.tt66yy.reader.data.local.ImageSaver
import com.tt66yy.reader.data.local.ReaderTextCacheDao
import com.tt66yy.reader.data.local.ReaderTextCacheEntity
import com.tt66yy.reader.data.local.SettingsPreferences
import com.tt66yy.reader.data.local.ThumbnailStore
import com.tt66yy.reader.data.local.WebDavConfig
import com.tt66yy.reader.data.model.AuthorSearchResult
import com.tt66yy.reader.data.model.BoardPageResult
import com.tt66yy.reader.data.model.BoardTodayCount
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.BtResourceItem
import com.tt66yy.reader.data.model.DetailMode
import com.tt66yy.reader.data.model.DomainPingResult
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.HashSearchResult
import com.tt66yy.reader.data.model.MirrorDiscoveryResult
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.model.SearchResult
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
import com.tt66yy.reader.data.parser.HashSearchParser
import com.tt66yy.reader.data.parser.MirrorDiscoveryParser
import com.tt66yy.reader.data.parser.SearchParser
import com.tt66yy.reader.data.parser.ThreadDetailParser
import com.tt66yy.reader.data.update.AppUpdateManager
import com.tt66yy.reader.data.update.DownloadProgress
import com.tt66yy.reader.data.update.InstallLaunchResult
import com.tt66yy.reader.data.update.ReleaseInfo
import com.tt66yy.reader.data.update.UpdateCheckResult
import com.tt66yy.reader.data.update.UpdateConfig
import com.tt66yy.reader.data.update.UpdateMirrorOption
import com.tt66yy.reader.data.webdav.WebDavClient
import com.tt66yy.reader.data.webdav.WebDavTestResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val hashSearchParser: HashSearchParser,
    private val previewPrefetchManager: PreviewPrefetchManager,
    val thumbnailStore: ThumbnailStore,
    private val historyDao: HistoryDao,
    private val readerTextCacheDao: ReaderTextCacheDao,
    private val json: Json,
    private val authClient: T66yAuthClient,
    private val webDavClient: WebDavClient,
    private val btTorrentDownloader: BtTorrentDownloader,
    private val imageSaver: ImageSaver,
    private val settingsPreferences: SettingsPreferences,
    private val cacheMaintenanceManager: CacheMaintenanceManager,
    private val appUpdateManager: AppUpdateManager,
) {
    private data class CachedBoardPage(
        val result: BoardPageResult,
        val cachedAtMs: Long,
    )

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mirrorRefreshMutex = Mutex()
    private val searchThrottleMutex = Mutex()
    private val lastSearchRequestAtMs = AtomicLong(0L)
    private val lastFailoverRefreshAttemptMs = AtomicLong(0L)
    private val boardPageCache = ConcurrentHashMap<String, CachedBoardPage>()
    /** 近期纯文阅读会话内存缓存（保留页内 pendingAuthorFloors 惰性队列，最多 5 篇） */
    private val textSessionLock = Any()
    private val textSessionCache = object : LinkedHashMap<String, ThreadDetail>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ThreadDetail>?): Boolean =
            size > MAX_TEXT_SESSION_CACHE_ENTRIES
    }

    val domainState: StateFlow<DomainState> = domainManager.domainState
    val customUserAgent: StateFlow<String> = domainManager.customUserAgent
    val effectiveUserAgent: String
        get() = domainManager.effectiveUserAgent
    val inFlightPreviewTids: StateFlow<Set<String>> = previewPrefetchManager.inFlightTidsFlow
    val authSessionFlow: Flow<AuthSessionState> = settingsPreferences.authSessionFlow
    val webDavConfigFlow: Flow<WebDavConfig> = settingsPreferences.webDavConfigFlow
    val cachePolicyFlow: Flow<CachePolicyConfig> = settingsPreferences.cachePolicyFlow
    val updateConfigFlow: Flow<UpdateConfig> = settingsPreferences.updateConfigFlow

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

    suspend fun pingCurrentDomain(): DomainPingResult {
        val res = httpClient.pingDomain(domainManager.currentBaseUrl)
        if (!res.isValidForumPage &&
            !res.baseUrl.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true)
        ) {
            val isCustom = domainManager.domainState.value.customDomains.any {
                it.equals(res.baseUrl, ignoreCase = true)
            }
            if (!isCustom) {
                domainManager.recordPublishPageHostsAndPurge(listOf(res.baseUrl))
                boardPageCache.clear()
            }
        }
        return res
    }

    suspend fun pingDomain(baseUrl: String): DomainPingResult =
        httpClient.pingDomain(baseUrl)

    /**
     * 执行三跳动态抓镜像 -> 动态剔除发布页/跳转页脏域名 -> 并发测速并自动切换至延迟最低的真实论坛镜像。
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
            if (result.encounteredPublishHosts.isNotEmpty()) {
                domainManager.recordPublishPageHostsAndPurge(result.encounteredPublishHosts)
            }
            if (result.discoveredDomains.isNotEmpty()) {
                val pingResults = pingMirrorsConcurrently(result.discoveredDomains)
                val invalidRedirectDomains = pingResults
                    .filter { !it.isValidForumPage }
                    .map { it.baseUrl }
                if (invalidRedirectDomains.isNotEmpty()) {
                    domainManager.recordPublishPageHostsAndPurge(invalidRedirectDomains)
                }

                val invalidSet = invalidRedirectDomains.map { it.lowercase() }.toSet()
                val cleanMirrors = result.discoveredDomains.filterNot { it.lowercase() in invalidSet }
                if (cleanMirrors.isEmpty()) {
                    return result.copy(
                        discoveredDomains = emptyList(),
                        hopSummary = "镜像抓取失败：候选域名均为非论坛跳转页，已自动拦截剔除",
                        errorMessage = "候选域名均为非论坛跳转页，未写入本地镜像池",
                    )
                }

                val fastestMirror = pingResults
                    .filter { it.reachable && it.isValidForumPage && it.baseUrl.lowercase() !in invalidSet }
                    .minByOrNull { it.durationMs }
                    ?.baseUrl
                val targetActive = fastestMirror ?: cleanMirrors.first()
                domainManager.replaceDiscoveredMirrors(
                    mirrors = cleanMirrors,
                    newActiveBaseUrl = targetActive,
                )
                boardPageCache.clear()
                val updatedSummary = if (invalidRedirectDomains.isNotEmpty() && !result.hopSummary.isNullOrBlank()) {
                    "${result.hopSummary}，已剔除 ${invalidRedirectDomains.size} 个非论坛跳转页"
                } else {
                    result.hopSummary
                }
                return result.copy(
                    discoveredDomains = cleanMirrors,
                    hopSummary = updatedSummary,
                )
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

    private suspend fun pingMirrorsConcurrently(mirrors: List<String>): List<DomainPingResult> = coroutineScope {
        if (mirrors.isEmpty()) return@coroutineScope emptyList()
        mirrors.map { mirror ->
            async(Dispatchers.IO) {
                runCatching { httpClient.pingDomain(mirror) }.getOrNull()
            }
        }.awaitAll().filterNotNull()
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

    // ==================== 三模态详情与 10k 完整楼层分批续载 ====================

    suspend fun fetchThreadDetail(thread: ThreadSummary): ThreadDetail {
        val cachedUid = previewPrefetchManager.getCachedAuthorUid(thread.tid)
        val detail = threadDetailParser.fetchThreadDetail(
            tid = thread.tid,
            fid = thread.fid,
            relativeUrl = thread.relativeUrl,
            fallbackTitle = thread.title,
            fallbackAuthor = thread.author,
            fallbackReplyCount = thread.replyCount,
            cachedAuthorUid = cachedUid,
        )
        if (detail.detailMode == DetailMode.TEXT_READER && detail.paragraphs.isNotEmpty()) {
            putTextSessionCache(detail)
        }
        return detail
    }

    suspend fun loadNextTextBatch(
        detail: ThreadDetail,
        maxNetworkPagesPerBatch: Int = ThreadDetailParser.DEFAULT_BATCH_PAGES,
    ): ThreadDetail {
        val updated = threadDetailParser.loadNextTextBatch(
            detail = detail,
            maxNetworkPagesPerBatch = maxNetworkPagesPerBatch,
        )
        if (updated.detailMode == DetailMode.TEXT_READER && updated.paragraphs.isNotEmpty()) {
            putTextSessionCache(updated)
        }
        return updated
    }

    private fun putTextSessionCache(detail: ThreadDetail) {
        synchronized(textSessionLock) {
            textSessionCache[detail.tid] = detail
        }
    }

    private fun getTextSessionCache(tid: String): ThreadDetail? = synchronized(textSessionLock) {
        textSessionCache[tid]
    }

    private fun removeTextSessionCache(tid: String) {
        synchronized(textSessionLock) {
            textSessionCache.remove(tid)
        }
    }

    private fun clearTextSessionCache() {
        synchronized(textSessionLock) {
            textSessionCache.clear()
        }
    }

    suspend fun searchInBoard(
        fid: Int,
        keyword: String,
        page: Int = 1,
        sid: String? = null,
    ): SearchResult = withSearchThrottle {
        searchParser.searchInBoard(
            fid = fid,
            keyword = keyword,
            page = page,
            sid = sid,
        )
    }

    suspend fun searchByAuthor(
        author: String,
        page: Int = 1,
        sid: String? = null,
        nextPageUrl: String? = null,
    ): AuthorSearchResult = withSearchThrottle {
        searchParser.searchByAuthor(
            author = author,
            page = page,
            sid = sid,
            nextPageUrl = nextPageUrl,
        )
    }

    /**
     * 静默预热 `search.php?action=hash` 表单元数据（已按 activeBaseUrl 缓存则零网络开销）。
     */
    suspend fun warmupHashSearchForm() {
        if (hashSearchParser.getCachedSchemaForCurrentBase() != null) return
        withSearchThrottle {
            if (hashSearchParser.getCachedSchemaForCurrentBase() == null) {
                hashSearchParser.fetchAndCacheFormSchema()
            }
        }
    }

    /**
     * 番号搜索（`search.php?action=hash`）：
     * - 若当前域名尚未缓存表单元数据，先走全局 `search.php` 节流锁探测一次；
     * - 若探测页已返回站点限制提示（如未登录/频次警告），直接透传不再盲发提交；
     * - 否则再走全局节流锁提交搜索请求并解析结果。
     */
    suspend fun searchByHash(keyword: String): HashSearchResult {
        val trimmed = keyword.trim()
        if (trimmed.isBlank()) {
            return HashSearchResult(items = emptyList(), siteNotice = "请输入番号关键词")
        }
        if (hashSearchParser.getCachedSchemaForCurrentBase() == null) {
            val formFetch = withSearchThrottle {
                if (hashSearchParser.getCachedSchemaForCurrentBase() == null) {
                    hashSearchParser.fetchAndCacheFormSchema()
                } else {
                    HashSearchParser.FormSchemaFetchResult(
                        schema = hashSearchParser.getCachedSchemaForCurrentBase(),
                    )
                }
            }
            if (formFetch.schema == null) {
                return HashSearchResult(
                    items = emptyList(),
                    siteNotice = formFetch.siteNotice ?: "无法加载番号搜索表单",
                    diagnostic = formFetch.diagnostic,
                )
            }
        }
        return withSearchThrottle {
            hashSearchParser.submitHashSearch(trimmed)
        }
    }

    /**
     * 全局 search.php 节流保护：任何入口（版内搜索、楼主发帖、翻页）发往 search.php 前，
     * 若距离上次 search.php 请求不足 2100ms，自动 delay 补足冷却时间，杜绝 Reflesh too fast。
     */
    private suspend fun <T> withSearchThrottle(block: suspend () -> T): T =
        searchThrottleMutex.withLock {
            val prevAt = lastSearchRequestAtMs.get()
            if (prevAt > 0L) {
                val elapsed = SystemClock.elapsedRealtime() - prevAt
                val remain = SEARCH_MIN_INTERVAL_MS - elapsed
                if (remain > 0L) {
                    delay(remain)
                }
            }
            lastSearchRequestAtMs.set(SystemClock.elapsedRealtime())
            try {
                block()
            } finally {
                lastSearchRequestAtMs.set(SystemClock.elapsedRealtime())
            }
        }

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

    // ==================== 浏览历史、阅读进度与近期长文缓存 ====================

    fun observeHistory(fid: Int?, visitDate: String?): Flow<List<HistoryEntity>> =
        historyDao.observeHistory(fid = fid, visitDate = visitDate)

    fun observeAvailableHistoryDates(): Flow<List<HistoryDateCount>> =
        historyDao.observeAvailableDates()

    fun observeIsBookmarked(tid: String): Flow<Boolean> =
        historyDao.observeIsBookmarked(tid).map { it == true }

    fun observeBookmarkedTids(): Flow<Set<String>> =
        historyDao.observeBookmarkedTids().map { it.toSet() }

    suspend fun getHistoryByTid(tid: String): HistoryEntity? = withContext(Dispatchers.IO) {
        historyDao.getByTid(tid)
    }

    /**
     * 写入或刷新浏览历史（严格保留该 tid 已有的阅读进度与书签状态，绝不覆盖重置）。
     */
    suspend fun recordBrowsingHistory(
        thread: ThreadSummary,
        preview: ThreadPreview? = null,
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val visitDate = formatVisitDate(now)
        val existing = historyDao.getByTid(thread.tid)
        val resolvedThumb = preview?.previewImages?.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: existing?.thumbnailUrl
        val resolvedSummary = preview?.textSummary?.takeIf { it.isNotBlank() }
            ?: existing?.summarySnippet
        val resolvedUrl = thread.relativeUrl.takeIf { it.isNotBlank() }
            ?: existing?.threadUrl
            ?: "read.php?tid=${thread.tid}"

        historyDao.upsert(
            HistoryEntity(
                tid = thread.tid,
                fid = thread.fid,
                title = thread.title.ifBlank { existing?.title ?: "未命名帖子" },
                author = thread.author.ifBlank { existing?.author.orEmpty() },
                threadUrl = resolvedUrl,
                thumbnailUrl = resolvedThumb,
                summarySnippet = resolvedSummary,
                visitedAt = now,
                visitDate = visitDate,
                readProgressPercent = existing?.readProgressPercent,
                savedChunkIndex = existing?.savedChunkIndex,
                savedScrollOffset = existing?.savedScrollOffset,
                savedLoadedPages = existing?.savedLoadedPages,
                isBookmarked = existing?.isBookmarked ?: false,
            ),
        )
    }

    /**
     * 切换帖子书签状态：
     * - 若该 tid 已存在于历史记录，直接更新 isBookmarked；
     * - 若尚未写入历史记录且目标是加入书签，先补写基础历史快照并置 isBookmarked = true；
     * - 返回最新书签状态。
     */
    suspend fun toggleBookmark(
        tid: String,
        isBookmarked: Boolean,
        fallbackThread: ThreadSummary? = null,
        fallbackDetail: ThreadDetail? = null,
        fallbackPreview: ThreadPreview? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val existing = historyDao.getByTid(tid)
        if (existing != null) {
            historyDao.updateBookmark(tid = tid, isBookmarked = isBookmarked)
            return@withContext isBookmarked
        }
        if (isBookmarked && fallbackThread != null) {
            val now = System.currentTimeMillis()
            val visitDate = formatVisitDate(now)
            val resolvedThumb = fallbackPreview?.previewImages?.firstOrNull()?.takeIf { it.isNotBlank() }
            val resolvedSummary = fallbackPreview?.textSummary?.takeIf { it.isNotBlank() }
                ?: fallbackDetail?.stitchedText?.take(120)?.takeIf { it.isNotBlank() }
            val resolvedUrl = fallbackThread.relativeUrl.takeIf { it.isNotBlank() }
                ?: "read.php?tid=$tid"
            historyDao.upsert(
                HistoryEntity(
                    tid = tid,
                    fid = fallbackDetail?.fid ?: fallbackThread.fid,
                    title = fallbackDetail?.title?.ifBlank { fallbackThread.title }
                        ?: fallbackThread.title.ifBlank { "未命名帖子" },
                    author = fallbackDetail?.author?.ifBlank { fallbackThread.author }
                        ?: fallbackThread.author,
                    threadUrl = resolvedUrl,
                    thumbnailUrl = resolvedThumb,
                    summarySnippet = resolvedSummary,
                    visitedAt = now,
                    visitDate = visitDate,
                    isBookmarked = true,
                ),
            )
            return@withContext true
        }
        false
    }

    /**
     * 更新纯文阅读进度（仅成人文学区 fid=20 与技术讨论区 fid=7 写入）。
     */
    suspend fun updateTextReadingProgress(
        tid: String,
        fid: Int,
        readProgressPercent: Int,
        savedChunkIndex: Int,
        savedScrollOffset: Int,
        savedLoadedPages: Int,
    ) = withContext(Dispatchers.IO) {
        if (!isTextProgressTrackableBoard(fid)) return@withContext
        historyDao.updateReadingProgress(
            tid = tid,
            readProgressPercent = readProgressPercent.coerceIn(0, 100),
            savedChunkIndex = savedChunkIndex.coerceAtLeast(0),
            savedScrollOffset = savedScrollOffset.coerceAtLeast(0),
            savedLoadedPages = savedLoadedPages.coerceAtLeast(1),
        )
    }

    /**
     * 删除单条历史记录，并同步清理该帖本地正文缓存与内存会话缓存。
     */
    suspend fun deleteHistoryByTid(tid: String) = withContext(Dispatchers.IO) {
        removeTextSessionCache(tid)
        historyDao.deleteByTid(tid)
        readerTextCacheDao.deleteByTid(tid)
    }

    /**
     * 仅清空未加书签的普通浏览记录，自动保护已加书签的帖子；返回实际清理条数。
     */
    suspend fun clearHistory(): Int = withContext(Dispatchers.IO) {
        historyDao.clearHistory()
    }

    /**
     * 读取近期 30 篇长文正文缓存（优先命中进程内会话缓冲以保留页内待续队列），命中时直接 0ms 秒开。
     */
    suspend fun getCachedReaderTextDetail(thread: ThreadSummary): ThreadDetail? {
        if (!isTextProgressTrackableBoard(thread.fid)) return null
        getTextSessionCache(thread.tid)?.let { sessionDetail ->
            if (sessionDetail.paragraphs.isNotEmpty()) {
                return sessionDetail
            }
        }
        return withContext(Dispatchers.IO) {
            val cached = readerTextCacheDao.getByTid(thread.tid) ?: return@withContext null
            val paragraphs = runCatching {
                json.decodeFromString(stringListSerializer, cached.paragraphsJson)
            }.getOrNull().orEmpty()
            if (paragraphs.isEmpty()) return@withContext null

            val stitched = paragraphs.joinToString("\n\n")
            val displayedChars = paragraphs.sumOf { it.length }
            // 负数 loadedPages 标记该页尚有未展开的同页剩余楼层，续载时重拉该页并跳过已展示指纹
            val hasUnfinishedCurrentPage = cached.loadedPages < 0
            val loadedPages = kotlin.math.abs(cached.loadedPages).coerceAtLeast(1)
            val hasMore = cached.hasMorePages || hasUnfinishedCurrentPage
            val nextPageToLoad = if (hasUnfinishedCurrentPage) loadedPages else loadedPages + 1
            val estimatedTotalPages = if (hasMore && !hasUnfinishedCurrentPage) loadedPages + 1 else loadedPages

            ThreadDetail(
                tid = thread.tid,
                fid = thread.fid,
                detailMode = DetailMode.TEXT_READER,
                title = thread.title,
                author = cached.authorName.ifBlank { thread.author },
                authorUid = cached.authorUid,
                postDate = cached.postTime.ifBlank { thread.postDate },
                images = emptyList(),
                stitchedText = stitched,
                paragraphs = paragraphs,
                displayedCharCount = displayedChars,
                pendingAuthorFloors = emptyList(),
                loadedAuthorPages = loadedPages,
                totalAuthorPages = estimatedTotalPages,
                hasMoreAuthorPages = hasMore,
                nextPageToLoad = nextPageToLoad,
                usedFallbackAuthorFilter = false,
                hasCheckedTruncateFallback = false,
                fallbackReplyCount = thread.replyCount,
                relativeUrl = thread.relativeUrl,
                displayedFloorCount = paragraphs.size.coerceAtLeast(1),
                removedQuoteCount = cached.removedQuoteCount,
                btResources = emptyList(),
                diagnostics = NetworkDiagnostics(
                    requestUrl = "local://reader_text_cache/${thread.tid}",
                    finalUrl = "local://reader_text_cache/${thread.tid}",
                    httpStatusCode = 200,
                    detectedCharset = "UTF-8",
                    charsetSource = "本地长文缓存秒开",
                    fetchDurationMs = 0L,
                    parseDurationMs = 0L,
                    contentLengthBytes = cached.paragraphsJson.length,
                ),
            )
        }
    }

    /**
     * 缓存文学区/技术区正文数据并自动按 updatedAt 裁剪保留最近 30 篇。
     */
    suspend fun saveReaderTextCache(detail: ThreadDetail) = withContext(Dispatchers.IO) {
        if (!isTextProgressTrackableBoard(detail.fid)) return@withContext
        if (detail.paragraphs.isEmpty()) return@withContext

        val serialized = runCatching {
            json.encodeToString(stringListSerializer, detail.paragraphs)
        }.getOrNull() ?: return@withContext

        val safeLoadedPages = detail.loadedAuthorPages.coerceAtLeast(1)
        val encodedLoadedPages = if (detail.pendingFloorCount > 0) -safeLoadedPages else safeLoadedPages

        readerTextCacheDao.upsert(
            ReaderTextCacheEntity(
                tid = detail.tid,
                paragraphsJson = serialized,
                authorName = detail.author,
                authorUid = detail.authorUid,
                postTime = detail.postDate,
                loadedPages = encodedLoadedPages,
                hasMorePages = detail.hasMoreContent,
                removedQuoteCount = detail.removedQuoteCount,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        readerTextCacheDao.trimToMaxRows(MAX_READER_TEXT_CACHE_ROWS)
    }

    private fun formatVisitDate(timestampMs: Long): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timestampMs))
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
        clearTextSessionCache()
        return cacheMaintenanceManager.clearAllCaches()
    }

    // ==================== 自动更新与镜像源配置 ====================

    suspend fun getUpdateConfig(): UpdateConfig = settingsPreferences.getUpdateConfig()

    suspend fun setAutoCheckUpdate(enabled: Boolean) {
        settingsPreferences.setAutoCheckUpdate(enabled)
    }

    suspend fun setUseMirror(enabled: Boolean) {
        settingsPreferences.setUseMirror(enabled)
    }

    suspend fun setSelectedMirror(option: UpdateMirrorOption) {
        settingsPreferences.setSelectedMirror(option)
    }

    suspend fun setCustomMirrorPrefix(prefix: String) {
        settingsPreferences.setCustomMirrorPrefix(prefix)
    }

    suspend fun checkLatestUpdate(): Result<UpdateCheckResult> {
        val config = settingsPreferences.getUpdateConfig()
        return appUpdateManager.checkLatestRelease(config)
    }

    suspend fun downloadUpdateApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (DownloadProgress) -> Unit,
    ): Result<java.io.File> {
        val config = settingsPreferences.getUpdateConfig()
        return appUpdateManager.downloadApk(
            context = context,
            release = release,
            config = config,
            onProgress = onProgress,
        )
    }

    fun launchUpdateInstaller(context: Context, apkFile: java.io.File): InstallLaunchResult =
        appUpdateManager.launchApkInstaller(context, apkFile)

    private fun buildBoardCacheKey(baseUrl: String, fid: Int, page: Int): String =
        "${baseUrl.trimEnd('/').lowercase()}|$fid|$page"

    companion object {
        private const val BOARD_CACHE_TTL_MS = 5L * 60L * 1000L
        private const val FAILOVER_REFRESH_DEBOUNCE_MS = 5L * 60L * 1000L
        private const val SEARCH_MIN_INTERVAL_MS = 2100L
        private const val MAX_READER_TEXT_CACHE_ROWS = 30
        private const val MAX_TEXT_SESSION_CACHE_ENTRIES = 5
        private val stringListSerializer = ListSerializer(String.serializer())

        fun isTextProgressTrackableBoard(fid: Int): Boolean =
            fid == BoardType.LITERATURE.fid || fid == BoardType.TECH.fid
    }
}
