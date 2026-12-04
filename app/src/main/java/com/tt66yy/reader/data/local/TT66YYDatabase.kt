package com.tt66yy.reader.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [PreviewCacheEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class TT66YYDatabase : RoomDatabase() {
    abstract fun previewCacheDao(): PreviewCacheDao

    companion object {
        private const val DB_NAME = "tt66yy_reader.db"

        fun create(context: Context): TT66YYDatabase = Room.databaseBuilder(
            context.applicationContext,
            TT66YYDatabase::class.java,
            DB_NAME,
        )
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
    }
}
