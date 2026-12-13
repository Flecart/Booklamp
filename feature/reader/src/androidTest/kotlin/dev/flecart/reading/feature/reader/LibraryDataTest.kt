package dev.flecart.reading.feature.reader

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import dev.flecart.reading.ui.testing.FakeAppGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class LibraryDataTest {
    @get:Rule val rule = createComposeRule()

    private val fake = FakeAppGraph()
    private val written = mutableMapOf<String, ByteArrayOutputStream>()
    private var importBytes = "fake-exchange".toByteArray()
    private var folder: String? = "content://tree/Shudeng"

    @Before fun reset() = DataJobs.resetForTest()

    private fun show() {
        val streams = DataStreams(
            openExport = { name -> ByteArrayOutputStream().also { written[name] = it } },
            openImport = { ByteArrayInputStream(importBytes) },
            pickFolder = { folder },
        )
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalAppGraph provides fake, LocalDataStreams provides streams) {
                    LibraryScreen(onOpenBook = {})
                }
            }
        }
    }

    private fun open(item: String) {
        rule.onNodeWithTag(DataTags.MENU).performClick()
        rule.onNodeWithTag(item).performClick()
    }

    private fun waitForText(text: String) =
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun exportWithBooks() {
        show()
        open(DataTags.EXPORT)
        rule.onNodeWithText("包括书籍", substring = true).assertExists()
        rule.onNodeWithTag(DataTags.INCLUDE_BOOKS).performClick()
        rule.onNodeWithTag(DataTags.EXPORT_GO).performClick()
        waitForText("已导出")
        assertEquals(listOf(true), fake.exchangeExports)
        assertTrue(written.keys.single().matches(Regex("shudeng-export-\\d{8}\\.zip")))
    }

    @Test fun importMergesAfterABackupByDefault() {
        show()
        open(DataTags.IMPORT)
        rule.onNodeWithText("不会删除任何内容", substring = true).assertExists()
        rule.onNodeWithTag(DataTags.MERGE_GO).performClick()
        waitForText("已合并：新卡片 2 · 复习记录 5")
        assertEquals(listOf(true), fake.merges)
    }

    @Test fun importWithoutBackupWarnsFirst() {
        show()
        open(DataTags.IMPORT)
        rule.onNodeWithTag(DataTags.BACKUP_FIRST).performClick()
        rule.onNodeWithText("无法撤销", substring = true).assertExists()
        rule.onNodeWithTag(DataTags.MERGE_GO).performClick()
        rule.waitUntil(5_000) { fake.merges.isNotEmpty() }
        assertEquals(listOf(false), fake.merges)
    }

    @Test fun aFileThatIsNotAnExportIsReported() {
        importBytes = "junk".toByteArray()
        show()
        open(DataTags.IMPORT)
        rule.onNodeWithTag(DataTags.MERGE_GO).performClick()
        waitForText("这不是书灯的导出文件")
        assertTrue(fake.merges.isEmpty())
    }

    @Test fun vocabularyCsv() {
        show()
        open(DataTags.CSV)
        waitForText("词汇表已导出")
        assertEquals(1, fake.csvExports)
        assertTrue(written.keys.single().endsWith(".csv"))
    }

    @Test fun syncNeedsAFolderThenSyncs() {
        show()
        open(DataTags.SYNC)
        rule.onNodeWithText("还没有选择文件夹").assertExists()
        rule.onNodeWithTag(DataTags.SYNC_NOW).assertIsNotEnabled()
        rule.onNodeWithTag(DataTags.SYNC_FOLDER).performClick()
        waitForText("文件夹：Shudeng")
        rule.onNodeWithTag(DataTags.SYNC_BOOKS).performClick()
        rule.waitUntil(5_000) { fake.syncSettings.value.includeBooks }
        rule.onNodeWithTag(DataTags.SYNC_NOW).assertIsEnabled().performClick()
        waitForText("上次同步")
        assertEquals(1, fake.syncCalls)
    }
}
