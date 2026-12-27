package com.tt66yy.reader.data.local

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale

/**
 * 看图阅读器单图保存器：
 * - 保存至 `Download/TT66YY/Images/`（Android 10+ 走 `MediaStore.Downloads`，Android 9 及以下走公开下载目录）；
 * - 零重复流量优先复用 Coil 3 磁盘缓存（`SingletonImageLoader.get(context).diskCache?.openSnapshot(imageUrl)`）；
 * - 仅在磁盘缓存未命中时才通过 `imageOkHttpClient`（自动带防盗链 Referer）下载保存。
 */
class ImageSaver(
    private val appContext: Context,
    private val imageOkHttpClient: OkHttpClient,
) {
    private val unsafeFileChars = Regex("""[/\\:*?"<>|\r\n\t\u0000-\u001F]""")

    suspend fun saveImageToGallery(
        imageUrl: String,
        threadTitle: String,
        imageIndex: Int,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (bytes, fromCache) = readFromCoilDiskCache(imageUrl)?.let { it to true }
                ?: (downloadImageBytes(imageUrl) to false)

            if (bytes.isEmpty()) error("图片内容为空")

            val (ext, mime) = detectExtensionAndMime(imageUrl, bytes)
            val safePrefix = sanitizeFilePrefix(threadTitle)
            val seq = String.format(Locale.US, "%03d", imageIndex)
            val suffix = System.currentTimeMillis() % 10000
            val fileName = if (safePrefix.isNotEmpty()) {
                "${safePrefix}_img_${seq}_${suffix}.$ext"
            } else {
                "img_${seq}_${suffix}.$ext"
            }

            val savedPath = writeToDownloads(
                fileName = fileName,
                mimeType = mime,
                bytes = bytes,
            )
            val sourceTag = if (fromCache) "复用缓存" else "网络下载"
            AppLogger.i("ImageSaver", "Saved image to $savedPath ($sourceTag)")
            "已保存至 $IMAGES_RELATIVE_DIR"
        }
    }

    private fun readFromCoilDiskCache(imageUrl: String): ByteArray? {
        return runCatching {
            val diskCache = SingletonImageLoader.get(appContext).diskCache ?: return null
            diskCache.openSnapshot(imageUrl)?.use { snapshot ->
                snapshot.data.toFile().readBytes()
            }
        }.getOrNull()
    }

    private fun downloadImageBytes(imageUrl: String): ByteArray {
        val request = Request.Builder()
            .url(imageUrl)
            .get()
            .build()
        imageOkHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("图片下载失败 HTTP ${response.code}")
            }
            return response.body.bytes()
        }
    }

    private fun writeToDownloads(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TT66YY/Images")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建下载条目")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: error("无法打开下载输出流")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return "$IMAGES_RELATIVE_DIR/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "TT66YY/Images",
            )
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            outFile.writeBytes(bytes)
            MediaScannerConnection.scanFile(appContext, arrayOf(outFile.absolutePath), arrayOf(mimeType), null)
            return "$IMAGES_RELATIVE_DIR/$fileName"
        }
    }

    private fun sanitizeFilePrefix(title: String): String {
        return title
            .replace(unsafeFileChars, "_")
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""_+"""), "_")
            .trim(' ', '_', '.')
            .take(32)
            .trimEnd(' ', '_', '.')
    }

    private fun detectExtensionAndMime(url: String, bytes: ByteArray): Pair<String, String> {
        if (bytes.size >= 12) {
            // PNG: 89 50 4E 47
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) {
                return "png" to "image/png"
            }
            // GIF: 47 49 46 38
            if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) {
                return "gif" to "image/gif"
            }
            // WEBP: RIFF....WEBP
            if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte()
            ) {
                return "webp" to "image/webp"
            }
        }
        val lower = url.substringBefore('?').lowercase(Locale.US)
        return when {
            lower.endsWith(".png") -> "png" to "image/png"
            lower.endsWith(".webp") -> "webp" to "image/webp"
            lower.endsWith(".gif") -> "gif" to "image/gif"
            else -> "jpg" to "image/jpeg"
        }
    }

    companion object {
        private const val IMAGES_RELATIVE_DIR = "Download/TT66YY/Images"
    }
}
