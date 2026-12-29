package com.tt66yy.reader.ui.debug

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.tt66yy.reader.data.local.AppLogger
import com.tt66yy.reader.data.local.AuthSessionState
import com.tt66yy.reader.data.local.CacheDashboardStats
import com.tt66yy.reader.data.local.CachePolicyConfig
import com.tt66yy.reader.data.local.HistoryDateCount
import com.tt66yy.reader.data.local.HistoryEntity
import com.tt66yy.reader.data.local.LogDisplaySnapshot
import com.tt66yy.reader.data.local.ThumbnailStore
import com.tt66yy.reader.data.local.WebDavConfig
import com.tt66yy.reader.data.model.BoardPageResult
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.BtResourceItem
import com.tt66yy.reader.data.model.DetailMode
import com.tt66yy.reader.data.model.DomainPingResult
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.HashSearchItem
import com.tt66yy.reader.data.model.HashSearchResult
import com.tt66yy.reader.data.model.MirrorDiscoveryResult
import com.tt66yy.reader.data.model.ReaderChunk
import com.tt66yy.reader.data.model.SearchResult
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.network.BtDownloadStage
import com.tt66yy.reader.data.network.NetworkClientFactory
import com.tt66yy.reader.data.parser.HtmlParseUtils
import com.tt66yy.reader.data.parser.ThreadDetailParser
import com.tt66yy.reader.data.repository.T66yRepository
import com.tt66yy.reader.data.update.DownloadProgress
import com.tt66yy.reader.data.update.InstallLaunchResult
import com.tt66yy.reader.data.update.ReleaseInfo
import com.tt66yy.reader.data.update.UpdateConfig
import com.tt66yy.reader.data.update.UpdateMirrorOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

enum class DebugSubMode(val label: String) {
    BOARD_LIST("版块列表"),
    BOARD_SEARCH("版内搜索"),
}

data class SettingsSheetUiState(
    // 第一段：草榴登录信息（内置网页登录 + Cookie 粘贴登录）
    val authSession: AuthSessionState = AuthSessionState(),
    val customUserAgent: String = "",
    val effectiveUserAgent: String = NetworkClientFactory.DESKTOP_CHROME_UA,
    val isLoggingIn: Boolean = false,
    val isVerifyingLogin: Boolean = false,
    val loginVerified: Boolean? = null,
    val verifiedStatusText: String? = null,
    val loginFeedback: String? = null,
    // 第二段：WebDAV
    val webDavConfig: WebDavConfig = WebDavConfig(),
    val isTestingWebDav: Boolean = false,
    val webDavFeedback: String? = null,
    // 第三段：缓存仪表盘与留新清旧
    val cachePolicy: CachePolicyConfig = CachePolicyConfig(),
    val cacheStats: CacheDashboardStats = CacheDashboardStats(),
    val isCleaningCache: Boolean = false,
    val cacheFeedback: String? = null,
    // 第四段：运行与崩溃日志
    val logSnapshot: LogDisplaySnapshot = LogDisplaySnapshot(),
    val isExportingLogs: Boolean = false,
    val logFeedback: String? = null,
    // 第五段：自动更新
    val updateConfig: UpdateConfig = UpdateConfig(),
    val isCheckingUpdate: Boolean = false,
    val isDownloadingUpdate: Boolean = false,
    val updateDownloadProgress: DownloadProgress? = null,
    val updateFeedback: String? = null,
)

data class Stage2DebugUiState(
    val domainState: DomainState = DomainState(
        activeBaseUrl = DomainState.PERMANENT_BASE_URL,
        discoveredMirrors = emptyList(),
        customDomains = emptyList(),
        lastMirrorRefreshAt = 0L,
    ),
    val isPinging: Boolean = false,
    val lastPingResult: DomainPingResult? = null,
    val isDiscoveringMirrors: Boolean = false,
    val lastMirrorResult: MirrorDiscoveryResult? = null,
    /** 顶部抓镜像 / 测速 / 故障转移单行调试提示及其单调递增触发版本号（展示 10 秒后自动隐藏） */
    val topNoticeText: String = "",
    val topNoticeToken: Long = 0L,
    val selectedBoard: BoardType = BoardType.LITERATURE,
    val subMode: DebugSubMode = DebugSubMode.BOARD_LIST,
    // 列表模式状态
    val isLoadingBoard: Boolean = false,
    val isBoardFromMemoryCache: Boolean = false,
    val boardPageResult: BoardPageResult? = null,
    val previews: Map<String, ThreadPreview> = emptyMap(),
    val inFlightPreviewTids: Set<String> = emptySet(),
    val availableThumbnailTids: Set<String> = emptySet(),
    // 搜索模式状态
    val searchKeyword: String = "",
    val isSearching: Boolean = false,
    val searchResult: SearchResult? = null,
    // 番号搜索弹窗状态
    val isHashSearching: Boolean = false,
    val hashSearchResult: HashSearchResult? = null,
    val hashSearchDownloadStages: Map<String, BtDownloadStage> = emptyMap(),
    // 详情调试页状态
    val activeDetailThread: ThreadSummary? = null,
    val isActiveDetailBookmarked: Boolean = false,
    val isLoadingDetail: Boolean = false,
    val isLoadingMoreAuthorPages: Boolean = false,
    val isRestoringReadingPosition: Boolean = false,
    val activeTextReadingProgress: HistoryEntity? = null,
    val threadDetail: ThreadDetail? = null,
    val readerChunks: List<ReaderChunk> = emptyList(),
    val btDownloadStages: Map<String, BtDownloadStage> = emptyMap(),
    // 浏览历史弹窗状态（版块 + 日期双锚点可叠加筛选）
    val bookmarkedTids: Set<String> = emptySet(),
    val historyItems: List<HistoryEntity> = emptyList(),
    val availableHistoryDates: List<HistoryDateCount> = emptyList(),
    val historyFilterFid: Int? = null,
    val historyFilterDate: String? = null,
    // 楼主发帖结果底部弹窗状态
    val authorSheetAuthor: String? = null,
    val authorThreads: List<ThreadSummary> = emptyList(),
    val authorPreviews: Map<String, ThreadPreview> = emptyMap(),
    val isAuthorSearching: Boolean = false,
    val isAuthorLoadingMore: Boolean = false,
    val authorSearchNotice: String? = null,
    val authorSearchPage: Int = 1,
    val authorSearchSid: String? = null,
    val authorSearchNextUrl: String? = null,
    val authorSearchHasMore: Boolean = false,
    // 设置弹窗状态
    val settingsSheet: SettingsSheetUiState = SettingsSheetUiState(),
    // 发现新版本确认弹窗状态
    val pendingUpdateRelease: ReleaseInfo? = null,
    // 轻量提示消息
    val statusBanner: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class Stage2DebugViewModel(
    private val repository: T66yRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(Stage2DebugUiState())
    val uiState: StateFlow<Stage2DebugUiState> = _uiState.asStateFlow()

    private val historyFilterFidFlow = MutableStateFlow<Int?>(null)
    private val historyFilterDateFlow = MutableStateFlow<String?>(null)
    private val activeDetailTidFlow = MutableStateFlow<String?>(null)

    val thumbnailStore: ThumbnailStore
        get() = repository.thumbnailStore

    private var previewObserveJob: Job? = null
    private var thumbnailObserveJob: Job? = null
    private var boardLoadJob: Job? = null
    private var searchJob: Job? = null
    private var detailLoadJob: Job? = null
    private var loadMoreJob: Job? = null
    private var authorSearchJob: Job? = null
    private var authorPreviewObserveJob: Job? = null
    private var hashSearchJob: Job? = null
    private var inFlightAuthorKey: String? = null

    init {
        viewModelScope.launch {
            repository.domainState.collect { domainState ->
                _uiState.update { it.copy(domainState = domainState) }
            }
        }
        viewModelScope.launch {
            repository.inFlightPreviewTids.collect { inFlight ->
                _uiState.update { it.copy(inFlightPreviewTids = inFlight) }
            }
        }
        viewModelScope.launch {
            repository.authSessionFlow.collect { session ->
                _uiState.update { state ->
                    state.copy(settingsSheet = state.settingsSheet.copy(authSession = session))
                }
            }
        }
        viewModelScope.launch {
            repository.customUserAgent.collect { ua ->
                _uiState.update { state ->
                    state.copy(
                        settingsSheet = state.settingsSheet.copy(
                            customUserAgent = ua,
                            effectiveUserAgent = repository.effectiveUserAgent,
                        ),
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.webDavConfigFlow.collect { config ->
                _uiState.update { state ->
                    state.copy(settingsSheet = state.settingsSheet.copy(webDavConfig = config))
                }
            }
        }
        viewModelScope.launch {
            repository.cachePolicyFlow.collect { policy ->
                _uiState.update { state ->
                    state.copy(settingsSheet = state.settingsSheet.copy(cachePolicy = policy))
                }
            }
        }
        viewModelScope.launch {
            repository.updateConfigFlow.collect { updateCfg ->
                _uiState.update { state ->
                    state.copy(settingsSheet = state.settingsSheet.copy(updateConfig = updateCfg))
                }
            }
        }
        viewModelScope.launch {
            delay(4000L)
            val cfg = runCatching { repository.getUpdateConfig() }.getOrNull() ?: return@launch
            if (!cfg.autoCheckUpdate) return@launch
            val res = repository.checkLatestUpdate()
            res.onSuccess { checkResult ->
                if (checkResult.hasNewVersion) {
                    _uiState.update { it.copy(pendingUpdateRelease = checkResult.latestRelease) }
                }
            }
        }
        viewModelScope.launch {
            AppLogger.logRevision.collect {
                val snapshot = withContext(Dispatchers.IO) { AppLogger.getLogDisplaySnapshot() }
                _uiState.update { state ->
                    state.copy(settingsSheet = state.settingsSheet.copy(logSnapshot = snapshot))
                }
            }
        }
        viewModelScope.launch {
            combine(historyFilterFidFlow, historyFilterDateFlow) { fid, date -> fid to date }
                .flatMapLatest { (fid, date) ->
                    repository.observeHistory(fid = fid, visitDate = date)
                }
                .collect { list ->
                    _uiState.update { it.copy(historyItems = list) }
                }
        }
        viewModelScope.launch {
            repository.observeAvailableHistoryDates().collect { dates ->
                _uiState.update { it.copy(availableHistoryDates = dates) }
            }
        }
        viewModelScope.launch {
            repository.observeBookmarkedTids().collect { tids ->
                _uiState.update { it.copy(bookmarkedTids = tids) }
            }
        }
        viewModelScope.launch {
            activeDetailTidFlow
                .flatMapLatest { tid ->
                    if (tid.isNullOrBlank()) {
                        flowOf(false)
                    } else {
                        repository.observeIsBookmarked(tid)
                    }
                }
                .collect { bookmarked ->
                    _uiState.update { it.copy(isActiveDetailBookmarked = bookmarked) }
                }
        }
        loadBoardPage(board = BoardType.LITERATURE, page = 1, forceRefresh = false)
    }

    // ==================== 自动更新（第 5 段 + 冷启动静默检查） ====================

    fun checkForUpdatesManual() {
        if (_uiState.value.settingsSheet.isCheckingUpdate ||
            _uiState.value.settingsSheet.isDownloadingUpdate
        ) {
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isCheckingUpdate = true,
                        updateFeedback = null,
                    ),
                )
            }
            val result = repository.checkLatestUpdate()
            result.onSuccess { checkResult ->
                _uiState.update { state ->
                    if (checkResult.hasNewVersion) {
                        state.copy(
                            pendingUpdateRelease = checkResult.latestRelease,
                            settingsSheet = state.settingsSheet.copy(
                                isCheckingUpdate = false,
                                updateFeedback = "发现新版本 ${checkResult.latestRelease.tagName}",
                            ),
                        )
                    } else {
                        state.copy(
                            statusBanner = "当前已是最新版本 (${checkResult.latestRelease.tagName})",
                            settingsSheet = state.settingsSheet.copy(
                                isCheckingUpdate = false,
                                updateFeedback = "已是最新版本（${checkResult.checkedVia}）",
                            ),
                        )
                    }
                }
            }.onFailure { err ->
                val msg = "检查更新失败：${err.message ?: "请稍后重试"}"
                _uiState.update { state ->
                    state.copy(
                        statusBanner = msg,
                        settingsSheet = state.settingsSheet.copy(
                            isCheckingUpdate = false,
                            updateFeedback = msg,
                        ),
                    )
                }
            }
        }
    }

    fun dismissPendingUpdate() {
        _uiState.update { it.copy(pendingUpdateRelease = null) }
    }

    fun setAutoCheckUpdate(enabled: Boolean) {
        viewModelScope.launch {
            repository.setAutoCheckUpdate(enabled)
        }
    }

    fun setUseMirror(enabled: Boolean) {
        viewModelScope.launch {
            repository.setUseMirror(enabled)
        }
    }

    fun setSelectedMirror(option: UpdateMirrorOption) {
        viewModelScope.launch {
            repository.setSelectedMirror(option)
        }
    }

    fun setCustomMirrorPrefix(prefix: String) {
        viewModelScope.launch {
            repository.setCustomMirrorPrefix(prefix)
        }
    }

    fun startDownloadAndInstallUpdate(context: Context, release: ReleaseInfo) {
        if (_uiState.value.settingsSheet.isDownloadingUpdate) return
        val appContext = context.applicationContext
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    pendingUpdateRelease = null,
                    settingsSheet = it.settingsSheet.copy(
                        isDownloadingUpdate = true,
                        updateDownloadProgress = null,
                        updateFeedback = "正在连接更新通道…",
                    ),
                )
            }
            val downloadResult = repository.downloadUpdateApk(
                context = appContext,
                release = release,
                onProgress = { progress ->
                    _uiState.update { state ->
                        state.copy(
                            settingsSheet = state.settingsSheet.copy(
                                updateDownloadProgress = progress,
                            ),
                        )
                    }
                },
            )
            downloadResult.onSuccess { apkFile ->
                val installRes = repository.launchUpdateInstaller(appContext, apkFile)
                val bannerMsg = when (installRes) {
                    InstallLaunchResult.Launched -> "已下载完成，正在拉起系统安装器"
                    InstallLaunchResult.PermissionRequired -> "请先授予「安装未知应用」权限后再重试安装"
                    is InstallLaunchResult.Failed -> "无法拉起系统安装器：${installRes.reason}"
                }
                _uiState.update { state ->
                    state.copy(
                        statusBanner = bannerMsg,
                        settingsSheet = state.settingsSheet.copy(
                            isDownloadingUpdate = false,
                            updateDownloadProgress = null,
                            updateFeedback = bannerMsg,
                        ),
                    )
                }
            }.onFailure { err ->
                val msg = "更新下载失败：${err.message ?: "请检查网络或切换镜像源"}"
                _uiState.update { state ->
                    state.copy(
                        statusBanner = msg,
                        settingsSheet = state.settingsSheet.copy(
                            isDownloadingUpdate = false,
                            updateDownloadProgress = null,
                            updateFeedback = msg,
                        ),
                    )
                }
            }
        }
    }

    fun selectDomain(baseUrl: String) {
        viewModelScope.launch {
            val normalized = repository.switchDomain(baseUrl)
            _uiState.update {
                it.copy(
                    statusBanner = "已切换域名：$normalized（立即生效）",
                    lastPingResult = null,
                )
            }
            if (_uiState.value.subMode == DebugSubMode.BOARD_LIST) {
                loadBoardPage(_uiState.value.selectedBoard, 1, forceRefresh = true)
            }
        }
    }

    fun addCustomDomain(rawUrl: String) {
        viewModelScope.launch {
            val normalized = repository.addCustomDomain(rawUrl)
            if (normalized != null) {
                _uiState.update {
                    it.copy(
                        statusBanner = "已添加并切换备用域名：$normalized",
                        lastPingResult = null,
                    )
                }
                loadBoardPage(_uiState.value.selectedBoard, 1, forceRefresh = true)
            } else {
                _uiState.update { it.copy(statusBanner = "域名格式无效，请输入如 https://...") }
            }
        }
    }

    fun pingCurrentDomain() {
        viewModelScope.launch {
            _uiState.update { it.copy(isPinging = true, statusBanner = null) }
            val result = repository.pingCurrentDomain()
            val notice = if (result.reachable) {
                "测速: HTTP ${result.httpStatusCode} · ${result.durationMs}ms · ${result.detectedCharset}"
            } else {
                "测速失败: ${result.errorMessage ?: "HTTP ${result.httpStatusCode}"}"
            }
            _uiState.update {
                it.copy(
                    isPinging = false,
                    lastPingResult = result,
                    topNoticeText = notice,
                    topNoticeToken = it.topNoticeToken + 1L,
                    statusBanner = if (result.reachable) {
                        "测速成功：HTTP ${result.httpStatusCode} / ${result.durationMs}ms / ${result.detectedCharset}"
                    } else {
                        "测速失败：${result.errorMessage ?: "HTTP ${result.httpStatusCode}"}"
                    },
                )
            }
        }
    }

    fun discoverMirrors() {
        viewModelScope.launch {
            _uiState.update { it.copy(isDiscoveringMirrors = true, statusBanner = null) }
            val result = repository.discoverAndSaveMirrors()
            val msg = if (result.discoveredDomains.isNotEmpty()) {
                val base = result.hopSummary ?: "抓到 ${result.discoveredDomains.size} 个镜像"
                result.updatedHint?.let { "$base ($it)" } ?: base
            } else {
                result.hopSummary
                    ?: "镜像抓取失败：${result.errorMessage ?: "未提取到有效域名"}"
            }
            _uiState.update {
                it.copy(
                    isDiscoveringMirrors = false,
                    lastMirrorResult = result,
                    topNoticeText = msg,
                    topNoticeToken = it.topNoticeToken + 1L,
                    statusBanner = msg,
                )
            }
            if (result.discoveredDomains.isNotEmpty() && _uiState.value.subMode == DebugSubMode.BOARD_LIST) {
                loadBoardPage(_uiState.value.selectedBoard, 1, forceRefresh = true)
            }
        }
    }

    fun selectBoard(board: BoardType) {
        AppLogger.i("Board", "Switch board -> ${board.shortTitle}(fid=${board.fid})")
        searchJob?.cancel()
        searchJob = null
        _uiState.update {
            it.copy(
                selectedBoard = board,
                subMode = DebugSubMode.BOARD_LIST,
                searchKeyword = "",
                searchResult = null,
                isSearching = false,
            )
        }
        loadBoardPage(board = board, page = 1, forceRefresh = false)
    }

    fun switchSubMode(mode: DebugSubMode) {
        _uiState.update { it.copy(subMode = mode) }
        if (mode == DebugSubMode.BOARD_LIST && _uiState.value.boardPageResult == null) {
            loadBoardPage(_uiState.value.selectedBoard, 1, forceRefresh = false)
        }
    }

    fun loadBoardPage(
        board: BoardType = _uiState.value.selectedBoard,
        page: Int = 1,
        forceRefresh: Boolean = false,
    ) {
        boardLoadJob?.cancel()
        previewObserveJob?.cancel()
        repository.cancelPreviewPrefetch()

        if (!forceRefresh) {
            val cached = repository.getCachedBoardPage(board, page)
            if (cached != null) {
                _uiState.update {
                    it.copy(
                        selectedBoard = board,
                        isLoadingBoard = false,
                        isBoardFromMemoryCache = true,
                        boardPageResult = cached,
                        statusBanner = null,
                    )
                }
                bindPreviewsAndPrefetch(board.fid, page, cached.threads)
                return
            }
        }

        boardLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedBoard = board,
                    isLoadingBoard = true,
                    isBoardFromMemoryCache = false,
                    statusBanner = null,
                )
            }
            try {
                val result = repository.fetchBoardPage(
                    board = board,
                    page = page,
                    forceRefresh = forceRefresh,
                )
                _uiState.update {
                    val failover = result.diagnostics.failoverNotice
                    it.copy(
                        isLoadingBoard = false,
                        isBoardFromMemoryCache = false,
                        boardPageResult = result,
                        previews = emptyMap(),
                        topNoticeText = failover ?: it.topNoticeText,
                        topNoticeToken = if (!failover.isNullOrBlank()) it.topNoticeToken + 1L else it.topNoticeToken,
                        statusBanner = failover ?: it.statusBanner,
                    )
                }
                bindPreviewsAndPrefetch(board.fid, result.currentPage, result.threads)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                AppLogger.e("Board", "加载版块失败 fid=${board.fid} page=$page", e)
                _uiState.update {
                    it.copy(
                        isLoadingBoard = false,
                        statusBanner = "加载版块异常：${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun onListViewportChanged(firstVisibleIndex: Int, lastVisibleIndex: Int) {
        val state = _uiState.value
        val pageResult = state.boardPageResult ?: return
        if (state.subMode != DebugSubMode.BOARD_LIST) return
        repository.onBoardViewportChanged(
            fid = state.selectedBoard.fid,
            page = pageResult.currentPage,
            firstVisibleIndex = firstVisibleIndex,
            lastVisibleIndex = lastVisibleIndex,
            threads = pageResult.threads,
        )
    }

    private fun bindPreviewsAndPrefetch(fid: Int, page: Int, threads: List<ThreadSummary>) {
        thumbnailObserveJob?.cancel()
        val tids = threads.map { it.tid }
        if (tids.isNotEmpty()) {
            previewObserveJob = viewModelScope.launch {
                repository.observePreviews(tids).collect { previewMap ->
                    _uiState.update { it.copy(previews = previewMap) }
                }
            }
            thumbnailObserveJob = viewModelScope.launch {
                repository.observeAvailableThumbnailTids(tids).collect { thumbTids ->
                    _uiState.update { it.copy(availableThumbnailTids = thumbTids) }
                }
            }
            repository.startBoardPrefetchSession(fid, page, threads)
        }
    }

    fun updateSearchKeyword(keyword: String) {
        _uiState.update { it.copy(searchKeyword = keyword) }
    }

    fun clearSearchState() {
        searchJob?.cancel()
        searchJob = null
        _uiState.update {
            it.copy(
                searchKeyword = "",
                searchResult = null,
                isSearching = false,
            )
        }
    }

    fun executeSearch(page: Int = 1) {
        val state = _uiState.value
        val sid = if (page > 1) state.searchResult?.searchSessionId else null
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true, statusBanner = null) }
            val result = repository.searchInBoard(
                fid = state.selectedBoard.fid,
                keyword = state.searchKeyword,
                page = page,
                sid = sid,
            )
            _uiState.update {
                val failover = result.diagnostics.failoverNotice
                it.copy(
                    isSearching = false,
                    searchResult = result,
                    topNoticeText = failover ?: it.topNoticeText,
                    topNoticeToken = if (!failover.isNullOrBlank()) it.topNoticeToken + 1L else it.topNoticeToken,
                    statusBanner = failover ?: it.statusBanner,
                )
            }
        }
    }

    // ==================== 浏览历史与阅读进度 ====================

    fun setHistoryFilterFid(fid: Int?) {
        historyFilterFidFlow.value = fid
        _uiState.update { it.copy(historyFilterFid = fid) }
    }

    fun setHistoryFilterDate(date: String?) {
        historyFilterDateFlow.value = date
        _uiState.update { it.copy(historyFilterDate = date) }
    }

    fun resetHistoryFilters() {
        historyFilterFidFlow.value = null
        historyFilterDateFlow.value = null
        _uiState.update { it.copy(historyFilterFid = null, historyFilterDate = null) }
    }

    fun deleteHistoryItem(tid: String) {
        viewModelScope.launch {
            repository.deleteHistoryByTid(tid)
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            val deletedCount = repository.clearHistory()
            if (deletedCount > 0) {
                resetHistoryFilters()
                _uiState.update { it.copy(statusBanner = "已清空 $deletedCount 条未加书签的历史记录") }
            } else {
                _uiState.update {
                    it.copy(statusBanner = "当前均为书签帖，如需移除请点击卡片右上角 ×")
                }
            }
        }
    }

    fun toggleActiveDetailBookmark() {
        val state = _uiState.value
        val thread = state.activeDetailThread ?: return
        val detail = state.threadDetail
        val effectiveFid = detail?.fid ?: thread.fid
        val effectiveMode = detail?.detailMode ?: BoardType.fromFid(effectiveFid).detailMode
        if (effectiveMode != DetailMode.TEXT_READER) return

        val targetBookmarked = !state.isActiveDetailBookmarked
        val previewSnapshot = state.previews[thread.tid] ?: state.authorPreviews[thread.tid]
        viewModelScope.launch {
            val actualBookmarked = repository.toggleBookmark(
                tid = thread.tid,
                isBookmarked = targetBookmarked,
                fallbackThread = thread,
                fallbackDetail = detail,
                fallbackPreview = previewSnapshot,
            )
            _uiState.update {
                it.copy(
                    isActiveDetailBookmarked = actualBookmarked,
                    statusBanner = if (actualBookmarked) {
                        "已加入书签，已在历史中置顶"
                    } else {
                        "已取消书签"
                    },
                )
            }
        }
    }

    fun openThreadFromHistory(item: HistoryEntity) {
        val thread = ThreadSummary(
            tid = item.tid,
            fid = item.fid,
            title = item.title,
            relativeUrl = item.threadUrl,
            author = item.author,
            postDate = item.visitDate,
            replyCount = 0,
        )
        openThreadDetail(thread = thread, forceReload = false)
    }

    fun saveTextReadingProgress(
        tid: String,
        fid: Int,
        readProgressPercent: Int,
        savedChunkIndex: Int,
        savedScrollOffset: Int,
        savedLoadedPages: Int,
    ) {
        if (!T66yRepository.isTextProgressTrackableBoard(fid)) return
        viewModelScope.launch {
            runCatching {
                repository.updateTextReadingProgress(
                    tid = tid,
                    fid = fid,
                    readProgressPercent = readProgressPercent,
                    savedChunkIndex = savedChunkIndex,
                    savedScrollOffset = savedScrollOffset,
                    savedLoadedPages = savedLoadedPages,
                )
            }
        }
    }

    // ==================== 三模态详情页交互 ====================

    fun openThreadDetail(thread: ThreadSummary, forceReload: Boolean = false) {
        detailLoadJob?.cancel()
        loadMoreJob?.cancel()
        activeDetailTidFlow.value = thread.tid
        val previewSnapshot = _uiState.value.previews[thread.tid] ?: _uiState.value.authorPreviews[thread.tid]
        val isTextBoard = T66yRepository.isTextProgressTrackableBoard(thread.fid)

        detailLoadJob = viewModelScope.launch {
            // 1. 读取已有进度；写入/顶置浏览历史在后台 IO 静默执行，不阻塞首屏
            val savedHistory = if (isTextBoard) {
                runCatching { repository.getHistoryByTid(thread.tid) }.getOrNull()
            } else {
                null
            }
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { repository.recordBrowsingHistory(thread, previewSnapshot) }
            }

            // 2. 文学区/技术区优先命中内存会话缓存或本地 30 篇正文缓存，0ms 秒开并精准恢复进度
            if (isTextBoard && !forceReload) {
                val cachedDetail = runCatching {
                    repository.getCachedReaderTextDetail(thread)
                }.getOrNull()
                if (cachedDetail != null) {
                    val cachedChunks = withContext(Dispatchers.Default) {
                        buildReaderChunksRange(cachedDetail.paragraphs, startParagraphIndex = 0)
                    }
                    _uiState.update {
                        it.copy(
                            activeDetailThread = thread,
                            isLoadingDetail = false,
                            isLoadingMoreAuthorPages = false,
                            isRestoringReadingPosition = false,
                            activeTextReadingProgress = savedHistory,
                            threadDetail = cachedDetail,
                            readerChunks = cachedChunks,
                            btDownloadStages = emptyMap(),
                        )
                    }
                    return@launch
                }
            }

            _uiState.update {
                it.copy(
                    activeDetailThread = thread,
                    isLoadingDetail = true,
                    isLoadingMoreAuthorPages = false,
                    isRestoringReadingPosition = false,
                    activeTextReadingProgress = savedHistory,
                    threadDetail = null,
                    readerChunks = emptyList(),
                    btDownloadStages = emptyMap(),
                )
            }

            var detail = repository.fetchThreadDetail(thread)
            var chunks = if (detail.detailMode == DetailMode.TEXT_READER && detail.paragraphs.isNotEmpty()) {
                withContext(Dispatchers.Default) {
                    buildReaderChunksRange(detail.paragraphs, startParagraphIndex = 0)
                }
            } else {
                emptyList()
            }

            // 优先 emit 首屏状态让文字立刻上屏
            _uiState.update {
                it.copy(
                    isLoadingDetail = false,
                    threadDetail = detail,
                    readerChunks = chunks,
                    statusBanner = detail.diagnostics.failoverNotice ?: it.statusBanner,
                )
            }

            if (isTextBoard && detail.paragraphs.isNotEmpty()) {
                // 本地正文缓存在 Dispatchers.IO 后台静默落盘，不阻塞首屏显示
                saveReaderTextCacheAsync(detail)

                // 3. 未命中正文缓存但历史记录有阅读进度时，按批补载至覆盖上次阅读页数与位置后再精准定位
                val targetPages = (savedHistory?.savedLoadedPages ?: 1).coerceAtMost(MAX_RESTORE_PRELOAD_PAGES)
                val targetChunkIndex = savedHistory?.savedChunkIndex ?: 0
                val needPreloadForRestore = !forceReload && detail.hasMoreContent && (
                    detail.loadedAuthorPages < targetPages ||
                        (targetChunkIndex > READER_HEADER_ITEM_COUNT &&
                            chunks.size + READER_HEADER_ITEM_COUNT <= targetChunkIndex)
                    )

                if (needPreloadForRestore) {
                    _uiState.update { it.copy(isRestoringReadingPosition = true) }
                    var guard = 0
                    while (detail.hasMoreContent && guard < MAX_RESTORE_PRELOAD_BATCHES) {
                        val reachedPages = detail.loadedAuthorPages >= targetPages
                        val reachedChunk = targetChunkIndex <= READER_HEADER_ITEM_COUNT ||
                            chunks.size + READER_HEADER_ITEM_COUNT > targetChunkIndex
                        if (reachedPages && reachedChunk) break

                        guard++
                        val prevParagraphCount = detail.paragraphs.size
                        val nextDetail = repository.loadNextTextBatch(detail)
                        if (nextDetail.paragraphs.size == prevParagraphCount &&
                            nextDetail.loadedAuthorPages == detail.loadedAuthorPages &&
                            nextDetail.pendingFloorCount == detail.pendingFloorCount
                        ) {
                            break
                        }
                        val appendedChunks = if (nextDetail.paragraphs.size > prevParagraphCount) {
                            withContext(Dispatchers.Default) {
                                buildReaderChunksRange(
                                    paragraphs = nextDetail.paragraphs.subList(prevParagraphCount, nextDetail.paragraphs.size),
                                    startParagraphIndex = prevParagraphCount,
                                )
                            }
                        } else {
                            emptyList()
                        }
                        detail = nextDetail
                        if (appendedChunks.isNotEmpty()) {
                            chunks = chunks + appendedChunks
                        }
                        _uiState.update {
                            it.copy(
                                threadDetail = detail,
                                readerChunks = chunks,
                            )
                        }
                    }
                    saveReaderTextCacheAsync(detail)
                    _uiState.update { it.copy(isRestoringReadingPosition = false) }
                } else if (!forceReload &&
                    detail.pendingFloorCount == 0 &&
                    detail.hasMoreAuthorPages &&
                    detail.displayedCharCount < ThreadDetailParser.SHORT_FIRST_PAGE_MIN_CHARS
                ) {
                    // 极短首屏（< 3,000 字且有下一页）：首屏已出字后在后台静默补拉 1 页
                    val prevParagraphCount = detail.paragraphs.size
                    val nextDetail = repository.loadNextTextBatch(detail, maxNetworkPagesPerBatch = 1)
                    if (nextDetail.paragraphs.size > prevParagraphCount) {
                        val appendedChunks = withContext(Dispatchers.Default) {
                            buildReaderChunksRange(
                                paragraphs = nextDetail.paragraphs.subList(prevParagraphCount, nextDetail.paragraphs.size),
                                startParagraphIndex = prevParagraphCount,
                            )
                        }
                        detail = nextDetail
                        chunks = chunks + appendedChunks
                        _uiState.update {
                            it.copy(
                                threadDetail = detail,
                                readerChunks = chunks,
                            )
                        }
                        saveReaderTextCacheAsync(detail)
                    }
                }
            }
        }
    }

    fun loadNextTextBatch() {
        val state = _uiState.value
        val currentDetail = state.threadDetail ?: return
        if (state.isLoadingMoreAuthorPages || !currentDetail.hasMoreContent) return

        val prevParagraphCount = currentDetail.paragraphs.size
        val existingChunks = state.readerChunks
        val isLocalOnly = currentDetail.pendingFloorCount > 0

        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            if (!isLocalOnly) {
                _uiState.update { it.copy(isLoadingMoreAuthorPages = true) }
            }
            val updated = repository.loadNextTextBatch(currentDetail)
            val updatedChunks = if (updated.paragraphs.size > prevParagraphCount) {
                val appended = withContext(Dispatchers.Default) {
                    buildReaderChunksRange(
                        paragraphs = updated.paragraphs.subList(prevParagraphCount, updated.paragraphs.size),
                        startParagraphIndex = prevParagraphCount,
                    )
                }
                existingChunks + appended
            } else {
                existingChunks
            }
            _uiState.update {
                it.copy(
                    isLoadingMoreAuthorPages = false,
                    threadDetail = updated,
                    readerChunks = updatedChunks,
                )
            }
            if (T66yRepository.isTextProgressTrackableBoard(updated.fid) && updated.paragraphs.isNotEmpty()) {
                saveReaderTextCacheAsync(updated)
            }
        }
    }

    private fun saveReaderTextCacheAsync(detail: ThreadDetail) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.saveReaderTextCache(detail) }
        }
    }

    fun closeThreadDetail() {
        detailLoadJob?.cancel()
        loadMoreJob?.cancel()
        activeDetailTidFlow.value = null
        closeAuthorThreadsSheet()
        _uiState.update {
            it.copy(
                activeDetailThread = null,
                isActiveDetailBookmarked = false,
                isLoadingDetail = false,
                isLoadingMoreAuthorPages = false,
                isRestoringReadingPosition = false,
                activeTextReadingProgress = null,
                threadDetail = null,
                readerChunks = emptyList(),
                btDownloadStages = emptyMap(),
            )
        }
    }

    // ==================== 楼主发帖结果底部弹窗 ====================

    fun openAuthorThreadsSheet(author: String) {
        val cleanAuthor = author.trim()
        if (cleanAuthor.isBlank()) return
        // 单飞防重锁：相同楼主正在检索时忽略重复触发，防止弹窗展开重组发双份请求
        if (authorSearchJob?.isActive == true && inFlightAuthorKey == cleanAuthor) {
            return
        }
        authorSearchJob?.cancel()
        authorPreviewObserveJob?.cancel()
        inFlightAuthorKey = cleanAuthor

        _uiState.update {
            it.copy(
                authorSheetAuthor = cleanAuthor,
                authorThreads = emptyList(),
                authorPreviews = emptyMap(),
                isAuthorSearching = true,
                isAuthorLoadingMore = false,
                authorSearchNotice = null,
                authorSearchPage = 1,
                authorSearchSid = null,
                authorSearchNextUrl = null,
                authorSearchHasMore = false,
            )
        }

        authorSearchJob = viewModelScope.launch {
            try {
                val result = repository.searchByAuthor(author = cleanAuthor, page = 1)
                _uiState.update {
                    it.copy(
                        isAuthorSearching = false,
                        authorThreads = result.threads,
                        authorSearchNotice = result.siteNotice,
                        authorSearchPage = result.currentPage,
                        authorSearchSid = result.searchSessionId,
                        authorSearchNextUrl = result.nextPageUrl,
                        authorSearchHasMore = result.hasNextPage,
                    )
                }
                observeAuthorPreviews(result.threads)
            } finally {
                if (inFlightAuthorKey == cleanAuthor) {
                    inFlightAuthorKey = null
                }
            }
        }
    }

    fun loadMoreAuthorThreads() {
        val state = _uiState.value
        val author = state.authorSheetAuthor ?: return
        if (state.isAuthorSearching || state.isAuthorLoadingMore || !state.authorSearchHasMore) return

        val nextPage = state.authorSearchPage + 1
        authorSearchJob?.cancel()
        authorSearchJob = viewModelScope.launch {
            _uiState.update { it.copy(isAuthorLoadingMore = true) }
            val result = repository.searchByAuthor(
                author = author,
                page = nextPage,
                sid = state.authorSearchSid,
                nextPageUrl = state.authorSearchNextUrl,
            )
            val merged = (_uiState.value.authorThreads + result.threads).distinctBy { it.tid }
            val addedCount = merged.size - _uiState.value.authorThreads.size
            _uiState.update {
                it.copy(
                    isAuthorLoadingMore = false,
                    authorThreads = merged,
                    authorSearchNotice = result.siteNotice,
                    authorSearchPage = result.currentPage,
                    authorSearchSid = result.searchSessionId ?: it.authorSearchSid,
                    authorSearchNextUrl = result.nextPageUrl,
                    authorSearchHasMore = result.hasNextPage && addedCount > 0,
                )
            }
            observeAuthorPreviews(merged)
        }
    }

    fun closeAuthorThreadsSheet() {
        authorSearchJob?.cancel()
        authorPreviewObserveJob?.cancel()
        inFlightAuthorKey = null
        _uiState.update {
            it.copy(
                authorSheetAuthor = null,
                authorThreads = emptyList(),
                authorPreviews = emptyMap(),
                isAuthorSearching = false,
                isAuthorLoadingMore = false,
                authorSearchNotice = null,
                authorSearchPage = 1,
                authorSearchSid = null,
                authorSearchNextUrl = null,
                authorSearchHasMore = false,
            )
        }
    }

    /**
     * 点击楼主弹窗内任意帖子：
     * 1. 关闭弹窗并清空弹窗状态；
     * 2. 自动对齐目标所属版块（9 大版块内则切至该版块，未收录版块回退至成人文學 fid=20）；
     * 3. 若内存缓存无该版块列表，后台静默加载第 1 页确保返回时列表立即可见；
     * 4. 直接打开目标帖子详情页（返回时统一停留在 targetBoard 列表中）。
     */
    fun openThreadFromAuthorSheet(thread: ThreadSummary) {
        closeAuthorThreadsSheet()
        val targetBoard = BoardType.findByFidOrNull(thread.fid) ?: BoardType.LITERATURE
        val needSwitchBoard = _uiState.value.selectedBoard != targetBoard ||
            _uiState.value.subMode != DebugSubMode.BOARD_LIST ||
            _uiState.value.boardPageResult == null

        if (needSwitchBoard) {
            searchJob?.cancel()
            searchJob = null
            _uiState.update {
                it.copy(
                    selectedBoard = targetBoard,
                    subMode = DebugSubMode.BOARD_LIST,
                    searchKeyword = "",
                    searchResult = null,
                    isSearching = false,
                )
            }
            loadBoardPage(board = targetBoard, page = 1, forceRefresh = false)
        }
        openThreadDetail(thread.copy(fid = targetBoard.fid))
    }

    private fun observeAuthorPreviews(threads: List<ThreadSummary>) {
        authorPreviewObserveJob?.cancel()
        val tids = threads.map { it.tid }
        if (tids.isEmpty()) return
        authorPreviewObserveJob = viewModelScope.launch {
            repository.observePreviews(tids).collect { map ->
                _uiState.update { it.copy(authorPreviews = map) }
            }
        }
    }

    fun saveGalleryImage(imageUrl: String, threadTitle: String, imageIndex: Int) {
        viewModelScope.launch {
            val result = repository.saveImageToGallery(
                imageUrl = imageUrl,
                threadTitle = threadTitle,
                imageIndex = imageIndex,
            )
            val msg = result.fold(
                onSuccess = { it },
                onFailure = { "保存图片失败：${it.message ?: "未知错误"}" },
            )
            _uiState.update { it.copy(statusBanner = msg) }
        }
    }

    fun downloadBtTorrent(item: BtResourceItem) {
        val currentStage = _uiState.value.btDownloadStages[item.hash] ?: BtDownloadStage.IDLE
        if (currentStage != BtDownloadStage.IDLE) return

        viewModelScope.launch {
            val result = repository.downloadBtTorrent(item) { stage ->
                _uiState.update { state ->
                    state.copy(btDownloadStages = state.btDownloadStages + (item.hash to stage))
                }
            }
            _uiState.update { state ->
                state.copy(
                    btDownloadStages = state.btDownloadStages - item.hash,
                    statusBanner = result.message,
                )
            }
        }
    }

    // ==================== 番号搜索弹窗 ====================

    fun resetHashSearchState() {
        hashSearchJob?.cancel()
        hashSearchJob = null
        _uiState.update {
            it.copy(
                isHashSearching = false,
                hashSearchResult = null,
            )
        }
    }

    fun warmupHashSearchForm() {
        viewModelScope.launch {
            runCatching { repository.warmupHashSearchForm() }
        }
    }

    fun searchByHash(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isBlank()) {
            _uiState.update {
                it.copy(
                    hashSearchResult = HashSearchResult(
                        items = emptyList(),
                        siteNotice = "请输入番号关键词",
                    ),
                )
            }
            return
        }
        if (_uiState.value.isHashSearching || hashSearchJob?.isActive == true) return

        hashSearchJob = viewModelScope.launch {
            _uiState.update { it.copy(isHashSearching = true) }
            try {
                val result = repository.searchByHash(trimmed)
                _uiState.update {
                    it.copy(
                        isHashSearching = false,
                        hashSearchResult = result,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isHashSearching = false,
                        hashSearchResult = HashSearchResult(
                            items = emptyList(),
                            siteNotice = "番号搜索失败：${e.message ?: "未知错误"}",
                        ),
                    )
                }
            }
        }
    }

    fun downloadHashBtTorrent(item: HashSearchItem) {
        val currentStage = _uiState.value.hashSearchDownloadStages[item.uniqueKey] ?: BtDownloadStage.IDLE
        if (currentStage != BtDownloadStage.IDLE) return

        val safeTorrentFileName = HtmlParseUtils.buildSafeTorrentFileName(
            rawName = item.title,
            fallbackTitle = item.title,
            index = 0,
        )
        val btItem = BtResourceItem(
            hash = item.hash,
            rmdownUrl = item.rmdownUrl,
            torrentFileName = item.title,
            safeTorrentFileName = safeTorrentFileName,
            offlineMagnet = item.magnetUrl.ifBlank { null },
        )

        viewModelScope.launch {
            val result = repository.downloadBtTorrent(btItem) { stage ->
                _uiState.update { state ->
                    state.copy(
                        hashSearchDownloadStages = state.hashSearchDownloadStages + (item.uniqueKey to stage),
                    )
                }
            }
            val toastMessage = when {
                result.success && result.savedToWebDav -> {
                    if (result.message.contains("飞牛")) result.message else "已保存种子至飞牛：${result.message}"
                }
                result.success -> {
                    if (result.message.contains("本地")) result.message else "已保存种子到本地：${result.message}"
                }
                else -> result.message.ifBlank { "取种失败，请稍后重试" }
            }
            _uiState.update { state ->
                state.copy(
                    hashSearchDownloadStages = state.hashSearchDownloadStages - item.uniqueKey,
                    statusBanner = toastMessage,
                )
            }
        }
    }

    // ==================== 设置弹窗（登录 / WebDAV / 缓存管理） ====================

    fun refreshCacheDashboard() {
        viewModelScope.launch {
            val state = _uiState.value
            val threads = state.boardPageResult?.threads.orEmpty()
            val incompleteCount = threads.count { it.tid !in state.previews }
            val stats = repository.collectCacheStats(incompleteCount)
            _uiState.update {
                it.copy(settingsSheet = it.settingsSheet.copy(cacheStats = stats))
            }
        }
    }

    fun logoutT66y() {
        viewModelScope.launch {
            repository.logoutT66y()
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        loginFeedback = "已退出登录并清除持久化 Cookie",
                        loginVerified = null,
                        verifiedStatusText = null,
                    ),
                )
            }
        }
    }

    fun verifyLoginStatus() {
        viewModelScope.launch {
            val currentSession = _uiState.value.settingsSheet.authSession
            if (!currentSession.isLoggedIn && currentSession.activeCookieNames.isEmpty()) {
                _uiState.update {
                    it.copy(
                        settingsSheet = it.settingsSheet.copy(
                            isVerifyingLogin = false,
                            loginVerified = null,
                            verifiedStatusText = null,
                        ),
                    )
                }
                return@launch
            }

            _uiState.update {
                it.copy(settingsSheet = it.settingsSheet.copy(isVerifyingLogin = true))
            }
            val verify = repository.verifyLoginStatus()
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isVerifyingLogin = false,
                        loginVerified = if (verify.networkError) null else verify.verified,
                        verifiedStatusText = verify.message,
                        loginFeedback = verify.message,
                    ),
                )
            }
        }
    }

    fun importCookieLogin(rawCookie: String, customUserAgent: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isLoggingIn = true,
                        loginFeedback = null,
                    ),
                )
            }
            repository.setCustomUserAgent(customUserAgent)
            val res = repository.importCookieLogin(rawCookie)
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isLoggingIn = false,
                        loginFeedback = res.message,
                    ),
                )
            }
            if (res.success) {
                verifyLoginStatus()
            }
        }
    }

    fun onWebViewLoginCaptured(rawCookie: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isLoggingIn = true,
                        loginFeedback = "已捕获网页登录 Cookie，正在向服务端核验登录态…",
                    ),
                )
            }
            val res = repository.importCookieLogin(rawCookie)
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isLoggingIn = false,
                        loginFeedback = res.message,
                    ),
                )
            }
            if (res.success) {
                verifyLoginStatus()
            }
        }
    }

    fun saveAndTestWebDav(config: WebDavConfig) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isTestingWebDav = true,
                        webDavFeedback = null,
                    ),
                )
            }
            val res = repository.saveAndTestWebDav(config)
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isTestingWebDav = false,
                        webDavFeedback = res.message,
                    ),
                )
            }
        }
    }

    fun setCacheRetentionDays(days: Int) {
        viewModelScope.launch {
            repository.setCacheRetentionDays(days)
            refreshCacheDashboard()
        }
    }

    fun setImageCacheMaxMb(maxMb: Int) {
        viewModelScope.launch {
            repository.setImageCacheMaxMb(maxMb)
            refreshCacheDashboard()
        }
    }

    fun cleanExpiredCacheOnly() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(settingsSheet = it.settingsSheet.copy(isCleaningCache = true, cacheFeedback = null))
            }
            val summary = repository.cleanExpiredCacheOnly()
            val freedMb = String.format(Locale.US, "%.1f", summary.freedBytes / (1024.0 * 1024.0))
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isCleaningCache = false,
                        cacheFeedback = "已清理过期旧缓存：帖子 ${summary.removedDbRows} 条，图片 ${summary.removedImageFiles} 个（释放 ${freedMb} MB）",
                    ),
                )
            }
            refreshCacheDashboard()
        }
    }

    fun clearAllCaches() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(settingsSheet = it.settingsSheet.copy(isCleaningCache = true, cacheFeedback = null))
            }
            val summary = repository.clearAllCaches()
            val freedMb = String.format(Locale.US, "%.1f", summary.freedBytes / (1024.0 * 1024.0))
            _uiState.update {
                it.copy(
                    previews = emptyMap(),
                    settingsSheet = it.settingsSheet.copy(
                        isCleaningCache = false,
                        cacheFeedback = "已清空全部缓存：帖子 ${summary.removedDbRows} 条，图片 ${summary.removedImageFiles} 个（释放 ${freedMb} MB）",
                    ),
                )
            }
            refreshCacheDashboard()
            val pageResult = _uiState.value.boardPageResult
            if (pageResult != null && pageResult.threads.isNotEmpty()) {
                repository.startBoardPrefetchSession(
                    fid = _uiState.value.selectedBoard.fid,
                    page = pageResult.currentPage,
                    threads = pageResult.threads,
                )
            }
        }
    }

    fun clearStatusBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    // ==================== 第四段：运行与崩溃日志 ====================

    fun refreshLogSummary() {
        viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) { AppLogger.getLogDisplaySnapshot() }
            _uiState.update {
                it.copy(settingsSheet = it.settingsSheet.copy(logSnapshot = snapshot))
            }
        }
    }

    fun exportLogsToDownloads(context: Context) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(settingsSheet = it.settingsSheet.copy(isExportingLogs = true, logFeedback = null))
            }
            val res = AppLogger.exportLogToDownloads(context)
            val msg = res.fold(
                onSuccess = { path -> "已导出日志至 $path" },
                onFailure = { err ->
                    AppLogger.e("AppLogger", "导出日志失败", err)
                    "导出日志失败：${err.message ?: "未知错误"}"
                },
            )
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        isExportingLogs = false,
                        logFeedback = msg,
                    ),
                )
            }
            refreshLogSummary()
        }
    }

    fun clearAllLogs() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { AppLogger.clearLogs() }
            val snapshot = withContext(Dispatchers.IO) { AppLogger.getLogDisplaySnapshot() }
            _uiState.update {
                it.copy(
                    settingsSheet = it.settingsSheet.copy(
                        logSnapshot = snapshot,
                        logFeedback = "已清空全部崩溃与运行日志",
                    ),
                )
            }
        }
    }

    class Factory(
        private val repository: T66yRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return Stage2DebugViewModel(repository) as T
        }
    }

    companion object {
        private const val MAX_RESTORE_PRELOAD_PAGES = 15
        private const val MAX_RESTORE_PRELOAD_BATCHES = 20
        private const val READER_HEADER_ITEM_COUNT = 2
        private const val MAX_PARAGRAPH_CHUNK_LEN = 450
        private const val MIN_PARAGRAPH_SPLIT_LEN = 320
        private val SENTENCE_END_CHARS = setOf('。', '！', '？', '；', '”', '!', '?', ';')

        /**
         * 超长单段安全切片（在 Dispatchers.Default 后台协程预计算）：
         * - 支持从 [startParagraphIndex] 增量计算，确保已展示段落的稳定 id 与对象引用绝不重建；
         * - 统一剥离段首半角/全角/不换行空格与制表符；
         * - 超过 450 字符的自然段按中文句末标点（`。！？；”`）就近拆分为 320~450 字符的连续子块。
         */
        fun buildReaderChunksRange(
            paragraphs: List<String>,
            startParagraphIndex: Int = 0,
        ): List<ReaderChunk> {
            if (paragraphs.isEmpty()) return emptyList()
            val result = ArrayList<ReaderChunk>(paragraphs.size + 16)
            paragraphs.forEachIndexed { localIdx, rawParagraph ->
                val pIdx = startParagraphIndex + localIdx
                val clean = rawParagraph.trimStart {
                    it.isWhitespace() || it == '\u3000' || it == '\u00A0'
                }
                if (clean.isEmpty()) return@forEachIndexed

                if (clean.length <= MAX_PARAGRAPH_CHUNK_LEN) {
                    result.add(
                        ReaderChunk(
                            id = "p_${pIdx}_0",
                            text = clean,
                            isFirstChunkOfParagraph = true,
                            isLastChunkOfParagraph = true,
                        ),
                    )
                    return@forEachIndexed
                }

                var start = 0
                var subIdx = 0
                val totalLen = clean.length
                while (start < totalLen) {
                    val remaining = totalLen - start
                    val end = if (remaining <= MAX_PARAGRAPH_CHUNK_LEN) {
                        totalLen
                    } else {
                        val maxEnd = (start + MAX_PARAGRAPH_CHUNK_LEN).coerceAtMost(totalLen)
                        val minEnd = (start + MIN_PARAGRAPH_SPLIT_LEN).coerceAtMost(maxEnd)
                        var splitPos = -1
                        for (i in (maxEnd - 1) downTo minEnd) {
                            if (clean[i] in SENTENCE_END_CHARS) {
                                splitPos = i + 1
                                break
                            }
                        }
                        if (splitPos > start) splitPos else maxEnd
                    }

                    val piece = clean.substring(start, end)
                    result.add(
                        ReaderChunk(
                            id = "p_${pIdx}_$subIdx",
                            text = piece,
                            isFirstChunkOfParagraph = subIdx == 0,
                            isLastChunkOfParagraph = end >= totalLen,
                        ),
                    )
                    start = end
                    subIdx++
                }
            }
            return result
        }
    }
}
