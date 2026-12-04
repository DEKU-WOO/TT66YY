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
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * 列表页后台低并发异步预览预取池（防风控增强版）：
 * - 使用 Semaphore(permits = 2) 严格限制并发数 <= 2；
 * - 默认仅预取列表前 12 条，防止切版块产生请求脉冲；
 * - 每次发出预取网络请求前注入 350ms ~ 750ms 随机抖动延迟；
 * - 一旦任一请求返回 HTTP 403 或 429，立即触发 60 秒熔断并暂停当前批次剩余预取任务。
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

    /** 403/429 熔断截止时间戳（毫秒） */
    private val circuitBreakerUntilMs = AtomicLong(0L)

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
     * 取消上一批次未执行预取队列，并为当前列表前 12 条启动低并发限速后台预取。
     */
    fun schedulePrefetch(threads: List<ThreadSummary>) {
        currentBatchJob?.cancel()
        if (threads.isEmpty()) return
        if (isCircuitOpen()) return

        val cappedThreads = threads.take(MAX_PREFETCH_ITEMS)
        currentBatchJob = scope.launch {
            val now = System.currentTimeMillis()
            val expireBefore = now - CACHE_TTL_MS

            runCatching {
                previewCacheDao.deleteExpired(expireBefore)
                previewCacheDao.trimToMaxRows(MAX_CACHE_ROWS)
            }

            cappedThreads.forEach { thread ->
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

    private fun isCircuitOpen(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs < circuitBreakerUntilMs.get()

    private fun tripCircuitBreaker() {
        circuitBreakerUntilMs.set(System.currentTimeMillis() + CIRCUIT_BREAKER_PAUSE_MS)
        currentBatchJob?.cancel()
        currentBatchJob = null
    }

    private suspend fun prefetchSingleThread(thread: ThreadSummary, nowMs: Long) {
        if (isCircuitOpen()) return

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
                if (isCircuitOpen()) return@withPermit

                // 获取信号量后再次检查缓存
                val recheck = previewCacheDao.getByTid(tid)
                if (recheck != null && (System.currentTimeMillis() - recheck.updatedAt) < CACHE_TTL_MS) {
                    return@withPermit
                }

                // 防风控随机抖动延迟：350ms ~ 750ms
                val jitterMs = Random.nextLong(MIN_REQUEST_DELAY_MS, MAX_REQUEST_DELAY_MS + 1)
                delay(jitterMs)

                if (isCircuitOpen()) return@withPermit

                val baseUrl = httpClient.activeBaseUrl
                val targetUrl = httpClient.buildUrl(
                    thread.relativeUrl.ifBlank { "read.php?tid=$tid" },
                    baseUrl,
                )
                // 后台预取关闭自动故障转移，精准捕获 403/429 并熔断暂停 60 秒
                val fetch = httpClient.getHtml(targetUrl, allowFailover = false)
                val statusCode = fetch.diagnostics.httpStatusCode
                if (statusCode == 403 || statusCode == 429) {
                    tripCircuitBreaker()
                    return@withPermit
                }
                if (!fetch.isSuccessful || fetch.html.isBlank()) {
                    return@withPermit
                }

                val doc = Jsoup.parse(fetch.html)
                val firstFloor = doc.selectFirst("div.t.t2, table.t_one, div.t2") ?: doc.body()
                val firstContent = doc.selectFirst("div.tpc_content, div.tpc_cont, td.tpc_content")

                val allImages = HtmlParseUtils.extractContentImages(firstContent, baseUrl)
                val previewImages = allImages.take(MAX_PREVIEW_IMAGES)
                val summary = HtmlParseUtils.extractTextSummary(firstContent, maxChars = 52)
                val authorUid = HtmlParseUtils.extractAuthorIdFromScript(fetch.html)
                    ?: HtmlParseUtils.extractUidFromElement(firstFloor)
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
        private const val MAX_CONCURRENCY = 2
        private const val MAX_PREFETCH_ITEMS = 12
        private const val MIN_REQUEST_DELAY_MS = 350L
        private const val MAX_REQUEST_DELAY_MS = 750L
        private const val CIRCUIT_BREAKER_PAUSE_MS = 60_000L
        private const val MAX_PREVIEW_IMAGES = 4
        private const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        private const val MAX_CACHE_ROWS = 1500
    }
}
