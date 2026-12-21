package com.jerreader.android.reader

import com.jerreader.shared.pdf.PdfOcrRecognizedLine
import com.jerreader.shared.pdf.PdfOcrSelection
import com.jerreader.shared.pdf.PdfOcrSymbol
import com.jerreader.shared.pdf.PdfOcrTextSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** ML Kit lines to the shared selector's input (2.7.0 SPEC 3.1). */
class PdfOcrLinesTest {
    private val delta = 1e-9

    @Test
    fun translationOnlyUsesTheParagraphOfTheSelectedOccurrence() {
        val heading = "Religion, Tradition, and Art"
        val selection = PdfOcrSelection(heading, null, listOf(1), emptyList())
        assertNull(selection.translationContext(heading))
        assertNull(selection.copy(contextText = heading).translationContext(heading))
        assertNull(selection.copy(contextText = "Other column").translationContext(heading))
        val local = "He opened the door."
        val word = selection.copy(text = "door", contextText = local)
        assertEquals(local, word.translationContext("door"))
    }

    @Test
    fun boxesAreNormalizedToTheBitmapWithATopLeftOrigin() {
        val lines = pdfOcrLines(
            listOf(RecognizedLineBox("横", left = 100, top = 200, right = 500, bottom = 260)),
            pageWidth = 1000,
            pageHeight = 2000
        )
        assertEquals(1, lines.size)
        assertEquals(0.1, lines[0].left, delta)
        assertEquals(0.1, lines[0].top, delta)
        assertEquals(0.4, lines[0].width, delta)
        assertEquals(0.03, lines[0].height, delta)
    }

    @Test
    fun orderIsKeptAndUnusableLinesAreDroppedButIndexed() {
        val sources = pdfOcrLineSources(
            listOf(
                RecognizedLineBox("first", 0, 0, 100, 10),
                RecognizedLineBox("   ", 0, 20, 100, 30),
                RecognizedLineBox("empty box", 50, 40, 50, 60),
                RecognizedLineBox("last", 0, 70, 100, 80)
            ),
            pageWidth = 100,
            pageHeight = 100
        )
        assertEquals(listOf(0, 3), sources.map { it.first })
        assertEquals(listOf("first", "last"), sources.map { it.second.text })
    }

    @Test
    fun anEmptyBitmapGivesNoLines() {
        assertEquals(emptyList<Any>(), pdfOcrLines(listOf(RecognizedLineBox("a", 0, 0, 1, 1)), 0, 100))
    }

    @Test
    fun aWrappedJapaneseSentenceSelectedThroughTheConversion() {
        // Two lines of a 1000 x 1000 page, the sentence wraps from one to the next.
        val lines = pdfOcrLines(
            listOf(
                RecognizedLineBox("今日は朝から雨が降っていた。傘を", 100, 100, 900, 140),
                RecognizedLineBox("持って駅まで歩いた。", 100, 155, 600, 195)
            ),
            pageWidth = 1000,
            pageHeight = 1000
        )
        val selection = PdfOcrTextSelector.sentence(0.85, 0.12, lines, language = null)
        assertNotNull(selection)
        assertEquals("傘を持って駅まで歩いた。", selection!!.text)
        assertEquals(listOf(0, 1), selection.lineIndices)
    }

    @Test
    fun aMergedCaptionRequiresBothAnInkGapAndTwoAlignedNeighbours() {
        fun row(text: String, x: Double, y: Double, end: Double) =
            PdfOcrRecognizedLine(text, x, y, end, y + 20, 0.0, emptyList())
        val left = row("左の見出し", 100.0, 80.0, 388.0)
        val right = row("右の見出し", 521.0, 81.0, 794.0)
        val mixed = row("左の 説明  右の説明", 100.0, 120.0, 864.0).copy(
            symbols = "左の説明右の説明".mapIndexed { i, c ->
                val start = if (i < 4) 100.0 + i * 100 else 520.0 + (i - 4) * 86
                PdfOcrSymbol(c.toString(), start, 120.0, start + if (i < 4) 100 else 86, 140.0, 1.0)
            }
        )
        val separated = separatePdfCaptions(listOf(left, right, mixed), 1000)
        assertEquals(listOf("左の見出し", "右の見出し", "左の 説明", "右の説明"), separated.map { it.text })
        assertEquals(500, separated[2].right)
        assertEquals(520, separated[3].left)
        val lines = pdfOcrLines(separated, 1000, 1000)
        for ((x, expected) in listOf(.24 to "左", .64 to "右")) {
            val hit = checkNotNull(PdfOcrTextSelector.sentence(x, .13, lines, null, false))
            assertEquals(true, hit.text.contains(expected))
            assertEquals(true, hit.boxes.all { if (x < .5) it.left + it.width <= .5 else it.left > .5 })
        }
        assertEquals(mixed.text, separatePdfCaptions(listOf(left, mixed), 1000).last().text)
        val tight = mixed.copy(symbols = mixed.symbols.mapIndexed { i, symbol ->
            if (i == 3) symbol.copy(right = 517.0) else symbol
        })
        val strip = IntArray(90 * 20) { if (it % 90 in 40..59) -1 else 0 }
        val repaired = separatePdfCaptions(listOf(left, right, tight), 1000) { _, split ->
            captionPaperGap(strip, 460, 90, 20, split)
        }
        assertEquals(separated, repaired)
        strip[50] = 0
        assertEquals(null, captionPaperGap(strip, 460, 90, 20, 520))
        assertEquals(null, captionPaperGap(IntArray(90 * 20) { -1 }, 460, 90, 20, 520))
        for (line in listOf(tight, mixed.copy(text = "文字が一致しない"), mixed.copy(symbols = emptyList()))) {
            assertEquals(line.text, separatePdfCaptions(listOf(left, right, line), 1000).last().text)
        }
    }
}
