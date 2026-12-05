package com.tt66yy.reader.data.webdav

import android.os.SystemClock
import com.tt66yy.reader.data.local.AppLogger
import com.tt66yy.reader.data.local.WebDavConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

data class WebDavTestResult(
    val success: Boolean,
    val httpStatusCode: Int,
    val durationMs: Long,
    val message: String,
)

data class WebDavUploadResult(
    val success: Boolean,
    val remotePath: String,
    val httpStatusCode: Int,
    val message: String,
)

/**
 * 轻量原生飞牛 WebDAV 客户端（对齐 EhViewer 实测通过的底层协议写法，仅保留连通测试与种子归档上传）：
 * - RFC 3986 逐字节百分号分段编码 [encodeSegment]：中文、空格、方括号等按 UTF-8 规范编码，解决外网反代中文路径 HTTP 400；
 * - 飞牛兼容的 `PROPFIND` 请求体（`<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>`）；
 * - 手动接管 301/302/303/307/308 重定向（最多 5 次）并在跳转时重新附带 Basic 鉴权头，避免跨端口反代剥离 Authorization；
 * - `testConnection`：先 `PROPFIND` 校验 WebDAV 根地址连通性与鉴权，再逐级 `MKCOL`（无请求体，405 视为已存在）确保目标目录可用；
 * - `uploadTorrent`：逐级 `MKCOL` 创建 `<指定文件夹>/YYYY-MM-DD`，再 `PUT` 上传 `.torrent` 二进制字节流。
 */
class WebDavClient {

    private class WebDavHttpException(
        val statusCode: Int,
        message: String,
    ) : Exception(message)

    private val xmlMediaType = "application/xml; charset=utf-8".toMediaType()
    private val binaryMediaType = "application/octet-stream".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun testConnection(config: WebDavConfig): WebDavTestResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext WebDavTestResult(
                success = false,
                httpStatusCode = 0,
                durationMs = 0L,
                message = "请完整填写 WebDAV 网址、用户名和密码",
            )
        }

        val startMs = SystemClock.elapsedRealtime()
        return@withContext try {
            val baseUrl = normalizeBaseUrl(config.url)
            val folderPath = normalizeFolderPath(config.folder)
            val rootDirUrl = buildDirUrl(baseUrl, folderPath)
            val authHeader = buildAuthHeader(config)

            // 1. 先对 WebDAV 根地址发起 PROPFIND (Depth: 0) 校验连通性与鉴权
            val propResp = executeWithRedirects(
                method = "PROPFIND",
                initialUrl = baseUrl,
                authHeader = authHeader,
                depth = "0",
                body = PROPFIND_BODY.toRequestBody(xmlMediaType),
            )
            val propCode = propResp.code
            propResp.close()

            // 2. 逐级 MKCOL 确保目标指定文件夹就绪（405 表示已存在，视为成功）
            ensureDirectory(baseUrl = baseUrl, targetDirUrl = rootDirUrl, authHeader = authHeader)

            val elapsedMs = SystemClock.elapsedRealtime() - startMs
            WebDavTestResult(
                success = true,
                httpStatusCode = propCode,
                durationMs = elapsedMs,
                message = "连接成功（HTTP $propCode · ${elapsedMs}ms），目标目录 $folderPath 已就绪",
            )
        } catch (e: WebDavHttpException) {
            AppLogger.e("WebDAV", "testConnection HTTP error: ${e.message}")
            val elapsedMs = SystemClock.elapsedRealtime() - startMs
            WebDavTestResult(
                success = false,
                httpStatusCode = e.statusCode,
                durationMs = elapsedMs,
                message = "连接失败（${elapsedMs}ms）：${e.message}",
            )
        } catch (e: Exception) {
            AppLogger.e("WebDAV", "testConnection exception", e)
            val elapsedMs = SystemClock.elapsedRealtime() - startMs
            WebDavTestResult(
                success = false,
                httpStatusCode = 0,
                durationMs = elapsedMs,
                message = "连接失败（${elapsedMs}ms）：${e.javaClass.simpleName}: ${e.message ?: "网络异常"}",
            )
        }
    }

    suspend fun uploadTorrent(
        config: WebDavConfig,
        dateFolder: String,
        fileName: String,
        bytes: ByteArray,
    ): WebDavUploadResult = withContext(Dispatchers.IO) {
        val folderPath = normalizeFolderPath(config.folder)
        val remoteLogicalPath = "$folderPath/$dateFolder/$fileName"

        if (!config.isConfigured) {
            return@withContext WebDavUploadResult(
                success = false,
                remotePath = remoteLogicalPath,
                httpStatusCode = 0,
                message = "未配置飞牛 WebDAV",
            )
        }

        return@withContext try {
            val baseUrl = normalizeBaseUrl(config.url)
            val authHeader = buildAuthHeader(config)

            // 1. 逐级 MKCOL 确保 <folder>/<dateFolder> 目录存在
            val dateDirUrl = buildDirUrl(baseUrl, "$folderPath/$dateFolder")
            ensureDirectory(baseUrl = baseUrl, targetDirUrl = dateDirUrl, authHeader = authHeader)

            // 2. PUT 上传二进制种子文件
            val uploadUrl = "$dateDirUrl/${encodeSegment(fileName)}"
            val resp = executeWithRedirects(
                method = "PUT",
                initialUrl = uploadUrl,
                authHeader = authHeader,
                depth = null,
                body = bytes.toRequestBody(binaryMediaType),
            )
            val code = resp.code
            resp.close()

            WebDavUploadResult(
                success = true,
                remotePath = remoteLogicalPath,
                httpStatusCode = code,
                message = "已归档至飞牛 $remoteLogicalPath",
            )
        } catch (e: WebDavHttpException) {
            AppLogger.e("WebDAV", "uploadTorrent HTTP error ($remoteLogicalPath): ${e.message}")
            WebDavUploadResult(
                success = false,
                remotePath = remoteLogicalPath,
                httpStatusCode = e.statusCode,
                message = e.message ?: "HTTP ${e.statusCode}",
            )
        } catch (e: Exception) {
            AppLogger.e("WebDAV", "uploadTorrent exception ($remoteLogicalPath)", e)
            WebDavUploadResult(
                success = false,
                remotePath = remoteLogicalPath,
                httpStatusCode = 0,
                message = "${e.javaClass.simpleName}: ${e.message ?: "上传异常"}",
            )
        }
    }

    /**
     * 从 WebDAV 根地址开始逐级 MKCOL 创建目录（不携带请求体；405 视为目录已存在）。
     */
    private fun ensureDirectory(baseUrl: String, targetDirUrl: String, authHeader: String) {
        val base = baseUrl.trimEnd('/')
        val target = targetDirUrl.trimEnd('/')
        if (target == base) return
        if (!target.startsWith("$base/")) {
            throw WebDavHttpException(0, "目录不在 WebDAV 根地址下：$target")
        }
        val segments = target.removePrefix(base).trim('/').split('/').filter { it.isNotEmpty() }
        var current = base
        for (encodedSegment in segments) {
            current = "$current/$encodedSegment"
            executeWithRedirects(
                method = "MKCOL",
                initialUrl = current,
                authHeader = authHeader,
                depth = null,
                body = null,
                acceptedCodes = intArrayOf(405),
            ).close()
        }
    }

    /**
     * 执行 WebDAV 请求并手动处理 301/302/303/307/308 重定向（保留 Basic 鉴权头与 Depth 头），
     * 非 2xx 且不在 acceptedCodes 内时抛出附带 HTTP 状态码与响应片段的异常。
     */
    private fun executeWithRedirects(
        method: String,
        initialUrl: String,
        authHeader: String,
        depth: String?,
        body: RequestBody?,
        vararg acceptedCodes: Int,
    ): Response {
        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            val request = Request.Builder()
                .url(currentUrl)
                .method(method, body)
                .header("Authorization", authHeader)
                .apply {
                    if (!depth.isNullOrBlank()) {
                        header("Depth", depth)
                    }
                }
                .build()

            val response = client.newCall(request).execute()
            if (response.code in REDIRECT_CODES) {
                val location = response.header("Location")
                val code = response.code
                response.close()
                if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS) {
                    throw WebDavHttpException(code, "$method 重定向失败（HTTP $code）")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                redirects++
                continue
            }

            if (!response.isSuccessful && response.code !in acceptedCodes) {
                val snippet = runCatching {
                    response.body.string()
                        .replace(Regex("""\s+"""), " ")
                        .trim()
                        .take(220)
                }.getOrNull().orEmpty()
                val code = response.code
                val msg = response.message
                response.close()
                val detail = if (snippet.isNotBlank()) ": $snippet" else if (msg.isNotBlank()) " $msg" else ""
                throw WebDavHttpException(code, "$method HTTP $code$detail")
            }
            return response
        }
    }

    /**
     * 规范化 WebDAV 根地址：
     * - 自动补全协议头（若未填协议默认 http://），去除末尾斜杠；
     * - 若用户填写的根地址本身包含中文路径段，先解码再逐段按 RFC 3986 编码，避免双重编码或非法字符触发 400。
     */
    private fun normalizeBaseUrl(raw: String): String {
        var cleaned = raw.trim().trimEnd('/')
        if (!cleaned.startsWith("http://", ignoreCase = true) &&
            !cleaned.startsWith("https://", ignoreCase = true)
        ) {
            cleaned = "http://$cleaned"
        }
        val parsed = runCatching { URL(cleaned) }.getOrNull() ?: return cleaned
        val origin = buildString {
            append(parsed.protocol).append("://").append(parsed.host)
            if (parsed.port != -1) append(':').append(parsed.port)
        }
        val rawPath = parsed.path.orEmpty().trim('/')
        if (rawPath.isEmpty()) return origin
        val encodedPath = rawPath.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { seg ->
                val decoded = runCatching { URLDecoder.decode(seg.replace("+", "%2B"), "UTF-8") }.getOrDefault(seg)
                encodeSegment(decoded)
            }
        return "$origin/$encodedPath"
    }

    private fun normalizeFolderPath(raw: String): String {
        val cleaned = raw.trim().trim('/')
        return if (cleaned.isBlank()) WebDavConfig.DEFAULT_FOLDER else "/$cleaned"
    }

    private fun buildDirUrl(baseUrl: String, logicalFolderPath: String): String {
        val segments = logicalFolderPath.trim().trim('/').split('/').filter { it.isNotEmpty() }
        return segments.fold(baseUrl.trimEnd('/')) { acc, segment ->
            "$acc/${encodeSegment(segment)}"
        }
    }

    private fun buildAuthHeader(config: WebDavConfig): String =
        Credentials.basic(config.username.trim(), config.password, Charsets.UTF_8)

    /**
     * RFC 3986 路径段编码：仅保留 unreserved 字符，中文、空格、方括号等
     * 统一按 UTF-8 逐字节百分号编码，避免服务端收到非法字符返回 400/404。
     */
    private fun encodeSegment(value: String): String = buildString {
        value.encodeToByteArray().forEach { byte ->
            val code = byte.toInt() and 0xFF
            val ch = code.toChar()
            val unreserved = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                ch == '-' || ch == '.' || ch == '_' || ch == '~'
            if (unreserved) {
                append(ch)
            } else {
                append('%').append(HEX_DIGITS[code shr 4]).append(HEX_DIGITS[code and 0x0F])
            }
        }
    }

    companion object {
        private const val HEX_DIGITS = "0123456789ABCDEF"
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private const val PROPFIND_BODY =
            """<?xml version="1.0" encoding="utf-8" ?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>"""
    }
}
