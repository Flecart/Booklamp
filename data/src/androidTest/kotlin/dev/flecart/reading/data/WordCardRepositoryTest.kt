package dev.flecart.reading.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.repo.CardRepositoryImpl
import dev.flecart.reading.data.repo.WordRepositoryImpl
import dev.flecart.reading.model.CardState
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.srs.Fsrs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class WordCardRepositoryTest {
    private lateinit var db: AppDatabase
    private var now = 1_700_000_000_000L
    private val zone = ZoneId.of("Asia/Shanghai")
    private lateinit var words: WordRepositoryImpl
    private lateinit var cards: CardRepositoryImpl

    @Before fun setUp() {
        db = inMemoryDb()
        words = WordRepositoryImpl(db) { now }
        cards = CardRepositoryImpl(db, ::fakeScheduler, { now }, { zone })
    }
    @After fun tearDown() { db.close() }

    @Test fun wordStatusesAndCounters() = runTest {
        assertEquals(WordStatus.NEW, words.status("学习"))
        words.recordEncounters(listOf("学习", "学习", "书"))
        words.recordLookup("学习", "我们学习中文。", 3)
        words.recordLookup("学习", "别的句子。", 4)
        val info = words.info("学习")!!
        assertEquals(2, info.encounters); assertEquals(2, info.lookups); assertEquals(WordStatus.NEW, info.status)
        words.setStatus("书", WordStatus.KNOWN)
        words.setStatus("新词", WordStatus.IGNORED)
        assertEquals(1, words.knownCount().first())
        assertEquals(mapOf("学习" to WordStatus.NEW, "书" to WordStatus.KNOWN, "新词" to WordStatus.IGNORED), words.statuses().first())
    }

    @Test fun addCardsWithSentenceIsIdempotent() = runTest {
        cards.addCardsForWord("恐怕", "恐怕要下雨了。", 1, 2)
        cards.addCardsForWord("恐怕", "恐怕要下雨了。", 1, 2)
        val due = cards.dueCards(now)
        assertEquals(listOf(CardType.WORD_IN_CONTEXT, CardType.CLOZE, CardType.AUDIO, CardType.MEANING_TO_WORD).toSet(), due.map { it.type }.toSet())
        assertEquals(4, due.size)
        assertTrue(due.all { it.srs.state == CardState.NEW && it.sentence == "恐怕要下雨了。" && it.bookId == 1L && it.chapterIndex == 2 })
        assertEquals(WordStatus.LEARNING, words.status("恐怕"))
        assertEquals(4, cards.dueCount(now).first())
    }

    @Test fun addCardsWithoutSentenceThenWithSentenceFillsMissingTypes() = runTest {
        words.setStatus("书", WordStatus.KNOWN)
        cards.addCardsForWord("书", null, null, null)
        assertEquals(setOf(CardType.AUDIO, CardType.MEANING_TO_WORD), cards.dueCards(now).map { it.type }.toSet())
        assertEquals(WordStatus.LEARNING, words.status("书"))
        cards.addCardsForWord("书", "我看书。", 1, 0)
        assertEquals(4, cards.dueCards(now).size)
    }

    @Test fun reviewPersistsStateLogsAndPromotesToKnown() = runTest {
        cards.addCardsForWord("书", null, null, null)
        val (c1, c2) = cards.dueCards(now)
        val r1 = cards.review(c1.id, Rating.EASY, now, answer = "book")
        assertEquals(30.0, r1.srs.stability, 0.0)
        assertEquals(now + 30 * DAY, r1.srs.dueMillis)
        assertEquals(listOf(c2.id), cards.dueCards(now).map { it.id })
        assertEquals(WordStatus.LEARNING, words.status("书"))   // c2 still immature
        assertEquals("book", db.cards().logsForCard(c1.id).single().answer)

        cards.review(c2.id, Rating.GOOD, now)                     // 10 < 21
        assertEquals(WordStatus.LEARNING, words.status("书"))
        cards.review(c2.id, Rating.EASY, now + DAY)
        assertEquals(WordStatus.KNOWN, words.status("书"))
        assertEquals(1.0, db.cards().logsForCard(c2.id).last().elapsedDays, 1e-9)
        assertEquals(0, cards.dueCount(now + DAY).first())
    }

    @Test fun useItCandidatesNeedAllCardsMature() = runTest {
        cards.addCardsForWord("甲", null, null, null)
        cards.addCardsForWord("乙", null, null, null)
        cards.dueCards(now).filter { it.word == "甲" }.forEach { cards.review(it.id, Rating.GOOD, now) }
        val yi = cards.dueCards(now).filter { it.word == "乙" }
        cards.review(yi[0].id, Rating.GOOD, now)
        cards.review(yi[1].id, Rating.HARD, now)
        assertEquals(listOf("甲"), cards.useItCandidates(10))
    }

    @Test fun reviewsPerDayGroupsByLocalDay() = runTest {
        cards.addCardsForWord("书", null, null, null)
        val id = cards.dueCards(now).first().id
        val today = LocalDate.of(2026, 12, 4)
        fun at(date: LocalDate, hour: Int) = date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        // 00:30 and 23:30 local belong to the same local day although they are different UTC days.
        cards.review(id, Rating.GOOD, today.atTime(0, 30).atZone(zone).toInstant().toEpochMilli())
        cards.review(id, Rating.GOOD, today.atTime(23, 30).atZone(zone).toInstant().toEpochMilli())
        cards.review(id, Rating.GOOD, at(today.minusDays(2), 12))
        cards.review(id, Rating.GOOD, at(today.minusDays(5), 12))   // outside a 3-day window
        val result = cards.reviewsPerDay(3, at(today, 23))
        assertEquals(
            listOf(at(today.minusDays(2), 0) to 1, at(today.minusDays(1), 0) to 0, at(today, 0) to 2),
            result,
        )
    }

    @Test fun reviewWithRealFsrs() = runTest {
        val real = CardRepositoryImpl(db, Fsrs(enableFuzz = false)::review, { now }, { zone })
        real.addCardsForWord("书", null, null, null)
        val card = real.dueCards(now).first()
        val after = real.review(card.id, Rating.GOOD, now)
        assertTrue(after.srs.reps == 1 && after.srs.dueMillis > now)
    }

    // --- Review while reading ---

    private suspend fun contextCard(word: String) = db.cards().cardOfType(word, CardType.WORD_IN_CONTEXT.name)!!

    @Test fun dueInReadingListsContextCardsDueInTheWindowButNotJustSeen() = runTest {
        cards.addCardsForWord("恐怕", "恐怕要下雨了。", 1, 0)
        cards.addCardsForWord("书", null, null, null)            // no WORD_IN_CONTEXT card
        // Just added: its meaning was just seen, so not offered yet.
        assertEquals(emptySet<String>(), cards.dueInReading(now + 2 * DAY).first())
        // A day later, never reviewed: offered.
        now += DAY
        assertEquals(setOf("恐怕"), cards.dueInReading(now + 2 * DAY).first())
        val id = contextCard("恐怕").id
        cards.review(id, Rating.GOOD, now)                       // due in 10 days
        assertEquals(emptySet<String>(), cards.dueInReading(now + 2 * DAY).first())
        now += DAY
        assertEquals(setOf("恐怕"), cards.dueInReading(now + 9 * DAY).first())
        // Forgotten: due tomorrow, but reviewed just now, so not offered again for 12 hours.
        cards.review(id, Rating.AGAIN, now)
        assertEquals(emptySet<String>(), cards.dueInReading(now + 2 * DAY).first())
        now += 13 * 3_600_000L
        assertEquals(setOf("恐怕"), cards.dueInReading(now + 2 * DAY).first())
    }

    @Test fun reviewInReadingRatesOnlyTheContextCardAndLogsTheSentence() = runTest {
        cards.addCardsForWord("恐怕", "恐怕要下雨了。", 1, 0)
        val reviewed = cards.reviewInReading("恐怕", Rating.GOOD, now, "他恐怕不来了。")!!
        assertEquals(CardType.WORD_IN_CONTEXT, reviewed.type)
        assertEquals(now + 10 * DAY, reviewed.srs.dueMillis)
        assertEquals("他恐怕不来了。", db.cards().logsForCard(reviewed.id).single().answer)
        // The other cards are untouched.
        assertEquals(3, cards.dueCards(now).size)
        assertEquals(null, cards.reviewInReading("没有", Rating.GOOD, now, "没有卡片。"))
    }

    @Test fun lookupPullsTheContextCardForwardWithoutAReview() = runTest {
        cards.addCardsForWord("恐怕", "恐怕要下雨了。", 1, 0)
        val id = contextCard("恐怕").id
        // New card: nothing to pull forward.
        cards.lookedUpInReading("恐怕", now)
        assertEquals(CardState.NEW, contextCard("恐怕").state.let(CardState::valueOf))
        cards.review(id, Rating.GOOD, now)
        // Within 12 h of a review: kept (e.g. checking the meaning again right after answering).
        cards.lookedUpInReading("恐怕", now + 3_600_000L)
        assertEquals(now + 10 * DAY, contextCard("恐怕").dueMillis)
        now += DAY
        cards.lookedUpInReading("恐怕", now)
        val card = contextCard("恐怕")
        assertEquals(now, card.dueMillis)
        assertEquals(10.0, card.stability, 0.0)
        assertEquals(1, db.cards().logsForCard(id).size)
        assertTrue("恐怕" in cards.dueInReading(now).first())
    }
}
