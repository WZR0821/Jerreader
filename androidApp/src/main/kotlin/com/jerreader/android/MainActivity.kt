package com.jerreader.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jerreader.android.reader.ReaderActivity
import com.jerreader.android.ui.AndroidAppTab
import com.jerreader.android.ui.AppNavigationBar
import com.jerreader.android.ui.SettingsRoute
import com.jerreader.android.ui.SettingsScreen
import com.jerreader.android.ui.testTranslationConnection
import com.jerreader.android.ui.translationSettingsActions
import com.jerreader.android.settings.AppThemeChoice
import com.jerreader.android.reader.encodeStoredReaderPreferences
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryShelfKind
import com.jerreader.android.library.ScreenshotComicImportScreen
import com.jerreader.android.library.ScreenshotComicImportViewModel
import com.jerreader.shared.ui.JerreaderLibraryApp
import com.jerreader.shared.ui.JerreaderTheme
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val graph: AppGraph
        get() = (application as JerreaderApplication).graph

    private val viewModel by viewModels<LibraryViewModel> {
        LibraryViewModel.factory(
            graph.repository,
            graph.importService,
            graph.bookService,
            graph.comicRepair,
            // 书籍 or 漫画, remembered between launches (2.5.0).
            shelfStorage = object : LibraryShelfKindStorage {
                override fun load(): LibraryShelfKind = graph.appSettings.libraryShelfKind()
                override fun save(kind: LibraryShelfKind) = graph.appSettings.updateLibraryShelfKind(kind)
            },
            // A regenerated comic's kept page translations go (2.5.0).
            comicPageTranslations = graph.comicPageTranslations
        )
    }

    /** 截图成册 (2.6.0): from the pick to the confirmation page and the shelf. */
    private val screenshotImport by viewModels<ScreenshotComicImportViewModel> {
        ScreenshotComicImportViewModel.factory(graph.screenshotComics)
    }

    /** 从相册选择截图: the system photo picker, several pictures, no media permission. */
    private val chooseScreenshotPhotos =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
            screenshotImport.begin(uris)
        }

    /** 从文件选择图片: several pictures from Files. */
    private val chooseScreenshotFiles =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            screenshotImport.begin(uris)
        }

    // The section and format the pick in progress was started for (2.5.0)
    // live in the view model's saved state: turning the phone or the system
    // ending the app while the picker is open keeps them.
    private val choosePublication =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val request = viewModel.takePendingImport()
            if (uri == null) return@registerForActivityResult
            if (request != null) viewModel.importPicked(uri, request) else viewModel.importPublication(uri)
        }

    /** The comic whose original EPUB is being picked for 从原 EPUB 重新生成 (2.2.2). */
    private var pendingComicRepairBookId: String? = null
    private val chooseComicRepairSource =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val bookId = pendingComicRepairBookId
            pendingComicRepairBookId = null
            if (uri != null && bookId != null) viewModel.prepareComicRepair(bookId, uri)
        }

    /** Counts the reader's requests to show 翻译与 AI (`EXTRA_OPEN_SETTINGS`). */
    private var translationSettingsRequests by mutableIntStateOf(0)

    /**
     * The word the reader's 上次见 opens in 学习 (`EXTRA_OPEN_LEARNING_WORD`,
     * 2.7.0), and how many such requests came: a new one shows its word even
     * when the 学习 tab is already open under the book.
     */
    private var learningWordKey by mutableStateOf<String?>(null)
    private var learningWordRequests by mutableIntStateOf(0)

    private fun requestLearningWord(intent: Intent?) {
        val key = intent?.getStringExtra(EXTRA_OPEN_LEARNING_WORD)?.takeIf { it.isNotBlank() } ?: return
        // Taken once: a rebuilt activity reads the same intent again.
        intent?.removeExtra(EXTRA_OPEN_LEARNING_WORD)
        learningWordKey = key
        learningWordRequests++
    }

    private var pendingCoverBookId: String? = null
    private var pendingCoverSelection: ((Uri) -> Unit)? = null
    private val chooseCover =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val bookId = pendingCoverBookId
            val selection = pendingCoverSelection
            pendingCoverBookId = null
            pendingCoverSelection = null
            if (uri != null) {
                if (selection != null) selection(uri)
                else if (bookId != null) viewModel.updateCover(bookId, uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestLearningWord(intent)

        // Automatic backup runs off the app's own scope so rotating the screen
        // or leaving the library cannot cancel an archive halfway through, and
        // it stays silent: a due backup must never interrupt reading.
        graph.applicationScope.launch {
            runCatching { graph.backupService.backupIfDue() }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 截图成册 done: the shelf says so, and a new comic opens.
                launch { screenshotImport.finished.collect { viewModel.screenshotComicFinished(it) } }
                viewModel.events.collect { event ->
                    when (event) {
                        is LibraryEvent.OpenBook -> openBook(event.bookId)
                    }
                }
            }
        }

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val libraryPrompt by viewModel.prompt.collectAsStateWithLifecycle()
            val translationPreferences by graph.translationSettings.preferences.collectAsStateWithLifecycle()
            val appPreferences by graph.appSettings.preferences.collectAsStateWithLifecycle()
            // 截图漫画 on the shelf (2.6.0): marked on the cover, never 从原 EPUB 重新生成.
            val screenshotComicIds by graph.screenshotComicRecords.ids.collectAsStateWithLifecycle()
            val opensTranslationSettings = intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)
            var selectedTab by rememberSaveable {
                mutableStateOf(
                    when {
                        opensTranslationSettings -> AndroidAppTab.SETTINGS
                        learningWordRequests > 0 -> AndroidAppTab.LEARNING
                        else -> AndroidAppTab.LIBRARY
                    }
                )
            }
            val tabStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            var settingsRoute by rememberSaveable {
                mutableStateOf(
                    if (opensTranslationSettings) SettingsRoute.TRANSLATION else SettingsRoute.ROOT
                )
            }
            // The reader's 翻译设置 button. This screen is normally still alive
            // under the book, so the request arrives through onNewIntent; the
            // start-up values above only cover a screen the system had to
            // rebuild. Until 2.0.1 the button closed the book and left the
            // reader on the shelf.
            LaunchedEffect(translationSettingsRequests) {
                if (translationSettingsRequests > 0) {
                    settingsRoute = SettingsRoute.TRANSLATION
                    selectedTab = AndroidAppTab.SETTINGS
                }
            }
            // The reader's 上次见 (2.7.0): the word's detail in 学习.
            LaunchedEffect(learningWordRequests) {
                if (learningWordRequests > 0) selectedTab = AndroidAppTab.LEARNING
            }

            // Secondary screens are Compose state, not activities, so back has to
            // unwind them explicitly. Without this, back from a settings sub-page
            // or from a non-library tab dropped straight to the launcher.
            BackHandler(enabled = selectedTab == AndroidAppTab.SETTINGS && settingsRoute != SettingsRoute.ROOT) {
                settingsRoute = SettingsRoute.ROOT
            }
            BackHandler(
                enabled = (selectedTab != AndroidAppTab.SETTINGS || settingsRoute == SettingsRoute.ROOT) &&
                    selectedTab != AndroidAppTab.LIBRARY
            ) { selectedTab = AndroidAppTab.LIBRARY }

            val bottomBar: @Composable () -> Unit = {
                AppNavigationBar(selectedTab) { tab ->
                    // 设置 opens on its home page: the route is dropped when
                    // the reader leaves the tab, and when the tab is tapped
                    // again. It used to outlive both, so after an hour in a
                    // book 设置 still showed whichever sub-page was open last.
                    if (selectedTab == AndroidAppTab.SETTINGS) {
                        settingsRoute = SettingsRoute.ROOT
                        // The route alone is not enough: the tab's saved state
                        // still holds whatever a sub-page had open (the
                        // provider being edited under AI 大模型, a notice, a
                        // scroll position) and hands it back the next time
                        // that page appears.
                        if (tab != AndroidAppTab.SETTINGS) {
                            tabStates.removeState(AndroidAppTab.SETTINGS.name)
                        }
                    }
                    selectedTab = tab
                }
            }

            JerreaderTheme(
                accent = appPreferences.theme,
                // 界面主题 → 外观模式 and 背景光晕.
                dark = appPreferences.appearanceMode.isDark(isSystemInDarkTheme()),
                backdropGlow = appPreferences.backdropGlow
            ) {
                com.jerreader.android.ui.JerreaderSystemBars()
                tabStates.SaveableStateProvider(selectedTab.name) { when (selectedTab) {
                    AndroidAppTab.LIBRARY -> JerreaderLibraryApp(
                        state = state,
                        onImport = { mimeTypes, request ->
                            if (request.choice == LibraryImportChoice.SCREENSHOTS) {
                                // 截图成册 (2.6.0): several pictures from Files.
                                runCatching { chooseScreenshotFiles.launch(arrayOf("image/*")) }
                            } else {
                                viewModel.beginPendingImport(request)
                                choosePublication.launch(mimeTypes.toTypedArray())
                            }
                        },
                        onImportPhotos = {
                            runCatching {
                                chooseScreenshotPhotos.launch(
                                    PickVisualMediaRequest.Builder()
                                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        .build()
                                )
                            }
                        },
                        onSelectShelf = viewModel::selectShelf,
                        onOpenBook = { openBook(it) },
                        // Opens the reader by scaling up from the tapped cover.
                        onOpenBookAt = { bookId, cover -> openBook(bookId, cover) },
                        // The shelf's date line ("11月19日 星期四") in local time.
                        utcOffsetMillisAt = { java.util.TimeZone.getDefault().getOffset(it) },
                        onDeleteBook = viewModel::deleteBook,
                        onRestoreBackup = {
                            settingsRoute = SettingsRoute.BACKUP_IMPORT
                            selectedTab = AndroidAppTab.SETTINGS
                        },
                        onDismissMessage = viewModel::clearMessage,
                        onChangeCover = { bookId ->
                            pendingCoverSelection = null
                            pendingCoverBookId = bookId
                            chooseCover.launch(arrayOf("image/*"))
                        },
                        onPickCover = { onPicked ->
                            pendingCoverBookId = null
                            pendingCoverSelection = { uri -> onPicked(uri.toString()) }
                            chooseCover.launch(arrayOf("image/*"))
                        },
                        coverDraftContent = { uri -> AndroidCoverDraft(uri) },
                        onSaveCover = { id, uri -> viewModel.updateCover(id, uri.toUri()) },
                        onUpdateSourceFormat = { id, sourceFormat, language ->
                            viewModel.updateSourceFormat(id, sourceFormat)
                            if (sourceFormat.equals(com.jerreader.shared.domain.BookFormat.COMIC_SOURCE_FORMAT, ignoreCase = true)) {
                                graph.comicStates.update(id) { existing ->
                                    if (existing.detectedDirection != null) existing
                                    else existing.copy(detectedDirection = com.jerreader.android.comic.ComicReadingDirection.fallback(language))
                                }
                            }
                        },
                        onUpdateBook = viewModel::updateBook,
                        onBatchUpdateBooks = { ids, category, series, language, tags ->
                            viewModel.updateBooks(
                                books = state.books.filter { it.id in ids },
                                category = category,
                                series = series,
                                language = language,
                                tags = tags
                            )
                        },
                        coverContent = { book ->
                            AndroidBookCover(book, isScreenshotComic = book.id.lowercase() in screenshotComicIds)
                        },
                        bottomBar = bottomBar,
                        // 从原 EPUB 重新生成 (2.2.2): only a comic made from an EPUB.
                        onRegenerateComic = { bookId ->
                            pendingComicRepairBookId = bookId
                            chooseComicRepairSource.launch(arrayOf("application/epub+zip"))
                        },
                        canRegenerateComic = { book ->
                            com.jerreader.android.library.ComicRepairService.canRegenerate(book) &&
                                book.id.lowercase() !in screenshotComicIds
                        },
                        // 本章还剩约 N 分钟 (2.1.0 §9): EPUB only, from where the
                        // reader last saw this chapter end.
                        chapterEstimate = { book ->
                            if (book.sourceFormat.equals("pdf", ignoreCase = true) ||
                                book.sourceFormat.equals(com.jerreader.shared.domain.BookFormat.COMIC_SOURCE_FORMAT, ignoreCase = true)
                            ) {
                                null
                            } else {
                                com.jerreader.shared.learning.ChapterTimeEstimatePolicy.text(
                                    readingSeconds = book.totalReadingSeconds,
                                    progression = book.lastReadProgress,
                                    chapterEnd = graph.appSettings.chapterEnd(book.id)
                                )
                            }
                        }
                    )

                    AndroidAppTab.LEARNING -> androidx.compose.runtime.key(learningWordRequests) {
                        com.jerreader.android.ui.LearningScreen(
                            graph = graph,
                            initialWordKey = learningWordKey,
                            onGoLibrary = { selectedTab = AndroidAppTab.LIBRARY },
                            bottomBar = bottomBar
                        )
                    }

                    AndroidAppTab.SETTINGS -> SettingsScreen(
                        graph = graph,
                        appPreferences = appPreferences,
                        route = settingsRoute,
                        onRouteChanged = { settingsRoute = it },
                        onThemeChanged = graph.appSettings::updateTheme,
                        onDefaultReaderChanged = { appearance ->
                            graph.appSettings.updateReaderAppearance(appearance)
                            if (appPreferences.applyReaderDefaultsToExistingBooks) {
                                val serialized = encodeStoredReaderPreferences(appearance)
                                graph.applicationScope.launch {
                                    state.books.forEach { book ->
                                        graph.repository.updatePreferences(book.id, serialized)
                                    }
                                }
                            }
                        },
                        onShowProgressChanged = graph.appSettings::updateShowReadingProgress,
                        onApplyDefaultsAutomaticallyChanged = { enabled ->
                            graph.appSettings.updateApplyReaderDefaultsToExistingBooks(enabled)
                            if (enabled) {
                                val serialized = encodeStoredReaderPreferences(
                                    appPreferences.defaultReaderAppearance
                                )
                                graph.applicationScope.launch {
                                    state.books.forEach { book ->
                                        graph.repository.updatePreferences(book.id, serialized)
                                    }
                                }
                            }
                        },
                        onApplyDefaultsToExistingBooks = {
                            val serialized = encodeStoredReaderPreferences(
                                appPreferences.defaultReaderAppearance
                            )
                            graph.applicationScope.launch {
                                state.books.forEach { book ->
                                    graph.repository.updatePreferences(book.id, serialized)
                                }
                            }
                        },
                        preferences = translationPreferences,
                        backendToken = graph.translationSettings.backendAccessToken(),
                        actions = remember(graph) { translationSettingsActions(graph.translationSettings) },
                        onTestConnection = { testTranslationConnection(graph, translationPreferences) },
                        bottomBar = bottomBar,
                        bookCount = state.books.size
                    )
                } }
                libraryPrompt?.let { prompt -> LibraryPromptDialog(prompt) }
                // 截图成册 (2.6.0) over everything while it runs.
                ScreenshotComicImportScreen(screenshotImport)
            }
        }
        handleIncomingPublication(intent)
    }

    /** The shelf's questions about a comic import or rebuild (2.2.2), worded as on iOS. */
    @Composable
    private fun LibraryPromptDialog(prompt: LibraryPrompt) {
        when (prompt) {
            is LibraryPrompt.OpenOriginalLayout -> androidx.compose.material3.AlertDialog(
                onDismissRequest = viewModel::dismissPrompt,
                title = { Text(prompt.title) },
                text = { Text(prompt.message) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { viewModel.openOriginalLayout(prompt) }) {
                        Text("用原版打开")
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = viewModel::dismissPrompt) { Text("取消") }
                }
            )
            is LibraryPrompt.ConfirmComicRepair -> androidx.compose.material3.AlertDialog(
                // Dismissing is 取消: the new copy is deleted.
                onDismissRequest = { viewModel.cancelComicRepair(prompt) },
                title = { Text(prompt.title) },
                text = { Text(prompt.message) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { viewModel.confirmComicRepair(prompt) }) {
                        Text("重新生成")
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { viewModel.cancelComicRepair(prompt) }) {
                        Text("取消")
                    }
                }
            )
            is LibraryPrompt.Notice -> androidx.compose.material3.AlertDialog(
                onDismissRequest = viewModel::dismissPrompt,
                title = { Text(prompt.title) },
                text = { Text(prompt.message) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = viewModel::dismissPrompt) { Text("好") }
                }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        // Back from a reader an import opened: its notice shows now (2.5.0).
        viewModel.shelfResumed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) translationSettingsRequests++
        requestLearningWord(intent)
        handleIncomingPublication(intent)
    }

    private fun handleIncomingPublication(intent: Intent?) {
        val source = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            // "分享到读鼠" from a browser, mail client or cloud drive.
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(
                intent,
                Intent.EXTRA_STREAM,
                Uri::class.java
            )
            else -> null
        }
        source?.let { viewModel.importPublication(it) }
    }

    /**
     * Opens the reader. With [cover] (the tapped cover in window pixels) the
     * reader scales up from it, the Android counterpart of the iOS zoom
     * transition; without it the system's default activity animation runs.
     */
    private fun openBook(bookId: String, cover: androidx.compose.ui.geometry.Rect? = null) {
        lifecycleScope.launch {
            val book = graph.repository.book(bookId)
            val options = cover?.takeIf { it.width >= 1f && it.height >= 1f }?.let {
                androidx.core.app.ActivityOptionsCompat.makeScaleUpAnimation(
                    window.decorView,
                    it.left.roundToInt(),
                    it.top.roundToInt(),
                    it.width.roundToInt(),
                    it.height.roundToInt()
                ).toBundle()
            }
            viewModel.readerOpened()
            // A comic opens in its own reader (2.2.0).
            if (book?.sourceFormat == com.jerreader.shared.domain.BookFormat.COMIC_SOURCE_FORMAT) {
                startActivity(
                    Intent(this@MainActivity, com.jerreader.android.comic.ComicReaderActivity::class.java)
                        .putExtra(com.jerreader.android.comic.ComicReaderActivity.EXTRA_BOOK_ID, bookId),
                    options
                )
                return@launch
            }
            startActivity(
                Intent(this@MainActivity, ReaderActivity::class.java)
                    .putExtra(ReaderActivity.EXTRA_BOOK_ID, bookId)
                    .putExtra(ReaderActivity.EXTRA_SOURCE_FORMAT, book?.sourceFormat),
                options
            )
        }
    }

    @Composable
    private fun AndroidBookCover(book: LibraryBook, isScreenshotComic: Boolean = false) {
        val fileName = book.coverFileName
        val cover by produceState<Pair<String?, android.graphics.Bitmap?>?>(null, fileName) {
            val bitmap = fileName?.let { com.jerreader.android.library.BookCoverCache.load(graph.publicationStore.resolveCover(it)) }
            value = fileName to bitmap
        }

        val bitmap = cover?.takeIf { it.first == fileName }?.second
        Box(Modifier.fillMaxSize()) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "${book.title}封面",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                com.jerreader.shared.ui.JerreaderBookPlaceholder(book)
            }
            if (isScreenshotComic) {
                // 截图漫画 (2.6.0): a small mark on the cover's corner.
                Text(
                    "截图",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .background(Color.Black.copy(alpha = 0.58f), androidx.compose.foundation.shape.RoundedCornerShape(5.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                        .semantics { contentDescription = "截图漫画" }
                )
            }
        }
    }

    /** Decode a bounded preview; picking or cancelling never modifies the stored cover. */
    @Composable
    private fun AndroidCoverDraft(source: String) {
        val preview by produceState<Pair<String, android.graphics.Bitmap?>?>(null, source) {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val uri = source.toUri()
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                    check(bounds.outWidth > 0 && bounds.outHeight > 0)
                    var sample = 1
                    while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 768) sample *= 2
                    val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                    contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, options) }
                }.getOrNull()
            }
            value = source to bitmap
        }
        val bitmap = preview?.takeIf { it.first == source }?.second
        if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = "待保存的新封面",
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(if (preview?.first == source) "无法预览所选图片，请重新选择。" else "正在准备封面…",
            style = MaterialTheme.typography.labelMedium)
    }

    companion object {
        const val EXTRA_OPEN_SETTINGS = "com.jerreader.android.OPEN_SETTINGS"

        /** String extra: a word's `lookupKey`; 学习 opens on that word's detail (2.7.0, the reader card's 上次见). */
        const val EXTRA_OPEN_LEARNING_WORD = "com.jerreader.android.OPEN_LEARNING_WORD"
    }
}
