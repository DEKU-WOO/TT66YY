package com.tt66yy.reader.data.webdav

import android.os.SystemClock
import com.tt66yy.reader.data.local.WebDavConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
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
 * 轻量原生飞牛 WebDAV 客户端（纯 OkHttp Basic Auth）：
 * - `testConnection`：发送 `PROPFIND`（Header `Depth: 0` + 最小合法 XML body）校验连通性、鉴权与目录可达性；
 * - `uploadTorrent`：逐级发送不带请求体的 `MKCOL`（避免部分 NAS 返回 HTTP 415）创建目录与当天日期目录，
 *   随后通过 `PUT` 上传 `.torrent` 二进制字节流。
 */
class WebDavClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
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
        val baseUrl = normalizeRootUrl(config.url)
        val folderPath = normalizeFolderPath(config.folder)
        val authHeader = Credentials.basic(config.username.trim(), config.password, StandardCharsets.UTF_8)

        val folderUrl = joinUrl(baseUrl, folderPath, trailingSlash = true)
        val folderProbe = runPropfind(folderUrl, authHeader)
        val elapsedMs = SystemClock.elapsedRealtime() - startMs

        if (folderProbe.first == 200 || folderProbe.first == 207) {
            return@withContext WebDavTestResult(
                success = true,
                httpStatusCode = folderProbe.first,
                durationMs = elapsedMs,
                message = "连接成功（HTTP ${folderProbe.first} · ${elapsedMs}ms），目标目录 $folderPath 可访问",
            )
        }

        if (folderProbe.first == 404) {
            val rootProbe = runPropfind("$baseUrl/", authHeader)
            val totalMs = SystemClock.elapsedRealtime() - startMs
            if (rootProbe.first == 200 || rootProbe.first == 207) {
                return@withContext WebDavTestResult(
                    success = true,
                    httpStatusCode = rootProbe.first,
                    durationMs = totalMs,
                    message = "连接成功（HTTP ${rootProbe.first} · ${totalMs}ms），目录 $folderPath 将在首次上传时自动创建",
                )
            }
            return@withContext WebDavTestResult(
                success = false,
                httpStatusCode = rootProbe.first,
                durationMs = totalMs,
                message = "连接失败：${rootProbe.second}",
            )
        }

        WebDavTestResult(
            success = false,
            httpStatusCode = folderProbe.first,
            durationMs = elapsedMs,
            message = "连接失败：${folderProbe.second}",
        )
    }

    suspend fun uploadTorrent(
        config: WebDavConfig,
        dateFolder: String,
        fileName: String,
        bytes: ByteArray,
    ): WebDavUploadResult = withContext(Dispatchers.IO) {
        val baseUrl = normalizeRootUrl(config.url)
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

        val authHeader = Credentials.basic(config.username.trim(), config.password, StandardCharsets.UTF_8)

        // 1. 逐级 MKCOL 确保 <folder> 与 <folder>/<dateFolder> 存在（不携带请求体，避免部分 NAS 返回 415）
        val segments = (folderPath.split('/').filter { it.isNotBlank() }) + dateFolder
        var currentPath = ""
        for (segment in segments) {
            currentPath = "$currentPath/$segment"
            val dirUrl = joinUrl(baseUrl, currentPath, trailingSlash = true)
            val mkcolResult = runMkcol(dirUrl, authHeader)
            if (mkcolResult.first !in setOf(200, 201, 204, 301, 302, 405)) {
                return@withContext WebDavUploadResult(
                    success = false,
                    remotePath = remoteLogicalPath,
                    httpStatusCode = mkcolResult.first,
                    message = "创建目录 $currentPath 失败：${mkcolResult.second}",
                )
            }
        }

        // 2. PUT 上传二进制种子文件
        val uploadUrl = joinUrl(baseUrl, "$folderPath/$dateFolder/$fileName", trailingSlash = false)
        return@withContext try {
            val body = bytes.toRequestBody("application/x-bittorrent".toMediaType())
            val request = Request.Builder()
                .url(uploadUrl)
                .header("Authorization", authHeader)
                .put(body)
                .build()
            client.newCall(request).execute().use { response ->
                val ok = response.code in 200..299
                WebDavUploadResult(
                    success = ok,
                    remotePath = remoteLogicalPath,
                    httpStatusCode = response.code,
                    message = if (ok) {
                        "已归档至飞牛 $remoteLogicalPath"
                    } else {
                        "HTTP ${response.code} ${response.message}"
                    },
                )
            }
        } catch (e: Exception) {
            WebDavUploadResult(
                success = false,
                remotePath = remoteLogicalPath,
                httpStatusCode = 0,
                message = "${e.javaClass.simpleName}: ${e.message ?: "上传异常"}",
            )
        }
    }

    private fun runPropfind(url: String, authHeader: String): Pair<Int, String> {
        return try {
            val body = PROPFIND_XML.toRequestBody("application/xml; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url(url)
                .header("Authorization", authHeader)
                .header("Depth", "0")
                .method("PROPFIND", body)
                .build()
            client.newCall(request).execute().use { response ->
                response.code to "HTTP ${response.code} ${response.message}"
            }
        } catch (e: Exception) {
            0 to "${e.javaClass.simpleName}: ${e.message ?: "网络异常"}"
        }
    }

    private fun runMkcol(url: String, authHeader: String): Pair<Int, String> {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", authHeader)
                .method("MKCOL", null)
                .build()
            client.newCall(request).execute().use { response ->
                response.code to "HTTP ${response.code} ${response.message}"
            }
        } catch (e: Exception) {
            0 to "${e.javaClass.simpleName}: ${e.message ?: "网络异常"}"
        }
    }

    private fun normalizeRootUrl(raw: String): String {
        var cleaned = raw.trim().trimEnd('/')
        if (!cleaned.startsWith("http://", ignoreCase = true) &&
            !cleaned.startsWith("https://", ignoreCase = true)
        ) {
            cleaned = "http://$cleaned"
        }
        return cleaned
    }

    private fun normalizeFolderPath(raw: String): String {
        val cleaned = raw.trim().trim('/')
        return if (cleaned.isBlank()) WebDavConfig.DEFAULT_FOLDER else "/$cleaned"
    }

    private fun joinUrl(baseUrl: String, logicalPath: String, trailingSlash: Boolean): String {
        val encodedSegments = logicalPath
            .split('/')
            .filter { it.isNotBlank() }
            .joinToString("/") { segment ->
                URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")
            }
        val combined = if (encodedSegments.isBlank()) baseUrl else "$baseUrl/$encodedSegments"
        return if (trailingSlash) "${combined.trimEnd('/')}/" else combined
    }

    companion object {
        private const val PROPFIND_XML =
            """<?xml version="1.0" encoding="utf-8"?><propfind xmlns="DAV:"><prop/></propfind>"""
    }
}
