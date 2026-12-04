package dev.flecart.reading.data

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.repo.DictionaryRepositoryImpl
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DictionaryRepositoryTest {
    private lateinit var file: File

    @Before fun setUp() {
        file = File(context.cacheDir, "tiny-cedict-${System.nanoTime()}.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL(
                """CREATE TABLE entries(id INTEGER PRIMARY KEY, traditional TEXT NOT NULL, simplified TEXT NOT NULL,
                   pinyin_numbered TEXT NOT NULL, pinyin_marked TEXT NOT NULL, definitions TEXT NOT NULL,
                   hsk_level INTEGER, freq_rank INTEGER)"""
            )
            db.execSQL("CREATE INDEX idx_entries_simplified ON entries(simplified)")
            db.execSQL("CREATE INDEX idx_entries_traditional ON entries(traditional)")
            db.execSQL("INSERT INTO meta VALUES ('built_at', '2026-12-01T00:00:00Z')")
            fun row(id: Int, trad: String, simp: String, num: String, marked: String, defs: List<String>, hsk: Int?, rank: Int?) =
                db.execSQL(
                    "INSERT INTO entries VALUES (?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id, trad, simp, num, marked, defs.joinToString("\u001f"), hsk, rank),
                )
            row(1, "還", "还", "huan2", "huán", listOf("to return"), 2, 900)
            row(2, "還", "还", "hai2", "hái", listOf("still", "yet"), 1, 50)
            row(3, "還", "还", "huan2", "Huán", listOf("surname Huan"), null, null)
            row(4, "我們", "我们", "wo3 men5", "wǒ men", listOf("we; us"), 1, 20)
            row(5, "一路順風", "一路顺风", "yi1 lu4 shun4 feng1", "yī lù shùn fēng", listOf("bon voyage"), 7, null)
            row(6, "書", "书", "shu1", "shū", listOf("book"), 1, 300)
            row(7, "书", "书", "shu1", "shū", listOf("variant"), null, 100)
        }
    }

    @After fun tearDown() { file.delete() }

    private fun repo() = DictionaryRepositoryImpl { SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY) }

    @Test fun lookupOrderedByFrequencyNullsLast() = runTest {
        val r = repo()
        val entries = r.lookup("还")
        assertEquals(listOf("hái", "huán", "Huán"), entries.map { it.pinyin })
        assertEquals(listOf("still", "yet"), entries[0].definitions)
        assertEquals("hai2", entries[0].pinyinNumbered)
        assertEquals(1, entries[0].hskLevel); assertEquals(50, entries[0].frequencyRank)
        assertNull(entries[2].hskLevel); assertNull(entries[2].frequencyRank)
    }

    @Test fun lookupMatchesTraditional() = runTest {
        val r = repo()
        assertEquals(listOf("we; us"), r.lookup("我們").single().definitions)
        assertEquals("我们", r.lookup("我們").single().simplified)
        assertEquals(3, r.lookup("還").size)
        assertTrue(r.lookup("不存在").isEmpty())
        assertTrue(r.lookup("").isEmpty())
    }

    @Test fun lexiconHasSimplifiedAndTraditionalWithMinRank() = runTest {
        val lex = repo().lexicon()
        assertTrue(lex.contains("还")); assertTrue(lex.contains("還"))
        assertTrue(lex.contains("一路顺风")); assertTrue(lex.contains("一路順風"))
        assertFalse(lex.contains("路"))
        assertEquals(4, lex.maxWordLength)
        assertEquals(50, lex.frequencyRank("还"))
        assertEquals(50, lex.frequencyRank("還"))
        assertEquals(100, lex.frequencyRank("书"))   // min over the simplified rows (300, 100)
        assertEquals(300, lex.frequencyRank("書"))
        assertNull(lex.frequencyRank("一路顺风"))
        assertEquals(20, lex.frequencyRank("我们"))
    }

    @Test fun missingAssetThrowsClearError() {
        val target = File(context.cacheDir, "missing-${System.nanoTime()}.db")
        try {
            DictionaryRepositoryImpl.installAsset(context, "definitely-missing-cedict.db", target)
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals("cedict.db missing: run tools/build_dict.py", e.message)
        }
        assertFalse(target.exists())
    }
}
