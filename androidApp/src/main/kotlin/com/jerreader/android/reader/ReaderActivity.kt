package com.jerreader.android.reader

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import com.jerreader.android.ui.interfaceDensity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.material3.Text
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.FragmentFactory
import androidx.fragment.app.commitNow
import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.MainActivity
import com.github.barteksc.pdfviewer.PDFView
import com.jerreader.android.R
import com.jerreader.android.data.ReadingAnnotationEntity
import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.library.PublicationSnapshot
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.ReaderAnnotationColor
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderInterfaceDefaults
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderRuler
import com.jerreader.shared.library.ReaderSelectionVisualStyle
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.library.ReaderThemeOption
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.WordAnalysis
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.android.learning.EncounterInput
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.shared.ai.SenseFollowRules
import com.jerreader.shared.translation.ContextExplanationService
import com.jerreader.shared.translation.ReaderCrossPageTranslationResolver
import com.jerreader.shared.translation.TranslationDisplayMode
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.learning.AdaptiveReadingAssistPolicy
import com.jerreader.shared.learning.ReadingCompanionMode
import com.jerreader.shared.learning.ReadingErrorSignal
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.AIReadingAction
import com.jerreader.shared.translation.ReadingLensOptions
import com.jerreader.shared.learning.ChapterTimeEstimatePolicy
import com.jerreader.shared.ui.AIFullTextSheet
import com.jerreader.shared.ui.AIReadingLensSheet
import com.jerreader.shared.ui.ReaderActivityPill
import com.jerreader.shared.ui.ReaderAlert
import com.jerreader.shared.ui.ReaderRulerOverlay
import com.jerreader.shared.ui.ReaderRulerSheets
import com.jerreader.shared.ui.ReaderRulerState
import com.jerreader.shared.ui.ReaderToast
import com.jerreader.shared.ui.ReaderToastHost
import com.jerreader.shared.ui.AISetupSheet
import com.jerreader.shared.ui.AISourceSheet
import com.jerreader.shared.ui.TranslationAIAnswer
import com.jerreader.shared.ui.isSingleWord
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderTheme
import com.jerreader.shared.ui.ReaderAnnotationEditor
import com.jerreader.shared.ui.ReaderAnnotationItem
import com.jerreader.shared.ui.ReaderChapter
import com.jerreader.shared.ui.ReaderNavigationPanel
import com.jerreader.shared.ui.BookSearchPhase
import com.jerreader.shared.ui.ReaderSearchResultItem
import com.jerreader.shared.ui.ReaderBottomChrome
import com.jerreader.shared.ui.ReaderFailureView
import com.jerreader.shared.ui.ReaderLoadingView
import com.jerreader.shared.ui.ReaderTopChrome
import com.jerreader.shared.ui.JerreaderElevation
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.jerreaderElevation
import com.jerreader.shared.ui.jerreaderPalette
import com.jerreader.shared.ui.TranslationCard
import com.jerreader.shared.ui.TranslationCardLanguages
import com.jerreader.shared.ui.TranslationCardSource
import com.jerreader.shared.ui.TranslationSourceEditorPlan
import com.jerreader.shared.ui.TranslationSourceEditorState
import com.jerreader.android.comic.ComicSourceRevisionDialog
import com.jerreader.shared.ui.TranslationCardState
import com.jerreader.shared.ui.TranslationLanguagePair
import com.jerreader.shared.ui.CardBodyText
import com.jerreader.shared.ui.translationLineHeightPx
import com.jerreader.shared.ui.ReaderWordWindowCard
import com.jerreader.shared.ui.ReaderWordWindowFooter
import com.jerreader.shared.ui.WordWindowFooter
import com.jerreader.shared.ui.ReaderWordWindowContent
import com.jerreader.shared.ui.ReaderWordWindowLedger
import com.jerreader.shared.ui.ReaderWordWindowPhase
import com.jerreader.shared.ui.WordLookupCardState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.readium.adapter.pdfium.navigator.PdfiumDefaults
import org.readium.adapter.pdfium.navigator.PdfiumEngineProvider
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.HyperlinkNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.pdf.PdfNavigatorFactory
import org.readium.r2.navigator.pdf.PdfNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.util.getOrElse
import java.io.File

@OptIn(ExperimentalReadiumApi::class)
class ReaderActivity : AppCompatActivity() {
    private val graph
        get() = (application as JerreaderApplication).graph

    // Position and reading-time saving outlive rotation and never block the UI thread.
    private val session by viewModels<ReaderSessionViewModel> {
        ReaderSessionViewModel.factory(graph.repository, graph.applicationScope)
    }

    private lateinit var expectedSnapshot: PublicationSnapshot
    private var publication: Publication? = null
    /** The open publication, for device tests (Readium keeps the navigator's own protected). */
    internal val openedPublication: Publication? get() = publication
    private var book by mutableStateOf<LibraryBook?>(null)
    private var navigator: EpubNavigatorFragment? = null
    private var pdfNavigator: PdfNavigatorFragment<*, *>? = null
    private var basePreferences = EpubPreferences()
    private var latestLocator: Locator? = null
    // Readium debounces currentLocator. The target chapter can already be on
    // screen while latestLocator still belongs to the page we just left.
    private var pendingChapterTarget: Locator? = null
    private var pendingSince = 0L

    // Readium may emit the old resource while a jump is settling. Expire a
    // rejected or unreported jump so it cannot affect a later orientation change.
    private fun pendingJump(): Locator? {
        if (android.os.SystemClock.elapsedRealtime() - pendingSince > 8_000) pendingChapterTarget = null
        return pendingChapterTarget
    }

    private data class SpineTurn(val targetIndex: Int, val step: Int, val landOnLast: Boolean)

    private fun navigateToLocator(
        target: Locator,
        outlineFragment: String? = null,
        seekProgression: Double? = null,
        turn: SpineTurn? = null
    ): Boolean {
        val epub = navigator ?: return pdfNavigator?.go(target, animated = false) ?: false
        lateSearch?.cancel()
        val resource = target.href.toString().substringBefore('#')
        val previous = epub.currentLocator.value.href.toString().substringBefore('#')
        pendingChapterTarget = target
        pendingSince = android.os.SystemClock.elapsedRealtime()
        pageContainer?.beginNavigation()
        if (!epub.go(target, animated = false)) {
            pendingChapterTarget = null
            return false
        }
        if (turn != null || resource != previous || chapterFrame != null ||
            (outlineFragment != null || seekProgression != null) && verticalPage() != null
        ) {
            waitForEpubFrame(resource, target, outlineFragment, seekProgression, turn = turn)
        }
        pageContainer?.alignSoon()
        return true
    }
    private var latestLocatorJson: String? = null
    private var rootView: FrameLayout? = null
    private var tableOfContents = emptyList<ReaderChapter>()
    /** How many entries the contents list has; « » show only past one (iOS `outline.count > 1`). */
    private var tableOfContentsCount by mutableIntStateOf(0)
    private val tableOfContentsLinks = linkedMapOf<String, Link>()
    private var readingOrder = emptyList<Link>()
    private var positions = emptyList<Locator>()
    private var pdfPublicationOpen = false
    private var wordInteractionController: ReaderWordInteractionController? = null
    private var tapTranslationController: ReaderTapTranslationController? = null

    /** Puts a long press on the glyph under the finger (see [ReaderLongPressAim]); EPUB only. */
    private val longPressAim = ReaderLongPressAim { navigator != null && pdfNavigator == null }

    private val epubLinks = object : EpubNavigatorFragment.Listener {
        override fun shouldFollowInternalLink(link: Link, context: HyperlinkNavigator.LinkContext?): Boolean {
            // Readium follows links in the book itself without going through
            // our contents sheet. Show the same progress view for a spine
            // change, but leave in-page links and footnotes alone.
            if (context is HyperlinkNavigator.FootnoteContext) return true
            val url = link.url().toString()
            val target = url.substringBefore('#')
            runOnUiThread {
                val epub = navigator ?: return@runOnUiThread
                if (isFinishing || isDestroyed || frameListener != null ||
                    epub.currentLocator.value.href.toString().substringBefore('#') == target ||
                    readingOrder.none { it.url().toString().substringBefore('#') == target }) return@runOnUiThread
                pageContainer?.beginNavigation()
                val fragment = url.toUri().fragment?.takeIf { it.isNotBlank() }
                waitForEpubFrame(target, outlineFragment = fragment)
            }
            return true
        }

        // Keep the existing behaviour of not opening external URLs.
        override fun onExternalLinkActivated(url: AbsoluteUrl) = Unit
    }

    /**
     * Each EPUB page Readium finishes loading gets the selection bridge (see
     * `ensureNativeSelectionBridge`), and its WebView the long-press aim.
     */
    private val epubPageLoads = object : EpubNavigatorFragment.PaginationListener {
        override fun onPageLoaded() {
            tapTranslationController?.ensureNativeSelectionBridge()
            longPressAim.attach(navigator?.publicationView)
            // 2.10.0: the page that just loaded, and any preloaded beside it,
            // is checked against 排版方向 (SPEC 2.1 step 2).
            requestWritingModeConvergence(fromPageLoad = true)
        }
    }

    private var pdfTranslationController: PdfTapTranslationController? = null
    /** The book's taps while a window may be open (2.10.0); null for a PDF until it is wired. */
    private var readerTapGate: ReaderWindowTapGate? = null
    private var annotationDialog: Dialog? = null
    private val searchLocators = linkedMapOf<String, Locator>()
    private var pendingAnnotation: PendingAnnotation? = null

    private var contextualLookupInput by mutableStateOf<com.jerreader.android.ui.ContextualLookupInput?>(null)
    internal var currentWordLookupState by mutableStateOf<WordLookupCardState?>(null)
    /** Key of the last word lookup this reader saved, see `recordReaderLookup`. */
    private var recordedReaderLookupKey: String? = null
        private set

    internal var currentTranslationState by mutableStateOf<TranslationCardState?>(null)
        private set
    private var isCurrentTranslationFavorited by mutableStateOf(false)
    private var isAddingCurrentWordToVocabulary by mutableStateOf(false)
    private var isCurrentWordInVocabulary by mutableStateOf(false)

    internal var inkSampleForTesting: Float? = null
    internal var translationCardFrameForTesting: RectF? = null
        private set
    internal var translationViewportForTesting: RectF? = null
        private set
    internal var translationSourceFrameForTesting: RectF? = null
        private set
    /** The PDF selection as painted, in navigator pixels. */
    internal val pdfSelectionRectsForTesting: List<RectF>
        get() = selectionRects.map(::RectF)
    /** Saved PDF highlights as painted, in navigator pixels. */
    internal val pdfAnnotationRectsForTesting: List<RectF>
        get() = pdfAnnotationRects.map { RectF(it.bounds) }
    internal val pdfTranslationControllerForTesting: PdfTapTranslationController?
        get() = pdfTranslationController
    internal fun dismissTranslationForTesting() = dismissTranslation()

    /** Taps that reached the controller and the gate, and the last decision (window tests' evidence). */
    internal val tapDiagnosticsForTesting: String
        get() = "controllerTaps=${tapTranslationController?.tapEventsForTesting} gateHandled=${readerTapGate?.handledForTesting} " +
            "last=${readerTapGate?.lastActionForTesting} (${readerTapGate?.lastInputForTesting})"

    /** The 详细 sheet (整张语境查词面板) is on screen, for the window tests. */
    internal val contextualLookupOpenForTesting: Boolean get() = contextualLookupInput != null

    /** The scroll state of the window's body: what it holds beyond what it shows (`hiddenPx`), for the window tests. */
    internal var windowScrollProbeForTesting: com.jerreader.shared.ui.TranslationCardScrollProbe? = null

    /** A translation card arriving as a real one does, which counts a one-word card's word (2.1.0 §8). */
    internal fun showTranslationForTesting(state: TranslationCardState) {
        check(com.jerreader.android.BuildConfig.DEBUG)
        showTranslation(state)
    }

    /**
     * [showTranslationForTesting] with the selection a real one leaves under the card: [selection] is
     * the sentence's frame in dp, in the floating layer's own coordinates. The window is then placed
     * beside it, where a card made by a long press or a tap goes, and not at the top of the safe area
     * as a card with no anchor is (A2 丁, for the 原文 screenshot).
     */
    internal fun showTranslationAnchoredForTesting(state: TranslationCardState, selection: RectF) {
        check(com.jerreader.android.BuildConfig.DEBUG)
        val density = resources.displayMetrics.density
        anchorLeftPx = (selection.left * density).toInt()
        anchorRightPx = (selection.right * density).toInt()
        anchorTopPx = (selection.top * density).toInt()
        anchorBottomPx = (selection.bottom * density).toInt()
        // With an anchor set the card keeps it (updateFloatingAnchor leaves a held one alone).
        hasSelectionAnchor = true
        showTranslation(state)
    }

    /** The card menu's 加入生词本 on the card on screen. */
    internal fun addTranslatedWordToVocabularyForTesting() {
        check(com.jerreader.android.BuildConfig.DEBUG)
        currentTranslationState?.let(::addTranslatedWordToVocabulary)
    }

    /** The selection menu's 划线/批注, as its menu item calls it. */
    internal fun requestAnnotationForSelectionForTesting() = requestAnnotationForSelection()

    /** The open note editor's text, the note it edits (null for a new one) and that note's text. */
    internal val annotationEditorForTesting: Triple<String, String?, String>?
        get() = pendingAnnotation?.let { Triple(it.selectedText, it.existingId, it.note) }

    /** Saves the open note editor with [note], as its 保存 button does. */
    internal fun saveAnnotationEditorForTesting(note: String) {
        val target = checkNotNull(pendingAnnotation) { "No note editor is open" }
        saveAnnotation(target, note, target.color)
        annotationDialog?.dismiss()
    }

    internal val annotationEditorVisibleForTesting: Boolean
        get() = annotationDialog?.let { it.isShowing && it.window?.decorView?.isShown == true } == true

    internal fun dismissAnnotationEditorForTesting() {
        annotationDialog?.dismiss()
    }
    /** Where 加批注 on the card would put a PDF note (see `annotateTranslatedText`). */
    internal fun pdfAnnotationLocatorForTesting(): Locator? = pdfSelectionLocator() ?: latestLocator
    internal val translationLocatorForTesting: String? get() = currentTranslationLocatorJson
    private var currentTranslationLocatorJson: String? = null

    /** The AI chips of the translation card and what they answered (2.1.0 §4–§5). */
    private val aiActions by lazy {
        ReaderAIActions(
            scope = lifecycleScope,
            service = { graph.translationService },
            lensOptions = { mode ->
                ReadingLensOptions.from(
                    mode,
                    companionMode,
                    AdaptiveReadingAssistPolicy.resolve(readingSignals(), companionMode, book?.id)
                )
            }
        )
    }
    internal val aiActionsSnapshotsForTesting: kotlinx.coroutines.flow.StateFlow<ReaderAIActions.Snapshot>
        get() = aiActions.snapshots
    /** The AI 阅读透镜 sheet of the translation card (iOS `ReaderContextExplanationSheet`). */
    private val readingLens by lazy {
        ReaderLensExplanation(
            scope = lifecycleScope,
            service = { graph.translationService },
            isConfigured = { graph.translationSettings.isAIFeatureConfigured() },
            lensOptions = { mode ->
                ReadingLensOptions.from(
                    mode,
                    companionMode,
                    AdaptiveReadingAssistPolicy.resolve(readingSignals(), companionMode, book?.id)
                )
            },
            // iOS leaves the chapter out when it is only the book's title.
            chapterTitle = { currentChapterName.takeIf { it != book?.title } }
        )
    }
    /**
     * The card is held above the keyboard: the 追问 field has it (2.1.0 §5), or
     * 原文 is being revised in the card. See [holdCardAboveKeyboard].
     */
    private var aiInputFocused by mutableStateOf(false)
    private var followUpFieldFocused = false
    private var sourceEditInCard = false
    /**
     * The card's 原文 section and 修订: whether it is open, 注音 on it
     * and the text being revised. What 重新翻译 sent is the card's passage
     * from then on, and has no selection of its own ([canAnnotateTranslation]).
     */
    internal val bookSource = BookSourceRevisionState()
    /**
     * What the card's 语言 row was changed to (2.9.0): the pick (null is 自动)
     * and the request it sent. The card shows it only while the request on
     * screen is that one, so a card from another tap shows the settings' pair
     * again; it is dropped with the card.
     */
    private class CardLanguagePick(val choice: LanguageCode?, val requestSource: LanguageCode?, val target: LanguageCode)
    private var cardLanguagePick by mutableStateOf<CardLanguagePick?>(null)
    /** The window's adjust mode from before the 追问 field took the keyboard. */
    private var restingSoftInputAdjust: Int? = null
    /** The passage 合并翻译 built across a page break; no selection anchors it. */
    private var expandedSourceText: String? = null

    /** 第 N 次查 · 上次 … of the word a card shows, once its lookup is recorded (2.1.0 §8). */
    private data class LookupTally(
        val key: String,
        val word: String,
        val count: Int,
        val hint: String?,
        val inVocabulary: Boolean,
        /** 上次见 (2.7.0): another place the word was met, for the line under the card's translation. */
        val previous: PreviousEncounterLine? = null
    )
    private var lookupTally by mutableStateOf<LookupTally?>(null)
    /** The word window's tally, kept for the sheet 详细 opens (the window and its tally are gone by then). */
    private var wordWindowDetailTally: LookupTally? = null
    /** The one-word translation card whose lookup is already recorded, so a redraw does not count it again. */
    private var recordedTranslationWord: String? = null
    /** That card's own dictionary lookup, which 加入生词本 awaits directly so a transient reset cannot double-count. */
    private var translatedWordCountDeferred: Pair<String, kotlinx.coroutines.CompletableDeferred<LookupTally?>>? = null
    /** The word key that card counted, once its record is written (2.1.0 §8). */
    private var translationCountedLookupKey: String? = null
    /**
     * The lookup sheet came from 查词 on the translation card and has not
     * recorded yet: its first record of the word the card counted is not
     * counted again (2.1.0 §8).
     */
    private var lookupSheetFromTranslationCard = false
    /**
     * The lookup sheet was opened straight from the page (短按单词 or 查词 on
     * the long-press menu): closing it clears the selection on the page, as
     * iOS `contextualLookupDismissed` does.
     */
    private var lookupSheetFromPage = false
    /** The word window's serial: each lookup the word controller starts is a window of its own (2.10.0). */
    private var wordWindowSerial = 0L
    /** One window counts one lookup, and only a word the local dictionary has ([ReaderWordWindowLedger]). */
    private val wordWindowLedger = ReaderWordWindowLedger()
    /** The word key the window counted, so the sheet 详细 opens does not count it again. */
    private var wordWindowCountedKey: String? = null
    /** 加入生词本 was pressed on this word window. */
    private var wordWindowInVocabulary by mutableStateOf(false)
    /** 上次：意思 · 原句 of the word window's word, when it is being learned (2.10.0 R3 第一组补齐). */
    private var wordWindowPrevious by mutableStateOf<String?>(null)
    /** 本句里：… , the AI's one line about a second after the window's answer; null shows nothing. */
    private var wordWindowSense by mutableStateOf<String?>(null)
    /** 中日同形异义: the word's 整理 item says so. */
    private var wordWindowHomograph by mutableStateOf(false)
    private var senseFollowJob: Job? = null
    /** The same word in the same sentence is not asked twice ([SenseFollowRules.cacheKey]). */
    private val senseFollowCache = HashMap<String, String>()

    /** 本章还剩约 N 分钟 under the progress row (2.1.0 §9); EPUB only. */
    private var chapterEstimate by mutableStateOf<String?>(null)
    /** Where the chapter at a reading-order index ends, worked out once per chapter. */
    private var chapterEndCache: Pair<Int, Double?>? = null

    internal var currentAppearance by mutableStateOf(ReaderAppearance())
        private set

    private var bookmarks by mutableStateOf(emptyList<ReadingBookmarkEntity>())
    private var annotations by mutableStateOf(emptyList<ReadingAnnotationEntity>())
    private var currentProgress by mutableDoubleStateOf(0.0)
    /** 章节刻度尺 (3.0.0 SPEC 9.6). */
    private val rulerState = ReaderRulerState()
    private var rulerMarks by mutableStateOf(emptyList<Int>())
    private var rulerHasChapters by mutableStateOf(false)
    private var isCurrentPositionBookmarked by mutableStateOf(false)
    private var bookmarkEvent by mutableIntStateOf(0)
    private var bookmarkPage by mutableStateOf("")
    private var currentChapterIndex by mutableIntStateOf(-1)
    private var currentChapterName by mutableStateOf("")
    // Keep the title shown in the bars separate from the title used by reading sessions.
    private var visibleChapterTitle by mutableStateOf("")
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf(emptyList<ReaderSearchResultItem>())
    internal var searchPhase by mutableStateOf(BookSearchPhase.IDLE)
        private set
    private var searchJob: Job? = null
    private var searchGeneration = 0L
    private var searchNext: kotlinx.coroutines.channels.Channel<Unit>? = null
    private var lastHit: String? = null
    private var searchFlash: Job? = null
    private var lateSearch: Job? = null

    override fun onUserInteraction() {
        super.onUserInteraction()
        // A late chapter must never move the page after the reader has taken over.
        lateSearch?.cancel()
    }
    private var foldedChapters by mutableStateOf(emptySet<String>())
    private var lastChapterJump: String? = null
    internal val visibleSearchCount get() = searchResults.size
    private var searchMessage by mutableStateOf<String?>(null)
    private var companionMode by mutableStateOf(ReadingCompanionMode.FICTION)
    /** iOS `cardAIToast`: 已复制译文, 已存为笔记 … at the top of the reader for a moment. */
    private var cardToast by mutableStateOf<ReaderToast?>(null)
    private var cardToastJob: Job? = null
    /** iOS `readerAlertMessage`, shown as 阅读器提示. */
    private var readerAlertMessage by mutableStateOf<String?>(null)
    /**
     * The passage whose 重新翻译 is greyed out for 5 seconds after it was used
     * (iOS `isTranslationRetryCoolingDown`), instead of a message.
     */
    private var retryCooldownSource by mutableStateOf<String?>(null)
    private var retryCooldownJob: Job? = null
    private var isExpandingCrossPage by mutableStateOf(false)
    /** iOS `readerActivityMessage` while a tapped PDF page is being recognized. */
    private var isRecognizingPdfPage by mutableStateOf(false)
    /** 翻译, offered where a PDF page was long-pressed; null with no menu. */
    private var pdfTranslateMenu by mutableStateOf<PdfTranslateMenu?>(null)
    /** [point] in the navigator view, as a tap is; [inWindow] where the menu points. */
    private class PdfTranslateMenu(val point: PointF, val inWindow: IntOffset)
    private var anchorTopPx by mutableIntStateOf(0)
    private var anchorBottomPx by mutableIntStateOf(0)
    /** What opened the window on screen (2.10.0): decides its action row and whether handles keep a dragged place. */
    private var windowTrigger by mutableStateOf<ReaderWindowTrigger?>(null)
    /** The tapped line or column (layer px), for a window to clear it; null when only the selection is known. */
    private var focusRectPx by mutableStateOf<RectF?>(null)
    // Both the card shadow and PDF remapping follow the same gesture.
    private var floatingCardDragging by mutableStateOf(false)
    private var cardDragX by mutableFloatStateOf(0f)
    private var cardDragY by mutableFloatStateOf(0f)
    /** The size the reader dragged the window to (3.0.0 SPEC 9.8); goes with the window's place. */
    private val userWindow = ReaderWindowUserSize()
    private var anchorLeftPx by mutableIntStateOf(0)
    private var anchorRightPx by mutableIntStateOf(0)
    // Quick EPUB selections include the paired furigana rects. Keep that
    // merged geometry as the popup anchor instead of replacing it with
    // Readium's base-only selection bounds on the next coroutine turn.
    private var hasSelectionAnchor by mutableStateOf(false)
    // A post-measure collision correction. The first placement is chosen from
    // the available room; this value handles real card height, padding and
    // font-scale differences that are not known during the initial measure.
    private var popupAvoidanceX by mutableFloatStateOf(0f)
    private var popupAvoidanceY by mutableFloatStateOf(0f)
    private var selectionRects by mutableStateOf(emptyList<RectF>())
    private data class PdfAnnotationHit(val id: String, val bounds: RectF)
    private var pdfAnnotationRects by mutableStateOf(emptyList<PdfAnnotationHit>())
    private var floatingLayer: ComposeView? = null
    private var highlightLayer: ComposeView? = null
    private var locatorObservationJob: Job? = null
    /** Writes the chosen 排版方向 into each HTML resource as Readium serves it (SPEC 2.1). */
    private val writingModeInjection = ReaderWritingModeInjection()
    /** Whether the book is vertical by itself, decided from its OPF and stylesheets when it opens. */
    private var publicationLayout = ReaderPublicationLayout.HORIZONTAL_LTR
    private var detectedForHome: Pair<String, String>? = null
    private var writingModeConvergence: Job? = null
    private var writingModeConvergeRequested = false
    /** A page reported loaded since the last round; the next round's readings go to [writingModesAtPageLoad]. */
    private var writingModePageLoadPending = false
    /**
     * The body's computed writing mode of every EPUB page at the moment each
     * page reported loaded, oldest first; read by the device tests that check
     * no page is ever laid out in the other direction first. Kept short.
     */
    internal val writingModesAtPageLoad = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var readerContentLeftPx = 0
    private var readerContentTopPx = 0
    private var readerContentBottomPx = 0
    private var publicationWritingModeIsVertical by mutableStateOf(false)
    private var rulerReadsRightToLeft by mutableStateOf(false)
    /** The EPUB navigator was built with `disablePageTurnsWhileScrolling`, see [epubConfiguration]. */
    private var scrollPageTurnsDisabled = false
    private var pdfGeometryView: View? = null
    private var pdfGeometryScrollListener: ViewTreeObserver.OnScrollChangedListener? = null
    private var pdfGeometryLayoutListener: View.OnLayoutChangeListener? = null
    private var pdfGeometryDrawListener: ViewTreeObserver.OnDrawListener? = null
    private var pdfViewportSignature: PdfTapTranslationController.ViewportSignature? = null
    private var pdfGeometryRefreshPosted = false

    // The two layouts, after iOS `EPUBReaderViewModel`: the standard one keeps
    // its bars and lays the page out between them; the immersive one starts
    // with the bars away and brings them back for a few seconds on request.
    private val layoutModeState = mutableStateOf(ReaderLayoutMode.STANDARD)
    private val layoutMode: ReaderLayoutMode get() = layoutModeState.value
    private val controlsVisibleState = mutableStateOf(true)
    private val controlsVisible: Boolean get() = controlsVisibleState.value
    private var chromeAutoHideJob: Job? = null
    private var isChromeAutoHideSuspended = false
    /** The right-edge "点句翻译已开启" reminder is still due (iOS `isQuickTranslationIndicatorVisible`). */
    private var isQuickTranslationIndicatorVisible by mutableStateOf(false)
    private var systemBarTopPx by mutableIntStateOf(0)
    /**
     * Where the top bar's capsules start: at least the status bar's height even while the status
     * bar is hidden (immersive reading hides it), as iOS keeps its top safe area under a hidden
     * status bar. The page itself still runs under the hidden bar ([systemBarTopPx]).
     */
    private var chromeTopInsetPx by mutableIntStateOf(0)
    private var systemBarBottomPx by mutableIntStateOf(0)
    /** Measured, including the system bar each bar paints behind. */
    private var topChromeHeightPx by mutableIntStateOf(0)
    private var bottomChromeHeightPx by mutableIntStateOf(0)
    private var topChromeView: View? = null
    private var bottomChromeView: View? = null
    private var revealTopView: View? = null
    private var revealBottomView: View? = null
    private var readerContainerView: View? = null
    private var previousChapterEnd: String? = null
    private val pageContainer get() = readerContainerView as? VerticalPageContainer

    private var paperTurn: ReaderPaperTurn? = null
    internal val isPaperReady: Boolean get() = paperTurn?.pictured == true

    // Kept in a field: the preferences hold their listeners weakly.
    private val turnEffectListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "turnEffect") paperTurn?.forget()
    }

    /** 仿真翻页 for the paged text of an EPUB (3.0.0 §9.5); a PDF keeps its own scrolling. */
    private val paperHost = object : ReaderPaperTurn.Host {
        override val mode: ReaderPaperTurnPolicy.Mode
            get() = when {
                getSharedPreferences("reader.surface", 0).getInt("turnEffect", 1) != 2 ||
                    navigator == null || currentAppearance.scroll ||
                    publication?.metadata?.layout == org.readium.r2.shared.publication.Layout.FIXED ->
                    ReaderPaperTurnPolicy.Mode.OFF
                systemReducesMotion() -> ReaderPaperTurnPolicy.Mode.INSTANT
                // PixelCopy came with Android 8.
                Build.VERSION.SDK_INT < 26 ||
                    getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice != false ->
                    ReaderPaperTurnPolicy.Mode.OFF
                else -> ReaderPaperTurnPolicy.Mode.CURL
            }
        override val blocked: Boolean
            get() = isReaderWindowOpen() || tapTranslationController?.selecting == true || frameListener != null
        // The picture is taken from the window, so nothing may float over the page.
        override val showsPlainPage: Boolean
            get() = !isFinishing && cardToast == null && !isExpandingCrossPage &&
                (layoutMode == ReaderLayoutMode.STANDARD || topChromeView?.visibility != View.VISIBLE &&
                    !(isQuickTranslationIndicatorVisible &&
                        graph.translationSettings.preferences.value.quickTranslationEnabled))
        override val rightToLeft: Boolean
            get() = navigator?.settings?.value?.readingProgression ==
                org.readium.r2.navigator.preferences.ReadingProgression.RTL
        override val paperColor: Int get() = pageColorArgb()

        override fun web(): android.webkit.WebView? = visibleEpubWebView() as? android.webkit.WebView

        override suspend fun picture(web: android.webkit.WebView): android.graphics.Bitmap? {
            if (Build.VERSION.SDK_INT < 26) return null
            val at = IntArray(2)
            web.getLocationInWindow(at)
            val area = android.graphics.Rect(at[0], at[1], at[0] + web.width, at[1] + web.height)
            if (at[0] < 0 || at[1] < 0 || area.right > window.decorView.width ||
                area.bottom > window.decorView.height) return null
            val bitmap = android.graphics.Bitmap.createBitmap(
                area.width(), area.height(), android.graphics.Bitmap.Config.ARGB_8888
            )
            val copied = kotlinx.coroutines.CompletableDeferred<Boolean>()
            try {
                android.view.PixelCopy.request(
                    window, area, bitmap,
                    { result -> copied.complete(result == android.view.PixelCopy.SUCCESS) },
                    android.os.Handler(android.os.Looper.getMainLooper())
                )
            } catch (_: IllegalArgumentException) {
                return null // The window has no surface yet, or no longer.
            }
            return if (copied.await()) bitmap else null
        }

        override suspend fun reach(web: android.webkit.WebView): ReaderPaperTurn.Around? {
            val chapter = chapterForTurn()
            fun kind(inside: Boolean, step: Int) = when {
                inside -> ReaderPaperTurn.Reach.PAGE
                chapter + step in readingOrder.indices -> ReaderPaperTurn.Reach.CHAPTER
                else -> ReaderPaperTurn.Reach.NONE
            }
            if (web !== verticalPage()) {
                val on = if (rightToLeft) -1 else 1
                return ReaderPaperTurn.Around(
                    kind(web.canScrollHorizontally(-on), -1), kind(web.canScrollHorizontally(on), 1)
                )
            }
            val answer = kotlinx.coroutines.CompletableDeferred<String?>()
            web.evaluateJavascript(
                "(()=>{const p=window.__jrPages;return p?[p.nearest(),p.cuts.length]:null})()"
            ) { answer.complete(it) }
            val raw = answer.await() ?: return null
            val cut = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return null
            val index = cut.optInt(0)
            return ReaderPaperTurn.Around(
                kind(index > 0, -1), kind(index < cut.optInt(1) - 1, 1), index
            )
        }

        override fun jump(forward: Boolean, chapter: Boolean) {
            val step = if (forward) 1 else -1
            if (chapter && verticalPage() != null) turnAcrossSpine(chapterForTurn(), step)
            else if (forward) turnToNextPage() else turnToPreviousPage()
        }

        override fun back(to: ReaderPaperTurn.Place, page: Int) {
            if (verticalPage() != null) pageContainer?.revealPage(page)
            else web()?.let { it.scrollTo(to.x, it.scrollY) }
        }

        override suspend fun drawn() {
            delay(40)
            kotlinx.coroutines.withTimeoutOrNull(2_500L) { while (frameListener != null) delay(16) }
            val page = web() ?: return
            val painted = kotlinx.coroutines.CompletableDeferred<Unit>()
            page.postVisualStateCallback(2L, object : android.webkit.WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    painted.complete(Unit)
                }
            })
            kotlinx.coroutines.withTimeoutOrNull(400L) { painted.await() }
            delay(32)
        }

        override fun decided() {
            pageContainer?.alignSoon()
        }
    }

    private fun verticalPage(): android.webkit.WebView? {
        if (currentAppearance.scroll || !publicationWritingModeIsVertical ||
            publication?.metadata?.layout == org.readium.r2.shared.publication.Layout.FIXED) return null
        return visibleEpubWebView() as? android.webkit.WebView
    }

    // 上下边距 (2.0.1). Readium's own per-page padding is switched off
    // (`readium_navigator_epub_vertical_padding` is 0dp) and the same gap is
    // drawn here as container padding, so it can follow the setting.
    /** The setting, a multiple of [ReaderInterfaceDefaults.CONTENT_EDGE_INSET_DP]. */
    private var verticalMargins = 1f
    /**
     * A paginated or vertical EPUB page is on (or about to be on) screen.
     * False for a PDF, which is fitted to the screen, and for horizontal text
     * that scrolls, which runs under the edge the way Readium laid it out
     * before.
     */
    private var epubPageInsetApplies = false
    /** The part of the container's padding that is 上下边距, in pixels. */
    private var readerContentEdgeInsetPx = 0
    private var navigatorSettingsJob: Job? = null

    /** iOS `isChromeVisible`: the standard layout always shows its bars. */
    internal val isChromeVisible: Boolean
        get() = layoutMode == ReaderLayoutMode.STANDARD || controlsVisible

    internal val layoutModeForTesting: ReaderLayoutMode get() = layoutMode

    /** Top and bottom of the area cards may use, in the floating layer's window coordinates. */
    internal var translationSafeAreaForTesting: RectF? = null
        private set

    private data class PopupShift(
        val dx: Float,
        val dy: Float
    )

    /**
     * Where the floating card was last laid out: its resting corner before the
     * drag and collision offsets, and the range its corner may take so the
     * whole card stays inside the safe area.
     */
    private class FloatingCardPlacement {
        var originX = 0f
        var originY = 0f
        var minX = 0f
        var maxX = 0f
        var minY = 0f
        var maxY = 0f
    }

    private val floatingCardPlacement = FloatingCardPlacement()

    /** The size, in pixels, the floating window was last laid out at; what a throw measures its 40% by. */
    private var floatingCardSizePx: Pair<Int, Int> = 0 to 0
    /** 3.0.0 SPEC 9.3: where the window on screen was last placed (layer px), for its closing. */
    private var windowFramePx: RectF? = null
    private var closingWindow by mutableStateOf<com.jerreader.shared.ui.ReaderWindowClosing?>(null)
    /** 3.0.0 SPEC 9.4: the sentence a tap just marked on a PDF page, in the PDF view's pixels. */
    private var pdfTapEffect by mutableStateOf<PdfTapEffect?>(null)
    private class PdfTapEffect(val rects: List<RectF>, val tap: PointF, val page: RectF, val characters: Int)

    private data class PendingAnnotation(
        val selectedText: String,
        val locator: Locator,
        val existingId: String? = null,
        val note: String = "",
        val color: String = "yellow",
        val geometryJson: String? = null
    )

    private var viewportOrientation = android.content.res.Configuration.ORIENTATION_UNDEFINED
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        val rotated = viewportOrientation != newConfig.orientation
        viewportOrientation = newConfig.orientation
        if (rotated && frameListener == null && isReaderWindowOpen()) {
            pageContainer?.preservePositionOnRotation()
        }
        super.onConfigurationChanged(newConfig)
        paperTurn?.forget()
        // A configuration update for night mode or the keyboard must not
        // start navigation. A chapter jump already owns its visual callback.
        if (rotated && navigator != null && frameListener == null) {
            // A selection belongs to the old columns. Leaving its window open
            // blocks both alignNow and the delayed layout pass, so Readium
            // can persist the old pixel offset as a different page.
            if (isReaderWindowOpen() && verticalPage() != null) closeReaderWindow()
            if (!isReaderWindowOpen()) waitForEpubFrame(rotating = true)
        }
    }

    private var deskEntry: com.jerreader.android.ui.DeskTransition? = null
    private var firstScreen: String? = null

    // Readium enriches the initial locator with title, text and positions
    // during layout. Those are not turns. Compare page coordinates only.
    private fun deskPosition(locator: Locator): String = if (pdfPublicationOpen)
        "pdf:" + (locator.locations.position?.toString() ?: bookmarkKey(locator))
    else bookmarkKey(locator)

    private fun trackDeskPosition(locator: Locator) {
        if (deskEntry == null) return
        val key = deskPosition(locator)
        if (firstScreen == null) {
            if (findViewById<View>(R.id.reader_loading)?.visibility == View.GONE) firstScreen = key
        } else if (firstScreen != key) deskEntry?.discardReturnImage()
    }

    override fun finish() {
        val entry = deskEntry
        if (entry == null) {
            super.finish()
            if (android.os.Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled()) {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, com.jerreader.android.R.anim.reader_return)
            }
        } else entry.close(firstScreen == null || firstScreen == latestLocator?.let(::deskPosition)) { super.finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Android may restore Navigator fragments before the publication is
        // reopened. A dummy factory makes restoration safe until we replace it.
        supportFragmentManager.fragmentFactory = if (looksLikePdf()) {
            PdfNavigatorFragment.createDummyFactory(pdfiumEngineProvider())
        } else {
            EpubNavigatorFragment.createDummyFactory()
        }
        super.onCreate(savedInstanceState)
        viewportOrientation = resources.configuration.orientation

        supportFragmentManager.findFragmentByTag(NAVIGATOR_TAG)?.let { restored ->
            supportFragmentManager.commitNow { remove(restored) }
        }

        showRoot()
        if (savedInstanceState == null) {
            deskEntry = com.jerreader.android.ui.DeskTransition.attach(
                this, intent.getStringExtra(EXTRA_BOOK_ID), ::pageColorArgb
            ) { findViewById<View>(R.id.reader_loading)?.visibility == View.GONE }
        }
        updateSystemBarAppearance()
        installBackToCloseWindow()
        lifecycleScope.launch { resolveAndOpenPublication() }
        // Said once for a run of failed saves; the flag clears with the next one that lands.
        lifecycleScope.launch {
            session.saveFailed.collect { failed ->
                if (failed) readerAlertMessage = "阅读进度或设置暂时无法保存。请检查本机存储空间；App 会在下一次进度更新时继续尝试。"
            }
        }
        // 本章还剩约 N 分钟 also moves while the reader stays on one page.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    refreshChapterEstimate()
                    delay(CHAPTER_ESTIMATE_REFRESH_MILLIS)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (book != null && publication != null) session.recorder.startClock()
    }

    /**
     * The back gesture (or key) closes the window first and leaves the reader
     * only when none is open (2.10.0 SPEC 2.4). The callback is enabled just
     * while a window is on screen, so with none open the system's own back
     * runs as it always did.
     */
    private fun installBackToCloseWindow() {
        val closeWindowFirst = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                closeReaderWindow()
            }
        }
        onBackPressedDispatcher.addCallback(this, closeWindowFirst)
        lifecycleScope.launch {
            snapshotFlow { isReaderWindowOpen() }.collect { open -> closeWindowFirst.isEnabled = open }
        }
    }

    /** A translation or a word window is on screen. */
    internal fun isReaderWindowOpen(): Boolean = currentTranslationState != null || currentWordLookupState != null

    /**
     * Closes the window on screen, whichever it is, the way its 关闭 does. The
     * page turning, the table of contents and the settings call it so a
     * window never stays over what has changed under it.
     */
    internal fun closeReaderWindow() {
        if (currentTranslationState != null) dismissTranslation()
        if (currentWordLookupState != null) dismissWordLookup()
    }

    override fun onPause() {
        detectedForHome?.let { (id, value) -> graph.appSettings.updatePublicationLayout(id, value) }
        session.recorder.pause()
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) paperTurn?.drop()
    }

    @SuppressLint("LogNotTimber")
    override fun onDestroy() {
        paperTurn?.drop()
        finishFrameWait()
        stopSearch()
        searchFlash?.cancel()
        session.recorder.pause()
        writingModeConvergence?.cancel()
        writingModeConvergence = null
        locatorObservationJob?.cancel()
        locatorObservationJob = null
        navigator?.removeDecorationListener(annotationDecorationListener)
        removePdfGeometryListeners()
        wordInteractionController?.detach()
        wordInteractionController = null
        tapTranslationController?.detach()
        tapTranslationController = null
        pdfTranslationController?.close()
        pdfTranslationController = null
        annotationDialog?.dismiss()
        annotationDialog = null
        // FragmentActivity tears down the navigator and its WebViews in super.onDestroy.
        try {
            super.onDestroy()
        } finally {
            publication?.close()
            publication = null
            navigator = null
            pdfNavigator = null
        }

        if (::expectedSnapshot.isInitialized) {
            val closedSnapshot = expectedSnapshot
            // The application scope survives Activity destruction; never hash an entire book on UI.
            graph.applicationScope.launch {
                // R6-T1-android-3: a book removed from the shelf while the reader closes (a test, or 删除 right
                // after leaving) leaves nothing to compare; that is not a changed file and must not crash.
                val unchanged = PublicationIntegrity.unchangedOrRemoved(closedSnapshot)
                if (!unchanged) {
                    Log.e(INTEGRITY_TAG, "Readium session changed immutable publication bytes or mtime")
                }
            }
        }
    }

    private fun closeUnattachedPublication() {
        // Once attached, the fragment keeps the publication alive until its view is gone.
        if (navigator == null && pdfNavigator == null) {
            publication?.close()
            publication = null
        }
    }

    private fun looksLikePdf(): Boolean {
        val declaredFormat = intent.getStringExtra(EXTRA_SOURCE_FORMAT)
        if (declaredFormat != null) return declaredFormat.equals(BookFormat.PDF.fileExtension, true)
        return intent.getStringExtra(EXTRA_PUBLICATION_PATH)?.endsWith(".pdf", true) == true
    }

    /** The format the loading card names, as iOS `BookFormat.displayName` (EPUB, PDF, DOCX, TXT). */
    private fun loadingFormatName(): String =
        (book?.sourceFormat ?: intent.getStringExtra(EXTRA_SOURCE_FORMAT))
            ?.takeIf(String::isNotBlank)
            ?.uppercase()
            ?: if (looksLikePdf()) "PDF" else "EPUB"

    private suspend fun resolveAndOpenPublication() {
        try {
            withTimeout(READER_OPEN_TIMEOUT_MILLIS) {
                resolveAndOpenPublicationWithinTimeout()
            }
        } catch (_: TimeoutCancellationException) {
            closeUnattachedPublication()
            showError("打开出版物超过 25 秒，请检查文件是否完整后重试。")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            closeUnattachedPublication()
            showError(error.message ?: "无法打开该出版物。")
        }
    }

    private suspend fun resolveAndOpenPublicationWithinTimeout() {
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        val resolvedBook = bookId?.let { graph.repository.book(it) }
        book = resolvedBook
        resolvedBook?.let { opened ->
            session.recorder.begin(opened.id)
            companionMode = loadCompanionMode(opened.id)
        }

        val snapshot = when {
            resolvedBook != null -> {
                val file = graph.publicationStore.resolvePublication(resolvedBook.publicationFileName)
                PublicationSnapshot(
                    path = file.absolutePath,
                    sha256 = resolvedBook.fingerprint,
                    lastModified = resolvedBook.publicationLastModified
                )
            }

            else -> intentSnapshot()
        }

        if (snapshot == null) {
            showError(if (bookId == null) "缺少出版物信息。" else "书架中找不到该书籍。")
            return
        }
        expectedSnapshot = snapshot
        if (!withContext(Dispatchers.IO) { PublicationIntegrity.isUnchanged(snapshot) }) {
            val missing = withContext(Dispatchers.IO) { !File(snapshot.path).exists() }
            showError((if (missing) "找不到这本书的本地副本。" else "出版物副本在打开前已发生变化。") + RESTORE_BOOK_HINT)
            return
        }

        resolvedBook?.let(::observeReaderRecords)
        openPublication(File(snapshot.path), resolvedBook)
    }

    private fun observeReaderRecords(libraryBook: LibraryBook) {
        lifecycleScope.launch {
            graph.readerRecords.observeBookmarks(libraryBook.id).collectLatest { records ->
                bookmarks = records
                refreshBookmarkState()
            }
        }
        lifecycleScope.launch {
            graph.readerRecords.observeAnnotations(libraryBook.id).collectLatest { records ->
                annotations = records
                applyAnnotationDecorations()
                latestLocator?.let(::refreshPdfAnnotationRects)
            }
        }
    }

    private fun showRoot() {
        val density = resources.displayMetrics.density
        // The first state comes from the stored choice, as iOS sets it up when
        // the reader opens: the immersive layout opens with the bars away.
        val startPreferences = graph.appSettings.preferences.value
        layoutModeState.value = startPreferences.layoutMode
        controlsVisibleState.value = startPreferences.layoutMode == ReaderLayoutMode.STANDARD
        isQuickTranslationIndicatorVisible =
            graph.translationSettings.preferences.value.quickTranslationEnabled
        // Painted in the page colour, so the strips outside the page and the
        // translucent bars read as part of the page.
        val root = FrameLayout(this).apply { setBackgroundColor(pageColorArgb()) }
        val readerContainer = VerticalPageContainer(this,
            page = ::verticalPage,
            onAligned = ::recordVerticalCut,
            blocked = { isReaderWindowOpen() || tapTranslationController?.selecting == true },
            rtl = { navigator?.settings?.value?.readingProgression == org.readium.r2.navigator.preferences.ReadingProgression.RTL },
            boundary = { step -> turnAcrossSpine(chapterForTurn(), step) }
        ).apply { id = R.id.reader_container }
        root.addView(
            readerContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        // A cross-chapter quotation needs both layout and a scroll to its
        // page. Keep the intermediate first page behind the progress view.
        root.addView(chapterPaper, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        // The curling sheet lies over the page and under the bars.
        val paperView = ReaderPaperView(this)
        root.addView(paperView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        paperTurn = ReaderPaperTurn(lifecycleScope, paperView, paperHost)
        readerContainer.paperTurn = paperTurn
        getSharedPreferences("reader.surface", 0).registerOnSharedPreferenceChangeListener(turnEffectListener)
        // EPUB keeps the loading card until the central document can draw.
        root.addView(
            readerComposeView {
                ReaderLoadingView(
                    title = if (rotatingPage) "正在调整排版…" else if (loadingChapter) "正在跳转章节…" else book?.title?.let { "正在打开《$it》" } ?: "正在打开…",
                    detail = if (rotatingPage) "正在定位当前段落" else if (loadingChapter) "正在加载目标位置" else "正在由 Readium 解析 ${loadingFormatName()} 内容"
                )
            }.apply { id = R.id.reader_loading },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        // The ruler's blank sheets turn over the page, under the bars.
        root.addView(
            readerComposeView {
                ReaderRulerSheets(
                    state = rulerState,
                    pageColor = pageComposeColor(),
                    spineOnRight = publicationWritingModeIsVertical || rulerReadsRightToLeft
                )
            },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val topChrome = readerComposeView {
            val appPreferences by graph.appSettings.preferences.collectAsState()
            ReaderTopChrome(
                chapterTitle = visibleChapterTitle,
                bookTitle = book?.title ?: "Jerreader",
                isBookmarked = isCurrentPositionBookmarked,
                // The reader's own 关闭 leaves the reader even with a window open (the back gesture would only close the window).
                onClose = ::finish,
                onTableOfContents = ::showNavigationPanel,
                onToggleBookmark = ::toggleBookmark,
                onAppearance = ::showAppearance,
                pageColor = pageComposeColor(),
                transparency = appPreferences.topBarTransparency,
                topInset = with(LocalDensity.current) { chromeTopInsetPx.toDp() },
                onInteraction = ::noteChromeInteraction
            )
        }.apply { id = R.id.reader_top_chrome }
        root.addView(
            topChrome,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        val bottomChrome = readerComposeView {
            val appPreferences by graph.appSettings.preferences.collectAsState()
            val translationPreferences by graph.translationSettings.preferences.collectAsState()
            ReaderBottomChrome(
                chapterLabel = visibleChapterTitle,
                progress = currentProgress,
                showProgress = appPreferences.showReadingProgress,
                chapterLabelAt = ::chapterTitleAtProgress,
                onSeek = ::goToProgress,
                // iOS `canGoToAdjacentChapter`: the contents list has more than one entry.
                canGoToAdjacentChapter = tableOfContentsCount > 1,
                onPreviousChapter = { goToAdjacentChapter(-1) },
                onNextChapter = { goToAdjacentChapter(1) },
                onPreviousPage = ::goToPreviousPage,
                onNextPage = ::goToNextPage,
                isQuickTranslationEnabled = translationPreferences.quickTranslationEnabled,
                onToggleQuickTranslation = {
                    graph.translationSettings.updateQuickTranslationEnabled(
                        !translationPreferences.quickTranslationEnabled
                    )
                },
                pageColor = pageComposeColor(),
                transparency = appPreferences.bottomBarTransparency,
                bottomInset = with(LocalDensity.current) { systemBarBottomPx.toDp() },
                onInteraction = ::noteChromeInteraction,
                onScrubbingChanged = ::setChromeAutoHideSuspended,
                chapterEstimate = chapterEstimate,
                ruler = rulerState,
                chapterMarks = rulerMarks,
                raised = isChromeVisible,
                tipAt = { progress ->
                    val percent = "${ReaderRuler.percent(progress)}%"
                    if (rulerHasChapters) "${chapterTitleAtProgress(progress)}，$percent" else percent
                }
            )
        }.apply { id = R.id.reader_bottom_chrome }
        root.addView(
            bottomChrome,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // In the immersive layout a tap on the text looks a word up or
        // translates, so the blank strips above and below the text bring the
        // bars back (iOS `immersiveRevealZones`). Each covers the system bar
        // and the page's own edge inset, never a line of text.
        val revealTop = revealZone(R.id.reader_reveal_top)
        root.addView(revealTop, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.TOP))
        val revealBottom = revealZone(R.id.reader_reveal_bottom)
        root.addView(revealBottom, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.BOTTOM))

        // Above the reveal strips, so 回到原处 takes its own tap.
        root.addView(
            readerComposeView {
                val appPreferences by graph.appSettings.preferences.collectAsState()
                val density = LocalDensity.current
                com.jerreader.shared.ui.ReaderBookmarkFlag(
                    bookmarkPage, isCurrentPositionBookmarked, bookmarkEvent, isChromeVisible,
                    with(density) { systemBarTopPx.toDp() }
                )
                ReaderRulerOverlay(
                    state = rulerState,
                    progress = currentProgress,
                    pageColor = pageComposeColor(),
                    mirrored = false,
                    showsTube = appPreferences.showReadingProgress &&
                        layoutMode == ReaderLayoutMode.IMMERSIVE && !isChromeVisible,
                    pillBottom = with(density) {
                        if (isChromeVisible) bottomChromeHeightPx.toDp() + 10.dp else systemBarBottomPx.toDp() + 20.dp
                    },
                    tubeBottom = with(density) { systemBarBottomPx.toDp() } + 4.dp,
                    onSeek = { progress ->
                        noteChromeInteraction()
                        goToProgress(progress)
                    }
                )
            },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Keep persisted PDF highlights in a non-interactive layer that is never
        // hidden with the translation card. This mirrors iOS's independent
        // PDFAnnotation overlay while keeping cards dismissible.
        val highlightView = readerComposeView { SelectionHighlightLayer() }.apply {
            isClickable = false
            isFocusable = false
        }
        root.addView(
            highlightView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val indicatorView = readerComposeView { QuickTranslationIndicator() }
        root.addView(
            indicatorView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val overlayView = readerComposeView { ReaderFloatingLayer() }
        root.addView(
            overlayView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        // iOS's reader notices over everything: the card's toast or
        // 正在读取跨页句段… under the top bar, and 阅读器提示. It takes no touch.
        val noticeView = readerComposeView { ReaderNoticeLayer() }
        root.addView(
            noticeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        highlightLayer = highlightView
        floatingLayer = overlayView
        topChromeView = topChrome
        bottomChromeView = bottomChrome
        revealTopView = revealTop
        revealBottomView = revealBottom
        readerContainerView = readerContainer

        // Measured, so the page sits exactly between the bars in the standard
        // layout whatever the text size or the progress-row setting.
        topChrome.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (view.height != topChromeHeightPx) {
                topChromeHeightPx = view.height
                view.post(::updateReaderContentPadding)
            }
        }
        bottomChrome.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (view.height != bottomChromeHeightPx) {
                bottomChromeHeightPx = view.height
                view.post(::updateReaderContentPadding)
            }
        }

        verticalMargins = graph.appSettings.preferences.value.verticalMargins
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            // Transient status/navigation bars must not resize the Readium viewport.
            val bars = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            // Three-button navigation can sit on either side in landscape.
            // Inset the common parent so Readium, its highlights and the
            // floating layers continue to use the same horizontal origin.
            if (root.paddingLeft != bars.left || root.paddingRight != bars.right) {
                root.updatePadding(left = bars.left, right = bars.right)
            }
            systemBarTopPx = bars.top
            systemBarBottomPx = bars.bottom
            chromeTopInsetPx = maxOf(
                bars.top,
                insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top
            )
            // The floating layers work inside the system bars, the way the iOS
            // overlays work inside the safe area.
            highlightView.updatePadding(top = bars.top, bottom = bars.bottom)
            indicatorView.updatePadding(top = bars.top, bottom = bars.bottom)
            overlayView.updatePadding(top = bars.top, bottom = bars.bottom)
            updateReaderContentPadding()
            insets
        }
        rootView = root
        setContentView(root)
        updateChromePresentation(animated = false)
        lifecycleScope.launch {
            var lastStatusBarHidden: Boolean? = null
            graph.appSettings.preferences.collectLatest { preferences ->
                setLayoutMode(preferences.layoutMode)
                if (verticalMargins != preferences.verticalMargins) {
                    verticalMargins = preferences.verticalMargins
                    updateReaderContentPadding()
                }
                // The immersive layout is full screen by definition; the
                // standard one keeps the separate 隐藏状态栏 choice, as on iOS.
                val statusBarHidden = preferences.immersiveReading ||
                    preferences.layoutMode == ReaderLayoutMode.IMMERSIVE
                if (lastStatusBarHidden != statusBarHidden) {
                    lastStatusBarHidden = statusBarHidden
                    val controller = androidx.core.view.WindowCompat.getInsetsController(window, root)
                    controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    if (statusBarHidden) controller.hide(WindowInsetsCompat.Type.statusBars())
                    else controller.show(WindowInsetsCompat.Type.statusBars())
                    ViewCompat.requestApplyInsets(root)
                }
            }
        }
        lifecycleScope.launch {
            var lastEnabled: Boolean? = null
            var lastUnit: com.jerreader.shared.translation.QuickTranslationUnit? = null
            graph.translationSettings.preferences.collectLatest { preferences ->
                val enabled = preferences.quickTranslationEnabled
                val unit = preferences.quickTranslationUnit
                val previousEnabled = lastEnabled
                val previousUnit = lastUnit
                lastEnabled = enabled
                lastUnit = unit
                if (previousEnabled == null) return@collectLatest
                if (previousEnabled != enabled) {
                    // iOS `setQuickSentenceTranslationEnabled`: a fresh mode
                    // gets a fresh reminder, and the bars come back through the
                    // countdown so the immersive layout still hides them.
                    dismissTranslation()
                    isQuickTranslationIndicatorVisible = enabled
                    showReaderControls()
                } else if (previousUnit != unit) {
                    showReaderControls()
                }
            }
        }
    }

    private fun revealZone(viewId: Int): View = View(this).apply {
        id = viewId
        contentDescription = "显示阅读控制"
        visibility = View.GONE
        setOnClickListener { showReaderControls() }
    }

    /**
     * The standard layout lays the page out between the bars; the immersive
     * one runs it under them, inside the system bars only. Showing or hiding
     * the bars never changes this, so it never makes Readium paginate again.
     */
    private fun updateReaderContentPadding() {
        val container = readerContainerView ?: return
        // The bars are Compose, so their dp are interface dp (2.10.0 比例归一).
        val density = interfaceDensity
        val top: Int
        val bottom: Int
        if (layoutMode == ReaderLayoutMode.STANDARD) {
            // Until the bars are measured, iOS's own first guesses (44 and 78).
            val topBar = topChromeHeightPx.takeIf { it > 0 }
                ?: (chromeTopInsetPx + (44 * density).toInt())
            val bottomBar = bottomChromeHeightPx.takeIf { it > 0 }
                ?: (systemBarBottomPx + (78 * density).toInt())
            top = maxOf(topBar, systemBarTopPx)
            bottom = maxOf(bottomBar, systemBarBottomPx)
        } else {
            top = systemBarTopPx
            bottom = systemBarBottomPx
        }
        val edge = if (epubPageInsetApplies) {
            (ReaderInterfaceDefaults.CONTENT_EDGE_INSET_DP * verticalMargins * density).roundToInt()
        } else {
            0
        }
        readerContentEdgeInsetPx = edge
        if (container.paddingTop != top + edge || container.paddingBottom != bottom + edge) {
            container.updatePadding(top = top + edge, bottom = bottom + edge)
        }
        updateRevealZoneHeights()
        // The floating layer already carries the system-bar padding, so the
        // page offset used for highlights and anchors excludes it. The exact
        // value is measured again from the page before each use.
        readerContentTopPx = (top + edge - systemBarTopPx).coerceAtLeast(0)
    }

    /**
     * The blank strips that bring the bars back in the immersive layout cover
     * the system bar and the page's own gap, never a line of text; they keep
     * a height a finger can find when 上下边距 is set to none on a screen with
     * no system bar at that edge.
     */
    private fun updateRevealZoneHeights() {
        val density = interfaceDensity
        val pageGap = if (epubPageInsetApplies) {
            readerContentEdgeInsetPx
        } else {
            (ReaderInterfaceDefaults.CONTENT_EDGE_INSET_DP * density).roundToInt()
        }
        val edge = (pageGap - (2 * density).roundToInt()).coerceAtLeast(0)
        val minimum = ((if (pdfPublicationOpen) 44 else 12) * density).roundToInt()
        revealTopView?.let { view ->
            val height = systemBarTopPx + maxOf(edge, minimum)
            if (view.layoutParams?.height != height) view.updateLayoutParams { this.height = height }
        }
        revealBottomView?.let { view ->
            val height = systemBarBottomPx + maxOf(edge, minimum)
            if (view.layoutParams?.height != height) view.updateLayoutParams { this.height = height }
        }
    }

    private fun setLayoutMode(mode: ReaderLayoutMode) {
        if (layoutMode == mode) return
        layoutModeState.value = mode
        cancelChromeAutoHide()
        // Switching happens from the settings panel: the standard layout brings
        // the bars back for good, the immersive one starts with them away.
        controlsVisibleState.value = mode == ReaderLayoutMode.STANDARD
        updateReaderContentPadding()
        updateChromePresentation(animated = true)
    }

    private fun setControlsVisible(visible: Boolean) {
        if (controlsVisible == visible) return
        controlsVisibleState.value = visible
        updateChromePresentation(animated = true)
    }

    private fun showReaderControls() {
        setControlsVisible(true)
        scheduleChromeAutoHide()
    }

    /**
     * A tap on the page that neither turned it nor hit text to translate or
     * look up. The standard layout keeps its bars, so only the immersive one
     * reacts.
     */
    private fun handleContentTap() {
        if (layoutMode != ReaderLayoutMode.IMMERSIVE) {
            setControlsVisible(true)
            return
        }
        setControlsVisible(!controlsVisible)
        if (controlsVisible) scheduleChromeAutoHide() else cancelChromeAutoHide()
    }

    /** Any touch on the bars restarts the immersive auto-hide countdown. */
    private fun noteChromeInteraction() {
        if (layoutMode != ReaderLayoutMode.IMMERSIVE || !controlsVisible) return
        scheduleChromeAutoHide()
    }

    /** Dragging the progress slider must not lose the bars mid-drag. */
    private fun setChromeAutoHideSuspended(suspended: Boolean) {
        isChromeAutoHideSuspended = suspended
        if (suspended) cancelChromeAutoHide() else noteChromeInteraction()
    }

    private fun scheduleChromeAutoHide() {
        cancelChromeAutoHide()
        if (layoutMode != ReaderLayoutMode.IMMERSIVE || !controlsVisible ||
            isChromeAutoHideSuspended || isFinishing || isDestroyed
        ) return
        chromeAutoHideJob = lifecycleScope.launch {
            delay(ReaderInterfaceDefaults.IMMERSIVE_CHROME_AUTO_HIDE_MILLIS)
            chromeAutoHideJob = null
            if (layoutMode == ReaderLayoutMode.IMMERSIVE && !isChromeAutoHideSuspended) {
                setControlsVisible(false)
            }
        }
    }

    private fun cancelChromeAutoHide() {
        chromeAutoHideJob?.cancel()
        chromeAutoHideJob = null
    }

    /**
     * iOS `readerChromeBar`: a bar fades while it travels 12dp towards its own
     * edge (JerreaderMotion.chrome, 0.20 s, no bounce). Only drawing properties
     * change, so the measured heights, and with them the page and Readium's
     * pagination, stay put; only switching the layout re-paginates. A hidden
     * bar is invisible rather than gone, which also lets taps through to the
     * page. With the system animations off the bars just switch.
     */
    private fun updateChromePresentation(animated: Boolean) {
        val visible = isChromeVisible
        // areAnimatorsEnabled() needs API 26; below that the system scale
        // still shortens ViewPropertyAnimator, so animating is harmless.
        val animate = animated && (
            android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O ||
                android.animation.ValueAnimator.areAnimatorsEnabled()
            )
        val travel = CHROME_TRAVEL_DP * interfaceDensity
        listOfNotNull(
            topChromeView?.let { it to -travel },
            bottomChromeView?.let { it to travel }
        ).forEach { (bar, hiddenOffset) ->
            bar.animate().cancel()
            bar.importantForAccessibility = if (visible) {
                View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            } else {
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            val alpha = if (visible) 1f else 0f
            val offset = if (visible) 0f else hiddenOffset
            if (visible) bar.visibility = View.VISIBLE
            if (animate) {
                bar.animate()
                    .alpha(alpha)
                    .translationY(offset)
                    .setDuration(CHROME_FADE_MILLIS)
                    // FastOutSlowIn, the Compose JerreaderMotion.chrome() curve.
                    .setInterpolator(android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f))
                    .withEndAction { if (!isChromeVisible) bar.visibility = View.INVISIBLE }
                    .start()
            } else {
                bar.alpha = alpha
                bar.translationY = offset
                if (!visible) bar.visibility = View.INVISIBLE
            }
        }
        paperTurn?.pageSettled()
        val showsRevealZones = layoutMode == ReaderLayoutMode.IMMERSIVE && !visible
        listOfNotNull(revealTopView, revealBottomView).forEach { zone ->
            zone.visibility = if (showsRevealZones) View.VISIBLE else View.GONE
        }
    }

    /** The colour Readium paints behind the page, for the root and the bars. */
    private fun pageColorArgb(): Int = ReaderInterfaceDefaults.pageColorArgb(currentAppearance).toInt()

    /**
     * The system's own icons follow the paper, like the reader's bars: light
     * icons over a dark page. The window theme asks for dark icons once, at
     * start-up, so on the night paper the clock and the battery were dark on
     * black, and the three-button navigation bar kept the system's grey
     * contrast scrim as a band under the reader's bottom bar. That bar already
     * runs under the navigation bar in the page's colour, so the scrim goes.
     */
    private fun updateSystemBarAppearance() {
        val darkPage = ReaderInterfaceDefaults.prefersDarkChrome(currentAppearance)
        val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        bars.isAppearanceLightStatusBars = !darkPage
        bars.isAppearanceLightNavigationBars = !darkPage
        // Before Android 15 the bars are opaque and take a colour of their own;
        // API 24–25 cannot draw dark navigation icons, so a light page gets a
        // dark bar there (as `JerreaderSystemBars` does for the other screens).
        @Suppress("DEPRECATION")
        fun applyLegacyBarColors() {
            window.statusBarColor = pageColorArgb()
            window.navigationBarColor =
                if (Build.VERSION.SDK_INT < 26 && !darkPage) Color.DKGRAY else pageColorArgb()
        }
        applyLegacyBarColors()
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        syncAppearanceSheetBars()
    }

    /** The 阅读与翻译 sheet's window while it is open. */
    private var appearanceSheetWindow: android.view.Window? = null
    private var appearanceAnchor: Pair<String, Locator.Text>? = null
    private var appearanceOffset = -1

    private fun captureAppearanceAnchor(dialog: ComponentDialog) {
        val epub = navigator ?: return
        if (pendingJump() != null || publication?.metadata?.layout == org.readium.r2.shared.publication.Layout.FIXED) return
        val page = visibleEpubWebView() as? android.webkit.WebView ?: return
        val url = page.url ?: return
        val href = epub.currentLocator.value.href.toString().substringBefore('#')
        val path = href.toUri().path?.trimStart('/') ?: return
        if (path.isBlank() || !url.toUri().path.orEmpty().endsWith("/$path")) return
        val bookId = book?.id ?: return
        val script = ReaderLayoutAnchor.script(bookId, href, page === verticalPage())
        page.evaluateJavascript(script) { raw ->
            if (!dialog.isShowing || appearanceSheetWindow !== dialog.window || navigator !== epub ||
                page !== visibleEpubWebView() || page.url != url || pendingJump() != null ||
                epub.currentLocator.value.href.toString().substringBefore('#') != href) return@evaluateJavascript
            val parts = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return@evaluateJavascript
            val text = parts.optString(1).takeIf { it.isNotBlank() } ?: return@evaluateJavascript
            appearanceOffset = parts.optInt(3, -1)
            appearanceAnchor = href to Locator.Text(
                before = parts.optString(0), highlight = text, after = parts.optString(2)
            )
        }
    }

    /**
     * The sheet is its own window. Its top shows the dimmed page, so the status
     * bar icons go by the paper; its bottom is the sheet, drawn in the app's
     * theme, so the navigation icons go by that. The legacy translucent theme
     * the dialog uses does not draw behind the system bars by itself, which
     * left a black strip under the sheet.
     */
    private fun syncAppearanceSheetBars() {
        val sheetWindow = appearanceSheetWindow ?: return
        sheetWindow.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        fun clearLegacyBarColors() {
            sheetWindow.statusBarColor = Color.TRANSPARENT
            sheetWindow.navigationBarColor = Color.TRANSPARENT
        }
        clearLegacyBarColors()
        if (Build.VERSION.SDK_INT >= 29) sheetWindow.isNavigationBarContrastEnforced = false
        val darkPage = ReaderInterfaceDefaults.prefersDarkChrome(currentAppearance)
        val systemDark = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val darkSheet = graph.appSettings.preferences.value.appearanceMode.isDark(systemDark)
        val sheetBars = androidx.core.view.WindowCompat.getInsetsController(sheetWindow, sheetWindow.decorView)
        sheetBars.isAppearanceLightStatusBars = !darkPage
        // API 24–25 always draws light navigation icons, which the transparent
        // bar over a light sheet would hide; those two releases keep a grey bar.
        if (Build.VERSION.SDK_INT < 26 && !darkSheet) {
            @Suppress("DEPRECATION")
            fun keepLegacyNavigationBar() { sheetWindow.navigationBarColor = Color.DKGRAY }
            keepLegacyNavigationBar()
        }
        sheetBars.isAppearanceLightNavigationBars = !darkSheet
    }

    private fun pageComposeColor(): androidx.compose.ui.graphics.Color =
        androidx.compose.ui.graphics.Color(pageColorArgb())

    /**
     * A compact right-edge reminder that quick translation is on (iOS
     * `quickTranslationIndicator`). It only shows while the bars are away and
     * fades out after a few seconds; hiding it never turns the mode off.
     */
    @androidx.compose.runtime.Composable
    private fun QuickTranslationIndicator() {
        val translationPreferences by graph.translationSettings.preferences.collectAsState()
        val shows = translationPreferences.quickTranslationEnabled &&
            isQuickTranslationIndicatorVisible &&
            !isChromeVisible &&
            currentTranslationState == null &&
            currentWordLookupState == null &&
            !isExpandingCrossPage &&
            !isRecognizingPdfPage
        if (!shows) return
        LaunchedEffect(Unit) {
            delay(QUICK_TRANSLATION_INDICATOR_AUTO_EXIT_MILLIS)
            isQuickTranslationIndicatorVisible = false
        }
        val unit = if (translationPreferences.quickTranslationUnit ==
            com.jerreader.shared.translation.QuickTranslationUnit.PARAGRAPH
        ) "点段" else "点句"
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // The page's outer gutter, not over the first line of every page.
            val centreX = (maxWidth - 18.dp).coerceAtLeast(18.dp)
            val centreY = minOf(maxHeight - 72.dp, maxOf(72.dp, maxHeight * 0.30f))
            // iOS: a 44dp paper circle with a 1dp accent ring and e1.
            val palette = jerreaderPalette
            Box(
                modifier = Modifier
                    .offset(x = centreX - 22.dp, y = centreY - 22.dp)
                    .size(44.dp)
                    .jerreaderElevation(JerreaderElevation.CARD, CircleShape)
                    .clip(CircleShape)
                    .background(palette.paper, CircleShape)
                    .border(1.dp, palette.accent.copy(alpha = 0.28f), CircleShape)
                    .semantics { contentDescription = "${unit}翻译已开启" }
                    .clickable(role = Role.Button, onClickLabel = "显示阅读控制") { showReaderControls() },
                contentAlignment = Alignment.Center
            ) {
                JerreaderGlyph(
                    icon = JerreaderIcon.TRANSLATION_BUBBLE_FILLED,
                    tint = palette.accent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }

    /**
     * The chapter under the slider thumb, resolved without navigating so the
     * book does not jump around until the finger lifts (iOS
     * `outlineItem(atProgression:)`).
     */
    private fun chapterTitleAtProgress(progress: Double): String {
        if (positions.isEmpty()) return visibleChapterTitle
        val index = ((positions.size - 1) * progress.coerceIn(0.0, 1.0)).toInt()
            .coerceIn(0, positions.lastIndex)
        val target = positions[index]
        if (pdfPublicationOpen) {
            val page = target.locations.position ?: (index + 1)
            val entry = tableOfContentsLinks.values
                .mapNotNull { link -> pdfOutlinePage(link)?.let { it to link } }
                .filter { (start, _) -> start <= page }
                .maxByOrNull { (start, _) -> start }
            return entry?.second?.title?.takeIf(String::isNotBlank) ?: currentChapterTitle(target)
        }
        val resource = readingOrder.indexOfFirst { it.url().toString() == target.href.toString() }
        // A chapter split into several files keeps the title of the file the
        // outline points at.
        for (candidate in resource downTo 0) {
            val href = readingOrder[candidate].url().toString()
            val title = tableOfContentsLinks.values.firstOrNull { link ->
                link.url().toString().substringBefore('#') == href
            }?.title
            if (!title.isNullOrBlank()) return title
        }
        return currentChapterTitle(target)
    }

    private fun pdfOutlinePage(link: Link): Int? =
        link.url().toString().substringAfter('#', "")
            .split('&')
            .firstOrNull { it.startsWith("page=") }
            ?.removePrefix("page=")
            ?.toIntOrNull()

    private fun readerComposeView(
        content: @androidx.compose.runtime.Composable () -> Unit
    ): ComposeView = ComposeView(this).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent { ReaderPageTheme(content) }
    }

    private suspend fun openPublication(file: File, libraryBook: LibraryBook?) {
        val asset = graph.readium.assetRetriever.retrieve(file).getOrElse { error ->
            showError("无法读取该出版物文件。")
            return
        }
        // Readium 3.4 invokes the per-open callback twice on the same builder.
        var installed = false
        val openedPublication = graph.readium.publicationOpener.open(
            asset,
            allowUserInteraction = false,
            onCreatePublication = {
                if (!installed && manifest.conformsTo(Publication.Profile.EPUB)) {
                    val guarded = ReaderResourceContainer(container)
                    container = if (manifest.metadata.layout == org.readium.r2.shared.publication.Layout.FIXED) {
                        guarded
                    } else {
                        org.readium.r2.shared.util.resource.TransformingContainer(guarded, writingModeInjection::transform)
                    }
                    installed = true
                }
            }
        ).getOrElse { error ->
            showError("无法打开该出版物，请确认文件未损坏。" + RESTORE_BOOK_HINT)
            return
        }

        if (isDestroyed || isFinishing || !kotlin.coroutines.coroutineContext.isActive) {
            openedPublication.close()
            return
        }
        if (openedPublication.isRestricted) {
            openedPublication.close()
            showError("当前出版物受保护，Jerreader 不会尝试绕过 DRM。")
            return
        }

        publication = openedPublication
        if (book != null) session.recorder.startClock()
        readingOrder = openedPublication.readingOrder
        // Readium indexes can touch chapter resources; keep this work off the UI thread.
        positions = withContext(Dispatchers.IO) { openedPublication.positions() }
        // Read before forcing a direction (mode is still null), so the
        // book's own stylesheets decide; see ReaderPublicationLayoutDetector.
        if (openedPublication.conformsTo(Publication.Profile.EPUB)) {
            publicationLayout = withContext(Dispatchers.IO) {
                runCatching { ReaderPublicationLayoutDetector.detect(openedPublication) }
                    .getOrDefault(ReaderPublicationLayout.HORIZONTAL_LTR)
            }
            detectedForHome = libraryBook?.let { it.id to publicationLayout.name }
        }

        val stored = decodeStoredReaderPreferences(
            json = libraryBook?.preferencesJson,
            fallback = graph.appSettings.preferences.value.defaultReaderAppearance
        )
        basePreferences = stored.epub
        currentAppearance = stored.appearance
        // Before the navigator exists, so its first pages are served in this direction.
        writingModeInjection.mode = writingModeFor(currentAppearance.orientation)
        publicationWritingModeIsVertical = resolvedVerticalText()
        rootView?.setBackgroundColor(pageColorArgb())
        updateSystemBarAppearance()

        noteStaleLocator()
        when {
            openedPublication.conformsTo(Publication.Profile.EPUB) -> {
                val outline = withContext(Dispatchers.IO) {
                    EpubOutline.resolve(file, openedPublication.tableOfContents, readingOrder)
                }
                buildTableOfContents(outline)
                val initialLocator = (intent.getStringExtra(EXTRA_INITIAL_LOCATOR) ?: libraryBook?.locatorJson)?.let(::parseLocator)
                val tapGate = ReaderWindowTapGate(
                    isWindowOpen = ::isReaderWindowOpen,
                    outsideTap = { graph.translationSettings.preferences.value.windowOutsideTap },
                    barsVisible = { isChromeVisible },
                    mode = { graph.translationSettings.preferences.value.readerEdgeMode },
                    isScrollMode = { currentAppearance.scroll },
                    scrollPageTurnsDisabled = { currentAppearance.scroll },
                    isRightToLeft = {
                        navigator?.settings?.value?.readingProgression ==
                            org.readium.r2.navigator.preferences.ReadingProgression.RTL
                    },
                    isVertical = { publicationWritingModeIsVertical },
                    closeWindow = ::closeReaderWindow,
                    pageBackward = ::goToPreviousPage,
                    pageForward = ::goToNextPage
                )
                readerTapGate = tapGate
                val wordController = ReaderWordInteractionController(
                    scope = lifecycleScope,
                    // 2.10.0: the word window asks the offline dictionaries only; 详细 opens the full lookup.
                    lookupService = graph.localLexicalLookupService,
                    languageHint = { currentBookLanguage() },
                    onStateChanged = ::showWordLookup,
                    onSelectionInvalidated = ::clearTransientCardPresentation,
                    shortTapEnabled = {
                        !graph.translationSettings.preferences.value.quickTranslationEnabled
                    },
                    onBlankTap = ::handleContentTap,
                    onWordAnchor = ::updateWordAnchor,
                    tapGate = tapGate,
                    onWordTapStarted = { tapTranslationController?.forgetVisibleTranslation() },
                    isJapaneseHeadword = graph.tapWords::isJapaneseHeadword
                )
                wordInteractionController = wordController
                val tapController = ReaderTapTranslationController(
                    scope = lifecycleScope,
                    translationService = graph.translationService,
                    settings = graph.translationSettings,
                    bookLanguageHint = { currentBookLanguage() },
                    onStateChanged = ::showTranslation,
                    onLookupRequested = { wordController.lookupSelectionFromMenu() },
                    onShortTapWordRequested = {
                        currentTranslationState = null
                        currentTranslationLocatorJson = null
                        setFloatingLayerVisible(false)
                        wordController.lookupSelectionFromMenu()
                    },
                    onAnnotateRequested = ::requestAnnotationForSelection,
                    onHapticFeedback = ::performTranslationHaptic,
                    onHighlightChanged = ::updateSelectionAnchor,
                    onTranslationStarted = wordController::invalidateForNewLookup,
                    onSelectionInvalidated = ::clearTransientCardPresentation,
                    appearance = { currentAppearance },
                    onBlankTap = ::handleContentTap,
                    tapGate = tapGate,
                    longPressPoint = { longPressAim.lastDownPoint },
                    readingOrigin = ::currentReadingOrigin,
                    reducesMotion = ::systemReducesMotion
                )
                tapTranslationController = tapController
                val navigatorFactory = EpubNavigatorFactory(openedPublication)
                val factory = navigatorFactory.createFragmentFactory(
                    initialLocator = initialLocator,
                    initialPreferences = basePreferences,
                    listener = epubLinks,
                    paginationListener = epubPageLoads,
                    configuration = epubConfiguration(navigatorFactory, tapController, basePreferences)
                )
                val resumeProgression = initialLocator?.locations?.progression?.takeIf {
                    !intent.hasExtra(EXTRA_INITIAL_LOCATOR) && publicationWritingModeIsVertical && !currentAppearance.scroll
                }
                attachEpubNavigator(factory, resumeProgression = resumeProgression)
            }

            openedPublication.conformsTo(Publication.Profile.PDF) -> {
                buildTableOfContents(openedPublication.tableOfContents)
                // Must be set before any stored locator is parsed: PDF
                // locators from Jerreader 1.4.1 and earlier are one page ahead.
                pdfPublicationOpen = true
                updateRevealZoneHeights()
                val initialLocator = (intent.getStringExtra(EXTRA_INITIAL_LOCATOR) ?: libraryBook?.locatorJson)?.let(::parseLocator)
                val factory = PdfNavigatorFactory(
                    openedPublication,
                    pdfiumEngineProvider()
                ).createFragmentFactory(initialLocator = initialLocator)
                attachPdfNavigator(factory, file)
            }

            else -> {
                openedPublication.close()
                publication = null
                showError("当前出版物不支持阅读。")
            }
        }
    }

    /**
     * Readium pads each paginated page by `readium_navigator_epub_vertical_padding`
     * and, by default, by the display cutout as well. The first is overridden
     * to 0dp: the gap is 上下边距 now and is drawn as the container's padding
     * (`updateReaderContentPadding`). The container's padding already keeps
     * clear of the cutout too, so Readium adding it again only widened the
     * blank margins.
     *
     * While a book scrolls, Readium reads any sideways finger movement past
     * the touch slop as a page turn; a scrolling chapter is a single page
     * wide, so the turn lands in the neighbouring chapter. A scroll flick that
     * drifted a few millimetres sideways was enough to lose one's place
     * (GitHub issue #2). iOS has always opened its navigator with
     * `disablePageTurnsWhileScrolling`; this sets the same switch.
     *
     * Vertical text is left alone. Readium forces it into scroll mode, the
     * page then scrolls sideways, and swiping past its edge is the only
     * gesture that reaches the next chapter. That turn is only taken at the
     * edge, so it is not the accidental one described above.
     */
    private fun epubConfiguration(
        navigatorFactory: EpubNavigatorFactory,
        tapController: ReaderTapTranslationController,
        preferences: EpubPreferences
    ): EpubNavigatorFragment.Configuration {
        // What Readium itself will resolve for these preferences and this
        // book's metadata. It only changes with 排版方向, which rebuilds the
        // navigator (`recreateNavigatorForOrientation`) and comes back here.
        val laysOutVerticalText = navigatorFactory
            .createPreferencesEditor(preferences)
            .verticalText
            .effectiveValue
        scrollPageTurnsDisabled = !laysOutVerticalText
        // Decided before the page exists, so it is laid out once at its final
        // height instead of being paginated and then resized.
        setEpubPageInsetApplies(
            scroll = navigatorFactory.createPreferencesEditor(preferences).scroll.effectiveValue,
            verticalText = laysOutVerticalText
        )
        return EpubNavigatorFragment.Configuration(
            selectionActionModeCallback = tapController.selectionActionModeCallback,
            shouldApplyInsetsPadding = false
        ).apply { disablePageTurnsWhileScrolling = scrollPageTurnsDisabled }
    }

    /**
     * True while the EPUB scrolls with Readium's page turns switched off (see
     * [epubConfiguration]). `goForward()` and `goBackward()` do nothing at all
     * then, so whatever still turns a page has to say what it means instead.
     */
    internal fun scrollModeBlocksPageTurns(): Boolean {
        val epubNavigator = navigator ?: return false
        return scrollPageTurnsDisabled && epubNavigator.settings.value.scroll
    }

    /**
     * 上下边距 belongs to a page with a top and a bottom: a paginated one, or
     * vertical text, whose columns run the height of the screen. Horizontal
     * text that scrolls keeps running under the edge.
     */
    private fun setEpubPageInsetApplies(scroll: Boolean, verticalText: Boolean) {
        val applies = !scroll || verticalText
        if (epubPageInsetApplies == applies) return
        epubPageInsetApplies = applies
        updateReaderContentPadding()
    }

    // Loading is a sibling of the navigator. Showing it cannot resize the
    // viewport. Do not start a wait for overlays, in-resource turns or theme changes.
    private val chapterPaper by lazy {
        View(this).apply {
            visibility = View.GONE
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
    private var rotatingPage by mutableStateOf(false)
    private var loadingChapter by mutableStateOf(false)
    private var frameListener: ViewTreeObserver.OnPreDrawListener? = null
    private enum class ChapterFrame { PAINTED, REPLACED, TIMED_OUT }
    private var chapterFrame: kotlinx.coroutines.CompletableDeferred<ChapterFrame>? = null
    private val frameDeadline = Runnable { finishFrameWait(ChapterFrame.TIMED_OUT) }

    private fun finishFrameWait(result: ChapterFrame = ChapterFrame.REPLACED) {
        val listener = frameListener ?: return
        frameListener = null
        readerContainerView?.apply {
            removeCallbacks(frameDeadline)
            viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
        }
        findViewById<View>(R.id.reader_loading)?.visibility = View.GONE
        latestLocator?.let(::trackDeskPosition)
        chapterPaper.visibility = View.GONE
        val completion = chapterFrame
        chapterFrame = null
        completion?.complete(result)
    }

    /** Only the central WebView for the requested resource may end the wait.
     * A neighbouring preload or the previous page's callback must not hide
     * the progress card or start the search highlight timer. */
    private fun waitForEpubFrame(
        resource: String? = null,
        locator: Locator? = null,
        outlineFragment: String? = null,
        seekProgression: Double? = null,
        rotating: Boolean = false,
        restoringLayout: Boolean = false,
        turn: SpineTurn? = null
    ) {
        lateSearch?.cancel()
        finishFrameWait()
        val loading = findViewById<View>(R.id.reader_loading) ?: return
        val container = readerContainerView ?: return
        rotatingPage = rotating
        loadingChapter = resource != null
        val target = resource?.let { it.toUri().path?.trimStart('/') }
        val quote = locator?.text?.takeIf { !it.highlight.isNullOrBlank() }
        if (resource != null) {
            chapterFrame = kotlinx.coroutines.CompletableDeferred()
        }
        // The first frame after go() can already contain an empty WebView.
        // Start the indicator in that same frame, not after a timer.
        loading.visibility = View.VISIBLE
        if (quote != null || rotating) {
            chapterPaper.setBackgroundColor(pageColorArgb())
            chapterPaper.visibility = View.VISIBLE
        }
        var pending: android.webkit.WebView? = null
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val page = visibleEpubWebView() as? android.webkit.WebView ?: return true
                val url = page.url
                if (page === pending || url.isNullOrEmpty() || url == "about:blank" || page.progress < 100) return true
                if (!target.isNullOrBlank()) {
                    val path = url.toUri().path.orEmpty()
                    if (path != target && !path.endsWith("/$target")) return true
                }
                pending = page
                val owner = this
                page.postVisualStateCallback(0L, object : android.webkit.WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (frameListener !== owner || pending !== page) return
                        fun current() = page.isAttachedToWindow && page === visibleEpubWebView() && page.url == url
                        if (!current()) {
                            pending = null
                            return
                        }
                        val pages = pageContainer
                        fun settled() {
                            if (frameListener === owner && current()) {
                                page.postVisualStateCallback(1L, object : android.webkit.WebView.VisualStateCallback() {
                                    override fun onComplete(requestId: Long) {
                                        if (frameListener === owner && current()) finishFrameWait(ChapterFrame.PAINTED)
                                    }
                                })
                            }
                        }
                        if (turn != null) {
                            // Repeated hrefs are ambiguous and locator updates can lag.
                            // Only a sequential turn carries an exact spine position.
                            page.evaluateJavascript(VerticalPageContainer.hiddenNavigationOnly) { hidden ->
                                if (frameListener !== owner || !current()) return@evaluateJavascript
                                if (hidden == "true" && turnAcrossSpine(turn.targetIndex, turn.step, turn.landOnLast)) {
                                    return@evaluateJavascript
                                }
                                // A round trip can finish before Readium publishes
                                // the intermediate locators. Place the visible edge
                                // even if the start and end locator are identical.
                                if (pages != null && page === verticalPage()) {
                                    previousChapterEnd = null
                                    pages.revealProgress(if (turn.landOnLast) 1.0 else 0.0, ::settled)
                                } else finishFrameWait(ChapterFrame.PAINTED)
                            }
                        } else if (rotating && pages != null && page === verticalPage()) {
                            pages.alignNow(::settled)
                        } else if (restoringLayout && quote != null && !publicationWritingModeIsVertical) {
                            val script = VerticalPageContainer.horizontalQuote(
                                quote.before.orEmpty(), quote.highlight.orEmpty(), quote.after.orEmpty(), currentAppearance.scroll
                            )
                            page.evaluateJavascript(script) { settled() }
                        } else if (pages == null || page !== verticalPage()) finishFrameWait(ChapterFrame.PAINTED)
                        else if (outlineFragment != null) pages.revealFragment(outlineFragment, ::settled)
                        else if (seekProgression != null) pages.revealProgress(seekProgression, ::settled)
                        else if (quote != null) pages.revealQuote(
                            quote.before.orEmpty(), quote.highlight.orEmpty(), quote.after.orEmpty(), ::settled
                        )
                        else finishFrameWait(ChapterFrame.PAINTED)
                    }
                })
                return true
            }
        }
        frameListener = listener
        container.viewTreeObserver.addOnPreDrawListener(listener)
        container.postDelayed(frameDeadline, if (resource == null) READER_OPEN_TIMEOUT_MILLIS else 8_000L)
        container.postInvalidateOnAnimation()
    }

    private fun attachEpubNavigator(
        factory: FragmentFactory,
        resumeQuote: Locator? = null,
        resumeProgression: Double? = null
    ) {
        attachNavigator(factory, EpubNavigatorFragment::class.java)
        val epubNavigator = supportFragmentManager.findFragmentByTag(NAVIGATOR_TAG)
            as? EpubNavigatorFragment
            ?: return
        navigator = epubNavigator
        waitForEpubFrame(
            resumeQuote?.href?.toString()?.substringBefore('#'), resumeQuote,
            seekProgression = resumeProgression, restoringLayout = resumeQuote != null
        )
        // 翻页方式 can change while the book is open; follow what Readium resolved.
        navigatorSettingsJob?.cancel()
        navigatorSettingsJob = lifecycleScope.launch {
            epubNavigator.settings.collectLatest { settings ->
                rulerReadsRightToLeft =
                    settings.readingProgression == org.readium.r2.navigator.preferences.ReadingProgression.RTL
                setEpubPageInsetApplies(scroll = settings.scroll, verticalText = settings.verticalText)
            }
        }
        // Quick translation owns the tap while enabled. When it is disabled,
        // the same native tap path becomes direct word lookup instead of being
        // silently dropped; the two listeners never consume the same tap.
        wordInteractionController?.attach(epubNavigator, registerShortTap = true)
        tapTranslationController?.attach(epubNavigator)
        epubNavigator.addDecorationListener(
            ANNOTATION_DECORATION_GROUP,
            annotationDecorationListener
        )
        applyAnnotationDecorations()
        observeLocator { epubNavigator.currentLocator.collectLatest(it) }
    }

    /**
     * iOS PDFKit look (R6 乙, A2 丁): a grey desk with the white page as a card on it. The desk is
     * iOS's PDF background for the paper (`pdfBackgroundHex`: light F1F4F7, sepia E9E1D2, cool grey
     * DCE5EC, dark 111820, or the custom colour); the Pdfium view draws a white page edge to edge
     * on a white ground, and its own background shows between and around the pages (12 dp apart,
     * [pdfiumEngineProvider]). The container behind it takes the desk colour and leaves 4 dp at each
     * side so the page stands in from the screen's edge. Pages stay square-cornered as on iOS; the
     * soft shadow PDFKit draws is not done (Pdfium's view paints the pages itself, with no hook for
     * one). The view keeps measuring its own pages, so the tap mapping (from its size) is unchanged.
     */
    private fun stylePdfAsPageCard(fragment: PdfNavigatorFragment<*, *>) {
        val desk = pdfDeskColorArgb(currentAppearance)
        val inset = (4 * interfaceDensity).roundToInt()
        readerContainerView?.let { container ->
            container.setBackgroundColor(desk)
            container.updatePadding(left = inset, right = inset)
        }
        fragment.publicationView.setBackgroundColor(desk)
    }

    /** iOS `ReaderThemeChoice.pdfBackgroundHex`, or the custom page colour when one is set. */
    private fun pdfDeskColorArgb(appearance: ReaderAppearance): Int {
        val custom = appearance.customBackgroundHex.trim().removePrefix("#")
        if (custom.length == 6 && custom.all { it in "0123456789abcdefABCDEF" }) {
            return 0xFF000000.toInt() or custom.toInt(16)
        }
        return when (appearance.theme) {
            ReaderThemeOption.LIGHT -> 0xFFF1F4F7.toInt()
            ReaderThemeOption.SEPIA -> 0xFFE9E1D2.toInt()
            ReaderThemeOption.COOL_GRAY -> 0xFFDCE5EC.toInt()
            ReaderThemeOption.DARK -> 0xFF111820.toInt()
        }
    }

    private fun attachPdfNavigator(factory: FragmentFactory, file: File) {
        attachNavigator(factory, PdfNavigatorFragment::class.java)
        val fragment = supportFragmentManager.findFragmentByTag(NAVIGATOR_TAG)
            as? PdfNavigatorFragment<*, *>
            ?: return
        pdfNavigator = fragment
        stylePdfAsPageCard(fragment)
        // 2.10.0: the PDF's taps go through the same arbitration as the book's (its edges are the
        // same 84 dp or 22%); a PDF scrolls through its pages, but its edges always turned them.
        val pdfTapGate = ReaderWindowTapGate(
            isWindowOpen = ::isReaderWindowOpen,
            outsideTap = { graph.translationSettings.preferences.value.windowOutsideTap },
            barsVisible = { isChromeVisible },
            mode = { graph.translationSettings.preferences.value.readerEdgeMode },
            isScrollMode = { false },
            scrollPageTurnsDisabled = { false },
            isRightToLeft = { false },
            isVertical = { false },
            closeWindow = ::closeReaderWindow,
            pageBackward = ::goToPreviousPage,
            pageForward = ::goToNextPage,
            surface = com.jerreader.shared.library.ReaderTapArbitration.Surface.PDF
        )
        readerTapGate = pdfTapGate
        // 2.10.0 R1-窗口-5: a PDF word tap opens the book's word window; this controller is the book's
        // lookup (dictionary, states, retry) without a navigator, the PDF controller finds the word.
        val pdfWordController = ReaderWordInteractionController(
            scope = lifecycleScope,
            lookupService = graph.localLexicalLookupService,
            languageHint = { currentBookLanguage() },
            onStateChanged = ::showWordLookup,
            onSelectionInvalidated = ::clearTransientCardPresentation
        )
        wordInteractionController = pdfWordController
        val controller = PdfTapTranslationController(
            file = file,
            scope = lifecycleScope,
            translationService = graph.translationService,
            settings = graph.translationSettings,
            languageHint = { currentBookLanguage() },
            currentPageIndex = {
                (fragment.currentLocator.value.locations.position ?: 1) - 1
            },
            paperModeEnabled = { currentAppearance.pdfPaperModeEnabled },
            onStateChanged = ::showTranslation,
            onHapticFeedback = ::performTranslationHaptic,
            onHighlightChanged = ::updateSelectionHighlight,
            onSentenceTapped = { tap, lines, page, characters ->
                pdfTapEffect = PdfTapEffect(lines, tap, page, characters)
            },
            onSelectionInvalidated = ::clearTransientCardPresentation,
            onBlankTap = ::handleContentTap,
            tapGate = pdfTapGate,
            readingOrigin = ::currentReadingOrigin,
            tapWords = graph.tapWords,
            onWordTap = { word, sentence, language -> pdfWordController.lookupResolved(word, sentence, language) != null },
            onRecognizing = { isRecognizingPdfPage = it },
            openAnnotationAt = { x, y ->
                // Use exactly the regions drawn by the overlay, in publicationView pixels.
                val mark = pdfAnnotationRects.lastOrNull { it.bounds.contains(x, y) }
                mark != null && openSavedAnnotation(mark.id)
            },
            onReaderError = { readerAlertMessage = it }
        )
        pdfTranslationController = controller
        controller.attach(fragment)
        installPdfGeometryListeners(fragment.publicationView)
        latestLocator?.let(::refreshPdfAnnotationRects)
        observeLocator { fragment.currentLocator.collectLatest(it) }
    }

    /**
     * Keeps the PDF selection and saved highlights on their text while the
     * page is dragged, flung or pinched.
     *
     * AndroidPdfViewer pans and zooms by drawing at new offsets, not by
     * scrolling a view, and it keeps every touch to itself: a touch listener
     * on Readium's container (what 2.0.1 used, and 1.3.5 before it for the
     * highlights) never hears a drag, and the scroll listener never fires. So
     * every frame the window draws is checked against the PDF's offsets and
     * zoom, and the paint is mapped again when they changed: at most once a
     * frame, and not at all while nothing moves.
     */
    private fun installPdfGeometryListeners(view: View) {
        removePdfGeometryListeners()
        val scrollListener = ViewTreeObserver.OnScrollChangedListener {
            latestLocator?.let(::refreshPdfAnnotationRects)
            refreshPdfSelectionRect()
        }
        val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            latestLocator?.let(::refreshPdfAnnotationRects)
            refreshPdfSelectionRect()
        }
        val drawListener = ViewTreeObserver.OnDrawListener {
            if (pdfGeometryRefreshPosted) return@OnDrawListener
            val signature = pdfTranslationController?.viewportSignature() ?: return@OnDrawListener
            if (signature == pdfViewportSignature) return@OnDrawListener
            // Nothing may change while the window is drawing.
            pdfGeometryRefreshPosted = view.post {
                pdfGeometryRefreshPosted = false
                pdfViewportSignature = pdfTranslationController?.viewportSignature()
                latestLocator?.let(::refreshPdfAnnotationRects)
                refreshPdfSelectionRect()
            }
        }
        view.viewTreeObserver.addOnScrollChangedListener(scrollListener)
        view.addOnLayoutChangeListener(layoutListener)
        view.viewTreeObserver.addOnDrawListener(drawListener)
        pdfGeometryView = view
        pdfGeometryScrollListener = scrollListener
        pdfGeometryLayoutListener = layoutListener
        pdfGeometryDrawListener = drawListener
    }

    private fun removePdfGeometryListeners() {
        val view = pdfGeometryView ?: return
        pdfGeometryScrollListener?.let { listener ->
            if (view.viewTreeObserver.isAlive) {
                view.viewTreeObserver.removeOnScrollChangedListener(listener)
            }
        }
        pdfGeometryLayoutListener?.let(view::removeOnLayoutChangeListener)
        pdfGeometryDrawListener?.let { listener ->
            if (view.viewTreeObserver.isAlive) {
                view.viewTreeObserver.removeOnDrawListener(listener)
            }
        }
        pdfGeometryView = null
        pdfGeometryScrollListener = null
        pdfGeometryLayoutListener = null
        pdfGeometryDrawListener = null
        pdfViewportSignature = null
        pdfGeometryRefreshPosted = false
    }

    // In a vertical resource Readium reports the containing publication
    // position, not always the cut actually on screen. Preserve the fractional
    // offset of the aligned column using the same units as revealProgress.
    private fun recordVerticalCut(web: android.webkit.WebView, fraction: Double) {
        val current = latestLocator ?: return
        if (paperTurn?.undecided == true) return
        if (web !== verticalPage() || pendingJump() != null || isFinishing || isDestroyed) return
        val href = current.href.toString().substringBefore('#')
        val path = href.toUri().path?.trimStart('/') ?: return
        if (path.isBlank() || !(web.url ?: return).toUri().path.orEmpty().endsWith("/$path")) return
        val loc = current.locations
        if (loc.progression == fraction) return
        val start = positions.firstOrNull { it.href == current.href }?.locations?.totalProgression
        val end = chapterEndProgression(currentChapterIndex)
        val total = if (start != null && end != null && end > start)
            start + (end - start) * fraction else loc.totalProgression
        val aligned = current.copy(locations = loc.copy(progression = fraction, totalProgression = total))
        val json = aligned.toJSON().toString()
        latestLocator = aligned
        latestLocatorJson = json
        trackDeskPosition(aligned)
        currentProgress = total ?: currentProgress
        session.recorder.recordPosition(json, currentProgress)
        rulerState.arrived("${aligned.href}|$fraction|${aligned.locations.position}")
    }

    private fun observeLocator(collect: suspend (suspend (Locator) -> Unit) -> Unit) {
        locatorObservationJob?.cancel()
        locatorObservationJob = lifecycleScope.launch {
            collect { emitted ->
                // Every persisted PDF locator derives from this one; the marker
                // tells later reads it already uses Readium 3.4 page positions.
                if (pageContainer?.dragging == true) return@collect
                paperTurn?.awaitDecision()
                val locator = if (pdfPublicationOpen) PdfLocatorFormat.mark(emitted) else emitted
                val jump = pendingJump()
                jump?.let { target ->
                    if (locator.href.toString().substringBefore('#') != target.href.toString().substringBefore('#')) return@collect
                    val fragments = target.locations.fragments
                    if (fragments.isNotEmpty() && locator.locations.fragments.isNotEmpty() &&
                        fragments.none { it in locator.locations.fragments }) return@collect
                    pendingChapterTarget = null
                }
                readerTapGate?.noteScrollOrPageEnded()
                resetTransientReaderState()
                val locatorJson = locator.toJSON().toString()
                latestLocator = locator
                latestLocatorJson = locatorJson
                trackDeskPosition(locator)
                currentProgress = PdfLocatorFormat.readingProgress(
                    reported = ReaderRulerProgress.reported(locator.locations, singleRulerPosition) ?: currentProgress,
                    position = locator.locations.position,
                    pageCount = if (pdfPublicationOpen) positions.size else 0
                )
                val previousChapterIndex = currentChapterIndex
                currentChapterIndex = readingOrder.indexOfFirst {
                    it.url().toString().substringBefore('#') == locator.href.toString().substringBefore('#')
                }
                if (currentChapterIndex != previousChapterIndex) {
                    val fromEnd = previousChapterEnd == locator.href.toString().substringBefore('#')
                    previousChapterEnd = null
                    pageContainer?.changedResource(fromEnd, confirmingJump = jump != null)
                    tapTranslationController?.ensureNativeSelectionBridge()
                    longPressAim.attach(navigator?.publicationView)
                }
                // Readium can finish a restored scroll after onPageLoaded.
                // Recheck the settled offset, including on a same-spine jump.
                if (verticalPage() != null) pageContainer?.alignSoon()
                rulerState.arrived(
                    "${locator.href}|${locator.locations.progression}|${locator.locations.position}"
                )
                paperTurn?.pageSettled()
                currentChapterName = currentChapterTitle(locator)
                // A repaired EPUB outline can name a chapter even if the raw locator
                // merely repeats the book title. Resolve the same row as navigation.
                visibleChapterTitle = if (pdfPublicationOpen) currentChapterName else {
                    val activeTitle = outlineId()?.let { tableOfContentsLinks[it]?.title }
                    EpubOutline.displayTitle(activeTitle, currentChapterName)
                }
                if (currentChapterIndex != previousChapterIndex) applyWritingModeOverride()
                refreshBookmarkState()
                refreshPdfAnnotationRects(locator)
                session.recorder.recordPosition(locatorJson, currentProgress)
                refreshChapterEstimate()
            }
        }
    }

    /**
     * 本章还剩约 N 分钟 (2.1.0 §9, EPUB only): the book's reading time with
     * this session's, where the reader is in the whole book, and where this
     * chapter ends. That end is kept per book for the 继续阅读 card.
     */
    private fun refreshChapterEstimate() {
        val currentBook = book
        val locator = latestLocator
        if (currentBook == null || locator == null || pdfPublicationOpen) {
            chapterEstimate = null
            return
        }
        val chapterEnd = chapterEndProgression(currentChapterIndex)
        // Before the positions arrive the end is unknown; the library card
        // keeps the last one it had.
        if (chapterEnd != null) graph.appSettings.updateChapterEnd(currentBook.id, chapterEnd)
        chapterEstimate = ChapterTimeEstimatePolicy.text(
            readingSeconds = currentBook.totalReadingSeconds + session.recorder.sessionSeconds(),
            progression = currentProgress,
            chapterEnd = chapterEnd
        )
    }

    /**
     * The first page of the next resource in reading order, as a whole-book
     * progression; 1.0 after the last one; null when it cannot be known.
     */
    private fun chapterEndProgression(index: Int): Double? {
        if (index < 0 || index > readingOrder.lastIndex) return null
        chapterEndCache?.takeIf { it.first == index }?.let { return it.second }
        val end = if (index == readingOrder.lastIndex) {
            1.0
        } else {
            val next = readingOrder[index + 1].url().toString()
            positions.firstOrNull { it.href.toString() == next }?.locations?.totalProgression
        }
        // Positions arrive after the first page; an unknown end is asked again.
        if (end != null) chapterEndCache = index to end
        return end
    }

    private fun attachNavigator(
        factory: FragmentFactory,
        fragmentClass: Class<out androidx.fragment.app.Fragment>
    ) {
        if (fragmentClass != EpubNavigatorFragment::class.java) {
            findViewById<View>(R.id.reader_loading)?.visibility = View.GONE
        }
        supportFragmentManager.fragmentFactory = factory
        supportFragmentManager.commitNow {
            replace(R.id.reader_container, fragmentClass, Bundle(), NAVIGATOR_TAG)
        }
    }

    private fun buildTableOfContents(links: List<Link>) {
        val chapters = mutableListOf<ReaderChapter>()
        tableOfContentsLinks.clear()

        fun append(items: List<Link>, depth: Int) {
            items.forEach { link ->
                val id = "toc-${chapters.size}"
                val group = link.rels.contains(EpubOutline.GROUP)
                chapters += ReaderChapter(
                    id = id,
                    navigable = !group,
                    title = link.title?.trim()?.takeIf(String::isNotEmpty) ?: "未命名章节",
                    depth = depth,
                    // R6 乙: the chapter's start in the book, as iOS's row percentage (the first position of its file).
                    startProgress = link.url().toString().substringBefore('#').let { file ->
                        positions.firstOrNull { it.href.toString() == file }?.locations?.totalProgression
                    }
                )
                if (!group) tableOfContentsLinks[id] = link
                append(link.children, depth + 1)
            }
        }

        append(links, 0)
        tableOfContents = chapters
        tableOfContentsCount = chapters.size
        resolveRulerMarks()
    }

    /** Off the open path: a book whose chapters cannot be placed keeps plain ticks. */
    private fun resolveRulerMarks() {
        val opened = publication ?: return
        val chapters = tableOfContents
        val links = tableOfContentsLinks.toMap()
        val spine = readingOrder
        val places = positions
        rulerHasChapters = chapters.any(ReaderRulerOutline::isReal)
        lifecycleScope.launch {
            rulerMarks = withContext(Dispatchers.IO) {
                runCatching {
                    ReaderRulerOutline.marks(
                        opened, chapters, links, spine, places, opened.conformsTo(Publication.Profile.PDF)
                    )
                }.getOrDefault(emptyList())
            }
        }
    }

    internal fun navigateToChapter(chapterId: String): Boolean {
        val link = tableOfContentsLinks[chapterId] ?: return false
        lastChapterJump = chapterId
        if (navigator == null) return pdfNavigator?.go(link, animated = false) ?: false
        val fragment = link.url().toString().toUri().fragment?.takeIf { it.isNotBlank() }
        return navigateToLocator(publication?.locatorFromLink(link) ?: return false, fragment)
    }

    // A scrolling chapter has no pages, so 上一页 / 下一页 step one chapter
    // there. Readium did exactly that for these buttons before its page turns
    // were switched off for scrolling, and iOS does the same.
    private fun goToPreviousPage() {
        if (paperTurn?.turnPage(forward = false) != true) turnToPreviousPage()
    }

    private fun goToNextPage() {
        if (paperTurn?.turnPage(forward = true) != true) turnToNextPage()
    }

    private fun turnToPreviousPage() {
        if (pageContainer?.step(-1) == true) return
        if (scrollModeBlocksPageTurns()) return goToAdjacentChapter(-1)
        navigator?.goBackward(animated = false) ?: pdfNavigator?.goBackward(animated = false)
    }

    private fun turnToNextPage() {
        if (pageContainer?.step(1) == true) return
        if (scrollModeBlocksPageTurns()) return goToAdjacentChapter(1)
        navigator?.goForward(animated = false) ?: pdfNavigator?.goForward(animated = false)
    }

    /**
     * 上一章／下一章 on a PDF follow its outline (a PDF has one reading-order entry, so the book's
     * way of stepping files would do nothing): the next entry that starts after this page, and
     * for 上一章 the start of this entry first, then the one before it (as iOS). False when the
     * outline has no page entries to step through.
     */
    private fun goToAdjacentPdfChapter(offset: Int): Boolean {
        val entries = tableOfContentsLinks.values
            .mapNotNull { link -> pdfOutlinePage(link)?.let { it to link } }
            .sortedBy { it.first }
        if (entries.size < 2) return false
        val page = latestLocator?.locations?.position ?: return false
        val currentIndex = entries.indexOfLast { it.first <= page }
        val target = when {
            offset > 0 -> entries.firstOrNull { it.first > page }
            currentIndex >= 0 && entries[currentIndex].first < page -> entries[currentIndex]
            else -> entries.getOrNull(currentIndex - 1)
        }
        if (target != null) pdfNavigator?.go(target.second, animated = false)
        return true
    }

    // The displayed document can be several items ahead of Readium's
    // debounced locator after skipping hidden navigation pages. A second
    // command must start from the accepted destination of the first one.
    private fun chapterForTurn(): Int {
        val href = pendingJump()?.href?.toString()?.substringBefore('#') ?: return currentChapterIndex
        return readingOrder.indexOfFirst { it.url().toString().substringBefore('#') == href }
            .takeIf { it >= 0 } ?: currentChapterIndex
    }

    private fun turnAcrossSpine(index: Int, step: Int, landOnLast: Boolean = step < 0): Boolean {
        if (index !in readingOrder.indices || step != -1 && step != 1) return false
        val current = readingOrder[index].url().toString().substringBefore('#')
        var next = index + step
        while (next in readingOrder.indices && readingOrder[next].url().toString().substringBefore('#') == current) {
            next += step
        }
        val link = readingOrder.getOrNull(next) ?: return false
        val target = publication?.locatorFromLink(link) ?: return false
        previousChapterEnd = if (landOnLast) target.href.toString().substringBefore('#') else null
        if (navigateToLocator(target, turn = SpineTurn(next, step, landOnLast))) return true
        previousChapterEnd = null
        return false
    }

    internal fun goToAdjacentChapter(offset: Int) {
        if (pdfPublicationOpen && goToAdjacentPdfChapter(offset)) return
        if (readingOrder.isEmpty()) return
        if (navigator == null) {
            val target = (currentChapterIndex + offset).coerceIn(0, readingOrder.lastIndex)
            if (target != currentChapterIndex) pdfNavigator?.go(readingOrder[target], animated = false)
            return
        }
        // Both chapter buttons land at the beginning, even when the spine
        // includes a hidden landmarks page between two visible resources.
        turnAcrossSpine(chapterForTurn(), offset, landOnLast = false)
    }

    private val singleRulerPosition: Boolean
        get() = !pdfPublicationOpen && readingOrder.size == 1 && positions.size == 1

    private fun goToProgress(progress: Double) {
        val clamped = progress.coerceIn(0.0, 1.0)
        // `currentProgress` is left to the position the book reports. Setting
        // it here told the bar the seek had already landed, so the chapter
        // name flashed back to the old chapter until the page arrived — and
        // while the position table was still being built the percentage
        // changed without the page moving at all.
        if (positions.isEmpty()) return
        val index = ((positions.size - 1) * clamped).toInt().coerceIn(0, positions.lastIndex)
        val indexed = positions[index]
        val target = if (singleRulerPosition) indexed.copy(
            locations = ReaderRulerProgress.withinResource(indexed.locations, clamped)
        ) else indexed
        navigateToLocator(target, seekProgression = target.locations.progression)
    }

    private fun bookmarkKey(locator: Locator): String = buildString {
        append(book?.id.orEmpty())
        append('|')
        append(locator.href)
        append('|')
        append(((locator.locations.progression ?: 0.0) * 10_000).toInt())
    }

    /**
     * The bookmark on this page. An old PDF bookmark's key was built from the
     * shifted progression, so it is also matched by its corrected locator.
     */
    private fun bookmarkAt(locator: Locator): ReadingBookmarkEntity? {
        val key = bookmarkKey(locator)
        return bookmarks.firstOrNull { it.bookmarkKey == key }
            ?: if (!pdfPublicationOpen) null else bookmarks.firstOrNull { record ->
                parseLocator(record.locatorJson)?.let(::bookmarkKey) == key
            }
    }

    private fun refreshBookmarkState() {
        val locator = latestLocator
        bookmarkPage = locator?.let(::deskPosition).orEmpty()
        isCurrentPositionBookmarked = locator != null && bookmarkAt(locator) != null
    }

    private fun toggleBookmark() {
        val locator = latestLocator ?: run {
            readerAlertMessage = "当前位置还没有准备好，请翻一页后再添加书签。"
            return
        }
        val libraryBook = book ?: return
        val key = bookmarkAt(locator)?.bookmarkKey ?: bookmarkKey(locator)
        lifecycleScope.launch {
            runCatching {
                graph.readerRecords.toggleBookmark(
                    key = key,
                    bookId = libraryBook.id,
                    bookTitle = libraryBook.title,
                    locatorJson = locator.toJSON().toString(),
                    chapterTitle = currentChapterTitle(locator),
                    excerpt = locator.text.highlight ?: locator.text.after?.take(60),
                    progress = locator.locations.totalProgression ?: currentProgress
                )
            }.onSuccess { added ->
                if (bookmarkPage == deskPosition(locator)) {
                    isCurrentPositionBookmarked = added
                    val next = kotlin.math.abs(bookmarkEvent) + 1
                    bookmarkEvent = if (added) next else -next
                }
            }.onFailure { readerAlertMessage = "暂时无法更新书签，请稍后重试。" }
        }
    }

    private fun currentChapterTitle(locator: Locator): String =
        locator.title?.takeIf(String::isNotBlank)
            ?: readingOrder.firstOrNull { it.url().toString() == locator.href.toString() }
                ?.title
                ?.takeIf(String::isNotBlank)
            // iOS `chapterTitle = book.title`: with no chapter name the bar says the book's.
            ?: book?.title?.takeIf(String::isNotBlank)
            ?: "阅读位置"

    internal fun applyAppearance(appearance: ReaderAppearance) {
        paperTurn?.forget()
        val previous = currentAppearance
        val previousOrientation = previous.orientation
        previousChapterEnd = null
        pageContainer?.reset()
        epubWebViews().forEach { it.clipBounds = null }
        currentAppearance = appearance
        rootView?.setBackgroundColor(pageColorArgb())
        updateSystemBarAppearance()
        pdfNavigator?.let { stylePdfAsPageCard(it) }
        val updated = appearance.toEpubPreferences(basePreferences)
        basePreferences = updated
        if (previousOrientation == appearance.orientation) navigator?.submitPreferences(updated)
        tapTranslationController?.refreshSelectionAppearance()
        // The sentence marker is painted once, in the colours of that moment.
        // On new paper or with a new selection colour it would keep the old
        // ones, so it leaves together with its card.
        if (currentTranslationState != null &&
            (previous.theme != appearance.theme ||
                previous.customBackgroundHex != appearance.customBackgroundHex ||
                previous.customSelectionColorHex != appearance.customSelectionColorHex)
        ) {
            dismissTranslation()
        }
        applyWritingModeOverride()

        // Readium resolves the EPUB layout when the navigator is created and
        // does not re-lay out an already loaded resource when the writing mode
        // changes, so a vertical Japanese book stayed vertical after choosing
        // 横排. Rebuilding the navigator at the current locator applies it.
        if (previousOrientation != appearance.orientation && publication != null) {
            recreateNavigatorForOrientation(updated)
        } else if (previous.scroll && !appearance.scroll && verticalPage() != null && pendingJump() == null) {
            // A continuous scroll can stop between two page cuts without a
            // locator event. Resolve the actual visible quote on the new page.
            val current = latestLocator
            val href = current?.href?.toString()?.substringBefore('#')
            val anchor = appearanceAnchor?.takeIf { it.first == href }?.second
            if (current != null && anchor != null) waitForEpubFrame(href, current.copy(text = anchor))
            else pageContainer?.alignSoon()
        }

        val bookId = book?.id ?: return
        val serialized = encodeStoredReaderPreferences(appearance, updated)
        val saveFailed = session.saveFailed
        graph.applicationScope.launch {
            try {
                graph.repository.updatePreferences(bookId, serialized)
                saveFailed.value = false
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("JerreaderReader", "Unable to save reader settings", error)
                saveFailed.value = true
            }
        }
    }

    private fun recreateNavigatorForOrientation(preferences: EpubPreferences) {
        val openedPublication = publication ?: return
        val tapController = tapTranslationController ?: return
        val pending = pendingJump()
        val current = pending ?: latestLocator ?: navigator?.currentLocator?.value
        // A jump still in flight has priority over any quote from the outgoing page.
        val anchor = if (pending == null && current != null) {
            appearanceAnchor?.takeIf { it.first == current.href.toString().substringBefore('#') }?.second
        } else null
        if (anchor != null && current != null) {
            book?.let { ReaderLayoutAnchor.remember(it.id, current.href.toString().substringBefore('#'), appearanceOffset) }
        }
        val resumeLocator = if (anchor != null) current?.copy(text = anchor) else current
        navigator?.removeDecorationListener(annotationDecorationListener)
        wordInteractionController?.detach()
        tapController.detach()
        supportFragmentManager.findFragmentByTag(NAVIGATOR_TAG)?.let { existing ->
            supportFragmentManager.commitNow { remove(existing) }
        }
        navigator = null
        val navigatorFactory = EpubNavigatorFactory(openedPublication)
        val factory = navigatorFactory.createFragmentFactory(
            initialLocator = resumeLocator,
            initialPreferences = preferences,
            listener = epubLinks,
            paginationListener = epubPageLoads,
            configuration = epubConfiguration(navigatorFactory, tapController, preferences)
        )
        attachEpubNavigator(factory, resumeLocator?.takeIf { anchor != null || pending != null })
    }

    /**
     * Readium keeps rendering a publication that declares Japanese vertical
     * text vertically even when `verticalText = false` is submitted, so the
     * chosen direction is written into every page as Readium serves it
     * ([writingModeInjection]) and then checked on every live page (SPEC 2.1):
     * each WebView under the navigator, preloaded ones included, reports its
     * body's computed writing mode; a page that differs gets the stylesheet
     * again, up to 20 rounds about 100 ms apart, and is reloaded once if it
     * still differs. A new request while a round runs starts the count over
     * instead of cancelling a check half way, which is how 2.9.0 lost them.
     */
    private fun applyWritingModeOverride() {
        writingModeInjection.mode = writingModeFor(currentAppearance.orientation)
        publicationWritingModeIsVertical = resolvedVerticalText()
        requestWritingModeConvergence(fromPageLoad = false)
    }

    private fun writingModeFor(orientation: ReaderTextOrientation): String? = when (orientation) {
        ReaderTextOrientation.HORIZONTAL -> "horizontal"
        ReaderTextOrientation.VERTICAL -> "vertical"
        ReaderTextOrientation.PUBLICATION -> null
    }

    /** What the pages are laid out as: the forced direction, else the book's own (from its OPF and CSS). */
    private fun resolvedVerticalText(): Boolean = when (currentAppearance.orientation) {
        ReaderTextOrientation.HORIZONTAL -> false
        ReaderTextOrientation.VERTICAL -> true
        ReaderTextOrientation.PUBLICATION -> publicationLayout.verticalText
    }

    private fun requestWritingModeConvergence(fromPageLoad: Boolean) {
        writingModeConvergeRequested = true
        if (fromPageLoad) writingModePageLoadPending = true
        if (writingModeConvergence?.isActive == true) return
        writingModeConvergence = lifecycleScope.launch {
            val reloaded = java.util.Collections.newSetFromMap(java.util.WeakHashMap<android.webkit.WebView, Boolean>())
            while (writingModeConvergeRequested) {
                writingModeConvergeRequested = false
                val mode = writingModeInjection.mode
                var mismatched: List<android.webkit.WebView> = emptyList()
                for (attempt in 0 until WRITING_MODE_CONVERGE_ATTEMPTS) {
                    val pages = epubWebViews()
                    val results = pages.map { it to evaluateOn(it, ReaderWritingModeCss.enforceScript(mode)) }
                    if (writingModePageLoadPending) {
                        writingModePageLoadPending = false
                        results.forEach { (_, value) ->
                            if (value != "loading") {
                                writingModesAtPageLoad += value
                                while (writingModesAtPageLoad.size > 200) writingModesAtPageLoad.removeAt(0)
                            }
                        }
                    }
                    if (mode == null) {
                        // 原书: nothing to force; the page itself corrects the OPF guess.
                        visibleEpubWebView()?.let { visible ->
                            results.firstOrNull { it.first === visible }?.second
                                ?.takeIf { it != "loading" && it.isNotEmpty() }
                                ?.let { publicationWritingModeIsVertical = ReaderWritingModeCss.isVertical(it) }
                        }
                        mismatched = emptyList()
                        break
                    }
                    mismatched = results.filter { (_, value) ->
                        value != "loading" && !ReaderWritingModeCss.matches(mode, value)
                    }.map { it.first }
                    if (mismatched.isEmpty() || writingModeConvergeRequested) break
                    delay(WRITING_MODE_CONVERGE_INTERVAL_MS)
                }
                if (writingModeConvergeRequested) continue
                pageContainer?.alignSoon()
                mismatched.filter { reloaded.add(it) }.forEach { page ->
                    Log.w(WRITING_MODE_LOG_TAG, "writing mode still differs after $WRITING_MODE_CONVERGE_ATTEMPTS rounds; reloading current page")
                    page.reload()
                }
            }
        }
    }

    /** Every WebView Readium has under the navigator: the visible page and the preloaded ones. */
    private fun epubWebViews(): List<android.webkit.WebView> {
        val root = navigator?.publicationView ?: return emptyList()
        val found = mutableListOf<android.webkit.WebView>()
        fun visit(view: View) {
            if (view is android.webkit.WebView) {
                if (!view.url.isNullOrEmpty() && view.url != "about:blank") found += view
                return
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        visit(root)
        return found
    }

    private suspend fun evaluateOn(page: android.webkit.WebView, script: String): String =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            try {
                page.evaluateJavascript(script) { raw ->
                    if (continuation.isActive) {
                        continuation.resumeWith(Result.success(raw?.trim()?.trim('"').orEmpty()))
                    }
                }
            } catch (error: Throwable) {
                if (continuation.isActive) continuation.resumeWith(Result.success("loading"))
            }
        }

    private fun outlineId(): String? {
        val locator = latestLocator ?: return null
        if (pdfPublicationOpen) {
            val page = locator.locations.position ?: return null
            return tableOfContentsLinks.entries.filter { (pdfOutlinePage(it.value) ?: Int.MAX_VALUE) <= page }
                .maxByOrNull { pdfOutlinePage(it.value) ?: 0 }?.key
        }
        val resource = locator.href.toString().substringBefore('#')
        val matching = tableOfContentsLinks.filterValues { it.url().toString().substringBefore('#') == resource }
        if (matching.isNotEmpty()) {
            val fragments = locator.locations.fragments
            return matching.entries.firstOrNull {
                val fragment = it.value.url().toString().substringAfter('#', "")
                fragment.isNotEmpty() && fragment in fragments
            }?.key ?: lastChapterJump?.takeIf(matching::containsKey) ?: matching.keys.first()
        }
        return tableOfContents.lastOrNull { it.navigable && (it.startProgress ?: 2.0) <= currentProgress }?.id
    }

    private fun showNavigationPanel() = openNavigation(0)

    private fun openNavigation(start: Int) {
        closeReaderWindow()
        val current = outlineId()
        var depth = tableOfContents.firstOrNull { it.id == current }?.depth ?: 0
        for (row in tableOfContents.takeWhile { it.id != current }.asReversed()) {
            if (row.depth < depth) {
                foldedChapters -= row.id
                depth = row.depth
            }
        }
        // An adjust-resize dialog can consume the IME insets before Compose sees them.
        val searchFocused = mutableStateOf(false)
        showSheetDialog(preferLarge = { searchFocused.value }) { dialog ->
            ReaderNavigationPanel(
                onSearchFocus = { searchFocused.value = it },
                currentChapterId = current,
                initialSection = start,
                collapsed = foldedChapters,
                onToggleChapter = { id ->
                    foldedChapters = if (id in foldedChapters) foldedChapters - id else foldedChapters + id
                },
                phase = searchPhase,
                selectedHit = lastHit,
                onLoadMore = ::loadMoreHits,
                currentChapterTitle = visibleChapterTitle.takeIf { it.isNotBlank() },
                chapters = tableOfContents,
                bookmarks = bookmarks.map { it.toNavigationItem() },
                annotations = annotations.map { record ->
                    ReaderAnnotationItem(
                        id = record.id,
                        selectedText = record.selectedText,
                        noteText = record.noteText,
                        color = record.color,
                        progress = record.progress,
                        chapterTitle = record.chapterTitle
                    )
                },
                searchQuery = searchQuery,
                searchResults = searchResults,
                isSearching = searchPhase == BookSearchPhase.SEARCHING,
                searchMessage = searchMessage,
                onSearchQueryChange = {
                    if (it != searchQuery) {
                        stopSearch(reset = true)
                        searchQuery = it
                    }
                },
                onSearch = ::runSearch,
                onSelectSearchResult = { id ->
                    searchLocators[id]?.let { locator ->
                        lastHit = id
                        lastChapterJump = null
                        val epub = navigator
                        if (epub == null) pdfNavigator?.go(locator, animated = false)
                        else {
                            searchFlash?.cancel()
                            if (navigateToLocator(locator)) {
                                val destination = chapterFrame
                                searchFlash = lifecycleScope.launch {
                                    val frame = destination?.await()
                                    if (frame == ChapterFrame.REPLACED || navigator !== epub) return@launch
                                    if (frame == ChapterFrame.TIMED_OUT) {
                                        // The progress cover expires independently of Readium's locator.
                                        // Realign only the requested resource, never an adjacent preload.
                                        if (!publicationWritingModeIsVertical || currentAppearance.scroll) return@launch
                                        val href = locator.href.toString().substringBefore('#')
                                        val path = href.toUri().path?.trimStart('/')?.takeIf { it.isNotBlank() } ?: return@launch
                                        val job = coroutineContext[Job]
                                        lateSearch = job
                                        try {
                                            epub.currentLocator.first { it.href.toString().substringBefore('#') == href }
                                        } finally {
                                            if (lateSearch === job) lateSearch = null
                                        }
                                        val actual = verticalPage()?.url?.toUri()?.path?.trimStart('/') ?: return@launch
                                        if (navigator !== epub || actual != path && !actual.endsWith("/$path")) return@launch
                                    }
                                    if (frame != ChapterFrame.PAINTED) pageContainer?.revealQuote(
                                        locator.text.before.orEmpty(),
                                        locator.text.highlight.orEmpty(),
                                        locator.text.after.orEmpty()
                                    )
                                    try {
                                        epub.applyDecorations(listOf(Decoration(id = id, locator = locator,
                                            style = Decoration.Style.Highlight(tint = 0xFFFFC44D.toInt()))), "reader-search")
                                        delay(2400)
                                    } finally {
                                        if (navigator === epub) epub.applyDecorations(emptyList(), "reader-search")
                                    }
                                }
                            }
                        }
                    }
                    dialog.dismiss()
                },
                onSelectChapter = { id ->
                    navigateToChapter(id)
                    dialog.dismiss()
                },
                onSelectBookmark = { id ->
                    val record = bookmarks.firstOrNull { it.id == id }
                    if (record != null) {
                        val locator = parseLocator(record.locatorJson)
                        if (locator != null) {
                            navigateToLocator(locator)
                        } else {
                            readerAlertMessage = "这个书签的位置已经无法读取。"
                        }
                    }
                    dialog.dismiss()
                },
                onDeleteBookmark = { id ->
                    lifecycleScope.launch {
                        runCatching { graph.readerRecords.deleteBookmark(id) }
                            .onFailure { readerAlertMessage = "暂时无法删除书签，请稍后重试。" }
                    }
                },
                onSelectAnnotation = { id ->
                    val record = annotations.firstOrNull { it.id == id }
                    if (record != null) {
                        val locator = parseLocator(record.locatorJson)
                        if (locator != null) {
                            navigateToLocator(locator)
                        } else {
                            readerAlertMessage = "这个批注的位置已经无法读取。"
                        }
                    }
                    dialog.dismiss()
                },
                onEditAnnotation = { id ->
                    // iOS: the editor comes up over 阅读导航 and closing it returns to the list.
                    annotations.firstOrNull { it.id == id }?.let { record ->
                        parseLocator(record.locatorJson)?.let { locator ->
                            showAnnotationEditor(
                                PendingAnnotation(
                                    selectedText = record.selectedText,
                                    locator = locator,
                                    existingId = record.id,
                                    note = record.noteText,
                                    color = record.color,
                                    geometryJson = record.geometryJson
                                )
                            )
                        }
                    }
                },
                onDeleteAnnotation = { id ->
                    deleteAnnotationOrSay(id)
                }
            )
        }.setOnDismissListener { stopSearch() }
    }

    private fun stopSearch(reset: Boolean = false) {
        searchGeneration++
        searchJob?.cancel()
        searchJob = null
        searchNext = null
        if (reset) {
            searchResults = emptyList()
            searchLocators.clear()
            lastHit = null
            searchMessage = null
            searchPhase = BookSearchPhase.IDLE
        } else if (searchPhase == BookSearchPhase.SEARCHING) {
            searchPhase = if (searchResults.isEmpty()) BookSearchPhase.IDLE else BookSearchPhase.MORE
        }
    }

    private fun loadMoreHits() {
        if (searchPhase !in listOf(BookSearchPhase.MORE, BookSearchPhase.FAILED)) return
        // On Main.immediate the receiver can publish MORE or RESULTS before
        // trySend returns when another page fits in the current batch.
        searchPhase = BookSearchPhase.SEARCHING
        if (searchNext?.trySend(Unit)?.isSuccess != true) startSearch(resume = true)
    }

    private fun runSearch() = startSearch(resume = false)

    // Keep the iterator alive between pages only while this panel is open. A reopened
    // panel replays the prefix on demand. Do not discard the rest of a large batch.
    private fun startSearch(resume: Boolean) {
        val query = searchQuery.trim()
        val source = publication ?: return
        if (query.isEmpty()) return
        stopSearch(reset = !resume)
        val generation = searchGeneration
        val next = kotlinx.coroutines.channels.Channel<Unit>(1)
        searchNext = next
        searchPhase = BookSearchPhase.SEARCHING
        searchMessage = null
        searchJob = lifecycleScope.launch {
            val rows = searchResults.toMutableList()
            var skip = rows.size
            fun publish(phase: BookSearchPhase, detail: String? = null) {
                if (generation != searchGeneration) return
                searchResults = rows.toList()
                searchMessage = detail
                searchPhase = phase
            }
            try {
                val iterator = source.search(query)
                if (iterator == null) {
                    publish(BookSearchPhase.UNSUPPORTED, com.jerreader.shared.ui.SEARCH_UNAVAILABLE_MESSAGE)
                    return@launch
                }
                try {
                    var limit = rows.size + SEARCH_RESULT_LIMIT
                    while (generation == searchGeneration) {
                        val batch = iterator.next().getOrElse { error("Reading search batch failed") } ?: break
                        if (generation != searchGeneration) return@launch
                        for (locator in batch.locators) {
                            if (skip > 0) { skip--; continue }
                            if (rows.size >= limit) {
                                publish(BookSearchPhase.MORE)
                                next.receive()
                                if (generation != searchGeneration) return@launch
                                limit += SEARCH_RESULT_LIMIT
                            }
                            val id = "search-${rows.size}"
                            // iOS keeps 14 characters before the hit so it stays inside the three lines.
                            val before = locator.text.before.orEmpty()
                            val excerpt = ((if (before.length > 14) "…" + before.takeLast(14) else before) +
                                locator.text.highlight.orEmpty() + locator.text.after.orEmpty().take(120))
                                .trim().ifBlank { "此处没有预览 · 点按跳转" }
                            val chapter = if (pdfPublicationOpen) locator.locations.position?.let { "第 ${it} 页" } else
                                tableOfContentsLinks.values.firstOrNull {
                                    it.url().toString().substringBefore('#') == locator.href.toString()
                                }?.title
                            searchLocators[id] = locator
                            rows += ReaderSearchResultItem(id, excerpt, chapter ?: currentChapterTitle(locator),
                                locator.locations.totalProgression)
                        }
                        kotlinx.coroutines.yield()
                    }
                    publish(if (rows.isEmpty()) BookSearchPhase.EMPTY else BookSearchPhase.RESULTS)
                } finally {
                    iterator.close()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                publish(BookSearchPhase.FAILED, "读取中断，请重新搜索。")
            } finally {
                next.close()
                if (generation == searchGeneration) searchNext = null
            }
        }
    }

    /**
     * 阅读与翻译 as iOS presents it: a large sheet over the page, with 翻译与 AI
     * and the pages under it pushed inside the sheet instead of leaving the
     * book. The window spans the screen so the sheet can dim the page and
     * slide in; it keeps the reader's status-bar choice and icon colours.
     */
    private fun showAppearance() {
        closeReaderWindow()
        val original = currentAppearance
        val initialMargins = verticalMargins
        val dialog = ComponentDialog(this, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.setContentView(dialogComposeView {
            ReaderTheme {
                ReaderSettingsSheet(
                    graph = graph,
                    bookTitle = book?.title.orEmpty(),
                    isPdf = pdfNavigator != null,
                    publicationIsVertical = publicationWritingModeIsVertical,
                    appearance = currentAppearance,
                    onAppearanceChange = ::applyAppearance,
                    onDismissed = dialog::dismiss
                )
            }
        })
        dialog.window?.let { sheetWindow ->
            sheetWindow.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            sheetWindow.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(sheetWindow, false)
            val sheetBars = androidx.core.view.WindowCompat.getInsetsController(sheetWindow, sheetWindow.decorView)
            appearanceSheetWindow = sheetWindow
            syncAppearanceSheetBars()
            val preferences = graph.appSettings.preferences.value
            if (preferences.immersiveReading || preferences.layoutMode == ReaderLayoutMode.IMMERSIVE) {
                sheetBars.systemBarsBehavior =
                    androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                sheetBars.hide(WindowInsetsCompat.Type.statusBars())
            }
        }
        dialog.setOnDismissListener {
            if (appearanceSheetWindow === dialog.window) {
                appearanceSheetWindow = null
                // Keep the character from before the first slider movement.
                // Re-anchoring on every intermediate page drifts towards the
                // chapter start, particularly when changing several settings.
                val now = currentAppearance
                val resized = original.font != now.font || original.fontScale != now.fontScale ||
                    original.lineHeight != now.lineHeight || original.paragraphSpacing != now.paragraphSpacing ||
                    original.pageMargins != now.pageMargins || initialMargins != verticalMargins
                if (resized && original.orientation == now.orientation && !original.scroll &&
                    !isFinishing && !isDestroyed && verticalPage() != null && pendingJump() == null
                ) {
                    val current = navigator?.currentLocator?.value
                    val href = current?.href?.toString()?.substringBefore('#')
                    val quote = appearanceAnchor?.takeIf { it.first == href }?.second
                    if (current != null && href != null && quote != null) {
                        book?.let { ReaderLayoutAnchor.remember(it.id, href, appearanceOffset) }
                        waitForEpubFrame(href, current.copy(text = quote))
                    }
                }
                appearanceAnchor = null
            }
        }
        appearanceAnchor = null
        dialog.show()
        captureAppearanceAnchor(dialog)
    }

    private fun requestAnnotationForSelection() {
        lifecycleScope.launch {
            val current = navigator ?: return@launch
            val selection = current.currentSelection() ?: return@launch
            val highlight = selection.locator.text.highlight?.takeIf(String::isNotBlank) ?: return@launch
            // Readium's text carries the ruby readings (扉とびら); a new note
            // keeps the base text, as iOS and the translation card do.
            val text = ReaderRubySelectionText.read { current.evaluateJavascript(it) }?.text ?: highlight
            showAnnotationEditor(annotationDraft(text, selection.locator, otherTexts = listOf(highlight)))
        }
    }

    /**
     * The editor for a note on [text] at [locator]: the note this selection
     * already has, as iOS opens it (annotationDraftForCurrentSelection), else
     * a new one. A new note under the same key replaced the one kept there, an
     * answer 存为笔记 added included. [otherTexts] are other ways the same
     * selection may have been kept: the selection menu used Readium's text,
     * the translation card the card's passage.
     */
    private suspend fun annotationDraft(
        text: String,
        locator: Locator,
        otherTexts: List<String> = emptyList(),
        geometryJson: String? = null
    ): PendingAnnotation {
        val existing = book?.let { libraryBook ->
            graph.readerRecords.findAnnotation(
                bookId = libraryBook.id,
                locatorJson = locator.toJSON().toString(),
                selectedTexts = listOf(text) + otherTexts
            )
        }
        return if (existing != null) {
            PendingAnnotation(
                selectedText = existing.selectedText,
                locator = locator,
                existingId = existing.id,
                note = existing.noteText,
                color = existing.color,
                geometryJson = existing.geometryJson
            )
        } else {
            PendingAnnotation(selectedText = text, locator = locator, geometryJson = geometryJson)
        }
    }

    private fun showAnnotationEditor(target: PendingAnnotation) {
        pendingAnnotation = target
        annotationDialog?.dismiss()
        val dialog = ComponentDialog(this)
        annotationDialog = dialog
        dialog.setContentView(dialogComposeView {
            ReaderTheme {
                var note by androidx.compose.runtime.remember { mutableStateOf(target.note) }
                var color by androidx.compose.runtime.remember { mutableStateOf(target.color) }
                val density = LocalDensity.current
                val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
                val needsHeight = compact || density.fontScale >= 1.45f || WindowInsets.ime.getBottom(density) > 0
                com.jerreader.shared.ui.JerreaderSheet(
                    title = "划线与笔记",
                    onDismiss = { dialog.dismiss() },
                    allowMedium = !needsHeight,
                    modifier = Modifier.imePadding(),
                    initialDetent = com.jerreader.shared.ui.JerreaderSheetDetent.Medium,
                    leadingLabel = "取消",
                    actionLabel = "保存",
                    onAction = {
                        saveAnnotation(target, note, color)
                        dialog.dismiss()
                    }
                ) {
                    ReaderAnnotationEditor(
                        selectedText = target.selectedText,
                        note = note,
                        color = color,
                        onNoteChange = { note = it },
                        onColorChange = { color = it },
                        onDelete = target.existingId?.let { id ->
                            {
                                deleteAnnotationOrSay(id)
                                dialog.dismiss()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        })
        dialog.setOnDismissListener {
            annotationDialog = null
            pendingAnnotation = null
        }
        showFullScreenDialog(dialog)
    }

    /**
     * Draws saved markers on the page itself, the same way iOS applies a
     * dedicated Readium decoration group. Tapping a marker reopens its editor.
     */
    private fun applyAnnotationDecorations() {
        val decorable = navigator ?: return
        val snapshot = annotations
        lifecycleScope.launch {
            val decorations = snapshot.mapNotNull { record ->
                val locator = parseLocator(record.locatorJson) ?: return@mapNotNull null
                Decoration(
                    id = record.id,
                    locator = locator,
                    style = Decoration.Style.Highlight(
                        tint = ReaderAnnotationColor.fromId(record.color).tintArgb.toInt()
                    )
                )
            }
            decorable.applyDecorations(decorations, ANNOTATION_DECORATION_GROUP)
            paperTurn?.forget()
        }
    }

    /**
     * PDF annotations are stored as page-normalized rectangles because the
     * navigator view can change size after rotation, split-screen, or a
     * restored process. EPUB annotations continue to use Readium decorations.
     */
    private fun refreshPdfAnnotationRects(locator: Locator) {
        val controller = pdfTranslationController
        val view = pdfNavigator?.publicationView
        updateReaderContentOffset()
        if (controller == null || view == null || view.width <= 0 || view.height <= 0) {
            pdfAnnotationRects = emptyList()
            return
        }
        val pageIndex = ((locator.locations.position ?: 1) - 1)
            .coerceAtLeast(0)
        val currentRecords = annotations.filter { record ->
            val recordPage = parseLocator(record.locatorJson)?.locations?.position
            recordPage != null && recordPage - 1 == pageIndex
        }
        lifecycleScope.launch {
            val mapped = currentRecords.flatMap { record ->
                parseGeometry(record.geometryJson).orEmpty().mapNotNull { geometry ->
                    controller.mapPageGeometryToView(
                        geometry = geometry,
                        pageIndex = pageIndex,
                        viewWidth = view.width,
                        viewHeight = view.height
                    )?.let { PdfAnnotationHit(record.id, it) }
                }
            }
            // Ignore a stale mapping result if the reader moved while the
            // renderer was opening a page for its dimensions.
            if (latestLocator?.locations?.position == locator.locations.position) {
                pdfAnnotationRects = mapped
            }
        }
    }

    /**
     * Puts the PDF selection back on its sentence after the page was dragged
     * or zoomed. An automatically placed card needs the new selection too.
     * Keep a reader-positioned card at the origin chosen by its drag.
     */
    private fun refreshPdfSelectionRect() {
        if (selectionRects.isEmpty()) return
        val controller = pdfTranslationController ?: return
        val view = pdfNavigator?.publicationView ?: return
        val geometry = controller.selectionGeometry() ?: return
        val pageIndex = controller.selectionPageIndex() ?: return
        if (view.width <= 0 || view.height <= 0) return
        val viewport = controller.viewportSignature()
        lifecycleScope.launch {
            // Line by line, so the moved highlight keeps its outline shape.
            val mapped = controller.mapSelectionLinesToView(view.width, view.height)
                ?: controller.mapPageGeometryToView(geometry, pageIndex, view.width, view.height)?.let(::listOf)
                ?: return@launch
            // The selection may have been dismissed or replaced meanwhile.
            if (controller !== pdfTranslationController || selectionRects.isEmpty() ||
                controller.selectionGeometry() != geometry || controller.selectionPageIndex() != pageIndex ||
                controller.viewportSignature() != viewport) return@launch
            // The page moved: the wash and the spreading colour do not follow it (SPEC 9.4).
            pdfTapEffect?.let { effect ->
                if (effect.rects.size != mapped.size || effect.rects.zip(mapped).any { (old, new) ->
                        kotlin.math.abs(old.left - new.left) > 1f || kotlin.math.abs(old.top - new.top) > 1f
                    }) pdfTapEffect = null
            }
            if (floatingCardDragging || userWindow.size != null || cardDragX != 0f || cardDragY != 0f) {
                selectionRects = mapped
            } else {
                applySelectionRects(mapped, paints = true, focus = null)
            }
        }
    }

    /**
     * The page a PDF selection sits on, when it is not the page Readium calls
     * current: in continuous scroll a sentence can be tapped on the page before
     * or after it, and a note saved from the card belongs to that page.
     */
    private fun pdfSelectionLocator(): Locator? {
        val pageIndex = pdfTranslationController?.selectionPageIndex() ?: return null
        if (pageIndex == (latestLocator?.locations?.position ?: 1) - 1) return null
        return positions.getOrNull(pageIndex)?.let(PdfLocatorFormat::mark)
    }

    private fun parseGeometry(json: String?): List<RectF>? {
        if (json.isNullOrBlank()) return null
        return runCatching {
            val array = JSONArray(json)
            buildList(array.length()) {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val left = item.optDouble("x", Double.NaN).toFloat()
                    val top = item.optDouble("y", Double.NaN).toFloat()
                    val right = (left + item.optDouble("w", Double.NaN).toFloat())
                    val bottom = (top + item.optDouble("h", Double.NaN).toFloat())
                    if (left.isFinite() && top.isFinite() && right.isFinite() &&
                        bottom.isFinite() && right > left && bottom > top
                    ) {
                        add(RectF(
                            left.coerceIn(0f, 1f),
                            top.coerceIn(0f, 1f),
                            right.coerceIn(0f, 1f),
                            bottom.coerceIn(0f, 1f)
                        ))
                    }
                }
            }
        }.getOrNull()
    }

    private val annotationDecorationListener = object : DecorableNavigator.Listener {
        override fun onDecorationActivated(
            event: DecorableNavigator.OnActivatedEvent
        ): Boolean {
            // Readium 3.4 forwards this from the WebView JavaScript bridge. Consume our
            // decoration synchronously so the same click cannot fall through to onTap.
            // Keep the gate, the card dismissal and the dialog on the UI thread together.
            val id = event.decoration.id
            val hitX = event.point?.x ?: event.rect?.centerX()
            lifecycleScope.launch {
                val view = navigator?.publicationView ?: return@launch
                val gate = readerTapGate ?: return@launch
                if (isFinishing || !view.isAttachedToWindow || annotationDialog?.isShowing == true) return@launch
                val d = view.resources.displayMetrics.density.coerceAtLeast(1f)
                val settings = graph.translationSettings.preferences.value
                val x = hitX ?: (view.width * 0.5f)
                gate.handle((x / d).toDouble(), (view.width / d).toDouble(),
                    settings.quickTranslationEnabled, settings.disablesTapPageTurnsDuringQuickTranslation,
                    openAnnotation = { openSavedAnnotation(id) })
            }
            return true
        }
    }

    private fun openSavedAnnotation(id: String): Boolean {
        val record = annotations.firstOrNull { it.id == id } ?: return false
        val locator = parseLocator(record.locatorJson) ?: return false
        closeReaderWindow()
        showAnnotationEditor(
            PendingAnnotation(
                selectedText = record.selectedText,
                locator = locator,
                existingId = record.id,
                note = record.noteText,
                color = record.color,
                geometryJson = record.geometryJson
            )
        )
        return true
    }

    private fun deleteAnnotationOrSay(id: String) {
        lifecycleScope.launch {
            runCatching { graph.readerRecords.deleteAnnotation(id) }
                .onFailure { readerAlertMessage = "暂时无法删除批注，请稍后重试。" }
        }
    }

    private fun saveAnnotation(
        target: PendingAnnotation, note: String, color: String,
        failure: String = "暂时无法保存笔记，请稍后重试。", onSaved: () -> Unit = {}
    ) {
        val libraryBook = book ?: return
        lifecycleScope.launch {
            val existingId = target.existingId
            val saved = runCatching { if (existingId != null) {
                graph.readerRecords.updateAnnotation(existingId, note, color)
            } else {
                graph.readerRecords.saveAnnotation(
                    bookId = libraryBook.id,
                    bookTitle = libraryBook.title,
                    locatorJson = target.locator.toJSON().toString(),
                    selectedText = target.selectedText,
                    noteText = note,
                    color = color,
                    chapterTitle = currentChapterTitle(target.locator),
                    progress = target.locator.locations.totalProgression ?: currentProgress,
                    geometryJson = target.geometryJson
                )
            } }.isSuccess
            if (!saved) {
                readerAlertMessage = failure
                return@launch
            }
            onSaved()
            navigator?.clearSelection()
        }
    }

    /**
     * iOS `readerActivityIndicator` while 扩展跨页句段 reads the next page,
     * otherwise the card's toast, both 8dp under the top bar (the status bar
     * while the bars are away); and `readerAlertMessage` as 阅读器提示.
     */
    @androidx.compose.runtime.Composable
    private fun ReaderNoticeLayer() {
        val topPx = if (isChromeVisible) maxOf(topChromeHeightPx, systemBarTopPx) else systemBarTopPx
        val top = with(LocalDensity.current) { topPx.toDp() } + 8.dp
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = top),
            contentAlignment = Alignment.TopCenter
        ) {
            if (isRecognizingPdfPage) ReaderActivityPill("正在识别本页文字…")
            else if (isExpandingCrossPage) ReaderActivityPill("正在读取跨页句段…")
            else ReaderToastHost(cardToast)
        }
        readerAlertMessage?.let { message -> ReaderAlert(message) { readerAlertMessage = null } }
        pdfTranslateMenu?.let { menu -> PdfTranslateMenuPopup(menu) }
    }

    /** iOS's edit menu on a scanned page: one item, 翻译, above the finger, below it when there is no room. */
    @androidx.compose.runtime.Composable
    private fun PdfTranslateMenuPopup(menu: PdfTranslateMenu) {
        val pageDensity = LocalDensity.current
        val gap = with(pageDensity) { 12.dp.roundToPx() }
        val position = androidx.compose.runtime.remember(menu, gap) {
            object : androidx.compose.ui.window.PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: androidx.compose.ui.unit.IntRect,
                    windowSize: androidx.compose.ui.unit.IntSize,
                    layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                    popupContentSize: androidx.compose.ui.unit.IntSize
                ): IntOffset {
                    val x = (menu.inWindow.x - popupContentSize.width / 2)
                        .coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width))
                    val above = menu.inWindow.y - popupContentSize.height - gap
                    return IntOffset(x, if (above >= systemBarTopPx) above else menu.inWindow.y + gap)
                }
            }
        }
        androidx.compose.ui.window.Popup(
            popupPositionProvider = position,
            onDismissRequest = { pdfTranslateMenu = null },
            properties = androidx.compose.ui.window.PopupProperties(focusable = true)
        ) {
            androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides pageDensity) {
                Surface(
                    shape = RoundedCornerShape(percent = 50),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 6.dp
                ) {
                    Text(
                        text = "翻译",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .clickable {
                                pdfTranslateMenu = null
                                closeReaderWindow()
                                pdfTranslationController?.translateFromMenu(menu.point)
                            }
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                    )
                }
            }
        }
    }

    /** A long press on a PDF page ([x], [y] in the PDF view): the menu, where iOS shows it. */
    private fun showPdfTranslateMenu(x: Float, y: Float) {
        val point = pdfTranslationController?.longPressPoint(x, y) ?: return
        val view = pdfNavigator?.publicationView ?: return
        val origin = IntArray(2)
        view.getLocationInWindow(origin)
        pdfTranslateMenu = PdfTranslateMenu(
            point, IntOffset(origin[0] + point.x.roundToInt(), origin[1] + point.y.roundToInt())
        )
    }

    /**
     * Renders the translation and word cards as compact floating panels anchored
     * to the selection, instead of a bottom sheet that covered half the page.
     */
    @androidx.compose.runtime.Composable
    private fun ReaderFloatingLayer() {
        var grammarDraft by androidx.compose.runtime.remember { mutableStateOf<com.jerreader.android.data.GrammarNoteEntity?>(null) }
        grammarDraft?.let { draft ->
            com.jerreader.android.ui.GrammarNoteEditor(draft, graph.learningRecords) { grammarDraft = null }
        }
        val translation = currentTranslationState
        val lookup = currentWordLookupState
        val translationPreferences by graph.translationSettings.preferences.collectAsState()
        val interfacePreferences by graph.appSettings.preferences.collectAsState()
        val aiSnapshot by aiActions.snapshots.collectAsState()
        // The AI actions come once the whole translation is in (2.1.0 §4),
        // in 更多 › AI 解读 since 2.2.3.
        val aiCard = aiCardOf(translation)
        // An AI answer open under the translation lets the card take half of
        // the safe area (2.2.3); the reading lens answers in its own sheet.
        val aiResultShowing = aiCard != null && aiSnapshot.card == aiCard && aiSnapshot.selected != null
        // The open 原文 section lets the card take half of the safe
        // area too, as the comic's card does (2.6.0).
        val cardUnfolded = aiResultShowing || bookSource.isExpanded
        val tally = lookupTally
        val translatedWordTally = tally?.takeIf { translation != null && it.word == translation.sourceText.trim() }
        val lookupWordTally = (lookup as? WordLookupCardState.Success)?.let { success ->
            tally?.takeIf { it.key == LearningRecordRepository.wordKey(success.explanation) }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
            if (com.jerreader.android.BuildConfig.DEBUG) {
                val origin = coordinates.positionInWindow()
                translationViewportForTesting = RectF(origin.x, origin.y,
                    origin.x + coordinates.size.width, origin.y + coordinates.size.height)
            }
        }) {
            val available = maxHeight
            val isVertical = currentAppearance.orientation == ReaderTextOrientation.VERTICAL ||
                (currentAppearance.orientation == ReaderTextOrientation.PUBLICATION &&
                    publicationWritingModeIsVertical)
            val selectionGap = if (isVertical) 12.dp
                else if (translationPreferences.quickTranslationUnit == com.jerreader.shared.translation.QuickTranslationUnit.PARAGRAPH) 26.dp else 18.dp
            val density = LocalDensity.current
            val rawAnchorTop = with(density) { anchorTopPx.toDp() }
                .coerceIn(0.dp, available)
            val rawAnchorBottom = with(density) { anchorBottomPx.toDp() }
                .coerceIn(0.dp, available)
            // Keep clear of the bars while they show and of the screen edge
            // otherwise, as iOS `ReaderTranslationLayer` does. The old solver
            // compared against the full window and could put a result card on
            // top of the page controls. The layer itself already sits inside
            // the system bars, which the bars paint behind.
            val chromeShown = isChromeVisible
            val topChromeInLayer = with(density) {
                (if (chromeShown) (topChromeHeightPx - systemBarTopPx).coerceAtLeast(0) else 0).toDp()
            }
            val bottomChromeInLayer = with(density) {
                (if (chromeShown) (bottomChromeHeightPx - systemBarBottomPx).coerceAtLeast(0) else 0).toDp()
            }
            // While 追问 has the keyboard the card sits above it (2.1.0 §5).
            // The window does not resize for it, see [followUpInputFocused],
            // so the keyboard is read from the insets, from the window's
            // bottom edge: the layer itself ends above the navigation bar.
            val imeBottomPx = WindowInsets.ime.getBottom(density)
            val keyboardInLayer = with(density) {
                (if (aiInputFocused) (imeBottomPx - systemBarBottomPx).coerceAtLeast(0) else 0).toDp()
            }
            val edgeGap = ReaderInterfaceDefaults.FLOATING_CARD_EDGE_GAP_DP.dp
            val safeTop = (topChromeInLayer + edgeGap).coerceAtMost(available)
            val restingSafeBottom = (available - bottomChromeInLayer - edgeGap)
                .coerceAtLeast(safeTop)
            val safeBottom = (available - maxOf(bottomChromeInLayer, keyboardInLayer) - edgeGap)
                .coerceAtLeast(safeTop)
            if (com.jerreader.android.BuildConfig.DEBUG) {
                val safeTopPx = with(density) { safeTop.toPx() }
                val safeBottomPx = with(density) { safeBottom.toPx() }
                SideEffect {
                    val viewport = translationViewportForTesting
                    if (viewport != null) {
                        translationSafeAreaForTesting = RectF(
                            viewport.left, viewport.top + safeTopPx,
                            viewport.right, viewport.top + safeBottomPx
                        )
                    }
                }
            }
            // 2.10.0: one placement for every window, by ReaderWindowPlacement and its parity
            // cases (see ReaderWindowLayout.kt); the rules are not repeated here. Only the
            // old callers' exceptions are: 追问's keyboard, 顶部悬浮, an open AI answer or 原文.
            val standardCardHeight = (available * 0.30f).coerceAtLeast(166.dp)
            val safeSpan = (safeBottom - safeTop).coerceAtLeast(1.dp)
            val preferredCardHeight = minOf(
                if (translation != null) {
                    safeSpan * (if (cardUnfolded) 0.82f else 0.55f)
                } else if (cardUnfolded) {
                    maxOf((restingSafeBottom - safeTop).coerceAtLeast(1.dp) * 0.5f, standardCardHeight)
                } else {
                    standardCardHeight
                },
                safeSpan
            )
            val topBannerHeight = if (cardUnfolded) preferredCardHeight
                else minOf(preferredCardHeight, available * 0.30f)
            val topBannerCollides = rawAnchorTop < safeTop + topBannerHeight + selectionGap &&
                rawAnchorBottom > safeTop - selectionGap
            val useTopBanner = translationPreferences.displayMode == TranslationDisplayMode.TOP_BANNER &&
                !isVertical && !topBannerCollides
            val windowLayout = androidx.compose.runtime.remember(translation != null || lookup != null) {
                ReaderWindowLayoutState()
            }
            val scrollProbe = androidx.compose.runtime.remember(translation != null, lookup != null) {
                com.jerreader.shared.ui.TranslationCardScrollProbe()
            }
            windowScrollProbeForTesting = scrollProbe
            val offersActionRow = translation != null &&
                ReaderWindowActionRowMetrics.isOffered(windowTrigger ?: ReaderWindowTrigger.TAP)
            // The word window's own fixed row (发音 / 加入生词本 / 详细), once the dictionary has answered (R1-窗口-4).
            val offersWordFooter = lookup != null && ReaderWordWindowFooter.isOffered(ReaderWordWindowPhase.of(lookup))
            // A 44 dp header and footer would leave only 20 dp under the 22 dp fade.
            val actionsInMenu = offersWordFooter &&
                userWindow.shown?.let { it.height < (44 + ReaderWordWindowFooter.HEIGHT_DP + 44).dp } == true
            val safeTopPx = with(density) { safeTop.toPx() }
            val safeBottomPx = with(density) { safeBottom.toPx() }
            val layerWidthPx = constraints.maxWidth.toFloat()
            val layerHeightPx = constraints.maxHeight.toFloat()
            // The window's text is the card paragraph (CardBodyText): the placement cuts the body by whole
            // lines of that height, as the TextView lays them out (rounded to a pixel, font scale included).
            val bodyLineHeightDp = with(density) {
                val linePx = if (lookup != null && translation == null) {
                    CardBodyText.LINE_HEIGHT_SP.sp.toPx().roundToInt()
                } else {
                    translationLineHeightPx()
                }
                linePx / density.density.toDouble()
            }
            val raisedLimit = if (cardUnfolded || translation != null) with(density) { preferredCardHeight.toPx() } / density.density else null
            val paperState = rememberReaderPaper(if (pdfNavigator != null) "pdf" else "novel", false, translationPreferences.windowOpacity)
            val selectionFrame = RectF(
                minOf(anchorLeftPx, anchorRightPx).toFloat(), minOf(anchorTopPx, anchorBottomPx).toFloat(),
                maxOf(anchorLeftPx, anchorRightPx).toFloat(), maxOf(anchorTopPx, anchorBottomPx).toFloat()
            )
            var wordMenuOpen by androidx.compose.runtime.remember(lookup?.analysis?.surfaceForm, translation != null) {
                mutableStateOf(false)
            }
            val panelArea = rememberPanelArea(
                wordMenuOpen, windowLayout, layerWidthPx, safeTopPx, safeBottomPx,
                selectionFrame.takeIf { hasSelectionAnchor },
                extraHeightDp = if (actionsInMenu) ReaderWordWindowFooter.HEIGHT_DP else 0
            )
            val cardModifier = Modifier.readerWindowPlacement(
                state = windowLayout,
                request = {
                    ReaderWindowLayoutRequest(
                        density = density.density,
                        layerWidthPx = layerWidthPx,
                        layerHeightPx = layerHeightPx,
                        safe = panelArea.card,
                        panelOpen = panelArea.panel != null,
                        focus = focusRectPx?.takeIf { hasSelectionAnchor } ?: selectionFrame,
                        selection = selectionFrame,
                        vertical = isVertical,
                        kind = if (translation != null) com.jerreader.shared.library.ReaderWindowPlacement.Kind.TRANSLATION
                            else com.jerreader.shared.library.ReaderWindowPlacement.Kind.WORD,
                        // The header (44) and the body's top padding (2), and the action row under the text.
                        fixedHeightDp = 46.0 + if (offersWordFooter && !actionsInMenu) ReaderWordWindowFooter.HEIGHT_DP else 0,
                        // The word window's row raises the cap by its height: the body keeps the lines it had.
                        footerDp = if (offersWordFooter && !actionsInMenu) ReaderWordWindowFooter.HEIGHT_DP.toDouble() else 0.0,
                        lineHeightDp = bodyLineHeightDp,
                        // A word window is a little wider: its three buttons sit in one row.
                        contentWidthDp = if (translation != null) 240.0 else 272.0,
                        paragraph = translationPreferences.quickTranslationUnit ==
                            com.jerreader.shared.translation.QuickTranslationUnit.PARAGRAPH,
                        dragging = floatingCardDragging,
                        userSize = userWindow.size,
                        userOriginPx = if (userWindow.size != null || cardDragX != 0f || cardDragY != 0f) {
                            Offset(floatingCardPlacement.originX + cardDragX, floatingCardPlacement.originY + cardDragY)
                        } else null,
                        raisedLimitDp = raisedLimit?.toDouble(),
                        aboveKeyboard = aiInputFocused,
                        atTop = useTopBanner
                    )
                },
                probe = if (translation != null || lookup != null) scrollProbe else null,
                onPlaced = { x, y, width, height ->
                    floatingCardSizePx = width to height
                    windowFramePx = RectF(x.toFloat(), y.toFloat(), (x + width).toFloat(), (y + height).toFloat())
                    val placement = floatingCardPlacement
                    // The corner the window would have with no drag: what a drag starts from and adds to.
                    if (userWindow.size == null && cardDragX == 0f && cardDragY == 0f) {
                        placement.originX = x.toFloat()
                        placement.originY = y.toFloat()
                    }
                    placement.minX = windowLayout.minX
                    placement.maxX = windowLayout.maxX
                    placement.minY = windowLayout.minY
                    placement.maxY = windowLayout.maxY
                    if (com.jerreader.android.BuildConfig.DEBUG) {
                        val viewport = translationViewportForTesting
                        if (viewport != null) {
                            translationCardFrameForTesting = RectF(
                                viewport.left + x, viewport.top + y,
                                viewport.left + x + width, viewport.top + y + height
                            )
                        }
                    }
                }
            )
            val ownSize = userWindow.shown
            val sideWidth = ownSize?.width ?: with(density) { windowLayout.placedWidthPx.toDp() }
            val sideCard = isVertical && (windowLayout.placedEdge == com.jerreader.shared.library.ReaderWindowPlacement.Edge.LEFT ||
                windowLayout.placedEdge == com.jerreader.shared.library.ReaderWindowPlacement.Edge.RIGHT)

            contextualLookupInput?.let { input ->
                androidx.compose.runtime.key(input) {
                com.jerreader.android.ui.ContextualLookupSheet(
                    input = input, dictionary = { graph.offlineDictionary.japaneseChinese },
                    bundledJapanese = { word, context -> graph.offlineDictionary.bundledJapanese(word, context) },
                    lookup = androidx.compose.runtime.remember { com.jerreader.android.lexical.DefaultLexicalLookupService(offline = graph.offlineDictionary) },
                    explanationService = (graph.translationService as? ContextExplanationService)
                        .takeIf { graph.translationSettings.isAIFeatureConfigured() },
                    onRecord = { value -> recordSheetLookup(value).record },
                    // 2.7.0: the hint line also says 已排进今天的复习 when 再查反馈 applied.
                    recordWithFeedback = { value -> recordSheetLookup(value) },
                    onAnalysis = { snapshot, result -> graph.learningRecords.updateContextualAnalysis(snapshot, result) },
                    onFavorite = { snapshot, favorite -> graph.learningRecords.setContextualFavorite(snapshot.lookupKey, favorite) },
                    onDismiss = {
                        lookupSheetFromTranslationCard = false
                        contextualLookupInput = null
                        if (lookupSheetFromPage) {
                            lookupSheetFromPage = false
                            dismissPageLookupSelection()
                        }
                    },
                    speech = graph.speechService)
                }
            }
            if (translation != null) {
                val success = translation as? TranslationCardState.Success
                // 语言 (2.9.0): this card's pair, the settings' unless the row changed it for this card.
                val languagePick = activeLanguagePick()
                val cardSourceChoice = if (languagePick != null) languagePick.choice else translationPreferences.sourceChoice.language
                val cardTarget = languagePick?.target ?: translationPreferences.targetLanguage
                val requestSource = languagePick?.requestSource ?: (translationPreferences.sourceChoice.language ?: currentBookLanguage())
                val onDeviceTranslation = translationPreferences.providerMode ==
                    com.jerreader.shared.translation.TranslationProviderMode.ON_DEVICE
                // iOS `canAnnotateCurrentSelection`: 划线与笔记 only for a
                // selection a note can be kept on.
                val canAnnotate = canAnnotateTranslation(translation.sourceText)
                // 原文 › 修订: edited in the card while it has room above
                // the keyboard (at least a one-line field, 178dp, as the comic's
                // card); else, on the narrow side card, and at an accessibility text size, in a dialog for
                // the rest of this edit. The card then holds above the keyboard
                // as for 追问 ([sourceEditInCardChanged]).
                val sourceLanguage = success?.result?.sourceLanguage ?: requestSource
                val revision = bookSource.draft
                var revisionInDialog by androidx.compose.runtime.remember(revision?.id) { mutableStateOf(false) }
                // 2.6.1: the side card beside a vertical column is too narrow
                // for 原文 in its header (it is in 更多) and for the field.
                // A card the reader narrowed has no more room than the side card.
                val narrowSideCard = (sideCard || ownSize != null) &&
                    !com.jerreader.shared.ui.TranslationCardHeaderMetrics.headerHoldsSourceToggle(sideWidth)
                val editsInDialog = revision != null && (revisionInDialog || narrowSideCard ||
                    androidx.compose.ui.platform.LocalConfiguration.current.fontScale >= BOOK_SOURCE_DIALOG_FONT_SCALE)
                if (revision != null && !editsInDialog &&
                    (ownSize?.height ?: preferredCardHeight) < TranslationSourceEditorPlan.ONE_LINE) {
                    SideEffect { revisionInDialog = true }
                }
                val editsInCard = revision != null && !editsInDialog
                androidx.compose.runtime.DisposableEffect(editsInCard) {
                    if (editsInCard) sourceEditInCardChanged(true)
                    onDispose { if (editsInCard) sourceEditInCardChanged(false) }
                }
                if (revision != null && editsInDialog) {
                    ComicSourceRevisionDialog(
                        text = revision.text,
                        isManualEntry = false,
                        remembers = false,
                        canCommit = revision.canCommit,
                        onTextChange = bookSource::update,
                        onConfirm = ::reviseBookTranslationSource,
                        onDismiss = bookSource::cancel
                    )
                }
                // 点词对照 (2.10.0): one controller per card, made again when the texts change; not while it streams.
                val alignment = com.jerreader.android.reader.rememberWindowAlignment(
                    graph = graph,
                    sourceText = translation.sourceText.trim(),
                    translatedText = success?.takeUnless { it.isStreaming }?.result?.translatedText.orEmpty(),
                    sourceLanguage = sourceLanguage,
                    isAiTranslation = success?.result?.answerSource?.isAIModel == true,
                    revising = revision != null
                )
                FloatingSurface(cardModifier, paperState.opacity, windowLayout, dragging = floatingCardDragging) {
                    TranslationCard(
                        state = translation,
                        inkSample = inkSampleForTesting,
                        // 更多 names the direction while it loads, from the
                        // same choice the tap controllers send.
                        requestSourceLanguage = requestSource,
                        requestTargetLanguage = cardTarget,
                        // iOS `loadingTitle` / `loadingDetail`: the system
                        // translator names itself and its language packs.
                        loadingTitle = if (onDeviceTranslation) ON_DEVICE_LOADING_TITLE else "正在翻译…",
                        loadingDetail = if (onDeviceTranslation) ON_DEVICE_LOADING_DETAIL else "正在安全请求所选 AI 服务",
                        // 原文 before 关闭 (as the comic card has since 2.6.0): opens
                        // the passage under the translation with 注音 and 修订.
                        source = translation.sourceText.trim().takeIf { it.isNotEmpty() }?.let { sourceText ->
                            TranslationCardSource(
                                text = sourceText,
                                language = sourceLanguage,
                                isExpanded = bookSource.isExpanded,
                                onToggleExpanded = bookSource::toggleExpanded,
                                showsFurigana = bookSource.showsFurigana,
                                onToggleFurigana = bookSource::toggleFurigana,
                                furigana = {
                                    com.jerreader.android.ui.JapaneseFuriganaText(
                                        sourceText, graph.offlineDictionary, Modifier.fillMaxWidth()
                                    )
                                },
                                onRevise = { bookSource.begin(sourceText) },
                                alignment = alignment?.takeIf { revision == null }?.asSourceAlignment(),
                                // 语言 (2.9.0): this card's source and target; a book has no 本书都用这个源语言.
                                languages = TranslationCardLanguages(
                                    sourceChoice = cardSourceChoice,
                                    detectedSource = success?.result?.sourceLanguage ?: requestSource,
                                    target = cardTarget,
                                    onChange = { pair -> changeTranslationLanguages(translation, pair) }
                                )
                            )
                        },
                        sourceEditor = revision?.takeIf { editsInCard }?.let { draft ->
                            TranslationSourceEditorState(
                                draft = draft.text,
                                original = draft.original,
                                // Only this once: nothing is kept for the book.
                                remembers = false,
                                isManualEntry = false,
                                language = sourceLanguage,
                                onChange = bookSource::update,
                                onCommit = ::reviseBookTranslationSource,
                                onCancel = bookSource::cancel
                            )
                        },
                        japaneseFuriganaEnabled = interfacePreferences.japaneseFuriganaEnabled,
                        // iOS offers 日语注音 in every phase when the request
                        // reads or writes Japanese.
                        onToggleFurigana = if (
                            (success?.result?.targetLanguage ?: cardTarget) == LanguageCode.JAPANESE
                        ) {
                            { graph.appSettings.updateJapaneseFurigana(!interfacePreferences.japaneseFuriganaEnabled) }
                        } else null,
                        // The translation, with furigana when 日语注音 is on
                        // and it is Japanese; then, with 日语注音 on, the
                        // source's furigana under a hairline (2.2.3: what 更多
                        // opens goes under the translation).
                        translationContent = { success ->
                            if (interfacePreferences.japaneseFuriganaEnabled && success.result.targetLanguage == LanguageCode.JAPANESE)
                                com.jerreader.android.ui.JapaneseFuriganaText(success.result.translatedText, graph.offlineDictionary, Modifier.fillMaxWidth())
                            // 2.6.0: the same ink dot while the text streams in as the comic card (it reads 译文：…).
                            else com.jerreader.shared.ui.TranslationCardText(
                                text = success.result.translatedText,
                                isStreaming = success.isStreaming,
                                language = success.result.targetLanguage,
                                highlights = alignment?.translationHighlights.orEmpty(),
                                waiting = alignment?.waiting == true
                            )
                        },
                        onDismiss = ::dismissTranslation,
                        onRetry = ::retryTranslation,
                        onCopy = ::copyTranslation,
                        onFavorite = { result -> favoriteTranslation(translation, result) },
                        isFavorited = isCurrentTranslationFavorited,
                        isSpeaking = com.jerreader.android.speech.SpeechFeatureAvailability.IS_ENABLED &&
                            graph.speechService.isSpeaking.collectAsState().value &&
                            graph.speechService.speakingText.collectAsState().value == translation.sourceText.trim(),
                        onToggleSpeak = if (com.jerreader.android.speech.SpeechFeatureAvailability.IS_ENABLED) {
                            { toggleSpeakTranslationSource(translation) }
                        } else {
                            null
                        },
                        hasExistingAnnotation = hasExistingAnnotationFor(translation.sourceText),
                        isAddingToVocabulary = isAddingCurrentWordToVocabulary,
                        isInVocabulary = isCurrentWordInVocabulary || lookupTally?.inVocabulary == true,
                        onChangeSourceLanguage = { language -> changeTranslationSourceLanguage(translation, language) },
                        // 更多 › AI 解读 (2.5.0): the lens sheet on 读懂这段;
                        // with no AI set up, 先接入一个 AI 模型 first, then the sheet.
                        onLens = {
                            val aiCard = aiCardOf(translation)
                            if (aiCard != null) {
                                withAIModel(aiCard) { openReadingLens(translation) }
                            } else {
                                openReadingLens(translation)
                            }
                        },
                        // 更多 › 划线与笔记 (2.5.0): the note editor.
                        onAnnotate = if (canAnnotate) ::annotateTranslatedText else null,
                        // 更多 › 查词典 (2.5.0, as iOS): a one-word card's lookup sheet.
                        onLookUpWord = { openContextualLookup(translation) },
                        // A recognised PDF page: 扩展跨页句段 goes by whether the
                        // passage sits on the page's first or last line (2.5.0).
                        pageEdgeOverride = pdfTranslationController?.selectionTouchesPageEdge(),
                        requestContext = pdfTranslationController?.requestContext(),
                        onExpandCrossPage = { expandCrossPageSegment(translation) },
                        onAddToVocabulary = { addTranslatedWordToVocabulary(translation) },
                        isExpandingCrossPage = isExpandingCrossPage,
                        // iOS leaves 扩展跨页句段 out on a passage it already completed.
                        canExpandCrossPage = translation.sourceText != expandedSourceText &&
                            !bookSource.isRevisionResult(translation.sourceText),
                        isRetryCoolingDown = retryCooldownSource == translation.sourceText,
                        onDrag = ::dragFloatingCard,
                        onDraggingChange = { floatingCardDragging = it },
                        onDragEnd = ::finishFloatingCardDrag,
                        // 更多's first row (3.0.0, as iOS): the same slider as the reading settings.
                        menuHeader = { ReaderPaperControls(paperState, quick = true) },
                        selectionEntries = buildList {
                            if (offersActionRow) {
                                if (canAnnotate) add(com.jerreader.shared.ui.TranslationMenuEntry.Action(
                                    "快速划线", com.jerreader.shared.ui.JerreaderIcon.HIGHLIGHTER,
                                    enabled = !hasExistingAnnotationFor(translation.sourceText)
                                ) { highlightTranslatedText(translation.sourceText) })
                                add(com.jerreader.shared.ui.TranslationMenuEntry.Action(
                                    "拷贝原文", com.jerreader.shared.ui.JerreaderIcon.COPY
                                ) {
                                    copyToClipboard(translation.sourceText.trim())
                                    showCardToast("已拷贝")
                                })
                            }
                        },
                        onOpenSettings = ::openTranslationSettings,
                        scrollProbe = scrollProbe,
                        // 上次见 (2.7.0), under 更多 › 其他操作.
                        previousEncounterRow = previousEncounterRowOf(translatedWordTally)
                    )
                }
            } else if (lookup != null) {
                // 2.10.0: a tap on a word opens this window, not the full sheet; 详细 opens the sheet.
                val spokenWord = (lookup as? WordLookupCardState.Success)?.let(::wordWindowSpokenText)
                val saved = wordWindowInVocabulary || lookupWordTally?.inVocabulary == true
                val speaking = spokenWord != null && graph.speechService.isSpeaking.collectAsState().value &&
                    graph.speechService.speakingText.collectAsState().value == spokenWord
                FloatingSurface(cardModifier, paperState.opacity, windowLayout, dragging = floatingCardDragging) {
                    ReaderWordWindowCard(
                        state = lookup,
                        actionsInMenu = actionsInMenu,
                        isInVocabulary = saved,
                        isSpeaking = speaking,
                        onDismiss = ::dismissWordLookup,
                        onSpeak = (lookup as? WordLookupCardState.Success)?.let { success ->
                            { toggleSpeakWordWindow(success) }
                        },
                        onAddToVocabulary = { addWordWindowToVocabulary(lookup) },
                        onDetail = { openWordWindowDetail(lookup) },
                        previousLine = wordWindowPrevious,
                        senseLine = wordWindowSense,
                        isHomograph = wordWindowHomograph,
                        onShowMenu = { wordMenuOpen = true },
                        onDrag = ::dragFloatingCard,
                        onDraggingChange = { floatingCardDragging = it },
                        onDragEnd = ::finishFloatingCardDrag,
                        scrollProbe = scrollProbe
                    )
                }
                if (wordMenuOpen) {
                    ReaderWindowOpacityPanel(
                        state = paperState, area = panelArea,
                        onDismiss = { wordMenuOpen = false }
                    ) { width ->
                        if (actionsInMenu) {
                            WordWindowFooter(
                                phase = ReaderWordWindowPhase.of(lookup),
                                isInVocabulary = saved,
                                isSpeaking = speaking,
                                onSpeak = (lookup as? WordLookupCardState.Success)?.let { success ->
                                    { wordMenuOpen = false; toggleSpeakWordWindow(success) }
                                },
                                onAddToVocabulary = { wordMenuOpen = false; addWordWindowToVocabulary(lookup) },
                                onDetail = { wordMenuOpen = false; openWordWindowDetail(lookup) },
                                menuWidth = width
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * The open AI answer of [card] under the translation (2.1.0 §4–§7; 2.2.3
     * opens it from 更多 › AI 解读 and closes it with 收起).
     */
    @androidx.compose.runtime.Composable
    private fun ReaderAIAnswer(
        card: ReaderAIActions.Card,
        snapshot: ReaderAIActions.Snapshot,
        onSaveGrammar: (String) -> Unit
    ) {
        TranslationAIAnswer(
            state = aiActions.barState(card, snapshot, noteUnavailableReason(card)),
            onCollapse = aiActions::collapse,
            onStop = aiActions::stop,
            onRetry = { aiActions.retry(card) },
            onSaveNote = { title, text -> saveAIResultAsNote(card, title, text) },
            onExpand = ::showAIFullText,
            onShowSource = { source -> showAISource(card.sourceText, source) },
            onAsk = { question -> withAIModel(card) { aiActions.ask(card, question) } },
            onSaveGrammar = onSaveGrammar,
            onInputFocusChanged = ::followUpInputFocused
        )
    }

    /**
     * An action of 更多 › AI 解读 (2.2.3): 查词 opens the lookup sheet; every
     * other action needs a model, and without one it opens 先接入一个 AI 模型
     * instead.
     */
    private fun openAIAnswer(card: ReaderAIActions.Card, action: AIReadingAction) {
        if (action == AIReadingAction.LOOKUP) {
            currentTranslationState?.let(::openContextualLookup)
        } else {
            withAIModel(card) { aiActions.open(card, action) }
        }
    }

    /**
     * Runs [run] now with a model set up; otherwise opens 先接入一个 AI 模型,
     * and once a model is set up from it runs it, as on iOS, if [card] is
     * still the one shown.
     */
    private fun withAIModel(card: ReaderAIActions.Card, run: () -> Unit) {
        if (graph.translationSettings.isAIFeatureConfigured()) {
            run()
        } else {
            showAISetupSheet(onReady = {
                if (aiCardOf(currentTranslationState) == card) run()
            })
        }
    }

    /** 3.0.0 SPEC 9.8: back to the automatic window, its size and its place together. */
    private fun forgetWindowSize() {
        if (userWindow.size == null) return
        userWindow.clear()
        cardDragX = 0f
        cardDragY = 0f
    }

    /**
     * Moves the card with the reader's finger, starting from where it really
     * is and stopping at the safe area. The old limit was a share of the
     * screen either way, which let the header and its drag handle leave the
     * screen with no way to bring the card back (GitHub issue #2).
     */
    private fun dragFloatingCard(dx: Float, dy: Float) {
        val placement = floatingCardPlacement
        val restX = placement.originX + popupAvoidanceX
        val restY = placement.originY + popupAvoidanceY
        val x = (restX + cardDragX).coerceIn(placement.minX, placement.maxX)
        val y = (restY + cardDragY).coerceIn(placement.minY, placement.maxY)
        cardDragX = (x + dx).coerceIn(placement.minX, placement.maxX) - restX
        cardDragY = (y + dy).coerceIn(placement.minY, placement.maxY) - restY
    }

    /**
     * The finger let go of the header after a drag: a fast enough throw, or a
     * drag past 40% of the window's own width or height, closes the window
     * (2.10.0 SPEC 2.4, [ReaderWindowDismissal] as iOS). The numbers are dp and
     * dp per second.
     */
    private fun finishFloatingCardDrag(dragX: Float, dragY: Float, velocityX: Float, velocityY: Float) {
        val density = interfaceDensity
        val dismisses = com.jerreader.shared.library.ReaderWindowDismissal.shouldDismiss(
            dragX = dragX.toDouble(),
            dragY = dragY.toDouble(),
            velocityX = velocityX.toDouble(),
            velocityY = velocityY.toDouble(),
            windowWidth = (floatingCardSizePx.first / density).toDouble(),
            windowHeight = (floatingCardSizePx.second / density).toDouble()
        )
        if (dismisses) closeReaderWindow()
    }

    /**
     * The paper under the floating cards, after iOS `ReaderTranslationOverlay`:
     * radius 20, a 0.75dp `line` hairline, an e3 shadow on light paper only and
     * none while the card is dragged, and a single reveal when it appears. The
     * reveal and the shadow sit after [modifier], so the frame that places the
     * card (and that the tests read) never moves with them. 2.6.0: the frame
     * both readers share ([TranslationCardSurface]): on dark, the raised
     * paper with a white 8% edge.
     */
    @androidx.compose.runtime.Composable
    private fun FloatingSurface(
        modifier: Modifier,
        opacity: Double,
        windowLayout: ReaderWindowLayoutState,
        dragging: Boolean = false,
        content: @androidx.compose.runtime.Composable () -> Unit
    ) {
        // 2.10.0 窗口不透明度: the paper's share over the page, the text always opaque.
        com.jerreader.shared.ui.TranslationCardSurface(
            modifier = modifier,
            dragging = dragging || userWindow.resizing,
            sized = userWindow.shown,
            corners = {
                ReaderWindowCorners(
                    userSize = userWindow,
                    window = windowLayout,
                    onMoved = { x, y ->
                        floatingCardPlacement.originX = x
                        floatingCardPlacement.originY = y
                        cardDragX = 0f
                        cardDragY = 0f
                    },
                    onReset = {
                        cardDragX = 0f
                        cardDragY = 0f
                    }
                )
            },
            windowOpacity = opacity, blurLevel = 0,
            origin = ::readerWindowOrigin,
            content = content
        )
    }

    /** The tapped character in the floating layers' content (px), null when nothing is anchored. */
    private fun readerWindowOrigin(): Offset? {
        if (!hasSelectionAnchor) return null
        val box = focusRectPx ?: RectF(
            minOf(anchorLeftPx, anchorRightPx).toFloat(), minOf(anchorTopPx, anchorBottomPx).toFloat(),
            maxOf(anchorLeftPx, anchorRightPx).toFloat(), maxOf(anchorTopPx, anchorBottomPx).toFloat()
        )
        // A PDF tap is in its view's pixels, an EPUB tap in the page's CSS pixels.
        val scale = if (pdfPublicationOpen) 1f else resources.displayMetrics.density
        val tap = if (pdfPublicationOpen) pdfTranslationController?.focusPoint()
            else tapTranslationController?.focusPoint()
        val x = tap?.let { it.x * scale + readerContentLeftPx } ?: box.centerX()
        val y = tap?.let { it.y * scale + readerContentTopPx } ?: box.centerY()
        return Offset(x.coerceIn(box.left, box.right), y.coerceIn(box.top, box.bottom))
    }

    /** Before a window goes: what draws its paper back into the character, or fades it where it is. */
    private fun beginWindowClosing(intoCharacter: Boolean) {
        val frame = windowFramePx ?: return
        windowFramePx = null
        if (floatingLayer?.visibility != View.VISIBLE) return
        closingWindow = com.jerreader.shared.ui.ReaderWindowClosing(
            androidx.compose.ui.geometry.Rect(frame.left, frame.top, frame.right, frame.bottom),
            if (intoCharacter) readerWindowOrigin() else null
        )
    }

    /** 减弱动态效果 (2.6.0): the system's animations are off, as the comic reader reads it. */
    private fun systemReducesMotion(): Boolean =
        android.provider.Settings.Global.getFloat(
            contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f

    /** Anchors the floating card to the current selection, or to the tap point. */
    private fun updateFloatingAnchor() {
        lifecycleScope.launch {
            if (hasSelectionAnchor) return@launch
            val rect = navigator?.currentSelection()?.rect
            val density = resources.displayMetrics.density
            if (rect != null) {
                // Readium reports this rect in navigator coordinates: it adds
                // its own page padding, unlike the page script's rects.
                val offset = offsetInOverlay(navigator?.publicationView)
                anchorTopPx = (offset[1] + rect.top).toInt()
                anchorBottomPx = (offset[1] + rect.bottom).toInt()
                anchorLeftPx = (offset[0] + rect.left).toInt()
                anchorRightPx = (offset[0] + rect.right).toInt()
                return@launch
            }
            val epubPoint = tapTranslationController?.focusPoint()
            val pdfPoint = pdfTranslationController?.focusPoint()
            if (epubPoint != null) {
                // Readium hands taps over in the page WebView's own pixels.
                val offset = offsetInOverlay(visibleEpubWebView() ?: navigator?.publicationView)
                val x = epubPoint.x * density + offset[0]
                val y = epubPoint.y * density + offset[1]
                anchorLeftPx = x.toInt()
                anchorRightPx = x.toInt()
                anchorTopPx = (y - 12 * density).toInt()
                anchorBottomPx = (y + 12 * density).toInt()
            } else if (pdfPoint != null) {
                val offset = offsetInOverlay(pdfNavigator?.publicationView)
                val x = pdfPoint.x + offset[0]
                val y = pdfPoint.y + offset[1]
                anchorLeftPx = x.toInt()
                anchorRightPx = x.toInt()
                anchorTopPx = (y - 12 * density).toInt()
                anchorBottomPx = (y + 12 * density).toInt()
            }
        }
    }

    /**
     * Where [view] sits in the floating layers' content, which starts inside
     * their system-bar padding.
     */
    private fun offsetInOverlay(view: View?): IntArray {
        val result = IntArray(2)
        val target = view ?: return result
        val layer = highlightLayer ?: floatingLayer ?: return result
        val viewLocation = IntArray(2)
        val layerLocation = IntArray(2)
        target.getLocationInWindow(viewLocation)
        layer.getLocationInWindow(layerLocation)
        result[0] = viewLocation[0] - layerLocation[0] - layer.paddingLeft
        result[1] = viewLocation[1] - layerLocation[1] - layer.paddingTop
        return result
    }

    /**
     * The WebView of the page on screen. Readium insets each page inside the
     * navigator by its vertical padding, and the page script measures from
     * the WebView, so script rects and tap points are placed from here.
     */
    private fun visibleEpubWebView(): View? {
        val root = navigator?.publicationView ?: return null
        val rootLocation = IntArray(2)
        root.getLocationInWindow(rootLocation)
        val centreX = rootLocation[0] + root.width / 2
        var found: View? = null
        fun visit(view: View) {
            if (found != null) return
            if (view is android.webkit.WebView) {
                if (view.isShown && view.width > 0) {
                    val location = IntArray(2)
                    view.getLocationInWindow(location)
                    if (centreX >= location[0] && centreX < location[0] + view.width) found = view
                }
                return
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        visit(root)
        return found
    }

    /**
     * iOS puts the bars away when a card opens; in the standard layout they
     * stay regardless, so only the immersive one changes.
     */
    private fun hideControlsForCard() {
        if (layoutMode == ReaderLayoutMode.IMMERSIVE) cancelChromeAutoHide()
        setControlsVisible(false)
    }

    private fun setFloatingLayerVisible(visible: Boolean) {
        if (!visible) floatingCardDragging = false
        floatingLayer?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** Clears cards without touching the always-visible PDF highlight layer. */
    private fun clearTransientCardPresentation() {
        windowTrigger = null
        currentTranslationState = null
        currentTranslationLocatorJson = null
        currentWordLookupState = null
        hasSelectionAnchor = false
        isExpandingCrossPage = false
        userWindow.clear()
        cardDragX = 0f
        cardDragY = 0f
        popupAvoidanceX = 0f
        popupAvoidanceY = 0f
        forgetTranslationCardAI()
        cardLanguagePick = null
        lookupTally = null
        setFloatingLayerVisible(false)
    }

    private fun dismissTranslation() {
        if (currentTranslationState != null) beginWindowClosing(intoCharacter = true)
        windowTrigger = null
        if (currentTranslationState != null) readerTapGate?.noteWindowClosed()
        graph.speechService.stop()
        selectionRects = emptyList()
        hasSelectionAnchor = false
        tapTranslationController?.clearSelection()
        pdfTranslationController?.clearSelection()
        currentTranslationState = null
        currentTranslationLocatorJson = null
        isCurrentTranslationFavorited = false
        isAddingCurrentWordToVocabulary = false
        isCurrentWordInVocabulary = false
        popupAvoidanceX = 0f
        popupAvoidanceY = 0f
        forgetTranslationCardAI()
        // 原文 closes with the card (注音 stays for this reading); what was typed is kept per passage.
        bookSource.reset()
        cardLanguagePick = null
        // Where the reader dragged this card says nothing about the next one.
        if (currentWordLookupState == null) {
            userWindow.clear()
            cardDragX = 0f
            cardDragY = 0f
            lookupTally = null
        }
        setFloatingLayerVisible(currentWordLookupState != null)
    }

    /**
     * The translation card closed: its AI answers go, a request still being
     * written is dropped, and the keyboard of 追问 no longer holds the page.
     */
    private fun forgetTranslationCardAI() {
        aiActions.reset()
        expandedSourceText = null
        recordedTranslationWord = null
        translationCountedLookupKey = null
        followUpInputFocused(false)
    }

    /**
     * The 追问 field has the keyboard (2.1.0 §5). The window must not resize
     * meanwhile: a new page size lays the chapter out again, and the locator
     * that follows closes the card. From Android 11 the keyboard's height
     * still reaches the floating layer, which lifts the card above it; before
     * that the window pans to keep the field in view.
     */
    private fun followUpInputFocused(focused: Boolean) {
        followUpFieldFocused = focused
        holdCardAboveKeyboard(focused || sourceEditInCard)
    }

    /**
     * 修订 in the card's 原文 section is typed into the way 追问 is: the
     * window does not resize and the card keeps above the keyboard. The
     * dialog fallback has its own window and needs none of it.
     */
    private fun sourceEditInCardChanged(editing: Boolean) {
        sourceEditInCard = editing
        holdCardAboveKeyboard(editing || followUpFieldFocused)
    }

    private fun holdCardAboveKeyboard(focused: Boolean) {
        if (aiInputFocused == focused) return
        aiInputFocused = focused
        val mask = WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        val mode = window.attributes.softInputMode
        if (focused) {
            restingSoftInputAdjust = mode and mask
            val still = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            } else {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            }
            window.setSoftInputMode((mode and mask.inv()) or still)
        } else {
            val resting = restingSoftInputAdjust ?: return
            restingSoftInputAdjust = null
            window.setSoftInputMode((mode and mask.inv()) or resting)
        }
    }

    private fun resetTransientReaderState() {
        if (isReaderWindowOpen()) beginWindowClosing(intoCharacter = false)
        pdfTranslateMenu = null
        selectionRects = emptyList()
        hasSelectionAnchor = false
        tapTranslationController?.clearSelection()
        pdfTranslationController?.clearSelection()
        wordInteractionController?.clearSelection()
        currentTranslationState = null
        currentTranslationLocatorJson = null
        currentWordLookupState = null
        isExpandingCrossPage = false
        userWindow.clear()
        cardDragX = 0f
        cardDragY = 0f
        popupAvoidanceX = 0f
        popupAvoidanceY = 0f
        forgetTranslationCardAI()
        bookSource.reset()
        cardLanguagePick = null
        lookupTally = null
        setFloatingLayerVisible(false)
    }

    // The app uses the platform logger and does not ship a Timber dependency.
    @android.annotation.SuppressLint("LogNotTimber")
    private fun recordReadingQuery() {
        val id = book?.id ?: return
        lifecycleScope.launch {
            try { graph.repository.recordReadingQuery(id) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { android.util.Log.w("Jerreader", "Reading query statistics could not be saved") }
        }
    }

    private fun showWordLookup(state: WordLookupCardState) {
        if (state is WordLookupCardState.Loading) {
            recordReadingQuery()
            // Every lookup the controller starts is a window of its own.
            wordWindowSerial += 1
            wordWindowCountedKey = null
            wordWindowInVocabulary = false
            resetWordWindowExtras()
            // Another word starts with the automatic window.
            forgetWindowSize()
        }
        hideControlsForCard()
        // The window counts its word once, when the local dictionary has it; a word it does not
        // have counts nothing here, the sheet 详细 opens counts it itself.
        if (state is WordLookupCardState.Success &&
            wordWindowLedger.claimLookup(ReaderWordWindowPhase.of(state), wordWindowSerial)
        ) {
            wordWindowCountedKey = LearningRecordRepository.wordKey(state.explanation)
            recordReaderLookup(state.explanation)
            scheduleSenseFollow(state.explanation)
        }
        popupAvoidanceX = 0f
        popupAvoidanceY = 0f
        // A new card starts at its own place. The answer arriving for a card
        // already on screen must not undo the reader's drag, so only the
        // first state of a lookup resets it.
        if (currentWordLookupState == null && currentTranslationState == null) {
            cardDragX = 0f
            cardDragY = 0f
        }
        currentWordLookupState = state
        setFloatingLayerVisible(true)
        updateFloatingAnchor()
    }

    /**
     * A short tap (or the selection menu's 查词) writes the learning record
     * as soon as the dictionary answers, with the tapped sentence, the same
     * as the iOS contextual lookup. The companion's confusion map reads these.
     */
    private fun recordReaderLookup(explanation: WordExplanation) {
        val key = LearningRecordRepository.wordKey(explanation)
        val serial = wordWindowSerial
        lifecycleScope.launch {
            try {
                lookupTally = recordLookupTally(
                    explanation, explanation.surfaceForm,
                    encounter = bookEncounter(explanation.sentenceContext, null, explanation.surfaceForm)
                )
                recordedReaderLookupKey = key
                loadWordWindowExtras(key, explanation, serial)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                android.util.Log.w("Jerreader", "Reader word lookup could not be recorded")
            }
        }
    }

    /**
     * 上次：意思 · 原句 and 中日同形异义 of the window's word, read once its lookup is written (2.10.0 R3 第一组补齐).
     * A failure only loses them.
     */
    private suspend fun loadWordWindowExtras(key: String, explanation: WordExplanation, serial: Long) {
        var previous: String? = null
        var homograph = false
        try {
            graph.learningRecords.lookupRecord(key)?.let { record ->
                previous = WordWindowExtras.previousLine(record, graph.learningRecords.encounters(key), explanation.sentenceContext)
            }
            homograph = graph.database.learningAiDao().isHomographByLookupKey(key) == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Only the extras are lost.
        }
        if (serial != wordWindowSerial) return
        wordWindowPrevious = previous
        wordWindowHomograph = homograph
    }

    /**
     * 本句义: about a second after the card shows its answer, one plain-text call says what the word means in this
     * sentence ([com.jerreader.android.learning.WordSenseFollower] holds the gates: not in 安静, not past the day's
     * cap, AI set up). A failure shows nothing.
     */
    private fun scheduleSenseFollow(explanation: WordExplanation) {
        senseFollowJob?.cancel()
        senseFollowJob = null
        val word = explanation.surfaceForm.trim()
        val sentence = explanation.sentenceContext?.trim().orEmpty()
        if (word.isEmpty() || sentence.isEmpty() || sentence == word) return
        val cacheKey = SenseFollowRules.cacheKey(word, sentence)
        senseFollowCache[cacheKey]?.let { wordWindowSense = it; return }
        val serial = wordWindowSerial
        val follower = graph.wordSenseFollower
        val permission = follower.permission() ?: return
        senseFollowJob = lifecycleScope.launch {
            delay(SenseFollowRules.DELAY_MS)
            if (serial != wordWindowSerial) return@launch
            val sense = try {
                follower.follow(word, sentence, permission)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return@launch
            if (serial != wordWindowSerial || currentWordLookupState == null) return@launch
            senseFollowCache[cacheKey] = sense
            wordWindowSense = sense
        }
    }

    private fun resetWordWindowExtras() {
        senseFollowJob?.cancel()
        senseFollowJob = null
        wordWindowPrevious = null
        wordWindowSense = null
        wordWindowHomograph = false
    }

    /** A word window answer arriving as a real one does (2.10.0 R3 device tests). */
    internal fun showWordLookupForTesting(state: WordLookupCardState) {
        check(com.jerreader.android.BuildConfig.DEBUG)
        showWordLookup(state)
    }

    /**
     * The lookup sheet's record of [value] (2.1.0 §8): not counted a second
     * time when the card of the same word already counted it; once written,
     * later records from the sheet count as usual.
     */
    private suspend fun recordSheetLookup(value: WordExplanation): LearningRecordRepository.RecordedLookup {
        val cardKey = translationCountedLookupKey.takeIf { lookupSheetFromTranslationCard }
        val counted = LearningRecordRepository.sheetLookupCounts(value, cardKey)
        // Not counted again: the sheet shows the card's own line, with its 上次, as on iOS.
        val cardHint = (lookupTally?.takeIf { it.key == cardKey }
            ?: wordWindowDetailTally?.takeIf { it.key == cardKey })?.hint
        val recorded = graph.learningRecords.recordLookupWithFeedback(
            value, book?.id, book?.title, counted = counted,
            encounter = if (counted) bookEncounter(value.sentenceContext, null, value.surfaceForm) else null
        )
        lookupSheetFromTranslationCard = false
        return if (counted) recorded else recorded.copy(countHint = cardHint)
    }

    /**
     * Records one lookup of [explanation] and works out 第 N 次查 · 上次 …
     * (2.1.0 §8), with the comic reader's card through the same repository call.
     */
    private suspend fun recordLookupTally(
        explanation: WordExplanation,
        word: String,
        favorite: Boolean = false,
        encounter: EncounterInput? = null
    ): LookupTally {
        val counted = graph.learningRecords.recordCountedLookup(
            explanation = explanation,
            sourceBookId = book?.id,
            sourceBookTitle = book?.title,
            favorite = favorite,
            encounter = encounter
        )
        return LookupTally(
            key = counted.key,
            word = word,
            count = counted.count,
            hint = counted.hint,
            inVocabulary = counted.isFavorite,
            previous = previousEncounterOf(counted.key, encounter)
        )
    }

    /**
     * 上次见 (2.7.0): the word's newest place other than [own], the one just
     * written for this card; read after that write. Failing only loses the line.
     */
    private suspend fun previousEncounterOf(key: String, own: EncounterInput?): PreviousEncounterLine? = try {
        PreviousEncounterLine.of(
            graph.learningRecords.encounters(key),
            own?.let { PreviousEncounterLine.ownKey(key, it.bookId, it.pageIndex, it.sentence) }
        )
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /** The 上次见 line of a word card: a tap opens the word's detail over the page. */
    @androidx.compose.runtime.Composable
    private fun previousEncounterRowOf(tally: LookupTally?): (@androidx.compose.runtime.Composable () -> Unit)? {
        val line = tally?.previous ?: return null
        return {
            val crop = androidx.compose.runtime.remember(line.cropFileName) {
                graph.learningRecords.cropFile(line.cropFileName)
            }
            PreviousEncounterRow(line = line, cropFile = crop, onClick = { openLearningWord(line.lookupKey) })
        }
    }

    /** 上次见 opens 词条详情 as a large sheet over the page, as iOS does. */
    private fun openLearningWord(lookupKey: String) {
        val dialog = ComponentDialog(this)
        dialog.setContentView(dialogComposeView {
            ReaderTheme {
                com.jerreader.shared.ui.JerreaderSheet(
                    title = "词条详情",
                    onDismiss = { dialog.dismiss() },
                    allowMedium = false,
                    modifier = Modifier.imePadding()
                ) {
                    PreviousEncounterWordDetail(graph, lookupKey)
                }
            }
        })
        showFullScreenDialog(dialog)
    }

    /** A window as tall as the screen for a [com.jerreader.shared.ui.JerreaderSheet], dimmed as iOS dims. */
    private fun showFullScreenDialog(dialog: Dialog) {
        clearDialogWindow(dialog)
        dialog.setOnShowListener {
            clearDialogWindow(dialog)
            dialog.window?.let { window ->
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                window.setDimAmount(0.20f)
            }
        }
        dialog.show()
    }

    /** Where a word was met in this book (2.7.0 spec 2.1): [sentence], the card's [translation] and the page's locator. */
    private fun bookEncounter(sentence: String?, translation: String?, surface: String?): EncounterInput = EncounterInput(
        bookId = book?.id,
        bookTitle = book?.title,
        sentence = sentence?.trim()?.takeIf { it.isNotEmpty() },
        translation = translation,
        surface = surface?.trim()?.takeIf { it.isNotEmpty() },
        locatorJson = currentTranslationLocatorJson?.takeIf { currentTranslationState != null } ?: latestLocatorJson
    )

    /**
     * A translation card of a single word counts as one lookup of it, once
     * per card however often it redraws (2.1.0 §8). The record keeps the
     * dictionary entry, as 加入生词本 does; without one nothing is counted.
     */
    private fun recordTranslatedWord(state: TranslationCardState.Success) {
        val word = state.sourceText.trim()
        if (!word.isSingleWord(translationSourceLanguage(state)) || recordedTranslationWord == word) return
        if (translatedWordCountDeferred?.first == word) return
        recordedTranslationWord = word
        val deferred = kotlinx.coroutines.CompletableDeferred<LookupTally?>()
        translatedWordCountDeferred = word to deferred
        val language = translationSourceLanguage(state) ?: LanguageCode.ENGLISH
        // The card's sentence goes with the word (2.7.0): the dictionary reads it, and the encounter keeps it.
        val sentence = LearningRecordRepository.sentenceAround(word, state.context, language)
        // A single-word translation is not a translation of the surrounding sentence.
        val encounter = bookEncounter(sentence, null, word)
        lifecycleScope.launch {
            try {
                val explanation = withContext(Dispatchers.IO) {
                    graph.localLexicalLookupService.lookup(
                        word = word,
                        sentenceContext = sentence,
                        language = language,
                        candidates = emptyList()
                    )
                }
                val tally = recordLookupTally(explanation, word, encounter = encounter)
                deferred.complete(tally)
                if (currentTranslationState?.sourceText?.trim() == word) {
                    lookupTally = tally
                    translationCountedLookupKey = tally.key
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                deferred.complete(null)
                throw e
            } catch (_: Exception) {
                deferred.complete(null)
                android.util.Log.w("Jerreader", "Translated word lookup could not be recorded")
            }
        }
    }

    private fun showTranslation(state: TranslationCardState) {
        if (state is TranslationCardState.Loading) recordReadingQuery()
        hideControlsForCard()
        // A translation still arriving (2.1.0) stays one card: where the
        // reader dragged it holds until the whole text is in.
        val previous = currentTranslationState
        // New taps invalidate the old presentation first. A loading card owns
        // its manual offset even before the first chunk or a non-streaming reply.
        val samePassage = previous != null && previous.sourceText == state.sourceText
        // 2.10.0: while a selection's handles are dragged the window keeps the
        // place the reader gave it (ReaderWindowFollow, as iOS).
        val trigger = if (pdfPublicationOpen) ReaderWindowTrigger.TAP
            else tapTranslationController?.trigger ?: ReaderWindowTrigger.TAP
        val keepsPlace = ReaderWindowFollow.keepsManualPosition(
            previous = if (previous != null) windowTrigger else null,
            next = trigger
        )
        windowTrigger = trigger
        if (!samePassage && !keepsPlace) {
            userWindow.clear()
            cardDragX = 0f
            cardDragY = 0f
            popupAvoidanceX = 0f
            popupAvoidanceY = 0f
        }
        // Another sentence, or this one asked again: the chips start over. A
        // word translated again on the same card is still one lookup.
        if (state is TranslationCardState.Loading || previous?.sourceText != state.sourceText) aiActions.reset()
        if (previous?.sourceText != state.sourceText) {
            graph.speechService.stop()
            isCurrentTranslationFavorited = false
            isAddingCurrentWordToVocabulary = false
            isCurrentWordInVocabulary = false
            recordedTranslationWord = null
            translationCountedLookupKey = null
            translatedWordCountDeferred = null
        }
        // Only the passage 扩展跨页句段 made has no selection of its own.
        if (state.sourceText != expandedSourceText) expandedSourceText = null
        // Another passage opens with 原文 closed; the card 重新翻译 made keeps it.
        bookSource.onCardShown(previous?.sourceText, state.sourceText)
        // Another passage (not the typed text 重新翻译 sent) starts with the settings' pair again.
        if (previous?.sourceText != state.sourceText && !bookSource.isRevisionResult(state.sourceText)) {
            cardLanguagePick = null
        }
        currentTranslationState = state
        // In continuous PDF mode the sentence can be on an adjacent page.
        currentTranslationLocatorJson = pdfSelectionLocator()?.toJSON()?.toString() ?: latestLocatorJson
        setFloatingLayerVisible(true)
        updateFloatingAnchor()
        if (state is TranslationCardState.Success && !state.isStreaming) {
            recordTranslatedWord(state)
            refreshTranslationFavoriteState(state)
        }
    }

    private fun refreshTranslationFavoriteState(state: TranslationCardState.Success) {
        val sourceText = state.sourceText
        val result = state.result
        lifecycleScope.launch {
            val saved = runCatching {
                graph.learningRecords.isTranslationFavorited(sourceText, result, book?.id)
            }.getOrDefault(false)
            if (currentTranslationState?.sourceText == sourceText) {
                isCurrentTranslationFavorited = saved
            }
        }
    }

    private fun toggleSpeakTranslationSource(state: TranslationCardState) {
        val text = state.sourceText.trim()
        if (text.isEmpty()) return
        if (graph.speechService.isSpeaking.value && graph.speechService.speakingText.value == text) {
            graph.speechService.stop()
            return
        }
        val language = translationSourceLanguage(state) ?: currentBookLanguage() ?: LanguageCode.JAPANESE
        lifecycleScope.launch {
            try {
                graph.speechService.speak(text, language)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // iOS tells a failed reading in an alert.
                readerAlertMessage = e.message ?: "无法朗读，请检查系统语音。"
            }
        }
    }

    private fun hasExistingAnnotationFor(text: String): Boolean {
        val normalized = text.trim()
        if (normalized.isEmpty()) return false
        return annotations.any { it.selectedText.trim() == normalized }
    }

    private fun highlightTranslatedText(text: String) {
        val existing = annotations.firstOrNull { it.selectedText.trim() == text.trim() }
        if (existing != null) {
            annotateTranslatedText(text)
            return
        }
        val pageLocator = pdfSelectionLocator() ?: latestLocator ?: run {
            readerAlertMessage = HIGHLIGHT_INVALID_SELECTION
            return
        }
        val geometryJson = pdfTranslationController?.selectionGeometry()?.let { geometry ->
            JSONArray().put(
                JSONObject()
                    .put("x", geometry.left)
                    .put("y", geometry.top)
                    .put("w", geometry.width())
                    .put("h", geometry.height())
            ).toString()
        }
        lifecycleScope.launch {
            val selected = if (pdfPublicationOpen) {
                null
            } else {
                navigator?.currentSelection()?.locator
                    ?.takeIf { !it.text.highlight.isNullOrBlank() }
            }
            val draft = annotationDraft(
                text = text,
                locator = selected ?: pageLocator,
                otherTexts = listOfNotNull(selected?.text?.highlight),
                geometryJson = geometryJson
            )
            saveAnnotation(draft, note = "", color = draft.color, failure = HIGHLIGHT_SAVE_FAILED) { showCardToast("已划线") }
        }
    }

    /** 更多's source languages after a failure: the 语言 row's change, asked again past the cache. */
    internal fun changeTranslationSourceLanguage(state: TranslationCardState, language: LanguageCode?) {
        changeTranslationLanguages(state, TranslationLanguagePair(language, currentCardTarget()), ignoreCache = true)
    }

    /** The language this card translates into now: its pick, else the settings'. */
    private fun currentCardTarget(): LanguageCode =
        activeLanguagePick()?.target ?: graph.translationSettings.preferences.value.targetLanguage

    /** The pick of the 语言 row while the request on screen is the one it sent, else null. */
    private fun activeLanguagePick(): CardLanguagePick? {
        val request = pdfTranslationController?.activeRequest ?: tapTranslationController?.activeRequest ?: return null
        return cardLanguagePick?.takeIf { it.requestSource == request.sourceLanguage && it.target == request.targetLanguage }
    }

    /** The book and the place the reader is at, for 读过的句子 (2.10.0); null before a book is open. */
    private fun currentReadingOrigin(): com.jerreader.shared.translation.ReadingOrigin? {
        val open = book ?: return null
        return com.jerreader.shared.translation.ReadingOrigin(
            bookId = open.id,
            bookTitle = open.title,
            sourceKind = com.jerreader.shared.translation.ReadingOrigin.SOURCE_KIND_BOOK,
            origin = com.jerreader.shared.translation.ReadingOrigin.ORIGIN_CARD,
            locatorJson = (pdfSelectionLocator() ?: latestLocator)?.toJSON()?.toString()
        )
    }

    /**
     * 语言 in the card's 原文 (2.9.0): this card's passage is translated again
     * between [pair] (a null source is 自动: the settings' way, the book's
     * language when it has one). The answer is cached under the new pair as
     * any other; the retry button asks for the same pair again.
     */
    private fun changeTranslationLanguages(
        state: TranslationCardState,
        pair: TranslationLanguagePair,
        ignoreCache: Boolean = false
    ) {
        val requestSource = pair.source ?: currentBookLanguage()
        cardLanguagePick = CardLanguagePick(pair.source, requestSource, pair.target)
        val request = TranslationRequest(
            text = state.sourceText,
            sourceLanguage = requestSource,
            targetLanguage = pair.target,
            context = (state as? TranslationCardState.Success)?.context,
            ignoreCache = ignoreCache
        )
        lifecycleScope.launch {
            val pdfController = pdfTranslationController
            val epubController = tapTranslationController
            if (pdfController != null) {
                pdfController.translateOnSelection(request)
            } else {
                epubController?.translateExpanded(request)
            }
        }
    }


    /**
     * 原文 › 修订 › 重新翻译 on the book card: translates the typed text ([BookSourceRevisionState.commit]) as the
     * card's passage, asked as 更多's source language change asks, through the
     * same controller that showed the card. It is only this once: nothing is
     * kept for the book, the card shows the typed text as its 原文 and, with no
     * selection of its own, offers no 划线与笔记 ([canAnnotateTranslation]).
     * The 原文 section stays open on it.
     */
    private fun reviseBookTranslationSource() {
        val state = currentTranslationState ?: return
        val edited = bookSource.commit() ?: return
        if (edited == state.sourceText.trim()) return
        val preferences = graph.translationSettings.preferences.value
        val success = state as? TranslationCardState.Success
        // The card's own pair (2.9.0), if its 语言 row changed it, holds for the typed text.
        val target = currentCardTarget()
        val request = TranslationRequest(
            text = edited,
            sourceLanguage = success?.result?.sourceLanguage
                ?: preferences.sourceChoice.language ?: currentBookLanguage(),
            targetLanguage = target,
            context = success?.context,
            ignoreCache = false
        )
        cardLanguagePick?.let { pick ->
            if (pick.target == target) cardLanguagePick = CardLanguagePick(pick.choice, request.sourceLanguage, target)
        }
        lifecycleScope.launch {
            val pdfController = pdfTranslationController
            val epubController = tapTranslationController
            if (pdfController != null) {
                pdfController.translateOnSelection(request)
            } else {
                epubController?.translateExpanded(request)
            }
        }
    }

    /**
     * The reader draws its own selection highlight, the way iOS uses a
     * non-interactive UIKit layer. Relying on the WebView's native ::selection
     * paint means the colour cannot follow the reading theme and the drag
     * handles fight with Readium's own gestures.
     */
    private fun updateSelectionHighlight(rects: List<RectF>) {
        applySelectionRects(rects, paints = true)
    }

    /**
     * EPUB paints its own tiles inside the page, where the rects were measured.
     * Painting the same rects again on this layer stacked a second translucent
     * fill and a second outline on top of the first, so the reflowable path only
     * reports geometry for anchoring the card.
     */
    private fun updateSelectionAnchor(rects: List<RectF>) {
        applySelectionRects(rects, paints = false)
    }

    /**
     * The word a tap selected (2.10.0), for the word window to keep clear of: its tiles in the
     * page's pixels, and the one nearest the finger (a vertical word may run over two columns).
     */
    private fun updateWordAnchor(tiles: List<RectF>, focus: RectF?) {
        applySelectionRects(tiles, paints = false, focus = focus)
    }

    private fun applySelectionRects(
        rects: List<RectF>,
        paints: Boolean,
        focus: RectF? = tapTranslationController?.focusRect
    ) {
        // Measure where the page actually sits instead of deriving it from the
        // inset constants; Readium adds its own padding inside the navigator,
        // so a computed offset put the highlight a line off.
        updateReaderContentOffset()
        selectionRects = if (paints) rects else emptyList()
        hasSelectionAnchor = rects.isNotEmpty()
        focusRectPx = focus?.takeIf { rects.isNotEmpty() }?.let {
            RectF(
                readerContentLeftPx + it.left, readerContentTopPx + it.top,
                readerContentLeftPx + it.right, readerContentTopPx + it.bottom
            )
        }
        if (rects.isNotEmpty()) {
            popupAvoidanceX = 0f
            popupAvoidanceY = 0f
            anchorTopPx = (readerContentTopPx + rects.minOf { it.top }).toInt()
            anchorBottomPx = (readerContentTopPx + rects.maxOf { it.bottom }).toInt()
            anchorLeftPx = (readerContentLeftPx + rects.minOf { it.left }).toInt()
            anchorRightPx = (readerContentLeftPx + rects.maxOf { it.right }).toInt()
        }
    }

    private fun updateReaderContentOffset() {
        // EPUB rects come from the page script, measured in the page's
        // WebView; PDF rects are measured in the PDF view itself.
        val contentView = visibleEpubWebView()
            ?: navigator?.publicationView
            ?: pdfNavigator?.publicationView
        val offset = offsetInOverlay(contentView)
        readerContentLeftPx = offset[0]
        readerContentTopPx = offset[1].coerceAtLeast(0)
    }

    @androidx.compose.runtime.Composable
    private fun SelectionHighlightLayer() {
        closingWindow?.let { closing ->
            com.jerreader.shared.ui.ReaderWindowClosingShell(closing) {
                if (closingWindow === closing) closingWindow = null
            }
        }
        val rects = selectionRects
        val persistedRects = pdfAnnotationRects
        if (rects.isEmpty() && persistedRects.isEmpty()) return
        val selectionPalette = ReaderSelectionVisualStyle.palette(currentAppearance)
        val tint = selectionPalette.fillArgb.toComposeColor()
        val stroke = selectionPalette.strokeArgb.toComposeColor()
        val persistedTint = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
        val top = readerContentTopPx.toFloat()
        // 3.0.0 SPEC 9.4: only the sentence a tap just marked spreads its colour and washes the page.
        val effect = pdfTapEffect?.takeIf { it.rects == rects }
        val reduceMotion = com.jerreader.shared.ui.LocalJerreaderReduceMotion.current
        val cells = androidx.compose.runtime.remember(effect) {
            effect?.let { tapped ->
                ReaderTapEffect.cells(
                    tapped.rects.map { androidx.compose.ui.geometry.Rect(it.left, it.top, it.right, it.bottom) },
                    Offset(tapped.tap.x, tapped.tap.y),
                    // As the outline decides: most lines clearly taller than wide.
                    vertical = tapped.rects.count { it.height() > it.width() * 1.5f } * 2 > tapped.rects.size,
                    characters = tapped.characters
                )
            }.orEmpty()
        }
        val end = ReaderTapEffect.durationMillis(cells).toFloat()
        val clock = androidx.compose.runtime.remember(effect) {
            Animatable(if (effect == null || reduceMotion) end else 0f)
        }
        LaunchedEffect(clock) {
            if (clock.value < end) clock.animateTo(end, tween(end.toInt(), easing = LinearEasing))
        }
        val barsTop = if (isChromeVisible) (topChromeHeightPx - systemBarTopPx).coerceAtLeast(0) else 0
        val barsBottom = if (isChromeVisible) (bottomChromeHeightPx - systemBarBottomPx).coerceAtLeast(0) else 0
        Canvas(modifier = Modifier.fillMaxSize()) {
            persistedRects.forEach { mark ->
                val rect = mark.bounds
                drawRoundRect(
                    color = persistedTint,
                    topLeft = Offset(rect.left + readerContentLeftPx, rect.top + top),
                    size = Size(rect.width(), rect.height()),
                    cornerRadius = CornerRadius(4f, 4f)
                )
            }
            // 2.5.0: one block per sentence, stroked once round its outer
            // edge (the same outline as the EPUB page script and iOS), in
            // place of a rounded rectangle per OCR line.
            if (rects.isNotEmpty()) {
                val outline = selectionOutlinePath(
                    rects,
                    density = density,
                    dx = readerContentLeftPx.toFloat(),
                    dy = top
                )
                val elapsed = if (effect == null) end else clock.value
                if (effect != null) {
                    // The rest of the page under 70% of its own white paper, the sentence cut out.
                    val wash = if (reduceMotion) 1f else (elapsed / ReaderTapEffect.DIM_MILLIS).coerceIn(0f, 1f)
                    val washTop = maxOf(effect.page.top + top, barsTop.toFloat())
                    val washBottom = minOf(effect.page.bottom + top, size.height - barsBottom)
                    clipPath(outline, ClipOp.Difference) {
                        drawRect(
                            androidx.compose.ui.graphics.Color.White.copy(alpha = ReaderTapEffect.DIM_ALPHA * wash),
                            Offset(effect.page.left + readerContentLeftPx, washTop),
                            Size(effect.page.width(), (washBottom - washTop).coerceAtLeast(0f))
                        )
                    }
                }
                if (effect != null && elapsed < end) {
                    val local = selectionOutlinePath(rects, density = density)
                    translate(readerContentLeftPx.toFloat(), top) {
                        drawTapSpread(local, cells, elapsed, tint)
                        drawTapRipple(Offset(effect.tap.x, effect.tap.y), elapsed, tint, stroke, 28.dp.toPx())
                    }
                } else {
                    drawPath(outline, tint)
                    drawPath(outline, stroke, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
                }
            }
        }
    }

    private fun Long.toComposeColor(): androidx.compose.ui.graphics.Color {
        return androidx.compose.ui.graphics.Color(
            red = ((this shr 16) and 0xFF).toInt() / 255f,
            green = ((this shr 8) and 0xFF).toInt() / 255f,
            blue = (this and 0xFF).toInt() / 255f,
            alpha = ((this shr 24) and 0xFF).toInt() / 255f
        )
    }

    private fun performTranslationHaptic() {
        // iOS `.success` is a Confirm; CONFIRM needs API 30, older systems keep the click.
        rootView?.performHapticFeedback(
            if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
        )
    }

    private fun retryTranslation() {
        val source = currentTranslationState?.sourceText
        val pdf = pdfTranslationController
        val accepted = if (pdf != null) pdf.retry() else tapTranslationController?.retryManually() ?: false
        // iOS greys 重新翻译 out for the 5 seconds the controllers refuse
        // another manual retry, instead of saying so.
        if (accepted && source != null) startRetryCooldown(source)
    }

    private fun startRetryCooldown(source: String) {
        retryCooldownJob?.cancel()
        retryCooldownSource = source
        retryCooldownJob = lifecycleScope.launch {
            delay(RETRY_COOLDOWN_MILLIS)
            retryCooldownSource = null
        }
    }

    /** iOS `cardAI.showToast`: [text] at the top of the reader for 2 seconds, or [millis]. */
    private fun showCardToast(text: String, millis: Long = CARD_TOAST_MILLIS) {
        cardToastJob?.cancel()
        val toast = ReaderToast(text, (cardToast?.id ?: 0L) + 1)
        cardToast = toast
        cardToastJob = lifecycleScope.launch {
            delay(millis)
            if (cardToast == toast) cardToast = null
        }
    }

    /** iOS adds the word with a real dictionary entry, not just the translation. */
    private fun addTranslatedWordToVocabulary(state: TranslationCardState) {
        val word = state.sourceText.trim()
        if (word.isEmpty() || isAddingCurrentWordToVocabulary || isCurrentWordInVocabulary) return
        isAddingCurrentWordToVocabulary = true
        // The card counts its word once (2.1.0 §8), as on iOS. Its own lookup
        // may still be on its way: wait for it, and if it counted the word,
        // only star that record. A card still being written has not started
        // its lookup, so 加入生词本 is then the card's one lookup.
        val pending = translatedWordCountDeferred?.takeIf { it.first == word }?.second
        val claimed = word.isSingleWord(translationSourceLanguage(state)) && pending == null &&
            recordedTranslationWord != word && lookupTally?.word != word
        val ownDeferred = if (claimed) {
            recordedTranslationWord = word
            kotlinx.coroutines.CompletableDeferred<LookupTally?>().also { translatedWordCountDeferred = word to it }
        } else {
            null
        }
        lifecycleScope.launch {
            try {
                val awaited = pending?.await()
                val tally = awaited ?: lookupTally?.takeIf { it.word == word }
                if (tally != null) {
                    ownDeferred?.complete(tally)
                    graph.learningRecords.setWordFavorite(tally.key, true)
                    if (lookupTally?.key == tally.key) {
                        // The card's hint now carries the word's status (2.7.0).
                        val hint = tally.hint?.takeIf { !tally.inVocabulary }
                            ?.let { graph.learningRecords.hintWithStatus(tally.key, it) } ?: tally.hint
                        lookupTally = tally.copy(inVocabulary = true, hint = hint)
                    }
                    if (currentTranslationState?.sourceText?.trim() == word) isCurrentWordInVocabulary = true
                    readerAlertMessage = vocabularyAddedMessage(word)
                    return@launch
                }
                val language = translationSourceLanguage(state) ?: LanguageCode.ENGLISH
                val sentence = LearningRecordRepository.sentenceAround(
                    word, (state as? TranslationCardState.Success)?.context, language)
                val explanation = runCatching {
                    withContext(Dispatchers.IO) { graph.localLexicalLookupService.lookup(
                        word = word,
                        sentenceContext = sentence,
                        language = language,
                        candidates = emptyList()
                    ) }
                }.getOrNull() ?: finishedTranslation(word)?.let { translation ->
                    // With no dictionary, the card's own translation is the
                    // definition, as on iOS.
                    WordExplanation(
                        surfaceForm = word,
                        lemma = null,
                        reading = null,
                        language = language,
                        partOfSpeech = null,
                        sentenceContext = sentence,
                        definitions = listOf(translation.translatedText),
                        usageNote = "从阅读正文加入；释义来自本次译文。",
                        providerIdentifier = translation.providerIdentifier
                    )
                }
                if (explanation == null) {
                    ownDeferred?.complete(null)
                    if (claimed && translatedWordCountDeferred?.second === ownDeferred) translatedWordCountDeferred = null
                    // Nothing was counted; the card may still count its word.
                    if (claimed && recordedTranslationWord == word) recordedTranslationWord = null
                    readerAlertMessage = VOCABULARY_FAILED
                    return@launch
                }
                val counted = recordLookupTally(
                    explanation, word, favorite = true,
                    encounter = bookEncounter(sentence, null, word)
                )
                ownDeferred?.complete(counted)
                // The card's word is counted now: its 第 N 次查 shows, and its 查词
                // does not count the word again.
                if (recordedTranslationWord == word && currentTranslationState?.sourceText?.trim() == word) {
                    lookupTally = counted
                    translationCountedLookupKey = counted.key
                }
                if (currentTranslationState?.sourceText?.trim() == word) isCurrentWordInVocabulary = true
                readerAlertMessage = vocabularyAddedMessage(word)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ownDeferred?.complete(null)
                readerAlertMessage = VOCABULARY_FAILED
            } finally {
                isAddingCurrentWordToVocabulary = false
            }
        }
    }

    /** The card's whole translation of [word], once it is written. */
    private fun finishedTranslation(word: String): TranslationResult? =
        (currentTranslationState as? TranslationCardState.Success)
            ?.takeIf { !it.isStreaming && it.sourceText.trim() == word }
            ?.result
            ?.takeIf { it.translatedText.isNotBlank() }

    private fun favoriteTranslation(state: TranslationCardState, result: TranslationResult) {
        val willBeFavorite = !isCurrentTranslationFavorited
        val locatorJson = currentTranslationLocatorJson ?: latestLocatorJson
        isCurrentTranslationFavorited = willBeFavorite
        // iOS stars the translation without a message; only a failure is told.
        lifecycleScope.launch {
            try {
                if (willBeFavorite) {
                    graph.learningRecords.saveTranslationFavorite(
                        sourceText = state.sourceText,
                        result = result,
                        bookId = book?.id,
                        bookTitle = book?.title,
                        locatorJson = locatorJson
                    )
                } else {
                    graph.learningRecords.deleteTranslationFavorite(
                        sourceText = state.sourceText,
                        result = result, bookId = book?.id
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                isCurrentTranslationFavorited = !willBeFavorite
                readerAlertMessage = "暂时无法保存译文收藏，请稍后重试。"
            }
        }
    }

    /**
     * 更多 › AI 阅读透镜: the lens sheet on the card's passage, starting with
     * 读懂这段, as iOS `requestContextExplanation(lensMode: .comprehension)`.
     * It asks with the context that went with the translation, as iOS does.
     */
    private fun openReadingLens(translation: TranslationCardState) {
        val success = translation as? TranslationCardState.Success
        readingLens.open(
            ReaderLensExplanation.Passage(
                text = translation.sourceText,
                context = success?.context,
                sourceLanguage = translationSourceLanguage(translation)
            )
        )
        showSheetDialog(
            liveTitle = {
                val state by readingLens.state.collectAsState()
                if (state != null && state?.mode == null) "AI 句子结构分析" else "AI 解读"
            }
        ) {
            val state by readingLens.state.collectAsState()
            val preferences by graph.translationSettings.preferences.collectAsState()
            state?.let { shown ->
                AIReadingLensSheet(
                    state = shown,
                    onSelectMode = readingLens::select,
                    onRetry = readingLens::retry,
                    companionMode = companionMode.takeIf { book != null },
                    onSelectCompanionMode = { mode ->
                        persistCompanionMode(mode)
                        // Asked again: the choice is part of the question.
                        shown.mode?.let(readingLens::select)
                    },
                    saveGrammarNote = { answer ->
                        com.jerreader.android.ui.SaveGrammarNoteButton(
                            draft = com.jerreader.android.data.GrammarNoteEntity(
                                title = com.jerreader.android.data.grammarNoteTitle(answer.focusedText),
                                sentence = answer.focusedText,
                                explanation = answer.explanation,
                                language = (translationSourceLanguage(translation) ?: LanguageCode.JAPANESE).tag,
                                bookId = book?.id,
                                bookTitle = book?.title,
                                locatorJson = currentTranslationLocatorJson ?: latestLocatorJson
                            ),
                            repository = graph.learningRecords
                        )
                    },
                    onAnswered = { if (preferences.translationHapticsEnabled) performTranslationHaptic() }
                )
            }
        }.setOnDismissListener { readingLens.dismiss() }
    }

    private suspend fun readingSignals(): List<ReadingErrorSignal> = try {
        graph.learningRecords.readingErrorSignals()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyList()
    }

    /** Opens 搜索 on [term]; the real-book window test drives it. */
    internal fun searchBookFor(term: String) {
        searchQuery = term
        runSearch()
        openNavigation(1)
    }

    private fun loadCompanionMode(bookId: String): ReadingCompanionMode =
        ReadingCompanionMode.fromStorageId(
            getSharedPreferences(COMPANION_PREFERENCES, MODE_PRIVATE)
                .getString(companionModeKey(bookId), null)
        )

    /** The mode belongs to the book: a novel and an essay collection read differently. */
    private fun persistCompanionMode(mode: ReadingCompanionMode) {
        companionMode = mode
        val bookId = book?.id ?: return
        getSharedPreferences(COMPANION_PREFERENCES, MODE_PRIVATE).edit {
            putString(companionModeKey(bookId), mode.storageId)
        }
    }

    private fun companionModeKey(bookId: String) = "mode_$bookId"

    /**
     * Completes a sentence cut by a screen or page boundary before asking the
     * translation service again. The reader only sends one extra request, and
     * only when it could rebuild a sentence it can confirm locally.
     */
    private fun expandCrossPageSegment(state: TranslationCardState) {
        if (isExpandingCrossPage) return
        isExpandingCrossPage = true
        lifecycleScope.launch {
            try {
                val pdfController = pdfTranslationController
                val epubController = tapTranslationController
                val context = pdfController?.crossPageContext(state.sourceText)
                    ?: epubController?.crossPageContext(state.sourceText)
                val expansion = ReaderCrossPageTranslationResolver.expansion(
                    sourceText = state.sourceText,
                    contextText = context,
                    language = translationSourceLanguage(state)
                )
                if (expansion == null) {
                    // iOS words a PDF's apart: it has no further text to look in.
                    readerAlertMessage = if (pdfController != null) "当前选区附近没有更多可扩展的完整句段。"
                    else "未找到可确认的跨页完整句段，请在页边界附近重新选择。"
                    return@launch
                }
                // The completed passage reaches past the selection, so there
                // is no highlight to keep a note on (2.1.0 §6).
                expandedSourceText = expansion.text
                val preferences = graph.translationSettings.preferences.value
                val request = TranslationRequest(
                    text = expansion.text,
                    sourceLanguage = preferences.sourceChoice.language ?: translationSourceLanguage(state),
                    targetLanguage = preferences.targetLanguage,
                    // A PDF expansion uses nearby pages locally. Send just the resolved sentence.
                    context = if (pdfController != null) null else {
                        com.jerreader.shared.translation.ReaderTranslationContext.around(
                            expansion.text, expansion.contextText
                        )
                    }
                )
                if (pdfController != null) {
                    pdfController.translateExpanded(request)
                } else {
                    epubController?.translateExpanded(request)
                }
            } finally {
                isExpandingCrossPage = false
            }
        }
    }

    private fun annotateTranslatedText(text: String) {
        val pageLocator = pdfSelectionLocator() ?: latestLocator ?: run {
            readerAlertMessage = NOTE_NO_SELECTION
            return
        }
        val geometryJson = pdfTranslationController?.selectionGeometry()?.let { geometry ->
            JSONArray().put(
                JSONObject()
                    .put("x", geometry.left)
                    .put("y", geometry.top)
                    .put("w", geometry.width())
                    .put("h", geometry.height())
            ).toString()
        }
        lifecycleScope.launch {
            // An EPUB note is drawn from the selection's own locator — the
            // sentence and the text around it. The page position alone marks
            // nothing, so a note added from the card was listed under 批注
            // but never underlined on the page, and could not be tapped to
            // edit. The card keeps its selection until it is dismissed, so it
            // is read first.
            val selected = if (pdfPublicationOpen) {
                null
            } else {
                navigator?.currentSelection()?.locator
                    ?.takeIf { !it.text.highlight.isNullOrBlank() }
            }
            dismissTranslation()
            showAnnotationEditor(
                annotationDraft(
                    text = text,
                    locator = selected ?: pageLocator,
                    otherTexts = listOfNotNull(selected?.text?.highlight),
                    geometryJson = geometryJson
                )
            )
        }
    }

    private fun openTranslationSettings() {
        dismissTranslation()
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
    }

    /**
     * 查词 of the translation card, from its menu or its chip: the lookup
     * sheet with the context the translation request sent, or the sentence
     * alone, as iOS opens it (`initialContext`).
     */
    private fun openContextualLookup(translation: TranslationCardState) {
        val context = (translation as? TranslationCardState.Success)?.context ?: translation.sourceText
        lookupSheetFromTranslationCard = true
        lookupSheetFromPage = false
        contextualLookupInput = com.jerreader.android.ui.ContextualLookupInput(
            translation.sourceText, context,
            translationSourceLanguage(translation) ?: LanguageCode.JAPANESE)
    }

    /**
     * 先接入一个 AI 模型 (2.1.0 §7), for an AI action of 更多 › AI 解读 chosen
     * while no AI provider is set up. Signing in happens here, as the plan
     * page does it, or a key is entered on the AI 大模型 page. [onReady] runs
     * once either way leaves an AI model set up.
     */
    private fun showAISetupSheet(onReady: () -> Unit) {
        var busy by mutableStateOf(false)
        var message by mutableStateOf<String?>(null)
        showSheetDialog(
            title = "先接入一个 AI 模型",
            actionLabel = null,
            leadingLabel = "取消",
            canDismiss = { !busy }
        ) { dialog ->
            AISetupSheet(
                busy = busy,
                message = message,
                onSignIn = {
                    if (!busy) lifecycleScope.launch {
                        busy = true
                        message = null
                        try {
                            val notice = com.jerreader.android.ui.ChatGPTPlanActions.signIn(this@ReaderActivity, graph.translationSettings)
                            dialog.dismiss()
                            // iOS shows the sign-in notice as a toast for 4 seconds.
                            showCardToast(notice, millis = SIGN_IN_TOAST_MILLIS)
                            // The signed-in plan answers the chips (2.1.0 §7).
                            if (graph.translationSettings.isAIFeatureConfigured()) onReady()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: com.jerreader.android.translation.chatgptplan.ChatGPTPlanError.Cancelled) {
                            // Closing the sign-in page is not an error.
                        } catch (error: Exception) {
                            message = com.jerreader.android.ui.AIProviderRequests.message(error)
                        } finally {
                            busy = false
                        }
                    }
                },
                onEnterKey = {
                    dialog.dismiss()
                    showAIModelsPage(onClosed = {
                        if (graph.translationSettings.isAIFeatureConfigured()) onReady()
                    })
                }
            )
        }
    }

    /**
     * 填 API Key (2.1.0 §7): the AI 大模型 page that 阅读与翻译 pushes, in a
     * full-screen window over the book, as iOS pushes `AIModelsView` in its
     * sheet. Closing it or going back from it leaves the reader where it was;
     * the reader is not finished. [onClosed] runs once it has gone.
     */
    private fun showAIModelsPage(onClosed: () -> Unit) {
        val dialog = ComponentDialog(this, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.setContentView(dialogComposeView {
            ReaderTheme {
                val requests = androidx.compose.runtime.remember {
                    com.jerreader.android.ui.AIProviderRequests.live(graph.configuredTranslationService)
                }
                com.jerreader.android.ui.AIModelsScreen(
                    store = graph.translationSettings,
                    requests = requests,
                    backTitle = "阅读",
                    onBack = dialog::dismiss
                )
            }
        })
        dialog.window?.let { pageWindow ->
            pageWindow.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            pageWindow.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(pageWindow, false)
            pageWindow.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            fun clearLegacyBarColors() {
                pageWindow.statusBarColor = Color.TRANSPARENT
                pageWindow.navigationBarColor = Color.TRANSPARENT
            }
            clearLegacyBarColors()
            if (Build.VERSION.SDK_INT >= 29) pageWindow.isNavigationBarContrastEnforced = false
            // The page covers the book, so the bars follow the app's light or dark.
            val systemDark = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val dark = graph.appSettings.preferences.value.appearanceMode.isDark(systemDark)
            val pageBars = androidx.core.view.WindowCompat.getInsetsController(pageWindow, pageWindow.decorView)
            pageBars.isAppearanceLightStatusBars = !dark
            pageBars.isAppearanceLightNavigationBars = !dark
            // API 24–25 always draws light navigation icons; keep a grey bar there, as 阅读与翻译 does.
            if (Build.VERSION.SDK_INT < 26 && !dark) {
                @Suppress("DEPRECATION")
                fun keepLegacyNavigationBar() { pageWindow.navigationBarColor = Color.DKGRAY }
                keepLegacyNavigationBar()
            }
        }
        dialog.setOnDismissListener { onClosed() }
        dialog.show()
    }

    /** The sentence the AI actions ask about: a whole translation (2.1.0 §4). */
    private fun aiCardOf(translation: TranslationCardState?): ReaderAIActions.Card? =
        (translation as? TranslationCardState.Success)
            ?.takeIf { !it.isStreaming }
            ?.let { success ->
                ReaderAIActions.Card(
                    sourceText = success.sourceText,
                    translation = success.result.translatedText,
                    context = success.context,
                    sourceLanguage = translationSourceLanguage(success)
                )
            }

    /** 发送给模型的内容 behind a source badge (2.1.0 §6). */
    private fun showAISource(sourceText: String, source: AIAnswerSource) {
        showSheetDialog(title = "发送给模型的内容") {
            AISourceSheet(source = source, sourceText = sourceText)
        }
    }

    /** 展开看全文 of an AI answer. */
    private fun showAIFullText(title: String, text: String) {
        showSheetDialog(title = title) {
            AIFullTextSheet(text = text)
        }
    }

    /**
     * Whether 存为笔记 has a selection to keep the note on (2.1.0 §6): a
     * passage completed across the page, or a PDF tap without an anchor, has
     * none.
     */
    private fun noteUnavailableReason(card: ReaderAIActions.Card): String? =
        if (canAnnotateTranslation(card.sourceText)) null else NOTE_UNAVAILABLE

    /**
     * iOS `canAnnotateCurrentSelection`: 划线, 添加笔记 and 存为笔记 need the
     * selection a note is kept on.
     */
    private fun canAnnotateTranslation(sourceText: String): Boolean =
        // What 原文 › 修订 › 重新翻译 sent is not on the page: no note to keep on it.
        if (bookSource.isRevisionResult(sourceText)) {
            false
        } else if (pdfPublicationOpen) {
            pdfTranslationController?.selectionGeometry() != null
        } else {
            // A long press's window (2.10.0): its selection is Readium's own, and the window sits by
            // Readium's rectangle, so there is no tile anchor; the selection is there all the same.
            (hasSelectionAnchor || windowTrigger == ReaderWindowTrigger.SELECTION) && sourceText != expandedSourceText
        }

    /**
     * 存为笔记 (2.1.0 §6): the answer goes after the note of this selection's
     * highlight, or becomes the note of a new one in the default colour. The
     * selection menu keeps a highlight under its own text and the card's
     * 添加笔记 under the card's passage, so both are looked for.
     */
    private fun saveAIResultAsNote(card: ReaderAIActions.Card, title: String, text: String) {
        val libraryBook = book ?: return
        if (noteUnavailableReason(card) != null) {
            readerAlertMessage = NOTE_INVALID_SELECTION
            return
        }
        lifecycleScope.launch {
            val locator: Locator
            val selectedText: String
            val otherSelectedTexts: List<String>
            var geometryJson: String? = null
            if (pdfPublicationOpen) {
                locator = pdfSelectionLocator() ?: latestLocator ?: return@launch
                selectedText = card.sourceText
                otherSelectedTexts = emptyList()
                geometryJson = pdfTranslationController?.selectionGeometry()?.let { geometry ->
                    JSONArray().put(
                        JSONObject()
                            .put("x", geometry.left)
                            .put("y", geometry.top)
                            .put("w", geometry.width())
                            .put("h", geometry.height())
                    ).toString()
                }
            } else {
                val selected = navigator?.currentSelection()?.locator
                    ?.takeIf { !it.text.highlight.isNullOrBlank() }
                if (selected == null) {
                    readerAlertMessage = NOTE_INVALID_SELECTION
                    return@launch
                }
                locator = selected
                // A new note keeps the card's passage, as iOS does: Readium's
                // highlight text carries the ruby readings (扉とびら).
                selectedText = card.sourceText
                otherSelectedTexts = listOf(selected.text.highlight.orEmpty())
            }
            try {
                graph.readerRecords.appendToAnnotation(
                    bookId = libraryBook.id,
                    bookTitle = libraryBook.title,
                    locatorJson = locator.toJSON().toString(),
                    selectedText = selectedText,
                    title = title,
                    body = text,
                    defaultColor = ReaderAnnotationColor.DEFAULT.id,
                    chapterTitle = currentChapterTitle(locator),
                    progress = locator.locations.totalProgression ?: currentProgress,
                    geometryJson = geometryJson,
                    otherSelectedTexts = otherSelectedTexts
                )
                showCardToast("已存为笔记")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                readerAlertMessage = "笔记没有存好，请再试一次。"
            }
        }
    }

    private fun dismissWordLookup() {
        if (currentWordLookupState != null) {
            beginWindowClosing(intoCharacter = true)
            readerTapGate?.noteWindowClosed()
            graph.speechService.stop()
        }
        wordInteractionController?.clearSelection()
        // A PDF word tap drew its own highlight.
        if (pdfPublicationOpen) pdfTranslationController?.clearSelection()
        currentWordLookupState = null
        resetWordWindowExtras()
        if (currentTranslationState == null) {
            userWindow.clear()
            cardDragX = 0f
            cardDragY = 0f
            lookupTally = null
        }
        setFloatingLayerVisible(currentTranslationState != null)
    }

    /**
     * What 发音 reads on the word window: a Japanese word's reading when the dictionary has one,
     * else the word (an English entry's reading is its phonetics, which a voice cannot say).
     */
    private fun wordWindowSpokenText(success: WordLookupCardState.Success): String {
        val content = ReaderWordWindowContent.of(success.analysis, success.explanation)
        return if (success.explanation.language == LanguageCode.JAPANESE) content.reading ?: content.headword
        else content.headword
    }

    /** 发音 of the word window: speaks it, or stops it while it is speaking. */
    private fun toggleSpeakWordWindow(success: WordLookupCardState.Success) {
        val text = wordWindowSpokenText(success).trim()
        if (text.isEmpty()) return
        if (graph.speechService.isSpeaking.value && graph.speechService.speakingText.value == text) {
            graph.speechService.stop()
            return
        }
        lifecycleScope.launch {
            try {
                graph.speechService.speak(text, success.explanation.language)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                readerAlertMessage = e.message ?: "无法朗读，请检查系统语音。"
            }
        }
    }

    /**
     * 加入生词本 on the word window: the window already counted its lookup when it came up
     * ([wordWindowLedger]), so this only stars that record; if the lookup is not written yet it
     * writes it, starred, which is still one lookup.
     */
    private fun addWordWindowToVocabulary(state: WordLookupCardState) {
        val explanation = (state as? WordLookupCardState.Success)?.explanation ?: return
        if (wordWindowInVocabulary) return
        val key = LearningRecordRepository.wordKey(explanation)
        wordWindowInVocabulary = true
        lifecycleScope.launch {
            try {
                if (recordedReaderLookupKey == key) {
                    graph.learningRecords.setWordFavorite(key, true)
                } else {
                    graph.learningRecords.recordLookup(
                        explanation = explanation,
                        sourceBookId = book?.id,
                        sourceBookTitle = book?.title,
                        favorite = true,
                        encounter = bookEncounter(explanation.sentenceContext, null, explanation.surfaceForm)
                    )
                    recordedReaderLookupKey = key
                }
                lookupTally = lookupTally?.takeIf { it.key == key }?.copy(inVocabulary = true) ?: lookupTally
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                wordWindowInVocabulary = false
                readerAlertMessage = VOCABULARY_FAILED
            }
        }
    }

    /**
     * 详细 on the word window: the window closes and the full lookup sheet opens on the same word
     * and sentence. A word the window counted is not counted again by the sheet; a word the local
     * dictionary did not have was counted by nobody yet, and the sheet counts it.
     */
    private fun openWordWindowDetail(state: WordLookupCardState) {
        val analysis = state.analysis
        val countedKey = wordWindowCountedKey.takeIf { wordWindowLedger.hasCounted(wordWindowSerial) }
        wordWindowDetailTally = lookupTally?.takeIf { it.key == countedKey }
        dismissWordLookup()
        lookupSheetFromTranslationCard = countedKey != null
        translationCountedLookupKey = countedKey
        lookupSheetFromPage = false
        contextualLookupInput = com.jerreader.android.ui.ContextualLookupInput(
            word = analysis.surfaceForm,
            context = analysis.sentenceContext,
            language = analysis.language
        )
    }

    /**
     * The page lookup sheet closed: the word it was opened on is no longer
     * selected or highlighted, as when its card is closed ([dismissWordLookup]).
     * A translation card opened since keeps its own selection.
     */
    private fun dismissPageLookupSelection() {
        if (currentTranslationState != null) return
        tapTranslationController?.clearSelection()
        selectionRects = emptyList()
        hasSelectionAnchor = false
        dismissWordLookup()
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Jerreader", text))
    }

    /** 复制译文 of the translation card, confirmed by iOS's toast. */
    private fun copyTranslation(text: String) {
        copyToClipboard(text)
        showCardToast("已复制译文")
    }

    /** iOS `“term”已加入生词本。`. */
    private fun vocabularyAddedMessage(word: String) = "“$word”已加入生词本。"

    internal fun showTranslationGeometryForTesting(selection: RectF, vertical: Boolean, state: TranslationCardState.Success) {
        check(com.jerreader.android.BuildConfig.DEBUG)
        val viewport = checkNotNull(translationViewportForTesting)
        val density = interfaceDensity
        // Injected coordinates have no tapped line from a previous real tap.
        focusRectPx = null
        anchorLeftPx = (selection.left * density).toInt()
        anchorRightPx = (selection.right * density).toInt()
        anchorTopPx = (selection.top * density).toInt()
        anchorBottomPx = (selection.bottom * density).toInt()
        hasSelectionAnchor = true
        currentAppearance = currentAppearance.copy(orientation = if (vertical) ReaderTextOrientation.VERTICAL else ReaderTextOrientation.HORIZONTAL)
        userWindow.clear()
        cardDragX = 0f; cardDragY = 0f; popupAvoidanceX = 0f; popupAvoidanceY = 0f
        // Keep the last actual outer frame: changing bounded scroll content
        // does not necessarily produce a new onGloballyPositioned callback.
        translationSourceFrameForTesting = RectF(viewport.left + selection.left * density,
            viewport.top + selection.top * density, viewport.left + selection.right * density,
            viewport.top + selection.bottom * density)
        currentTranslationState = state
        setFloatingLayerVisible(true)
    }

    /** The selection the card keeps clear of, in window pixels; null without one. */
    internal fun translationSelectionFrameForTesting(): RectF? {
        check(com.jerreader.android.BuildConfig.DEBUG)
        if (!hasSelectionAnchor) return null
        val viewport = translationViewportForTesting ?: return null
        return RectF(
            viewport.left + minOf(anchorLeftPx, anchorRightPx),
            viewport.top + minOf(anchorTopPx, anchorBottomPx),
            viewport.left + maxOf(anchorLeftPx, anchorRightPx),
            viewport.top + maxOf(anchorTopPx, anchorBottomPx)
        )
    }

    /** Drags the translation card by the same path as its handle, in pixels. */
    internal fun dragTranslationCardForTesting(dx: Float, dy: Float) {
        check(com.jerreader.android.BuildConfig.DEBUG)
        dragFloatingCard(dx, dy)
    }

    /** The bottom bar's 上一页 / 下一页. */
    internal fun turnPageForTesting(forward: Boolean) {
        check(com.jerreader.android.BuildConfig.DEBUG)
        if (forward) goToNextPage() else goToPreviousPage()
    }

    /** Window frames of the bars while they show, for the overlay tests. */
    internal fun chromeFramesForTesting(): Pair<RectF?, RectF?> {
        fun frame(view: View?): RectF? {
            if (view == null || !isChromeVisible || view.visibility != View.VISIBLE) return null
            val location = IntArray(2)
            view.getLocationInWindow(location)
            return RectF(
                location[0].toFloat(), location[1].toFloat(),
                (location[0] + view.width).toFloat(), (location[1] + view.height).toFloat()
            )
        }
        return frame(topChromeView) to frame(bottomChromeView)
    }

    /**
     * The space the page container keeps clear of the bars, top and bottom,
     * in pixels. 上下边距 comes on top of it, see [readerContentEdgeInsetForTesting].
     */
    internal fun readerContentPaddingForTesting(): Pair<Int, Int> =
        ((readerContainerView?.paddingTop ?: 0) - readerContentEdgeInsetPx) to
            ((readerContainerView?.paddingBottom ?: 0) - readerContentEdgeInsetPx)

    /** 上下边距 as drawn: the gap above and below the page, in pixels. */
    internal fun readerContentEdgeInsetForTesting(): Int = readerContentEdgeInsetPx

    internal fun systemBarInsetsForTesting(): Pair<Int, Int> = systemBarTopPx to systemBarBottomPx

    internal fun revealZonesVisibleForTesting(): Boolean =
        revealTopView?.visibility == View.VISIBLE && revealBottomView?.visibility == View.VISIBLE

    internal fun tapRevealZoneForTesting(top: Boolean): Boolean =
        (if (top) revealTopView else revealBottomView)?.performClick() == true

    /** The path a tap on no text takes. */
    internal fun tapBlankPageForTesting() = handleContentTap()

    internal suspend fun lookupAtForTesting(point: PointF): WordLookupCardState? =
        wordInteractionController?.lookupAt(point)

    internal suspend fun shortTapWordAtForTesting(point: PointF): String? =
        wordInteractionController?.shortTapWordForTesting(point)

    /** Long presses moved onto their glyph so far, and what became of the last one. */
    internal fun longPressAimForTesting(): Pair<Int, String> =
        longPressAim.aimedPresses to longPressAim.lastOutcome

    /** How many times WebView's selection menu (翻译 / 查词 / 划线/批注) has opened. */
    internal fun selectionMenusOpenedForTesting(): Int =
        tapTranslationController?.selectionMenusOpened ?: 0

    /** How many notes of a moving selection (a handle dragged, a scroll) the pages have posted to the follow channel. */
    internal fun selectionMovesForTesting(): Int =
        tapTranslationController?.selectionMovesForTesting ?: 0

    internal fun followDiagnosticsForTesting(): String = tapTranslationController?.followDiagnosticsForTesting ?: "no controller"

    internal fun closeSelectionMenuForTesting() {
        tapTranslationController?.closeSelectionMenuForTesting()
    }

    internal suspend fun translateAtForTesting(point: PointF): TranslationCardState? =
        tapTranslationController?.translateAt(point)
            ?: pdfTranslationController?.translateAt(point)

    /** Feeds a navigator-pixel point through the real Readium tap conversion. */
    internal suspend fun translateAtDevicePointForTesting(point: PointF): TranslationCardState? =
        tapTranslationController?.translateAtDevicePoint(point)

    internal fun analyzeSelectedTextForTesting(
        text: String,
        language: LanguageCode? = null
    ): WordAnalysis? = wordInteractionController?.analyzeSelectedTextForTesting(text, language)

    /**
     * A [JerreaderSheet] in its own full-screen dialog window (2.10.0): the
     * window is transparent and as tall as the screen, the sheet inside
     * draws the dim-covered handle, title, detents and 完成, and a tap above
     * it or Back closes it. [content] is the sheet's body.
     */
    private fun showSheetDialog(
        title: String = "阅读导航",
        actionLabel: String? = "完成",
        leadingLabel: String? = null,
        /** A title that follows what the sheet shows; it replaces [title]. */
        liveTitle: (@androidx.compose.runtime.Composable () -> String)? = null,
        /** False while the sheet must stay; read in composition. */
        canDismiss: () -> Boolean = { true },
        preferLarge: () -> Boolean = { false },
        content: @androidx.compose.runtime.Composable (Dialog) -> Unit
    ): Dialog {
        val dialog = ComponentDialog(this)
        dialog.setContentView(dialogComposeView {
            ReaderTheme {
                // iOS presents the navigation at .medium first, with .large one drag up (R6 乙).
                val density = LocalDensity.current
                val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
                val needsHeight = preferLarge() || compact || density.fontScale >= 1.45f || WindowInsets.ime.getBottom(density) > 0
                val mayDismiss = canDismiss()
                androidx.compose.runtime.SideEffect { dialog.setCancelable(mayDismiss) }
                com.jerreader.shared.ui.JerreaderSheet(
                    title = liveTitle?.invoke() ?: title,
                    onDismiss = { dialog.dismiss() },
                    actionLabel = actionLabel,
                    leadingLabel = leadingLabel,
                    canDismiss = mayDismiss,
                    allowMedium = !needsHeight,
                    modifier = Modifier.imePadding(),
                    initialDetent = com.jerreader.shared.ui.JerreaderSheetDetent.Medium
                ) {
                    content(dialog)
                }
            }
        })
        clearDialogWindow(dialog)
        dialog.setOnShowListener {
            clearDialogWindow(dialog)
            dialog.window?.let { window ->
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                // 2.10.0: iOS's sheets dim the page by 20% (measured 204/255 on white, medium and large).
                window.setDimAmount(0.20f)
            }
        }
        dialog.show()
        return dialog
    }

    /**
     * A reader dialog's window with nothing of its own (2.5.0): no platform
     * card with square corners and an inset round it, so [ReaderDialogSurface]
     * is all that shows. The dim behind the dialog stays.
     */
    private fun clearDialogWindow(dialog: Dialog) {
        val window = dialog.window ?: return
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.decorView.setPadding(0, 0, 0, 0)
    }

    /**
     * What a reader dialog sits on (2.5.0, DESIGN_2.0 §4, as the comic
     * reader's bottom panel): a [sheet] runs the full width with 28dp top
     * corners, its content kept above the navigation bar; any other dialog is
     * a card rounded 28dp all round, 16dp in from the screen's edges.
     */
    @androidx.compose.runtime.Composable
    private fun ReaderDialogSurface(sheet: Boolean, content: @androidx.compose.runtime.Composable () -> Unit) {
        if (sheet) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(topStart = JerreaderRadius.sheet, topEnd = JerreaderRadius.sheet)
            ) {
                // Full width for the content, as the Surface alone gave it.
                Box(Modifier.navigationBarsPadding(), propagateMinConstraints = true) { content() }
            }
        } else {
            Box(Modifier.fillMaxWidth().padding(16.dp)) {
                Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(JerreaderRadius.sheet)) { content() }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun ReaderTheme(content: @androidx.compose.runtime.Composable () -> Unit) {
        val preferences by graph.appSettings.preferences.collectAsState()
        val reduceMotion = androidx.compose.runtime.remember { systemReducesMotion() }
        JerreaderTheme(
            accent = preferences.theme,
            dark = preferences.appearanceMode.isDark(androidx.compose.foundation.isSystemInDarkTheme()),
            backdropGlow = preferences.backdropGlow,
            densityOverride = interfaceDensity
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                com.jerreader.shared.ui.LocalJerreaderReduceMotion provides reduceMotion,
                content = content
            )
        }
    }

    /**
     * Bars, cards and highlights take light or dark from the page, as iOS sets
     * the reader's colour scheme from `prefersDarkReaderChrome`, so a dark page
     * gets light controls whatever the system theme.
     */
    @androidx.compose.runtime.Composable
    private fun ReaderPageTheme(content: @androidx.compose.runtime.Composable () -> Unit) {
        val preferences by graph.appSettings.preferences.collectAsState()
        val reduceMotion = androidx.compose.runtime.remember { systemReducesMotion() }
        JerreaderTheme(
            accent = preferences.theme,
            dark = ReaderInterfaceDefaults.prefersDarkChrome(currentAppearance),
            backdropGlow = preferences.backdropGlow,
            densityOverride = interfaceDensity
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                com.jerreader.shared.ui.LocalJerreaderReduceMotion provides reduceMotion,
                content = content
            )
        }
    }

    private fun dialogComposeView(
        content: @androidx.compose.runtime.Composable () -> Unit
    ): ComposeView = ComposeView(this).apply {
        setViewTreeLifecycleOwner(this@ReaderActivity)
        setViewTreeViewModelStoreOwner(this@ReaderActivity)
        setViewTreeSavedStateRegistryOwner(this@ReaderActivity)
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent(content)
    }

    /**
     * iOS `readerFailure`. 重新打开 starts the reader again from its intent,
     * the way the shelf opened it; 返回书架 closes it.
     */
    private fun showError(message: String) {
        finishFrameWait()
        val root = rootView ?: return
        root.removeAllViews()
        root.addView(
            readerComposeView {
                ReaderFailureView(
                    message = message,
                    onBackToLibrary = ::finish,
                    onReopen = ::recreate
                )
            },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun intentSnapshot(): PublicationSnapshot? {
        val path = intent.getStringExtra(EXTRA_PUBLICATION_PATH) ?: return null
        val sha256 = intent.getStringExtra(EXTRA_EXPECTED_SHA256) ?: return null
        val lastModified = intent.getLongExtra(EXTRA_EXPECTED_LAST_MODIFIED, Long.MIN_VALUE)
        if (lastModified == Long.MIN_VALUE) return null
        return PublicationSnapshot(path, sha256, lastModified)
    }

    /** 回到原文 to a place this book no longer has: it opens at the first page, and says so (as iOS). */
    private fun noteStaleLocator() {
        val json = intent.getStringExtra(EXTRA_INITIAL_LOCATOR) ?: return
        val href = runCatching { Locator.fromJSON(JSONObject(json)) }.getOrNull()?.href?.toString()?.substringBefore('#')
        if (href == null || readingOrder.none { it.url().toString().substringBefore('#') == href }) {
            readerAlertMessage = "保存的原句位置已失效，已打开书籍首页。"
        }
    }

    private fun parseLocator(json: String): Locator? = runCatching {
        Locator.fromJSON(JSONObject(json))
    }.getOrNull()?.let { locator ->
        if (pdfPublicationOpen) PdfLocatorFormat.normalize(locator, positions) else locator
    }

    /**
     * Readium 3.4 pages PDFs horizontally by default; Jerreader keeps the
     * continuous vertical scroll its PDF tap translation and annotations map onto.
     */
    private fun pdfiumEngineProvider() = PdfiumEngineProvider(
        // 12 between the pages, as iOS's PDFPreferences.pageSpacing (Pdfium counts it in dp).
        defaults = PdfiumDefaults(pageSpacing = 12.0, scroll = true),
        listener = object : PdfiumEngineProvider.Listener {
            // Pdfium's own long press: a second finger or a drag cancels it, and no tap follows it.
            override fun onConfigurePdfView(configurator: PDFView.Configurator) {
                configurator.onLongPress { event -> showPdfTranslateMenu(event.x, event.y) }
            }
        }
    )

    private fun currentBookLanguage(): LanguageCode? {
        val tag = book?.language?.lowercase().orEmpty()
        return when {
            tag.startsWith("ja") -> LanguageCode.JAPANESE
            tag.startsWith("en") -> LanguageCode.ENGLISH
            tag.startsWith("zh") -> LanguageCode.CHINESE_SIMPLIFIED
            else -> null
        }
    }

    private fun translationSourceLanguage(state: TranslationCardState): LanguageCode? =
        (state as? TranslationCardState.Success)?.result?.sourceLanguage ?: currentBookLanguage()

    companion object {
        private const val WRITING_MODE_CONVERGE_ATTEMPTS = 20
        private const val WRITING_MODE_CONVERGE_INTERVAL_MS = 100L
        private const val WRITING_MODE_LOG_TAG = "JerreaderWritingMode"
        const val EXTRA_INITIAL_LOCATOR = "com.jerreader.reader.INITIAL_LOCATOR"
        const val EXTRA_BOOK_ID = "com.jerreader.reader.BOOK_ID"
        const val EXTRA_PUBLICATION_PATH = "com.jerreader.reader.PUBLICATION_PATH"
        const val EXTRA_EXPECTED_SHA256 = "com.jerreader.reader.EXPECTED_SHA256"
        const val EXTRA_EXPECTED_LAST_MODIFIED = "com.jerreader.reader.EXPECTED_LAST_MODIFIED"
        const val EXTRA_SOURCE_FORMAT = "com.jerreader.reader.SOURCE_FORMAT"

        // Enough clearance that the card never sits on the descenders of
        // the line it was anchored to.
        // EPUB draws the highlight inside the WebView, where CSS client rects
        // and the page share one coordinate space. PDF still uses the Compose
        // layer for OCR selections and persisted page rectangles.
        private const val DRAW_OWN_SELECTION_HIGHLIGHT = false
        private val GAP = 18.dp
        /** iOS `JerreaderMotion.chrome`, the bars' 0.20 s show and hide. */
        private const val CHROME_FADE_MILLIS = 200L
        /** iOS `ReaderChromeMetrics.barTravel`: how far a bar moves while it fades. */
        private const val CHROME_TRAVEL_DP = 12f
        /** iOS `ReaderQuickTranslationIndicatorTiming.standard`. */
        private const val QUICK_TRANSLATION_INDICATOR_AUTO_EXIT_MILLIS = 5_000L
        private const val ANNOTATION_DECORATION_GROUP = "jerreader-reading-annotations"
        private const val NAVIGATOR_TAG = "JerreaderNavigator"
        private const val INTEGRITY_TAG = "JerreaderIntegrity"
        private const val READER_OPEN_TIMEOUT_MILLIS = 25_000L
        private const val SEARCH_RESULT_LIMIT = 80
        private const val COMPANION_PREFERENCES = "jerreader_reader_companion"
        /** 本章还剩约 N 分钟 is worked out again this often while the book is open (2.1.0 §9). */
        private const val CHAPTER_ESTIMATE_REFRESH_MILLIS = 30_000L
        private const val NOTE_UNAVAILABLE = "这段选区不能存笔记"
        /** iOS `ReadingAnnotationError.invalidSelection`. */
        private const val NOTE_INVALID_SELECTION = "当前选区暂时无法保存，请重新选择文字后再试。"
        private const val VOCABULARY_FAILED = "暂时无法加入生词本，请稍后重试。"
        private const val HIGHLIGHT_INVALID_SELECTION = "当前选区暂时无法划线，请重新选择文字后再试。"
        private const val HIGHLIGHT_SAVE_FAILED = "暂时无法保存划线，请稍后重试。"
        private const val NOTE_NO_SELECTION = "当前选区暂时无法添加笔记，请重新选择文字后再试。"
        /** iOS `manualRetryCooldown`. */
        private const val RETRY_COOLDOWN_MILLIS = 5_000L
        /** The system text size from which 原文修订 opens in a dialog, as the comic reader's. */
        private const val BOOK_SOURCE_DIALOG_FONT_SCALE = 1.5f
        const val CARD_TOAST_MILLIS = 2_000L
        private const val SIGN_IN_TOAST_MILLIS = 4_000L
        private const val ON_DEVICE_LOADING_TITLE = "正在准备 Android 本机翻译…"
        private const val ON_DEVICE_LOADING_DETAIL = "使用已下载的语言包离线翻译；尚未下载时请到“设置 → 翻译与 AI → 离线资源”准备。"
    }
}
