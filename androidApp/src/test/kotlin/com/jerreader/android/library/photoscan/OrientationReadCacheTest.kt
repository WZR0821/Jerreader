package com.jerreader.android.library.photoscan

import com.jerreader.shared.scan.Plane
import com.jerreader.shared.scan.TextObservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrientationReadCacheTest {
    @Test
    fun keysMatchTheActualGrayscaleInputAndItsDimensions() = runBlocking {
        val cache = OrientationReadCache()
        val pixels = floatArrayOf(-1f, 127.49f, 127.5f, 300f)
        val page = Plane(2, 2, pixels)
        val line = TextObservation(5, 2, -9.0)
        val result = cache.read(page) { bytes ->
            assertArrayEquals(byteArrayOf(0, 127, -128, -1), bytes)
            listOf(line)
        }
        pixels[0] = 0f
        assertEquals(result, cache.read(Plane(2, 2, pixels.copyOf())) { error("same input") })
        assertTrue(cache.read(Plane(1, 4, pixels)) { emptyList() }.isEmpty())
        pixels[1] = 128f
        assertTrue(cache.read(page) { emptyList() }.isEmpty())
    }

    @Test
    fun aSuccessfulEmptyReadingCanRepeatAcrossOneHundredPictures() = runBlocking {
        val cache = OrientationReadCache()
        var calls = 0
        repeat(100) {
            repeat(4) { variant ->
                val page = Plane(1, 1, floatArrayOf(variant.toFloat()))
                assertTrue(cache.read(page) { calls++; emptyList() }.isEmpty())
            }
        }
        assertEquals(4, calls)
    }

    @Test
    fun failedAndCancelledReadsAreNeverReused() = runBlocking {
        val cache = OrientationReadCache()
        val page = Plane(1, 1)
        for (problem in listOf(IllegalStateException(), CancellationException())) {
            val failure = runCatching { cache.read(page) { throw problem } }.exceptionOrNull()
            assertTrue(failure === problem)
        }
        assertEquals(3, cache.read(page) { listOf(TextObservation(0, 3, 2.0)) }.single().kanji)
    }

    @Test
    fun evictsTheLeastRecentlyUsedReadAndDoesNotShareAcrossSessions() = runBlocking {
        val cache = OrientationReadCache()
        fun image(n: Int) = Plane(1, 1, floatArrayOf(n.toFloat()))
        var calls = 0
        suspend fun read(index: Int, from: OrientationReadCache = cache) {
            from.read(image(index)) { calls++; emptyList() }
        }
        repeat(8) { read(it) }
        read(0)
        read(8)
        read(0)
        assertEquals(9, calls)
        read(1)
        assertEquals(10, calls)
        read(1, OrientationReadCache())
        cache.clear()
        read(1)
        assertEquals(12, calls)
    }
}
