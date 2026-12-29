package com.tt66yy.reader

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.tt66yy.reader.data.local.AppLogger
import com.tt66yy.reader.data.local.CacheMaintenanceManager
import com.tt66yy.reader.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath

/**
 * 自定义 Application：
 * - 持有全局 [AppContainer] 单例容器；
 * - 配置 Coil 3 [SingletonImageLoader.Factory]：使用 `cacheDir/image_cache` 目录，默认 1GB 磁盘缓存上限（可配置 500M / 1G / 2G）；
 * - 冷启动 4 秒后在后台静默执行「留新清旧」缓存巡检，不阻塞首屏渲染；
 * - 冷启动后台静默检查全动态镜像池（为空或超 12 小时自动触发两跳抓新并测速切换最快镜像）。
 */
class TT66YYApplication : Application(), SingletonImageLoader.Factory {

    lateinit var appContainer: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeImageLoader: ImageLoader? = null

    override fun onCreate() {
        super.onCreate()
        AppLogger.installCrashHandler(this)
        appContainer = AppContainer(this)

        // 冷启动后台静默检查全动态镜像
        appScope.launch {
            runCatching {
                appContainer.repository.autoRefreshMirrorsIfNeeded()
            }
        }

        // 冷启动 4 秒后后台静默执行 1GB 留新清旧缓存巡检
        appScope.launch {
            delay(4_000L)
            runCatching {
                appContainer.cacheMaintenanceManager.runRetentionAndCapMaintenance()
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            val loader = activeImageLoader
            appScope.launch {
                runCatching {
                    loader?.memoryCache?.clear()
                }
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val maxDiskBytes = appContainer.settingsPreferences.getImageCacheMaxBytesBlocking()
        return ImageLoader.Builder(context)
            .components {
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { appContainer.imageOkHttpClient },
                    ),
                )
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve(CacheMaintenanceManager.IMAGE_CACHE_DIR_NAME).toOkioPath())
                    .maxSizeBytes(maxDiskBytes)
                    .build()
            }
            .crossfade(true)
            .build()
            .also { activeImageLoader = it }
    }
}
