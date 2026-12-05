package com.tt66yy.reader.ui.debug

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

enum class DreamyToastIcon {
    INFO,
    SUCCESS,
}

data class DreamyToastMessage(
    val text: String,
    val icon: DreamyToastIcon,
    val token: Long,
)

@Stable
class DreamyToastState {
    var currentMessage by mutableStateOf<DreamyToastMessage?>(null)
        private set

    private var tokenCounter by mutableLongStateOf(0L)

    fun show(
        message: String,
        icon: DreamyToastIcon = inferIcon(message),
    ) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        tokenCounter += 1L
        currentMessage = DreamyToastMessage(
            text = trimmed,
            icon = icon,
            token = tokenCounter,
        )
    }

    internal fun clearIfMatches(token: Long) {
        if (currentMessage?.token == token) {
            currentMessage = null
        }
    }

    private fun inferIcon(message: String): DreamyToastIcon {
        val isSuccess = message.contains("已复制") ||
            message.contains("已保存") ||
            message.contains("已导出") ||
            message.contains("已清空") ||
            message.contains("已切换") ||
            message.contains("已添加") ||
            message.contains("成功")
        return if (isSuccess) DreamyToastIcon.SUCCESS else DreamyToastIcon.INFO
    }
}

@Composable
fun rememberDreamyToastState(): DreamyToastState = remember { DreamyToastState() }

/**
 * 全局梦幻紫悬浮胶囊轻提示：
 * - 通过非聚焦顶层 Popup 挂载，保证位于底栏上方约 14dp 且高于底部悬浮弹窗；
 * - 每次触发新提示自动重置 2000ms 倒计时，伴随平滑 fadeIn + slideInVertically / fadeOut 动效。
 */
@Composable
fun DreamyToastHost(
    state: DreamyToastState,
    bottomOffset: Dp = 60.dp,
) {
    val message = state.currentMessage
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(message?.token) {
        if (message == null) {
            visible = false
            return@LaunchedEffect
        }
        visible = true
        delay(2000L)
        visible = false
        delay(220L)
        state.clearIfMatches(message.token)
    }

    if (message != null) {
        Popup(
            alignment = Alignment.BottomCenter,
            properties = PopupProperties(
                focusable = false,
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                clippingEnabled = false,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = bottomOffset),
                contentAlignment = Alignment.BottomCenter,
            ) {
                AnimatedVisibility(
                    visible = visible,
                    enter = fadeIn(animationSpec = tween(durationMillis = 180)) +
                        slideInVertically(animationSpec = tween(durationMillis = 200)) { it / 2 },
                    exit = fadeOut(animationSpec = tween(durationMillis = 180)),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        ),
                        shadowElevation = 6.dp,
                        modifier = Modifier.widthIn(max = 340.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = when (message.icon) {
                                    DreamyToastIcon.SUCCESS -> Icons.Rounded.CheckCircle
                                    DreamyToastIcon.INFO -> Icons.Rounded.Info
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = message.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 统一梦幻紫圆角确认对话框（24.dp 圆角 + 细边框 + 胶囊确认按钮）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DreamyConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissText: String = "取消",
    isDestructive: Boolean = false,
) {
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
                    .padding(horizontal = 22.dp, vertical = 20.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    ) {
                        Text(dismissText, style = MaterialTheme.typography.labelLarge)
                    }
                    Button(
                        onClick = onConfirm,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                        colors = if (isDestructive) {
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            )
                        } else {
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            )
                        },
                    ) {
                        Text(confirmText, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
