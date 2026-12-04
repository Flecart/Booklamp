package dev.flecart.reading.feature.reader

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.flecart.reading.model.Token
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.ui.Brand

/** Test hook: comma-separated words of a paragraph that currently carry a status tint, in order. */
internal val TintedWordsKey = SemanticsPropertyKey<String>("TintedWords")
internal var SemanticsPropertyReceiver.tintedWords by TintedWordsKey

internal fun tintFor(status: WordStatus): Color? = when (status) {
    WordStatus.NEW -> Brand.WordNew
    WordStatus.LEARNING -> Brand.WordLearning
    WordStatus.KNOWN, WordStatus.IGNORED -> null
}

/**
 * Status of a word token for display. Words missing from the status map are NEW, but only dictionary
 * words get the NEW tint (names and stray characters stay plain).
 */
internal fun displayStatus(word: String, statuses: Map<String, WordStatus>, inLexicon: (String) -> Boolean): WordStatus? {
    val s = statuses[word] ?: WordStatus.NEW
    return if (s == WordStatus.NEW && !inLexicon(word)) null else s
}

internal fun readerTextStyle(fontSize: TextUnit, color: Color) = TextStyle(
    fontSize = fontSize,
    lineHeight = fontSize * 1.75f,
    color = color,
    letterSpacing = 0.02.em,
)

/**
 * One paragraph as a single Text: word tokens are tinted by status with background spans; taps are
 * resolved to a token through the text layout. This keeps a 100-token paragraph at one composable.
 */
@Composable
internal fun ParagraphText(
    index: Int,
    text: String,
    tokens: List<Token>,
    statuses: Map<String, WordStatus>,
    inLexicon: (String) -> Boolean,
    fontSize: TextUnit,
    onTap: (Token) -> Unit,
    onLongPress: (Token) -> Unit,
    modifier: Modifier = Modifier,
) {
    val built = remember(text, tokens, statuses, inLexicon, fontSize) {
        val tinted = ArrayList<String>()
        val annotated = buildAnnotatedString {
            pushStyle(ParagraphStyle(textIndent = TextIndent(firstLine = (fontSize.value * 2).sp)))
            append(text)
            for (t in tokens) {
                if (!t.isWord) continue
                val tint = displayStatus(t.text, statuses, inLexicon)?.let(::tintFor) ?: continue
                addStyle(SpanStyle(background = tint), t.start, t.end)
                tinted += t.text
            }
            pop()
        }
        annotated to tinted.joinToString(",")
    }
    val layoutHolder = remember { arrayOfNulls<TextLayoutResult>(1) }
    val tap by rememberUpdatedState(onTap)
    val longPress by rememberUpdatedState(onLongPress)
    Text(
        text = built.first,
        style = readerTextStyle(fontSize, LocalContentColor.current),
        onTextLayout = { layoutHolder[0] = it },
        modifier = modifier
            .fillMaxWidth()
            .testTag(ReaderTags.paragraph(index))
            .semantics { tintedWords = built.second }
            .pointerInput(tokens) {
                detectTapGestures(
                    onTap = { pos -> tokenAt(layoutHolder[0], tokens, pos)?.let(tap) },
                    onLongPress = { pos -> tokenAt(layoutHolder[0], tokens, pos)?.let(longPress) },
                )
            },
    )
}

/** Resolves a pointer position to the word token under it, or null (punctuation, margins, line ends). */
internal fun tokenAt(layout: TextLayoutResult?, tokens: List<Token>, pos: Offset): Token? {
    layout ?: return null
    val len = layout.layoutInput.text.length
    if (len == 0) return null
    val offset = layout.getOffsetForPosition(pos)
    val ch = listOf(offset, offset - 1).firstOrNull { it in 0 until len && layout.getBoundingBox(it).contains(pos) }
        ?: return null
    // Binary search for the token covering char [ch].
    var lo = 0
    var hi = tokens.size - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val t = tokens[mid]
        when {
            ch < t.start -> hi = mid - 1
            ch >= t.end -> lo = mid + 1
            else -> return t.takeIf { it.isWord }
        }
    }
    return null
}

/**
 * Pinyin-above mode: a FlowRow of word columns, pinyin shown above NEW dictionary words only.
 * Heavier than [ParagraphText]; used only while the toggle is on.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun PinyinParagraph(
    index: Int,
    tokens: List<Token>,
    statuses: Map<String, WordStatus>,
    inLexicon: (String) -> Boolean,
    pinyin: Map<String, String>,
    fontSize: TextUnit,
    onTap: (Token) -> Unit,
    onLongPress: (Token) -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = readerTextStyle(fontSize, LocalContentColor.current).copy(lineHeight = fontSize * 1.3f, letterSpacing = 0.sp)
    val pinyinStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = (fontSize.value * 0.55f).sp,
        lineHeight = (fontSize.value * 0.7f).sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(modifier.fillMaxWidth().testTag(ReaderTags.paragraph(index)).padding(start = (fontSize.value * 2).dp)) {
        for (t in tokens) {
            val status = if (t.isWord) displayStatus(t.text, statuses, inLexicon) else null
            val tint = status?.let(::tintFor)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = if (t.isWord) Modifier.combinedClickable(onClick = { onTap(t) }, onLongClick = { onLongPress(t) }) else Modifier,
            ) {
                val py = if (status == WordStatus.NEW) pinyin[t.text].orEmpty() else ""
                Text(py, style = pinyinStyle, maxLines = 1)
                Text(
                    AnnotatedString(t.text),
                    style = style,
                    modifier = if (tint != null) Modifier.background(tint) else Modifier,
                )
            }
        }
    }
}
