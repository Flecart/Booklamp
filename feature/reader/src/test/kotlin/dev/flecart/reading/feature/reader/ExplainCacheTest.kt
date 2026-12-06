package dev.flecart.reading.feature.reader

import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExplainCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sentence = "林知微背着一只旧木箱，不远万里从南方赶来。"
    private val words = listOf("林知微", "背着", "一只", "旧", "木箱", "不远万里", "从", "南方", "赶来")
    private val explain = SentenceSelection(sentence, "$sentence 她累了。", words)
    private val aboutBox = explain.copy(question = askAboutWord("木箱"), word = "木箱")
    private val transcript = listOf(
        ChatMessage(ChatRole.USER, EXPLAIN_START),
        ChatMessage(ChatRole.ASSISTANT, "**Translation**: she came a long way.\n\n- 不远万里 – a chengyu\\ok\ttab"),
        ChatMessage(ChatRole.USER, "考考我"),
        ChatMessage(ChatRole.ASSISTANT, "“木箱”是什么？"),
    )

    private fun dir() = tmp.root.resolve("chats")

    @Test fun roundTripKeepsEveryTurnExactly() {
        ExplainCache(dir()).put(explain, transcript)
        assertEquals(transcript, ExplainCache(dir()).get(explain))
    }

    @Test fun keyedBySentenceAndOpeningQuestion() {
        val cache = ExplainCache(dir())
        cache.put(explain, transcript)
        assertNull(cache.get(aboutBox))
        assertNull(cache.get(explain.copy(sentence = "别的句子。")))
    }

    @Test fun laterSaveReplacesTheConversation() {
        val cache = ExplainCache(dir())
        cache.put(explain, transcript.take(2))
        cache.put(explain, transcript)
        assertEquals(4, cache.get(explain)!!.size)
        assertEquals(1, cache.all().size)
    }

    @Test fun missingOrBrokenFileIsAMiss() {
        val cache = ExplainCache(dir())
        assertNull(cache.get(explain))
        cache.put(explain, transcript)
        dir().listFiles()!!.single().writeText("garbage without a tab")
        assertNull(cache.get(explain))
        assertTrue(cache.all().isEmpty())
    }

    @Test fun allListsChatsWithWhatWasAsked() {
        val cache = ExplainCache(dir())
        cache.put(explain, transcript)
        cache.put(aboutBox, transcript.take(2))
        val all = cache.all()
        assertEquals(setOf(explain, aboutBox), all.map { it.selection }.toSet())
        val box = all.single { it.word == "木箱" }
        assertTrue(box.mentions("木箱"))
        // The whole-sentence explanation mentions every word of its sentence, but not other words.
        val whole = all.single { it.word == null }
        assertTrue(whole.mentions("南方"))
        assertFalse(whole.mentions("北方"))
    }

    @Test fun legacyChatIsOpenedAndMovedSoItIsListed() {
        val legacy = tmp.root.resolve("legacy")
        // A 0.2.5 file: turns only, same name.
        ExplainCache(legacy).put(explain, transcript)
        val f = legacy.listFiles()!!.single()
        f.writeText(f.readLines().filter { it.startsWith("USER") || it.startsWith("ASSISTANT") }.joinToString("\n"))
        val cache = ExplainCache(dir(), legacy)
        assertTrue(cache.all().isEmpty())
        assertEquals(transcript, cache.get(explain))
        assertEquals(listOf(explain), cache.all().map { it.selection })
        assertTrue(File(dir(), f.name).exists())
    }
}
