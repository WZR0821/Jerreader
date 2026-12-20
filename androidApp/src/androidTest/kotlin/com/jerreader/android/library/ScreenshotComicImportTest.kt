package com.jerreader.android.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.comic.ComicArchive
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.comic.ComicCorrection
import com.jerreader.android.comic.ComicPageProgress
import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.android.comic.ComicStateEdit
import com.jerreader.android.comic.ComicUnitRect
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.android.data.RoomLibraryRepository
import com.jerreader.android.reader.ReadiumEnvironment
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryRepository
import com.jerreader.shared.manga.ScreenshotBlankKind
import com.jerreader.shared.manga.ScreenshotComicRules
import com.jerreader.shared.manga.ScreenshotDuplicate
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 截图成册 (2.6.0) on a device, through the service the confirmation page
 * uses, with screenshots drawn here and picked as files: the order, the
 * black picture left out, pages at their own size, the comic recognised as
 * a screenshot comic, the way chosen kept, and pictures added after the page
 * being read with position, bookmarks, 原文修订 and 这不是字 on their pages
 * and the old copy gone. The picked files are only read. No network.
 */
class ScreenshotComicImportTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun editorUsesSameSeamsInPreviewAndExportAndLeavesSourcesIntact() = runBlocking {
        ScreenshotTestLibrary(context).use { library ->
            val files = listOf(library.picture("first.png", screenshot(1)), library.picture("second.png", screenshot(2)))
            val before = files.map { it.readBytes() to it.lastModified() }
            val picks = library.service.readPicks(files.map { Uri.fromFile(it) })
            for (preview in listOf(true, false)) {
                val original = EditPage().render(library.service, picks[0], null, preview)
                val enhanced = EditPage(scan = true).render(library.service, picks[0], null, preview, reviewed = true)
                assertEquals(original.width, enhanced.width)
                assertEquals(original.height, enhanced.height)
                original.recycle()
                enhanced.recycle()
            }
            for (seam in listOf(0f, .05f, .15f, -.05f)) {
                val recipe = EditPage(merge = true, joint = seam, swap = seam < 0f, rise = .02f)
                val preview = recipe.render(library.service, picks[0], picks[1], true)
                val export = recipe.render(library.service, picks[0], picks[1], false)
                assertEquals(preview.width.toDouble()/preview.height, export.width.toDouble()/export.height, .008)
                preview.recycle()
                export.recycle()
            }
            val mesh = EditPage(edge = .09f, gutter = -.09f, spine = .3f).mesh(720,1080)
            for (i in 0..100) for (j in 1..100) {
                val x = i / 100.0
                val y = j / 100.0
                assertTrue(mesh.point(x,y).y > mesh.point(x,y-.01).y)
                assertTrue(mesh.point(y,x).x > mesh.point(y-.01,x).x)
            }
            files.forEachIndexed { i, file ->
                assertTrue(before[i].first.contentEquals(file.readBytes()))
                assertEquals(before[i].second, file.lastModified())
            }
        }
    }

    @Test
    fun failedShelfInsertCleansTheArchiveAndStateBeforeRetry() = runBlocking<Unit> {
        ScreenshotTestLibrary(context).use { library ->
            val picks = (1..3).map { Uri.fromFile(library.picture("$it.png", screenshot(it))) }
            val analysis = library.service.analyze(library.service.readPicks(picks), ScreenshotComicTarget.New) { _, _ -> }
            fun files() = library.root.walkTopDown().filter { it.isFile }.associate {
                it.relativeTo(library.root).path to (sha256(it.readBytes()) to it.lastModified())
            }
            val before = files()
            val failure = java.io.IOException("test shelf insertion")
            var attempted: LibraryBook? = null
            val service = library.withRepository(object : LibraryRepository by library.repository {
                override suspend fun add(book: LibraryBook) {
                    attempted = book
                    check(library.records.isScreenshotComic(book.id))
                    check(library.store.resolvePublication(book.publicationFileName).exists())
                    throw failure
                }
            })
            suspend fun save(using: ScreenshotComicService) = using.create(
                analysis, listOf(0, 1, 2), "Rollback", "ja", ComicReadingDirection.RIGHT_TO_LEFT
            ) { _, _ -> }
            try {
                val error = runCatching { save(service) }.exceptionOrNull()
                assertEquals(failure, error)
                val rejected = checkNotNull(attempted)
                assertFalse(library.records.isScreenshotComic(rejected.id))
                assertTrue(library.repository.book(rejected.id) == null)
                assertEquals(before, files())
                val book = save(library.service)
                assertEquals(book.id, library.repository.book(book.id)?.id)
                assertEquals(3, library.pages(library.store.resolvePublication(book.publicationFileName)).size)
            } finally {
                analysis.release()
            }
        }
    }

    @Test
    fun aNewComicKeepsThePicturesInOrderWithoutTheBlackOne() = runBlocking {
        ScreenshotTestLibrary(context).use { library ->
            // Picked out of order; the names say when they were taken.
            val picked = listOf(
                library.picture("Screenshot_20261205-101003.png", screenshot(3)),
                library.picture("Screenshot_20261205-101001.png", screenshot(1)),
                library.picture("Screenshot_20261205-101002.png", black()),
                library.picture("Screenshot_20261205-101004.png", screenshot(4))
            )
            val before = picked.map { it.readBytes() }
            val picks = library.service.readPicks(picked.map { Uri.fromFile(it) })
            assertEquals(picked.map { it.name }, picks.map { it.fileName })
            assertEquals(listOf(0, 1, 2, 3), picks.map { it.selectionIndex })

            val reading = mutableListOf<Pair<Int, Int>>()
            val analysis = library.service.analyze(picks, ScreenshotComicTarget.New) { done, total -> reading += done to total }
            assertEquals(4 to 4, reading.last())
            assertEquals(
                listOf(
                    "Screenshot_20261205-101001.png",
                    "Screenshot_20261205-101002.png",
                    "Screenshot_20261205-101003.png",
                    "Screenshot_20261205-101004.png"
                ),
                analysis.pictures.map { it.pick.fileName }
            )
            val items = analysis.batch.items
            assertEquals(ScreenshotBlankKind.BLACK, items[1].blank)
            assertEquals("这张是黑屏，可能是禁止截图的 App", ScreenshotComicPlanning.explanation(items[1]))
            val order = items.indices.filter { ScreenshotComicPlanning.includedByDefault(items[it]) }
            assertEquals(listOf(0, 2, 3), order)

            val writing = mutableListOf<Pair<Int, Int>>()
            val book = library.service.create(
                analysis, order, "截图漫画 2026-12-05", "ja", ComicReadingDirection.RIGHT_TO_LEFT
            ) { done, total -> writing += done to total }
            analysis.release()
            assertEquals(3 to 3, writing.last())

            assertEquals("comic", book.sourceFormat)
            assertEquals("截图漫画 2026-12-05", book.title)
            assertEquals("ja", book.language)
            assertNotNull(book.coverFileName)
            assertEquals(book.publicationFileName, library.repository.book(book.id)?.publicationFileName)
            assertTrue(library.records.isScreenshotComic(book.id))

            // Every page a picture cut to its own box, at its own size.
            val file = library.store.resolvePublication(book.publicationFileName)
            val pages = library.pages(file)
            assertEquals(3, pages.size)
            pages.zip(order).forEach { (bytes, picture) ->
                val raw = analysis.pictures[picture].signature
                assertEquals("No trimming unless requested", raw.width to raw.height, size(bytes))
            }
            ComicArchive.open(file).use { zip ->
                val xml = zip.getInputStream(zip.getEntry("ComicInfo.xml")).use { it.readBytes() }.decodeToString()
                assertTrue(xml, xml.contains("<Notes>${ScreenshotComicPlanning.NOTES_PREFIX}"))
                assertEquals(true, ComicArchive.info(zip).rightToLeft)
            }
            val record = checkNotNull(library.records.record(book.id))
            assertEquals(pages.map(::sha256), record.pages.map { it.sha256 })
            val state = library.states.state(book.id)
            assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, state.directionOverride)
            assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, state.detectedDirection)

            assertEquals(emptyList<String>(), library.directory("publication-staging"))
            assertEquals(before.map(::sha256), picked.map { sha256(it.readBytes()) })

            // It is one of the comics pictures can be added to.
            val target = library.service.targets().single()
            assertEquals(book.id, target.bookId)
            assertEquals(3, target.pageCount)
            assertEquals(0, target.currentPage)
            assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, target.direction)
        }
    }

    @Test
    fun picturesAddedAfterThePageReadKeepEverythingOnItsPage() = runBlocking {
        ScreenshotTestLibrary(context).use { library ->
            val book = library.comic(listOf(10, 11, 12), ComicReadingDirection.LEFT_TO_RIGHT)
            val oldFile = library.store.resolvePublication(book.publicationFileName)
            val oldPages = library.pages(oldFile).map(::sha256)

            // Reading page 2, a bookmark on page 3, a correction on page 3 and a not-text mark on page 1.
            library.repository.updateReadingProgress(
                book.id,
                ComicPageProgress.locatorJson(1, 3, isPdf = false),
                1_796_398_300_000,
                ComicPageProgress.displayProgress(1, 3, pageShown = true)
            )
            library.database.readerRecordDao().upsertBookmark(
                ReadingBookmarkEntity(
                    id = UUID.randomUUID().toString(),
                    bookmarkKey = ComicRepairService.comicBookmarkKey(book.id, 2),
                    bookId = book.id,
                    bookTitle = book.title,
                    locatorJson = ComicPageProgress.locatorJson(2, 3, isPdf = false),
                    chapterTitle = "第 3 页",
                    excerpt = "第 3 / 3 页",
                    progress = 1.0,
                    createdAtEpochMillis = 1_796_398_300_000
                )
            )
            val box = ComicUnitRect(0.2, 0.2, 0.3, 0.1)
            assertTrue(library.states.commit(book.id, ComicStateEdit.MarkNotText(0, box)).isSaved)
            assertTrue(
                library.states.commit(book.id, ComicStateEdit.SetCorrection(2, ComicCorrection(box, "直した", "直レた", 1L))).isSaved
            )

            val target = library.service.targets().single()
            assertEquals(1, target.currentPage)
            val added = listOf(
                library.picture("IMG_0020.png", screenshot(20)),
                library.picture("IMG_0021.png", screenshot(21))
            )
            val analysis = library.service.analyze(library.service.readPicks(added.map { Uri.fromFile(it) }), target) { _, _ -> }
            assertEquals(oldPages, analysis.existingPages.map { it.sha256 })
            val order = analysis.batch.items.indices.filter { ScreenshotComicPlanning.includedByDefault(analysis.batch.items[it]) }
            assertEquals(listOf(0, 1), order)

            val result = library.service.append(analysis, order, ScreenshotAppendPosition.AFTER_CURRENT) { _, _ -> }
            analysis.release()
            assertEquals(2, result.addedPages)
            assertEquals(5, result.pageCount)
            assertEquals(2, result.firstAddedPage)
            assertTrue(result.stateSaved)
            assertEquals("《${book.title}》加入了 2 页，现在共 5 页。", result.message)

            val updated = checkNotNull(library.repository.book(book.id))
            assertNotEquals(book.publicationFileName, updated.publicationFileName)
            val newFile = library.store.resolvePublication(updated.publicationFileName)
            val newPages = library.pages(newFile).map(::sha256)
            assertEquals(5, newPages.size)
            assertEquals(listOf(oldPages[0], oldPages[1]), newPages.subList(0, 2))
            assertEquals(oldPages[2], newPages[4])
            assertFalse(newPages[2] in oldPages || newPages[3] in oldPages)

            // The page read stays page 2; the bookmark and the correction follow page 3 to page 5.
            assertEquals(1, ComicPageRemap.pageIndex(updated.locatorJson, 5))
            val bookmarks = library.database.readerRecordDao().bookmarksForBook(book.id)
            assertEquals(listOf(ComicRepairService.comicBookmarkKey(book.id, 4)), bookmarks.map { it.bookmarkKey })
            assertEquals(4, ComicPageRemap.pageIndex(bookmarks.single().locatorJson, 5))
            assertEquals("第 5 / 5 页", bookmarks.single().excerpt)
            val state = library.states.state(book.id)
            assertEquals(setOf(0), state.notText.keys)
            assertEquals(setOf(4), state.corrections.keys)
            assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, state.directionOverride)

            // The old copy is gone only now; the record knows the new pages.
            assertFalse(oldFile.exists())
            assertEquals(listOf(updated.publicationFileName), library.directory("publications"))
            assertEquals(emptyList<String>(), library.directory("publication-staging"))
            assertEquals(newPages, checkNotNull(library.records.record(book.id)).pages.map { it.sha256 })
            assertTrue(library.records.isScreenshotComic(book.id))
        }
    }

    @Test
    fun aPictureAlreadyInTheComicIsMarkedAndLeftOut() = runBlocking {
        ScreenshotTestLibrary(context).use { library ->
            library.comic(listOf(30, 31, 32), ComicReadingDirection.RIGHT_TO_LEFT)
            val target = library.service.targets().single()
            val again = library.picture("IMG_0100.png", screenshot(30))
            val fresh = library.picture("IMG_0101.png", screenshot(33))
            val analysis = library.service.analyze(
                library.service.readPicks(listOf(Uri.fromFile(again), Uri.fromFile(fresh))), target
            ) { _, _ -> }
            val items = analysis.batch.items
            // Its page in the book is a JPEG of it, so the rules may call it similar rather than identical.
            assertNotEquals(ScreenshotDuplicate.NONE, items[0].duplicate)
            assertEquals(0, items[0].duplicateOfExisting)
            assertEquals(ScreenshotDuplicate.NONE, items[1].duplicate)
            analysis.release()
        }
    }

    @Test
    fun aVerticalComicIsJoinedAndCutAsTheRulesPlanIt() = runBlocking {
        ScreenshotTestLibrary(context).use { library ->
            // One long page scrolled through: each screenshot repeats the bottom of the one before.
            val long = screenshot(40, height = 2400)
            val picked = (0 until 4).map { index ->
                library.picture("Screenshot_20261205-1020%02d.png".format(index), scrolled(long, index * 500))
            }
            long.recycle()
            val analysis = library.service.analyze(library.service.readPicks(picked.map { Uri.fromFile(it) }), ScreenshotComicTarget.New) { _, _ -> }
            val order = analysis.batch.items.indices.filter { ScreenshotComicPlanning.includedByDefault(analysis.batch.items[it]) }
            assertEquals(listOf(0, 1, 2, 3), order)
            val plan = ScreenshotComicRules.planWebtoon(
                order.map { analysis.pictures[it].signature },
                order.map { analysis.batch.items[it].unifiedBox }
            )
            val book = library.service.create(analysis, order, "条漫", "ko", ComicReadingDirection.WEBTOON) { _, _ -> }
            analysis.release()

            val pages = library.pages(library.store.resolvePublication(book.publicationFileName))
            assertEquals(plan.pages.size, pages.size)
            pages.zip(plan.pages).forEach { (bytes, page) ->
                assertEquals(page.pieces.maxOf { it.box.width } to page.height, size(bytes))
            }
            ComicArchive.open(library.store.resolvePublication(book.publicationFileName)).use { zip ->
                assertEquals(false, ComicArchive.info(zip).rightToLeft)
            }
            assertEquals(ComicReadingDirection.WEBTOON, library.states.state(book.id).directionOverride)
            assertEquals(ComicReadingDirection.WEBTOON, library.service.targets().single().direction)
        }
    }
}

private class ScreenshotTestLibrary(private val context: Context) : Closeable {
    val root: File = File(context.cacheDir, "screenshot-comic-${UUID.randomUUID()}").apply { mkdirs() }
    private val picked: File = File(root, "picked").apply { mkdirs() }
    val database: JerreaderDatabase = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).build()
    val repository = RoomLibraryRepository(database.bookDao(), database)
    val store = ImmutablePublicationStore(context, root)
    private val readium = ReadiumEnvironment(context)
    val states = ComicBookStateStore(context, root)
    val records = ScreenshotComicStore(root)
    private val repair = ComicRepairService(store, readium, database, repository, states)
    val service = withRepository(repository)
    fun withRepository(books: LibraryRepository) = ScreenshotComicService(context, store, readium, books, states, records, repair) { 1_796_398_200_000 }

    /** [bitmap] saved as a PNG named [name], as if picked in Files; the bitmap is recycled. */
    fun picture(name: String, bitmap: Bitmap): File {
        val file = File(picked, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    /** A new screenshot comic of the screenshots [seeds], every picture kept. */
    suspend fun comic(seeds: List<Int>, direction: ComicReadingDirection) = run {
        val files = seeds.mapIndexed { index, seed -> picture("Screenshot_20261205-0900%02d.png".format(index), screenshot(seed)) }
        val analysis = service.analyze(service.readPicks(files.map { Uri.fromFile(it) }), ScreenshotComicTarget.New) { _, _ -> }
        try {
            service.create(analysis, analysis.pictures.indices.toList(), "截图漫画", "ja", direction) { _, _ -> }
        } finally {
            analysis.release()
        }
    }

    /** Every page of a CBZ in reading order. */
    fun pages(file: File): List<ByteArray> = ComicArchive.open(file).use { zip ->
        ComicArchive.pageEntries(zip).map { name -> zip.getInputStream(zip.getEntry(name)).use { it.readBytes() } }
    }

    fun directory(name: String): List<String> =
        File(root, name).listFiles().orEmpty().map { it.name }.sorted()

    override fun close() {
        database.close()
        root.walkBottomUp().forEach { file ->
            file.setWritable(true)
            file.delete()
        }
    }
}

/**
 * A phone screenshot drawn from [seed]: the same dark status bar on every
 * one, then coloured blocks on white that differ from seed to seed.
 */
private fun screenshot(seed: Int, width: Int = 360, height: Int = 780): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    val paint = Paint()
    paint.color = Color.rgb(28, 28, 30)
    canvas.drawRect(0f, 0f, width.toFloat(), STATUS_BAR.toFloat(), paint)
    paint.color = Color.WHITE
    canvas.drawRect(12f, 12f, 60f, 28f, paint)
    val random = Random(seed)
    repeat(height / 12) {
        paint.color = Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256))
        val x = random.nextInt(width - 24).toFloat()
        val y = (STATUS_BAR + random.nextInt(height - STATUS_BAR - 24)).toFloat()
        canvas.drawRect(x, y, x + 12 + random.nextInt(width / 2), y + 6 + random.nextInt(40), paint)
    }
    return bitmap
}

/** A screenshot of [long] scrolled to [offset]: the status bar, then the rows below it. */
private fun scrolled(long: Bitmap, offset: Int, height: Int = 780): Bitmap {
    val bitmap = Bitmap.createBitmap(long.width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawBitmap(
        long,
        android.graphics.Rect(0, 0, long.width, STATUS_BAR),
        android.graphics.Rect(0, 0, long.width, STATUS_BAR),
        null
    )
    canvas.drawBitmap(
        long,
        android.graphics.Rect(0, STATUS_BAR + offset, long.width, STATUS_BAR + offset + height - STATUS_BAR),
        android.graphics.Rect(0, STATUS_BAR, long.width, height),
        null
    )
    return bitmap
}

/** An app that blocks screenshots: all black. */
private fun black(): Bitmap = Bitmap.createBitmap(360, 780, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }

private const val STATUS_BAR = 40

private fun size(bytes: ByteArray): Pair<Int, Int> {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return bounds.outWidth to bounds.outHeight
}

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
