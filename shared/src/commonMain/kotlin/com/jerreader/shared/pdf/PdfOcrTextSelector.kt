package com.jerreader.shared.pdf

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.manga.MangaUnicode
import com.jerreader.shared.translation.ReaderSentenceSegmenter
import com.jerreader.shared.translation.ReaderTranslationContext
import com.jerreader.shared.translation.textCharacterCount
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * One recognized text line of a scanned PDF page (2.7.0 SPEC 3.1): its text
 * and its box in unit page coordinates (0..1 of the whole page), origin top
 * left, as the fixture `shared/parity/pdf_ocr_selection.json` states them.
 */
data class PdfOcrLine(
    val text: String,
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double
)

/** A box in unit page coordinates, origin top left. */
data class PdfOcrBox(
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double
)

/**
 * What a tap selected: the [text] (a sentence or a paragraph), the longer
 * [contextText] around it when there is one, the [lineIndices] of the input
 * lines it takes in reading order, and one [boxes] entry per such line (the
 * part of the line the selection covers, for the highlight).
 */
data class PdfOcrSelection(
    val text: String,
    val contextText: String?,
    val lineIndices: List<Int>,
    val boxes: List<PdfOcrBox>
)

/**
 * Where a word tap landed on a recognized page (2.10.0 R1-窗口-5): the OCR line under the tap and the
 * character in it ([offset], UTF-16 into [lineText]); the caller cuts the word with the tap segmentation and
 * asks [boxOf] for the box of the characters it chose. [context] is the sentence the line belongs to.
 */
class PdfOcrWordProbe(
    val lineText: String,
    val offset: Int,
    val vertical: Boolean,
    val context: String?,
    /** The language the line was read in: the one given, else detected from the line. */
    val language: LanguageCode?,
    private val boxes: (Int, Int) -> PdfOcrBox
) {
    /** The part of the line covered by `[start, end)` of [lineText], in unit page coordinates, origin top left. */
    fun boxOf(start: Int, end: Int): PdfOcrBox = boxes(start, end)
}

/**
 * Kotlin port of iOS `PDFOCRTextSelector` (`PDFTextSelection.swift`): a tap
 * on a recognized scanned page picks the nearest line, drops ruby, finds the
 * lines that read together with it (vertical flow right to left, horizontal
 * top to bottom, optional two-column paper mode), cuts them into paragraphs
 * and answers the sentence (or paragraph) under the tap. The rules are held
 * in step with iOS by `shared/parity/pdf_ocr_selection.json`.
 *
 * Internally this works in Vision's coordinates, origin at the lower left, as
 * the Swift code does (every comparison in it is written for that frame), so
 * the top-left input is flipped the way the iOS parity test flips it:
 * `y' = 1 - y - height` for a box, `1 - y` for the tap.
 */
object PdfOcrTextSelector {
    fun sentence(
        tapX: Double,
        tapY: Double,
        lines: List<PdfOcrLine>,
        language: LanguageCode?,
        paperMode: Boolean = false
    ): PdfOcrSelection? {
        val point = Point(tapX, 1 - tapY)
        val recognized = recognizedLines(lines)
        val usable = withoutRuby(recognized)
        if (usable.isEmpty()) return null
        val target = nearestLine(point, usable) ?: return null

        val resolved = language ?: detectLanguage(target.text)
        val vertical = isVerticalFlow(target, usable)
        val ordered = flowLines(target, usable, vertical, paperMode)
        val targetIndex = ordered.indexOfFirst { it.id == target.id }
        if (targetIndex < 0) return null

        val window = paragraphWindow(targetIndex, ordered, vertical)
        val separator = if (resolved == LanguageCode.JAPANESE || resolved == LanguageCode.CHINESE_SIMPLIFIED) "" else " "

        val combinedBuilder = StringBuilder()
        val ranges = ArrayList<Pair<IndexedLine, IntRange>>(window.size)
        for (line in window) {
            if (combinedBuilder.isNotEmpty()) combinedBuilder.append(separator)
            val start = combinedBuilder.length
            combinedBuilder.append(line.text)
            // The character range of the line in the joined text: start..end-1.
            ranges.add(line to (start until combinedBuilder.length))
        }
        val targetRange = ranges.firstOrNull { it.first.id == target.id }?.second ?: return null
        // 2.5.0 SPEC 2: misread marks of Japanese OCR put back from the
        // characters around them; one character for one, so the ranges hold.
        val combined = repairedOcrText(combinedBuilder.toString(), resolved, vertical)

        val targetLength = targetRange.last - targetRange.first + 1
        val relativePosition = if (vertical) {
            (target.box.maxY - point.y) / max(target.box.height, 0.0001)
        } else {
            (point.x - target.box.minX) / max(target.box.width, 0.0001)
        }
        val clampedPosition = min(max(relativePosition, 0.0), 0.999)
        val localOffset = min(floor(targetLength * clampedPosition).toInt(), max(targetLength - 1, 0))
        val probeOffset = targetRange.first + localOffset

        val segment = segment(combined, probeOffset, resolved)
        if (segment == null) {
            val targetText = repairedOcrText(target.text, resolved, vertical)
            return PdfOcrSelection(
                text = targetText,
                contextText = combined.takeIf { it != targetText },
                lineIndices = listOf(target.id),
                boxes = listOf(target.box.toTopLeft())
            )
        }

        val clippedIds = ArrayList<Int>()
        val clippedBoxes = ArrayList<PdfOcrBox>()
        for ((line, range) in ranges) {
            val box = clippedBoundingBox(
                lineBox = line.box,
                lineStart = range.first,
                lineEnd = range.last + 1,
                selectedStart = segment.start,
                selectedEnd = segment.end,
                vertical = vertical
            ) ?: continue
            clippedIds.add(line.id)
            clippedBoxes.add(box.toTopLeft())
        }
        return PdfOcrSelection(
            text = segment.text,
            contextText = segment.contextText?.takeIf { it != segment.text },
            lineIndices = if (clippedIds.isEmpty()) listOf(target.id) else clippedIds,
            boxes = if (clippedBoxes.isEmpty()) listOf(target.box.toTopLeft()) else clippedBoxes
        )
    }

    /**
     * The line and character under a word tap (2.10.0 R1-窗口-5): the nearest line as for [sentence], but only
     * when the tap is in or just beside its box, and the character found the same way [sentence] finds its
     * probe offset. Null when no line is that near.
     */
    fun word(
        tapX: Double,
        tapY: Double,
        lines: List<PdfOcrLine>,
        language: LanguageCode?,
        paperMode: Boolean = false
    ): PdfOcrWordProbe? {
        val point = Point(tapX, 1 - tapY)
        val usable = withoutRuby(recognizedLines(lines))
        if (usable.isEmpty()) return null
        val target = nearestLine(point, usable) ?: return null
        if (!target.box.grown(0.018, 0.014).contains(point)) return null
        val resolved = language ?: detectLanguage(target.text)
        val vertical = isVerticalFlow(target, usable)
        val text = repairedOcrText(target.text, resolved, vertical)
        if (text.isEmpty()) return null
        val relativePosition = if (vertical) {
            (target.box.maxY - point.y) / max(target.box.height, 0.0001)
        } else {
            (point.x - target.box.minX) / max(target.box.width, 0.0001)
        }
        val clamped = min(max(relativePosition, 0.0), 0.999)
        val offset = min(floor(text.length * clamped).toInt(), max(text.length - 1, 0))
        val context = sentence(tapX, tapY, lines, language, paperMode)?.text
        return PdfOcrWordProbe(text, offset, vertical, context, resolved) { start, end ->
            val clipped = clippedBoundingBox(
                lineBox = target.box,
                lineStart = 0,
                lineEnd = text.length,
                selectedStart = start,
                selectedEnd = end,
                vertical = vertical
            ) ?: target.box
            clipped.toTopLeft()
        }
    }

    fun paragraph(
        tapX: Double,
        tapY: Double,
        lines: List<PdfOcrLine>,
        language: LanguageCode?,
        paperMode: Boolean = false
    ): PdfOcrSelection? {
        val point = Point(tapX, 1 - tapY)
        val recognized = recognizedLines(lines)
        val usable = withoutRuby(recognized)
        if (usable.isEmpty()) return null
        val target = nearestLine(point, usable) ?: return null

        val resolved = language ?: detectLanguage(target.text)
        val vertical = isVerticalFlow(target, usable)
        val ordered = flowLines(target, usable, vertical, paperMode)
        val targetIndex = ordered.indexOfFirst { it.id == target.id }
        if (targetIndex < 0) return null

        val window = fullParagraphWindow(targetIndex, ordered, vertical)
        val separator = if (resolved == LanguageCode.JAPANESE || resolved == LanguageCode.CHINESE_SIMPLIFIED) "" else " "
        val text = repairedOcrText(
            ReaderTranslationContext.normalizedText(window.joinToString(separator) { it.text }),
            resolved,
            vertical
        )
        if (text.isEmpty() || textCharacterCount(text) > MAXIMUM_PARAGRAPH_CHARACTERS) return null
        return PdfOcrSelection(
            text = text,
            contextText = null,
            lineIndices = window.map { it.id },
            boxes = window.map { it.box.toTopLeft() }
        )
    }

    /**
     * How much of a recognized page reads as vertical text by this selector's
     * own rule ([isVerticalFlow]), in non-blank characters of the lines left
     * once ruby is dropped (iOS `verticalCharacterShare`, SPEC 3.2).
     */
    fun verticalCharacterShare(lines: List<PdfOcrLine>): Pair<Int, Int> {
        val usable = withoutRuby(recognizedLines(lines))
        var vertical = 0
        var total = 0
        for (line in usable) {
            val count = MangaUnicode.characters(line.text).count { character ->
                !MangaUnicode.codePoints(character).all { isWhitespaceCodePoint(it) }
            }
            total += count
            if (isVerticalFlow(line, usable)) vertical += count
        }
        return vertical to total
    }

    // region geometry

    /** CGPoint, Vision frame (origin lower left). */
    private class Point(val x: Double, val y: Double)

    /** CGRect, Vision frame, never with a negative size. */
    private class Rect(val x: Double, val y: Double, val width: Double, val height: Double) {
        val minX: Double get() = x
        val minY: Double get() = y
        val maxX: Double get() = x + width
        val maxY: Double get() = y + height
        val midX: Double get() = x + width * 0.5
        val midY: Double get() = y + height * 0.5
        val area: Double get() = width * height

        /** CGRect.contains(point): the low edges are inside, the high edges are not. */
        fun contains(point: Point): Boolean =
            point.x >= minX && point.x < maxX && point.y >= minY && point.y < maxY

        fun grown(dx: Double, dy: Double): Rect = Rect(x - dx, y - dy, width + 2 * dx, height + 2 * dy)

        fun toTopLeft(): PdfOcrBox = PdfOcrBox(left = x, top = 1 - maxY, width = width, height = height)
    }

    private class IndexedLine(val id: Int, val text: String, val box: Rect)

    private fun squaredDistance(point: Point, rect: Rect): Double {
        val dx = max(max(rect.minX - point.x, 0.0), point.x - rect.maxX)
        val dy = max(max(rect.minY - point.y, 0.0), point.y - rect.maxY)
        return dx * dx + dy * dy
    }

    private fun overlap(lhsLow: Double, lhsHigh: Double, rhsLow: Double, rhsHigh: Double): Double =
        max(min(lhsHigh, rhsHigh) - max(lhsLow, rhsLow), 0.0)

    private fun axisGap(lhsLow: Double, lhsHigh: Double, rhsLow: Double, rhsHigh: Double): Double = when {
        lhsHigh < rhsLow -> rhsLow - lhsHigh
        rhsHigh < lhsLow -> lhsLow - rhsHigh
        else -> 0.0
    }

    // endregion

    // region lines

    /**
     * The input lines as the Swift selector takes them: text normalized,
     * box flipped to the Vision frame and cut to the unit page, empty or
     * non-finite ones dropped. Ids are the indices into [lines].
     */
    private fun recognizedLines(lines: List<PdfOcrLine>): List<IndexedLine> =
        lines.mapIndexedNotNull { index, line ->
            val text = ReaderTranslationContext.normalizedText(line.text)
            if (text.isEmpty()) return@mapIndexedNotNull null
            if (!line.left.isFinite() || !line.top.isFinite() || !line.width.isFinite() || !line.height.isFinite()) {
                return@mapIndexedNotNull null
            }
            // The flip the iOS parity test applies: y' = 1 - y - height.
            val width = line.width
            val height = line.height
            val flippedY = 1 - line.top - height
            val standardized = standardized(line.left, flippedY, width, height)
            val box = intersectionWithUnitPage(standardized) ?: return@mapIndexedNotNull null
            if (!box.width.isFinite() || !box.height.isFinite()) return@mapIndexedNotNull null
            IndexedLine(index, text, box)
        }

    private fun standardized(x: Double, y: Double, width: Double, height: Double): Rect {
        val left = if (width < 0) x + width else x
        val bottom = if (height < 0) y + height else y
        return Rect(left, bottom, abs(width), abs(height))
    }

    /** CGRect.intersection with the unit page; null for no overlap or an empty result. */
    private fun intersectionWithUnitPage(rect: Rect): Rect? {
        val left = max(rect.minX, 0.0)
        val bottom = max(rect.minY, 0.0)
        val right = min(rect.maxX, 1.0)
        val top = min(rect.maxY, 1.0)
        if (right < left || top < bottom) return null
        val width = right - left
        val height = top - bottom
        if (width == 0.0 || height == 0.0) return null
        return Rect(left, bottom, width, height)
    }

    private fun withoutRuby(recognized: List<IndexedLine>): List<IndexedLine> {
        val rest = recognized.filter { !isLikelyRubyAnnotation(it, recognized) }
        return if (rest.isEmpty()) recognized else rest
    }

    private fun flowLines(
        target: IndexedLine,
        lines: List<IndexedLine>,
        vertical: Boolean,
        paperMode: Boolean
    ): List<IndexedLine> {
        val candidates = if (paperMode && !vertical) paperColumnLines(target, lines) else lines
        val sameFlow = candidates.filter { belongsToSameFlow(it.box, target.box, vertical) }
        return insertionSorted(sameFlow) { lhs, rhs -> readingOrder(lhs.box, rhs.box, vertical) }
    }

    /**
     * A stable insertion sort on a "comes before" predicate. The reading
     * order predicate is not guaranteed to be a strict weak ordering on odd
     * pages, which makes the JVM's TimSort throw; this never does.
     */
    private fun <T> insertionSorted(items: List<T>, before: (T, T) -> Boolean): List<T> {
        val result = ArrayList<T>(items.size)
        for (item in items) {
            var position = result.size
            while (position > 0 && before(item, result[position - 1])) position--
            result.add(position, item)
        }
        return result
    }

    // endregion

    // region ruby

    private fun isLikelyRubyAnnotation(annotation: IndexedLine, lines: List<IndexedLine>): Boolean {
        if (!isRubyText(annotation.text)) return false
        return lines.any { base ->
            if (base.id == annotation.id || !containsCjkIdeograph(base.text)) return@any false
            val a = annotation.box
            val b = base.box
            val horizontalOverlap = overlap(a.minX, a.maxX, b.minX, b.maxX) / max(a.width, 0.0001)
            val verticalOverlap = overlap(a.minY, a.maxY, b.minY, b.maxY) / max(a.height, 0.0001)

            val horizontalRuby = a.height <= b.height * 0.72 &&
                a.midY > b.midY &&
                horizontalOverlap >= 0.45 &&
                axisGap(a.minY, a.maxY, b.minY, b.maxY) <= max(b.height * 0.75, 0.014)
            val verticalRuby = a.width <= b.width * 0.72 &&
                a.midX > b.midX &&
                verticalOverlap >= 0.45 &&
                axisGap(a.minX, a.maxX, b.minX, b.maxX) <= max(b.width * 0.75, 0.014)
            horizontalRuby || verticalRuby
        }
    }

    /**
     * iOS `ReaderJapaneseSelection.isLikelyRubyAnnotation`: at most 32
     * characters, all kana apart from white space, punctuation and symbols,
     * and at least one kana.
     */
    private fun isRubyText(text: String): Boolean {
        val normalized = ReaderTranslationContext.normalizedText(text)
        if (normalized.isEmpty() || textCharacterCount(normalized) > 32) return false
        var containsKana = false
        for (codePoint in MangaUnicode.codePoints(normalized)) {
            if (isWhitespaceCodePoint(codePoint)) continue
            val isKana = codePoint in 0x3040..0x30FF ||
                codePoint in 0x31F0..0x31FF ||
                codePoint in 0xFF66..0xFF9F
            if (isKana) {
                containsKana = true
                continue
            }
            if (!isPunctuationOrSymbol(codePoint)) return false
        }
        return containsKana
    }

    /** Unicode general categories P* and S* (Foundation's punctuation and symbol sets); BMP only. */
    private fun isPunctuationOrSymbol(codePoint: Int): Boolean {
        if (codePoint > 0xFFFF) return false
        return when (codePoint.toChar().category) {
            CharCategory.CONNECTOR_PUNCTUATION,
            CharCategory.DASH_PUNCTUATION,
            CharCategory.START_PUNCTUATION,
            CharCategory.END_PUNCTUATION,
            CharCategory.INITIAL_QUOTE_PUNCTUATION,
            CharCategory.FINAL_QUOTE_PUNCTUATION,
            CharCategory.OTHER_PUNCTUATION,
            CharCategory.MATH_SYMBOL,
            CharCategory.CURRENCY_SYMBOL,
            CharCategory.MODIFIER_SYMBOL,
            CharCategory.OTHER_SYMBOL -> true
            else -> false
        }
    }

    private fun isWhitespaceCodePoint(codePoint: Int): Boolean {
        if (codePoint > 0xFFFF) return false
        val char = codePoint.toChar()
        return char.isWhitespace() || char.category == CharCategory.SPACE_SEPARATOR ||
            codePoint == 0x85 || codePoint == 0x2028 || codePoint == 0x2029
    }

    private fun containsCjkIdeograph(text: String): Boolean =
        MangaUnicode.codePoints(text).any { it in 0x3400..0x4DBF || it in 0x4E00..0x9FFF }

    // endregion

    // region tap, flow, order, paragraphs

    private fun nearestLine(point: Point, lines: List<IndexedLine>): IndexedLine? {
        // The line whose own box holds the tap wins (the smallest if several).
        var best: IndexedLine? = null
        for (line in lines) {
            if (line.box.contains(point) && (best == null || line.box.area < best.box.area)) best = line
        }
        if (best != null) return best

        // Just outside a line: the box grown by 0.018 across and 0.014 down
        // holds the tap; the nearest wins, ties go to the smaller box.
        for (line in lines) {
            if (!line.box.grown(0.018, 0.014).contains(point)) continue
            val current = best
            if (current == null) {
                best = line
                continue
            }
            val lhs = squaredDistance(point, line.box)
            val rhs = squaredDistance(point, current.box)
            val better = if (lhs != rhs) lhs < rhs else line.box.area < current.box.area
            if (better) best = line
        }
        if (best != null) return best

        var closest: IndexedLine? = null
        for (line in lines) {
            val current = closest
            if (current == null || squaredDistance(point, line.box) < squaredDistance(point, current.box)) {
                closest = line
            }
        }
        val found = closest ?: return null
        return found.takeIf { squaredDistance(point, it.box) <= 0.008 }
    }

    private fun isVerticalFlow(target: IndexedLine, lines: List<IndexedLine>): Boolean {
        if (textCharacterCount(target.text) < 2 || !(target.box.height > target.box.width * 1.55)) return false
        if (target.box.height >= 0.08) return true
        return lines.any {
            it.id != target.id &&
                it.box.height > it.box.width * 1.35 &&
                overlap(it.box.minY, it.box.maxY, target.box.minY, target.box.maxY) > 0
        }
    }

    /**
     * Paper mode: full-width headings and captions fall back to the ordinary
     * flow logic, body text is cut to the tapped half of the page.
     */
    private fun paperColumnLines(target: IndexedLine, lines: List<IndexedLine>): List<IndexedLine> {
        if (!(target.box.width < 0.72)) return lines
        val targetIsLeft = target.box.midX < 0.5
        val bodyLines = lines.filter { it.box.width < 0.72 }
        if (bodyLines.none { (it.box.midX < 0.5) != targetIsLeft }) return lines
        return bodyLines.filter { (it.box.midX < 0.5) == targetIsLeft }
    }

    private fun belongsToSameFlow(box: Rect, target: Rect, vertical: Boolean): Boolean {
        if (vertical) {
            val overlapLength = max(min(box.maxY, target.maxY) - max(box.minY, target.minY), 0.0)
            val ratio = overlapLength / max(min(box.height, target.height), 0.0001)
            return ratio >= 0.22 || abs(box.midY - target.midY) <= max(box.height, target.height) * 0.48
        }
        val overlapLength = max(min(box.maxX, target.maxX) - max(box.minX, target.minX), 0.0)
        val ratio = overlapLength / max(min(box.width, target.width), 0.0001)
        return ratio >= 0.22 || abs(box.midX - target.midX) <= max(box.width, target.width) * 0.48
    }

    /** True when [lhs] is read before [rhs]. */
    private fun readingOrder(lhs: Rect, rhs: Rect, vertical: Boolean): Boolean {
        if (vertical) {
            if (abs(lhs.midX - rhs.midX) > max(lhs.width, rhs.width) * 0.55) return lhs.midX > rhs.midX
            return lhs.midY > rhs.midY
        }
        if (abs(lhs.midY - rhs.midY) > max(lhs.height, rhs.height) * 0.55) return lhs.midY > rhs.midY
        return lhs.minX < rhs.minX
    }

    /** Up to four lines before and after the tapped one, inside its paragraph. */
    private fun paragraphWindow(targetIndex: Int, ordered: List<IndexedLine>, vertical: Boolean): List<IndexedLine> {
        var lower = targetIndex
        var upper = targetIndex + 1
        while (lower > 0 && targetIndex - lower < 4) {
            if (startsNewParagraph(ordered[lower - 1], ordered[lower], vertical)) break
            lower -= 1
        }
        while (upper < ordered.size && upper - targetIndex <= 4) {
            if (startsNewParagraph(ordered[upper - 1], ordered[upper], vertical)) break
            upper += 1
        }
        return ordered.subList(lower, upper)
    }

    private fun fullParagraphWindow(targetIndex: Int, ordered: List<IndexedLine>, vertical: Boolean): List<IndexedLine> {
        var lower = targetIndex
        var upper = targetIndex + 1
        while (lower > 0) {
            if (startsNewParagraph(ordered[lower - 1], ordered[lower], vertical)) break
            lower -= 1
        }
        while (upper < ordered.size) {
            if (startsNewParagraph(ordered[upper - 1], ordered[upper], vertical)) break
            upper += 1
        }
        return ordered.subList(lower, upper)
    }

    private fun startsNewParagraph(previous: IndexedLine, next: IndexedLine, vertical: Boolean): Boolean {
        val p = previous.box
        val n = next.box
        if (vertical) {
            val columnGap = max(p.minX - n.maxX, 0.0)
            val largeGap = columnGap > max(max(p.width, n.width) * 1.15, 0.026)
            val firstCharacterIndent = p.maxY - n.maxY
            // 2.7.0: the floor is 0.01 of the page, so the one-character
            // indent of small type still starts a paragraph.
            val indentThreshold = max(max(p.width, n.width) * 0.55, 0.01)
            return largeGap || firstCharacterIndent > indentThreshold
        }
        val lineGap = max(p.minY - n.maxY, 0.0)
        val largeGap = lineGap > max(max(p.height, n.height) * 1.15, 0.028)
        val firstLineIndent = n.minX - p.minX
        val indentThreshold = max(max(p.height, n.height) * 0.55, 0.018)
        return largeGap || firstLineIndent > indentThreshold
    }

    /** The part of a line's box the selected character range covers, in proportion to characters. */
    private fun clippedBoundingBox(
        lineBox: Rect,
        lineStart: Int,
        lineEnd: Int,
        selectedStart: Int,
        selectedEnd: Int,
        vertical: Boolean
    ): Rect? {
        val lower = max(lineStart, selectedStart)
        val upper = min(lineEnd, selectedEnd)
        val lineLength = lineEnd - lineStart
        if (lower >= upper || lineLength <= 0) return null
        val startRatio = (lower - lineStart).toDouble() / lineLength
        val endRatio = (upper - lineStart).toDouble() / lineLength
        if (vertical) {
            // Vision frame: the string runs from the visual top (maxY) down.
            return standardized(
                lineBox.minX,
                lineBox.maxY - endRatio * lineBox.height,
                lineBox.width,
                (endRatio - startRatio) * lineBox.height
            )
        }
        return standardized(
            lineBox.minX + startRatio * lineBox.width,
            lineBox.minY,
            (endRatio - startRatio) * lineBox.width,
            lineBox.height
        )
    }

    // endregion

    // region language, repair, sentence

    /**
     * iOS `ReaderLanguageDetector.detect(text:bookLanguage: nil)` without
     * NLLanguageRecognizer: kana is Japanese, Latin letters without CJK is
     * English, CJK without kana is taken as Chinese (iOS asks the system
     * recognizer there and falls back to Chinese too). A caller that knows
     * the page is Japanese passes the language in.
     */
    internal fun detectLanguage(text: String): LanguageCode? {
        val codePoints = MangaUnicode.codePoints(text)
        if (codePoints.any { it in 0x3040..0x30FF }) return LanguageCode.JAPANESE
        val latin = codePoints.any { it in 0x41..0x5A || it in 0x61..0x7A }
        val cjk = codePoints.any { it in 0x3400..0x4DBF || it in 0x4E00..0x9FFF }
        if (latin && !cjk) return LanguageCode.ENGLISH
        if (cjk) return LanguageCode.CHINESE_SIMPLIFIED
        return null
    }

    private fun repairedOcrText(text: String, language: LanguageCode?, vertical: Boolean): String {
        if (language != LanguageCode.JAPANESE) return text
        return MangaTextPolicy.repairedByContext(text, vertical, MangaTextLanguage.JAPANESE)
    }

    private class Segment(val text: String, val contextText: String?, val start: Int, val end: Int)

    /**
     * iOS `ReaderSentenceSegmenter.sentence`: the sentence around [offset],
     * trimmed, its text normalized, with the paragraph window as context.
     */
    private fun segment(paragraph: String, offset: Int, language: LanguageCode?): Segment? {
        if (paragraph.isBlank()) return null
        val range = ReaderSentenceSegmenter.sentenceRange(paragraph, offset, language) ?: return null
        var start = range.first
        var end = range.last + 1
        while (start < end && paragraph[start].isWhitespace()) start++
        while (end > start && paragraph[end - 1].isWhitespace()) end--
        if (start >= end) return null
        val text = ReaderTranslationContext.normalizedText(paragraph.substring(start, end))
        if (text.isEmpty()) return null
        return Segment(
            text = text,
            contextText = ReaderTranslationContext.paragraph(paragraph, start, end),
            start = start,
            end = end
        )
    }

    // endregion

    private const val MAXIMUM_PARAGRAPH_CHARACTERS = 2_000
}
