package com.tt66yy.reader.ui.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Precision
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.BtResourceItem
import com.tt66yy.reader.data.model.DetailMode
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.ui.theme.ThemeMode
import kotlinx.coroutines.launch

@Composable
fun Stage2DebugScreen(
    viewModel: Stage2DebugViewModel,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val copyToClipboard: (String, String) -> Unit = { label, text ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar("已复制 $label")
        }
    }

    LaunchedEffect(uiState.statusBanner) {
        val msg = uiState.statusBanner
        if (!msg.isNullOrBlank()) {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusBanner()
        }
    }

    if (uiState.activeDetailThread != null) {
        BackHandler { viewModel.closeThreadDetail() }
        ThreadDetailDebugView(
            thread = uiState.activeDetailThread!!,
            isLoading = uiState.isLoadingDetail,
            isLoadingMoreAuthorPages = uiState.isLoadingMoreAuthorPages,
            detail = uiState.threadDetail,
            snackbarHostState = snackbarHostState,
            onBack = viewModel::closeThreadDetail,
            onReload = { viewModel.openThreadDetail(uiState.activeDetailThread!!) },
            onLoadMoreAuthorPages = viewModel::loadMoreAuthorPages,
            onCopy = copyToClipboard,
        )
        return
    }

    var showAddDomainDialog by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 1. 顶部域名控制栏 + 主题切换
            DomainControlHeader(
                uiState = uiState,
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                onSelectDomain = viewModel::selectDomain,
                onOpenAddDomain = { showAddDomainDialog = true },
                onDiscoverMirrors = viewModel::discoverMirrors,
                onPing = viewModel::pingCurrentDomain,
            )

            // 2. 8 大版块横向切换条
            BoardSelectorRow(
                selectedBoard = uiState.selectedBoard,
                onSelectBoard = viewModel::selectBoard,
            )

            // 3. 模式切换（列表 / 单版块搜索）
            SubModeBar(
                selectedBoard = uiState.selectedBoard,
                subMode = uiState.subMode,
                onSwitchSubMode = viewModel::switchSubMode,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // 4. 内容区
            when (uiState.subMode) {
                DebugSubMode.BOARD_LIST -> BoardListDebugPane(
                    uiState = uiState,
                    onRefresh = {
                        viewModel.loadBoardPage(
                            board = uiState.selectedBoard,
                            page = uiState.boardPageResult?.currentPage ?: 1,
                            forceRefresh = true,
                        )
                    },
                    onPrevPage = {
                        val current = uiState.boardPageResult?.currentPage ?: 1
                        if (current > 1) {
                            viewModel.loadBoardPage(uiState.selectedBoard, current - 1, forceRefresh = false)
                        }
                    },
                    onNextPage = {
                        val current = uiState.boardPageResult?.currentPage ?: 1
                        viewModel.loadBoardPage(uiState.selectedBoard, current + 1, forceRefresh = false)
                    },
                    onClearCache = viewModel::clearPreviewCache,
                    onThreadClick = viewModel::openThreadDetail,
                )

                DebugSubMode.BOARD_SEARCH -> BoardSearchDebugPane(
                    uiState = uiState,
                    onKeywordChange = viewModel::updateSearchKeyword,
                    onSearch = { viewModel.executeSearch(1) },
                    onPrevPage = {
                        val current = uiState.searchResult?.currentPage ?: 1
                        if (current > 1) viewModel.executeSearch(current - 1)
                    },
                    onNextPage = {
                        val current = uiState.searchResult?.currentPage ?: 1
                        viewModel.executeSearch(current + 1)
                    },
                    onThreadClick = viewModel::openThreadDetail,
                )
            }
        }
    }

    if (showAddDomainDialog) {
        AddCustomDomainDialog(
            onDismiss = { showAddDomainDialog = false },
            onConfirm = { raw ->
                showAddDomainDialog = false
                viewModel.addCustomDomain(raw)
            },
        )
    }
}

@Composable
private fun DomainControlHeader(
    uiState: Stage2DebugUiState,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    onSelectDomain: (String) -> Unit,
    onOpenAddDomain: () -> Unit,
    onDiscoverMirrors: () -> Unit,
    onPing: () -> Unit,
) {
    var domainMenuExpanded by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "TT66YY · 阶段二解析调试",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                // 极简主题切换循环按钮
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable {
                            val next = when (themeMode) {
                                ThemeMode.SYSTEM -> ThemeMode.LIGHT
                                ThemeMode.LIGHT -> ThemeMode.DARK
                                ThemeMode.DARK -> ThemeMode.SYSTEM
                            }
                            onThemeModeChange(next)
                        },
                ) {
                    Text(
                        text = "主题:${themeMode.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            // 域名下拉 + 操作按钮行
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { domainMenuExpanded = true },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = uiState.domainState.activeBaseUrl,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "切换域名",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = domainMenuExpanded,
                        onDismissRequest = { domainMenuExpanded = false },
                    ) {
                        uiState.domainState.allAvailableDomains.forEach { domain ->
                            val isPermanent = domain == DomainState.PERMANENT_BASE_URL
                            val tag = when {
                                isPermanent -> " [永久主站]"
                                domain in uiState.domainState.discoveredMirrors ||
                                    domain in DomainState.DEFAULT_MIRRORS -> " [镜像]"
                                else -> " [自定义]"
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "$domain$tag",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (domain == uiState.domainState.activeBaseUrl) {
                                            FontWeight.Bold
                                        } else {
                                            FontWeight.Normal
                                        },
                                    )
                                },
                                onClick = {
                                    domainMenuExpanded = false
                                    onSelectDomain(domain)
                                },
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("手动输入备用域名…", style = MaterialTheme.typography.bodySmall) },
                            leadingIcon = {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            onClick = {
                                domainMenuExpanded = false
                                onOpenAddDomain()
                            },
                        )
                    }
                }

                OutlinedButton(
                    onClick = onDiscoverMirrors,
                    enabled = !uiState.isDiscoveringMirrors,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    if (uiState.isDiscoveringMirrors) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Text("抓镜像", style = MaterialTheme.typography.labelSmall)
                    }
                }

                OutlinedButton(
                    onClick = onPing,
                    enabled = !uiState.isPinging,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    if (uiState.isPinging) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("测速", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // 测速或镜像抓取实时状态行
            val ping = uiState.lastPingResult
            val mirror = uiState.lastMirrorResult
            if (ping != null || mirror != null) {
                val statusText = buildString {
                    if (ping != null) {
                        append(
                            if (ping.reachable) {
                                "测速: HTTP ${ping.httpStatusCode} · ${ping.durationMs}ms · ${ping.detectedCharset}"
                            } else {
                                "测速失败: ${ping.errorMessage ?: "HTTP ${ping.httpStatusCode}"}"
                            },
                        )
                    }
                    if (mirror != null) {
                        if (isNotEmpty()) append(" | ")
                        if (mirror.discoveredDomains.isNotEmpty()) {
                            append(mirror.hopSummary ?: "镜像: ${mirror.discoveredDomains.size}个")
                            mirror.updatedHint?.let { append(" ($it)") }
                        } else {
                            append(mirror.hopSummary ?: "镜像抓取失败: ${mirror.errorMessage}")
                        }
                    }
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BoardSelectorRow(
    selectedBoard: BoardType,
    onSelectBoard: (BoardType) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(BoardType.entries, key = { it.fid }) { board ->
            FilterChip(
                selected = board == selectedBoard,
                onClick = { onSelectBoard(board) },
                label = {
                    Text(
                        text = "${board.displayName}(${board.fid})",
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
            )
        }
    }
}

@Composable
private fun SubModeBar(
    selectedBoard: BoardType,
    subMode: DebugSubMode,
    onSwitchSubMode: (DebugSubMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DebugSubMode.entries.forEach { mode ->
                val selected = mode == subMode
                Surface(
                    shape = CircleShape,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { onSwitchSubMode(mode) },
                ) {
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
        }

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Text(
                text = "模式: ${selectedBoard.detailMode.label}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun BoardListDebugPane(
    uiState: Stage2DebugUiState,
    onRefresh: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onClearCache: () -> Unit,
    onThreadClick: (ThreadSummary) -> Unit,
) {
    val pageResult = uiState.boardPageResult

    Column(modifier = Modifier.fillMaxSize()) {
        if (uiState.isLoadingBoard) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        // 简明诊断条
        if (pageResult != null) {
            val d = pageResult.diagnostics
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val cacheTag = if (uiState.isBoardFromMemoryCache) " [内存秒开]" else ""
                        Text(
                            text = "耗时 ${d.fetchDurationMs}+${d.parseDurationMs}ms$cacheTag | ${d.detectedCharset.ifBlank { "-" }}(${d.charsetSource}) | 跳过置顶 ${pageResult.skippedPinnedCount} 条 | 解析 ${pageResult.threads.size} 条 | 第 ${pageResult.currentPage}/${pageResult.totalPages} 页",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!d.failoverNotice.isNullOrBlank()) {
                            Text(
                                text = "自动切换: ${d.failoverNotice}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (!d.errorMessage.isNullOrBlank()) {
                            Text(
                                text = "错误: ${d.errorMessage}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    IconButton(onClick = onRefresh, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val threads = pageResult?.threads.orEmpty()
            if (threads.isEmpty() && !uiState.isLoadingBoard) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = pageResult?.diagnostics?.errorMessage
                                ?: "暂无帖子数据，请切换可用镜像或点击刷新",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(threads, key = { it.tid }) { thread ->
                    ThreadDebugCard(
                        thread = thread,
                        detailMode = uiState.selectedBoard.detailMode,
                        preview = uiState.previews[thread.tid],
                        onClick = { onThreadClick(thread) },
                    )
                }
            }
        }

        // 底部分页与清缓存栏
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onPrevPage,
                        enabled = !uiState.isLoadingBoard && (pageResult?.currentPage ?: 1) > 1,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text("上一页", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onNextPage,
                        enabled = !uiState.isLoadingBoard && (pageResult?.hasNextPage == true),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text("下一页", style = MaterialTheme.typography.labelMedium)
                    }
                }

                TextButton(
                    onClick = onClearCache,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("清空预览缓存", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun ThreadDebugCard(
    thread: ThreadSummary,
    detailMode: DetailMode,
    preview: ThreadPreview?,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = thread.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${thread.author} · ${thread.postDate.ifBlank { "-" }} · 回复 ${thread.replyCount} · tid:${thread.tid}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                if (preview != null) {
                    val badgeText = if (preview.isFreshlyFetched) "[实时]" else "[缓存]"
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (preview.isFreshlyFetched) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                    )
                }
            }

            // 异步预览区
            if (preview != null) {
                val showImages = detailMode != DetailMode.TEXT_READER && preview.previewImages.isNotEmpty()
                if (showImages) {
                    val context = LocalContext.current
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        preview.previewImages.take(4).forEachIndexed { idx, imgUrl ->
                            val thumbRequest = remember(imgUrl) {
                                ImageRequest.Builder(context)
                                    .data(imgUrl)
                                    .size(320, 320)
                                    .precision(Precision.INEXACT)
                                    .build()
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1.1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            ) {
                                AsyncImage(
                                    model = thumbRequest,
                                    contentDescription = "预览图 ${idx + 1}",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                if (idx == preview.previewImages.take(4).lastIndex && preview.totalImageCount > 0) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.65f),
                                        shape = RoundedCornerShape(topStart = 6.dp),
                                        modifier = Modifier.align(Alignment.BottomEnd),
                                    ) {
                                        Text(
                                            text = "共${preview.totalImageCount}图",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                            }
                        }
                        repeat((4 - preview.previewImages.size).coerceAtLeast(0)) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                } else if (preview.textSummary.isNotBlank()) {
                    Text(
                        text = preview.textSummary,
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

@Composable
private fun BoardSearchDebugPane(
    uiState: Stage2DebugUiState,
    onKeywordChange: (String) -> Unit,
    onSearch: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onThreadClick: (ThreadSummary) -> Unit,
) {
    val result = uiState.searchResult

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "锁定单版块: ${uiState.selectedBoard.displayName} (fid=${uiState.selectedBoard.fid}) | 强制排序: orderway=postdate&asc=desc",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = uiState.searchKeyword,
                onValueChange = onKeywordChange,
                placeholder = { Text("输入关键词（仅搜当前版块）", style = MaterialTheme.typography.bodySmall) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onSearch,
                enabled = !uiState.isSearching && uiState.searchKeyword.isNotBlank(),
            ) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("搜索")
            }
        }

        if (uiState.isSearching) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (result != null) {
            val d = result.diagnostics
            Text(
                text = "结果 ${result.threads.size} 条 | 第 ${result.currentPage}/${result.totalPages} 页 | sid=${result.searchSessionId ?: "-"} | HTTP ${d.httpStatusCode} · ${d.fetchDurationMs}ms · ${d.detectedCharset}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!result.siteNotice.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "站点提示：${result.siteNotice}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(result.threads, key = { it.tid }) { thread ->
                    ThreadDebugCard(
                        thread = thread,
                        detailMode = uiState.selectedBoard.detailMode,
                        preview = null,
                        onClick = { onThreadClick(thread) },
                    )
                }
                item {
                    CollapsibleDiagnosticsCard(diagnostics = result.diagnostics)
                }
            }

            if (result.threads.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onPrevPage,
                        enabled = !uiState.isSearching && result.currentPage > 1,
                    ) {
                        Text("上一页")
                    }
                    OutlinedButton(
                        onClick = onNextPage,
                        enabled = !uiState.isSearching && result.hasNextPage,
                    ) {
                        Text("下一页")
                    }
                }
            }
        }
    }
}

@Composable
private fun ThreadDetailDebugView(
    thread: ThreadSummary,
    isLoading: Boolean,
    isLoadingMoreAuthorPages: Boolean,
    detail: ThreadDetail?,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onLoadMoreAuthorPages: () -> Unit,
    onCopy: (String, String) -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 顶部导航条
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 1.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = detail?.title?.ifBlank { thread.title } ?: thread.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val modeLabel = detail?.detailMode?.label ?: BoardType.fromFid(thread.fid).detailMode.label
                        Text(
                            text = "tid=${thread.tid} | fid=${thread.fid} | $modeLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onReload) {
                        Icon(Icons.Default.Refresh, contentDescription = "重新抓取")
                    }
                }
            }

            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (detail == null && isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (detail != null) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 通用元信息卡片
                    item {
                        DetailMetaCard(detail = detail)
                    }

                    // BT 下载区卡片（模态三）
                    if (detail.detailMode == DetailMode.BT_DOWNLOAD) {
                        item {
                            Text(
                                text = "BT 资源提取（共 ${detail.btResources.size} 条）",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (detail.btResources.isEmpty()) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = "未在首楼提取到 rmdown 链接（可展开底部原始诊断排查）",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(detail.btResources) { index, item ->
                                BtResourceDebugCard(
                                    index = index + 1,
                                    item = item,
                                    onCopy = onCopy,
                                )
                            }
                        }
                    }

                    // 文学/技术只看楼主正文（模态二）或看图简短说明（去噪后为空则直接隐藏）
                    if (detail.stitchedText.isNotBlank()) {
                        item {
                            val sectionTitle = if (detail.detailMode == DetailMode.TEXT_READER) {
                                "只看楼主无缝拼接正文（${detail.authorFloorCount} 楼 · ${detail.paragraphs.size} 段 · 约 ${detail.stitchedText.length} 字）"
                            } else {
                                "楼主文字说明"
                            }
                            Text(
                                text = sectionTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        item {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = detail.stitchedText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }

                    // 只看楼主按需续载按钮（每次 +5 页）
                    if (detail.detailMode == DetailMode.TEXT_READER && detail.hasMoreAuthorPages) {
                        item {
                            Button(
                                onClick = onLoadMoreAuthorPages,
                                enabled = !isLoadingMoreAuthorPages,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (isLoadingMoreAuthorPages) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("正在续载后续章节…")
                                } else {
                                    Text("继续加载后续章节（+5 页，当前第 ${detail.loadedAuthorPages}/${detail.totalAuthorPages} 页）")
                                }
                            }
                        }
                    }

                    // 图片列表（纯看图 / BT 预览图 / 文学技术贴穿插图）
                    if (detail.images.isNotEmpty()) {
                        item {
                            Text(
                                text = "正文图片直链（共 ${detail.images.size} 张，点击可复制原链）",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        itemsIndexed(detail.images) { index, imgUrl ->
                            DebugImageCard(
                                index = index + 1,
                                imageUrl = imgUrl,
                                onCopyUrl = { onCopy("图片原链", imgUrl) },
                            )
                        }
                    }

                    // 底部可折叠原始诊断信息
                    item {
                        CollapsibleDiagnosticsCard(diagnostics = detail.diagnostics)
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailMetaCard(detail: ThreadDetail) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = detail.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "楼主: ${detail.author} | uid(authorid): ${detail.authorUid ?: "未提取"} | Posted: ${detail.postDate.ifBlank { "-" }}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (detail.detailMode == DetailMode.TEXT_READER) {
                val modeTag = if (detail.usedFallbackAuthorFilter) "常规分页降级筛选" else "toread=2 通道"
                Text(
                    text = "通道: $modeTag | 已拼接 ${detail.authorFloorCount} 楼 (${detail.loadedAuthorPages}/${detail.totalAuthorPages} 页${if (detail.hasMoreAuthorPages) "，可续载" else ""}) | 剔除引用框: ${detail.removedQuoteCount} 次",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Text(
                    text = "提取图片: ${detail.images.size} 张 | BT资源: ${detail.btResources.size} 条 | 剔除引用框: ${detail.removedQuoteCount} 次",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun BtResourceDebugCard(
    index: Int,
    item: BtResourceItem,
    onCopy: (String, String) -> Unit,
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "#$index ${item.torrentFileName}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "安全归档名: ${item.safeTorrentFileName}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
            Text(
                text = "rmdown: ${item.rmdownUrl}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "离线磁力: ${item.offlineMagnet ?: "hash 长度不足 43，无法离线派生"}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onCopy("rmdown 链接", item.rmdownUrl) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("复制 rmdown", style = MaterialTheme.typography.labelSmall)
                }
                if (!item.offlineMagnet.isNullOrBlank()) {
                    Button(
                        onClick = { onCopy("离线磁力链接", item.offlineMagnet) },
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
    }
}

@Composable
private fun DebugImageCard(
    index: Int,
    imageUrl: String,
    onCopyUrl: () -> Unit,
) {
    var loadStatus by remember(imageUrl) { mutableStateOf("加载中…") }

    Card(
        onClick = onCopyUrl,
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            AsyncImage(
                model = imageUrl,
                contentDescription = "图片 $index",
                contentScale = ContentScale.FillWidth,
                onState = { state ->
                    loadStatus = when (state) {
                        is AsyncImagePainter.State.Success -> "加载成功"
                        is AsyncImagePainter.State.Error -> "加载失败: ${state.result.throwable.message ?: "unknown"}"
                        is AsyncImagePainter.State.Loading -> "加载中…"
                        AsyncImagePainter.State.Empty -> "空"
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 420.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            )
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "#$index [$loadStatus]",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (loadStatus.startsWith("加载失败")) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
                Text(
                    text = imageUrl,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CollapsibleDiagnosticsCard(diagnostics: NetworkDiagnostics) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { expanded = !expanded },
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "原始诊断信息（HTTP ${diagnostics.httpStatusCode} · ${diagnostics.detectedCharset} · ${diagnostics.fetchDurationMs}+${diagnostics.parseDurationMs}ms）",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                )
            }

            if (expanded) {
                HorizontalDivider()
                val text = buildString {
                    appendLine("Request URL: ${diagnostics.requestUrl}")
                    appendLine("Final URL:   ${diagnostics.finalUrl}")
                    appendLine("HTTP Status: ${diagnostics.httpStatusCode}")
                    appendLine("Charset:     ${diagnostics.detectedCharset} (${diagnostics.charsetSource})")
                    appendLine("Duration:    fetch=${diagnostics.fetchDurationMs}ms, parse=${diagnostics.parseDurationMs}ms")
                    appendLine("Body Size:   ${diagnostics.contentLengthBytes} bytes")
                    if (!diagnostics.failoverNotice.isNullOrBlank()) {
                        appendLine("Failover:    ${diagnostics.failoverNotice}")
                    }
                    if (!diagnostics.errorMessage.isNullOrBlank()) {
                        appendLine("Error:       ${diagnostics.errorMessage}")
                    }
                    if (diagnostics.htmlSnippet.isNotBlank()) {
                        appendLine("HTML Snippet:")
                        append(diagnostics.htmlSnippet)
                    }
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AddCustomDomainDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("手动添加备用域名") },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("例如 ce.xxx.info 或 https://...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(input) },
                enabled = input.isNotBlank(),
            ) {
                Text("保存并切换")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
