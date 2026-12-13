package dev.flecart.reading.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.BookEntity
import dev.flecart.reading.data.db.CardEntity
import dev.flecart.reading.data.db.ChapterEntity
import dev.flecart.reading.data.db.ReadingPositionEntity
import dev.flecart.reading.data.db.ReviewLogEntity
import dev.flecart.reading.data.db.WordEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DaoTest {
    private lateinit var db: AppDatabase

    @Before fun setUp() { db = inMemoryDb() }
    @After fun tearDown() { db.close() }

    private fun card(word: String, type: String, due: Long, stability: Double = 0.0, suspended: Boolean = false) = CardEntity(
        word = word, type = type, sentence = null, bookId = null, chapterIndex = null, state = "NEW",
        stability = stability, difficulty = 0.0, dueMillis = due, lastReviewMillis = null, reps = 0, lapses = 0,
        scheduledDays = 0, learningStep = 0, createdAtMillis = 0, suspended = suspended,
    )

    @Test fun booksChaptersPositionsAndCascade() = runTest {
        val dao = db.books()
        val a = dao.insertBook(BookEntity(title = "A", author = null, language = "zh", description = null, coverPath = null, chapterCount = 2, addedAtMillis = 1))
        val b = dao.insertBook(BookEntity(title = "B", author = "x", language = "zh", description = null, coverPath = null, chapterCount = 1, addedAtMillis = 2))
        dao.insertChapters(listOf(
            ChapterEntity(bookId = a, index = 1, title = "二", text = "p3"),
            ChapterEntity(bookId = a, index = 0, title = "一", text = "p1\np2"),
            ChapterEntity(bookId = b, index = 0, title = "only", text = ""),
        ))
        assertEquals(listOf(0, 1), dao.chapterHeaders(a).map { it.index })
        assertEquals("p1\np2", dao.chapter(a, 0)!!.text)

        // Newest activity first: B was added later, then reading A bumps it to the top.
        assertEquals(listOf("B", "A"), dao.booksWithPosition().first().map { it.title })
        dao.upsertPosition(ReadingPositionEntity(a, 1, 5, 100))
        val rows = dao.booksWithPosition().first()
        assertEquals(listOf("A", "B"), rows.map { it.title })
        assertEquals(1, rows[0].currentChapter)
        assertEquals(0, rows[1].currentChapter)
        dao.upsertPosition(ReadingPositionEntity(a, 0, 2, 200))
        assertEquals(2, dao.position(a)!!.paragraphIndex)

        dao.deleteBook(a)
        assertNull(dao.chapter(a, 0))
        assertEquals(emptyList<Any>(), dao.chapterHeaders(a))
    }

    @Test fun wordCounters() = runTest {
        val dao = db.words()
        dao.insertIgnore(WordEntity(word = "书", status = "NEW", updatedAtMillis = 0))
        assertEquals(-1L, dao.insertIgnore(WordEntity(word = "书", status = "KNOWN", updatedAtMillis = 0)))
        dao.incrementEncounters("书"); dao.incrementEncounters("书")
        dao.recordLookup("书", "我看书。", 7)
        dao.recordLookup("书", "另一句。", 8)
        val w = dao.word("书")!!
        assertEquals("counters leave the status time alone", 0L, w.updatedAtMillis)
        assertEquals("NEW", w.status); assertEquals(2, w.encounters); assertEquals(2, w.lookups)
        assertEquals("我看书。", w.firstSeenSentence); assertEquals(7L, w.firstSeenBookId)
        dao.setStatus("书", "KNOWN", 5)
        assertEquals(1, dao.countWithStatus("KNOWN").first())
    }

    @Test fun dueQueriesAndUseItCandidates() = runTest {
        val dao = db.cards()
        dao.insert(card("a", "AUDIO", due = 50))
        dao.insert(card("b", "AUDIO", due = 10))
        dao.insert(card("c", "AUDIO", due = 500))
        dao.insert(card("d", "AUDIO", due = 5, suspended = true))
        assertEquals(listOf("b", "a"), dao.due(100, 10).map { it.word })
        assertEquals(listOf("b"), dao.due(100, 1).map { it.word })
        assertEquals(2, dao.dueCount(100).first())

        dao.insert(card("m", "AUDIO", due = 0, stability = 8.0))
        dao.insert(card("m", "CLOZE", due = 0, stability = 12.0))
        dao.insert(card("n", "AUDIO", due = 0, stability = 9.0))
        dao.insert(card("n", "CLOZE", due = 0, stability = 2.0))
        dao.insert(card("u", "USE_IT", due = 0, stability = 0.0))
        dao.insert(card("u", "AUDIO", due = 0, stability = 7.0))
        assertEquals(listOf("m", "u"), dao.wordsWithMinStability(7.0, 10))
    }

    @Test fun reviewLogs() = runTest {
        val dao = db.cards()
        val id = dao.insert(card("a", "AUDIO", due = 0))
        dao.insertLog(ReviewLogEntity(cardId = id, rating = 3, reviewedAtMillis = 10, elapsedDays = 0.0, scheduledDays = 1))
        dao.insertLog(ReviewLogEntity(cardId = id, rating = 1, reviewedAtMillis = 20, elapsedDays = 0.0, scheduledDays = 0))
        assertEquals(listOf(3, 1), dao.logsForCard(id).map { it.rating })
        assertEquals(listOf(10L), dao.reviewTimes(0, 20))
    }
}
