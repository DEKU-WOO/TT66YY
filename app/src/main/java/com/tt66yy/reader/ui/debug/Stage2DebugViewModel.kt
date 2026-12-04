package com.tt66yy.reader.ui.debug

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.tt66yy.reader.data.model.BoardPageResult
import com.tt66yy.reader.data.model.BoardType
import com.tt66yy.reader.data.model.DomainPingResult
import com.tt66yy.reader.data.model.DomainState
import com.tt66yy.reader.data.model.MirrorDiscoveryResult
import com.tt66yy.reader.data.model.SearchResult
import com.tt66yy.reader.data.model.ThreadDetail
import com.tt66yy.reader.data.model.ThreadPreview
import com.tt66yy.reader.data.model.ThreadSummary
import com.tt66yy.reader.data.repository.T66yRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class DebugSubMode(val label: String) {
    BOARD_LIST("版块列表"),
    BOARD_SEARCH("单版块搜索"),
}

data class Stage2DebugUiState(
    val domainState: DomainState = DomainState(
        activeBaseUrl = DomainState.DEFAULT_ACTIVE_BASE_URL,
        discoveredMirrors = DomainState.DEFAULT_MIRRORS,
        customDomains = emptyList(),
    ),
    val isPinging: Boolean = false,
    val lastPingResult: DomainPingResult? = null,
    val isDiscoveringMirrors: Boolean = false,
    val lastMirrorResult: MirrorDiscoveryResult? = null,
    val selectedBoard: BoardType = BoardType.LITERATURE,
    val subMode: DebugSubMode = DebugSubMode.BOARD_LIST,
    // 列表模式状态
    val isLoadingBoard: Boolean = false,
    val boardPageResult: BoardPageResult? = null,
    val previews: Map<String, ThreadPreview> = emptyMap(),
    // 搜索模式状态
    val searchKeyword: String = "",
    val isSearching: Boolean = false,
    val searchResult: SearchResult? = null,
    // 详情调试页状态
    val activeDetailThread: ThreadSummary? = null,
    val isLoadingDetail: Boolean = false,
    val threadDetail: ThreadDetail? = null,
    // 轻量提示消息
    val statusBanner: String? = null,
)

class Stage2DebugViewModel(
    private val repository: T66yRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(Stage2DebugUiState())
    val uiState: StateFlow<Stage2DebugUiState> = _uiState.asStateFlow()

    private var previewObserveJob: Job? = null
    private var boardLoadJob: Job? = null
    private var detailLoadJob: Job? = null

    init {
        viewModelScope.launch {
            repository.domainState.collect { domainState ->
                _uiState.update { it.copy(domainState = domainState) }
            }
        }
        // 启动后自动拉取默认版块第 1 页
        loadBoardPage(board = BoardType.LITERATURE, page = 1)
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
                loadBoardPage(_uiState.value.selectedBoard, 1)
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
                loadBoardPage(_uiState.value.selectedBoard, 1)
            } else {
                _uiState.update { it.copy(statusBanner = "域名格式无效，请输入如 ce.xxx.info 或 https://...") }
            }
        }
    }

    fun pingCurrentDomain() {
        viewModelScope.launch {
            _uiState.update { it.copy(isPinging = true, statusBanner = null) }
            val result = repository.pingCurrentDomain()
            _uiState.update {
                it.copy(
                    isPinging = false,
                    lastPingResult = result,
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
                result.hopSummary
                    ?: "抓取到 ${result.discoveredDomains.size} 个免翻镜像（发布页：${result.publishPageUrl ?: result.sourceUrl}）"
            } else {
                "镜像抓取失败：${result.errorMessage ?: "未提取到有效域名"}"
            }
            _uiState.update {
                it.copy(
                    isDiscoveringMirrors = false,
                    lastMirrorResult = result,
                    statusBanner = msg,
                )
            }
        }
    }

    fun selectBoard(board: BoardType) {
        _uiState.update {
            it.copy(
                selectedBoard = board,
                searchResult = if (it.selectedBoard != board) null else it.searchResult,
            )
        }
        if (_uiState.value.subMode == DebugSubMode.BOARD_LIST) {
            loadBoardPage(board, 1)
        }
    }

    fun switchSubMode(mode: DebugSubMode) {
        _uiState.update { it.copy(subMode = mode) }
        if (mode == DebugSubMode.BOARD_LIST && _uiState.value.boardPageResult == null) {
            loadBoardPage(_uiState.value.selectedBoard, 1)
        }
    }

    fun loadBoardPage(board: BoardType = _uiState.value.selectedBoard, page: Int = 1) {
        boardLoadJob?.cancel()
        previewObserveJob?.cancel()
        repository.cancelPreviewPrefetch()

        boardLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedBoard = board,
                    isLoadingBoard = true,
                    statusBanner = null,
                )
            }
            val result = repository.fetchBoardPage(board = board, page = page)
            _uiState.update {
                it.copy(
                    isLoadingBoard = false,
                    boardPageResult = result,
                    previews = emptyMap(),
                    statusBanner = result.diagnostics.failoverNotice ?: it.statusBanner,
                )
            }

            val tids = result.threads.map { it.tid }
            if (tids.isNotEmpty()) {
                previewObserveJob = launch {
                    repository.observePreviews(tids).collect { previewMap ->
                        _uiState.update { it.copy(previews = previewMap) }
                    }
                }
                repository.schedulePreviewPrefetch(result.threads)
            }
        }
    }

    fun clearPreviewCache() {
        viewModelScope.launch {
            val deleted = repository.clearPreviewCache()
            _uiState.update {
                it.copy(
                    previews = emptyMap(),
                    statusBanner = "已清空预览缓存（共清理 $deleted 条）",
                )
            }
            val currentThreads = _uiState.value.boardPageResult?.threads.orEmpty()
            if (currentThreads.isNotEmpty()) {
                repository.schedulePreviewPrefetch(currentThreads)
            }
        }
    }

    fun updateSearchKeyword(keyword: String) {
        _uiState.update { it.copy(searchKeyword = keyword) }
    }

    fun executeSearch(page: Int = 1) {
        val state = _uiState.value
        val sid = if (page > 1) state.searchResult?.searchSessionId else null
        viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true, statusBanner = null) }
            val result = repository.searchInBoard(
                fid = state.selectedBoard.fid,
                keyword = state.searchKeyword,
                page = page,
                sid = sid,
            )
            _uiState.update {
                it.copy(
                    isSearching = false,
                    searchResult = result,
                )
            }
        }
    }

    fun openThreadDetail(thread: ThreadSummary) {
        detailLoadJob?.cancel()
        detailLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeDetailThread = thread,
                    isLoadingDetail = true,
                    threadDetail = null,
                )
            }
            val detail = repository.fetchThreadDetail(thread)
            _uiState.update {
                it.copy(
                    isLoadingDetail = false,
                    threadDetail = detail,
                )
            }
        }
    }

    fun closeThreadDetail() {
        detailLoadJob?.cancel()
        _uiState.update {
            it.copy(
                activeDetailThread = null,
                isLoadingDetail = false,
                threadDetail = null,
            )
        }
    }

    fun clearStatusBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    class Factory(
        private val repository: T66yRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return Stage2DebugViewModel(repository) as T
        }
    }
}
