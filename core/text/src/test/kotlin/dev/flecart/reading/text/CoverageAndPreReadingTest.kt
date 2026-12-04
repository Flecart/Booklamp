package dev.flecart.reading.text

import dev.flecart.reading.model.Token
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverageAndPreReadingTest {
    private fun w(s: String) = Token(s, 0, s.length, isWord = true)
    private fun p(s: String) = Token(s, 0, s.length, isWord = false)

    @Test fun coverageCountsOnlyWords() {
        val tokens = listOf(w("我们"), p("，"), w("去"), w("北京"), p("2024"), w("大学"))
        assertEquals(0.5, Coverage.known(tokens) { it == "我们" || it == "去" }, 1e-9)
        assertEquals(1.0, Coverage.known(emptyList()) { false }, 0.0)
        assertEquals(1.0, Coverage.known(listOf(p("。"))) { false }, 0.0)
        assertEquals(0.0, Coverage.known(listOf(w("好"))) { false }, 0.0)
    }

    @Test fun preReadingRanksByCountTimesFrequency() {
        val lex = MapLexicon(mapOf("时候" to 100, "隆冬" to 40000, "极刑" to 45000, "酒楼" to 12000, "我们" to 50, "罕见词" to null))
        val tokens = listOf("我们", "隆冬", "时候", "隆冬", "酒楼", "极刑", "湛", "湛", "湛", "罕见词", "隆冬").map(::w) + p("。")
        val ranked = PreReading.rank(tokens, { it == "我们" }, lex, limit = 10)
        // 隆冬 appears 3x; 时候 is far more common; 湛 is not in the lexicon; 我们 is known.
        assertEquals(listOf("隆冬", "时候", "酒楼", "极刑", "罕见词"), ranked)
        assertEquals(listOf("隆冬", "时候"), PreReading.rank(tokens, { it == "我们" }, lex, limit = 2))
        assertTrue(PreReading.rank(tokens, { false }, lex, limit = 0).isEmpty())
    }

    @Test fun weightIsMonotone() {
        assertTrue(PreReading.weight(1) > PreReading.weight(100))
        assertTrue(PreReading.weight(100) > PreReading.weight(100_000))
        assertTrue(PreReading.weight(null) < PreReading.weight(1_000_000))
    }
}
