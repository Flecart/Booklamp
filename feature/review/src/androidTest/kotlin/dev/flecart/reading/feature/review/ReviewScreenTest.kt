package dev.flecart.reading.feature.review

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.repo.Card
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SrsState
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import dev.flecart.reading.ui.testing.FakeAppGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReviewScreenTest {
    @get:Rule val rule = createComposeRule()

    private val now = 1_700_000_000_000L
    private val sentence = "她竟然坐在酒楼大堂。"


    private fun card(id: Long, word: String, type: CardType, s: String? = sentence) =
        Card(id, word, type, s, 1L, 0, SrsState(dueMillis = 0))

    private fun launch(
        vararg cards: Card,
        speaker: FakeSpeaker = FakeSpeaker(),
        onDone: () -> Unit = {},
    ): FakeAppGraph {
        val graph = FakeAppGraph().apply { cardList.value = cards.toList() }
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides graph) {
                    ReviewSession(graph = graph, onDone = onDone, clock = { now }, speaker = speaker)
                }
            }
        }
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasTestTag(ReviewTags.PROMPT)).fetchSemanticsNodes().isNotEmpty() ||
                rule.onAllNodes(hasTestTag(ReviewTags.EMPTY)).fetchSemanticsNodes().isNotEmpty()
        }
        return graph
    }

    private fun waitForText(text: String, substring: Boolean = true) = rule.waitUntil(5_000) {
        rule.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun reveal() = rule.onNodeWithTag(ReviewTags.REVEAL).performClick()

    @Test fun wordInContext_showsSentenceThenPinyinAndDefinitions() {
        launch(card(1, "竟然", CardType.WORD_IN_CONTEXT))
        rule.onNodeWithText(sentence).assertIsDisplayed()
        rule.onNodeWithText("unexpectedly", substring = true).assertDoesNotExist()
        reveal()
        waitForText("jìng rán")
        rule.onNodeWithText("unexpectedly", substring = true).assertIsDisplayed()
        rule.onNodeWithText("▶  Listen 听").assertExists()
    }

    @Test fun cloze_blanksWordAndMarksTypedAnswer() {
        launch(card(1, "竟然", CardType.CLOZE))
        rule.onNodeWithText("她＿＿坐在酒楼大堂。").assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.INPUT).performTextInput("竟然")
        rule.onNodeWithTag(ReviewTags.CHECK).performClick()
        rule.onNodeWithText("✓ Correct 对了").assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.ANSWER).assertExists()
    }

    @Test fun cloze_revealWithoutTypingHasNoMark() {
        launch(card(1, "竟然", CardType.CLOZE))
        reveal()
        rule.onNodeWithTag(ReviewTags.rate(Rating.GOOD)).assertIsDisplayed()
        rule.onNodeWithText("✓ Correct 对了").assertDoesNotExist()
        rule.onNodeWithText("You wrote", substring = true).assertDoesNotExist()
    }

    @Test fun audio_autoSpeaksAndReplays() {
        val speaker = FakeSpeaker()
        launch(card(1, "酒楼", CardType.AUDIO), speaker = speaker)
        rule.onNodeWithText("Listen 听一听").assertIsDisplayed()
        rule.waitForIdle()
        assertEquals(listOf("酒楼"), speaker.spoken)
        rule.onNodeWithTag(ReviewTags.REPLAY).performClick()
        assertEquals(listOf("酒楼", "酒楼"), speaker.spoken)
        rule.onNodeWithText("jiǔ lóu").assertDoesNotExist()
        reveal()
        waitForText("jiǔ lóu")
        rule.onNodeWithText("tavern", substring = true).assertIsDisplayed()
    }

    @Test fun audio_fallsBackToPinyinWithoutTts() {
        launch(card(1, "酒楼", CardType.AUDIO), speaker = FakeSpeaker(available = false))
        waitForText("jiǔ lóu")
        rule.onNodeWithText("Text-to-speech is unavailable", substring = true).assertIsDisplayed()
    }

    @Test fun audio_ttsStartingUpIsTreatedAsAvailableThenFallsBack() {
        val speaker = FakeSpeaker(available = null)
        launch(card(1, "酒楼", CardType.AUDIO), speaker = speaker)
        rule.onNodeWithText("Text-to-speech is unavailable", substring = true).assertDoesNotExist()
        rule.runOnIdle { speaker.available.value = false }
        waitForText("jiǔ lóu")
        rule.onNodeWithText("Text-to-speech is unavailable", substring = true).assertIsDisplayed()
    }

    @Test fun meaningToWord_showsDefinitionsAndChecksAnswer() {
        launch(card(1, "竟然", CardType.MEANING_TO_WORD))
        waitForText("unexpectedly")
        rule.onNodeWithText("jìng rán").assertIsDisplayed()
        rule.onNodeWithText("竟然").assertDoesNotExist()
        rule.onNodeWithTag(ReviewTags.INPUT).performTextInput("竟")
        rule.onNodeWithTag(ReviewTags.CHECK).performClick()
        rule.onNodeWithText("✗ You wrote: 竟").assertIsDisplayed()
    }

    @Test fun legacyUseItCard_isSkippableFallback() {
        val graph = launch(card(1, "竟然", CardType.USE_IT))
        rule.onNodeWithText("no longer used", substring = true).assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.SKIP).performClick()
        rule.onNodeWithTag(ReviewTags.EMPTY).assertIsDisplayed()
        assertEquals(0, graph.cardList.value.single().srs.reps)
    }

    @Test fun intervalLabelsArePresent() {
        launch(card(1, "竟然", CardType.WORD_IN_CONTEXT))
        reveal()
        // New card under FSRS-5 defaults: AGAIN -> 1m (learning step), GOOD -> 10m.
        rule.onNodeWithTag(ReviewTags.interval(Rating.AGAIN), useUnmergedTree = true).assertExists()
        rule.onNodeWithText("1m", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("10m", useUnmergedTree = true).assertExists()
        for (r in Rating.entries) {
            val text = rule.onNodeWithTag(ReviewTags.interval(r), useUnmergedTree = true)
                .fetchSemanticsNode().config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }
                ?.joinToString { it.text }.orEmpty()
            assertTrue("empty interval for $r", text.isNotBlank())
        }
        rule.onNodeWithText("重来", substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithText("容易", substring = true, useUnmergedTree = true).assertExists()
    }

    @Test fun ratingCallsReviewAndAdvances() {
        val graph = launch(card(1, "竟然", CardType.WORD_IN_CONTEXT), card(2, "酒楼", CardType.MEANING_TO_WORD))
        rule.onNodeWithText("2 left").assertIsDisplayed()
        reveal()
        rule.onNodeWithTag(ReviewTags.rate(Rating.GOOD)).performClick()
        waitForText("1 left")
        val reviewed = graph.cardList.value.first { it.id == 1L }
        assertEquals(1, reviewed.srs.reps)
        assertEquals(now + 3 * 86_400_000L, reviewed.srs.dueMillis) // fake schedule: GOOD = +3 days
        rule.onNodeWithText("Which word is this? 写出这个词").assertIsDisplayed()
    }

    @Test fun againRequeuesCardInSession() {
        val graph = launch(card(1, "竟然", CardType.WORD_IN_CONTEXT))
        reveal()
        rule.onNodeWithTag(ReviewTags.rate(Rating.AGAIN)).performClick()
        rule.waitUntil(5_000) { graph.cardList.value.single().srs.reps == 1 }
        // Same card again, back to its unrevealed prompt.
        rule.onNodeWithText("1 left").assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.REVEAL).assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.EMPTY).assertDoesNotExist()
        reveal()
        rule.onNodeWithTag(ReviewTags.rate(Rating.GOOD)).performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag(ReviewTags.EMPTY)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, graph.cardList.value.single().srs.reps)
        rule.onNodeWithText("Reviewed 2 cards · 1 again 重来").assertIsDisplayed()
    }

    @Test fun emptyStateWhenNothingDue() {
        var done = 0
        launch(Card(1, "竟然", CardType.AUDIO, null, null, null, SrsState(dueMillis = now + 86_400_000L)), onDone = { done++ })
        rule.onNodeWithTag(ReviewTags.EMPTY).assertIsDisplayed()
        rule.onNodeWithText("All done 今天复习完了").assertIsDisplayed()
        rule.onNodeWithText("No cards are due right now.").assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.DONE).performClick()
        assertEquals(1, done)
    }

    @Test fun entryPoint_usesLocalAppGraphAndRealSpeech() {
        val graph = FakeAppGraph().apply { cardList.value = listOf(card(1, "竟然", CardType.WORD_IN_CONTEXT)) }
        var done = 0
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides graph) { ReviewScreen(onDone = { done++ }) }
            }
        }
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag(ReviewTags.PROMPT)).fetchSemanticsNodes().isNotEmpty() }
        reveal()
        rule.onNodeWithTag(ReviewTags.rate(Rating.EASY)).performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag(ReviewTags.EMPTY)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, graph.cardList.value.single().srs.reps)
        rule.onNodeWithTag(ReviewTags.DONE).performClick()
        assertEquals(1, done)
    }

    @Test fun siblingsAreNotShownBackToBack() {
        launch(
            card(1, "竟然", CardType.WORD_IN_CONTEXT),
            card(2, "竟然", CardType.CLOZE),
            card(3, "酒楼", CardType.MEANING_TO_WORD),
        )
        reveal()
        rule.onNodeWithTag(ReviewTags.rate(Rating.GOOD)).performClick()
        waitForText("2 left")
        rule.onNodeWithText("Which word is this? 写出这个词").assertIsDisplayed()
    }
}
