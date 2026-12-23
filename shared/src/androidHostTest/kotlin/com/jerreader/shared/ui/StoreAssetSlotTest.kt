package com.jerreader.shared.ui

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StoreAssetSlotTest {
    @Test
    fun identicalRequestsReuseTheImageAndDifferentCropsNeverShareIt() {
        val slot = StoreAssetSlot<Pair<String, Int>, Any>()
        val portrait = "glass" to 900
        val other = "glass" to 700
        val image = slot.load(portrait) { Any() }
        assertSame(image, slot.peek(portrait))
        assertSame(image, slot.load(portrait) { error("decoded twice") })
        assertNull(slot.peek(other))
        assertNull(slot.peek("library" to 900))
        val replacement = slot.load(other) { Any() }
        assertNull(slot.peek(portrait))
        assertSame(replacement, slot.peek(other))
    }

    @Test
    fun aNewDecodeDoesNotBlockTheFirstFrameOfAnAlreadyCachedScene() {
        val slot = StoreAssetSlot<String, Any>()
        val image = slot.load("home") { Any() }
        val decoding = CountDownLatch(1)
        val release = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val next = workers.submit<Any> {
                slot.load("next") {
                    decoding.countDown()
                    release.await()
                    Any()
                }
            }
            assertTrue(decoding.await(5, TimeUnit.SECONDS))
            assertSame(image, workers.submit<Any?> { slot.peek("home") }.get(5, TimeUnit.SECONDS))
            assertNull(slot.peek("next"))
            release.countDown()
            assertSame(next.get(5, TimeUnit.SECONDS), slot.peek("next"))
        } finally {
            release.countDown()
            workers.shutdownNow()
        }
    }
}
