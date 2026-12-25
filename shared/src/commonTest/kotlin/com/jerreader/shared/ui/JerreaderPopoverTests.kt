package com.jerreader.shared.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class JerreaderPopoverTests {
    private fun place(anchor: IntRect, width: Int = 400) = placePopover(
        anchor, IntSize(width, 800), IntSize(266, 206),
        top = 30, bottom = 20, reach = 13, margin = 10, corner = 34
    )

    @Test
    fun prefersRightWhenBothSidesFit() {
        assertEquals(PopoverPlace(IntOffset(420, 297), PopoverArrow.LEFT, 103f),
            place(IntRect(380, 380, 420, 420), width = 800))
    }

    @Test
    fun goesLeftWhenRightIsTooNarrow() {
        assertEquals(PopoverPlace(IntOffset(74, 297), PopoverArrow.RIGHT, 103f),
            place(IntRect(340, 380, 380, 420)))
    }

    @Test
    fun goesAboveWhenNeitherSideFits() {
        assertEquals(PopoverPlace(IntOffset(67, 174), PopoverArrow.BOTTOM, 133f),
            place(IntRect(180, 380, 220, 420)))
    }

    @Test
    fun goesBelowWhenTopInsetLeavesTooLittleRoom() {
        assertEquals(PopoverPlace(IntOffset(67, 270), PopoverArrow.TOP, 133f),
            place(IntRect(180, 230, 220, 270)))
    }

    @Test
    fun arrowStaysClearOfBothRoundedCorners() {
        assertEquals(47f, place(IntRect(0, 40, 20, 60)).along)
        assertEquals(219f, place(IntRect(380, 40, 400, 60)).along)
    }
}
