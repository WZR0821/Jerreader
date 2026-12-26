package com.jerreader.android

import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.flowOn
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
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
import com.jerreader.android.ui.ReaderDefaultsApplyOutcome
import androidx.room.withTransaction
import com.jerreader.android.ui.testTranslationConnection
import com.jerreader.android.ui.translationSettingsActions
import com.jerreader.android.settings.AppThemeChoice
import com.jerreader.android.reader.encodeStoredReaderPreferences
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryShelfKind
import com.jerreader.android.library.FolderFile
import com.jerreader.android.library.ImportFolderScreen
import com.jerreader.android.library.ImportFolderViewModel
import com.jerreader.android.library.ScreenshotComicImportScreen
import com.jerreader.android.library.ScreenshotComicImportViewModel
import com.jerreader.android.library.ScreenshotComicPlanning
import com.jerreader.android.library.photoscan.PhotoScanCapture
import com.jerreader.android.library.photoscan.PhotoScanScreen
import com.jerreader.android.library.photoscan.PhotoScanSession
import com.jerreader.android.library.photoscan.PhotoScanViewModel
import com.jerreader.shared.ui.PhotoScanImportActions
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
    private val reduceHomeMotion = androidx.compose.runtime.mutableStateOf(false)
    private val dockIdle = com.jerreader.shared.ui.DockIdle()
    private var dockTouchY = 0f
    private var dockTouchX = 0f

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                dockTouchY = event.y
                dockTouchX = event.x
                dockIdle.held = true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (dockIdle.allowed && !dockIdle.reviewing && dockIdle.scrollable && !dockIdle.dragging &&
                    dockTouchY - event.y > maxOf(resources.displayMetrics.density * 26, kotlin.math.abs(event.x - dockTouchX))) {
                    dockIdle.small = true
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                dockIdle.held = false
                dockIdle.lastTouch++
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private val assistive by lazy { requireNotNull(getSystemService(android.view.accessibility.AccessibilityManager::class.java)) }
    private val assistiveObserver = android.view.accessibility.AccessibilityManager.AccessibilityStateChangeListener {
        updateDockPolicy()
    }
    private val explorationObserver = android.view.accessibility.AccessibilityManager.TouchExplorationStateChangeListener {
        updateDockPolicy()
    }
    private fun updateDockPolicy() {
        val config = resources.configuration
        val services = assistive.getEnabledAccessibilityServiceList(
            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )
        dockIdle.allowed = com.jerreader.android.ui.canCollapseDock(
            assistive.isTouchExplorationEnabled,
            config.keyboard == android.content.res.Configuration.KEYBOARD_QWERTY,
            services.map { it.feedbackType to it.flags }
        )
        if (!dockIdle.allowed) dockIdle.reset()
    }
    override fun onPause() {
        assistive.removeAccessibilityStateChangeListener(assistiveObserver)
        assistive.removeTouchExplorationStateChangeListener(explorationObserver)
        dockIdle.allowed = false
        dockIdle.held = false
        dockIdle.reset()
        super.onPause()
    }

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

    /** 从相册选择截图: the system photo picker, up to 100 pictures as on iOS, no media permission. */
    private val chooseScreenshotPhotos =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ScreenshotComicPlanning.MAX_PICTURES)) { uris ->
            screenshotImport.begin(uris)
        }

    /** 从文件选择图片: several pictures from Files. */
    private val chooseScreenshotFiles =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            screenshotImport.begin(uris)
        }

    /** 选择整个文件夹: read once, the permission is not kept. */
    private val chooseScreenshotFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) screenshotImport.beginFolder(uri)
        }

    /**
     * 拍照扫描 (2.10.0 R5): the photos, 校对照片 and 调整边框, from the camera or the album to the hand-over to
     * 截图成册 (above) that writes the comic. The session lives in this view model and only until the batch is
     * written or given up.
     */
    private val photoScan by viewModels<PhotoScanViewModel> {
        PhotoScanViewModel.factory { newPhotoScanSession() }
    }

    /**
     * 从相册选择: the system photo picker, up to 100 photos, no media permission. (The limit is the picker's own
     * maximum; where the picker is missing the system's file chooser has none and the view model keeps the first 100.)
     */
    private val choosePhotoScanPhotos =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(PhotoScanViewModel.MAX_PHOTOS)) { uris ->
            photoScan.addPhotos(uris)
        }

    /** 拍照: the system camera writes one picture to [pendingPhotoCapture]; it comes back as a page and 继续拍 asks again. */
    private var pendingPhotoCapture: java.io.File? = null
    private val takePhotoScanPicture =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
            val file = pendingPhotoCapture
            pendingPhotoCapture = null
            if (file != null) {
                if (taken && file.length() > 0) photoScan.addCaptured(file) else file.delete()
            }
        }

    private fun startPhotoScanCapture() {
        val (file, uri) = PhotoScanCapture.newTarget(this)
        pendingPhotoCapture = file
        val launched = runCatching { takePhotoScanPicture.launch(uri) }.isSuccess
        if (!launched) {
            pendingPhotoCapture = null
            file.delete()
        }
    }

    private fun startPhotoScanAlbum() {
        runCatching {
            choosePhotoScanPhotos.launch(
                PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()
            )
        }
    }

    private fun newPhotoScanSession(): PhotoScanSession = com.jerreader.android.library.photoscan.newPhotoScanSession(this, graph)

    // The section and format the pick in progress was started for (2.5.0)
    // live in the view model's saved state: turning the phone or the system
    // ending the app while the picker is open keeps them.
    private val choosePublication =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val request = viewModel.takePendingImport()
            if (uris.isEmpty() || request == null) return@registerForActivityResult
            // A wrong file is answered on the import page, which stays; a right one closes it (R2, R1-导入-1).
            viewModel.importFromPicker(uris, request) { graph.appSettings.updateImportDirectoryMode(false) }
        }

    // 从文件夹里找 (2.10.0 §2.5): the folder the user grants once (the read
    // permission is kept and the choice remembered), its files listed by the
    // app, and a pick from that list going the way a pick from the system
    // picker does.
    private val importFolder by viewModels<ImportFolderViewModel> {
        ImportFolderViewModel.factory(applicationContext.contentResolver)
    }
    private val chooseImportFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val request = viewModel.takePendingImport() ?: return@registerForActivityResult
            if (uri == null) return@registerForActivityResult
            val previous = graph.appSettings.importFolderUri()?.toUri()
            val kept = runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.isSuccess
            // A provider that cannot keep the permission still works for this
            // visit; only a kept one is remembered for the next.
            graph.appSettings.updateImportFolderUri(if (kept) uri.toString() else null)
            if (previous != null && previous != uri) {
                runCatching {
                    contentResolver.releasePersistableUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            importFolder.open(uri, request)
        }

    private fun beginImportFromFolder(request: LibraryImportRequest) {
        val saved = graph.appSettings.importFolderUri()?.toUri()
        val usable = saved != null && contentResolver.persistedUriPermissions.any {
            it.uri == saved && it.isReadPermission
        }
        if (usable) {
            importFolder.open(checkNotNull(saved), request)
        } else {
            // As on iOS: the page first; the system picker on top only when no folder was ever kept.
            importFolder.showWithoutFolder(request, "原文件夹授权已失效，请重新选择文件夹。".takeIf { saved != null })
            if (saved == null) {
                viewModel.beginPendingImport(request)
                runCatching { chooseImportFolder.launch(null) }
            }
        }
    }

    private fun pickFromFolder(file: FolderFile) {
        val request = importFolder.request ?: return
        val generation = importFolder.generation
        val uri = importFolder.beginCheck(file) ?: return
        lifecycleScope.launch {
            val problem = try {
                viewModel.checkPicked(uri, request)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "文件为空、未下载或读取权限已失效，请重选或使用系统文件。"
            } finally {
                importFolder.finishCheck(generation)
            }
            if (generation != importFolder.generation) return@launch
            if (problem != null) {
                // Said on the list, which stays for another pick.
                importFolder.problem = problem
            } else {
                graph.appSettings.updateImportDirectoryMode(true)
                importFolder.close()
                // The import page is still open under the list.
                viewModel.closeImportPage()
                viewModel.importPicked(uri, request)
            }
        }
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
        intent.removeExtra(EXTRA_OPEN_LEARNING_WORD)
        learningWordKey = key
        learningWordRequests++
    }

    /** The 复习提醒 notification's tap (2.10.0): 学习 opens straight on the review. */
    private var learningReviewRequested by mutableStateOf(false)

    private fun requestReview(intent: Intent?) {
        if (intent?.getBooleanExtra(com.jerreader.android.learning.ReviewReminderScheduler.EXTRA_OPEN_REVIEW, false) != true) return
        intent.removeExtra(com.jerreader.android.learning.ReviewReminderScheduler.EXTRA_OPEN_REVIEW)
        learningReviewRequested = true
        learningWordKey = null
        learningWordRequests++
    }

    /** The cover picked in 管理书籍; kept there until 保存. */
    private var pendingCoverSelection: ((Uri) -> Unit)? = null
    private val chooseCover =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val selection = pendingCoverSelection
            pendingCoverSelection = null
            if (uri != null) selection?.invoke(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 2.10.0 (A6): edge to edge on every API level (35 forces it), so the shelf's glass
        // title, the floating tab bar and the reader draw under the system bars the same way.
        // Set the initial navigation style before the decor attaches. The app
        // palette can be dark even when the device configuration is light.
        val systemNight = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val night = graph.appSettings.preferences.value.appearanceMode.isDark(systemNight)
        if (night) enableEdgeToEdge(navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        else enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestHighestRefreshRate()
        // 2.10.0 比例归一 debug switch: `am start -n ... --ez jerreader_normalize_density false`
        // lays the interface out at the system density, for comparing; debug builds only.
        if (BuildConfig.DEBUG && intent?.hasExtra("jerreader_normalize_density") == true) {
            com.jerreader.shared.ui.JerreaderInterfaceScale.enabled =
                intent.getBooleanExtra("jerreader_normalize_density", true)
        }
        requestLearningWord(intent)
        requestReview(intent)
        // A camera run the system ended this app during: its picture still comes back to the launcher above.
        savedInstanceState?.getString(STATE_PENDING_PHOTO_CAPTURE)?.let { pendingPhotoCapture = java.io.File(it) }
        if (savedInstanceState == null) {
            // Pictures and batch folders a killed app left behind (nothing is kept between launches).
            PhotoScanCapture.clearStale(this)
            PhotoScanSession.cleanupLeftovers(this)
        }
        // Debug builds only (UI tests): the pictures in that folder are taken as an album pick, by file name.
        if (BuildConfig.DEBUG && savedInstanceState == null) {
            photoScan.fixtureMagnifierOnFirstCorner = intent.getBooleanExtra(EXTRA_PHOTO_FRAME_MAGNIFIER, false)
            photoScan.fixtureFakeAiQuad = intent.getBooleanExtra(EXTRA_PHOTO_SCAN_FAKE_AI_QUAD, false)
            intent.getStringExtra(EXTRA_PHOTO_IMPORT_DIR)?.takeIf { it.isNotBlank() }?.let { photoScan.importDirectory(java.io.File(it)) }
        }

        // Automatic backup runs off the app's own scope so rotating the screen
        // or leaving the library cannot cancel an archive halfway through, and
        // it stays silent: a due backup must never interrupt reading.
        graph.applicationScope.launch {
            if (graph.learningReady.first { it != null } == true) runCatching { graph.backupService.backupIfDue() }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 截图成册 done: the shelf says so, and a new comic opens.
                launch {
                    screenshotImport.finished.collect {
                        viewModel.screenshotComicFinished(it)
                        // A comic made from photos: the batch's temporary folder goes.
                        photoScan.importFinished()
                    }
                }
                viewModel.events.collect { event ->
                    when (event) {
                        is LibraryEvent.OpenBook -> openBook(event.bookId)
                    }
                }
            }
        }

        setContent {
            val migrated by graph.learningReady.collectAsStateWithLifecycle()
            if (migrated != true) {
                androidx.compose.material3.Surface {
                    androidx.compose.material3.Text(if (migrated == false)
                        "学习资料暂时无法打开。请重新启动应用，原有记录已保留。" else "正在检查学习资料…")
                }
                return@setContent
            }
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val libraryPrompt by viewModel.prompt.collectAsStateWithLifecycle()
            val translationPreferences by graph.translationSettings.preferences.collectAsStateWithLifecycle()
            val appPreferences by graph.appSettings.preferences.collectAsStateWithLifecycle()
            // 截图漫画 on the shelf (2.6.0): marked on the cover, never 从原 EPUB 重新生成.
            val screenshotComicIds by graph.screenshotComicRecords.ids.collectAsStateWithLifecycle()
            val screenshotComicSources by graph.screenshotComicRecords.sources.collectAsStateWithLifecycle()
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

            var searching by rememberSaveable { mutableStateOf(false) }
            // 恢复备份 from the shelf: the backup centre in a panel over it (iOS), not the 设置 tab.
            var showsBackupPanel by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(selectedTab) { dockIdle.scrollable = selectedTab != AndroidAppTab.LIBRARY }
            LaunchedEffect(searching) { if (searching) dockIdle.reset() }
            val tick = com.jerreader.android.ui.learningClock()
            val due by remember(graph, tick) {
                graph.database.invalidationTracker.createFlow("word_lookup_records", "translation_favorites")
                    .mapLatest { graph.learningRecords.reviewCounts().due }
                    .flowOn(kotlinx.coroutines.Dispatchers.Default)
            }.collectAsStateWithLifecycle(initialValue = 0)
            val bottomBar: @Composable () -> Unit = {
                if (!searching) AppNavigationBar(selectedTab, search = { searching = true }, clock = dockIdle, due = due) { tab ->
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

            androidx.compose.runtime.CompositionLocalProvider(
                com.jerreader.shared.ui.LocalJerreaderReduceMotion provides reduceHomeMotion.value,
                com.jerreader.shared.ui.LocalHomeDock provides dockIdle
            ) {
            JerreaderTheme(
                accent = appPreferences.theme,
                // 界面主题 → 外观模式 and 背景质感.
                dark = appPreferences.appearanceMode.isDark(isSystemInDarkTheme()),
                backdropGlow = appPreferences.backdropGlow
            ) {
                com.jerreader.android.ui.JerreaderSystemBars()
                Box(Modifier.fillMaxSize()) {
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
                        onImportFromFolder = { request -> beginImportFromFolder(request) },
                        importFolderRequest = importFolder.request,
                        initialImportDirectoryMode = graph.appSettings::importDirectoryMode,
                        onImportScreenshotFolder = { runCatching { chooseScreenshotFolder.launch(null) } },
                        photoScan = PhotoScanImportActions(
                            canTakePhoto = PhotoScanCapture.hasCamera(this@MainActivity),
                            onTakePhoto = ::startPhotoScanCapture,
                            onChooseFromAlbum = ::startPhotoScanAlbum
                        ),
                        onClearImportProblem = viewModel::clearImportProblem,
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
                        onOpenDeskAt = { bookId, page -> openBook(bookId, page, fromDesk = true) },
                        // The shelf's date line ("11月19日 星期四") in local time.
                        utcOffsetMillisAt = { java.util.TimeZone.getDefault().getOffset(it) },
                        onDeleteBook = viewModel::deleteBook,
                        onRestoreBackup = { showsBackupPanel = true },
                        onDismissMessage = viewModel::clearMessage,
                        onPickCover = { onPicked ->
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
                        onBatchUpdateBooks = { ids, category, series, language, tags, onSaved ->
                            viewModel.updateBooks(
                                books = state.books.filter { it.id in ids },
                                category = category,
                                series = series,
                                language = language,
                                tags = tags,
                                onSaved = onSaved
                            )
                        },
                        coverContent = { book -> AndroidBookCover(book) },
                        spine = { book -> com.jerreader.android.library.SpineCache.load(book, graph.publicationStore, cacheDir) },
                        deskInfo = { book -> com.jerreader.android.ui.deskContent(graph, book) },
                        columnContent = { text, size, ink, box -> com.jerreader.android.ui.HomeColumn(text, size, ink, box) },
                        cropContent = { name, height ->
                            com.jerreader.android.ui.LearningCropImage(graph, name, maxHeight = height.dp)
                        },
                        // 截图 / 拍照 for a comic made on the device, in the chip under the author (iOS: the same chip).
                        formatLabel = { book ->
                            screenshotComicSources[book.id.lowercase()]?.let { source ->
                                if (source == com.jerreader.android.library.ScreenshotComicSource.PHOTO) "拍照" else "截图"
                            }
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
                            openReview = learningReviewRequested,
                            onGoLibrary = { selectedTab = AndroidAppTab.LIBRARY },
                            bottomBar = bottomBar
                        )
                    }

                    AndroidAppTab.SETTINGS -> {
                        var applyOutcome by remember { mutableStateOf<ReaderDefaultsApplyOutcome?>(null) }
                        // All or nothing, as iOS saves once and rolls back.
                        fun applyToBooks(appearance: com.jerreader.shared.library.ReaderAppearance, confirms: Boolean) {
                            val serialized = encodeStoredReaderPreferences(appearance)
                            val books = state.books
                            graph.applicationScope.launch {
                                try {
                                    graph.database.withTransaction {
                                        books.forEach { book -> graph.repository.updatePreferences(book.id, serialized) }
                                    }
                                    if (confirms) applyOutcome = ReaderDefaultsApplyOutcome.APPLIED
                                } catch (cancel: kotlin.coroutines.cancellation.CancellationException) {
                                    throw cancel
                                } catch (error: Exception) {
                                    applyOutcome = ReaderDefaultsApplyOutcome.FAILED
                                }
                            }
                        }
                        SettingsScreen(
                        graph = graph,
                        appPreferences = appPreferences,
                        route = settingsRoute,
                        onRouteChanged = { settingsRoute = it },
                        onThemeChanged = graph.appSettings::updateTheme,
                        onDefaultReaderChanged = { appearance ->
                            graph.appSettings.updateReaderAppearance(appearance)
                            if (appPreferences.applyReaderDefaultsToExistingBooks) applyToBooks(appearance, confirms = false)
                        },
                        onShowProgressChanged = graph.appSettings::updateShowReadingProgress,
                        onApplyDefaultsAutomaticallyChanged = { enabled ->
                            graph.appSettings.updateApplyReaderDefaultsToExistingBooks(enabled)
                            if (enabled) applyToBooks(appPreferences.defaultReaderAppearance, confirms = false)
                        },
                        onApplyDefaultsToExistingBooks = {
                            applyToBooks(appPreferences.defaultReaderAppearance, confirms = true)
                        },
                        applyOutcome = applyOutcome,
                        onApplyOutcomeShown = { applyOutcome = null },
                        preferences = translationPreferences,
                        backendToken = graph.translationSettings.backendAccessToken(),
                        actions = remember(graph) { translationSettingsActions(graph.translationSettings) },
                        onTestConnection = { testTranslationConnection(graph, translationPreferences) },
                        bottomBar = bottomBar,
                        bookCount = state.books.size
                        )
                    }
                } }
                if (searching) {
                    // HomeBookSearch already consumes IME insets. Avoid also
                    // panning the entire activity when the dock takes focus.
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        androidx.compose.runtime.DisposableEffect(window) {
                            val mask = android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
                            val previous = window.attributes.softInputMode and mask
                            fun adjust(value: Int) {
                                window.attributes = window.attributes.also {
                                    it.softInputMode = (it.softInputMode and mask.inv()) or value
                                }
                            }
                            adjust(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
                            onDispose { adjust(previous) }
                        }
                    }
                    com.jerreader.shared.ui.HomeBookSearch(state.books, dismiss = { searching = false },
                        open = { id -> searching = false; openBook(id) }, cover = { book -> AndroidBookCover(book) })
                }
                }
                libraryPrompt?.let { prompt -> LibraryPromptDialog(prompt) }
                if (showsBackupPanel) {
                    com.jerreader.shared.ui.JerreaderSheetDialog(
                        title = "备份中心", onDismiss = { showsBackupPanel = false },
                        allowMedium = false, actionLabel = null, leadingLabel = "完成"
                    ) {
                        com.jerreader.android.ui.BackupCenterScreen(
                            graph = graph, onBack = { showsBackupPanel = false },
                            startsWithArchivePicker = true, embedded = true
                        )
                    }
                }
                // 拍照扫描 (2.10.0 R5): 校对照片 and 调整边框 over the shelf; 继续 hands the pages to 截图成册 below,
                // which draws over it and brings the user back to it when cancelled.
                PhotoScanScreen(
                    model = photoScan,
                    onContinue = {
                        photoScan.takePagesForImport()?.let { pages ->
                            screenshotImport.beginPhoto(pages) { photoScan.importCancelled() }
                        }
                    },
                    onTakePhoto = ::startPhotoScanCapture,
                    onChooseFromAlbum = ::startPhotoScanAlbum,
                    canTakePhoto = PhotoScanCapture.hasCamera(this@MainActivity)
                )
                // 截图成册 (2.6.0) over everything while it runs.
                ScreenshotComicImportScreen(screenshotImport)
                // 从文件夹里找 (2.10.0 §2.5) over the shelf while its list is open.
                ImportFolderScreen(
                    model = importFolder,
                    onChangeFolder = {
                        importFolder.request?.let(viewModel::beginPendingImport)
                        runCatching { chooseImportFolder.launch(null) }
                    },
                    onForget = {
                        val tree = importFolder.treeUri
                        importFolder.forget()
                        graph.appSettings.updateImportFolderUri(null)
                        if (tree != null) runCatching {
                            contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    },
                    onPick = ::pickFromFolder
                )
            }
            }
        }
        // A document is an event, not persistent shelf state. Recreating
        // this activity must not reopen a reader the user just closed.
        if (savedInstanceState == null) handleIncomingPublication(intent)
    }

    /** The shelf's questions about a comic import or rebuild (2.2.2), worded as on iOS. */
    @Composable
    private fun LibraryPromptDialog(prompt: LibraryPrompt) {
        when (prompt) {
            is LibraryPrompt.OpenOriginalLayout -> com.jerreader.shared.ui.JerreaderAlertDialog(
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
            is LibraryPrompt.ConfirmComicRepair -> com.jerreader.shared.ui.JerreaderAlertDialog(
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
            is LibraryPrompt.Notice -> com.jerreader.shared.ui.JerreaderAlertDialog(
                onDismissRequest = viewModel::dismissPrompt,
                title = { Text(prompt.title) },
                text = { Text(prompt.message) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = viewModel::dismissPrompt) { Text("好") }
                }
            )
        }
    }

    /**
     * 2.10.0 (A6): ask for the display's fastest mode at the screen's own size, so scrolling
     * on a 90 or 120 Hz panel is not held at 60 by the system's default choice. Android 11+
     * also gets the frame-rate hint for the window's surface.
     */
    @Suppress("DEPRECATION")
    private fun requestHighestRefreshRate() {
        runCatching {
            val display = (if (android.os.Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay) ?: return
            val current = display.mode
            val best = display.supportedModes
                .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                .maxByOrNull { it.refreshRate } ?: return
            if (best.refreshRate > current.refreshRate + 1f) {
                window.attributes = window.attributes.also { it.preferredDisplayModeId = best.modeId }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingPhotoCapture?.let { outState.putString(STATE_PENDING_PHOTO_CAPTURE, it.path) }
    }

    override fun onResume() {
        super.onResume()
        assistive.addAccessibilityStateChangeListener(assistiveObserver)
        assistive.addTouchExplorationStateChangeListener(explorationObserver)
        updateDockPolicy()
        reduceHomeMotion.value = android.provider.Settings.Global.getFloat(
            contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) == 0f
        // Back from a reader an import opened: its notice shows now (2.5.0).
        viewModel.shelfResumed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Deliver each new share once. Keep the original launch intent
        // instead of making a transient document URI the activity's identity.
        if (intent.action != Intent.ACTION_VIEW && intent.action != Intent.ACTION_SEND) {
            setIntent(intent)
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) translationSettingsRequests++
        requestLearningWord(intent)
        requestReview(intent)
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
    private fun openBook(bookId: String, cover: androidx.compose.ui.geometry.Rect? = null, fromDesk: Boolean = false) {
        lifecycleScope.launch {
            val book = graph.repository.book(bookId)
            val prepared = if (fromDesk && cover != null && book != null) {
                val appearance = com.jerreader.android.reader.decodeStoredReaderPreferences(
                    book.preferencesJson, graph.appSettings.preferences.value.defaultReaderAppearance
                ).appearance
                com.jerreader.android.ui.DeskTransition.capture(
                    this@MainActivity, bookId, cover,
                    com.jerreader.shared.library.ReaderInterfaceDefaults.pageColorArgb(appearance).toInt()
                )
            } else false
            val options = if (prepared) androidx.core.app.ActivityOptionsCompat
                .makeCustomAnimation(this@MainActivity, 0, 0).toBundle()
            else cover?.takeIf { !fromDesk && it.width >= 1f && it.height >= 1f }?.let {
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
    private fun AndroidBookCover(book: LibraryBook) {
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

        /**
         * String extra, debug builds only (2.10.0 R5 UI tests): a folder of pictures that opens 校对照片 at once,
         * taken as an album pick in file-name order. Release builds ignore it.
         */
        const val EXTRA_PHOTO_IMPORT_DIR = "jerreader.photoImportDir"

        /**
         * Boolean extra, debug builds only (screenshot fixture, the counterpart of iOS `--jerreader-photo-frame-magnifier`):
         * 调整边框 opens with its magnifier up on the first corner, as a finger held there would show it.
         */
        const val EXTRA_PHOTO_FRAME_MAGNIFIER = "jerreader.photoFrameMagnifier"

        /**
         * Boolean extra, debug builds only (screenshot fixture, the counterpart of iOS `--jerreader-photo-scan-fake-ai-quad`):
         * the first page has an AI suggestion, its automatic frame drawn 3% in, so 调整边框 shows “AI 建议”.
         */
        const val EXTRA_PHOTO_SCAN_FAKE_AI_QUAD = "jerreader.photoScanFakeAiQuad"

        private const val STATE_PENDING_PHOTO_CAPTURE = "photoScan.pendingCapture"
    }
}
