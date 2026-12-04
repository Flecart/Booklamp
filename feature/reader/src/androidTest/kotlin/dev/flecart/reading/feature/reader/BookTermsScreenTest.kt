package dev.flecart.reading.feature.reader

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.data.repo.ReadingPosition
import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.ProbeResult
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.ui.ReaderPrefs
import dev.flecart.reading.ui.testing.FakeAppGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The per-book lexicon in the reader: names, idioms, re-segmentation, mining / AI pass, characters sheet. */
@RunWith(AndroidJUnit4::class)
class BookTermsScreenTest {
    @get:Rule val rule = createComposeRule()

    private val fake = FakeAppGraph()
    private val name = BookTerm("越之恒", TermKind.NAME, TermSource.MINED, "Yuè Zhīhéng", "male lead, 彻天府 official")
    private val place = BookTerm("汾河郡", TermKind.PLACE, TermSource.AI, "Fénhé Jùn", "a commandery")
    private val idiom = BookTerm("不远万里", TermKind.IDIOM, TermSource.AI, "bù yuǎn wàn lǐ", "to go to great lengths")
    private val p0 = "越之恒竟然在酒楼。"
    private val p1 = "我们不远万里在酒楼。"
    private var talk: Pair<Long, Int>? = null

    @Before fun resetPrefs() {
        ReaderPrefs.prefs(InstrumentationRegistry.getInstrumentation().targetContext).edit().clear().commit()
    }

    private val aiOk = AiStatus(NetworkHint.OK, vpnActive = true, probe = ProbeResult.Ok)

    private fun seed(terms: List<BookTerm>, chapters: List<ParsedChapter> = listOf(
        ParsedChapter(0, "第1章", listOf(p0, p1)),
        ParsedChapter(1, "第2章", listOf("自己一人。")),
    )): Long {
        val id = fake.seedBook("书", chapters)
        fake.bookTerms.value = mapOf(id to terms)
        return id
    }

    private fun open(id: Long) {
        rule.setReader(fake, id, onChapterTalk = { b, c -> talk = b to c })
        rule.waitForTag(ReaderTags.paragraph(0))
    }

    private fun inSheet(text: String) = hasText(text, substring = true) and hasAnyAncestor(hasTestTag(ReaderTags.WORD_SHEET))
    private fun absent(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()

    @Test fun nameIsUntintedAndItsSheetShowsKindAndGlossWithoutReviewActions() {
        open(seed(listOf(name)))
        rule.waitUntil(5_000) { rule.tinted(0).isNotEmpty() }
        assertEquals(listOf("竟然", "在", "酒楼"), rule.tinted(0))
        assertEquals(emptyList<String>(), rule.dotted(0))
        rule.touchWord(0, "之")
        rule.waitForTag(ReaderTags.WORD_TERM_KIND)
        rule.onNode(inSheet("人名 Name")).assertExists()
        rule.onNode(inSheet("Yuè Zhīhéng")).assertExists()
        rule.onNode(inSheet("male lead")).assertExists()
        assertTrue(rule.onAllNodes(inSheet("No dictionary entry")).fetchSemanticsNodes().isEmpty())
        for (tag in listOf(ReaderTags.WORD_ADD, ReaderTags.WORD_KNOWN, ReaderTags.WORD_IGNORE)) assertTrue(tag, absent(tag))
        rule.onNodeWithTag(ReaderTags.WORD_ASK_AI).assertExists()
        rule.waitForIdle()
        assertTrue(fake.lookups.none { it.first == "越之恒" })
    }

    @Test fun nameThatIsAlsoADictionaryWordShowsTheTermNotTheDictionary() {
        open(seed(listOf(BookTerm("酒楼", TermKind.PLACE, TermSource.AI, "Jiǔ Lóu", "the inn of the story"))))
        rule.touchWord(0, "楼")
        rule.waitForTag(ReaderTags.WORD_TERM_KIND)
        rule.onNode(inSheet("the inn of the story")).assertExists()
        rule.onNode(inSheet("Jiǔ Lóu")).assertExists()
        assertTrue(rule.onAllNodes(inSheet("tavern")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun idiomKeepsAddToReviewAndShowsItsGloss() {
        val id = seed(listOf(idiom))
        open(id)
        rule.touchWord(1, "万")
        rule.waitForTag(ReaderTags.WORD_TERM_KIND)
        rule.onNode(inSheet("成语 Idiom")).assertExists()
        rule.onNode(inSheet("to go to great lengths")).assertExists()
        rule.onNodeWithTag(ReaderTags.WORD_ADD).performClick()
        rule.waitUntil(5_000) { fake.cardList.value.any { it.word == "不远万里" } }
        assertEquals("我们不远万里在酒楼。", fake.cardList.value.first { it.word == "不远万里" }.sentence)
    }

    @Test fun namesAreLeftOutOfPreReadingCoverageAndEncounters() {
        fake.wordStatus.value = listOf("竟然", "在", "酒楼").associateWith { WordStatus.KNOWN }
        // Ch.1 "越之恒竟然在酒楼。": every word but the name is known, and the name does not count.
        open(seed(listOf(name), listOf(ParsedChapter(0, "第1章", listOf(p0)))))
        rule.onNodeWithTag(ReaderTags.LIST).performScrollToNode(hasTestTag(ReaderTags.COVERAGE))
        rule.onNodeWithText("You knew 100% of this chapter").assertExists()
        assertTrue(absent(ReaderTags.PRE_READING)) // the name is the only unknown token
        rule.waitUntil(5_000) { fake.encounters.isNotEmpty() }
        assertEquals(setOf("竟然", "在", "酒楼"), fake.encounters.single().toSet())
    }

    @Test fun termsChangeResegmentsTheOpenChapterInPlace() {
        val paragraphs = List(60) { "第${it}段：$p0" }
        val id = seed(emptyList(), listOf(ParsedChapter(0, "第1章", paragraphs)))
        fake.positions[id] = ReadingPosition(0, 40)
        rule.setReader(fake, id)
        rule.waitForTag(ReaderTags.paragraph(40))
        rule.waitUntil(5_000) { rule.dotted(40).isNotEmpty() }
        assertTrue(rule.dotted(40).containsAll(listOf("越", "之", "恒")))

        fake.bookTerms.value = mapOf(id to listOf(name))
        rule.waitUntil(5_000) { "越" !in rule.dotted(40) }
        assertTrue(absent(ReaderTags.paragraph(0))) // still reading around paragraph 40
        rule.touchWord(40, "恒")
        rule.waitForTag(ReaderTags.WORD_SHEET)
        rule.onNode(hasText("越之恒") and hasAnyAncestor(hasTestTag(ReaderTags.WORD_SHEET))).assertExists() // one token now
    }

    @Test fun minesOnOpenButSkipsTheAiPassWhenAiIsUnavailable() {
        val id = seed(emptyList())
        open(id)
        rule.waitUntil(5_000) { fake.minedBooks == listOf(id) }
        rule.waitForIdle()
        assertEquals(emptyList<Pair<Long, Int>>(), fake.aiPassCalls)
    }

    @Test fun aiPassRunsOncePerChapterOpenWhenAiIsOk() {
        fake.aiStatus = aiOk
        fake.aiTerms = { _, chapter -> Result.success(if (chapter == 0) listOf(name) else emptyList()) }
        val id = seed(emptyList())
        open(id)
        rule.waitUntil(5_000) { fake.aiPassCalls == listOf(id to 0) }
        // The found name re-segments the chapter; that does not start another pass.
        rule.waitUntil(5_000) { rule.dotted(0).isEmpty() }
        assertEquals(listOf(id to 0), fake.aiPassCalls)
        rule.onNodeWithTag(ReaderTags.NEXT).performClick()
        rule.waitUntil(5_000) { fake.aiPassCalls == listOf(id to 0, id to 1) }
        assertEquals(listOf(id), fake.minedBooks)
    }

    @Test fun charactersSheetListsNamesAndIdioms() {
        open(seed(listOf(idiom, name, place)))
        rule.onNodeWithTag(ReaderTags.MORE).performClick()
        rule.onNodeWithTag(ReaderTags.MENU_CHARACTERS).performClick()
        rule.waitForTag(ReaderTags.CHARACTERS_SHEET)
        for (t in listOf(name, place, idiom)) rule.onNodeWithTag(ReaderTags.term(t.text)).assertExists()
        fun inSheet(text: String) = hasText(text, substring = true) and hasAnyAncestor(hasTestTag(ReaderTags.CHARACTERS_SHEET))
        for (text in listOf("人名 Names", "地名 Places", "成语·术语 Idioms & terms", "male lead", "Fénhé Jùn")) {
            rule.onNode(inSheet(text)).assertExists()
        }
        assertTrue(rule.onAllNodes(inSheet("门派·组织 Groups")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun findWithAiShowsTheBannerWhenAiIsUnavailable() {
        fake.aiStatus = AiStatus(NetworkHint.VPN_OFF, vpnActive = false, probe = ProbeResult.Unreachable("timeout"))
        open(seed(emptyList()))
        rule.onNodeWithTag(ReaderTags.MORE).performClick()
        rule.onNodeWithTag(ReaderTags.MENU_CHARACTERS).performClick()
        rule.waitForTag(ReaderTags.CHARACTERS_FIND)
        rule.onNodeWithTag(ReaderTags.CHARACTERS_FIND).performClick()
        rule.waitForTag(ReaderTags.AI_BANNER)
        assertTrue(fake.aiPassCalls.isEmpty())
    }

    @Test fun findWithAiAddsTermsToTheSheet() {
        val id = seed(emptyList())
        open(id)
        fake.aiStatus = aiOk // after opening, so only the button runs the pass
        fake.aiTerms = { _, _ -> Result.success(listOf(place)) }
        rule.onNodeWithTag(ReaderTags.MORE).performClick()
        rule.onNodeWithTag(ReaderTags.MENU_CHARACTERS).performClick()
        rule.waitForTag(ReaderTags.CHARACTERS_FIND)
        rule.onNodeWithTag(ReaderTags.CHARACTERS_FIND).performClick()
        rule.waitForTag(ReaderTags.term(place.text))
        rule.waitForTag(ReaderTags.CHARACTERS_RESULT)
        rule.onNodeWithText("Found 1 new", substring = true).assertExists()
        assertEquals(listOf(id to 0), fake.aiPassCalls)
    }

    @Test fun chapterTalkActionCallsTheCallback() {
        val id = seed(emptyList())
        open(id)
        rule.onNodeWithTag(ReaderTags.MORE).performClick()
        rule.onNodeWithTag(ReaderTags.MENU_CHAPTER_TALK).performClick()
        rule.runOnIdle { assertEquals(id to 0, talk) }
        assertFalse(absent(ReaderTags.paragraph(0)))
    }
}
