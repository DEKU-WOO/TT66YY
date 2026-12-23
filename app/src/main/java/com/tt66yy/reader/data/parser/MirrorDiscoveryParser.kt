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
 * 全动态三跳镜像发现引擎（零硬编码发布页/临时镜像域名）：
 *
 * - 第一跳（fid=7 置顶动态发现）：请求 `${baseUrl}/thread0806.php?fid=7&page=1`（失败自动回退 `https://t66y.com`），
 *   仅扫描「普通主題 / 普通主题」分隔行上方的置顶区行，按标题关键词动态匹配官方地址公告帖并提取真实 `href`；
 *   仅当置顶区未匹配到时，才依次回退到 `htm_data/0612/9/5877.html`、`read.php?tid=1648542`。
 *
 * - 第二跳（公告帖动态提取发布页）：优先定位公告帖正文「发布页 / 發布頁 / 第三，发布页」区块附近
 *   紧邻的域名链接与代码块域名，零硬编码旧发布页域名。
 *
 * - 第三跳（多跳防误判发布页解析，最多 3 跳）：Layer 1 OkHttp 快通道 + Layer 2 离屏无头 WebView 兜底。
 *   若未匹配到标准「访问本站 / 最新地址一/二/三」多镜像列表，而仅提取到 1 个带有
 *   「最新地址 / 发布页 / 及时更新收藏夹 / 点击进入」等引导文案的链接（或 meta/JS 跳转），
 *   绝不写入镜像列表或设为 activeBaseUrl，而是自动跟进继续解析（`visited` 集合防死循环，最多 3 跳）。
 */
class MirrorDiscoveryParser(
    private val httpClient: T66yHttpClient,
    private val domainManager: DomainManager,
    private val webViewMirrorFallback: WebViewMirrorFallback,
) {
    private data class NoticeTarget(
        val path: String,
        val label: String,
    )

    internal data class PublishPageParseResult(
        val mirrors: List<String>,
        val isStandardMirrorList: Boolean,
        val redirectCandidateUrl: String?,
        val isForumHomepage: Boolean,
        val updateHint: String?,
    )

    private val fallbackNoticePaths = listOf(
        "htm_data/0612/9/5877.html",
        "read.php?tid=1648542",
    )

    private val domainRegex = Regex(
        pattern = """(?:https?://)?([a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9-]{1,63})+\.[a-z]{2,})""",
        option = RegexOption.IGNORE_CASE,
    )

    private val fullUrlRegex = Regex(
        pattern = """https?://[a-zA-Z0-9.-]+\.[a-z]{2,}(?:/[^\s"'<>()（）【】\[\]]*)?""",
        option = RegexOption.IGNORE_CASE,
    )

    private val numberedLatestAddressRegex = Regex(
        pattern = """最新[地网網]址\s*[一二三四五六七八九十1-9]\s*[:：]?\s*(?:https?://)?([a-zA-Z0-9.-]+\.[a-z]{2,})""",
        option = RegexOption.IGNORE_CASE,
    )

    private val plainLatestAddressRegex = Regex(
        pattern = """最新[地网網]址\s*[:：]\s*(?:https?://)?([a-zA-Z0-9.-]+\.[a-z]{2,})""",
        option = RegexOption.IGNORE_CASE,
    )

    private val publishAnchorRegex = Regex(
        pattern = """(?:第三[，,、.\s]*[發发][布佈][頁页]|最新[發发][布佈][頁页]|地址[發发][布佈][頁页]|[發发][布佈][頁页][：:\s（(]*)""",
    )

    private val nextSectionStopRegex = Regex(
        pattern = """(?:第[四五六七八九]|[四五六七八九][，,、.\s]|官方[客]?[戶户]端|免[費费][郵邮]箱|自[動动]回[復复]|[電电][報报]群|Telegram)""",
        option = RegexOption.IGNORE_CASE,
    )

    private val updateHintRegex = Regex(
        pattern = """(?:更新[時間时间日期]?|最新地址|最後更新|最后更新)[^。\n\r]{0,36}""",
    )

    private val metaRefreshUrlRegex = Regex(
        pattern = """url\s*=\s*['"]?([^'">\s;]+)""",
        option = RegexOption.IGNORE_CASE,
    )

    private val jsRedirectRegex = Regex(
        pattern = """(?:window\.)?(?:top\.)?location(?:\.href)?\s*=\s*['"]([^'"]+)['"]|(?:window\.)?location\.(?:replace|assign)\(\s*['"]([^'"]+)['"]\s*\)""",
        option = RegexOption.IGNORE_CASE,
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
        val encounteredPublishHosts = LinkedHashSet<String>()

        // ==================== 第一跳：从 fid=7 置顶区动态查找公告帖 ====================
        var hop1ForumHost: String? = null
        var hop1SourceUrl: String? = null
        var hop1SourceLabel = "置顶公告"
        var publishCandidates: List<String> = emptyList()

        outer@ for (forumBase in candidateForumBases) {
            val forumHost = forumBase.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
            val noticeTargets = LinkedHashMap<String, NoticeTarget>()

            // 1A. 请求 fid=7 技術討論區第 1 页，仅扫描“普通主題/普通主题”上方置顶区
            val boardUrl = httpClient.buildUrl(FID7_BOARD_PATH, baseUrl = forumBase)
            lastSourceUrl = boardUrl
            val boardFetch = httpClient.getHtml(boardUrl, allowFailover = false)
            lastDiagnostics = boardFetch.diagnostics

            if (boardFetch.isSuccessful && boardFetch.html.isNotBlank()) {
                if (HtmlParseUtils.isLikelyPublishOrRedirectHtml(boardFetch.html)) {
                    // 该候选域名本身就是非论坛发布页/跳转页，记录为脏域名并跳过，回退下一个候选（直至 t66y.com）
                    if (forumHost.isNotBlank() && forumHost != "t66y.com" && !forumHost.endsWith(".t66y.com")) {
                        encounteredPublishHosts.add(forumHost)
                    }
                    lastError = "第一跳域名 $forumHost 实为非论坛跳转页，已自动跳过"
                    continue
                }

                val pinnedPaths = extractPinnedNoticePaths(boardFetch.html)
                pinnedPaths.forEach { path ->
                    val normalizedKey = path.trimStart('/').lowercase()
                    noticeTargets.putIfAbsent(normalizedKey, NoticeTarget(path = path, label = "置顶公告"))
                }
            } else {
                val code = boardFetch.diagnostics.httpStatusCode
                lastError = "第一跳请求 fid=7 失败 ($boardUrl): ${boardFetch.diagnostics.errorMessage ?: "HTTP $code"}"
                // 网络不可达或 403 时直接切换下一个论坛域名（最终回退 https://t66y.com）
                if (code == 0 || code == 403) {
                    continue
                }
            }

            // 1B. 仅当置顶区未匹配到（或置顶匹配帖均无法提取）时，依次回退固定路径
            fallbackNoticePaths.forEach { fallbackPath ->
                val normalizedKey = fallbackPath.trimStart('/').lowercase()
                noticeTargets.putIfAbsent(normalizedKey, NoticeTarget(path = fallbackPath, label = "兜底公告"))
            }

            // ==================== 第二跳：读取公告帖动态提取最新发布页域名 ====================
            for (target in noticeTargets.values) {
                val noticeUrl = httpClient.buildUrl(target.path, baseUrl = forumBase)
                lastSourceUrl = noticeUrl
                val fetch = httpClient.getHtml(noticeUrl, allowFailover = false)
                lastDiagnostics = fetch.diagnostics

                if (!fetch.isSuccessful || fetch.html.isBlank()) {
                    lastError = "第一跳请求${target.label}失败 ($noticeUrl): ${fetch.diagnostics.errorMessage ?: "HTTP ${fetch.diagnostics.httpStatusCode}"}"
                    continue
                }

                if (HtmlParseUtils.isLikelyPublishOrRedirectHtml(fetch.html)) {
                    if (forumHost.isNotBlank() && forumHost != "t66y.com" && !forumHost.endsWith(".t66y.com")) {
                        encounteredPublishHosts.add(forumHost)
                    }
                    lastError = "域名 $forumHost 返回非论坛跳转页，已切换下一个候选"
                    break
                }

                val extractedPublishUrls = extractPublishPageUrls(
                    html = fetch.html,
                    excludeForumHost = forumHost,
                )
                if (extractedPublishUrls.isNotEmpty()) {
                    hop1ForumHost = forumHost.ifBlank { forumBase }
                    hop1SourceUrl = fetch.diagnostics.finalUrl.ifBlank { noticeUrl }
                    hop1SourceLabel = target.label
                    publishCandidates = extractedPublishUrls
                    break@outer
                } else {
                    lastError = "${target.label}未提取到发布页地址 ($noticeUrl)"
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
                errorMessage = lastError ?: "未能从 fid=7 置顶公告帖获取到动态发布页",
                diagnostics = lastDiagnostics,
                encounteredPublishHosts = encounteredPublishHosts.toList(),
            )
        }

        // ==================== 第三跳：多跳防误判发布页解析（最多 3 跳） ====================
        val visitedUrls = LinkedHashSet<String>()
        val visitedHosts = LinkedHashSet<String>()
        var lastPublishChain = listOf<String>()
        var lastPublishHttpCode = 0
        var lastPublishFinalUrl = publishCandidates.first()

        for (initialPublishUrl in publishCandidates) {
            var currentUrl: String? = initialPublishUrl
            val hopHosts = mutableListOf<String>()

            for (hop in 1..MAX_PUBLISH_HOPS) {
                val targetUrl = currentUrl?.let { normalizeNavigableUrl(it) } ?: break
                val targetHost = targetUrl.toHttpUrlOrNull()?.host?.lowercase() ?: break

                // visited 防死循环（同时校验 URL 与去除 www. 后的 host）
                if (!visitedUrls.add(targetUrl) || isHostVisited(targetHost, visitedHosts)) {
                    break
                }
                visitedHosts.add(targetHost)
                appendHostIfDistinct(hopHosts, targetHost)
                lastPublishChain = hopHosts.toList()
                lastPublishFinalUrl = targetUrl

                // Layer 1: OkHttp 快通道（剥离站内 Referer 与 Sec-Fetch-Site）
                val publishFetch = httpClient.getExternalHtml(targetUrl)
                lastDiagnostics = publishFetch.diagnostics
                lastPublishHttpCode = publishFetch.diagnostics.httpStatusCode
                val finalUrl = publishFetch.diagnostics.finalUrl
                    .ifBlank { targetUrl }
                    .let { normalizeNavigableUrl(it) ?: targetUrl }
                val finalHost = finalUrl.toHttpUrlOrNull()?.host?.lowercase().orEmpty().ifBlank { targetHost }
                lastPublishFinalUrl = finalUrl

                if (!DomainPreferences.isSameHostIgnoringWww(finalHost, targetHost)) {
                    visitedHosts.add(finalHost)
                    appendHostIfDistinct(hopHosts, finalHost)
                    lastPublishChain = hopHosts.toList()
                }

                val excludeHosts = buildExcludeHostSet(
                    visitedHosts = visitedHosts,
                    encounteredPublishHosts = encounteredPublishHosts,
                    targetHost,
                    finalHost,
                )
                var nextHopUrl: String? = null

                if (publishFetch.isSuccessful && publishFetch.html.isNotBlank()) {
                    val okParsed = parsePublishPageHtml(
                        html = publishFetch.html,
                        excludeHosts = excludeHosts,
                    )

                    if (okParsed.isForumHomepage) {
                        val forumMirror = DomainPreferences.normalizeBaseUrl(finalUrl)
                        if (forumMirror != null && !forumMirror.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true)) {
                            val previousPublishHosts = hopHosts.filterNot {
                                DomainPreferences.isSameHostIgnoringWww(it, finalHost)
                            }
                            encounteredPublishHosts.addAll(previousPublishHosts)
                            encounteredPublishHosts.removeAll { DomainPreferences.isSameHostIgnoringWww(it, finalHost) }
                            return buildSuccessResult(
                                mirrors = listOf(forumMirror),
                                existingMirrorSet = existingMirrorSet,
                                hop1ForumHost = hop1ForumHost ?: "论坛",
                                hop1SourceLabel = hop1SourceLabel,
                                hop1SourceUrl = hop1SourceUrl ?: lastSourceUrl,
                                publishHostChain = previousPublishHosts.ifEmpty { listOf(targetHost) },
                                publishFinalUrl = finalUrl,
                                channel = "OkHttp",
                                httpStatusCode = publishFetch.diagnostics.httpStatusCode,
                                updateHint = okParsed.updateHint,
                                diagnostics = publishFetch.diagnostics,
                                encounteredPublishHosts = encounteredPublishHosts.toList(),
                            )
                        }
                    }

                    // 只要不是真实论坛页，当前节点就是发布页/跳转页，记入脏域名防御列表
                    encounteredPublishHosts.add(targetHost)
                    encounteredPublishHosts.add(finalHost)

                    if (okParsed.isStandardMirrorList && okParsed.mirrors.isNotEmpty()) {
                        return buildSuccessResult(
                            mirrors = okParsed.mirrors,
                            existingMirrorSet = existingMirrorSet,
                            hop1ForumHost = hop1ForumHost ?: "论坛",
                            hop1SourceLabel = hop1SourceLabel,
                            hop1SourceUrl = hop1SourceUrl ?: lastSourceUrl,
                            publishHostChain = hopHosts,
                            publishFinalUrl = finalUrl,
                            channel = "OkHttp",
                            httpStatusCode = publishFetch.diagnostics.httpStatusCode,
                            updateHint = okParsed.updateHint,
                            diagnostics = publishFetch.diagnostics,
                            encounteredPublishHosts = encounteredPublishHosts.toList(),
                        )
                    }

                    if (!okParsed.redirectCandidateUrl.isNullOrBlank()) {
                        nextHopUrl = okParsed.redirectCandidateUrl
                    }
                }

                // 若 Layer 1 未拿到标准镜像也未提取到跳转链接，尝试 Layer 2 离屏无头 WebView 兜底
                if (nextHopUrl == null) {
                    val rendered = webViewMirrorFallback.fetchRenderedPage(finalUrl)
                    if (rendered != null) {
                        val wvFinalUrl = rendered.finalUrl
                            .takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
                            ?.let { normalizeNavigableUrl(it) }
                            ?: finalUrl
                        val wvFinalHost = wvFinalUrl.toHttpUrlOrNull()?.host?.lowercase().orEmpty().ifBlank { finalHost }
                        if (!DomainPreferences.isSameHostIgnoringWww(wvFinalHost, finalHost)) {
                            visitedHosts.add(wvFinalHost)
                            appendHostIfDistinct(hopHosts, wvFinalHost)
                            lastPublishChain = hopHosts.toList()
                        }

                        val wvExcludeHosts = buildExcludeHostSet(
                            visitedHosts = visitedHosts,
                            encounteredPublishHosts = encounteredPublishHosts,
                            targetHost,
                            finalHost,
                            wvFinalHost,
                        )
                        val wvParsed = parsePublishPageWebViewPayload(
                            outerHtml = rendered.outerHtml,
                            innerText = rendered.innerText,
                            anchorLines = rendered.anchorLines,
                            excludeHosts = wvExcludeHosts,
                        )

                        if (wvParsed.isForumHomepage) {
                            val forumMirror = DomainPreferences.normalizeBaseUrl(wvFinalUrl)
                            if (forumMirror != null && !forumMirror.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true)) {
                                val previousPublishHosts = hopHosts.filterNot {
                                    DomainPreferences.isSameHostIgnoringWww(it, wvFinalHost)
                                }
                                encounteredPublishHosts.addAll(previousPublishHosts)
                                encounteredPublishHosts.removeAll { DomainPreferences.isSameHostIgnoringWww(it, wvFinalHost) }
                                return buildSuccessResult(
                                    mirrors = listOf(forumMirror),
                                    existingMirrorSet = existingMirrorSet,
                                    hop1ForumHost = hop1ForumHost ?: "论坛",
                                    hop1SourceLabel = hop1SourceLabel,
                                    hop1SourceUrl = hop1SourceUrl ?: lastSourceUrl,
                                    publishHostChain = previousPublishHosts.ifEmpty { listOf(targetHost) },
                                    publishFinalUrl = wvFinalUrl,
                                    channel = "WebView",
                                    httpStatusCode = lastPublishHttpCode,
                                    updateHint = wvParsed.updateHint,
                                    diagnostics = publishFetch.diagnostics,
                                    encounteredPublishHosts = encounteredPublishHosts.toList(),
                                )
                            }
                        }

                        encounteredPublishHosts.add(targetHost)
                        encounteredPublishHosts.add(finalHost)
                        encounteredPublishHosts.add(wvFinalHost)

                        if (wvParsed.isStandardMirrorList && wvParsed.mirrors.isNotEmpty()) {
                            return buildSuccessResult(
                                mirrors = wvParsed.mirrors,
                                existingMirrorSet = existingMirrorSet,
                                hop1ForumHost = hop1ForumHost ?: "论坛",
                                hop1SourceLabel = hop1SourceLabel,
                                hop1SourceUrl = hop1SourceUrl ?: lastSourceUrl,
                                publishHostChain = hopHosts,
                                publishFinalUrl = wvFinalUrl,
                                channel = "WebView",
                                httpStatusCode = lastPublishHttpCode,
                                updateHint = wvParsed.updateHint,
                                diagnostics = publishFetch.diagnostics,
                                encounteredPublishHosts = encounteredPublishHosts.toList(),
                            )
                        }

                        if (!wvParsed.redirectCandidateUrl.isNullOrBlank()) {
                            nextHopUrl = wvParsed.redirectCandidateUrl
                        }
                    }
                }

                if (nextHopUrl != null) {
                    if (hop < MAX_PUBLISH_HOPS) {
                        currentUrl = nextHopUrl
                        continue
                    } else {
                        lastError = "发布页跟进已达上限($MAX_PUBLISH_HOPS 跳)，拒绝将引导链接 $nextHopUrl 误判为论坛镜像"
                        break
                    }
                } else {
                    lastError = "发布页 $finalHost (HTTP $lastPublishHttpCode) 未提取到标准镜像列表"
                    break
                }
            }
        }

        val failedPath = buildHopChainText(
            hop1ForumHost = hop1ForumHost ?: "论坛",
            hop1SourceLabel = hop1SourceLabel,
            publishHostChain = lastPublishChain,
        )
        val failText = "镜像抓取失败：通过 $failedPath (HTTP $lastPublishHttpCode) 未提取到有效论坛镜像"
        return MirrorDiscoveryResult(
            discoveredDomains = emptyList(),
            sourceUrl = hop1SourceUrl ?: lastSourceUrl,
            publishPageUrl = lastPublishFinalUrl,
            hopSummary = failText,
            updatedHint = null,
            channel = "OkHttp+WebView",
            httpStatusCode = lastPublishHttpCode,
            errorMessage = lastError ?: failText,
            diagnostics = lastDiagnostics,
            encounteredPublishHosts = encounteredPublishHosts.toList(),
        )
    }

    private fun buildSuccessResult(
        mirrors: List<String>,
        existingMirrorSet: Set<String>,
        hop1ForumHost: String,
        hop1SourceLabel: String,
        hop1SourceUrl: String,
        publishHostChain: List<String>,
        publishFinalUrl: String,
        channel: String,
        httpStatusCode: Int,
        updateHint: String?,
        diagnostics: NetworkDiagnostics?,
        encounteredPublishHosts: List<String>,
    ): MirrorDiscoveryResult {
        val cleanMirrors = mirrors
            .mapNotNull { DomainPreferences.normalizeBaseUrl(it) }
            .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            .filterNot { url ->
                encounteredPublishHosts.any { pub -> DomainPreferences.isHostMatchingSet(url, setOf(pub)) }
            }
            .distinct()

        val newSet = cleanMirrors.map { it.lowercase() }.toSet()
        val isUnchanged = existingMirrorSet.isNotEmpty() && existingMirrorSet == newSet
        val pathText = buildHopChainText(
            hop1ForumHost = hop1ForumHost,
            hop1SourceLabel = hop1SourceLabel,
            publishHostChain = publishHostChain,
        )
        val channelTag = if (channel.equals("WebView", ignoreCase = true)) " [WebView]" else ""
        val statusSuffix = if (isUnchanged) {
            "（与现有地址相同，无新增）"
        } else {
            "（已替换旧地址）"
        }
        val summary = "通过 $pathText$channelTag 抓到 ${cleanMirrors.size} 个镜像$statusSuffix"

        return MirrorDiscoveryResult(
            discoveredDomains = cleanMirrors,
            sourceUrl = hop1SourceUrl,
            publishPageUrl = publishFinalUrl,
            hopSummary = summary,
            updatedHint = updateHint,
            channel = channel,
            httpStatusCode = httpStatusCode,
            isUnchanged = isUnchanged,
            errorMessage = null,
            diagnostics = diagnostics,
            encounteredPublishHosts = encounteredPublishHosts,
        )
    }

    private fun buildHopChainText(
        hop1ForumHost: String,
        hop1SourceLabel: String,
        publishHostChain: List<String>,
    ): String {
        val segments = mutableListOf<String>()
        segments.add(hop1ForumHost)
        segments.add(hop1SourceLabel)
        publishHostChain.distinct().forEach { host ->
            segments.add("发布页 $host")
        }
        return segments.joinToString(" -> ")
    }

    /**
     * 优先轮询已知可用动态镜像（当前激活镜像排第一，跳过已知发布页脏域名），
     * 永久主站 https://t66y.com 放最后兜底。
     */
    private fun buildForumCandidateOrder(): List<String> {
        val state = domainManager.domainState.value
        val active = state.activeBaseUrl
        val ordered = LinkedHashSet<String>()

        if (!active.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) &&
            active.isNotBlank() &&
            !domainManager.isKnownPublishHost(active)
        ) {
            ordered.add(active)
        }
        state.allAvailableDomains
            .filterNot { it.equals(DomainState.PERMANENT_BASE_URL, ignoreCase = true) }
            .filterNot { domainManager.isKnownPublishHost(it) }
            .forEach { ordered.add(it) }
        ordered.add(DomainState.PERMANENT_BASE_URL)
        return ordered.toList()
    }

    /**
     * 第一跳解析：仅扫描 `fid=7` 第 1 页「普通主題 / 普通主题」分隔行上方的置顶区行，
     * 按标题关键词匹配官方地址公告帖，返回按匹配优先级排序的真实 `href` 列表。
     */
    internal fun extractPinnedNoticePaths(html: String): List<String> {
        val doc = Jsoup.parse(html)
        val allRows = doc.select("#ajaxtable tbody tr, table#ajaxtable tr")
            .ifEmpty { doc.select("tr.tr3.t_one, tr.tr3") }
        if (allRows.isEmpty()) return emptyList()

        val separatorIndex = allRows.indexOfFirst { row ->
            val text = row.text()
            text.contains("普通主題") || text.contains("普通主题")
        }
        val pinnedRows = if (separatorIndex > 0) {
            allRows.take(separatorIndex)
        } else {
            allRows.filter { isExplicitPinnedRow(it) }
        }

        val scored = mutableListOf<Pair<Int, String>>()
        val seenHrefs = HashSet<String>()

        for (row in pinnedRows) {
            val anchor = row.selectFirst("td.tal h3 a[href]")
                ?: row.selectFirst("h3 a[href]")
                ?: row.selectFirst("td.tal a[href*=htm_data], td.tal a[href*=read.php]")
                ?: continue

            val rawHref = anchor.attr("href").trim()
            if (rawHref.isBlank() ||
                rawHref.startsWith("javascript:", ignoreCase = true) ||
                rawHref.startsWith("#") ||
                rawHref.contains("notice.php", ignoreCase = true)
            ) {
                continue
            }

            val title = anchor.text().trim()
            val score = scoreOfficialNoticeTitle(title)
            if (score > 0) {
                val normalizedKey = rawHref.trimStart('/').lowercase()
                if (seenHrefs.add(normalizedKey)) {
                    scored.add(score to rawHref.trimStart('/'))
                }
            }
        }

        return scored
            .sortedByDescending { it.first }
            .map { it.second }
    }

    private fun isExplicitPinnedRow(row: Element): Boolean {
        val rowHtml = row.html().lowercase()
        val rowText = row.text()
        if (rowHtml.contains("headtopic") || rowHtml.contains("top.gif")) return true
        if (rowText.contains("置頂") || rowText.contains("置顶")) return true
        val firstCellText = row.selectFirst("td")?.text()?.trim().orEmpty()
        return firstCellText.contains("↑") || firstCellText.contains("頂") || firstCellText.contains("顶")
    }

    internal fun scoreOfficialNoticeTitle(rawTitle: String): Int {
        val title = rawTitle.replace(Regex("\\s+"), "")
        if (title.isBlank()) return 0

        val hasFreeBypass = title.contains("免翻") || title.contains("免牆") || title.contains("免墙")
        val hasAddress = title.contains("地址") || title.contains("網址") || title.contains("网址")
        val hasPermanentDomain = title.contains("永久域名") || title.contains("永久地址")
        val hasOfficialClient = title.contains("官方客戶端") || title.contains("官方客户端")
        val hasPublishPage = title.contains("发布页") || title.contains("發布頁") || title.contains("發佈頁")
        val hasLatestAddress = title.contains("最新地址") || title.contains("最新網址") || title.contains("最新网址")

        return when {
            hasFreeBypass && hasAddress && hasPermanentDomain -> 100
            hasFreeBypass && hasAddress && (hasPublishPage || hasLatestAddress) -> 95
            hasOfficialClient && (hasFreeBypass || hasAddress || hasPermanentDomain || hasPublishPage) -> 90
            (hasLatestAddress || hasPublishPage) && (hasPermanentDomain || hasFreeBypass || title.contains("官方")) -> 85
            hasPermanentDomain && hasAddress -> 75
            else -> 0
        }
    }

    /**
     * 第二跳解析：从公告帖正文中动态提取“发布页”URL（零硬编码发布页域名），
     * 优先定位“发布页 / 發布頁 / 第三，发布页”区块附近紧邻的域名链接与代码块域名。
     */
    internal fun extractPublishPageUrls(
        html: String,
        excludeForumHost: String,
    ): List<String> {
        val doc = Jsoup.parse(html)
        val contentRoot = doc.selectFirst("div.tpc_content, div.tpc_cont, td.tpc_content") ?: doc.body()
            ?: return emptyList()

        val excludeHosts = buildSet {
            if (excludeForumHost.isNotBlank()) add(excludeForumHost.lowercase())
        }
        val prioritized = LinkedHashSet<String>()
        val fallback = LinkedHashSet<String>()

        val structuredText = contentRoot.html()
            .replace(Regex("""<(?:br|/p|/div|/li|/tr|/pre|/code)\b[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .let { Jsoup.parse(it).text() }
        val plainText = contentRoot.text()

        // 1. 优先定位“发布页 / 發布頁 / 第三，发布页”区块紧邻窗口（遇下一章节自动截断，防止串段）
        publishAnchorRegex.findAll(structuredText).forEach { match ->
            val start = match.range.first
            val rawEnd = (match.range.last + 260).coerceAtMost(structuredText.length)
            var window = structuredText.substring(start, rawEnd)
            val afterAnchorOffset = (match.range.last - start + 1).coerceAtMost(window.length)
            val stopMatch = nextSectionStopRegex.find(window, startIndex = afterAnchorOffset)
            if (stopMatch != null) {
                window = window.substring(0, stopMatch.range.first)
            }
            extractNavigableUrlsFromText(window, excludeHosts, prioritized, isPublishPage = true)
        }

        // 2. 检查紧邻发布页说明的 <code> / <pre> 代码块域名
        contentRoot.select("code, pre").forEach { codeEl ->
            val codeText = codeEl.text().trim()
            if (codeText.isBlank()) return@forEach
            val surrounding = buildElementContextText(codeEl)
            if (containsPublishSectionKeyword(surrounding) && !isNonPublishUtilityContext(surrounding)) {
                extractNavigableUrlsFromText(codeText, excludeHosts, prioritized, isPublishPage = true)
            }
        }

        // 3. 扫描正文内所有 <a> 链接，优先命中发布页附近链接
        contentRoot.select("a[href]").forEach { a ->
            val unwrapped = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
            val linkText = a.text().trim()
            val surrounding = buildElementContextText(a)
            if (isNonPublishUtilityContext(linkText)) return@forEach

            val isNearPublishAnchor = containsPublishSectionKeyword(surrounding) ||
                containsPublishSectionKeyword(linkText) ||
                surrounding.contains("第三")
            val targetSet = if (isNearPublishAnchor && !isNonPublishUtilityContext(surrounding)) {
                prioritized
            } else {
                fallback
            }
            extractNavigableUrlsFromText(unwrapped, excludeHosts, targetSet, isPublishPage = true)
            extractNavigableUrlsFromText(linkText, excludeHosts, targetSet, isPublishPage = true)
        }

        // 4. 正文其余纯文本域名作为低优先级兜底
        extractNavigableUrlsFromText(plainText, excludeHosts, fallback, isPublishPage = true)
        return deduplicateByUrlAndHost(prioritized.toList() + fallback.toList())
    }

    private fun buildElementContextText(el: Element): String {
        val prevText = el.previousSibling()?.outerHtml()
            ?.let { Jsoup.parse(it).text() }
            .orEmpty()
            .takeLast(80)
        val parentText = el.parent()?.text().orEmpty().take(160)
        return "$prevText $parentText ${el.text()}".trim()
    }

    private fun containsPublishSectionKeyword(text: String): Boolean {
        return text.contains("发布页") ||
            text.contains("發布頁") ||
            text.contains("發佈頁")
    }

    private fun isNonPublishUtilityContext(text: String): Boolean {
        val lower = text.lowercase()
        return listOf(
            "客户端", "客戶端", "下载", "下載", "教程", "邮箱", "郵箱",
            "telegram", "电报", "電報", "测试地址", "測試地址", "发布器", "發布器",
            "ios", "android", "windows", "mac", "apk", "ipa",
        ).any { lower.contains(it) }
    }

    /**
     * 第三跳解析（Layer 1 OkHttp）：区分「标准多镜像列表」与「单链接发布页/收藏夹跳转引导页」。
     */
    internal fun parsePublishPageHtml(
        html: String,
        excludeHosts: Set<String>,
    ): PublishPageParseResult {
        if (HtmlParseUtils.isLikelyForumHtml(html)) {
            return PublishPageParseResult(
                mirrors = emptyList(),
                isStandardMirrorList = false,
                redirectCandidateUrl = null,
                isForumHomepage = true,
                updateHint = null,
            )
        }

        val doc = Jsoup.parse(html)
        val bodyText = doc.body()?.text().orEmpty()
        val updateHint = updateHintRegex.find(bodyText)?.value?.trim()

        val numberedMirrors = LinkedHashSet<String>()
        val plainLatestMirrors = LinkedHashSet<String>()
        val visitSectionMirrors = LinkedHashSet<String>()
        val explicitMirrors = LinkedHashSet<String>()
        val secondaryMirrors = LinkedHashSet<String>()
        val redirectCandidates = LinkedHashSet<String>()

        // 1. 提取带编号的“最新地址一~九/1~9”与不带编号的“最新地址: domain”
        extractByRegex(numberedLatestAddressRegex, bodyText, excludeHosts, numberedMirrors)
        extractByRegex(plainLatestAddressRegex, bodyText, excludeHosts, plainLatestMirrors)

        // 2. 定位“访问本站/訪問本站”标准区块
        val visitSection = locateVisitSiteSection(doc)
        if (visitSection != null) {
            collectMirrorsAndRedirectsFromElement(
                root = visitSection,
                excludeHosts = excludeHosts,
                explicitSink = visitSectionMirrors,
                secondarySink = secondaryMirrors,
                redirectSink = redirectCandidates,
            )
        }

        // 3. 扫描全页 <a> 与文本行
        collectMirrorsAndRedirectsFromElement(
            root = doc.body() ?: doc,
            excludeHosts = excludeHosts,
            explicitSink = explicitMirrors,
            secondarySink = secondaryMirrors,
            redirectSink = redirectCandidates,
        )

        // 4. 扫描 <script> 代码块中的镜像列表或 JS 跳转
        doc.select("script").forEach { scriptEl ->
            val scriptCode = scriptEl.data()
            if (scriptCode.isNotBlank()) {
                extractByRegex(numberedLatestAddressRegex, scriptCode, excludeHosts, numberedMirrors)
                extractByRegex(plainLatestAddressRegex, scriptCode, excludeHosts, plainLatestMirrors)
                if (scriptCode.contains("最新地址") || scriptCode.contains("访问本站") || scriptCode.contains("urls")) {
                    extractMirrorDomainsFromText(scriptCode, excludeHosts, secondaryMirrors)
                }
            }
        }

        val metaOrJsRedirect = extractMetaOrJsRedirectUrl(doc, excludeHosts)
        if (metaOrJsRedirect != null) {
            redirectCandidates.add(metaOrJsRedirect)
        }

        return decidePublishPageOutcome(
            bodyText = bodyText,
            hasVisitSiteSection = visitSection != null,
            numberedMirrors = numberedMirrors,
            visitSectionMirrors = visitSectionMirrors,
            explicitMirrors = explicitMirrors,
            plainLatestMirrors = plainLatestMirrors,
            secondaryMirrors = secondaryMirrors,
            redirectCandidates = redirectCandidates,
            updateHint = updateHint,
        )
    }

    /**
     * 第三跳解析（Layer 2 WebView）：综合解析渲染后的 outerHtml、innerText 与所有 a[href]。
     */
    internal fun parsePublishPageWebViewPayload(
        outerHtml: String,
        innerText: String,
        anchorLines: List<String>,
        excludeHosts: Set<String>,
    ): PublishPageParseResult {
        if (HtmlParseUtils.isLikelyForumHtml(outerHtml)) {
            return PublishPageParseResult(
                mirrors = emptyList(),
                isStandardMirrorList = false,
                redirectCandidateUrl = null,
                isForumHomepage = true,
                updateHint = null,
            )
        }

        val htmlParsed = if (outerHtml.isNotBlank()) {
            parsePublishPageHtml(outerHtml, excludeHosts)
        } else {
            null
        }
        if (htmlParsed != null && htmlParsed.isStandardMirrorList && htmlParsed.mirrors.isNotEmpty()) {
            return htmlParsed
        }

        val numberedMirrors = LinkedHashSet<String>()
        val plainLatestMirrors = LinkedHashSet<String>()
        val explicitMirrors = LinkedHashSet<String>()
        val secondaryMirrors = LinkedHashSet<String>()
        val redirectCandidates = LinkedHashSet<String>()

        htmlParsed?.mirrors?.forEach { explicitMirrors.add(it) }
        htmlParsed?.redirectCandidateUrl?.let { redirectCandidates.add(it) }

        extractByRegex(numberedLatestAddressRegex, innerText, excludeHosts, numberedMirrors)
        extractByRegex(plainLatestAddressRegex, innerText, excludeHosts, plainLatestMirrors)

        innerText.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isBlank() || isExcludedMirrorLabel(line, line)) return@forEach
            if (isPublishRedirectOnlyLabel(line)) {
                extractNavigableUrlsFromText(line, excludeHosts, redirectCandidates, isPublishPage = false)
            } else if (isExplicitLatestAddressLabel(line)) {
                extractMirrorDomainsFromText(line, excludeHosts, explicitMirrors)
            }
        }

        anchorLines.forEach { entry ->
            val parts = entry.split(" ||| ", limit = 2)
            val linkText = parts.getOrNull(0).orEmpty().trim()
            val href = HtmlParseUtils.unwrapRedirectUrl(parts.getOrNull(1).orEmpty().trim())
            if (isExcludedMirrorLabel(linkText, linkText)) return@forEach

            if (isPublishRedirectOnlyLabel(linkText)) {
                extractNavigableUrlsFromText(href, excludeHosts, redirectCandidates, isPublishPage = false)
                extractNavigableUrlsFromText(linkText, excludeHosts, redirectCandidates, isPublishPage = false)
            } else if (isRedirectGuidanceLabel(linkText)) {
                extractNavigableUrlsFromText(href, excludeHosts, redirectCandidates, isPublishPage = false)
                extractMirrorDomainsFromText(href, excludeHosts, explicitMirrors)
            } else {
                val targetSink = if (isExplicitLatestAddressLabel(linkText)) explicitMirrors else secondaryMirrors
                extractMirrorDomainsFromText(href, excludeHosts, targetSink)
                extractMirrorDomainsFromText(linkText, excludeHosts, targetSink)
            }
        }

        val combinedText = if (innerText.isNotBlank()) innerText else outerHtml
        val updateHint = updateHintRegex.find(innerText)?.value?.trim() ?: htmlParsed?.updateHint
        return decidePublishPageOutcome(
            bodyText = combinedText,
            hasVisitSiteSection = combinedText.contains("访问本站") || combinedText.contains("訪問本站"),
            numberedMirrors = numberedMirrors,
            visitSectionMirrors = emptySet(),
            explicitMirrors = explicitMirrors,
            plainLatestMirrors = plainLatestMirrors,
            secondaryMirrors = secondaryMirrors,
            redirectCandidates = redirectCandidates,
            updateHint = updateHint,
        )
    }

    /**
     * 核心防误判决策器：
     * - 匹配到 >= 2 个有效镜像，视为标准多镜像列表，立即返回；
     * - 若未匹配到多镜像列表，仅得到 1 个候选链接（或显式发布页/收藏夹/点击进入引导链接），
     *   绝不将其当作论坛镜像写入，而是返回 `redirectCandidateUrl` 交由外层继续跟进（最多 3 跳）。
     */
    private fun decidePublishPageOutcome(
        bodyText: String,
        hasVisitSiteSection: Boolean,
        numberedMirrors: Set<String>,
        visitSectionMirrors: Set<String>,
        explicitMirrors: Set<String>,
        plainLatestMirrors: Set<String>,
        secondaryMirrors: Set<String>,
        redirectCandidates: Set<String>,
        updateHint: String?,
    ): PublishPageParseResult {
        val purePublishHosts = redirectCandidates
            .mapNotNull { DomainPreferences.extractNormalizedHost(it) }
            .toSet()

        val rawCombined = LinkedHashSet<String>().apply {
            addAll(numberedMirrors)
            addAll(visitSectionMirrors)
            addAll(explicitMirrors)
            addAll(plainLatestMirrors)
            addAll(secondaryMirrors)
        }

        // 若同时存在明确的多镜像，过滤掉明确标注为“发布页/收藏夹”的链接，防止发布页混入论坛镜像列表
        val filteredMirrors = rawCombined.filterNot { mirror ->
            rawCombined.size > 1 &&
                mirror !in numberedMirrors &&
                mirror !in visitSectionMirrors &&
                DomainPreferences.isHostMatchingSet(mirror, purePublishHosts)
        }.distinctBy { DomainPreferences.extractNormalizedHost(it)?.removePrefix("www.") ?: it.lowercase() }

        // 1. 明确提取到 >= 2 个有效域名：属于标准多镜像发布页
        if (filteredMirrors.size >= 2) {
            return PublishPageParseResult(
                mirrors = filteredMirrors,
                isStandardMirrorList = true,
                redirectCandidateUrl = null,
                isForumHomepage = false,
                updateHint = updateHint,
            )
        }

        // 2. 只有 0 或 1 个候选域名：判断是否属于单链接跳转/发布页引导页
        val uniqueRedirects = deduplicateByUrlAndHost(redirectCandidates.toList())
        val hasGuidanceCopy = isRedirectGuidanceText(bodyText)

        if (filteredMirrors.size == 1) {
            val singleMirror = filteredMirrors.first()
            val singleRedirectUrl = uniqueRedirects.firstOrNull { cand ->
                val mirrorHost = DomainPreferences.extractNormalizedHost(singleMirror)
                val candHost = DomainPreferences.extractNormalizedHost(cand)
                mirrorHost != null && candHost != null && DomainPreferences.isSameHostIgnoringWww(mirrorHost, candHost)
            } ?: uniqueRedirects.firstOrNull() ?: singleMirror

            val looksLikeRedirectOnlyPage = !hasVisitSiteSection &&
                (hasGuidanceCopy || uniqueRedirects.isNotEmpty() || numberedMirrors.isEmpty())

            if (looksLikeRedirectOnlyPage) {
                return PublishPageParseResult(
                    mirrors = emptyList(),
                    isStandardMirrorList = false,
                    redirectCandidateUrl = singleRedirectUrl,
                    isForumHomepage = false,
                    updateHint = updateHint,
                )
            }

            // 命中了“访问本站”区块 + 明确编号“最新地址一”且不含跳转引导文案，才接受单镜像
            return PublishPageParseResult(
                mirrors = filteredMirrors,
                isStandardMirrorList = true,
                redirectCandidateUrl = null,
                isForumHomepage = false,
                updateHint = updateHint,
            )
        }

        // 3. 没有标准镜像，但存在发布页跳转/meta/JS 引导链接：自动跟进
        if (uniqueRedirects.isNotEmpty()) {
            return PublishPageParseResult(
                mirrors = emptyList(),
                isStandardMirrorList = false,
                redirectCandidateUrl = uniqueRedirects.first(),
                isForumHomepage = false,
                updateHint = updateHint,
            )
        }

        return PublishPageParseResult(
            mirrors = emptyList(),
            isStandardMirrorList = false,
            redirectCandidateUrl = null,
            isForumHomepage = false,
            updateHint = updateHint,
        )
    }

    private fun extractMetaOrJsRedirectUrl(
        doc: Document,
        excludeHosts: Set<String>,
    ): String? {
        doc.select("meta[http-equiv]").forEach { meta ->
            if (meta.attr("http-equiv").equals("refresh", ignoreCase = true)) {
                val content = meta.attr("content")
                val rawTarget = metaRefreshUrlRegex.find(content)?.groupValues?.getOrNull(1)?.trim()
                val normalized = normalizeValidNavigableUrl(rawTarget, excludeHosts, isPublishPage = false)
                if (normalized != null) return normalized
            }
        }

        doc.select("script").forEach { script ->
            val code = script.data()
            if (code.isBlank()) return@forEach
            jsRedirectRegex.findAll(code).forEach { match ->
                val rawTarget = match.groupValues.getOrNull(1)?.ifBlank { null }
                    ?: match.groupValues.getOrNull(2)?.ifBlank { null }
                val normalized = normalizeValidNavigableUrl(rawTarget, excludeHosts, isPublishPage = false)
                if (normalized != null) return normalized
            }
        }
        return null
    }

    private fun extractByRegex(
        regex: Regex,
        text: String,
        excludeHosts: Set<String>,
        sink: MutableSet<String>,
    ) {
        if (text.isBlank()) return
        regex.findAll(text).forEach { match ->
            val host = match.groupValues[1].lowercase().trimEnd('.')
            if (isValidCandidateHost(host, excludeHosts, isPublishPage = false)) {
                DomainPreferences.normalizeBaseUrl("https://$host")?.let { sink.add(it) }
            }
        }
    }

    private fun locateVisitSiteSection(doc: Document): Element? {
        val headings = doc.select("h1, h2, h3, h4, h5, p, div, span, strong, b, li")
            .filter { el ->
                val own = el.ownText().trim()
                own.contains("访问本站") || own.contains("訪問本站")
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

    private fun collectMirrorsAndRedirectsFromElement(
        root: Element,
        excludeHosts: Set<String>,
        explicitSink: MutableSet<String>,
        secondarySink: MutableSet<String>,
        redirectSink: MutableSet<String>,
    ) {
        root.select("a[href]").forEach { a ->
            val href = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
            val linkText = a.text().trim()
            val rowText = (a.closest("li, tr, p, div")?.text() ?: linkText).trim()

            if (isExcludedMirrorLabel(linkText, rowText)) {
                return@forEach
            }

            // 明确标为“发布页 / 及时更新收藏夹”的链接，绝不写入镜像列表，仅作为发布页跳转候选
            if (isPublishRedirectOnlyLabel(linkText) ||
                (rowText.length <= 120 && isPublishRedirectOnlyLabel(rowText) && !isNumberedMirrorText(rowText))
            ) {
                extractNavigableUrlsFromText(href, excludeHosts, redirectSink, isPublishPage = false)
                extractNavigableUrlsFromText(linkText, excludeHosts, redirectSink, isPublishPage = false)
                return@forEach
            }

            if (isRedirectGuidanceLabel(linkText) ||
                (rowText.length <= 120 && isRedirectGuidanceLabel(rowText))
            ) {
                extractNavigableUrlsFromText(href, excludeHosts, redirectSink, isPublishPage = false)
            }

            val isExplicitLatest = isExplicitLatestAddressLabel(linkText) ||
                (rowText.length <= 120 && isExplicitLatestAddressLabel(rowText))

            val targetSink = if (isExplicitLatest) explicitSink else secondarySink
            extractMirrorDomainsFromText(href, excludeHosts, targetSink)
            extractMirrorDomainsFromText(linkText, excludeHosts, targetSink)
        }

        val lines = root.html()
            .replace(Regex("""<(?:br|/p|/div|/li|/tr)\b[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .let { Jsoup.parse(it).text() }
            .lines()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isBlank()) continue
            if (isExcludedMirrorLabel(line, line)) continue
            if (isPublishRedirectOnlyLabel(line) && !isNumberedMirrorText(line)) {
                extractNavigableUrlsFromText(line, excludeHosts, redirectSink, isPublishPage = false)
            } else if (isExplicitLatestAddressLabel(line)) {
                extractMirrorDomainsFromText(line, excludeHosts, explicitSink)
            }
        }
    }

    private fun isNumberedMirrorText(text: String): Boolean {
        return Regex("""(?:最新)?[地网網]址\s*[一二三四五六七八九十1-9]""").containsMatchIn(text)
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

    private fun isPublishRedirectOnlyLabel(text: String): Boolean {
        return text.contains("发布页") ||
            text.contains("發布頁") ||
            text.contains("發佈頁") ||
            text.contains("及时更新收藏夹") ||
            text.contains("及時更新收藏夾") ||
            text.contains("更新收藏夹") ||
            text.contains("更新收藏夾") ||
            text.contains("新发布") ||
            text.contains("新發布")
    }

    private fun isRedirectGuidanceLabel(text: String): Boolean {
        return isPublishRedirectOnlyLabel(text) ||
            text.contains("点击进入") ||
            text.contains("點擊進入") ||
            text.contains("点此进入") ||
            text.contains("點此進入") ||
            text.contains("点击访问") ||
            text.contains("點擊訪問") ||
            text.contains("点击跳转") ||
            text.contains("點擊跳轉") ||
            text.contains("立即进入") ||
            text.contains("立即進入") ||
            text.contains("立即访问") ||
            text.contains("立即訪問") ||
            text.contains("前往新") ||
            text.contains("最新地址")
    }

    private fun isRedirectGuidanceText(bodyText: String): Boolean {
        return listOf(
            "发布页", "發布頁", "發佈頁",
            "及时更新收藏夹", "及時更新收藏夾",
            "更新收藏夹", "更新收藏夾",
            "收藏夹", "收藏夾",
            "点击进入", "點擊進入",
            "点此进入", "點此進入",
            "点击跳转", "點擊跳轉",
            "自动跳转", "自動跳轉",
            "已更换", "已更換",
            "最新地址",
        ).any { bodyText.contains(it) }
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

    private fun extractMirrorDomainsFromText(
        text: String,
        excludeHosts: Set<String>,
        sink: MutableSet<String>,
    ) {
        if (text.isBlank()) return
        domainRegex.findAll(text).forEach { match ->
            val host = match.groupValues[1].lowercase().trimEnd('.')
            if (isValidCandidateHost(host, excludeHosts, isPublishPage = false)) {
                DomainPreferences.normalizeBaseUrl("https://$host")?.let { sink.add(it) }
            }
        }
    }

    private fun extractNavigableUrlsFromText(
        text: String,
        excludeHosts: Set<String>,
        sink: MutableSet<String>,
        isPublishPage: Boolean,
    ) {
        if (text.isBlank()) return
        fullUrlRegex.findAll(text).forEach { match ->
            val normalized = normalizeValidNavigableUrl(match.value, excludeHosts, isPublishPage)
            if (normalized != null) sink.add(normalized)
        }
        domainRegex.findAll(text).forEach { match ->
            val host = match.groupValues[1].lowercase().trimEnd('.')
            if (isValidCandidateHost(host, excludeHosts, isPublishPage)) {
                DomainPreferences.normalizeBaseUrl("https://$host")?.let { sink.add(it) }
            }
        }
    }

    private fun normalizeValidNavigableUrl(
        rawUrl: String?,
        excludeHosts: Set<String>,
        isPublishPage: Boolean,
    ): String? {
        val normalized = normalizeNavigableUrl(rawUrl) ?: return null
        val host = normalized.toHttpUrlOrNull()?.host?.lowercase() ?: return null
        return normalized.takeIf { isValidCandidateHost(host, excludeHosts, isPublishPage) }
    }

    private fun normalizeNavigableUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace(Regex("\\s+"), "")
            .trimEnd(',', '.', ';', ')', '）', ']', '】', '"', '\'')
        if (cleaned.isBlank()) return null
        val withScheme = when {
            cleaned.startsWith("http://", ignoreCase = true) ||
                cleaned.startsWith("https://", ignoreCase = true) -> cleaned
            cleaned.startsWith("//") -> "https:$cleaned"
            else -> "https://$cleaned"
        }
        val parsed = withScheme.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        val rebuilt = parsed.newBuilder()
            .fragment(null)
            .build()
            .toString()
        return if (parsed.encodedPath == "/" && parsed.encodedQuery == null) {
            rebuilt.trimEnd('/')
        } else {
            rebuilt
        }
    }

    private fun deduplicateByUrlAndHost(urls: List<String>): List<String> {
        val result = mutableListOf<String>()
        val seenUrls = HashSet<String>()
        val seenHostOnly = HashSet<String>()

        for (raw in urls) {
            val normalized = normalizeNavigableUrl(raw) ?: continue
            val parsed = normalized.toHttpUrlOrNull() ?: continue
            val hostKey = parsed.host.lowercase().removePrefix("www.")
            val hasSpecificPath = parsed.encodedPath.isNotBlank() && parsed.encodedPath != "/"
            val urlKey = normalized.lowercase()

            if (!seenUrls.add(urlKey)) continue
            // 若同 host 已存在带具体路径的 URL，跳过重复的根域名条目
            if (!hasSpecificPath && hostKey in seenHostOnly) continue
            seenHostOnly.add(hostKey)
            result.add(normalized)
        }
        return result
    }

    private fun buildExcludeHostSet(
        visitedHosts: Set<String>,
        encounteredPublishHosts: Set<String>,
        vararg extraHosts: String,
    ): Set<String> {
        val set = LinkedHashSet<String>()
        set.addAll(visitedHosts)
        set.addAll(encounteredPublishHosts)
        extraHosts.forEach { if (it.isNotBlank()) set.add(it.lowercase()) }
        return set
    }

    private fun isHostVisited(host: String, visitedHosts: Set<String>): Boolean {
        return visitedHosts.any { DomainPreferences.isSameHostIgnoringWww(it, host) }
    }

    private fun appendHostIfDistinct(chain: MutableList<String>, host: String) {
        if (host.isBlank()) return
        val last = chain.lastOrNull()
        if (last == null || !DomainPreferences.isSameHostIgnoringWww(last, host)) {
            chain.add(host)
        }
    }

    private fun isValidCandidateHost(
        host: String,
        excludeHosts: Set<String>,
        isPublishPage: Boolean,
    ): Boolean {
        if (host.length < 4 || !host.contains('.')) return false
        val tld = host.substringAfterLast('.')
        if (tld.length !in 2..10 || !tld.all { it in 'a'..'z' }) return false
        if (tld in IGNORED_FILE_EXTENSIONS) return false
        if (host == "t66y.com" || host == "www.t66y.com") return false
        if (excludeHosts.any { excluded ->
                excluded.isNotBlank() && (
                    DomainPreferences.isSameHostIgnoringWww(host, excluded) ||
                        host.endsWith(".$excluded")
                    )
            }
        ) {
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
        private const val FID7_BOARD_PATH = "thread0806.php?fid=7&page=1"
        private const val MAX_PUBLISH_HOPS = 3

        private val IGNORED_FILE_EXTENSIONS = setOf(
            "js", "css", "html", "htm", "php", "png", "jpg", "jpeg", "gif", "webp", "svg", "ico",
            "json", "xml", "txt", "apk", "ipa", "zip", "rar", "exe", "dmg", "woff", "ttf", "map",
        )
    }
}
