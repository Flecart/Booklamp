package dev.flecart.reading.feature.review

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.flecart.reading.data.repo.Card
import dev.flecart.reading.data.repo.CardRepository
import dev.flecart.reading.model.Rating
import kotlin.coroutines.cancellation.CancellationException

/** Snapshot of the session for the UI (SessionQueue itself is not observable). */
@Immutable
internal data class SessionView(
    val loading: Boolean = true,
    val current: Card? = null,
    val presentation: Int = 0,
    val remaining: Int = 0,
    val progress: Float = 0f,
    val reviewed: Int = 0,
    val again: Int = 0,
    val skipped: Int = 0,
    val busy: Boolean = false,
    val error: String? = null,
)

/** Drives one review session: loads due cards, applies ratings via [cards], keeps the queue. */
internal class ReviewSessionState(private val cards: CardRepository, private val clock: () -> Long) {
    private var queue: SessionQueue? = null

    var view by mutableStateOf(SessionView())
        private set

    fun now(): Long = clock()

    suspend fun load() {
        if (queue != null) return
        val due = try {
            cards.dueCards(clock(), SESSION_CAP)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            view = SessionView(loading = false, error = "Could not load cards: ${e.message ?: e.javaClass.simpleName}")
            return
        }
        queue = SessionQueue(due)
        publish()
    }

    /** Rates the current card at [nowMillis] (the time its interval preview was computed). */
    suspend fun rate(rating: Rating, nowMillis: Long, answer: String?) {
        val q = queue ?: return
        val card = q.current ?: return
        if (view.busy) return
        view = view.copy(busy = true, error = null)
        try {
            val updated = cards.review(card.id, rating, nowMillis, answer?.takeIf { it.isNotBlank() })
            q.rated(updated, rating == Rating.AGAIN, nowMillis)
            publish()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            view = view.copy(busy = false, error = "Could not save the review: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun skip() {
        val q = queue ?: return
        if (view.busy) return
        q.skip()
        publish()
    }

    private fun publish() {
        val q = queue ?: return
        view = SessionView(
            loading = false,
            current = q.current,
            presentation = q.presentation,
            remaining = q.remaining,
            progress = q.progress,
            reviewed = q.reviewed,
            again = q.again,
            skipped = q.skipped,
        )
    }
}
