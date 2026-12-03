package com.jerreader.android.comic

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.2 §6.4: turning 预扫 off stops the background reading and clears the
 * markers at once, and a reading that comes back late draws nothing. The
 * reader here is a fake whose OCR finishes only when the test says so.
 */
class ComicPrescanTest {
    private val balloonA = ComicUnitRect(0.10, 0.10, 0.20, 0.10)
    private val balloonB = ComicUnitRect(0.50, 0.50, 0.20, 0.10)
    private val noMarkers = emptyMap<Int, List<ComicUnitRect>>()

    /**
     * Its OCR waits for [finishScan] and cannot be cancelled, like a crop ML
     * Kit is already reading: a cancelled round still comes back, late, and
     * returns normally, as `MangaPageTextReader.scanEnclosedText` does. What
     * it read is cached ([known]) either way.
     */
    private class FakeReader : ComicPrescan.Worker {
        val geometry = mutableListOf<Int>()
        val scans = mutableListOf<Int>()
        val read = mutableMapOf<Int, List<ComicUnitRect>>()
        val known = mutableMapOf<Int, List<ComicUnitRect>>()
        private val waiting = mutableListOf<Continuation<Unit>>()

        override suspend fun prepareGeometry(page: Int): Boolean {
            geometry += page
            return true
        }

        override suspend fun scanText(page: Int) {
            scans += page
            suspendCoroutine<Unit> { waiting += it }
            known[page] = read[page].orEmpty()
        }

        override fun markerBounds(page: Int): List<ComicUnitRect> = known[page].orEmpty()

        /** Lets the [index]th scan started so far come back. */
        fun finishScan(index: Int) = waiting[index].resume(Unit)
    }

    private class Harness(scope: CoroutineScope, initiallyEnabled: Boolean) {
        val reader = FakeReader()
        var enabled = initiallyEnabled
        var markers: Map<Int, List<ComicUnitRect>> = emptyMap()
        var publishes = 0
        val prescan = ComicPrescan(
            scope = scope,
            worker = reader,
            isEnabled = { enabled },
            markers = { markers },
            publish = {
                markers = it
                publishes += 1
            },
            settleDelayMillis = 0
        )

        /** As `ComicReaderSession.changePrescans`: the setting first, then the rounds. */
        fun switch(value: Boolean, currentPage: Int) {
            enabled = value
            prescan.enabledChanged(value, currentPage)
        }
    }

    /** Rounds run on the test's thread but outside its job, so one left waiting does not hold the test open. */
    private fun withRounds(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        val rounds = CoroutineScope(coroutineContext.minusKey(Job) + Job())
        try {
            block(rounds)
        } finally {
            rounds.cancel()
        }
    }

    private suspend fun settle() = repeat(20) { yield() }

    @Test
    fun turningPrescanOffWhileAPageIsReadClearsTheMarkersAndDropsTheLateResult() = withRounds { rounds ->
        val h = Harness(rounds, initiallyEnabled = true)
        h.reader.read[0] = listOf(balloonA)
        h.prescan.pageSettled(0)
        settle()
        h.reader.finishScan(0)
        settle()
        assertEquals("the first markers are up", mapOf(0 to listOf(balloonA)), h.markers)

        h.reader.read[1] = listOf(balloonB)
        h.prescan.pageSettled(1)
        settle()
        assertEquals("page 1 is being read", listOf(0, 1), h.reader.scans)

        h.switch(false, currentPage = 1)
        assertEquals("the markers go at once", noMarkers, h.markers)
        val publishesWhenOff = h.publishes
        settle()
        assertEquals("the edge-tap geometry is still prepared", listOf(0, 1, 1), h.reader.geometry)

        h.reader.finishScan(1)
        settle()
        assertEquals("the reader cached the late result", listOf(balloonB), h.reader.known[1])
        assertEquals("but nothing is drawn", noMarkers, h.markers)
        assertEquals("nor published", publishesWhenOff, h.publishes)
        assertEquals("and no new reading started", listOf(0, 1), h.reader.scans)
    }

    @Test
    fun quicklyOffAndOnPublishesOnlyTheNewRound() = withRounds { rounds ->
        val h = Harness(rounds, initiallyEnabled = true)
        h.reader.read[0] = listOf(balloonA)
        h.prescan.pageSettled(0)
        settle()
        h.switch(false, currentPage = 0)
        h.switch(true, currentPage = 0)
        settle()
        assertEquals("the page is read again", listOf(0, 0), h.reader.scans)

        val before = h.publishes
        h.reader.finishScan(0)
        settle()
        assertEquals("the old round's late result publishes nothing", before, h.publishes)
        assertEquals(noMarkers, h.markers)

        h.reader.finishScan(1)
        settle()
        assertEquals("the new round marks the page", mapOf(0 to listOf(balloonA)), h.markers)
    }

    @Test
    fun aRoundForAPageLeftBehindDrawsNothingEvenAfterComingBack() = withRounds { rounds ->
        val h = Harness(rounds, initiallyEnabled = true)
        h.reader.read[0] = listOf(balloonA)
        h.reader.read[1] = listOf(balloonB)
        h.prescan.pageSettled(0)
        settle()
        h.prescan.pageSettled(1)
        settle()
        h.reader.finishScan(0)
        settle()
        assertNull("page 0's late result, while page 1 is on screen", h.markers[0])

        h.prescan.pageSettled(0)
        settle()
        h.reader.finishScan(1)
        settle()
        assertNull("page 1's late result, after coming back to page 0", h.markers[1])
        assertNull(h.markers[0])

        h.reader.finishScan(2)
        settle()
        assertEquals("page 0 marked by its own round", mapOf(0 to listOf(balloonA)), h.markers)
        assertEquals(listOf(0, 1, 0), h.reader.scans)
    }

    @Test
    fun withPrescanOffTheGeometryIsReadyAndATapLeavesNoMarker() = withRounds { rounds ->
        val h = Harness(rounds, initiallyEnabled = false)
        h.prescan.pageSettled(0)
        settle()
        assertEquals("an edge tap can find the balloons", listOf(0), h.reader.geometry)
        assertTrue("nothing is read in the background", h.reader.scans.isEmpty())

        // A tap read a balloon, which the reader caches; then 这不是字 or
        // 显示标记 refreshed the page's markers.
        h.reader.known[0] = listOf(balloonA)
        h.prescan.refresh(0)
        assertEquals(noMarkers, h.markers)

        // What the page draws needs both switches, as on iOS.
        assertEquals(emptyList<ComicUnitRect>(), ComicPrescan.markersToDraw(false, true, listOf(balloonA)))
        assertEquals(emptyList<ComicUnitRect>(), ComicPrescan.markersToDraw(true, false, listOf(balloonA)))
        assertEquals(emptyList<ComicUnitRect>(), ComicPrescan.markersToDraw(true, true, null))
        assertEquals(listOf(balloonA), ComicPrescan.markersToDraw(true, true, listOf(balloonA)))

        // Turned on, the page is read and marked.
        h.reader.read[0] = listOf(balloonA, balloonB)
        h.switch(true, currentPage = 0)
        settle()
        h.reader.finishScan(0)
        settle()
        assertEquals(mapOf(0 to listOf(balloonA, balloonB)), h.markers)
    }
}
