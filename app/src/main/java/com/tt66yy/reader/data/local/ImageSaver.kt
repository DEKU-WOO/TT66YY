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
 * - 保存至系统相册 `Pictures/TT66YY/<安全帖名>/`；
 * - 零重复流量优先复用 Coil 3 磁盘缓存（`SingletonImageLoader.get(context).diskCache?.openSnapshot(imageUrl)`）；
 * - 仅在磁盘缓存未命中时才通过 `imageOkHttpClient`（自动带防盗链 Referer）下载保存。
 */
class ImageSaver(
    private val appContext: Context,
    private val imageOkHttpClient: OkHttpClient,
) {
    private val unsafeFolderChars = Regex("""[/\\:*?"<>|\r\n\t\u0000-\u001F]""")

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
            val safeFolder = sanitizeFolderName(threadTitle)
            val fileName = "img_${String.format(Locale.US, "%03d", imageIndex)}_${System.currentTimeMillis() % 10000}.$ext"

            val savedPath = writeToPictures(
                safeFolder = safeFolder,
                fileName = fileName,
                mimeType = mime,
                bytes = bytes,
            )
            val sourceTag = if (fromCache) "（复用缓存）" else "（网络下载）"
            "已保存至 $savedPath $sourceTag"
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

    private fun writeToPictures(
        safeFolder: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): String {
        val relativeDir = "Pictures/TT66YY/$safeFolder"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/TT66YY/$safeFolder")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建相册条目")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: error("无法打开相册输出流")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return "$relativeDir/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "TT66YY/$safeFolder",
            )
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            outFile.writeBytes(bytes)
            MediaScannerConnection.scanFile(appContext, arrayOf(outFile.absolutePath), arrayOf(mimeType), null)
            return "$relativeDir/$fileName"
        }
    }

    private fun sanitizeFolderName(title: String): String {
        val cleaned = title
            .replace(unsafeFolderChars, "_")
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""_+"""), "_")
            .trim(' ', '_', '.')
            .take(56)
            .trimEnd(' ', '_', '.')
        return cleaned.ifBlank { "TT66YY_Images" }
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
}
