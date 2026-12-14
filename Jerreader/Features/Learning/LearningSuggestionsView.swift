import SwiftData
import SwiftUI

/// 整理结果确认页 (2.10.0 R3): what 整理 found in the read sentences. Swipe right to accept, left to ignore;
/// 全部加入 / 全部忽略 at the top. A word that is accepted gets a record in the notebook.
struct LearningSuggestionsView: View {
    @Environment(\.modelContext) private var modelContext
    @Query(filter: #Predicate<LearningItemRecord> { $0.status == "suggested" }, sort: \LearningItemRecord.updatedAt, order: .reverse)
    private var items: [LearningItemRecord]
    @State private var expanded: UUID?
    @State private var failed: String?

    private var actions: LearningItemActions { LearningItemActions(context: modelContext) }

    var body: some View {
        List {
            if items.isEmpty {
                Text("没有等你确认的内容了。").foregroundStyle(.secondary).accessibilityIdentifier("suggestions-empty")
            } else {
                Section {
                    HStack(spacing: JerreaderSpacing.sm) {
                        Button("全部加入") { actions.acceptAll(items) }
                            .buttonStyle(LearningActionStyle(kind: .filled))
                            .accessibilityIdentifier("suggestions-accept-all")
                        Button("全部忽略") { actions.dismissAll(items) }
                            .buttonStyle(LearningActionStyle(kind: .tinted))
                            .accessibilityIdentifier("suggestions-dismiss-all")
                    }
                    .listRowBackground(Color.clear)
                } footer: {
                    Text("右滑加入，左滑忽略。忽略的不会再提。")
                }
                Section {
                    ForEach(items) { item in row(item) }
                }
            }
            if let failed { Text(failed).font(.footnote).foregroundStyle(JerreaderTheme.vermilion) }
        }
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
                    Text(reading).font(.subheadline).foregroundStyle(.secondary)
                }
                Spacer(minLength: 4)
                if let tag = LearningLevelTag.text(kind: item.kind, level: item.level, levelSource: item.levelSource) {
                    LearningChip(text: tag, tint: JerreaderTheme.accent)
                }
                if item.isHomograph { LearningChip(text: "中日同形异义", tint: JerreaderTheme.vermilion) }
            }
            if !item.meaning.isEmpty { Text(item.meaning).font(.subheadline).foregroundStyle(.secondary) }
            if expanded == item.id {
                ForEach(actions.sentences(of: item).prefix(2), id: \.sentenceKey) { sentence in
                    Text(sentence.sourceText).font(.footnote).foregroundStyle(.secondary).padding(.top, 2)
                }
            }
        }
        .contentShape(Rectangle())
        .onTapGesture { expanded = expanded == item.id ? nil : item.id }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("suggestion-\(item.canonical)")
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            Button("加入") { if !actions.accept(item) { failed = "没能加入「\(item.canonical)」，稍后再试。" } }.tint(JerreaderTheme.jade)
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
    @Query(filter: #Predicate<LearningItemRecord> { $0.kind == "grammar" && $0.status == "accepted" }, sort: \LearningItemRecord.canonical)
    private var points: [LearningItemRecord]
    @State private var confirmKnown = false

    var body: some View {
        if !points.isEmpty {
            LearningCard {
                HStack {
                    Text("语法点库").font(.headline)
                    Spacer()
                    Button("这些我都认识") { confirmKnown = true }
                        .font(.footnote).accessibilityIdentifier("grammar-all-known")
                }
                ForEach(points) { point in
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Text(point.canonical).font(.subheadline.weight(.semibold))
                            if let tag = LearningLevelTag.text(kind: "grammar", level: point.level, levelSource: point.levelSource) {
                                LearningChip(text: tag, tint: JerreaderTheme.accent)
                            }
                        }
                        if !point.meaning.isEmpty { Text(point.meaning).font(.footnote).foregroundStyle(.secondary) }
                        if let sentence = LearningItemActions(context: modelContext).sentences(of: point).first {
                            Text(sentence.sourceText).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                        }
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("grammar-point-\(point.canonical)")
                }
            }
            .confirmationDialog("把这些语法点都标为已认识？", isPresented: $confirmKnown, titleVisibility: .visible) {
                Button("都认识，移出语法点库") { LearningItemActions(context: modelContext).markKnown(points) }
            } message: { Text("它们不会再出现在语法点库和出题里。") }
        }
    }
}
