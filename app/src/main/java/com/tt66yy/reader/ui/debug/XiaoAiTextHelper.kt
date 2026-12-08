package com.tt66yy.reader.ui.debug

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/**
 * 小米「问小爱」划词组件定向匹配、原生彩色图标读取与半屏浮窗唤起工具。
 */
internal object XiaoAiTextHelper {

    private const val XIAOAI_PACKAGE = "com.miui.voiceassist"
    private const val MIN_ICON_SIZE_PX = 54

    /**
     * 按优先级精准匹配系统内支持 ACTION_PROCESS_TEXT 的「问小爱」Activity：
     * 1. 包名 == com.miui.voiceassist 且 label 包含「问小爱」或「小爱」；
     * 2. 包名 == com.miui.voiceassist 的首个 ACTION_PROCESS_TEXT Activity；
     * 3. 任意 label 包含「问小爱」或「小爱」的 ACTION_PROCESS_TEXT Activity。
     */
    fun resolveXiaoAiActivity(context: Context): ResolveInfo? = runCatching {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
        val activities = queryProcessTextActivities(pm, intent)
        if (activities.isEmpty()) return@runCatching null

        fun ResolveInfo.matchesXiaoAiLabel(): Boolean {
            val label = runCatching { loadLabel(pm)?.toString().orEmpty() }.getOrDefault("")
            return label.contains("问小爱") ||
                label.contains("小爱") ||
                label.contains("問小愛") ||
                label.contains("小愛")
        }

        activities.firstOrNull {
            it.activityInfo?.packageName == XIAOAI_PACKAGE && it.matchesXiaoAiLabel()
        } ?: activities.firstOrNull {
            it.activityInfo?.packageName == XIAOAI_PACKAGE
        } ?: activities.firstOrNull {
            it.matchesXiaoAiLabel()
        }
    }.getOrNull()

    /**
     * 动态提取系统原装「问小爱」彩色图标并转为高分屏清晰的 ImageBitmap。
     * 读取失败或非小米机型时安全返回 null，由 UI 层回退至内置矢量图标。
     */
    fun loadXiaoAiIconBitmap(
        context: Context,
        sizePx: Int,
    ): ImageBitmap? = runCatching {
        val pm = context.packageManager
        val renderSize = sizePx.coerceAtLeast(MIN_ICON_SIZE_PX)
        val drawable = resolveXiaoAiActivity(context)?.let { info ->
            runCatching { info.loadIcon(pm) }.getOrNull()
        } ?: runCatching {
            pm.getApplicationIcon(XIAOAI_PACKAGE)
        }.getOrNull() ?: return@runCatching null

        drawable.toBitmap(width = renderSize, height = renderSize).asImageBitmap()
    }.getOrNull()

    /**
     * 显式拉起小米「问小爱」原生半屏划词浮窗。
     * 未找到组件或启动受限时安全捕获异常并返回 false，绝不崩溃。
     */
    fun launchXiaoAi(
        context: Context,
        selectedText: String,
    ): Boolean {
        if (selectedText.isBlank()) return false
        val resolveInfo = resolveXiaoAiActivity(context) ?: return false
        val activityInfo = resolveInfo.activityInfo ?: return false
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            type = "text/plain"
            component = ComponentName(activityInfo.packageName, activityInfo.name)
            putExtra(Intent.EXTRA_PROCESS_TEXT, selectedText)
            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun queryProcessTextActivities(
        pm: PackageManager,
        intent: Intent,
    ): List<ResolveInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            pm.queryIntentActivities(intent, 0)
        }
    }
}
