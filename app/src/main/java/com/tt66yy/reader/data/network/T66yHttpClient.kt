package com.tt66yy.reader.data.network

import android.os.SystemClock
import com.tt66yy.reader.data.local.AppLogger
import com.tt66yy.reader.data.model.DomainPingResult
import com.tt66yy.reader.data.model.HtmlFetchResult
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.parser.HtmlParseUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.nio.charset.Charset

/**
 * 统一 HTML 网络访问封装：
 * - 所有响应体一律通过 `response.body.bytes()` 读取原始字节流，交由 [HtmlCharsetDecoder] 自动解码；
 * - 内置 403 / 连接超时自动故障转移，并在触发故障转移时通知外部后台静默刷新动态镜像池；
 * - 提供 [getExternalHtml] 专门用于第二跳发布页请求（严格剥离站内 Referer 与 Sec-Fetch-Site: same-origin）。
 */
class T66yHttpClient(
    private val htmlClient: OkHttpClient,
    private val externalHtmlClient: OkHttpClient,
    private val domainManager: DomainManager,
) {
    /** 当站内请求遭遇 403/超时并触发故障转移时，外部可注册回调静默触发新一轮动态抓镜像 */
    @Volatile
    var onFailoverTriggered: (() -> Unit)? = null

    val activeBaseUrl: String
        get() = domainManager.currentBaseUrl

    fun buildUrl(relativeOrAbsolute: String, baseUrl: String = activeBaseUrl): String {
        val trimmed = relativeOrAbsolute.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = trimmed.trimStart('/')
        return "$cleanBase/$cleanPath"
    }

    suspend fun getHtml(
        url: String,
        referer: String? = null,
        allowFailover: Boolean = true,
        allowTransientRetry: Boolean = true,
    ): HtmlFetchResult = withContext(Dispatchers.IO) {
        val initialResult = executeGetOnce(
            client = htmlClient,
            url = url,
            referer = referer,
            allowTransientRetry = allowTransientRetry,
        )
        if (!allowFailover || !shouldFailover(initialResult)) {
            return@withContext initialResult
        }
        onFailoverTriggered?.invoke()
        tryFailoverGet(
            originalUrl = url,
            initialResult = initialResult,
        )
    }

    /**
     * 请求外部页面（如第二跳动态发布页）：严格剥离站内 Referer 与 Sec-Fetch-Site: same-origin。
     */
    suspend fun getExternalHtml(url: String): HtmlFetchResult = withContext(Dispatchers.IO) {
        executeGetOnce(externalHtmlClient, url, referer = null)
    }

    data class BinaryFetchResult(
        val bytes: ByteArray,
        val httpStatusCode: Int,
        val contentType: String,
        val isSuccessful: Boolean,
        val errorMessage: String? = null,
    )

    /**
     * 使用同一站内会话客户端拉取二进制资源（如登录图形验证码图片），
     * 共享 PersistentCookieJar 并透传 HTTP 状态码与 Content-Type 方便排查。
     */
    suspend fun getBinaryWithMeta(url: String, referer: String? = null): BinaryFetchResult =
        withContext(Dispatchers.IO) {
            try {
                val builder = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                if (!referer.isNullOrBlank()) {
                    builder.header("Referer", referer)
                }
                htmlClient.newCall(builder.build()).execute().use { response ->
                    val bytes = response.body.bytes()
                    val contentType = response.header("Content-Type").orEmpty()
                    BinaryFetchResult(
                        bytes = bytes,
                        httpStatusCode = response.code,
                        contentType = contentType,
                        isSuccessful = response.isSuccessful,
                        errorMessage = if (response.isSuccessful) null else "HTTP ${response.code} ${response.message}",
                    )
                }
            } catch (e: Exception) {
                BinaryFetchResult(
                    bytes = ByteArray(0),
                    httpStatusCode = 0,
                    contentType = "",
                    isSuccessful = false,
                    errorMessage = "${e.javaClass.simpleName}: ${e.message ?: "请求失败"}",
                )
            }
        }

    /**
     * 使用同一站内会话客户端拉取二进制资源（如登录图形验证码图片）。
     */
    suspend fun getBytes(url: String, referer: String? = null): Result<ByteArray> {
        val res = getBinaryWithMeta(url, referer)
        return if (res.isSuccessful) {
            Result.success(res.bytes)
        } else {
            Result.failure(IllegalStateException(res.errorMessage ?: "HTTP ${res.httpStatusCode}"))
        }
    }

    /**
     * 使用指定编码（如 GB18030 或 UTF-8）提交表单 POST 请求（用于 PHPWind 搜索与登录接口）。
     */
    suspend fun postFormHtml(
        url: String,
        formFields: Map<String, String>,
        formCharset: Charset = Charset.forName("GB18030"),
        referer: String? = null,
        allowFailover: Boolean = true,
    ): HtmlFetchResult = withContext(Dispatchers.IO) {
        val initialResult = executePostOnce(url, formFields, formCharset, referer)
        if (!allowFailover || !shouldFailover(initialResult)) {
            return@withContext initialResult
        }
        onFailoverTriggered?.invoke()
        tryFailoverPost(
            originalUrl = url,
            formFields = formFields,
            formCharset = formCharset,
            initialResult = initialResult,
        )
    }

    /**
     * 测速与连通性探测：强制关闭自动故障转移，真实反映目标域名的状态码、延迟与论坛页有效性。
     */
    suspend fun pingDomain(baseUrl: String): DomainPingResult {
        val targetUrl = buildUrl("index.php", baseUrl = baseUrl)
        val result = getHtml(targetUrl, allowFailover = false, allowTransientRetry = false)
        val isPublishRedirect = result.isSuccessful &&
            result.html.isNotBlank() &&
            HtmlParseUtils.isLikelyPublishOrRedirectHtml(result.html)
        val reachable = result.isSuccessful && result.html.isNotBlank() && !isPublishRedirect
        return DomainPingResult(
            baseUrl = baseUrl.trimEnd('/'),
            reachable = reachable,
            httpStatusCode = result.diagnostics.httpStatusCode,
            durationMs = result.diagnostics.fetchDurationMs,
            detectedCharset = result.diagnostics.detectedCharset,
            errorMessage = if (isPublishRedirect) {
                "目标域名为非论坛发布页/跳转页"
            } else {
                result.diagnostics.errorMessage
            },
            isValidForumPage = !isPublishRedirect,
        )
    }

    private fun shouldFailover(result: HtmlFetchResult): Boolean {
        val code = result.diagnostics.httpStatusCode
        return code == 403 || code == 0
    }

    private suspend fun tryFailoverGet(
        originalUrl: String,
        initialResult: HtmlFetchResult,
    ): HtmlFetchResult {
        val parsed = originalUrl.toHttpUrlOrNull() ?: return initialResult
        val currentActiveBase = domainManager.currentBaseUrl.trimEnd('/')
        val currentActiveHost = currentActiveBase.toHttpUrlOrNull()?.host ?: return initialResult
        if (!parsed.host.equals(currentActiveHost, ignoreCase = true)) {
            return initialResult
        }

        val candidates = domainManager.getFailoverCandidates(excludeBaseUrl = currentActiveBase)
        val failedReason = if (initialResult.diagnostics.httpStatusCode == 403) "HTTP 403" else "连接/超时异常"

        for (candidateBase in candidates) {
            val switchedUrl = replaceBaseUrl(originalUrl, candidateBase) ?: continue
            val retryResult = executeGetOnce(htmlClient, switchedUrl, referer = "${candidateBase.trimEnd('/')}/")
            if (retryResult.isSuccessful && retryResult.html.isNotBlank()) {
                if (HtmlParseUtils.isLikelyPublishOrRedirectHtml(retryResult.html)) {
                    domainManager.recordPublishPageHostsAndPurge(listOf(candidateBase))
                    continue
                }
                val persisted = domainManager.switchBaseUrl(candidateBase)
                val notice = "原域名 $currentActiveBase $failedReason，已自动切换至可用镜像 $persisted"
                return retryResult.copy(
                    diagnostics = retryResult.diagnostics.copy(failoverNotice = notice),
                )
            }
        }
        return initialResult
    }

    private suspend fun tryFailoverPost(
        originalUrl: String,
        formFields: Map<String, String>,
        formCharset: Charset,
        initialResult: HtmlFetchResult,
    ): HtmlFetchResult {
        val parsed = originalUrl.toHttpUrlOrNull() ?: return initialResult
        val currentActiveBase = domainManager.currentBaseUrl.trimEnd('/')
        val currentActiveHost = currentActiveBase.toHttpUrlOrNull()?.host ?: return initialResult
        if (!parsed.host.equals(currentActiveHost, ignoreCase = true)) {
            return initialResult
        }

        val candidates = domainManager.getFailoverCandidates(excludeBaseUrl = currentActiveBase)
        val failedReason = if (initialResult.diagnostics.httpStatusCode == 403) "HTTP 403" else "连接/超时异常"

        for (candidateBase in candidates) {
            val switchedUrl = replaceBaseUrl(originalUrl, candidateBase) ?: continue
            val retryResult = executePostOnce(
                url = switchedUrl,
                formFields = formFields,
                formCharset = formCharset,
                referer = switchedUrl,
            )
            if (retryResult.isSuccessful && retryResult.html.isNotBlank()) {
                val persisted = domainManager.switchBaseUrl(candidateBase)
                val notice = "原域名 $currentActiveBase $failedReason，已自动切换至可用镜像 $persisted"
                return retryResult.copy(
                    diagnostics = retryResult.diagnostics.copy(failoverNotice = notice),
                )
            }
        }
        return initialResult
    }

    private fun replaceBaseUrl(originalUrl: String, newBaseUrl: String): String? {
        val original = originalUrl.toHttpUrlOrNull() ?: return null
        val targetBase = newBaseUrl.toHttpUrlOrNull() ?: return null
        return original.newBuilder()
            .scheme(targetBase.scheme)
            .host(targetBase.host)
            .port(targetBase.port)
            .build()
            .toString()
    }

    private fun executeGetOnce(
        client: OkHttpClient,
        url: String,
        referer: String?,
        allowTransientRetry: Boolean = true,
    ): HtmlFetchResult {
        val startMs = SystemClock.elapsedRealtime()
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
        if (!allowTransientRetry) {
            requestBuilder.tag(NoSafeRetryTag::class.java, NoSafeRetryTag)
        }
        if (!referer.isNullOrBlank()) {
            requestBuilder.header("Referer", referer)
        }
        return executeHtmlRequest(client, requestBuilder.build(), url, startMs)
    }

    private fun executePostOnce(
        url: String,
        formFields: Map<String, String>,
        formCharset: Charset,
        referer: String?,
    ): HtmlFetchResult {
        val startMs = SystemClock.elapsedRealtime()
        val encodedBody = formFields.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, formCharset.name())}=${URLEncoder.encode(v, formCharset.name())}"
        }
        val mediaType = "application/x-www-form-urlencoded; charset=${formCharset.name()}".toMediaType()
        val requestBuilder = Request.Builder()
            .url(url)
            .post(encodedBody.toRequestBody(mediaType))
        if (!referer.isNullOrBlank()) {
            requestBuilder.header("Referer", referer)
        }
        return executeHtmlRequest(htmlClient, requestBuilder.build(), url, startMs)
    }

    private fun executeHtmlRequest(
        client: OkHttpClient,
        request: Request,
        originalUrl: String,
        startMs: Long,
    ): HtmlFetchResult {
        return try {
            client.newCall(request).execute().use { response ->
                val rawBytes = response.body.bytes()
                val contentType = response.header("Content-Type")
                val decoded = HtmlCharsetDecoder.decode(rawBytes, contentType)
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                val snippet = decoded.text
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(400)
                val sentCookieNames = runCatching {
                    client.cookieJar.loadForRequest(response.request.url)
                        .map { it.name }
                        .distinct()
                }.getOrDefault(emptyList())

                val diagnostics = NetworkDiagnostics(
                    requestUrl = originalUrl,
                    finalUrl = response.request.url.toString(),
                    httpStatusCode = response.code,
                    detectedCharset = decoded.charsetName,
                    charsetSource = decoded.source,
                    fetchDurationMs = elapsedMs,
                    contentLengthBytes = rawBytes.size,
                    htmlSnippet = snippet,
                    errorMessage = if (response.isSuccessful) null else "HTTP ${response.code} ${response.message}",
                    sentCookieNames = sentCookieNames,
                )
                HtmlFetchResult(
                    html = decoded.text,
                    diagnostics = diagnostics,
                    isSuccessful = response.isSuccessful,
                )
            }
        } catch (e: Exception) {
            AppLogger.e("Http", "请求异常: $originalUrl", e)
            val elapsedMs = SystemClock.elapsedRealtime() - startMs
            HtmlFetchResult(
                html = "",
                diagnostics = NetworkDiagnostics(
                    requestUrl = originalUrl,
                    finalUrl = originalUrl,
                    httpStatusCode = 0,
                    fetchDurationMs = elapsedMs,
                    errorMessage = "${e.javaClass.simpleName}: ${e.message ?: "网络请求失败"}",
                ),
                isSuccessful = false,
            )
        }
    }
}
