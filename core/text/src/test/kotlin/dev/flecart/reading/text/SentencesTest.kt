package dev.flecart.reading.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentencesTest {
    private fun texts(p: String) = Sentences.split(p).map { p.substring(it.start, it.end) }

    @Test fun basicTerminators() {
        assertEquals(listOf("我们走吧。", "好！", "真的吗？", "等等；", "然后呢"), texts("我们走吧。好！真的吗？等等；然后呢"))
    }

    @Test fun closingQuotesStayWithSentence() {
        val p = "他说：“我不去……。”她笑了。「真的？」『好。』"
        assertEquals(listOf("他说：“我不去……。”", "她笑了。", "「真的？」", "『好。』"), texts(p))
    }

    @Test fun ellipsisAndRepeatedMarks() {
        assertEquals(listOf("啊……", "什么？！", "好吧"), texts("啊……什么？！好吧"))
    }

    @Test fun quoteWithoutTerminatorDoesNotSplit() {
        assertEquals(listOf("他说“好”然后走了。"), texts("他说“好”然后走了。"))
    }

    @Test fun whitespaceIsTrimmedAndSpansAreOffsets() {
        val p = "　　第一句。 第二句！\n"
        val spans = Sentences.split(p)
        assertEquals(listOf("第一句。", "第二句！"), spans.map { p.substring(it.start, it.end) })
        assertEquals(2, spans[0].start)
    }

    @Test fun emptyAndBlank() {
        assertTrue(Sentences.split("").isEmpty())
        assertTrue(Sentences.split(" 　 ").isEmpty())
    }

    @Test fun novelParagraph() {
        val p = "林小雨也没想到自己直到离开前，反复惦念的，竟然是那一家书店。那是二零一四年，一个隆冬。她坐在酒楼大堂，目送朋友离开北京。"
        assertEquals(3, Sentences.split(p).size)
    }
}
