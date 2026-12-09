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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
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
import dev.flecart.reading.text.BookLexicon
import dev.flecart.reading.ui.Brand

/** Test hook: comma-separated words of a paragraph that currently carry a status tint, in order. */
internal val TintedWordsKey = SemanticsPropertyKey<String>("TintedWords")
internal var SemanticsPropertyReceiver.tintedWords by TintedWordsKey

/** Test hook: the char range "start-end" of the paragraph's last-asked sentence mark, if it has one. */
internal val AskMarkKey = SemanticsPropertyKey<String>("AskMark")
internal var SemanticsPropertyReceiver.askMarked by AskMarkKey

/** The slim bar beside the last sentence sent to the AI ([AskMark]): in the left margin, [MARK_GAP] from the text. */
private val MARK_GAP = 10.dp
private val MARK_WIDTH = 3.dp

/** Test hook: comma-separated words due for review that can be reviewed in place (amber, dotted underline), in order. */
internal val DueWordsKey = SemanticsPropertyKey<String>("DueWords")
internal var SemanticsPropertyReceiver.dueWords by DueWordsKey

/** Test hook: comma-separated NEW single characters missing from the dictionary (dotted underline), in order. */
internal val DottedWordsKey = SemanticsPropertyKey<String>("DottedWords")
internal var SemanticsPropertyReceiver.dottedWords by DottedWordsKey

internal fun tintFor(status: WordStatus): Color? = when (status) {
    WordStatus.NEW -> Brand.WordNew
    WordStatus.LEARNING -> Brand.WordLearning
    WordStatus.KNOWN, WordStatus.IGNORED -> null
}

/** Status of a word token for display: words missing from the status map are NEW. */
internal fun displayStatus(word: String, statuses: Map<String, WordStatus>): WordStatus =
    statuses[word] ?: WordStatus.NEW

/** How a token is marked in the text. */
internal enum class Mark { NONE, NEW, LEARNING, UNLISTED, DUE }

/** The underline of a [Mark.DUE] word: the learning amber, strong enough to see under the light tint. */
private val DueUnderline = Brand.WordLearning.copy(alpha = 0.9f)

/**
 * NEW lexicon words (dictionary words and book idioms/terms) get the NEW tint; a NEW token that is not in the
 * lexicon (the segmenter's single-char fallback, often part of an unknown name) only gets a light dotted
 * underline. A word in [due] (its review is due, see CardRepository.dueInReading) is [Mark.DUE]: amber with a
 * dotted underline, tapping it reviews it in place. Book names are never marked.
 */
internal fun markFor(t: Token, statuses: Map<String, WordStatus>, lexicon: BookLexicon, due: Set<String> = emptySet()): Mark {
    if (!t.isWord || lexicon.isName(t.text)) return Mark.NONE
    val status = displayStatus(t.text, statuses)
    if (t.text in due && status != WordStatus.IGNORED) return Mark.DUE
    return when (status) {
        WordStatus.LEARNING -> Mark.LEARNING
        WordStatus.KNOWN, WordStatus.IGNORED -> Mark.NONE
        WordStatus.NEW -> if (lexicon.contains(t.text)) Mark.NEW else Mark.UNLISTED
    }
}

internal fun readerTextStyle(fontSize: TextUnit, color: Color) = TextStyle(
    fontSize = fontSize,
    lineHeight = fontSize * 1.75f,
    color = color,
    letterSpacing = 0.02.em,
)

private class MarkedRange(val start: Int, val end: Int, val mark: Mark)

/**
 * One paragraph as a single Text. Word tokens are marked by status with rounded per-word backgrounds drawn
 * behind the text (inset so adjacent words stay visibly separate); taps are resolved to a token through the
 * text layout. This keeps a 100-token paragraph at one composable.
 */
@Composable
internal fun ParagraphText(
    index: Int,
    text: String,
    tokens: List<Token>,
    statuses: Map<String, WordStatus>,
    lexicon: BookLexicon,
    /** Words whose review is due: marked so they can be reviewed in place. */
    due: Set<String>,
    fontSize: TextUnit,
    onTap: (Token) -> Unit,
    onLongPress: (Token) -> Unit,
    modifier: Modifier = Modifier,
    /** Chars of the last-asked sentence, marked in the margin. */
    marked: IntRange? = null,
) {
    val annotated = remember(text, fontSize) {
        buildAnnotatedString {
            pushStyle(ParagraphStyle(textIndent = TextIndent(firstLine = (fontSize.value * 2).sp)))
            append(text)
            pop()
        }
    }
    val marks = remember(tokens, statuses, lexicon, due) {
        tokens.mapNotNull { t -> markFor(t, statuses, lexicon, due).takeIf { it != Mark.NONE }?.let { MarkedRange(t.start, t.end, it) } }
    }
    val tinted = remember(marks) {
        marks.filter { it.mark == Mark.NEW || it.mark == Mark.LEARNING || it.mark == Mark.DUE }.joinToString(",") { text.substring(it.start, it.end) }
    }
    val dotted = remember(marks) {
        marks.filter { it.mark == Mark.UNLISTED }.joinToString(",") { text.substring(it.start, it.end) }
    }
    val dueMarked = remember(marks) {
        marks.filter { it.mark == Mark.DUE }.joinToString(",") { text.substring(it.start, it.end) }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val tap by rememberUpdatedState(onTap)
    val longPress by rememberUpdatedState(onLongPress)
    val underline = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val markColor = Brand.Flame.copy(alpha = 0.7f)
    Text(
        text = annotated,
        style = readerTextStyle(fontSize, LocalContentColor.current),
        onTextLayout = { layout = it },
        modifier = modifier
            .fillMaxWidth()
            .testTag(ReaderTags.paragraph(index))
            .semantics {
                tintedWords = tinted
                dottedWords = dotted
                dueWords = dueMarked
                if (marked != null) askMarked = "${marked.first}-${marked.last + 1}"
            }
            .drawWithCache {
                val l = layout
                val fontPx = fontSize.toPx()
                val inset = 1.5.dp.toPx()
                val radius = CornerRadius(4.dp.toPx())
                val shapes = if (l == null || l.layoutInput.text.length != text.length) emptyList() else marks.flatMap { m ->
                    lineRects(l, m.start, m.end, fontPx).map { it to m.mark }
                }
                val dash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx()))
                val stroke = 1.5.dp.toPx()
                // The mark spans the sentence's lines, from the top of its first to the bottom of its last.
                val bar = if (l == null || marked == null || l.layoutInput.text.length != text.length || text.isEmpty()) null else {
                    val first = l.getLineForOffset(marked.first.coerceIn(0, text.length - 1))
                    val last = l.getLineForOffset(marked.last.coerceIn(0, text.length - 1))
                    Rect(-(MARK_GAP + MARK_WIDTH).toPx(), l.getLineTop(first), -MARK_GAP.toPx(), l.getLineBottom(last))
                }
                val barRadius = CornerRadius(MARK_WIDTH.toPx() / 2)
                onDrawBehind {
                    bar?.let { drawRoundRect(markColor, it.topLeft, it.size, barRadius) }
                    for ((r, mark) in shapes) {
                        when (mark) {
                            Mark.NEW, Mark.LEARNING, Mark.DUE -> {
                                drawRoundRect(
                                    color = if (mark == Mark.NEW) Brand.WordNew else Brand.WordLearning,
                                    topLeft = Offset(r.left + inset, r.top),
                                    size = Size((r.width - 2 * inset).coerceAtLeast(1f), r.height),
                                    cornerRadius = radius,
                                )
                                if (mark == Mark.DUE) drawLine(
                                    color = DueUnderline,
                                    start = Offset(r.left + inset, r.bottom + stroke),
                                    end = Offset(r.right - inset, r.bottom + stroke),
                                    strokeWidth = stroke,
                                    pathEffect = dash,
                                )
                            }
                            Mark.UNLISTED -> drawLine(
                                color = underline,
                                start = Offset(r.left + inset, r.bottom),
                                end = Offset(r.right - inset, r.bottom),
                                strokeWidth = stroke,
                                pathEffect = dash,
                            )
                            Mark.NONE -> Unit
                        }
                    }
                }
            }
            .pointerInput(tokens) {
                detectTapGestures(
                    onTap = { pos -> tokenAt(layout, tokens, pos)?.let(tap) },
                    onLongPress = { pos -> tokenAt(layout, tokens, pos)?.let(longPress) },
                )
            },
    )
}

/** One rect per visual line covered by chars [start, end), vertically fitted to the glyphs rather than the tall line box. */
private fun lineRects(layout: TextLayoutResult, start: Int, end: Int, fontPx: Float): List<Rect> {
    val out = ArrayList<Rect>(1)
    var line = -1
    var left = 0f
    var right = 0f
    fun flush() {
        if (line < 0) return
        val baseline = layout.getLineBaseline(line)
        out += Rect(left, baseline - fontPx * 1.0f, right, baseline + fontPx * 0.25f)
    }
    for (i in start until end.coerceAtMost(layout.layoutInput.text.length)) {
        val box = layout.getBoundingBox(i)
        val l = layout.getLineForOffset(i)
        if (l != line) {
            flush()
            line = l
            left = box.left
            right = box.right
        } else {
            left = minOf(left, box.left)
            right = maxOf(right, box.right)
        }
    }
    flush()
    return out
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
    lexicon: BookLexicon,
    due: Set<String>,
    pinyin: Map<String, String>,
    fontSize: TextUnit,
    onTap: (Token) -> Unit,
    onLongPress: (Token) -> Unit,
    modifier: Modifier = Modifier,
    /** Set if the last-asked sentence is in this paragraph: the whole paragraph is marked in the margin. */
    marked: IntRange? = null,
) {
    val style = readerTextStyle(fontSize, LocalContentColor.current).copy(lineHeight = fontSize * 1.3f, letterSpacing = 0.sp)
    val pinyinStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = (fontSize.value * 0.55f).sp,
        lineHeight = (fontSize.value * 0.7f).sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val underline = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    // A 1dp gap between words so adjacent highlighted words stay separate.
    val wordShape = Modifier.padding(horizontal = 1.dp)
    val markColor = Brand.Flame.copy(alpha = 0.7f)
    val markModifier = if (marked == null) Modifier else Modifier
        .semantics { askMarked = "${marked.first}-${marked.last + 1}" }
        .drawBehind {
            drawRoundRect(
                markColor, Offset(-(MARK_GAP + MARK_WIDTH).toPx(), 0f), Size(MARK_WIDTH.toPx(), size.height),
                CornerRadius(MARK_WIDTH.toPx() / 2),
            )
        }
    FlowRow(modifier.fillMaxWidth().testTag(ReaderTags.paragraph(index)).then(markModifier).padding(start = (fontSize.value * 2).dp)) {
        for (t in tokens) {
            val mark = markFor(t, statuses, lexicon, due)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = if (t.isWord) Modifier.combinedClickable(onClick = { onTap(t) }, onLongClick = { onLongPress(t) }) else Modifier,
            ) {
                val py = if (mark == Mark.NEW) pinyin[t.text].orEmpty() else ""
                Text(py, style = pinyinStyle, maxLines = 1)
                Text(
                    AnnotatedString(t.text),
                    style = style,
                    modifier = when (mark) {
                        Mark.NEW -> wordShape.background(Brand.WordNew, RoundedCornerShape(4.dp))
                        Mark.LEARNING -> wordShape.background(Brand.WordLearning, RoundedCornerShape(4.dp))
                        Mark.DUE -> wordShape.background(Brand.WordLearning, RoundedCornerShape(4.dp)).drawBehind {
                            drawLine(DueUnderline, Offset(0f, size.height), Offset(size.width, size.height), 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx())))
                        }
                        Mark.UNLISTED -> wordShape.drawBehind {
                            drawLine(underline, Offset(0f, size.height), Offset(size.width, size.height), 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx())))
                        }
                        Mark.NONE -> Modifier
                    },
                )
            }
        }
    }
}
