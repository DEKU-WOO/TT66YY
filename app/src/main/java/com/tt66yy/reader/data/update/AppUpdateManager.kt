package com.tt66yy.reader.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import com.tt66yy.reader.BuildConfig
import com.tt66yy.reader.data.local.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ReleaseInfo(
    val tagName: String,
    val title: String,
    val releaseNotes: String,
    val publishedAt: String,
    val apkFileName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
)

data class UpdateCheckResult(
    val latestRelease: ReleaseInfo,
    val hasNewVersion: Boolean,
    val checkedVia: String,
)

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val sourceLabel: String,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            -1f
        }
}

sealed interface InstallLaunchResult {
    data object Launched : InstallLaunchResult
    data object PermissionRequired : InstallLaunchResult
    data class Failed(val reason: String) : InstallLaunchResult
}

/**
 * 基于 GitHub Releases 的应用内自动更新器（支持镜像加速与直连自动回退）。
 */
class AppUpdateManager(
    private val okHttpClient: OkHttpClient = defaultUpdateClient(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun checkLatestRelease(config: UpdateConfig): Result<UpdateCheckResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val startMs = SystemClock.elapsedRealtime()
                val candidates = buildMetadataCandidates(config)
                var lastError: Throwable? = null

                for ((label, url) in candidates) {
                    val attempt = runCatching {
                        val req = Request.Builder()
                            .url(url)
                            .get()
                            .header("Accept", "application/vnd.github+json")
                            .header("User-Agent", "TT66YY-Android/${BuildConfig.VERSION_NAME}")
                            .build()
                        okHttpClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                throw IOException("HTTP ${resp.code}")
                            }
                            val body = resp.body.string()
                            parseReleaseJson(body)
                        }
                    }

                    if (attempt.isSuccess) {
                        val release = attempt.getOrThrow()
                        val hasNew = isRemoteNewer(
                            remoteTag = release.tagName,
                            apkFileName = release.apkFileName,
                            currentVersionName = BuildConfig.VERSION_NAME,
                            currentVersionCode = BuildConfig.VERSION_CODE,
                        )
                        val costMs = SystemClock.elapsedRealtime() - startMs
                        AppLogger.i(
                            "Update",
                            "检查更新完成 ($label, ${costMs}ms): 当前=${BuildConfig.BUILD_VERSION_LABEL}, 最新=${release.tagName}, 有更新=$hasNew",
                        )
                        return@runCatching UpdateCheckResult(
                            latestRelease = release,
                            hasNewVersion = hasNew,
                            checkedVia = label,
                        )
                    } else {
                        lastError = attempt.exceptionOrNull()
                        AppLogger.i("Update", "检查更新通道失败 ($label): ${lastError?.message}")
                    }
                }

                throw lastError ?: IOException("无法获取最新版本信息，请稍后重试")
            }
        }

    suspend fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        config: UpdateConfig,
        onProgress: (DownloadProgress) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.applicationContext.cacheDir, "updates").apply { mkdirs() }
            updatesDir.listFiles()?.forEach { old ->
                if (old.isFile && (old.name.endsWith(".apk") || old.name.endsWith(".part"))) {
                    old.delete()
                }
            }

            val targetFile = File(
                updatesDir,
                release.apkFileName.ifBlank { "TT66YY-${release.tagName}.apk" },
            )
            val tempFile = File(updatesDir, "${targetFile.name}.part")
            val candidates = buildDownloadCandidates(release.apkDownloadUrl, config)
            var lastError: Throwable? = null

            for ((label, url) in candidates) {
                val attempt = runCatching {
                    AppLogger.i("Update", "开始下载安装包 ($label): $url")
                    val req = Request.Builder()
                        .url(url)
                        .get()
                        .header("User-Agent", "TT66YY-Android/${BuildConfig.VERSION_NAME}")
                        .build()

                    okHttpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IOException("HTTP ${resp.code}")
                        }
                        val body = resp.body
                        val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes

                        body.byteStream().use { input ->
                            FileOutputStream(tempFile).use { output ->
                                val buffer = ByteArray(16 * 1024)
                                var downloaded = 0L
                                var lastEmitMs = 0L
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                    downloaded += read
                                    val now = SystemClock.elapsedRealtime()
                                    if (now - lastEmitMs >= 100L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                        lastEmitMs = now
                                        onProgress(
                                            DownloadProgress(
                                                downloadedBytes = downloaded,
                                                totalBytes = totalBytes,
                                                sourceLabel = label,
                                            ),
                                        )
                                    }
                                }
                                output.flush()
                            }
                        }

                        if (!tempFile.exists() || tempFile.length() < 1024L * 100L) {
                            throw IOException("下载文件不完整 (${tempFile.length()} bytes)")
                        }
                        if (targetFile.exists()) targetFile.delete()
                        if (!tempFile.renameTo(targetFile)) {
                            tempFile.copyTo(targetFile, overwrite = true)
                            tempFile.delete()
                        }
                        AppLogger.i("Update", "安装包下载完成 ($label): ${targetFile.name} (${targetFile.length()} bytes)")
                        targetFile
                    }
                }

                if (attempt.isSuccess) {
                    return@runCatching attempt.getOrThrow()
                } else {
                    tempFile.delete()
                    lastError = attempt.exceptionOrNull()
                    AppLogger.i("Update", "下载通道失败 ($label)，准备回退: ${lastError?.message}")
                }
            }

            throw lastError ?: IOException("安装包下载失败，请检查网络或切换镜像源")
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File): InstallLaunchResult {
        if (!context.packageManager.canRequestPackageInstalls()) {
            runCatching {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(permIntent)
            }
            AppLogger.i("Update", "缺少「安装未知应用」权限，已引导跳转系统设置页")
            return InstallLaunchResult.PermissionRequired
        }

        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            AppLogger.i("Update", "已拉起系统安装器覆盖安装: ${apkFile.name}")
            InstallLaunchResult.Launched
        }.getOrElse { t ->
            AppLogger.e("Update", "拉起系统安装器失败", t)
            InstallLaunchResult.Failed(t.message ?: "无法拉起系统安装器")
        }
    }

    private fun buildMetadataCandidates(config: UpdateConfig): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        if (config.useMirror) {
            val prefix = config.effectiveMirrorPrefix()
            if (prefix.isNotBlank()) {
                list += "${config.selectedMirror.label} 镜像" to "${prefix}$LATEST_RELEASE_API_URL"
            }
        }
        list += "GitHub 直连" to LATEST_RELEASE_API_URL
        return list
    }

    private fun buildDownloadCandidates(rawUrl: String, config: UpdateConfig): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        if (config.useMirror) {
            val selectedPrefix = config.effectiveMirrorPrefix()
            if (selectedPrefix.isNotBlank()) {
                list += config.selectedMirror.label to "${selectedPrefix}$rawUrl"
            }
            UpdateMirrorOption.entries
                .filter { it != UpdateMirrorOption.CUSTOM && it != config.selectedMirror }
                .forEach { fallback ->
                    list += "${fallback.label} (备用)" to "${fallback.defaultPrefix}$rawUrl"
                }
        }
        list += "GitHub 直连" to rawUrl
        return list
    }

    private fun parseReleaseJson(rawJson: String): ReleaseInfo {
        val root = json.parseToJsonElement(rawJson) as? JsonObject
            ?: throw IOException("Release 响应格式无效")

        val tagName = root.str("tag_name")
        if (tagName.isBlank()) throw IOException("未找到有效版本号 tag_name")

        val title = root.str("name").ifBlank { tagName }
        val body = root.str("body").ifBlank { "本次构建暂无额外更新说明。" }
        val publishedAt = root.str("published_at")

        val assets = root["assets"] as? JsonArray
        val apkAsset = assets
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { asset ->
                asset.str("name").endsWith(".apk", ignoreCase = true) &&
                    asset.str("browser_download_url").startsWith("http")
            }
            ?: throw IOException("最新 Release 中未找到 APK 安装包附件")

        return ReleaseInfo(
            tagName = tagName,
            title = title,
            releaseNotes = body,
            publishedAt = publishedAt,
            apkFileName = apkAsset.str("name"),
            apkDownloadUrl = apkAsset.str("browser_download_url"),
            apkSizeBytes = (apkAsset["size"] as? JsonPrimitive)?.longOrNull ?: 0L,
        )
    }

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.content?.trim().orEmpty()

    companion object {
        const val GITHUB_REPO = "DEKU-WOO/TT66YY"
        const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"

        private val RUN_NUMBER_REGEX = Regex("(?:^|[-_.\\s])r(\\d+)(?:\\.apk|$)", RegexOption.IGNORE_CASE)
        private val SEMVER_REGEX = Regex("v?(\\d+)\\.(\\d+)\\.(\\d+)")

        fun isRemoteNewer(
            remoteTag: String,
            apkFileName: String = "",
            currentVersionName: String,
            currentVersionCode: Int,
        ): Boolean {
            val remoteRun = RUN_NUMBER_REGEX.find(remoteTag.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: RUN_NUMBER_REGEX.find(apkFileName.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()
            // build.gradle.kts: versionCode = 10 + ciRunNumber, versionName = "0.2.$ciRunNumber"
            val localRun = (currentVersionCode - 10).takeIf { it > 0 } ?: 1
            if (remoteRun != null) {
                return remoteRun > localRun
            }

            val remoteSem = SEMVER_REGEX.find(remoteTag)?.groupValues?.drop(1)?.mapNotNull { it.toIntOrNull() }
            val localSem = SEMVER_REGEX.find(currentVersionName)?.groupValues?.drop(1)?.mapNotNull { it.toIntOrNull() }
            if (remoteSem != null && localSem != null && remoteSem.size == 3 && localSem.size == 3) {
                for (i in 0..2) {
                    if (remoteSem[i] != localSem[i]) return remoteSem[i] > localSem[i]
                }
                return false
            }
            return remoteTag.trim() != currentVersionName.trim()
        }

        fun defaultUpdateClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
