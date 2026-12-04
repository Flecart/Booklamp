package dev.flecart.reading.feature.review

import androidx.compose.runtime.Composable
import dev.flecart.reading.ui.LocalAppGraph

/** CONTRACT (frozen entry point): daily FSRS review session over due cards. */
@Composable
fun ReviewScreen(onDone: () -> Unit) { ReviewSession(graph = LocalAppGraph.current, onDone = onDone) }
