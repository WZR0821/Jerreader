package com.jerreader.shared.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryShelfKind
import com.jerreader.shared.library.LibraryShelfPolicy
import kotlinx.coroutines.delay
import kotlin.time.Clock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import com.jerreader.shared.library.LibraryNaturalOrder

data class LibraryUiState(
    val books: List<LibraryBook> = emptyList(),
    val isLoading: Boolean = true,
    val isImporting: Boolean = false,
    val message: String? = null,
    /** 小说 or 漫画, the section on show (2.5.0). */
    val shelfKind: LibraryShelfKind = LibraryShelfKind.BOOKS,
    /** The last time an import moved the shelf to a book's section (2.5.0). */
    val shelfLanding: LibraryShelfLanding? = null,
    /**
     * 2.10.0 R2 (R1-导入-1): why the file the system picker returned cannot be imported
     * ("这不是 EPUB 文件，请重新选择。"). Shown on the import page, which stays open so
     * another can be chosen; null when there is nothing to say.
     */
    val importProblem: String? = null,
    /**
     * How many times the host has asked the import page to close (a pick that went through, or a
     * picker cancelled). The page opened by "+" stays open under the system picker so a wrong pick
     * can be answered on it; a change here closes it.
     */
    val importPageClosings: Int = 0
)

/**
 * The shelf was moved to [shelf] for a book it now shows (2.5.0): that
 * section's folder and format filters are cleared so the book is in view.
 * [id] tells one move from the next.
 */
data class LibraryShelfLanding(val shelf: LibraryShelfKind, val id: Long)

/** The key of the ⋯ menu's 格式 filter for a book (2.5.0). */
private fun LibraryBook.shelfFormatKey(): String =
    LibraryShelfPolicy.formatKey(sourceFormat, publicationFileName)

fun LibraryBook.matchesShelfSearch(query: String): Boolean =
    query.isEmpty() || listOf(
        title,
        author.orEmpty(),
        category,
        series,
        tags.joinToString(" ")
    ).any { it.contains(query, ignoreCase = true) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JerreaderLibraryApp(
    state: LibraryUiState,
    /**
     * Opens the system picker limited to the MIME types chosen in the import
     * sheet, with the section "+" was pressed on and the format (2.5.0).
     */
    onImport: (mimeTypes: List<String>, request: LibraryImportRequest) -> Unit,
    onOpenBook: (String) -> Unit,
    onDeleteBook: (String) -> Unit,
    /**
     * 小说｜漫画 chosen (2.5.0); the host remembers it and hands it back in
     * [LibraryUiState.shelfKind]. Null keeps the choice here, for hosts
     * without a store.
     */
    onSelectShelf: ((LibraryShelfKind) -> Unit)? = null,
    /**
     * Offered on an empty shelf, which is what a reinstall looks like. Null
     * hides the entry point on hosts that have no backup centre.
     */
    onRestoreBackup: (() -> Unit)? = null,
    onDismissMessage: () -> Unit = {},
    onPickCover: (((String) -> Unit) -> Unit)? = null,
    coverDraftContent: (@Composable (String) -> Unit)? = null,
    onSaveCover: (String, String) -> Unit = { _, _ -> },
    onUpdateSourceFormat: (id: String, sourceFormat: String, language: String?) -> Unit = { _, _, _ -> },
    onUpdateBook: (
        id: String,
        title: String,
        author: String?,
        language: String?,
        category: String,
        series: String,
        tags: List<String>,
        /** Called once it is written; 编辑书籍 closes then, and stays with what was typed otherwise. */
        onSaved: () -> Unit
    ) -> Unit = { _, _, _, _, _, _, _, onSaved -> onSaved() },
    /** A null folder, series or language leaves it as it is; a blank one clears it, as iOS's 修改文件夹 / 系列 / 语言 switches do. */
    onBatchUpdateBooks: (
        selectedIds: Set<String>,
        category: String?,
        series: String?,
        language: String?,
        tags: List<String>,
        onSaved: () -> Unit
    ) -> Unit = { selectedIds, category, series, language, tags, onSaved ->
        state.books.filter { it.id in selectedIds }.forEach { book ->
            onUpdateBook(
                book.id,
                book.title,
                book.author,
                language?.ifBlank { null } ?: book.language.takeIf { language == null },
                category?.trim() ?: book.category,
                series?.trim() ?: book.series,
                (book.tags + tags).map(String::trim).filter(String::isNotBlank)
                    .distinctBy(String::lowercase),
                {}
            )
        }
        onSaved()
    },
    /**
     * Opens a book from its cover, with the cover's bounds in window pixels
     * (`boundsInWindow`, so clipped to what is on screen) for an opening
     * animation that grows out of the cover, as the iOS zoom does. Null, or a
     * tap without known bounds, falls back to [onOpenBook].
     */
    onOpenBookAt: ((bookId: String, coverBoundsInWindow: Rect) -> Unit)? = null,
    onOpenDeskAt: ((bookId: String, pageInWindow: Rect) -> Unit)? = null,
    /**
     * The device time zone's offset from UTC at an instant, in milliseconds,
     * for today's date under the 书架 title. Null leaves the date line out.
     */
    utcOffsetMillisAt: ((epochMillis: Long) -> Int)? = null,
    modifier: Modifier = Modifier,
    coverContent: (@Composable (LibraryBook) -> Unit)? = null,
    /** The grid chip's text where it is not the file format (截图 / 拍照 for a comic made on the device); null keeps the format. */
    formatLabel: ((LibraryBook) -> String?)? = null,
    bottomBar: @Composable () -> Unit = {},
    /** 本章还剩约 N 分钟 on the 继续阅读 card (2.1.0 §9); null for no line. */
    chapterEstimate: ((LibraryBook) -> String?)? = null,
    /**
     * 从原 EPUB 重新生成 (2.2.2): offered in the menu of each book
     * [canRegenerateComic] accepts; null hides it everywhere.
     */
    onRegenerateComic: ((String) -> Unit)? = null,
    canRegenerateComic: (LibraryBook) -> Boolean = { false },
    /**
     * 截图／图片 (2.6.0): the system photo picker for several pictures, with
     * the section and format; null leaves only Files.
     */
    onImportPhotos: ((LibraryImportRequest) -> Unit)? = null,
    /** 只看指定格式 (2.10.0 §2.5): the app's own folder list; null hides the switch. */
    onImportFromFolder: ((LibraryImportRequest) -> Unit)? = null,
    /** What the folder list above is showing; null while it is closed. */
    importFolderRequest: LibraryImportRequest? = null,
    /** Whether the import page opens on 只看指定格式; read once each time it opens. */
    initialImportDirectoryMode: () -> Boolean = { false },
    /** 截图／图片: the system folder picker, every picture of one folder. Null hides the card. */
    onImportScreenshotFolder: (() -> Unit)? = null,
    /** 拍照扫描 (2.10.0 R5): the button beside 截图／图片 on 漫画, with the camera and the album; null hides it. */
    photoScan: PhotoScanImportActions? = null,
    /** The format on the import page was changed: the reason for the last pick no longer applies. */
    onClearImportProblem: () -> Unit = {},
    spine: suspend (LibraryBook) -> SpineArt = { SpineArt.from(it.fingerprint) },
    deskInfo: @Composable (LibraryBook) -> DeskContent = { DeskContent() },
    columnContent: HomeColumnContent = { text, _, ink, modifier -> Text(text, modifier, color = ink) },
    cropContent: @Composable (String, Float) -> Unit = { _, _ -> }
) {
    var pendingDeletion by remember { mutableStateOf<LibraryBook?>(null) }
    var editingBook by remember { mutableStateOf<LibraryBook?>(null) }
    // 更换封面 opens 管理书籍 with the picker up; 保存 applies the new cover, as on iOS.
    var coverOnOpen by remember { mutableStateOf(false) }
    var searchQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    // 小说｜漫画 (2.5.0). Hosts without a store keep the choice here.
    var localShelfKind by rememberSaveable { mutableStateOf(state.shelfKind) }
    val shelfKind = if (onSelectShelf == null) localShelfKind else state.shelfKind
    val selectShelf: (LibraryShelfKind) -> Unit = { kind ->
        if (onSelectShelf == null) localShelfKind = kind else onSelectShelf(kind)
    }
    // Each section keeps its own folder, format and sort order (2.5.0).
    var booksCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var comicsCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var booksFormat by rememberSaveable { mutableStateOf<String?>(null) }
    var comicsFormat by rememberSaveable { mutableStateOf<String?>(null) }
    var booksSortOrder by rememberSaveable { mutableStateOf(LibrarySortOrder.RECENT) }
    var comicsSortOrder by rememberSaveable { mutableStateOf(LibrarySortOrder.RECENT) }
    fun setCategory(kind: LibraryShelfKind, value: String?) {
        if (kind == LibraryShelfKind.BOOKS) booksCategory = value else comicsCategory = value
    }
    fun setFormat(kind: LibraryShelfKind, value: String?) {
        if (kind == LibraryShelfKind.BOOKS) booksFormat = value else comicsFormat = value
    }
    fun setSortOrder(kind: LibraryShelfKind, value: LibrarySortOrder) {
        if (kind == LibraryShelfKind.BOOKS) booksSortOrder = value else comicsSortOrder = value
    }
    val selectedCategory = if (shelfKind == LibraryShelfKind.BOOKS) booksCategory else comicsCategory
    val selectedFormat = if (shelfKind == LibraryShelfKind.BOOKS) booksFormat else comicsFormat
    val sortOrder = if (shelfKind == LibraryShelfKind.BOOKS) booksSortOrder else comicsSortOrder
    var isBatchEditing by remember { mutableStateOf(false) }
    var isShowingImportOptions by rememberSaveable { mutableStateOf(false) }
    // The host closes the import page when a pick went through or the picker was cancelled.
    var seenImportPageClosings by rememberSaveable { mutableStateOf(state.importPageClosings) }
    LaunchedEffect(state.importPageClosings) {
        if (state.importPageClosings != seenImportPageClosings) {
            seenImportPageClosings = state.importPageClosings
            isShowingImportOptions = false
        }
    }
    var isLibraryMenuExpanded by remember { mutableStateOf(false) }
    // The books of the section on show.
    val sectionBooks = remember(state.books, shelfKind) {
        state.books.filter { LibraryShelfKind.of(it.sourceFormat) == shelfKind }
    }
    val categories = remember(sectionBooks) { sectionBooks.map(LibraryBook::category)
        .filter(String::isNotBlank)
        .distinct()
        .sorted() }
    // The ⋯ menu's 格式 group: only this section's formats, and none when
    // there is nothing to choose between.
    val formatOptions = remember(sectionBooks) {
        LibraryShelfPolicy.formatOptions(sectionBooks.map { it.shelfFormatKey() })
    }
    val displayedBooks = remember(sectionBooks, searchQuery, selectedCategory, selectedFormat, sortOrder) { sectionBooks
        .filter { book ->
            val matchesCategory = selectedCategory == null || book.category == selectedCategory
            val matchesQuery = book.matchesShelfSearch(searchQuery.trim())
            val matchesFormat = selectedFormat == null || book.shelfFormatKey() == selectedFormat
            matchesCategory && matchesFormat && matchesQuery
        }
        .let { books ->
            when (sortOrder) {
                LibrarySortOrder.RECENT -> books.sortedByDescending {
                    it.lastOpenedAtEpochMillis ?: it.importedAtEpochMillis
                }
                LibrarySortOrder.TITLE -> books.sortedWith(compareBy(LibraryNaturalOrder) { it.title })
                LibrarySortOrder.AUTHOR -> books.sortedWith(compareBy(LibraryNaturalOrder) { it.author.orEmpty() })
            }
        } }
    // 漫画里有 N 个结果: this section found nothing for the search, the other
    // did. Both sides count by the search alone, the folder and format
    // filters left out (2.5.0, as iOS).
    val searchHint = remember(state.books, shelfKind, searchQuery) {
        val query = searchQuery.trim()
        if (query.isEmpty()) {
            null
        } else {
            LibraryShelfPolicy.searchHint(
                shelf = shelfKind,
                currentCount = state.books.count {
                    LibraryShelfKind.of(it.sourceFormat) == shelfKind && it.matchesShelfSearch(query)
                },
                otherCount = state.books.count {
                    LibraryShelfKind.of(it.sourceFormat) == shelfKind.other && it.matchesShelfSearch(query)
                }
            )
        }
    }
    val switchToOtherShelf: () -> Unit = {
        // Every result it counted shows: the other section's filters go.
        val other = shelfKind.other
        setCategory(other, null)
        setFormat(other, null)
        selectShelf(other)
    }
    // The folder or format being filtered on can lose its last book (moved,
    // renamed, deleted, or moved to the other section); the filter then
    // stayed on with nothing left to clear it.
    LaunchedEffect(state.isLoading, shelfKind, categories, formatOptions) {
        if (state.isLoading) return@LaunchedEffect
        if (selectedCategory != null && selectedCategory !in categories) setCategory(shelfKind, null)
        if (selectedFormat != null && selectedFormat !in formatOptions) setFormat(shelfKind, null)
    }
    // An import moved the shelf to its book's section: clear that section's
    // filters so the book shows, as iOS `showSection(of:)` does.
    var handledLandingId by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(state.shelfLanding) {
        val landing = state.shelfLanding ?: return@LaunchedEffect
        if (landing.id == handledLandingId) return@LaunchedEffect
        handledLandingId = landing.id
        setCategory(landing.shelf, null)
        setFormat(landing.shelf, null)
    }
    // Items of a section the switch just brought in slide in from the side
    // of its tab; items composed later (scrolling, a closed reader) do not.
    var shownShelfKind by remember { mutableStateOf(shelfKind) }
    val isSwitchingShelf = shownShelfKind != shelfKind
    SideEffect { if (shownShelfKind != shelfKind) shownShelfKind = shelfKind }

    // The shelf's first second on screen once loaded: the one time the
    // dashboard and the grid rise in one after another. Saveable, so a tab
    // switch, a closed reader or a rotation shows the shelf at once.
    var isShelfRevealOpen by rememberSaveable { mutableStateOf(true) }
    if (!state.isLoading && isShelfRevealOpen) {
        LaunchedEffect(Unit) {
            delay(SHELF_REVEAL_WINDOW_MILLIS)
            isShelfRevealOpen = false
        }
    }
    val gridState = rememberLazyGridState()
    val haptics = LocalHapticFeedback.current
    val isSearchActive = searchQuery.isNotBlank()
    val openBook: (String, Rect?) -> Unit = { bookId, coverBounds ->
        val openAt = onOpenBookAt
        val visibleCover = coverBounds?.takeIf { it.width > 0f && it.height > 0f }
        if (openAt != null && visibleCover != null) openAt(bookId, visibleCover) else onOpenBook(bookId)
    }
    // iOS plays the warning haptic as the delete confirmation appears.
    LaunchedEffect(pendingDeletion?.id) {
        if (pendingDeletion != null) haptics.performHapticFeedback(HapticFeedbackType.Reject)
    }

    var allVisible by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var lastSeenOpen by rememberSaveable { mutableStateOf<Long?>(null) }
    val homeState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var reveal by remember { mutableStateOf<String?>(null) }
    var known by remember { mutableStateOf<List<LibraryBook>?>(null) }
    val desk = remember(state.books, picked, state.isLoading) {
        HomeDesk(state.books.map { it.homeVolume }, picked, state.isLoading)
    }
    val current = state.books.firstOrNull { it.id == desk.current?.id }
    LaunchedEffect(state.books, state.isLoading) {
        if (state.isLoading) return@LaunchedEffect
        val old = known
        known = state.books
        val latestOpen = state.books.maxOfOrNull { it.lastOpenedAtEpochMillis ?: 0L } ?: 0L
        val openedElsewhere = lastSeenOpen?.let { latestOpen > it } == true
        lastSeenOpen = latestOpen
        if (old == null) {
            // A reading session can finish while Learning owns the visible tab.
            if (openedElsewhere || state.books.none { it.id == picked }) picked = null
            return@LaunchedEffect
        }
        val before = HomeDesk(old.map { it.homeVolume }, picked)
        val previous = before.current?.id
        val ids = state.books.mapTo(mutableSetOf()) { it.id }
        val oldIds = old.mapTo(mutableSetOf()) { it.id }
        val addition = state.books.firstOrNull { it.id !in oldIds }
        when {
            previous != null && previous !in ids -> picked = before.successor?.takeIf { it in ids }
            addition != null -> {
                picked = previous
                reveal = addition.id
            }
            openedElsewhere -> picked = null
        }
    }
    val unfiltered = remember(state.books, booksSortOrder, comicsSortOrder) {
        LibraryShelfKind.entries.associateWith { kind ->
            val books = state.books.filter { LibraryShelfKind.of(it.sourceFormat) == kind }
            when (if (kind == LibraryShelfKind.BOOKS) booksSortOrder else comicsSortOrder) {
                LibrarySortOrder.RECENT -> books.sortedByDescending { it.lastOpenedAtEpochMillis ?: it.importedAtEpochMillis }
                LibrarySortOrder.TITLE -> books.sortedWith(compareBy(LibraryNaturalOrder) { it.title })
                LibrarySortOrder.AUTHOR -> books.sortedWith(compareBy(LibraryNaturalOrder) { it.author.orEmpty() })
            }
        }
    }
    var backProgress by remember { mutableStateOf(0f) }
    fun leaveGrid() {
        backProgress = 0f
        searchQuery = ""
        isLibraryMenuExpanded = false
        allVisible = false
    }
    LocalJerreaderBackGesture.current?.Observe(enabled = allVisible && !isShowingImportOptions && !isBatchEditing,
        onProgress = { backProgress = it }, onStart = {}, onCommit = { leaveGrid() }, onCancel = { backProgress = 0f })
    val homeToolbar: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        LibraryToolbarCapsule {
            LibraryToolbarButton(JerreaderIcon.PLUS, { isShowingImportOptions = true }, !state.isImporting,
                Modifier.semantics { contentDescription = if (shelfKind == LibraryShelfKind.BOOKS) "导入电子书" else "导入漫画文件" }, glass = false)
            Box {
                LibraryToolbarButton(JerreaderIcon.MORE, { isLibraryMenuExpanded = true },
                    modifier = Modifier.semantics { contentDescription = "书架更多操作" }, glass = false)
                DropdownMenu(expanded = isLibraryMenuExpanded, onDismissRequest = { isLibraryMenuExpanded = false }) {
                    LibraryMenuHeading("排序方式")
                    LibrarySortOrder.entries.forEach { order ->
                        DropdownMenuItem(text = { Text(order.title) }, onClick = {
                            booksSortOrder = order
                            comicsSortOrder = order
                            isLibraryMenuExpanded = false
                        }, leadingIcon = { LibraryMenuCheck(order == sortOrder) })
                    }
                    HorizontalDivider()
                    LibraryShelfKind.entries.forEach { kind ->
                        DropdownMenuItem(text = { Text(kind.batchTitle) }, enabled = unfiltered[kind].orEmpty().isNotEmpty(),
                            onClick = { selectShelf(kind); isBatchEditing = true; isLibraryMenuExpanded = false })
                    }
                }
            }
        }
    }
    fun bookActions(book: LibraryBook, start: () -> Unit) = LibraryBookActions(
        open = start, edit = { coverOnOpen = false; editingBook = book },
        cover = { coverOnOpen = true; editingBook = book },
        delete = { pendingDeletion = book }, regenerate = onRegenerateComic?.takeIf { canRegenerateComic(book) }
            ?.let { regenerate -> { regenerate(book.id) } }
    )

    JerreaderGlassScope {
    Scaffold(
        modifier = modifier.fillMaxSize().graphicsLayer {
            translationX = size.width * .28f * backProgress
            alpha = 1f - .3f * backProgress
        }.then(if (allVisible) Modifier.jerreaderCanvasBackground() else Modifier),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        bottomBar = bottomBar,
        topBar = {
            if (allVisible) Column(Modifier.fillMaxWidth()) {
                StoreLintel(if (shelfKind == LibraryShelfKind.BOOKS) StoreTitle.ALL_NOVELS else StoreTitle.ALL_COMICS,
                    leading = {
                        LibraryToolbarButton(JerreaderIcon.CHEVRON_LEFT, ::leaveGrid,
                            modifier = Modifier.semantics { contentDescription = "返回书架" })
                    }) {
                    LibraryToolbarCapsule {
                    LibraryToolbarButton(
                        icon = JerreaderIcon.PLUS,
                        enabled = !state.isImporting,
                        onClick = { isShowingImportOptions = true },
                        modifier = Modifier.semantics {
                            contentDescription = if (shelfKind == LibraryShelfKind.BOOKS) "导入电子书" else "导入漫画文件"
                        },
                        glass = false
                    )
                    Box {
                        LibraryToolbarButton(
                            icon = JerreaderIcon.MORE_CIRCLE,
                            onClick = { isLibraryMenuExpanded = true },
                            modifier = Modifier.semantics { contentDescription = "书架更多操作" },
                            glass = false
                        )
                        // iOS's ⋯ menu: the section's folders and formats, then
                        // its sort order and 批量整理 (2.5.0).
                        DropdownMenu(expanded = isLibraryMenuExpanded, onDismissRequest = { isLibraryMenuExpanded = false }) {
                            if (categories.isNotEmpty()) {
                                LibraryMenuHeading("文件夹")
                                DropdownMenuItem(
                                    text = { Text(shelfKind.allFolderTitle) },
                                    onClick = { setCategory(shelfKind, null); isLibraryMenuExpanded = false },
                                    leadingIcon = { LibraryMenuCheck(selectedCategory == null) }
                                )
                                categories.forEach { category ->
                                    DropdownMenuItem(
                                        text = { Text(category) },
                                        onClick = { setCategory(shelfKind, category); isLibraryMenuExpanded = false },
                                        leadingIcon = { LibraryMenuCheck(selectedCategory == category) }
                                    )
                                }
                                HorizontalDivider()
                            }
                            if (formatOptions.isNotEmpty()) {
                                LibraryMenuHeading("格式")
                                DropdownMenuItem(
                                    text = { Text("全部格式") },
                                    onClick = { setFormat(shelfKind, null); isLibraryMenuExpanded = false },
                                    leadingIcon = { LibraryMenuCheck(selectedFormat == null) }
                                )
                                formatOptions.forEach { format ->
                                    DropdownMenuItem(
                                        text = { Text(LibraryShelfPolicy.formatLabel(format)) },
                                        onClick = { setFormat(shelfKind, format); isLibraryMenuExpanded = false },
                                        leadingIcon = { LibraryMenuCheck(selectedFormat == format) }
                                    )
                                }
                                HorizontalDivider()
                            }
                            LibraryMenuHeading("排序方式")
                            LibrarySortOrder.entries.forEach { order ->
                                DropdownMenuItem(text = { Text(order.title) }, onClick = {
                                    setSortOrder(shelfKind, order); isLibraryMenuExpanded = false
                                }, leadingIcon = { LibraryMenuCheck(order == sortOrder) })
                            }
                            // 批量整理 is an action, not a fourth sort order.
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text(shelfKind.batchTitle) }, enabled = sectionBooks.isNotEmpty(), onClick = {
                                isBatchEditing = true; isLibraryMenuExpanded = false
                            }, leadingIcon = {
                                JerreaderGlyph(JerreaderIcon.CHECKLIST, MaterialTheme.colorScheme.onSurface, Modifier.size(18.dp))
                            })
                        }
                    }
                    }
                }
                Column(Modifier.padding(horizontal = 20.dp)) {
                    LibrarySearchField(searchQuery) { query ->
                        val wasSearching = searchQuery.isNotBlank()
                        searchQuery = query
                        // The dashboard comes back above 全部小说 when a search is
                        // cleared; at the top of the grid, scroll so it shows
                        // instead of staying pinned above the viewport.
                        if (wasSearching && query.isBlank() &&
                            gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
                        ) {
                            gridState.requestScrollToItem(0)
                        }
                    }
                }
                Spacer(Modifier.padding(bottom = 8.dp))
            }
        }
    ) { contentPadding ->
        Box(modifier = Modifier.fillMaxSize().then(if (allVisible) Modifier.padding(contentPadding) else Modifier)) {
            when {
                !allVisible -> homeState.SaveableStateProvider("shelves") {
                    Box(Modifier.fillMaxSize().glassSource()) {
                        androidx.compose.runtime.CompositionLocalProvider(LocalGlassBackdrop provides null) {
                            HomeShelf(
                                unfiltered.getValue(LibraryShelfKind.BOOKS), unfiltered.getValue(LibraryShelfKind.COMICS),
                                current, state.isLoading, reveal, current?.let { deskInfo(it) } ?: DeskContent(),
                                current?.let { chapterEstimate?.invoke(it) },
                                choose = { book, _ -> picked = book.id },
                                neighbor = { step -> desk.neighbor(step)?.let { id -> state.books.firstOrNull { it.id == id } } },
                                open = { book, rect ->
                                    picked = book.id
                                    if (book.id == current?.id && rect != null && onOpenDeskAt != null) onOpenDeskAt(book.id, rect)
                                    else openBook(book.id, null)
                                },
                                actions = ::bookActions, showAll = { selectShelf(it); allVisible = true },
                                add = { it?.let(selectShelf); isShowingImportOptions = true },
                                restore = { onRestoreBackup?.invoke() }, load = spine, column = columnContent, crop = cropContent,
                                cover = { book -> if (coverContent != null) coverContent(book) else JerreaderBookPlaceholder(book) },
                                toolbar = homeToolbar
                            )
                        }
                    }
                }
                state.isLoading -> LibraryShelfSkeleton()
                else -> ShelfGlassSource { maxWidth, record ->
                    // iOS: at most 1120 wide and centred, never closer than 20 to the edges.
                    val sidePadding = ((maxWidth - SHELF_MAX_CONTENT_WIDTH) / 2).coerceAtLeast(JerreaderSpacing.lg)
                    // Three columns on a phone; on a wide window as many 132dp-or-wider ones as fit.
                    val columns = if (maxWidth >= 600.dp) GridCells.Adaptive(132.dp) else GridCells.Fixed(3)
                    val itemFade = JerreaderMotion.stateChange<Float>()
                    val itemPlacement = JerreaderMotion.stateChange<IntOffset>()
                    // One section at a time under the switch: its items carry
                    // the section in their keys, so switching fades the old
                    // ones out and the new ones in.
                    val section = shelfKind.storageValue
                    val sectionEnter = Modifier.librarySectionEnter(shelfKind, isSwitchingShelf)
                    // 2.9.0: the shelf reaches under the title area and the tab bar and
                    // pads itself by their heights, so at rest it sits where it did and
                    // scrolled it shows through their glass.
                    val barTop = contentPadding.calculateTopPadding()
                    val barBottom = contentPadding.calculateBottomPadding()
                    LazyVerticalGrid(
                        columns = columns,
                        modifier = Modifier.scrollUnderBars(barTop, barBottom).then(record).fillMaxSize(),
                        state = gridState,
                        contentPadding = PaddingValues(
                            start = sidePadding,
                            end = sidePadding,
                            top = JerreaderSpacing.xxs + barTop,
                            // 36 under the content; the last row of tiles brings 24 of it.
                            bottom = (if (displayedBooks.isEmpty()) 36.dp else 12.dp) + barBottom
                        ),
                        horizontalArrangement = Arrangement.spacedBy(JerreaderSpacing.md)
                    ) {
                        if (sectionBooks.isEmpty()) {
                            // A section with no books in a library that has
                            // some in the other one.
                            searchHint?.let { hint ->
                                item(key = "$section:hint", span = { GridItemSpan(maxLineSpan) }, contentType = "hint") {
                                    LibraryShelfSearchHintButton(
                                        text = hint,
                                        onClick = switchToOtherShelf,
                                        modifier = Modifier
                                            .animateItem(fadeInSpec = itemFade, placementSpec = itemPlacement, fadeOutSpec = itemFade)
                                            .then(sectionEnter)
                                            .padding(top = JerreaderSpacing.md)
                                    )
                                }
                            }
                            item(key = "$section:empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                                Box(
                                    Modifier
                                        .animateItem(fadeInSpec = itemFade, placementSpec = itemPlacement, fadeOutSpec = itemFade)
                                        .then(sectionEnter)
                                        .padding(top = JerreaderSpacing.xxl * 2)
                                        .fillMaxWidth(),
                                    contentAlignment = Alignment.TopCenter
                                ) {
                                    LibraryEmptyShelfContent(
                                        kind = shelfKind,
                                        isImporting = state.isImporting,
                                        revealsOnAppear = false,
                                        onImport = { isShowingImportOptions = true },
                                        onRestore = null
                                    )
                                }
                            }
                        } else {
                            item(key = "$section:header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                                val headerTop by animateDpAsState(
                                    targetValue = if (isSearchActive) JerreaderSpacing.sm else JerreaderSpacing.xl,
                                    animationSpec = JerreaderMotion.stateChange(),
                                    label = "shelfHeaderTop"
                                )
                                LibraryShelfSectionHeader(
                                    // A format filter only lives in the ⋯ menu, so the
                                    // count says which format it is counting.
                                    detail = selectedFormat?.let { format ->
                                        "${LibraryShelfPolicy.formatLabel(format)} · ${displayedBooks.size} 本"
                                    } ?: "${displayedBooks.size} 本",
                                    modifier = Modifier
                                        .animateItem(fadeInSpec = itemFade, placementSpec = itemPlacement, fadeOutSpec = itemFade)
                                        .then(sectionEnter)
                                        .libraryShelfReveal(order = 3, isEnabled = isShelfRevealOpen)
                                        .padding(top = headerTop)
                                ) {
                                    LibrarySortCapsule(selected = sortOrder, onSelect = { setSortOrder(shelfKind, it) })
                                }
                            }
                            if (categories.isNotEmpty()) {
                                item(key = "$section:folders", span = { GridItemSpan(maxLineSpan) }, contentType = "folders") {
                                    LibraryFolderChips(
                                        categories = categories,
                                        books = sectionBooks,
                                        selectedCategory = selectedCategory,
                                        onSelect = { setCategory(shelfKind, it) },
                                        modifier = Modifier
                                            .animateItem(fadeInSpec = itemFade, placementSpec = itemPlacement, fadeOutSpec = itemFade)
                                            .then(sectionEnter)
                                            .libraryShelfReveal(order = 3, isEnabled = isShelfRevealOpen)
                                            .padding(top = JerreaderSpacing.sm),
                                        allTitle = shelfKind.allFolderTitle
                                    )
                                }
                            }
                            searchHint?.let { hint ->
                                item(key = "$section:hint", span = { GridItemSpan(maxLineSpan) }, contentType = "hint") {
                                    LibraryShelfSearchHintButton(
                                        text = hint,
                                        onClick = switchToOtherShelf,
                                        modifier = Modifier
                                            .animateItem(fadeInSpec = itemFade, placementSpec = itemPlacement, fadeOutSpec = itemFade)
                                            .then(sectionEnter)
                                            .padding(top = JerreaderSpacing.sm)
                                    )
                                }
                            }
                            if (displayedBooks.isEmpty()) {
                                item(key = "$section:no-match", span = { GridItemSpan(maxLineSpan) }, contentType = "no-match") {
                                    LibraryNoMatchView(
                                        modifier = Modifier
                                            .animateItem(fadeInSpec = itemFade, placementSpec = itemPlacement, fadeOutSpec = itemFade)
                                            .then(sectionEnter)
                                            .padding(top = JerreaderSpacing.sm),
                                        title = shelfKind.noMatchTitle
                                    )
                                }
                            } else {
                                item(key = "$section:grid-top", span = { GridItemSpan(maxLineSpan) }, contentType = "grid-top") {
                                    Spacer(
                                        Modifier
                                            .animateItem(fadeInSpec = null, placementSpec = itemPlacement, fadeOutSpec = null)
                                            .height(JerreaderSpacing.md)
                                    )
                                }
                                itemsIndexed(
                                    displayedBooks,
                                    key = { _, book -> book.id },
                                    contentType = { _, _ -> "book" }
                                ) { index, book ->
                                    LibraryBookTile(
                                        book = book,
                                        onOpen = { coverBounds -> openBook(book.id, coverBounds) },
                                        onEdit = { coverOnOpen = false; editingBook = book },
                                        onChangeCover = { coverOnOpen = true; editingBook = book },
                                        onDelete = { pendingDeletion = book },
                                        modifier = Modifier
                                            .animateItem(fadeInSpec = itemFade, placementSpec = itemPlacement, fadeOutSpec = itemFade)
                                            .then(sectionEnter)
                                            // iOS: 24 between rows, outside the tile's own reveal.
                                            .padding(bottom = JerreaderSpacing.xl)
                                            .libraryShelfReveal(order = index + 4, isEnabled = isShelfRevealOpen),
                                        coverContent = coverContent,
                                        formatLabel = formatLabel?.invoke(book),
                                        onRegenerateComic = onRegenerateComic
                                            ?.takeIf { canRegenerateComic(book) }
                                            ?.let { regenerate -> { regenerate(book.id) } }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // iOS `importingOverlay`. Until 2.0.1 the plus button merely
            // greyed out, so importing a large book looked like nothing was
            // happening. Purely a notice: it takes no touches.
            if (state.isImporting) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.16f))
                        .semantics(mergeDescendants = true) {},
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        // iOS: 280 for the content, the card's 24 around it.
                        modifier = Modifier
                            .padding(32.dp)
                            .widthIn(max = 328.dp)
                            .fillMaxWidth()
                            .storeOpaqueBacking()
                            .jerreaderPaperCard(raised = true)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        ReaderChromeLoadingGlyph(JerreaderIcon.BOOKS, 62.dp)
                        Text("正在导入书籍…", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "正在校验格式，并把阅读副本与封面保存到本机",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            state.message?.let { message ->
                LaunchedEffect(message) {
                    delay(MESSAGE_DISPLAY_MILLIS)
                    onDismissMessage()
                }
            }
            // The shelf's messages as iOS shows its notices (2.5.0): a paper
            // capsule at the bottom that rises in and fades. It sits above the
            // dock and the keyboard; on 全部 the box already ends at the dock.
            val barBottom = contentPadding.calculateBottomPadding()
            val imeBottom = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
            val toastBottom = maxOf(barBottom, imeBottom) - (if (allVisible) barBottom else 0.dp) + JerreaderSpacing.md
            AnimatedContent(
                targetState = state.message,
                modifier = Modifier.align(Alignment.BottomCenter),
                transitionSpec = {
                    (fadeIn(JerreaderMotion.stateChange()) + slideInVertically(JerreaderMotion.stateChange()) { it }) togetherWith
                        (fadeOut(JerreaderMotion.stateChange()) + slideOutVertically(JerreaderMotion.stateChange()) { it })
                },
                contentAlignment = Alignment.BottomCenter,
                label = "shelfMessage"
            ) { shown ->
                if (shown != null) {
                    ReaderCardToast(
                        text = shown,
                        // The capsule keeps its own 24 from the sides, as iOS's.
                        modifier = Modifier
                            .padding(bottom = toastBottom)
                            .testTag("library-toast")
                    )
                }
            }
        }
    }
    }

        pendingDeletion?.let { book ->
            JerreaderAlertDialog(
                onDismissRequest = { pendingDeletion = null },
                title = { Text("删除《${book.title}》？") },
                text = { Text("将同时删除书架记录、本地阅读副本和封面。此操作不会影响“文件”App 中的原文件。") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingDeletion = null
                            onDeleteBook(book.id)
                        }
                    ) { Text("删除本地副本", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeletion = null }) { Text("取消") }
                }
            )
        }

    editingBook?.let { book ->
        BookEditDialog(
            book = book,
            existingFolders = categories,
            chooseCover = coverOnOpen,
            coverContent = coverContent,
            onPickCover = onPickCover,
            coverDraftContent = coverDraftContent,
            onSaveCover = { uri -> onSaveCover(book.id, uri) },
            onDismiss = { editingBook = null },
            onSave = { title, author, language, category, series, tags, newSourceFormat ->
                onUpdateBook(book.id, title, author, language, category, series, tags) {
                    if (editingBook?.id == book.id) editingBook = null
                }
                if (newSourceFormat != null && !newSourceFormat.equals(book.sourceFormat, ignoreCase = true)) {
                    onUpdateSourceFormat(book.id, newSourceFormat, language)
                }
            }
        )
    }
    if (isShowingImportOptions) {
        BookImportOptionsSheet(
            shelf = shelfKind,
            onSelectShelf = selectShelf,
            isImporting = state.isImporting,
            onDismiss = { isShowingImportOptions = false },
            importProblem = state.importProblem,
            onClearImportProblem = onClearImportProblem,
            onChooseFile = { mimeTypes, request ->
                // 2.10.0 R2: a file pick keeps this page open under the system picker. A pick that goes
                // through, or a cancelled picker, closes it (the host says so: importPageClosings); a
                // wrong file is answered here (importProblem) and the page stays for another try.
                // Pictures (截图) have no such check and close it as before.
                if (request.choice == LibraryImportChoice.SCREENSHOTS) isShowingImportOptions = false
                onImport(mimeTypes, request)
            },
            onChoosePhotos = onImportPhotos?.let { choose ->
                { request: LibraryImportRequest ->
                    isShowingImportOptions = false
                    choose(request)
                }
            },
            // The import page stays under the folder list, which 取消 returns to.
            onChooseFolder = onImportFromFolder,
            folderRequest = importFolderRequest,
            initialDirectoryMode = initialImportDirectoryMode,
            onChooseScreenshotFolder = onImportScreenshotFolder?.let { choose ->
                {
                    isShowingImportOptions = false
                    choose()
                }
            },
            photoScan = photoScan?.let { actions ->
                PhotoScanImportActions(
                    canTakePhoto = actions.canTakePhoto,
                    onTakePhoto = { isShowingImportOptions = false; actions.onTakePhoto() },
                    onChooseFromAlbum = { isShowingImportOptions = false; actions.onChooseFromAlbum() }
                )
            }
        )
    }
    if (isBatchEditing) {
        BatchBookEditDialog(
            kind = shelfKind,
            books = sectionBooks,
            onDismiss = { isBatchEditing = false },
            onApply = { selectedIds, category, series, language, tags ->
                onBatchUpdateBooks(selectedIds, category, series, language, tags) { isBatchEditing = false }
            }
        )
    }
}

@Composable
private fun LibrarySearchField(value: String, onValueChange: (String) -> Unit) {
    // iOS uses a filled, rounded search field rather than an outlined one.
    Surface(
        modifier = Modifier.fillMaxWidth(),
        // 2.10.0 (A2): iOS 26's search field is 44 high with a capsule outline.
        shape = RoundedCornerShape(22.dp),
        color = jerreaderPalette.paper
    ) {
        Row(
            modifier = Modifier.heightIn(min = 44.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            JerreaderGlyph(
                icon = JerreaderIcon.SEARCH,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f).padding(vertical = 7.dp),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { inner ->
                    if (value.isEmpty()) {
                        Text(
                            "搜索书名、作者、系列、文件夹或标签",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    inner()
                }
            )
            if (value.isNotEmpty()) Box(
                Modifier.size(28.dp).clickable { onValueChange("") }.semantics { contentDescription = "清除搜索" },
                contentAlignment = Alignment.Center
            ) { JerreaderGlyph(JerreaderIcon.CLOSE, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(16.dp)) }
        }
    }
}

/** The tick of a menu row, on the leading side as iOS 26 draws it; an unticked row keeps the same inset. */
@Composable
internal fun LibraryMenuCheck(chosen: Boolean) {
    if (chosen) JerreaderGlyph(JerreaderIcon.CHECK, MaterialTheme.colorScheme.onSurface, Modifier.size(18.dp))
    else Spacer(Modifier.size(18.dp))
}

/**
 * A group's small title in the shelf's ⋯ menu (文件夹, 格式, 排序方式): a
 * heading, not a greyed-out item.
 */
@Composable
private fun LibraryMenuHeading(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = jerreaderPalette.secondaryText,
        modifier = Modifier
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp)
            .semantics { heading() }
    )
}

private const val MESSAGE_DISPLAY_MILLIS = 3_000L

/** iOS staggers the shelf in only during its first second on screen. */
private const val SHELF_REVEAL_WINDOW_MILLIS = 1_000L
private const val MINUTE_MILLIS = 60_000L

/** iOS frames the shelf at most 1120 points wide. */
private val SHELF_MAX_CONTENT_WIDTH = 1_120.dp

private fun currentEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()

internal enum class LibrarySortOrder(val title: String) {
    RECENT("最近"),
    TITLE("书名"),
    AUTHOR("作者")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookEditDialog(
    book: LibraryBook,
    /** The section's folders, offered under the folder field. */
    existingFolders: List<String>,
    /** Opened from 更换封面: the picker comes up with the page. */
    chooseCover: Boolean,
    coverContent: (@Composable (LibraryBook) -> Unit)?,
    onPickCover: (((String) -> Unit) -> Unit)?,
    coverDraftContent: (@Composable (String) -> Unit)?,
    onSaveCover: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String?, String?, String, String, List<String>, String?) -> Unit
) {
    val isPdfFile = book.publicationFileName.endsWith(".pdf", ignoreCase = true)
    var pendingCover by rememberSaveable(book.id) { mutableStateOf<String?>(null) }
    var title by remember(book.id) { mutableStateOf(book.title) }
    var author by remember(book.id) { mutableStateOf(book.author.orEmpty()) }
    var language by remember(book.id) { mutableStateOf(book.language.orEmpty()) }
    var category by remember(book.id) { mutableStateOf(book.category) }
    var series by remember(book.id) { mutableStateOf(book.series) }
    var tags by remember(book.id) { mutableStateOf(book.tags.joinToString("，")) }
    var readsAsComic by remember(book.id) { mutableStateOf(book.sourceFormat.equals("comic", ignoreCase = true)) }
    LaunchedEffect(book.id) {
        if (chooseCover) onPickCover?.invoke { uri -> pendingCover = uri }
    }
    JerreaderSheetDialog(
        title = "管理书籍",
        onDismiss = onDismiss,
        allowMedium = false,
        actionLabel = "保存",
        actionEnabled = title.isNotBlank(),
        leadingLabel = "取消",
        onAction = {
            pendingCover?.let(onSaveCover)
            val targetFormat = if (isPdfFile) (if (readsAsComic) "comic" else "pdf") else null
            onSave(title.trim(), author.ifBlank { null }, language.ifBlank { null }, category, series,
                // The same separators as iOS: both commas, 、 and a new line.
                com.jerreader.shared.library.splitLibraryTags(tags),
                targetFormat)
        }
    ) {
        run {
            // Spaced like the iOS `Form` this sheet holds.
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 14.6.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(PlainFormGroupSpacing)) {
              CompositionLocalProvider(LocalGroupedFormSpacing provides PlainFormSpacing) {
                SettingsGroup("书籍") {
                    SettingsInsetRow(showDivider = false) {
                        Row(Modifier.padding(vertical = 1.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Box(Modifier.width(82.dp).height(123.dp)
                                .jerreaderBookCover(RoundedCornerShape(JerreaderRadius.cover), elevated = false)) {
                                val candidate = pendingCover
                                if (candidate != null && coverDraftContent != null) coverDraftContent(candidate)
                                else if (coverContent != null) coverContent(book) else JerreaderBookPlaceholder(book)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Surface(shape = RoundedCornerShape(8.dp), color = LocalJerreaderColors.current.accentFill,
                                    modifier = Modifier.clickable(enabled = onPickCover != null) {
                                        onPickCover?.invoke { uri -> pendingCover = uri }
                                    }) {
                                    // A bordered iOS button around a `Label`: 135 by 34.3 points.
                                    Row(Modifier.heightIn(min = 34.dp).padding(start = 17.dp, end = 12.6.dp, top = 6.9.dp, bottom = 6.9.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.3.dp)) {
                                        JerreaderGlyph(JerreaderIcon.PHOTO, MaterialTheme.colorScheme.primary, Modifier.size(18.dp))
                                        Text("更换封面", style = MaterialTheme.typography.bodyLarge.copy(
                                            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
                                        ), color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                if (pendingCover != null) TextButton(onClick = { pendingCover = null }) {
                                    Text("撤销新封面", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    // iOS starts this separator under the button's title.
                    JerreaderRowSeparator(start = 174.dp)
                    // iOS: `TextField(axis: .vertical).lineLimit(1...4)`.
                    SettingsTextFieldRow("书名", title, { title = it }, maxLines = 4)
                    SettingsTextFieldRow("作者", author, { author = it })
                    val languageOptions = listOf("" to "未指定", "ja" to "日语", "en" to "英语", "zh-Hans" to "简体中文")
                    SettingsMenuRow("语言", if (languageOptions.none { it.first == language }) languageOptions + (language to language) else languageOptions,
                        language, { language = it })
                    SettingsTextFieldRow("系列（可选）", series, { series = it })
                    val shownFormat = if (isPdfFile) (if (readsAsComic) "comic" else "pdf") else book.sourceFormat
                    SettingsValueRow("格式", libraryFormatLabel(shownFormat), compact = false)
                    if (isPdfFile) {
                        SettingsToggleRow("按漫画阅读", readsAsComic, { readsAsComic = it })
                    }
                    SettingsValueRow("阅读进度", LibraryShelfFormat.progressText(book.lastReadProgress), compact = false)
                    SettingsValueRow("累计阅读", LibraryShelfFormat.durationText(book.totalReadingSeconds), compact = false)
                }
                SettingsGroup("整理") {
                    SettingsTextFieldRow("文件夹，例如：日本文学", category, { category = it })
                    if (existingFolders.isNotEmpty()) SettingsInsetRow {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            existingFolders.forEach { folder ->
                                // iOS `.buttonStyle(.bordered).controlSize(.small)`: a tinted capsule, no outline.
                                Surface(
                                    shape = RoundedCornerShape(50), color = LocalJerreaderColors.current.accentFill,
                                    modifier = Modifier.clickable { category = folder }
                                ) {
                                    Box(Modifier.heightIn(min = 28.dp).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                                        Text(folder, style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.primary, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                    SettingsTextFieldRow("标签，用逗号分隔", tags, { tags = it }, minLines = 2, maxLines = 4)
                    SettingsFootnote("文件夹会显示在书架顶部；系列与标签都参与搜索。", showDivider = false)
                }
              }
            }
        }
    }
}

@Composable
private fun BatchBookEditDialog(
    /** The section on show (2.5.0): only its books are listed and changed. */
    kind: LibraryShelfKind,
    books: List<LibraryBook>,
    onDismiss: () -> Unit,
    onApply: (Set<String>, String?, String?, String?, List<String>) -> Unit
) {
    var selected by remember { mutableStateOf(emptySet<String>()) }
    // iOS `LibraryBatchEditView`: each change has its own switch; a switched-on field left blank clears it.
    var changesFolder by remember { mutableStateOf(false) }
    var changesSeries by remember { mutableStateOf(false) }
    var changesLanguage by remember { mutableStateOf(false) }
    var addsTags by remember { mutableStateOf(false) }
    var category by remember { mutableStateOf("") }
    var language by remember { mutableStateOf("ja") }
    var series by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    val existingFolders = remember(books) { books.map(LibraryBook::category).filter(String::isNotBlank).distinct().sorted() }
    // 2.10.0 (R2 A5): a large sheet with 取消 and 应用 in its header, as iOS's
    // 批量整理 sheet, in place of a small alert holding a list and four fields.
    JerreaderDialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        DialogDimAmount(IOS_DIALOG_DIM)
        JerreaderSheet(
            title = "批量整理",
            onDismiss = onDismiss,
            allowMedium = false,
            actionLabel = "应用",
            actionEnabled = selected.isNotEmpty() && (changesFolder || changesSeries || changesLanguage || addsTags),
            leadingLabel = "取消",
            followsBackGesture = true,
            onAction = {
                onApply(
                    selected,
                    category.takeIf { changesFolder },
                    series.takeIf { changesSeries },
                    language.takeIf { changesLanguage },
                    if (addsTags) com.jerreader.shared.library.splitLibraryTags(tags) else emptyList()
                )
            }
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().imePadding(),
                // iOS `Form` on iOS 26: cards 20 from each edge (A2 measurement, was 16).
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                // 2.10.0 (A2): iOS's 选择书籍 section: a plain card whose first row reads
                // 已选择 N 本 with 全选／取消全选 at the far end, then one row per book with a
                // round check, the title over its author, and the folder at the far end.
                item {
                    BatchSectionTitle(kind.batchSelectionTitle, Modifier.padding(top = 4.dp))
                }
                item {
                    val allSelected = books.isNotEmpty() && selected.size == books.size
                    Column(
                        Modifier.fillMaxWidth().background(
                            batchSelectionCardColor(),
                            RoundedCornerShape(topStart = FormCardRadius, topEnd = FormCardRadius, bottomStart = if (books.isEmpty()) FormCardRadius else 0.dp, bottomEnd = if (books.isEmpty()) FormCardRadius else 0.dp)
                        )
                    ) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 20.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("已选择 ${selected.size} 本", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            Text(
                                if (allSelected) "取消全选" else "全选",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clickable(enabled = books.isNotEmpty()) {
                                        selected = if (allSelected) emptySet() else books.map(LibraryBook::id).toSet()
                                    }
                                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp)
                                    .semantics { contentDescription = if (allSelected) "取消全选" else "全选" }
                            )
                        }
                        if (books.isNotEmpty()) JerreaderRowSeparator(start = 20.dp)
                    }
                }
                lazyItems(books, key = LibraryBook::id) { book ->
                    val isChosen = book.id in selected
                    val isLast = book.id == books.last().id
                    Column(
                        Modifier.fillMaxWidth().background(
                            batchSelectionCardColor(),
                            if (isLast) RoundedCornerShape(bottomStart = FormCardRadius, bottomEnd = FormCardRadius) else RoundedCornerShape(0.dp)
                        )
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selected = if (isChosen) selected - book.id else selected + book.id
                                }
                                // iOS 26: a two-line book row is 67 from separator to separator (A2), a row of one line 52.
                                .heightIn(min = FormRowMinHeight)
                                .padding(horizontal = 20.dp, vertical = 14.dp)
                                .semantics { stateDescription = if (isChosen) "已选择" else "未选择" },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // checkmark.circle.fill in the accent / circle in grey.
                            if (isChosen) {
                                JerreaderGlyph(JerreaderIcon.CHECK_CIRCLE_FILLED, MaterialTheme.colorScheme.primary, Modifier.size(22.dp))
                            } else {
                                Box(
                                    Modifier.size(22.dp).border(
                                        1.5.dp,
                                        LocalJerreaderColors.current.secondaryText,
                                        androidx.compose.foundation.shape.CircleShape
                                    )
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(book.title, style = MaterialTheme.typography.bodyLarge)
                                val author = book.author.orEmpty()
                                if (author.isNotBlank()) {
                                    Text(
                                        author,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (book.category.isNotEmpty()) {
                                Text(
                                    book.category,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 110.dp)
                                )
                            }
                        }
                        if (!isLast) JerreaderRowSeparator(start = 54.dp)
                    }
                }
                item {
                    // iOS: 38 from the card above to this title (was 27), the title 20 above its card (was 14).
                    Column(Modifier.padding(top = 27.dp)) {
                        BatchSectionTitle("批量修改")
                        SettingsGroup(title = "", compact = false) {
                            SettingsToggleRow("修改文件夹", changesFolder, { changesFolder = it })
                            if (changesFolder) {
                                BatchField(category, { category = it }, "新文件夹；留空可移出文件夹")
                                if (existingFolders.isNotEmpty()) SettingsMenuRow(
                                    title = "使用已有文件夹",
                                    options = listOf("" to "无") + existingFolders.map { it to it },
                                    selected = category,
                                    onSelect = { category = it }
                                )
                            }
                            SettingsToggleRow("修改系列", changesSeries, { changesSeries = it })
                            if (changesSeries) BatchField(series, { series = it }, "系列；留空可清除")
                            SettingsToggleRow("修改语言", changesLanguage, { changesLanguage = it })
                            if (changesLanguage) SettingsMenuRow(
                                title = "语言",
                                options = listOf("ja" to "日语", "en" to "英语", "zh-Hans" to "简体中文", "" to "未指定"),
                                selected = language,
                                onSelect = { language = it }
                            )
                            SettingsToggleRow("追加标签", addsTags, { addsTags = it }, showDivider = addsTags)
                            if (addsTags) BatchField(tags, { tags = it }, "标签，用逗号分隔", showDivider = false)
                        }
                    }
                }
            }
        }
    }
}

/** A group title of the batch sheet: 20 above its card on iOS 26 (SettingsGroup's own title sits 14 above). */
@Composable
private fun BatchSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 20.dp, bottom = 11.5.dp).semantics { heading() }
    )
}

/** The card colour `SettingsGroup` gives a plain (not compact) group, for the batch sheet's lazy rows. */
@Composable
private fun batchSelectionCardColor(): Color =
    jerreaderPalette.paper

/** A text field in a batch-edit row, plain as iOS's `TextField` in a `Form`. */
@Composable
private fun BatchField(value: String, onValueChange: (String) -> Unit, placeholder: String, showDivider: Boolean = true) {
    androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 20.dp, vertical = 12.dp),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                    inner()
                }
            }
        )
        if (showDivider) JerreaderRowSeparator(start = 20.dp)
    }
}
