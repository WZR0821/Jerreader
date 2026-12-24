package com.jerreader.android.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPaperTurnTest {
    @Test fun returningToTheStartingPointCancelsEvenWithResidualSpeed() {
        for (forward in listOf(true, false)) {
            assertFalse(ReaderPaperTurnPolicy.commits(0f, 900f, 400f, forward))
            assertFalse(ReaderPaperTurnPolicy.commits(-2f, 0f, 400f, forward))
            assertFalse(ReaderPaperTurnPolicy.commits(200f, -850f, 400f, forward))
            assertTrue(ReaderPaperTurnPolicy.commits(200f, 0f, 400f, forward))
        }
    }

    @Test fun aFlickMustTravelFarEnoughAndAReversedDragNeverRollsPastFlat() {
        assertFalse(ReaderPaperTurnPolicy.commits(17f, 850f, 400f, true))
        assertTrue(ReaderPaperTurnPolicy.commits(18f, 850f, 400f, true))
        assertEquals(0f, ReaderPaperTurnPolicy.share(-20f, 400f), 0f)
        assertEquals(1f, ReaderPaperTurnPolicy.share(600f, 400f), 0f)
        assertEquals(0f, ReaderPaperTurnPolicy.share(20f, 0f), 0f)
    }

    @Test fun aSnapshotBelongsToOnePageOfOneChapterAtOneWindowSize() {
        for (x in listOf(0, 1200, -1200)) {
            val start = ReaderPaperTurn.Place("chapter1.xhtml", x, 1200, 1920)
            assertTrue(start.matches(start.copy(x = x + 1)))
            assertTrue(start.matches(start.copy(x = x - 1)))
            assertFalse(start.matches(start.copy(x = x + 1200)))
            assertFalse(start.matches(start.copy(url = "chapter2.xhtml")))
            assertFalse(start.matches(start.copy(width = 1920, height = 1200)))
            assertFalse(start.matches(null))
        }
    }
}
