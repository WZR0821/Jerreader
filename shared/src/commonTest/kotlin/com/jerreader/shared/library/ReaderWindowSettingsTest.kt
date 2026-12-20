package com.jerreader.shared.library

import com.jerreader.shared.translation.TranslationPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 2.10.0 SPEC 2.3 and 2.4: the window's two settings and the throw that
 * closes it. The numbers are the iOS ones (`ReaderWindowInteractionTests`).
 */
class ReaderWindowSettingsTest {
    private val tolerance = 1e-9

    @Test
    fun theKeysAreTheOnesBothEndsStoreUnder() {
        assertEquals("reader.window.opacity", ReaderWindowSettings.OPACITY_KEY)
        assertEquals("reader.window.outsideTap", ReaderWindowSettings.OUTSIDE_TAP_KEY)
    }

    @Test
    fun withBlurTheDefaultIsAQuarterAndTheRangeIsAll() {
        assertEquals(0.25, ReaderWindowSettings.resolvedOpacity(null, hasBlur = true), tolerance)
        assertEquals(0.0..1.0, ReaderWindowSettings.range(hasBlur = true))
        assertEquals(0.0, ReaderWindowSettings.resolvedOpacity(0.0, hasBlur = true), tolerance)
        assertEquals(1.0, ReaderWindowSettings.resolvedOpacity(1.0, hasBlur = true), tolerance)
        assertEquals(0.6, ReaderWindowSettings.resolvedOpacity(0.6, hasBlur = true), tolerance)
    }

    @Test
    fun withoutBlurTheDefaultIs92AndZeroIsAllowed() {
        assertEquals(0.92, ReaderWindowSettings.resolvedOpacity(null, hasBlur = false), tolerance)
        assertEquals(0.0..1.0, ReaderWindowSettings.range(hasBlur = false))
        assertEquals(0.0, ReaderWindowSettings.resolvedOpacity(0.0, hasBlur = false), tolerance)
        assertEquals(0.39, ReaderWindowSettings.resolvedOpacity(0.39, hasBlur = false), tolerance)
        assertEquals(0.4, ReaderWindowSettings.resolvedOpacity(0.4, hasBlur = false), tolerance)
        assertEquals(1.0, ReaderWindowSettings.resolvedOpacity(1.5, hasBlur = false), tolerance)
    }

    @Test
    fun aNumberThatIsNotOneFallsBackToTheDefault() {
        assertEquals(0.25, ReaderWindowSettings.resolvedOpacity(Double.NaN, hasBlur = true), tolerance)
        assertEquals(0.92, ReaderWindowSettings.resolvedOpacity(Double.POSITIVE_INFINITY, hasBlur = false), tolerance)
    }

    @Test
    fun theSliderMovesInOnePercentSteps() {
        // Compose counts the steps between the ends: 0..1 in 5% is 20 intervals, 19 steps.
        assertEquals(99, ReaderWindowSettings.sliderSteps(hasBlur = true))
        assertEquals(99, ReaderWindowSettings.sliderSteps(hasBlur = false))
    }

    @Test
    fun aTapAwayFromTheWindowOnlyClosesItUnlessTheSettingSaysOtherwise() {
        assertEquals(
            ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY,
            TranslationPreferences().windowOutsideTap
        )
        assertEquals(null, TranslationPreferences().windowOpacity)
        assertEquals(ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY, ReaderWindowSettings.resolvedOutsideTap(null))
        assertEquals(ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY, ReaderWindowSettings.resolvedOutsideTap("nonsense"))
        assertEquals(ReaderTapArbitration.OutsideTapSetting.LOOKUP_NEW, ReaderWindowSettings.resolvedOutsideTap("lookupNew"))
        assertEquals(ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY, ReaderWindowSettings.resolvedOutsideTap("closeOnly"))
    }

    @Test
    fun theChoicesAreNamedAsOnIOSAndStoreTheFixtureWords() {
        assertEquals(
            listOf("closeOnly", "lookupNew"),
            ReaderWindowSettings.outsideTapChoices.map { it.raw }
        )
        assertEquals("只关闭", ReaderWindowSettings.outsideTapTitle(ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY))
        assertEquals("直接查新的", ReaderWindowSettings.outsideTapTitle(ReaderTapArbitration.OutsideTapSetting.LOOKUP_NEW))
    }

    // MARK: Throwing the window away

    private fun dismisses(
        dragX: Double = 0.0,
        dragY: Double = 0.0,
        velocityX: Double = 0.0,
        velocityY: Double = 0.0,
        width: Double = 320.0,
        height: Double = 200.0
    ) = ReaderWindowDismissal.shouldDismiss(dragX, dragY, velocityX, velocityY, width, height)

    @Test
    fun aDragOfFortyPercentOfTheWidthOrHeightIsNotYetEnoughButMoreIs() {
        assertFalse(dismisses(dragX = 128.0), "exactly 40% of 320")
        assertTrue(dismisses(dragX = 128.5))
        assertTrue(dismisses(dragX = -128.5))
        assertFalse(dismisses(dragY = 80.0), "exactly 40% of 200")
        assertTrue(dismisses(dragY = 81.0))
        assertTrue(dismisses(dragY = -81.0))
    }

    @Test
    fun aReleaseAt900DpPerSecondOrMoreIsAThrow() {
        assertFalse(dismisses(velocityY = 899.0))
        assertTrue(dismisses(velocityY = 900.0))
        assertTrue(dismisses(velocityX = -900.0))
        // The speed is the length of the velocity, so two slower components can add up to a throw.
        assertTrue(dismisses(velocityX = 700.0, velocityY = 700.0))
        assertFalse(dismisses(velocityX = 600.0, velocityY = 600.0))
    }

    @Test
    fun aSmallSlowMoveDoesNotCloseTheWindow() {
        assertFalse(dismisses(dragX = 20.0, dragY = -15.0, velocityX = 100.0, velocityY = 80.0))
    }

    @Test
    fun theThresholdsAreTheOnesInTheSpec() {
        assertEquals(900.0, ReaderWindowDismissal.MINIMUM_VELOCITY, tolerance)
        assertEquals(0.4, ReaderWindowDismissal.DISTANCE_FRACTION, tolerance)
    }

    @Test fun paperBanksRemainIndependentWhenBlurChanges() {
        val migrated = ReaderPaper.initial(true, 1, 0.37)
        assertEquals(37, migrated.percent(true))
        val off = migrated.copy(level = 0)
        assertEquals(92, off.percent(true))
        val clear = off.changed(true, 0)
        assertEquals(0, clear.percent(true))
        assertEquals(37, clear.copy(level = 3).percent(true))
        assertEquals(37, ReaderPaper.initial(false, 2, 0.37).percent(false))
        assertEquals(92, ReaderPaper.initial(false, 2, null).percent(false))
    }
}
