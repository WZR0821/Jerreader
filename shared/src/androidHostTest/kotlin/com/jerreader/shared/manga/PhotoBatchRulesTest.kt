package com.jerreader.shared.manga

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 拍照导入 (2.10.0) 的批规则 `ScreenshotComicRules.analyzePhotoBatch`: pages the scanner already cut. The
 * shared cases in `shared/parity/screenshot_comic.json` (`photoBatch`) fix the numbers; these say what the rules are for.
 */
class PhotoBatchRulesTest {
    private fun picture(width: Int, height: Int, seed: Int, plain: Int? = null): ScreenshotSignature {
        val rgba = ByteArray(width * height * 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val value = plain ?: run {
                    val cell = (x / 4) * 131 + (y / 4) * 197 + seed * 7919
                    if ((cell % 1009) % 3 == 0) 20 else 235
                }
                val i = (y * width + x) * 4
                rgba[i] = value.toByte()
                rgba[i + 1] = value.toByte()
                rgba[i + 2] = value.toByte()
                rgba[i + 3] = 255.toByte()
            }
        }
        return ScreenshotComicRules.signature(width, height, rgba)
    }

    @Test
    fun everyPageKeepsItsWholePictureAndNothingIsJoined() {
        val pages = listOf(picture(64, 160, 1), picture(64, 160, 2), picture(64, 160, 3), picture(64, 400, 4))
        val batch = ScreenshotComicRules.analyzePhotoBatch(pages)
        assertEquals(4, batch.items.size)
        batch.items.forEachIndexed { index, item ->
            val full = ScreenshotBox.full(pages[index].width, pages[index].height)
            assertEquals(full, item.box)
            assertEquals(full, item.unifiedBox)
            assertEquals(0, item.overlap)
        }
        assertFalse(batch.suggestWebtoon)
        assertTrue(batch.bands.isEmpty())
    }

    @Test
    fun aRepeatIsOnlyMarkedSimilarAndStillGoesIn() {
        val a = picture(64, 160, 1)
        val b = picture(64, 160, 2)
        val batch = ScreenshotComicRules.analyzePhotoBatch(listOf(a, b, picture(64, 160, 1)))
        assertEquals(ScreenshotDuplicate.NONE, batch.items[0].duplicate)
        assertEquals(ScreenshotDuplicate.NONE, batch.items[1].duplicate)
        assertEquals(ScreenshotDuplicate.SIMILAR, batch.items[2].duplicate)
        assertEquals(0, batch.items[2].duplicateOf)
        assertEquals(-1, batch.items[2].duplicateOfExisting)
        assertTrue(batch.items.all { it.duplicate != ScreenshotDuplicate.IDENTICAL })
        assertTrue(batch.items[2].kept)
    }

    @Test
    fun aPageThatRepeatsOneInTheBookPointsAtIt() {
        val book = listOf(picture(64, 160, 7), picture(64, 160, 8))
        val existing = book.map { ScreenshotComicRules.fingerprint(it, ScreenshotBox.full(it.width, it.height)) }
        val batch = ScreenshotComicRules.analyzePhotoBatch(listOf(picture(64, 160, 8), picture(64, 160, 9)), existing)
        assertEquals(ScreenshotDuplicate.SIMILAR, batch.items[0].duplicate)
        assertEquals(1, batch.items[0].duplicateOfExisting)
        assertEquals(-1, batch.items[0].duplicateOf)
        assertEquals(ScreenshotDuplicate.NONE, batch.items[1].duplicate)
    }

    @Test
    fun aBlackPageIsToldApartAndNotCompared() {
        val black = picture(64, 160, 0, plain = 0)
        val batch = ScreenshotComicRules.analyzePhotoBatch(listOf(black, picture(64, 160, 1), black))
        assertEquals(ScreenshotBlankKind.BLACK, batch.items[0].blank)
        assertEquals(ScreenshotBlankKind.BLACK, batch.items[2].blank)
        assertFalse(batch.items[0].kept)
        // Two black pages do not count as repeats of each other.
        assertEquals(ScreenshotDuplicate.NONE, batch.items[2].duplicate)
        assertEquals(-1, batch.items[2].duplicateOf)
        assertTrue(batch.items[1].kept)
    }
}
