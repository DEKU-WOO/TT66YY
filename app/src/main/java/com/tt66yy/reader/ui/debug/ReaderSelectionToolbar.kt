package com.tt66yy.reader.ui.debug

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private class ActiveReaderSelectionMenu(
    val dataProvider: TextContextMenuDataProvider?,
    val staticRectInHost: Rect?,
    val onCopy: () -> Unit,
    val onCloseSession: () -> Unit,
)

private class ClipboardInterceptState {
    @Volatile
    var interceptNextCopyForXiaoAi: Boolean = false
}

/**
 * 代理剪贴板：
 * - 点击「问小爱」时拦截 SelectionContainer 内部触发的 setClipEntry，提取选中文本后直接取消写入系统剪贴板，实现零污染；
 * - 点击「复制」时正常放行写入系统剪贴板。
 */
private class ReaderInterceptingClipboard(
    private val context: Context,
    private val delegate: Clipboard,
    private val interceptState: ClipboardInterceptState,
    private val onXiaoAiTextCaptured: (String) -> Unit,
) : Clipboard {
    override val nativeClipboard: NativeClipboard
        get() = delegate.nativeClipboard

    override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry()

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (interceptState.interceptNextCopyForXiaoAi) {
            interceptState.interceptNextCopyForXiaoAi = false
            val text = clipEntry?.clipData
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(context)
                ?.toString()
                ?.trim()
                .orEmpty()
            if (text.isNotEmpty()) {
                onXiaoAiTextCaptured(text)
            }
            return
        }
        delegate.setClipEntry(clipEntry)
    }
}

/**
 * 纯文阅读器长按选词工具栏容器：
 * - 同时接管 Compose 新版 LocalTextContextMenuToolbarProvider 与旧版 LocalTextToolbar，彻底屏蔽系统臃肿菜单；
 * - 仅呈现梦幻紫双按钮胶囊：「[小爱原生图标] 问小爱」与「复制」；
 * - 列表滚动、帖子切换或退出页面时自动隐藏气泡并清空选区，防止 LazyColumn 回收引发越界闪退。
 */
@Composable
internal fun ReaderSelectionToolbarHost(
    listState: LazyListState,
    threadTid: String,
    onShowToast: (String, DreamyToastIcon) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val originalClipboard = LocalClipboard.current
    val coroutineScope = rememberCoroutineScope()
    val latestOnShowToast by rememberUpdatedState(onShowToast)

    val xiaoAiIconPx = remember(density) {
        with(density) { 18.dp.roundToPx() }.coerceAtLeast(54)
    }
    val xiaoAiIcon: ImageBitmap? by produceState<ImageBitmap?>(
        initialValue = null,
        context,
        xiaoAiIconPx,
    ) {
        value = withContext(Dispatchers.Default) {
            XiaoAiTextHelper.loadXiaoAiIconBitmap(context, xiaoAiIconPx)
        }
    }

    var hostCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var activeMenu by remember { mutableStateOf<ActiveReaderSelectionMenu?>(null) }
    val interceptState = remember { ClipboardInterceptState() }

    val dismissSelectionAndToolbar: () -> Unit = {
        interceptState.interceptNextCopyForXiaoAi = false
        val current = activeMenu
        activeMenu = null
        current?.onCloseSession?.invoke()
        focusManager.clearFocus(force = true)
    }

    // 列表开始滚动时自动隐藏气泡并清理选区（仅在滚动状态切换瞬间触发一次，滑动过程零额外重组）
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (scrolling) {
                    dismissSelectionAndToolbar()
                }
            }
    }

    // 切帖时清理气泡与选区
    LaunchedEffect(threadTid) {
        dismissSelectionAndToolbar()
    }

    // 退出页面时清理残留会话
    DisposableEffect(threadTid) {
        onDispose {
            interceptState.interceptNextCopyForXiaoAi = false
            val current = activeMenu
            activeMenu = null
            current?.onCloseSession?.invoke()
        }
    }

    val interceptingClipboard = remember(context, originalClipboard, coroutineScope) {
        ReaderInterceptingClipboard(
            context = context,
            delegate = originalClipboard,
            interceptState = interceptState,
            onXiaoAiTextCaptured = { selectedText ->
                coroutineScope.launch {
                    val launched = XiaoAiTextHelper.launchXiaoAi(context, selectedText)
                    if (!launched) {
                        latestOnShowToast("未找到问小爱组件", DreamyToastIcon.INFO)
                    }
                }
            },
        )
    }

    // Compose 1.10+ 新版 TextContextMenu 工具栏接管
    val contextMenuToolbarProvider = remember {
        object : TextContextMenuProvider {
            override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
                val sessionDeferred = CompletableDeferred<Unit>()
                val session = object : TextContextMenuSession {
                    override fun close() {
                        sessionDeferred.complete(Unit)
                    }
                }
                val triggerCopy: () -> Unit = {
                    val copyItem = dataProvider.data().components
                        .filterIsInstance<TextContextMenuItem>()
                        .firstOrNull { it.key == TextContextMenuKeys.CopyKey }
                    if (copyItem != null) {
                        copyItem.onClick.invoke(session)
                    } else {
                        session.close()
                    }
                }
                val menu = ActiveReaderSelectionMenu(
                    dataProvider = dataProvider,
                    staticRectInHost = null,
                    onCopy = triggerCopy,
                    onCloseSession = { session.close() },
                )
                activeMenu = menu
                try {
                    sessionDeferred.await()
                } finally {
                    if (activeMenu === menu) {
                        activeMenu = null
                    }
                }
            }
        }
    }

    // 兼容旧版 LocalTextToolbar 兜底接管
    val readerTextToolbar = remember {
        object : TextToolbar {
            override val status: TextToolbarStatus
                get() = if (activeMenu != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

            override fun showMenu(
                rect: Rect,
                onCopyRequested: (() -> Unit)?,
                onPasteRequested: (() -> Unit)?,
                onCutRequested: (() -> Unit)?,
                onSelectAllRequested: (() -> Unit)?,
            ) {
                if (onCopyRequested == null) {
                    hide()
                    return
                }
                val hostOrigin = hostCoordinates?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
                val localRect = rect.translate(-hostOrigin.x, -hostOrigin.y)
                activeMenu = ActiveReaderSelectionMenu(
                    dataProvider = null,
                    staticRectInHost = localRect,
                    onCopy = onCopyRequested,
                    onCloseSession = { activeMenu = null },
                )
            }

            override fun hide() {
                val current = activeMenu
                activeMenu = null
                current?.onCloseSession?.invoke()
            }
        }
    }

    Box(
        modifier = modifier.onGloballyPositioned { coords ->
            hostCoordinates = coords
        },
    ) {
        CompositionLocalProvider(
            LocalClipboard provides interceptingClipboard,
            LocalTextContextMenuToolbarProvider provides contextMenuToolbarProvider,
            LocalTextToolbar provides readerTextToolbar,
        ) {
            content()
        }

        val menu = activeMenu
        if (menu != null) {
            val coords = hostCoordinates?.takeIf { it.isAttached }
            val selectionRect = menu.dataProvider?.let { provider ->
                coords?.let { hostCoords ->
                    runCatching { provider.contentBounds(hostCoords) }.getOrNull()
                }
            } ?: menu.staticRectInHost

            if (selectionRect != null &&
                selectionRect.left.isFinite() &&
                selectionRect.top.isFinite() &&
                selectionRect.right.isFinite() &&
                selectionRect.bottom.isFinite()
            ) {
                val gapPx = with(density) { 10.dp.roundToPx() }
                val edgeMarginPx = with(density) { 12.dp.roundToPx() }
                val topSafeMarginPx = with(density) { 6.dp.roundToPx() }

                val positionProvider = remember(selectionRect, gapPx, edgeMarginPx, topSafeMarginPx) {
                    ReaderToolbarPositionProvider(
                        selectionRectInHost = selectionRect,
                        gapPx = gapPx,
                        edgeMarginPx = edgeMarginPx,
                        topSafeMarginPx = topSafeMarginPx,
                    )
                }

                Popup(
                    popupPositionProvider = positionProvider,
                    onDismissRequest = dismissSelectionAndToolbar,
                    properties = PopupProperties(
                        focusable = false,
                        dismissOnBackPress = true,
                        dismissOnClickOutside = false,
                    ),
                ) {
                    ReaderSelectionBubble(
                        xiaoAiIcon = xiaoAiIcon,
                        onAskXiaoAi = {
                            interceptState.interceptNextCopyForXiaoAi = true
                            menu.onCopy()
                            activeMenu = null
                            menu.onCloseSession()
                            focusManager.clearFocus(force = true)
                        },
                        onCopy = {
                            interceptState.interceptNextCopyForXiaoAi = false
                            menu.onCopy()
                            activeMenu = null
                            menu.onCloseSession()
                            focusManager.clearFocus(force = true)
                            latestOnShowToast("已复制", DreamyToastIcon.SUCCESS)
                        },
                    )
                }
            }
        }
    }
}

private class ReaderToolbarPositionProvider(
    private val selectionRectInHost: Rect,
    private val gapPx: Int,
    private val edgeMarginPx: Int,
    private val topSafeMarginPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val selLeft = anchorBounds.left + selectionRectInHost.left.roundToInt()
        val selRight = anchorBounds.left + selectionRectInHost.right.roundToInt()
        val selTop = anchorBounds.top + selectionRectInHost.top.roundToInt()
        val selBottom = anchorBounds.top + selectionRectInHost.bottom.roundToInt()

        val centerX = (selLeft + selRight) / 2
        val rawX = centerX - popupContentSize.width / 2
        val minX = edgeMarginPx
        val maxX = (windowSize.width - popupContentSize.width - edgeMarginPx).coerceAtLeast(minX)
        val x = rawX.coerceIn(minX, maxX)

        val minTopY = anchorBounds.top + topSafeMarginPx
        val aboveY = selTop - gapPx - popupContentSize.height
        val y = if (aboveY >= minTopY) {
            aboveY
        } else {
            val belowY = selBottom + gapPx
            val maxBottomY = (windowSize.height - popupContentSize.height - edgeMarginPx).coerceAtLeast(minTopY)
            belowY.coerceIn(minTopY, maxBottomY)
        }
        return IntOffset(x, y)
    }
}

@Composable
private fun ReaderSelectionBubble(
    xiaoAiIcon: ImageBitmap?,
    onAskXiaoAi: () -> Unit,
    onCopy: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        shadowElevation = 8.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onAskXiaoAi)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (xiaoAiIcon != null) {
                    Image(
                        bitmap = xiaoAiIcon,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "问小爱",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(16.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            )

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onCopy)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "复制",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
