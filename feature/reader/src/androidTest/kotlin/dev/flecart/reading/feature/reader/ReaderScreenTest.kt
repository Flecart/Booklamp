package dev.flecart.reading.feature.reader

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.data.repo.ReadingPosition
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.ProbeResult
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import dev.flecart.reading.ui.testing.FakeAppGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderScreenTest {
    @get:Rule val rule = createComposeRule()

    private val p0 = "她坐在酒楼大堂。"
    private val p1 = "我们今天没想到她竟然在这里。真的！"

    private val fake = FakeAppGraph()
    private var talk: Pair<Long, Int>? = null

    private fun seed(chapters: List<ParsedChapter> = listOf(
        ParsedChapter(0, "第1章 酒楼", listOf(p0, p1)),
        ParsedChapter(1, "第2章 VIP", listOf("自己一人。")),
    )): Long = fake.seedBook("测试书", chapters)

    private fun open(bookId: Long) {
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides fake) {
                    ReaderScreen(bookId = bookId, onBack = {}, onChapterTalk = { b, c -> talk = b to c })
                }
            }
        }
        waitForTag(ReaderTags.paragraph(0))
    }

    private fun waitForTag(tag: String) = rule.waitUntil(10_000) {
        rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    /** Taps (or long-presses) the first char of [word] inside paragraph [index], using the real text layout. */
    private fun ComposeContentTestRule.touchWord(index: Int, word: String, long: Boolean = false) {
        val node = onNodeWithTag(ReaderTags.paragraph(index))
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        val layout = results.first()
        val at = layout.layoutInput.text.text.indexOf(word)
        assertTrue("'$word' not in paragraph $index", at >= 0)
        val center = layout.getBoundingBox(at).center
        node.performTouchInput { if (long) longClick(center) else click(center) }
    }

    private fun tinted(index: Int): List<String> =
        rule.onNodeWithTag(ReaderTags.paragraph(index)).fetchSemanticsNode().config.getOrNull(TintedWordsKey)
            .orEmpty().split(',').filter { it.isNotEmpty() }

    @Test fun rendersSeededChapterText() {
        open(seed())
        rule.onNodeWithText(p0).assertExists()
        rule.onNodeWithText(p1).assertExists()
        rule.onNodeWithTag(ReaderTags.TITLE).assertExists()
        assertTrue(rule.onAllNodesWithText("第1章 酒楼").fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun tapWordOpensSheetWithDefinition() {
        open(seed())
        rule.touchWord(1, "竟然")
        waitForTag(ReaderTags.WORD_SHEET)
        rule.onNodeWithText("1. unexpectedly", substring = true).assertExists()
        rule.onNodeWithText("jìng rán", substring = true).assertExists()
        rule.onNodeWithText("HSK 4").assertExists()
    }

    @Test fun punctuationIsNotTappable() {
        open(seed())
        rule.touchWord(0, "。")
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithTag(ReaderTags.WORD_SHEET).fetchSemanticsNodes().isEmpty())
    }

    @Test fun addToReviewCreatesCards() {
        val id = seed()
        open(id)
        rule.touchWord(1, "竟然")
        waitForTag(ReaderTags.WORD_ADD)
        rule.onNodeWithTag(ReaderTags.WORD_ADD).performClick()
        rule.waitUntil(5_000) { fake.cardList.value.any { it.word == "竟然" } }
        val cards = fake.cardList.value.filter { it.word == "竟然" }
        assertEquals(4, cards.size)
        assertTrue(cards.all { it.sentence == "我们今天没想到她竟然在这里。" && it.bookId == id && it.chapterIndex == 0 })
        rule.waitUntil(5_000) { tinted(1).contains("竟然") }
        assertEquals(WordStatus.LEARNING, fake.wordStatus.value["竟然"])
    }

    @Test fun knownRemovesTint() {
        open(seed())
        rule.waitUntil(5_000) { tinted(1).contains("竟然") }
        rule.touchWord(1, "竟然")
        waitForTag(ReaderTags.WORD_KNOWN)
        rule.onNodeWithTag(ReaderTags.WORD_KNOWN).performClick()
        rule.waitUntil(5_000) { !tinted(1).contains("竟然") }
        assertEquals(WordStatus.KNOWN, fake.wordStatus.value["竟然"])
        assertTrue(tinted(1).contains("没想到"))
    }

    @Test fun explainSentenceShowsBannerWhenVpnOff() {
        fake.aiStatus = AiStatus(NetworkHint.VPN_OFF, vpnActive = false, probe = ProbeResult.Unreachable("timeout"))
        var called = false
        fake.aiReply = { _, _ -> called = true; Result.success("不该出现") }
        open(seed())
        rule.touchWord(1, "竟然", long = true)
        waitForTag(ReaderTags.EXPLAIN)
        rule.onNodeWithTag(ReaderTags.EXPLAIN).performClick()
        waitForTag(ReaderTags.AI_BANNER)
        rule.onNodeWithTag(ReaderTags.AI_BANNER).assertExists()
        rule.onNodeWithText("turn on your VPN", substring = true).assertExists()
        assertTrue(rule.onAllNodesWithTag(ReaderTags.EXPLAIN_REPLY).fetchSemanticsNodes().isEmpty())
        assertFalse(called)
    }

    @Test fun explainSentenceShowsReplyWhenOk() {
        fake.aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = ProbeResult.Ok)
        var system = ""
        var messages: List<ChatMessage> = emptyList()
        fake.aiReply = { s, m -> system = s; messages = m; Result.success("“竟然”表示出乎意料。") }
        open(seed())
        rule.touchWord(1, "竟然", long = true)
        waitForTag(ReaderTags.EXPLAIN)
        rule.onNodeWithTag(ReaderTags.EXPLAIN).performClick()
        waitForTag(ReaderTags.EXPLAIN_REPLY)
        rule.onNodeWithText("“竟然”表示出乎意料。").assertExists()
        assertTrue(system.contains("我们今天没想到她竟然在这里。"))
        assertEquals("请解释这句话", messages.single().text)
    }

    @Test fun explainSentenceShowsErrorOnFailure() {
        fake.aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = ProbeResult.Ok)
        fake.aiReply = { _, _ -> Result.failure(RuntimeException("boom")) }
        open(seed())
        rule.touchWord(0, "酒楼", long = true)
        waitForTag(ReaderTags.EXPLAIN)
        rule.onNodeWithTag(ReaderTags.EXPLAIN).performClick()
        waitForTag(ReaderTags.EXPLAIN_ERROR)
    }

    @Test fun endOfChapterButtonCallsChapterTalk() {
        val id = seed()
        open(id)
        rule.onNodeWithTag(ReaderTags.LIST).performScrollToNode(hasTestTag(ReaderTags.CHAPTER_TALK))
        rule.onNodeWithTag(ReaderTags.CHAPTER_TALK).performClick()
        rule.runOnIdle { assertEquals(id to 0, talk) }
    }

    @Test fun nextChapterFromEndCard() {
        val id = seed()
        open(id)
        rule.onNodeWithTag(ReaderTags.LIST).performScrollToNode(hasTestTag(ReaderTags.NEXT_CHAPTER))
        rule.onNodeWithTag(ReaderTags.NEXT_CHAPTER).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ReaderTags.paragraph(1)).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("自己一人。").assertExists()
        rule.waitUntil(5_000) { fake.positions[id] == ReadingPosition(1, 0) }
    }

    @Test fun restoresSavedPositionAndSavesOnScroll() {
        val paragraphs = List(80) { "第${it}段：她坐在酒楼大堂，我们今天没想到她竟然在这里。" }
        val id = seed(listOf(ParsedChapter(0, "第1章", listOf(p0)), ParsedChapter(1, "第2章", paragraphs)))
        fake.positions[id] = ReadingPosition(1, 40)
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides fake) {
                    ReaderScreen(bookId = id, onBack = {}, onChapterTalk = { _, _ -> })
                }
            }
        }
        waitForTag(ReaderTags.paragraph(40))
        assertTrue(rule.onAllNodesWithTag(ReaderTags.paragraph(0)).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag(ReaderTags.LIST).performScrollToNode(hasTestTag(ReaderTags.paragraph(70)))
        rule.waitUntil(5_000) { (fake.positions[id]?.paragraphIndex ?: 0) > 40 }
        assertEquals(1, fake.positions[id]!!.chapterIndex)
    }

    @Test fun pinyinToggleShowsPinyinAboveNewWordsOnly() {
        fake.wordStatus.value = mapOf("酒楼" to WordStatus.KNOWN)
        open(seed())
        rule.onNodeWithTag(ReaderTags.PINYIN).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("jìng rán").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(rule.onAllNodesWithText("jiǔ lóu").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("竟然").performClick()
        waitForTag(ReaderTags.WORD_SHEET)
    }
}
