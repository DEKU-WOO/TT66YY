package com.tt66yy.reader.data.parser

import android.os.SystemClock
import com.tt66yy.reader.data.model.BoardPageResult
import com.tt66yy.reader.data.model.BoardTodayCount
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.network.T66yHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * 8 大核心版块列表页解析器：
 * - page == 1 时自动识别并丢弃“普通主題/普通主题”分隔行及其上方所有置顶/公告/广告行，统计 skippedPinnedCount；
 * - 全页兜底过滤 notice.php、置顶图标/标记、无法解析有效数字 tid 的行；
 * - 兼容首页 `index.php` 各版块今日发帖数辅助解析。
 */
class BoardParser(
    private val httpClient: T66yHttpClient,
) {
    private val fidRegex = Regex("""fid=(\d+)""", RegexOption.IGNORE_CASE)
    private val digitsRegex = Regex("""\d+""")

    suspend fun fetchBoardPage(
        board: BoardType,
        page: Int = 1,
    ): BoardPageResult {
        val safePage = page.coerceAtLeast(1)
        val url = httpClient.buildUrl("thread0806.php?fid=${board.fid}&page=$safePage")
        val fetch = httpClient.getHtml(url)
        if (!fetch.isSuccessful || fetch.html.isBlank()) {
            return BoardPageResult(
                board = board,
                currentPage = safePage,
                totalPages = safePage,
                hasNextPage = false,
                threads = emptyList(),
                skippedPinnedCount = 0,
                diagnostics = fetch.diagnostics,
            )
        }

        val parseStartMs = SystemClock.elapsedRealtime()
        val parsed = parseBoardHtml(
            html = fetch.html,
            board = board,
            page = safePage,
        )
        val parseDurationMs = SystemClock.elapsedRealtime() - parseStartMs

        return parsed.copy(
            diagnostics = fetch.diagnostics.copy(parseDurationMs = parseDurationMs),
        )
    }

    /**
     * 可选辅助方法：解析首页 `index.php` 中 `thread0806.php?fid=X&search=today` 对应的今日帖数。
     */
    suspend fun fetchBoardTodayCounts(): List<BoardTodayCount> {
        val url = httpClient.buildUrl("index.php")
        val fetch = httpClient.getHtml(url)
        if (!fetch.isSuccessful || fetch.html.isBlank()) return emptyList()

        val doc = Jsoup.parse(fetch.html)
        val counts = mutableMapOf<Int, Int>()
        doc.select("a[href*=search=today]").forEach { a ->
            val href = a.attr("href")
            val fid = fidRegex.find(href)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return@forEach
            val num = digitsRegex.find(a.text())?.value?.toIntOrNull() ?: return@forEach
            counts[fid] = num
        }
        return BoardType.entries.mapNotNull { board ->
            counts[board.fid]?.let { BoardTodayCount(fid = board.fid, todayCount = it) }
        }
    }

    internal fun parseBoardHtml(
        html: String,
        board: BoardType,
        page: Int,
    ): BoardPageResult {
        val doc = Jsoup.parse(html)
        val allRows = doc.select("#ajaxtable tbody tr, table#ajaxtable tr")
            .ifEmpty { doc.select("tr.tr3.t_one, tr.tr3") }

        var skippedPinnedCount = 0
        val candidateRows: List<Element> = if (page == 1) {
            val separatorIndex = allRows.indexOfFirst { row ->
                val text = row.text()
                text.contains("普通主題") || text.contains("普通主题")
            }
            if (separatorIndex >= 0) {
                // 统计被丢弃的上方行中实际帖子/公告行数（不含纯表头/分隔行自身）
                skippedPinnedCount = allRows.take(separatorIndex).count { row ->
                    row.selectFirst("h3 a[href], td.tal a[href]") != null ||
                        row.hasClass("t_one") ||
                        row.text().contains("公告")
                }
                allRows.drop(separatorIndex + 1)
            } else {
                allRows
            }
        } else {
            allRows
        }

        val threads = mutableListOf<ThreadSummary>()
        val seenTids = HashSet<String>()

        for (row in candidateRows) {
            if (isPinnedOrNoticeRow(row)) {
                skippedPinnedCount++
                continue
            }
            val summary = parseThreadRow(row, board.fid) ?: continue
            if (isFilteredPseudoPinnedThread(summary)) {
                skippedPinnedCount++
                continue
            }
            if (seenTids.add(summary.tid)) {
                threads.add(summary)
            }
        }

        val (totalPages, hasNextPage) = HtmlParseUtils.parsePagination(doc, page)
        return BoardPageResult(
            board = board,
            currentPage = page,
            totalPages = totalPages,
            hasNextPage = hasNextPage,
            threads = threads,
            skippedPinnedCount = skippedPinnedCount,
            diagnostics = com.tt66yy.reader.data.model.NetworkDiagnostics(),
        )
    }

    /**
     * 过滤「提前置顶」伪普通帖（时间列为 Top-marks）以及達蓋爾的旗幟（fid=16）常年版规/教程贴。
     */
    private fun isFilteredPseudoPinnedThread(summary: ThreadSummary): Boolean {
        if (summary.postDate.contains("Top-marks", ignoreCase = true)) {
            return true
        }
        if (summary.fid == BoardType.DAGUERRE.fid) {
            if (summary.tid == "5071889") return true
            if (summary.title.contains("包教晓简单发图教程三部曲") ||
                summary.title.contains("包教曉簡單發圖教程三部曲") ||
                summary.title.contains("自拍区发帖前必看版规") ||
                summary.title.contains("自拍區發帖前必看版規")
            ) {
                return true
            }
        }
        return false
    }

    private fun isPinnedOrNoticeRow(row: Element): Boolean {
        val rowHtml = row.html().lowercase()
        val rowText = row.text()
        if (rowHtml.contains("notice.php")) return true
        if (rowHtml.contains("headtopic") || rowHtml.contains("top.gif")) return true
        if (rowText.contains("Top-marks", ignoreCase = true)) return true
        if (rowText.contains("論壇公告") || rowText.contains("论坛公告")) return true
        if (rowText.contains("置頂") || rowText.contains("置顶")) return true

        // 第一列状态图标含 ↑ 箭头通常为置顶帖
        val firstCellText = row.selectFirst("td")?.text()?.trim().orEmpty()
        if (firstCellText.contains("↑") || firstCellText.contains("頂") || firstCellText.contains("顶")) {
            return true
        }
        return false
    }

    private fun parseThreadRow(row: Element, fid: Int): ThreadSummary? {
        val titleAnchor = row.selectFirst("td.tal h3 a[href]")
            ?: row.selectFirst("h3 a[href]")
            ?: row.selectFirst("td.tal a[href*=htm_data], td.tal a[href*=read.php]")
            ?: return null

        val href = titleAnchor.attr("href").trim()
        if (href.contains("notice.php", ignoreCase = true)) return null
        val tid = HtmlParseUtils.extractTid(href) ?: return null
        val title = titleAnchor.text().trim()
        if (title.isBlank()) return null

        val cells = row.select("> td")
        // 经典 PHPWind 列表列结构：
        // td[0]: 图标 | td[1]: 标题 | td[2]: 作者 + 发帖时间 | td[3]: 回复数 | td[4]: 最后发表
        val authorCell = cells.getOrNull(2)
        val author = authorCell?.selectFirst("a.bl, a")?.text()?.trim()
            ?.ifBlank { authorCell.ownText().trim() }
            ?: "匿名"

        val postDate = authorCell?.selectFirst("div.f12, span.f12, div.f10, span.f10")
            ?.text()
            ?.trim()
            ?.ifBlank { "" }
            ?: extractDateFallback(authorCell?.text().orEmpty(), author)

        val replyText = cells.getOrNull(3)?.text()?.trim().orEmpty()
        val replyCount = digitsRegex.find(replyText)?.value?.toIntOrNull() ?: 0

        return ThreadSummary(
            tid = tid,
            fid = fid,
            title = title,
            relativeUrl = href.trimStart('/'),
            author = author,
            postDate = postDate,
            replyCount = replyCount,
        )
    }

    private fun extractDateFallback(cellText: String, author: String): String {
        val withoutAuthor = cellText.replace(author, "").trim()
        return withoutAuthor.take(20)
    }
}
