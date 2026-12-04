package dev.flecart.reading.feature.tutor

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.model.DictEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal sealed interface PlacementPhase {
    data object Intro : PlacementPhase
    data object Loading : PlacementPhase
    /** Asking word [index] of [words] at HSK [level]. */
    data class Quiz(val level: Int, val words: List<DictEntry>, val index: Int, val showPinyin: Boolean = false) : PlacementPhase {
        val word get() = words[index]
    }
    data class Result(val applied: Int, val suggested: Int) : PlacementPhase
    data class Applying(val level: Int) : PlacementPhase
    data class Applied(val level: Int, val count: Int) : PlacementPhase
    data class Failed(val message: String) : PlacementPhase
}

internal data class PlacementUi(
    val phase: PlacementPhase = PlacementPhase.Intro,
    val scores: List<Placement.LevelScore> = emptyList(),
)

/** Placement check state machine. [nextSeed] returns a per-install counter so a redo samples new words. */
internal class PlacementViewModel(private val graph: AppGraph, private val nextSeed: () -> Long) : ViewModel() {
    private val _ui = MutableStateFlow(PlacementUi())
    val ui: StateFlow<PlacementUi> = _ui.asStateFlow()

    /** Remaining levels (with their sampled words) after the current one. */
    private var pending: List<Pair<Int, List<DictEntry>>> = emptyList()
    private var knownInLevel = 0

    fun start() {
        if (_ui.value.phase != PlacementPhase.Intro && _ui.value.phase !is PlacementPhase.Failed) return
        _ui.value = PlacementUi(PlacementPhase.Loading)
        viewModelScope.launch {
            try {
                val seed = nextSeed()
                // Untested (empty) levels are skipped; they can never count as known, so they still end the contiguous run.
                pending = (1..Placement.LEVELS)
                    .map { it to graph.dictionary.sampleByHsk(it, Placement.PER_LEVEL, seed) }
                    .filter { it.second.isNotEmpty() }
                nextLevel()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.value = PlacementUi(PlacementPhase.Failed(e.message ?: "Couldn't load the word list"))
            }
        }
    }

    private fun nextLevel() {
        val scores = _ui.value.scores
        val next = pending.firstOrNull()
        if (next == null || Placement.shouldStop(scores)) {
            val applied = Placement.appliedLevel(scores)
            _ui.update { it.copy(phase = PlacementPhase.Result(applied, applied)) }
            return
        }
        pending = pending.drop(1)
        knownInLevel = 0
        _ui.update { it.copy(phase = PlacementPhase.Quiz(next.first, next.second, 0)) }
    }

    fun showPinyin() {
        val q = _ui.value.phase as? PlacementPhase.Quiz ?: return
        _ui.update { it.copy(phase = q.copy(showPinyin = true)) }
    }

    fun answer(known: Boolean) {
        val q = _ui.value.phase as? PlacementPhase.Quiz ?: return
        if (known) knownInLevel++
        if (q.index + 1 < q.words.size) {
            _ui.update { it.copy(phase = q.copy(index = q.index + 1, showPinyin = false)) }
        } else {
            _ui.update { it.copy(scores = it.scores + Placement.LevelScore(q.level, knownInLevel, q.words.size)) }
            nextLevel()
        }
    }

    fun lower() {
        val r = _ui.value.phase as? PlacementPhase.Result ?: return
        _ui.update { it.copy(phase = r.copy(applied = (r.applied - 1).coerceAtLeast(0))) }
    }

    fun apply() {
        val r = _ui.value.phase as? PlacementPhase.Result ?: return
        if (r.applied <= 0) return
        _ui.update { it.copy(phase = PlacementPhase.Applying(r.applied)) }
        viewModelScope.launch {
            try {
                val count = graph.words.markHskLevelsKnown(r.applied)
                _ui.update { it.copy(phase = PlacementPhase.Applied(r.applied, count)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(phase = PlacementPhase.Failed(e.message ?: "Couldn't mark words")) }
            }
        }
    }

    class Factory(private val graph: AppGraph, private val nextSeed: () -> Long) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = PlacementViewModel(graph, nextSeed) as T
    }

    companion object {
        private const val SEED_KEY = "placement_seed"

        /** Returns the stored counter and increments it, so every placement run samples different words. */
        fun nextSeed(context: Context): Long {
            val prefs = context.getSharedPreferences("tutor_prefs", Context.MODE_PRIVATE)
            val seed = prefs.getLong(SEED_KEY, 0L)
            prefs.edit().putLong(SEED_KEY, seed + 1).apply()
            return seed
        }
    }
}
