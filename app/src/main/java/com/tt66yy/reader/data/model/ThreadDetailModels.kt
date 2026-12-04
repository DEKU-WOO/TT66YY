package com.tt66yy.reader.data.model

/**
 * BT 下载资源项（从一楼正文 HTML 与纯文本双通道提取）。
 */
data class BtResourceItem(
    val hash: String,
    val rmdownUrl: String,
    val torrentFileName: String,
    /** 经过安卓/NAS 非法字符清洗、截断 <= 100 字符且确保 .torrent 结尾的安全文件名 */
    val safeTorrentFileName: String,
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
    /** 主楼底部 Posted: 发帖时间 */
    val postDate: String,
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
    /** 是否还有更多未自动拉取的楼主页（单次分批上限 5 页） */
    val hasMoreAuthorPages: Boolean,
    /** 下一次按需续载的起始页码 */
    val nextPageToLoad: Int = 2,
    /** 是否因站点 toread=2 超长帖截断 Bug 自动降级为常规分页按层主名过滤 */
    val usedFallbackAuthorFilter: Boolean = false,
    /** 已成功拼接的楼主楼层总数 */
    val authorFloorCount: Int = 0,
    /** 强力去噪剔除的引用框总数 */
    val removedQuoteCount: Int,
    /** BT 下载区提取的资源列表 */
    val btResources: List<BtResourceItem>,
    /** 诊断信息 */
    val diagnostics: NetworkDiagnostics,
)
