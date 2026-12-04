package dev.flecart.reading.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/* CONTRACT (frozen schema v1). Imported books are copied into app storage; chapters stored as text. */

@Entity(tableName = "books")
data class BookEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val author: String?,
    val language: String?,
    val description: String?,
    val coverPath: String?,        // file in app storage, or null
    val chapterCount: Int,
    val addedAtMillis: Long,
)

@Entity(
    tableName = "chapters",
    foreignKeys = [ForeignKey(entity = BookEntity::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["bookId", "index"], unique = true)],
)
data class ChapterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long,
    val index: Int,
    val title: String,
    val text: String,              // paragraphs joined with "\n"
)

@Entity(tableName = "reading_positions")
data class ReadingPositionEntity(
    @PrimaryKey val bookId: Long,
    val chapterIndex: Int,
    val paragraphIndex: Int,
    val updatedAtMillis: Long,
)

/** One row per Chinese word the learner has interacted with or that appears in imported books. */
@Entity(tableName = "words")
data class WordEntity(
    @PrimaryKey val word: String,  // simplified headword
    val status: String,            // WordStatus.name
    val encounters: Int = 0,       // times seen while reading
    val lookups: Int = 0,          // times tapped
    val firstSeenBookId: Long? = null,
    val firstSeenSentence: String? = null,
    val updatedAtMillis: Long,
)

@Entity(
    tableName = "cards",
    indices = [Index("dueMillis"), Index("word")],
)
data class CardEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val word: String,
    val type: String,              // CardType.name
    val sentence: String?,         // source sentence (context) if any
    val bookId: Long?,
    val chapterIndex: Int?,
    // FSRS state (mirrors model.SrsState)
    val state: String,             // CardState.name
    val stability: Double,
    val difficulty: Double,
    val dueMillis: Long,
    val lastReviewMillis: Long?,
    val reps: Int,
    val lapses: Int,
    val scheduledDays: Int,
    val learningStep: Int,
    val createdAtMillis: Long,
    val suspended: Boolean = false,
)

@Entity(tableName = "review_logs", indices = [Index("cardId")])
data class ReviewLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val cardId: Long,
    val rating: Int,
    val reviewedAtMillis: Long,
    val elapsedDays: Double,
    val scheduledDays: Int,
    val answer: String? = null,    // user's typed answer / sentence for USE_IT cards
    val aiFeedback: String? = null,
)

@Entity(tableName = "tutor_sessions")
data class TutorSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mode: String,              // "CHAPTER_TALK" | "USE_IT" | "EXPLAIN"
    val bookId: Long?,
    val chapterIndex: Int?,
    val skillMapJson: String?,
    val transcriptJson: String,    // list of ChatMessage
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

/* Schema v2 (Wave 4): per-book lexicon. Rows go with their book (ON DELETE CASCADE). */

/** A book-specific term ([dev.flecart.reading.model.BookTerm]); one row per (book, text). */
@Entity(
    tableName = "book_terms",
    primaryKeys = ["bookId", "text"],
    foreignKeys = [ForeignKey(entity = BookEntity::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
)
data class BookTermEntity(
    val bookId: Long,
    val text: String,
    val kind: String,              // TermKind.name
    val source: String,            // TermSource.name
    val pinyin: String?,
    val gloss: String?,
)

/** Present once the whole book has been mined for names (NameMiner). */
@Entity(
    tableName = "mined_books",
    foreignKeys = [ForeignKey(entity = BookEntity::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
)
data class MinedBookEntity(
    @PrimaryKey val bookId: Long,
    val minedAtMillis: Long,
)

/** Present once the AI term pass over a chapter has succeeded. */
@Entity(
    tableName = "ai_term_passes",
    primaryKeys = ["bookId", "chapterIndex"],
    foreignKeys = [ForeignKey(entity = BookEntity::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
)
data class AiTermPassEntity(
    val bookId: Long,
    val chapterIndex: Int,
    val doneAtMillis: Long,
)
