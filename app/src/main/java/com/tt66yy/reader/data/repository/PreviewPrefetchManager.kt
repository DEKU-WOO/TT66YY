package com.tt66yy.reader.data.repository

import com.tt66yy.reader.data.local.AppLogger
import com.tt66yy.reader.data.local.PreviewCacheDao
import com.tt66yy.reader.data.local.PreviewCacheEntity
import com.tt66yy.reader.data.local.ThumbnailDao
import com.tt66yy.reader.data.local.ThumbnailEntity
import com.tt66yy.reader.data.local.ThumbnailStore
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.DetailMode
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.network.T66yHttpClient
import com.tt66yy.reader.data.parser.HtmlParseUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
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
 * 列表页后台低并发异步预览预取池（当前版块独占 + 视口动态追随 + `[未完成]` 断点续传）：
 * - 严格锁定当前活跃版块（`activeBoardFid` + `activePage`）：切版块或翻页时立即 `cancel()` 旧任务并清空队列；
 * - 取消 `take(12)` 死截断：首屏先入队前 12 条，随列表滚动动态将 `[firstVisible .. lastVisible + 6]` 未缓存项追加进队列；
 * - 保留 `Semaphore(2)` + `350ms ~ 750ms` 随机延迟 + 遇 `403/429` 熔断 60 秒保护 + `inFlightTids` 防重复；
 * - 暴露 [inFlightTidsFlow] 给 UI，与 Room 缓存组合精准展示 `[缓存]` / `[抓取中]` / `[未完成]`。
 */
class PreviewPrefetchManager(
    private val previewCacheDao: PreviewCacheDao,
    private val thumbnailDao: ThumbnailDao,
    private val thumbnailStore: ThumbnailStore,
    private val httpClient: T66yHttpClient,
    private val json: Json,
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        AppLogger.e("Prefetch", "后台预取协程未捕获异常", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val semaphore = Semaphore(permits = MAX_CONCURRENCY)

    private val inFlightSet: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val _inFlightTids = MutableStateFlow<Set<String>>(emptySet())
    val inFlightTidsFlow: StateFlow<Set<String>> = _inFlightTids.asStateFlow()

    /** 记录本次会话实时拉取成功的 tid */
    private val freshlyFetchedTids = MutableStateFlow<Set<String>>(emptySet())

    /** 403/429 熔断截止时间戳（毫秒） */
    private val circuitBreakerUntilMs = AtomicLong(0L)

    /** 队列访问锁与当前活跃版块/页码会话状态 */
    private val queueLock = Any()
    private val pendingQueue = ArrayDeque<ThreadSummary>()
    private val queuedTids = HashSet<String>()

    @Volatile
    private var activeBoardFid: Int = -1

    @Volatile
    private var activePage: Int = -1

    @Volatile
    private var sessionJob: Job? = null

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

    fun observeAvailableThumbnailTids(tids: List<String>): Flow<Set<String>> {
        if (tids.isEmpty()) return flowOf(emptySet())
        return thumbnailDao.observeAvailableThumbnailTids(tids).map { it.toSet() }
    }

    /**
     * 切换到新的版块/页码会话：立即取消旧任务并清空队列，入队首批前 12 条未缓存帖子。
     */
    fun startBoardSession(
        fid: Int,
        page: Int,
        threads: List<ThreadSummary>,
    ) {
        cancelPending()
        activeBoardFid = fid
        activePage = page
        if (threads.isEmpty() || isCircuitOpen()) return

        enqueueThreadsLocked(threads.take(INITIAL_PREFETCH_COUNT))
        ensureWorkerRunning(fid, page)
    }

    /**
     * 视口动态追随：监听列表可见范围，将 `[firstVisible .. lastVisible + 6]` 内尚未缓存的条目按顺序追加进队列。
     */
    fun onViewportChanged(
        fid: Int,
        page: Int,
        firstVisibleIndex: Int,
        lastVisibleIndex: Int,
        threads: List<ThreadSummary>,
    ) {
        if (fid != activeBoardFid || page != activePage) return
        val snapshot = threads.toList()
        if (snapshot.isEmpty() || isCircuitOpen()) return

        val start = firstVisibleIndex.coerceAtLeast(0)
        val end = (lastVisibleIndex + VIEWPORT_LOOKAHEAD).coerceAtMost(snapshot.lastIndex)
        if (start > end) return

        val slice = runCatching { snapshot.subList(start, end + 1) }.getOrNull() ?: return
        val added = enqueueThreadsLocked(slice)
        if (added > 0) {
            ensureWorkerRunning(fid, page)
        }
    }

    fun cancelPending() {
        sessionJob?.cancel()
        sessionJob = null
        synchronized(queueLock) {
            pendingQueue.clear()
            queuedTids.clear()
        }
        inFlightSet.clear()
        _inFlightTids.value = emptySet()
    }

    suspend fun clearAllCache(): Int {
        cancelPending()
        freshlyFetchedTids.value = emptySet()
        return previewCacheDao.clearAll()
    }

    suspend fun getCachedAuthorUid(tid: String): String? =
        previewCacheDao.getByTid(tid)?.authorUid

    private fun enqueueThreadsLocked(threads: List<ThreadSummary>): Int {
        var added = 0
        synchronized(queueLock) {
            for (thread in threads) {
                val tid = thread.tid
                if (tid !in queuedTids && tid !in inFlightSet) {
                    queuedTids.add(tid)
                    pendingQueue.addLast(thread)
                    added++
                }
            }
        }
        return added
    }

    private fun ensureWorkerRunning(sessionFid: Int, sessionPage: Int) {
        val current = sessionJob
        if (current != null && current.isActive) return

        sessionJob = scope.launch {
            while (isActive && sessionFid == activeBoardFid && sessionPage == activePage) {
                if (isCircuitOpen()) break

                val nextThread = synchronized(queueLock) {
                    if (pendingQueue.isEmpty()) {
                        null
                    } else {
                        val item = pendingQueue.removeFirst()
                        queuedTids.remove(item.tid)
                        item
                    }
                } ?: break

                // 跳过已存在缓存且缩略图已就绪的条目（旧缓存若缺缩略图则允许进入后台顺带补齐）
                val existing = runCatching { previewCacheDao.getByTid(nextThread.tid) }.getOrNull()
                if (existing != null && !needsThumbnailBackfill(existing)) {
                    continue
                }

                // 获取信号量后派发并行协程（受 Semaphore(2) 严格限流）
                semaphore.acquire()
                if (!isActive || sessionFid != activeBoardFid || sessionPage != activePage || isCircuitOpen()) {
                    semaphore.release()
                    break
                }

                launch {
                    try {
                        prefetchSingleThread(nextThread, sessionFid, sessionPage)
                    } finally {
                        semaphore.release()
                    }
                }
            }
        }
    }

    private fun isCircuitOpen(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs < circuitBreakerUntilMs.get()

    private fun tripCircuitBreaker() {
        circuitBreakerUntilMs.set(System.currentTimeMillis() + CIRCUIT_BREAKER_PAUSE_MS)
        cancelPending()
    }

    /**
     * 基于迭代器 hasNext() 安全生成并发集合快照，彻底避免 Kotlin `Collection.toSet()` 在 size==1 时
     * 触发 ConcurrentHashMap$KeyIterator.next() 的 TOCTOU NoSuchElementException 竞态闪退。
     */
    private fun snapshotInFlightTids(): Set<String> = buildSet {
        for (id in inFlightSet) {
            add(id)
        }
    }

    private suspend fun prefetchSingleThread(
        thread: ThreadSummary,
        sessionFid: Int,
        sessionPage: Int,
    ) {
        val tid = thread.tid
        try {
            if (isCircuitOpen()) return
            if (sessionFid != activeBoardFid || sessionPage != activePage) return

            val existing = previewCacheDao.getByTid(tid)
            if (existing != null) {
                if (!needsThumbnailBackfill(existing)) return
                if (!inFlightSet.add(tid)) return
                _inFlightTids.value = snapshotInFlightTids()
                try {
                    val urls = runCatching {
                        json.decodeFromString<List<String>>(existing.previewImagesJson)
                    }.getOrDefault(emptyList()).take(MAX_PREVIEW_IMAGES)
                    if (urls.isNotEmpty()) {
                        downloadAndStoreThumbnails(tid, urls, sessionFid, sessionPage)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    AppLogger.e("Prefetch", "补齐缩略图异常 tid=$tid", t)
                } finally {
                    inFlightSet.remove(tid)
                    _inFlightTids.value = snapshotInFlightTids()
                }
                return
            }

            if (!inFlightSet.add(tid)) return
            _inFlightTids.value = snapshotInFlightTids()

            try {
                // 防风控随机抖动延迟：350ms ~ 750ms
                val jitterMs = Random.nextLong(MIN_REQUEST_DELAY_MS, MAX_REQUEST_DELAY_MS + 1)
                delay(jitterMs)

                if (isCircuitOpen() || sessionFid != activeBoardFid || sessionPage != activePage) {
                    return
                }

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
                    return
                }
                if (!fetch.isSuccessful || fetch.html.isBlank()) {
                    return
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

                // 先落盘 256×256 WebP 缩略图，再写入 PreviewCacheEntity，保证 [缓存] 角标与缩略图真实联动
                val isMediaOrBt = BoardType.fromFid(thread.fid).detailMode != DetailMode.TEXT_READER
                if (isMediaOrBt && previewImages.isNotEmpty()) {
                    downloadAndStoreThumbnails(tid, previewImages, sessionFid, sessionPage)
                }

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
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                AppLogger.e("Prefetch", "预览预取异常 tid=$tid", t)
            } finally {
                inFlightSet.remove(tid)
                _inFlightTids.value = snapshotInFlightTids()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.e("Prefetch", "Prefetch error for tid=$tid", t)
        }
    }

    private suspend fun needsThumbnailBackfill(entity: PreviewCacheEntity): Boolean {
        if (BoardType.fromFid(entity.fid).detailMode == DetailMode.TEXT_READER) return false
        val urls = runCatching {
            json.decodeFromString<List<String>>(entity.previewImagesJson)
        }.getOrDefault(emptyList())
        if (urls.isEmpty()) return false
        val savedCount = runCatching { thumbnailDao.countByTid(entity.tid) }.getOrDefault(0)
        return savedCount == 0
    }

    private suspend fun downloadAndStoreThumbnails(
        tid: String,
        previewUrls: List<String>,
        sessionFid: Int,
        sessionPage: Int,
    ) {
        val generated = mutableListOf<ThumbnailEntity>()
        previewUrls.take(MAX_PREVIEW_IMAGES).forEachIndexed { slotIdx, imgUrl ->
            if (isCircuitOpen() || sessionFid != activeBoardFid || sessionPage != activePage) {
                return@forEachIndexed
            }
            val thumb = thumbnailStore.fetchAndCompressThumbnail(
                tid = tid,
                slotIndex = slotIdx,
                imageUrl = imgUrl,
            )
            if (thumb != null) {
                generated.add(thumb)
            }
        }
        if (generated.isNotEmpty()) {
            runCatching { thumbnailDao.upsertThumbnails(generated) }
        }
    }

    companion object {
        private const val MAX_CONCURRENCY = 2
        private const val INITIAL_PREFETCH_COUNT = 12
        private const val VIEWPORT_LOOKAHEAD = 6
        private const val MIN_REQUEST_DELAY_MS = 350L
        private const val MAX_REQUEST_DELAY_MS = 750L
        private const val CIRCUIT_BREAKER_PAUSE_MS = 60_000L
        private const val MAX_PREVIEW_IMAGES = 4
    }
}
