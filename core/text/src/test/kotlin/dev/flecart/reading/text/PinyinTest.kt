package dev.flecart.reading.text

import org.junit.Assert.assertEquals
import org.junit.Test

/** Same cases as tools/test_build_dict.py PinyinTest: the two implementations must agree. */
class PinyinTest {
    private fun check(numbered: String, marked: String) = assertEquals(numbered, marked, Pinyin.numberedToMarked(numbered))

    @Test fun basic() {
        check("ni3 hao3", "nǐ hǎo")
        check("wo3 men5", "wǒ men")
        check("zhong1 guo2", "zhōng guó")
    }

    @Test fun placementRules() {
        check("hao3", "hǎo")
        check("xie4", "xiè")
        check("dou1", "dōu")
        check("gui4", "guì")
        check("liu2", "liú")
        check("shui3", "shuǐ")
        check("huo3", "huǒ")
        check("er2", "ér")
    }

    @Test fun umlaut() {
        check("lu:4", "lǜ")
        check("nv3", "nǚ")
        check("lu:e4", "lüè")
        check("Lu:3", "Lǚ")
        check("nu:5", "nü")
    }

    @Test fun neutralAndCapitals() {
        check("ma5", "ma")
        check("Bei3 jing1", "Běi jīng")
        check("A1 la1 bo2", "Ā lā bó")
        check("Ou1 zhou1", "Ōu zhōu")
        check("E2", "É")
    }

    @Test fun passthrough() {
        check("san1 D da3 yin4", "sān D dǎ yìn")
        check("xx5", "xx")
        check("m2", "m")
        check("hua4 r5", "huà r")
        check("Ka3 la1 · O1", "Kǎ lā · Ō")
        check("", "")
        check("ê1 e^4", "ê̄ ề")
    }
}

/** Cross-checks against pairs produced by the Python builder (tools/build_dict.py --export-pinyin-tsv). */
class PinyinCrossCheckTest {
    @Test fun matchesPythonOnCedictReadings() {
        val stream = javaClass.classLoader.getResourceAsStream("pinyin_cases.tsv") ?: error("missing pinyin_cases.tsv")
        var n = 0
        val mismatches = ArrayList<String>()
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.startsWith("#") || line.isBlank()) continue
                val (numbered, marked) = line.split('\t')
                n++
                val got = Pinyin.numberedToMarked(numbered)
                if (got != marked) mismatches += "$numbered -> $got (python: $marked)"
            }
        }
        assertEquals(mismatches.take(20).joinToString("\n"), 0, mismatches.size)
        org.junit.Assert.assertTrue("too few cases: $n", n > 1000)
    }
}
