package com.tt66yy.reader.data.parser

import android.os.SystemClock
import com.tt66yy.reader.data.model.AuthorFloor
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.BtResourceItem
import com.tt66yy.reader.data.model.DetailMode
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.model.PendingAuthorFloor
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.network.T66yHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import kotlin.random.Random

/**
 * 三模态帖子详情解析引擎：
 *
 * 1. IMAGE_GALLERY：纯看图模式（全量高清直链 + 深度去噪楼主文字说明）
 * 2. TEXT_READER：文学/技术只看楼主「页内按完整楼层 10,000 字早停分批 + 本地惰性队列 0ms 秒续」
 *    - 进入详情仅拉取第 1 页，在 Dispatchers.Default 上按顺序逐楼解析，一旦累计字数 >= 10,000 字立刻停止解析；
 *    - 同页剩余未展示楼层保留为惰性 DOM 节点 [PendingAuthorFloor.LazyElement] 存入待续载队列，首屏极速上屏；
 *    - 续载时调用 [loadNextTextBatch]，优先 0 网络延迟消费本地队列至 >= 10,000 字，队列不足时再按需拉取下一页。
 * 3. BT_DOWNLOAD：看图 + BT 下载区双通道解析（rmdown 还原 + .torrent + safeTorrentFileName + 0ms 离线磁力派生）
 */
class ThreadDetailParser(
    private val httpClient: T66yHttpClient,
) {
    private val rmdownHashRegex = Regex(
        pattern = """(?:https?://)?(?:www\.)?rmdown\.com/link\.php\?[^"'\s<>]*\bhash=([a-zA-Z0-9]+)""",
        option = RegexOption.IGNORE_CASE,
    )
    private val rawHashOnlyRegex = Regex(
        pattern = """rmdown[^"'\s<>]*hash=([a-zA-Z0-9]+)""",
        option = RegexOption.IGNORE_CASE,
    )
    private val torrentFileNameRegex = Regex(
        pattern = """([^\s<>/"'\\|:*?\r\n]{2,140}\.torrent)""",
        option = RegexOption.IGNORE_CASE,
    )
    private val postedTimeRegex = Regex("""Posted:\s*([0-9\-:\s]{10,20})""", RegexOption.IGNORE_CASE)

    suspend fun fetchThreadDetail(
        tid: String,
        fid: Int,
        relativeUrl: String? = null,
        fallbackTitle: String = "",
        fallbackAuthor: String = "",
        fallbackReplyCount: Int = 0,
        cachedAuthorUid: String? = null,
    ): ThreadDetail {
        val board = BoardType.fromFid(fid)
        val detailMode = board.detailMode
        val baseUrl = httpClient.activeBaseUrl

        val entryUrl = if (detailMode == DetailMode.TEXT_READER) {
            httpClient.buildUrl("read.php?tid=$tid&toread=2&page=1", baseUrl)
        } else {
            val targetPath = relativeUrl?.takeIf { it.isNotBlank() } ?: "read.php?tid=$tid"
            httpClient.buildUrl(targetPath, baseUrl)
        }

        val firstFetch = httpClient.getHtml(entryUrl)
        if (!firstFetch.isSuccessful || firstFetch.html.isBlank()) {
            return emptyDetail(
                tid = tid,
                fid = fid,
                detailMode = detailMode,
                title = fallbackTitle,
                author = HtmlParseUtils.cleanAuthorName(fallbackAuthor),
                authorUid = cachedAuthorUid,
                diagnostics = firstFetch.diagnostics,
            )
        }

        return withContext(Dispatchers.Default) {
            val parseStartMs = SystemClock.elapsedRealtime()
            val firstDoc = Jsoup.parse(firstFetch.html)
            val meta = extractThreadMeta(
                rawHtml = firstFetch.html,
                doc = firstDoc,
                fallbackTitle = fallbackTitle,
                fallbackAuthor = fallbackAuthor,
                cachedAuthorUid = cachedAuthorUid,
            )

            val result = when (detailMode) {
                DetailMode.IMAGE_GALLERY -> parseImageGallery(
                    doc = firstDoc,
                    tid = tid,
                    fid = fid,
                    meta = meta,
                    baseUrl = baseUrl,
                    diagnostics = firstFetch.diagnostics,
                )

                DetailMode.BT_DOWNLOAD -> parseBtDownload(
                    doc = firstDoc,
                    tid = tid,
                    fid = fid,
                    meta = meta,
                    baseUrl = baseUrl,
                    diagnostics = firstFetch.diagnostics,
                )

                DetailMode.TEXT_READER -> parseTextReaderFirstPageFast(
                    toreadPage1Doc = firstDoc,
                    tid = tid,
                    fid = fid,
                    relativeUrl = relativeUrl,
                    fallbackReplyCount = fallbackReplyCount,
                    meta = meta,
                    baseUrl = baseUrl,
                    initialDiagnostics = firstFetch.diagnostics,
                )
            }

            val parseDurationMs = SystemClock.elapsedRealtime() - parseStartMs
            result.copy(
                diagnostics = result.diagnostics.copy(parseDurationMs = parseDurationMs),
            )
        }
    }

    /**
     * 首屏第 1 页秒进：在 Dispatchers.Default 上按顺序逐个解析 `div.t.t2` 楼主楼层，
     * 一旦累计字数 >= [BATCH_TARGET_CHARS]（10,000 字）立即早停解析，
     * 同页剩余未展示楼层以 [PendingAuthorFloor.LazyElement] 存入 [ThreadDetail.pendingAuthorFloors] 供 0ms 本地续载。
     */
    private fun parseTextReaderFirstPageFast(
        toreadPage1Doc: Document,
        tid: String,
        fid: Int,
        relativeUrl: String?,
        fallbackReplyCount: Int,
        meta: ThreadMeta,
        baseUrl: String,
        initialDiagnostics: NetworkDiagnostics,
    ): ThreadDetail {
        val displayedParagraphs = mutableListOf<String>()
        val displayedImages = LinkedHashSet<String>()
        val displayedFallbackMap = LinkedHashMap<String, String>()
        val pendingFloors = mutableListOf<PendingAuthorFloor>()
        var displayedChars = 0
        var displayedFloorCount = 0
        var removedQuoteCount = 0

        val contentElements = collectFloorContentElements(
            doc = toreadPage1Doc,
            filterByAuthorName = null,
        )

        for (content in contentElements) {
            if (displayedFloorCount > 0 && displayedChars >= BATCH_TARGET_CHARS) {
                // 早停：剩余同页楼层仅保留 DOM 节点引用，续载时再按需解析
                pendingFloors.add(PendingAuthorFloor.LazyElement(content, baseUrl))
                continue
            }

            val (cleanParagraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(content)
            val floorImages = HtmlParseUtils.extractDetailImages(content, baseUrl)
            if (cleanParagraphs.isNotEmpty() || floorImages.images.isNotEmpty()) {
                displayedParagraphs.addAll(cleanParagraphs)
                displayedImages.addAll(floorImages.images)
                floorImages.fallbackMap.forEach { (primary, fallback) ->
                    displayedFallbackMap.putIfAbsent(primary, fallback)
                }
                displayedChars += cleanParagraphs.sumOf { it.length }
                displayedFloorCount++
                removedQuoteCount += quotes
            }
        }

        val totalDiscoveredFloors = displayedFloorCount + pendingFloors.size
        val (toreadTotalPages, toreadHasNext) = HtmlParseUtils.parsePagination(toreadPage1Doc, 1)
        val estimatedTotalPages = maxOf(toreadTotalPages, if (toreadHasNext) 2 else 1)
        val mightBeTruncated = toreadTotalPages <= 1 && !toreadHasNext &&
            (fallbackReplyCount >= 8 || totalDiscoveredFloors >= 5)
        val hasMorePages = toreadHasNext || estimatedTotalPages > 1 || mightBeTruncated

        return ThreadDetail(
            tid = tid,
            fid = fid,
            detailMode = DetailMode.TEXT_READER,
            title = meta.title,
            author = meta.author,
            authorUid = meta.authorUid,
            postDate = meta.postDate,
            images = displayedImages.toList(),
            imageFallbackMap = displayedFallbackMap,
            stitchedText = displayedParagraphs.joinToString("\n\n"),
            paragraphs = displayedParagraphs,
            displayedCharCount = displayedChars,
            pendingAuthorFloors = pendingFloors,
            loadedAuthorPages = 1,
            totalAuthorPages = estimatedTotalPages,
            hasMoreAuthorPages = hasMorePages,
            nextPageToLoad = 2,
            usedFallbackAuthorFilter = false,
            hasCheckedTruncateFallback = !mightBeTruncated,
            fallbackReplyCount = fallbackReplyCount,
            relativeUrl = relativeUrl,
            displayedFloorCount = displayedFloorCount,
            removedQuoteCount = removedQuoteCount,
            btResources = emptyList(),
            diagnostics = initialDiagnostics,
        )
    }

    /**
     * 按 >= 10,000 字完整楼层封顶无缝续载下一批内容：
     * 1. 优先消费本地队列 [ThreadDetail.pendingAuthorFloors]（零网络请求、0ms 秒开），跨过 10,000 字即止；
     * 2. 仅当本地队列为空或消费完后仍明显不足 10,000 字且有后续页时，才按需请求下一页 HTML（同页超出部分继续入队）。
     */
    suspend fun loadNextTextBatch(
        detail: ThreadDetail,
        targetChars: Int = BATCH_TARGET_CHARS,
        maxNetworkPagesPerBatch: Int = DEFAULT_BATCH_PAGES,
    ): ThreadDetail {
        if (detail.detailMode != DetailMode.TEXT_READER || !detail.hasMoreContent) {
            return detail
        }

        return withContext(Dispatchers.Default) {
            val baseUrl = httpClient.activeBaseUrl
            val allParagraphs = detail.paragraphs.toMutableList()
            val addedParagraphs = mutableListOf<String>()
            val allImages = LinkedHashSet(detail.images)
            val allFallbackMap = LinkedHashMap(detail.imageFallbackMap)
            val queue = ArrayDeque(detail.pendingAuthorFloors)
            val hadPendingInitially = queue.isNotEmpty()
            val existingFingerprints = HashSet<String>(detail.paragraphs.size + 64).apply {
                detail.paragraphs.forEach { add(it.take(80)) }
            }

            var loadedPages = detail.loadedAuthorPages
            var totalPages = detail.totalAuthorPages
            var nextPage = detail.nextPageToLoad.coerceAtLeast(1)
            var usedFallback = detail.usedFallbackAuthorFilter
            var checkedTruncate = detail.hasCheckedTruncateFallback
            var floorCount = detail.displayedFloorCount
            var removedQuotes = detail.removedQuoteCount
            var latestDiagnostics = detail.diagnostics
            var hasMore = detail.hasMoreAuthorPages

            var addedChars = 0
            var fetchedNetworkPages = 0
            val parseStartMs = SystemClock.elapsedRealtime()

            fun appendFloorIfFresh(floor: AuthorFloor, deduplicate: Boolean): Boolean {
                val hasFreshParagraphs = if (deduplicate) {
                    floor.paragraphs.any { it.take(80) !in existingFingerprints }
                } else {
                    floor.paragraphs.isNotEmpty()
                }
                val hasFreshImages = if (deduplicate) {
                    floor.images.any { it !in allImages }
                } else {
                    floor.images.isNotEmpty()
                }
                if (!hasFreshParagraphs && !hasFreshImages) return false

                allParagraphs.addAll(floor.paragraphs)
                addedParagraphs.addAll(floor.paragraphs)
                allImages.addAll(floor.images)
                floor.imageFallbackMap.forEach { (primary, fallback) ->
                    allFallbackMap.putIfAbsent(primary, fallback)
                }
                floor.paragraphs.forEach { existingFingerprints.add(it.take(80)) }
                addedChars += floor.charCount
                floorCount++
                return true
            }

            fun drainQueueUpToTarget(deduplicate: Boolean) {
                while (queue.isNotEmpty() && addedChars < targetChars) {
                    val item = queue.removeFirst()
                    when (item) {
                        is PendingAuthorFloor.Parsed -> {
                            appendFloorIfFresh(item.floor, deduplicate = deduplicate)
                        }

                        is PendingAuthorFloor.LazyElement -> {
                            val (cleanParagraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(item.contentElement)
                            val floorImages = HtmlParseUtils.extractDetailImages(item.contentElement, item.baseUrl)
                            if (cleanParagraphs.isNotEmpty() || floorImages.images.isNotEmpty()) {
                                val floor = AuthorFloor(
                                    paragraphs = cleanParagraphs,
                                    images = floorImages.images,
                                    imageFallbackMap = floorImages.fallbackMap,
                                )
                                if (appendFloorIfFresh(floor, deduplicate = deduplicate)) {
                                    removedQuotes += quotes
                                }
                            }
                        }
                    }
                }
            }

            // 1. 优先从本地队列 0 网络延迟消费完整楼层，跨过 10,000 字即止
            drainQueueUpToTarget(deduplicate = false)

            // 本地队列原本非空且已凑足 60% 以上目标字数（>= 6,000 字）时，立刻秒开返回，不发网络请求拖慢体验
            val localSufficient = hadPendingInitially &&
                addedChars >= (targetChars * LOCAL_QUEUE_SUFFICIENT_NUM / LOCAL_QUEUE_SUFFICIENT_DEN)

            // 2. 队列已空且字数明显不足时，先处理延迟的 toread=2 截断探测
            if (!localSufficient &&
                addedChars < targetChars &&
                hasMore &&
                !checkedTruncate &&
                !usedFallback &&
                loadedPages == 1 &&
                totalPages <= 1 &&
                nextPage > 1
            ) {
                checkedTruncate = true
                val normalPage1Url = httpClient.buildUrl(
                    detail.relativeUrl?.takeIf { it.isNotBlank() } ?: "read.php?tid=${detail.tid}&page=1",
                    baseUrl,
                )
                delay(Random.nextLong(MIN_PAGE_DELAY_MS, MAX_PAGE_DELAY_MS + 1))
                val normalFetch = httpClient.getHtml(normalPage1Url)
                if (normalFetch.isSuccessful && normalFetch.html.isNotBlank()) {
                    val normalDoc = Jsoup.parse(normalFetch.html)
                    val (normalTotalPages, normalHasNext) = HtmlParseUtils.parsePagination(normalDoc, 1)
                    if (normalTotalPages > 1 || normalHasNext) {
                        delay(Random.nextLong(MIN_PAGE_DELAY_MS, MAX_PAGE_DELAY_MS + 1))
                        val probeUrl = httpClient.buildUrl("read.php?tid=${detail.tid}&toread=2&page=2", baseUrl)
                        val probeFetch = httpClient.getHtml(probeUrl)
                        var toreadPage2Valid = false

                        if (probeFetch.isSuccessful && probeFetch.html.isNotBlank()) {
                            val probeDoc = Jsoup.parse(probeFetch.html)
                            val probeNodes = collectFloorContentElements(probeDoc, filterByAuthorName = null)
                            val prevAddedChars = addedChars
                            val prevFloorCount = floorCount
                            val tempQueue = ArrayDeque<PendingAuthorFloor>(probeNodes.size)
                            probeNodes.forEach { node ->
                                tempQueue.addLast(PendingAuthorFloor.LazyElement(node, baseUrl))
                            }
                            while (tempQueue.isNotEmpty() && addedChars < targetChars) {
                                val el = tempQueue.removeFirst() as PendingAuthorFloor.LazyElement
                                val (cleanParagraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(el.contentElement)
                                val floorImages = HtmlParseUtils.extractDetailImages(el.contentElement, el.baseUrl)
                                if (cleanParagraphs.isNotEmpty() || floorImages.images.isNotEmpty()) {
                                    val floor = AuthorFloor(cleanParagraphs, floorImages.images, floorImages.fallbackMap)
                                    if (appendFloorIfFresh(floor, deduplicate = true)) {
                                        removedQuotes += quotes
                                    }
                                }
                            }
                            if (floorCount > prevFloorCount || addedChars > prevAddedChars) {
                                toreadPage2Valid = true
                                latestDiagnostics = probeFetch.diagnostics
                                while (tempQueue.isNotEmpty()) {
                                    queue.addLast(tempQueue.removeFirst())
                                }
                                loadedPages = 2
                                nextPage = 3
                                fetchedNetworkPages++
                                val (probeTotal, probeHasNext) = HtmlParseUtils.parsePagination(probeDoc, 2)
                                totalPages = maxOf(2, probeTotal)
                                hasMore = probeHasNext || totalPages > 2
                            }
                        }

                        if (!toreadPage2Valid) {
                            usedFallback = true
                            val normalPage1Nodes = collectFloorContentElements(
                                doc = normalDoc,
                                filterByAuthorName = detail.author,
                            )
                            normalPage1Nodes.forEach { node ->
                                queue.addLast(PendingAuthorFloor.LazyElement(node, baseUrl))
                            }
                            totalPages = maxOf(normalTotalPages, 2)
                            loadedPages = 1
                            nextPage = 2
                            hasMore = totalPages > 1
                            drainQueueUpToTarget(deduplicate = true)
                        }
                    } else {
                        hasMore = false
                    }
                } else {
                    hasMore = false
                }
            }

            // 3. 若仍不足 10,000 字且有后续页，按需拉取下一页（同页超出部分以惰性节点留存队列）
            while (!localSufficient &&
                addedChars < targetChars &&
                hasMore &&
                fetchedNetworkPages < maxNetworkPagesPerBatch
            ) {
                if (fetchedNetworkPages > 0) {
                    delay(Random.nextLong(MIN_PAGE_DELAY_MS, MAX_PAGE_DELAY_MS + 1))
                }

                val currentFetchPage = nextPage
                val isRefetchingPartiallyConsumedPage = currentFetchPage <= loadedPages
                val pageUrl = if (usedFallback) {
                    httpClient.buildUrl("read.php?tid=${detail.tid}&page=$currentFetchPage", baseUrl)
                } else {
                    httpClient.buildUrl("read.php?tid=${detail.tid}&toread=2&page=$currentFetchPage", baseUrl)
                }

                val fetch = httpClient.getHtml(pageUrl)
                latestDiagnostics = fetch.diagnostics
                if (!fetch.isSuccessful || fetch.html.isBlank()) {
                    break
                }

                val doc = Jsoup.parse(fetch.html)
                val pageNodes = collectFloorContentElements(
                    doc = doc,
                    filterByAuthorName = if (usedFallback) detail.author else null,
                )

                var pageAddedFloors = 0
                var checkedFirstNodes = 0
                var matchedExistingFirstNodes = 0
                var stoppedEarlyForBatch = false

                for (index in pageNodes.indices) {
                    val content = pageNodes[index]
                    if (addedChars >= targetChars) {
                        // 本批字数已达 10,000，剩余同页楼层以惰性节点入队
                        for (remIdx in index until pageNodes.size) {
                            queue.addLast(PendingAuthorFloor.LazyElement(pageNodes[remIdx], baseUrl))
                        }
                        stoppedEarlyForBatch = true
                        break
                    }

                    val (cleanParagraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(content)
                    val floorImages = HtmlParseUtils.extractDetailImages(content, baseUrl)
                    if (cleanParagraphs.isEmpty() && floorImages.images.isEmpty()) continue

                    if (!isRefetchingPartiallyConsumedPage && !usedFallback && checkedFirstNodes < 3) {
                        checkedFirstNodes++
                        val allDup = cleanParagraphs.isNotEmpty() &&
                            cleanParagraphs.all { it.take(80) in existingFingerprints }
                        if (allDup) {
                            matchedExistingFirstNodes++
                        }
                    }

                    val floor = AuthorFloor(
                        paragraphs = cleanParagraphs,
                        images = floorImages.images,
                        imageFallbackMap = floorImages.fallbackMap,
                    )
                    if (appendFloorIfFresh(floor, deduplicate = true)) {
                        removedQuotes += quotes
                        pageAddedFloors++
                    }
                }

                val isDuplicatePage = !isRefetchingPartiallyConsumedPage &&
                    !usedFallback &&
                    checkedFirstNodes > 0 &&
                    matchedExistingFirstNodes == checkedFirstNodes &&
                    pageAddedFloors == 0 &&
                    !stoppedEarlyForBatch
                if (isDuplicatePage) {
                    hasMore = false
                    break
                }

                loadedPages = maxOf(loadedPages, currentFetchPage)
                fetchedNetworkPages++

                val (parsedTotal, parsedHasNext) = HtmlParseUtils.parsePagination(doc, currentFetchPage)
                totalPages = maxOf(totalPages, parsedTotal, currentFetchPage)
                hasMore = parsedHasNext || currentFetchPage < totalPages
                nextPage = currentFetchPage + 1
            }

            val updatedStitchedText = if (addedParagraphs.isEmpty()) {
                detail.stitchedText
            } else if (detail.stitchedText.isEmpty()) {
                addedParagraphs.joinToString("\n\n")
            } else {
                buildString(detail.stitchedText.length + addedChars + addedParagraphs.size * 2 + 2) {
                    append(detail.stitchedText)
                    for (p in addedParagraphs) {
                        append("\n\n")
                        append(p)
                    }
                }
            }

            val parseDurationMs = SystemClock.elapsedRealtime() - parseStartMs
            detail.copy(
                images = allImages.toList(),
                imageFallbackMap = allFallbackMap,
                stitchedText = updatedStitchedText,
                paragraphs = allParagraphs,
                displayedCharCount = detail.displayedCharCount + addedChars,
                pendingAuthorFloors = queue.toList(),
                loadedAuthorPages = loadedPages,
                totalAuthorPages = maxOf(totalPages, loadedPages),
                hasMoreAuthorPages = hasMore && nextPage <= maxOf(totalPages, nextPage),
                nextPageToLoad = nextPage,
                usedFallbackAuthorFilter = usedFallback,
                hasCheckedTruncateFallback = checkedTruncate,
                displayedFloorCount = floorCount,
                removedQuoteCount = removedQuotes,
                diagnostics = latestDiagnostics.copy(parseDurationMs = parseDurationMs),
            )
        }
    }

    private fun parseImageGallery(
        doc: Document,
        tid: String,
        fid: Int,
        meta: ThreadMeta,
        baseUrl: String,
        diagnostics: NetworkDiagnostics,
    ): ThreadDetail {
        val firstContent = selectFirstFloorContent(doc)
        val detailImages = HtmlParseUtils.extractDetailImages(firstContent, baseUrl)
        val (paragraphs, removedQuotes) = HtmlParseUtils.extractCleanParagraphs(firstContent)

        return ThreadDetail(
            tid = tid,
            fid = fid,
            detailMode = DetailMode.IMAGE_GALLERY,
            title = meta.title,
            author = meta.author,
            authorUid = meta.authorUid,
            postDate = meta.postDate,
            images = detailImages.images,
            imageFallbackMap = detailImages.fallbackMap,
            stitchedText = paragraphs.joinToString("\n\n"),
            paragraphs = paragraphs,
            loadedAuthorPages = 1,
            totalAuthorPages = 1,
            hasMoreAuthorPages = false,
            nextPageToLoad = 2,
            usedFallbackAuthorFilter = false,
            hasCheckedTruncateFallback = true,
            displayedFloorCount = 1,
            removedQuoteCount = removedQuotes,
            btResources = emptyList(),
            diagnostics = diagnostics,
        )
    }

    private fun parseBtDownload(
        doc: Document,
        tid: String,
        fid: Int,
        meta: ThreadMeta,
        baseUrl: String,
        diagnostics: NetworkDiagnostics,
    ): ThreadDetail {
        val firstContent = selectFirstFloorContent(doc)
        val detailImages = HtmlParseUtils.extractDetailImages(firstContent, baseUrl)
        val (paragraphs, removedQuotes) = HtmlParseUtils.extractCleanParagraphs(firstContent)
        val btResources = extractBtResources(firstContent, fallbackTitle = meta.title)

        return ThreadDetail(
            tid = tid,
            fid = fid,
            detailMode = DetailMode.BT_DOWNLOAD,
            title = meta.title,
            author = meta.author,
            authorUid = meta.authorUid,
            postDate = meta.postDate,
            images = detailImages.images,
            imageFallbackMap = detailImages.fallbackMap,
            stitchedText = paragraphs.joinToString("\n\n"),
            paragraphs = paragraphs,
            loadedAuthorPages = 1,
            totalAuthorPages = 1,
            hasMoreAuthorPages = false,
            nextPageToLoad = 2,
            usedFallbackAuthorFilter = false,
            hasCheckedTruncateFallback = true,
            displayedFloorCount = 1,
            removedQuoteCount = removedQuotes,
            btResources = btResources,
            diagnostics = diagnostics,
        )
    }

    /**
     * 轻量收集当前页内所有有效楼主楼层的正文容器节点（不做深拷贝与正则清洗，用于支持页内早停与惰性续载）。
     */
    private fun collectFloorContentElements(
        doc: Document,
        filterByAuthorName: String?,
    ): List<Element> {
        val floorNodes = doc.select("div.t.t2")
        if (floorNodes.isNotEmpty()) {
            val result = ArrayList<Element>(floorNodes.size)
            for (floor in floorNodes) {
                val content = floor.selectFirst(CONTENT_SELECTOR) ?: continue
                if (!filterByAuthorName.isNullOrBlank()) {
                    val floorAuthor = extractFloorAuthor(floor)
                    if (!floorAuthor.equals(filterByAuthorName, ignoreCase = true)) {
                        continue
                    }
                }
                result.add(content)
            }
            return result
        }
        return doc.select(CONTENT_SELECTOR).toList()
    }

    private fun selectFirstFloorContent(doc: Document): Element? {
        val firstFloor = doc.selectFirst("div.t.t2")
        return firstFloor?.selectFirst(CONTENT_SELECTOR)
            ?: doc.selectFirst(CONTENT_SELECTOR)
    }

    private fun extractFloorAuthor(floor: Element): String {
        val raw = floor.selectFirst("th.r_two b, td.r_two b, .r_two b, th.r_two a, td.r_two a")
            ?.text()
            ?.trim()
            .orEmpty()
        return HtmlParseUtils.cleanAuthorName(raw)
    }

    internal fun extractBtResources(
        contentElement: Element?,
        fallbackTitle: String,
    ): List<BtResourceItem> {
        if (contentElement == null) return emptyList()

        val htmlText = contentElement.html()
        val plainText = contentElement.text()
        val torrentNamesInOrder = torrentFileNameRegex.findAll(plainText)
            .map { HtmlParseUtils.stripTorrentLabelPrefix(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()

        val foundHashes = LinkedHashMap<String, String?>()

        contentElement.select("a[href]").forEach { a ->
            val unwrapped = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
            val hash = extractRmdownHash(unwrapped) ?: extractRmdownHash(a.text())
            if (!hash.isNullOrBlank()) {
                val nearName = findTorrentNameNearText(a.text())
                    ?: findTorrentNameNearText(a.parent()?.text().orEmpty())
                if (!foundHashes.containsKey(hash) || foundHashes[hash].isNullOrBlank()) {
                    foundHashes[hash] = nearName
                }
            }
        }

        val combinedText = "$plainText\n${HtmlParseUtils.unwrapRedirectUrl(htmlText)}"
        rmdownHashRegex.findAll(combinedText).forEach { match ->
            val hash = match.groupValues[1].trim()
            if (hash.isNotBlank() && !foundHashes.containsKey(hash)) {
                foundHashes[hash] = null
            }
        }
        rawHashOnlyRegex.findAll(combinedText).forEach { match ->
            val hash = match.groupValues[1].trim()
            if (hash.isNotBlank() && !foundHashes.containsKey(hash)) {
                foundHashes[hash] = null
            }
        }

        return foundHashes.entries.mapIndexed { index, (hash, nearName) ->
            val cleanedRawName = HtmlParseUtils.stripTorrentLabelPrefix(
                nearName
                    ?: torrentNamesInOrder.getOrNull(index)
                    ?: torrentNamesInOrder.firstOrNull(),
            ).ifBlank { buildFallbackTorrentName(fallbackTitle, index) }

            val safeTorrentName = HtmlParseUtils.buildSafeTorrentFileName(
                rawName = cleanedRawName,
                fallbackTitle = fallbackTitle,
                index = index,
            )

            val offlineMagnet = deriveOfflineMagnet(hash)
            BtResourceItem(
                hash = hash,
                rmdownUrl = "https://www.rmdown.com/link.php?hash=$hash",
                torrentFileName = cleanedRawName,
                safeTorrentFileName = safeTorrentName,
                offlineMagnet = offlineMagnet,
            )
        }
    }

    private fun extractRmdownHash(text: String): String? {
        if (text.isBlank()) return null
        val unwrapped = HtmlParseUtils.unwrapRedirectUrl(text)
        rmdownHashRegex.find(unwrapped)?.groupValues?.getOrNull(1)?.let { return it }
        rawHashOnlyRegex.find(unwrapped)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    private fun findTorrentNameNearText(text: String): String? =
        torrentFileNameRegex.find(text)?.groupValues?.getOrNull(1)?.trim()

    private fun buildFallbackTorrentName(title: String, index: Int): String {
        val clean = title.trim().ifBlank { "download" }
        return if (index == 0) "$clean.torrent" else "${clean}_${index + 1}.torrent"
    }

    private fun deriveOfflineMagnet(hash: String): String? {
        val trimmed = hash.trim()
        if (trimmed.length < 43) return null
        val sha1Candidate = trimmed.drop(3).take(40)
        val isHex40 = sha1Candidate.length == 40 &&
            sha1Candidate.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        return if (isHex40) {
            "magnet:?xt=urn:btih:${sha1Candidate.lowercase()}"
        } else {
            "magnet:?xt=urn:btih:${trimmed.drop(3)}"
        }
    }

    private fun extractThreadMeta(
        rawHtml: String,
        doc: Document,
        fallbackTitle: String,
        fallbackAuthor: String,
        cachedAuthorUid: String?,
    ): ThreadMeta {
        val title = doc.selectFirst("h4.f16, h1, tr.tr1 th h4, .tpc_title")
            ?.text()
            ?.trim()
            ?.ifBlank { null }
            ?: doc.title()
                .substringBefore(" - ")
                .substringBefore(" |")
                .trim()
                .ifBlank { fallbackTitle }

        val firstFloor = doc.selectFirst("div.t.t2") ?: doc.selectFirst("table.t_one, div.t2") ?: doc.body()
        val floorAuthor = firstFloor?.let { extractFloorAuthor(it) }.orEmpty()
        val author = floorAuthor.ifBlank { HtmlParseUtils.cleanAuthorName(fallbackAuthor) }

        val uid = HtmlParseUtils.extractAuthorIdFromScript(rawHtml)
            ?: HtmlParseUtils.extractUidFromElement(firstFloor)
            ?: HtmlParseUtils.extractUidFromElement(doc.body())
            ?: cachedAuthorUid

        val postDate = postedTimeRegex.find(firstFloor?.text().orEmpty())
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?: postedTimeRegex.find(doc.body()?.text().orEmpty())
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
            ?: ""

        return ThreadMeta(
            title = title,
            author = author,
            authorUid = uid,
            postDate = postDate,
        )
    }

    private fun emptyDetail(
        tid: String,
        fid: Int,
        detailMode: DetailMode,
        title: String,
        author: String,
        authorUid: String?,
        diagnostics: NetworkDiagnostics,
    ): ThreadDetail = ThreadDetail(
        tid = tid,
        fid = fid,
        detailMode = detailMode,
        title = title,
        author = author,
        authorUid = authorUid,
        postDate = "",
        images = emptyList(),
        stitchedText = "",
        paragraphs = emptyList(),
        displayedCharCount = 0,
        pendingAuthorFloors = emptyList(),
        loadedAuthorPages = 0,
        totalAuthorPages = 0,
        hasMoreAuthorPages = false,
        nextPageToLoad = 2,
        usedFallbackAuthorFilter = false,
        hasCheckedTruncateFallback = true,
        displayedFloorCount = 0,
        removedQuoteCount = 0,
        btResources = emptyList(),
        diagnostics = diagnostics,
    )

    private data class ThreadMeta(
        val title: String,
        val author: String,
        val authorUid: String?,
        val postDate: String,
    )

    companion object {
        const val BATCH_TARGET_CHARS = 10_000
        const val SHORT_FIRST_PAGE_MIN_CHARS = 3_000
        const val DEFAULT_BATCH_PAGES = 3
        private const val LOCAL_QUEUE_SUFFICIENT_NUM = 6
        private const val LOCAL_QUEUE_SUFFICIENT_DEN = 10
        private const val MIN_PAGE_DELAY_MS = 250L
        private const val MAX_PAGE_DELAY_MS = 450L
        private const val CONTENT_SELECTOR = "div.tpc_content, div.tpc_cont, .tpc_cont, td.tpc_content"
    }
}
