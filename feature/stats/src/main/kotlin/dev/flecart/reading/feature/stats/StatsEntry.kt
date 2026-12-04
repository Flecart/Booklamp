package dev.flecart.reading.feature.stats

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.flecart.reading.ui.LocalAppGraph

/** CONTRACT (frozen entry point): known words, due count, reviews/day, per-book coverage. */
@Composable
fun StatsScreen() {
    val graph = LocalAppGraph.current
    val now = remember { System.currentTimeMillis() }
    StatsContent(graph = graph, nowMillis = now)
}
