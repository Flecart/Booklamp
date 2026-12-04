package dev.flecart.reading.feature.tutor

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.TutorRepository
import dev.flecart.reading.data.repo.Card
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.ProbeResult
import dev.flecart.reading.model.SrsState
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
class ChapterTalkScreenTest {
    @get:Rule val rule = createComposeRule()

    private class Calls {
        val systems = mutableListOf<String>()
        val messages = mutableListOf<List<ChatMessage>>()
        val count get() = messages.size
    }

    private fun graph(hint: NetworkHint = NetworkHint.OK, reply: (List<ChatMessage>) -> Result<String>): Pair<FakeAppGraph, Calls> {
        val calls = Calls()
        val g = FakeAppGraph().apply {
            aiStatus = AiStatus(hint, vpnActive = hint != NetworkHint.VPN_OFF, probe = if (hint == NetworkHint.OK) ProbeResult.Ok else null)
            aiReply = { system, msgs -> calls.systems += system; calls.messages += msgs; reply(msgs) }
            cardList.value = listOf(Card(1, "竟然", CardType.AUDIO, null, null, null, SrsState(dueMillis = 0)))
        }
        return g to calls
    }

    private var backs = 0

    private fun launch(g: FakeAppGraph, provided: AppGraph = g) {
        val bookId = g.seedBook("仙侠", listOf(ParsedChapter(0, "第1章 酒楼", listOf("她坐在酒楼大堂。", "没想到他竟然来了。"))))
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides provided) { ChapterTalkScreen(bookId, 0, onBack = { backs++ }) }
            }
        }
    }

    private fun waitForCount(tag: String, n: Int) =
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size >= n }

    @Test
    fun vpnOff_showsBanner_andNeverCallsModel() {
        val (g, calls) = graph(NetworkHint.VPN_OFF) { Result.success("你好") }
        launch(g)
        waitForCount("ai_banner", 1)
        rule.onNodeWithTag("ai_banner").assertIsDisplayed()
        rule.waitForIdle()
        assertEquals(0, calls.count)
        assertTrue(rule.onAllNodesWithTag(TalkTags.TUTOR).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun firstTutorMessage_isRequestedAutomatically_withHiddenStartTurn() {
        val (g, calls) = graph { Result.success("你好！她坐在哪里？") }
        launch(g)
        waitForCount(TalkTags.TUTOR, 1)
        rule.onNodeWithTag(TalkTags.TUTOR).assertTextContains("她坐在哪里？", substring = true)
        assertEquals(1, calls.count)
        assertEquals(listOf(ChatMessage(ChatRole.USER, "开始吧")), calls.messages[0])
        // The system prompt carries the chapter, the due words and the skill map.
        val sys = calls.systems[0]
        assertTrue(sys.contains("第1章 酒楼"))
        assertTrue(sys.contains("她坐在酒楼大堂。"))
        assertTrue(sys.contains("竟然"))
        assertTrue(sys.contains("\"ba_bei\""))
        // The start turn is never shown; the empty skill map was seeded with the default.
        assertTrue(rule.onAllNodesWithTag(TalkTags.LEARNER).fetchSemanticsNodes().isEmpty())
        assertEquals(8, g.skill.skills.size)
        rule.onNodeWithTag("ai_banner").assertDoesNotExist()
    }

    @Test
    fun sendingAMessage_addsLearnerAndTutorBubbles() {
        var n = 0
        val (g, calls) = graph { n++; Result.success("回答$n") }
        launch(g)
        waitForCount(TalkTags.TUTOR, 1)
        rule.onNodeWithTag(TalkTags.INPUT).performTextInput("她坐在酒楼大堂。")
        rule.onNodeWithTag(TalkTags.SEND).performClick()
        waitForCount(TalkTags.TUTOR, 2)
        rule.onNodeWithTag(TalkTags.LEARNER).assertTextContains("她坐在酒楼大堂。")
        assertEquals(2, calls.count)
        val last = calls.messages[1]
        assertEquals(ChatMessage(ChatRole.USER, "她坐在酒楼大堂。"), last.last())
        assertEquals(listOf(ChatRole.USER, ChatRole.ASSISTANT, ChatRole.USER), last.map { it.role })
        rule.onAllNodes(hasText("回答2")).fetchSemanticsNodes().let { assertEquals(1, it.size) }
    }

    @Test
    fun skillUpdates_updateMap_andJsonIsHidden() {
        val reply = "很好！你用了把字句。下一个问题：他为什么来？\n\n```json\n" +
            "{\"skill_updates\":[{\"id\":\"ba_bei\",\"level\":2,\"evidence\":\"把 used\"},{\"id\":\"nope\",\"level\":5,\"evidence\":\"x\"}]}\n```"
        val (g, _) = graph { Result.success(reply) }
        launch(g)
        waitForCount(TalkTags.TUTOR, 1)
        rule.onNodeWithTag(TalkTags.TUTOR).assertTextContains("他为什么来？", substring = true)
        assertTrue(rule.onAllNodes(hasText("skill_updates", substring = true)).fetchSemanticsNodes().isEmpty())
        rule.waitUntil(5_000) { g.skill.skills.firstOrNull { it.id == "ba_bei" }?.level == 2 }
        assertFalse(g.skill.skills.any { it.id == "nope" })
        rule.onNodeWithTag(TalkTags.SKILL_CHANGE).assertTextContains("Skill up: 把 / 被 → 2")

        rule.onNodeWithTag(TalkTags.SKILLS).performClick()
        waitForCount(TalkTags.SKILL_SHEET, 1)
        rule.onNodeWithTag(TalkTags.skill("ba_bei"), useUnmergedTree = true).assertIsDisplayed()
        rule.onAllNodes(hasText("2/5")).fetchSemanticsNodes().let { assertEquals(1, it.size) }
    }

    @Test
    fun commandChip_sendsItsText() {
        val (g, calls) = graph { Result.success("好的。") }
        launch(g)
        waitForCount(TalkTags.TUTOR, 1)
        rule.onNodeWithTag(TalkTags.chip(1)).performClick()
        waitForCount(TalkTags.TUTOR, 2)
        assertEquals("harder / 难一点", calls.messages[1].last().text)
        rule.onNodeWithTag(TalkTags.LEARNER).assertTextContains("harder / 难一点")
    }

    @Test
    fun error_showsRetry_andRetrySucceeds() {
        var fail = true
        val (g, calls) = graph { if (fail) Result.failure(RuntimeException("timeout")) else Result.success("现在好了。") }
        launch(g)
        waitForCount(TalkTags.ERROR, 1)
        rule.onNodeWithTag(TalkTags.ERROR).assertIsDisplayed()
        assertTrue(rule.onAllNodesWithTag(TalkTags.TUTOR).fetchSemanticsNodes().isEmpty())
        fail = false
        rule.onNodeWithTag(TalkTags.RETRY).performClick()
        waitForCount(TalkTags.TUTOR, 1)
        rule.onNodeWithTag(TalkTags.TUTOR).assertTextContains("现在好了。")
        rule.onNodeWithTag(TalkTags.ERROR).assertDoesNotExist()
        assertEquals(2, calls.count)
        assertEquals(calls.messages[0], calls.messages[1])
    }

    private data class Saved(val mode: String, val bookId: Long?, val chapter: Int?, val transcript: List<ChatMessage>)

    @Test
    fun back_savesSession_andCallsOnBack() {
        val (g, _) = graph { Result.success("你好") }
        val saved = mutableListOf<Saved>()
        val recording = object : AppGraph by g {
            override val tutor = object : TutorRepository by g.tutor {
                override suspend fun saveSession(mode: String, bookId: Long?, chapterIndex: Int?, transcript: List<ChatMessage>): Long {
                    saved += Saved(mode, bookId, chapterIndex, transcript)
                    return 1L
                }
            }
        }
        launch(g, recording)
        waitForCount(TalkTags.TUTOR, 1)
        rule.onNodeWithTag(TalkTags.BACK).performClick()
        rule.waitUntil(5_000) { saved.isNotEmpty() }
        assertEquals(1, backs)
        assertEquals(1, saved.size)
        val s = saved[0]
        assertEquals("CHAPTER_TALK", s.mode)
        assertEquals(1L, s.bookId)
        assertEquals(0, s.chapter)
        assertEquals(listOf(ChatMessage(ChatRole.USER, "开始吧"), ChatMessage(ChatRole.ASSISTANT, "你好")), s.transcript)
    }
}
