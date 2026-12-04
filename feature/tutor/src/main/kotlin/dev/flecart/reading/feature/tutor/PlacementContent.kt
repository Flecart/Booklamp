package dev.flecart.reading.feature.tutor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.ui.Brand

internal object PlacementTags {
    const val START = "placement_start"
    const val SKIP = "placement_skip"
    const val PROGRESS = "placement_progress"
    const val WORD = "placement_word"
    const val PINYIN_BUTTON = "placement_pinyin_button"
    const val PINYIN = "placement_pinyin"
    const val YES = "placement_yes"
    const val NO = "placement_no"
    const val RESULT_TEXT = "placement_result_text"
    const val APPLY = "placement_apply"
    const val LOWER = "placement_lower"
    const val DONE = "placement_done"
    const val APPLIED_TEXT = "placement_applied_text"
    const val CONTINUE = "placement_continue"
    const val RETRY = "placement_retry"
    fun bar(level: Int) = "placement_bar_$level"
}

internal object PlacementText {
    const val TITLE = "Quick vocabulary check 词汇测试"
    const val INTRO = "About 2 minutes. You'll see words from HSK 1 to 6, one at a time. Answer honestly: " +
        "tap 认识 if you know the meaning, 不认识 if not. No meanings are shown."
    const val WHY = "Not sure which HSK you are? \"HSK 4 (old)\" ≈ \"HSK 3 (new)\". This check finds out, so the reader " +
        "doesn't highlight words you already know."
    const val START = "Start"
    const val SKIP = "Skip"
    const val SHOW_PINYIN = "Show pinyin"
    const val YES = "认识"
    const val NO = "不认识"
    const val APPLY = "Apply"
    const val LOWER = "Lower by one"
    const val DONE = "Done"
    const val CONTINUE = "Continue"
    const val RETRY = "Try again"

    fun result(level: Int): String = if (level <= 0) {
        "No level reached 85 % yet, so no words will be marked as known. You can still mark words while reading."
    } else {
        val range = if (level == 1) "HSK 1" else "HSK 1–$level"
        "We'll mark $range words (about ${Placement.approxWords(level)} words) as known. You can still change any word later."
    }

    fun applied(count: Int, level: Int): String = "Marked $count words (HSK 1–$level) as known."
}

@Composable
internal fun PlacementContent(graph: AppGraph, onDone: (Int) -> Unit) {
    val context = LocalContext.current.applicationContext
    val vm: PlacementViewModel = viewModel(
        key = "placement-${System.identityHashCode(graph)}",
        factory = remember(graph) { PlacementViewModel.Factory(graph) { PlacementViewModel.nextSeed(context) } },
    )
    val ui by vm.ui.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (val p = ui.phase) {
                PlacementPhase.Intro -> Intro(onStart = vm::start, onSkip = { onDone(0) })
                PlacementPhase.Loading -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                is PlacementPhase.Quiz -> Quiz(p, ui.scores.size, vm::showPinyin, vm::answer, onSkip = { onDone(0) })
                is PlacementPhase.Result -> Result(ui.scores, p, vm::apply, vm::lower, onSkip = { onDone(0) })
                is PlacementPhase.Applying -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                is PlacementPhase.Applied -> {
                    // The words are already marked: don't ask again even if the user leaves without "Continue".
                    LaunchedEffect(p) { PlacementState.setDone(context) }
                    Text(PlacementText.TITLE, style = MaterialTheme.typography.headlineSmall)
                    Text(PlacementText.applied(p.count, p.level), Modifier.testTag(PlacementTags.APPLIED_TEXT),
                        style = MaterialTheme.typography.bodyLarge)
                    Button(onClick = { onDone(p.level) }, Modifier.fillMaxWidth().testTag(PlacementTags.CONTINUE)) {
                        Text(PlacementText.CONTINUE)
                    }
                }
                is PlacementPhase.Failed -> {
                    Text(p.message, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = vm::start, Modifier.testTag(PlacementTags.RETRY)) { Text(PlacementText.RETRY) }
                        TextButton(onClick = { onDone(0) }, Modifier.testTag(PlacementTags.SKIP)) { Text(PlacementText.SKIP) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Intro(onStart: () -> Unit, onSkip: () -> Unit) {
    Text("书灯", style = MaterialTheme.typography.titleMedium, color = Brand.Flame)
    Text(PlacementText.TITLE, style = MaterialTheme.typography.headlineSmall)
    Text(PlacementText.INTRO, style = MaterialTheme.typography.bodyLarge)
    Text(PlacementText.WHY, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    Button(onClick = onStart, Modifier.fillMaxWidth().testTag(PlacementTags.START)) { Text(PlacementText.START) }
    TextButton(onClick = onSkip, Modifier.fillMaxWidth().testTag(PlacementTags.SKIP)) { Text(PlacementText.SKIP) }
}

@Composable
private fun Quiz(
    q: PlacementPhase.Quiz,
    levelsDone: Int,
    onShowPinyin: () -> Unit,
    onAnswer: (Boolean) -> Unit,
    onSkip: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("HSK ${q.level} · ${q.index + 1}/${q.words.size}", Modifier.weight(1f).testTag(PlacementTags.PROGRESS),
            style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = onSkip, Modifier.testTag(PlacementTags.SKIP)) { Text(PlacementText.SKIP) }
    }
    LinearProgressIndicator(
        progress = { (levelsDone + (q.index.toFloat() / q.words.size)) / Placement.LEVELS },
        modifier = Modifier.fillMaxWidth(),
        color = Brand.Flame,
    )
    Spacer(Modifier.height(32.dp))
    Text(
        q.word.simplified,
        Modifier.fillMaxWidth().testTag(PlacementTags.WORD),
        fontSize = 64.sp,
        textAlign = TextAlign.Center,
        fontWeight = FontWeight.Medium,
    )
    Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
        if (q.showPinyin) {
            Text(q.word.pinyin, Modifier.testTag(PlacementTags.PINYIN), style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            TextButton(onClick = onShowPinyin, Modifier.testTag(PlacementTags.PINYIN_BUTTON)) { Text(PlacementText.SHOW_PINYIN) }
        }
    }
    Spacer(Modifier.height(24.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedButton(onClick = { onAnswer(false) }, Modifier.weight(1f).height(64.dp).testTag(PlacementTags.NO)) {
            Text(PlacementText.NO, fontSize = 20.sp)
        }
        Button(onClick = { onAnswer(true) }, Modifier.weight(1f).height(64.dp).testTag(PlacementTags.YES)) {
            Text(PlacementText.YES, fontSize = 20.sp)
        }
    }
}

@Composable
private fun Result(
    scores: List<Placement.LevelScore>,
    r: PlacementPhase.Result,
    onApply: () -> Unit,
    onLower: () -> Unit,
    onSkip: () -> Unit,
) {
    Text(PlacementText.TITLE, style = MaterialTheme.typography.headlineSmall)
    val byLevel = scores.associateBy { it.level }
    for (level in 1..Placement.LEVELS) LevelBar(level, byLevel[level], applied = level <= r.applied)
    Text(PlacementText.result(r.applied), Modifier.testTag(PlacementTags.RESULT_TEXT), style = MaterialTheme.typography.bodyLarge)
    if (r.applied > 0) {
        Button(onClick = onApply, Modifier.fillMaxWidth().testTag(PlacementTags.APPLY)) { Text(PlacementText.APPLY) }
        if (r.applied > 1) {
            OutlinedButton(onClick = onLower, Modifier.fillMaxWidth().testTag(PlacementTags.LOWER)) { Text(PlacementText.LOWER) }
        }
        TextButton(onClick = onSkip, Modifier.fillMaxWidth().testTag(PlacementTags.SKIP)) { Text(PlacementText.SKIP) }
    } else {
        Button(onClick = onSkip, Modifier.fillMaxWidth().testTag(PlacementTags.DONE)) { Text(PlacementText.DONE) }
    }
}

@Composable
private fun LevelBar(level: Int, score: Placement.LevelScore?, applied: Boolean) {
    val color = when {
        score == null -> MaterialTheme.colorScheme.outlineVariant
        applied -> Brand.Ink
        score.isKnown -> Brand.Flame
        score.isWeak -> Brand.Seal
        else -> Brand.Flame.copy(alpha = 0.6f)
    }
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag(PlacementTags.bar(level)), verticalAlignment = Alignment.CenterVertically) {
        Text("HSK $level", Modifier.width(64.dp), style = MaterialTheme.typography.labelLarge)
        Box(
            Modifier.weight(1f).height(14.dp).clip(RoundedCornerShape(7.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            if (score != null && score.known > 0) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(score.fraction).clip(RoundedCornerShape(7.dp)).background(color))
            }
        }
        Text(
            score?.let { "${it.known}/${it.asked}" } ?: "—",
            Modifier.width(48.dp),
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
