package com.tt66yy.reader.data.network

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.tt66yy.reader.data.local.SettingsPreferences
import com.tt66yy.reader.data.model.BtResourceItem
import com.tt66yy.reader.data.parser.HtmlParseUtils
import com.tt66yy.reader.data.webdav.WebDavClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class BtDownloadStage(val label: String) {
    IDLE("一键取种"),
    FETCHING("取种中..."),
    UPLOADING("上传飞牛..."),
}

data class BtDownloadResult(
    val success: Boolean,
    val message: String,
    val savedToWebDav: Boolean = false,
)

/**
 * BT 一键三步穿透取种与智能投递：
 * 1. 使用独立带 CookieJar 的 OkHttpClient 请求 `rmdown.com/link.php?hash=...`；
 * 2. 解析跳转目标 `redircdn` / `fhpan` 链接，直接从 HTML/JS 源码正则提取真实 `fhpan` 地址（0ms 跳过 29 秒前端倒计时）；
 * 3. 携带 `Referer` 与会话 Cookie 请求 `fhpan` 页面，提取下载表单（`ref`/`reff` 等隐藏 input 或直链）获取 `.torrent` 二进制流并校验 bencode；
 * 4. 若已配置飞牛 WebDAV，优先归档至 `<folder>/YYYY-MM-DD/<safeTorrentFileName>`；未配置或失败则自动回退保存至本地 `Download/TT66YY/YYYY-MM-DD/<safeTorrentFileName>`。
 */
class BtTorrentDownloader(
    private val appContext: Context,
    private val settingsPreferences: SettingsPreferences,
    private val webDavClient: WebDavClient,
) {
    private val fhpanUrlRegex = Regex(
        pattern = """https?://[a-zA-Z0-9.-]*(?:fhpan|rmdown|file|down|bt)[a-zA-Z0-9.-]*\.[a-z]{2,}[^\s"'<>)]*""",
        option = RegexOption.IGNORE_CASE,
    )
    private val redirAssignRegex = Regex(
        pattern = """(?:window\.location(?:\.href)?|location\.replace|url\s*=|href\s*=)\s*\(?\s*['"](https?://[^'"]+)['"]""",
        option = RegexOption.IGNORE_CASE,
    )

    suspend fun downloadAndDeliver(
        item: BtResourceItem,
        onStageChange: (BtDownloadStage) -> Unit,
    ): BtDownloadResult = withContext(Dispatchers.IO) {
        onStageChange(BtDownloadStage.FETCHING)

        val torrentBytesResult = fetchTorrentBytesThreeHop(item)
        val torrentBytes = torrentBytesResult.getOrElse { err ->
            onStageChange(BtDownloadStage.IDLE)
            return@withContext BtDownloadResult(
                success = false,
                message = "取种失败：${err.message ?: "无法获取有效 .torrent 文件"}",
            )
        }

        val dateFolder = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val fileName = item.safeTorrentFileName.ifBlank { "${item.hash}.torrent" }
        val webDavConfig = settingsPreferences.getWebDavConfig()

        if (webDavConfig.isConfigured) {
            onStageChange(BtDownloadStage.UPLOADING)
            val uploadRes = webDavClient.uploadTorrent(
                config = webDavConfig,
                dateFolder = dateFolder,
                fileName = fileName,
                bytes = torrentBytes,
            )
            if (uploadRes.success) {
                onStageChange(BtDownloadStage.IDLE)
                return@withContext BtDownloadResult(
                    success = true,
                    message = uploadRes.message,
                    savedToWebDav = true,
                )
            }

            // 飞牛上传失败，自动回退本地 Download/TT66YY/YYYY-MM-DD/
            val localFallback = saveToLocalDownloads(dateFolder, fileName, torrentBytes)
            onStageChange(BtDownloadStage.IDLE)
            return@withContext localFallback.fold(
                onSuccess = { localPath ->
                    BtDownloadResult(
                        success = true,
                        message = "飞牛上传失败（${uploadRes.message}），已回退保存至本地 $localPath",
                        savedToWebDav = false,
                    )
                },
                onFailure = { localErr ->
                    BtDownloadResult(
                        success = false,
                        message = "飞牛上传失败（${uploadRes.message}），本地回退保存亦失败：${localErr.message}",
                    )
                },
            )
        }

        val localResult = saveToLocalDownloads(dateFolder, fileName, torrentBytes)
        onStageChange(BtDownloadStage.IDLE)
        localResult.fold(
            onSuccess = { localPath ->
                BtDownloadResult(
                    success = true,
                    message = "已保存至本地 $localPath",
                    savedToWebDav = false,
                )
            },
            onFailure = { err ->
                BtDownloadResult(
                    success = false,
                    message = "本地保存失败：${err.message ?: "未知错误"}",
                )
            },
        )
    }

    private fun fetchTorrentBytesThreeHop(item: BtResourceItem): Result<ByteArray> = runCatching {
        val cookieJar = InMemoryCookieJar(isSiteHost = { false })
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(cookieJar)
            .build()

        // Step 1: 请求 rmdown.com/link.php?hash=...
        val step1Resp = executeGet(client, item.rmdownUrl, referer = "https://www.rmdown.com/")
        if (isValidBencodeTorrent(step1Resp.bytes)) {
            return@runCatching step1Resp.bytes
        }
        val step1Html = HtmlCharsetDecoder.decode(step1Resp.bytes, step1Resp.contentType).text

        // 若 Step 1 直接是包含下载表单的页面（如老版 rmdown 直接给 ref/reff）
        extractAndSubmitTorrentForm(client, step1Html, step1Resp.finalUrl)?.let { return@runCatching it }

        // Step 2: 解析跳转目标 redircdn / fhpan 链接，0ms 跳过 29 秒前端倒计时
        var nextUrl = extractNextHopUrl(step1Html, step1Resp.finalUrl)
        var currentReferer = step1Resp.finalUrl
        var targetPageHtml = step1Html
        var targetPageUrl = step1Resp.finalUrl

        if (nextUrl != null && !nextUrl.equals(step1Resp.finalUrl, ignoreCase = true)) {
            // 如果拿到的是 redircdn 跳板，直接先尝试解包，解包失败再请求其 HTML 从 JS 提取真实 fhpan
            val unwrapped = HtmlParseUtils.unwrapRedirectUrl(nextUrl)
            if (unwrapped.contains("fhpan", ignoreCase = true) && !unwrapped.contains("redircdn", ignoreCase = true)) {
                nextUrl = unwrapped
            } else if (nextUrl.contains("redircdn", ignoreCase = true)) {
                val redirResp = executeGet(client, nextUrl, referer = currentReferer)
                if (isValidBencodeTorrent(redirResp.bytes)) {
                    return@runCatching redirResp.bytes
                }
                val redirHtml = HtmlCharsetDecoder.decode(redirResp.bytes, redirResp.contentType).text
                val extractedFhpan = extractNextHopUrl(redirHtml, redirResp.finalUrl)
                if (extractedFhpan != null) {
                    currentReferer = redirResp.finalUrl
                    nextUrl = extractedFhpan
                } else {
                    targetPageHtml = redirHtml
                    targetPageUrl = redirResp.finalUrl
                }
            }

            // Step 3: 携带 Referer 与会话 Cookie 请求 fhpan 页面
            if (nextUrl != null) {
                val fhpanResp = executeGet(client, nextUrl, referer = currentReferer)
                if (isValidBencodeTorrent(fhpanResp.bytes)) {
                    return@runCatching fhpanResp.bytes
                }
                targetPageHtml = HtmlCharsetDecoder.decode(fhpanResp.bytes, fhpanResp.contentType).text
                targetPageUrl = fhpanResp.finalUrl
            }
        }

        // 从 fhpan/目标页提取下载表单（ref/reff 等隐藏 input）或直链下载 .torrent
        extractAndSubmitTorrentForm(client, targetPageHtml, targetPageUrl)?.let { return@runCatching it }

        // 兜底：尝试直接请求 download.php?ref=<hash>
        val baseParsed = targetPageUrl.toHttpUrlOrNull()
        if (baseParsed != null) {
            val fallbackBase = "${baseParsed.scheme}://${baseParsed.host}"
            val fallbackFormUrl = "$fallbackBase/download.php?ref=${item.hash}"
            val fallbackResp = executeGet(client, fallbackFormUrl, referer = targetPageUrl)
            if (isValidBencodeTorrent(fallbackResp.bytes)) {
                return@runCatching fallbackResp.bytes
            }
        }

        error("未能从 ${targetPageUrl.toHttpUrlOrNull()?.host ?: "下载页"} 提取到有效种子流（返回非 bencode 内容）")
    }

    private fun extractNextHopUrl(html: String, currentUrl: String): String? {
        if (html.isBlank()) return null

        // 1. 优先匹配 JS 中的跳转赋值（跳过倒计时定时器）
        redirAssignRegex.findAll(html).forEach { m ->
            val candidate = m.groupValues[1].trim()
            if (candidate.contains("fhpan", ignoreCase = true) ||
                candidate.contains("redircdn", ignoreCase = true) ||
                candidate.contains("download", ignoreCase = true)
            ) {
                return candidate
            }
        }

        // 2. 扫描 HTML/JS 中的 fhpan 完整链接
        fhpanUrlRegex.findAll(html).forEach { m ->
            val candidate = m.value.trimEnd('\'', '"', ';', ')')
            if (candidate.contains("fhpan", ignoreCase = true)) {
                return candidate
            }
        }

        // 3. 解析 <a> 与 <meta refresh>
        val doc = Jsoup.parse(html, currentUrl)
        doc.select("meta[http-equiv=refresh]").forEach { meta ->
            val content = meta.attr("content")
            val urlPart = Regex("""url\s*=\s*['"]?([^'";\s]+)""", RegexOption.IGNORE_CASE)
                .find(content)?.groupValues?.getOrNull(1)
            if (!urlPart.isNullOrBlank()) {
                return resolveAgainst(urlPart, currentUrl)
            }
        }
        doc.select("a[href]").forEach { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            if (href.contains("fhpan", ignoreCase = true) ||
                href.contains("redircdn", ignoreCase = true) ||
                href.contains("download.php", ignoreCase = true)
            ) {
                return resolveAgainst(href, currentUrl)
            }
        }
        return null
    }

    private fun extractAndSubmitTorrentForm(
        client: OkHttpClient,
        html: String,
        pageUrl: String,
    ): ByteArray? {
        if (html.isBlank()) return null
        val doc = Jsoup.parse(html, pageUrl)

        // 1. 优先查找下载表单（包含 ref / reff / download.php）
        val forms = doc.select("form")
        for (form in forms) {
            val actionRaw = form.attr("action").ifBlank { "download.php" }
            val actionUrl = resolveAgainst(actionRaw, pageUrl) ?: continue
            val method = form.attr("method").trim().uppercase(Locale.US)
            val inputs = form.select("input[name]")
            if (inputs.isEmpty()) continue

            val params = linkedMapOf<String, String>()
            inputs.forEach { input ->
                val name = input.attr("name").trim()
                val type = input.attr("type").lowercase(Locale.US)
                if (name.isNotBlank() && type != "reset" && type != "button") {
                    params[name] = input.attr("value")
                }
            }
            if (params.isEmpty()) continue

            val resp = if (method == "GET") {
                val urlBuilder = actionUrl.toHttpUrlOrNull()?.newBuilder()
                if (urlBuilder != null) {
                    params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
                    executeGet(client, urlBuilder.build().toString(), referer = pageUrl)
                } else {
                    null
                }
            } else {
                val formBodyBuilder = FormBody.Builder(StandardCharsets.UTF_8)
                params.forEach { (k, v) -> formBodyBuilder.add(k, v) }
                val request = Request.Builder()
                    .url(actionUrl)
                    .header("User-Agent", NetworkClientFactory.DESKTOP_CHROME_UA)
                    .header("Referer", pageUrl)
                    .post(formBodyBuilder.build())
                    .build()
                executeCall(client, request)
            }
            if (resp != null && isValidBencodeTorrent(resp.bytes)) {
                return resp.bytes
            }
        }

        // 2. 尝试直接的 .torrent 或 download.php 链接
        val directLinks = doc.select("a[href]").mapNotNull { a ->
            val href = a.absUrl("href").ifBlank { resolveAgainst(a.attr("href"), pageUrl).orEmpty() }
            href.takeIf {
                it.endsWith(".torrent", ignoreCase = true) ||
                    it.contains("download.php", ignoreCase = true)
            }
        }.distinct()

        for (link in directLinks) {
            val resp = executeGet(client, link, referer = pageUrl)
            if (isValidBencodeTorrent(resp.bytes)) {
                return resp.bytes
            }
        }
        return null
    }

    private fun executeGet(client: OkHttpClient, url: String, referer: String?): RawHttpResponse {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", NetworkClientFactory.DESKTOP_CHROME_UA)
            .header("Accept", "*/*")
            .get()
        if (!referer.isNullOrBlank()) {
            builder.header("Referer", referer)
        }
        return executeCall(client, builder.build())
    }

    private fun executeCall(client: OkHttpClient, request: Request): RawHttpResponse {
        client.newCall(request).execute().use { response ->
            return RawHttpResponse(
                finalUrl = response.request.url.toString(),
                contentType = response.header("Content-Type"),
                bytes = response.body.bytes(),
            )
        }
    }

    private fun resolveAgainst(raw: String, baseUrl: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        return baseUrl.toHttpUrlOrNull()?.resolve(trimmed)?.toString()
    }

    /**
     * 严格校验返回内容是否为合法 bencode `.torrent` 文件（以 `d` 开头且包含 `announce` 或 `info` 字典键）。
     */
    private fun isValidBencodeTorrent(bytes: ByteArray): Boolean {
        if (bytes.size < 32) return false
        if (bytes[0] != 'd'.code.toByte()) return false
        val probeHead = String(bytes, 0, minOf(bytes.size, 4096), StandardCharsets.ISO_8859_1)
        val hasBencodeKeys = probeHead.contains("8:announce") ||
            probeHead.contains("4:info") ||
            probeHead.contains("announce") ||
            probeHead.contains("info")
        val looksLikeHtml = probeHead.contains("<html", ignoreCase = true) ||
            probeHead.contains("<!doctype", ignoreCase = true)
        return hasBencodeKeys && !looksLikeHtml
    }

    private fun saveToLocalDownloads(
        dateFolder: String,
        fileName: String,
        bytes: ByteArray,
    ): Result<String> = runCatching {
        val relativeDir = "Download/TT66YY/$dateFolder"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/x-bittorrent")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TT66YY/$dateFolder")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建 MediaStore 下载条目")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: error("无法打开输出流")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            "$relativeDir/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "TT66YY/$dateFolder",
            )
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            outFile.writeBytes(bytes)
            "$relativeDir/$fileName"
        }
    }

    private data class RawHttpResponse(
        val finalUrl: String,
        val contentType: String?,
        val bytes: ByteArray,
    )
}
