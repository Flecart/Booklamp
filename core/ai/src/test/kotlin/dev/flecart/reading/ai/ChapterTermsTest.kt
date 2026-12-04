package dev.flecart.reading.ai

import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterTermsTest {
    private val fence = "```"
    private val name = BookTerm("越之恒", TermKind.NAME, TermSource.AI, "Yuè Zhīhéng", "male lead; official of 彻天府")
    private val idiom = BookTerm("不远万里", TermKind.IDIOM, TermSource.AI, "bù yuǎn wàn lǐ", "to go to great lengths")
    private val body = """{"terms":[
        {"text":"越之恒","kind":"name","pinyin":"Yuè Zhīhéng","gloss":"male lead; official of 彻天府"},
        {"text":"不远万里","kind":"idiom","pinyin":"bù yuǎn wàn lǐ","gloss":"to go to great lengths"}
    ]}"""

    @Test fun systemRendersAllInputs() {
        val p = ChapterTerms.system("灵脉", "第一章 越之恒", "越之恒不远万里而来。", listOf("湛云葳", "彻天府"))
        assertTrue(p.contains("《灵脉》"))
        assertTrue(p.contains("第一章 越之恒"))
        assertTrue(p.contains("越之恒不远万里而来。"))
        assertTrue(p.contains("湛云葳\n彻天府"))
        assertTrue(p.contains("\"terms\""))
        assertFalse(p.contains("{{") || p.contains("<!--"))
    }

    @Test fun systemMarksEmptyKnownTermsAndKeepsBracesInText() {
        val p = ChapterTerms.system("书", "章", "他说：{{不是占位符}}", emptyList())
        assertTrue(p.contains("<known_terms>\n(none)\n</known_terms>"))
        assertTrue(p.contains("{{不是占位符}}"))
    }

    @Test fun parsesFencedJson() {
        assertEquals(listOf(name, idiom), ChapterTerms.parse("${fence}json\n$body\n$fence"))
    }

    @Test fun parsesBareJsonAndProseAround() {
        assertEquals(listOf(name, idiom), ChapterTerms.parse(body))
        assertEquals(listOf(name, idiom), ChapterTerms.parse("Here are the terms:\n$body\nHope this helps."))
        assertEquals(listOf(name, idiom), ChapterTerms.parse("Terms:\n${fence}\n$body\n$fence\nDone."))
    }

    @Test fun skipsFencesWithoutTerms() {
        val reply = "${fence}text\nnot json\n$fence\n${fence}json\n{\"other\":1}\n$fence\n${fence}json\n$body\n$fence"
        assertEquals(listOf(name, idiom), ChapterTerms.parse(reply))
    }

    @Test fun skipsFencesWhoseItemsAreAllInvalid() {
        val reply = "${fence}json\n[1,2]\n$fence\n${fence}json\n{\"terms\":[{\"text\":\"x\"}]}\n$fence\n${fence}json\n$body\n$fence"
        assertEquals(listOf(name, idiom), ChapterTerms.parse(reply))
    }

    @Test fun acceptsBareArray() {
        assertEquals(listOf(BookTerm("彻天府", TermKind.GROUP, TermSource.AI)),
            ChapterTerms.parse("${fence}json\n[{\"text\":\"彻天府\",\"kind\":\"group\"}]\n$fence"))
    }

    @Test fun kindsAreCaseInsensitiveAndUnknownBecomesTerm() {
        val terms = ChapterTerms.parse(
            """{"terms":[{"text":"王朔","kind":"NAME"},{"text":"汾河","kind":"Place"},{"text":"御灵师","kind":"profession"},
               {"text":"炼器师"},{"text":"玄天宗","kind":"group"},{"text":"一石二鸟","kind":3}]}""",
        )
        assertEquals(
            listOf(TermKind.NAME, TermKind.PLACE, TermKind.TERM, TermKind.TERM, TermKind.GROUP, TermKind.TERM),
            terms.map { it.kind },
        )
        assertTrue(terms.all { it.source == TermSource.AI })
    }

    @Test fun trimsAndNullsBlankOrNonStringFields() {
        val terms = ChapterTerms.parse(
            """{"terms":[{"text":"  越之恒 ","kind":" name ","pinyin":"  ","gloss":" lead "},
               {"text":"湛云葳","pinyin":null,"gloss":42}]}""",
        )
        assertEquals(
            listOf(
                BookTerm("越之恒", TermKind.NAME, TermSource.AI, null, "lead"),
                BookTerm("湛云葳", TermKind.TERM, TermSource.AI, null, null),
            ),
            terms,
        )
    }

    @Test fun dropsInvalidTextAndKeepsFirstDuplicate() {
        val terms = ChapterTerms.parse(
            """{"terms":[{"text":"越"},{"text":"越之恒","gloss":"first"},{"text":"越之恒","gloss":"second"},
               {"text":"越之恒。"},{"text":"Yue之恒"},{"text":"越 之恒"},{"text":"·越"},{"text":"·越之恒"},{"text":"越之恒·"},
               {"text":"约翰.史密斯"},{"text":12},{"kind":"name"},
               "越之恒", null, ["越之恒"],{"text":"约翰·史密斯","kind":"name"},{"text":"𠀀𠀁"},
               {"text":"玛丽・安"},{"text":"玛丽‧安"},{"text":"玛丽•安"}]}""",
        )
        assertEquals(listOf("越之恒", "约翰·史密斯", "𠀀𠀁", "玛丽・安", "玛丽‧安", "玛丽•安"), terms.map { it.text })
        assertEquals("first", terms[0].gloss)
    }

    @Test fun salvagesItemsBeforeATruncation() {
        val cut = "${fence}json\n{\"terms\":[{\"text\":\"越之恒\",\"kind\":\"name\"},{\"text\":\"不远万里\",\"kind\":\"idiom\"},{\"text\":\"彻天"
        assertEquals(listOf("越之恒", "不远万里"), ChapterTerms.parse(cut).map { it.text })
    }

    @Test fun garbageGivesEmptyList() {
        for (reply in listOf(
            "", "no json here", "{", "}{", "{\"terms\":\"越之恒\"}", "{\"terms\":{\"text\":\"越之恒\"}}",
            "{\"terms\":[]}", "${fence}json\n$fence", "[1,2,3]", "null", "{\"terms\":[{\"text\":\"越之恒\"",
        )) {
            assertEquals(reply, emptyList<BookTerm>(), ChapterTerms.parse(reply))
        }
    }
}
