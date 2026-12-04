package dev.flecart.reading.text

import dev.flecart.reading.model.Token
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SegmenterTest {
    private val lex = MapLexicon(
        mapOf("我们" to 50, "今天" to 120, "去" to 30, "北京" to 400, "大学" to 300, "北京大学" to 9000, "大学生" to 2000),
    )
    private val seg = Segmenter(lex)

    private fun words(text: String) = seg.segment(text).map { it.text }

    private fun assertTiles(text: String, tokens: List<Token>) {
        assertEquals(text, tokens.joinToString("") { it.text })
        var pos = 0
        for (t in tokens) {
            assertEquals("start of $t", pos, t.start)
            assertTrue("non-empty $t", t.end > t.start)
            assertEquals(text.substring(t.start, t.end), t.text)
            pos = t.end
        }
        assertEquals(text.length, pos)
    }

    @Test fun prefersFewestTokens() {
        assertEquals(listOf("我们", "今天", "去", "北京大学"), words("我们今天去北京大学"))
        assertTrue(seg.segment("我们今天去北京大学").all { it.isWord })
    }

    @Test fun tieBreaksOnFrequencyRank() {
        // 北京|大学生 vs 北京大学|生: both 2 tokens; 400+2000 beats 9000 + unknown-char penalty.
        assertEquals(listOf("北京", "大学生"), words("北京大学生"))
        // 研究|生命 (10+20) beats 研究生|命 (500+900): equal token counts, lower summed rank wins.
        val l2 = Segmenter(MapLexicon(mapOf("研究" to 10, "研究生" to 500, "生命" to 20, "命" to 900)))
        assertEquals(listOf("研究", "生命"), l2.segment("研究生命").map { it.text })
        // Unranked lexicon words lose to ranked ones but beat unknown single characters.
        val l3 = Segmenter(MapLexicon(mapOf("甲乙" to null, "乙丙" to 7)))
        assertEquals(listOf("甲", "乙丙"), l3.segment("甲乙丙").map { it.text })
    }

    @Test fun unknownCharactersFallBackToSingles() {
        val tokens = seg.segment("湛云葳去北京")
        assertEquals(listOf("湛", "云", "葳", "去", "北京"), tokens.map { it.text })
        assertTrue(tokens.all { it.isWord })
    }

    @Test fun mixedLatinDigitsPunctuation() {
        val text = "我们2024年去Beijing, 北京大学！OK…… v2.0"
        val tokens = seg.segment(text)
        assertTiles(text, tokens)
        assertEquals(
            listOf("我们", "2024", "年", "去", "Beijing", ",", " ", "北京大学", "！", "OK", "……", " ", "v2", ".", "0"),
            tokens.map { it.text },
        )
        val byText = tokens.associateBy { it.text }
        assertFalse(byText.getValue("2024").isWord)
        assertFalse(byText.getValue("Beijing").isWord)
        assertFalse(byText.getValue("！").isWord)
        assertFalse(byText.getValue("……").isWord)
        assertFalse(byText.getValue(" ").isWord)
        assertTrue(byText.getValue("年").isWord)
        assertTrue(byText.getValue("北京大学").isWord)
    }

    @Test fun fullWidthAndIdeographicSpace() {
        val text = "　　我们ＡＢＣ１２３，“去”"
        val tokens = seg.segment(text)
        assertTiles(text, tokens)
        assertEquals(listOf("　　", "我们", "ＡＢＣ１２３", "，", "“", "去", "”"), tokens.map { it.text })
    }

    @Test fun surrogatePairsAreNotSplit() {
        val extB = String(Character.toChars(0x20BB7)) // 𠮷
        val text = "去${extB}北京$extB"
        val tokens = seg.segment(text)
        assertTiles(text, tokens)
        assertEquals(listOf("去", extB, "北京", extB), tokens.map { it.text })
        assertTrue(tokens.all { it.isWord })
        val withExtB = Segmenter(MapLexicon(mapOf("${extB}野" to 5)))
        assertEquals(listOf("${extB}野", "去"), withExtB.segment("${extB}野去").map { it.text })
    }

    @Test fun compatibilityIdeographsAndExtAAreCjk() {
        val text = "豈㐀a"
        val tokens = seg.segment(text)
        assertEquals(listOf("豈", "㐀", "a"), tokens.map { it.text })
        assertEquals(listOf(true, true, false), tokens.map { it.isWord })
    }

    @Test fun emptyInput() {
        assertTrue(seg.segment("").isEmpty())
    }

    @Test fun lonelySurrogateDoesNotCrash() {
        val text = "我们\uD842去"
        assertTiles(text, seg.segment(text))
    }

    @Test fun tilingPropertyOnRandomStrings() {
        val alphabet = ("我们今天去北京大学生湛云葳的了。，！？…“”「」 　abcXYZ0129.,-—" +
            String(Character.toChars(0x20BB7)) + "豈㐀").let { s ->
            val cps = ArrayList<String>()
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i); cps += String(Character.toChars(cp)); i += Character.charCount(cp)
            }
            cps
        }
        val rnd = Random(42)
        repeat(2000) {
            val text = buildString { repeat(rnd.nextInt(0, 60)) { append(alphabet[rnd.nextInt(alphabet.size)]) } }
            val tokens = seg.segment(text)
            assertTiles(text, tokens)
            for (t in tokens) {
                if (t.isWord) assertTrue("word token must be CJK: '$t'", t.text.codePoints().allMatch { CharKind.isCjk(it) })
            }
        }
    }

    @Test fun longRunsAreFast() {
        val text = "我们今天去北京大学".repeat(5000)
        val t0 = System.nanoTime()
        val tokens = seg.segment(text)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(20000, tokens.size)
        assertTrue("took ${ms}ms", ms < 3000)
    }
}
