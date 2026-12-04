package dev.flecart.reading.data.repo

import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.room.withTransaction
import dev.flecart.reading.data.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Zip backup of the learning data:
 * - `manifest.json`: {format:"shudeng-backup", version:1, createdAt, dbVersion, identityHash}
 * - `db/reading.db` (checkpointed) and `db/reading.db-wal` only if the WAL was still non-empty
 * - `prefs/<name>.json` for each of [prefsNames] (typed key/value dump of the SharedPreferences)
 *
 * The AI settings prefs (encrypted API key, bound to this device's Keystore anyway) are never included.
 * Prefs are restored through the SharedPreferences API rather than by overwriting XML files, so the
 * process-wide in-memory prefs cache cannot later write stale values over the restored ones.
 */
class BackupRepositoryImpl internal constructor(
    private val db: AppDatabase,
    private val dbFile: File,
    private val prefs: (String) -> SharedPreferences,
    private val prefsNames: List<String>,
    /** Closes the live Room instance before its files are replaced. */
    private val closeDatabase: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) : BackupRepository {

    override suspend fun export(out: OutputStream) {
        val (identity, dbVersion) = withContext(Dispatchers.IO) {
            val sdb = db.openHelper.writableDatabase
            // Fold the WAL into the main file so the copy is self-contained.
            sdb.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            readIdentity(sdb) to sdb.version
        }
        // A write transaction blocks other writers (and their auto-checkpoints) while the files are copied.
        // Only file I/O happens inside it, on Room's transaction thread.
        db.withTransaction {
            val zip = ZipOutputStream(out)
            zip.entry(MANIFEST) {
                it.write(
                    JSONObject().put("format", FORMAT).put("version", VERSION).put("createdAt", clock())
                        .put("dbVersion", dbVersion).put("identityHash", identity ?: JSONObject.NULL)
                        .toString().toByteArray(Charsets.UTF_8)
                )
            }
            zip.entry(DB_ENTRY) { z -> dbFile.inputStream().use { it.copyTo(z) } }
            val wal = File(dbFile.path + "-wal")
            if (wal.exists() && wal.length() > 0) zip.entry(WAL_ENTRY) { z -> wal.inputStream().use { it.copyTo(z) } }
            for (name in prefsNames) {
                val json = prefsToJson(prefs(name).all)
                zip.entry("$PREFS_DIR$name.json") { it.write(json.toByteArray(Charsets.UTF_8)) }
            }
            zip.finish()   // the caller owns (and closes) [out]
            zip.flush()
        }
    }

    override suspend fun import(input: InputStream) {
        withContext(Dispatchers.IO) {
            val expectedHash = readIdentity(db.openHelper.readableDatabase)
            val dir = dbFile.parentFile ?: throw IllegalStateException("database has no parent directory")
            dir.mkdirs()
            val staging = File(dir, "backup-import-${System.nanoTime()}").apply { mkdirs() }
            try {
                val staged = unpack(input, staging)
                validate(staged, expectedHash)
                // All checks passed: swap the database files in.
                closeDatabase()
                for (suffix in listOf("-wal", "-shm", "-journal")) File(dbFile.path + suffix).delete()
                staged.wal?.let { moveReplacing(it, File(dbFile.path + "-wal")) }
                moveReplacing(staged.db, dbFile)
                for ((name, values) in staged.prefs) restorePrefs(prefs(name), values)
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    private class Staged(val manifest: JSONObject, val db: File, val wal: File?, val prefs: Map<String, JSONObject>)

    /** Copies the known entries into [staging]; unknown entries are ignored, never written to disk. */
    private fun unpack(input: InputStream, staging: File): Staged {
        var manifest: JSONObject? = null
        var dbStaged: File? = null
        var walStaged: File? = null
        val prefsJson = LinkedHashMap<String, JSONObject>()
        try {
            val zip = ZipInputStream(input)
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                when {
                    entry.isDirectory -> Unit
                    name == MANIFEST -> manifest = parseJson(zip.readBytes(), MANIFEST)
                    name == DB_ENTRY -> dbStaged = File(staging, dbFile.name).also { f -> f.outputStream().use { zip.copyTo(it) } }
                    name == WAL_ENTRY -> walStaged = File(staging, dbFile.name + "-wal").also { f -> f.outputStream().use { zip.copyTo(it) } }
                    name.startsWith(PREFS_DIR) && name.endsWith(".json") -> {
                        val prefsName = name.removePrefix(PREFS_DIR).removeSuffix(".json")
                        if (prefsName in prefsNames) prefsJson[prefsName] = parseJson(zip.readBytes(), name)
                    }
                }
                zip.closeEntry()
            }
        } catch (e: ZipException) {
            throw IllegalArgumentException("Not a valid backup file (corrupt zip: ${e.message})", e)
        } catch (e: java.io.EOFException) {
            throw IllegalArgumentException("Not a valid backup file (truncated zip)", e)
        }
        val m = manifest ?: throw IllegalArgumentException("Not a Shudeng backup: manifest.json is missing")
        val d = dbStaged ?: throw IllegalArgumentException("Backup is incomplete: $DB_ENTRY is missing")
        return Staged(m, d, walStaged, prefsJson)
    }

    private fun validate(staged: Staged, expectedHash: String?) {
        val m = staged.manifest
        require(m.optString("format") == FORMAT) { "Not a Shudeng backup (format is '${m.optString("format")}')" }
        val version = m.optInt("version", -1)
        require(version == VERSION) { "Unsupported backup version $version (this app reads version $VERSION)" }
        val header = ByteArray(SQLITE_HEADER.size)
        val read = staged.db.inputStream().use { it.read(header) }
        require(read == header.size && header.contentEquals(SQLITE_HEADER)) { "Backup database is not an SQLite file" }
        val (hash, schemaVersion) = try {
            SQLiteDatabase.openDatabase(staged.db.path, null, SQLiteDatabase.OPEN_READONLY).use { sdb ->
                sdb.rawQuery(IDENTITY_SQL, null).use { if (it.moveToFirst()) it.getString(0) else null } to sdb.version
            }
        } catch (e: android.database.SQLException) {
            throw IllegalArgumentException("Backup database cannot be read (${e.message})", e)
        }
        require(hash != null) { "Backup database was not made by this app (no Room identity)" }
        // An older schema is fine: Room migrates it when the app reopens the database.
        require(expectedHash == null || hash == expectedHash || AppDatabase.PAST_IDENTITY_HASHES[schemaVersion] == hash) {
            "Backup database schema does not match this app version (identity $hash, expected $expectedHash)"
        }
        // The read-only open must not have left side files that would get mixed up with the real ones.
        File(staged.db.path + "-shm").delete()
        File(staged.db.path + "-journal").delete()
        for ((name, json) in staged.prefs) {
            try { jsonToPrefs(json) } catch (e: JSONException) {
                throw IllegalArgumentException("Backup prefs '$name' are malformed (${e.message})", e)
            }
        }
    }

    companion object {
        const val FORMAT = "shudeng-backup"
        const val VERSION = 1
        internal const val MANIFEST = "manifest.json"
        internal const val DB_ENTRY = "db/reading.db"
        internal const val WAL_ENTRY = "db/reading.db-wal"
        internal const val PREFS_DIR = "prefs/"
        private const val IDENTITY_SQL = "SELECT identity_hash FROM room_master_table WHERE id = 42"
        private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        /** Reader defaults (:ui ReaderPrefs), tutor flags (:feature:tutor), tutor skill map ([TutorRepositoryImpl]). Never "ai_settings". */
        val DEFAULT_PREFS: List<String> = listOf("reader_prefs", "tutor_prefs", TutorRepositoryImpl.PREFS_NAME)

        private fun readIdentity(sdb: androidx.sqlite.db.SupportSQLiteDatabase): String? =
            sdb.query(IDENTITY_SQL).use { if (it.moveToFirst()) it.getString(0) else null }

        private inline fun ZipOutputStream.entry(name: String, write: (ZipOutputStream) -> Unit) {
            putNextEntry(ZipEntry(name)); write(this); closeEntry()
        }

        private fun parseJson(bytes: ByteArray, what: String): JSONObject = try {
            JSONObject(String(bytes, Charsets.UTF_8))
        } catch (e: JSONException) {
            throw IllegalArgumentException("Backup entry $what is not valid JSON", e)
        }

        private fun moveReplacing(from: File, to: File) {
            if (!from.renameTo(to)) {
                // Different filesystem (should not happen: staging lives next to the DB): copy to a sibling temp, then rename.
                val tmp = File(to.path + ".tmp")
                from.copyTo(tmp, overwrite = true)
                if (!tmp.renameTo(to)) throw java.io.IOException("Cannot replace ${to.name}")
            }
        }

        internal fun prefsToJson(values: Map<String, *>): String {
            val obj = JSONObject()
            for ((k, v) in values) {
                val typed = when (v) {
                    is String -> JSONObject().put("t", "s").put("v", v)
                    is Boolean -> JSONObject().put("t", "b").put("v", v)
                    is Int -> JSONObject().put("t", "i").put("v", v)
                    is Long -> JSONObject().put("t", "l").put("v", v)
                    is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                    is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(v.filterIsInstance<String>()))
                    else -> continue
                }
                obj.put(k, typed)
            }
            return obj.toString()
        }

        /** Parses a prefs dump into typed values (throws JSONException if malformed). */
        internal fun jsonToPrefs(obj: JSONObject): Map<String, Any> = buildMap {
            for (k in obj.keys()) {
                val e = obj.getJSONObject(k)
                put(k, when (val t = e.getString("t")) {
                    "s" -> e.getString("v")
                    "b" -> e.getBoolean("v")
                    "i" -> e.getInt("v")
                    "l" -> e.getLong("v")
                    "f" -> e.getDouble("v").toFloat()
                    "ss" -> e.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    else -> throw JSONException("unknown type '$t' for key '$k'")
                })
            }
        }

        private fun restorePrefs(prefs: SharedPreferences, json: JSONObject) {
            val editor = prefs.edit().clear()
            for ((k, v) in jsonToPrefs(json)) {
                @Suppress("UNCHECKED_CAST")
                when (v) {
                    is String -> editor.putString(k, v)
                    is Boolean -> editor.putBoolean(k, v)
                    is Int -> editor.putInt(k, v)
                    is Long -> editor.putLong(k, v)
                    is Float -> editor.putFloat(k, v)
                    is Set<*> -> editor.putStringSet(k, v as Set<String>)
                }
            }
            editor.commit()
        }
    }
}
