package dev.flecart.reading.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.repo.LibraryRepositoryImpl
import dev.flecart.reading.data.repo.ReadingPosition
import dev.flecart.reading.epub.EpubException
import dev.flecart.reading.model.ParsedBook
import dev.flecart.reading.model.ParsedChapter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LibraryRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var dir: File
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
    private var parsedBytes: ByteArray? = null

    private val book = ParsedBook(
        title = "小说", author = "作者", language = "zh-CN", description = "简介", coverImage = jpeg,
        chapters = listOf(
            ParsedChapter(0, "第一章", listOf("第一段。", "第二段。")),
            ParsedChapter(1, "第二章", listOf("只有一段。")),
        ),
    )

    @Before fun setUp() {
        db = inMemoryDb()
        dir = File(context.cacheDir, "libtest-${System.nanoTime()}").apply { mkdirs() }
    }
    @After fun tearDown() { db.close(); dir.deleteRecursively() }

    private fun repo(parse: (File) -> ParsedBook) = LibraryRepositoryImpl(db, dir, parse) { 1000L }

    @Test fun importStoresBookChaptersCoverAndFile() = runTest {
        val repo = repo { f -> parsedBytes = f.readBytes(); book }
        val id = repo.importEpub("EPUBBYTES".byteInputStream(), "novel.epub")
        assertArrayEquals("EPUBBYTES".toByteArray(), parsedBytes)
        assertTrue(File(dir, "books/$id.epub").exists())
        assertEquals(1, File(dir, "books").listFiles()!!.size)

        val summary = repo.books().first().single()
        assertEquals("小说", summary.title); assertEquals("作者", summary.author)
        assertEquals(2, summary.chapterCount); assertEquals(0, summary.currentChapter); assertNull(summary.coverage)
        val cover = File(summary.coverPath!!)
        assertTrue(cover.name.endsWith(".jpg")); assertArrayEquals(jpeg, cover.readBytes())

        assertEquals(listOf("第一章", "第二章"), repo.chapters(id).map { it.title })
        assertEquals(book.chapters[0], repo.chapter(id, 0))
        assertEquals(book.chapters[1], repo.chapter(id, 1))

        assertEquals(ReadingPosition(0, 0), repo.position(id))
        repo.savePosition(id, ReadingPosition(1, 3))
        assertEquals(ReadingPosition(1, 3), repo.position(id))
        assertEquals(1, repo.books().first().single().currentChapter)

        repo.deleteBook(id)
        assertTrue(repo.books().first().isEmpty())
        assertTrue(repo.chapters(id).isEmpty())
        assertFalse(cover.exists())
        assertFalse(File(dir, "books/$id.epub").exists())
        assertEquals(ReadingPosition(0, 0), repo.position(id))
    }

    @Test fun blankTitleFallsBackToDisplayNameAndNoCover() = runTest {
        val repo = repo { book.copy(title = " ", coverImage = null, chapters = listOf(ParsedChapter(0, "空", emptyList()))) }
        val id = repo.importEpub("x".byteInputStream(), "我的书.epub")
        val s = repo.books().first().single()
        assertEquals("我的书", s.title); assertNull(s.coverPath)
        assertEquals(emptyList<String>(), repo.chapter(id, 0).paragraphs)
    }

    @Test fun parseFailureLeavesNothingBehind() = runTest {
        val repo = repo { throw EpubException("bad epub") }
        try {
            repo.importEpub("x".byteInputStream(), "bad.epub"); fail()
        } catch (e: EpubException) { assertEquals("bad epub", e.message) }
        assertTrue(repo.books().first().isEmpty())
        assertEquals(0, File(dir, "books").listFiles()!!.size)
    }
}
