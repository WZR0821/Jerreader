package com.jerreader.android.comic

import android.graphics.Bitmap
import android.graphics.Color
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.jerreader.shared.manga.MangaCellShape
import com.jerreader.shared.manga.MangaEraseSpan
import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaLocateOutcome
import com.jerreader.shared.manga.MangaPageAnalysis
import com.jerreader.shared.manga.MangaPageEraser
import com.jerreader.shared.manga.MangaLanguageJudgement
import com.jerreader.shared.manga.MangaPixelRect
import com.jerreader.shared.manga.MangaTextCrops
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextLine
import com.jerreader.shared.manga.MangaTextLocation
import com.jerreader.shared.manga.MangaTextLocator
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.manga.MangaTextRules
import com.jerreader.shared.manga.MangaTextSource
import java.nio.charset.Charset
import kotlin.coroutines.resume
import kotlin.math.abs
import android.util.Log
import com.jerreader.android.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** One block read off a page, as iOS `MangaReadBlock`; rects in unit coordinates. */
data class MangaReadBlock(
    val text: String,
    val isEnclosed: Boolean,
    val isManual: Boolean,
    val isSoundEffect: Boolean,
    val bounds: ComicUnitRect,
    val textBounds: ComicUnitRect,
    val isVertical: Boolean,
    /**
     * The language the text was tidied and judged in: the book's, or for a
     * book without a language tag, what [MangaTextLanguage.resolved] made of
     * the reading.
     */
    val language: MangaTextLanguage,
    /**
     * The block's lines (columns for vertical text) in reading order, in the
     * same unit coordinates; empty when the geometry is unknown (a window
     * read around the finger). What is highlighted (2.2.3, as iOS).
     */
    val lines: List<ComicUnitRect> = emptyList(),
    /**
     * Only part of the block was read: the fullest reading still covers too
     * few of the glyphs found there. The card says so (2.2.3).
     */
    val isPartial: Boolean = false,
    /**
     * The block's inked readings (furigana), in the same unit coordinates
     * (2.5.0, as iOS): the selection's outline takes them in, so a column's
     * readings stick out of its fill instead of being left outside.
     */
    val furigana: List<ComicUnitRect> = emptyList(),
    /** One glyph of the text as a share of the page's width; 0 when unknown. */
    val glyphSize: Double = 0.0,
    /**
     * A white balloon holding one short line (2.9.0,
     * [MangaTextLocator.isShortBalloon]), where 整页翻译 believes a reading
     * of one letter and marks (あ…, [MangaTextPolicy.isPlausiblePageText]).
     */
    val isShortBalloon: Boolean = false,
    /**
     * How [language] was decided (2.9.0): [MangaLanguageJudgement.SCRIPT]
     * when it is the other CJK language than the book's (a balloon in a
     * Japanese or untagged book that read again in Chinese is clearly Chinese
     * is CHINESE; kana in a Chinese book are JAPANESE; a reader's correction
     * by its script). [MangaLanguageJudgement.LIKELY_CHINESE] never occurs
     * here: it is for the second engine iOS reads taps with.
     */
    val languageJudgement: MangaLanguageJudgement = MangaLanguageJudgement.BOOK
) {
    /**
     * The language the block was judged to be in ([language]), for the
     * card's 已是中文 and for 整页翻译 leaving such blocks as they are (2.9.0).
     */
    val resolvedLanguage: MangaTextLanguage get() = language

    /**
     * What 整页翻译 believes of this reading (2.9.0,
     * [MangaTextPolicy.isPlausiblePageTextForTag] in its own language, short
     * balloons included).
     */
    val isPlausiblePageText: Boolean
        get() = MangaTextPolicy.isPlausiblePageTextForTag(text, language.pageTextTag, isShortBalloon)

    /** What the page highlights: the text's own lines, or its glyph box. */
    val highlightRects: List<ComicUnitRect>
        get() = lines.ifEmpty { listOf(textBounds) }

    /** The union of [highlightRects]. */
    val highlightBounds: ComicUnitRect
        get() {
            val rects = highlightRects
            val minX = rects.minOf { it.x }
            val minY = rects.minOf { it.y }
            val maxX = rects.maxOf { it.x + it.width }
            val maxY = rects.maxOf { it.y + it.height }
            return ComicUnitRect(minX, minY, maxX - minX, maxY - minY)
        }
}

/** The tag [MangaTextPolicy.isPlausiblePageTextForTag] judges a reading by (2.6.0, iOS `pageTextTag`). */
internal val MangaTextLanguage.pageTextTag: String
    get() = when (this) {
        MangaTextLanguage.JAPANESE -> "ja"
        MangaTextLanguage.ENGLISH -> "en"
        MangaTextLanguage.CHINESE -> "zh"
    }

/**
 * What a long press can select in a block (2.2.3 §7, as iOS
 * `MangaSelectionTarget`): its pieces in reading order, words for English
 * rows and lines (columns) otherwise, in unit coordinates of the page, and
 * the one under the finger. Selections snap to whole pieces.
 */
data class MangaSelectionTarget(
    /** The block the pieces belong to, located but not read (text ""). */
    val block: MangaReadBlock,
    val segments: List<ComicUnitRect>,
    val index: Int,
    val byWord: Boolean,
    /** The block's furigana, each with the piece it reads (2.5.0). */
    val furigana: List<ComicSelectionFurigana> = emptyList()
) {
    /** The union of the pieces [from]..[to]. */
    fun bounds(from: Int, to: Int): ComicUnitRect {
        val rects = segments.subList(minOf(from, to), maxOf(from, to) + 1)
        val minX = rects.minOf { it.x }
        val minY = rects.minOf { it.y }
        val maxX = rects.maxOf { it.x + it.width }
        val maxY = rects.maxOf { it.y + it.height }
        return ComicUnitRect(minX, minY, maxX - minX, maxY - minY)
    }

    /** The piece nearest a unit point, for a handle being dragged. */
    fun nearestSegment(x: Double, y: Double): Int {
        var best = index
        var bestDistance = Double.POSITIVE_INFINITY
        for ((offset, rect) in segments.withIndex()) {
            val dx = maxOf(0.0, maxOf(rect.x - x, x - (rect.x + rect.width)))
            val dy = maxOf(0.0, maxOf(rect.y - y, y - (rect.y + rect.height)))
            val distance = dx * dx + dy * dy
            if (distance < bestDistance) {
                bestDistance = distance
                best = offset
            }
        }
        return best
    }
}

/** One inked reading of a selection's block and the piece ([segment]) it sits beside (2.5.0). */
data class ComicSelectionFurigana(val segment: Int, val rect: ComicUnitRect)

sealed interface MangaReadOutcome {
    data class Found(val block: MangaReadBlock) : MangaReadOutcome
    /** Something text-shaped was there, but no crop gave a believable reading. */
    data class Unreadable(val bounds: ComicUnitRect) : MangaReadOutcome
    data object PageFurniture : MangaReadOutcome
    data object Nothing : MangaReadOutcome
}

/**
 * Reads the text of a comic page on the device (2.2.0), as iOS
 * `MangaPageTextReader`: the shared rules find and crop the block, ML Kit
 * reads it. ML Kit reads horizontal lines, so vertical text is first
 * re-stacked into one line. Pages are analysed at most 2200 px on the long
 * side; three pages are kept.
 *
 * A book without a language tag is located with the Japanese rules (nothing
 * has been read yet); each reading then settles its own language through
 * [MangaTextLanguage.resolved], which tidies and judges it and becomes the
 * block's [MangaReadBlock.language].
 */
class MangaPageTextReader(bookLanguage: String?) {
    enum class Language { JAPANESE, CHINESE, ENGLISH }

    /** A reading and the language it was tidied in; empty text: nothing believable. */
    private data class Reading(
        val text: String,
        val language: MangaTextLanguage,
        /** [MangaTextPolicy.completeness] of the reading against its block. */
        val completeness: Double = 1.0,
        val isPartial: Boolean = false,
        /** 2.9.0: how [language] was decided. */
        val judgement: MangaLanguageJudgement = MangaLanguageJudgement.BOOK
    )

    /**
     * A block located by geometry, ready to read: the analysis it was found
     * in, the tap in that analysis, and where that analysis sits on the page.
     */
    private class LocatedTarget(
        val location: MangaTextLocation,
        val analysis: MangaPageAnalysis,
        val tap: Pair<Int, Int>?,
        val offsetX: Int = 0,
        val offsetY: Int = 0
    )

    private sealed interface TapTarget {
        class Located(val target: LocatedTarget) : TapTarget
        /** Dark surroundings with no blobs: the square around the finger. */
        data object DarkWindow : TapTarget
        /** A margin block (2.6.0): a note or a page number, not read. */
        data object Furniture : TapTarget
        data object Nothing : TapTarget
    }

    private class PageState(val analysis: MangaPageAnalysis) {
        var inverted: MangaPageAnalysis? = null
        val readings = mutableMapOf<Pair<MangaPixelRect, Boolean>, Reading>()
        val blocks = mutableListOf<MangaReadBlock>()
        var didScanEnclosed = false
        /**
         * 2.6.0: every block of text on the page by geometry
         * ([MangaTextLocator.pageTextBlocks], margin furniture left out),
         * found once; taps, the prescan and 整页翻译 all use it.
         */
        var locations: List<MangaTextLocation>? = null
        /** The page blocks that are margin furniture ([MangaTextLocator.marginFurniture]): not read, not a known block. */
        var marginLocations: List<MangaTextLocation> = emptyList()
        /** The boxes of [locations] in unit coordinates, set with them. */
        var enclosedBounds: List<ComicUnitRect>? = null
    }

    private val bookLanguageTag: String? = bookLanguage?.trim()?.takeIf(String::isNotEmpty)
    private val language: Language = MangaPageTextReader.language(bookLanguageTag)

    private val rulesLanguage: MangaTextLanguage = when (language) {
        Language.JAPANESE -> MangaTextLanguage.JAPANESE
        Language.CHINESE -> MangaTextLanguage.CHINESE
        Language.ENGLISH -> MangaTextLanguage.ENGLISH
    }
    private val recognizer: TextRecognizer = when (language) {
        Language.ENGLISH -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        Language.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        Language.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    /**
     * The Chinese model, made when a reading first needs it (2.9.0): a block
     * of a Japanese or untagged book that the Japanese model read as kanji and
     * few kana is read again with it. The dependency is already in the app.
     */
    private var chineseModel: TextRecognizer? = null

    private fun chineseRecognizer(): TextRecognizer = synchronized(this) {
        chineseModel ?: TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            .also { chineseModel = it }
    }
    private val shiftJIS = Charset.forName("Shift_JIS")
    private val pages = mutableMapOf<Int, PageState>()
    private val recency = mutableListOf<Int>()
    private val stateLock = Any()
    /** Page analyses under way, so a tap and the page scan preparing the same page share one (2.2.3 §4). */
    private val preparing = mutableMapOf<Int, Deferred<MangaPageAnalysis>>()
    private val analysisScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /**
     * What a tap read on a page before the page itself was analysed (the
     * window around the finger, [quickRead]), in page coordinates; handed to
     * the page once it is.
     */
    private val earlyReadings = mutableMapOf<Int, MutableMap<Pair<MangaPixelRect, Boolean>, Reading>>()
    private val earlyBlocks = mutableMapOf<Int, MutableList<MangaReadBlock>>()

    /**
     * Labels a page once; later calls are free, and a call while the page is
     * being labelled waits for that one instead of labelling it again.
     */
    suspend fun prepare(page: Int, bitmap: Bitmap) {
        val started = System.nanoTime()
        val pending = synchronized(stateLock) {
            if (pages.containsKey(page)) {
                touch(page)
                return
            }
            preparing[page] ?: analysisScope.async {
                MangaPageAnalysis(analysisGray(bitmap))
            }.also { preparing[page] = it }
        }
        val analysis = pending.await()
        synchronized(stateLock) {
            if (preparing[page] === pending) preparing.remove(page)
            if (!pages.containsKey(page)) {
                val state = PageState(analysis)
                earlyReadings.remove(page)?.forEach { (key, reading) -> state.readings.putIfAbsent(key, reading) }
                earlyBlocks.remove(page)?.let { state.blocks += it }
                pages[page] = state
                Log.d(LOG_TAG, "page $page analysed in ${(System.nanoTime() - started) / 1_000_000} ms, ${analysis.width}x${analysis.height}")
            }
            touch(page)
            while (recency.size > CACHED_PAGES) {
                val oldest = recency.removeAt(0)
                pages.remove(oldest)
                earlyReadings.remove(oldest)
                earlyBlocks.remove(oldest)
            }
        }
    }

    private fun touch(page: Int) {
        recency.remove(page)
        recency.add(page)
    }

    fun isPrepared(page: Int): Boolean = synchronized(stateLock) { pages.containsKey(page) }

    /** Where the text under a tap is, by geometry alone. */
    private suspend fun tapTarget(state: PageState, px: Int, py: Int): TapTarget {
        val analysis = state.analysis
        val dark = withContext(Dispatchers.Default) { MangaTextLocator.isDark(analysis.image, px, py) }
        // 2.6.0: a tap on a block the page's detection found reads that block.
        if (!dark) {
            val block = pageBlock(state, px, py)
            if (block != null) return TapTarget.Located(LocatedTarget(block, analysis, px to py))
            if (isOnMarginBlock(state, px, py)) return TapTarget.Furniture
        }
        val target = if (dark) invertedAnalysis(state) else analysis
        return withContext(Dispatchers.Default) {
            val outcome = MangaTextLocator.locate(
                target,
                px,
                py,
                isInverted = dark,
                detectsFurigana = rulesLanguage.detectsFurigana,
                allowsVertical = rulesLanguage.supportsVerticalText
            )
            if (outcome is MangaLocateOutcome.Text) {
                return@withContext TapTarget.Located(LocatedTarget(outcome.location, target, px to py))
            }
            // Coloured/shaded caption boxes (e.g. orange narration boxes in colour comics)
            // sit below page white but hold dark lettering; locally stretch and retry once.
            if (!dark) {
                val local = MangaTextLocator.coloredBoxAnalysis(
                    analysis.image, px, py, analysis.whiteThreshold
                )
                if (local != null) {
                    val localOutcome = MangaTextLocator.locate(
                        local.analysis,
                        local.tapX,
                        local.tapY,
                        isInverted = false,
                        detectsFurigana = rulesLanguage.detectsFurigana,
                        allowsVertical = rulesLanguage.supportsVerticalText
                    )
                    if (localOutcome is MangaLocateOutcome.Text) {
                        return@withContext TapTarget.Located(
                            LocatedTarget(
                                localOutcome.location,
                                local.analysis,
                                local.tapX to local.tapY,
                                offsetX = local.offsetX,
                                offsetY = local.offsetY
                            )
                        )
                    }
                }
            }
            if (dark) TapTarget.DarkWindow else TapTarget.Nothing
        }
    }

    /** Every block of text on a prepared page by geometry (2.6.0), found once. */
    private suspend fun pageLocations(state: PageState): List<MangaTextLocation> {
        synchronized(stateLock) { state.locations }?.let { return it }
        val started = System.nanoTime()
        val analysis = state.analysis
        val (found, margin) = withContext(Dispatchers.Default) {
            val all = MangaTextLocator.pageTextBlocks(
                analysis,
                detectsFurigana = rulesLanguage.detectsFurigana,
                allowsVertical = rulesLanguage.supportsVerticalText
            )
            val furniture = MangaTextLocator.marginFurniture(analysis, all)
            Pair(
                all.indices.filter { !furniture[it] }.map { all[it] },
                all.indices.filter { furniture[it] }.map { all[it] }
            )
        }
        return synchronized(stateLock) {
            state.locations ?: found.also {
                state.locations = it
                state.marginLocations = margin
                state.enclosedBounds = it.map { location -> unitRect(location.bounds, analysis) }
                Log.d(
                    LOG_TAG,
                    "page text blocks: ${it.size} (+${margin.size} in the margin) in " +
                        "${(System.nanoTime() - started) / 1_000_000} ms"
                )
            }
        }
    }

    /** Whether a tap at (x, y) is on a margin block of the page (2.6.0). */
    private suspend fun isOnMarginBlock(state: PageState, x: Int, y: Int): Boolean {
        pageLocations(state)
        return synchronized(stateLock) { state.marginLocations }.any { location ->
            location.bounds
                .expanded(maxOf(3, Math.round(0.5 * location.layout.glyphSize).toInt()))
                .contains(x, y)
        }
    }

    /**
     * The page block a tap at (x, y) is on (2.6.0): one whose box, grown by
     * half a glyph, holds the tap; of several, the one whose text is nearest,
     * then the smaller.
     */
    private suspend fun pageBlock(state: PageState, x: Int, y: Int): MangaTextLocation? {
        var best: MangaTextLocation? = null
        var bestDistance = Int.MAX_VALUE
        var bestArea = Int.MAX_VALUE
        for (location in pageLocations(state)) {
            val grow = maxOf(3, Math.round(0.5 * location.layout.glyphSize).toInt())
            if (!location.bounds.expanded(grow).contains(x, y)) continue
            val text = location.textBounds
            val distance = maxOf(0, maxOf(text.minX - x, x - text.maxX)) + maxOf(0, maxOf(text.minY - y, y - text.maxY))
            val area = location.bounds.area
            if (distance < bestDistance || (distance == bestDistance && area < bestArea)) {
                bestDistance = distance
                bestArea = area
                best = location
            }
        }
        return best
    }

    /**
     * The block under a tap as geometry finds it, nothing read (its text is
     * empty): shown while the recognizer runs (2.2.3). Null when nothing there
     * looks like text, or the page is not prepared.
     */
    suspend fun locatedBlock(page: Int, x: Double, y: Double): MangaReadBlock? {
        val state = synchronized(stateLock) { pages[page] } ?: return null
        val analysis = state.analysis
        val located = tapTarget(state, (x * analysis.width).toInt(), (y * analysis.height).toInt())
        if (located !is TapTarget.Located) return null
        return block("", isSoundEffect = false, language = rulesLanguage, target = located.target)
    }

    /** The ink inside a dragged rectangle as geometry finds it, nothing read. */
    suspend fun locatedBlock(page: Int, rect: ComicUnitRect): MangaReadBlock? {
        val state = synchronized(stateLock) { pages[page] } ?: return null
        val box = rect.clippedToPage() ?: return null
        val target = manualTarget(state, box) ?: return null
        return block("", isSoundEffect = false, language = rulesLanguage, target = target).inside(box)
    }

    /** What is under a tap at a unit point of the page. */
    suspend fun read(page: Int, x: Double, y: Double): MangaReadOutcome {
        val state = synchronized(stateLock) { pages[page] } ?: return MangaReadOutcome.Nothing
        val analysis = state.analysis
        val px = (x * analysis.width).toInt()
        val py = (y * analysis.height).toInt()
        return when (val located = tapTarget(state, px, py)) {
            is TapTarget.Located -> read(located.target, page, state)
            TapTarget.Furniture -> MangaReadOutcome.PageFurniture
            TapTarget.Nothing -> MangaReadOutcome.Nothing
            TapTarget.DarkWindow -> {
                // White lettering on black may not separate into blobs at all:
                // the square around the finger is still worth one reading.
                val half = maxOf(analysis.scaled(MangaTextRules.WINDOW_CROP_HALF), 24)
                val window = withContext(Dispatchers.Default) {
                    MangaTextCrops.window(analysis.image, px, py, half)
                } ?: return MangaReadOutcome.Nothing
                val raw = recognize(window, 1.0, verticalHint = rulesLanguage.supportsVerticalText).orEmpty()
                val readLanguage = languageOf(raw)
                // The block is shown as vertical for CJK, so read as vertical.
                val text = cleaned(raw, readLanguage, vertical = true, shapes = emptyList())
                // The reading itself only in debug builds: a release never logs book text.
                if (BuildConfig.DEBUG) Log.d(LOG_TAG, "page $page dark window: raw «$raw» → «$text»")
                if (!plausible(text, freeText = true, textLanguage = readLanguage)) return MangaReadOutcome.Nothing
                val rect = MangaPixelRect(px - half, py - half, px + half, py + half)
                    .clipped(analysis.width, analysis.height) ?: MangaPixelRect(px, py, px, py)
                val block = MangaReadBlock(
                    text = text,
                    isEnclosed = false,
                    isManual = false,
                    isSoundEffect = MangaTextPolicy.isSoundEffect(text, MangaTextSource.FREE_TEXT, readLanguage),
                    bounds = unitRect(rect, analysis),
                    textBounds = unitRect(rect, analysis),
                    isVertical = readLanguage.supportsVerticalText,
                    language = readLanguage,
                    // 2.9.0: no reading again in Chinese in a dark window; kana in a Chinese book only.
                    languageJudgement = judgementOf(raw)
                )
                remember(state, block)
                MangaReadOutcome.Found(block)
            }
        }
    }

    private fun manualPixelRect(rect: ComicUnitRect, analysis: MangaPageAnalysis) =
        rect.manualPixels(analysis.width, analysis.height)

    private fun MangaReadBlock.inside(box: ComicUnitRect): MangaReadBlock {
        fun fits(r: ComicUnitRect) = box.contains(r.x, r.y) && box.contains(r.x + r.width, r.y + r.height)
        return copy(
            isManual = true, isEnclosed = false, bounds = box,
            textBounds = textBounds.intersected(box) ?: box,
            lines = lines.filter(::fits), furigana = furigana.filter(::fits)
        )
    }

    /** The ink inside a dragged rectangle, located. */
    private suspend fun manualTarget(state: PageState, rect: ComicUnitRect): LocatedTarget? {
        val analysis = state.analysis
        val pixelRect = manualPixelRect(rect, analysis)
        val dark = withContext(Dispatchers.Default) {
            analysis.image.meanValue(pixelRect) < MangaTextRules.DARK_MEAN
        }
        if (!dark) {
            // A box over a coloured caption: stretched locally first (2.2.3).
            val manual = withContext(Dispatchers.Default) {
                MangaTextLocator.manualTarget(
                    analysis,
                    pixelRect,
                    detectsFurigana = rulesLanguage.detectsFurigana,
                    allowsVertical = rulesLanguage.supportsVerticalText
                )
            } ?: return null
            return LocatedTarget(manual.location, manual.analysis, null, manual.offsetX, manual.offsetY)
        }
        val target = invertedAnalysis(state)
        val location = withContext(Dispatchers.Default) {
            MangaTextLocator.manualSelection(
                target,
                pixelRect,
                isInverted = true,
                detectsFurigana = rulesLanguage.detectsFurigana,
                allowsVertical = rulesLanguage.supportsVerticalText
            )
        } ?: return null
        return LocatedTarget(location, target, null)
    }

    /**
     * The ink inside a rectangle the reader dragged. With [judgesLanguage]
     * false (a card's 语言 row picked the source language) the block is read
     * in the book's language and not read again in Chinese (2.9.0).
     */
    suspend fun read(
        page: Int, rect: ComicUnitRect, judgesLanguage: Boolean = true, original: Bitmap? = null
    ): MangaReadOutcome {
        val state = synchronized(stateLock) { pages[page] } ?: return MangaReadOutcome.Nothing
        val box = rect.clippedToPage() ?: return MangaReadOutcome.Nothing
        val target = manualTarget(state, box)
        if (target != null) {
            // Pixel intervals are inclusive. The locator can expand outside the
            // finger rectangle to join neighbouring lines, which we must exclude.
            val ink = offsetRect(target.location.textBounds, target.offsetX, target.offsetY)
            val selected = manualPixelRect(box, state.analysis)
            if (ink.minX >= selected.minX && ink.maxX <= selected.maxX &&
                ink.minY >= selected.minY && ink.maxY <= selected.maxY
            ) {
                val result = read(target, page, state, judgesLanguage)
                if (!currentCoroutineContext().isActive) return MangaReadOutcome.Nothing
                if (result is MangaReadOutcome.Found) return MangaReadOutcome.Found(result.block.inside(box))
            }
        }
        // Manual boxes may contain a single glyph or no automatically located text.
        val gray = withContext(Dispatchers.Default) {
            if (original != null) {
                val p = box.manualPixels(original.width, original.height)
                val tile = Bitmap.createBitmap(original, p.minX, p.minY, p.width, p.height)
                try {
                    grayImage(tile, 1600)
                } finally {
                    if (tile !== original) tile.recycle()
                }
            } else {
                val source = state.analysis.image
                val p = manualPixelRect(box, state.analysis)
                val pixels = ByteArray(p.width * p.height)
                for (row in 0 until p.height) {
                    val i = (p.minY + row) * source.width + p.minX
                    source.pixels.copyInto(pixels, row * p.width, i, i + p.width)
                }
                MangaGrayImage(p.width, p.height, pixels)
            }
        }
        val vertical = rulesLanguage.supportsVerticalText && gray.height > gray.width
        val input = if (rulesLanguage.supportsVerticalText) withContext(Dispatchers.Default) {
            gray.fadedCaption() ?: gray
        } else gray
        val longest = maxOf(input.width, input.height).toDouble()
        val dark = withContext(Dispatchers.Default) {
            input.meanValue(MangaPixelRect(0, 0, input.width - 1, input.height - 1)) < MangaTextRules.DARK_MEAN
        }
        for (attempt in 0..1) {
            if (!currentCoroutineContext().isActive) return MangaReadOutcome.Nothing
            val factor = minOf(2000 / longest, if (attempt == 0) (640 / longest).coerceIn(1.0, 4.0) else 2.5)
            val tile = if (dark == (attempt == 0)) withContext(Dispatchers.Default) { input.inverted() } else input
            val raw = recognize(tile, factor, verticalHint = vertical).orEmpty()
            val resolved = if (judgesLanguage) languageOf(raw) else rulesLanguage
            val text = cleaned(raw, resolved, vertical, emptyList())
            if (text.isBlank()) continue
            return MangaReadOutcome.Found(
                MangaReadBlock(
                    text = text, isManual = true, isEnclosed = false, isSoundEffect = false,
                    bounds = box, textBounds = box, isVertical = vertical, language = resolved,
                    isPartial = !plausible(text, freeText = true, textLanguage = resolved),
                    languageJudgement = if (judgesLanguage) judgementOf(raw) else MangaLanguageJudgement.BOOK
                )
            )
        }
        return MangaReadOutcome.Unreadable(box)
    }

    // MARK: A tap before the page is analysed (2.2.3 §4, as iOS)

    /**
     * A tap on a page not analysed yet: the area around the finger is
     * analysed alone, and a balloon found whole inside it is read at once, in
     * page coordinates, its reading held for the page. Null when that is not
     * conclusive (dark there, no balloon, or one the window cuts): the caller
     * then prepares the page and reads as usual.
     *
     * [onLocated] gets the balloon as geometry found it, nothing read (its
     * text empty), before the recognizer runs, as [locatedBlock] does on an
     * analysed page, so the caller can outline where it is reading (as iOS).
     */
    suspend fun quickRead(
        page: Int,
        bitmap: Bitmap,
        x: Double,
        y: Double,
        onLocated: (suspend (MangaReadBlock) -> Unit)? = null
    ): MangaReadOutcome? {
        if (synchronized(stateLock) { pages.containsKey(page) }) return null
        val started = System.nanoTime()
        val target = withContext(Dispatchers.Default) { quickWindow(bitmap, x, y) }
        Log.d(
            LOG_TAG,
            "page $page quick window ${if (target == null) "inconclusive" else "found a balloon"} in " +
                "${(System.nanoTime() - started) / 1_000_000} ms"
        )
        if (target == null || !currentCoroutineContext().isActive) return null
        if (synchronized(stateLock) { pages.containsKey(page) }) return null
        if (onLocated != null) {
            val located = withContext(Dispatchers.Default) {
                block("", isSoundEffect = false, language = rulesLanguage, target = target)
            }
            onLocated(located)
            if (!currentCoroutineContext().isActive) return null
            if (synchronized(stateLock) { pages.containsKey(page) }) return null
        }
        return read(target, page, null)
    }

    private fun quickWindow(bitmap: Bitmap, ux: Double, uy: Double): LocatedTarget? {
        val gray = analysisGray(bitmap)
        val x = (ux * gray.width).toInt()
        val y = (uy * gray.height).toInt()
        if (x < 0 || y < 0 || x >= gray.width || y >= gray.height) return null
        if (MangaTextLocator.isDark(gray, x, y)) return null
        val halfWidth = maxOf((gray.width * QUICK_WINDOW_HALF_WIDTH).toInt(), 60)
        val halfHeight = maxOf((gray.height * QUICK_WINDOW_HALF_HEIGHT).toInt(), 60)
        val x0 = maxOf(x - halfWidth, 0)
        val y0 = maxOf(y - halfHeight, 0)
        val x1 = minOf(x + halfWidth, gray.width - 1)
        val y1 = minOf(y + halfHeight, gray.height - 1)
        val width = x1 - x0 + 1
        val height = y1 - y0 + 1
        // A window about as large as the page saves nothing.
        if (width.toLong() * height * 2 >= gray.width.toLong() * gray.height) return null
        val pixels = ByteArray(width * height)
        for (row in 0 until height) {
            System.arraycopy(gray.pixels, (y0 + row) * gray.width + x0, pixels, row * width, width)
        }
        val analysis = MangaPageAnalysis(
            MangaGrayImage(width, height, pixels),
            pageWidth = gray.width,
            pageHeight = gray.height
        )
        val outcome = MangaTextLocator.locate(
            analysis,
            x - x0,
            y - y0,
            isInverted = false,
            detectsFurigana = rulesLanguage.detectsFurigana,
            allowsVertical = rulesLanguage.supportsVerticalText
        )
        val location = (outcome as? MangaLocateOutcome.Text)?.location ?: return null
        if (location.source != MangaTextSource.ENCLOSED) return null
        // Whole inside the window, unless the window's edge is the page's.
        val bounds = location.bounds
        val margin = 2
        if (bounds.minX <= margin && x0 > 0) return null
        if (bounds.minY <= margin && y0 > 0) return null
        if (bounds.maxX >= width - 1 - margin && x1 < gray.width - 1) return null
        if (bounds.maxY >= height - 1 - margin && y1 < gray.height - 1) return null
        return LocatedTarget(location, analysis, (x - x0) to (y - y0), offsetX = x0, offsetY = y0)
    }

    // MARK: Selecting words or lines (2.2.3 §7, as iOS)

    /**
     * What a long press at a unit point can select; null when no located text
     * is within a glyph of it (the press then drags a free box).
     */
    suspend fun selectionTarget(page: Int, x: Double, y: Double): MangaSelectionTarget? {
        val state = synchronized(stateLock) { pages[page] } ?: return null
        val analysis = state.analysis
        val located = tapTarget(state, (x * analysis.width).toInt(), (y * analysis.height).toInt())
        if (located !is TapTarget.Located) return null
        val target = located.target
        val tap = target.tap ?: return null
        val (segments, byWord) = withContext(Dispatchers.Default) { selectionPieces(target) }
        val index = MangaTextLocator.segmentIndex(
            segments, tap.first, tap.second, reach = maxOf(target.location.layout.glyphSize, 8.0)
        ) ?: return null
        val furigana = furiganaBySegment(target.analysis, target.location, segments).map { (segment, rect) ->
            ComicSelectionFurigana(segment, unitRect(offsetRect(rect, target.offsetX, target.offsetY), target.analysis))
        }
        return MangaSelectionTarget(
            block = block("", isSoundEffect = false, language = rulesLanguage, target = target),
            segments = segments.map { unitRect(offsetRect(it.rect, target.offsetX, target.offsetY), target.analysis) },
            index = index,
            byWord = byWord,
            furigana = furigana
        )
    }

    /**
     * Each inked reading of [location] with the piece of [segments] it sits
     * beside (2.5.0): the one it runs alongside, nearest across the line.
     * A selection of some columns takes in only their own readings.
     */
    private fun furiganaBySegment(
        analysis: MangaPageAnalysis,
        location: MangaTextLocation,
        segments: List<MangaTextLine>
    ): List<Pair<Int, MangaPixelRect>> {
        if (segments.isEmpty()) return emptyList()
        val vertical = location.layout.isVertical
        return location.layout.furiganaIDs.sorted().mapNotNull { id ->
            val rect = analysis.inkBlobs.getOrNull(id)?.rect ?: return@mapNotNull null
            var best = -1
            var bestGap = Int.MAX_VALUE
            var bestOverlap = Int.MIN_VALUE
            segments.forEachIndexed { index, segment ->
                val line = segment.rect
                val overlap = if (vertical) {
                    minOf(line.maxY, rect.maxY) - maxOf(line.minY, rect.minY)
                } else {
                    minOf(line.maxX, rect.maxX) - maxOf(line.minX, rect.minX)
                }
                val gap = if (vertical) {
                    maxOf(0, maxOf(line.minX - rect.maxX, rect.minX - line.maxX))
                } else {
                    maxOf(0, maxOf(line.minY - rect.maxY, rect.minY - line.maxY))
                }
                val better = when {
                    best < 0 -> true
                    (overlap >= 0) != (bestOverlap >= 0) -> overlap >= 0
                    gap != bestGap -> gap < bestGap
                    else -> overlap > bestOverlap
                }
                if (better) {
                    best = index
                    bestGap = gap
                    bestOverlap = overlap
                }
            }
            if (best < 0) null else best to rect
        }
    }

    private fun selectionPieces(target: LocatedTarget): Pair<List<MangaTextLine>, Boolean> {
        val latin = rulesLanguage == MangaTextLanguage.ENGLISH && !target.location.layout.isVertical
        return MangaTextLocator.selectionSegments(target.analysis, target.location, latin) to latin
    }

    /**
     * Reads the pieces [from]..[to] of the selection a long press found at the
     * unit point ([anchorX], [anchorY]): only those pieces are cropped and read.
     * The result is not kept as one of the page's blocks.
     */
    suspend fun readSelection(page: Int, anchorX: Double, anchorY: Double, from: Int, to: Int): MangaReadOutcome {
        val state = synchronized(stateLock) { pages[page] } ?: return MangaReadOutcome.Nothing
        val pageAnalysis = state.analysis
        val located = tapTarget(state, (anchorX * pageAnalysis.width).toInt(), (anchorY * pageAnalysis.height).toInt())
        if (located !is TapTarget.Located) return MangaReadOutcome.Nothing
        val target = located.target
        val location = target.location
        val analysis = target.analysis
        val segments = withContext(Dispatchers.Default) { selectionPieces(target).first }
        val low = minOf(from, to)
        val high = maxOf(from, to)
        if (low < 0 || high >= segments.size) return MangaReadOutcome.Nothing
        val chosen = segments.subList(low, high + 1)
        val ids = chosen.flatMap { it.glyphIDs }.sorted()
        val union = analysis.bounds(ids) ?: return MangaReadOutcome.Nothing
        val pageRect = offsetRect(union, target.offsetX, target.offsetY)
        val unitBounds = unitRect(pageRect, analysis)
        val key = pageRect to location.isInverted
        var reading = synchronized(stateLock) { state.readings[key] }
        if (reading == null) {
            val layout = location.layout
            val factor = MangaTextCrops.readingFactor(layout.glyphSize)
            // ML Kit reads rows: the chosen columns of vertical text are re-stacked into one.
            val restacks = rulesLanguage.supportsVerticalText && layout.isVertical
            val restacked = location.copy(
                inkIDs = ids,
                layout = layout.copy(
                    lineCenters = chosen.map { (it.rect.minX + it.rect.maxX) / 2.0 },
                    furiganaIDs = emptySet()
                )
            )
            // 2.5.0 §2: the shapes of the chosen cells, for putting back misread marks.
            val (crop, shapes) = withContext(Dispatchers.Default) {
                if (restacks) {
                    val stacked = MangaTextCrops.restackedVertical(analysis, restacked)
                    Pair(
                        stacked ?: MangaTextCrops.glyphsOnly(analysis, ids),
                        MangaTextCrops.verticalCells(analysis, restacked).map { it.shape }
                    )
                } else {
                    Pair(MangaTextCrops.glyphsOnly(analysis, ids), emptyList<MangaCellShape>())
                }
            }
            var found = Reading("", rulesLanguage, completeness = 0.0)
            if (crop != null) {
                val raw = recognize(crop, factor, verticalHint = false).orEmpty()
                val readLanguage = languageOf(raw)
                val text = cleaned(raw, readLanguage, vertical = layout.isVertical, shapes = shapes)
                if (BuildConfig.DEBUG) {
                    Log.d(LOG_TAG, "page $page selection ${if (restacks) "restacked" else "glyphs"}: raw «$raw» → «$text»")
                }
                if (plausible(text, freeText = true, textLanguage = readLanguage)) {
                    found = Reading(text, readLanguage, judgement = judgementOf(raw))
                }
            }
            if (!currentCoroutineContext().isActive) return MangaReadOutcome.Nothing
            store(found, key, page, state)
            reading = found
        }
        if (reading.text.isEmpty()) return MangaReadOutcome.Unreadable(unitBounds)
        // 2.5.0: the chosen columns' own readings, which their outline takes in.
        val furigana = withContext(Dispatchers.Default) {
            furiganaBySegment(analysis, location, segments)
                .filter { (segment, _) -> segment in low..high }
                .map { (_, rect) -> unitRect(offsetRect(rect, target.offsetX, target.offsetY), analysis) }
        }
        return MangaReadOutcome.Found(
            MangaReadBlock(
                text = reading.text,
                isEnclosed = false,
                isManual = true,
                isSoundEffect = false,
                bounds = unitBounds,
                textBounds = unitBounds,
                isVertical = location.layout.isVertical,
                language = reading.language,
                lines = chosen.map { unitRect(offsetRect(it.rect, target.offsetX, target.offsetY), analysis) },
                furigana = furigana,
                glyphSize = location.layout.glyphSize / maxOf(analysis.pageWidth, 1),
                languageJudgement = reading.judgement
            )
        )
    }

    /** The reading of the block a selection was made in, when the page has read it: its translation context. */
    fun knownText(page: Int, blockBounds: ComicUnitRect): String? = synchronized(stateLock) {
        pages[page]?.blocks?.firstOrNull { it.bounds.matches(blockBounds) }?.text
    }

    /**
     * Finds the blocks of text of a prepared page by geometry alone (nothing
     * is read: balloons, caption boxes and, 2.6.0, free text on paper, the
     * margin's notes left out) and keeps them for [enclosedBounds]. An edge
     * tap inside one is read; anywhere else at the edge turns the page.
     */
    suspend fun findEnclosedBounds(page: Int) {
        val state = synchronized(stateLock) { pages[page] } ?: return
        pageLocations(state)
    }

    /** The blocks [findEnclosedBounds] found; null until it has run on the page. */
    fun enclosedBounds(page: Int): List<ComicUnitRect>? = synchronized(stateLock) {
        pages[page]?.enclosedBounds
    }

    suspend fun scanEnclosedText(
        page: Int,
        isNotText: (ComicUnitRect) -> Boolean = { false }
    ): List<MangaReadBlock> {
        val state = synchronized(stateLock) { pages[page] } ?: return emptyList()
        synchronized(stateLock) {
            if (state.didScanEnclosed) return state.blocks.filterNot { isNotText(it.bounds) }
        }
        val analysis = state.analysis
        val locations = pageLocations(state)
        for (location in locations) {
            if (!currentCoroutineContext().isActive) {
                return synchronized(stateLock) { state.blocks.filterNot { isNotText(it.bounds) } }
            }
            if (isNotText(unitRect(location.bounds, analysis))) continue
            read(LocatedTarget(location, analysis, null), page, state)
        }
        val completed = currentCoroutineContext().isActive
        return synchronized(stateLock) {
            if (completed) state.didScanEnclosed = true
            state.blocks.filterNot { isNotText(it.bounds) }
        }
    }

    fun knownBlocks(page: Int): List<MangaReadBlock> = synchronized(stateLock) {
        pages[page]?.blocks?.toList().orEmpty()
    }

    // MARK: 整页翻译 (2.5.0)

    /**
     * The fingerprint of a prepared page's picture, which 整页翻译 keeps its
     * translations under; null when the page is not prepared. Lets the
     * reader look for kept translations before the page has been read.
     */
    suspend fun pageFingerprint(page: Int): String? {
        val analysis = synchronized(stateLock) { pages[page]?.analysis } ?: return null
        return withContext(Dispatchers.Default) { ComicPageTranslationPolicy.fingerprint(analysis.image) }
    }

    /**
     * Reads every balloon and caption box of a prepared page for 整页翻译,
     * as iOS does: the white ones, then the black ones found on the inverted
     * page. Blocks read before (a tap, 预扫) come from the cache. What each
     * block needs for erasing its text is taken from the analysis at once,
     * as the analysis may be dropped later. [onProgress] gets how many of
     * how many are done. Null when the page is not prepared or the reading
     * was cancelled before the end.
     *
     * Boxes the reader said are not text ([isNotText]) are left out before
     * anything is read, and are not counted (2.5.0, as iOS). The masks for
     * erasing are taken only for blocks [wantsErase] says will be translated.
     */
    suspend fun scanForPageTranslation(
        page: Int,
        isNotText: (ComicUnitRect) -> Boolean = { false },
        wantsErase: (bounds: ComicUnitRect, block: MangaReadBlock?, isFurniture: Boolean) -> Boolean = { _, _, _ -> true },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): ComicPageScan? {
        val state = synchronized(stateLock) { pages[page] } ?: return null
        val analysis = state.analysis
        val inverted = invertedAnalysis(state)
        val found = withContext(Dispatchers.Default) {
            // 2.6.0: the page's text blocks (balloons and free text on paper).
            val white = pageLocations(state).map { it to analysis }
            // Black caption boxes: white lettering, found as balloons of the
            // inverted page that hold at least two cells about a glyph square.
            val dark = MangaTextLocator.pageDarkBlocks(
                inverted,
                detectsFurigana = rulesLanguage.detectsFurigana,
                allowsVertical = rulesLanguage.supportsVerticalText
            ).map { it.copy(isInverted = true) to inverted }
            (white + dark).filterNot { (location, target) -> isNotText(unitRect(location.bounds, target)) }
        }
        val fingerprint = withContext(Dispatchers.Default) { ComicPageTranslationPolicy.fingerprint(analysis.image) }
        if (!currentCoroutineContext().isActive) return null
        onProgress(0, found.size)
        val blocks = ArrayList<ComicPageScanBlock>(found.size)
        for ((index, entry) in found.withIndex()) {
            if (!currentCoroutineContext().isActive) return null
            val (location, target) = entry
            val outcome = read(LocatedTarget(location, target, null), page, state)
            if (!currentCoroutineContext().isActive) return null
            val bounds = unitRect(location.bounds, target)
            val block = (outcome as? MangaReadOutcome.Found)?.block
            // 2.6.0: a chapter title is left out of the page translation (a tap still reads it).
            val isFurniture = outcome == MangaReadOutcome.PageFurniture ||
                (block != null && MangaTextPolicy.isChapterHeading(block.text))
            val erase = if (wantsErase(bounds, block, isFurniture)) {
                withContext(Dispatchers.Default) { eraseSnapshot(target, location) }
            } else {
                null
            }
            blocks += ComicPageScanBlock(
                bounds = bounds,
                pixelBounds = location.bounds,
                block = block,
                isFurniture = isFurniture,
                isInverted = location.isInverted,
                erase = erase
            )
            onProgress(index + 1, found.size)
        }
        synchronized(stateLock) { state.didScanEnclosed = true }
        return ComicPageScan(
            page = page,
            fingerprint = fingerprint,
            analysisWidth = analysis.width,
            analysisHeight = analysis.height,
            blocks = blocks
        )
    }

    /**
     * What erasing [location]'s text needs, on the analysis grid (2.5.0, as
     * the iOS probe): its strokes, furigana included, and the inside of its
     * balloon, over the balloon and 3 pixels round it; and one em of the
     * source: the glyph size, but never more than 1.1 times the lines' own
     * thickness (a dash or an ellipsis inflates the glyph size of a short
     * block). Null for text with no box round it.
     */
    private fun eraseSnapshot(analysis: MangaPageAnalysis, location: MangaTextLocation): ComicEraseSnapshot? {
        val region = location.region ?: return null
        val margin = 3
        val span = MangaEraseSpan(
            x0 = maxOf(0, region.bounds.minX - margin),
            y0 = maxOf(0, region.bounds.minY - margin),
            x1 = minOf(analysis.width, region.bounds.maxX + 1 + margin),
            y1 = minOf(analysis.height, region.bounds.maxY + 1 + margin)
        )
        if (span.isEmpty) return null
        val ink = MangaPageEraser.labelMask(analysis.inkLabels, analysis.width, span, location.inkIDs.toSet())
        // MangaPixelRect holds both ends; a span stops before its end.
        val regionSpan = MangaEraseSpan(
            region.bounds.minX,
            region.bounds.minY,
            region.bounds.maxX + 1,
            region.bounds.maxY + 1
        )
        val interior = MangaPageEraser.interiorMask(
            whiteLabels = analysis.whiteLabels,
            labelsWidth = analysis.width,
            span = span,
            whiteLabel = region.label,
            enclosed = region.enclosed,
            enclosedSpan = regionSpan
        )
        val vertical = location.layout.isVertical
        val thickness = MangaTextLocator.textLines(analysis, location)
            .map { (if (vertical) it.rect.width else it.rect.height).toDouble() }
            .sorted()
        var em = location.layout.glyphSize
        if (thickness.isNotEmpty()) em = minOf(em, thickness[thickness.size / 2] * 1.1)
        return ComicEraseSnapshot(
            span = span,
            ink = ink,
            interior = interior,
            em = em,
            textBounds = location.textBounds,
            isVertical = vertical
        )
    }

    /** The block with its neighbours in reading order, as translation context. */
    fun context(
        page: Int,
        block: MangaReadBlock,
        rightToLeft: Boolean,
        isNotText: (ComicUnitRect) -> Boolean = { false }
    ): String? {
        val (analysis, snapshot) = synchronized(stateLock) {
            val state = pages[page] ?: return null
            state.analysis to state.blocks.toList()
        }
        val blocks = snapshot.filter { !it.isSoundEffect && !isNotText(it.bounds) }.toMutableList()
        if (blocks.none { it.bounds == block.bounds }) blocks += block
        if (blocks.size <= 1) return null
        val rects = blocks.map { pixelRect(it.bounds, analysis) }
        val order = MangaTextPolicy.readingOrder(rects, rightToLeft)
        val texts: List<String?> = order.map { blocks[it].text }
        val position = order.indexOfFirst { blocks[it].bounds == block.bounds }
        if (position < 0) return null
        return MangaTextPolicy.context(position, texts)
    }

    /**
     * The reader's own text for a block (原文修订): judged in the language its
     * script points to ([typedLanguageOf], 2.9.0), a reader's meaning being
     * what the text says.
     */
    fun correct(page: Int, block: MangaReadBlock, text: String) {
        val typed = typedScript(text)
        val corrected = typed ?: bookLanguageOf(text)
        synchronized(stateLock) {
            val blocks = pages[page]?.blocks ?: return
            val index = blocks.indexOfFirst { it.bounds.matches(block.bounds) }
            if (index >= 0) {
                blocks[index] = blocks[index].copy(
                    text = text,
                    isSoundEffect = false,
                    language = corrected,
                    languageJudgement = if (typed == null) MangaLanguageJudgement.BOOK else MangaLanguageJudgement.SCRIPT
                )
            }
        }
    }

    /**
     * The language a recogniser's transcript is tidied, judged and translated
     * in: the book's when it has a language tag, otherwise what the text
     * itself looks like; except that kana in a Chinese book are Japanese
     * ([kanaInChineseBook], 2.9.0). Chinese in a Japanese or untagged book is
     * not taken from a transcript alone (the model reads 単 as 单, and a face
     * as 台吧): only from a reading again in Chinese that is clearly Chinese
     * ([MangaLanguageRereader]).
     */
    fun languageOf(text: String): MangaTextLanguage = kanaInChineseBook(text) ?: bookLanguageOf(text)

    /**
     * The language a reader's typed text is in (2.9.0): the one its script
     * points to ([typedScript]), else [languageOf].
     */
    fun typedLanguageOf(text: String): MangaTextLanguage = typedScript(text) ?: bookLanguageOf(text)

    /** The book's language, or for an untagged book what the text looks like (as before 2.9.0). */
    private fun bookLanguageOf(text: String): MangaTextLanguage =
        if (bookLanguageTag != null) rulesLanguage else MangaTextLanguage.resolved(bookLanguageTag, text)

    /** How [languageOf] decided (2.9.0). */
    private fun judgementOf(text: String): MangaLanguageJudgement =
        if (kanaInChineseBook(text) == null) MangaLanguageJudgement.BOOK else MangaLanguageJudgement.SCRIPT

    /**
     * Japanese for a transcript of a Chinese book whose kana lead
     * ([MangaTextPolicy.scriptLanguage], 2.9.0); null otherwise. Android has
     * one model for Japanese and Chinese books (the Japanese one reads kanji
     * too), so no second reading is made for it, unlike iOS.
     */
    private fun kanaInChineseBook(text: String): MangaTextLanguage? =
        if (rulesLanguage == MangaTextLanguage.CHINESE &&
            MangaTextPolicy.scriptLanguage(text) == MangaTextLanguage.JAPANESE
        ) MangaTextLanguage.JAPANESE else null

    /**
     * The other CJK language than the book's that text the reader typed
     * points to (2.9.0): Chinese in a Japanese or untagged book (no kana, a
     * simplified-only character), Japanese in a Chinese one; null when it is
     * the book's own or the book is English.
     */
    private fun typedScript(text: String): MangaTextLanguage? {
        if (rulesLanguage == MangaTextLanguage.ENGLISH) return null
        val script = MangaTextPolicy.scriptLanguage(text) ?: return null
        return script.takeIf { it != rulesLanguage }
    }

    fun forget(page: Int, bounds: ComicUnitRect) {
        synchronized(stateLock) {
            pages[page]?.blocks?.removeAll { it.bounds.matches(bounds) }
        }
    }

    fun clearCache() {
        synchronized(stateLock) {
            pages.clear()
        }
    }

    fun close() {
        analysisScope.cancel()
        recognizer.close()
        synchronized(this) { chineseModel?.close() }
    }

    // MARK: One located block

    private data class CropAttempt(
        /** What the crop is, for the log (2.5.0): restacked, balloon, window, glyphs, box, wide box. */
        val name: String,
        val verticalHint: Boolean,
        val preserveColumns: Boolean = false,
        val build: () -> Pair<MangaGrayImage, Double>?
    )

    /** A hand-drawn box can include the curved border, which the English
     * recognizer sometimes treats as rotated lettering. Use the tap locator's
     * image and bounds together: on coloured paper these are crop-relative.
     * Keep the user's full box if it cuts through a word or spans other text. */
    private suspend fun englishPrint(
        target: LocatedTarget, state: PageState?, pageBounds: MangaPixelRect
    ): MangaGrayImage? {
        if (pageBounds.width.toLong() * pageBounds.height > MAX_CAPTION_PIXELS) return null
        val manual = target.location.source == MangaTextSource.MANUAL
        var chosen = target
        if (manual && state != null && !target.location.isInverted) {
            val cx = pageBounds.centerX.toInt()
            val cy = pageBounds.centerY.toInt()
            val hit = (tapTarget(state, cx, cy) as? TapTarget.Located)?.target
            if (hit != null && !hit.location.isInverted) {
                val ink = offsetRect(hit.location.textBounds, hit.offsetX, hit.offsetY)
                val selectedInk = offsetRect(target.location.textBounds, target.offsetX, target.offsetY)
                val tolerance = maxOf(2, (hit.location.layout.glyphSize * 0.5).toInt())
                val near = ink.expanded(tolerance)
                if (ink.contains(cx, cy) && pageBounds.contains(ink.minX, ink.minY) &&
                    pageBounds.contains(ink.maxX, ink.maxY) && near.contains(selectedInk.minX, selectedInk.minY) &&
                    near.contains(selectedInk.maxX, selectedInk.maxY)
                ) chosen = hit
            }
        }
        val rect = if (manual && chosen === target) target.location.bounds else chosen.location.textBounds
        return withContext(Dispatchers.Default) { MangaTextCrops.box(chosen.analysis.image, rect, 16) }
    }

    /** [state] is null for a page not analysed yet (a [quickRead]); what is read is then held for it. */
    private suspend fun read(
        target: LocatedTarget,
        page: Int,
        state: PageState?,
        judgesLanguage: Boolean = true
    ): MangaReadOutcome {
        val location = target.location
        val analysis = target.analysis
        val pageBounds = offsetRect(location.bounds, target.offsetX, target.offsetY)
        val key = pageBounds to location.isInverted
        val unitBounds = unitRect(pageBounds, analysis)
        synchronized(stateLock) { state?.readings?.get(key) ?: earlyReadings[page]?.get(key) }?.let { cached ->
            if (cached.text.isEmpty()) return MangaReadOutcome.Unreadable(unitBounds)
            return outcome(cached, target, page, state, remembers = false)
        }
        val freeText = location.source != MangaTextSource.ENCLOSED
        val lines = withContext(Dispatchers.Default) { MangaTextLocator.textLines(analysis, location) }
        // 2.5.0 §2: the shapes of the character cells, for putting back
        // marks a reading of vertical text gets wrong (： for …, 1 for ー).
        val shapes = if (rulesLanguage.supportsVerticalText && location.layout.isVertical) {
            withContext(Dispatchers.Default) { MangaTextCrops.verticalCells(analysis, location).map { it.shape } }
        } else {
            emptyList<MangaCellShape>()
        }
        // 2.2.3, as iOS: the first plausible reading is taken only when it
        // covers the block's lines; otherwise the other crops are tried and
        // the fullest reading kept, then the lines one by one.
        var best: Reading? = null
        var bestTry = "none"
        var considered = 0
        val started = System.nanoTime()
        // 2.9.0: `forced` is the language a reading again was made in (judged
        // in it), `judged` how that language was decided.
        fun consider(
            raw: String,
            name: String,
            forced: MangaTextLanguage? = null,
            judged: MangaLanguageJudgement? = null
        ): Boolean {
            considered += 1
            val readLanguage = forced ?: languageOf(raw)
            val readJudgement = judged ?: judgementOf(raw)
            val text = cleaned(raw, readLanguage, vertical = location.layout.isVertical, shapes = shapes)
            // 2.5.0: which crop, what the recogniser returned and what was
            // made of it, so a misreading can be traced to its source.
            // Debug builds only: a release never logs book text.
            if (BuildConfig.DEBUG) Log.d(LOG_TAG, "page $page try $considered $name: raw «$raw» → «$text»")
            if (!plausible(text, freeText, readLanguage)) return false
            val expected = MangaTextLocator.expectedCharacters(
                lines, location.layout, latin = readLanguage == MangaTextLanguage.ENGLISH
            )
            val completeness = MangaTextPolicy.completeness(text, expected)
            val current = best
            if (current != null && (current.completeness > completeness + 0.05 ||
                    (abs(current.completeness - completeness) <= 0.05 && current.text.length >= text.length))
            ) {
                return current.completeness >= MangaTextPolicy.PARTIAL_READING
            }
            best = Reading(text, readLanguage, completeness, judgement = readJudgement)
            bestTry = "$considered $name"
            return completeness >= MangaTextPolicy.PARTIAL_READING
        }
        // 2.9.0: a block is read again in Chinese once at most; the short
        // balloon test (a text-lines pass) is made only when it is needed.
        val rereader = MangaLanguageRereader(
            book = rulesLanguage,
            enabled = judgesLanguage,
            isShortBalloon = { MangaTextLocator.isShortBalloon(analysis, location) }
        )
        // A glyph mask can merge rows or lose a short last line of joined
        // lettering. Native resolution avoids turning punctuation into letters.
        val interactiveEnglish = freeText && language == Language.ENGLISH && lines.size >= 2 &&
            (target.tap != null || location.source == MangaTextSource.MANUAL)
        if (interactiveEnglish) {
            val crop = englishPrint(target, state, pageBounds)
            if (crop != null) {
                val cap = 2000.0 / maxOf(crop.width, crop.height)
                val scale = MangaTextCrops.readingFactor(location.layout.glyphSize).coerceIn(1.5, 3.0)
                for (factor in listOf(minOf(1.0, cap), minOf(scale, cap)).distinct()) {
                    if (!currentCoroutineContext().isActive) return MangaReadOutcome.Nothing
                    val raw = recognize(crop, factor, verticalHint = false, uprightOnly = true).orEmpty()
                    if (consider(raw, "continuous print") && raw.lineSequence().count { it.isNotBlank() } >= lines.size) break
                }
            }
        }
        for (attempt in attempts(location, analysis, target.tap, shapes)) {
            if ((best?.completeness ?: 0.0) >= MangaTextPolicy.PARTIAL_READING) break
            if (!currentCoroutineContext().isActive) return MangaReadOutcome.Nothing
            val (crop, factor) = withContext(Dispatchers.Default) { attempt.build() } ?: continue
            val raw = recognize(crop, factor, verticalHint = attempt.verticalHint,
                preserveColumns = attempt.preserveColumns).orEmpty()
            val again = rereader.rereading(raw) {
                recognize(crop, factor, verticalHint = attempt.verticalHint, engine = chineseRecognizer())
            }
            if (again != null &&
                consider(again.text, attempt.name + " as zh", forced = again.language, judged = again.judgement)
            ) {
                break
            }
            if (consider(raw, attempt.name)) break
        }
        // 2.6.0: the page scan (no tap, not a dragged box) reads many blocks;
        // one no crop read is a face or a sheet more often than not. There is
        // no second engine here to fall back to (iOS reads with Vision then).
        val scanning = target.tap == null && location.source != MangaTextSource.MANUAL
        // Several lines and still a word of them: read each line alone and
        // join them in reading order. ML Kit reads rows, so a column of
        // vertical text is re-stacked into one row first. On the page scan
        // only when what was read looks like page text.
        if ((best?.completeness ?: 0.0) < MangaTextPolicy.PARTIAL_READING &&
            (!scanning || best?.let {
                MangaTextPolicy.isPlausiblePageTextForTag(it.text, pageTextTag(it.language))
            } == true) &&
            lines.size in 2..MangaTextRules.MAXIMUM_LINES_READ_ONE_BY_ONE &&
            currentCoroutineContext().isActive
        ) {
            val layout = location.layout
            val factor = MangaTextCrops.readingFactor(layout.glyphSize)
            val restacks = rulesLanguage.supportsVerticalText && layout.isVertical
            val parts = mutableListOf<String>()
            for (line in lines) {
                if (!currentCoroutineContext().isActive) return MangaReadOutcome.Nothing
                val crop = withContext(Dispatchers.Default) {
                    if (restacks) {
                        val center = (line.rect.minX + line.rect.maxX) / 2.0
                        MangaTextCrops.restackedVertical(
                            analysis,
                            location.copy(
                                inkIDs = line.glyphIDs,
                                layout = layout.copy(lineCenters = listOf(center), furiganaIDs = emptySet())
                            )
                        )
                    } else {
                        MangaTextCrops.glyphsOnly(analysis, line.glyphIDs)
                    }
                } ?: continue
                val part = recognize(crop, factor, verticalHint = false).orEmpty().trim()
                if (part.isNotEmpty()) parts += part
            }
            if (parts.isNotEmpty()) consider(parts.joinToString("\n"), "lines")
        }
        if (!currentCoroutineContext().isActive) return MangaReadOutcome.Nothing
        val partialBelow = if (location.source == MangaTextSource.MANUAL) {
            MangaTextPolicy.PARTIAL_READING
        } else {
            MangaTextRules.PARTIAL_TAP_READING
        }
        val reading = best?.let { it.copy(isPartial = it.completeness < partialBelow) }
        store(reading ?: Reading("", rulesLanguage, completeness = 0.0), key, page, state)
        Log.d(
            LOG_TAG,
            "page $page ${location.source.rawValue} block: $considered readings in " +
                "${(System.nanoTime() - started) / 1_000_000} ms, ${lines.size} lines, " +
                "completeness ${reading?.completeness ?: 0.0}, used try $bestTry"
        )
        reading ?: return MangaReadOutcome.Unreadable(unitBounds)
        return outcome(reading, target, page, state, remembers = true)
    }

    private fun outcome(
        reading: Reading,
        target: LocatedTarget,
        page: Int,
        state: PageState?,
        remembers: Boolean
    ): MangaReadOutcome {
        val text = reading.text
        val location = target.location
        val analysis = target.analysis
        val pageTextBounds = offsetRect(location.textBounds, target.offsetX, target.offsetY)
        if (location.source != MangaTextSource.MANUAL &&
            MangaTextPolicy.isPageFurniture(text, pageTextBounds, analysis.pageWidth, analysis.pageHeight)
        ) return MangaReadOutcome.PageFurniture
        // 2.6.0: free text the page's detection found is judged like a balloon's (never a sound effect).
        val isSoundEffect = MangaTextPolicy.isSoundEffect(
            text, if (location.foundOnPage) MangaTextSource.ENCLOSED else location.source, reading.language
        )
        val block = block(
            if (isSoundEffect) MangaTextPolicy.repairedSoundEffect(text) else text,
            isSoundEffect = isSoundEffect,
            language = reading.language,
            target = target
        ).copy(isPartial = reading.isPartial, languageJudgement = reading.judgement)
        synchronized(stateLock) {
            val blocks = state?.blocks ?: earlyBlocks.getOrPut(page) { mutableListOf() }
            if (remembers || blocks.none { it.bounds == block.bounds }) {
                blocks.removeAll { it.bounds == block.bounds }
                blocks += block
            }
        }
        return MangaReadOutcome.Found(block)
    }

    /** A block for a located target, its lines included, in unit coordinates of the page. */
    private fun block(
        text: String,
        isSoundEffect: Boolean,
        language: MangaTextLanguage,
        target: LocatedTarget
    ): MangaReadBlock {
        val location = target.location
        val analysis = target.analysis
        val lines = MangaTextLocator.textLines(analysis, location).map {
            unitRect(offsetRect(it.rect, target.offsetX, target.offsetY), analysis)
        }
        // 2.5.0: the inked readings, which the selection's outline takes in.
        val furigana = location.layout.furiganaIDs.sorted().mapNotNull { id ->
            analysis.inkBlobs.getOrNull(id)?.rect?.let { unitRect(offsetRect(it, target.offsetX, target.offsetY), analysis) }
        }
        return MangaReadBlock(
            text = text,
            isEnclosed = location.source == MangaTextSource.ENCLOSED,
            isManual = location.source == MangaTextSource.MANUAL,
            isSoundEffect = isSoundEffect,
            bounds = unitRect(offsetRect(location.bounds, target.offsetX, target.offsetY), analysis),
            textBounds = unitRect(offsetRect(location.textBounds, target.offsetX, target.offsetY), analysis),
            isVertical = location.layout.isVertical,
            language = language,
            lines = lines,
            furigana = furigana,
            glyphSize = location.layout.glyphSize / maxOf(analysis.pageWidth, 1),
            isShortBalloon = MangaTextLocator.isShortBalloon(analysis, location)
        )
    }

    private fun store(reading: Reading, key: Pair<MangaPixelRect, Boolean>, page: Int, state: PageState?) {
        synchronized(stateLock) {
            if (state != null) {
                state.readings[key] = reading
            } else {
                earlyReadings.getOrPut(page) { mutableMapOf() }[key] = reading
            }
        }
    }

    private fun remember(state: PageState, block: MangaReadBlock) {
        synchronized(stateLock) {
            state.blocks.removeAll { it.bounds == block.bounds }
            state.blocks += block
        }
    }

    /** The crops to try, in order, made lazily: crop and the factor to resize it by. */
    private fun attempts(
        location: MangaTextLocation,
        analysis: MangaPageAnalysis,
        tap: Pair<Int, Int>?,
        shapes: List<MangaCellShape>
    ): List<CropAttempt> {
        val layout = location.layout
        val factor = MangaTextCrops.readingFactor(layout.glyphSize)
        fun prepared(name: String, verticalHint: Boolean, make: () -> MangaGrayImage?): CropAttempt =
            CropAttempt(name, verticalHint) { make()?.let { it to factor } }
        val verticalCjk = rulesLanguage.supportsVerticalText && layout.isVertical
        val crops = mutableListOf<CropAttempt>()
        // A broken kana may have only one stroke in its cell. For a short,
        // isolated column retain all strokes inside its text box, at a discrete
        // scale so faint punctuation survives interpolation.
        val faint = analysis.paperWhite in MangaTextRules.PAPER_WHITE_AUTO_MIN until MangaTextRules.PAPER_WHITE_AUTO_THRESHOLD
        if (verticalCjk && faint && MangaTextLocator.isShortBalloon(analysis, location)) {
            crops += CropAttempt("faded short column", true, preserveColumns = true) {
                MangaTextCrops.box(analysis.image, location.textBounds, 0)?.fadedCaption()?.let {
                    it to minOf(2000.0 / maxOf(it.width, it.height), if (layout.glyphSize < 20) 4.0 else 2.0)
                }
            }
        }
        // Faded strokes can split one glyph or join neighbouring columns in
        // the component map. For interactive reads only, preserve the columns
        // and let the native recognizer see the continuous-tone original first.
        if (verticalCjk && faint && (tap != null || location.source == MangaTextSource.MANUAL)) {
            crops += CropAttempt("faded columns", true, preserveColumns = true) {
                val rect = if (location.source == MangaTextSource.MANUAL) location.bounds else location.textBounds
                if (rect.width.toLong() * rect.height > MAX_CAPTION_PIXELS) null
                else MangaTextCrops.box(analysis.image, rect, 0)?.fadedCaption()?.let {
                    it to minOf(2000.0 / maxOf(it.width, it.height), factor.coerceIn(1.5, 3.5))
                }
            }
        }
        // Re-stack vertical CJK when the native pass is not available or inconclusive.
        if (verticalCjk) crops += CropAttempt("restacked", false) {
            // Preserve the narrow mark after a long vowel when resizing a row.
            val thinTail = shapes.getOrNull(shapes.size - 2) == MangaCellShape.BAR &&
                shapes.lastOrNull() == MangaCellShape.GLYPH
            val scale = if (thinTail && factor > 1.0) kotlin.math.ceil(factor) else factor
            MangaTextCrops.restackedVertical(analysis, location)?.let { it to scale }
        }
        when (location.source) {
            MangaTextSource.ENCLOSED -> {
                crops += prepared("balloon", verticalCjk) { MangaTextCrops.enclosed(analysis, location) }
                if (location.isInverted && tap != null) {
                    val half = maxOf(analysis.scaled(MangaTextRules.WINDOW_CROP_HALF), 24)
                    crops += CropAttempt("window", verticalCjk) {
                        MangaTextCrops.window(analysis.image, tap.first, tap.second, half)?.let { it to 1.0 }
                    }
                }
                // 2.2.3: tried only when the balloon's own crop reads too little.
                val glyphs = location.glyphIDs
                crops += prepared("glyphs", verticalCjk) { MangaTextCrops.glyphsOnly(analysis, glyphs) }
            }
            else -> {
                val glyphs = location.glyphIDs
                val size = maxOf(layout.glyphSize.toInt(), 8)
                val textBounds = location.textBounds
                crops += prepared("glyphs", verticalCjk) { MangaTextCrops.glyphsOnly(analysis, glyphs) }
                crops += prepared("box", verticalCjk) {
                    MangaTextCrops.box(analysis, textBounds, maxOf((layout.glyphSize * 0.8).toInt(), 24))
                }
                if (location.source != MangaTextSource.MANUAL) {
                    crops += prepared("wide box", verticalCjk) {
                        MangaTextCrops.box(analysis, textBounds.expanded(size), 0)
                    }
                }
            }
        }
        return crops
    }

    private suspend fun invertedAnalysis(state: PageState): MangaPageAnalysis {
        synchronized(stateLock) { state.inverted }?.let { return it }
        val computed = withContext(Dispatchers.Default) {
            MangaPageAnalysis(state.analysis.image.inverted())
        }
        return synchronized(stateLock) {
            state.inverted ?: computed.also { state.inverted = it }
        }
    }

    private fun plausible(text: String, freeText: Boolean, textLanguage: MangaTextLanguage) =
        MangaTextPolicy.isPlausible(
            text, freeText, textLanguage
        ) { character -> shiftJIS.newEncoder().canEncode(character) }

    private fun offsetRect(rect: MangaPixelRect, offsetX: Int, offsetY: Int): MangaPixelRect {
        if (offsetX == 0 && offsetY == 0) return rect
        return MangaPixelRect(
            minX = rect.minX + offsetX,
            minY = rect.minY + offsetY,
            maxX = rect.maxX + offsetX,
            maxY = rect.maxY + offsetY
        )
    }

    private fun unitRect(rect: MangaPixelRect, analysis: MangaPageAnalysis) = ComicUnitRect(
        rect.minX.toDouble() / analysis.pageWidth,
        rect.minY.toDouble() / analysis.pageHeight,
        rect.width.toDouble() / analysis.pageWidth,
        rect.height.toDouble() / analysis.pageHeight
    )

    private fun pixelRect(rect: ComicUnitRect, analysis: MangaPageAnalysis): MangaPixelRect {
        val minX = (rect.x * analysis.width).toInt()
        val minY = (rect.y * analysis.height).toInt()
        val width = maxOf((rect.width * analysis.width).toInt(), 1)
        val height = maxOf((rect.height * analysis.height).toInt(), 1)
        return MangaPixelRect(minX, minY, minX + width - 1, minY + height - 1)
    }

    // MARK: Pixels and ML Kit

    private suspend fun recognize(
        gray: MangaGrayImage,
        factor: Double,
        verticalHint: Boolean,
        engine: TextRecognizer = recognizer,
        preserveColumns: Boolean = false,
        uprightOnly: Boolean = false
    ): String? {
        val bitmap = withContext(Dispatchers.Default) { bitmap(gray, factor) }
        return suspendCancellableCoroutine { continuation ->
            val task = try {
                engine.process(InputImage.fromBitmap(bitmap, 0))
            } catch (error: Throwable) {
                bitmap.recycle()
                if (continuation.isActive) continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            task
                .addOnSuccessListener { result ->
                    val lines = orderRecognizedLines(
                        result.textBlocks.flatMap { it.lines }.filterNot { uprightOnly && abs(it.angle) > 135f },
                        verticalHint = verticalHint,
                        preserveColumns = preserveColumns
                    )
                    if (continuation.isActive) continuation.resume(lines)
                }
                .addOnFailureListener {
                    if (continuation.isActive) continuation.resume(null)
                }
                .addOnCompleteListener {
                    // Always recycle after ML Kit has finished touching the bitmap,
                    // even when the coroutine was cancelled mid-recognition.
                    bitmap.recycle()
                }
        }
    }

    private fun orderRecognizedLines(
        lines: List<Text.Line>, verticalHint: Boolean, preserveColumns: Boolean
    ): String {
        if (lines.isEmpty()) return ""
        val boxes = lines.mapNotNull { line -> line.boundingBox?.let { line to it } }
        if (boxes.size != lines.size) {
            return lines.joinToString("\n") { it.text }
        }
        val verticalLines = boxes.count { (_, box) -> box.height() > box.width() * 1.2 }
        if (verticalHint && (preserveColumns || verticalLines * 2 >= boxes.size)) {
            val widths = boxes.map { it.second.width() }.sorted()
            val medianWidth = widths[widths.size / 2].toDouble()
            val columnTolerance = maxOf(medianWidth * 0.65, 12.0)
            val columns = mutableListOf<MutableList<Pair<Text.Line, android.graphics.Rect>>>()
            for (item in boxes.sortedByDescending { it.second.centerX() }) {
                val cx = item.second.centerX().toDouble()
                val match = columns.firstOrNull { col ->
                    val meanX = col.map { it.second.centerX().toDouble() }.average()
                    // Two tall runs covering the same rows are neighbouring
                    // columns, even if their wide bounding rectangles touch.
                    abs(cx - meanX) <= columnTolerance && col.none { (_, other) ->
                        overlapsColumnRun(other.top, other.bottom, item.second.top, item.second.bottom)
                    }
                }
                if (match != null) match += item else columns += mutableListOf(item)
            }
            return columns
                .sortedByDescending { col -> col.map { it.second.centerX().toDouble() }.average() }
                .flatMap { col -> col.sortedBy { it.second.top } }
                .joinToString("\n") { it.first.text }
        }
        val heights = boxes.map { it.second.height() }.sorted()
        val medianHeight = heights[heights.size / 2].toDouble()
        val rowTolerance = maxOf(medianHeight * 0.5, 8.0)
        val rows = mutableListOf<MutableList<Pair<Text.Line, android.graphics.Rect>>>()
        for (item in boxes.sortedBy { it.second.centerY() }) {
            val cy = item.second.centerY().toDouble()
            val match = rows.firstOrNull { row ->
                val meanY = row.map { it.second.centerY().toDouble() }.average()
                abs(cy - meanY) <= rowTolerance
            }
            if (match != null) match += item else rows += mutableListOf(item)
        }
        return rows
            .sortedBy { row -> row.map { it.second.centerY().toDouble() }.average() }
            .flatMap { row -> row.sortedBy { it.second.left } }
            .joinToString("\n") { it.first.text }
    }

    companion object {
        private const val MAXIMUM_ANALYSIS_SIDE = 2_200
        private const val LOG_TAG = "JerreaderComicRead"
        /** The window around the finger of [quickRead], as shares of the page on each side (as iOS). */
        private const val QUICK_WINDOW_HALF_WIDTH = 0.24
        private const val QUICK_WINDOW_HALF_HEIGHT = 0.17
        private const val CACHED_PAGES = 3

        /** Japanese for Japanese books and books of unknown language, as iOS. */
        fun language(bookLanguage: String?): Language {
            val tag = bookLanguage?.lowercase().orEmpty()
            return when {
                tag.startsWith("zh") -> Language.CHINESE
                tag.startsWith("en") -> Language.ENGLISH
                else -> Language.JAPANESE
            }
        }

        fun soundEffectLookupForm(text: String): String = MangaTextPolicy.soundEffectLookupForm(text)

        /**
         * A reading tidied, then its misread marks put back (2.5.0 §2): by the
         * shapes of its character cells when they are known (vertical text),
         * and from the characters around them only where no cell settled
         * them, or for every character when the shapes are not known or the
         * alignment is given up (2.5.0 review, `MangaTextPolicy.repaired`).
         * iOS `MangaPageTextReader.cleaned`.
         */
        fun cleaned(
            raw: String,
            language: MangaTextLanguage,
            vertical: Boolean,
            shapes: List<MangaCellShape>
        ): String {
            val text = MangaTextPolicy.tidy(raw, language)
            val verticalText = vertical && language.supportsVerticalText
            return MangaTextPolicy.repaired(text, shapes, vertical = verticalText, language = language)
        }

        /** The tag [MangaTextPolicy.isPlausiblePageTextForTag] judges a reading by (2.6.0, iOS `pageTextTag`). */
        private fun pageTextTag(language: MangaTextLanguage): String = language.pageTextTag

        /**
         * The size a page of [width]×[height] is analysed at (2.6.0,
         * [MangaTextRules.analysisSize]): at most 2200 on the long side, but a
         * very tall page keeps its width.
         */
        fun analysisSize(width: Int, height: Int): Pair<Int, Int> =
            MangaTextRules.analysisSize(width, height, MAXIMUM_ANALYSIS_SIDE)

        /** The page in grey at the size it is analysed at ([analysisSize]). */
        fun analysisGray(bitmap: Bitmap): MangaGrayImage {
            val (width, height) = analysisSize(bitmap.width, bitmap.height)
            return grayImage(bitmap, width, height)
        }

        /** The page in grey, at most [maximumSide] on its long side, on white. */
        fun grayImage(bitmap: Bitmap, maximumSide: Int): MangaGrayImage {
            val longSide = maxOf(bitmap.width, bitmap.height)
            val factor = if (longSide > maximumSide) maximumSide.toDouble() / longSide else 1.0
            val width = maxOf(Math.round(bitmap.width * factor).toInt(), 1)
            val height = maxOf(Math.round(bitmap.height * factor).toInt(), 1)
            return grayImage(bitmap, width, height)
        }

        /** The page in grey, drawn [width]×[height], on white. */
        fun grayImage(bitmap: Bitmap, width: Int, height: Int): MangaGrayImage {
            val scaled = if (width != bitmap.width || height != bitmap.height) {
                Bitmap.createScaledBitmap(bitmap, width, height, true)
            } else bitmap
            val argb = IntArray(width * height)
            scaled.getPixels(argb, 0, width, 0, 0, width, height)
            if (scaled !== bitmap) scaled.recycle()
            val pixels = ByteArray(width * height)
            for (index in argb.indices) {
                val color = argb[index]
                val alpha = Color.alpha(color) / 255.0
                // Transparent areas count as white paper, as on iOS.
                val luma = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
                val value = luma * alpha + 255 * (1 - alpha)
                pixels[index] = value.toInt().coerceIn(0, 255).toByte()
            }
            return MangaGrayImage(width, height, pixels)
        }

        /** A grey crop as a bitmap, resized by [factor]. */
        fun bitmap(gray: MangaGrayImage, factor: Double): Bitmap {
            val argb = IntArray(gray.width * gray.height)
            for (index in argb.indices) {
                val value = gray.pixels[index].toInt() and 0xFF
                argb[index] = Color.rgb(value, value, value)
            }
            val bitmap = Bitmap.createBitmap(argb, gray.width, gray.height, Bitmap.Config.ARGB_8888)
            if (kotlin.math.abs(factor - 1) <= 0.01) return bitmap
            val width = maxOf(Math.round(gray.width * factor).toInt(), 1)
            val height = maxOf(Math.round(gray.height * factor).toInt(), 1)
            val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
            if (scaled !== bitmap) bitmap.recycle()
            return scaled
        }
    }
}

private fun ComicUnitRect.intersected(other: ComicUnitRect): ComicUnitRect? {
    val left = maxOf(x, other.x)
    val top = maxOf(y, other.y)
    val right = minOf(x + width, other.x + other.width)
    val bottom = minOf(y + height, other.y + other.height)
    if (!(right > left && bottom > top)) return null
    if (left == x && top == y && right == x + width && bottom == y + height) return this
    return ComicUnitRect(left, top, right - left, bottom - top)
}

internal fun ComicUnitRect.clippedToPage(): ComicUnitRect? {
    if (!x.isFinite() || !y.isFinite() || !width.isFinite() || !height.isFinite()) return null
    return intersected(ComicUnitRect(0.0, 0.0, 1.0, 1.0))
}

/** Only for a clipped, nonempty box. Include the last covered pixel exactly once. */
internal fun ComicUnitRect.manualPixels(w: Int, h: Int): MangaPixelRect {
    val left = (x * w).toInt().coerceIn(0, w - 1)
    val top = (y * h).toInt().coerceIn(0, h - 1)
    return MangaPixelRect(
        left, top,
        (kotlin.math.ceil((x + width) * w).toInt() - 1).coerceIn(left, w - 1),
        (kotlin.math.ceil((y + height) * h).toInt() - 1).coerceIn(top, h - 1)
    )
}

private const val MAX_CAPTION_PIXELS = 600_000L

/** Restore faint print inside the supplied rectangle. White padding adds no page pixels. */
internal fun MangaGrayImage.fadedCaption(): MangaGrayImage? {
    if (pixels.size !in 64..MAX_CAPTION_PIXELS.toInt()) return null
    val levels = IntArray(256)
    for (pixel in pixels) levels[pixel.toInt() and 255]++
    fun percentile(percent: Int): Int {
        val count = (pixels.size * percent + 99) / 100
        var sum = 0
        for (i in levels.indices) {
            sum += levels[i]
            if (sum >= count) return i
        }
        return 255
    }
    val paper = percentile(75)
    val ink = percentile(2)
    if (paper !in MangaTextRules.PAPER_WHITE_AUTO_MIN until MangaTextRules.PAPER_WHITE_AUTO_THRESHOLD ||
        paper - ink !in 24..132
    ) return null
    // Keep antialiased edges while suppressing compression noise in the paper.
    val span = paper - 6 - ink
    val lut = ByteArray(256) { ((it - ink) * 255 / span).coerceIn(0, 255).toByte() }
    val margin = (minOf(width, height) / 4).coerceIn(6, 28)
    val out = MangaGrayImage(width + 2 * margin, height + 2 * margin, 255)
    for (y in 0 until height) {
        val start = (y + margin) * out.width + margin
        for (x in 0 until width) out.pixels[start + x] = lut[this[y * width + x]]
    }
    return out
}

internal fun overlapsColumnRun(top: Int, bottom: Int, otherTop: Int, otherBottom: Int): Boolean {
    val overlap = minOf(bottom, otherBottom) - maxOf(top, otherTop)
    return overlap > 0 && overlap * 3 >= minOf(bottom - top, otherBottom - otherTop)
}
