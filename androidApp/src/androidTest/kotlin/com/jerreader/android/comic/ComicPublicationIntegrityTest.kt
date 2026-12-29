package com.jerreader.android.comic

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.github.barteksc.pdfviewer.PDFView
import com.jerreader.android.AppGraph
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.reader.ReaderActivity
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryShelfKind
import com.jerreader.shared.library.LibraryShelfPolicy
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import com.jerreader.shared.library.LibraryBackupScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.pdf.PdfNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/**
 * 2.5.0 §3, 书籍文件不可变 on a device: the paths the shelf sections add
 * leave both the picked file and the library copy exactly as they were,
 * bytes and modification time (to the nanosecond where the platform reports
 * it, API 26+):
 *
 * - a text PDF opened in the reader and closed;
 * - a comic session turning pages, reading a tap and a box, and closing;
 * - a PDF switched to 按漫画阅读 and back, opened each way;
 * - a comic whose copy changed is refused before it is opened.
 *
 * The pager is stood in for by `pageSettled`, which is what it calls when a
 * page settles on screen; taps and boxes go through the session as the page
 * view sends them.
 */
@OptIn(ExperimentalReadiumApi::class)
class ComicPublicationIntegrityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val graph: AppGraph
        get() = (context.applicationContext as JerreaderApplication).graph

    @Test
    fun restoreRepairsMissingPdfAndBrokenComicKeepingLocalMarks() = runBlocking {
        for (comic in listOf(false, true)) {
            val ext = if (comic) "cbz" else "pdf"
            val source = File(context.cacheDir, "${UUID.randomUUID()}.$ext")
            if (comic) createCbz(source, 2) else createTextPdf(source)
            val before = snapshot(source)
            val book = graph.importService.importPublication(Uri.fromFile(source)).book
            val original = graph.publicationStore.resolvePublication(book.publicationFileName)
            val archive = File(context.cacheDir, "${UUID.randomUUID()}.zip")
            try {
                // Take a library-only backup BEFORE marking the book. Recreating
                // records from the archive cannot make this assertion pass.
                graph.backupService.writeArchiveTo(archive.outputStream(), setOf(LibraryBackupScope.LIBRARY))
                val records = graph.readerRecords
                val locator = """{"href":"page-1","locations":{"position":1}}"""
                check(records.toggleBookmark(book.id, book.id, book.title, locator, "第一页", "test", 0.3))
                val mark = records.saveAnnotation(book.id, book.title, locator, "test", "保留手写笔记", "yellow", "第一页", 0.3)
                val bookmark = records.observeBookmarks(book.id).first().single()
                val damaged = if (comic) {
                    check(original.setWritable(true))
                    original.writeText("broken")
                    snapshot(original)
                } else {
                    check(original.delete())
                    null
                }
                graph.backupService.restore(Uri.fromFile(archive))
                val local = checkNotNull(graph.repository.book(book.id))
                val copy = graph.publicationStore.resolvePublication(local.publicationFileName)
                val repaired = snapshot(copy)
                assertEquals(book.fingerprint, PublicationIntegrity.capture(copy).sha256)
                if (comic) withSession(book.id) { check(onMain { it.loadState } is ComicLoadState.Ready) }
                else openAndCloseInReader(book.id)
                graph.backupService.restore(Uri.fromFile(archive))
                assertEquals(local.publicationFileName, graph.repository.book(book.id)?.publicationFileName)
                assertEquals(mark, records.observeAnnotations(book.id).first().single())
                assertEquals(bookmark, records.observeBookmarks(book.id).first().single())
                assertEquals(repaired, snapshot(copy))
                assertEquals(before, snapshot(source))
                if (comic) assertEquals(damaged, snapshot(original))
            } finally {
                graph.bookService.delete(book.id)
                original.delete()
                archive.delete()
                source.delete()
            }
        }
    }

    @Test
    fun aTextPdfOpenedAndClosedInTheReaderStaysUnchanged() = runBlocking {
        val source = File(context.cacheDir, "jerreader-integrity-${UUID.randomUUID()}.pdf")
        createTextPdf(source)
        source.setLastModified(1_700_800_000_123)
        val sourceBefore = snapshot(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        try {
            assertEquals("pdf", book.sourceFormat)
            assertEquals(LibraryShelfKind.BOOKS, LibraryShelfKind.of(book.sourceFormat))
            assertEquals("the picked file changed on import", sourceBefore, snapshot(source))
            val stored = graph.publicationStore.resolvePublication(book.publicationFileName)
            val storedBefore = snapshot(stored)

            openAndCloseInReader(book.id)

            assertEquals("the picked file changed", sourceBefore, snapshot(source))
            assertEquals("the library copy changed", storedBefore, snapshot(stored))
        } finally {
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    @Test
    fun aComicSessionTurningPagesAndReadingLeavesTheFilesUnchanged() = runBlocking {
        val source = File(context.cacheDir, "jerreader-integrity-${UUID.randomUUID()}.cbz")
        createCbz(source, pageCount = 3)
        source.setLastModified(1_700_800_100_456)
        val sourceBefore = snapshot(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        try {
            assertEquals(BookFormat.COMIC_SOURCE_FORMAT, book.sourceFormat)
            assertEquals(LibraryShelfKind.COMICS, LibraryShelfKind.of(book.sourceFormat))
            val stored = graph.publicationStore.resolvePublication(book.publicationFileName)
            val storedBefore = snapshot(stored)

            withSession(book.id) { session ->
                for (page in 0 until 3) {
                    onMain { session.pageSettled(page) }
                    assertNotNull("page $page drew", onMain { session.bitmap(page) })
                }
                onMain { session.pageSettled(1) }
                // A tap in the middle of a page with no text, then a box:
                // both read the page from the library copy.
                onMain { session.tap(1, Offset(0.5f, 0.5f), ComicTapZone.MIDDLE, SystemClock.uptimeMillis()) }
                delay(1_500)
                // Release in the same dispatch as down. The blank page has no
                // selectable text, so the pending path must submit one exact box.
                val rect = ComicUnitRect(0.2, 0.2, 0.5, 0.5)
                onMain {
                    session.pressText(1, Offset(0.2f, 0.2f))
                    session.endPress(Offset(0.7f, 0.7f), rect)
                }
                kotlinx.coroutines.withTimeout(30_000) {
                    while (onMain { session.noticeTypingTarget?.bounds != rect && session.card?.block?.bounds != rect }) {
                        delay(100)
                    }
                }
                onMain { session.pause() }
            }
            awaitClosedCheck()

            assertEquals("the picked file changed", sourceBefore, snapshot(source))
            assertEquals("the library copy changed", storedBefore, snapshot(stored))
        } finally {
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    @Test
    fun aPdfSwitchedToComicAndBackOpensBothWaysUnchanged() = runBlocking {
        val source = File(context.cacheDir, "jerreader-integrity-${UUID.randomUUID()}.pdf")
        createTextPdf(source)
        source.setLastModified(1_700_800_200_789)
        val sourceBefore = snapshot(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        try {
            val stored = graph.publicationStore.resolvePublication(book.publicationFileName)
            val storedBefore = snapshot(stored)

            openAndCloseInReader(book.id)
            assertEquals("the copy changed in the PDF reader", storedBefore, snapshot(stored))

            // 按漫画阅读 on: only the record changes, and the book moves to 漫画.
            graph.repository.updateSourceFormat(book.id, BookFormat.COMIC_SOURCE_FORMAT)
            val asComic = checkNotNull(graph.repository.book(book.id))
            assertEquals(book.publicationFileName, asComic.publicationFileName)
            assertEquals(LibraryShelfKind.COMICS, LibraryShelfKind.of(asComic.sourceFormat))
            assertEquals("已移到漫画", LibraryShelfPolicy.moveNotice(book.sourceFormat, asComic.sourceFormat))
            withSession(book.id) { session ->
                onMain { session.pageSettled(0) }
                assertNotNull("the PDF page drew as a comic page", onMain { session.bitmap(0) })
                onMain { session.pause() }
            }
            awaitClosedCheck()
            assertEquals("the copy changed in the comic reader", storedBefore, snapshot(stored))

            // And off again: back to 书籍, read as a PDF.
            graph.repository.updateSourceFormat(book.id, "pdf")
            val asPdf = checkNotNull(graph.repository.book(book.id))
            assertEquals(LibraryShelfKind.BOOKS, LibraryShelfKind.of(asPdf.sourceFormat))
            assertEquals("已移到小说", LibraryShelfPolicy.moveNotice(asComic.sourceFormat, asPdf.sourceFormat))
            openAndCloseInReader(book.id)

            assertEquals("the picked file changed", sourceBefore, snapshot(source))
            assertEquals("the library copy changed", storedBefore, snapshot(stored))
        } finally {
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    @Test
    fun aComicWhoseCopyChangedIsRefusedBeforeItOpens() = runBlocking {
        val source = File(context.cacheDir, "jerreader-integrity-${UUID.randomUUID()}.cbz")
        createCbz(source, pageCount = 1)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        val stored = graph.publicationStore.resolvePublication(book.publicationFileName)
        val recorded = stored.lastModified()
        try {
            // Only the time moves; the bytes are still the imported ones.
            assertTrue(stored.setLastModified(recorded + 2_000))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val session = withContext(Dispatchers.Main) { ComicReaderSession(graph, book.id, scope) }
            try {
                var state: ComicLoadState = ComicLoadState.Loading
                for (attempt in 0 until 100) {
                    state = onMain { session.loadState }
                    if (state != ComicLoadState.Loading) break
                    delay(100)
                }
                assertTrue("a changed copy must not open: $state", state is ComicLoadState.Failed)
                assertEquals(
                    "漫画副本在打开前已发生变化。请保留书架记录，到「设置 → 备份与恢复」选择含这本书的完好备份。",
                    (state as ComicLoadState.Failed).message
                )
            } finally {
                withContext(Dispatchers.Main) { session.close() }
                scope.cancel()
            }
        } finally {
            stored.setLastModified(recorded)
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    // MARK: Helpers

    /** Bytes, the millisecond time every API reports, and nanoseconds where there are any. */
    private data class FileSnapshot(val sha256: String, val lastModified: Long, val nanoseconds: Long?)

    private fun snapshot(file: File): FileSnapshot {
        val capture = PublicationIntegrity.capture(file)
        val nanoseconds = if (Build.VERSION.SDK_INT >= 26) {
            java.nio.file.Files.getLastModifiedTime(file.toPath()).to(TimeUnit.NANOSECONDS)
        } else {
            null
        }
        return FileSnapshot(capture.sha256, capture.lastModified, nanoseconds)
    }

    /** The session's own check after closing runs on the app's scope; let it finish first. */
    private suspend fun awaitClosedCheck() = delay(500)

    private suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main) { block() }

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

    /** Opens the book in ReaderActivity, waits for the PDF to lay out, and closes it. */
    private fun openAndCloseInReader(bookId: String) {
        val intent = Intent(context, ReaderActivity::class.java)
            .putExtra(ReaderActivity.EXTRA_BOOK_ID, bookId)
        ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
            var pages = 0
            for (attempt in 0 until 200) {
                scenario.onActivity { activity -> pages = pdfView(activity)?.pageCount ?: 0 }
                if (pages > 0) break
                SystemClock.sleep(100)
            }
            assertEquals("the PDF did not lay out", PDF_PAGES, pages)
            SystemClock.sleep(500)
        }
        // ReaderActivity checks the copy again after closing, off the main thread.
        SystemClock.sleep(500)
    }

    private fun pdfView(activity: ReaderActivity): PDFView? =
        activity.supportFragmentManager.fragments
            .filterIsInstance<PdfNavigatorFragment<*, *>>()
            .firstOrNull { it.view != null }
            ?.publicationView
            ?.let(::findPdfView)

    private fun findPdfView(view: View): PDFView? {
        if (view is PDFView) return view
        if (view !is ViewGroup) return null
        for (index in 0 until view.childCount) findPdfView(view.getChildAt(index))?.let { return it }
        return null
    }

    private fun createTextPdf(file: File) {
        val document = PdfDocument()
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 30f
            }
            for (index in 0 until PDF_PAGES) {
                val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawText("Integrity page ${index + 1} ${UUID.randomUUID()}", 60f, 80f, paint)
                document.finishPage(page)
            }
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    /** A CBZ of plain pages; the ComicInfo title makes every file a new book. */
    private fun createCbz(file: File, pageCount: Int) {
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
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
                <ComicInfo><Title>完整性 ${UUID.randomUUID()}</Title><Manga>No</Manga></ComicInfo>
                """.trimIndent().encodeToByteArray()
            )
            zip.closeEntry()
        }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(48, 64, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    private companion object {
        const val PDF_PAGES = 2
    }
}
