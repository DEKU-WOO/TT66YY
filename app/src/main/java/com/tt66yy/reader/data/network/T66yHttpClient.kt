package com.tt66yy.reader.data.network

import android.os.SystemClock
import com.tt66yy.reader.data.model.DomainPingResult
import com.tt66yy.reader.data.model.HtmlFetchResult
import com.tt66yy.reader.data.model.NetworkDiagnostics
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
 * - 内置 403 / 连接超时自动故障转移：请求当前激活站点失败时，自动尝试候选镜像池下一个域名重试，
 *   成功后持久化切换 `activeBaseUrl` 并在诊断信息 `failoverNotice` 中记录。
 */
class T66yHttpClient(
    private val htmlClient: OkHttpClient,
    private val domainManager: DomainManager,
) {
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
    ): HtmlFetchResult = withContext(Dispatchers.IO) {
        val initialResult = executeGetOnce(url, referer)
        if (!allowFailover || !shouldFailover(initialResult)) {
            return@withContext initialResult
        }
        tryFailoverGet(
            originalUrl = url,
            initialResult = initialResult,
        )
    }

    /**
     * 使用指定编码（如 GB18030 或 UTF-8）提交表单 POST 请求（用于 PHPWind 搜索接口）。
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
        tryFailoverPost(
            originalUrl = url,
            formFields = formFields,
            formCharset = formCharset,
            initialResult = initialResult,
        )
    }

    /**
     * 测速与连通性探测：强制关闭自动故障转移，真实反映目标域名的状态码与延迟。
     */
    suspend fun pingDomain(baseUrl: String): DomainPingResult {
        val targetUrl = buildUrl("index.php", baseUrl = baseUrl)
        val result = getHtml(targetUrl, allowFailover = false)
        return DomainPingResult(
            baseUrl = baseUrl.trimEnd('/'),
            reachable = result.isSuccessful && result.html.isNotBlank(),
            httpStatusCode = result.diagnostics.httpStatusCode,
            durationMs = result.diagnostics.fetchDurationMs,
            detectedCharset = result.diagnostics.detectedCharset,
            errorMessage = result.diagnostics.errorMessage,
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
            val retryResult = executeGetOnce(switchedUrl, referer = "${candidateBase.trimEnd('/')}/")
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

    private fun executeGetOnce(url: String, referer: String?): HtmlFetchResult {
        val startMs = SystemClock.elapsedRealtime()
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
        if (!referer.isNullOrBlank()) {
            requestBuilder.header("Referer", referer)
        }
        return executeHtmlRequest(requestBuilder.build(), url, startMs)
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
        return executeHtmlRequest(requestBuilder.build(), url, startMs)
    }

    private fun executeHtmlRequest(
        request: Request,
        originalUrl: String,
        startMs: Long,
    ): HtmlFetchResult {
        return try {
            htmlClient.newCall(request).execute().use { response ->
                val rawBytes = response.body.bytes()
                val contentType = response.header("Content-Type")
                val decoded = HtmlCharsetDecoder.decode(rawBytes, contentType)
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                val snippet = decoded.text
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(400)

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
                )
                HtmlFetchResult(
                    html = decoded.text,
                    diagnostics = diagnostics,
                    isSuccessful = response.isSuccessful,
                )
            }
        } catch (e: Exception) {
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
