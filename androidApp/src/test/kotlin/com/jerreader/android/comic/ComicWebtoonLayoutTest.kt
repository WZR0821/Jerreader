package com.jerreader.android.comic

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 竖向条漫 (2.6.0) without a device: page heights in the list, which page is
 * the one read, how a requested page is reached, the size a tall page is
 * decoded at, and the way kept per book.
 */
class ComicWebtoonLayoutTest {
    @Test
    fun pagesAreAsTallAsTheirShapeAtTheScreensWidth() {
        assertEquals(1200f, ComicWebtoonLayout.pageHeight(1080 to 2400, 540f), 0.001f)
        assertEquals(13500f, ComicWebtoonLayout.pageHeight(800 to 12000, 900f), 0.001f)
        // A page whose size could not be read keeps a place of its own.
        assertEquals(810f, ComicWebtoonLayout.pageHeight(null, 540f), 0.001f)
        assertEquals(810f, ComicWebtoonLayout.pageHeight(0 to 2400, 540f), 0.001f)
    }

    @Test
    fun thePageReadIsTheOneAcrossTheMiddle() {
        val slots = listOf(
            ComicWebtoonLayout.Slot(page = 3, offset = -500, size = 1000),
            ComicWebtoonLayout.Slot(page = 4, offset = 500, size = 1000)
        )
        // The middle (500) is where page 4 starts: between pages, the one below.
        assertEquals(4, ComicWebtoonLayout.middlePage(slots, 0, 1000))
        assertEquals(3, ComicWebtoonLayout.middlePage(slots, 0, 800))
        // A short book scrolled to its end: the last page above the middle.
        assertEquals(9, ComicWebtoonLayout.middlePage(listOf(ComicWebtoonLayout.Slot(9, 0, 300)), 0, 1000))
        // Nothing above the middle yet: the first page there is.
        assertEquals(0, ComicWebtoonLayout.middlePage(listOf(ComicWebtoonLayout.Slot(0, 600, 100)), 0, 1000))
        assertNull(ComicWebtoonLayout.middlePage(emptyList(), 0, 1000))
    }

    @Test
    fun theFirstAndLastPagesAreReachedAtTheEndsOfTheList() {
        val slots = listOf(
            ComicWebtoonLayout.Slot(page = 7, offset = -600, size = 1000),
            ComicWebtoonLayout.Slot(page = 8, offset = 400, size = 300),
            ComicWebtoonLayout.Slot(page = 9, offset = 700, size = 100)
        )
        // In between: the page across the middle.
        assertEquals(8, ComicWebtoonLayout.currentPage(slots, 0, 1000, 10, atTop = false, atBottom = false))
        // At the very bottom a short last page counts although the middle never reaches it.
        assertEquals(9, ComicWebtoonLayout.currentPage(slots, 0, 1000, 10, atTop = false, atBottom = true))
        // At the very top the first page counts, whatever is across the middle.
        assertEquals(0, ComicWebtoonLayout.currentPage(slots, 0, 1000, 10, atTop = true, atBottom = false))
        // A list that fits on the screen: the top wins.
        assertEquals(0, ComicWebtoonLayout.currentPage(slots, 0, 1000, 10, atTop = true, atBottom = true))
        // Nothing laid out yet.
        assertNull(ComicWebtoonLayout.currentPage(emptyList(), 0, 1000, 10, atTop = true, atBottom = true))
        assertNull(ComicWebtoonLayout.currentPage(slots, 0, 1000, 0, atTop = false, atBottom = false))
    }

    @Test
    fun pageTopsAddUpWholePixelHeights() {
        assertEquals(1000, ComicWebtoonLayout.pageHeightPx(1000 to 2000, 500))
        assertEquals(750, ComicWebtoonLayout.pageHeightPx(null, 500))
        assertEquals(1500, ComicWebtoonLayout.pageHeightPx(1 to 3, 500))
        // Never nothing, so every page keeps a place.
        assertEquals(1, ComicWebtoonLayout.pageHeightPx(1000 to 1, 100))
        val sizes = listOf(1000 to 2000, 500 to 100, 500 to 100, 1000 to 6000)
        assertArrayEquals(intArrayOf(0, 1000, 1100, 1200, 4200), ComicWebtoonLayout.pageTops(sizes, 500))
        assertArrayEquals(intArrayOf(0), ComicWebtoonLayout.pageTops(emptyList(), 500))
    }

    @Test
    fun aRequestedPageIsAtItsTopOrCentredAndNeverPastTheEnds() {
        val tops = intArrayOf(0, 1000, 1100, 1200, 4200)
        // A page at least half a screen tall: its top.
        assertEquals(0, ComicWebtoonLayout.targetTop(0, 800, tops))
        assertEquals(1200, ComicWebtoonLayout.targetTop(3, 800, tops))
        // Exactly half a screen counts as tall enough.
        assertEquals(1000, ComicWebtoonLayout.targetTop(1, 200, intArrayOf(0, 1000, 1100, 1200, 4200)))
        // A shorter page: centred.
        assertEquals(650, ComicWebtoonLayout.targetTop(1, 800, tops))
        assertEquals(750, ComicWebtoonLayout.targetTop(2, 800, tops))
        // Not past the end: the last page of a list that ends in a short one.
        assertEquals(300, ComicWebtoonLayout.targetTop(1, 800, intArrayOf(0, 1000, 1100)))
        assertEquals(200, ComicWebtoonLayout.targetTop(3, 4000, tops))
        // Not above the start: a short first page.
        assertEquals(0, ComicWebtoonLayout.targetTop(0, 800, intArrayOf(0, 100, 1100)))
        // A list shorter than the screen stays at its top.
        assertEquals(0, ComicWebtoonLayout.targetTop(1, 5000, tops))
        // A page number out of range is clamped; no pages: 0.
        assertEquals(1200, ComicWebtoonLayout.targetTop(99, 800, tops))
        assertEquals(0, ComicWebtoonLayout.targetTop(-3, 800, tops))
        assertEquals(0, ComicWebtoonLayout.targetTop(2, 800, intArrayOf(0)))
        assertEquals(3400, ComicWebtoonLayout.clampTop(9999, 800, 4200))
        assertEquals(0, ComicWebtoonLayout.clampTop(-5, 800, 4200))
    }

    @Test
    fun aLineOfTheListIsAPagePlusHowFarDownIt() {
        val tops = intArrayOf(0, 1000, 1100, 1200, 4200)
        assertEquals(0 to 0, ComicWebtoonLayout.locate(0, tops))
        assertEquals(0 to 650, ComicWebtoonLayout.locate(650, tops))
        assertEquals(1 to 0, ComicWebtoonLayout.locate(1000, tops))
        assertEquals(1 to 50, ComicWebtoonLayout.locate(1050, tops))
        assertEquals(3 to 3000, ComicWebtoonLayout.locate(4200, tops))
        assertEquals(0 to 0, ComicWebtoonLayout.locate(-5, tops))
        assertEquals(0 to 0, ComicWebtoonLayout.locate(10, intArrayOf(0)))
        // Where a list is scrolled to to show a page.
        assertEquals(0 to 650, ComicWebtoonLayout.scrollPosition(1, 800, tops))
        assertEquals(3 to 0, ComicWebtoonLayout.scrollPosition(3, 800, tops))
    }

    @Test
    fun aComicWithNoWayChosenIsJudgedOnThirtySpreadPages() {
        val samples = ComicWebtoonDetection.sampleIndices(100)
        assertEquals(30, samples.size)
        assertEquals(0, samples.first())
        assertEquals(99, samples.last())
        assertEquals(samples.sorted(), samples)
        assertEquals(samples.size, samples.toSet().size)
        assertEquals(3, samples[1])
        // Page i * (n - 1) / 29, whole-number division.
        assertEquals((0 until 30).map { it * 99 / 29 }, samples)
        // Thirty pages or fewer: all of them.
        assertEquals((0 until 12).toList(), ComicWebtoonDetection.sampleIndices(12))
        assertEquals((0 until 30).toList(), ComicWebtoonDetection.sampleIndices(30))
        assertEquals(listOf(0), ComicWebtoonDetection.sampleIndices(1))
        assertEquals(listOf(0, 1), ComicWebtoonDetection.sampleIndices(2))
        assertEquals(emptyList<Int>(), ComicWebtoonDetection.sampleIndices(0))
        // Just over thirty: still thirty distinct pages, the first and last among them.
        val thirtyOne = ComicWebtoonDetection.sampleIndices(31)
        assertEquals(30, thirtyOne.size)
        assertEquals(30, thirtyOne.last())
        assertEquals(thirtyOne.size, thirtyOne.toSet().size)

        val tall = 800 to 12000
        val page = 800 to 1200
        assertTrue(ComicWebtoonDetection.isWebtoon(listOf(tall, tall, page)))
        assertFalse(ComicWebtoonDetection.isWebtoon(listOf(tall, page, page)))
        // Exactly half is not most.
        assertFalse(ComicWebtoonDetection.isWebtoon(listOf(tall, page)))
        // A page whose size could not be read is not counted.
        assertTrue(ComicWebtoonDetection.isWebtoon(listOf(tall, null, tall, page)))
        assertFalse(ComicWebtoonDetection.isWebtoon(emptyList()))
        assertFalse(ComicWebtoonDetection.isWebtoon(listOf(null, null)))
        assertFalse("2.5 times as tall is not yet a strip", ComicWebtoonDetection.isWebtoon(listOf(800 to 2000)))
        assertTrue(ComicWebtoonDetection.isWebtoon(listOf(800 to 2001)))
    }

    @Test
    fun aVerticalComicsBalloonsRunRightToLeftInJapaneseOrUnknownLanguage() {
        val webtoon = ComicReadingDirection.WEBTOON
        assertTrue(webtoon.readsRightToLeft("ja"))
        assertTrue(webtoon.readsRightToLeft("ja-JP"))
        assertTrue(webtoon.readsRightToLeft(null))
        assertTrue(webtoon.readsRightToLeft(""))
        assertFalse(webtoon.readsRightToLeft("en"))
        assertFalse(webtoon.readsRightToLeft("zh-Hans"))
        assertFalse(webtoon.readsRightToLeft("ko"))
        // The two paged ways ignore the language.
        assertTrue(ComicReadingDirection.RIGHT_TO_LEFT.readsRightToLeft("en"))
        assertFalse(ComicReadingDirection.LEFT_TO_RIGHT.readsRightToLeft("ja"))
    }

    @Test
    fun theNextOrPreviousPageScrollsAFartherOneJumps() {
        assertTrue(ComicWebtoonLayout.animatesTo(5, 4))
        assertTrue(ComicWebtoonLayout.animatesTo(3, 4))
        assertFalse(ComicWebtoonLayout.animatesTo(6, 4))
        assertFalse(ComicWebtoonLayout.animatesTo(4, 4))
        assertFalse(ComicWebtoonLayout.animatesTo(0, 40))
    }

    @Test
    fun aSlotKnowsWhereItIsInTheList() {
        val viewport = ComicWebtoonViewport().apply { topInRoot = 100f }
        val slot = ComicWebtoonSlot(viewport).apply { topInRoot = 40f }
        assertEquals(-60f, slot.top, 0.001f)
        slot.topInRoot = 900f
        assertEquals(800f, slot.top, 0.001f)
    }

    @Test
    fun aTallPageIsDecodedByItsWidth() {
        val side = ComicPageSource.DISPLAY_SIDE
        // A strip as narrow as a phone screenshot keeps every pixel.
        assertEquals(800 to 12000, ComicArchive.decodedSize(800, 12000, side))
        // Ordinary pages as before: the long side at most [side], never enlarged.
        assertEquals(1600 to 2400, ComicArchive.decodedSize(3200, 4800, side))
        assertEquals(1600 to 2400, ComicArchive.decodedSize(1600, 2400, side))
        assertEquals(600 to 800, ComicArchive.decodedSize(600, 800, side))
        // Very long strips stay within the pixel budget and the longest side a texture can have.
        for ((width, height) in listOf(1080 to 20000, 4000 to 12000, 1000 to 60000)) {
            val (w, h) = ComicArchive.decodedSize(width, height, side)
            assertTrue("$width×$height → $w×$h", w.toLong() * h <= ComicArchive.STRIP_PIXEL_BUDGET)
            assertTrue("$width×$height → $w×$h", h <= ComicArchive.STRIP_MAX_SIDE)
            assertTrue("$width×$height → $w×$h", w <= width && h <= height)
            assertEquals(width.toDouble() / height, w.toDouble() / h, 0.01)
        }
        assertEquals(250 to 15000, ComicArchive.decodedSize(1000, 60000, side))
        assertEquals(1 to 1, ComicArchive.decodedSize(0, 100, side))
    }

    @Test
    fun aTallPdfPageIsDrawnByItsWidth() {
        val side = ComicPageSource.DISPLAY_SIDE
        // An ordinary page: the long side at [side], as before 2.6.0.
        assertEquals(1800 to 2400, ComicArchive.renderSize(600, 800, side))
        // A strip: the short side at [side] within the limits.
        val (w, h) = ComicArchive.renderSize(600, 3000, side)
        assertTrue(w > 600 && w.toLong() * h <= ComicArchive.STRIP_PIXEL_BUDGET && h <= ComicArchive.STRIP_MAX_SIDE)
        assertEquals(0.2, w.toDouble() / h, 0.01)
        assertEquals(750 to 15000, ComicArchive.renderSize(500, 10000, side))
    }

    @Test
    fun theWayOfAVerticalComicIsKeptPerBook() {
        val state = ComicBookState(
            detectedDirection = ComicReadingDirection.RIGHT_TO_LEFT,
            directionOverride = ComicReadingDirection.WEBTOON
        )
        val json = state.toJson()
        assertEquals("comic-webtoon", json.getString("directionOverride"))
        val read = ComicBookState.fromJson(JSONObject(json.toString()))
        assertEquals(ComicReadingDirection.WEBTOON, read.directionOverride)
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, read.detectedDirection)

        val dir: File = Files.createTempDirectory("webtoon-state").toFile()
        try {
            val store = ComicBookStateStore(dir)
            assertTrue(store.commit("book", ComicStateEdit.SetDirectionOverride(ComicReadingDirection.WEBTOON)).isSaved)
            assertEquals(ComicReadingDirection.WEBTOON, ComicBookStateStore(dir).state("book").directionOverride)
            assertTrue(store.commit("book", ComicStateEdit.SetDirectionOverride(null)).isSaved)
            assertNull(ComicBookStateStore(dir).state("book").directionOverride)
        } finally {
            dir.deleteRecursively()
        }
    }
}
