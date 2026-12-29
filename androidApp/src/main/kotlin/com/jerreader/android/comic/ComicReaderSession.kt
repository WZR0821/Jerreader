package com.jerreader.android.comic

import com.jerreader.android.reader.RESTORE_BOOK_HINT

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.jerreader.android.AppGraph
import com.jerreader.android.data.GrammarNoteEntity
import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.android.data.SOURCE_COMIC
import com.jerreader.android.data.grammarNoteTitle
import com.jerreader.android.learning.EncounterInput
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.library.PublicationSnapshot
import com.jerreader.android.reader.PdfLocatorFormat
import com.jerreader.android.reader.PreviousEncounterLine
import com.jerreader.android.reader.ReaderAIActions
import com.jerreader.android.reader.ReaderLensExplanation
import com.jerreader.android.reader.TranslationCardStreaming
import com.jerreader.android.reader.decodeStoredReaderPreferences
import com.jerreader.android.reader.encodeStoredReaderPreferences
import com.jerreader.android.translation.ConfiguredTranslationService
import com.jerreader.android.ui.ContextualLookupInput
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.ReadingCompanionMode
import com.jerreader.shared.learning.VocabularyCandidatePolicy
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderTapArbitration
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.PageTranslationService
import com.jerreader.shared.translation.ReadingLensOptions
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.ui.ReaderToast
import com.jerreader.shared.ui.TranslationCardLanguagePolicy
import com.jerreader.shared.ui.TranslationCardState
import com.jerreader.shared.ui.TranslationLanguagePair
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubPreferences

sealed interface ComicLoadState {
    data object Loading : ComicLoadState
    data class Ready(val pageCount: Int) : ComicLoadState
    data class Failed(val message: String) : ComicLoadState
}

enum class ComicTapZone { LEFT, MIDDLE, RIGHT }

sealed interface ComicVisionPhase {
    data object Loading : ComicVisionPhase
    data class Answer(val answer: ComicVisionAnswer) : ComicVisionPhase
    data class Failed(val message: String) : ComicVisionPhase
}

/** Dictionary entry shown inline on a comic sound-effect card, aligned 1:1 with iOS `ReaderComicSoundLookup`. */
data class ComicSoundLookup(
    val headword: String,
    val reading: String?,
    val definitions: List<String>,
    val explanation: WordExplanation
)

data class ComicSourceModalData(
    val sourceText: String,
    val source: AIAnswerSource
)

data class ComicFullTextModalData(
    val title: String,
    val text: String
)

/**
 * 原文修订 in progress (2.6.0; 改字 before): the card it belongs to and what
 * has been typed so far. The card edits it in place since 2.6.0.
 */
data class ComicCorrectionDraft(
    val cardId: Long,
    val text: String,
    /** 手输 (2.2.3 §4.4): the text was not read, the reader types it; 输入原文 / 翻译. */
    val isManualEntry: Boolean = false,
    /** Whether what is typed is kept as this block's 原文修订 (a block was located there). */
    val remembers: Boolean = true,
    /** What the card read when the edit began: 重新翻译 waits for something else (empty for 手输). */
    val original: String = ""
)

/**
 * Where a tap found something text-shaped it could not read (2.6.0): the
 * notice 这里没认出字 offers 手输 for it, and what is typed is kept for it.
 */
data class ComicMissedBlock(val page: Int, val bounds: ComicUnitRect)

/**
 * The formal highlight of the card's block: its lines (2.2.3 §4.4), drawn as
 * one outline with their furigana since 2.5.0.
 */
data class ComicHighlight(
    val page: Int,
    val rects: List<ComicUnitRect>,
    /** Their union, which the card keeps clear of. */
    val bounds: ComicUnitRect,
    /** The block, for its furigana, direction and glyph size (2.5.0); null draws [rects] alone. */
    val block: MangaReadBlock? = null
)

/** 3.0.0 SPEC 9.4: the [highlight] a tap just made, spreading from [tap] (0 to 1 of the page). */
data class ComicTapEffect(val highlight: ComicHighlight, val tap: Offset, val characters: Int)

/**
 * Where a tap landed, drawn as dashed lines before the text is read (2.2.3
 * §4.4); it belongs to request [serial] and goes when that request ends.
 */
data class ComicLocatedPreview(
    val serial: Long,
    val page: Int,
    /** The block as geometry found it, its text still empty. */
    val block: MangaReadBlock
)

data class ComicCardState(
    val id: Long,
    val page: Int,
    val block: MangaReadBlock,
    val context: String?,
    val sourceLanguage: LanguageCode,
    val translationState: TranslationCardState,
    val soundLookup: ComicSoundLookup? = null,
    val prefersSoundLookup: Boolean = false,
    val vision: ComicVisionPhase? = null,
    /**
     * Whether [block]'s bounds are a place on the page. A 手输 card made
     * where nothing was located has none: no highlight, no 这不是字, no
     * 让 AI 看图, and what is typed is translated but not remembered.
     */
    val hasLocation: Boolean = true,
    /** The text was typed by the reader (手输), not read off the page. */
    val isManualEntry: Boolean = false,
    /** [block]'s text is the reader's 原文修订 kept for this book (2.6.0): the card says 已修订. */
    val isRevised: Boolean = false,
    /**
     * The block as it was read off the page, before any 原文修订 (2.6.0):
     * what 撤销 brings back. Null for a 手输 where nothing was read.
     */
    val recognizedBlock: MangaReadBlock? = null,
    /**
     * What the card was asked to read in (2.9.0): the language fixed in the
     * translation settings, or one the reader picked in the card's 语言 row;
     * null is 自动, where [sourceLanguage] is what was judged from the block.
     */
    val sourceChoice: LanguageCode? = null,
    /** The language this card translates into, when the reader changed it in 语言; null: the settings'. */
    val targetLanguage: LanguageCode? = null,
    /**
     * The reader changed this card's languages: its translation is no longer
     * what 整页翻译 made for the settings' pair, so it neither shows nor
     * replaces that one.
     */
    val languagesChanged: Boolean = false
) {
    /**
     * The language the text reader judged this block to be in, which the card
     * receives with the block (2.9.0): the book's, or the other CJK language
     * the block's own script pointed to ([MangaReadBlock.languageJudgement]);
     * where 「已是中文」 comes from ([sourceLanguage] follows it on 自动).
     */
    val recognisedLanguage: LanguageCode?
        get() = when (block.language) {
            MangaTextLanguage.JAPANESE -> LanguageCode.JAPANESE
            MangaTextLanguage.CHINESE -> LanguageCode.CHINESE_SIMPLIFIED
            MangaTextLanguage.ENGLISH -> LanguageCode.ENGLISH
        }
}

/** The comic reader's state and actions; the activity renders the paper shell and floating card. */
@OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)
class ComicReaderSession(
    internal val graph: AppGraph,
    val bookId: String,
    private val scope: CoroutineScope,
    private val initialLocatorJson: String? = null,
    /** 拟声词 look up here only, never on the network (2.2.2 §6.5). */
    private val localLookup: ComicLocalLookup = ComicLocalLookup.offline(graph.offlineDictionary),
    /**
     * 回到原文 (2.7.0): the balloon to outline for about a second once the
     * opening page is shown, as `{"x":..,"y":..,"w":..,"h":..}` relative to
     * the page ([ComicCrop.regionJson]); null or a bad one outlines nothing.
     */
    private val flashRegionJson: String? = null
) {
    var loadState by mutableStateOf<ComicLoadState>(ComicLoadState.Loading)
        private set
    var title by mutableStateOf("")
        private set
    var currentPage by mutableIntStateOf(0)
        private set
    var direction by mutableStateOf(ComicReadingDirection.RIGHT_TO_LEFT)
        private set

    /**
     * 竖向条漫 (2.6.0): every page's stored size (null where it could not be
     * read), so the pages hang at the screen's width before they load; null
     * until measured, which happens only for a book read as a vertical comic
     * or with no way chosen.
     */
    var pageSizes by mutableStateOf<List<Pair<Int, Int>?>?>(null)
        private set

    /**
     * The way the book reads when the reader has chosen none: what its file
     * declares, else its language's, and 竖向条漫 for a comic whose pages
     * are mostly long strips (`ComicWebtoonDetection`: up to 30 pages sampled).
     */
    private var defaultDirection = ComicReadingDirection.RIGHT_TO_LEFT

    /** Whether a page's blocks run right to left (a Japanese vertical comic's do). */
    private val readsRightToLeft: Boolean
        get() = direction.readsRightToLeft(language)
    var appearance by mutableStateOf(graph.appSettings.preferences.value.defaultReaderAppearance)
        private set
    var chromeVisible by mutableStateOf(
        graph.appSettings.preferences.value.layoutMode == com.jerreader.shared.library.ReaderLayoutMode.STANDARD
    )
        private set
    var card by mutableStateOf<ComicCardState?>(null)
        private set
    var isCurrentCardFavorited by mutableStateOf(false)
        private set

    fun showChrome() {
        chromeVisible = true
    }
    var notice by mutableStateOf<String?>(null)
        private set
    /** The card's block, line by line (2.2.3): what the page highlights and the card avoids. */
    var highlight by mutableStateOf<ComicHighlight?>(null)
        private set

    /** 3.0.0 SPEC 9.4: set by a tap's reading, gone once the colour has spread. */
    var tapEffect by mutableStateOf<ComicTapEffect?>(null)
        private set
    private var tapOrigin: Offset? = null

    fun finishTapEffect(effect: ComicTapEffect) {
        if (tapEffect === effect) tapEffect = null
    }

    /**
     * 正在识字… with 取消 / 框选 / 手输 (2.2.3 §4.4): the serial of the request
     * it is for, shown 350 ms into a reading that is still under way; null
     * when nothing is shown. Only that request's end clears it.
     */
    var readingIndicator by mutableStateOf<Long?>(null)

    /** iOS `readerActivityMessage` while a card's block is read again in another language. */
    var rereadActivity by mutableStateOf<String?>(null)
        private set
    private var rereadSerial = 0
        private set

    /** Where the request under way landed, before its text is read (2.2.3 §4.4). */
    var locatedPreview by mutableStateOf<ComicLocatedPreview?>(null)
        private set

    /**
     * 框选模式 (2.2.3 §4.4, 调整范围): the next drag on the page, without a
     * long press, draws a box and reads it; meanwhile taps and swipes do not
     * turn the page. Ends with that box, 取消 or a page turned another way.
     */
    var boxSelectionMode by mutableStateOf(false)
        private set

    /**
     * The long-press selection (2.2.3 §7.2): a word or line run of one block
     * with a handle at each end. It stays with its card; a tap elsewhere, a
     * page turn, zooming, a new direction or closing the card clears it.
     */
    var textSelection by mutableStateOf<ComicTextSelection?>(null)
        private set

    /** What a long press found so far (read by the gesture as the finger moves). */
    enum class PressPhase { NONE, PENDING, FOUND, MISSING }

    var pressPhase = PressPhase.NONE
        private set

    var flash by mutableStateOf<Pair<Int, ComicUnitRect>?>(null)
        private set
    var markers by mutableStateOf<Map<Int, List<ComicUnitRect>>>(emptyMap())
        private set
    var bookmarks by mutableStateOf<List<ReadingBookmarkEntity>>(emptyList())
        private set
    var showsSettings by mutableStateOf(false)
        private set
    var openSettingsAtTranslation by mutableStateOf(false)
        private set
    var showsBookmarks by mutableStateOf(false)

    /** The word whose detail 上次见 has open over the page. */
    var previousEncounterWordKey by mutableStateOf<String?>(null)
    var prescans by mutableStateOf(graph.comicDefaults.prescansBalloons)
        private set
    var showsMarkers by mutableStateOf(graph.comicDefaults.showsBalloonMarkers)
        private set
    var hasLearnedChanges by mutableStateOf(false)
        private set

    /** The notice above the page about 改字 and 这不是字, with 撤销 or 重试 (2.2.2). */
    var stateNotice by mutableStateOf<ComicStateNoticeState?>(null)
        private set
    /** The reader's 改字, 这不是字 and direction, each saved before the page acts on it (2.2.2). */
    private val stateEditor = ComicStateEditor(bookId, graph.comicStates)
    /** The block each 改字 still waiting to be saved was made on. */
    private val correctionBlocks = mutableMapOf<ComicStateEditor.Action, MangaReadBlock>()
    private var stateNoticeJob: Job? = null
    private var stateNoticeSerial = 0L

    /**
     * Whether the current page has been on screen (2.2.2 §6.3): only then is a
     * one-page comic read through. Set when the pager settles on a page, or
     * at load for a one-page book whose saved record shows it read before.
     */
    var pageShown by mutableStateOf(false)
        private set

    /** The footer's progress: the same figure the shelf, bookmarks and locator get. */
    val displayProgress: Double
        get() {
            val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return 0.0
            return ComicPageProgress.displayProgress(currentPage, count, pageShown)
        }

    /** Viewport pixel bounds of the currently highlighted comic block, reported by the page composable. */
    var selectionViewportBounds by mutableStateOf<RectF?>(null)

    /**
     * DEBUG builds only (read by the window placement test): where the card was last placed and the block it was
     * placed against, both in pixels of the card's layer, which covers the screen. Null in a release build.
     */
    @Volatile var cardFrameForTesting: RectF? = null
    @Volatile var cardAnchorForTesting: RectF? = null

    /** Auxiliary reader modals matching `ReaderActivity`. */
    var contextualLookupInput by mutableStateOf<ContextualLookupInput?>(null)
    var grammarDraft by mutableStateOf<GrammarNoteEntity?>(null)
    var aiSourceModal by mutableStateOf<ComicSourceModalData?>(null)
    var aiFullTextModal by mutableStateOf<ComicFullTextModalData?>(null)
    var aiSetupOnReady by mutableStateOf<(() -> Unit)?>(null)

    /**
     * The 原文修订 of the current card, kept here so the translation
     * arriving (which redraws the card) neither closes it nor loses the text.
     */
    var correctionDraft by mutableStateOf<ComicCorrectionDraft?>(null)
        private set

    /**
     * What was typed for a block and left unsent when another card took its
     * place (2.6.0), by page and place, for this reading only: going back to
     * the same balloon's 原文修订 brings it back. Only 取消 drops it.
     */
    private val draftsByBlock = mutableMapOf<Pair<Int, ComicUnitRect>, String>()

    /** The block the last 原文修订 was made on, for its 撤销 (2.6.0). */
    private var lastRevisedBlock: Pair<Int, MangaReadBlock>? = null

    /** What 这里没认出字's 手输 is for (2.6.0); null while the notice offers none. */
    var noticeTypingTarget by mutableStateOf<ComicMissedBlock?>(null)
        private set

    /**
     * 原文 on the card (2.6.0): the reading shows in a section under the
     * translation. 修订 opens it too; it is closed again with the card.
     */
    var sourceExpanded by mutableStateOf(false)
        private set

    /** 注音 in that section: kana over the reading, for this reading session. */
    var sourceFurigana by mutableStateOf(false)
        private set

    /**
     * A page the edge taps, bottom bar or bookmarks asked for; the pager
     * scrolls to it and clears it through [pageRequestEnded]. While it is set,
     * further turns count from it, so quick taps add up.
     */
    var pageRequest by mutableStateOf<Int?>(null)
        private set

    internal val aiActions = ReaderAIActions(
        scope = scope,
        service = { graph.translationService },
        lensOptions = { mode -> ReadingLensOptions(mode = mode, companionMode = ReadingCompanionMode.FICTION) }
    )

    /** 更多 › AI 阅读透镜's sheet, as the text reader's (iOS `ReaderContextExplanationSheet`). */
    internal val readingLens = ReaderLensExplanation(
        scope = scope,
        service = { graph.translationService },
        isConfigured = { graph.translationSettings.isAIFeatureConfigured() },
        lensOptions = { mode -> ReadingLensOptions(mode = mode, companionMode = ReadingCompanionMode.FICTION) }
    )

    /** iOS `cardAI.showToast` of the card (已复制译文 …), at the top of the reader. */
    var toast by mutableStateOf<ReaderToast?>(null)
        private set
    private var toastJob: Job? = null

    /** iOS `readerAlertMessage` of the card, shown as 阅读器提示. */
    var alertMessage by mutableStateOf<String?>(null)
        private set

    /** iOS `isTranslationRetryCoolingDown`: 重新翻译 is greyed out for 5 seconds after it was used. */
    var isRetryCoolingDown by mutableStateOf(false)
        private set
    private var retryCooldownJob: Job? = null

    /** 第 N 次查 · 上次 … of a one-word card (2.1.0 §8), with the id of the card it belongs to. */
    var lookupHint by mutableStateOf<Pair<Long, String>?>(null)
        private set
    /** The card whose word is in the notebook (2.7.0): 加入生词本 on the card then reads 已加入生词本. */
    var vocabularyCardId by mutableStateOf<Long?>(null)
        private set

    /** 上次见 (2.7.0) of a one-word card: another place its word was met, with the id of the card it belongs to. */
    var previousEncounter by mutableStateOf<Pair<Long, PreviousEncounterLine>?>(null)
        private set
    /** The card whose word is counted and its record's key: 加入生词本 then only stars it. */
    private var countedLookup by mutableStateOf<Pair<Long, String>?>(null)
    /** The card's own lookup while it is on its way, which 加入生词本 waits for. */
    private var cardLookup: Pair<Long, Job>? = null

    private var storedEpubPreferences: EpubPreferences = EpubPreferences()
    private var source: ComicPageSource? = null
    private var isPdfSource: Boolean = false
    /** The library copy as imported, checked again once the comic closes (2.5.0). */
    private var openedSnapshot: PublicationSnapshot? = null
    private var language: String? = null
    private var textReader: MangaPageTextReader? = null
    /**
     * The language this book reads in, as its language tag says (2.9.0): what
     * the card's 本书都用这个源语言 compares with and writes; null while the
     * book has none (or one the app does not translate from).
     */
    var bookSourceLanguage by mutableStateOf<LanguageCode?>(null)
        private set
    /**
     * Text readers of the other languages, made when a card's 语言 asks for a
     * block to be read again in one (2.9.0): a reader's recognizer and rules
     * are fixed by its language, so each language has its own. Closed with the
     * session; the book's own reader is [textReader].
     */
    private val languageReaders = mutableMapOf<MangaPageTextReader.Language, MangaPageTextReader>()
    private val retiredReaders = mutableListOf<MangaPageTextReader>()
    /** The tag [textReader] was made with (blank is none): it fixes the language the reader reads in. */
    private var textReaderTag: String? = null
    // About three display pages' worth (2.6.0: by size, as a long strip of a
    // vertical comic weighs as much as several pages), and at least two pages.
    private val bitmaps = object : LruCache<Int, Bitmap>(BITMAP_CACHE_BYTES) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount.coerceAtMost(BITMAP_CACHE_BYTES / 2)
    }
    private val bitmapLock = Mutex()
    private var readJob: Job? = null
    /** Every tap, box and 手输 is a request; only the latest, on its page, shows anything (2.2.3 §4.3). */
    private val requests = ComicReadRequests(bookId)
    /** The card whose translation time is still to be logged, and its tap's timings (2.2.3 §4.1). */
    private var cardTrace: Pair<Long, ComicTapTrace>? = null
    /** Looking up what a long press can select. */
    private var pressJob: Job? = null
    /** The finger lifted before the lookup came back: read the selection once it does. */
    private data class Lift(val point: Offset, val box: ComicUnitRect?)
    private var pendingLift: Lift? = null
    /** The request of the long press or handle drag under way, whose hold on 预扫 it releases. */
    private var selectionRequest: ComicReadRequests.Request? = null
    /** 预扫 (2.2.2 §6.4): geometry always, OCR and markers only while it is on. */
    private val prescan: ComicPrescan = ComicPrescan(
        scope = scope,
        worker = object : ComicPrescan.Worker {
            override suspend fun prepareGeometry(page: Int): Boolean {
                val reader = textReader ?: return false
                val image = bitmap(page) ?: return false
                reader.prepare(page, image)
                // The balloons by geometry first: from here an edge tap knows at
                // once whether it is on one, before anything has been read.
                reader.findEnclosedBounds(page)
                return true
            }

            override suspend fun scanText(page: Int) {
                val reader = textReader ?: return
                val state = graph.comicStates.state(bookId)
                reader.scanEnclosedText(page) { bounds -> state.isNotText(page, bounds) }
            }

            /**
             * 整页翻译 (2.5.0): every box, black ones too, handed over once
             * all are read. Boxes marked as not text are never read; the
             * erasing masks are taken only for blocks that will be sent.
             */
            override suspend fun scanFullText(page: Int) {
                val reader = textReader
                if (reader == null) {
                    pageTranslation.scanFailed(page)
                    return
                }
                val state = graph.comicStates.state(bookId)
                val scan = reader.scanForPageTranslation(
                    page,
                    isNotText = { bounds -> state.isNotText(page, bounds) },
                    wantsErase = { bounds, block, isFurniture ->
                        val corrected = block?.let { state.correction(page, bounds, recognized = it.text) }
                        // 2.9.0: a block already in the target language (已是中文) is left as it is: no masks, so it is never wiped.
                        ComicPageTranslationPolicy.wantsErase(
                            block = block,
                            isFurniture = isFurniture,
                            corrected = corrected,
                            language = block?.let { blockSourceLanguage(it, corrected ?: it.text) }
                                ?: LanguageCode.JAPANESE,
                            target = graph.translationSettings.preferences.value.targetLanguage
                        )
                    }
                ) { done, total ->
                    pageTranslation.scanProgress(page, done, total)
                }
                if (scan == null) {
                    // Not cancelled (a tap, a turn): the page could not be read.
                    if (currentCoroutineContext().isActive) pageTranslation.scanFailed(page)
                    return
                }
                pageTranslation.scanned(scan)
            }

            override fun fullTextFailed(page: Int) {
                pageTranslation.scanFailed(page)
            }

            override fun markerBounds(page: Int): List<ComicUnitRect> {
                val reader = textReader ?: return emptyList()
                val state = graph.comicStates.state(bookId)
                return reader.knownBlocks(page)
                    .filter { it.isEnclosed && !state.isNotText(page, it.bounds) }
                    .map { it.bounds }
            }
        },
        isEnabled = { prescans },
        markers = { markers },
        publish = { markers = it }
    )
    /**
     * 整页翻译 (2.5.0): asked for on the top bar, confirmed every time, then
     * drawn over the page; 本次阅读一直开着 lasts while this comic is open.
     */
    internal val pageTranslation: ComicPageTranslationController = ComicPageTranslationController(
        scope = scope,
        host = object : ComicPageTranslationController.Host {
            override val bookId: String get() = this@ComicReaderSession.bookId
            override val bookTitle: String? get() = title.ifEmpty { null }
            override val currentPage: Int get() = this@ComicReaderSession.currentPage
            override val rightToLeft: Boolean get() = readsRightToLeft
            override val store: ComicPageTranslationStore get() = graph.comicPageTranslations
            // Saving outlives the reader: closing the comic must not cut a save short.
            override val persistScope: CoroutineScope get() = graph.applicationScope
            override fun service(): PageTranslationService = graph.pageTranslationService
            override fun identity(service: PageTranslationService): String =
                (service as? ConfiguredTranslationService)?.pageTranslationIdentity() ?: service.javaClass.name
            override fun providerName(): String? = pageTranslationProviderName()
            override fun targetLanguage(): LanguageCode = graph.translationSettings.preferences.value.targetLanguage
            override fun fixedSourceLanguage(): LanguageCode? = this@ComicReaderSession.fixedSourceLanguage()
            override fun languageOf(block: MangaReadBlock, text: String): LanguageCode =
                blockSourceLanguage(block, text)
            override fun isNotText(page: Int, bounds: ComicUnitRect): Boolean =
                graph.comicStates.state(this@ComicReaderSession.bookId).isNotText(page, bounds)
            override fun correction(page: Int, bounds: ComicUnitRect, recognized: String): String? =
                graph.comicStates.state(this@ComicReaderSession.bookId).correction(page, bounds, recognized = recognized)
            override suspend fun pageBitmap(page: Int): Bitmap? = bitmap(page)
            override suspend fun pageFingerprint(page: Int): String? {
                val reader = textReader ?: return null
                val image = bitmap(page) ?: return null
                reader.prepare(page, image)
                return reader.pageFingerprint(page)
            }
            override fun requireText(page: Int): Unit = prescan.requireText(page)
            override fun releaseText(page: Int): Unit = prescan.releaseText(page)
            override fun showNotice(message: String, forMillis: Long): Unit =
                this@ComicReaderSession.showNotice(message, forMillis)
            override fun blocksTranslated(
                page: Int,
                blocks: List<Pair<ComicPageTranslationItem, String>>,
                providerIdentifier: String
            ) {
                val recorder = graph.readSentences
                val target = targetLanguage()
                blocks.forEach { (item, translated) ->
                    recorder.record(
                        com.jerreader.android.learning.ReadSentenceInput(
                            origin = com.jerreader.shared.translation.ReadingOrigin(
                                bookId = this@ComicReaderSession.bookId,
                                bookTitle = bookTitle,
                                sourceKind = com.jerreader.shared.translation.ReadingOrigin.SOURCE_KIND_COMIC,
                                origin = com.jerreader.shared.translation.ReadingOrigin.ORIGIN_PAGE,
                                pageIndex = page,
                                locatorJson = pageLocatorJson(page, (loadState as? ComicLoadState.Ready)?.pageCount ?: (page + 1)),
                                regionJson = ComicCrop.regionJson(item.bounds)
                            ),
                            sourceText = item.text,
                            translatedText = translated,
                            sourceLanguage = item.language,
                            targetLanguage = target,
                            providerIdentifier = providerIdentifier
                        )
                    )
                }
            }
        }
    )

    /**
     * Who 整页翻译 sends the page to, for its confirmation: null when the
     * device translates it (no token is spent).
     */
    /** The source language fixed in the translation settings; null: judged from what was read (2.5.0, as iOS). */
    private fun fixedSourceLanguage(): LanguageCode? =
        graph.translationSettings.preferences.value.sourceChoice.language

    /** The language [block]'s [text] (the reading, or the reader's 改字 of it) is in (2.9.0: a script judgement of the block counts). */
    private fun blockSourceLanguage(block: MangaReadBlock, text: String): LanguageCode =
        detectSourceLanguage(text, if (text == block.text) block.language else textReader?.typedLanguageOf(text))

    /** The language a card translates [text] from: the one fixed in the settings, otherwise what the text is in. */
    private fun cardSourceLanguage(text: String, readLanguage: MangaTextLanguage?): LanguageCode =
        fixedSourceLanguage() ?: detectSourceLanguage(text, readLanguage)

    private fun pageTranslationProviderName(): String? = when (graph.translationSettings.preferences.value.providerMode) {
        TranslationProviderMode.ON_DEVICE -> null
        TranslationProviderMode.BACKEND_PROXY -> "AI 代理"
        TranslationProviderMode.DIRECT_API -> graph.translationSettings.directConfiguration()?.displayName ?: "AI 大模型"
    }

    private var translateJob: Job? = null
    private var visionJob: Job? = null
    private var flashJob: Job? = null
    private var noticeJob: Job? = null
    private var saveJob: Job? = null
    private var cardCounter = 0L
    private var resumedAt = System.currentTimeMillis()

    var bookmarkEvent by mutableIntStateOf(0)
        private set
    val isCurrentPageBookmarked: Boolean
        get() = bookmarkForPage(currentPage) != null

    init {
        scope.launch {
            graph.readerRecords.observeBookmarks(bookId).collect { items ->
                bookmarks = items
            }
        }
        scope.launch { load() }
    }

    private suspend fun load() {
        val book = graph.repository.book(bookId)
        if (book == null) {
            loadState = ComicLoadState.Failed("找不到这本书的本地副本。" + RESTORE_BOOK_HINT)
            return
        }
        title = book.title
        language = book.language
        bookSourceLanguage = ComicCardLanguages.languageOfTag(book.language)
        val decodedPrefs = decodeStoredReaderPreferences(
            book.preferencesJson,
            graph.appSettings.preferences.value.defaultReaderAppearance
        )
        storedEpubPreferences = decodedPrefs.epub
        appearance = decodedPrefs.appearance

        val file = graph.publicationStore.resolvePublication(book.publicationFileName)
        isPdfSource = file.name.endsWith(".pdf", ignoreCase = true)
        // Books are read-only inputs (2.5.0, as ReaderActivity): the library
        // copy must be exactly what was imported, bytes and modification
        // time, before it is opened. A missing copy falls through to the
        // message below.
        val snapshot = PublicationSnapshot(
            path = file.absolutePath,
            sha256 = book.fingerprint,
            lastModified = book.publicationLastModified
        )
        val isUnchanged = withContext(Dispatchers.IO) {
            !file.isFile || runCatching { PublicationIntegrity.isUnchanged(snapshot) }.getOrDefault(false)
        }
        if (!isUnchanged) {
            loadState = ComicLoadState.Failed("漫画副本在打开前已发生变化。" + RESTORE_BOOK_HINT)
            return
        }
        openedSnapshot = snapshot.takeIf { file.isFile }
        val opened = withContext(Dispatchers.IO) { runCatching { ComicPageSource.open(file) }.getOrNull() }
        if (opened == null || opened.pageCount == 0) {
            opened?.close()
            loadState = ComicLoadState.Failed("这本漫画无法打开，文件可能已经损坏。" + RESTORE_BOOK_HINT)
            return
        }
        source = opened
        textReader = MangaPageTextReader(book.language)
        textReaderTag = book.language?.trim()?.takeIf(String::isNotEmpty)
        // The direction the file declares (a CBZ's ComicInfo.xml), by the same
        // rule as at import; it also corrects one recorded before that rule.
        val declared = withContext(Dispatchers.IO) { runCatching { opened.declaredRightToLeft }.getOrNull() }
        var bookState = graph.comicStates.state(bookId)
        if (declared != null) {
            val detected = ComicReadingDirection.resolved(declared, book.language)
            if (bookState.detectedDirection != detected) {
                // Recorded by the app (2.2.2): an unreadable record file is
                // left alone, and the direction still applies this time.
                val saved = graph.comicStates.commit(
                    bookId,
                    ComicStateEdit.SetDetectedDirection(detected),
                    userInitiated = false
                )
                bookState = (saved as? ComicStateCommitResult.Saved)?.state
                    ?: bookState.copy(detectedDirection = detected)
            }
        }
        // 2.6.0: with no way chosen, a comic of long strips opens as 竖向条漫;
        // its pages are measured (headers only) only when that can matter.
        defaultDirection = bookState.detectedDirection ?: ComicReadingDirection.fallback(book.language)
        val chosen = bookState.directionOverride
        if (chosen == null) {
            // As iOS: up to 30 pages spread over the book decide, so a long book is not read through.
            val samples = ComicWebtoonDetection.sampleIndices(opened.pageCount)
            val sampled = withContext(Dispatchers.IO) {
                samples.map { index -> runCatching { opened.pageSize(index) }.getOrNull() }
            }
            if (ComicWebtoonDetection.isWebtoon(sampled)) {
                defaultDirection = ComicReadingDirection.WEBTOON
                pageSizes = measurePageSizes(opened)
            }
        } else if (chosen.isWebtoon) {
            pageSizes = measurePageSizes(opened)
        }
        direction = chosen ?: defaultDirection
        hasLearnedChanges = bookState.hasLearnedChanges
        stateEditor.openingNotice?.let { showStateNotice(it) }
        val startingLocator = initialLocatorJson ?: book.locatorJson
        currentPage = parsePageIndex(startingLocator, opened.pageCount) ?: 0
        // A one-page comic saved before 2.2.2 kept 0 on the shelf beside a
        // locator at 1; its saved position shows it read, so the save below
        // puts 1 on the shelf. A book never opened stays unread until shown.
        pageShown = ComicPageProgress.recordShowsSinglePageRead(book.locatorJson, opened.pageCount)
        loadState = ComicLoadState.Ready(opened.pageCount)
        if (initialLocatorJson == null) {
            saveProgress(immediate = true)
        } else if (rawPageIndex(initialLocatorJson, opened.pageCount) == null) {
            alertMessage = "保存的原句位置已失效，已打开书籍首页。"
        }
        flashRegionJson?.let { flashLearningRegion(it, currentPage) }
    }

    /**
     * 回到原文 (2.7.0): once [page] is decoded, outlines the balloon
     * [regionJson] names for about a second, in the selection style the page
     * draws a located balloon with ([flash]). A region that is not one does nothing.
     */
    private fun flashLearningRegion(regionJson: String, page: Int) {
        val region = ComicCrop.region(regionJson)?.takeIf { it.isPlausibleOnPage } ?: return
        flashJob?.cancel()
        flashJob = scope.launch {
            // The outline is drawn over the picture: wait until the page has one.
            runCatching { bitmap(page) }
            delay(FLASH_REGION_SETTLE_MILLIS)
            flash = page to region
            delay(FLASH_REGION_MILLIS)
            if (flash?.second == region) flash = null
        }
    }

    /** Every page's stored size, read from the page headers. */
    private suspend fun measurePageSizes(pages: ComicPageSource): List<Pair<Int, Int>?> = withContext(Dispatchers.IO) {
        List(pages.pageCount) { index -> runCatching { pages.pageSize(index) }.getOrNull() }
    }

    suspend fun bitmap(page: Int): Bitmap? = bitmapLock.withLock {
        bitmaps.get(page) ?: source?.bitmap(page)?.also { bitmaps.put(page, it) }
    }

    // MARK: Appearance & Settings

    fun updateAppearance(next: ReaderAppearance) {
        appearance = next
        val encoded = encodeStoredReaderPreferences(next, storedEpubPreferences)
        graph.applicationScope.launch {
            noteSave(runCatching { graph.repository.updatePreferences(bookId, encoded) })
        }
    }

    fun openSettings(atTranslation: Boolean = false) {
        openSettingsAtTranslation = atTranslation
        showsSettings = true
    }

    fun closeSettings() {
        showsSettings = false
        openSettingsAtTranslation = false
    }

    fun toggleChromeVisibility() {
        chromeVisible = !chromeVisible
    }

    // MARK: Bookmarks

    private fun bookmarkKeyForPage(page: Int): String = "$bookId:comic:$page"

    private fun bookmarkForPage(page: Int): ReadingBookmarkEntity? {
        val key = bookmarkKeyForPage(page)
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: 1
        return bookmarks.firstOrNull { record ->
            record.bookmarkKey == key ||
                parsePageIndex(record.locatorJson, count) == page
        }
    }

    fun toggleBookmark() {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        val page = currentPage
        val progress = ComicPageProgress.progress(page, count, pageShown = true) ?: return
        val key = bookmarkForPage(page)?.bookmarkKey ?: bookmarkKeyForPage(page)
        val locator = pageLocatorJson(page, count)
        scope.launch {
            val added = graph.readerRecords.toggleBookmark(
                key = key,
                bookId = bookId,
                bookTitle = title.ifEmpty { "漫画" },
                locatorJson = locator,
                chapterTitle = "第 ${page + 1} 页",
                excerpt = "第 ${page + 1} / $count 页",
                progress = progress
            )
            if (page == currentPage) {
                val next = kotlin.math.abs(bookmarkEvent) + 1
                bookmarkEvent = if (added) next else -next
            }
            showNotice(if (added) "已添加书签" else "已移除书签", forMillis = 1_600)
        }
    }

    fun deleteBookmark(id: String) {
        scope.launch { graph.readerRecords.deleteBookmark(id) }
    }

    fun jumpToBookmark(record: ReadingBookmarkEntity) {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        val target = parsePageIndex(record.locatorJson, count)
            ?: ((count - 1) * record.progress).toInt().coerceIn(0, count - 1)
        showsBookmarks = false
        jumpToPage(target)
    }

    // MARK: Pages

    fun pageSettled(page: Int) {
        if (page != currentPage) {
            dismissCard()
            boxSelectionMode = false
            currentPage = page
            pageEndedAtUptime = SystemClock.uptimeMillis()
        }
        pageShown = true
        saveProgress()
        prescan.pageSettled(page)
        // 整页翻译 (2.5.0): another page's translation stops; 一直开着 starts this one.
        pageTranslation.pageSettled(page)
    }

    /**
     * 竖向条漫 (2.6.0): a touch on [page], which may be above or below the
     * one in the middle of the screen, makes it the page read (taps, boxes
     * and long presses act on the page shown). 框选模式 stays on for it.
     */
    fun focusPage(page: Int) {
        if (page == currentPage) return
        val keepsBoxMode = boxSelectionMode
        pageSettled(page)
        boxSelectionMode = keepsBoxMode
    }

    /** Markers for [page] from what is known there; none while 预扫 is off. */
    private fun refreshMarkers(page: Int) {
        prescan.refresh(page)
    }

    fun jumpToPage(target: Int) {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        val clamped = target.coerceIn(0, count - 1)
        if (clamped != (pageRequest ?: currentPage)) {
            dismissCard()
            pageRequest = clamped
        }
    }

    /** The pager reached [target], or its scroll there was cut short. */
    fun pageRequestEnded(target: Int) {
        if (pageRequest == target) pageRequest = null
    }

    fun turnFromLeftButton() {
        val rightToLeft = direction == ComicReadingDirection.RIGHT_TO_LEFT
        turn(forward = rightToLeft)
    }

    fun turnFromRightButton() {
        val rightToLeft = direction == ComicReadingDirection.RIGHT_TO_LEFT
        turn(forward = !rightToLeft)
    }

    private fun turn(forward: Boolean) {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        // A tap while the last turn still animates counts from the page it
        // is heading to; past the first or last page nothing happens.
        val base = pageRequest ?: currentPage
        val target = if (forward) base + 1 else base - 1
        if (target in 0 until count) {
            dismissCard()
            pageRequest = target
        }
    }

    // MARK: Taps & Manual Boxing

    /**
     * A tap at [unit] on [page]; [touchedAtUptimeMillis] is when the finger
     * went down ([SystemClock.uptimeMillis], as pointer events carry it), so
     * the timings include any wait for a double tap.
     */
    fun tap(page: Int, unit: Offset?, zone: ComicTapZone, touchedAtUptimeMillis: Long? = null) {
        val touchedAt = touchedAtNanos(touchedAtUptimeMillis)
        // 框选模式: the next drag draws the box; a tap neither reads nor turns.
        if (boxSelectionMode) return
        // A tap off the handles ends a long-press selection (§7.2); on blank
        // page its card closes too, as the reading below finds nothing.
        if (textSelection != null) clearSelection()
        val reader = textReader
        if (unit == null || reader == null) {
            turnOrToggle(zone)
            return
        }
        // An edge tap turns at once unless it lands on text this page already
        // knows (a pre-scanned balloon or a block read before); finding and
        // reading text first made turning slow, and missed taps did nothing.
        if (graph.translationSettings.preferences.value.readerEdgeMode == com.jerreader.shared.translation.ReaderEdgeMode.FULL &&
            zone != ComicTapZone.MIDDLE && !isOnKnownText(reader, page, unit)
        ) {
            turnOrToggle(zone)
            return
        }
        val x = unit.x.toDouble()
        val y = unit.y.toDouble()
        tapOrigin = unit
        startReading(
            page = page,
            kind = ComicReadRequests.Kind.TAP,
            touchedAtNanos = touchedAt,
            zone = zone,
            locate = { it.locatedBlock(page, x, y) },
            read = { reader, _ -> reader.read(page, x, y) },
            // A page not analysed yet: the window around the finger first (§4.2).
            quick = { r, image, onLocated -> r.quickRead(page, image, x, y, onLocated) }
        )
    }

    /** A box dragged on [page] (after a long press, or in 框选模式). */
    fun box(page: Int, rect: ComicUnitRect) {
        val touchedAt = System.nanoTime()
        boxSelectionMode = false
        // A long press on no text that became this box: the box's own request takes its hold on 预扫 over.
        selectionRequest = null
        startReading(
            page = page,
            kind = ComicReadRequests.Kind.BOX,
            touchedAtNanos = touchedAt,
            zone = ComicTapZone.MIDDLE,
            locate = { it.locatedBlock(page, rect) },
            read = { reader, image -> reader.read(page, rect, original = image) }
        )
    }

    private fun cardArea(page: Int, block: MangaReadBlock): ComicUnitRect {
        if (!block.isManual) return block.cardAvoidanceBounds()
        val state = graph.comicStates.state(bookId)
        val outlines = textReader?.enclosedBounds(page).orEmpty().filterNot { state.isNotText(page, it) }
        return block.cardAvoidanceBounds(outlines)
    }

    private fun isOnKnownText(reader: MangaPageTextReader, page: Int, unit: Offset): Boolean {
        val state = graph.comicStates.state(bookId)
        val x = unit.x.toDouble()
        val y = unit.y.toDouble()
        val blocks = reader.knownBlocks(page).map { it.bounds } + reader.enclosedBounds(page).orEmpty()
        return blocks.any { bounds -> bounds.contains(x, y) && !state.isNotText(page, bounds) }
    }

    /** Whether [request] may still show anything: the latest, on the page on screen. */
    private fun isLive(request: ComicReadRequests.Request): Boolean = requests.isCurrent(request, currentPage)

    /**
     * Reads one request (2.2.3 §4): the page's background reading waits for
     * it, the block's lines show as soon as geometry finds them, 正在识字…
     * after 350 ms, and the result only while the request is still the
     * latest on the page on screen. Each step's time goes to the log.
     */
    private fun startReading(
        page: Int,
        kind: ComicReadRequests.Kind,
        touchedAtNanos: Long,
        zone: ComicTapZone,
        locate: suspend (MangaPageTextReader) -> MangaReadBlock?,
        read: suspend (MangaPageTextReader, Bitmap?) -> MangaReadOutcome,
        /**
         * The quick read of a tap (§4.2): it hands the balloon it found to
         * its third argument before reading it, so it is outlined as a
         * located block is.
         */
        quick: (suspend (MangaPageTextReader, Bitmap, suspend (MangaReadBlock) -> Unit) -> MangaReadOutcome?)? = null
    ) {
        val reader = textReader ?: return
        val request = beginInteraction(page, kind, touchedAtNanos)
        val trace = ComicTapTrace(request.serial, page, kind, touchedAtNanos, prescanOn = prescans)
        readJob = scope.launch {
            val activity = launch {
                delay(READING_INDICATOR_DELAY_MILLIS)
                if (isLive(request)) readingIndicator = request.serial
            }
            var ending = "cancelled"
            try {
                val image = bitmap(page)
                trace.mark(ComicTapTrace.Stage.BITMAP)
                trace.pageCached = reader.isPrepared(page)
                // A page not analysed yet: a balloon found whole in the window
                // around the finger is read at once (§4.2); otherwise as usual.
                val quickOutcome = if (quick != null && image != null && !reader.isPrepared(page)) {
                    quick(reader, image) { located ->
                        // The balloon the window found is outlined while it
                        // is read, as a located block is on an analysed page
                        // (§4.4, as iOS); it goes with the request as below.
                        if (isLive(request)) {
                            locatedPreview = ComicLocatedPreview(request.serial, page, located)
                        }
                    }.also { found ->
                        trace.mark(ComicTapTrace.Stage.QUICK)
                        trace.quickRead = found != null
                    }
                } else {
                    null
                }
                val outcome = quickOutcome ?: run {
                    // Shared with the page scan preparing the same page, if it is.
                    if (image != null) reader.prepare(page, image)
                    trace.mark(ComicTapTrace.Stage.ANALYSIS)
                    val located = locate(reader)
                    trace.mark(ComicTapTrace.Stage.LOCATED)
                    trace.located = located != null
                    trace.blockCached = located?.let { found ->
                        reader.knownBlocks(page).any { it.bounds.matches(found.bounds) }
                    }
                    // Where the finger landed, before the text is read (§4.4).
                    if (located != null && isLive(request)) {
                        locatedPreview = ComicLocatedPreview(request.serial, page, located)
                    }
                    trace.mark(ComicTapTrace.Stage.OCR_START)
                    read(reader, image).also { result ->
                        trace.mark(ComicTapTrace.Stage.OCR_END)
                        if (kind == ComicReadRequests.Kind.BOX && isLive(request) &&
                            result is MangaReadOutcome.Found && reader.enclosedBounds(page) == null
                        ) reader.findEnclosedBounds(page)
                    }
                }
                if (!isLive(request)) {
                    // A late result: no card, no notice, nothing cleared (§4.3).
                    ending = "stale"
                    return@launch
                }
                requests.finish(request)
                // The text is out: 正在识字… and the dashed lines go at once.
                activity.cancel()
                clearScreen(of = request)
                ending = outcome.traceName
                handle(outcome, page, zone, kind, trace)
            } finally {
                activity.cancel()
                clearScreen(of = request)
                prescan.resumeAfterTap(request.serial)
                if (!trace.logged) {
                    trace.logged = true
                    Log.d(ComicTapTrace.TAG, trace.line(ending))
                }
            }
        }
    }

    /**
     * A new request on [page]: the one under way stops counting (first, so
     * whatever it does as it stops, even at once inside cancel, shows
     * nothing), the page's background reading waits for the new one (§4.2),
     * and the old one's 正在识字… and dashed lines go.
     */
    private fun beginInteraction(
        page: Int,
        kind: ComicReadRequests.Kind,
        touchedAtNanos: Long = System.nanoTime()
    ): ComicReadRequests.Request {
        val previous = readJob
        val request = requests.begin(page, kind, touchedAtNanos)
        prescan.pauseForTap(page, request.serial)
        previous?.cancel()
        readJob = null
        readingIndicator = null
        locatedPreview = null
        return request
    }

    /** Takes away what [of] put on screen; what a newer request shows stays. */
    private fun clearScreen(of: ComicReadRequests.Request) {
        readingIndicator = ComicReadRequests.clearing(readingIndicator, of)
        if (locatedPreview?.serial == of.serial) locatedPreview = null
    }

    /**
     * 取消 (2.2.3 §4.4), and what a page turn, closing the card or leaving
     * does: the request under way is dropped, its reading stops and its
     * 正在识字… and dashed lines go. The page's background reading resumes.
     */
    fun cancelReading() {
        requests.invalidate()
        readJob?.cancel()
        readJob = null
        readingIndicator = null
        locatedPreview = null
    }

    /** 框选 and 调整范围: the reading stops and the next drag on the page draws a box. */
    fun beginBoxSelection() {
        dismissCard()
        clearSelection()
        pageTranslation.showOriginal(currentPage)
        boxSelectionMode = true
    }

    /** 取消 on 框选模式's hint, or Back. */
    fun endBoxSelection() {
        boxSelectionMode = false
    }

    // MARK: Long-press selection (2.2.3 §7.2)

    /**
     * A long press at [unit] on [page]: what is under it is looked up by
     * geometry (nothing is read while the finger is down). On text, the
     * piece under the finger is selected ([PressPhase.FOUND]); elsewhere the
     * press drags a free box as before ([PressPhase.MISSING]). The page does
     * not turn and its background reading waits meanwhile.
     */
    fun pressText(page: Int, unit: Offset) {
        longPressAtUptime = SystemClock.uptimeMillis()
        clearSelection()
        // Text is selected on the page as it is (2.5.0): a translated page shows 原图.
        pageTranslation.showOriginal(page)
        val reader = textReader
        val request = beginInteraction(page, ComicReadRequests.Kind.SELECTION)
        selectionRequest = request
        pendingLift = null
        if (reader == null || page != currentPage) {
            pressPhase = PressPhase.MISSING
            return
        }
        pressPhase = PressPhase.PENDING
        val x = unit.x.toDouble()
        val y = unit.y.toDouble()
        pressJob = scope.launch {
            val target = reader.selectionTarget(page, x, y)
            if (!isLive(request) || selectionRequest?.serial != request.serial) return@launch
            if (target == null || target.segments.isEmpty()) {
                pressPhase = PressPhase.MISSING
                pendingLift?.let { endPress(it.point, it.box) }
                return@launch
            }
            textSelection = ComicTextSelection(page, target, x, y, target.index, target.index)
            pressPhase = PressPhase.FOUND
            pendingLift?.let { endPress(it.point, it.box) }
        }
    }

    /** The long-pressing finger moved on to [unit]: the selection runs from the pressed piece to there. */
    fun extendPressedSelection(unit: Offset) {
        val selection = textSelection ?: return
        if (pressPhase != PressPhase.FOUND) return
        val index = selection.target.nearestSegment(unit.x.toDouble(), unit.y.toDouble())
        textSelection = selection.extendedFromPress(index)
    }

    /**
     * The long-pressing finger lifted: a selection is read now (or once the
     * lookup comes back); a press on no text that dragged nothing ends here.
     */
    fun endPress(point: Offset, rect: ComicUnitRect?) {
        pendingLift = null
        when (pressPhase) {
            PressPhase.PENDING -> pendingLift = Lift(point, rect)
            PressPhase.FOUND -> {
                extendPressedSelection(point)
                pressPhase = PressPhase.NONE
                readSelection()
            }
            PressPhase.MISSING -> {
                pressPhase = PressPhase.NONE
                val request = selectionRequest
                if (rect != null && request != null && isLive(request)) box(currentPage, rect)
                else releaseSelectionHold()
            }
            PressPhase.NONE -> Unit
        }
    }

    /**
     * A handle is taken: the old card goes (the selection stays), and
     * nothing is read nor turned until it is let go.
     */
    fun beginHandleDrag() {
        val selection = textSelection ?: return
        closeCard(keepSelection = true)
        selectionRequest = beginInteraction(selection.page, ComicReadRequests.Kind.SELECTION)
    }

    /** [handle] dragged to [unit]: it snaps to the nearest whole piece of the same block. */
    fun dragHandle(handle: ComicTextSelection.Handle, unit: Offset) {
        val selection = textSelection ?: return
        val index = selection.target.nearestSegment(unit.x.toDouble(), unit.y.toDouble())
        val next = selection.moving(handle, index)
        if (next != selection) textSelection = next
    }

    /** The handle was let go: the pieces between the handles are read. */
    fun endHandleDrag() {
        if (textSelection == null) {
            releaseSelectionHold()
            return
        }
        readSelection()
    }

    /** TalkBack's 扩展 / 收缩 on a handle: one piece more or less there, then read. */
    fun stepSelection(handle: ComicTextSelection.Handle, delta: Int) {
        val selection = textSelection ?: return
        val next = selection.stepped(handle, delta)
        if (next == selection) return
        closeCard(keepSelection = true)
        textSelection = next
        readSelection()
    }

    /** The selection and its handles go (a tap elsewhere, a turn, zooming, a closed card). */
    fun clearSelection() {
        pressJob?.cancel()
        pressJob = null
        pressPhase = PressPhase.NONE
        pendingLift = null
        if (textSelection != null) textSelection = null
        releaseSelectionHold()
    }

    /** The page's background reading, held for a press or handle drag, goes on. */
    private fun releaseSelectionHold() {
        val request = selectionRequest ?: return
        selectionRequest = null
        requests.finish(request)
        prescan.resumeAfterTap(request.serial)
    }

    /** Reads only the selected pieces and opens the card as for a tap (§7.2). */
    private fun readSelection() {
        val selection = textSelection ?: return releaseSelectionHold()
        if (selection.page != currentPage) {
            clearSelection()
            return
        }
        // The reading's own request takes the hold on 预扫 over.
        selectionRequest = null
        startReading(
            page = selection.page,
            kind = ComicReadRequests.Kind.SELECTION,
            touchedAtNanos = System.nanoTime(),
            zone = ComicTapZone.MIDDLE,
            locate = { null },
            read = { reader, _ ->
                reader.readSelection(selection.page, selection.anchorX, selection.anchorY, selection.from, selection.to)
            }
        )
    }

    /**
     * 手输 (2.2.3 §4.4): the reading stops and a card opens with no text,
     * editing 输入原文 in place (2.6.0; a dialog before). What is typed is
     * translated; where a block was located, it is also kept as that block's
     * 原文修订 once that is saved.
     */
    fun enterTextManually() {
        val reading = requests.current
        val page = reading?.page ?: currentPage
        val located = locatedPreview?.takeIf { it.serial == reading?.serial && it.page == page }?.block
        if (page != currentPage) {
            cancelReading()
            return
        }
        openManualEntry(page, located?.copy(text = "", isPartial = false))
    }

    /**
     * 手输 on 这里没认出字 (2.6.0): the same blank 输入原文 as 手输, for the
     * block the tap found and could not read, so what is typed is kept for it.
     */
    fun enterTextForMissedBlock() {
        val target = noticeTypingTarget ?: return
        dismissNotice()
        if (target.page != currentPage) return
        val bounds = target.bounds
        openManualEntry(
            target.page,
            MangaReadBlock(
                text = "",
                isEnclosed = false,
                isManual = true,
                isSoundEffect = false,
                bounds = bounds,
                textBounds = bounds,
                isVertical = bounds.height > bounds.width,
                language = textReader?.languageOf("") ?: MangaTextLanguage.resolved(language, "")
            )
        )
    }

    /** The notice above the page goes, with its 手输. */
    private fun dismissNotice() {
        noticeJob?.cancel()
        notice = null
        noticeTypingTarget = null
    }

    /** A card with no text yet, editing 输入原文; [located] is the block it is for, null for none. */
    private fun openManualEntry(page: Int, located: MangaReadBlock?) {
        stashDraft()
        clearSelection()
        // A request of its own, which drops the reading under way.
        requests.begin(page, ComicReadRequests.Kind.MANUAL)
        readJob?.cancel()
        readJob = null
        readingIndicator = null
        locatedPreview = null
        graph.speechService.stop()
        translateJob?.cancel()
        visionJob?.cancel()
        visionJob = null
        isCurrentCardFavorited = false
        aiActions.reset()
        cardTrace = null
        val block = located ?: MangaReadBlock(
            text = "",
            isEnclosed = false,
            isManual = true,
            isSoundEffect = false,
            bounds = NO_PLACE,
            textBounds = NO_PLACE,
            isVertical = false,
            language = textReader?.languageOf("") ?: MangaTextLanguage.resolved(language, "")
        )
        // No highlight until the text is typed, as iOS; the located block is
        // highlighted then ([submitManualText]).
        highlight = null
        selectionViewportBounds = null
        chromeVisible = false
        val next = ComicCardState(
            id = ++cardCounter,
            page = page,
            block = block,
            context = null,
            sourceLanguage = cardSourceLanguage("", block.language),
            translationState = TranslationCardState.Loading(""),
            hasLocation = located != null,
            isManualEntry = true,
            sourceChoice = fixedSourceLanguage()
        )
        card = next
        // 输入原文 is 修订 in the card's 原文 section (2.6.0).
        sourceExpanded = true
        correctionDraft = ComicCorrectionDraft(
            cardId = next.id,
            text = located?.let { stashedDraft(page, it.bounds) }.orEmpty(),
            isManualEntry = true,
            remembers = located != null
        )
    }

    /** What 输入原文's 翻译 does: translate, and keep it as the block's 原文修订 where there is one. */
    private fun submitManualText(current: ComicCardState, text: String) {
        val typed = text.trim()
        requests.current?.takeIf { it.kind == ComicReadRequests.Kind.MANUAL }?.let { requests.finish(it) }
        if (typed.isEmpty()) {
            if (current.block.text.isEmpty()) dismissCard()
            return
        }
        if (current.hasLocation) {
            highlight = ComicHighlight(
                current.page,
                current.block.highlightRects,
                cardArea(current.page, current.block),
                current.block
            )
        }
        showCorrected(current, typed)
        if (!current.hasLocation) return
        val bounds = current.block.bounds
        forgetDraft(current.page, bounds)
        correctionBlocks[ComicStateEditor.Action.Correct(current.page, bounds, typed)] = current.block
        applyStateEdits(stateEditor.correct(current.page, bounds, recognized = null, text = typed))
    }

    private fun touchedAtNanos(uptimeMillis: Long?): Long {
        val now = System.nanoTime()
        if (uptimeMillis == null) return now
        val ago = (SystemClock.uptimeMillis() - uptimeMillis).coerceIn(0L, 10_000L)
        return now - ago * 1_000_000L
    }

    private val MangaReadOutcome.traceName: String
        get() = when (this) {
            is MangaReadOutcome.Found -> if (block.isPartial) "partial" else "found"
            is MangaReadOutcome.Unreadable -> "unreadable"
            MangaReadOutcome.PageFurniture -> "furniture"
            MangaReadOutcome.Nothing -> "nothing"
        }

    private fun handle(
        outcome: MangaReadOutcome,
        page: Int,
        zone: ComicTapZone,
        kind: ComicReadRequests.Kind,
        trace: ComicTapTrace? = null
    ) {
        // A box or a selection was asked for: no 这不是字 check, no page turn.
        val manual = kind != ComicReadRequests.Kind.TAP
        val missedNotice = when (kind) {
            ComicReadRequests.Kind.SELECTION -> "选中的字没认出来。可以拖动两端调整范围，或改用框选、手输。"
            else -> "框里没认出字。框得紧一点、只框住字再试一次。"
        }
        val state = graph.comicStates.state(bookId)
        when (outcome) {
            is MangaReadOutcome.Found -> {
                if (!manual && state.isNotText(page, outcome.block.bounds)) {
                    turnOrToggle(zone)
                    return
                }
                val corrected = state.correction(page, outcome.block.bounds, recognized = outcome.block.text)
                val block = corrected
                    ?.let { text ->
                        outcome.block.copy(
                            text = text,
                            isSoundEffect = false,
                            language = textReader?.typedLanguageOf(text) ?: outcome.block.language,
                            isPartial = false
                        )
                    } ?: outcome.block
                // A selection is translated with its whole block around it,
                // when the page has read that block (§7.2).
                val selectionContext = if (kind == ComicReadRequests.Kind.SELECTION) {
                    textSelection?.takeIf { it.page == page }?.let { textReader?.knownText(page, it.target.block.bounds) }
                } else {
                    null
                }
                present(
                    block,
                    page,
                    trace,
                    contextOverride = selectionContext,
                    isRevised = corrected != null,
                    recognizedBlock = outcome.block
                )
                if (kind == ComicReadRequests.Kind.TAP) tapOrigin?.let { at ->
                    highlight?.takeIf { it.page == page }?.let { tapEffect = ComicTapEffect(it, at, block.text.length) }
                }
            }
            is MangaReadOutcome.Unreadable -> {
                if (!manual && state.isNotText(page, outcome.bounds)) {
                    turnOrToggle(zone)
                    return
                }
                // What the reader typed here with 手输 (2.6.0) is this block's text.
                state.correction(page, outcome.bounds)?.let { typed ->
                    present(
                        MangaReadBlock(
                            text = typed,
                            isEnclosed = false,
                            isManual = true,
                            isSoundEffect = false,
                            bounds = outcome.bounds,
                            textBounds = outcome.bounds,
                            isVertical = outcome.bounds.height > outcome.bounds.width,
                            language = textReader?.typedLanguageOf(typed) ?: MangaTextLanguage.resolved(language, typed)
                        ),
                        page,
                        trace,
                        isRevised = true
                    )
                    return
                }
                flashJob?.cancel()
                flash = page to outcome.bounds
                flashJob = scope.launch {
                    delay(900)
                    if (flash?.second == outcome.bounds) flash = null
                }
                showNotice(
                    if (manual) missedNotice
                    else "这里没认出字。可以长按后拖出一个框，只框住字再试。",
                    // 2.6.0: 手输 on the notice, kept for this block; a while longer to reach it.
                    forMillis = MISSED_NOTICE_MILLIS
                )
                noticeTypingTarget = ComicMissedBlock(page, outcome.bounds)
            }
            MangaReadOutcome.PageFurniture, MangaReadOutcome.Nothing -> {
                if (manual) showNotice(missedNotice) else turnOrToggle(zone)
            }
        }
    }

    private fun turnOrToggle(zone: ComicTapZone) {
        val forward = ComicTapArbiter.turnsForward(zone, direction == ComicReadingDirection.RIGHT_TO_LEFT)
        when {
            forward != null -> turn(forward)
            card != null -> dismissCard()
            else -> chromeVisible = !chromeVisible
        }
    }

    internal fun showNotice(message: String, forMillis: Long? = 2_400) {
        noticeJob?.cancel()
        notice = message
        // A notice of its own offers 手输 only when the caller says so again.
        noticeTypingTarget = null
        if (forMillis != null) {
            noticeJob = scope.launch {
                delay(forMillis)
                if (notice == message) {
                    notice = null
                    noticeTypingTarget = null
                }
            }
        }
    }

    // MARK: Floating Translation Card & Sound Lookup

    private fun present(
        block: MangaReadBlock,
        page: Int,
        trace: ComicTapTrace? = null,
        contextOverride: String? = null,
        /** [block]'s text is a 原文修订 kept for this book (2.6.0). */
        isRevised: Boolean = false,
        /** The block as read off the page, for 撤销 of a 原文修订 (2.6.0). */
        recognizedBlock: MangaReadBlock? = null
    ) {
        if (textReader == null) return
        graph.speechService.stop()
        visionJob?.cancel()
        visionJob = null
        isCurrentCardFavorited = false
        aiActions.reset()
        stashDraft()
        correctionDraft = null
        // The text's own lines, not the whole balloon (2.2.3 §4.4), as one outline (2.5.0).
        // The card keeps clear of the readings too: the outline takes them in.
        highlight = ComicHighlight(
            page,
            block.highlightRects,
            cardArea(page, block),
            block
        )
        chromeVisible = false
        // Only a selection may supply its own block. Neighbouring balloons are separate dialogue.
        val context = contextOverride?.takeIf { it.isNotBlank() && it != block.text }
        val detectedSource = cardSourceLanguage(block.text, block.language)
        val policyLanguage = when (detectedSource) {
            LanguageCode.JAPANESE -> MangaTextLanguage.JAPANESE
            LanguageCode.CHINESE_SIMPLIFIED -> MangaTextLanguage.CHINESE
            LanguageCode.ENGLISH -> MangaTextLanguage.ENGLISH
        }
        val trySoundLookup = detectedSource == LanguageCode.JAPANESE &&
            MangaTextPolicy.prefersDictionaryLookup(block.text, block.isSoundEffect, policyLanguage)
        val next = ComicCardState(
            id = ++cardCounter,
            page = page,
            block = block,
            context = context,
            sourceLanguage = detectedSource,
            translationState = TranslationCardState.Loading(block.text),
            soundLookup = null,
            prefersSoundLookup = trySoundLookup,
            isRevised = isRevised,
            recognizedBlock = recognizedBlock,
            sourceChoice = fixedSourceLanguage()
        )
        card = next
        cardTrace = trace?.let { timings ->
            timings.mark(ComicTapTrace.Stage.EDITABLE)
            next.id to timings
        }
        startCardWork(next)
    }

    /** The separate line once the card's translation is in (2.2.3 §4.1); once per tapped card. */
    private fun logTranslation(cardId: Long, source: String) {
        val (id, trace) = cardTrace ?: return
        if (id != cardId) return
        cardTrace = null
        Log.d(ComicTapTrace.TAG, trace.translationLine(source, trace.millis(ComicTapTrace.Stage.EDITABLE)))
    }

    private fun startCardWork(
        initial: ComicCardState,
        ignoreCache: Boolean = false,
        /** 语言 changed the source language: the block is read again by this reader before it is translated (2.9.0). */
        readAgainWith: MangaPageTextReader? = null
    ) {
        translateJob?.cancel()
        // Only the latest request's line is up; an older one cancelled here must not clear a newer one.
        val serial = ++rereadSerial
        rereadActivity = readAgainWith?.let {
            "正在按${initial.sourceChoice?.let { choice -> TranslationCardLanguagePolicy.name(choice) } ?: "原来的"}重新识字…"
        }
        translateJob = scope.launch {
            val target = if (readAgainWith != null) {
                try {
                    readAgain(initial, readAgainWith)
                } finally {
                    if (rereadSerial == serial) rereadActivity = null
                } ?: return@launch
            } else {
                initial
            }
            if (target.prefersSoundLookup && !ignoreCache) {
                // 2.2.2 §6.5: the device's dictionaries only, as on iOS; the
                // general lookup chain would go on to Wiktionary and the AI.
                val hit = try {
                    withContext(Dispatchers.IO) {
                        ComicSoundLookupFlow.lookUp(
                            text = target.block.text,
                            context = target.context,
                            targetLanguage = graph.translationSettings.preferences.value.targetLanguage,
                            local = localLookup
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }

                if (card?.id != target.id) return@launch
                if (hit != null) {
                    logTranslation(target.id, "dictionary")
                    card = card?.copy(
                        soundLookup = hit.lookup,
                        translationState = TranslationCardState.Success(
                            sourceText = target.block.text,
                            result = hit.result,
                            context = target.context
                        )
                    )
                    scope.launch {
                        runCatching {
                            graph.learningRecords.recordLookup(
                                explanation = hit.explanation.copy(sentenceContext = target.block.text),
                                sourceBookId = bookId,
                                sourceBookTitle = title.ifEmpty { null },
                                encounter = comicEncounter(
                                    target,
                                    sentence = target.block.text,
                                    translation = hit.result.translatedText,
                                    soundEffect = true
                                )
                            )
                        }
                    }
                    return@launch
                }
            }
            // Not in the local dictionary, or 重新翻译: the card is translated
            // as any other and no longer says 词典; the service names itself.
            if (card?.id == target.id && card?.prefersSoundLookup == true) {
                card = card?.copy(prefersSoundLookup = false)
            }
            streamTranslation(target, ignoreCache = ignoreCache)
        }
    }

    private suspend fun streamTranslation(target: ComicCardState, ignoreCache: Boolean = false) {
        val preferences = graph.translationSettings.preferences.value
        // The card's own pair (2.9.0): the target a reader picked in 语言, else the settings'.
        val targetLanguage = target.targetLanguage ?: preferences.targetLanguage
        // 2.9.0: a block already in Chinese for a Chinese target shows what was read, marked 已是中文: no request, no usage.
        if (ComicPageTranslationPolicy.isAlreadyChinese(target.sourceLanguage, targetLanguage)) {
            if (card?.id == target.id) {
                logTranslation(target.id, "alreadyChinese")
                card = card?.copy(soundLookup = null, translationState = alreadyChineseState(target))
            }
            return
        }
        if (target.sourceLanguage == targetLanguage) {
            if (card?.id == target.id) {
                logTranslation(target.id, "sameLanguage")
                card = card?.copy(
                    translationState = TranslationCardState.Failure(
                        sourceText = target.block.text,
                        message = "原文与目标语言相同，请在设置中选择其他目标语言。",
                        canRetry = false
                    )
                )
            }
            return
        }
        // A block 整页翻译 translated (2.5.0): its card shows that, with no new request.
        // Not for a card whose languages the reader changed: that page was translated for the settings' pair.
        if (!ignoreCache && target.hasLocation && !target.languagesChanged) {
            pageTranslation.translationFor(target.page, target.block.bounds, target.block.text)?.let { translated ->
                showPageTranslation(target, translated, preferences.targetLanguage)
                return
            }
        }
        // 重新翻译 on a block 整页翻译 translated: the new answer replaces the page's (2.5.0).
        val replacesPage = ignoreCache && target.hasLocation && !target.languagesChanged
        val request = TranslationRequest(
            text = target.block.text,
            sourceLanguage = target.sourceLanguage,
            targetLanguage = targetLanguage,
            context = target.context,
            ignoreCache = ignoreCache,
            // 读过的句子 (2.10.0): the comic, the page and, when it is known, the place of the bubble.
            reading = com.jerreader.shared.translation.ReadingOrigin(
                bookId = bookId,
                bookTitle = title.ifEmpty { null },
                sourceKind = com.jerreader.shared.translation.ReadingOrigin.SOURCE_KIND_COMIC,
                origin = com.jerreader.shared.translation.ReadingOrigin.ORIGIN_CARD,
                pageIndex = target.page,
                locatorJson = pageLocatorJson(target.page, (loadState as? ComicLoadState.Ready)?.pageCount ?: (target.page + 1)),
                regionJson = if (target.hasLocation) ComicCrop.regionJson(target.block.bounds) else null
            )
        )
        TranslationCardStreaming.translate(
            request = request,
            service = graph.translationService,
            isCurrent = { card?.id == target.id },
            publish = { nextState ->
                if (card?.id == target.id) {
                    when {
                        nextState is TranslationCardState.Success && !nextState.isStreaming -> logTranslation(target.id, "done")
                        nextState is TranslationCardState.Failure -> logTranslation(target.id, "failed")
                    }
                    card = card?.copy(soundLookup = null, translationState = nextState)
                    if (nextState is TranslationCardState.Success && !nextState.isStreaming) {
                        if (replacesPage) {
                            pageTranslation.replaceTranslation(
                                page = target.page,
                                bounds = target.block.bounds,
                                text = target.block.text,
                                translated = nextState.result.translatedText,
                                providerIdentifier = nextState.result.providerIdentifier
                            )
                        }
                        countCardLookup(target.id, nextState)
                        scope.launch {
                            val saved = runCatching {
                                graph.learningRecords.isTranslationFavorited(target.block.text, nextState.result, bookId, target.page)
                            }.getOrDefault(false)
                            if (card?.id == target.id) {
                                isCurrentCardFavorited = saved
                            }
                        }
                    }
                }
            },
            unavailableMessage = "暂时无法翻译，请检查翻译设置后重试。"
        )
    }

    /**
     * The card of a block that is already Chinese (2.9.0): the reading itself
     * is the finished text, from no service (no usage counted, no lookup
     * kept); the card's caption says 已是中文.
     */
    private fun alreadyChineseState(target: ComicCardState): TranslationCardState.Success =
        TranslationCardState.Success(
            sourceText = target.block.text,
            result = ComicCardLanguages.alreadyChineseResult(target.block.text),
            context = null
        )

    /** The card of a block 整页翻译 translated: the page's translation, as a finished answer. */
    private fun showPageTranslation(
        target: ComicCardState,
        translated: ComicPageTranslationController.BlockTranslation,
        targetLanguage: LanguageCode
    ) {
        if (card?.id != target.id) return
        val name = pageTranslationProviderName()
        val result = TranslationResult(
            translatedText = translated.text,
            sourceLanguage = target.sourceLanguage,
            targetLanguage = targetLanguage,
            // Who translated the block, as the page's result or kept entry says.
            providerIdentifier = translated.providerIdentifier,
            answerSource = AIAnswerSource(modelName = name ?: "本机翻译", isAIModel = name != null)
        )
        val success = TranslationCardState.Success(
            sourceText = target.block.text,
            result = result,
            context = target.context
        )
        logTranslation(target.id, "page")
        card = card?.copy(soundLookup = null, translationState = success)
        countCardLookup(target.id, success)
        scope.launch {
            val saved = runCatching {
                graph.learningRecords.isTranslationFavorited(target.block.text, result, bookId, target.page)
            }.getOrDefault(false)
            if (card?.id == target.id) isCurrentCardFavorited = saved
        }
    }

    /**
     * The language to translate [text] from. A book without a language tag
     * goes by what was read ([MangaTextLanguage.resolved], as the text reader
     * tidied and judged it: [readLanguage] when the block came from it); a
     * tagged book keeps its rule: kana is Japanese, Latin without CJK is
     * English, otherwise the book's language.
     */
    private fun detectSourceLanguage(text: String, readLanguage: MangaTextLanguage? = null): LanguageCode {
        val bookTag = language?.trim()?.takeIf(String::isNotEmpty)
        if (bookTag == null) {
            return (readLanguage ?: MangaTextLanguage.resolved(null, text)).languageCode
        }
        // 2.9.0: a block the reader judged to be in the other CJK language than
        // the book's (by its own script: 已是中文) keeps that language.
        if (readLanguage != null && readLanguage != MangaTextLanguage.fromBookLanguage(bookTag)) {
            return readLanguage.languageCode
        }
        if (text.any { it in '\u3040'..'\u30FF' }) return LanguageCode.JAPANESE
        val hasLatin = text.any { it in 'A'..'Z' || it in 'a'..'z' }
        val hasCjk = text.any { it in '\u4E00'..'\u9FFF' }
        if (hasLatin && !hasCjk) return LanguageCode.ENGLISH
        return when (MangaPageTextReader.language(bookTag)) {
            MangaPageTextReader.Language.ENGLISH -> LanguageCode.ENGLISH
            MangaPageTextReader.Language.CHINESE -> LanguageCode.CHINESE_SIMPLIFIED
            MangaPageTextReader.Language.JAPANESE -> LanguageCode.JAPANESE
        }
    }

    private val MangaTextLanguage.languageCode: LanguageCode
        get() = when (this) {
            MangaTextLanguage.JAPANESE -> LanguageCode.JAPANESE
            MangaTextLanguage.CHINESE -> LanguageCode.CHINESE_SIMPLIFIED
            MangaTextLanguage.ENGLISH -> LanguageCode.ENGLISH
        }

    fun retry() {
        if (isRetryCoolingDown) return
        val current = card ?: return
        // iOS greys 重新翻译 out for 5 seconds instead of saying anything.
        isRetryCoolingDown = true
        retryCooldownJob?.cancel()
        retryCooldownJob = scope.launch {
            delay(RETRY_COOLDOWN_MILLIS)
            isRetryCoolingDown = false
        }
        aiActions.reset()
        val next = current.copy(
            soundLookup = null,
            translationState = TranslationCardState.Loading(current.block.text)
        )
        card = next
        startCardWork(next, ignoreCache = true)
    }

    fun dismissCard() {
        closeCard(keepSelection = false)
    }

    // MARK: 窗口点按仲裁 (2.10.0)

    private var windowClosedAtUptime: Long? = null
    private var longPressAtUptime: Long? = null
    private var pageEndedAtUptime: Long? = null

    /**
     * Whether a card is on screen, or one was closed so lately that its protection window
     * (250 ms) still holds: only then does a tap need [arbitrateWindowTap].
     */
    fun windowTapNeedsArbitration(): Boolean {
        if (card != null) return true
        val closedAt = windowClosedAtUptime ?: return false
        return SystemClock.uptimeMillis() - closedAt < ReaderTapArbitration.WINDOW_CLOSE_PROTECTION_MS
    }

    /**
     * A tap at [xDp] on a page [widthDp] wide while the window may be open (2.10.0 SPEC 2.4):
     * [ReaderTapArbitration] decides it, with the comic's edges (44 dp or 12%) and the protection
     * windows after a turn, a long press and a closed window. [ReaderTapArbitration.Action.CLOSE_WINDOW]
     * closes the card here; the caller drops the tap for it and for [ReaderTapArbitration.Action.NONE]
     * and otherwise goes on as it always did (every other answer is the old behaviour). No rule is added here.
     */
    fun arbitrateWindowTap(xDp: Double, widthDp: Double): ReaderTapArbitration.Action {
        val now = SystemClock.uptimeMillis()
        fun since(stamp: Long?) = stamp?.let { (now - it).toDouble() }
        val action = ReaderTapArbitration.decide(
            ReaderTapArbitration.Input(
                windowOpen = card != null,
                inWindow = false,
                outsideTapSetting = graph.translationSettings.preferences.value.windowOutsideTap,
                barsVisible = chromeVisible,
                readingMode = ReaderTapArbitration.ReadingMode.PAGED,
                pageDirection = if (direction == ComicReadingDirection.RIGHT_TO_LEFT)
                    ReaderTapArbitration.PageDirection.RIGHT_TO_LEFT else ReaderTapArbitration.PageDirection.LEFT_TO_RIGHT,
                surface = ReaderTapArbitration.Surface.COMIC,
                x = xDp,
                startX = xDp,
                viewWidth = widthDp,
                hit = ReaderTapArbitration.Hit.TEXT,
                msSinceScrollEnd = since(pageEndedAtUptime),
                msSinceLongPress = since(longPressAtUptime),
                msSinceWindowClosed = since(windowClosedAtUptime)
            )
        )
        if (action == ReaderTapArbitration.Action.CLOSE_WINDOW) dismissCard()
        return action
    }

    /** [keepSelection]: a handle is being dragged, so the selection stays while its old card goes. */
    private fun closeCard(keepSelection: Boolean) {
        if (card != null) windowClosedAtUptime = SystemClock.uptimeMillis()
        graph.speechService.stop()
        // Closing the card also drops a reading still under way (2.2.3 §4.3),
        // and the long-press selection with its handles (§7.2).
        cancelReading()
        if (!keepSelection) clearSelection()
        translateJob?.cancel()
        rereadActivity = null
        visionJob?.cancel()
        aiActions.reset()
        readingLens.dismiss()
        stashDraft()
        correctionDraft = null
        // The next card opens with its 原文 closed (2.6.0).
        sourceExpanded = false
        card = null
        cardTrace = null
        isCurrentCardFavorited = false
        highlight = null
        selectionViewportBounds = null
    }

    fun toggleSpeakCurrentCard() {
        val current = card ?: return
        val text = current.block.text.trim()
        if (text.isEmpty()) return
        if (graph.speechService.isSpeaking.value && graph.speechService.speakingText.value == text) {
            graph.speechService.stop()
            return
        }
        scope.launch {
            try {
                graph.speechService.speak(text, current.sourceLanguage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // iOS tells a failed reading in an alert.
                alertMessage = e.message ?: "无法朗读，请检查系统语音。"
            }
        }
    }

    /**
     * 语言 in the card's 原文 (2.9.0): this card alone is translated again
     * between [pair]. A new source language first reads the block again in
     * that language (the book's own reader for 自动), unless the text is the
     * reader's own (原文修订, 手输) or the block has no place on the page; the
     * answer goes to the translation cache under the new pair as any other.
     */
    fun changeCardLanguages(pair: TranslationLanguagePair) {
        val current = card ?: return
        val settingsTarget = graph.translationSettings.preferences.value.targetLanguage
        val before = TranslationLanguagePair(current.sourceChoice, current.targetLanguage ?: settingsTarget)
        if (!TranslationCardLanguagePolicy.isChange(before, pair)) return
        val sourceChanged = pair.source != current.sourceChoice
        aiActions.reset()
        isCurrentCardFavorited = false
        val readsAgain = ComicCardLanguages.readsAgain(
            sourceChanged = sourceChanged,
            hasLocation = current.hasLocation,
            isRevised = current.isRevised,
            isManualEntry = current.isManualEntry,
            text = current.block.text
        )
        val resolved = when {
            !sourceChanged -> current.sourceLanguage
            // 自动 is judged again from the new reading; until it is in, from the old one.
            else -> pair.source ?: detectSourceLanguage(current.block.text, current.block.language)
        }
        val next = current.copy(
            sourceChoice = pair.source,
            sourceLanguage = resolved,
            targetLanguage = pair.target,
            languagesChanged = true,
            soundLookup = null,
            prefersSoundLookup = false,
            translationState = TranslationCardState.Loading(current.block.text)
        )
        card = next
        startCardWork(
            next,
            readAgainWith = if (readsAgain) readerForChoice(pair.source) else null
        )
    }

    /**
     * The reader that reads in [choice]: the book's own for 自动, or for a
     * language its tag already names; else one made for that language (a book
     * with no tag judges each reading by its text, which is not what a picked
     * language asks for).
     */
    private fun readerForChoice(choice: LanguageCode?): MangaPageTextReader? {
        val book = textReader ?: return null
        if (choice == null) return book
        val wanted = readerLanguage(choice)
        val tag = textReaderTag
        if (tag != null && MangaPageTextReader.language(tag) == wanted) return book
        return languageReaders.getOrPut(wanted) { MangaPageTextReader(choice.tag) }
    }

    private fun readerLanguage(language: LanguageCode): MangaPageTextReader.Language = when (language) {
        LanguageCode.JAPANESE -> MangaPageTextReader.Language.JAPANESE
        LanguageCode.CHINESE_SIMPLIFIED -> MangaPageTextReader.Language.CHINESE
        LanguageCode.ENGLISH -> MangaPageTextReader.Language.ENGLISH
    }

    /**
     * Reads [card]'s block again with [reader] and puts the new reading on the
     * card, which then goes on to be translated; null when the card went on
     * meanwhile. A reading that finds nothing believable leaves the old text,
     * with a notice: the language is still changed for the translation.
     */
    private suspend fun readAgain(card: ComicCardState, reader: MangaPageTextReader): ComicCardState? {
        val fresh = try {
            val image = bitmap(card.page)
            if (image == null) {
                null
            } else {
                reader.prepare(card.page, image)
                val outcome = reader.read(
                    card.page,
                    ComicCardLanguages.readAgainRect(card.block),
                    // 2.9.0: a picked language is read in, not judged again; 自动 is.
                    judgesLanguage = card.sourceChoice == null,
                    original = image
                )
                (outcome as? MangaReadOutcome.Found)?.block?.takeIf { it.text.isNotBlank() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (this.card?.id != card.id) return null
        if (fresh == null) {
            // iOS `按X没有读出字`; 自动 is what iOS calls its own choice.
            val choice = card.sourceChoice?.let { TranslationCardLanguagePolicy.name(it) } ?: "自动"
            showNotice("按${choice}没有读出字，仍用原来的读法")
            return card
        }
        if (fresh.text == card.block.text) return card
        val updated = card.copy(
            block = fresh,
            // 自动 judges the new reading; a picked language stays what it is.
            sourceLanguage = card.sourceChoice ?: detectSourceLanguage(fresh.text, fresh.language),
            recognizedBlock = if (card.recognizedBlock != null) fresh else null,
            translationState = TranslationCardState.Loading(fresh.text)
        )
        this.card = updated
        // The outline follows the new reading's lines.
        highlight = highlight?.takeIf { it.page == card.page }?.let { shown ->
            ComicHighlight(
                shown.page,
                fresh.highlightRects,
                cardArea(shown.page, fresh),
                fresh
            )
        } ?: highlight
        return updated
    }

    /**
     * 本书都用这个源语言 (2.9.0): the language tag of this book becomes
     * [language]'s, as 管理书籍 › 语言 would set it, and the book's reader
     * reads in it from the next tap. The card in hand keeps its own pair.
     */
    fun useSourceLanguageForBook(language: LanguageCode) {
        scope.launch {
            // The language also decides the way a book with no direction of its
            // own turns its pages: write the way it turns now down first, so
            // changing the language never changes the pages' direction.
            val pinned = ComicCardLanguages.directionToPin(graph.comicStates.state(bookId), direction)
            if (pinned != null) {
                val outcome = stateEditor.setDirectionOverride(pinned)
                if (!outcome.isSaved) {
                    showStateNotice(outcome.notice)
                    showNotice("没能先记住这本书的翻页方向，语言没有改。")
                    return@launch
                }
            }
            val saved = runCatching {
                val book = graph.repository.book(bookId) ?: error("book missing")
                graph.repository.updateOrganization(
                    id = book.id,
                    title = book.title,
                    author = book.author,
                    language = language.tag,
                    category = book.category,
                    series = book.series,
                    tags = book.tags
                )
            }.isSuccess
            if (!saved) {
                showNotice("没能记住这本书的语言，请稍后再试。")
                return@launch
            }
            val old = textReader
            val oldTag = textReaderTag
            this@ComicReaderSession.language = language.tag
            bookSourceLanguage = language
            // What a choice equal to the book's own way no longer needs written down follows the new language.
            if (defaultDirection != ComicReadingDirection.WEBTOON) {
                defaultDirection = graph.comicStates.state(bookId).detectedDirection
                    ?: ComicReadingDirection.fallback(language.tag)
            }
            if (old != null && (oldTag == null || MangaPageTextReader.language(oldTag) != readerLanguage(language))) {
                // The book's reader now reads in the new language; the old one
                // stays open for any reading still under way, closed with the session.
                textReader = languageReaders.remove(readerLanguage(language)) ?: MangaPageTextReader(language.tag)
                retiredReaders += old
            }
            textReaderTag = language.tag
            showNotice("已设为本书的源语言：${TranslationCardLanguagePolicy.name(language)}")
        }
    }

    fun changeCurrentSourceLanguage(language: LanguageCode?) {
        val current = card ?: return
        val resolved = language ?: detectSourceLanguage(current.block.text, current.block.language)
        aiActions.reset()
        isCurrentCardFavorited = false
        val next = current.copy(
            sourceLanguage = resolved,
            sourceChoice = language,
            languagesChanged = true,
            soundLookup = null,
            prefersSoundLookup = false,
            translationState = TranslationCardState.Loading(current.block.text)
        )
        card = next
        startCardWork(next, ignoreCache = true)
    }

    // MARK: Card Learning & AI Actions

    fun favoriteCurrentTranslation(result: TranslationResult) {
        val current = card ?: return
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: 1
        val locator = pageLocatorJson(current.page, count)
        val willBeFavorite = !isCurrentCardFavorited
        isCurrentCardFavorited = willBeFavorite
        // iOS stars the translation without a message; only a failure is told.
        scope.launch {
            try {
                if (willBeFavorite) {
                    // A comic line keeps its page, its place on the page and a picture of it (2.7.0).
                    val crop = if (current.hasLocation) makeCrop(current) else null
                    graph.learningRecords.saveTranslationFavorite(
                        sourceText = current.block.text,
                        result = result,
                        bookId = bookId,
                        bookTitle = title.ifEmpty { null },
                        locatorJson = locator,
                        sourceKind = SOURCE_COMIC,
                        pageIndex = current.page,
                        regionJson = if (current.hasLocation) ComicCrop.regionJson(current.block.bounds) else null,
                        cropFileName = crop
                    )
                } else {
                    graph.learningRecords.deleteTranslationFavorite(
                        sourceText = current.block.text,
                        result = result, bookId = bookId, page = current.page
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (card?.id == current.id) isCurrentCardFavorited = !willBeFavorite
                alertMessage = "暂时无法保存译文收藏，请稍后重试。"
            }
        }
    }

    fun addCurrentToVocabulary() {
        val current = card ?: return
        // 2.2.2 §6.5: the same rule as the card's menu and iOS.
        val language = (current.translationState as? TranslationCardState.Success)?.result?.sourceLanguage
            ?: current.sourceLanguage
        val word = VocabularyCandidatePolicy.term(
            current.block.text,
            VocabularyCandidatePolicy.judgedLanguage(current.block.text, language)
        )
        if (word == null) {
            alertMessage = "请先选中一个完整的中、英或日文词语。"
            return
        }
        scope.launch {
            try {
                // The card counts its word once (2.1.0 §8): wait for its own
                // lookup, and if it counted the word, only star that record, as iOS.
                cardLookup?.takeIf { it.first == current.id }?.second?.join()
                val countedKey = countedLookup?.takeIf { it.first == current.id }?.second
                val sentence = encounterSentence(current, word)
                if (countedKey != null) {
                    graph.learningRecords.setWordFavorite(countedKey, true)
                    // The card's hint carries the word's status now (2.7.0).
                    lookupHint?.takeIf { it.first == current.id }?.let { shown ->
                        val withStatus = graph.learningRecords.hintWithStatus(countedKey, shown.second)
                        if (card?.id == current.id) lookupHint = current.id to withStatus
                    }
                    // The picture is made now that the word is kept (spec 7.1.6).
                    graph.learningRecords.collectEncounterCrop(
                        countedKey,
                        comicEncounter(current, sentence, cardTranslation(current), current.block.isSoundEffect, word, collect = true)
                    )
                    if (card?.id == current.id) vocabularyCardId = current.id
                    alertMessage = vocabularyAddedMessage(word)
                    return@launch
                }
                val existingLookup = current.soundLookup?.explanation
                val explanation = existingLookup ?: runCatching {
                    withContext(Dispatchers.IO) {
                        graph.localLexicalLookupService.lookup(
                            word = word,
                            sentenceContext = sentence,
                            language = current.sourceLanguage
                        )
                    }
                }.getOrNull() ?: (current.translationState as? TranslationCardState.Success)
                    ?.takeIf { !it.isStreaming && it.result.translatedText.isNotBlank() }
                    ?.let { success ->
                        WordExplanation(
                            surfaceForm = word,
                            lemma = null,
                            reading = null,
                            language = current.sourceLanguage,
                            partOfSpeech = null,
                            sentenceContext = sentence,
                            definitions = listOf(success.result.translatedText),
                            usageNote = "从漫画阅读加入；释义来自本次译文。",
                            providerIdentifier = success.result.providerIdentifier
                        )
                    }
                if (explanation == null) {
                    alertMessage = VOCABULARY_FAILED
                    return@launch
                }
                if (existingLookup == null) {
                    // The card's own lookup counted nothing: this is its one
                    // lookup, and it shows 第 N 次查 · 上次 … (iOS `recordCardLookup`).
                    val encounter = comicEncounter(current, sentence, cardTranslation(current), current.block.isSoundEffect, word, collect = true)
                    val counted = graph.learningRecords.recordCountedLookup(
                        explanation = explanation,
                        sourceBookId = bookId,
                        sourceBookTitle = title.ifEmpty { null },
                        favorite = true,
                        encounter = encounter
                    )
                    countedLookup = current.id to counted.key
                    if (card?.id == current.id) lookupHint = counted.hint?.let { current.id to it }
                    showPreviousEncounter(current.id, counted.key, encounter)
                } else {
                    graph.learningRecords.recordLookup(
                        explanation = explanation,
                        sourceBookId = bookId,
                        sourceBookTitle = title.ifEmpty { null },
                        favorite = true,
                        counted = false,
                        encounter = comicEncounter(current, sentence, cardTranslation(current), soundEffect = true, surface = word, collect = true)
                    )
                }
                if (card?.id == current.id) vocabularyCardId = current.id
                alertMessage = vocabularyAddedMessage(word)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                alertMessage = VOCABULARY_FAILED
            }
        }
    }

    /**
     * A card of one word counts as one lookup of it, once per card (2.1.0 §8,
     * iOS `recordCardLookupIfNeeded`), as the text reader's card does; its 更多
     * then shows 第 N 次查 · 上次 …. A sound effect's dictionary card records
     * its own lookup instead. The lookup is not cancelled by the next card.
     */
    private fun countCardLookup(cardId: Long, success: TranslationCardState.Success) {
        if (cardLookup?.first == cardId || countedLookup?.first == cardId) return
        val language = success.result.sourceLanguage
        val text = success.sourceText
        val word = VocabularyCandidatePolicy.term(text, VocabularyCandidatePolicy.judgedLanguage(text, language)) ?: return
        val shown = card?.takeIf { it.id == cardId }
        val sentence = shown?.let { encounterSentence(it, word) }
        val job = scope.launch {
            try {
                val explanation = withContext(Dispatchers.IO) {
                    graph.localLexicalLookupService.lookup(word = word, sentenceContext = sentence, language = language)
                }
                val encounter = shown?.let {
                    comicEncounter(it, sentence, success.result.translatedText.takeIf(String::isNotBlank), it.block.isSoundEffect, word)
                }
                val counted = graph.learningRecords.recordCountedLookup(
                    explanation = explanation,
                    sourceBookId = bookId,
                    sourceBookTitle = title.ifEmpty { null },
                    encounter = encounter
                )
                countedLookup = cardId to counted.key
                if (card?.id == cardId) lookupHint = counted.hint?.let { cardId to it }
                if (counted.isFavorite && card?.id == cardId) vocabularyCardId = cardId
                showPreviousEncounter(cardId, counted.key, encounter)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w(ComicTapTrace.TAG, "A comic card's word lookup could not be counted")
            }
        }
        cardLookup = cardId to job
    }

    /**
     * 上次见 (2.7.0): the word's newest place other than [own], the one just
     * written for this card, read after that write. Failing only loses the line.
     */
    private suspend fun showPreviousEncounter(cardId: Long, key: String, own: EncounterInput?) {
        val line = try {
            PreviousEncounterLine.of(
                graph.learningRecords.encounters(key),
                own?.let { PreviousEncounterLine.ownKey(key, it.bookId, it.pageIndex, it.sentence) }
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (card?.id == cardId) previousEncounter = line?.let { cardId to it }
    }

    /**
     * The line a card's word is kept with (2.7.0 spec 2.1): the bubble's own text, with a
     * revised block's revision; when the bubble is only the word itself, the lines around it.
     */
    private fun encounterSentence(card: ComicCardState, word: String): String? {
        val text = card.block.text.trim()
        if (card.block.isSoundEffect || card.soundLookup != null) return text.ifEmpty { null }
        return if (text == word) card.context?.trim()?.takeIf { it.isNotEmpty() } ?: text.ifEmpty { null } else text.ifEmpty { null }
    }

    private fun cardTranslation(card: ComicCardState): String? =
        (card.translationState as? TranslationCardState.Success)?.takeIf { !it.isStreaming }
            ?.result?.translatedText?.takeIf(String::isNotBlank)

    /** Where this card's word was met: the page, its place on it and a picture of it (spec 2.1, 2.4). */
    private fun comicEncounter(
        card: ComicCardState,
        sentence: String?,
        translation: String?,
        soundEffect: Boolean = false,
        surface: String? = null,
        /** The word is being collected: only then the place keeps a picture (spec 7.1.6). */
        collect: Boolean = false
    ): EncounterInput {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: 1
        return EncounterInput(
            bookId = bookId,
            bookTitle = title.ifEmpty { null },
            sentence = sentence,
            translation = translation,
            locatorJson = pageLocatorJson(card.page, count),
            sourceKind = SOURCE_COMIC,
            isSoundEffect = soundEffect,
            surface = surface ?: card.block.text.trim().takeIf { it.isNotEmpty() },
            pageIndex = card.page,
            regionJson = if (card.hasLocation) ComicCrop.regionJson(card.block.bounds) else null,
            cropMaker = if (collect && card.hasLocation) ({ makeCrop(card) }) else null
        )
    }

    /**
     * The block's picture from the original page, stored under `learning_media`;
     * null, and only logged, when it could not be made (spec 2.4).
     */
    private suspend fun makeCrop(card: ComicCardState): String? = try {
        val page = bitmap(card.page)
        val bytes = page?.let { withContext(Dispatchers.Default) { ComicCrop.jpeg(it, card.block.bounds) } }
        bytes?.let { withContext(Dispatchers.IO) { graph.learningMedia.write(it) } }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        Log.w(ComicTapTrace.TAG, "A comic crop could not be saved", e)
        null
    }

    /**
     * The encounter the card's 查词 sheet records when it counts a lookup of its own
     * (spec 1.2): the sheet's sentence, else the card's bubble; null once the card is gone.
     */
    fun sheetEncounter(cardId: Long?, sentence: String?, surface: String? = null, collect: Boolean = false): EncounterInput? {
        val shown = card?.takeIf { it.id == cardId } ?: return null
        val line = sentence?.trim()?.takeIf { it.isNotEmpty() } ?: shown.block.text.trim().ifEmpty { null }
        return comicEncounter(shown, line, cardTranslation(shown), shown.soundLookup != null || shown.block.isSoundEffect, surface, collect)
    }

    /** The 查词 sheet's word was just kept: its place on this card gets its picture (spec 7.1.6). */
    fun collectedFromSheet(cardId: Long?, lookupKey: String, sentence: String?, surface: String?) {
        val encounter = sheetEncounter(cardId, sentence, surface, collect = true) ?: return
        scope.launch {
            runCatching { graph.learningRecords.collectEncounterCrop(lookupKey, encounter) }
        }
    }

    /** The word card [cardId] counted, which its 查词 sheet does not count again (2.1.0 §8). */
    fun countedLookupKey(cardId: Long?): String? = countedLookup?.takeIf { it.first == cardId }?.second

    /** iOS `“term”已加入生词本。`. */
    private fun vocabularyAddedMessage(word: String) = "“$word”已加入生词本。"

    /** iOS `cardAI.showToast`: [text] at the top of the reader for 2 seconds, or [forMillis]. */
    fun showToast(text: String, forMillis: Long = TOAST_MILLIS) {
        toastJob?.cancel()
        val shown = ReaderToast(text, (toast?.id ?: 0L) + 1)
        toast = shown
        toastJob = scope.launch {
            delay(forMillis)
            if (toast == shown) toast = null
        }
    }

    fun dismissAlert() {
        alertMessage = null
    }

    fun openContextualLookupForCurrentCard(wordOverride: String? = null) {
        val current = card ?: return
        val word = (wordOverride ?: current.soundLookup?.headword ?: current.block.text).trim()
        if (word.isEmpty()) return
        contextualLookupInput = ContextualLookupInput(
            word = word,
            context = current.context ?: current.block.text,
            language = current.sourceLanguage
        )
    }

    /** The grammar note of [explanationText] about the card's text, for 保存到语法知识库. */
    fun grammarNoteDraft(explanationText: String): GrammarNoteEntity? {
        val current = card ?: return null
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: 1
        return GrammarNoteEntity(
            title = grammarNoteTitle(current.block.text),
            sentence = current.block.text,
            explanation = explanationText,
            language = current.sourceLanguage.tag,
            bookId = bookId,
            bookTitle = title.ifEmpty { null },
            locatorJson = pageLocatorJson(current.page, count)
        )
    }

    fun openGrammarDraft(explanationText: String) {
        grammarDraft = grammarNoteDraft(explanationText) ?: return
    }

    /**
     * 更多 › AI 阅读透镜: the lens sheet on the card's text, starting with
     * 读懂这段, as iOS `requestContextExplanation(lensMode: .comprehension)`.
     */
    fun openReadingLens() {
        val current = card ?: return
        val success = current.translationState as? TranslationCardState.Success ?: return
        readingLens.open(
            ReaderLensExplanation.Passage(
                text = success.sourceText,
                context = success.context ?: current.context,
                sourceLanguage = current.sourceLanguage
            )
        )
    }

    /**
     * 这不是字: remembered for this book once it is saved (2.2.2); a failed
     * save keeps the card and offers 重试, a saved one offers 撤销.
     */
    fun markNotText() {
        val current = card ?: return
        if (!current.hasLocation) return
        applyStateEdits(stateEditor.markNotText(current.page, current.block.bounds))
    }

    /**
     * 原文修订 (2.6.0; 改字 before), from 修订 in the card's 原文 section, 更多
     * or 让 AI 看图's 填入原文修订 ([prefill], saved only once the reader
     * sends it): the 原文 section opens, if it was closed, and edits the
     * reading. What was typed for this block earlier in this reading and not
     * sent comes back.
     */
    fun beginCorrection(prefill: String? = null) {
        val current = card ?: return
        // A reading still under way must not replace this card and the
        // text being typed when it comes back (2.2.3 §4.3).
        cancelReading()
        val original = current.block.text
        val kept = current.takeIf { it.hasLocation }?.let { stashedDraft(it.page, it.block.bounds) }
        sourceExpanded = true
        correctionDraft = ComicCorrectionDraft(
            cardId = current.id,
            text = prefill ?: kept ?: original,
            isManualEntry = current.isManualEntry && original.isEmpty(),
            remembers = current.hasLocation,
            original = original
        )
    }

    fun updateCorrectionDraft(text: String) {
        correctionDraft = correctionDraft?.copy(text = text)
    }

    /**
     * 原文 on the card's header (2.6.0): opens or closes the 原文 section.
     * Closing it in 修订 keeps what was typed, for the next 修订 there.
     */
    fun toggleSourceExpanded() {
        if (sourceExpanded) {
            val draft = correctionDraft
            if (draft != null && draft.cardId == card?.id) {
                stashDraft()
                correctionDraft = null
            }
            sourceExpanded = false
        } else {
            sourceExpanded = true
        }
    }

    /** 注音 in the 原文 section: kana over the reading, kept for this reading session. */
    fun toggleSourceFurigana() {
        sourceFurigana = !sourceFurigana
    }

    /** 取消 in 修订 (2.6.0): back to the reading; what was typed is dropped, as only 取消 may. */
    fun cancelCorrection() {
        val draft = correctionDraft
        correctionDraft = null
        val current = card
        if (draft != null && current?.id == draft.cardId && current.hasLocation) {
            forgetDraft(current.page, current.block.bounds)
        }
        // 手输 given up before anything was typed: the empty card goes too.
        if (draft != null && draft.isManualEntry && current?.id == draft.cardId && current.block.text.isEmpty()) {
            dismissCard()
        }
    }

    fun confirmCorrection() {
        val draft = correctionDraft ?: return
        correctionDraft = null
        val current = card?.takeIf { it.id == draft.cardId } ?: return
        if (draft.isManualEntry) submitManualText(current, draft.text) else correct(draft.text)
    }

    /**
     * 原文修订: remembered for this book and translated beside the same
     * balloons (2.2.2). 2.6.0: the card leaves the edit at once and shows the
     * new reading, marked 已修订, while it translates; the save follows, and
     * the notice says 已记住原文修订 with 撤销, or offers 重试.
     */
    fun correct(text: String) {
        val corrected = text.trim()
        val current = card ?: return
        if (corrected.isEmpty()) return
        correctionDraft = null
        if (!current.hasLocation) {
            // A 手输 card where nothing was located: translated, not remembered.
            showCorrected(current, corrected)
            return
        }
        val old = current.block
        forgetDraft(current.page, old.bounds)
        if (corrected == old.text) return
        showCorrected(current, corrected)
        correctionBlocks[ComicStateEditor.Action.Correct(current.page, old.bounds, corrected)] = old
        applyStateEdits(
            stateEditor.correct(
                current.page,
                old.bounds,
                recognized = current.recognizedBlock?.text ?: old.text,
                text = corrected
            )
        )
    }

    /** The card shows its block corrected and translates it again; [isRevised]: it is a kept 原文修订. */
    private fun showCorrected(current: ComicCardState, corrected: String, isRevised: Boolean = current.hasLocation) {
        val old = current.block
        val correctedLanguage = textReader?.typedLanguageOf(corrected) ?: old.language
        showBlock(
            current,
            old.copy(text = corrected, isSoundEffect = false, language = correctedLanguage, isPartial = false),
            isRevised = isRevised,
            prefersSoundLookup = false
        )
    }

    /**
     * 撤销 of a 原文修订 (2.6.0): the card reads what it did before it, an
     * earlier 原文修订 or the block as it was read off the page (its 只读到部分
     * and 拟声词 too), and translates that again.
     */
    private fun restoreReading(current: ComicCardState, action: ComicStateEditor.Action.UndoCorrection) {
        val restored = action.restoredText
        if (restored.isNullOrEmpty() || restored == current.block.text) {
            card = current.copy(isRevised = action.restoresRevision && !restored.isNullOrEmpty())
            return
        }
        val recognized = current.recognizedBlock
        if (!action.restoresRevision && recognized != null && recognized.text == restored) {
            val source = cardSourceLanguage(recognized.text, recognized.language)
            val policyLanguage = when (source) {
                LanguageCode.JAPANESE -> MangaTextLanguage.JAPANESE
                LanguageCode.CHINESE_SIMPLIFIED -> MangaTextLanguage.CHINESE
                LanguageCode.ENGLISH -> MangaTextLanguage.ENGLISH
            }
            showBlock(
                current,
                recognized,
                isRevised = false,
                prefersSoundLookup = source == LanguageCode.JAPANESE &&
                    MangaTextPolicy.prefersDictionaryLookup(recognized.text, recognized.isSoundEffect, policyLanguage)
            )
        } else {
            showCorrected(current, restored, isRevised = action.restoresRevision)
        }
    }

    /** The card shows [block] and translates it. */
    private fun showBlock(current: ComicCardState, block: MangaReadBlock, isRevised: Boolean, prefersSoundLookup: Boolean) {
        aiActions.reset()
        val next = current.copy(
            id = ++cardCounter,
            block = block,
            // A language picked in the card's 语言 row holds for its new reading too.
            sourceLanguage = current.sourceChoice ?: cardSourceLanguage(block.text, block.language),
            translationState = TranslationCardState.Loading(block.text),
            soundLookup = null,
            prefersSoundLookup = prefersSoundLookup && !current.languagesChanged,
            vision = null,
            isRevised = isRevised
        )
        card = next
        startCardWork(next)
    }

    /**
     * Keeps what was typed for the card's block and not sent (2.6.0), when
     * another card or none takes its place; nothing for a 手输 with no place.
     */
    private fun stashDraft() {
        val draft = correctionDraft ?: return
        val current = card?.takeIf { it.id == draft.cardId && it.hasLocation } ?: return
        forgetDraft(current.page, current.block.bounds)
        val typed = draft.text
        if (typed.isNotBlank() && typed.trim() != draft.original.trim()) {
            draftsByBlock[current.page to current.block.bounds] = typed
        }
    }

    /** What was typed and not sent for the block at [bounds] of [page] earlier in this reading. */
    private fun stashedDraft(page: Int, bounds: ComicUnitRect): String? =
        draftsByBlock.entries.lastOrNull { (key, _) -> key.first == page && key.second.matches(bounds) }?.value

    private fun forgetDraft(page: Int, bounds: ComicUnitRect) {
        draftsByBlock.keys.removeAll { it.first == page && it.second.matches(bounds) }
    }

    /** 让 AI 看图: the block's picture goes to the AI model set up, this once. */
    fun askAIToRead() {
        val current = card ?: return
        if (!current.hasLocation) return
        val aiConfiguration = graph.translationSettings.aiFeatureConfiguration()
        if (aiConfiguration == null) {
            card = current.copy(vision = ComicVisionPhase.Failed(ComicVisionException.NoModel.message.orEmpty()))
            return
        }
        val direct = aiConfiguration.direct
        if (direct == null || !ComicVisionAIService.canSendPictures(direct)) {
            card = current.copy(vision = ComicVisionPhase.Failed(ComicVisionException.UnsupportedProvider.message.orEmpty()))
            return
        }
        visionJob?.cancel()
        card = current.copy(vision = ComicVisionPhase.Loading)
        visionJob = scope.launch {
            val phase = try {
                val jpeg = blockJpeg(current) ?: throw IllegalStateException("这块图已经不在屏幕上了，请重新点一下这里的字。")
                val answer = ComicVisionAIService(direct).read(
                    imageJpeg = jpeg,
                    recognized = current.block.text,
                    context = current.context,
                    targetLanguage = current.targetLanguage
                        ?: graph.translationSettings.preferences.value.targetLanguage
                )
                ComicVisionPhase.Answer(answer)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ComicVisionPhase.Failed(error.message ?: ComicVisionException.Failed.message.orEmpty())
            }
            if (card?.id == current.id) card = card?.copy(vision = phase)
        }
    }

    /** The block, a little larger than its outline, at most 1024 px a side. */
    private suspend fun blockJpeg(target: ComicCardState): ByteArray? {
        val picture = blockBitmap(target, maximumSide = 1_024) ?: return null
        return withContext(Dispatchers.Default) {
            ByteArrayOutputStream().use { output ->
                picture.compress(Bitmap.CompressFormat.JPEG, 85, output)
                output.toByteArray()
            }
        }
    }

    /**
     * 查看这一块原图 of a block read only in part: the block cut from the page
     * at its full size, 8% around it, as iOS `presentedBlockImage`.
     */
    suspend fun blockPicture(target: ComicCardState): Bitmap? =
        if (target.hasLocation) blockBitmap(target, maximumSide = Int.MAX_VALUE) else null

    /** The block, a little larger than its outline, at most [maximumSide] px a side. */
    private suspend fun blockBitmap(target: ComicCardState, maximumSide: Int): Bitmap? {
        val page = bitmap(target.page) ?: return null
        val bounds = target.block.bounds
        val padX = maxOf(bounds.width * 0.08, 0.01)
        val padY = maxOf(bounds.height * 0.08, 0.01)
        val left = ((bounds.x - padX).coerceIn(0.0, 1.0) * page.width).toInt()
        val top = ((bounds.y - padY).coerceIn(0.0, 1.0) * page.height).toInt()
        val right = ((bounds.x + bounds.width + padX).coerceIn(0.0, 1.0) * page.width).toInt()
        val bottom = ((bounds.y + bounds.height + padY).coerceIn(0.0, 1.0) * page.height).toInt()
        if (right - left < 2 || bottom - top < 2) return null
        return withContext(Dispatchers.Default) {
            val crop = Bitmap.createBitmap(page, left, top, right - left, bottom - top)
            val side = maxOf(crop.width, crop.height)
            if (side > maximumSide) {
                val factor = maximumSide.toFloat() / side
                Bitmap.createScaledBitmap(
                    crop,
                    maxOf((crop.width * factor).toInt(), 1),
                    maxOf((crop.height * factor).toInt(), 1),
                    true
                )
            } else {
                crop
            }
        }
    }

    // MARK: Comic Settings

    fun chooseDirection(newDirection: ComicReadingDirection) {
        if (newDirection == direction) return
        dismissCard()
        boxSelectionMode = false
        direction = newDirection
        // The blocks of a translated page in the new reading order (2.5.0).
        pageTranslation.directionChanged()
        // 2.6.0: the way the book reads without a choice (竖向条漫 for a comic
        // of long strips) needs none kept; any other way is this book's choice.
        val outcome = stateEditor.setDirectionOverride(if (newDirection == defaultDirection) null else newDirection)
        if (!outcome.isSaved) showStateNotice(outcome.notice)
        // 竖向条漫 lays pages out by their sizes.
        if (newDirection.isWebtoon && pageSizes == null) {
            val pages = source ?: return
            scope.launch { pageSizes = measurePageSizes(pages) }
        }
    }

    fun changePrescans(value: Boolean) {
        prescans = value
        graph.comicDefaults.prescansBalloons = value
        prescan.enabledChanged(value, currentPage)
    }

    fun changeShowsMarkers(value: Boolean) {
        showsMarkers = value
        graph.comicDefaults.showsBalloonMarkers = value
        refreshMarkers(currentPage)
    }

    fun resetLearnedChanges() {
        applyStateEdits(stateEditor.resetLearned())
    }

    // MARK: Saved edits (2.2.2)

    /** 撤销 or 重试 on the notice above the page. */
    fun performStateNoticeAction() {
        when (stateNotice?.notice?.action ?: return) {
            // The last 这不是字 or, since 2.6.0, the last 原文修订.
            ComicStateNotice.Action.UNDO -> stateEditor.undoLast()?.let { applyStateEdits(it) }
            ComicStateNotice.Action.RETRY -> applyStateEdits(stateEditor.retry())
        }
    }

    fun dismissStateNotice() {
        stateNoticeJob?.cancel()
        stateNotice = null
    }

    /** Acts on the page for edits now saved, and says what became of them. */
    private fun applyStateEdits(outcome: ComicStateEditor.Outcome) {
        for (action in outcome.applied) {
            when (action) {
                is ComicStateEditor.Action.MarkNotText -> {
                    textReader?.forget(action.page, action.bounds)
                    refreshMarkers(action.page)
                    val current = card
                    if (current != null && current.page == action.page && current.block.bounds.matches(action.bounds)) {
                        dismissCard()
                    }
                }
                is ComicStateEditor.Action.Correct -> {
                    correctionBlocks.remove(action)?.let { old ->
                        textReader?.correct(action.page, old, action.text)
                        lastRevisedBlock = action.page to old
                    }
                    val current = card
                    // A 手输 card already shows and translates what was typed.
                    if (current != null && current.page == action.page &&
                        current.block.bounds.matches(action.bounds) && current.block.text != action.text
                    ) {
                        showCorrected(current, action.text)
                    }
                }
                is ComicStateEditor.Action.UndoNotText -> refreshMarkers(action.page)
                is ComicStateEditor.Action.UndoCorrection -> {
                    // The page's reading goes back to what it was before (2.6.0).
                    val restored = action.restoredText
                    val revised = lastRevisedBlock
                        ?.takeIf { (page, block) -> page == action.page && block.bounds.matches(action.bounds) }
                        ?.second
                    if (!restored.isNullOrEmpty() && revised != null) textReader?.correct(action.page, revised, restored)
                    lastRevisedBlock = null
                    val current = card
                    if (current != null && current.page == action.page && current.block.bounds.matches(action.bounds)) {
                        restoreReading(current, action)
                    }
                }
                ComicStateEditor.Action.Reset -> {
                    correctionBlocks.clear()
                    lastRevisedBlock = null
                    dismissCard()
                    textReader?.clearCache()
                    markers = emptyMap()
                    pageSettled(currentPage)
                }
                is ComicStateEditor.Action.Direction -> Unit
            }
        }
        hasLearnedChanges = graph.comicStates.state(bookId).hasLearnedChanges
        // 整页翻译 (2.5.0): only the blocks these edits changed are translated
        // again; a block marked as not text keeps its translation on disk, so
        // 撤销 brings it straight back.
        for (action in outcome.applied) {
            when (action) {
                is ComicStateEditor.Action.MarkNotText -> pageTranslation.markedNotText(action.page)
                is ComicStateEditor.Action.Correct -> pageTranslation.corrected(action.page)
                is ComicStateEditor.Action.UndoCorrection -> pageTranslation.corrected(action.page)
                is ComicStateEditor.Action.UndoNotText -> pageTranslation.undidNotText(action.page, action.bounds)
                ComicStateEditor.Action.Reset -> pageTranslation.reset()
                is ComicStateEditor.Action.Direction -> Unit
            }
        }
        showStateNotice(outcome.notice)
    }

    /** Shows [notice] for a while: longer when it offers 撤销 or 重试. */
    private fun showStateNotice(notice: ComicStateNotice?) {
        stateNoticeJob?.cancel()
        if (notice == null) {
            stateNotice = null
            return
        }
        noticeJob?.cancel()
        this.notice = null
        noticeTypingTarget = null
        val serial = ++stateNoticeSerial
        stateNotice = ComicStateNoticeState(serial, notice)
        val millis = when (notice.action) {
            ComicStateNotice.Action.RETRY -> 8_000L
            ComicStateNotice.Action.UNDO -> 5_000L
            null -> 2_500L
        }
        stateNoticeJob = scope.launch {
            delay(millis)
            if (stateNotice?.serial == serial) stateNotice = null
        }
    }

    // MARK: Lifecycle

    /** A locator for [page]; bookmarks and learning records point at a page on screen. */
    private fun pageLocatorJson(page: Int, count: Int, pageShown: Boolean = true): String =
        ComicPageProgress.locatorJson(page, count, isPdfSource, pageShown)

    companion object {
        /** 正在识字… shows only when a reading takes longer than this (§4.4). */
        internal const val READING_INDICATOR_DELAY_MILLIS = 350L

        /** iOS `manualRetryCooldown`. */
        private const val RETRY_COOLDOWN_MILLIS = 5_000L

        /** 这里没认出字 with its 手输 (2.6.0): long enough to reach the button. */
        private const val MISSED_NOTICE_MILLIS = 5_000L

        /** 回到原文 (2.7.0): how long the balloon's outline stays, after the page has settled. */
        private const val FLASH_REGION_MILLIS = 1_000L
        private const val FLASH_REGION_SETTLE_MILLIS = 250L
        private const val TOAST_MILLIS = 2_000L
        private const val VOCABULARY_FAILED = "暂时无法加入生词本，请稍后重试。"

        /** The bounds of a 手输 card made where nothing was located. */
        private val NO_PLACE = ComicUnitRect(0.0, 0.0, 0.0, 0.0)

        /** The provider of a card whose translation 整页翻译 gave (2.5.0). */
        const val PAGE_TRANSLATION_PROVIDER = "comic-page-translation"

        internal fun parsePageIndex(locatorJson: String?, pageCount: Int): Int? {
            if (pageCount <= 0) return null
            return rawPageIndex(locatorJson, pageCount)?.coerceIn(0, pageCount - 1)
        }

        /**
         * The zero-based page [locatorJson] names, not yet clamped to the
         * book's [pageCount] pages: a saved page past the end comes back as it
         * is, so a caller can tell it is not one of them.
         */
        internal fun rawPageIndex(locatorJson: String?, pageCount: Int): Int? {
            if (locatorJson.isNullOrBlank() || pageCount <= 0) return null
            val json = runCatching { JSONObject(locatorJson) }.getOrNull() ?: return null
            if (json.has("page")) {
                val page = json.optInt("page", -1)
                if (page >= 0) return page
            }
            val locations = json.optJSONObject("locations")
            if (locations != null) {
                val position = locations.optInt("position", -1)
                if (position >= 1) {
                    val hasMarker = locations.optString(PdfLocatorFormat.MARKER_KEY) == PdfLocatorFormat.CURRENT
                    val zeroBased = if (!hasMarker && json.optString("type") == "application/pdf" && position > 1) {
                        position - 2
                    } else {
                        position - 1
                    }
                    return zeroBased
                }
                val fragments = locations.optJSONArray("fragments")
                if (fragments != null) {
                    for (i in 0 until fragments.length()) {
                        val fragment = fragments.optString(i)
                        if (fragment.startsWith("page=", ignoreCase = true)) {
                            val number = fragment.substringAfter('=').toIntOrNull()
                            if (number != null && number >= 1) {
                                return number - 1
                            }
                        }
                    }
                }
                val locProg = locations.optDouble("totalProgression", Double.NaN)
                if (!locProg.isNaN()) {
                    return ((pageCount - 1) * locProg.coerceIn(0.0, 1.0)).toInt().coerceIn(0, pageCount - 1)
                }
            }
            val topProg = json.optDouble("totalProgression", Double.NaN)
            if (!topProg.isNaN()) {
                return ((pageCount - 1) * topProg.coerceIn(0.0, 1.0)).toInt().coerceIn(0, pageCount - 1)
            }
            return null
        }
    }

    private var reportedSaveFailure = false

    /** iOS `saveModelChanges`: the first save that fails is said once, until one lands again. */
    private fun noteSave(result: Result<*>) {
        val error = result.exceptionOrNull()
        if (error == null) {
            reportedSaveFailure = false
        } else if (error !is kotlinx.coroutines.CancellationException && !reportedSaveFailure) {
            reportedSaveFailure = true
            alertMessage = "阅读进度或设置暂时无法保存。请检查本机存储空间；App 会在下一次进度更新时继续尝试。"
        }
    }

    private fun saveProgress(immediate: Boolean = false) {
        val count = (loadState as? ComicLoadState.Ready)?.pageCount ?: return
        val page = currentPage
        // 2.2.2 §6.3: nothing while the book or page is not valid, and a
        // one-page book only once its page has been shown.
        val progress = ComicPageProgress.progress(page, count, pageShown) ?: return
        val locator = pageLocatorJson(page, count, pageShown)
        saveJob?.cancel()
        if (immediate) {
            graph.applicationScope.launch {
                noteSave(runCatching {
                    graph.repository.updateReadingProgress(bookId, locator, System.currentTimeMillis(), progress)
                })
            }
        } else {
            saveJob = scope.launch {
                delay(700)
                noteSave(runCatching {
                    graph.repository.updateReadingProgress(bookId, locator, System.currentTimeMillis(), progress)
                })
            }
        }
    }

    fun resume() {
        resumedAt = System.currentTimeMillis()
    }

    fun pause() {
        val seconds = (System.currentTimeMillis() - resumedAt) / 1000.0
        resumedAt = System.currentTimeMillis()
        if (seconds in 1.0..(6 * 60 * 60.0)) {
            graph.applicationScope.launch { runCatching { graph.repository.addReadingTime(bookId, seconds) } }
        }
        saveProgress(immediate = true)
    }

    fun close() {
        // Leaving drops the request under way (2.2.3 §4.3).
        requests.invalidate()
        readJob?.cancel()
        pressJob?.cancel()
        prescan.cancel()
        pageTranslation.close()
        translateJob?.cancel()
        visionJob?.cancel()
        flashJob?.cancel()
        noticeJob?.cancel()
        aiActions.reset()
        textReader?.close()
        languageReaders.values.forEach { it.close() }
        languageReaders.clear()
        retiredReaders.forEach { it.close() }
        retiredReaders.clear()
        source?.let { runCatching { it.close() } }
        source = null
        bitmaps.evictAll()
        // Reading left the copy as it was (2.5.0). The app's scope outlives
        // the screen; never hash a whole book on the main thread.
        openedSnapshot?.let { closed ->
            openedSnapshot = null
            graph.applicationScope.launch {
                if (!PublicationIntegrity.unchangedOrRemoved(closed)) {
                    Log.e(COMIC_INTEGRITY_TAG, "Comic session changed immutable publication bytes or mtime")
                }
            }
        }
    }
}

/** The log tag ReaderActivity uses for the same check. */
private const val COMIC_INTEGRITY_TAG = "JerreaderIntegrity"

/** The decoded pages kept: three display pages (2,400 px on the long side) of ARGB pixels. */
private const val BITMAP_CACHE_BYTES = 3 * ComicPageSource.DISPLAY_SIDE * ComicPageSource.DISPLAY_SIDE * 4

/** The highlight follows the glyphs. The card leaves the complete bubble or crop visible. */
internal fun MangaReadBlock.cardAvoidanceBounds(enclosures: List<ComicUnitRect> = emptyList()): ComicUnitRect {
    val text = ComicSelectionOutline.avoidBounds(this, highlightRects) ?: highlightBounds
    if (!isManual && !isEnclosed) return text
    val outline = if (isManual) enclosures.asSequence().filter {
        it.contains(text.x, text.y) && it.contains(text.x + text.width, text.y + text.height)
    }.minByOrNull { it.width * it.height } ?: bounds else bounds
    val left = minOf(bounds.x, text.x, outline.x)
    val top = minOf(bounds.y, text.y, outline.y)
    val right = maxOf(bounds.x + bounds.width, text.x + text.width, outline.x + outline.width)
    val bottom = maxOf(bounds.y + bounds.height, text.y + text.height, outline.y + outline.height)
    return ComicUnitRect(left, top, right - left, bottom - top)
}
