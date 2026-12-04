package dev.flecart.reading.feature.reader

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.swipeUp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.unit.sp
import dev.flecart.reading.ui.ReaderPrefs
import org.junit.Before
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

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** Reader prefs live in real SharedPreferences: start every test from the defaults. */
    @Before fun resetPrefs() { ReaderPrefs.prefs(context).edit().clear().commit() }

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
    private fun ComposeContentTestRule.touchWord(index: Int, word: String, long: Boolean = false, last: Boolean = false) {
        val node = onNodeWithTag(ReaderTags.paragraph(index))
        val layout = layoutOf(index)
        val text = layout.layoutInput.text.text
        val at = if (last) text.lastIndexOf(word) else text.indexOf(word)
        assertTrue("'$word' not in paragraph $index", at >= 0)
        val center = layout.getBoundingBox(at).center
        node.performTouchInput { if (long) longClick(center) else click(center) }
    }

    private fun layoutOf(index: Int): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithTag(ReaderTags.paragraph(index)).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.first()
    }

    private fun inSheet(text: String) = hasText(text, substring = true) and hasAnyAncestor(hasTestTag(ReaderTags.WORD_SHEET))
    private fun inParagraph(i: Int, text: String) = hasText(text) and hasAnyAncestor(hasTestTag(ReaderTags.paragraph(i)))

    private fun dotted(index: Int): List<String> =
        rule.onNodeWithTag(ReaderTags.paragraph(index)).fetchSemanticsNode().config.getOrNull(DottedWordsKey)
            .orEmpty().split(',').filter { it.isNotEmpty() }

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
        rule.onNode(inSheet("jìng rán")).assertExists()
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

    @Test fun longExplanationScrollsToTheEnd() {
        fake.aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = ProbeResult.Ok)
        val long = (1..60).joinToString("\n") { "第${it}行：这是一段很长的解释，用来测试滚动。" } + "\n最后一行END"
        fake.aiReply = { _, _ -> Result.success(long) }
        open(seed())
        rule.touchWord(1, "竟然", long = true)
        waitForTag(ReaderTags.EXPLAIN)
        rule.onNodeWithTag(ReaderTags.EXPLAIN).performClick()
        waitForTag(ReaderTags.EXPLAIN_REPLY)
        rule.waitForIdle()
        repeat(12) {
            rule.onNodeWithTag(ReaderTags.SENTENCE_SHEET).performTouchInput { swipeUp() }
            rule.waitForIdle()
        }
        rule.onNodeWithText("最后一行END", substring = true).assertIsDisplayed()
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
        rule.waitUntil(5_000) { rule.onAllNodes(inParagraph(1, "jìng rán")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(rule.onAllNodesWithText("jiǔ lóu").fetchSemanticsNodes().isEmpty())
        rule.onNode(inParagraph(1, "竟然")).performClick()
        waitForTag(ReaderTags.WORD_SHEET)
        rule.waitUntil(5_000) { ReaderPrefs.read(context).pinyinUnknown } // the toggle is persisted
    }

    @Test fun prefsAppliedOnOpenAndChangesPersisted() {
        ReaderPrefs.write(context, ReaderPrefs.Values(fontSp = 26, pinyinUnknown = false))
        open(seed())
        rule.waitUntil(5_000) { layoutOf(0).layoutInput.style.fontSize == 26.sp }
        rule.onNodeWithContentDescription("Text size 字号").performClick()
        rule.onNodeWithTag(ReaderTags.FONT_LARGER).performClick()
        rule.waitUntil(5_000) { layoutOf(0).layoutInput.style.fontSize == 28.sp }
        rule.waitUntil(5_000) { ReaderPrefs.read(context).fontSp == 28 }
    }

    @Test fun pinyinPrefAppliedOnOpen() {
        ReaderPrefs.write(context, ReaderPrefs.Values(fontSp = 20, pinyinUnknown = true))
        fake.wordStatus.value = mapOf("酒楼" to WordStatus.KNOWN)
        val id = fake.seedBook("书", listOf(ParsedChapter(0, "第1章", listOf(p1))))
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides fake) { ReaderScreen(bookId = id, onBack = {}, onChapterTalk = { _, _ -> }) }
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodes(inParagraph(0, "jìng rán")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Hide pinyin 隐藏拼音").assertExists()
    }

    @Test fun adjacentNewWordsAreSeparateAndNonLexiconCharsDotted() {
        open(seed())
        rule.waitUntil(5_000) { tinted(0).isNotEmpty() }
        // 酒楼大堂: two adjacent NEW words, highlighted one by one (each drawn as its own inset box).
        assertEquals(listOf("她", "坐", "在", "酒楼", "大堂"), tinted(0))
        // 这里 / 真的 are not in the test lexicon: single chars get the dotted underline, not the NEW tint.
        assertEquals(listOf("这", "里", "真", "的"), dotted(1))
        assertFalse(tinted(1).contains("这"))
        rule.touchWord(1, "这") // still tappable
        waitForTag(ReaderTags.WORD_SHEET)
        rule.onNodeWithText("No dictionary entry", substring = true).assertExists()
    }

    @Test fun tappedOccurrenceIsHighlightedInSheet() {
        open(fake.seedBook("书", listOf(ParsedChapter(0, "第1章", listOf("她说她来了。")))))
        rule.touchWord(0, "她", last = true)
        waitForTag(ReaderTags.SENTENCE_IN_SHEET)
        val at = rule.onNodeWithTag(ReaderTags.SENTENCE_IN_SHEET).fetchSemanticsNode().config[HighlightStartKey]
        assertEquals(2, at)
    }

    @Test fun preReadingCardListsWordsAndAddsAll() {
        fake.wordStatus.value = listOf("她", "坐", "在", "我们", "今天").associateWith { WordStatus.KNOWN }
        val id = seed()
        open(id)
        waitForTag(ReaderTags.PRE_READING)
        rule.onNodeWithText("Words to know first 先学这些词").assertExists()
        for (w in listOf("酒楼", "大堂", "没想到", "竟然")) waitForTag(ReaderTags.preReadingWord(w))
        for (w in listOf("她", "我们", "这")) {
            assertTrue(rule.onAllNodesWithTag(ReaderTags.preReadingWord(w)).fetchSemanticsNodes().isEmpty())
        }
        // Pinyin + first definition from the batched lookup.
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasText("jìng rán") and hasAnyAncestor(hasTestTag(ReaderTags.PRE_READING))).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNode(hasText("unexpectedly") and hasAnyAncestor(hasTestTag(ReaderTags.PRE_READING))).assertExists()

        rule.onNodeWithTag(ReaderTags.PRE_READING_ADD_ALL).performClick()
        rule.waitUntil(5_000) { fake.cardList.value.map { it.word }.toSet() == setOf("酒楼", "大堂", "没想到", "竟然") }
        val c = fake.cardList.value.first { it.word == "竟然" && it.sentence != null }
        assertEquals("我们今天没想到她竟然在这里。", c.sentence)
        assertEquals(id, c.bookId)
        assertEquals(0, c.chapterIndex)
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ReaderTags.preReadingAdd("竟然")).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithTag(ReaderTags.PRE_READING_ADD_ALL).assertIsNotEnabled()
    }

    @Test fun preReadingSingleAddAndCollapse() {
        fake.wordStatus.value = listOf("她", "坐", "在", "我们", "今天").associateWith { WordStatus.KNOWN }
        open(seed())
        waitForTag(ReaderTags.preReadingAdd("没想到"))
        rule.onNodeWithTag(ReaderTags.preReadingAdd("没想到")).performClick()
        rule.waitUntil(5_000) { fake.cardList.value.any { it.word == "没想到" } }
        assertTrue(fake.cardList.value.none { it.word == "竟然" })
        rule.onNodeWithTag(ReaderTags.PRE_READING_TOGGLE).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ReaderTags.preReadingWord("竟然")).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun knowTheRestMarksOnlyUnlookedNewWords() {
        fake.wordStatus.value = mapOf("她" to WordStatus.LEARNING)
        open(seed())
        rule.touchWord(1, "竟然")
        waitForTag(ReaderTags.WORD_SHEET)
        rule.onNodeWithContentDescription("Close sheet").performClick() // scrim: dismiss without changing the status
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ReaderTags.WORD_SHEET).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithTag(ReaderTags.LIST).performScrollToNode(hasTestTag(ReaderTags.KNOW_REST))
        rule.onNodeWithTag(ReaderTags.COVERAGE).assertExists()
        rule.onNodeWithTag(ReaderTags.KNOW_REST).performClick()
        waitForTag(ReaderTags.KNOW_REST_DIALOG)
        // Dictionary words still NEW: 坐 在 酒楼 大堂 我们 今天 没想到 (竟然 was looked up, 她 is LEARNING).
        rule.onNodeWithText("Mark 7 new words", substring = true).assertExists()
        rule.onNodeWithTag(ReaderTags.KNOW_REST_CONFIRM).performClick()
        rule.waitUntil(5_000) { fake.wordStatus.value["酒楼"] == WordStatus.KNOWN }
        val s = fake.wordStatus.value
        for (w in listOf("坐", "在", "酒楼", "大堂", "我们", "今天", "没想到")) assertEquals(w, WordStatus.KNOWN, s[w])
        assertEquals(null, s["竟然"])
        assertEquals(WordStatus.LEARNING, s["她"])
        assertEquals(null, s["这"])
    }

    @Test fun knowTheRestRemembersLookupsAcrossStateRestore() {
        fake.wordStatus.value = mapOf("她" to WordStatus.LEARNING)
        val id = seed()
        val tester = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        tester.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides fake) { ReaderScreen(bookId = id, onBack = {}, onChapterTalk = { _, _ -> }) }
            }
        }
        waitForTag(ReaderTags.paragraph(1))
        rule.touchWord(1, "竟然")
        waitForTag(ReaderTags.WORD_SHEET)
        rule.onNodeWithContentDescription("Close sheet").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ReaderTags.WORD_SHEET).fetchSemanticsNodes().isEmpty() }
        // Like leaving for the chapter tutor and coming back: the screen is rebuilt from saved state.
        tester.emulateSavedInstanceStateRestore()
        waitForTag(ReaderTags.paragraph(1))
        rule.onNodeWithTag(ReaderTags.LIST).performScrollToNode(hasTestTag(ReaderTags.KNOW_REST))
        rule.onNodeWithTag(ReaderTags.KNOW_REST).performClick()
        waitForTag(ReaderTags.KNOW_REST_DIALOG)
        rule.onNodeWithText("Mark 7 new words", substring = true).assertExists()
    }

    @Test fun coverageLineReflectsKnownWords() {
        // Ch.2 "自己一人。" -> words 自己, 一, 人; one of three known.
        fake.wordStatus.value = mapOf("自己" to WordStatus.KNOWN)
        open(fake.seedBook("书", listOf(ParsedChapter(0, "第1章", listOf("自己一人。")))))
        rule.onNodeWithTag(ReaderTags.LIST).performScrollToNode(hasTestTag(ReaderTags.COVERAGE))
        rule.onNodeWithText("You knew 33% of this chapter").assertExists()
    }
}
