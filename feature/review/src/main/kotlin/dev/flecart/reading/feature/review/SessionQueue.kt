package dev.flecart.reading.feature.review

import dev.flecart.reading.data.repo.Card
import kotlin.math.roundToLong

/** Most cards shown in one session (before AGAIN re-queues). */
internal const val SESSION_CAP = 100

/** A card re-rated AGAIN comes back in this session if it is due again within this window. */
internal const val REQUEUE_WINDOW_MS = 60 * 60_000L

/**
 * Pure, in-memory order of one review session.
 *
 * - The first card of each word keeps its place; later cards of the same word ("siblings") are buried to the
 *   end of the session, so the same word is not seen twice in a row when there is anything else to show.
 * - [requeue] puts a card back (after AGAIN) at the end, again avoiding a same-word neighbour where possible.
 * - [presentation] increases every time a card is put on screen, including the same card shown again, so UI
 *   state (revealed, typed answer, auto-speak) can be keyed on it.
 */
internal class SessionQueue(due: List<Card>, cap: Int = SESSION_CAP) {
    private val queue: ArrayDeque<Card> = ArrayDeque(buryIdentical(due.take(cap)))

    val initialCount: Int = queue.size
    var reviewed: Int = 0; private set
    var again: Int = 0; private set
    var skipped: Int = 0; private set
    var presentation: Int = 0; private set
    private var lastWord: String? = null

    val current: Card? get() = queue.firstOrNull()
    /** Cards still to show, including the current one. */
    val remaining: Int get() = queue.size

    /** Fraction of the session done, for the progress bar. */
    val progress: Float get() {
        val total = reviewed + skipped + remaining
        return if (total == 0) 1f else (reviewed + skipped).toFloat() / total
    }

    /** Records a review of the current card. [updated] is the card the repository returned (fresh SRS state). */
    fun rated(updated: Card, isAgain: Boolean, nowMillis: Long) {
        val shown = queue.removeFirstOrNull() ?: return
        reviewed++
        lastWord = shown.word
        if (isAgain) {
            again++
            if (updated.srs.dueMillis - nowMillis <= REQUEUE_WINDOW_MS) requeue(updated)
        }
        avoidSameWordNext()
        presentation++
    }

    /** Drops the current card without a rating (USE_IT for now). */
    fun skip() {
        val shown = queue.removeFirstOrNull() ?: return
        skipped++
        lastWord = shown.word
        avoidSameWordNext()
        presentation++
    }

    private fun requeue(card: Card) {
        // Append at the end; if the end is the same word, slip in before it.
        if (queue.size >= 2 && queue.last().word == card.word) {
            val idx = (queue.size - 1 downTo 0).firstOrNull { i ->
                queue[i].word != card.word && (i == 0 || queue[i - 1].word != card.word)
            }
            if (idx != null) { queue.add(idx + 1, card); return }
        }
        queue.addLast(card)
    }

    /** If the next card repeats the word just shown, swap in the first card of another word. */
    private fun avoidSameWordNext() {
        val w = lastWord ?: return
        if (queue.firstOrNull()?.word != w) return
        val idx = queue.indexOfFirst { it.word != w }
        if (idx > 0) queue.add(0, queue.removeAt(idx))
    }

    companion object {
        /** Keeps each word's first card in order; moves the later cards of that word to the end. */
        fun buryIdentical(cards: List<Card>): List<Card> {
            val seen = HashSet<String>()
            val front = ArrayList<Card>(cards.size)
            val buried = ArrayList<Card>()
            for (c in cards) if (seen.add(c.word)) front += c else buried += c
            // Spread buried siblings out too: round-robin by word.
            val groups = buried.groupBy { it.word }.values.map { ArrayDeque(it) }
            val spread = ArrayList<Card>(buried.size)
            while (groups.any { it.isNotEmpty() }) for (g in groups) g.removeFirstOrNull()?.let { spread += it }
            val out = front + spread
            // Fix a boundary repeat (front's last word == spread's first word) if possible.
            if (front.isNotEmpty() && spread.isNotEmpty() && front.last().word == spread.first().word) {
                val alt = spread.indexOfFirst { it.word != front.last().word }
                if (alt > 0) {
                    val s = spread.toMutableList(); s.add(0, s.removeAt(alt)); return front + s
                }
            }
            return out
        }
    }
}

/** "1m", "10m", "5h", "3d", "2mo", "1.5y". Rounds to the nearest unit, minimum 1m. */
internal fun formatInterval(ms: Long): String {
    val minutes = (ms / 60_000.0).roundToLong().coerceAtLeast(1)
    val hours = ms / 3_600_000.0
    val days = ms / 86_400_000.0
    return when {
        minutes < 60 -> "${minutes}m"
        hours < 24 -> "${hours.roundToLong()}h"
        days < 30.5 -> "${days.roundToLong()}d"
        days < 365 -> "${(days / 30.4).roundToLong().coerceAtLeast(1)}mo"
        else -> {
            val y = days / 365.0
            if (y < 10) "${"%.1f".format(java.util.Locale.ROOT, y).removeSuffix(".0")}y" else "${y.roundToLong()}y"
        }
    }
}

/** The sentence with every occurrence of [word] replaced by one ＿ per character. */
internal fun clozeOf(sentence: String, word: String): String =
    if (word.isEmpty()) sentence else sentence.replace(word, "＿".repeat(word.length))

/** Lenient comparison of a typed answer: ignores whitespace and surrounding punctuation. */
internal fun answerMatches(typed: String, word: String, traditional: String? = null): Boolean {
    val t = normalizeAnswer(typed)
    return t.isNotEmpty() && (t == normalizeAnswer(word) || (traditional != null && t == normalizeAnswer(traditional)))
}

private fun normalizeAnswer(s: String): String =
    s.filterNot { it.isWhitespace() || it == '　' }.trim { !Character.isLetterOrDigit(it) }
