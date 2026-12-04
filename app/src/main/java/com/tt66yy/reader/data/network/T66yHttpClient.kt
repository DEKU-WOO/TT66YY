package com.tt66yy.reader.data.network

import android.os.SystemClock
import com.tt66yy.reader.data.model.DomainPingResult
import com.tt66yy.reader.data.model.HtmlFetchResult
import com.tt66yy.reader.data.model.NetworkDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.nio.charset.Charset

/**
 * 统一 HTML 网络访问封装：
 * - 所有响应体一律通过 `response.body.bytes()` 读取原始字节流，交由 [HtmlCharsetDecoder] 自动解码；
 * - 记录耗时、状态码、最终 URL、编码来源及 HTML 片段供真机调试面板展示。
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
    ): HtmlFetchResult = withContext(Dispatchers.IO) {
        val startMs = SystemClock.elapsedRealtime()
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
        if (!referer.isNullOrBlank()) {
            requestBuilder.header("Referer", referer)
        }
        executeHtmlRequest(requestBuilder.build(), url, startMs)
    }

    /**
     * 使用指定编码（如 GB18030 或 UTF-8）提交表单 POST 请求（用于 PHPWind 搜索接口）。
     */
    suspend fun postFormHtml(
        url: String,
        formFields: Map<String, String>,
        formCharset: Charset = Charset.forName("GB18030"),
        referer: String? = null,
    ): HtmlFetchResult = withContext(Dispatchers.IO) {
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
        executeHtmlRequest(requestBuilder.build(), url, startMs)
    }

    /**
     * 测速与连通性探测：请求目标域名首页并返回状态码、耗时与检测编码。
     */
    suspend fun pingDomain(baseUrl: String): DomainPingResult {
        val targetUrl = buildUrl("index.php", baseUrl = baseUrl)
        val result = getHtml(targetUrl)
        return DomainPingResult(
            baseUrl = baseUrl.trimEnd('/'),
            reachable = result.isSuccessful && result.html.isNotBlank(),
            httpStatusCode = result.diagnostics.httpStatusCode,
            durationMs = result.diagnostics.fetchDurationMs,
            detectedCharset = result.diagnostics.detectedCharset,
            errorMessage = result.diagnostics.errorMessage,
        )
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
