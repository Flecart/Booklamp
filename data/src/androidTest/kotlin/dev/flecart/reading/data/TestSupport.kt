package dev.flecart.reading.data

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.model.CardState
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SrsState

val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

fun inMemoryDb(): AppDatabase =
    Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()

const val DAY = 86_400_000L

/** Deterministic stand-in for FSRS: AGAIN -> 0.5d, HARD -> 3d, GOOD -> 10d, EASY -> 30d stability. */
fun fakeScheduler(state: SrsState, rating: Rating, now: Long): SrsState {
    val stability = when (rating) { Rating.AGAIN -> 0.5; Rating.HARD -> 3.0; Rating.GOOD -> 10.0; Rating.EASY -> 30.0 }
    val days = stability.toInt().coerceAtLeast(1)
    return state.copy(
        state = if (rating == Rating.AGAIN) CardState.RELEARNING else CardState.REVIEW,
        stability = stability, difficulty = 5.0, dueMillis = now + days * DAY, lastReviewMillis = now,
        reps = state.reps + 1, lapses = state.lapses + if (rating == Rating.AGAIN) 1 else 0, scheduledDays = days,
    )
}
