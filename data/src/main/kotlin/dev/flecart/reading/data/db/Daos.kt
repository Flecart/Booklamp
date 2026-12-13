package dev.flecart.reading.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Book row joined with its reading position (for the library list). */
data class BookWithPosition(
    val id: Long,
    val title: String,
    val author: String?,
    val coverPath: String?,
    val chapterCount: Int,
    val currentChapter: Int,
)

/** (chapterIndex, title) projection, used to list chapters without loading their text. */
data class ChapterHeader(val index: Int, val title: String)

@Dao
interface BookDao {
    @Insert
    suspend fun insertBook(book: BookEntity): Long

    @Insert
    suspend fun insertChapters(chapters: List<ChapterEntity>)

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun book(id: Long): BookEntity?

    @Query(
        """SELECT b.id, b.title, b.author, b.coverPath, b.chapterCount,
                  COALESCE(p.chapterIndex, 0) AS currentChapter
           FROM books b LEFT JOIN reading_positions p ON p.bookId = b.id
           ORDER BY COALESCE(p.updatedAtMillis, b.addedAtMillis) DESC, b.id DESC"""
    )
    fun booksWithPosition(): Flow<List<BookWithPosition>>

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun deleteBook(id: Long)

    @Query("SELECT `index`, title FROM chapters WHERE bookId = :bookId ORDER BY `index`")
    suspend fun chapterHeaders(bookId: Long): List<ChapterHeader>

    @Query("SELECT * FROM chapters WHERE bookId = :bookId AND `index` = :index")
    suspend fun chapter(bookId: Long, index: Int): ChapterEntity?

    @Query("SELECT * FROM reading_positions WHERE bookId = :bookId")
    suspend fun position(bookId: Long): ReadingPositionEntity?

    @Upsert
    suspend fun upsertPosition(position: ReadingPositionEntity)

    @Query("SELECT * FROM books ORDER BY id")
    suspend fun allBooks(): List<BookEntity>

    @Query("SELECT * FROM reading_positions")
    suspend fun allPositions(): List<ReadingPositionEntity>

    @Query("DELETE FROM reading_positions WHERE bookId = :bookId")
    suspend fun deletePosition(bookId: Long)
}

@Dao
interface WordDao {
    @Query("SELECT * FROM words WHERE word = :word")
    suspend fun word(word: String): WordEntity?

    @Query("SELECT * FROM words")
    fun all(): Flow<List<WordEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(word: WordEntity): Long

    /** Inserts rows whose word is not present yet; returns the rowid per row, -1 where it already existed. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(words: List<WordEntity>): List<Long>

    /** Sets [status] on those of [words] whose current status is [fromStatus]; returns rows changed. */
    @Query("UPDATE words SET status = :status, updatedAtMillis = :now WHERE status = :fromStatus AND word IN (:words)")
    suspend fun setStatusWhere(words: List<String>, fromStatus: String, status: String, now: Long): Int

    @Upsert
    suspend fun upsert(word: WordEntity)

    @Query("UPDATE words SET status = :status, updatedAtMillis = :now WHERE word = :word")
    suspend fun setStatus(word: String, status: String, now: Long)

    // updatedAtMillis is "status last changed" (sync merges statuses by it), so counters leave it alone.
    @Query("UPDATE words SET encounters = encounters + 1 WHERE word = :word")
    suspend fun incrementEncounters(word: String)

    @Query(
        """UPDATE words SET lookups = lookups + 1,
               firstSeenSentence = COALESCE(firstSeenSentence, :sentence),
               firstSeenBookId = COALESCE(firstSeenBookId, :bookId)
           WHERE word = :word"""
    )
    suspend fun recordLookup(word: String, sentence: String?, bookId: Long?)

    /** Words worth carrying to another phone: judged ones (not NEW) and looked-up ones. */
    @Query("SELECT * FROM words WHERE status != 'NEW' OR lookups > 0 ORDER BY word")
    suspend fun exchangeable(): List<WordEntity>

    @Query("SELECT * FROM words WHERE word IN (:words)")
    suspend fun words(words: List<String>): List<WordEntity>

    @Query("SELECT COUNT(*) FROM words WHERE status = :status")
    fun countWithStatus(status: String): Flow<Int>
}

@Dao
interface CardDao {
    @Insert
    suspend fun insert(card: CardEntity): Long

    @Update
    suspend fun update(card: CardEntity)

    @Query("SELECT * FROM cards WHERE id = :id")
    suspend fun card(id: Long): CardEntity?

    @Query("SELECT * FROM cards WHERE word = :word")
    suspend fun cardsForWord(word: String): List<CardEntity>

    @Query("SELECT type FROM cards WHERE word = :word")
    suspend fun typesForWord(word: String): List<String>

    // Legacy USE_IT rows (USE_IT is no longer a persisted card type) are never scheduled.
    @Query("SELECT * FROM cards WHERE suspended = 0 AND type != 'USE_IT' AND dueMillis <= :now ORDER BY dueMillis, id LIMIT :limit")
    suspend fun due(now: Long, limit: Int): List<CardEntity>

    @Query("SELECT COUNT(*) FROM cards WHERE suspended = 0 AND type != 'USE_IT' AND dueMillis <= :now")
    fun dueCount(now: Long): Flow<Int>

    @Query("SELECT * FROM cards WHERE word = :word AND type = :type ORDER BY id LIMIT 1")
    suspend fun cardOfType(word: String, type: String): CardEntity?

    @Query(
        """SELECT DISTINCT word FROM cards
           WHERE suspended = 0 AND type = 'WORD_IN_CONTEXT' AND dueMillis <= :until
             AND createdAtMillis < :since AND COALESCE(lastReviewMillis, 0) < :since"""
    )
    fun dueWordsInContext(until: Long, since: Long): Flow<List<String>>

    /** Words whose every active non-USE_IT card has stability >= [minStability]; least recently reviewed first. */
    @Query(
        """SELECT word FROM cards
           WHERE suspended = 0 AND type != 'USE_IT'
           GROUP BY word
           HAVING MIN(stability) >= :minStability
           ORDER BY MAX(COALESCE(lastReviewMillis, 0)), word
           LIMIT :limit"""
    )
    suspend fun wordsWithMinStability(minStability: Double, limit: Int): List<String>

    @Query("SELECT * FROM cards ORDER BY id")
    suspend fun all(): List<CardEntity>

    @Query("SELECT * FROM review_logs ORDER BY reviewedAtMillis, id")
    suspend fun allLogs(): List<ReviewLogEntity>

    @Insert
    suspend fun insertLog(log: ReviewLogEntity): Long

    @Query("SELECT * FROM review_logs WHERE cardId = :cardId ORDER BY reviewedAtMillis")
    suspend fun logsForCard(cardId: Long): List<ReviewLogEntity>

    @Query("SELECT reviewedAtMillis FROM review_logs WHERE reviewedAtMillis >= :from AND reviewedAtMillis < :to")
    suspend fun reviewTimes(from: Long, to: Long): List<Long>
}

@Dao
interface TutorDao {
    @Insert
    suspend fun insert(session: TutorSessionEntity): Long

    @Query("SELECT * FROM tutor_sessions WHERE id = :id")
    suspend fun session(id: Long): TutorSessionEntity?
}

@Dao
interface BookTermDao {
    @Query("SELECT * FROM book_terms WHERE bookId = :bookId ORDER BY text")
    fun terms(bookId: Long): Flow<List<BookTermEntity>>

    @Query("SELECT * FROM book_terms WHERE bookId = :bookId ORDER BY text")
    suspend fun termsOnce(bookId: Long): List<BookTermEntity>

    /** Inserts terms whose (bookId, text) is new; returns the rowid per row, -1 where it already existed. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(terms: List<BookTermEntity>): List<Long>

    /** Sets pinyin and gloss of an existing term only where they are still missing. */
    @Query(
        """UPDATE book_terms SET pinyin = COALESCE(pinyin, :pinyin), gloss = COALESCE(gloss, :gloss)
           WHERE bookId = :bookId AND text = :text"""
    )
    suspend fun fillMissing(bookId: Long, text: String, pinyin: String?, gloss: String?)

    @Query("SELECT EXISTS(SELECT 1 FROM mined_books WHERE bookId = :bookId)")
    suspend fun isMined(bookId: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markMined(mined: MinedBookEntity)

    @Query("SELECT EXISTS(SELECT 1 FROM ai_term_passes WHERE bookId = :bookId AND chapterIndex = :chapterIndex)")
    suspend fun hasAiPass(bookId: Long, chapterIndex: Int): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markAiPass(pass: AiTermPassEntity)
}
