package dev.flecart.reading.data

import android.content.Context
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.repo.AiGateway
import dev.flecart.reading.data.repo.AiGatewayImpl
import dev.flecart.reading.data.repo.AiSettingsRepository
import dev.flecart.reading.data.repo.AiSettingsRepositoryImpl
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.BackupRepository
import dev.flecart.reading.data.repo.CardRepository
import dev.flecart.reading.data.repo.CardRepositoryImpl
import dev.flecart.reading.data.repo.DictionaryRepository
import dev.flecart.reading.data.repo.DictionaryRepositoryImpl
import dev.flecart.reading.data.repo.LibraryRepository
import dev.flecart.reading.data.repo.LibraryRepositoryImpl
import dev.flecart.reading.data.repo.TutorRepository
import dev.flecart.reading.data.repo.TutorRepositoryImpl
import dev.flecart.reading.data.repo.WordRepository
import dev.flecart.reading.data.repo.WordRepositoryImpl

/** CONTRACT (frozen): builds the real graph (Room DB "reading.db", cedict.db asset, Keystore-backed settings). */
object DataModule {
    fun create(context: Context): AppGraph {
        val app = context.applicationContext
        val db = AppDatabase.build(app)
        val aiSettings = AiSettingsRepositoryImpl(app.getSharedPreferences(AiSettingsRepositoryImpl.PREFS_NAME, Context.MODE_PRIVATE))
        return object : AppGraph {
            override val library: LibraryRepository = LibraryRepositoryImpl(db, app.filesDir)
            override val dictionary: DictionaryRepository = DictionaryRepositoryImpl.fromAsset(app)
            override val words: WordRepository = WordRepositoryImpl(db)
            override val cards: CardRepository = CardRepositoryImpl(db)
            override val aiSettings: AiSettingsRepository = aiSettings
            override val ai: AiGateway = AiGatewayImpl.create(app, aiSettings)
            override val tutor: TutorRepository =
                TutorRepositoryImpl(db, app.getSharedPreferences(TutorRepositoryImpl.PREFS_NAME, Context.MODE_PRIVATE))
            override val backup: BackupRepository = object : BackupRepository {
                override suspend fun export(out: java.io.OutputStream) = TODO("Wave 3: data agent")
                override suspend fun import(input: java.io.InputStream) = TODO("Wave 3: data agent")
            }
            override val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        }
    }
}
