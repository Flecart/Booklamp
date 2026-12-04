package dev.flecart.reading.feature.tutor

import dev.flecart.reading.ai.TutorProtocol
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.SkillMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TutorLogicTest {
    private fun s(level: Int, known: Int, asked: Int = 10) = Placement.LevelScore(level, known, asked)

    @Test fun knownThresholdIs85Percent() {
        assertTrue(s(1, 9).isKnown)
        assertFalse(s(1, 8).isKnown)
        assertFalse(s(1, 0, asked = 0).isKnown)
    }

    @Test fun appliedLevelIsHighestContiguousKnown() {
        assertEquals(0, Placement.appliedLevel(emptyList()))
        assertEquals(0, Placement.appliedLevel(listOf(s(1, 8), s(2, 10))))
        assertEquals(2, Placement.appliedLevel(listOf(s(1, 10), s(2, 9), s(3, 5), s(4, 10))))
        assertEquals(6, Placement.appliedLevel((1..6).map { s(it, 10) }))
    }

    @Test fun stopsAfterTwoConsecutiveWeakLevels() {
        assertFalse(Placement.shouldStop(listOf(s(1, 4))))
        assertFalse(Placement.shouldStop(listOf(s(1, 4), s(2, 5))))  // 50 % is not below 50 %
        assertTrue(Placement.shouldStop(listOf(s(1, 10), s(2, 4), s(3, 0))))
        assertFalse(Placement.shouldStop(listOf(s(1, 4), s(2, 9), s(3, 0))))
    }

    @Test fun excerptCutsAtParagraphBoundary() {
        val ch = ParsedChapter(0, "t", listOf("a".repeat(10), "b".repeat(10), "c".repeat(10)))
        assertEquals("a".repeat(10) + "\n" + "b".repeat(10), ChapterTalkLogic.excerpt(ch, max = 25))
        assertEquals("a".repeat(5), ChapterTalkLogic.excerpt(ch, max = 5))
    }

    @Test fun skillMapJsonEscapes() {
        val json = ChapterTalkLogic.skillMapJson(SkillMap(listOf(SkillMap.Skill("x", "say \"hi\"", 2, 1))))
        assertEquals("{\"skills\":[{\"id\":\"x\",\"label\":\"say \\\"hi\\\"\",\"level\":2,\"evidence\":1}]}", json)
    }

    @Test fun applyUpdatesIgnoresUnknownIdsAndClamps() {
        val map = TutorProtocol.DEFAULT_SKILL_MAP
        val (m, changes) = ChapterTalkLogic.applyUpdates(map, listOf(
            TutorProtocol.SkillUpdate("ba_bei", 2, "e"),
            TutorProtocol.SkillUpdate("unknown", 3, "e"),
            TutorProtocol.SkillUpdate("aspect", 9, "e"),
            TutorProtocol.SkillUpdate("vocab", 0, "e"),  // unchanged
        ))
        assertEquals(2, m.skills.first { it.id == "ba_bei" }.level)
        assertEquals(5, m.skills.first { it.id == "aspect" }.level)
        assertEquals(map.skills.size, m.skills.size)
        assertEquals(listOf("ba_bei", "aspect"), changes.map { it.id })
        assertEquals("Skill up: 把 / 被 → 2", changes[0].text)
    }

    @Test fun windowStartsWithUserAndAlternates() {
        val msgs = (0 until 30).map { ChatMessage(if (it % 2 == 0) ChatRole.USER else ChatRole.ASSISTANT, "m$it") }
        val w = ChapterTalkLogic.window(msgs)
        assertTrue(w.size <= 20)
        assertEquals(ChatRole.USER, w.first().role)
        assertEquals("m29", w.last().text)
        val merged = ChapterTalkLogic.window(listOf(ChatMessage(ChatRole.USER, "a"), ChatMessage(ChatRole.USER, "b")))
        assertEquals(listOf(ChatMessage(ChatRole.USER, "a\n\nb")), merged)
    }
}
