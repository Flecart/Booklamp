package dev.flecart.reading.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        BookEntity::class, ChapterEntity::class, ReadingPositionEntity::class, WordEntity::class,
        CardEntity::class, ReviewLogEntity::class, TutorSessionEntity::class,
        BookTermEntity::class, MinedBookEntity::class, AiTermPassEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun books(): BookDao
    abstract fun words(): WordDao
    abstract fun cards(): CardDao
    abstract fun tutor(): TutorDao
    abstract fun bookTerms(): BookTermDao

    companion object {
        const val NAME = "reading.db"

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, NAME).addMigrations(*MIGRATIONS).build()

        /** v2 (Wave 4): per-book lexicon tables. The SQL matches schemas/.../2.json exactly. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `book_terms` (`bookId` INTEGER NOT NULL, `text` TEXT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `source` TEXT NOT NULL, `pinyin` TEXT, `gloss` TEXT, PRIMARY KEY(`bookId`, `text`), " +
                        "FOREIGN KEY(`bookId`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `mined_books` (`bookId` INTEGER NOT NULL, `minedAtMillis` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`bookId`), FOREIGN KEY(`bookId`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ai_term_passes` (`bookId` INTEGER NOT NULL, `chapterIndex` INTEGER NOT NULL, " +
                        "`doneAtMillis` INTEGER NOT NULL, PRIMARY KEY(`bookId`, `chapterIndex`), " +
                        "FOREIGN KEY(`bookId`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
            }
        }

        /** Every migration, oldest first. There is no destructive fallback: learning progress must survive upgrades. */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

        /** Room identity hashes of the older schema versions that [MIGRATIONS] upgrade (see schemas/), for backups. */
        val PAST_IDENTITY_HASHES: Map<Int, String> = mapOf(1 to "9ed8c0b9c6aabf36e11f21ad5aff2ff4")
    }
}
