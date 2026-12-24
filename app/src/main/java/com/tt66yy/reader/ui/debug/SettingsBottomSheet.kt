package com.tt66yy.reader.ui.debug

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tt66yy.reader.BuildConfig
import com.tt66yy.reader.data.local.CachePolicyConfig
import com.tt66yy.reader.data.local.WebDavConfig
import com.tt66yy.reader.data.network.PersistentCookieJar
import com.tt66yy.reader.data.update.UpdateMirrorOption
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 红线精准限高设置底部弹窗：
 * - 最大高度严格限制为 `maxSheetHeightDp`（屏幕可用高度 - 顶部控制区底边），确保最高仅盖住版块标签行，绝不遮挡上方调试控制区；
 * - 内层 `verticalScroll` + 外层悬浮卡片 `imePadding`，每个 `OutlinedTextField` 绑定 `BringIntoViewRequester` 确保软键盘不遮挡；
 * - 清晰四段结构：
 *   1. 草榴登录信息（内置网页登录 + Cookie 粘贴登录）；
 *   2. WebDAV 信息（网址/用户名/密码/指定文件夹 + 专属测试连接按钮）；
 *   3. 缓存明细仪表盘 + 留新清旧配置条 + 并排双清理按钮；
 *   4. 运行与崩溃日志。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    state: SettingsSheetUiState,
    maxSheetHeightDp: Dp,
    onDismiss: () -> Unit,
    onImportCookieLogin: (rawCookie: String, customUserAgent: String) -> Unit,
    onOpenWebViewLogin: () -> Unit,
    onLogout: () -> Unit,
    onTestWebDav: (WebDavConfig) -> Unit,
    onSelectRetentionDays: (Int) -> Unit,
    onSelectImageCacheMaxMb: (Int) -> Unit,
    onCleanExpiredOnly: () -> Unit,
    onClearAllCache: () -> Unit,
    onCopyLogs: () -> Unit,
    onExportLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onCheckUpdate: () -> Unit,
    onSetAutoCheckUpdate: (Boolean) -> Unit,
    onSetUseMirror: (Boolean) -> Unit,
    onSetSelectedMirror: (UpdateMirrorOption) -> Unit,
    onSetCustomMirrorPrefix: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scrollState = rememberScrollState()

    // 阻断触底后的向上过冲与向上 Fling 透传给外层 ModalBottomSheet，彻底消除底部上划高频弹动；
    // 保持顶部（scrollState.value == 0）向下拖动关闭弹窗（available.y > 0f）不受影响。
    val bottomOverscrollBlocker = remember(scrollState) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                return if (scrollState.value >= scrollState.maxValue && available.y < 0f) {
                    Offset(0f, available.y)
                } else {
                    Offset.Zero
                }
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                return if (scrollState.value >= scrollState.maxValue && available.y < 0f) {
                    Velocity(0f, available.y)
                } else {
                    Velocity.Zero
                }
            }
        }
    }

    // 第一段：草榴 Cookie 登录输入状态
    var rawCookieInput by remember { mutableStateOf("") }
    var customUaInput by remember { mutableStateOf(state.customUserAgent) }
    var showClearAllCacheConfirm by remember { mutableStateOf(false) }
    var showCurrentVersionDialog by remember { mutableStateOf(false) }
    var showMirrorPickerDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.customUserAgent) {
        if (customUaInput.isBlank() && state.customUserAgent.isNotBlank()) {
            customUaInput = state.customUserAgent
        }
    }

    // 第二段：WebDAV 输入状态（随 DataStore 首次同步）
    var davUrl by remember { mutableStateOf(state.webDavConfig.url) }
    var davUser by remember { mutableStateOf(state.webDavConfig.username) }
    var davPass by remember { mutableStateOf(state.webDavConfig.password) }
    var davFolder by remember { mutableStateOf(state.webDavConfig.folder) }

    LaunchedEffect(state.webDavConfig) {
        if (davUrl.isBlank() && state.webDavConfig.url.isNotBlank()) davUrl = state.webDavConfig.url
        if (davUser.isBlank() && state.webDavConfig.username.isNotBlank()) davUser = state.webDavConfig.username
        if (davPass.isBlank() && state.webDavConfig.password.isNotBlank()) davPass = state.webDavConfig.password
        if (davFolder == WebDavConfig.DEFAULT_FOLDER && state.webDavConfig.folder.isNotBlank()) {
            davFolder = state.webDavConfig.folder
        }
    }

    FloatingModalBottomSheet(
        onDismissRequest = onDismiss,
        maxSheetHeightDp = maxSheetHeightDp,
        sheetState = sheetState,
        overscrollBlocker = bottomOverscrollBlocker,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ==================== 第一段：草榴登录信息 ====================
            SectionHeader(title = "1. 草榴登录信息（解锁真实单版块搜索）")

            if (state.authSession.isLoggedIn || state.isVerifyingLogin || state.loginVerified != null) {
                val activeKeys = PersistentCookieJar.prioritizeDisplayCookieNames(
                    state.authSession.activeCookieNames,
                    maxCount = 5,
                )
                val statusLabel = when {
                    state.isVerifyingLogin -> "正在向服务端核验登录态…"
                    state.loginVerified == true && !state.verifiedStatusText.isNullOrBlank() -> state.verifiedStatusText
                    state.loginVerified == false -> "凭证校验未通过（站点识别为未登录）"
                    activeKeys.isNotEmpty() -> "已存 Cookie (${activeKeys.joinToString(", ")})"
                    state.authSession.username.isNotBlank() -> "已存会话：${state.authSession.username}"
                    else -> "已存 Cookie 会话"
                }
                val bannerContainerColor = if (state.loginVerified == false) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                }
                val bannerContentColor = if (state.loginVerified == false) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = bannerContainerColor,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = bannerContentColor,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.authSession.isLoggedIn) {
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = onLogout,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Text("退出登录", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            // 内置同源 WebView 网页登录（自动同步 Cookie 且强制同 UA，免手动抓 Cookie）
            Button(
                onClick = onOpenWebViewLogin,
                enabled = !state.isLoggingIn && !state.isVerifyingLogin,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("内置网页登录（免手动抓 Cookie）")
            }

            if (!state.loginFeedback.isNullOrBlank()) {
                Text(
                    text = state.loginFeedback,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            // Cookie 快捷粘贴登录 + 可选自定义 User-Agent（确保与 winduser 来源浏览器一致）
            FocusBringIntoViewTextField(
                value = rawCookieInput,
                onValueChange = { rawCookieInput = it },
                label = "Cookie 粘贴登录（从浏览器复制整串 Cookie）",
                singleLine = false,
                imeAction = ImeAction.Next,
            )
            FocusBringIntoViewTextField(
                value = customUaInput,
                onValueChange = { customUaInput = it },
                label = "浏览器 User-Agent（可选，默认 Edge 138）",
                singleLine = true,
                imeAction = ImeAction.Done,
            )
            OutlinedButton(
                onClick = { onImportCookieLogin(rawCookieInput, customUaInput) },
                enabled = !state.isLoggingIn && !state.isVerifyingLogin && rawCookieInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.isLoggingIn) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("保存中…")
                } else {
                    Text("保存 Cookie 登录")
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // ==================== 第二段：WebDAV 信息 ====================
            SectionHeader(title = "2. WebDAV 信息（种子自动归档）")

            FocusBringIntoViewTextField(
                value = davUrl,
                onValueChange = { davUrl = it },
                label = "网址（例如 http://192.168.1.10:5005）",
                singleLine = true,
                imeAction = ImeAction.Next,
            )
            FocusBringIntoViewTextField(
                value = davUser,
                onValueChange = { davUser = it },
                label = "用户名",
                singleLine = true,
                imeAction = ImeAction.Next,
            )
            FocusBringIntoViewTextField(
                value = davPass,
                onValueChange = { davPass = it },
                label = "密码",
                singleLine = true,
                isPassword = true,
                imeAction = ImeAction.Next,
            )
            FocusBringIntoViewTextField(
                value = davFolder,
                onValueChange = { davFolder = it },
                label = "指定文件夹（默认 /TT66YY）",
                singleLine = true,
                imeAction = ImeAction.Done,
            )

            OutlinedButton(
                onClick = {
                    onTestWebDav(
                        WebDavConfig(
                            url = davUrl.trim(),
                            username = davUser.trim(),
                            password = davPass,
                            folder = davFolder.trim().ifBlank { WebDavConfig.DEFAULT_FOLDER },
                        ),
                    )
                },
                enabled = !state.isTestingWebDav,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.isTestingWebDav) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("测试连接中…")
                } else {
                    Text("测试连接（自动保存配置）")
                }
            }

            if (!state.webDavFeedback.isNullOrBlank()) {
                Text(
                    text = state.webDavFeedback,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (state.webDavFeedback.startsWith("连接成功")) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // ==================== 第三段：缓存明细与留新清旧 ====================
            SectionHeader(title = "3. 缓存明细与「留新清旧」管理")

            val stats = state.cacheStats
            val totalMb = stats.totalSizeBytes / (1024.0 * 1024.0)
            val dbMb = stats.dbSizeBytes / (1024.0 * 1024.0)
            val imgMb = stats.imageCacheSizeBytes / (1024.0 * 1024.0)
            val limitText = formatLimitLabel(stats.imageCacheLimitBytes)
            val oldestText = stats.oldestCacheTimestamp?.let { ts ->
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ts))
            } ?: "-"

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "缓存帖子统计：总计 ${stats.totalCachedThreads} 篇（纯文 ${stats.textCachedThreads} 篇 / 图集与BT ${stats.mediaAndBtCachedThreads} 篇 / [未完成] ${stats.incompleteThreadsInCurrentList} 篇）",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val thumbMb = stats.thumbnailBytes / (1024.0 * 1024.0)
                    Text(
                        text = String.format(
                            Locale.US,
                            "Room 缩略图：已存 %d 张 (%.2f MB) | 磁盘大图：%d 个文件",
                            stats.thumbnailCount,
                            thumbMb,
                            stats.diskImageFileCount,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "空间占用：总计 %.1f MB / 上限 %s（数据库 %.1f MB + 图片缓存 %.1f MB）",
                            totalMb,
                            limitText,
                            dbMb,
                            imgMb,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "最旧缓存时间：$oldestText",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 留新清旧周期切换（高对比度梦幻紫胶囊高亮）
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "自动清理周期（留新清旧）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CachePolicyConfig.RETENTION_DAY_OPTIONS.forEach { days ->
                        CacheOptionPill(
                            label = "${days}天",
                            selected = state.cachePolicy.retentionDays == days,
                            onClick = { onSelectRetentionDays(days) },
                        )
                    }
                }
            }

            // 磁盘图片缓存上限切换（高对比度梦幻紫胶囊高亮）
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "磁盘图片缓存上限（超限自动回收至 83% 水位线）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CachePolicyConfig.IMAGE_CACHE_MB_OPTIONS.forEach { mb ->
                        val label = when (mb) {
                            500 -> "500M"
                            1024 -> "1G"
                            2048 -> "2G"
                            else -> "${mb}M"
                        }
                        CacheOptionPill(
                            label = label,
                            selected = state.cachePolicy.imageCacheMaxMb == mb,
                            onClick = { onSelectImageCacheMaxMb(mb) },
                        )
                    }
                }
            }

            if (!state.cacheFeedback.isNullOrBlank()) {
                Text(
                    text = state.cacheFeedback,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            // 底部并排双按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onCleanExpiredOnly,
                    enabled = !state.isCleaningCache,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("仅清过期旧缓存", style = MaterialTheme.typography.labelMedium)
                }
                Button(
                    onClick = { showClearAllCacheConfirm = true },
                    enabled = !state.isCleaningCache,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("清空全部缓存", style = MaterialTheme.typography.labelMedium)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // ==================== 第四段：运行与崩溃日志（调试排障） ====================
            SectionHeader(title = "4. 运行与崩溃日志（调试排障）")

            val logSnapshot = state.logSnapshot
            val crashStatusText = if (!logSnapshot.lastCrashTime.isNullOrBlank()) {
                "最近崩溃: ${logSnapshot.lastCrashTime}"
            } else {
                "暂无崩溃记录"
            }
            val logListState = rememberLazyListState()
            val innerLogScrollBlocker = remember(logListState) {
                object : NestedScrollConnection {
                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset = Offset(0f, available.y)

                    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                        Velocity(0f, available.y)
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // 顶部汇总栏
                    Text(
                        text = "运行日志 ${logSnapshot.totalCount}/${logSnapshot.maxCount} 条 | $crashStatusText",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (!logSnapshot.lastCrashTime.isNullOrBlank()) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                    // 可手动滚动的放大日志列表区（固定 190.dp，默认视口展示约 10 条最新日志，最新置顶）
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp)
                            .nestedScroll(innerLogScrollBlocker),
                    ) {
                        if (logSnapshot.entriesNewestFirst.isEmpty() && logSnapshot.lastCrashPreview.isNullOrBlank()) {
                            Box(
                                modifier = Modifier.matchParentSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "暂无运行日志",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyColumn(
                                state = logListState,
                                modifier = Modifier.matchParentSize(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                if (!logSnapshot.lastCrashPreview.isNullOrBlank()) {
                                    item(key = "last_crash_preview") {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.errorContainer,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 4.dp),
                                        ) {
                                            Text(
                                                text = "最近崩溃摘要:\n${logSnapshot.lastCrashPreview}",
                                                fontSize = 11.sp,
                                                lineHeight = 15.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                                modifier = Modifier.padding(6.dp),
                                            )
                                        }
                                    }
                                }
                                itemsIndexed(
                                    items = logSnapshot.entriesNewestFirst,
                                    key = { idx, line -> "${idx}_${line.hashCode()}" },
                                ) { _, line ->
                                    val isErrorLine = line.contains(" [E/")
                                    Text(
                                        text = line,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (isErrorLine) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!state.logFeedback.isNullOrBlank()) {
                Text(
                    text = state.logFeedback,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onCopyLogs,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .weight(1.2f)
                        .height(36.dp),
                ) {
                    Text("复制最近日志", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = onExportLogs,
                    enabled = !state.isExportingLogs,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp),
                ) {
                    if (state.isExportingLogs) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Text("导出 TXT", style = MaterialTheme.typography.labelSmall)
                    }
                }
                OutlinedButton(
                    onClick = onClearLogs,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .weight(0.75f)
                        .height(36.dp),
                ) {
                    Text("清空", style = MaterialTheme.typography.labelSmall)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // ==================== 第 5 段：自动更新 ====================
            SectionHeader("5. 自动更新")

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // 1. 当前版本
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showCurrentVersionDialog = true }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "当前版本",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "点击查看当前版本更新说明",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = BuildConfig.BUILD_VERSION_LABEL,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )

                    // 2. 检查更新（支持检查加载态 + 实时下载进度条与百分比）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                enabled = !state.isCheckingUpdate && !state.isDownloadingUpdate,
                                onClick = onCheckUpdate,
                            )
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "检查更新",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "检测最新构建并通过镜像加速覆盖安装",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            when {
                                state.isCheckingUpdate -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                }
                                state.isDownloadingUpdate -> {
                                    val pct = state.updateDownloadProgress?.fraction?.takeIf { it >= 0f }
                                        ?.let { "${(it * 100).toInt()}%" }
                                        ?: "下载中"
                                    Text(
                                        text = pct,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                else -> {
                                    Text(
                                        text = "立即检查",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }

                        if (state.isDownloadingUpdate) {
                            val progress = state.updateDownloadProgress
                            if (progress != null && progress.fraction >= 0f) {
                                LinearProgressIndicator(
                                    progress = { progress.fraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    strokeCap = StrokeCap.Round,
                                )
                                Text(
                                    text = "通道：${progress.sourceLabel} · ${formatLimitLabel(progress.downloadedBytes)} / ${formatLimitLabel(progress.totalBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    strokeCap = StrokeCap.Round,
                                )
                            }
                        } else if (!state.updateFeedback.isNullOrBlank()) {
                            Text(
                                text = state.updateFeedback,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )

                    // 3. 自动检查更新
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSetAutoCheckUpdate(!state.updateConfig.autoCheckUpdate) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "自动检查更新",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "冷启动进入主页后静默检查新版本",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Switch(
                            checked = state.updateConfig.autoCheckUpdate,
                            onCheckedChange = onSetAutoCheckUpdate,
                        )
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )

                    // 4. 使用镜像源
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSetUseMirror(!state.updateConfig.useMirror) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "使用镜像源",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "优先通过镜像加速下载更新，失败时自动回退直连",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Switch(
                            checked = state.updateConfig.useMirror,
                            onCheckedChange = onSetUseMirror,
                        )
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )

                    // 5. 镜像源选择
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showMirrorPickerDialog = true }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "镜像源",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = state.updateConfig.selectedMirror.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = "切换",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    if (showClearAllCacheConfirm) {
        DreamyConfirmDialog(
            title = "清空全部缓存",
            message = "确定要清空全部本地帖子索引与磁盘图片缓存吗？（浏览历史与阅读进度不会被删除）",
            confirmText = "确认清空",
            isDestructive = true,
            onConfirm = {
                showClearAllCacheConfirm = false
                onClearAllCache()
            },
            onDismiss = { showClearAllCacheConfirm = false },
        )
    }

    if (showCurrentVersionDialog) {
        DreamyConfirmDialog(
            title = "TT66YY · ${BuildConfig.BUILD_VERSION_LABEL}",
            message = "应用版本：${BuildConfig.VERSION_NAME} (code=${BuildConfig.VERSION_CODE})\n构建时间：${BuildConfig.BUILD_TIME}\n更新仓库：DEKU-WOO/TT66YY",
            confirmText = "检查更新",
            dismissText = "关闭",
            onConfirm = {
                showCurrentVersionDialog = false
                onCheckUpdate()
            },
            onDismiss = { showCurrentVersionDialog = false },
        )
    }

    if (showMirrorPickerDialog) {
        DreamyUpdateMirrorPickerDialog(
            selectedMirror = state.updateConfig.selectedMirror,
            customMirrorPrefix = state.updateConfig.customMirrorPrefix,
            onConfirm = { option, customPrefix ->
                onSetSelectedMirror(option)
                if (option == UpdateMirrorOption.CUSTOM) {
                    onSetCustomMirrorPrefix(customPrefix)
                }
                showMirrorPickerDialog = false
            },
            onDismiss = { showMirrorPickerDialog = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DreamyUpdateMirrorPickerDialog(
    selectedMirror: UpdateMirrorOption,
    customMirrorPrefix: String,
    onConfirm: (UpdateMirrorOption, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var tempSelected by remember(selectedMirror) { mutableStateOf(selectedMirror) }
    var customDraft by remember(customMirrorPrefix) { mutableStateOf(customMirrorPrefix) }

    BasicAlertDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
            ),
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Text(
                    text = "选择更新镜像源",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(10.dp))

                UpdateMirrorOption.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { tempSelected = option }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = tempSelected == option,
                            onClick = { tempSelected = option },
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (option.defaultPrefix.isNotBlank()) {
                                Text(
                                    text = option.defaultPrefix,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (tempSelected == UpdateMirrorOption.CUSTOM) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customDraft,
                        onValueChange = { customDraft = it },
                        label = { Text("自定义加速前缀 URL") },
                        placeholder = { Text("例如：https://gh.52613484.xyz/") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消", style = MaterialTheme.typography.labelLarge)
                    }
                    Button(
                        onClick = { onConfirm(tempSelected, customDraft) },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text("确定", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun CacheOptionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        },
        border = if (selected) {
            null
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        },
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun FocusBringIntoViewTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    singleLine: Boolean = true,
    isPassword: Boolean = false,
    imeAction: ImeAction = ImeAction.Next,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        singleLine = singleLine,
        visualTransformation = if (isPassword) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Text,
            imeAction = imeAction,
        ),
        modifier = modifier
            .bringIntoViewRequester(requester)
            .onFocusEvent { focusState ->
                if (focusState.isFocused) {
                    scope.launch {
                        delay(180L)
                        requester.bringIntoView()
                    }
                }
            },
    )
}

private fun formatLimitLabel(bytes: Long): String {
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) {
        String.format(Locale.US, "%.1f GB", gb)
    } else {
        "${bytes / (1024L * 1024L)} MB"
    }
}
