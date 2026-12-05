package dev.flecart.reading.feature.reader

import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExplainCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sentence = "林知微背着一只旧木箱，不远万里从南方赶来。"
    private val transcript = listOf(
        ChatMessage(ChatRole.USER, EXPLAIN_START),
        ChatMessage(ChatRole.ASSISTANT, "**Translation**: she came a long way.\n\n- 不远万里 – a chengyu\\ok\ttab"),
        ChatMessage(ChatRole.USER, "考考我"),
        ChatMessage(ChatRole.ASSISTANT, "“木箱”是什么？"),
    )

    @Test fun roundTripKeepsEveryTurnExactly() {
        val cache = ExplainCache(tmp.root)
        cache.put(sentence, EXPLAIN_START, transcript)
        assertEquals(transcript, ExplainCache(tmp.root).get(sentence, EXPLAIN_START))
    }

    @Test fun keyedBySentenceAndOpeningQuestion() {
        val cache = ExplainCache(tmp.root)
        cache.put(sentence, EXPLAIN_START, transcript)
        assertNull(cache.get(sentence, askAboutWord("木箱")))
        assertNull(cache.get("别的句子。", EXPLAIN_START))
    }

    @Test fun laterSaveReplacesTheConversation() {
        val cache = ExplainCache(tmp.root)
        cache.put(sentence, EXPLAIN_START, transcript.take(2))
        cache.put(sentence, EXPLAIN_START, transcript)
        assertEquals(4, cache.get(sentence, EXPLAIN_START)!!.size)
    }

    @Test fun missingOrBrokenFileIsAMiss() {
        val cache = ExplainCache(tmp.root.resolve("absent"))
        assertNull(cache.get(sentence, EXPLAIN_START))
        tmp.root.listFiles()!!.forEach { it.delete() }
        val c2 = ExplainCache(tmp.root)
        c2.put(sentence, EXPLAIN_START, transcript)
        tmp.root.listFiles()!!.single().writeText("garbage without a tab")
        assertNull(c2.get(sentence, EXPLAIN_START))
    }
}
