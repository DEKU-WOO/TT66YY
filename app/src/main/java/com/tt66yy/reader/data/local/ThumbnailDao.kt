package com.tt66yy.reader.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ThumbnailDao {
    @Upsert
    suspend fun upsertThumbnails(items: List<ThumbnailEntity>)

    @Query("SELECT * FROM thread_thumbnails WHERE tid = :tid AND slotIndex = :slotIndex LIMIT 1")
    suspend fun getThumbnail(tid: String, slotIndex: Int): ThumbnailEntity?

    @Query("SELECT * FROM thread_thumbnails WHERE tid = :tid ORDER BY slotIndex ASC")
    suspend fun getThumbnailsByTid(tid: String): List<ThumbnailEntity>

    @Query("SELECT DISTINCT tid FROM thread_thumbnails WHERE tid IN (:tids)")
    fun observeAvailableThumbnailTids(tids: List<String>): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM thread_thumbnails WHERE tid = :tid")
    suspend fun countByTid(tid: String): Int

    @Query("DELETE FROM thread_thumbnails WHERE updatedAt < :cutoffMillis")
    suspend fun deleteOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM thread_thumbnails")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM thread_thumbnails")
    suspend fun getTotalCount(): Int

    @Query("SELECT COALESCE(SUM(LENGTH(data)), 0) FROM thread_thumbnails")
    suspend fun getTotalBytes(): Long
}
