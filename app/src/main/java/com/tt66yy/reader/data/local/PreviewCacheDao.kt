package com.tt66yy.reader.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PreviewCacheDao {
    @Query("SELECT * FROM thread_preview_cache WHERE tid IN (:tids)")
    fun observeByTids(tids: List<String>): Flow<List<PreviewCacheEntity>>

    @Query("SELECT * FROM thread_preview_cache WHERE tid = :tid LIMIT 1")
    suspend fun getByTid(tid: String): PreviewCacheEntity?

    @Upsert
    suspend fun upsert(entity: PreviewCacheEntity)

    @Query("DELETE FROM thread_preview_cache WHERE updatedAt < :expireBefore")
    suspend fun deleteExpired(expireBefore: Long): Int

    @Query(
        """
        DELETE FROM thread_preview_cache
        WHERE tid NOT IN (
            SELECT tid FROM thread_preview_cache ORDER BY updatedAt DESC LIMIT :maxRows
        )
        """,
    )
    suspend fun trimToMaxRows(maxRows: Int): Int

    @Query("DELETE FROM thread_preview_cache")
    suspend fun clearAll(): Int

    @Query("SELECT COUNT(*) FROM thread_preview_cache")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM thread_preview_cache WHERE fid IN (20, 7)")
    suspend fun countTextThreads(): Int

    @Query("SELECT COUNT(*) FROM thread_preview_cache WHERE fid NOT IN (20, 7)")
    suspend fun countMediaAndBtThreads(): Int

    @Query("SELECT MIN(updatedAt) FROM thread_preview_cache")
    suspend fun oldestUpdatedAt(): Long?
}
