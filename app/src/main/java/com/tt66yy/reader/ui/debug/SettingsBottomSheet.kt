package com.tt66yy.reader.ui.debug

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tt66yy.reader.data.local.CachePolicyConfig
import com.tt66yy.reader.data.local.WebDavConfig
import com.tt66yy.reader.data.network.PersistentCookieJar
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 红线精准限高三段式设置底部弹窗：
 * - 最大高度严格限制为 `maxSheetHeightDp`（屏幕可用高度 - 顶部控制区底边），确保最高仅盖住版块标签行，绝不遮挡上方调试控制区；
 * - 内层 `verticalScroll + imePadding`，每个 `OutlinedTextField` 绑定 `BringIntoViewRequester` 确保软键盘不遮挡；
 * - 严格三段式结构：
 *   1. 草榴登录信息（常态无验证占位，触发安全提问/验证码时动态向下展开）；
 *   2. 飞牛 WebDAV 信息（网址/用户名/密码/指定文件夹 + 专属测试连接按钮）；
 *   3. 极客等宽缓存仪表盘 + 留新清旧配置条 + 并排双清理按钮。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    state: SettingsSheetUiState,
    maxSheetHeightDp: Dp,
    onDismiss: () -> Unit,
    onSubmitLogin: (username: String, password: String, question: String, answer: String, gdcode: String) -> Unit,
    onRefreshCaptcha: () -> Unit,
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

    // 第一段：草榴登录输入状态
    var t66yUsername by remember { mutableStateOf(state.authSession.username) }
    var t66yPassword by remember { mutableStateOf("") }
    var selectedQuestionValue by remember { mutableStateOf("0") }
    var questionAnswer by remember { mutableStateOf("") }
    var captchaInput by remember { mutableStateOf("") }
    var rawCookieInput by remember { mutableStateOf("") }
    var customUaInput by remember { mutableStateOf(state.customUserAgent) }
    var questionMenuExpanded by remember { mutableStateOf(false) }
    var showClearAllCacheConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(state.customUserAgent) {
        if (customUaInput.isBlank() && state.customUserAgent.isNotBlank()) {
            customUaInput = state.customUserAgent
        }
    }

    // 第二段：飞牛 WebDAV 输入状态（随 DataStore 首次同步）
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

    LaunchedEffect(state.authSession.username) {
        if (t66yUsername.isBlank() && state.authSession.username.isNotBlank()) {
            t66yUsername = state.authSession.username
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

            FocusBringIntoViewTextField(
                value = t66yUsername,
                onValueChange = { t66yUsername = it },
                label = "账号",
                singleLine = true,
                imeAction = ImeAction.Next,
            )
            FocusBringIntoViewTextField(
                value = t66yPassword,
                onValueChange = { t66yPassword = it },
                label = "密码",
                singleLine = true,
                isPassword = true,
                imeAction = ImeAction.Done,
            )

            // 动态伸缩验证区（常态 0 高度，仅触发安全提问或图形验证码时展开）
            if (state.requireSecurityQuestion) {
                val selectedLabel = state.securityQuestions
                    .firstOrNull { it.first == selectedQuestionValue }
                    ?.second
                    ?: "选择安全提问"
                Box(modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { questionMenuExpanded = true },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "安全提问：$selectedLabel",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                        }
                    }
                    DropdownMenu(
                        expanded = questionMenuExpanded,
                        onDismissRequest = { questionMenuExpanded = false },
                    ) {
                        state.securityQuestions.forEach { (value, label) ->
                            DropdownMenuItem(
                                text = { Text(label, style = MaterialTheme.typography.bodySmall) },
                                onClick = {
                                    selectedQuestionValue = value
                                    questionMenuExpanded = false
                                },
                            )
                        }
                    }
                }
                FocusBringIntoViewTextField(
                    value = questionAnswer,
                    onValueChange = { questionAnswer = it },
                    label = "安全提问答案",
                    singleLine = true,
                    imeAction = ImeAction.Next,
                )
            }

            if (state.requireCaptcha) {
                val captchaBitmap = remember(state.captchaBytes) {
                    state.captchaBytes?.let { bytes ->
                        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FocusBringIntoViewTextField(
                            value = captchaInput,
                            onValueChange = { captchaInput = it },
                            label = "图形验证码",
                            singleLine = true,
                            imeAction = ImeAction.Done,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .size(width = 120.dp, height = 44.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !state.isRefreshingCaptcha) { onRefreshCaptcha() },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                when {
                                    state.isRefreshingCaptcha -> {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    }

                                    captchaBitmap != null -> {
                                        Image(
                                            bitmap = captchaBitmap,
                                            contentDescription = "点击刷新验证码",
                                            contentScale = ContentScale.FillBounds,
                                            modifier = Modifier.matchParentSize(),
                                        )
                                    }

                                    else -> {
                                        Text(
                                            text = "点击重试",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = onRefreshCaptcha,
                            enabled = !state.isRefreshingCaptcha,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.height(44.dp),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新验证码", modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(2.dp))
                            Text("刷新", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            Button(
                onClick = {
                    onSubmitLogin(
                        t66yUsername,
                        t66yPassword,
                        selectedQuestionValue,
                        questionAnswer,
                        captchaInput,
                    )
                },
                enabled = !state.isLoggingIn && t66yUsername.isNotBlank() && t66yPassword.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.isLoggingIn) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("登录中…")
                } else {
                    Text("登录 / 测试登录")
                }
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
                Text("保存 Cookie 登录")
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // ==================== 第二段：飞牛 WebDAV 信息 ====================
            SectionHeader(title = "2. 飞牛 WebDAV 信息（种子自动归档）")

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

            // ==================== 第三段：极客缓存明细与留新清旧 ====================
            SectionHeader(title = "3. 极客缓存明细与「留新清旧」管理")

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

            // 留新清旧周期切换
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "自动清理周期（留新清旧）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CachePolicyConfig.RETENTION_DAY_OPTIONS.forEach { days ->
                        FilterChip(
                            selected = state.cachePolicy.retentionDays == days,
                            onClick = { onSelectRetentionDays(days) },
                            label = { Text("${days}天", style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }
            }

            // 磁盘图片缓存上限切换
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                        FilterChip(
                            selected = state.cachePolicy.imageCacheMaxMb == mb,
                            onClick = { onSelectImageCacheMaxMb(mb) },
                            label = { Text(label, style = MaterialTheme.typography.labelMedium) },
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
