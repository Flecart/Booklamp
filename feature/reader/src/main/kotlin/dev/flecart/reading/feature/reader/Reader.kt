package dev.flecart.reading.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.Token
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.ui.Brand
import dev.flecart.reading.text.Coverage
import dev.flecart.reading.text.PreReading
import dev.flecart.reading.ui.ReaderPrefs
import dev.flecart.reading.ui.rememberSpeech
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

internal object ReaderTags {
    const val LIST = "reader_list"
    const val PLECO = "reader_pleco"
    const val LOADING = "reader_loading"
    const val ERROR = "reader_error"
    const val TITLE = "reader_title"
    const val PREV = "reader_prev"
    const val NEXT = "reader_next"
    const val PINYIN = "reader_pinyin_toggle"
    const val FONT_SMALLER = "reader_font_smaller"
    const val FONT_LARGER = "reader_font_larger"
    const val CHAPTER_END = "chapter_end"
    const val CHAPTER_TALK = "chapter_talk"
    const val NEXT_CHAPTER = "chapter_next"
    const val WORD_SHEET = "word_sheet"
    const val WORD_ADD = "word_add"
    const val WORD_KNOWN = "word_known"
    const val WORD_IGNORE = "word_ignore"
    const val WORD_SPEAK = "word_speak"
    const val WORD_DEFS = "word_definitions"
    const val SENTENCE_SHEET = "sentence_sheet"
    const val EXPLAIN = "explain_button"
    const val EXPLAIN_LOADING = "explain_loading"
    const val EXPLAIN_REPLY = "explain_reply"
    const val EXPLAIN_ERROR = "explain_error"
    const val AI_BANNER = "reader_ai_banner"
    const val PRE_READING = "pre_reading"
    const val PRE_READING_TOGGLE = "pre_reading_toggle"
    const val PRE_READING_ADD_ALL = "pre_reading_add_all"
    const val COVERAGE = "chapter_coverage"
    const val KNOW_REST = "chapter_know_rest"
    const val KNOW_REST_CONFIRM = "chapter_know_rest_confirm"
    const val KNOW_REST_DIALOG = "chapter_know_rest_dialog"
    const val SENTENCE_IN_SHEET = "word_sheet_sentence"
    const val WORD_ASK_AI = "word_ask_ai"
    const val WORD_REVIEW = "word_review"
    const val WORD_SHOW_ANSWER = "word_review_show"
    fun rate(r: dev.flecart.reading.model.Rating) = "word_review_rate_${r.name}"
    const val WORD_REVIEWED = "word_reviewed"
    const val WORD_TERM_KIND = "word_term_kind"
    const val EXPLAIN_STREAMING = "explain_streaming"
    const val EXPLAIN_INPUT = "explain_input"
    const val EXPLAIN_SEND = "explain_send"
    const val MORE = "reader_more"
    const val PAST_CHATS = "word_past_chats"
    const val MENU_CHARACTERS = "reader_menu_characters"
    const val MENU_CHAPTER_TALK = "reader_menu_chapter_talk"
    const val CHARACTERS_SHEET = "characters_sheet"
    const val CHARACTERS_FIND = "characters_find"
    const val CHARACTERS_PROGRESS = "characters_progress"
    const val CHARACTERS_RESULT = "characters_result"
    fun preReadingWord(w: String) = "pre_reading_word_$w"
    fun preReadingAdd(w: String) = "pre_reading_add_$w"
    fun paragraph(i: Int) = "paragraph_$i"
    fun chapterItem(i: Int) = "chapter_item_$i"
    fun explainChip(i: Int) = "explain_chip_$i"
    fun pastChat(i: Int) = "past_chat_$i"
    fun term(text: String) = "term_$text"
}

internal const val MIN_FONT = ReaderPrefs.MIN_FONT_SP.toFloat()
internal const val MAX_FONT = ReaderPrefs.MAX_FONT_SP.toFloat()
private const val HEADER_ITEMS = 1
private const val END_KEY = "chapter-end"
/** How far ahead a review may be done in the text; FSRS counts the real elapsed time, so early reviews add less. */
private const val REVIEW_AHEAD_MS = 2 * 86_400_000L

/**
 * What the user tapped: a word in its sentence and paragraph; [offsetInSentence] locates the tapped occurrence.
 * [sentenceWords] are the sentence's word tokens, for asking the AI about it.
 */
internal data class WordSelection(
    val word: String,
    val sentence: String,
    val paragraph: String,
    val chapterIndex: Int,
    val offsetInSentence: Int = -1,
    val sentenceWords: List<String> = emptyList(),
)

/**
 * A sentence to explain: [words] are its word tokens; [question], if set, is sent as the first message
 * right away (instead of waiting for the "Explain" button). [word] is the word the question is about, if any.
 */
internal data class SentenceSelection(
    val sentence: String,
    val paragraph: String,
    val words: List<String>,
    val question: String? = null,
    val word: String? = null,
)

/** The word tokens of [tokens] inside the char range [span]. */
private fun wordsIn(tokens: List<Token>, span: IntRange) =
    tokens.filter { it.isWord && it.start >= span.first && it.end <= span.last + 1 }.map { it.text }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderContent(
    graph: AppGraph,
    bookId: Long,
    onBack: () -> Unit,
    onChapterTalk: (bookId: Long, chapterIndex: Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val lookedUp = rememberSaveable(bookId) { HashMap<Int, HashSet<String>>() }
    val model = remember(graph, bookId) { ReaderModel(graph, bookId, scope, lookedUp) }
    LaunchedEffect(model) { model.start() }
    DisposableEffect(model) { onDispose { model.dispose() } }

    val statuses by remember(graph) { graph.words.statuses() }.collectAsState(initial = emptyMap())
    // Words whose review is due within 2 days (when the book was opened): met in the text, they can be reviewed in place.
    val dueWords by remember(graph) { graph.cards.dueInReading(System.currentTimeMillis() + REVIEW_AHEAD_MS) }
        .collectAsState(initial = emptySet())
    val context = LocalContext.current
    var fontSize by rememberSaveable { mutableFloatStateOf(ReaderPrefs.DEFAULT_FONT_SP.toFloat()) }
    var showPinyin by rememberSaveable { mutableStateOf(ReaderPrefs.DEFAULT_PINYIN_UNKNOWN) }
    // Settings defaults, read once off the main thread; skipped after a config change or once the user changed them here.
    var prefsSettled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (prefsSettled) return@LaunchedEffect
        val v = runCatching { withContext(Dispatchers.IO) { ReaderPrefs.read(context) } }.getOrNull()
        if (!prefsSettled && v != null) {
            fontSize = v.fontSp.toFloat()
            showPinyin = v.pinyinUnknown
        }
        prefsSettled = true
    }
    fun persistPrefs() {
        prefsSettled = true
        val v = ReaderPrefs.Values(fontSp = fontSize.toInt(), pinyinUnknown = showPinyin)
        graph.appScope.launch(Dispatchers.IO) { runCatching { ReaderPrefs.write(context, v) } }
    }
    var showChapters by remember { mutableStateOf(false) }
    var showCharacters by remember { mutableStateOf(false) }
    var wordSel by remember { mutableStateOf<WordSelection?>(null) }
    var sentenceSel by remember { mutableStateOf<SentenceSelection?>(null) }
    val speech = rememberSpeech()
    val open = model.open
    val chats = remember(context) { ExplainCache(File(context.filesDir, "explain"), legacy = File(context.cacheDir, "explain")) }
    var askMark by remember(bookId) { mutableStateOf<AskMark?>(null) }
    LaunchedEffect(bookId) { askMark = withContext(Dispatchers.IO) { runCatching { AskMark.read(context, bookId) }.getOrNull() } }

    if (showPinyin && open != null) {
        LaunchedEffect(open.chapter, statuses) { model.ensurePinyin(open.chapter, statuses) }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            ReaderTopBar(
                title = open?.chapter?.title ?: "",
                onBack = onBack,
                hasPrevious = model.hasPrevious(),
                hasNext = model.hasNext(),
                onPrevious = model::previous,
                onNext = model::next,
                onChapters = { showChapters = true },
                showPinyin = showPinyin,
                onPinyin = { showPinyin = it; persistPrefs() },
                fontSize = fontSize,
                onFontSize = { fontSize = it.coerceIn(MIN_FONT, MAX_FONT); persistPrefs() },
                onCharacters = { showCharacters = true },
                onChapterTalk = open?.let { o -> { onChapterTalk(bookId, o.chapter.index) } },
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when {
                // Keyed by visit, not chapter: re-segmenting after new book terms keeps the page and its scroll.
                open != null -> key(open.visit) {
                    ChapterPage(
                        model = model,
                        open = open,
                        statuses = statuses,
                        dueWords = dueWords,
                        fontSize = fontSize.sp,
                        showPinyin = showPinyin,
                        askMark = askMark,
                        onWordTap = { para, token ->
                            val text = open.chapter.paragraphs[para]
                            val span = sentenceSpanAt(text, token.start)
                            model.noteLookup(open.chapter.index, token.text)
                            wordSel = WordSelection(
                                token.text, text.substring(span.first, span.last + 1), text, open.chapter.index,
                                offsetInSentence = token.start - span.first,
                                sentenceWords = wordsIn(open.chapter.tokens[para], span),
                            )
                        },
                        onWordLongPress = { para, token ->
                            val text = open.chapter.paragraphs[para]
                            val span = sentenceSpanAt(text, token.start)
                            val mark = AskMark(open.chapter.index, para, span.first, span.last + 1)
                            askMark = mark
                            graph.appScope.launch(Dispatchers.IO) { runCatching { AskMark.write(context, bookId, mark) } }
                            sentenceSel = SentenceSelection(
                                text.substring(span.first, span.last + 1), text, wordsIn(open.chapter.tokens[para], span),
                            )
                        },
                        onChapterTalk = { onChapterTalk(bookId, open.chapter.index) },
                    )
                }
                model.error != null -> Text(
                    model.error.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(32.dp).testTag(ReaderTags.ERROR),
                )
                else -> CircularProgressIndicator(Modifier.align(Alignment.Center).testTag(ReaderTags.LOADING))
            }
            if (open != null && model.loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
            }
            if (open != null && model.error != null) {
                Text(model.error.orEmpty(), color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).testTag(ReaderTags.ERROR))
            }
        }
    }

    if (showChapters) {
        ChapterSheet(
            chapters = model.chapters.map { it.index to it.title },
            current = open?.chapter?.index ?: -1,
            onPick = { showChapters = false; model.openChapter(it) },
            onDismiss = { showChapters = false },
        )
    }
    if (showCharacters) {
        CharactersSheet(
            graph = graph,
            bookId = bookId,
            chapterIndex = open?.chapter?.index,
            onDismiss = { showCharacters = false },
        )
    }
    wordSel?.let { sel ->
        WordSheet(
            graph = graph,
            bookId = bookId,
            selection = sel,
            term = model.lexicon?.term(sel.word),
            status = statuses[sel.word] ?: WordStatus.NEW,
            due = sel.word in dueWords,
            speech = speech,
            write = model::write,
            chats = chats,
            onOpenChat = { wordSel = null; sentenceSel = it },
            onAskAi = {
                wordSel = null
                sentenceSel = SentenceSelection(sel.sentence, sel.paragraph, sel.sentenceWords, question = askAboutWord(sel.word), word = sel.word)
            },
            onDismiss = { wordSel = null },
        )
    }
    val sel = sentenceSel
    val lexicon = model.lexicon
    if (sel != null && lexicon != null) {
        key(sel) { SentenceSheet(graph = graph, selection = sel, lexicon = lexicon, chats = chats, onOpenChat = { sentenceSel = it }, onDismiss = { sentenceSel = null }) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderTopBar(
    title: String,
    onBack: () -> Unit,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onChapters: () -> Unit,
    showPinyin: Boolean,
    onPinyin: (Boolean) -> Unit,
    fontSize: Float,
    onFontSize: (Float) -> Unit,
    onCharacters: () -> Unit,
    /** null until a chapter is open. */
    onChapterTalk: (() -> Unit)?,
) {
    var moreMenu by remember { mutableStateOf(false) }
    // Compact: four 40dp actions, so a narrow phone (e.g. 384dp wide) still shows most of the title.
    val action = Modifier.size(40.dp)
    TopAppBar(
        windowInsets = WindowInsets(0),
        expandedHeight = 52.dp,
        navigationIcon = {
            IconButton(onClick = onBack, modifier = action) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        },
        title = {
            // Tapping the title opens the chapter list.
            Row(
                Modifier.clickable(onClickLabel = "Chapters 目录", onClick = onChapters).testTag(ReaderTags.TITLE),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        actions = {
            IconButton(onClick = onPrevious, enabled = hasPrevious, modifier = action.testTag(ReaderTags.PREV)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous chapter")
            }
            IconButton(onClick = onNext, enabled = hasNext, modifier = action.testTag(ReaderTags.NEXT)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next chapter")
            }
            IconToggleButton(
                checked = showPinyin,
                onCheckedChange = onPinyin,
                modifier = action.testTag(ReaderTags.PINYIN).semantics {
                    contentDescription = if (showPinyin) "Hide pinyin 隐藏拼音" else "Show pinyin over new words 显示拼音"
                },
            ) {
                Text(
                    "拼",
                    fontSize = 18.sp,
                    fontWeight = if (showPinyin) FontWeight.Bold else FontWeight.Normal,
                    color = if (showPinyin) Brand.Seal else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { moreMenu = true }, modifier = action.testTag(ReaderTags.MORE)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More 更多")
                }
                DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                    // The size items keep the menu open, so the size can be changed in several steps.
                    DropdownMenuItem(
                        text = { Text("Larger text  A+") },
                        enabled = fontSize < MAX_FONT,
                        onClick = { onFontSize(fontSize + 2f) },
                        modifier = Modifier.testTag(ReaderTags.FONT_LARGER),
                    )
                    DropdownMenuItem(
                        text = { Text("Smaller text  A−") },
                        enabled = fontSize > MIN_FONT,
                        onClick = { onFontSize(fontSize - 2f) },
                        modifier = Modifier.testTag(ReaderTags.FONT_SMALLER),
                    )
                    DropdownMenuItem(text = { Text("Size ${fontSize.toInt()} sp", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                        enabled = false, onClick = {})
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Characters 人物") },
                        onClick = { moreMenu = false; onCharacters() },
                        modifier = Modifier.testTag(ReaderTags.MENU_CHARACTERS),
                    )
                    DropdownMenuItem(
                        text = { Text("Chapter talk 和老师聊") },
                        enabled = onChapterTalk != null,
                        onClick = { moreMenu = false; onChapterTalk?.invoke() },
                        modifier = Modifier.testTag(ReaderTags.MENU_CHAPTER_TALK),
                    )
                }
            }
        },
    )
}

@OptIn(FlowPreview::class)
@Composable
private fun ChapterPage(
    model: ReaderModel,
    open: OpenChapter,
    statuses: Map<String, WordStatus>,
    dueWords: Set<String>,
    fontSize: TextUnit,
    showPinyin: Boolean,
    /** The latest long-pressed sentence of the book; marked if it is in this chapter. */
    askMark: AskMark?,
    onWordTap: (paragraph: Int, token: Token) -> Unit,
    onWordLongPress: (paragraph: Int, token: Token) -> Unit,
    onChapterTalk: () -> Unit,
) {
    val chapter = open.chapter
    val lexicon = chapter.lexicon
    val lastParagraph = (chapter.paragraphs.size - 1).coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = if (open.startParagraph > 0) open.startParagraph + HEADER_ITEMS else 0)

    // Save the reading position as the user scrolls (debounced; the initial position is not re-saved).
    // Emissions are tagged with this page's chapter, so a late save after a chapter switch is dropped by the model.
    LaunchedEffect(listState, chapter.index) {
        val chapterIndex = chapter.index
        snapshotFlow { listState.firstVisibleItemIndex }
            .map { (it - HEADER_ITEMS).coerceIn(0, lastParagraph) }
            .distinctUntilChanged()
            .drop(1)
            .onEach { model.onScrolled(chapterIndex, it) }
            .debounce(600)
            .collect { model.savePosition(chapterIndex, it) }
    }
    // Reaching the end card counts as having read the chapter.
    LaunchedEffect(listState, chapter) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == END_KEY } }.first { it }
        model.markEncountered(chapter)
    }

    // Names are not vocabulary: never pre-taught, and left out of coverage.
    val allTokens = remember(chapter) { chapter.tokens.flatten() }
    val preWords = remember(allTokens, statuses) {
        PreReading.rank(allTokens, { isKnownStatus(statuses[it]) || lexicon.isName(it) }, lexicon, limit = PRE_READING_COUNT)
    }
    val coverage = remember(allTokens, statuses) {
        Coverage.known(allTokens.filterNot { lexicon.isName(it.text) }) { isKnownStatus(statuses[it]) }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(ReaderTags.LIST),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy((fontSize.value * 0.6f).dp),
    ) {
        // The pre-reading card lives inside the header item so paragraph item indices stay fixed.
        item(key = "chapter-header") {
            Column {
                Text(
                    chapter.title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
                )
                if (preWords.isNotEmpty()) {
                    PreReadingCard(
                        model = model,
                        chapter = chapter,
                        words = preWords,
                        statuses = statuses,
                    )
                }
            }
        }
        itemsIndexed(chapter.paragraphs, key = { i, _ -> i }, contentType = { _, _ -> if (showPinyin) "pinyin" else "text" }) { i, text ->
            val tokens = chapter.tokens[i]
            val marked = askMark?.takeIf { it.chapter == chapter.index && it.paragraph == i }?.let { it.start until it.end }
            if (showPinyin) {
                PinyinParagraph(
                    index = i, tokens = tokens, statuses = statuses, lexicon = lexicon, due = dueWords, pinyin = model.pinyin,
                    fontSize = fontSize, marked = marked, onTap = { onWordTap(i, it) }, onLongPress = { onWordLongPress(i, it) },
                )
            } else {
                ParagraphText(
                    index = i, text = text, tokens = tokens, statuses = statuses, lexicon = lexicon, due = dueWords,
                    fontSize = fontSize, marked = marked, onTap = { onWordTap(i, it) }, onLongPress = { onWordLongPress(i, it) },
                )
            }
        }
        item(key = END_KEY) {
            EndOfChapterCard(
                coverage = coverage,
                hasNext = model.hasNext(),
                restCount = { model.unlookedNewWords(chapter, statuses) },
                onKnowRest = model::markRestKnown,
                onChapterTalk = onChapterTalk,
                onNext = model::next,
            )
        }
    }
}

private const val PRE_READING_COUNT = 8
private const val PRE_READING_EXPAND_MIN = 3

/** "Words to know first": the chapter's most useful unknown words, with pinyin, a gloss and add-to-review. */
@Composable
private fun PreReadingCard(
    model: ReaderModel,
    chapter: LoadedChapter,
    words: List<String>,
    statuses: Map<String, WordStatus>,
) {
    val graph = model.graph
    var expanded by rememberSaveable(chapter.index) { mutableStateOf(words.size >= PRE_READING_EXPAND_MIN) }
    val entries by produceState<Map<String, DictEntry>>(emptyMap(), words) {
        value = runCatching { graph.dictionary.lookupMany(words) }.getOrNull()
            ?.mapNotNull { (w, e) -> e.firstOrNull()?.let { w to it } }?.toMap().orEmpty()
    }
    fun add(word: String) = model.write {
        val (sentence, _) = firstSentenceWith(chapter, word)
        graph.cards.addCardsForWord(word, sentence, model.bookId, chapter.index)
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag(ReaderTags.PRE_READING),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.testTag(ReaderTags.PRE_READING_TOGGLE),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Words to know first 先学这些词",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                )
                Text(
                    if (expanded) "Hide 收起" else "Show ${words.size} 展开",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                for (w in words) {
                    val e = entries[w]
                    val learning = statuses[w] == WordStatus.LEARNING
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag(ReaderTags.preReadingWord(w)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(w, style = MaterialTheme.typography.titleMedium, modifier = Modifier.widthIn(min = 56.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            if (e != null) {
                                Text(e.pinyin, style = MaterialTheme.typography.labelMedium, color = Brand.Seal, maxLines = 1)
                                e.definitions.firstOrNull()?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        if (learning) {
                            Icon(Icons.Filled.Check, contentDescription = "In review 已加入", tint = Brand.Flame,
                                modifier = Modifier.padding(12.dp))
                        } else {
                            IconButton(onClick = { add(w) }, modifier = Modifier.testTag(ReaderTags.preReadingAdd(w))) {
                                Icon(Icons.Filled.Add, contentDescription = "Add $w to review 加入复习")
                            }
                        }
                    }
                }
                val pending = words.filter { statuses[it] != WordStatus.LEARNING }
                TextButton(
                    onClick = { pending.forEach(::add) },
                    enabled = pending.isNotEmpty(),
                    modifier = Modifier.align(Alignment.End).testTag(ReaderTags.PRE_READING_ADD_ALL),
                ) { Text("Add all to review 全部加入复习") }
            }
        }
    }
}

/** First sentence of [chapter] containing [word] as a token, and its paragraph; (null, -1) if absent. */
internal fun firstSentenceWith(chapter: LoadedChapter, word: String): Pair<String?, Int> {
    chapter.tokens.forEachIndexed { p, tokens ->
        tokens.firstOrNull { it.isWord && it.text == word }?.let { t ->
            val text = chapter.paragraphs[p]
            val span = sentenceSpanAt(text, t.start)
            return text.substring(span.first, span.last + 1) to p
        }
    }
    return null to -1
}

@Composable
private fun EndOfChapterCard(
    coverage: Double,
    hasNext: Boolean,
    restCount: () -> List<String>,
    onKnowRest: (List<String>) -> Unit,
    onChapterTalk: () -> Unit,
    onNext: () -> Unit,
) {
    var confirm by remember { mutableStateOf<List<String>?>(null) }
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 48.dp).testTag(ReaderTags.CHAPTER_END),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("本章完", style = MaterialTheme.typography.titleMedium, color = Brand.Flame)
            Text("End of chapter", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text(
                "You knew ${(coverage * 100).roundToInt()}% of this chapter",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(ReaderTags.COVERAGE),
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onChapterTalk, modifier = Modifier.fillMaxWidth().testTag(ReaderTags.CHAPTER_TALK)) {
                Text("Chapter talk with tutor 和老师聊这一章")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { confirm = restCount() },
                modifier = Modifier.fillMaxWidth().testTag(ReaderTags.KNOW_REST),
            ) { Text("I know the rest 其余都认识") }
            if (hasNext) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onNext, modifier = Modifier.fillMaxWidth().testTag(ReaderTags.NEXT_CHAPTER)) {
                    Text("Next chapter 下一章")
                }
            }
        }
    }
    confirm?.let { words ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            modifier = Modifier.testTag(ReaderTags.KNOW_REST_DIALOG),
            title = { Text("I know the rest 其余都认识") },
            text = {
                Text(
                    if (words.isEmpty()) "No new words left in this chapter. 本章没有剩下的生词。"
                    else "Mark ${words.size} new words you did not look up as known? 把没查过的 ${words.size} 个生词标为认识？",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onKnowRest(words); confirm = null },
                    enabled = words.isNotEmpty(),
                    modifier = Modifier.testTag(ReaderTags.KNOW_REST_CONFIRM),
                ) { Text("Mark known 标为认识") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel 取消") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChapterSheet(chapters: List<Pair<Int, String>>, current: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text("目录 Chapters", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        val state = rememberLazyListState(initialFirstVisibleItemIndex = (current - 3).coerceAtLeast(0))
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 32.dp)) {
            itemsIndexed(chapters, key = { _, c -> c.first }) { _, (index, title) ->
                val selected = index == current
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(index) }
                        .then(if (selected) Modifier.background(MaterialTheme.colorScheme.surfaceVariant) else Modifier)
                        .padding(horizontal = 24.dp, vertical = 14.dp)
                        .testTag(ReaderTags.chapterItem(index)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${index + 1}", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 40.dp))
                    Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}
