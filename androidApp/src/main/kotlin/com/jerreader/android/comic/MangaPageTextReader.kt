package com.jerreader.android.comic

import android.graphics.Bitmap
import android.graphics.Color
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaLocateOutcome
import com.jerreader.shared.manga.MangaPageAnalysis
import com.jerreader.shared.manga.MangaPixelRect
import com.jerreader.shared.manga.MangaTextCrops
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextLocation
import com.jerreader.shared.manga.MangaTextLocator
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.manga.MangaTextRules
import com.jerreader.shared.manga.MangaTextSource
import java.nio.charset.Charset
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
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
    val language: MangaTextLanguage
)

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
    private data class Reading(val text: String, val language: MangaTextLanguage)

    private class PageState(val analysis: MangaPageAnalysis) {
        var inverted: MangaPageAnalysis? = null
        val readings = mutableMapOf<Pair<MangaPixelRect, Boolean>, Reading>()
        val blocks = mutableListOf<MangaReadBlock>()
        var didScanEnclosed = false
        /** The page's balloons and caption boxes by geometry alone, once found. */
        var enclosedBounds: List<ComicUnitRect>? = null
    }

    private val bookLanguageTag: String? = bookLanguage?.trim()?.takeIf(String::isNotEmpty)
    private val language: Language = MangaPageTextReader.language(bookLanguageTag)

    private val rulesLanguage: MangaTextLanguage = when (language) {
        Language.JAPANESE -> MangaTextLanguage.JAPANESE
        Language.CHINESE -> MangaTextLanguage.CHINESE
        Language.ENGLISH -> MangaTextLanguage.ENGLISH
    }
    // Japanese reads kanji too, so Chinese comics use it as well.
    private val recognizer: TextRecognizer = if (language == Language.ENGLISH) {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    } else {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val shiftJIS = Charset.forName("Shift_JIS")
    private val pages = mutableMapOf<Int, PageState>()
    private val recency = mutableListOf<Int>()
    private val stateLock = Any()

    suspend fun prepare(page: Int, bitmap: Bitmap) {
        val alreadyPrepared = synchronized(stateLock) {
            if (pages.containsKey(page)) {
                touch(page)
                true
            } else {
                false
            }
        }
        if (alreadyPrepared) return
        val gray = withContext(Dispatchers.Default) { grayImage(bitmap, MAXIMUM_ANALYSIS_SIDE) }
        val analysis = withContext(Dispatchers.Default) { MangaPageAnalysis(gray) }
        synchronized(stateLock) {
            if (!pages.containsKey(page)) pages[page] = PageState(analysis)
            touch(page)
            while (recency.size > CACHED_PAGES) pages.remove(recency.removeAt(0))
        }
    }

    private fun touch(page: Int) {
        recency.remove(page)
        recency.add(page)
    }

    /** What is under a tap at a unit point of the page. */
    suspend fun read(page: Int, x: Double, y: Double): MangaReadOutcome {
        val state = synchronized(stateLock) { pages[page] } ?: return MangaReadOutcome.Nothing
        val analysis = state.analysis
        val px = (x * analysis.width).toInt()
        val py = (y * analysis.height).toInt()
        val dark = withContext(Dispatchers.Default) { MangaTextLocator.isDark(analysis.image, px, py) }
        val target = if (dark) invertedAnalysis(state) else analysis
        val outcome = withContext(Dispatchers.Default) {
            MangaTextLocator.locate(
                target,
                px,
                py,
                isInverted = dark,
                detectsFurigana = rulesLanguage.detectsFurigana,
                allowsVertical = rulesLanguage.supportsVerticalText
            )
        }
        return when (outcome) {
            is MangaLocateOutcome.Text -> read(outcome.location, target, page, state, px to py)
            is MangaLocateOutcome.NothingFound -> {
                // White lettering on black may not separate into blobs at all:
                // the square around the finger is still worth one reading.
                if (!dark) return MangaReadOutcome.Nothing
                val half = maxOf(analysis.scaled(MangaTextRules.WINDOW_CROP_HALF), 24)
                val window = withContext(Dispatchers.Default) {
                    MangaTextCrops.window(analysis.image, px, py, half)
                } ?: return MangaReadOutcome.Nothing
                val raw = recognize(window, 1.0, verticalHint = rulesLanguage.supportsVerticalText).orEmpty()
                val readLanguage = languageOf(raw)
                val text = MangaTextPolicy.tidy(raw, readLanguage)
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
                    language = readLanguage
                )
                remember(state, block)
                MangaReadOutcome.Found(block)
            }
        }
    }

    /** The ink inside a rectangle the reader dragged. */
    suspend fun read(page: Int, rect: ComicUnitRect): MangaReadOutcome {
        val state = synchronized(stateLock) { pages[page] } ?: return MangaReadOutcome.Nothing
        val analysis = state.analysis
        val pixelRect = MangaPixelRect(
            (rect.x * analysis.width).toInt(),
            (rect.y * analysis.height).toInt(),
            ((rect.x + rect.width) * analysis.width).toInt(),
            ((rect.y + rect.height) * analysis.height).toInt()
        )
        val dark = withContext(Dispatchers.Default) {
            analysis.image.meanValue(pixelRect) < MangaTextRules.DARK_MEAN
        }
        val target = if (dark) invertedAnalysis(state) else analysis
        val location = withContext(Dispatchers.Default) {
            MangaTextLocator.manualSelection(
                target,
                pixelRect,
                isInverted = dark,
                detectsFurigana = rulesLanguage.detectsFurigana,
                allowsVertical = rulesLanguage.supportsVerticalText
            )
        } ?: return MangaReadOutcome.Unreadable(unitRect(pixelRect, analysis))
        return read(location, target, page, state, null)
    }

    /** Reads every balloon and caption box; stops between boxes when cancelled. */
    /**
     * Finds the balloons and caption boxes of a prepared page by geometry
     * alone (nothing is read) and keeps them for [enclosedBounds]. An edge
     * tap inside one is read; anywhere else at the edge turns the page.
     */
    suspend fun findEnclosedBounds(page: Int) {
        val state = synchronized(stateLock) { pages[page] } ?: return
        if (synchronized(stateLock) { state.enclosedBounds } != null) return
        val analysis = state.analysis
        val bounds = withContext(Dispatchers.Default) {
            MangaTextLocator.enclosedRegions(
                analysis,
                detectsFurigana = rulesLanguage.detectsFurigana,
                allowsVertical = rulesLanguage.supportsVerticalText
            ).map { unitRect(it.bounds, analysis) }
        }
        synchronized(stateLock) { state.enclosedBounds = bounds }
    }

    /** The balloons [findEnclosedBounds] found; null until it has run on the page. */
    fun enclosedBounds(page: Int): List<ComicUnitRect>? = synchronized(stateLock) {
        pages[page]?.enclosedBounds
    }

    suspend fun scanEnclosedText(page: Int): List<MangaReadBlock> {
        val state = synchronized(stateLock) { pages[page] } ?: return emptyList()
        synchronized(stateLock) {
            if (state.didScanEnclosed) return state.blocks.toList()
        }
        val analysis = state.analysis
        val locations = withContext(Dispatchers.Default) {
            MangaTextLocator.enclosedRegions(
                analysis,
                detectsFurigana = rulesLanguage.detectsFurigana,
                allowsVertical = rulesLanguage.supportsVerticalText
            )
        }
        for (location in locations) {
            if (!currentCoroutineContext().isActive) return synchronized(stateLock) { state.blocks.toList() }
            read(location, analysis, page, state, null)
        }
        val completed = currentCoroutineContext().isActive
        return synchronized(stateLock) {
            if (completed) state.didScanEnclosed = true
            state.blocks.toList()
        }
    }

    fun knownBlocks(page: Int): List<MangaReadBlock> = synchronized(stateLock) {
        pages[page]?.blocks?.toList().orEmpty()
    }

    /** The block with its neighbours in reading order, as translation context. */
    fun context(page: Int, block: MangaReadBlock, rightToLeft: Boolean): String? {
        val (analysis, snapshot) = synchronized(stateLock) {
            val state = pages[page] ?: return null
            state.analysis to state.blocks.toList()
        }
        val blocks = snapshot.filter { !it.isSoundEffect }.toMutableList()
        if (blocks.none { it.bounds == block.bounds }) blocks += block
        if (blocks.size <= 1) return null
        val rects = blocks.map { pixelRect(it.bounds, analysis) }
        val order = MangaTextPolicy.readingOrder(rects, rightToLeft)
        val texts: List<String?> = order.map { blocks[it].text }
        val position = order.indexOfFirst { blocks[it].bounds == block.bounds }
        if (position < 0) return null
        return MangaTextPolicy.context(position, texts)
    }

    fun correct(page: Int, block: MangaReadBlock, text: String) {
        val corrected = languageOf(text)
        synchronized(stateLock) {
            val blocks = pages[page]?.blocks ?: return
            val index = blocks.indexOfFirst { it.bounds.matches(block.bounds) }
            if (index >= 0) blocks[index] = blocks[index].copy(text = text, isSoundEffect = false, language = corrected)
        }
    }

    /**
     * The language a reading is tidied, judged and translated in: the book's
     * when it has a language tag, otherwise what the text itself looks like.
     */
    fun languageOf(text: String): MangaTextLanguage =
        if (bookLanguageTag != null) rulesLanguage else MangaTextLanguage.resolved(bookLanguageTag, text)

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
        recognizer.close()
    }

    // MARK: One located block

    private data class CropAttempt(
        val verticalHint: Boolean,
        val build: () -> Pair<MangaGrayImage, Double>?
    )

    private suspend fun read(
        location: MangaTextLocation,
        analysis: MangaPageAnalysis,
        page: Int,
        state: PageState,
        tap: Pair<Int, Int>?
    ): MangaReadOutcome {
        val key = location.bounds to location.isInverted
        val unitBounds = unitRect(location.bounds, analysis)
        synchronized(stateLock) { state.readings[key] }?.let { cached ->
            if (cached.text.isEmpty()) return MangaReadOutcome.Unreadable(unitBounds)
            return outcome(cached, location, analysis, state, remembers = false)
        }
        val freeText = location.source != MangaTextSource.ENCLOSED
        var found: Reading? = null
        for (attempt in attempts(location, analysis, tap)) {
            if (!currentCoroutineContext().isActive) return MangaReadOutcome.Nothing
            val (crop, factor) = withContext(Dispatchers.Default) { attempt.build() } ?: continue
            val raw = recognize(crop, factor, verticalHint = attempt.verticalHint).orEmpty()
            val readLanguage = languageOf(raw)
            val text = MangaTextPolicy.tidy(raw, readLanguage)
            if (plausible(text, freeText, readLanguage)) {
                found = Reading(text, readLanguage)
                break
            }
        }
        if (!currentCoroutineContext().isActive) return MangaReadOutcome.Nothing
        synchronized(stateLock) { state.readings[key] = found ?: Reading("", rulesLanguage) }
        val reading = found ?: return MangaReadOutcome.Unreadable(unitBounds)
        return outcome(reading, location, analysis, state, remembers = true)
    }

    private fun outcome(
        reading: Reading,
        location: MangaTextLocation,
        analysis: MangaPageAnalysis,
        state: PageState,
        remembers: Boolean
    ): MangaReadOutcome {
        val text = reading.text
        if (location.source != MangaTextSource.MANUAL &&
            MangaTextPolicy.isPageFurniture(text, location.textBounds, analysis.width, analysis.height)
        ) return MangaReadOutcome.PageFurniture
        val isSoundEffect = MangaTextPolicy.isSoundEffect(text, location.source, reading.language)
        val block = MangaReadBlock(
            text = if (isSoundEffect) MangaTextPolicy.repairedSoundEffect(text) else text,
            isEnclosed = location.source == MangaTextSource.ENCLOSED,
            isManual = location.source == MangaTextSource.MANUAL,
            isSoundEffect = isSoundEffect,
            bounds = unitRect(location.bounds, analysis),
            textBounds = unitRect(location.textBounds, analysis),
            isVertical = location.layout.isVertical,
            language = reading.language
        )
        synchronized(stateLock) {
            if (remembers || state.blocks.none { it.bounds == block.bounds }) {
                state.blocks.removeAll { it.bounds == block.bounds }
                state.blocks += block
            }
        }
        return MangaReadOutcome.Found(block)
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
        tap: Pair<Int, Int>?
    ): List<CropAttempt> {
        val layout = location.layout
        val factor = MangaTextCrops.readingFactor(layout.glyphSize)
        fun prepared(verticalHint: Boolean, make: () -> MangaGrayImage?): CropAttempt =
            CropAttempt(verticalHint) { make()?.let { it to factor } }
        val verticalCjk = rulesLanguage.supportsVerticalText && layout.isVertical
        val crops = mutableListOf<CropAttempt>()
        // Re-stacked horizontal strip is tried first for vertical CJK; native
        // enclosed vertical crop follows with right-to-left column sorting.
        if (verticalCjk) crops += prepared(false) { MangaTextCrops.restackedVertical(analysis, location) }
        when (location.source) {
            MangaTextSource.ENCLOSED -> {
                crops += prepared(verticalCjk) { MangaTextCrops.enclosed(analysis, location) }
                if (location.isInverted && tap != null) {
                    val half = maxOf(analysis.scaled(MangaTextRules.WINDOW_CROP_HALF), 24)
                    crops += CropAttempt(verticalCjk) {
                        MangaTextCrops.window(analysis.image, tap.first, tap.second, half)?.let { it to 1.0 }
                    }
                }
            }
            else -> {
                val glyphs = location.glyphIDs
                val size = maxOf(layout.glyphSize.toInt(), 8)
                val textBounds = location.textBounds
                crops += prepared(verticalCjk) { MangaTextCrops.glyphsOnly(analysis, glyphs) }
                crops += prepared(verticalCjk) {
                    MangaTextCrops.box(analysis.image, textBounds, maxOf((layout.glyphSize * 0.8).toInt(), 24))
                }
                crops += prepared(verticalCjk) { MangaTextCrops.box(analysis.image, textBounds.expanded(size), 0) }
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

    private fun unitRect(rect: MangaPixelRect, analysis: MangaPageAnalysis) = ComicUnitRect(
        rect.minX.toDouble() / analysis.width,
        rect.minY.toDouble() / analysis.height,
        rect.width.toDouble() / analysis.width,
        rect.height.toDouble() / analysis.height
    )

    private fun pixelRect(rect: ComicUnitRect, analysis: MangaPageAnalysis): MangaPixelRect {
        val minX = (rect.x * analysis.width).toInt()
        val minY = (rect.y * analysis.height).toInt()
        val width = maxOf((rect.width * analysis.width).toInt(), 1)
        val height = maxOf((rect.height * analysis.height).toInt(), 1)
        return MangaPixelRect(minX, minY, minX + width - 1, minY + height - 1)
    }

    // MARK: Pixels and ML Kit

    private suspend fun recognize(gray: MangaGrayImage, factor: Double, verticalHint: Boolean): String? {
        val bitmap = withContext(Dispatchers.Default) { bitmap(gray, factor) }
        return suspendCancellableCoroutine { continuation ->
            val task = try {
                recognizer.process(InputImage.fromBitmap(bitmap, 0))
            } catch (error: Throwable) {
                bitmap.recycle()
                if (continuation.isActive) continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            task
                .addOnSuccessListener { result ->
                    val lines = orderRecognizedLines(
                        result.textBlocks.flatMap { it.lines },
                        verticalHint = verticalHint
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

    private fun orderRecognizedLines(lines: List<Text.Line>, verticalHint: Boolean): String {
        if (lines.isEmpty()) return ""
        val boxes = lines.mapNotNull { line -> line.boundingBox?.let { line to it } }
        if (boxes.size != lines.size) {
            return lines.joinToString("\n") { it.text }
        }
        val verticalLines = boxes.count { (_, box) -> box.height() > box.width() * 1.2 }
        if (verticalHint && verticalLines * 2 >= boxes.size) {
            val widths = boxes.map { it.second.width() }.sorted()
            val medianWidth = widths[widths.size / 2].toDouble()
            val columnTolerance = maxOf(medianWidth * 0.65, 12.0)
            val columns = mutableListOf<MutableList<Pair<Text.Line, android.graphics.Rect>>>()
            for (item in boxes.sortedByDescending { it.second.centerX() }) {
                val cx = item.second.centerX().toDouble()
                val match = columns.firstOrNull { col ->
                    val meanX = col.map { it.second.centerX().toDouble() }.average()
                    abs(cx - meanX) <= columnTolerance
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

        /** The page in grey, at most [maximumSide] on its long side, on white. */
        fun grayImage(bitmap: Bitmap, maximumSide: Int): MangaGrayImage {
            val longSide = maxOf(bitmap.width, bitmap.height)
            val factor = if (longSide > maximumSide) maximumSide.toDouble() / longSide else 1.0
            val width = maxOf(Math.round(bitmap.width * factor).toInt(), 1)
            val height = maxOf(Math.round(bitmap.height * factor).toInt(), 1)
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
