package dev.flecart.reading.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        BookEntity::class, ChapterEntity::class, ReadingPositionEntity::class, WordEntity::class,
        CardEntity::class, ReviewLogEntity::class, TutorSessionEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun books(): BookDao
    abstract fun words(): WordDao
    abstract fun cards(): CardDao
    abstract fun tutor(): TutorDao

    companion object {
        const val NAME = "reading.db"

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, NAME).build()
    }
}
