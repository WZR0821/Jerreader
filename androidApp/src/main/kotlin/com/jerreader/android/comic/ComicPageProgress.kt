package com.jerreader.android.comic

import com.jerreader.android.reader.PdfLocatorFormat
import org.json.JSONArray
import org.json.JSONObject

/**
 * How far into a comic a page is (2.2.2 §6.3). The footer, the shelf's
 * `lastReadProgress` in Room, bookmarks and the saved locator all take it from
 * here, so they can no longer disagree: a one-page PDF read to 1/1 used to
 * save 0 on the shelf beside a locator that said 1.
 *
 * The rule is iOS `ComicPageProgress.totalProgression`'s: the first page 0,
 * the last 1, zero-based page / (pages − 1) between; a book of one page is
 * read through once that page has actually been on screen.
 */
internal object ComicPageProgress {
    /**
     * The progress at zero-based [page] of [pageCount] pages, or null when
     * there is nothing to save yet: the book is not loaded or the page is not
     * one of its pages, or the book has one page that has not been shown
     * ([pageShown] false). A null is never written as finished, nor as 0 over
     * a book already read.
     */
    fun progress(page: Int, pageCount: Int, pageShown: Boolean): Double? {
        if (pageCount <= 0 || page !in 0 until pageCount) return null
        if (pageCount == 1) return if (pageShown) 1.0 else null
        return page.toDouble() / (pageCount - 1)
    }

    /** What the footer shows: [progress], or 0 while there is none. */
    fun displayProgress(page: Int, pageCount: Int, pageShown: Boolean): Double =
        progress(page, pageCount, pageShown) ?: 0.0

    /**
     * Whether a saved record already shows its single page read. Such a book
     * may have been saved before 2.2.2 with 0 on the shelf; it is corrected
     * only when the book is confirmed to have one page, the saved locator
     * names a page that exists, and there is a saved position at all. A book
     * never opened has none, and stays unread until its page is shown.
     */
    fun recordShowsSinglePageRead(locatorJson: String?, pageCount: Int): Boolean =
        pageCount == 1 && ComicReaderSession.rawPageIndex(locatorJson, pageCount) == 0

    /**
     * The locator saved for [page]: its `totalProgression` (top level and in
     * `locations`) is [progress] of the same page, so a reopened book, a
     * bookmark and the shelf read the same figure.
     */
    fun locatorJson(page: Int, pageCount: Int, isPdf: Boolean, pageShown: Boolean = true): String {
        val progress = displayProgress(page, pageCount, pageShown)
        val locations = JSONObject()
            .put("fragments", JSONArray().put("page=${page + 1}"))
            .put("position", page + 1)
            .put("progression", progress)
            .put("totalProgression", progress)
        if (isPdf) {
            locations.put(PdfLocatorFormat.MARKER_KEY, PdfLocatorFormat.CURRENT)
        }
        return JSONObject()
            .put("href", if (isPdf) "publication.pdf" else "comic")
            .put("type", if (isPdf) "application/pdf" else "application/vnd.comicbook+zip")
            .put("title", "第 ${page + 1} / $pageCount 页")
            .put("locations", locations)
            .put("page", page)
            .put("totalProgression", progress)
            .toString()
    }
}
