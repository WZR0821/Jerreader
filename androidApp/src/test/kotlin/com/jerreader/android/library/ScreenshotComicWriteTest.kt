package com.jerreader.android.library

import com.jerreader.android.comic.ComicArchive
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.comic.ComicCorrection
import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.android.comic.ComicStateEdit
import com.jerreader.android.comic.ComicUnitRect
import com.jerreader.shared.manga.ScreenshotBands
import com.jerreader.shared.manga.ScreenshotFingerprint
import com.jerreader.shared.manga.ScreenshotSizeBands
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 截图成册 (2.6.0) without a device: the CBZ a screenshot comic is written
 * as (the same writer and check as every generated comic), what it keeps
 * beside the book, and adding pictures to it — old pages copied as they
 * are, so position, bookmarks, 原文修订 and 这不是字 find their pages.
 */
class ScreenshotComicWriteTest {
    private fun page(seed: Int): ByteArray = ByteArray(64 + seed) { (it * 31 + seed * 7).toByte() }

    private fun tempDir(): File = Files.createTempDirectory("screenshot-comic").toFile()

    private fun write(file: File, pages: List<ByteArray>, direction: ComicReadingDirection, notes: String?): List<String> =
        runBlocking {
            ComicImporter.writePages(
                file,
                pages.size,
                ComicArchive.infoXml("截图漫画 2026-12-05", null, "ja", direction, pages.size, notes)
            ) { index -> pages[index] to "jpg" }
        }

    @Test
    fun aScreenshotComicIsWrittenCheckedAndSaysWhatItIs() {
        val dir = tempDir()
        try {
            val file = File(dir, "book.cbz")
            val pages = (1..4).map(::page)
            val shas = write(file, pages, ComicReadingDirection.WEBTOON, ScreenshotComicPlanning.NOTES_PREFIX + "id-1")
            assertEquals(pages.map { ComicImporter.sha256Hex(it) }, shas)
            // Read back the way the reader reads it: every page, in order, the very picture.
            ComicImporter.verifyArchive(file, shas)
            assertEquals(shas, ComicRepairService.libraryPageFingerprints(file))
            ComicArchive.open(file).use { zip ->
                assertEquals(listOf("0001.jpg", "0002.jpg", "0003.jpg", "0004.jpg"), ComicArchive.pageEntries(zip))
                val info = ComicArchive.info(zip)
                assertEquals("截图漫画 2026-12-05", info.title)
                assertEquals("ja", info.language)
                // 竖向条漫 is not right to left in the file; the book keeps the way itself.
                assertEquals(false, info.rightToLeft)
                val xml = zip.getInputStream(zip.getEntry("ComicInfo.xml")).use { it.readBytes() }.decodeToString()
                assertTrue(xml.contains("<Notes>Jerreader 截图漫画 id-1</Notes>"))
            }
            // A wrong order or a missing page fails the check: nothing half-made gets on the shelf.
            try {
                ComicImporter.verifyArchive(file, shas.reversed())
                fail("A wrong order must fail the check")
            } catch (expected: LibraryImportException) {
                assertEquals(LibraryImportException.InvalidComic, expected)
            }
            try {
                ComicImporter.verifyArchive(file, shas.dropLast(1))
                fail("A missing page must fail the check")
            } catch (expected: LibraryImportException) {
                assertEquals(LibraryImportException.InvalidComic, expected)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun twoComicsOfTheSamePicturesAreTwoFiles() {
        val dir = tempDir()
        try {
            val pages = (1..2).map(::page)
            val first = File(dir, "a.cbz")
            val second = File(dir, "b.cbz")
            write(first, pages, ComicReadingDirection.RIGHT_TO_LEFT, ScreenshotComicPlanning.NOTES_PREFIX + "one")
            write(second, pages, ComicReadingDirection.RIGHT_TO_LEFT, ScreenshotComicPlanning.NOTES_PREFIX + "two")
            // The shelf keeps one book per file fingerprint.
            assertFalse(first.readBytes().contentEquals(second.readBytes()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun anEmptyPageIsRefused() {
        val dir = tempDir()
        try {
            try {
                write(File(dir, "bad.cbz"), listOf(page(1), ByteArray(0)), ComicReadingDirection.LEFT_TO_RIGHT, null)
                fail("An empty page must be refused")
            } catch (expected: LibraryImportException) {
                assertEquals(LibraryImportException.InvalidComic, expected)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun addedPagesGoAtTheEndOrAfterTheCurrentPage() {
        assertEquals(5, ScreenshotComicPlanning.insertionIndex(ScreenshotAppendPosition.END, currentPage = 2, oldPageCount = 5))
        assertEquals(3, ScreenshotComicPlanning.insertionIndex(ScreenshotAppendPosition.AFTER_CURRENT, currentPage = 2, oldPageCount = 5))
        assertEquals(5, ScreenshotComicPlanning.insertionIndex(ScreenshotAppendPosition.AFTER_CURRENT, currentPage = 4, oldPageCount = 5))
        assertEquals(5, ScreenshotComicPlanning.insertionIndex(ScreenshotAppendPosition.AFTER_CURRENT, currentPage = 99, oldPageCount = 5))
        assertEquals(
            listOf(
                ScreenshotPageSource.Old(0),
                ScreenshotPageSource.Old(1),
                ScreenshotPageSource.New(0),
                ScreenshotPageSource.New(1),
                ScreenshotPageSource.Old(2)
            ),
            ScreenshotComicPlanning.pageSources(oldPageCount = 3, newPageCount = 2, insertAt = 2)
        )
        assertEquals(listOf(0, 1, 4), ScreenshotComicPlanning.oldPageMapping(3, 2, 2))
        assertEquals(listOf(0, 1, 2), ScreenshotComicPlanning.oldPageMapping(3, 2, 3))
    }

    /**
     * Adding two pictures after page 2 of a five-page comic: the old pages are
     * copied byte for byte, so the fingerprint mapping the switch uses
     * ([ComicPageRemap.mapping]) is the plain shift, and the reading
     * position, a bookmark, 原文修订 and 这不是字 land on their pages.
     */
    @Test
    fun addingPicturesKeepsPositionBookmarksAndCorrectionsOnTheirPages() {
        val dir = tempDir()
        try {
            val oldPages = (1..5).map(::page)
            val oldFile = File(dir, "old.cbz")
            val oldShas = write(oldFile, oldPages, ComicReadingDirection.RIGHT_TO_LEFT, "old")
            val added = listOf(page(40), page(41))
            val insertAt = ScreenshotComicPlanning.insertionIndex(ScreenshotAppendPosition.AFTER_CURRENT, currentPage = 1, oldPageCount = 5)
            assertEquals(2, insertAt)
            val sources = ScreenshotComicPlanning.pageSources(5, added.size, insertAt)
            val newFile = File(dir, "new.cbz")
            val newShas = write(
                newFile,
                sources.map { source ->
                    when (source) {
                        is ScreenshotPageSource.Old -> oldPages[source.index]
                        is ScreenshotPageSource.New -> added[source.index]
                    }
                },
                ComicReadingDirection.RIGHT_TO_LEFT,
                "new"
            )
            ComicImporter.verifyArchive(newFile, newShas)
            val mapping = ComicPageRemap.mapping(oldShas, newShas)
            assertEquals(ScreenshotComicPlanning.oldPageMapping(5, 2, insertAt), mapping)
            assertEquals(listOf(0, 1, 4, 5, 6), mapping)

            val plan = ComicRepairPlan(
                bookId = "book",
                bookTitle = "截图漫画",
                oldPublicationFileName = "old.cbz",
                newPublication = StoredPublication("new.cbz", PublicationSnapshot(newFile.path, newShas.joinToString(""), 0L)),
                oldPageCount = 5,
                newPageCount = 7,
                pageMapping = mapping,
                mappedRecords = 0,
                unmappedRecords = 0
            )
            // Reading position on page 4 (index 3) and a bookmark on page 5 (index 4).
            val position = ComicPageRemap.movedLocatorJson("{}", 3, 5)
            val bookmark = ComicPageRemap.movedLocatorJson("{}", 4, 5)
            assertEquals(5, plan.newPage(position))
            assertEquals(6, plan.newPage(bookmark))
            val moved = ComicPageRemap.movedLocatorJson(position, 5, 7)
            assertEquals(5, ComicPageRemap.pageIndex(moved, 7))
            assertEquals("第 6 / 7 页", JSONObject(moved).getString("title"))
            // A page before the new ones keeps its number.
            assertEquals(1, plan.newPage(ComicPageRemap.movedLocatorJson("{}", 1, 5)))

            // 原文修订 and 这不是字, saved and moved as the switch moves them.
            val stateDir = File(dir, "state")
            val states = ComicBookStateStore(stateDir)
            val box = ComicUnitRect(0.1, 0.2, 0.3, 0.1)
            val correction = ComicCorrection(box, "修正した文", recognized = "修正レた文", updatedAtMillis = 1L)
            assertTrue(states.commit("book", ComicStateEdit.MarkNotText(0, box)).isSaved)
            assertTrue(states.commit("book", ComicStateEdit.MarkNotText(3, box)).isSaved)
            assertTrue(states.commit("book", ComicStateEdit.SetCorrection(4, correction)).isSaved)
            assertTrue(states.commit("book", ComicStateEdit.SetDirectionOverride(ComicReadingDirection.WEBTOON)).isSaved)
            assertTrue(states.remapPages("book") { plan.newPage(it) }.isSaved)
            val state = ComicBookStateStore(stateDir).state("book")
            assertEquals(setOf(0, 5), state.notText.keys)
            assertEquals(listOf("修正した文"), state.corrections[6]?.map { it.text })
            assertNull(state.corrections[4])
            assertEquals(ComicReadingDirection.WEBTOON, state.directionOverride)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theRecordKeepsBandsAndFingerprintsAndFindsPagesByPicture() {
        val dir = tempDir()
        try {
            val first = ScreenshotFingerprint(-1L, 0x0123_4567_89AB_CDEFL, 2, 2, intArrayOf(0, 17, 128, 255))
            val second = ScreenshotFingerprint(42L, Long.MIN_VALUE, 1, 3, intArrayOf(1, 2, 3))
            val record = ScreenshotComicRecord(
                bands = listOf(ScreenshotSizeBands(1080, 2400, ScreenshotBands(96, 132))),
                pages = listOf(
                    ScreenshotComicPage("aaa", first),
                    ScreenshotComicPage("bbb", second),
                    ScreenshotComicPage("aaa", second)
                ),
                createdAtMillis = 10L,
                updatedAtMillis = 20L
            )
            val decoded = ScreenshotComicRecord.fromJson(JSONObject(record.toJson().toString()))
            assertEquals(record.bands, decoded.bands)
            assertEquals(10L, decoded.createdAtMillis)
            assertEquals(3, decoded.pages.size)
            decoded.pages.zip(record.pages).forEach { (got, want) ->
                assertEquals(want.sha256, got.sha256)
                assertEquals(want.fingerprint.horizontal, got.fingerprint.horizontal)
                assertEquals(want.fingerprint.vertical, got.fingerprint.vertical)
                assertEquals(want.fingerprint.thumbWidth, got.fingerprint.thumbWidth)
                assertEquals(want.fingerprint.thumbHeight, got.fingerprint.thumbHeight)
                assertArrayEquals(want.fingerprint.thumb, got.fingerprint.thumb)
            }
            // The same picture twice: its first and second fingerprints, in order.
            val prints = decoded.fingerprints(listOf("bbb", "aaa", "aaa"))
            assertNotNull(prints)
            assertEquals(listOf(42L, -1L, 42L), prints!!.map { it.horizontal })
            // A page the record does not know: the pages are measured again.
            assertNull(decoded.fingerprints(listOf("aaa", "ccc")))
            assertNull(decoded.fingerprints(listOf("aaa", "aaa", "aaa")))

            val store = ScreenshotComicStore(dir)
            assertFalse(store.isScreenshotComic("Book-1"))
            assertTrue(store.save("Book-1", record))
            assertTrue(store.isScreenshotComic("book-1"))
            assertEquals(setOf("book-1"), store.ids.value)
            // Read again from disk by a new store (the app started again).
            val again = ScreenshotComicStore(dir)
            assertEquals(setOf("book-1"), again.ids.value)
            assertEquals(3, again.record("BOOK-1")?.pages?.size)
            again.remove("book-1")
            assertFalse(again.isScreenshotComic("book-1"))
            assertNull(again.record("book-1"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bandsMeasuredAgainReplaceTheirSizeOnly() {
        val old = listOf(
            ScreenshotSizeBands(1080, 2400, ScreenshotBands(90, 120)),
            ScreenshotSizeBands(1440, 3200, ScreenshotBands(120, 160))
        )
        val found = listOf(ScreenshotSizeBands(1080, 2400, ScreenshotBands(96, 132)))
        assertEquals(
            listOf(
                ScreenshotSizeBands(1440, 3200, ScreenshotBands(120, 160)),
                ScreenshotSizeBands(1080, 2400, ScreenshotBands(96, 132))
            ),
            ScreenshotComicRecord.mergeBands(old, found)
        )
    }

    @Test
    fun anUnreadableRecordIsNone() {
        val dir = tempDir()
        try {
            File(dir, "screenshot-comics").mkdirs()
            File(dir, "screenshot-comics/broken.json").writeText("{not json")
            val store = ScreenshotComicStore(dir)
            assertTrue(store.isScreenshotComic("broken"))
            assertNull(store.record("broken"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
