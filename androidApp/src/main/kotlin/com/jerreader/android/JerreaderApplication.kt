package com.jerreader.android

import android.app.Application
import com.jerreader.android.backup.BackupDirectoryStore
import com.jerreader.android.backup.BackupPolicyStore
import com.jerreader.android.backup.LibraryBackupService
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.RoomLibraryRepository
import com.jerreader.android.library.ImmutablePublicationStore
import com.jerreader.android.library.LibraryBookService
import com.jerreader.android.library.LibraryImportService
import com.jerreader.android.lexical.DefaultLexicalLookupService
import com.jerreader.android.lexical.ResilientLexicalLookupService
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.reader.ReaderRecordRepository
import com.jerreader.android.reader.ReadiumEnvironment
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.android.translation.ConfiguredTranslationService
import com.jerreader.android.translation.CachedTranslationService
import com.jerreader.android.translation.TranslationCacheRepository
import com.jerreader.android.speech.AndroidSpeechService
import com.jerreader.android.settings.AndroidAppSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.jerreader.shared.translation.TranslationService

class JerreaderApplication : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            com.jerreader.android.library.BookCoverCache.clear()
        }
    }
}

class AppGraph(application: Application, val database: JerreaderDatabase = JerreaderDatabase.build(application)) {
    val appSettings = AndroidAppSettingsStore(application)
    val repository = RoomLibraryRepository(database.bookDao(), database) { appSettings.preferences.value.growthEnabled }
    val publicationStore = ImmutablePublicationStore(application)
    val readium = ReadiumEnvironment(application)
    /** What the reader taught Jerreader about each comic (2.2.0). */
    val comicStates = com.jerreader.android.comic.ComicBookStateStore(application)
    val comicDefaults = com.jerreader.android.comic.ComicReaderDefaults(application)
    /** 整页翻译's translations (2.5.0): a cache in the app's own files, never beside a book. */
    val comicPageTranslations = com.jerreader.android.comic.ComicPageTranslationStore(application)
    val importService = LibraryImportService(publicationStore, readium, repository, comicStates)
    /** 从原 EPUB 重新生成 (2.2.2). */
    val comicRepair = com.jerreader.android.library.ComicRepairService(
        publicationStore,
        readium,
        database,
        repository,
        comicStates
    )
    /** 截图成册 (2.6.0): which comics are made of screenshots, with their bands and page fingerprints. */
    val screenshotComicRecords = com.jerreader.android.library.ScreenshotComicStore(application)
    val screenshotComics = com.jerreader.android.library.ScreenshotComicService(
        application,
        publicationStore,
        readium,
        repository,
        comicStates,
        screenshotComicRecords,
        comicRepair
    )
    val bookService = LibraryBookService(
        publicationStore,
        repository,
        application,
        onDeleted = { bookId ->
            appSettings.updateChapterEnd(bookId, null)
            comicStates.remove(bookId)
            comicPageTranslations.removeBook(bookId)
            screenshotComicRecords.remove(bookId)
        }
    )
    /** 2.7.0 comic crops of encounters and saved translations, `filesDir/learning_media`. */
    val learningMedia = com.jerreader.android.learning.LearningMediaStore(java.io.File(application.filesDir, "learning_media"))
    val learningRecords = LearningRecordRepository(database.learningDao(), media = learningMedia)
    val readerRecords = ReaderRecordRepository(database.readerRecordDao())
    val translationSettings = AndroidTranslationSettingsStore(application)
    /** ECDICT and JMdict common words from the APK (2.2.3), opened on first lookup. */
    val bundledDictionaries = com.jerreader.android.lexical.BundledDictionaryStore.get(application)
    val offlineDictionary = com.jerreader.android.lexical.OfflineDictionaryPackageStore(application, bundledDictionaries)
    val localTranslationService = com.jerreader.android.translation.OnDeviceTranslationService(
        basicTranslation = com.jerreader.android.translation.BasicOfflineTranslation(offlineDictionary)::translate)
    val configuredTranslationService = ConfiguredTranslationService(translationSettings, localTranslationService)
    val translationCache = TranslationCacheRepository(database.translationCacheDao())
    /** Typed so the translate page can pass its own provider for one request. */
    val cachedTranslationService = CachedTranslationService(
        configuredTranslationService,
        translationCache,
        translationSettings
    )
    var translationService: TranslationService = cachedTranslationService
    /** 整页翻译's service (2.5.0); tests put `MockPageTranslationService` here. */
    var pageTranslationService: com.jerreader.shared.translation.PageTranslationService = configuredTranslationService
    val lexicalLookupService = ResilientLexicalLookupService(
        DefaultLexicalLookupService(offline = offlineDictionary),
        translationService as com.jerreader.shared.translation.ContextExplanationService
    )
    val speechService = AndroidSpeechService(application)
    val backupDirectory = BackupDirectoryStore(application)
    val backupPolicy = BackupPolicyStore(application)
    val backupService = LibraryBackupService(
        context = application,
        database = database,
        publicationStore = publicationStore,
        appSettings = appSettings,
        translationSettings = translationSettings,
        directoryStore = backupDirectory,
        policyStore = backupPolicy,
        comicStates = comicStates,
        learningMedia = learningMedia
    )
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        // 2.7.0: the words recorded before it get one encounter each, once, in the background.
        val preferences = application.getSharedPreferences("jerreader_learning", android.content.Context.MODE_PRIVATE)
        if (!preferences.getBoolean(ENCOUNTER_BACKFILL_FLAG, false)) {
            applicationScope.launch {
                runCatching {
                    learningRecords.backfillEncountersFromWords { bookId ->
                        database.bookDao().findById(bookId)?.sourceFormat
                            .equals(com.jerreader.shared.domain.BookFormat.COMIC_SOURCE_FORMAT, ignoreCase = true)
                    }
                    preferences.edit().putBoolean(ENCOUNTER_BACKFILL_FLAG, true).apply()
                }
            }
        }
    }

    private companion object {
        const val ENCOUNTER_BACKFILL_FLAG = "learning.encounterBackfill.v1"
    }
}
