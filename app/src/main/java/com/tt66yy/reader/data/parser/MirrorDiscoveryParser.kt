package com.tt66yy.reader.data.parser

import com.tt66yy.reader.data.local.DomainPreferences
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.MirrorDiscoveryResult
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.network.DomainManager
import com.tt66yy.reader.data.network.T66yHttpClient
import com.tt66yy.reader.data.network.WebViewMirrorFallback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * 全动态两跳镜像发现引擎（零硬编码域名）：
 *
 * - 第一跳（论坛公告帖）：轮询当前可用域名（最后回退唯一永久锚点 `https://t66y.com`），
 *   请求 `read.php?tid=1648542`（失败回退 `htm_data/0612/9/5877.html`），动态提取发布页 URL。
 *
 * - 第二跳 Layer 1（OkHttp 快通道）：剥离站内 Referer 与 `Sec-Fetch-Site: same-origin`，
 *   读取原始字节智能解码后，同时扫描页面正文、`<a>` 链接与 `<script>` 代码块，
 *   宽松匹配 `最新地址[一二三四五1-5]` 及“访问本站”区块内域名。
 *
 * - 第二跳 Layer 2（离屏无头 WebView JS 兜底）：若 Layer 1 返回 0 个镜像，
 *   拉起离屏无头 WebView（总超时 8s）提取渲染后 `innerText`、`a[href]` 与 `outerHTML`。
 */
class MirrorDiscoveryParser(
    private val httpClient: T66yHttpClient,
    private val domainManager: DomainManager,
    private val webViewMirrorFallback: WebViewMirrorFallback,
) {
    private val noticePaths = listOf(
        "read.php?tid=1648542",
        "htm_data/0612/9/5877.html",
    )

    private val domainRegex = Regex(
        pattern = """(?:https?://)?([a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9-]{1,63})+\.[a-z]{2,})""",
        option = RegexOption.IGNORE_CASE,
    )

    private val latestAddressLineRegex = Regex(
        pattern = """最新[地网網]址[一二三四五1-5]?\s*[:：]?\s*(?:https?://)?([a-zA-Z0-9.-]+\.[a-z]{2,})""",
        option = RegexOption.IGNORE_CASE,
    )

    private val publishAnchorRegex = Regex(
        pattern = """(?:第三[，,、.\s]*[發发]布[頁页]|最新[發发]布[頁页]|[發发]布[頁页][：:\s]*)""",
    )

    private val updateHintRegex = Regex(
        pattern = """(?:更新[時間时间日期]?|最新地址|最後更新|最后更新)[^。\n\r]{0,36}""",
    )

    suspend fun discoverMirrors(): MirrorDiscoveryResult {
        domainManager.awaitInitialized()
        val candidateForumBases = buildForumCandidateOrder()
        val existingMirrorSet = domainManager.domainState.value.discoveredMirrors
            .map { it.lowercase() }
            .toSet()

        var lastError: String? = null
        var lastDiagnostics: NetworkDiagnostics? = null
        var lastSourceUrl = ""

        // 第一跳：轮询可用论坛域名，读取公告帖动态提取发布页 URL
        var hop1ForumHost: String? = null
        var hop1SourceUrl: String? = null
        var publishCandidates: List<String> = emptyList()

        outer@ for (forumBase in candidateForumBases) {
            val forumHost = forumBase.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
            for (path in noticePaths) {
                val noticeUrl = httpClient.buildUrl(path, baseUrl = forumBase)
                lastSourceUrl = noticeUrl
                val fetch = httpClient.getHtml(noticeUrl, allowFailover = false)
                lastDiagnostics = fetch.diagnostics

                if (!fetch.isSuccessful || fetch.html.isBlank()) {
                    lastError = "第一跳请求公告帖失败 ($noticeUrl): ${fetch.diagnostics.errorMessage ?: "HTTP ${fetch.diagnostics.httpStatusCode}"}"
                    continue
                }

                val extractedPublishUrls = extractPublishPageUrls(
                    html = fetch.html,
                    excludeForumHost = forumHost,
                )
                if (extractedPublishUrls.isNotEmpty()) {
                    hop1ForumHost = forumHost.ifBlank { forumBase }
                    hop1SourceUrl = fetch.diagnostics.finalUrl.ifBlank { noticeUrl }
                    publishCandidates = extractedPublishUrls
                    break@outer
                } else {
                    lastError = "第一跳公告帖未提取到发布页地址 ($noticeUrl)"
                }
            }
        }

        if (publishCandidates.isEmpty()) {
            return MirrorDiscoveryResult(
                discoveredDomains = emptyList(),
                sourceUrl = lastSourceUrl,
                publishPageUrl = null,
                hopSummary = null,
                updatedHint = null,
                channel = "OkHttp",
                httpStatusCode = lastDiagnostics?.httpStatusCode ?: 0,
                errorMessage = lastError ?: "第一跳未能从官方公告帖获取到动态发布页",
                diagnostics = lastDiagnostics,
            )
        }

        // 第二跳：依次访问动态提取到的发布页（Layer 1 OkHttp 快通道 -> Layer 2 离屏 WebView 兜底）
        var lastPublishHost = publishCandidates.first().toHttpUrlOrNull()?.host?.lowercase()
            ?: publishCandidates.first()
        var lastPublishHttpCode = 0

        for (publishUrl in publishCandidates) {
            val publishHost = publishUrl.toHttpUrlOrNull()?.host?.lowercase() ?: publishUrl
            lastPublishHost = publishHost

            // Layer 1: OkHttp 快通道（剥离站内 Referer 与 Sec-Fetch-Site）
            val publishFetch = httpClient.getExternalHtml(publishUrl)
            lastDiagnostics = publishFetch.diagnostics
            lastPublishHttpCode = publishFetch.diagnostics.httpStatusCode

            if (publishFetch.isSuccessful && publishFetch.html.isNotBlank()) {
                val (mirrors, updateHint) = parseMirrorsFromPublishPage(
                    html = publishFetch.html,
                    publishHost = publishHost,
                )
                if (mirrors.isNotEmpty()) {
                    return buildSuccessResult(
                        mirrors = mirrors,
                        existingMirrorSet = existingMirrorSet,
                        hop1ForumHost = hop1ForumHost ?: "论坛",
                        hop1SourceUrl = hop1SourceUrl ?: lastSourceUrl,
                        publishHost = publishHost,
                        publishFinalUrl = publishFetch.diagnostics.finalUrl.ifBlank { publishUrl },
                        channel = "OkHttp",
                        httpStatusCode = publishFetch.diagnostics.httpStatusCode,
                        updateHint = updateHint,
                        diagnostics = publishFetch.diagnostics,
                    )
                }
            }

            // Layer 2: 离屏无头 WebView JS 兜底（应对 JS 动态写入或轻度质询页）
            val rendered = webViewMirrorFallback.fetchRenderedPage(publishUrl)
            if (rendered != null) {
                val (wvMirrors, wvHint) = parseMirrorsFromWebViewPayload(
                    outerHtml = rendered.outerHtml,
                    innerText = rendered.innerText,
                    anchorLines = rendered.anchorLines,
                    publishHost = publishHost,
                )
                if (wvMirrors.isNotEmpty()) {
                    return buildSuccessResult(
                        mirrors = wvMirrors,
                        existingMirrorSet = existingMirrorSet,
                        hop1ForumHost = hop1ForumHost ?: "论坛",
                        hop1SourceUrl = hop1SourceUrl ?: lastSourceUrl,
                        publishHost = publishHost,
                        publishFinalUrl = publishUrl,
                        channel = "WebView",
                        httpStatusCode = lastPublishHttpCode,
                        updateHint = wvHint,
                        diagnostics = publishFetch.diagnostics,
                    )
                }
            }

            lastError = "发布页 $publishHost (HTTP $lastPublishHttpCode) 未提取到镜像"
        }

        val failText = "镜像抓取失败：发布页 $lastPublishHost (HTTP $lastPublishHttpCode) 未提取到镜像"
        return MirrorDiscoveryResult(
            discoveredDomains = emptyList(),
            sourceUrl = hop1SourceUrl ?: lastSourceUrl,
            publishPageUrl = publishCandidates.firstOrNull(),
            hopSummary = failText,
            updatedHint = null,
            channel = "OkHttp+WebView",
            httpStatusCode = lastPublishHttpCode,
            errorMessage = lastError ?: failText,
            diagnostics = lastDiagnostics,
        )
    }

    private fun buildSuccessResult(
        mirrors: List<String>,
        existingMirrorSet: Set<String>,
        hop1ForumHost: String,
        hop1SourceUrl: String,
        publishHost: String,
        publishFinalUrl: String,
        channel: String,
        httpStatusCode: Int,
        updateHint: String?,
        diagnostics: NetworkDiagnostics?,
    ): MirrorDiscoveryResult {
        val newSet = mirrors.map { it.lowercase() }.toSet()
        val isUnchanged = existingMirrorSet.isNotEmpty() && existingMirrorSet == newSet
        val summary = if (isUnchanged) {
            "通过 $hop1ForumHost -> 发布页 $publishHost [$channel] 抓到 ${mirrors.size} 个镜像（与现有地址相同，无新增）"
        } else {
            "通过 $hop1ForumHost -> 发布页 $publishHost [$channel] 抓到 ${mirrors.size} 个新镜像（已替换旧地址）"
        }
        return MirrorDiscoveryResult(
            discoveredDomains = mirrors,
            sourceUrl = hop1SourceUrl,
            publishPageUrl = publishFinalUrl,
            hopSummary = summary,
            updatedHint = updateHint,
            channel = channel,
            httpStatusCode = httpStatusCode,
            isUnchanged = isUnchanged,
            errorMessage = null,
            diagnostics = diagnostics,
        )
    }

    /**
     * 优先轮询已知可用动态镜像（当前激活镜像排第一），永久主站 https://t66y.com 放最后兜底。
     */
    private fun buildForumCandidateOrder(): List<String> {
        val state = domainManager.domainState.value
        val active = state.activeBaseUrl
        val ordered = LinkedHashSet<String>()

        if (!active.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) && active.isNotBlank()) {
            ordered.add(active)
        }
        state.allAvailableDomains
            .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            .forEach { ordered.add(it) }
        ordered.add(DomainState.PERMANENT_BASE_URL)
        return ordered.toList()
    }

    /**
     * 第一跳解析：从论坛公告帖正文中动态提取“发布页”URL（优先定位“第三，发布页”附近）。
     */
    internal fun extractPublishPageUrls(
        html: String,
        excludeForumHost: String,
    ): List<String> {
        val doc = Jsoup.parse(html)
        val contentRoot = doc.selectFirst("div.tpc_content, div.tpc_cont, td.tpc_content") ?: doc.body()
            ?: return emptyList()

        val prioritized = LinkedHashSet<String>()
        val fallback = LinkedHashSet<String>()
        val plainText = contentRoot.text()

        publishAnchorRegex.findAll(plainText).forEach { match ->
            val start = match.range.first
            val end = (match.range.last + 260).coerceAtMost(plainText.length)
            val window = plainText.substring(start, end)
            extractCandidateUrlsFromText(window, excludeForumHost, prioritized, isPublishPage = true)
        }

        contentRoot.select("a[href]").forEach { a ->
            val unwrapped = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
            val contextText = "${a.parent()?.text().orEmpty()} ${a.text()}"
            val isNearPublishAnchor = contextText.contains("发布页") ||
                contextText.contains("發佈頁") ||
                contextText.contains("發布頁") ||
                contextText.contains("第三")
            val targetSet = if (isNearPublishAnchor) prioritized else fallback
            extractCandidateUrlsFromText(unwrapped, excludeForumHost, targetSet, isPublishPage = true)
            extractCandidateUrlsFromText(a.text(), excludeForumHost, targetSet, isPublishPage = true)
        }

        extractCandidateUrlsFromText(plainText, excludeForumHost, fallback, isPublishPage = true)
        return (prioritized + fallback).toList()
    }

    /**
     * 第二跳解析（Layer 1 OkHttp）：同时扫描页面正文、`<a>` 链接和 `<script>` 代码块。
     */
    internal fun parseMirrorsFromPublishPage(
        html: String,
        publishHost: String,
    ): Pair<List<String>, String?> {
        val doc = Jsoup.parse(html)
        val prioritized = LinkedHashSet<String>()
        val secondary = LinkedHashSet<String>()

        // 1. 宽松正则扫描全页纯文本中的“最新地址一~五 / 1~5”
        val bodyText = doc.body()?.text().orEmpty()
        extractByLatestAddressRegex(bodyText, publishHost, prioritized)

        // 2. 优先定位“访问本站”/“訪問本站”所属容器区块
        val visitSection = locateVisitSiteSection(doc)
        if (visitSection != null) {
            collectMirrorsFromElement(
                root = visitSection,
                publishHost = publishHost,
                prioritized = prioritized,
                secondary = secondary,
            )
        }

        // 3. 扫描全页 <a> 与行文本
        if (prioritized.isEmpty()) {
            collectMirrorsFromElement(
                root = doc.body() ?: doc,
                publishHost = publishHost,
                prioritized = prioritized,
                secondary = secondary,
            )
        }

        // 4. 扫描所有 <script> 代码块（应对 JS 数组/变量写入最新地址）
        doc.select("script").forEach { scriptEl ->
            val scriptCode = scriptEl.data()
            if (scriptCode.isNotBlank()) {
                extractByLatestAddressRegex(scriptCode, publishHost, prioritized)
                if (scriptCode.contains("最新地址") || scriptCode.contains("访问本站") || scriptCode.contains("urls")) {
                    extractCandidateUrlsFromText(scriptCode, publishHost, secondary, isPublishPage = false)
                }
            }
        }

        val combined = (prioritized + secondary).toList()
        val updateHint = updateHintRegex.find(bodyText)?.value?.trim()
        return combined to updateHint
    }

    /**
     * 第二跳解析（Layer 2 WebView）：综合解析渲染后的 outerHtml、innerText 与所有 a[href]。
     */
    internal fun parseMirrorsFromWebViewPayload(
        outerHtml: String,
        innerText: String,
        anchorLines: List<String>,
        publishHost: String,
    ): Pair<List<String>, String?> {
        val prioritized = LinkedHashSet<String>()
        val secondary = LinkedHashSet<String>()

        if (outerHtml.isNotBlank()) {
            val (htmlMirrors, _) = parseMirrorsFromPublishPage(outerHtml, publishHost)
            prioritized.addAll(htmlMirrors)
        }

        extractByLatestAddressRegex(innerText, publishHost, prioritized)
        innerText.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isBlank() || isExcludedMirrorLabel(line, line)) return@forEach
            if (isExplicitLatestAddressLabel(line)) {
                extractCandidateUrlsFromText(line, publishHost, prioritized, isPublishPage = false)
            }
        }

        anchorLines.forEach { entry ->
            val parts = entry.split(" ||| ", limit = 2)
            val linkText = parts.getOrNull(0).orEmpty().trim()
            val href = HtmlParseUtils.unwrapRedirectUrl(parts.getOrNull(1).orEmpty().trim())
            if (isExcludedMirrorLabel(linkText, linkText)) return@forEach
            val targetSink = if (isExplicitLatestAddressLabel(linkText)) prioritized else secondary
            extractCandidateUrlsFromText(href, publishHost, targetSink, isPublishPage = false)
            extractCandidateUrlsFromText(linkText, publishHost, targetSink, isPublishPage = false)
        }

        val combined = (prioritized + secondary).toList()
        val updateHint = updateHintRegex.find(innerText)?.value?.trim()
        return combined to updateHint
    }

    private fun extractByLatestAddressRegex(
        text: String,
        publishHost: String,
        sink: MutableSet<String>,
    ) {
        if (text.isBlank()) return
        latestAddressLineRegex.findAll(text).forEach { match ->
            val host = match.groupValues[1].lowercase().trimEnd('.')
            if (isValidCandidateHost(host, publishHost, isPublishPage = false)) {
                DomainPreferences.normalizeBaseUrl("https://$host")?.let { sink.add(it) }
            }
        }
    }

    private fun locateVisitSiteSection(doc: Document): Element? {
        val headings = doc.select("h1, h2, h3, h4, h5, p, div, span, strong, b, li")
            .filter { el ->
                val own = el.ownText().trim()
                own.contains("访问本站") || own.contains("訪問本站") || own.contains("最新地址")
            }

        for (heading in headings) {
            var current: Element? = heading.parent()
            var depth = 0
            while (current != null && depth < 4) {
                val linksCount = current.select("a[href]").size
                val text = current.text()
                if (linksCount >= 2 && text.length <= 2400) {
                    return current
                }
                current = current.parent()
                depth++
            }
        }
        return null
    }

    private fun collectMirrorsFromElement(
        root: Element,
        publishHost: String,
        prioritized: MutableSet<String>,
        secondary: MutableSet<String>,
    ) {
        root.select("a[href]").forEach { a ->
            val href = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
            val linkText = a.text().trim()
            val rowText = (a.closest("li, tr, p, div")?.text() ?: linkText).trim()

            if (isExcludedMirrorLabel(linkText, rowText)) {
                return@forEach
            }

            val isExplicitLatest = isExplicitLatestAddressLabel(linkText) ||
                (rowText.length <= 120 && isExplicitLatestAddressLabel(rowText))

            val targetSink = if (isExplicitLatest) prioritized else secondary
            extractCandidateUrlsFromText(href, publishHost, targetSink, isPublishPage = false)
            extractCandidateUrlsFromText(linkText, publishHost, targetSink, isPublishPage = false)
        }

        val lines = root.html()
            .replace(Regex("""<(?:br|/p|/div|/li|/tr)\b[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .let { Jsoup.parse(it).text() }
            .lines()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isBlank()) continue
            if (isExcludedMirrorLabel(line, line)) continue
            if (isExplicitLatestAddressLabel(line)) {
                extractCandidateUrlsFromText(line, publishHost, prioritized, isPublishPage = false)
            }
        }
    }

    private fun isExplicitLatestAddressLabel(text: String): Boolean {
        return text.contains("最新地址") ||
            text.contains("最新网址") ||
            text.contains("最新網址") ||
            text.contains("地址一") ||
            text.contains("地址二") ||
            text.contains("地址三") ||
            text.contains("地址四") ||
            text.contains("地址五") ||
            text.contains("备用地址") ||
            text.contains("備用地址") ||
            text.contains("免翻")
    }

    private fun isExcludedMirrorLabel(linkText: String, rowText: String): Boolean {
        val checkShort = linkText.lowercase()
        val excludedInLink = listOf(
            "测试地址", "測試地址", "测速", "測速",
            "永久域名", "永久地址",
            "地址发布器", "地址發布器", "发布器", "發布器",
            "客户端", "客戶端", "下载", "下載",
            "app", "ios", "android", "windows", "mac",
            "教程", "邮箱", "郵箱", "邮件", "郵件",
            "telegram", "电报", "電報",
        )
        if (excludedInLink.any { checkShort.contains(it) }) return true

        if (rowText.length <= 80) {
            val checkRow = rowText.lowercase()
            val excludedRowKeywords = listOf(
                "测试地址", "測試地址",
                "永久域名", "永久地址",
                "地址发布器", "地址發布器",
                "客户端", "客戶端",
            )
            if (excludedRowKeywords.any { checkRow.contains(it) }) return true
        }
        return false
    }

    private fun extractCandidateUrlsFromText(
        text: String,
        excludeForumHost: String,
        sink: MutableSet<String>,
        isPublishPage: Boolean,
    ) {
        if (text.isBlank()) return
        domainRegex.findAll(text).forEach { match ->
            val host = match.groupValues[1].lowercase().trimEnd('.')
            if (isValidCandidateHost(host, excludeForumHost, isPublishPage)) {
                DomainPreferences.normalizeBaseUrl("https://$host")?.let { sink.add(it) }
            }
        }
    }

    private fun isValidCandidateHost(
        host: String,
        excludeHost: String,
        isPublishPage: Boolean,
    ): Boolean {
        if (host.length < 4 || !host.contains('.')) return false
        val tld = host.substringAfterLast('.')
        if (tld.length !in 2..10 || !tld.all { it in 'a'..'z' }) return false
        // 排除常见文件扩展名被误匹配为域名（如 index.html / jquery.min.js / style.css）
        if (tld in IGNORED_FILE_EXTENSIONS) return false
        if (host == "t66y.com" || host == "www.t66y.com") return false
        if (excludeHost.isNotBlank() && (host == excludeHost || host.endsWith(".$excludeHost"))) {
            return false
        }

        if (isPublishPage && domainManager.isKnownSiteHost(host)) {
            return false
        }

        val commonBlocked = listOf(
            "diawi.com",
            "cydiaimpactor.com",
            "torproject.org",
            "tor.eff.org",
            "maiyun1688.com",
            "rmdown",
            "fhpan",
            "github",
            "githubusercontent",
            "google",
            "gstatic",
            "googleapis",
            "t.me",
            "telegram",
            "twitter",
            "x.com",
            "facebook",
            "youtube",
            "youtu.be",
            "apple.com",
            "android.com",
            "cloudflare",
            "viidii",
            "redircdn",
            "imgur",
            "imgbox",
            "pixhost",
            "postimg",
            "imagetwist",
            "catbox",
            "sinaimg",
            "baidu",
            "qq.com",
            "163.com",
            "gmail.com",
            "outlook.com",
            "proton",
            "w3.org",
            "schema.org",
            "jquery",
            "jsdelivr",
            "bootstrapcdn",
            "gravatar",
            "bit.ly",
            "tinyurl",
            "firefox",
            "chrome",
            "microsoft.com",
            "lanzou",
            "mega.nz",
        )
        return commonBlocked.none { host == it || host.contains(it) }
    }

    companion object {
        private val IGNORED_FILE_EXTENSIONS = setOf(
            "js", "css", "html", "htm", "php", "png", "jpg", "jpeg", "gif", "webp", "svg", "ico",
            "json", "xml", "txt", "apk", "ipa", "zip", "rar", "exe", "dmg", "woff", "ttf", "map",
        )
    }
}
