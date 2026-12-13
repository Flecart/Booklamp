package dev.flecart.reading.data.repo

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** A folder another app keeps in step with the cloud. Names are plain file names; [dir] is one optional subfolder. */
internal interface SyncFolder {
    /** Files in the folder (or its subfolder [dir]): name -> a stamp that changes whenever the file does. */
    fun list(dir: String? = null): Map<String, String>
    fun open(name: String, dir: String? = null): InputStream
    /** Creates or overwrites [name]. */
    fun write(name: String, mime: String, dir: String? = null, writer: (OutputStream) -> Unit)
}

/** Plain directory (tests). */
internal class FileSyncFolder(private val root: File) : SyncFolder {
    private fun d(dir: String?) = if (dir == null) root else File(root, dir)
    override fun list(dir: String?) =
        d(dir).listFiles { f -> f.isFile }?.associate { it.name to "${it.lastModified()}:${it.length()}" } ?: emptyMap()
    override fun open(name: String, dir: String?): InputStream = File(d(dir), name).inputStream()
    override fun write(name: String, mime: String, dir: String?, writer: (OutputStream) -> Unit) {
        val f = File(d(dir).apply { mkdirs() }, name)
        f.outputStream().use(writer)
    }
}

/** Storage Access Framework tree (production): a folder picked with ACTION_OPEN_DOCUMENT_TREE. */
internal class SafSyncFolder(private val resolver: ContentResolver, private val tree: Uri) : SyncFolder {
    private class Row(val id: String, val name: String, val mime: String, val stamp: String)

    private val rootId = DocumentsContract.getTreeDocumentId(tree)
    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun children(parent: String): List<Row> {
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE)
        val rows = ArrayList<Row>()
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent), cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                rows += Row(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "",
                    "${if (c.isNull(3)) 0 else c.getLong(3)}:${if (c.isNull(4)) 0 else c.getLong(4)}")
            }
        } ?: throw IOException("同步文件夹无法访问，请重新选择")
        return rows
    }

    private fun dirId(dir: String?, create: Boolean): String? {
        if (dir == null) return rootId
        children(rootId).firstOrNull { it.name == dir && it.mime == Document.MIME_TYPE_DIR }?.let { return it.id }
        if (!create) return null
        val made = DocumentsContract.createDocument(resolver, uri(rootId), Document.MIME_TYPE_DIR, dir)
            ?: throw IOException("Cannot create $dir")
        return DocumentsContract.getDocumentId(made)
    }

    override fun list(dir: String?): Map<String, String> {
        val id = dirId(dir, create = false) ?: return emptyMap()
        return children(id).filter { it.mime != Document.MIME_TYPE_DIR }.associate { it.name to it.stamp }
    }

    override fun open(name: String, dir: String?): InputStream {
        val parent = dirId(dir, create = false) ?: throw FileNotFoundException(name)
        val row = children(parent).firstOrNull { it.name == name } ?: throw FileNotFoundException(name)
        return resolver.openInputStream(uri(row.id)) ?: throw FileNotFoundException(name)
    }

    override fun write(name: String, mime: String, dir: String?, writer: (OutputStream) -> Unit) {
        val parent = dirId(dir, create = true)!!
        val existing = children(parent).firstOrNull { it.name == name }
        // Overwrite in place: deleting first would look like a deletion to the cloud-sync app.
        val target = existing?.let { uri(it.id) }
            ?: DocumentsContract.createDocument(resolver, uri(parent), mime, name)
            ?: throw IOException("Cannot create $name")
        (resolver.openOutputStream(target, "wt") ?: throw IOException("Cannot write $name")).use(writer)
    }
}

/**
 * Folder sync. Each phone writes `shudeng-sync-<deviceId>.zip` (an exchange file without books) and merges every
 * other phone's file whenever it changed. With books on, each book is copied once to `shudeng-books/<key>.epub`,
 * and books missing here are imported from there, except ones this phone once had (they were deleted here).
 */
class SyncRepositoryImpl internal constructor(
    private val exchange: ExchangeRepositoryImpl,
    private val prefs: SharedPreferences,
    private val folderFor: (String) -> SyncFolder,
    /** Takes (true) or releases (false) the persisted permission for a tree URI. */
    private val persist: (String, Boolean) -> Unit,
    private val folderName: (String) -> String?,
    /** Holds this phone's id. Kept out of Android backups (noBackupFilesDir): a phone restored from another
     *  phone's backup must not write under the same name. */
    private val deviceIdFile: File,
    private val clock: () -> Long = System::currentTimeMillis,
) : SyncRepository {

    private val settings = MutableStateFlow(load())
    private val state = MutableStateFlow(SyncState(lastSyncMillis = prefs.getLong(K_LAST, 0L).takeIf { it > 0 }))
    private val mutex = Mutex()
    @Volatile private var lastAttempt = 0L

    private val deviceId: String = deviceIdFile.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
        ?: UUID.randomUUID().toString().replace("-", "").take(12).also { id ->
            deviceIdFile.parentFile?.mkdirs()
            deviceIdFile.writeText(id)
            // New phone (or prefs restored from another phone): what was merged so far is not known here.
            prefs.edit().remove(K_STAMPS).remove(K_HASH).remove(K_SEEN).remove(K_LAST).commit()
        }
    internal val ownName get() = "$PREFIX$deviceId.zip"

    private fun load() = SyncSettings(
        folderUri = prefs.getString(K_FOLDER, null),
        folderName = prefs.getString(K_FOLDER_NAME, null),
        auto = prefs.getBoolean(K_AUTO, true),
        includeBooks = prefs.getBoolean(K_BOOKS, false),
    )

    override fun settings(): Flow<SyncSettings> = settings.asStateFlow()
    override fun state(): Flow<SyncState> = state.asStateFlow()

    override suspend fun setFolder(uri: String?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val old = settings.value.folderUri
            if (uri != null) {
                val taken = runCatching { persist(uri, true) }
                if (taken.isFailure) {
                    state.update { it.copy(error = "无法使用这个文件夹：${taken.exceptionOrNull()?.message}") }
                    return@withLock
                }
            }
            if (old != null && old != uri) runCatching { persist(old, false) }
            prefs.edit().putString(K_FOLDER, uri).putString(K_FOLDER_NAME, uri?.let { runCatching { folderName(it) }.getOrNull() })
                .remove(K_STAMPS).remove(K_HASH).commit()
            settings.value = load()
            state.update { it.copy(error = null) }
        }
    }

    override suspend fun setAuto(auto: Boolean) {
        prefs.edit().putBoolean(K_AUTO, auto).apply(); settings.value = load()
    }

    override suspend fun setIncludeBooks(include: Boolean) {
        prefs.edit().putBoolean(K_BOOKS, include).apply(); settings.value = load()
    }

    private fun due(): Boolean {
        val s = settings.value
        return s.folderUri != null && s.auto && clock() - lastAttempt >= MIN_GAP_MS
    }

    /** Callers that arrive while a sync runs wait for it, then return: so awaiting this means "up to date". */
    override suspend fun syncIfDue() {
        val s = settings.value
        if (s.folderUri == null || !s.auto) return
        withContext(Dispatchers.IO) { mutex.withLock { if (due()) syncLocked() } }
    }

    override suspend fun syncNow(): Result<MergeResult> = withContext(Dispatchers.IO) { mutex.withLock { syncLocked() } }

    private suspend fun syncLocked(): Result<MergeResult> {
        lastAttempt = clock()
        val s = settings.value
        val uri = s.folderUri ?: return Result.failure(IllegalStateException("还没有选择同步文件夹"))
        state.update { it.copy(running = true, error = null) }
        val result = runCatching { sync(folderFor(uri), s.includeBooks) }
        val now = clock()
        result.onSuccess { (merged, problems) ->
            prefs.edit().putLong(K_LAST, now).apply()
            state.value = SyncState(false, now, merged, problems)
        }.onFailure { e ->
            state.update { it.copy(running = false, error = "同步失败：${e.message ?: e.javaClass.simpleName}") }
        }
        return result.map { it.first }
    }

    /** Returns what was merged and a message about files that could not be read (they are retried next time). */
    private suspend fun sync(folder: SyncFolder, includeBooks: Boolean): Pair<MergeResult, String?> {
        val files = folder.list()
        val stamps = loadStamps()
        val seen = prefs.getStringSet(K_SEEN, emptySet())!!.toHashSet()
        val changed = files.filter { (name, stamp) ->
            name.startsWith(PREFIX) && name.endsWith(".zip") && name != ownName && stamps[name] != stamp
        }
        var merged = MergeResult()
        val problems = ArrayList<String>()
        if (changed.isNotEmpty()) {
            exchange.backupIfOlderThan(BACKUP_EVERY_MS)
            val shelf = if (includeBooks) folder.list(BOOKS_DIR) else emptyMap()
            for ((name, stamp) in changed) {
                // A book whose EPUB has not reached the folder yet: merge this file again next time, so the book
                // (and its cards' link to it) arrives as soon as the EPUB does.
                var waitingForBook = false
                runCatching {
                    folder.open(name).use { input ->
                        exchange.mergeFrom(input) { book ->
                            val file = "${book.key}.epub"
                            when {
                                book.key in seen -> null
                                file !in shelf -> { waitingForBook = true; null }
                                else -> folder.open(file, BOOKS_DIR)
                            }
                        }
                    }
                }.onSuccess { merged += it; if (!waitingForBook) stamps[name] = stamp }
                    .onFailure { problems += "$name: ${it.message ?: it.javaClass.simpleName}" }
            }
        }
        val keys = exchange.bookKeys()
        seen += keys.values
        val snapshot = exchange.snapshot(keys)
        val hash = ExchangeRepositoryImpl.sha256(snapshot.toString())
        if (hash != prefs.getString(K_HASH, null) || ownName !in files) {
            val bytes = exchange.zipBytes(snapshot.put("createdAt", clock()))
            folder.write(ownName, "application/zip") { it.write(bytes) }
        }
        if (includeBooks) {
            val shelf = folder.list(BOOKS_DIR)
            for ((id, key) in keys) {
                if ("$key.epub" in shelf) continue
                val f = exchange.epubFile(id)
                if (f.isFile) folder.write("$key.epub", "application/epub+zip", BOOKS_DIR) { out -> f.inputStream().use { it.copyTo(out) } }
            }
        }
        prefs.edit().putString(K_HASH, hash).putString(K_STAMPS, JSONObject(stamps as Map<*, *>).toString())
            .putStringSet(K_SEEN, seen).apply()
        return merged to problems.takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "有文件暂时无法读取，下次再试：\n")
    }

    private fun loadStamps(): HashMap<String, String> {
        val out = HashMap<String, String>()
        val o = runCatching { JSONObject(prefs.getString(K_STAMPS, null) ?: "{}") }.getOrNull() ?: return out
        for (k in o.keys()) out[k] = o.getString(k)
        return out
    }

    companion object {
        const val PREFS_NAME = "sync_prefs"
        internal const val PREFIX = "shudeng-sync-"
        internal const val BOOKS_DIR = "shudeng-books"
        private const val MIN_GAP_MS = 10_000L
        private const val BACKUP_EVERY_MS = 24 * 3_600_000L
        private const val K_FOLDER = "folder"
        private const val K_FOLDER_NAME = "folder_name"
        private const val K_AUTO = "auto"
        private const val K_BOOKS = "books"
        private const val K_LAST = "last_sync"
        private const val K_HASH = "last_hash"
        private const val K_STAMPS = "stamps"
        private const val K_SEEN = "seen_books"

        fun create(context: Context, exchange: ExchangeRepositoryImpl): SyncRepositoryImpl {
            val app = context.applicationContext
            val resolver = app.contentResolver
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            return SyncRepositoryImpl(
                exchange = exchange,
                prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                deviceIdFile = File(app.noBackupFilesDir, "sync_device_id"),
                folderFor = { SafSyncFolder(resolver, Uri.parse(it)) },
                persist = { uri, take ->
                    if (take) resolver.takePersistableUriPermission(Uri.parse(uri), flags)
                    else resolver.releasePersistableUriPermission(Uri.parse(uri), flags)
                },
                folderName = { uri ->
                    val tree = Uri.parse(uri)
                    val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                    resolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                },
            )
        }
    }
}
