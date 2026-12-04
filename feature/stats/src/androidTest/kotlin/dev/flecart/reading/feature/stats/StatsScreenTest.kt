package dev.flecart.reading.feature.stats

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.test.hasText
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.Card
import dev.flecart.reading.data.repo.CardRepository
import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.SrsState
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import dev.flecart.reading.model.Token
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.text.Coverage
import dev.flecart.reading.text.PreReading
import dev.flecart.reading.text.Segmenter
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import dev.flecart.reading.ui.testing.FakeAppGraph
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatsScreenTest {
    @get:Rule val rule = createComposeRule()

    private val now = 1_765_000_000_000L
    private val day = 86_400_000L

    // Chapter 0 is deliberately different so we can tell the screen uses currentChapter (= 1).
    private val chapter0 = ParsedChapter(0, "第一章", listOf("人人人。"))
    private val chapter1 = ParsedChapter(
        1, "大堂",
        listOf(
            "今天我们没想到她竟然坐在酒楼大堂。",
            "她目送一人。我们好！", // 好 is not in the lexicon: counts in the denominator, never pre-learned
        ),
    )
    private val statuses = mapOf(
        "我们" to WordStatus.KNOWN, "她" to WordStatus.KNOWN, "在" to WordStatus.KNOWN,
        "一" to WordStatus.KNOWN, "人" to WordStatus.KNOWN,
        "今天" to WordStatus.IGNORED, // counts as known for coverage, not in knownCount()
        "坐" to WordStatus.LEARNING,  // not known for coverage, not offered for pre-learning
    )

    private lateinit var fake: FakeAppGraph
    private var bookId = 0L

    private fun card(id: Long, word: String, due: Long) =
        Card(id, word, CardType.AUDIO, null, null, null, SrsState(dueMillis = due))

    /** FakeAppGraph.cards is an anonymous object; set its `streak` reflectively. */
    private fun setFakeStreak(days: Int) {
        val m = fake.cards.javaClass.getDeclaredMethod("setStreak", Int::class.javaPrimitiveType).apply { isAccessible = true }
        m.invoke(fake.cards, days)
    }

    private fun launch(streak: Int = 0, wrap: (FakeAppGraph) -> AppGraph = { it }) {
        fake = FakeAppGraph().apply {
            bookId = seedBook("长安的荔枝", listOf(chapter0, chapter1))
            books.value = books.value.map { it.copy(currentChapter = 1) }
            wordStatus.value = statuses
            cardList.value = listOf(
                card(1001, "坐", now - 1_000),
                card(1002, "坐", now - 5 * day),
                card(1003, "坐", now + day), // not due yet
            )
        }
        setFakeStreak(streak)
        val graph = wrap(fake)
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides graph) { StatsContent(graph, now) }
            }
        }
    }

    private fun waitForTag(tag: String) = rule.waitUntil(10_000) {
        rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun lexicon() = runBlocking { fake.dictionary.lexicon() }

    private fun chapterTokens(): List<Token> {
        val seg = Segmenter(lexicon())
        return chapter1.paragraphs.flatMap { seg.segment(it) }
    }

    @Test
    fun tilesShowKnownDueAndStreak() {
        launch(streak = 7)
        waitForTag("tile_streak")
        rule.onNodeWithTag("tile_known").assertTextEquals("5") // KNOWN only, IGNORED/LEARNING excluded
        rule.onNodeWithTag("tile_due").assertTextEquals("2")
        // Comes from cards.reviewStreak(now), not recomputed from reviewsPerDay (which would give 2).
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("tile_streak").assertTextEquals("7") }.isSuccess }
        rule.onNodeWithTag("tile_streak").assertTextEquals("7")
    }

    @Test
    fun addToReviewErrorShowsSnackbar() {
        launch(wrap = { f ->
            object : AppGraph by f {
                override val cards = object : CardRepository by f.cards {
                    override suspend fun addCardsForWord(word: String, sentence: String?, bookId: Long?, chapterIndex: Int?) =
                        throw java.io.IOException("disk full")
                }
            }
        })
        waitForTag("coverage_$bookId")
        rule.onNodeWithTag("add_${bookId}_竟然").performScrollTo().performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasText("disk full", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Couldn't add “竟然” to review", substring = true).assertExists()
        assertTrue(fake.cardList.value.none { it.word == "竟然" })
    }

    @Test
    fun coverageForCurrentChapterIsCorrect() {
        launch()
        waitForTag("coverage_$bookId")
        val tokens = chapterTokens()
        val expected = Coverage.known(tokens) { statuses[it] == WordStatus.KNOWN || statuses[it] == WordStatus.IGNORED }
        // Sanity: 15 word tokens, 8 known (今天 我们×2 她×2 在 一 人).
        assertEquals(15, tokens.count { it.isWord })
        assertEquals(8.0 / 15.0, expected, 1e-9)
        rule.onNodeWithTag("coverage_$bookId").assertTextEquals(formatPercent(expected))
        rule.onNodeWithText("53.3%").assertExists()
        rule.onNodeWithText("95%+ known words = comfortable reading (Hu & Nation 2000)").assertExists()
    }

    @Test
    fun preLearnListShowsExpectedWordsAndAddsCards() {
        launch()
        waitForTag("coverage_$bookId")
        val expected = PreReading.rank(chapterTokens(), { (statuses[it] ?: WordStatus.NEW) != WordStatus.NEW }, lexicon(), 10)
        assertEquals(setOf("没想到", "竟然", "酒楼", "大堂", "目送"), expected.toSet())
        expected.forEach { rule.onNodeWithTag("prelearn_${bookId}_$it").assertExists() }
        listOf("好", "坐", "我们", "今天").forEach {
            assertTrue(rule.onAllNodesWithTag("prelearn_${bookId}_$it").fetchSemanticsNodes().isEmpty())
        }

        rule.onNodeWithTag("add_${bookId}_竟然").performScrollTo().performClick()
        rule.waitUntil(5_000) { fake.cardList.value.any { it.word == "竟然" } }
        val created = fake.cardList.value.filter { it.word == "竟然" }
        assertEquals(
            setOf(CardType.WORD_IN_CONTEXT, CardType.CLOZE, CardType.AUDIO, CardType.MEANING_TO_WORD),
            created.map { it.type }.toSet(),
        )
        created.forEach {
            assertEquals("今天我们没想到她竟然坐在酒楼大堂。", it.sentence)
            assertEquals(bookId, it.bookId)
            assertEquals(1, it.chapterIndex)
        }
        // Second sentence of a paragraph is picked correctly too.
        rule.onNodeWithTag("add_${bookId}_目送").performScrollTo().performClick()
        rule.waitUntil(5_000) { fake.cardList.value.any { it.word == "目送" } }
        assertEquals("她目送一人。", fake.cardList.value.first { it.word == "目送" }.sentence)

        // The row stays, its button turns into a disabled "In review".
        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithTag("add_${bookId}_竟然").assertIsNotEnabled() }.isSuccess
        }
        rule.onNodeWithTag("add_${bookId}_竟然").assertIsNotEnabled()
    }

    private fun waitForCoverage(text: String) = rule.waitUntil(10_000) {
        runCatching { rule.onNodeWithTag("coverage_$bookId").assertTextEquals(text) }.isSuccess
    }

    private fun hasPreLearn(word: String) = rule.onAllNodesWithTag("prelearn_${bookId}_$word").fetchSemanticsNodes().isNotEmpty()

    @Test
    fun bookTermsAreSingleWordsAndNamesAreNeverUnknown() {
        launch()
        waitForCoverage("53.3%")
        assertTrue(hasPreLearn("酒楼"))

        // Mining finds a place: 酒楼大堂 becomes one known token (14 words, 9 known) and leaves pre-learning.
        fake.bookTerms.value = mapOf(bookId to listOf(BookTerm("酒楼大堂", TermKind.PLACE, TermSource.MINED)))
        waitForCoverage("64.3%")
        listOf("酒楼", "大堂", "酒楼大堂").forEach { assertFalse(it, hasPreLearn(it)) }

        // An idiom is one token too, but still a word to learn (14 words, 8 known).
        fake.bookTerms.value = mapOf(bookId to listOf(BookTerm("酒楼大堂", TermKind.IDIOM, TermSource.AI)))
        waitForCoverage("57.1%")
        assertTrue(hasPreLearn("酒楼大堂"))
    }

    @Test
    fun chartRenders() {
        launch()
        waitForTag("reviews_chart")
        rule.onNodeWithTag("reviews_chart").assertIsDisplayed()
    }

    @Test
    fun frozenEntryPointReadsGraphFromCompositionLocal() {
        fake = FakeAppGraph().apply {
            bookId = seedBook("长安的荔枝", listOf(chapter0, chapter1))
            books.value = books.value.map { it.copy(currentChapter = 1) }
            wordStatus.value = statuses
        }
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides fake) { StatsScreen() }
            }
        }
        waitForTag("coverage_$bookId")
        rule.onNodeWithTag("tile_known").assertTextEquals("5")
        rule.onNodeWithTag("reviews_chart").assertExists()
        rule.onNodeWithTag("coverage_$bookId").assertTextEquals("53.3%")
    }
}
