package com.tt66yy.reader.data.model

/**
 * 帖子详情三模态浏览模式定位。
 */
enum class DetailMode(val label: String) {
    /** 文学/技术只看楼主无缝拼接模式 */
    TEXT_READER("只看楼主"),

    /** 纯看图画廊模式 */
    IMAGE_GALLERY("纯看图"),

    /** 看图 + BT 取种模式 */
    BT_DOWNLOAD("看图+BT"),
}

/**
 * 固定 8 大核心版块，顺序与 fid 严格遵循项目宪法（AGENTS.md）。
 */
enum class BoardType(
    val fid: Int,
    val displayName: String,
    val shortTitle: String,
    val detailMode: DetailMode,
) {
    LITERATURE(fid = 20, displayName = "成人文學交流區", shortTitle = "成人文學", detailMode = DetailMode.TEXT_READER),
    TECH(fid = 7, displayName = "技術討論區", shortTitle = "技術討論", detailMode = DetailMode.TEXT_READER),
    NEW_ERA(fid = 8, displayName = "新時代的我們", shortTitle = "新時代的我們", detailMode = DetailMode.IMAGE_GALLERY),
    DAGUERRE(fid = 16, displayName = "達蓋爾的旗幟", shortTitle = "達蓋爾的旗幟", detailMode = DetailMode.IMAGE_GALLERY),
    ANIME_BT(fid = 5, displayName = "動漫原創區", shortTitle = "動漫原創", detailMode = DetailMode.BT_DOWNLOAD),
    DOMESTIC_BT(fid = 25, displayName = "國產原創區", shortTitle = "國產原創", detailMode = DetailMode.BT_DOWNLOAD),
    CN_SUB_BT(fid = 26, displayName = "中字原創區", shortTitle = "中字原創", detailMode = DetailMode.BT_DOWNLOAD),
    ASIA_UNCENSORED_BT(fid = 2, displayName = "亞洲無碼原創區", shortTitle = "亞洲無碼", detailMode = DetailMode.BT_DOWNLOAD),
    AI_DECODED_BT(fid = 28, displayName = "AI破解原創區", shortTitle = "AI破解", detailMode = DetailMode.BT_DOWNLOAD);

    companion object {
        fun findByFidOrNull(fid: Int): BoardType? = entries.firstOrNull { it.fid == fid }

        fun fromFid(fid: Int): BoardType = findByFidOrNull(fid) ?: LITERATURE
    }
}

/**
 * 列表页解析出的帖子摘要项。
 */
data class ThreadSummary(
    val tid: String,
    val fid: Int,
    val title: String,
    val relativeUrl: String,
    val author: String,
    val postDate: String,
    val replyCount: Int,
)

/**
 * 列表页异步预取并持久化到 Room 的预览信息。
 */
data class ThreadPreview(
    val tid: String,
    val fid: Int,
    val previewImages: List<String>,
    val totalImageCount: Int,
    val textSummary: String,
    val authorUid: String?,
    val updatedAt: Long,
    /** 是否在本次会话中刚刚实时抓取（false 表示直接命中本地缓存） */
    val isFreshlyFetched: Boolean = false,
)

/**
 * 版块列表页解析结果。
 */
data class BoardPageResult(
    val board: BoardType,
    val currentPage: Int,
    val totalPages: Int,
    val hasNextPage: Boolean,
    val threads: List<ThreadSummary>,
    val skippedPinnedCount: Int,
    val diagnostics: NetworkDiagnostics,
)

/**
 * 首页辅助解析出的各版块今日发帖数。
 */
data class BoardTodayCount(
    val fid: Int,
    val todayCount: Int,
)
