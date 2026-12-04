package dev.flecart.reading.data.repo

import androidx.room.withTransaction
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.BookEntity
import dev.flecart.reading.data.db.ChapterEntity
import dev.flecart.reading.data.db.ReadingPositionEntity
import dev.flecart.reading.epub.EpubParser
import dev.flecart.reading.model.ParsedBook
import dev.flecart.reading.model.ParsedChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Books live in [filesDir]/books/<bookId>.epub (copied as <uuid>.epub while parsing, renamed once the id is known
 * so that [deleteBook] can find it), covers in [filesDir]/covers/<uuid>.<ext>.
 */
class LibraryRepositoryImpl(
    private val db: AppDatabase,
    private val filesDir: File,
    private val parse: (File) -> ParsedBook = EpubParser::parse,
    private val clock: () -> Long = System::currentTimeMillis,
) : LibraryRepository {

    private val dao = db.books()
    private val booksDir get() = File(filesDir, "books").apply { mkdirs() }
    private val coversDir get() = File(filesDir, "covers").apply { mkdirs() }

    override fun books(): Flow<List<BookSummary>> = dao.booksWithPosition().map { rows ->
        rows.map { BookSummary(it.id, it.title, it.author, it.coverPath, it.chapterCount, it.currentChapter, coverage = null) }
    }

    override suspend fun importEpub(input: InputStream, displayName: String): Long = withContext(Dispatchers.IO) {
        val uuid = UUID.randomUUID().toString()
        val tmp = File(booksDir, "$uuid.epub")
        var coverFile: File? = null
        try {
            input.use { src -> tmp.outputStream().use { src.copyTo(it) } }
            val parsed = parse(tmp)
            coverFile = parsed.coverImage?.takeIf { it.isNotEmpty() }?.let { bytes ->
                File(coversDir, "$uuid.${imageExtension(bytes)}").apply { writeBytes(bytes) }
            }
            val title = parsed.title.trim().ifEmpty { displayName.removeSuffix(".epub").removeSuffix(".EPUB").ifBlank { "Untitled" } }
            val bookId = db.withTransaction {
                val id = dao.insertBook(
                    BookEntity(
                        title = title,
                        author = parsed.author,
                        language = parsed.language,
                        description = parsed.description,
                        coverPath = coverFile?.absolutePath,
                        chapterCount = parsed.chapters.size,
                        addedAtMillis = clock(),
                    )
                )
                dao.insertChapters(parsed.chapters.mapIndexed { i, ch ->
                    ChapterEntity(bookId = id, index = i, title = ch.title, text = ch.paragraphs.joinToString("\n"))
                })
                id
            }
            val dest = File(booksDir, "$bookId.epub")
            if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
            bookId
        } catch (t: Throwable) {
            tmp.delete()
            coverFile?.delete()
            throw t
        }
    }

    override suspend fun deleteBook(bookId: Long) = withContext(Dispatchers.IO) {
        val book = dao.book(bookId)
        db.withTransaction {
            dao.deleteBook(bookId)       // chapters cascade
            dao.deletePosition(bookId)
        }
        book?.coverPath?.let { File(it).delete() }
        File(booksDir, "$bookId.epub").delete()
        Unit
    }

    override suspend fun chapters(bookId: Long): List<ChapterRef> =
        dao.chapterHeaders(bookId).map { ChapterRef(bookId, it.index, it.title) }

    override suspend fun chapter(bookId: Long, index: Int): ParsedChapter {
        val ch = dao.chapter(bookId, index) ?: throw NoSuchElementException("No chapter $index in book $bookId")
        return ParsedChapter(ch.index, ch.title, if (ch.text.isEmpty()) emptyList() else ch.text.split("\n"))
    }

    override suspend fun position(bookId: Long): ReadingPosition =
        dao.position(bookId)?.let { ReadingPosition(it.chapterIndex, it.paragraphIndex) } ?: ReadingPosition(0, 0)

    override suspend fun savePosition(bookId: Long, position: ReadingPosition) =
        dao.upsertPosition(ReadingPositionEntity(bookId, position.chapterIndex, position.paragraphIndex, clock()))

    internal companion object {
        fun imageExtension(bytes: ByteArray): String = when {
            bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"
            bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "png"
            bytes.size >= 3 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "gif"
            bytes.size >= 12 && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
            else -> "img"
        }
    }
}
