package com.jerreader.android.learning

import android.os.Bundle
import com.jerreader.android.translation.MockStructuredAI
import com.jerreader.shared.ai.AITask
import com.jerreader.shared.ai.AITaskStatus
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.QuizAuthorPrompt
import com.jerreader.shared.translation.ReadingOrigin
import org.json.JSONObject
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.lifecycleScope
import androidx.room.Room
import com.jerreader.android.AppGraph
import com.jerreader.android.data.*
import com.jerreader.android.ui.*
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.ui.JerreaderTheme
import com.jerreader.shared.ui.JerreaderAccent
import com.jerreader.shared.ui.jerreaderCanvasBackground
import kotlinx.coroutines.launch

/** Debug-only, unexported activity. Only a named replay test uses an isolated on-disk store. */
class LearningUiFixtureActivity : ComponentActivity() {
    private var coverSelection: ((String) -> Unit)? = null
    private var fixtureGraph: AppGraph? = null

    suspend fun suggestionState(label: String): String? {
        val dao = checkNotNull(fixtureGraph).database.learningAiDao()
        for (status in listOf("suggested", "accepted", "dismissed")) {
            if (dao.itemsByStatus(status).any { it.surface == label || it.canonical == label }) return status
        }
        return null
    }

    suspend fun managedWordState(surface: String) = checkNotNull(fixtureGraph).database.learningDao()
        .allWords().single { it.surfaceForm == surface && it.isFavorite }.let { WordReviewCodec.decode(it.reviewJson) }

    suspend fun manualLearningTaskIds(): Set<String> =
        checkNotNull(fixtureGraph).database.learningAiDao().allTasks().filterNot { it.auto }.map { it.id }.toSet()

    private val cropNames = mutableListOf<String>()
    private val chooseCover = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val selected = coverSelection
        coverSelection = null
        if (uri != null) selected?.invoke(uri.toString())
    }
    /** The test APK supplies local, recorded answers. Only the in-memory fixture sees them. */
    private suspend fun seedReplay(db: JerreaderDatabase, replay: JSONObject) = with(LearningUiFixtureSeed) {
        val now = System.currentTimeMillis()
        db.bookDao().insert(BookEntity(id = BOOK_ID, title = BOOK_TITLE, author = "Jerreader", language = "ja",
            publicationFileName = "replay.epub", coverFileName = null, fingerprint = "replay",
            fileSize = 0, publicationLastModified = 0, importedAtEpochMillis = now,
            lastOpenedAtEpochMillis = now, locatorJson = null, preferencesJson = null))
        val rows = replay.getJSONArray("rows")
        val dao = db.learningAiDao()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val text = row.getString("source")
            val result = row.getString("translation")
            val stamp = now - i * 1000L
            db.translationCacheDao().upsert(TranslationCacheEntity("replay-" + i, text, "JAPANESE",
                "CHINESE_SIMPLIFIED", "offline", result, "offline", stamp, stamp))
            ReadSentenceRecorder(dao, clock = { stamp }).write(ReadSentenceInput(
                ReadingOrigin(BOOK_ID, BOOK_TITLE, locatorJson = BOOK_LOCATOR), text, result,
                LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "offline"))
        }
        val ai = MockStructuredAI { if (it.system == QuizAuthorPrompt.AUDIT) null else replay.getString("raw") }
        val payload = """{"count":10,"prepared":true,"scope":{"type":"word_meaning"}}"""
        val task = AITask("replay", "quiz_prepare", "offline", AITrigger.Manual, payload, AITaskStatus.Running,
            1, now, now, lastError = null)
        val worker = QuizPrepareTaskHandler(dao, ai, sourceRows = QuizSources(db)::seeds, database = db)
        check(worker.handle(task).success)
        check(dao.allQuizQuestions().size == replay.getJSONArray("accepted").length())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Match the production activity, including the system bar appearance
        // inherited from the platform when this window attaches.
        // Set the initial navigation style before the decor attaches. The app
        // palette can be dark even when the device configuration is light.
        val night = intent.getBooleanExtra("dark", false) || intent.getBooleanExtra("large", false)
        if (night) enableEdgeToEdge(navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        else enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Keep the production dialog layers and gestures. An absent synthetic provider
        // exercises the recoverable browser error without requesting access to user files.
        if (intent.hasExtra("sheetProbe")) {
            val folder = androidx.lifecycle.ViewModelProvider(this,
                com.jerreader.android.library.ImportFolderViewModel.factory(contentResolver))[
                com.jerreader.android.library.ImportFolderViewModel::class.java]
            setContent {
                JerreaderTheme(accent = JerreaderAccent.NATIVE, dark = false, backdropGlow = false) {
                    if (intent.getStringExtra("sheetProbe") == "saving") {
                        com.jerreader.shared.ui.JerreaderSheetDialog(
                            title = "编辑页面", onDismiss = { finish() }, allowMedium = false,
                            leadingLabel = "取消", actionLabel = "应用", onAction = { finish() },
                            actionEnabled = false, canDismiss = false
                        ) {
                            androidx.compose.material3.Text("正在处理副本…", androidx.compose.ui.Modifier.fillMaxSize())
                        }
                    } else {
                        com.jerreader.shared.ui.BookImportOptionsSheet(
                            shelf = com.jerreader.shared.library.LibraryShelfKind.BOOKS,
                            isImporting = false, onDismiss = { finish() }, onChooseFile = { _, _ -> },
                            initialDirectoryMode = { true },
                            onChooseFolder = { request ->
                                folder.open(android.net.Uri.parse("content://com.jerreader.fixture.invalid/tree/offline"), request)
                            }
                        )
                        com.jerreader.android.library.ImportFolderScreen(folder, onChangeFolder = {}, onPick = {})
                    }
                }
            }
            return
        }
        // The application's background warmup also installs a process-wide usage sink.
        // Finish that one first, so the fixture retains the in-memory sink it installs.
        (application as com.jerreader.android.JerreaderApplication).graph
        val run = intent.getStringExtra("replayStore")?.let { java.util.UUID.fromString(it) }
        val db = if (run == null) Room.inMemoryDatabaseBuilder(this, JerreaderDatabase::class.java).build()
            else Room.databaseBuilder(this, JerreaderDatabase::class.java, "quiz-" + run + ".db").build()
        val graph = AppGraph(application, db)
        fixtureGraph = graph
        openedSources.clear()
        lifecycleScope.launch {
            // The U6 reader has already loaded its offline dictionary before
            // opening the sheet. A standalone fixture starts in a cold process.
            if (intent.getBooleanExtra("contextual", false) && intent.hasExtra("wordContext")) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    graph.offlineDictionary.japaneseChinese
                }
            }
            // The lookup sheet and the AI pages run on their own: with the learning seed behind them,
            // 食べる would already be in the notebook and the sheet would offer 取消收藏 first.
            val seeded = !intent.getBooleanExtra("empty", false) &&
                !intent.getBooleanExtra("contextual", false) && !intent.getBooleanExtra("aiModels", false)
            if (intent.getBooleanExtra("cachePractice", false)) {
                val cache = TranslationCacheEntity("t", "雨がやんだ。", "JAPANESE", "CHINESE_SIMPLIFIED",
                    "offline", "雨停了。", "offline", 100, 200)
                db.translationCacheDao().upsert(cache)
                if (intent.getBooleanExtra("cachePaging", false)) {
                    for (index in 1..5) db.translationCacheDao().upsert(cache.copy(cacheKey = "page$index",
                        normalizedSourceText = "雨がやんだ。$index", translatedText = "雨停了。$index", lastAccessedAtEpochMillis = 200L - index))
                }
                db.translationCacheDao().upsert(cache.copy(cacheKey = "e", translatedText = "讲解", serviceNamespace = "offline|explain|v1", lastAccessedAtEpochMillis = 300))
            }
            val replay = intent.getStringExtra("quizReplay")
            if (replay != null) {
                check(!seeded)
                seedReplay(db, JSONObject(replay))
            }
            if (intent.getBooleanExtra("replayLookup", false) && run != null) {
                check(!seeded && replay == null)
                val row = db.learningDao().allWords().single { it.isFavorite }
                check(row.lemma == "任せる" && WordReviewCodec.decode(row.reviewJson).answers.isNotEmpty())
                check(graph.learningRecords.reviewCounts().due == 0)
                val hit = checkNotNull(graph.bundledDictionaries.lookupJapanese("任せて", row.sentenceContext))
                // Simulate the previous encounter being yesterday, never change the device clock.
                db.learningDao().upsertWord(row.copy(lastLookedUpAtEpochMillis = System.currentTimeMillis() - 86_400_000L))
                val again = graph.learningRecords.recordLookupWithFeedback(hit, row.sourceBookId, row.sourceBookTitle)
                check(again.relookupApplied && again.record.lookupKey == row.lookupKey)
                check(graph.learningRecords.reviewCounts().due == 1)
            }
            if (seeded || replay != null) {
                // The books here are not publications: 回到原文 and 继续读 are answered by this hook and
                // written to [openedSources] instead of starting a reader (see learningSourceOpener).
                learningSourceOpener = { _, _, bookId, locator, region ->
                    if (graph.repository.book(bookId) == null) {
                        false
                    } else {
                        openedSources += LearningOpenedSource(bookId, locator, region)
                        true
                    }
                }
            }
            if (seeded) {
                cropNames += LearningUiFixtureSeed.seed(
                    graph, db, System.currentTimeMillis(), intent.getIntExtra("wordCount", 1).coerceIn(1, 2000), longCards = intent.getBooleanExtra("longCards", false),
                    stress = intent.getStringExtra("reviewStress")
                )
                if (intent.getBooleanExtra("storeMany", false)) {
                    val original = requireNotNull(db.bookDao().findById(LearningUiFixtureSeed.BOOK_ID))
                    val titles = listOf("银河铁道之夜", "山月记", "坊っちゃん", "风之又三郎", "雪国", "浮云",
                        "草枕", "竹取物语", "故乡", "月光下", "海边来信", "林间手记", "旅途", "夜行", "春天的河流")
                    if (intent.getBooleanExtra("storeComics", false)) {
                        val comic = requireNotNull(db.bookDao().findById(LearningUiFixtureSeed.COMIC_ID))
                        listOf("夏日信箱", "风的颜色", "夜班列车", "海边小镇", "山间邮局", "雪国日记", "月光船", "雨后").forEachIndexed { i, title ->
                            db.bookDao().insert(comic.copy(id = "comic-$i", title = title,
                                publicationFileName = "fixture-$i.cbz", fingerprint = "comic-$i",
                                sourceFingerprint = "source-comic-$i",
                                importedAtEpochMillis = comic.importedAtEpochMillis - 86_400_000L - 1000L * (i + 1),
                                lastOpenedAtEpochMillis = null, lastReadProgress = 0.0, activityJson = null))
                        }
                    }
                    val count = if (intent.getBooleanExtra("store300", false)) 299 else titles.size
                    repeat(count) { index ->
                        val title = titles.getOrNull(index) ?: (titles[index % titles.size] + " · " + (index + 1))
                        db.bookDao().insert(original.copy(id = "shelf-$index", title = title, author = "样书",
                            publicationFileName = "fixture-$index.epub", fingerprint = "shelf-$index",
                            sourceFingerprint = "source-shelf-$index",
                            importedAtEpochMillis = original.importedAtEpochMillis - 86_400_000L - 1000L * (index + 1),
                            lastOpenedAtEpochMillis = null, lastReadProgress = 0.0, activityJson = null))
                    }
                }
            }
            if (intent.getBooleanExtra("locations", false)) {
                with(LearningUiFixtureSeed) {
                    for (comic in listOf(false, true)) {
                        val id = if (comic) COMIC_ID else BOOK_ID
                        db.learningAiDao().insertSentenceIgnoringExisting(com.jerreader.android.data.ReadSentenceEntity(
                            "s-$id", "cache-$id", id, if (comic) COMIC_TITLE else BOOK_TITLE, if (comic) "comic" else "book", "card",
                            "雨がやんだ。", "雨停了。", "ja", "zh-Hans", "offline", if (comic) COMIC_LOCATOR else BOOK_LOCATOR,
                            if (comic) 2 else null, if (comic) REGION else null, null, 1, 1, 1, false, null))
                    }
                    val dao = db.learningDao()
                    val sentence = requireNotNull(dao.translationFavorite("ui-sentence"))
                    dao.upsertTranslationFavorite(sentence.copy(sourceText = "駅を出た。\n橋を渡った。\n森を抜けた。\n丘を登った。\nやっと海が見えた。",
                        translatedText = "出站过桥，穿过树林，爬上山坡，终于看见了海。", practiceJson = null))
                    val word = requireNotNull(dao.word(key("躊躇う")))
                    dao.upsertWord(word.copy(aiAnalysis = "动词原形在这里表示犹豫。", sentenceContext = "決断を躊躇う。"))
                }
            }
            if (intent.getBooleanExtra("answerNote", false)) {
                val ai = db.learningAiDao()
                ai.insertQuizSetsIgnoringExisting(listOf(com.jerreader.android.data.QuizSetEntity(
                    "notes", 1, "{}", "done", 1, false, null, null, 2)))
                val payload = """{"prompt":"本句中読む的含义","sentence":"毎日、日本語の本を読む。","options":["读","写"],"answer":0}"""
                ai.insertQuizQuestionsIgnoringExisting(listOf(com.jerreader.android.data.QuizQuestionEntity(
                    "q", "notes", 0, "word_meaning", "sentence|ui-sentence", "favorite:ui-sentence", payload, "hash", "answered", 1)))
                ai.insertQuizAnswersIgnoringExisting(listOf(com.jerreader.android.data.QuizAnswerEntity(
                    "a", "q", "notes", 2, false, false, "unknown", null, 1, "阅读动词的用法", "我的笔记 #focus")))
            }
            setContent {
                val density = LocalDensity.current
                val large = intent.getBooleanExtra("large", false)
                val opaque = intent.getBooleanExtra("storeOpaque", false)
                CompositionLocalProvider(
                    com.jerreader.shared.ui.LocalJerreaderReduceMotion provides
                        intent.getBooleanExtra("storeReduced", false),
                    LocalDensity provides Density(density.density, if (large) 1.5f else 1f),
                    com.jerreader.shared.ui.LocalGlassLevelOverride provides
                        if (opaque) com.jerreader.shared.ui.GlassLevel.Opaque else null
                ) {
                    JerreaderTheme(accent = JerreaderAccent.valueOf(intent.getStringExtra("storeChoice") ?: "OCEAN"),
                        dark = large || intent.getBooleanExtra("dark", false),
                        backdropGlow = intent.getBooleanExtra("storeTexture", true)) {
                        JerreaderSystemBars()
                        if (intent.hasExtra("storeBackgroundOnly")) {
                            Box(androidx.compose.ui.Modifier.fillMaxSize()
                                .jerreaderCanvasBackground(home = intent.getBooleanExtra("storeBackgroundOnly", false)))
                        } else if (intent.getBooleanExtra("contextual", false)) {
                            ContextualLookupSheet(
                                input = ContextualLookupInput(
                                    intent.getStringExtra("word") ?: "食べました",
                                    intent.getStringExtra("wordContext") ?: "昨日、家でご飯を食べました。",
                                    LanguageCode.JAPANESE
                                ),
                                dictionary = { graph.offlineDictionary.japaneseChinese },
                                lookup = com.jerreader.shared.lexical.MockLexicalLookupService(),
                                bundledJapanese = if (intent.getBooleanExtra("bundledEntry", false)) {
                                    { word, context -> graph.offlineDictionary.bundledJapanese(word, context) }
                                } else null,
                                explanationService = if (intent.getBooleanExtra("bundledEntry", false)) null
                                else object : com.jerreader.shared.translation.ContextExplanationService {
                                    override suspend fun explain(request: com.jerreader.shared.translation.ContextExplanationRequest) =
                                        com.jerreader.shared.translation.ContextExplanationResult("这是离线测试的语境建议：原句描述已经发生的动作。", "ui-mock")
                                },
                                onRecord = { value ->
                                    check(!intent.getBooleanExtra("failSave", false)) { "Mock persistence failure" }
                                    graph.learningRecords.recordLookup(value, "ui-book", "中日阅读练习")
                                },
                                onAnalysis = { snapshot, result -> graph.learningRecords.updateContextualAnalysis(snapshot, result) },
                                onFavorite = { snapshot, favorite -> graph.learningRecords.setContextualFavorite(snapshot.lookupKey, favorite) },
                                onDismiss = { finish() })
                        } else if (intent.getBooleanExtra("aiModels", false)) {
                            // The AI 大模型 pages on their own settings and a
                            // key store in memory; requests never leave the device.
                            val store = androidx.compose.runtime.remember {
                                this@LearningUiFixtureActivity.deleteSharedPreferences(FIXTURE_AI_PREFERENCES)
                                com.jerreader.android.translation.AndroidTranslationSettingsStore(
                                    this@LearningUiFixtureActivity,
                                    FixtureKeyStore(),
                                    FIXTURE_AI_PREFERENCES
                                )
                            }
                            val requests = androidx.compose.runtime.remember {
                                AIProviderRequests(check = { 0.4 }, models = { _, _, _ -> listOf("mock-text-latest") })
                            }
                            AIModelsScreen(store, requests, backTitle = "设置", onBack = { finish() })
                        } else {
                            val fixtureTab = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(
                                when {
                                    intent.getBooleanExtra("themeTouch", false) -> AndroidAppTab.SETTINGS
                                    intent.getBooleanExtra("storeShelf", false) -> AndroidAppTab.LIBRARY
                                    else -> AndroidAppTab.LEARNING
                                }
                            ) }
                            val shelf by androidx.compose.runtime.remember(graph) { graph.repository.observeBooks() }.collectAsStateWithLifecycle(emptyList())
                            var searching by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                            val idle = androidx.compose.runtime.remember {
                                com.jerreader.shared.ui.DockIdle().apply {
                                    allowed = intent.getBooleanExtra("storeIdle", false)
                                }
                            }
                            val due by androidx.compose.runtime.produceState(0, graph) {
                                graph.database.invalidationTracker.createFlow("word_lookup_records", "translation_favorites")
                                    .collect { value = graph.learningRecords.reviewCounts().due }
                            }
                            val bar: @androidx.compose.runtime.Composable () -> Unit = {
                                AppNavigationBar(fixtureTab.value, search = { searching = true }, clock = idle, due = due) { if (it != AndroidAppTab.SETTINGS) fixtureTab.value = it }
                            }
                            // 2.10.0 R2 (R1-导入-1): stands in for the view model's answer to a file the system picker
                            // returned. The first pick is the wrong file (the page must stay and say why), the second a
                            // good one (the page closes); changing the format clears the reason, as the app does.
                            var importPicks by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
                            var importProblem by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
                            var importPageClosings by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
                            if (searching) {
                                com.jerreader.shared.ui.HomeBookSearch(shelf, { searching = false }, { searching = false }) {
                                    com.jerreader.shared.ui.JerreaderBookPlaceholder(it)
                                }
                            } else if (fixtureTab.value == AndroidAppTab.SETTINGS) {
                                // Isolate the touch-only dock fixture from the host keyboard. Use the real settings route.
                                val preferences by graph.appSettings.preferences.collectAsStateWithLifecycle()
                                val translation by graph.translationSettings.preferences.collectAsStateWithLifecycle()
                                val theme = JerreaderAccent.valueOf(intent.getStringExtra("storeChoice") ?: "OCEAN")
                                com.jerreader.android.ui.SettingsScreen(
                                    graph = graph, appPreferences = preferences.copy(theme = theme,
                                        appearanceMode = if (intent.getBooleanExtra("dark", false))
                                            com.jerreader.shared.ui.JerreaderAppearanceMode.DARK
                                        else com.jerreader.shared.ui.JerreaderAppearanceMode.LIGHT),
                                    route = com.jerreader.android.ui.SettingsRoute.THEME, onRouteChanged = { finish() },
                                    onThemeChanged = {}, onDefaultReaderChanged = {}, onShowProgressChanged = {},
                                    onApplyDefaultsAutomaticallyChanged = {}, onApplyDefaultsToExistingBooks = {},
                                    preferences = translation, backendToken = "",
                                    actions = com.jerreader.android.ui.translationSettingsActions(graph.translationSettings),
                                    onTestConnection = { null }, bottomBar = bar
                                )
                            } else if (fixtureTab.value == AndroidAppTab.LIBRARY) {
                                com.jerreader.shared.ui.JerreaderLibraryApp(
                                    state = com.jerreader.shared.ui.LibraryUiState(
                                        books = shelf, isLoading = false,
                                        importProblem = importProblem, importPageClosings = importPageClosings
                                    ),
                                    onImport = { _, _ ->
                                        if (importPicks++ == 0) importProblem = com.jerreader.shared.library.ImportFileCheck.mismatchMessage("epub")
                                        else { importProblem = null; importPageClosings++ }
                                    },
                                    onClearImportProblem = { importProblem = null },
                                    onOpenBook = {}, onDeleteBook = {}, bottomBar = bar,
                        spine = { book -> com.jerreader.android.library.SpineCache.load(book, graph.publicationStore, cacheDir) },
                        deskInfo = { book -> com.jerreader.android.ui.deskContent(graph, book) },
                        columnContent = { text, size, ink, box -> com.jerreader.android.ui.HomeColumn(text, size, ink, box) },
                        cropContent = { name, height ->
                            com.jerreader.android.ui.LearningCropImage(graph, name, maxHeight = height.dp)
                        },
                                    // Show the date line, as the app and iOS do.
                                    utcOffsetMillisAt = { java.util.TimeZone.getDefault().getOffset(it) },
                                    onPickCover = { selected -> coverSelection = selected; chooseCover.launch(arrayOf("image/*")) })
                            } else LearningScreen(
                                graph,
                                initialSection = intent.getStringExtra("section") ?: "today",
                                onGoLibrary = { fixtureTab.value = AndroidAppTab.LIBRARY },
                                bottomBar = bar
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        learningSourceOpener = null
        // The crops were written into the app's real learning_media folder: take them out again.
        fixtureGraph?.let { graph -> cropNames.forEach { graph.learningMedia.delete(it) } }
        cropNames.clear()
        super.onDestroy()
        if (intent.hasExtra("replayStore")) fixtureGraph?.database?.close()
    }

    companion object {
        /** What 回到原文 and 继续读 asked the reader to open, oldest first; the tests read it. */
        val openedSources = java.util.concurrent.CopyOnWriteArrayList<LearningOpenedSource>()
    }
}

/** A request to open a book: the place (null: where the reader left off) and a comic balloon to outline. */
data class LearningOpenedSource(val bookId: String, val locatorJson: String?, val regionJson: String?)

private const val FIXTURE_AI_PREFERENCES = "fixture_ai_providers"

/** Keys for the AI 大模型 fixture, kept in memory only. */
private class FixtureKeyStore : com.jerreader.android.translation.TranslationCredentialStore {
    private val values = mutableMapOf<String, String>()

    override fun read(account: String): String? = values[account]

    override fun save(account: String, secret: String?) {
        if (secret == null) values.remove(account) else values[account] = secret
    }
}
