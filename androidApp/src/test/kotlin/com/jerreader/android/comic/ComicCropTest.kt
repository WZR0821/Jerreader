package com.jerreader.android.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ComicCropTest {
    @Test fun boxGrowsFifteenPercentOnEverySideAndStaysOnThePage() {
        // 0.2..0.4 across, 0.5..0.7 down on a 1000 x 2000 page: 0.03 and 0.03 more.
        val box = ComicCrop.box(ComicUnitRect(0.2, 0.5, 0.2, 0.2), 1000, 2000)!!
        assertEquals(170.0, box.left.toDouble(), 1.0)
        assertEquals(940.0, box.top.toDouble(), 1.0)
        assertEquals(430.0, box.right.toDouble(), 1.0)
        assertEquals(1460.0, box.bottom.toDouble(), 1.0)
        val corner = ComicCrop.box(ComicUnitRect(0.0, 0.9, 0.2, 0.1), 1000, 2000)!!
        assertEquals(0, corner.left)
        assertEquals(2000, corner.bottom)
        assertEquals(230.0, corner.right.toDouble(), 1.0)
    }

    @Test fun aSliverGivesNoCrop() {
        assertNull(ComicCrop.box(ComicUnitRect(0.5, 0.5, 0.0, 0.0), 1000, 1000))
        assertNull(ComicCrop.box(ComicUnitRect(0.5, 0.5, 0.2, 0.2), 0, 100))
    }

    @Test fun theLongSideIsBroughtDownTo640() {
        assertEquals(300 to 200, ComicCrop.storedSize(300, 200))
        assertEquals(640 to 320, ComicCrop.storedSize(1280, 640))
        assertEquals(320 to 640, ComicCrop.storedSize(500, 1000))
        assertEquals(640 to 1, ComicCrop.storedSize(6400, 5))
    }

    @Test fun regionJsonRoundTrips() {
        val region = ComicUnitRect(0.12, 0.3, 0.1, 0.25)
        assertEquals(region, ComicCrop.region(ComicCrop.regionJson(region)))
        assertNull(ComicCrop.region("not json"))
        assertNotNull(ComicCrop.region("""{"x":0,"y":0,"w":1,"h":1}"""))
    }
}
