package com.tt66yy.reader.ui.debug

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.tt66yy.reader.data.model.HashSearchItem
import com.tt66yy.reader.data.model.HashSearchResult
import com.tt66yy.reader.data.network.BtDownloadStage
import kotlinx.coroutines.delay

/**
 * 番号搜索（`search.php?action=hash`）动态悬浮弹窗：
 * - 初始仅包裹单行搜索栏高度，无空白占位；
 * - 打开时自动聚焦并弹出输入法，搜索后收起输入法并按结果数量平滑向上伸长；
 * - 达到 `maxSheetHeightDp` 上限后在 `LazyColumn` 内滚动，底部阻断触底弹跳。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HashSearchBottomSheet(
    isSearching: Boolean,
    result: HashSearchResult?,
    downloadStages: Map<String, BtDownloadStage>,
    toastState: DreamyToastState,
    maxSheetHeightDp: Dp,
    onSearch: (String) -> Unit,
    onDownloadBt: (HashSearchItem) -> Unit,
    onCopyMagnet: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var keyword by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val hostView = LocalView.current
    val hostContext = LocalContext.current
    val hostFocusManager = LocalFocusManager.current
    val hostKeyboardController = LocalSoftwareKeyboardController.current
    var sheetDismissKeyboard by remember { mutableStateOf<(() -> Unit)?>(null) }

    val bottomOverscrollBlocker = remember(listState) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                return if (!listState.canScrollForward && available.y < 0f) {
                    Offset(0f, available.y)
                } else {
                    Offset.Zero
                }
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                return if (!listState.canScrollForward && available.y < 0f) {
                    Velocity(0f, available.y)
                } else {
                    Velocity.Zero
                }
            }
        }
    }

    FloatingModalBottomSheet(
        onDismissRequest = {
            val dismissAction = sheetDismissKeyboard
            if (dismissAction != null) {
                dismissAction()
            } else {
                hostFocusManager.clearFocus(force = true)
                hostKeyboardController?.hide()
                val imm = hostContext.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                hostView.windowToken?.let { token ->
                    imm?.hideSoftInputFromWindow(token, 0)
                }
            }
            onDismiss()
        },
        maxSheetHeightDp = maxSheetHeightDp,
        overscrollBlocker = bottomOverscrollBlocker,
    ) {
        // 必须在 FloatingModalBottomSheet 的 Dialog Window 作用域内获取，避免误向宿主 Activity Window 发送收起/失焦指令
        val view = LocalView.current
        val context = LocalContext.current
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current

        val dismissKeyboard: () -> Unit = remember(view, context, focusManager, keyboardController) {
            {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                view.windowToken?.let { token ->
                    imm?.hideSoftInputFromWindow(token, 0)
                }
            }
        }
        SideEffect {
            sheetDismissKeyboard = dismissKeyboard
        }

        // 仅在首次打开且当前无结果、非加载态时自动聚焦弹出输入法，防止重组或动态增高时误抢焦
        LaunchedEffect(Unit) {
            if (!isSearching && result == null) {
                withFrameNanos {}
                delay(100L)
                if (!isSearching && result == null) {
                    focusRequester.requestFocus()
                    keyboardController?.show()
                }
            }
        }

        // 结果返回或搜索状态从 true 切回 false 时兜底补调一次收起键盘，防止异步重组期间输入法被重新拉起
        var wasSearching by remember { mutableStateOf(isSearching) }
        LaunchedEffect(isSearching, result) {
            val finishedSearching = wasSearching && !isSearching
            wasSearching = isSearching
            val hasResults = !isSearching && result != null && result.items.isNotEmpty()
            if (finishedSearching || hasResults) {
                withFrameNanos {}
                dismissKeyboard()
            }
        }

        val triggerSearch = {
            val trimmed = keyword.trim()
            if (trimmed.isNotBlank() && !isSearching) {
                dismissKeyboard()
                onSearch(trimmed)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = tween(180)),
        ) {
            if (result != null) {
                // 顶部结果统计栏（对齐 HistoryBottomSheet 顶部标题行风格）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (result.items.isNotEmpty()) {
                            "搜索结果 (共 ${result.items.size} 个资源)"
                        } else {
                            "搜索结果 (0 个资源)"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))

                // 中间结果列表区
                if (result.items.isNotEmpty()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(result.items, key = { it.uniqueKey }) { item ->
                            val stage = downloadStages[item.uniqueKey] ?: BtDownloadStage.IDLE
                            HashSearchResultCard(
                                item = item,
                                downloadStage = stage,
                                onDownloadBt = { onDownloadBt(item) },
                                onCopyMagnet = {
                                    if (item.magnetUrl.isNotBlank()) {
                                        onCopyMagnet(item.magnetUrl)
                                    }
                                },
                            )
                        }
                    }
                } else {
                    Text(
                        text = result.siteNotice?.takeIf { it.isNotBlank() } ?: "未找到相关资源",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            }

            // 底部固定单行搜索栏（左胶囊输入框 + 右等高胶囊搜索按钮，对齐 HistoryBottomSheet 底部固定栏边距）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (keyword.isEmpty()) {
                                Text(
                                    text = "输入番号，如 SNOS-528",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = keyword,
                                onValueChange = { keyword = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = { triggerSearch() },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester),
                            )
                        }
                        if (keyword.isNotEmpty()) {
                            IconButton(
                                onClick = { keyword = "" },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "清空",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = triggerSearch,
                    enabled = !isSearching && keyword.isNotBlank(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    if (isSearching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(
                            text = "搜索",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        // 在 ModalBottomSheet 所属 Dialog Window 内挂载同一份 DreamyToastHost，确保弹窗内提示不被遮挡
        DreamyToastHost(state = toastState, bottomOffset = 20.dp)
    }
}

@Composable
private fun HashSearchResultCard(
    item: HashSearchItem,
    downloadStage: BtDownloadStage,
    onDownloadBt: () -> Unit,
    onCopyMagnet: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )

            BtActionButtonsRow(
                downloadStage = downloadStage,
                magnetUrl = item.magnetUrl,
                onDownloadBt = onDownloadBt,
                onCopyMagnet = onCopyMagnet,
            )
        }
    }
}

/**
 * 复用 BT 详情页「一键取种 / 复制磁力」双按钮组件（统一样式、高度与顺序）。
 */
@Composable
internal fun BtActionButtonsRow(
    downloadStage: BtDownloadStage,
    magnetUrl: String?,
    onDownloadBt: () -> Unit,
    onCopyMagnet: () -> Unit,
) {
    val isBusy = downloadStage != BtDownloadStage.IDLE
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = onDownloadBt,
            enabled = !isBusy,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.height(32.dp),
        ) {
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(downloadStage.label, style = MaterialTheme.typography.labelSmall)
        }
        if (!magnetUrl.isNullOrBlank()) {
            OutlinedButton(
                onClick = onCopyMagnet,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("复制磁力", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
