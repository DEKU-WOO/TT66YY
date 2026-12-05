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

/**
 * 按会员名全站搜索结果（支持自动提取每条帖子的真实所属 fid 与无缝翻页）。
 */
data class AuthorSearchResult(
    val author: String,
    val currentPage: Int,
    val totalPages: Int,
    val hasNextPage: Boolean,
    val searchSessionId: String?,
    val nextPageUrl: String? = null,
    val threads: List<ThreadSummary>,
    val siteNotice: String?,
    val diagnostics: NetworkDiagnostics,
)
