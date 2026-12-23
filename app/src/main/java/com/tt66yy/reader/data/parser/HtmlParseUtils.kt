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
    private val scriptAuthorIdRegex = Regex("""var\s+authorid\s*=\s*(\d+)\s*;""", RegexOption.IGNORE_CASE)
    private val authorBadgeRegex = Regex("""\s*[\[【(（]?\s*[樓楼]主\s*[\]】)）]?\s*$""")
    private val pageParamRegex = Regex("""[?&]page=(\d+)""", RegexOption.IGNORE_CASE)
    private val pageSlashRegex = Regex("""(\d+)\s*/\s*(\d+)""")
    private val redirectTargetRegex = Regex("""[?&](?:url|u|link)=([^&]+)""", RegexOption.IGNORE_CASE)

    /** 管理操作日志行，如：本帖被 xxx 執行提前操作(2026-04-01) */
    private val modActionRegex = Regex("""本帖被\s*\S+\s*[執执]?行.*?操作\([^)]*\)""")

    /** 独立的点赞计数行，如：赞(10) / 讚(23) */
    private val likeCountLineRegex = Regex("""^\s*[赞讚]\(\d+\)\s*$""")

    /** 非法路径字符与控制字符 */
    private val unsafeFileNameCharsRegex = Regex("""[/\\:*?"<>|\r\n\t\u0000-\u001F]""")

    /** 直接图片链接后缀匹配（忽略 query 与 fragment） */
    private val directImageExtRegex = Regex("""\.(?:jpe?g|png|webp|gif)$""", RegexOption.IGNORE_CASE)

    /** DMM / FANZA 预览小图特征：文件名以 -数字.ext 结尾且不带 jp- 前缀 */
    private val dmmPreviewThumbRegex = Regex(
        pattern = """(?<!jp)-(\d+)\.(jpg|jpeg|png|webp)(\?.*)?$""",
        option = RegexOption.IGNORE_CASE,
    )

    /** 详情页高清图片解析结果（主显示图列表 + 可选回退原图映射） */
    data class DetailImagesResult(
        val images: List<String>,
        val fallbackMap: Map<String, String>,
    )

    /** 正文种子名常见中文标签前缀（如 【種子名稱】： / 种子名称:） */
    private val torrentLabelPrefixRegex = Regex(
        pattern = """^\s*(?:【\s*(?:種子名稱|种子名称)\s*】|(?:種子名稱|种子名称))\s*[:：]?\s*""",
    )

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
     * 从页面顶部 `<script>` 中精确提取 `var authorid = (\d+);`。
     */
    fun extractAuthorIdFromScript(html: String?): String? {
        if (html.isNullOrBlank()) return null
        return scriptAuthorIdRegex.find(html)?.groupValues?.getOrNull(1)?.trim()
    }

    /**
     * 清洗层主用户名末尾可能附带的 `[樓主]` / `[楼主]` 标记。
     */
    fun cleanAuthorName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.replace(authorBadgeRegex, "").trim()
    }

    /**
     * 从元素或文档中提取楼主 uid（兜底链接匹配）。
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
     * 专供帖子详情页使用的高清图片提取（三层机制）：
     * 1. 提取 `<img>` 自身原始地址作为兜底 `imgUrl`；
     * 2. 检查 `<img>` 或父级/祖先 `<a>` 上的灯箱原图属性与 `href`（先解码 viidii/redircdn/______）；
     * 3. 对 DMM / FANZA 预览缩略图（`-N.jpg`）自动升清为 `jp-N.jpg`；
     * 若主显示图经过升级且与原图不同，记录 `fallbackMap[primaryUrl] = imgUrl` 供 UI 加载失败自动回退。
     */
    fun extractDetailImages(container: Element?, baseUrl: String): DetailImagesResult {
        if (container == null) return DetailImagesResult(emptyList(), emptyMap())
        val images = LinkedHashSet<String>()
        val fallbackMap = LinkedHashMap<String, String>()
        val imgElements = container.select("img")

        for (img in imgElements) {
            val rawImg = listOf(
                img.attr("ess-data"),
                img.attr("data-original"),
                img.attr("data-src"),
                img.attr("data-lazy-src"),
                img.attr("src"),
            ).firstOrNull { it.isNotBlank() } ?: continue

            val imgUrl = resolveUrl(rawImg, baseUrl) ?: continue
            if (isIgnoredImageUrl(imgUrl)) continue

            val linkedHdUrl = resolveLinkedHdImageUrl(img, baseUrl)
            val candidateUrl = linkedHdUrl ?: imgUrl
            val primaryUrl = upgradeDmmPreviewUrl(candidateUrl) ?: candidateUrl

            images.add(primaryUrl)
            if (primaryUrl != imgUrl && !fallbackMap.containsKey(primaryUrl)) {
                fallbackMap[primaryUrl] = imgUrl
            }
        }
        return DetailImagesResult(
            images = images.toList(),
            fallbackMap = fallbackMap,
        )
    }

    /**
     * 从 `<img>` 及其直接父元素或最近祖先 `<a>` 中提取指向高清原图的直接图片 URL。
     */
    private fun resolveLinkedHdImageUrl(img: Element, baseUrl: String): String? {
        val anchor = img.parent()?.takeIf { it.tagName().equals("a", ignoreCase = true) }
            ?: img.closest("a")

        val rawCandidates = buildList {
            add(img.attr("data-full"))
            add(img.attr("data-large"))
            add(img.attr("data-href"))
            add(img.attr("data-original"))
            if (anchor != null) {
                add(anchor.attr("data-full"))
                add(anchor.attr("data-large"))
                add(anchor.attr("data-href"))
                add(anchor.attr("data-original"))
                add(anchor.attr("href"))
            }
        }

        for (rawCandidate in rawCandidates) {
            if (rawCandidate.isBlank()) continue
            val unwrapped = unwrapRedirectUrl(rawCandidate)
            val resolved = resolveUrl(unwrapped, baseUrl) ?: continue
            if (isDirectImageUrl(resolved) && !isIgnoredImageUrl(resolved)) {
                return resolved
            }
        }
        return null
    }

    /**
     * 判断 URL 路径部分（忽略 query 与 fragment）是否以常见图片扩展名结尾。
     */
    fun isDirectImageUrl(url: String): Boolean {
        val pathOnly = url.substringBefore('#').substringBefore('?').trim()
        if (pathOnly.isBlank()) return false
        return directImageExtRegex.containsMatchIn(pathOnly)
    }

    /**
     * 将 DMM / FANZA 预览小图（如 `rki00779-1.jpg`）自动升清为 `jp-1.jpg` 大图。
     * 兼容 `awsimgsrc.dmm.co.jp`、`pics.dmm.co.jp` 及经 `i0~i3.wp.com` 代理的链接；
     * 封面大图（如 `pl.jpg`）或已包含 `jp-` 的链接保持原样返回 null。
     */
    fun upgradeDmmPreviewUrl(url: String): String? {
        if (!url.contains("dmm.co.jp/", ignoreCase = true)) return null
        if (!dmmPreviewThumbRegex.containsMatchIn(url)) return null
        val upgraded = dmmPreviewThumbRegex.replace(url) { match ->
            val num = match.groupValues[1]
            val ext = match.groupValues[2]
            val query = match.groupValues[3]
            "jp-$num.$ext$query"
        }
        return upgraded.takeIf { it != url }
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
     * 克隆正文节点，强力剔除引用框、管理操作提示、点赞按钮及脚本样式，
     * 返回（清洗后的段落列表，剔除引用框数量）。
     */
    fun extractCleanParagraphs(container: Element?): Pair<List<String>, Int> {
        if (container == null) return emptyList<String>() to 0
        val clone = container.clone()

        // 1. 统计并移除引用框
        val quoteSelector = "blockquote, div.blockquote, table.blockquote, h6.quote, .quote, fieldset"
        val quotes = clone.select(quoteSelector)
        val removedQuoteCount = quotes.size
        quotes.remove()

        // 2. 移除版主操作提示、点赞按钮节点、脚本、样式与表单控件
        clone.select(".tips, .tipad, script, style, noscript, iframe, form, input, button").remove()

        // 3. 将块级换行标签转为显式换行符
        clone.select("br").after("\\n")
        clone.select("p, div, li, tr, h1, h2, h3, h4, h5, h6").after("\\n")

        val rawText = clone.text()
            .replace("\\n", "\n")
            .replace("\u00A0", " ")
            .replace("\u3000", "  ")

        val paragraphs = rawText
            .lines()
            .map { line ->
                line.replace(modActionRegex, "")
                    .replace(Regex("[ \\t]+"), " ")
                    .trim()
            }
            .filter { line ->
                line.isNotBlank() && !likeCountLineRegex.matches(line)
            }

        return paragraphs to removedQuoteCount
    }

    /**
     * 从正文节点提取前约 50~55 字的纯文本摘要（已深度去噪，用于列表页异步预览缓存）。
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
     * 剥离正文种子名称中可能混入的 `【種子名稱】：` / `种子名称:` 等中文标签前缀。
     */
    fun stripTorrentLabelPrefix(rawName: String?): String {
        if (rawName.isNullOrBlank()) return ""
        return rawName.trim().replace(torrentLabelPrefixRegex, "").trim()
    }

    /**
     * 预处理 BT 种子安全文件名（供自动下载重命名与飞牛 WebDAV 归档直接复用）：
     * - 优先使用完整帖子标题 [fallbackTitle]，仅当帖子标题为空时回退使用剥离标签前缀后的正文 `.torrent` 名称；
     * - 同一帖含多条种子时自动追加 `_2`、`_3` 区分；
     * - 仅将非法路径字符 `/\:*?"<>|` 及控制符替换为 `_`，保留完整中文片名、番号与演员名，主体总长上限 180 字符；
     * - 统一确保以 `.torrent` 结尾。
     */
    fun buildSafeTorrentFileName(
        rawName: String?,
        fallbackTitle: String = "download",
        index: Int = 0,
    ): String {
        val cleanedTitle = stripTorrentLabelPrefix(fallbackTitle)
        val cleanedRaw = stripTorrentLabelPrefix(rawName)
        val candidate = cleanedTitle.ifBlank {
            cleanedRaw.ifBlank { "download" }
        }

        val withoutExt = candidate.replace(Regex("""\.torrent$""", RegexOption.IGNORE_CASE), "")
        val sanitized = withoutExt
            .replace(unsafeFileNameCharsRegex, "_")
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""_+"""), "_")
            .trim(' ', '_', '.')

        val base = sanitized.ifBlank { "download" }
        val suffix = if (index > 0) "_${index + 1}" else ""
        val maxBodyLen = (180 - suffix.length).coerceAtLeast(32)
        val cappedBase = if (base.length > maxBodyLen) {
            base.take(maxBodyLen).trimEnd(' ', '_', '.')
        } else {
            base
        }
        return "$cappedBase$suffix.torrent"
    }

    /**
     * 解码被 viidii.info / redircdn 等草榴跳板包裹的外链，还原真实目标 URL。
     */
    fun unwrapRedirectUrl(rawUrl: String): String {
        var current = rawUrl.trim()
        if (current.isBlank()) return current

        val lower = current.lowercase()
        if (lower.contains("viidii") || lower.contains("redircdn") || lower.contains("redirect")) {
            redirectTargetRegex.find(current)?.groupValues?.getOrNull(1)?.let { encoded ->
                val decoded = runCatching {
                    URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
                }.getOrDefault(encoded)
                current = decoded
            } ?: run {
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

    /**
     * 判断站点提示是否为 PHPWind 2 秒搜索冷却限制。
     */
    fun isRefreshTooFastNotice(notice: String?): Boolean {
        if (notice.isNullOrBlank()) return false
        val lower = notice.lowercase()
        return lower.contains("reflesh too fast") ||
            lower.contains("refresh too fast") ||
            notice.contains("刷新不要快於") ||
            notice.contains("刷新不要快于") ||
            notice.contains("搜索時間間隔") ||
            notice.contains("搜索时间间隔")
    }

    /**
     * 深入解析 PHPWind 提示框真实正文（跳过纯标题“草榴社區 提示信息”与返回按钮文案），
     * 确保返回站点拒绝或无结果的完整中文原话。
     */
    fun extractPhpWindSiteNotice(
        doc: Document,
        fallbackNotice: String = "未检索到匹配帖子（可展开下方原始诊断信息查看站点返回 HTML）",
    ): String {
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
            "禁止", "禁用", "高頻", "高频",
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

        return fallbackNotice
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
        return stripped !in pureHeaders
    }

    /**
     * 判断 HTML 响应是否为真实草榴论坛页面（版块页/首页/帖子页）。
     */
    fun isLikelyForumHtml(html: String?): Boolean {
        if (html.isNullOrBlank()) return false
        if (html.contains("thread0806.php", ignoreCase = true)) return true
        if (html.contains("htm_data/", ignoreCase = true)) return true
        if (html.contains("read.php?tid=", ignoreCase = true)) return true
        val hasForumName = html.contains("草榴社區") ||
            html.contains("草榴社区") ||
            html.contains("技術討論區") ||
            html.contains("技术讨论区") ||
            html.contains("成人文學交流區") ||
            html.contains("成人文学交流区")
        val hasPhpWindMarker = html.contains("fid=", ignoreCase = true) ||
            html.contains("login.php", ignoreCase = true) ||
            html.contains("search.php", ignoreCase = true) ||
            html.contains("ajaxtable", ignoreCase = true) ||
            html.contains("phpwind", ignoreCase = true)
        return hasForumName && hasPhpWindMarker
    }

    /**
     * 判断 HTML 响应是否为非论坛发布页/跳转引导页（用于过滤并剔除混入镜像池的脏域名）。
     * 只要已具备真实论坛特征或 Cloudflare 质询页特征，均不误判为发布页/跳转页。
     */
    fun isLikelyPublishOrRedirectHtml(html: String?): Boolean {
        if (html.isNullOrBlank()) return false
        if (isLikelyForumHtml(html)) return false
        val lower = html.lowercase()
        if (lower.contains("cf-browser-verification") ||
            lower.contains("challenge-platform") ||
            lower.contains("just a moment")
        ) {
            return false
        }

        val publishKeywords = listOf(
            "发布页", "發布頁", "發佈頁",
            "最新地址", "最新网址", "最新網址",
            "访问本站", "訪問本站",
            "地址发布器", "地址發布器",
            "及时更新收藏夹", "及時更新收藏夾",
            "更新收藏夹", "更新收藏夾",
            "永久域名",
        )
        if (publishKeywords.any { html.contains(it) }) {
            return true
        }

        val hasRedirectTag = lower.contains("http-equiv=\"refresh\"") ||
            lower.contains("http-equiv='refresh'") ||
            lower.contains("window.location") ||
            lower.contains("location.href") ||
            lower.contains("location.replace")
        if (hasRedirectTag && html.length < 4096) {
            return true
        }
        return false
    }
}
