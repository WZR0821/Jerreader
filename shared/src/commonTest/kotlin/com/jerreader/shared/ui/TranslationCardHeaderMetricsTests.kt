package com.jerreader.shared.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        // 2.6.0: the caption is 12sp on a 16 line: (44 − 16) / 2 = 14 ≥ 6 + 5 + 3.
        assertEquals(16.dp, metrics.captionLineHeight)
        assertTrue(metrics.grabberClearsCaption(gap = 3.dp))
        assertEquals(44.dp, metrics.height)
    }

    /**
     * 2.6.0: the header's text stops growing at
     * [TranslationCardHeaderMetrics.TEXT_SCALE_CAP], so even at the largest
     * size it allows the caption stays clear of the grabber.
     */
    @Test
    fun theCappedTextStaysUnderTheGrabber() {
        val cap = metrics.TEXT_SCALE_CAP
        assertTrue(cap > 1f && cap <= 1.15f)
        assertTrue(metrics.grabberClearsCaption(gap = 1.dp, lineHeight = metrics.captionLineHeight * cap))
    }

    /**
     * 2.6.0: 原文 sits between the caption and 关闭 on a comic's card, in the
     * header's 44. On every comic card the centred grabber stays clear of it,
     * the capsule fits its target, and the caption keeps room for the
     * direction's 日→中.
     */
    @Test
    fun theSourceToggleLeavesTheGrabberAndTheCaptionRoom() {
        assertTrue(metrics.sourceToggleHeight <= metrics.buttonHitSize)
        assertTrue(metrics.sourceToggleMaxWidth >= metrics.buttonHitSize)
        // 原文 at the capped size: 2 × 12 × cap, the chevron and its gap, both sides.
        val widest = (24f * metrics.TEXT_SCALE_CAP).dp + 2.dp + 9.dp + metrics.sourceTogglePadding * 2
        assertTrue(widest <= metrics.sourceToggleMaxWidth, "widest=$widest")
        var checked = 0
        for (width in metrics.narrowestComicCard.value.toInt()..1200) {
            assertTrue(metrics.grabberClearsSourceToggle(width.dp, gap = 4.dp), "cardWidth=$width")
            assertTrue(metrics.comicCaptionSpan(width.dp) >= 60.dp, "cardWidth=$width")
            checked += 1
        }
        assertTrue(checked > 900, "swept only $checked widths")
    }

    /**
     * 2.6.1: a book's card has 原文 too, and the side card beside a vertical
     * column (144 to 220) cannot hold it: its caption was cut to 「日…」 and
     * the capsule covered the grabber. From the least width up the header
     * holds it with the grabber clear and the caption's 60; below it 原文 is
     * in 更多. Every comic card is wide enough, every side card is not.
     */
    @Test
    fun onlyACardWideEnoughHoldsTheSourceToggleInItsHeader() {
        val least = metrics.sourceToggleLeastCardWidth
        for (width in least.value.toInt()..1200) {
            assertTrue(metrics.headerHoldsSourceToggle(width.dp), "cardWidth=$width")
            assertTrue(metrics.grabberClearsSourceToggle(width.dp, gap = 4.dp), "cardWidth=$width")
            assertTrue(metrics.comicCaptionSpan(width.dp) >= 60.dp, "cardWidth=$width")
        }
        for (width in metrics.narrowestCard.value.toInt() until least.value.toInt()) {
            assertFalse(metrics.headerHoldsSourceToggle(width.dp), "cardWidth=$width")
        }
        // One narrower and the grabber would no longer clear it by 4.
        assertFalse(metrics.grabberClearsSourceToggle(least - 1.dp, gap = 4.dp))
        assertTrue(metrics.narrowestComicCard >= least)
        // A phone's side card is at most 220 (ReaderActivity, iOS overlay).
        assertFalse(metrics.headerHoldsSourceToggle(220.dp))
    }

    /** The band is a wash of the accent: stronger in the dark, and again while the reading is revised. */
    @Test
    fun theBandIsAFaintWashThatDeepensForEditingAndFailure() {
        val light = listOf(metrics.BAND_ALPHA_LIGHT, metrics.BAND_ALPHA_EDITING_LIGHT, metrics.ERROR_BAND_ALPHA_LIGHT)
        val dark = listOf(metrics.BAND_ALPHA_DARK, metrics.BAND_ALPHA_EDITING_DARK, metrics.ERROR_BAND_ALPHA_DARK)
        for ((onLight, onDark) in light.zip(dark)) {
            assertTrue(onLight > 0f && onLight <= 0.15f)
            assertTrue(onDark > onLight && onDark <= 0.15f)
        }
        assertTrue(metrics.BAND_ALPHA_EDITING_LIGHT > metrics.BAND_ALPHA_LIGHT)
        assertTrue(metrics.BAND_ALPHA_EDITING_DARK > metrics.BAND_ALPHA_DARK)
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
