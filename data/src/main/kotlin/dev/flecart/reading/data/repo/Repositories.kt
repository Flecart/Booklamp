package dev.flecart.reading.data.repo

import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.BookTerm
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
import dev.flecart.reading.text.BookLexicon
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
    /** Wave 3: batch lookup (one query), keyed by the requested word; words with no entry are absent. */
    suspend fun lookupMany(words: Collection<String>): Map<String, List<DictEntry>>
    /** Wave 3: random sample of headwords at an HSK 3.0 level (1..7; 7 = the combined 7-9 band, as stored in cedict.db), for the placement check. Deterministic for a given seed. */
    suspend fun sampleByHsk(level: Int, count: Int, seed: Long): List<DictEntry>
}

data class WordInfo(val word: String, val status: WordStatus, val encounters: Int, val lookups: Int)

interface WordRepository {
    fun statuses(): Flow<Map<String, WordStatus>>
    suspend fun status(word: String): WordStatus
    suspend fun setStatus(word: String, status: WordStatus)
    suspend fun recordLookup(word: String, sentence: String?, bookId: Long?)
    suspend fun recordEncounters(words: Collection<String>)
    fun knownCount(): Flow<Int>
    /** Wave 3: placement. Marks every headword with hsk_level <= [maxLevel] KNOWN where it is currently NEW/absent
     *  (never touches LEARNING/KNOWN/IGNORED). Returns how many words changed. */
    suspend fun markHskLevelsKnown(maxLevel: Int): Int
    /** Wave 3: "I know the rest": marks the given words KNOWN only where they are currently NEW/absent. Returns count changed. */
    suspend fun markNewAsKnown(words: Collection<String>): Int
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
    suspend fun reviewsPerDay(days: Int, nowMillis: Long): List<Pair<Long, Int>>  // (dayStartMillis, count), OLDEST FIRST, local midnights
    /** Wave 3: consecutive days with >= 1 review, ending today (or yesterday if none yet today). */
    suspend fun reviewStreak(nowMillis: Long): Int
    /**
     * Wave 3: USE_IT is NOT a persisted card type. A "use it in a sentence" exercise for [word] applies [rating]
     * to that word's MEANING_TO_WORD card (the production card), logging [sentence] + [aiFeedback] in review_logs.
     * No-op returning null if the word has no MEANING_TO_WORD card.
     */
    suspend fun recordUseIt(word: String, rating: Rating, nowMillis: Long, sentence: String, aiFeedback: String?): Card?

    /**
     * Review while reading. Meeting a word in the book tests recognition, so these act on the word's
     * WORD_IN_CONTEXT card only.
     * [dueInReading]: words whose WORD_IN_CONTEXT card is due by [untilMillis], never-reviewed cards included
     * (the reader offers them for a quick in-place review). Cards added or reviewed in the last 12 hours are left out.
     */
    fun dueInReading(untilMillis: Long): Flow<Set<String>>
    /** Applies [rating] to [word]'s WORD_IN_CONTEXT card, logging the [sentence] it was met in. Null if it has none. */
    suspend fun reviewInReading(word: String, rating: Rating, nowMillis: Long, sentence: String): Card?
    /**
     * [word] was looked up while reading, a sign it is not known yet: its WORD_IN_CONTEXT card becomes due now.
     * Not a review (no log, memory state kept). No-op if the card is new, already due, or reviewed in the last 12 hours.
     */
    suspend fun lookedUpInReading(word: String, nowMillis: Long)
}

/** Saved AI setups (e.g. AxonHub over VPN, a public API key): names in saved order and the active one. */
data class AiProfiles(val names: List<String> = emptyList(), val active: String? = null)

interface AiSettingsRepository {
    fun config(): Flow<AiConfig?>               // null until configured
    suspend fun save(config: AiConfig)            // API key encrypted with an Android Keystore AES-GCM key; also updates the active profile
    /** Profiles (additive): [config] is always the active profile's config. */
    fun profiles(): Flow<AiProfiles>
    /** Saves [config] under [name] (new or replacing) and makes it active. */
    suspend fun saveProfile(name: String, config: AiConfig)
    /** Makes [name] active: [config] becomes its config. Unknown names are ignored. */
    suspend fun activate(name: String)
    /** Forgets [name]; the current [config] stays as it is. */
    suspend fun deleteProfile(name: String)
}

enum class NetworkHint { OK, VPN_OFF, VPN_ON_BUT_UNREACHABLE, AUTH_FAILED, NOT_CONFIGURED, OTHER_ERROR }
data class AiStatus(val hint: NetworkHint, val vpnActive: Boolean, val probe: ProbeResult?)

interface AiGateway {
    /** VPN check (ConnectivityManager TRANSPORT_VPN) + ClaudeClient.probe(); maps to a NetworkHint for the UI banner.
     *  Wave 3: pass [config] to probe unsaved settings (Settings "Test connection"); null = saved config. */
    suspend fun status(config: AiConfig? = null): AiStatus
    /** [onText], if given, streams the reply: called on a background thread with the full text so far.
     *  The Result is the same final text either way. */
    suspend fun complete(system: String, messages: List<ChatMessage>, onText: ((String) -> Unit)? = null): Result<String>
}

interface TutorRepository {
    suspend fun skillMap(): SkillMap
    suspend fun saveSkillMap(map: SkillMap)
    suspend fun saveSession(mode: String, bookId: Long?, chapterIndex: Int?, transcript: List<ChatMessage>): Long
}

/** Wave 3: whole-database backup so learning progress survives reinstalls / phone changes. */
interface BackupRepository {
    /** Writes a consistent snapshot (checkpointed reading.db + reader prefs JSON) as a zip to [out]. */
    suspend fun export(out: java.io.OutputStream)
    /** Replaces all learning data from a zip made by [export]; validates first, throws IllegalArgumentException if invalid.
     *  Caller must restart the app process afterwards (the graph holds the old DB). */
    suspend fun import(input: InputStream)
}

/** What a merge changed on this phone. */
data class MergeResult(
    val words: Int = 0, val cardsAdded: Int = 0, val cardsUpdated: Int = 0,
    val reviews: Int = 0, val positions: Int = 0, val books: Int = 0,
) {
    val changed: Boolean get() = words + cardsAdded + cardsUpdated + reviews + positions + books > 0
    operator fun plus(o: MergeResult) = MergeResult(words + o.words, cardsAdded + o.cardsAdded, cardsUpdated + o.cardsUpdated,
        reviews + o.reviews, positions + o.positions, books + o.books)
}

/**
 * Exchange file for moving learning data between phones: words, cards with their schedule, review history and
 * reading positions, books optional. Unlike [BackupRepository.import] it is merged in, never replacing:
 * reviews are united, for each card the copy reviewed last wins, for each word the latest status change wins.
 */
interface ExchangeRepository {
    suspend fun export(out: java.io.OutputStream, includeBooks: Boolean)
    /** Validates first (IllegalArgumentException, nothing changed, if [input] is not an exchange file), then merges in
     *  one transaction. With [backupFirst] a full backup is saved first (see [autoBackups]); if that fails nothing is merged.
     *  Books in the file that are not on this phone are added. */
    suspend fun merge(input: InputStream, backupFirst: Boolean): MergeResult
    /** Vocabulary as CSV (UTF-8): word, pinyin, meaning, status, next review, reviews, lapses, sentence. */
    suspend fun exportVocabularyCsv(out: java.io.OutputStream)
    /** Full backups saved before merges, newest first; [BackupRepository.import] restores one. */
    suspend fun autoBackups(): List<java.io.File>
}

data class SyncSettings(val folderUri: String? = null, val folderName: String? = null,
                        val auto: Boolean = true, val includeBooks: Boolean = false)
data class SyncState(val running: Boolean = false, val lastSyncMillis: Long? = null,
                     val lastResult: MergeResult? = null, val error: String? = null)

/**
 * Sync through a folder that another app (e.g. DriveSync) keeps in step with the cloud. Each phone writes only its
 * own exchange file there and merges the others'; with [SyncSettings.includeBooks] each book is copied once.
 */
interface SyncRepository {
    fun settings(): Flow<SyncSettings>
    fun state(): Flow<SyncState>
    /** A tree URI from ACTION_OPEN_DOCUMENT_TREE (its permission is persisted here), or null to stop syncing. */
    suspend fun setFolder(uri: String?)
    suspend fun setAuto(auto: Boolean)
    suspend fun setIncludeBooks(include: Boolean)
    /** Merges the other phones' files, then writes this phone's. Never throws. */
    suspend fun syncNow(): Result<MergeResult>
    /** [syncNow] if a folder is set, auto sync is on and no sync started in the last 10 seconds. */
    suspend fun syncIfDue()
}

/**
 * Wave 4: per-book lexicon (character names, places, sects, chengyu and set phrases the dictionary lacks).
 * The reader and stats must segment a book with [lexicon] so they agree.
 */
interface BookLexiconRepository {
    fun terms(bookId: Long): Flow<List<BookTerm>>
    /** Dictionary + this book's current terms. Cheap after the first call per book (cache by bookId + terms). */
    suspend fun lexicon(bookId: Long): BookLexicon
    /** Offline: finds recurring names in the whole book once (no-op if already done for this book). Never throws. */
    suspend fun ensureMined(bookId: Long)
    /** AI pass over one chapter. Runs once per chapter after a success; a failed attempt may be retried.
     *  Adds only terms that literally occur in the chapter. Returns how many terms were added;
     *  failure (VPN off, not configured, bad reply) is a Result.failure, never a throw. */
    suspend fun discoverWithAi(bookId: Long, chapterIndex: Int): Result<Int>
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
    val backup: BackupRepository
    /** Wave 4. */
    val bookLexicon: BookLexiconRepository
    /** Merge-able export/import and folder sync. */
    val exchange: ExchangeRepository
    val sync: SyncRepository
    /** App-lifetime scope for writes that must survive leaving a screen (position saves, status changes). */
    val appScope: kotlinx.coroutines.CoroutineScope
}

/** Feature modules get the graph via (application as AppGraphProvider).graph */
interface AppGraphProvider { val graph: AppGraph }
