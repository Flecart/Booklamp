package dev.flecart.reading.feature.reader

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flecart.reading.ai.TutorProtocol
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.feature.settings.AiStatusBanner
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.ui.Brand
import dev.flecart.reading.ui.Speech
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WordSheet(
    graph: AppGraph,
    bookId: Long,
    selection: WordSelection,
    status: WordStatus,
    speech: Speech,
    write: (suspend () -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val entries by produceState<List<DictEntry>?>(null, selection) {
        value = runCatching { graph.dictionary.lookup(selection.word) }.getOrDefault(emptyList())
    }
    LaunchedEffect(selection) {
        runCatching { graph.words.recordLookup(selection.word, selection.sentence, bookId) }
    }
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
            val list = entries
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(selection.word, fontSize = 36.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = { speech.speak(selection.word) }, modifier = Modifier.testTag(ReaderTags.WORD_SPEAK)) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play audio 发音")
                }
                Spacer(Modifier.weight(1f))
                list?.mapNotNull { it.hskLevel }?.minOrNull()?.let { level ->
                    SuggestionChip(onClick = {}, label = { Text("HSK $level") })
                }
            }
            list?.map { it.pinyin }?.distinct()?.takeIf { it.isNotEmpty() }?.let {
                Text(it.joinToString(" · "), style = MaterialTheme.typography.titleMedium, color = Brand.Seal)
            }
            Spacer(Modifier.height(4.dp))
            Text(statusLabel(status), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))

            Column(Modifier.testTag(ReaderTags.WORD_DEFS)) {
                when {
                    list == null -> CircularProgressIndicator(Modifier.size(24.dp))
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

            Spacer(Modifier.height(20.dp))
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
        }
    }
}

/** Test hook: char offset in the sheet's sentence of the highlighted (tapped) occurrence, -1 if none. */
internal val HighlightStartKey = SemanticsPropertyKey<Int>("HighlightStart")
internal var SemanticsPropertyReceiver.highlightStart by HighlightStartKey

/** Offset of the tapped occurrence of the word in the sentence; falls back to the first occurrence. */
internal fun tappedOccurrence(sel: WordSelection): Int {
    val at = sel.offsetInSentence
    if (at >= 0 && sel.sentence.startsWith(sel.word, at)) return at
    return sel.sentence.indexOf(sel.word)
}

private fun statusLabel(s: WordStatus) = when (s) {
    WordStatus.NEW -> "New 生词"
    WordStatus.LEARNING -> "Learning 学习中"
    WordStatus.KNOWN -> "Known 已认识"
    WordStatus.IGNORED -> "Ignored 已忽略"
}

private sealed interface ExplainState {
    data object Idle : ExplainState
    data object Loading : ExplainState
    data class Unavailable(val status: AiStatus) : ExplainState
    data class Reply(val text: String) : ExplainState
    data class Failed(val message: String) : ExplainState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SentenceSheet(graph: AppGraph, selection: SentenceSelection, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var state by remember(selection) { mutableStateOf<ExplainState>(ExplainState.Idle) }

    fun explain() {
        state = ExplainState.Loading
        scope.launch {
            state = try {
                val status = graph.ai.status()
                if (status.hint != NetworkHint.OK) {
                    ExplainState.Unavailable(status)
                } else {
                    val system = TutorProtocol.explainSentenceSystem(selection.sentence, selection.paragraph)
                    graph.ai.complete(system, listOf(ChatMessage(ChatRole.USER, "请解释这句话"))) {
                        state = ExplainState.Reply(TutorProtocol.streamingText(it))
                    }.fold(
                        onSuccess = { ExplainState.Reply(TutorProtocol.parse(it).visibleText) },
                        onFailure = { ExplainState.Failed(it.message ?: it::class.java.simpleName) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ExplainState.Failed(e.message ?: e::class.java.simpleName)
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .testTag(ReaderTags.SENTENCE_SHEET),
        ) {
            Text("Sentence 句子", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Text(selection.sentence, style = MaterialTheme.typography.titleLarge.copy(lineHeight = 34.sp))
            Spacer(Modifier.height(16.dp))
            when (val s = state) {
                ExplainState.Idle -> Button(onClick = ::explain, modifier = Modifier.fillMaxWidth().testTag(ReaderTags.EXPLAIN)) {
                    Text("Explain sentence (AI) 解释这句话")
                }
                ExplainState.Loading -> Row(
                    Modifier.fillMaxWidth().padding(vertical = 16.dp).testTag(ReaderTags.EXPLAIN_LOADING),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("老师在想… Asking the tutor", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                is ExplainState.Unavailable -> Box(Modifier.fillMaxWidth().testTag(ReaderTags.AI_BANNER)) {
                    AiStatusBanner(s.status, onRetry = ::explain)
                }
                is ExplainState.Reply -> Text(
                    s.text,
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp),
                    modifier = Modifier.heightIn(min = 24.dp).testTag(ReaderTags.EXPLAIN_REPLY),
                )
                is ExplainState.Failed -> Column(Modifier.testTag(ReaderTags.EXPLAIN_ERROR)) {
                    Text("Could not get an explanation: ${s.message}", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = ::explain) { Text("Retry 重试") }
                }
            }
        }
    }
}
