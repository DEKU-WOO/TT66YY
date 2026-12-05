package com.tt66yy.reader.data.local

import android.content.Context
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class CacheDashboardStats(
    val totalCachedThreads: Int = 0,
    val textCachedThreads: Int = 0,
    val mediaAndBtCachedThreads: Int = 0,
    val incompleteThreadsInCurrentList: Int = 0,
    val thumbnailCount: Int = 0,
    val thumbnailBytes: Long = 0L,
    val diskImageFileCount: Int = 0,
    val dbSizeBytes: Long = 0L,
    val imageCacheSizeBytes: Long = 0L,
    val imageCacheLimitBytes: Long = 1024L * 1024L * 1024L,
    val oldestCacheTimestamp: Long? = null,
) {
    val totalSizeBytes: Long
        get() = dbSizeBytes + imageCacheSizeBytes
}

data class CacheCleanSummary(
    val removedDbRows: Int,
    val removedImageFiles: Int,
    val freedBytes: Long,
)

/**
 * 1GB 留新清旧自动缓存维护管理器：
 * - 磁盘图片缓存目录固定为 `cacheDir/image_cache`，默认上限 1GB（支持 500M / 1G / 2G），默认保留 30 天（支持 7 / 30 / 90 天）；
 * - 静默巡检与手动「仅清过期旧缓存」：
 *   1. 按时间淘汰：删除 Room 中 `updatedAt < now - retentionDays` 的过期帖子与 `image_cache` 中早于 `retentionDays` 的旧图片文件；
 *   2. 按容量上限兜底：若 `image_cache` 目录总大小超过设定上限，按文件最后修改时间从最旧到最新逐个删除，
 *      直至回落到上限的 83% 水位线（1GB 对应约 850MB）停止。
 */
class CacheMaintenanceManager(
    private val appContext: Context,
    private val previewCacheDao: PreviewCacheDao,
    private val thumbnailDao: ThumbnailDao,
    private val readerTextCacheDao: ReaderTextCacheDao,
    private val thumbnailStore: ThumbnailStore,
    private val settingsPreferences: SettingsPreferences,
) {
    val imageCacheDir: File
        get() = appContext.cacheDir.resolve(IMAGE_CACHE_DIR_NAME)

    suspend fun collectStats(incompleteCountInCurrentList: Int = 0): CacheDashboardStats =
        withContext(Dispatchers.IO) {
            val policy = settingsPreferences.getCachePolicy()
            val total = previewCacheDao.count()
            val textCount = previewCacheDao.countTextThreads()
            val mediaBtCount = previewCacheDao.countMediaAndBtThreads()
            val oldest = previewCacheDao.oldestUpdatedAt()
            val thumbCount = runCatching { thumbnailDao.getTotalCount() }.getOrDefault(0)
            val thumbBytes = runCatching { thumbnailDao.getTotalBytes() }.getOrDefault(0L)

            val dbSize = calculateDatabaseSizeBytes()
            val imageFiles = listCacheDataFiles()
            val imageSize = imageFiles.sumOf { it.length() }

            CacheDashboardStats(
                totalCachedThreads = total,
                textCachedThreads = textCount,
                mediaAndBtCachedThreads = mediaBtCount,
                incompleteThreadsInCurrentList = incompleteCountInCurrentList,
                thumbnailCount = thumbCount,
                thumbnailBytes = thumbBytes,
                diskImageFileCount = imageFiles.size,
                dbSizeBytes = dbSize,
                imageCacheSizeBytes = imageSize,
                imageCacheLimitBytes = policy.imageCacheMaxBytes,
                oldestCacheTimestamp = oldest,
            )
        }

    /**
     * 执行「留新清旧」巡检（冷启动 4 秒后或设置页点击「仅清过期旧缓存」时调用）。
     */
    suspend fun runRetentionAndCapMaintenance(): CacheCleanSummary = withContext(Dispatchers.IO) {
        val policy = settingsPreferences.getCachePolicy()
        val now = System.currentTimeMillis()
        val retentionMs = policy.retentionDays.toLong() * DAY_MS
        val expireBefore = now - retentionMs

        var removedDbRows = 0
        var removedFiles = 0
        var freedBytes = 0L

        // 1. 按时间淘汰过期 Room 索引与过期缩略图
        runCatching {
            removedDbRows = previewCacheDao.deleteExpired(expireBefore)
            thumbnailDao.deleteOlderThan(expireBefore)
        }

        // 2. 按时间淘汰过期图片磁盘缓存文件（跳过 journal 元数据文件）
        val remainingFiles = mutableListOf<File>()
        for (file in listCacheDataFiles()) {
            if (file.lastModified() in 1 until expireBefore) {
                val len = file.length()
                if (file.delete()) {
                    removedFiles++
                    freedBytes += len
                } else {
                    remainingFiles.add(file)
                }
            } else {
                remainingFiles.add(file)
            }
        }

        // 3. 按容量上限兜底：超过设定上限时，按最旧修改时间回收至 83% 水位线
        val maxBytes = policy.imageCacheMaxBytes
        val targetWatermarkBytes = (maxBytes * WATERMARK_RATIO).toLong()
        var currentTotalBytes = remainingFiles.sumOf { it.length() }

        if (currentTotalBytes > maxBytes) {
            val sortedOldestFirst = remainingFiles.sortedBy { it.lastModified() }
            for (file in sortedOldestFirst) {
                if (currentTotalBytes <= targetWatermarkBytes) break
                val len = file.length()
                if (file.delete()) {
                    currentTotalBytes -= len
                    removedFiles++
                    freedBytes += len
                }
            }
        }

        CacheCleanSummary(
            removedDbRows = removedDbRows,
            removedImageFiles = removedFiles,
            freedBytes = freedBytes,
        )
    }

    /**
     * 清空全部缓存：Room 预览表 + 缩略图表 + 近期长文正文缓存 + Coil 3 内存与磁盘缓存。
     * 严禁触碰 browsing_history 表及其中的阅读进度记录。
     */
    suspend fun clearAllCaches(): CacheCleanSummary = withContext(Dispatchers.IO) {
        val beforeFiles = listCacheDataFiles()
        val beforeImageBytes = beforeFiles.sumOf { it.length() }
        val removedDbRows = runCatching { previewCacheDao.clearAll() }.getOrDefault(0)
        runCatching { thumbnailDao.deleteAll() }
        runCatching { readerTextCacheDao.clearAll() }
        thumbnailStore.clearMemoryCache()

        runCatching {
            val loader = SingletonImageLoader.get(appContext)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }

        var extraRemoved = 0
        for (file in listCacheDataFiles()) {
            if (file.delete()) extraRemoved++
        }

        CacheCleanSummary(
            removedDbRows = removedDbRows,
            removedImageFiles = maxOf(beforeFiles.size, extraRemoved),
            freedBytes = beforeImageBytes,
        )
    }

    private fun calculateDatabaseSizeBytes(): Long {
        val dbFile = appContext.getDatabasePath(DB_NAME)
        val walFile = File("${dbFile.path}-wal")
        val shmFile = File("${dbFile.path}-shm")
        var total = 0L
        if (dbFile.exists()) total += dbFile.length()
        if (walFile.exists()) total += walFile.length()
        if (shmFile.exists()) total += shmFile.length()
        return total
    }

    private fun listCacheDataFiles(): List<File> {
        val dir = imageCacheDir
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { file ->
                file.isFile &&
                    !file.name.equals("journal", ignoreCase = true) &&
                    !file.name.startsWith("journal.", ignoreCase = true)
            }
            .orEmpty()
    }

    companion object {
        const val IMAGE_CACHE_DIR_NAME = "image_cache"
        private const val DB_NAME = "tt66yy_reader.db"
        private const val DAY_MS = 24L * 60L * 60L * 1000L
        private const val WATERMARK_RATIO = 0.83
    }
}
