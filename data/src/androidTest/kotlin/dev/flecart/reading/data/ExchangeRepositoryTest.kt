package dev.flecart.reading.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.repo.BackupRepository
import dev.flecart.reading.data.repo.CardRepositoryImpl
import dev.flecart.reading.data.repo.ExchangeRepositoryImpl
import dev.flecart.reading.data.repo.FileSyncFolder
import dev.flecart.reading.data.repo.LibraryRepositoryImpl
import dev.flecart.reading.data.repo.MergeResult
import dev.flecart.reading.data.repo.ReadingPosition
import dev.flecart.reading.data.repo.SyncRepositoryImpl
import dev.flecart.reading.data.repo.WordRepositoryImpl
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.ParsedBook
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.WordStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ExchangeRepositoryTest {
    private var now = 1_700_000_000_000L
    private val phones = mutableListOf<Phone>()
    private val shared = File(context.cacheDir, "sync-${System.nanoTime()}").apply { mkdirs() }

    /** One phone: its own database and files. Books parse to a one-chapter book titled with the file's text. */
    private inner class Phone(val name: String) {
        val db = inMemoryDb()
        val dir = File(context.cacheDir, "xch-$name-${System.nanoTime()}").apply { mkdirs() }
        val library = LibraryRepositoryImpl(db, dir, { f ->
            ParsedBook(f.readText(), null, "zh", null, null, listOf(ParsedChapter(0, "一", listOf("段一", "段二"))))
        }) { now }
        val words = WordRepositoryImpl(db, { now }) { setOf("知道", "突然", "从来") }
        val cards = CardRepositoryImpl(db, ::fakeScheduler, { now })
        var backups = 0
        var failBackup = false
        val backup = object : BackupRepository {
            override suspend fun export(out: OutputStream) {
                if (failBackup) throw IOException("disk full")
                out.write("bk".toByteArray()); backups++
            }
            override suspend fun import(input: InputStream) = Unit
        }
        val exchange = ExchangeRepositoryImpl(db, dir, library, backup, { ws ->
            ws.associateWith { listOf(DictEntry(it, it, "pīn yīn", "pin1 yin1", listOf("meaning, \"quoted\""), 4, 1)) }
        }, { now }, device = name)
        val sync = SyncRepositoryImpl(exchange, context.getSharedPreferences("sync-test-$name-${System.nanoTime()}", 0),
            folderFor = { FileSyncFolder(shared) }, persist = { _, _ -> }, folderName = { "Shudeng" },
            deviceIdFile = File(dir, "device_id"), clock = { now })

        suspend fun export(books: Boolean = false): ByteArray =
            ByteArrayOutputStream().also { exchange.export(it, books) }.toByteArray()
        suspend fun merge(bytes: ByteArray, backupFirst: Boolean = false) = exchange.merge(ByteArrayInputStream(bytes), backupFirst)
        suspend fun card(word: String, type: CardType = CardType.WORD_IN_CONTEXT) = db.cards().cardOfType(word, type.name)
    }

    private fun phone(name: String) = Phone(name).also { phones += it }

    @After fun tearDown() {
        phones.forEach { it.db.close(); it.dir.deleteRecursively() }
        shared.deleteRecursively()
    }

    @Test fun mergeBringsEverythingAcrossAndTwiceChangesNothing() = runBlocking {
        val a = phone("a"); val b = phone("b")
        val book = a.library.importEpub("活着".byteInputStream(), "huozhe.epub")
        a.library.savePosition(book, ReadingPosition(0, 1))
        a.words.setStatus("知道", WordStatus.KNOWN)
        a.cards.addCardsForWord("恐怕", "恐怕要下雨了。", book, 0)
        val first = a.card("恐怕")!!
        a.cards.review(first.id, Rating.GOOD, now, answer = "afraid")

        val res = b.merge(a.export(books = true))
        assertEquals(1, res.books)
        val bBook = b.library.books().first().single()
        assertEquals("活着", bBook.title)
        assertEquals(ReadingPosition(0, 1), b.library.position(bBook.id))
        assertEquals(WordStatus.KNOWN, b.words.status("知道"))
        assertEquals(WordStatus.LEARNING, b.words.status("恐怕"))
        val copied = b.card("恐怕")!!
        assertEquals("the card points at B's copy of the book", bBook.id, copied.bookId)
        assertEquals(a.card("恐怕")!!.dueMillis, copied.dueMillis)
        val logs = b.db.cards().logsForCard(copied.id)
        assertEquals(1, logs.size); assertEquals("afraid", logs.single().answer)
        assertEquals(a.db.cards().all().size, b.db.cards().all().size)

        val again = b.merge(a.export(books = true))
        assertEquals(MergeResult(), again)
        assertEquals(1, b.library.books().first().size)
        assertEquals(1, b.db.cards().logsForCard(copied.id).size)
    }

    @Test fun lastReviewWinsAndBothPhonesConverge() = runBlocking {
        val a = phone("a"); val b = phone("b")
        a.cards.addCardsForWord("恐怕", "恐怕要下雨了。", null, null)
        b.merge(a.export())
        now += DAY
        a.cards.review(a.card("恐怕")!!.id, Rating.EASY, now)       // A reviews first
        now += DAY
        b.cards.review(b.card("恐怕")!!.id, Rating.AGAIN, now)      // B reviews later: B's copy wins everywhere

        val toA = a.merge(b.export())
        assertEquals(1, toA.cardsUpdated)
        assertEquals(b.card("恐怕")!!.dueMillis, a.card("恐怕")!!.dueMillis)
        assertEquals(1, a.card("恐怕")!!.lapses)
        val toB = b.merge(a.export())
        assertEquals("B already had the newest card; it only gains A's review", 0, toB.cardsUpdated)
        assertEquals(1, toB.reviews)
        val idA = a.card("恐怕")!!.id; val idB = b.card("恐怕")!!.id
        assertEquals(a.db.cards().logsForCard(idA).map { it.reviewedAtMillis }, b.db.cards().logsForCard(idB).map { it.reviewedAtMillis })
        assertEquals(2, a.db.cards().logsForCard(idA).size)
        assertEquals(MergeResult(), a.merge(b.export()))
        assertEquals(MergeResult(), b.merge(a.export()))
    }

    @Test fun aLookupThatBroughtAReviewForwardSurvives() = runBlocking {
        val a = phone("a"); val b = phone("b")
        a.cards.addCardsForWord("恐怕", "恐怕要下雨了。", null, null)
        a.cards.review(a.card("恐怕")!!.id, Rating.GOOD, now)
        b.merge(a.export())
        now += 13 * 3_600_000L
        b.cards.lookedUpInReading("恐怕", now)    // same last review, earlier due
        assertEquals(1, a.merge(b.export()).cardsUpdated)
        assertEquals(now, a.card("恐怕")!!.dueMillis)
    }

    @Test fun latestStatusChangeWinsAndReadingPastAWordDoesNotCount() = runBlocking {
        val a = phone("a"); val b = phone("b")
        b.words.setStatus("突然", WordStatus.LEARNING)
        now += 1000
        a.words.setStatus("突然", WordStatus.KNOWN)
        now += 1000
        b.words.recordEncounters(listOf("突然"))   // later, but not a status change
        b.words.recordLookup("突然", "他突然走了。", null)
        a.words.recordEncounters(listOf("从来"))   // NEW on A
        b.words.setStatus("从来", WordStatus.KNOWN)

        b.merge(a.export())
        assertEquals(WordStatus.KNOWN, b.words.status("突然"))
        assertEquals("a NEW word never undoes a judged one", WordStatus.KNOWN, b.words.status("从来"))
        a.merge(b.export())
        assertEquals(WordStatus.KNOWN, a.words.status("从来"))
        assertEquals(1, a.db.words().word("突然")!!.lookups)
        assertEquals("他突然走了。", a.db.words().word("突然")!!.firstSeenSentence)
    }

    @Test fun aFullBackupOrJunkIsRefusedAndNothingChanges() = runBlocking {
        val b = phone("b")
        val backupZip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("manifest.json")); z.write("{}".toByteArray()); z.closeEntry() }
        }.toByteArray()
        for (bytes in listOf(backupZip, "not a zip".toByteArray())) {
            try { b.merge(bytes, backupFirst = true); fail("should be refused") } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.isNotBlank())
            }
        }
        assertEquals("a refused file is not even backed up", 0, b.backups)
        assertTrue(b.db.cards().all().isEmpty())
    }

    @Test fun backupFirstSavesABackupAndAFailedBackupMergesNothing() = runBlocking {
        val a = phone("a"); val b = phone("b")
        a.cards.addCardsForWord("恐怕", null, null, null)
        val file = a.export()
        b.failBackup = true
        try { b.merge(file, backupFirst = true); fail("backup failure must stop the merge") } catch (e: IOException) { }
        assertTrue(b.db.cards().all().isEmpty())
        b.failBackup = false
        b.merge(file, backupFirst = true)
        assertEquals(1, b.backups)
        assertEquals(1, b.exchange.autoBackups().size)
        assertTrue(b.db.cards().all().isNotEmpty())
        repeat(4) { now += 1000; b.merge(file, backupFirst = true) }
        assertEquals("only the latest 3 are kept", 3, b.exchange.autoBackups().size)
    }

    @Test fun vocabularyCsvIsQuotedAndOrderedByNextReview() = runBlocking {
        val a = phone("a")
        a.words.setStatus("知道", WordStatus.KNOWN)
        a.words.setStatus("忽略", WordStatus.IGNORED)
        a.cards.addCardsForWord("恐怕", "他说\"恐怕\"。", null, null)
        val csv = ByteArrayOutputStream().also { a.exchange.exportVocabularyCsv(it) }.toString("UTF-8")
        val lines = csv.removePrefix("﻿").trimEnd().split("\r\n")
        assertEquals("\"词语\",\"拼音\",\"释义\",\"状态\",\"下次复习\",\"复习次数\",\"遗忘次数\",\"例句\"", lines[0])
        assertEquals(3, lines.size)
        assertTrue(lines[1], lines[1].startsWith("\"恐怕\",\"pīn yīn\",\"meaning, \"\"quoted\"\"\",\"学习中\",\"20"))
        assertTrue(lines[1].endsWith("\"他说\"\"恐怕\"\"。\""))
        assertTrue(lines[2].startsWith("\"知道\""))
        assertFalse(csv.contains("忽略"))
    }

    @Test fun folderSyncMergesTheOtherPhoneAndCopiesBooksOnce() = runBlocking {
        val a = phone("a"); val b = phone("b")
        a.sync.setFolder("content://tree"); b.sync.setFolder("content://tree")
        a.sync.setIncludeBooks(true); b.sync.setIncludeBooks(true)
        val book = a.library.importEpub("活着".byteInputStream(), "huozhe.epub")
        a.cards.addCardsForWord("恐怕", "恐怕要下雨了。", book, 0)

        assertTrue(a.sync.syncNow().isSuccess)
        assertEquals(1, File(shared, "shudeng-books").listFiles()!!.size)
        val got = b.sync.syncNow().getOrThrow()
        assertEquals(1, got.books)
        assertTrue(got.cardsAdded > 0)
        val bBook = b.library.books().first().single().id
        assertEquals(bBook, b.card("恐怕")!!.bookId)
        assertEquals(2, shared.listFiles { f -> f.name.startsWith("shudeng-sync-") }!!.size)

        // Nothing new on either side: nothing merged.
        assertFalse(a.sync.syncNow().getOrThrow().changed)
        assertFalse(b.sync.syncNow().getOrThrow().changed)

        // A book deleted on B is not brought back by the next sync.
        b.library.deleteBook(bBook)
        now += DAY
        a.cards.review(a.card("恐怕")!!.id, Rating.GOOD, now)
        a.sync.syncNow().getOrThrow()
        val after = b.sync.syncNow().getOrThrow()
        assertEquals(0, after.books)
        assertEquals(1, after.cardsUpdated)
        assertTrue(b.library.books().first().isEmpty())
    }

    @Test fun placementOnANewPhoneDoesNotOverrideWordsJudgedOneByOne() = runBlocking {
        val a = phone("a"); val b = phone("b")
        a.words.setStatus("突然", WordStatus.LEARNING)
        a.words.setStatus("从来", WordStatus.IGNORED)
        now += DAY
        b.words.markHskLevelsKnown(4)            // the second phone's placement check, later
        b.merge(a.export()); a.merge(b.export())
        for (p in listOf(a, b)) {
            assertEquals(WordStatus.LEARNING, p.words.status("突然"))
            assertEquals(WordStatus.IGNORED, p.words.status("从来"))
            assertEquals(WordStatus.KNOWN, p.words.status("知道"))
        }
    }

    @Test fun aBookWhoseEpubArrivesLateIsStillImportedAndLinked() = runBlocking {
        val a = phone("a"); val b = phone("b")
        a.sync.setFolder("content://tree"); b.sync.setFolder("content://tree")
        b.sync.setIncludeBooks(true)
        val book = a.library.importEpub("活着".byteInputStream(), "huozhe.epub")
        a.cards.addCardsForWord("恐怕", "恐怕要下雨了。", book, 0)
        a.sync.syncNow().getOrThrow()            // A does not copy books (yet)
        assertEquals(0, b.sync.syncNow().getOrThrow().books)
        assertNull(b.card("恐怕")!!.bookId)

        a.sync.setIncludeBooks(true)
        a.sync.syncNow().getOrThrow()            // the EPUB arrives; A's own file did not change
        assertEquals(1, b.sync.syncNow().getOrThrow().books)
        assertEquals(b.library.books().first().single().id, b.card("恐怕")!!.bookId)
    }
}
