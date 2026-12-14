package com.jerreader.android.library

import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.shared.manga.ScreenshotBatchItem
import com.jerreader.shared.manga.ScreenshotBlankKind
import com.jerreader.shared.manga.ScreenshotBox
import com.jerreader.shared.manga.ScreenshotDuplicate
import com.jerreader.shared.manga.ScreenshotFingerprint
import com.jerreader.shared.manga.ScreenshotPiece
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the 截图成册 confirmation page starts with and says (2.6.0); iOS shows the same. */
class ScreenshotComicPlanningTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val tokyo = TimeZone.getTimeZone("Asia/Tokyo")

    private fun item(
        blank: ScreenshotBlankKind = ScreenshotBlankKind.NONE,
        duplicate: ScreenshotDuplicate = ScreenshotDuplicate.NONE,
        duplicateOf: Int = -1,
        duplicateOfExisting: Int = -1
    ) = ScreenshotBatchItem(
        blank = blank,
        box = ScreenshotBox(0, 0, 10, 20),
        unifiedBox = ScreenshotBox(0, 0, 10, 20),
        fingerprint = ScreenshotFingerprint(0L, 0L, 1, 1, intArrayOf(0)),
        duplicate = duplicate,
        duplicateOf = duplicateOf,
        duplicateOfExisting = duplicateOfExisting,
        overlap = 0
    )

    @Test
    fun theTitleIsTheDayItWasMade() {
        // 2026-12-05 00:30 in Tokyo is still the 4th in UTC.
        val millis = 1_796_398_200_000L
        assertEquals("截图漫画 2026-12-04", ScreenshotComicPlanning.defaultTitle(millis, utc))
        assertEquals("截图漫画 2026-12-05", ScreenshotComicPlanning.defaultTitle(millis, tokyo))
        assertEquals("截图漫画 2026-12-04", ScreenshotComicPlanning.title("   ", millis, utc))
        assertEquals("我的漫画", ScreenshotComicPlanning.title("  我的漫画 ", millis, utc))
    }

    @Test
    fun exifTimesReadInTheirOwnOffsetOrTheDevicesZone() {
        val tokyoNoon = ScreenshotComicPlanning.exifTime("2026:12:05 12:00:00", "+09:00", utc)
        val utcThree = ScreenshotComicPlanning.exifTime("2026:12:05 03:00:00", null, utc)
        assertEquals(utcThree, tokyoNoon)
        assertEquals(ScreenshotComicPlanning.exifTime("2026:12:05 12:00:00", null, tokyo), tokyoNoon)
        // A broken offset falls back to the zone.
        assertEquals(utcThree, ScreenshotComicPlanning.exifTime("2026:12:05 03:00:00", "JST", utc))
        assertNull(ScreenshotComicPlanning.exifTime(null, null, utc))
        assertNull(ScreenshotComicPlanning.exifTime("", null, utc))
        assertNull(ScreenshotComicPlanning.exifTime("0000:00:00 00:00:00", null, utc))
        assertNull(ScreenshotComicPlanning.exifTime("2026-12-05 12:00:00", null, utc))
        assertNull(ScreenshotComicPlanning.exifTime("2026:13:05 12:00:00", null, utc))
    }

    @Test
    fun theWayStartsAsTheBatchSuggests() {
        assertEquals(ComicReadingDirection.WEBTOON, ScreenshotComicPlanning.suggestedDirection(true, "ja"))
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, ScreenshotComicPlanning.suggestedDirection(false, "ja"))
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, ScreenshotComicPlanning.suggestedDirection(false, "en"))
        assertEquals(
            listOf(ComicReadingDirection.RIGHT_TO_LEFT, ComicReadingDirection.LEFT_TO_RIGHT, ComicReadingDirection.WEBTOON),
            ScreenshotComicPlanning.directions
        )
        assertEquals("ja", ScreenshotComicPlanning.DEFAULT_LANGUAGE)
        assertEquals(listOf("日语", "中文", "英语"), ScreenshotComicPlanning.languages.map { it.title })
    }

    @Test
    fun blackBlankAndIdenticalPicturesStartLeftOut() {
        val plain = item()
        val black = item(blank = ScreenshotBlankKind.BLACK)
        val solid = item(blank = ScreenshotBlankKind.SOLID)
        val identical = item(duplicate = ScreenshotDuplicate.IDENTICAL, duplicateOf = 0)
        val similar = item(duplicate = ScreenshotDuplicate.SIMILAR, duplicateOf = 0)
        val inBook = item(duplicate = ScreenshotDuplicate.IDENTICAL, duplicateOfExisting = 2)
        val nearBook = item(duplicate = ScreenshotDuplicate.SIMILAR, duplicateOfExisting = 0)

        assertTrue(ScreenshotComicPlanning.includedByDefault(plain))
        assertTrue(ScreenshotComicPlanning.includedByDefault(similar))
        assertFalse(ScreenshotComicPlanning.includedByDefault(black))
        assertFalse(ScreenshotComicPlanning.includedByDefault(solid))
        assertFalse(ScreenshotComicPlanning.includedByDefault(identical))

        assertNull(ScreenshotComicPlanning.mark(plain))
        assertEquals("黑屏", ScreenshotComicPlanning.mark(black))
        assertEquals("空白", ScreenshotComicPlanning.mark(solid))
        assertEquals("重复", ScreenshotComicPlanning.mark(identical))
        assertEquals("疑似重复", ScreenshotComicPlanning.mark(similar))

        assertEquals("这张是黑屏，可能是禁止截图的 App", ScreenshotComicPlanning.explanation(black))
        assertEquals("书里已有这一页（第 3 页）", ScreenshotComicPlanning.explanation(inBook))
        assertEquals("疑似重复：和书里第 1 页很像", ScreenshotComicPlanning.explanation(nearBook))
        assertEquals("和前面一张完全相同", ScreenshotComicPlanning.explanation(identical))
        assertNull(ScreenshotComicPlanning.explanation(plain))

        val items = listOf(plain, black, solid, identical, similar)
        assertEquals(
            listOf(
                "共 5 张，收入 2 张。长按拖动调整顺序，点一下切换收与不收。",
                "1 张是黑屏，可能是禁止截图的 App，默认不收。",
                "1 张是空白图，默认不收。",
                "1 张与其他图片完全相同，已跳过。",
                "1 张疑似重复，请自己决定收不收。"
            ),
            ScreenshotComicPlanning.summary(items, items.map(ScreenshotComicPlanning::includedByDefault))
        )
    }

    @Test
    fun pageLayoutCutsEachPictureToItsBox() {
        val boxes = listOf(ScreenshotBox(0, 100, 1080, 2300), ScreenshotBox(0, 96, 1080, 2304))
        assertEquals(
            listOf(listOf(ScreenshotPiece(0, boxes[0])), listOf(ScreenshotPiece(1, boxes[1]))),
            ScreenshotComicPlanning.pagePieces(boxes)
        )
    }

    @Test
    fun theStoredWayOfAVerticalComicReadsBack() {
        assertEquals(ComicReadingDirection.WEBTOON, ComicReadingDirection.fromStorage("comic-webtoon"))
        assertEquals("comic-webtoon", ComicReadingDirection.WEBTOON.storageValue)
        assertEquals("竖向条漫", ComicReadingDirection.WEBTOON.shortTitle)
        assertTrue(ComicReadingDirection.WEBTOON.isWebtoon)
        assertFalse(ComicReadingDirection.RIGHT_TO_LEFT.isWebtoon)
        // Whole-page translation of a vertical comic reads its bubbles as the language does.
        assertTrue(ComicReadingDirection.WEBTOON.readsRightToLeft("ja"))
        assertFalse(ComicReadingDirection.WEBTOON.readsRightToLeft("ko"))
        assertTrue(ComicReadingDirection.RIGHT_TO_LEFT.readsRightToLeft("en"))
        assertFalse(ComicReadingDirection.LEFT_TO_RIGHT.readsRightToLeft("ja"))
    }

    @Test
    fun photoPagesSayPageAndOnlyMarkRepeats() {
        val photo = ScreenshotComicSource.PHOTO
        val plain = item()
        val black = item(blank = ScreenshotBlankKind.BLACK)
        val solid = item(blank = ScreenshotBlankKind.SOLID)
        val similar = item(duplicate = ScreenshotDuplicate.SIMILAR, duplicateOf = 0)
        val nearBook = item(duplicate = ScreenshotDuplicate.SIMILAR, duplicateOfExisting = 1)

        // Photos come out as 疑似→可能重复; a repeat still goes in, black and blank do not.
        assertEquals("可能重复", ScreenshotComicPlanning.mark(similar, photo))
        assertEquals("疑似重复", ScreenshotComicPlanning.mark(similar))
        assertTrue(ScreenshotComicPlanning.includedByDefault(similar))
        assertFalse(ScreenshotComicPlanning.includedByDefault(black))
        assertEquals("这一页几乎全黑", ScreenshotComicPlanning.explanation(black, photo))
        assertEquals("这一页是空白，没有内容", ScreenshotComicPlanning.explanation(solid, photo))
        assertEquals("可能重复：和前面一页很像", ScreenshotComicPlanning.explanation(similar, photo))
        assertEquals("可能重复：和书里第 2 页很像", ScreenshotComicPlanning.explanation(nearBook, photo))
        assertNull(ScreenshotComicPlanning.explanation(plain, photo))

        val items = listOf(plain, black, solid, similar)
        assertEquals(
            listOf(
                "共 4 页，收入 2 页。长按拖动调整顺序，点一下切换收与不收。",
                "2 页几乎全黑或是空白，默认不收。",
                "1 页可能重复，请自己决定收不收。"
            ),
            ScreenshotComicPlanning.summary(items, items.map(ScreenshotComicPlanning::includedByDefault), photo)
        )
    }

    @Test
    fun photoComicsHaveTheirOwnTitleNotesAndNoWebtoon() {
        val millis = 1_796_904_000_000L
        assertEquals("拍照漫画 2026-12-10", ScreenshotComicPlanning.defaultTitle(millis, utc, ScreenshotComicSource.PHOTO))
        assertEquals("拍照漫画 2026-12-10", ScreenshotComicPlanning.title(" ", millis, utc, ScreenshotComicSource.PHOTO))
        assertEquals("我的漫画", ScreenshotComicPlanning.title("我的漫画", millis, utc, ScreenshotComicSource.PHOTO))
        assertEquals("Jerreader 拍照漫画 ", ScreenshotComicPlanning.notesPrefix(ScreenshotComicSource.PHOTO))
        assertEquals(ScreenshotComicPlanning.NOTES_PREFIX, ScreenshotComicPlanning.notesPrefix(ScreenshotComicSource.SCREENSHOT))
        assertFalse(ScreenshotComicPlanning.photoDirections.any { it.isWebtoon })
        assertEquals(2, ScreenshotComicPlanning.photoDirections.size)
    }
}
