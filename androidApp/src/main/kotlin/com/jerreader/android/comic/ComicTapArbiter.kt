package com.jerreader.android.comic

import com.jerreader.shared.library.ReaderTapArbitration

/**
 * Which gesture a touch on a comic page is (2.2.3 §6.6), as iOS
 * `ComicTapArbiter` in ComicReaderHost.swift: on a page not zoomed in, a tap
 * in either edge turns the page at once and never waits to see whether a
 * second tap follows; a double tap zooms only in the middle of the page or
 * on a page already zoomed in (where the edges do not turn pages). A box
 * being dragged, 框选模式 and a zoomed page keep the pager still.
 */
internal object ComicTapArbiter {
    // A protected touch is not a middle tap: it must not trigger OCR or toggle the bars.
    fun isSystemEdge(x: Float, width: Float, density: Float): Boolean {
        val inset = ReaderTapArbitration.SYSTEM_EDGE.toFloat() * density
        return x <= inset || x >= width - inset
    }

    /**
     * Edges at least 44 dp wide, or 12% of the page: the number is
     * [ReaderTapArbitration.edgeWidth] for the comic (2.10.0, one place for every reader),
     * worked in dp and given back in pixels. [minimumEdgePx] is 44 dp in pixels.
     */
    fun edgeWidth(pageWidth: Float, minimumEdgePx: Float): Float {
        val pixelsPerDp = (minimumEdgePx / COMIC_MINIMUM_EDGE_DP).toDouble().takeIf { it > 0.0 } ?: return pageWidth * 0.12f
        return (ReaderTapArbitration.edgeWidth(ReaderTapArbitration.Surface.COMIC, pageWidth / pixelsPerDp) * pixelsPerDp).toFloat()
    }

    private const val COMIC_MINIMUM_EDGE_DP = 44f

    fun zone(x: Float, pageWidth: Float, edgeWidth: Float, zoomedIn: Boolean): ComicTapZone = when {
        zoomedIn -> ComicTapZone.MIDDLE
        x <= edgeWidth -> ComicTapZone.LEFT
        x >= pageWidth - edgeWidth -> ComicTapZone.RIGHT
        else -> ComicTapZone.MIDDLE
    }

    /**
     * Whether a tap in [zone] first waits for the double-tap timeout: only
     * where a double tap does something. An edge tap on a page not zoomed in
     * acts at once, so two quick edge taps turn two pages.
     */
    fun waitsForDoubleTap(zone: ComicTapZone, zoomedIn: Boolean): Boolean =
        zoomedIn || zone == ComicTapZone.MIDDLE

    /**
     * Whether an edge tap turns forward (true), back (false), or is not a
     * turn at all (null, the middle). Right to left, the left edge is the
     * next page; left to right, the right edge is.
     */
    fun turnsForward(zone: ComicTapZone, rightToLeft: Boolean): Boolean? = when (zone) {
        ComicTapZone.LEFT -> rightToLeft
        ComicTapZone.RIGHT -> !rightToLeft
        ComicTapZone.MIDDLE -> null
    }

    /** Whether a swipe may turn the page now. */
    fun pagerScrolls(zoomedIn: Boolean, draggingBox: Boolean, boxMode: Boolean, turnUnderWay: Boolean): Boolean =
        !zoomedIn && !draggingBox && !boxMode && !turnUnderWay

    /**
     * Whether one finger moving on the page pans it: only zoomed in, and not
     * in 框选模式, where that finger draws the box. Two fingers always zoom.
     */
    fun panOrZoom(pressedPointers: Int, zoomedIn: Boolean, boxMode: Boolean, drawingBox: Boolean): Boolean =
        !drawingBox && (pressedPointers >= 2 || (zoomedIn && !boxMode))
}
