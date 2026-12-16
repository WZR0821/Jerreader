package com.jerreader.android

import android.app.Application
import com.jerreader.android.backup.BackupDirectoryStore
import com.jerreader.android.backup.BackupPolicyStore
import com.jerreader.android.backup.LibraryBackupService
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.RoomLibraryRepository
import com.jerreader.android.usage.AIUsageRecording
import com.jerreader.android.usage.AIUsageRepository
import com.jerreader.android.usage.DeepSeekBalanceService
import com.jerreader.android.library.ImmutablePublicationStore
import com.jerreader.android.library.LibraryBookService
import com.jerreader.android.library.LibraryImportService
import com.jerreader.android.lexical.DefaultLexicalLookupService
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
    // Restore the reader surface on the graph warm-up path. Initializing
    // Compose and loading preferences in Application.onCreate delayed the
    // system's process-start acknowledgement on a cold device. A reader
    // cannot see the graph until the persisted value is ready.
    val graph: AppGraph by lazy {
        val surface = getSharedPreferences("reader.surface", MODE_PRIVATE)
        val blur = (surface.all["blur"] as? Int ?: 2).coerceIn(0, 3)
        com.jerreader.shared.ui.readerBlurLevel.value = blur
        AppGraph(this)
    }

    override fun onCreate() {
        super.onCreate()
        com.jerreader.shared.ui.JerreaderBackGestureRegistry.host = com.jerreader.android.ui.AndroidBackGesture
        // 2.10.0 (A6): the dependency graph (key store, Room, Readium environment) is
        // built here on a background thread, while the first activity loads its classes
        // and sets its window up, instead of all of it on the main thread inside
        // onCreate. `lazy` is synchronised, so the first reader of [graph] simply waits
        // for it; a failure here is not cached and runs again on whoever asks first.
        Thread({ runCatching { graph } }, "jerreader-graph-warmup").start()
    }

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
    val learningRecords = LearningRecordRepository(
        database.learningDao(), media = learningMedia, database = database,
        fsrs = com.jerreader.android.learning.FsrsReviewService(database.learningAiDao())
    )
    val readerRecords = ReaderRecordRepository(database.readerRecordDao())
    val translationSettings = AndroidTranslationSettingsStore(application)
    /** AI 用量 (2.9.0): each request sent is counted here, in the background; none of it goes into a backup. */
    val aiUsage = AIUsageRepository(database)
    /** DeepSeek's balance (2.9.0), asked at most every 30 seconds. */
    val deepSeekBalance = DeepSeekBalanceService()
    /** ECDICT and JMdict common words from the APK (2.2.3), opened on first lookup. */
    val bundledDictionaries = com.jerreader.android.lexical.BundledDictionaryStore.get(application)
    val offlineDictionary = com.jerreader.android.lexical.OfflineDictionaryPackageStore(application, bundledDictionaries)
    val localTranslationService = com.jerreader.android.translation.OnDeviceTranslationService(
        basicTranslation = com.jerreader.android.translation.BasicOfflineTranslation(offlineDictionary)::translate)
    val configuredTranslationService = ConfiguredTranslationService(translationSettings, localTranslationService)
    /** 翻译缓存上限 (2.10.0): the rows kept; the oldest by last use go first. */
    val translationCacheLimit = com.jerreader.android.translation.TranslationCacheLimitStore(application)
    val translationCache = TranslationCacheRepository(database.translationCacheDao(), maxEntries = { translationCacheLimit.maxEntries }, database = database)
    /** 读过的句子 (2.10.0): every translation a reader is shown is recorded here, in the background. */
    val learningAISettings = com.jerreader.android.learning.LearningAISettingsStore(application)
    internal val preparedOrders = com.jerreader.android.learning.PreparedSentenceOrders(application, learningAISettings)
    val readSentences = com.jerreader.android.learning.ReadSentenceRecorder(database.learningAiDao(),
        enabled = { learningAISettings.current().savesHistory },
        onComplete = { input, key -> prepareFromTap(input, key) })

    private suspend fun prepareFromTap(input: com.jerreader.android.learning.ReadSentenceInput, key: String) {
        preparedOrders.prepare(input, key, structuredAI)
    }
    /** 学习与 AI 设置 and 复习提醒 (2.10.0). */
    /** Typed so the translate page can pass its own provider for one request. */
    val cachedTranslationService = CachedTranslationService(
        configuredTranslationService,
        translationCache,
        translationSettings,
        readSentences
    )
    var translationService: TranslationService = cachedTranslationService
    /** 整页翻译's service (2.5.0); tests put `MockPageTranslationService` here. */
    var pageTranslationService: com.jerreader.shared.translation.PageTranslationService = configuredTranslationService
    /** Explicit online dictionary action. A miss must not trigger a paid AI explanation. */
    val lexicalLookupService = DefaultLexicalLookupService(offline = offlineDictionary)
    /** The word window's dictionary (2.10.0): offline only, never the network or the AI fallback. */
    val localLexicalLookupService = com.jerreader.android.lexical.LocalLexicalLookupService(offlineDictionary)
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
        learningMedia = learningMedia,
        learningAISettings = learningAISettings,
        screenshotComics = screenshotComicRecords
    )
    private val migration = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)
    val learningReady: kotlinx.coroutines.flow.StateFlow<Boolean?> = migration
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** The day's tokens, for the 每日用量上限 (2.10.0). */
    private val dailyUsage = com.jerreader.android.translation.AIDailyUsageSource { aiUsage.tokensOn() }
    /** 通用结构化调用口 (2.10.0): the learning functions send through it; the features come in batch 2. */
    val structuredAI = com.jerreader.android.translation.StructuredAIService(translationSettings, learningAISettings, dailyUsage, session = database.sessionDao())
    /** The port 点词对照 asks through; tests put a mock here (2.10.0). */
    var alignmentAI: com.jerreader.android.translation.StructuredAIPort = structuredAI
    /**
     * 本句义 (2.10.0 R3): the reader's word window asks this about a second after its answer shows; one plain-text call
     * (feature `explain`, an automatic trigger). Tests put a follower over a mock here.
     */
    var wordSenseFollower = com.jerreader.android.learning.WordSenseFollower(
        port = structuredAI,
        proactivity = { learningAISettings.current().proactivity },
        dailyLimit = { learningAISettings.current().dailyLimitOrNull },
        aiConfigured = { translationSettings.isAIFeatureConfigured() },
        tokensToday = { aiUsage.tokensOn() },
        permission = learningAISettings::sensePermission
    )
    /** 后台任务队列 (2.10.0): 整理 and 备题 wait here; their handlers are registered by the features (batch 2). */
    val learningTasks = com.jerreader.android.learning.LearningTaskQueue(
        store = com.jerreader.android.learning.LearningTaskStore(database.learningAiDao()),
        settings = learningAISettings,
        dailyUsage = dailyUsage,
        onUnmeteredNetwork = {
            runCatching {
                val manager = application.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                manager != null && manager.activeNetwork != null && !manager.isActiveNetworkMetered
            }.getOrDefault(false)
        }
    )

    /** JLPT levels by JMdict id (jlpt_levels.tsv) and the dictionaries' exam tags, for the level of a word (2.10.0). */
    val jlptLevels: com.jerreader.android.learning.JlptLevelTable by lazy {
        runCatching { com.jerreader.android.learning.JlptLevelTable.fromAssets(application) }
            .getOrDefault(com.jerreader.android.learning.JlptLevelTable(emptyMap()))
    }
    val learningLexicon: com.jerreader.android.learning.LearningLexicon by lazy {
        com.jerreader.android.learning.BundledLearningLexicon(bundledDictionaries, jlptLevels)
    }
    /** 点词切分 (2.10.0 R3): the word tables, built in the background; the translation window asks it which unit a tap selects. */
    val tapWords = com.jerreader.android.reader.TapWordService(application, applicationScope)
    val learningTaskRunner = com.jerreader.android.learning.LearningTaskRunner(learningTasks, applicationScope)
    /** 主动度三档 over the queue: the learning screens call it (batch 2 interface). */
    val learningAutomation = com.jerreader.android.learning.LearningAutomation(
        dao = database.learningAiDao(),
        queue = learningTasks,
        settings = learningAISettings,
        lastAutoDay = { application.getSharedPreferences("jerreader_learning", android.content.Context.MODE_PRIVATE).getString(AUTO_ORGANIZE_DAY, null) },
        setLastAutoDay = { application.getSharedPreferences("jerreader_learning", android.content.Context.MODE_PRIVATE).edit().putString(AUTO_ORGANIZE_DAY, it).apply() },
        onQueued = { learningTaskRunner.kick() }
    )
    /** 读过的句子的补入、上限和清理 (2.10.0). */
    val readSentenceMaintenance = com.jerreader.android.learning.ReadSentenceMaintenance(
        database.learningAiDao(), database.translationCacheDao(), database.learningDao(), links = database.sessionDao()
    )
    /** 每日复习提醒 (2.10.0): the notification, the alarm, the permission question and the test notification. */
    val reviewReminder = com.jerreader.android.learning.ReviewReminderScheduler(application)

    init {
        com.jerreader.android.learning.registerLearningTasks(
            learningTasks,
            organize = com.jerreader.android.learning.OrganizeTaskHandler(
                database.learningAiDao(), structuredAI, learningAISettings, learningLexicon,
                needsGrading = { trigger -> learningAutomation.gradeWaiting(trigger) },
                bookExists = { id -> repository.book(id) != null }
            ),
            grading = com.jerreader.android.learning.GradingTaskHandler(database.learningAiDao(), structuredAI),
            quiz = com.jerreader.android.learning.QuizPrepareTaskHandler(
                database.learningAiDao(), structuredAI, database = database,
                sourceRows = com.jerreader.android.learning.QuizSources(database)::seeds
            )
        )
        AIUsageRecording.sink = aiUsage
        AIUsageRecording.repository = aiUsage
        AIUsageRecording.balance = deepSeekBalance
        // 2.9.0: the lines of the AI 用量 are kept 30 days; the daily totals stay.
        applicationScope.launch { runCatching { aiUsage.pruneOldEvents() } }
        // 2.10.0 R3: build the tap-word tables a little after launch (the first translation window starts it earlier).
        applicationScope.launch { kotlinx.coroutines.delay(3000); tapWords.ensureStarted() }
        // Only release the learning UI and automatic backup after the upgrade transaction commits.
        applicationScope.launch {
            try {
                com.jerreader.android.learning.upgradeLearning(database)
                learningTasks.recoverInterrupted()
                com.jerreader.android.learning.LegacyReviewMigration(database.learningDao(), database.learningAiDao()).run()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                migration.value = false
                android.util.Log.e("Jerreader", "Learning data unavailable at startup")
                return@launch
            }
            migration.value = true
            val flags = application.getSharedPreferences("jerreader_learning", android.content.Context.MODE_PRIVATE)
            if (learningAISettings.current().savesHistory && !flags.getBoolean(SENTENCE_BACKFILL_FLAG, false)) {
                runCatching { readSentenceMaintenance.backfillFromTranslationCache() }.onSuccess {
                    flags.edit().putBoolean(SENTENCE_BACKFILL_FLAG, true).apply()
                }
            }
            runCatching { readSentenceMaintenance.trimToLimit() }
            runCatching { translationCache.trimToLimit() }
            runCatching { reviewReminder.apply(learningAISettings.current()) }
        }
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
        const val SENTENCE_BACKFILL_FLAG = "learning.sentenceBackfill.v1"
        const val AUTO_ORGANIZE_DAY = "learning.autoOrganizeDay"
    }
}
