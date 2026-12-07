package com.jerreader.android.reader

import com.google.mlkit.vision.text.Text
import com.jerreader.shared.pdf.PdfOcrRecognizedLine
import com.jerreader.shared.pdf.PdfOcrSymbol
import com.jerreader.shared.pdf.PdfVerticalColumnReading
import com.jerreader.shared.pdf.PdfVerticalOcrRepair

/**
 * 2.7.0 SPEC 3.2 on Android: a vertical scanned page as ML Kit's
 * whole-page pass read it, rebuilt column by column from its characters
 * ([PdfVerticalOcrRepair]: ruby and stray marks dropped, a column cut in two
 * joined, one line per column right to left), or null when the page is not
 * vertical (most of what ML Kit read is not in vertical lines), the book is
 * in a language not set vertically, or there is nothing to rebuild: the
 * caller keeps ML Kit's own lines then. No second recognition: the page
 * costs what ML Kit's pass costs.
 *
 * [page] is ML Kit's result on a [width] x [height] bitmap; [languageTag]
 * the reader's or the book's language, null when unknown.
 */
internal fun verticalOcrColumns(page: Text, width: Int, height: Int, languageTag: String?): PdfVerticalColumns? {
    if (PdfVerticalColumnReading.textLanguage(languageTag) == null) return null
    val recognized = pdfOcrLines(page.recognizedLineBoxes(), width, height)
    val decision = PdfVerticalColumnReading.verticalDecision(recognized)
    if (decision != PdfVerticalColumnReading.Decision.VERTICAL_LINES) return null
    val repaired = PdfVerticalOcrRepair.repair(page.recognizedOcrLines(), width, height) ?: return null
    val columns = repaired.lines.take(repaired.columnCount)
    return PdfVerticalColumns(
        lines = repaired.lines,
        text = columns.joinToString("") { it.text },
        decision = decision,
        tries = emptyList(),
        columnCount = repaired.columnCount,
        rubyDropped = repaired.rubyDropped
    )
}

/** ML Kit's lines with their angles and characters, block by block, line by line; lines without a box are left out. */
internal fun Text.recognizedOcrLines(): List<PdfOcrRecognizedLine> =
    textBlocks.flatMap { it.lines }.mapNotNull { line ->
        val box = line.boundingBox ?: return@mapNotNull null
        PdfOcrRecognizedLine(
            text = line.text,
            left = box.left.toDouble(),
            top = box.top.toDouble(),
            right = box.right.toDouble(),
            bottom = box.bottom.toDouble(),
            angle = line.angle.toDouble(),
            symbols = line.elements.flatMap { it.symbols }.mapNotNull { symbol ->
                val symbolBox = symbol.boundingBox ?: return@mapNotNull null
                PdfOcrSymbol(
                    text = symbol.text,
                    left = symbolBox.left.toDouble(),
                    top = symbolBox.top.toDouble(),
                    right = symbolBox.right.toDouble(),
                    bottom = symbolBox.bottom.toDouble(),
                    confidence = symbol.confidence.toDouble()
                )
            }
        )
    }
