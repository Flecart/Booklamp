package dev.flecart.reading.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

private val HEADING = Regex("^#{1,6}\\s+")

/**
 * The little Markdown the AI uses, for display: `**bold**` becomes bold and `# ` heading markers are
 * dropped. An unmatched `**` (for example half-way through a streamed reply) is hidden. Bullets
 * ("- ") and everything else stay as written.
 */
fun aiText(text: String): AnnotatedString = buildAnnotatedString {
    text.lines().forEachIndexed { i, raw ->
        if (i > 0) append('\n')
        var rest = raw.replaceFirst(HEADING, "")
        while (true) {
            val open = rest.indexOf("**")
            val close = if (open < 0) -1 else rest.indexOf("**", open + 2)
            if (close < 0) break
            append(rest.substring(0, open))
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(rest.substring(open + 2, close)) }
            rest = rest.substring(close + 2)
        }
        append(rest.replace("**", ""))
    }
}
