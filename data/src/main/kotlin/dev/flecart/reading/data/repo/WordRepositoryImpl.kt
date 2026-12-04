package dev.flecart.reading.data.repo

import androidx.room.withTransaction
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.WordEntity
import dev.flecart.reading.model.WordStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class WordRepositoryImpl internal constructor(
    private val db: AppDatabase,
    private val clock: () -> Long,
    /** Distinct simplified headwords with hsk_level <= the argument (backed by the dictionary in production). */
    private val hskHeadwords: suspend (maxLevel: Int) -> Collection<String>,
) : WordRepository {

    constructor(db: AppDatabase, clock: () -> Long = System::currentTimeMillis) :
        this(db, clock, { throw IllegalStateException("WordRepositoryImpl was built without a dictionary") })

    private val dao = db.words()

    override fun statuses(): Flow<Map<String, WordStatus>> =
        dao.all().map { rows -> rows.associate { it.word to it.status.toWordStatus() } }

    override suspend fun status(word: String): WordStatus = dao.word(word)?.status?.toWordStatus() ?: WordStatus.NEW

    override suspend fun setStatus(word: String, status: WordStatus) {
        val now = clock()
        db.withTransaction {
            dao.insertIgnore(WordEntity(word = word, status = status.name, updatedAtMillis = now))
            dao.setStatus(word, status.name, now)
        }
    }

    override suspend fun recordLookup(word: String, sentence: String?, bookId: Long?) {
        val now = clock()
        db.withTransaction {
            dao.insertIgnore(WordEntity(word = word, status = WordStatus.NEW.name, updatedAtMillis = now))
            dao.recordLookup(word, sentence, bookId, now)
        }
    }

    override suspend fun recordEncounters(words: Collection<String>) {
        if (words.isEmpty()) return
        val now = clock()
        db.withTransaction {
            for (w in words) {
                if (w.isEmpty()) continue
                dao.insertIgnore(WordEntity(word = w, status = WordStatus.NEW.name, updatedAtMillis = now))
                dao.incrementEncounters(w, now)
            }
        }
    }

    override fun knownCount(): Flow<Int> = dao.countWithStatus(WordStatus.KNOWN.name)

    suspend fun info(word: String): WordInfo? =
        dao.word(word)?.let { WordInfo(it.word, it.status.toWordStatus(), it.encounters, it.lookups) }

    override suspend fun markHskLevelsKnown(maxLevel: Int): Int {
        if (maxLevel < 1) return 0
        val headwords = hskHeadwords(maxLevel).filter { it.isNotEmpty() }.distinct()
        if (headwords.isEmpty()) return 0
        val now = clock()
        // Absent -> KNOWN (insert) and NEW -> KNOWN (a NEW row from recordEncounters means "not yet judged",
        // same as absent). LEARNING/KNOWN/IGNORED rows are left untouched.
        return db.withTransaction {
            headwords.chunked(BATCH).sumOf { chunk ->
                val inserted = dao.insertAllIgnore(chunk.map { WordEntity(word = it, status = WordStatus.KNOWN.name, updatedAtMillis = now) })
                    .count { it != -1L }
                // Freshly inserted rows are already KNOWN, so they are not counted twice here.
                inserted + dao.setStatusWhere(chunk, WordStatus.NEW.name, WordStatus.KNOWN.name, now)
            }
        }
    }

    override suspend fun markNewAsKnown(words: Collection<String>): Int {
        val wanted = words.filter { it.isNotEmpty() }.distinct()
        if (wanted.isEmpty()) return 0
        val now = clock()
        return db.withTransaction {
            wanted.chunked(BATCH).sumOf { chunk ->
                val inserted = dao.insertAllIgnore(chunk.map { WordEntity(word = it, status = WordStatus.KNOWN.name, updatedAtMillis = now) })
                    .count { it != -1L }
                // Freshly inserted rows are already KNOWN, so they are not counted twice here.
                inserted + dao.setStatusWhere(chunk, WordStatus.NEW.name, WordStatus.KNOWN.name, now)
            }
        }
    }

    private companion object {
        /** Rows / bound parameters per statement (SQLite limit is 999 on older Android). */
        const val BATCH = 500
    }
}

internal fun String.toWordStatus(): WordStatus = runCatching { WordStatus.valueOf(this) }.getOrDefault(WordStatus.NEW)
