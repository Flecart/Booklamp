package dev.flecart.reading.data

import android.content.Context
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.repo.AiGateway
import dev.flecart.reading.data.repo.AiGatewayImpl
import dev.flecart.reading.data.repo.AiSettingsRepository
import dev.flecart.reading.data.repo.AiSettingsRepositoryImpl
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.BackupRepository
import dev.flecart.reading.data.repo.BackupRepositoryImpl
import dev.flecart.reading.data.repo.CardRepository
import dev.flecart.reading.data.repo.CardRepositoryImpl
import dev.flecart.reading.data.repo.DictionaryRepository
import dev.flecart.reading.data.repo.ExchangeRepository
import dev.flecart.reading.data.repo.ExchangeRepositoryImpl
import dev.flecart.reading.data.repo.SyncRepository
import dev.flecart.reading.data.repo.SyncRepositoryImpl
import dev.flecart.reading.data.repo.DictionaryRepositoryImpl
import dev.flecart.reading.data.repo.LibraryRepository
import dev.flecart.reading.data.repo.LibraryRepositoryImpl
import dev.flecart.reading.data.repo.TutorRepository
import dev.flecart.reading.data.repo.TutorRepositoryImpl
import dev.flecart.reading.data.repo.WordRepository
import dev.flecart.reading.data.repo.BookLexiconRepository
import dev.flecart.reading.data.repo.BookLexiconRepositoryImpl
import dev.flecart.reading.data.repo.WordRepositoryImpl

/** CONTRACT (frozen): builds the real graph (Room DB "reading.db", cedict.db asset, Keystore-backed settings). */
object DataModule {
    fun create(context: Context): AppGraph {
        val app = context.applicationContext
        val db = AppDatabase.build(app)
        val dictionary = DictionaryRepositoryImpl.fromAsset(app)
        val aiSettings = AiSettingsRepositoryImpl(app.getSharedPreferences(AiSettingsRepositoryImpl.PREFS_NAME, Context.MODE_PRIVATE))
        val ai = AiGatewayImpl.create(app, aiSettings)
        val library = LibraryRepositoryImpl(db, app.filesDir)
        val backup = BackupRepositoryImpl(
            db = db,
            dbFile = app.getDatabasePath(AppDatabase.NAME),
            prefs = { name -> app.getSharedPreferences(name, Context.MODE_PRIVATE) },
            prefsNames = BackupRepositoryImpl.DEFAULT_PREFS,
            closeDatabase = { db.close() },
        )
        val exchange = ExchangeRepositoryImpl(db, app.filesDir, library, backup, dictionary::lookupMany)
        val sync = SyncRepositoryImpl.create(app, exchange)
        return object : AppGraph {
            override val library: LibraryRepository = library
            override val dictionary: DictionaryRepository = dictionary
            override val words: WordRepository =
                WordRepositoryImpl(db, System::currentTimeMillis) { maxLevel -> dictionary.headwordsUpToHsk(maxLevel) }
            override val cards: CardRepository = CardRepositoryImpl(db)
            override val aiSettings: AiSettingsRepository = aiSettings
            override val ai: AiGateway = ai
            override val tutor: TutorRepository =
                TutorRepositoryImpl(db, app.getSharedPreferences(TutorRepositoryImpl.PREFS_NAME, Context.MODE_PRIVATE))
            override val backup: BackupRepository = backup
            override val bookLexicon: BookLexiconRepository = BookLexiconRepositoryImpl(db, dictionary, ai)
            override val exchange: ExchangeRepository = exchange
            override val sync: SyncRepository = sync
            override val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        }
    }
}
