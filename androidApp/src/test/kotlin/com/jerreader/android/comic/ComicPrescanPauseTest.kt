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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.3 §4.2: a tap comes first. While it is read, the page's background
 * reading stops (what it read stays cached and its late result draws
 * nothing); as soon as the tap's reading ends the page is read again at
 * once, without the settling delay. An older tap ending while a newer one
 * reads changes nothing.
 */
class ComicPrescanPauseTest {
    private val balloon = ComicUnitRect(0.10, 0.10, 0.20, 0.10)

    /** OCR that finishes only when the test says so and is not cancellable, like a crop ML Kit is reading. */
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

        fun finishScan(index: Int) = waiting[index].resume(Unit)
    }

    private class Harness(scope: CoroutineScope, settleDelayMillis: Long) {
        val reader = FakeReader()
        var markers: Map<Int, List<ComicUnitRect>> = emptyMap()
        var publishes = 0
        val prescan = ComicPrescan(
            scope = scope,
            worker = reader,
            isEnabled = { true },
            markers = { markers },
            publish = {
                markers = it
                publishes += 1
            },
            settleDelayMillis = settleDelayMillis
        )
    }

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
    fun aTapStopsThePagesReadingAndItsLateResultDrawsNothing() = withRounds { rounds ->
        val h = Harness(rounds, settleDelayMillis = 0)
        h.reader.read[0] = listOf(balloon)
        h.prescan.pageSettled(0)
        settle()
        assertEquals("the page is being read", listOf(0), h.reader.scans)

        h.prescan.pauseForTap(page = 0, token = 1)
        assertTrue(h.prescan.isPaused)
        val before = h.publishes
        h.reader.finishScan(0)
        settle()
        assertEquals("what it read is cached", listOf(balloon), h.reader.known[0])
        assertEquals("but the stopped round marks nothing", before, h.publishes)

        h.prescan.resumeAfterTap(token = 1)
        assertFalse(h.prescan.isPaused)
        settle()
        assertEquals("read again as soon as the tap ends", listOf(0, 0), h.reader.scans)
        h.reader.finishScan(1)
        settle()
        assertEquals(mapOf(0 to listOf(balloon)), h.markers)
    }

    @Test
    fun theReadingStartsAgainAtOnceWithoutTheSettlingDelay() = withRounds { rounds ->
        // A settling delay the test never waits out: only a restart without it reads.
        val h = Harness(rounds, settleDelayMillis = 60_000)
        h.prescan.pageSettled(0)
        settle()
        assertTrue("still settling", h.reader.geometry.isEmpty())

        h.prescan.pauseForTap(page = 0, token = 5)
        h.prescan.resumeAfterTap(token = 5)
        settle()
        assertEquals(listOf(0), h.reader.geometry)
        assertEquals(listOf(0), h.reader.scans)
    }

    @Test
    fun aRoundPreparingThePageWhileATapIsReadDoesNotStartReading() = withRounds { rounds ->
        val h = Harness(rounds, settleDelayMillis = 0)
        h.prescan.pauseForTap(page = 0, token = 1)
        h.prescan.pageSettled(0)
        settle()
        assertEquals("the geometry for edge taps is prepared", listOf(0), h.reader.geometry)
        assertTrue("but nothing is read while the tap is", h.reader.scans.isEmpty())

        h.prescan.resumeAfterTap(token = 1)
        settle()
        assertEquals(listOf(0), h.reader.scans)
    }

    @Test
    fun anOlderTapEndingWhileANewerOneReadsChangesNothing() = withRounds { rounds ->
        val h = Harness(rounds, settleDelayMillis = 0)
        h.prescan.pageSettled(0)
        settle()
        h.prescan.pauseForTap(page = 0, token = 1)
        h.prescan.pauseForTap(page = 0, token = 2)
        h.prescan.resumeAfterTap(token = 1)
        settle()
        assertTrue("the newer tap still holds the page", h.prescan.isPaused)
        assertEquals("not read again yet", listOf(0), h.reader.scans)

        h.prescan.resumeAfterTap(token = 2)
        settle()
        assertEquals(listOf(0, 0), h.reader.scans)
    }

    @Test
    fun aPageTurnedToMeanwhileIsNotReadTwice() = withRounds { rounds ->
        val h = Harness(rounds, settleDelayMillis = 0)
        h.prescan.pageSettled(0)
        settle()
        h.prescan.pauseForTap(page = 0, token = 1)
        // The tap's page was left; the new page's round was never held back.
        h.prescan.pageSettled(1)
        settle()
        assertEquals(listOf(0, 1), h.reader.scans)
        h.prescan.resumeAfterTap(token = 1)
        settle()
        assertEquals("page 1's round goes on as it was", listOf(0, 1), h.reader.scans)
    }
}
