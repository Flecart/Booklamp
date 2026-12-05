package dev.flecart.reading.feature.review

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.Card
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SrsState
import dev.flecart.reading.srs.Fsrs
import dev.flecart.reading.ui.Brand
import dev.flecart.reading.ui.Speaker
import dev.flecart.reading.ui.rememberSpeech
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

internal object ReviewTags {
    const val PROMPT = "review_prompt"
    const val ANSWER = "review_answer"
    const val REVEAL = "review_reveal"
    const val CHECK = "review_check"
    const val INPUT = "review_input"
    const val SKIP = "review_skip"
    const val REMAINING = "review_remaining"
    const val EMPTY = "review_empty"
    const val DONE = "review_done"
    const val REPLAY = "review_replay"
    const val ERROR = "review_error"
    const val RETRY = "review_retry"
    const val USE_IT_OFFER = "review_use_it_offer"
    fun rate(r: Rating) = "review_rate_${r.name}"
    fun interval(r: Rating) = "review_interval_${r.name}"
}

internal val CjkLarge = TextStyle(fontSize = 34.sp, lineHeight = 44.sp, fontWeight = FontWeight.Medium)
internal val CjkSentence = TextStyle(fontSize = 22.sp, lineHeight = 38.sp)

/**
 * The review session. [clock] and [speaker] are injectable for tests; [ReviewScreen] passes the real ones.
 * Session state lives in [ReviewViewModel] (scoped to the hosting nav entry / activity), so it survives rotation.
 */
@Composable
internal fun ReviewSession(
    graph: AppGraph,
    onDone: () -> Unit,
    clock: () -> Long = System::currentTimeMillis,
    speaker: Speaker = rememberSpeech(),
    fsrs: Fsrs = remember { Fsrs() },
) {
    val factory = remember(graph) { viewModelFactory { initializer { ReviewViewModel(graph, clock) } } }
    val vm: ReviewViewModel = viewModel(factory = factory)
    LaunchedEffect(vm) { vm.load() }
    val ttsAvailable = speaker.available.value != false
    val v = vm.view

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().imePadding()) {
            when (v.phase) {
                Phase.LOADING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                Phase.ERROR -> ErrorState(v.loadError, onRetry = vm::retryLoad, onClose = onDone)
                Phase.DONE -> DoneState(v, vm.useIt, onDone, onUseIt = vm::startUseIt)
                Phase.USE_IT -> UseItPane(vm, onDone)
                Phase.CARDS -> {
                    val card = v.current ?: return@Column
                    Header(v, onClose = onDone)
                    key(v.presentation) {
                        CardPane(
                            card = card,
                            ui = v.cardUi,
                            graph = graph,
                            speaker = speaker,
                            ttsAvailable = ttsAvailable,
                            busy = v.busy,
                            error = v.error,
                            fsrs = fsrs,
                            onTyped = vm::updateTyped,
                            onReveal = vm::reveal,
                            onRate = vm::rate,
                            onSkip = vm::skip,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(v: SessionView, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("复习 Review", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Text(
                "${v.remaining} left",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(ReviewTags.REMAINING),
            )
            TextButton(onClick = onClose) { Text("Close") }
        }
        LinearProgressIndicator(
            progress = { v.progress },
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp, top = 4.dp),
            color = Brand.Flame,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}

@Composable
private fun CardPane(
    card: Card,
    ui: CardUi,
    graph: AppGraph,
    speaker: Speaker,
    ttsAvailable: Boolean,
    busy: Boolean,
    error: String?,
    fsrs: Fsrs,
    onTyped: (String) -> Unit,
    onReveal: () -> Unit,
    onRate: (Rating) -> Unit,
    onSkip: () -> Unit,
) {
    val entries by produceState<List<DictEntry>?>(initialValue = null, card.word) {
        value = runCatching { graph.dictionary.lookup(card.word) }.getOrDefault(emptyList())
    }
    val revealed = ui.revealed
    val revealedAt = ui.revealedAt
    val typed = ui.typed
    val checked = ui.checked
    val keyboard = LocalSoftwareKeyboardController.current
    val rootFocus = remember { FocusRequester() }

    val typesAnswer = card.type == CardType.MEANING_TO_WORD ||
        (card.type == CardType.CLOZE && card.sentence?.contains(card.word) == true)
    // Same Fsrs.review the repository applies at the same time (revealedAt), so labels match what is saved.
    val preview: Map<Rating, SrsState>? = if (revealed) remember(revealedAt) { fsrs.preview(card.srs, revealedAt) } else null

    fun reveal() {
        if (revealed) return
        onReveal()
        keyboard?.hide()
    }

    LaunchedEffect(Unit) { runCatching { rootFocus.requestFocus() } }
    LaunchedEffect(revealed) { if (revealed) runCatching { rootFocus.requestFocus() } }
    // Auto-play once per presentation; not again after rotation once the answer is shown.
    LaunchedEffect(Unit) { if (card.type == CardType.AUDIO && !revealed) speaker.speak(card.word) }

    Column(
        Modifier
            .fillMaxSize()
            .focusRequester(rootFocus)
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                if (!revealed) {
                    if (card.type != CardType.USE_IT && (e.key == Key.Spacebar || e.key == Key.Enter)) { reveal(); true } else false
                } else if (!busy) {
                    val r = when (e.key) {
                        Key.One, Key.NumPad1 -> Rating.AGAIN
                        Key.Two, Key.NumPad2 -> Rating.HARD
                        Key.Three, Key.NumPad3 -> Rating.GOOD
                        Key.Four, Key.NumPad4 -> Rating.EASY
                        else -> null
                    }
                    if (r != null) { onRate(r); true } else false
                } else false
            }
            .focusable(),
    ) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TypeLabel(card.type)
            Spacer(Modifier.height(20.dp))
            Box(Modifier.testTag(ReviewTags.PROMPT).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Prompt(card, entries, speaker, ttsAvailable)
            }
            if (typesAnswer && !revealed) {
                Spacer(Modifier.height(24.dp))
                OutlinedTextField(
                    value = typed,
                    onValueChange = onTyped,
                    singleLine = true,
                    textStyle = CjkSentence.copy(textAlign = TextAlign.Center),
                    label = { Text(if (card.type == CardType.CLOZE) "Fill the blank (optional) 填空" else "Write the word 写出词语") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { reveal() }),
                    modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().testTag(ReviewTags.INPUT),
                )
            }
            if (revealed) {
                Spacer(Modifier.height(24.dp))
                HorizontalDivider(Modifier.widthIn(max = 360.dp), color = MaterialTheme.colorScheme.surfaceVariant)
                Spacer(Modifier.height(20.dp))
                Box(Modifier.testTag(ReviewTags.ANSWER).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Answer(card, entries, typed.takeIf { checked }, speaker, ttsAvailable)
                }
            }
            if (error != null) {
                Spacer(Modifier.height(16.dp))
                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }

        Surface(tonalElevation = 2.dp, color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                when {
                    card.type == CardType.USE_IT -> Button(
                        onClick = onSkip, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag(ReviewTags.SKIP),
                    ) { Text("Skip 跳过") }
                    !revealed -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (typesAnswer) {
                            OutlinedButton(
                                onClick = { reveal() },
                                modifier = Modifier.weight(1f).testTag(ReviewTags.REVEAL),
                            ) { Text("Reveal 显示") }
                            Button(
                                onClick = { reveal() },
                                enabled = typed.isNotBlank(),
                                modifier = Modifier.weight(1f).testTag(ReviewTags.CHECK),
                            ) { Text("Check 检查") }
                        } else {
                            Button(
                                onClick = { reveal() },
                                modifier = Modifier.weight(1f).testTag(ReviewTags.REVEAL),
                            ) { Text("Reveal 显示") }
                        }
                    }
                    else -> RatingRow(preview, revealedAt, busy, onRate)
                }
            }
        }
    }
}

@Composable
private fun TypeLabel(type: CardType) {
    val text = when (type) {
        CardType.WORD_IN_CONTEXT -> "What does this word mean? 这个词是什么意思？"
        CardType.CLOZE -> "Which word fits? 填空"
        CardType.AUDIO -> "Listen 听一听"
        CardType.MEANING_TO_WORD -> "Which word is this? 写出这个词"
        CardType.USE_IT -> "Use it 用一用"
    }
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
private fun Prompt(card: Card, entries: List<DictEntry>?, speaker: Speaker, ttsAvailable: Boolean) {
    when (card.type) {
        CardType.WORD_IN_CONTEXT -> {
            val s = card.sentence
            if (s != null && s.contains(card.word)) {
                Text(highlighted(s, card.word), style = CjkSentence, textAlign = TextAlign.Center)
            } else {
                Text(card.word, style = CjkLarge, textAlign = TextAlign.Center)
            }
        }
        CardType.CLOZE -> {
            val s = card.sentence
            if (s != null && s.contains(card.word)) {
                Text(clozeOf(s, card.word), style = CjkSentence, textAlign = TextAlign.Center)
            } else {
                // No usable sentence: ask from the meaning instead.
                MeaningPrompt(entries)
            }
        }
        CardType.AUDIO -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            OutlinedButton(
                onClick = { speaker.speak(card.word) },
                enabled = ttsAvailable,
                modifier = Modifier.testTag(ReviewTags.REPLAY),
            ) { Text("▶  Replay 再听") }
            if (!ttsAvailable) {
                Spacer(Modifier.height(16.dp))
                Text(
                    pinyinOf(entries) ?: "—",
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Text-to-speech is unavailable, so the pinyin is shown instead.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        CardType.MEANING_TO_WORD -> MeaningPrompt(entries)
        // Legacy: :data no longer creates USE_IT cards (use-it practice runs after the session instead).
        CardType.USE_IT -> Text(
            "This old practice card is no longer used. Skip it. 跳过",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun MeaningPrompt(entries: List<DictEntry>?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            entries == null -> CircularProgressIndicator(Modifier.size(24.dp))
            entries.isEmpty() -> Text(
                "No dictionary entry for this word. Tap Reveal.",
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            else -> {
                Text(pinyinOf(entries).orEmpty(), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text(definitionsOf(entries), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun Answer(card: Card, entries: List<DictEntry>?, typed: String?, speaker: Speaker, ttsAvailable: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (typed != null) {
            val ok = answerMatches(typed, card.word, entries?.firstOrNull()?.traditional)
            Text(
                if (ok) "✓ Correct 对了" else "✗ You wrote: $typed",
                color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
        }
        Text(card.word, style = CjkLarge, textAlign = TextAlign.Center)
        pinyinOf(entries)?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!entries.isNullOrEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(
                definitionsOf(entries),
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                textAlign = TextAlign.Center,
            )
        }
        if (card.type == CardType.CLOZE || card.type == CardType.MEANING_TO_WORD || card.type == CardType.AUDIO) {
            card.sentence?.takeIf { it.contains(card.word) }?.let { s ->
                Spacer(Modifier.height(16.dp))
                Text(highlighted(s, card.word), style = CjkSentence.copy(fontSize = 18.sp, lineHeight = 30.sp), textAlign = TextAlign.Center)
            }
        }
        if (card.type != CardType.AUDIO && ttsAvailable) {
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = { speaker.speak(card.word) }) { Text("▶  Listen 听") }
        }
    }
}

@Composable
private fun RatingRow(preview: Map<Rating, SrsState>?, at: Long, busy: Boolean, onRate: (Rating) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for (r in Rating.entries) {
            val (zh, en) = when (r) {
                Rating.AGAIN -> "重来" to "Again"
                Rating.HARD -> "难" to "Hard"
                Rating.GOOD -> "好" to "Good"
                Rating.EASY -> "容易" to "Easy"
            }
            val (bg, fg) = when (r) {
                Rating.AGAIN -> MaterialTheme.colorScheme.tertiary to MaterialTheme.colorScheme.onTertiary
                Rating.HARD -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurface
                Rating.GOOD -> MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
                Rating.EASY -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
            }
            val interval = preview?.get(r)?.let { formatInterval(it.dueMillis - at) } ?: ""
            Button(
                onClick = { onRate(r) },
                enabled = !busy,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = bg, contentColor = fg),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).testTag(ReviewTags.rate(r)),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(zh, style = MaterialTheme.typography.titleSmall)
                    Text(en, style = MaterialTheme.typography.labelSmall)
                    Text(interval, style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag(ReviewTags.interval(r)))
                }
            }
        }
    }
}

@Composable
private fun DoneState(v: SessionView, useIt: UseItView, onDone: () -> Unit, onUseIt: () -> Unit) {
    Box(Modifier.fillMaxSize().testTag(ReviewTags.EMPTY), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(32.dp),
        ) {
            Lamp(Modifier.size(96.dp))
            Spacer(Modifier.height(24.dp))
            Text(
                "All done 今天复习完了",
                style = MaterialTheme.typography.headlineSmall.copy(lineHeight = 36.sp),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            val summary = if (v.reviewed + v.skipped == 0) "No cards are due right now." else buildString {
                append("Reviewed ${v.reviewed} card"); if (v.reviewed != 1) append('s')
                if (v.again > 0) append(" · ${v.again} again 重来")
                if (v.skipped > 0) append(" · ${v.skipped} skipped")
            }
            Text(summary, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            v.error?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
            if (v.useItWords.isNotEmpty() && !useIt.finished) {
                Spacer(Modifier.height(28.dp))
                Text(
                    "Practise ${v.useItWords.size} word${if (v.useItWords.size != 1) "s" else ""} you know well by writing your own sentence: " +
                        v.useItWords.joinToString("、"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onUseIt,
                    modifier = Modifier.widthIn(min = 160.dp).testTag(ReviewTags.USE_IT_OFFER),
                ) { Text("Use it in a sentence 造句练习") }
            }
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = onDone,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.widthIn(min = 160.dp).testTag(ReviewTags.DONE),
            ) { Text("Done 完成") }
        }
    }
}

@Composable
private fun ErrorState(message: String?, onRetry: () -> Unit, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().testTag(ReviewTags.ERROR), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Text(
                "Couldn't load reviews 无法加载复习",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            if (!message.isNullOrBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(28.dp))
            Button(onClick = onRetry, modifier = Modifier.widthIn(min = 160.dp).testTag(ReviewTags.RETRY)) { Text("Retry 重试") }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onClose) { Text("Close") }
        }
    }
}

/** A small lamp flame: warm glow, flame core. */
@Composable
internal fun Lamp(modifier: Modifier) {
    Canvas(modifier) {
        val c = Offset(size.width / 2, size.height / 2)
        drawCircle(
            Brush.radialGradient(listOf(Brand.FlameCore.copy(alpha = 0.9f), Brand.Flame.copy(alpha = 0.35f), Color.Transparent), c, size.minDimension / 2),
            radius = size.minDimension / 2, center = c,
        )
        drawCircle(Brand.Flame, radius = size.minDimension / 6, center = c)
        drawCircle(Brand.FlameCore, radius = size.minDimension / 12, center = c.copy(y = c.y + size.minDimension / 24))
    }
}

internal fun highlighted(sentence: String, word: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < sentence.length) {
        val j = if (word.isEmpty()) -1 else sentence.indexOf(word, i)
        if (j < 0) { append(sentence.substring(i)); break }
        append(sentence.substring(i, j))
        withStyle(SpanStyle(background = Brand.WordNew, textDecoration = TextDecoration.Underline, fontWeight = FontWeight.SemiBold)) {
            append(word)
        }
        i = j + word.length
    }
}

private fun pinyinOf(entries: List<DictEntry>?): String? =
    entries?.map { it.pinyin }?.filter { it.isNotBlank() }?.distinct()?.takeIf { it.isNotEmpty() }?.joinToString(" / ")

private fun definitionsOf(entries: List<DictEntry>): String =
    entries.flatMap { it.definitions }.distinct().take(6).joinToString("; ")
