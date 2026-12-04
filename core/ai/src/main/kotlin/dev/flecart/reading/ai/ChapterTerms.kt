package dev.flecart.reading.ai

import dev.flecart.reading.model.BookTerm

/**
 * CONTRACT (frozen, Wave 4): the AI chapter pass that finds words the dictionary lacks: character
 * names, places, sects/organisations, chengyu and set phrases (with pinyin and a short English gloss).
 */
object ChapterTerms {
    /** System prompt for one chapter. [knownTerms] are the book's terms found so far (to keep names consistent). */
    fun system(bookTitle: String, chapterTitle: String, chapterText: String, knownTerms: List<String>): String =
        TODO("Wave 4")

    /** Parses the reply into terms (source = AI). Lenient: skips malformed items; never throws. */
    fun parse(reply: String): List<BookTerm> = TODO("Wave 4")
}
