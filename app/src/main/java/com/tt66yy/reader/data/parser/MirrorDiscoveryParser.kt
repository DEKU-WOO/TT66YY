package com.tt66yy.reader.data.parser

import com.tt66yy.reader.data.local.DomainPreferences
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.MirrorDiscoveryResult
import com.tt66yy.reader.data.network.T66yHttpClient
import org.jsoup.Jsoup

/**
 * 免翻镜像自动发现解析器：
 * 优先从当前可用域名（失败自动回退 https://t66y.com）依次请求官方公告帖：
 * - `read.php?tid=1648542`
 * - `htm_data/0612/9/5877.html`
 * 提取并清洗有效镜像域名，过滤广告、图床、网盘与第三方工具域名。
 */
class MirrorDiscoveryParser(
    private val httpClient: T66yHttpClient,
) {
    private val noticePaths = listOf(
        "read.php?tid=1648542",
        "htm_data/0612/9/5877.html",
    )

    /** 匹配常见完整 URL 或裸域名（如 地址一：ce.xxx.info / https://cl.1234x.xyz） */
    private val domainRegex = Regex(
        pattern = """(?:https?://)?([a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9-]{1,63})+\.(?:info|com|net|org|xyz|cc|top|me|la|pw|site|club|biz|co|io))""",
        option = RegexOption.IGNORE_CASE,
    )

    private val updateHintRegex = Regex(
        pattern = """(?:更新[時間时间日期]?|最新地址|最後更新|最后更新)[^。\n\r]{0,36}""",
    )

    suspend fun discoverMirrors(): MirrorDiscoveryResult {
        val candidateBases = buildList {
            add(httpClient.activeBaseUrl)
            if (!httpClient.activeBaseUrl.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true)) {
                add(DomainState.PERMANENT_BASE_URL)
            }
        }

        var lastError: String? = null
        var lastDiagnostics = null as com.tt66yy.reader.data.model.NetworkDiagnostics?
        var lastUrl = ""

        for (base in candidateBases) {
            for (path in noticePaths) {
                val url = httpClient.buildUrl(path, baseUrl = base)
                lastUrl = url
                val fetch = httpClient.getHtml(url)
                lastDiagnostics = fetch.diagnostics

                if (!fetch.isSuccessful || fetch.html.isBlank()) {
                    lastError = fetch.diagnostics.errorMessage ?: "请求公告帖失败 ($url)"
                    continue
                }

                val parsed = parseMirrorsFromHtml(fetch.html)
                if (parsed.first.isNotEmpty()) {
                    return MirrorDiscoveryResult(
                        discoveredDomains = parsed.first,
                        sourceUrl = fetch.diagnostics.finalUrl.ifBlank { url },
                        updatedHint = parsed.second,
                        errorMessage = null,
                        diagnostics = fetch.diagnostics,
                    )
                } else {
                    lastError = "公告页未匹配到有效免翻域名 ($url)"
                }
            }
        }

        return MirrorDiscoveryResult(
            discoveredDomains = emptyList(),
            sourceUrl = lastUrl,
            updatedHint = null,
            errorMessage = lastError ?: "未能从官方公告帖获取到镜像域名",
            diagnostics = lastDiagnostics,
        )
    }

    internal fun parseMirrorsFromHtml(html: String): Pair<List<String>, String?> {
        val doc = Jsoup.parse(html)
        val contentBlocks = doc.select("div.tpc_content, div.tpc_cont, td.tpc_content")
        val targetRoot = contentBlocks.firstOrNull() ?: doc.body()
        val found = LinkedHashSet<String>()

        // 1. 优先从正文 <a> 标签提取（含 viidii 跳板解包）
        targetRoot?.select("a[href]")?.forEach { a ->
            val unwrapped = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
            extractDomainsFromText(unwrapped, found)
            extractDomainsFromText(a.text(), found)
        }

        // 2. 从正文纯文本正则提取（兼容 “地址一：ce.xxx.info” 等无链接写法）
        val plainText = targetRoot?.text().orEmpty()
        extractDomainsFromText(plainText, found)

        val updateHint = updateHintRegex.find(plainText)?.value?.trim()
        return found.toList() to updateHint
    }

    private fun extractDomainsFromText(text: String, sink: MutableSet<String>) {
        if (text.isBlank()) return
        domainRegex.findAll(text).forEach { match ->
            val host = match.groupValues[1].lowercase().trimEnd('.')
            if (isValidMirrorHost(host)) {
                DomainPreferences.normalizeBaseUrl("https://$host")?.let { sink.add(it) }
            }
        }
    }

    private fun isValidMirrorHost(host: String): Boolean {
        if (host.length < 4 || !host.contains('.')) return false
        if (host == "t66y.com" || host == "www.t66y.com") return false

        // 过滤常见文件名误判（如 xxx.html / xxx.php 不会命中 TLD，但防 js/css/png）
        val blockedKeywords = listOf(
            "rmdown",
            "fhpan",
            "github",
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
            "1024.app",
            "firefox",
            "chrome",
        )
        return blockedKeywords.none { host.contains(it) }
    }
}
