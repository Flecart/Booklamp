package dev.flecart.reading.feature.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.ChapterRef
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.data.repo.ReadingPosition
import dev.flecart.reading.model.Token
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.text.BookLexicon
import dev.flecart.reading.text.Segmenter
import dev.flecart.reading.text.Sentences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A chapter with every paragraph segmented by [lexicon]. Immutable, safe to cache. */
internal class LoadedChapter(
    val index: Int,
    val title: String,
    val paragraphs: List<String>,
    val tokens: List<List<Token>>,
    val lexicon: BookLexicon,
) {
    val distinctWords: Set<String> by lazy {
        tokens.asSequence().flatten().filter { it.isWord }.map { it.text }.toCollection(LinkedHashSet())
    }

    /** [distinctWords] without book names (characters, places, sects), which are never vocabulary. */
    val vocabulary: Set<String> by lazy { distinctWords.filterNotTo(LinkedHashSet()) { lexicon.isName(it) } }
}

/** True if [word] is one of the book's names (NAME/PLACE/GROUP terms). */
internal fun BookLexicon.isName(word: String) = term(word)?.isName == true

/**
 * The chapter on screen plus the paragraph to scroll to when it is first shown. [visit] changes only when
 * the user opens a chapter: re-segmenting after the book's terms change keeps it, so the page (and its
 * scroll position) stays.
 */
internal class OpenChapter(val chapter: LoadedChapter, val startParagraph: Int, val visit: Int)

internal fun isKnownStatus(s: WordStatus?) = s == WordStatus.KNOWN || s == WordStatus.IGNORED

/**
 * State holder for one book in the reader. All public members are touched on the main thread;
 * segmentation runs on [Dispatchers.Default]. [scope] is the screen's scope (loads, lookups);
 * writes that must outlive the screen go to [AppGraph.appScope].
 */
internal class ReaderModel(
    val graph: AppGraph,
    val bookId: Long,
    private val scope: CoroutineScope,
    /** Words the user looked up, per chapter index. Owned by the screen's saved state so it survives
     *  navigating to the tutor and back (the contract has no query for persisted lookups). */
    private val lookedUp: MutableMap<Int, HashSet<String>> = HashMap(),
) {
    var chapters by mutableStateOf<List<ChapterRef>>(emptyList())
        private set
    var open by mutableStateOf<OpenChapter?>(null)
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    /** The dictionary plus this book's terms; replaced whenever the terms change. */
    var lexicon by mutableStateOf<BookLexicon?>(null)
        private set

    /** Tone-marked pinyin of NEW words, filled lazily when pinyin mode is on. */
    val pinyin = mutableStateMapOf<String, String>()
    private val pinyinRequested = HashSet<String>()

    /** Paragraph currently at the top of the screen (updated immediately; saved debounced). */
    var currentParagraph = 0

    private var started = false
    private val firstLexicon = CompletableDeferred<BookLexicon>()
    private var visits = 0
    /** Loaded or in-flight chapters; concurrent requests for the same chapter share one segmentation. */
    private val cache = object : LinkedHashMap<Int, Deferred<Result<LoadedChapter>>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Deferred<Result<LoadedChapter>>>?) = size > 4
    }
    private val encountered = HashSet<Int>()
    private var loadJob: Job? = null
    /** Counts [show] calls, so only the newest load clears [loading]. */
    private var loads = 0

    fun start() {
        if (started) return
        started = true
        graph.appScope.launch { runCatching { graph.bookLexicon.ensureMined(bookId) } }
        watchTerms()
        scope.launch {
            try {
                chapters = graph.library.chapters(bookId)
                if (chapters.isEmpty()) {
                    error = "This book has no chapters."
                    loading = false
                    return@launch
                }
                val pos = graph.library.position(bookId)
                openChapter(pos.chapterIndex.coerceIn(chapters.indices), pos.paragraphIndex, save = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Could not open the book: ${e.message ?: e::class.java.simpleName}"
                loading = false
            }
        }
    }

    /**
     * Keeps [lexicon] in step with the book's terms. Any change after the first clears the chapter cache and
     * re-segments the open chapter in place (same [OpenChapter.visit], same paragraph).
     * A failure before the first lexicon surfaces through [load]; a later failure keeps the current one
     * and the next change tries again.
     */
    private fun watchTerms() = scope.launch {
        graph.bookLexicon.terms(bookId).distinctUntilChanged().collect {
            val lex = try {
                graph.bookLexicon.lexicon(bookId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                firstLexicon.completeExceptionally(e)
                return@collect
            }
            lexicon = lex
            if (!firstLexicon.complete(lex)) {
                cache.clear()
                val o = open
                // A load in flight notices the new lexicon itself (see [show]).
                if (o != null && loadJob?.isActive != true) show(o.chapter.index, currentParagraph, o.visit, save = false)
            }
        }
    }

    fun openChapter(index: Int, paragraph: Int = 0, save: Boolean = true) {
        if (index !in chapters.indices) return
        open?.let { markEncountered(it.chapter) }
        show(index, paragraph, ++visits, save)
        discoverTerms(index)
    }

    /** AI pass over a chapter the user opened, in the background; silent, and skipped unless AI is reachable. */
    private fun discoverTerms(index: Int) {
        graph.appScope.launch {
            runCatching {
                if (graph.ai.status().hint == NetworkHint.OK) graph.bookLexicon.discoverWithAi(bookId, index)
            }
        }
    }

    private fun show(index: Int, paragraph: Int, visit: Int, save: Boolean) {
        loadJob?.cancel()
        loading = true
        val generation = ++loads
        loadJob = scope.launch {
            try {
                var ch = load(index)
                // The terms changed while segmenting (the cache was cleared): segment again.
                while (ch.lexicon !== lexicon) ch = load(index)
                val start = paragraph.coerceIn(0, (ch.paragraphs.size - 1).coerceAtLeast(0))
                currentParagraph = start
                open = OpenChapter(ch, start, visit)
                error = null
                if (save) savePosition(index, start)
                prefetch(index + 1)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Could not load chapter ${index + 1}: ${e.message ?: e::class.java.simpleName}"
            } finally {
                // A cancelled load finishes after its replacement started: leave the flag to the newest one.
                if (generation == loads) loading = false
            }
        }
    }

    fun hasPrevious() = (open?.chapter?.index ?: 0) > 0
    fun hasNext() = open?.chapter?.index?.let { it < chapters.size - 1 } ?: false
    fun previous() { open?.chapter?.index?.let { openChapter(it - 1) } }
    fun next() { open?.chapter?.index?.let { openChapter(it + 1) } }

    /** Scroll update from the page showing [chapterIndex]; ignored once another chapter is open. */
    fun onScrolled(chapterIndex: Int, paragraph: Int) {
        if (open?.chapter?.index == chapterIndex) currentParagraph = paragraph
    }

    /** Saves [paragraph] of [chapterIndex]; stale emissions from a chapter that is no longer open are dropped. */
    fun savePosition(chapterIndex: Int, paragraph: Int) {
        if (open?.chapter?.index != chapterIndex) return
        val pos = ReadingPosition(chapterIndex, paragraph)
        graph.appScope.launch { runCatching { graph.library.savePosition(bookId, pos) } }
    }

    /** Records the chapter's distinct words as encountered, at most once per chapter visit of this screen. */
    fun markEncountered(chapter: LoadedChapter) {
        if (!encountered.add(chapter.index)) return
        val words = chapter.vocabulary.toList()
        if (words.isEmpty()) return
        graph.appScope.launch { runCatching { graph.words.recordEncounters(words) } }
    }

    fun noteLookup(chapterIndex: Int, word: String) {
        lookedUp.getOrPut(chapterIndex) { HashSet() } += word
    }

    /** Lexicon words (not names) of [chapter] that are still NEW and were not looked up in it during this visit. */
    fun unlookedNewWords(chapter: LoadedChapter, statuses: Map<String, WordStatus>): List<String> {
        val seen = lookedUp[chapter.index].orEmpty()
        return chapter.vocabulary.filter {
            (statuses[it] ?: WordStatus.NEW) == WordStatus.NEW && it !in seen && chapter.lexicon.contains(it)
        }
    }

    /** "I know the rest": marks [words] KNOWN (only those still NEW). */
    fun markRestKnown(words: List<String>) {
        if (words.isEmpty()) return
        graph.appScope.launch { runCatching { graph.words.markNewAsKnown(words) } }
    }

    /** Runs a write that must survive leaving the reader (status changes, new cards). */
    fun write(block: suspend () -> Unit) {
        graph.appScope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
    }

    /** Called when the screen leaves composition. */
    fun dispose() {
        val o = open ?: return
        markEncountered(o.chapter)
        val pos = ReadingPosition(o.chapter.index, currentParagraph)
        graph.appScope.launch { runCatching { graph.library.savePosition(bookId, pos) } }
    }

    /**
     * Fills [pinyin] for the NEW lexicon words of [chapter] that we don't have yet: book terms (idioms, set
     * phrases) from the term itself, dictionary words with one batched query per chunk. Names get none.
     */
    fun ensurePinyin(chapter: LoadedChapter, statuses: Map<String, WordStatus>) {
        val lex = chapter.lexicon
        val wanted = chapter.vocabulary.filter {
            (statuses[it] ?: WordStatus.NEW) == WordStatus.NEW && lex.contains(it) && pinyinRequested.add(it)
        }
        if (wanted.isEmpty()) return
        val (terms, dictWords) = wanted.partition { lex.term(it) != null }
        pinyin.putAll(terms.mapNotNull { w -> lex.term(w)?.pinyin?.let { w to it } })
        if (dictWords.isEmpty()) return
        scope.launch {
            for (batch in dictWords.chunked(200)) {
                val found = runCatching { graph.dictionary.lookupMany(batch) }.getOrNull()
                if (found == null) {
                    pinyinRequested.removeAll(batch.toSet()) // retry on the next request
                    continue
                }
                pinyin.putAll(found.mapNotNull { (w, e) -> e.firstOrNull()?.pinyin?.let { w to it } })
            }
        }
    }

    private fun prefetch(index: Int) {
        if (index !in chapters.indices || cache.containsKey(index)) return
        scope.launch { runCatching { load(index) } }
    }

    private suspend fun load(index: Int): LoadedChapter {
        // Failures travel inside the Result: a failed async child would otherwise cancel [scope].
        val pending = cache[index] ?: scope.async {
            runCatching {
                val parsed = graph.library.chapter(bookId, index)
                val lex = lexicon ?: firstLexicon.await()
                val tokens = withContext(Dispatchers.Default) {
                    val seg = Segmenter(lex)
                    parsed.paragraphs.map { seg.segment(it) }
                }
                LoadedChapter(index, parsed.title, parsed.paragraphs, tokens, lex)
            }
        }.also { cache[index] = it }
        val result = pending.await()
        if (result.isFailure && cache[index] === pending) cache.remove(index)
        return result.getOrThrow()
    }
}

/** The sentence span of [paragraph] containing [offset]; the whole paragraph if none. */
internal fun sentenceSpanAt(paragraph: String, offset: Int): IntRange {
    val spans = Sentences.split(paragraph)
    val span = spans.firstOrNull { offset >= it.start && offset < it.end }
        ?: spans.lastOrNull { it.start <= offset }
        ?: return paragraph.indices
    return span.start until span.end
}
