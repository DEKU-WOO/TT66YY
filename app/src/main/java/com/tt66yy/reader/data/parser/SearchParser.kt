package com.tt66yy.reader.data.parser

import android.os.SystemClock
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.model.SearchResult
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.network.T66yHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * 单版块搜索解析引擎：
 * - 强制锁定单版块 fid；
 * - 强制按主题发布时间逆序排列：orderway=postdate&asc=desc；
 * - 默认按全站当前编码 UTF-8 提交表单并支持 sid/searchid 翻页；
 * - 深入解析 PHPWind 提示框正文单元格（跳过纯标题“提示信息”与返回按钮），完整透传站点中文原话。
 */
class SearchParser(
    private val httpClient: T66yHttpClient,
) {
    private val sidRegex = Regex("""[?&](?:sid|searchid)=([a-zA-Z0-9_-]+)""", RegexOption.IGNORE_CASE)

    suspend fun searchInBoard(
        fid: Int,
        keyword: String,
        page: Int = 1,
        sid: String? = null,
    ): SearchResult {
        val board = BoardType.fromFid(fid)
        val trimmedKeyword = keyword.trim()
        val safePage = page.coerceAtLeast(1)

        if (trimmedKeyword.isBlank()) {
            return SearchResult(
                board = board,
                keyword = trimmedKeyword,
                currentPage = safePage,
                totalPages = 1,
                hasNextPage = false,
                searchSessionId = sid,
                threads = emptyList(),
                siteNotice = "请输入搜索关键词",
                diagnostics = NetworkDiagnostics(),
            )
        }

        val baseUrl = httpClient.activeBaseUrl
        val searchUrl = httpClient.buildUrl("search.php", baseUrl)
        val boardReferer = httpClient.buildUrl("thread0806.php?fid=$fid", baseUrl)

        val fetch = if (safePage > 1 && !sid.isNullOrBlank()) {
            val pageUrl = httpClient.buildUrl(
                "search.php?step=3&sid=$sid&page=$safePage&orderway=postdate&asc=desc",
                baseUrl,
            )
            httpClient.getHtml(pageUrl, referer = boardReferer)
        } else {
            // 草榴当前全站采用 UTF-8 编码，补全标准 PHPWind 搜索提交字段
            val formFields = linkedMapOf(
                "step" to "2",
                "keyword" to trimmedKeyword,
                "method" to "OR",
                "sch_area" to "0",
                "s_type" to "forum",
                "f_fid" to fid.toString(),
                "fid" to fid.toString(),
                "sch_time" to "all",
                "orderway" to "postdate",
                "asc" to "desc",
                "submit" to "提 交",
            )
            val postResult = httpClient.postFormHtml(
                url = searchUrl,
                formFields = formFields,
                formCharset = StandardCharsets.UTF_8,
                referer = boardReferer,
            )
            if (postResult.isSuccessful && postResult.html.isNotBlank()) {
                postResult
            } else {
                val encodedKw = URLEncoder.encode(trimmedKeyword, StandardCharsets.UTF_8.name())
                val getUrl = httpClient.buildUrl(
                    "search.php?step=2&keyword=$encodedKw&method=OR&sch_area=0&f_fid=$fid&fid=$fid&sch_time=all&orderway=postdate&asc=desc&page=$safePage",
                    baseUrl,
                )
                httpClient.getHtml(getUrl, referer = boardReferer)
            }
        }

        if (!fetch.isSuccessful || fetch.html.isBlank()) {
            return SearchResult(
                board = board,
                keyword = trimmedKeyword,
                currentPage = safePage,
                totalPages = safePage,
                hasNextPage = false,
                searchSessionId = sid,
                threads = emptyList(),
                siteNotice = fetch.diagnostics.errorMessage ?: "搜索请求失败",
                diagnostics = fetch.diagnostics,
            )
        }

        val parseStartMs = SystemClock.elapsedRealtime()
        val doc = Jsoup.parse(fetch.html)
        val extractedSid = extractSearchSessionId(fetch.diagnostics.finalUrl, doc) ?: sid
        val threads = parseSearchThreads(doc, fid)
        val siteNotice = if (threads.isEmpty()) extractSiteNotice(doc) else null
        val (totalPages, hasNextPage) = HtmlParseUtils.parsePagination(doc, safePage)
        val parseDurationMs = SystemClock.elapsedRealtime() - parseStartMs

        return SearchResult(
            board = board,
            keyword = trimmedKeyword,
            currentPage = safePage,
            totalPages = totalPages,
            hasNextPage = hasNextPage,
            searchSessionId = extractedSid,
            threads = threads,
            siteNotice = siteNotice,
            diagnostics = fetch.diagnostics.copy(parseDurationMs = parseDurationMs),
        )
    }

    private fun extractSearchSessionId(finalUrl: String, doc: Document): String? {
        sidRegex.find(finalUrl)?.groupValues?.getOrNull(1)?.let { return it }
        doc.select("div.pages a[href], td.pages a[href], a[href*=search.php]").forEach { a ->
            sidRegex.find(a.attr("href"))?.groupValues?.getOrNull(1)?.let { return it }
        }
        return null
    }

    private fun parseSearchThreads(doc: Document, fid: Int): List<ThreadSummary> {
        val rows = doc.select("tr.tr3.t_one, tr.tr3")
        val threads = mutableListOf<ThreadSummary>()
        val seenTids = HashSet<String>()

        for (row in rows) {
            val anchor = row.selectFirst("th a[href*=htm_data], th a[href*=read.php]")
                ?: row.selectFirst("td.tal a[href*=htm_data], td.tal a[href*=read.php]")
                ?: row.selectFirst("h3 a[href]")
                ?: row.selectFirst("a[href*=htm_data], a[href*=read.php]")
                ?: continue

            val href = anchor.attr("href").trim()
            if (href.contains("notice.php", ignoreCase = true)) continue
            val tid = HtmlParseUtils.extractTid(href) ?: continue
            val title = anchor.text().trim()
            if (title.isBlank()) continue

            val cells = row.select("> td, > th")
            val author = cells.firstOrNull { cell ->
                cell.selectFirst("a[href*=u.php], a[href*=profile.php], a.bl") != null
            }?.text()?.trim()?.ifBlank { "匿名" } ?: "匿名"

            val postDate = cells.map { it.text().trim() }
                .firstOrNull { text -> Regex("""\d{4}-\d{2}-\d{2}""").containsMatchIn(text) }
                ?: ""

            val replyCount = cells.mapNotNull { cell ->
                val txt = cell.text().trim()
                if (txt.matches(Regex("""^\d{1,6}$"""))) txt.toIntOrNull() else null
            }.firstOrNull() ?: 0

            if (seenTids.add(tid)) {
                threads.add(
                    ThreadSummary(
                        tid = tid,
                        fid = fid,
                        title = title,
                        relativeUrl = href.trimStart('/'),
                        author = author,
                        postDate = postDate,
                        replyCount = replyCount,
                    ),
                )
            }
        }
        return threads
    }

    /**
     * 深入解析 PHPWind 提示框真实正文（跳过纯标题“草榴社區 提示信息”与返回按钮文案），
     * 确保返回站点拒绝或无结果的完整中文原话。
     */
    internal fun extractSiteNotice(doc: Document): String {
        val cleanupButtonRegex = Regex(
            pattern = """(?:\[\s*)?(?:點擊這裏返回|点击这里返回|返回上一[頁页]|返回首[頁页]|如果您的瀏覽器沒有自動跳轉|如果您的浏览器没有自动跳转)[^\n]*""",
        )

        // 1. 优先定位表格中“提示信息”标题行的下一行正文单元格
        val tables = doc.select("table")
        for (table in tables) {
            val rows = table.select("> tbody > tr, > tr")
            val headerIdx = rows.indexOfFirst { tr ->
                val txt = tr.text().trim()
                txt.length <= 40 && (txt.contains("提示信息") || txt.contains("提示訊息"))
            }
            if (headerIdx >= 0) {
                val messageParts = rows.drop(headerIdx + 1)
                    .map { tr ->
                        val clone = tr.clone()
                        clone.select("script, style, input, button").remove()
                        clone.text()
                            .replace(cleanupButtonRegex, "")
                            .replace(Regex("\\s+"), " ")
                            .trim()
                    }
                    .filter { isMeaningfulNoticeText(it) }

                if (messageParts.isNotEmpty()) {
                    return messageParts.joinToString("\n").take(360)
                }
            }
        }

        // 2. 兼容 PHPWind 常见提示框单元格：tr.f_one td / div.f_one / td.f_one
        val noticeCells = doc.select("tr.f_one td, div.f_one, td.f_one, center")
        for (cell in noticeCells) {
            val clone = cell.clone()
            clone.select("script, style, input, button").remove()
            val cleaned = clone.text()
                .replace(cleanupButtonRegex, "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (isMeaningfulNoticeText(cleaned) && cleaned.length <= 360) {
                return cleaned
            }
        }

        // 3. 兜底从正文抓取包含核心提示词的完整句子
        val bodyText = doc.body()?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        val keywords = listOf(
            "沒有登錄", "没有登录", "尚未登錄", "尚未登录",
            "搜索時間間隔", "搜索时间间隔", "沒有找到相關內容", "没有找到相关内容",
            "權限", "权限", "登錄", "登录", "關鍵字", "关键字",
        )
        for (kw in keywords) {
            val idx = bodyText.indexOf(kw)
            if (idx >= 0) {
                val start = (idx - 30).coerceAtLeast(0)
                val end = (idx + 140).coerceAtMost(bodyText.length)
                val excerpt = bodyText.substring(start, end)
                    .replace(cleanupButtonRegex, "")
                    .trim()
                if (isMeaningfulNoticeText(excerpt)) {
                    return excerpt
                }
            }
        }

        return "未检索到匹配帖子（可展开下方原始诊断信息查看站点返回 HTML）"
    }

    private fun isMeaningfulNoticeText(text: String): Boolean {
        if (text.length < 4) return false
        val stripped = text.replace(Regex("""[\s\[\]【】()（）:：\-—]"""), "")
        val pureHeaders = setOf(
            "提示信息",
            "提示訊息",
            "草榴社區提示信息",
            "草榴社区提示信息",
            "返回上一頁",
            "返回上一页",
            "返回首頁",
            "返回首页",
        )
        if (stripped in pureHeaders) return false
        return true
    }
}
