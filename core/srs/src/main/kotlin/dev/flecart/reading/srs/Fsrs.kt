package dev.flecart.reading.srs

import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SrsState

/**
 * CONTRACT (frozen): FSRS-5 scheduler (same math as open-spaced-repetition py-fsrs / fsrs4anki v5),
 * default 19 weights, learning steps 1m,10m; relearning step 10m; fuzz disabled when [enableFuzz]=false
 * (tests use false). Pure function of inputs: no clock reads, no randomness unless fuzz on with seeded RNG.
 */
class Fsrs(
    val weights: DoubleArray = DEFAULT_WEIGHTS,
    val desiredRetention: Double = 0.9,
    val maximumIntervalDays: Int = 36500,
    val enableFuzz: Boolean = true,
) {
    fun review(state: SrsState, rating: Rating, nowMillis: Long): SrsState = TODO("Wave 1: :core:srs agent")

    /** Probability of recall at [nowMillis] (1.0 for NEW cards). */
    fun retrievability(state: SrsState, nowMillis: Long): Double = TODO("Wave 1: :core:srs agent")

    /** Next state for each rating, for showing intervals on the buttons. */
    fun preview(state: SrsState, nowMillis: Long): Map<Rating, SrsState> =
        Rating.entries.associateWith { review(state, it, nowMillis) }

    companion object {
        val DEFAULT_WEIGHTS = doubleArrayOf(
            0.40255, 1.18385, 3.173, 15.69105, 7.1949, 0.5345, 1.4604, 0.0046, 1.54575, 0.1192,
            1.01925, 1.9395, 0.11, 0.29605, 2.2698, 0.2315, 2.9898, 0.51655, 0.6621,
        )
    }
}
