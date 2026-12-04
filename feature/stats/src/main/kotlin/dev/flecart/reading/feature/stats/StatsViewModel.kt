package dev.flecart.reading.feature.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.BookSummary
import dev.flecart.reading.model.Lexicon
import dev.flecart.reading.model.Token
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.text.Coverage
import dev.flecart.reading.text.PreReading
import dev.flecart.reading.text.Segmenter
import dev.flecart.reading.text.Sentences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One bar of the reviews chart. [dayStartMillis] is local midnight. */
internal data class DayCount(val dayStartMillis: Long, val count: Int)

/** A word worth learning before reading the chapter, with the first sentence it appears in. */
internal data class PreLearnWord(val word: String, val sentence: String?)

internal sealed interface CoverageState {
    data object Loading : CoverageState
    data class Ready(
        val chapterIndex: Int,
        val chapterTitle: String,
        val wordTokens: Int,
        val coverage: Double,
        val preLearn: List<PreLearnWord>,
    ) : CoverageState
    data class Failed(val message: String) : CoverageState
}

internal data class BookCoverageUi(val book: BookSummary, val state: CoverageState)

internal data class StatsUi(
    val knownCount: Int? = null,
    val dueCount: Int? = null,
    val streak: Int? = null,
    val reviews: List<DayCount>? = null,
    val books: List<BookCoverageUi>? = null,
    val statuses: Map<String, WordStatus> = emptyMap(),
)

/** Words that count as "known" for coverage and pre-reading (Coverage.known predicate). */
internal fun WordStatus?.isKnownForCoverage() = this == WordStatus.KNOWN || this == WordStatus.IGNORED

/**
 * Current review streak in days, from per-day counts (any order). A day with no reviews yet *today*
 * does not break the streak: it counts back from yesterday in that case.
 */
internal fun reviewStreak(days: List<DayCount>): Int {
    val sorted = days.sortedBy { it.dayStartMillis }
    if (sorted.isEmpty()) return 0
    var i = sorted.lastIndex
    if (sorted[i].count == 0) i--
    var streak = 0
    while (i >= 0 && sorted[i].count > 0) { streak++; i-- }
    return streak
}

/** Segmented chapter, kept so coverage can be recomputed cheaply when statuses change. */
private class SegmentedChapter(
    val bookId: Long,
    val chapterIndex: Int,
    val title: String,
    val tokens: List<Token>,
    /** word -> first sentence (by token position) containing it. */
    val firstSentence: Map<String, String>,
    /** Pre-learn ranking frozen at first computation so rows don't move under the user's finger. */
    var preLearn: List<PreLearnWord>? = null,
)

internal class StatsViewModel(private val graph: AppGraph, private val nowMillis: Long) : ViewModel() {

    private val chapterCache = HashMap<Pair<Long, Int>, SegmentedChapter>()
    private val failures = HashMap<Pair<Long, Int>, String>()
    private val cacheMutex = Mutex()
    private var lexicon: Lexicon? = null
    private val started = HashSet<Pair<Long, Int>>()

    /** Bumped whenever a chapter finishes segmenting, to recombine the UI state. */
    private val cacheVersion = MutableStateFlow(0)
    private val reviews = MutableStateFlow<List<DayCount>?>(null)

    // Declared after all state above: stateIn(Eagerly) on Main.immediate runs during construction.
    val ui: StateFlow<StatsUi> = combine(
        combine(graph.words.knownCount(), graph.cards.dueCount(nowMillis), reviews) { k, d, r -> Triple(k, d, r) },
        graph.library.books(),
        graph.words.statuses(),
        cacheVersion,
    ) { (known, due, rev), books, statuses, _ ->
        books.forEach { ensureSegmented(it) }
        StatsUi(
            knownCount = known,
            dueCount = due,
            streak = rev?.let(::reviewStreak),
            reviews = rev?.sortedBy { it.dayStartMillis }?.takeLast(CHART_DAYS),
            books = books.map { BookCoverageUi(it, coverageFor(it, statuses)) },
            statuses = statuses,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, StatsUi())

    init {
        viewModelScope.launch {
            reviews.value = runCatching {
                graph.cards.reviewsPerDay(STREAK_DAYS, nowMillis).map { (d, c) -> DayCount(d, c) }
            }.getOrDefault(emptyList())
        }
    }

    fun addToReview(bookId: Long, chapterIndex: Int, word: PreLearnWord) {
        viewModelScope.launch {
            graph.cards.addCardsForWord(word.word, word.sentence, bookId, chapterIndex)
        }
    }

    private fun coverageFor(book: BookSummary, statuses: Map<String, WordStatus>): CoverageState {
        val key = book.id to book.currentChapter
        failures[key]?.let { return CoverageState.Failed(it) }
        val seg = chapterCache[key] ?: return CoverageState.Loading
        val isKnown: (String) -> Boolean = { statuses[it].isKnownForCoverage() }
        val lex = lexicon
        val preLearn = seg.preLearn ?: if (lex != null) {
            // Rank only words not already in review or known.
            PreReading.rank(seg.tokens, { (statuses[it] ?: WordStatus.NEW) != WordStatus.NEW }, lex, PRE_LEARN_COUNT)
                .map { PreLearnWord(it, seg.firstSentence[it]) }
                .also { seg.preLearn = it }
        } else emptyList()
        return CoverageState.Ready(
            chapterIndex = seg.chapterIndex,
            chapterTitle = seg.title,
            wordTokens = seg.tokens.count { it.isWord },
            coverage = Coverage.known(seg.tokens, isKnown),
            preLearn = preLearn,
        )
    }

    private fun ensureSegmented(book: BookSummary) {
        val key = book.id to book.currentChapter
        if (!started.add(key)) return
        viewModelScope.launch {
            try {
                val lex = cacheMutex.withLock { lexicon ?: graph.dictionary.lexicon().also { lexicon = it } }
                val chapter = graph.library.chapter(book.id, book.currentChapter)
                val seg = withContext(Dispatchers.Default) {
                    val segmenter = Segmenter(lex)
                    val tokens = ArrayList<Token>()
                    val firstSentence = HashMap<String, String>()
                    for (p in chapter.paragraphs) {
                        val pt = segmenter.segment(p)
                        val spans = Sentences.split(p)
                        for (t in pt) {
                            if (t.isWord && t.text !in firstSentence) {
                                val span = spans.firstOrNull { t.start >= it.start && t.start < it.end }
                                if (span != null) firstSentence[t.text] = p.substring(span.start, span.end)
                            }
                        }
                        tokens += pt
                    }
                    SegmentedChapter(book.id, chapter.index, chapter.title, tokens, firstSentence)
                }
                chapterCache[key] = seg
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failures[key] = e.message ?: "Couldn't read this chapter"
            }
            cacheVersion.value++
        }
    }

    class Factory(private val graph: AppGraph, private val nowMillis: Long) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = StatsViewModel(graph, nowMillis) as T
    }

    companion object {
        const val CHART_DAYS = 30
        const val STREAK_DAYS = 365
        const val PRE_LEARN_COUNT = 10
    }
}
