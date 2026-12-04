package dev.flecart.reading.feature.tutor

import androidx.compose.runtime.Composable
import dev.flecart.reading.ui.LocalAppGraph

/**
 * CONTRACT (frozen entry points).
 * Chapter talk: Socratic comprehension dialogue about one chapter (core/ai prompts chapter_talk + tutor_core),
 * one question at a time, self-repair prompts, skill map 0-5 shown on demand and updated from the reply's
 * skill_updates block. Shows AiStatusBanner when AI is unreachable.
 */
@Composable
fun ChapterTalkScreen(bookId: Long, chapterIndex: Int, onBack: () -> Unit) {
    ChapterTalkContent(LocalAppGraph.current, bookId, chapterIndex, onBack)
}

/**
 * Placement check (first launch, or from Settings): ~60 yes/no "do you know this word?" items sampled per HSK 3.0
 * level 1..6; a level counts as known at >= 85% yes; then words.markHskLevelsKnown(highest contiguous known level).
 * [onDone] receives the level applied (0 = none).
 */
@Composable
fun PlacementScreen(onDone: (appliedLevel: Int) -> Unit) {
    PlacementContent(LocalAppGraph.current, onDone)
}

/** True once placement was completed or skipped (persisted in SharedPreferences "tutor_prefs", key "placement_done"). */
object PlacementState {
    fun isDone(context: android.content.Context): Boolean =
        context.getSharedPreferences("tutor_prefs", android.content.Context.MODE_PRIVATE).getBoolean("placement_done", false)
    fun setDone(context: android.content.Context, done: Boolean = true) =
        context.getSharedPreferences("tutor_prefs", android.content.Context.MODE_PRIVATE).edit().putBoolean("placement_done", done).apply()
}
