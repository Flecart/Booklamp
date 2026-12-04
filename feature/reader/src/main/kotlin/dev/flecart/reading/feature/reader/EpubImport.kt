package dev.flecart.reading.feature.reader

import dev.flecart.reading.data.repo.LibraryRepository
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface ImportStatus {
    data object Idle : ImportStatus
    data object Running : ImportStatus
    /** A finished import whose message the Library screen has not shown yet. */
    data class Finished(val message: String, val bookId: Long?) : ImportStatus
}

/**
 * EPUB imports run here, not in the Library composition, so rotating the phone or opening a book
 * mid-import does not cancel the copy and parse. The result stays in [status] until a Library
 * screen shows it and calls [acknowledge].
 */
internal object EpubImports {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<ImportStatus>(ImportStatus.Idle)
    val status: StateFlow<ImportStatus> = _status.asStateFlow()

    /**
     * Starts one import unless another is running. [displayName] and [open] are called on the IO
     * dispatcher, so they may query a ContentResolver. Returns the job, or null when busy.
     */
    fun start(
        library: LibraryRepository,
        displayName: () -> String,
        open: () -> InputStream?,
    ): Job? {
        while (true) {
            val current = _status.value
            if (current == ImportStatus.Running) return null
            if (_status.compareAndSet(current, ImportStatus.Running)) break
        }
        return scope.launch {
            val done = try {
                val name = displayName()
                val id = (open() ?: error("Cannot open the file")).use { library.importEpub(it, name) }
                ImportStatus.Finished("Imported. 开始阅读吧！", id)
            } catch (e: CancellationException) {
                ImportStatus.Finished("Import cancelled", null)
            } catch (e: Throwable) {
                ImportStatus.Finished("Import failed: ${e.message ?: e::class.java.simpleName}", null)
            }
            _status.value = done
        }
    }

    /** Clears [shown] once its snackbar was displayed; a newer status is left alone. */
    fun acknowledge(shown: ImportStatus.Finished) {
        _status.compareAndSet(shown, ImportStatus.Idle)
    }
}
