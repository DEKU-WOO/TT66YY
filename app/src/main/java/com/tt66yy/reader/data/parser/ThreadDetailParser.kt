package com.tt66yy.reader.data.parser

import android.os.SystemClock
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
 * 三模态帖子详情解析引擎（真实 DOM + toread=2 双轨截断降级 + 每次最多 5 页分批续载）：
 *
 * 1. IMAGE_GALLERY：纯看图模式（全量高清直链 + 深度去噪楼主文字说明）
 * 2. TEXT_READER：文学/技术只看楼主多楼层无缝拼接
 *    - 使用草榴真实只看楼主接口 `read.php?tid=$tid&toread=2&page=$page`；
 *    - 从 `<script>` 提取 `var authorid = (\d+);` 作为 `authorUid`；
 *    - 每个楼层解析独立 `div.t.t2`（层主名自动清洗 `[樓主]`/`[楼主]`、底部 `Posted:` 时间、正文去噪与引用框剔除）；
 *    - 自动侦测站点 `toread=2` 超长帖截断第 1 页 Bug：试探 `toread=2&page=2` 无新增时自动降级常规分页按层主名严格过滤；
 *    - 单次分批上限 5 页（页间 250~450ms 随机延迟），提供 `loadMoreAuthorPages` 按需续载。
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

            DetailMode.TEXT_READER -> parseTextReaderStitched(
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
     * 按需续载只看楼主后续章节（默认每次最多 5 页，页间 250ms ~ 450ms 防风控延迟）。
     */
    suspend fun loadMoreAuthorPages(
        detail: ThreadDetail,
        maxBatchPages: Int = DEFAULT_BATCH_PAGES,
    ): ThreadDetail {
        if (detail.detailMode != DetailMode.TEXT_READER || !detail.hasMoreAuthorPages) {
            return detail
        }

        val baseUrl = httpClient.activeBaseUrl
        val batchLimit = maxBatchPages.coerceIn(1, 10)
        val allParagraphs = detail.paragraphs.toMutableList()
        val allImages = LinkedHashSet(detail.images)
        val existingFingerprints = HashSet<String>().apply {
            detail.paragraphs.takeLast(12).forEach { add(it.take(80)) }
        }

        var loadedPages = detail.loadedAuthorPages
        var totalPages = detail.totalAuthorPages
        var nextPage = detail.nextPageToLoad.coerceAtLeast(loadedPages + 1)
        var floorCount = detail.authorFloorCount
        var removedQuotes = detail.removedQuoteCount
        var latestDiagnostics = detail.diagnostics
        var hasMore = detail.hasMoreAuthorPages

        val parseStartMs = SystemClock.elapsedRealtime()
        var fetchedInBatch = 0

        while (fetchedInBatch < batchLimit && hasMore) {
            delay(Random.nextLong(MIN_PAGE_DELAY_MS, MAX_PAGE_DELAY_MS + 1))

            val pageUrl = if (detail.usedFallbackAuthorFilter) {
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
                filterByAuthorName = if (detail.usedFallbackAuthorFilter) detail.author else null,
            )

            // 防重复页保护（toread=2 某些边界页会回环返回第 1 页）
            val isDuplicatePage = pageExtract.paragraphs.isNotEmpty() &&
                pageExtract.paragraphs.take(3).all { it.take(80) in existingFingerprints }
            if (isDuplicatePage && !detail.usedFallbackAuthorFilter) {
                hasMore = false
                break
            }

            pageExtract.paragraphs.forEach { p ->
                allParagraphs.add(p)
                existingFingerprints.add(p.take(80))
            }
            allImages.addAll(pageExtract.images)
            floorCount += pageExtract.floorCount
            removedQuotes += pageExtract.removedQuoteCount

            loadedPages++
            fetchedInBatch++

            val (parsedTotal, parsedHasNext) = HtmlParseUtils.parsePagination(doc, nextPage)
            totalPages = maxOf(totalPages, parsedTotal, nextPage)
            hasMore = parsedHasNext || nextPage < totalPages
            nextPage++
        }

        val parseDurationMs = SystemClock.elapsedRealtime() - parseStartMs
        return detail.copy(
            images = allImages.toList(),
            stitchedText = allParagraphs.joinToString("\n\n"),
            paragraphs = allParagraphs,
            loadedAuthorPages = loadedPages,
            totalAuthorPages = maxOf(totalPages, loadedPages),
            hasMoreAuthorPages = hasMore && nextPage <= maxOf(totalPages, nextPage),
            nextPageToLoad = nextPage,
            authorFloorCount = floorCount,
            removedQuoteCount = removedQuotes,
            diagnostics = latestDiagnostics.copy(parseDurationMs = parseDurationMs),
        )
    }

    /**
     * 模态一：纯看图模式
     */
    private fun parseImageGallery(
        doc: Document,
        tid: String,
        fid: Int,
        meta: ThreadMeta,
        baseUrl: String,
        diagnostics: NetworkDiagnostics,
    ): ThreadDetail {
        val firstContent = selectFirstFloorContent(doc)
        val images = HtmlParseUtils.extractContentImages(firstContent, baseUrl)
        val (paragraphs, removedQuotes) = HtmlParseUtils.extractCleanParagraphs(firstContent)

        return ThreadDetail(
            tid = tid,
            fid = fid,
            detailMode = DetailMode.IMAGE_GALLERY,
            title = meta.title,
            author = meta.author,
            authorUid = meta.authorUid,
            postDate = meta.postDate,
            images = images,
            stitchedText = paragraphs.joinToString("\n\n"),
            paragraphs = paragraphs,
            loadedAuthorPages = 1,
            totalAuthorPages = 1,
            hasMoreAuthorPages = false,
            nextPageToLoad = 2,
            usedFallbackAuthorFilter = false,
            authorFloorCount = 1,
            removedQuoteCount = removedQuotes,
            btResources = emptyList(),
            diagnostics = diagnostics,
        )
    }

    /**
     * 模态三：BT 下载区模式（预览图 + 双通道提取 rmdown / .torrent / safeTorrentFileName / 0ms 离线磁力）
     */
    private fun parseBtDownload(
        doc: Document,
        tid: String,
        fid: Int,
        meta: ThreadMeta,
        baseUrl: String,
        diagnostics: NetworkDiagnostics,
    ): ThreadDetail {
        val firstContent = selectFirstFloorContent(doc)
        val images = HtmlParseUtils.extractContentImages(firstContent, baseUrl)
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
            images = images,
            stitchedText = paragraphs.joinToString("\n\n"),
            paragraphs = paragraphs,
            loadedAuthorPages = 1,
            totalAuthorPages = 1,
            hasMoreAuthorPages = false,
            nextPageToLoad = 2,
            usedFallbackAuthorFilter = false,
            authorFloorCount = 1,
            removedQuoteCount = removedQuotes,
            btResources = btResources,
            diagnostics = diagnostics,
        )
    }

    /**
     * 模态二：文学/技术只看楼主双轨拼接（每次最多 5 页）：
     * - 轨道 A：优先使用 `read.php?tid=$tid&toread=2&page=N`；
     * - 截断侦测与轨道 B 降级：若 `toread=2` 第 1 页分页异常丢失且常规页数 > 1，
     *   试探 `toread=2&page=2` 无新增或重复时自动降级为常规分页 `read.php?tid=$tid&page=N` 按层主名严格筛选。
     */
    private suspend fun parseTextReaderStitched(
        toreadPage1Doc: Document,
        tid: String,
        fid: Int,
        relativeUrl: String?,
        fallbackReplyCount: Int,
        meta: ThreadMeta,
        baseUrl: String,
        initialDiagnostics: NetworkDiagnostics,
    ): ThreadDetail {
        val allParagraphs = mutableListOf<String>()
        val allImages = LinkedHashSet<String>()
        val seenFingerprints = HashSet<String>()
        var totalFloorCount = 0
        var totalRemovedQuotes = 0
        var latestDiagnostics = initialDiagnostics

        // 1. 解析 toread=2 第 1 页全部楼主楼层
        val page1Extract = extractAuthorFloorsFromDoc(
            doc = toreadPage1Doc,
            baseUrl = baseUrl,
            filterByAuthorName = null,
        )
        page1Extract.paragraphs.forEach { p ->
            allParagraphs.add(p)
            seenFingerprints.add(p.take(80))
        }
        allImages.addAll(page1Extract.images)
        totalFloorCount += page1Extract.floorCount
        totalRemovedQuotes += page1Extract.removedQuoteCount

        val (toreadTotalPages, toreadHasNext) = HtmlParseUtils.parsePagination(toreadPage1Doc, 1)
        var usedFallback = false
        var loadedPages = 1
        var estimatedTotalPages = maxOf(toreadTotalPages, if (toreadHasNext) 2 else 1)
        var nextPageToLoad = 2
        var hasMorePages = toreadHasNext || estimatedTotalPages > 1

        // 2. 侦测站点 toread=2 超长帖截断 Bug（第 1 页丢失分页栏）
        if (toreadTotalPages <= 1 && !toreadHasNext) {
            val shouldProbeNormal = fallbackReplyCount >= 8 || page1Extract.floorCount >= 5
            val normalPage1Url = httpClient.buildUrl(
                relativeUrl?.takeIf { it.isNotBlank() } ?: "read.php?tid=$tid&page=1",
                baseUrl,
            )
            if (shouldProbeNormal) {
                delay(Random.nextLong(MIN_PAGE_DELAY_MS, MAX_PAGE_DELAY_MS + 1))
                val normalFetch = httpClient.getHtml(normalPage1Url)
                if (normalFetch.isSuccessful && normalFetch.html.isNotBlank()) {
                    val normalDoc = Jsoup.parse(normalFetch.html)
                    val (normalTotalPages, normalHasNext) = HtmlParseUtils.parsePagination(normalDoc, 1)
                    if (normalTotalPages > 1 || normalHasNext) {
                        // 先试探 toread=2&page=2
                        delay(Random.nextLong(MIN_PAGE_DELAY_MS, MAX_PAGE_DELAY_MS + 1))
                        val probeUrl = httpClient.buildUrl("read.php?tid=$tid&toread=2&page=2", baseUrl)
                        val probeFetch = httpClient.getHtml(probeUrl)
                        var toreadPage2Valid = false

                        if (probeFetch.isSuccessful && probeFetch.html.isNotBlank()) {
                            val probeDoc = Jsoup.parse(probeFetch.html)
                            val probeExtract = extractAuthorFloorsFromDoc(
                                doc = probeDoc,
                                baseUrl = baseUrl,
                                filterByAuthorName = null,
                            )
                            val hasFreshContent = probeExtract.paragraphs.any { it.take(80) !in seenFingerprints }
                            if (probeExtract.floorCount > 0 && hasFreshContent) {
                                toreadPage2Valid = true
                                latestDiagnostics = probeFetch.diagnostics
                                probeExtract.paragraphs.forEach { p ->
                                    allParagraphs.add(p)
                                    seenFingerprints.add(p.take(80))
                                }
                                allImages.addAll(probeExtract.images)
                                totalFloorCount += probeExtract.floorCount
                                totalRemovedQuotes += probeExtract.removedQuoteCount
                                loadedPages = 2
                                nextPageToLoad = 3
                                val (probeTotal, probeHasNext) = HtmlParseUtils.parsePagination(probeDoc, 2)
                                estimatedTotalPages = maxOf(2, probeTotal)
                                hasMorePages = probeHasNext || estimatedTotalPages > 2
                            }
                        }

                        if (!toreadPage2Valid) {
                            // 触发自动降级：常规分页模式，按 1 楼层主名严格筛选楼主楼层
                            usedFallback = true
                            // 若常规第 1 页包含第 1 页未覆盖的楼主楼层，补充进去
                            val normalPage1AuthorExtract = extractAuthorFloorsFromDoc(
                                doc = normalDoc,
                                baseUrl = baseUrl,
                                filterByAuthorName = meta.author,
                            )
                            normalPage1AuthorExtract.paragraphs.forEach { p ->
                                if (p.take(80) !in seenFingerprints) {
                                    allParagraphs.add(p)
                                    seenFingerprints.add(p.take(80))
                                }
                            }
                            allImages.addAll(normalPage1AuthorExtract.images)
                            estimatedTotalPages = maxOf(normalTotalPages, 2)
                            loadedPages = 1
                            nextPageToLoad = 2
                            hasMorePages = estimatedTotalPages > 1
                        }
                    }
                }
            }
        }

        // 3. 按当前轨道继续拉取至本批上限（单次最多 5 页，页间 250~450ms 延迟）
        while (hasMorePages && loadedPages < DEFAULT_BATCH_PAGES) {
            delay(Random.nextLong(MIN_PAGE_DELAY_MS, MAX_PAGE_DELAY_MS + 1))

            val pageUrl = if (usedFallback) {
                httpClient.buildUrl("read.php?tid=$tid&page=$nextPageToLoad", baseUrl)
            } else {
                httpClient.buildUrl("read.php?tid=$tid&toread=2&page=$nextPageToLoad", baseUrl)
            }

            val nextFetch = httpClient.getHtml(pageUrl)
            latestDiagnostics = nextFetch.diagnostics
            if (!nextFetch.isSuccessful || nextFetch.html.isBlank()) {
                break
            }

            val nextDoc = Jsoup.parse(nextFetch.html)
            val extract = extractAuthorFloorsFromDoc(
                doc = nextDoc,
                baseUrl = baseUrl,
                filterByAuthorName = if (usedFallback) meta.author else null,
            )

            // 非降级模式下若出现回环重复页则停止
            val isDuplicate = extract.paragraphs.isNotEmpty() &&
                extract.paragraphs.take(3).all { it.take(80) in seenFingerprints }
            if (isDuplicate && !usedFallback) {
                hasMorePages = false
                break
            }

            extract.paragraphs.forEach { p ->
                allParagraphs.add(p)
                seenFingerprints.add(p.take(80))
            }
            allImages.addAll(extract.images)
            totalFloorCount += extract.floorCount
            totalRemovedQuotes += extract.removedQuoteCount

            val (parsedTotal, parsedHasNext) = HtmlParseUtils.parsePagination(nextDoc, nextPageToLoad)
            estimatedTotalPages = maxOf(estimatedTotalPages, parsedTotal, nextPageToLoad)
            loadedPages++
            hasMorePages = parsedHasNext || nextPageToLoad < estimatedTotalPages
            nextPageToLoad++
        }

        return ThreadDetail(
            tid = tid,
            fid = fid,
            detailMode = DetailMode.TEXT_READER,
            title = meta.title,
            author = meta.author,
            authorUid = meta.authorUid,
            postDate = meta.postDate,
            images = allImages.toList(),
            stitchedText = allParagraphs.joinToString("\n\n"),
            paragraphs = allParagraphs,
            loadedAuthorPages = loadedPages,
            totalAuthorPages = maxOf(estimatedTotalPages, loadedPages),
            hasMoreAuthorPages = hasMorePages,
            nextPageToLoad = nextPageToLoad,
            usedFallbackAuthorFilter = usedFallback,
            authorFloorCount = totalFloorCount,
            removedQuoteCount = totalRemovedQuotes,
            btResources = emptyList(),
            diagnostics = latestDiagnostics,
        )
    }

    /**
     * 解析单页中所有独立的 `div.t.t2` 楼层容器：
     * - 当 `filterByAuthorName != null` 时（降级模式），严格按清洗后的层主名 == 1 楼作者名筛选；
     * - 当 `filterByAuthorName == null` 时（`toread=2` 模式），收集所有有效楼层。
     */
    private fun extractAuthorFloorsFromDoc(
        doc: Document,
        baseUrl: String,
        filterByAuthorName: String?,
    ): PageFloorExtract {
        val paragraphs = mutableListOf<String>()
        val images = LinkedHashSet<String>()
        var floorCount = 0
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
                val floorImages = HtmlParseUtils.extractContentImages(content, baseUrl)
                if (cleanParagraphs.isNotEmpty() || floorImages.isNotEmpty()) {
                    paragraphs.addAll(cleanParagraphs)
                    images.addAll(floorImages)
                    floorCount++
                    removedQuotes += quotes
                }
            }
            return PageFloorExtract(
                paragraphs = paragraphs,
                images = images.toList(),
                floorCount = floorCount,
                removedQuoteCount = removedQuotes,
            )
        }

        // 极端结构兜底：直接扫描页面内的正文容器
        val contents = doc.select("div.tpc_content, div.tpc_cont, .tpc_cont, td.tpc_content")
        for (content in contents) {
            val (cleanParagraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(content)
            val floorImages = HtmlParseUtils.extractContentImages(content, baseUrl)
            if (cleanParagraphs.isNotEmpty() || floorImages.isNotEmpty()) {
                paragraphs.addAll(cleanParagraphs)
                images.addAll(floorImages)
                floorCount++
                removedQuotes += quotes
            }
        }
        return PageFloorExtract(
            paragraphs = paragraphs,
            images = images.toList(),
            floorCount = floorCount,
            removedQuoteCount = removedQuotes,
        )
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

    /**
     * 双通道提取 BT 下载资源（同步生成 safeTorrentFileName 供阶段四直接复用）。
     */
    internal fun extractBtResources(
        contentElement: Element?,
        fallbackTitle: String,
    ): List<BtResourceItem> {
        if (contentElement == null) return emptyList()

        val htmlText = contentElement.html()
        val plainText = contentElement.text()
        val torrentNamesInOrder = torrentFileNameRegex.findAll(plainText)
            .map { it.groupValues[1].trim() }
            .distinct()
            .toList()

        val foundHashes = LinkedHashMap<String, String?>()

        // 通道一：<a> 标签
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

        // 通道二：纯文本与原始 HTML 扫描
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
            val rawTorrentName = nearName
                ?: torrentNamesInOrder.getOrNull(index)
                ?: torrentNamesInOrder.firstOrNull()
                ?: buildFallbackTorrentName(fallbackTitle, index)

            val safeTorrentName = HtmlParseUtils.buildSafeTorrentFileName(
                rawName = rawTorrentName,
                fallbackTitle = fallbackTitle,
                index = index,
            )

            val offlineMagnet = deriveOfflineMagnet(hash)
            BtResourceItem(
                hash = hash,
                rmdownUrl = "https://www.rmdown.com/link.php?hash=$hash",
                torrentFileName = rawTorrentName,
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

        // 优先从页面顶部 <script> 提取真实 `var authorid = (\d+);`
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
        loadedAuthorPages = 0,
        totalAuthorPages = 0,
        hasMoreAuthorPages = false,
        nextPageToLoad = 2,
        usedFallbackAuthorFilter = false,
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
        val paragraphs: List<String>,
        val images: List<String>,
        val floorCount: Int,
        val removedQuoteCount: Int,
    )

    companion object {
        const val DEFAULT_BATCH_PAGES = 5
        private const val MIN_PAGE_DELAY_MS = 250L
        private const val MAX_PAGE_DELAY_MS = 450L
    }
}
