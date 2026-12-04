package dev.flecart.reading.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uses core/text/src/test/resources/lexicon_sample.tsv, exported by tools/build_dict.py --export-lexicon-tsv. */
class RealTextTest {
    private val lexicon = MapLexicon.fromTsvResource("lexicon_sample.tsv")
    private val seg = Segmenter(lexicon)

    @Test fun fixtureLoaded() {
        assertTrue(lexicon.contains("自己"))
        assertTrue(lexicon.maxWordLength >= 4)
    }

    @Test fun novelParagraph() {
        val p = "林小雨也没想到自己直到离开前，反复惦念的，竟然是那一家书店。那是二零一四年，一个隆冬。她坐在酒楼大堂，目送朋友离开北京。"
        val tokens = seg.segment(p)
        assertEquals(p, tokens.joinToString("") { it.text })
        val words = tokens.filter { it.isWord }.map { it.text }
        println(tokens.joinToString(" | ") { it.text })
        for (w in listOf("没想到", "自己", "直到", "反复", "竟然", "酒楼")) {
            assertTrue("expected '$w' in $words", w in words)
        }
        // Punctuation is never a word.
        assertTrue(tokens.filter { it.text in setOf("，", "。") }.none { it.isWord })
    }
}
