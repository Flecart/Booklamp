package dev.flecart.reading.ai

import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * CONTRACT (frozen, Wave 4): the AI chapter pass that finds words the dictionary lacks: character
 * names, places, sects/organisations, chengyu and set phrases (with pinyin and a short English gloss).
 */
object ChapterTerms {
    private const val TEMPLATE = "chapter_terms"
    /** Name separators novels use between the parts of a transliterated name: `·`, `・`, `‧` and `•`. */
    private val NAME_DOTS = setOf(0x00B7, 0x30FB, 0x2027, 0x2022)
    private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
    private val FENCED = Regex("```[A-Za-z]*[ \\t]*\\r?\\n(.*?)```", RegexOption.DOT_MATCHES_ALL)

    /** System prompt for one chapter. [knownTerms] are the book's terms found so far (to keep names consistent). */
    fun system(bookTitle: String, chapterTitle: String, chapterText: String, knownTerms: List<String>): String =
        Prompts.render(
            Prompts.load(TEMPLATE),
            mapOf(
                "book_title" to bookTitle,
                "chapter_title" to chapterTitle,
                "chapter_text" to chapterText,
                "known_terms" to knownTerms.ifEmpty { listOf("(none)") }.joinToString("\n"),
            ),
        )

    /**
     * Parses the reply into terms (source = AI). Lenient: skips malformed items; never throws.
     *
     * The `{"terms":[...]}` object (or a bare array) is taken from the first fenced block that yields at
     * least one valid term, else from the span between the first `{` and the last `}` of the reply. A reply
     * cut off mid-array still yields the items before the cut. Each item needs a `text` of at least 2 Han
     * characters that starts and ends with one and holds nothing else except name dots (`·`, `・`, `‧`, `•`,
     * kept as written); unknown or missing kinds become [TermKind.TERM], blank pinyin or gloss become null,
     * and only the first item with a given text is kept.
     */
    fun parse(reply: String): List<BookTerm> =
        candidates(reply).mapNotNull(::termsArray).map(::toTerms).firstOrNull { it.isNotEmpty() } ?: emptyList()

    private fun toTerms(items: JsonArray): List<BookTerm> {
        val seen = HashSet<String>()
        return items.mapNotNull(::toTerm).filter { seen.add(it.text) }
    }

    /** JSON texts to try, best first. The last one closes an array truncated after a complete item. */
    private fun candidates(reply: String): Sequence<String> = sequence {
        FENCED.findAll(reply).forEach { yield(it.groupValues[1]) }
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start in 0 until end) {
            val span = reply.substring(start, end + 1)
            yield(span)
            yield("$span]}")
        }
    }

    private fun termsArray(json: String): JsonArray? = when (val root = runCatching { JSON.parseToJsonElement(json) }.getOrNull()) {
        is JsonObject -> root["terms"] as? JsonArray
        is JsonArray -> root
        else -> null
    }

    private fun toTerm(item: JsonElement): BookTerm? {
        val o = item as? JsonObject ?: return null
        val text = o.string("text")?.takeIf(::isTermText) ?: return null
        val kindName = o.string("kind")
        val kind = TermKind.entries.firstOrNull { it.name.equals(kindName, ignoreCase = true) } ?: TermKind.TERM
        return BookTerm(text, kind, TermSource.AI, pinyin = o.string("pinyin"), gloss = o.string("gloss"))
    }

    /** The trimmed string value of [key], or null when it is missing, not a string, or blank. */
    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }

    private fun isTermText(text: String): Boolean {
        val codePoints = text.codePoints().toArray()
        fun isHan(cp: Int) = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN
        val han = codePoints.count(::isHan)
        return han >= 2 && isHan(codePoints.first()) && isHan(codePoints.last()) &&
            han + codePoints.count { it in NAME_DOTS } == codePoints.size
    }
}
