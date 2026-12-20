package com.jerreader.android.reader

import com.jerreader.shared.pdf.PdfOcrLine
import com.jerreader.shared.pdf.PdfOcrRecognizedLine
import kotlin.math.abs

/**
 * One line ML Kit recognized on a rendered page: its text and its box in the
 * page bitmap's pixels, origin top left (`Text.Line.boundingBox`). Kept free
 * of ML Kit and `android.graphics` types so the conversion runs on the JVM.
 */
internal data class RecognizedLineBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

/**
 * The lines the shared selector (`PdfOcrTextSelector`, 2.7.0 SPEC 3.1) works
 * on: text and box normalized to the page bitmap ([pageWidth] x [pageHeight]),
 * origin top left, in the order given (ML Kit's block by block, line by line;
 * the selector brings its own reading order). A line without text or with an
 * empty or inverted box is dropped; a box that sticks out of the bitmap is
 * cut to it by the selector.
 *
 * The selector's line indices are positions in the returned list, so
 * [pdfOcrLineSources] maps a result back to the lines it came from.
 */
internal fun pdfOcrLines(
    lines: List<RecognizedLineBox>,
    pageWidth: Int,
    pageHeight: Int
): List<PdfOcrLine> = pdfOcrLineSources(lines, pageWidth, pageHeight).map { it.second }

/** [pdfOcrLines] with the index each line had in [lines]. */
internal fun pdfOcrLineSources(
    lines: List<RecognizedLineBox>,
    pageWidth: Int,
    pageHeight: Int
): List<Pair<Int, PdfOcrLine>> {
    if (pageWidth <= 0 || pageHeight <= 0) return emptyList()
    val width = pageWidth.toDouble()
    val height = pageHeight.toDouble()
    return lines.mapIndexedNotNull { index, line ->
        if (line.text.isBlank() || line.right <= line.left || line.bottom <= line.top) {
            return@mapIndexedNotNull null
        }
        index to PdfOcrLine(
            text = line.text,
            left = line.left / width,
            top = line.top / height,
            width = (line.right - line.left) / width,
            height = (line.bottom - line.top) / height
        )
    }
}

/**
 * ML Kit sometimes reports two side-by-side captions as a single horizontal line.
 * Only split a wide line at a real gap in its glyphs when a nearby row supplies
 * two separate, aligned column starts. Keep the original string (including spaces)
 * and give up if the symbol sequence cannot be mapped to it exactly.
 */
internal fun separatePdfCaptions(
    lines: List<PdfOcrRecognizedLine>,
    width: Int,
    visibleGap: (RecognizedLineBox, Int) -> IntRange? = { _, _ -> null }
): List<RecognizedLineBox> {
    val boxes = lines.map {
        RecognizedLineBox(it.text, it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt())
    }
    return lines.flatMapIndexed { index, line ->
        val original = boxes[index]
        val height = line.bottom - line.top
        val glyphs = line.symbols.filter { it.text.isNotBlank() }
        if (height <= 0 || line.right - line.left < width * .50 || glyphs.size < 4 ||
            glyphs.zipWithNext().any { (a, b) -> a.left > b.left }
        ) return@flatMapIndexed listOf(original)

        // Start with a separately recognized pair of captions one row away.
        // A recognizer can assign the entire gutter to the last left glyph.
        val candidates = boxes.filter { left ->
            abs(left.top - line.top) in .6 * height..3.0 * height &&
                abs(left.left - line.left) < height && left.right - left.left > height * 2
        }
        val divider = candidates.firstNotNullOfOrNull { left ->
            boxes.firstNotNullOfOrNull inner@{ right ->
                if (right.left.toDouble() !in width * .32..width * .72 ||
                    abs(right.top - left.top) >= height * .55 ||
                    right.left <= left.right || right.right - right.left <= height * 2
                ) return@inner null
                val cut = (2..glyphs.size - 2).minBy { abs(glyphs[it].left - right.left) }
                val start = glyphs[cut].left.toInt()
                val end = glyphs[cut - 1].right.toInt()
                if (abs(start - right.left) >= height * .8) return@inner null
                val gap = if (start - end >= .6 * height) end until start
                    else visibleGap(original, start) ?: return@inner null
                cut to gap
            }
        } ?: return@flatMapIndexed listOf(original)
        val (cut, gap) = divider
        val compact = line.text.filterNot(Char::isWhitespace)
        if (glyphs.joinToString("") { it.text }.filterNot(Char::isWhitespace) != compact) {
            return@flatMapIndexed listOf(original)
        }
        var count = glyphs.take(cut).sumOf { it.text.count { c -> !c.isWhitespace() } }
        val offset = line.text.indexOfFirst { !it.isWhitespace() && --count == 0 } + 1
        listOf(
            original.copy(text = line.text.take(offset).trimEnd(), right = gap.first),
            original.copy(text = line.text.drop(offset).trimStart(), left = gap.last + 1)
        )
    }
}

/** Search a strip about the putative boundary, requiring ink on both sides of
 * a wide, uninterrupted paper gap. Coordinates are absolute page pixels. */
internal fun captionPaperGap(pixels: IntArray, left: Int, width: Int, height: Int, split: Int): IntRange? {
    if (width <= 0 || height <= 0 || pixels.size != width * height) return null
    var previous = -1
    var best: IntRange? = null
    for (x in 0 until width) {
        val ink = (0 until height).any { y ->
            val rgb = pixels[y * width + x]
            ((rgb shr 16) and 255) + ((rgb shr 8) and 255) + (rgb and 255) < 3 * 185
        }
        if (!ink) continue
        if (previous >= 0 && x - previous - 1 >= .60 * height &&
            abs(left + x - split) <= .65 * height &&
            (best == null || abs(left + x - split) < abs(best.last + 1 - split))
        ) best = left + previous + 1 until left + x
        previous = x
    }
    return best
}
