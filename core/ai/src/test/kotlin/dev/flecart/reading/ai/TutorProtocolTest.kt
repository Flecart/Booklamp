package dev.flecart.reading.ai

import dev.flecart.reading.model.Rating
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TutorProtocolTest {
    private val fence = "```"

    @Test fun plainReplyUnchanged() {
        val p = TutorProtocol.parse("对。他为什么要离开？\n")
        assertEquals("对。他为什么要离开？", p.visibleText)
        assertTrue(p.skillUpdates.isEmpty())
        assertNull(p.useIt)
    }

    @Test fun extractsSkillUpdates() {
        val reply = """
            没错，你用了"过"。下一个问题：林动为什么生气？

            ${fence}json
            {"skill_updates":[{"id":"aspect","level":3,"evidence":"用了过"},{"id":"ba_bei","level":"2","evidence":"把字句"}]}
            $fence
        """.trimIndent()
        val p = TutorProtocol.parse(reply)
        assertEquals("没错，你用了\"过\"。下一个问题：林动为什么生气？", p.visibleText)
        assertEquals(
            listOf(TutorProtocol.SkillUpdate("aspect", 3, "用了过"), TutorProtocol.SkillUpdate("ba_bei", 2, "把字句")),
            p.skillUpdates,
        )
    }

    @Test fun extractsRatingWithoutLanguageTag() {
        val reply = "好，这个句子很自然。\n$fence\n{\"rating\":\"hard\",\"final_sentence\":\"我恐怕今天不能去了。\"}\n$fence  \n"
        val p = TutorProtocol.parse(reply)
        assertEquals("好，这个句子很自然。", p.visibleText)
        assertEquals(TutorProtocol.UseItResult(Rating.HARD, "我恐怕今天不能去了。"), p.useIt)
    }

    @Test fun multipleTrailingBlocks() {
        val reply = "结束。\n${fence}json\n{\"skill_updates\":[{\"id\":\"vocab\",\"level\":9,\"evidence\":\"e\"}]}\n$fence\n" +
            "${fence}json\n{\"rating\":\"EASY\",\"final_sentence\":\"s\"}\n$fence"
        val p = TutorProtocol.parse(reply)
        assertEquals("结束。", p.visibleText)
        assertEquals(listOf(TutorProtocol.SkillUpdate("vocab", 5, "e")), p.skillUpdates)
        assertEquals(Rating.EASY, p.useIt!!.rating)
    }

    @Test fun midMessageJsonIsIgnored() {
        val reply = "例子：\n${fence}json\n{\"rating\":\"GOOD\",\"final_sentence\":\"x\"}\n$fence\n你觉得呢？"
        val p = TutorProtocol.parse(reply)
        assertEquals(reply, p.visibleText)
        assertNull(p.useIt)
    }

    @Test fun malformedOrUnknownBlocksStayVisible() {
        val bad = "看这里\n${fence}json\n{not json}\n$fence"
        assertEquals(bad, TutorProtocol.parse(bad).visibleText)
        val other = "代码\n${fence}json\n{\"foo\":1}\n$fence"
        assertEquals(other, TutorProtocol.parse(other).visibleText)
        val badRating = "x\n${fence}json\n{\"rating\":\"PERFECT\"}\n$fence"
        assertNull(TutorProtocol.parse(badRating).useIt)
        val text = "x\n${fence}text\n{\"rating\":\"GOOD\"}\n$fence"
        assertEquals(text, TutorProtocol.parse(text).visibleText)
    }

    @Test fun defaultSkillIdsAreListedInTutorCore() {
        val core = Prompts.load(TutorProtocol.TUTOR_CORE)
        assertEquals(8, TutorProtocol.DEFAULT_SKILL_MAP.skills.size)
        TutorProtocol.DEFAULT_SKILL_MAP.skills.forEach { assertTrue(it.id, core.contains("[${it.id}]")) }
    }

    @Test fun systemPromptHelpersRenderAllTemplates() {
        val chapter = TutorProtocol.chapterTalkSystem("4", "第一章 少年", "林动站在山上。", "恐怕 (kǒngpà)", "{\"skills\":[]}")
        assertTrue(chapter.contains("HSK 4"))
        assertTrue(chapter.contains("第一章 少年"))
        assertTrue(chapter.contains("林动站在山上。"))
        assertTrue(chapter.contains("skill_updates"))
        val useIt = TutorProtocol.useItSystem("4", "恐怕", "kǒngpà", "I'm afraid that")
        assertTrue(useIt.contains("恐怕 (kǒngpà): I'm afraid that"))
        val explain = TutorProtocol.explainSentenceSystem("他忽然笑了。", "")
        assertTrue(explain.contains("他忽然笑了。"))
        assertTrue(explain.contains("HSK 4"))
        for (p in listOf(chapter, useIt, explain)) {
            assertTrue(!p.contains("{{") && !p.contains("<!--"))
        }
    }

    @Test fun explainChatSystemListsTheLearnersWords() {
        val p = TutorProtocol.explainChatSystem(
            sentence = "越之恒竟然不远万里来了。",
            context = "前文。",
            newWords = listOf("竟然", "不远万里"),
            learningWords = listOf("来"),
            names = listOf("越之恒"),
            level = "5",
        )
        fun line(label: String) = p.lines().single { it.startsWith(label) }
        assertTrue(line("New words").endsWith(": 竟然、不远万里"))
        assertTrue(line("Learning words").endsWith(": 来"))
        assertTrue(line("Names in this sentence").endsWith(": 越之恒"))
        assertTrue(p.contains("HSK 5"))
        assertTrue(p.contains("前文。"))
        assertTrue(p.contains("全部解释"))
        val none = TutorProtocol.explainChatSystem("好。", "", emptyList(), emptyList(), emptyList())
        assertTrue(none.lines().single { it.startsWith("Names in this sentence") }.endsWith(": (none)"))
    }

    @Test fun streamingTextHidesProtocolFence() {
        assertEquals("你说得对。", TutorProtocol.streamingText("你说得对。\n\n```json\n{\"skill_up"))
        assertEquals("你说得对。", TutorProtocol.streamingText("你说得对。\n\n``"))
        assertEquals("普通文字", TutorProtocol.streamingText("普通文字"))
    }
}
