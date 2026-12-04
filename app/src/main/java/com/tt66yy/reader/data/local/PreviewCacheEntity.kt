package com.tt66yy.reader.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 列表页异步预览缓存表：记录帖子前 4 张图、总图数、纯文前 50 字摘要及楼主 uid。
 */
@Entity(tableName = "thread_preview_cache")
data class PreviewCacheEntity(
    @PrimaryKey
    val tid: String,
    val fid: Int,
    val previewImagesJson: String,
    val totalImageCount: Int,
    val textSummary: String,
    val authorUid: String?,
    val updatedAt: Long,
)
