package dev.flecart.reading.data.repo

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.Lexicon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException

/** In-memory lexicon: headword (simplified and traditional) -> best (minimum) frequency rank. */
class MapLexicon(private val ranks: Map<String, Int?>) : Lexicon {
    override val maxWordLength: Int = ranks.keys.maxOfOrNull { it.length } ?: 0
    override fun contains(word: String): Boolean = ranks.containsKey(word)
    override fun frequencyRank(word: String): Int? = ranks[word]
    val size: Int get() = ranks.size
}

/**
 * Reads the bundled CC-CEDICT SQLite asset (schema: tools/DICT_SCHEMA.md).
 * [openDatabase] supplies the (read-only) database; see [fromAsset] for the production path.
 */
class DictionaryRepositoryImpl(private val openDatabase: () -> SQLiteDatabase) : DictionaryRepository {

    private val mutex = Mutex()
    private var db: SQLiteDatabase? = null
    @Volatile private var lexicon: MapLexicon? = null

    private suspend fun database(): SQLiteDatabase = db ?: mutex.withLock {
        db ?: withContext(Dispatchers.IO) { openDatabase() }.also { db = it }
    }

    override suspend fun lexicon(): Lexicon {
        lexicon?.let { return it }
        val database = database()
        return mutex.withLock {
            lexicon ?: withContext(Dispatchers.IO) { loadLexicon(database) }.also { lexicon = it }
        }
    }

    override suspend fun lookup(word: String): List<DictEntry> {
        if (word.isEmpty()) return emptyList()
        val database = database()
        return withContext(Dispatchers.IO) {
            database.rawQuery(
                "SELECT $COLUMNS FROM entries WHERE simplified = ? OR traditional = ? ORDER BY $ORDER",
                arrayOf(word, word),
            ).use { c -> buildList { while (c.moveToNext()) add(c.toEntry()) } }
        }
    }

    override suspend fun lookupMany(words: Collection<String>): Map<String, List<DictEntry>> {
        val wanted = words.filter { it.isNotEmpty() }.distinct()
        if (wanted.isEmpty()) return emptyMap()
        val database = database()
        return withContext(Dispatchers.IO) {
            val result = LinkedHashMap<String, MutableList<DictEntry>>()
            // Each word is bound twice (simplified IN + traditional IN): MAX_PARAMS / 2 words per query.
            for (chunk in wanted.chunked(MAX_PARAMS / 2)) {
                val set = chunk.toHashSet()
                val marks = chunk.joinToString(",") { "?" }
                database.rawQuery(
                    "SELECT $COLUMNS FROM entries WHERE simplified IN ($marks) OR traditional IN ($marks) ORDER BY $ORDER",
                    (chunk + chunk).toTypedArray(),
                ).use { c ->
                    while (c.moveToNext()) {
                        val e = c.toEntry()
                        if (e.simplified in set) result.getOrPut(e.simplified) { mutableListOf() }.add(e)
                        if (e.traditional != e.simplified && e.traditional in set) result.getOrPut(e.traditional) { mutableListOf() }.add(e)
                    }
                }
            }
            result
        }
    }

    override suspend fun sampleByHsk(level: Int, count: Int, seed: Long): List<DictEntry> {
        if (count <= 0) return emptyList()
        val database = database()
        return withContext(Dispatchers.IO) {
            // Best entry per simplified headword at this level (lookup order), in a stable headword order.
            val best = LinkedHashMap<String, DictEntry>()
            database.rawQuery(
                "SELECT $COLUMNS FROM entries WHERE hsk_level = ? ORDER BY simplified, $ORDER",
                arrayOf(level.toString()),
            ).use { c -> while (c.moveToNext()) { val e = c.toEntry(); best.putIfAbsent(e.simplified, e) } }
            val random = java.util.Random(seed)
            val (common, rare) = best.values.partition { it.frequencyRank != null }
            // Prefer headwords with a frequency rank; fall back to the rest only if there are too few.
            (common.shuffled(random) + rare.shuffled(random)).take(count)
        }
    }

    /** Distinct simplified headwords with 1 <= hsk_level <= [maxLevel] (placement: "mark these known"). */
    internal suspend fun headwordsUpToHsk(maxLevel: Int): List<String> {
        if (maxLevel < 1) return emptyList()
        val database = database()
        return withContext(Dispatchers.IO) {
            database.rawQuery(
                "SELECT DISTINCT simplified FROM entries WHERE hsk_level IS NOT NULL AND hsk_level >= 1 AND hsk_level <= ?",
                arrayOf(maxLevel.toString()),
            ).use { c -> buildList { while (c.moveToNext()) c.getString(0)?.takeIf { it.isNotEmpty() }?.let { add(it) } } }
        }
    }

    companion object {
        const val ASSET_NAME = "cedict.db"
        private const val DEF_SEPARATOR = '\u001f'
        /** SQLite's historical bound-parameter limit is 999; stay well below it. */
        internal const val MAX_PARAMS = 500
        private const val COLUMNS = "traditional, simplified, pinyin_marked, pinyin_numbered, definitions, hsk_level, freq_rank"
        /** Most frequent reading first, unranked last, then file order. */
        // Proper-noun readings (capitalised CEDICT pinyin, e.g. "Yu2" surname) sort after common readings of the same headword.
        private const val ORDER = "freq_rank IS NULL, freq_rank, (substr(pinyin_numbered, 1, 1) BETWEEN 'A' AND 'Z'), id"

        private fun android.database.Cursor.toEntry() = DictEntry(
            traditional = getString(0),
            simplified = getString(1),
            pinyin = getString(2),
            pinyinNumbered = getString(3),
            definitions = getString(4).split(DEF_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() },
            hskLevel = if (isNull(5)) null else getInt(5),
            frequencyRank = if (isNull(6)) null else getInt(6),
        )
        private const val PREFS = "dictionary"
        private const val KEY_APP_UPDATE = "installed_for_app_update_time"

        internal fun loadLexicon(db: SQLiteDatabase): MapLexicon {
            val map = HashMap<String, Int?>(256 * 1024)
            fun put(word: String, rank: Int?) {
                if (word.isEmpty()) return
                if (!map.containsKey(word)) { map[word] = rank; return }
                val old = map[word]
                if (rank != null && (old == null || rank < old)) map[word] = rank
            }
            db.rawQuery("SELECT simplified, traditional, freq_rank FROM entries", null).use { c ->
                while (c.moveToNext()) {
                    val rank = if (c.isNull(2)) null else c.getInt(2)
                    put(c.getString(0), rank)
                    put(c.getString(1), rank)
                }
            }
            return MapLexicon(map)
        }

        internal fun readBuiltAt(file: File): String? =
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT value FROM meta WHERE key = 'built_at'", null).use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }

        /**
         * Production instance: on first use copies the asset to getDatabasePath(cedict.db) and opens it read-only.
         * After an app update the asset is re-extracted to a temp file and swapped in only if its meta 'built_at'
         * differs from the installed copy.
         */
        fun fromAsset(context: Context, assetName: String = ASSET_NAME): DictionaryRepositoryImpl {
            val app = context.applicationContext
            return DictionaryRepositoryImpl {
                val dbFile = app.getDatabasePath(assetName)
                installAsset(app, assetName, dbFile)
                SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
            }
        }

        internal fun installAsset(context: Context, assetName: String, dbFile: File) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val appUpdate = runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            }.getOrDefault(0L)
            if (dbFile.exists() && prefs.getLong(KEY_APP_UPDATE, -1L) == appUpdate) return

            dbFile.parentFile?.mkdirs()
            val tmp = File(dbFile.parentFile, "$assetName.tmp")
            try {
                context.assets.open(assetName).use { src -> tmp.outputStream().use { src.copyTo(it) } }
            } catch (e: FileNotFoundException) {
                tmp.delete()
                throw IllegalStateException("cedict.db missing: run tools/build_dict.py", e)
            }
            val newBuiltAt = readBuiltAt(tmp)
            val oldBuiltAt = if (dbFile.exists()) runCatching { readBuiltAt(dbFile) }.getOrNull() else null
            if (!dbFile.exists() || oldBuiltAt == null || oldBuiltAt != newBuiltAt) {
                dbFile.delete()
                File(dbFile.path + "-journal").delete()
                if (!tmp.renameTo(dbFile)) { tmp.copyTo(dbFile, overwrite = true); tmp.delete() }
            } else {
                tmp.delete()
            }
            prefs.edit().putLong(KEY_APP_UPDATE, appUpdate).apply()
        }
    }

}
