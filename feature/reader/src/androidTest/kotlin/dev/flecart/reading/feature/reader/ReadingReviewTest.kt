package dev.flecart.reading.feature.reader

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.model.CardState
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.Rating
import dev.flecart.reading.ui.testing.FakeAppGraph
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Review while reading: due words are marked and reviewed in place; a lookup of a word with cards brings its review forward. */
@RunWith(AndroidJUnit4::class)
class ReadingReviewTest {
    @get:Rule val rule = createComposeRule()

    private val fake = FakeAppGraph()
    private var bookId = 0L

    @Before fun setUp() {
        resetReaderState(InstrumentationRegistry.getInstrumentation().targetContext)
        bookId = fake.seedBook("书", listOf(ParsedChapter(0, "第1章", listOf("她坐在酒楼大堂。"))))
        runBlocking {
            fake.cards.addCardsForWord("酒楼", "酒楼很大。", bookId, 0)
            fake.cards.addCardsForWord("大堂", "大堂里人很多。", bookId, 0)
        }
        // Both reviewed before: 酒楼 is due now, 大堂 in a month.
        fake.cardList.value = fake.cardList.value.map {
            val due = if (it.word == "酒楼") 0L else System.currentTimeMillis() + 30 * 86_400_000L
            it.copy(srs = it.srs.copy(state = CardState.REVIEW, dueMillis = due))
        }
        rule.setReader(fake, bookId)
        rule.waitForTag(ReaderTags.paragraph(0))
    }

    private fun due() = rule.onNodeWithTag(ReaderTags.paragraph(0)).fetchSemanticsNode().config.getOrNull(DueWordsKey).orEmpty()

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test fun dueWordIsReviewedInPlaceWithTheMeaningHiddenUntilAnswered() {
        rule.waitUntil(5_000) { due() == "酒楼" }
        assertTrue("大堂" in rule.tinted(0))

        rule.touchWord(0, "酒楼")
        rule.waitForTag(ReaderTags.WORD_REVIEW)
        assertTrue(!exists(ReaderTags.WORD_DEFS) && !exists(ReaderTags.WORD_ADD) && !exists(ReaderTags.WORD_ASK_AI))
        rule.waitForIdle()
        assertTrue(fake.lookups.isEmpty() && fake.readingLookups.isEmpty())

        rule.onNodeWithTag(ReaderTags.WORD_KNEW).performClick()
        rule.waitForTag(ReaderTags.WORD_DEFS)
        assertTrue(exists(ReaderTags.WORD_REVIEWED) && !exists(ReaderTags.WORD_REVIEW))
        rule.waitUntil(5_000) { fake.readingReviews.isNotEmpty() }
        assertEquals(listOf("酒楼" to Rating.GOOD), fake.readingReviews)
        // Reviewed: no longer due, so the mark goes; the word stays tinted as learning.
        rule.waitUntil(5_000) { due().isEmpty() }
        assertTrue("酒楼" in rule.tinted(0))
        assertTrue(fake.lookups.isEmpty())
    }

    @Test fun forgettingADueWordIsAReviewAndALookup() {
        rule.waitUntil(5_000) { due() == "酒楼" }
        rule.touchWord(0, "酒楼")
        rule.onNodeWithTag(ReaderTags.WORD_FORGOT).performClick()
        rule.waitForTag(ReaderTags.WORD_DEFS)
        rule.waitUntil(5_000) { fake.readingReviews.isNotEmpty() && fake.lookups.isNotEmpty() }
        assertEquals(listOf("酒楼" to Rating.AGAIN), fake.readingReviews)
        assertEquals("酒楼", fake.lookups.single().first)
    }

    @Test fun lookingUpAWordNotDueBringsItsReviewForward() {
        rule.touchWord(0, "大堂")
        rule.waitForTag(ReaderTags.WORD_DEFS)
        assertTrue(!exists(ReaderTags.WORD_REVIEW))
        rule.waitUntil(5_000) { fake.readingLookups.isNotEmpty() }
        assertEquals(listOf("大堂"), fake.readingLookups)
        assertTrue(fake.readingReviews.isEmpty())
    }
}
