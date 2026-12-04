package dev.flecart.reading.feature.reader

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import dev.flecart.reading.ui.testing.FakeAppGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.ui.ReaderPrefs
import org.junit.Test
import org.junit.runner.RunWith

/** Checks recordLookup / recordEncounters, as recorded by [FakeAppGraph]. */
@RunWith(AndroidJUnit4::class)
class ReaderRecordingTest {
    @get:Rule val rule = createComposeRule()

    private val fake = FakeAppGraph()
    private val graph get() = fake
    private val lookups get() = fake.lookups
    private val encounters get() = fake.encounters

    @Before fun resetPrefs() {
        ReaderPrefs.prefs(InstrumentationRegistry.getInstrumentation().targetContext).edit().clear().commit()
    }

    @Test fun recordsLookupAndChapterEncounters() {
        val id = fake.seedBook("书", listOf(
            ParsedChapter(0, "第1章", listOf("她坐在酒楼大堂。", "我们竟然在这里。")),
            ParsedChapter(1, "第2章", listOf("自己一人。")),
        ))
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides graph) { ReaderScreen(id, {}, { _, _ -> }) }
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(ReaderTags.paragraph(1)).fetchSemanticsNodes().isNotEmpty() }

        val node = rule.onNodeWithTag(ReaderTags.paragraph(1))
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        val center = results.first().getBoundingBox(2).center // 竟
        node.performTouchInput { click(center) }
        rule.waitUntil(5_000) { lookups.isNotEmpty() }
        assertEquals(Triple("竟然", "我们竟然在这里。", id), lookups.first())

        // The end card is visible for this short chapter -> encounters recorded once, word tokens only.
        rule.waitUntil(5_000) { encounters.isNotEmpty() }
        val words = encounters.first().toSet()
        assertTrue(words.containsAll(listOf("她", "酒楼", "竟然", "我们")))
        assertTrue(words.none { it == "。" })

        rule.onNodeWithTag(ReaderTags.LIST).performScrollToNode(hasTestTag(ReaderTags.NEXT_CHAPTER))
        rule.onNodeWithTag(ReaderTags.NEXT_CHAPTER).performClick()
        rule.waitUntil(5_000) { encounters.size >= 2 }
        rule.waitForIdle()
        assertEquals(1, encounters.count { "酒楼" in it }) // leaving the chapter does not double-count
        assertTrue(encounters.any { "自己" in it })
    }
}
