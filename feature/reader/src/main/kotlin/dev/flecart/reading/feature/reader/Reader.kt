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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.model.Token
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.ui.Brand
import dev.flecart.reading.ui.rememberSpeech
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

internal object ReaderTags {
    const val LIST = "reader_list"
    const val LOADING = "reader_loading"
    const val ERROR = "reader_error"
    const val TITLE = "reader_title"
    const val PREV = "reader_prev"
    const val NEXT = "reader_next"
    const val CHAPTERS = "reader_chapters"
    const val PINYIN = "reader_pinyin_toggle"
    const val FONT = "reader_font"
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
    const val AI_BANNER = "ai_banner"
    fun paragraph(i: Int) = "paragraph_$i"
    fun chapterItem(i: Int) = "chapter_item_$i"
}

internal const val MIN_FONT = 14f
internal const val MAX_FONT = 32f
private const val HEADER_ITEMS = 1
private const val END_KEY = "chapter-end"

/** What the user tapped: a word in its sentence and paragraph. */
internal data class WordSelection(val word: String, val sentence: String, val paragraph: String, val chapterIndex: Int)

/** What the user long-pressed: the sentence around a word. */
internal data class SentenceSelection(val word: String, val sentence: String, val paragraph: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderContent(
    graph: AppGraph,
    bookId: Long,
    onBack: () -> Unit,
    onChapterTalk: (bookId: Long, chapterIndex: Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val model = remember(graph, bookId) { ReaderModel(graph, bookId, scope) }
    LaunchedEffect(model) { model.start() }
    DisposableEffect(model) { onDispose { model.dispose() } }

    val statuses by remember(graph) { graph.words.statuses() }.collectAsState(initial = emptyMap())
    val lexicon = model.lexicon
    val inLexicon: (String) -> Boolean = remember(lexicon) { { w -> lexicon?.contains(w) ?: false } }
    var fontSize by rememberSaveable { mutableFloatStateOf(20f) }
    var showPinyin by rememberSaveable { mutableStateOf(false) }
    var showChapters by remember { mutableStateOf(false) }
    var wordSel by remember { mutableStateOf<WordSelection?>(null) }
    var sentenceSel by remember { mutableStateOf<SentenceSelection?>(null) }
    val speech = rememberSpeech()
    val open = model.open

    if (showPinyin && open != null) {
        LaunchedEffect(open.chapter, statuses, lexicon) { model.ensurePinyin(open.chapter, statuses) }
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
                onPinyin = { showPinyin = it },
                fontSize = fontSize,
                onFontSize = { fontSize = it.coerceIn(MIN_FONT, MAX_FONT) },
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when {
                open != null -> key(open) {
                    ChapterPage(
                        model = model,
                        open = open,
                        statuses = statuses,
                        inLexicon = inLexicon,
                        fontSize = fontSize.sp,
                        showPinyin = showPinyin,
                        onWordTap = { para, token ->
                            val text = open.chapter.paragraphs[para]
                            wordSel = WordSelection(token.text, sentenceAt(text, token.start), text, open.chapter.index)
                        },
                        onWordLongPress = { para, token ->
                            val text = open.chapter.paragraphs[para]
                            sentenceSel = SentenceSelection(token.text, sentenceAt(text, token.start), text)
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
    wordSel?.let { sel ->
        WordSheet(
            graph = graph,
            bookId = bookId,
            selection = sel,
            status = statuses[sel.word] ?: WordStatus.NEW,
            speech = speech,
            scope = scope,
            onDismiss = { wordSel = null },
        )
    }
    sentenceSel?.let { sel ->
        SentenceSheet(graph = graph, selection = sel, onDismiss = { sentenceSel = null })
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
) {
    var fontMenu by remember { mutableStateOf(false) }
    TopAppBar(
        windowInsets = WindowInsets(0),
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        },
        title = {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag(ReaderTags.TITLE))
        },
        actions = {
            IconButton(onClick = onPrevious, enabled = hasPrevious, modifier = Modifier.testTag(ReaderTags.PREV)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous chapter")
            }
            IconButton(onClick = onChapters, modifier = Modifier.testTag(ReaderTags.CHAPTERS)) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Chapters 目录")
            }
            IconButton(onClick = onNext, enabled = hasNext, modifier = Modifier.testTag(ReaderTags.NEXT)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next chapter")
            }
            IconToggleButton(checked = showPinyin, onCheckedChange = onPinyin, modifier = Modifier.testTag(ReaderTags.PINYIN)) {
                Text(
                    "拼",
                    fontSize = 18.sp,
                    fontWeight = if (showPinyin) FontWeight.Bold else FontWeight.Normal,
                    color = if (showPinyin) Brand.Seal else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { fontMenu = true }, modifier = Modifier.testTag(ReaderTags.FONT)) {
                    Text("Aa", fontSize = 16.sp)
                }
                DropdownMenu(expanded = fontMenu, onDismissRequest = { fontMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Larger  A+") },
                        enabled = fontSize < MAX_FONT,
                        onClick = { onFontSize(fontSize + 2f) },
                        modifier = Modifier.testTag(ReaderTags.FONT_LARGER),
                    )
                    DropdownMenuItem(
                        text = { Text("Smaller  A−") },
                        enabled = fontSize > MIN_FONT,
                        onClick = { onFontSize(fontSize - 2f) },
                        modifier = Modifier.testTag(ReaderTags.FONT_SMALLER),
                    )
                    DropdownMenuItem(text = { Text("Size ${fontSize.toInt()} sp", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                        enabled = false, onClick = {})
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
    inLexicon: (String) -> Boolean,
    fontSize: TextUnit,
    showPinyin: Boolean,
    onWordTap: (paragraph: Int, token: Token) -> Unit,
    onWordLongPress: (paragraph: Int, token: Token) -> Unit,
    onChapterTalk: () -> Unit,
) {
    val chapter = open.chapter
    val lastParagraph = (chapter.paragraphs.size - 1).coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = if (open.startParagraph > 0) open.startParagraph + HEADER_ITEMS else 0)

    // Save the reading position as the user scrolls (debounced; the initial position is not re-saved).
    LaunchedEffect(listState, chapter) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .map { (it - HEADER_ITEMS).coerceIn(0, lastParagraph) }
            .distinctUntilChanged()
            .drop(1)
            .onEach { model.currentParagraph = it }
            .debounce(600)
            .collect { model.savePosition(it) }
    }
    // Reaching the end card counts as having read the chapter.
    LaunchedEffect(listState, chapter) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == END_KEY } }.first { it }
        model.markEncountered(chapter)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(ReaderTags.LIST),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy((fontSize.value * 0.6f).dp),
    ) {
        item(key = "chapter-header") {
            Text(
                chapter.title,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
            )
        }
        itemsIndexed(chapter.paragraphs, key = { i, _ -> i }, contentType = { _, _ -> if (showPinyin) "pinyin" else "text" }) { i, text ->
            val tokens = chapter.tokens[i]
            if (showPinyin) {
                PinyinParagraph(
                    index = i, tokens = tokens, statuses = statuses, inLexicon = inLexicon, pinyin = model.pinyin,
                    fontSize = fontSize, onTap = { onWordTap(i, it) }, onLongPress = { onWordLongPress(i, it) },
                )
            } else {
                ParagraphText(
                    index = i, text = text, tokens = tokens, statuses = statuses, inLexicon = inLexicon,
                    fontSize = fontSize, onTap = { onWordTap(i, it) }, onLongPress = { onWordLongPress(i, it) },
                )
            }
        }
        item(key = END_KEY) {
            EndOfChapterCard(
                hasNext = model.hasNext(),
                onChapterTalk = onChapterTalk,
                onNext = model::next,
            )
        }
    }
}

@Composable
private fun EndOfChapterCard(hasNext: Boolean, onChapterTalk: () -> Unit, onNext: () -> Unit) {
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
            Spacer(Modifier.height(16.dp))
            Button(onClick = onChapterTalk, modifier = Modifier.fillMaxWidth().testTag(ReaderTags.CHAPTER_TALK)) {
                Text("Chapter talk with tutor 和老师聊这一章")
            }
            if (hasNext) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onNext, modifier = Modifier.fillMaxWidth().testTag(ReaderTags.NEXT_CHAPTER)) {
                    Text("Next chapter 下一章")
                }
            }
        }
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
