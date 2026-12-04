package dev.flecart.reading.text

import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Invented text only: the repository is public, so no novel excerpts here (see [NameMinerBookTest]). */
class NameMinerTest {
    /** Everyday words with realistic frequency ranks; the invented names are deliberately absent. */
    private val lexicon = MapLexicon(
        mapOf(
            "的" to 1, "了" to 2, "是" to 3, "我" to 4, "他" to 6, "她" to 7, "在" to 8, "说" to 19, "对" to 25,
            "道" to 36, "去" to 40, "来" to 41, "看" to 45, "人" to 50, "大家" to 300, "知道" to 128, "走" to 150,
            "门口" to 2370, "站" to 900, "雪" to 2048, "很" to 30, "大" to 33, "那天" to 1500, "想起" to 2100,
            "话" to 400, "没有" to 20, "说话" to 600, "笑" to 500, "小姐" to 1988, "张开" to 5000, "嘴" to 1200,
            "城" to 361, "宗" to 2638, "山" to 294, "远" to 581, "青" to 1570, "剑" to 623, "白" to 636, "露" to 3035,
            "张" to 200, "掌门" to 4200, "可能" to 250, "房间" to 1100, "回来" to 700, "终于" to 800, "又" to 60, "等" to 90, "听说" to 1000, "地方" to 300,
        ),
    )

    private val names = listOf("柯远舟", "沈晏清", "白露衡")
    private val places = listOf("青崖城", "落霞山")
    private val groups = listOf("玄霄宗")

    private val templates = listOf(
        "{N}站在门口。", "他看着{N}，没有说话。", "{N}道：“走。”", "{N}笑了。", "大家都知道{N}来了。",
        "那天{N}去了{P}。", "{P}的雪很大。", "她想起{N}的话。", "{G}的人来了。", "听说{G}在{P}。",
        "{N}终于回来了。", "我在等{N}。", "{P}很远。", "{N}又去{G}了。", "对{N}说：“走。”",
    )

    /** [count] sentences per chapter drawn from [templates], deterministic. */
    private fun book(chapters: Int, count: Int = 40, seed: Int = 7): List<String> {
        val random = Random(seed)
        return List(chapters) {
            buildString {
                repeat(count) {
                    append(
                        templates.random(random)
                            .replace("{N}", names.random(random))
                            .replace("{P}", places.random(random))
                            .replace("{G}", groups.random(random)),
                    )
                }
            }
        }
    }

    private fun mined(chapters: List<String>): Map<String, BookTerm> =
        NameMiner.mine(chapters, lexicon).associateBy { it.text }

    @Test fun minesNamesPlacesAndGroupsWithKinds() {
        val terms = mined(book(chapters = 8))
        for (n in names) assertEquals(n, TermKind.NAME, terms[n]?.kind)
        for (p in places) assertEquals(p, TermKind.PLACE, terms[p]?.kind)
        for (g in groups) assertEquals(g, TermKind.GROUP, terms[g]?.kind)
        assertTrue(terms.values.all { it.source == TermSource.MINED && it.pinyin == null && it.gloss == null })
    }

    @Test fun keepsOnlyMaximalStringsWithoutOverruns() {
        val terms = mined(book(chapters = 8)).keys
        // Fragments of the full names, and names glued to a following/preceding common word.
        for (bad in listOf("远舟", "柯远", "晏清", "崖城", "柯远舟道", "对柯远舟", "柯远舟笑", "玄霄")) {
            assertFalse("$bad in $terms", bad in terms)
        }
        assertEquals((names + places + groups).toSet(), terms)
    }

    @Test fun keepsAGivenNameThatIsAlsoUsedAlone() {
        // 晏清 alone in a third of the sentences: both the full name and the short form are names.
        val chapters = book(chapters = 8).mapIndexed { i, ch -> ch + "晏清点头。晏清走了。门口站着晏清。".repeat(2 + i % 2) }
        val terms = mined(chapters)
        assertEquals(TermKind.NAME, terms["沈晏清"]?.kind)
        assertEquals(TermKind.NAME, terms["晏清"]?.kind)
    }

    @Test fun needsRepeatedUseAcrossChapters() {
        val base = book(chapters = 6)
        // 莫离尘: 9 times but in one chapter only. 柳惊鸿: 2 chapters but only 4 times in total.
        val chapters = base.mapIndexed { i, ch ->
            ch + (if (i == 0) "莫离尘来了。".repeat(9) else "") + (if (i < 2) "柳惊鸿来了。柳惊鸿走了。" else "")
        }
        val terms = mined(chapters).keys
        assertFalse("莫离尘" in terms)
        assertFalse("柳惊鸿" in terms)
        // A book with a single chapter may still have names.
        assertTrue("柯远舟" in mined(listOf(base.joinToString(""))).keys)
    }

    @Test fun rejectsDictionaryWordsTitlesAndFunctionCharacters() {
        val chapters = book(chapters = 6).map { ch ->
            ch + "他张开嘴。".repeat(3) + "她看见柯小姐。他叫柯小姐。".repeat(3) + "他走进这座城。这座城很大。我爱这座城。".repeat(2)
        }
        val terms = mined(chapters).keys
        for (bad in listOf("张开", "柯小姐", "柯小", "这座城")) assertFalse("$bad in $terms", bad in terms)
    }

    @Test fun rejectsASuffixAfterAWordOrAName() {
        // 可能会 and 房间门 have the shape of a sect and a building, but they are an everyday word plus a character.
        // 柯远舟府 is a name plus 府 in a minority of the name's uses: the name is the term, not the house.
        val chapters = book(chapters = 6).map { ch ->
            ch + "他可能会来。她可能会走。我可能会去。" + "房间门开了。他走到房间门口。我看房间门。" +
                "他去柯远舟府。柯远舟府很大。我在柯远舟府。"
        }
        val terms = mined(chapters).keys
        for (bad in listOf("可能会", "房间门", "柯远舟府")) assertFalse("$bad in $terms", bad in terms)
        assertTrue("柯远舟" in terms && "青崖城" in terms)
    }

    @Test fun rejectsASurnamePlusATitle() {
        // 掌门 ends in the group suffix 门, but 莫掌门 is a person called by title, like 柯小姐.
        // A family's residence (韩府) is still a place.
        val chapters = book(chapters = 6).map { ch ->
            ch + "莫掌门来了。我看莫掌门。大家等莫掌门回来。" + "他去韩府。韩府很大。我在韩府等。"
        }
        val terms = mined(chapters)
        assertFalse("莫掌门" in terms)
        assertEquals(TermKind.PLACE, terms["韩府"]?.kind)
        assertEquals(TermKind.GROUP, terms["玄霄宗"]?.kind)
    }

    @Test fun twoCharacterNamesNeedMoreEvidence() {
        val base = book(chapters = 6)
        val often = base.map { it + "柯舟来了。我看柯舟。大家等柯舟回来。" } // 18 times: enough
        assertEquals(TermKind.NAME, mined(often)["柯舟"]?.kind)
        val rare = base.mapIndexed { i, ch -> if (i < 3) ch + "我看柯舟，柯舟走了。大家等柯舟回来。" else ch } // 9 times: not enough
        assertFalse("柯舟" in mined(rare).keys)
    }

    @Test fun emptyBookMinesNothing() {
        assertTrue(NameMiner.mine(emptyList(), lexicon).isEmpty())
        assertTrue(NameMiner.mine(listOf("", "Hello."), lexicon).isEmpty())
    }

    @Test fun bookLexiconKeepsMinedNameInOneToken() {
        val dictionary = MapLexicon.fromTsvResource("lexicon_sample.tsv")
        val sentence = "越之恒于风雨招摇中赶来"
        val plain = Segmenter(dictionary).segment(sentence).map { it.text }
        assertFalse("越之恒" in plain)
        val terms = listOf(BookTerm("越之恒", TermKind.NAME, TermSource.MINED))
        val tokens = Segmenter(BookLexicon(dictionary, terms)).segment(sentence).map { it.text }
        assertEquals("越之恒", tokens.first())
        assertEquals(sentence, tokens.joinToString(""))
    }
}
