package com.jerreader.android.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.3 §6.6, as iOS `ComicTapArbiter`: an edge tap on a page not zoomed in
 * turns at once (no wait for a double tap, no zoom); a double tap zooms in
 * the middle or on a zoomed page; boxes, 框选模式, selections and zoom keep
 * the pager still; both reading directions turn the right way.
 */
class ComicTapArbiterTest {
    private val width = 400f
    private val edge = ComicTapArbiter.edgeWidth(width, minimumEdgePx = 44f * 2.75f)

    @Test
    fun bothSystemInsetsAreInclusiveBeforeAnyCardIsShown() {
        for (density in listOf(1f, 2.75f, 3f)) {
            val right = width * density
            val inset = 20f * density
            for (x in listOf(0f, inset, right - inset, right)) {
                assertTrue(ComicTapArbiter.isSystemEdge(x, right, density))
            }
            for (x in listOf(inset + 1, right - inset - 1)) {
                assertFalse(ComicTapArbiter.isSystemEdge(x, right, density))
            }
        }
    }

    @Test
    fun theEdgesAreAtLeast44DpOr12PercentWide() {
        assertEquals(121f, edge, 0.001f)
        assertEquals(144f, ComicTapArbiter.edgeWidth(1_200f, minimumEdgePx = 121f), 0.001f)
    }

    @Test
    fun edgeTapsActAtOnceAndOnlyTheMiddleWaitsForADoubleTap() {
        val left = ComicTapArbiter.zone(10f, width, edge, zoomedIn = false)
        val right = ComicTapArbiter.zone(390f, width, edge, zoomedIn = false)
        val middle = ComicTapArbiter.zone(200f, width, edge, zoomedIn = false)
        assertEquals(ComicTapZone.LEFT, left)
        assertEquals(ComicTapZone.RIGHT, right)
        assertEquals(ComicTapZone.MIDDLE, middle)
        assertFalse(ComicTapArbiter.waitsForDoubleTap(left, zoomedIn = false))
        assertFalse(ComicTapArbiter.waitsForDoubleTap(right, zoomedIn = false))
        assertTrue(ComicTapArbiter.waitsForDoubleTap(middle, zoomedIn = false))
    }

    @Test
    fun zoomedInTheEdgesNeitherTurnNorSkipTheDoubleTap() {
        val zone = ComicTapArbiter.zone(10f, width, edge, zoomedIn = true)
        assertEquals(ComicTapZone.MIDDLE, zone)
        assertTrue("a double tap zooms back out", ComicTapArbiter.waitsForDoubleTap(zone, zoomedIn = true))
        assertNull(ComicTapArbiter.turnsForward(zone, rightToLeft = true))
    }

    @Test
    fun bothReadingDirectionsTurnTheRightWay() {
        // Right to left (日漫): the left edge is the next page.
        assertEquals(true, ComicTapArbiter.turnsForward(ComicTapZone.LEFT, rightToLeft = true))
        assertEquals(false, ComicTapArbiter.turnsForward(ComicTapZone.RIGHT, rightToLeft = true))
        // Switched to left to right: the sides swap.
        assertEquals(false, ComicTapArbiter.turnsForward(ComicTapZone.LEFT, rightToLeft = false))
        assertEquals(true, ComicTapArbiter.turnsForward(ComicTapZone.RIGHT, rightToLeft = false))
        assertNull(ComicTapArbiter.turnsForward(ComicTapZone.MIDDLE, rightToLeft = false))
    }

    @Test
    fun boxesSelectionsZoomAndTurnsUnderWayKeepThePagerStill() {
        assertTrue(ComicTapArbiter.pagerScrolls(zoomedIn = false, draggingBox = false, boxMode = false, turnUnderWay = false))
        assertFalse(ComicTapArbiter.pagerScrolls(zoomedIn = true, draggingBox = false, boxMode = false, turnUnderWay = false))
        assertFalse("a box, a long press or a handle", ComicTapArbiter.pagerScrolls(false, true, false, false))
        assertFalse("框选模式", ComicTapArbiter.pagerScrolls(false, false, true, false))
        assertFalse(ComicTapArbiter.pagerScrolls(false, false, false, true))
    }

    @Test
    fun oneFingerPansOnlyAZoomedPageOutsideBoxMode() {
        assertTrue(ComicTapArbiter.panOrZoom(1, zoomedIn = true, boxMode = false, drawingBox = false))
        assertFalse(ComicTapArbiter.panOrZoom(1, zoomedIn = false, boxMode = false, drawingBox = false))
        assertFalse("the finger draws the box", ComicTapArbiter.panOrZoom(1, zoomedIn = true, boxMode = true, drawingBox = false))
        assertTrue("two fingers still zoom", ComicTapArbiter.panOrZoom(2, zoomedIn = false, boxMode = true, drawingBox = false))
        assertFalse(
            "never while a box, a long press or a handle is under the finger",
            ComicTapArbiter.panOrZoom(2, zoomedIn = true, boxMode = false, drawingBox = true)
        )
    }
}
