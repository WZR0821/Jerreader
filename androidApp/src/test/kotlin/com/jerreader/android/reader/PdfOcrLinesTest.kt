package com.jerreader.android.reader

import com.jerreader.shared.pdf.PdfOcrTextSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** ML Kit lines to the shared selector's input (2.7.0 SPEC 3.1). */
class PdfOcrLinesTest {
    private val delta = 1e-9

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
}
