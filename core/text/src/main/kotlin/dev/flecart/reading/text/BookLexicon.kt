package dev.flecart.reading.text

import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.Lexicon

/**
 * CONTRACT (frozen, Wave 4): the dictionary plus one book's own terms. Terms count as words, so the
 * segmenter (which prefers fewer, longer words) keeps 越之恒 or 不远万里 in one piece.
 * Terms shorter than 2 characters are ignored. Frequency ranks come from [base] only.
 */
class BookLexicon(private val base: Lexicon, terms: Collection<BookTerm>) : Lexicon {
    private val byText: Map<String, BookTerm> =
        terms.filter { it.text.codePointCount(0, it.text.length) >= 2 }.associateBy { it.text }

    override val maxWordLength: Int =
        maxOf(base.maxWordLength, byText.keys.maxOfOrNull { it.codePointCount(0, it.length) } ?: 0)

    override fun contains(word: String): Boolean = word in byText || base.contains(word)
    override fun frequencyRank(word: String): Int? = base.frequencyRank(word)

    /** The book term for [word], or null if it is only (or not even) a dictionary word. */
    fun term(word: String): BookTerm? = byText[word]
}
