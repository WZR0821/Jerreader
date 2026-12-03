package com.jerreader.android.comic

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.2 §6.3: one progress figure for the footer, the shelf, bookmarks and the
 * locator. The device test `comic.ComicReaderProgressTest` runs the same rule
 * through a real session and Room.
 */
class ComicPageProgressTest {
    @Test
    fun aOnePageComicIsReadThroughOnceItsPageIsShown() {
        assertNull(ComicPageProgress.progress(0, 1, pageShown = false))
        assertEquals(1.0, ComicPageProgress.progress(0, 1, pageShown = true)!!, 0.0)
        assertEquals(0.0, ComicPageProgress.displayProgress(0, 1, pageShown = false), 0.0)
        assertEquals(1.0, ComicPageProgress.displayProgress(0, 1, pageShown = true), 0.0)
    }

    @Test
    fun firstAndLastPagesOfTwoAndManyPages() {
        for (count in listOf(2, 7)) {
            for (shown in listOf(true, false)) {
                assertEquals("$count pages, first", 0.0, ComicPageProgress.progress(0, count, shown)!!, 0.0)
                assertEquals("$count pages, last", 1.0, ComicPageProgress.progress(count - 1, count, shown)!!, 0.0)
            }
        }
        // Zero-based page / (pages − 1).
        assertEquals(0.5, ComicPageProgress.progress(3, 7, pageShown = true)!!, 1e-12)
        assertEquals(1.0 / 6, ComicPageProgress.progress(1, 7, pageShown = true)!!, 1e-12)
    }

    @Test
    fun nothingIsSavedWithoutAValidBookAndPage() {
        assertNull(ComicPageProgress.progress(0, 0, pageShown = true))
        assertNull(ComicPageProgress.progress(-1, 3, pageShown = true))
        assertNull(ComicPageProgress.progress(3, 3, pageShown = true))
        assertNull(ComicPageProgress.progress(1, 1, pageShown = true))
        assertEquals(0.0, ComicPageProgress.displayProgress(0, 0, pageShown = true), 0.0)
    }

    /**
     * The 2.2.2 review: a one-page PDF read to 1/1 saved 0 on the shelf and 1
     * in both `totalProgression`s. Now the locator and the shelf are one
     * figure, and leaving and reopening lands on the same page and figure.
     */
    @Test
    fun theLocatorCarriesTheShelfFigureAndReopensOnItsPage() {
        for (count in listOf(1, 2, 7)) {
            for (isPdf in listOf(false, true)) {
                for (page in listOf(0, count - 1).distinct()) {
                    val label = "$count pages, page ${page + 1}, pdf=$isPdf"
                    val shelf = ComicPageProgress.progress(page, count, pageShown = true)!!
                    val saved = ComicPageProgress.locatorJson(page, count, isPdf, pageShown = true)
                    val json = JSONObject(saved)
                    assertEquals(label, shelf, json.getDouble("totalProgression"), 0.0)
                    assertEquals(label, shelf, json.getJSONObject("locations").getDouble("totalProgression"), 0.0)

                    // Reopening: the page comes back from the saved locator...
                    val reopened = ComicReaderSession.parsePageIndex(saved, count)
                    assertEquals(label, page, reopened)
                    // ...and the record counts as read, so the shelf keeps its figure.
                    val shownAtLoad = ComicPageProgress.recordShowsSinglePageRead(saved, count)
                    assertEquals(label, count == 1, shownAtLoad)
                    assertEquals(label, shelf, ComicPageProgress.progress(reopened!!, count, shownAtLoad)!!, 0.0)
                }
            }
        }
        val onePagePdf = JSONObject(ComicPageProgress.locatorJson(0, 1, isPdf = true))
        assertEquals(1.0, onePagePdf.getDouble("totalProgression"), 0.0)
        assertEquals(1.0, onePagePdf.getJSONObject("locations").getDouble("totalProgression"), 0.0)
    }

    @Test
    fun aLegacyOnePageRecordIsCorrectedOnlyWithAValidSavedPage() {
        // As 2.2.0–2.2.1 saved it: the locator at 1, the shelf at 0.
        val legacy = """{"href":"publication.pdf","type":"application/pdf","title":"第 1 / 1 页",""" +
            """"locations":{"fragments":["page=1"],"position":1,"progression":1,"totalProgression":1,""" +
            """"jerreaderPdfPositions":"readium-3.4"},"page":0,"totalProgression":1}"""
        assertTrue(ComicPageProgress.recordShowsSinglePageRead(legacy, 1))
        assertEquals(1.0, ComicPageProgress.progress(0, 1, pageShown = true)!!, 0.0)
        val legacyCbz = """{"href":"comic","type":"application/vnd.comicbook+zip","locations":{"position":1},"page":0}"""
        assertTrue(ComicPageProgress.recordShowsSinglePageRead(legacyCbz, 1))

        // Never opened: no saved position, so it stays unread and nothing is saved before the page shows.
        assertFalse(ComicPageProgress.recordShowsSinglePageRead(null, 1))
        assertFalse(ComicPageProgress.recordShowsSinglePageRead("", 1))
        assertNull(ComicPageProgress.progress(0, 1, ComicPageProgress.recordShowsSinglePageRead(null, 1)))

        // A saved page the book does not have, a book of more pages, or no locator at all is left alone.
        assertFalse(ComicPageProgress.recordShowsSinglePageRead("""{"page":4}""", 1))
        assertFalse(ComicPageProgress.recordShowsSinglePageRead("""{"locations":{"fragments":["page=3"]}}""", 1))
        assertFalse(ComicPageProgress.recordShowsSinglePageRead(legacy, 2))
        assertFalse(ComicPageProgress.recordShowsSinglePageRead("not a locator", 1))

        // Reopening still clamps a page past the end, as before.
        assertEquals(0, ComicReaderSession.parsePageIndex("""{"page":4}""", 1))
        assertEquals(4, ComicReaderSession.rawPageIndex("""{"page":4}""", 1))
        assertNull(ComicReaderSession.parsePageIndex("""{"page":0}""", 0))
    }
}
