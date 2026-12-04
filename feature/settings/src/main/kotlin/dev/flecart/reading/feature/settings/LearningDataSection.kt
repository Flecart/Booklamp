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
import androidx.compose.ui.window.DialogProperties
import dev.flecart.reading.data.repo.AppGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    const val CONFIRM_TEXT = "This replaces all reading progress, words and reviews on this phone."
    const val CONFIRM = "Replace"
    const val CANCEL = "Cancel"
    const val RESTART_TITLE = "Restart needed"
    const val RESTART_TEXT = "Your backup was restored. 书灯 needs to restart to load it."
    const val RESTART = "Restart now"
    const val NOT_A_BACKUP = "This file isn't a Shudeng backup"
    const val RESTORE_FAILED = "Restore failed"
    const val EXPORT_FAILED = "Export failed"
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

/** Test seam: what "Restart now" does after a restore. The default kills this process. */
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

@Composable
internal fun LearningDataSection(graph: AppGraph, onRedoPlacement: () -> Unit, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val override = LocalBackupStreams.current
    val restarter = LocalAppRestarter.current

    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<(() -> InputStream)?>(null) }
    var restartNeeded by remember { mutableStateOf(false) }

    fun runExport(open: () -> OutputStream) {
        busy = BackupText.EXPORTING; error = null
        scope.launch {
            try {
                // NonCancellable: leaving the screen mid-write must not leave a truncated zip behind.
                withContext(Dispatchers.IO + NonCancellable) { open().use { graph.backup.export(it) } }
                busy = null
                snackbar.showSnackbar(BackupText.EXPORTED)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                busy = null
                error = errorText(BackupText.EXPORT_FAILED, e)
            }
        }
    }

    fun runImport(open: () -> InputStream) {
        busy = BackupText.RESTORING; error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO + NonCancellable) { open().use { graph.backup.import(it) } }
                busy = null
                restartNeeded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                busy = null
                error = errorText(BackupText.NOT_A_BACKUP, e)
            } catch (e: Exception) {
                busy = null
                error = errorText(BackupText.RESTORE_FAILED, e)
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) runExport { context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Couldn't open the file") }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) pendingImport = { context.contentResolver.openInputStream(uri) ?: throw IOException("Couldn't open the file") }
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
                error = null
                if (override != null) pendingImport = override.openImport
                else importLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
            },
            modifier = Modifier.testTag(Tags.RESTORE),
        ) { Text(BackupText.RESTORE) }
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

    if (restartNeeded) {
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            modifier = Modifier.testTag(Tags.RESTART_DIALOG),
            title = { Text(BackupText.RESTART_TITLE) },
            text = { Text(BackupText.RESTART_TEXT) },
            confirmButton = {
                Button(onClick = { restarter(context) }, modifier = Modifier.testTag(Tags.RESTART)) { Text(BackupText.RESTART) }
            },
        )
    }
}
