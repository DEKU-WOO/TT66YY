package com.tt66yy.reader.data.repository

import com.tt66yy.reader.data.local.PreviewCacheDao
import com.tt66yy.reader.data.local.PreviewCacheEntity
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.network.T66yHttpClient
import com.tt66yy.reader.data.parser.HtmlParseUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * 列表页后台低并发异步预览预取池：
 * - 使用 Semaphore(permits = 3) 严格限制并发网络请求数 <= 3，避免触发反采集或限流；
 * - 内置 inFlightTids 并发去重，支持切换版块/翻页时自动取消旧批次未执行任务；
 * - 优先命中 Room 缓存（未过期直接返回），未命中则后台拉取首帖 HTML 提取前 4 图、总图数、前 50 字摘要及楼主 uid 并持久化；
 * - 记录本次会话实时抓取的 tid 集合，供调试 UI 直观标注 `[缓存]` 或 `[实时]`。
 */
class PreviewPrefetchManager(
    private val previewCacheDao: PreviewCacheDao,
    private val httpClient: T66yHttpClient,
    private val json: Json,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(permits = MAX_CONCURRENCY)
    private val inFlightTids: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    /** 记录本次会话实时拉取成功的 tid，用于调试界面区分 [实时] 与 [缓存] */
    private val freshlyFetchedTids = MutableStateFlow<Set<String>>(emptySet())

    @Volatile
    private var currentBatchJob: Job? = null

    /**
     * 观察指定帖子 tid 列表的预览缓存映射，Room 写入后自动响应式推送。
     */
    fun observePreviews(tids: List<String>): Flow<Map<String, ThreadPreview>> {
        if (tids.isEmpty()) return flowOf(emptyMap())
        return combine(
            previewCacheDao.observeByTids(tids),
            freshlyFetchedTids,
        ) { entities, freshSet ->
            entities.associate { entity ->
                val images = runCatching {
                    json.decodeFromString<List<String>>(entity.previewImagesJson)
                }.getOrDefault(emptyList())

                entity.tid to ThreadPreview(
                    tid = entity.tid,
                    fid = entity.fid,
                    previewImages = images,
                    totalImageCount = entity.totalImageCount,
                    textSummary = entity.textSummary,
                    authorUid = entity.authorUid,
                    updatedAt = entity.updatedAt,
                    isFreshlyFetched = entity.tid in freshSet,
                )
            }
        }
    }

    /**
     * 取消上一批次（旧版块/旧页码）的未执行预取队列，并为当前列表启动低并发后台预取。
     */
    fun schedulePrefetch(threads: List<ThreadSummary>) {
        currentBatchJob?.cancel()
        if (threads.isEmpty()) return

        currentBatchJob = scope.launch {
            val now = System.currentTimeMillis()
            val expireBefore = now - CACHE_TTL_MS

            // 后台轻量清理过期与超容量缓存
            runCatching {
                previewCacheDao.deleteExpired(expireBefore)
                previewCacheDao.trimToMaxRows(MAX_CACHE_ROWS)
            }

            threads.forEach { thread ->
                launch {
                    prefetchSingleThread(thread, now)
                }
            }
        }
    }

    fun cancelPending() {
        currentBatchJob?.cancel()
        currentBatchJob = null
    }

    suspend fun clearAllCache(): Int {
        cancelPending()
        freshlyFetchedTids.value = emptySet()
        return previewCacheDao.clearAll()
    }

    suspend fun getCachedAuthorUid(tid: String): String? =
        previewCacheDao.getByTid(tid)?.authorUid

    private suspend fun prefetchSingleThread(thread: ThreadSummary, nowMs: Long) {
        val tid = thread.tid
        val existing = previewCacheDao.getByTid(tid)
        if (existing != null && (nowMs - existing.updatedAt) < CACHE_TTL_MS) {
            return
        }

        if (!inFlightTids.add(tid)) {
            return
        }

        try {
            semaphore.withPermit {
                // 获取信号量后再次检查是否已被其他协程写入
                val recheck = previewCacheDao.getByTid(tid)
                if (recheck != null && (System.currentTimeMillis() - recheck.updatedAt) < CACHE_TTL_MS) {
                    return
                }

                val baseUrl = httpClient.activeBaseUrl
                val targetUrl = httpClient.buildUrl(
                    thread.relativeUrl.ifBlank { "read.php?tid=$tid" },
                    baseUrl,
                )
                val fetch = httpClient.getHtml(targetUrl)
                if (!fetch.isSuccessful || fetch.html.isBlank()) {
                    return
                }

                val doc = Jsoup.parse(fetch.html)
                val firstFloor = doc.selectFirst("div.t.t2, table.t_one, div.t2") ?: doc.body()
                val firstContent = doc.selectFirst("div.tpc_content, div.tpc_cont, td.tpc_content")

                val allImages = HtmlParseUtils.extractContentImages(firstContent, baseUrl)
                val previewImages = allImages.take(MAX_PREVIEW_IMAGES)
                val summary = HtmlParseUtils.extractTextSummary(firstContent, maxChars = 52)
                val authorUid = HtmlParseUtils.extractUidFromElement(firstFloor)
                    ?: HtmlParseUtils.extractUidFromElement(doc.body())

                val entity = PreviewCacheEntity(
                    tid = tid,
                    fid = thread.fid,
                    previewImagesJson = json.encodeToString(previewImages),
                    totalImageCount = allImages.size,
                    textSummary = summary,
                    authorUid = authorUid,
                    updatedAt = System.currentTimeMillis(),
                )
                previewCacheDao.upsert(entity)
                freshlyFetchedTids.value = freshlyFetchedTids.value + tid
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // 后台预览预取失败静默容错，不影响主列表浏览
        } finally {
            inFlightTids.remove(tid)
        }
    }

    companion object {
        private const val MAX_CONCURRENCY = 3
        private const val MAX_PREVIEW_IMAGES = 4
        private const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L // 24 小时有效期
        private const val MAX_CACHE_ROWS = 1500
    }
}
