package com.jerreader.android.comic

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.lexical.DefaultLexicalLookupService
import com.jerreader.android.reader.ComicSheetSettings
import com.jerreader.android.reader.PreviousEncounterRow
import com.jerreader.android.reader.PreviousEncounterWordDetail
import com.jerreader.android.reader.ReaderAIActions
import com.jerreader.android.reader.ReaderSettingsSheet
import com.jerreader.android.reader.ReaderTapEffect
import com.jerreader.android.reader.ReaderWindowCorners
import com.jerreader.android.reader.drawTapRipple
import com.jerreader.android.reader.drawTapSpread
import com.jerreader.android.reader.ReaderWindowLayoutRequest
import com.jerreader.android.reader.ReaderWindowUserSize
import com.jerreader.android.reader.ReaderWindowLayoutState
import com.jerreader.android.reader.ReaderPaperControls
import com.jerreader.android.reader.rememberReaderPaper
import com.jerreader.android.reader.readerWindowPlacement
import com.jerreader.android.reader.toNavigationItem
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanError
import com.jerreader.android.ui.AIModelsScreen
import com.jerreader.android.ui.AIProviderRequests
import com.jerreader.android.ui.ChatGPTPlanActions
import com.jerreader.android.ui.ContextualLookupSheet
import com.jerreader.android.ui.GrammarNoteEditor
import com.jerreader.android.reader.asSourceAlignment
import com.jerreader.android.ui.JapaneseFuriganaText
import com.jerreader.android.ui.SaveGrammarNoteButton
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderInterfaceDefaults
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderSelectionVisualStyle
import com.jerreader.shared.library.ReaderTapArbitration
import com.jerreader.shared.library.ReaderWindowDismissal
import com.jerreader.shared.library.ReaderWindowPlacement
import com.jerreader.shared.library.ReaderThemeOption
import com.jerreader.shared.translation.AIReadingActionPolicy
import com.jerreader.shared.translation.ContextExplanationService
import com.jerreader.shared.translation.TranslationDisplayMode
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.ui.AIFullTextSheet
import com.jerreader.shared.ui.AIReadingLensSheet
import com.jerreader.shared.ui.AISetupSheet
import com.jerreader.shared.ui.AISourceSheet
import com.jerreader.shared.ui.JerreaderDivider
import com.jerreader.shared.ui.JerreaderElevation
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.GlassRole
import com.jerreader.shared.ui.JerreaderGlassScope
import com.jerreader.shared.ui.JerreaderMotion
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.JerreaderSpacing
import com.jerreader.shared.ui.JerreaderTheme
import com.jerreader.shared.ui.ReaderBottomChrome
import com.jerreader.shared.ui.ReaderAlert
import com.jerreader.shared.ui.BookSearchPhase
import com.jerreader.shared.ui.ReaderFailureView
import com.jerreader.shared.ui.ReaderNavigationPanel
import com.jerreader.shared.ui.ReaderPageTranslationToggle
import com.jerreader.shared.ui.ReaderRulerOverlay
import com.jerreader.shared.ui.ReaderRulerSheets
import com.jerreader.shared.ui.ReaderRulerState
import com.jerreader.shared.ui.ReaderActivityPill
import com.jerreader.shared.ui.ReaderToastHost
import com.jerreader.shared.ui.ReaderTopChrome
import com.jerreader.shared.ui.TranslationMenuEntry
import com.jerreader.shared.ui.CardBodyText
import com.jerreader.shared.ui.TranslationCard
import com.jerreader.shared.ui.TranslationCardScrollProbe
import com.jerreader.shared.ui.TranslationCardState
// 2.6.0: the card's new frame, its 原文 section with 原文修订, and 减弱动态效果.
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.jerreader.shared.ui.LocalJerreaderReduceMotion
import com.jerreader.shared.ui.ReaderWindowClosing
import com.jerreader.shared.ui.ReaderWindowClosingShell
import com.jerreader.shared.ui.TranslationCardLanguages
import com.jerreader.shared.ui.TranslationCardSource
import com.jerreader.shared.ui.TranslationCardHeaderMetrics
import com.jerreader.shared.ui.TranslationCardSurface
import com.jerreader.shared.ui.TranslationCardText
import com.jerreader.shared.ui.TranslationSourceEditorPlan
import com.jerreader.shared.ui.TranslationSourceEditorState
import com.jerreader.shared.ui.jerreaderCanvasBackground
import com.jerreader.shared.ui.jerreaderElevation
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.glassSource
import com.jerreader.shared.ui.glassSurface
import com.jerreader.shared.ui.jerreaderPaperCard
import com.jerreader.shared.ui.jerreaderReveal
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 漫画阅读 (2.2.0), aligned 1:1 with iOS `ComicReaderViewController` + `EPUBReaderView`:
 * paper-themed chrome, right-to-left or left-to-right paging, tap a balloon to
 * highlight and open the same floating translation overlay as the text reader,
 * and long-press + drag to box text manually.
 */
class ComicReaderActivity : ComponentActivity() {
    private var session: ComicReaderSession? = null
    private var deskEntry: com.jerreader.android.ui.DeskTransition? = null
    private var entryPage: Int? = null

    override fun finish() {
        val entry = deskEntry
        if (entry == null) {
            super.finish()
            if (android.os.Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled()) {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, com.jerreader.android.R.anim.reader_return)
            }
        } else entry.close(entryPage == null || entryPage == session?.currentPage) { super.finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        if (bookId == null) {
            finish()
            return
        }
        val graph = (application as JerreaderApplication).graph
        val initialLocator = intent.getStringExtra(EXTRA_INITIAL_LOCATOR)
        // 回到原文 (2.7.0): the balloon to outline, only when the screen is first made
        // (not again after a rotation).
        val flashRegion = intent.getStringExtra(EXTRA_FLASH_REGION).takeIf { savedInstanceState == null }
        val created = ComicReaderSession(graph, bookId, lifecycleScope, initialLocator, flashRegionJson = flashRegion)
        this.session = created
        if (savedInstanceState == null) {
            deskEntry = com.jerreader.android.ui.DeskTransition.attach(this, bookId,
                { ReaderInterfaceDefaults.pageColorArgb(created.appearance).toInt() }) {
                if (created.pageShown && entryPage == null) entryPage = created.currentPage
                created.pageShown
            }
        }
        setContent {
            if (deskEntry != null) LaunchedEffect(created) {
                snapshotFlow { created.currentPage to created.pageShown }.collect { (page, shown) ->
                    if (entryPage == null && shown) entryPage = page
                    if (entryPage != null && entryPage != page) deskEntry?.discardReturnImage()
                }
            }
            val appPreferences by graph.appSettings.preferences.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val darkPage = ReaderInterfaceDefaults.prefersDarkChrome(created.appearance)
            val pageColorArgb = ReaderInterfaceDefaults.pageColorArgb(created.appearance).toInt()
            val isStandardLayout = appPreferences.layoutMode == ReaderLayoutMode.STANDARD
            // As ReaderActivity: the standard layout keeps the separate 隐藏状态栏
            // choice; the immersive one hides the status bar with its own bars.
            val hideStatusBar = if (isStandardLayout) {
                appPreferences.immersiveReading
            } else {
                !created.chromeVisible && !created.showsSettings
            }

            ComicSystemBarsEffect(
                activity = this,
                darkPage = darkPage,
                pageColorArgb = pageColorArgb,
                hideStatusBar = hideStatusBar
            )

            // 减弱动态效果 (2.6.0): the system's animations are off.
            val reduceMotion = remember {
                android.provider.Settings.Global.getFloat(
                    contentResolver,
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
                ) == 0f
            }

            Box(Modifier.fillMaxSize()) {
                JerreaderTheme(
                    accent = appPreferences.theme,
                    dark = darkPage,
                    backdropGlow = appPreferences.backdropGlow
                ) {
                    CompositionLocalProvider(LocalJerreaderReduceMotion provides reduceMotion) {
                        ComicReaderScreen(
                            activity = this@ComicReaderActivity,
                            session = created,
                            pageColor = Color(pageColorArgb),
                            onClose = ::finish,
                            onReopen = ::recreate
                        )
                    }
                }

                if (created.showsSettings) {
                    JerreaderTheme(
                        accent = appPreferences.theme,
                        dark = appPreferences.appearanceMode.isDark(systemDark),
                        backdropGlow = appPreferences.backdropGlow
                    ) {
                        ReaderSettingsSheet(
                            graph = graph,
                            bookTitle = created.title.ifEmpty { "漫画" },
                            isPdf = false,
                            publicationIsVertical = false,
                            appearance = created.appearance,
                            onAppearanceChange = created::updateAppearance,
                            onDismissed = created::closeSettings,
                            comicSettings = ComicSheetSettings(
                                direction = created.direction,
                                onDirectionChange = created::chooseDirection,
                                prescans = created.prescans,
                                onPrescansChange = created::changePrescans,
                                showsMarkers = created.showsMarkers,
                                onShowsMarkersChange = created::changeShowsMarkers,
                                hasLearnedChanges = created.hasLearnedChanges,
                                onResetLearnedChanges = created::resetLearnedChanges
                            ),
                            openAtTranslation = created.openSettingsAtTranslation
                        )
                    }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        session?.pause()
    }

    override fun onResume() {
        super.onResume()
        session?.resume()
    }

    override fun onDestroy() {
        session?.close()
        session = null
        super.onDestroy()
    }

    /** The reading session, for device tests. */
    internal val sessionForTesting: ComicReaderSession?
        get() = session

    companion object {
        const val EXTRA_BOOK_ID = "com.jerreader.android.comic.BOOK_ID"
        const val EXTRA_INITIAL_LOCATOR = "com.jerreader.android.comic.INITIAL_LOCATOR"

        /**
         * String extra (2.7.0, 回到原文): `{"x":..,"y":..,"w":..,"h":..}` relative to the page,
         * top-left origin; the balloon it names is outlined for about a second once the page
         * [EXTRA_INITIAL_LOCATOR] names is shown. A bad value is ignored.
         */
        const val EXTRA_FLASH_REGION = "com.jerreader.android.comic.FLASH_REGION"
    }
}

@Composable
private fun ComicSystemBarsEffect(
    activity: Activity,
    darkPage: Boolean,
    pageColorArgb: Int,
    hideStatusBar: Boolean
) {
    val view = LocalView.current
    SideEffect {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = !darkPage
        controller.isAppearanceLightNavigationBars = !darkPage
        @Suppress("DEPRECATION")
        fun applyBarColors() {
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor =
                if (Build.VERSION.SDK_INT < 26 && !darkPage) android.graphics.Color.DKGRAY else pageColorArgb
        }
        applyBarColors()
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        if (hideStatusBar) {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
    }
}

private class ComicFloatingPlacement {
    var originX = 0f
    var originY = 0f
    var minX = 0f
    var maxX = 0f
    var minY = 0f
    var maxY = 0f
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComicReaderScreen(
    activity: ComponentActivity,
    session: ComicReaderSession,
    pageColor: Color,
    onClose: () -> Unit,
    onReopen: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val appPreferences by session.graph.appSettings.preferences.collectAsState()
    // A hidden status bar leaves the notch, which the bars and card still avoid.
    val statusBarTopPx = WindowInsets.statusBars.union(WindowInsets.displayCutout).getTop(density)
    val navBarBottomPx = WindowInsets.navigationBars.getBottom(density)
    val statusBarTopDp = with(density) { statusBarTopPx.toDp() }
    // The top bar's capsules start below the status bar's band even while it is hidden, as iOS keeps
    // its top safe area under a hidden status bar (A2 丁); the pages still run under it.
    val chromeTopInsetDp = with(density) {
        WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout).getTop(density).toDp()
    }
    val navBarBottomDp = with(density) { navBarBottomPx.toDp() }

    var topChromeHeightPx by remember { mutableIntStateOf(0) }
    var bottomChromeHeightPx by remember { mutableIntStateOf(0) }

    val load = session.loadState
    val isStandardLayout = appPreferences.layoutMode == ReaderLayoutMode.STANDARD
    val chromeShown = isStandardLayout || session.chromeVisible || load !is ComicLoadState.Ready
    val palette = jerreaderPalette
    val topReservedDp = with(density) { if (isStandardLayout) topChromeHeightPx.toDp() else 0.dp }
    val bottomReservedDp = with(density) { if (isStandardLayout) bottomChromeHeightPx.toDp() else 0.dp }
    // 章节刻度尺 (3.0.0 SPEC 9.6); 回到原处 counts the pages reached.
    val rulerState = remember(session) { ReaderRulerState() }
    LaunchedEffect(session.currentPage) { rulerState.arrived(session.currentPage.toString()) }

    JerreaderGlassScope {
    Box(Modifier.fillMaxSize().background(pageColor)) {
        // 2.9.0: the pages are what the bars, the notices and the card show
        // through (blur at Android 12+); the page colour is part of it, so the
        // bars over an edge still have the paper behind them.
        Box(Modifier.fillMaxSize().background(pageColor).glassSource()) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(top = topReservedDp, bottom = bottomReservedDp)
        ) {
            when (load) {
                // iOS opens a comic behind the same card as any book.
                ComicLoadState.Loading -> com.jerreader.shared.ui.ReaderLoadingView(
                    title = session.title.takeIf(String::isNotEmpty)?.let { "正在打开《$it》" } ?: "正在打开…",
                    detail = "正在由 Readium 解析 漫画 内容",
                    modifier = Modifier.align(Alignment.Center)
                )
                is ComicLoadState.Failed -> ReaderFailureView(
                    message = load.message,
                    onBackToLibrary = onClose,
                    onReopen = onReopen
                )
                // 竖向条漫 (2.6.0): the pages hang one under another and scroll.
                is ComicLoadState.Ready -> if (session.direction.isWebtoon) {
                    ComicWebtoonPager(session = session, pageCount = load.pageCount)
                } else {
                    ComicPages(session = session, pageCount = load.pageCount)
                }
            }
        }
        }

        // Immersive edge reveal zones (aligned with ReaderActivity & iOS)
        if (!chromeShown) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(statusBarTopDp + 16.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { session.showChrome() }
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(navBarBottomDp + 16.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { session.showChrome() }
            )
        }

        // The ruler's blank sheets turn over the page, under the bars.
        ReaderRulerSheets(
            state = rulerState,
            pageColor = pageColor,
            spineOnRight = session.direction == ComicReadingDirection.RIGHT_TO_LEFT
        )

        // Top chrome (1:1 with ReaderActivity & iOS EPUBReaderView)
        AnimatedVisibility(
            visible = chromeShown,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(JerreaderMotion.stateChange()) + slideInVertically(JerreaderMotion.stateChange()) { -it / 2 },
            exit = fadeOut(JerreaderMotion.stateChange()) + slideOutVertically(JerreaderMotion.stateChange()) { -it / 2 }
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { topChromeHeightPx = it.size.height }
            ) {
                val chapterTitle = if (load is ComicLoadState.Ready) {
                    "第 ${session.currentPage + 1} / ${load.pageCount} 页"
                } else {
                    ""
                }
                ReaderTopChrome(
                    chapterTitle = chapterTitle,
                    bookTitle = session.title.ifEmpty { "漫画" },
                    isBookmarked = session.isCurrentPageBookmarked,
                    onClose = onClose,
                    onTableOfContents = { session.showsBookmarks = true },
                    tableOfContentsLabel = "书签列表",
                    onToggleBookmark = session::toggleBookmark,
                    onAppearance = { session.openSettings(atTranslation = false) },
                    pageColor = pageColor,
                    transparency = appPreferences.topBarTransparency,
                    topInset = chromeTopInsetDp,
                    // 整页翻译 (2.5.0).
                    onPageTranslate = if (load is ComicLoadState.Ready) {
                        { session.pageTranslation.request() }
                    } else {
                        null
                    },
                    pageTranslationOn = session.pageTranslation.continuous
                )
            }
        }

        // Bottom chrome (1:1 with ReaderActivity & iOS EPUBReaderView)
        if (load is ComicLoadState.Ready) {
            val pageCount = load.pageCount
            val isRtl = session.direction == ComicReadingDirection.RIGHT_TO_LEFT
            AnimatedVisibility(
                visible = isStandardLayout || session.chromeVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(JerreaderMotion.stateChange()) + slideInVertically(JerreaderMotion.stateChange()) { it / 2 },
                exit = fadeOut(JerreaderMotion.stateChange()) + slideOutVertically(JerreaderMotion.stateChange()) { it / 2 }
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { bottomChromeHeightPx = it.size.height }
                ) {
                    ReaderBottomChrome(
                        chapterLabel = "第 ${session.currentPage + 1} 页",
                        // The shelf's figure (2.2.2 §6.3): a one-page comic on screen is 100%.
                        progress = session.displayProgress,
                        showProgress = appPreferences.showReadingProgress,
                        chapterLabelAt = { fraction ->
                            val index = ((pageCount - 1) * fraction).roundToInt().coerceIn(0, pageCount - 1)
                            "第 ${index + 1} 页"
                        },
                        onSeek = { fraction ->
                            val index = ((pageCount - 1) * fraction).roundToInt().coerceIn(0, pageCount - 1)
                            session.jumpToPage(index)
                        },
                        canGoToAdjacentChapter = false,
                        onPreviousChapter = {},
                        onNextChapter = {},
                        onPreviousPage = session::turnFromLeftButton,
                        onNextPage = session::turnFromRightButton,
                        isQuickTranslationEnabled = false,
                        onToggleQuickTranslation = {},
                        pageColor = pageColor,
                        transparency = appPreferences.bottomBarTransparency,
                        bottomInset = navBarBottomDp,
                        showQuickTranslationToggle = false,
                        onSelectBox = if (session.pageTranslation.showsTranslation(session.currentPage)) null
                            else session::beginBoxSelection,
                        leftPageLabel = if (isRtl) "下一页" else "上一页",
                        rightPageLabel = if (isRtl) "上一页" else "下一页",
                        progressRightToLeft = isRtl,
                        ruler = rulerState,
                        tipAt = { fraction -> "第 ${((pageCount - 1) * fraction).roundToInt() + 1} 页" },
                        // 原图／译文 (2.5.0), only while this page has a translation.
                        pageTranslationToggle = session.currentPage.let { shown ->
                            if (session.pageTranslation.hasTranslation(shown)) {
                                ReaderPageTranslationToggle(session.pageTranslation.showsTranslation(shown)) {
                                    session.pageTranslation.toggle(shown)
                                }
                            } else {
                                null
                            }
                        }
                    )
                }
            }
        }

        if (load is ComicLoadState.Ready) {
            ReaderRulerOverlay(
                state = rulerState,
                progress = session.displayProgress,
                pageColor = pageColor,
                mirrored = session.direction == ComicReadingDirection.RIGHT_TO_LEFT,
                showsTube = appPreferences.showReadingProgress && !chromeShown,
                pillBottom = if (chromeShown) with(density) { bottomChromeHeightPx.toDp() } + 10.dp
                    else navBarBottomDp + 20.dp,
                tubeBottom = navBarBottomDp + 4.dp,
                onSeek = { fraction ->
                    session.jumpToPage(((load.pageCount - 1) * fraction).roundToInt().coerceIn(0, load.pageCount - 1))
                }
            )
        }

        com.jerreader.shared.ui.ReaderBookmarkFlag(
            session.currentPage.toString(), session.isCurrentPageBookmarked, session.bookmarkEvent,
            chromeShown, with(density) { statusBarTopPx.toDp() }
        )

        // Floating translation overlay (1:1 with ReaderActivity.ReaderFloatingLayer)
        ComicFloatingTranslationLayer(
            activity = activity,
            session = session,
            barsPinned = isStandardLayout,
            pageTopPx = if (isStandardLayout) topChromeHeightPx else 0,
            pageBottomInsetPx = if (isStandardLayout) bottomChromeHeightPx else 0,
            topChromeHeightPx = topChromeHeightPx,
            bottomChromeHeightPx = bottomChromeHeightPx,
            statusBarTopPx = statusBarTopPx,
            navBarBottomPx = navBarBottomPx,
            onCopy = { text -> copyComicTextToClipboard(context, session, text) }
        )

        // 正在识字… and 框选模式 (2.2.3 §4.4) above the notices, then the
        // notice, then 已记住 / 没有保存成功 with 撤销 or 重试 (2.2.2).
        val topPad = with(density) {
            (if (chromeShown) maxOf(topChromeHeightPx, statusBarTopPx) else statusBarTopPx).toDp() + 10.dp
        }
        // iOS `ReaderCardAIToastView` of the card (已复制译文 …), 8dp under the top bar.
        val rereading = session.rereadActivity?.takeIf { session.readingIndicator == null && !session.boxSelectionMode }
        ReaderToastHost(
            toast = session.toast.takeIf { rereading == null },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = topPad - 2.dp)
        )
        session.alertMessage?.let { message -> ReaderAlert(message, onDismiss = session::dismissAlert) }
        // iOS `readerActivityIndicator`, 8dp under the top bar, in the other bars' place.
        rereading?.let { ReaderActivityPill(it, Modifier.align(Alignment.TopCenter).padding(top = topPad - 2.dp)) }
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = topPad, start = 20.dp, end = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // One bar at a time (2.5.0, in iOS `EPUBReaderView`'s order):
            // 正在识字…, 框选模式's hint, a short notice, then 整页翻译's
            // progress and 这一页没翻成. A notice used to sit as a second
            // pill under the progress bar; on iOS it takes the bar's place.
            val pageProgress = session.pageTranslation.progress?.takeIf { it.page == session.currentPage }
            val pageFailure = session.pageTranslation.failure?.takeIf { it.page == session.currentPage }
            val notice = session.notice
            when {
                session.readingIndicator != null -> ComicNoticePill(
                    message = "正在识字…",
                    busy = true,
                    actions = listOf(
                        ComicPillAction("取消", session::cancelReading),
                        ComicPillAction("框选", session::beginBoxSelection),
                        ComicPillAction("手输", session::enterTextManually)
                    ),
                    modifier = Modifier.testTag("comic_reading_indicator")
                )
                session.boxSelectionMode -> ComicNoticePill(
                    message = "拖出一个框，只框住要翻的字。",
                    actions = listOf(ComicPillAction("取消", session::endBoxSelection)),
                    modifier = Modifier.testTag("comic_box_mode_hint")
                )
                rereading != null -> Unit
                // 这里没认出字 offers 手输 for that block (2.6.0).
                notice != null -> ComicNoticePill(
                    message = notice,
                    actions = if (session.noticeTypingTarget != null) {
                        listOf(ComicPillAction("手输", session::enterTextForMissedBlock, tag = "comic-notice-type"))
                    } else {
                        emptyList()
                    }
                )
                // 整页翻译 (2.5.0): 识字 i/n, then 翻译中…, with 停止; gone once the page is done.
                pageProgress != null -> ComicNoticePill(
                    message = ComicPageTranslationPolicy.progressLabel(pageProgress),
                    busy = true,
                    actions = listOf(
                        ComicPillAction("停止", session.pageTranslation::stop, tag = "comic-page-translate-stop")
                    ),
                    modifier = Modifier.testTag("comic-page-translate-progress"),
                    endPadding = 8.dp,
                    spacing = 10.dp
                )
                pageFailure != null -> ComicNoticePill(
                    message = ComicPageTranslationPolicy.FAILURE_MESSAGE,
                    actions = listOf(
                        ComicPillAction("重试", session.pageTranslation::retry, tag = "comic-page-translate-retry")
                    ),
                    modifier = Modifier.testTag("comic-page-translate-failure")
                )
            }

            val stateNotice = session.stateNotice
            if (stateNotice != null && notice == null && rereading == null) {
                val pillShape = CircleShape
                val action = stateNotice.notice.action
                Surface(
                    modifier = Modifier
                        .jerreaderElevation(JerreaderElevation.CARD, pillShape)
                        .glassSurface(pillShape, GlassRole.Pill, palette.raisedPaper),
                    shape = pillShape,
                    color = Color.Transparent
                ) {
                    // iOS `comicStateNoticeBar`: the same bar as the others.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .heightIn(min = 42.dp)
                            .padding(horizontal = 16.dp)
                    ) {
                        Text(
                            stateNotice.notice.message,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (action != null) {
                            TextButton(onClick = session::performStateNoticeAction) {
                                Text(action.title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
    }

    if (session.showsBookmarks) {
        ComicBookmarksSheet(session = session, onDismiss = { session.showsBookmarks = false })
    }

    session.previousEncounterWordKey?.let { key ->
        com.jerreader.shared.ui.JerreaderSheetDialog(
            title = "词条详情",
            onDismiss = { session.previousEncounterWordKey = null },
            allowMedium = false
        ) {
            PreviousEncounterWordDetail(session.graph, key)
        }
    }

    session.pageTranslation.confirmation?.let { asked ->
        ComicPageTranslationDialog(
            message = asked.message,
            hint = asked.hint,
            isReading = asked.isReading,
            onOnce = { session.pageTranslation.confirm(keepsOn = false) },
            onKeepOn = { session.pageTranslation.confirm(keepsOn = true) },
            onCancel = session.pageTranslation::cancelConfirmation
        )
    }

    BackHandler(
        enabled = session.card != null || session.boxSelectionMode || session.readingIndicator != null
    ) {
        when {
            session.boxSelectionMode -> session.endBoxSelection()
            // 修订 first goes back to the reading, as its 取消 (2.6.0).
            session.correctionDraft != null && session.correctionDraft?.cardId == session.card?.id ->
                session.cancelCorrection()
            session.card != null -> session.dismissCard()
            else -> session.cancelReading()
        }
    }
}

private class ComicPillAction(val title: String, val onClick: () -> Unit, val tag: String? = null)

/**
 * 整页翻译这一页？ (2.5.0, the same words on iOS): what is sent and to whom,
 * what it costs, then 只翻这一页, 本次阅读一直开着 and 取消, one above another.
 * Under the message, while there is no plan yet, [hint] (as iOS): 正在识字…
 * with a small spinner while the page is read ([isReading]), or that the page
 * could not be read.
 */
@Composable
private fun ComicPageTranslationDialog(
    message: String,
    hint: String?,
    isReading: Boolean,
    onOnce: () -> Unit,
    onKeepOn: () -> Unit,
    onCancel: () -> Unit
) {
    // 2.10.0: a short bottom sheet as iOS's (ComicPageTranslationConfirmationSheet), not an alert:
    // headline, the message, the hint, then three full-width buttons.
    com.jerreader.shared.ui.JerreaderActionSheetDialog(onDismiss = onCancel, expandable = true) {
        // iOS: 12 between the words, then the buttons 8 apart, 8 further down.
        Column(verticalArrangement = Arrangement.spacedBy(JerreaderSpacing.sm)) {
            Text(
                "整页翻译这一页？",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() }.testTag("comic-page-translate-title")
            )
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = jerreaderPalette.secondaryText,
                modifier = Modifier.testTag("comic-page-translate-message")
            )
            if (hint != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(JerreaderSpacing.xs),
                    modifier = Modifier
                        .testTag("comic-page-translate-hint")
                        .semantics(mergeDescendants = true) {}
                ) {
                    if (isReading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 1.8.dp,
                            color = jerreaderPalette.accent
                        )
                    }
                    Text(
                        hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = jerreaderPalette.secondaryText
                    )
                }
            }
            Column(
                Modifier.padding(top = JerreaderSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(JerreaderSpacing.xs)
            ) {
                com.jerreader.shared.ui.JerreaderPrimaryButton(
                    text = "只翻这一页",
                    onClick = onOnce,
                    modifier = Modifier.testTag("comic-page-translate-once")
                )
                com.jerreader.shared.ui.JerreaderTintedButton(
                    text = "本次阅读一直开着",
                    onClick = onKeepOn,
                    modifier = Modifier.testTag("comic-page-translate-session"),
                    tint = jerreaderPalette.accent,
                    backgroundTint = jerreaderPalette.accentFill,
                    height = 50.dp,
                    fullWidth = true
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .testTag("comic-page-translate-cancel")
                        .clickable(role = Role.Button, onClick = onCancel),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "取消",
                        color = jerreaderPalette.accent,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

/**
 * A pill above the page: a notice, 正在识字… (with a spinner) or 框选模式's
 * hint, with small text buttons (取消 / 框选 / 手输) when it offers any.
 */
@Composable
private fun ComicNoticePill(
    message: String,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    actions: List<ComicPillAction> = emptyList(),
    /** iOS trails 整页翻译's progress with 8, every other bar with 16. */
    endPadding: Dp = 16.dp,
    /** iOS sets 整页翻译's progress 10 apart, every other bar 12. */
    spacing: Dp = 12.dp
) {
    val palette = jerreaderPalette
    val pillShape = CircleShape
    Surface(
        modifier = modifier
            .jerreaderElevation(JerreaderElevation.CARD, pillShape)
            .glassSurface(pillShape, GlassRole.Pill, palette.raisedPaper),
        shape = pillShape,
        color = Color.Transparent
    ) {
        // iOS: caption semibold, the actions bold accent, 16 at the sides, 42 high.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            modifier = Modifier
                .heightIn(min = 42.dp)
                .padding(start = 16.dp, end = endPadding)
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.8.dp,
                    color = palette.accent
                )
            }
            Text(
                message,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f, fill = false)
            )
            actions.forEach { action ->
                Box(
                    modifier = Modifier
                        .then(if (action.tag != null) Modifier.testTag(action.tag) else Modifier)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = action.onClick)
                        .widthIn(min = 32.dp)
                        .heightIn(min = 44.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        action.title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.accent
                    )
                }
            }
        }
    }
}

private fun copyComicTextToClipboard(context: Context, session: ComicReaderSession, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Jerreader", text))
    // iOS confirms 复制译文 with the card's toast.
    session.showToast("已复制译文")
}

@Composable
private fun ComicPages(session: ComicReaderSession, pageCount: Int) {
    val pagerState = rememberPagerState(initialPage = session.currentPage) { pageCount }
    val context = LocalContext.current
    val effect = remember(context) { context.getSharedPreferences("reader.surface", 0).getInt("turnEffect", 1) }
    val instant = effect == 0 || android.provider.Settings.Global.getFloat(context.contentResolver,
        android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    val curls = !instant && effect == 2 && pageCount > 1 &&
        context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == false
    val ready = remember(session) { androidx.compose.runtime.mutableStateMapOf<Int, Boolean>() }
    var zoomed by remember { mutableStateOf(false) }
    var boxing by remember { mutableStateOf(false) }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { settled ->
            zoomed = false
            session.pageSettled(settled)
        }
    }
    LaunchedEffect(session.direction) {
        zoomed = false
    }
    LaunchedEffect(session.pageRequest) {
        val target = session.pageRequest ?: return@LaunchedEffect
        zoomed = false
        try {
            if (instant || (curls && ready[target] != true)) pagerState.scrollToPage(target)
            else pagerState.animateScrollToPage(target)
        } finally {
            // Also when cut short: a request left behind would make asking
            // for the same page again do nothing.
            session.pageRequestEnded(target)
        }
    }

    HorizontalPager(
        state = pagerState,
        reverseLayout = session.direction == ComicReadingDirection.RIGHT_TO_LEFT,
        // While a requested turn animates, a touch must reach the page, where
        // another edge tap adds a page, instead of stopping the pager. A box
        // being dragged, 框选模式 and a zoomed page never turn it (2.2.3 §6.6).
        userScrollEnabled = ComicTapArbiter.pagerScrolls(
            zoomedIn = zoomed,
            draggingBox = boxing,
            boxMode = session.boxSelectionMode,
            turnUnderWay = session.pageRequest != null
        ),
        beyondViewportPageCount = 1,
        flingBehavior = if (instant) androidx.compose.foundation.pager.PagerDefaults.flingBehavior(
            state = pagerState, snapAnimationSpec = androidx.compose.animation.core.snap()
        ) else androidx.compose.foundation.pager.PagerDefaults.flingBehavior(state = pagerState),
        modifier = Modifier.fillMaxSize()
    ) { page ->
        ComicPage(
            session = session,
            page = page,
            isCurrentPage = page == pagerState.settledPage,
            onBitmapReady = if (!curls) null else { loaded -> if (loaded) ready[page] = true else ready.remove(page) },
            modifier = if (!curls || zoomed || boxing || session.boxSelectionMode) Modifier else Modifier.paperFold {
                val shift = pagerState.currentPage - page + pagerState.currentPageOffsetFraction
                if (ready[page] != true || ready[page + if (shift > 0) 1 else -1] != true) return@paperFold 0f
                val sign = if (session.direction == ComicReadingDirection.RIGHT_TO_LEFT) -1f else 1f
                (pagerState.currentPage - page + pagerState.currentPageOffsetFraction) * sign
            },
            onZoomChange = { if (page == pagerState.currentPage) zoomed = it },
            onBoxing = { boxing = it }
        )
    }
}

@Composable
internal fun ComicPage(
    session: ComicReaderSession,
    page: Int,
    isCurrentPage: Boolean,
    onZoomChange: (Boolean) -> Unit,
    onBoxing: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 竖向条漫 (2.6.0): the page fills its slot at the screen's width; a tap
     * acts at once (no edge turns, no double-tap or pinch zoom) and, like a
     * long press or a box, first makes this the page read; the card avoids
     * the text where the slot sits in the list now.
     */
    webtoon: ComicWebtoonSlot? = null,
    onBitmapReady: ((Boolean) -> Unit)? = null
) {
    var reloadAttempt by remember(page) { mutableIntStateOf(0) }
    var loadingPage by remember(page, reloadAttempt) { mutableStateOf(true) }
    val bitmap by produceState<Bitmap?>(null, page, reloadAttempt) {
        loadingPage = true
        value = session.bitmap(page)
        loadingPage = false
    }
    androidx.compose.runtime.DisposableEffect(page, bitmap != null, onBitmapReady != null) {
        onBitmapReady?.invoke(bitmap != null)
        onDispose { onBitmapReady?.invoke(false) }
    }
    var scale by remember(page) { mutableFloatStateOf(1f) }
    var offset by remember(page) { mutableStateOf(Offset.Zero) }
    var boxStart by remember(page) { mutableStateOf<Offset?>(null) }
    var boxEnd by remember(page) { mutableStateOf<Offset?>(null) }
    // A long press or a selection handle under the finger (2.2.3 §7.2): no pan, no turn.
    var selectingText by remember(page) { mutableStateOf(false) }

    LaunchedEffect(isCurrentPage, session.direction) {
        if (!isCurrentPage && scale > 1.01f) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    val palette = jerreaderPalette
    // Selections on a comic page take the light reading theme's colours
    // whatever the app's theme (2.5.0, the same values on iOS): the page is
    // white paper. A chosen selection colour still applies.
    val selectionPalette = remember(session.appearance.customSelectionColorHex) {
        ReaderSelectionVisualStyle.palette(
            ReaderAppearance(
                theme = ReaderThemeOption.LIGHT,
                customSelectionColorHex = session.appearance.customSelectionColorHex
            )
        )
    }
    val selectionFill = Color(selectionPalette.fillArgb.toInt())
    val selectionStroke = Color(selectionPalette.strokeArgb.toInt())
    val selectionSolid = selectionStroke.copy(alpha = 1f)

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .semantics { contentDescription = "第 ${page + 1} 页" }
    ) {
        val image = bitmap
        if (image == null) {
            if (loadingPage) {
                // iOS: the system's grey spinner.
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = palette.secondaryText
                )
            } else {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "第 ${page + 1} 页图片无法读取",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.secondaryText
                    )
                    // iOS: a tinted capsule.
                    com.jerreader.shared.ui.JerreaderTintedButton(text = "重新加载", onClick = { reloadAttempt += 1 })
                }
            }
            return@BoxWithConstraints
        }
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val fit = min(width / image.width, height / image.height)
        // 竖向条漫: the slot already has the page's shape; fill it, so pages meet without a seam.
        val drawn = if (webtoon != null) Size(width, height) else Size(image.width * fit, image.height * fit)
        val origin = Offset((width - drawn.width) / 2f, (height - drawn.height) / 2f)
        val center = Offset(width / 2f, height / 2f)

        fun contentPoint(point: Offset) = (point - center - offset) / scale + center
        fun unitPoint(point: Offset, clamped: Boolean): Offset? {
            val content = contentPoint(point)
            val x = (content.x - origin.x) / drawn.width
            val y = (content.y - origin.y) / drawn.height
            if (clamped) return Offset(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
            return if (x in 0f..1f && y in 0f..1f) Offset(x, y) else null
        }
        fun clampOffset(value: Offset): Offset {
            val maxX = max((drawn.width * scale - width) / 2f, 0f)
            val maxY = max((drawn.height * scale - height) / 2f, 0f)
            return Offset(value.x.coerceIn(-maxX, maxX), value.y.coerceIn(-maxY, maxY))
        }

        val highlight = session.highlight?.takeIf { it.page == page }
        val boxMode = session.boxSelectionMode
        val textSelection = session.textSelection?.takeIf { it.page == page }
        val handleRadiusPx = with(LocalDensity.current) { HANDLE_KNOB_RADIUS.toPx() }

        /** A unit point of the page where it is drawn now, zoom and pan included. */
        fun viewPoint(x: Double, y: Double) = Offset(
            (origin.x + x.toFloat() * drawn.width - center.x) * scale + center.x + offset.x,
            (origin.y + y.toFloat() * drawn.height - center.y) * scale + center.y + offset.y
        )

        /** The knobs of the selection's two handles, on screen; null without a selection here. */
        fun handleKnobs(): Pair<Offset, Offset>? {
            val current = session.textSelection?.takeIf { it.page == page } ?: return null
            val (start, end) = current.handleAnchors()
            fun knob(anchor: ComicTextSelection.HandleAnchor): Offset {
                val point = viewPoint(anchor.x, anchor.y)
                return point + Offset(0f, if (anchor.knobBelow) handleRadiusPx else -handleRadiusPx)
            }
            return knob(start) to knob(end)
        }
        SideEffect {
            if (isCurrentPage) {
                if (highlight != null) {
                    // The card keeps clear of the highlighted lines (2.2.3 §6.6).
                    val avoided = highlight.bounds
                    val contentLeft = origin.x + avoided.x.toFloat() * drawn.width
                    val contentTop = origin.y + avoided.y.toFloat() * drawn.height
                    val contentRight = contentLeft + avoided.width.toFloat() * drawn.width
                    val contentBottom = contentTop + avoided.height.toFloat() * drawn.height
                    val viewLeft = (contentLeft - center.x) * scale + center.x + offset.x
                    // 竖向条漫: where this page's slot sits in the list now.
                    val slotTop = webtoon?.top ?: 0f
                    val viewTop = (contentTop - center.y) * scale + center.y + offset.y + slotTop
                    val viewRight = (contentRight - center.x) * scale + center.x + offset.x
                    val viewBottom = (contentBottom - center.y) * scale + center.y + offset.y + slotTop
                    val current = session.selectionViewportBounds
                    if (current == null ||
                        abs(current.left - viewLeft) > 0.5f ||
                        abs(current.top - viewTop) > 0.5f ||
                        abs(current.right - viewRight) > 0.5f ||
                        abs(current.bottom - viewBottom) > 0.5f
                    ) {
                        session.selectionViewportBounds = RectF(viewLeft, viewTop, viewRight, viewBottom)
                    }
                } else if (session.selectionViewportBounds != null) {
                    session.selectionViewportBounds = null
                }
            }
        }

        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(page, image, width, height) {
                    // As iOS `ComicTapArbiter` (2.2.3 §6.6): an edge tap on a page
                    // not zoomed in acts at once; only the middle, or a zoomed
                    // page, waits to see whether a second tap makes it a zoom.
                    fun zoneAt(x: Float, zoomed: Boolean): ComicTapZone {
                        val policy = session.graph.translationSettings.preferences.value.readerEdgeMode
                        if (!policy.contains((x / density).toDouble(), (width / density).toDouble(), comic = true))
                            return ComicTapZone.MIDDLE
                        return ComicTapArbiter.zone(x, width, ComicTapArbiter.edgeWidth(width, 44.dp.toPx()), zoomed)
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (ComicTapArbiter.isSystemEdge(down.position.x, width, density)) return@awaitEachGesture
                        down.consume()
                        val first = waitForUpOrCancellation() ?: return@awaitEachGesture
                        first.consume()
                        // 2.10.0: while a card is open, or just closed, the tap is ReaderTapArbitration's
                        // first: a tap away from the card only closes it (and no page turns, no new card).
                        if (session.windowTapNeedsArbitration()) {
                            when (session.arbitrateWindowTap((first.position.x / density).toDouble(), (width / density).toDouble())) {
                                ReaderTapArbitration.Action.CLOSE_WINDOW,
                                ReaderTapArbitration.Action.NONE -> return@awaitEachGesture
                                else -> Unit
                            }
                        }
                        if (webtoon != null) {
                            // 竖向条漫: no edges to turn and no zoom to wait for.
                            session.focusPage(page)
                            session.tap(page, unitPoint(first.position, clamped = false), ComicTapZone.MIDDLE, down.uptimeMillis)
                            return@awaitEachGesture
                        }
                        val zoomedIn = scale > 1.01f
                        val zone = zoneAt(first.position.x, zoomedIn)
                        val tapped = first.position
                        fun single() = session.tap(page, unitPoint(tapped, clamped = false), zone, down.uptimeMillis)
                        if (!ComicTapArbiter.waitsForDoubleTap(zone, zoomedIn)) {
                            single()
                            return@awaitEachGesture
                        }
                        val secondDown = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
                            awaitFirstDown()
                        }
                        if (secondDown == null || ComicTapArbiter.isSystemEdge(secondDown.position.x, width, density)) {
                            single()
                            return@awaitEachGesture
                        }
                        secondDown.consume()
                        val secondZone = zoneAt(secondDown.position.x, zoomedIn)
                        if (!ComicTapArbiter.waitsForDoubleTap(secondZone, zoomedIn)) {
                            // As iOS: a touch on an edge is never half of a
                            // double tap, so both are taps of their own.
                            single()
                            val edgeUp = waitForUpOrCancellation() ?: return@awaitEachGesture
                            edgeUp.consume()
                            session.tap(
                                page,
                                unitPoint(edgeUp.position, clamped = false),
                                zoneAt(edgeUp.position.x, scale > 1.01f),
                                secondDown.uptimeMillis
                            )
                            return@awaitEachGesture
                        }
                        val second = waitForUpOrCancellation()
                        if (second == null) {
                            // The second touch became a drag or a pinch: the
                            // first was a tap after all.
                            single()
                            return@awaitEachGesture
                        }
                        second.consume()
                        // Zooming clears a long-press selection (§7.2).
                        session.clearSelection()
                        if (scale > 1.01f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                            offset = clampOffset((center - second.position) * (scale - 1f))
                        }
                        onZoomChange(scale > 1.01f)
                    }
                }
                .pointerInput(page, image, width, height, boxMode) {
                    // Keep both endpoints even when the finger lifts before the
                    // locator completes. A second pointer cancels the gesture.
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val press = if (boxMode) down else
                            awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                        val start = unitPoint(press.position, clamped = true) ?: return@awaitEachGesture
                        press.consume()
                        if (webtoon != null) session.focusPage(page)
                        onBoxing(true)
                        if (boxMode) {
                            boxStart = start
                            boxEnd = start
                        } else {
                            selectingText = true
                            session.pressText(page, start)
                        }
                        var released = false
                        var end = start
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                                if (change.id != press.id || change.isConsumed) break
                                change.consume()
                                end = unitPoint(change.position, clamped = true) ?: break
                                if (!boxMode && session.pressPhase == ComicReaderSession.PressPhase.FOUND) {
                                    boxStart = null
                                    boxEnd = null
                                    session.extendPressedSelection(end)
                                } else {
                                    boxStart = start
                                    boxEnd = end
                                }
                                if (!change.pressed) {
                                    released = true
                                    break
                                }
                            }
                        } finally {
                            selectingText = false
                            boxStart = null
                            boxEnd = null
                            onBoxing(false)
                            if (!released && !boxMode) session.clearSelection()
                        }
                        if (released) {
                            val rect = draggedComicBox(start, end, drawn, scale)
                            if (!boxMode) session.endPress(end, rect)
                            else if (rect != null) session.box(page, rect)
                        }
                    }
                }
                .pointerInput(page, image, width, height) {
                    // 竖向条漫 scrolls instead; pages there are not zoomed.
                    if (webtoon != null) return@pointerInput
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        val touchSlop = viewConfiguration.touchSlop
                        // One finger on a zoomed page pans only once it has moved
                        // past the touch slop, so a tap (or double tap) still lands.
                        var transforming = false
                        var travelled = Offset.Zero
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            // In 框选模式 one finger draws the box, never pans.
                            if (ComicTapArbiter.panOrZoom(
                                    pressedPointers = pressed,
                                    zoomedIn = scale > 1.01f,
                                    boxMode = session.boxSelectionMode,
                                    drawingBox = boxStart != null || selectingText
                                )
                            ) {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                if (!transforming) {
                                    travelled += pan
                                    transforming = pressed >= 2 || travelled.getDistance() > touchSlop
                                }
                                if (transforming) {
                                    // Zooming clears a long-press selection (§7.2).
                                    if (zoom != 1f && session.textSelection != null) session.clearSelection()
                                    scale = (scale * zoom).coerceIn(1f, 4f)
                                    offset = if (scale <= 1.01f) Offset.Zero else clampOffset(offset + pan)
                                    onZoomChange(scale > 1.01f)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(page, image, width, height) {
                    // The selection's handles come first (2.2.3 §6.6): a touch on
                    // one drags it, snapping to whole pieces; nothing is read and
                    // the page does not turn until it is let go.
                    val reach = 24.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val knobs = handleKnobs() ?: return@awaitEachGesture
                        val startDistance = (down.position - knobs.first).getDistance()
                        val endDistance = (down.position - knobs.second).getDistance()
                        val handle = when {
                            min(startDistance, endDistance) > reach -> return@awaitEachGesture
                            startDistance <= endDistance -> ComicTextSelection.Handle.START
                            else -> ComicTextSelection.Handle.END
                        }
                        down.consume()
                        selectingText = true
                        onBoxing(true)
                        session.beginHandleDrag()
                        // Where on the knob the finger took it; the knob follows the finger.
                        val grab = down.position -
                            if (handle == ComicTextSelection.Handle.START) knobs.first else knobs.second
                        val lifted = try {
                            drag(down.id) { change ->
                                change.consume()
                                unitPoint(change.position - grab, clamped = true)?.let { session.dragHandle(handle, it) }
                            }
                        } finally {
                            selectingText = false
                            onBoxing(false)
                        }
                        if (lifted) currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
                        session.endHandleDrag()
                    }
                }
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
            ) {
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = null,
                    contentScale = if (webtoon != null) ContentScale.FillBounds else ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
                // 整页翻译 (2.5.0): each translated block, erased and set
                // again, laid over its place; zoomed and panned with the page.
                val translatedTiles = session.pageTranslation.tiles(page)
                if (translatedTiles.isNotEmpty()) {
                    Canvas(
                        Modifier
                            .fillMaxSize()
                            .testTag("comic-page-translation-layer")
                            .semantics { contentDescription = "本页译文" }
                    ) {
                        translatedTiles.forEach { tile ->
                            val left = origin.x + tile.unit.x.toFloat() * drawn.width
                            val top = origin.y + tile.unit.y.toFloat() * drawn.height
                            val tileScaleX = tile.unit.width.toFloat() * drawn.width / tile.image.width.coerceAtLeast(1)
                            val tileScaleY = tile.unit.height.toFloat() * drawn.height / tile.image.height.coerceAtLeast(1)
                            withTransform({
                                this.translate(left, top)
                                // `this`: the page's own zoom is a variable named scale here.
                                this.scale(tileScaleX, tileScaleY, Offset.Zero)
                            }) {
                                drawImage(tile.image)
                            }
                        }
                    }
                }
                val flash = session.flash?.takeIf { it.first == page }?.second
                // Both 预扫 and 显示标记 (2.2.2 §6.4), as on iOS.
                val markers = ComicPrescan.markersToDraw(session.prescans, session.showsMarkers, session.markers[page])
                val selection = boxStart?.let { start ->
                    boxEnd?.let { end ->
                        ComicUnitRect(
                            min(start.x, end.x).toDouble(),
                            min(start.y, end.y).toDouble(),
                            abs(end.x - start.x).toDouble(),
                            abs(end.y - start.y).toDouble()
                        )
                    }
                } ?: flash

                // Each selection is one shape traced round its outer edge
                // (2.5.0), worked out in view pixels of the page picture.
                val frame = ComicSelectionOutline.Frame(
                    origin.x.toDouble(),
                    origin.y.toDouble(),
                    drawn.width.toDouble(),
                    drawn.height.toDouble()
                )
                // Where the tap landed, before its text is read (2.2.3 §4.4).
                val previewBlock = session.locatedPreview?.takeIf { it.page == page }?.block
                val previewPath = remember(previewBlock, frame) {
                    previewBlock?.let { block -> blockOutlinePath(frame, block, block.highlightRects) }
                }
                // A long-press selection: its pieces, and which way its text runs (§7.2).
                val selectedRects = textSelection?.rects.orEmpty()
                val selectionVertical = textSelection?.target?.block?.isVertical == true
                val selectionPath = remember(textSelection, frame) {
                    textSelection?.let { selected ->
                        ComicSelectionOutline.path(
                            ComicSelectionOutline.commands(
                                frame,
                                lines = selected.rects,
                                furigana = selected.furigana,
                                vertical = selected.target.block.isVertical,
                                glyphSize = selected.target.block.glyphSize
                            )
                        )
                    }
                }
                // In 译文 a block set in translation is highlighted by one plain
                // rounded box round the translated text, not the original's
                // columns and readings (2.5.0, as iOS); 原图 is unchanged.
                val translatedHighlight = highlight?.block?.let { block ->
                    session.pageTranslation.translatedTextBounds(page, block.bounds)
                }
                // The card's text, its lines and furigana as one shape (2.5.0).
                val highlightPath = remember(highlight, translatedHighlight, frame) {
                    highlight?.let { shown ->
                        translatedHighlight?.let { bounds ->
                            ComicSelectionOutline.path(
                                ComicSelectionOutline.commands(
                                    frame,
                                    lines = emptyList(),
                                    furigana = emptyList(),
                                    vertical = false,
                                    boxed = true,
                                    boxBounds = bounds
                                )
                            )
                        }
                            ?: shown.block?.let { block -> blockOutlinePath(frame, block, shown.rects) }
                            ?: ComicSelectionOutline.path(
                                ComicSelectionOutline.commands(frame, shown.rects, emptyList(), vertical = false, glyphSize = 0.0)
                            )
                    }
                }

                // 3.0.0 SPEC 9.4: a tapped balloon takes its colour outwards from the
                // finger; the picture is never washed.
                val tapped = session.tapEffect?.takeIf { it.highlight === highlight }
                fun inView(x: Double, y: Double) =
                    Offset(origin.x + x.toFloat() * drawn.width, origin.y + y.toFloat() * drawn.height)
                val tapPoint = tapped?.let { inView(it.tap.x.toDouble(), it.tap.y.toDouble()) } ?: Offset.Zero
                val tapCells = remember(tapped, frame, translatedHighlight) {
                    tapped?.let { effect ->
                        val block = effect.highlight.block
                        // The boxes the outline is drawn from: the translation's, a slanted
                        // block's one box, else its lines.
                        val lines = translatedHighlight?.let { listOf(it) }
                            ?: block?.takeIf { ComicSelectionOutline.isBoxed(it) }?.let { listOf(it.textBounds) }
                            ?: effect.highlight.rects
                        ReaderTapEffect.cells(
                            lines.map { line ->
                                androidx.compose.ui.geometry.Rect(
                                    inView(line.x, line.y),
                                    inView(line.x + line.width, line.y + line.height)
                                )
                            },
                            tapPoint,
                            vertical = translatedHighlight == null && block?.isVertical == true,
                            characters = effect.characters
                        )
                    }.orEmpty()
                }
                val tapEnd = ReaderTapEffect.durationMillis(tapCells).toFloat()
                val reduceMotion = LocalJerreaderReduceMotion.current
                val tapClock = remember(tapped) { Animatable(if (tapped == null || reduceMotion) tapEnd else 0f) }
                LaunchedEffect(tapClock) {
                    if (tapped == null) return@LaunchedEffect
                    if (tapClock.value < tapEnd) tapClock.animateTo(tapEnd, tween(tapEnd.toInt(), easing = LinearEasing))
                    session.finishTapEffect(tapped)
                }

                Canvas(Modifier.fillMaxSize()) {
                    val blockPad = 3.dp.toPx() / scale
                    fun place(rect: ComicUnitRect, pad: Float = blockPad) = Pair(
                        Offset(
                            origin.x + rect.x.toFloat() * drawn.width - pad,
                            origin.y + rect.y.toFloat() * drawn.height - pad
                        ),
                        Size(
                            rect.width.toFloat() * drawn.width + pad * 2f,
                            rect.height.toFloat() * drawn.height + pad * 2f
                        )
                    )
                    // The light palette's stroke, not the app's accent (2.5.0, as iOS).
                    val markerDash = ComicSelectionStyle.MARKER_DASH.map { it.dp.toPx() / scale }.toFloatArray()
                    markers.forEach { rect ->
                        val (topLeft, size) = place(rect)
                        drawRoundRect(
                            selectionStroke.copy(alpha = ComicSelectionStyle.MARKER_STROKE_ALPHA),
                            topLeft,
                            size,
                            CornerRadius(8.dp.toPx() / scale),
                            style = Stroke(
                                1.5.dp.toPx() / scale,
                                pathEffect = PathEffect.dashPathEffect(markerDash)
                            )
                        )
                    }
                    // One hairline round the outside of a selection (2.5.0).
                    val outline = Stroke(1.dp.toPx() / scale)
                    // Dashed and pale: located, not read yet.
                    previewPath?.let { path ->
                        drawPath(path, selectionFill.copy(alpha = ComicSelectionStyle.PREVIEW_FILL_ALPHA))
                        drawPath(
                            path,
                            selectionStroke.copy(alpha = ComicSelectionStyle.PREVIEW_STROKE_ALPHA),
                            style = Stroke(
                                1.dp.toPx() / scale,
                                pathEffect = PathEffect.dashPathEffect(
                                    ComicSelectionStyle.PREVIEW_DASH.map { it.dp.toPx() / scale }.toFloatArray()
                                )
                            )
                        )
                    }
                    // A long-press selection, one shape in the selection
                    // colour, with the stems of its handles (§7.2); it stands
                    // for the card's highlight while it is there.
                    if (selectedRects.isNotEmpty()) {
                        selectionPath?.let { path ->
                            drawPath(path, selectionFill)
                            drawPath(path, selectionStroke, style = outline)
                        }
                        val stem = 2.dp.toPx() / scale
                        fun content(x: Double, y: Double) =
                            Offset(origin.x + x.toFloat() * drawn.width, origin.y + y.toFloat() * drawn.height)
                        val first = selectedRects.first()
                        val last = selectedRects.last()
                        if (selectionVertical) {
                            drawLine(selectionSolid, content(first.x, first.y), content(first.x + first.width, first.y), stem)
                            drawLine(
                                selectionSolid,
                                content(last.x, last.y + last.height),
                                content(last.x + last.width, last.y + last.height),
                                stem
                            )
                        } else {
                            drawLine(selectionSolid, content(first.x, first.y), content(first.x, first.y + first.height), stem)
                            drawLine(
                                selectionSolid,
                                content(last.x + last.width, last.y),
                                content(last.x + last.width, last.y + last.height),
                                stem
                            )
                        }
                    }
                    // The card's text: one filled shape with a hairline round
                    // its outer edge (2.5.0; one box per line in 2.2.3).
                    if (selectedRects.isEmpty()) {
                        highlightPath?.let { path ->
                            if (tapped != null && tapClock.value < tapEnd) {
                                drawTapSpread(path, tapCells, tapClock.value, selectionFill)
                                drawTapRipple(tapPoint, tapClock.value, selectionFill, selectionStroke, 28.dp.toPx() / scale)
                            } else {
                                drawPath(path, selectionFill)
                                drawPath(path, selectionStroke, style = outline)
                            }
                        }
                    }
                    // A box being dragged (框选), as iOS's selection layer.
                    selection?.let { rect ->
                        val (topLeft, size) = place(rect)
                        val corner = CornerRadius(2.dp.toPx() / scale)
                        drawRoundRect(selectionFill.copy(alpha = ComicSelectionStyle.BOX_FILL_ALPHA), topLeft, size, corner)
                        drawRoundRect(
                            selectionStroke,
                            topLeft,
                            size,
                            corner,
                            style = Stroke(
                                2.dp.toPx() / scale,
                                pathEffect = PathEffect.dashPathEffect(
                                    ComicSelectionStyle.BOX_DASH.map { it.dp.toPx() / scale }.toFloatArray()
                                )
                            )
                        )
                    }
                }
            }
            // The handles' knobs, on top and unscaled; TalkBack reads them as
            // 选区起点 / 选区终点 with one-piece steps (2.2.3 §7.2). Their
            // touches are taken by the page's handle gesture above.
            handleKnobs()?.let { (startKnob, endKnob) ->
                ComicSelectionKnob(
                    center = startKnob,
                    label = "选区起点",
                    color = selectionSolid,
                    onExtend = { session.stepSelection(ComicTextSelection.Handle.START, 1) },
                    onShrink = { session.stepSelection(ComicTextSelection.Handle.START, -1) }
                )
                ComicSelectionKnob(
                    center = endKnob,
                    label = "选区终点",
                    color = selectionSolid,
                    onExtend = { session.stepSelection(ComicTextSelection.Handle.END, 1) },
                    onShrink = { session.stepSelection(ComicTextSelection.Handle.END, -1) }
                )
            }
        }
    }
}

/**
 * [block] (its [lines], furigana, direction and glyph size) as one outline in
 * view pixels; slanted lettering as a rounded box round its glyphs (2.5.0).
 */
private fun blockOutlinePath(
    frame: ComicSelectionOutline.Frame,
    block: MangaReadBlock,
    lines: List<ComicUnitRect>
): androidx.compose.ui.graphics.Path = ComicSelectionOutline.path(
    ComicSelectionOutline.commands(
        frame,
        lines = lines,
        furigana = block.furigana,
        vertical = block.isVertical,
        glyphSize = block.glyphSize,
        boxed = ComicSelectionOutline.isBoxed(block),
        boxBounds = block.textBounds
    )
)

/** The radius of a selection handle's knob (2.2.3 §7.2). */
private val HANDLE_KNOB_RADIUS = 9.dp

/** One handle of a long-press selection: its knob, and what TalkBack says and offers. */
@Composable
private fun ComicSelectionKnob(
    center: Offset,
    label: String,
    color: Color,
    onExtend: () -> Unit,
    onShrink: () -> Unit
) {
    val half = with(LocalDensity.current) { 22.dp.roundToPx() }
    Box(
        modifier = Modifier
            .offset { IntOffset(center.x.roundToInt() - half, center.y.roundToInt() - half) }
            .size(44.dp)
            .semantics {
                contentDescription = label
                customActions = listOf(
                    CustomAccessibilityAction("扩展一段") {
                        onExtend()
                        true
                    },
                    CustomAccessibilityAction("收缩一段") {
                        onShrink()
                        true
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(HANDLE_KNOB_RADIUS * 2)
                .background(color, CircleShape)
                .border(1.5.dp, Color.White.copy(alpha = 0.9f), CircleShape)
        )
    }
}

/** Where the comic's card was last placed, for the way it leaves. */
private class ComicLastWindow {
    var frame: androidx.compose.ui.geometry.Rect? = null
    var anchor: Offset? = null
    var page = 0
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ComicFloatingTranslationLayer(
    activity: ComponentActivity,
    session: ComicReaderSession,
    /** The standard layout: its bars stay on screen, so the card never covers them. */
    barsPinned: Boolean,
    /** Where the page area starts in this full-screen layer (below a pinned top bar). */
    pageTopPx: Int,
    /** How much a pinned bottom bar takes off the page area's bottom. */
    pageBottomInsetPx: Int,
    topChromeHeightPx: Int,
    bottomChromeHeightPx: Int,
    statusBarTopPx: Int,
    navBarBottomPx: Int,
    onCopy: (String) -> Unit
) {
    val graph = session.graph
    val translationPreferences by graph.translationSettings.preferences.collectAsState()
    val interfacePreferences by graph.appSettings.preferences.collectAsState()
    val aiSnapshot by session.aiActions.snapshots.collectAsState()
    val lensState by session.readingLens.state.collectAsState()
    val view = LocalView.current

    val cardState = session.card
    val placement = remember { ComicFloatingPlacement() }
    var cardDragX by remember(cardState?.id) { mutableFloatStateOf(0f) }
    var cardDragY by remember(cardState?.id) { mutableFloatStateOf(0f) }
    // The size the reader dragged this card to (3.0.0 SPEC 9.8); another card starts automatic.
    val userWindow = remember(cardState?.id) { ReaderWindowUserSize() }
    var floatingCardDragging by remember(cardState?.id) { mutableStateOf(false) }
    // 原文修订 of this card (2.6.0): edited in the card itself, which then
    // keeps above the keyboard as 追问 did (2.1.0); see `aiInputFocused` below.
    val revisionDraft = session.correctionDraft?.takeIf { it.cardId == cardState?.id }
    // Once the card had no room to edit in place, this edit stays in the dialog.
    var revisionInDialog by remember(revisionDraft?.cardId) { mutableStateOf(false) }
    // 查看这一块原图 from 更多 (2.2.3): the block's picture, enlarged.
    var showsBlockPicture by remember(cardState?.id) { mutableStateOf(false) }
    var showStandaloneAIModels by remember { mutableStateOf<(() -> Unit)?>(null) }

    // 2.10.0: the card's size as last placed (px), for the throw-to-dismiss rule's "four tenths of the window".
    val floatingCardSizePx = remember { IntArray(2) }
    val dragDensity = LocalDensity.current.density

    /**
     * The finger let go of the header after a drag: a fast enough throw, or a drag past 40% of the
     * card's own width or height, closes it (ReaderWindowDismissal, as the book's window). dp, dp/s.
     */
    fun finishFloatingCardDrag(dragX: Float, dragY: Float, velocityX: Float, velocityY: Float) {
        val dismisses = ReaderWindowDismissal.shouldDismiss(
            dragX = dragX.toDouble(),
            dragY = dragY.toDouble(),
            velocityX = velocityX.toDouble(),
            velocityY = velocityY.toDouble(),
            windowWidth = (floatingCardSizePx[0] / dragDensity).toDouble(),
            windowHeight = (floatingCardSizePx[1] / dragDensity).toDouble()
        )
        if (dismisses) session.dismissCard()
    }

    fun dragFloatingCard(dx: Float, dy: Float) {
        val restX = placement.originX
        val restY = placement.originY
        val x = (restX + cardDragX).coerceIn(placement.minX, placement.maxX)
        val y = (restY + cardDragY).coerceIn(placement.minY, placement.maxY)
        cardDragX = (x + dx).coerceIn(placement.minX, placement.maxX) - restX
        cardDragY = (y + dy).coerceIn(placement.minY, placement.maxY) - restY
    }

    // Auxiliary modals
    session.contextualLookupInput?.let { input ->
        key(input) {
            // The card's word, once the card counted it, is not counted again
            // by the sheet's first record (2.1.0 §8), as on the reader's card.
            var firstRecord by remember { mutableStateOf(true) }
            val recordSheetLookup: suspend (com.jerreader.shared.lexical.WordExplanation) ->
                com.jerreader.android.learning.LearningRecordRepository.RecordedLookup = { explanation ->
                val counted = com.jerreader.android.learning.LearningRecordRepository.sheetLookupCounts(
                    explanation,
                    session.countedLookupKey(cardState?.id).takeIf { firstRecord }
                )
                // Not counted again: the sheet shows the card's own line, with its 上次, as on iOS.
                val cardHint = session.lookupHint?.takeIf { it.first == cardState?.id }?.second
                val recorded = graph.learningRecords.recordLookupWithFeedback(
                    explanation = explanation,
                    sourceBookId = session.bookId,
                    sourceBookTitle = session.title.ifEmpty { null },
                    counted = counted,
                    encounter = if (counted) session.sheetEncounter(cardState?.id, explanation.sentenceContext, explanation.surfaceForm) else null
                )
                firstRecord = false
                if (counted) recorded else recorded.copy(countHint = cardHint)
            }
            ContextualLookupSheet(
                input = input,
                dictionary = { graph.offlineDictionary.japaneseChinese },
                bundledJapanese = { word, context -> graph.offlineDictionary.bundledJapanese(word, context) },
                lookup = remember { DefaultLexicalLookupService(offline = graph.offlineDictionary) },
                explanationService = (graph.translationService as? ContextExplanationService)
                    .takeIf { graph.translationSettings.isAIFeatureConfigured() },
                onRecord = { explanation -> recordSheetLookup(explanation).record },
                // 2.7.0: the hint line also says 已排进今天的复习 when 再查反馈 applied.
                recordWithFeedback = { explanation -> recordSheetLookup(explanation) },
                onAnalysis = { snapshot, result -> graph.learningRecords.updateContextualAnalysis(snapshot, result) },
                onFavorite = { snapshot, favorite ->
                    graph.learningRecords.setContextualFavorite(snapshot.lookupKey, favorite).also {
                        if (favorite) session.collectedFromSheet(cardState?.id, snapshot.lookupKey, snapshot.sentenceContext, snapshot.surfaceForm)
                    }
                },
                onDismiss = { session.contextualLookupInput = null },
                speech = graph.speechService
            )
        }
    }

    session.grammarDraft?.let { draft ->
        GrammarNoteEditor(draft, graph.learningRecords) { session.grammarDraft = null }
    }

    session.aiSourceModal?.let { data ->
        com.jerreader.shared.ui.JerreaderSheetDialog(
            title = "发送给模型的内容",
            onDismiss = { session.aiSourceModal = null },
            initialDetent = com.jerreader.shared.ui.JerreaderSheetDetent.Medium
        ) {
            AISourceSheet(source = data.source, sourceText = data.sourceText)
        }
    }

    session.aiFullTextModal?.let { data ->
        com.jerreader.shared.ui.JerreaderSheetDialog(
            title = data.title,
            onDismiss = { session.aiFullTextModal = null },
            initialDetent = com.jerreader.shared.ui.JerreaderSheetDetent.Medium
        ) {
            AIFullTextSheet(text = data.text)
        }
    }

    session.aiSetupOnReady?.let { onReady ->
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var errorMessage by remember { mutableStateOf<String?>(null) }
        com.jerreader.shared.ui.JerreaderSheetDialog(
            title = "先接入一个 AI 模型",
            onDismiss = { session.aiSetupOnReady = null },
            initialDetent = com.jerreader.shared.ui.JerreaderSheetDetent.Medium,
            actionLabel = null,
            leadingLabel = "取消",
            canDismiss = !busy
        ) {
            AISetupSheet(
                busy = busy,
                message = errorMessage,
                onSignIn = {
                    if (!busy) {
                        scope.launch {
                            busy = true
                            errorMessage = null
                            try {
                                val notice = ChatGPTPlanActions.signIn(activity, graph.translationSettings)
                                session.aiSetupOnReady = null
                                // iOS shows the sign-in notice as a toast for 4 seconds.
                                session.showToast(notice, forMillis = 4_000)
                                if (graph.translationSettings.isAIFeatureConfigured()) onReady()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: ChatGPTPlanError.Cancelled) {
                                // Closed by user.
                            } catch (error: Exception) {
                                errorMessage = AIProviderRequests.message(error)
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
                onEnterKey = {
                    session.aiSetupOnReady = null
                    showStandaloneAIModels = {
                        if (graph.translationSettings.isAIFeatureConfigured()) onReady()
                    }
                }
            )
        }
    }

    showStandaloneAIModels?.let { onClosed ->
        Surface(Modifier.fillMaxSize().jerreaderCanvasBackground()) {
            val requests = remember { AIProviderRequests.live(graph.configuredTranslationService) }
            AIModelsScreen(
                store = graph.translationSettings,
                requests = requests,
                backTitle = "阅读",
                onBack = {
                    showStandaloneAIModels = null
                    onClosed()
                }
            )
        }
        BackHandler {
            showStandaloneAIModels = null
            onClosed()
        }
    }

    // 原文修订 is edited in the card (2.6.0); a dialog only at an accessibility
    // text size or when the card has no room above the keyboard (§5.3).
    val editsInDialog = revisionDraft != null &&
        (revisionInDialog || LocalConfiguration.current.fontScale >= AccessibilityFontScale)
    if (revisionDraft != null && editsInDialog) {
        ComicSourceRevisionDialog(
            text = revisionDraft.text,
            isManualEntry = revisionDraft.isManualEntry,
            remembers = revisionDraft.remembers,
            canCommit = revisionDraft.text.isNotBlank() && revisionDraft.text.trim() != revisionDraft.original.trim(),
            onTextChange = session::updateCorrectionDraft,
            onConfirm = session::confirmCorrection,
            onDismiss = session::cancelCorrection,
            isPartial = cardState?.block?.isPartial == true
        )
    }

    // 3.0.0 SPEC 9.3: the closed card's paper goes back into its balloon.
    val lastWindow = remember { ComicLastWindow() }
    var closedWindow by remember { mutableStateOf<ReaderWindowClosing?>(null) }
    val closingWindow = remember(cardState == null) {
        val frame = lastWindow.frame.takeIf { cardState == null }
        lastWindow.frame = null
        frame?.let {
            ReaderWindowClosing(it, lastWindow.anchor.takeIf { lastWindow.page == session.currentPage })
        }
    }
    if (closingWindow != null && closingWindow !== closedWindow) {
        Box(Modifier.fillMaxSize()) {
            ReaderWindowClosingShell(closingWindow) { closedWindow = closingWindow }
        }
    }

    if (cardState == null) return
    // 手输 before anything is typed, in the dialog: no card yet, as iOS's 输入原文.
    if (editsInDialog && cardState.isManualEntry && cardState.block.text.isEmpty()) return

    val translation = cardState.translationState
    // 更多 › AI 解读 once the whole translation is in, on any card but a
    // sound effect's dictionary entry (2.2.3).
    val aiCard = (translation as? TranslationCardState.Success)
        ?.takeIf { !it.isStreaming && cardState.soundLookup == null }
        ?.let { success ->
            ReaderAIActions.Card(
                sourceText = success.sourceText,
                translation = success.result.translatedText,
                context = success.context,
                sourceLanguage = cardState.sourceLanguage
            )
        }
    val aiResultShowing = aiCard != null && aiSnapshot.card == aiCard && aiSnapshot.selected != null
    // Only an answer opened from 更多 (an AI answer or 让 AI 看图) or the open
    // 原文 section (2.6.0) lets the card take half of the safe area (2.2.3),
    // as on the reader's card; the reading lens answers in its own sheet.
    val aiResultUnfolded = aiResultShowing || cardState.vision != null || session.sourceExpanded

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val availableHeight = maxHeight
        val selectionGap = 14.dp

        // Opening the card hides the immersive bars; the standard ones stay.
        val chromeShown = barsPinned || session.chromeVisible
        val topSafeBarPx = if (chromeShown) maxOf(topChromeHeightPx, statusBarTopPx) else statusBarTopPx
        val bottomSafeBarPx = if (chromeShown) maxOf(bottomChromeHeightPx, navBarBottomPx) else navBarBottomPx
        val imeBottomPx = WindowInsets.ime.getBottom(density)

        val edgeGap = ReaderInterfaceDefaults.FLOATING_CARD_EDGE_GAP_DP.dp
        val safeTop = (with(density) { topSafeBarPx.toDp() } + edgeGap).coerceAtMost(availableHeight)
        // 修订 in the card's 原文 section (2.6.0) while the card can be at
        // least a one-line field's height above the keyboard (178, iOS
        // `ReaderComicSourceEditorPlan.oneLine`); else the dialog, for the
        // rest of this edit. The open section lets the card take half of the
        // safe area, as below.
        val restingRoom = (availableHeight - with(density) { bottomSafeBarPx.toDp() } - edgeGap - safeTop)
            .coerceAtLeast(0.dp)
        val keyboardRoom = availableHeight - with(density) { maxOf(bottomSafeBarPx, imeBottomPx).toDp() } - edgeGap - safeTop
        val editRoom = minOf(
            maxOf(restingRoom * 0.5f, (availableHeight * 0.30f).coerceAtLeast(166.dp)),
            keyboardRoom
        )
        // A card the reader made too low or too narrow to type in: the dialog, as iOS.
        val ownSize = userWindow.shown
        if (revisionDraft != null && !editsInDialog && (editRoom < TranslationSourceEditorPlan.ONE_LINE ||
                ownSize != null && (ownSize.height < TranslationSourceEditorPlan.ONE_LINE ||
                    !TranslationCardHeaderMetrics.headerHoldsSourceToggle(ownSize.width)))) {
            SideEffect { revisionInDialog = true }
        }
        val editsInCard = revisionDraft != null && !editsInDialog
        // The card keeps above the keyboard and skips the avoidance while it
        // is edited (2.1.0's 追问, 2.6.0's 原文修订); once the keyboard is
        // put away it goes back to its place by the balloon.
        val aiInputFocused = editsInCard && imeBottomPx > 0
        val effectiveBottomBarPx = if (aiInputFocused) maxOf(bottomSafeBarPx, imeBottomPx) else bottomSafeBarPx
        val restingSafeBottom = (availableHeight - with(density) { bottomSafeBarPx.toDp() } - edgeGap)
            .coerceAtLeast(safeTop)
        val safeBottom = (availableHeight - with(density) { effectiveBottomBarPx.toDp() } - edgeGap)
            .coerceAtLeast(safeTop)

        // The page reports the block in the page area's coordinates; this
        // layer covers the whole screen, so the standard layout's top bar is
        // added back, and what the bars hide of the block does not count.
        val pageAreaTopPx = pageTopPx.toFloat()
        val pageAreaBottomPx = maxOf(constraints.maxHeight.toFloat() - pageBottomInsetPx, pageAreaTopPx)
        val anchorBounds = session.selectionViewportBounds?.let { bounds ->
            RectF(
                bounds.left,
                (bounds.top + pageAreaTopPx).coerceIn(pageAreaTopPx, pageAreaBottomPx),
                bounds.right,
                (bounds.bottom + pageAreaTopPx).coerceIn(pageAreaTopPx, pageAreaBottomPx)
            )
        }
        val rawAnchorTop = anchorBounds?.let { with(density) { it.top.toDp() }.coerceIn(0.dp, availableHeight) } ?: safeTop
        val rawAnchorBottom = anchorBounds?.let { with(density) { it.bottom.toDp() }.coerceIn(0.dp, availableHeight) } ?: safeTop

        val selectionTop = rawAnchorTop.coerceIn(safeTop, safeBottom)
        val selectionBottom = rawAnchorBottom.coerceIn(selectionTop, safeBottom)
        val roomBelow = (safeBottom - selectionBottom - selectionGap).coerceAtLeast(0.dp)
        val roomAbove = (selectionTop - safeTop - selectionGap).coerceAtLeast(0.dp)
        val safeSpan = (safeBottom - safeTop).coerceAtLeast(1.dp)
        // The same sizes as the reader's card since 2.2.3, as on iOS: the
        // card holds only the translation now, its reading being in 更多.
        // 108, iOS `minimumOverlayCardHeight`: the card's own 88 plus its header.
        val minimumCardHeight = minOf(108.dp, safeSpan)
        val standardCardHeight = (availableHeight * 0.30f).coerceAtLeast(166.dp)
        val preferredCardHeight = minOf(
            if (aiResultUnfolded) {
                maxOf((restingSafeBottom - safeTop).coerceAtLeast(1.dp) * 0.5f, standardCardHeight)
            } else {
                standardCardHeight
            },
            safeSpan
        )
        val aboveFits = roomAbove >= minimumCardHeight
        val belowFits = roomBelow >= minimumCardHeight
        val placeBelow = when {
            aboveFits && belowFits -> roomBelow > roomAbove
            belowFits -> true
            aboveFits -> false
            else -> roomBelow > roomAbove
        }

        val topBannerHeight = if (aiResultUnfolded) preferredCardHeight else minOf(preferredCardHeight, availableHeight * 0.30f)
        val topBannerCollides = anchorBounds != null &&
            rawAnchorTop < safeTop + topBannerHeight + selectionGap &&
            rawAnchorBottom > safeTop - selectionGap
        val useTopBanner = translationPreferences.displayMode == TranslationDisplayMode.TOP_BANNER && !topBannerCollides

        // 2.10.0 (R1-窗口-2): the book's window placement, ReaderWindowPlacement through
        // readerWindowPlacement, as iOS gives the comic's card the same ReaderWindowLayout as a book's:
        // the block is the focus and the selection (a comic has no vertical columns), the header is 44
        // and no action row. The exceptions stay with this caller, as on iOS: 让 AI 看图, an open 原文
        // and 原文修订 lift the cap to half the safe area (preferredCardHeight, raisedLimitDp), the
        // keyboard of 原文修订 (aboveKeyboard) and 顶部悬浮 (atTop).
        // A vision result adds a second panel. Measure it at its own height,
        // not at the height left behind by the shorter translation or spinner.
        val windowLayout = remember(cardState.id, cardState.vision) { ReaderWindowLayoutState() }
        val scrollProbe = remember(cardState.id) { TranslationCardScrollProbe() }
        val safeTopPx = with(density) { safeTop.toPx() }
        val safeBottomPx = with(density) { safeBottom.toPx() }
        val layerWidthPx = constraints.maxWidth.toFloat()
        val layerHeightPx = constraints.maxHeight.toFloat()
        val bodyLineHeightDp = with(density) {
            CardBodyText.LINE_HEIGHT_SP.sp.toPx().roundToInt() / density.density.toDouble()
        }
        val raisedLimit = if (aiResultUnfolded) with(density) { preferredCardHeight.toPx() } / density.density else null
        val paperState = rememberReaderPaper("comic", com.jerreader.shared.ui.surfaceHasBlur(), translationPreferences.windowOpacity)
        val cardModifier = Modifier.readerWindowPlacement(
            state = windowLayout,
            request = {
                val block = anchorBounds ?: RectF(0f, 0f, 0f, 0f)
                ReaderWindowLayoutRequest(
                    density = density.density,
                    layerWidthPx = layerWidthPx,
                    layerHeightPx = layerHeightPx,
                    safe = RectF(0f, safeTopPx, layerWidthPx, safeBottomPx),
                    focus = block,
                    selection = block,
                    vertical = false,
                    kind = ReaderWindowPlacement.Kind.TRANSLATION,
                    // The header (44) and the body's top padding (2).
                    fixedHeightDp = 46.0,
                    lineHeightDp = bodyLineHeightDp,
                    dragging = floatingCardDragging,
                    userSize = userWindow.size,
                    userOriginPx = if (userWindow.size != null || cardDragX != 0f || cardDragY != 0f) {
                        Offset(placement.originX + cardDragX, placement.originY + cardDragY)
                    } else null,
                    raisedLimitDp = raisedLimit?.toDouble(),
                    aboveKeyboard = aiInputFocused,
                    atTop = useTopBanner
                )
            },
            probe = scrollProbe,
            onPlaced = { x, y, width, height ->
                floatingCardSizePx[0] = width
                floatingCardSizePx[1] = height
                lastWindow.frame = androidx.compose.ui.geometry.Rect(
                    x.toFloat(), y.toFloat(), (x + width).toFloat(), (y + height).toFloat()
                )
                lastWindow.anchor = anchorBounds?.let { Offset(it.centerX(), it.centerY()) }
                lastWindow.page = cardState.page
                // Expansion can nudge a dragged card clear of the balloon. Use that
                // settled position on the next resize and at the start of a new drag.
                // The keyboard only moves it temporarily.
                if (userWindow.size == null && !floatingCardDragging && !aiInputFocused) {
                    placement.originX = x - cardDragX
                    placement.originY = y - cardDragY
                }
                placement.minX = windowLayout.minX
                placement.maxX = windowLayout.maxX
                placement.minY = windowLayout.minY
                placement.maxY = windowLayout.maxY
                if (com.jerreader.android.BuildConfig.DEBUG) {
                    session.cardFrameForTesting = RectF(x.toFloat(), y.toFloat(), (x + width).toFloat(), (y + height).toFloat())
                    session.cardAnchorForTesting = anchorBounds?.let { RectF(it) }
                }
            }
        )

        val soundLookup = cardState.soundLookup
        val isSoundCard = soundLookup != null ||
            (translation is TranslationCardState.Loading && cardState.prefersSoundLookup)
        // The block's picture over 原文修订's field (2.6.0).
        val editorPicture by produceState<ImageBitmap?>(null, cardState.id, editsInCard) {
            value = if (editsInCard && cardState.hasLocation) session.blockPicture(cardState)?.asImageBitmap() else null
        }

        // While the keyboard is up for 原文修订, a tap on the page only puts
        // it away (2.6.0, as HIG popovers keep what was typed): the card stays
        // in the edit; the next tap reaches the page.
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        if (aiInputFocused) {
            Box(
                Modifier
                    .fillMaxSize()
                    .testTag("comic_revision_keyboard_dismiss")
                    .pointerInput(Unit) {
                        detectTapGestures {
                            focusManager.clearFocus()
                            keyboard?.hide()
                        }
                    }
            )
        }

        TranslationCardSurface(
            modifier = cardModifier.testTag("comic_floating_translation_card"),
            // 3.0.0 SPEC 9.3: out of the tapped balloon.
            origin = { anchorBounds?.let { Offset(it.centerX(), it.centerY()) } },
            dragging = floatingCardDragging || userWindow.resizing,
            sized = userWindow.shown,
            corners = {
                ReaderWindowCorners(
                    userSize = userWindow,
                    window = windowLayout,
                    onMoved = { x, y ->
                        placement.originX = x
                        placement.originY = y
                        cardDragX = 0f
                        cardDragY = 0f
                    },
                    onReset = {
                        cardDragX = 0f
                        cardDragY = 0f
                    }
                )
            },
            // From where it came (2.6.0): under the balloon it comes down, above it rises (the side the
            // placement is expected to take: the more roomy one, which it keeps once settled).
            rise = if (!useTopBanner && placeBelow) (-12).dp else 12.dp,
            // 窗口不透明度 (2.10.0): the paper over the blurred page, as the book's window.
            // A white balloon stays white after blur. Dark glass needs a
            // backing tint beneath the user-controlled paper layer.
            windowOpacity = if (jerreaderPalette.isDark && paperState.available)
                0.54 + 0.46 * paperState.opacity else paperState.opacity,
            blurLevel = paperState.level
        ) {
            // 点词对照 (2.10.0): not while it streams, a sound effect's dictionary card or 修订 is open.
            val comicSuccess = translation as? TranslationCardState.Success
            val alignment = com.jerreader.android.reader.rememberWindowAlignment(
                graph = graph,
                sourceText = if (isSoundCard) "" else cardState.block.text,
                translatedText = comicSuccess?.takeUnless { it.isStreaming }?.result?.translatedText.orEmpty(),
                sourceLanguage = cardState.sourceLanguage,
                isAiTranslation = comicSuccess?.result?.answerSource?.isAIModel == true,
                revising = revisionDraft != null
            )
            TranslationCard(
                state = translation,
                requestSourceLanguage = cardState.sourceLanguage,
                requestTargetLanguage = cardState.targetLanguage ?: translationPreferences.targetLanguage,
                // iOS `loadingTitle` / `loadingDetail`, as on the reader's card.
                loadingDetail = when {
                    cardState.prefersSoundLookup -> "正在查询本地词典…"
                    translationPreferences.providerMode == TranslationProviderMode.ON_DEVICE ->
                        "使用已下载的语言包离线翻译；尚未下载时请到“设置 → 翻译与 AI → 离线资源”准备。"
                    else -> "正在安全请求所选 AI 服务"
                },
                // The caption says what a book card's does (2.6.0); a sound
                // effect's says 拟声词 · 词典 and names no translator.
                // 2.9.0: a block already in Chinese for a Chinese target says 已是中文 and shows what was read.
                directionOverride = when {
                    isSoundCard -> "拟声词 · 词典"
                    (translation as? TranslationCardState.Success)?.result?.let(ComicCardLanguages::isAlreadyChinese) == true ->
                        ComicPageTranslationPolicy.ALREADY_CHINESE
                    else -> null
                },
                // What was read off the page (2.6.0; the caption's 原文：… in
                // 2.5.0): 原文 before 关闭 opens it under the translation,
                // with 注音 and 修订 (原文修订, edited in that section).
                source = TranslationCardSource(
                    text = cardState.block.text,
                    language = cardState.sourceLanguage,
                    isPartial = cardState.block.isPartial,
                    isRevised = cardState.isRevised,
                    isSoundEffect = isSoundCard,
                    isExpanded = session.sourceExpanded,
                    onToggleExpanded = session::toggleSourceExpanded,
                    showsFurigana = session.sourceFurigana,
                    onToggleFurigana = session::toggleSourceFurigana,
                    furigana = {
                        JapaneseFuriganaText(cardState.block.text, graph.offlineDictionary, Modifier.fillMaxWidth())
                    },
                    onRevise = { session.beginCorrection() },
                    alignment = alignment?.takeIf { revisionDraft == null }?.asSourceAlignment(),
                    // 语言 (2.9.0): this card's source and target, and 本书都用这个源语言.
                    languages = TranslationCardLanguages(
                        sourceChoice = cardState.sourceChoice,
                        detectedSource = cardState.sourceLanguage,
                        target = cardState.targetLanguage ?: translationPreferences.targetLanguage,
                        recognisedSource = cardState.recognisedLanguage,
                        bookSourceLanguage = session.bookSourceLanguage,
                        onUseSourceForBook = session::useSourceLanguageForBook,
                        onChange = session::changeCardLanguages
                    )
                ),
                sourceEditor = revisionDraft?.takeIf { editsInCard }?.let { draft ->
                    TranslationSourceEditorState(
                        draft = draft.text,
                        original = draft.original,
                        remembers = draft.remembers,
                        isManualEntry = draft.isManualEntry,
                        isPartial = cardState.block.isPartial && !draft.isManualEntry,
                        language = cardState.sourceLanguage,
                        hasPicture = cardState.hasLocation,
                        picture = editorPicture,
                        isVerticalBlock = cardState.block.isVertical,
                        onShowPicture = {
                            focusManager.clearFocus()
                            keyboard?.hide()
                            showsBlockPicture = true
                        },
                        onChange = session::updateCorrectionDraft,
                        onCommit = session::confirmCorrection,
                        onCancel = session::cancelCorrection
                    )
                },
                loadingTitle = when {
                    isSoundCard -> "正在查询词典…"
                    translationPreferences.providerMode == TranslationProviderMode.ON_DEVICE -> "正在准备 Android 本机翻译…"
                    else -> "正在翻译…"
                },
                // What can be done about the reading, in 更多 since 2.2.3 (it
                // was the card's first layer in 2.2.3 §6.6).
                // 更多's first row (3.0.0, as the book's window).
                menuHeader = { ReaderPaperControls(paperState, quick = true) },
                subjectMenuEntries = comicReadingMenuEntries(
                    session = session,
                    card = cardState,
                    onShowBlockPicture = { showsBlockPicture = true }
                ),
                // 让 AI 看图, once asked for, under the translation in every phase.
                compactFailure = cardState.vision is ComicVisionPhase.Failed,
                belowTranslation = cardState.vision?.let { vision ->
                    @Composable { ComicVisionPanel(session = session, card = cardState, vision = vision) }
                },
                japaneseFuriganaEnabled = interfacePreferences.japaneseFuriganaEnabled && soundLookup == null,
                // iOS offers 日语注音 in every phase when the request reads or
                // writes Japanese, on any card but a sound effect's.
                onToggleFurigana = if (!isSoundCard && (
                        ((translation as? TranslationCardState.Success)?.result?.targetLanguage
                            ?: cardState.targetLanguage ?: translationPreferences.targetLanguage) == LanguageCode.JAPANESE
                    )
                ) {
                    { graph.appSettings.updateJapaneseFurigana(!interfacePreferences.japaneseFuriganaEnabled) }
                } else {
                    null
                },
                translationContent = { success ->
                    if (soundLookup != null) {
                        ComicSoundEntry(lookup = soundLookup)
                    } else {
                        if (ComicCardLanguages.isAlreadyChinese(success.result)) {
                            Text(
                                ComicPageTranslationPolicy.ALREADY_CHINESE,
                                style = MaterialTheme.typography.bodySmall,
                                color = jerreaderPalette.secondaryText
                            )
                        }
                        if (interfacePreferences.japaneseFuriganaEnabled &&
                            success.result.targetLanguage == LanguageCode.JAPANESE
                        ) {
                            JapaneseFuriganaText(
                                success.result.translatedText,
                                graph.offlineDictionary,
                                Modifier.fillMaxWidth()
                            )
                        } else {
                            // With the ink dot while it is still being written (2.6.0).
                            TranslationCardText(
                                text = success.result.translatedText,
                                isStreaming = success.isStreaming,
                                language = success.result.targetLanguage,
                                highlights = alignment?.translationHighlights.orEmpty(),
                                waiting = alignment?.waiting == true
                            )
                        }
                    }
                },
                onDismiss = session::dismissCard,
                onRetry = session::retry,
                onCopy = onCopy,
                onOpenSettings = { session.openSettings(atTranslation = true) },
                // 2.9.0: 已是中文 has no translation to keep (it would store the reading as its own translation).
                onFavorite = if (
                    soundLookup == null &&
                    (translation as? TranslationCardState.Success)?.result?.let(ComicCardLanguages::isAlreadyChinese) != true
                ) {
                    session::favoriteCurrentTranslation
                } else {
                    null
                },
                isFavorited = session.isCurrentCardFavorited,
                isSpeaking = com.jerreader.android.speech.SpeechFeatureAvailability.IS_ENABLED &&
                    graph.speechService.isSpeaking.collectAsState().value &&
                    graph.speechService.speakingText.collectAsState().value == cardState.block.text.trim(),
                onToggleSpeak = if (com.jerreader.android.speech.SpeechFeatureAvailability.IS_ENABLED) {
                    session::toggleSpeakCurrentCard
                } else {
                    null
                },
                onChangeSourceLanguage = session::changeCurrentSourceLanguage,
                // 更多 › AI 解读 (2.5.0): the lens sheet on 读懂这段; with no AI
                // set up, 先接入一个 AI 模型 first, then the sheet.
                onLens = if (soundLookup == null) {
                    {
                        if (aiCard != null) {
                            session.withAIModel(aiCard) { session.openReadingLens() }
                        } else {
                            session.openReadingLens()
                        }
                    }
                } else {
                    null
                },
                // 更多 › 查词典 (2.5.0, as iOS): the lookup sheet on what was read.
                onLookUpWord = { session.openContextualLookupForCurrentCard() },
                offersLookUpForAnyText = true,
                isRetryCoolingDown = session.isRetryCoolingDown,
                // 上次见 (2.7.0): another place the word was met; a tap opens its detail over the comic.
                previousEncounterRow = session.previousEncounter?.takeIf { it.first == cardState.id }?.second?.let { line ->
                    @Composable {
                        val crop = remember(line.cropFileName) { graph.learningRecords.cropFile(line.cropFileName) }
                        PreviousEncounterRow(
                            line = line,
                            cropFile = crop,
                            onClick = { session.previousEncounterWordKey = line.lookupKey }
                        )
                    }
                },
                isInVocabulary = session.vocabularyCardId == cardState.id,
                onAddToVocabulary = if (session.countedLookupKey(cardState.id) != null &&
                    translation is TranslationCardState.Success &&
                    !translation.isStreaming
                ) {
                    session::addCurrentToVocabulary
                } else {
                    null
                },
                scrollProbe = scrollProbe,
                onDrag = ::dragFloatingCard,
                onDraggingChange = { floatingCardDragging = it },
                onDragEnd = ::finishFloatingCardDrag
            )
        }
    }

    // The sheets opened from 更多 draw over the card.
    if (showsBlockPicture) {
        ComicBlockPictureDialog(session = session, card = cardState, onDismiss = { showsBlockPicture = false })
    }

    // 更多 › AI 解读: iOS `ReaderContextExplanationSheet`.
    lensState?.let { shown ->
        com.jerreader.shared.ui.JerreaderSheetDialog(
            title = if (shown.mode == null) "AI 句子结构分析" else "AI 解读",
            onDismiss = session.readingLens::dismiss,
            initialDetent = com.jerreader.shared.ui.JerreaderSheetDetent.Medium
        ) {
            AIReadingLensSheet(
                state = shown,
                onSelectMode = session.readingLens::select,
                onRetry = session.readingLens::retry,
                saveGrammarNote = { answer ->
                    session.grammarNoteDraft(answer.explanation)?.let { draft ->
                        SaveGrammarNoteButton(draft = draft, repository = graph.learningRecords)
                    }
                },
                onAnswered = {
                    if (translationPreferences.translationHapticsEnabled) {
                        view.performHapticFeedback(
                            if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM
                            else android.view.HapticFeedbackConstants.CONTEXT_CLICK
                        )
                    }
                }
            )
        }
    }
}

/**
 * Runs [run] now with a model set up; otherwise 先接入一个 AI 模型 opens, and
 * once a model is set up from it [run] runs, if [aiCard] is still the card's.
 */
private fun ComicReaderSession.withAIModel(aiCard: ReaderAIActions.Card, run: () -> Unit) {
    if (graph.translationSettings.isAIFeatureConfigured()) {
        run()
    } else {
        aiSetupOnReady = {
            val latest = card?.translationState as? TranslationCardState.Success
            if (latest != null && latest.sourceText == aiCard.sourceText) run()
        }
    }
}

/**
 * The comic group of 更多 (2.2.3), as on iOS: 原文修订 (2.6.0; 改字 before),
 * which opens the card's 原文 section in 修订; when only part of the block
 * was read, a line saying so, 查看这一块原图 and 调整范围 (框选模式); then
 * 让 AI 看图 and, last, 这不是字 (with its 5-second 撤销). The last two need a
 * place on the page. What was read is in the card's 原文 section (2.6.0).
 * Nothing while there is no text yet (手输 before anything is typed).
 */
private fun comicReadingMenuEntries(
    session: ComicReaderSession,
    card: ComicCardState,
    onShowBlockPicture: () -> Unit
): List<TranslationMenuEntry> {
    val text = card.block.text
    if (text.isEmpty()) return emptyList()
    return buildList<TranslationMenuEntry> {
        if (card.block.isPartial && card.hasLocation) {
            add(TranslationMenuEntry.Note("只读到部分"))
            add(TranslationMenuEntry.Action("查看这一块原图", JerreaderIcon.PHOTO, run = onShowBlockPicture))
            // iOS `crop`.
            add(TranslationMenuEntry.Action("调整范围", JerreaderIcon.CROP, run = session::beginBoxSelection))
        }
        if (card.hasLocation) {
            add(
                TranslationMenuEntry.Action(
                    title = "让 AI 看图",
                    icon = JerreaderIcon.EYE,
                    enabled = card.vision !is ComicVisionPhase.Loading,
                    run = session::askAIToRead
                )
            )
            add(
                TranslationMenuEntry.Action(
                    title = "这不是字",
                    icon = JerreaderIcon.CLOSE_CIRCLE,
                    destructive = true,
                    run = session::markNotText
                )
            )
        }
    }
}

/**
 * 查看这一块原图 (2.2.3), as iOS `ReaderComicBlockImageSheet`: a sheet titled
 * 原图 with 完成. Fit the entire crop below the title, including tall dialogue.
 */
@Composable
private fun ComicBlockPictureDialog(session: ComicReaderSession, card: ComicCardState, onDismiss: () -> Unit) {
    val picture by produceState<Bitmap?>(null, card.id) {
        value = session.blockPicture(card)
    }
    val shown = picture ?: return
    com.jerreader.shared.ui.JerreaderSheetDialog(
        title = "原图",
        onDismiss = onDismiss,
        initialDetent = com.jerreader.shared.ui.JerreaderSheetDetent.Medium,
        // iOS `ReaderComicBlockImageSheet`: 原图 leading, 完成 trailing, a hairline under them.
        leadingTitle = true
    ) {
        com.jerreader.shared.ui.JerreaderDivider(color = jerreaderPalette.line)
        Image(
            bitmap = shown.asImageBitmap(),
            contentDescription = "这一块的原图",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(16.dp)
                .testTag("comic_partial_thumbnail")
        )
    }
}

/**
 * 阅读导航 as the comic reader opens it, on 书签 (iOS `ReaderNavigationSheet`). A comic has
 * no contents or markers here, and no text to search.
 */
@Composable
private fun ComicBookmarksSheet(
    session: ComicReaderSession,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var searchPhase by remember { mutableStateOf(BookSearchPhase.IDLE) }
    com.jerreader.shared.ui.JerreaderSheetDialog(
        title = "阅读导航",
        onDismiss = onDismiss,
        initialDetent = com.jerreader.shared.ui.JerreaderSheetDetent.Medium
    ) {
        ReaderNavigationPanel(
            initialSection = 2,
            chapters = emptyList(),
            bookmarks = session.bookmarks.map { it.toNavigationItem() },
            annotations = emptyList(),
            searchQuery = query,
            searchResults = emptyList(),
            isSearching = false,
            searchMessage = com.jerreader.shared.ui.SEARCH_UNAVAILABLE_MESSAGE,
            phase = searchPhase,
            onSearchQueryChange = {
                query = it
                searchPhase = BookSearchPhase.IDLE
            },
            onSearch = { searchPhase = BookSearchPhase.FAILED },
            onSelectSearchResult = {},
            onSelectChapter = {},
            onSelectBookmark = { id -> session.bookmarks.firstOrNull { it.id == id }?.let(session::jumpToBookmark) },
            onDeleteBookmark = session::deleteBookmark,
            onSelectAnnotation = {},
            onEditAnnotation = {},
            onDeleteAnnotation = {}
        )
    }
}

/**
 * From this system text size (Android's accessibility sizes start at 1.5) 原文修订
 * is typed in a dialog (2.6.0, CARD_REDESIGN §5.3): the card's 44 header does
 * not grow with it.
 */
private const val AccessibilityFontScale = 1.5f

/** Coordinates have already been unzoomed. Reject tiny drags in display pixels. */
internal fun draggedComicBox(start: Offset, end: Offset, drawn: Size, zoom: Float): ComicUnitRect? {
    val width = abs(end.x - start.x)
    val height = abs(end.y - start.y)
    if (width * drawn.width * zoom < 12f || height * drawn.height * zoom < 12f) return null
    return ComicUnitRect(
        min(start.x, end.x).toDouble(), min(start.y, end.y).toDouble(),
        width.toDouble(), height.toDouble()
    )
}

// The pager owns the two real pages and all input. Paint the fold from the
// visible page only. Returning to zero leaves both pixels and progress intact.
private fun Modifier.paperFold(offset: () -> Float) = drawWithContent {
    val distance = offset().coerceIn(-1f, 1f)
    val progress = kotlin.math.abs(distance)
    drawContent()
    if (progress > 0.001f && progress < 0.999f) {
        val width = size.width * 0.12f * kotlin.math.sin(Math.PI * progress).toFloat()
        val right = distance > 0
        val boundary = if (right) size.width else 0f
        val side = if (right) -1f else 1f
        val left = if (right) boundary - width else 0f
        // One overlay per side. Drawing the underlying page repeatedly here also
        // repaints every translated tile and the selection layer on each frame.
        val tip = boundary + side * width
        val fold = androidx.compose.ui.graphics.Path().apply {
            moveTo(boundary, 0f)
            lineTo(tip, size.height * .035f)
            cubicTo(tip - side * width * .42f, size.height * .33f,
                tip - side * width * .42f, size.height * .67f, tip, size.height * .965f)
            lineTo(boundary, size.height)
            close()
        }
        val shadow = listOf(Color.Transparent, Color.Black.copy(alpha = .24f))
        val shades = listOf(Color.White.copy(alpha = .90f), Color(0xfff7f3ed).copy(alpha = .72f),
            Color.White.copy(alpha = .90f), Color.Black.copy(alpha = .22f))
        drawRect(Brush.horizontalGradient(if (right) shadow else shadow.reversed(), left, left + width),
            topLeft = Offset(left, 0f), size = Size(width, size.height))
        drawPath(fold, Brush.horizontalGradient(if (right) shades else shades.reversed(), left, left + width))
    }
}
