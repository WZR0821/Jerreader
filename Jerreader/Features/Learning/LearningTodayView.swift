import SwiftData
import SwiftUI

/// 学习 › 今天 (SPEC §7.2): one filled button, 在读, 最近收下 and a row to 词句本;
/// it fits one screen of a 932 pt phone.
struct LearningTodayView: View {
    /// 词句本 › (the hub switches its page).
    var openNotebook: () -> Void
    var openPractice: () -> Void
    @Environment(\.phoneDockInset) private var dockInset

    @Environment(\.modelContext) private var modelContext
    @Environment(\.learningOpenLibrary) private var openLibrary
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var overview = LearningOverview()
    @State private var loaded = false
    @State private var reader: LearningReaderRequest?
    @Environment(\.learningTranslationSettings) private var translationSettings
    // 2.10.0 (R3): the two cards that only appear with something in them, and the demo.
    @State private var suggestedWords = 0
    @State private var suggestedGrammar = 0
    @State private var showOrganize = false
    @State private var cutoff = Date()
    @State private var batchCount = 0
    @State private var organizeTask: LearningTaskRecord?
    @State private var currentSet: QuizSetRecord?
    @State private var quizProgress = ""
    @State private var sourceDetail = "用翻译缓存或收藏出题"
    @State private var hasMaterial = false
    @State private var aiConfigured = false
    @State private var demoOffered = false
    @State private var demoPresent = false
    @State private var demoWriteFailed = false
    @State private var confirmDemoClear = false
    @State private var showAISetup = false

    var body: some View {
        // Its own page rather than `LearningPage`: tighter spacing, so the main
        // elements stay on one screen of a 932 pt phone.
        ScrollView {
            VStack(alignment: .leading, spacing: 7) {
                if let set = currentSet, set.status == "doing" { resumeCard(set) }
                if loaded && !overview.isEmpty { reviewCard }
                if let set = currentSet, set.status == "ready" { resumeCard(set) }
                if loaded && overview.isEmpty && !hasMaterial && currentSet == nil { guideCard }
                if hasMaterial || !overview.isEmpty || currentSet != nil {
                    quizRow(LearningLoop.ai, detail: sourceDetail, action: "出题", id: "today-quiz-make") { QuizSetupView() }
                }
                if overview.isEmpty { demoCard }
                suggestionsCard
                if !overview.isEmpty {
                    if demoPresent { demoCard }
                    readingSection
                    recentSection
                    notebookRow
                }
                if batchCount > 0 || organizeTask != nil { organizeRow }
                shortcuts
            }
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, 8)
            .padding(.bottom, dockInset > 0 ? dockInset + 25 : 8)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(LearningActionStyle())
#if DEBUG
        .safeAreaInset(edge: .bottom, spacing: 0) { Color.clear.frame(height: Self.fixtureShorter) }
#endif
        .accessibilityIdentifier("learning-today")
        .learningReaderCover($reader)
        .alert("清除演示数据？", isPresented: $confirmDemoClear) {
            Button("确认清除", role: .destructive) {
                do { try DemoLearningSeed(context: modelContext).clear() }
                catch { demoWriteFailed = true }
                refresh()
            }
            Button("取消", role: .cancel) {}
        } message: { Text("演示题组、建议、收藏和复习进度将移除。真实收藏与笔记保留。") }
        .alert("演示数据未能保存", isPresented: $demoWriteFailed) {
            Button("好", role: .cancel) {}
        } message: {
            Text("本次操作未完成，原有学习记录已保留。请稍后重试。")
        }
        .sheet(isPresented: $showAISetup) {
            NavigationStack { if let translationSettings { AIModelsView(store: translationSettings) } }
                .environment(\.phoneDockInset, 0)
        }
        .task {
            while !Task.isCancelled {
                refresh()
                do { try await Task.sleep(for: .seconds(30)) } catch { return }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in refresh() }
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

    private var organizeRow: some View {
        HStack {
            Text(organizeTask?.state == "failed" ? "整理失败，已保留原句。" :
                 organizeTask?.state == "succeeded" ? "整理完成" : "从已译句中提取词和语法点")
                .font(.subheadline).foregroundStyle(JerreaderTheme.secondaryText)
            Spacer()
            Button("AI 整理") {
                if aiConfigured { showOrganize = true } else { showAISetup = true }
            }
            .disabled(batchCount == 0 || organizeTask?.state == "queued" || organizeTask?.state == "running")
            .sheet(isPresented: $showOrganize) {
                OrganizeSelection(before: cutoff) { book, keys, batches in
                    organizeTask = LearningServices.shared.automation?.organizeNow(bookID: book, before: cutoff, batches: batches, confirmed: keys)
                }
                .environment(\.phoneDockInset, 0)
            }
        }
        .jerreaderPaperCard(padding: 12, radius: JerreaderRadius.card)
    }

    private func refreshLearningCards() {
        if !showOrganize {
            let before = Date()
            let count = (try? modelContext.fetchCount(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate {
                $0.organizedAt == nil && $0.origin != "page" && $0.providerIdentifier != "demo" && $0.firstReadAt < before
            }))) ?? 0
            cutoff = before
            let per = OrganizePrompt.sentencesPerRequest
            batchCount = min(OrganizeTaskHandler.defaultMaxBatches, (count + per - 1) / per)
        }
        func count(_ status: String, _ kind: String) -> Int {
            (try? modelContext.fetchCount(FetchDescriptor<LearningItemRecord>(
                predicate: #Predicate { $0.status == status && $0.kind == kind }
            ))) ?? 0
        }
        suggestedWords = count("suggested", "word")
        suggestedGrammar = count("suggested", "grammar")
        currentSet = QuizAnswering.openSet(in: modelContext)
        if let set = currentSet {
            let total = set.questionCount
            let answered = max(0, total - QuizAnswering.pending(set: set, in: modelContext).count)
            let feedback = (try? QuizAnswering(context: modelContext).feedback(for: set)) != nil
            let position = min(total, answered + (feedback ? 0 : 1))
            quizProgress = set.status == "doing" ? "第 \(position)/\(total) 题 · 已答 \(answered) 题" : "共 \(total) 题 · 离线可做"
        }
        do {
            let cache = try QuizSources.seeds(QuizScope(), in: modelContext)
            let saved = try QuizSources.seeds(QuizScope(source: .favorites), in: modelContext)
            let cacheCount = QuizPlanner.plan(cache, count: cache.count).count
            let savedCount = QuizPlanner.plan(saved, count: saved.count).count
            hasMaterial = cacheCount + savedCount > 0
            sourceDetail = "可用 · 翻译缓存 \(cacheCount) · 收藏 \(savedCount)"
        } catch {
            hasMaterial = true
            sourceDetail = "材料未能读取，进入出题重新核对"
        }
        aiConfigured = translationSettings.map { LearningAIAvailability.isConfigured($0) } ?? false
        demoOffered = DemoLearningSeed.isOffered(in: modelContext, aiConfigured: aiConfigured)
        demoPresent = DemoLearningSeed.hasDemo(in: modelContext)
    }

    // MARK: 昨天读到的 / AI 今日一组 / 演示 (2.10.0 R3)

    @ViewBuilder
    private var suggestionsCard: some View {
        if LearningTodayCards.showsSuggestions(suggestedCount: suggestedWords + suggestedGrammar) {
            VStack(alignment: .leading, spacing: 8) {
                Text("整理建议").font(.headline)
                Text(LearningTodayCards.suggestionSummary(words: suggestedWords, grammar: suggestedGrammar))
                    .font(.subheadline).foregroundStyle(JerreaderTheme.secondaryText).accessibilityIdentifier("today-suggestions-summary")
                HStack(spacing: 8) {
                    Button(suggestedGrammar == 0 ? "收藏全部词" : suggestedWords == 0 ? "全部存入语法库" : "收藏词并存入语法库") {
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

    private func resumeCard(_ set: QuizSetRecord) -> some View {
        let title = set.scopeJson == DemoLearningSeed.demoScopeJson ? "演示题组" :
            (TaskPayload.object(set.scopeJson)["source"] as? String == "favorites" ? "收藏题组" : "翻译缓存题组")
        return quizRow(title, detail: quizProgress, action: set.status == "doing" ? "继续答题" : "开始已备题",
                       id: "today-quiz-start") { QuizSessionView(set: set) }
    }

    private var shortcuts: some View {
        LearningFlowLayout(spacing: 8) {
            Button(LearningLoop.local, action: openPractice).accessibilityIdentifier("today-local")
            NavigationLink("成长报告") { ReadingGrowthView() }.accessibilityIdentifier("today-growth")
            if let translationSettings {
                NavigationLink("学习设置") { LearningAISettingsView(translationSettings: translationSettings) }
                    .accessibilityIdentifier("today-settings")
            }
            if demoOffered && !demoPresent && !overview.isEmpty { demoButton }
        }
        .font(.subheadline)
        .buttonStyle(LearningOutlineButtonStyle(compact: true))
    }

    private func quizRow<Destination: View>(
        _ title: String, detail: String, action: String, id: String, @ViewBuilder destination: () -> Destination
    ) -> some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline)
                Text(detail).font(.footnote).foregroundStyle(JerreaderTheme.secondaryText)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            NavigationLink { destination() } label: { Text(action) }
                .buttonStyle(LearningOutlineButtonStyle(compact: true)).accessibilityIdentifier(id)
        }
        .padding(.horizontal, 12).padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
    }

    private var demoButton: some View {
        Button(demoPresent ? "清除演示" : "看演示") {
            if demoPresent { confirmDemoClear = true; return }
            let seed = DemoLearningSeed(context: modelContext)
            do {
                try seed.seed()
            } catch {
                demoWriteFailed = true
            }
            refresh()
        }
        .buttonStyle(LearningOutlineButtonStyle(compact: true)).accessibilityIdentifier("today-demo")
    }

    @ViewBuilder
    private var demoCard: some View {
        if demoOffered || demoPresent {
            HStack(spacing: 10) {
                Text(demoPresent ? "演示数据（自写样句）" : "没有配置 AI？先看看整理出来是什么样")
                    .font(.subheadline).foregroundStyle(JerreaderTheme.secondaryText).frame(maxWidth: .infinity, alignment: .leading)
                demoButton
            }
            .padding(.horizontal, 12).padding(.vertical, 8)
            .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
        }
    }

    // MARK: 复习

    private var reviewCard: some View {
        let summary = overview.summary
        let done = !summary.hasWork && summary.reviewed > 0
        let layout = typeSize >= .xxLarge ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 10))
        let cap: CGFloat = typeSize >= .xxLarge ? 64 : 34
        let span: CGFloat = done ? 174 : typeSize >= .xxLarge ? 166 : 138
        return VStack(spacing: 0) {
            Color.clear.frame(height: cap + span)
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("今天复习").font(.headline)
                    Spacer(minLength: 4)
                    Text("已复习 \(summary.reviewed) 张").font(.subheadline.monospacedDigit())
                }
                Canvas { context, size in
                    let n = min(max(1, summary.total), max(1, Int(size.width / 2)))
                    let step = size.width / CGFloat(n)
                    for i in 0..<n {
                        let bar = CGRect(x: step * CGFloat(i), y: 0, width: max(1, step - min(step * 0.2, 3)), height: size.height)
                        let ink = Double(i) < summary.fraction * Double(n) ? JerreaderTheme.accent : JerreaderTheme.text.opacity(0.15)
                        context.fill(Path(roundedRect: bar, cornerRadius: 2), with: .color(ink))
                    }
                }
                .frame(height: 7).accessibilityElement(children: .ignore)
                .accessibilityLabel("今天已复习 \(summary.reviewed) 张，共 \(summary.total) 张")
                .accessibilityIdentifier("today-ring")
                layout {
                    if summary.hasWork {
                        NavigationLink {
                            ReviewSessionView(mode: .mixed, bookID: nil, bookTitle: nil, showsIntro: false)
                        } label: { Text(summary.buttonTitle).frame(maxWidth: .infinity) }
                        .buttonStyle(LearningActionStyle(kind: .filled))
                        .accessibilityIdentifier("today-start-review")
                    }
                    NavigationLink("自己选") { ReviewPickerView() }
                        .buttonStyle(LearningActionStyle(kind: .tinted))
                        .accessibilityIdentifier("today-manual-review")
                }
            }
            .padding(.horizontal, 17).padding(.vertical, 12)
            .frame(minHeight: done ? 66 : 118)
            .background { TodayLip() }
        }
        .background {
            TodayDividers(overview: overview, cap: cap, done: done)
        }
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.35), value: done)
    }

    private func smallHeading(_ title: String) -> some View {
        Text(title)
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(JerreaderTheme.text)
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
        return VStack(spacing: 0) {
            HStack(spacing: 10) {
                LibraryBookCoverView(book: book)
                    .frame(width: 60, height: 86)
                    .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
                VStack(alignment: .leading, spacing: 3) {
                    Text(book.title)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(typeSize.isAccessibilitySize ? nil : 2)
                    HStack(spacing: 6) {
                        LearningChip(text: book.format == .comic ? "漫画" : "书", tint: JerreaderTheme.secondaryText)
                        Text("\(Int((book.lastReadProgress * 100).rounded()))%")
                            .font(.caption)
                            .foregroundStyle(JerreaderTheme.secondaryText)
                    }
                    Text("待复习 \(row.due) · 词句 \(row.total)")
                        .font(.caption)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            StoreShelf().accessibilityHidden(true)
            LearningActions {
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
            .padding(.leading, typeSize.isAccessibilitySize ? 0 : 70)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .accessibilityElement(children: .contain)
    }

    // MARK: 最近收下

    private var recentSection: some View {
        VStack(alignment: .leading, spacing: 4) {
            VStack(alignment: .leading, spacing: 8) {
                LearningFlowLayout(spacing: 6) {
                    Text("新收 \(overview.newlyCollectedCount)")
                        .font(.subheadline.weight(.semibold))
                        .accessibilityIdentifier("today-new-count")
                    if overview.newTags.isEmpty {
                        Text("上次复习之后收下的词会出现在这里。")
                            .font(.footnote)
                            .foregroundStyle(JerreaderTheme.text)
                    } else {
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
                    .foregroundStyle(JerreaderTheme.text)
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
            Text("在书或漫画里点译，收藏词或句子就能开始复习。只想练习，也可以用翻译缓存。")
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
            NavigationLink("学习怎么用") { AppGuideView(learning: true) }
                .font(.footnote).accessibilityIdentifier("today-learning-guide")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .jerreaderPaperCard(padding: JerreaderSpacing.md, radius: JerreaderRadius.card)
    }
}

/// A word as a small tag; `plus` marks one a tap collects.
struct LearningTagLabel: View {
    let text: String
    var plus = false
    var selected = false

    var body: some View {
        HStack(spacing: 4) {
            Text(text).font(.subheadline.weight(.medium)).lineLimit(1)
            if plus {
                Text("＋").font(.subheadline.weight(.bold)).foregroundStyle(JerreaderTheme.accent)
            }
        }
        .foregroundStyle(selected ? JerreaderTheme.onPrimaryAction : JerreaderTheme.text)
        .padding(.horizontal, 10)
        .frame(minHeight: 32)
        .background(selected ? JerreaderTheme.accent : JerreaderTheme.accent.opacity(0.10), in: Capsule())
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
    var locations: [String: [ReadSentenceInput]] = [:]
}

struct RecentPracticePanel: View {
    var barLook = StoreAppearance()
    @Environment(\.modelContext) private var context
    @State private var cacheOffset = 0
    @State private var alternatives: [String: [ReadSentenceInput]] = [:]
    @State private var playable = Set<String>()
    @State private var cacheLines: [ReadSentenceInput] = []
    @State private var recent: [ReadSentenceInput] = []
    @State private var due: [ReadSentenceInput] = []
    @State private var launch: PracticeLaunch?
    @State private var book: UUID?
    @State private var list = false
    private var listed: [ReadSentenceInput] { recent.filter { book == nil || $0.bookID == book } }
    private var filtered: [ReadSentenceInput] { listed.filter { playable.contains($0.practiceKey) } }
    private var thisWeek: [ReadSentenceInput] {
        var calendar = Calendar.current
        calendar.firstWeekday = 2
        let start = calendar.dateInterval(of: .weekOfYear, for: Date())?.start ?? .distantPast
        return Array(filtered.filter { $0.date >= start }.prefix(5))
    }

    @Environment(\.accessibilityReduceMotion) private var reduce
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var swap: Task<Void, Never>?
    @State private var turning = false
    private var barInk: Color {
        barLook.dark ? JerreaderTheme.text : barLook.palette.shelfLabelText.storeColor
    }

    private func secondaryLabel(_ title: String) -> some View {
        Text(title).lineLimit(1).minimumScaleFactor(0.7).frame(maxWidth: .infinity)
    }

    private var sample: String {
        cacheLines.dropFirst(cacheOffset).first?.sourceText ?? filtered.first?.sourceText ?? "雨がやんだ。"
    }

    private func shuffle() {
        swap?.cancel()
        let next = cacheOffset + 5 < cacheLines.count ? cacheOffset + 5 : 0
        swap = Task { @MainActor in
            if !reduce {
                withAnimation(.timingCurve(0.4, 0, 0.6, 1, duration: 0.42)) { turning = true }
                try? await Task.sleep(for: .milliseconds(420))
            }
            guard !Task.isCancelled else { return }
            cacheOffset = next < cacheLines.count ? next : 0
            turning = false
            let group = Array(cacheLines.dropFirst(cacheOffset).prefix(5))
            if !group.isEmpty { launch = PracticeLaunch(sentences: group) }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                if !recent.isEmpty {
                    Menu {
                        Button("全部书籍") { book = nil }
                        ForEach(Array(Set(recent.compactMap(\.bookID))).sorted(by: { $0.uuidString < $1.uuidString }), id: \.self) { id in
                            Button(recent.first { $0.bookID == id }?.bookTitle ?? "未命名") { book = id }
                        }
                    } label: { Text(book == nil ? "按书练" : (filtered.first?.bookTitle ?? "清除筛选")).lineLimit(1) }
                    Button("已译句") { list = true }
                }
                Spacer(minLength: 0)
                NavigationLink { AppGuideView(learning: true) } label: { Text("使用说明").underline() }
                    .accessibilityIdentifier("practice-help")
            }.font(.subheadline.weight(.semibold)).padding(.horizontal, 10).frame(minHeight: 44)
                // In the dark the clip bar is a board of the theme, not the pale label.
                .foregroundStyle(barInk)
                .tint(barInk)
                .background(StorePanel(kind: barLook.dark ? .panel : .label))
            PracticeManuscript(source: sample, prompt: cacheLines.dropFirst(cacheOffset).first?.translatedText ?? filtered.first?.translatedText ?? "雨停了。").modifier(PaperTurn(degrees: turning ? 88 : 0))
            HStack(spacing: 8) {
                Button { launch = PracticeLaunch(sentences: Array(filtered.prefix(5))) } label: {
                    Text("练最近译句").frame(maxWidth: .infinity)
                }
                .buttonStyle(LearningActionStyle(kind: .filled, minHeight: 46))
                .disabled(filtered.isEmpty || turning).accessibilityIdentifier("practice-recent")
                if cacheLines.count > 5 {
                    Button(action: shuffle) {
                        Image(systemName: "arrow.triangle.2.circlepath").font(.title3)
                            .frame(width: 46, height: 46).background(.regularMaterial, in: Circle())
                    }.accessibilityLabel("换一组").disabled(turning)
                }
            }
            // Two to a row at one width; large text takes a single column.
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: typeSize >= .xxLarge ? 1 : 2), spacing: 8) {
                if !cacheLines.isEmpty {
                    Button {
                        cacheOffset = 0
                        launch = PracticeLaunch(sentences: Array(cacheLines.prefix(5)))
                    } label: { secondaryLabel("从翻译缓存出题") }
                    .accessibilityIdentifier("practice-cache")
                }
                if !recent.isEmpty {
                    Button { launch = PracticeLaunch(sentences: thisWeek) } label: { secondaryLabel("本周重练") }
                        .disabled(thisWeek.isEmpty)
                }
                if !due.isEmpty {
                    Button { launch = PracticeLaunch(sentences: due, reviewing: true) } label: {
                        secondaryLabel("今天复习 · 已译句 \(due.count)")
                    }
                }
                Button {
                    launch = PracticeLaunch(sentences: [.init(sourceText: "雨がやんだ。", translatedText: "雨停了。",
                        sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "demo")])
                } label: { secondaryLabel("试一题") }
                .accessibilityIdentifier("practice-try")
            }
            .buttonStyle(LearningActionStyle(kind: .tinted, horizontalInset: 6, minHeight: 36)).disabled(turning)
        }
        .tint(JerreaderTheme.text).buttonStyle(.borderless)
        .padding(12).background(StorePanel(kind: .hero))
        .onDisappear { swap?.cancel(); turning = false }
        .task(id: book) { refresh() }
        .onReceive(NotificationCenter.default.publisher(for: .learningDataChanged)) { _ in refresh() }
        .sheet(isPresented: $list) {
            NavigationStack {
                // Rows stay lazy: the history can run to thousands.
                List {
                    ForEach(Array(listed.enumerated()), id: \.offset) { i, row in
                        NavigationLink {
                            PracticeSession(launch: PracticeLaunch(sentences: [row], locations: alternatives))
                        } label: {
                            VStack(alignment: .leading) { Text(row.sourceText).lineLimit(2); Text(row.bookTitle ?? "来源未知").font(.caption) }
                        }
                        .disabled(!playable.contains(row.practiceKey))
                        .listRowBackground(StoreGroupPanel(top: i == 0, bottom: i == listed.count - 1))
                    }
                    .listSectionSeparator(.hidden)
                }
                .listStyle(.grouped)
                .padding(.horizontal, 16)
                .scrollContentBackground(.hidden)
                .background(JerreaderCanvasBackground())
                .navigationTitle("已译句")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("完成") { list = false; refresh() } }
            }
        }
        .sheet(item: $launch, onDismiss: refresh) { item in
            PracticeSession(launch: PracticeLaunch(sentences: item.sentences, reviewing: item.reviewing, locations: alternatives))
                .environment(\.phoneDockInset, 0)
        }
    }

    private func refresh() {
        var request = FetchDescriptor<ReadSentenceRecord>(sortBy: [SortDescriptor(\.lastReadAt, order: .reverse)])
        request.fetchLimit = 5000
        let rows = (try? context.fetch(request)) ?? []
        let states = (try? context.fetch(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate { $0.itemKind == "direct" }))) ?? []
        let keys = Set(states.filter { $0.dueAt <= Date() }.map(\.itemKey))
        let blocked = try? QuizSources.blocked(in: context)
        func allows(_ text: String, _ translation: String, _ language: String) -> Bool {
            QuizTextGate.admits(text, translation, language) && blocked?.contains(QuizTextGate.blockedKey(text)) == false
        }
        let pages = Set(rows.filter { $0.origin == "page" }.map(\.sourceText))
        let history = rows.filter {
            $0.origin != "page" && $0.providerIdentifier != "demo" && !$0.sourceText.isEmpty && !$0.translatedText.isEmpty && $0.providerIdentifier != "local-dictionary"
        }.map(ReadSentenceInput.init(snapshot:))
        var query = FetchDescriptor<TranslationCacheRecord>(sortBy: [SortDescriptor(\.lastAccessedAt, order: .reverse)])
        query.fetchLimit = 500
        var seen = Set<String>()
        var choices: [String: [ReadSentenceInput]] = [:]
        let places = Dictionary(grouping: history.filter { $0.bookID != nil }, by: \.sourceText)
        let lastFirst = cacheLines.first
        cacheLines = ((try? context.fetch(query)) ?? []).compactMap { row -> ReadSentenceInput? in
            let text = TranslationCacheStore.normalizedText(row.sourceText)
            guard row.providerIdentifier != "demo", !row.providerVersion.contains("|explain|"), row.providerIdentifier != "local-dictionary",
                  !text.isEmpty, !row.translatedText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  allows(text, row.translatedText, row.sourceLanguageRawValue), LanguageCode(rawValue: row.sourceLanguageRawValue) != nil,
                  LanguageCode(rawValue: row.targetLanguageRawValue) != nil else { return nil }
            let matches = places[text, default: []].filter { $0.translatedText == row.translatedText &&
                $0.sourceLanguage == row.sourceLanguageRawValue && $0.targetLanguage == row.targetLanguageRawValue &&
                $0.providerIdentifier == row.providerIdentifier && (book == nil || $0.bookID == book) }
            if matches.isEmpty && (book != nil || pages.contains(text)) { return nil }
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
        playable = Set(recent.filter { allows($0.sourceText, $0.translatedText, $0.sourceLanguage) }.map(\.practiceKey))
        var pending = rows.filter { keys.contains($0.sentenceKey) }
        let missing = keys.subtracting(pending.map(\.sentenceKey))
        if !missing.isEmpty {
            let extra = (try? context.fetch(FetchDescriptor<ReadSentenceRecord>())) ?? []
            pending.append(contentsOf: extra.filter { missing.contains($0.sentenceKey) })
        }
        due = pending.filter { (book == nil || $0.bookID == book) && $0.providerIdentifier != "demo" &&
            allows($0.sourceText, $0.translatedText, $0.sourceLanguage) }
            .map(ReadSentenceInput.init(snapshot:))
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
    @State private var forecast: ReviewForecast?
    @State private var outcomes: [String] = []
    @State private var showingResult = false
    @State private var saved = false
    @State private var confirmChange = false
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

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text(input.bookTitle ?? "来源未知").font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                    questionPart
                    if !revealed { helpActions } else { answerActions }
                    if let notice { Text(notice).font(.subheadline) }
                }
                .buttonStyle(LearningActionStyle(kind: .tinted))
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(JerreaderSpacing.md)
                .background(StorePanel())
                .padding(.horizontal, JerreaderTheme.pagePadding)
                .padding(.vertical, JerreaderSpacing.md)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .background(JerreaderCanvasBackground())
            .navigationTitle("\(launch.reviewing ? "今天复习" : "练习") \(index + 1) / \(launch.sentences.count)")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("完成") { dismiss() } }
        }
        .learningReaderCover($reader)
        .sheet(isPresented: $showingResult) {
            NavigationStack {
                StoreSettingsList {
                    Section {
                        ForEach(["与原句一致", "提示后还原", "与原句不同", "只看答案后自评"], id: \.self) { label in
                            LabeledContent(label) { Text("\(outcomes.filter { $0 == label }.count)").foregroundStyle(JerreaderTheme.secondaryText) }
                        }
                    }
                }
                .scrollContentBackground(.hidden)
                .background(JerreaderCanvasBackground())
                .navigationTitle("本次结果")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("返回") { showingResult = false } }
            }
        }
        .onAppear {
            saved = isFavorite()
            if !launch.reviewing, !revealed, entry.isEmpty, pieces.isEmpty, hint == 0 {
                pieces = PreparedSentenceOrders.lookup(input)
            }
        }
        .onDisappear { version = UUID() }
    }

    @ViewBuilder private var questionPart: some View {
        if pieces.isEmpty {
            if !revealed && !term.isEmpty {
                Text(input.translatedText).font(.title3)
                Text(input.sourceText.replacingOccurrences(of: term, with: "［____］"))
                TextField("按译文补全原句", text: $entry)
                    .padding(.horizontal, 14).padding(.vertical, 10).frame(minHeight: 44)
                    .background(JerreaderTheme.mutedSurface, in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
                    .accessibilityIdentifier("practice-entry")
                Button {
                    right = entry.trimmingCharacters(in: .whitespacesAndNewlines) == term
                    revealAnswer(); version = UUID(); preparing = false
                } label: { Text("确认答案").frame(maxWidth: .infinity) }
                .buttonStyle(LearningActionStyle(kind: .filled))
                .disabled(entry.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            } else {
                Text(input.sourceText).font(.title3)
                if !revealed { Text("先想一想这句话的意思。").foregroundStyle(JerreaderTheme.secondaryText) }
            }
        } else {
            Text("排回书里的原句").font(.headline)
            Text(picks.map { pieces[$0] }.joined())
            LearningFlowLayout(spacing: 8) {
                ForEach(pieces.indices, id: \.self) { i in
                    Button(pieces[i]) { picks.append(i) }.disabled(revealed || picks.contains(i))
                }
            }
            if !revealed {
                HStack(spacing: 8) {
                    Button { _ = picks.popLast() } label: { Text("撤回").frame(maxWidth: .infinity) }
                        .disabled(picks.isEmpty)
                    Button {
                        right = picks.map { pieces[$0] }.joined() == input.sourceText
                        revealAnswer()
                    } label: { Text("确认答案").frame(maxWidth: .infinity) }
                    .buttonStyle(LearningActionStyle(kind: .filled))
                    .disabled(picks.count != pieces.count)
                }
            }
        }
    }

    @ViewBuilder private var helpActions: some View {
        if hint > 0 { Text(term.isEmpty ? "意思提示  " + String(input.translatedText.prefix(1)) + "…" : "首字  " + String(term.prefix(1))) }
        if hint > 1 { Text(term.isEmpty ? String(input.translatedText.prefix(3)) + "…" : "原句开头  " + String(input.sourceText.prefix(6)) + "…") }
        HStack(spacing: 8) {
            Button { hint += 1; version = UUID(); preparing = false } label: { Text("提示").frame(maxWidth: .infinity) }
                .disabled(hint == 2)
            Button { revealAnswer(); version = UUID(); preparing = false } label: {
                Text(term.isEmpty && pieces.isEmpty ? "看译文" : "看答案").frame(maxWidth: .infinity)
            }
            // The main button only where there is no 确认答案 above.
            .buttonStyle(LearningActionStyle(kind: term.isEmpty && pieces.isEmpty ? .filled : .tinted))
            .accessibilityIdentifier("practice-reveal")
        }
        if !launch.reviewing && input.providerIdentifier != "demo" && ReaderPracticeRules.canOrder(input.sourceText) {
            Button(preparing ? "正在换题…" : "AI 换一道") {
                if entry.isEmpty && picks.isEmpty { replace() } else { confirmChange = true }
            }
            .disabled(preparing)
            .confirmationDialog("换题成功后放弃当前输入？", isPresented: $confirmChange, titleVisibility: .visible) {
                Button("确认换题") { replace() }
                Button("取消", role: .cancel) {}
            } message: { Text("将发送本句和译文，可能产生费用。换题失败会保留你的答案。") }
            Text("只发送原句与译文，可能计费。").font(.footnote).foregroundStyle(JerreaderTheme.secondaryText)
        }
    }

    @ViewBuilder private var answerActions: some View {
        if !pieces.isEmpty { Text(input.sourceText) }
        if let right { Text(right ? (hint == 0 ? "与原句一致" : "提示后还原") : "与原句不同") }
        Text(input.translatedText).font(.headline)
        if !graded {
            Text(launch.reviewing ? "复习评级" : "本次自评，不调整复习间隔").font(.caption)
            if launch.reviewing, let forecast {
                ForecastButtons(forecast: forecast, pick: rate)
                    .accessibilityIdentifier("practice-rating")
            } else {
                HStack(spacing: 8) {
                    ForEach(ReviewGrade.allCases, id: \.rawValue) { grade in
                        Button { rate(grade) } label: { Text(grade.title).frame(maxWidth: .infinity) }
                    }
                }.accessibilityIdentifier("practice-rating")
            }
        }
        LearningActions {
            if !launch.reviewing && input.providerIdentifier != "demo" {
                Button(saved ? "取消收藏" : "收藏译文") { favorite() }
                    .accessibilityIdentifier("practice-favorite")
            }
            if let id = input.bookID, input.locatorJSON != nil || input.pageIndex != nil {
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
        }
        if graded {
            if index + 1 < launch.sentences.count {
                Button { index += 1; reset() } label: { Text("下一题").frame(maxWidth: .infinity) }
                    .buttonStyle(LearningActionStyle(kind: .filled))
            } else {
                Button { showingResult = true } label: { Text("看结果").frame(maxWidth: .infinity) }
                    .buttonStyle(LearningActionStyle(kind: .filled))
            }
        }
    }

    private func reset() {
        version = UUID(); hint = 0; revealed = false; graded = false; saved = isFavorite()
        entry = ""; notice = nil; pieces = launch.reviewing ? [] : PreparedSentenceOrders.lookup(input); picks = []; right = nil; preparing = false
    }

    private func replace() {
        guard !preparing else { return }
        let token = UUID(), sentence = input, previousEntry = entry, previousPicks = picks
        version = token; preparing = true
        Task {
            let text = await LearningTextPorts.make(in: context).run(feature: .quiz,
                system: ReaderPracticeRules.orderPrompt,
                user: sentence.sourceText + "\n译文 " + sentence.translatedText, maxOutputTokens: 450, auto: false)
            guard version == token, !revealed else { return }
            guard entry == previousEntry, picks == previousPicks else { preparing = false; return }
            preparing = false
            guard let text, let parts = ReaderPracticeRules.order(sentence.sourceText, response: text) else {
                notice = "没有可用的新题，继续本机练习。"; return
            }
            entry = ""; picks = []; hint = 0
            pieces = Array(parts.dropFirst()) + [parts[0]]
            notice = nil
        }
    }

    private func isFavorite() -> Bool {
        guard let source = LanguageCode(rawValue: input.sourceLanguage), let target = LanguageCode(rawValue: input.targetLanguage) else { return false }
        return TranslationFavoriteStore(modelContext: context).isFavorite(bookID: input.bookID ?? TranslateToolView.standaloneBookID,
            sourceText: input.sourceText, sourceLanguage: source, targetLanguage: target, pageIndex: input.pageIndex)
    }

    private func revealAnswer() {
        if launch.reviewing {
            let start = FSRSRows.scheduledCard(kind: "direct", key: input.practiceKey, in: context)
            forecast = ReviewForecast(start, atMinutes: JerreaderFSRSScheduler.minutes(from: Date()))
        }
        revealed = true
    }

    private func rate(_ grade: ReviewGrade) {
        guard !graded else { return }
        let outcome = right.map { $0 ? (hint == 0 ? "与原句一致" : "提示后还原") : "与原句不同" } ?? "只看答案后自评"
        guard canSave || launch.reviewing else {
            outcomes.append(outcome); graded = true; notice = "本次练习不留记录。"; return
        }
        let stamp = Date()
        do {
            if launch.reviewing, try !LearningStore.advanceDirectIfDue(input.practiceKey, grade: grade, at: stamp, forecast: forecast, in: context) {
                graded = true
                notice = "本句已评过或已移出复习，已跳过。"
                return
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
            _ = try TranslationFavoriteStore(modelContext: context).setFavorite(!saved, bookID: input.bookID ?? TranslateToolView.standaloneBookID,
                bookTitle: input.bookTitle ?? "翻译工具", locatorJSON: input.locatorJSON, result: result,
                comic: input.pageIndex.map { .init(pageIndex: $0, regionJSON: input.regionJSON) })
            saved = isFavorite()
            notice = saved ? "已收藏，可在今天复习。" : "已取消收藏。"
            LearningChange.post()
            Task { await LearningServices.shared.refreshReminder() }
        } catch { notice = "未能收藏，请重试。" }
    }
}


private struct OrganizeSelection: View {
    let before: Date
    let submit: (UUID?, [String], Int) -> Void
    @Environment(\.dismiss) private var dismiss
    @Query(sort: \BookRecord.title) private var books: [BookRecord]
    @Query private var rows: [ReadSentenceRecord]

    init(before: Date, submit: @escaping (UUID?, [String], Int) -> Void) {
        self.before = before
        self.submit = submit
        let predicate = #Predicate<ReadSentenceRecord> {
            $0.organizedAt == nil && $0.origin != "page" && $0.providerIdentifier != "demo" && $0.firstReadAt < before
        }
        let order: [SortDescriptor<ReadSentenceRecord>] = [SortDescriptor(\.firstReadAt), SortDescriptor(\.sentenceKey)]
        _rows = Query(filter: predicate, sort: order)
    }

    @State private var book: UUID?
    @State private var recent = false

    private var keys: [String] {
        let calendar = Calendar.current
        let start = calendar.date(byAdding: .day, value: -6, to: calendar.startOfDay(for: before)) ?? before
        if let book, !books.contains(where: { $0.id == book }) { return [] }
        let limit = OrganizePrompt.sentencesPerRequest * OrganizeTaskHandler.defaultMaxBatches
        var result: [String] = []
        for row in rows {
            if let book, row.bookID != book { continue }
            if recent && row.firstReadAt < start { continue }
            guard row.sourceText.contains(where: { $0.isLetter }),
                  LearningText.length(row.sourceText) <= OrganizePrompt.maxSentenceChars else { continue }
            result.append(row.sentenceKey)
            if result.count == limit { break }
        }
        return result
    }

    var body: some View {
        let chosen = keys
        let per = OrganizePrompt.sentencesPerRequest
        let count = (chosen.count + per - 1) / per
        NavigationStack {
            StoreSettingsList {
                Section {
                    Picker("书籍", selection: $book) {
                        Text("所有书籍（不限书）").tag(UUID?.none)
                        ForEach(books) { Text($0.title).tag(UUID?.some($0.id)) }
                    }
                    Picker("时间", selection: $recent) {
                        Text("不限时间").tag(false)
                        Text("近七天").tag(true)
                    }
                    Text(chosen.isEmpty ? "此范围内没有待整理的译句。" :
                        "本次发送 \(chosen.count) 句原文，最多 \(count) 批。提取词和语法点，可能产生费用。仅同意本次整理。")
                    Button("确认发送") {
                        submit(book, chosen, count)
                        dismiss()
                    }
                    .foregroundStyle(chosen.isEmpty ? JerreaderTheme.secondaryText : JerreaderTheme.accent)
                    .disabled(chosen.isEmpty)
                }
            }
            .scrollContentBackground(.hidden)
            .background(JerreaderCanvasBackground())
            .navigationTitle("AI 整理")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }
    }
}

/// Tabs extend from three sheets. Only the paper moves, leaving buttons readable on entry.
private struct TodayLip: View {
    var look = StoreAppearance()
    var body: some View {
        let p = look.palette
        let shape = UnevenRoundedRectangle(topLeadingRadius: p.radii.todayTabs, bottomLeadingRadius: p.radii.heroPanel,
            bottomTrailingRadius: p.radii.heroPanel, topTrailingRadius: p.radii.todayTabs)
        shape.fill(LinearGradient(colors: [p.canvas.storeColor.opacity(look.solid ? 1 : 0.70),
                                           p.canvas.storeColor.opacity(look.solid ? 1 : 0.91)], startPoint: .top, endPoint: .bottom))
            .overlay(shape.strokeBorder(p.edge.storeColor, lineWidth: 1))
            .shadow(color: .black.opacity(0.16), radius: 5, y: -2)
    }
}

private struct TodayDividers: View {
    let overview: LearningOverview
    let cap: CGFloat
    let done: Bool
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var inPlace = false
    var look = StoreAppearance()

    var body: some View {
        let p = look.palette
        let summary = overview.summary
        let depth = done ? 1 : min(3, max(1, summary.sessionCount))
        ZStack(alignment: .top) {
            StorePanel(kind: .hero, raised: true).padding(.top, cap - 9)
            ZStack(alignment: .top) {
                ForEach(0..<3, id: \.self) { n in
                    divider(2 - n).offset(y: inPlace || reduced ? 0 : 96)
                        .animation(reduced ? nil : .easeOut(duration: 0.56).delay(0.042 * Double(n)), value: inPlace)
                }
                ForEach(0..<depth, id: \.self) { n in
                    sheet(depth - 1 - n)
                        .offset(y: inPlace || reduced ? 0 : 96)
                        .animation(reduced ? nil : .easeOut(duration: 0.56).delay(0.042 * Double(n + 3)), value: inPlace)
                }
            }
            .clipped().padding(.bottom, 13)
            .accessibilityElement(children: .ignore).accessibilityLabel(summary.detail)
            .accessibilityIdentifier("today-due-new")
            if done {
                Text("今天的做完了").font(.title3.weight(.semibold)).foregroundStyle(p.paperText.storeColor)
                    .padding(.top, cap + 84).accessibilityIdentifier("today-finished")
            }
        }
        .onAppear { inPlace = true }
    }

    private func divider(_ i: Int) -> some View {
        let p = look.palette
        let summary = overview.summary
        let counts = [summary.due, summary.new, summary.reviewed]
        let title = ["到期", "新", "已复习"][i] + " " + String(counts[i])
        let tint = [p.accent, p.gold, p.success][i].storeColor.opacity(0.23)
        let tab = UnevenRoundedRectangle(topLeadingRadius: p.radii.todayTabs, topTrailingRadius: p.radii.todayTabs)
        return VStack(spacing: 0) {
            HStack(spacing: 0) {
                ForEach(0..<3, id: \.self) { slot in
                    Color.clear.frame(maxWidth: .infinity).frame(height: cap)
                        .overlay {
                            if slot == i {
                                Text(title).font(.subheadline.weight(.semibold)).monospacedDigit()
                                    .foregroundStyle(p.paperText.storeColor).lineLimit(2)
                                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                                    .background(tint).background(p.homePaper.storeColor)
                                    .clipShape(tab).padding(.horizontal, 3)
                            }
                        }
                }
            }
            RoundedRectangle(cornerRadius: 8).fill(tint).background(p.homePaper.storeColor, in: RoundedRectangle(cornerRadius: 8))
                .shadow(color: .black.opacity(0.15), radius: 2, y: -1)
        }.padding(.horizontal, 17).padding(.top, CGFloat(2 - i) * 4)
    }

    private func sheet(_ i: Int) -> some View {
        let p = look.palette
        let shape = RoundedRectangle(cornerRadius: min(10, p.radii.heroPanel))
        return ZStack(alignment: .top) {
            p.homePaper.storeColor
            if look.scenes { StoreTexture(name: "paper").opacity(0.27) }
            if i == 0 && !done {
                Text(overview.firstBook).font(.footnote).foregroundStyle(p.paperSecondary.storeColor)
                    .lineLimit(1).frame(maxWidth: .infinity, alignment: .trailing).padding(.horizontal, 14).padding(.top, 8)
                Circle().fill(p.text.storeColor.opacity(0.32)).frame(width: 12, height: 12)
                    .frame(maxWidth: .infinity, alignment: .leading).padding(.leading, 14).padding(.top, 49)
                Text(overview.firstCard).font(.system(size: overview.firstCard.count > 8 ? 21 : 38, weight: .semibold, design: .serif))
                    .foregroundStyle(p.paperText.storeColor).multilineTextAlignment(.center)
                    .lineLimit(2).padding(.horizontal, 32).padding(.top, 30)
            }
            ForEach(0..<4, id: \.self) { line in
                Rectangle().fill(p.accent.storeColor.opacity(0.27)).frame(height: 1)
                    .padding(.horizontal, 20).padding(.top, 106 + 24 * CGFloat(line))
            }
        }
        .clipShape(shape).overlay(shape.strokeBorder(JerreaderTheme.line, lineWidth: 0.6))
        .shadow(color: .black.opacity(0.18), radius: 3, y: -1)
        .padding(.horizontal, 15 + CGFloat(i * 2)).padding(.top, cap + CGFloat(30 - 6 * i))
    }
}

private nonisolated struct PaperTurn: AnimatableModifier {
    var degrees: Double
    var animatableData: Double { get { degrees } set { degrees = newValue } }
    func body(content: Content) -> some View {
        content.rotation3DEffect(.degrees(degrees), axis: (x: 1, y: 0, z: 0), anchor: .top)
            .opacity(min(1, max(0, (88 - degrees) / 24)))
    }
}

private struct PracticeManuscript: View {
    let source: String
    let prompt: String
    var look = StoreAppearance()
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var visible = 0

    var body: some View {
        let p = look.palette
        let term = ReaderPracticeRules.missingWord(source)
        let text = term.count >= 2 && term != source ? source.replacingOccurrences(of: term, with: String(repeating: "＿", count: term.count)) : source
        let letters = Array(text.prefix(20))
        let ink: UInt32 = switch p.theme {
        case .glass: p.danger
        case .library: p.gold
        case .wisteria: p.accent
        case .concrete, .native: p.paperSecondary
        }
        let rule = ink.storeColor.opacity(0.48)
        return VStack(alignment: .leading, spacing: 8) {
            Text(prompt).font(.callout.weight(.medium)).lineLimit(2).foregroundStyle(p.paperText.storeColor)
            Rectangle().fill(rule).frame(height: 1)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 0), count: 10), spacing: 8) {
                ForEach(0..<20, id: \.self) { i in
                    let letter = i < letters.count ? String(letters[i]) : ""
                    Text(letter == "＿" ? "" : letter)
                        .font(.system(size: 20, design: .serif)).lineLimit(1).minimumScaleFactor(0.6)
                        .foregroundStyle(p.paperText.storeColor).opacity(i < visible ? 1 : 0)
                        .frame(maxWidth: .infinity, minHeight: 30)
                        .background(letter == "＿" ? p.highlight.storeColor : .clear)
                        .border(rule, width: 0.5)
                }
            }
            Rectangle().fill(rule).frame(height: 1)
        }
        .padding(.horizontal, 12).padding(.vertical, 14).frame(minHeight: 143)
        .background(p.homePaper.storeColor, in: UnevenRoundedRectangle(bottomLeadingRadius: 12, bottomTrailingRadius: 12))
        .shadow(color: .black.opacity(0.10), radius: 3, y: 2)
        .accessibilityElement(children: .ignore).accessibilityLabel(prompt + " " + text)
        .task(id: text) {
            visible = reduced ? letters.count : 0
            if !reduced {
                for i in letters.indices {
                    guard !Task.isCancelled else { break }
                    visible = i + 1
                    try? await Task.sleep(for: .milliseconds(46))
                }
            }
        }
    }
}
