package dev.flecart.reading.text

import dev.flecart.reading.epub.EpubParser
import dev.flecart.reading.model.Lexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Developer check against a real novel and the full dictionary, neither of which is in the repository.
 * Skipped unless the EPUB ($SHUDENG_SAMPLE_EPUB, default `out/shanzhu.epub` in the checkout), the built
 * `cedict.db` and the `sqlite3` command are all available. Prints every mined term for a precision review.
 */
class NameMinerBookTest {
    @Test fun minesTheMainCharactersOfARealNovel() {
        val epub = File(System.getenv("SHUDENG_SAMPLE_EPUB") ?: "$ROOT/out/shanzhu.epub")
        assumeTrue("no sample EPUB at $epub", epub.isFile)
        val dictionary = fullDictionary()
        assumeTrue("needs $ROOT/$CEDICT and the sqlite3 command", dictionary != null)

        val book = EpubParser.parse(epub)
        val chapters = book.chapters.map { it.paragraphs.joinToString("\n") }
        val started = System.nanoTime()
        val terms = NameMiner.mine(chapters, dictionary!!)
        val millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        println("Mined ${terms.size} terms from ${chapters.size} chapters (${chapters.sumOf { it.length }} chars) in $millis ms:")
        terms.forEach { println("  ${it.text}\t${it.kind}") }

        val texts = terms.map { it.text }
        for (name in listOf("湛云葳", "越之恒", "裴玉京")) assertTrue("$name in $texts", name in texts)

        // With the mined terms, the names are single tokens wherever they occur.
        val segmenter = Segmenter(BookLexicon(dictionary, terms))
        val tokens = chapters.flatMap { segmenter.segment(it) }.map { it.text }.toSet()
        assertTrue("越之恒" in tokens)
        assertEquals(emptyList<String>(), listOf("越之", "之恒", "湛云").filter { it in tokens })
    }

    /** Every simplified and traditional headword of cedict.db with its best rank, via the sqlite3 CLI. */
    private fun fullDictionary(): Lexicon? {
        val db = File("$ROOT/$CEDICT")
        if (!db.isFile) return null
        val query = "SELECT w, MIN(r) FROM (SELECT simplified AS w, freq_rank AS r FROM entries " +
            "UNION ALL SELECT traditional, freq_rank FROM entries) GROUP BY w"
        val process = try {
            ProcessBuilder("sqlite3", "-separator", "\t", db.path, query).start()
        } catch (e: java.io.IOException) {
            return null
        }
        val ranks = HashMap<String, Int?>()
        process.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
            val tab = line.indexOf('\t')
            if (tab > 0) ranks[line.substring(0, tab)] = line.substring(tab + 1).toIntOrNull()
        }
        return if (process.waitFor() == 0 && ranks.isNotEmpty()) MapLexicon(ranks) else null
    }

    private companion object {
        /** Gradle runs unit tests in the module directory, core/text. */
        const val ROOT = "../.."
        const val CEDICT = "data/src/main/assets/cedict.db"
    }
}
