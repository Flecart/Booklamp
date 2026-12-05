package dev.flecart.reading.feature.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.feature.settings.AiStatusBanner
import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.ui.Brand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun termKindLabel(kind: TermKind) = when (kind) {
    TermKind.NAME -> "人名 Name"
    TermKind.PLACE -> "地名 Place"
    TermKind.GROUP -> "门派·组织 Group"
    TermKind.IDIOM -> "成语 Idiom"
    TermKind.TERM -> "术语 Term"
}

/** Sheet sections, in order: names grouped by kind, then idioms and terms together. */
private val SECTIONS = listOf(
    "人名 Names" to setOf(TermKind.NAME),
    "地名 Places" to setOf(TermKind.PLACE),
    "门派·组织 Groups" to setOf(TermKind.GROUP),
    "成语·术语 Idioms & terms" to setOf(TermKind.IDIOM, TermKind.TERM),
)

private sealed interface FindState {
    data object Idle : FindState
    data object Running : FindState
    data class Unavailable(val status: AiStatus) : FindState
    data class Done(val added: Int) : FindState
    data class Failed(val message: String) : FindState
}

/**
 * 人物: the book's terms (names, places, sects, then idioms and terms) with pinyin and gloss.
 * "Find with AI" runs the AI term pass over [chapterIndex] (null while no chapter is open).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CharactersSheet(graph: AppGraph, bookId: Long, chapterIndex: Int?, onDismiss: () -> Unit) {
    val terms by remember(graph, bookId) { graph.bookLexicon.terms(bookId) }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var find by remember { mutableStateOf<FindState>(FindState.Idle) }

    fun findWithAi() {
        val chapter = chapterIndex ?: return
        find = FindState.Running
        scope.launch {
            find = try {
                val status = graph.ai.status()
                if (status.hint != NetworkHint.OK) {
                    FindState.Unavailable(status)
                } else {
                    graph.bookLexicon.discoverWithAi(bookId, chapter).fold(
                        onSuccess = { FindState.Done(it) },
                        onFailure = { FindState.Failed(it.message ?: it::class.java.simpleName) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FindState.Failed(e.message ?: e::class.java.simpleName)
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // Full height: the terms arrive after the sheet opens, and a sheet sized by its first (empty)
        // content does not grow to show them.
        LazyColumn(Modifier.fillMaxSize().testTag(ReaderTags.CHARACTERS_SHEET), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Text("人物 Characters", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            }
            if (terms.isEmpty()) {
                item {
                    Text(
                        "No names found yet. 还没有找到人名。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    )
                }
            }
            for ((title, kinds) in SECTIONS) {
                val section = terms.filter { it.kind in kinds }
                if (section.isEmpty()) continue
                item(key = title) {
                    Text(
                        title,
                        style = MaterialTheme.typography.labelLarge,
                        color = Brand.Flame,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
                    )
                }
                items(section, key = { it.text }) { TermRow(it, onDismiss) }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
                    FindWithAi(find, enabled = chapterIndex != null, onFind = ::findWithAi)
                }
            }
        }
    }
}

@Composable
private fun TermRow(term: BookTerm, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp).testTag(ReaderTags.term(term.text)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(term.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.widthIn(min = 72.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            term.pinyin?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Brand.Seal) }
            term.gloss?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        PlecoButton(term.text, before = onDismiss)
    }
}

@Composable
private fun FindWithAi(state: FindState, enabled: Boolean, onFind: () -> Unit) {
    when (state) {
        FindState.Running -> Row(Modifier.testTag(ReaderTags.CHARACTERS_PROGRESS), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Text("Reading this chapter… 正在读这一章", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        is FindState.Unavailable -> Box(Modifier.fillMaxWidth().testTag(ReaderTags.AI_BANNER)) {
            AiStatusBanner(state.status, onRetry = onFind)
        }
        else -> {
            OutlinedButton(onClick = onFind, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag(ReaderTags.CHARACTERS_FIND)) {
                Text("Find with AI 用AI查找")
            }
            val result = when (state) {
                is FindState.Done -> if (state.added == 0) "Nothing new in this chapter. 本章没有新词。" else "Found ${state.added} new. 找到 ${state.added} 个。"
                is FindState.Failed -> "Could not search: ${state.message}"
                else -> null
            }
            result?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state is FindState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp).testTag(ReaderTags.CHARACTERS_RESULT),
                )
            }
        }
    }
}
