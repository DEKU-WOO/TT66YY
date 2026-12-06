package com.tt66yy.reader.data.parser

import android.os.SystemClock
import com.tt66yy.reader.data.model.AuthorFloor
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.BtResourceItem
import com.tt66yy.reader.data.model.DetailMode
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.network.T66yHttpClient
import kotlinx.coroutines.delay
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import kotlin.random.Random

/**
 * 三模态帖子详情解析引擎：
 *
 * 1. IMAGE_GALLERY：纯看图模式（全量高清直链 + 深度去噪楼主文字说明）
 * 2. TEXT_READER：文学/技术只看楼主「首屏第 1 页秒进 + 本地楼层队列按 >= 20,000 字完整楼层切片」
 *    - 进入详情仅加载第 1 页立即渲染首屏，按完整楼层存入本地内存队列，绝不从单楼层中间硬截断；
 *    - 滚动接近末尾时调用 [loadNextAuthorChunk]，优先从本地队列 0 延迟秒拼 >= 20,000 字，
 *      队列不足时自动静默拉取后续页（并兼容 toread=2 超长帖截断自动降级为常规分页按层主名过滤）。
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
        return result.copy(
            diagnostics = result.diagnostics.copy(parseDurationMs = parseDurationMs),
        )
    }

    /**
     * 首屏第 1 页秒进：仅解析第 1 页全部楼主完整楼层，按 >= 20,000 字完整楼层切片展示，
     * 剩余完整楼层暂存至 [ThreadDetail.pendingFloorQueue] 供后续 0 延迟无缝追加。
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
        val page1Extract = extractAuthorFloorsFromDoc(
            doc = toreadPage1Doc,
            baseUrl = baseUrl,
            filterByAuthorName = null,
        )

        val displayedParagraphs = mutableListOf<String>()
        val displayedImages = LinkedHashSet<String>()
        val displayedFallbackMap = LinkedHashMap<String, String>()
        val pendingQueue = ArrayDeque<AuthorFloor>()
        var displayedChars = 0
        var displayedFloorCount = 0

        for (floor in page1Extract.floors) {
            if (displayedFloorCount == 0 || displayedChars < CHUNK_TARGET_CHARS) {
                displayedParagraphs.addAll(floor.paragraphs)
                displayedImages.addAll(floor.images)
                floor.imageFallbackMap.forEach { (primary, fallback) ->
                    displayedFallbackMap.putIfAbsent(primary, fallback)
                }
                displayedChars += floor.charCount
                displayedFloorCount++
            } else {
                pendingQueue.addLast(floor)
            }
        }

        val (toreadTotalPages, toreadHasNext) = HtmlParseUtils.parsePagination(toreadPage1Doc, 1)
        val estimatedTotalPages = maxOf(toreadTotalPages, if (toreadHasNext) 2 else 1)
        val mightBeTruncated = toreadTotalPages <= 1 && !toreadHasNext &&
            (fallbackReplyCount >= 8 || page1Extract.floors.size >= 5)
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
            pendingFloorQueue = pendingQueue.toList(),
            loadedAuthorPages = 1,
            totalAuthorPages = estimatedTotalPages,
            hasMoreAuthorPages = hasMorePages,
            nextPageToLoad = 2,
            usedFallbackAuthorFilter = false,
            hasCheckedTruncateFallback = !mightBeTruncated,
            fallbackReplyCount = fallbackReplyCount,
            relativeUrl = relativeUrl,
            authorFloorCount = displayedFloorCount,
            removedQuoteCount = page1Extract.removedQuoteCount,
            btResources = emptyList(),
            diagnostics = initialDiagnostics,
        )
    }

    /**
     * 按 >= 20,000 字完整楼层切片无缝追加下一批内容：
     * - 本地队列充足时 0 延迟秒拼；
     * - 队列不足时自动静默拉取后续页（兼容 toread=2 超长帖截断降级），直到本批新增 >= 20,000 字或无更多页。
     */
    suspend fun loadNextAuthorChunk(
        detail: ThreadDetail,
        targetChars: Int = CHUNK_TARGET_CHARS,
        maxNetworkPagesPerChunk: Int = DEFAULT_BATCH_PAGES,
    ): ThreadDetail {
        if (detail.detailMode != DetailMode.TEXT_READER || !detail.hasMoreTextToReveal) {
            return detail
        }

        val baseUrl = httpClient.activeBaseUrl
        val allParagraphs = detail.paragraphs.toMutableList()
        val allImages = LinkedHashSet(detail.images)
        val allFallbackMap = LinkedHashMap(detail.imageFallbackMap)
        val queue = ArrayDeque(detail.pendingFloorQueue)
        val existingFingerprints = HashSet<String>().apply {
            detail.paragraphs.takeLast(20).forEach { add(it.take(80)) }
        }

        var loadedPages = detail.loadedAuthorPages
        var totalPages = detail.totalAuthorPages
        var nextPage = detail.nextPageToLoad.coerceAtLeast(loadedPages + 1)
        var usedFallback = detail.usedFallbackAuthorFilter
        var checkedTruncate = detail.hasCheckedTruncateFallback
        var floorCount = detail.authorFloorCount
        var removedQuotes = detail.removedQuoteCount
        var latestDiagnostics = detail.diagnostics
        var hasMore = detail.hasMoreAuthorPages

        var addedChars = 0
        var fetchedNetworkPages = 0
        val parseStartMs = SystemClock.elapsedRealtime()

        fun drainQueueUpToTarget() {
            while (queue.isNotEmpty() && addedChars < targetChars) {
                val floor = queue.removeFirst()
                allParagraphs.addAll(floor.paragraphs)
                allImages.addAll(floor.images)
                floor.imageFallbackMap.forEach { (primary, fallback) ->
                    allFallbackMap.putIfAbsent(primary, fallback)
                }
                floor.paragraphs.forEach { existingFingerprints.add(it.take(80)) }
                addedChars += floor.charCount
                floorCount++
            }
        }

        // 1. 优先从本地内存楼层队列 0 延迟秒拼
        drainQueueUpToTarget()

        // 2. 若队列不足 20,000 字且站点仍有后续页，先处理延迟的 toread=2 截断探测
        if (addedChars < targetChars && hasMore && !checkedTruncate && !usedFallback && loadedPages == 1 && totalPages <= 1) {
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
                        val probeExtract = extractAuthorFloorsFromDoc(
                            doc = probeDoc,
                            baseUrl = baseUrl,
                            filterByAuthorName = null,
                        )
                        val freshFloors = probeExtract.floors.filter { floor ->
                            floor.paragraphs.any { it.take(80) !in existingFingerprints }
                        }
                        if (freshFloors.isNotEmpty()) {
                            toreadPage2Valid = true
                            latestDiagnostics = probeFetch.diagnostics
                            freshFloors.forEach { queue.addLast(it) }
                            removedQuotes += probeExtract.removedQuoteCount
                            loadedPages = 2
                            nextPage = 3
                            fetchedNetworkPages++
                            val (probeTotal, probeHasNext) = HtmlParseUtils.parsePagination(probeDoc, 2)
                            totalPages = maxOf(2, probeTotal)
                            hasMore = probeHasNext || totalPages > 2
                            drainQueueUpToTarget()
                        }
                    }

                    if (!toreadPage2Valid) {
                        usedFallback = true
                        val normalPage1Extract = extractAuthorFloorsFromDoc(
                            doc = normalDoc,
                            baseUrl = baseUrl,
                            filterByAuthorName = detail.author,
                        )
                        normalPage1Extract.floors
                            .filter { floor -> floor.paragraphs.any { it.take(80) !in existingFingerprints } }
                            .forEach { queue.addLast(it) }
                        totalPages = maxOf(normalTotalPages, 2)
                        loadedPages = 1
                        nextPage = 2
                        hasMore = totalPages > 1
                        drainQueueUpToTarget()
                    }
                } else {
                    hasMore = false
                }
            } else {
                hasMore = false
            }
        }

        // 3. 若仍不足 20,000 字且有后续页，继续拉取直到累计 >= 20,000 字或达到本轮网络页上限
        while (addedChars < targetChars && hasMore && fetchedNetworkPages < maxNetworkPagesPerChunk) {
            delay(Random.nextLong(MIN_PAGE_DELAY_MS, MAX_PAGE_DELAY_MS + 1))

            val pageUrl = if (usedFallback) {
                httpClient.buildUrl("read.php?tid=${detail.tid}&page=$nextPage", baseUrl)
            } else {
                httpClient.buildUrl("read.php?tid=${detail.tid}&toread=2&page=$nextPage", baseUrl)
            }

            val fetch = httpClient.getHtml(pageUrl)
            latestDiagnostics = fetch.diagnostics
            if (!fetch.isSuccessful || fetch.html.isBlank()) {
                break
            }

            val doc = Jsoup.parse(fetch.html)
            val pageExtract = extractAuthorFloorsFromDoc(
                doc = doc,
                baseUrl = baseUrl,
                filterByAuthorName = if (usedFallback) detail.author else null,
            )

            val allPageParagraphs = pageExtract.floors.flatMap { it.paragraphs }
            val isDuplicatePage = allPageParagraphs.isNotEmpty() &&
                allPageParagraphs.take(3).all { it.take(80) in existingFingerprints }
            if (isDuplicatePage && !usedFallback) {
                hasMore = false
                break
            }

            pageExtract.floors.forEach { floor ->
                val hasNew = floor.paragraphs.any { it.take(80) !in existingFingerprints } || floor.images.isNotEmpty()
                if (hasNew) {
                    queue.addLast(floor)
                }
            }
            removedQuotes += pageExtract.removedQuoteCount

            loadedPages++
            fetchedNetworkPages++

            val (parsedTotal, parsedHasNext) = HtmlParseUtils.parsePagination(doc, nextPage)
            totalPages = maxOf(totalPages, parsedTotal, nextPage)
            hasMore = parsedHasNext || nextPage < totalPages
            nextPage++

            drainQueueUpToTarget()
        }

        val parseDurationMs = SystemClock.elapsedRealtime() - parseStartMs
        return detail.copy(
            images = allImages.toList(),
            imageFallbackMap = allFallbackMap,
            stitchedText = allParagraphs.joinToString("\n\n"),
            paragraphs = allParagraphs,
            pendingFloorQueue = queue.toList(),
            loadedAuthorPages = loadedPages,
            totalAuthorPages = maxOf(totalPages, loadedPages),
            hasMoreAuthorPages = hasMore && nextPage <= maxOf(totalPages, nextPage),
            nextPageToLoad = nextPage,
            usedFallbackAuthorFilter = usedFallback,
            hasCheckedTruncateFallback = checkedTruncate,
            authorFloorCount = floorCount,
            removedQuoteCount = removedQuotes,
            diagnostics = latestDiagnostics.copy(parseDurationMs = parseDurationMs),
        )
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
            authorFloorCount = 1,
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
            authorFloorCount = 1,
            removedQuoteCount = removedQuotes,
            btResources = btResources,
            diagnostics = diagnostics,
        )
    }

    private fun extractAuthorFloorsFromDoc(
        doc: Document,
        baseUrl: String,
        filterByAuthorName: String?,
    ): PageFloorExtract {
        val floors = mutableListOf<AuthorFloor>()
        var removedQuotes = 0

        val floorNodes = doc.select("div.t.t2")
        if (floorNodes.isNotEmpty()) {
            for (floor in floorNodes) {
                val content = floor.selectFirst("div.tpc_content, div.tpc_cont, .tpc_cont, td.tpc_content")
                    ?: continue

                if (!filterByAuthorName.isNullOrBlank()) {
                    val floorAuthor = extractFloorAuthor(floor)
                    if (!floorAuthor.equals(filterByAuthorName, ignoreCase = true)) {
                        continue
                    }
                }

                val (cleanParagraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(content)
                val floorImages = HtmlParseUtils.extractDetailImages(content, baseUrl)
                if (cleanParagraphs.isNotEmpty() || floorImages.images.isNotEmpty()) {
                    floors.add(
                        AuthorFloor(
                            paragraphs = cleanParagraphs,
                            images = floorImages.images,
                            imageFallbackMap = floorImages.fallbackMap,
                        ),
                    )
                    removedQuotes += quotes
                }
            }
            return PageFloorExtract(floors = floors, removedQuoteCount = removedQuotes)
        }

        val contents = doc.select("div.tpc_content, div.tpc_cont, .tpc_cont, td.tpc_content")
        for (content in contents) {
            val (cleanParagraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(content)
            val floorImages = HtmlParseUtils.extractDetailImages(content, baseUrl)
            if (cleanParagraphs.isNotEmpty() || floorImages.images.isNotEmpty()) {
                floors.add(
                    AuthorFloor(
                        paragraphs = cleanParagraphs,
                        images = floorImages.images,
                        imageFallbackMap = floorImages.fallbackMap,
                    ),
                )
                removedQuotes += quotes
            }
        }
        return PageFloorExtract(floors = floors, removedQuoteCount = removedQuotes)
    }

    private fun selectFirstFloorContent(doc: Document): Element? {
        val firstFloor = doc.selectFirst("div.t.t2")
        return firstFloor?.selectFirst("div.tpc_content, div.tpc_cont, .tpc_cont, td.tpc_content")
            ?: doc.selectFirst("div.tpc_content, div.tpc_cont, .tpc_cont, td.tpc_content")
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
        pendingFloorQueue = emptyList(),
        loadedAuthorPages = 0,
        totalAuthorPages = 0,
        hasMoreAuthorPages = false,
        nextPageToLoad = 2,
        usedFallbackAuthorFilter = false,
        hasCheckedTruncateFallback = true,
        authorFloorCount = 0,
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

    private data class PageFloorExtract(
        val floors: List<AuthorFloor>,
        val removedQuoteCount: Int,
    )

    companion object {
        const val CHUNK_TARGET_CHARS = 20_000
        const val DEFAULT_BATCH_PAGES = 5
        private const val MIN_PAGE_DELAY_MS = 250L
        private const val MAX_PAGE_DELAY_MS = 450L
    }
}
