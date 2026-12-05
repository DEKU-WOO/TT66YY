package com.tt66yy.reader.data.local

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 高压缩比缩略图生成器与内存 LruCache 存储：
 * - 一级内存缓存：`LruCache<String, ImageBitmap>(400)`，Key 为 `"$tid:$slotIndex"`，列表快速滑动 0ms 命中；
 * - 二级 Room 持久化：`256×256` 降采样 + `RGB_565` + 高压缩比 WebP（质量 48），单张约 5~10 KB。
 */
class ThumbnailStore(
    private val thumbnailDao: ThumbnailDao,
    private val imageOkHttpClient: OkHttpClient,
) {
    private val memoryCache = LruCache<String, ImageBitmap>(MAX_MEMORY_ENTRIES)

    private fun cacheKey(tid: String, slotIndex: Int): String = "$tid:$slotIndex"

    fun getFromMemory(tid: String, slotIndex: Int): ImageBitmap? =
        memoryCache.get(cacheKey(tid, slotIndex))

    suspend fun loadThumbnailBitmap(tid: String, slotIndex: Int): ImageBitmap? {
        val key = cacheKey(tid, slotIndex)
        memoryCache.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            val entity = runCatching { thumbnailDao.getThumbnail(tid, slotIndex) }.getOrNull()
                ?: return@withContext null
            val bitmap = runCatching {
                BitmapFactory.decodeByteArray(entity.data, 0, entity.data.size)
            }.getOrNull() ?: return@withContext null
            val imageBitmap = bitmap.asImageBitmap()
            memoryCache.put(key, imageBitmap)
            imageBitmap
        }
    }

    /**
     * 后台下载图片 -> 2 的幂次降采样解码（RGB_565）-> 按比例缩放至最长边 <= 256px ->
     * 以 WebP 质量 48 压缩为 ByteArray，并同步写入内存 LruCache。
     */
    suspend fun fetchAndCompressThumbnail(
        tid: String,
        slotIndex: Int,
        imageUrl: String,
    ): ThumbnailEntity? = withContext(Dispatchers.IO) {
        val rawBytes = downloadImageBytes(imageUrl) ?: return@withContext null
        if (rawBytes.isEmpty()) return@withContext null

        var decodedBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null
        try {
            // 1. 仅探测原始宽高，计算 2 的幂次 inSampleSize
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val srcWidth = boundsOpts.outWidth
            val srcHeight = boundsOpts.outHeight
            if (srcWidth <= 0 || srcHeight <= 0) return@withContext null

            val sampleSize = calculatePowerOfTwoSampleSize(srcWidth, srcHeight, TARGET_MAX_PX)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            decodedBitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                ?: return@withContext null

            // 2. 按原图比例精确缩放至最长边 <= 256px
            val w = decodedBitmap.width
            val h = decodedBitmap.height
            val longest = max(w, h)
            val finalBitmap = if (longest > TARGET_MAX_PX) {
                val ratio = TARGET_MAX_PX.toFloat() / longest.toFloat()
                val targetW = (w * ratio).roundToInt().coerceAtLeast(1)
                val targetH = (h * ratio).roundToInt().coerceAtLeast(1)
                scaledBitmap = Bitmap.createScaledBitmap(decodedBitmap, targetW, targetH, true)
                if (scaledBitmap !== decodedBitmap) {
                    decodedBitmap.recycle()
                    decodedBitmap = null
                }
                scaledBitmap!!
            } else {
                decodedBitmap
            }

            // 3. 高压缩比 WebP（质量 48）编码
            val out = ByteArrayOutputStream()
            @Suppress("DEPRECATION")
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
            val compressedOk = finalBitmap.compress(format, WEBP_QUALITY, out)
            if (!compressedOk) return@withContext null
            val webpBytes = out.toByteArray()
            if (webpBytes.isEmpty()) return@withContext null

            // 4. 同步写入一级内存 LruCache 供界面 0ms 直出
            memoryCache.put(cacheKey(tid, slotIndex), finalBitmap.asImageBitmap())

            ThumbnailEntity(
                tid = tid,
                slotIndex = slotIndex,
                data = webpBytes,
                updatedAt = System.currentTimeMillis(),
            )
        } catch (e: Exception) {
            AppLogger.e("Thumbnail", "压缩缩略图失败 tid=$tid slot=$slotIndex", e)
            runCatching { decodedBitmap?.recycle() }
            runCatching { scaledBitmap?.recycle() }
            null
        }
    }

    fun clearMemoryCache() {
        memoryCache.evictAll()
    }

    private fun downloadImageBytes(imageUrl: String): ByteArray? {
        return runCatching {
            val request = Request.Builder()
                .url(imageUrl)
                .get()
                .build()
            imageOkHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                response.body.bytes()
            }
        }.getOrNull()
    }

    private fun calculatePowerOfTwoSampleSize(srcWidth: Int, srcHeight: Int, targetMaxPx: Int): Int {
        var sampleSize = 1
        var halfW = srcWidth / 2
        var halfH = srcHeight / 2
        while (halfW >= targetMaxPx || halfH >= targetMaxPx) {
            sampleSize *= 2
            halfW /= 2
            halfH /= 2
        }
        return sampleSize.coerceAtLeast(1)
    }

    companion object {
        private const val MAX_MEMORY_ENTRIES = 400
        private const val TARGET_MAX_PX = 256
        private const val WEBP_QUALITY = 48
    }
}
