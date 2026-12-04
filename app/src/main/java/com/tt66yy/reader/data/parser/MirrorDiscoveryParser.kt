package com.tt66yy.reader.data.parser

import com.tt66yy.reader.data.local.DomainPreferences
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.MirrorDiscoveryResult
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.network.DomainManager
import com.tt66yy.reader.data.network.T66yHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * 两级动态免翻镜像发现解析器（绝不写死发布页 URL）：
 *
 * - 第一跳（论坛公告帖）：轮询当前可用论坛域名（已知镜像优先，最后尝试 https://t66y.com），
 *   请求 `read.php?tid=1648542`（失败回退 `htm_data/0612/9/5877.html`），
 *   定位“第三，发布页”附近或正文外链，动态提取发布页 URL（如 https://www.1024jk.com）。
 *
 * - 第二跳（动态发布页）：请求第一跳拿到的发布页 HTML，
 *   精准提取“访问本站”区块下的“最新地址一/二/三”论坛镜像域名，
 *   严格过滤“测试地址”（如 maiyun1688.com）、“永久域名”（t66y.com）及“地址发布器/客户端下载”链接。
 */
class MirrorDiscoveryParser(
    private val httpClient: T66yHttpClient,
    private val domainManager: DomainManager,
) {
    private val noticePaths = listOf(
        "read.php?tid=1648542",
        "htm_data/0612/9/5877.html",
    )

    private val domainRegex = Regex(
        pattern = """(?:https?://)?([a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9-]{1,63})+\.(?:info|com|net|org|xyz|cc|top|me|la|pw|site|club|biz|co|io))""",
        option = RegexOption.IGNORE_CASE,
    )

    private val publishAnchorRegex = Regex(
        pattern = """(?:第三[，,、.\s]*[發发]布[頁页]|最新[發发]布[頁页]|[發发]布[頁页][：:\s]*)""",
    )

    private val updateHintRegex = Regex(
        pattern = """(?:更新[時間时间日期]?|最新地址|最後更新|最后更新)[^。\n\r]{0,36}""",
    )

    suspend fun discoverMirrors(): MirrorDiscoveryResult {
        val candidateForumBases = buildForumCandidateOrder()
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
                errorMessage = lastError ?: "第一跳未能从官方公告帖获取到动态发布页",
                diagnostics = lastDiagnostics,
            )
        }

        // 第二跳：依次访问动态提取到的发布页 URL，解析“访问本站”下的真实论坛镜像
        for (publishUrl in publishCandidates) {
            val publishFetch = httpClient.getHtml(publishUrl, allowFailover = false)
            lastDiagnostics = publishFetch.diagnostics

            if (!publishFetch.isSuccessful || publishFetch.html.isBlank()) {
                lastError = "第二跳请求发布页失败 ($publishUrl): ${publishFetch.diagnostics.errorMessage ?: "HTTP ${publishFetch.diagnostics.httpStatusCode}"}"
                continue
            }

            val publishHost = publishUrl.toHttpUrlOrNull()?.host?.lowercase() ?: publishUrl
            val (mirrors, updateHint) = parseMirrorsFromPublishPage(
                html = publishFetch.html,
                publishHost = publishHost,
            )
            if (mirrors.isNotEmpty()) {
                val summary = "通过 ${hop1ForumHost ?: "论坛"} -> 发布页 $publishHost 抓到 ${mirrors.size} 个最新镜像"
                return MirrorDiscoveryResult(
                    discoveredDomains = mirrors,
                    sourceUrl = hop1SourceUrl ?: lastSourceUrl,
                    publishPageUrl = publishFetch.diagnostics.finalUrl.ifBlank { publishUrl },
                    hopSummary = summary,
                    updatedHint = updateHint,
                    errorMessage = null,
                    diagnostics = publishFetch.diagnostics,
                )
            } else {
                lastError = "第二跳发布页 ($publishHost) 未解析到有效论坛镜像"
            }
        }

        return MirrorDiscoveryResult(
            discoveredDomains = emptyList(),
            sourceUrl = hop1SourceUrl ?: lastSourceUrl,
            publishPageUrl = publishCandidates.firstOrNull(),
            hopSummary = "通过 ${hop1ForumHost ?: "论坛"} -> 发布页 ${publishCandidates.firstOrNull()}（第二跳未提取到镜像）",
            updatedHint = null,
            errorMessage = lastError ?: "第二跳未能从发布页提取到有效论坛镜像",
            diagnostics = lastDiagnostics,
        )
    }

    /**
     * 优先轮询已知可用镜像（当前激活镜像排第一），永久主站 https://t66y.com 放最后兜底。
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

        // 1. 优先从“第三，发布页”/“发布页”锚点附近文本提取
        publishAnchorRegex.findAll(plainText).forEach { match ->
            val start = match.range.first
            val end = (match.range.last + 260).coerceAtMost(plainText.length)
            val window = plainText.substring(start, end)
            extractCandidateUrlsFromText(window, excludeForumHost, prioritized, isPublishPage = true)
        }

        // 2. 遍历正文 <a> 标签（先查文本/周边含“发布页”的，再兜底收集其余合法外链）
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

        // 3. 兜底扫描正文纯文本
        extractCandidateUrlsFromText(plainText, excludeForumHost, fallback, isPublishPage = true)

        return (prioritized + fallback).toList()
    }

    /**
     * 第二跳解析：从动态发布页 HTML 中提取“访问本站”区块下的“最新地址一/二/三”论坛镜像域名。
     */
    internal fun parseMirrorsFromPublishPage(
        html: String,
        publishHost: String,
    ): Pair<List<String>, String?> {
        val doc = Jsoup.parse(html)
        val prioritized = LinkedHashSet<String>()
        val secondary = LinkedHashSet<String>()

        // 1. 优先定位“访问本站”/“訪問本站”所属容器区块
        val visitSection = locateVisitSiteSection(doc)
        if (visitSection != null) {
            collectMirrorsFromElement(
                root = visitSection,
                publishHost = publishHost,
                prioritized = prioritized,
                secondary = secondary,
            )
        }

        // 2. 若区块内未充分提取，则扫描全页 <a> 与文本（依然严格过滤测试地址/客户端/发布器/永久域名）
        if (prioritized.isEmpty()) {
            collectMirrorsFromElement(
                root = doc.body() ?: doc,
                publishHost = publishHost,
                prioritized = prioritized,
                secondary = secondary,
            )
        }

        val combined = (prioritized + secondary).toList()
        val updateHint = updateHintRegex.find(doc.body()?.text().orEmpty())?.value?.trim()
        return combined to updateHint
    }

    private fun locateVisitSiteSection(doc: Document): Element? {
        val headings = doc.select("h1, h2, h3, h4, h5, p, div, span, strong, b, li")
            .filter { el ->
                val own = el.ownText().trim()
                own.contains("访问本站") || own.contains("訪問本站") || own.contains("最新地址")
            }

        for (heading in headings) {
            // 向上寻找包含至少 2 个链接但又不至于太大（不含客户端/发布器全页）的最近容器
            var current: Element? = heading.parent()
            var depth = 0
            while (current != null && depth < 4) {
                val linksCount = current.select("a[href]").size
                val text = current.text()
                if (linksCount >= 2 && text.length <= 2000) {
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
        // 先处理所有 <a> 链接，结合链接文案及其紧邻容器文案判定是否为“最新地址”或需排除项
        root.select("a[href]").forEach { a ->
            val href = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
            val linkText = a.text().trim()
            val rowText = (a.closest("li, tr, p, div")?.text() ?: linkText).trim()
            val labelContext = "$linkText $rowText"

            if (isExcludedMirrorLabel(linkText, rowText)) {
                return@forEach
            }

            val isExplicitLatest = isExplicitLatestAddressLabel(linkText) ||
                (rowText.length <= 120 && isExplicitLatestAddressLabel(rowText))

            val targetSink = if (isExplicitLatest) prioritized else secondary
            extractCandidateUrlsFromText(
                text = href,
                excludeForumHost = publishHost,
                sink = targetSink,
                isPublishPage = false,
            )
            extractCandidateUrlsFromText(
                text = linkText,
                excludeForumHost = publishHost,
                sink = targetSink,
                isPublishPage = false,
            )
        }

        // 兜底按行扫描纯文本（防止发布页中某些最新地址不是 <a> 标签）
        val lines = root.html()
            .replace(Regex("""<(?:br|/p|/div|/li|/tr)\b[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .let { Jsoup.parse(it).text() }
            .lines()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isBlank()) continue
            if (isExcludedMirrorLabel(line, line)) continue
            val isExplicit = isExplicitLatestAddressLabel(line)
            if (isExplicit) {
                extractCandidateUrlsFromText(
                    text = line,
                    excludeForumHost = publishHost,
                    sink = prioritized,
                    isPublishPage = false,
                )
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
            text.contains("备用地址") ||
            text.contains("備用地址") ||
            text.contains("免翻")
    }

    private fun isExcludedMirrorLabel(linkText: String, rowText: String): Boolean {
        val checkShort = linkText.lowercase()
        val excludedInLink = listOf(
            "测试地址",
            "測試地址",
            "测速",
            "測速",
            "永久域名",
            "永久地址",
            "地址发布器",
            "地址發布器",
            "发布器",
            "發布器",
            "客户端",
            "客戶端",
            "下载",
            "下載",
            "app",
            "ios",
            "android",
            "windows",
            "mac",
            "教程",
            "邮箱",
            "郵箱",
            "邮件",
            "郵件",
            "telegram",
            "电报",
            "電報",
        )
        if (excludedInLink.any { checkShort.contains(it) }) return true

        // 若单行较短且明确标示为测试地址 / 永久域名 / 发布器 / 客户端，同样过滤
        if (rowText.length <= 80) {
            val checkRow = rowText.lowercase()
            val excludedRowKeywords = listOf(
                "测试地址",
                "測試地址",
                "永久域名",
                "永久地址",
                "地址发布器",
                "地址發布器",
                "客户端",
                "客戶端",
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
        if (host == "t66y.com" || host == "www.t66y.com") return false
        if (excludeHost.isNotBlank() && (host == excludeHost || host.endsWith(".$excludeHost"))) {
            return false
        }

        // 第一跳发布页不应重复选中已知论坛镜像自身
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
}
