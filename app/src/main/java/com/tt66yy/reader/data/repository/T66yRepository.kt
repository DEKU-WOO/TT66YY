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

/**
 * 统一数据仓库：封装域名管理、镜像发现、测速、版块列表、预览预取缓存、三模态详情及单版块搜索。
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
    val domainState: StateFlow<DomainState> = domainManager.domainState

    suspend fun switchDomain(rawUrl: String): String = domainManager.switchBaseUrl(rawUrl)

    suspend fun addCustomDomain(rawUrl: String): String? = domainManager.addCustomDomain(rawUrl)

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

    suspend fun fetchBoardPage(board: BoardType, page: Int = 1): BoardPageResult =
        boardParser.fetchBoardPage(board = board, page = page)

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
            cachedAuthorUid = cachedUid,
        )
    }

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
}
