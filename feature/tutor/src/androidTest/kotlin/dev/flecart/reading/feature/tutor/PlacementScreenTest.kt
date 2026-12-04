package dev.flecart.reading.feature.tutor

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import dev.flecart.reading.ui.testing.FakeAppGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlacementScreenTest {
    @get:Rule val rule = createComposeRule()

    /** Fake dictionary with exactly 10 words per level for [levels] (the default fake entries are removed). */
    private fun graphWith(levels: IntRange): FakeAppGraph = FakeAppGraph().apply {
        dict.clear()
        for (level in levels) for (i in 0 until 10) {
            val w = "词$level-$i"
            dict[w] = listOf(DictEntry(w, w, "cí $level $i", "ci2", listOf("word $level/$i"), level, level * 100 + i))
        }
    }

    private fun launch(graph: FakeAppGraph, onDone: (Int) -> Unit) {
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides graph) { PlacementScreen(onDone = onDone) }
            }
        }
    }

    private fun waitFor(tag: String) = rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    /** Answers the 10 words of the current level. */
    private fun answerLevel(level: Int, known: Boolean) {
        repeat(10) { i ->
            waitFor(PlacementTags.PROGRESS)
            rule.onNodeWithTag(PlacementTags.PROGRESS).assertTextContains("HSK $level · ${i + 1}/10")
            rule.onNodeWithTag(if (known) PlacementTags.YES else PlacementTags.NO).performClick()
            rule.waitForIdle()
        }
    }

    @Test
    fun allYes_appliesHighestLevel_andMarksWordsKnown() {
        val graph = graphWith(1..3)
        var done: Int? = null
        launch(graph) { done = it }
        rule.onNodeWithText("HSK 4 (old)", substring = true).assertIsDisplayed()
        rule.onNodeWithTag(PlacementTags.START).performClick()

        waitFor(PlacementTags.WORD)
        // Pinyin is hidden until asked for; the meaning is never shown.
        rule.onNodeWithText("word 1/", substring = true).assertDoesNotExist()
        assertTrue(rule.onAllNodes(hasTestTag(PlacementTags.PINYIN)).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag(PlacementTags.PINYIN_BUTTON).performClick()
        rule.onNodeWithTag(PlacementTags.PINYIN).assertIsDisplayed()

        for (level in 1..3) answerLevel(level, known = true)

        waitFor(PlacementTags.RESULT_TEXT)
        rule.onNodeWithTag(PlacementTags.RESULT_TEXT).assertTextContains("HSK 1–3", substring = true)
        rule.onNodeWithTag(PlacementTags.bar(1)).assertTextContains("10/10")
        rule.onNodeWithTag(PlacementTags.APPLY).performScrollTo().performClick()

        waitFor(PlacementTags.APPLIED_TEXT)
        rule.onNodeWithTag(PlacementTags.APPLIED_TEXT).assertTextContains("Marked 30 words", substring = true)
        assertEquals(30, graph.wordStatus.value.count { it.value == WordStatus.KNOWN })
        assertNull(done)
        rule.onNodeWithTag(PlacementTags.CONTINUE).performClick()
        rule.waitForIdle()
        assertEquals(3, done)
    }

    @Test
    fun lowerByOne_appliesOneLevelLess() {
        val graph = graphWith(1..2)
        var done: Int? = null
        launch(graph) { done = it }
        rule.onNodeWithTag(PlacementTags.START).performClick()
        for (level in 1..2) answerLevel(level, known = true)
        waitFor(PlacementTags.RESULT_TEXT)
        rule.onNodeWithTag(PlacementTags.LOWER).performScrollTo().performClick()
        rule.onNodeWithTag(PlacementTags.RESULT_TEXT).assertTextContains("HSK 1 words", substring = true)
        rule.onNodeWithTag(PlacementTags.APPLY).performScrollTo().performClick()
        waitFor(PlacementTags.CONTINUE)
        assertEquals(10, graph.wordStatus.value.size)
        assertTrue(graph.wordStatus.value.keys.all { it.startsWith("词1-") })
        rule.onNodeWithTag(PlacementTags.CONTINUE).performClick()
        rule.waitForIdle()
        assertEquals(1, done)
    }

    @Test
    fun twoWeakLevels_stopEarly() {
        val graph = graphWith(1..5)
        var done: Int? = null
        launch(graph) { done = it }
        rule.onNodeWithTag(PlacementTags.START).performClick()
        answerLevel(1, known = true)
        answerLevel(2, known = false)
        answerLevel(3, known = false)

        // Levels 4 and 5 are never asked.
        waitFor(PlacementTags.RESULT_TEXT)
        assertTrue(rule.onAllNodes(hasTestTag(PlacementTags.WORD)).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag(PlacementTags.bar(4)).assertTextContains("—")
        rule.onNodeWithTag(PlacementTags.bar(3)).assertTextContains("0/10")
        rule.onNodeWithTag(PlacementTags.RESULT_TEXT).assertTextContains("HSK 1 words", substring = true)
        rule.onNodeWithTag(PlacementTags.APPLY).performScrollTo().performClick()
        waitFor(PlacementTags.CONTINUE)
        rule.onNodeWithTag(PlacementTags.CONTINUE).performClick()
        rule.waitForIdle()
        assertEquals(1, done)
    }

    @Test
    fun skip_onIntro_returnsZero_withoutMarkingWords() {
        val graph = graphWith(1..3)
        var done: Int? = null
        launch(graph) { done = it }
        rule.onNodeWithTag(PlacementTags.SKIP).performClick()
        rule.waitForIdle()
        assertEquals(0, done)
        assertTrue(graph.wordStatus.value.isEmpty())
    }

    @Test
    fun skip_onResult_returnsZero() {
        val graph = graphWith(1..1)
        var done: Int? = null
        launch(graph) { done = it }
        rule.onNodeWithTag(PlacementTags.START).performClick()
        answerLevel(1, known = true)
        waitFor(PlacementTags.RESULT_TEXT)
        rule.onNodeWithTag(PlacementTags.SKIP).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(0, done)
        assertTrue(graph.wordStatus.value.isEmpty())
    }
}
