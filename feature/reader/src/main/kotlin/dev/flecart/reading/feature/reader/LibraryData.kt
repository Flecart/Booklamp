package dev.flecart.reading.feature.reader

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.MergeResult
import dev.flecart.reading.data.repo.SyncSettings
import dev.flecart.reading.data.repo.SyncState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object DataTags {
    const val MENU = "library_menu"
    const val EXPORT = "library_export"
    const val IMPORT = "library_import_data"
    const val CSV = "library_csv"
    const val SYNC = "library_sync"
    const val INCLUDE_BOOKS = "export_include_books"
    const val EXPORT_GO = "export_go"
    const val BACKUP_FIRST = "import_backup_first"
    const val MERGE_GO = "import_merge_go"
    const val SYNC_FOLDER = "sync_folder"
    const val SYNC_AUTO = "sync_auto"
    const val SYNC_BOOKS = "sync_books"
    const val SYNC_NOW = "sync_now"
    const val SYNC_STATUS = "sync_status"
    const val JOB_PROGRESS = "library_data_progress"
}

/** Test seam: when provided, the menu skips the system pickers and uses these directly. */
internal class DataStreams(
    val openExport: (fileName: String) -> OutputStream,
    val openImport: () -> InputStream,
    val pickFolder: () -> String?,
)

internal val LocalDataStreams = staticCompositionLocalOf<DataStreams?> { null }

internal sealed interface DataJob {
    data class Running(val label: String) : DataJob
    /** A finished job whose message the Library has not shown yet. */
    data class Done(val message: String) : DataJob
}

/** Export/import jobs outlive the Library composition (rotation, opening a book), like [EpubImports]. */
internal object DataJobs {
    private val _status = MutableStateFlow<DataJob?>(null)
    val status: StateFlow<DataJob?> = _status.asStateFlow()

    fun start(graph: AppGraph, label: String, work: suspend () -> String): Boolean {
        while (true) {
            val current = _status.value
            if (current is DataJob.Running) return false
            if (_status.compareAndSet(current, DataJob.Running(label))) break
        }
        graph.appScope.launch {
            val message = try {
                withContext(Dispatchers.IO + NonCancellable) { work() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                e.message ?: "文件无法读取"
            } catch (e: Exception) {
                "失败：${e.message ?: e.javaClass.simpleName}"
            }
            _status.value = DataJob.Done(message)
        }
        return true
    }

    /** Tests: forget a finished job left over from an earlier test. */
    internal fun resetForTest() { _status.value = null }

    fun acknowledge(shown: DataJob.Done) {
        _status.compareAndSet(shown, null)
    }
}

/** Short Chinese summary of a merge, e.g. "已合并：新卡片 4 · 复习记录 12". */
internal fun MergeResult.describe(): String {
    if (!changed) return "没有新内容"
    val parts = listOfNotNull(
        cardsAdded.takeIf { it > 0 }?.let { "新卡片 $it" },
        cardsUpdated.takeIf { it > 0 }?.let { "更新卡片 $it" },
        reviews.takeIf { it > 0 }?.let { "复习记录 $it" },
        words.takeIf { it > 0 }?.let { "词 $it" },
        books.takeIf { it > 0 }?.let { "书 $it" },
        positions.takeIf { it > 0 }?.let { "阅读位置 $it" },
    )
    return "已合并：" + parts.joinToString(" · ")
}

private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

/** The ⋮ menu on the Library: export, merge-import, vocabulary CSV and folder sync. */
@Composable
internal fun LibraryDataMenu(graph: AppGraph) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val seam = LocalDataStreams.current
    val busy = DataJobs.status.collectAsState().value is DataJob.Running
    var menu by remember { mutableStateOf(false) }
    var exportDialog by remember { mutableStateOf(false) }
    var includeBooks by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<(() -> InputStream)?>(null) }
    var syncDialog by remember { mutableStateOf(false) }
    val resolver = context.applicationContext.contentResolver

    fun openOut(uri: Uri): () -> OutputStream = { resolver.openOutputStream(uri, "wt") ?: throw IOException("无法打开文件") }

    fun export(open: () -> OutputStream, books: Boolean) {
        DataJobs.start(graph, "正在导出…") {
            open().use { graph.exchange.export(it, books) }
            "已导出 ✓"
        }
    }
    fun csv(open: () -> OutputStream) {
        DataJobs.start(graph, "正在导出词汇表…") {
            open().use { graph.exchange.exportVocabularyCsv(it) }
            "词汇表已导出 ✓"
        }
    }
    fun merge(open: () -> InputStream, backupFirst: Boolean) {
        DataJobs.start(graph, "正在合并…") {
            open().use { graph.exchange.merge(it, backupFirst) }.describe()
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) export(openOut(uri), includeBooks)
    }
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) csv(openOut(uri))
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingImport = { resolver.openInputStream(uri) ?: throw IOException("无法打开文件") }
    }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch { graph.sync.setFolder(uri.toString()) }   // failures show in the dialog
    }

    Box {
        IconButton(onClick = { menu = true }, modifier = Modifier.testTag(DataTags.MENU)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "更多")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("导出学习数据…") }, enabled = !busy, modifier = Modifier.testTag(DataTags.EXPORT),
                onClick = { menu = false; exportDialog = true })
            DropdownMenuItem(text = { Text("导入（合并）…") }, enabled = !busy, modifier = Modifier.testTag(DataTags.IMPORT),
                onClick = {
                    menu = false
                    if (seam != null) pendingImport = seam.openImport
                    else importLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                })
            DropdownMenuItem(text = { Text("导出词汇表 (CSV)") }, enabled = !busy, modifier = Modifier.testTag(DataTags.CSV),
                onClick = {
                    menu = false
                    val name = "shudeng-vocab-${today()}.csv"
                    if (seam != null) csv { seam.openExport(name) } else csvLauncher.launch(name)
                })
            DropdownMenuItem(text = { Text("同步…") }, modifier = Modifier.testTag(DataTags.SYNC),
                onClick = { menu = false; syncDialog = true })
        }
    }

    if (exportDialog) {
        AlertDialog(
            onDismissRequest = { exportDialog = false },
            title = { Text("导出学习数据") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("词汇、卡片和复习时间、复习记录、阅读位置。可以在另一台设备上用「导入（合并）」合并进去。")
                    CheckRow("包括书籍（EPUB 文件，可能较大）", includeBooks, DataTags.INCLUDE_BOOKS) { includeBooks = it }
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.testTag(DataTags.EXPORT_GO), onClick = {
                    exportDialog = false
                    val name = "shudeng-export-${today()}.zip"
                    if (seam != null) export({ seam.openExport(name) }, includeBooks) else exportLauncher.launch(name)
                }) { Text("导出") }
            },
            dismissButton = { TextButton(onClick = { exportDialog = false }) { Text("取消") } },
        )
    }

    pendingImport?.let { open ->
        var backupFirst by remember(open) { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("合并到本机") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("新的卡片、复习记录和书会加进来；同一张卡片保留最近复习的版本，词的状态保留最近的修改。不会删除任何内容。")
                    CheckRow("合并前先备份本机数据（推荐）", backupFirst, DataTags.BACKUP_FIRST) { backupFirst = it }
                    if (!backupFirst) Text("不备份的话，合并后无法撤销。", color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.testTag(DataTags.MERGE_GO), onClick = {
                    pendingImport = null
                    merge(open, backupFirst)
                }) { Text("合并") }
            },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text("取消") } },
        )
    }

    if (syncDialog) {
        val settings by remember(graph) { graph.sync.settings() }.collectAsState(initial = SyncSettings())
        val state by remember(graph) { graph.sync.state() }.collectAsState(initial = SyncState())
        SyncDialog(
            settings, state,
            onPickFolder = {
                if (seam != null) scope.launch { graph.sync.setFolder(seam.pickFolder()) } else folderLauncher.launch(null)
            },
            onAuto = { scope.launch { graph.sync.setAuto(it) } },
            onBooks = { scope.launch { graph.sync.setIncludeBooks(it) } },
            onSyncNow = { graph.appScope.launch { graph.sync.syncNow() } },
            onDismiss = { syncDialog = false },
        )
    }
}

@Composable
private fun SyncDialog(
    settings: SyncSettings,
    state: SyncState,
    onPickFolder: () -> Unit,
    onAuto: (Boolean) -> Unit,
    onBooks: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("同步") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("选一个文件夹，再用 DriveSync 之类的应用把它同步到 Google Drive。每台设备在里面写自己的文件，并合并其他设备的文件。",
                    style = MaterialTheme.typography.bodyMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(settings.folderName?.let { "文件夹：$it" } ?: if (settings.folderUri != null) "文件夹已选择" else "还没有选择文件夹",
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = onPickFolder, modifier = Modifier.testTag(DataTags.SYNC_FOLDER)) {
                        Text(if (settings.folderUri == null) "选择" else "更换")
                    }
                }
                SwitchRow("自动同步", "打开和离开应用时", settings.auto, DataTags.SYNC_AUTO, onAuto)
                SwitchRow("同步书籍", "每本书只复制一次；在本机删除的书不会再回来", settings.includeBooks, DataTags.SYNC_BOOKS, onBooks)
                Column(Modifier.testTag(DataTags.SYNC_STATUS)) {
                    when {
                        state.running -> {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("正在同步…", style = MaterialTheme.typography.bodySmall)
                        }
                        state.error != null -> Text(state.error!!, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                        state.lastSyncMillis != null -> Text(
                            "上次同步：" + SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(state.lastSyncMillis!!)) +
                                (state.lastResult?.let { " · " + it.describe() } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSyncNow, enabled = settings.folderUri != null && !state.running,
                modifier = Modifier.testTag(DataTags.SYNC_NOW)) { Text("立即同步") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun CheckRow(label: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun SwitchRow(label: String, detail: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Progress bar while a data job runs (shown under the Library's top bar). */
@Composable
internal fun DataJobProgress() {
    val status by DataJobs.status.collectAsState()
    (status as? DataJob.Running)?.let {
        Column(Modifier.fillMaxWidth().testTag(DataTags.JOB_PROGRESS)) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(it.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
    }
}
