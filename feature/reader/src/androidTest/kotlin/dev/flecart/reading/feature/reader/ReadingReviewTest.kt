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
            fake.cards.addCardsForWord("坐", "请坐。", bookId, 0)   // never reviewed: due, offered too
        }
        // 酒楼 and 大堂 were reviewed two days ago: 酒楼 is due now, 大堂 in a month.
        val twoDaysAgo = System.currentTimeMillis() - 2 * 86_400_000L
        fake.cardList.value = fake.cardList.value.map {
            when (it.word) {
                "酒楼" -> it.copy(srs = it.srs.copy(state = CardState.REVIEW, dueMillis = 0L, lastReviewMillis = twoDaysAgo))
                "大堂" -> it.copy(srs = it.srs.copy(state = CardState.REVIEW, lastReviewMillis = twoDaysAgo,
                    dueMillis = System.currentTimeMillis() + 30 * 86_400_000L))
                else -> it
            }
        }
        rule.setReader(fake, bookId)
        rule.waitForTag(ReaderTags.paragraph(0))
    }

    private fun due() = rule.onNodeWithTag(ReaderTags.paragraph(0)).fetchSemanticsNode().config.getOrNull(DueWordsKey).orEmpty()

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test fun dueWordIsReviewedInPlaceWithTheMeaningHiddenUntilAnswered() {
        rule.waitUntil(5_000) { due() == "坐,酒楼" }
        assertTrue("大堂" in rule.tinted(0))

        rule.touchWord(0, "酒楼")
        rule.waitForTag(ReaderTags.WORD_REVIEW)
        assertTrue(!exists(ReaderTags.WORD_DEFS) && !exists(ReaderTags.WORD_ADD) && !exists(ReaderTags.WORD_ASK_AI))
        rule.waitForIdle()
        assertTrue(fake.lookups.isEmpty() && fake.readingLookups.isEmpty())

        // Anki style: show the answer, then rate. Until rated, no other actions.
        rule.onNodeWithTag(ReaderTags.WORD_SHOW_ANSWER).performClick()
        rule.waitForTag(ReaderTags.WORD_DEFS)
        assertTrue(!exists(ReaderTags.WORD_REVIEW) && !exists(ReaderTags.WORD_ADD) && Rating.entries.all { exists(ReaderTags.rate(it)) })
        rule.onNodeWithTag(ReaderTags.rate(Rating.GOOD)).performClick()
        rule.waitForTag(ReaderTags.WORD_REVIEWED)
        assertTrue(exists(ReaderTags.WORD_ADD) && Rating.entries.none { exists(ReaderTags.rate(it)) })
        rule.waitUntil(5_000) { fake.readingReviews.isNotEmpty() }
        assertEquals(listOf("酒楼" to Rating.GOOD), fake.readingReviews)
        // Reviewed: no longer due, so the mark goes; the word stays tinted as learning.
        rule.waitUntil(5_000) { due() == "坐" }
        assertTrue("酒楼" in rule.tinted(0))
        assertTrue(fake.lookups.isEmpty())
    }

    @Test fun easyIsRecordedAsEasy() {
        rule.waitUntil(5_000) { due() == "坐,酒楼" }
        rule.touchWord(0, "坐")
        rule.onNodeWithTag(ReaderTags.WORD_SHOW_ANSWER).performClick()
        rule.onNodeWithTag(ReaderTags.rate(Rating.EASY)).performClick()
        rule.waitUntil(5_000) { fake.readingReviews.isNotEmpty() }
        assertEquals(listOf("坐" to Rating.EASY), fake.readingReviews)
        assertTrue(fake.lookups.isEmpty())
    }

    @Test fun forgettingADueWordIsAReviewAndALookup() {
        rule.waitUntil(5_000) { due() == "坐,酒楼" }
        rule.touchWord(0, "酒楼")
        rule.onNodeWithTag(ReaderTags.WORD_SHOW_ANSWER).performClick()
        rule.onNodeWithTag(ReaderTags.rate(Rating.AGAIN)).performClick()
        rule.waitForTag(ReaderTags.WORD_REVIEWED)
        rule.waitUntil(5_000) { fake.readingReviews.isNotEmpty() && fake.lookups.isNotEmpty() }
        assertEquals(listOf("酒楼" to Rating.AGAIN), fake.readingReviews)
        assertEquals("酒楼", fake.lookups.single().first)
        // Answered either way: not offered again right away.
        rule.waitUntil(5_000) { due() == "坐" }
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
