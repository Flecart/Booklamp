package dev.flecart.reading.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.BookEntity
import dev.flecart.reading.data.db.ChapterEntity
import dev.flecart.reading.data.repo.AiGateway
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.BookLexiconRepositoryImpl
import dev.flecart.reading.data.repo.DictionaryRepository
import dev.flecart.reading.data.repo.LibraryRepositoryImpl
import dev.flecart.reading.data.repo.MapLexicon
import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.Lexicon
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookLexiconRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: BookLexiconRepositoryImpl
    private var bookId = 0L

    /** Everyday words; the invented names 柯远舟 and 不远万里 are deliberately absent, 白露 and 一路顺风 are words. */
    private val dictionary = object : DictionaryRepository {
        val lexicon = MapLexicon(
            mapOf(
                "来" to 41, "了" to 2, "我" to 4, "看" to 45, "大家" to 300, "等" to 90, "回来" to 700, "走" to 150,
                "白露" to 9000, "一路顺风" to null, "他" to 6, "说" to 19, "对" to 25,
            ),
        )
        override suspend fun lexicon(): Lexicon = lexicon
        override suspend fun lookup(word: String): List<DictEntry> = emptyList()
        override suspend fun lookupMany(words: Collection<String>): Map<String, List<DictEntry>> = emptyMap()
        override suspend fun sampleByHsk(level: Int, count: Int, seed: Long): List<DictEntry> = emptyList()
    }

    private var reply: Result<String> = Result.success(TERMS_REPLY)
    private val prompts = mutableListOf<List<Any>>()
    private var aiCalls = 0
    private val ai = object : AiGateway {
        override suspend fun status(config: AiConfig?): AiStatus = error("unused")
        override suspend fun complete(system: String, messages: List<ChatMessage>, onText: ((String) -> Unit)?): Result<String> {
            assertNull("the AI pass does not stream", onText)
            aiCalls++
            return reply
        }
    }

    /** What the fake parser returns for any reply. */
    private var parsed: List<BookTerm> = emptyList()

    private val chapter = "柯远舟来了。我看柯远舟。大家等柯远舟回来。柯远舟走了。白露来了，白露走了。他说不远万里。一路顺风。"

    @Before fun setUp() = runBlocking {
        db = inMemoryDb()
        repo = BookLexiconRepositoryImpl(
            db, dictionary, ai,
            prompt = { book, title, text, known -> prompts += listOf(book, title, text, known); "system" },
            parse = { parsed },
            clock = { 1_000L },
        )
        bookId = db.books().insertBook(
            BookEntity(title = "山河", author = null, language = "zh", description = null, coverPath = null, chapterCount = 3, addedAtMillis = 0),
        )
        db.books().insertChapters(List(3) { ChapterEntity(bookId = bookId, index = it, title = "第${it + 1}章", text = chapter.repeat(2)) })
    }

    @After fun tearDown() = db.close()

    private suspend fun terms() = repo.terms(bookId).first().associateBy { it.text }

    @Test fun miningStoresNamesOnceAndFeedsTheLexicon() = runBlocking {
        val before = repo.lexicon(bookId)
        assertNull(before.term("柯远舟"))
        assertSame("cached while the terms are unchanged", before, repo.lexicon(bookId))

        repo.ensureMined(bookId)
        assertEquals(BookTerm("柯远舟", TermKind.NAME, TermSource.MINED), terms()["柯远舟"])
        assertTrue(db.bookTerms().isMined(bookId))
        val after = repo.lexicon(bookId)
        assertNotSame(before, after)
        assertEquals(TermKind.NAME, after.term("柯远舟")?.kind)

        // Done once per book: removing the rows does not bring them back.
        db.openHelper.writableDatabase.execSQL("DELETE FROM book_terms")
        repo.ensureMined(bookId)
        assertEquals(emptyMap<String, BookTerm>(), terms())
    }

    @Test fun miningAMissingBookDoesNothing() = runBlocking {
        repo.ensureMined(bookId + 1)
        assertFalse(db.bookTerms().isMined(bookId + 1))
    }

    @Test fun aiPassKeepsUsefulTermsAndFillsMissingGlosses() = runBlocking {
        repo.ensureMined(bookId)
        parsed = listOf(
            BookTerm("柯远舟", TermKind.NAME, TermSource.AI, "Kē Yuǎnzhōu", "the hero"),   // mined already: gloss filled
            BookTerm("不远万里", TermKind.IDIOM, TermSource.AI, "bù yuǎn wàn lǐ", "go a long way"),
            BookTerm("白露", TermKind.NAME, TermSource.AI, "Bái Lù", "a maid"),              // a word, but a name used twice
            BookTerm("一路顺风", TermKind.IDIOM, TermSource.AI),                              // in the dictionary already
            BookTerm("青崖城", TermKind.PLACE, TermSource.AI),                                // not in the chapter
            BookTerm("柯", TermKind.NAME, TermSource.AI),                                     // too short
        )
        assertEquals(Result.success(2), repo.discoverWithAi(bookId, 1))
        val terms = terms()
        assertEquals(setOf("柯远舟", "不远万里", "白露"), terms.keys)
        assertEquals(BookTerm("柯远舟", TermKind.NAME, TermSource.MINED, "Kē Yuǎnzhōu", "the hero"), terms["柯远舟"])
        assertEquals(TermSource.AI, terms["不远万里"]?.source)

        // The prompt got the book, the chapter and the terms known before the pass.
        assertEquals(listOf("山河", "第2章", chapter.repeat(2), listOf("柯远舟")), prompts.single())

        // Once per chapter after a success.
        assertEquals(Result.success(0), repo.discoverWithAi(bookId, 1))
        assertEquals(1, aiCalls)
    }

    @Test fun aiPassDoesNotOverwriteExistingTerms() = runBlocking {
        repo.ensureMined(bookId)
        parsed = listOf(BookTerm("柯远舟", TermKind.PLACE, TermSource.AI, "Kē Yuǎnzhōu", "a town"))
        repo.discoverWithAi(bookId, 0)
        parsed = listOf(BookTerm("柯远舟", TermKind.NAME, TermSource.AI, "x", "another gloss"))
        assertEquals(Result.success(0), repo.discoverWithAi(bookId, 1))
        assertEquals(BookTerm("柯远舟", TermKind.NAME, TermSource.MINED, "Kē Yuǎnzhōu", "a town"), terms()["柯远舟"])
    }

    @Test fun dictionaryWordUsedOnceIsNotANameTerm() = runBlocking {
        db.books().insertChapters(listOf(ChapterEntity(bookId = bookId, index = 3, title = "四", text = "白露来了。大家走了。")))
        parsed = listOf(BookTerm("白露", TermKind.NAME, TermSource.AI), BookTerm("大家", TermKind.TERM, TermSource.AI))
        assertEquals(Result.success(0), repo.discoverWithAi(bookId, 3))
    }

    @Test fun failedAiPassIsReportedAndRetried() = runBlocking {
        reply = Result.failure(java.io.IOException("VPN off"))
        assertTrue(repo.discoverWithAi(bookId, 0).exceptionOrNull() is java.io.IOException)
        reply = Result.success("   ")
        assertTrue(repo.discoverWithAi(bookId, 0).isFailure)
        assertTrue(repo.discoverWithAi(bookId, 99).exceptionOrNull() is NoSuchElementException)

        reply = Result.success(TERMS_REPLY)
        parsed = listOf(BookTerm("不远万里", TermKind.IDIOM, TermSource.AI))
        assertEquals(Result.success(1), repo.discoverWithAi(bookId, 0))
        assertEquals(3, aiCalls)
    }

    @Test fun replyWithoutATermListFailsAndIsRetried() = runBlocking {
        reply = Result.success("<html><body>502 Bad Gateway</body></html>")
        assertTrue(repo.discoverWithAi(bookId, 0).isFailure)
        assertFalse(db.bookTerms().hasAiPass(bookId, 0))

        // An empty list is a real answer: nothing new in this chapter.
        reply = Result.success(TERMS_REPLY)
        assertEquals(Result.success(0), repo.discoverWithAi(bookId, 0))
        assertTrue(db.bookTerms().hasAiPass(bookId, 0))
    }

    @Test fun longChaptersAreCappedInThePrompt() = runBlocking {
        db.books().insertChapters(listOf(ChapterEntity(bookId = bookId, index = 3, title = "长", text = "柯远舟来了。".repeat(3_000))))
        repo.discoverWithAi(bookId, 3)
        assertEquals(8_000, (prompts.single()[2] as String).length)
    }

    @Test fun deletingTheBookRemovesItsTerms() = runBlocking {
        repo.ensureMined(bookId)
        parsed = listOf(BookTerm("不远万里", TermKind.IDIOM, TermSource.AI))
        repo.discoverWithAi(bookId, 0)
        LibraryRepositoryImpl(db, context.cacheDir).deleteBook(bookId)
        assertEquals(emptyMap<String, BookTerm>(), terms())
        assertFalse(db.bookTerms().isMined(bookId))
        assertFalse(db.bookTerms().hasAiPass(bookId, 0))
    }

    private companion object {
        /** A well-formed reply; the fake parser decides which terms it holds. */
        const val TERMS_REPLY = """{"terms": []}"""
    }
}
