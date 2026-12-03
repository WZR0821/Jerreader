package com.jerreader.android

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jerreader.android.library.ComicRepairPlan
import com.jerreader.android.library.ComicRepairService
import com.jerreader.android.library.LibraryBookService
import com.jerreader.android.library.LibraryImportException
import com.jerreader.android.library.LibraryImportService
import com.jerreader.android.data.RoomLibraryRepository
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryImportOutcome
import com.jerreader.shared.library.LibraryRepository
import com.jerreader.shared.ui.LibraryUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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

class LibraryViewModel(
    private val repository: LibraryRepository,
    private val importService: LibraryImportService,
    private val bookService: LibraryBookService,
    private val comicRepair: ComicRepairService? = null
) : ViewModel() {
    private val operation = MutableStateFlow(LibraryOperationState())
    private val promptState = MutableStateFlow<LibraryPrompt?>(null)
    /** The dialog the shelf shows (2.2.2); null for none. */
    val prompt: StateFlow<LibraryPrompt?> = promptState.asStateFlow()
    private val eventChannel = Channel<LibraryEvent>(capacity = Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    val uiState = combine(repository.observeBooks(), operation) { books, operationState ->
        LibraryUiState(
            books = books,
            isLoading = false,
            isImporting = operationState.isImporting,
            message = operationState.message
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LibraryUiState()
    )

    fun importEpub(source: Uri) = importPublication(source)

    /**
     * @param asComic 漫画 was chosen in the import sheet (2.2.0).
     * @param keepsOriginalLayout 用原版打开 (2.2.2): the EPUB as it is.
     */
    fun importPublication(source: Uri, asComic: Boolean = false, keepsOriginalLayout: Boolean = false) {
        if (operation.value.isImporting) return
        viewModelScope.launch {
            operation.value = LibraryOperationState(isImporting = true)
            runCatching { importService.importPublication(source, asComic, keepsOriginalLayout) }
                .onSuccess { outcome ->
                    operation.value = LibraryOperationState(
                        message = when (outcome) {
                            is LibraryImportOutcome.Imported -> "《${outcome.book.title}》已导入。"
                            is LibraryImportOutcome.AlreadyImported -> "该文件已在书架中。"
                        }
                    )
                    eventChannel.send(LibraryEvent.OpenBook(outcome.book.id))
                }
                .onFailure { error ->
                    if (error is LibraryImportException.ComicLayoutUnsupported) {
                        // The reason, and 用原版打开 (2.2.2).
                        operation.value = LibraryOperationState()
                        promptState.value = LibraryPrompt.OpenOriginalLayout(source, error.message.orEmpty())
                    } else {
                        operation.value = LibraryOperationState(
                            message = error.message ?: "无法导入该电子书。"
                        )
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
                .onSuccess {
                    operation.value = LibraryOperationState(message = "书籍已删除。")
                }
                .onFailure { error ->
                    operation.value = LibraryOperationState(
                        message = error.message ?: "无法删除该书籍。"
                    )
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
        tags: List<String>
    ) {
        viewModelScope.launch {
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
            }.onSuccess {
                operation.value = LibraryOperationState(message = "书籍信息已更新。")
            }.onFailure { error ->
                operation.value = LibraryOperationState(
                    message = error.message ?: "无法更新书籍信息。"
                )
            }
        }
    }

    fun updateSourceFormat(bookId: String, sourceFormat: String) {
        viewModelScope.launch {
            runCatching { repository.updateSourceFormat(bookId, sourceFormat) }
        }
    }

    /** Applies one batch edit inside the Room transaction when available. */
    fun updateBooks(
        books: List<LibraryBook>,
        category: String,
        series: String,
        language: String,
        tags: List<String>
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
                            language = language.ifBlank { book.language },
                            category = category.ifBlank { book.category },
                            series = series.ifBlank { book.series },
                            tags = (book.tags + tags).distinctBy(String::lowercase)
                        )
                    }
                }
            }.onSuccess {
                operation.value = LibraryOperationState(message = "批量编辑已完成。")
            }.onFailure { error ->
                operation.value = LibraryOperationState(
                    message = error.message ?: "批量编辑失败，未应用更改。"
                )
            }
        }
    }

    fun updateCover(bookId: String, source: Uri) {
        viewModelScope.launch {
            runCatching { bookService.updateCover(bookId, source) }
                .onSuccess {
                    operation.value = LibraryOperationState(message = "封面已更新。")
                }
                .onFailure { error ->
                    operation.value = LibraryOperationState(
                        message = error.message ?: "无法更新封面。"
                    )
                }
        }
    }

    companion object {
        fun factory(
            repository: LibraryRepository,
            importService: LibraryImportService,
            bookService: LibraryBookService,
            comicRepair: ComicRepairService? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LibraryViewModel(repository, importService, bookService, comicRepair) as T
        }
    }
}
