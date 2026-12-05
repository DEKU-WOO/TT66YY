package com.tt66yy.reader.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PreviewCacheEntity::class,
        ThumbnailEntity::class,
        HistoryEntity::class,
        ReaderTextCacheEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class TT66YYDatabase : RoomDatabase() {
    abstract fun previewCacheDao(): PreviewCacheDao
    abstract fun thumbnailDao(): ThumbnailDao
    abstract fun historyDao(): HistoryDao
    abstract fun readerTextCacheDao(): ReaderTextCacheDao

    companion object {
        private const val DB_NAME = "tt66yy_reader.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `thread_thumbnails` (
                        `tid` TEXT NOT NULL,
                        `slotIndex` INTEGER NOT NULL,
                        `data` BLOB NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`tid`, `slotIndex`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `browsing_history` (
                        `tid` TEXT NOT NULL,
                        `fid` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `author` TEXT NOT NULL,
                        `threadUrl` TEXT NOT NULL,
                        `thumbnailUrl` TEXT,
                        `summarySnippet` TEXT,
                        `visitedAt` INTEGER NOT NULL,
                        `visitDate` TEXT NOT NULL,
                        `readProgressPercent` INTEGER,
                        `savedChunkIndex` INTEGER,
                        `savedScrollOffset` INTEGER,
                        `savedLoadedPages` INTEGER,
                        PRIMARY KEY(`tid`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_browsing_history_visitedAt` ON `browsing_history` (`visitedAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_browsing_history_visitDate` ON `browsing_history` (`visitDate`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_browsing_history_fid_visitDate` ON `browsing_history` (`fid`, `visitDate`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reader_text_cache` (
                        `tid` TEXT NOT NULL,
                        `paragraphsJson` TEXT NOT NULL,
                        `authorName` TEXT NOT NULL,
                        `authorUid` TEXT,
                        `postTime` TEXT NOT NULL,
                        `loadedPages` INTEGER NOT NULL,
                        `hasMorePages` INTEGER NOT NULL,
                        `removedQuoteCount` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`tid`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_reader_text_cache_updatedAt` ON `reader_text_cache` (`updatedAt`)",
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE browsing_history ADD COLUMN isBookmarked INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        fun create(context: Context): TT66YYDatabase = Room.databaseBuilder(
            context.applicationContext,
            TT66YYDatabase::class.java,
            DB_NAME,
        )
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
            .build()
    }
}
