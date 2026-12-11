package com.jerreader.android.library

import android.net.Uri
import androidx.room.withTransaction
import com.jerreader.android.comic.ComicArchive
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.toDomain
import com.jerreader.android.reader.ReadiumEnvironment
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryRepository
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.isRestricted

/**
 * Why a comic could not be rebuilt from its EPUB (2.2.2), in iOS
 * `ComicRegenerationError`'s words.
 */
sealed class ComicRepairException(message: String) : Exception(message) {
    /** The book's library copy is not a CBZ Jerreader made. */
    data object NotConvertedComic : ComicRepairException("只有从 EPUB 转成的漫画可以重新生成。")
    data object NotEpub : ComicRepairException("请选择当初导入这本漫画时用的 EPUB 文件。")
    /** The picked EPUB is not the one the book was imported from. */
    data object DifferentSource : ComicRepairException("所选文件与这本书当初导入的 EPUB 不一致，请选择原来的 EPUB 文件。")
    /** The rebuilt copy would show the same pages. */
    class UpToDate(val pageCount: Int) : ComicRepairException("这本书的页数没有变化（共 $pageCount 页），无需修复。")
    data object BookMissing : ComicRepairException("书架中找不到该书籍。")
    /** The shelf record could not be switched; the book still reads its old copy. */
    data object SwitchFailed : ComicRepairException("书架记录没有更新，这本书仍使用原来的副本。请稍后重试。")
}

/**
 * A comic's rebuilt copy, written and verified, waiting for the reader to
 * confirm the switch. Nothing of the book has changed yet.
 */
class ComicRepairPlan internal constructor(
    val bookId: String,
    val bookTitle: String,
    internal val oldPublicationFileName: String,
    internal val newPublication: StoredPublication,
    val oldPageCount: Int,
    val newPageCount: Int,
    /** For every old page, its new page, or null when the new copy does not show its picture. */
    val pageMapping: List<Int?>,
    /** Reading position, bookmarks, not-text marks and corrections that find their page. */
    val mappedRecords: Int,
    val unmappedRecords: Int
) {
    fun newPage(oldPage: Int): Int? = pageMapping.getOrNull(oldPage)

    /** The new page of the old page [locatorJson] points at. */
    fun newPage(locatorJson: String?): Int? =
        ComicPageRemap.pageIndex(locatorJson, oldPageCount)?.let { newPage(it) }

    /** The confirmation text; iOS `ComicRegenerationPreview.message` shows the same. */
    val message: String
        get() = message(oldPageCount, newPageCount, mappedRecords, unmappedRecords)

    companion object {
        fun message(oldPageCount: Int, newPageCount: Int, mappedRecords: Int, unmappedRecords: Int): String =
            "页数 $oldPageCount→$newPageCount，可映射 $mappedRecords 条，无法映射 $unmappedRecords 条。" +
                "无法映射的阅读位置回到第一页、书签移除，原文修订与误标保留原页号。旧副本在切换成功后删除。"
    }
}

/** What switching to the rebuilt copy came to. */
data class ComicRepairResult(
    val bookTitle: String,
    val newPageCount: Int,
    /** Whether the comic's not-text marks and corrections were saved renumbered. */
    val stateSaved: Boolean,
    /** Whether the old copy was deleted; a copy left behind is only unused space. */
    val oldCopyRemoved: Boolean
) {
    /** In iOS `applyComicRegeneration`'s words. */
    val message: String
        get() = buildString {
            append("《$bookTitle》现在共 $newPageCount 页。")
            if (!stateSaved) append("原文修订与误标记录暂时没有保存，下次打开这本书时会重试。")
        }
}

/**
 * 从原 EPUB 重新生成 (2.2.2), as iOS `ComicImportService.buildComicRegeneration`
 * and `ComicRegenerationApplier`: a comic converted from an EPUB before
 * 2.2.2 may lack pages (a spine document's second or third picture, or a
 * picture shown again). The reader picks the original EPUB again; it must
 * be the very file the book came from (its SHA-256 is the book's
 * `sourceFingerprint`). Its pictures are written into a new copy under a new
 * file name, every page checked, and the reader sees how much of what was
 * kept finds its page before anything changes. Confirming moves the reading
 * position, bookmarks and the comic's per-page state onto the pages showing
 * the same picture (SHA-256 and occurrence), switches the book in one
 * database transaction, and only then deletes the old copy.
 */
class ComicRepairService(
    private val store: ImmutablePublicationStore,
    private val readium: ReadiumEnvironment,
    private val database: JerreaderDatabase,
    repository: LibraryRepository,
    private val states: ComicBookStateStore,
    now: () -> Long = System::currentTimeMillis
) {
    private val comics = ComicImporter(store, readium, repository, states, now)

    /** Builds the new copy from the picked EPUB; see [ComicRepairPlan]. */
    suspend fun prepare(bookId: String, source: Uri): ComicRepairPlan = withContext(Dispatchers.IO) {
        val importContext = currentCoroutineContext()
        val picked = try {
            store.copyToStaging(source, maximumBytes = { ImportSizeLimits.COMIC_BYTES }) {
                importContext.ensureActive()
            }
        } catch (error: IllegalArgumentException) {
            // Not a format Jerreader imports at all.
            throw ComicRepairException.NotEpub
        }
        try {
            prepare(bookId, picked)
        } finally {
            store.discard(picked)
        }
    }

    /** [prepare] for a picked file already in staging, which is left as it is. */
    internal suspend fun prepare(bookId: String, picked: StagedPublication): ComicRepairPlan {
        val book = database.bookDao().findById(bookId)?.toDomain() ?: throw ComicRepairException.BookMissing
        if (!canRegenerate(book)) throw ComicRepairException.NotConvertedComic
        if (BookFormat.fromFileName(picked.displayName) != BookFormat.EPUB) throw ComicRepairException.NotEpub
        if (picked.snapshot.sha256 != book.sourceFingerprint) throw ComicRepairException.DifferentSource
        val old = libraryPageFingerprints(store.resolvePublication(book.publicationFileName))

        val publication = openPublication(picked.file) ?: throw LibraryImportException.InvalidEpub
        val generated = try {
            if (publication.isRestricted) throw LibraryImportException.RestrictedPublication
            comics.writeEpubComic(publication, picked.displayName, explicitlyChosen = true)
        } finally {
            publication.close()
        }

        var stored: StoredPublication? = null
        try {
            if (generated.pageFingerprints == old) throw ComicRepairException.UpToDate(old.size)
            currentCoroutineContext().ensureActive()
            val committed = store.commit(generated.staged, "$bookId-${UUID.randomUUID()}")
            stored = committed
            val mapping = ComicPageRemap.mapping(old, generated.pageFingerprints)
            val (mapped, unmapped) = countRecords(book, mapping, old.size)
            return ComicRepairPlan(
                bookId = book.id,
                bookTitle = book.title,
                oldPublicationFileName = book.publicationFileName,
                newPublication = committed,
                oldPageCount = old.size,
                newPageCount = generated.pageFingerprints.size,
                pageMapping = mapping,
                mappedRecords = mapped,
                unmappedRecords = unmapped
            )
        } catch (error: Throwable) {
            if (stored == null) store.discard(generated.staged) else store.deletePublication(stored.fileName)
            throw error
        }
    }

    /** Deletes the copy a plan made, when the reader does not switch to it. */
    fun discard(plan: ComicRepairPlan) {
        store.deletePublication(plan.newPublication.fileName)
    }

    /**
     * Switches the book to [plan]'s copy with what was kept moved onto its
     * pages, then deletes the old copy. When the switch fails nothing of the
     * book changed, the new copy is deleted and [ComicRepairException.SwitchFailed]
     * is thrown.
     */
    suspend fun apply(plan: ComicRepairPlan): ComicRepairResult = withContext(Dispatchers.IO) {
        val newFile = store.resolvePublication(plan.newPublication.fileName)
        val switched = try {
            database.withTransaction {
                val bookDao = database.bookDao()
                val records = database.readerRecordDao()
                val book = bookDao.findById(plan.bookId) ?: return@withTransaction false
                if (book.publicationFileName != plan.oldPublicationFileName) return@withTransaction false

                // Reading position: onto its picture's page, or back to the first page.
                var locator = book.locatorJson
                var progress = book.lastReadProgress
                if (locator != null) {
                    val page = plan.newPage(locator)
                    if (page != null) {
                        locator = ComicPageRemap.movedLocatorJson(locator, page, plan.newPageCount)
                        progress = ComicPageRemap.progress(page, plan.newPageCount)
                    } else {
                        locator = null
                        progress = 0.0
                    }
                }
                val updated = bookDao.replacePublication(
                    id = plan.bookId,
                    expectedPublicationFileName = plan.oldPublicationFileName,
                    publicationFileName = plan.newPublication.fileName,
                    fingerprint = plan.newPublication.snapshot.sha256,
                    fileSize = newFile.length(),
                    publicationLastModified = plan.newPublication.snapshot.lastModified,
                    locatorJson = locator,
                    progress = progress
                )
                if (updated != 1) return@withTransaction false

                // Bookmarks: each onto its picture's page under that page's key, or removed.
                val bookmarks = records.bookmarksForBook(plan.bookId)
                records.deleteBookmarksByBookId(plan.bookId)
                val keys = mutableSetOf<String>()
                for (bookmark in bookmarks) {
                    val page = plan.newPage(bookmark.locatorJson) ?: continue
                    val key = comicBookmarkKey(plan.bookId, page)
                    if (!keys.add(key)) continue
                    records.upsertBookmark(
                        bookmark.copy(
                            bookmarkKey = key,
                            locatorJson = ComicPageRemap.movedLocatorJson(bookmark.locatorJson, page, plan.newPageCount),
                            // A title or excerpt the comic reader wrote names the page; keep it true.
                            chapterTitle = if (PAGE_TITLE.matches(bookmark.chapterTitle)) {
                                "第 ${page + 1} 页"
                            } else {
                                bookmark.chapterTitle
                            },
                            excerpt = bookmark.excerpt?.let { excerpt ->
                                if (PAGE_OF_COUNT.matches(excerpt)) "第 ${page + 1} / ${plan.newPageCount} 页" else excerpt
                            },
                            progress = ComicPageRemap.progress(page, plan.newPageCount)
                        )
                    )
                }
                true
            }
        } catch (error: Throwable) {
            discard(plan)
            throw ComicRepairException.SwitchFailed
        }
        if (!switched) {
            discard(plan)
            throw ComicRepairException.SwitchFailed
        }
        val stateResult = states.remapPages(plan.bookId) { plan.newPage(it) }
        ComicRepairResult(
            bookTitle = plan.bookTitle,
            newPageCount = plan.newPageCount,
            stateSaved = stateResult.isSaved,
            oldCopyRemoved = store.deletePublication(plan.oldPublicationFileName)
        )
    }

    // MARK: Reading

    /** How many of the book's kept records find their page, and how many do not. */
    private suspend fun countRecords(book: LibraryBook, mapping: List<Int?>, oldPageCount: Int): Pair<Int, Int> {
        var mapped = 0
        var unmapped = 0
        fun count(found: Boolean) {
            if (found) mapped += 1 else unmapped += 1
        }
        fun page(locatorJson: String?): Int? =
            ComicPageRemap.pageIndex(locatorJson, oldPageCount)?.let { mapping.getOrNull(it) }

        book.locatorJson?.let { count(page(it) != null) }
        for (bookmark in database.readerRecordDao().bookmarksForBook(book.id)) {
            count(page(bookmark.locatorJson) != null)
        }
        val state = states.projectedState(book.id)
        ComicPageRemap.count(state.notText, mapping).let { (found, lost) ->
            mapped += found
            unmapped += lost
        }
        ComicPageRemap.count(state.corrections, mapping).let { (found, lost) ->
            mapped += found
            unmapped += lost
        }
        return mapped to unmapped
    }

    private suspend fun openPublication(file: File): Publication? {
        val asset = readium.assetRetriever.retrieve(file).getOrNull() ?: return null
        return readium.openPublication(asset = asset, allowUserInteraction = false).getOrNull()
    }

    companion object {
        private val PAGE_TITLE = Regex("""^第 \d+ 页$""")
        private val PAGE_OF_COUNT = Regex("""^第 \d+ / \d+ 页$""")

        /**
         * A comic whose library copy is a CBZ Jerreader made: an imported
         * CBZ is kept as it is, so its copy is the picked file itself.
         * Whether it came from an EPUB is checked against the picked file.
         */
        fun canRegenerate(book: LibraryBook): Boolean =
            book.sourceFormat.equals(BookFormat.COMIC_SOURCE_FORMAT, ignoreCase = true) &&
                book.publicationFileName.endsWith(".cbz", ignoreCase = true) &&
                book.fingerprint != book.sourceFingerprint

        /** The comic reader's bookmark key for [page] (`ComicReaderSession.bookmarkKeyForPage`). */
        fun comicBookmarkKey(bookId: String, page: Int): String = "$bookId:comic:$page"

        /**
         * The SHA-256 of every page of a library CBZ, in the order the comic
         * reader shows them. Reading leaves the file and its time as they are.
         */
        internal fun libraryPageFingerprints(file: File): List<String> {
            val fingerprints = runCatching {
                ComicArchive.open(file).use { zip ->
                    ComicArchive.pageEntries(zip).map { name ->
                        val entry = checkNotNull(zip.getEntry(name))
                        ComicImporter.sha256Hex(zip.getInputStream(entry).use { it.readBytes() })
                    }
                }
            }.getOrElse { throw LibraryImportException.InvalidComic }
            if (fingerprints.isEmpty()) throw LibraryImportException.InvalidComic
            return fingerprints
        }
    }
}
