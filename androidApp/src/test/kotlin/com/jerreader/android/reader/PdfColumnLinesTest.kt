package com.jerreader.android.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/** The order ML Kit's lines of one column crop are read in (2.7.0 SPEC 3.2). */
class PdfColumnLinesTest {
    @Test
    fun aRestackedStripReadsLeftToRightAcrossRows() {
        // A column re-laid as one line: two lines on the same row, the right one found first.
        val lines = listOf(
            ColumnLineBox("つづき", left = 300, top = 10, right = 500, bottom = 70),
            ColumnLineBox("はじめ", left = 20, top = 12, right = 280, bottom = 68)
        )
        assertEquals("はじめ\nつづき", orderedColumnText(lines, verticalHint = false))
    }

    @Test
    fun aStripBrokenIntoRowsReadsTopToBottom() {
        val lines = listOf(
            ColumnLineBox("二行目", left = 20, top = 200, right = 300, bottom = 260),
            ColumnLineBox("一行目", left = 20, top = 10, right = 300, bottom = 70)
        )
        assertEquals("一行目\n二行目", orderedColumnText(lines, verticalHint = false))
    }

    @Test
    fun tallLinesOfAColumnCropGoRightToLeftThenTopToBottom() {
        val lines = listOf(
            ColumnLineBox("左下", left = 20, top = 300, right = 80, bottom = 560),
            ColumnLineBox("右上", left = 220, top = 10, right = 280, bottom = 280),
            ColumnLineBox("左上", left = 22, top = 20, right = 82, bottom = 280),
            ColumnLineBox("右下", left = 218, top = 300, right = 278, bottom = 560)
        )
        assertEquals("右上\n右下\n左上\n左下", orderedColumnText(lines, verticalHint = true))
    }

    @Test
    fun aVerticalHintWithWideLinesFallsBackToRows() {
        val lines = listOf(
            ColumnLineBox("b", left = 200, top = 10, right = 400, bottom = 60),
            ColumnLineBox("a", left = 10, top = 12, right = 180, bottom = 58)
        )
        assertEquals("a\nb", orderedColumnText(lines, verticalHint = true))
    }

    @Test
    fun noLinesIsNoText() {
        assertEquals("", orderedColumnText(emptyList(), verticalHint = true))
    }
}
