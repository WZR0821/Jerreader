import SwiftData
import SwiftUI

/// 学习 › 今天 (SPEC §7.2): one filled button, 在读, 最近收下 and a row to 词句本;
/// it fits one screen of a 932 pt phone.
struct LearningTodayView: View {
    /// 词句本 › (the hub switches its page).
    var openNotebook: () -> Void

    @Environment(\.modelContext) private var modelContext
    @Environment(\.learningOpenLibrary) private var openLibrary
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var overview = LearningOverview()
    @State private var loaded = false
    @State private var reader: LearningReaderRequest?
    @Environment(\.learningTranslationSettings) private var translationSettings
    // 2.10.0 (R3): the two cards that only appear with something in them, and the demo.
    @State private var suggestedWords = 0
    @State private var suggestedGrammar = 0
    @State private var acceptedCount = 0
    @State private var hasReadySet = false
    @State private var aiConfigured = false
    @State private var demoOffered = false
    @State private var demoPresent = false
    @State private var demoWriteFailed = false
    @State private var showAISetup = false

    var body: some View {
        // Its own page rather than `LearningPage`: tighter spacing, so the main
        // elements stay on one screen of a 932 pt phone.
        ScrollView {
            VStack(alignment: .leading, spacing: 7) {
                RecentPracticePanel()
                if loaded, overview.isEmpty {
                    guideCard
                    demoCard
                    suggestionsCard
                    quizCard
                } else {
                    reviewCard
                    suggestionsCard
                    quizCard
                    demoCard
                    readingSection
                    recentSection
                    notebookRow
                }
            }
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, 8)
            .padding(.bottom, 12)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
        }
        .background(JerreaderCanvasBackground())
        .buttonStyle(LearningActionStyle())
#if DEBUG
        .safeAreaInset(edge: .bottom, spacing: 0) { Color.clear.frame(height: Self.fixtureShorter) }
#endif
        .accessibilityIdentifier("learning-today")
        .learningReaderCover($reader)
        .alert("演示数据未能保存", isPresented: $demoWriteFailed) {
            Button("好", role: .cancel) {}
        } message: {
            Text("本次操作未完成，原有学习记录已保留。请稍后重试。")
        }
        .sheet(isPresented: $showAISetup) {
            NavigationStack { if let translationSettings { AIModelsView(store: translationSettings) } }
        }
        .task { refresh() }
        .onAppear { refresh() }
        .onReceive(NotificationCenter.default.publisher(for: .learningDataChanged)) { _ in refresh() }
        .onChange(of: reader == nil) { _, closed in if closed { refresh() } }
    }

#if DEBUG
    /// `--jerreader-fixture-shorter=<points>` takes that much off the bottom
    /// of the page, to stand in for a shorter phone (as the one-screen pages do).
    private static var fixtureShorter: CGFloat {
        let prefix = "--jerreader-fixture-shorter="
        guard let argument = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix(prefix) }),
              let points = Double(argument.dropFirst(prefix.count)) else { return 0 }
        return CGFloat(points)
    }
#endif

    private func refresh() {
        overview = LearningOverviewBuilder.build(in: modelContext)
        loaded = true
        refreshLearningCards()
    }

    private func refreshLearningCards() {
        func count(_ status: String, _ kind: String) -> Int {
            (try? modelContext.fetchCount(FetchDescriptor<LearningItemRecord>(
                predicate: #Predicate { $0.status == status && $0.kind == kind }
            ))) ?? 0
        }
        suggestedWords = count("suggested", "word")
        suggestedGrammar = count("suggested", "grammar")
        acceptedCount = count("accepted", "word") + count("accepted", "grammar")
        hasReadySet = QuizAnswering.openSet(in: modelContext) != nil
        aiConfigured = translationSettings.map { LearningAIAvailability.isConfigured($0) } ?? false
        demoOffered = DemoLearningSeed.isOffered(in: modelContext, aiConfigured: aiConfigured)
        demoPresent = DemoLearningSeed.hasDemo(in: modelContext)
    }

    // MARK: 昨天读到的 / AI 今日一组 / 演示 (2.10.0 R3)

    @ViewBuilder
    private var suggestionsCard: some View {
        if LearningTodayCards.showsSuggestions(suggestedCount: suggestedWords + suggestedGrammar) {
            VStack(alignment: .leading, spacing: 8) {
                Text("昨天读到的").font(.headline)
                Text(LearningTodayCards.suggestionSummary(words: suggestedWords, grammar: suggestedGrammar))
                    .font(.subheadline).foregroundStyle(.secondary).accessibilityIdentifier("today-suggestions-summary")
                HStack(spacing: 8) {
                    Button("全部加入") {
                        let rows = (try? modelContext.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.status == "suggested" }))) ?? []
                        LearningItemActions(context: modelContext).acceptAll(rows)
                    }
                    .buttonStyle(LearningOutlineButtonStyle(compact: true)).accessibilityIdentifier("today-suggestions-accept")
                    NavigationLink { LearningSuggestionsView() } label: { Text("查看") }
                        .buttonStyle(LearningOutlineButtonStyle(compact: true)).accessibilityIdentifier("today-suggestions-open")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .jerreaderPaperCard(padding: 12, radius: JerreaderRadius.card)
            // A plain identifier on the card would overwrite its children's (summary, accept, open).
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("today-suggestions")
        }
    }

    @ViewBuilder
    private var quizCard: some View {
        switch LearningTodayCards.quizCard(
            hasReadySet: hasReadySet, aiConfigured: aiConfigured, acceptedCount: acceptedCount,
            pageHasContent: !(loaded && overview.isEmpty) || demoPresent
        ) {
        case .start:
            quizRow("AI 今日一组", detail: "有一组题备好了", action: "开始", id: "today-quiz-start") { QuizSessionView(set: QuizAnswering.openSet(in: modelContext)!) }
        case .make:
            quizRow("AI 今日一组", detail: "用你接受的词出一组题", action: "出一组", id: "today-quiz-make") { QuizSetupView() }
        case .configure:
            Button { showAISetup = true } label: {
                HStack {
                    Text("配置 AI 后可一键出题").font(.subheadline).foregroundStyle(.secondary)
                    Spacer(minLength: 8)
                    JerreaderSymbol(name: "chevron.forward", size: 12).foregroundStyle(.tertiary)
                }
                .padding(.horizontal, 12).frame(minHeight: 40)
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("today-quiz-configure")
        case .none:
            EmptyView()
        }
    }

    private func quizRow<Destination: View>(
        _ title: String, detail: String, action: String, id: String, @ViewBuilder destination: () -> Destination
    ) -> some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline)
                Text(detail).font(.footnote).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            NavigationLink { destination() } label: { Text(action) }
                .buttonStyle(LearningOutlineButtonStyle(compact: true)).accessibilityIdentifier(id)
        }
        .padding(.horizontal, 12).padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
    }

    @ViewBuilder
    private var demoCard: some View {
        if demoOffered || demoPresent {
            HStack(spacing: 10) {
                Text(demoPresent ? "演示数据（自写样句）" : "没有配置 AI？先看看整理出来是什么样")
                    .font(.subheadline).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
                Button(demoPresent ? "清除演示" : "看演示") {
                    let seed = DemoLearningSeed(context: modelContext)
                    do {
                        if demoPresent { try seed.clear() } else { try seed.seed() }
                    } catch {
                        demoWriteFailed = true
                    }
                    refresh()
                }
                .buttonStyle(LearningOutlineButtonStyle(compact: true)).accessibilityIdentifier("today-demo")
            }
            .padding(.horizontal, 12).padding(.vertical, 8)
            .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
        }
    }

    // MARK: 复习

    private var reviewCard: some View {
        let summary = overview.summary
        return VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: JerreaderSpacing.md) {
                ring(summary)
                VStack(alignment: .leading, spacing: 3) {
                    Text("今天复习").font(.headline)
                    Text(summary.detail)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("today-due-new")
                    if summary.reviewed > 0 {
                        Text("已复习 \(summary.reviewed) 张")
                            .font(.caption)
                            .foregroundStyle(.tertiary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            NavigationLink {
                ReviewSessionView(mode: .mixed, bookID: nil, bookTitle: nil, showsIntro: false)
            } label: {
                Text(summary.buttonTitle).frame(maxWidth: .infinity)
            }
            .buttonStyle(LearningActionStyle(kind: .filled, glass: true))
            .disabled(!summary.hasWork)
            .accessibilityIdentifier("today-start-review")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .jerreaderPaperCard(padding: 12, radius: JerreaderRadius.card)
    }

    private func ring(_ summary: LearningTodaySummary) -> some View {
        ZStack {
            JerreaderProgressRing(progress: summary.fraction, tint: JerreaderTheme.accent, lineWidth: 6)
            VStack(spacing: 0) {
                Text("\(summary.reviewed)")
                    .font(.system(.title3, design: .rounded, weight: .bold))
                    .monospacedDigit()
                Text("/ \(summary.total)")
                    .font(.system(.caption2, design: .rounded, weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
            }
            .lineLimit(1)
            .minimumScaleFactor(0.6)
            .padding(10)
        }
        .frame(width: 64, height: 64)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("今天已复习 \(summary.reviewed) 张，共 \(summary.total) 张")
        .accessibilityIdentifier("today-ring")
    }

    private func smallHeading(_ title: String) -> some View {
        Text(title)
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 4)
            .padding(.top, 2)
            .accessibilityAddTraits(.isHeader)
    }

    // MARK: 在读

    @ViewBuilder
    private var readingSection: some View {
        if !overview.books.isEmpty {
            smallHeading("在读")
            VStack(spacing: 0) {
                ForEach(Array(overview.books.enumerated()), id: \.element.id) { index, row in
                    if index > 0 {
                        Rectangle().fill(JerreaderTheme.line).frame(height: 0.5)
                            .padding(.leading, 58)
                            .accessibilityHidden(true)
                    }
                    bookRow(row)
                }
            }
            .frame(maxWidth: .infinity)
            .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
        }
    }

    private func bookRow(_ row: ReadingBookRow) -> some View {
        let book = row.book
        return HStack(spacing: 10) {
            LibraryBookCoverView(book: book)
                .frame(width: 34, height: 48)
                .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(book.title)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                HStack(spacing: 6) {
                    LearningChip(text: book.format == .comic ? "漫画" : "书", tint: .secondary)
                    Text("\(Int((book.lastReadProgress * 100).rounded()))%")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Text("待复习 \(row.due) · 词句 \(row.total)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button("继续读") { reader = LearningReaderRequest(bookID: book.id) }
                .buttonStyle(LearningOutlineButtonStyle(compact: true))
                .accessibilityIdentifier("continue-\(book.title)")
            NavigationLink {
                ReviewSessionView(mode: .mixed, bookID: book.id, bookTitle: book.title, showsIntro: false)
            } label: {
                Text("练这本")
            }
            .buttonStyle(LearningOutlineButtonStyle(compact: true))
            .disabled(!row.canPractice)
            .accessibilityIdentifier("practice-\(book.title)")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .accessibilityElement(children: .contain)
    }

    // MARK: 最近收下

    private var recentSection: some View {
        VStack(alignment: .leading, spacing: 4) {
            smallHeading("最近收下")
            VStack(alignment: .leading, spacing: 8) {
                Text("新收 \(overview.newlyCollectedCount)")
                    .font(.subheadline.weight(.semibold))
                    .accessibilityIdentifier("today-new-count")
                if overview.newTags.isEmpty {
                    Text("上次复习之后收下的词会出现在这里。")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                } else {
                    LearningFlowLayout(spacing: 6) {
                        ForEach(overview.newTags) { tag in
                            NavigationLink {
                                LearningWordDetailLoader(lookupKey: tag.lookupKey)
                            } label: {
                                LearningTagLabel(text: tag.text)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
                if overview.repeatedCount > 0 {
                    Rectangle().fill(JerreaderTheme.line).frame(height: 0.5).accessibilityHidden(true)
                    Text("查过多次、还没收 \(overview.repeatedCount)")
                        .font(.subheadline.weight(.semibold))
                        .accessibilityIdentifier("today-repeated-count")
                    LearningFlowLayout(spacing: 6) {
                        ForEach(overview.repeatedTags) { tag in
                            Button {
                                collect(tag)
                            } label: {
                                LearningTagLabel(text: tag.text, plus: true)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("收下 \(tag.text)")
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .jerreaderPaperCard(padding: 12, radius: JerreaderRadius.card)
        }
    }

    private func collect(_ tag: LearningWordTag) {
        do {
            try WordLookupStore.setFavorite(true, forKey: tag.lookupKey, in: modelContext)
        } catch {
            modelContext.rollback()
        }
        LearningChange.post()
    }

    // MARK: 词句本

    private var notebookRow: some View {
        let total = overview.notebookWordCount + overview.notebookSentenceCount
        return Button(action: openNotebook) {
            HStack {
                Text("词句本 \(total) · 已掌握 \(overview.knownWordCount)")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(.primary)
                Spacer(minLength: 8)
                JerreaderSymbol(name: "chevron.forward", size: 13).foregroundStyle(.tertiary)
            }
            .padding(.horizontal, JerreaderSpacing.md)
            .frame(maxWidth: .infinity, minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
        .accessibilityIdentifier("today-open-notebook")
    }

    // MARK: 空状态

    private var guideCard: some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.sm) {
            Text("在书或漫画里点一句话，在卡片上加入生词本或收藏，这里就会有今天要复习的内容。")
                .font(.body)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("today-empty-guide")
            Button {
                openLibrary?()
            } label: {
                Text("去书架").frame(maxWidth: .infinity)
            }
            .buttonStyle(LearningActionStyle(kind: .filled))
            .accessibilityIdentifier("today-go-library")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .jerreaderPaperCard(padding: JerreaderSpacing.md, radius: JerreaderRadius.card)
    }
}

/// A word as a small tag; `plus` marks one a tap collects.
struct LearningTagLabel: View {
    let text: String
    var plus = false

    var body: some View {
        HStack(spacing: 4) {
            Text(text).font(.subheadline.weight(.medium)).lineLimit(1)
            if plus {
                Text("＋").font(.subheadline.weight(.bold)).foregroundStyle(JerreaderTheme.accent)
            }
        }
        .foregroundStyle(.primary)
        .padding(.horizontal, 10)
        .frame(minHeight: 32)
        .background(JerreaderTheme.accent.opacity(0.10), in: Capsule())
        .contentShape(Capsule())
    }
}

/// Wraps its children onto lines.
struct LearningFlowLayout: Layout {
    var spacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        arrange(width: proposal.width ?? .infinity, subviews: subviews).size
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let result = arrange(width: bounds.width, subviews: subviews)
        for (index, origin) in result.origins.enumerated() {
            subviews[index].place(
                at: CGPoint(x: bounds.minX + origin.x, y: bounds.minY + origin.y),
                proposal: ProposedViewSize(result.sizes[index])
            )
        }
    }

    private func arrange(width: CGFloat, subviews: Subviews) -> (size: CGSize, origins: [CGPoint], sizes: [CGSize]) {
        var origins: [CGPoint] = []
        var sizes: [CGSize] = []
        var x: CGFloat = 0, y: CGFloat = 0, lineHeight: CGFloat = 0, widest: CGFloat = 0
        for subview in subviews {
            let size = subview.sizeThatFits(ProposedViewSize(width: width.isFinite ? width : nil, height: nil))
            if x > 0, x + size.width > width {
                x = 0
                y += lineHeight + spacing
                lineHeight = 0
            }
            origins.append(CGPoint(x: x, y: y))
            sizes.append(size)
            x += size.width + spacing
            lineHeight = max(lineHeight, size.height)
            widest = max(widest, x - spacing)
        }
        return (CGSize(width: widest, height: y + lineHeight), origins, sizes)
    }
}

extension ReadSentenceInput {
    init(snapshot row: ReadSentenceRecord) {
        self.init(bookID: row.bookID, bookTitle: row.bookTitle, sourceKind: row.sourceKind == "comic" ? .comic : .book,
                  origin: row.origin, sourceText: row.sourceText, translatedText: row.translatedText,
                  sourceLanguage: row.sourceLanguage, targetLanguage: row.targetLanguage, providerIdentifier: row.providerIdentifier,
                  locatorJSON: row.locatorJSON, pageIndex: row.pageIndex, regionJSON: row.regionJSON, date: row.lastReadAt, storedKey: row.sentenceKey)
    }
}

struct PracticeLaunch: Identifiable {
    let id = UUID()
    var sentences: [ReadSentenceInput]
    var reviewing = false
    var fromReader = false
    var locations: [String: [ReadSentenceInput]] = [:]
}

struct PracticeButton: View {
    let input: ReadSentenceInput
    var fromReader = false
    @State private var launch: PracticeLaunch?
    var body: some View {
        Button("用这句练习") { launch = PracticeLaunch(sentences: [input], fromReader: fromReader) }
            .font(.subheadline.weight(.medium)).buttonStyle(.borderless).frame(minHeight: 36)
            .accessibilityIdentifier("practice-this-sentence")
            .sheet(item: $launch) { PracticeSession(launch: $0) }
    }
}

struct RecentPracticePanel: View {
    @Environment(\.modelContext) private var context
    @State private var cacheOffset = 0
    @State private var demoRequested = false
    @State private var alternatives: [String: [ReadSentenceInput]] = [:]
    @State private var cacheLines: [ReadSentenceInput] = []
    @State private var recent: [ReadSentenceInput] = []
    @State private var due: [ReadSentenceInput] = []
    @State private var launch: PracticeLaunch?
    @State private var book: UUID?
    @State private var help = false
    @State private var list = false
    private var filtered: [ReadSentenceInput] { recent.filter { book == nil || $0.bookID == book } }
    private var thisWeek: [ReadSentenceInput] {
        var calendar = Calendar.current
        calendar.firstWeekday = 2
        let start = calendar.dateInterval(of: .weekOfYear, for: Date())?.start ?? .distantPast
        return Array(filtered.filter { $0.date >= start }.prefix(5))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Button("练最近译句") { launch = PracticeLaunch(sentences: Array(filtered.prefix(5))) }
                    .disabled(filtered.isEmpty).accessibilityIdentifier("practice-recent")
                Spacer()
                Button("使用说明") { help = true }.accessibilityIdentifier("practice-help")
            }
            if !cacheLines.isEmpty {
                HStack {
                    Button("从翻译缓存出题 · 本机练习") {
                        cacheOffset = 0
                        launch = PracticeLaunch(sentences: Array(cacheLines.prefix(5)))
                    }.accessibilityIdentifier("practice-cache")
                    if cacheLines.count > 5 {
                        Spacer()
                        Button("换一组") {
                            cacheOffset = cacheOffset + 5 < cacheLines.count ? cacheOffset + 5 : 0
                            launch = PracticeLaunch(sentences: Array(cacheLines.dropFirst(cacheOffset).prefix(5)))
                        }
                    }
                }
            }
            if !due.isEmpty {
                Button("今天复习 · 已译句 \(due.count)") { launch = PracticeLaunch(sentences: due, reviewing: true) }
            }
            if !recent.isEmpty {
                HStack {
                    Menu {
                        Button("全部书籍") { book = nil }
                        ForEach(Array(Set(recent.compactMap(\.bookID))).sorted(by: { $0.uuidString < $1.uuidString }), id: \.self) { id in
                            Button(recent.first { $0.bookID == id }?.bookTitle ?? "未命名") { book = id }
                        }
                    } label: { Text(book == nil ? "按书练" : (filtered.first?.bookTitle ?? "清除筛选")).lineLimit(1) }
                    Spacer()
                    Button("本周重练") { launch = PracticeLaunch(sentences: thisWeek) }.disabled(thisWeek.isEmpty)
                    Button("已译句") { list = true }
                }.font(.subheadline)
            }
        }
        .buttonStyle(.borderless).padding(.horizontal, 12).padding(.vertical, 4)
        .task { refresh() }
        .sheet(isPresented: $help, onDismiss: {
            if demoRequested {
                demoRequested = false
                launch = PracticeLaunch(sentences: [.init(sourceText: "雨がやんだ。", translatedText: "雨停了。",
                    sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "demo")])
            }
        }) {
            NavigationStack {
                List {
                    Text("每次点译都会更新缓存顺序。缓存出题每组最多五句，按译文补全原句，留在本机。清空已译句后，仍可手动从独立的翻译缓存出题。翻译后也可点「用这句练习」。先想意思，再看译文并自评。普通练习不改复习间隔。收藏方便查找，加入复习后才会出现在今天复习。")
                    Text("AI 换一道会发送本句和译文，可能计费。没有可用模型时仍可在本机练习。")
                    Button("试一题 · 雨がやんだ。") {
                        demoRequested = true
                        help = false
                    }
                }.navigationTitle("使用说明").toolbar { Button("完成") { help = false } }
            }
        }
        .sheet(isPresented: $list) {
            NavigationStack {
                List(Array(filtered.enumerated()), id: \.offset) { _, row in
                    NavigationLink {
                        PracticeSession(launch: PracticeLaunch(sentences: [row], locations: alternatives))
                    } label: {
                        VStack(alignment: .leading) { Text(row.sourceText).lineLimit(2); Text(row.bookTitle ?? "来源未知").font(.caption) }
                    }
                }.navigationTitle("已译句").toolbar { Button("完成") { list = false; refresh() } }
            }
        }
        .sheet(item: $launch, onDismiss: refresh) { item in
            PracticeSession(launch: PracticeLaunch(sentences: item.sentences, reviewing: item.reviewing, locations: alternatives))
        }
    }

    private func refresh() {
        var request = FetchDescriptor<ReadSentenceRecord>(sortBy: [SortDescriptor(\.lastReadAt, order: .reverse)])
        request.fetchLimit = 5000
        let rows = (try? context.fetch(request)) ?? []
        let states = (try? context.fetch(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate { $0.itemKind == "direct" }))) ?? []
        let keys = Set(states.filter { $0.dueAt <= Date() }.map(\.itemKey))
        let history = rows.filter {
            !$0.sourceText.isEmpty && !$0.translatedText.isEmpty && $0.providerIdentifier != "local-dictionary"
        }.map(ReadSentenceInput.init(snapshot:))
        var query = FetchDescriptor<TranslationCacheRecord>(sortBy: [SortDescriptor(\.lastAccessedAt, order: .reverse)])
        query.fetchLimit = 500
        var seen = Set<String>()
        var choices: [String: [ReadSentenceInput]] = [:]
        let places = Dictionary(grouping: history.filter { $0.bookID != nil }, by: \.sourceText)
        let lastFirst = cacheLines.first
        cacheLines = ((try? context.fetch(query)) ?? []).compactMap { row -> ReadSentenceInput? in
            let text = TranslationCacheStore.normalizedText(row.sourceText)
            guard !row.providerVersion.contains("|explain|"), row.providerIdentifier != "local-dictionary",
                  !text.isEmpty, !row.translatedText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  row.translatedText != text, LanguageCode(rawValue: row.sourceLanguageRawValue) != nil,
                  LanguageCode(rawValue: row.targetLanguageRawValue) != nil else { return nil }
            let matches = places[text, default: []].filter { $0.translatedText == row.translatedText &&
                $0.sourceLanguage == row.sourceLanguageRawValue && $0.targetLanguage == row.targetLanguageRawValue }
            var input = matches.count == 1 ? matches[0] : ReadSentenceInput(origin: "backfill", sourceText: text,
                translatedText: row.translatedText, sourceLanguage: row.sourceLanguageRawValue,
                targetLanguage: row.targetLanguageRawValue, providerIdentifier: row.providerIdentifier)
            input.date = row.lastAccessedAt
            if matches.count > 1 {
                choices[input.practiceKey] = matches.filter { $0.locatorJSON?.isEmpty == false || $0.pageIndex != nil }
            }
            return seen.insert(input.practiceKey).inserted ? input : nil
        }
        alternatives = choices
        seen.removeAll()
        if lastFirst?.practiceKey != cacheLines.first?.practiceKey || lastFirst?.date != cacheLines.first?.date { cacheOffset = 0 }
        recent = history.filter { seen.insert($0.practiceKey).inserted }
        var pending = rows.filter { keys.contains($0.sentenceKey) }
        let missing = keys.subtracting(pending.map(\.sentenceKey))
        if !missing.isEmpty {
            let extra = (try? context.fetch(FetchDescriptor<ReadSentenceRecord>())) ?? []
            pending.append(contentsOf: extra.filter { missing.contains($0.sentenceKey) })
        }
        due = pending.map(ReadSentenceInput.init(snapshot:))
        if filtered.isEmpty { book = nil }
    }
}

struct PracticeSession: View {
    let launch: PracticeLaunch
    @Environment(\.modelContext) private var context
    @Environment(\.dismiss) private var dismiss
    @State private var index = 0
    @State private var hint = 0
    @State private var revealed = false
    @State private var graded = false
    @State private var outcomes: [String] = []
    @State private var showingResult = false
    @State private var enrolled = false
    @State private var reader: LearningReaderRequest?
    @State private var notice: String?
    @State private var version = UUID()
    @State private var preparing = false
    @State private var pieces: [String] = []
    @State private var picks: [Int] = []
    @State private var right: Bool?
    @State private var entry = ""
    private var input: ReadSentenceInput { launch.sentences[index] }
    private var term: String {
        let term = ReaderPracticeRules.missingWord(input.sourceText)
        return term.count >= 2 && term != input.sourceText.trimmingCharacters(in: .whitespacesAndNewlines) ? term : ""
    }
    private var canSave: Bool { input.providerIdentifier != "demo" && LearningSettings(defaults: .standard).savesHistory }
    private var target: FSRSStateRecord? { FSRSRows.row(kind: "direct", key: input.practiceKey, in: context) }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text(input.bookTitle ?? "来源未知").font(.caption).foregroundStyle(.secondary)
                    if pieces.isEmpty {
                        if !revealed && !term.isEmpty {
                            Text(input.translatedText).font(.title3)
                            Text(input.sourceText.replacingOccurrences(of: term, with: "［____］"))
                            TextField("按译文补全原句", text: $entry).textFieldStyle(.roundedBorder)
                                .accessibilityIdentifier("practice-entry")
                            Button("确认答案") {
                                right = entry.trimmingCharacters(in: .whitespacesAndNewlines) == term
                                revealed = true; version = UUID(); preparing = false
                            }.disabled(entry.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        } else {
                            Text(input.sourceText).font(.title3)
                            if !revealed { Text("先想一想这句话的意思。").foregroundStyle(.secondary) }
                        }
                    } else {
                        Text("排回书里的原句").font(.headline)
                        Text(picks.map { pieces[$0] }.joined())
                        ForEach(pieces.indices, id: \.self) { i in
                            Button(pieces[i]) { picks.append(i) }.disabled(revealed || picks.contains(i))
                        }
                        if !revealed {
                            Button("撤回") { _ = picks.popLast() }.disabled(picks.isEmpty)
                            Button("确认答案") {
                                right = picks.map { pieces[$0] }.joined() == input.sourceText
                                revealed = true
                            }.disabled(picks.count != pieces.count)
                        }
                    }
                    if !revealed {
                        if hint > 0 { Text(term.isEmpty ? "意思提示  " + String(input.translatedText.prefix(1)) + "…" : "首字  " + String(term.prefix(1))) }
                        if hint > 1 { Text(term.isEmpty ? String(input.translatedText.prefix(3)) + "…" : "原句开头  " + String(input.sourceText.prefix(6)) + "…") }
                        HStack {
                            Button("提示") { hint += 1; version = UUID(); preparing = false }.disabled(hint == 2)
                            Button(term.isEmpty && pieces.isEmpty ? "看译文" : "看答案") { revealed = true; version = UUID(); preparing = false }
                                .accessibilityIdentifier("practice-reveal")
                        }
                        if !launch.reviewing && pieces.isEmpty {
                            Button(preparing ? "正在换题…" : "AI 换一道") { replace() }.disabled(preparing || hint > 0 || !entry.isEmpty)
                            Text("只发送原句与译文，可能计费。").font(.footnote)
                        }
                    } else {
                        if !pieces.isEmpty { Text(input.sourceText) }
                        if let right { Text(right ? (hint == 0 ? "与原句一致" : "提示后还原") : "与原句不同") }
                        Text(input.translatedText).font(.headline)
                        if !graded {
                            Text(launch.reviewing ? "复习评级" : "本次自评，不调整复习间隔").font(.caption)
                            HStack {
                                Button("不认识") { rate(.unknown) }
                                Button("模糊") { rate(.fuzzy) }
                                Button("认识") { rate(.known) }
                            }.accessibilityIdentifier("practice-rating")
                        }
                        if !launch.reviewing && canSave {
                            Button(enrolled ? "已加入复习" : "加入复习") { enroll() }.disabled(enrolled)
                                .accessibilityIdentifier("practice-enroll")
                            Button("收藏译文") { favorite() }
                        }
                        if launch.fromReader { Button("回到原文") { dismiss() } }
                        else if let id = input.bookID, input.locatorJSON != nil || input.pageIndex != nil {
                            Button("回到原文") {
                                reader = LearningReaderRequest(bookID: id, locatorJSON: input.locatorJSON, pageIndex: input.pageIndex,
                                                               region: LearningRegion.decode(input.regionJSON))
                            }
                        } else if let places = launch.locations[input.practiceKey], !places.isEmpty {
                            Menu("选择出处") {
                                ForEach(Array(places.enumerated()), id: \.offset) { i, place in
                                    Button("\(i + 1) · \(place.bookTitle ?? "未命名")" + (place.pageIndex.map { " · 第 \($0 + 1) 页" } ?? "")) {
                                        if let id = place.bookID {
                                            reader = LearningReaderRequest(bookID: id, locatorJSON: place.locatorJSON,
                                                                           pageIndex: place.pageIndex, region: LearningRegion.decode(place.regionJSON))
                                        }
                                    }
                                }
                            }
                        } else { Text("没有原书位置，可继续练习。").font(.footnote) }
                        if graded {
                            if index + 1 < launch.sentences.count {
                                Button("下一题") { index += 1; reset() }
                            } else {
                                Button("看结果") { showingResult = true }
                            }
                        }
                    }
                    if let notice { Text(notice).font(.subheadline) }
                }.buttonStyle(.bordered).padding().frame(maxWidth: .infinity, alignment: .leading)
            }.navigationTitle("\(launch.reviewing ? "今天复习" : "练习") \(index + 1) / \(launch.sentences.count)")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("完成") { dismiss() } }
        }
        .learningReaderCover($reader)
        .sheet(isPresented: $showingResult) {
            NavigationStack {
                List {
                    ForEach(["与原句一致", "提示后还原", "与原句不同", "只看答案后自评"], id: \.self) { label in
                        LabeledContent(label, value: "\(outcomes.filter { $0 == label }.count)")
                    }
                }.navigationTitle("本次结果").toolbar { Button("返回") { showingResult = false } }
            }
        }
        .onAppear {
            enrolled = target != nil
            if !launch.reviewing, !revealed, entry.isEmpty, pieces.isEmpty, hint == 0 {
                pieces = PreparedSentenceOrders.lookup(input)
            }
        }
        .onDisappear { version = UUID() }
    }

    private func reset() {
        version = UUID(); hint = 0; revealed = false; graded = false; enrolled = target != nil
        entry = ""; notice = nil; pieces = launch.reviewing ? [] : PreparedSentenceOrders.lookup(input); picks = []; right = nil; preparing = false
    }

    private func replace() {
        let token = UUID(), sentence = input
        version = token; preparing = true
        Task {
            let text = await LearningTextPorts.make(in: context).run(feature: .quiz,
                system: "只返回由原句按原顺序切成的 3 至 8 个意义片段组成的 JSON 字符串数组。保留空格，标点不单列，不改字。",
                user: sentence.sourceText + "\n译文 " + sentence.translatedText, maxOutputTokens: 450, auto: false)
            guard version == token, !revealed else { return }
            guard entry.isEmpty else { preparing = false; return }
            preparing = false
            guard let text, let parts = try? JSONDecoder().decode([String].self, from: Data(text.utf8)),
                  ReaderPracticeRules.validOrder(sentence.sourceText, pieces: parts) else {
                notice = "没有可用的新题，继续本机练习。"; return
            }
            pieces = Array(parts.dropFirst()) + [parts[0]]
            notice = nil
        }
    }

    private func enroll() {
        guard canSave, !enrolled else { return }
        do {
            let key = input.practiceKey
            if try context.fetchCount(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { $0.sentenceKey == key })) == 0 {
                guard ReadSentenceStore.record(input, in: context) != nil else { notice = "句子没有保存，请重试。"; return }
            }
            if target == nil { context.insert(FSRSStateRecord(itemKind: "direct", itemKey: key)) }
            try context.save()
            enrolled = true; notice = "已加入今天复习。"
            Task { await LearningServices.shared.refreshReminder() }
        } catch { context.rollback(); notice = "未能加入复习，请重试。" }
    }

    private func rate(_ grade: ReviewGrade) {
        guard !graded else { return }
        let outcome = right.map { $0 ? (hint == 0 ? "与原句一致" : "提示后还原") : "与原句不同" } ?? "只看答案后自评"
        guard canSave || launch.reviewing else {
            outcomes.append(outcome); graded = true; notice = "本次练习不留记录。"; return
        }
        let stamp = Date()
        do {
            if launch.reviewing {
                guard let row = target, row.dueAt <= stamp else { notice = "本句已评过。"; return }
                let minutes = JerreaderFSRSScheduler.minutes(from: stamp)
                let start = row.reps == 0 ? JerreaderFSRSCard.new(atMinutes: minutes) : FSRSRows.card(row)
                FSRSRows.apply(JerreaderFSRSScheduler.app.review(start, grade: FSRSRows.grade(grade), atMinutes: minutes), to: row)
                row.reps += 1; row.updatedAt = stamp
                if grade == .unknown { row.lapses += 1 }
            }
            let set = QuizSetRecord(at: stamp)
            set.scopeJson = launch.reviewing ? "{\"direct\":\"review\"}" : "{\"direct\":\"practice\"}"
            set.status = "done"; set.finishedAt = stamp; set.questionCount = 1
            let question = QuizQuestionRecord(setId: set.id, at: stamp)
            question.type = right == nil ? "recall" : (pieces.isEmpty ? "cloze" : "restore_order")
            question.sentenceKey = input.practiceKey; question.status = "answered"
            question.questionHash = input.practiceKey
            question.payloadJson = String(decoding: try JSONEncoder().encode([input.sourceText, input.translatedText]), as: UTF8.self)
            let answer = QuizAnswerRecord(questionId: question.id, setId: set.id, at: stamp)
            answer.grade = grade.rawValue; answer.usedHint = hint > 0; answer.correct = right ?? false
            context.insert(set); context.insert(question); context.insert(answer)
            try context.save()
            if launch.reviewing { Task { await LearningServices.shared.refreshReminder() } }
            outcomes.append(outcome)
            graded = true; notice = launch.reviewing ? "已安排下次复习。" : "已记录本次练习。"
        } catch { context.rollback(); notice = "保存失败，请重试。" }
    }

    private func favorite() {
        guard let source = LanguageCode(rawValue: input.sourceLanguage), let target = LanguageCode(rawValue: input.targetLanguage) else { return }
        do {
            let result = TranslationResult(sourceText: input.sourceText, translatedText: input.translatedText, sourceLanguage: source,
                targetLanguage: target, providerIdentifier: input.providerIdentifier, providerVersion: "", isFromCache: true)
            _ = try TranslationFavoriteStore(modelContext: context).setFavorite(true, bookID: input.bookID ?? TranslateToolView.standaloneBookID,
                bookTitle: input.bookTitle ?? "翻译工具", locatorJSON: input.locatorJSON, result: result)
            notice = "已收藏译文。"
        } catch { notice = "未能收藏，请重试。" }
    }
}
