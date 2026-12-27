import SwiftData
import SwiftUI

/// 整理结果确认页 (2.10.0 R3): what 整理 found in the read sentences. Swipe right to accept, left to ignore;
/// 全部加入 / 全部忽略 at the top. A word that is accepted gets a record in the notebook.
struct LearningSuggestionsView: View {
    @Environment(\.modelContext) private var modelContext
    @Query(filter: #Predicate<LearningItemRecord> { $0.status == "suggested" }, sort: \LearningItemRecord.updatedAt, order: .reverse)
    private var records: [LearningItemRecord]
    // Demo rows share a timestamp used to verify ownership on cleanup.
    // Keep their source order without changing saved dates or real items.
    private var items: [LearningItemRecord] {
        let order = Dictionary(uniqueKeysWithValues: DemoLearningData.items.enumerated().map { ($0.element.canonical, $0.offset) })
        return records.sorted { lhs, rhs in
            if lhs.updatedAt != rhs.updatedAt { return lhs.updatedAt > rhs.updatedAt }
            let a = lhs.itemKey.hasPrefix("demo|") ? order[lhs.canonical] : nil
            let b = rhs.itemKey.hasPrefix("demo|") ? order[rhs.canonical] : nil
            return (a ?? Int.max) < (b ?? Int.max)
        }
    }
    @State private var expanded: UUID?
    @State private var failed: String?

    private var actions: LearningItemActions { LearningItemActions(context: modelContext) }

    var body: some View {
        List {
            if items.isEmpty {
                Text("没有等你确认的内容了。").foregroundStyle(JerreaderTheme.secondaryText).accessibilityIdentifier("suggestions-empty")
                    .listRowBackground(StoreGroupPanel(top: true, bottom: true))
            } else {
                Section {
                    HStack(spacing: JerreaderSpacing.sm) {
                        Button(items.allSatisfy { $0.kind == "word" } ? "收藏全部词" : items.allSatisfy { $0.kind == "grammar" } ? "全部存入语法库" : "收藏词并存入语法库") { actions.acceptAll(items) }
                            .buttonStyle(LearningActionStyle(kind: .filled))
                            .accessibilityIdentifier("suggestions-accept-all")
                        Button("全部忽略") { actions.dismissAll(items) }
                            .buttonStyle(LearningActionStyle(kind: .tinted))
                            .accessibilityIdentifier("suggestions-dismiss-all")
                    }
                    .listRowBackground(Color.clear)
                } footer: {
                    Text("右滑收藏词或存入语法库，左滑忽略。").foregroundStyle(JerreaderTheme.text)
                }
                .listSectionSeparator(.hidden)
                Section {
                    // Paper, so that a swiped row covers what is behind it.
                    ForEach(items) { item in
                        row(item).listRowBackground(StoreGroupPanel(
                            top: item.id == items.first?.id, bottom: item.id == items.last?.id, paper: true
                        ))
                    }
                }
                .listSectionSeparator(.hidden)
            }
            if let failed { Text(failed).font(.footnote).foregroundStyle(JerreaderTheme.vermilion)
                .listRowBackground(StoreGroupPanel(top: true, bottom: true)) }
        }
        .listStyle(.grouped)
        .phoneDockListMargins()
        .padding(.horizontal, JerreaderTheme.pagePadding)
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("整理结果")
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("learning-suggestions")
    }

    private func row(_ item: LearningItemRecord) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Text(item.kind == "grammar" ? item.canonical : item.surface.isEmpty ? item.canonical : item.surface)
                    .font(.headline)
                if let reading = item.reading, !reading.isEmpty, item.kind == "word" {
                    Text(reading).font(.subheadline).foregroundStyle(JerreaderTheme.secondaryText)
                }
                Spacer(minLength: 4)
                if let tag = LearningLevelTag.text(kind: item.kind, level: item.level, levelSource: item.levelSource) {
                    LearningChip(text: tag, tint: JerreaderTheme.accent)
                }
                if item.isHomograph { LearningChip(text: "中日同形异义", tint: JerreaderTheme.vermilion) }
            }
            if !item.meaning.isEmpty { Text(item.meaning).font(.subheadline).foregroundStyle(JerreaderTheme.secondaryText) }
            if expanded == item.id {
                ForEach(actions.sentences(of: item).prefix(2), id: \.sentenceKey) { sentence in
                    Text(sentence.sourceText).font(.footnote).foregroundStyle(JerreaderTheme.secondaryText).padding(.top, 2)
                }
            }
        }
        .contentShape(Rectangle())
        .onTapGesture { expanded = expanded == item.id ? nil : item.id }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("suggestion-\(item.canonical)")
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            Button(item.kind == "word" ? "收藏这个词" : "存入语法库") { if !actions.accept(item) { failed = "没能加入「\(item.canonical)」，稍后再试。" } }.tint(JerreaderTheme.jade)
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            Button("忽略") { actions.dismiss(item) }.tint(.gray)
        }
    }
}

/// 语法点库 (2.10.0 R3): the grammar points organised and accepted, with level (AI 估 or the reader's), a one-line
/// meaning and an example sentence; shown above the hand-written notes of 语法. 这些我都认识 sets them aside.
struct GrammarPointLibrarySection: View {
    @Environment(\.modelContext) private var modelContext
    let points: [LearningItemRecord]
    @State private var confirmKnown = false
    @State private var saveFailed = false
    @Query private var favorites: [TranslationFavoriteRecord]

    var body: some View {
        if !points.isEmpty {
            LearningCard {
                HStack {
                    Text("语法点库").font(.headline)
                    Spacer()
                    Button("这些我都认识") { confirmKnown = true }
                        .font(.footnote).accessibilityIdentifier("grammar-all-known")
                        .confirmationDialog("把这些语法点都标为已认识？", isPresented: $confirmKnown, titleVisibility: .visible) {
                            Button("都认识，移出语法点库") { LearningItemActions(context: modelContext).markKnown(points) }
                        } message: { Text("这些语法点将移出语法点库，已收藏的例句和复习进度会保留。") }
                }
                if saveFailed { Text("未能保存收藏，请重试。").foregroundStyle(JerreaderTheme.secondaryText) }
                ForEach(points) { point in
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Text(point.canonical).font(.subheadline.weight(.semibold))
                            if let tag = LearningLevelTag.text(kind: "grammar", level: point.level, levelSource: point.levelSource) {
                                LearningChip(text: tag, tint: JerreaderTheme.accent)
                            }
                        }
                        if !point.meaning.isEmpty { Text(point.meaning).font(.footnote).foregroundStyle(JerreaderTheme.secondaryText) }
                        if let sentence = LearningItemActions(context: modelContext).sentences(of: point).first {
                            Text(sentence.sourceText).font(.caption).foregroundStyle(JerreaderTheme.secondaryText).lineLimit(2)
                            if sentence.providerIdentifier != "demo", !point.itemKey.hasPrefix("demo|"), !sentence.translatedText.isEmpty,
                               let source = LanguageCode(rawValue: sentence.sourceLanguage),
                               let target = LanguageCode(rawValue: sentence.targetLanguage) {
                                let saved = favorites.contains {
                                    $0.bookID == (sentence.bookID ?? TranslateToolView.standaloneBookID) &&
                                    $0.sourceText == sentence.sourceText && $0.sourceLanguageRawValue == sentence.sourceLanguage &&
                                    (sentence.sourceText.trimmingCharacters(in: .whitespacesAndNewlines).count > 8 || $0.pageIndex == sentence.pageIndex)
                                }
                                Button(saved ? "例句已收藏" : "收藏例句并复习") {
                                    let result = TranslationResult(sourceText: sentence.sourceText, translatedText: sentence.translatedText,
                                        sourceLanguage: source, targetLanguage: target, providerIdentifier: sentence.providerIdentifier,
                                        providerVersion: "", isFromCache: true)
                                    do {
                                        _ = try TranslationFavoriteStore(modelContext: modelContext).setFavorite(true,
                                            bookID: sentence.bookID ?? TranslateToolView.standaloneBookID,
                                            bookTitle: sentence.bookTitle ?? "翻译工具", locatorJSON: sentence.locatorJSON, result: result,
                                            comic: sentence.pageIndex.map { .init(pageIndex: $0, regionJSON: sentence.regionJSON) })
                                        saveFailed = false
                                        LearningChange.post()
                                    } catch { saveFailed = true }
                                }.disabled(saved).buttonStyle(LearningActionStyle(kind: .tinted))
                            }
                        }
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("grammar-point-\(point.canonical)")
                }
            }
        }
    }
}
