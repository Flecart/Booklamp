package dev.flecart.reading.model

enum class Rating(val value: Int) { AGAIN(1), HARD(2), GOOD(3), EASY(4) }

enum class CardState { NEW, LEARNING, REVIEW, RELEARNING }

/** FSRS memory state of one card. Times are epoch millis. */
data class SrsState(
    val state: CardState = CardState.NEW,
    val stability: Double = 0.0,
    val difficulty: Double = 0.0,
    val dueMillis: Long = 0L,
    val lastReviewMillis: Long? = null,
    val reps: Int = 0,
    val lapses: Int = 0,
    val scheduledDays: Int = 0,
    val learningStep: Int = 0,
)

enum class CardType {
    WORD_IN_CONTEXT,   // highlighted word in its source sentence -> meaning + pinyin
    CLOZE,             // source sentence with the word blanked -> produce the word
    AUDIO,             // hear the word (TTS) -> meaning
    MEANING_TO_WORD,   // definition -> write the word
    USE_IT,            // write your own sentence with the word (AI-graded)
}
