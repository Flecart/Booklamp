package dev.flecart.reading.feature.review

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.Card
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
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

/** Use-it practice, the load-error state, and surviving activity recreation (rotation). */
@RunWith(AndroidJUnit4::class)
class ReviewSessionFlowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val now = 1_700_000_000_000L
    private val sentence = "她竟然坐在酒楼大堂。"
    private val banner = "ai_banner" // :feature:settings Tags.BANNER

    private fun card(id: Long, word: String, type: CardType, srs: SrsState = SrsState(dueMillis = 0)) =
        Card(id, word, type, sentence, 1L, 0, srs)

    /** A mature production card: not due, stability >= 7 so it is a use-it candidate. */
    private fun mature(id: Long, word: String) =
        card(id, word, CardType.MEANING_TO_WORD, SrsState(dueMillis = now + 30 * 86_400_000L, stability = 10.0))

    /** Sets content on the current activity (also after recreate(), which needs it set again). */
    private fun show(graph: AppGraph) {
        rule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ShudengTheme(dark = false) {
                    CompositionLocalProvider(LocalAppGraph provides graph) {
                        ReviewSession(graph = graph, onDone = {}, clock = { now }, speaker = FakeSpeaker())
                    }
                }
            }
        }
    }

    private fun waitTag(tag: String) = rule.waitUntil(5_000) {
        rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitText(text: String) = rule.waitUntil(5_000) {
        rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openUseIt() {
        waitTag(ReviewTags.USE_IT_OFFER)
        rule.onNodeWithText("Use it in a sentence 造句练习").assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.USE_IT_OFFER).performClick()
    }

    // ---- use it -----------------------------------------------------------------------------------

    @Test fun useIt_socraticLoopThenGradedReplyIsRecorded() {
        val systems = mutableListOf<String>()
        val sent = mutableListOf<List<ChatMessage>>()
        val graph = FakeAppGraph().apply {
            cardList.value = listOf(mature(1, "竟然"))
            aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = null)
            aiReply = { system, messages ->
                systems += system; sent += messages
                if (messages.count { it.role == ChatRole.USER } == 1) Result.success("你的句子里少了一个词。“竟然”后面应该是什么？")
                else Result.success("对了，很自然。\n\n```json\n{\"rating\":\"GOOD\",\"final_sentence\":\"他竟然忘了我的生日。\"}\n```")
            }
        }
        show(graph)
        openUseIt()
        waitTag(UseItTags.INPUT)
        rule.onNodeWithText("jìng rán").assertIsDisplayed()
        rule.onNodeWithText("unexpectedly", substring = true).assertIsDisplayed()

        rule.onNodeWithTag(UseItTags.INPUT).performTextInput("他竟然我的生日。")
        rule.onNodeWithTag(UseItTags.SEND).performClick()
        waitText("后面应该是什么")
        assertTrue(graph.useIts.isEmpty())

        rule.onNodeWithTag(UseItTags.INPUT).performTextInput("他竟然忘了我的生日。")
        rule.onNodeWithTag(UseItTags.SEND).performClick()
        waitTag(UseItTags.RESULT)
        rule.waitUntil(5_000) { graph.useIts.isNotEmpty() }

        assertEquals(listOf("竟然" to Rating.GOOD), graph.useIts)
        // The grade went to the word's production card.
        assertEquals(1, graph.cardList.value.single().srs.reps)
        // System prompt is the use-it prompt for this word; the AI saw the whole conversation.
        assertTrue(systems.all { "竟然" in it && "use it" in it })
        assertEquals(3, sent.last().size)
        assertEquals(ChatRole.ASSISTANT, sent.last()[1].role)
        // The json tail is hidden; the visible feedback is shown.
        rule.onNodeWithText("对了，很自然。").assertIsDisplayed()
        rule.onNodeWithText("final_sentence", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Result: 好 Good").assertIsDisplayed()

        rule.onNodeWithTag(UseItTags.NEXT).performClick()
        waitTag(UseItTags.SUMMARY)
        rule.onNodeWithText("竟然: 好 Good").assertIsDisplayed()
    }

    @Test fun useIt_gradeWithoutProductionCardIsNotReportedAsSaved() {
        // Mature, but no MEANING_TO_WORD card (older card set): recordUseIt is a no-op returning null.
        val graph = FakeAppGraph().apply {
            cardList.value = listOf(
                card(1, "竟然", CardType.WORD_IN_CONTEXT, SrsState(dueMillis = now + 30 * 86_400_000L, stability = 10.0)),
            )
            aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = null)
            aiReply = { _, _ ->
                Result.success("很好。\n\n```json\n{\"rating\":\"GOOD\",\"final_sentence\":\"他竟然忘了我的生日。\"}\n```")
            }
        }
        show(graph)
        openUseIt()
        waitTag(UseItTags.INPUT)
        rule.onNodeWithTag(UseItTags.INPUT).performTextInput("他竟然忘了我的生日。")
        rule.onNodeWithTag(UseItTags.SEND).performClick()
        waitTag(UseItTags.RESULT)
        rule.waitUntil(5_000) { graph.useIts.isNotEmpty() }
        waitText("Result: $NOT_SAVED_NOTE")

        // The repository was asked, but nothing was scheduled.
        assertEquals(listOf("竟然" to Rating.GOOD), graph.useIts)
        assertEquals(0, graph.cardList.value.single().srs.reps)
        rule.onNodeWithText("Result: 好 Good").assertDoesNotExist()

        rule.onNodeWithTag(UseItTags.NEXT).performClick()
        waitTag(UseItTags.SUMMARY)
        rule.onNodeWithText("竟然: $NOT_SAVED_NOTE").assertIsDisplayed()
        rule.onNodeWithText("竟然: 好 Good").assertDoesNotExist()
    }

    @Test fun useIt_showsBannerWhenVpnOff_andSkipAiPracticeGoesBack() {
        var calls = 0
        val graph = FakeAppGraph().apply {
            cardList.value = listOf(mature(1, "竟然"))
            aiStatus = AiStatus(NetworkHint.VPN_OFF, vpnActive = false, probe = null)
            aiReply = { _, _ -> calls++; Result.success("好的。") }
        }
        show(graph)
        openUseIt()
        waitTag(banner)
        rule.onNodeWithTag(banner).assertIsDisplayed()
        rule.onNodeWithTag(UseItTags.INPUT).assertDoesNotExist()
        rule.onNodeWithTag(UseItTags.SKIP_AI).performClick()
        waitTag(ReviewTags.EMPTY)
        rule.onNodeWithTag(ReviewTags.DONE).assertIsDisplayed()
        assertEquals(0, calls)
        assertTrue(graph.useIts.isEmpty())

        // VPN back on: the offer still works and re-checks the connection.
        graph.aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = null)
        rule.onNodeWithTag(ReviewTags.USE_IT_OFFER).performClick()
        waitTag(UseItTags.INPUT)
        rule.onNodeWithTag(banner).assertDoesNotExist()
    }

    @Test fun useIt_skipEachWord() {
        val graph = FakeAppGraph().apply {
            cardList.value = listOf(mature(1, "竟然"), mature(2, "酒楼"))
            aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = null)
        }
        show(graph)
        openUseIt()
        waitTag(UseItTags.INPUT)
        rule.onNodeWithText("1 / 2").assertIsDisplayed()
        rule.onNodeWithTag(UseItTags.SKIP_WORD).performClick()
        waitText("jiǔ lóu")
        rule.onNodeWithText("2 / 2").assertIsDisplayed()
        rule.onNodeWithTag(UseItTags.SKIP_WORD).performClick()
        waitTag(UseItTags.SUMMARY)
        rule.onNodeWithText("竟然: skipped").assertIsDisplayed()
        rule.onNodeWithText("酒楼: skipped").assertIsDisplayed()
        assertTrue(graph.useIts.isEmpty())
        assertEquals(listOf(0, 0), graph.cardList.value.map { it.srs.reps })
    }

    @Test fun useIt_offeredAfterDueCardsAreDone() {
        val graph = FakeAppGraph().apply {
            cardList.value = listOf(card(1, "酒楼", CardType.WORD_IN_CONTEXT), mature(2, "竟然"))
        }
        show(graph)
        waitTag(ReviewTags.REVEAL)
        rule.onNodeWithTag(ReviewTags.USE_IT_OFFER).assertDoesNotExist()
        rule.onNodeWithTag(ReviewTags.REVEAL).performClick()
        rule.onNodeWithTag(ReviewTags.rate(Rating.GOOD)).performClick()
        openUseIt()
        waitTag(UseItTags.PANE)
    }

    // ---- error state ------------------------------------------------------------------------------

    @Test fun loadFailureShowsErrorAndRetryRecovers() {
        val fake = FakeAppGraph().apply { cardList.value = listOf(card(1, "竟然", CardType.WORD_IN_CONTEXT)) }
        val graph = FlakyGraph(fake)
        show(graph)
        waitTag(ReviewTags.ERROR)
        rule.onNodeWithText("Couldn't load reviews", substring = true).assertIsDisplayed()
        rule.onNodeWithText("database is locked").assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.EMPTY).assertDoesNotExist()
        rule.onNodeWithText("All done 今天复习完了").assertDoesNotExist()

        graph.failDueCards = false
        rule.onNodeWithTag(ReviewTags.RETRY).performClick()
        waitTag(ReviewTags.PROMPT)
        rule.onNodeWithText(sentence).assertIsDisplayed()
        assertEquals(2, graph.dueCalls)
    }

    // ---- rotation ---------------------------------------------------------------------------------

    @Test fun recreateKeepsTypedTextAndRequeuedCards() {
        val graph = FakeAppGraph().apply {
            cardList.value = listOf(card(1, "竟然", CardType.WORD_IN_CONTEXT), card(2, "酒楼", CardType.MEANING_TO_WORD))
        }
        show(graph)
        waitTag(ReviewTags.REVEAL)
        rule.onNodeWithTag(ReviewTags.REVEAL).performClick()
        rule.onNodeWithTag(ReviewTags.rate(Rating.AGAIN)).performClick() // 竟然 comes back later this session
        waitText("Which word is this?")
        rule.onNodeWithText("2 left").assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.INPUT).performTextInput("酒")

        rule.activityRule.scenario.recreate()
        show(graph)

        waitTag(ReviewTags.INPUT)
        rule.onNodeWithText("2 left").assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.INPUT).assert(hasText("酒"))
        assertEquals(listOf(1, 0), graph.cardList.value.map { it.srs.reps }) // nothing re-reviewed or lost
        rule.onNodeWithTag(ReviewTags.CHECK).performClick()
        rule.onNodeWithText("✗ You wrote: 酒").assertIsDisplayed()
        rule.onNodeWithTag(ReviewTags.rate(Rating.GOOD)).performClick()
        // The re-queued card is still in the session.
        waitText("1 left")
        rule.onNodeWithText(sentence).assertIsDisplayed()
    }

    @Test fun recreateKeepsUseItConversationAndDraft() {
        val graph = FakeAppGraph().apply {
            cardList.value = listOf(mature(1, "竟然"))
            aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = null)
            aiReply = { _, _ -> Result.success("“竟然”表示什么语气？") }
        }
        show(graph)
        openUseIt()
        waitTag(UseItTags.INPUT)
        rule.onNodeWithTag(UseItTags.INPUT).performTextInput("我竟然很高兴。")
        rule.onNodeWithTag(UseItTags.SEND).performClick()
        waitText("表示什么语气")
        rule.onNodeWithTag(UseItTags.INPUT).performTextInput("惊讶")

        rule.activityRule.scenario.recreate()
        show(graph)

        waitTag(UseItTags.INPUT)
        rule.onNodeWithText("我竟然很高兴。").assertIsDisplayed()
        rule.onNodeWithText("“竟然”表示什么语气？").assertIsDisplayed()
        rule.onNodeWithTag(UseItTags.INPUT).assert(hasText("惊讶"))
    }
}
