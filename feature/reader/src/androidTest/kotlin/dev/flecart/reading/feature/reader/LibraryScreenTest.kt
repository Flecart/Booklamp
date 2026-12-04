package dev.flecart.reading.feature.reader

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.model.ParsedChapter
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import dev.flecart.reading.ui.testing.FakeAppGraph
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryScreenTest {
    @get:Rule val rule = createComposeRule()

    private fun setContent(fake: FakeAppGraph, onOpen: (Long) -> Unit = {}) {
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides fake) { LibraryScreen(onOpenBook = onOpen) }
            }
        }
    }

    @Test fun showsSeededBookAndOpensIt() {
        val fake = FakeAppGraph()
        val id = fake.seedBook("长安的荔枝", listOf(
            ParsedChapter(0, "第1章", listOf("她坐在酒楼大堂。")),
            ParsedChapter(1, "第2章", listOf("我们今天没想到。")),
        ))
        var opened: Long? = null
        setContent(fake) { opened = it }
        rule.onNodeWithText("长安的荔枝").assertExists()
        rule.onNodeWithText("第1章 / 2").assertExists()
        rule.onNodeWithTag(LibraryTags.book(id)).performClick()
        rule.runOnIdle { assertEquals(id, opened) }
    }

    @Test fun emptyStateShowsTagline() {
        setContent(FakeAppGraph())
        rule.onNodeWithTag(LibraryTags.EMPTY).assertExists()
        rule.onNodeWithText("Light up the words you don't know yet.").assertExists()
        rule.onNodeWithText("tools/jjwxc2epub", substring = true).assertExists()
        rule.onNodeWithTag(LibraryTags.IMPORT).assertExists()
    }

    @Test fun longPressDeletesAfterConfirm() {
        val fake = FakeAppGraph()
        val id = fake.seedBook("要删的书", listOf(ParsedChapter(0, "第1章", listOf("她坐在酒楼大堂。"))))
        setContent(fake)
        rule.onNodeWithTag(LibraryTags.book(id)).performTouchInput { longClick() }
        rule.onNodeWithTag(LibraryTags.DELETE_CONFIRM).performClick()
        rule.waitUntil(5_000) { fake.books.value.isEmpty() }
        rule.onNodeWithTag(LibraryTags.EMPTY).assertExists()
        assertTrue(fake.books.value.none { it.id == id })
    }

    /** Leaving the Library mid-import (rotation, opening a book) must not lose the import or its message. */
    @Test fun importSurvivesLeavingTheScreen() {
        val fake = FakeAppGraph()
        var shown by mutableStateOf(true)
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides fake) { if (shown) LibraryScreen(onOpenBook = {}) }
            }
        }
        val opened = CountDownLatch(1)
        val release = CountDownLatch(1)
        val job = EpubImports.start(fake.library, displayName = { "后来的书.epub" }, open = {
            opened.countDown()
            release.await(10, TimeUnit.SECONDS)
            ByteArrayInputStream(ByteArray(0))
        })
        assertNotNull(job)
        assertTrue(opened.await(5, TimeUnit.SECONDS))
        rule.onNodeWithTag(LibraryTags.PROGRESS).assertExists()

        rule.runOnIdle { shown = false } // the Library composition (and its scope) goes away
        rule.waitForIdle()
        release.countDown()
        rule.waitUntil(5_000) { fake.books.value.any { it.title == "后来的书" } }

        rule.runOnIdle { shown = true } // e.g. the recreated Activity
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Imported", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("后来的书").assertExists()
        rule.onNodeWithTag(LibraryTags.PROGRESS).assertDoesNotExist()
        // Do not leak the pending result into other tests in this process.
        (EpubImports.status.value as? ImportStatus.Finished)?.let(EpubImports::acknowledge)
    }
}
