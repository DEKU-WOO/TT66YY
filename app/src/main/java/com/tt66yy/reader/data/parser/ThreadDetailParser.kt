package com.tt66yy.reader.data.parser

import android.os.SystemClock
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.BtResourceItem
import com.tt66yy.reader.data.model.DetailMode
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.network.T66yHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * 三模态帖子详情解析引擎：
 * 1. IMAGE_GALLERY：纯看图模式（全量高清直链 + 楼主文字说明）
 * 2. TEXT_READER：文学/技术只看楼主多页无缝拼接（自动翻页上限 15 页 + 强力引用框去噪统计）
 * 3. BT_DOWNLOAD：看图 + BT 下载区双通道解析（rmdown 还原 + .torrent 文件名 + 0ms 离线磁力派生）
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
    private val postedTimeRegex = Regex("""Posted:\s*([0-9]{4}-[0-9]{2}-[0-9]{2}\s+[0-9]{2}:[0-9]{2})""")

    suspend fun fetchThreadDetail(
        tid: String,
        fid: Int,
        relativeUrl: String? = null,
        fallbackTitle: String = "",
        fallbackAuthor: String = "",
        cachedAuthorUid: String? = null,
    ): ThreadDetail {
        val board = BoardType.fromFid(fid)
        val detailMode = board.detailMode
        val baseUrl = httpClient.activeBaseUrl

        // 若是只看楼主模式且已有缓存 uid，优先直接请求只看楼主第 1 页以减少往返
        val entryUrl = if (detailMode == DetailMode.TEXT_READER && !cachedAuthorUid.isNullOrBlank()) {
            httpClient.buildUrl("read.php?tid=$tid&uid=$cachedAuthorUid&page=1", baseUrl)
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
                author = fallbackAuthor,
                authorUid = cachedAuthorUid,
                diagnostics = firstFetch.diagnostics,
            )
        }

        val parseStartMs = SystemClock.elapsedRealtime()
        val firstDoc = Jsoup.parse(firstFetch.html)
        val meta = extractThreadMeta(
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
                initialDoc = firstDoc,
                initialWasAuthorOnly = detailMode == DetailMode.TEXT_READER && !cachedAuthorUid.isNullOrBlank(),
                tid = tid,
                fid = fid,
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
        val firstContent = selectFloorContents(doc).firstOrNull()
        val images = HtmlParseUtils.extractContentImages(firstContent, baseUrl)
        val (paragraphs, removedQuotes) = HtmlParseUtils.extractCleanParagraphs(firstContent)

        return ThreadDetail(
            tid = tid,
            fid = fid,
            detailMode = DetailMode.IMAGE_GALLERY,
            title = meta.title,
            author = meta.author,
            authorUid = meta.authorUid,
            postTime = meta.postTime,
            images = images,
            stitchedText = paragraphs.joinToString("\n\n"),
            paragraphs = paragraphs,
            loadedAuthorPages = 1,
            totalAuthorPages = 1,
            hasMoreAuthorPages = false,
            removedQuoteCount = removedQuotes,
            btResources = emptyList(),
            diagnostics = diagnostics,
        )
    }

    /**
     * 模态三：BT 下载区模式（预览图 + 双通道提取 rmdown / .torrent / 0ms 离线磁力）
     */
    private fun parseBtDownload(
        doc: Document,
        tid: String,
        fid: Int,
        meta: ThreadMeta,
        baseUrl: String,
        diagnostics: NetworkDiagnostics,
    ): ThreadDetail {
        val firstContent = selectFloorContents(doc).firstOrNull()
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
            postTime = meta.postTime,
            images = images,
            stitchedText = paragraphs.joinToString("\n\n"),
            paragraphs = paragraphs,
            loadedAuthorPages = 1,
            totalAuthorPages = 1,
            hasMoreAuthorPages = false,
            removedQuoteCount = removedQuotes,
            btResources = btResources,
            diagnostics = diagnostics,
        )
    }

    /**
     * 模态二：文学/技术只看楼主多页无缝拼接（上限 15 页）。
     */
    private suspend fun parseTextReaderStitched(
        initialDoc: Document,
        initialWasAuthorOnly: Boolean,
        tid: String,
        fid: Int,
        meta: ThreadMeta,
        baseUrl: String,
        initialDiagnostics: NetworkDiagnostics,
    ): ThreadDetail {
        val allParagraphs = mutableListOf<String>()
        val allImages = LinkedHashSet<String>()
        var totalRemovedQuotes = 0
        var latestDiagnostics = initialDiagnostics

        val uid = meta.authorUid
        if (!uid.isNullOrBlank()) {
            // 若首次请求不是只看楼主页，则切到 read.php?tid=$tid&uid=$uid&page=1
            val page1Doc: Document = if (initialWasAuthorOnly) {
                initialDoc
            } else {
                val authorPage1Url = httpClient.buildUrl("read.php?tid=$tid&uid=$uid&page=1", baseUrl)
                val fetch1 = httpClient.getHtml(authorPage1Url)
                if (fetch1.isSuccessful && fetch1.html.isNotBlank()) {
                    latestDiagnostics = fetch1.diagnostics
                    Jsoup.parse(fetch1.html)
                } else {
                    // 回退使用初始页面并按作者名过滤楼层
                    return parseAuthorFloorsFallback(
                        doc = initialDoc,
                        tid = tid,
                        fid = fid,
                        meta = meta,
                        baseUrl = baseUrl,
                        diagnostics = initialDiagnostics,
                    )
                }
            }

            // 收集第 1 页所有楼主楼层
            collectAllFloors(page1Doc, baseUrl, allParagraphs, allImages).also { totalRemovedQuotes += it }

            val (parsedTotalPages, hasNextFromPage1) = HtmlParseUtils.parsePagination(page1Doc, 1)
            val estimatedTotalPages = maxOf(parsedTotalPages, if (hasNextFromPage1) 2 else 1)
            var loadedPages = 1
            var currentPage = 1
            var hasNext = hasNextFromPage1

            while (hasNext && loadedPages < MAX_AUTO_STITCH_PAGES) {
                val nextPage = currentPage + 1
                val nextUrl = httpClient.buildUrl("read.php?tid=$tid&uid=$uid&page=$nextPage", baseUrl)
                val nextFetch = httpClient.getHtml(nextUrl)
                if (!nextFetch.isSuccessful || nextFetch.html.isBlank()) {
                    break
                }
                val nextDoc = Jsoup.parse(nextFetch.html)
                val beforeSize = allParagraphs.size
                totalRemovedQuotes += collectAllFloors(nextDoc, baseUrl, allParagraphs, allImages)
                loadedPages++
                currentPage = nextPage

                val (nextTotal, nextHasMore) = HtmlParseUtils.parsePagination(nextDoc, nextPage)
                hasNext = nextHasMore && nextPage < maxOf(nextTotal, estimatedTotalPages)
                if (allParagraphs.size == beforeSize && nextPage >= nextTotal) {
                    break
                }
            }

            val finalTotalPages = maxOf(estimatedTotalPages, loadedPages)
            val hasMoreAuthorPages = finalTotalPages > loadedPages || hasNext

            return ThreadDetail(
                tid = tid,
                fid = fid,
                detailMode = DetailMode.TEXT_READER,
                title = meta.title,
                author = meta.author,
                authorUid = uid,
                postTime = meta.postTime,
                images = allImages.toList(),
                stitchedText = allParagraphs.joinToString("\n\n"),
                paragraphs = allParagraphs,
                loadedAuthorPages = loadedPages,
                totalAuthorPages = finalTotalPages,
                hasMoreAuthorPages = hasMoreAuthorPages,
                removedQuoteCount = totalRemovedQuotes,
                btResources = emptyList(),
                diagnostics = latestDiagnostics,
            )
        }

        // 未能提取到 uid 时，优雅回退解析当前 HTML 并按用户名匹配楼主楼层
        return parseAuthorFloorsFallback(
            doc = initialDoc,
            tid = tid,
            fid = fid,
            meta = meta,
            baseUrl = baseUrl,
            diagnostics = initialDiagnostics,
        )
    }

    private fun parseAuthorFloorsFallback(
        doc: Document,
        tid: String,
        fid: Int,
        meta: ThreadMeta,
        baseUrl: String,
        diagnostics: NetworkDiagnostics,
    ): ThreadDetail {
        val allParagraphs = mutableListOf<String>()
        val allImages = LinkedHashSet<String>()
        var removedQuotes = 0

        val floorTables = doc.select("div.t.t2, table.t_one, div.t2")
        var matchedAny = false
        for (floor in floorTables) {
            val floorAuthor = floor.selectFirst("th.r_two b, td.r_two b, b a, .r_two a")?.text()?.trim().orEmpty()
            val content = floor.selectFirst("div.tpc_content, div.tpc_cont, td.tpc_content") ?: continue
            if (meta.author.isBlank() || floorAuthor.equals(meta.author, ignoreCase = true) || !matchedAny) {
                matchedAny = true
                val (paragraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(content)
                allParagraphs.addAll(paragraphs)
                removedQuotes += quotes
                allImages.addAll(HtmlParseUtils.extractContentImages(content, baseUrl))
            }
        }

        if (!matchedAny) {
            val firstContent = selectFloorContents(doc).firstOrNull()
            val (paragraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(firstContent)
            allParagraphs.addAll(paragraphs)
            removedQuotes += quotes
            allImages.addAll(HtmlParseUtils.extractContentImages(firstContent, baseUrl))
        }

        return ThreadDetail(
            tid = tid,
            fid = fid,
            detailMode = DetailMode.TEXT_READER,
            title = meta.title,
            author = meta.author,
            authorUid = meta.authorUid,
            postTime = meta.postTime,
            images = allImages.toList(),
            stitchedText = allParagraphs.joinToString("\n\n"),
            paragraphs = allParagraphs,
            loadedAuthorPages = 1,
            totalAuthorPages = 1,
            hasMoreAuthorPages = false,
            removedQuoteCount = removedQuotes,
            btResources = emptyList(),
            diagnostics = diagnostics,
        )
    }

    private fun collectAllFloors(
        doc: Document,
        baseUrl: String,
        paragraphSink: MutableList<String>,
        imageSink: MutableSet<String>,
    ): Int {
        var removedQuotes = 0
        val contents = selectFloorContents(doc)
        for (content in contents) {
            val (paragraphs, quotes) = HtmlParseUtils.extractCleanParagraphs(content)
            paragraphSink.addAll(paragraphs)
            removedQuotes += quotes
            imageSink.addAll(HtmlParseUtils.extractContentImages(content, baseUrl))
        }
        return removedQuotes
    }

    private fun selectFloorContents(doc: Document): List<Element> {
        val primary = doc.select("div.tpc_content")
        if (primary.isNotEmpty()) return primary
        val secondary = doc.select("div.tpc_cont, .tpc_cont")
        if (secondary.isNotEmpty()) return secondary
        return doc.select("td.tpc_content")
    }

    /**
     * 双通道提取 BT 下载资源：
     * - 通道一：遍历 `<a>` 标签 href（自动解码 viidii / redircdn 及 `______` 替换）
     * - 通道二：扫描正文纯文本中的裸 rmdown 链接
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
            val torrentName = nearName
                ?: torrentNamesInOrder.getOrNull(index)
                ?: torrentNamesInOrder.firstOrNull()
                ?: buildFallbackTorrentName(fallbackTitle, index)

            val offlineMagnet = deriveOfflineMagnet(hash)
            BtResourceItem(
                hash = hash,
                rmdownUrl = "https://www.rmdown.com/link.php?hash=$hash",
                torrentFileName = torrentName,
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
        val clean = title.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "download" }
        return if (index == 0) "$clean.torrent" else "${clean}_${index + 1}.torrent"
    }

    private fun deriveOfflineMagnet(hash: String): String? {
        val trimmed = hash.trim()
        if (trimmed.length < 43) return null
        val sha1Candidate = trimmed.drop(3).take(40)
        val isHex40 = sha1Candidate.length == 40 && sha1Candidate.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        return if (isHex40) {
            "magnet:?xt=urn:btih:${sha1Candidate.lowercase()}"
        } else {
            // 仍按长度 >= 43 约定派生（保留 drop(3) 兼容）
            "magnet:?xt=urn:btih:${trimmed.drop(3)}"
        }
    }

    private fun extractThreadMeta(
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

        val firstFloor = doc.selectFirst("div.t.t2, table.t_one, div.t2") ?: doc.body()
        val author = firstFloor?.selectFirst("th.r_two b, td.r_two b, .r_two b")
            ?.text()
            ?.trim()
            ?.ifBlank { null }
            ?: fallbackAuthor

        val uid = HtmlParseUtils.extractUidFromElement(firstFloor)
            ?: HtmlParseUtils.extractUidFromElement(doc.body())
            ?: cachedAuthorUid

        val postTime = postedTimeRegex.find(firstFloor?.text().orEmpty())
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?: ""

        return ThreadMeta(
            title = title,
            author = author,
            authorUid = uid,
            postTime = postTime,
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
        postTime = "",
        images = emptyList(),
        stitchedText = "",
        paragraphs = emptyList(),
        loadedAuthorPages = 0,
        totalAuthorPages = 0,
        hasMoreAuthorPages = false,
        removedQuoteCount = 0,
        btResources = emptyList(),
        diagnostics = diagnostics,
    )

    private data class ThreadMeta(
        val title: String,
        val author: String,
        val authorUid: String?,
        val postTime: String,
    )

    companion object {
        const val MAX_AUTO_STITCH_PAGES = 15
    }
}
