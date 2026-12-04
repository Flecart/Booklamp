package dev.flecart.reading.text

import dev.flecart.reading.model.Lexicon
import dev.flecart.reading.model.SentenceSpan
import dev.flecart.reading.model.Token
import kotlin.math.log10

/**
 * CONTRACT (frozen): Chinese word segmentation, pure Kotlin.
 * Dynamic-programming segmentation over the lexicon: minimise number of tokens; tie-break by better
 * (lower) summed frequency rank. CJK runs not in the lexicon fall back to single characters.
 * Non-CJK runs (latin, digits) become one token each with isWord=false; punctuation/whitespace tokens isWord=false.
 * Tokens must exactly tile the input (concatenation == input).
 */
class Segmenter(private val lexicon: Lexicon) {
    fun segment(text: String): List<Token> {
        val out = ArrayList<Token>(text.length / 2 + 1)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val kind = CharKind.of(cp)
            var j = i + Character.charCount(cp)
            when (kind) {
                CharKind.CJK -> {
                    while (j < text.length && CharKind.of(text.codePointAt(j)) == CharKind.CJK) {
                        j += Character.charCount(text.codePointAt(j))
                    }
                    segmentCjkRun(text, i, j, out)
                }
                CharKind.ALNUM, CharKind.SPACE -> {
                    while (j < text.length && CharKind.of(text.codePointAt(j)) == kind) {
                        j += Character.charCount(text.codePointAt(j))
                    }
                    out += Token(text.substring(i, j), i, j, isWord = false)
                }
                CharKind.PUNCT -> {
                    // Repeated identical marks (……, ——, !!!) stay together; others are one token each.
                    while (j < text.length && text.codePointAt(j) == cp) j += Character.charCount(cp)
                    out += Token(text.substring(i, j), i, j, isWord = false)
                }
            }
            i = j
        }
        return out
    }

    /** DP over code-point boundaries of text[from, to): fewest tokens, then lowest summed rank cost. */
    private fun segmentCjkRun(text: String, from: Int, to: Int, out: MutableList<Token>) {
        // Boundaries as char offsets (code-point aligned, so surrogate pairs are never split).
        val bounds = ArrayList<Int>()
        var p = from
        while (p < to) {
            bounds += p
            p += Character.charCount(text.codePointAt(p))
        }
        bounds += to
        val n = bounds.size - 1
        val maxLen = maxOf(1, lexicon.maxWordLength)
        val count = IntArray(n + 1) { Int.MAX_VALUE }
        val cost = LongArray(n + 1) { Long.MAX_VALUE }
        val back = IntArray(n + 1)
        count[0] = 0
        cost[0] = 0
        for (end in 1..n) {
            val lo = maxOf(0, end - maxLen)
            for (start in end - 1 downTo lo) {
                if (count[start] == Int.MAX_VALUE) continue
                val piece = text.substring(bounds[start], bounds[end])
                val known = lexicon.contains(piece)
                if (!known && end - start != 1) continue
                val c = count[start] + 1
                val k = cost[start] + rankCost(if (known) lexicon.frequencyRank(piece) else null, known)
                if (c < count[end] || (c == count[end] && k < cost[end])) {
                    count[end] = c
                    cost[end] = k
                    back[end] = start
                }
            }
        }
        val ends = ArrayList<Int>()
        var e = n
        while (e > 0) {
            ends += e
            e = back[e]
        }
        var start = 0
        for (idx in ends.indices.reversed()) {
            val end = ends[idx]
            out += Token(text.substring(bounds[start], bounds[end]), bounds[start], bounds[end], isWord = true)
            start = end
        }
    }

    private fun rankCost(rank: Int?, known: Boolean): Long = when {
        rank != null -> rank.toLong().coerceIn(0L, UNRANKED_COST)
        known -> UNRANKED_COST
        else -> UNKNOWN_CHAR_COST
    }

    private companion object {
        const val UNRANKED_COST = 2_000_000L
        const val UNKNOWN_CHAR_COST = 4_000_000L
    }
}

internal enum class CharKind {
    CJK, ALNUM, SPACE, PUNCT;

    companion object {
        /** CJK Ext A + URO (U+3400-9FFF), compatibility ideographs, 〇, and the supplementary ideographic planes (Ext B+). */
        fun isCjk(cp: Int): Boolean =
            cp in 0x3400..0x9FFF || cp in 0xF900..0xFAFF || cp == 0x3007 || cp in 0x20000..0x3FFFF

        fun of(cp: Int): CharKind = when {
            isCjk(cp) -> CJK
            Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> SPACE
            Character.isLetterOrDigit(cp) -> ALNUM
            else -> PUNCT
        }
    }
}

/** Split a paragraph into sentences on 。！？…； and closing quotes that follow them (”」』). */
object Sentences {
    private const val TERMINATORS = "。！？…；!?;"
    private const val CLOSERS = "”」』’）)》〉】\"'"

    fun split(paragraph: String): List<SentenceSpan> {
        val spans = ArrayList<SentenceSpan>()
        var start = 0
        var i = 0
        val n = paragraph.length
        while (i < n) {
            if (paragraph[i] in TERMINATORS) {
                var j = i + 1
                while (j < n && paragraph[j] in TERMINATORS) j++
                while (j < n && paragraph[j] in CLOSERS) j++
                addTrimmed(paragraph, start, j, spans)
                start = j
                i = j
            } else {
                i++
            }
        }
        addTrimmed(paragraph, start, n, spans)
        return spans
    }

    /** Adds [from, to) without surrounding whitespace (incl. ideographic space), if anything is left. */
    private fun addTrimmed(s: String, from: Int, to: Int, out: MutableList<SentenceSpan>) {
        var a = from
        var b = to
        while (a < b && isBlank(s[a])) a++
        while (b > a && isBlank(s[b - 1])) b--
        if (a < b) out += SentenceSpan(a, b)
    }

    private fun isBlank(c: Char) = c.isWhitespace() || c == '　'
}

object Coverage {
    /** Fraction (0..1) of word tokens (isWord) whose text is known. Empty input -> 1.0. */
    fun known(tokens: List<Token>, isKnown: (String) -> Boolean): Double {
        var words = 0
        var known = 0
        for (t in tokens) {
            if (!t.isWord) continue
            words++
            if (isKnown(t.text)) known++
        }
        return if (words == 0) 1.0 else known.toDouble() / words
    }
}

object PreReading {
    /**
     * Rank unknown words of a chapter for pre-teaching: score = countInChapter * weight(frequencyRank)
     * (common words first; unknown rank = low weight). Returns at most [limit] distinct words, best first.
     * Only dictionary words (lexicon.contains) are candidates, so names and stray characters are skipped.
     * Ties keep first-occurrence order.
     */
    fun rank(tokens: List<Token>, isKnown: (String) -> Boolean, lexicon: Lexicon, limit: Int = 10): List<String> {
        if (limit <= 0) return emptyList()
        val counts = LinkedHashMap<String, Int>() // insertion order = first occurrence
        for (t in tokens) {
            if (!t.isWord || isKnown(t.text) || !lexicon.contains(t.text)) continue
            counts[t.text] = (counts[t.text] ?: 0) + 1
        }
        return counts.entries
            // Single characters are usually function words, name fragments or parts of unsegmented
            // compounds: pre-teaching them is low value, so they rank well below real multi-char words.
            .mapIndexed { order, (w, c) ->
                val singleChar = w.codePointCount(0, w.length) == 1
                Triple(w, c * weight(lexicon.frequencyRank(w)) * (if (singleChar) 0.1 else 1.0), order)
            }
            .sortedWith(compareByDescending<Triple<String, Double, Int>> { it.second }.thenBy { it.third })
            .take(limit)
            .map { it.first }
    }

    /** 1.0 for the most common word, decaying slowly with rank (≈0.25 at rank 10 000); no rank -> low weight. */
    internal fun weight(rank: Int?): Double =
        if (rank == null || rank <= 0) UNRANKED_WEIGHT else 1.0 / log10(rank.toDouble() + 9.0)

    private const val UNRANKED_WEIGHT = 0.05
}

object Pinyin {
    // Must stay in sync with numbered_to_marked in tools/build_dict.py.
    private val SYLLABLE = Regex("(?:[uU]:|[eE]\\^|[A-Za-züÜêÊ])+[1-5]")
    private const val VOWELS = "aeiouüê"
    private val MARKS: Map<Char, List<String>> = mapOf(
        'a' to listOf("ā", "á", "ǎ", "à"), 'e' to listOf("ē", "é", "ě", "è"),
        'i' to listOf("ī", "í", "ǐ", "ì"), 'o' to listOf("ō", "ó", "ǒ", "ò"),
        'u' to listOf("ū", "ú", "ǔ", "ù"), 'ü' to listOf("ǖ", "ǘ", "ǚ", "ǜ"),
        'A' to listOf("Ā", "Á", "Ǎ", "À"), 'E' to listOf("Ē", "É", "Ě", "È"),
        'I' to listOf("Ī", "Í", "Ǐ", "Ì"), 'O' to listOf("Ō", "Ó", "Ǒ", "Ò"),
        'U' to listOf("Ū", "Ú", "Ǔ", "Ù"), 'Ü' to listOf("Ǖ", "Ǘ", "Ǚ", "Ǜ"),
        // ê has precomposed forms only for tones 2 and 4; combining marks for 1 and 3.
        'ê' to listOf("ê̄", "ế", "ê̌", "ề"), 'Ê' to listOf("Ê̄", "Ế", "Ê̌", "Ề"),
    )

    /** "ni3 hao3" -> "nǐ hǎo"; handles ü written as u: / v, tone 5 = neutral (no mark), capitals. */
    fun numberedToMarked(numbered: String): String = SYLLABLE.replace(numbered) { m ->
        val tok = m.value
        markSyllable(normalise(tok.dropLast(1)), tok.last() - '0')
    }

    private fun normalise(s: String): String =
        s.replace("u:", "ü").replace("U:", "Ü").replace("v", "ü").replace("V", "Ü")
            .replace("e^", "ê").replace("E^", "Ê")

    /** Mark goes on a / e / ê if present, else the o of "ou", else the last vowel; syllables without vowels stay bare. */
    private fun markSyllable(body: String, tone: Int): String {
        if (tone == 5) return body
        val lower = body.lowercase()
        var idx = -1
        for (v in charArrayOf('a', 'e', 'ê')) {
            idx = lower.indexOf(v)
            if (idx >= 0) break
        }
        if (idx < 0) idx = lower.indexOf("ou")
        if (idx < 0) idx = lower.indexOfLast { it in VOWELS }
        if (idx < 0) return body
        val marked = MARKS[body[idx]]?.get(tone - 1) ?: return body
        return body.substring(0, idx) + marked + body.substring(idx + 1)
    }
}
