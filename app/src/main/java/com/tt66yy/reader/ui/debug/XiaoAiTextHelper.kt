package com.tt66yy.reader.ui.debug

import android.app.Activity
import android.app.ActivityOptions
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.textclassifier.TextClassification
import android.view.textclassifier.TextClassificationManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.tt66yy.reader.data.local.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 小米澎湃 OS「问小爱」三通道唤起、诊断日志埋点与透明前景图标提取工具。
 */
internal object XiaoAiTextHelper {

    private const val TAG = "XiaoAi"
    private const val MIN_ICON_SIZE_PX = 54
    private const val ADAPTIVE_RAW_SIZE_PX = 128

    private val XIAOAI_PACKAGES = listOf(
        "com.miui.voiceassist",
        "com.xiaomi.aicr",
        "com.miui.contentextension",
    )

    private val XIAOAI_PACKAGE_SET = XIAOAI_PACKAGES.toSet()

    private data class ProbeSnapshot(
        val classifierTitles: List<String>,
        val matchedAction: RemoteAction?,
        val processTextEntries: List<String>,
        val matchedProcessText: ResolveInfo?,
        val matchedSend: ResolveInfo?,
        val probeErrors: List<String>,
    )

    /**
     * 按优先级匹配支持 ACTION_PROCESS_TEXT 的「问小爱」Activity（使用 PackageManager.MATCH_ALL）：
     * 1. 包名属于小米小爱/识屏包且 label 含「问小爱」/「小爱」/「XiaoAi」；
     * 2. 任意 label 含「问小爱」/「小爱」/「XiaoAi」的项；
     * 3. 包名属于小米小爱/识屏包的首个项。
     */
    fun resolveXiaoAiActivity(context: Context): ResolveInfo? = runCatching {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
        val activities = queryActivitiesMatchAll(pm, intent)
        selectPreferredXiaoAiResolveInfo(pm, activities)
    }.getOrNull()

    /**
     * 动态提取系统原装「问小爱」彩色图标并彻底去除白色底框，返回透明底的 ImageBitmap。
     * 读取失败或非小米机型时安全返回 null，由 UI 层回退至内置矢量图标。
     */
    fun loadXiaoAiIconBitmap(
        context: Context,
        sizePx: Int,
    ): ImageBitmap? = runCatching {
        val pm = context.packageManager
        val renderSize = sizePx.coerceAtLeast(MIN_ICON_SIZE_PX)
        val drawable = resolveXiaoAiIconDrawable(context, pm) ?: return@runCatching null
        val processedBitmap = extractTransparentIconBitmap(drawable, renderSize)
            ?: return@runCatching null
        processedBitmap.asImageBitmap()
    }.getOrNull()

    /**
     * 三通道依次尝试拉起「问小爱」：
     * 1. TextClassificationManager（对齐系统原生划词菜单注入机制，支持澎湃 OS 超级小爱半屏浮窗）；
     * 2. 全量扫描 ACTION_PROCESS_TEXT（PackageManager.MATCH_ALL）；
     * 3. 定向 ACTION_SEND（text/plain）兜底。
     * 无论是否命中，均自动写入诊断日志到 AppLogger("XiaoAi") 便于导出排查。
     */
    suspend fun launchXiaoAi(
        context: Context,
        selectedText: String,
    ): Boolean {
        val trimmed = selectedText.trim()
        if (trimmed.isEmpty()) return false

        val snapshot = withContext(Dispatchers.IO) {
            probeAllChannels(context, trimmed)
        }

        val classifierSummary = if (snapshot.classifierTitles.isEmpty()) {
            "(空)"
        } else {
            snapshot.classifierTitles.joinToString(", ")
        }
        val processTextSummary = if (snapshot.processTextEntries.isEmpty()) {
            "(空)"
        } else {
            snapshot.processTextEntries.joinToString("; ")
        }
        AppLogger.i(
            TAG,
            "扫描完成 | TextClassifier=[$classifierSummary] | PROCESS_TEXT(${snapshot.processTextEntries.size})=[$processTextSummary]",
        )

        val launchErrors = snapshot.probeErrors.toMutableList()

        // 通道 1：TextClassificationManager RemoteAction
        val matchedAction = snapshot.matchedAction
        if (matchedAction != null) {
            val actionTitle = matchedAction.title?.toString().orEmpty()
            val launched = withContext(Dispatchers.Main) {
                runCatching {
                    sendRemoteActionIntent(context, matchedAction.actionIntent)
                    true
                }.onFailure { err ->
                    launchErrors += "Ch1(TextClassifier/$actionTitle): ${err.javaClass.simpleName}: ${err.message}"
                }.getOrDefault(false)
            }
            if (launched) {
                AppLogger.i(TAG, "通道1命中并唤起: TextClassifier($actionTitle)")
                return true
            }
        }

        // 通道 2：ACTION_PROCESS_TEXT (MATCH_ALL)
        val processTextInfo = snapshot.matchedProcessText
        val processActivity = processTextInfo?.activityInfo
        if (processActivity != null) {
            val componentLabel = "${processActivity.packageName}/${processActivity.name}"
            val launched = withContext(Dispatchers.Main) {
                runCatching {
                    val intent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
                        type = "text/plain"
                        component = ComponentName(processActivity.packageName, processActivity.name)
                        putExtra(Intent.EXTRA_PROCESS_TEXT, trimmed)
                        putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                        if (context !is Activity) {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    context.startActivity(intent)
                    true
                }.onFailure { err ->
                    launchErrors += "Ch2(PROCESS_TEXT/$componentLabel): ${err.javaClass.simpleName}: ${err.message}"
                }.getOrDefault(false)
            }
            if (launched) {
                AppLogger.i(TAG, "通道2命中并唤起: PROCESS_TEXT($componentLabel)")
                return true
            }
        }

        // 通道 3：定向 ACTION_SEND (text/plain) 兜底
        val sendInfo = snapshot.matchedSend
        val sendActivity = sendInfo?.activityInfo
        if (sendActivity != null) {
            val componentLabel = "${sendActivity.packageName}/${sendActivity.name}"
            val launched = withContext(Dispatchers.Main) {
                runCatching {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        component = ComponentName(sendActivity.packageName, sendActivity.name)
                        putExtra(Intent.EXTRA_TEXT, trimmed)
                        if (context !is Activity) {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    context.startActivity(intent)
                    true
                }.onFailure { err ->
                    launchErrors += "Ch3(SEND/$componentLabel): ${err.javaClass.simpleName}: ${err.message}"
                }.getOrDefault(false)
            }
            if (launched) {
                AppLogger.i(TAG, "通道3命中并唤起: ACTION_SEND($componentLabel)")
                return true
            }
        }

        val errReason = if (launchErrors.isEmpty()) {
            "三通道均未匹配到任何小爱组件"
        } else {
            launchErrors.joinToString(" | ")
        }
        AppLogger.e(TAG, "唤起问小爱失败: $errReason")
        return false
    }

    private fun probeAllChannels(
        context: Context,
        selectedText: String,
    ): ProbeSnapshot {
        val pm = context.packageManager
        val errors = mutableListOf<String>()

        // 通道 1 探测：TextClassificationManager
        var classifierTitles: List<String> = emptyList()
        var matchedAction: RemoteAction? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                val manager = context.getSystemService(TextClassificationManager::class.java)
                val classifier = manager?.textClassifier
                if (classifier != null) {
                    val request = TextClassification.Request.Builder(
                        selectedText,
                        0,
                        selectedText.length,
                    ).build()
                    val classification = classifier.classifyText(request)
                    val actions = classification.actions
                    classifierTitles = actions.map { action ->
                        action.title?.toString().orEmpty().ifBlank { "(无标题)" }
                    }
                    matchedAction = actions.firstOrNull { action ->
                        isExactAskXiaoAiLabel(action.title?.toString().orEmpty())
                    } ?: actions.firstOrNull { action ->
                        matchesXiaoAiKeyword(action.title?.toString().orEmpty())
                    }
                } else {
                    errors += "TextClassifier不可用"
                }
            }.onFailure { err ->
                errors += "TextClassifier探测异常: ${err.javaClass.simpleName}: ${err.message}"
            }
        }

        // 通道 2 探测：ACTION_PROCESS_TEXT (MATCH_ALL)
        var processTextEntries: List<String> = emptyList()
        var matchedProcessText: ResolveInfo? = null
        runCatching {
            val intent = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
            val activities = queryActivitiesMatchAll(pm, intent)
            processTextEntries = activities.map { info ->
                val pkg = info.activityInfo?.packageName.orEmpty()
                val cls = info.activityInfo?.name.orEmpty()
                val label = safeLoadLabel(pm, info)
                "$pkg/$cls ($label)"
            }
            matchedProcessText = selectPreferredXiaoAiResolveInfo(pm, activities)
        }.onFailure { err ->
            errors += "PROCESS_TEXT探测异常: ${err.javaClass.simpleName}: ${err.message}"
        }

        // 通道 3 探测：ACTION_SEND (text/plain, MATCH_ALL)
        var matchedSend: ResolveInfo? = null
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
            val activities = queryActivitiesMatchAll(pm, intent)
            matchedSend = selectPreferredXiaoAiResolveInfo(pm, activities)
        }.onFailure { err ->
            errors += "ACTION_SEND探测异常: ${err.javaClass.simpleName}: ${err.message}"
        }

        return ProbeSnapshot(
            classifierTitles = classifierTitles,
            matchedAction = matchedAction,
            processTextEntries = processTextEntries,
            matchedProcessText = matchedProcessText,
            matchedSend = matchedSend,
            probeErrors = errors,
        )
    }

    private fun selectPreferredXiaoAiResolveInfo(
        pm: PackageManager,
        activities: List<ResolveInfo>,
    ): ResolveInfo? {
        if (activities.isEmpty()) return null

        fun ResolveInfo.isXiaoAiPackage(): Boolean =
            activityInfo?.packageName in XIAOAI_PACKAGE_SET

        fun ResolveInfo.hasXiaoAiLabel(): Boolean =
            matchesXiaoAiKeyword(safeLoadLabel(pm, this))

        return activities.firstOrNull { it.isXiaoAiPackage() && it.hasXiaoAiLabel() }
            ?: activities.firstOrNull { it.hasXiaoAiLabel() }
            ?: XIAOAI_PACKAGES.firstNotNullOfOrNull { targetPkg ->
                activities.firstOrNull { it.activityInfo?.packageName == targetPkg }
            }
    }

    private fun isExactAskXiaoAiLabel(label: String): Boolean {
        return label.contains("问小爱") || label.contains("問小愛")
    }

    private fun matchesXiaoAiKeyword(label: String): Boolean {
        if (label.isBlank()) return false
        return label.contains("问小爱") ||
            label.contains("問小愛") ||
            label.contains("小爱") ||
            label.contains("小愛") ||
            label.contains("xiaoai", ignoreCase = true)
    }

    private fun safeLoadLabel(pm: PackageManager, info: ResolveInfo): String {
        return runCatching { info.loadLabel(pm)?.toString().orEmpty() }.getOrDefault("")
    }

    @Suppress("DEPRECATION")
    private fun sendRemoteActionIntent(
        context: Context,
        pendingIntent: PendingIntent,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val options = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                )
                .toBundle()
            pendingIntent.send(context, 0, null, null, null, null, options)
        } else {
            pendingIntent.send()
        }
    }

    @Suppress("DEPRECATION")
    private fun queryActivitiesMatchAll(
        pm: PackageManager,
        intent: Intent,
    ): List<ResolveInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
            )
        } else {
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }
    }

    private fun resolveXiaoAiIconDrawable(
        context: Context,
        pm: PackageManager,
    ): Drawable? {
        resolveXiaoAiActivity(context)?.let { info ->
            runCatching { info.loadIcon(pm) }.getOrNull()?.let { return it }
        }
        val sendMatched = runCatching {
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
            selectPreferredXiaoAiResolveInfo(pm, queryActivitiesMatchAll(pm, intent))
        }.getOrNull()
        sendMatched?.let { info ->
            runCatching { info.loadIcon(pm) }.getOrNull()?.let { return it }
        }
        for (pkg in XIAOAI_PACKAGES) {
            runCatching { pm.getApplicationIcon(pkg) }.getOrNull()?.let { return it }
        }
        return null
    }

    /**
     * 提取透明前景并裁剪自适应图标外圈留白；
     * 若遇到带纯白背景的非自适应图标，执行边缘泛洪去白底，确保在浅紫/深紫胶囊上零白框。
     */
    private fun extractTransparentIconBitmap(
        drawable: Drawable,
        targetSizePx: Int,
    ): Bitmap? {
        val rawSize = max(ADAPTIVE_RAW_SIZE_PX, targetSizePx)
        val rawBitmap = Bitmap.createBitmap(rawSize, rawSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(rawBitmap)

        val targetDrawable = if (drawable is AdaptiveIconDrawable) {
            drawable.foreground ?: drawable
        } else {
            drawable
        }

        val oldBounds = Rect(targetDrawable.bounds)
        targetDrawable.setBounds(0, 0, rawSize, rawSize)
        targetDrawable.draw(canvas)
        targetDrawable.bounds = oldBounds

        stripWhiteBackgroundIfNeeded(rawBitmap)

        val bounds = findOpaqueContentBounds(rawBitmap) ?: run {
            rawBitmap.recycle()
            return null
        }

        val contentWidth = bounds.width().coerceAtLeast(1)
        val contentHeight = bounds.height().coerceAtLeast(1)
        val maxDim = max(contentWidth, contentHeight)
        val scale = targetSizePx.toFloat() / maxDim.toFloat()
        val dstWidth = (contentWidth * scale).roundToInt().coerceIn(1, targetSizePx)
        val dstHeight = (contentHeight * scale).roundToInt().coerceIn(1, targetSizePx)
        val dstLeft = (targetSizePx - dstWidth) / 2
        val dstTop = (targetSizePx - dstHeight) / 2

        val output = Bitmap.createBitmap(targetSizePx, targetSizePx, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val dstRect = Rect(dstLeft, dstTop, dstLeft + dstWidth, dstTop + dstHeight)
        outCanvas.drawBitmap(rawBitmap, bounds, dstRect, paint)
        rawBitmap.recycle()
        return output
    }

    private fun stripWhiteBackgroundIfNeeded(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 2 || h <= 2) return

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val corners = intArrayOf(
            pixels[0],
            pixels[w - 1],
            pixels[(h - 1) * w],
            pixels[h * w - 1],
        )
        if (!corners.all { isOpaquePureWhite(it) }) {
            return
        }

        val visited = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var head = 0
        var tail = 0

        fun tryEnqueue(x: Int, y: Int) {
            val idx = y * w + x
            if (visited[idx]) return
            if (isNearWhiteBackground(pixels[idx])) {
                visited[idx] = true
                queue[tail++] = idx
            }
        }

        for (x in 0 until w) {
            tryEnqueue(x, 0)
            tryEnqueue(x, h - 1)
        }
        for (y in 1 until h - 1) {
            tryEnqueue(0, y)
            tryEnqueue(w - 1, y)
        }

        while (head < tail) {
            val idx = queue[head++]
            pixels[idx] = Color.TRANSPARENT
            val x = idx % w
            val y = idx / w
            if (x > 0) tryEnqueue(x - 1, y)
            if (x + 1 < w) tryEnqueue(x + 1, y)
            if (y > 0) tryEnqueue(x, y - 1)
            if (y + 1 < h) tryEnqueue(x, y + 1)
        }

        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun isOpaquePureWhite(color: Int): Boolean {
        return Color.alpha(color) > 240 &&
            Color.red(color) > 240 &&
            Color.green(color) > 240 &&
            Color.blue(color) > 240
    }

    private fun isNearWhiteBackground(color: Int): Boolean {
        val a = Color.alpha(color)
        if (a <= 16) return true
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val maxRgb = max(r, max(g, b))
        val minRgb = min(r, min(g, b))
        return r >= 232 && g >= 232 && b >= 232 && (maxRgb - minRgb) <= 18
    }

    private fun findOpaqueContentBounds(bitmap: Bitmap): Rect? {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1

        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                if (Color.alpha(pixels[rowOffset + x]) > 16) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        if (maxX < minX || maxY < minY) return null
        return Rect(minX, minY, maxX + 1, maxY + 1)
    }
}
