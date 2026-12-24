package com.jerreader.android.library

import android.graphics.Bitmap
import android.net.Uri
import com.jerreader.shared.domain.BookFormat
import com.jerreader.android.reader.ReadiumEnvironment
import com.jerreader.shared.library.ImportFileCheck
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryImportOutcome
import com.jerreader.shared.library.LibraryRepository
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.cover
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.util.getOrElse

class LibraryImportService(
    private val store: ImmutablePublicationStore,
    private val readium: ReadiumEnvironment,
    private val repository: LibraryRepository,
    private val comicStates: com.jerreader.android.comic.ComicBookStateStore,
    private val converter: DocumentToEpubConverter = DocumentToEpubConverter(),
    private val now: () -> Long = System::currentTimeMillis
) {
    private val comics = ComicImporter(store, readium, repository, comicStates, now)

    suspend fun importEpub(source: Uri): LibraryImportOutcome = importPublication(source)

    /**
     * The picked file's name as the import will read it (2.5.0): the shelf
     * checks it against the format chosen in the import sheet before
     * anything is copied. Only asks the provider; the file is not opened.
     */
    suspend fun displayName(source: Uri): String = withContext(Dispatchers.IO) {
        store.resolvedDisplayName(source)
    }

    /**
     * 2.10.0 §2.5: whether the picked file is what its name says, by its
     * first bytes ([ImportFileCheck]). Null when it is (or when the name has
     * no format the check knows: the import then says what it always did);
     * otherwise "这不是 EPUB 文件，请重新选择。". Only reads the start of the
     * provider's stream; a file that cannot be read is left to the import.
     */
    suspend fun contentMismatch(source: Uri): String? = withContext(Dispatchers.IO) {
        val name = runCatching { store.resolvedDisplayName(source) }.getOrNull() ?: return@withContext null
        val extension = name.substringAfterLast('.', missingDelimiterValue = "")
        if (!ImportFileCheck.knows(extension)) return@withContext null
        val head = runCatching { store.readHead(source, ImportFileCheck.HEAD_BYTES) }.getOrNull()
            ?: return@withContext null
        // A late container is checked in the bounded staging copy before any import path.
        if (extension.equals("epub", true) && ImportFileCheck.mayHaveLateEpubContainer(head)) return@withContext null
        if (ImportFileCheck.matches(extension, head)) null else ImportFileCheck.mismatchMessage(extension)
    }

    /**
     * @param asComic 漫画 was chosen in the import sheet: a PDF is read as a
     *   comic, an EPUB becomes one page per picture when its layout allows it
     *   and is otherwise refused with [LibraryImportException.ComicLayoutUnsupported].
     * @param keepsOriginalLayout 用原版打开 (2.2.2): an EPUB is imported as it
     *   is, never turned into a comic.
     */
    suspend fun importPublication(
        source: Uri,
        asComic: Boolean = false,
        keepsOriginalLayout: Boolean = false
    ): LibraryImportOutcome = withContext(Dispatchers.IO) {
        val importContext = currentCoroutineContext()
        var staged = store.copyToStaging(
            source,
            maximumBytes = { format -> ImportSizeLimits.copyLimit(format, asComic) }
        ) { importContext.ensureActive() }
        val sourceFormat = BookFormat.fromFileName(staged.displayName)
            ?: throw LibraryImportException.UnsupportedFormat
        if (sourceFormat == BookFormat.EPUB) {
            try {
                if (!EpubArchiveCheck.accepts(staged.file)) throw LibraryImportException.InvalidEpub
                importContext.ensureActive()
            } catch (error: Throwable) {
                store.discard(staged)
                throw error
            }
        }
        val sourceFingerprint = staged.snapshot.sha256
        repository.bookWithSourceFingerprint(sourceFingerprint)?.let { existing ->
            store.discard(staged)
            return@withContext LibraryImportOutcome.AlreadyImported(existing)
        }

        // AZW3, MOBI and CBZ are comics, and so is an EPUB or PDF chosen as
        // 漫画 (an EPUB whose layout a comic would not keep is refused with
        // the reason, and the shelf offers 用原版打开), as on iOS.
        val chosenAsComic = asComic && !keepsOriginalLayout &&
            (sourceFormat == BookFormat.EPUB || sourceFormat == BookFormat.PDF)
        if (sourceFormat.isComicFile || chosenAsComic) {
            return@withContext comics.import(staged, sourceFormat, sourceFingerprint)
        }
        // Chosen normally, an EPUB whose every spine document is one whole
        // picture is still a comic; one whose pictures cannot be read stays
        // an EPUB, and so does anything else (2.2.2).
        if (sourceFormat == BookFormat.EPUB && !keepsOriginalLayout && comics.isImageComicEpub(staged.file)) {
            val comic = try {
                comics.import(
                    staged,
                    sourceFormat,
                    sourceFingerprint,
                    explicitlyChosen = false,
                    discardOriginalOnFailure = false
                )
            } catch (error: LibraryImportException) {
                if (!ComicImporter.fallsBackToEpub(error)) {
                    store.discard(staged)
                    throw error
                }
                null
            } catch (error: Throwable) {
                store.discard(staged)
                throw error
            }
            if (comic != null) return@withContext comic
        }
        // An EPUB was copied under the comics' limit in case it is one; as a
        // book it has the EPUB limit.
        if (staged.file.length() > ImportSizeLimits.maximumBytes(sourceFormat, asComic = false)) {
            store.discard(staged)
            throw LibraryImportException.FileTooLarge
        }

        if (sourceFormat == BookFormat.DOCX || sourceFormat == BookFormat.TXT) {
            try {
                val converted = converter.convert(staged, sourceFormat)
                val displayName = staged.displayName
                store.discard(staged)
                staged = store.stageGeneratedEpub(displayName, converted)
            } catch (error: Throwable) {
                store.discard(staged)
                throw error
            }
        }

        var stored: StoredPublication? = null
        var coverFileName: String? = null
        try {
            val asset = readium.assetRetriever.retrieve(staged.file).getOrElse {
                throw if (sourceFormat == BookFormat.PDF) LibraryImportException.InvalidPdf
                    else LibraryImportException.InvalidEpub
            }
            val publication = readium.publicationOpener.open(
                asset,
                allowUserInteraction = false
            ).getOrElse {
                throw if (sourceFormat == BookFormat.PDF) LibraryImportException.InvalidPdf
                    else LibraryImportException.InvalidEpub
            }

            var publicationClosed = false
            try {
                if (publication.isRestricted) throw LibraryImportException.RestrictedPublication
                val expectedProfile = if (sourceFormat == BookFormat.PDF) {
                    Publication.Profile.PDF
                } else {
                    Publication.Profile.EPUB
                }
                if (!publication.conformsTo(expectedProfile)) {
                    throw LibraryImportException.UnsupportedFormat
                }

                val id = UUID.randomUUID().toString()
                val coverBytes = publication.cover()?.toPngBytes()
                val metadata = publication.metadata

                // Close Readium before the single full integrity check in commit().
                publication.close()
                publicationClosed = true
                importContext.ensureActive()
                stored = store.commit(staged, id)
                coverFileName = coverBytes?.let { bytes -> store.writeCover(id, bytes) }

                val book = LibraryBook(
                    id = id,
                    title = (if (sourceFormat == BookFormat.PDF) pdfDisplayTitle(metadata.title) else metadata.title).orEmpty().trim().ifEmpty {
                        staged.displayName.substringBeforeLast('.').ifEmpty { "未命名书籍" }
                    },
                    author = metadata.authors.joinToString(", ") { author -> author.name }
                        .takeIf(String::isNotBlank),
                    language = metadata.languages.firstOrNull(),
                    publicationFileName = checkNotNull(stored).fileName,
                    coverFileName = coverFileName,
                    fingerprint = staged.snapshot.sha256,
                    fileSize = staged.file.length().takeIf { it > 0 }
                        ?: checkNotNull(stored).let { storedPublication ->
                            store.resolvePublication(storedPublication.fileName).length()
                        },
                    publicationLastModified = checkNotNull(stored).snapshot.lastModified,
                    importedAtEpochMillis = now(),
                    lastOpenedAtEpochMillis = null,
                    locatorJson = null,
                    preferencesJson = null,
                    sourceFormat = sourceFormat.fileExtension,
                    sourceFingerprint = sourceFingerprint
                )
                repository.add(book)
                LibraryImportOutcome.Imported(book)
            } finally {
                if (!publicationClosed) publication.close()
            }
        } catch (error: Throwable) {
            if (stored == null) {
                store.discard(staged)
            } else {
                store.deleteCover(coverFileName)
                store.deletePublication(checkNotNull(stored).fileName)
            }
            throw error
        }
    }

    private fun Bitmap.toPngBytes(): ByteArray = ByteArrayOutputStream().use { output ->
        check(compress(Bitmap.CompressFormat.PNG, 100, output)) { "无法编码 EPUB 封面。" }
        output.toByteArray()
    }
}

/**
 * How large a picked file may be, as iOS `EPUBImportService.validateFileSize`:
 * TXT 20 MB, DOCX 100 MB, EPUB and PDF 300 MB, comics 600 MB (AZW3, MOBI,
 * CBZ, and an EPUB or PDF chosen as 漫画 or found to be pictures).
 */
object ImportSizeLimits {
    private const val MEGABYTE = 1_024L * 1_024L
    const val TEXT_BYTES = 20 * MEGABYTE
    const val DOCX_BYTES = 100 * MEGABYTE
    const val PUBLICATION_BYTES = 300 * MEGABYTE
    const val COMIC_BYTES = 600 * MEGABYTE

    fun maximumBytes(format: BookFormat, asComic: Boolean): Long = when {
        format.isComicFile -> COMIC_BYTES
        asComic && (format == BookFormat.EPUB || format == BookFormat.PDF) -> COMIC_BYTES
        format == BookFormat.TXT -> TEXT_BYTES
        format == BookFormat.DOCX -> DOCX_BYTES
        else -> PUBLICATION_BYTES
    }

    /**
     * The limit while copying: whether an EPUB is a comic of pictures is only
     * known once it is copied, so it may come in as large as a comic.
     */
    fun copyLimit(format: BookFormat, asComic: Boolean): Long =
        if (format == BookFormat.EPUB) COMIC_BYTES else maximumBytes(format, asComic)
}

sealed class LibraryImportException(message: String) : Exception(message) {
    data object InvalidEpub : LibraryImportException("这个文件不是有效的 EPUB，或文件已经损坏。")
    data object InvalidPdf : LibraryImportException("这个文件不是有效的 PDF，或文件已经损坏。")
    data object InvalidDocument : LibraryImportException("无法读取这个 DOCX。请确认文件没有损坏，并且不是旧式 .doc 文件。")
    data object EmptyDocument : LibraryImportException("文档中没有找到可以阅读的正文。")
    data object RestrictedPublication : LibraryImportException("这本电子书受 DRM 或其他加密保护，Jerreader不会尝试绕过保护。")
    data object UnsupportedFormat : LibraryImportException("请选择 EPUB、PDF、DOCX、TXT，或 AZW3、MOBI、CBZ 漫画文件。")
    // 2.2.0 comics, in iOS `BookImportError`'s words.
    data object NotImageComic : LibraryImportException("这本 EPUB 的页面是文字，不是一页一张图的漫画。文字书请切到“小说”再导入。")
    data object TextMobiUnsupported : LibraryImportException("这本 AZW3/MOBI 是文字书。Jerreader 只把漫画类的 AZW3/MOBI 导入成漫画；文字书请先用 Calibre 等工具转成 EPUB 再导入。")
    data object InvalidComic : LibraryImportException("没能从这个文件里读出漫画页面，文件可能已经损坏。")
    data object FileTooLarge : LibraryImportException("文件过大。当前上限为 TXT 20 MB、DOCX 100 MB、EPUB/PDF 300 MB、漫画 600 MB。")

    /**
     * 2.2.2: 漫画 chosen for an EPUB a comic would not show faithfully, in
     * iOS `ComicEPUBUnsupportedLayoutError`'s words; the shelf offers 用原版打开.
     */
    class ComicLayoutUnsupported(
        /** The spine document, counted from 1. */
        val documentNumber: Int,
        val documentName: String,
        val issue: ComicEpubLayout.Issue
    ) : LibraryImportException(ComicEpubLayout.unsupportedLayoutMessage(documentNumber, documentName, issue)) {
        /** What the page does, for messages that do not offer 用原版打开. */
        val reason: String
            get() = ComicEpubLayout.unsupportedLayoutReason(documentNumber, documentName, issue)
    }
}

/** Some InDesign exports put a literal hex string in the PDF Info title. */
internal fun pdfDisplayTitle(raw: String?): String? {
    val title = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val decoded = if (title.startsWith("<") && title.endsWith(">")) {
        val hex = title.drop(1).dropLast(1)
        if (hex.isEmpty() || hex.length > 4096 || hex.length % 2 != 0 || hex.any { it.digitToIntOrNull(16) == null }) return null
        val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val encodings = if (bytes.size >= 2 && bytes[0] == (-2).toByte() && bytes[1] == (-1).toByte())
            listOf("UTF-16") else listOf("UTF-8", "windows-31j", "Shift_JIS")
        encodings.firstNotNullOfOrNull { encoding ->
            runCatching { charset(encoding).newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
        } ?: return null
    } else title
    if (decoded.any { it.isISOControl() || it == '\uFFFD' }) return null
    return decoded.trim().replace(Regex("""(?i)\.(indb|indd)$"""), "").trim().ifEmpty { null }
}
