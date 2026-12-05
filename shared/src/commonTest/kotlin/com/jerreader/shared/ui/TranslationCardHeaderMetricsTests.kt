package com.jerreader.shared.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The 2.2.3 header: 更多 on the left, 关闭 on the right, a centred grabber
 * between them. The header places its pieces by these numbers, so they have
 * to hold on their own: the buttons are real touch targets, they never meet,
 * and on every card from the narrowest up the grabber stays clear of both
 * with a drag zone around it.
 */
class TranslationCardHeaderMetricsTests {

    private val metrics = TranslationCardHeaderMetrics

    /** The side card beside a vertical column through a tablet's top banner. */
    private val cardWidths: List<Int> = (metrics.narrowestCard.value.toInt()..1200).toList()

    @Test
    fun theButtonsAreRealTouchTargets() {
        assertTrue(metrics.buttonHitSize >= 44.dp)
        assertTrue(metrics.height >= metrics.buttonHitSize, "the header must hold a whole target")
        assertTrue(metrics.buttonCircle < metrics.buttonHitSize)
        assertTrue(metrics.buttonGlyph < metrics.buttonCircle)
    }

    @Test
    fun theButtonsNeverMeet() {
        for (width in cardWidths) {
            assertTrue(metrics.dragSpan(width.dp) > 0.dp, "cardWidth=$width")
        }
    }

    @Test
    fun theGrabberClearsBothButtonsOnEveryCard() {
        var checked = 0
        for (width in cardWidths) {
            assertTrue(
                metrics.grabberClearsButtons(width.dp, gap = 8.dp),
                "cardWidth=$width dragSpan=${metrics.dragSpan(width.dp)}"
            )
            checked += 1
        }
        assertTrue(checked > 1_000, "swept only $checked widths")
    }

    /** The narrowest card is the one that decides: 144 − 2×2 − 2×44 = 52 for a 36 grabber. */
    @Test
    fun theNarrowestCardStillLeavesADragZone() {
        assertEquals(52.dp, metrics.dragSpan(metrics.narrowestCard))
        assertTrue(metrics.grabberClearsButtons(metrics.narrowestCard))
    }

    @Test
    fun theDragZoneGrowsWithTheCard() {
        for ((narrower, wider) in cardWidths.zipWithNext()) {
            assertTrue(metrics.dragSpan(wider.dp) > metrics.dragSpan(narrower.dp), "cardWidth=$narrower→$wider")
        }
    }

    /**
     * 2.5.0: the caption sits between the buttons on every card, the
     * narrowest included, and the grabber at the top stays above its line
     * with room to spare, so the header keeps its 44dp.
     */
    @Test
    fun theCaptionFitsBetweenTheButtonsUnderTheGrabber() {
        for (width in cardWidths) {
            assertTrue(metrics.captionSpan(width.dp) > 0.dp, "cardWidth=$width")
        }
        assertEquals(44.dp, metrics.captionSpan(metrics.narrowestCard))
        assertTrue(metrics.grabberClearsCaption(gap = 4.dp))
        assertEquals(44.dp, metrics.height)
    }

    @Test
    fun theGrabberIsAPillThatShowsOnBothPapers() {
        assertEquals(36.dp, metrics.grabberWidth)
        assertEquals(5.dp, metrics.grabberHeight)
        assertTrue(metrics.grabberHeight < metrics.height)
        assertTrue(metrics.GRABBER_LIGHT_ALPHA > 0f && metrics.GRABBER_LIGHT_ALPHA < 1f)
        assertTrue(metrics.GRABBER_DARK_ALPHA > metrics.GRABBER_LIGHT_ALPHA && metrics.GRABBER_DARK_ALPHA < 1f)
        assertTrue(metrics.BUTTON_PRESSED_WASH_ALPHA > metrics.BUTTON_WASH_ALPHA)
    }
}
