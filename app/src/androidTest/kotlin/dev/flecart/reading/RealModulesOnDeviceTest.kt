package dev.flecart.reading

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.ai.TutorProtocol
import dev.flecart.reading.data.DataModule
import dev.flecart.reading.text.Segmenter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Integration: the real core modules running inside the APK on Android (not the desktop JVM). */
@RunWith(AndroidJUnit4::class)
class RealModulesOnDeviceTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context
    private val graph by lazy { DataModule.create(target) }

    @Test
    fun realDictionaryLoadsAndSegments() = runBlocking {
        val t0 = System.nanoTime()
        val lexicon = graph.dictionary.lexicon()
        val ms = (System.nanoTime() - t0) / 1_000_000
        android.util.Log.i("RealModules", "lexicon load ${ms}ms, maxWordLength=${lexicon.maxWordLength}")
        assertTrue(lexicon.contains("没想到"))
        val text = "林小雨也没想到自己直到离开前，反复惦念的，竟然是那一家书店。她坐在酒楼大堂，目送朋友离开北京。"
        val tokens = Segmenter(lexicon).segment(text)
        assertEquals(text, tokens.joinToString("") { it.text })
        val words = tokens.filter { it.isWord }.map { it.text }
        assertTrue(words.toString(), words.containsAll(listOf("没想到", "自己", "酒楼")))
        val entries = graph.dictionary.lookup("自己")
        assertTrue(entries.isNotEmpty() && entries.first().pinyin.isNotBlank())
        assertTrue("lexicon load too slow: ${ms}ms", ms < 15_000)
    }

    @Test
    fun realEpubImportsOnDevice() = runBlocking {
        val names = testCtx.assets.list("")?.toList().orEmpty()
        assumeTrue("out/shanzhu.epub (the maintainer's private sample book) is absent", "shanzhu.epub" in names)
        val id = testCtx.assets.open("shanzhu.epub").use { graph.library.importEpub(it, "shanzhu.epub") }
        val chapters = graph.library.chapters(id)
        assertTrue("chapters=${chapters.size}", chapters.size >= 18)
        val first = chapters.first { it.title.contains("第1章") || it.title.contains("1") }
        val ch = graph.library.chapter(id, first.index)
        assertTrue(ch.paragraphs.joinToString("").contains("湛云葳"))
        graph.library.deleteBook(id)
    }

    @Test
    fun promptTemplatesLoadFromApk() {
        val s1 = TutorProtocol.chapterTalkSystem("4", "第1章", "她坐在酒楼大堂。", "竟然, 目送", "{}")
        val s2 = TutorProtocol.useItSystem("4", "恐怕", "kǒng pà", "I'm afraid")
        val s3 = TutorProtocol.explainSentenceSystem("她坐在酒楼大堂。", "")
        listOf(s1, s2, s3).forEach { assertTrue(it.length > 200 && !it.contains("{{")) }
    }
}
