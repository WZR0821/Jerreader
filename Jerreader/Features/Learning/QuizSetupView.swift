import SwiftData
import SwiftUI

/// 一键出题 (2.10.0 R3): choose the range of a quiz set, make it, start it. Nothing chosen is 今日推荐.
struct QuizSetupView: View {
    @Environment(\.modelContext) private var modelContext
    @Environment(\.learningTranslationSettings) private var translationSettings
    @Query(sort: \BookRecord.title) private var books: [BookRecord]
    @State private var source: QuizScope.Source = .all
    @State private var bookID: UUID?
    @State private var kinds: Set<String> = []
    @State private var levels: Set<String> = []
    @State private var states: Set<String> = []
    @State private var recent = false
    @State private var language: String?
    @State private var questionType: String?
    @State private var count = 10
    @State private var initial = true
    @State private var available = 0
    @State private var material: [QuizMaterial] = []
    @State private var fallback = false
    @State private var digest: String?

    init(previous: String? = nil) {
        guard let previous, previous != DemoLearningSeed.demoScopeJson else { return }
        let fields = TaskPayload.object(previous)
        guard let range = QuizScope(payload: ["scope": fields]) else { return }
        _initial = State(initialValue: false)
        _source = State(initialValue: range.source == .favorites ? .favorites : .all)
        _bookID = State(initialValue: range.bookId.flatMap(UUID.init(uuidString:)))
        _recent = State(initialValue: range.recent || range.source == .recent7)
        _language = State(initialValue: range.language)
        _questionType = State(initialValue: range.questionType)
        _kinds = State(initialValue: Set(range.kinds))
        _levels = State(initialValue: Set(range.levels))
        _states = State(initialValue: Set(range.states))
        if let value = fields["count"] as? Int, QuizSetupOptions.counts.contains(value) {
            _count = State(initialValue: value)
        }
    }
    @State private var previewError: String?

    private var isWaiting: Bool { task?.state == "queued" || task?.state == "running" }
    private let types = [(QuizTypes.wordMeaning, "词义或句意"), (QuizTypes.sentenceOrder, "排序"),
                         (QuizTypes.kanjiReading, "读音"), (QuizTypes.cloze, "填空"),
                         (QuizTypes.grammarChoice, "语法"), (QuizTypes.contextSense, "语境辨义")]
    @State private var queuedAt: Date?
    @State private var task: LearningTaskRecord?
    @State private var openSet: QuizSetRecord?
    @State private var generated: QuizSetRecord?
    @State private var submittedScope: QuizScope?
    @State private var submittedCount = 0

    private var showingResult: Bool {
        task?.state == "succeeded" && submittedScope == scope && submittedCount == count
    }

    private func refreshSets() {
        openSet = QuizAnswering.openSet(in: modelContext)
        if let generated, !Self.isOpen(generated) {
            self.generated = nil
            queuedAt = nil
            task = nil
        }
    }

    static func isOpen(_ set: QuizSetRecord) -> Bool {
        set.questionCount > 0 && (set.status == "ready" || set.status == "doing")
    }
    @State private var showAISetup = false
    @State private var cancelError = false

    private var aiConfigured: Bool {
        translationSettings.map { LearningAIAvailability.isConfigured($0) } ?? false
    }

    private var scope: QuizScope {
        QuizScope(source: source, bookId: bookID?.uuidString,
                  kinds: Array(kinds).sorted(), levels: LearningLevelTag.jlptLevels.filter(levels.contains), states: Array(states).sorted(),
                  recent: recent, language: language, questionType: questionType)
    }

    var body: some View {
        ScrollViewReader { proxy in
            setupForm
                .onChange(of: statusText) { _, status in
                    guard queuedAt != nil, status != nil else { return }
                    Task { @MainActor in
                        await Task.yield()
                        guard statusText == status else { return }
                        proxy.scrollTo("quiz-status", anchor: .bottom)
                    }
                }
                .onChange(of: generated?.id) { _, id in
                    guard let id, showingResult else { return }
                    Task { @MainActor in
                        await Task.yield()
                        guard showingResult, generated?.id == id else { return }
                        proxy.scrollTo("quiz-open-generated", anchor: .bottom)
                    }
                }
        }
    }

    private var setupForm: some View {
        StoreSettingsList {
            if let openSet, Self.isOpen(openSet), !showingResult || openSet.id != generated?.id {
                Section {
                    NavigationLink { QuizSessionView(set: openSet) } label: {
                        Label("继续未完成的题组（\(openSet.questionCount) 题）", systemImage: "play.fill")
                    }
                    .accessibilityIdentifier("quiz-start-ready")
                }
            }
            Section {
                if fallback && source == .favorites {
                    Text("翻译缓存暂无合适材料，已选收藏。").font(.footnote)
                }
                Picker("来源", selection: $source) {
                    ForEach(QuizSetupOptions.sources, id: \.id) { Text($0.title).tag(QuizScope.Source(rawValue: $0.id) ?? .all) }
                }
                .accessibilityIdentifier("quiz-source")
                Picker("书籍", selection: $bookID) {
                    Text("所有书籍（不限书）").tag(UUID?.none)
                    ForEach(books) { Text($0.title).tag(UUID?.some($0.id)) }
                }
                .accessibilityIdentifier("quiz-book")
                Picker("时间", selection: $recent) {
                    Text("不限时间").tag(false)
                    Text("近七天").tag(true)
                }
                .accessibilityIdentifier("quiz-time")
                Picker("语言", selection: $language) {
                    Text("不限语言").tag(String?.none)
                    ForEach(LanguageCode.allCases, id: \.self) { Text($0.displayName).tag(String?.some($0.rawValue)) }
                }
                .accessibilityIdentifier("quiz-language")
                Picker("题型", selection: $questionType) {
                    Text("不限题型").tag(String?.none)
                    ForEach(types, id: \.0) { Text($0.1).tag(String?.some($0.0)) }
                }
                .accessibilityIdentifier("quiz-type")
            } header: { Text("来源").settingsHeader() }
            Section { chips(QuizSetupOptions.kinds, selection: $kinds, prefix: "quiz-kind") } header: { Text("类型").settingsHeader() }
            Section { chips(LearningLevelTag.jlptLevels.map { ($0, $0) }, selection: $levels, prefix: "quiz-level") } header: { Text("级别").settingsHeader() }
            Section { chips(QuizSetupOptions.states, selection: $states, prefix: "quiz-state") } header: { Text("状态").settingsHeader() }
            Section {
                Picker("题量", selection: $count) {
                    ForEach(QuizSetupOptions.counts, id: \.self) { Text("\($0) 题") }
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("quiz-count")
            } footer: {
                if let previewError { Text(previewError) }
                else if available == 0 { Text("当前范围没有可出题的材料。请调整筛选，或先翻译、收藏。") }
                else {
                    Text("将从\(source == .favorites ? "收藏" : "翻译缓存")发送 \(available) 条材料的原文及相关释义给所选 AI，最多 \(min(count, available)) 题。每次最多发 20 条，选择题另发一次核对，联网可能产生费用。")
                }
            }
            Section {
                if !material.isEmpty {
                    DisclosureGroup("查看将发送的材料（\(material.count) 条）") {
                        ForEach(material, id: \.index) { row in
                            VStack(alignment: .leading, spacing: 5) {
                                Text(types.first { $0.0 == row.type }?.1 ?? (row.type == "auto" ? "自动选择题型" : row.type))
                                    .font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                                Text(row.sentence)
                                if !row.fragment.isEmpty && row.fragment != row.sentence { Text("片段　" + row.fragment) }
                                if row.type == QuizTypes.contextSense, let second = row.secondSentence { Text("第二例句　" + second) }
                                if !QuizAuthor.legacy.contains(row.type) { Text("释义　" + row.meaning) }
                                if row.type == QuizTypes.kanjiReading, let reading = row.reading { Text("读音　" + reading) }
                            }
                        }
                    }.accessibilityIdentifier("quiz-preview")
                } else if let bookID, !books.contains(where: { $0.id == bookID }) {
                    Text("所选书籍已移除，请重新选书。")
                }
                if !scope.isRecommendation || fallback {
                    Button("清空筛选") {
                        kinds.removeAll()
                        levels.removeAll()
                        states.removeAll()
                        recent = false
                        language = nil
                        questionType = nil
                        bookID = nil
                        fallback = false
                    }.accessibilityIdentifier("quiz-reset-filters")
                }
            }
            Section {
                if showingResult, let generated, Self.isOpen(generated) {
                    if generated.questionCount < submittedCount {
                        Text("这次出了 \(generated.questionCount) 道，另外几句不适合出题。").font(.footnote)
                            .listRowBackground(Color.clear)
                    }
                    NavigationLink { QuizSessionView(set: generated) } label: {
                        Text(generated.status == "doing" ? "继续答题" : "开始答题（\(generated.questionCount) 题）")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(JerreaderPrimaryButtonStyle())
                    .listRowBackground(Color.clear)
                    .accessibilityIdentifier("quiz-open-generated")
                    .id("quiz-open-generated")
                } else {
                    Button(action: make) { Text(aiConfigured ? "确认发送并出题" : "配置 AI").frame(maxWidth: .infinity) }
                        .buttonStyle(JerreaderPrimaryButtonStyle())
                        .disabled(isWaiting || showingResult || (aiConfigured && available == 0))
                        .listRowBackground(Color.clear)
                        .accessibilityIdentifier("quiz-make")
                }
                if isWaiting {
                    Button("取消出题", role: .cancel) {
                        guard let task, isWaiting else { return }
                        task.state = "cancelled"
                        task.finishedAt = Date()
                        do { try modelContext.save() }
                        catch { modelContext.rollback(); cancelError = true }
                    }
                    .accessibilityIdentifier("quiz-cancel")
                    .listRowBackground(Color.clear)
                    Text("已发出的请求仍可能计费。").font(.caption).listRowBackground(Color.clear)
                }
                if cancelError { Text("取消未保存，请重试。").foregroundStyle(JerreaderTheme.vermilion).listRowBackground(Color.clear) }
                if task?.lastError == "noQuestions" {
                    Button("换个范围") {
                        task = nil
                        kinds.removeAll(); levels.removeAll(); states.removeAll()
                        recent = false; language = nil; questionType = nil; bookID = nil
                        source = source == .favorites ? .all : .favorites
                    }
                    .listRowBackground(Color.clear)
                }
                if let status = statusText {
                    Text(status).font(.footnote).accessibilityIdentifier("quiz-status")
                        .listRowBackground(Color.clear)
                        .id("quiz-status")
                }
            }
        }
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("AI 出题")
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("quiz-setup")
        .onAppear { refreshSets() }
        .task(id: scope) { preview() }
        .onChange(of: source) { old, _ in if old == .favorites { fallback = false } }
        .onChange(of: count) { _, _ in preview() }
        .onChange(of: books.map(\.id)) { _, _ in preview() }
        .task(id: queuedAt) { await watch() }
        .sheet(isPresented: $showAISetup) {
            NavigationStack { if let translationSettings { AIModelsView(store: translationSettings) } }
                .environment(\.phoneDockInset, 0)
        }
    }

    private func chips(_ options: [(id: String, title: String)], selection: Binding<Set<String>>, prefix: String) -> some View {
        LearningFlowLayout(spacing: 8) {
            ForEach(options, id: \.id) { option in
                let on = selection.wrappedValue.contains(option.id)
                Button {
                    if on { selection.wrappedValue.remove(option.id) } else { selection.wrappedValue.insert(option.id) }
                } label: {
                    Text(option.title).font(.subheadline.weight(.medium)).padding(.horizontal, 12).frame(minHeight: 34)
                        .background(on ? JerreaderTheme.accent : JerreaderTheme.accent.opacity(0.10), in: Capsule())
                        .foregroundStyle(on ? Color.white : JerreaderTheme.text)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("\(prefix)-\(option.id)")
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }

    private func preview() {
        digest = nil
        material = []
        available = 0
        previewError = nil
        do {
            let seeds = try QuizSources.seeds(scope, in: modelContext)
            let rows = QuizAuthor.plan(seeds, count: count, requested: scope.questionType)
            defer { initial = false }
            if initial && scope.isRecommendation && rows.isEmpty {
                let saved = try QuizSources.seeds(QuizScope(source: .favorites), in: modelContext)
                if !QuizAuthor.plan(saved, count: count, requested: nil).isEmpty { fallback = true; source = .favorites; return }
            }
            material = rows
            available = rows.count
            digest = QuizSources.digest(rows)
        } catch { previewError = "暂时无法读取材料，请稍后再试。" }
    }

    private func make() {
        cancelError = false
        guard aiConfigured else { showAISetup = true; return }
        guard let digest, available > 0, !isWaiting, !showingResult else { return }
        generated = nil
        submittedScope = scope
        submittedCount = count
        task = LearningServices.shared.automation?.prepareQuizNow(count: count, scope: scope, digest: digest)
        if task == nil { previewError = "出题任务未能保存，请重试。" }
        queuedAt = task == nil ? nil : Date()
    }

    private var statusText: String? {
        if queuedAt != nil {
            switch task?.state {
            case "cancelled": return "已取消。"
            case "failed": return Self.failureText(task?.lastError)
            case "succeeded":
                if !showingResult { return nil }
                return generated == nil ? "题组已生成，可在练习记录中查看。" : nil
            default: return LearningServices.shared.automation == nil ? "出题服务还没就绪。" : "正在出题……可以先离开，出好后回到这里开始。"
            }
        }
        if !aiConfigured { return "也可以回到练习页，选择免费的本机练习。" }
        return nil
    }

    static func failureText(_ category: String?) -> String {
        let text = category ?? ""
        if text.contains("notEnoughMaterial") { return "当前范围没有可用材料，请调整筛选。" }
        if text.contains("alreadyAttempted") { return "之前的请求结果未知，未自动重发。" }
        if text.contains("materialsChanged") { return "材料已变化，请重新核对范围。" }
        if text.contains("noQuestions") { return "没有题目通过材料和选项检查，请换个范围。" }
        if text.contains("dailyLimit") { return "今天的用量到上限了，明天再出，或在“学习与 AI”里调高上限。" }
        if text.contains("notConfigured") { return "还没有可用的 AI，请先配置。" }
        if text.contains("consent") || text.contains("Consent") { return "发送授权已变更，请重新确认本次范围。" }
        if text.contains("quota") { return "AI 额度用完了。" }
        return "没有收到可用题目，未自动重发。请检查网络或 AI 配置。"
    }

    private func watch() async {
        guard queuedAt != nil, let task else { return }
        let key = "quiz:" + task.id.uuidString
        for _ in 0 ..< 600 {
            if Task.isCancelled { return }
            if task.state == "succeeded" {
                if let link = try? modelContext.fetch(FetchDescriptor<LearningLink>(predicate: #Predicate { $0.key == key })).first,
                   let id = UUID(uuidString: link.value) {
                    generated = try? modelContext.fetch(FetchDescriptor<QuizSetRecord>(predicate: #Predicate { $0.id == id })).first
                    refreshSets()
                }
                return
            }
            if task.state == "failed" || task.state == "cancelled" { preview(); return }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
        }
    }
}
