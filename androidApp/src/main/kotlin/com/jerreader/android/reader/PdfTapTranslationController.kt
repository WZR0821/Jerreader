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
import com.jerreader.shared.library.ReaderSelectionOutline
import com.jerreader.shared.library.ReaderSelectionRect
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.translation.ReaderCrossPageContextBuilder
import com.jerreader.shared.translation.ReaderCrossPageTextFragment
import com.jerreader.shared.translation.ReaderTextNormalizer
import com.jerreader.shared.translation.ReaderTranslationContext
import com.jerreader.shared.translation.TranslationInputPolicy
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
import kotlin.math.hypot
import kotlin.math.min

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
    private val onPreviousPageRequested: (() -> Unit)? = null,
    private val onNextPageRequested: (() -> Unit)? = null,
    private val onHighlightChanged: ((List<RectF>) -> Unit)? = null,
    private val onSelectionInvalidated: (() -> Unit)? = null,
    /**
     * A tap that found no text on the page, or with quick translation off any
     * tap, so the reader can show or hide its bars the way iOS does.
     */
    private val onBlankTap: (() -> Unit)? = null,
    private val timeSource: () -> Long = System::currentTimeMillis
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

    private data class OcrCacheKey(
        val pageIndex: Int,
        val viewWidth: Int,
        val viewHeight: Int,
        val language: LanguageCode?
    )

    private data class PageOcr(
        val text: Text,
        val width: Int,
        val height: Int
    )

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
        val atPageEdge: Boolean = false
    )

    private val inputListener = object : InputListener {
        override fun onTap(event: TapEvent): Boolean {
            val preferences = settings.preferences.value
            if (!preferences.quickTranslationEnabled) {
                // Nothing else claims a PDF tap here; iOS toggles the bars.
                onBlankTap?.invoke()
                return onBlankTap != null
            }
            if (!preferences.disablesTapPageTurnsDuringQuickTranslation) {
                val width = navigator?.publicationView?.width?.takeIf { it > 0 } ?: 0
                if (width > 0 && event.point.x <= width * EDGE_PAGE_TURN_RATIO) {
                    invalidateForNewTap()
                    onPreviousPageRequested?.invoke()
                    return true
                }
                if (width > 0 && event.point.x >= width * (1f - EDGE_PAGE_TURN_RATIO)) {
                    invalidateForNewTap()
                    onNextPageRequested?.invoke()
                    return true
                }
            }
            invalidateForNewTap()
            lastTapPoint = PointF(event.point.x, event.point.y)
            requestToken++
            job?.cancel()
            job = scope.launch {
                if (translateAt(event.point) == null) onBlankTap?.invoke()
            }
            return true
        }
    }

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

    /** Reuses the normal PDF request path for a locally completed cross-page segment. */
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
        val current = currentPageIndex().coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))
        // The PDF scrolls continuously, so the end of the page before the
        // current one, or the start of the next, is usually on screen as well.
        // Only the current page used to be looked at: a tap on the others did
        // nothing but toggle the bars, after recognizing the wrong page.
        val (pageIndex, pageRect) = withContext(Dispatchers.Main.immediate) {
            listOf(current, current - 1, current + 1)
                .filter { it in 0 until renderer.pageCount }
                .firstNotNullOfOrNull { index ->
                    pageRectFor(index, viewWidth, viewHeight)
                        ?.takeIf { it.contains(point.x, point.y) }
                        ?.let { index to it }
                }
        } ?: return null
        val extracted = extractText(
            pageIndex = pageIndex,
            point = point,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            pageRect = pageRect,
            unit = settings.preferences.value.quickTranslationUnit
        ) ?: return null
        lastSelectionGeometry = RectF(extracted.normalizedBounds)
        lastSelectionLines = extracted.normalizedLines.ifEmpty { listOf(extracted.normalizedBounds) }
            .map(::RectF)
        lastSelectionPageIndex = pageIndex
        lastSelectionAtPageEdge = extracted.atPageEdge
        // Line by line (2.5.0): the reader draws them as one outline.
        onHighlightChanged?.invoke(extracted.lines.ifEmpty { listOf(extracted.bounds) })
        val preferences = settings.preferences.value
        val request = TranslationRequest(
            text = extracted.text,
            sourceLanguage = preferences.sourceChoice.language ?: languageHint(),
            targetLanguage = preferences.targetLanguage,
            context = extracted.context
        )
        return translate(request, token)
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
                    renderer.openPage(pageIndex).use { page -> page.width to page.height }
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
    private suspend fun recognizePage(pageIndex: Int): Pair<String, Text>? {
        val page = withContext(Dispatchers.IO) {
            runCatching { renderer.openPage(pageIndex).use { it.width to it.height } }.getOrNull()
        } ?: return null
        val ocr = ocrPage(pageIndex, page.first, page.second) ?: return null
        val text = ReaderTextNormalizer.normalized(repairedOcrText(ocr.text.text, ocr.text))
        return text.takeIf(String::isNotEmpty)?.let { it to ocr.text }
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
    private fun repairedOcrText(text: String, page: Text): String {
        val hint = ocrLanguageHint()
        val japanese = hint == LanguageCode.JAPANESE ||
            (hint == null && page.text.any { it in '\u3041'..'\u3096' || it in '\u30A1'..'\u30FA' })
        if (!japanese) return text
        val boxes = page.textBlocks.flatMap { it.lines }.mapNotNull { it.boundingBox }
        val vertical = boxes.count { it.height() > it.width() * 1.5f } * 2 > boxes.size
        return MangaTextPolicy.repairedByContext(text, vertical = vertical, language = MangaTextLanguage.JAPANESE)
    }

    private suspend fun ocrPage(
        pageIndex: Int,
        viewWidth: Int,
        viewHeight: Int
    ): PageOcr? = withContext(Dispatchers.Default) {
        if (viewWidth <= 0 || viewHeight <= 0 || renderer.pageCount <= 0) {
            return@withContext null
        }
        val key = OcrCacheKey(pageIndex, viewWidth, viewHeight, ocrLanguageHint())
        synchronized(ocrCache) { ocrCache[key] }?.let { return@withContext it }
        val rendered = withContext(Dispatchers.IO) {
            runCatching {
                renderer.openPage(pageIndex).use { page ->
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
            }.getOrNull()
        } ?: return@withContext null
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
        } finally {
            rendered.recycle()
        }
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

    private fun ocrLanguageHint(): LanguageCode? =
        settings.preferences.value.sourceChoice.language ?: languageHint()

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
        pageIndex: Int,
        point: PointF,
        viewWidth: Int,
        viewHeight: Int,
        pageRect: RectF,
        unit: QuickTranslationUnit
    ): ExtractedText? = withContext(Dispatchers.Default) {
        if (viewWidth <= 0 || viewHeight <= 0 || renderer.pageCount <= 0) return@withContext null
        val ocr = ocrPage(pageIndex, viewWidth, viewHeight) ?: return@withContext null
        if (!pageRect.contains(point.x, point.y)) return@withContext null
        val bitmapPoint = PointF(
            (point.x - pageRect.left) / pageRect.width() * ocr.width,
            (point.y - pageRect.top) / pageRect.height() * ocr.height
        )
        val selected = selectText(
            recognized = ocr.text,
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
            atPageEdge = selected.atPageEdge
        )
    }

    private fun selectText(
        recognized: Text,
        point: PointF,
        pageWidth: Float,
        pageHeight: Float,
        unit: QuickTranslationUnit
    ): ExtractedText? {
        val allLines = recognized.textBlocks.flatMap { block ->
            block.lines.map { line -> block to line }
        }.filter { it.second.boundingBox != null }
        val lines = if (paperModeEnabled()) {
            val leftColumn = point.x < pageWidth / 2f
            allLines.filter { (block, line) ->
                val blockBox = block.boundingBox
                val lineBox = line.boundingBox ?: return@filter false
                val spansMostOfPage = blockBox != null && blockBox.width() >= pageWidth * 0.72f
                spansMostOfPage || ((lineBox.centerX() < pageWidth / 2f) == leftColumn)
            }.ifEmpty { allLines }
        } else {
            allLines
        }
        val nearest = lines.minByOrNull { (_, line) ->
            val box = checkNotNull(line.boundingBox)
            val dx = when {
                point.x < box.left -> box.left - point.x
                point.x > box.right -> point.x - box.right
                else -> 0f
            }
            val dy = when {
                point.y < box.top -> box.top - point.y
                point.y > box.bottom -> point.y - box.bottom
                else -> 0f
            }
            hypot(dx, dy)
        } ?: return null
        val nearestBox = checkNotNull(nearest.second.boundingBox)
        val dx = when {
            point.x < nearestBox.left -> nearestBox.left - point.x
            point.x > nearestBox.right -> point.x - nearestBox.right
            else -> 0f
        }
        val dy = when {
            point.y < nearestBox.top -> nearestBox.top - point.y
            point.y > nearestBox.bottom -> point.y - nearestBox.bottom
            else -> 0f
        }
        val normalizedDistanceSquared =
            (dx / pageWidth).let { it * it } + (dy / pageHeight).let { it * it }
        if (normalizedDistanceSquared > MAX_LINE_HIT_DISTANCE_SQUARED) return null
        // 2.5.0 §2: the tapped text with its misread marks put back, as its
        // page is for the context. The repair keeps every character's place
        // (one for one), so a line is found in its block at the same offset.
        val rawBlock = nearest.first.text
        val repairedBlock = repairedOcrText(rawBlock, recognized)
        val blockText = repairedBlock.trim()
        if (blockText.isEmpty()) return null
        val selected = if (unit == QuickTranslationUnit.PARAGRAPH) {
            blockText
        } else {
            sentenceContainingLine(blockText, repairedLine(nearest.second.text, rawBlock, repairedBlock, recognized))
        }
        val validated = runCatching { TranslationInputPolicy.validate(selected) }.getOrNull()
            ?: return null
        // One box per OCR line (2.5.0): the highlight is their outline, which
        // steps in at a short first or last line, not one box round them all.
        val lineBoxes = if (unit == QuickTranslationUnit.PARAGRAPH) {
            nearest.first.lines.mapNotNull { it.boundingBox }.map(::RectF)
        } else {
            sentenceLines(
                block = nearest.first,
                blockText = blockText,
                sentence = selected,
                fallback = nearestBox,
                page = recognized
            )
        }
        val bounds = RectF().also { result -> lineBoxes.forEach { result.union(it) } }
        if (bounds.isEmpty) return null
        // Like iOS, up to 600 characters of the page on either side of the
        // sentence, cut to the shared window.
        val pageText = repairedOcrText(recognized.text, recognized)
        val start = pageText.indexOf(selected).takeIf { it >= 0 }
        val context = start?.let {
            val end = it + selected.length
            ReaderTranslationContext.window(
                highlight = validated,
                before = pageText.substring(maxOf(0, it - PAGE_CONTEXT_LENGTH), it),
                after = pageText.substring(end, minOf(pageText.length, end + PAGE_CONTEXT_LENGTH))
            )
        }
        // The page's first and last line (of the column read, in 论文双栏模式):
        // a passage on either may be half a sentence cut by the page.
        val boxes = lines.mapNotNull { it.second.boundingBox }
        val vertical = boxes.count { it.height() > it.width() * 1.5f } * 2 > boxes.size
        val first = if (vertical) boxes.maxByOrNull { it.right } else boxes.minByOrNull { it.top }
        val last = if (vertical) boxes.minByOrNull { it.left } else boxes.maxByOrNull { it.bottom }
        fun sameLine(box: RectF, line: android.graphics.Rect): Boolean = if (vertical) {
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
            lines = lineBoxes.filterNot { it.isEmpty }
        )
    }

    /**
     * [line] of a block read as [rawBlock], with its marks put back as they
     * were in [repairedBlock] (the block repaired as a whole, so a mark at
     * the start of the line is judged with the line before it). The repair
     * is one character for one, so the line sits at the same offset in both.
     */
    private fun repairedLine(
        line: String,
        rawBlock: String,
        repairedBlock: String,
        page: Text,
        from: Int = 0
    ): String {
        val at = rawBlock.indexOf(line, from.coerceIn(0, rawBlock.length))
        if (at >= 0 && repairedBlock.length == rawBlock.length) return repairedBlock.substring(at, at + line.length)
        return repairedOcrText(line, page)
    }

    /** Maps a selected sentence back to only the OCR lines it occupies, one box per line. */
    private fun sentenceLines(
        block: Text.TextBlock,
        blockText: String,
        sentence: String,
        fallback: android.graphics.Rect,
        page: Text
    ): List<RectF> {
        val start = blockText.indexOf(sentence).takeIf { it >= 0 } ?: 0
        val end = (start + sentence.length).coerceAtMost(blockText.length)
        val result = mutableListOf<RectF>()
        var cursor = 0
        // [blockText] is the repaired block, trimmed; its lines are repaired
        // with it (2.5.0 §2), so each is found where it is and the boxes
        // match the characters of the sentence.
        val rawBlock = block.text
        val repairedBlock = repairedOcrText(rawBlock, page)
        var rawCursor = 0
        block.lines.forEach { line ->
            val lineText = repairedLine(line.text, rawBlock, repairedBlock, page, from = rawCursor)
            rawBlock.indexOf(line.text, rawCursor).takeIf { it >= 0 }?.let { rawCursor = it + line.text.length }
            val lineStart = blockText.indexOf(lineText, cursor).takeIf { it >= 0 } ?: cursor
            val lineEnd = (lineStart + lineText.length).coerceAtMost(blockText.length)
            if (lineEnd > start && lineStart < end) {
                line.boundingBox?.let { result.add(RectF(it)) }
            }
            cursor = maxOf(cursor, lineEnd)
        }
        return result.ifEmpty { listOf(RectF(fallback)) }
    }

    private fun sentenceContainingLine(block: String, line: String): String {
        val focus = block.indexOf(line).takeIf { it >= 0 }?.plus(line.length / 2) ?: 0
        var start = focus.coerceIn(0, block.length)
        var end = start
        while (start > 0 && block[start - 1] !in SENTENCE_ENDINGS) start--
        while (end < block.length && block[end] !in SENTENCE_ENDINGS) end++
        if (end < block.length) end++
        return block.substring(start, end).trim().ifEmpty { line.trim() }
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
        request: TranslationRequest,
        token: Long = ++requestToken
    ): TranslationCardState {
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
            unavailableMessage = "未能识别或翻译这一页，请稍后重试。"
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
        val beforeLength = if (pdfView.isSwipeVertical) {
            (0 until pageIndex).sumOf { pdfView.getPageSize(it).height.toDouble() }
                .toFloat() * zoom + pageIndex * pdfView.spacingPx
        } else {
            (0 until pageIndex).sumOf { pdfView.getPageSize(it).width.toDouble() }
                .toFloat() * zoom + pageIndex * pdfView.spacingPx
        }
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
        val SENTENCE_ENDINGS = charArrayOf('。', '！', '？', '.', '!', '?')
        /** Page text taken on each side of the sentence for its context, as on iOS. */
        const val PAGE_CONTEXT_LENGTH = 600
        const val RETRY_COOLDOWN_MILLIS = 5_000L
        const val RETRY_KEY_LIMIT = 128
        const val OCR_CACHE_LIMIT = 8
        const val EDGE_PAGE_TURN_RATIO = 0.12f
        const val MAX_LINE_HIT_DISTANCE_SQUARED = 0.008f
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
