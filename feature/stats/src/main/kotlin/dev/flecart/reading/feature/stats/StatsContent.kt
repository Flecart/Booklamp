package dev.flecart.reading.feature.stats

import androidx.compose.ui.graphics.Color
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.ui.Brand
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val TARGET_COVERAGE = 0.95

/** Coverage as shown in the UI, e.g. 0.8333 -> "83.3%". Tests use the same formatting. */
internal fun formatPercent(fraction: Double): String = String.format(Locale.US, "%.1f%%", fraction * 100)

@Composable
internal fun StatsContent(graph: AppGraph, nowMillis: Long) {
    val vm: StatsViewModel = viewModel(
        key = "stats-${System.identityHashCode(graph)}",
        factory = remember(graph, nowMillis) { StatsViewModel.Factory(graph, nowMillis) },
    )
    LaunchedEffect(vm, nowMillis) { vm.refresh(nowMillis) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(ui.message) {
        val msg = ui.message ?: return@LaunchedEffect
        try { snackbar.showSnackbar(msg) } finally { vm.messageShown(msg) }
    }
    Box(Modifier.fillMaxSize()) {
        StatsBody(ui = ui, onAdd = vm::addToReview)
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp).testTag("stats_snackbar"))
    }
}

@Composable
private fun StatsBody(ui: StatsUi, onAdd: (Long, Int, PreLearnWord) -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text("统计 · Stats", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            StatTile("认识的词", "Known words", ui.knownCount, "tile_known", Modifier.weight(1f))
            StatTile("待复习", "Due now", ui.dueCount, "tile_due", Modifier.weight(1f))
            StatTile("连续", "Day streak", ui.streak, "tile_streak", Modifier.weight(1f))
        }

        SectionCard {
            Text("复习 · Reviews, last 30 days", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            val reviews = ui.reviews
            if (reviews == null) Shimmer(Modifier.fillMaxWidth().height(160.dp))
            else ReviewsChart(reviews, Modifier.fillMaxWidth().height(180.dp))
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("阅读覆盖率 · Reading coverage", style = MaterialTheme.typography.titleMedium)
            Text(
                "95%+ known words = comfortable reading (Hu & Nation 2000)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val books = ui.books
        when {
            books == null -> Shimmer(Modifier.fillMaxWidth().height(120.dp))
            books.isEmpty() -> Text(
                "No books yet. Import an EPUB to see how much of it you can read.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> books.forEach { BookCoverageCard(it, ui.statuses, onAdd) }
        }
    }
}

@Composable
private fun SectionCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(16.dp),
    ) { Column(Modifier.padding(16.dp)) { content() } }
}

@Composable
private fun StatTile(zh: String, en: String, value: Int?, tag: String, modifier: Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.padding(vertical = 14.dp, horizontal = 12.dp)) {
            if (value == null) Shimmer(Modifier.width(48.dp).height(30.dp))
            else Text(
                value.toString(),
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag(tag),
            )
            Spacer(Modifier.height(4.dp))
            Text(zh, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(en, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun Shimmer(modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val a by transition.animateFloat(
        initialValue = 0.25f, targetValue = 0.6f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "shimmerAlpha",
    )
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .alpha(a)
            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
            .testTag("shimmer")
    )
}

@Composable
private fun ReviewsChart(days: List<DayCount>, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
    val labelStyle = TextStyle(fontSize = 11.sp, color = labelColor)
    val fmt = remember { SimpleDateFormat("M/d", Locale.getDefault()) }
    val total = days.sumOf { it.count }
    val maxCount = days.maxOfOrNull { it.count } ?: 0
    // Round the axis top up to a "nice" number so the label reads well; never 0.
    val axisMax = niceCeil(maxCount)
    val desc = "Reviews chart: $total reviews in ${days.size} days, max $maxCount per day"

    Canvas(modifier.testTag("reviews_chart").semantics { contentDescription = desc }) {
        val yLabels = listOf(0, axisMax / 2, axisMax).distinct()
        val yLayouts = yLabels.map { measurer.measure(it.toString(), labelStyle) }
        val left = (yLayouts.maxOf { it.size.width } + 6.dp.toPx())
        val xLayoutH = measurer.measure("0", labelStyle).size.height
        val bottom = size.height - xLayoutH - 6.dp.toPx()
        val top = yLayouts.last().size.height / 2f
        val plotH = bottom - top
        val plotW = size.width - left

        yLabels.forEachIndexed { i, v ->
            val y = bottom - plotH * v / axisMax
            drawLine(gridColor, Offset(left, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
            val l = yLayouts[i]
            drawText(l, topLeft = Offset(left - 6.dp.toPx() - l.size.width, y - l.size.height / 2f))
        }

        if (days.isNotEmpty()) {
            val slot = plotW / days.size
            val barW = slot * 0.62f
            days.forEachIndexed { i, d ->
                if (d.count <= 0) return@forEachIndexed
                val h = plotH * d.count / axisMax
                val isToday = i == days.lastIndex
                drawRoundRect(
                    color = if (isToday) Brand.Seal else Brand.Flame,
                    topLeft = Offset(left + slot * i + (slot - barW) / 2f, bottom - h),
                    size = Size(barW, h),
                    cornerRadius = CornerRadius(barW / 4f, barW / 4f),
                )
            }
            val xIdx = listOf(0, days.size / 2, days.lastIndex).distinct()
            xIdx.forEach { i ->
                val text = if (i == days.lastIndex) "today" else fmt.format(Date(days[i].dayStartMillis))
                val l = measurer.measure(text, labelStyle)
                val cx = left + slot * i + slot / 2f
                val x = (cx - l.size.width / 2f).coerceIn(left, size.width - l.size.width)
                drawText(l, topLeft = Offset(x, bottom + 4.dp.toPx()))
            }
        }
    }
}

internal fun niceCeil(v: Int): Int = when {
    v <= 4 -> 4
    v <= 10 -> 10
    else -> {
        var step = 10
        while (step * 10 < v) step *= 10
        val unit = if (v <= step * 2) step / 5 else if (v <= step * 5) step / 2 else step
        ((v + unit - 1) / unit) * unit
    }
}

@Composable
private fun BookCoverageCard(item: BookCoverageUi, statuses: Map<String, WordStatus>, onAdd: (Long, Int, PreLearnWord) -> Unit) {
    val book = item.book
    SectionCard(Modifier.testTag("book_${book.id}")) {
        Text(book.title, fontSize = 20.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium)
        when (val s = item.state) {
            CoverageState.Loading -> {
                Spacer(Modifier.height(10.dp))
                Shimmer(Modifier.fillMaxWidth().height(14.dp))
                Spacer(Modifier.height(8.dp))
                Shimmer(Modifier.fillMaxWidth(0.6f).height(14.dp))
            }
            is CoverageState.Failed -> Text(
                "Couldn't read chapter ${book.currentChapter + 1}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            is CoverageState.Ready -> {
                Text(
                    "第${s.chapterIndex + 1}章 · ${s.chapterTitle}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 22.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        formatPercent(s.coverage),
                        fontSize = 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (s.coverage >= TARGET_COVERAGE) MaterialTheme.colorScheme.primary else Brand.Seal,
                        modifier = Modifier.testTag("coverage_${book.id}"),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "known · ${s.wordTokens} words in chapter",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 5.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                CoverageBar(s.coverage, Modifier.fillMaxWidth().height(40.dp).testTag("coverage_bar_${book.id}"))

                if (s.preLearn.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Text("预习 · Pre-learn for this chapter", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    s.preLearn.forEachIndexed { i, w ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f))
                        PreLearnRow(book.id, s.chapterIndex, w, statuses[w.word] ?: WordStatus.NEW, onAdd)
                    }
                } else {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Nothing to pre-learn: you know every dictionary word here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun CoverageBar(fraction: Double, modifier: Modifier) {
    val track = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.15f)
    val marker = MaterialTheme.colorScheme.onSurface
    val fill = if (fraction >= TARGET_COVERAGE) Brand.Flame else Brand.Flame.copy(alpha = 0.75f)
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(modifier.semantics { contentDescription = "Coverage ${formatPercent(fraction)}, target 95%" }) {
        val label = measurer.measure("95%", labelStyle)
        val markerH = size.height - label.size.height - 2.dp.toPx()
        val barH = markerH * 0.5f
        val y = (markerH - barH) / 2f
        val r = CornerRadius(barH / 2f, barH / 2f)
        drawRoundRect(track, Offset(0f, y), Size(size.width, barH), r)
        val w = (size.width * fraction.toFloat().coerceIn(0f, 1f))
        if (w > 0f) drawRoundRect(fill, Offset(0f, y), Size(w, barH), r)
        val mx = size.width * TARGET_COVERAGE.toFloat()
        drawLine(marker, Offset(mx, 0f), Offset(mx, markerH), strokeWidth = 2.dp.toPx())
        val lx = (mx - label.size.width / 2f).coerceAtMost(size.width - label.size.width)
        drawText(label, topLeft = Offset(lx, markerH + 2.dp.toPx()))
    }
}

@Composable
private fun PreLearnRow(bookId: Long, chapterIndex: Int, w: PreLearnWord, status: WordStatus, onAdd: (Long, Int, PreLearnWord) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("prelearn_${bookId}_${w.word}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(w.word, fontSize = 20.sp, lineHeight = 30.sp)
            if (w.sentence != null) Text(
                w.sentence,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        val inReview = status != WordStatus.NEW
        if (inReview) {
            TextButton(onClick = {}, enabled = false, modifier = Modifier.testTag("add_${bookId}_${w.word}")) {
                Text(when (status) {
                    WordStatus.LEARNING -> "In review"
                    WordStatus.IGNORED -> "Ignored"
                    else -> "Known"
                })
            }
        } else {
            FilledTonalButton(
                onClick = { onAdd(bookId, chapterIndex, w) },
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Brand.Flame, contentColor = Color.White),
                modifier = Modifier.testTag("add_${bookId}_${w.word}")) {
                Text("Add to review")
            }
        }
    }
}
