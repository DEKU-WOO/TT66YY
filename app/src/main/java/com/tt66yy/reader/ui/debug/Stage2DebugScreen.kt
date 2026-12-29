package com.tt66yy.reader.ui.debug

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import com.tt66yy.reader.BuildConfig
import com.tt66yy.reader.data.local.AppLogger
import com.tt66yy.reader.data.local.HistoryEntity
import com.tt66yy.reader.data.local.ThumbnailStore
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.BtResourceItem
import com.tt66yy.reader.data.model.DetailMode
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.NetworkDiagnostics
import com.tt66yy.reader.data.model.ReaderChunk
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.network.BtDownloadStage
import com.tt66yy.reader.data.repository.T66yRepository
import com.tt66yy.reader.data.update.DownloadProgress
import com.tt66yy.reader.ui.theme.ThemeMode
import com.tt66yy.reader.ui.theme.resolveDarkTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Composable
fun Stage2DebugScreen(
    viewModel: Stage2DebugViewModel,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val toastState = rememberDreamyToastState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current

    // 为 9 大版块各自持久化独立 LazyListState，点进帖子详情再返回时 100% 保持精确滚动位置
    val boardListStates = remember {
        BoardType.entries.associateWith { LazyListState() }
    }
    // 顶部横向版块栏 LazyListState 提升至详情分支最外层，跨越详情页打开与返回全过程不归零
    val boardRowListState = remember { LazyListState() }

    // 测量顶部控制区域（版块标签行正上方）底边高度，用于悬浮底部弹窗红线精准限高
    var topHeaderBottomPx by remember { mutableFloatStateOf(0f) }
    var showAddDomainDialog by remember { mutableStateOf(false) }
    var showHashSearchSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showWebViewLoginDialog by remember { mutableStateOf(false) }

    val copyToClipboard: (String, String) -> Unit = { label, text ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        toastState.show("已复制 $label", DreamyToastIcon.SUCCESS)
    }

    LaunchedEffect(uiState.statusBanner) {
        val msg = uiState.statusBanner
        if (!msg.isNullOrBlank()) {
            toastState.show(msg)
            viewModel.clearStatusBanner()
        }
    }

    if (uiState.activeDetailThread != null) {
        BackHandler { viewModel.closeThreadDetail() }
        ThreadDetailDebugView(
            thread = uiState.activeDetailThread!!,
            isBookmarked = uiState.isActiveDetailBookmarked,
            isLoading = uiState.isLoadingDetail,
            isLoadingMoreAuthorPages = uiState.isLoadingMoreAuthorPages,
            isRestoringReadingPosition = uiState.isRestoringReadingPosition,
            savedReadingProgress = uiState.activeTextReadingProgress,
            detail = uiState.threadDetail,
            readerChunks = uiState.readerChunks,
            btDownloadStages = uiState.btDownloadStages,
            onBack = viewModel::closeThreadDetail,
            onToggleBookmark = viewModel::toggleActiveDetailBookmark,
            onReload = { viewModel.openThreadDetail(uiState.activeDetailThread!!, forceReload = true) },
            onLoadNextTextBatch = viewModel::loadNextTextBatch,
            onSaveReadingProgress = viewModel::saveTextReadingProgress,
            onDownloadBt = viewModel::downloadBtTorrent,
            onSaveGalleryImage = { imgUrl, title, idx ->
                viewModel.saveGalleryImage(imgUrl, title, idx)
            },
            onAuthorClick = viewModel::openAuthorThreadsSheet,
            onCopy = copyToClipboard,
            onShowToast = { msg, icon -> toastState.show(msg, icon) },
        )

        val sheetAuthor = uiState.authorSheetAuthor
        if (!sheetAuthor.isNullOrBlank()) {
            AuthorThreadsBottomSheet(
                author = sheetAuthor,
                threads = uiState.authorThreads,
                previews = uiState.authorPreviews,
                thumbnailStore = viewModel.thumbnailStore,
                availableThumbnailTids = uiState.availableThumbnailTids,
                isSearching = uiState.isAuthorSearching,
                isLoadingMore = uiState.isAuthorLoadingMore,
                hasMore = uiState.authorSearchHasMore,
                notice = uiState.authorSearchNotice,
                onDismiss = viewModel::closeAuthorThreadsSheet,
                onLoadMore = viewModel::loadMoreAuthorThreads,
                onThreadClick = { clicked ->
                    val targetBoard = BoardType.findByFidOrNull(clicked.fid) ?: BoardType.LITERATURE
                    if (targetBoard != uiState.selectedBoard) {
                        scope.launch {
                            boardListStates[targetBoard]?.scrollToItem(0)
                            val targetIdx = BoardType.entries.indexOf(targetBoard).coerceAtLeast(0)
                            boardRowListState.scrollToItem(targetIdx)
                        }
                    }
                    viewModel.openThreadFromAuthorSheet(clicked)
                },
            )
        }
        DreamyToastHost(state = toastState, bottomOffset = 20.dp)
        return
    }

    val currentListState = boardListStates.getValue(uiState.selectedBoard)
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val pagerState = rememberPagerState(
        initialPage = if (uiState.subMode == DebugSubMode.BOARD_SEARCH) 1 else 0,
        pageCount = { 2 },
    )

    // 版内搜索页分级返回保护：已有搜索结果/搜索中时先清空关键词并重置结果，再按一次才切回同版块列表页
    BackHandler(enabled = pagerState.currentPage == 1) {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        if (uiState.searchResult != null || uiState.isSearching) {
            viewModel.clearSearchState()
            toastState.show("已清空搜索结果，再按一次返回列表", DreamyToastIcon.INFO)
        } else {
            scope.launch { pagerState.animateScrollToPage(0) }
        }
    }

    // 版块列表最顶层根状态：2 秒内二次返回退出 App，不干扰详情页/弹窗/搜索页返回逻辑
    var lastBackPressAtMs by remember { mutableLongStateOf(0L) }
    val isRootBoardListState = pagerState.currentPage == 0 &&
        !showHashSearchSheet &&
        !showSettingsSheet &&
        !showHistorySheet &&
        !showAddDomainDialog &&
        !showWebViewLoginDialog
    BackHandler(enabled = isRootBoardListState) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBackPressAtMs <= 2000L) {
            (context as? Activity)?.finish()
        } else {
            lastBackPressAtMs = now
            toastState.show("再按一次返回退出应用", DreamyToastIcon.INFO)
        }
    }

    // 手势滑动或代码切换 pagerState 时双向同步 ViewModel.subMode；向列表页滑动时立即收起输入法防闪烁
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                val targetMode = if (page == 1) DebugSubMode.BOARD_SEARCH else DebugSubMode.BOARD_LIST
                if (targetMode == DebugSubMode.BOARD_LIST) {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                }
                if (uiState.subMode != targetMode) {
                    viewModel.switchSubMode(targetMode)
                }
            }
    }

    // 监听 targetPage：只要开始向列表页滑回即刻收起键盘，避免平移过程中键盘闪烁卡顿
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.targetPage }
            .distinctUntilChanged()
            .collect { targetPage ->
                if (targetPage == 0) {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                }
            }
    }

    // 切换不同版块时立即归位到列表页（维持原有切版块重置搜索逻辑）
    LaunchedEffect(uiState.selectedBoard) {
        if (pagerState.currentPage != 0) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            pagerState.scrollToPage(0)
        }
    }

    val openSettingsAction: () -> Unit = {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        viewModel.refreshCacheDashboard()
        viewModel.verifyLoginStatus()
        viewModel.refreshLogSummary()
        showSettingsSheet = true
    }
    val openHistoryAction: () -> Unit = {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        showHistorySheet = true
    }
    val openHashSearchAction: () -> Unit = {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        viewModel.resetHashSearchState()
        viewModel.warmupHashSearchForm()
        showHashSearchSheet = true
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 1. 顶部域名控制栏 + 主题切换（底色向上完整延伸覆盖系统状态栏，消除顶部三层色差）
            DomainControlHeader(
                uiState = uiState,
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                onSelectDomain = viewModel::selectDomain,
                onOpenAddDomain = { showAddDomainDialog = true },
                onDiscoverMirrors = viewModel::discoverMirrors,
                onPing = viewModel::pingCurrentDomain,
                modifier = Modifier.onGloballyPositioned { coords ->
                    topHeaderBottomPx = coords.positionInRoot().y + coords.size.height
                },
            )

            // 2. 9 大版块横向切换条（状态提升至最外层，详情返回严格保持原滚动偏移）
            BoardSelectorRow(
                selectedBoard = uiState.selectedBoard,
                listState = boardRowListState,
                onSelectBoard = { targetBoard ->
                    if (targetBoard != uiState.selectedBoard) {
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                        scope.launch { boardListStates[targetBoard]?.scrollToItem(0) }
                        viewModel.selectBoard(targetBoard)
                    }
                },
            )

            // 3. 共轨分段滑块胶囊（版块列表 ↔ 版内搜索，与 HorizontalPager 实时跟手联动）
            val tabProgress = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
            SubModeBar(
                progress = tabProgress,
                isDarkTheme = resolveDarkTheme(themeMode),
                onSwitchSubMode = { mode ->
                    val targetPage = if (mode == DebugSubMode.BOARD_SEARCH) 1 else 0
                    if (targetPage == 0) {
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                    }
                    scope.launch { pagerState.animateScrollToPage(targetPage) }
                },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // 4. 零重载平移容器：同版块内「版块列表 ↔ 版内搜索」常驻组合状态，切换不重载不丢滚动位置
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) { page ->
                if (page == 0) {
                    BoardListDebugPane(
                        uiState = uiState,
                        listState = currentListState,
                        thumbnailStore = viewModel.thumbnailStore,
                        onViewportChanged = viewModel::onListViewportChanged,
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
                                scope.launch { currentListState.scrollToItem(0) }
                                viewModel.loadBoardPage(uiState.selectedBoard, current - 1, forceRefresh = false)
                            }
                        },
                        onNextPage = {
                            val current = uiState.boardPageResult?.currentPage ?: 1
                            scope.launch { currentListState.scrollToItem(0) }
                            viewModel.loadBoardPage(uiState.selectedBoard, current + 1, forceRefresh = false)
                        },
                        onOpenHashSearch = openHashSearchAction,
                        onOpenHistory = openHistoryAction,
                        onOpenSettings = openSettingsAction,
                        onThreadClick = { thread -> viewModel.openThreadDetail(thread) },
                    )
                } else {
                    BoardSearchDebugPane(
                        uiState = uiState,
                        isSettledOnSearchPage = pagerState.settledPage == 1,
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
                        onOpenHashSearch = openHashSearchAction,
                        onOpenHistory = openHistoryAction,
                        onOpenSettings = openSettingsAction,
                        onThreadClick = { thread ->
                            focusManager.clearFocus(force = true)
                            keyboardController?.hide()
                            viewModel.openThreadDetail(thread)
                        },
                    )
                }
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

    if (showHashSearchSheet) {
        val screenHeightDp = configuration.screenHeightDp.dp
        val lockedMaxSheetHeightDp = remember(showHashSearchSheet) {
            val topHeaderBottomDp = with(density) { topHeaderBottomPx.toDp() }
            (screenHeightDp - topHeaderBottomDp).coerceAtLeast(320.dp)
        }

        HashSearchBottomSheet(
            isSearching = uiState.isHashSearching,
            result = uiState.hashSearchResult,
            downloadStages = uiState.hashSearchDownloadStages,
            toastState = toastState,
            maxSheetHeightDp = lockedMaxSheetHeightDp,
            onSearch = viewModel::searchByHash,
            onDownloadBt = viewModel::downloadHashBtTorrent,
            onCopyMagnet = { magnet -> copyToClipboard("磁力链接", magnet) },
            onDismiss = { showHashSearchSheet = false },
        )
    }

    if (showHistorySheet) {
        val screenHeightDp = configuration.screenHeightDp.dp
        val lockedMaxSheetHeightDp = remember(showHistorySheet) {
            val topHeaderBottomDp = with(density) { topHeaderBottomPx.toDp() }
            (screenHeightDp - topHeaderBottomDp).coerceAtLeast(320.dp)
        }

        HistoryBottomSheet(
            items = uiState.historyItems,
            availableDates = uiState.availableHistoryDates,
            selectedFid = uiState.historyFilterFid,
            selectedDate = uiState.historyFilterDate,
            maxSheetHeightDp = lockedMaxSheetHeightDp,
            onSelectFid = viewModel::setHistoryFilterFid,
            onSelectDate = viewModel::setHistoryFilterDate,
            onResetFilters = viewModel::resetHistoryFilters,
            onItemClick = { historyItem ->
                showHistorySheet = false
                viewModel.openThreadFromHistory(historyItem)
            },
            onDeleteItem = viewModel::deleteHistoryItem,
            onClearAll = viewModel::clearAllHistory,
            onDismiss = { showHistorySheet = false },
        )
    }

    if (showSettingsSheet) {
        val screenHeightDp = configuration.screenHeightDp.dp
        val lockedMaxSheetHeightDp = remember(showSettingsSheet) {
            val topHeaderBottomDp = with(density) { topHeaderBottomPx.toDp() }
            (screenHeightDp - topHeaderBottomDp).coerceAtLeast(320.dp)
        }

        SettingsBottomSheet(
            state = uiState.settingsSheet,
            maxSheetHeightDp = lockedMaxSheetHeightDp,
            onDismiss = { showSettingsSheet = false },
            onImportCookieLogin = viewModel::importCookieLogin,
            onOpenWebViewLogin = { showWebViewLoginDialog = true },
            onLogout = viewModel::logoutT66y,
            onTestWebDav = viewModel::saveAndTestWebDav,
            onSelectRetentionDays = viewModel::setCacheRetentionDays,
            onSelectImageCacheMaxMb = viewModel::setImageCacheMaxMb,
            onCleanExpiredOnly = viewModel::cleanExpiredCacheOnly,
            onClearAllCache = viewModel::clearAllCaches,
            onCopyLogs = {
                val logText = AppLogger.buildClipboardLogText()
                copyToClipboard("崩溃与运行日志", logText)
            },
            onExportLogs = { viewModel.exportLogsToDownloads(context) },
            onClearLogs = viewModel::clearAllLogs,
            onCheckUpdate = viewModel::checkForUpdatesManual,
            onSetAutoCheckUpdate = viewModel::setAutoCheckUpdate,
            onSetUseMirror = viewModel::setUseMirror,
            onSetSelectedMirror = viewModel::setSelectedMirror,
            onSetCustomMirrorPrefix = viewModel::setCustomMirrorPrefix,
        )
    }

    val pendingUpdate = uiState.pendingUpdateRelease
    if (pendingUpdate != null) {
        DreamyConfirmDialog(
            title = "发现新版本 ${pendingUpdate.tagName}",
            message = "当前：${BuildConfig.BUILD_VERSION_LABEL}\n加速源：${uiState.settingsSheet.updateConfig.activeMirrorDisplayName()}\n\n${pendingUpdate.releaseNotes}",
            confirmText = "立即更新",
            dismissText = "稍后",
            onConfirm = {
                viewModel.startDownloadAndInstallUpdate(context, pendingUpdate)
            },
            onDismiss = viewModel::dismissPendingUpdate,
        )
    }

    if (uiState.settingsSheet.isDownloadingUpdate && !showSettingsSheet) {
        UpdateDownloadProgressDialog(progress = uiState.settingsSheet.updateDownloadProgress)
    }

    if (showWebViewLoginDialog) {
        WebViewLoginDialog(
            baseUrl = uiState.domainState.activeBaseUrl,
            effectiveUserAgent = uiState.settingsSheet.effectiveUserAgent,
            onDismiss = { showWebViewLoginDialog = false },
            onCookiesCaptured = { rawCookie ->
                showWebViewLoginDialog = false
                viewModel.onWebViewLoginCaptured(rawCookie)
            },
        )
    }

    if (!showHashSearchSheet) {
        DreamyToastHost(state = toastState, bottomOffset = 60.dp)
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
    modifier: Modifier = Modifier,
) {
    var domainMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "TT66YY · 青青河边草",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
            )

            val buildInfoTextStyle = TextStyle(
                fontSize = 8.sp,
                lineHeight = 8.sp,
                fontFeatureSettings = "tnum",
                platformStyle = PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = LineHeightStyle(
                    alignment = LineHeightStyle.Alignment.Center,
                    trim = LineHeightStyle.Trim.Both,
                ),
            )
            val buildInfoColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy((-1).dp, Alignment.CenterVertically),
            ) {
                Text(
                    text = BuildConfig.BUILD_VERSION_LABEL,
                    style = buildInfoTextStyle,
                    color = buildInfoColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = BuildConfig.BUILD_TIME,
                    style = buildInfoTextStyle,
                    color = buildInfoColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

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
                    maxLines = 1,
                    softWrap = false,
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
                val domainArrowRotation by animateFloatAsState(
                    targetValue = if (domainMenuExpanded) 180f else 0f,
                    label = "domainAnchorArrowRotation",
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .clip(CircleShape)
                        .clickable { domainMenuExpanded = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = uiState.domainState.activeBaseUrl,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = "切换域名",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier
                                .size(18.dp)
                                .graphicsLayer { rotationZ = domainArrowRotation },
                        )
                    }
                }

                DreamyAnchorMenu(
                    expanded = domainMenuExpanded,
                    onDismissRequest = { domainMenuExpanded = false },
                ) {
                    uiState.domainState.allAvailableDomains.forEach { domain ->
                        val isPermanent = domain == DomainState.PERMANENT_BASE_URL
                        val tag = when {
                            isPermanent -> "永久主站"
                            domain in uiState.domainState.discoveredMirrors -> "镜像"
                            else -> "自定义"
                        }
                        DreamyAnchorMenuItem(
                            text = domain,
                            trailingText = tag,
                            selected = domain == uiState.domainState.activeBaseUrl,
                            onClick = {
                                domainMenuExpanded = false
                                onSelectDomain(domain)
                            },
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 3.dp, horizontal = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                    DreamyAnchorMenuItem(
                        text = "手动输入备用域名…",
                        selected = false,
                        leadingIcon = Icons.Default.Add,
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

        // 测速 / 抓镜像 / 故障转移单行调试提示：仅在触发更新后显示 10 秒，随后自动隐藏归还空间
        var showTopNotice by remember { mutableStateOf(false) }
        LaunchedEffect(uiState.topNoticeText, uiState.topNoticeToken) {
            if (uiState.topNoticeText.isNotBlank() && uiState.topNoticeToken > 0L) {
                showTopNotice = true
                delay(10_000L)
                showTopNotice = false
            } else {
                showTopNotice = false
            }
        }
        if (showTopNotice && uiState.topNoticeText.isNotBlank()) {
            Text(
                text = uiState.topNoticeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BoardSelectorRow(
    selectedBoard: BoardType,
    listState: LazyListState,
    onSelectBoard: (BoardType) -> Unit,
) {
    LazyRow(
        state = listState,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(BoardType.entries, key = { it.fid }) { board ->
            val selected = board == selectedBoard
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                border = if (selected) {
                    null
                } else {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onSelectBoard(board) },
            ) {
                Text(
                    text = board.shortTitle,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun SubModeBar(
    progress: Float,
    isDarkTheme: Boolean,
    onSwitchSubMode: (DebugSubMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 0.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Surface(
            shape = CircleShape,
            color = if (isDarkTheme) {
                MaterialTheme.colorScheme.surfaceContainerLow
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
            },
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier
                .width(188.dp)
                .height(34.dp),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(3.dp),
            ) {
                val tabWidth = maxWidth / 2
                Surface(
                    shape = CircleShape,
                    color = if (isDarkTheme) {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLowest
                    },
                    shadowElevation = if (isDarkTheme) 0.dp else 1.5.dp,
                    border = if (isDarkTheme) {
                        BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                    } else {
                        null
                    },
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = (tabWidth.toPx() * progress).roundToInt(),
                                y = 0,
                            )
                        }
                        .width(tabWidth)
                        .fillMaxHeight(),
                ) {}

                Row(modifier = Modifier.fillMaxSize()) {
                    DebugSubMode.entries.forEachIndexed { index, mode ->
                        val selected = if (index == 0) progress < 0.5f else progress >= 0.5f
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onSwitchSubMode(mode) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = mode.label,
                                fontSize = 13.sp,
                                lineHeight = 16.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                softWrap = false,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardListDebugPane(
    uiState: Stage2DebugUiState,
    listState: LazyListState,
    thumbnailStore: ThumbnailStore,
    onViewportChanged: (Int, Int) -> Unit,
    onRefresh: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onOpenHashSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onThreadClick: (ThreadSummary) -> Unit,
) {
    val pageResult = uiState.boardPageResult

    // 监听当前版块列表可见索引范围，驱动视口动态追随预取与 [未完成] 断点续传
    LaunchedEffect(listState, uiState.selectedBoard, pageResult?.currentPage, pageResult?.threads?.size) {
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) {
                -1 to -1
            } else {
                visible.first().index to visible.last().index
            }
        }
            .distinctUntilChanged()
            .collect { (firstIdx, lastIdx) ->
                if (firstIdx >= 0 && lastIdx >= firstIdx) {
                    onViewportChanged(firstIdx, lastIdx)
                }
            }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (uiState.isLoadingBoard) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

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
                            text = "耗时 ${d.fetchDurationMs}+${d.parseDurationMs}ms$cacheTag | ${d.detectedCharset.ifBlank { "-" }}(${d.charsetSource}) | 跳过置顶 ${pageResult.skippedPinnedCount} 条 | 解析 ${pageResult.threads.size} 条 | 第 ${pageResult.currentPage}/${pageResult.totalPages} 页 | ${uiState.selectedBoard.detailMode.label}",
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
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val threads = pageResult?.threads.orEmpty().distinctBy { it.tid }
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
                                ?: "暂无帖子数据，请点击「抓镜像」或切换可用域名后刷新",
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
                        thumbnailStore = thumbnailStore,
                        hasRoomThumbnail = thread.tid in uiState.availableThumbnailTids,
                        isInFlight = thread.tid in uiState.inFlightPreviewTids,
                        showCacheBadge = true,
                        isBookmarked = thread.tid in uiState.bookmarkedTids,
                        onClick = { onThreadClick(thread) },
                    )
                }
            }
        }

        BottomPaginationAndSettingsBar(
            prevEnabled = !uiState.isLoadingBoard && (pageResult?.currentPage ?: 1) > 1,
            nextEnabled = !uiState.isLoadingBoard && (pageResult?.hasNextPage == true),
            onPrevPage = onPrevPage,
            onNextPage = onNextPage,
            onOpenHashSearch = onOpenHashSearch,
            onOpenHistory = onOpenHistory,
            onOpenSettings = onOpenSettings,
        )
    }
}

@Composable
private fun BottomPaginationAndSettingsBar(
    prevEnabled: Boolean,
    nextEnabled: Boolean,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onOpenHashSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(
                    onClick = onPrevPage,
                    enabled = prevEnabled,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Text("上一页", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onNextPage,
                    enabled = nextEnabled,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Text("下一页", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(
                    onClick = onOpenHashSearch,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(13.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("番号", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onOpenHistory,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(13.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("历史", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onOpenSettings,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(13.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("设置", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
internal fun ThreadDebugCard(
    thread: ThreadSummary,
    detailMode: DetailMode,
    preview: ThreadPreview?,
    thumbnailStore: ThumbnailStore? = null,
    hasRoomThumbnail: Boolean = false,
    isInFlight: Boolean,
    showCacheBadge: Boolean,
    isBookmarked: Boolean = false,
    boardTag: String? = null,
    onClick: () -> Unit,
) {
    val showBookmarkIcon = detailMode == DetailMode.TEXT_READER && isBookmarked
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = thread.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (showBookmarkIcon) {
                    Icon(
                        imageVector = Icons.Rounded.Bookmark,
                        contentDescription = "已加书签",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(17.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val boardPrefix = if (!boardTag.isNullOrBlank()) "[$boardTag] · " else ""
                Text(
                    text = "$boardPrefix${thread.author} · ${thread.postDate.ifBlank { "-" }} · 回复 ${thread.replyCount} · tid:${thread.tid}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                if (showCacheBadge) {
                    val hasValidPreview = preview != null &&
                        (preview.textSummary.isNotBlank() || preview.previewImages.isNotEmpty())
                    val (badgeText, badgeColor) = when {
                        isInFlight -> "[抓取中]" to MaterialTheme.colorScheme.primary
                        hasValidPreview -> "[缓存]" to MaterialTheme.colorScheme.tertiary
                        else -> "[未完成]" to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeColor,
                    )
                }
            }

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
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1.1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            ) {
                                LocalThumbnailSlot(
                                    tid = thread.tid,
                                    slotIndex = idx,
                                    fallbackUrl = imgUrl,
                                    thumbnailStore = thumbnailStore,
                                    hasRoomThumbnail = hasRoomThumbnail,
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

/**
 * 列表 4 图预览槽位：
 * 1. 优先同步读取内存 LruCache（0ms 零闪烁）；
 * 2. 未命中时异步读取 Room 独立缩略图表并回填内存缓存；
 * 3. 尚未生成本地缩略图时优雅回退 Coil AsyncImage（限制长边上限 512px + Scale.FIT + Precision.INEXACT）兜底。
 */
private const val LIST_THUMBNAIL_MAX_EDGE_PX = 512

@Composable
private fun LocalThumbnailSlot(
    tid: String,
    slotIndex: Int,
    fallbackUrl: String,
    thumbnailStore: ThumbnailStore?,
    hasRoomThumbnail: Boolean,
    modifier: Modifier = Modifier,
) {
    val memoryBitmap = remember(tid, slotIndex, thumbnailStore) {
        thumbnailStore?.getFromMemory(tid, slotIndex)
    }
    val localBitmap by produceState(
        initialValue = memoryBitmap,
        key1 = tid,
        key2 = slotIndex,
        key3 = hasRoomThumbnail,
    ) {
        if (value == null && thumbnailStore != null) {
            value = thumbnailStore.loadThumbnailBitmap(tid, slotIndex)
        }
    }

    val resolved = localBitmap
    if (resolved != null) {
        Image(
            bitmap = resolved,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        val context = LocalContext.current
        val fallbackRequest = remember(fallbackUrl) {
            ImageRequest.Builder(context)
                .data(fallbackUrl)
                .size(LIST_THUMBNAIL_MAX_EDGE_PX, LIST_THUMBNAIL_MAX_EDGE_PX)
                .scale(Scale.FIT)
                .precision(Precision.INEXACT)
                .build()
        }
        AsyncImage(
            model = fallbackRequest,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}

@Composable
private fun BoardSearchDebugPane(
    uiState: Stage2DebugUiState,
    isSettledOnSearchPage: Boolean,
    onKeywordChange: (String) -> Unit,
    onSearch: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onOpenHashSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onThreadClick: (ThreadSummary) -> Unit,
) {
    val result = uiState.searchResult
    val searchFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    // 仅在平移完全停稳在搜索页、且当前输入框为空并尚无搜索结果时才自动聚焦弹键盘
    LaunchedEffect(isSettledOnSearchPage, uiState.selectedBoard) {
        if (isSettledOnSearchPage && uiState.searchKeyword.isEmpty() && uiState.searchResult == null) {
            delay(60L)
            runCatching {
                searchFocusRequester.requestFocus()
                keyboardController?.show()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 精简搜索条件提示条（单行不折行）
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${uiState.selectedBoard.shortTitle} (fid=${uiState.selectedBoard.fid}) | 排序: orderway=postdate&asc=desc",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }

            // 胶囊搜索框 + 右侧等高胶囊搜索按钮（统一 48.dp 高度与 CircleShape 全圆角）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (uiState.searchKeyword.isEmpty()) {
                            Text(
                                text = "输入关键词（仅搜当前版块）",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = uiState.searchKeyword,
                            onValueChange = onKeywordChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    keyboardController?.hide()
                                    onSearch()
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester),
                        )
                    }
                }

                Button(
                    onClick = {
                        keyboardController?.hide()
                        onSearch()
                    },
                    enabled = !uiState.isSearching && uiState.searchKeyword.isNotBlank(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                    modifier = Modifier.height(48.dp),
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
                    items(result.threads.distinctBy { it.tid }, key = { it.tid }) { thread ->
                        ThreadDebugCard(
                            thread = thread,
                            detailMode = uiState.selectedBoard.detailMode,
                            preview = null,
                            isInFlight = false,
                            showCacheBadge = false,
                            isBookmarked = thread.tid in uiState.bookmarkedTids,
                            onClick = { onThreadClick(thread) },
                        )
                    }
                    item {
                        CollapsibleDiagnosticsCard(diagnostics = result.diagnostics)
                    }
                }
            }
        }

        // 与列表页 100% 统一复用的底栏（上一页 / 下一页 / 番号 / 历史 / 设置）
        BottomPaginationAndSettingsBar(
            prevEnabled = !uiState.isSearching && (result?.currentPage ?: 1) > 1,
            nextEnabled = !uiState.isSearching && (result?.hasNextPage == true),
            onPrevPage = onPrevPage,
            onNextPage = onNextPage,
            onOpenHashSearch = onOpenHashSearch,
            onOpenHistory = onOpenHistory,
            onOpenSettings = onOpenSettings,
        )
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun ThreadDetailDebugView(
    thread: ThreadSummary,
    isBookmarked: Boolean,
    isLoading: Boolean,
    isLoadingMoreAuthorPages: Boolean,
    isRestoringReadingPosition: Boolean,
    savedReadingProgress: HistoryEntity?,
    detail: ThreadDetail?,
    readerChunks: List<ReaderChunk>,
    btDownloadStages: Map<String, BtDownloadStage>,
    onBack: () -> Unit,
    onToggleBookmark: () -> Unit,
    onReload: () -> Unit,
    onLoadNextTextBatch: () -> Unit,
    onSaveReadingProgress: (tid: String, fid: Int, percent: Int, chunkIndex: Int, scrollOffset: Int, loadedPages: Int) -> Unit,
    onDownloadBt: (BtResourceItem) -> Unit,
    onSaveGalleryImage: (imageUrl: String, threadTitle: String, imageIndex: Int) -> Unit,
    onAuthorClick: (String) -> Unit,
    onCopy: (String, String) -> Unit,
    onShowToast: (String, DreamyToastIcon) -> Unit,
) {
    val detailListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val latestOnSaveProgress by rememberUpdatedState(onSaveReadingProgress)
    val latestDetail by rememberUpdatedState(detail)

    val isTextReader = detail?.detailMode == DetailMode.TEXT_READER
    val isTrackableTextBoard = isTextReader && detail != null && T66yRepository.isTextProgressTrackableBoard(detail.fid)
    val latestChunkCount by rememberUpdatedState(readerChunks.size)

    // 每篇文学/技术帖进入时仅自动恢复一次位置；在恢复完成前禁止覆盖保存旧进度
    var hasRestoredPosition by remember(thread.tid) { mutableStateOf(false) }
    var restoredBannerPercent by remember(thread.tid) { mutableIntStateOf(0) }
    var showRestoredBanner by remember(thread.tid) { mutableStateOf(false) }

    val saveCurrentProgressNow: () -> Unit = {
        val currentDetail = latestDetail
        val chunkCount = latestChunkCount
        if (hasRestoredPosition &&
            currentDetail != null &&
            currentDetail.detailMode == DetailMode.TEXT_READER &&
            T66yRepository.isTextProgressTrackableBoard(currentDetail.fid) &&
            chunkCount > 0
        ) {
            val snapshot = captureTextReadingSnapshot(
                listState = detailListState,
                headerItemCount = READER_HEADER_ITEM_COUNT,
                chunkCount = chunkCount,
            )
            latestOnSaveProgress(
                currentDetail.tid,
                currentDetail.fid,
                snapshot.percent,
                snapshot.chunkIndex,
                snapshot.scrollOffset,
                currentDetail.loadedAuthorPages,
            )
        }
    }

    // 进入自动恢复与静默精准定位（仅文学区 fid=20 & 技术区 fid=7）
    LaunchedEffect(detail?.tid, isTrackableTextBoard, isRestoringReadingPosition, readerChunks.size) {
        if (!isTrackableTextBoard || detail == null || isRestoringReadingPosition || readerChunks.isEmpty() || hasRestoredPosition) {
            return@LaunchedEffect
        }
        val progress = savedReadingProgress
        val shouldRestore = progress != null &&
            ((progress.readProgressPercent ?: 0) > 0 || (progress.savedChunkIndex ?: 0) > 0)
        if (shouldRestore && progress != null) {
            val maxValidIndex = READER_HEADER_ITEM_COUNT + readerChunks.size - 1
            val savedIdx = progress.savedChunkIndex ?: 0
            val savedOffset = progress.savedScrollOffset ?: 0
            if (savedIdx in 0..maxValidIndex) {
                detailListState.scrollToItem(savedIdx, savedOffset.coerceAtLeast(0))
            } else {
                val pct = (progress.readProgressPercent ?: 0).coerceIn(0, 100)
                val fallbackIdx = (READER_HEADER_ITEM_COUNT + ((pct * (readerChunks.size - 1)) / 100))
                    .coerceIn(READER_HEADER_ITEM_COUNT, maxValidIndex)
                detailListState.scrollToItem(fallbackIdx, 0)
            }
            val displayPercent = (progress.readProgressPercent ?: captureTextReadingSnapshot(
                listState = detailListState,
                headerItemCount = READER_HEADER_ITEM_COUNT,
                chunkCount = readerChunks.size,
            ).percent).coerceIn(1, 100)
            restoredBannerPercent = displayPercent
            showRestoredBanner = true
        }
        hasRestoredPosition = true
    }

    // 底部恢复提示条 2.5 秒自动消失
    LaunchedEffect(showRestoredBanner, restoredBannerPercent) {
        if (showRestoredBanner) {
            delay(2500L)
            showRestoredBanner = false
        }
    }

    // 纯文阅读器：800ms 防抖采集纯百分比进度并落盘，隔离滚动状态零重组
    LaunchedEffect(detailListState, detail?.tid, isTrackableTextBoard, readerChunks.size, hasRestoredPosition) {
        if (!isTrackableTextBoard || detail == null || readerChunks.isEmpty() || !hasRestoredPosition) {
            return@LaunchedEffect
        }
        snapshotFlow {
            captureTextReadingSnapshot(
                listState = detailListState,
                headerItemCount = READER_HEADER_ITEM_COUNT,
                chunkCount = readerChunks.size,
            )
        }
            .distinctUntilChanged()
            .debounce(800L)
            .collect { snap ->
                val currentDetail = latestDetail ?: return@collect
                latestOnSaveProgress(
                    currentDetail.tid,
                    currentDetail.fid,
                    snap.percent,
                    snap.chunkIndex,
                    snap.scrollOffset,
                    currentDetail.loadedAuthorPages,
                )
            }
    }

    // 退出详情页或切后台/划掉进程时立即强制保存一次进度
    DisposableEffect(thread.tid) {
        onDispose { saveCurrentProgressNow() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        saveCurrentProgressNow()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 顶部导航条（底色向上完整延伸覆盖系统状态栏，消除色差）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .statusBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                val effectiveFid = detail?.fid ?: thread.fid
                val effectiveTid = detail?.tid ?: thread.tid
                val board = BoardType.fromFid(effectiveFid)
                val effectiveMode = detail?.detailMode ?: board.detailMode
                val showBookmarkButton = effectiveMode == DetailMode.TEXT_READER
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = if (showBookmarkButton) 0.dp else 8.dp),
                ) {
                    Text(
                        text = detail?.title?.ifBlank { thread.title } ?: thread.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "tid=$effectiveTid | ${board.shortTitle} fid=$effectiveFid | ${effectiveMode.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (showBookmarkButton) {
                    IconButton(onClick = onToggleBookmark) {
                        Icon(
                            imageVector = if (isBookmarked) {
                                Icons.Rounded.Bookmark
                            } else {
                                Icons.Rounded.BookmarkBorder
                            },
                            contentDescription = if (isBookmarked) "取消书签" else "加入书签",
                            tint = if (isBookmarked) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }

            if (isLoading || isRestoringReadingPosition) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (isRestoringReadingPosition) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "正在恢复上次阅读位置...",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            if (detail == null && isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (detail != null) {
                val baseBodyStyle = MaterialTheme.typography.bodyLarge
                val firstChunkTextStyle = remember(baseBodyStyle) {
                    baseBodyStyle.copy(
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.sp,
                        lineHeight = 23.sp,
                        textIndent = TextIndent(firstLine = 32.sp),
                        lineBreak = LineBreak.Simple,
                    )
                }
                val continuationChunkTextStyle = remember(baseBodyStyle) {
                    baseBodyStyle.copy(
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.sp,
                        lineHeight = 23.sp,
                        textIndent = TextIndent.None,
                        lineBreak = LineBreak.Simple,
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    val detailLazyList: @Composable () -> Unit = {
                        LazyColumn(
                            state = detailListState,
                            modifier = Modifier
                                .fillMaxSize()
                                .navigationBarsPadding(),
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = if (isTextReader) {
                                Arrangement.Top
                            } else {
                                Arrangement.spacedBy(10.dp)
                            },
                        ) {
                            // 通用元信息卡片（保留全量调试头；楼主名字扩大热区支持点击查发帖）
                            item(key = "detail_meta_card", contentType = "meta_card") {
                                DisableSelection {
                                    Box(modifier = Modifier.padding(bottom = if (isTextReader) 6.dp else 0.dp)) {
                                        DetailMetaCard(
                                            detail = detail,
                                            onAuthorClick = onAuthorClick,
                                        )
                                    }
                                }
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
                                            downloadStage = btDownloadStages[item.hash] ?: BtDownloadStage.IDLE,
                                            onDownloadBt = { onDownloadBt(item) },
                                            onCopy = onCopy,
                                        )
                                    }
                                }
                            }

                            // 文学/技术只看楼主正文（模态二：后台预计算安全切片 + LineBreak.Simple + 稳定 key/contentType 槽位复用）
                            if (isTextReader && readerChunks.isNotEmpty()) {
                                item(key = "reader_section_title", contentType = "section_title") {
                                    DisableSelection {
                                        val pendingSuffix = if (detail.pendingFloorCount > 0) {
                                            " · 本页余 ${detail.pendingFloorCount} 楼"
                                        } else {
                                            ""
                                        }
                                        Text(
                                            text = "只看楼主正文（已展示 ${detail.displayedFloorCount} 楼$pendingSuffix · ${detail.paragraphs.size} 段 · 约 ${detail.displayedCharCount} 字）",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(bottom = 6.dp),
                                        )
                                    }
                                }
                                items(
                                    items = readerChunks,
                                    key = { it.id },
                                    contentType = { "reader_paragraph" },
                                ) { chunk ->
                                    Text(
                                        text = chunk.text,
                                        style = if (chunk.isFirstChunkOfParagraph) {
                                            firstChunkTextStyle
                                        } else {
                                            continuationChunkTextStyle
                                        },
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(
                                                start = 4.dp,
                                                end = 4.dp,
                                                bottom = if (chunk.isLastChunkOfParagraph) 6.dp else 0.dp,
                                            ),
                                    )
                                }
                                item(key = "reader_footer", contentType = "reader_footer") {
                                    DisableSelection {
                                        if (isLoadingMoreAuthorPages) {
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
                                                    text = "正在加载下一页章节…",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        } else if (detail.pendingFloorCount > 0) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 10.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                FilledTonalButton(
                                                    onClick = onLoadNextTextBatch,
                                                    shape = CircleShape,
                                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                                                ) {
                                                    Text(
                                                        text = "继续阅读下一批（本地秒开 · 余 ${detail.pendingFloorCount} 楼）",
                                                        style = MaterialTheme.typography.labelLarge,
                                                    )
                                                }
                                            }
                                        } else if (detail.hasMoreAuthorPages) {
                                            val nextPage = detail.nextPageToLoad.coerceAtLeast(1)
                                            val displayTotalPages = maxOf(detail.totalAuthorPages, nextPage)
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 10.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                OutlinedButton(
                                                    onClick = onLoadNextTextBatch,
                                                    shape = CircleShape,
                                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                                                ) {
                                                    Text(
                                                        text = "加载下一页章节（第 $nextPage/$displayTotalPages 页）",
                                                        style = MaterialTheme.typography.labelLarge,
                                                    )
                                                }
                                            }
                                        } else {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 12.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Text(
                                                    text = "— 全文已加载完毕 —",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    textAlign = TextAlign.Center,
                                                )
                                                TextButton(
                                                    onClick = onReload,
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Refresh,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(15.dp),
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(
                                                        text = "刷新检查连载新楼层",
                                                        style = MaterialTheme.typography.labelMedium,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            } else if (detail.stitchedText.isNotBlank()) {
                                // 看图 / BT 楼主简短说明
                                item {
                                    Text(
                                        text = "楼主文字说明",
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

                            // 图片列表（纯看图支持右下角单图下载；BT 与纯文不加下载按钮；全部取消点击复制原链）
                            if (detail.images.isNotEmpty()) {
                                item {
                                    DisableSelection {
                                        Text(
                                            text = "正文图片（共 ${detail.images.size} 张）",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                val showSaveButton = detail.detailMode == DetailMode.IMAGE_GALLERY
                                itemsIndexed(detail.images) { index, imgUrl ->
                                    DisableSelection {
                                        DebugImageCard(
                                            index = index + 1,
                                            imageUrl = imgUrl,
                                            fallbackUrl = detail.imageFallbackMap[imgUrl],
                                            showSaveButton = showSaveButton,
                                            onSaveClick = { activeUrl ->
                                                onSaveGalleryImage(activeUrl, detail.title.ifBlank { thread.title }, index + 1)
                                            },
                                        )
                                    }
                                }
                            }

                            // 底部可折叠原始诊断信息
                            item {
                                DisableSelection {
                                    CollapsibleDiagnosticsCard(diagnostics = detail.diagnostics)
                                }
                            }
                        }
                    }

                    if (isTextReader) {
                        ReaderSelectionToolbarHost(
                            listState = detailListState,
                            threadTid = detail.tid,
                            onShowToast = onShowToast,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            SelectionContainer(modifier = Modifier.fillMaxSize()) {
                                detailLazyList()
                            }
                        }
                    } else {
                        detailLazyList()
                    }

                    // 恢复到非顶部位置后的 2.5 秒自动消失极简胶囊提示条（仅纯百分比）
                    if (showRestoredBanner && restoredBannerPercent > 0) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                            shadowElevation = 4.dp,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(bottom = 16.dp)
                                .clip(CircleShape)
                                .clickable {
                                    showRestoredBanner = false
                                    scope.launch { detailListState.scrollToItem(0, 0) }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "已回到上次位置 (${restoredBannerPercent}%) · 回到顶部",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.inverseOnSurface,
                                )
                                Icon(
                                    imageVector = Icons.Default.VerticalAlignTop,
                                    contentDescription = "回到顶部",
                                    tint = MaterialTheme.colorScheme.inversePrimary,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailMetaCard(
    detail: ThreadDetail,
    onAuthorClick: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
        ) {
            Text(
                text = detail.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(enabled = detail.author.isNotBlank()) {
                                onAuthorClick(detail.author)
                            }
                            .padding(vertical = 1.dp),
                    ) {
                        Text(
                            text = "楼主: ${detail.author}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = " | uid: ${detail.authorUid ?: "未提取"} | Posted: ${detail.postDate.ifBlank { "-" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (detail.detailMode == DetailMode.TEXT_READER) {
                    val modeTag = if (detail.usedFallbackAuthorFilter) "常规分页降级筛选" else "toread=2 通道"
                    val queueHint = if (detail.pendingFloorCount > 0) {
                        "，本页余 ${detail.pendingFloorCount} 楼"
                    } else {
                        ""
                    }
                    Text(
                        text = "通道: $modeTag | 已展示 ${detail.displayedFloorCount} 楼 (${detail.loadedAuthorPages}/${detail.totalAuthorPages} 页$queueHint) | 剔除引用框: ${detail.removedQuoteCount} 次",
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
}

@Composable
private fun BtResourceDebugCard(
    index: Int,
    item: BtResourceItem,
    downloadStage: BtDownloadStage,
    onDownloadBt: () -> Unit,
    onCopy: (String, String) -> Unit,
) {
    val isBusy = downloadStage != BtDownloadStage.IDLE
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
                if (!item.offlineMagnet.isNullOrBlank()) {
                    OutlinedButton(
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
    fallbackUrl: String? = null,
    showSaveButton: Boolean,
    onSaveClick: (String) -> Unit,
) {
    var useFallback by remember(imageUrl, fallbackUrl) { mutableStateOf(false) }
    val activeUrl = if (useFallback && !fallbackUrl.isNullOrBlank()) fallbackUrl else imageUrl
    var loadStatus by remember(activeUrl) { mutableStateOf("加载中…") }

    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.fillMaxWidth()) {
                AsyncImage(
                    model = activeUrl,
                    contentDescription = "图片 $index",
                    contentScale = ContentScale.FillWidth,
                    onState = { state ->
                        when (state) {
                            is AsyncImagePainter.State.Success -> {
                                loadStatus = if (useFallback) "加载成功 (已回退原图)" else "加载成功"
                            }

                            is AsyncImagePainter.State.Error -> {
                                if (!useFallback && !fallbackUrl.isNullOrBlank()) {
                                    useFallback = true
                                    loadStatus = "高清图失败，回退原图中…"
                                } else {
                                    loadStatus = "加载失败: ${state.result.throwable.message ?: "unknown"}"
                                }
                            }

                            is AsyncImagePainter.State.Loading -> {
                                loadStatus = if (useFallback) "回退原图加载中…" else "加载中…"
                            }

                            AsyncImagePainter.State.Empty -> {
                                loadStatus = "空"
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 420.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                )
                if (showSaveButton) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.55f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable { onSaveClick(activeUrl) },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = "保存图片",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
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
                    text = activeUrl,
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
                    if (diagnostics.sentCookieNames.isNotEmpty()) {
                        appendLine("Cookies:     ${diagnostics.sentCookieNames.joinToString(", ")}")
                    }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddCustomDomainDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 20.dp),
            ) {
                Text(
                    text = "手动添加备用域名",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("例如 https://...") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(18.dp))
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
                        Text("取消", style = MaterialTheme.typography.labelLarge)
                    }
                    Button(
                        onClick = { onConfirm(input) },
                        enabled = input.isNotBlank(),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text("保存并切换", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpdateDownloadProgressDialog(
    progress: DownloadProgress?,
) {
    BasicAlertDialog(onDismissRequest = {}) {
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
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "正在下载更新",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (progress != null && progress.fraction >= 0f) {
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                    )
                    val pct = (progress.fraction * 100).toInt()
                    Text(
                        text = "通道：${progress.sourceLabel} · $pct%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                    )
                    Text(
                        text = "正在连接加速通道…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private const val READER_HEADER_ITEM_COUNT = 2

private data class TextReadingSnapshot(
    val percent: Int,
    val chunkIndex: Int,
    val scrollOffset: Int,
)

private fun captureTextReadingSnapshot(
    listState: LazyListState,
    headerItemCount: Int,
    chunkCount: Int,
): TextReadingSnapshot {
    val firstIdx = listState.firstVisibleItemIndex
    val firstOffset = listState.firstVisibleItemScrollOffset
    if (chunkCount <= 0) {
        return TextReadingSnapshot(percent = 0, chunkIndex = firstIdx, scrollOffset = firstOffset)
    }
    val lastVisibleIdx = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
    val percent = when {
        !listState.canScrollForward && lastVisibleIdx >= headerItemCount -> 100
        firstIdx < headerItemCount -> 0
        else -> {
            val chunkOffset = (firstIdx - headerItemCount).coerceIn(0, chunkCount - 1)
            val denom = (chunkCount - 1).coerceAtLeast(1)
            ((chunkOffset * 100) / denom).coerceIn(1, 99)
        }
    }
    return TextReadingSnapshot(
        percent = percent,
        chunkIndex = firstIdx,
        scrollOffset = firstOffset,
    )
}
