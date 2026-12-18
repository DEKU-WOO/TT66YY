package com.tt66yy.reader.data.parser

import com.tt66yy.reader.data.local.AppLogger
import com.tt66yy.reader.data.model.HashSearchFormSchema
import com.tt66yy.reader.data.model.HashSearchItem
import com.tt66yy.reader.data.model.HashSearchResult
import com.tt66yy.reader.data.network.T66yHttpClient
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * 番号搜索（`search.php?action=hash`）动态表单探测与结果解析引擎：
 * - 按 `activeBaseUrl` 在内存中缓存 `<form>` 元数据，切换域名时自动失效；
 * - 严格配合仓库层全局 `search.php` 节流锁与单飞锁，杜绝高频请求。
 */
class HashSearchParser(
    private val httpClient: T66yHttpClient,
) {
    data class FormSchemaFetchResult(
        val schema: HashSearchFormSchema?,
        val siteNotice: String? = null,
        val diagnostic: String = "",
    )

    private val schemaLock = Any()

    @Volatile
    private var cachedBaseUrl: String? = null

    @Volatile
    private var cachedSchema: HashSearchFormSchema? = null

    private val rmdownHashRegex = Regex(
        pattern = """(?:rmdown\.com/link\.php\?[^"'\s<>]*\bhash=|hash=)([a-zA-Z0-9]+)""",
        option = RegexOption.IGNORE_CASE,
    )
    private val dateRegex = Regex("""\d{4}-\d{2}-\d{2}|\d{2}-\d{2}""")
    private val intOnlyRegex = Regex("""^\d+$""")

    fun getCachedSchemaForCurrentBase(): HashSearchFormSchema? {
        val currentBase = httpClient.activeBaseUrl.trimEnd('/')
        return synchronized(schemaLock) {
            if (cachedBaseUrl == currentBase) cachedSchema else null
        }
    }

    /**
     * 发起 `GET search.php?action=hash` 动态提取 `<form>` 结构并缓存；
     * 调用方需确保已获取全局 `search.php` 节流锁。
     */
    suspend fun fetchAndCacheFormSchema(): FormSchemaFetchResult {
        val baseUrl = httpClient.activeBaseUrl.trimEnd('/')
        val formUrl = httpClient.buildUrl("search.php?action=hash", baseUrl)
        val referer = httpClient.buildUrl("index.php", baseUrl)
        val fetch = httpClient.getHtml(formUrl, referer = referer)
        val diag = "GET HTTP ${fetch.diagnostics.httpStatusCode} · ${fetch.diagnostics.fetchDurationMs}ms"

        if (!fetch.isSuccessful || fetch.html.isBlank()) {
            val notice = fetch.diagnostics.errorMessage ?: "无法打开番号搜索页面"
            AppLogger.i(
                TAG,
                "GET probe failed: url=$formUrl finalUrl=${fetch.diagnostics.finalUrl} " +
                    "httpCode=${fetch.diagnostics.httpStatusCode} charset=${fetch.diagnostics.detectedCharset} notice=$notice",
            )
            return FormSchemaFetchResult(
                schema = null,
                siteNotice = notice,
                diagnostic = diag,
            )
        }

        val doc = Jsoup.parse(fetch.html)
        val allForms = doc.select("form")
        val formsSummary = summarizeForms(allForms)
        val form = locateHashSearchForm(allForms)
        if (form == null) {
            val notice = HtmlParseUtils.extractPhpWindSiteNotice(
                doc = doc,
                fallbackNotice = "未检测到番号搜索表单，请确认是否已登录",
            )
            AppLogger.i(
                TAG,
                "GET probe no matching hash form: url=$formUrl finalUrl=${fetch.diagnostics.finalUrl} " +
                    "httpCode=${fetch.diagnostics.httpStatusCode} charset=${fetch.diagnostics.detectedCharset} " +
                    "formsCount=${allForms.size} candidates=[$formsSummary] siteNotice=$notice",
            )
            return FormSchemaFetchResult(
                schema = null,
                siteNotice = notice,
                diagnostic = diag,
            )
        }

        val keywordField = extractKeywordInputName(form)
        if (keywordField.isNullOrBlank()) {
            val notice = HtmlParseUtils.extractPhpWindSiteNotice(
                doc = doc,
                fallbackNotice = "未找到番号关键词输入框",
            )
            AppLogger.i(
                TAG,
                "GET probe missing keyword input: url=$formUrl finalUrl=${fetch.diagnostics.finalUrl} " +
                    "httpCode=${fetch.diagnostics.httpStatusCode} charset=${fetch.diagnostics.detectedCharset} " +
                    "formsCount=${allForms.size} candidates=[$formsSummary] siteNotice=$notice",
            )
            return FormSchemaFetchResult(
                schema = null,
                siteNotice = notice,
                diagnostic = diag,
            )
        }

        val hiddenFields = linkedMapOf<String, String>()
        form.select("input[type=hidden]").forEach { input ->
            val name = input.attr("name").trim()
            if (name.isNotBlank()) {
                hiddenFields[name] = input.attr("value")
            }
        }

        val rawAction = form.attr("action").trim()
        val actionUrl = resolveHashActionUrl(
            rawAction = rawAction,
            formUrl = formUrl,
            baseUrl = baseUrl,
            hiddenFields = hiddenFields,
        )

        val rawMethod = form.attr("method").trim().uppercase()
        val method = if (rawMethod == "GET") "GET" else "POST"

        val submitEl = form.select("input[type=submit], button[type=submit], button:not([type])")
            .firstOrNull { it.attr("name").isNotBlank() }
        val submitField = submitEl?.let { el ->
            val name = el.attr("name").trim()
            val value = el.attr("value").ifBlank { el.text().trim() }
            name to value
        }

        val charsetName = resolveSafeCharset(fetch.diagnostics.detectedCharset).name()

        val schema = HashSearchFormSchema(
            actionUrl = actionUrl,
            method = method,
            keywordField = keywordField,
            hiddenFields = hiddenFields,
            submitField = submitField,
            formCharsetName = charsetName,
        )

        synchronized(schemaLock) {
            cachedBaseUrl = baseUrl
            cachedSchema = schema
        }

        AppLogger.i(
            TAG,
            "GET probe matched: url=$formUrl finalUrl=${fetch.diagnostics.finalUrl} " +
                "httpCode=${fetch.diagnostics.httpStatusCode} charset=$charsetName " +
                "formsCount=${allForms.size} candidates=[$formsSummary] -> " +
                "schema(actionUrl=${schema.actionUrl}, method=${schema.method}, " +
                "keywordField=${schema.keywordField}, hidden=${schema.hiddenFields}, submit=${schema.submitField})",
        )

        return FormSchemaFetchResult(
            schema = schema,
            siteNotice = null,
            diagnostic = diag,
        )
    }

    /**
     * 使用已缓存的 `<form>` 元数据提交番号搜索请求并解析结果；
     * 调用方需确保已获取全局 `search.php` 节流锁。
     */
    suspend fun submitHashSearch(keyword: String): HashSearchResult {
        val trimmedKeyword = keyword.trim()
        if (trimmedKeyword.isBlank()) {
            return HashSearchResult(
                items = emptyList(),
                siteNotice = "请输入番号关键词",
            )
        }

        val schema = getCachedSchemaForCurrentBase()
            ?: return HashSearchResult(
                items = emptyList(),
                siteNotice = "搜索表单元数据未就绪，请重试",
            )

        val firstAttempt = executeSubmitOnce(schema = schema, keyword = trimmedKeyword)
        if (firstAttempt.items.isEmpty() && HtmlParseUtils.isRefreshTooFastNotice(firstAttempt.siteNotice)) {
            delay(SEARCH_COOLDOWN_RETRY_MS)
            val retryAttempt = executeSubmitOnce(schema = schema, keyword = trimmedKeyword)
            return if (retryAttempt.items.isEmpty() && HtmlParseUtils.isRefreshTooFastNotice(retryAttempt.siteNotice)) {
                retryAttempt.copy(siteNotice = FRIENDLY_TOO_FAST_NOTICE)
            } else {
                retryAttempt
            }
        }
        return firstAttempt
    }

    private suspend fun executeSubmitOnce(
        schema: HashSearchFormSchema,
        keyword: String,
    ): HashSearchResult {
        val baseUrl = httpClient.activeBaseUrl.trimEnd('/')
        val referer = httpClient.buildUrl("search.php?action=hash", baseUrl)
        val formCharset = resolveSafeCharset(schema.formCharsetName)

        // 默认不勾选「精確匹配」，走模糊匹配命中同番号不同体积/版本变体
        val fields = linkedMapOf<String, String>()
        fields.putAll(schema.hiddenFields)
        fields[schema.keywordField] = keyword
        schema.submitField?.let { (name, value) ->
            fields[name] = value
        }

        val (requestUrl, fetch) = if (schema.method == "GET") {
            val hasActionInUrl = schema.actionUrl.contains(
                Regex("""[?&]action=hash(?:&|$)""", RegexOption.IGNORE_CASE),
            )
            val encodedParams = fields.entries
                .filterNot { (k, _) -> hasActionInUrl && k.equals("action", ignoreCase = true) }
                .joinToString("&") { (k, v) ->
                    val ek = URLEncoder.encode(k, formCharset.name())
                    val ev = URLEncoder.encode(v, formCharset.name())
                    "$ek=$ev"
                }
            val separator = if (schema.actionUrl.contains('?')) "&" else "?"
            val targetUrl = if (encodedParams.isBlank()) {
                schema.actionUrl
            } else {
                "${schema.actionUrl}$separator$encodedParams"
            }
            targetUrl to httpClient.getHtml(url = targetUrl, referer = referer)
        } else {
            schema.actionUrl to httpClient.postFormHtml(
                url = schema.actionUrl,
                formFields = fields,
                formCharset = formCharset,
                referer = referer,
            )
        }

        val submittedKeysSummary = fields.entries.joinToString(", ") { (k, v) ->
            if (k == schema.keywordField) "$k=<kw>" else "$k=$v"
        }
        val baseDiag = "${schema.method} HTTP ${fetch.diagnostics.httpStatusCode} · ${fetch.diagnostics.fetchDurationMs}ms"
        if (!fetch.isSuccessful || fetch.html.isBlank()) {
            val notice = fetch.diagnostics.errorMessage ?: "番号搜索请求失败"
            AppLogger.i(
                TAG,
                "Submit failed: requestUrl=$requestUrl method=${schema.method} " +
                    "keywordField=${schema.keywordField} submittedKeys=[$submittedKeysSummary] " +
                    "httpCode=${fetch.diagnostics.httpStatusCode} finalUrl=${fetch.diagnostics.finalUrl} " +
                    "parsedCount=0 siteNotice=$notice",
            )
            return HashSearchResult(
                items = emptyList(),
                siteNotice = notice,
                diagnostic = baseDiag,
            )
        }

        val doc = Jsoup.parse(fetch.html)
        val items = parseHashSearchItems(doc)
        val rawNotice = if (items.isEmpty()) {
            HtmlParseUtils.extractPhpWindSiteNotice(
                doc = doc,
                fallbackNotice = "未找到相关资源",
            )
        } else {
            null
        }
        val siteNotice = if (rawNotice != null &&
            (rawNotice.contains("請選擇板塊") || rawNotice.contains("请选择板块"))
        ) {
            "$rawNotice（未命中 action=hash：${schema.method} $requestUrl，可在设置-运行日志导出排查）"
        } else {
            rawNotice
        }

        AppLogger.i(
            TAG,
            "Submit done: requestUrl=$requestUrl method=${schema.method} " +
                "keywordField=${schema.keywordField} submittedKeys=[$submittedKeysSummary] " +
                "httpCode=${fetch.diagnostics.httpStatusCode} finalUrl=${fetch.diagnostics.finalUrl} " +
                "parsedCount=${items.size} siteNotice=${siteNotice ?: "-"}",
        )

        return HashSearchResult(
            items = items,
            siteNotice = siteNotice,
            diagnostic = "$baseDiag · ${items.size}条",
        )
    }

    private fun resolveHashActionUrl(
        rawAction: String,
        formUrl: String,
        baseUrl: String,
        hiddenFields: Map<String, String>,
    ): String {
        val cleanedRaw = rawAction.substringBefore('#').trim()
        val resolved = if (cleanedRaw.isBlank()) {
            formUrl
        } else {
            HtmlParseUtils.resolveUrl(cleanedRaw, baseUrl) ?: httpClient.buildUrl(cleanedRaw, baseUrl)
        }.substringBefore('#')

        val hasActionHashInUrl = resolved.toHttpUrlOrNull()
            ?.queryParameter("action")
            ?.equals("hash", ignoreCase = true) == true
        val hasActionHashInHidden = hiddenFields.entries.any { (k, v) ->
            k.equals("action", ignoreCase = true) && v.equals("hash", ignoreCase = true)
        }

        if (hasActionHashInUrl || hasActionHashInHidden) {
            return resolved
        }

        // 强约束：确保提交目标保留 search.php?action=hash，绝不掉入普通版块搜索
        val parsed = resolved.toHttpUrlOrNull()
        return if (parsed != null && parsed.encodedPath.contains("search.php", ignoreCase = true)) {
            parsed.newBuilder()
                .setQueryParameter("action", "hash")
                .build()
                .toString()
        } else {
            formUrl
        }
    }

    private fun summarizeForms(forms: List<Element>): String {
        if (forms.isEmpty()) return "none"
        return forms.mapIndexed { idx, form ->
            val action = form.attr("action").ifBlank { "<empty>" }
            val method = form.attr("method").ifBlank { "<default>" }
            val inputs = form.select("input, button")
                .mapNotNull { el ->
                    val name = el.attr("name").trim()
                    if (name.isBlank()) null else "$name(${el.attr("type").ifBlank { el.tagName() }})"
                }
                .joinToString(",")
            "#$idx{action=$action,method=$method,inputs=[$inputs]}"
        }.joinToString("; ")
    }

    private fun locateHashSearchForm(forms: List<Element>): Element? {
        return forms.firstOrNull { form ->
            if (extractKeywordInputName(form).isNullOrBlank()) return@firstOrNull false

            val action = form.attr("action")
            val hasActionHashAttr = action.contains("action=hash", ignoreCase = true)
            val hasActionHashHidden = form.select("input[type=hidden]").any { input ->
                input.attr("name").equals("action", ignoreCase = true) &&
                    input.attr("value").equals("hash", ignoreCase = true)
            }
            if (hasActionHashAttr || hasActionHashHidden) {
                return@firstOrNull true
            }

            val formAndParentText = buildString {
                append(form.text())
                form.parent()?.let { append(' ').append(it.text()) }
                form.closest("table, div")?.let { append(' ').append(it.text()) }
            }
            HASH_FORM_TEXT_MARKERS.any { marker ->
                formAndParentText.contains(marker, ignoreCase = true)
            }
        }
    }

    private fun extractKeywordInputName(form: Element): String? {
        return form.select("input").firstOrNull { input ->
            val type = input.attr("type").trim().lowercase()
            val isTextLike = type.isBlank() || type == "text" || type == "search"
            isTextLike && input.attr("name").isNotBlank()
        }?.attr("name")?.trim()
    }

    private fun parseHashSearchItems(doc: Document): List<HashSearchItem> {
        val results = mutableListOf<HashSearchItem>()
        val seenKeys = LinkedHashSet<String>()

        for (tr in doc.select("tr")) {
            // 跳过包含嵌套表格的外层布局行与纯表头行
            if (tr.selectFirst("table") != null) continue
            val tds = tr.select("> td")
            if (tds.isEmpty()) continue

            val anchors = tr.select("a[href]")
            val rmdownAnchor = anchors.firstOrNull { a ->
                val text = a.text().trim()
                val unwrapped = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
                text.equals("RMDOWN", ignoreCase = true) ||
                    text.contains("RMDOWN", ignoreCase = true) ||
                    unwrapped.contains("rmdown.com/link.php", ignoreCase = true)
            } ?: continue

            val rawRmdownHref = HtmlParseUtils.unwrapRedirectUrl(rmdownAnchor.attr("href"))
            val hash = extractHash(rawRmdownHref)
                ?: extractHash(rmdownAnchor.text())
                ?: ""

            val rmdownUrl = when {
                rawRmdownHref.contains("rmdown.com/link.php", ignoreCase = true) -> {
                    when {
                        rawRmdownHref.startsWith("http://", ignoreCase = true) ||
                            rawRmdownHref.startsWith("https://", ignoreCase = true) -> rawRmdownHref
                        rawRmdownHref.startsWith("//") -> "https:$rawRmdownHref"
                        else -> "https://${rawRmdownHref.trimStart('/')}"
                    }
                }
                hash.isNotBlank() -> "https://www.rmdown.com/link.php?hash=$hash"
                else -> rawRmdownHref
            }

            val magnetAnchor = anchors.firstOrNull { a ->
                val text = a.text().trim()
                val href = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
                text.equals("磁力", ignoreCase = true) ||
                    href.startsWith("magnet:", ignoreCase = true)
            }
            val rawMagnet = magnetAnchor?.let { a ->
                val unwrapped = HtmlParseUtils.unwrapRedirectUrl(a.attr("href")).trim()
                if (unwrapped.startsWith("magnet:?", ignoreCase = true)) unwrapped else null
            }
            val magnetUrl = rawMagnet
                ?: if (hash.length >= 43) "magnet:?xt=urn:btih:${hash.drop(3)}" else ""

            val titleTd = rmdownAnchor.closest("td") ?: tds[0]
            val title = extractCleanTitleFromCell(titleTd).ifBlank { hash.ifBlank { rmdownUrl } }

            val siblingTexts = tds.filter { it != titleTd }.map { it.text().trim() }
            val postTime = siblingTexts.firstOrNull { dateRegex.containsMatchIn(it) }
            val downloads = siblingTexts.firstOrNull { intOnlyRegex.matches(it) }

            val uniqueKey = rmdownUrl.ifBlank { "$hash|$title" }
            if (seenKeys.add(uniqueKey)) {
                results.add(
                    HashSearchItem(
                        title = title,
                        rmdownUrl = rmdownUrl,
                        hash = hash,
                        magnetUrl = magnetUrl,
                        downloads = downloads,
                        postTime = postTime,
                        uniqueKey = uniqueKey,
                    ),
                )
            }
        }
        return results
    }

    private fun extractCleanTitleFromCell(titleTd: Element): String {
        val clone = titleTd.clone()
        clone.select("a").forEach { a ->
            val text = a.text().trim()
            val href = HtmlParseUtils.unwrapRedirectUrl(a.attr("href"))
            if (text.equals("磁力", ignoreCase = true) ||
                text.equals("RMDOWN", ignoreCase = true) ||
                href.startsWith("magnet:", ignoreCase = true) ||
                href.contains("rmdown.com", ignoreCase = true)
            ) {
                a.remove()
            }
        }
        return clone.text()
            .replace("\u00A0", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun extractHash(raw: String): String? {
        if (raw.isBlank()) return null
        return rmdownHashRegex.find(raw)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun resolveSafeCharset(name: String?): Charset {
        if (name.isNullOrBlank()) return StandardCharsets.UTF_8
        return runCatching { Charset.forName(name.trim()) }.getOrDefault(StandardCharsets.UTF_8)
    }

    companion object {
        private const val TAG = "HashSearch"
        private const val SEARCH_COOLDOWN_RETRY_MS = 2200L
        private const val FRIENDLY_TOO_FAST_NOTICE = "站点限制搜索间隔为 2 秒，请稍候片刻再试"
        private val HASH_FORM_TEXT_MARKERS = listOf(
            "搜索番號",
            "搜索番号",
            "精確匹配",
            "精确匹配",
            "rmdown.com",
        )
    }
}
