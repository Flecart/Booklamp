package dev.flecart.reading.epub

/**
 * Lenient (X)HTML-to-text helpers. This is deliberately NOT an XML parser: chapter files in the wild
 * contain undeclared entities, unclosed tags and other sloppy markup, so we tokenize by hand.
 */
internal object HtmlText {

    /** Result of extracting a chapter document. */
    class Extracted(
        val paragraphs: List<String>,
        /** Text of the first <h1>..<h6> found in the body, if any. */
        val firstHeading: String?,
        /** Text of <head><title>, if any. */
        val docTitle: String?,
    )

    /** Tags whose start or end splits paragraphs. */
    private val BLOCK_TAGS = setOf(
        "p", "div", "br", "hr", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ul", "ol", "dl", "dt", "dd",
        "blockquote", "section", "article", "header", "footer", "aside", "nav", "main", "figure",
        "figcaption", "table", "thead", "tbody", "tfoot", "tr", "td", "th", "caption", "pre", "address",
        "body", "html", "center", "details", "summary",
    )

    /** Tags whose whole content is dropped. */
    private val SKIP_TAGS = setOf("script", "style", "head", "title", "svg", "math", "rt", "rp", "template", "object")

    private val HEADING_TAGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")

    fun extract(html: String): Extracted {
        val paragraphs = ArrayList<String>()
        val current = StringBuilder()
        var firstHeading: String? = null
        var docTitle: String? = null

        var inHeading = false
        val headingText = StringBuilder()

        fun flush() {
            val p = normalizeParagraph(current.toString())
            if (p.isNotEmpty()) paragraphs += p
            current.setLength(0)
        }

        fun appendText(raw: String) {
            if (raw.isEmpty()) return
            val decoded = decodeEntities(raw)
            current.append(decoded)
            if (inHeading) headingText.append(decoded)
        }

        val n = html.length
        var i = 0
        while (i < n) {
            val lt = html.indexOf('<', i)
            if (lt < 0) {
                appendText(html.substring(i)); break
            }
            if (lt > i) appendText(html.substring(i, lt))
            i = lt
            when {
                html.startsWith("<!--", i) -> {
                    val end = html.indexOf("-->", i + 4)
                    i = if (end < 0) n else end + 3
                }
                html.startsWith("<![CDATA[", i) -> {
                    val end = html.indexOf("]]>", i + 9)
                    val text = if (end < 0) html.substring(i + 9) else html.substring(i + 9, end)
                    current.append(text) // CDATA is literal: no entity decoding
                    if (inHeading) headingText.append(text)
                    i = if (end < 0) n else end + 3
                }
                html.startsWith("<!", i) || html.startsWith("<?", i) -> {
                    i = skipDeclaration(html, i)
                }
                else -> {
                    val tag = readTag(html, i)
                    if (tag == null) {
                        // A lone '<' that does not start a tag: keep it as text.
                        appendText("<"); i += 1; continue
                    }
                    i = tag.end
                    val name = tag.name
                    if (!tag.closing && name in SKIP_TAGS && !tag.selfClosing) {
                        val closeAt = findClose(html, i, name)
                        if (name == "title" && docTitle == null) {
                            docTitle = normalizeParagraph(decodeEntities(stripTags(html.substring(i, closeAt.first))))
                                .ifEmpty { null }
                        }
                        // <head> also contains <title>: scan it for the title.
                        if (name == "head" && docTitle == null) {
                            docTitle = findTitle(html.substring(i, closeAt.first))
                        }
                        i = closeAt.second
                        continue
                    }
                    if (name in BLOCK_TAGS) flush()
                    if (name in HEADING_TAGS) {
                        if (!tag.closing && !tag.selfClosing) {
                            inHeading = true; headingText.setLength(0)
                        } else if (tag.closing && inHeading) {
                            inHeading = false
                            if (firstHeading == null) firstHeading = normalizeParagraph(headingText.toString()).ifEmpty { null }
                        }
                    }
                }
            }
        }
        flush()
        if (inHeading && firstHeading == null) firstHeading = normalizeParagraph(headingText.toString()).ifEmpty { null }
        return Extracted(paragraphs, firstHeading, docTitle)
    }

    /** Plain text of an HTML fragment (e.g. an OPF description), paragraphs joined by newlines. */
    fun toPlainText(html: String): String = extract(html).paragraphs.joinToString("\n")

    private fun findTitle(head: String): String? {
        val m = Regex("<title\\b[^>]*>([\\s\\S]*?)</title\\s*>", RegexOption.IGNORE_CASE).find(head) ?: return null
        return normalizeParagraph(decodeEntities(stripTags(m.groupValues[1]))).ifEmpty { null }
    }

    private fun stripTags(s: String): String = s.replace(Regex("<[^>]*>"), " ")

    private class Tag(val name: String, val closing: Boolean, val selfClosing: Boolean, val end: Int)

    /** Parses a tag starting at [start] (which is '<'); null if it is not a tag. Respects quoted attributes. */
    private fun readTag(s: String, start: Int): Tag? {
        var i = start + 1
        val n = s.length
        var closing = false
        if (i < n && s[i] == '/') { closing = true; i++ }
        val nameStart = i
        while (i < n && (s[i].isLetterOrDigit() || s[i] == ':' || s[i] == '-' || s[i] == '_')) i++
        if (i == nameStart || !s[nameStart].isLetter()) return null
        var name = s.substring(nameStart, i).lowercase()
        val colon = name.lastIndexOf(':')
        if (colon >= 0) name = name.substring(colon + 1) // e.g. <html:p>
        var quote = 0.toChar()
        while (i < n) {
            val c = s[i]
            if (quote != 0.toChar()) {
                if (c == quote) quote = 0.toChar()
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == '>') {
                val selfClosing = s[i - 1] == '/'
                return Tag(name, closing, selfClosing, i + 1)
            }
            i++
        }
        return Tag(name, closing, false, n) // unterminated tag: swallow the rest
    }

    /** Finds `</name>` from [from]; returns (contentEnd, afterClose). Unclosed -> end of input. */
    private fun findClose(s: String, from: Int, name: String): Pair<Int, Int> {
        val m = Regex("</\\s*(?:[a-zA-Z0-9_-]+:)?" + Regex.escape(name) + "\\s*>", RegexOption.IGNORE_CASE)
            .find(s, from) ?: return s.length to s.length
        return m.range.first to m.range.last + 1
    }

    private fun skipDeclaration(s: String, start: Int): Int {
        // <!DOCTYPE ... [ internal subset ] > or <? ... ?>
        var i = start + 2
        var bracket = 0
        while (i < s.length) {
            when (s[i]) {
                '[' -> bracket++
                ']' -> if (bracket > 0) bracket--
                '>' -> if (bracket == 0) return i + 1
            }
            i++
        }
        return s.length
    }

    private fun isCjk(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c) ?: return false
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            b == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
            b == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS ||
            b == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
            b == Character.UnicodeBlock.GENERAL_PUNCTUATION && (c == '“' || c == '”' || c == '‘' || c == '’' || c == '…' || c == '—') ||
            Character.isSurrogate(c)
    }

    /**
     * Collapses whitespace runs to one space (dropping them entirely between two CJK characters, where
     * a source line break must not become a visible space), strips invisible characters and trims
     * leading/trailing whitespace including U+3000 indentation and NBSP.
     */
    fun normalizeParagraph(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        val n = raw.length
        while (i < n) {
            val c = raw[i]
            if (c == '­' || c == '​' || c == '﻿' || c == '‌' || c == '‍') { i++; continue }
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C') {
                var j = i
                var hasNewline = false
                while (j < n && (raw[j] == ' ' || raw[j] == '\t' || raw[j] == '\n' || raw[j] == '\r' || raw[j] == '\u000C')) {
                    if (raw[j] == '\n' || raw[j] == '\r') hasNewline = true
                    j++
                }
                val prev = if (sb.isNotEmpty()) sb[sb.length - 1] else null
                val next = if (j < n) raw[j] else null
                val dropBetweenCjk = hasNewline && prev != null && next != null && isCjk(prev) && isCjk(next)
                if (!dropBetweenCjk) sb.append(' ')
                i = j
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString().trim { it.isWhitespace() || it == '　' || it == ' ' }
    }

    // ---------------------------------------------------------------- entities

    private val NAMED: Map<String, Int> = mapOf(
        "nbsp" to 0xA0, "amp" to '&'.code, "lt" to '<'.code, "gt" to '>'.code, "quot" to '"'.code,
        "apos" to '\''.code, "hellip" to 0x2026, "mdash" to 0x2014, "ndash" to 0x2013, "lsquo" to 0x2018,
        "rsquo" to 0x2019, "ldquo" to 0x201C, "rdquo" to 0x201D, "sbquo" to 0x201A, "bdquo" to 0x201E,
        "laquo" to 0xAB, "raquo" to 0xBB, "lsaquo" to 0x2039, "rsaquo" to 0x203A, "middot" to 0xB7,
        "bull" to 0x2022, "copy" to 0xA9, "reg" to 0xAE, "trade" to 0x2122, "times" to 0xD7,
        "divide" to 0xF7, "shy" to 0xAD, "ensp" to 0x2002, "emsp" to 0x2003, "thinsp" to 0x2009,
        "zwj" to 0x200D, "zwnj" to 0x200C, "lrm" to 0x200E, "rlm" to 0x200F, "deg" to 0xB0,
        "plusmn" to 0xB1, "sect" to 0xA7, "para" to 0xB6, "euro" to 0x20AC, "yen" to 0xA5,
        "pound" to 0xA3, "cent" to 0xA2, "curren" to 0xA4, "iexcl" to 0xA1, "iquest" to 0xBF,
        "prime" to 0x2032, "Prime" to 0x2033, "larr" to 0x2190, "rarr" to 0x2192, "uarr" to 0x2191,
        "darr" to 0x2193, "harr" to 0x2194, "hearts" to 0x2665, "spades" to 0x2660, "clubs" to 0x2663,
        "diams" to 0x2666, "star" to 0x2606, "frac12" to 0xBD, "frac14" to 0xBC, "frac34" to 0xBE,
        "sup1" to 0xB9, "sup2" to 0xB2, "sup3" to 0xB3, "micro" to 0xB5, "ordf" to 0xAA, "ordm" to 0xBA,
        "not" to 0xAC, "macr" to 0xAF, "acute" to 0xB4, "cedil" to 0xB8, "uml" to 0xA8, "brvbar" to 0xA6,
        "dagger" to 0x2020, "Dagger" to 0x2021, "permil" to 0x2030, "oline" to 0x203E, "minus" to 0x2212,
        "infin" to 0x221E, "ne" to 0x2260, "le" to 0x2264, "ge" to 0x2265, "asymp" to 0x2248,
        "szlig" to 0xDF, "agrave" to 0xE0, "aacute" to 0xE1, "acirc" to 0xE2, "atilde" to 0xE3,
        "auml" to 0xE4, "aring" to 0xE5, "aelig" to 0xE6, "ccedil" to 0xE7, "egrave" to 0xE8,
        "eacute" to 0xE9, "ecirc" to 0xEA, "euml" to 0xEB, "igrave" to 0xEC, "iacute" to 0xED,
        "icirc" to 0xEE, "iuml" to 0xEF, "ntilde" to 0xF1, "ograve" to 0xF2, "oacute" to 0xF3,
        "ocirc" to 0xF4, "otilde" to 0xF5, "ouml" to 0xF6, "oslash" to 0xF8, "ugrave" to 0xF9,
        "uacute" to 0xFA, "ucirc" to 0xFB, "uuml" to 0xFC, "yacute" to 0xFD, "yuml" to 0xFF,
        "Agrave" to 0xC0, "Aacute" to 0xC1, "Acirc" to 0xC2, "Auml" to 0xC4, "Ccedil" to 0xC7,
        "Egrave" to 0xC8, "Eacute" to 0xC9, "Ecirc" to 0xCA, "Iacute" to 0xCD, "Ntilde" to 0xD1,
        "Oacute" to 0xD3, "Ouml" to 0xD6, "Uacute" to 0xDA, "Uuml" to 0xDC,
        "alpha" to 0x3B1, "beta" to 0x3B2, "gamma" to 0x3B3, "delta" to 0x3B4, "pi" to 0x3C0,
        "sigma" to 0x3C3, "omega" to 0x3C9, "mu" to 0x3BC, "lambda" to 0x3BB,
    )

    private val ENTITY = Regex("&(#[0-9]{1,8}|#[xX][0-9a-fA-F]{1,7}|[A-Za-z][A-Za-z0-9]{1,31});?")

    private fun entityCodePoint(body: String): Int? = when {
        body.startsWith("#x") || body.startsWith("#X") -> body.substring(2).toIntOrNull(16)
        body.startsWith("#") -> body.substring(1).toIntOrNull()
        else -> NAMED[body]
    }

    private fun safeCodePoint(cp: Int): Int =
        if (cp <= 0 || cp > 0x10FFFF || cp in 0xD800..0xDFFF) 0xFFFD else cp

    /** Decodes named (common subset) and numeric HTML entities. Unknown named entities stay literal. */
    fun decodeEntities(s: String): String {
        if (s.indexOf('&') < 0) return s
        return ENTITY.replace(s) { m ->
            val body = m.groupValues[1]
            val cp = entityCodePoint(body)
            // Named entities without ';' are only accepted for numeric forms (HTML is laxer, but this avoids
            // mangling things like "&copy2" in URLs/text).
            if (cp == null || (!m.value.endsWith(";") && !body.startsWith("#"))) m.value
            else String(Character.toChars(safeCodePoint(cp)))
        }
    }

    /**
     * Prepares XML text for a strict DOM parser: rewrites HTML named entities (undeclared without the DTD)
     * to numeric references, escapes unknown ones, and removes the DOCTYPE so no DTD is ever resolved.
     */
    fun sanitizeXml(xml: String): String {
        var s = xml
        val dt = s.indexOf("<!DOCTYPE", ignoreCase = true)
        if (dt >= 0) s = s.substring(0, dt) + s.substring(skipDeclaration(s, dt))
        val xmlBuiltins = setOf("amp", "lt", "gt", "quot", "apos")
        // A bare '&' that does not start a reference is a fatal XML error: escape it.
        s = Regex("&(?!#[0-9]+;|#[xX][0-9a-fA-F]+;|[A-Za-z][A-Za-z0-9]{1,31};)").replace(s, "&amp;")
        return Regex("&([A-Za-z][A-Za-z0-9]{1,31});").replace(s) { m ->
            val name = m.groupValues[1]
            when {
                name in xmlBuiltins -> m.value
                NAMED[name] != null -> "&#${NAMED[name]};"
                else -> "&amp;$name;"
            }
        }
    }
}
