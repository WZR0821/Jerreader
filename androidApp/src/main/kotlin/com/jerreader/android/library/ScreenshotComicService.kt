package com.jerreader.android.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.jerreader.android.comic.ComicArchive
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.android.reader.ReadiumEnvironment
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryRepository
import com.jerreader.shared.manga.ScreenshotBatch
import com.jerreader.shared.manga.ScreenshotBox
import com.jerreader.shared.manga.ScreenshotComicRules
import com.jerreader.shared.manga.ScreenshotFingerprint
import com.jerreader.shared.manga.ScreenshotPiece
import com.jerreader.shared.manga.ScreenshotSignature
import com.jerreader.shared.manga.ScreenshotSizeBands
import com.jerreader.shared.manga.ScreenshotSortItem
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Why pictures could not become a screenshot comic (2.6.0). */
sealed class ScreenshotComicException(message: String) : Exception(message) {
    class Unreadable(val name: String) : ScreenshotComicException(if (name.isEmpty()) "有一张图片读不出来。" else "图片“$name”读不出来。")
    data object TooMany : ScreenshotComicException(ScreenshotComicPlanning.TOO_MANY_NOTICE)
    data object FolderUnreadable : ScreenshotComicException("无法读取这个文件夹。请确认它仍在“文件”App 中，再重新选择。")
    data object NoPictures : ScreenshotComicException("这里没有图片。")
    data object AllUnreadable : ScreenshotComicException("选中的图片都读不出来。")
    data object NothingIncluded : ScreenshotComicException("没有可以放进书里的图片：全是黑屏、空白或与书里已有的页完全相同。")
    data object BookMissing : ScreenshotComicException("书架中找不到这本截图漫画。")
    /** The comic's copy is not the one the pictures were compared with. */
    data object BookChanged : ScreenshotComicException("这本漫画在整理期间有了变化，请重新选择要加入的图片。")
    /** The shelf record could not be switched; the comic still reads its old copy. */
    data object SwitchFailed : ScreenshotComicException("书架记录没有更新，这本书仍使用原来的副本。请稍后重试。")
}

/** One picked picture (2.6.0): where it is, and what its name and metadata say. */
data class ScreenshotPick(
    val uri: Uri,
    val fileName: String,
    /** EXIF's capture time, else the media store's; null when neither says. */
    val captureTimeMillis: Long?,
    /** Its place in the selection, 0 first. */
    val selectionIndex: Int,
    /** Clockwise degrees EXIF asks for (photos; screenshots have none). */
    val rotation: Int = 0
)

/** A picture read for the confirmation page: the rules' summary of it and a small copy for the grid. */
class ScreenshotPicture(
    val pick: ScreenshotPick,
    val signature: ScreenshotSignature,
    /** At most 240 × 480, RGB 565; null when it could not be made. */
    val thumbnail: Bitmap?
)

/** Where the pictures go. */
sealed interface ScreenshotComicTarget {
    data object New : ScreenshotComicTarget

    /** A screenshot comic on the shelf (only those are offered). */
    data class Existing(
        val bookId: String,
        val title: String,
        val pageCount: Int,
        /** The page the reader is on, 0 first. */
        val currentPage: Int,
        val direction: ComicReadingDirection,
        val language: String?,
        /** False when no reading position was kept ([currentPage] is then 0). */
        val positionKnown: Boolean = true
    ) : ScreenshotComicTarget
}

/** The picked pictures read and measured, in their sorted order, with what the batch rules found. */
class ScreenshotAnalysis(
    val target: ScreenshotComicTarget,
    val pictures: List<ScreenshotPicture>,
    val batch: ScreenshotBatch,
    /** The bands the comic kept from earlier batches; empty for a new comic. */
    val knownBands: List<ScreenshotSizeBands>,
    /** The comic's pages as they were compared, in order; empty for a new comic. */
    val existingPages: List<ScreenshotComicPage>,
    /** 截图 or 拍照 (2.10.0): photo pages are not cut, not joined as a webtoon and never dropped by themselves. */
    val source: ScreenshotComicSource = ScreenshotComicSource.SCREENSHOT,
    /** Picked pictures that could not be read; they are not in [pictures]. */
    val unreadable: Int = 0
) {
    /** Lets go of the grid's small copies. */
    fun release() {
        pictures.forEach { it.thumbnail?.recycle() }
    }
}

/** What adding pictures came to. */
data class ScreenshotAppendResult(
    val book: LibraryBook,
    val addedPages: Int,
    val pageCount: Int,
    /** The first added page, 0 first. */
    val firstAddedPage: Int,
    /** Whether 原文修订 and 这不是字 were saved on their new page numbers. */
    val stateSaved: Boolean
) {
    val message: String
        get() = buildString {
            append("《${book.title}》加入了 $addedPages 页，现在共 $pageCount 页。")
            if (!stateSaved) append("原文修订与误标记录暂时没有保存，下次打开这本书时会重试。")
        }
}

/**
 * 截图成册 (2.6.0): pictures picked from the photo picker or Files become a
 * comic of their own, or more pages of a screenshot comic already on the
 * shelf. The rules (order, crop, duplicates, black pictures, vertical strips)
 * are the shared `ScreenshotComicRules`; this reads the pictures, writes the
 * pages (JPEG 90, never scaled down) into a CBZ checked page by page with
 * [ComicImporter.writeArchive], and, for added pictures, switches the comic
 * to its new copy as 从原 EPUB 重新生成 does ([ComicRepairService.apply]):
 * position, bookmarks, 原文修订 and 这不是字 move with their pages, and the
 * old copy goes only after the switch. The picked files are only read.
 */
class ScreenshotComicService(
    private val context: Context,
    private val store: ImmutablePublicationStore,
    readium: ReadiumEnvironment,
    private val repository: LibraryRepository,
    private val states: ComicBookStateStore,
    private val records: ScreenshotComicStore,
    private val repair: ComicRepairService,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val comics = ComicImporter(store, readium, repository, states, now)

    // MARK: Picking

    /** Each picked picture's name, capture time and turn, in the order picked. */
    suspend fun readPicks(uris: List<Uri>): List<ScreenshotPick> = withContext(Dispatchers.IO) {
        if (uris.size > ScreenshotComicPlanning.MAX_PICTURES) throw ScreenshotComicException.TooMany
        uris.mapIndexed { index, uri ->
            currentCoroutineContext().ensureActive()
            val exif = runCatching {
                context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
            }.getOrNull()
            val exifTime = exif?.let {
                ScreenshotComicPlanning.exifTime(
                    it.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: it.getAttribute(ExifInterface.TAG_DATETIME),
                    it.getAttribute(EXIF_OFFSET_TIME_ORIGINAL)
                )
            }
            val rotation = when (exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
            ScreenshotPick(
                uri = uri,
                fileName = displayName(uri),
                captureTimeMillis = exifTime ?: mediaTakenTime(uri),
                selectionIndex = index,
                rotation = rotation
            )
        }
    }

    /** 选择整个文件夹: every picture in the folder, by name. The folder is only read. */
    suspend fun folderPictures(tree: Uri): List<Uri> = withContext(Dispatchers.IO) {
        val found = runCatching { ImportFolderScanner.pictures(context.contentResolver, tree) }
            .getOrElse { throw ScreenshotComicException.FolderUnreadable }
        currentCoroutineContext().ensureActive()
        if (found.isEmpty()) throw ScreenshotComicException.NoPictures
        found
    }

    /**
     * 拍照导入 (2.10.0): the pages [PhotoScanSession.orderedOutputFiles] gives (already
     * flattened PNGs, in the order they go in) as picks. Nothing is sorted
     * or read from the files' metadata; the files are only read.
     */
    fun photoPicks(files: List<File>): List<ScreenshotPick> {
        if (files.size > ScreenshotComicPlanning.MAX_PICTURES) throw ScreenshotComicException.TooMany
        return files.mapIndexed { index, file ->
            ScreenshotPick(
                uri = Uri.fromFile(file),
                fileName = file.name,
                captureTimeMillis = null,
                selectionIndex = index
            )
        }
    }

    /** The screenshot comics pictures can be added to, last read first. */
    suspend fun targets(): List<ScreenshotComicTarget.Existing> = withContext(Dispatchers.IO) {
        val ids = records.ids.value
        repository.observeBooks().first()
            .filter { book ->
                book.id.lowercase() in ids &&
                    book.sourceFormat.equals(BookFormat.COMIC_SOURCE_FORMAT, ignoreCase = true) &&
                    book.publicationFileName.endsWith(".cbz", ignoreCase = true)
            }
            .sortedByDescending { it.lastOpenedAtEpochMillis ?: it.importedAtEpochMillis }
            .mapNotNull { book -> target(book) }
    }

    private fun target(book: LibraryBook): ScreenshotComicTarget.Existing? {
        val file = store.resolvePublication(book.publicationFileName)
        val count = runCatching { ComicArchive.open(file).use { ComicArchive.pageEntries(it).size } }.getOrNull()
            ?.takeIf { it > 0 } ?: return null
        val page = ComicPageRemap.pageIndex(book.locatorJson, count)
        return ScreenshotComicTarget.Existing(
            bookId = book.id,
            title = book.title,
            pageCount = count,
            currentPage = page ?: 0,
            direction = effectiveDirection(book),
            language = book.language,
            positionKnown = page != null
        )
    }

    /** The way the comic is read now: the reader's choice, else what its file says, else its language's. */
    private fun effectiveDirection(book: LibraryBook): ComicReadingDirection {
        val state = states.state(book.id)
        return state.directionOverride ?: state.detectedDirection ?: ComicReadingDirection.fallback(book.language)
    }

    // MARK: Reading

    /**
     * Sorts the pictures, reads every one of them ([progress]: done, total)
     * and runs the batch rules: against the comic's own pages and bands when
     * adding to one.
     */
    suspend fun analyze(
        picks: List<ScreenshotPick>,
        target: ScreenshotComicTarget,
        source: ScreenshotComicSource = ScreenshotComicSource.SCREENSHOT,
        progress: (Int, Int) -> Unit
    ): ScreenshotAnalysis = withContext(Dispatchers.IO) {
        if (picks.size > ScreenshotComicPlanning.MAX_PICTURES) throw ScreenshotComicException.TooMany
        val photo = source == ScreenshotComicSource.PHOTO
        // Photos come in the order the review page set; screenshots are sorted.
        val order = if (photo) {
            picks.indices.toList()
        } else {
            ScreenshotComicRules.sortOrder(
                picks.map { ScreenshotSortItem(it.fileName, it.captureTimeMillis, it.selectionIndex) }
            )
        }
        val sorted = order.map { picks[it] }
        var existingPages: List<ScreenshotComicPage> = emptyList()
        var knownBands: List<ScreenshotSizeBands> = emptyList()
        if (target is ScreenshotComicTarget.Existing) {
            val book = repository.book(target.bookId) ?: throw ScreenshotComicException.BookMissing
            val file = store.resolvePublication(book.publicationFileName)
            val shas = ComicRepairService.libraryPageFingerprints(file)
            val record = records.record(book.id)
            knownBands = record?.bands.orEmpty()
            val prints = record?.fingerprints(shas) ?: measurePages(file)
            existingPages = shas.zip(prints) { sha, print -> ScreenshotComicPage(sha, print) }
        }
        val pictures = ArrayList<ScreenshotPicture>(sorted.size)
        var unreadable = 0
        try {
            for ((index, pick) in sorted.withIndex()) {
                currentCoroutineContext().ensureActive()
                progress(index, sorted.size)
                // One picture that cannot be read is left out, not the whole batch (as on iOS).
                try {
                    pictures += readPicture(pick)
                } catch (_: ScreenshotComicException.Unreadable) {
                    unreadable++
                }
            }
            progress(sorted.size, sorted.size)
            if (pictures.isEmpty() && unreadable > 0) throw ScreenshotComicException.AllUnreadable
            val batch = if (photo) {
                ScreenshotComicRules.analyzePhotoBatch(pictures.map { it.signature }, existingPages.map { it.fingerprint })
            } else {
                ScreenshotComicRules.analyzeBatch(
                    pictures.map { it.signature },
                    existingPages.map { it.fingerprint },
                    knownBands
                )
            }
            ScreenshotAnalysis(target, pictures, batch, knownBands, existingPages, source, unreadable)
        } catch (error: Throwable) {
            pictures.forEach { it.thumbnail?.recycle() }
            throw error
        }
    }

    internal suspend fun updated(original: ScreenshotAnalysis, picks: List<ScreenshotPick>): ScreenshotAnalysis = withContext(Dispatchers.IO) {
        val known = original.pictures.associateBy { it.pick }
        val pictures = picks.map { known[it] ?: readPicture(it) }
        val batch = ScreenshotComicRules.analyzePhotoBatch(pictures.map { it.signature }, original.existingPages.map { it.fingerprint })
        ScreenshotAnalysis(
            original.target, pictures, batch, original.knownBands, original.existingPages, original.source, original.unreadable
        )
    }

    private suspend fun readPicture(pick: ScreenshotPick): ScreenshotPicture {
        val bitmap = decodePicture(pick) ?: throw ScreenshotComicException.Unreadable(pick.fileName)
        try {
            val signature = signature(bitmap)
            return ScreenshotPicture(pick, signature, thumbnail(bitmap))
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * A picture at full size (half or less only past [MAX_PICTURE_PIXELS],
     * the same each time it is read), turned as EXIF asks.
     */
    internal val editDir: File get() = context.cacheDir
    internal suspend fun decodePicture(pick: ScreenshotPick, maxPixels: Long = MAX_PICTURE_PIXELS): Bitmap? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { resolver.openInputStream(pick.uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
        var sample = 1
        while ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > maxPixels) sample *= 2
        val decoded = runCatching {
            resolver.openInputStream(pick.uri)?.use { stream ->
                BitmapFactory.decodeStream(
                    stream,
                    null,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                )
            }
        }.getOrNull() ?: return@withContext null
        if (pick.rotation == 0) return@withContext decoded
        val turned = runCatching {
            Bitmap.createBitmap(
                decoded, 0, 0, decoded.width, decoded.height,
                Matrix().apply { postRotate(pick.rotation.toFloat()) },
                true
            )
        }.getOrNull()
        if (turned == null) {
            decoded.recycle()
            return@withContext null
        }
        if (turned !== decoded) decoded.recycle()
        turned
    }

    private fun signature(bitmap: Bitmap): ScreenshotSignature {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return ScreenshotComicRules.signatureArgb(width, height, pixels)
    }

    private fun thumbnail(bitmap: Bitmap): Bitmap? = runCatching {
        val scale = minOf(THUMB_WIDTH.toFloat() / bitmap.width, THUMB_HEIGHT.toFloat() / bitmap.height, 1f)
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            maxOf((bitmap.width * scale).toInt(), 1),
            maxOf((bitmap.height * scale).toInt(), 1),
            true
        )
        val small = scaled.copy(Bitmap.Config.RGB_565, false)
        if (scaled !== bitmap && scaled !== small) scaled.recycle()
        small
    }.getOrNull()

    /** The fingerprints of a comic's pages measured from the pictures (its record lost or out of date). */
    private suspend fun measurePages(file: File): List<ScreenshotFingerprint> {
        val prints = ArrayList<ScreenshotFingerprint>()
        ComicArchive.open(file).use { zip ->
            for (name in ComicArchive.pageEntries(zip)) {
                currentCoroutineContext().ensureActive()
                val bytes = zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }
                val bitmap = decodePage(bytes) ?: throw LibraryImportException.InvalidComic
                try {
                    val signature = signature(bitmap)
                    prints += ScreenshotComicRules.fingerprint(signature, ScreenshotBox.full(signature.width, signature.height))
                } finally {
                    bitmap.recycle()
                }
            }
        }
        return prints
    }

    /** A page of the comic's CBZ at full size (or halved past [MAX_PICTURE_PIXELS]). */
    private fun decodePage(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > MAX_PICTURE_PIXELS) sample *= 2
        return BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        )
    }

    // MARK: Writing

    /**
     * The pages [order] (indices into the analysis's pictures, in the order
     * chosen) makes: one per picture cut to its box, or for 竖向条漫 the
     * pictures joined (repeats of the one before cut off, the first compared
     * with [previous], the page before them) and cut again into pages.
     * Pieces refer to positions in [order].
     */
    private fun planPages(
        analysis: ScreenshotAnalysis,
        order: List<Int>,
        direction: ComicReadingDirection,
        previous: ScreenshotSignature?
    ): List<List<ScreenshotPiece>> {
        val items = order.map { analysis.batch.items[it] }
        if (!direction.isWebtoon || analysis.source == ScreenshotComicSource.PHOTO) return ScreenshotComicPlanning.pagePieces(order.map { index ->
            val p = analysis.pictures[index].signature
            ScreenshotBox.full(p.width, p.height)
        })
        val plan = ScreenshotComicRules.planWebtoon(
            order.map { analysis.pictures[it].signature },
            items.map { it.unifiedBox },
            previous,
            previous?.let { ScreenshotBox.full(it.width, it.height) }
        )
        return plan.pages.map { it.pieces }
    }

    /** A few pictures decoded at a time while pages are drawn from them. */
    private inner class Sources(private val pictures: List<ScreenshotPicture>) : AutoCloseable {
        private val decoded = LinkedHashMap<Int, Bitmap>()

        suspend fun bitmap(index: Int): Bitmap {
            decoded[index]?.let { return it }
            val pick = pictures[index].pick
            val bitmap = decodePicture(pick) ?: throw ScreenshotComicException.Unreadable(pick.fileName)
            val signature = pictures[index].signature
            if (bitmap.width != signature.width || bitmap.height != signature.height) {
                // The picture changed since it was read: its boxes no longer fit.
                bitmap.recycle()
                throw ScreenshotComicException.Unreadable(pick.fileName)
            }
            while (decoded.size >= KEPT_SOURCES) {
                val oldest = decoded.keys.first()
                decoded.remove(oldest)?.recycle()
            }
            decoded[index] = bitmap
            return bitmap
        }

        override fun close() {
            decoded.values.forEach { it.recycle() }
            decoded.clear()
        }
    }

    /** One page: [pieces] of the pictures drawn top to bottom at their own size. */
    private suspend fun renderPage(pieces: List<ScreenshotPiece>, order: List<Int>, sources: Sources): Bitmap {
        val width = pieces.maxOf { it.box.width }
        val height = pieces.sumOf { it.box.height }
        val page = Bitmap.createBitmap(maxOf(width, 1), maxOf(height, 1), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            var top = 0
            for (piece in pieces) {
                val source = sources.bitmap(order[piece.picture])
                val box = piece.box
                canvas.drawBitmap(
                    source,
                    Rect(box.x0, box.y0, box.x1, box.y1),
                    Rect(0, top, box.width, top + box.height),
                    null
                )
                top += box.height
            }
            return page
        } catch (error: Throwable) {
            page.recycle()
            throw error
        }
    }

    private fun jpeg(bitmap: Bitmap, quality: Int = JPEG_QUALITY): ByteArray = ByteArrayOutputStream().use { output ->
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) { "JPEG" }
        output.toByteArray()
    }

    private fun pageFingerprint(page: Bitmap): ScreenshotFingerprint {
        val signature = signature(page)
        return ScreenshotComicRules.fingerprint(signature, ScreenshotBox.full(signature.width, signature.height))
    }

    private fun coverJpeg(page: Bitmap): ByteArray? = runCatching {
        val scale = minOf(COVER_SIDE.toFloat() / maxOf(page.width, page.height), 1f)
        val scaled = Bitmap.createScaledBitmap(
            page,
            maxOf((page.width * scale).toInt(), 1),
            maxOf((page.height * scale).toInt(), 1),
            true
        )
        try {
            jpeg(scaled, COVER_QUALITY)
        } finally {
            if (scaled !== page) scaled.recycle()
        }
    }.getOrNull()

    /**
     * 新建一本: writes the pages of [order] as a new comic and puts it on the
     * shelf. [progress]: pages done, total. Nothing is left behind when it
     * fails or is cancelled while pages are written.
     */
    suspend fun create(
        analysis: ScreenshotAnalysis,
        order: List<Int>,
        title: String,
        language: String,
        direction: ComicReadingDirection,
        progress: (Int, Int) -> Unit
    ): LibraryBook = withContext(Dispatchers.IO) {
        if (order.isEmpty()) throw ScreenshotComicException.NothingIncluded
        val pages = planPages(analysis, order, direction, previous = null)
        if (pages.isEmpty()) throw ScreenshotComicException.NothingIncluded
        val fingerprints = ArrayList<ScreenshotFingerprint>(pages.size)
        var cover: ByteArray? = null
        val written = Sources(analysis.pictures).use { sources ->
            comics.writeArchive(
                "$title.cbz",
                title,
                null,
                language,
                direction,
                pages.size,
                ScreenshotComicPlanning.notesPrefix(analysis.source) + UUID.randomUUID()
            ) { index ->
                progress(index, pages.size)
                val page = renderPage(pages[index], order, sources)
                try {
                    fingerprints += pageFingerprint(page)
                    if (index == 0) cover = coverJpeg(page)
                    jpeg(page) to "jpg"
                } finally {
                    page.recycle()
                }
            }
        }
        progress(pages.size, pages.size)
        // Written and checked: putting it on the shelf is not cut short.
        withContext(NonCancellable) {
            commitNew(written, fingerprints, cover, analysis, title, language, direction)
        }
    }

    private suspend fun commitNew(
        written: ComicImporter.GeneratedArchive,
        fingerprints: List<ScreenshotFingerprint>,
        cover: ByteArray?,
        analysis: ScreenshotAnalysis,
        title: String,
        language: String,
        direction: ComicReadingDirection
    ): LibraryBook {
        val id = UUID.randomUUID().toString()
        var stored: StoredPublication? = null
        var coverFileName: String? = null
        var recorded = false
        try {
            stored = store.commit(written.staged, id)
            coverFileName = cover?.let { store.writeCover(id, it) }
            val time = now()
            val record = ScreenshotComicRecord(
                bands = ScreenshotComicRecord.mergeBands(emptyList(), analysis.batch.bands),
                pages = written.pageFingerprints.zip(fingerprints) { sha, print -> ScreenshotComicPage(sha, print) },
                createdAtMillis = time,
                updatedAtMillis = time,
                source = analysis.source
            )
            check(records.save(id, record)) { "无法保存截图漫画记录。" }
            recorded = true
            val file = store.resolvePublication(stored.fileName)
            val book = LibraryBook(
                id = id,
                title = title,
                author = null,
                language = language,
                publicationFileName = stored.fileName,
                coverFileName = coverFileName,
                fingerprint = stored.snapshot.sha256,
                fileSize = file.length(),
                publicationLastModified = stored.snapshot.lastModified,
                importedAtEpochMillis = time,
                lastOpenedAtEpochMillis = null,
                locatorJson = null,
                preferencesJson = null,
                sourceFormat = BookFormat.COMIC_SOURCE_FORMAT,
                sourceFingerprint = stored.snapshot.sha256
            )
            // Publish the shelf row only after every dependent file is durable.
            // The file says right to left or not; the way chosen on the
            // confirmation page (竖向条漫 too) is this book's own choice.
            val declared = ComicReadingDirection.resolved(direction == ComicReadingDirection.RIGHT_TO_LEFT, language)
            check(states.update(id) { it.copy(detectedDirection = declared, directionOverride = direction) }.isSaved) {
                "无法保存漫画阅读方向。"
            }
            repository.add(book)
            return book
        } catch (error: Throwable) {
            runCatching { states.remove(id) }.onFailure(error::addSuppressed)
            if (recorded) runCatching { records.remove(id) }.onFailure(error::addSuppressed)
            if (stored == null) {
                store.discard(written.staged)
            } else {
                store.deleteCover(coverFileName)
                store.deletePublication(stored.fileName)
            }
            throw error
        }
    }

    /**
     * 加到已有的截图漫画: a new copy of the comic with the pages of [order]
     * after its last page or after the page being read, the old pages copied
     * as they are; checked, switched to, and only then the old copy deleted.
     */
    suspend fun append(
        analysis: ScreenshotAnalysis,
        order: List<Int>,
        position: ScreenshotAppendPosition,
        progress: (Int, Int) -> Unit
    ): ScreenshotAppendResult = withContext(Dispatchers.IO) {
        val target = analysis.target as? ScreenshotComicTarget.Existing ?: throw ScreenshotComicException.BookMissing
        if (order.isEmpty()) throw ScreenshotComicException.NothingIncluded
        val book = repository.book(target.bookId) ?: throw ScreenshotComicException.BookMissing
        val file = store.resolvePublication(book.publicationFileName)
        val oldShas = ComicRepairService.libraryPageFingerprints(file)
        if (oldShas != analysis.existingPages.map { it.sha256 }) throw ScreenshotComicException.BookChanged
        val oldCount = oldShas.size
        val currentPage = ComicPageRemap.pageIndex(book.locatorJson, oldCount) ?: 0
        val insertAt = ScreenshotComicPlanning.insertionIndex(position, currentPage, oldCount)
        val direction = effectiveDirection(book)
        // The comic keeps what it was made of; photo pages added to a screenshot comic do not change that.
        val comicSource = records.record(book.id)?.source ?: ScreenshotComicSource.SCREENSHOT

        val (written, fingerprints, newPageCount) = ComicArchive.open(file).use { zip ->
            val entries = ComicArchive.pageEntries(zip)
            if (entries.size != oldCount) throw ScreenshotComicException.BookChanged
            fun oldBytes(index: Int): ByteArray =
                zip.getInputStream(zip.getEntry(entries[index])).use { it.readBytes() }
            // 竖向条漫: the first added picture is compared with the page it follows.
            val previous = if (direction.isWebtoon && analysis.source != ScreenshotComicSource.PHOTO && insertAt > 0) {
                decodePage(oldBytes(insertAt - 1))?.let { bitmap ->
                    try {
                        signature(bitmap)
                    } finally {
                        bitmap.recycle()
                    }
                }
            } else {
                null
            }
            val pages = planPages(analysis, order, direction, previous)
            if (pages.isEmpty()) throw ScreenshotComicException.NothingIncluded
            val sources = ScreenshotComicPlanning.pageSources(oldCount, pages.size, insertAt)
            val prints = arrayOfNulls<ScreenshotFingerprint>(sources.size)
            val archive = Sources(analysis.pictures).use { pictures ->
                comics.writeArchive(
                    "${book.title}.cbz",
                    book.title,
                    book.author,
                    book.language,
                    direction,
                    sources.size,
                    ScreenshotComicPlanning.notesPrefix(comicSource) + UUID.randomUUID()
                ) { index ->
                    progress(index, sources.size)
                    when (val source = sources[index]) {
                        is ScreenshotPageSource.Old -> {
                            prints[index] = analysis.existingPages[source.index].fingerprint
                            val name = entries[source.index]
                            oldBytes(source.index) to name.substringAfterLast('.', "jpg").lowercase()
                        }
                        is ScreenshotPageSource.New -> {
                            val page = renderPage(pages[source.index], order, pictures)
                            try {
                                prints[index] = pageFingerprint(page)
                                jpeg(page) to "jpg"
                            } finally {
                                page.recycle()
                            }
                        }
                    }
                }
            }
            Triple(archive, prints.map { checkNotNull(it) }, pages.size)
        }
        progress(written.pageFingerprints.size, written.pageFingerprints.size)
        withContext(NonCancellable) {
            switchTo(book, written, fingerprints, oldShas, analysis, newPageCount, insertAt)
        }
    }

    private suspend fun switchTo(
        book: LibraryBook,
        written: ComicImporter.GeneratedArchive,
        fingerprints: List<ScreenshotFingerprint>,
        oldShas: List<String>,
        analysis: ScreenshotAnalysis,
        addedPages: Int,
        insertAt: Int
    ): ScreenshotAppendResult {
        val committed = try {
            store.commit(written.staged, "${book.id}-${UUID.randomUUID()}")
        } catch (error: Throwable) {
            store.discard(written.staged)
            throw error
        }
        val plan = ComicRepairPlan(
            bookId = book.id,
            bookTitle = book.title,
            oldPublicationFileName = book.publicationFileName,
            newPublication = committed,
            oldPageCount = oldShas.size,
            newPageCount = written.pageFingerprints.size,
            // Old pages are copied byte for byte, so each finds its picture.
            pageMapping = ComicPageRemap.mapping(oldShas, written.pageFingerprints),
            mappedRecords = 0,
            unmappedRecords = 0
        )
        val previousRecord = records.record(book.id)
        val time = now()
        if (!records.save(
            book.id,
            ScreenshotComicRecord(
                bands = ScreenshotComicRecord.mergeBands(analysis.knownBands, analysis.batch.bands),
                pages = written.pageFingerprints.zip(fingerprints) { sha, print -> ScreenshotComicPage(sha, print) },
                createdAtMillis = previousRecord?.createdAtMillis ?: time,
                updatedAtMillis = time,
                source = previousRecord?.source ?: ScreenshotComicSource.SCREENSHOT
            )
        )) {
            repair.discard(plan)
            throw ScreenshotComicException.SwitchFailed
        }
        val result = try {
            repair.apply(plan)
        } catch (error: Throwable) {
            if (previousRecord == null) records.remove(book.id) else records.save(book.id, previousRecord)
            if (error is ComicRepairException.SwitchFailed) throw ScreenshotComicException.SwitchFailed
            throw error
        }
        val updated = repository.book(book.id) ?: book
        return ScreenshotAppendResult(
            book = updated,
            addedPages = addedPages,
            pageCount = written.pageFingerprints.size,
            firstAddedPage = insertAt,
            stateSaved = result.stateSaved
        )
    }

    // MARK: Picked files

    private fun displayName(uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index)?.takeIf(String::isNotBlank)?.let { return it }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "image"
    }

    /** The media store's `datetaken` (milliseconds), which the photo picker also gives; null elsewhere. */
    private fun mediaTakenTime(uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(MEDIA_DATE_TAKEN), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val index = cursor.getColumnIndex(MEDIA_DATE_TAKEN)
            if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index).takeIf { it > 0 }
        }
    }.getOrNull()

    companion object {
        /** Larger pictures are read at half size (or less), the same way each time: about 64 MB of pixels. */
        const val MAX_PICTURE_PIXELS = 16_000_000L
        const val JPEG_QUALITY = 90
        private const val COVER_SIDE = 1_080
        private const val COVER_QUALITY = 85
        private const val THUMB_WIDTH = 240
        private const val THUMB_HEIGHT = 480
        private const val KEPT_SOURCES = 2
        private const val MEDIA_DATE_TAKEN = "datetaken"
        private const val EXIF_OFFSET_TIME_ORIGINAL = "OffsetTimeOriginal"
    }
}
