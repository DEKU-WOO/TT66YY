package com.tt66yy.reader.data.model

/**
 * BT 下载资源项（从一楼正文 HTML 与纯文本双通道提取）。
 */
data class BtResourceItem(
    val hash: String,
    val rmdownUrl: String,
    val torrentFileName: String,
    /** 若 hash 长度 >= 43（前 3 位前缀 + 40 位 SHA1），0ms 离线派生的磁力链接 */
    val offlineMagnet: String?,
)

/**
 * 三模态帖子详情解析结果。
 */
data class ThreadDetail(
    val tid: String,
    val fid: Int,
    val detailMode: DetailMode,
    val title: String,
    val author: String,
    val authorUid: String?,
    val postTime: String,
    /** 纯看图 / BT 预览图 / 文学技术贴穿插图片 */
    val images: List<String>,
    /** 文学/技术只看楼主无缝拼接后的纯文本，或看图区楼主简短说明 */
    val stitchedText: String,
    /** 规范化后的分段列表 */
    val paragraphs: List<String>,
    /** 只看楼主已拼接的页数 */
    val loadedAuthorPages: Int,
    /** 只看楼主总页数（估算或解析值） */
    val totalAuthorPages: Int,
    /** 是否还有更多未自动拉取的楼主页（超过单次上限 15 页） */
    val hasMoreAuthorPages: Boolean,
    /** 强力去噪剔除的引用框总数 */
    val removedQuoteCount: Int,
    /** BT 下载区提取的资源列表 */
    val btResources: List<BtResourceItem>,
    /** 诊断信息 */
    val diagnostics: NetworkDiagnostics,
)
