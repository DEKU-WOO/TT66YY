package com.tt66yy.reader.data.model

import org.jsoup.nodes.Element

/**
 * 单个完整楼主楼层（用于 >= 10,000 字完整楼层封顶分批，绝不从单楼层中间硬截断）。
 */
data class AuthorFloor(
    val paragraphs: List<String>,
    val images: List<String>,
    val imageFallbackMap: Map<String, String> = emptyMap(),
) {
    val charCount: Int
        get() = paragraphs.sumOf { it.length }
}

/**
 * 待续载的楼主楼层条目：
 * - [Parsed]：已解析完成的完整楼层；
 * - [LazyElement]：页内早停后保留的未解析正文节点，续载时再按需解析，避免首屏全量清洗上千楼层。
 */
sealed interface PendingAuthorFloor {
    data class Parsed(val floor: AuthorFloor) : PendingAuthorFloor

    class LazyElement(
        val contentElement: Element,
        val baseUrl: String,
    ) : PendingAuthorFloor
}

/**
 * 纯文阅读器不可变渲染子块（在 Dispatchers.Default 后台协程预计算，供 LazyColumn 零掉帧消费）。
 */
data class ReaderChunk(
    val id: String,
    val text: String,
    val isFirstChunkOfParagraph: Boolean,
    val isLastChunkOfParagraph: Boolean,
)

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
    /** 高清主图加载失败时的原缩略图回退映射（primaryUrl -> fallbackThumbUrl） */
    val imageFallbackMap: Map<String, String> = emptyMap(),
    /** 文学/技术只看楼主无缝拼接后的纯文本，或看图区楼主简短说明 */
    val stitchedText: String,
    /** 规范化后的分段列表 */
    val paragraphs: List<String>,
    /** 当前已展示正文字数（纯段落字数累计） */
    val displayedCharCount: Int = paragraphs.sumOf { it.length },
    /** 当前页内尚未展开的待续载楼主楼层队列（支持惰性 DOM 节点，0 网络延迟秒开） */
    val pendingAuthorFloors: List<PendingAuthorFloor> = emptyList(),
    /** 只看楼主已拉取的页数 */
    val loadedAuthorPages: Int,
    /** 只看楼主总页数（估算或解析值） */
    val totalAuthorPages: Int,
    /** 是否还有更多未拉取的楼主页 */
    val hasMoreAuthorPages: Boolean,
    /** 下一次按需续载的起始页码 */
    val nextPageToLoad: Int = 2,
    /** 是否因站点 toread=2 超长帖截断 Bug 自动降级为常规分页按层主名过滤 */
    val usedFallbackAuthorFilter: Boolean = false,
    /** 是否已完成 toread=2 截断探测 */
    val hasCheckedTruncateFallback: Boolean = false,
    /** 帖子回复数提示（供延迟截断探测使用） */
    val fallbackReplyCount: Int = 0,
    /** 原始相对路径（供延迟降级常规分页使用） */
    val relativeUrl: String? = null,
    /** 当前屏幕已展示的楼主楼层数 */
    val displayedFloorCount: Int = 0,
    /** 强力去噪剔除的引用框总数 */
    val removedQuoteCount: Int,
    /** BT 下载区提取的资源列表 */
    val btResources: List<BtResourceItem>,
    /** 诊断信息 */
    val diagnostics: NetworkDiagnostics,
) {
    /** 当前已抓到页内、尚未展开的本地剩余楼层数 */
    val pendingFloorCount: Int
        get() = pendingAuthorFloors.size

    /** 是否仍有待展开的本地剩余楼层或未拉取的后续楼主页 */
    val hasMoreContent: Boolean
        get() = pendingFloorCount > 0 || hasMoreAuthorPages
}
