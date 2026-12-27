import SwiftData
import SwiftUI

struct GrammarNotebookView: View {
    @Environment(\.modelContext) private var context
    /// Inside 词句本's 语法 page (2.7.0): the hub keeps its own title.
    var embedded = false
    @Query(sort: \GrammarNoteRecord.updatedAt, order: .reverse) private var notes: [GrammarNoteRecord]
    @Query private var books: [BookRecord]
    @Query(filter: #Predicate<LearningItemRecord> { $0.kind == "grammar" && $0.status == "accepted" },
           sort: \LearningItemRecord.canonical) private var points: [LearningItemRecord]
    @State private var search = ""
    @State private var editor: GrammarNoteDraft?
    @State private var reading: LearningReaderRequest?
    @State private var error: String?
    @State private var pendingDeletion: GrammarNoteRecord?
    /// Open only just after the page appears; see `LearningStagger`.
    @State private var staggerActive = true

    private var filteredNotes: [GrammarNoteRecord] {
        notes.filter { search.isEmpty || [$0.title, $0.sentence, $0.explanation, $0.tags, $0.language,
            learningLanguageName($0.language)].contains { $0.localizedCaseInsensitiveContains(search) } }
    }

    var body: some View {
        let visibleNotes = filteredNotes
        let visiblePoints = points.filter { item in
            search.isEmpty || [item.canonical, item.meaning, item.level ?? "", item.language]
                .contains { $0.localizedCaseInsensitiveContains(search) }
                || LearningItemActions(context: context).sentences(of: item).contains { $0.sourceText.localizedCaseInsensitiveContains(search) }
        }
        let bookIDs = Set(books.map(\.id))
        // Empty, the guidance moves onto the empty card instead of lying on the scene.
        let bare = search.isEmpty && visibleNotes.isEmpty && visiblePoints.isEmpty
        let guidance = "在解析结果中保存已有解释，可在这里编辑标题、语言、解释和标签。"
        LearningPage(embedded: embedded) {
            if !bare { LearningHint(text: guidance) }
            LearningTextField(title: "搜索标题、原句、解释或标签", text: $search, systemImage: "magnifyingglass")
                .accessibilityIdentifier("grammar-search")
            GrammarPointLibrarySection(points: visiblePoints)
            if let error { Text(error).font(.subheadline).foregroundStyle(JerreaderTheme.vermilion) }
            ForEach(visibleNotes) { note in
                let canOpenBook = LearningSourceAccess.canOpen(bookID: note.bookID, locatorJSON: note.locatorJSON, shelfIDs: bookIDs)
                LearningCard {
                    HStack(alignment: .firstTextBaseline, spacing: JerreaderSpacing.xs) {
                        JerreaderSymbol(name: "note.text", size: 15)
                            .foregroundStyle(JerreaderTheme.vermilion)
                        Text(note.title).font(.headline).fixedSize(horizontal: false, vertical: true)
                    }
                    Text(note.sentence).textSelection(.enabled)
                        .font(.system(.body, design: .serif))
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.leading, 12)
                        .overlay(alignment: .leading) {
                            Capsule()
                                .fill(JerreaderTheme.vermilion.opacity(0.4))
                                .frame(width: 3)
                                .accessibilityHidden(true)
                        }
                    Text(note.explanation).textSelection(.enabled)
                        .font(.subheadline)
                        .fixedSize(horizontal: false, vertical: true)
                    Text([learningLanguageName(note.language), note.tags, note.bookTitle ?? ""].filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                    if !canOpenBook {
                        Text("无可用原书位置；已保存的内容仍可阅读。").font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                    }
                    LearningActions {
                        Button("编辑") { editor = note.draft }
                        if canOpenBook, let bookID = note.bookID {
                            Button("回到原书原句") {
                                reading = LearningReaderRequest(bookID: bookID, locatorJSON: note.locatorJSON)
                            }
                        }
                        Button("删除", role: .destructive) { pendingDeletion = note }
                    }
                    .buttonStyle(LearningActionStyle(kind: .tinted))
                }
                .learningStagger(order: LearningStagger.order(of: note, in: visibleNotes), active: staggerActive)
            }
            if visibleNotes.isEmpty && visiblePoints.isEmpty {
                LearningCard {
                    HStack(spacing: JerreaderSpacing.sm) {
                        JerreaderIconTile(systemImage: notes.isEmpty ? "note.text" : "magnifyingglass")
                        Text(search.isEmpty ? "还没有语法点或收藏。" : "没有找到匹配的语法。")
                            .foregroundStyle(JerreaderTheme.secondaryText)
                    }
                    if bare { LearningHint(text: guidance) }
                }
            }
        }
        .navigationTitle(embedded ? "学习" : "语法知识库")
        .task {
            try? await Task.sleep(for: LearningStagger.window)
            staggerActive = false
        }
        .alert("删除这条语法收藏？", isPresented: Binding(
            get: { pendingDeletion != nil }, set: { if !$0 { pendingDeletion = nil } }
        )) {
            Button("取消", role: .cancel) { pendingDeletion = nil }
            Button("删除", role: .destructive) {
                guard let note = pendingDeletion else { return }
                pendingDeletion = nil
                context.delete(note)
                do { try context.save() } catch { context.rollback(); self.error = "删除失败，请重试。" }
            }
        } message: { Text("只删除这条收藏，原书内容不会改变。") }
        // Deleting asks first: a warning tick as the question appears.
        .sensoryFeedback(trigger: pendingDeletion != nil) { old, new in
            !old && new ? SensoryFeedback.warning : nil
        }
        .sheet(item: $editor) { draft in GrammarNoteEditor(draft: draft) }
        .learningReaderCover($reading)
    }
}

struct SaveGrammarNoteButton: View {
    let draft: GrammarNoteDraft
    @State private var editing: GrammarNoteDraft?
    var body: some View {
        Button("保存到语法知识库", systemImage: "bookmark") { editing = draft }
            .sheet(item: $editing) { GrammarNoteEditor(draft: $0) }
    }
}

struct GrammarNoteEditor: View {
    @Environment(\.modelContext) private var context
    @Environment(\.dismiss) private var dismiss
    @State var draft: GrammarNoteDraft
    @State private var error: String?
    var body: some View {
        NavigationStack {
            LearningPage {
                if let error { Text(error).font(.subheadline).foregroundStyle(JerreaderTheme.vermilion) }
                LearningCard {
                    LearningTextField(title: "标题", text: $draft.title)
                    LabeledContent {
                        // The picker carries the label for VoiceOver.
                        Picker("语言", selection: $draft.language) {
                            Text("日语").tag("ja")
                            Text("中文").tag("zh-Hans")
                            Text("英语").tag("en")
                            if !["ja", "zh-Hans", "en"].contains(draft.language) {
                                Text(learningLanguageName(draft.language)).tag(draft.language)
                            }
                        }
                    } label: {
                        Text("语言").font(.subheadline.weight(.semibold)).accessibilityHidden(true)
                    }
                    LearningTextField(title: "标签，用逗号分隔", text: $draft.tags)
                }
                LearningCard {
                    JerreaderEyebrow(text: "原句")
                    Text(draft.sentence).textSelection(.enabled)
                        .font(.system(.body, design: .serif))
                        .fixedSize(horizontal: false, vertical: true)
                }
                LearningCard {
                    JerreaderEyebrow(text: "解释，可编辑")
                    TextEditor(text: $draft.explanation).frame(minHeight: 180)
                        .scrollContentBackground(.hidden)
                        .padding(8)
                        .background(JerreaderTheme.mutedSurface, in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
                        .accessibilityLabel("解释，可编辑")
                }
            }
            .scrollContentBackground(.hidden)
            .background(JerreaderCanvasBackground())
            .environment(\.phoneDockInset, 0)
            .navigationTitle("保存语法")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: {
                        Text("取消").foregroundStyle(JerreaderTheme.accent)
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button {
                        do {
                            let id = draft.id
                            var existing = try context.fetch(FetchDescriptor<GrammarNoteRecord>(predicate: #Predicate { $0.id == id })).first
                            if existing == nil {
                                // 保存到语法知识库 makes a new draft each time, so
                                // tapping it twice used to leave two identical notes.
                                let title = draft.title, sentence = draft.sentence, explanation = draft.explanation
                                existing = try context.fetch(FetchDescriptor<GrammarNoteRecord>(predicate: #Predicate {
                                    $0.title == title && $0.sentence == sentence && $0.explanation == explanation
                                })).first
                            }
                            if let existing { existing.apply(draft) } else { context.insert(GrammarNoteRecord(draft)) }
                            try context.save(); dismiss()
                        } catch { context.rollback(); self.error = "语法收藏未能保存，请重试。" }
                    } label: {
                        Text("保存").foregroundStyle(JerreaderTheme.accent)
                    }
                    .disabled(!draft.isValid)
                }
            }
        }
        .tint(JerreaderTheme.accent)
    }
}

func learningLanguageName(_ value: String) -> String {
    switch value {
    case "ja", "JAPANESE": return "日语"
    case "zh-Hans", "zh-CN", "CHINESE_SIMPLIFIED": return "中文"
    case "en", "ENGLISH": return "英语"
    default: return value
    }
}
