import SwiftData
import SwiftUI
import UniformTypeIdentifiers

/// 学习 › 词句本 (SPEC §7.2): 词语｜句子与台词｜语法, a shelf strip of books,
/// a status bar and one filter menu.
struct VocabularyView: View {
    @ObservedObject var translationSettings: TranslationSettingsStore

    private enum Segment: String, CaseIterable, Identifiable {
        case words = "词语"
        case sentences = "句子与台词"
        case grammar = "语法"
        case notes = "笔记"

        var id: Self { self }
    }

    @Environment(\.storeReducedMotion) private var reduceMotion
    @Environment(\.modelContext) private var modelContext
    @Query(sort: \BookRecord.title) private var books: [BookRecord]

    @State private var data = NotebookData()
    @State private var paperOffset: CGFloat = 0
    @Environment(\.phoneDockInset) private var dockInset
    @State private var shelfOverflows = false
    @State private var previousFilter: String?
    @Environment(\.dynamicTypeSize) private var sizeCategory
    private var filterKey: String {
        [bookID?.uuidString ?? "", status?.rawValue ?? "", menuFilter.title, wordLevel ?? "",
         String(describing: wordSource), String(describing: sentenceSource)].joined(separator: "|")
    }
    @State private var segment: Segment = .words
    @State private var bookID: UUID?
    @State private var status: VocabularyStatus?
    @State private var menuFilter: NotebookWordMenuFilter = .none
    @State private var wordLevel: String?
    @State private var wordSource: NotebookWordSource = .all
    /// The list's level of each collected word, and the words 整理 put in (for the 级别 and 来源 filters).
    @State private var levelByKey: [String: String] = [:]
    @State private var checkedLevelKeys: Set<String> = []
    @State private var organisedKeys: Set<String> = []
    @State private var isConfirmingKnowAll = false
    @State private var sentenceSource: NotebookSentenceSource = .all
    @State private var searchText = ""
    @State private var canPracticeBook = false
    @State private var alert: LearningAlert?
    @State private var isConfirmingClear = false
    @State private var exportDocument: LearningExportDocument?
    @State private var exportFormat: LearningExportFormat = .csv
    @State private var isExporting = false
    @State private var reader: LearningReaderRequest?
    /// Open only just after the page appears; see `LearningStagger`.
    @State private var staggerActive = true

    private var shelfIDs: Set<UUID> { Set(books.map(\.id)) }
    private var selectedEntry: NotebookShelfEntry? { data.shelf.first { $0.bookID == bookID } }

    private var wordQuery: NotebookWordQuery {
        NotebookWordQuery(
            bookID: bookID, status: status, menu: menuFilter, search: searchText, level: wordLevel, source: wordSource
        )
    }

    /// The words with the level and 整理 facts the filters read.
    private var leveledWords: [NotebookWordItem] {
        data.words.map { item in
            var item = item
            item.levelLabel = levelByKey[item.lookupKey]
            item.fromAI = organisedKeys.contains(item.lookupKey)
            return item
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            Picker("词句本", selection: $segment) {
                ForEach(Segment.allCases) { Text($0.rawValue).tag($0) }
            }
            .pickerStyle(.segmented)
            .frame(maxWidth: 720)
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, JerreaderSpacing.xs)
            .padding(.bottom, JerreaderSpacing.xxs)
            .accessibilityIdentifier("notebook-segments")

            switch segment {
            case .words: wordsList
            case .sentences: sentencesList
            case .notes: QuizNotesView()
            case .grammar:
                GrammarNotebookView(embedded: true)
            }
        }
        .tint(JerreaderTheme.accent)
        .learningReaderCover($reader)
        .task {
            reload()
            try? await Task.sleep(for: LearningStagger.window)
            staggerActive = false
        }
        .onAppear { reload() }
        .task(id: data.words.map(\.lookupKey)) { await loadLevelFacts() }
        .onReceive(NotificationCenter.default.publisher(for: .learningDataChanged)) { _ in reload() }
        .onChange(of: bookID) { _, _ in refreshPractice() }
        .task(id: filterKey) {
            defer { previousFilter = filterKey }
            guard previousFilter != nil, !reduceMotion else { paperOffset = 0; return }
            withAnimation(.timingCurve(0.5, 0, 0.9, 0.5, duration: 0.17)) { paperOffset = -76 }
            try? await Task.sleep(for: .milliseconds(170))
            guard !Task.isCancelled else { return }
            withAnimation(.easeOut(duration: 0.38)) { paperOffset = 0 }
        }
        .onChange(of: segment) { _, _ in searchText = "" }
        .alert(item: $alert) { item in
            Alert(title: Text(item.title), message: Text(item.message), dismissButton: .default(Text("好")))
        }
        .sensoryFeedback(trigger: isConfirmingClear) { old, new in !old && new ? SensoryFeedback.warning : nil }
        .confirmationDialog("这些词都已经认识？", isPresented: $isConfirmingKnowAll, titleVisibility: .visible) {
            Button("标为已掌握", action: markListedWordsKnown)
            Button("取消", role: .cancel) {}
        } message: {
            Text("当前筛选出的 \(NotebookWordFilter.apply(leveledWords, wordQuery).count) 个词会标为“已掌握”，不再进入复习。可以在词条里恢复。")
        }
        .confirmationDialog("清空查词历史？", isPresented: $isConfirmingClear, titleVisibility: .visible) {
            Button("清空历史", role: .destructive, action: clearHistory)
            Button("取消", role: .cancel) {}
        } message: {
            Text("未收藏的记录会被删除；已收藏词条仍会保留在词句本中。")
        }
        .fileExporter(
            isPresented: $isExporting,
            document: exportDocument,
            contentType: exportFormat.contentType,
            defaultFilename: "Jerreader-学习导出.\(exportFormat.fileExtension)"
        ) { result in
            if case let .failure(error) = result, (error as NSError).code != NSUserCancelledError {
                alert = LearningAlert(title: "无法导出", message: "文件没有保存成功，请重新选择位置。")
            }
            exportDocument = nil
        }
    }

    private func reload() {
        data = NotebookDataBuilder.build(in: modelContext)
        if let bookID, !data.shelf.contains(where: { $0.bookID == bookID }) { self.bookID = nil }
        refreshPractice()
    }

    /// 级别 of the collected words (the 整理 item's level, else the bundled lists') and which words 整理 put in.
    private func loadLevelFacts() async {
        let items = (try? modelContext.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.kind == "word" }))) ?? []
        var organised = Set<String>()
        var levels = levelByKey
        for item in items {
            guard let key = item.lookupKey else { continue }
            if item.status == "accepted" { organised.insert(key) }
            if let level = item.level, !level.isEmpty { levels[key] = level; checkedLevelKeys.insert(key) }
        }
        organisedKeys = organised
        for word in data.words where word.isFavorite && !checkedLevelKeys.contains(word.lookupKey) {
            if Task.isCancelled { return }
            guard let record = WordLookupStore.find(key: word.lookupKey, in: modelContext) else { continue }
            let info = await BundledLearningLexicon().wordInfo(language: record.languageRawValue, canonical: record.lemma ?? record.surfaceForm)
            if let level = info.level { levels[word.lookupKey] = level }
            checkedLevelKeys.insert(word.lookupKey)
        }
        levelByKey = levels
    }

    /// 这些我都认识: the listed words (this filter, this book) become 已掌握.
    private func markListedWordsKnown() {
        let keys = NotebookWordFilter.apply(leveledWords, wordQuery).map(\.lookupKey)
        for key in keys {
            guard let word = WordLookupStore.find(key: key, in: modelContext) else { continue }
            try? LearningStore.setMark(WordReviewState.markKnown, for: word, in: modelContext)
        }
        LearningChange.post()
    }

    private func refreshPractice() {
        guard let bookID else { canPracticeBook = false; return }
        canPracticeBook = !LearningStore.reviewSession(bookID: bookID, in: modelContext).isEmpty
    }

    // MARK: 共同的行

    private func controlRow<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        content()
            .frame(maxWidth: .infinity, alignment: .leading)
            .listRowInsets(EdgeInsets(top: 4, leading: JerreaderTheme.pagePadding, bottom: 4, trailing: JerreaderTheme.pagePadding))
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
    }

    private var sheetMargin: CGFloat { JerreaderTheme.pagePadding + 11 }

    private func paperRow<Content: View>(first: Bool = false, last: Bool = false,
                                         @ViewBuilder _ content: () -> Content) -> some View {
        let radius: CGFloat = last ? drawerLook.palette.radii.drawer : 0
        // 原生 has no drawer cabinet above the list, so its first row closes the card.
        let top: CGFloat = first && drawerLook.plain ? drawerLook.palette.radii.drawer : 0
        let shape = UnevenRoundedRectangle(topLeadingRadius: top, bottomLeadingRadius: radius,
                                           bottomTrailingRadius: radius, topTrailingRadius: top)
        return content()
            .frame(maxWidth: .infinity, alignment: .leading)
            .listRowInsets(EdgeInsets(top: 0, leading: sheetMargin + 10, bottom: 0, trailing: sheetMargin + 10))
            .listRowBackground(
                shape.fill(JerreaderTheme.paper)
                    .overlay(alignment: .bottom) {
                        if !last { Rectangle().fill(JerreaderTheme.line).frame(height: 0.5).padding(.horizontal, 10) }
                    }
                    .padding(.horizontal, sheetMargin)
            )
            .listRowSeparator(.hidden)
    }

    /// The book and its cached spine stay identifiable after a filter change.
    @ViewBuilder
    private var shelfStrip: some View {
        let drawers = segment == .words && (menuFilter == .none || menuFilter == .soundEffect)
        if drawerLook.plain {
            // 原生: the four counts in one card; books are chosen from the menu beside search.
            if drawers {
                plainStatusRow(NotebookWordFilter.statusCounts(data.words, bookID: bookID))
                    .listRowInsets(EdgeInsets(top: 4, leading: sheetMargin, bottom: 10, trailing: sheetMargin))
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
            }
        } else if !data.shelf.isEmpty || drawers {
            Group {
                let layout = sizeCategory >= .xxLarge ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 10))
                VStack(spacing: 0) {
                    layout {
                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(alignment: .bottom, spacing: 3) {
                                Button { bookID = nil } label: { NotebookSpine(selected: bookID == nil).padding(.bottom, 10) }
                                    .accessibilityIdentifier("shelf-all")
                                    .accessibilityLabel("全部书籍")
                                ForEach(data.shelf) { entry in
                                    Button { bookID = entry.bookID } label: {
                                        NotebookSpine(
                                            entry: entry,
                                            book: books.first { $0.id == entry.bookID }, selected: bookID == entry.bookID
                                        )
                                    }
                                    .accessibilityIdentifier("shelf-\(entry.title)")
                                    .accessibilityLabel("\(entry.title)，\(entry.count) 条")
                                }
                            }
                            .padding(2)
                        }
                        .frame(height: 136)
                        .onScrollGeometryChange(for: Bool.self) { g in
                            g.visibleRect.maxX + 1 < g.contentSize.width
                        } action: { _, more in shelfOverflows = more }
                        .mask {
                            HStack(spacing: 0) {
                                Color.black
                                if shelfOverflows {
                                    LinearGradient(colors: [.black, .clear], startPoint: .leading, endPoint: .trailing)
                                        .frame(width: 21)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                        .frame(maxWidth: .infinity)
                        if drawers { statusBar(NotebookWordFilter.statusCounts(data.words, bookID: bookID)) }
                    }.padding(.horizontal, 10).padding(.top, 10)
                    StoreShelf().accessibilityHidden(true)
                }.background(StorePanel(kind: .hero))
            }
            .listRowInsets(EdgeInsets(top: 4, leading: JerreaderTheme.pagePadding, bottom: 0, trailing: JerreaderTheme.pagePadding))
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
        }
    }

    private struct NotebookSpine: View {
        var entry: NotebookShelfEntry?
        var book: BookRecord?
        let selected: Bool
        @State private var cached: SpineArt?

        var body: some View {
            VStack(spacing: 0) {
                if let entry {
                    let source = book ?? BookRecord(id: entry.bookID, title: entry.title, author: "",
                                                    localFileName: "", fileFingerprint: entry.bookID.uuidString)
                    let art = cached ?? SpineArt(fingerprint: source.fileFingerprint)
                    let size = SpineArt.size(source.sourceFormat, pages: art.pages, shelf: 110)
                    let slot = ShelfSlot(book: source, art: art, x: 0, width: size.width, height: size.height, face: false)
                    BookBinding(slot: slot, angle: 0)
                        .frame(width: slot.width, height: slot.height)
                        .task(id: book.map { SpineCache.Source($0) }) {
                            guard let book else { cached = nil; return }
                            let loaded = await SpineCache.shared.art(SpineCache.Source(book))
                            if !Task.isCancelled { cached = loaded }
                        }
                    Text("\(entry.count)").font(.caption2.monospacedDigit()).lineLimit(1)
                } else {
                    Text("全\n部").font(.footnote.bold()).frame(width: 32, height: 96)
                        .background(JerreaderTheme.paper, in: RoundedRectangle(cornerRadius: 4))
                }
            }
            .foregroundStyle(JerreaderTheme.text)
            .padding(3)
            .overlay { if selected { RoundedRectangle(cornerRadius: 4).strokeBorder(JerreaderTheme.text, lineWidth: 1.4) } }
            .contentShape(Rectangle())
            .accessibilityAddTraits(selected ? .isSelected : [])
        }
    }

    /// 《书名》 48 词 · 7 句 · 待复习 6, with 练这本 and 继续读.
    @ViewBuilder
    private var bookHeader: some View {
        if let entry = selectedEntry {
            controlRow {
                VStack(alignment: .leading, spacing: 8) {
                    Text(entry.summaryLine)
                        .font(.subheadline.weight(.semibold))
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("notebook-book-summary")
                    LearningActions {
                        NavigationLink {
                            ReviewSessionView(mode: .mixed, bookID: entry.bookID, bookTitle: entry.title, showsIntro: false)
                        } label: { Text("练这本") }
                            .disabled(!canPracticeBook)
                            .accessibilityIdentifier("notebook-practice-book")
                        Button("继续读") { reader = LearningReaderRequest(bookID: entry.bookID) }
                            .accessibilityIdentifier("notebook-continue-book")
                    }
                    .buttonStyle(LearningOutlineButtonStyle())
                }
                .padding(JerreaderSpacing.sm)
                .background(JerreaderTheme.mutedSurface, in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
            }
        }
    }

    private func menuLabel(_ title: String, selected: Bool) -> some View {
        Group {
            if selected { Label(title, systemImage: "checkmark") } else { Text(title) }
        }
    }

    // MARK: 词语

    private var wordsList: some View {
        let items = NotebookWordFilter.apply(leveledWords, wordQuery)
        return List {
            shelfStrip
            bookHeader
            paperRow(first: true) {
                HStack(spacing: JerreaderSpacing.xs) {
                    LearningSearchField(text: $searchText, prompt: "搜索词语、原文或译文")
                    plainBookMenu
                    Menu {
                        ForEach(NotebookWordMenuFilter.allCases) { filter in
                            Button { menuFilter = filter } label: { menuLabel(filter.title, selected: menuFilter == filter) }
                        }
                        Divider()
                        Button { wordLevel = NotebookLevelCycle.next(after: wordLevel) } label: {
                            menuLabel(NotebookLevelCycle.menuTitle(wordLevel), selected: wordLevel != nil)
                        }
                        .accessibilityIdentifier("notebook-level-menu")
                        Button { wordSource = wordSource.next } label: {
                            menuLabel("来源：\(wordSource.title)（点一下换）", selected: wordSource != .all)
                        }
                        .accessibilityIdentifier("notebook-source-word-menu")
                        if menuFilter != .recent, !items.isEmpty {
                            Button("这些我都认识（\(items.count)）") { isConfirmingKnowAll = true }
                                .accessibilityIdentifier("notebook-know-all")
                        }
                        if menuFilter == .recent {
                            Button("清空历史", role: .destructive) { isConfirmingClear = true }
                        }
                    } label: {
                        LearningToolbarIcon(
                            systemImage: "line.3.horizontal.decrease.circle",
                            accessibilityLabel: "筛选：\(menuFilter.title)",
                            tint: menuFilter == .none && wordLevel == nil && wordSource == .all
                                ? JerreaderTheme.accent : JerreaderTheme.vermilion
                        )
                    }
                    .accessibilityIdentifier("notebook-filter-menu")
                    exportMenu
                }
                .padding(.vertical, 4)
                .offset(y: paperOffset).clipped()
            }
            if items.isEmpty {
                paperRow(last: true) { wordsEmpty }
            } else if menuFilter == .recent {
                ForEach(historyDays(items)) { day in
                    paperRow { LearningDayHeading(title: day.title) }
                    ForEach(day.items) { wordRow($0, ordered: items) }
                }
            } else {
                ForEach(items) { wordRow($0, ordered: items) }
            }
        }
        .listStyle(.plain)
        .frame(maxWidth: 960)
        .frame(maxWidth: .infinity)
        .scrollContentBackground(.hidden)
        .contentMargins(.bottom, dockInset > 0 ? 25 : nil, for: .scrollContent)
        .scrollDismissesKeyboard(.interactively)
        .accessibilityIdentifier("notebook-words")
    }

    private var exportMenu: some View {
        Menu {
            ForEach(LearningExportFormat.allCases) { format in
                Button { prepareExport(format) } label: { Label(format.title, systemImage: format.systemImage) }
            }
        } label: {
            LearningToolbarIcon(systemImage: "square.and.arrow.up", accessibilityLabel: "导出生词与译文收藏")
        }
        .disabled(data.words.allSatisfy { !$0.isFavorite } && data.sentences.isEmpty)
    }

    var drawerLook = StoreAppearance()

    private func plainStatusRow(_ counts: [VocabularyStatus: Int]) -> some View {
        let p = drawerLook.palette
        return HStack(spacing: 0) {
            ForEach(VocabularyStatus.barOrder, id: \.self) { item in
                let selected = status == item
                let number = counts[item] ?? 0
                Button {
                    status = selected ? nil : item
                } label: {
                    VStack(spacing: 2) {
                        Text("\(number)").font(.title3.weight(.bold)).monospacedDigit()
                        Text(item.title).font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                    }
                    .foregroundStyle(JerreaderTheme.text)
                    .frame(maxWidth: .infinity, minHeight: 74)
                    .background(selected ? p.label[0].storeColor : Color.clear)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .overlay(alignment: .leading) {
                    if item != VocabularyStatus.barOrder.first {
                        Rectangle().fill(JerreaderTheme.line).frame(width: 0.5).accessibilityHidden(true)
                    }
                }
                .accessibilityLabel("\(item.title) \(number)")
                .accessibilityAddTraits(selected ? .isSelected : [])
                .accessibilityIdentifier("status-\(item.rawValue)")
            }
        }
        .background(p.homePaper.storeColor)
        .clipShape(RoundedRectangle(cornerRadius: p.radii.heroPanel, style: .continuous))
    }

    /// 原生's book filter: the same choices as the spine shelf.
    @ViewBuilder
    private var plainBookMenu: some View {
        if drawerLook.plain && !data.shelf.isEmpty {
            Menu {
                Button { bookID = nil } label: { menuLabel("全部书籍", selected: bookID == nil) }
                    .accessibilityIdentifier("shelf-all")
                ForEach(data.shelf) { entry in
                    Button { bookID = entry.bookID } label: {
                        menuLabel("\(entry.title)，\(entry.count) 条", selected: bookID == entry.bookID)
                    }
                    .accessibilityIdentifier("shelf-\(entry.title)")
                }
            } label: {
                HStack(spacing: 4) {
                    Text(selectedEntry?.title ?? "全部书籍").lineLimit(1)
                    Image(systemName: "chevron.down").font(.caption2.weight(.semibold))
                }
                .font(.subheadline.weight(.semibold)).foregroundStyle(JerreaderTheme.text)
                .padding(.horizontal, 10).frame(maxWidth: 128, minHeight: 44)
                .background(drawerLook.palette.label[0].storeColor,
                            in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityIdentifier("notebook-book-menu")
        }
    }

    private func statusBar(_ counts: [VocabularyStatus: Int]) -> some View {
        let p = drawerLook.palette
        let brass = p.theme == .library
        let handle = (brass ? p.gold : p.paperSecondary).storeColor
        let shape = RoundedRectangle(cornerRadius: p.radii.drawer)
        return LazyVGrid(columns: [GridItem(.flexible(), spacing: 5), GridItem(.flexible())], spacing: 5) {
            ForEach(VocabularyStatus.barOrder, id: \.self) { item in
                let selected = status == item
                let number = counts[item] ?? 0
                Button {
                    status = selected ? nil : item
                } label: {
                    VStack(spacing: 2) {
                        Text("\(number)")
                            .font(.system(.title3, design: .rounded, weight: .bold))
                            .monospacedDigit()
                            .foregroundStyle(item.tint)
                        Text(item.title).font(.caption).foregroundStyle(JerreaderTheme.text)
                        UnevenRoundedRectangle(bottomLeadingRadius: 3, bottomTrailingRadius: 3)
                            .fill(LinearGradient(colors: [brass ? Color(red: 0.96, green: 0.84, blue: 0.55) : p.homePaper.storeColor,
                                                          brass ? Color(red: 0.72, green: 0.51, blue: 0.17) : handle],
                                                 startPoint: .top, endPoint: .bottom))
                            .frame(width: 24, height: 6).shadow(color: .black.opacity(0.24), radius: 1, y: 1).padding(.bottom, 4)
                    }
                    .frame(maxWidth: .infinity, minHeight: 61)
                    .background {
                        shape.fill(p.homePaper.storeColor)
                        shape.fill(LinearGradient(colors: [selected ? item.tint.opacity(0.18) : .white.opacity(0.10),
                                          (brass ? p.gold : p.accent).storeColor.opacity(brass ? 0.23 : 0.08)],
                                          startPoint: .top, endPoint: .bottom))
                    }
                    .overlay(shape.strokeBorder(selected ? p.text.storeColor : handle.opacity(0.45), lineWidth: selected ? 1.5 : 0.8))
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(item.title) \(number)")
                .accessibilityAddTraits(selected ? .isSelected : [])
                .shadow(color: .black.opacity(selected ? 0.18 : 0.08), radius: 2, y: selected ? 3 : 1)
                .accessibilityIdentifier("status-\(item.rawValue)")
            }
        }
    }

    @ViewBuilder
    private var wordsEmpty: some View {
        if bookID != nil, searchText.isEmpty, menuFilter == .none, status == nil {
            VStack(spacing: 10) {
                Text("这本还没有收下的词句")
                    .font(.headline)
                    .accessibilityIdentifier("notebook-empty-book")
                if let bookID {
                    Button("继续读") { reader = LearningReaderRequest(bookID: bookID) }
                        .buttonStyle(LearningOutlineButtonStyle())
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, JerreaderSpacing.xl)
        } else {
            JerreaderEmptyState(
                title: searchText.isEmpty ? emptyTitle : "没有匹配内容",
                message: searchText.isEmpty
                    ? emptyMessage
                    : "请尝试搜索其他词语、读音、释义、原句或书名。",
                systemImage: searchText.isEmpty ? "bookmark" : "magnifyingglass"
            )
            .frame(maxWidth: .infinity)
            .padding(.vertical, JerreaderSpacing.xl)
        }
    }

    private var emptyTitle: String {
        switch menuFilter {
        case .recent: return "还没有查词记录"
        case .ignored: return "没有忽略的词"
        case .soundEffect: return "没有拟声词"
        case .none: return status == nil ? "词语还是空的" : "这一类还没有词"
        }
    }

    private var emptyMessage: String {
        switch menuFilter {
        case .recent: return "在“翻译”的词语模式或阅读中查词后，结果会自动保存在这里。"
        case .ignored: return "在词条详情里选择“忽略这个词”，它就不再进入复习。"
        case .soundEffect: return "在漫画里点拟声词，查到的词会出现在这里。"
        case .none: return "在书或漫画的卡片里点“加入生词本”，词就会出现在这里。"
        }
    }

    private func wordRow(_ item: NotebookWordItem, ordered: [NotebookWordItem]) -> some View {
        paperRow(last: item.lookupKey == ordered.last?.lookupKey) {
            NavigationLink {
                LearningWordDetailLoader(lookupKey: item.lookupKey)
            } label: {
                NotebookWordRow(item: item, showsStatus: item.isFavorite, dotTint: menuFilter == .recent ? dotTint(item) : nil)
                    .frame(minHeight: 68)
            }
        }
        .learningStagger(order: LearningStagger.order(of: item, in: ordered), active: staggerActive)
        .swipeActions(edge: .trailing) {
            if menuFilter == .recent {
                Button(role: .destructive) { removeFromHistory(item) } label: { Label("删除历史", systemImage: "trash") }
            } else {
                Button(role: .destructive) { removeFavorite(item) } label: { Label("取消收藏", systemImage: "star.slash") }
            }
        }
        .swipeActions(edge: .leading) {
            if menuFilter == .recent {
                Button { toggleFavorite(item) } label: {
                    Label(item.isFavorite ? "取消收藏" : "收藏", systemImage: item.isFavorite ? "star.slash" : "star")
                }
                .tint(JerreaderTheme.accent)
            }
        }
    }

    private func dotTint(_ item: NotebookWordItem) -> Color {
        item.isFavorite ? JerreaderTheme.accent : JerreaderTheme.secondaryText.opacity(0.4)
    }

    private struct HistoryDay: Identifiable {
        let id: Date
        let title: String
        var items: [NotebookWordItem]
    }

    /// The history by the day it was last looked up, newest first (`items` is sorted).
    private func historyDays(_ items: [NotebookWordItem]) -> [HistoryDay] {
        let calendar = Calendar.current
        let now = Date()
        var days: [HistoryDay] = []
        for item in items {
            let day = calendar.startOfDay(for: item.lastLookedUpAt)
            if days.last?.id == day {
                days[days.count - 1].items.append(item)
            } else {
                days.append(HistoryDay(id: day, title: dayTitle(day, now: now, calendar: calendar), items: [item]))
            }
        }
        return days
    }

    private func dayTitle(_ day: Date, now: Date, calendar: Calendar) -> String {
        if calendar.isDate(day, inSameDayAs: now) { return "今天" }
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: now), calendar.isDate(day, inSameDayAs: yesterday) {
            return "昨天"
        }
        let parts = calendar.dateComponents([.year, .month, .day], from: day)
        let monthDay = "\(parts.month ?? 1)月\(parts.day ?? 1)日"
        return parts.year == calendar.component(.year, from: now) ? monthDay : "\(parts.year ?? 0)年" + monthDay
    }

    // MARK: 句子与台词

    private var sentencesList: some View {
        let items = NotebookSentenceFilter.apply(data.sentences, bookID: bookID, source: sentenceSource, search: searchText)
        return List {
            shelfStrip
            bookHeader
            paperRow(first: true) {
                HStack(spacing: JerreaderSpacing.xs) {
                    LearningSearchField(text: $searchText, prompt: "搜索原文、译文或书名")
                    plainBookMenu
                    Menu {
                        ForEach(NotebookSentenceSource.allCases) { source in
                            Button { sentenceSource = source } label: { menuLabel(source.title, selected: sentenceSource == source) }
                        }
                    } label: {
                        LearningToolbarIcon(
                            systemImage: "line.3.horizontal.decrease.circle",
                            accessibilityLabel: "来源：\(sentenceSource.title)",
                            tint: sentenceSource == .all ? JerreaderTheme.accent : JerreaderTheme.vermilion
                        )
                    }
                    .accessibilityIdentifier("notebook-source-menu")
                    exportMenu
                }
                .padding(.vertical, 4)
                .offset(y: paperOffset).clipped()
            }
            if items.isEmpty {
                controlRow {
                    if bookID != nil, searchText.isEmpty, sentenceSource == .all {
                        Text("这本还没有收下的词句")
                            .font(.headline)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, JerreaderSpacing.xl)
                            .accessibilityIdentifier("notebook-empty-book")
                    } else {
                        JerreaderEmptyState(
                            title: searchText.isEmpty ? "还没有收藏的句子" : "没有匹配内容",
                            message: searchText.isEmpty
                                ? "阅读中在译文卡片的“更多”里点“收藏译文”，原句或漫画台词就会出现在这里。"
                                : "请尝试搜索其他原文、译文或书名。",
                            systemImage: searchText.isEmpty ? "text.quote" : "magnifyingglass"
                        )
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, JerreaderSpacing.xl)
                    }
                }
            } else {
                // Read once here: a @Query read inside a row's closure runs during the row's own update.
                let shelf = shelfIDs
                ForEach(items) { item in
                    NotebookSentenceRow(
                        item: item,
                        canOpen: LearningSourceAccess.canOpen(bookID: item.bookID, locatorJSON: item.locatorJSON, pageIndex: item.pageIndex, shelfIDs: shelf),
                        onOpen: { open(item) }
                    )
                    .learningListCard(order: LearningStagger.order(of: item, in: items), active: staggerActive)
                    .swipeActions(edge: .trailing) {
                        Button(role: .destructive) { removeSentence(item) } label: { Label("取消收藏", systemImage: "star.slash") }
                    }
                }
            }
        }
        .listStyle(.plain)
        .frame(maxWidth: 960)
        .frame(maxWidth: .infinity)
        .scrollContentBackground(.hidden)
        .contentMargins(.bottom, dockInset > 0 ? 25 : nil, for: .scrollContent)
        .scrollDismissesKeyboard(.interactively)
        .accessibilityIdentifier("notebook-sentences")
    }

    private func open(_ item: NotebookSentenceItem) {
        guard let bookID = item.bookID else { return }
        reader = LearningReaderRequest(
            bookID: bookID, locatorJSON: item.locatorJSON, pageIndex: item.pageIndex,
            region: LearningRegion.decode(item.regionJSON)
        )
    }

    // MARK: 修改

    private func removeFavorite(_ item: NotebookWordItem) {
        guard let record = WordLookupStore.find(key: item.lookupKey, in: modelContext) else { return }
        do {
            try WordLookupStore.setFavorite(false, for: record, in: modelContext)
            LearningChange.post()
        } catch {
            alert = LearningAlert(title: "无法取消收藏", message: (error as? LocalizedError)?.errorDescription ?? "请稍后重试。")
        }
    }

    private func toggleFavorite(_ item: NotebookWordItem) {
        guard let record = WordLookupStore.find(key: item.lookupKey, in: modelContext) else { return }
        do {
            try WordLookupStore.setFavorite(!record.isFavorite, for: record, in: modelContext)
            LearningChange.post()
        } catch {
            alert = LearningAlert(title: "无法更新收藏", message: (error as? LocalizedError)?.errorDescription ?? "请稍后重试。")
        }
    }

    private func removeFromHistory(_ item: NotebookWordItem) {
        guard let record = WordLookupStore.find(key: item.lookupKey, in: modelContext) else { return }
        do {
            try WordLookupStore.removeFromHistory(record, in: modelContext)
            LearningChange.post()
        } catch {
            alert = LearningAlert(title: "无法删除记录", message: (error as? LocalizedError)?.errorDescription ?? "请稍后重试。")
        }
    }

    private func clearHistory() {
        let history = ((try? modelContext.fetch(FetchDescriptor<WordLookupRecord>(
            predicate: #Predicate { $0.isInHistory }
        ))) ?? [])
        do {
            try WordLookupStore.clearHistory(history, in: modelContext)
            LearningChange.post()
        } catch {
            alert = LearningAlert(title: "无法清空历史", message: (error as? LocalizedError)?.errorDescription ?? "请稍后重试。")
        }
    }

    private func removeSentence(_ item: NotebookSentenceItem) {
        let id = item.id
        var descriptor = FetchDescriptor<TranslationFavoriteRecord>(predicate: #Predicate { $0.id == id })
        descriptor.fetchLimit = 1
        guard let record = try? modelContext.fetch(descriptor).first else { return }
        do {
            try TranslationFavoriteStore(modelContext: modelContext).delete(record)
            LearningChange.post()
        } catch {
            modelContext.rollback()
            alert = LearningAlert(title: "无法取消收藏", message: "译文收藏暂时无法更新，请稍后重试。")
        }
    }

    private func prepareExport(_ format: LearningExportFormat) {
        let favorites = ((try? modelContext.fetch(FetchDescriptor<WordLookupRecord>(
            predicate: #Predicate { $0.isFavorite }, sortBy: [SortDescriptor(\.lastLookedUpAt, order: .reverse)]
        ))) ?? [])
        let words = favorites.filter { !$0.lookupKey.hasPrefix("demo|") }.map { record in
            // The context is the best source's sentence (SPEC §1.1).
            let best = WordEncounterStore.best(for: record.lookupKey, in: modelContext)?.sentence
            return LearningExportEntry(
                kind: .word, front: record.surfaceForm, back: record.definitions.joined(separator: "；"),
                reading: record.surfaceReading, context: best ?? record.sentenceContext,
                language: record.language.displayName, bookTitle: record.sourceBookTitle,
                tags: ["生词"], date: record.lastLookedUpAt
            )
        }
        let translations = ((try? modelContext.fetch(FetchDescriptor<TranslationFavoriteRecord>(
            sortBy: [SortDescriptor(\.updatedAt, order: .reverse)]
        ))) ?? []).map { record in
            LearningExportEntry(
                kind: .translation, front: record.sourceText, back: record.translatedText, reading: nil, context: nil,
                language: record.sourceLanguage?.displayName ?? "原文", bookTitle: record.bookTitle,
                tags: ["译文收藏"], date: record.updatedAt
            )
        }
        exportFormat = format
        exportDocument = LearningExportDocument(data: LearningExportService.data(entries: words + translations, format: format))
        isExporting = true
    }
}

// MARK: - Rows

/// A word of 词语: the word, its status tag, reading, meaning, 在 X 本书里见过
/// Y 次, and the crop thumbnail when a source has one.
struct NotebookWordRow: View {
    let item: NotebookWordItem
    var showsStatus: Bool
    var dotTint: Color?
    @Environment(\.modelContext) private var modelContext
    /// 2.10.0 (R3): the JLPT or exam level from the bundled lists, and the 中日同形异义 mark of an organised item.
    @State private var level: String?
    @State private var homograph = false
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let large = typeSize >= .xxLarge
        return HStack(alignment: .center, spacing: 6) {
            VStack(alignment: .leading, spacing: 3) {
                let layout = large ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) :
                    AnyLayout(HStackLayout(alignment: .center, spacing: 5))
                layout {
                    HStack(alignment: .firstTextBaseline, spacing: 5) {
                        if let dotTint { LearningKindDot(tint: dotTint) }
                        Text(item.surface).font(.system(.title3, design: .serif, weight: .bold)).layoutPriority(1)
                        if let reading = item.reading, !reading.isEmpty {
                            Text(reading).font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                        }
                    }.lineLimit(large ? 3 : 1).frame(maxWidth: .infinity, alignment: .leading)
                    HStack(spacing: 4) {
                        if item.lookupKey.hasPrefix("demo|") { LearningChip(text: "演示", tint: JerreaderTheme.secondaryText) }
                        if showsStatus { LearningChip(text: item.status.title, tint: item.status.tint) }
                        if let level {
                            LearningChip(text: level, tint: JerreaderTheme.secondaryText).accessibilityIdentifier("notebook-level-tag")
                        }
                        if homograph {
                            LearningChip(text: "中日同形异义", tint: JerreaderTheme.vermilion).accessibilityIdentifier("notebook-homograph-tag")
                        }
                    }
                }
                HStack(spacing: 5) {
                    Text(item.definition).font(.subheadline).lineLimit(large ? 3 : 1)
                    Spacer(minLength: 0)
                    if let seen = learningSeenLine(bookCount: item.bookCount, seenTotal: item.seenTotal) {
                        Text("见过 \(item.seenTotal) 次")
                            .font(.caption)
                            .foregroundStyle(JerreaderTheme.secondaryText)
                            .layoutPriority(1)
                            .accessibilityLabel(seen)
                            .accessibilityIdentifier("notebook-seen-line")
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let crop = item.cropFileName {
                LearningCropThumbnail(fileName: crop)
            }
        }
        .accessibilityElement(children: .combine)
        .task(id: item.lookupKey) { await loadLevel() }
    }

    private func loadLevel() async {
        let key = item.lookupKey
        guard let word = WordLookupStore.find(key: key, in: modelContext) else { return }
        let marked = (try? modelContext.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.lookupKey == key })))?.first
        homograph = marked?.isHomograph ?? false
        level = marked?.level
        if level == nil {
            let info = await BundledLearningLexicon().wordInfo(language: word.languageRawValue, canonical: word.lemma ?? word.surfaceForm)
            level = info.level
        }
    }
}

/// A sentence or line of 句子与台词, with its crop thumbnail and 回到原文.
private struct NotebookSentenceRow: View {
    @State private var expanded = false
    @State private var clipped = false

    let item: NotebookSentenceItem
    let canOpen: Bool
    let onOpen: () -> Void

    private func sentenceText(limit: Int?) -> some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.xs) {
            Text(item.sourceText)
                .font(.system(.body, design: .serif, weight: .semibold))
                .lineLimit(limit)
            Text(item.translatedText)
                .font(.subheadline)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .lineLimit(limit)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            if let crop = item.cropFileName {
                LearningCropThumbnail(fileName: crop, side: 56)
            }
            VStack(alignment: .leading, spacing: JerreaderSpacing.xs) {
                sentenceText(limit: expanded ? nil : 3)
                    .background {
                        if !expanded {
                            GeometryReader { visible in
                                let visibleHeight = visible.size.height
                                sentenceText(limit: nil)
                                    .frame(width: visible.size.width, alignment: .leading)
                                    .fixedSize(horizontal: false, vertical: true)
                                    .hidden()
                                    .accessibilityHidden(true)
                                    .onGeometryChange(for: Bool.self) { full in
                                        full.size.height > visibleHeight + 1
                                    } action: { clipped = $0 }
                            }
                        }
                    }
                if clipped || expanded {
                    Button(expanded ? "收起原文" : "展开原文") { expanded.toggle() }
                        .font(.footnote).buttonStyle(.borderless)
                }
                HStack(spacing: 8) {
                    if let title = item.bookTitle, !title.isEmpty {
                        JerreaderLabel(title: title, icon: "book.closed", size: 13)
                            .font(.caption)
                            .foregroundStyle(.tertiary)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 4)
                    if !item.favoriteKey.isEmpty && !item.favoriteKey.hasPrefix("demo|") {
                        NavigationLink("笔记") {
                            CardNoteEditor(seed: PersonalCardNote(word: false, card: item.favoriteKey,
                                title: item.sourceText, book: item.bookTitle ?? ""))
                        }.buttonStyle(.borderless)
                    }
                    if canOpen {
                        Button("回到原文", action: onOpen)
                            .buttonStyle(LearningOutlineButtonStyle(compact: true))
                            .accessibilityIdentifier("notebook-open-source")
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

struct LearningExportDocument: FileDocument {
    static var readableContentTypes: [UTType] {
        LearningExportFormat.allCases.map(\.contentType)
    }

    static var writableContentTypes: [UTType] {
        LearningExportFormat.allCases.map(\.contentType)
    }

    let data: Data

    init(data: Data) {
        self.data = data
    }

    init(configuration: ReadConfiguration) throws {
        data = configuration.file.regularFileContents ?? Data()
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

/// A saved explanation stays on its original answer. This also includes pre-upgrade notes.
struct QuizNotesView: View {
    @Query(filter: #Predicate<LearningLink> { $0.key.starts(with: "memo:") }, sort: \LearningLink.key)
    private var personal: [LearningLink]
    @Query private var sets: [QuizSetRecord]
    @Query private var books: [BookRecord]
    @Query private var sentences: [ReadSentenceRecord]
    @Query private var favorites: [TranslationFavoriteRecord]
    @Query private var places: [WordEncounterRecord]

    private var titles: [String: String] {
        let current = Dictionary(uniqueKeysWithValues: books.map { ($0.id, $0.title) })
        var result: [String: String] = [:]
        for row in sentences { result[row.sentenceKey] = row.bookID.flatMap { current[$0] } ?? row.bookTitle }
        for row in favorites { result["favorite:" + row.favoriteKey] = row.bookID.flatMap { current[$0] } ?? row.bookTitle }
        for row in places { result["encounter:" + row.id.uuidString] = row.bookID.flatMap { current[$0] } ?? row.bookTitle }
        return result
    }
    @Query(sort: \QuizAnswerRecord.answeredAt, order: .reverse) private var answers: [QuizAnswerRecord]
    @Query private var questions: [QuizQuestionRecord]
    @State private var search = ""

    var body: some View {
        let byID = Dictionary(uniqueKeysWithValues: questions.map { ($0.id, $0) })
        let demo = Set(sets.filter { $0.scopeJson == DemoLearningSeed.demoScopeJson }.map(\.id))
        let names = titles
        let rows = answers.filter { answer in
            guard !demo.contains(answer.setId), let note = answer.explanationNote, !note.isEmpty else { return false }
            let view = byID[answer.questionId].flatMap { QuizPayloadView(json: $0.payloadJson) }
            let title = byID[answer.questionId]?.sentenceKey.flatMap { names[$0] }
            let sentence = view.flatMap { payload in
                payload.isOrder ? payload.order.compactMap { payload.parts.indices.contains($0) ? payload.parts[$0] : nil }.joined() : payload.sentence
            }
            return search.isEmpty || [note, title, answer.explanationText, sentence, view?.prompt]
                .compactMap { $0 }.contains { $0.localizedCaseInsensitiveContains(search) }
        }
        let cards = personal.compactMap { PersonalCardNote.read(key: $0.key, value: $0.value) }
            .filter { search.isEmpty || [$0.title, $0.book, $0.text].joined(separator: "\n").localizedCaseInsensitiveContains(search) }
        LearningPage {
            LearningTextField(title: "搜索书名、笔记、标签、原题或讲解", text: $search, systemImage: "magnifyingglass")
            ForEach(cards) { card in
                NavigationLink {
                    CardNoteEditor(seed: card)
                } label: {
                    LearningCard {
                        Text(card.title).font(.headline).lineLimit(2)
                        if !card.book.isEmpty { Text(card.book).font(.caption).foregroundStyle(JerreaderTheme.secondaryText) }
                        Text(card.text).lineLimit(3)
                    }
                }.buttonStyle(.plain)
            }
            if rows.isEmpty && cards.isEmpty {
                Text(search.isEmpty ? "在词条、收藏句或答题讲解中保存笔记后，可在这里查看。" : "没有匹配的笔记。")
                    .foregroundStyle(JerreaderTheme.secondaryText)
            }
            ForEach(rows) { answer in
                NavigationLink {
                    QuizNoteDetail(answer: answer, question: byID[answer.questionId])
                } label: {
                    LearningCard {
                        if let q = byID[answer.questionId], let payload = QuizPayloadView(json: q.payloadJson) {
                            Text(payload.prompt).font(.headline).lineLimit(2)
                        }
                        if let key = byID[answer.questionId]?.sentenceKey, let title = names[key] {
                            Text(title).font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                        }
                        Text(answer.explanationNote ?? "").lineLimit(3)
                        Text(answer.answeredAt, style: .date).font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                    }
                }
                .buttonStyle(.plain)
            }
        }
    }
}

struct QuizNoteDetail: View {
    @Environment(\.modelContext) private var context
    @Environment(\.dismiss) private var dismiss
    let answer: QuizAnswerRecord
    let question: QuizQuestionRecord?
    @State private var draft = ""
    @State private var deleting = false
    @State private var error: String?
    @State private var reader: LearningReaderRequest?

    var body: some View {
        Form {
            if let question, let payload = QuizPayloadView(json: question.payloadJson) {
                Section("原题") {
                    Text(payload.prompt)
                    if let sentence = payload.sentence { Text(sentence).textSelection(.enabled) }
                    let choices = payload.isOrder ? payload.parts : payload.options
                    let selected = answer.selectedIndices.compactMap { choices.indices.contains($0) ? choices[$0] : nil }.joined()
                    if !selected.isEmpty { LabeledContent("我的回答", value: selected) }
                    if let i = payload.answer, payload.options.indices.contains(i) {
                        LabeledContent("正确答案", value: payload.options[i])
                    } else if payload.isOrder {
                        Text(payload.order.compactMap { payload.parts.indices.contains($0) ? payload.parts[$0] : nil }.joined())
                    }
                    if let source = QuizSourceLink.request(question, in: context) {
                        Button("回到原文") { reader = source }
                    }
                }
            }
            if let text = answer.explanationText { Section("AI 讲解") { Text(text).textSelection(.enabled) } }
            Section("我的笔记") {
                TextEditor(text: $draft).frame(minHeight: 120)
                Text("可在正文中写 #标签，方便查找。").font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                if let error { Text(error).foregroundStyle(.red) }
                Button("保存") { save(draft) }.disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                if answer.explanationNote != nil { Button("删除笔记", role: .destructive) { deleting = true } }
            }
        }
        .navigationTitle("笔记详情")
        .onAppear { if draft.isEmpty { draft = answer.explanationNote ?? "" } }
        .learningReaderCover($reader)
        .alert("只删除这条笔记，保留原题、讲解和评分。", isPresented: $deleting) {
            Button("删除笔记", role: .destructive) { save(nil) }
            Button("取消", role: .cancel) {}
        }
    }

    private func save(_ value: String?) {
        answer.explanationNote = value
        do { try context.save(); dismiss() }
        catch { context.rollback(); self.error = "笔记未保存，请重试。" }
    }
}

@MainActor
enum QuizSourceLink {
    static func request(_ q: QuizQuestionRecord, in context: ModelContext) -> LearningReaderRequest? {
        guard let key = q.sentenceKey else { return nil }
        if let row = try? context.fetch(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { $0.sentenceKey == key })).first,
           let id = row.bookID, row.locatorJSON != nil || row.pageIndex != nil {
            return LearningReaderRequest(bookID: id, locatorJSON: row.locatorJSON, pageIndex: row.pageIndex, region: LearningRegion.decode(row.regionJSON))
        }
        if key.hasPrefix("encounter:"), let uuid = UUID(uuidString: String(key.dropFirst(10))),
           let row = try? context.fetch(FetchDescriptor<WordEncounterRecord>(predicate: #Predicate { $0.id == uuid })).first,
           let id = row.bookID, row.locatorJSON != nil || row.pageIndex != nil {
            return LearningReaderRequest(bookID: id, locatorJSON: row.locatorJSON, pageIndex: row.pageIndex, region: LearningRegion.decode(row.regionJSON))
        }
        if let item = q.itemKey, item.hasPrefix("sentence|") {
            let favorite = String(item.dropFirst(9))
            if let row = try? context.fetch(FetchDescriptor<TranslationFavoriteRecord>(predicate: #Predicate { $0.favoriteKey == favorite })).first,
               let id = row.bookID, row.locatorJSON != nil || row.pageIndex != nil {
                return LearningReaderRequest(bookID: id, locatorJSON: row.locatorJSON, pageIndex: row.pageIndex, region: LearningRegion.decode(row.regionJSON))
            }
        }
        return nil
    }
}

struct CardNoteEditor: View {
    @Environment(\.modelContext) private var context
    @Environment(\.dismiss) private var dismiss
    let seed: PersonalCardNote
    @State private var draft = ""
    @State private var loaded = false
    @State private var hasNote = false
    @State private var deleting = false
    @State private var failed = false

    var body: some View {
        Form {
            Section(seed.word ? "词" : "句子与台词") {
                Text(seed.title)
                if !seed.book.isEmpty { Text(seed.book).foregroundStyle(JerreaderTheme.secondaryText) }
            }
            Section("个人笔记") {
                TextEditor(text: $draft).frame(minHeight: 120)
                Text("用 #标签 方便查找。笔记不会发给 AI。").font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                if failed { Text("无法读写笔记，请返回后重试。").foregroundStyle(.red) }
                Button("保存修改") { save(draft) }.disabled(!loaded || draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("取消") { dismiss() }
                if hasNote { Button("删除笔记", role: .destructive) { deleting = true } }
            }
        }
        .navigationTitle("个人笔记")
        .onAppear {
            guard !loaded else { return }
            do {
                if let row = try LearningUpgrade.link(seed.id, in: context),
                   let note = PersonalCardNote.read(key: row.key, value: row.value) {
                    draft = note.text
                    hasNote = true
                }
                loaded = true
            } catch { failed = true }
        }
        .alert("只删除这条笔记，保留收藏和进度。", isPresented: $deleting) {
            Button("删除笔记", role: .destructive) { save(nil) }
            Button("取消", role: .cancel) {}
        }
    }

    private func save(_ text: String?) {
        var note = seed
        note.text = text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        do {
            let value = try note.valid ? note.encoded() : ""
            try LearningUpgrade.put(seed.id, value, in: context)
            try context.save()
            dismiss()
        } catch { context.rollback(); failed = true }
    }
}
