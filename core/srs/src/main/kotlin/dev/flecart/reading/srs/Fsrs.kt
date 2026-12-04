package dev.flecart.reading.srs

import dev.flecart.reading.model.CardState
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SrsState
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * CONTRACT (frozen): FSRS-5 scheduler (same math as open-spaced-repetition py-fsrs / fsrs4anki v5),
 * default 19 weights, learning steps 1m,10m; relearning step 10m; fuzz disabled when [enableFuzz]=false
 * (tests use false). Pure function of inputs: no clock reads, no randomness unless fuzz on with seeded RNG.
 *
 * Implementation notes. This is a line-by-line port of py-fsrs 5.1.3, the last release with FSRS-5 and 19 weights:
 * - py-fsrs has no NEW state: a new card is "Learning, step 0, no stability". Here a [CardState.NEW] card
 *   takes the first-review path (initial stability/difficulty) and leaves as LEARNING, or REVIEW on EASY.
 * - Elapsed time inside [review] is in whole days, floored (Python `timedelta.days`). An elapsed time under
 *   one day uses the same-day short-term formula (w17, w18) in every state; otherwise recall/forget
 *   stability is used with R computed from the floored days. Difficulty updates on every non-first review.
 * - Learning steps (1m, 10m): AGAIN -> step 0 (1m); HARD at step 0 -> 5.5m (mean of the first two steps),
 *   HARD at a later step repeats that step; GOOD advances, GOOD on the last step graduates to REVIEW;
 *   EASY graduates immediately. Relearning (10m): AGAIN -> 10m, HARD -> 15m (1.5x), GOOD/EASY -> REVIEW.
 *   REVIEW + AGAIN -> RELEARNING (step 0) and counts a lapse.
 * - Review interval = round_half_even(S / FACTOR * (desiredRetention^(1/DECAY) - 1)) days, clamped to
 *   [1, maximumIntervalDays]; due = now + interval exactly (no day-boundary snapping).
 * - Fields py-fsrs lacks: [SrsState.reps] counts every review, [SrsState.lapses] counts REVIEW->AGAIN,
 *   [SrsState.scheduledDays] is the day interval (0 for minute steps), [SrsState.learningStep] is 0 in REVIEW.
 * - Fuzz applies only when the resulting state is REVIEW and the interval is >= 3 days. It uses the py-fsrs
 *   fuzz ranges, with a [Random] seeded from the card state, the rating and the review time, so it is deterministic.
 */
class Fsrs(
    val weights: DoubleArray = DEFAULT_WEIGHTS,
    val desiredRetention: Double = 0.9,
    val maximumIntervalDays: Int = 36500,
    val enableFuzz: Boolean = true,
) {
    init {
        require(weights.size == 19) { "FSRS-5 needs 19 weights, got ${weights.size}" }
        require(desiredRetention > 0.0 && desiredRetention < 1.0) { "desiredRetention must be in (0, 1)" }
        require(maximumIntervalDays >= 1) { "maximumIntervalDays must be >= 1" }
    }

    fun review(state: SrsState, rating: Rating, nowMillis: Long): SrsState {
        val r = rating.value
        val elapsedDays: Long? = state.lastReviewMillis?.let { Math.floorDiv(nowMillis - it, DAY_MS) }

        val s: Double
        val d: Double
        if (state.state == CardState.NEW) {
            s = initialStability(r)
            d = initialDifficulty(r)
        } else {
            s = if (elapsedDays != null && elapsedDays < 1) {
                shortTermStability(state.stability, r)
            } else {
                val ret = forgettingCurve(max(0L, elapsedDays ?: 0L).toDouble(), state.stability)
                if (rating == Rating.AGAIN) forgetStability(state.difficulty, state.stability, ret)
                else recallStability(state.difficulty, state.stability, ret, r)
            }
            d = nextDifficulty(state.difficulty, r)
        }

        var newState = CardState.REVIEW
        var step = 0
        var intervalMs = 0L
        var scheduledDays = 0
        var lapses = state.lapses

        fun graduate() {
            newState = CardState.REVIEW
            step = 0
            scheduledDays = nextIntervalDays(s)
            intervalMs = scheduledDays * DAY_MS
        }

        when (state.state) {
            CardState.NEW, CardState.LEARNING, CardState.RELEARNING -> {
                val steps = if (state.state == CardState.RELEARNING) RELEARNING_STEPS_MS else LEARNING_STEPS_MS
                newState = if (state.state == CardState.NEW) CardState.LEARNING else state.state
                step = if (state.state == CardState.NEW) 0 else state.learningStep
                if (steps.isEmpty() || (step >= steps.size && rating != Rating.AGAIN)) {
                    graduate()
                } else {
                    when (rating) {
                        Rating.AGAIN -> {
                            step = 0
                            intervalMs = steps[0]
                        }
                        Rating.HARD -> intervalMs = when {
                            step == 0 && steps.size == 1 -> steps[0] * 3 / 2
                            step == 0 -> (steps[0] + steps[1]) / 2
                            else -> steps[step]
                        }
                        Rating.GOOD -> if (step + 1 >= steps.size) {
                            graduate()
                        } else {
                            step += 1
                            intervalMs = steps[step]
                        }
                        Rating.EASY -> graduate()
                    }
                }
            }
            CardState.REVIEW -> {
                if (rating == Rating.AGAIN && RELEARNING_STEPS_MS.isNotEmpty()) {
                    lapses += 1
                    newState = CardState.RELEARNING
                    step = 0
                    intervalMs = RELEARNING_STEPS_MS[0]
                } else {
                    if (rating == Rating.AGAIN) lapses += 1
                    graduate()
                }
            }
        }

        if (enableFuzz && newState == CardState.REVIEW && scheduledDays >= 3) {
            scheduledDays = fuzzedIntervalDays(scheduledDays, fuzzSeed(state, rating, nowMillis))
            intervalMs = scheduledDays * DAY_MS
        }

        return SrsState(
            state = newState,
            stability = s,
            difficulty = d,
            dueMillis = nowMillis + intervalMs,
            lastReviewMillis = nowMillis,
            reps = state.reps + 1,
            lapses = lapses,
            scheduledDays = scheduledDays,
            learningStep = step,
        )
    }

    /**
     * Probability of recall at [nowMillis] (1.0 for NEW cards).
     *
     * Uses fractional elapsed days so the value decays smoothly for display. At whole-day offsets it equals
     * py-fsrs `Card.get_retrievability`. ([review] itself uses floored days, as py-fsrs does.)
     */
    fun retrievability(state: SrsState, nowMillis: Long): Double {
        val last = state.lastReviewMillis
        if (state.state == CardState.NEW || last == null || state.stability <= 0.0) return 1.0
        val elapsed = max(0L, nowMillis - last).toDouble() / DAY_MS
        return forgettingCurve(elapsed, state.stability)
    }

    /** Next state for each rating, for showing intervals on the buttons. */
    fun preview(state: SrsState, nowMillis: Long): Map<Rating, SrsState> =
        Rating.entries.associateWith { review(state, it, nowMillis) }

    // ---- FSRS-5 formulas -------------------------------------------------------------------------

    private fun w(i: Int) = weights[i]

    private fun clampDifficulty(d: Double) = min(max(d, 1.0), 10.0)

    private fun initialStability(r: Int) = max(w(r - 1), 0.1)

    private fun initialDifficulty(r: Int) = clampDifficulty(w(4) - exp(w(5) * (r - 1)) + 1)

    private fun forgettingCurve(elapsedDays: Double, stability: Double) =
        (1 + FACTOR * elapsedDays / stability).pow(DECAY)

    private fun nextIntervalDays(stability: Double): Int {
        val raw = (stability / FACTOR) * (desiredRetention.pow(1 / DECAY) - 1)
        val rounded = Math.rint(raw) // Python round(): half to even
        return min(max(rounded, 1.0), maximumIntervalDays.toDouble()).toInt()
    }

    private fun shortTermStability(s: Double, r: Int) = s * exp(w(17) * (r - 3 + w(18)))

    private fun nextDifficulty(d: Double, r: Int): Double {
        val delta = -(w(6) * (r - 3))
        val damped = d + (10.0 - d) * delta / 9.0
        val reverted = w(7) * initialDifficulty(Rating.EASY.value) + (1 - w(7)) * damped
        return clampDifficulty(reverted)
    }

    private fun forgetStability(d: Double, s: Double, ret: Double): Double {
        val longTerm = w(11) * d.pow(-w(12)) * ((s + 1).pow(w(13)) - 1) * exp((1 - ret) * w(14))
        val shortTerm = s / exp(w(17) * w(18))
        return min(longTerm, shortTerm)
    }

    private fun recallStability(d: Double, s: Double, ret: Double, r: Int): Double {
        val hardPenalty = if (r == Rating.HARD.value) w(15) else 1.0
        val easyBonus = if (r == Rating.EASY.value) w(16) else 1.0
        return s * (1 + exp(w(8)) * (11 - d) * s.pow(-w(9)) * (exp((1 - ret) * w(10)) - 1) * hardPenalty * easyBonus)
    }

    // ---- fuzz ------------------------------------------------------------------------------------

    private fun fuzzSeed(state: SrsState, rating: Rating, nowMillis: Long): Long {
        var h = 1125899906842597L
        for (v in longArrayOf(
            state.stability.toRawBits(), state.difficulty.toRawBits(), state.reps.toLong(),
            state.lapses.toLong(), state.lastReviewMillis ?: -1L, rating.value.toLong(), nowMillis,
        )) h = 31 * h + v
        return h
    }

    private fun fuzzedIntervalDays(intervalDays: Int, seed: Long): Int {
        var delta = 1.0
        for ((start, end, factor) in FUZZ_RANGES) {
            delta += factor * max(min(intervalDays.toDouble(), end) - start, 0.0)
        }
        var minIvl = max(2, Math.rint(intervalDays - delta).toInt())
        val maxIvl = min(Math.rint(intervalDays + delta).toInt(), maximumIntervalDays)
        minIvl = min(minIvl, maxIvl)
        val fuzzed = Random(seed).nextDouble() * (maxIvl - minIvl + 1) + minIvl
        return min(Math.rint(fuzzed).toInt(), maxIvl)
    }

    companion object {
        /** FSRS-5 defaults (identical to py-fsrs 5.1.3 DEFAULT_PARAMETERS). */
        val DEFAULT_WEIGHTS = doubleArrayOf(
            0.40255, 1.18385, 3.173, 15.69105, 7.1949, 0.5345, 1.4604, 0.0046, 1.54575, 0.1192,
            1.01925, 1.9395, 0.11, 0.29605, 2.2698, 0.2315, 2.9898, 0.51655, 0.6621,
        )

        private const val DECAY = -0.5

        /** 0.9^(1/DECAY) - 1 = 19/81, so that R(t = S) = 0.9. */
        private val FACTOR: Double = 0.9.pow(1 / DECAY) - 1

        private const val DAY_MS = 86_400_000L
        private val LEARNING_STEPS_MS = longArrayOf(60_000L, 600_000L)
        private val RELEARNING_STEPS_MS = longArrayOf(600_000L)

        private val FUZZ_RANGES = listOf(
            Triple(2.5, 7.0, 0.15),
            Triple(7.0, 20.0, 0.1),
            Triple(20.0, Double.POSITIVE_INFINITY, 0.05),
        )
    }
}
