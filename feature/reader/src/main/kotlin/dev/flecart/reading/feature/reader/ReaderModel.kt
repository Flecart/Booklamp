package dev.flecart.reading.feature.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.ChapterRef
import dev.flecart.reading.data.repo.ReadingPosition
import dev.flecart.reading.model.Lexicon
import dev.flecart.reading.model.Token
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.text.Segmenter
import dev.flecart.reading.text.Sentences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A chapter with every paragraph already segmented. Immutable, safe to cache. */
internal class LoadedChapter(
    val index: Int,
    val title: String,
    val paragraphs: List<String>,
    val tokens: List<List<Token>>,
) {
    val distinctWords: Set<String> by lazy {
        tokens.asSequence().flatten().filter { it.isWord }.map { it.text }.toCollection(LinkedHashSet())
    }
}

/** The chapter on screen plus the paragraph to scroll to when it is first shown. */
internal class OpenChapter(val chapter: LoadedChapter, val startParagraph: Int)

/** Work that must finish even after the reader screen is gone (last position save, encounters). */
private val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * State holder for one book in the reader. All public members are touched on the main thread;
 * segmentation runs on [Dispatchers.Default].
 */
internal class ReaderModel(
    private val graph: AppGraph,
    val bookId: Long,
    private val scope: CoroutineScope,
) {
    var chapters by mutableStateOf<List<ChapterRef>>(emptyList())
        private set
    var open by mutableStateOf<OpenChapter?>(null)
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var lexicon by mutableStateOf<Lexicon?>(null)
        private set

    /** Tone-marked pinyin of NEW words, filled lazily when pinyin mode is on. */
    val pinyin = mutableStateMapOf<String, String>()
    private val pinyinRequested = HashSet<String>()

    /** Paragraph currently at the top of the screen (updated immediately; saved debounced). */
    var currentParagraph = 0

    private var lexiconLoad: Deferred<Result<Lexicon>>? = null
    private val cache = object : LinkedHashMap<Int, LoadedChapter>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, LoadedChapter>?) = size > 4
    }
    private val encountered = HashSet<Int>()
    private var loadJob: Job? = null
    private var prefetchJob: Job? = null

    fun start() {
        if (lexiconLoad != null) return
        // Failures are carried in the Result so they surface as an error state instead of cancelling [scope].
        lexiconLoad = scope.async { runCatching { graph.dictionary.lexicon() }.onSuccess { lexicon = it } }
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

    fun openChapter(index: Int, paragraph: Int = 0, save: Boolean = true) {
        if (index !in chapters.indices) return
        open?.let { markEncountered(it.chapter) }
        loadJob?.cancel()
        loading = true
        loadJob = scope.launch {
            try {
                val ch = load(index)
                val start = paragraph.coerceIn(0, (ch.paragraphs.size - 1).coerceAtLeast(0))
                currentParagraph = start
                open = OpenChapter(ch, start)
                error = null
                if (save) savePosition(start)
                prefetch(index + 1)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Could not load chapter ${index + 1}: ${e.message ?: e::class.java.simpleName}"
            } finally {
                loading = false
            }
        }
    }

    fun hasPrevious() = (open?.chapter?.index ?: 0) > 0
    fun hasNext() = open?.chapter?.index?.let { it < chapters.size - 1 } ?: false
    fun previous() { open?.chapter?.index?.let { openChapter(it - 1) } }
    fun next() { open?.chapter?.index?.let { openChapter(it + 1) } }

    fun savePosition(paragraph: Int) {
        val ch = open?.chapter ?: return
        scope.launch { runCatching { graph.library.savePosition(bookId, ReadingPosition(ch.index, paragraph)) } }
    }

    /** Records the chapter's distinct words as encountered, at most once per chapter visit of this screen. */
    fun markEncountered(chapter: LoadedChapter) {
        if (!encountered.add(chapter.index)) return
        val words = chapter.distinctWords.toList()
        if (words.isEmpty()) return
        flushScope.launch { runCatching { graph.words.recordEncounters(words) } }
    }

    /** Called when the screen leaves composition. */
    fun dispose() {
        val o = open ?: return
        markEncountered(o.chapter)
        val pos = ReadingPosition(o.chapter.index, currentParagraph)
        flushScope.launch { runCatching { graph.library.savePosition(bookId, pos) } }
    }

    /** Looks up pinyin for the NEW dictionary words of [chapter] that we don't have yet. */
    fun ensurePinyin(chapter: LoadedChapter, statuses: Map<String, WordStatus>) {
        val lex = lexicon ?: return
        val wanted = chapter.distinctWords.filter {
            (statuses[it] ?: WordStatus.NEW) == WordStatus.NEW && lex.contains(it) && pinyinRequested.add(it)
        }
        if (wanted.isEmpty()) return
        scope.launch {
            for (batch in wanted.chunked(40)) {
                val found = HashMap<String, String>()
                for (w in batch) {
                    val entries = runCatching { graph.dictionary.lookup(w) }.getOrDefault(emptyList())
                    entries.firstOrNull()?.pinyin?.let { found[w] = it }
                }
                pinyin.putAll(found)
            }
        }
    }

    private fun prefetch(index: Int) {
        if (index !in chapters.indices || cache.containsKey(index)) return
        prefetchJob?.cancel()
        prefetchJob = scope.launch { runCatching { load(index) } }
    }

    private suspend fun load(index: Int): LoadedChapter {
        cache[index]?.let { return it }
        val parsed = graph.library.chapter(bookId, index)
        val lex = lexiconLoad!!.await().getOrThrow()
        val tokens = withContext(Dispatchers.Default) {
            val seg = Segmenter(lex)
            parsed.paragraphs.map { seg.segment(it) }
        }
        return LoadedChapter(index, parsed.title, parsed.paragraphs, tokens).also { cache[index] = it }
    }
}

/** The sentence (per [Sentences.split]) of [paragraph] that contains char offset [offset]; the paragraph if none. */
internal fun sentenceAt(paragraph: String, offset: Int): String {
    val spans = Sentences.split(paragraph)
    val span = spans.firstOrNull { offset >= it.start && offset < it.end }
        ?: spans.lastOrNull { it.start <= offset }
        ?: return paragraph
    return paragraph.substring(span.start, span.end)
}
