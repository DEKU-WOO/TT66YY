package com.tt66yy.reader.data.parser

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * HTML 解析共用工具函数。
 */
object HtmlParseUtils {
    private val tidHtmDataRegex = Regex("""htm_data/\d+/\d+/(\d+)\.html""", RegexOption.IGNORE_CASE)
    private val tidReadPhpRegex = Regex("""[?&]tid=(\d+)""", RegexOption.IGNORE_CASE)
    private val uidRegex = Regex("""(?:u|profile|read)\.php\?[^"'\s>]*\buid=(\d+)""", RegexOption.IGNORE_CASE)
    private val plainUidParamRegex = Regex("""[?&]uid=(\d+)""", RegexOption.IGNORE_CASE)
    private val pageParamRegex = Regex("""[?&]page=(\d+)""", RegexOption.IGNORE_CASE)
    private val pageSlashRegex = Regex("""(\d+)\s*/\s*(\d+)""")
    private val redirectTargetRegex = Regex("""[?&](?:url|u|link)=([^&]+)""", RegexOption.IGNORE_CASE)

    /**
     * 从帖子链接中提取数字 tid，兼容：
     * - `htm_data/2604/8/7538186.html`
     * - `read.php?tid=7538186`
     */
    fun extractTid(href: String?): String? {
        if (href.isNullOrBlank()) return null
        tidHtmDataRegex.find(href)?.groupValues?.getOrNull(1)?.let { return it }
        tidReadPhpRegex.find(href)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    /**
     * 从元素或文档中精确提取楼主 uid。
     */
    fun extractUidFromElement(root: Element?): String? {
        if (root == null) return null
        val links = root.select("a[href]")
        for (a in links) {
            val href = a.attr("href")
            uidRegex.find(href)?.groupValues?.getOrNull(1)?.let { return it }
        }
        for (a in links) {
            val text = a.text()
            if (text.contains("只看") || text.contains("樓主") || text.contains("楼主")) {
                plainUidParamRegex.find(a.attr("href"))?.groupValues?.getOrNull(1)?.let { return it }
            }
        }
        return null
    }

    /**
     * 解析相对或协议省略路径为完整 HTTP(S) URL。
     */
    fun resolveUrl(rawUrl: String?, baseUrl: String): String? {
        val trimmed = rawUrl?.trim()?.replace("\r", "")?.replace("\n", "") ?: return null
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("javascript:", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true) ||
            trimmed.startsWith("mailto:", ignoreCase = true) ||
            trimmed.startsWith("#")
        ) {
            return null
        }

        val cleanBase = baseUrl.trimEnd('/')
        return when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed

            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "$cleanBase$trimmed"
            else -> "$cleanBase/$trimmed"
        }
    }

    /**
     * 从正文容器提取有效高清图片直链列表：
     * 优先级：`ess-data` > `data-original` > `data-src` > `src`；
     * 自动过滤站内表情包、UI 小图标、base64 与无效路径，并保持去重顺序。
     */
    fun extractContentImages(container: Element?, baseUrl: String): List<String> {
        if (container == null) return emptyList()
        val images = LinkedHashSet<String>()
        val imgElements = container.select("img")
        for (img in imgElements) {
            val raw = listOf(
                img.attr("ess-data"),
                img.attr("data-original"),
                img.attr("data-src"),
                img.attr("data-lazy-src"),
                img.attr("src"),
            ).firstOrNull { it.isNotBlank() } ?: continue

            val resolved = resolveUrl(raw, baseUrl) ?: continue
            if (isIgnoredImageUrl(resolved)) continue
            images.add(resolved)
        }
        return images.toList()
    }

    /**
     * 过滤站内表情包、按钮小图标与非内容图片。
     */
    fun isIgnoredImageUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.startsWith("data:") || lower.contains("base64")) return true
        val blockedFragments = listOf(
            "images/post/smile",
            "images/post/emotion",
            "/images/post/",
            "/images/",
            "smile/",
            "smilies/",
            "loading.gif",
            "spacer.gif",
            "blank.gif",
            "icon_",
            "top.gif",
            "headtopic",
            "favicon.ico",
            "logo.png",
            "logo.gif",
            "banner",
            "qrcode",
            "ad/",
        )
        return blockedFragments.any { lower.contains(it) }
    }

    /**
     * 克隆正文节点，强力剔除引用框与脚本样式，返回（清洗后的段落列表，剔除引用框数量）。
     */
    fun extractCleanParagraphs(container: Element?): Pair<List<String>, Int> {
        if (container == null) return emptyList<String>() to 0
        val clone = container.clone()

        // 先统计并移除引用框
        val quoteSelector = "blockquote, div.blockquote, table.blockquote, h6.quote, .quote, fieldset"
        val quotes = clone.select(quoteSelector)
        val removedQuoteCount = quotes.size
        quotes.remove()

        // 移除脚本、样式、广告/无关输入控件
        clone.select("script, style, noscript, iframe, form, input, button").remove()

        // 将块级换行标签转为显式换行符
        clone.select("br").after("\\n")
        clone.select("p, div, li, tr, h1, h2, h3, h4, h5, h6").after("\\n")

        val rawText = clone.text()
            .replace("\\n", "\n")
            .replace("\u00A0", " ")
            .replace("\u3000", "  ")

        val paragraphs = rawText
            .lines()
            .map { line -> line.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotBlank() }

        return paragraphs to removedQuoteCount
    }

    /**
     * 从正文节点提取前约 50~55 字的纯文本摘要（用于列表页异步预览缓存）。
     */
    fun extractTextSummary(container: Element?, maxChars: Int = 52): String {
        val (paragraphs, _) = extractCleanParagraphs(container)
        if (paragraphs.isEmpty()) return ""
        val joined = paragraphs.joinToString(" ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (joined.length <= maxChars) joined else "${joined.take(maxChars)}…"
    }

    /**
     * 解码被 viidii.info / redircdn 等草榴跳板包裹的外链，还原真实目标 URL。
     * 典型形态：
     * - `https://www.viidii.info/?http://www______rmdown______com/link______php?hash=261...&z`
     * - `https://redircdn.com/link.php?url=https%3A%2F%2Fwww.rmdown.com%2Flink.php%3Fhash%3D...`
     */
    fun unwrapRedirectUrl(rawUrl: String): String {
        var current = rawUrl.trim()
        if (current.isBlank()) return current

        // 处理 viidii / redircdn ?http...&z 形态
        val lower = current.lowercase()
        if (lower.contains("viidii") || lower.contains("redircdn") || lower.contains("redirect")) {
            // 1. 尝试 ?url=... 参数
            redirectTargetRegex.find(current)?.groupValues?.getOrNull(1)?.let { encoded ->
                val decoded = runCatching {
                    URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
                }.getOrDefault(encoded)
                current = decoded
            } ?: run {
                // 2. 尝试 viidii.info/?http...&z 直接跟在 ? 后的目标串
                val qIdx = current.indexOf('?')
                if (qIdx in 0 until current.lastIndex) {
                    var payload = current.substring(qIdx + 1)
                    if (payload.endsWith("&z", ignoreCase = true)) {
                        payload = payload.dropLast(2)
                    }
                    payload = payload.substringBefore("&z=")
                    val decoded = runCatching {
                        URLDecoder.decode(payload, StandardCharsets.UTF_8.name())
                    }.getOrDefault(payload)
                    if (decoded.contains("http", ignoreCase = true) || decoded.contains("rmdown", ignoreCase = true)) {
                        current = decoded
                    }
                }
            }
        }

        // 还原草榴跳板特有的 6 个下划线替换点号：______ -> .
        if (current.contains("______")) {
            current = current.replace("______", ".")
        }
        return current.trim()
    }

    /**
     * 解析 PHPWind 经典分页栏（.pages），返回 Pair(totalPages, hasNextPage)。
     */
    fun parsePagination(doc: Document, currentPage: Int): Pair<Int, Boolean> {
        val pagesContainer = doc.selectFirst("div.pages, td.pages, .pages")
            ?: return currentPage to false

        var maxPage = currentPage
        var hasNext = false

        // 扫描类似 "1/128" 或 input value / 文本中的总页数
        pagesContainer.select("input[type=text], a, b, span").forEach { el ->
            val valueText = el.attr("value").ifBlank { el.text() }
            pageSlashRegex.find(valueText)?.let { match ->
                val total = match.groupValues[2].toIntOrNull()
                if (total != null && total > maxPage) {
                    maxPage = total
                }
            }
        }

        pagesContainer.select("a[href]").forEach { a ->
            val href = a.attr("href")
            val text = a.text().trim()
            val pageNum = pageParamRegex.find(href)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (pageNum != null && pageNum > maxPage) {
                maxPage = pageNum
            }
            if (text.contains("下一頁") || text.contains("下一页") || text == ">" || text == "»") {
                if (href.isNotBlank() && !href.startsWith("javascript", ignoreCase = true)) {
                    hasNext = true
                }
            }
        }

        if (maxPage > currentPage) {
            hasNext = true
        }
        return maxPage to hasNext
    }
}
