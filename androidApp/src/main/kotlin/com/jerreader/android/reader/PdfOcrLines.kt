package com.jerreader.android.reader

import com.jerreader.shared.pdf.PdfOcrLine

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
