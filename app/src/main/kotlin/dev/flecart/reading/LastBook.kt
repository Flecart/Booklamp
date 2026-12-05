package dev.flecart.reading

import android.content.Context

/**
 * The book left open when the app was closed, so the next launch goes straight back to it (the reader itself
 * restores the chapter and paragraph). Leaving the reader with Back clears it: then the app starts on the shelf.
 */
object LastBook {
    private fun prefs(context: Context) = context.getSharedPreferences("nav_prefs", Context.MODE_PRIVATE)

    fun get(context: Context): Long? = prefs(context).getLong(KEY, -1L).takeIf { it >= 0 }
    fun set(context: Context, bookId: Long) = prefs(context).edit().putLong(KEY, bookId).apply()
    fun clear(context: Context) = prefs(context).edit().remove(KEY).apply()

    private const val KEY = "open_book"
}
