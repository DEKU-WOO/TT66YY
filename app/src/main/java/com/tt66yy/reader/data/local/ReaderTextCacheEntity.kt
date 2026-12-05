package com.tt66yy.reader.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 近期长文正文缓存表（仅保留最近阅读的 30 篇文学区/技术区正文，用于 0ms 秒开与精准进度恢复）。
 */
@Entity(
    tableName = "reader_text_cache",
    indices = [
        Index(value = ["updatedAt"]),
    ],
)
data class ReaderTextCacheEntity(
    @PrimaryKey
    val tid: String,
    val paragraphsJson: String,
    val authorName: String,
    val authorUid: String?,
    val postTime: String,
    val loadedPages: Int,
    val hasMorePages: Boolean,
    val removedQuoteCount: Int,
    val updatedAt: Long,
)
