package dev.flecart.reading.ui.testing

import dev.flecart.reading.data.repo.AiProfiles
import dev.flecart.reading.data.repo.*
import dev.flecart.reading.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.io.InputStream

/**
 * In-memory AppGraph for Compose UI tests and previews. Deterministic, no Android services.
 * Seed it via the public fields before composing. Cards are scheduled with a trivial rule
 * (AGAIN = +1 min, else +rating days), not FSRS.
 */
class FakeAppGraph : AppGraph {
    val lexiconWords = mutableMapOf(
        "我们" to 50, "今天" to 120, "没想到" to 900, "自己" to 60, "酒楼" to 15000, "竟然" to 2500,
        "她" to 10, "坐" to 400, "在" to 5, "大堂" to 9000, "目送" to 20000, "一" to 2, "人" to 20,
    )
    val dict = mutableMapOf(
        "没想到" to listOf(DictEntry("沒想到", "没想到", "méi xiǎng dào", "mei2 xiang3 dao4", listOf("didn't expect"), 4, 900)),
        "竟然" to listOf(DictEntry("竟然", "竟然", "jìng rán", "jing4 ran2", listOf("unexpectedly", "to one's surprise"), 4, 2500)),
        "酒楼" to listOf(DictEntry("酒樓", "酒楼", "jiǔ lóu", "jiu3 lou2", listOf("restaurant", "tavern"), null, 15000)),
    )
    val books = MutableStateFlow<List<BookSummary>>(emptyList())
    val chapterTexts = mutableMapOf<Long, List<ParsedChapter>>()
    val positions = mutableMapOf<Long, ReadingPosition>()
    val wordStatus = MutableStateFlow<Map<String, WordStatus>>(emptyMap())
    val cardList = MutableStateFlow<List<Card>>(emptyList())
    val aiConfig = MutableStateFlow<AiConfig?>(null)
    var aiStatus = AiStatus(NetworkHint.NOT_CONFIGURED, vpnActive = false, probe = null)
    var aiReply: (String, List<ChatMessage>) -> Result<String> = { _, _ -> Result.success("好的。") }
    /** How many partial updates a streaming [ai] call reports before returning (the last one is the full text). */
    var aiStreamChunks: Int = 3
    var skill = SkillMap(emptyList())
    /** Wave 4: per-book terms ([bookLexicon]); emit a new map to simulate mining / the AI pass finishing. */
    val bookTerms = MutableStateFlow<Map<Long, List<BookTerm>>>(emptyMap())
    /** What [BookLexiconRepository.discoverWithAi] finds for (bookId, chapterIndex); found terms are added to [bookTerms]. */
    var aiTerms: (Long, Int) -> Result<List<BookTerm>> = { _, _ -> Result.success(emptyList()) }
    val minedBooks = mutableListOf<Long>()
    val aiPassCalls = mutableListOf<Pair<Long, Int>>()
    private var nextId = 1L

    /** Convenience: add a book with chapters; returns its id. */
    /** Typed test knobs (also reachable via the repo objects for older tests). */
    var streak = 0
    var lastProbedConfig: AiConfig? = null
    val savedSessions = mutableListOf<Pair<String, List<ChatMessage>>>()
    val useItCalls = mutableListOf<UseItCall>()
    data class UseItCall(val word: String, val rating: Rating, val sentence: String, val aiFeedback: String?)

    /** Recorded calls, for assertions. */
    val lookups = mutableListOf<Triple<String, String?, Long?>>()
    val encounters = mutableListOf<Collection<String>>()
    val useIts = mutableListOf<Pair<String, Rating>>()
    /** HSK level per word for placement fakes (defaults derived from [dict]). */
    val hskOf = mutableMapOf<String, Int>()

    fun seedBook(title: String, chapters: List<ParsedChapter>, currentChapter: Int = 0): Long {
        val id = nextId++
        chapterTexts[id] = chapters
        books.value = books.value + BookSummary(id, title, "作者", null, chapters.size, currentChapter, null)
        return id
    }

    override val library = object : LibraryRepository {
        override fun books(): Flow<List<BookSummary>> = books
        override suspend fun importEpub(input: InputStream, displayName: String): Long =
            seedBook(displayName.removeSuffix(".epub"), listOf(ParsedChapter(0, "第1章", listOf("她坐在酒楼大堂。"))))
        override suspend fun deleteBook(bookId: Long) { books.value = books.value.filter { it.id != bookId } }
        override suspend fun chapters(bookId: Long) = chapterTexts[bookId].orEmpty().map { ChapterRef(bookId, it.index, it.title) }
        override suspend fun chapter(bookId: Long, index: Int) = chapterTexts.getValue(bookId)[index]
        override suspend fun position(bookId: Long) = positions[bookId] ?: ReadingPosition(0, 0)
        override suspend fun savePosition(bookId: Long, position: ReadingPosition) { positions[bookId] = position }
    }

    override val dictionary = object : DictionaryRepository {
        override suspend fun lexicon(): Lexicon = object : Lexicon {
            override val maxWordLength get() = lexiconWords.keys.maxOf { it.length }
            override fun contains(word: String) = word in lexiconWords
            override fun frequencyRank(word: String) = lexiconWords[word]
        }
        override suspend fun lookup(word: String) = dict[word].orEmpty()
        override suspend fun lookupMany(words: Collection<String>) = words.filter { it in dict }.associateWith { dict.getValue(it) }
        override suspend fun sampleByHsk(level: Int, count: Int, seed: Long) =
            dict.values.flatten().filter { (it.hskLevel ?: hskOf[it.simplified]) == level }.shuffled(java.util.Random(seed)).take(count)
    }

    override val words = object : WordRepository {
        override fun statuses(): Flow<Map<String, WordStatus>> = wordStatus
        override suspend fun status(word: String) = wordStatus.value[word] ?: WordStatus.NEW
        override suspend fun setStatus(word: String, status: WordStatus) { wordStatus.value = wordStatus.value + (word to status) }
        override suspend fun recordLookup(word: String, sentence: String?, bookId: Long?) { lookups += Triple(word, sentence, bookId) }
        override suspend fun recordEncounters(words: Collection<String>) { encounters += words.toList() }
        override fun knownCount(): Flow<Int> = wordStatus.map { m -> m.values.count { it == WordStatus.KNOWN } }
        override suspend fun markHskLevelsKnown(maxLevel: Int): Int {
            val levels = dict.values.flatten().associate { it.simplified to (it.hskLevel ?: hskOf[it.simplified]) } + hskOf
            val targets = levels.filter { (w, l) -> l != null && l <= maxLevel && (wordStatus.value[w] ?: WordStatus.NEW) == WordStatus.NEW }.keys
            wordStatus.value = wordStatus.value + targets.associateWith { WordStatus.KNOWN }
            return targets.size
        }
        override suspend fun markNewAsKnown(words: Collection<String>): Int {
            val targets = words.filter { (wordStatus.value[it] ?: WordStatus.NEW) == WordStatus.NEW }.toSet()
            wordStatus.value = wordStatus.value + targets.associateWith { WordStatus.KNOWN }
            return targets.size
        }
    }

    override val cards = object : CardRepository {
        override suspend fun addCardsForWord(word: String, sentence: String?, bookId: Long?, chapterIndex: Int?) {
            val types = buildList {
                if (sentence != null) { add(CardType.WORD_IN_CONTEXT); add(CardType.CLOZE) }
                add(CardType.AUDIO); add(CardType.MEANING_TO_WORD)
            }
            val existing = cardList.value.filter { it.word == word }.map { it.type }.toSet()
            cardList.value = cardList.value + types.filter { it !in existing }.map {
                Card(nextId++, word, it, sentence, bookId, chapterIndex, SrsState(dueMillis = 0))
            }
            words.setStatus(word, WordStatus.LEARNING)
        }
        override suspend fun dueCards(nowMillis: Long, limit: Int) = cardList.value.filter { it.srs.dueMillis <= nowMillis }.take(limit)
        override fun dueCount(nowMillis: Long): Flow<Int> = cardList.map { l -> l.count { it.srs.dueMillis <= nowMillis } }
        override suspend fun review(cardId: Long, rating: Rating, nowMillis: Long, answer: String?, aiFeedback: String?): Card {
            val c = cardList.value.first { it.id == cardId }
            val due = nowMillis + if (rating == Rating.AGAIN) 60_000L else rating.value * 86_400_000L
            val updated = c.copy(srs = c.srs.copy(state = CardState.REVIEW, dueMillis = due, reps = c.srs.reps + 1, lastReviewMillis = nowMillis,
                stability = c.srs.stability + rating.value))
            cardList.value = cardList.value.map { if (it.id == cardId) updated else it }
            return updated
        }
        override suspend fun useItCandidates(limit: Int) = cardList.value.filter { it.srs.stability >= 7 }.map { it.word }.distinct().take(limit)
        /** Oldest first, one entry per day (UTC midnights; the real repository uses local midnights). */
        override suspend fun reviewsPerDay(days: Int, nowMillis: Long): List<Pair<Long, Int>> {
            val today = nowMillis - nowMillis % 86_400_000L
            return List(days) { i -> val back = days - 1 - i; (today - back * 86_400_000L) to back % 3 }
        }
        @Suppress("unused") var streak: Int
            get() = this@FakeAppGraph.streak
            set(v) { this@FakeAppGraph.streak = v }
        override suspend fun reviewStreak(nowMillis: Long) = this@FakeAppGraph.streak
        override suspend fun recordUseIt(word: String, rating: Rating, nowMillis: Long, sentence: String, aiFeedback: String?): Card? {
            useIts += word to rating
            useItCalls += UseItCall(word, rating, sentence, aiFeedback)
            val c = cardList.value.firstOrNull { it.word == word && it.type == CardType.MEANING_TO_WORD } ?: return null
            return review(c.id, rating, nowMillis, sentence, aiFeedback)
        }
        override fun dueInReading(untilMillis: Long): Flow<Set<String>> = cardList.map { l ->
            // Like the real one, minus the "added in the last 12 h" rule (fake cards have no creation time).
            val since = System.currentTimeMillis() - 12 * 3_600_000L
            l.filter { it.type == CardType.WORD_IN_CONTEXT && it.srs.dueMillis <= untilMillis && (it.srs.lastReviewMillis ?: 0L) < since }
                .mapTo(HashSet()) { it.word }
        }
        override suspend fun reviewInReading(word: String, rating: Rating, nowMillis: Long, sentence: String): Card? {
            readingReviews += word to rating
            val c = cardList.value.firstOrNull { it.word == word && it.type == CardType.WORD_IN_CONTEXT } ?: return null
            return review(c.id, rating, nowMillis, sentence, null)
        }
        override suspend fun lookedUpInReading(word: String, nowMillis: Long) { readingLookups += word }
    }

    /** Recorded in-reader reviews (word, rating) and lookups of words with cards, in order. */
    val readingReviews = mutableListOf<Pair<String, Rating>>()
    val readingLookups = mutableListOf<String>()

    /** Saved AI profiles: name to config, in saved order; [aiProfiles] mirrors names and the active one. */
    val profileConfigs = linkedMapOf<String, AiConfig>()
    val aiProfiles = MutableStateFlow(AiProfiles())

    override val aiSettings = object : AiSettingsRepository {
        override fun config(): Flow<AiConfig?> = aiConfig
        override suspend fun save(config: AiConfig) {
            aiConfig.value = config
            aiProfiles.value.active?.let { profileConfigs[it] = config }
        }
        override fun profiles(): Flow<AiProfiles> = aiProfiles
        override suspend fun saveProfile(name: String, config: AiConfig) {
            profileConfigs.remove(name)
            profileConfigs[name] = config
            aiConfig.value = config
            aiProfiles.value = AiProfiles(profileConfigs.keys.toList(), name)
        }
        override suspend fun activate(name: String) {
            val c = profileConfigs[name] ?: return
            aiConfig.value = c
            aiProfiles.value = aiProfiles.value.copy(active = name)
        }
        override suspend fun deleteProfile(name: String) {
            profileConfigs.remove(name)
            val active = aiProfiles.value.active.takeIf { it != name }
            aiProfiles.value = AiProfiles(profileConfigs.keys.toList(), active)
        }
    }

    override val ai = object : AiGateway {
        @Suppress("unused") val lastProbedConfig: AiConfig? get() = this@FakeAppGraph.lastProbedConfig
        override suspend fun status(config: AiConfig?) = aiStatus.also { this@FakeAppGraph.lastProbedConfig = config }
        /** Replays [aiReply]'s text to [onText] in [aiStreamChunks] growing prefixes, like a real stream. */
        override suspend fun complete(system: String, messages: List<ChatMessage>, onText: ((String) -> Unit)?): Result<String> {
            val result = aiReply(system, messages)
            val text = result.getOrNull()
            if (onText != null && text != null) {
                val n = aiStreamChunks.coerceIn(1, maxOf(1, text.length))
                for (i in 1..n) onText(text.take(text.length * i / n))
            }
            return result
        }
    }

    override val bookLexicon = object : BookLexiconRepository {
        override fun terms(bookId: Long): Flow<List<BookTerm>> = bookTerms.map { it[bookId].orEmpty() }
        override suspend fun lexicon(bookId: Long) = dev.flecart.reading.text.BookLexicon(dictionary.lexicon(), bookTerms.value[bookId].orEmpty())
        override suspend fun ensureMined(bookId: Long) { minedBooks += bookId }
        override suspend fun discoverWithAi(bookId: Long, chapterIndex: Int): Result<Int> {
            aiPassCalls += bookId to chapterIndex
            return aiTerms(bookId, chapterIndex).map { found ->
                val old = bookTerms.value[bookId].orEmpty()
                val new = found.filter { f -> old.none { it.text == f.text } }
                bookTerms.value = bookTerms.value + (bookId to old + new)
                new.size
            }
        }
    }

    override val tutor = object : TutorRepository {
        override suspend fun skillMap() = skill
        override suspend fun saveSkillMap(map: SkillMap) { skill = map }
        override suspend fun saveSession(mode: String, bookId: Long?, chapterIndex: Int?, transcript: List<ChatMessage>): Long {
            savedSessions += mode to transcript
            return nextId++
        }
    }

    var exported = 0
    var imported = 0
    override val backup = object : BackupRepository {
        override suspend fun export(out: java.io.OutputStream) { out.write("fake-backup".toByteArray()); exported++ }
        override suspend fun import(input: InputStream) { require(input.readBytes().decodeToString() == "fake-backup") { "not a backup" }; imported++ }
    }

    /** Exchange fake: export writes "fake-exchange", merge accepts only that and returns [mergeResult]. */
    val exchangeExports = mutableListOf<Boolean>()
    val merges = mutableListOf<Boolean>()
    var mergeResult = MergeResult(cardsAdded = 2, reviews = 5)
    var csvExports = 0
    val autoBackupFiles = mutableListOf<java.io.File>()
    override val exchange = object : ExchangeRepository {
        override suspend fun export(out: java.io.OutputStream, includeBooks: Boolean) {
            out.write("fake-exchange".toByteArray()); exchangeExports += includeBooks
        }
        override suspend fun merge(input: InputStream, backupFirst: Boolean): MergeResult {
            require(input.readBytes().decodeToString() == "fake-exchange") { "这不是书灯的导出文件" }
            merges += backupFirst
            return mergeResult
        }
        override suspend fun exportVocabularyCsv(out: java.io.OutputStream) { out.write("\"词语\"\r\n".toByteArray()); csvExports++ }
        override suspend fun autoBackups(): List<java.io.File> = autoBackupFiles.toList()
    }

    val syncSettings = MutableStateFlow(SyncSettings())
    val syncState = MutableStateFlow(SyncState())
    var syncCalls = 0
    override val sync = object : SyncRepository {
        override fun settings(): Flow<SyncSettings> = syncSettings
        override fun state(): Flow<SyncState> = syncState
        override suspend fun setFolder(uri: String?) { syncSettings.value = syncSettings.value.copy(folderUri = uri, folderName = uri?.substringAfterLast('/')) }
        override suspend fun setAuto(auto: Boolean) { syncSettings.value = syncSettings.value.copy(auto = auto) }
        override suspend fun setIncludeBooks(include: Boolean) { syncSettings.value = syncSettings.value.copy(includeBooks = include) }
        override suspend fun syncNow(): Result<MergeResult> {
            syncCalls++
            syncState.value = SyncState(lastSyncMillis = 1_700_000_000_000L, lastResult = mergeResult)
            return Result.success(mergeResult)
        }
        override suspend fun syncIfDue() { if (syncSettings.value.folderUri != null && syncSettings.value.auto) syncNow() }
    }

    /** Runs immediately-dispatched in tests; tests that need ordering can await idle. */
    override val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
}
