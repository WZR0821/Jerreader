package com.jerreader.android.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.system.Os
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.comic.ComicArchive
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.comic.ComicPageProgress
import com.jerreader.android.comic.ComicPageSource
import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.android.comic.ComicUnitRect
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.android.data.RoomLibraryRepository
import com.jerreader.android.library.ComicEpubLayout.Issue
import com.jerreader.android.reader.ReadiumEnvironment
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryImportOutcome
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.readium.r2.shared.util.Url

/**
 * 2.2.2 P1 导入完整性 on a device, the same cases and expectations as iOS
 * `ComicEPUBImportTests`: an image EPUB keeps every picture through both
 * entrances (Readium when chosen normally, one CBZ page per picture when
 * 漫画 is chosen), layouts a comic would not keep are refused with the
 * reason and open as they are, a failed or cancelled conversion leaves
 * nothing, books stay untouched to the nanosecond, and a comic 2.2.1 made
 * with pages missing is rebuilt from its EPUB with what was kept moved onto
 * the right pages. No network.
 */
class ComicEpubImportTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    // MARK: Pages per spine document

    @Test
    fun explicitComicKeepsEveryPictureOfDocumentsWithOneTwoThreeAndFiveImages() = runBlocking {
        TestLibrary(context).use { files ->
            val images = (0 until 11).map { TestImage("images/p$it.png", png(it)) }
            var next = 0
            val documents = listOf(1, 2, 3, 5).map { count ->
                (0 until count).joinToString("") { """<div><img src="images/p${next++}.png" alt=""/></div>""" }
            }
            val source = writeEpub(File(files.root, "counts.epub"), documents, images)

            TestLibrary(context).use { library ->
                val comic = library.importer.importPublication(Uri.fromFile(source), asComic = true).book
                assertEquals("comic", comic.sourceFormat)
                assertEquals(images.map { sha256(it.bytes) }, library.pageFingerprints(comic))
            }

            // Chosen normally, several pictures on a page stay with Readium,
            // which shows all of them.
            TestLibrary(context).use { library ->
                val plain = library.importer.importPublication(Uri.fromFile(source)).book
                assertEquals("epub", plain.sourceFormat)
                library.assertReadiumShowsAllPictures(plain, documents = 4, images = images)
            }
        }
    }

    @Test
    fun fourPicturesInTwoDocumentsShowInFullThroughBothEntrances() = runBlocking {
        // The 2026-12-02 review fixture: the first spine document references
        // p0–p2, the second p3; 2.2.1 kept pictures 1, 2 and 4.
        TestLibrary(context).use { files ->
            val images = (0 until 4).map { TestImage("p$it.png", png(it)) }
            val source = writeEpub(
                File(files.root, "ComicAudit.epub"),
                listOf(
                    """<img alt="" src="p0.png"/><img alt="" src="p1.png"/><img alt="" src="p2.png"/>""",
                    """<img alt="" src="p3.png"/>"""
                ),
                images,
                fixedLayout = false
            )

            TestLibrary(context).use { library ->
                val comic = library.importer.importPublication(Uri.fromFile(source), asComic = true).book
                val pages = library.pageFingerprints(comic)
                assertEquals(4, pages.size)
                assertEquals(images.map { sha256(it.bytes) }, pages)
            }

            TestLibrary(context).use { library ->
                val plain = library.importer.importPublication(Uri.fromFile(source)).book
                assertEquals("epub", plain.sourceFormat)
                library.assertReadiumShowsAllPictures(plain, documents = 2, images = images)
            }
        }
    }

    @Test
    fun onePicturePerDocumentStaysAComicAndKeepsARepeatedPicture() = runBlocking {
        TestLibrary(context).use { library ->
            val a = TestImage("a.png", png(1))
            val b = TestImage("b.png", png(2))
            val source = writeEpub(
                File(library.root, "repeated.epub"),
                listOf(
                    """<img src="a.png" alt=""/>""",
                    """<img src="a.png" alt=""/>""",
                    // The SVG wrapper fixed-layout manga use: one whole picture.
                    """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 12 18"><image width="12" height="18" xlink:href="b.png"/></svg>""",
                    """<img src="a.png" alt=""/>"""
                ),
                listOf(a, b)
            )
            val imported = library.importer.importPublication(Uri.fromFile(source)).book
            assertEquals("comic", imported.sourceFormat)
            assertEquals(listOf(a, a, b, a).map { sha256(it.bytes) }, library.pageFingerprints(imported))
        }
    }

    // MARK: Layouts a comic would not keep

    @Test
    fun unsupportedLayoutsStayWithReadiumAndExplicitComicExplainsWhy() = runBlocking {
        val a = TestImage("a.png", png(3))
        val b = TestImage("b.png", png(4))
        val svg = """xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink""""
        data class Case(val name: String, val documents: List<String>, val number: Int, val issue: Issue)
        val cases = listOf(
            Case(
                "svg-crop",
                listOf(
                    """<svg $svg viewBox="0 0 6 18"><image width="12" height="18" xlink:href="a.png"/></svg>""",
                    """<svg $svg viewBox="6 0 6 18"><image width="12" height="18" xlink:href="a.png"/></svg>"""
                ),
                1,
                Issue.SVG_LAYOUT
            ),
            Case(
                "cover-decoration",
                listOf(
                    """<img src="a.png" alt="" style="width:100%"/><img src="b.png" alt="" style="position:absolute; top:4%; right:4%; width:20%"/>""",
                    """<img src="b.png" alt=""/>"""
                ),
                1,
                Issue.POSITIONED_LAYOUT
            ),
            Case(
                "mixed-text",
                listOf(
                    """<img src="a.png" alt=""/>""",
                    """<h1>第二章</h1><p>雨はなかなか止まなかった。</p><img src="b.png" alt=""/>"""
                ),
                2,
                Issue.VISIBLE_TEXT
            ),
            Case(
                "missing-image",
                listOf(
                    """<img src="a.png" alt=""/>""",
                    """<img src="missing.png" alt=""/>"""
                ),
                2,
                Issue.MISSING_IMAGE
            )
        )
        for (case in cases) {
            TestLibrary(context).use { files ->
                val source = writeEpub(File(files.root, "${case.name}.epub"), case.documents, listOf(a, b))

                TestLibrary(context).use { library ->
                    try {
                        library.importer.importPublication(Uri.fromFile(source), asComic = true)
                        fail("${case.name}: expected an unsupported layout")
                    } catch (error: LibraryImportException.ComicLayoutUnsupported) {
                        assertEquals(case.name, case.number, error.documentNumber)
                        assertEquals(case.name, case.issue, error.issue)
                        assertTrue(case.name, error.message.orEmpty().contains("用原版打开"))
                    }
                    library.assertNoLibraryFiles(case.name)

                    // 用原版打开: the same file as it is.
                    val original = library.importer.importPublication(
                        Uri.fromFile(source),
                        asComic = true,
                        keepsOriginalLayout = true
                    ).book
                    assertEquals(case.name, "epub", original.sourceFormat)
                }

                TestLibrary(context).use { library ->
                    val plain = library.importer.importPublication(Uri.fromFile(source)).book
                    assertEquals(case.name, "epub", plain.sourceFormat)
                }
            }
        }
    }

    // MARK: Failures leave nothing

    @Test
    fun failureOnTheLastPageOrCancellationLeavesNoHalfBook() = runBlocking {
        TestLibrary(context).use { library ->
            val comics = library.comicImporter()
            val pages = (0 until 3).map { png(it) }

            try {
                comics.writeArchive("Half.epub", "Half", null, "ja", ComicReadingDirection.RIGHT_TO_LEFT, pages.size) { index ->
                    if (index == pages.size - 1) throw LibraryImportException.InvalidComic
                    pages[index] to "png"
                }
                fail("Expected the last page to fail")
            } catch (error: LibraryImportException) {
                assertEquals(LibraryImportException.InvalidComic, error)
            }
            library.assertNoLibraryFiles("last page")

            // Cancelled while the last page is being read.
            val reachedLastPage = CompletableDeferred<Unit>()
            val writing = async(Dispatchers.IO) {
                comics.writeArchive("Cancelled.epub", "Cancelled", null, "ja", ComicReadingDirection.RIGHT_TO_LEFT, pages.size) { index ->
                    if (index == pages.size - 1) {
                        reachedLastPage.complete(Unit)
                        awaitCancellation()
                    }
                    pages[index] to "png"
                }
            }
            reachedLastPage.await()
            writing.cancel()
            try {
                writing.await()
                fail("Expected a cancellation")
            } catch (error: CancellationException) {
                // Expected.
            }
            library.assertNoLibraryFiles("cancelled")

            // A complete one still goes through and checks out.
            val complete = comics.writeArchive("Complete.epub", "Complete", null, "ja", ComicReadingDirection.RIGHT_TO_LEFT, pages.size) { index ->
                pages[index] to "png"
            }
            assertEquals(pages.map(::sha256), complete.pageFingerprints)
            val stored = library.store.commit(complete.staged, "complete")
            assertEquals(pages.map(::sha256), cbzPageFingerprints(library.store.resolvePublication(stored.fileName)))
            assertEquals(emptyList<String>(), library.directory("publication-staging"))
        }
    }

    // MARK: Books are read-only inputs

    @Test
    fun comicImportOpenAndCloseKeepSourceAndLibraryCopyUnchangedToTheNanosecond() = runBlocking {
        TestLibrary(context).use { library ->
            val images = (0 until 3).map { TestImage("p$it.png", png(it + 20)) }
            val source = writeEpub(
                File(library.root, "immutable.epub"),
                images.map { """<img src="${it.path}" alt=""/>""" },
                images
            )
            setModificationTime(source, seconds = 1_700_000_000, nanoseconds = 123_456_789)
            val sourceBefore = snapshot(source)

            val imported = library.importer.importPublication(Uri.fromFile(source))
            assertTrue(imported is LibraryImportOutcome.Imported)
            assertEquals("comic", imported.book.sourceFormat)
            val copy = library.store.resolvePublication(imported.book.publicationFileName)
            setModificationTime(copy, seconds = 1_700_000_100, nanoseconds = 987_654_321)
            val copyBefore = snapshot(copy)

            // Open, draw every page, close: what the comic reader does.
            ComicPageSource.open(copy).use { pages ->
                assertEquals(images.size, pages.pageCount)
                for (index in 0 until pages.pageCount) assertNotNull(pages.bitmap(index))
            }
            assertEquals(images.map { sha256(it.bytes) }, cbzPageFingerprints(copy))

            assertEquals(sourceBefore, snapshot(source))
            assertEquals(copyBefore, snapshot(copy))

            // Importing it again finds the book already on the shelf.
            val again = library.importer.importPublication(Uri.fromFile(source))
            assertTrue(again is LibraryImportOutcome.AlreadyImported)
            assertEquals(imported.book.id, again.book.id)
            assertEquals(sourceBefore, snapshot(source))
            assertEquals(copyBefore, snapshot(copy))
            assertEquals(listOf(copy.name), library.directory("publications"))
            assertEquals(emptyList<String>(), library.directory("publication-staging"))
        }
    }

    // MARK: Rebuilding a comic imported with pages missing

    @Test
    fun rebuildingALeakyComicMovesPositionBookmarksAndStateOntoTheRightPages() = runBlocking {
        TestLibrary(context).use { library ->
            val images = (0 until 4).map { TestImage("p$it.png", png(it + 40)) }
            val source = writeEpub(
                File(library.root, "leaky.epub"),
                listOf(
                    """<img alt="" src="p0.png"/><img alt="" src="p1.png"/><img alt="" src="p2.png"/>""",
                    """<img alt="" src="p3.png"/>"""
                ),
                images,
                fixedLayout = false
            )
            val sourceFingerprint = sha256(source.readBytes())

            // The copy 2.2.1 made: pictures 1, 2 and 4.
            val leaky = listOf(images[0], images[1], images[3])
            val written = library.comicImporter().writeArchive(
                "leaky.epub", "Leaky", "Tester", "en", ComicReadingDirection.LEFT_TO_RIGHT, leaky.size
            ) { index -> leaky[index].bytes to "png" }
            val bookId = UUID.randomUUID().toString()
            val old = library.store.commit(written.staged, bookId)
            val oldFile = library.store.resolvePublication(old.fileName)
            val oldBefore = snapshot(oldFile)
            library.repository.add(
                LibraryBook(
                    id = bookId,
                    title = "Leaky",
                    author = "Tester",
                    language = "en",
                    publicationFileName = old.fileName,
                    coverFileName = null,
                    fingerprint = written.staged.snapshot.sha256,
                    fileSize = oldFile.length(),
                    publicationLastModified = old.snapshot.lastModified,
                    importedAtEpochMillis = 1_700_000_000_000,
                    lastOpenedAtEpochMillis = 1_700_000_100_000,
                    locatorJson = ComicPageProgress.locatorJson(2, 3, isPdf = false),
                    preferencesJson = null,
                    sourceFormat = "comic",
                    sourceFingerprint = sourceFingerprint,
                    lastReadProgress = 1.0
                )
            )
            val records = library.database.readerRecordDao()
            for (page in listOf(0, 2)) {
                records.upsertBookmark(
                    ReadingBookmarkEntity(
                        id = UUID.randomUUID().toString(),
                        bookmarkKey = ComicRepairService.comicBookmarkKey(bookId, page),
                        bookId = bookId,
                        bookTitle = "Leaky",
                        locatorJson = ComicPageProgress.locatorJson(page, 3, isPdf = false),
                        chapterTitle = "第 ${page + 1} 页",
                        excerpt = "第 ${page + 1} / 3 页",
                        progress = page / 2.0,
                        createdAtEpochMillis = 1_700_000_200_000
                    )
                )
            }
            library.states.update(bookId) { state ->
                state.copy(notText = mapOf(2 to listOf(ComicUnitRect(0.1, 0.1, 0.2, 0.2))))
            }
            val repair = library.repairService()

            // A different EPUB is refused before anything is written.
            val other = writeEpub(File(library.root, "other.epub"), listOf("""<img alt="" src="p0.png"/>"""), listOf(images[0]))
            try {
                repair.prepare(bookId, Uri.fromFile(other))
                fail("Expected a different-source error")
            } catch (error: ComicRepairException) {
                assertEquals(ComicRepairException.DifferentSource, error)
            }
            assertEquals(listOf(old.fileName), library.directory("publications"))
            assertEquals(emptyList<String>(), library.directory("publication-staging"))

            val plan = repair.prepare(bookId, Uri.fromFile(source))
            assertEquals(3, plan.oldPageCount)
            assertEquals(4, plan.newPageCount)
            assertEquals(listOf(0, 1, 3), plan.pageMapping)
            assertNotEquals(old.fileName, plan.newPublication.fileName)
            assertEquals(oldBefore, snapshot(oldFile))
            assertEquals(4, plan.mappedRecords)
            assertEquals(0, plan.unmappedRecords)
            assertTrue(plan.message.startsWith("页数 3→4，可映射 4 条，无法映射 0 条。"))
            // Nothing of the book has changed yet.
            assertEquals(old.fileName, library.repository.book(bookId)?.publicationFileName)

            val result = repair.apply(plan)
            assertTrue(result.stateSaved)
            assertTrue(result.oldCopyRemoved)
            assertEquals("《Leaky》现在共 4 页。", result.message)
            val book = checkNotNull(library.repository.book(bookId))
            assertEquals(plan.newPublication.fileName, book.publicationFileName)
            assertEquals(plan.newPublication.snapshot.sha256, book.fingerprint)
            assertEquals(sourceFingerprint, book.sourceFingerprint)
            val newFile = library.store.resolvePublication(book.publicationFileName)
            assertEquals(newFile.lastModified(), book.publicationLastModified)
            assertEquals(newFile.length(), book.fileSize)
            assertEquals(3, ComicPageRemap.pageIndex(book.locatorJson, 4))
            assertEquals(1.0, book.lastReadProgress, 0.0)
            val bookmarks = records.bookmarksForBook(bookId).sortedBy { it.progress }
            assertEquals(listOf(0, 3), bookmarks.map { ComicPageRemap.pageIndex(it.locatorJson, 4) })
            assertEquals(
                listOf(ComicRepairService.comicBookmarkKey(bookId, 0), ComicRepairService.comicBookmarkKey(bookId, 3)),
                bookmarks.map { it.bookmarkKey }
            )
            assertEquals(listOf("第 1 页", "第 4 页"), bookmarks.map { it.chapterTitle })
            assertEquals(listOf("第 1 / 4 页", "第 4 / 4 页"), bookmarks.map { it.excerpt })
            assertEquals(listOf(0.0, 1.0), bookmarks.map { it.progress })
            assertEquals(setOf(3), library.states.state(bookId).notText.keys)

            // The old copy is gone; the new one shows every picture.
            assertEquals(listOf(book.publicationFileName), library.directory("publications"))
            assertEquals(images.map { sha256(it.bytes) }, cbzPageFingerprints(newFile))

            // Nothing is left to rebuild, and checking leaves nothing behind.
            try {
                repair.prepare(bookId, Uri.fromFile(source))
                fail("Expected the book to be up to date")
            } catch (error: ComicRepairException.UpToDate) {
                assertEquals(4, error.pageCount)
            }
            assertEquals(listOf(book.publicationFileName), library.directory("publications"))
            assertEquals(emptyList<String>(), library.directory("publication-staging"))
        }
    }

    @Test
    fun cancellingARebuildKeepsTheBookOnItsCopy() = runBlocking {
        TestLibrary(context).use { library ->
            val images = (0 until 2).map { TestImage("p$it.png", png(it + 60)) }
            val source = writeEpub(
                File(library.root, "two.epub"),
                listOf("""<img alt="" src="p0.png"/><img alt="" src="p1.png"/>"""),
                images
            )
            val written = library.comicImporter().writeArchive(
                "two.epub", "Two", null, "ja", ComicReadingDirection.RIGHT_TO_LEFT, 1
            ) { images[0].bytes to "png" }
            val bookId = UUID.randomUUID().toString()
            val old = library.store.commit(written.staged, bookId)
            val oldFile = library.store.resolvePublication(old.fileName)
            library.repository.add(
                LibraryBook(
                    id = bookId,
                    title = "Two",
                    author = null,
                    language = "ja",
                    publicationFileName = old.fileName,
                    coverFileName = null,
                    fingerprint = written.staged.snapshot.sha256,
                    fileSize = oldFile.length(),
                    publicationLastModified = old.snapshot.lastModified,
                    importedAtEpochMillis = 1_700_000_000_000,
                    lastOpenedAtEpochMillis = null,
                    locatorJson = null,
                    preferencesJson = null,
                    sourceFormat = "comic",
                    sourceFingerprint = sha256(source.readBytes())
                )
            )
            val repair = library.repairService()
            val plan = repair.prepare(bookId, Uri.fromFile(source))
            assertEquals(1, plan.oldPageCount)
            assertEquals(2, plan.newPageCount)
            assertEquals(ComicRepairPlan.message(1, 2, 0, 0), plan.message)

            // 取消.
            repair.discard(plan)
            assertEquals(listOf(old.fileName), library.directory("publications"))
            assertEquals(old.fileName, library.repository.book(bookId)?.publicationFileName)
            assertEquals(emptyList<String>(), library.directory("publication-staging"))

            // An imported CBZ (its copy is the picked file) is not offered.
            assertTrue(ComicRepairService.canRegenerate(checkNotNull(library.repository.book(bookId))))
            assertTrue(
                !ComicRepairService.canRegenerate(
                    checkNotNull(library.repository.book(bookId)).copy(sourceFingerprint = written.staged.snapshot.sha256)
                )
            )
        }
    }
}

// MARK: Helpers

private class TestImage(val path: String, val bytes: ByteArray)

private data class TestSnapshot(val sha256: String, val seconds: Long, val nanoseconds: Long)

/** A throwaway library: its own files, an in-memory database, the real services. */
private class TestLibrary(context: Context) : Closeable {
    val root: File = File(context.cacheDir, "comic-epub-${UUID.randomUUID()}").apply { mkdirs() }
    val database: JerreaderDatabase = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).build()
    val repository = RoomLibraryRepository(database.bookDao(), database)
    val store = ImmutablePublicationStore(context, root)
    val readium = ReadiumEnvironment(context)
    val states = ComicBookStateStore(context, root)
    val importer = LibraryImportService(store, readium, repository, states)

    fun comicImporter() = ComicImporter(store, readium, repository, states) { 1_700_000_000_000 }

    fun repairService() = ComicRepairService(store, readium, database, repository, states)

    /** The file names in one of the library's directories. */
    fun directory(name: String): List<String> =
        File(root, name).listFiles().orEmpty().map { it.name }.sorted()

    fun assertNoLibraryFiles(label: String) {
        for (name in listOf("publication-staging", "publications", "covers")) {
            assertEquals("$label: $name", emptyList<String>(), directory(name))
        }
    }

    fun pageFingerprints(book: LibraryBook): List<String> =
        cbzPageFingerprints(store.resolvePublication(book.publicationFileName))

    suspend fun assertReadiumShowsAllPictures(book: LibraryBook, documents: Int, images: List<TestImage>) {
        val file = store.resolvePublication(book.publicationFileName)
        val asset = checkNotNull(readium.assetRetriever.retrieve(file).getOrNull())
        val publication = checkNotNull(readium.publicationOpener.open(asset, allowUserInteraction = false).getOrNull())
        try {
            assertEquals(documents, publication.readingOrder.size)
            for (image in images) {
                val url = checkNotNull(Url("OEBPS/${image.path}"))
                val resource = checkNotNull(publication.get(url)) { image.path }
                val bytes = try {
                    resource.read().getOrNull()
                } finally {
                    resource.close()
                }
                assertTrue(image.path, bytes != null && bytes.contentEquals(image.bytes))
            }
        } finally {
            publication.close()
        }
    }

    override fun close() {
        database.close()
        root.walkBottomUp().forEach { file ->
            file.setWritable(true)
            file.delete()
        }
    }
}

/** A small PNG whose bytes differ for every index, as iOS `comicTestPNG`. */
private fun png(index: Int): ByteArray {
    val bitmap = Bitmap.createBitmap(12, 18, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(
        Color.HSVToColor(floatArrayOf((index % 24) * 15f, 0.85f, maxOf(0.95f - (index / 24) * 0.2f, 0.2f)))
    )
    bitmap.setPixel(index % 12, (index / 12) % 18, Color.BLACK)
    return ByteArrayOutputStream().use { output ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        bitmap.recycle()
        output.toByteArray()
    }
}

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

/** Every page of a CBZ in the order the comic reader shows them, as SHA-256. */
private fun cbzPageFingerprints(file: File): List<String> =
    ComicArchive.open(file).use { zip ->
        ComicArchive.pageEntries(zip).map { name -> sha256(zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }) }
    }

/** The bytes and the modification time to the nanosecond, where the system has it. */
private fun snapshot(file: File): TestSnapshot {
    val stat = Os.stat(file.absolutePath)
    val (seconds, nanoseconds) = if (Build.VERSION.SDK_INT >= 27) {
        stat.st_mtim.tv_sec to stat.st_mtim.tv_nsec
    } else {
        stat.st_mtime to 0L
    }
    return TestSnapshot(sha256(file.readBytes()), seconds, nanoseconds)
}

private fun setModificationTime(file: File, seconds: Long, nanoseconds: Long) {
    if (Build.VERSION.SDK_INT >= 26) {
        Files.setLastModifiedTime(file.toPath(), FileTime.from(Instant.ofEpochSecond(seconds, nanoseconds)))
    } else {
        file.setLastModified(seconds * 1_000 + nanoseconds / 1_000_000)
    }
}

/**
 * An EPUB 3 laid out as iOS `writeComicTestEPUB` writes it: `OEBPS/page-N.xhtml`
 * with [documents] as their bodies, the pictures beside them, a nav document.
 */
private fun writeEpub(file: File, documents: List<String>, images: List<TestImage>, fixedLayout: Boolean = true): File {
    val manifest = mutableListOf("""<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
    val spine = mutableListOf<String>()
    documents.forEachIndexed { index, _ ->
        manifest += """<item id="page${index + 1}" href="page-${index + 1}.xhtml" media-type="application/xhtml+xml"/>"""
        spine += """<itemref idref="page${index + 1}"/>"""
    }
    images.forEachIndexed { index, image ->
        manifest += """<item id="image${index + 1}" href="${image.path}" media-type="image/png"/>"""
    }
    val layout = if (fixedLayout) """<meta property="rendition:layout">pre-paginated</meta>""" else ""
    // Built line by line: an indent left in front of `<?xml` would make the package unreadable.
    val opf = listOf(
        """<?xml version="1.0" encoding="UTF-8"?>""",
        """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id">""",
        """  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""",
        """    <dc:identifier id="book-id">urn:uuid:${UUID.randomUUID()}</dc:identifier>""",
        """    <dc:title>Comic Test</dc:title>""",
        """    <dc:language>en</dc:language>""",
        """    <meta property="dcterms:modified">2026-12-02T00:00:00Z</meta>""",
        "    $layout",
        "  </metadata>",
        "  <manifest>",
        manifest.joinToString("\n") { "    $it" },
        "  </manifest>",
        "  <spine>",
        spine.joinToString("\n") { "    $it" },
        "  </spine>",
        "</package>"
    ).joinToString("\n")
    ZipOutputStream(FileOutputStream(file)).use { zip ->
        zip.putStored("mimetype", "application/epub+zip".toByteArray())
        zip.putDeflated(
            "META-INF/container.xml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
            """.trimIndent()
        )
        zip.putDeflated("OEBPS/content.opf", opf)
        zip.putDeflated(
            "OEBPS/nav.xhtml",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <head><title>Contents</title></head>
              <body><nav epub:type="toc"><ol><li><a href="page-1.xhtml">Start</a></li></ol></nav></body>
            </html>
            """.trimIndent()
        )
        documents.forEachIndexed { index, body ->
            zip.putDeflated(
                "OEBPS/page-${index + 1}.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xmlns:xlink="http://www.w3.org/1999/xlink">
  <head><meta charset="utf-8"/><title>Page ${index + 1}</title></head>
  <body>$body</body>
</html>"""
            )
        }
        images.forEach { image -> zip.putStored("OEBPS/${image.path}", image.bytes) }
    }
    return file
}

private fun ZipOutputStream.putStored(path: String, bytes: ByteArray) {
    val entry = ZipEntry(path)
    entry.method = ZipEntry.STORED
    entry.size = bytes.size.toLong()
    entry.compressedSize = bytes.size.toLong()
    entry.crc = CRC32().apply { update(bytes) }.value
    putNextEntry(entry)
    write(bytes)
    closeEntry()
}

private fun ZipOutputStream.putDeflated(path: String, text: String) {
    putNextEntry(ZipEntry(path))
    write(text.toByteArray())
    closeEntry()
}
