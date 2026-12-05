package com.tt66yy.reader.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 浏览历史与纯文阅读进度表：
 * - 以 tid 为主键做 Upsert，重复访问同一帖自动顶置不产生重复记录；
 * - readProgressPercent / savedChunkIndex / savedScrollOffset / savedLoadedPages
 *   仅在成人文学区 (fid=20) 与技术讨论区 (fid=7) 写入，其余版块保持 null。
 */
@Entity(
    tableName = "browsing_history",
    indices = [
        Index(value = ["visitedAt"]),
        Index(value = ["visitDate"]),
        Index(value = ["fid", "visitDate"]),
    ],
)
data class HistoryEntity(
    @PrimaryKey
    val tid: String,
    val fid: Int,
    val title: String,
    val author: String,
    val threadUrl: String,
    val thumbnailUrl: String?,
    val summarySnippet: String?,
    val visitedAt: Long,
    val visitDate: String,
    val readProgressPercent: Int? = null,
    val savedChunkIndex: Int? = null,
    val savedScrollOffset: Int? = null,
    val savedLoadedPages: Int? = null,
    @ColumnInfo(defaultValue = "0")
    val isBookmarked: Boolean = false,
)
