package dev.flecart.reading.model

/** One segmented unit of text. [start]/[end] are char offsets into the source string (end exclusive). */
data class Token(
    val text: String,
    val start: Int,
    val end: Int,
    val isWord: Boolean,          // false for punctuation, whitespace, latin, digits
)

/** A sentence inside a paragraph, char offsets into the paragraph. */
data class SentenceSpan(val start: Int, val end: Int)

data class DictEntry(
    val traditional: String,
    val simplified: String,
    val pinyin: String,           // tone-marked, e.g. "wǒ men"
    val pinyinNumbered: String,   // CEDICT style, e.g. "wo3 men5"
    val definitions: List<String>,
    val hskLevel: Int?,           // 1..9 (HSK 3.0) or null
    val frequencyRank: Int?,      // 1 = most frequent, null if unknown
)

enum class WordStatus { NEW, LEARNING, KNOWN, IGNORED }

/** Minimal lexicon contract used by the segmenter (implemented in :data on top of the dictionary DB, or in-memory in tests). */
interface Lexicon {
    /** Longest headword length in characters. */
    val maxWordLength: Int
    fun contains(word: String): Boolean
    /** Frequency rank, lower = more common; null if unknown. */
    fun frequencyRank(word: String): Int?
}

/** Wave 4: kinds of book-specific terms that the dictionary lacks. */
enum class TermKind { NAME, PLACE, GROUP, IDIOM, TERM }

/** Wave 4: where a book term came from: offline mining of repeated strings, or the AI chapter pass. */
enum class TermSource { MINED, AI }

/**
 * Wave 4: a word specific to one book (character name, place, sect, chengyu or set phrase missing from
 * the dictionary). Always at least 2 characters and literally present in the book's text.
 * Names (NAME/PLACE/GROUP) are never "unknown words": no highlight, no cards, not in coverage.
 */
data class BookTerm(
    val text: String,
    val kind: TermKind,
    val source: TermSource,
    val pinyin: String? = null,
    /** Short English gloss, e.g. "male lead, 彻天府 official" or "to travel a long way". */
    val gloss: String? = null,
) {
    val isName: Boolean get() = kind == TermKind.NAME || kind == TermKind.PLACE || kind == TermKind.GROUP
}
