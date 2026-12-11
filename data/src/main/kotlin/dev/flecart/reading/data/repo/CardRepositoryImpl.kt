package dev.flecart.reading.data.repo

import androidx.room.withTransaction
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.CardEntity
import dev.flecart.reading.data.db.ReviewLogEntity
import dev.flecart.reading.data.db.WordEntity
import dev.flecart.reading.model.CardState
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SrsState
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.srs.Fsrs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Scheduling function: (current state, rating, now) -> next state. Production: [Fsrs.review]. */
typealias Scheduler = (SrsState, Rating, Long) -> SrsState

class CardRepositoryImpl(
    private val db: AppDatabase,
    private val scheduler: Scheduler = Fsrs()::review,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : CardRepository {

    private val cards = db.cards()
    private val words = db.words()

    override suspend fun addCardsForWord(word: String, sentence: String?, bookId: Long?, chapterIndex: Int?) {
        val now = clock()
        val wanted = defaultCardTypes(sentence).filter { it != CardType.USE_IT }
        db.withTransaction {
            val existing = cards.typesForWord(word).toSet()
            for (type in wanted) {
                if (type.name in existing) continue
                // Every card keeps the source sentence (shown as context after answering).
                cards.insert(
                    SrsState(dueMillis = now).toEntity(
                        word = word, type = type, sentence = sentence,
                        bookId = bookId, chapterIndex = chapterIndex, createdAt = now,
                    )
                )
            }
            words.insertIgnore(WordEntity(word = word, status = WordStatus.LEARNING.name, firstSeenBookId = bookId,
                firstSeenSentence = sentence, updatedAtMillis = now))
            words.setStatus(word, WordStatus.LEARNING.name, now)
        }
    }

    override suspend fun dueCards(nowMillis: Long, limit: Int): List<Card> = cards.due(nowMillis, limit).map { it.toCard() }

    override fun dueCount(nowMillis: Long): Flow<Int> = cards.dueCount(nowMillis)

    override suspend fun review(cardId: Long, rating: Rating, nowMillis: Long, answer: String?, aiFeedback: String?): Card {
        val current = cards.card(cardId) ?: throw NoSuchElementException("No card $cardId")
        val before = current.toSrs()
        val after = scheduler(before, rating, nowMillis)
        val elapsedDays = before.lastReviewMillis?.let { (nowMillis - it).coerceAtLeast(0L) / DAY_MS.toDouble() } ?: 0.0
        val updated = current.withSrs(after)
        db.withTransaction {
            cards.update(updated)
            cards.insertLog(
                ReviewLogEntity(cardId = cardId, rating = rating.value, reviewedAtMillis = nowMillis,
                    elapsedDays = elapsedDays, scheduledDays = after.scheduledDays, answer = answer, aiFeedback = aiFeedback)
            )
            // Legacy USE_IT rows are ignored: they are never reviewed any more.
            val all = cards.cardsForWord(current.word).filter { !it.suspended && it.type != CardType.USE_IT.name }
            if (all.isNotEmpty() && all.all { it.stability >= KNOWN_STABILITY_DAYS }) {
                words.insertIgnore(WordEntity(word = current.word, status = WordStatus.KNOWN.name, updatedAtMillis = nowMillis))
                words.setStatus(current.word, WordStatus.KNOWN.name, nowMillis)
            }
        }
        return updated.toCard()
    }

    override suspend fun useItCandidates(limit: Int): List<String> =
        cards.wordsWithMinStability(USE_IT_STABILITY_DAYS, limit)

    override suspend fun reviewsPerDay(days: Int, nowMillis: Long): List<Pair<Long, Int>> {
        if (days <= 0) return emptyList()
        val z = zone()
        val today = Instant.ofEpochMilli(nowMillis).atZone(z).toLocalDate()
        val dayStarts = (days - 1 downTo 0).map { today.minusDays(it.toLong()).atStartOfDay(z).toInstant().toEpochMilli() }
        val end = today.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
        val counts = cards.reviewTimes(dayStarts.first(), end)
            .groupingBy { Instant.ofEpochMilli(it).atZone(z).toLocalDate() }
            .eachCount()
        return dayStarts.map { start ->
            val date: LocalDate = Instant.ofEpochMilli(start).atZone(z).toLocalDate()
            start to (counts[date] ?: 0)
        }
    }

    companion object {
        const val KNOWN_STABILITY_DAYS = 21.0
        const val USE_IT_STABILITY_DAYS = 7.0
        private const val STREAK_WINDOW_DAYS = 64L
        private const val DAY_MS = 86_400_000L

        fun defaultCardTypes(sentence: String?): List<CardType> = buildList {
            if (!sentence.isNullOrBlank()) { add(CardType.WORD_IN_CONTEXT); add(CardType.CLOZE) }
            add(CardType.AUDIO)
            add(CardType.MEANING_TO_WORD)
        }
    }

    override suspend fun reviewStreak(nowMillis: Long): Int {
        val z = zone()
        val today = Instant.ofEpochMilli(nowMillis).atZone(z).toLocalDate()
        fun LocalDate.startMillis() = atStartOfDay(z).toInstant().toEpochMilli()
        var streak = 0
        var day = today
        var windowEnd = today.plusDays(1).startMillis()
        var first = true
        // Walk back one window of local days at a time until a day without reviews.
        while (true) {
            val windowStart = day.minusDays(STREAK_WINDOW_DAYS - 1)
            val reviewed = cards.reviewTimes(windowStart.startMillis(), windowEnd)
                .mapTo(HashSet()) { Instant.ofEpochMilli(it).atZone(z).toLocalDate() }
            if (first) {
                first = false
                if (today !in reviewed) day = today.minusDays(1)   // today not done yet: streak may still end yesterday
            }
            while (!day.isBefore(windowStart) && day in reviewed) { streak++; day = day.minusDays(1) }
            if (!day.isBefore(windowStart)) return streak
            windowEnd = windowStart.startMillis()
        }
    }

    override suspend fun recordUseIt(word: String, rating: Rating, nowMillis: Long, sentence: String, aiFeedback: String?): Card? {
        val card = cards.cardOfType(word, CardType.MEANING_TO_WORD.name) ?: return null
        return review(card.id, rating, nowMillis, answer = sentence, aiFeedback = aiFeedback)
    }

    override fun dueInReading(untilMillis: Long): Flow<Set<String>> =
        cards.dueWordsInContext(untilMillis, since = clock() - RECENT_MS).map { it.toSet() }

    override suspend fun reviewInReading(word: String, rating: Rating, nowMillis: Long, sentence: String): Card? {
        val card = cards.cardOfType(word, CardType.WORD_IN_CONTEXT.name)?.takeIf { !it.suspended } ?: return null
        return review(card.id, rating, nowMillis, answer = sentence)
    }

    override suspend fun lookedUpInReading(word: String, nowMillis: Long) {
        db.withTransaction {
            val card = cards.cardOfType(word, CardType.WORD_IN_CONTEXT.name) ?: return@withTransaction
            val recent = card.lastReviewMillis?.let { nowMillis - it < RECENT_MS } ?: true
            if (card.suspended || card.state == CardState.NEW.name || card.dueMillis <= nowMillis || recent) return@withTransaction
            cards.update(card.copy(dueMillis = nowMillis))
        }
    }
}

/**
 * "Just seen": a card added or reviewed this recently is not offered for review in the text (its meaning was
 * just shown), and a lookup this soon after a review (e.g. to see the meaning again) does not pull it forward.
 */
private const val RECENT_MS = 12 * 3_600_000L

internal fun CardEntity.toSrs() = SrsState(
    state = runCatching { CardState.valueOf(state) }.getOrDefault(CardState.NEW),
    stability = stability, difficulty = difficulty, dueMillis = dueMillis, lastReviewMillis = lastReviewMillis,
    reps = reps, lapses = lapses, scheduledDays = scheduledDays, learningStep = learningStep,
)

internal fun CardEntity.withSrs(s: SrsState) = copy(
    state = s.state.name, stability = s.stability, difficulty = s.difficulty, dueMillis = s.dueMillis,
    lastReviewMillis = s.lastReviewMillis, reps = s.reps, lapses = s.lapses, scheduledDays = s.scheduledDays,
    learningStep = s.learningStep,
)

internal fun SrsState.toEntity(word: String, type: CardType, sentence: String?, bookId: Long?, chapterIndex: Int?, createdAt: Long) =
    CardEntity(
        word = word, type = type.name, sentence = sentence, bookId = bookId, chapterIndex = chapterIndex,
        state = state.name, stability = stability, difficulty = difficulty, dueMillis = dueMillis,
        lastReviewMillis = lastReviewMillis, reps = reps, lapses = lapses, scheduledDays = scheduledDays,
        learningStep = learningStep, createdAtMillis = createdAt,
    )

internal fun CardEntity.toCard() = Card(
    id = id, word = word, type = runCatching { CardType.valueOf(type) }.getOrDefault(CardType.WORD_IN_CONTEXT),
    sentence = sentence, bookId = bookId, chapterIndex = chapterIndex, srs = toSrs(),
)
