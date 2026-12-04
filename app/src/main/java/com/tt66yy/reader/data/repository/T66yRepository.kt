package com.tt66yy.reader.data.repository

import com.tt66yy.reader.data.model.BoardPageResult
import com.tt66yy.reader.data.model.BoardTodayCount
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.DomainPingResult
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.MirrorDiscoveryResult
import com.tt66yy.reader.data.model.SearchResult
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.network.DomainManager
import com.tt66yy.reader.data.network.T66yHttpClient
import com.tt66yy.reader.data.parser.BoardParser
import com.tt66yy.reader.data.parser.MirrorDiscoveryParser
import com.tt66yy.reader.data.parser.SearchParser
import com.tt66yy.reader.data.parser.ThreadDetailParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * 统一数据仓库：
 * - 域名管理、镜像发现、测速；
 * - 版块列表 SWR 内存缓存（5 分钟内切版块/切回已看页 0ms 秒开）；
 * - 列表后台低并发预览预取与 Room 缓存；
 * - 三模态帖子详情解析与只看楼主按需续载（每次最多 5 页）；
 * - 单版块 UTF-8 搜索。
 */
class T66yRepository(
    private val domainManager: DomainManager,
    private val httpClient: T66yHttpClient,
    private val mirrorDiscoveryParser: MirrorDiscoveryParser,
    private val boardParser: BoardParser,
    private val threadDetailParser: ThreadDetailParser,
    private val searchParser: SearchParser,
    private val previewPrefetchManager: PreviewPrefetchManager,
) {
    private data class CachedBoardPage(
        val result: BoardPageResult,
        val cachedAtMs: Long,
    )

    private val boardPageCache = ConcurrentHashMap<String, CachedBoardPage>()

    val domainState: StateFlow<DomainState> = domainManager.domainState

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

    suspend fun discoverAndSaveMirrors(): MirrorDiscoveryResult {
        val result = mirrorDiscoveryParser.discoverMirrors()
        if (result.discoveredDomains.isNotEmpty()) {
            domainManager.saveDiscoveredMirrors(result.discoveredDomains)
        }
        return result
    }

    /**
     * 同步读取未过期的版块列表内存缓存（命中则 0ms 秒开）。
     */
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

    fun schedulePreviewPrefetch(threads: List<ThreadSummary>) {
        previewPrefetchManager.schedulePrefetch(threads)
    }

    fun cancelPreviewPrefetch() {
        previewPrefetchManager.cancelPending()
    }

    suspend fun clearPreviewCache(): Int = previewPrefetchManager.clearAllCache()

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

    suspend fun loadMoreAuthorPages(
        detail: ThreadDetail,
        maxBatchPages: Int = ThreadDetailParser.DEFAULT_BATCH_PAGES,
    ): ThreadDetail = threadDetailParser.loadMoreAuthorPages(
        detail = detail,
        maxBatchPages = maxBatchPages,
    )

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

    private fun buildBoardCacheKey(baseUrl: String, fid: Int, page: Int): String =
        "${baseUrl.trimEnd('/').lowercase()}|$fid|$page"

    companion object {
        private const val BOARD_CACHE_TTL_MS = 5L * 60L * 1000L // 5 分钟内存缓存
    }
}
