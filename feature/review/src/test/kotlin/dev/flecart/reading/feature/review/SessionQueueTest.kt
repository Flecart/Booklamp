package dev.flecart.reading.feature.review

import dev.flecart.reading.data.repo.Card
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.SrsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionQueueTest {
    private var id = 0L
    private fun card(word: String, type: CardType = CardType.AUDIO, due: Long = 0) =
        Card(++id, word, type, "她竟然来了。", null, null, SrsState(dueMillis = due))

    private fun SessionQueue.drainWords(): List<String> {
        val out = mutableListOf<String>()
        while (true) { val c = current ?: break; out += c.word; rated(c, false, 0) }
        return out
    }

    @Test fun siblingsAreBuriedToTheEnd() {
        val q = SessionQueue(listOf(card("竟然"), card("竟然", CardType.CLOZE), card("酒楼"), card("竟然", CardType.MEANING_TO_WORD), card("酒楼")))
        assertEquals(listOf("竟然", "酒楼", "竟然", "酒楼", "竟然"), q.drainWords())
    }

    @Test fun noBackToBackWhenAvoidable() {
        val q = SessionQueue(listOf(card("a"), card("b"), card("b"), card("b"), card("c")))
        val words = q.drainWords()
        assertEquals(5, words.size)
        // b b b with a and c can at best be b a b c b or similar; check no repeats among first 4.
        for (i in 1 until 4) assertTrue("repeat at $i: $words", words[i] != words[i - 1])
    }

    @Test fun capLimitsSession() {
        val q = SessionQueue(List(150) { card("w$it") })
        assertEquals(100, q.initialCount)
        assertEquals(100, q.remaining)
    }

    @Test fun againRequeuesWithinWindow() {
        val a = card("a"); val b = card("b")
        val q = SessionQueue(listOf(a, b))
        q.rated(a.copy(srs = a.srs.copy(dueMillis = 60_000)), isAgain = true, nowMillis = 0)
        assertEquals(2, q.remaining)
        assertEquals("b", q.current!!.word)
        q.rated(b, false, 0)
        assertEquals(a.id, q.current!!.id)
        assertEquals(60_000, q.current!!.srs.dueMillis) // the updated card, not the stale one
        q.rated(a, false, 0)
        assertNull(q.current)
        assertEquals(3, q.reviewed); assertEquals(1, q.again)
    }

    @Test fun againFarInFutureIsNotRequeued() {
        val a = card("a")
        val q = SessionQueue(listOf(a))
        q.rated(a.copy(srs = a.srs.copy(dueMillis = 2 * REQUEUE_WINDOW_MS)), isAgain = true, nowMillis = 0)
        assertNull(q.current)
    }

    @Test fun singleCardAgainComesBackWithNewPresentation() {
        val a = card("a")
        val q = SessionQueue(listOf(a))
        val p = q.presentation
        q.rated(a, isAgain = true, nowMillis = 0)
        assertEquals(a.id, q.current!!.id)
        assertTrue(q.presentation > p)
    }

    @Test fun skipAdvancesWithoutReview() {
        val q = SessionQueue(listOf(card("a", CardType.USE_IT), card("b")))
        q.skip()
        assertEquals("b", q.current!!.word); assertEquals(0, q.reviewed); assertEquals(1, q.skipped)
    }

    @Test fun intervals() {
        assertEquals("1m", formatInterval(60_000))
        assertEquals("1m", formatInterval(5_000))
        assertEquals("10m", formatInterval(600_000))
        assertEquals("6m", formatInterval(330_000))
        assertEquals("5h", formatInterval(5 * 3_600_000L))
        assertEquals("3d", formatInterval(3 * 86_400_000L))
        assertEquals("2mo", formatInterval(61 * 86_400_000L))
        assertEquals("1.5y", formatInterval(548 * 86_400_000L))
        assertEquals("1y", formatInterval(365 * 86_400_000L))
    }

    @Test fun clozeMasksEveryOccurrence() {
        assertEquals("她＿＿来了，＿＿走了。", clozeOf("她竟然来了，竟然走了。", "竟然"))
        assertEquals("abc", clozeOf("abc", ""))
    }

    @Test fun answers() {
        assertTrue(answerMatches(" 竟然。", "竟然"))
        assertTrue(answerMatches("酒樓", "酒楼", "酒樓"))
        assertFalse(answerMatches("竟", "竟然"))
        assertFalse(answerMatches("  ", "竟然"))
    }
}
