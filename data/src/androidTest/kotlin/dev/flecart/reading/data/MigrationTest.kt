package dev.flecart.reading.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.BookTermEntity
import dev.flecart.reading.data.db.MinedBookEntity
import dev.flecart.reading.data.repo.LibraryRepositoryImpl
import dev.flecart.reading.data.repo.ReadingPosition
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Schema upgrades keep the learner's data: every migration is checked against the exported schemas/. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val name = "migration-test-${System.nanoTime()}.db"

    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @After fun tearDown() { context.deleteDatabase(name) }

    @Test fun v1DataSurvivesMigrationTo2() = runBlocking {
        helper.createDatabase(name, 1).apply {
            execSQL("INSERT INTO books (id, title, author, language, description, coverPath, chapterCount, addedAtMillis) VALUES (1, '书', '作者', 'zh', NULL, NULL, 2, 100)")
            execSQL("INSERT INTO chapters (bookId, `index`, title, text) VALUES (1, 0, '一', '甲\n乙'), (1, 1, '二', '丙')")
            execSQL("INSERT INTO reading_positions (bookId, chapterIndex, paragraphIndex, updatedAtMillis) VALUES (1, 1, 3, 200)")
            execSQL("INSERT INTO words (word, status, encounters, lookups, updatedAtMillis) VALUES ('知道', 'KNOWN', 5, 2, 300)")
            execSQL(
                """INSERT INTO cards (word, type, sentence, bookId, chapterIndex, state, stability, difficulty, dueMillis,
                   lastReviewMillis, reps, lapses, scheduledDays, learningStep, createdAtMillis, suspended)
                   VALUES ('知道', 'AUDIO', NULL, 1, 0, 'REVIEW', 12.5, 4.0, 999, 400, 3, 0, 12, 0, 50, 0)"""
            )
            close()
        }
        // Validates the migrated schema against schemas/.../2.json (tables, columns, keys, indices).
        helper.runMigrationsAndValidate(name, 2, true, *AppDatabase.MIGRATIONS).close()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(*AppDatabase.MIGRATIONS).build()
        try {
            val library = LibraryRepositoryImpl(db, context.cacheDir)
            assertEquals(listOf("甲", "乙"), library.chapter(1, 0).paragraphs)
            assertEquals(ReadingPosition(1, 3), library.position(1))
            assertEquals("KNOWN", db.words().word("知道")!!.status)
            assertEquals(12.5, db.cards().cardsForWord("知道").single().stability, 0.0)

            // The new tables work, and their rows go with the book.
            db.bookTerms().insertIgnore(listOf(BookTermEntity(1, "越之恒", "NAME", "MINED", null, null)))
            db.bookTerms().markMined(MinedBookEntity(1, 500))
            assertTrue(db.bookTerms().isMined(1))
            library.deleteBook(1)
            assertEquals(emptyList<BookTermEntity>(), db.bookTerms().termsOnce(1))
            assertFalse(db.bookTerms().isMined(1))
        } finally {
            db.close()
        }
    }
}
