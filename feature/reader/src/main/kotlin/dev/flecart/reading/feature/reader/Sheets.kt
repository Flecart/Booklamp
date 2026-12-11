package dev.flecart.reading.feature.reader

import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import dev.flecart.reading.ui.aiText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flecart.reading.ai.TutorProtocol
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.feature.settings.AiStatusBanner
import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.text.BookLexicon
import dev.flecart.reading.ui.Brand
import dev.flecart.reading.ui.Speech
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WordSheet(
    graph: AppGraph,
    bookId: Long,
    selection: WordSelection,
    /** The book's term for the word (name, idiom…), if any. */
    term: BookTerm?,
    status: WordStatus,
    /** Its review is due: the sheet first asks whether the word is remembered, with the meaning hidden. */
    due: Boolean = false,
    speech: Speech,
    write: (suspend () -> Unit) -> Unit,
    /** Saved AI chats: the ones about this word (or its sentences) are listed under the actions. */
    chats: ExplainCache,
    onOpenChat: (SentenceSelection) -> Unit,
    onAskAi: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Names are not vocabulary: no lookup record, no status, no review actions.
    val isName = term?.isName == true
    val entries by produceState<List<DictEntry>?>(null, selection) {
        value = runCatching { graph.dictionary.lookup(selection.word) }.getOrDefault(emptyList())
    }
    // In-place review: decided once when the sheet opens, so it does not vanish when the answer moves the due date.
    val reviewing = remember(selection) { due && !isName }
    // Anki style: the meaning is hidden until "显示答案", then rated with the 4 buttons.
    var revealed by remember(selection) { mutableStateOf(false) }
    var answered by remember(selection) { mutableStateOf<Rating?>(null) }
    val hidden = reviewing && !revealed
    val pending = reviewing && answered == null
    LaunchedEffect(selection) {
        if (isName || reviewing) return@LaunchedEffect
        write { graph.words.recordLookup(selection.word, selection.sentence, bookId) }
        // A word with cards looked up again is not known yet: its review comes sooner.
        write { graph.cards.lookedUpInReading(selection.word, System.currentTimeMillis()) }
    }
    fun answer(rating: Rating) {
        answered = rating
        write { graph.cards.reviewInReading(selection.word, rating, System.currentTimeMillis(), selection.sentence) }
        if (rating == Rating.AGAIN) write { graph.words.recordLookup(selection.word, selection.sentence, bookId) }
    }
    // Chats about the word or explaining a sentence containing it, newest first (all() is sorted by time).
    val past by produceState<List<PastChat>>(emptyList(), selection) {
        value = withContext(Dispatchers.IO) { runCatching { chats.all() }.getOrDefault(emptyList()) }
            .filter { it.mentions(selection.word) }
    }
    val askedHere = past.any { it.word == selection.word && it.selection.sentence == selection.sentence }
    // Writes go to the app scope (via [write]) so they finish even if the reader closes right after.
    fun act(block: suspend () -> Unit) {
        onDismiss()
        write(block)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .testTag(ReaderTags.WORD_SHEET),
        ) {
            // A name that is also a common word (e.g. 可) shows the term, not the dictionary senses.
            val list = if (isName) emptyList() else entries
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(selection.word, fontSize = 36.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = { speech.speak(selection.word) }, modifier = Modifier.testTag(ReaderTags.WORD_SPEAK)) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play audio 发音")
                }
                PlecoButton(selection.word, before = onDismiss)
                Spacer(Modifier.weight(1f))
                term?.let {
                    SuggestionChip(onClick = {}, label = { Text(termKindLabel(it.kind)) }, modifier = Modifier.testTag(ReaderTags.WORD_TERM_KIND))
                }
                list?.mapNotNull { it.hskLevel }?.minOrNull()?.let { level ->
                    SuggestionChip(onClick = {}, label = { Text("HSK $level") })
                }
            }
            val pinyin = list?.map { it.pinyin }?.distinct()?.takeIf { it.isNotEmpty() } ?: listOfNotNull(term?.pinyin)
            if (pinyin.isNotEmpty() && !hidden) {
                Text(pinyin.joinToString(" · "), style = MaterialTheme.typography.titleMedium, color = Brand.Seal)
            }
            if (!isName) {
                Spacer(Modifier.height(4.dp))
                Text(statusLabel(status), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))

            if (hidden) {
                ReviewPrompt(onShow = { revealed = true })
            } else Column(Modifier.testTag(ReaderTags.WORD_DEFS)) {
                when {
                    list == null -> CircularProgressIndicator(Modifier.size(24.dp))
                    list.isEmpty() && term != null -> Text(
                        term.gloss ?: "No gloss yet. 还没有释义。",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (term.gloss == null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                    )
                    list.isEmpty() -> Text("No dictionary entry. 词典里没有这个词。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> {
                        val multi = list.map { it.pinyin }.distinct().size > 1
                        list.forEach { e ->
                            if (multi) Text(e.pinyin, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                            e.definitions.forEachIndexed { i, d ->
                                Text("${i + 1}. $d", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 2.dp))
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            val at = tappedOccurrence(selection)
            Text(
                buildAnnotatedString {
                    val s = selection.sentence
                    if (at < 0) append(s) else {
                        append(s.substring(0, at))
                        withStyle(SpanStyle(background = Brand.WordLearning)) { append(selection.word) }
                        append(s.substring(at + selection.word.length))
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(ReaderTags.SENTENCE_IN_SHEET).semantics { highlightStart = at },
            )

            if (pending && revealed) {
                Spacer(Modifier.height(16.dp))
                ReadingRatingRow(onRate = ::answer)
            }
            answered?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    "已复习：${ratingLabel(it)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Brand.Flame,
                    modifier = Modifier.testTag(ReaderTags.WORD_REVIEWED),
                )
            }
            Spacer(Modifier.height(20.dp))
            if (!isName && !pending) {
                Button(
                    onClick = { act { graph.cards.addCardsForWord(selection.word, selection.sentence, bookId, selection.chapterIndex) } },
                    modifier = Modifier.fillMaxWidth().testTag(ReaderTags.WORD_ADD),
                ) { Text("Add to review 加入复习") }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { act { graph.words.setStatus(selection.word, WordStatus.KNOWN) } },
                        modifier = Modifier.weight(1f).testTag(ReaderTags.WORD_KNOWN),
                    ) { Text("Known 认识") }
                    OutlinedButton(
                        onClick = { act { graph.words.setStatus(selection.word, WordStatus.IGNORED) } },
                        modifier = Modifier.weight(1f).testTag(ReaderTags.WORD_IGNORE),
                    ) { Text("Ignore 忽略") }
                }
                Spacer(Modifier.height(8.dp))
            }
            if (pending) return@Column
            FilledTonalButton(onClick = onAskAi, modifier = Modifier.fillMaxWidth().testTag(ReaderTags.WORD_ASK_AI)) {
                Text(if (askedHere) "Open past chat 查看记录" else "Ask AI 问AI")
            }
            // The 3 latest only: a long list of old sentences is more noise than help.
            val others = past.filterNot { it.word == selection.word && it.selection.sentence == selection.sentence }
                .sortedByDescending { it.time }.take(MAX_PAST_CHATS)
            if (others.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                PastChatList(others, highlight = selection.word, onOpen = onOpenChat)
            }
        }
    }
}

private const val MAX_PAST_CHATS = 3

/** Test hook: char offset in the sheet's sentence of the highlighted (tapped) occurrence, -1 if none. */
internal val HighlightStartKey = SemanticsPropertyKey<Int>("HighlightStart")
internal var SemanticsPropertyReceiver.highlightStart by HighlightStartKey

/** Offset of the tapped occurrence of the word in the sentence; falls back to the first occurrence. */
internal fun tappedOccurrence(sel: WordSelection): Int {
    val at = sel.offsetInSentence
    if (at >= 0 && sel.sentence.startsWith(sel.word, at)) return at
    return sel.sentence.indexOf(sel.word)
}

/** An in-place review before the answer: think of the meaning, then show it. */
@Composable
private fun ReviewPrompt(onShow: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag(ReaderTags.WORD_REVIEW)) {
        Text("该复习了：还记得意思吗？", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(12.dp))
        Button(onClick = onShow, modifier = Modifier.fillMaxWidth().testTag(ReaderTags.WORD_SHOW_ANSWER)) { Text("显示答案") }
    }
}

/** Anki's 4 buttons, as on the review screen: 重来 (again), 难 (hard), 好 (good), 容易 (easy). */
@Composable
private fun ReadingRatingRow(onRate: (Rating) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for (r in Rating.entries) {
            val (bg, fg) = when (r) {
                Rating.AGAIN -> MaterialTheme.colorScheme.tertiary to MaterialTheme.colorScheme.onTertiary
                Rating.HARD -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurface
                Rating.GOOD -> MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
                Rating.EASY -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
            }
            Button(
                onClick = { onRate(r) },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = bg, contentColor = fg),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).testTag(ReaderTags.rate(r)),
            ) { Text(ratingLabel(r), style = MaterialTheme.typography.titleSmall) }
        }
    }
}

private fun ratingLabel(r: Rating) = when (r) {
    Rating.AGAIN -> "重来"
    Rating.HARD -> "难"
    Rating.GOOD -> "好"
    Rating.EASY -> "容易"
}

private fun statusLabel(s: WordStatus) = when (s) {
    WordStatus.NEW -> "New 生词"
    WordStatus.LEARNING -> "Learning 学习中"
    WordStatus.KNOWN -> "Known 已认识"
    WordStatus.IGNORED -> "Ignored 已忽略"
}

/**
 * Explain-sentence chat: the explanation streams in, then the learner can follow up by typing or with
 * the quick chips. A [SentenceSelection.question] is sent right away; otherwise the chat starts on the
 * "Explain" button. [lexicon] tells names and new words apart for the prompt.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SentenceSheet(
    graph: AppGraph,
    selection: SentenceSelection,
    lexicon: BookLexicon,
    /** Saved chats: this one is reopened from it, and the other chats about the sentence are offered. */
    chats: ExplainCache,
    onOpenChat: (SentenceSelection) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val chat = remember {
        ExplainChat(
            graph, scope, selection.question ?: EXPLAIN_START,
            saved = chats.get(selection),
            onReply = { transcript -> graph.appScope.launch(Dispatchers.IO) { chats.put(selection, transcript) } },
        ) {
            val words = sentenceWords(selection.words, graph.words.statuses().first(), lexicon)
            TutorProtocol.explainChatSystem(selection.sentence, selection.paragraph, words.new, words.learning, words.names)
        }
    }
    LaunchedEffect(chat) { if (selection.question != null) chat.start() }
    val others by produceState<List<PastChat>>(emptyList(), selection) {
        value = withContext(Dispatchers.IO) { runCatching { chats.all() }.getOrDefault(emptyList()) }
            .filter { it.selection.sentence == selection.sentence && it.selection.question != selection.question }
    }
    val ui by chat.ui.collectAsState()
    val scroll = rememberScrollState()
    // Keep the newest text in view as replies stream in, unless the learner has scrolled up to reread.
    var lastMax by remember { mutableIntStateOf(0) }
    LaunchedEffect(scroll.maxValue) {
        val wasAtEnd = scroll.value >= lastMax
        lastMax = scroll.maxValue
        if (wasAtEnd) scroll.scrollTo(scroll.maxValue)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .nestedScroll(StopAtTop)
                    .verticalScroll(scroll)
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 16.dp)
                    .testTag(ReaderTags.SENTENCE_SHEET),
            ) {
                Text("Sentence 句子", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Text(selection.sentence, style = MaterialTheme.typography.titleLarge.copy(lineHeight = 34.sp))
                if (others.isNotEmpty()) {
                    // Other chats about this sentence: the whole-sentence explanation, or questions about its words.
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Also asked 也问过", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        others.forEachIndexed { i, c ->
                            SuggestionChip(
                                onClick = { onOpenChat(c.selection) },
                                label = { Text(c.word?.let { "「$it」" } ?: "Whole sentence 整句") },
                                modifier = Modifier.testTag(ReaderTags.pastChat(i)),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                if (!ui.started) {
                    Button(onClick = chat::start, modifier = Modifier.fillMaxWidth().testTag(ReaderTags.EXPLAIN)) {
                        Text("Explain sentence (AI) 解释这句话")
                    }
                }
                if (ui.checking) Thinking()
                ui.unavailable?.let { status ->
                    Box(Modifier.fillMaxWidth().testTag(ReaderTags.AI_BANNER)) { AiStatusBanner(status, onRetry = chat::start) }
                }
                ui.transcript.forEachIndexed { i, m ->
                    if (i == 0 && m.text == EXPLAIN_START) return@forEachIndexed
                    if (m.role == ChatRole.USER) UserTurn(m.text) else ReplyText(m.text, ReaderTags.EXPLAIN_REPLY)
                }
                ui.streamed?.let { if (it.isEmpty()) Thinking() else ReplyText(it, ReaderTags.EXPLAIN_STREAMING) }
                ui.error?.let { message ->
                    Column(Modifier.testTag(ReaderTags.EXPLAIN_ERROR)) {
                        Text("Could not get an explanation: $message", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = chat::retry) { Text("Retry 重试") }
                    }
                }
            }
            if (ui.transcript.isNotEmpty()) FollowUpBar(enabled = ui.canSend, onSend = chat::send)
        }
    }
}

/**
 * Scrolling up past the top of the conversation stops there instead of dragging the sheet down,
 * so reading back to the sentence never closes it. The handle, the scrim and Back still close it.
 */
private object StopAtTop : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
        Offset(0f, available.y.coerceAtLeast(0f))

    override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
        Velocity(0f, available.y.coerceAtLeast(0f))
}

@Composable
private fun Thinking() {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 16.dp).testTag(ReaderTags.EXPLAIN_LOADING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Text("老师在想… Asking the tutor", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Saved chats in other sentences: what was asked, and the sentence with [highlight] marked. Tap to reopen. */
@Composable
private fun PastChatList(chats: List<PastChat>, highlight: String, onOpen: (SentenceSelection) -> Unit) {
    Column(Modifier.fillMaxWidth().testTag(ReaderTags.PAST_CHATS)) {
        Text("Past chats 记录", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        chats.forEachIndexed { i, c ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(c.selection) }
                    .padding(vertical = 8.dp)
                    .testTag(ReaderTags.pastChat(i)),
            ) {
                Text(
                    c.word?.let { "About 「$it」" } ?: "Whole sentence 整句",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    buildAnnotatedString {
                        val s = c.selection.sentence
                        val at = s.indexOf(highlight)
                        if (at < 0) append(s) else {
                            append(s.substring(0, at))
                            withStyle(SpanStyle(background = Brand.WordLearning)) { append(highlight) }
                            append(s.substring(at + highlight.length))
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ReplyText(text: String, tag: String) {
    Text(
        aiText(text),
        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp),
        modifier = Modifier.padding(vertical = 8.dp).heightIn(min = 24.dp).testTag(tag),
    )
}

@Composable
private fun UserTurn(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.CenterEnd) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
        }
    }
}

/** Quick follow-up chips and a text field, pinned under the conversation. */
@Composable
private fun FollowUpBar(enabled: Boolean, onSend: (String) -> Boolean) {
    var text by rememberSaveable { mutableStateOf("") }
    fun submit() { if (onSend(text)) text = "" }
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QUICK_ASKS.forEachIndexed { i, q ->
                SuggestionChip(
                    onClick = { onSend(q.message) },
                    enabled = enabled,
                    label = { Text(q.label) },
                    modifier = Modifier.testTag(ReaderTags.explainChip(i)),
                )
            }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("Ask a follow-up 追问…") },
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (enabled) submit() }),
            trailingIcon = {
                IconButton(onClick = ::submit, enabled = enabled && text.isNotBlank(), modifier = Modifier.testTag(ReaderTags.EXPLAIN_SEND)) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send 发送")
                }
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(ReaderTags.EXPLAIN_INPUT),
        )
    }
}
