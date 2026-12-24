package com.jerreader.android.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.LibraryEvent
import com.jerreader.android.LibraryPrompt
import com.jerreader.android.LibraryViewModel
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.RoomLibraryRepository
import com.jerreader.android.reader.ReadiumEnvironment
import com.jerreader.shared.library.ImportFileCheck
import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryShelfKind
import com.jerreader.shared.ui.LibraryUiState
import com.jerreader.shared.ui.mimeTypes
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 2.10.0 §2.5 安卓导入筛选 on a device: a test-only provider (in the debug
 * build, filled in by the test) offers one sample of every format under the types real file
 * managers report (plain binary data, ZIP), and files named as one format but
 * made of another. They go in through the entrance the picker, the folder
 * list and "用 Jerreader 打开" all use ([LibraryViewModel]): every format
 * imports, a wrong file is refused with the reason and nothing is imported.
 * The folder list is run on a provider tree. Not automated: the system's own
 * file and folder pickers (no UI Automator is available offline); the
 * pickers' result is what these tests hand the app.
 */
class ImportFileSelectionTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private class Harness(context: Context) : Closeable {
        val root = File(context.cacheDir, "jerreader-import-select-${UUID.randomUUID()}").apply { mkdirs() }
        val database = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).build()
        val repository = RoomLibraryRepository(database.bookDao())
        val store = ImmutablePublicationStore(context, root)
        val importer = LibraryImportService(store, ReadiumEnvironment(context), repository, ComicBookStateStore(context, root))
        val viewModel = LibraryViewModel(repository, importer, LibraryBookService(store, repository))
        private val latest = AtomicReference(LibraryUiState())
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        init {
            ImportFixtures.install()
            scope.launch { viewModel.uiState.collect { latest.set(it) } }
        }

        /** Hands [uri] to the entrance of a pick and waits for the shelf's say: an alert, or the bottom notice. */
        fun pick(uri: Uri, request: LibraryImportRequest): LibraryUiState {
            clear()
            viewModel.importPicked(uri, request)
            return settled()
        }

        /** The way "用 Jerreader 打开" and "分享到 Jerreader" come in. */
        fun handedOver(uri: Uri): LibraryUiState {
            clear()
            viewModel.importPublication(uri)
            return settled()
        }

        fun clear() {
            viewModel.clearMessage()
            viewModel.dismissPrompt()
            waitFor("the old message to go") { latest.get().message == null && !latest.get().isImporting }
        }

        private fun settled(): LibraryUiState {
            waitFor("the shelf's answer") {
                (viewModel.prompt.value != null || latest.get().message != null) && !latest.get().isImporting
            }
            return latest.get()
        }

        /** The alert on the shelf; a test failure when there is none. */
        fun notice(): LibraryPrompt.Notice = viewModel.prompt.value as LibraryPrompt.Notice

        val books get() = latest.get().books

        /** The newest state the shelf published, and a wait for one that satisfies [condition]. */
        fun state(): LibraryUiState = latest.get()
        fun until(what: String, condition: (LibraryUiState) -> Boolean): LibraryUiState {
            waitFor(what) { condition(latest.get()) }
            return latest.get()
        }

        /** The shelf's list follows the database a moment after the message; waits for it to hold [expected] books. */
        fun booksAfterSettling(expected: Int): List<com.jerreader.shared.library.LibraryBook> {
            waitFor("$expected books on the shelf") { latest.get().books.size == expected }
            return latest.get().books
        }

        private fun waitFor(what: String, condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 120_000
            while (!condition()) {
                if (System.currentTimeMillis() > deadline) fail("Timed out waiting for $what: ${latest.get()}")
                Thread.sleep(50)
            }
        }

        override fun close() {
            scope.cancel()
            database.close()
            root.deleteRecursively()
        }
    }

    private fun fileUri(name: String): Uri =
        Uri.parse("content://${ImportFixtures.AUTHORITY}/file/${Uri.encode(name)}")

    private fun requestFor(extension: String): LibraryImportRequest = when (extension) {
        "epub" -> LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.EPUB)
        "pdf" -> LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.PDF)
        "docx" -> LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.WORD)
        "txt" -> LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.TXT)
        "azw3" -> LibraryImportRequest(LibraryShelfKind.COMICS, LibraryImportChoice.AZW3)
        "mobi" -> LibraryImportRequest(LibraryShelfKind.COMICS, LibraryImportChoice.MOBI)
        "cbz" -> LibraryImportRequest(LibraryShelfKind.COMICS, LibraryImportChoice.CBZ)
        else -> error(extension)
    }

    private val expectedSourceFormat = mapOf(
        "epub" to "epub", "pdf" to "pdf", "docx" to "docx", "txt" to "txt",
        "azw3" to "comic", "mobi" to "comic", "cbz" to "comic"
    )

    @Test
    fun interruptedProviderLeavesNoPartialBookAndTheNextFileStillImports() {
        Harness(context).use { library ->
            fun broken(uri: Uri) = uri.buildUpon().appendQueryParameter("breakStream", "1").build()
            val request = LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.ALL)
            val tree = DocumentsContract.buildTreeDocumentUri(ImportFixtures.AUTHORITY, ImportFixtures.TREE_ROOT)
            val entry = ImportFolderScanner.scan(
                context.contentResolver, tree, ImportFolderScanner.extensionsFor(request)
            ).files.first { it.name == "样本.txt" }
            val file = broken(fileUri("样本.txt"))
            val folder = broken(ImportFolderScanner.fileUri(tree, entry))
            for (action in listOf<() -> LibraryUiState>(
                { library.pick(file, request) },
                { library.pick(folder, request) },
                { library.handedOver(file) }
            )) {
                val state = action()
                assertEquals("无法导入文档", library.notice().title)
                assertEquals("无法读取所选文件。请确认文件仍在“文件”App 中并重新选择。", library.notice().message)
                assertTrue(state.books.isEmpty())
                assertTrue(library.root.walkTopDown().none { it.isFile && it.name.endsWith(".part") })
            }
            library.clear()
            library.viewModel.importFromPicker(listOf(file, fileUri("样本.txt")), request)
            library.until("batch after read error") {
                it.importPageClosings == 1 && !it.isImporting && library.viewModel.prompt.value != null
            }
            val notice = library.viewModel.prompt.value as com.jerreader.android.LibraryPrompt.Notice
            assertTrue(notice.message, notice.message.startsWith("成功 1 本，重复 0 本，失败 1 本。\n第 1 项未导入（样本.txt）"))
            assertEquals("txt", library.booksAfterSettling(1).single().sourceFormat)
            assertTrue(library.root.walkTopDown().none { it.isFile && it.name.endsWith(".part") })
            assertNull(kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(500) { library.viewModel.events.first() }
            })
        }
    }

    @Test
    fun batchCountsRepeatedAndBadPicksWithoutOpeningAReader() {
        Harness(context).use { library ->
            val request = LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.ALL)
            val txt = fileUri("样本.txt")
            val bad = fileUri("冒充.epub")
            val files = listOf(txt, bad, txt, fileUri("样本.pdf"))
            for (round in 1..2) {
                library.viewModel.importFromPicker(files, request)
                library.until("one closing and a final notice") {
                    it.importPageClosings == round && !it.isImporting && library.viewModel.prompt.value != null
                }
                val result = library.viewModel.prompt.value as com.jerreader.android.LibraryPrompt.Notice
                val counts = if (round == 1) "成功 2 本，重复 1 本，失败 1 本。" else "成功 0 本，重复 3 本，失败 1 本。"
                assertEquals("导入完成", result.title)
                assertTrue(result.message.startsWith(counts + "\n第 2 项未导入（冒充.epub）"))
                assertEquals(setOf("txt", "pdf"), library.booksAfterSettling(2).map { it.sourceFormat }.toSet())
                library.viewModel.dismissPrompt()
            }
            assertNull(kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(500) { library.viewModel.events.first() }
            })
            assertTrue(library.root.walkTopDown().none { it.isFile && it.name.endsWith(".part") })
        }
    }

    @Test
    fun everyFormatUnderAWrongTypeIsListedByThePickerAndImports() {
        Harness(context).use { library ->
            var imported = 0
            for (sample in ImportFixtures.good) {
                val extension = sample.name.substringAfterLast('.')
                val request = requestFor(extension)
                val uri = fileUri(sample.name)
                // The provider says plain binary data or ZIP, not the official type ...
                assertEquals(sample.name, sample.reportedType, context.contentResolver.getType(uri))
                // ... and the picker for this format (and for 全部) lets that type through.
                assertTrue("${sample.name}: ${request.choice.mimeTypes(request.shelf)}", sample.reportedType in request.choice.mimeTypes(request.shelf))
                assertTrue(sample.reportedType in LibraryImportChoice.ALL.mimeTypes(request.shelf))

                val state = library.pick(uri, request)
                assertEquals(sample.name, "导入成功", library.notice().title)
                assertTrue("${sample.name}: ${library.notice().message}", library.notice().message.endsWith("加入书架。"))
                assertNull(sample.name, state.message)
                imported += 1
                val shelf = library.booksAfterSettling(imported)
                assertEquals(sample.name, expectedSourceFormat.getValue(extension), shelf.maxByOrNull { it.importedAtEpochMillis }!!.sourceFormat)
            }
            assertEquals(ImportFixtures.good.size, library.booksAfterSettling(ImportFixtures.good.size).size)
        }
    }

    @Test
    fun aFileNamedAsOneFormatButMadeOfAnotherIsRefusedWithTheReasonAndNothingIsImported() {
        Harness(context).use { library ->
            for (sample in ImportFixtures.wrong) {
                val extension = sample.name.substringAfterLast('.')
                val expectedMessage = "这不是 ${extension.uppercase()} 文件，请重新选择。"
                assertEquals(expectedMessage, ImportFileCheck.mismatchMessage(extension))

                val state = library.pick(fileUri(sample.name), requestFor(extension))
                assertEquals(sample.name, "无法导入文档", library.notice().title)
                assertEquals(sample.name, expectedMessage, library.notice().message)
                assertTrue(sample.name, state.books.isEmpty())
                // 全部 asks the same question of the same file.
                val shelf = requestFor(extension).shelf
                val all = library.pick(fileUri(sample.name), LibraryImportRequest(shelf, LibraryImportChoice.ALL))
                assertEquals(sample.name, "无法导入文档", library.notice().title)
                assertEquals(sample.name, expectedMessage, library.notice().message)
                assertTrue(all.books.isEmpty())
            }
            assertTrue(library.books.isEmpty())
            // Nothing half-copied is left behind: no staged file in the library's directory.
            assertTrue(library.root.walkTopDown().none { it.isFile && it.name.endsWith(".part") })
        }
    }

    /**
     * 2.10.0 R2 (R1-导入-1): the system picker's result for "+" goes through [LibraryViewModel.importFromPicker]. A
     * wrong file is answered on the import page, which is asked to stay (a reason in the state, no close, no
     * message on the shelf, nothing imported); another format chosen takes the reason away; a good file closes
     * the page and imports; a cancelled picker closes it.
     */
    @Test
    fun aWrongFileFromThePickerIsAnsweredOnTheImportPageAndAGoodOneClosesIt() {
        Harness(context).use { library ->
            val closings = library.state().importPageClosings
            val epub = requestFor("epub")
            library.viewModel.beginPendingImport(epub)
            library.viewModel.importFromPicker(fileUri("冒充.epub"), epub)
            val wrong = library.until("the reason on the import page") { it.importProblem != null }
            assertEquals("这不是 EPUB 文件，请重新选择。", wrong.importProblem)
            assertEquals("The page must stay open", closings, wrong.importPageClosings)
            assertNull("The shelf says nothing; the page does", wrong.message)
            assertTrue(wrong.books.isEmpty())
            // Another format: the old reason is not about it any more.
            library.viewModel.clearImportProblem()
            assertNull(library.until("the reason gone") { it.importProblem == null }.importProblem)
            // Opening the picker again also takes a stale reason away.
            library.viewModel.importFromPicker(fileUri("冒充.epub"), epub)
            library.until("the reason again") { it.importProblem != null }
            library.viewModel.beginPendingImport(epub)
            library.until("the reason gone for the new pick") { it.importProblem == null }
            // A good file: the page is asked to close, and the book imports through the same entrance.
            library.viewModel.importFromPicker(fileUri("样本.epub"), epub)
            val good = library.until("the import's alert") {
                library.viewModel.prompt.value != null && !it.isImporting
            }
            assertEquals("导入成功", library.notice().title)
            assertTrue(library.notice().message, library.notice().message.endsWith("加入书架。"))
            assertNull(good.importProblem)
            assertEquals(closings + 1, good.importPageClosings)
            library.booksAfterSettling(1)
            // A cancelled picker closes the page as it always did.
            library.viewModel.closeImportPage()
            assertEquals(closings + 2, library.until("the page closed") { it.importPageClosings == closings + 2 }.importPageClosings)
            assertTrue(library.root.walkTopDown().none { it.isFile && it.name.endsWith(".part") })
        }
    }

    @Test
    fun theSameCheckRunsForABookAnotherAppHandsOver() {
        Harness(context).use { library ->
            val refused = library.handedOver(fileUri("冒充.epub"))
            assertEquals("无法导入文档", library.notice().title)
            assertEquals("这不是 EPUB 文件，请重新选择。", library.notice().message)
            assertTrue(refused.books.isEmpty())
            // An accepted one says nothing and opens, as on iOS.
            library.clear()
            library.viewModel.importPublication(fileUri("样本.epub"))
            val opened = runBlocking { withTimeout(120_000) { library.viewModel.events.first() } }
            val book = library.booksAfterSettling(1).single()
            assertEquals(book.id, (opened as LibraryEvent.OpenBook).bookId)
            assertNull(library.viewModel.prompt.value)
        }
    }

    @Test
    fun theFolderListsTheChosenFormatsFromSubfoldersNewestFirstAndImportsFromIt() {
        val resolver = context.contentResolver
        val tree = DocumentsContract.buildTreeDocumentUri(ImportFixtures.AUTHORITY, ImportFixtures.TREE_ROOT)
        assertEquals("root", ImportFolderScanner.folderName(resolver, tree))

        val books = LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.ALL)
        val bookScan = ImportFolderScanner.scan(resolver, tree, ImportFolderScanner.extensionsFor(books))
        // 封面.jpg, the hidden folder's book and the comics are not listed; newest first.
        assertEquals(
            listOf("冒充.epub", "样本.pdf", "新书.epub", "样本.docx", "样本.txt"),
            bookScan.files.map { it.name }
        )
        assertTrue(bookScan.files.all { it.size > 0 })
        assertTrue(!bookScan.reachedLimit)

        val comics = LibraryImportRequest(LibraryShelfKind.COMICS, LibraryImportChoice.ALL)
        assertEquals(
            listOf("样本.azw3", "冒充.epub", "样本.pdf", "样本.cbz", "新书.epub"),
            ImportFolderScanner.scan(resolver, tree, ImportFolderScanner.extensionsFor(comics)).files.map { it.name }
        )
        assertEquals(
            listOf("样本.pdf"),
            ImportFolderScanner.scan(
                resolver, tree,
                ImportFolderScanner.extensionsFor(LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.PDF))
            ).files.map { it.name }
        )

        Harness(context).use { library ->
            var imported = 0
            for (file in bookScan.files) {
                val state = library.pick(ImportFolderScanner.fileUri(tree, file), books)
                if (file.name == "冒充.epub") {
                    assertEquals("无法导入文档", library.notice().title)
                    assertEquals("这不是 EPUB 文件，请重新选择。", library.notice().message)
                } else {
                    assertEquals(file.name, "导入成功", library.notice().title)
                    assertNull(file.name, state.message)
                    imported += 1
                }
                library.booksAfterSettling(imported)
            }
            assertEquals(4, library.booksAfterSettling(4).size)

            val comicFiles = ImportFolderScanner.scan(resolver, tree, ImportFolderScanner.extensionsFor(comics)).files
                .filter { it.extension == "azw3" || it.extension == "cbz" }
            for (file in comicFiles) {
                library.pick(ImportFolderScanner.fileUri(tree, file), comics)
                assertEquals(file.name, "导入成功", library.notice().title)
            }
            val shelf = library.booksAfterSettling(6)
            assertNotNull(shelf.firstOrNull { it.sourceFormat == "comic" })
        }
    }
}
