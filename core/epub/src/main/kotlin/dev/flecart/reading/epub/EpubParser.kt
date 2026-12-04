package dev.flecart.reading.epub

import dev.flecart.reading.model.ParsedBook
import java.io.File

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
    fun parse(file: File): ParsedBook = TODO("Wave 1: :core:epub agent")
}

class EpubException(message: String, cause: Throwable? = null) : Exception(message, cause)
