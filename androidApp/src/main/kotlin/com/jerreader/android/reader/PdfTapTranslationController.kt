package com.jerreader.android.reader

import androidx.core.graphics.createBitmap
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import com.github.barteksc.pdfviewer.PDFView
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.library.ReaderOutlinePathCommand
import com.jerreader.shared.library.ReaderTapArbitration
import com.jerreader.shared.library.ReaderSelectionOutline
import com.jerreader.shared.library.ReaderSelectionRect
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.pdf.PdfOcrBox
import com.jerreader.shared.pdf.PdfOcrSelection
import com.jerreader.shared.pdf.PdfOcrWordProbe
import com.jerreader.shared.pdf.PdfOcrTextSelector
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.translation.ReaderCrossPageContextBuilder
import com.jerreader.shared.translation.ReaderCrossPageTextFragment
import com.jerreader.shared.translation.ReaderTextNormalizer
import com.jerreader.shared.translation.ReaderTranslationContext
import com.jerreader.shared.translation.TranslationInputPolicy
import com.jerreader.shared.translation.ReadingOrigin
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationService
import com.jerreader.shared.ui.TranslationCardState
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.pdf.PdfNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min

// Use the tapped paragraph. Searching the whole page for the first matching
// text can bring in another column or a different occurrence of a short line.
internal fun PdfOcrSelection.translationContext(source: String): String? =
    ReaderTranslationContext.around(source, contextText)

/** 2.7.0 SPEC 3.2 on Android: vertical scans by columns, see [PdfTapTranslationController.withVerticalColumns]. */
internal val VERTICAL_COLUMN_READING = true

@OptIn(ExperimentalReadiumApi::class)
class PdfTapTranslationController(
    file: File,
    private val scope: CoroutineScope,
    private val translationService: TranslationService,
    private val settings: AndroidTranslationSettingsStore,
    private val languageHint: () -> LanguageCode?,
    private val currentPageIndex: () -> Int,
    private val paperModeEnabled: () -> Boolean,
    private val onStateChanged: (TranslationCardState) -> Unit,
    private val onHapticFeedback: (() -> Unit)? = null,
    /**
     * 2.10.0: what a tap does while a window is open, and the edges that turn the page (84 dp or
     * 22% of the width, like the book's), are decided by [com.jerreader.shared.library.ReaderTapArbitration]
     * through this gate; it replaced the 12% edge zone and the tap that closed one window and
     * opened the next. Null in tests that drive the controller without a reader.
     */
    private val tapGate: ReaderWindowTapGate? = null,
    private val onHighlightChanged: ((List<RectF>) -> Unit)? = null,
    private val onSelectionInvalidated: (() -> Unit)? = null,
    /**
     * A tap that found no text on the page, or with quick translation off any
     * tap, so the reader can show or hide its bars the way iOS does.
     */
    private val onBlankTap: (() -> Unit)? = null,
    private val timeSource: () -> Long = System::currentTimeMillis,
    /** Where the reader is, for 读过的句子 (2.10.0): the book and its position; null in tests without a reader. */
    private val readingOrigin: (() -> ReadingOrigin?)? = null,
    /**
     * 2.10.0 R1-窗口-5: with quick translation off a tap is a word tap, as in a book. The word is cut by the
     * tap segmentation ([tapWords]) from the character the tap landed on in its OCR line, and [onWordTap]
     * (the book's word-window entry) gets the word, its sentence and its language. Both null = the tap only
     * shows or hides the bars, as before.
     */
    private val tapWords: TapWordService? = null,
    private val onWordTap: (suspend (word: String, sentence: String?, language: LanguageCode?) -> Boolean)? = null,
    /** 3.0.0 SPEC 9.4: a tap marked a sentence: the tap, its line boxes, its page and its length (view px). */
    private val onSentenceTapped: ((PointF, List<RectF>, RectF, Int) -> Unit)? = null,
    /** A page a tap asked for is being recognized, or no longer is: 正在识别本页文字… */
    private val onRecognizing: ((Boolean) -> Unit)? = null,
    /** A tap's page could not be read: the words for 阅读器提示 ([PdfOcrFailure]). */
    private val onReaderError: ((String) -> Unit)? = null,
    private val openAnnotationAt: ((Float, Float) -> Boolean)? = null
) : Closeable {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(descriptor)
    private val latinRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val chineseRecognizer = TextRecognition.getClient(
        ChineseTextRecognizerOptions.Builder().build()
    )
    private val japaneseRecognizer = TextRecognition.getClient(
        JapaneseTextRecognizerOptions.Builder().build()
    )
    private var navigator: PdfNavigatorFragment<*, *>? = null
    private var job: Job? = null
    private var lastRequest: TranslationRequest? = null
    /** As [ReaderTapTranslationController.activeRequest]. */
    internal val activeRequest: TranslationRequest? get() = lastRequest
    /** Prevents an uncancellable OCR/network result from replacing a newer tap. */
    private var requestToken = 0L
    private var lastTapPoint: PointF? = null
    private var lastSelectionGeometry: RectF? = null
    /** The selection line by line (2.5.0), page-normalized like [lastSelectionGeometry]. */
    private var lastSelectionLines: List<RectF>? = null
    /** The page the selection sits on; not always the page Readium calls current. */
    private var lastSelectionPageIndex: Int? = null
    /** Whether the selection takes in its page's first or last line (2.5.0); null with no selection. */
    private var lastSelectionAtPageEdge: Boolean? = null
    private val lastRetryAtMillis = mutableMapOf<String, Long>()
    private val ocrCache = linkedMapOf<OcrCacheKey, PageOcr>()
    /** PdfRenderer opens one page at a time; a render no longer wanted still runs to its end. */
    private val renderLock = Any()
    /** The request whose page is being recognized; null with none. */
    private var recognizingToken: Long? = null
    /** The last request that ended in a message of its own, so it is not also a tap on nothing. */
    private var reportedToken: Long? = null

    private data class OcrCacheKey(
        val pageIndex: Int,
        val viewWidth: Int,
        val viewHeight: Int,
        val language: LanguageCode?
    )

    private data class PageOcr(
        val text: Text,
        val width: Int,
        val height: Int,
        /**
         * 2.7.0 SPEC 3.2: the page read column by column, when it is a
         * vertical scan. Its lines replace [text]'s for the selector.
         */
        val columns: PdfVerticalColumns? = null,
        val horizontalLines: List<RecognizedLineBox> = emptyList()
    ) {
        // Reuse identical geometry for blank margins, words, sentences and paragraphs.
        val selectionLines get() = columns?.lines ?: pdfOcrLines(horizontalLines, width, height)

        /** The page's text in reading order: the columns', else ML Kit's own. */
        val fullText: String get() = columns?.text ?: text.text
    }

    private data class ExtractedText(
        val text: String,
        val bounds: RectF,
        /** Bounds in the PDF page's normalized coordinate space (0..1). */
        val normalizedBounds: RectF,
        /** The page text around [text], the window iOS sends (2.1.0). */
        val context: String? = null,
        /**
         * One box per OCR line the text takes (2.5.0), in the space of
         * [bounds]; their union is [bounds]. The highlight is drawn from
         * them as one outline (see [selectionOutlinePath]).
         */
        val lines: List<RectF> = emptyList(),
        /** [lines] in the page's normalized coordinate space (0..1). */
        val normalizedLines: List<RectF> = emptyList(),
        /** The text takes in the page's first or last line (2.5.0): it may run on from or onto the next page. */
        val atPageEdge: Boolean = false,
        /** Longer than one translation takes: the card says so and nothing is sent. */
        val tooLong: Boolean = false
    )

    private val inputListener = object : InputListener {
        override fun onTap(event: TapEvent): Boolean {
            val openMark = { openAnnotationAt?.invoke(event.point.x, event.point.y) == true }
            if (tapGate == null && openMark()) return true
            val preferences = settings.preferences.value
            tapGate?.let { gate ->
                val view = navigator?.publicationView ?: return false
                val density = view.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
                if (view.width <= 0) return false
                val action = gate.handle(
                    xDp = (event.point.x / density).toDouble(),
                    viewWidthDp = (view.width / density).toDouble(),
                    tapTranslate = preferences.quickTranslationEnabled,
                    edgeTapNoPageTurn = preferences.disablesTapPageTurnsDuringQuickTranslation,
                    openAnnotation = openMark
                )
                when (action) {
                    ReaderTapArbitration.Action.TRANSLATE,
                    ReaderTapArbitration.Action.TOGGLE_BARS,
                    ReaderTapArbitration.Action.LOOKUP_WORD -> Unit
                    ReaderTapArbitration.Action.FOLLOW_LINK -> return false
                    // Closed the window, turned the page, or a tap that does nothing (a protection window).
                    else -> return true
                }
            }
            if (!preferences.quickTranslationEnabled) {
                if (tapWords != null && onWordTap != null) {
                    invalidateForNewTap()
                    lastTapPoint = PointF(event.point.x, event.point.y)
                    requestToken++
                    job?.cancel()
                    job = scope.launch {
                        if (turnOnBlank(event.point)) return@launch
                        if (!lookupWordAt(event.point) && reportedToken != requestToken) onBlankTap?.invoke()
                    }
                    return true
                }
                // Nothing else claims a PDF tap here; iOS toggles the bars.
                onBlankTap?.invoke()
                return onBlankTap != null
            }
            translateTapped(PointF(event.point.x, event.point.y), turnsBlank = true)
            return true
        }
    }

    /** A new request for the sentence at [point]; [turnsBlank] as a tap, which may turn the page on blank paper. */
    private fun translateTapped(point: PointF, turnsBlank: Boolean) {
        invalidateForNewTap()
        lastTapPoint = PointF(point.x, point.y)
        requestToken++
        job?.cancel()
        job = scope.launch {
            if (turnsBlank && turnOnBlank(point)) return@launch
            if (translateAt(point) == null && reportedToken != requestToken) onBlankTap?.invoke()
        }
    }

    /**
     * iOS `handleOCRLongPress`: a long press at [x], [y] of the PDF view, as a point of the navigator
     * view (where taps are told), or null when it is on no page. Main thread.
     */
    fun longPressPoint(x: Float, y: Float): PointF? {
        val root = navigator?.publicationView ?: return null
        val pdfView = actualPdfView() ?: return null
        val rootLocation = IntArray(2)
        val pdfLocation = IntArray(2)
        root.getLocationInWindow(rootLocation)
        pdfView.getLocationInWindow(pdfLocation)
        val point = PointF(x + pdfLocation[0] - rootLocation[0], y + pdfLocation[1] - rootLocation[1])
        val current = currentPageIndex()
        return point.takeIf {
            (current - 1..current + 1).any { index ->
                pageRectFor(index, root.width, root.height)?.contains(point.x, point.y) == true
            }
        }
    }

    /** 翻译 of the long-press menu: the sentence or paragraph there, 轻点翻译 on or off (iOS `translateSentence`). */
    fun translateFromMenu(point: PointF) = translateTapped(point, turnsBlank = false)

    fun attach(navigator: PdfNavigatorFragment<*, *>) {
        detach()
        this.navigator = navigator
        navigator.addInputListener(inputListener)
    }

    fun detach() {
        navigator?.removeInputListener(inputListener)
        navigator = null
        job?.cancel()
        job = null
        requestToken++
        setRecognizing(null)
        lastRequest = null
        lastTapPoint = null
        lastSelectionGeometry = null
        lastSelectionLines = null
        lastSelectionPageIndex = null
        lastSelectionAtPageEdge = null
        onHighlightChanged?.invoke(emptyList())
    }

    fun retry(): Boolean {
        val request = lastRequest ?: return false
        val key = retryKey(request)
        val now = timeSource()
        val previous = lastRetryAtMillis[key]
        if (previous != null && now - previous < RETRY_COOLDOWN_MILLIS) return false
        lastRetryAtMillis[key] = now
        if (lastRetryAtMillis.size > RETRY_KEY_LIMIT) {
            lastRetryAtMillis.minByOrNull { it.value }?.key?.let(lastRetryAtMillis::remove)
        }
        job?.cancel()
        job = scope.launch { translate(request.copy(ignoreCache = true)) }
        return true
    }

    /** A language change or text revision replaces the request on the same
     * card. Its tap, highlight and language choice still belong to the reader. */
    suspend fun translateOnSelection(request: TranslationRequest): TranslationCardState {
        job?.cancel()
        job = null
        return translate(request)
    }

    /** A completed cross-page segment no longer has a single selection. */
    suspend fun translateExpanded(request: TranslationRequest): TranslationCardState {
        invalidateForNewTap()
        val token = ++requestToken
        return translate(request, token)
    }

    suspend fun translateAt(point: PointF): TranslationCardState? {
        val token = ++requestToken
        val navigator = navigator ?: return null
        lastTapPoint = PointF(point.x, point.y)
        val viewWidth = navigator.publicationView.width
        val viewHeight = navigator.publicationView.height
        val (pageIndex, pageRect) = pageUnder(point, viewWidth, viewHeight) ?: return null
        val ocr = recognizeForTap(pageIndex, viewWidth, viewHeight, token) ?: return null
        val extracted = extractText(
            ocr = ocr,
            point = point,
            pageRect = pageRect,
            unit = settings.preferences.value.quickTranslationUnit
        ) ?: return null
        if (token != requestToken) return null
        if (extracted.bounds.isEmpty) {
            report(PdfOcrFailure.TEXT_NOT_LOCATED, token)
            return null
        }
        lastSelectionGeometry = RectF(extracted.normalizedBounds)
        lastSelectionLines = extracted.normalizedLines.ifEmpty { listOf(extracted.normalizedBounds) }
            .map(::RectF)
        lastSelectionPageIndex = pageIndex
        lastSelectionAtPageEdge = extracted.atPageEdge
        // Line by line (2.5.0): the reader draws them as one outline.
        val lines = extracted.lines.ifEmpty { listOf(extracted.bounds) }
        onHighlightChanged?.invoke(lines)
        onSentenceTapped?.invoke(PointF(point.x, point.y), lines, RectF(pageRect), extracted.text.length)
        val preferences = settings.preferences.value
        val request = TranslationRequest(
            text = extracted.text,
            sourceLanguage = preferences.sourceChoice.language ?: languageHint(),
            targetLanguage = preferences.targetLanguage,
            context = extracted.context
        )
        if (extracted.tooLong) {
            // iOS `requestTranslation`: said on the card, nothing is sent.
            lastRequest = request
            val state = TranslationCardState.Failure(
                sourceText = request.text,
                message = TranslationCardStreaming.cardMessage(TranslationFailure.TextTooLong).orEmpty(),
                canRetry = false
            )
            publish(state)
            return state
        }
        return translate(request, token)
    }

    /**
     * The page a tap asks for (iOS `translateOCRSentence`): 正在识别本页文字… while a page not yet
     * read is recognized, and the reason when it cannot be. Null then.
     */
    private suspend fun recognizeForTap(pageIndex: Int, viewWidth: Int, viewHeight: Int, token: Long): PageOcr? {
        val key = OcrCacheKey(pageIndex, viewWidth, viewHeight, ocrLanguageHint())
        if (synchronized(ocrCache) { key !in ocrCache }) setRecognizing(token)
        var failure: PdfOcrFailure? = null
        val page = try {
            ocrPage(pageIndex, viewWidth, viewHeight) { failure = it }
        } finally {
            if (recognizingToken == token) setRecognizing(null)
        }
        failure?.let { report(it, token) }
        return page
    }

    private fun setRecognizing(token: Long?) {
        if (recognizingToken == token) return
        recognizingToken = token
        onRecognizing?.invoke(token != null)
    }

    /** Says why, unless the request is no longer the one on screen. */
    private fun report(failure: PdfOcrFailure, token: Long) {
        if (token != requestToken) return
        reportedToken = token
        onReaderError?.invoke(failure.message)
    }

    /**
     * The page under [point] and where it sits in the view. The PDF scrolls continuously, so the end of the
     * page before the current one, or the start of the next, is usually on screen as well: only the current
     * page used to be looked at, and a tap on the others did nothing but toggle the bars.
     */
    private suspend fun pageUnder(point: PointF, viewWidth: Int, viewHeight: Int): Pair<Int, RectF>? {
        val current = currentPageIndex().coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))
        return withContext(Dispatchers.Main.immediate) {
            listOf(current, current - 1, current + 1)
                .filter { it in 0 until renderer.pageCount }
                .firstNotNullOfOrNull { index ->
                    pageRectFor(index, viewWidth, viewHeight)
                        ?.takeIf { it.contains(point.x, point.y) }
                        ?.let { index to it }
                }
        }
    }

    private suspend fun turnOnBlank(point: PointF): Boolean {
        val view = navigator?.publicationView ?: return false
        val gate = tapGate ?: return false
        val width = view.width
        val height = view.height
        return gate.turnIfBlank(point, view) { _, _ ->
            val (index, rect) = pageUnder(point, width, height) ?: return@turnIfBlank false
            withContext(Dispatchers.Default) {
                val ocr = ocrPage(index, width, height) ?: return@withContext false
                val lines = ocr.selectionLines
                val x = (point.x - rect.left) / rect.width()
                val y = (point.y - rect.top) / rect.height()
                lines.isNotEmpty() && lines.none {
                    x >= it.left - .02 && x <= it.left + it.width + .02 && y >= it.top - .01 && y <= it.top + it.height + .01
                }
            }
        }
    }

    private class WordHit(val probe: PdfOcrWordProbe, val pageRect: RectF)

    /**
     * 2.10.0 R1-窗口-5: a word tap on a recognized page. OCR the page (cached), find the line under the tap
     * and the character in it, cut the word with the tap segmentation, highlight it and hand it to the word
     * window. False = no word there (the caller shows or hides the bars); a symbol counts as none, a particle does not (2.10.0 R3).
     */
    private suspend fun lookupWordAt(point: PointF): Boolean {
        val token = requestToken
        val service = tapWords ?: return false
        val open = onWordTap ?: return false
        val navigator = navigator ?: return false
        val viewWidth = navigator.publicationView.width
        val viewHeight = navigator.publicationView.height
        val (pageIndex, pageRect) = pageUnder(point, viewWidth, viewHeight) ?: return false
        val ocr = recognizeForTap(pageIndex, viewWidth, viewHeight, token) ?: return false
        val hit = withContext(Dispatchers.Default) {
            val pdfLines = ocr.selectionLines
            if (pdfLines.isEmpty()) return@withContext null
            val pageHasKana = ocr.fullText.any { char -> char in 'ぁ'..'ゖ' || char in 'ァ'..'ヺ' }
            val language = ocrLanguageHint() ?: LanguageCode.JAPANESE.takeIf { pageHasKana }
            val tapX = ((point.x - pageRect.left) / pageRect.width()).toDouble()
            val tapY = ((point.y - pageRect.top) / pageRect.height()).toDouble()
            PdfOcrTextSelector.word(tapX, tapY, pdfLines, language, paperModeEnabled())
                ?.let { WordHit(it, pageRect) }
        } ?: return false
        if (token != requestToken) return true
        val probe = hit.probe
        val language = probe.language ?: return false
        val resolved = service.unitAt(probe.lineText, language, probe.offset)
        if (token != requestToken) return true
        val unit = resolved.unit ?: return false
        // 2.10.0 R3 第一组补齐: a particle or ending opens the word window too, as in an EPUB and on iOS; the card
        // only asks the local dictionary and sends no 对照 request, so a function word costs nothing.
        val end = unit.end.coerceAtMost(probe.lineText.length)
        val word = probe.lineText.substring(unit.start.coerceIn(0, end), end).trim()
        if (word.isEmpty()) return false
        // The word's box, in the view for the highlight and in the page's own space for following a pan.
        val box = probe.boxOf(unit.start, end)
        val inView = RectF(
            hit.pageRect.left + (box.left * hit.pageRect.width()).toFloat(),
            hit.pageRect.top + (box.top * hit.pageRect.height()).toFloat(),
            hit.pageRect.left + ((box.left + box.width) * hit.pageRect.width()).toFloat(),
            hit.pageRect.top + ((box.top + box.height) * hit.pageRect.height()).toFloat()
        )
        val normalized = RectF(
            box.left.toFloat().coerceIn(0f, 1f), box.top.toFloat().coerceIn(0f, 1f),
            (box.left + box.width).toFloat().coerceIn(0f, 1f), (box.top + box.height).toFloat().coerceIn(0f, 1f)
        )
        lastSelectionGeometry = RectF(normalized)
        lastSelectionLines = listOf(RectF(normalized))
        lastSelectionPageIndex = pageIndex
        lastSelectionAtPageEdge = false
        onHighlightChanged?.invoke(listOf(inView))
        val accepted = open(word, probe.context ?: probe.lineText, language)
        if (token != requestToken) return true
        if (!accepted) {
            // Segmentation can yield a punctuation-only token rejected by the
            // lexical analyzer. Don't leave a highlighted word without a card.
            lastSelectionGeometry = null
            lastSelectionLines = null
            lastSelectionPageIndex = null
            lastSelectionAtPageEdge = null
            onHighlightChanged?.invoke(emptyList())
            return false
        }
        if (settings.preferences.value.translationHapticsEnabled) onHapticFeedback?.invoke()
        return true
    }

    fun focusPoint(): PointF? = lastTapPoint?.let { PointF(it.x, it.y) }

    /** Returns the last OCR selection in page-normalized coordinates. */
    fun selectionGeometry(): RectF? = lastSelectionGeometry?.let(::RectF)

    /**
     * The last OCR selection line by line (2.5.0), one page-normalized box per
     * OCR line; their union is [selectionGeometry].
     */
    fun selectionLineGeometry(): List<RectF>? = lastSelectionLines?.map(::RectF)

    /**
     * [selectionLineGeometry] mapped into the PDF navigator view, as
     * [mapPageGeometryToView] maps one box, so a dragged or zoomed page keeps
     * its highlight line by line. Null when there is no selection or a line
     * cannot be mapped.
     */
    suspend fun mapSelectionLinesToView(viewWidth: Int, viewHeight: Int): List<RectF>? {
        val lines = lastSelectionLines ?: return null
        val pageIndex = lastSelectionPageIndex ?: return null
        return lines.map { line ->
            mapPageGeometryToView(line, pageIndex, viewWidth, viewHeight) ?: return null
        }
    }

    /** The zero-based page of the last OCR selection. */
    fun selectionPageIndex(): Int? = lastSelectionPageIndex

    /**
     * Whether the last OCR selection takes in its page's first or last line
     * (2.5.0): a recognised page's text says nothing of where a sentence
     * broke, so 扩展跨页句段 goes by where it sits. Null with no selection.
     */
    fun selectionTouchesPageEdge(): Boolean? = lastSelectionAtPageEdge

    /** The context the translation under way or last shown was asked with. */
    fun requestContext(): String? = lastRequest?.context

    /** Where the PDF is scrolled to and how far it is zoomed. */
    data class ViewportSignature(val x: Float, val y: Float, val zoom: Float, val width: Int, val height: Int)

    /** Changes with every frame of a drag, fling or pinch; null before the PDF is laid out. */
    fun viewportSignature(): ViewportSignature? = actualPdfView()?.let { view ->
        ViewportSignature(view.currentXOffset, view.currentYOffset, view.zoom, view.width, view.height)
    }

    /** Maps a normalized page rectangle into the current PDF navigator view. */
    suspend fun mapPageGeometryToView(
        geometry: RectF,
        pageIndex: Int,
        viewWidth: Int,
        viewHeight: Int
    ): RectF? {
        if (viewWidth <= 0 || viewHeight <= 0 || pageIndex !in 0 until renderer.pageCount) {
            return null
        }
        val pageRect = withContext(Dispatchers.Main.immediate) {
            pageRectFor(pageIndex, viewWidth, viewHeight)
        } ?: run {
            val dimensions = withContext(Dispatchers.IO) {
                runCatching {
                    synchronized(renderLock) { renderer.openPage(pageIndex).use { page -> page.width to page.height } }
                }.getOrNull()
            } ?: return null
            fittedPageRect(
                dimensions.first.toFloat(),
                dimensions.second.toFloat(),
                viewWidth.toFloat(),
                viewHeight.toFloat()
            )
        }
        return RectF(
            pageRect.left + geometry.left.coerceIn(0f, 1f) * pageRect.width(),
            pageRect.top + geometry.top.coerceIn(0f, 1f) * pageRect.height(),
            pageRect.left + geometry.right.coerceIn(0f, 1f) * pageRect.width(),
            pageRect.top + geometry.bottom.coerceIn(0f, 1f) * pageRect.height()
        )
    }

    fun clearSelection() {
        job?.cancel()
        job = null
        requestToken++
        setRecognizing(null)
        lastRequest = null
        lastTapPoint = null
        lastSelectionGeometry = null
        lastSelectionLines = null
        lastSelectionPageIndex = null
        lastSelectionAtPageEdge = null
        onHighlightChanged?.invoke(emptyList())
    }

    /** Invalidates only the transient PDF translation state for a new tap. */
    private fun invalidateForNewTap() {
        val hadVisibleState = lastRequest != null || lastSelectionGeometry != null
        job?.cancel()
        job = null
        requestToken++
        setRecognizing(null)
        lastRequest = null
        lastTapPoint = null
        lastSelectionGeometry = null
        lastSelectionLines = null
        lastSelectionPageIndex = null
        lastSelectionAtPageEdge = null
        onHighlightChanged?.invoke(emptyList())
        if (hadVisibleState) onSelectionInvalidated?.invoke()
    }

    /**
     * Builds a bounded window from the previous, current and next page so a
     * sentence broken by a page break can be completed before translating.
     * Neighbouring pages are tagged with their own identity, so the shared
     * builder can refuse text that does not belong to the same document flow.
     */
    suspend fun crossPageContext(sourceText: String): String? {
        val selected = ReaderTextNormalizer.normalized(sourceText)
        if (selected.isEmpty() || renderer.pageCount <= 0) return null
        val pageIndex = (lastSelectionPageIndex ?: currentPageIndex()).coerceIn(0, renderer.pageCount - 1)
        val documentIdentity = "pdf"
        val current = recognizePage(pageIndex) ?: return null
        // 2.5.0 §2: the sentence repaired as its page was, so it is still found in it.
        val source = repairedOcrText(selected, current.second)
        val previous = if (pageIndex > 0) recognizePage(pageIndex - 1)?.first else null
        val next = if (pageIndex + 1 < renderer.pageCount) recognizePage(pageIndex + 1)?.first else null
        return ReaderCrossPageContextBuilder.context(
            sourceText = source,
            currentResourceIdentifier = documentIdentity,
            currentChapterIdentifier = null,
            previousPage = previous?.let {
                ReaderCrossPageTextFragment(documentIdentity, null, it)
            },
            localContext = current.first,
            nextPage = next?.let {
                ReaderCrossPageTextFragment(documentIdentity, null, it)
            }
        )
    }

    /** A scanned page's text, misread marks put back (2.5.0 §2), with what was recognised. */
    private suspend fun recognizePage(pageIndex: Int): Pair<String, PageOcr>? {
        val page = withContext(Dispatchers.IO) {
            runCatching {
                synchronized(renderLock) { renderer.openPage(pageIndex).use { it.width to it.height } }
            }.getOrNull()
        } ?: return null
        val ocr = ocrPage(pageIndex, page.first, page.second) ?: return null
        val text = ReaderTextNormalizer.normalized(repairedOcrText(ocr.fullText, ocr))
        return text.takeIf(String::isNotEmpty)?.let { it to ocr }
    }

    /**
     * Japanese OCR text with its misread marks put back from the characters
     * around them (2.5.0 §2, `MangaTextPolicy.repairedByContext`, as iOS):
     * ： for … and 1 or | for ー when the page is set vertically, 二 for ニ
     * between katakana either way. One character for one. [page] decides:
     * Japanese when the book or the reader's source language says so, or
     * when nothing says and the page has kana; vertical when most of its
     * lines are taller than wide. Other languages are left as read.
     */
    private fun repairedOcrText(text: String, ocr: PageOcr): String {
        val page = ocr.text
        val hint = ocrLanguageHint()
        val japanese = hint == LanguageCode.JAPANESE ||
            (hint == null && page.text.any { it in '\u3041'..'\u3096' || it in '\u30A1'..'\u30FA' })
        if (!japanese) return text
        // A page rebuilt by columns (2.7.0) is set vertically: the selector
        // repairs its sentence the same way, so the sentence is found in it.
        val vertical = ocr.columns != null || run {
            val boxes = page.textBlocks.flatMap { it.lines }.mapNotNull { it.boundingBox }
            boxes.count { it.height() > it.width() * 1.5f } * 2 > boxes.size
        }
        return MangaTextPolicy.repairedByContext(text, vertical = vertical, language = MangaTextLanguage.JAPANESE)
    }

    private suspend fun ocrPage(
        pageIndex: Int,
        viewWidth: Int,
        viewHeight: Int,
        onFailure: (PdfOcrFailure) -> Unit = {}
    ): PageOcr? = withContext(Dispatchers.Default) {
        if (viewWidth <= 0 || viewHeight <= 0 || renderer.pageCount <= 0) {
            return@withContext null
        }
        val key = OcrCacheKey(pageIndex, viewWidth, viewHeight, ocrLanguageHint())
        synchronized(ocrCache) { ocrCache[key] }?.let { return@withContext it }
        var failure = PdfOcrFailure.PAGE_UNREADABLE
        val rendered = withContext(Dispatchers.IO) {
            runCatching {
                synchronized(renderLock) {
                    renderer.openPage(pageIndex).use { page ->
                        failure = PdfOcrFailure.IMAGE_FAILED
                        val pageWidth = page.width.coerceAtLeast(1)
                        val pageHeight = page.height.coerceAtLeast(1)
                        val viewportScale = min(
                            viewWidth.toFloat() / pageWidth,
                            viewHeight.toFloat() / pageHeight
                        )
                        // Guarantee >= 2200px on the long edge (matching iOS OCR fidelity for
                        // two-column papers and small print), capped at 3200px to stay memory-safe.
                        val longEdge = maxOf(pageWidth, pageHeight).toFloat()
                        val minQualityScale = 2200f / longEdge
                        val maxSafeScale = (3200f / longEdge).coerceAtLeast(0.01f)
                        val minBound = minOf(0.25f, maxSafeScale)
                        val scale = maxOf(viewportScale, minQualityScale).coerceIn(minBound, maxSafeScale)
                        val width = (pageWidth * scale).toInt().coerceAtLeast(1)
                        val height = (pageHeight * scale).toInt().coerceAtLeast(1)
                        createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                            // A new bitmap is transparent and PdfRenderer does not
                            // paint a page background. Pages without their own fill
                            // (most exported documents) would reach the recognizer
                            // as black text on transparent black.
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }.getOrNull()
        }
        if (rendered == null) {
            onFailure(failure)
            return@withContext null
        }
        val result = try {
            val preferred = ocrLanguageHint()
            val candidates = when (preferred) {
                LanguageCode.JAPANESE -> listOf(LanguageCode.JAPANESE to japaneseRecognizer)
                LanguageCode.ENGLISH -> listOf(LanguageCode.ENGLISH to latinRecognizer)
                LanguageCode.CHINESE_SIMPLIFIED -> listOf(LanguageCode.CHINESE_SIMPLIFIED to chineseRecognizer)
                null -> listOf(
                    LanguageCode.JAPANESE to japaneseRecognizer,
                    LanguageCode.ENGLISH to latinRecognizer
                )
            }
            candidates.mapNotNull { (language, recognizer) ->
                runCatching {
                    val text = recognizer.process(InputImage.fromBitmap(rendered, 0)).await()
                    PageOcr(text = text, width = rendered.width, height = rendered.height)
                }.getOrNull()?.let { language to it }
            }.maxByOrNull { (language, page) -> ocrScore(page.text.text, language) }?.second
                // 2.7.0 SPEC 3.2: a vertical scan by columns, rebuilt from ML Kit's pass.
                ?.let { page -> withVerticalColumns(page) }
                ?.let { page ->
                    if (page.columns != null) page else page.copy(
                        horizontalLines = separatePdfCaptions(page.text.recognizedOcrLines(), rendered.width) { line, split ->
                            rendered.captionGap(line, split)
                        }
                    )
                }
        } finally {
            rendered.recycle()
        }
        // Every recognizer failed; a page with no text on it is a result with no lines.
        if (result == null) onFailure(PdfOcrFailure.RECOGNITION_FAILED)
        if (result != null) {
            synchronized(ocrCache) {
                ocrCache[key] = result
                while (ocrCache.size > OCR_CACHE_LIMIT) {
                    ocrCache.remove(ocrCache.entries.first().key)
                }
            }
        }
        result
    }

    private fun Bitmap.captionGap(line: RecognizedLineBox, split: Int): IntRange? {
        val top = line.top.coerceAtLeast(0)
        val h = minOf(line.bottom, height) - top
        if (h !in 1..height / 8) return null
        val start = maxOf(0, split - 3 * h)
        val w = minOf(width, split + 2 * h) - start
        if (w <= 0) return null
        val strip = IntArray(w * h)
        getPixels(strip, 0, w, start, top, w, h)
        return captionPaperGap(strip, start, w, h, split)
    }

    private fun ocrLanguageHint(): LanguageCode? =
        settings.preferences.value.sourceChoice.language ?: languageHint()

    /**
     * 2.7.0 SPEC 3.2: [page] with its columns when it is a vertical scan
     * (vertical lines hold most of what ML Kit read): ML Kit's characters
     * put back column by column, ruby and stray marks left out, one line per
     * column ([verticalOcrColumns]); [page] as it is for a horizontal page,
     * an English book, or when nothing could be rebuilt. Nothing is read
     * again, so the page costs ML Kit's one pass; any failure leaves ML Kit's
     * own lines.
     */
    private fun withVerticalColumns(page: PageOcr): PageOcr {
        // On the emulator eval (PdfVerticalColumnEvalTest) reading each column again
        // (PdfVerticalColumnReader) beat ML Kit's own lines only on a heavy-ruby page (CER 15% vs 56%),
        // lost on taps on every vertical page (exact 0/19, 0/15, 1/36 vs 8, 3, 10) and on a two-page
        // spread (CER 18% vs 5%), and took 44–124 s a page. Nothing is read again: ML Kit's own pass is
        // rebuilt by columns from its characters ([verticalOcrColumns]; same eval, CER 6.4%, 5.0%, 5.1%
        // against 15.9%, 58.1%, 5.4%, exact taps 7, 3, 12 against 7, 3, 10, ML Kit's time plus 0.1 s).
        // Reading the columns again as horizontal rows in one pass read no better (CER 5.3–7.5%).
        if (!VERTICAL_COLUMN_READING) return page
        val columns = runCatching {
            verticalOcrColumns(page.text, page.width, page.height, ocrLanguageHint()?.tag)
        }.getOrNull()
        return if (columns == null) page else page.copy(columns = columns)
    }

    /** Chooses the OCR model that best matches the visible script when metadata is absent. */
    private fun ocrScore(value: String, language: LanguageCode?): Int {
        val cjk = value.count { it in '\u3040'..'\u30ff' || it in '\u3400'..'\u9fff' }
        val latin = value.count { it in 'A'..'Z' || it in 'a'..'z' }
        return when (language) {
            LanguageCode.JAPANESE -> cjk * 3 + latin
            LanguageCode.ENGLISH,
            null -> latin * 2 + cjk
            else -> cjk + latin
        }
    }

    private suspend fun extractText(
        ocr: PageOcr,
        point: PointF,
        pageRect: RectF,
        unit: QuickTranslationUnit
    ): ExtractedText? = withContext(Dispatchers.Default) {
        if (!pageRect.contains(point.x, point.y)) return@withContext null
        val bitmapPoint = PointF(
            (point.x - pageRect.left) / pageRect.width() * ocr.width,
            (point.y - pageRect.top) / pageRect.height() * ocr.height
        )
        val selected = selectText(
            recognized = ocr,
            point = bitmapPoint,
            pageWidth = ocr.width.toFloat(),
            pageHeight = ocr.height.toFloat(),
            unit = unit
        )
            ?: return@withContext null
        fun inView(box: RectF) = RectF(
            pageRect.left + box.left / ocr.width * pageRect.width(),
            pageRect.top + box.top / ocr.height * pageRect.height(),
            pageRect.left + box.right / ocr.width * pageRect.width(),
            pageRect.top + box.bottom / ocr.height * pageRect.height()
        )
        fun normalized(box: RectF) = RectF(
            (box.left / ocr.width).coerceIn(0f, 1f),
            (box.top / ocr.height).coerceIn(0f, 1f),
            (box.right / ocr.width).coerceIn(0f, 1f),
            (box.bottom / ocr.height).coerceIn(0f, 1f)
        )
        ExtractedText(
            text = selected.text,
            context = selected.context,
            bounds = inView(selected.bounds),
            normalizedBounds = normalized(selected.bounds),
            lines = selected.lines.map(::inView),
            normalizedLines = selected.lines.map(::normalized),
            atPageEdge = selected.atPageEdge,
            tooLong = selected.tooLong
        )
    }

    /**
     * 2.7.0 SPEC 3.1: ML Kit's lines (not its blocks) go to the shared
     * selector [PdfOcrTextSelector], the rules iOS selects with: nearest line,
     * ruby dropped, vertical flow right to left, paragraph window, paper-mode
     * columns, the sentence under the tap in the joined paragraph. [point] is
     * in the page bitmap's pixels.
     */
    private fun selectText(
        recognized: PageOcr,
        point: PointF,
        pageWidth: Float,
        pageHeight: Float,
        unit: QuickTranslationUnit
    ): ExtractedText? {
        val pdfLines = recognized.selectionLines
        if (pdfLines.isEmpty()) return null
        // The reader's language, else Japanese when the page has kana (as the
        // text repair decides); with neither the selector goes by the tapped line.
        val pageHasKana = recognized.fullText.any { char -> char in 'ぁ'..'ゖ' || char in 'ァ'..'ヺ' }
        val language = ocrLanguageHint() ?: LanguageCode.JAPANESE.takeIf { pageHasKana }
        val paperMode = paperModeEnabled()
        val tapX = (point.x / pageWidth).toDouble()
        val tapY = (point.y / pageHeight).toDouble()
        val selection = (
            if (unit == QuickTranslationUnit.PARAGRAPH) {
                PdfOcrTextSelector.paragraph(tapX, tapY, pdfLines, language, paperMode)
            } else {
                PdfOcrTextSelector.sentence(tapX, tapY, pdfLines, language, paperMode)
            }
            ) ?: return null
        var tooLong = false
        val validated = try {
            TranslationInputPolicy.validate(selection.text)
        } catch (error: TranslationFailure) {
            if (error != TranslationFailure.TextTooLong) return null
            tooLong = true
            selection.text.trim()
        }
        // One box per OCR line (2.5.0): the highlight is their outline, which
        // steps in at a short first or last line, not one box round them all.
        fun inBitmap(box: PdfOcrBox) = RectF(
            (box.left * pageWidth).toFloat(),
            (box.top * pageHeight).toFloat(),
            ((box.left + box.width) * pageWidth).toFloat(),
            ((box.top + box.height) * pageHeight).toFloat()
        )
        val lineBoxes = selection.boxes.map(::inBitmap)
        val bounds = RectF().also { result -> lineBoxes.forEach { result.union(it) } }
        // No box to put it on: the caller says so.
        if (bounds.isEmpty) return ExtractedText(text = validated, bounds = bounds, normalizedBounds = RectF())
        val context = selection.translationContext(validated)
        // The page's first and last line (of the column read, in 论文双栏模式):
        // a passage on either may be half a sentence cut by the page.
        val pageBoxes = pdfLines.map { line -> inBitmap(PdfOcrBox(line.left, line.top, line.width, line.height)) }
        val selectedLeft = lineBoxes.first().centerX() < pageWidth / 2f
        val boxes = if (paperMode) {
            pageBoxes.filter { box ->
                box.width() >= pageWidth * 0.72f || (box.centerX() < pageWidth / 2f) == selectedLeft
            }.ifEmpty { pageBoxes }
        } else {
            pageBoxes
        }
        val vertical = boxes.count { it.height() > it.width() * 1.5f } * 2 > boxes.size
        val first = if (vertical) boxes.maxByOrNull { it.right } else boxes.minByOrNull { it.top }
        val last = if (vertical) boxes.minByOrNull { it.left } else boxes.maxByOrNull { it.bottom }
        fun sameLine(box: RectF, line: RectF): Boolean = if (vertical) {
            box.left < line.right && box.right > line.left
        } else {
            box.top < line.bottom && box.bottom > line.top
        }
        val atPageEdge = lineBoxes.any { box ->
            (first != null && sameLine(box, first)) || (last != null && sameLine(box, last))
        }
        return ExtractedText(
            text = validated,
            context = context,
            atPageEdge = atPageEdge,
            bounds = bounds,
            normalizedBounds = RectF(
                (bounds.left / pageWidth).coerceIn(0f, 1f),
                (bounds.top / pageHeight).coerceIn(0f, 1f),
                (bounds.right / pageWidth).coerceIn(0f, 1f),
                (bounds.bottom / pageHeight).coerceIn(0f, 1f)
            ),
            lines = lineBoxes.filterNot { it.isEmpty },
            tooLong = tooLong
        )
    }

    private fun retryKey(request: TranslationRequest): String = buildString {
        append(currentPageIndex())
        append('|')
        append(ReaderTextNormalizer.normalized(request.text))
        append('|')
        append(request.sourceLanguage?.tag ?: "auto")
        append("->")
        append(request.targetLanguage.tag)
    }

    private suspend fun translate(
        asked: TranslationRequest,
        token: Long = ++requestToken
    ): TranslationCardState {
        // 读过的句子 (2.10.0): every request of a card carries the book it was read in.
        val request = if (asked.reading == null) asked.copy(reading = readingOrigin?.invoke()) else asked
        lastRequest = request
        if (token == requestToken) {
            publish(TranslationCardState.Loading(request.text))
        }
        // 2.1.0: the translation shows while it arrives; every piece, like the
        // final state, reaches the card only while this request is its own.
        return TranslationCardStreaming.translate(
            request = request,
            service = translationService,
            isCurrent = { token == requestToken },
            publish = ::publish,
            unavailableMessage = "翻译失败，请重试。"
        )
    }

    private fun publish(state: TranslationCardState) {
        // Loading is emitted by the current request only; later states are
        // checked against the request token first so a late result cannot win.
        onStateChanged(state)
        // Text still arriving is not a result yet: the haptic plays once, at the end.
        val isFinal = state !is TranslationCardState.Loading &&
            !(state is TranslationCardState.Success && state.isStreaming)
        if (isFinal && settings.preferences.value.translationHapticsEnabled) {
            onHapticFeedback?.invoke()
        }
    }

    private fun fittedPageRect(
        pageWidth: Float,
        pageHeight: Float,
        viewWidth: Float,
        viewHeight: Float
    ): RectF {
        val scale = min(viewWidth / pageWidth, viewHeight / pageHeight)
        val width = pageWidth * scale
        val height = pageHeight * scale
        val left = (viewWidth - width) / 2f
        val top = (viewHeight - height) / 2f
        return RectF(left, top, left + width, top + height)
    }

    /**
     * Returns the actual visible page rectangle from AndroidPdfViewer. Unlike
     * a view-fit rectangle this follows pinch zoom and scroll offsets, so OCR
     * hit testing and saved annotation markers remain aligned after a gesture.
     */
    private fun pageRectFor(pageIndex: Int, viewWidth: Int, viewHeight: Int): RectF? {
        val pdfView = actualPdfView() ?: return null
        val actualWidth = pdfView.width.takeIf { it > 0 } ?: viewWidth
        val actualHeight = pdfView.height.takeIf { it > 0 } ?: viewHeight
        if (actualWidth <= 0 || actualHeight <= 0 || pageIndex !in 0 until pdfView.pageCount) {
            return null
        }
        val pageSize = pdfView.getPageSize(pageIndex)
        val zoom = pdfView.zoom.takeIf { it.isFinite() && it > 0f } ?: return null
        val pageWidth = pageSize.width * zoom
        val pageHeight = pageSize.height * zoom
        if (pageWidth <= 0f || pageHeight <= 0f) return null
        val maxWidth = (0 until pdfView.pageCount)
            .map { pdfView.getPageSize(it).width }
            .filter { it > 0f }
            .maxOrNull()
            ?: pageSize.width
        val maxHeight = (0 until pdfView.pageCount)
            .map { pdfView.getPageSize(it).height }
            .filter { it > 0f }
            .maxOrNull()
            ?: pageSize.height
        // AndroidPdfViewer includes each fixed gap in the unscaled page
        // offset. Scaling only the paper makes every later page drift.
        var pageOffset = 0f
        for (index in 0 until pageIndex) {
            val size = pdfView.getPageSize(index)
            val length = if (pdfView.isSwipeVertical) size.height else size.width
            pageOffset += length + pdfView.spacingPx
        }
        val beforeLength = pageOffset * zoom
        val pageRect = if (pdfView.isSwipeVertical) {
            val left = pdfView.currentXOffset + (maxWidth * zoom - pageWidth) / 2f
            val top = pdfView.currentYOffset + beforeLength
            RectF(left, top, left + pageWidth, top + pageHeight)
        } else {
            val left = pdfView.currentXOffset + beforeLength
            val top = pdfView.currentYOffset + (maxHeight * zoom - pageHeight) / 2f
            RectF(left, top, left + pageWidth, top + pageHeight)
        }
        // TapEvent coordinates are relative to Readium's outer container while
        // AndroidPdfViewer may be nested one level below it.
        val root = navigator?.publicationView
        if (root != null) {
            val rootLocation = IntArray(2)
            val pdfLocation = IntArray(2)
            root.getLocationInWindow(rootLocation)
            pdfView.getLocationInWindow(pdfLocation)
            pageRect.offset(
                (pdfLocation[0] - rootLocation[0]).toFloat(),
                (pdfLocation[1] - rootLocation[1]).toFloat()
            )
        }
        return pageRect
    }

    /**
     * Readium exposes its PDF document as a container fragment. The actual
     * AndroidPdfViewer instance lives in that fragment's child view, so using
     * `publicationView` directly would silently fall back to a fit-to-screen
     * rectangle and lose pinch-zoom/scroll alignment.
     */
    private fun actualPdfView(): PDFView? {
        val root = navigator?.publicationView ?: return null
        return findPdfView(root)
    }

    private fun findPdfView(view: View): PDFView? {
        if (view is PDFView) return view
        if (view !is ViewGroup) return null
        for (index in 0 until view.childCount) {
            findPdfView(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    override fun close() {
        detach()
        synchronized(ocrCache) { ocrCache.clear() }
        latinRecognizer.close()
        chineseRecognizer.close()
        japaneseRecognizer.close()
        // Cancelling does not wait for a page still being rendered on the IO
        // dispatcher, and PdfRenderer refuses to close with a page open.
        // Leaving the reader in that instant must not crash it.
        runCatching { renderer.close() }
        runCatching { descriptor.close() }
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { result -> if (continuation.isActive) continuation.resume(result) }
        addOnFailureListener { error ->
            if (continuation.isActive) continuation.resumeWithException(error)
        }
        addOnCanceledListener { continuation.cancel() }
    }

    private companion object {
        const val RETRY_COOLDOWN_MILLIS = 5_000L
        const val RETRY_KEY_LIMIT = 128
        const val OCR_CACHE_LIMIT = 8
    }
}

/**
 * The outline of a PDF selection (2.5.0), as drawing steps in the px space of
 * [lines]: one closed, rounded block per group of lines that touch
 * ([ReaderSelectionOutline], the rules the EPUB reader paints with), which
 * steps in at a short first or last line instead of boxing them all.
 *
 * [lines] are the selection's line boxes in px; [density] is px per dp. The
 * outline is worked out in dp, the CSS-pixel-like unit its fixed sizes
 * (padding, corner radius) are meant in, and scaled back to px. A PDF has no
 * ruby, and says nothing of its writing mode: the lines run top to bottom
 * when most of them are clearly taller than wide, as the OCR text repair
 * decides for a scanned page.
 */
internal fun pdfSelectionOutlineCommands(
    lines: List<ReaderSelectionRect>,
    density: Double
): List<ReaderOutlinePathCommand> {
    val scale = if (density.isFinite() && density > 0.0) density else 1.0
    val boxes = lines.filter {
        it.x.isFinite() && it.y.isFinite() && it.width.isFinite() && it.height.isFinite() &&
            it.width > 0.0 && it.height > 0.0
    }
    if (boxes.isEmpty()) return emptyList()
    val vertical = boxes.count { it.height > it.width * 1.5 } * 2 > boxes.size
    val outline = ReaderSelectionOutline.outline(
        base = boxes.map { ReaderSelectionRect(it.x / scale, it.y / scale, it.width / scale, it.height / scale) },
        annotations = emptyList(),
        vertical = vertical
    )
    return ReaderSelectionOutline.pathCommands(outline.rings).map { command ->
        when (command) {
            is ReaderOutlinePathCommand.MoveTo -> ReaderOutlinePathCommand.MoveTo(command.x * scale, command.y * scale)
            is ReaderOutlinePathCommand.LineTo -> ReaderOutlinePathCommand.LineTo(command.x * scale, command.y * scale)
            is ReaderOutlinePathCommand.CubicTo -> ReaderOutlinePathCommand.CubicTo(
                command.x1 * scale, command.y1 * scale,
                command.x2 * scale, command.y2 * scale,
                command.x * scale, command.y * scale
            )
            ReaderOutlinePathCommand.Close -> ReaderOutlinePathCommand.Close
        }
    }
}

/**
 * [pdfSelectionOutlineCommands] as a Compose path moved by ([dx], [dy]) px:
 * what the reader's selection layer fills with the theme's tint and strokes
 * once round its outer edge, in place of a rounded rectangle per line.
 */
fun selectionOutlinePath(
    lines: List<RectF>,
    density: Float,
    dx: Float = 0f,
    dy: Float = 0f
): androidx.compose.ui.graphics.Path {
    val path = androidx.compose.ui.graphics.Path()
    val commands = pdfSelectionOutlineCommands(
        lines.map {
            ReaderSelectionRect(
                it.left.toDouble(), it.top.toDouble(), it.width().toDouble(), it.height().toDouble()
            )
        },
        density.toDouble()
    )
    commands.forEach { command ->
        when (command) {
            is ReaderOutlinePathCommand.MoveTo -> path.moveTo(command.x.toFloat() + dx, command.y.toFloat() + dy)
            is ReaderOutlinePathCommand.LineTo -> path.lineTo(command.x.toFloat() + dx, command.y.toFloat() + dy)
            is ReaderOutlinePathCommand.CubicTo -> path.cubicTo(
                command.x1.toFloat() + dx, command.y1.toFloat() + dy,
                command.x2.toFloat() + dx, command.y2.toFloat() + dy,
                command.x.toFloat() + dx, command.y.toFloat() + dy
            )
            ReaderOutlinePathCommand.Close -> path.close()
        }
    }
    return path
}
