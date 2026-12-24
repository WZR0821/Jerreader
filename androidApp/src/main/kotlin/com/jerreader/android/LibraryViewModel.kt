package com.jerreader.android

import android.net.Uri
import com.jerreader.android.comic.ComicPageTranslationStore
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.jerreader.android.library.ComicRepairPlan
import com.jerreader.android.library.ComicRepairService
import com.jerreader.android.library.LibraryBookService
import com.jerreader.android.library.LibraryImportException
import com.jerreader.android.library.LibraryImportService
import com.jerreader.android.library.ScreenshotImportFinish
import com.jerreader.android.data.RoomLibraryRepository
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryImportOutcome
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryRepository
import com.jerreader.shared.library.LibraryShelfKind
import com.jerreader.shared.library.LibraryShelfPolicy
import com.jerreader.shared.ui.LibraryShelfLanding
import com.jerreader.shared.ui.LibraryUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

sealed interface LibraryEvent {
    data class OpenBook(val bookId: String) : LibraryEvent
}

/** What the shelf asks about a comic import or rebuild (2.2.2), as iOS `LibraryPrompt`. */
sealed interface LibraryPrompt {
    val title: String
    val message: String

    /** 漫画 was chosen for an EPUB a comic would not keep; offers 用原版打开. */
    data class OpenOriginalLayout(val source: Uri, override val message: String) : LibraryPrompt {
        override val title: String get() = "无法按漫画导入"
    }

    /** The rebuilt copy is ready; 重新生成 switches to it. */
    data class ConfirmComicRepair(val plan: ComicRepairPlan) : LibraryPrompt {
        override val title: String get() = "从原 EPUB 重新生成？"
        override val message: String get() = plan.message
    }

    /** What a rebuild came to, or why it could not be done. */
    data class Notice(override val title: String, override val message: String) : LibraryPrompt
}

private data class LibraryOperationState(
    val isImporting: Boolean = false,
    val message: String? = null
)

/** Where the shelf remembers 书籍 or 漫画 (2.5.0); the app keeps it in its settings. */
interface LibraryShelfKindStorage {
    fun load(): LibraryShelfKind
    fun save(kind: LibraryShelfKind)

    /** For hosts without settings: remembered while the shelf lives. */
    class InMemory(private var kind: LibraryShelfKind = LibraryShelfKind.BOOKS) : LibraryShelfKindStorage {
        override fun load(): LibraryShelfKind = kind
        override fun save(kind: LibraryShelfKind) {
            this.kind = kind
        }
    }
}

/** What the import page says of the last pick, and how many times it has been asked to close (2.10.0 R2). */
private data class ImportPageState(
    val problem: String? = null,
    val closings: Int = 0
)

/** The section on show and, once an import or 按漫画阅读 moved the shelf, where to. */
private data class LibraryShelfState(
    val kind: LibraryShelfKind,
    val landing: LibraryShelfLanding? = null
)

class LibraryViewModel(
    private val repository: LibraryRepository,
    private val importService: LibraryImportService,
    private val bookService: LibraryBookService,
    private val comicRepair: ComicRepairService? = null,
    private val shelfStorage: LibraryShelfKindStorage = LibraryShelfKindStorage.InMemory(),
    /** 整页翻译's kept translations (2.5.0): a regenerated comic's are forgotten. */
    private val comicPageTranslations: ComicPageTranslationStore? = null,
    /** What must outlive the system ending the app while a picker is open. */
    private val savedState: SavedStateHandle = SavedStateHandle()
) : ViewModel() {
    private val operation = MutableStateFlow(LibraryOperationState())
    private val shelf = MutableStateFlow(LibraryShelfState(shelfStorage.load()))
    private val promptState = MutableStateFlow<LibraryPrompt?>(null)
    /** 2.10.0 R2: what the import page (kept open under the system picker) says of the last pick, and how often it was asked to close. */
    private val importPage = MutableStateFlow(ImportPageState())
    /** The dialog the shelf shows (2.2.2); null for none. */
    val prompt: StateFlow<LibraryPrompt?> = promptState.asStateFlow()
    private val eventChannel = Channel<LibraryEvent>(capacity = Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    /** What an import has to say once the reader it opened closes (2.5.0). */
    private var noticeAfterReader: String? = null
    /** A reader was started over the shelf and has not come back yet. */
    private var isReaderOpen = false
    /**
     * Numbers each landing. Kept in the saved state: the shelf remembers the
     * last one it handled across the app being ended, so a count starting
     * again at 1 would be taken for one already handled.
     */
    private var landingCount: Long
        get() = savedState.get<Long>(KEY_LANDING_COUNT) ?: 0L
        set(value) {
            savedState[KEY_LANDING_COUNT] = value
        }
    /** The last 编辑书籍 save, which 按漫画阅读's notice waits for. */
    private var bookUpdateJob: Job? = null

    val uiState = combine(repository.observeBooks(), operation, shelf, importPage) { books, operationState, shelfState, page ->
        LibraryUiState(
            books = books,
            isLoading = false,
            isImporting = operationState.isImporting,
            message = operationState.message,
            shelfKind = shelfState.kind,
            shelfLanding = shelfState.landing,
            importProblem = page.problem,
            importPageClosings = page.closings
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LibraryUiState(shelfKind = shelf.value.kind)
    )

    /** 书籍 or 漫画 chosen on the shelf (2.5.0); remembered between launches. */
    fun selectShelf(kind: LibraryShelfKind) {
        if (shelf.value.kind == kind) return
        shelf.value = shelf.value.copy(kind = kind)
        shelfStorage.save(kind)
    }

    /**
     * Moves the shelf to [kind] with that section's folder and format filters
     * cleared, so the book that took it there shows (2.5.0).
     */
    private fun landOn(kind: LibraryShelfKind) {
        landingCount += 1
        shelf.value = LibraryShelfState(kind, LibraryShelfLanding(kind, landingCount))
        shelfStorage.save(kind)
    }

    /** The reader was started over the shelf (2.5.0). */
    fun readerOpened() {
        isReaderOpen = true
    }

    /** The shelf is on screen again: an import's notice waits for this (2.5.0). */
    fun shelfResumed() {
        if (!isReaderOpen) return
        isReaderOpen = false
        val notice = noticeAfterReader ?: return
        noticeAfterReader = null
        operation.value = operation.value.copy(message = notice)
    }

    fun importEpub(source: Uri) = importPublication(source)

    /** "+" opened the file picker for [request] (2.5.0): kept until the pick comes back, through a turn of the phone or the app being ended. */
    private var importGeneration = 0L

    fun beginPendingImport(request: LibraryImportRequest) {
        clearImportProblem()
        savedState[KEY_PENDING_SHELF] = request.shelf.storageValue
        savedState[KEY_PENDING_CHOICE] = request.choice.id
    }

    /** The section and format the pick that came back was started for, once; null when none was kept. */
    fun takePendingImport(): LibraryImportRequest? {
        val shelfValue = savedState.remove<String>(KEY_PENDING_SHELF)
        val choiceId = savedState.remove<String>(KEY_PENDING_CHOICE)
        val shelfKind = LibraryShelfKind.entries.firstOrNull { it.storageValue == shelfValue } ?: return null
        val choice = choiceId?.let(LibraryImportChoice::fromId) ?: return null
        return LibraryImportRequest(shelfKind, choice)
    }

    /**
     * A file picked after "+" (2.5.0). Its name must fit the format chosen in
     * the import sheet: the picker can only let AZW3 and MOBI through as any
     * binary data. On 漫画 an EPUB or PDF is read as a comic. A name that does
     * not fit is a notice on the shelf, as on iOS; a file that is not what its
     * name says fails the import itself.
     */
    fun importPicked(source: Uri, request: LibraryImportRequest) {
        if (operation.value.isImporting) return
        viewModelScope.launch {
            val name = pickedName(source)
            if (name != null && !LibraryShelfPolicy.accepts(request.choice, request.shelf, name)) {
                operation.value = LibraryOperationState(
                    message = LibraryShelfPolicy.wrongFileMessage(request.choice, request.shelf)
                )
                return@launch
            }
            importPublication(source, asComic = request.asComic, shelfAtImport = request.shelf, opensAfterImport = false)
        }
    }

    /** A batch never opens a reader or interrupts the next file with a dialog. */
    fun importFromPicker(sources: List<Uri>, request: LibraryImportRequest, onAccepted: () -> Unit = {}) {
        if (sources.isEmpty() || operation.value.isImporting) return
        if (sources.size == 1) {
            importFromPicker(sources.first(), request, onAccepted)
            return
        }
        importGeneration++
        operation.value = LibraryOperationState(isImporting = true)
        importPage.value = ImportPageState(closings = importPage.value.closings + 1)
        onAccepted()
        viewModelScope.launch {
            var imported = 0
            var duplicates = 0
            var failed = 0
            var firstIssue: String? = null
            var firstShelf: LibraryShelfKind? = null
            fun failure(index: Int, name: String?, reason: String) {
                failed++
                if (firstIssue != null) return
                val leaf = name.orEmpty().substringAfterLast('/').substringAfterLast('\\')
                    .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim()
                val label = if (leaf.codePointCount(0, leaf.length) > 48) {
                    leaf.substring(0, leaf.offsetByCodePoints(0, 30)) + "…" +
                        leaf.substring(leaf.offsetByCodePoints(leaf.length, -17))
                } else leaf
                val detail = if (label.isEmpty()) "" else "（$label）"
                firstIssue = "第 ${index + 1} 项未导入$detail，$reason"
            }
            try {
                for ((index, uri) in sources.withIndex()) {
                    coroutineContext.ensureActive()
                    val name = pickedName(uri)
                    try {
                        val problem = checkPicked(uri, request, name)
                        if (problem != null) {
                            failure(index, name, problem)
                            continue
                        }
                        when (val result = importService.importPublication(uri, asComic = request.asComic)) {
                            is LibraryImportOutcome.AlreadyImported -> duplicates++
                            is LibraryImportOutcome.Imported -> {
                                imported++
                                if (firstShelf == null) firstShelf = LibraryShelfKind.of(result.book.sourceFormat)
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        failure(index, name, when (error) {
                            is LibraryImportException.ComicLayoutUnsupported -> "请单独选择并用原版打开。"
                            is LibraryImportException -> error.message ?: "请单独选择后重试。"
                            else -> "请检查文件和读取权限。"
                        })
                    }
                }
                firstShelf?.let(::landOn)
                val counts = "成功 $imported 本，重复 $duplicates 本，失败 $failed 本。"
                promptState.value = LibraryPrompt.Notice("导入完成", counts + (firstIssue?.let { "\n$it" } ?: ""))
            } finally {
                operation.value = LibraryOperationState()
            }
        }
    }

    /**
     * A file the system picker returned for "+" (2.10.0 R2, R1-导入-1). A file that cannot be imported for
     * [request] is answered on the import page, which stays open for another pick; one that can closes the
     * page and goes the way [importPicked] does.
     */
    fun importFromPicker(source: Uri, request: LibraryImportRequest, onAccepted: () -> Unit = {}) {
        if (operation.value.isImporting) return
        val generation = ++importGeneration
        viewModelScope.launch {
            val problem = checkPicked(source, request)
            if (generation != importGeneration) return@launch
            if (problem != null) {
                importPage.value = importPage.value.copy(problem = problem)
                return@launch
            }
            importPage.value = ImportPageState(problem = null, closings = importPage.value.closings + 1)
            onAccepted()
            importPublication(source, asComic = request.asComic, shelfAtImport = request.shelf, opensAfterImport = false)
        }
    }

    /** The system picker for "+" was cancelled (or its request was lost): the import page closes, as it always did. */
    fun closeImportPage() {
        importGeneration++
        importPage.value = ImportPageState(problem = null, closings = importPage.value.closings + 1)
    }

    /** "+" is about to open the picker again, or another format was chosen: the last reason is stale. */
    fun clearImportProblem() {
        importGeneration++
        if (importPage.value.problem != null) importPage.value = importPage.value.copy(problem = null)
    }

    /**
     * Why a picked file cannot be imported for [request], in the words the
     * shelf shows, or null when it can (2.10.0 §2.5): its name must fit the
     * format chosen, and its first bytes must be what the name says. The
     * folder list asks this too, so a wrong file is said right there and the
     * list stays for another pick.
     */
    suspend fun checkPicked(source: Uri, request: LibraryImportRequest): String? =
        checkPicked(source, request, pickedName(source))

    private suspend fun pickedName(source: Uri): String? = try {
        importService.displayName(source)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun checkPicked(source: Uri, request: LibraryImportRequest, name: String?): String? {
        if (name != null && !LibraryShelfPolicy.accepts(request.choice, request.shelf, name)) {
            return LibraryShelfPolicy.wrongFileMessage(request.choice, request.shelf)
        }
        return importService.contentMismatch(source)
    }

    /**
     * @param asComic 漫画 was chosen in the import sheet (2.2.0); 2.5.0: "+"
     *   was pressed on 漫画.
     * @param keepsOriginalLayout 用原版打开 (2.2.2): the EPUB as it is.
     * @param shelfAtImport the section "+" was pressed on, or the one on show
     *   for a file handed over by another app (2.5.0).
     */
    fun importPublication(
        source: Uri,
        asComic: Boolean = false,
        keepsOriginalLayout: Boolean = false,
        shelfAtImport: LibraryShelfKind = shelf.value.kind,
        opensAfterImport: Boolean = true
    ) {
        if (operation.value.isImporting) return
        viewModelScope.launch {
            // Every way in (picker, folder list, 用 Jerreader 打开, 分享到 Jerreader)
            // ends here, so the first-bytes check of 2.10.0 §2.5 is made here too.
            operation.value = LibraryOperationState(isImporting = true)
            importService.contentMismatch(source)?.let { message ->
                importFailed(message)
                return@launch
            }
            runCatching { importService.importPublication(source, asComic, keepsOriginalLayout) }
                .onSuccess { outcome ->
                    // A pick of a book already on the shelf is refused, as on
                    // iOS; one handed over by another app just opens it.
                    if (outcome is LibraryImportOutcome.AlreadyImported && !opensAfterImport) {
                        importFailed("这本电子书已经在书架中，无需重复导入。")
                        return@onSuccess
                    }
                    // The shelf follows the book to its section (2.5.0); an
                    // EPUB imported on 书籍 that turned out to be pictures
                    // says so, once the reader closes if it was opened.
                    landOn(LibraryShelfKind.of(outcome.book.sourceFormat))
                    val notice = (outcome as? LibraryImportOutcome.Imported)?.let { imported ->
                        val sourceName = runCatching { importService.displayName(source) }.getOrDefault("")
                        LibraryShelfPolicy.importNotice(
                            shelfAtImport = shelfAtImport,
                            chosenAsComic = asComic && !keepsOriginalLayout,
                            sourceFileName = sourceName,
                            importedSourceFormat = imported.book.sourceFormat
                        )
                    }
                    noticeAfterReader = notice.takeIf { opensAfterImport }
                    operation.value = LibraryOperationState(message = notice.takeUnless { opensAfterImport })
                    if (opensAfterImport) {
                        eventChannel.send(LibraryEvent.OpenBook(outcome.book.id))
                    } else {
                        val format = when (outcome.book.sourceFormat.lowercase()) {
                            "comic" -> "漫画"
                            "text" -> "TXT"
                            else -> outcome.book.sourceFormat.uppercase()
                        }
                        promptState.value = LibraryPrompt.Notice(
                            "导入成功",
                            "《${outcome.book.title}》已作为 $format 加入书架。"
                        )
                    }
                }
                .onFailure { error ->
                    if (error is LibraryImportException.ComicLayoutUnsupported) {
                        // The reason, and 用原版打开 (2.2.2).
                        operation.value = LibraryOperationState()
                        promptState.value = LibraryPrompt.OpenOriginalLayout(source, error.message.orEmpty())
                    } else {
                        importFailed(importFailureMessage(error))
                    }
                }
        }
    }

    /** One file that could not be imported: iOS's 无法导入文档. */
    private fun importFailed(message: String) {
        operation.value = LibraryOperationState()
        promptState.value = LibraryPrompt.Notice("无法导入文档", message)
    }

    /** iOS `BookImportError`'s words for what Android throws as something else. */
    private fun importFailureMessage(error: Throwable): String = when {
        error is LibraryImportException -> error.message
        error.message?.contains("ENOSPC") == true -> "无法将电子书保存到本机。请检查可用空间后重试。"
        error is java.io.IOException || error is SecurityException ->
            "无法读取所选文件。请确认文件仍在“文件”App 中并重新选择。"
        else -> null
    } ?: "导入过程中出现问题，请稍后重试。"

    /**
     * 截图成册 finished (2.6.0): a new comic lands on 漫画 and opens, as an
     * import does; pictures added to a comic are said on the shelf.
     */
    fun screenshotComicFinished(finish: ScreenshotImportFinish) {
        viewModelScope.launch {
            landOn(LibraryShelfKind.COMICS)
            when (finish) {
                is ScreenshotImportFinish.Created -> {
                    noticeAfterReader = "《${finish.book.title}》已生成。"
                    eventChannel.send(LibraryEvent.OpenBook(finish.book.id))
                }
                is ScreenshotImportFinish.Appended -> {
                    if (finish.result.stateSaved) {
                        operation.value = LibraryOperationState(message = finish.result.message)
                    } else {
                        promptState.value = LibraryPrompt.Notice("已加入新页", finish.result.message)
                    }
                }
            }
        }
    }

    /** 用原版打开: imports the EPUB the comic import refused as it is. */
    fun openOriginalLayout(prompt: LibraryPrompt.OpenOriginalLayout) {
        promptState.value = null
        importPublication(prompt.source, asComic = false, keepsOriginalLayout = true)
    }

    // MARK: 从原 EPUB 重新生成 (2.2.2)

    /** Builds the new copy from the picked EPUB and asks before switching to it. */
    fun prepareComicRepair(bookId: String, source: Uri) {
        val service = comicRepair ?: return
        if (operation.value.isImporting) return
        viewModelScope.launch {
            operation.value = LibraryOperationState(isImporting = true)
            runCatching { service.prepare(bookId, source) }
                .onSuccess { plan ->
                    operation.value = LibraryOperationState()
                    promptState.value = LibraryPrompt.ConfirmComicRepair(plan)
                }
                .onFailure { error ->
                    operation.value = LibraryOperationState()
                    promptState.value = LibraryPrompt.Notice("无法重新生成", comicRepairMessage(error))
                }
        }
    }

    /** 重新生成: switches the book to its new copy, then removes the old one. */
    fun confirmComicRepair(prompt: LibraryPrompt.ConfirmComicRepair) {
        val service = comicRepair ?: return
        promptState.value = null
        viewModelScope.launch {
            operation.value = LibraryOperationState(isImporting = true)
            runCatching { service.apply(prompt.plan) }
                .onSuccess { result ->
                    // The new copy's pages are other pictures: what 整页翻译
                    // kept for the old ones is only stale space (2.5.0).
                    comicPageTranslations?.let { store ->
                        withContext(Dispatchers.IO) { runCatching { store.removeBook(prompt.plan.bookId) } }
                    }
                    operation.value = LibraryOperationState()
                    promptState.value = LibraryPrompt.Notice("已重新生成", result.message)
                }
                .onFailure { error ->
                    operation.value = LibraryOperationState()
                    promptState.value = LibraryPrompt.Notice(
                        "无法重新生成",
                        error.message ?: "书架记录没有更新，这本书仍使用原来的副本。请稍后重试。"
                    )
                }
        }
    }

    /** 取消: the book stays on its copy and the new one is deleted. */
    fun cancelComicRepair(prompt: LibraryPrompt.ConfirmComicRepair) {
        promptState.value = null
        val service = comicRepair ?: return
        viewModelScope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { service.discard(prompt.plan) } }
        }
    }

    fun dismissPrompt() {
        promptState.value = null
    }

    private fun comicRepairMessage(error: Throwable): String = when (error) {
        is LibraryImportException.ComicLayoutUnsupported -> "无法从这本 EPUB 重新生成漫画：${error.reason}。"
        else -> error.message ?: "重新生成没有完成，请稍后重试。"
    }

    fun deleteBook(bookId: String) {
        viewModelScope.launch {
            runCatching { bookService.delete(bookId) }
                // 成功时书架上什么都不说，失败弹提示框：和 iOS 一样。
                .onFailure {
                    // The row may be gone already, with only its files left behind: iOS's 书籍已移除.
                    val removed = runCatching { repository.book(bookId) == null }.getOrDefault(false)
                    promptState.value = if (removed) {
                        LibraryPrompt.Notice("书籍已移除", "书籍已从书架移除，但部分本地文件未能清理，可能暂时占用少量存储空间。")
                    } else {
                        LibraryPrompt.Notice("无法删除电子书", "书架记录删除失败，电子书和封面仍保留在本机。请稍后重试。")
                    }
                }
        }
    }

    fun clearMessage() {
        operation.value = operation.value.copy(message = null)
    }

    override fun onCleared() {
        eventChannel.close()
        super.onCleared()
    }

    fun updateBook(
        bookId: String,
        title: String,
        author: String?,
        language: String?,
        category: String,
        series: String,
        tags: List<String>,
        onSaved: () -> Unit = {}
    ) {
        bookUpdateJob = viewModelScope.launch {
            runCatching {
                repository.updateOrganization(
                    id = bookId,
                    title = title,
                    author = author,
                    language = language,
                    category = category,
                    series = series,
                    tags = tags
                )
            }.onSuccess { onSaved() }.onFailure {
                promptState.value = LibraryPrompt.Notice("无法保存书籍信息", "修改没有写入，请稍后重试。")
            }
        }
    }

    /**
     * 按漫画阅读 for a PDF. Only the record changes; the file stays as it is.
     * Moving the book to the other section says so, once the rest of the
     * same save is in (2.5.0).
     */
    fun updateSourceFormat(bookId: String, sourceFormat: String) {
        val bookUpdate = bookUpdateJob
        viewModelScope.launch {
            bookUpdate?.join()
            val before = runCatching { repository.book(bookId)?.sourceFormat }.getOrNull()
            runCatching { repository.updateSourceFormat(bookId, sourceFormat) }
                .onSuccess {
                    val notice = before?.let { LibraryShelfPolicy.moveNotice(it, sourceFormat) }
                    if (notice != null) operation.value = LibraryOperationState(message = notice)
                }
        }
    }

    /** Applies one batch edit inside the Room transaction when available. */
    fun updateBooks(
        books: List<LibraryBook>,
        /** Null leaves the folder, series or language alone; blank clears it (iOS 批量整理's switches). */
        category: String?,
        series: String?,
        language: String?,
        tags: List<String>,
        onSaved: () -> Unit = {}
    ) {
        if (books.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                val roomRepository = repository as? RoomLibraryRepository
                if (roomRepository != null) {
                    roomRepository.updateOrganizationBatch(
                        books = books,
                        category = category,
                        series = series,
                        language = language,
                        tagsToAdd = tags
                    )
                } else {
                    books.forEach { book ->
                        repository.updateOrganization(
                            id = book.id,
                            title = book.title,
                            author = book.author,
                            language = if (language == null) book.language else language.trim().ifBlank { null },
                            category = category?.trim() ?: book.category,
                            series = series?.trim() ?: book.series,
                            tags = (book.tags + tags).distinctBy(String::lowercase)
                        )
                    }
                }
            }.onSuccess { onSaved() }.onFailure {
                promptState.value = LibraryPrompt.Notice("批量整理失败", "修改没有写入，请稍后重试。")
            }
        }
    }

    fun updateCover(bookId: String, source: Uri) {
        viewModelScope.launch {
            runCatching { bookService.updateCover(bookId, source) }
                .onFailure {
                    promptState.value = LibraryPrompt.Notice("无法读取封面", "请选择一张可读取的图片后重试。")
                }
        }
    }

    companion object {
        private const val KEY_LANDING_COUNT = "library.landingCount"
        private const val KEY_PENDING_SHELF = "library.pendingImport.shelf"
        private const val KEY_PENDING_CHOICE = "library.pendingImport.choice"

        fun factory(
            repository: LibraryRepository,
            importService: LibraryImportService,
            bookService: LibraryBookService,
            comicRepair: ComicRepairService? = null,
            shelfStorage: LibraryShelfKindStorage = LibraryShelfKindStorage.InMemory(),
            comicPageTranslations: ComicPageTranslationStore? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LibraryViewModel(repository, importService, bookService, comicRepair, shelfStorage, comicPageTranslations) as T

            /** With the activity's saved state, so a pick in progress survives the app being ended. */
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val savedState = runCatching { extras.createSavedStateHandle() }.getOrElse { SavedStateHandle() }
                return LibraryViewModel(
                    repository,
                    importService,
                    bookService,
                    comicRepair,
                    shelfStorage,
                    comicPageTranslations,
                    savedState
                ) as T
            }
        }
    }
}
