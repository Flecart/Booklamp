package dev.flecart.reading.text

import dev.flecart.reading.model.Lexicon
import dev.flecart.reading.model.SentenceSpan
import dev.flecart.reading.model.Token

/**
 * CONTRACT (frozen): Chinese word segmentation, pure Kotlin.
 * Dynamic-programming segmentation over the lexicon: minimise number of tokens; tie-break by better
 * (lower) summed frequency rank. CJK runs not in the lexicon fall back to single characters.
 * Non-CJK runs (latin, digits) become one token each with isWord=false; punctuation/whitespace tokens isWord=false.
 * Tokens must exactly tile the input (concatenation == input).
 */
class Segmenter(private val lexicon: Lexicon) {
    fun segment(text: String): List<Token> = TODO("Wave 1: :core:text agent")
}

/** Split a paragraph into sentences on 。！？…； and closing quotes that follow them (”」』). */
object Sentences {
    fun split(paragraph: String): List<SentenceSpan> = TODO("Wave 1: :core:text agent")
}

object Coverage {
    /** Fraction (0..1) of word tokens (isWord) whose text is known. Empty input -> 1.0. */
    fun known(tokens: List<Token>, isKnown: (String) -> Boolean): Double = TODO("Wave 1: :core:text agent")
}

object PreReading {
    /**
     * Rank unknown words of a chapter for pre-teaching: score = countInChapter * weight(frequencyRank)
     * (common words first; unknown rank = low weight). Returns at most [limit] distinct words, best first.
     */
    fun rank(tokens: List<Token>, isKnown: (String) -> Boolean, lexicon: Lexicon, limit: Int = 10): List<String> =
        TODO("Wave 1: :core:text agent")
}

object Pinyin {
    /** "ni3 hao3" -> "nǐ hǎo"; handles ü written as u: / v, tone 5 = neutral (no mark), capitals. */
    fun numberedToMarked(numbered: String): String = TODO("Wave 1: :core:text agent")
}
