package com.jerreader.android.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.10.0 W4b: the action row is the long press window's only, and handles keep a window the reader dragged. */
class ReaderWindowControlsTest {
    @Test
    fun theActionRowIsOnlyForAWindowALongPressOpened() {
        assertTrue(ReaderWindowActionRowMetrics.isOffered(ReaderWindowTrigger.SELECTION))
        assertFalse(ReaderWindowActionRowMetrics.isOffered(ReaderWindowTrigger.TAP))
        assertEquals(44, ReaderWindowActionRowMetrics.HEIGHT_DP)
    }

    @Test
    fun aSelectionFollowingASelectionKeepsTheDraggedPlace() {
        assertTrue(ReaderWindowFollow.keepsManualPosition(ReaderWindowTrigger.SELECTION, ReaderWindowTrigger.SELECTION))
    }

    @Test
    fun anythingElseGoesBackToTheComputedPlace() {
        assertFalse(ReaderWindowFollow.keepsManualPosition(null, ReaderWindowTrigger.SELECTION))
        assertFalse(ReaderWindowFollow.keepsManualPosition(ReaderWindowTrigger.TAP, ReaderWindowTrigger.SELECTION))
        assertFalse(ReaderWindowFollow.keepsManualPosition(ReaderWindowTrigger.SELECTION, ReaderWindowTrigger.TAP))
        assertFalse(ReaderWindowFollow.keepsManualPosition(ReaderWindowTrigger.TAP, ReaderWindowTrigger.TAP))
    }
}
