package com.tt66yy.reader.ui.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.tt66yy.reader.data.local.ThumbnailStore
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 楼主发帖结果底部弹窗：
 * - 最大高度严格限制为屏幕可用高度的 3/4（0.75f），无底栏翻页或设置按钮；
 * - 阻断触底向上过冲与向上 Fling，防止整个弹窗上下弹动；
 * - 复用列表/搜索页帖子卡片样式（附加所属版块简名标签，自动关联已命中 Room 缓存的预览）；
 * - 滑至距离底部 3 条以内时自动静默加载下一页并追加到列表末尾。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthorThreadsBottomSheet(
    author: String,
    threads: List<ThreadSummary>,
    previews: Map<String, ThreadPreview>,
    thumbnailStore: ThumbnailStore,
    availableThumbnailTids: Set<String>,
    isSearching: Boolean,
    isLoadingMore: Boolean,
    hasMore: Boolean,
    notice: String?,
    onDismiss: () -> Unit,
    onLoadMore: () -> Unit,
    onThreadClick: (ThreadSummary) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()
    val maxSheetHeightDp = (LocalConfiguration.current.screenHeightDp * 0.75f).dp.coerceAtLeast(320.dp)

    // 防触底回弹：列表已滑至最底端时吞掉多余向上滚动与向上 Fling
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

    // 无限向下滚动：距离底部 3 条以内且有下一页时自动加载
    LaunchedEffect(listState, threads.size, hasMore, isLoadingMore, isSearching) {
        if (isSearching || threads.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to total
        }
            .distinctUntilChanged()
            .collect { (lastVisible, total) ->
                if (total > 0 && lastVisible >= total - 4 && hasMore && !isLoadingMore) {
                    onLoadMore()
                }
            }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeightDp)
                .navigationBarsPadding()
                .nestedScroll(bottomOverscrollBlocker),
        ) {
            // 简洁顶部标题栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "楼主「$author」的发帖",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                val statusTag = when {
                    isSearching -> "搜索中…"
                    threads.isNotEmpty() -> "已加载 ${threads.size} 篇"
                    else -> ""
                }
                if (statusTag.isNotEmpty()) {
                    Text(
                        text = statusTag,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            when {
                isSearching && threads.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "正在搜索「$author」的全部发帖…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                threads.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = notice?.takeIf { it.isNotBlank() } ?: "未找到「$author」发布的帖子",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(threads, key = { it.tid }) { thread ->
                            val board = BoardType.findByFidOrNull(thread.fid)
                            val boardTag = board?.shortTitle ?: "fid=${thread.fid}"
                            ThreadDebugCard(
                                thread = thread,
                                detailMode = (board ?: BoardType.LITERATURE).detailMode,
                                preview = previews[thread.tid],
                                thumbnailStore = thumbnailStore,
                                hasRoomThumbnail = thread.tid in availableThumbnailTids,
                                isInFlight = false,
                                showCacheBadge = false,
                                boardTag = boardTag,
                                onClick = { onThreadClick(thread) },
                            )
                        }

                        item {
                            when {
                                isLoadingMore -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "正在加载更多...",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }

                                !notice.isNullOrBlank() -> {
                                    Text(
                                        text = notice,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.error,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp),
                                    )
                                }

                                !hasMore -> {
                                    Text(
                                        text = "— 已加载全部帖子 —",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
