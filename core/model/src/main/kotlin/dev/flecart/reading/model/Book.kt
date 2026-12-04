package dev.flecart.reading.model

/** A book as parsed from an EPUB. Pure data, no Android types. */
data class ParsedBook(
    val title: String,
    val author: String?,
    val language: String?,        // e.g. "zh-CN"
    val description: String?,
    val coverImage: ByteArray?,   // raw bytes of the cover image, if any
    val chapters: List<ParsedChapter>,
)

data class ParsedChapter(
    val index: Int,               // 0-based position in reading order (spine order)
    val title: String,
    val paragraphs: List<String>, // plain text, one entry per paragraph, trimmed, no empty entries
)
