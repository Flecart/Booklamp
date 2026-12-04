package dev.flecart.reading.data.repo

import android.util.Log
import androidx.room.withTransaction
import dev.flecart.reading.ai.ChapterTerms
import dev.flecart.reading.data.db.AiTermPassEntity
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.BookTermEntity
import dev.flecart.reading.data.db.MinedBookEntity
import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.Lexicon
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import dev.flecart.reading.text.BookLexicon
import dev.flecart.reading.text.NameMiner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Book terms live in Room (book_terms, plus mined_books / ai_term_passes so each pass runs once).
 * Passes only ever add terms: an existing term keeps its text and kind, and an AI pass may only fill
 * in its missing pinyin or gloss.
 *
 * [prompt] and [parse] default to [ChapterTerms]; tests replace them.
 */
class BookLexiconRepositoryImpl(
    private val db: AppDatabase,
    private val dictionary: DictionaryRepository,
    private val ai: AiGateway,
    private val prompt: (bookTitle: String, chapterTitle: String, chapterText: String, knownTerms: List<String>) -> String =
        ChapterTerms::system,
    private val parse: (String) -> List<BookTerm> = ChapterTerms::parse,
    private val clock: () -> Long = System::currentTimeMillis,
) : BookLexiconRepository {

    private val books = db.books()
    private val dao = db.bookTerms()
    private val cache = ConcurrentHashMap<Long, CachedLexicon>()
    /** One mining run at a time, so concurrent callers never mine a book twice. */
    private val miningMutex = Mutex()
    /** One AI pass per (book, chapter) at a time; passes over different chapters run side by side. */
    private val aiLocks = ConcurrentHashMap<Pair<Long, Int>, Mutex>()

    private class CachedLexicon(val terms: List<BookTerm>, val lexicon: BookLexicon)

    override fun terms(bookId: Long): Flow<List<BookTerm>> = dao.terms(bookId).map { rows -> rows.map { it.toModel() } }

    override suspend fun lexicon(bookId: Long): BookLexicon {
        val terms = dao.termsOnce(bookId).map { it.toModel() }
        cache[bookId]?.takeIf { it.terms == terms }?.let { return it.lexicon }
        return BookLexicon(dictionary.lexicon(), terms).also { cache[bookId] = CachedLexicon(terms, it) }
    }

    /** Cancellation still propagates; any other failure is logged, and the next call tries again. */
    override suspend fun ensureMined(bookId: Long) {
        try {
            miningMutex.withLock {
                if (dao.isMined(bookId) || books.book(bookId) == null) return
                val chapters = books.chapterHeaders(bookId).mapNotNull { books.chapter(bookId, it.index)?.text }
                val lexicon = dictionary.lexicon()
                val mined = withContext(Dispatchers.Default) { NameMiner.mine(chapters, lexicon) }
                db.withTransaction {
                    dao.insertIgnore(mined.map { it.toEntity(bookId) })
                    dao.markMined(MinedBookEntity(bookId, clock()))
                }
                Log.i(TAG, "Mined ${mined.size} terms in book $bookId")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Mining book $bookId failed", e)
        }
    }

    override suspend fun discoverWithAi(bookId: Long, chapterIndex: Int): Result<Int> = try {
        aiLocks.getOrPut(bookId to chapterIndex) { Mutex() }.withLock {
            if (dao.hasAiPass(bookId, chapterIndex)) return@withLock Result.success(0)
            val book = books.book(bookId) ?: throw NoSuchElementException("No book $bookId")
            val chapter = books.chapter(bookId, chapterIndex)
                ?: throw NoSuchElementException("No chapter $chapterIndex in book $bookId")
            val known = dao.termsOnce(bookId).map { it.text }
            val system = prompt(book.title, chapter.title, chapter.text.capped(MAX_PROMPT_CHARS), known)
            val reply = ai.complete(system, listOf(ChatMessage(ChatRole.USER, USER_REQUEST))).getOrThrow()
            check(reply.isNotBlank()) { "Empty reply from the AI" }
            val terms = parse(reply)
            // A reply with no list at all (a proxy error page, a refusal) is not a "nothing new" answer.
            check(terms.isNotEmpty() || '[' in reply) { "AI reply has no term list: ${reply.take(80)}" }
            val lexicon = dictionary.lexicon()
            val found = terms.filter { it.isUsefulIn(chapter.text, lexicon) }.distinctBy { it.text }
            val added = db.withTransaction {
                val rowIds = dao.insertIgnore(found.map { it.toEntity(bookId) })
                found.zip(rowIds).filter { (_, rowId) -> rowId == -1L }
                    .forEach { (term, _) -> dao.fillMissing(bookId, term.text, term.pinyin, term.gloss) }
                dao.markAiPass(AiTermPassEntity(bookId, chapterIndex, clock()))
                rowIds.count { it != -1L }
            }
            Result.success(added)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "AI term pass for book $bookId chapter $chapterIndex failed", e)
        Result.failure(e)
    }

    private companion object {
        const val TAG = "BookLexicon"
        /** Chapter text sent to the AI; the start of a long chapter still introduces its main characters. */
        const val MAX_PROMPT_CHARS = 8_000
        const val USER_REQUEST = "List the terms of this chapter."

        fun BookTermEntity.toModel() = BookTerm(text, TermKind.valueOf(kind), TermSource.valueOf(source), pinyin, gloss)

        fun BookTerm.toEntity(bookId: Long) = BookTermEntity(bookId, text, kind.name, source.name, pinyin, gloss)

        /**
         * Whether an AI-found term may join the book: at least 2 characters and literally in the chapter.
         * A dictionary word only changes segmentation as a term, so it is kept only as a name used at
         * least twice (a character called 白露, say); an idiom or term the dictionary already has adds nothing.
         */
        fun BookTerm.isUsefulIn(chapterText: String, dictionary: Lexicon): Boolean {
            if (text.codePointCount(0, text.length) < 2 || text !in chapterText) return false
            return !dictionary.contains(text) || (isName && chapterText.occurrences(text) >= 2)
        }

        /** The first [max] chars, without splitting a surrogate pair. */
        fun String.capped(max: Int): String =
            if (length <= max) this else take(if (Character.isHighSurrogate(this[max - 1])) max - 1 else max)

        fun String.occurrences(word: String): Int {
            var count = 0
            var at = indexOf(word)
            while (at >= 0) {
                count++
                at = indexOf(word, at + word.length)
            }
            return count
        }
    }
}
