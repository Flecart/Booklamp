package dev.flecart.reading.feature.tutor

import dev.flecart.reading.ai.TutorProtocol
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.SkillMap

/** Pure helpers for placement and chapter talk (no Android types, unit-tested on the JVM). */
internal object Placement {
    const val LEVELS = 6
    const val PER_LEVEL = 10

    /** Score of one tested level: [known] "认识" answers out of [asked] words shown. */
    data class LevelScore(val level: Int, val known: Int, val asked: Int) {
        /** >= 85 % (9/10), integer maths. An untested level (asked = 0) is never known. */
        val isKnown get() = asked > 0 && known * 100 >= asked * 85
        val isWeak get() = asked > 0 && known * 2 < asked
        val fraction get() = if (asked == 0) 0f else known.toFloat() / asked
    }

    /** Highest L such that all levels 1..L are known (0 if level 1 is not). */
    fun appliedLevel(scores: List<LevelScore>): Int {
        val byLevel = scores.associateBy { it.level }
        var l = 0
        while (l < LEVELS && byLevel[l + 1]?.isKnown == true) l++
        return l
    }

    /** Adaptive early stop: the last two scored levels are both below 50 %. */
    fun shouldStop(scores: List<LevelScore>): Boolean =
        scores.size >= 2 && scores.takeLast(2).all { it.isWeak }

    /**
     * Approximate size of the HSK 3.0 word lists (cumulative, levels 1..L): 500, 772, 973, 1000, 1071, 1140.
     * The repository has no "count by level" call, so the result screen shows this estimate before Apply and the
     * real number returned by markHskLevelsKnown afterwards.
     */
    private val cumulative = intArrayOf(0, 500, 1272, 2245, 3245, 4316, 5456)
    fun approxWords(level: Int): Int = cumulative[level.coerceIn(0, LEVELS)]
}

internal object ChapterTalkLogic {
    const val EXCERPT_CHARS = 1500
    const val HISTORY = 20
    const val START = "开始吧"

    /** First ~[max] chars of the chapter, cut at a paragraph boundary (hard cut if the first paragraph is longer). */
    fun excerpt(chapter: ParsedChapter, max: Int = EXCERPT_CHARS): String {
        val sb = StringBuilder()
        for (p in chapter.paragraphs) {
            val extra = if (sb.isEmpty()) p.length else p.length + 1
            if (sb.length + extra > max) break
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(p)
        }
        if (sb.isEmpty()) chapter.paragraphs.firstOrNull()?.let { sb.append(it.take(max)) }
        return sb.toString()
    }

    /** {"skills":[{"id":..,"label":..,"level":..,"evidence":..}]} as documented in prompts/chapter_talk.md. */
    fun skillMapJson(map: SkillMap): String = map.skills.joinToString(",", prefix = "{\"skills\":[", postfix = "]}") {
        "{\"id\":${jsonString(it.id)},\"label\":${jsonString(it.label)},\"level\":${it.level},\"evidence\":${it.evidence}}"
    }

    private fun jsonString(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    /** A level change actually applied to the map (for the "Skill up" chip). */
    data class Change(val id: String, val label: String, val from: Int, val to: Int) {
        val text get() = "Skill ${if (to >= from) "up" else "down"}: $label → $to"
    }

    /** Applies updates: unknown ids are ignored, levels clamped 0..5, evidence count incremented per changed skill. */
    fun applyUpdates(map: SkillMap, updates: List<TutorProtocol.SkillUpdate>): Pair<SkillMap, List<Change>> {
        val changes = mutableListOf<Change>()
        var skills = map.skills
        for (u in updates) {
            val i = skills.indexOfFirst { it.id == u.id }
            if (i < 0) continue
            val old = skills[i]
            val lvl = u.level.coerceIn(0, 5)
            if (lvl == old.level) continue
            skills = skills.toMutableList().also { it[i] = old.copy(level = lvl, evidence = old.evidence + 1) }
            val from = changes.firstOrNull { it.id == u.id }?.from ?: old.level
            changes.removeAll { it.id == u.id }
            changes += Change(u.id, old.label, from, lvl)
        }
        return SkillMap(skills) to changes.filter { it.from != it.to }
    }

    /**
     * The last ~[max] messages, starting with a USER turn and with roles alternating
     * (consecutive same-role messages are merged), as the Messages API expects.
     */
    fun window(transcript: List<ChatMessage>, max: Int = HISTORY): List<ChatMessage> {
        val merged = mutableListOf<ChatMessage>()
        for (m in transcript) {
            val last = merged.lastOrNull()
            if (last != null && last.role == m.role) merged[merged.lastIndex] = ChatMessage(m.role, last.text + "\n\n" + m.text)
            else merged += m
        }
        var w = merged.takeLast(max)
        while (w.isNotEmpty() && w.first().role != ChatRole.USER) w = w.drop(1)
        return w
    }
}
