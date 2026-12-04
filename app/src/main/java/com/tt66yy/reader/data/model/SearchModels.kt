package com.tt66yy.reader.data.model

/**
 * 单版块搜索结果（强制锁定 fid，强制按发帖时间逆序 orderway=postdate&asc=desc）。
 */
data class SearchResult(
    val board: BoardType,
    val keyword: String,
    val currentPage: Int,
    val totalPages: Int,
    val hasNextPage: Boolean,
    val searchSessionId: String?,
    val threads: List<ThreadSummary>,
    /** 站点返回的提示框原始中文文本（如未登录、搜索间隔限制、无结果等） */
    val siteNotice: String?,
    val diagnostics: NetworkDiagnostics,
)
