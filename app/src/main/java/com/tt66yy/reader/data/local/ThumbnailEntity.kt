package com.tt66yy.reader.data.local

import androidx.room.Entity

/**
 * 独立列表缩略图表（按 tid + slotIndex 拆行存储，避免单行 BLOB 触发 SQLite 2MB CursorWindow 上限）。
 * 每张缩略图降采样至 <= 256px 并以高压缩比 WebP（质量 48）存储，单张约 5~10 KB。
 */
@Entity(
    tableName = "thread_thumbnails",
    primaryKeys = ["tid", "slotIndex"],
)
data class ThumbnailEntity(
    val tid: String,
    val slotIndex: Int,
    val data: ByteArray,
    val updatedAt: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ThumbnailEntity) return false
        return tid == other.tid &&
            slotIndex == other.slotIndex &&
            updatedAt == other.updatedAt &&
            data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = tid.hashCode()
        result = 31 * result + slotIndex
        result = 31 * result + data.contentHashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}
