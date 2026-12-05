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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import com.tt66yy.reader.data.local.HistoryDateCount
import com.tt66yy.reader.data.local.HistoryEntity
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.repository.T66yRepository
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 浏览历史底部悬浮弹窗：
 * - 默认全站混排按 visitedAt DESC 展示；
 * - 文学区/技术区且 readProgressPercent > 0 展示极简纯百分比进度徽章「已读 XX%」；
 * - 底部固定双锚点筛选栏（左「版块筛选」+ 右「日期筛选」），支持自由叠加过滤。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryBottomSheet(
    items: List<HistoryEntity>,
    availableDates: List<HistoryDateCount>,
    selectedFid: Int?,
    selectedDate: String?,
    maxSheetHeightDp: Dp,
    onSelectFid: (Int?) -> Unit,
    onSelectDate: (String?) -> Unit,
    onResetFilters: () -> Unit,
    onItemClick: (HistoryEntity) -> Unit,
    onDeleteItem: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val listState = rememberLazyListState()
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    var boardMenuExpanded by remember { mutableStateOf(false) }
    var dateMenuExpanded by remember { mutableStateOf(false) }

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

    val hasActiveFilter = selectedFid != null || selectedDate != null
    val hasAnyHistoryOverall = items.isNotEmpty() || availableDates.isNotEmpty()

    FloatingModalBottomSheet(
        onDismissRequest = onDismiss,
        maxSheetHeightDp = maxSheetHeightDp,
        overscrollBlocker = bottomOverscrollBlocker,
    ) {
        // 顶部标题栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "浏览历史（${items.size} 条）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            TextButton(
                onClick = { showClearConfirmDialog = true },
                enabled = hasAnyHistoryOverall,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("清空历史", style = MaterialTheme.typography.labelMedium)
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))

        // 中间历史列表区
        if (items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(min = 200.dp)
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = if (hasActiveFilter) {
                            "当前筛选条件下暂无浏览记录"
                        } else {
                            "暂无浏览历史，点开帖子后会自动记录"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (hasActiveFilter) {
                        OutlinedButton(
                            onClick = onResetFilters,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Text("重置筛选", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items, key = { it.tid }) { item ->
                    HistoryItemCard(
                        item = item,
                        onClick = { onItemClick(item) },
                        onDelete = { onDeleteItem(item.tid) },
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))

        // 底部固定双锚点筛选栏（左「版块筛选」+ 右「日期筛选」，可自由叠加）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左：版块筛选锚点按钮 + DropdownMenu（全部 + 9 大版块按 BoardType.entries 顺序）
            Box(modifier = Modifier.weight(1f)) {
                val selectedBoard = selectedFid?.let { BoardType.findByFidOrNull(it) }
                val boardLabel = selectedBoard?.shortTitle ?: "全部版块"
                FilterAnchorButton(
                    icon = Icons.Default.FilterList,
                    label = boardLabel,
                    isActive = selectedFid != null,
                    onClick = { boardMenuExpanded = true },
                    modifier = Modifier.fillMaxWidth(),
                )
                DropdownMenu(
                    expanded = boardMenuExpanded,
                    onDismissRequest = { boardMenuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "全部",
                                fontWeight = if (selectedFid == null) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selectedFid == null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                        },
                        onClick = {
                            boardMenuExpanded = false
                            onSelectFid(null)
                        },
                    )
                    BoardType.entries.forEach { board ->
                        val isSelected = selectedFid == board.fid
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = board.shortTitle,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            },
                            onClick = {
                                boardMenuExpanded = false
                                onSelectFid(board.fid)
                            },
                        )
                    }
                }
            }

            // 右：日期筛选锚点按钮 + DropdownMenu（全部日期 + 动态有记录日期）
            Box(modifier = Modifier.weight(1f)) {
                val dateLabel = selectedDate?.let { formatDateButtonLabel(it) } ?: "全部日期"
                FilterAnchorButton(
                    icon = Icons.Default.CalendarToday,
                    label = dateLabel,
                    isActive = selectedDate != null,
                    onClick = { dateMenuExpanded = true },
                    modifier = Modifier.fillMaxWidth(),
                )
                DropdownMenu(
                    expanded = dateMenuExpanded,
                    onDismissRequest = { dateMenuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "全部日期",
                                fontWeight = if (selectedDate == null) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selectedDate == null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                        },
                        onClick = {
                            dateMenuExpanded = false
                            onSelectDate(null)
                        },
                    )
                    availableDates.forEach { entry ->
                        val isSelected = selectedDate == entry.visitDate
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = formatDateMenuEntry(entry.visitDate, entry.count),
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            },
                            onClick = {
                                dateMenuExpanded = false
                                onSelectDate(entry.visitDate)
                            },
                        )
                    }
                }
            }
        }
    }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            title = { Text("清空浏览历史") },
            text = { Text("确定要清空全部浏览历史及已保存的纯文阅读进度吗？此操作不可撤销。") },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearAll()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("确认清空")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun FilterAnchorButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isActive) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (isActive) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
            },
        ),
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isActive) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isActive) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = null,
                tint = if (isActive) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun HistoryItemCard(
    item: HistoryEntity,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val board = BoardType.findByFidOrNull(item.fid)
    val boardShort = board?.shortTitle ?: "fid=${item.fid}"
    val progressPercent = item.readProgressPercent
    val showProgressBadge = T66yRepository.isTextProgressTrackableBoard(item.fid) &&
        progressPercent != null && progressPercent > 0

    Card(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 若有快照缩略图，在左侧显示紧凑圆角缩略图
            if (!item.thumbnailUrl.isNullOrBlank()) {
                val context = LocalContext.current
                val imageRequest = remember(item.thumbnailUrl) {
                    ImageRequest.Builder(context)
                        .data(item.thumbnailUrl)
                        .size(192, 192)
                        .precision(Precision.INEXACT)
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = boardShort,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }

                    Text(
                        text = formatVisitTimestamp(item.visitedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    if (showProgressBadge) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = "已读 ${progressPercent}%",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }

                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(22.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "删除记录",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }

                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                val authorText = item.author.ifBlank { "未知作者" }
                Text(
                    text = "$authorText · tid:${item.tid}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (item.thumbnailUrl.isNullOrBlank() && !item.summarySnippet.isNullOrBlank()) {
                    Text(
                        text = item.summarySnippet,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun formatVisitTimestamp(visitedAtMs: Long): String {
    val nowCal = Calendar.getInstance()
    val targetCal = Calendar.getInstance().apply { timeInMillis = visitedAtMs }
    val timeText = SimpleDateFormat("HH:mm", Locale.US).format(Date(visitedAtMs))

    val sameYear = nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR)
    val dayDiff = nowCal.get(Calendar.DAY_OF_YEAR) - targetCal.get(Calendar.DAY_OF_YEAR)
    return when {
        sameYear && dayDiff == 0 -> "今天 $timeText"
        sameYear && dayDiff == 1 -> "昨天 $timeText"
        sameYear -> SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(visitedAtMs))
        else -> SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(visitedAtMs))
    }
}

private fun formatDateMenuEntry(visitDate: String, count: Int): String {
    val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    val yesterdayCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    val yesterdayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(yesterdayCal.time)
    val shortMd = if (visitDate.length >= 10) visitDate.substring(5, 10) else visitDate
    return when (visitDate) {
        todayStr -> "今天 ($shortMd) · ${count}条"
        yesterdayStr -> "昨天 ($shortMd) · ${count}条"
        else -> "$visitDate · ${count}条"
    }
}

private fun formatDateButtonLabel(visitDate: String): String {
    val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    val yesterdayCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    val yesterdayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(yesterdayCal.time)
    return when (visitDate) {
        todayStr -> "今天"
        yesterdayStr -> "昨天"
        else -> if (visitDate.length >= 10) visitDate.substring(5, 10) else visitDate
    }
}
