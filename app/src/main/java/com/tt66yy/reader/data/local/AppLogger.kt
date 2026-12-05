package com.tt66yy.reader.data.local

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.tt66yy.reader.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogDisplaySnapshot(
    val totalCount: Int = 0,
    val maxCount: Int = AppLogger.MAX_RUNTIME_LOG_ENTRIES,
    val lastCrashTime: String? = null,
    val lastCrashPreview: String? = null,
    val entriesNewestFirst: List<String> = emptyList(),
)

/**
 * 全局崩溃捕获与轻量环形运行日志管理器：
 * - 在 `TT66YYApplication.onCreate()` 最早期注册 `Thread.setDefaultUncaughtExceptionHandler`（串联系统原有处理器）；
 * - 崩溃时同步将设备信息、App 版本号、时间及完整堆栈写入 `filesDir/logs/last_crash.txt`；
 * - 线程安全环形运行日志严格限制上限为 200 条（`MAX_RUNTIME_LOG_ENTRIES = 200`），超限自动淘汰最早旧日志；
 * - 暴露 `logRevision: StateFlow<Long>` 供 UI 实时感知日志更新，并以最新置顶倒序提供展示快照。
 */
object AppLogger {
    const val MAX_RUNTIME_LOG_ENTRIES = 200

    private const val LOGS_DIR_NAME = "logs"
    private const val CRASH_FILE_NAME = "last_crash.txt"
    private const val RUNTIME_FILE_NAME = "runtime.log"
    private const val MAX_CLIPBOARD_CHARS = 25_000

    private val lock = Any()
    private val _logRevision = MutableStateFlow(0L)
    val logRevision: StateFlow<Long> = _logRevision.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var crashHandlerInstalled = false

    fun installCrashHandler(context: Context) {
        appContext = context.applicationContext
        if (crashHandlerInstalled) return
        synchronized(lock) {
            if (crashHandlerInstalled) return
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    writeCrashReportSync(context.applicationContext, thread, throwable)
                }
                previousHandler?.uncaughtException(thread, throwable)
            }
            crashHandlerInstalled = true
        }
        i("AppLogger", "Global crash handler installed (v${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE})")
    }

    fun i(tag: String, message: String) {
        appendRuntimeLog("I", tag, message, null)
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        appendRuntimeLog("E", tag, message, throwable)
    }

    /**
     * 获取最新置顶（倒序）的运行日志与崩溃摘要快照（最多 200 条）。
     */
    fun getLogDisplaySnapshot(): LogDisplaySnapshot {
        val ctx = appContext ?: return LogDisplaySnapshot()
        return synchronized(lock) {
            val crashFile = getCrashFile(ctx)
            val entries = loadCappedRuntimeEntriesLocked(ctx)

            var crashTime: String? = null
            var crashPreview: String? = null
            if (crashFile.exists() && crashFile.length() > 0L) {
                val lines = runCatching { crashFile.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
                crashTime = lines.firstOrNull { it.startsWith("Time:") }
                    ?.removePrefix("Time:")
                    ?.trim()
                    ?.ifBlank { null }
                    ?: formatTimestamp(crashFile.lastModified())
                val previewLines = lines.filter { it.isNotBlank() }.take(6)
                if (previewLines.isNotEmpty()) {
                    crashPreview = previewLines.joinToString("\n")
                }
            }

            LogDisplaySnapshot(
                totalCount = entries.size,
                maxCount = MAX_RUNTIME_LOG_ENTRIES,
                lastCrashTime = crashTime,
                lastCrashPreview = crashPreview,
                entriesNewestFirst = entries.asReversed(),
            )
        }
    }

    /**
     * 构造适合写入系统剪贴板的日志文本：
     * - 优先拼接完整「最近一次崩溃报告（last_crash.txt）」；
     * - 随后附上最新运行日志（倒序，最新在前，最多 200 条）；
     * - 总字符数严格控制在 25,000 字符以内，防止触发 TransactionTooLargeException。
     */
    fun buildClipboardLogText(): String {
        val ctx = appContext ?: return "日志未初始化"
        return synchronized(lock) {
            val crashFile = getCrashFile(ctx)
            val entries = loadCappedRuntimeEntriesLocked(ctx)

            val sb = StringBuilder()
            sb.appendLine("=== TT66YY 诊断日志 (${formatTimestamp(System.currentTimeMillis())}) ===")
            sb.appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) | Device: ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            sb.appendLine()

            if (crashFile.exists() && crashFile.length() > 0L) {
                sb.appendLine("----- 最近一次崩溃报告 (last_crash.txt) -----")
                val crashText = runCatching { crashFile.readText(Charsets.UTF_8) }.getOrDefault("")
                sb.appendLine(crashText.trim())
                sb.appendLine()
            } else {
                sb.appendLine("----- 最近一次崩溃报告 -----")
                sb.appendLine("暂无崩溃记录")
                sb.appendLine()
            }

            sb.appendLine("----- 最新运行日志 (${entries.size}/$MAX_RUNTIME_LOG_ENTRIES 条，最新在前) -----")
            if (entries.isEmpty()) {
                sb.appendLine("暂无运行日志")
            } else {
                entries.asReversed().forEach { sb.appendLine(it) }
            }

            val full = sb.toString()
            if (full.length <= MAX_CLIPBOARD_CHARS) {
                full
            } else {
                full.take(MAX_CLIPBOARD_CHARS - 32) + "\n...[已按 25,000 字符上限安全截断]"
            }
        }
    }

    /**
     * 将完整崩溃报告 + 全部运行日志（最新 200 条）导出为 `TT66YY_log_yyyyMMdd_HHmmss.txt`
     * 至 `Download/TT66YY/logs/` 目录。
     */
    suspend fun exportLogToDownloads(context: Context): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val ctx = context.applicationContext
            val fullText = synchronized(lock) {
                val crashFile = getCrashFile(ctx)
                val entries = loadCappedRuntimeEntriesLocked(ctx)
                buildString {
                    appendLine("=== TT66YY 完整崩溃与运行日志导出 ===")
                    appendLine("Export Time: ${formatTimestamp(System.currentTimeMillis())}")
                    appendLine("App Version: ${BuildConfig.VERSION_NAME} (versionCode=${BuildConfig.VERSION_CODE})")
                    appendLine("Device:      ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Android:     ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                    appendLine()
                    appendLine("========== LAST CRASH REPORT ==========")
                    if (crashFile.exists() && crashFile.length() > 0L) {
                        appendLine(runCatching { crashFile.readText(Charsets.UTF_8) }.getOrDefault("").trim())
                    } else {
                        appendLine("(暂无崩溃记录)")
                    }
                    appendLine()
                    appendLine("========== RUNTIME LOG (${entries.size}/$MAX_RUNTIME_LOG_ENTRIES，最新在前) ==========")
                    if (entries.isEmpty()) {
                        appendLine("(暂无运行日志)")
                    } else {
                        entries.asReversed().forEach { appendLine(it) }
                    }
                }
            }

            val fileStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "TT66YY_log_$fileStamp.txt"
            val relativeDir = "Download/TT66YY/logs"
            val bytes = fullText.toByteArray(Charsets.UTF_8)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TT66YY/logs")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = ctx.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建 MediaStore 导出文件")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: error("无法打开导出输出流")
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
                    "TT66YY/logs",
                )
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, fileName)
                outFile.writeBytes(bytes)
                "$relativeDir/$fileName"
            }
        }
    }

    fun clearLogs() {
        val ctx = appContext ?: return
        synchronized(lock) {
            runCatching { getCrashFile(ctx).delete() }
            runCatching { getRuntimeFile(ctx).delete() }
        }
        _logRevision.value = _logRevision.value + 1L
    }

    private fun writeCrashReportSync(context: Context, thread: Thread, throwable: Throwable) {
        synchronized(lock) {
            val crashFile = getCrashFile(context)
            crashFile.parentFile?.mkdirs()
            val nowText = formatTimestamp(System.currentTimeMillis())
            val content = buildString {
                appendLine("Time: $nowText")
                appendLine("App: ${BuildConfig.VERSION_NAME} (versionCode=${BuildConfig.VERSION_CODE})")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                appendLine("Thread: ${thread.name}")
                appendLine("Exception: ${throwable.javaClass.name}: ${throwable.message.orEmpty()}")
                appendLine("--- StackTrace ---")
                appendLine(throwable.stackTraceToString())
            }
            crashFile.writeText(content, Charsets.UTF_8)
        }
    }

    private fun appendRuntimeLog(level: String, tag: String, message: String, throwable: Throwable?) {
        val ctx = appContext ?: return
        synchronized(lock) {
            runCatching {
                val file = getRuntimeFile(ctx)
                file.parentFile?.mkdirs()
                val time = formatShortTimestamp(System.currentTimeMillis())
                val singleLineMsg = message.replace('\r', ' ').replace('\n', ' ').trim()
                val errSuffix = if (throwable != null) {
                    val cause = "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty().replace('\n', ' ').trim()}"
                    " | $cause"
                } else {
                    ""
                }
                val newLine = "$time [$level/$tag] $singleLineMsg$errSuffix"

                val existing = if (file.exists()) {
                    runCatching { file.readLines(Charsets.UTF_8).filter { it.isNotBlank() } }
                        .getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                val updated = (existing + newLine).takeLast(MAX_RUNTIME_LOG_ENTRIES)
                file.writeText(updated.joinToString("\n") + "\n", Charsets.UTF_8)
            }
        }
        _logRevision.value = _logRevision.value + 1L
    }

    private fun loadCappedRuntimeEntriesLocked(context: Context): List<String> {
        val file = getRuntimeFile(context)
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readLines(Charsets.UTF_8).filter { it.isNotBlank() } }
            .getOrDefault(emptyList())
        if (raw.size <= MAX_RUNTIME_LOG_ENTRIES) return raw
        val capped = raw.takeLast(MAX_RUNTIME_LOG_ENTRIES)
        runCatching { file.writeText(capped.joinToString("\n") + "\n", Charsets.UTF_8) }
        return capped
    }

    private fun getLogsDir(context: Context): File = File(context.filesDir, LOGS_DIR_NAME)

    private fun getCrashFile(context: Context): File = File(getLogsDir(context), CRASH_FILE_NAME)

    private fun getRuntimeFile(context: Context): File = File(getLogsDir(context), RUNTIME_FILE_NAME)

    private fun formatTimestamp(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    private fun formatShortTimestamp(ms: Long): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(ms))
}
