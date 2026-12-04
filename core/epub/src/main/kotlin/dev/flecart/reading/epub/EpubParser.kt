package dev.flecart.reading.epub

import dev.flecart.reading.model.ParsedBook
import java.io.File
import java.io.IOException
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * CONTRACT (frozen): parse an EPUB 2/3 file into plain-text chapters.
 * - Zero third-party deps: java.util.zip + javax.xml (DOM) for container.xml/OPF/nav; a lenient
 *   tag-stripper for chapter (X)HTML (must survive HTML entities like &nbsp; and sloppy markup).
 * - Chapters follow the OPF spine order; title from nav.xhtml / toc.ncx, else first <h1>/<h2>/<title>, else "Chapter N".
 * - Skip spine items with no text (cover pages). Paragraphs: one per <p>/<div>/<br> block, trimmed, CJK
 *   full-width indentation (U+3000) stripped, empty ones dropped.
 * - Throws [EpubException] for unreadable/invalid files (no container.xml, no OPF, ...).
 */
object EpubParser {
    fun parse(file: File): ParsedBook {
        val zip = try {
            ZipFile(file)
        } catch (e: ZipException) {
            throw EpubException("Not a valid EPUB (zip) file: ${file.name}", e)
        } catch (e: IOException) {
            throw EpubException("Cannot read EPUB file: ${file.name}", e)
        }
        return try {
            zip.use { EpubReader(it, file.nameWithoutExtension).read() }
        } catch (e: EpubException) {
            throw e
        } catch (e: Exception) {
            throw EpubException("Invalid EPUB ${file.name}: ${e.message}", e)
        } catch (e: OutOfMemoryError) {
            throw EpubException("EPUB too large to parse: ${file.name}", e)
        }
    }
}

class EpubException(message: String, cause: Throwable? = null) : Exception(message, cause)
