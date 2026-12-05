package com.tt66yy.reader.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

@Dao
interface ReaderTextCacheDao {
    @Query("SELECT * FROM reader_text_cache WHERE tid = :tid LIMIT 1")
    suspend fun getByTid(tid: String): ReaderTextCacheEntity?

    @Upsert
    suspend fun upsert(entity: ReaderTextCacheEntity)

    @Query(
        """
        DELETE FROM reader_text_cache
        WHERE tid NOT IN (
            SELECT tid FROM reader_text_cache ORDER BY updatedAt DESC LIMIT :maxRows
        )
        """,
    )
    suspend fun trimToMaxRows(maxRows: Int = 30): Int

    @Query("DELETE FROM reader_text_cache WHERE tid = :tid")
    suspend fun deleteByTid(tid: String)

    @Query("DELETE FROM reader_text_cache")
    suspend fun clearAll(): Int
}
