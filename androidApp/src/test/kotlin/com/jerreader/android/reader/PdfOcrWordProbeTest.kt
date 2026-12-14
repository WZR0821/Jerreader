package com.jerreader.android.reader

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.pdf.PdfOcrLine
import com.jerreader.shared.pdf.PdfOcrTextSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The character a PDF word tap lands on in its OCR line (2.10.0 R1-窗口-5); mock text only. */
class PdfOcrWordProbeTest {
    private val delta = 1e-9
    private val line = PdfOcrLine("ABCDEFGHIJ", left = 0.1, top = 0.2, width = 0.8, height = 0.04)

    @Test
    fun tapInTheMiddleOfALineFindsTheCharacterByPosition() {
        // x = 0.1 + 0.8 * 0.55 -> relative 0.55 -> character 5 of 10.
        val probe = PdfOcrTextSelector.word(0.54, 0.22, listOf(line), LanguageCode.ENGLISH)
        assertNotNull(probe)
        assertEquals("ABCDEFGHIJ", probe!!.lineText)
        assertEquals(5, probe.offset)
        assertEquals(LanguageCode.ENGLISH, probe.language)
    }

    @Test
    fun theEdgesOfTheLineGiveTheFirstAndLastCharacter() {
        assertEquals(0, PdfOcrTextSelector.word(0.1, 0.22, listOf(line), LanguageCode.ENGLISH)!!.offset)
        assertEquals(9, PdfOcrTextSelector.word(0.9, 0.22, listOf(line), LanguageCode.ENGLISH)!!.offset)
    }

    @Test
    fun theBoxOfACharacterRangeIsItsShareOfTheLine() {
        val probe = PdfOcrTextSelector.word(0.5, 0.22, listOf(line), LanguageCode.ENGLISH)!!
        val box = probe.boxOf(2, 4)
        assertEquals(0.1 + 0.8 * 0.2, box.left, delta)
        assertEquals(0.8 * 0.2, box.width, delta)
        assertEquals(0.2, box.top, delta)
        assertEquals(0.04, box.height, delta)
    }

    @Test
    fun aTapFarFromEveryLineFindsNothing() {
        assertNull(PdfOcrTextSelector.word(0.5, 0.8, listOf(line), LanguageCode.ENGLISH))
    }

    @Test
    fun theLanguageIsDetectedWhenNoneIsGiven() {
        val kana = PdfOcrLine("ひらがなのぶん", left = 0.1, top = 0.2, width = 0.7, height = 0.04)
        val probe = PdfOcrTextSelector.word(0.5, 0.22, listOf(kana), null)!!
        assertEquals(LanguageCode.JAPANESE, probe.language)
        assertTrue(probe.offset in kana.text.indices)
    }
}
