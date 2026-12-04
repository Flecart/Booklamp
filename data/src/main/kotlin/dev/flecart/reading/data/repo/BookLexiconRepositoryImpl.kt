package dev.flecart.reading.data.repo

import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.text.BookLexicon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Wave 4 placeholder: no terms yet. Replaced by the real implementation (Room table, mining, AI pass). */
class BookLexiconRepositoryImpl(private val dictionary: DictionaryRepository) : BookLexiconRepository {
    override fun terms(bookId: Long): Flow<List<BookTerm>> = flowOf(emptyList())
    override suspend fun lexicon(bookId: Long): BookLexicon = BookLexicon(dictionary.lexicon(), emptyList())
    override suspend fun ensureMined(bookId: Long) = Unit
    override suspend fun discoverWithAi(bookId: Long, chapterIndex: Int): Result<Int> =
        Result.failure(UnsupportedOperationException("not implemented yet"))
}
