package com.tt66yy.reader.data.parser

import android.os.SystemClock
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.SearchResult
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.network.T66yHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.nio.charset.Charset

/**
 * 单版块搜索解析引擎：
 * - 强制锁定单版块 fid；
 * - 强制按主题发布时间逆序排列：orderway=postdate&asc=desc；
 * - 兼容 PHPWind POST 表单编码与 sid/searchid 翻页；
 * - 优雅识别并透传站点限制提示框（未登录、搜索间隔、无结果等），绝不静默吞错。
 */
class SearchParser(
    private val httpClient: T66yHttpClient,
) {
    private val sidRegex = Regex("""[?&](?:sid|searchid)=([a-zA-Z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val digitsRegex = Regex("""\d+""")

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
                diagnostics = com.tt66yy.reader.data.model.NetworkDiagnostics(),
            )
        }

        val baseUrl = httpClient.activeBaseUrl
        val searchUrl = httpClient.buildUrl("search.php", baseUrl)

        val fetch = if (safePage > 1 && !sid.isNullOrBlank()) {
            val pageUrl = httpClient.buildUrl(
                "search.php?step=3&sid=$sid&page=$safePage&orderway=postdate&asc=desc",
                baseUrl,
            )
            httpClient.getHtml(pageUrl, referer = searchUrl)
        } else {
            // PHPWind 经典搜索接口优先按 GB18030 提交表单
            val formFields = linkedMapOf(
                "step" to "2",
                "keyword" to trimmedKeyword,
                "method" to "OR",
                "sch_area" to "0",
                "f_fid" to fid.toString(),
                "fid" to fid.toString(),
                "sch_time" to "all",
                "orderway" to "postdate",
                "asc" to "desc",
            )
            val postResult = httpClient.postFormHtml(
                url = searchUrl,
                formFields = formFields,
                formCharset = Charset.forName("GB18030"),
                referer = searchUrl,
            )
            if (postResult.isSuccessful && postResult.html.isNotBlank()) {
                postResult
            } else {
                // 必要时 GET 参数回退
                val encodedKw = URLEncoder.encode(trimmedKeyword, "GB18030")
                val getUrl = httpClient.buildUrl(
                    "search.php?step=2&keyword=$encodedKw&method=OR&sch_area=0&f_fid=$fid&fid=$fid&sch_time=all&orderway=postdate&asc=desc&page=$safePage",
                    baseUrl,
                )
                httpClient.getHtml(getUrl, referer = searchUrl)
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
     * 识别 PHPWind 搜索限制或空结果提示框文本。
     */
    private fun extractSiteNotice(doc: Document): String? {
        val noticeKeywords = listOf(
            "沒有登錄",
            "没有登录",
            "尚未登錄",
            "尚未登录",
            "搜索時間間隔",
            "搜索时间间隔",
            "沒有找到相關內容",
            "没有找到相关内容",
            "提示信息",
            "關鍵字",
            "关键字",
            "權限",
            "权限",
            "登錄",
            "登录",
            "秒",
        )

        // 优先查找 PHPWind 经典提示面板
        val candidates = doc.select("div.f_one, td.f_one, div.t table td, center")
        for (el in candidates) {
            val text = el.text().replace(Regex("\\s+"), " ").trim()
            if (text.length in 4..260 && noticeKeywords.any { text.contains(it) }) {
                return text
            }
        }

        val bodyText = doc.body()?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        for (keyword in noticeKeywords) {
            val idx = bodyText.indexOf(keyword)
            if (idx >= 0) {
                val start = (idx - 20).coerceAtLeast(0)
                val end = (idx + 120).coerceAtMost(bodyText.length)
                return bodyText.substring(start, end).trim()
            }
        }
        return "未检索到匹配帖子（站点未返回额外提示）"
    }
}
