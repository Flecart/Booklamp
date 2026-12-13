package dev.flecart.reading.data.repo

import androidx.room.withTransaction
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.CardEntity
import dev.flecart.reading.data.db.ReadingPositionEntity
import dev.flecart.reading.data.db.ReviewLogEntity
import dev.flecart.reading.data.db.WordEntity
import dev.flecart.reading.model.CardState
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.DictEntry
import dev.flecart.reading.model.WordStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Exchange file: a zip with `exchange.json` (format "shudeng-exchange", version 1) and, optionally,
 * `books/<key>.epub`. Database ids are local to a phone, so nothing in the file carries one:
 * - a book is known by its key, the SHA-256 of its EPUB file;
 * - a card by (word, type), a review by (word, type, time, rating).
 *
 * Merge rules (idempotent: merging the same file twice changes nothing the second time):
 * - words: the latest status change wins ([WordEntity.updatedAtMillis] is only bumped by status changes), but a
 *   judged word never goes back to NEW; counters take the larger value;
 * - cards: the copy reviewed last wins; on a tie the earlier due time wins (a lookup brought it forward);
 * - reviews: united;
 * - reading positions: the later one wins;
 * - books: ones missing here are imported when the file (or the sync folder) has their EPUB.
 */
class ExchangeRepositoryImpl internal constructor(
    private val db: AppDatabase,
    private val filesDir: File,
    private val library: LibraryRepository,
    private val backup: BackupRepository,
    private val lookupMany: suspend (Collection<String>) -> Map<String, List<DictEntry>>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val device: String = android.os.Build.MODEL ?: "phone",
) : ExchangeRepository {

    private val mutex = Mutex()
    private val keyCache = ConcurrentHashMap<Long, Pair<String, String>>()
    private val backupsDir get() = File(filesDir, "backups")

    override suspend fun export(out: OutputStream, includeBooks: Boolean) = withContext(Dispatchers.IO) {
        val keys = bookKeys()
        val json = snapshot(keys).put("createdAt", clock())
        val zip = ZipOutputStream(out)
        zip.putNextEntry(ZipEntry(JSON_ENTRY)); zip.write(json.toString().toByteArray(Charsets.UTF_8)); zip.closeEntry()
        if (includeBooks) for ((id, key) in keys) {
            val f = epubFile(id)
            if (!f.isFile) continue
            zip.putNextEntry(ZipEntry("$BOOKS_DIR$key.epub")); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
        }
        zip.finish(); zip.flush()
    }

    override suspend fun merge(input: InputStream, backupFirst: Boolean): MergeResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val staging = File(filesDir, "exchange-import-${System.nanoTime()}").apply { mkdirs() }
            try {
                val (data, books) = read(input, staging)
                if (backupFirst) saveAutoBackup()
                mergeData(data) { book -> books[book.key]?.let { f -> f.inputStream().use { library.importEpub(it, "${book.title}.epub") } } }
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    override suspend fun autoBackups(): List<File> = withContext(Dispatchers.IO) {
        backupsDir.listFiles { f -> f.isFile && f.name.startsWith("auto-") && f.name.endsWith(".zip") }
            ?.sortedByDescending { it.name } ?: emptyList()
    }

    override suspend fun exportVocabularyCsv(out: OutputStream) {
        val (words, cards) = withContext(Dispatchers.IO) {
            db.withTransaction { db.words().exchangeable() to db.cards().all() }
        }
        val active = cards.filter { !it.suspended && it.type != CardType.USE_IT.name }.groupBy { it.word }
        val rows = words.filter { it.status != WordStatus.IGNORED.name && (it.status != WordStatus.NEW.name || it.word in active) }
        val dict = lookupMany(rows.map { it.word })
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone())
        val sorted = rows.sortedWith(compareBy<WordEntity, Long?>(nullsLast()) { w -> active[w.word]?.minOf { it.dueMillis } }.thenBy { it.word })
        withContext(Dispatchers.IO) {
            val w = out.bufferedWriter(Charsets.UTF_8)
            w.write("﻿")   // lets spreadsheet apps detect UTF-8
            w.write(csvLine(listOf("词语", "拼音", "释义", "状态", "下次复习", "复习次数", "遗忘次数", "例句")))
            for (word in sorted) {
                val c = active[word.word].orEmpty()
                val entries = dict[word.word].orEmpty()
                w.write(csvLine(listOf(
                    word.word,
                    entries.map { it.pinyin }.distinct().joinToString(" / "),
                    entries.flatMap { it.definitions }.distinct().take(6).joinToString("; "),
                    when (word.status) { WordStatus.LEARNING.name -> "学习中"; WordStatus.KNOWN.name -> "认识"; else -> "新词" },
                    c.minOfOrNull { it.dueMillis }?.let { fmt.format(Instant.ofEpochMilli(it)) } ?: "",
                    if (c.isEmpty()) "" else c.sumOf { it.reps }.toString(),
                    if (c.isEmpty()) "" else c.sumOf { it.lapses }.toString(),
                    word.firstSeenSentence ?: c.firstNotNullOfOrNull { it.sentence } ?: "",
                )))
            }
            w.flush()
        }
    }

    // ---- used by SyncRepositoryImpl ----

    internal fun epubFile(bookId: Long) = File(File(filesDir, "books"), "$bookId.epub")

    /** Book id -> key (SHA-256 of its EPUB), for books whose file is present. */
    internal suspend fun bookKeys(): Map<Long, String> = withContext(Dispatchers.IO) {
        db.books().allBooks().mapNotNull { b ->
            val f = epubFile(b.id)
            if (!f.isFile) return@mapNotNull null
            val stamp = "${f.length()}:${f.lastModified()}"
            val cached = keyCache[b.id]
            val key = if (cached?.first == stamp) cached.second else sha256(f).also { keyCache[b.id] = stamp to it }
            b.id to key
        }.toMap()
    }

    /** Everything worth carrying, without a creation time (so equal data gives equal JSON). */
    internal suspend fun snapshot(keys: Map<Long, String>): JSONObject = withContext(Dispatchers.IO) {
        db.withTransaction {
            val books = db.books().allBooks()
            val words = db.words().exchangeable()
            val cards = db.cards().all()
            val logs = db.cards().allLogs()
            val positions = db.books().allPositions()
            val byId = cards.associateBy { it.id }
            JSONObject()
                .put("format", FORMAT).put("version", VERSION).put("device", device)
                .put("books", JSONArray().apply {
                    for (b in books) keys[b.id]?.let { put(JSONObject().put("key", it).put("title", b.title).put("author", b.author ?: JSONObject.NULL)) }
                })
                .put("words", JSONArray().apply {
                    for (w in words) put(JSONObject().put("w", w.word).put("s", w.status).put("e", w.encounters).put("l", w.lookups)
                        .put("b", w.firstSeenBookId?.let(keys::get) ?: JSONObject.NULL)
                        .put("fs", w.firstSeenSentence ?: JSONObject.NULL).put("u", w.updatedAtMillis))
                })
                .put("cards", JSONArray().apply {
                    for (c in cards) put(JSONObject().put("w", c.word).put("t", c.type).put("sen", c.sentence ?: JSONObject.NULL)
                        .put("b", c.bookId?.let(keys::get) ?: JSONObject.NULL).put("ch", c.chapterIndex ?: JSONObject.NULL)
                        .put("st", c.state).put("stab", c.stability).put("diff", c.difficulty).put("due", c.dueMillis)
                        .put("last", c.lastReviewMillis ?: JSONObject.NULL).put("reps", c.reps).put("lapses", c.lapses)
                        .put("sd", c.scheduledDays).put("step", c.learningStep).put("created", c.createdAtMillis).put("susp", c.suspended))
                })
                .put("logs", JSONArray().apply {
                    for (l in logs) {
                        val c = byId[l.cardId] ?: continue
                        put(JSONObject().put("w", c.word).put("t", c.type).put("r", l.rating).put("at", l.reviewedAtMillis)
                            .put("ed", l.elapsedDays).put("sd", l.scheduledDays)
                            .put("a", l.answer ?: JSONObject.NULL).put("f", l.aiFeedback ?: JSONObject.NULL))
                    }
                })
                .put("positions", JSONArray().apply {
                    for (p in positions) keys[p.bookId]?.let {
                        put(JSONObject().put("b", it).put("ch", p.chapterIndex).put("p", p.paragraphIndex).put("u", p.updatedAtMillis))
                    }
                })
        }
    }

    internal fun zipBytes(json: JSONObject): ByteArray {
        val bytes = java.io.ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            z.putNextEntry(ZipEntry(JSON_ENTRY)); z.write(json.toString().toByteArray(Charsets.UTF_8)); z.closeEntry()
        }
        return bytes.toByteArray()
    }

    /** Merges a sync file (no books inside); [bookSource] gives the EPUB of a book missing here, if it should come. */
    internal suspend fun mergeFrom(input: InputStream, bookSource: (XBook) -> InputStream?): MergeResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val staging = File(filesDir, "exchange-sync-${System.nanoTime()}").apply { mkdirs() }
            try {
                val (data, _) = read(input, staging)
                mergeData(data) { book -> bookSource(book)?.use { library.importEpub(it, "${book.title}.epub") } }
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    /** Saves a full backup unless one is younger than [maxAgeMillis]. */
    internal suspend fun backupIfOlderThan(maxAgeMillis: Long) {
        val newest = autoBackups().firstOrNull()
        if (newest == null || clock() - newest.lastModified() > maxAgeMillis) saveAutoBackup()
    }

    // ---- internals ----

    internal suspend fun saveAutoBackup() = withContext(Dispatchers.IO) {
        val dir = backupsDir.apply { mkdirs() }
        val name = "auto-${SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(clock()))}.zip"
        val tmp = File(dir, "$name.part")
        try {
            tmp.outputStream().use { backup.export(it) }
            if (!tmp.renameTo(File(dir, name))) throw java.io.IOException("Cannot save the backup")
        } finally {
            tmp.delete()
        }
        autoBackups().drop(KEEP_BACKUPS).forEach { it.delete() }
    }

    internal data class XBook(val key: String, val title: String)
    private data class XWord(val word: String, val status: String, val encounters: Int, val lookups: Int,
                             val bookKey: String?, val sentence: String?, val updated: Long)
    private data class XCard(val word: String, val type: String, val sentence: String?, val bookKey: String?, val chapter: Int?,
                             val state: String, val stability: Double, val difficulty: Double, val due: Long, val last: Long?,
                             val reps: Int, val lapses: Int, val scheduledDays: Int, val step: Int, val created: Long,
                             val suspended: Boolean)
    private data class XLog(val word: String, val type: String, val rating: Int, val at: Long, val elapsed: Double,
                            val scheduledDays: Int, val answer: String?, val feedback: String?)
    private data class XPos(val bookKey: String, val chapter: Int, val paragraph: Int, val updated: Long)
    private class XData(val books: List<XBook>, val words: List<XWord>, val cards: List<XCard>, val logs: List<XLog>, val positions: List<XPos>)

    /** Unpacks and fully parses [input]; nothing is written outside [staging]. */
    private fun read(input: InputStream, staging: File): Pair<XData, Map<String, File>> {
        var json: ByteArray? = null
        var isBackup = false
        val books = HashMap<String, File>()
        try {
            val zip = ZipInputStream(input)
            while (true) {
                val e = zip.nextEntry ?: break
                val n = e.name
                when {
                    e.isDirectory -> Unit
                    n == JSON_ENTRY -> json = zip.readBytes()
                    n == BackupRepositoryImpl.MANIFEST -> isBackup = true
                    n.startsWith(BOOKS_DIR) && n.endsWith(".epub") -> {
                        val key = n.removePrefix(BOOKS_DIR).removeSuffix(".epub")
                        if (KEY_RE.matches(key)) books[key] = File(staging, "$key.epub").also { f -> f.outputStream().use { zip.copyTo(it) } }
                    }
                }
                zip.closeEntry()
            }
        } catch (e: ZipException) {
            throw IllegalArgumentException("文件已损坏 (${e.message})", e)
        } catch (e: java.io.EOFException) {
            throw IllegalArgumentException("文件不完整", e)
        }
        val bytes = json ?: throw IllegalArgumentException(
            if (isBackup) "这是完整备份，不能合并。要替换本机数据，请在「设置 → 学习数据」里恢复。" else "这不是书灯的导出文件"
        )
        return parse(bytes) to books
    }

    private fun parse(bytes: ByteArray): XData = try {
        val o = JSONObject(String(bytes, Charsets.UTF_8))
        require(o.optString("format") == FORMAT) { "这不是书灯的导出文件" }
        val v = o.optInt("version", -1)
        require(v == VERSION) { "导出文件版本 $v 不受支持，请先更新应用" }
        fun JSONObject.str(k: String): String? = if (isNull(k)) null else getString(k)
        fun JSONObject.lng(k: String): Long? = if (isNull(k)) null else getLong(k)
        fun arr(k: String) = o.optJSONArray(k) ?: JSONArray()
        fun <T> JSONArray.map(f: (JSONObject) -> T) = (0 until length()).map { f(getJSONObject(it)) }
        XData(
            books = arr("books").map { XBook(it.getString("key").also { k -> require(KEY_RE.matches(k)) { "bad book key" } }, it.getString("title")) },
            words = arr("words").map {
                XWord(it.getString("w"), WordStatus.valueOf(it.getString("s")).name, it.getInt("e"), it.getInt("l"),
                    it.str("b"), it.str("fs"), it.getLong("u"))
            },
            cards = arr("cards").map {
                XCard(it.getString("w"), CardType.valueOf(it.getString("t")).name, it.str("sen"), it.str("b"),
                    it.lng("ch")?.toInt(), CardState.valueOf(it.getString("st")).name, it.getDouble("stab"), it.getDouble("diff"),
                    it.getLong("due"), it.lng("last"), it.getInt("reps"), it.getInt("lapses"), it.getInt("sd"), it.getInt("step"),
                    it.getLong("created"), it.getBoolean("susp"))
            },
            logs = arr("logs").map {
                XLog(it.getString("w"), it.getString("t"), it.getInt("r"), it.getLong("at"), it.getDouble("ed"), it.getInt("sd"),
                    it.str("a"), it.str("f"))
            },
            positions = arr("positions").map { XPos(it.getString("b"), it.getInt("ch"), it.getInt("p"), it.getLong("u")) },
        )
    } catch (e: JSONException) {
        throw IllegalArgumentException("文件已损坏 (${e.message})", e)
    }

    private suspend fun mergeData(data: XData, importBook: suspend (XBook) -> Long?): MergeResult {
        val keyToId = HashMap<String, Long>()
        bookKeys().forEach { (id, key) -> keyToId.putIfAbsent(key, id) }
        var books = 0
        for (b in data.books) {
            if (b.key in keyToId) continue
            // A book that fails to import is left out; its cards still come, without the book link.
            val id = runCatching { importBook(b) }.getOrNull() ?: continue
            keyToId[b.key] = id
            books++
        }
        return db.withTransaction {
            MergeResult(
                words = mergeWords(data.words, keyToId),
                positions = mergePositions(data.positions, keyToId),
                books = books,
            ) + mergeCards(data.cards, data.logs, keyToId)
        }
    }

    private suspend fun mergeWords(incoming: List<XWord>, keyToId: Map<String, Long>): Int {
        val dao = db.words()
        val local = incoming.map { it.word }.chunked(500).flatMap { dao.words(it) }.associateBy { it.word }
        var changed = 0
        for (r in incoming) {
            val l = local[r.word]
            val bookId = r.bookKey?.let(keyToId::get)
            if (l == null) {
                dao.upsert(WordEntity(r.word, r.status, r.encounters, r.lookups, bookId, r.sentence, r.updated))
                changed++
                continue
            }
            val takeStatus = r.status != l.status && when {
                l.status == WordStatus.NEW.name -> true
                r.status == WordStatus.NEW.name -> false
                else -> r.updated > l.updatedAtMillis
            }
            val m = l.copy(
                status = if (takeStatus) r.status else l.status,
                updatedAtMillis = if (takeStatus) r.updated else l.updatedAtMillis,
                encounters = maxOf(l.encounters, r.encounters),
                lookups = maxOf(l.lookups, r.lookups),
                firstSeenSentence = l.firstSeenSentence ?: r.sentence,
                firstSeenBookId = l.firstSeenBookId ?: bookId,
            )
            if (m != l) dao.upsert(m)
            if (takeStatus) changed++
        }
        return changed
    }

    private suspend fun mergeCards(incoming: List<XCard>, logs: List<XLog>, keyToId: Map<String, Long>): MergeResult {
        val dao = db.cards()
        val all = dao.all()
        val byKey = LinkedHashMap<String, CardEntity>()
        for (c in all) byKey.putIfAbsent(cardKey(c.word, c.type), c)
        var added = 0
        var updated = 0
        for (r in incoming) {
            val k = cardKey(r.word, r.type)
            val l = byKey[k]
            val bookId = r.bookKey?.let(keyToId::get)
            if (l == null) {
                val e = r.toEntity(id = 0, bookId = bookId, chapter = if (bookId != null) r.chapter else null)
                byKey[k] = e.copy(id = dao.insert(e))
                added++
                continue
            }
            val rl = r.last ?: -1L
            val ll = l.lastReviewMillis ?: -1L
            if (rl > ll || (rl == ll && r.due < l.dueMillis)) {
                val e = r.toEntity(
                    id = l.id,
                    bookId = bookId ?: l.bookId,
                    chapter = if (bookId != null) r.chapter else l.chapterIndex,
                ).copy(sentence = r.sentence ?: l.sentence, createdAtMillis = minOf(l.createdAtMillis, r.created))
                dao.update(e)
                byKey[k] = e
                updated++
            } else if (l.bookId == null && bookId != null) {
                // Same card, but its book only now arrived on this phone: link it.
                val e = l.copy(bookId = bookId, chapterIndex = r.chapter)
                dao.update(e)
                byKey[k] = e
            }
        }
        val allById = all.associateBy { it.id }   // word and type never change, so the old rows still name each log
        val seen = HashSet<String>()
        for (l in dao.allLogs()) {
            val c = allById[l.cardId] ?: continue
            seen += logKey(c.word, c.type, l.reviewedAtMillis, l.rating)
        }
        var reviews = 0
        for (r in logs) {
            val key = logKey(r.word, r.type, r.at, r.rating)
            if (key in seen) continue
            val card = byKey[cardKey(r.word, r.type)] ?: continue
            dao.insertLog(ReviewLogEntity(cardId = card.id, rating = r.rating, reviewedAtMillis = r.at, elapsedDays = r.elapsed,
                scheduledDays = r.scheduledDays, answer = r.answer, aiFeedback = r.feedback))
            seen += key
            reviews++
        }
        return MergeResult(cardsAdded = added, cardsUpdated = updated, reviews = reviews)
    }

    private suspend fun mergePositions(incoming: List<XPos>, keyToId: Map<String, Long>): Int {
        val dao = db.books()
        val local = dao.allPositions().associateBy { it.bookId }
        var moved = 0
        for (r in incoming) {
            val id = keyToId[r.bookKey] ?: continue
            val l = local[id]
            if (l != null && r.updated <= l.updatedAtMillis) continue
            dao.upsertPosition(ReadingPositionEntity(id, r.chapter, r.paragraph, r.updated))
            if (l == null || l.chapterIndex != r.chapter || l.paragraphIndex != r.paragraph) moved++
        }
        return moved
    }

    private fun XCard.toEntity(id: Long, bookId: Long?, chapter: Int?) = CardEntity(
        id = id, word = word, type = type, sentence = sentence, bookId = bookId, chapterIndex = chapter,
        state = state, stability = stability, difficulty = difficulty, dueMillis = due, lastReviewMillis = last,
        reps = reps, lapses = lapses, scheduledDays = scheduledDays, learningStep = step, createdAtMillis = created,
        suspended = suspended,
    )

    companion object {
        const val FORMAT = "shudeng-exchange"
        const val VERSION = 1
        internal const val JSON_ENTRY = "exchange.json"
        internal const val BOOKS_DIR = "books/"
        private const val KEEP_BACKUPS = 3
        private val KEY_RE = Regex("[0-9a-f]{64}")

        private fun cardKey(word: String, type: String) = "$word\u0000$type"
        private fun logKey(word: String, type: String, at: Long, rating: Int) = "$word\u0000$type\u0000$at\u0000$rating"

        internal fun sha256(f: File): String = f.inputStream().use { input ->
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            md.digest().joinToString("") { "%02x".format(it) }
        }

        internal fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /** One CSV line, every field quoted. */
        internal fun csvLine(fields: List<String>): String =
            fields.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" } + "\r\n"
    }
}
