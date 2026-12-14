import SwiftData
import SwiftUI

/// 做题 (2.10.0 R3): one question at a time, the six types, 看提示 (counts as 模糊), 题有问题, 讲一下 after a wrong
/// or hinted answer, and a summary with the weakest points. Every answer goes into the review.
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
    @State private var noteSaved = false
    @State private var results: [(itemKey: String, correct: Bool)] = []
    @State private var requestID = UUID()
    @State private var failure: String?
    @State private var weakNames: [String] = []

    private var answering: QuizAnswering { QuizAnswering(context: modelContext) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
                if let failure { Text(failure).foregroundStyle(.red) }
                if index >= questions.count { summary } else if let payload = current { question(payload) }
            }
            .padding(.horizontal, JerreaderTheme.pagePadding)
            .padding(.vertical, JerreaderSpacing.md)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(JerreaderCanvasBackground())
        .navigationTitle(index < questions.count ? "第 \(index + 1) / \(questions.count) 题" : "做完了")
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("quiz-session")
        .task { load() }
        .onDisappear { requestID = UUID(); explaining = false }
    }

    private var currentQuestion: QuizQuestionRecord? { questions.indices.contains(index) ? questions[index] : nil }
    private var current: QuizPayloadView? { currentQuestion.flatMap { QuizPayloadView(json: $0.payloadJson) } }

    private func load() {
        guard questions.isEmpty else { return }
        do {
            let state = try answering.snapshot(set)
            results = state.results
            let todo = Set(state.pending.map(\.id))
            questions = state.questions.filter { !todo.contains($0.id) } + state.pending
            index = results.count
            if state.pending.isEmpty { finishSet() }
            else { set.status = "doing"; try modelContext.save() }
        } catch { modelContext.rollback(); failure = "未能读取答卷，请返回重试。" }
        startedAt = Date()
    }

    // MARK: 一道题

    @ViewBuilder
    private func question(_ payload: QuizPayloadView) -> some View {
        LearningCard {
            Text(payload.prompt).font(.headline).accessibilityIdentifier("quiz-prompt")
            if let sentence = payload.sentence {
                Text(sentence).font(.body).foregroundStyle(.primary).accessibilityIdentifier("quiz-sentence")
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
                        Text(option).frame(maxWidth: .infinity, alignment: .leading).multilineTextAlignment(.leading)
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
                         elapsedMs: Int(Date().timeIntervalSince(startedAt) * 1000))
        guard !grade.isEmpty else { failure = "答卷未保存，请重新作答。"; picks = []; return }
        failure = nil
        results.append((question.itemKey ?? "", correct))
        answered = correct
    }

    private func feedback(_ payload: QuizPayloadView, correct: Bool) -> some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.sm) {
            Text(correct ? (usedHint ? "答对了（看了提示，按“模糊”记）" : "答对了") : "答错了")
                .font(.headline).foregroundStyle(correct ? JerreaderTheme.jade : JerreaderTheme.vermilion)
                .accessibilityIdentifier("quiz-result")
            if payload.isOrder {
                Text(payload.order.compactMap { payload.parts.indices.contains($0) ? payload.parts[$0] : nil }.joined())
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            if !correct || usedHint {
                if let explanation {
                    Text(explanation).font(.subheadline).accessibilityIdentifier("quiz-explanation")
                    Button(noteSaved ? "已存成笔记" : "存成笔记") {
                        if let question = currentQuestion {
                            noteSaved = answering.storeExplanation(for: question, text: explanation, note: true)
                            failure = noteSaved ? nil : "笔记未保存，请重试。"
                        }
                    }
                    .buttonStyle(LearningActionStyle(kind: .tinted)).disabled(noteSaved).accessibilityIdentifier("quiz-save-note")
                } else {
                    Button(explaining ? "正在讲……" : "讲一下") { explain(payload) }
                        .buttonStyle(LearningActionStyle(kind: .tinted)).disabled(explaining).accessibilityIdentifier("quiz-explain")
                }
            }
            HStack {
                Button("题有问题") { reportProblem() }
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
        if !results.isEmpty { results.removeLast() }
        index -= 1
        next()
    }

    private func next() {
        requestID = UUID(); explaining = false; failure = nil
        index += 1
        picks = []
        answered = nil
        usedHint = false
        hiddenOptions = []
        explanation = nil
        noteSaved = false
        startedAt = Date()
        if index >= questions.count { finishSet() }
    }

    // MARK: 结果

    private func finishSet() {
        guard answering.finish(set: set), let state = try? answering.snapshot(set) else { failure = "成绩未保存，请重试。"; return }
        results = state.results
        let wrong = results.filter { !$0.correct }.map(\.itemKey)
        weakNames = QuizAnswerRules.weakest(wrongItemKeys: wrong, limit: 3).map { key in
            (try? modelContext.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.itemKey == key })))?.first?.canonical ?? key
        }
    }

    private var summary: some View {
        let right = results.filter(\.correct).count
        return VStack(alignment: .leading, spacing: JerreaderSpacing.md) {
            LearningCard {
                Text(results.isEmpty ? "无有效题" : "答对 \(right) / \(results.count)").font(.title2.weight(.bold)).accessibilityIdentifier("quiz-score")
                if weakNames.isEmpty {
                    Text("这组没有错题。").foregroundStyle(.secondary)
                } else {
                    Text("最薄弱的点").font(.subheadline.weight(.semibold))
                    ForEach(weakNames, id: \.self) { Text("· \($0)") }
                }
            }
            HStack {
                Button("再来一组") {
                    LearningServices.shared.automation?.prepareQuizNow()
                    dismiss()
                }
                .buttonStyle(LearningActionStyle(kind: .tinted)).accessibilityIdentifier("quiz-again")
                Button("完成") { dismiss() }.buttonStyle(LearningActionStyle(kind: .filled)).accessibilityIdentifier("quiz-done")
            }
        }
    }
}
