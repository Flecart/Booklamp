package dev.flecart.reading.srs

import dev.flecart.reading.model.CardState
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SrsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

class FsrsTest {
    private val day = 86_400_000L
    private val t0 = 1_767_601_800_000L // 2026-01-05T08:30Z

    private fun relClose(expected: Double, actual: Double, tol: Double = 1e-4) =
        abs(expected - actual) <= tol * max(1.0, abs(expected))

    /** Vectors generated with py-fsrs 5.1.3, see src/test/python/gen_vectors.py. */
    @Test
    fun matchesPyFsrsReferenceVectors() {
        var checked = 0
        for (sc in ReferenceVectors.scenarios) {
            val fsrs = Fsrs(desiredRetention = sc.desiredRetention, maximumIntervalDays = sc.maximumIntervalDays, enableFuzz = false)
            var state = SrsState()
            sc.steps.forEachIndexed { i, exp ->
                val rating = Rating.entries.first { it.value == exp.rating }
                state = fsrs.review(state, rating, exp.nowMillis)
                val where = "${sc.name}[$i] rating=$rating got=$state expected=$exp"
                assertEquals(where, exp.state, state.state)
                if (!relClose(exp.stability, state.stability)) fail("stability $where")
                if (!relClose(exp.difficulty, state.difficulty)) fail("difficulty $where")
                // Minute steps are exact; day intervals derive from rounded stability, so allow 1 second.
                assertTrue("due $where", abs(exp.dueMillis - state.dueMillis) <= 1_000L)
                assertEquals("step $where", exp.step, state.learningStep)
                assertEquals("lastReview $where", exp.nowMillis, state.lastReviewMillis)
                assertEquals("reps $where", i + 1, state.reps)
                checked++
            }
        }
        assertTrue(checked > 300)
    }

    @Test
    fun retrievabilityMatchesReferenceAtWholeDays() {
        val fsrs = Fsrs(enableFuzz = false)
        for (r in ReferenceVectors.retrievability) {
            val st = SrsState(state = CardState.REVIEW, stability = r.stability, difficulty = 5.0, lastReviewMillis = r.lastReviewMillis)
            val got = fsrs.retrievability(st, r.nowMillis)
            assertTrue("$r got=$got", relClose(r.expected, got, 1e-9))
        }
    }

    @Test
    fun retrievabilityIsOneForNewAndDecreasesOverTime() {
        val fsrs = Fsrs(enableFuzz = false)
        assertEquals(1.0, fsrs.retrievability(SrsState(), t0), 0.0)
        for (s in doubleArrayOf(0.1, 0.5, 2.0, 15.7, 100.0, 3000.0)) {
            val st = SrsState(state = CardState.REVIEW, stability = s, difficulty = 5.0, lastReviewMillis = t0)
            assertEquals(1.0, fsrs.retrievability(st, t0), 1e-12)
            var prev = 1.0
            var t = t0
            repeat(200) {
                t += 3 * 3_600_000L * (it + 1)
                val r = fsrs.retrievability(st, t)
                assertTrue("s=$s r=$r prev=$prev", r < prev && r > 0.0)
                prev = r
            }
            // R(t = S) = desired 0.9 by construction of FACTOR.
            assertEquals(0.9, fsrs.retrievability(st, t0 + (s * day).toLong()), 1e-6)
        }
    }

    @Test
    fun reviewIntervalsAreMonotoneInRating() {
        val fsrs = Fsrs(enableFuzz = false)
        val ratings = listOf(Rating.AGAIN, Rating.HARD, Rating.GOOD, Rating.EASY)
        for (s in doubleArrayOf(0.3, 1.0, 3.0, 10.0, 50.0, 400.0)) {
            for (d in doubleArrayOf(1.0, 3.0, 5.5, 8.0, 10.0)) {
                for (elapsed in longArrayOf(0L, 1L, 3L, 10L, 100L, 1000L)) {
                    val now = t0 + elapsed * day + 7_200_000L
                    val st = SrsState(state = CardState.REVIEW, stability = s, difficulty = d, dueMillis = t0 + day, lastReviewMillis = t0, reps = 5)
                    val next = fsrs.preview(st, now)
                    val dues = ratings.map { next.getValue(it).dueMillis }
                    val stabs = ratings.map { next.getValue(it).stability }
                    for (i in 0 until 3) {
                        assertTrue("due s=$s d=$d e=$elapsed $dues", dues[i] <= dues[i + 1])
                        assertTrue("stability s=$s d=$d e=$elapsed $stabs", stabs[i] <= stabs[i + 1])
                    }
                    assertEquals(CardState.RELEARNING, next.getValue(Rating.AGAIN).state)
                    ratings.drop(1).forEach { assertEquals(CardState.REVIEW, next.getValue(it).state) }
                }
            }
        }
    }

    @Test
    fun learningStepsAndTransitions() {
        val fsrs = Fsrs(enableFuzz = false)
        val new = SrsState()
        val p = fsrs.preview(new, t0)
        assertEquals(CardState.LEARNING, p.getValue(Rating.AGAIN).state)
        assertEquals(t0 + 60_000L, p.getValue(Rating.AGAIN).dueMillis)
        assertEquals(t0 + 330_000L, p.getValue(Rating.HARD).dueMillis)
        assertEquals(t0 + 600_000L, p.getValue(Rating.GOOD).dueMillis)
        assertEquals(1, p.getValue(Rating.GOOD).learningStep)
        assertEquals(CardState.REVIEW, p.getValue(Rating.EASY).state)
        assertEquals(16, p.getValue(Rating.EASY).scheduledDays)

        val s1 = p.getValue(Rating.GOOD)
        val s2 = fsrs.review(s1, Rating.GOOD, s1.dueMillis)
        assertEquals(CardState.REVIEW, s2.state)
        assertTrue(s2.scheduledDays >= 1)
        assertEquals(s2.dueMillis, s2.lastReviewMillis!! + s2.scheduledDays * day)

        val lapsed = fsrs.review(s2, Rating.AGAIN, s2.dueMillis)
        assertEquals(CardState.RELEARNING, lapsed.state)
        assertEquals(1, lapsed.lapses)
        assertEquals(0, lapsed.scheduledDays)
        assertEquals(lapsed.lastReviewMillis!! + 600_000L, lapsed.dueMillis)
        val hard = fsrs.review(lapsed, Rating.HARD, lapsed.dueMillis)
        assertEquals(CardState.RELEARNING, hard.state)
        assertEquals(lapsed.dueMillis + 900_000L, hard.dueMillis)
        val back = fsrs.review(lapsed, Rating.GOOD, lapsed.dueMillis)
        assertEquals(CardState.REVIEW, back.state)
        assertEquals(1, back.lapses)
        assertEquals(4, back.reps)
    }

    @Test
    fun maximumIntervalClamps() {
        val fsrs = Fsrs(maximumIntervalDays = 30, enableFuzz = false)
        val st = SrsState(state = CardState.REVIEW, stability = 500.0, difficulty = 3.0, lastReviewMillis = t0)
        val next = fsrs.review(st, Rating.EASY, t0 + 400 * day)
        assertEquals(30, next.scheduledDays)
    }

    @Test
    fun fuzzIsDeterministicAndBounded() {
        val fuzzed = Fsrs(enableFuzz = true)
        val plain = Fsrs(enableFuzz = false)
        var sawDifferent = false
        for (s in doubleArrayOf(3.0, 8.0, 25.0, 120.0, 900.0)) {
            for (k in 0 until 20) {
                val now = t0 + (s * day).toLong() + k * 3_600_000L
                val st = SrsState(state = CardState.REVIEW, stability = s, difficulty = 5.0, lastReviewMillis = t0, reps = 3)
                val a = fuzzed.review(st, Rating.GOOD, now)
                val b = fuzzed.review(st, Rating.GOOD, now)
                assertEquals(a, b)
                val base = plain.review(st, Rating.GOOD, now).scheduledDays
                assertEquals(a.stability, plain.review(st, Rating.GOOD, now).stability, 0.0)
                val bound = 1.0 + 0.15 * 4.5 + 0.1 * 13 + 0.05 * max(0.0, base - 20.0) + 1
                assertTrue("base=$base fuzzed=${a.scheduledDays}", abs(a.scheduledDays - base) <= bound)
                assertTrue(a.scheduledDays >= 2)
                assertEquals(now + a.scheduledDays * day, a.dueMillis)
                if (a.scheduledDays != base) sawDifferent = true
            }
        }
        assertTrue("fuzz never changed an interval", sawDifferent)
        // Learning steps and short intervals are never fuzzed.
        for (r in listOf(Rating.AGAIN, Rating.HARD, Rating.GOOD)) {
            assertEquals(plain.review(SrsState(), r, t0), fuzzed.review(SrsState(), r, t0))
        }
    }
}
