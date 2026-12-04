package dev.flecart.reading.data

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.BookEntity
import dev.flecart.reading.data.db.ChapterEntity
import dev.flecart.reading.data.repo.BackupRepositoryImpl
import dev.flecart.reading.data.repo.CardRepositoryImpl
import dev.flecart.reading.data.repo.LibraryRepositoryImpl
import dev.flecart.reading.data.repo.ReadingPosition
import dev.flecart.reading.data.repo.WordRepositoryImpl
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.WordStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BackupRepositoryTest {
    private val name = "backup-test-${System.nanoTime()}.db"
    private val prefsA = "bk_reader_${System.nanoTime()}"
    private val prefsB = "bk_tutor_${System.nanoTime()}"
    private val prefsSecret = "bk_ai_${System.nanoTime()}"
    private val dbFile: File get() = context.getDatabasePath(name)
    private lateinit var db: AppDatabase
    private var now = 1_700_000_000_000L

    @get:Rule val migrations = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    private fun open(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(*AppDatabase.MIGRATIONS).build()
    private fun prefs(n: String) = context.getSharedPreferences(n, Context.MODE_PRIVATE)
    private fun backup(target: AppDatabase) =
        BackupRepositoryImpl(target, dbFile, ::prefs, listOf(prefsA, prefsB), closeDatabase = { target.close() }, clock = { now })

    @Before fun setUp() { db = open() }

    @After fun tearDown() {
        if (db.isOpen) db.close()
        context.deleteDatabase(name)
        listOf(prefsA, prefsB, prefsSecret).forEach { prefs(it).edit().clear().commit(); context.deleteSharedPreferences(it) }
    }

    @Test fun exportWipeImportRoundTrip() = runBlocking {
        val words = WordRepositoryImpl(db) { now }
        val cards = CardRepositoryImpl(db, ::fakeScheduler, { now })
        val library = LibraryRepositoryImpl(db, context.cacheDir, clock = { now })
        val bookId = db.books().insertBook(BookEntity(title = "活着", author = "余华", language = "zh", description = null,
            coverPath = null, chapterCount = 2, addedAtMillis = now))
        db.books().insertChapters(listOf(ChapterEntity(bookId = bookId, index = 0, title = "一", text = "第一段\n第二段"),
            ChapterEntity(bookId = bookId, index = 1, title = "二", text = "第三段")))
        library.savePosition(bookId, ReadingPosition(1, 7))
        words.setStatus("知道", WordStatus.KNOWN)
        words.setStatus("忽略", WordStatus.IGNORED)
        cards.addCardsForWord("恐怕", "恐怕要下雨了。", bookId, 0)
        val reviewed = cards.review(cards.dueCards(now).first().id, Rating.GOOD, now, answer = "I'm afraid")
        prefs(prefsA).edit().putFloat("font", 1.25f).putBoolean("pinyin", true).putString("theme", "sepia")
            .putStringSet("set", setOf("a", "b")).putLong("big", 1L shl 40).putInt("n", 3).commit()
        prefs(prefsB).edit().putBoolean("placement_done", true).commit()
        prefs(prefsSecret).edit().putString("api_key_enc", "SECRET").commit()

        val out = ByteArrayOutputStream()
        backup(db).export(out)
        val bytes = out.toByteArray()

        // The archive has the manifest, the DB and only the listed prefs.
        val names = ZipInputStream(ByteArrayInputStream(bytes)).use { z -> generateSequence { z.nextEntry }.map { it.name }.toList() }
        assertTrue(names.containsAll(listOf("manifest.json", "db/reading.db", "prefs/$prefsA.json", "prefs/$prefsB.json")))
        assertFalse(names.any { prefsSecret in it })
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("SECRET"))

        // Wipe everything.
        db.clearAllTables()
        prefs(prefsA).edit().clear().putString("theme", "dark").commit()
        prefs(prefsB).edit().clear().commit()
        assertEquals(0, cards.dueCards(now + 365 * DAY).size)

        backup(db).import(ByteArrayInputStream(bytes))
        assertFalse("import closes the live DB", db.isOpen)

        db = open()
        val words2 = WordRepositoryImpl(db) { now }
        val cards2 = CardRepositoryImpl(db, ::fakeScheduler, { now })
        val library2 = LibraryRepositoryImpl(db, context.cacheDir, clock = { now })
        assertEquals(listOf("活着"), library2.books().first().map { it.title })
        assertEquals(ReadingPosition(1, 7), library2.position(bookId))
        assertEquals(listOf("第三段"), library2.chapter(bookId, 1).paragraphs)
        assertEquals(WordStatus.KNOWN, words2.status("知道"))
        assertEquals(WordStatus.IGNORED, words2.status("忽略"))
        assertEquals(WordStatus.LEARNING, words2.status("恐怕"))
        val all = db.cards().cardsForWord("恐怕")
        assertEquals(4, all.size)
        assertEquals(10.0, all.single { it.id == reviewed.id }.stability, 0.0)
        assertEquals("I'm afraid", db.cards().logsForCard(reviewed.id).single().answer)
        assertEquals(3, cards2.dueCards(now).size)

        assertEquals(1.25f, prefs(prefsA).getFloat("font", 0f))
        assertEquals(true, prefs(prefsA).getBoolean("pinyin", false))
        assertEquals("sepia", prefs(prefsA).getString("theme", null))
        assertEquals(setOf("a", "b"), prefs(prefsA).getStringSet("set", null))
        assertEquals(1L shl 40, prefs(prefsA).getLong("big", 0))
        assertEquals(3, prefs(prefsA).getInt("n", 0))
        assertTrue(prefs(prefsB).getBoolean("placement_done", false))
        assertEquals("SECRET", prefs(prefsSecret).getString("api_key_enc", null))   // untouched
        assertTrue(dbFile.parentFile!!.listFiles()!!.none { it.name.startsWith("backup-import-") })
    }

    /** A backup zip whose database is a schema v1 file (as made by the first release), with one book and one known word. */
    private fun v1Backup(tamperIdentity: Boolean = false): ByteArray {
        val v1Name = "backup-v1-${System.nanoTime()}.db"
        migrations.createDatabase(v1Name, 1).apply {
            execSQL("INSERT INTO books (id, title, author, language, description, coverPath, chapterCount, addedAtMillis) VALUES (7, '旧书', NULL, 'zh', NULL, NULL, 1, 1)")
            execSQL("INSERT INTO chapters (bookId, `index`, title, text) VALUES (7, 0, '一', '第一段')")
            execSQL("INSERT INTO words (word, status, encounters, lookups, updatedAtMillis) VALUES ('知道', 'KNOWN', 3, 1, 1)")
            if (tamperIdentity) execSQL("UPDATE room_master_table SET identity_hash = 'tampered'")
            close()
        }
        val file = context.getDatabasePath(v1Name)
        val manifest = """{"format":"shudeng-backup","version":1,"createdAt":0,"dbVersion":1}""".toByteArray()
        return zipOf("manifest.json" to manifest, "db/reading.db" to file.readBytes()).also { context.deleteDatabase(v1Name) }
    }

    @Test fun backupFromSchemaV1IsMigratedOnNextOpen() = runBlocking {
        backup(db).import(ByteArrayInputStream(v1Backup()))
        db = open()
        val library = LibraryRepositoryImpl(db, context.cacheDir, clock = { now })
        assertEquals(listOf("旧书"), library.books().first().map { it.title })
        assertEquals(listOf("第一段"), library.chapter(7, 0).paragraphs)
        assertEquals(WordStatus.KNOWN, WordRepositoryImpl(db) { now }.status("知道"))
        // The v2 tables exist after the migration.
        assertEquals(emptyList<Any>(), db.bookTerms().termsOnce(7))
        assertFalse(db.bookTerms().isMined(7))
    }

    @Test fun backupFromSchemaV1WithUnknownIdentityIsRejected() {
        assertRejected(v1Backup(tamperIdentity = true), "schema")
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return out.toByteArray()
    }

    private fun assertRejected(bytes: ByteArray, messagePart: String) = runBlocking {
        try {
            backup(db).import(ByteArrayInputStream(bytes))
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue("'${e.message}' should mention '$messagePart'", e.message!!.contains(messagePart, ignoreCase = true))
        }
        assertTrue("rejected import keeps the DB open", db.isOpen)
        WordRepositoryImpl(db) { now }.setStatus("仍然", WordStatus.KNOWN)   // still usable
    }

    @Test fun corruptBackupsAreRejected() {
        val manifest = """{"format":"shudeng-backup","version":1,"createdAt":0,"dbVersion":1}""".toByteArray()
        assertRejected(ByteArray(300) { (it * 37).toByte() }, "manifest")
        assertRejected(zipOf("db/reading.db" to ByteArray(10)), "manifest")
        assertRejected(zipOf("manifest.json" to "{nope".toByteArray(), "db/reading.db" to ByteArray(10)), "JSON")
        assertRejected(zipOf("manifest.json" to """{"format":"other","version":1}""".toByteArray(), "db/reading.db" to ByteArray(10)), "format")
        assertRejected(zipOf("manifest.json" to """{"format":"shudeng-backup","version":9}""".toByteArray(), "db/reading.db" to ByteArray(10)), "version")
        assertRejected(zipOf("manifest.json" to manifest), "missing")
        assertRejected(zipOf("manifest.json" to manifest, "db/reading.db" to "not a database at all, just text".toByteArray()), "SQLite")
        // A real SQLite file that is not a Room DB of this app.
        val foreign = File(context.cacheDir, "foreign-${System.nanoTime()}.db")
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(foreign, null).use { it.execSQL("CREATE TABLE t(x)") }
        assertRejected(zipOf("manifest.json" to manifest, "db/reading.db" to foreign.readBytes()), "identity")
        foreign.delete()
        // A truncated real export.
        val out = ByteArrayOutputStream()
        runBlocking { backup(db).export(out) }
        val full = out.toByteArray()
        assertRejected(full.copyOf(full.size / 2), "")
    }
}
