package dev.flecart.reading.feature.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * Reader defaults chosen in Settings, stored in the local SharedPreferences file "reader_prefs".
 * Other features (e.g. the reader) can adopt these via [read]; Settings writes them via [write].
 */
object ReaderPrefs {
    const val FILE = "reader_prefs"
    const val KEY_FONT_SP = "font_sp"
    const val KEY_PINYIN_UNKNOWN = "pinyin_unknown"
    const val DEFAULT_FONT_SP = 20
    const val DEFAULT_PINYIN_UNKNOWN = false
    const val MIN_FONT_SP = 14
    const val MAX_FONT_SP = 32

    data class Values(val fontSp: Int = DEFAULT_FONT_SP, val pinyinUnknown: Boolean = DEFAULT_PINYIN_UNKNOWN)

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun read(context: Context): Values {
        val p = prefs(context)
        return Values(
            fontSp = p.getInt(KEY_FONT_SP, DEFAULT_FONT_SP).coerceIn(MIN_FONT_SP, MAX_FONT_SP),
            pinyinUnknown = p.getBoolean(KEY_PINYIN_UNKNOWN, DEFAULT_PINYIN_UNKNOWN),
        )
    }

    fun write(context: Context, values: Values) {
        prefs(context).edit()
            .putInt(KEY_FONT_SP, values.fontSp.coerceIn(MIN_FONT_SP, MAX_FONT_SP))
            .putBoolean(KEY_PINYIN_UNKNOWN, values.pinyinUnknown)
            .apply()
    }

    fun fontSp(context: Context): Int = read(context).fontSp
    fun setFontSp(context: Context, sp: Int) = write(context, read(context).copy(fontSp = sp))
    fun pinyinUnknown(context: Context): Boolean = read(context).pinyinUnknown
    fun setPinyinUnknown(context: Context, on: Boolean) = write(context, read(context).copy(pinyinUnknown = on))
}
