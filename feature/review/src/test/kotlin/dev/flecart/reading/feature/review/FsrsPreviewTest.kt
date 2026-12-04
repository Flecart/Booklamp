package dev.flecart.reading.feature.review

import dev.flecart.reading.model.CardState
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SrsState
import dev.flecart.reading.srs.Fsrs
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The rating buttons show intervals from Fsrs.preview(state, revealedAt), and the repository saves
 * Fsrs().review(state, rating, revealedAt). They must agree, or the labels lie.
 */
class FsrsPreviewTest {
    private val t0 = 1_700_000_000_000L
    private val min = 60_000L
    private val day = 86_400_000L

    /** Several states built by chaining real reviews (new, learning, relearning, review, overdue). */
    private fun states(f: Fsrs): List<Pair<String, Pair<SrsState, Long>>> {
        val new = SrsState()
        val learning = f.review(new, Rating.GOOD, t0)
        val graduated = f.review(learning, Rating.GOOD, t0 + 10 * min)
        val mature = f.review(graduated, Rating.GOOD, graduated.dueMillis)
        val lapsed = f.review(mature, Rating.AGAIN, mature.dueMillis)
        val hardLearning = f.review(new, Rating.HARD, t0)
        return listOf(
            "new" to (new to t0),
            "learning" to (learning to learning.dueMillis),
            "learning early" to (learning to t0 + 30_000L),
            "hard learning" to (hardLearning to hardLearning.dueMillis),
            "review on time" to (graduated to graduated.dueMillis),
            "review same day" to (graduated to t0 + 2 * 60 * min),
            "mature overdue" to (mature to mature.dueMillis + 40 * day),
            "relearning" to (lapsed to lapsed.dueMillis),
            "hand-made review" to (SrsState(CardState.REVIEW, stability = 12.5, difficulty = 6.1, dueMillis = t0,
                lastReviewMillis = t0 - 12 * day, reps = 5, scheduledDays = 12) to t0 + 3 * day),
        )
    }

    private fun check(f: Fsrs) {
        val g = Fsrs(enableFuzz = f.enableFuzz) // a separate instance, like the repository's
        for ((name, st) in states(f)) {
            val (s, t) = st
            val preview = f.preview(s, t)
            assertEquals("$name: all ratings previewed", Rating.entries.toSet(), preview.keys)
            for (r in Rating.entries) {
                val saved = g.review(s, r, t)
                val shown = preview.getValue(r)
                assertEquals("$name/$r dueMillis", saved.dueMillis, shown.dueMillis)
                assertEquals("$name/$r stability", saved.stability, shown.stability, 0.0)
                assertEquals("$name/$r state", saved, shown)
            }
        }
    }

    @Test fun previewMatchesReview_defaultScheduler() = check(Fsrs())

    @Test fun previewMatchesReview_withoutFuzz() = check(Fsrs(enableFuzz = false))

    @Test fun intervalLabelOfPreviewMatchesSavedInterval() {
        val f = Fsrs()
        val s = f.review(f.review(SrsState(), Rating.GOOD, t0), Rating.GOOD, t0 + 10 * min)
        val t = s.dueMillis
        for (r in Rating.entries) {
            assertEquals(formatInterval(Fsrs().review(s, r, t).dueMillis - t), formatInterval(f.preview(s, t).getValue(r).dueMillis - t))
        }
    }
}
