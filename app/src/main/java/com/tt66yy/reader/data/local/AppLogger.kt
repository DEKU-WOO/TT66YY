package com.tt66yy.reader.data.local

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.tt66yy.reader.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogSummaryState(
    val runtimeLineCount: Int = 0,
    val lastCrashTimeText: String? = null,
    val crashPreviewLines: List<String> = emptyList(),
    val hasCrashReport: Boolean = false,
)

/**
 * 全局崩溃捕获与轻量运行日志管理器：
 * - 在 `TT66YYApplication.onCreate()` 最早期注册 `Thread.setDefaultUncaughtExceptionHandler`（串联系统原有处理器）；
 * - 崩溃时同步将设备信息、App 版本号、时间及完整堆栈写入 `filesDir/logs/last_crash.txt`；
 * - 线程安全环形运行日志写入 `filesDir/logs/runtime.log`（上限 200 KB，超出自动截断保留最新部分）；
 * - 提供剪贴板安全截取（<= 25,000 字符防 TransactionTooLargeException）及导出 TXT 到 `Download/TT66YY/logs/`。
 */
object AppLogger {
    private const val LOGS_DIR_NAME = "logs"
    private const val CRASH_FILE_NAME = "last_crash.txt"
    private const val RUNTIME_FILE_NAME = "runtime.log"
    private const val MAX_RUNTIME_LOG_BYTES = 200L * 1024L
    private const val TRIM_TARGET_BYTES = 140 * 1024
    private const val MAX_CLIPBOARD_CHARS = 25_000
    private const val MAX_CLIPBOARD_RUNTIME_LINES = 120

    private val lock = Any()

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

    fun readSummary(): LogSummaryState {
        val ctx = appContext ?: return LogSummaryState()
        return synchronized(lock) {
            val crashFile = getCrashFile(ctx)
            val runtimeFile = getRuntimeFile(ctx)

            val runtimeLines = if (runtimeFile.exists()) {
                runCatching { runtimeFile.readLines(Charsets.UTF_8).count { it.isNotBlank() } }.getOrDefault(0)
            } else {
                0
            }

            if (crashFile.exists() && crashFile.length() > 0L) {
                val lines = runCatching { crashFile.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
                val timeLine = lines.firstOrNull { it.startsWith("Time:") }
                    ?.removePrefix("Time:")
                    ?.trim()
                    ?.ifBlank { null }
                    ?: formatTimestamp(crashFile.lastModified())
                val preview = lines.filter { it.isNotBlank() }.take(6)
                LogSummaryState(
                    runtimeLineCount = runtimeLines,
                    lastCrashTimeText = timeLine,
                    crashPreviewLines = preview,
                    hasCrashReport = true,
                )
            } else {
                LogSummaryState(
                    runtimeLineCount = runtimeLines,
                    lastCrashTimeText = null,
                    crashPreviewLines = emptyList(),
                    hasCrashReport = false,
                )
            }
        }
    }

    /**
     * 构造适合写入系统剪贴板的日志文本：
     * - 优先拼接完整「最近一次崩溃报告（last_crash.txt）」；
     * - 随后附上最新 120 行运行日志；
     * - 总字符数严格控制在 25,000 字符以内，防止触发 TransactionTooLargeException。
     */
    fun buildClipboardLogText(): String {
        val ctx = appContext ?: return "日志未初始化"
        return synchronized(lock) {
            val crashFile = getCrashFile(ctx)
            val runtimeFile = getRuntimeFile(ctx)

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

            sb.appendLine("----- 最新运行日志 (最近 $MAX_CLIPBOARD_RUNTIME_LINES 行) -----")
            if (runtimeFile.exists() && runtimeFile.length() > 0L) {
                val recentLines = runCatching {
                    runtimeFile.readLines(Charsets.UTF_8).takeLast(MAX_CLIPBOARD_RUNTIME_LINES)
                }.getOrDefault(emptyList())
                if (recentLines.isEmpty()) {
                    sb.appendLine("暂无运行日志")
                } else {
                    recentLines.forEach { sb.appendLine(it) }
                }
            } else {
                sb.appendLine("暂无运行日志")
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
     * 将完整崩溃报告 + 全部运行日志导出为 `TT66YY_log_yyyyMMdd_HHmmss.txt`
     * 至 `Download/TT66YY/logs/` 目录。
     */
    suspend fun exportLogToDownloads(context: Context): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val ctx = context.applicationContext
            val fullText = synchronized(lock) {
                val crashFile = getCrashFile(ctx)
                val runtimeFile = getRuntimeFile(ctx)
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
                    appendLine("========== RUNTIME LOG ==========")
                    if (runtimeFile.exists() && runtimeFile.length() > 0L) {
                        appendLine(runCatching { runtimeFile.readText(Charsets.UTF_8) }.getOrDefault("").trim())
                    } else {
                        appendLine("(暂无运行日志)")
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
                val time = formatTimestamp(System.currentTimeMillis())
                val singleLineMsg = message.replace('\r', ' ').replace('\n', ' ').trim()
                val entry = buildString {
                    append("$time [$level/$tag] $singleLineMsg\n")
                    if (throwable != null) {
                        val stack = throwable.stackTraceToString()
                            .lines()
                            .take(10)
                            .joinToString("\n") { "    $it" }
                        append(stack).append('\n')
                    }
                }
                file.appendText(entry, Charsets.UTF_8)

                // 超出 200 KB 时截断保留最新约 140 KB，防止日志文件无限增长
                if (file.length() > MAX_RUNTIME_LOG_BYTES) {
                    val allBytes = file.readBytes()
                    if (allBytes.size > TRIM_TARGET_BYTES) {
                        var startIdx = allBytes.size - TRIM_TARGET_BYTES
                        while (startIdx < allBytes.size && allBytes[startIdx] != '\n'.code.toByte()) {
                            startIdx++
                        }
                        val trimmed = if (startIdx + 1 < allBytes.size) {
                            allBytes.copyOfRange(startIdx + 1, allBytes.size)
                        } else {
                            allBytes.copyOfRange(allBytes.size - TRIM_TARGET_BYTES, allBytes.size)
                        }
                        file.writeBytes(trimmed)
                    }
                }
            }
        }
    }

    private fun getLogsDir(context: Context): File = File(context.filesDir, LOGS_DIR_NAME)

    private fun getCrashFile(context: Context): File = File(getLogsDir(context), CRASH_FILE_NAME)

    private fun getRuntimeFile(context: Context): File = File(getLogsDir(context), RUNTIME_FILE_NAME)

    private fun formatTimestamp(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))
}
