package dev.flecart.reading.feature.reader

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.data.repo.AiGateway
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.ProbeResult
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.ui.ReaderPrefs
import dev.flecart.reading.ui.testing.FakeAppGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.io.File
import androidx.compose.ui.semantics.getOrNull
import java.util.concurrent.TimeUnit

/** The explain-sentence chat: streaming, follow-ups, the level-aware prompt, and "Ask AI" from the word sheet. */
@RunWith(AndroidJUnit4::class)
class ExplainChatScreenTest {
    @get:Rule val rule = createComposeRule()

    private val sentence = "我们今天没想到越之恒竟然在这里。"
    private val fake = FakeAppGraph().apply { aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = ProbeResult.Ok) }
    private var system = ""
    private var sent: List<ChatMessage> = emptyList()

    @Before fun resetPrefs() {
        resetReaderState(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    private fun open(graph: AppGraph = fake): Long {
        val id = fake.seedBook("书", listOf(ParsedChapter(0, "第1章", listOf(sentence + "真的！"))))
        fake.bookTerms.value = mapOf(id to listOf(BookTerm("越之恒", TermKind.NAME, TermSource.MINED, "Yuè Zhīhéng", "male lead")))
        rule.setReader(graph, id)
        rule.waitForTag(ReaderTags.paragraph(0))
        return id
    }

    private fun explain() {
        rule.touchWord(0, "竟然", long = true)
        rule.waitForTag(ReaderTags.EXPLAIN)
        rule.onNodeWithTag(ReaderTags.EXPLAIN).performClick()
    }

    private fun waitForText(text: String) = rule.waitUntil(5_000) {
        rule.onAllNodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag(ReaderTags.SENTENCE_SHEET)))
            .fetchSemanticsNodes().isNotEmpty()
    }

    /** Replies by turn count: the explanation first, then a numbered follow-up answer. */
    private fun replyByTurn() {
        fake.aiReply = { s, m ->
            system = s
            sent = m
            Result.success(if (m.size == 1) "解释一" else "回答${m.size / 2}")
        }
    }

    @Test fun followUpChipSendsAndShowsTheSecondReply() {
        replyByTurn()
        open()
        explain()
        waitForText("解释一")
        rule.onNodeWithTag(ReaderTags.explainChip(0)).performClick()
        waitForText("回答1")
        val chip = QUICK_ASKS[0].message
        assertEquals(
            listOf(ChatRole.USER to EXPLAIN_START, ChatRole.ASSISTANT to "解释一", ChatRole.USER to chip),
            sent.map { it.role to it.text },
        )
        rule.onNode(hasText(chip) and hasAnyAncestor(hasTestTag(ReaderTags.SENTENCE_SHEET))).assertExists()
        // The hidden first turn is not shown as a bubble.
        assertTrue(rule.onAllNodes(hasText(EXPLAIN_START)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun typedFollowUpIsSent() {
        replyByTurn()
        open()
        explain()
        waitForText("解释一")
        rule.onNodeWithTag(ReaderTags.EXPLAIN_INPUT).performTextInput("为什么不用居然？")
        rule.onNodeWithTag(ReaderTags.EXPLAIN_SEND).performClick()
        waitForText("回答1")
        assertEquals("为什么不用居然？", sent.last().text)
    }

    /**
     * Like the real gateway, partials arrive on a background thread; this one pauses after the first until
     * [release]. With [onlyFirstPartial], the rest of the text arrives only with the result (as when the last
     * chunk and the end of the stream land together).
     */
    private fun pausingGraph(release: CountDownLatch, onlyFirstPartial: Boolean = false): AppGraph = object : AppGraph by fake {
        override val ai = object : AiGateway {
            override suspend fun status(config: AiConfig?) = fake.ai.status(config)
            override suspend fun complete(system: String, messages: List<ChatMessage>, onText: ((String) -> Unit)?) =
                withContext(Dispatchers.IO) {
                    var first = true
                    fake.ai.complete(system, messages) { partial ->
                        if (first || !onlyFirstPartial) onText?.invoke(partial)
                        if (first) {
                            first = false
                            release.await(10, TimeUnit.SECONDS)
                        }
                    }
                }
        }
    }

    @Test fun streamedPartialTextIsShownBeforeTheReplyEnds() {
        fake.aiReply = { _, _ -> Result.success("第一部分。第二部分。") }
        fake.aiStreamChunks = 2
        val release = CountDownLatch(1)
        open(pausingGraph(release))
        explain()
        rule.waitForTag(ReaderTags.EXPLAIN_STREAMING)
        rule.onNodeWithText("第一部分。").assertExists()
        assertTrue(rule.onAllNodes(hasText("第二部分", substring = true)).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithTag(ReaderTags.EXPLAIN_REPLY).fetchSemanticsNodes().isEmpty())
        release.countDown()
        rule.waitForTag(ReaderTags.EXPLAIN_REPLY)
        rule.onNodeWithText("第一部分。第二部分。").assertExists()
        assertTrue(rule.onAllNodesWithTag(ReaderTags.EXPLAIN_STREAMING).fetchSemanticsNodes().isEmpty())
    }

    @Test fun longReplyKeepsTheNewestTextInView() {
        fake.aiReply = { _, _ -> Result.success((1..60).joinToString("\n") { "第${it}行解释。" }) }
        fake.aiStreamChunks = 2
        val release = CountDownLatch(1)
        open(pausingGraph(release, onlyFirstPartial = true))
        explain()
        rule.waitForTag(ReaderTags.EXPLAIN_STREAMING)
        rule.waitForIdle()
        assertEndsAboveChips(ReaderTags.EXPLAIN_STREAMING)
        release.countDown()
        rule.waitForTag(ReaderTags.EXPLAIN_REPLY)
        rule.waitForIdle()
        assertEndsAboveChips(ReaderTags.EXPLAIN_REPLY) // the last chunk, settled with the result, is followed too
    }

    /** The text tagged [tag] is scrolled so that its end sits just above the follow-up chips. */
    private fun assertEndsAboveChips(tag: String) {
        // Not boundsInRoot: that is clipped to the visible part of the scrolling sheet.
        val text = rule.onNodeWithTag(tag).fetchSemanticsNode()
        val textBottom = text.positionInRoot.y + text.size.height
        val chipsTop = rule.onNodeWithTag(ReaderTags.explainChip(0)).fetchSemanticsNode().boundsInRoot.top
        val gap = with(rule.density) { (chipsTop - textBottom).toDp() }
        assertTrue("gap $gap", gap >= 0.dp && gap < 48.dp)
    }

    @Test fun promptListsNewAndLearningWordsAndNamesButNotKnownWords() {
        replyByTurn()
        fake.wordStatus.value = mapOf("我们" to WordStatus.KNOWN, "今天" to WordStatus.KNOWN, "竟然" to WordStatus.LEARNING)
        open()
        explain()
        waitForText("解释一")
        fun line(label: String) = system.lines().single { it.startsWith(label) }
        val new = line("New words")
        assertTrue(new, new.contains("没想到") && new.contains("在"))
        for (w in listOf("我们", "今天", "竟然", "越之恒", "这")) assertFalse("$w in: $new", new.contains(w))
        assertTrue(line("Learning words").endsWith(": 竟然"))
        assertTrue(line("Names in this sentence").endsWith(": 越之恒"))
        assertTrue(system.contains(sentence))
    }

    @Test fun askAiFromWordSheetAsksAboutTheWord() {
        replyByTurn()
        open()
        rule.touchWord(0, "竟然")
        rule.waitForTag(ReaderTags.WORD_ASK_AI)
        rule.onNodeWithTag(ReaderTags.WORD_ASK_AI).performClick()
        waitForText("解释一")
        assertEquals(listOf(askAboutWord("竟然")), sent.map { it.text })
        assertTrue(rule.onAllNodesWithTag(ReaderTags.EXPLAIN).fetchSemanticsNodes().isEmpty())
        rule.onNode(hasText(askAboutWord("竟然")) and hasAnyAncestor(hasTestTag(ReaderTags.SENTENCE_SHEET))).assertExists()
        assertTrue(system.contains(sentence))
    }

    private val paragraph = sentence + "真的！"
    private val words = listOf("我们", "今天", "没想到", "越之恒", "竟然", "在", "这里")
    private val chats get() = ExplainCache(File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "explain"))

    private fun saved(question: String?, word: String?, reply: String) = chats.put(
        SentenceSelection(sentence, paragraph, words, question, word),
        listOf(ChatMessage(ChatRole.USER, question ?: EXPLAIN_START), ChatMessage(ChatRole.ASSISTANT, reply)),
    )

    @Test fun pastChatsAreListedForTheWordAndReopenWithoutTheAi() {
        replyByTurn()
        saved(null, null, "整句旧解释")
        saved(askAboutWord("竟然"), "竟然", "竟然旧回答")
        open()
        rule.touchWord(0, "竟然")
        rule.waitForTag(ReaderTags.PAST_CHATS)
        // The chat about this word in this sentence is the Ask AI button; the sentence explanation is listed.
        rule.onNodeWithText("Open past chat 查看记录").assertExists()
        rule.onNodeWithTag(ReaderTags.pastChat(0)).performClick()
        waitForText("整句旧解释")
        // The sentence's other chat is offered, and opens in place (once the word sheet has gone).
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ReaderTags.pastChat(0)).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithTag(ReaderTags.pastChat(0)).performClick()
        waitForText("竟然旧回答")
        assertTrue(sent.isEmpty())
    }

    @Test fun onlyTheThreeLatestPastChatsAreListed() {
        replyByTurn()
        // Five other sentences with 竟然, explained one after another (file times 1 s apart, newest last).
        val dir = chats
        (1..5).forEach { i ->
            val other = "第${i}句竟然如此。"
            dir.put(SentenceSelection(other, other, listOf("竟然")), listOf(ChatMessage(ChatRole.USER, EXPLAIN_START), ChatMessage(ChatRole.ASSISTANT, "解释$i")))
            File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "explain").listFiles()!!
                .single { f -> f.readText().contains(other) }.setLastModified(1_000_000L * i)
        }
        open()
        rule.touchWord(0, "竟然")
        rule.waitForTag(ReaderTags.PAST_CHATS)
        assertEquals(3, (0..4).count { rule.onAllNodesWithTag(ReaderTags.pastChat(it)).fetchSemanticsNodes().isNotEmpty() })
        rule.onNode(hasText("第5句", substring = true) and hasAnyAncestor(hasTestTag(ReaderTags.PAST_CHATS))).assertExists()
        assertTrue(rule.onAllNodes(hasText("第2句", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun longPressMarksTheSentenceInTheMargin() {
        open()
        rule.touchWord(0, "竟然", long = true)
        rule.waitForTag(ReaderTags.EXPLAIN)
        rule.waitUntil(5_000) {
            rule.onNodeWithTag(ReaderTags.paragraph(0)).fetchSemanticsNode().config.getOrNull(AskMarkKey) == "0-${sentence.length}"
        }
    }
}
