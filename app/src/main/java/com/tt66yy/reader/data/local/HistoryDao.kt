package com.tt66yy.reader.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class HistoryDateCount(
    val visitDate: String,
    val count: Int,
)

@Dao
interface HistoryDao {
    @Query(
        """
        SELECT * FROM browsing_history
        WHERE (:fid IS NULL OR fid = :fid)
          AND (:visitDate IS NULL OR visitDate = :visitDate)
        ORDER BY isBookmarked DESC, visitedAt DESC
        """,
    )
    fun observeHistory(fid: Int?, visitDate: String?): Flow<List<HistoryEntity>>

    @Query(
        """
        SELECT visitDate, COUNT(*) AS count
        FROM browsing_history
        GROUP BY visitDate
        ORDER BY visitDate DESC
        """,
    )
    fun observeAvailableDates(): Flow<List<HistoryDateCount>>

    @Query("SELECT * FROM browsing_history WHERE tid = :tid LIMIT 1")
    suspend fun getByTid(tid: String): HistoryEntity?

    @Query("SELECT isBookmarked FROM browsing_history WHERE tid = :tid LIMIT 1")
    fun observeIsBookmarked(tid: String): Flow<Boolean?>

    @Query("SELECT tid FROM browsing_history WHERE isBookmarked = 1")
    fun observeBookmarkedTids(): Flow<List<String>>

    @Upsert
    suspend fun upsert(entity: HistoryEntity)

    @Query("UPDATE browsing_history SET isBookmarked = :isBookmarked WHERE tid = :tid")
    suspend fun updateBookmark(tid: String, isBookmarked: Boolean): Int

    @Query(
        """
        UPDATE browsing_history
        SET readProgressPercent = :readProgressPercent,
            savedChunkIndex = :savedChunkIndex,
            savedScrollOffset = :savedScrollOffset,
            savedLoadedPages = :savedLoadedPages
        WHERE tid = :tid
        """,
    )
    suspend fun updateReadingProgress(
        tid: String,
        readProgressPercent: Int,
        savedChunkIndex: Int,
        savedScrollOffset: Int,
        savedLoadedPages: Int,
    )

    @Query("DELETE FROM browsing_history WHERE tid = :tid")
    suspend fun deleteByTid(tid: String)

    @Query("DELETE FROM browsing_history WHERE isBookmarked = 0")
    suspend fun clearHistory(): Int
}
