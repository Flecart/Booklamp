package dev.flecart.reading.feature.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.BookSummary
import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.Token
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.text.BookLexicon
import dev.flecart.reading.text.Coverage
import dev.flecart.reading.text.PreReading
import dev.flecart.reading.text.Segmenter
import dev.flecart.reading.text.Sentences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.util.concurrent.ConcurrentHashMap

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
    /** One-shot error to show in a snackbar (cleared via [StatsViewModel.messageShown]). */
    val message: String? = null,
)

/** Words that count as "known" for coverage and pre-reading (Coverage.known predicate). */
internal fun WordStatus?.isKnownForCoverage() = this == WordStatus.KNOWN || this == WordStatus.IGNORED

/** Segmented chapter, kept so coverage can be recomputed cheaply when statuses change. */
private class SegmentedChapter(
    val bookId: Long,
    val chapterIndex: Int,
    val title: String,
    val tokens: List<Token>,
    /** word -> first sentence (by token position) containing it. */
    val firstSentence: Map<String, String>,
    /** The book's lexicon the chapter was segmented with (dictionary + book terms). */
    val lexicon: BookLexicon,
    /** Pre-learn ranking frozen at first computation so rows don't move under the user's finger. */
    @Volatile var preLearn: List<PreLearnWord>? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal class StatsViewModel(private val graph: AppGraph, nowMillis: Long) : ViewModel() {

    // Accessed from Dispatchers.Default (the ui flow) and the segmentation coroutines.
    private val chapterCache = ConcurrentHashMap<Pair<Long, Int>, SegmentedChapter>()
    private val failures = ConcurrentHashMap<Pair<Long, Int>, String>()
    /** The book terms the latest segmentation of each chapter started with; new terms mean segmenting again. */
    private val started = ConcurrentHashMap<Pair<Long, Int>, List<BookTerm>>()

    private val now = MutableStateFlow(nowMillis)
    /** Bumped whenever a chapter finishes segmenting (or pre-learn lists are reset), to recombine the UI state. */
    private val cacheVersion = MutableStateFlow(0)
    private val reviews = MutableStateFlow<List<DayCount>?>(null)
    private val streak = MutableStateFlow<Int?>(null)
    private val message = MutableStateFlow<String?>(null)

    private data class Header(val known: Int, val due: Int, val reviews: List<DayCount>?, val streak: Int?)

    /** The books, with each book's current terms (they grow while mining or the AI pass runs). */
    private val booksWithTerms = graph.library.books().flatMapLatest { books ->
        if (books.isEmpty()) flowOf(books to emptyMap())
        else combine(books.map { graph.bookLexicon.terms(it.id) }) { terms -> books to books.map { it.id }.zip(terms).toMap() }
    }

    val ui: StateFlow<StatsUi> = combine(
        combine(graph.words.knownCount(), now.flatMapLatest { graph.cards.dueCount(it) }, reviews, streak) { k, d, r, st -> Header(k, d, r, st) },
        booksWithTerms,
        graph.words.statuses(),
        cacheVersion,
        message,
    ) { (known, due, rev, streakDays), (books, terms), statuses, _, msg ->
        books.forEach { ensureSegmented(it, terms[it.id].orEmpty()) }
        StatsUi(
            knownCount = known,
            dueCount = due,
            streak = streakDays,
            reviews = rev?.sortedBy { it.dayStartMillis }?.takeLast(CHART_DAYS),
            books = books.map { BookCoverageUi(it, coverageFor(it, statuses)) },
            statuses = statuses,
            message = msg,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StatsUi())

    init { loadReviews(nowMillis) }

    /**
     * Called each time the screen is (re)entered: the ViewModel may outlive a visit, so move "now"
     * forward, reload the chart/streak and re-rank pre-learn lists (segmentation stays cached).
     */
    fun refresh(nowMillis: Long) {
        // Failed chapters get another try on every visit, even if "now" hasn't moved.
        if (failures.isNotEmpty()) {
            val failed = failures.keys.toList()
            failed.forEach { failures.remove(it); started.remove(it) }
            cacheVersion.update { it + 1 }
        }
        if (nowMillis == now.value) return
        now.value = nowMillis
        loadReviews(nowMillis)
        chapterCache.values.forEach { it.preLearn = null }
        cacheVersion.update { it + 1 }
    }

    private fun loadReviews(nowMillis: Long) {
        viewModelScope.launch {
            reviews.value = try {
                graph.cards.reviewsPerDay(CHART_DAYS, nowMillis).map { (d, c) -> DayCount(d, c) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
        }
        viewModelScope.launch {
            streak.value = try {
                graph.cards.reviewStreak(nowMillis)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                0
            }
        }
    }

    fun addToReview(bookId: Long, chapterIndex: Int, word: PreLearnWord) {
        viewModelScope.launch {
            try {
                graph.cards.addCardsForWord(word.word, word.sentence, bookId, chapterIndex)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Couldn't add “${word.word}” to review: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"
            }
        }
    }

    /** Clears [shown] unless a newer message already replaced it. */
    fun messageShown(shown: String) { message.compareAndSet(shown, null) }

    private fun coverageFor(book: BookSummary, statuses: Map<String, WordStatus>): CoverageState {
        val key = book.id to book.currentChapter
        failures[key]?.let { return CoverageState.Failed(it) }
        val seg = chapterCache[key] ?: return CoverageState.Loading
        // Names (people, places, sects) are never words to learn.
        val isName: (String) -> Boolean = { seg.lexicon.term(it)?.isName == true }
        val isKnown: (String) -> Boolean = { statuses[it].isKnownForCoverage() || isName(it) }
        // Rank only words not already in review or known.
        val preLearn = seg.preLearn
            ?: PreReading.rank(seg.tokens, { (statuses[it] ?: WordStatus.NEW) != WordStatus.NEW || isName(it) }, seg.lexicon, PRE_LEARN_COUNT)
                .map { PreLearnWord(it, seg.firstSentence[it]) }
                .also { seg.preLearn = it }
        return CoverageState.Ready(
            chapterIndex = seg.chapterIndex,
            chapterTitle = seg.title,
            wordTokens = seg.tokens.count { it.isWord },
            coverage = Coverage.known(seg.tokens, isKnown),
            preLearn = preLearn,
        )
    }

    /** Segments the book's current chapter, again whenever the book's [terms] change. */
    private fun ensureSegmented(book: BookSummary, terms: List<BookTerm>) {
        val key = book.id to book.currentChapter
        if (started.put(key, terms) == terms) return
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val lexicon = graph.bookLexicon.lexicon(book.id)
                val chapter = graph.library.chapter(book.id, book.currentChapter)
                val segmenter = Segmenter(lexicon)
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
                // Only the segmentation for the latest terms may land (an older one can finish last).
                if (started[key] == terms) {
                    chapterCache[key] = SegmentedChapter(book.id, chapter.index, chapter.title, tokens, firstSentence, lexicon)
                    failures.remove(key)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (started[key] == terms) failures[key] = e.message ?: "Couldn't read this chapter"
            }
            cacheVersion.update { it + 1 }
        }
    }

    class Factory(private val graph: AppGraph, private val nowMillis: Long) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = StatsViewModel(graph, nowMillis) as T
    }

    companion object {
        const val CHART_DAYS = 30
        const val PRE_LEARN_COUNT = 10
    }
}
