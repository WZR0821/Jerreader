package com.jerreader.android.library

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.jerreader.android.comic.ComicArchive
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.android.reader.ReadiumEnvironment
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryImportOutcome
import com.jerreader.shared.library.LibraryRepository
import com.jerreader.shared.manga.MobiByteSource
import com.jerreader.shared.manga.MobiComicExtractor
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.ReadingProgression
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.util.Url

/**
 * Comics into the library (2.2.0), as iOS `ComicImportService`: AZW3, MOBI
 * and image EPUBs become a CBZ of their pages in reading order with a
 * ComicInfo.xml; a CBZ or a PDF is kept as it is. The picked file is only
 * read; DRM is refused, never removed. Nothing is written into the book.
 */
class ComicImporter(
    private val store: ImmutablePublicationStore,
    private val readium: ReadiumEnvironment,
    private val repository: LibraryRepository,
    private val states: ComicBookStateStore,
    private val now: () -> Long
) {
    private class Prepared(
        val staged: StagedPublication,
        val title: String,
        val author: String?,
        val language: String?,
        val direction: ComicReadingDirection,
        val cover: ByteArray?
    )

    /**
     * Whether a normally chosen EPUB is a comic of one whole picture a page
     * (2.2.2): every spine document shows exactly one image and nothing else.
     * Reads only the spine documents and stops at the first one that is not.
     */
    suspend fun isImageComicEpub(file: File): Boolean {
        val publication = openPublication(file) ?: return false
        return try {
            !publication.isRestricted &&
                ComicEpubInspector.analyze(publication, ComicEpubLayout.Purpose.AUTOMATIC_DETECTION)
                    .layout.isAutomaticComic
        } finally {
            publication.close()
        }
    }

    /**
     * @param explicitlyChosen for an EPUB: the reader chose 漫画, so a spine
     *   document may hold several whole pictures, each its own page, and a
     *   layout a comic would not keep throws
     *   [LibraryImportException.ComicLayoutUnsupported].
     * @param discardOriginalOnFailure false when the caller falls back to
     *   importing [original] as it is.
     */
    suspend fun import(
        original: StagedPublication,
        format: BookFormat,
        sourceFingerprint: String,
        explicitlyChosen: Boolean = true,
        discardOriginalOnFailure: Boolean = true
    ): LibraryImportOutcome {
        val prepared = try {
            when (format) {
                BookFormat.AZW3, BookFormat.MOBI -> fromMobi(original)
                BookFormat.CBZ -> fromCbz(original)
                BookFormat.EPUB -> fromEpub(original, explicitlyChosen)
                BookFormat.PDF -> fromPdf(original)
                else -> throw LibraryImportException.UnsupportedFormat
            }
        } catch (error: Throwable) {
            if (discardOriginalOnFailure) store.discard(original)
            throw error
        }

        var stored: StoredPublication? = null
        var coverFileName: String? = null
        try {
            val id = UUID.randomUUID().toString()
            stored = store.commit(prepared.staged, id)
            coverFileName = prepared.cover?.let { store.writeCover(id, it) }
            val publicationFile = store.resolvePublication(stored.fileName)
            val book = LibraryBook(
                id = id,
                title = prepared.title,
                author = prepared.author,
                language = prepared.language,
                publicationFileName = stored.fileName,
                coverFileName = coverFileName,
                fingerprint = prepared.staged.snapshot.sha256,
                fileSize = publicationFile.length(),
                publicationLastModified = stored.snapshot.lastModified,
                importedAtEpochMillis = now(),
                lastOpenedAtEpochMillis = null,
                locatorJson = null,
                preferencesJson = null,
                sourceFormat = BookFormat.COMIC_SOURCE_FORMAT,
                sourceFingerprint = sourceFingerprint
            )
            repository.add(book)
            states.update(id) { it.copy(detectedDirection = prepared.direction) }
            if (prepared.staged !== original) store.discard(original)
            return LibraryImportOutcome.Imported(book)
        } catch (error: Throwable) {
            if (stored == null) {
                store.discard(prepared.staged)
            } else {
                store.deleteCover(coverFileName)
                store.deletePublication(stored.fileName)
            }
            if (prepared.staged !== original && discardOriginalOnFailure) store.discard(original)
            throw error
        }
    }

    // MARK: Formats

    /**
     * Reads the file where its records are instead of all of it: the
     * structure first, then one page image at a time straight into the CBZ,
     * so a large volume needs about one page of memory.
     */
    private suspend fun fromMobi(original: StagedPublication): Prepared {
        val source = try {
            RandomAccessMobiSource(original.file)
        } catch (error: Exception) {
            throw LibraryImportException.InvalidComic
        }
        return source.use { file ->
            val comic = try {
                MobiComicExtractor.extract(file)
            } catch (error: MobiComicExtractor.FailureException) {
                throw when (error.failure) {
                    MobiComicExtractor.Failure.DRM_PROTECTED -> LibraryImportException.RestrictedPublication
                    MobiComicExtractor.Failure.NOT_COMIC -> LibraryImportException.TextMobiUnsupported
                    else -> LibraryImportException.InvalidComic
                }
            } catch (error: Exception) {
                throw LibraryImportException.InvalidComic
            }
            val direction = ComicReadingDirection.resolved(comic.rightToLeft, comic.language)
            val title = comic.title?.trim()?.takeIf(String::isNotEmpty) ?: fallbackTitle(original)
            val pages = comic.pages
            val staged = writeArchive(original.displayName, title, comic.author, comic.language, direction, pages.size) { index ->
                val page = pages[index]
                val bytes = runCatching { MobiComicExtractor.imageData(file, page) }
                    .getOrElse { throw LibraryImportException.InvalidComic }
                bytes to page.type.fileExtension
            }.staged
            Prepared(staged, title, comic.author, comic.language, direction, coverFrom(staged.file))
        }
    }

    private fun fromCbz(original: StagedPublication): Prepared {
        val info = try {
            ComicArchive.open(original.file).use { zip ->
                if (ComicArchive.pageEntries(zip).isEmpty()) throw LibraryImportException.InvalidComic
                ComicArchive.info(zip)
            }
        } catch (error: LibraryImportException) {
            throw error
        } catch (error: Exception) {
            throw LibraryImportException.InvalidComic
        }
        // <Manga>No</Manga> is left to right even for a Japanese book.
        val direction = ComicReadingDirection.resolved(info.rightToLeft, info.language)
        return Prepared(
            staged = original,
            title = info.title ?: fallbackTitle(original),
            author = info.writer,
            language = info.language,
            direction = direction,
            cover = coverFrom(original.file)
        )
    }

    private suspend fun fromEpub(original: StagedPublication, explicitlyChosen: Boolean): Prepared {
        val publication = openPublication(original.file) ?: throw LibraryImportException.InvalidEpub
        try {
            if (publication.isRestricted) throw LibraryImportException.RestrictedPublication
            val generated = writeEpubComic(publication, original.displayName, explicitlyChosen)
            return Prepared(
                generated.staged,
                generated.title,
                generated.author,
                generated.language,
                generated.direction,
                coverFrom(generated.staged.file)
            )
        } finally {
            publication.close()
        }
    }

    /** An EPUB's pictures as a staged, verified CBZ, one page per picture occurrence (2.2.2). */
    internal class GeneratedEpubComic(
        val staged: StagedPublication,
        val pageFingerprints: List<String>,
        val title: String,
        val author: String?,
        val language: String?,
        val direction: ComicReadingDirection
    )

    /**
     * Lists the EPUB's pages ([ComicEpubLayout]) and writes them. With
     * [explicitlyChosen] false the EPUB must be one whole picture a page.
     */
    internal suspend fun writeEpubComic(
        publication: Publication,
        displayName: String,
        explicitlyChosen: Boolean
    ): GeneratedEpubComic {
        val analysis = ComicEpubInspector.analyze(
            publication,
            if (explicitlyChosen) ComicEpubLayout.Purpose.EXPLICIT_COMIC else ComicEpubLayout.Purpose.AUTOMATIC_DETECTION
        )
        if (!explicitlyChosen && !analysis.layout.isAutomaticComic) throw LibraryImportException.NotImageComic
        val pages = analysis.layout.comicPages()
        val metadata = publication.metadata
        val language = metadata.languages.firstOrNull()
        val direction = when (metadata.readingProgression) {
            ReadingProgression.RTL -> ComicReadingDirection.RIGHT_TO_LEFT
            ReadingProgression.LTR -> ComicReadingDirection.LEFT_TO_RIGHT
            else -> ComicReadingDirection.fallback(language)
        }
        val title = metadata.title.orEmpty().trim()
            .ifEmpty { displayName.substringBeforeLast('.').trim().ifEmpty { "未命名漫画" } }
        val author = metadata.authors.joinToString("、") { it.name }.takeIf(String::isNotBlank)
        val reader = EpubPageReader(publication, analysis.urls, pages)
        val written = writeArchive(displayName, title, author, language, direction, pages.size) { index ->
            reader.page(index)
        }
        return GeneratedEpubComic(written.staged, written.pageFingerprints, title, author, language, direction)
    }

    /**
     * The bytes of each planned page. A picture several pages show is read
     * once and kept only until its last page is written.
     */
    internal class EpubPageReader(
        private val publication: Publication,
        private val urls: Map<String, Url>,
        private val pages: List<ComicEpubLayout.Page>
    ) {
        private val remainingUses = pages.groupingBy { it.key }.eachCount().toMutableMap()
        private val cache = mutableMapOf<String, ByteArray>()

        suspend fun page(index: Int): Pair<ByteArray, String> {
            val page = pages[index]
            val bytes = cache[page.key] ?: read(page.key)
            val remaining = (remainingUses[page.key] ?: 1) - 1
            remainingUses[page.key] = remaining
            if (remaining > 0) cache[page.key] = bytes else cache.remove(page.key)
            return bytes to page.fileExtension
        }

        private suspend fun read(key: String): ByteArray {
            val url = urls[key] ?: throw LibraryImportException.InvalidComic
            val resource = publication.get(url) ?: throw LibraryImportException.InvalidComic
            val data = try {
                resource.read().getOrNull()
            } finally {
                resource.close()
            } ?: throw LibraryImportException.InvalidComic
            if (data.isEmpty()) throw LibraryImportException.InvalidComic
            return data
        }
    }

    private fun fromPdf(original: StagedPublication): Prepared {
        val cover = try {
            ParcelFileDescriptor.open(original.file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    if (renderer.pageCount == 0) throw LibraryImportException.InvalidComic
                    renderer.openPage(0).use { page ->
                        val scale = COVER_SIDE.toFloat() / maxOf(page.width, page.height, 1)
                        val bitmap = Bitmap.createBitmap(
                            maxOf((page.width * scale).toInt(), 1),
                            maxOf((page.height * scale).toInt(), 1),
                            Bitmap.Config.ARGB_8888
                        )
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap.toJpeg()
                    }
                }
            }
        } catch (error: LibraryImportException) {
            throw error
        } catch (error: Exception) {
            throw LibraryImportException.InvalidComic
        }
        return Prepared(
            staged = original,
            title = fallbackTitle(original),
            author = null,
            language = null,
            direction = ComicReadingDirection.fallback(null),
            cover = cover
        )
    }

    // MARK: Shared

    private suspend fun openPublication(file: File): Publication? {
        val asset = readium.assetRetriever.retrieve(file).getOrNull() ?: return null
        return readium.openPublication(asset = asset, allowUserInteraction = false).getOrNull()
    }

    /** A CBZ written into staging and checked page by page (2.2.2). */
    internal class GeneratedArchive(val staged: StagedPublication, val pageFingerprints: List<String>)

    /**
     * Pages as `0001.ext` without compression (they are compressed images
     * already) and a ComicInfo.xml, which is where the direction lives.
     * Streamed one page at a time so large comic volumes do not retain all
     * page buffers on the heap simultaneously.
     *
     * 2.2.2: the archive is written in staging and then read back the way
     * the comic reader reads it: as many pages as planned, in the planned
     * order, each the very image planned for it (SHA-256). Any failure, a
     * cancellation or a page that cannot be written included, deletes the
     * staged file, so the shelf never gets half a book.
     */
    internal suspend fun writeArchive(
        displayName: String,
        title: String,
        author: String?,
        language: String?,
        direction: ComicReadingDirection,
        pageCount: Int,
        /** ComicInfo.xml's `<Notes>` (2.6.0: what a screenshot comic is). */
        notes: String? = null,
        page: suspend (Int) -> Pair<ByteArray, String>
    ): GeneratedArchive {
        if (pageCount == 0) throw LibraryImportException.InvalidComic
        val fingerprints = ArrayList<String>(pageCount)
        val staged = store.stageGeneratedFileAsync(displayName, "cbz") { file ->
            val info = ComicArchive.infoXml(title, author, language, direction, pageCount, notes)
            fingerprints += writePages(file, pageCount, info, page)
            currentCoroutineContext().ensureActive()
            verifyArchive(file, fingerprints)
        }
        return GeneratedArchive(staged, fingerprints.toList())
    }

    private fun coverFrom(cbz: File): ByteArray? = runCatching {
        ComicArchive.open(cbz).use { zip ->
            val first = ComicArchive.pageEntries(zip).firstOrNull() ?: return null
            val bytes = zip.getInputStream(zip.getEntry(first)).use { it.readBytes() }
            ComicArchive.decode(bytes, COVER_SIDE, stripsByWidth = false)?.toJpeg()
        }
    }.getOrNull()

    private fun Bitmap.toJpeg(): ByteArray = ByteArrayOutputStream().use { output ->
        compress(Bitmap.CompressFormat.JPEG, 85, output)
        recycle()
        output.toByteArray()
    }

    private fun fallbackTitle(staged: StagedPublication) =
        staged.displayName.substringBeforeLast('.').trim().ifEmpty { "未命名漫画" }

    /** A MOBI/AZW3 read where its records are, one read at a time. */
    private class RandomAccessMobiSource(file: File) : MobiByteSource, Closeable {
        private val access = RandomAccessFile(file, "r")
        override val size: Long = access.length()

        override fun read(offset: Long, length: Int): ByteArray {
            require(offset >= 0 && length >= 0 && offset + length <= size) { "Read past the end of the file." }
            val bytes = ByteArray(length)
            access.seek(offset)
            access.readFully(bytes)
            return bytes
        }

        override fun close() = access.close()
    }

    companion object {
        private const val COVER_SIDE = 1_080

        /**
         * The CBZ itself (2.6.0, taken out of [writeArchive] so it can be
         * tested without a device): [pageCount] pages as `0001.ext`, stored
         * without compression, one at a time, then [infoXml] as
         * ComicInfo.xml, flushed to storage. Returns each page's SHA-256 in
         * order. Throws on an empty page or when cancelled.
         */
        internal suspend fun writePages(
            file: File,
            pageCount: Int,
            infoXml: String,
            page: suspend (Int) -> Pair<ByteArray, String>
        ): List<String> {
            val fingerprints = ArrayList<String>(pageCount)
            FileOutputStream(file).use { output ->
                ZipOutputStream(output).use { zip ->
                    for (index in 0 until pageCount) {
                        currentCoroutineContext().ensureActive()
                        val (bytes, extension) = page(index)
                        if (bytes.isEmpty()) throw LibraryImportException.InvalidComic
                        fingerprints += sha256Hex(bytes)
                        val entry = ZipEntry("%04d.%s".format(index + 1, extension))
                        entry.method = ZipEntry.STORED
                        entry.size = bytes.size.toLong()
                        entry.compressedSize = bytes.size.toLong()
                        entry.crc = CRC32().apply { update(bytes) }.value
                        zip.putNextEntry(entry)
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                    zip.putNextEntry(ZipEntry("ComicInfo.xml").apply { method = ZipEntry.DEFLATED })
                    zip.write(infoXml.toByteArray())
                    zip.closeEntry()
                    zip.finish()
                    output.fd.sync()
                }
            }
            return fingerprints
        }

        /**
         * Reads a written archive as `ComicPageSource` does and throws
         * [LibraryImportException.InvalidComic] unless its pages are exactly
         * the [expected] images, in order.
         */
        internal fun verifyArchive(file: File, expected: List<String>) {
            val matches = runCatching {
                ComicArchive.open(file).use { zip ->
                    val entries = ComicArchive.pageEntries(zip)
                    entries.size == expected.size && entries.withIndex().all { (index, name) ->
                        val entry = zip.getEntry(name) ?: return@all false
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        bytes.isNotEmpty() && sha256Hex(bytes) == expected[index]
                    }
                }
            }.getOrDefault(false)
            if (!matches) throw LibraryImportException.InvalidComic
        }

        /** The SHA-256 of [bytes], as lowercase hex. */
        fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

        /** A normally chosen EPUB whose comic conversion failed on its content is imported as it is. */
        fun fallsBackToEpub(error: LibraryImportException): Boolean =
            error == LibraryImportException.InvalidComic ||
                error == LibraryImportException.NotImageComic ||
                error is LibraryImportException.ComicLayoutUnsupported
    }
}

/**
 * Reads an EPUB's spine documents for [ComicEpubLayout] (2.2.2), as iOS
 * `ComicEPUBInspector.analyze`: every spine document in Readium's reading
 * order, every picture it references resolved against it.
 */
object ComicEpubInspector {
    /** The layout analysis, and the Readium URL behind each picture key. */
    class Result(val layout: ComicEpubLayout.Analysis, val urls: Map<String, Url>)

    suspend fun analyze(publication: Publication, purpose: ComicEpubLayout.Purpose): Result {
        val documents = mutableListOf<ComicEpubLayout.Document>()
        val urls = mutableMapOf<String, Url>()
        for ((index, link) in publication.readingOrder.withIndex()) {
            val pageUrl = link.url()
            val name = pageUrl.filename ?: pageUrl.toString()
            val document = if (link.mediaType?.isBitmap == true) {
                ComicEpubLayout.document(
                    index,
                    name,
                    listOf(reference(publication, pageUrl, pageUrl.toString(), urls)),
                    ComicEpubLayout.MarkupAnalysis(listOf(pageUrl.toString()), 0, emptySet())
                )
            } else {
                val markup = publication.get(link)?.let { resource ->
                    try {
                        resource.read().getOrNull()
                    } finally {
                        resource.close()
                    }
                }?.decodeToString()
                if (markup == null) {
                    ComicEpubLayout.Document(index, name, emptyList(), 0, listOf(ComicEpubLayout.Issue.UNREADABLE_DOCUMENT))
                } else {
                    val parsed = ComicEpubLayout.analyzeMarkup(markup)
                    val references = parsed.imageSources.map { source -> resolve(publication, pageUrl, source, urls) }
                    ComicEpubLayout.document(index, name, references, parsed)
                }
            }
            documents += document
            if (ComicEpubLayout.stopsAfter(document, purpose)) {
                return Result(ComicEpubLayout.Analysis(documents, isComplete = false), urls)
            }
        }
        return Result(ComicEpubLayout.Analysis(documents, isComplete = true), urls)
    }

    private suspend fun resolve(
        publication: Publication,
        pageUrl: Url,
        source: String,
        urls: MutableMap<String, Url>
    ): ComicEpubLayout.ImageReference {
        val trimmed = source.trim()
        val relative = if (trimmed.startsWith("data:", ignoreCase = true)) {
            null
        } else {
            Url(trimmed) ?: runCatching { Url.fromDecodedPath(trimmed) }.getOrNull()
        }
        val resolved = relative?.let { runCatching { pageUrl.resolve(it).normalize() }.getOrNull() }
            ?: return ComicEpubLayout.ImageReference(source, null, null, exists = false)
        return reference(publication, resolved, source, urls)
    }

    private suspend fun reference(
        publication: Publication,
        url: Url,
        source: String,
        urls: MutableMap<String, Url>
    ): ComicEpubLayout.ImageReference {
        val key = url.toString()
        urls[key] = url
        val resource = publication.get(url)
        val exists = resource != null
        resource?.close()
        return ComicEpubLayout.ImageReference(
            source = source,
            key = key,
            fileExtension = ComicEpubLayout.imageExtension(publication.linkWithHref(url)?.mediaType?.toString(), key),
            exists = exists
        )
    }
}
