package dev.flecart.reading.feature.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.flecart.reading.data.repo.AppGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap

internal object BackupText {
    const val TITLE = "Learning data · 学习数据"
    const val EXPLAINER = "Save your reading progress, words, cards and reviews to a file, or restore them on a new phone. " +
        "The API key is not included in backups – enter it again after restoring."
    const val EXPORT = "Export backup"
    const val RESTORE = "Restore backup"
    const val EXPORTING = "Exporting backup…"
    const val RESTORING = "Restoring backup…"
    const val EXPORTED = "Backup saved ✓"
    const val CONFIRM_TITLE = "Restore this backup?"
    const val CONFIRM_TEXT = "This replaces all reading progress, words and reviews on this phone. 书灯 restarts by itself when the restore is done."
    const val CONFIRM = "Replace"
    const val CANCEL = "Cancel"
    const val NOT_A_BACKUP = "This file isn't a Shudeng backup"
    const val RESTORE_FAILED = "Restore failed"
    const val EXPORT_FAILED = "Export failed"
    const val AUTO_BACKUPS = "恢复自动备份…"
    const val AUTO_TITLE = "自动备份"
    const val AUTO_EXPLAINER = "合并或同步前保存的完整备份（最近 3 个）。恢复会替换本机的全部数据。"
    const val REDO = "Redo vocabulary check 重新测试词汇"
    const val REDO_EXPLAINER = "Re-run the short placement check that marks the words you already know."
}

/** Default file name offered in the "save as" picker, e.g. shudeng-backup-20261204.zip. */
internal fun backupFileName(now: Date = Date()): String =
    "shudeng-backup-${SimpleDateFormat("yyyyMMdd", Locale.US).format(now)}.zip"

/**
 * Test seam: when provided, Export/Restore skip the system document pickers and use these streams directly.
 * Production leaves it null and goes through the Storage Access Framework.
 */
internal class BackupStreams(val openExport: () -> OutputStream, val openImport: () -> InputStream)

internal val LocalBackupStreams = staticCompositionLocalOf<BackupStreams?> { null }

/** Test seam: what happens after a successful restore. The default restarts this process. */
internal val LocalAppRestarter = staticCompositionLocalOf<(Context) -> Unit> { ::restartApp }

/** Relaunches the app's launch activity in a fresh task, then exits so the next start opens the restored database. */
internal fun restartApp(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
    if (intent != null) {
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
    Runtime.getRuntime().exit(0)
}

private fun errorText(prefix: String, e: Throwable) = "$prefix: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"

internal sealed interface RestorePhase {
    data object Idle : RestorePhase
    data object Running : RestorePhase
    data class Failed(val message: String) : RestorePhase
}

/**
 * Restore state and work live outside the composition, keyed by graph. A successful import closes the
 * database and swaps its files, so the restart must happen even if the activity is recreated (rotation,
 * dark-mode switch, fold) or the user leaves Settings while the restore is running.
 */
internal object RestoreTracker {
    private val phases = WeakHashMap<AppGraph, MutableStateFlow<RestorePhase>>()

    fun phase(graph: AppGraph): MutableStateFlow<RestorePhase> =
        synchronized(phases) { phases.getOrPut(graph) { MutableStateFlow(RestorePhase.Idle) } }

    /** Starts a restore in [AppGraph.appScope] unless one is already running. [appContext] must be the application context. */
    fun start(graph: AppGraph, open: () -> InputStream, appContext: Context, restarter: (Context) -> Unit) {
        val phase = phase(graph)
        while (true) {
            val current = phase.value
            if (current == RestorePhase.Running) return
            if (phase.compareAndSet(current, RestorePhase.Running)) break
        }
        graph.appScope.launch {
            try {
                withContext(Dispatchers.IO + NonCancellable) { open().use { graph.backup.import(it) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                phase.value = RestorePhase.Failed(errorText(BackupText.NOT_A_BACKUP, e))
                return@launch
            } catch (e: Exception) {
                phase.value = RestorePhase.Failed(errorText(BackupText.RESTORE_FAILED, e))
                return@launch
            }
            // The old database is closed and every repository still points at it: restart now,
            // whatever is on screen (Repositories.kt: "Caller must restart the app process afterwards").
            withContext(Dispatchers.Main + NonCancellable) { restarter(appContext) }
        }
    }

    /** Clears a shown restore error; a running restore is left alone. */
    fun clearError(graph: AppGraph) {
        val phase = phase(graph)
        val current = phase.value
        if (current is RestorePhase.Failed) phase.compareAndSet(current, RestorePhase.Idle)
    }
}

@Composable
internal fun LearningDataSection(graph: AppGraph, onRedoPlacement: () -> Unit, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val override = LocalBackupStreams.current
    val restarter = LocalAppRestarter.current

    val restorePhase = remember(graph) { RestoreTracker.phase(graph) }
    val restore by restorePhase.collectAsState()

    var exportBusy by remember { mutableStateOf(false) }
    var exportError by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<(() -> InputStream)?>(null) }
    var autoList by remember { mutableStateOf<List<java.io.File>?>(null) }

    val busy: String? = when {
        restore == RestorePhase.Running -> BackupText.RESTORING
        exportBusy -> BackupText.EXPORTING
        else -> null
    }
    val error: String? = exportError ?: (restore as? RestorePhase.Failed)?.message

    fun clearErrors() {
        exportError = null
        RestoreTracker.clearError(graph)
    }

    fun runExport(open: () -> OutputStream) {
        exportBusy = true; clearErrors()
        scope.launch {
            try {
                // NonCancellable: leaving the screen mid-write must not leave a truncated zip behind.
                withContext(Dispatchers.IO + NonCancellable) { open().use { graph.backup.export(it) } }
                exportBusy = false
                snackbar.showSnackbar(BackupText.EXPORTED)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                exportBusy = false
                exportError = errorText(BackupText.EXPORT_FAILED, e)
            }
        }
    }

    fun runImport(open: () -> InputStream) {
        clearErrors()
        RestoreTracker.start(graph, open, context.applicationContext, restarter)
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) runExport { context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Couldn't open the file") }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        // Application context: the import may outlive this activity.
        val resolver = context.applicationContext.contentResolver
        if (uri != null) pendingImport = { resolver.openInputStream(uri) ?: throw IOException("Couldn't open the file") }
    }

    SectionTitle(BackupText.TITLE)
    Text(BackupText.EXPLAINER, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            enabled = busy == null,
            onClick = {
                if (override != null) runExport(override.openExport) else exportLauncher.launch(backupFileName())
            },
            modifier = Modifier.testTag(Tags.EXPORT),
        ) { Text(BackupText.EXPORT) }
        OutlinedButton(
            enabled = busy == null,
            onClick = {
                clearErrors()
                if (override != null) pendingImport = override.openImport
                else importLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
            },
            modifier = Modifier.testTag(Tags.RESTORE),
        ) { Text(BackupText.RESTORE) }
    }
    TextButton(
        enabled = busy == null,
        onClick = { scope.launch { autoList = runCatching { graph.exchange.autoBackups() }.getOrDefault(emptyList()) } },
        modifier = Modifier.testTag(Tags.AUTO_BACKUPS),
    ) { Text(BackupText.AUTO_BACKUPS) }
    autoList?.let { files ->
        AlertDialog(
            onDismissRequest = { autoList = null },
            title = { Text(BackupText.AUTO_TITLE) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(BackupText.AUTO_EXPLAINER, style = MaterialTheme.typography.bodyMedium)
                    if (files.isEmpty()) Text("还没有自动备份", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                    files.forEachIndexed { i, f ->
                        TextButton(onClick = { autoList = null; pendingImport = { f.inputStream() } },
                            modifier = Modifier.testTag(Tags.autoBackup(i))) { Text(fmt.format(Date(f.lastModified()))) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { autoList = null }) { Text(BackupText.CANCEL) } },
        )
    }
    busy?.let { label ->
        Column(Modifier.fillMaxWidth().testTag(Tags.BACKUP_PROGRESS), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(label, style = MaterialTheme.typography.bodySmall)
        }
    }
    error?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag(Tags.BACKUP_ERROR))
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(BackupText.REDO_EXPLAINER, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onRedoPlacement, modifier = Modifier.testTag(Tags.REDO_PLACEMENT)) { Text(BackupText.REDO) }
    }

    pendingImport?.let { open ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text(BackupText.CONFIRM_TITLE) },
            text = { Text(BackupText.CONFIRM_TEXT) },
            confirmButton = {
                TextButton(onClick = { pendingImport = null; runImport(open) }, modifier = Modifier.testTag(Tags.RESTORE_CONFIRM)) {
                    Text(BackupText.CONFIRM, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text(BackupText.CANCEL) } },
        )
    }
}
