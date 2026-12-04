package dev.flecart.reading.data

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.CardEntity
import dev.flecart.reading.data.repo.CardRepositoryImpl
import dev.flecart.reading.data.repo.DictionaryRepositoryImpl
import dev.flecart.reading.data.repo.WordRepositoryImpl
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.WordStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class Wave3RepositoryTest {
    private lateinit var file: File
    private lateinit var db: AppDatabase
    private lateinit var dict: DictionaryRepositoryImpl
    private lateinit var words: WordRepositoryImpl
    private lateinit var cards: CardRepositoryImpl
    private var now = 1_700_000_000_000L
    private val zone = ZoneId.of("Asia/Shanghai")

    @Before fun setUp() {
        file = File(context.cacheDir, "tiny-cedict-w3-${System.nanoTime()}.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { d ->
            d.execSQL(
                """CREATE TABLE entries(id INTEGER PRIMARY KEY, traditional TEXT NOT NULL, simplified TEXT NOT NULL,
                   pinyin_numbered TEXT NOT NULL, pinyin_marked TEXT NOT NULL, definitions TEXT NOT NULL,
                   hsk_level INTEGER, freq_rank INTEGER)"""
            )
            var id = 0
            fun row(trad: String, simp: String, marked: String, hsk: Int?, rank: Int?) =
                d.execSQL("INSERT INTO entries VALUES (?,?,?,?,?,?,?,?)", arrayOf<Any?>(++id, trad, simp, marked, marked, "def $simp", hsk, rank))
            row("還", "还", "huán", 2, 900)
            row("還", "还", "hái", 1, 50)
            row("還", "还", "Huán", null, null)
            row("我們", "我们", "wǒ men", 1, 20)
            row("書", "书", "shū", 1, 300)
            row("书", "书", "shū (variant)", null, 100)
            row("你", "你", "nǐ", 1, 5)
            row("好", "好", "hǎo", 1, 10)
            row("人", "人", "rén", 1, null)
            row("大", "大", "dà", 1, null)
            row("經濟", "经济", "jīng jì", 4, 800)
            row("恐怕", "恐怕", "kǒng pà", 4, 2000)
            row("一路順風", "一路顺风", "yī lù shùn fēng", 7, null)
        }
        dict = DictionaryRepositoryImpl { SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY) }
        db = inMemoryDb()
        words = WordRepositoryImpl(db, { now }) { dict.headwordsUpToHsk(it) }
        cards = CardRepositoryImpl(db, ::fakeScheduler, { now }, { zone })
    }

    @After fun tearDown() { db.close(); file.delete() }

    // --- DictionaryRepository ---

    @Test fun lookupManyKeepsLookupOrderAndOmitsMissing() = runTest {
        val r = dict.lookupMany(listOf("还", "我們", "不存在", "", "书", "还"))
        assertEquals(setOf("还", "我們", "书"), r.keys)
        assertEquals(dict.lookup("还"), r["还"])
        assertEquals(listOf("hái", "huán", "Huán"), r.getValue("还").map { it.pinyin })
        assertEquals("我们", r.getValue("我們").single().simplified)
        assertEquals(dict.lookup("书"), r["书"])
        assertTrue(dict.lookupMany(emptyList()).isEmpty())
    }

    @Test fun lookupManyChunksLargeInputs() = runTest {
        val many = (0 until 1_300).map { "无$it" } + listOf("你", "经济")
        val r = dict.lookupMany(many)
        assertEquals(setOf("你", "经济"), r.keys)
    }

    @Test fun sampleByHskIsDeterministicAndFiltered() = runTest {
        val a = dict.sampleByHsk(1, 3, seed = 42)
        val b = dict.sampleByHsk(1, 3, seed = 42)
        assertEquals(a, b)
        assertEquals(3, a.size)
        assertTrue(a.all { it.hskLevel == 1 })
        assertEquals(a.size, a.map { it.simplified }.distinct().size)
        assertTrue("common words preferred", a.all { it.frequencyRank != null })
        // All 7 HSK-1 headwords, one entry each; ranked ones first.
        val all = dict.sampleByHsk(1, 100, seed = 7)
        assertEquals(setOf("还", "我们", "书", "你", "好", "人", "大"), all.map { it.simplified }.toSet())
        assertEquals(7, all.size)
        assertTrue(all.take(5).all { it.frequencyRank != null } && all.drop(5).all { it.frequencyRank == null })
        assertEquals("hái", all.single { it.simplified == "还" }.pinyin)
        assertEquals(listOf("经济", "恐怕").toSet(), dict.sampleByHsk(4, 5, 1).map { it.simplified }.toSet())
        assertTrue(dict.sampleByHsk(5, 5, 1).isEmpty())
        assertTrue(dict.sampleByHsk(1, 0, 1).isEmpty())
    }

    // --- WordRepository ---

    @Test fun markHskLevelsKnownPromotesNewOnlyAndIsIdempotent() = runTest {
        words.setStatus("你", WordStatus.LEARNING)
        words.setStatus("好", WordStatus.IGNORED)
        words.recordEncounters(listOf("人"))           // NEW row exists: promoted like an absent word
        val changed = words.markHskLevelsKnown(1)
        // HSK-1 simplified headwords: 还 我们 书 你 好 人 大 -> 你 (LEARNING) / 好 (IGNORED) untouched, 人 NEW -> KNOWN.
        assertEquals(5, changed)
        val s = words.statuses().first()
        assertEquals(WordStatus.LEARNING, s["你"])
        assertEquals(WordStatus.IGNORED, s["好"])
        assertEquals(1, words.info("人")!!.encounters)   // existing row kept, only status changed
        for (w in listOf("人", "还", "我们", "书", "大")) assertEquals(WordStatus.KNOWN, s[w])
        assertFalse("traditional forms are not added", s.containsKey("我們"))
        assertFalse("higher levels untouched", s.containsKey("经济"))
        assertEquals(0, words.markHskLevelsKnown(1))
        assertEquals(2, words.markHskLevelsKnown(4))
        assertEquals(0, words.markHskLevelsKnown(0))
        assertEquals(WordStatus.LEARNING, words.status("你"))
    }

    @Test fun markNewAsKnownOnlyTouchesNewOrAbsent() = runTest {
        words.recordEncounters(listOf("新"))
        words.setStatus("学", WordStatus.LEARNING)
        words.setStatus("忽", WordStatus.IGNORED)
        words.setStatus("知", WordStatus.KNOWN)
        val changed = words.markNewAsKnown(listOf("新", "学", "忽", "知", "没", "没", ""))
        assertEquals(2, changed)   // 新 (NEW) + 没 (absent)
        assertEquals(WordStatus.KNOWN, words.status("新"))
        assertEquals(WordStatus.KNOWN, words.status("没"))
        assertEquals(WordStatus.LEARNING, words.status("学"))
        assertEquals(WordStatus.IGNORED, words.status("忽"))
        assertEquals(1, words.info("新")!!.encounters)   // existing row kept, only status changed
        assertEquals(0, words.markNewAsKnown(listOf("新", "没")))
        assertEquals(0, words.markNewAsKnown(emptyList()))
    }

    // --- CardRepository ---

    private fun at(date: LocalDate, hour: Int) = date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    @Test fun reviewStreakCountsLocalDays() = runTest {
        val today = LocalDate.of(2026, 12, 4)
        assertEquals(0, cards.reviewStreak(at(today, 12)))
        cards.addCardsForWord("书", null, null, null)
        val id = cards.dueCards(now).first().id
        // Reviews yesterday 23:30 local, the day before at 00:10, and 3 days ago (a gap on day -4 ends the streak).
        cards.review(id, Rating.GOOD, today.minusDays(1).atTime(23, 30).atZone(zone).toInstant().toEpochMilli())
        cards.review(id, Rating.GOOD, today.minusDays(2).atTime(0, 10).atZone(zone).toInstant().toEpochMilli())
        cards.review(id, Rating.GOOD, at(today.minusDays(3), 9))
        cards.review(id, Rating.GOOD, at(today.minusDays(5), 9))
        assertEquals("today not reviewed yet: counts from yesterday", 3, cards.reviewStreak(at(today, 8)))
        cards.review(id, Rating.GOOD, at(today, 9))
        assertEquals(4, cards.reviewStreak(at(today, 20)))
        assertEquals("two days later the streak is broken", 0, cards.reviewStreak(at(today.plusDays(2), 8)))
    }

    @Test fun reviewStreakSpansManyWindows() = runTest {
        cards.addCardsForWord("书", null, null, null)
        val id = cards.dueCards(now).first().id
        val today = LocalDate.of(2026, 12, 4)
        for (d in 0 until 150) cards.review(id, Rating.GOOD, at(today.minusDays(d.toLong()), 10))
        assertEquals(150, cards.reviewStreak(at(today, 22)))
    }

    @Test fun recordUseItReviewsMeaningToWordAndLogs() = runTest {
        assertNull(cards.recordUseIt("书", Rating.GOOD, now, "我看书。", null))
        cards.addCardsForWord("书", null, null, null)
        val updated = cards.recordUseIt("书", Rating.EASY, now, "我在看一本书。", "很好！")!!
        assertEquals(CardType.MEANING_TO_WORD, updated.type)
        assertEquals(30.0, updated.srs.stability, 0.0)
        val log = db.cards().logsForCard(updated.id).single()
        assertEquals("我在看一本书。", log.answer)
        assertEquals("很好！", log.aiFeedback)
        assertEquals(Rating.EASY.value, log.rating)
        // The AUDIO card is untouched.
        val audio = db.cards().cardsForWord("书").single { it.type == CardType.AUDIO.name }
        assertEquals(0, audio.reps)
    }

    @Test fun legacyUseItCardsAreIgnored() = runTest {
        cards.addCardsForWord("书", null, null, null)
        assertFalse(db.cards().typesForWord("书").contains(CardType.USE_IT.name))
        // A legacy, immature USE_IT row must neither be due nor block KNOWN promotion.
        db.cards().insert(
            CardEntity(word = "书", type = CardType.USE_IT.name, sentence = null, bookId = null, chapterIndex = null,
                state = "NEW", stability = 0.0, difficulty = 0.0, dueMillis = now, lastReviewMillis = null, reps = 0,
                lapses = 0, scheduledDays = 0, learningStep = 0, createdAtMillis = now)
        )
        val due = cards.dueCards(now)
        assertEquals(2, due.size)
        assertEquals(2, cards.dueCount(now).first())
        due.forEach { cards.review(it.id, Rating.EASY, now) }
        assertEquals(WordStatus.KNOWN, words.status("书"))
    }
}
