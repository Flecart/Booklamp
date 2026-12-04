package dev.flecart.reading.feature.review

import androidx.compose.ui.text.AnnotatedString
import dev.flecart.reading.ui.aiText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flecart.reading.feature.settings.AiStatusBanner
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.Rating
import dev.flecart.reading.ui.Brand

internal object UseItTags {
    const val PANE = "use_it_pane"
    const val WORD = "use_it_word"
    const val CHECKING = "use_it_checking"
    const val SKIP_AI = "use_it_skip_ai"
    const val INPUT = "use_it_input"
    const val SEND = "use_it_send"
    const val SKIP_WORD = "use_it_skip_word"
    const val NEXT = "use_it_next"
    const val RETRY = "use_it_retry"
    const val ERROR = "use_it_error"
    const val RESULT = "use_it_result"
    const val TURN_LIMIT = "use_it_turn_limit"
    const val SUMMARY = "use_it_summary"
    const val FINISH = "use_it_finish"
    fun message(i: Int) = "use_it_msg_$i"
}

/** "Use it in a sentence 造句练习": the learner writes a sentence per word and the tutor grades it (plan Part C, mode 2). */
@Composable
internal fun UseItPane(vm: ReviewViewModel, onDone: () -> Unit) {
    val u = vm.useIt
    Column(Modifier.fillMaxSize().testTag(UseItTags.PANE)) {
        UseItHeader(u, onClose = if (u.finished) onDone else vm::leaveUseIt, closeEnabled = !u.busy)
        when {
            u.loading -> Centered { CircularProgressIndicator() }
            u.finished -> UseItSummary(u.outcomes, onDone)
            u.current == null -> UseItSummary(u.outcomes, onDone)
            u.checking -> Centered {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.testTag(UseItTags.CHECKING)) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("Checking the tutor connection…", style = MaterialTheme.typography.bodyMedium)
                }
            }
            !u.aiOk -> AiUnavailable(u, onRetry = vm::checkAi, onSkipAi = vm::leaveUseIt)
            else -> Conversation(vm, u)
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun UseItHeader(u: UseItView, onClose: () -> Unit, closeEnabled: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("造句练习 Use it", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (u.words.isNotEmpty() && !u.finished) {
            Text(
                "${(u.index + 1).coerceAtMost(u.words.size)} / ${u.words.size}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onClose, enabled = closeEnabled) { Text("Close") }
    }
}

@Composable
private fun WordCard(w: UseItWord) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).testTag(UseItTags.WORD),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(w.word, style = CjkLarge, textAlign = TextAlign.Center)
        if (w.pinyin.isNotBlank()) {
            Text(w.pinyin, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (w.definition.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(w.definition, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun AiUnavailable(u: UseItView, onRetry: () -> Unit, onSkipAi: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        u.current?.let { WordCard(it) }
        Spacer(Modifier.height(8.dp))
        AiStatusBanner(status = u.status, onRetry = onRetry)
        Spacer(Modifier.height(16.dp))
        Text(
            "The tutor is needed to check your sentence. Your reviews are already saved.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onSkipAi, modifier = Modifier.testTag(UseItTags.SKIP_AI)) { Text("Skip AI practice 跳过") }
    }
}

@Composable
private fun Conversation(vm: ReviewViewModel, u: UseItView) {
    val w = u.current ?: return
    val list = rememberLazyListState()
    val extra = listOf(u.error, u.result, u.turnLimitReached, u.busy, vm.useItStreamed.length)
    LaunchedEffect(u.transcript.size, extra) {
        val last = list.layoutInfo.totalItemsCount - 1
        if (last >= 0) list.animateScrollToItem(last)
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { WordCard(w) }
            if (u.transcript.isEmpty()) {
                item {
                    Text(
                        "Write your own sentence with ${w.word}. 用“${w.word}”造一个句子。",
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    )
                }
            }
            itemsIndexed(u.transcript) { i, m -> Bubble(m, Modifier.testTag(UseItTags.message(i))) }
            if (u.busy && u.result == null && vm.useItStreamed.isNotEmpty()) {
                item { Bubble(ChatMessage(ChatRole.ASSISTANT, vm.useItStreamed), Modifier) }
            } else if (u.busy && u.result == null) {
                item { Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) } }
            }
            u.result?.let { r -> item { ResultCard(r) } }
            if (u.turnLimitReached && u.result == null) {
                item {
                    Text(
                        "That's enough for this word. Move on and try it again another day.",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).testTag(UseItTags.TURN_LIMIT),
                    )
                }
            }
            u.error?.let { e ->
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center, modifier = Modifier.testTag(UseItTags.ERROR))
                        TextButton(onClick = vm::retry, enabled = !u.busy, modifier = Modifier.testTag(UseItTags.RETRY)) { Text("Retry 重试") }
                    }
                }
            }
        }
        BottomBar(vm, u)
    }
}

@Composable
private fun Bubble(m: ChatMessage, modifier: Modifier) {
    val mine = m.role == ChatRole.USER
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Text(
            if (mine) AnnotatedString(m.text) else aiText(m.text),
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 28.sp),
            color = if (mine) Brand.Ink else MaterialTheme.colorScheme.onSurface,
            modifier = modifier
                .widthIn(max = 320.dp)
                .background(
                    if (mine) Brand.Flame.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(14.dp),
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ResultCard(r: UseItOutcome) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag(UseItTags.RESULT),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Result: ${r.rating?.let(::ratingLabel) ?: (r.note ?: ratingLabel(null))}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        r.finalSentence?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(6.dp))
            Text(highlighted(it, r.word), style = CjkSentence.copy(fontSize = 18.sp, lineHeight = 30.sp), textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun BottomBar(vm: ReviewViewModel, u: UseItView) {
    Surface(tonalElevation = 2.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            val canWrite = u.result == null && !u.turnLimitReached
            if (canWrite) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = u.draft,
                        onValueChange = vm::updateDraft,
                        textStyle = CjkSentence.copy(fontSize = 18.sp, lineHeight = 28.sp),
                        label = { Text(if (u.transcript.isEmpty()) "Your sentence 你的句子" else "Your answer 回答") },
                        maxLines = 4,
                        modifier = Modifier.weight(1f).testTag(UseItTags.INPUT),
                    )
                    Spacer(Modifier.size(8.dp))
                    Button(
                        onClick = vm::send,
                        enabled = !u.busy && u.draft.isNotBlank() && u.error == null,
                        modifier = Modifier.testTag(UseItTags.SEND),
                    ) { Text("Send") }
                }
                Spacer(Modifier.height(6.dp))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (u.result != null && !u.saveFailed) {
                    Button(onClick = vm::nextWord, enabled = !u.busy, modifier = Modifier.testTag(UseItTags.NEXT)) {
                        Text(if (u.index + 1 >= u.words.size) "Finish 完成" else "Next word 下一个")
                    }
                } else {
                    TextButton(onClick = vm::skipWord, enabled = !u.busy, modifier = Modifier.testTag(UseItTags.SKIP_WORD)) {
                        Text(if (u.turnLimitReached) "Next word 下一个" else "Skip 跳过")
                    }
                }
            }
        }
    }
}

@Composable
private fun UseItSummary(outcomes: List<UseItOutcome>, onDone: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp).testTag(UseItTags.SUMMARY),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Lamp(Modifier.size(72.dp))
        Spacer(Modifier.height(16.dp))
        Text("Practice done 练习完了", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        for (o in outcomes) {
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${o.word}: ${o.rating?.let(::ratingLabel) ?: (o.note ?: "skipped")}", style = MaterialTheme.typography.titleMedium)
                o.finalSentence?.takeIf { it.isNotBlank() }?.let {
                    Text(highlighted(it, o.word), style = CjkSentence.copy(fontSize = 17.sp, lineHeight = 28.sp), textAlign = TextAlign.Center)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        Button(onClick = onDone, modifier = Modifier.widthIn(min = 160.dp).testTag(UseItTags.FINISH)) { Text("Done 完成") }
    }
}

private fun ratingLabel(r: Rating?): String = when (r) {
    Rating.AGAIN -> "重来 Again"
    Rating.HARD -> "难 Hard"
    Rating.GOOD -> "好 Good"
    Rating.EASY -> "容易 Easy"
    null -> "not graded"
}
