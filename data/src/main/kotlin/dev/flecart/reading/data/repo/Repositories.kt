package dev.flecart.reading.data.repo

import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.Lexicon
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.model.ProbeResult
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SkillMap
import dev.flecart.reading.model.SrsState
import dev.flecart.reading.model.WordStatus
import kotlinx.coroutines.flow.Flow
import java.io.InputStream

/* CONTRACT (frozen): what feature modules may use. Implementations live in :data (Wave 1). */

data class BookSummary(val id: Long, val title: String, val author: String?, val coverPath: String?,
                       val chapterCount: Int, val currentChapter: Int, val coverage: Double?)
data class ChapterRef(val bookId: Long, val index: Int, val title: String)
data class ReadingPosition(val chapterIndex: Int, val paragraphIndex: Int)

interface LibraryRepository {
    fun books(): Flow<List<BookSummary>>
    /** Copies the stream to app storage, parses it with EpubParser, stores book+chapters. Returns book id. */
    suspend fun importEpub(input: InputStream, displayName: String): Long
    suspend fun deleteBook(bookId: Long)
    suspend fun chapters(bookId: Long): List<ChapterRef>
    suspend fun chapter(bookId: Long, index: Int): ParsedChapter
    suspend fun position(bookId: Long): ReadingPosition
    suspend fun savePosition(bookId: Long, position: ReadingPosition)
}

interface DictionaryRepository {
    /** Lexicon backed by the bundled cedict.db asset (loaded lazily, headwords kept in memory). */
    suspend fun lexicon(): Lexicon
    suspend fun lookup(word: String): List<DictEntry>
}

data class WordInfo(val word: String, val status: WordStatus, val encounters: Int, val lookups: Int)

interface WordRepository {
    fun statuses(): Flow<Map<String, WordStatus>>
    suspend fun status(word: String): WordStatus
    suspend fun setStatus(word: String, status: WordStatus)
    suspend fun recordLookup(word: String, sentence: String?, bookId: Long?)
    suspend fun recordEncounters(words: Collection<String>)
    fun knownCount(): Flow<Int>
}

data class Card(val id: Long, val word: String, val type: CardType, val sentence: String?,
                val bookId: Long?, val chapterIndex: Int?, val srs: SrsState)

interface CardRepository {
    /** Creates the default card set for a word (WORD_IN_CONTEXT + CLOZE if sentence, AUDIO, MEANING_TO_WORD); idempotent per (word,type). Sets word status LEARNING. */
    suspend fun addCardsForWord(word: String, sentence: String?, bookId: Long?, chapterIndex: Int?)
    suspend fun dueCards(nowMillis: Long, limit: Int = 100): List<Card>
    fun dueCount(nowMillis: Long): Flow<Int>
    /** Applies FSRS, persists new state + review log. Word -> KNOWN when all its cards have stability >= 21 days. */
    suspend fun review(cardId: Long, rating: Rating, nowMillis: Long, answer: String? = null, aiFeedback: String? = null): Card
    /** Words whose cards are mature enough (stability >= 7 days) for USE_IT production practice. */
    suspend fun useItCandidates(limit: Int): List<String>
    suspend fun reviewsPerDay(days: Int, nowMillis: Long): List<Pair<Long, Int>>  // (dayStartMillis, count)
}

interface AiSettingsRepository {
    fun config(): Flow<AiConfig?>               // null until configured
    suspend fun save(config: AiConfig)            // API key encrypted with an Android Keystore AES-GCM key
}

enum class NetworkHint { OK, VPN_OFF, VPN_ON_BUT_UNREACHABLE, AUTH_FAILED, NOT_CONFIGURED, OTHER_ERROR }
data class AiStatus(val hint: NetworkHint, val vpnActive: Boolean, val probe: ProbeResult?)

interface AiGateway {
    /** VPN check (ConnectivityManager TRANSPORT_VPN) + ClaudeClient.probe(); maps to a NetworkHint for the UI banner. */
    suspend fun status(): AiStatus
    suspend fun complete(system: String, messages: List<ChatMessage>): Result<String>
}

interface TutorRepository {
    suspend fun skillMap(): SkillMap
    suspend fun saveSkillMap(map: SkillMap)
    suspend fun saveSession(mode: String, bookId: Long?, chapterIndex: Int?, transcript: List<ChatMessage>): Long
}

/** Manual DI container, created once in Application. */
interface AppGraph {
    val library: LibraryRepository
    val dictionary: DictionaryRepository
    val words: WordRepository
    val cards: CardRepository
    val aiSettings: AiSettingsRepository
    val ai: AiGateway
    val tutor: TutorRepository
}

/** Feature modules get the graph via (application as AppGraphProvider).graph */
interface AppGraphProvider { val graph: AppGraph }
