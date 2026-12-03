package com.jerreader.android.comic

import com.jerreader.shared.manga.MangaTextLanguage
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.2.3 §7.2: a long press selects the piece under the finger; dragging on
 * extends it in reading order (for vertical text, this column first, then
 * the columns to its left); the handles snap to whole pieces and never
 * cross; TalkBack steps one piece at a time.
 */
class ComicTextSelectionTest {
    /** Three columns of vertical text, read right to left. */
    private val columns = listOf(
        ComicUnitRect(0.60, 0.10, 0.05, 0.30),
        ComicUnitRect(0.53, 0.10, 0.05, 0.30),
        ComicUnitRect(0.46, 0.10, 0.05, 0.20)
    )

    /** Four words on one horizontal line. */
    private val words = listOf(
        ComicUnitRect(0.10, 0.50, 0.08, 0.04),
        ComicUnitRect(0.20, 0.50, 0.06, 0.04),
        ComicUnitRect(0.28, 0.50, 0.10, 0.04),
        ComicUnitRect(0.40, 0.50, 0.05, 0.04)
    )

    private fun selection(segments: List<ComicUnitRect>, pressed: Int, vertical: Boolean): ComicTextSelection {
        val bounds = ComicUnitRect(0.0, 0.0, 1.0, 1.0)
        val block = MangaReadBlock(
            text = "",
            isEnclosed = true,
            isManual = false,
            isSoundEffect = false,
            bounds = bounds,
            textBounds = bounds,
            isVertical = vertical,
            language = if (vertical) MangaTextLanguage.JAPANESE else MangaTextLanguage.ENGLISH,
            lines = segments
        )
        val target = MangaSelectionTarget(block, segments, pressed, byWord = !vertical)
        return ComicTextSelection(page = 0, target = target, anchorX = 0.5, anchorY = 0.5, start = pressed, end = pressed)
    }

    @Test
    fun aLongPressSelectsThePieceUnderTheFingerAndDraggingExtendsItInReadingOrder() {
        val pressed = selection(columns, pressed = 0, vertical = true)
        assertEquals(listOf(columns[0]), pressed.rects)

        // The finger moves left, over the third column: this column, then the next two.
        val extended = pressed.extendedFromPress(pressed.target.nearestSegment(0.48, 0.15))
        assertEquals(0 to 2, extended.from to extended.to)
        assertEquals(columns, extended.rects)

        // Back before the pressed piece: from there up to it.
        val middle = selection(columns, pressed = 1, vertical = true)
        val backwards = middle.extendedFromPress(0)
        assertEquals(0 to 1, backwards.from to backwards.to)
    }

    @Test
    fun handlesSnapToWholePiecesAndNeverCross() {
        val all = selection(words, pressed = 1, vertical = false).copy(start = 1, end = 2)
        assertEquals(1 to 3, all.moving(ComicTextSelection.Handle.END, 3).let { it.from to it.to })
        assertEquals(0 to 2, all.moving(ComicTextSelection.Handle.START, 0).let { it.from to it.to })
        // Dragged past each other, the ends meet instead.
        assertEquals(2 to 2, all.moving(ComicTextSelection.Handle.START, 3).let { it.from to it.to })
        assertEquals(1 to 1, all.moving(ComicTextSelection.Handle.END, 0).let { it.from to it.to })
        // Off the block's pieces: the last or first one.
        assertEquals(1 to 3, all.moving(ComicTextSelection.Handle.END, 99).let { it.from to it.to })
    }

    @Test
    fun talkBackStepsOnePieceAtATime() {
        val one = selection(words, pressed = 1, vertical = false)
        val wider = one.stepped(ComicTextSelection.Handle.END, 1)
        assertEquals(1 to 2, wider.from to wider.to)
        assertEquals(0 to 2, wider.stepped(ComicTextSelection.Handle.START, 1).let { it.from to it.to })
        assertEquals(2 to 2, wider.stepped(ComicTextSelection.Handle.START, -1).let { it.from to it.to })
        assertEquals("never below one piece", one, one.stepped(ComicTextSelection.Handle.END, -1))
    }

    @Test
    fun handlesSitAtTheEndsOfTheRunAsTheTextRuns() {
        val horizontal = selection(words, pressed = 1, vertical = false).copy(start = 1, end = 2)
        val (hStart, hEnd) = horizontal.handleAnchors()
        assertEquals(ComicTextSelection.HandleAnchor(0.20, 0.54, knobBelow = true), hStart.rounded())
        assertEquals(ComicTextSelection.HandleAnchor(0.38, 0.54, knobBelow = true), hEnd.rounded())
        assertEquals(ComicUnitRect(0.20, 0.50, 0.18, 0.04), horizontal.bounds.rounded())

        val vertical = selection(columns, pressed = 0, vertical = true).copy(start = 0, end = 1)
        val (vStart, vEnd) = vertical.handleAnchors()
        // Above the top right of the first column, below the bottom left of the last.
        assertEquals(ComicTextSelection.HandleAnchor(0.65, 0.10, knobBelow = false), vStart.rounded())
        assertEquals(ComicTextSelection.HandleAnchor(0.53, 0.40, knobBelow = true), vEnd.rounded())
    }

    private fun Double.r() = Math.round(this * 1_000) / 1_000.0
    private fun ComicTextSelection.HandleAnchor.rounded() = copy(x = x.r(), y = y.r())
    private fun ComicUnitRect.rounded() = ComicUnitRect(x.r(), y.r(), width.r(), height.r())
}
