package dev.flecart.reading.data.repo

import androidx.room.withTransaction
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.WordEntity
import dev.flecart.reading.model.WordStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class WordRepositoryImpl(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) : WordRepository {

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

    override suspend fun markHskLevelsKnown(maxLevel: Int): Int = TODO("Wave 3: data agent (needs dictionary)")
    override suspend fun markNewAsKnown(words: Collection<String>): Int = TODO("Wave 3: data agent")
}

internal fun String.toWordStatus(): WordStatus = runCatching { WordStatus.valueOf(this) }.getOrDefault(WordStatus.NEW)
