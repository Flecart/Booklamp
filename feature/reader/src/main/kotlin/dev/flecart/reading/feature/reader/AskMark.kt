package dev.flecart.reading.feature.reader

import android.content.Context

/**
 * The sentence last long-pressed (sent to the AI) in a book: chars [start, end) of [paragraph] in [chapter].
 * The reader draws a slim bar beside it, so the place of the latest analysis is easy to find again.
 */
internal data class AskMark(val chapter: Int, val paragraph: Int, val start: Int, val end: Int) {
    companion object {
        private const val PREFS = "reader_marks"

        fun read(context: Context, bookId: Long): AskMark? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(bookId.toString(), null)
                ?.split(',')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 }
                ?.let { (c, p, s, e) -> AskMark(c, p, s, e) }

        fun write(context: Context, bookId: Long, mark: AskMark) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(bookId.toString(), "${mark.chapter},${mark.paragraph},${mark.start},${mark.end}").apply()
        }
    }
}
