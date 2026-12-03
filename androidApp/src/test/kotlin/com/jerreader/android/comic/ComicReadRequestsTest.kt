package com.jerreader.android.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.3 §4.3: only the latest request, on the page it was made on, may show
 * a result, its 正在识字… or its located lines; a late one clears nothing a
 * newer one put up. §4.1: the timing line names the steps, never the text.
 */
class ComicReadRequestsTest {
    @Test
    fun aSecondTapMakesTheFirstOneStale() {
        val requests = ComicReadRequests("book")
        val first = requests.begin(page = 3, kind = ComicReadRequests.Kind.TAP, touchedAtNanos = 0)
        assertTrue(requests.isCurrent(first, page = 3))

        val second = requests.begin(page = 3, kind = ComicReadRequests.Kind.TAP, touchedAtNanos = 1)
        assertTrue("numbered in order", second.serial > first.serial)
        assertFalse("the first tap's late result shows nothing", requests.isCurrent(first, page = 3))
        assertTrue(requests.isCurrent(second, page = 3))
        assertFalse("ending the old one changes nothing", requests.finish(first))
        assertEquals(second, requests.current)
    }

    @Test
    fun turningThePageOrDroppingTheRequestMakesItStale() {
        val requests = ComicReadRequests("book")
        val tap = requests.begin(page = 3, kind = ComicReadRequests.Kind.TAP, touchedAtNanos = 0)
        assertFalse("another page is on screen", requests.isCurrent(tap, page = 4))

        assertEquals(tap, requests.invalidate())
        assertFalse("closed card, 取消 or leaving", requests.isCurrent(tap, page = 3))
        assertNull(requests.current)
        assertNull("nothing left to drop", requests.invalidate())
    }

    @Test
    fun aRequestOfAnotherBookIsNeverCurrent() {
        val requests = ComicReadRequests("book")
        val tap = requests.begin(page = 0, kind = ComicReadRequests.Kind.BOX, touchedAtNanos = 0)
        assertFalse(requests.isCurrent(tap.copy(bookId = "other"), page = 0))
    }

    @Test
    fun finishingEndsOnlyTheCurrentRequest() {
        val requests = ComicReadRequests("book")
        val tap = requests.begin(page = 0, kind = ComicReadRequests.Kind.TAP, touchedAtNanos = 0)
        assertTrue(requests.finish(tap))
        assertNull(requests.current)
        assertFalse("once only", requests.finish(tap))
    }

    @Test
    fun aLateRequestDoesNotClearTheNewerIndicator() {
        val requests = ComicReadRequests("book")
        val old = requests.begin(page = 1, kind = ComicReadRequests.Kind.TAP, touchedAtNanos = 0)
        val new = requests.begin(page = 1, kind = ComicReadRequests.Kind.TAP, touchedAtNanos = 0)
        // 正在识字… is up for the new request; the old one ends late.
        assertEquals(new.serial, ComicReadRequests.clearing(new.serial, old))
        assertNull("its own request ending takes it away", ComicReadRequests.clearing(new.serial, new))
        assertNull(ComicReadRequests.clearing(null, old))
    }

    @Test
    fun theTimingLineCountsFromTheTouchAndCarriesNoText() {
        var now = 5_000_000_000L
        val trace = ComicTapTrace(
            serial = 7,
            page = 11,
            kind = ComicReadRequests.Kind.TAP,
            touchedAtNanos = now,
            prescanOn = true,
            clock = { now }
        )
        now += 12_000_000
        trace.mark(ComicTapTrace.Stage.BITMAP)
        trace.pageCached = false
        now += 300_000_000
        trace.mark(ComicTapTrace.Stage.ANALYSIS)
        now += 8_000_000
        trace.mark(ComicTapTrace.Stage.LOCATED)
        trace.located = true
        trace.blockCached = false
        trace.mark(ComicTapTrace.Stage.OCR_START)
        now += 1_200_000_000
        trace.mark(ComicTapTrace.Stage.OCR_END)
        now += 3_000_000
        trace.mark(ComicTapTrace.Stage.EDITABLE)
        assertEquals("a stage keeps its first time", 1_523L, trace.mark(ComicTapTrace.Stage.EDITABLE, now + 999_000_000))

        val line = trace.line("found")
        assertEquals(
            "serial=7 kind=tap page=12 prescan=on pageCached=no blockCached=no located=yes quick=skipped " +
                "outcome=found touch=0 bitmap=12 analysis=312 geometry=320 ocrStart=320 ocrEnd=1520 editable=1523",
            line
        )

        now += 1_000_000_000
        assertEquals(
            "serial=7 page=12 translation=done translated=2523 sinceEditable=1000",
            trace.translationLine("done", trace.millis(ComicTapTrace.Stage.EDITABLE))
        )
    }

    @Test
    fun aQuickReadIsNamedInTheLine() {
        var now = 0L
        val trace = ComicTapTrace(1, 0, ComicReadRequests.Kind.TAP, 0, prescanOn = false, clock = { now })
        now = 40_000_000
        trace.mark(ComicTapTrace.Stage.QUICK)
        trace.quickRead = true
        assertTrue(trace.line("found").contains("quick=hit"))
        assertTrue(trace.line("found").contains("quickRead=40"))
        assertTrue(trace.line("found").contains("prescan=off"))
    }
}
