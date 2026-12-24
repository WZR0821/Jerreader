import SwiftData
import SwiftUI

/// 做题 (2.10.0 R3): one question at a time, the six types, 看提示 (counts as 模糊), 题有问题, 讲一下 after a wrong
/// or hinted answer, and a summary. The reader chooses which mistakes to review.
struct QuizSessionView: View {
    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    let set: QuizSetRecord

    @State private var questions: [QuizQuestionRecord] = []
    @State private var index = 0
    @State private var picks: [Int] = []
    @State private var answered: Bool?
    @State private var usedHint = false
    @State private var hiddenOptions: Set<Int> = []
    @State private var startedAt = Date()
    @State private var explanation: String?
    @State private var explaining = false
    @State private var confirmRemoval = false
    @State private var loaded = false
    @State private var noteSaved = false
    @State private var reader: LearningReaderRequest?
    @State private var results: [(itemKey: String, correct: Bool)] = []
    @State private var requestID = UUID()
    @State private var failure: String?
    @State private var retrySet: QuizSetRecord?
    @State private var weakNames: [String] = []

    private var answering: QuizAnswering { QuizAnswering(context: modelContext) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
                if let failure { Text(failure).foregroundStyle(.red) }
                if loaded {
                    if index >= questions.count { summary }
                    else if let payload = current { question(payload) }
                    else {
                        Text("这道题无法读取。")
                        Button("题有问题") { confirmRemoval = true }
                    }
                } else if failure == nil { ProgressView() }
            }
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.top, JerreaderSpacing.md)
            .padding(.bottom, JerreaderSpacing.xl)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
        }
        .background(JerreaderCanvasBackground())
        .learningReaderCover($reader)
        .jerreaderFocusPage()
        .navigationTitle(index < questions.count ? "第 \(index + 1) / \(questions.count) 题" : "做完了")
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("quiz-session")
        .navigationDestination(item: $retrySet) { next in QuizSessionView(set: next) }
        .alert("移除此题？", isPresented: $confirmRemoval) {
            Button("取消", role: .cancel) {}
            Button("确认移除", role: .destructive) { reportProblem() }
        } message: { Text("此题将从当前题组和成绩中移除。已保存的笔记会保留。") }
        .task { load() }
        .onDisappear { requestID = UUID(); explaining = false }
    }

    private var currentQuestion: QuizQuestionRecord? { questions.indices.contains(index) ? questions[index] : nil }
    private var current: QuizPayloadView? { currentQuestion.flatMap { QuizPayloadView(json: $0.payloadJson) } }

    private func load() {
        guard !loaded else {
            // Returning from the editor can change the note without advancing this question.
            if answered != nil, let feedback = try? answering.feedback(for: set),
               feedback.questionId == currentQuestion?.id {
                noteSaved = feedback.explanationNote != nil
            }
            return
        }
        do {
            try answering.recheckUnstarted(set)
            let state = try answering.snapshot(set)
            results = state.results
            let todo = Set(state.pending.map(\.id))
            questions = state.questions.filter { !todo.contains($0.id) } + state.pending
            index = results.count
            if let feedback = try answering.feedback(for: set),
               let position = questions.firstIndex(where: { $0.id == feedback.questionId && $0.status == "answered" }) {
                let row = questions.remove(at: position)
                index = max(0, results.count - 1)
                questions.insert(row, at: index)
                picks = feedback.selectedIndices
                answered = feedback.correct
                usedHint = feedback.usedHint
                explanation = feedback.explanationText
                noteSaved = feedback.explanationNote != nil
            } else if state.pending.isEmpty { finishSet() }
            else { set.status = "doing"; try modelContext.save() }
            loaded = true
        } catch { modelContext.rollback(); failure = "未能读取答卷，请返回重试。" }
        startedAt = Date()
    }

    // MARK: 一道题

    @ViewBuilder
    private func question(_ payload: QuizPayloadView) -> some View {
        LearningCard {
            Text(payload.prompt).font(.headline).accessibilityIdentifier("quiz-prompt")
            if let sentence = payload.sentence {
                Text(highlight(sentence, focus: payload.type == QuizTypes.cloze ? "＿＿" : payload.focus))
                    .font(.body).foregroundStyle(JerreaderTheme.text).accessibilityIdentifier("quiz-sentence")
            }
        }
        if payload.isOrder { orderBody(payload) } else { choiceBody(payload) }
        if let correct = answered { feedback(payload, correct: correct) } else {
            Button(usedHint ? QuizHintRules.usedTitle : QuizHintRules.title) { takeHint(payload) }
                .buttonStyle(LearningActionStyle(kind: .plain))
                .disabled(usedHint)
                .accessibilityIdentifier("quiz-hint")
        }
    }

    /// 看提示 (as Android): a choice loses two wrong options; an order question starts with its first piece. Either
    /// way the answer counts as 模糊.
    private func highlight(_ sentence: String, focus: String?) -> AttributedString {
        var text = AttributedString(sentence)
        var start = text.startIndex
        for part in (focus ?? "").split(whereSeparator: { $0 == "…" || $0 == "～" }) {
            guard let range = text[start...].range(of: String(part)) else { break }
            text[range].backgroundColor = JerreaderTheme.color(\.highlight)
            start = range.upperBound
        }
        return text
    }

    private func takeHint(_ payload: QuizPayloadView) {
        guard !usedHint, answered == nil else { return }
        usedHint = true
        if payload.isOrder {
            if picks.isEmpty, let first = QuizHintRules.startingPick(order: payload.order, partCount: payload.parts.count) { picks = [first] }
        } else {
            hiddenOptions = QuizHintRules.hiddenOptions(optionCount: payload.options.count, answer: payload.answer)
        }
    }

    private func choiceBody(_ payload: QuizPayloadView) -> some View {
        VStack(spacing: JerreaderSpacing.xs) {
            ForEach(Array(payload.options.enumerated()).filter { !hiddenOptions.contains($0.offset) }, id: \.offset) { offset, option in
                Button { choose(offset, payload: payload) } label: {
                    HStack {
                        Text(option)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .multilineTextAlignment(.leading)
                        if answered != nil, offset == payload.answer { Image(systemName: "checkmark.circle.fill").foregroundStyle(JerreaderTheme.jade) }
                        else if answered != nil, picks.first == offset { Image(systemName: "xmark.circle.fill").foregroundStyle(JerreaderTheme.vermilion) }
                    }
                    .padding(JerreaderSpacing.sm)
                    .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                    .background(JerreaderTheme.mutedSurface, in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
                }
                .buttonStyle(.plain)
                .disabled(answered != nil)
                .accessibilityIdentifier("quiz-option-\(offset)")
            }
        }
    }

    private func orderBody(_ payload: QuizPayloadView) -> some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.sm) {
            Text(picks.map { payload.parts.indices.contains($0) ? payload.parts[$0] : "" }.joined())
                .font(.body).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).padding(JerreaderSpacing.sm)
                .background(JerreaderTheme.accent.opacity(0.08), in: RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous))
                .accessibilityIdentifier("quiz-order-tray")
            LearningFlowLayout(spacing: 8) {
                ForEach(Array(payload.parts.enumerated()), id: \.offset) { offset, part in
                    Button { pickPart(offset, payload: payload) } label: { LearningTagLabel(text: part) }
                        .buttonStyle(.plain)
                        .disabled(picks.contains(offset) || answered != nil)
                        .opacity(picks.contains(offset) ? 0.35 : 1)
                        .accessibilityIdentifier("quiz-part-\(offset)")
                }
            }
            if answered == nil, !picks.isEmpty {
                Button("重来") { picks = [] }.buttonStyle(LearningActionStyle(kind: .plain)).accessibilityIdentifier("quiz-order-reset")
            }
        }
    }

    private func choose(_ offset: Int, payload: QuizPayloadView) {
        guard answered == nil else { return }
        picks = [offset]
        finishAnswer(QuizAnswerRules.isCorrect(chosen: offset, payload: payload))
    }

    private func pickPart(_ offset: Int, payload: QuizPayloadView) {
        guard answered == nil, !picks.contains(offset) else { return }
        picks.append(offset)
        if picks.count == payload.parts.count { finishAnswer(QuizAnswerRules.isCorrect(picks: picks, payload: payload)) }
    }

    private func finishAnswer(_ correct: Bool) {
        guard let question = currentQuestion else { return }
        let grade = answering.record(question: question, correct: correct, usedHint: usedHint, chosen: picks,
                         elapsedMs: Int(Date().timeIntervalSince(startedAt) * 1000), waitForFeedback: true)
        guard !grade.isEmpty else { failure = "答卷未保存，请重新作答。"; picks = []; return }
        failure = nil
        results.append((question.itemKey ?? "", correct))
        answered = correct
    }

    private func feedback(_ payload: QuizPayloadView, correct: Bool) -> some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.sm) {
            Text(correct ? (usedHint ? "答对了（使用了提示）" : "答对了") : "答错了")
                .font(.headline).foregroundStyle(correct ? JerreaderTheme.jade : JerreaderTheme.vermilion)
                .accessibilityIdentifier("quiz-result")
            if payload.isOrder {
                Text(payload.order.compactMap { payload.parts.indices.contains($0) ? payload.parts[$0] : nil }.joined())
                    .font(.subheadline).foregroundStyle(JerreaderTheme.secondaryText)
            }
            if let question = currentQuestion, let source = QuizSourceLink.request(question, in: modelContext) {
                Button("回到原文") { reader = source }
            }
            if let reason = payload.explanation {
                Text(readerAnswerDisplay(reason)).font(.subheadline).accessibilityIdentifier("quiz-reason")
            }
            if !correct || usedHint || payload.explanation != nil {
                if let explanation {
                    Text(readerAnswerDisplay(explanation)).font(.subheadline).accessibilityIdentifier("quiz-explanation")
                    Button(noteSaved ? "已存成笔记" : "存成笔记") {
                        if let question = currentQuestion {
                            noteSaved = answering.storeExplanation(for: question, text: explanation, note: true)
                            failure = noteSaved ? nil : "笔记未保存，请重试。"
                        }
                    }
                    .buttonStyle(LearningActionStyle(kind: .tinted)).disabled(noteSaved).accessibilityIdentifier("quiz-save-note")
                    if noteSaved, let question = currentQuestion, let answer = try? answering.feedback(for: set) {
                        NavigationLink("查看笔记") { QuizNoteDetail(answer: answer, question: question) }
                    }
                    Text("重讲会再次发送本题、答案和所选项，可能产生费用。原笔记保留。")
                        .font(.footnote).foregroundStyle(JerreaderTheme.secondaryText)
                    Button(explaining ? "正在讲……" : "重新讲解") { explain(payload) }
                        .buttonStyle(LearningActionStyle(kind: .plain)).disabled(explaining)
                } else {
                    Text("发送本题、答案和所选项给 AI，可能产生费用。").font(.footnote).foregroundStyle(JerreaderTheme.secondaryText)
                    Button(explaining ? "正在讲……" : (payload.explanation == nil ? "讲一下" : "讲细一点")) { explain(payload) }
                        .buttonStyle(LearningActionStyle(kind: .tinted)).disabled(explaining).accessibilityIdentifier("quiz-explain")
                }
            }
            HStack {
                Button("题有问题") { confirmRemoval = true }
                    .buttonStyle(LearningActionStyle(kind: .plain)).accessibilityIdentifier("quiz-report")
                Spacer()
                Button(index + 1 == questions.count ? "看结果" : "下一题") { next() }.buttonStyle(LearningActionStyle(kind: .filled)).accessibilityIdentifier("quiz-next")
            }
        }
    }

    private func explain(_ payload: QuizPayloadView) {
        guard let question = currentQuestion, !explaining else { return }
        let token = UUID()
        requestID = token; explaining = true; failure = nil
        let chosen = payload.isOrder ? picks.compactMap { payload.parts.indices.contains($0) ? payload.parts[$0] : nil }.joined() : picks.first.flatMap { payload.options.indices.contains($0) ? payload.options[$0] : nil } ?? picks.map(String.init).joined(separator: ",")
        let correctText = payload.isOrder ? payload.order.compactMap { payload.parts.indices.contains($0) ? payload.parts[$0] : nil }.joined() : payload.answer.flatMap { payload.options.indices.contains($0) ? payload.options[$0] : nil } ?? ""
        let user = "题：\(payload.prompt)\n\(payload.sentence ?? "")\n选项：\(payload.options.joined(separator: " / "))\n正确：\(correctText)\n我选的：\(chosen)"
        let port = LearningTextPorts.make(in: modelContext)
        Task {
            let text = await port.run(
                feature: .quizExplain, system: "用中文简短讲解这道题：答案为什么对，我的选择错在哪。不超过120字。",
                user: user, maxOutputTokens: 300, auto: false
            )
            guard requestID == token, currentQuestion?.id == question.id else { return }
            explaining = false
            guard let text, !text.isEmpty else { failure = "讲解失败，请检查 AI 配置或重试。"; return }
            explanation = text
            if !answering.storeExplanation(for: question, text: text) { failure = "讲解未保存，请点存成笔记重试。" }
        }
    }

    private func reportProblem() {
        guard let question = currentQuestion, answering.removeQuestion(question) else { failure = "未能移除，请重试。"; return }
        questions.remove(at: index)
        if answered != nil && !results.isEmpty { results.removeLast() }
        // Removing also committed the feedback marker. The next row shifted into this slot.
        resetFeedback()
    }

    private func next() {
        do { try answering.acknowledge(set) }
        catch { modelContext.rollback(); failure = "进度未保存，请重试。"; return }
        index += 1
        resetFeedback()
    }

    private func resetFeedback() {
        requestID = UUID(); explaining = false; failure = nil
        picks = []
        answered = nil
        usedHint = false
        hiddenOptions = []
        noteSaved = false
        explanation = nil
        startedAt = Date()
        if index >= questions.count { finishSet() }
    }

    // MARK: 结果

    private func finishSet() {
        guard answering.finish(set: set), let state = try? answering.snapshot(set) else { failure = "成绩未保存，请重试。"; return }
        results = state.results
        let wrong = results.filter { !$0.correct }.map(\.itemKey)
        weakNames = QuizAnswerRules.weakest(wrongItemKeys: wrong, limit: 3).compactMap { key in
            if let item = try? modelContext.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.itemKey == key })).first {
                return item.canonical
            }
            guard let q = questions.first(where: { $0.itemKey == key }), let payload = QuizPayloadView(json: q.payloadJson) else { return nil }
            return payload.sentence ?? payload.prompt
        }
    }

    private var summary: some View {
        let right = results.filter(\.correct).count
        return VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
            LearningCard {
                Text(results.isEmpty ? "本组已无有效题" : "答对 \(right) / \(results.count)").font(.title2.weight(.bold)).accessibilityIdentifier("quiz-score")
                if !results.isEmpty && right == results.count {
                    Text("这组没有错题。").foregroundStyle(JerreaderTheme.secondaryText)
                } else if !weakNames.isEmpty {
                    Text("最薄弱的点").font(.subheadline.weight(.semibold))
                    ForEach(weakNames, id: \.self) { Text("· \($0)") }
                }
            }
            if right < results.count {
                Button("重练错的 \(results.count - right) 道") {
                    do { retrySet = try answering.retryWrong(set) }
                    catch { failure = "未能保存重练题组，请重试。" }
                    if retrySet == nil && failure == nil { failure = "这组错题已不可用，请换个范围。" }
                }
                .buttonStyle(LearningActionStyle(kind: .filled))
                .accessibilityIdentifier("quiz-retry")
            }
            HStack {
                NavigationLink("查看答卷") { QuizAnswerSheet(set: set) }
                NavigationLink(results.isEmpty ? "换个范围" : "再来一组") { QuizSetupView(previous: set.scopeJson) }
                .buttonStyle(LearningActionStyle(kind: .tinted)).accessibilityIdentifier("quiz-again")
                Button("完成") { dismiss() }.buttonStyle(LearningActionStyle(kind: .filled)).accessibilityIdentifier("quiz-done")
            }
        }
    }
}

extension QuizAnswerRecord {
    var selectedIndices: [Int] {
        guard let chosenJson else { return [] }
        return (try? JSONDecoder().decode([Int].self, from: Data(chosenJson.utf8))) ?? []
    }
}

struct QuizHistoryView: View {
    @Query(sort: \QuizSetRecord.createdAt, order: .reverse) private var groups: [QuizSetRecord]

    var body: some View {
        List {
            if history.isEmpty { Text("练习后，答卷和讲解会保存在这里。").foregroundStyle(JerreaderTheme.secondaryText) }
            ForEach(history) { group in
                NavigationLink {
                    if group.status == "done" { QuizAnswerSheet(set: group) }
                    else { QuizSessionView(set: group) }
                } label: {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(label(group))
                        Text(group.createdAt, format: .dateTime.month().day().hour().minute()).font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                    }
                }
            }
        }.navigationTitle("练习记录")
    }

    private var history: [QuizSetRecord] {
        groups.filter { ["doing", "ready", "done"].contains($0.status) && $0.scopeJson != DemoLearningSeed.demoScopeJson }
    }

    private func label(_ group: QuizSetRecord) -> String {
        if group.scopeJson == DemoLearningSeed.demoScopeJson { return "演示 · \(group.questionCount) 题" }
        if let kind = TaskPayload.object(group.scopeJson)["direct"] as? String {
            return kind == "review" ? "已译句复习" : "本机练习"
        }
        return (group.status == "done" ? "查看答卷" : "继续答题") + " · \(group.questionCount) 题"
    }
}

struct QuizAnswerSheet: View {
    let set: QuizSetRecord
    @Environment(\.modelContext) private var context
    @State private var rows: [(question: QuizQuestionRecord, answer: QuizAnswerRecord)] = []
    @State private var failure = false
    @State private var reader: LearningReaderRequest?

    var body: some View {
        List {
            if failure { Text("暂时无法读取答卷。") }
            else if rows.isEmpty { Text("没有有效答题记录。") }
            ForEach(rows, id: \.answer.id) { row in
                if let payload = QuizPayloadView(json: row.question.payloadJson) {
                    NavigationLink {
                        QuizNoteDetail(answer: row.answer, question: row.question)
                    } label: {
                        VStack(alignment: .leading, spacing: 6) {
                            Text(payload.sentence ?? payload.prompt)
                            Text(row.answer.correct ? "答对" : "答错").foregroundStyle(row.answer.correct ? JerreaderTheme.jade : JerreaderTheme.vermilion)
                            if let note = row.answer.explanationNote { Text(readerAnswerDisplay(note)).lineLimit(2).foregroundStyle(JerreaderTheme.secondaryText) }
                        }
                    }
                } else if let pair = try? JSONDecoder().decode([String].self, from: Data(row.question.payloadJson.utf8)), pair.count == 2 {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(pair[0])
                        Text(pair[1]).foregroundStyle(JerreaderTheme.secondaryText)
                        if let request = QuizSourceLink.request(row.question, in: context) {
                            Button("回到原文") { reader = request }
                        }
                    }
                }
            }
        }.navigationTitle("答卷").learningReaderCover($reader)
        .task {
            do {
                let id = set.id
                let answers = try context.fetch(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate { $0.setId == id },
                    sortBy: [SortDescriptor(\.answeredAt)]))
                let byID = Dictionary(answers.map { ($0.questionId, $0) }, uniquingKeysWith: { first, _ in first })
                let snapshot = try QuizAnswering(context: context).snapshot(set)
                rows = snapshot.questions.compactMap { q in byID[q.id].map { (q, $0) } }
            } catch { failure = true }
        }
    }
}
