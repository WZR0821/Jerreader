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
    @State private var count = 10
    @State private var queuedAt: Date?
    @State private var task: LearningTaskRecord?
    @State private var openSet: QuizSetRecord?
    @State private var showAISetup = false

    private var aiConfigured: Bool {
        translationSettings.map { LearningAIAvailability.isConfigured($0) } ?? false
    }

    private var scope: QuizScope {
        QuizScope(source: source, bookId: source == .book ? bookID?.uuidString : nil,
                  kinds: Array(kinds).sorted(), levels: LearningLevelTag.jlptLevels.filter(levels.contains), states: Array(states).sorted())
    }

    var body: some View {
        Form {
            if let openSet {
                Section {
                    NavigationLink { QuizSessionView(set: openSet) } label: {
                        Label("开始已备好的一组（\(openSet.questionCount) 题）", systemImage: "play.fill")
                    }
                    .accessibilityIdentifier("quiz-start-ready")
                }
            }
            Section("来源") {
                Picker("来源", selection: $source) {
                    ForEach(QuizSetupOptions.sources, id: \.id) { Text($0.title).tag(QuizScope.Source(rawValue: $0.id) ?? .all) }
                }
                .accessibilityIdentifier("quiz-source")
                if source == .book {
                    Picker("书", selection: $bookID) {
                        Text("选一本").tag(UUID?.none)
                        ForEach(books) { Text($0.title).tag(UUID?.some($0.id)) }
                    }
                }
            }
            Section("类型") { chips(QuizSetupOptions.kinds, selection: $kinds, prefix: "quiz-kind") }
            Section("级别") { chips(LearningLevelTag.jlptLevels.map { ($0, $0) }, selection: $levels, prefix: "quiz-level") }
            Section("状态") { chips(QuizSetupOptions.states, selection: $states, prefix: "quiz-state") }
            Section {
                Picker("题量", selection: $count) {
                    ForEach(QuizSetupOptions.counts, id: \.self) { Text("\($0) 题") }
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("quiz-count")
            } footer: {
                Text(scope.isRecommendation ? "什么都不选就是今日推荐：从你接受的词和语法点里挑。" : "只从符合所选范围的词和语法点里出题。")
            }
            Section {
                Button(action: make) { Text("出题").frame(maxWidth: .infinity) }
                    .buttonStyle(JerreaderPrimaryButtonStyle())
                    .disabled(queuedAt != nil && openSet == nil && task?.state != "failed")
                    .listRowBackground(Color.clear)
                    .accessibilityIdentifier("quiz-make")
                if let status = statusText {
                    Text(status).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("quiz-status")
                }
            }
        }
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("一键出题")
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("quiz-setup")
        .task { openSet = QuizAnswering.openSet(in: modelContext) }
        .task(id: queuedAt) { await watch() }
        .sheet(isPresented: $showAISetup) {
            NavigationStack { if let translationSettings { AIModelsView(store: translationSettings) } }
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
                        .foregroundStyle(on ? Color.white : Color.primary)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("\(prefix)-\(option.id)")
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }

    private func make() {
        guard aiConfigured else { showAISetup = true; return }
        if source == .book, bookID == nil { return }
        task = LearningServices.shared.automation?.prepareQuizNow(count: count, scope: scope)
        queuedAt = Date()
    }

    private var statusText: String? {
        if queuedAt != nil, openSet == nil || (openSet?.createdAt ?? .distantPast) < (queuedAt ?? .distantFuture) {
            switch task?.state {
            case "failed": return Self.failureText(task?.lastError)
            case "succeeded": return "出好了。"
            default: return LearningServices.shared.automation == nil ? "出题服务还没就绪。" : "正在出题……可以先离开，出好后回到这里开始。"
            }
        }
        if !aiConfigured { return "还没有配置 AI：点“出题”去配置；也可以用词语复习和原句挖空练习。" }
        return nil
    }

    static func failureText(_ category: String?) -> String {
        let text = category ?? ""
        if text.contains("notEnoughMaterial") { return "素材不够：先在“整理结果”里接受至少 3 个词或语法点，或放宽范围。" }
        if text.contains("noQuestions") { return "这次没有出成题，换个范围再试。" }
        if text.contains("dailyLimit") { return "今天的用量到上限了，明天再出，或在“学习与 AI”里调高上限。" }
        if text.contains("notConfigured") { return "还没有可用的 AI，请先配置。" }
        if text.contains("consent") || text.contains("Consent") { return "需要先在“学习与 AI”里同意发送读过的句子。" }
        if text.contains("quota") { return "AI 额度用完了。" }
        return "出题没有成功（\(text.isEmpty ? "未知原因" : text)）。"
    }

    private func watch() async {
        guard let queuedAt else { return }
        for _ in 0 ..< 600 {
            if Task.isCancelled { return }
            if let set = QuizAnswering.openSet(in: modelContext), set.createdAt >= queuedAt.addingTimeInterval(-1) {
                openSet = set
                return
            }
            if task?.state == "failed" { return }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
        }
    }
}
