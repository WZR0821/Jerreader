package com.jerreader.android.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.readium.r2.shared.publication.Locator

class ReaderRulerProgressTest {
    private val first = Locator.Locations(position = 1, progression = 0.0, totalProgression = 0.0)

    @Test fun singleIndexCanSeekAndReturnWithoutChangingThePositionTable() {
        val target = ReaderRulerProgress.withinResource(first, 0.62)
        assertEquals(0.62, target.progression!!, 0.00001)
        assertEquals(0.62, target.totalProgression!!, 0.00001)
        assertEquals(0.0, first.progression!!, 0.0)
        assertEquals(first, ReaderRulerProgress.withinResource(target, 0.0))
    }

    @Test fun oneIndexUsesTheReportedPageEvenWhenTheTotalIsMissingOrStillZero() {
        val landed = first.copy(progression = 0.60)
        assertEquals(0.60, ReaderRulerProgress.reported(landed, true)!!, 0.00001)
        assertEquals(0.60, ReaderRulerProgress.reported(landed.copy(totalProgression = null), true)!!, 0.00001)
        assertEquals(0.0, ReaderRulerProgress.reported(first.copy(progression = null), true)!!, 0.0)
    }

    @Test fun otherBooksDoNotUseTheChapterFractionAsBookProgress() {
        val location = first.copy(progression = 0.8, totalProgression = 0.2)
        assertEquals(0.2, ReaderRulerProgress.reported(location, false)!!, 0.00001)
        assertNull(ReaderRulerProgress.reported(location.copy(totalProgression = null), false))
    }
}
