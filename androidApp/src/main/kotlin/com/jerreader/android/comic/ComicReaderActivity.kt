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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.lexical.DefaultLexicalLookupService
import com.jerreader.android.reader.ComicSheetSettings
import com.jerreader.android.reader.ReaderAIActions
import com.jerreader.android.reader.ReaderSettingsSheet
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanError
import com.jerreader.android.ui.AIBarAction
import com.jerreader.android.ui.AIModelsScreen
import com.jerreader.android.ui.AIProviderRequests
import com.jerreader.android.ui.AISheetBar
import com.jerreader.android.ui.ChatGPTPlanActions
import com.jerreader.android.ui.ContextualLookupSheet
import com.jerreader.android.ui.GrammarNoteEditor
import com.jerreader.android.ui.JapaneseFuriganaText
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.library.ReaderInterfaceDefaults
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.translation.AIReadingAction
import com.jerreader.shared.translation.AIReadingLensMode
import com.jerreader.shared.translation.ContextExplanationService
import com.jerreader.shared.translation.TranslationDisplayMode
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.ui.AIFullTextSheet
import com.jerreader.shared.ui.AISetupSheet
import com.jerreader.shared.ui.AISourceSheet
import com.jerreader.shared.ui.JerreaderDivider
import com.jerreader.shared.ui.JerreaderElevation
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderMotion
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.JerreaderSpacing
import com.jerreader.shared.ui.JerreaderTheme
import com.jerreader.shared.ui.ReaderBottomChrome
import com.jerreader.shared.ui.ReaderFailureView
import com.jerreader.shared.ui.ReaderTopChrome
import com.jerreader.shared.ui.TranslationAIBar
import com.jerreader.shared.ui.TranslationCard
import com.jerreader.shared.ui.TranslationCardState
import com.jerreader.shared.ui.jerreaderCanvasBackground
import com.jerreader.shared.ui.jerreaderElevation
import com.jerreader.shared.ui.jerreaderPalette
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        if (bookId == null) {
            finish()
            return
        }
        val graph = (application as JerreaderApplication).graph
        val created = ComicReaderSession(graph, bookId, lifecycleScope)
        this.session = created
        setContent {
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

            Box(Modifier.fillMaxSize()) {
                JerreaderTheme(
                    accent = appPreferences.theme,
                    dark = darkPage,
                    backdropGlow = appPreferences.backdropGlow
                ) {
                    ComicReaderScreen(
                        activity = this@ComicReaderActivity,
                        session = created,
                        pageColor = Color(pageColorArgb),
                        onClose = ::finish,
                        onReopen = ::recreate
                    )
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

    companion object {
        const val EXTRA_BOOK_ID = "com.jerreader.android.comic.BOOK_ID"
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

private data class ComicPopupShift(val dx: Float, val dy: Float)

private class ComicFloatingPlacement {
    var originX = 0f
    var originY = 0f
    var minX = 0f
    var maxX = 0f
    var minY = 0f
    var maxY = 0f
}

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
    val navBarBottomDp = with(density) { navBarBottomPx.toDp() }

    var topChromeHeightPx by remember { mutableIntStateOf(0) }
    var bottomChromeHeightPx by remember { mutableIntStateOf(0) }

    val load = session.loadState
    val isStandardLayout = appPreferences.layoutMode == ReaderLayoutMode.STANDARD
    val chromeShown = isStandardLayout || session.chromeVisible || load !is ComicLoadState.Ready
    val palette = jerreaderPalette
    val topReservedDp = with(density) { if (isStandardLayout) topChromeHeightPx.toDp() else 0.dp }
    val bottomReservedDp = with(density) { if (isStandardLayout) bottomChromeHeightPx.toDp() else 0.dp }

    Box(Modifier.fillMaxSize().background(pageColor)) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(top = topReservedDp, bottom = bottomReservedDp)
        ) {
            when (load) {
                ComicLoadState.Loading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = palette.accent
                )
                is ComicLoadState.Failed -> ReaderFailureView(
                    message = load.message,
                    onBackToLibrary = onClose,
                    onReopen = onReopen
                )
                is ComicLoadState.Ready -> ComicPages(session = session, pageCount = load.pageCount)
            }
        }

        // Immersive edge reveal zones (aligned with ReaderActivity & iOS)
        if (!isStandardLayout && !chromeShown && load is ComicLoadState.Ready) {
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
                    onToggleBookmark = session::toggleBookmark,
                    onAppearance = { session.openSettings(atTranslation = false) },
                    pageColor = pageColor,
                    transparency = appPreferences.topBarTransparency,
                    topInset = statusBarTopDp,
                    onCompanion = null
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
                        progress = if (pageCount > 1) session.currentPage.toDouble() / (pageCount - 1) else 0.0,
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
                        leftPageLabel = if (isRtl) "下一页" else "上一页",
                        rightPageLabel = if (isRtl) "上一页" else "下一页",
                        progressRightToLeft = isRtl
                    )
                }
            }
        }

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

        // Activity / status pill
        session.notice?.let { notice ->
            val topPad = with(density) {
                (if (chromeShown) maxOf(topChromeHeightPx, statusBarTopPx) else statusBarTopPx).toDp() + 10.dp
            }
            val pillShape = CircleShape
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = topPad, start = 20.dp, end = 20.dp)
                    .jerreaderElevation(JerreaderElevation.CARD, pillShape),
                shape = pillShape,
                color = palette.raisedPaper,
                border = BorderStroke(0.75.dp, palette.line)
            ) {
                Text(
                    notice,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
    }

    if (session.showsBookmarks) {
        ComicBookmarksSheet(session = session, onDismiss = { session.showsBookmarks = false })
    }

    BackHandler(enabled = session.card != null) { session.dismissCard() }
}

private fun copyComicTextToClipboard(context: Context, session: ComicReaderSession, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Jerreader", text))
    session.showNotice("已复制", forMillis = 1_500)
}

private fun resolveSelectionAccent(customHex: String, fallback: Color): Color {
    val digits = customHex.trim().removePrefix("#")
    if (digits.length != 6 || digits.any { it !in "0123456789abcdefABCDEF" }) return fallback
    val rgb = digits.toLongOrNull(16) ?: return fallback
    return Color(0xFF000000L or rgb)
}

@Composable
private fun ComicPages(session: ComicReaderSession, pageCount: Int) {
    val pagerState = rememberPagerState(initialPage = session.currentPage) { pageCount }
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
            pagerState.animateScrollToPage(target)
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
        // another edge tap adds a page, instead of stopping the pager.
        userScrollEnabled = !zoomed && !boxing && session.pageRequest == null,
        beyondViewportPageCount = 1,
        modifier = Modifier.fillMaxSize()
    ) { page ->
        ComicPage(
            session = session,
            page = page,
            isCurrentPage = page == pagerState.settledPage,
            onZoomChange = { if (page == pagerState.currentPage) zoomed = it },
            onBoxing = { boxing = it }
        )
    }
}

@Composable
private fun ComicPage(
    session: ComicReaderSession,
    page: Int,
    isCurrentPage: Boolean,
    onZoomChange: (Boolean) -> Unit,
    onBoxing: (Boolean) -> Unit
) {
    val bitmap by produceState<Bitmap?>(null, page) { value = session.bitmap(page) }
    var scale by remember(page) { mutableFloatStateOf(1f) }
    var offset by remember(page) { mutableStateOf(Offset.Zero) }
    var boxStart by remember(page) { mutableStateOf<Offset?>(null) }
    var boxEnd by remember(page) { mutableStateOf<Offset?>(null) }

    LaunchedEffect(isCurrentPage, session.direction) {
        if (!isCurrentPage && scale > 1.01f) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    val palette = jerreaderPalette
    val accent = resolveSelectionAccent(session.appearance.customSelectionColorHex, palette.accent)

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .semantics { contentDescription = "第 ${page + 1} 页" }
    ) {
        val image = bitmap
        if (image == null) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = palette.accent
            )
            return@BoxWithConstraints
        }
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val fit = min(width / image.width, height / image.height)
        val drawn = Size(image.width * fit, image.height * fit)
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

        val highlight = session.highlight?.takeIf { it.first == page }?.second
        SideEffect {
            if (isCurrentPage) {
                if (highlight != null) {
                    val contentLeft = origin.x + highlight.x.toFloat() * drawn.width
                    val contentTop = origin.y + highlight.y.toFloat() * drawn.height
                    val contentRight = contentLeft + highlight.width.toFloat() * drawn.width
                    val contentBottom = contentTop + highlight.height.toFloat() * drawn.height
                    val viewLeft = (contentLeft - center.x) * scale + center.x + offset.x
                    val viewTop = (contentTop - center.y) * scale + center.y + offset.y
                    val viewRight = (contentRight - center.x) * scale + center.x + offset.x
                    val viewBottom = (contentBottom - center.y) * scale + center.y + offset.y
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
                    detectTapGestures(
                        onTap = { point ->
                            val edge = max(64.dp.toPx(), width * 0.18f)
                            // When zoomed in, edge taps never turn the page (aligned with iOS `isZoomedIn`).
                            val zone = if (scale > 1.01f) {
                                ComicTapZone.MIDDLE
                            } else {
                                when {
                                    point.x <= edge -> ComicTapZone.LEFT
                                    point.x >= width - edge -> ComicTapZone.RIGHT
                                    else -> ComicTapZone.MIDDLE
                                }
                            }
                            session.tap(page, unitPoint(point, clamped = false), zone)
                        },
                        onDoubleTap = { point ->
                            if (scale > 1.01f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                                offset = clampOffset((center - point) * (scale - 1f))
                            }
                            onZoomChange(scale > 1.01f)
                        }
                    )
                }
                .pointerInput(page, image, width, height) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { point ->
                            boxStart = unitPoint(point, clamped = true)
                            boxEnd = boxStart
                            onBoxing(true)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            boxEnd = unitPoint(change.position, clamped = true)
                        },
                        onDragEnd = {
                            val start = boxStart
                            val end = boxEnd
                            boxStart = null
                            boxEnd = null
                            onBoxing(false)
                            if (start != null && end != null) {
                                val rect = ComicUnitRect(
                                    min(start.x, end.x).toDouble(),
                                    min(start.y, end.y).toDouble(),
                                    abs(end.x - start.x).toDouble(),
                                    abs(end.y - start.y).toDouble()
                                )
                                if (rect.width * drawn.width >= 12f && rect.height * drawn.height >= 12f) {
                                    session.box(page, rect)
                                }
                            }
                        },
                        onDragCancel = {
                            boxStart = null
                            boxEnd = null
                            onBoxing(false)
                        }
                    )
                }
                .pointerInput(page, image, width, height) {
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
                            if (boxStart == null && (pressed >= 2 || scale > 1.01f)) {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                if (!transforming) {
                                    travelled += pan
                                    transforming = pressed >= 2 || travelled.getDistance() > touchSlop
                                }
                                if (transforming) {
                                    scale = (scale * zoom).coerceIn(1f, 4f)
                                    offset = if (scale <= 1.01f) Offset.Zero else clampOffset(offset + pan)
                                    onZoomChange(scale > 1.01f)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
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
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
                val flash = session.flash?.takeIf { it.first == page }?.second
                val markers = if (session.showsMarkers) session.markers[page].orEmpty() else emptyList()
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

                Canvas(Modifier.fillMaxSize()) {
                    val pad = 3.dp.toPx() / scale
                    fun place(rect: ComicUnitRect) = Pair(
                        Offset(
                            origin.x + rect.x.toFloat() * drawn.width - pad,
                            origin.y + rect.y.toFloat() * drawn.height - pad
                        ),
                        Size(
                            rect.width.toFloat() * drawn.width + pad * 2f,
                            rect.height.toFloat() * drawn.height + pad * 2f
                        )
                    )
                    markers.forEach { rect ->
                        val (topLeft, size) = place(rect)
                        drawRoundRect(
                            accent.copy(alpha = 0.55f),
                            topLeft,
                            size,
                            CornerRadius(8.dp.toPx() / scale),
                            style = Stroke(
                                1.5.dp.toPx() / scale,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                            )
                        )
                    }
                    highlight?.let { rect ->
                        val (topLeft, size) = place(rect)
                        drawRoundRect(accent.copy(alpha = 0.22f), topLeft, size, CornerRadius(8.dp.toPx() / scale))
                        drawRoundRect(
                            accent,
                            topLeft,
                            size,
                            CornerRadius(8.dp.toPx() / scale),
                            style = Stroke(2.dp.toPx() / scale)
                        )
                    }
                    selection?.let { rect ->
                        val (topLeft, size) = place(rect)
                        drawRect(accent.copy(alpha = 0.18f), topLeft, size)
                        drawRect(
                            accent,
                            topLeft,
                            size,
                            style = Stroke(
                                2.dp.toPx() / scale,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                            )
                        )
                    }
                }
            }
        }
    }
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

    val cardState = session.card
    val placement = remember { ComicFloatingPlacement() }
    var cardDragX by remember(cardState?.id) { mutableFloatStateOf(0f) }
    var cardDragY by remember(cardState?.id) { mutableFloatStateOf(0f) }
    var popupAvoidanceX by remember(cardState?.id) { mutableFloatStateOf(0f) }
    var popupAvoidanceY by remember(cardState?.id) { mutableFloatStateOf(0f) }
    var floatingCardDragging by remember(cardState?.id) { mutableStateOf(false) }
    var aiInputFocused by remember(cardState?.id) { mutableStateOf(false) }
    var showLensChooser by remember(cardState?.id) { mutableStateOf(false) }
    var showStandaloneAIModels by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun dragFloatingCard(dx: Float, dy: Float) {
        val restX = placement.originX + popupAvoidanceX
        val restY = placement.originY + popupAvoidanceY
        val x = (restX + cardDragX).coerceIn(placement.minX, placement.maxX)
        val y = (restY + cardDragY).coerceIn(placement.minY, placement.maxY)
        cardDragX = (x + dx).coerceIn(placement.minX, placement.maxX) - restX
        cardDragY = (y + dy).coerceIn(placement.minY, placement.maxY) - restY
    }

    // Auxiliary modals
    session.contextualLookupInput?.let { input ->
        key(input) {
            ContextualLookupSheet(
                input = input,
                dictionary = { graph.offlineDictionary.japaneseChinese },
                lookup = remember { DefaultLexicalLookupService(offline = graph.offlineDictionary) },
                explanationService = (graph.translationService as? ContextExplanationService)
                    .takeIf { graph.translationSettings.isAIFeatureConfigured() },
                onRecord = { explanation ->
                    graph.learningRecords.recordLookup(
                        explanation = explanation,
                        sourceBookId = session.bookId,
                        sourceBookTitle = session.title.ifEmpty { null }
                    )
                },
                onAnalysis = { snapshot, result -> graph.learningRecords.updateContextualAnalysis(snapshot, result) },
                onFavorite = { snapshot, favorite -> graph.learningRecords.setContextualFavorite(snapshot.lookupKey, favorite) },
                onDismiss = { session.contextualLookupInput = null },
                speech = graph.speechService
            )
        }
    }

    session.grammarDraft?.let { draft ->
        GrammarNoteEditor(draft, graph.learningRecords) { session.grammarDraft = null }
    }

    session.aiSourceModal?.let { data ->
        ComicBottomModal(onDismiss = { session.aiSourceModal = null }) {
            AISourceSheet(
                source = data.source,
                sourceText = data.sourceText,
                onDismiss = { session.aiSourceModal = null }
            )
        }
    }

    session.aiFullTextModal?.let { data ->
        ComicBottomModal(onDismiss = { session.aiFullTextModal = null }) {
            AIFullTextSheet(
                title = data.title,
                text = data.text,
                onDismiss = { session.aiFullTextModal = null }
            )
        }
    }

    session.aiSetupOnReady?.let { onReady ->
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var errorMessage by remember { mutableStateOf<String?>(null) }
        ComicBottomModal(onDismiss = { if (!busy) session.aiSetupOnReady = null }) {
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
                                session.showNotice(notice)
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
                },
                onHideButtons = {
                    graph.appSettings.updateAIActionBarHidden(true)
                    session.aiSetupOnReady = null
                    session.showNotice("可在阅读设置里重新打开")
                },
                onDismiss = { session.aiSetupOnReady = null }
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

    if (showLensChooser) {
        AlertDialog(
            onDismissRequest = { showLensChooser = false },
            title = { Text("AI 助读") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AIReadingLensMode.entries.forEach { mode ->
                        TextButton(
                            onClick = {
                                showLensChooser = false
                                session.explainCurrentSentence(mode)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(mode.title, fontWeight = FontWeight.SemiBold)
                                Text(
                                    mode.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = jerreaderPalette.secondaryText
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLensChooser = false }) { Text("取消") }
            }
        )
    }

    session.correctionDraft?.takeIf { it.cardId == cardState?.id }?.let { draft ->
        ComicCorrectionDialog(
            text = draft.text,
            onTextChange = session::updateCorrectionDraft,
            onConfirm = session::confirmCorrection,
            onDismiss = session::cancelCorrection
        )
    }

    if (cardState == null) return

    val translation = cardState.translationState
    val aiCard = (translation as? TranslationCardState.Success)
        ?.takeIf { !it.isStreaming && cardState.soundLookup == null && !interfacePreferences.aiActionBarHidden }
        ?.let { success ->
            ReaderAIActions.Card(
                sourceText = success.sourceText,
                translation = success.result.translatedText,
                context = success.context,
                sourceLanguage = cardState.sourceLanguage
            )
        }
    val aiResultShowing = aiCard != null && aiSnapshot.card == aiCard && aiSnapshot.selected != null

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val availableHeight = maxHeight
        val availableWidth = maxWidth
        val selectionGap = 14.dp

        // Opening the card hides the immersive bars; the standard ones stay.
        val chromeShown = barsPinned || session.chromeVisible
        val topSafeBarPx = if (chromeShown) maxOf(topChromeHeightPx, statusBarTopPx) else statusBarTopPx
        val bottomSafeBarPx = if (chromeShown) maxOf(bottomChromeHeightPx, navBarBottomPx) else navBarBottomPx
        val imeBottomPx = WindowInsets.ime.getBottom(density)
        val effectiveBottomBarPx = if (aiInputFocused) maxOf(bottomSafeBarPx, imeBottomPx) else bottomSafeBarPx

        val edgeGap = ReaderInterfaceDefaults.FLOATING_CARD_EDGE_GAP_DP.dp
        val safeTop = (with(density) { topSafeBarPx.toDp() } + edgeGap).coerceAtMost(availableHeight)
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
        val rawAnchorLeft = anchorBounds?.let { with(density) { it.left.toDp() }.coerceIn(0.dp, availableWidth) } ?: 12.dp
        val rawAnchorRight = anchorBounds?.let { with(density) { it.right.toDp() }.coerceIn(rawAnchorLeft, availableWidth) } ?: 12.dp

        val selectionTop = rawAnchorTop.coerceIn(safeTop, safeBottom)
        val selectionBottom = rawAnchorBottom.coerceIn(selectionTop, safeBottom)
        val roomBelow = (safeBottom - selectionBottom - selectionGap).coerceAtLeast(0.dp)
        val roomAbove = (selectionTop - safeTop - selectionGap).coerceAtLeast(0.dp)
        val safeSpan = (safeBottom - safeTop).coerceAtLeast(1.dp)
        val minimumCardHeight = minOf(132.dp, safeSpan)
        // Comic cards carry the OCR source row + chips above the translation, so give them a slightly
        // roomier standard height (44% of screen, matching iOS overlay comfort) while still clearing balloons.
        val standardCardHeight = (availableHeight * 0.44f).coerceAtLeast(220.dp)
        val preferredCardHeight = minOf(
            if (aiResultShowing || cardState.vision != null) {
                maxOf((restingSafeBottom - safeTop).coerceAtLeast(1.dp) * 0.56f, standardCardHeight)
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
        val availableCardRoom = if (placeBelow) roomBelow else roomAbove
        val cardHeight = if (aiInputFocused) preferredCardHeight else minOf(
            preferredCardHeight,
            maxOf(availableCardRoom, minimumCardHeight)
        )

        val safeHorizontalInset = 12.dp
        val topBannerHeight = if (aiResultShowing) preferredCardHeight else minOf(preferredCardHeight, availableHeight * 0.36f)
        val topBannerCollides = anchorBounds != null &&
            rawAnchorTop < safeTop + topBannerHeight + selectionGap &&
            rawAnchorBottom > safeTop - selectionGap
        val useTopBanner = translationPreferences.displayMode == TranslationDisplayMode.TOP_BANNER && !topBannerCollides

        val safeLeftPx = with(density) { safeHorizontalInset.toPx() }
        val safeRightPx = with(density) { availableWidth.toPx() } - safeLeftPx
        val safeTopPx = with(density) { safeTop.toPx() }
        val safeBottomPx = with(density) { safeBottom.toPx() }
        val gapPx = with(density) { selectionGap.toPx() }

        val selectionLeftPx = anchorBounds?.left ?: 0f
        val selectionRightPx = anchorBounds?.right ?: 0f
        val selectionTopPx = anchorBounds?.top ?: 0f
        val selectionBottomPx = anchorBounds?.bottom ?: 0f
        val expandedSelectionLeft = selectionLeftPx - gapPx
        val expandedSelectionRight = selectionRightPx + gapPx
        val expandedSelectionTop = selectionTopPx - gapPx
        val expandedSelectionBottom = selectionBottomPx + gapPx

        val popupCollisionModifier = Modifier.onGloballyPositioned { coordinates ->
            if (anchorBounds == null) return@onGloballyPositioned
            if (cardDragX != 0f || cardDragY != 0f) return@onGloballyPositioned
            if (aiInputFocused) return@onGloballyPositioned
            val bounds = coordinates.boundsInParent()

            fun withinSafeArea(shift: ComicPopupShift) = ComicPopupShift(
                (bounds.left + shift.dx).coerceIn(placement.minX, placement.maxX) - bounds.left,
                (bounds.top + shift.dy).coerceIn(placement.minY, placement.maxY) - bounds.top
            )

            fun isClear(shift: ComicPopupShift): Boolean {
                val left = bounds.left + shift.dx
                val top = bounds.top + shift.dy
                val right = bounds.right + shift.dx
                val bottom = bounds.bottom + shift.dy
                val withinSafeBounds = left >= safeLeftPx - 1f &&
                    right <= safeRightPx + 1f &&
                    top >= safeTopPx - 1f &&
                    bottom <= safeBottomPx + 1f
                val intersectsSelection = left < expandedSelectionRight &&
                    right > expandedSelectionLeft &&
                    top < expandedSelectionBottom &&
                    bottom > expandedSelectionTop
                return withinSafeBounds && !intersectsSelection
            }

            fun overlapArea(shift: ComicPopupShift): Float {
                val left = bounds.left + shift.dx
                val top = bounds.top + shift.dy
                val right = bounds.right + shift.dx
                val bottom = bounds.bottom + shift.dy
                val overlapWidth = (minOf(right, expandedSelectionRight) -
                    maxOf(left, expandedSelectionLeft)).coerceAtLeast(0f)
                val overlapHeight = (minOf(bottom, expandedSelectionBottom) -
                    maxOf(top, expandedSelectionTop)).coerceAtLeast(0f)
                return overlapWidth * overlapHeight
            }

            val current = ComicPopupShift(0f, 0f)
            if (isClear(current)) return@onGloballyPositioned

            val candidates = listOf(
                ComicPopupShift(0f, expandedSelectionBottom - bounds.top),
                ComicPopupShift(0f, expandedSelectionTop - bounds.bottom),
                ComicPopupShift(expandedSelectionLeft - bounds.right, 0f),
                ComicPopupShift(expandedSelectionRight - bounds.left, 0f)
            ).map(::withinSafeArea)

            val worthMoving = overlapArea(current) - (bounds.width + bounds.height)
            val shift = candidates
                .filter(::isClear)
                .minByOrNull { abs(it.dx) + abs(it.dy) }
                ?: candidates
                    .filter { overlapArea(it) < worthMoving }
                    .minByOrNull(::overlapArea)
                ?: return@onGloballyPositioned

            val nextX = bounds.left + shift.dx - placement.originX
            val nextY = bounds.top + shift.dy - placement.originY
            if (abs(nextX - popupAvoidanceX) > 0.5f || abs(nextY - popupAvoidanceY) > 0.5f) {
                popupAvoidanceX = nextX
                popupAvoidanceY = nextY
            }
        }

        fun placedCard(origin: (width: Int, height: Int) -> Offset) =
            Modifier.layout { measurable, layerConstraints ->
                val placeable = measurable.measure(
                    Constraints(
                        maxWidth = (safeRightPx - safeLeftPx).toInt().coerceAtLeast(0),
                        maxHeight = layerConstraints.maxHeight
                    )
                )
                layout(layerConstraints.maxWidth, layerConstraints.maxHeight) {
                    val start = origin(placeable.width, placeable.height)
                    placement.originX = start.x
                    placement.originY = start.y
                    placement.minX = safeLeftPx
                    placement.maxX = maxOf(safeLeftPx, safeRightPx - placeable.width)
                    placement.minY = safeTopPx
                    placement.maxY = maxOf(safeTopPx, safeBottomPx - placeable.height)
                    placeable.place(
                        (start.x + cardDragX + popupAvoidanceX)
                            .coerceIn(placement.minX, placement.maxX).roundToInt(),
                        (start.y + cardDragY + popupAvoidanceY)
                            .coerceIn(placement.minY, placement.maxY).roundToInt()
                    )
                }
            }

        val layerWidthPx = constraints.maxWidth.toFloat()
        val cardModifier = if (useTopBanner) {
            placedCard { width, _ -> Offset((layerWidthPx - width) / 2f, safeTopPx) }
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .heightIn(max = topBannerHeight)
                .then(popupCollisionModifier)
        } else {
            val belowPx = with(density) { (selectionBottom + selectionGap).toPx() }
            val abovePx = with(density) { (selectionTop - selectionGap).toPx() }
            val centerAnchorPx = anchorBounds?.centerX() ?: (layerWidthPx / 2f)
            placedCard { width, height ->
                val x = (centerAnchorPx - width / 2f).coerceIn(safeLeftPx, maxOf(safeLeftPx, safeRightPx - width))
                Offset(x, if (placeBelow) belowPx else abovePx - height)
            }
                .widthIn(max = 340.dp)
                .fillMaxWidth()
                .heightIn(max = cardHeight)
                .then(popupCollisionModifier)
        }

        val soundLookup = cardState.soundLookup
        val isSoundCard = soundLookup != null ||
            (translation is TranslationCardState.Loading && cardState.prefersSoundLookup)

        ComicFloatingSurface(
            modifier = cardModifier.testTag("comic_floating_translation_card"),
            dragging = floatingCardDragging
        ) {
            TranslationCard(
                state = translation,
                requestSourceLanguage = cardState.sourceLanguage,
                requestTargetLanguage = translationPreferences.targetLanguage,
                loadingDetail = when {
                    cardState.prefersSoundLookup -> "正在查询本地词典…"
                    translationPreferences.providerMode == TranslationProviderMode.ON_DEVICE -> "正在使用 Android 本机翻译"
                    else -> "正在安全请求所选 AI 服务"
                },
                eyebrowOverride = if (isSoundCard) "拟声词 · 词典" else null,
                headerContent = {
                    ComicCardSourceHeader(session = session, card = cardState)
                },
                japaneseFuriganaEnabled = interfacePreferences.japaneseFuriganaEnabled && soundLookup == null,
                onToggleFurigana = if (soundLookup == null &&
                    translation is TranslationCardState.Success &&
                    (translation.result.sourceLanguage == LanguageCode.JAPANESE ||
                        translation.result.targetLanguage == LanguageCode.JAPANESE)
                ) {
                    { graph.appSettings.updateJapaneseFurigana(!interfacePreferences.japaneseFuriganaEnabled) }
                } else {
                    null
                },
                translationContent = { success ->
                    if (soundLookup != null) {
                        ComicSoundLookupBody(
                            lookup = soundLookup,
                            onOpenContextualLookup = { session.openContextualLookupForCurrentCard(soundLookup.headword) }
                        )
                    } else {
                        if (interfacePreferences.japaneseFuriganaEnabled &&
                            success.result.sourceLanguage == LanguageCode.JAPANESE
                        ) {
                            Text(
                                "原文注音",
                                style = MaterialTheme.typography.labelMedium,
                                color = jerreaderPalette.secondaryText
                            )
                            JapaneseFuriganaText(
                                success.sourceText,
                                graph.offlineDictionary,
                                Modifier.fillMaxWidth()
                            )
                            JerreaderDivider(color = jerreaderPalette.line)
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
                            Text(
                                success.result.translatedText,
                                modifier = Modifier.semantics { contentDescription = "译文：${success.result.translatedText}" },
                                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.5.sp)
                            )
                        }
                    }
                },
                onDismiss = session::dismissCard,
                onRetry = session::retry,
                onCopy = onCopy,
                onOpenSettings = { session.openSettings(atTranslation = true) },
                onFavorite = if (soundLookup == null) session::favoriteCurrentTranslation else null,
                isFavorited = session.isCurrentCardFavorited,
                isSpeaking = graph.speechService.isSpeaking.collectAsState().value &&
                    graph.speechService.speakingText.collectAsState().value == cardState.block.text.trim(),
                onToggleSpeak = session::toggleSpeakCurrentCard,
                onChangeSourceLanguage = session::changeCurrentSourceLanguage,
                onExplain = if (aiCard == null && soundLookup == null) {
                    { session.explainCurrentSentence(null) }
                } else {
                    null
                },
                onLens = if (soundLookup == null) {
                    { showLensChooser = true }
                } else {
                    null
                },
                onSaveAnalysis = {
                    val analysis = (translation as? TranslationCardState.Success)?.analysisText
                    if (analysis != null) session.openGrammarDraft(analysis)
                },
                onAddToVocabulary = session::addCurrentToVocabulary,
                onLookup = { session.openContextualLookupForCurrentCard() },
                onDrag = ::dragFloatingCard,
                onDraggingChange = { floatingCardDragging = it },
                onShowTranslationSource = { src ->
                    session.aiSourceModal = ComicSourceModalData(cardState.block.text, src)
                },
                aiBar = aiCard?.let { card ->
                    @Composable { _: TranslationCardState.Success ->
                        ComicCardAIBar(
                            session = session,
                            card = card,
                            snapshot = aiSnapshot,
                            onInputFocusChanged = { aiInputFocused = it }
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun ComicCardAIBar(
    session: ComicReaderSession,
    card: ReaderAIActions.Card,
    snapshot: ReaderAIActions.Snapshot,
    onInputFocusChanged: (Boolean) -> Unit
) {
    fun withModel(run: () -> Unit) {
        if (session.graph.translationSettings.isAIFeatureConfigured()) {
            run()
        } else {
            session.aiSetupOnReady = {
                val latest = session.card?.translationState as? TranslationCardState.Success
                if (latest != null && latest.sourceText == card.sourceText) run()
            }
        }
    }
    TranslationAIBar(
        state = session.aiActions.barState(
            card = card,
            snapshot = snapshot,
            noteUnavailableReason = "漫画页面暂不支持划线批注"
        ),
        onSelect = { action ->
            if (action == AIReadingAction.LOOKUP) {
                session.openContextualLookupForCurrentCard()
            } else {
                withModel { session.aiActions.select(card, action) }
            }
        },
        onStop = session.aiActions::stop,
        onRetry = { session.aiActions.retry(card) },
        onSaveNote = { _, _ -> },
        onExpand = { title, text -> session.aiFullTextModal = ComicFullTextModalData(title, text) },
        onShowSource = { source -> session.aiSourceModal = ComicSourceModalData(card.sourceText, source) },
        onAsk = { question -> withModel { session.aiActions.ask(card, question) } },
        onSaveGrammar = session::openGrammarDraft,
        onInputFocusChanged = onInputFocusChanged
    )
}

@Composable
private fun ComicFloatingSurface(
    modifier: Modifier,
    dragging: Boolean = false,
    content: @Composable () -> Unit
) {
    val palette = jerreaderPalette
    val shape = RoundedCornerShape(JerreaderRadius.card)
    Surface(
        modifier = modifier
            .jerreaderReveal(order = 0)
            .then(
                if (palette.isDark || dragging) Modifier
                else Modifier.jerreaderElevation(JerreaderElevation.FLOATING, shape)
            ),
        shape = shape,
        color = palette.paper,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(0.75.dp, palette.line),
        content = content
    )
}

/**
 * 1:1 port of iOS `ReaderComicSourceRow`: OCR source text + capsule action chips
 * (`改字` / `这不是字` / `让 AI 看图`) + optional AI vision result card + divider.
 */
@Composable
private fun ComicCardSourceHeader(session: ComicReaderSession, card: ComicCardState) {
    val palette = jerreaderPalette

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            "识别出的原文",
            style = MaterialTheme.typography.labelMedium,
            color = palette.secondaryText
        )
        SelectionContainer {
            Text(
                card.block.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { contentDescription = "识别出的原文：${card.block.text}" }
            )
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ComicCapsuleChip(
                title = "改字",
                icon = JerreaderIcon.PENCIL,
                onClick = session::beginCorrection
            )
            ComicCapsuleChip(
                title = "这不是字",
                icon = JerreaderIcon.CLOSE_CIRCLE,
                onClick = session::markNotText
            )
            ComicCapsuleChip(
                title = "让 AI 看图",
                icon = JerreaderIcon.EYE,
                enabled = card.vision !is ComicVisionPhase.Loading,
                onClick = session::askAIToRead
            )
        }

        when (val vision = card.vision) {
            null -> Unit
            ComicVisionPhase.Loading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.8.dp, color = palette.accent)
                Text("AI 正在看图…", style = MaterialTheme.typography.bodySmall, color = palette.secondaryText)
            }
            is ComicVisionPhase.Answer -> Surface(
                shape = RoundedCornerShape(10.dp),
                color = palette.mutedSurface,
                border = BorderStroke(0.5.dp, palette.line)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (vision.answer.source.isNotEmpty()) {
                        ComicVisionLabeled("AI 读出的原文", vision.answer.source)
                    }
                    ComicVisionLabeled("AI 译文", vision.answer.translation)
                    vision.answer.note?.takeIf(String::isNotBlank)?.let { note ->
                        ComicVisionLabeled("说明", note)
                    }
                    if (vision.answer.source.isNotEmpty() && vision.answer.source != card.block.text) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button) { session.correct(vision.answer.source) }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            JerreaderGlyph(JerreaderIcon.RESTORE, tint = palette.accent, modifier = Modifier.size(13.dp))
                            Text(
                                "用 AI 读出的原文重新翻译",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = palette.accent
                            )
                        }
                    }
                }
            }
            is ComicVisionPhase.Failed -> Text(
                vision.message,
                style = MaterialTheme.typography.bodySmall,
                color = palette.secondaryText
            )
        }

        JerreaderDivider(color = palette.line)
    }
}

/**
 * 改字: drawn by the floating layer from the session's draft, so neither the
 * dialog nor what was typed goes away when the translation arrives.
 */
@Composable
private fun ComicCorrectionDialog(
    text: String,
    onTextChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("改正原文") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "改好的原文会记在这本书里，下次点到这里直接用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = jerreaderPalette.secondaryText
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChange,
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("重新翻译") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun ComicVisionLabeled(title: String, text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.labelSmall, color = jerreaderPalette.secondaryText)
        SelectionContainer {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/**
 * 1:1 port of iOS `ReaderComicSoundLookupView`: inline dictionary headword,
 * reading, bulleted definitions and a `语境查词` capsule button.
 */
@Composable
private fun ComicSoundLookupBody(
    lookup: ComicSoundLookup,
    onOpenContextualLookup: () -> Unit
) {
    val palette = jerreaderPalette
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SelectionContainer {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    lookup.headword,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                val reading = lookup.reading?.takeIf { it.isNotBlank() && it != lookup.headword }
                if (reading != null) {
                    Text(
                        reading,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.secondaryText
                    )
                }
            }
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                lookup.definitions.forEach { definition ->
                    Text(
                        "· $definition",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 23.sp),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        ComicCapsuleChip(
            title = "语境查词",
            icon = JerreaderIcon.DICTIONARY,
            onClick = onOpenContextualLookup
        )
    }
}

@Composable
private fun ComicCapsuleChip(
    title: String,
    icon: JerreaderIcon,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val palette = jerreaderPalette
    val tint = if (enabled) palette.accent else palette.secondaryText.copy(alpha = 0.45f)
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(palette.accentFill.copy(alpha = if (enabled) palette.accentFill.alpha else 0.05f))
            .border(0.75.dp, palette.line, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        JerreaderGlyph(icon, tint = tint, modifier = Modifier.size(13.dp))
        Text(
            title,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = tint
        )
    }
}

@Composable
private fun ComicBottomModal(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.36f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 640.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
            color = jerreaderPalette.canvas
        ) {
            Box(Modifier.navigationBarsPadding()) {
                content()
            }
        }
    }
    BackHandler(onBack = onDismiss)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComicBookmarksSheet(
    session: ComicReaderSession,
    onDismiss: () -> Unit
) {
    val palette = jerreaderPalette
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.canvas,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = JerreaderSpacing.xl)
        ) {
            AISheetBar(
                "书签",
                trailing = AIBarAction("完成", emphasized = true, onClick = onDismiss)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(JerreaderSpacing.md)
            ) {
                val shape = RoundedCornerShape(JerreaderRadius.card)
                if (session.bookmarks.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .jerreaderPaperCard(shape)
                            .padding(horizontal = JerreaderSpacing.md, vertical = JerreaderSpacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        JerreaderGlyph(
                            JerreaderIcon.BOOKMARK_OUTLINE,
                            tint = palette.secondaryText,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            "还没有添加书签",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "点右上角的书签按钮，可以记住当前这一页。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryText
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                            .jerreaderPaperCard(shape)
                            .clip(shape)
                    ) {
                        session.bookmarks.forEachIndexed { index, record ->
                            if (index > 0) {
                                JerreaderDivider(
                                    Modifier.padding(start = JerreaderSpacing.md),
                                    color = palette.line
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(role = Role.Button) { session.jumpToBookmark(record) }
                                    .padding(horizontal = JerreaderSpacing.md, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                JerreaderGlyph(
                                    JerreaderIcon.BOOKMARK_FILLED,
                                    tint = palette.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        record.chapterTitle,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    record.excerpt?.takeIf(String::isNotBlank)?.let { detail ->
                                        Text(
                                            detail,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = palette.secondaryText
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { session.deleteBookmark(record.id) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    JerreaderGlyph(
                                        JerreaderIcon.TRASH,
                                        tint = palette.secondaryText,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
