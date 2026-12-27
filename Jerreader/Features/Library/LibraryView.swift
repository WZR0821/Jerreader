import PhotosUI
import SwiftData
import SwiftUI
import UniformTypeIdentifiers
import UIKit
import ImageIO

struct LibraryView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @Environment(\.modelContext) private var modelContext
    @Query(sort: \BookRecord.importedAt, order: .reverse) private var books: [BookRecord]
    @Environment(\.phoneDockInset) private var phoneDockInset
    @State private var allVisible = false
    @State private var pickedBook: UUID?
    @State private var lastImport: UUID?
    @State private var coverOnOpen: UUID?
    @Environment(\.dockSession) private var dockSession
    @State private var deskRevision: UInt64 = 0
    @State private var shelfLoading = true
    @Namespace private var coverTransition

    @Binding private var incomingBookURL: URL?
    /// The book the 继续阅读 bar over the tab bar (iOS 26) asked to open
    /// (2.9.0). The shelf opens it and clears this.
    @Binding private var openBookRequest: UUID?
    @ObservedObject private var translationSettings: TranslationSettingsStore

    /// 小说 or 漫画 (2.5.0), remembered between launches.
    @AppStorage(LibraryShelfKind.storageKey)
    private var shelfKindRawValue = LibraryShelfKind.books.rawValue

    @State private var isShowingImportOptions = false
    // Wait for both sheets to close before presenting an error or the reader.
    @State private var pendingBookPick: (Result<[URL], Error>, LibraryImportChoice, LibraryShelfKind)?
    @State private var isShowingBackupRestore = false
    @State private var isImporting = false
    @State private var incomingImportURLInProgress: URL?
    @State private var readerSession: LibraryReaderSession?
    @State private var selectedManagedBook: BookRecord?
    @State private var isShowingBatchManagement = false
    @State private var pendingDeletion: BookRecord?
    @State private var deletionPlace: BookDeletionPlace = .grid
    /// Each section keeps its own sort order, folder and format (2.5.0).
    @State private var sortOrders: [LibraryShelfKind: LibrarySortOrder] = [:]
    @State private var selectedCategories: [LibraryShelfKind: String] = [:]
    @State private var selectedFormats: [LibraryShelfKind: String] = [:]
    @State private var searchText = ""
    @State private var alert: LibraryAlert?
    /// 已移到漫画 and the shelf's other short notices (2.5.0).
    @State private var shelfToast: LibraryShelfToast?
    /// What an import has to say once the reader it opened closes (2.5.0).
    @State private var noticeAfterReader: String?
    /// 用原版打开 and 从原 EPUB 重新生成 questions (2.2.2).
    @State private var libraryPrompt: LibraryPrompt?
    /// The comic whose original EPUB the picker is choosing (2.2.2).
    @State private var comicRegenerationBook: BookRecord?
    /// True only for the shelf's first second on screen: the one time the
    /// dashboard and the grid rise in one after another.
    @State private var isShelfRevealOpen = true
    /// 截图成册 (2.6.0): pictures picked in the import sheet, shown once that
    /// sheet has gone; the flow itself; and what it did, told once it closes.
    @State private var pendingScreenshotImport: ScreenshotImportRequest?
    @State private var screenshotImport: ScreenshotImportRequest?
    @State private var screenshotOutcome: ScreenshotImportOutcome?
    /// 拍照扫描 (2.10.0 R5): the 校对照片 page opens (full screen) once the import sheet has gone.
    @State private var pendingPhotoScan: PhotoScanRequest?
    @State private var photoScan: PhotoScanRequest?
#if DEBUG
    @State private var didStartSelectionUITestImport = false
    @State private var didStartPhotoScanHook = false
#endif

    private let importer = EPUBImportService.shared

    init(
        incomingBookURL: Binding<URL?> = .constant(nil),
        openBookRequest: Binding<UUID?> = .constant(nil),
        translationSettings: TranslationSettingsStore
    ) {
        _incomingBookURL = incomingBookURL
        _openBookRequest = openBookRequest
        _translationSettings = ObservedObject(wrappedValue: translationSettings)
#if DEBUG
        LibraryShelfUITestDefaults.resetIfTesting()
#endif
    }

    /// Three columns on iPhone, as many 132–180 pt columns as fit on a wide
    /// screen, and one column of row-style tiles at accessibility text sizes.
    private var columns: [GridItem] {
        if dynamicTypeSize.isAccessibilitySize {
            return [GridItem(.flexible(), alignment: .top)]
        }
        if horizontalSizeClass == .regular {
            return [
                GridItem(
                    .adaptive(minimum: 132, maximum: 180),
                    spacing: JerreaderSpacing.md,
                    alignment: .top
                )
            ]
        }
        return Array(
            repeating: GridItem(.flexible(), spacing: JerreaderSpacing.md, alignment: .top),
            count: 3
        )
    }

    private var tileStyle: LibraryBookTile.Style {
        dynamicTypeSize.isAccessibilitySize ? .row : .grid
    }

    private var trimmedSearchText: String {
        searchText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var isSearchActive: Bool {
        !trimmedSearchText.isEmpty
    }

    private var gridItemTransition: AnyTransition {
        reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.96, anchor: .top))
    }

    private var importingOverlayTransition: AnyTransition {
        reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.985))
    }

    // MARK: Sections (2.5.0)

    private func askToDelete(_ book: BookRecord, at place: BookDeletionPlace) {
        deletionPlace = place
        pendingDeletion = book
    }

    private func deletionDialog(_ book: BookRecord, at place: BookDeletionPlace) -> BookDeletionDialog {
        let id = book.id
        return BookDeletionDialog(
            title: "删除《\(book.title)》？",
            isPresented: Binding(
                get: { pendingDeletion?.id == id && deletionPlace == place },
                set: { if !$0 && pendingDeletion?.id == id && deletionPlace == place { pendingDeletion = nil } }
            ),
            delete: {
                guard let book = pendingDeletion else { return }
                pendingDeletion = nil
                Task { await delete(book) }
            },
            cancel: { pendingDeletion = nil }
        )
    }

    private var shelfKind: LibraryShelfKind {
        LibraryShelfKind(storageValue: shelfKindRawValue)
    }

    private var shelfKindBinding: Binding<LibraryShelfKind> {
        Binding(
            get: { LibraryShelfKind(storageValue: shelfKindRawValue) },
            set: { shelfKindRawValue = $0.rawValue }
        )
    }

    private var sortOrder: LibrarySortOrder {
        sortOrders[shelfKind] ?? .recent
    }

    private var sortOrderBinding: Binding<LibrarySortOrder> {
        let kind = shelfKind
        return Binding(
            get: { sortOrders[kind] ?? .recent },
            set: { sortOrders[kind] = $0 }
        )
    }

    private var selectedCategory: String? {
        selectedCategories[shelfKind]
    }

    private var selectedCategoryBinding: Binding<String?> {
        let kind = shelfKind
        return Binding(
            get: { selectedCategories[kind] },
            set: { selectedCategories[kind] = $0 }
        )
    }

    private var selectedFormat: String? {
        selectedFormats[shelfKind]
    }

    private var selectedFormatBinding: Binding<String?> {
        let kind = shelfKind
        return Binding(
            get: { selectedFormats[kind] },
            set: { selectedFormats[kind] = $0 }
        )
    }

    private func booksInSection(_ kind: LibraryShelfKind) -> [BookRecord] {
        books.filter { LibraryShelfKind(sourceFormat: $0.sourceFormat) == kind }
    }

    /// The books of the section on show.
    private var shelfBooks: [BookRecord] {
        booksInSection(shelfKind)
    }

    private func formatKey(of book: BookRecord) -> String {
        LibraryShelfPolicy.formatKey(
            sourceFormat: book.sourceFormat,
            libraryFileName: book.localFileName
        )
    }

    private func matchesSearch(_ book: BookRecord, _ query: String) -> Bool {
        book.matchesShelfSearch(query)
    }

    private func displayedBooks(from sectionBooks: [BookRecord]) -> [BookRecord] {
        let query = trimmedSearchText
        let category = selectedCategory
        let format = selectedFormat
        let filtered = sectionBooks.filter { book in
            (category == nil || book.category == category)
                && (format == nil || formatKey(of: book) == format)
                && matchesSearch(book, query)
        }
        return sorted(filtered, by: sortOrder)
    }

    private func sorted(_ filtered: [BookRecord], by order: LibrarySortOrder) -> [BookRecord] {
        switch order {
        case .recent:
            return filtered.sorted {
                ($0.lastOpenedAt ?? $0.importedAt) > ($1.lastOpenedAt ?? $1.importedAt)
            }
        case .title:
            return filtered.sorted {
                $0.title.localizedStandardCompare($1.title) == .orderedAscending
            }
        case .author:
            return filtered.sorted {
                $0.author.localizedStandardCompare($1.author) == .orderedAscending
            }
        }
    }

    /// The folders of the section on show.
    private var categories: [String] {
        Array(Set(shelfBooks.map(\.category).filter { !$0.isEmpty }))
            .sorted { $0.localizedStandardCompare($1) == .orderedAscending }
    }

    /// The ⋯ menu's 格式 group: the formats of the section on show.
    private var formatOptions: [String] {
        LibraryShelfPolicy.formatOptions(shelfBooks.map(formatKey(of:)))
    }

    /// The 继续阅读 bar over the tab bar asked for this book (2.9.0). Kept
    /// out of `body`: one more multi-statement closure there was past what
    /// the type checker finishes in time.
    private func handleOpenBookRequest(_ id: UUID?) {
        guard let id else { return }
        openBookRequest = nil
        guard readerSession == nil, let book = books.first(where: { $0.id == id }) else { return }
        showSection(of: book)
        open(book)
    }

    /// 漫画里有 N 个结果, when this section has nothing for the search. Both
    /// counts go by the search words alone, never by a section's folder or
    /// format filter (as on Android), so the two sections are counted alike.
    private func searchHint() -> String? {
        let query = trimmedSearchText
        guard !query.isEmpty else { return nil }
        let currentCount = shelfBooks.filter { matchesSearch($0, query) }.count
        let otherCount = booksInSection(shelfKind.other).filter { matchesSearch($0, query) }.count
        return LibraryShelfPolicy.searchHint(
            on: shelfKind,
            currentCount: currentCount,
            otherCount: otherCount
        )
    }

    /// The shelf with its sheets and alerts. `body` adds the lifecycle hooks;
    /// as one chain the type checker could not finish it in time (2.9.0).
    private var desk: HomeDesk {
        HomeDesk(books.map(\.homeVolume), selected: pickedBook?.uuidString, loading: shelfLoading)
    }

    private var newestReading: Date? {
        books.compactMap(\.lastOpenedAt).max()
    }

    private var currentBook: BookRecord? {
        let currentID = desk.current?.id
        return books.first { $0.id.uuidString == currentID }
    }

    private func shelfOrder(_ kind: LibraryShelfKind) -> [BookRecord] {
        sorted(booksInSection(kind), by: sortOrders[kind] ?? .recent)
    }

    private func selectDesk(_ id: UUID) {
        withAnimation(.easeOut(duration: 0.18)) { pickedBook = id }
    }

    private func openDesk(_ book: BookRecord) {
        open(book, from: .init(bookID: book.id, place: .continueReading))
    }

    private func addToShelf(_ kind: LibraryShelfKind?) {
        if let kind { shelfKindBinding.wrappedValue = kind }
        isShowingImportOptions = true
    }

    private var home: some View {
        HomeShelfView(novels: shelfOrder(.books), comics: shelfOrder(.comics), book: currentBook,
                      loading: shelfLoading, reveal: lastImport, namespace: coverTransition,
                      choose: { book, _ in selectDesk(book.id) }, open: openDesk,
                      menu: HomeBookActions(open: { open($0) }, edit: { selectedManagedBook = $0 },
                          cover: { coverOnOpen = $0.id; selectedManagedBook = $0 },
                          regenerate: { requestRegeneration($0) }, delete: { askToDelete($0, at: $1) },
                          deletion: { deletionDialog($0, at: $1) }),
                      revision: deskRevision,
                      showAll: { kind in shelfKindBinding.wrappedValue = kind; allVisible = true },
                      add: addToShelf, restore: { isShowingBackupRestore = true },
                      neighbor: { step in
                          guard let value = desk.neighbor(step) else { return nil }
                          return books.first { $0.id.uuidString == value }
                      }) {
            Button { addToShelf(nil) } label: {
                JerreaderSymbol(name: "plus", size: 21).frame(width: 44, height: 44)
            }.disabled(isImporting)
                .accessibilityLabel(shelfKind == .books ? "导入电子书" : "导入漫画文件")
                .accessibilityHint(JerreaderFormatCopy.importHint(for: shelfKind))
            Menu {
                Picker("排序方式", selection: Binding(get: { sortOrder }, set: { value in
                    for kind in LibraryShelfKind.allCases { sortOrders[kind] = value }
                })) {
                    ForEach(LibrarySortOrder.allCases) { order in Text(order.title).tag(order) }
                }
                ForEach(LibraryShelfKind.allCases) { kind in
                    Button(kind.batchTitle) {
                        shelfKindBinding.wrappedValue = kind
                        isShowingBatchManagement = true
                    }.disabled(booksInSection(kind).isEmpty)
                }
            } label: {
                JerreaderSymbol(name: "ellipsis", size: 21).frame(width: 44, height: 44)
            }.accessibilityLabel("书架更多操作")
        }
        .onAppear { shelfLoading = false }

    }

    private var allPage: some View {
        bookGrid
            .storePage(shelfKind == .books ? .allNovels : .allComics)
            .toolbar(.visible, for: .navigationBar)
            .searchable(text: $searchText, prompt: "搜索书名、作者、系列、文件夹或标签")
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button { addToShelf(shelfKind) } label: { JerreaderSymbol(name: "plus", size: 21) }
                        .accessibilityLabel(shelfKind == .books ? "导入电子书" : "导入漫画文件")
                        .disabled(isImporting)
                        .tint(JerreaderTheme.text)
                    Menu { shelfMenuItems } label: { JerreaderSymbol(name: "ellipsis.circle", size: 22) }
                        .accessibilityLabel("书架更多操作")
                        .tint(JerreaderTheme.text)
                }
            }
            .onDisappear { if !allVisible { searchText = "" } }
    }


    /// The pages, and what has to show over either of them: the shelf and
    /// 全部 are both inside the stack, so what hangs on the shelf alone never
    /// appears once 全部 is pushed. Its own property for the type checker.
    private var shelfStack: some View {
        NavigationStack {
            home
            .navigationDestination(isPresented: $allVisible) { allPage }
            .task {
                // Only the shelf's first second on screen staggers in; tab
                // switches and a closed reader show it at once.
                try? await Task.sleep(for: .seconds(1))
                isShelfRevealOpen = false
            }
        }
        // Its own view, apart from the shelf's other alert.
        .background {
            Color.clear
                .alert(
                    Text(libraryPrompt?.title ?? ""),
                    isPresented: Binding(
                        get: { libraryPrompt != nil },
                        set: { if !$0 { libraryPrompt = nil } }
                    ),
                    presenting: libraryPrompt
                ) { prompt in
                    libraryPromptActions(prompt)
                } message: { prompt in
                    Text(prompt.message)
                }
        }
        .overlay {
            if isImporting {
                importingOverlay
                    .transition(importingOverlayTransition)
            }
        }
        .overlay(alignment: .bottom) {
            if let shelfToast {
                LibraryShelfToastView(text: shelfToast.text)
                    // Above the floating dock; its collapsed bead sits lower still.
                    .padding(.bottom, JerreaderSpacing.md + phoneDockInset)
                    .allowsHitTesting(false)
                    .id(shelfToast.id)
                    .transition(
                        reduceMotion
                            ? .opacity
                            : .move(edge: .bottom).combined(with: .opacity)
                    )
            }
        }
        .animation(
            JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion),
            value: isImporting
        )
        .animation(
            JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion),
            value: shelfToast?.id
        )
        .task(id: shelfToast?.id) {
            // As long as Android's shelf message stays.
            guard let shown = shelfToast else { return }
            #if DEBUG && targetEnvironment(simulator)
            // Allow the screenshot test to reveal the collapsed search field and open the keyboard.
            if U6ShotsSeed.holds("toast") { try? await Task.sleep(for: .seconds(45)) }
            #endif
            try? await Task.sleep(for: .seconds(3))
            guard !Task.isCancelled, shelfToast?.id == shown.id else { return }
            shelfToast = nil
        }
    }

    private var shelfWithSheets: some View {
        shelfStack
        .tint(JerreaderTheme.accent)
        .sheet(isPresented: $isShowingImportOptions, onDismiss: {
            if let (result, choice, shelf) = pendingBookPick {
                pendingBookPick = nil
                handleImporterResult(result, choice: choice, shelf: shelf)
                return
            }
            // 截图成册 opens only once the import sheet has gone.
            if let pendingScan = pendingPhotoScan {
                pendingPhotoScan = nil
                photoScan = pendingScan
                return
            }
            guard let pending = pendingScreenshotImport else { return }
            pendingScreenshotImport = nil
            screenshotImport = pending
        }) {
            BookImportOptionsView(
                shelf: shelfKindBinding,
                isImporting: isImporting,
                onImporterResult: { result, choice, shelf in
                    pendingBookPick = (result, choice, shelf)
                    isShowingImportOptions = false
                },
                onScreenshots: { source in
                    pendingScreenshotImport = ScreenshotImportRequest(source: source)
                    isShowingImportOptions = false
                },
                onPhotoScan: { start in
                    pendingPhotoScan = PhotoScanRequest(start: start)
                    isShowingImportOptions = false
                }
            )
            // Full height from the start: the format grid comes first, and at
            // the medium detent it pushed the "选择文档" button below the fold.
            .jerreaderPageSheet()
        }
        .sheet(item: $screenshotImport, onDismiss: { showScreenshotOutcome() }) { request in
            ScreenshotComicImportView(
                request: request,
                screenshotBooks: books.filter(\.isScreenshotComic),
                onFinish: { outcome in screenshotOutcome = outcome }
            )
            .jerreaderPageSheet()
        }
        .fullScreenCover(item: $photoScan, onDismiss: { showScreenshotOutcome() }) { request in
            PhotoScanReviewView(
                request: request,
                screenshotBooks: books.filter(\.isScreenshotComic),
                onFinish: { outcome in screenshotOutcome = outcome }
            )
        }
        .sheet(isPresented: $isShowingBackupRestore) {
            NavigationStack {
                LibraryBackupSettingsView(
                    translationSettings: translationSettings,
                    automaticallyPresentsImport: true
                )
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("完成") { isShowingBackupRestore = false }
                    }
                }
            }
            .environment(\.phoneDockInset, 0)
        }
        .fullScreenCover(item: $readerSession, onDismiss: {
            // A translation can be newer than the last locator saved by Readium.
            deskRevision &+= 1
        }) { session in
#if DEBUG
            // A full-screen cover is outside the test fixture’s root frame.
            // Constrain the reader itself so Readium paginates at the tested width.
            if ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture"),
               ProcessInfo.processInfo.arguments.contains("--jerreader-store-narrow") {
                ZStack {
                    Color.gray.ignoresSafeArea()
                    readerScreen(for: session)
                        .frame(width: 390)
                        .environment(\.horizontalSizeClass, .compact)
                }
            } else {
                readerScreen(for: session)
            }
#else
            readerScreen(for: session)
#endif
        }
        .sheet(item: $comicRegenerationBook) { book in
            CopyingDocumentPicker(contentTypes: [UTType(filenameExtension: "epub") ?? .data]) { result in
                comicRegenerationBook = nil
                handleRegenerationPick(result, for: book)
            }
            .ignoresSafeArea()
        }
        .sheet(item: $selectedManagedBook, onDismiss: { coverOnOpen = nil }) { book in
            BookManagementView(
                book: book,
                existingFolders: categories, chooseCover: coverOnOpen == book.id,
                onMoved: { notice in showToast(notice) }
            )
            .jerreaderPageSheet()
        }
        .sheet(isPresented: $isShowingBatchManagement) {
            BatchBookManagementView(
                kind: shelfKind,
                books: shelfBooks,
                existingFolders: categories
            )
            .jerreaderPageSheet()
        }
        .sensoryFeedback(.warning, trigger: pendingDeletion?.id) { _, newValue in
            newValue != nil
        }
        .alert(item: $alert) { item in
            Alert(
                title: Text(item.title),
                message: Text(item.message),
                dismissButton: .default(Text("好"))
            )
        }
    }

    var body: some View {
        shelfWithSheets
        .onAppear {
            importIncomingBookIfNeeded()
            Task {
                await LibraryPendingFileCleanupStore.shared.retry(
                    using: importer
                )
            }
#if DEBUG
            startSelectionUITestImportIfNeeded()
            startSampleBookUITestImportIfNeeded()
            startScreenshotComicUITestIfNeeded()
            startPhotoScanUITestIfNeeded()
#endif
        }
        .onChange(of: newestReading) { before, after in
            // Reading can also be entered from Learning or system search.
            // A deletion can only move this date backwards.
            if let after, after > (before ?? .distantPast) { pickedBook = nil }
        }
        .onChange(of: incomingBookURL) {
            importIncomingBookIfNeeded()
        }
        .onChange(of: openBookRequest, initial: true) { _, id in
            handleOpenBookRequest(id)
        }
        // The folder or format being filtered on can lose its last book
        // (moved, renamed, deleted, or moved to the other section). The
        // filter then stayed on with nothing left to clear it: an empty
        // shelf saying “切换文件夹” and no way to do so.
        .onChange(of: categories) {
            dropStaleFilters()
        }
        .onChange(of: formatOptions) {
            dropStaleFilters()
        }
        .onChange(of: shelfKindRawValue) {
            dropStaleFilters()
        }
        .onChange(of: isImporting) {
            if !isImporting {
                importIncomingBookIfNeeded()
            }
        }
        // An import that opened its book says what it has to say once the
        // reader closes over the shelf again.
        .onChange(of: readerSession?.id) { _, current in
            dockSession?.reading = current != nil
            if current == nil, let id = pickedBook, books.first(where: { $0.id == id })?.lastOpenedAt != nil {
                let latest = HomeDesk(books.map(\.homeVolume)).current?.id
                if latest == id.uuidString { pickedBook = nil }
            }
            guard current == nil, let notice = noticeAfterReader else { return }
            noticeAfterReader = nil
            showToast(notice)
        }
    }

    /// The ⋯ menu: the section's 文件夹, 格式 and 排序方式, then 批量整理
    /// on its own (DESIGN_2.0 §9.2). Every group is a titled Section of
    /// check rows with the check on the left, as a system Picker draws it, and
    /// no icons. The rows are Toggles rather than an inline Picker: a Picker
    /// inside a Section loses the Section's title in the menu (the old 书架
    /// title never showed), and Android titles all three groups.
    @ViewBuilder
    private var shelfMenuItems: some View {
        let kind = shelfKind
        let folders = categories
        let formats = formatOptions
        if !folders.isEmpty {
            let folder = selectedCategoryBinding
            Section("文件夹") {
                shelfMenuChoice(kind.allFolderTitle, value: String?.none, selection: folder)
                ForEach(folders, id: \.self) { category in
                    shelfMenuChoice(category, value: Optional(category), selection: folder)
                }
            }
        }

        // Android's 全部格式 filter (2.5.0 on both): only this section's formats.
        if !formats.isEmpty {
            let format = selectedFormatBinding
            Section("格式") {
                shelfMenuChoice("全部格式", value: String?.none, selection: format)
                ForEach(formats, id: \.self) { key in
                    shelfMenuChoice(
                        LibraryShelfPolicy.formatLabel(key),
                        value: Optional(key),
                        selection: format
                    )
                }
            }
        }

        Section("排序方式") {
            ForEach(LibrarySortOrder.allCases) { order in
                shelfMenuChoice(order.title, value: order, selection: sortOrderBinding)
            }
        }

        Section {
            Button {
                isShowingBatchManagement = true
            } label: {
                Label(kind.batchTitle, systemImage: "checklist")
            }
            .disabled(shelfBooks.isEmpty)
        }
    }

    /// One row of a ⋯ menu group: checked while `selection` is `value`.
    /// Choosing the checked row again keeps it, as in a Picker.
    private func shelfMenuChoice<Value: Hashable & Sendable>(
        _ title: String,
        value: Value,
        selection: Binding<Value>
    ) -> some View {
        Toggle(
            title,
            isOn: Binding(
                get: { selection.wrappedValue == value },
                set: { _ in selection.wrappedValue = value }
            )
        )
    }

    /// An empty library: the section's own invitation, under the switch.
    private var emptyLibrary: some View {
        LibraryEmptyShelfView(
            kind: shelfKind,
            isImporting: isImporting,
            revealsOnAppear: isShelfRevealOpen,
            onImport: { isShowingImportOptions = true },
            onRestore: { isShowingBackupRestore = true }
        ) {
            LibraryShelfKindPicker(selection: shelfKindBinding)
        }
    }

    private var bookGrid: some View {
        let kind = shelfKind
        let sectionBooks = shelfBooks
        let shownBooks = displayedBooks(from: sectionBooks)
        let hint = searchHint()
        let gridAnimation = JerreaderMotion.choose(
            JerreaderMotion.stateChange,
            reduceMotion: reduceMotion
        )

        return ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                ZStack(alignment: .top) {
                    shelfSection(
                        kind: kind,
                        sectionBooks: sectionBooks,
                        shownBooks: shownBooks,
                        hint: hint,
                        gridAnimation: gridAnimation
                    )
                    .id(kind)
                    .transition(LibraryShelfMotion.contentTransition(for: kind, reduceMotion: reduceMotion))
                }
                .animation(LibraryShelfMotion.switchAnimation(reduceMotion: reduceMotion), value: kind)
            }
            .animation(gridAnimation, value: isSearchActive)
            .frame(maxWidth: 1_120)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, JerreaderSpacing.xxs)
            .padding(.bottom, max(36, phoneDockInset + 25))
        }
    }

    /// The selected section still owns its filters, folders, search and grid.
    private func shelfSection(
        kind: LibraryShelfKind,
        sectionBooks: [BookRecord],
        shownBooks: [BookRecord],
        hint: String?,
        gridAnimation: Animation
    ) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if sectionBooks.isEmpty {
                if let hint {
                    searchHintButton(hint)
                        .padding(.top, JerreaderSpacing.md)
                }
                LibraryEmptyShelfContent(
                    kind: kind,
                    isImporting: isImporting,
                    revealsOnAppear: false,
                    onImport: { isShowingImportOptions = true },
                    onRestore: nil
                )
                .padding(.top, JerreaderSpacing.xxl * 2)
            } else {
                LibraryShelfSectionHeader(
                    detail: selectedFormats[kind].map {
                        "\(LibraryShelfPolicy.formatLabel($0)) · \(shownBooks.count) 本"
                    } ?? "\(shownBooks.count) 本"
                ) {
                    sortMenu
                }
                .padding(.top, isSearchActive ? JerreaderSpacing.sm : JerreaderSpacing.xl)
                .libraryShelfReveal(order: 3, isEnabled: isShelfRevealOpen)

                if !categories.isEmpty {
                    LibraryFolderChips(
                        categories: categories,
                        books: sectionBooks,
                        allTitle: kind.allFolderTitle,
                        selectedCategory: selectedCategoryBinding
                    )
                    .padding(.top, JerreaderSpacing.sm)
                    .libraryShelfReveal(order: 3, isEnabled: isShelfRevealOpen)
                }

                if let hint {
                    searchHintButton(hint)
                        .padding(.top, JerreaderSpacing.sm)
                }

                if shownBooks.isEmpty {
                    LibraryNoMatchView(title: kind.noMatchTitle)
                        .padding(.top, JerreaderSpacing.sm)
                } else {
                    LazyVGrid(columns: columns, alignment: .leading, spacing: JerreaderSpacing.xl) {
                        ForEach(
                            Array(shownBooks.enumerated()),
                            id: \.element.id
                        ) { index, book in
                            LibraryBookTile(
                                book: book,
                                style: tileStyle,
                                transitionNamespace: coverTransition,
                                onOpen: {
                                    open(
                                        book,
                                        from: LibraryCoverTransitionID(bookID: book.id, place: .grid)
                                    )
                                },
                                onManage: { selectedManagedBook = book },
                                onChooseCover: { coverOnOpen = book.id; selectedManagedBook = book },
                                onDelete: { askToDelete(book, at: .grid) },
                                deletionDialog: deletionDialog(book, at: .grid),
                                onRegenerateComic: ComicRegenerationApplier.canRegenerate(book)
                                    ? { requestRegeneration(book) }
                                    : nil
                            )
                            .libraryShelfReveal(order: index + 4, isEnabled: isShelfRevealOpen)
                            .transition(gridItemTransition)
                        }
                    }
                    .padding(.top, JerreaderSpacing.md)
                    .animation(gridAnimation, value: shownBooks.map(\.id))
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .topLeading)
    }

    /// 漫画里有 N 个结果: moves to the other section with its folder and
    /// format filters cleared, so every result it counted shows.
    private func searchHintButton(_ hint: String) -> some View {
        LibraryShelfSearchHintButton(text: hint) {
            let other = shelfKind.other
            selectedCategories[other] = nil
            selectedFormats[other] = nil
            shelfKindRawValue = other.rawValue
        }
    }

    /// The sort order as a capsule beside 全部小说; the same binding as the
    /// 排序方式 picker in the toolbar menu.
    private var sortMenu: some View {
        Menu {
            Picker("排序方式", selection: sortOrderBinding) {
                ForEach(LibrarySortOrder.allCases) { order in
                    Text(order.title)
                        .tag(order)
                }
            }
        } label: {
            HStack(spacing: JerreaderSpacing.xxs) {
                JerreaderSymbol(name: "arrow.up.arrow.down", size: 13)
                Text(sortOrder.title)
                    .font(.subheadline.weight(.semibold))
            }
            .foregroundStyle(JerreaderTheme.accent)
            .padding(.horizontal, JerreaderSpacing.sm)
            .frame(minHeight: 30)
            .background(JerreaderTheme.accentFill, in: Capsule())
            // A 44 pt tall target that still only takes 30 pt of the header.
            .padding(.vertical, 7)
            .contentShape(Rectangle())
        }
        .padding(.vertical, -7)
        .accessibilityLabel("排序方式")
        .accessibilityValue(sortOrder.title)
    }

    /// Clears a folder or format filter of the section on show that no
    /// longer matches any of its books.
    private func dropStaleFilters() {
        let kind = shelfKind
        if let category = selectedCategories[kind], !categories.contains(category) {
            selectedCategories[kind] = nil
        }
        if let format = selectedFormats[kind], !formatOptions.contains(format) {
            selectedFormats[kind] = nil
        }
    }

    private func showToast(_ text: String) {
        shelfToast = LibraryShelfToast(text: text)
    }

    /// What 截图成册 did, once its sheet has gone (2.6.0): a new comic opens;
    /// pages added to one are counted in a notice.
    private func showScreenshotOutcome() {
        guard let outcome = screenshotOutcome else { return }
        screenshotOutcome = nil
        switch outcome {
        case let .created(book):
            showSection(of: book)
            // Said again on the shelf once the reader closes.
            noticeAfterReader = "《\(book.title)》已生成。"
            open(book)
        case let .appended(book, addedPages, totalPages, stateSaved):
            showSection(of: book)
            let notice = "《\(book.title)》加入了 \(addedPages) 页，现在共 \(totalPages) 页。"
            if stateSaved {
                showToast(notice)
            } else {
                alert = LibraryAlert(
                    title: "已加入新页",
                    message: notice + "原文修订与误标记录暂时没有保存，下次打开这本书时会重试。"
                )
            }
        }
    }

#if DEBUG
    /// 拍照扫描 UI hook (2.10.0 R5): with JERREADER_PHOTO_IMPORT_DIR the 校对照片
    /// page opens at once on the pictures in that folder (by file name), as if
    /// they had been picked from the library. Debug builds only.
    @MainActor
    private func startPhotoScanUITestIfNeeded() {
        guard let folder = PhotoScanDebugHook.folder, photoScan == nil, !didStartPhotoScanHook else { return }
        didStartPhotoScanHook = true
        photoScan = PhotoScanRequest(start: .directory(folder))
    }

    /// 截图成册 UI test (2.6.0): the drawn screenshots are made into a fresh
    /// vertical comic (the one a run before left is deleted first) and opened.
    @MainActor
    private func startScreenshotComicUITestIfNeeded() {
        if ScreenshotComicUITest.testsFailedWrite, !didStartSelectionUITestImport {
            didStartSelectionUITestImport = true
            do {
                screenshotImport = try ScreenshotComicUITest.unsavedBatch()
            } catch {
                alert = LibraryAlert(title: "无法准备截图", message: ScreenshotComicLibrary.message(for: error))
            }
            return
        }
        guard ScreenshotComicUITest.isActive, !didStartSelectionUITestImport else { return }
        didStartSelectionUITestImport = true
        let leftOver = books.filter { $0.isScreenshotComic && $0.title == ScreenshotComicUITest.title }
        Task { @MainActor in
            for book in leftOver {
                await delete(book)
            }
            do {
                let book = try await ScreenshotComicUITest.importFixture(importer: importer, context: modelContext)
                // When testing the choice of an existing target, leave the photo review on top.
                if U6ShotsSeed.current != nil && PhotoScanDebugHook.folder != nil { return }
                showSection(of: book)
                open(book)
            } catch {
                alert = LibraryAlert(title: "无法生成截图漫画", message: ScreenshotComicLibrary.message(for: error))
            }
        }
    }
#endif

    /// Moves the shelf to the section `book` is in, with that section's
    /// folder and format filters cleared so the book shows (2.5.0).
    private func showSection(of book: BookRecord) {
        let kind = LibraryShelfKind(sourceFormat: book.sourceFormat)
        selectedCategories[kind] = nil
        selectedFormats[kind] = nil
        if kind != shelfKind {
            shelfKindRawValue = kind.rawValue
        }
    }

    @ViewBuilder
    private func readerScreen(for session: LibraryReaderSession) -> some View {
        let reader = EPUBReaderScreen(
            book: session.book,
            modelContext: modelContext,
            translationSettings: translationSettings
        )
        .id(session.id)
        .environment(\.phoneDockInset, 0)

        if let source = session.coverSource, !reduceMotion {
            // The reader zooms out of the tapped cover and back into it on
            // close. A zoom adds a swipe-down dismissal that the full-screen
            // cover never had; the reader still closes only through its own
            // close button.
            reader
                .environment(\.shelfZoomSource, true)
                .navigationTransition(.zoom(sourceID: source, in: coverTransition))
                .interactiveDismissDisabled()
        } else {
            reader.environment(\.shelfZoomSource, false).interactiveDismissDisabled()
        }
    }

    private var importingOverlay: some View {
        ZStack {
            Color.black.opacity(0.16)
                .ignoresSafeArea()

            VStack(spacing: 14) {
                JerreaderLoadingGlyph(systemImage: "books.vertical.fill", size: 62)
                Text("正在导入书籍…")
                    .font(.headline)
                Text("正在校验格式，并把阅读副本与封面保存到本机")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .multilineTextAlignment(.center)
            }
            .frame(maxWidth: 280)
            .jerreaderPaperCard(padding: 24, hasShadow: true)
            .background(StorePaperBacking())
            .padding(32)
        }
        .accessibilityElement(children: .combine)
    }

    /// - Parameters:
    ///   - choice: the format chosen in the import sheet (2.5.0).
    ///   - shelf: the section "+" was pressed on; an EPUB or PDF picked on
    ///     漫画 is read as a comic.
    private func handleImporterResult(
        _ result: Result<[URL], Error>,
        choice: LibraryImportChoice,
        shelf: LibraryShelfKind
    ) {
        switch result {
        case let .success(urls):
            if urls.count > 1 {
                Task { await importBatch(urls, choice: choice, shelf: shelf) }
                return
            }
            guard let url = urls.first else { return }
            // The picker already greys other files out; the name is checked
            // all the same, by the rule Android needs for AZW3 and MOBI.
            guard LibraryShelfPolicy.accepts(
                fileName: url.lastPathComponent,
                choice: choice,
                on: shelf
            ) else {
                BookDirectoryAccess.removeStagedCopy(url)
                showToast(LibraryShelfPolicy.wrongFileMessage(choice, on: shelf))
                return
            }
            Task {
                await importBook(
                    from: url,
                    opensAfterImport: false,
                    asComic: LibraryShelfPolicy.importsAsComic(on: shelf)
                )
            }
        case let .failure(error):
            if (error as NSError).code != NSUserCancelledError {
                alert = LibraryAlert(
                    title: "无法选择文件",
                    message: "文件选择没有完成，请重新尝试。"
                )
            }
        }
    }

    @MainActor
    private func importIncomingBookIfNeeded() {
        guard !isImporting,
              incomingImportURLInProgress == nil,
              let url = incomingBookURL else {
            return
        }

        incomingImportURLInProgress = url

        Task { @MainActor in
            await importBook(from: url, opensAfterImport: true)
            if incomingBookURL == url {
                incomingBookURL = nil
            }
            incomingImportURLInProgress = nil
            importIncomingBookIfNeeded()
        }
    }

#if DEBUG
    /// UI automation injects the user's real ruby EPUB into the built Debug
    /// app bundle. This hook uses the normal importer and is compiled out of
    /// Release builds; no host path or test book is stored in the project.
    @MainActor
    private func startSelectionUITestImportIfNeeded() {
        let arguments = ProcessInfo.processInfo.arguments
        guard arguments.contains("--jerreader-selection-ui-test"),
              // The furigana-region check (2.1.0 §2) runs the selection
              // harness on the book a tester placed in tmp, which the
              // sample-book hook below imports.
              !arguments.contains("--jerreader-ruby-region-ui-test"),
              !didStartSelectionUITestImport
        else { return }

        // Real-book runs provide their own file. They must also work on
        // builds that have no EPUB bundled with the app.
        let files = FileManager.default
        let placed = files.temporaryDirectory.appendingPathComponent("JerreaderUITestBook.epub")
        let url: URL
        if files.fileExists(atPath: placed.path) {
            let copy = files.temporaryDirectory.appendingPathComponent("JerreaderUITestBook-import.epub")
            do {
                if files.fileExists(atPath: copy.path) { try files.removeItem(at: copy) }
                try files.copyItem(at: placed, to: copy)
                url = copy
            } catch {
                assertionFailure("Could not prepare the real-book UI test copy")
                return
            }
        } else if let bundled = Bundle.main.url(forResource: "UITestRubyBook", withExtension: "epub") {
            url = bundled
        } else {
            return
        }
        didStartSelectionUITestImport = true
        Task { @MainActor in
            await importBook(from: url, opensAfterImport: true)
        }
    }

    /// Opens a book for reader layout and tap-translation checks through the
    /// normal importer. A tester may first copy a DRM-free EPUB of their own
    /// into this app's `tmp/JerreaderUITestBook.epub` on the simulator; that
    /// copy is imported (a second launch reopens it). Without one, or with
    /// `--jerreader-sample-text-ui-test`, a short original Japanese text is
    /// imported as TXT. No book or host path is kept in the project, and the
    /// hook is compiled out of Release builds.
    @MainActor
    private func startSampleBookUITestImportIfNeeded() {
        guard ProcessInfo.processInfo.arguments.contains("--jerreader-sample-book-ui-test"),
              !didStartSelectionUITestImport
        else { return }

        didStartSelectionUITestImport = true
        // Every run starts from the shipped 上下边距, whatever the run before
        // it left on the simulator.
        UserDefaults.standard.removeObject(forKey: ReaderInterfaceDefaults.verticalMarginsKey)
        let fileManager = FileManager.default
        let temporary = fileManager.temporaryDirectory
        // 整页翻译 (2.5.0): a one-page comic drawn for the test, imported as a
        // comic (a second launch reopens it).
        if ComicPageTranslationUITest.isActive {
            ComicPageTranslationUITest.forgetKeptTranslationsUnlessKept()
            guard let comic = try? ComicPageTranslationUITest.fixtureURL(in: temporary) else { return }
            Task { @MainActor in
                await importBook(from: comic, opensAfterImport: true, asComic: true)
            }
            return
        }
        // 2.10.0 R6: a PDF the UI test drew itself (UIGraphicsPDFRenderer) and
        // named with `--jerreader-sample-pdf-path=<file>`; a copy of it is
        // imported and opened (a second launch reopens the one already kept).
        let samplePDFPrefix = "--jerreader-sample-pdf-path="
        if let argument = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix(samplePDFPrefix) }) {
            let source = URL(fileURLWithPath: String(argument.dropFirst(samplePDFPrefix.count)))
            let copy = temporary.appendingPathComponent("JerreaderUITestSample-import.pdf")
            try? fileManager.removeItem(at: copy)
            guard (try? fileManager.copyItem(at: source, to: copy)) != nil else { return }
            Task { @MainActor in
                await importBook(from: copy, opensAfterImport: true)
            }
            return
        }
        let placedBook = temporary.appendingPathComponent("JerreaderUITestBook.epub")
        let url: URL
        do {
            // A check that taps a sentence needs text on the first page, and
            // a placed book usually opens on its cover.
            let wantsWrittenText = ProcessInfo.processInfo.arguments
                .contains("--jerreader-sample-text-ui-test")
            #if DEBUG
            // Compare all four materials at a known paper opacity, regardless of
            // the preceding UI run. This applies only to the generated test book.
            if wantsWrittenText && ProcessInfo.processInfo.arguments.contains("--jerreader-paper-comparison") {
                var paper = ReaderPaperPreference()
                paper.plain = 25
                UserDefaults.standard.set(try JSONEncoder().encode(paper), forKey: "reader.paper.novel")
            }
            #endif
            if !wantsWrittenText, fileManager.fileExists(atPath: placedBook.path) {
                // Import a copy so the placed book survives for the next launch.
                url = temporary.appendingPathComponent("JerreaderUITestBook-import.epub")
                try? fileManager.removeItem(at: url)
                try fileManager.copyItem(at: placedBook, to: url)
            } else {
                if ProcessInfo.processInfo.arguments.contains("--jerreader-long-turn-book") {
                    // The short selection fixture fits on one iPad page in either direction.
                    // Give each gesture test a fresh title so saved progress cannot leak across runs.
                    url = temporary.appendingPathComponent("Jerreader-\(UUID().uuidString).txt")
                    let vertical = ProcessInfo.processInfo.arguments.contains("--jerreader-sample-vertical-ui-test")
                    let lines = (1...160).map { number in
                        vertical
                            ? "第\(number)段。風が止んだ。川の向こうの小さな駅で、始発の電車を待っていた。"
                            : "Section \(number). The morning train crossed the bridge. A light came on in the station."
                    }
                    let body = (["第一章　朝の駅"] + lines + [url.lastPathComponent]).joined(separator: "\n\n")
                    try body.write(to: url, atomically: true, encoding: .utf8)
                } else if ProcessInfo.processInfo.arguments.contains("--jerreader-search-batches") {
                    // Keep the normal reading and pagination fixtures unchanged.
                    url = temporary.appendingPathComponent("Jerreader 搜索测试书.txt")
                    let lines = (1...165).map { "A lantern lights the platform at station \($0)." }
                    let body = (["第一章 雨夜", "A single beacon is visible."] + lines).joined(separator: "\n\n")
                    try body.write(to: url, atomically: true, encoding: .utf8)
                } else {
                    let arguments = ProcessInfo.processInfo.arguments
                    // The highlight check writes a real annotation. Keep its fingerprint
                    // separate from the books used to tap the very same sentence.
                    let suffix: String
                    if arguments.contains("--jerreader-highlight-sample") {
                        suffix = "划线 " + UUID().uuidString
                    } else if arguments.contains("--jerreader-unmarked-sample") {
                        suffix = "窗口"
                    } else {
                        suffix = ""
                    }
                    url = temporary.appendingPathComponent("Jerreader 测试书\(suffix).txt")
                    let sample = arguments.contains("--jerreader-encounter-sample")
                        ? SampleBookUITestText.body.replacingOccurrences(of: "図書館の扉", with: "図書館\n図書館の扉")
                        : SampleBookUITestText.body
                    let body = sample + (suffix.isEmpty ? "" : "\n\n" + suffix)
                    try body.write(to: url, atomically: true, encoding: .utf8)
                }
            }
        } catch {
            return
        }
        Task { @MainActor in
            await importBook(from: url, opensAfterImport: true)
        }
    }
#endif

    @MainActor
    private func importAndSave(
        from url: URL, existing: Set<String>, asComic: Bool, keepsOriginalLayout: Bool
    ) async throws -> BookRecord {
        let imported = try await importer.importBook(
            from: url,
            existingFingerprints: existing,
            asComic: asComic,
            keepsOriginalLayout: keepsOriginalLayout
        )
        let appearance = ReaderAppearanceDefaults.current()
        let record = BookRecord(
            publicationIdentifier: imported.publicationIdentifier,
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint,
            readerFontSize: appearance.fontSize,
            readerTheme: appearance.theme.rawValue,
            readerScrollEnabled: appearance.readingMode.scrollEnabled,
            readerFontFamily: appearance.fontChoice.rawValue,
            readerLineHeight: appearance.lineHeight,
            readerParagraphSpacing: appearance.paragraphSpacing,
            readerPageMargins: appearance.pageMargins,
            readerCustomBackgroundHex: appearance.customBackgroundHex,
            readerCustomSelectionColorHex:
                appearance.customSelectionColorHex,
            readerTextOrientation: initialReaderTextOrientation(
                for: imported.language,
                appearance: appearance
            )
        )
        // A comic's page direction as its file declared it (2.2.0).
        if let direction = imported.comicDirection {
            record.readerDetectedPublicationLayout = direction.rawValue
        }
        let previous = currentBook?.id
        modelContext.insert(record)

        do {
            try modelContext.save()
        } catch {
            modelContext.rollback()
            await importer.discardImportedFiles(imported)
            throw BookImportError.persistenceFailed
        }

        if let previous { pickedBook = previous }
        lastImport = record.id
        return record
    }

    @MainActor
    private func importBatch(_ urls: [URL], choice: LibraryImportChoice, shelf: LibraryShelfKind) async {
        guard !isImporting else {
            urls.forEach(BookDirectoryAccess.removeStagedCopy)
            return
        }
        isImporting = true
        defer { isImporting = false }
        var first: BookRecord?
        let result = await PublicationBatchResult.run(
            urls, choice: choice, shelf: shelf, existing: Set(books.map(\.fileFingerprint))
        ) { url, known in
            let record = try await importAndSave(
                from: url, existing: known, asComic: LibraryShelfPolicy.importsAsComic(on: shelf),
                keepsOriginalLayout: false
            )
            if first == nil { first = record }
            return record.fileFingerprint
        }
        guard !Task.isCancelled else { return }
        if let first { showSection(of: first) }
        alert = LibraryAlert(title: "导入完成", message: result.message)
    }

    @MainActor
    private func importBook(
        from url: URL,
        opensAfterImport: Bool = false,
        asComic: Bool = false,
        keepsOriginalLayout: Bool = false
    ) async {
        await importBook(file: BookDirectoryAccess.PickedFile(url), opensAfterImport: opensAfterImport,
                         asComic: asComic, keepsOriginalLayout: keepsOriginalLayout)
    }

    @MainActor
    private func importBook(
        file: BookDirectoryAccess.PickedFile, opensAfterImport: Bool, asComic: Bool, keepsOriginalLayout: Bool
    ) async {
        defer { withExtendedLifetime(file) {} }
        let url = file.url
        guard !isImporting else { return }
        isImporting = true
        defer { isImporting = false }
        #if DEBUG && targetEnvironment(simulator)
        if U6ShotsSeed.holds("import") { try? await Task.sleep(for: .seconds(5)) }
        #endif
        // The section "+" was pressed on, or the one on show for a file
        // handed over by another app (2.5.0).
        let shelfAtImport = shelfKind

        do {
            let record = try await importAndSave(
                from: url, existing: Set(books.map(\.fileFingerprint)), asComic: asComic,
                keepsOriginalLayout: keepsOriginalLayout
            )
            // The shelf follows the new book to its section (2.5.0); an EPUB
            // imported on 书籍 that turned out to be pictures says so.
            showSection(of: record)
            let notice = LibraryShelfPolicy.importNotice(
                shelfAtImport: shelfAtImport,
                chosenAsComic: asComic && !keepsOriginalLayout,
                sourceFileName: url.lastPathComponent,
                importedSourceFormat: record.sourceFormat
            )

            if opensAfterImport {
                alert = nil
                noticeAfterReader = notice
                open(record)
            } else {
                alert = LibraryAlert(
                    title: "导入成功",
                    message: "《\(record.title)》已作为 \(record.format.displayName) 加入书架。"
                )
                if let notice {
                    showToast(notice)
                }
            }
        } catch {
            if opensAfterImport,
               let duplicate = error as? DuplicateBookImportError,
               let existingBook = LibraryBookMatcher.matching(
                   fingerprint: duplicate.fingerprint,
                   in: books
               )
            {
#if DEBUG
                // 2.10.0: the furigana-region checks (real book, `-ruby-region-
                // ui-test`) reopen the book an earlier test left in the store.
                // Each of them must start as a first open would: from the
                // chapter's first page, in the shipped default look. Without
                // this the page a test lands on (and the paper and size the
                // fill tests left) depended on which test ran before it.
                if ProcessInfo.processInfo.arguments.contains("--jerreader-ruby-region-ui-test") {
                    existingBook.lastReadLocatorJSON = nil
                    existingBook.lastReadProgress = 0
                    ReaderAppearanceDefaults.apply(ReaderAppearanceDefaults.current(), to: existingBook)
                }
                if let orientation = selectionUITestOrientation {
                    existingBook.readerTextOrientation = orientation.rawValue
                }
                try? modelContext.save()
#endif
                alert = nil
                showSection(of: existingBook)
                open(existingBook)
                return
            }

            // 漫画 chosen for an EPUB a comic would not show faithfully:
            // say why and offer the book as it is (2.2.2).
            if let layout = error as? ComicEPUBUnsupportedLayoutError {
                alert = nil
                libraryPrompt = .originalLayout(file: file, message: layout.errorDescription ?? "")
                return
            }

            alert = LibraryAlert(
                title: "无法导入文档",
                message: (error as? LocalizedError)?.errorDescription
                    ?? "导入过程中出现问题，请稍后重试。"
            )
        }
    }

    private func initialReaderTextOrientation(
        for language: String?,
        appearance: ReaderAppearancePreferences
    ) -> String {
#if DEBUG
        if let orientation = selectionUITestOrientation {
            return orientation.rawValue
        }
#endif
        return language?.lowercased().hasPrefix("ja") == true
            ? appearance.japaneseTextOrientation.rawValue
            : ReaderTextOrientationChoice.publication.rawValue
    }

#if DEBUG
    private var selectionUITestOrientation: ReaderTextOrientationChoice? {
        guard ProcessInfo.processInfo.arguments.contains("--jerreader-selection-ui-test")
        else { return nil }
        let rawValue = ProcessInfo.processInfo.arguments
            .first(where: { $0.hasPrefix("--jerreader-selection-orientation=") })?
            .split(separator: "=", maxSplits: 1)
            .last
            .map(String.init)
        return rawValue.flatMap(ReaderTextOrientationChoice.init(rawValue:))
    }
#endif

    @MainActor
    private func open(_ book: BookRecord, from coverSource: LibraryCoverTransitionID? = nil) {
        // The primary button and its enclosing page can both receive a tap.
        guard readerSession == nil else { return }
        // A tap only starts a reader session. `lastOpenedAt` is persisted with
        // the first real reading location, so a failed or immediately closed
        // open does not mutate the book record either.
        // A same-book reopen must still create a new SwiftUI identity. Reusing
        // the BookRecord ID can resurrect a reader model whose onDisappear()
        // already closed it, leaving its initial `.loading` state unable to
        // start another attempt.
        pickedBook = book.id
        readerSession = LibraryReaderSession(book: book, coverSource: coverSource)
    }

    @ViewBuilder
    private func libraryPromptActions(_ prompt: LibraryPrompt) -> some View {
        switch prompt {
        case let .originalLayout(file, _):
            Button("用原版打开") {
                libraryPrompt = nil
                Task { await importBook(file: file, opensAfterImport: true, asComic: false, keepsOriginalLayout: true) }
            }
            Button("取消", role: .cancel) {
                libraryPrompt = nil
            }
        case let .comicRegeneration(pending):
            Button("重新生成") {
                libraryPrompt = nil
                Task { await applyComicRegeneration(pending) }
            }
            Button("取消", role: .cancel) {
                libraryPrompt = nil
                Task { await importer.discardComicRegeneration(pending.plan) }
            }
        }
    }

    // MARK: 从原 EPUB 重新生成 (2.2.2)

    private func requestRegeneration(_ book: BookRecord) {
        #if DEBUG && targetEnvironment(simulator)
        if let url = U6ShotsSeed.pickedComic {
            handleRegenerationPick(.success([url]), for: book)
            return
        }
        #endif
        comicRegenerationBook = book
    }

    private func handleRegenerationPick(_ result: Result<[URL], Error>, for book: BookRecord) {
        switch result {
        case let .success(urls):
            guard let url = urls.first else { return }
            Task { await prepareComicRegeneration(for: book, from: url) }
        case let .failure(error):
            if (error as NSError).code != NSUserCancelledError {
                alert = LibraryAlert(
                    title: "无法选择文件",
                    message: "文件选择没有完成，请重新尝试。"
                )
            }
        }
    }

    /// Builds the new copy and asks before switching to it.
    @MainActor
    private func prepareComicRegeneration(for book: BookRecord, from url: URL) async {
        guard !isImporting else { return }
        isImporting = true
        defer { isImporting = false }
        do {
            let plan = try await importer.prepareComicRegeneration(
                localFileName: book.localFileName,
                recordedFingerprint: book.fileFingerprint,
                from: url
            )
            let preview: ComicRegenerationPreview
            do {
                preview = try ComicRegenerationApplier.preview(
                    plan,
                    for: book,
                    in: modelContext,
                    states: .shared
                )
            } catch {
                await importer.discardComicRegeneration(plan)
                throw error
            }
            libraryPrompt = .comicRegeneration(
                PendingComicRegeneration(book: book, plan: plan, preview: preview)
            )
        } catch {
            alert = LibraryAlert(
                title: "无法重新生成",
                message: ComicRegenerationApplier.message(for: error)
            )
        }
    }

    /// Switches the book to its new copy, then removes the old one.
    @MainActor
    private func applyComicRegeneration(_ pending: PendingComicRegeneration) async {
        let book = pending.book
        let oldFileName = pending.plan.oldLocalFileName
        let stateResult: ComicStateCommitResult
        do {
            stateResult = try ComicRegenerationApplier.apply(
                pending.plan,
                to: book,
                in: modelContext,
                states: .shared
            )
        } catch {
            modelContext.rollback()
            await importer.discardComicRegeneration(pending.plan)
            alert = LibraryAlert(
                title: "无法重新生成",
                message: "书架记录没有更新，这本书仍使用原来的副本。请稍后重试。"
            )
            return
        }
        // 整页翻译 (2.5.0) kept the old copy's pages: forgotten, so pages the
        // new copy draws differently are never shown a translation made for
        // another picture. A cache; the next 整页翻译 makes it again.
        let bookID = book.id
        Task.detached(priority: .utility) {
            ComicPageTranslationStore.shared.removeBook(bookID)
        }
        await LibraryPendingFileCleanupStore.shared.enqueue(
            localFileName: oldFileName,
            coverFileName: nil
        )
        do {
            try await importer.removeFiles(localFileName: oldFileName, coverFileName: nil)
            await LibraryPendingFileCleanupStore.shared.markCompleted(
                localFileName: oldFileName,
                coverFileName: nil
            )
        } catch {
            // Kept in the pending cleanup list for the next shelf appearance.
        }
        var message = "《\(book.title)》现在共 \(pending.plan.newPageCount) 页。"
        if !stateResult.isSaved {
            message += "原文修订与误标记录暂时没有保存，下次打开这本书时会重试。"
        }
        alert = LibraryAlert(title: "已重新生成", message: message)
    }

    @MainActor
    private func delete(_ book: BookRecord) async {
        let localFileName = book.localFileName
        let coverFileName = book.coverFileName

        let bookID = book.id
        let deletingCurrent = currentBook?.id == bookID
        let next = desk.successor.flatMap(UUID.init(uuidString:))
        do {
            try LibraryBookDeletion.stageAssociatedRecords(
                for: bookID,
                in: modelContext
            )
            modelContext.delete(book)
            try modelContext.save()
            if deletingCurrent {
                withAnimation(.easeOut(duration: 0.18)) { pickedBook = next }
            }
            // What the reader taught Jerreader about a comic (2.2.0).
            ComicBookStateStore.shared.remove(bookID)
            // Its pages' 整页翻译 (2.5.0), a cache.
            ComicPageTranslationStore.shared.removeBook(bookID)
            // 截图成册's notes on its pictures and the strip check (2.6.0).
            ScreenshotComicStore.shared.remove(bookID)
            ComicWebtoonDetection.forget(bookID: bookID)
        } catch {
            modelContext.rollback()
            alert = LibraryAlert(
                title: "无法删除电子书",
                message: BookImportError.deletionPersistenceFailed.localizedDescription
            )
            return
        }

        await LibraryPendingFileCleanupStore.shared.enqueue(
            localFileName: localFileName,
            coverFileName: coverFileName
        )
        do {
            try await importer.removeFiles(
                localFileName: localFileName,
                coverFileName: coverFileName
            )
            await LibraryPendingFileCleanupStore.shared.markCompleted(
                localFileName: localFileName,
                coverFileName: coverFileName
            )
        } catch {
            alert = LibraryAlert(
                title: "书籍已移除",
                message: BookImportError.deletionCleanupPending.localizedDescription
                    + " App 会在下次打开书架时自动重试。"
            )
        }
    }
}

struct LibraryReaderSession: Identifiable {
    let id = UUID()
    let book: BookRecord
    /// The cover the reader zooms out of; nil presents the plain full-screen
    /// cover (imports that open the new book, for one).
    var coverSource: LibraryCoverTransitionID? = nil
}

/// What the shelf asks about a comic import or rebuild (2.2.2).
private enum LibraryPrompt: Identifiable {
    case originalLayout(file: BookDirectoryAccess.PickedFile, message: String)
    case comicRegeneration(PendingComicRegeneration)

    var id: String {
        switch self {
        case let .originalLayout(file, _): return "original:\(file.url.absoluteString)"
        case let .comicRegeneration(pending): return "regenerate:\(pending.plan.newLocalFileName)"
        }
    }

    var title: String {
        switch self {
        case .originalLayout: return "无法按漫画导入"
        case .comicRegeneration: return "从原 EPUB 重新生成？"
        }
    }

    var message: String {
        switch self {
        case let .originalLayout(_, message): return message
        case let .comicRegeneration(pending): return pending.preview.message
        }
    }
}

private struct PendingComicRegeneration {
    let book: BookRecord
    let plan: ComicRegenerationPlan
    let preview: ComicRegenerationPreview
}

/// What switching a comic to its rebuilt copy does to what was kept for it.
struct ComicRegenerationPreview: Equatable {
    let oldPageCount: Int
    let newPageCount: Int
    /// Reading position, bookmarks, not-text marks and corrections that find their page.
    let mappedRecords: Int
    let unmappedRecords: Int

    /// The confirmation text; Android shows the same.
    var message: String {
        "页数 \(oldPageCount)→\(newPageCount)，可映射 \(mappedRecords) 条，无法映射 \(unmappedRecords) 条。"
            + "无法映射的阅读位置回到第一页、书签移除，原文修订与误标保留原页号。旧副本在切换成功后删除。"
    }
}

/// Moves a comic's reading position, bookmarks and per-page comic state onto
/// its rebuilt copy, and switches the book to it (2.2.2). Pages are matched
/// by picture (`ComicPageRemap`).
@MainActor
enum ComicRegenerationApplier {
    /// Older copies with no source marker need a separate, off-main fingerprint check.
    static func canRegenerate(_ book: BookRecord) -> Bool {
        let name = book.localFileName.lowercased()
        return book.format == .comic && name.hasSuffix(".cbz") && !book.isScreenshotComic
            && !name.hasSuffix("-direct.cbz") && !name.hasSuffix("-mobi.cbz")
    }

    /// A legacy CBZ without a conversion suffix may be a direct import.
    /// Check the source fingerprint away from the main actor before offering
    /// regeneration in any menu, including the accessibility rotor.
    static func verifiedCopy(_ book: BookRecord) async -> String? {
        guard canRegenerate(book) else { return nil }
        let name = book.localFileName
        if name.hasSuffix("-converted.cbz") { return name }
        let converted = await EPUBImportService.shared.isConvertedComicCopy(
            name: name, sourceFingerprint: book.fileFingerprint)
        return converted && !Task.isCancelled ? name : nil
    }

    static func offersRegeneration(_ book: BookRecord, verified: String?) -> Bool {
        canRegenerate(book) && (book.localFileName.hasSuffix("-converted.cbz") || verified == book.localFileName)
    }

    static func preview(
        _ plan: ComicRegenerationPlan,
        for book: BookRecord,
        in context: ModelContext,
        states: ComicBookStateStore
    ) throws -> ComicRegenerationPreview {
        var mapped = 0
        var unmapped = 0
        func count(_ found: Bool, times: Int = 1) {
            if found { mapped += times } else { unmapped += times }
        }
        if let json = book.lastReadLocatorJSON {
            count(plan.newPage(forLocatorJSON: json) != nil)
        }
        for bookmark in try bookmarks(of: book.id, in: context) {
            count(plan.newPage(forLocatorJSON: bookmark.locatorJSON) != nil)
        }
        let state = states.projectedState(for: book.id)
        for (key, boxes) in state.notText {
            count(Int(key).flatMap { plan.newPage(forOldPage: $0) } != nil, times: boxes.count)
        }
        for (key, items) in state.corrections {
            count(Int(key).flatMap { plan.newPage(forOldPage: $0) } != nil, times: items.count)
        }
        return ComicRegenerationPreview(
            oldPageCount: plan.oldPageCount,
            newPageCount: plan.newPageCount,
            mappedRecords: mapped,
            unmappedRecords: unmapped
        )
    }

    /// Saves the book on its new copy with its position and bookmarks moved,
    /// then renumbers its comic state. On a thrown error nothing is saved and
    /// the caller rolls the context back.
    @discardableResult
    static func apply(
        _ plan: ComicRegenerationPlan,
        to book: BookRecord,
        in context: ModelContext,
        states: ComicBookStateStore
    ) throws -> ComicStateCommitResult {
        let bookID = book.id
        if let json = book.lastReadLocatorJSON {
            if let page = plan.newPage(forLocatorJSON: json) {
                book.lastReadLocatorJSON = plan.newPageLocatorJSON[page]
                book.lastReadProgress = ComicPageProgress.totalProgression(index: page, pageCount: plan.newPageCount)
            } else {
                book.lastReadLocatorJSON = nil
                book.lastReadProgress = 0
            }
        }
        for bookmark in try bookmarks(of: bookID, in: context) {
            guard let page = plan.newPage(forLocatorJSON: bookmark.locatorJSON),
                  let key = plan.bookmarkKey(bookID: bookID, page: page)
            else {
                context.delete(bookmark)
                continue
            }
            bookmark.locatorJSON = plan.newPageLocatorJSON[page]
            bookmark.bookmarkKey = key
            bookmark.progress = ComicPageProgress.totalProgression(index: page, pageCount: plan.newPageCount)
            // A title the comic reader wrote names the page; keep it true.
            if bookmark.chapterTitle.range(of: #"^第 \d+ / \d+ 页$"#, options: .regularExpression) != nil {
                bookmark.chapterTitle = plan.pageTitle(page)
            }
        }
        book.localFileName = plan.newLocalFileName
        try context.save()
        return states.remapPages(for: bookID) { plan.newPage(forOldPage: $0) }
    }

    static func message(for error: Error) -> String {
        if let layout = error as? ComicEPUBUnsupportedLayoutError {
            return "无法从这本 EPUB 重新生成漫画：\(layout.reason)。"
        }
        return (error as? LocalizedError)?.errorDescription ?? "重新生成没有完成，请稍后重试。"
    }

    private static func bookmarks(of bookID: UUID, in context: ModelContext) throws -> [ReadingBookmarkRecord] {
        try context.fetch(FetchDescriptor<ReadingBookmarkRecord>(
            predicate: #Predicate { $0.bookID == bookID }
        ))
    }
}

enum LibraryBookMatcher {
    static func matching(fingerprint: String, in books: [BookRecord]) -> BookRecord? {
        books.first { $0.fileFingerprint == fingerprint }
    }
}

enum LibraryBookDeletion {
    /// Stages dependent reader records in the caller's current SwiftData
    /// transaction. The caller deletes the book and saves once, so a failed
    /// fetch or save cannot leave orphaned bookmarks or annotations.
    static func stageAssociatedRecords(
        for bookID: UUID,
        in modelContext: ModelContext
    ) throws {
        let bookmarkDescriptor = FetchDescriptor<ReadingBookmarkRecord>(
            predicate: #Predicate { $0.bookID == bookID }
        )
        let annotationDescriptor = FetchDescriptor<ReadingAnnotationRecord>(
            predicate: #Predicate { $0.bookID == bookID }
        )

        for bookmark in try modelContext.fetch(bookmarkDescriptor) {
            modelContext.delete(bookmark)
        }
        for annotation in try modelContext.fetch(annotationDescriptor) {
            modelContext.delete(annotation)
        }
    }
}

private struct BookManagementView: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    let book: BookRecord
    let existingFolders: [String]
    /// 已移到漫画 / 已移到小说 (2.5.0), once 按漫画阅读 moved the book to the
    /// other section of the shelf.
    let onMoved: (String) -> Void

    @State private var title: String
    @State private var author: String
    @State private var languageCode: String
    @State private var series: String
    @State private var folder: String
    @State private var tagsText: String
    @State private var showCoverPicker = false
    @State private var selectedCoverItem: PhotosPickerItem?
    @State private var pendingCoverImage: UIImage?
    @State private var isSaving = false
    @State private var alert: LibraryAlert?
    /// A PDF read page by page as a comic (2.2.0).
    @State private var readsAsComic: Bool

    init(book: BookRecord, existingFolders: [String], chooseCover: Bool = false, onMoved: @escaping (String) -> Void = { _ in }) {
        self.book = book
        self.existingFolders = existingFolders
        self.onMoved = onMoved
        _showCoverPicker = State(initialValue: chooseCover)
        _readsAsComic = State(initialValue: book.format == .comic)
        _title = State(initialValue: book.title)
        _author = State(initialValue: book.author)
        _languageCode = State(initialValue: book.language ?? "")
        _series = State(initialValue: book.series)
        _folder = State(initialValue: book.category)
        _tagsText = State(initialValue: book.tags.joined(separator: "，"))
    }

    var body: some View {
        NavigationStack {
            StoreSettingsList {
                Section {
                    let coverLayout = typeSize.isAccessibilitySize
                        ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
                        : AnyLayout(HStackLayout(alignment: .top, spacing: 16))
                    coverLayout {
                        coverPreview

                        VStack(alignment: .leading, spacing: 10) {
                            PhotosPicker(
                                selection: $selectedCoverItem,
                                matching: .images
                            ) {
                                JerreaderLabel(title: "更换封面", icon: "PHOTO")
                            }
                            .buttonStyle(.bordered)

                            if pendingCoverImage != nil {
                                Button("撤销新封面") {
                                    pendingCoverImage = nil
                                    selectedCoverItem = nil
                                }
                                .font(.caption)
                            }
                        }
                    }

                    TextField("书名", text: $title, axis: .vertical).lineLimit(1...4)
                    TextField("作者", text: $author)
                    Picker("语言", selection: $languageCode) {
                        Text("未指定").tag("")
                        Text("日语").tag("ja")
                        Text("英语").tag("en")
                        Text("简体中文").tag("zh-Hans")
                        if !Self.standardLanguageCodes.contains(languageCode),
                           !languageCode.isEmpty
                        {
                            Text(languageCode).tag(languageCode)
                        }
                    }
                    TextField("系列（可选）", text: $series)
                    LabeledContent("格式") { Text(book.format.displayName).foregroundStyle(JerreaderTheme.secondaryText) }
                    if isPDFFile {
                        Toggle("按漫画阅读", isOn: $readsAsComic)
                            .accessibilityHint("一页一张图地翻页，点对白就在本机识字翻译")
                    }
                    LabeledContent("阅读进度") { Text(book.progressText).foregroundStyle(JerreaderTheme.secondaryText) }
                    LabeledContent("累计阅读") { Text(book.totalReadingSeconds.readerDurationText).foregroundStyle(JerreaderTheme.secondaryText) }
                } header: { Text("书籍").sectionTitle() }

                Section {
                    TextField("文件夹，例如：日本文学", text: $folder)
                    if !existingFolders.isEmpty {
                        ScrollView(.horizontal) {
                            HStack {
                                ForEach(existingFolders, id: \.self) { item in
                                    Button(item) { folder = item }
                                        .buttonStyle(.bordered)
                                        .controlSize(.small)
                                }
                            }
                        }
                        .scrollIndicators(.hidden)
                    }
                    TextField("标签，用逗号分隔", text: $tagsText, axis: .vertical)
                        .lineLimit(2 ... 4)
                    Text("文件夹会显示在书架顶部；系列与标签都参与搜索。")
                        .font(.caption)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                } header: { Text("整理").sectionTitle() }
            }
            .scrollContentBackground(.hidden)
            .background(JerreaderTheme.canvas)
            .navigationTitle("管理书籍")
            .navigationBarTitleDisplayMode(.inline)
            .disabled(isSaving)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(isSaving ? "保存中…" : "保存", action: save)
                    .fontWeight(.semibold)
                    .disabled(
                        isSaving
                            || title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    )
                }
            }
        }
        .tint(JerreaderTheme.accent)
        .photosPicker(isPresented: $showCoverPicker, selection: $selectedCoverItem, matching: .images)
        .onChange(of: selectedCoverItem) {
            loadSelectedCover()
        }
        .alert(item: $alert) { item in
            Alert(
                title: Text(item.title),
                message: Text(item.message),
                dismissButton: .default(Text("好"))
            )
        }
    }

    @ViewBuilder
    private var coverPreview: some View {
        if let pendingCoverImage {
            Image(uiImage: pendingCoverImage)
                .resizable()
                .scaledToFill()
                .frame(width: 82, height: 123)
                .jerreaderBookCover(cornerRadius: JerreaderRadius.cover, elevated: false)
        } else {
            LibraryBookCoverView(book: book)
                .frame(width: 82, height: 123)
                .jerreaderBookCover(cornerRadius: JerreaderRadius.cover, elevated: false)
        }
    }

    private var parsedTags: [String] {
        BookTagInput.pieces(from: tagsText)
    }

    private func loadSelectedCover() {
        guard let selectedCoverItem else { return }
        Task { @MainActor in
            guard let data = try? await selectedCoverItem.loadTransferable(type: Data.self),
                  let image = UIImage(data: data)
            else {
                alert = LibraryAlert(
                    title: "无法读取封面",
                    message: "请选择一张可读取的图片后重试。"
                )
                return
            }
            pendingCoverImage = image
        }
    }

    /// The library copy is a PDF: it can be read as a PDF or as a comic.
    private var isPDFFile: Bool {
        book.localFileName.lowercased().hasSuffix(".pdf")
    }

    private func save() {
        let normalizedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalizedTitle.isEmpty else { return }
        isSaving = true

        Task { @MainActor in
            var newlyStoredCover: String?
            do {
                if let pendingCoverImage,
                   let data = BookCoverImageProcessor.jpegData(from: pendingCoverImage)
                {
                    newlyStoredCover = try await LibraryCoverStore.shared
                        .storeJPEGData(data)
                }

                let oldCover = book.coverFileName
                let oldSourceFormat = book.sourceFormat
                book.title = normalizedTitle
                book.author = author.trimmingCharacters(in: .whitespacesAndNewlines)
                    .nilIfEmpty ?? "未知作者"
                book.language = languageCode.nilIfEmpty
                book.series = series.trimmingCharacters(in: .whitespacesAndNewlines)
                book.updateOrganization(
                    category: folder,
                    tags: parsedTags
                )
                if let newlyStoredCover {
                    book.coverFileName = newlyStoredCover
                }
                if isPDFFile, readsAsComic != (book.format == .comic) {
                    book.format = readsAsComic ? .comic : .pdf
                    if readsAsComic, ComicReadingDirection(rawValue: book.readerDetectedPublicationLayout) == nil {
                        book.readerDetectedPublicationLayout =
                            ComicReadingDirection.fallback(language: book.language).rawValue
                    }
                }
                try modelContext.save()

                if newlyStoredCover != nil, oldCover != newlyStoredCover {
                    await LibraryCoverStore.shared.removeCover(fileName: oldCover)
                }
                isSaving = false
                dismiss()
                // Only the record changed; the file stays where it is (2.5.0).
                if let notice = LibraryShelfPolicy.moveNotice(
                    from: oldSourceFormat,
                    to: book.sourceFormat
                ) {
                    onMoved(notice)
                }
            } catch {
                modelContext.rollback()
                if let newlyStoredCover {
                    await LibraryCoverStore.shared.removeCover(
                        fileName: newlyStoredCover
                    )
                }
                isSaving = false
                alert = LibraryAlert(
                    title: "无法保存书籍信息",
                    message: "修改没有写入，请稍后重试。"
                )
            }
        }
    }

    private static let standardLanguageCodes = ["", "ja", "en", "zh-Hans"]
}

private struct BatchBookManagementView: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    /// The section on show (2.5.0): only its books are listed and changed.
    let kind: LibraryShelfKind
    let books: [BookRecord]
    let existingFolders: [String]

    @State private var selectedBookIDs = Set<UUID>()
    // Off, like the other three: with it on and the field empty, applying a
    // batch that only added tags also moved every chosen book out of its folder.
    @State private var changesFolder = false
    @State private var folder = ""
    @State private var changesSeries = false
    @State private var series = ""
    @State private var changesLanguage = false
    @State private var languageCode = "ja"
    @State private var addsTags = false
    @State private var tagsText = ""
    @State private var alert: LibraryAlert?

    var body: some View {
        NavigationStack {
            // Rows stay lazy: a shelf can hold hundreds of books.
            List {
                Section {
                    let countLayout = typeSize.isAccessibilitySize
                        ? AnyLayout(VStackLayout(alignment: .leading))
                        : AnyLayout(HStackLayout())
                    countLayout {
                        Text("已选择 \(selectedBookIDs.count) 本")
                        if !typeSize.isAccessibilitySize { Spacer() }
                        Button(
                            selectedBookIDs.count == books.count ? "取消全选" : "全选"
                        ) {
                            selectedBookIDs = selectedBookIDs.count == books.count
                                ? []
                                : Set(books.map(\.id))
                        }
                    }
                    .listRowBackground(StoreGroupPanel(top: true, bottom: books.isEmpty))

                    ForEach(books) { book in
                        Button {
                            if !selectedBookIDs.insert(book.id).inserted {
                                selectedBookIDs.remove(book.id)
                            }
                        } label: {
                            HStack {
                                Image(
                                    systemName: selectedBookIDs.contains(book.id)
                                        ? "checkmark.circle.fill"
                                        : "circle"
                                )
                                .foregroundStyle(
                                    selectedBookIDs.contains(book.id)
                                        ? JerreaderTheme.accent
                                        : JerreaderTheme.secondaryText
                                )
                                VStack(alignment: .leading) {
                                    Text(book.title)
                                        .foregroundStyle(JerreaderTheme.text)
                                    Text(book.author)
                                        .font(.caption)
                                        .foregroundStyle(JerreaderTheme.secondaryText)
                                }
                                Spacer()
                                if !book.category.isEmpty {
                                    Text(book.category)
                                        .font(.caption)
                                        .foregroundStyle(JerreaderTheme.secondaryText)
                                }
                            }
                            // A plain button only answers taps on what it
                            // draws, so the gap the Spacer leaves did nothing.
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .listRowBackground(StoreGroupPanel(top: false, bottom: book.id == books.last?.id))
                    }
                } header: {
                    Text(kind.batchSelectionTitle).sectionTitle()
                }
                .listSectionSeparator(.hidden)

                Section {
                    Toggle("修改文件夹", isOn: $changesFolder)
                        .listRowBackground(StoreGroupPanel(top: true, bottom: false))
                    Group {
                        if changesFolder {
                            TextField("新文件夹；留空可移出文件夹", text: $folder)
                            if !existingFolders.isEmpty {
                                Picker("使用已有文件夹", selection: $folder) {
                                    Text("无").tag("")
                                    ForEach(existingFolders, id: \.self) {
                                        Text($0).tag($0)
                                    }
                                }
                            }
                        }

                        Toggle("修改系列", isOn: $changesSeries)
                        if changesSeries {
                            TextField("系列；留空可清除", text: $series)
                        }

                        Toggle("修改语言", isOn: $changesLanguage)
                        if changesLanguage {
                            Picker("语言", selection: $languageCode) {
                                Text("日语").tag("ja")
                                Text("英语").tag("en")
                                Text("简体中文").tag("zh-Hans")
                                Text("未指定").tag("")
                            }
                        }
                    }
                    .listRowBackground(StoreGroupPanel(top: false, bottom: false))

                    Toggle("追加标签", isOn: $addsTags)
                        .listRowBackground(StoreGroupPanel(top: false, bottom: !addsTags))
                    if addsTags {
                        TextField("标签，用逗号分隔", text: $tagsText)
                            .listRowBackground(StoreGroupPanel(top: false, bottom: true))
                    }
                } header: { Text("批量修改").sectionTitle() }
                .listSectionSeparator(.hidden)
            }
            .listStyle(.grouped)
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .settingsList(flat: true)
            .navigationTitle("批量整理")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("应用", action: apply)
                        .fontWeight(.semibold)
                        .disabled(selectedBookIDs.isEmpty || !hasChanges)
                }
            }
        }
        .tint(JerreaderTheme.accent)
        .alert(item: $alert) { item in
            Alert(
                title: Text(item.title),
                message: Text(item.message),
                dismissButton: .default(Text("好"))
            )
        }
    }

    private var parsedTags: [String] {
        BookTagInput.pieces(from: tagsText)
    }

    private var hasChanges: Bool {
        changesFolder || changesSeries || changesLanguage || addsTags
    }

    private func apply() {
        let newTags = BookRecord.normalizedTags(parsedTags)
        for book in books where selectedBookIDs.contains(book.id) {
            if changesFolder {
                book.category = folder.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            if changesSeries {
                book.series = series.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            if changesLanguage {
                book.language = languageCode.nilIfEmpty
            }
            if addsTags {
                book.tags = BookRecord.normalizedTags(book.tags + newTags)
            }
        }

        do {
            try modelContext.save()
            dismiss()
        } catch {
            modelContext.rollback()
            alert = LibraryAlert(
                title: "批量整理失败",
                message: "修改没有写入，请稍后重试。"
            )
        }
    }
}

@MainActor
private enum BookCoverImageProcessor {
    static func jpegData(from image: UIImage) -> Data? {
        let maximumDimension: CGFloat = 1_200
        let sourceSize = image.size
        guard sourceSize.width > 0, sourceSize.height > 0 else { return nil }
        let scale = min(
            maximumDimension / max(sourceSize.width, sourceSize.height),
            1
        )
        let outputSize = CGSize(
            width: max((sourceSize.width * scale).rounded(), 1),
            height: max((sourceSize.height * scale).rounded(), 1)
        )
        let renderer = UIGraphicsImageRenderer(size: outputSize)
        let rendered = renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: outputSize))
        }
        return rendered.jpegData(compressionQuality: 0.86)
    }
}

private extension BookRecord {
    var progressText: String {
        LibraryShelfFormat.progressText(lastReadProgress)
    }
}

private extension TimeInterval {
    var readerDurationText: String {
        LibraryShelfFormat.durationText(self)
    }
}

/// A shelf book's cover art: the stored cover once it has loaded, otherwise
/// the generated cover. Callers size and style it, usually with
/// `jerreaderBookCover`.
struct LibraryBookCoverView: View {
    let book: BookRecord
    @State private var cover: BookCoverThumbnail? = nil

    init(book: BookRecord) {
        self.book = book
    }

    var body: some View {
        Group {
            if let cover, cover.fileName == book.coverFileName {
                Image(decorative: cover.image, scale: 1)
                    .resizable()
                    .scaledToFill()
            } else {
                GeometryReader { geometry in
                    JerreaderGeneratedCover(
                        title: book.title,
                        author: book.author.nilIfEmpty,
                        compact: geometry.size.width < 150,
                        showsText: geometry.size.width >= 48
                    )
                    .frame(width: geometry.size.width, height: geometry.size.height)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipped()
        .accessibilityHidden(true)
        .task(id: book.coverFileName) {
            guard let fileName = book.coverFileName else { cover = nil; return }
            let thumbnail = await BookCoverThumbnailStore.shared.load(fileName: fileName)
            guard !Task.isCancelled else { return }
            cover = thumbnail
        }
    }
}

/// The CGImage is fully decoded before publication and remains immutable.
private final class BookCoverThumbnail: @unchecked Sendable {
    let fileName: String
    let image: CGImage
    var cost: Int { image.bytesPerRow * image.height }
    init(fileName: String, image: CGImage) { self.fileName = fileName; self.image = image }
}

/// Serial background decoding and a bounded LRU; no file access in View.body.
private actor BookCoverThumbnailStore {
    static let shared = BookCoverThumbnailStore()
    private var cached: [String: BookCoverThumbnail] = [:]
    private var recency: [String] = []
    private var cost = 0
    private let capacity = 24 * 1024 * 1024

    func load(fileName: String) -> BookCoverThumbnail? {
        guard !Task.isCancelled,
              let url = try? LibraryPaths.coverURL(fileName: fileName),
              let values = try? url.resourceValues(forKeys: [.contentModificationDateKey, .fileSizeKey]) else { return nil }
        let key = "\(fileName):\(values.contentModificationDate?.timeIntervalSince1970 ?? 0):\(values.fileSize ?? 0)"
        if let thumbnail = cached[key] {
            recency.removeAll { $0 == key }; recency.append(key)
            return thumbnail
        }
        guard let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: 768,
                kCGImageSourceShouldCacheImmediately: true
              ] as CFDictionary), !Task.isCancelled else { return nil }
        let thumbnail = BookCoverThumbnail(fileName: fileName, image: image)
        while cost + thumbnail.cost > capacity, let oldest = recency.first {
            recency.removeFirst()
            cost -= cached.removeValue(forKey: oldest)?.cost ?? 0
        }
        if thumbnail.cost <= capacity {
            cached[key] = thumbnail; recency.append(key); cost += thumbnail.cost
        }
        return thumbnail
    }
}

/// "+" on the shelf (2.5.0): the formats of the section it was pressed on,
/// then the system picker limited to the chosen one.
private struct BookImportOptionsView: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// The section "+" was pressed on: 书籍 lists EPUB, PDF, Word and TXT;
    /// 漫画 lists EPUB, PDF, AZW3, MOBI and CBZ, an EPUB or PDF there being
    /// read as a comic.
    @Binding var shelf: LibraryShelfKind
    let isImporting: Bool
    /// The picker's result, with the format and section it was picked for.
    let onImporterResult: (Result<[URL], Error>, LibraryImportChoice, LibraryShelfKind) -> Void
    /// 截图／图片 (2.6.0): the pictures (or folder) picked; the shelf opens
    /// 截图成册 with them once this sheet has gone.
    let onScreenshots: (ScreenshotImportSource) -> Void
    /// 拍照扫描 (2.10.0 R5): the page is opened with the camera or the picked photos.
    let onPhotoScan: (PhotoScanStart) -> Void

    private struct FilePick: Identifiable {
        let id = UUID()
        let contentTypes: [UTType]
    }

    @State private var filePick: FilePick?
    @AppStorage("library.directoryMode") private var lastDirectoryMode = false
    @State private var directoryMode = false
    @State private var showDirectory = false
    @State private var activePick: UUID?
    @State private var didLoadMode = false

    private func chooseFile(compatible: Bool = false) {
        guard !isImporting, filePick == nil, !showDirectory else { return }
        pickProblem = nil
        if directoryMode && !compatible { showDirectory = true; return }
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--jerreader-import-batch-ui-test") {
            do {
                let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
                defer { try? FileManager.default.removeItem(at: root) }
                var picks: [URL] = []
                do {
                    for (name, text) in [("清晨.txt", "朝の風が吹いた。"), ("冒充.epub", "invalid"),
                                         ("清晨副本.txt", "朝の風が吹いた。"), ("黄昏.txt", "夕陽が沈んだ。")] {
                        let source = root.appendingPathComponent(name)
                        try Data(text.utf8).write(to: source)
                        picks.append(try BookDirectoryAccess.copy(root: root, file: source))
                    }
                } catch {
                    picks.forEach(BookDirectoryAccess.removeStagedCopy)
                    throw error
                }
                finishPick(.success(picks))
            } catch { finishPick(.failure(error)) }
            return
        }
        if Self.wrongPickFixture {
            if selectedFormat == .pdf { finishPick(.success([URL(fileURLWithPath: "/tmp/wrong-file.txt")])) }
            return
        }
        #endif
        let types: [UTType] = compatible ? [.data] : selectedFormat.allowedContentTypes(on: shelf)
        if types.isEmpty {
            pickProblem = "系统无法识别此格式，请使用兼容模式。"
            return
        }
        let request = FilePick(contentTypes: types)
        activePick = request.id
        filePick = request
    }
    /// 拍照扫描 sits beside the format buttons on 漫画 but is not a file format
    /// (so it is not in `LibraryShelfPolicy.importChoices`, which both apps check).
    @State private var photoScanSelected = false
    @State private var photoScanItems: [PhotosPickerItem] = []
    @State private var selectedFormat: LibraryImportChoice = .all
    @State private var photoItems: [PhotosPickerItem] = []
    @State private var screenshotPickerMode: ScreenshotPickerMode?
    /// 2.10.0 R2 (R1-导入-1): why the last pick was not taken ("这不是 PDF
    /// 文件，请重新选择。"); the page stays open until a good one is picked.
    @State private var pickProblem: String?
    @State private var pendingDirectoryFile: URL?

    /// What the picker handed back. A file whose name is not of the chosen
    /// format keeps this page open and says why, so the next pick is one tap
    /// away (as on Android); anything else ends the page as it always did.
    private func finishPick(_ result: Result<[URL], Error>, fromDirectory: Bool = false) {
        guard case let .success(picked) = result else { pickProblem = "无法读取文件，请重选。"; return }
        guard !picked.isEmpty else { return }
        if picked.count == 1, let url = picked.first,
           !LibraryShelfPolicy.accepts(fileName: url.lastPathComponent, choice: selectedFormat, on: shelf) {
            BookDirectoryAccess.removeStagedCopy(url)
            pickProblem = LibraryShelfPolicy.wrongFileMessage(selectedFormat, on: shelf)
            return
        }
        lastDirectoryMode = fromDirectory
        onImporterResult(result, selectedFormat, shelf)
    }

#if DEBUG
    /// UI tests cannot drive the system picker: with this argument 选择文件
    /// answers at once with a file of the wrong kind.
    private static let wrongPickFixture = ProcessInfo.processInfo.arguments
        .contains("--jerreader-import-wrong-pick-ui-test")
#endif

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Picker("导入类别", selection: $shelf) {
                        ForEach(LibraryShelfKind.allCases) { kind in Text(kind.title).tag(kind) }
                    }.pickerStyle(.segmented)
                        .onChange(of: shelf) {
                            selectedFormat = .all
                            photoScanSelected = false
                            pickProblem = nil
                        }
                    VStack(alignment: .leading, spacing: 7) {
                        Text(shelf == .books ? "选择文档的传输方式" : "选择漫画的传输方式")
                            .font(.title2.weight(.bold))
                        Text(
                            shelf == .books
                                ? "所有方式都只会将书籍复制或转换到Jerreader的本地空间，不会自动上传。"
                                : "所有方式都只会将漫画复制或转换到Jerreader的本地空间，不会自动上传。"
                        )
                        .font(.subheadline)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                        .fixedSize(horizontal: false, vertical: true)
                    }

                    VStack(alignment: .leading, spacing: 10) {
                        Picker("选择方式", selection: $directoryMode) {
                            Text("系统文件").tag(false)
                            Text("只看指定格式").tag(true)
                        }.jerreaderAdaptivePicker()
                        Text("先选择文件格式")
                            .font(.headline)
                        Text("选到不支持的文件时会提示，不会导入。")
                            .font(.caption)
                            .foregroundStyle(JerreaderTheme.secondaryText)
                        if !directoryMode && !photoScanSelected && selectedFormat != .screenshots {
                            Text("可多选文件。多选时逐本导入，完成后显示结果，不自动打开。")
                                .font(.caption)
                                .foregroundStyle(JerreaderTheme.secondaryText)
                        }
                        if let pickProblem {
                            Text(pickProblem)
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(JerreaderTheme.vermilion)
                                .fixedSize(horizontal: false, vertical: true)
                                .accessibilityIdentifier("import-pick-problem")
                        }

                        LazyVGrid(
                            columns: Array(repeating: GridItem(.flexible()), count: typeSize.isAccessibilitySize ? 1 : 3),
                            spacing: 10
                        ) {
                            ForEach(LibraryShelfPolicy.importChoices(for: shelf)) { format in
                                Button {
                                    pickProblem = nil
                                    withAnimation(reduceMotion ? nil : JerreaderMotion.stateChange) {
                                        selectedFormat = format
                                        photoScanSelected = false
                                    }
                                    if format != .all && format != .screenshots { chooseFile() }
                                } label: {
                                    VStack(spacing: 7) {
                                        JerreaderSymbol(name: format.icon, size: 20)
                                        Text(format.title)
                                            .font(.caption.weight(.semibold))
                                    }
                                    .foregroundStyle(
                                        isChosen(format) ? JerreaderTheme.onPrimaryAction : JerreaderTheme.accent
                                    )
                                    .frame(maxWidth: .infinity)
                                    .frame(minHeight: 66)
                                    .background(
                                        isChosen(format)
                                            ? JerreaderTheme.accent
                                            : JerreaderTheme.accentFill,
                                        in: RoundedRectangle(cornerRadius: 13)
                                    )
                                }
                                .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.97))
                                .accessibilityLabel("只选 \(format.accessibilityTitle(on: shelf))")
                                .accessibilityAddTraits(isChosen(format) ? .isSelected : [])
                            }
                            if shelf == .comics {
                                photoScanCell
                            }
                        }
                    }
                    .jerreaderPaperCard(padding: 16)

                    if photoScanSelected {
                        photoScanMethods
                    } else if selectedFormat == .screenshots {
                        screenshotMethods
                    } else {
                        fileMethods
                    }

                    JerreaderLabel(
                        title: photoScanSelected
                            ? "照片在本机处理，生成漫画后即删。打开“云端看图辅助”后，自动找边拿不准的照片才会发缩小图给你配置的看图模型。"
                            : selectedFormat == .screenshots
                                ? ScreenshotComicMarker.importFootnote
                                : JerreaderFormatCopy.importFootnote(for: shelf),
                        icon: "INFO",
                        size: 13
                    )
                        .font(.caption)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.horizontal, JerreaderTheme.pagePadding)
                .padding(.top, 10)
                .padding(.bottom, 28)
            }
            .background(JerreaderTheme.canvas)
            .navigationTitle(shelf.importTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
            }
        }
        .tint(JerreaderTheme.accent)
        // Deliberately not `.fileImporter`: that hands back an in-place
        // security-scoped URL to the user's own file. Merely opening such a URL
        // makes iCloud Drive and other file providers materialise the item and
        // stamp it with a fresh modification date, which is why importing used
        // to "touch" the books sitting in Files. `asCopy: true` makes iOS
        // produce the copy itself, so the original is never opened by this app.
        .onAppear {
            if !didLoadMode { directoryMode = lastDirectoryMode; didLoadMode = true }
        }
        .sheet(isPresented: $showDirectory, onDismiss: {
            guard let url = pendingDirectoryFile else { return }
            pendingDirectoryFile = nil
            finishPick(.success([url]), fromDirectory: true)
        }) {
            BookDirectoryBrowser(shelf: shelf, format: $selectedFormat) { url in
                pendingDirectoryFile = url
                showDirectory = false
            }
        }
        .sheet(item: $filePick) { request in
            CopyingDocumentPicker(contentTypes: request.contentTypes, multiple: true) { result in
                // The system can dismiss its sheet before delivering the copied URLs.
                // Only a new request or this request's own callback retires its ID.
                guard activePick == request.id else { return }
                activePick = nil
                filePick = nil
                finishPick(result)
            }
            .ignoresSafeArea()
        }
        // 截图／图片 from “文件”: pictures (copied by the system) or a folder.
        .sheet(item: $screenshotPickerMode) { mode in
            ScreenshotDocumentPicker(mode: mode.pickerMode) { urls in
                screenshotPickerMode = nil
                guard !urls.isEmpty else { return }
                switch mode {
                case .pictures:
                    onScreenshots(.files(urls))
                case .folder:
                    if let folder = urls.first {
                        onScreenshots(.folder(folder))
                    }
                }
            }
            .ignoresSafeArea()
        }
        .onChange(of: photoItems) { _, items in
            guard !items.isEmpty else { return }
            photoItems = []
            onScreenshots(.photos(items))
        }
        .onChange(of: photoScanItems) { _, items in
            guard !items.isEmpty else { return }
            photoScanItems = []
            onPhotoScan(.library(items))
        }
    }

    private func isChosen(_ format: LibraryImportChoice) -> Bool {
        !photoScanSelected && selectedFormat == format
    }

    /// 拍照扫描 (2.10.0 R5), beside 截图／图片 in the format grid.
    private var photoScanCell: some View {
        Button {
            pickProblem = nil
            withAnimation(reduceMotion ? nil : JerreaderMotion.stateChange) {
                photoScanSelected = true
            }
        } label: {
            VStack(spacing: 7) {
                JerreaderSymbol(name: "camera", size: 20)
                Text("拍照扫描")
                    .font(.caption.weight(.semibold))
            }
            .foregroundStyle(photoScanSelected ? JerreaderTheme.onPrimaryAction : JerreaderTheme.accent)
            .frame(maxWidth: .infinity)
            .frame(minHeight: 66)
            .background(
                photoScanSelected ? JerreaderTheme.accent : JerreaderTheme.accentFill,
                in: RoundedRectangle(cornerRadius: 13)
            )
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.97))
        .accessibilityLabel("拍照扫描")
        .accessibilityAddTraits(photoScanSelected ? .isSelected : [])
        .accessibilityIdentifier("import.photoScan")
    }

    /// 拍照扫描: the system camera (when the device has one) or several photos
    /// from the library (no permission asked), then the 校对照片 page.
    @ViewBuilder
    private var photoScanMethods: some View {
        if PhotoScanLimits.cameraAvailable {
            Button {
                onPhotoScan(.camera)
            } label: {
                TransferMethodCard(
                    title: "拍照",
                    description: "用系统相机一张张拍书页，拍完回到校对页，可以继续拍。",
                    icon: "camera",
                    showsDisclosure: true
                )
            }
            .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
            .disabled(isImporting)
            .accessibilityIdentifier("photoScan.source.camera")
        }
        PhotosPicker(
            selection: $photoScanItems,
            maxSelectionCount: PhotoScanLimits.maximumPhotos,
            selectionBehavior: .ordered,
            matching: .images,
            preferredItemEncoding: .current
        ) {
            TransferMethodCard(
                title: "从相册选择",
                description: "一次选最多 \(PhotoScanLimits.maximumPhotos) 张书页照片，自动找出页面并矫正。不需要相册权限，不会改动原照片。",
                icon: "photo.on.rectangle",
                showsDisclosure: true
            )
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
        .disabled(isImporting)
        .accessibilityIdentifier("photoScan.source.library")
    }

    /// 截图／图片 (2.6.0): the photo picker (no photo library permission),
    /// pictures from “文件”, or a whole folder.
    @ViewBuilder
    private var screenshotMethods: some View {
        PhotosPicker(
            selection: $photoItems,
            maxSelectionCount: ScreenshotComicImportModel.maximumPictures,
            selectionBehavior: .ordered,
            matching: .images,
            preferredItemEncoding: .current
        ) {
            TransferMethodCard(
                title: "从相册选择截图",
                description: "用系统照片选择器一次选多张，不需要相册权限。Jerreader只读取所选图片，不会改动原图。",
                icon: "PHOTO_FILLED",
                showsDisclosure: true
            )
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
        .disabled(isImporting)
        .accessibilityIdentifier("screenshot-source-photos")

        Button {
            #if DEBUG && targetEnvironment(simulator)
            if let url = U6ShotsSeed.brokenPicture {
                onScreenshots(.files([url]))
                return
            }
            #endif
            screenshotPickerMode = .pictures
        } label: {
            TransferMethodCard(
                title: "从文件选择图片",
                description: "从“文件”、iCloud Drive、下载目录或云盘里一次选多张 PNG、JPEG 等图片。",
                icon: "FOLDER",
                showsDisclosure: true
            )
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
        .disabled(isImporting)
        .accessibilityIdentifier("screenshot-source-files")

        Button {
            screenshotPickerMode = .folder
        } label: {
            TransferMethodCard(
                title: "选择整个文件夹",
                description: "收下文件夹里的全部图片，按文件名排好。只读取，不会改动文件夹里的文件。",
                icon: "FOLDER",
                showsDisclosure: true
            )
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
        .disabled(isImporting)
        .accessibilityIdentifier("screenshot-source-folder")
    }

    @ViewBuilder
    private var fileMethods: some View {
        Button { chooseFile() } label: {
            TransferMethodCard(
                title: directoryMode ? "浏览文件夹" : "选择\(selectedFormat.filePickerTitle(on: shelf))",
                description: directoryMode
                    ? "选择并授权一个文件夹，按格式查找文件。可以包含子文件夹，选中的文件会复制到本机。"
                    : "从“文件”、iCloud Drive、下载目录或外接存储中选择。系统会交给Jerreader一个只读副本，不会直接打开或写回原文件；当前支持\(selectedFormat.filePickerDescription(on: shelf))；选到不支持的文件时会提示，不会导入。",
                icon: "FOLDER",
                showsDisclosure: true
            )
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.985))
        .disabled(isImporting)

        Button { chooseFile(compatible: true) } label: {
            TransferMethodCard(title: "兼容模式", description: "包含类型未知的文件，导入前仍会检查格式及内容。",
                               icon: "FOLDER", showsDisclosure: true)
        }.buttonStyle(.plain)
        TransferMethodCard(
            title: "其他 App 与隔空投送",
            description: "在微信、Safari、邮件或 AirDrop 收到支持的文档后，选择“用Jerreader打开”即可导入。",
            icon: "DOWNLOAD"
        )

        TransferMethodCard(
            title: "电脑文件共享",
            description: "用 Mac 的 Finder 或 Windows Apple Devices 将文档复制到Jerreader，然后在上方从“文件”里选择它。",
            icon: "EXTERNAL_DRIVE"
        )
    }
}

/// Which “文件” picker 截图／图片 shows (2.6.0).
private enum ScreenshotPickerMode: String, Identifiable {
    case pictures
    case folder

    var id: Self { self }

    var pickerMode: ScreenshotDocumentPicker.Mode {
        self == .pictures ? .pictures : .folder
    }
}

/// `UIDocumentPickerViewController` in copy mode.
///
/// The picker returns a URL inside the app's own temporary directory, so the
/// import path needs no security-scoped access and the user's original file is
/// never read, coordinated, or materialised by this app.
private struct CopyingDocumentPicker: UIViewControllerRepresentable {
    let contentTypes: [UTType]
    var multiple = false
    let onResult: (Result<[URL], Error>) -> Void

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(
            forOpeningContentTypes: contentTypes,
            asCopy: true
        )
        picker.allowsMultipleSelection = multiple
        picker.shouldShowFileExtensions = true
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(
        _ uiViewController: UIDocumentPickerViewController,
        context: Context
    ) {
        context.coordinator.onResult = onResult
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(onResult: onResult)
    }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        var onResult: (Result<[URL], Error>) -> Void
        private var didFinish = false

        init(onResult: @escaping (Result<[URL], Error>) -> Void) {
            self.onResult = onResult
        }

        func documentPicker(
            _ controller: UIDocumentPickerViewController,
            didPickDocumentsAt urls: [URL]
        ) {
            guard !didFinish else { return }
            didFinish = true
            onResult(.success(urls))
        }

        func documentPickerWasCancelled(
            _ controller: UIDocumentPickerViewController
        ) {
            guard !didFinish else { return }
            didFinish = true
            // Matches `.fileImporter`, which reports nothing on cancellation.
            onResult(.success([]))
        }
    }
}

private struct TransferMethodCard: View {
    let title: String
    let description: String
    /// A key from the shared icon library, so Android draws the same glyph.
    let icon: String
    var showsDisclosure = false

    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            JerreaderSymbol(name: icon, size: 22)
                .foregroundStyle(JerreaderTheme.accent)
                .frame(width: 44, height: 44)
                .background(
                    JerreaderTheme.accentFill,
                    in: RoundedRectangle(cornerRadius: 13, style: .continuous)
                )

            VStack(alignment: .leading, spacing: 5) {
                Text(title)
                    .font(.headline)
                    .foregroundStyle(JerreaderTheme.text)
                Text(description)
                    .font(.subheadline)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if showsDisclosure {
                JerreaderSymbol(name: "chevron.right", size: 13)
                    .font(.caption.weight(.bold))
                    .foregroundStyle(.tertiary)
                    .padding(.top, 15)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .jerreaderPaperCard(padding: 16)
        .contentShape(Rectangle())
    }
}

private enum LibrarySortOrder: String, CaseIterable, Identifiable, Sendable {
    case recent
    case title
    case author

    var id: Self { self }

    var title: String {
        switch self {
        case .recent: "最近"
        case .title: "书名"
        case .author: "作者"
        }
    }
}

/// How the import sheet draws a format and what the system picker lets
/// through for it (2.5.0). The rules both apps share are in
/// `LibraryShelfPolicy`.
private extension LibraryImportChoice {
    /// Shared icon keys; the Android import sheet uses the same ones.
    var icon: String {
        switch self {
        case .all: return "GRID"
        case .epub: return "BOOKS"
        case .pdf: return "DOC_PDF"
        case .docx: return "DOC_WORD"
        case .txt: return "DOC_PLAIN"
        case .azw3, .mobi: return "BOOK_CLOSED"
        case .cbz: return "PHOTO_FILLED"
        case .screenshots: return "PHOTO"
        }
    }

    /// AZW3, MOBI and CBZ are declared in Info.plist, so the picker greys
    /// out every other file.
    func allowedContentTypes(on shelf: LibraryShelfKind) -> [UTType] {
        switch self {
        case .all:
            return LibraryShelfPolicy.importChoices(for: shelf)
                .filter(\.isInAll)
                .flatMap { $0.allowedContentTypes(on: shelf) }
        case .epub:
            return [UTType(filenameExtension: "epub", conformingTo: .data)].compactMap { $0 }
        case .pdf:
            return [.pdf]
        case .docx:
            return [UTType(filenameExtension: "docx", conformingTo: .data)].compactMap { $0 }
        case .txt:
            return [.plainText]
        case .azw3, .mobi, .cbz:
            return [UTType(filenameExtension: rawValue, conformingTo: .data)].compactMap { $0 }
        case .screenshots:
            return [.image]
        }
    }

    func filePickerTitle(on shelf: LibraryShelfKind) -> String {
        switch self {
        case .all: return shelf == .books ? "文档" : "漫画文件"
        default: return " \(title) 文件"
        }
    }

    func filePickerDescription(on shelf: LibraryShelfKind) -> String {
        switch self {
        case .all:
            return shelf == .books
                ? "EPUB、PDF、DOCX 或 TXT 文件"
                : "AZW3、MOBI、CBZ，或一页一张图的 EPUB、PDF"
        case .epub, .pdf:
            return shelf == .comics ? "\(title) 漫画" : "\(title) 文件"
        default:
            return "\(title) 文件"
        }
    }

    func accessibilityTitle(on shelf: LibraryShelfKind) -> String {
        if self == .screenshots { return "截图或图片" }
        guard self == .all else { return "\(title) 文件" }
        return shelf == .books ? "支持的全部格式" : "支持的全部漫画格式"
    }
}

private struct LibraryAlert: Identifiable {
    let id = UUID()
    let title: String
    let message: String
}

/// One showing of the shelf's bottom notice (2.5.0); the same words twice in
/// a row are two showings.
private struct LibraryShelfToast: Identifiable, Equatable {
    let id = UUID()
    let text: String
}

#if DEBUG
/// UI automation starts on 书籍 whatever section the run before it left the
/// shelf on (2.5.0). Compiled out of Release builds.
@MainActor
private enum LibraryShelfUITestDefaults {
    private static var didReset = false

    static func resetIfTesting() {
        guard !didReset else { return }
        didReset = true
        let isUITest = ProcessInfo.processInfo.arguments.contains { argument in
            argument.hasPrefix("--jerreader-")
                && (argument.hasSuffix("-ui-test") || argument.hasSuffix("-ui-fixture"))
        }
        guard isUITest else { return }
        UserDefaults.standard.removeObject(forKey: LibraryShelfKind.storageKey)
    }
}
#endif

private extension String {
    var nilIfEmpty: String? {
        let normalized = trimmingCharacters(in: .whitespacesAndNewlines)
        return normalized.isEmpty ? nil : normalized
    }
}

#if DEBUG
/// Original text written for UI automation; several sentences per paragraph so
/// sentence and paragraph translation can be told apart.
private enum SampleBookUITestText {
    static let body = """
    第一章　朝の図書館
    春の朝、ミナは駅前の小さな図書館へ向かった。空は薄い青で、風はまだ少し冷たかった。彼女は鞄の中の古いノートを何度も確かめた。
    図書館の扉を開けると、紙の匂いがふわりと広がった。受付の田中さんは「おはよう、今日も早いね」と笑った。ミナは小さく頭を下げて、窓際の席に座った。
    机の上には、昨日読みかけた本が置いてあった。表紙は色あせていたが、文字ははっきりと読めた。彼女はしおりを外して、続きのページを開いた。
    その本には、海の向こうの町の話が書かれていた。町の人々は毎朝パンを焼き、夕方には港で歌を歌った。ミナはいつかその町を訪ねてみたいと思った。
    昼が近づくと、館内は少しずつにぎやかになった。子どもたちは絵本の棚の前に座り込み、大人たちは新聞を広げた。ミナはノートに気になった言葉を書き写した。
    「この言葉はどういう意味だろう」と彼女はつぶやいた。辞書を引くと、思っていたより深い意味があった。彼女は鉛筆で丁寧に説明を書き加えた。
    午後になると、外では雨が降り始めた。窓ガラスを伝う水の筋が、ゆっくりと形を変えていった。ミナは雨の音を聞きながら、静かにページをめくった。
    第二章　雨の午後
    雨はなかなか止まなかった。田中さんは温かいお茶を入れて、ミナの机にそっと置いた。「無理をしないでね」と言われ、彼女は少し照れくさそうに笑った。
    本の中では、主人公が古い地図を見つけていた。地図には、誰も知らない小道が細い線で描かれていた。ミナは息をのんで、次の行を読み進めた。
    夕方、雨はようやく上がった。雲の切れ間から、やわらかな光が差し込んだ。ミナはノートを閉じて、明日もここに来ようと決めた。
    帰り道、水たまりに空が映っていた。彼女は一歩ずつ確かめるように歩いた。家に着くころには、町の灯りが一つ、また一つとともり始めた。
    """
}
#endif

/// Each file commits independently. Keep a local fingerprint set because SwiftData's
/// shelf query need not have refreshed by the time the next file is checked.
struct PublicationBatchResult {
    private(set) var imported = 0
    private(set) var duplicates = 0
    private(set) var failed = 0
    private(set) var firstIssue: String?

    var message: String {
        let counts = "成功 \(imported) 本，重复 \(duplicates) 本，失败 \(failed) 本。"
        return counts + (firstIssue.map { "\n" + $0 } ?? "")
    }

    private mutating func failure(_ index: Int, _ url: URL, _ reason: String) {
        failed += 1
        guard firstIssue == nil else { return }
        let leaf = url.lastPathComponent.components(separatedBy: "\\").last ?? ""
        let name = leaf.components(separatedBy: .controlCharacters).joined().trimmingCharacters(in: .whitespacesAndNewlines)
        let label = name.count > 48 ? "\(name.prefix(30))…\(name.suffix(17))" : name
        let detail = label.isEmpty ? "" : "（\(label)）"
        firstIssue = "第 \(index + 1) 项未导入\(detail)，" + reason
    }

    @MainActor
    static func run(
        _ urls: [URL], choice: LibraryImportChoice, shelf: LibraryShelfKind,
        existing: Set<String>, save: (URL, Set<String>) async throws -> String
    ) async -> PublicationBatchResult {
        var summary = PublicationBatchResult()
        var known = existing
        defer { urls.forEach(BookDirectoryAccess.removeStagedCopy) }
        for (index, url) in urls.enumerated() {
            guard !Task.isCancelled else { break }
            guard LibraryShelfPolicy.accepts(fileName: url.lastPathComponent, choice: choice, on: shelf) else {
                summary.failure(index, url, LibraryShelfPolicy.wrongFileMessage(choice, on: shelf))
                continue
            }
            do {
                let fingerprint = try await save(url, known)
                known.insert(fingerprint)
                summary.imported += 1
            } catch is DuplicateBookImportError {
                summary.duplicates += 1
            } catch is ComicEPUBUnsupportedLayoutError {
                summary.failure(index, url, "请单独选择并用原版打开。")
            } catch is CancellationError {
                if Task.isCancelled { break }
                summary.failure(index, url, "读取中断，请重试。")
            } catch {
                summary.failure(index, url, (error as? BookImportError)?.errorDescription ?? "请检查文件和读取权限。")
            }
        }
        return summary
    }
}

/// Only enumerates metadata. The selected file is coordinated and copied while the tree grant is held.
enum BookDirectoryAccess {
    /// The original-layout alert may outlive the first import attempt. Retain
    /// the temporary copy until the alert is dismissed or its retry finishes.
    final class PickedFile: Sendable {
        let url: URL
        init(_ url: URL) { self.url = url }
        deinit { BookDirectoryAccess.removeStagedCopy(url) }
    }

    struct Entry: Identifiable, Sendable {
        let url: URL
        let folder: Bool
        let path: String
        var id: URL { url }
    }

    static func list(root: URL, folder: URL, format: LibraryImportChoice, shelf: LibraryShelfKind, recursive: Bool) throws -> [Entry] {
        try scan(root: root, folder: folder, format: format, shelf: shelf, recursive: recursive).entries
    }

    struct Listing: Sendable {
        let entries: [Entry]
        let limited: Bool
    }

    static func scan(root: URL, folder: URL, format: LibraryImportChoice, shelf: LibraryShelfKind,
                     recursive: Bool, limit: Int = 2000) throws -> Listing {
        let scoped = root.startAccessingSecurityScopedResource()
        defer { if scoped { root.stopAccessingSecurityScopedResource() } }
        let manager = FileManager.default
        let base = root.resolvingSymlinksInPath().standardizedFileURL.path
        let current = folder.resolvingSymlinksInPath().standardizedFileURL.path
        guard current == base || current.hasPrefix(base + "/") else { throw CocoaError(.fileReadNoPermission) }
        var result: [Entry] = []
        var limited = false
        var pending = [(folder, 0)]
        var seen = 0
        let keys: Set<URLResourceKey> = [.isDirectoryKey, .isSymbolicLinkKey, .isRegularFileKey]
        walk: while let (dir, depth) = pending.popLast() {
            let children = try manager.contentsOfDirectory(at: dir, includingPropertiesForKeys: Array(keys),
                                                            options: [.skipsHiddenFiles, .skipsPackageDescendants])
            for child in children {
                try Task.checkCancellation()
                seen += 1
                if seen > 50_000 { limited = true; break walk }
                if child.lastPathComponent.hasPrefix("~$") || child.lastPathComponent.hasSuffix("~") { continue }
                let properties = try child.resourceValues(forKeys: keys)
                if properties.isSymbolicLink == true { continue }
                let isDir = properties.isDirectory == true
                if isDir && recursive {
                    if depth < 6 { pending.append((child, depth + 1)) } else { limited = true }
                }
                if isDir ? depth == 0 : (properties.isRegularFile == true && LibraryShelfPolicy.accepts(
                    fileName: child.lastPathComponent, choice: format, on: shelf)) {
                    if result.count >= limit { limited = true; break walk }
                    result.append(Entry(url: child, folder: isDir, path: String(child.path.dropFirst(folder.path.count + 1))))
                }
            }
        }
        return Listing(entries: result.sorted {
            $0.folder != $1.folder ? $0.folder : $0.path.localizedStandardCompare($1.path) == .orderedAscending
        }, limited: limited)
    }

    private static var staging: URL { FileManager.default.temporaryDirectory.appendingPathComponent("JerreaderDirectoryCopies", isDirectory: true) }

    static func removeStagedCopy(_ url: URL) {
        let parent = url.deletingLastPathComponent()
        guard parent.deletingLastPathComponent().standardizedFileURL == staging.standardizedFileURL,
              UUID(uuidString: parent.lastPathComponent) != nil else { return }
        try? FileManager.default.removeItem(at: parent)
    }

    static func copy(root: URL, file: URL) throws -> URL {
        let scoped = root.startAccessingSecurityScopedResource()
        defer { if scoped { root.stopAccessingSecurityScopedResource() } }
        let manager = FileManager.default
        let resolved = file.resolvingSymlinksInPath().standardizedFileURL
        guard resolved.path.hasPrefix(root.resolvingSymlinksInPath().standardizedFileURL.path + "/"),
              try resolved.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true
        else { throw CocoaError(.fileReadNoPermission) }
        let dir = staging.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try manager.createDirectory(at: dir, withIntermediateDirectories: true)
        let target = dir.appendingPathComponent(file.lastPathComponent)
        var coordination: NSError?
        var failure: Error?
        NSFileCoordinator().coordinate(readingItemAt: file, options: .withoutChanges, error: &coordination) { source in
            do {
                try manager.copyItem(at: source, to: target)
                guard (try target.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0) > 0 else { throw CocoaError(.fileReadCorruptFile) }
            } catch { failure = error }
        }
        if let error = failure ?? coordination { removeStagedCopy(target); throw error }
        return target
    }
}

private struct BookDirectoryBrowser: View {
    let shelf: LibraryShelfKind
    @Binding var format: LibraryImportChoice
    let onPick: (URL) -> Void
    @Environment(\.dismiss) private var dismiss
    @AppStorage("library.authorizedDirectory") private var bookmark = Data()
    @State private var root: URL?
    @State private var folder: URL?
    @State private var limited = false
    @State private var entries: [BookDirectoryAccess.Entry] = []
    @State private var recursive = false
    @State private var picking = false
    @State private var failure: String?
    @State private var busy = false
    @State private var generation = UUID()
    @State private var worker: Task<Void, Never>?

    var body: some View {
        NavigationStack {
            List {
                let forgets = !bookmark.isEmpty || root != nil
                Section {
                    Picker("格式", selection: $format) {
                        ForEach(LibraryShelfPolicy.importChoices(for: shelf).filter { $0 != .screenshots }) {
                            Text($0.title).tag($0)
                        }
                    }
                    .listRowBackground(StoreGroupPanel(top: true, bottom: false))
                    Group {
                        Toggle("包含子文件夹", isOn: $recursive)
                        if let folder {
                            Text(folder.pathComponents.suffix(from: max(0, (root?.pathComponents.count ?? 1) - 1)).joined(separator: " / "))
                            if folder != root { Button("上一级") { self.folder = folder.deletingLastPathComponent(); refresh() } }
                        }
                    }
                    .listRowBackground(StoreGroupPanel(top: false, bottom: false))
                    Button(root == nil ? "选择文件夹" : "换文件夹") { picking = true }
                        .listRowBackground(StoreGroupPanel(top: false, bottom: !forgets))
                    if forgets {
                        Button("忘记授权", role: .destructive) {
                            bookmark = Data(); root = nil; folder = nil; refresh()
                        }
                        .listRowBackground(StoreGroupPanel(top: false, bottom: true))
                    }
                }
                .listSectionSeparator(.hidden)
                if busy { Section { ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear) }.listSectionSeparator(.hidden) }
                if let failure {
                    Section {
                        Text(failure).foregroundStyle(JerreaderTheme.vermilion)
                            .listRowBackground(StoreGroupPanel(top: true, bottom: false))
                        Button("重试") { refresh() }.listRowBackground(StoreGroupPanel(top: false, bottom: true))
                    }
                    .listSectionSeparator(.hidden)
                }
                if limited { note("已达到扫描上限。可从以下结果选择，或打开子文件夹继续查找。") }
                if !busy && failure == nil && entries.isEmpty && root != nil { note("这里没有所选格式的文件") }
                if !entries.isEmpty {
                    Section {
                        // Rows stay lazy: a folder can hold thousands of files.
                        ForEach(entries) { entry in
                            Button {
                                if entry.folder { folder = entry.url; refresh() } else { select(entry.url) }
                            } label: {
                                Label(entry.path, systemImage: entry.folder ? "folder" : "doc")
                            }.disabled(busy)
                                .listRowBackground(StoreGroupPanel(
                                    top: entry.id == entries.first?.id, bottom: entry.id == entries.last?.id
                                ))
                        }
                    }
                    .listSectionSeparator(.hidden)
                }
            }
            .listStyle(.grouped)
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .settingsList(flat: true)
            .navigationTitle("只看指定格式")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }
        .onChange(of: format) { _, _ in refresh() }
        .onChange(of: recursive) { _, _ in refresh() }
        .onDisappear { generation = UUID(); worker?.cancel() }
        .task {
            guard root == nil else { return }
            var stale = false
            if !bookmark.isEmpty, let url = try? URL(resolvingBookmarkData: bookmark, options: [.withoutUI],
                                                      relativeTo: nil, bookmarkDataIsStale: &stale), !stale {
                root = url; folder = url; refresh()
            } else if !bookmark.isEmpty {
                failure = "原文件夹授权已失效，请重新选择文件夹。"
            } else { picking = true }
        }
        .fileImporter(isPresented: $picking, allowedContentTypes: [.folder]) { result in
            guard let url = try? result.get() else { return }
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            bookmark = (try? url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)) ?? Data()
            root = url; folder = url; refresh()
        }
    }

    private func note(_ text: String) -> some View {
        Section { Text(text).listRowBackground(StoreGroupPanel(top: true, bottom: true)) }.listSectionSeparator(.hidden)
    }

    private func refresh() {
        generation = UUID(); worker?.cancel(); busy = false; entries = []; limited = false; failure = nil
        guard let root, let folder else { return }
        let token = generation, choice = format, kind = shelf, deep = recursive
        busy = true
        worker = Task {
            let listing = Task.detached(priority: .userInitiated) {
                try BookDirectoryAccess.scan(root: root, folder: folder, format: choice, shelf: kind, recursive: deep)
            }
            let result = await withTaskCancellationHandler(operation: { await listing.result }, onCancel: { listing.cancel() })
            guard generation == token else { return }
            busy = false
            switch result {
            case .success(let listing):
                entries = listing.entries
                limited = listing.limited
            case .failure: failure = "没有读取权限或目录暂不可用，请重新选择文件夹。"
            }
        }
    }

    private func select(_ file: URL) {
        guard let root, !busy else { return }
        let token = UUID()
        generation = token; busy = true; failure = nil
        worker = Task {
            let result = await Task.detached(priority: .userInitiated) { try BookDirectoryAccess.copy(root: root, file: file) }.result
            guard generation == token else {
                if case let .success(url) = result { BookDirectoryAccess.removeStagedCopy(url) }
                return
            }
            busy = false
            switch result {
            case .success(let url): onPick(url)
            case .failure: failure = "文件为空、未下载或读取权限已失效，请重选或使用系统文件。"
            }
        }
    }
}
