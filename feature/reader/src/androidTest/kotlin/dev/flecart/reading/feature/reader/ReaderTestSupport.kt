package dev.flecart.reading.feature.reader

import android.content.Context
import dev.flecart.reading.ui.ReaderPrefs
import java.io.File

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import org.junit.Assert.assertTrue

/* Helpers shared by the reader's Compose UI tests. */

/** Clears what the reader keeps between runs: settings, sentence marks and saved AI chats. */
internal fun resetReaderState(context: Context) {
    ReaderPrefs.prefs(context).edit().clear().commit()
    context.getSharedPreferences("reader_marks", Context.MODE_PRIVATE).edit().clear().commit()
    File(context.filesDir, "explain").deleteRecursively()
    File(context.cacheDir, "explain").deleteRecursively()
}

internal fun ComposeContentTestRule.setReader(
    graph: AppGraph,
    bookId: Long,
    onChapterTalk: (Long, Int) -> Unit = { _, _ -> },
) = setContent {
    ShudengTheme(dark = false) {
        CompositionLocalProvider(LocalAppGraph provides graph) {
            ReaderScreen(bookId = bookId, onBack = {}, onChapterTalk = onChapterTalk)
        }
    }
}

internal fun ComposeContentTestRule.waitForTag(tag: String) = waitUntil(10_000) {
    onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
}

internal fun ComposeContentTestRule.layoutOf(index: Int): TextLayoutResult {
    val results = mutableListOf<TextLayoutResult>()
    onNodeWithTag(ReaderTags.paragraph(index)).fetchSemanticsNode()
        .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
    return results.first()
}

/** Taps (or long-presses) the first char of [word] inside paragraph [index], using the real text layout. */
internal fun ComposeContentTestRule.touchWord(index: Int, word: String, long: Boolean = false, last: Boolean = false) {
    val node = onNodeWithTag(ReaderTags.paragraph(index))
    val layout = layoutOf(index)
    val text = layout.layoutInput.text.text
    val at = if (last) text.lastIndexOf(word) else text.indexOf(word)
    assertTrue("'$word' not in paragraph $index", at >= 0)
    val center = layout.getBoundingBox(at).center
    node.performTouchInput { if (long) longClick(center) else click(center) }
}

private fun ComposeContentTestRule.wordsOf(index: Int, key: SemanticsPropertyKey<String>): List<String> =
    onNodeWithTag(ReaderTags.paragraph(index)).fetchSemanticsNode().config.getOrNull(key)
        .orEmpty().split(',').filter { it.isNotEmpty() }

/** Words of paragraph [index] with a status tint, in order. */
internal fun ComposeContentTestRule.tinted(index: Int) = wordsOf(index, TintedWordsKey)

/** Words of paragraph [index] with the dotted "not in the lexicon" underline, in order. */
internal fun ComposeContentTestRule.dotted(index: Int) = wordsOf(index, DottedWordsKey)
