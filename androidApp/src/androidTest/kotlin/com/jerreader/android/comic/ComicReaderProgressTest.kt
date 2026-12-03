package com.jerreader.android.comic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.AppGraph
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.shared.library.LibraryBook
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.2 §6.3 on a device: a real comic session saving to Room. One-, two- and
 * five-page CBZs are read on their first and last pages, left and reopened;
 * the shelf's `lastReadProgress`, both `totalProgression`s of the saved
 * locator, the footer and a bookmark all carry one figure, and the book files
 * are not touched. The pager is stood in for by calling `pageSettled`, which
 * is what it calls when a page settles on screen.
 */
class ComicReaderProgressTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val graph: AppGraph
        get() = (context.applicationContext as JerreaderApplication).graph

    @Test
    fun firstAndLastPagesSaveOneFigureAndReopenOnIt() = runBlocking {
        for (count in listOf(1, 2, 5)) {
            readFirstAndLastPagesThenReopen(count)
        }
    }

    /**
     * A one-page comic saved by 2.2.0–2.2.1 has 0 on the shelf beside a
     * locator at 1: opening it corrects the shelf without waiting for the
     * page. A one-page comic never opened keeps no position and stays unread.
     */
    @Test
    fun anOldOnePageRecordIsCorrectedAndAnUnopenedBookStaysUnread() = runBlocking {
        val (legacy, legacySource) = importComic(pageCount = 1)
        val (unopened, unopenedSource) = importComic(pageCount = 1)
        try {
            val oldLocator = """{"href":"comic","type":"application/vnd.comicbook+zip","title":"第 1 / 1 页",""" +
                """"locations":{"fragments":["page=1"],"position":1,"progression":1,"totalProgression":1},""" +
                """"page":0,"totalProgression":1}"""
            graph.repository.updateReadingProgress(legacy.id, oldLocator, System.currentTimeMillis(), 0.0)
            assertEquals(0.0, checkNotNull(graph.repository.book(legacy.id)).lastReadProgress, 0.0)

            withSession(legacy.id) { session ->
                awaitSaved(legacy.id, page = 0, progress = 1.0)
                assertEquals(1.0, onMain { session.displayProgress }, 0.0)
            }

            val untouched = checkNotNull(graph.repository.book(unopened.id))
            assertEquals(0.0, untouched.lastReadProgress, 0.0)
            assertNull(untouched.locatorJson)
        } finally {
            graph.bookService.delete(legacy.id)
            graph.bookService.delete(unopened.id)
            legacySource.delete()
            unopenedSource.delete()
        }
    }

    private suspend fun readFirstAndLastPagesThenReopen(count: Int) {
        val (book, source) = importComic(count)
        val stored = graph.publicationStore.resolvePublication(book.publicationFileName)
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val storedSnapshot = PublicationIntegrity.capture(stored)
        val first = if (count == 1) 1.0 else 0.0
        try {
            assertEquals("comic", book.sourceFormat)
            assertEquals(0.0, checkNotNull(graph.repository.book(book.id)).lastReadProgress, 0.0)

            withSession(book.id) { session ->
                if (count == 1) {
                    // Open, but the page not yet on screen: nothing saved, still unread.
                    delay(500)
                    val unshown = checkNotNull(graph.repository.book(book.id))
                    assertNull("$count pages: a position before the page showed", unshown.locatorJson)
                    assertEquals(0.0, unshown.lastReadProgress, 0.0)
                    assertEquals(0.0, onMain { session.displayProgress }, 0.0)
                }

                onMain { session.pageSettled(0) }
                assertEquals("$count pages: footer on the first page", first, onMain { session.displayProgress }, 0.0)
                onMain { session.pause() }
                awaitSaved(book.id, page = 0, progress = first)

                onMain { session.pageSettled(count - 1) }
                assertEquals("$count pages: footer on the last page", 1.0, onMain { session.displayProgress }, 0.0)
                onMain { session.pause() }
                awaitSaved(book.id, page = count - 1, progress = 1.0)

                onMain { session.toggleBookmark() }
                val bookmark = awaitBookmark(book.id)
                assertEquals("$count pages: bookmark on the last page", 1.0, bookmark.progress, 0.0)
                assertEquals(count - 1, ComicReaderSession.rawPageIndex(bookmark.locatorJson, count))
            }

            // Leave and reopen: the same page, and the same figure saved again at once.
            withSession(book.id) { session ->
                assertEquals("$count pages: reopened page", count - 1, onMain { session.currentPage })
                assertEquals("$count pages: reopened footer", 1.0, onMain { session.displayProgress }, 0.0)
                delay(300)
                awaitSaved(book.id, page = count - 1, progress = 1.0)
            }

            assertTrue("$count pages: the imported file changed", PublicationIntegrity.isUnchanged(sourceSnapshot))
            assertTrue("$count pages: the stored copy changed", PublicationIntegrity.isUnchanged(storedSnapshot))
        } finally {
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private suspend fun withSession(bookId: String, block: suspend (ComicReaderSession) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val session = withContext(Dispatchers.Main) { ComicReaderSession(graph, bookId, scope) }
        try {
            var ready = false
            for (attempt in 0 until 100) {
                when (val state = onMain { session.loadState }) {
                    is ComicLoadState.Failed -> throw AssertionError("the comic did not open: ${state.message}")
                    is ComicLoadState.Ready -> ready = true
                    ComicLoadState.Loading -> Unit
                }
                if (ready) break
                delay(100)
            }
            assertTrue("the comic did not load within 10 seconds", ready)
            block(session)
        } finally {
            withContext(Dispatchers.Main) { session.close() }
            scope.cancel()
        }
    }

    /** Waits for Room to hold [page] at [progress], and checks the locator says the same. */
    private suspend fun awaitSaved(bookId: String, page: Int, progress: Double): LibraryBook {
        var last: LibraryBook? = null
        repeat(100) {
            val saved = graph.repository.book(bookId)
            last = saved
            val locator = saved?.locatorJson
            if (saved != null && locator != null &&
                ComicReaderSession.rawPageIndex(locator, Int.MAX_VALUE) == page &&
                saved.lastReadProgress == progress
            ) {
                val json = JSONObject(locator)
                assertEquals("top-level totalProgression", progress, json.getDouble("totalProgression"), 0.0)
                assertEquals(
                    "locations.totalProgression",
                    progress,
                    json.getJSONObject("locations").getDouble("totalProgression"),
                    0.0
                )
                return saved
            }
            delay(100)
        }
        throw AssertionError(
            "expected page $page at $progress; Room has ${last?.locatorJson} at ${last?.lastReadProgress}"
        )
    }

    private suspend fun awaitBookmark(bookId: String): ReadingBookmarkEntity {
        repeat(100) {
            graph.readerRecords.observeBookmarks(bookId).first().firstOrNull()?.let { return it }
            delay(100)
        }
        throw AssertionError("no bookmark was saved")
    }

    /** A CBZ of [pageCount] small pages; the ComicInfo title makes every file a new book. */
    private suspend fun importComic(pageCount: Int): Pair<LibraryBook, File> {
        val file = File(context.cacheDir, "jerreader-progress-$pageCount-${UUID.randomUUID()}.cbz")
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW, Color.CYAN)
        ZipOutputStream(file.outputStream()).use { zip ->
            for (index in 0 until pageCount) {
                zip.putNextEntry(ZipEntry("page_%02d.png".format(index + 1)))
                zip.write(png(colors[index % colors.size]))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("ComicInfo.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <ComicInfo><Title>进度 ${UUID.randomUUID()}</Title><Manga>No</Manga></ComicInfo>
                """.trimIndent().encodeToByteArray()
            )
            zip.closeEntry()
        }
        file.setLastModified(1_700_700_000_000)
        val book = graph.importService.importPublication(Uri.fromFile(file)).book
        return book to file
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }
}
