import Foundation
import SwiftData

// 2.10.0 (R3 batch 3, iOS 界面): what the learning screens do to the data.
// Accepting or dismissing what 整理 found, answering a quiz question and
// recording it in the review, the demo data, and the one plain-text AI call
// (讲题, 本句义). Kept out of the views so XCTest can drive it.

// MARK: - AI availability

enum LearningAIAvailability {
    /// 没配置 AI (PLAN 3.F): no model for the learning tasks and no AI 代理 either.
    @MainActor
    static func isConfigured(_ store: TranslationSettingsStore, settings: LearningSettings = LearningSettings(defaults: .standard)) -> Bool {
        if store.learningConfiguration(settings: settings) != nil { return true }
        return store.provider == .backendProxy && store.backendConfiguration != nil
    }
}

// MARK: - 整理结果 确认

@MainActor
struct LearningItemActions {
    let context: ModelContext
    var now: () -> Date = { Date() }

    /// 接受: a word becomes a word in the notebook (a WordLookup is made and its key filled back), a grammar point
    /// only changes status. Returns false when the word's record could not be made.
    @discardableResult
    func accept(_ item: LearningItemRecord) -> Bool {
        if item.kind == "word" {
            let explanation = WordExplanation(
                surfaceForm: item.surface.isEmpty ? item.canonical : item.surface,
                lemma: item.canonical, reading: item.reading,
                language: LanguageCode(rawValue: item.language) ?? .japanese, partOfSpeech: nil,
                definitions: item.meaning.isEmpty ? [] : [item.meaning], usageNote: nil,
                sentenceContext: firstSentence(of: item)
            )
            if item.itemKey.hasPrefix("demo|") {
                let key = "demo|" + item.id.uuidString
                let record = WordLookupStore.find(key: key, in: context) ?? WordLookupRecord(
                    explanation: explanation, sourceBookTitle: DemoLearningData.bookTitle,
                    lookupCount: 0, isFavorite: true, isInHistory: false)
                if record.modelContext == nil {
                    record.lookupKey = key
                    record.aiProviderIdentifier = "demo"
                    context.insert(record)
                }
                record.isFavorite = true
                item.lookupKey = key
            } else { do {
                let record = try WordLookupStore.record(explanation, sourceBookID: firstBook(of: item)?.id, sourceBookTitle: firstBook(of: item)?.title, at: now(), in: context)
                // Recording counts a lookup; accepting is not one.
                record.lookupCount = max(0, record.lookupCount - 1)
                if !record.isFavorite { try WordLookupStore.setFavorite(true, for: record, in: context) }
                item.lookupKey = record.lookupKey
            } catch {
                context.rollback()
                return false
            } }
        }
        item.status = "accepted"
        item.updatedAt = now()
        do { try context.save() } catch { context.rollback(); return false }
        LearningChange.post()
        return true
    }

    /// 忽略: not offered again (整理 skips dismissed items).
    func dismiss(_ item: LearningItemRecord) {
        item.status = "dismissed"
        item.updatedAt = now()
        try? context.save()
        LearningChange.post()
    }

    func acceptAll(_ items: [LearningItemRecord]) { for item in items { accept(item) } }

    func dismissAll(_ items: [LearningItemRecord]) {
        for item in items { item.status = "dismissed"; item.updatedAt = now() }
        try? context.save()
        LearningChange.post()
    }

    /// 这些我都认识: dismissed, and a word that already has a record is marked known.
    func markKnown(_ items: [LearningItemRecord]) {
        for item in items {
            item.status = "dismissed"
            item.updatedAt = now()
            if let key = item.lookupKey, let word = WordLookupStore.find(key: key, in: context) {
                var state = WordReviewState.decode(word.reviewData)
                state.mark = WordReviewState.markKnown
                word.reviewData = try? JSONEncoder().encode(state)
            }
        }
        try? context.save()
        LearningChange.post()
    }

    private func sourceRows(of item: LearningItemRecord) -> [LearningItemSourceRecord] {
        let key = item.itemKey
        return (try? context.fetch(FetchDescriptor<LearningItemSourceRecord>(
            predicate: #Predicate { $0.itemKey == key }, sortBy: [SortDescriptor(\.createdAt)]
        ))) ?? []
    }

    /// The sentences an item was found in, first seen first.
    func sentences(of item: LearningItemRecord) -> [ReadSentenceRecord] {
        let keys = sourceRows(of: item).map(\.sentenceKey)
        guard !keys.isEmpty else { return [] }
        let rows = (try? context.fetch(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { keys.contains($0.sentenceKey) }))) ?? []
        return keys.compactMap { key in rows.first { $0.sentenceKey == key } }
    }

    private func firstSentence(of item: LearningItemRecord) -> String? { sentences(of: item).first?.sourceText }

    private func firstBook(of item: LearningItemRecord) -> (id: UUID, title: String)? {
        guard let row = sentences(of: item).first(where: { $0.bookID != nil }), let id = row.bookID else { return nil }
        return (id, row.bookTitle ?? "")
    }
}

// MARK: - Answering a quiz

@MainActor
struct QuizAnswering {
    let context: ModelContext
    var now: () -> Date = { Date() }

    var commitRemoval: (ModelContext) throws -> Void = { try $0.save() }

    /// Writes only the practice answer. Formal review scheduling is independent.
    @discardableResult
    func record(
        question: QuizQuestionRecord, correct: Bool, usedHint: Bool, chosen: [Int], elapsedMs: Int? = nil, waitForFeedback: Bool = false
    ) -> String {
        do {
            let id = question.id, group = question.setId
            guard question.status != "removed" else { return "" }
            if let saved = try context.fetch(FetchDescriptor<QuizAnswerRecord>(
                predicate: #Predicate { $0.questionId == id && $0.setId == group })).first { return saved.grade }
            let stamp = now()
            let grade = QuizAnswerRules.grade(correct: correct, usedHint: usedHint)
            let answer = QuizAnswerRecord(questionId: id, setId: group, at: stamp)
            answer.correct = correct
            answer.usedHint = usedHint
            answer.grade = grade
            answer.chosenJson = JerreaderJSONValue.array(chosen.map { .int($0) }).serialized()
            answer.elapsedMs = elapsedMs
            context.insert(answer)
            question.status = "answered"
            // Practice records an answer only. A formal review rating owns the schedule.
            if !waitForFeedback { try markComplete(group) }
            if context.container.schema.entities.contains(where: { $0.name == "LearningLink" }) {
                try LearningUpgrade.put("feedback:" + group.uuidString, id.uuidString, in: context)
            }
            try context.save()
            LearningChange.post()
            return grade
        } catch { context.rollback(); return "" }
    }

    func feedback(for set: QuizSetRecord) throws -> QuizAnswerRecord? {
        guard set.status != "done", context.container.schema.entities.contains(where: { $0.name == "LearningLink" }),
              let marker = try LearningUpgrade.link("feedback:" + set.id.uuidString, in: context),
              let question = UUID(uuidString: marker.value) else { return nil }
        let group = set.id
        return try context.fetch(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate {
            $0.setId == group && $0.questionId == question
        }, sortBy: [SortDescriptor(\.answeredAt)])).first
    }

    func acknowledge(_ set: QuizSetRecord) throws {
        guard context.container.schema.entities.contains(where: { $0.name == "LearningLink" }),
              let marker = try LearningUpgrade.link("feedback:" + set.id.uuidString, in: context) else { return }
        context.delete(marker)
        try markComplete(set.id)
        try context.save()
    }

    private func markComplete(_ group: UUID) throws {
        guard let set = try context.fetch(FetchDescriptor<QuizSetRecord>(predicate: #Predicate { $0.id == group })).first else { return }
        let snapshot = try self.snapshot(set)
        set.questionCount = snapshot.questions.count
        if snapshot.pending.isEmpty {
            set.status = "done"
            if set.finishedAt == nil { set.finishedAt = now() }
        }
    }

    struct Snapshot {
        var questions: [QuizQuestionRecord]
        var pending: [QuizQuestionRecord]
        var results: [(itemKey: String, correct: Bool)]
    }

    /// Create a new local set. Keep the old answer sheet, including its original option order.
    func retryWrong(_ set: QuizSetRecord) throws -> QuizSetRecord? {
        let id = set.id
        let answers = try context.fetch(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate { $0.setId == id },
            sortBy: [SortDescriptor(\.answeredAt)]))
        let wrong = Set(Dictionary(answers.map { ($0.questionId, $0.correct) }, uniquingKeysWith: { first, _ in first })
            .compactMap { key, value in value ? nil : key })
        let stamp = now()
        let created = QuizSetRecord(at: stamp)
        created.status = "ready"
        created.scopeJson = set.scopeJson
        let blocked = try QuizSources.blocked(in: context)
        let rows = try snapshot(set).questions
        var copies: [QuizQuestionRecord] = []
        for old in rows where wrong.contains(old.id) {
            guard let payload = JerreaderStrictJSON.parse(old.payloadJson), let source = QuizTextGate.original(payload),
                  !blocked.contains(QuizTextGate.blockedKey(source)),
                  let shuffled = LearningLoop.retry(payload) else { continue }
            let copy = QuizQuestionRecord(setId: created.id, at: stamp)
            copy.position = copies.count
            copy.type = old.type
            copy.itemKey = old.itemKey
            copy.sentenceKey = old.sentenceKey
            copy.questionHash = old.questionHash
            copy.payloadJson = shuffled.serialized()
            copies.append(copy)
        }
        guard !copies.isEmpty else { return nil }
        created.questionCount = copies.count
        if set.scopeJson != DemoLearningSeed.demoScopeJson {
            var scope = JerreaderStrictJSON.parse(set.scopeJson)?.objectValue ?? [:]
            scope["retryOf"] = .string(id.uuidString)
            scope["count"] = .int(copies.count)
            created.scopeJson = JerreaderJSONValue.object(scope).serialized()
            try LearningUpgrade.put("quizRetry:" + created.id.uuidString, id.uuidString, in: context)
        }
        context.insert(created)
        for copy in copies { context.insert(copy) }
        do { try context.save() } catch { context.rollback(); throw error }
        LearningChange.post()
        return created
    }

    // Never touch a started set, even if its only answer was later reported.
    func recheckUnstarted(_ set: QuizSetRecord) throws {
        guard set.status == "ready", set.scopeJson != DemoLearningSeed.demoScopeJson else { return }
        let group = set.id
        let count = try context.fetchCount(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate { $0.setId == group }))
        guard count == 0 else { return }
        let questions = try snapshot(set).questions
        guard questions.allSatisfy({ $0.status == "pending" }) else { return }
        let blocked = try QuizSources.blocked(in: context)
        for question in questions {
            guard let payload = JerreaderStrictJSON.parse(question.payloadJson),
                  QuizTextGate.keepUnstarted(payload, hasFocus: question.itemKey?.hasPrefix("word|") == true ||
                    question.itemKey?.hasPrefix("grammar|") == true || question.type == QuizTypes.grammarChoice ||
                    question.type == QuizTypes.kanjiReading), let source = QuizTextGate.original(payload),
                  !blocked.contains(QuizTextGate.blockedKey(source)) else {
                question.status = "removed"
                continue
            }
        }
        set.questionCount = questions.filter { $0.status != "removed" }.count
    }

    func snapshot(_ set: QuizSetRecord) throws -> Snapshot {
        let group = set.id
        let questions = try context.fetch(FetchDescriptor<QuizQuestionRecord>(predicate: #Predicate {
            $0.setId == group && $0.status != "removed"
        }, sortBy: [SortDescriptor(\.position)]))
        let rows = try context.fetch(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate { $0.setId == group },
            sortBy: [SortDescriptor(\.answeredAt)]))
        let byID = Dictionary(questions.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let indices = ReaderPracticeRules.acceptedIndices(valid: Set(byID.keys), answers: rows.map(\.questionId))
        let answered = Set(indices.map { rows[$0].questionId })
        let results = indices.map { (byID[rows[$0].questionId]?.itemKey ?? "", rows[$0].correct) }
        return Snapshot(questions: questions, pending: questions.filter { !answered.contains($0.id) }, results: results)
    }

    /// A grammar point has no word record: its FSRS row (kind "grammar", key = itemKey) is all there is.
    func gradeGrammar(itemKey: String, grade: ReviewGrade, at date: Date, forecast: ReviewForecast? = nil) {
        let row = FSRSRows.row(kind: FSRSRows.grammar, key: itemKey, in: context) ?? {
            let created = FSRSStateRecord(itemKind: FSRSRows.grammar, itemKey: itemKey, at: date)
            context.insert(created)
            return created
        }()
        let minutes = JerreaderFSRSScheduler.minutes(from: date)
        let card = row.reps == 0 ? JerreaderFSRSCard.new(atMinutes: minutes) : FSRSRows.card(row)
        let next = forecast?.answer(FSRSRows.grade(grade), atMinutes: minutes)
            ?? JerreaderFSRSScheduler.app.review(card, grade: FSRSRows.grade(grade), atMinutes: minutes)
        FSRSRows.apply(next, to: row)
        row.reps += 1
        if grade == .unknown { row.lapses += 1 }
        row.updatedAt = date
    }

    @discardableResult
    func removeQuestion(_ question: QuizQuestionRecord) -> Bool {
        guard question.status != "removed" else { return true }
        // rollback() restores the store but SwiftData can leave a retained model
        // showing its last assignment. Restore the values observed by the open screen too.
        var restore: [() -> Void] = []
        func preserveSchedule(_ row: FSRSStateRecord) {
            let state = row.state, step = row.step, stability = row.stability, difficulty = row.difficulty
            let due = row.dueAt, last = row.lastReviewAt, stamp = row.updatedAt
            let reps = row.reps, lapses = row.lapses, migrated = row.migratedFromLegacy
            restore.append {
                row.state = state; row.step = step; row.stability = stability; row.difficulty = difficulty
                row.dueAt = due; row.lastReviewAt = last; row.updatedAt = stamp
                row.reps = reps; row.lapses = lapses; row.migratedFromLegacy = migrated
            }
        }
        do {
            let group = question.setId, previous = question.status
            guard let set = try context.fetch(FetchDescriptor<QuizSetRecord>(predicate: #Predicate { $0.id == group })).first else { return false }
            let count = set.questionCount, status = set.status, finished = set.finishedAt
            restore.append {
                question.status = previous
                set.questionCount = count; set.status = status; set.finishedAt = finished
            }
            let questionID = question.id
            let answers = try context.fetch(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate { $0.questionId == questionID }))
            if set.scopeJson != DemoLearningSeed.demoScopeJson,
               context.container.schema.entities.contains(where: { $0.name == "LearningLink" }),
               let payload = JerreaderStrictJSON.parse(question.payloadJson),
               let source = QuizTextGate.original(payload), var fields = payload.objectValue {
                try LearningUpgrade.put(QuizTextGate.blockedKey(source), "1", in: context)
                // Carry explicit reports through existing backups. A local quality rejection has no marker.
                let previousJSON = question.payloadJson
                restore.append { question.payloadJson = previousJSON }
                fields["reported"] = .bool(true)
                question.payloadJson = JerreaderJSONValue.object(fields).serialized()
            }
            question.status = "removed"
            if !answers.isEmpty, let key = question.itemKey,
               let item = try context.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.itemKey == key })).first {
                if item.kind == "word", let lookup = item.lookupKey, let word = WordLookupStore.find(key: lookup, in: context) {
                    let old = LearningStore.state(of: word)
                    let ids = Set(answers.map(\.id))
                    if old.answers.contains(where: { $0.quizAnswerID.map(ids.contains) ?? false }) {
                        if old.answers.allSatisfy({ $0.reviewGrade != nil }) {
                            let data = word.reviewData
                            restore.append { word.reviewData = data }
                            if let row = FSRSRows.row(kind: FSRSRows.word, key: lookup, in: context) { preserveSchedule(row) }
                            var replay = WordReviewState()
                            let service = FSRSReviewService(context: context)
                            for event in old.answers where !(event.quizAnswerID.map(ids.contains) ?? false) {
                                let grade = event.reviewGrade.flatMap(ReviewGrade.init(rawValue:)) ?? (event.known ? .known : .unknown)
                                replay = service.grade(itemKind: FSRSRows.word, itemKey: lookup, legacy: replay, grade: grade,
                                                       at: event.at, bookID: event.bookID)
                                replay.answers[replay.answers.count - 1] = event
                            }
                            if replay.answers.isEmpty, let row = FSRSRows.row(kind: FSRSRows.word, key: lookup, in: context) { context.delete(row) }
                            replay.mark = old.mark
                            replay.paused = old.paused
                            replay.priorAnswers = old.priorAnswers
                            word.reviewData = try JSONEncoder().encode(replay)
                        }
                    }
                } else if item.kind == "grammar", let row = FSRSRows.row(kind: FSRSRows.grammar, key: key, in: context) {
                    let related = try context.fetch(FetchDescriptor<QuizQuestionRecord>(predicate: #Predicate { $0.itemKey == key }))
                    let valid = Set(related.filter { $0.status != "removed" }.map(\.id))
                    let kept = try context.fetch(FetchDescriptor<QuizAnswerRecord>(sortBy: [SortDescriptor(\.answeredAt)]))
                        .filter { valid.contains($0.questionId) }
                    if row.reps == kept.count + answers.count {
                        preserveSchedule(row)
                        row.reps = 0; row.lapses = 0
                        for answer in kept {
                            gradeGrammar(itemKey: key, grade: ReviewGrade(rawValue: answer.grade) ?? .unknown, at: answer.answeredAt)
                        }
                        if kept.isEmpty { context.delete(row) }
                    }
                }
            }
            if context.container.schema.entities.contains(where: { $0.name == "LearningLink" }),
               let marker = try LearningUpgrade.link("feedback:" + question.setId.uuidString, in: context),
               UUID(uuidString: marker.value) == questionID {
                context.delete(marker)
            }
            try markComplete(question.setId)
            try commitRemoval(context)
            LearningChange.post()
            return true
        } catch {
            for undo in restore.reversed() { undo() }
            context.rollback()
            return false
        }
    }

    @discardableResult
    func finish(set: QuizSetRecord) -> Bool {
        do { try markComplete(set.id); try context.save(); return true }
        catch { context.rollback(); return false }
    }

    @discardableResult
    func storeExplanation(for question: QuizQuestionRecord, text: String, note: Bool = false) -> Bool {
        let id = question.id
        guard question.status == "answered", !text.isEmpty else { return false }
        do {
            guard let answer = try context.fetch(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate { $0.questionId == id },
                sortBy: [SortDescriptor(\.answeredAt)])).first else { return false }
            answer.explanationText = text
            if note && answer.explanationNote == nil { answer.explanationNote = text }
            try context.save()
            return true
        } catch { context.rollback(); return false }
    }

    @discardableResult
    func saveExplanationAsNote(for question: QuizQuestionRecord) -> Bool {
        let id = question.id
        guard let answer = (try? context.fetch(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate { $0.questionId == id },
            sortBy: [SortDescriptor(\.answeredAt)])))?.first, let text = answer.explanationText else { return false }
        return storeExplanation(for: question, text: text, note: true)
    }

    /// Questions of a set that are still to do, in order.
    static func pending(set: QuizSetRecord, in context: ModelContext) -> [QuizQuestionRecord] {
        let id = set.id
        let rows = (try? context.fetch(FetchDescriptor<QuizQuestionRecord>(
            predicate: #Predicate { $0.setId == id }, sortBy: [SortDescriptor(\.position)]
        ))) ?? []
        return rows.filter { $0.status == "pending" }
    }

    /// The set the reader can start now: a ready or doing one, newest first.
    static func openSet(in context: ModelContext) -> QuizSetRecord? {
        let descriptor = FetchDescriptor<QuizSetRecord>(
            predicate: #Predicate { $0.status == "ready" || $0.status == "doing" }, sortBy: [SortDescriptor(\.createdAt, order: .reverse)]
        )
        let rows = (try? context.fetch(descriptor)) ?? []
        return rows.first { $0.status == "doing" } ?? rows.first
    }
}

// MARK: - The plain-text call (讲题, 本句义)

/// One request, plain text back, no JSON check and no retry. `MockLearningText` stands in for tests.
@MainActor
protocol LearningTextPort: AnyObject {
    /// nil: nothing was sent (no model, or the day's cap held an automatic call) or the request failed.
    func run(feature: AIUsageFeature, system: String, user: String, maxOutputTokens: Int, auto: Bool) async -> String?
}

@MainActor
final class LearningTextService: LearningTextPort {
    private let settings: () -> LearningSettings
    private let translationSettings: @MainActor () -> TranslationSettingsStore
    private let tokensToday: @MainActor () -> Int

    init(
        settings: @escaping () -> LearningSettings = { LearningSettings(defaults: .standard) },
        translationSettings: @escaping @MainActor () -> TranslationSettingsStore = { TranslationSettingsStore() },
        tokensToday: @escaping @MainActor () -> Int
    ) {
        self.settings = settings
        self.translationSettings = translationSettings
        self.tokensToday = tokensToday
    }

    func run(feature: AIUsageFeature, system: String, user: String, maxOutputTokens: Int, auto: Bool) async -> String? {
        let learning = settings()
        let revision = LearningAttempt.revision
        if auto {
            guard learning.allowsAutomatic(feature),
                  await LearningNetwork.isOnWiFi(allowMetered: !learning.wifiOnly), settings() == learning, revision == LearningAttempt.revision else { return nil }
        }
        let used = learning.dailyTokenCap > 0 ? tokensToday() : 0
        if LearningUsageCap.verdict(auto: auto, tokensToday: used, cap: learning.dailyTokenCap) == .stopped { return nil }
        let store = translationSettings()
        do {
            if learning.modelProviderId.isEmpty, store.provider == .backendProxy, let backend = store.backendConfiguration {
                let caller = AIStructuredProxyCaller(configuration: backend, client: URLSessionBackendTranslationHTTPClient.learning)
                let request = JerreaderStructuredRequestBuilder.request(
                    format: .chatCompletions, model: backend.model ?? "", system: system, user: user, maxOutputTokens: maxOutputTokens
                )
                let response = try await caller.send(request, feature: feature)
                guard !auto || (settings().allowsAutomatic(feature) && revision == LearningAttempt.revision) else { return nil }
                return Self.text(of: response, format: .chatCompletions)
            }
            guard let configuration = store.learningConfiguration(settings: learning) else { return nil }
            let caller = AIStructuredCaller(configuration: configuration, client: URLSessionBackendTranslationHTTPClient.learning)
            let format = AIStructuredCaller.format(of: configuration.style)
            let extra = AIStructuredCaller.jsonFields(AIRequestTuning.extraFields(
                kind: configuration.provider, style: configuration.style, model: configuration.model,
                reasoning: configuration.reasoning, quick: true
            ))
            let request = JerreaderStructuredRequestBuilder.request(
                format: format, model: configuration.model, system: system, user: user,
                maxOutputTokens: maxOutputTokens, temperature: 0.2, extraFields: extra
            )
            let response = try await caller.send(request, feature: feature)
            guard !auto || (settings().allowsAutomatic(feature) && revision == LearningAttempt.revision) else { return nil }
            return Self.text(of: response, format: format)
        } catch {
            return nil
        }
    }

    private static func text(of reply: JerreaderHTTPResult, format: JerreaderAPIFormat) -> String? {
        guard (200 ..< 300).contains(reply.status), let body = JerreaderStrictJSON.parse(reply.body) else { return nil }
        let text = JerreaderStructuredText.answerText(format: format, body: body).trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? nil : text
    }
}

@MainActor
final class MockLearningText: LearningTextPort {
    var answer: String?
    private(set) var requests: [(feature: AIUsageFeature, system: String, user: String)] = []

    init(answer: String? = "（演示）这一句里的意思。") { self.answer = answer }

    func run(feature: AIUsageFeature, system: String, user: String, maxOutputTokens: Int, auto: Bool) async -> String? {
        requests.append((feature, system, user))
        return answer
    }
}

enum LearningTextPorts {
    /// The port the screens use; a UI test (`--jerreader-mock-learning-ai`) gets the mock.
    @MainActor
    static func make(in context: ModelContext) -> any LearningTextPort {
#if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--jerreader-mock-learning-ai") { return MockLearningText() }
#endif
        return LearningTextService(tokensToday: { LearningUsageToday.tokens(in: context) })
    }
}

// MARK: - 本句义 (点词自动跟出本句义)

/// The word window's 本句义: one plain-text call (feature `.explain`, an automatic call, so the day's cap holds it),
/// about a second after the card shows its answer. Nothing is sent in 安静, past the cap, or with no AI; a failed or
/// empty answer shows nothing. The window keeps the answer by word and sentence.
@MainActor
struct WordSenseFollower {
    var port: any LearningTextPort
    var settings: () -> LearningSettings = { LearningSettings(defaults: .standard) }
    var aiConfigured: @MainActor () -> Bool
    var tokensToday: @MainActor () -> Int

    var revision: @MainActor () -> Int = { LearningAttempt.revision }

    var permission: Int? { settings().allowsAutomatic(.explain) ? revision() : nil }

    /// The delay between the card's answer and the call.
    static let delay: Duration = .seconds(1)

    /// The cleaned one-line meaning in this sentence, or nil when nothing was sent or nothing usable came back.
    func follow(word: String, sentence: String, expected: Int? = nil) async -> String? {
        guard let token = permission, expected == nil || token == expected else { return nil }
        let learning = settings()
        let used = learning.dailyTokenCap > 0 ? tokensToday() : 0
        guard SenseFollowRules.shouldFollow(
            proactivity: learning.proactivity, aiConfigured: aiConfigured(), tokensToday: used, cap: learning.dailyTokenCap
        ) else { return nil }
        guard let raw = await port.run(
            feature: .explain, system: SenseFollowRules.system, user: SenseFollowRules.user(word: word, sentence: sentence),
            maxOutputTokens: SenseFollowRules.maxOutputTokens, auto: true
        ), permission == token else { return nil }
        return SenseFollowRules.clean(raw)
    }

    /// The follower the reader uses; a UI test (`--jerreader-mock-learning-ai`) gets the mock and an AI that is "set up".
    static func make(in context: ModelContext, translationSettings: TranslationSettingsStore) -> WordSenseFollower {
        var configured: @MainActor () -> Bool = { LearningAIAvailability.isConfigured(translationSettings) }
#if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--jerreader-mock-learning-ai") { configured = { true } }
#endif
        return WordSenseFollower(
            port: LearningTextPorts.make(in: context), aiConfigured: configured,
            tokensToday: { LearningUsageToday.tokens(in: context) }
        )
    }
}

// MARK: - 演示

@MainActor
struct DemoLearningSeed {
    let context: ModelContext
    var defaults: UserDefaults = .standard
    var now: () -> Date = { Date() }
    var commit: (ModelContext) throws -> Void = { try $0.save() }
    static let demoScopeJson = "{\"source\":\"demo\"}"

    /// The button shows when nothing was organised yet, no AI is set up, and the demo was not made before.
    static func isOffered(in context: ModelContext, aiConfigured: Bool, defaults: UserDefaults = .standard) -> Bool {
        if aiConfigured || defaults.bool(forKey: DemoLearningData.flagKey) { return false }
        return (try? context.fetchCount(FetchDescriptor<LearningItemRecord>())) == 0
    }

    /// Our own sample sentences (not from a book): eight suggested items, their sentences, and a ready quiz set.
    func seed() throws {
        guard !defaults.bool(forKey: DemoLearningData.flagKey),
              try context.fetchCount(FetchDescriptor<LearningItemRecord>()) == 0,
              !Self.hasDemo(in: context) else { return }
        // A SwiftData unique-key insert can overwrite an existing record.
        let keys = DemoLearningData.sentences.enumerated().map {
            ReadSentenceRules.key(bookID: nil, pageIndex: $0.offset, text: "demo|" + $0.element.text)
        }
        guard try context.fetchCount(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate {
            keys.contains($0.sentenceKey)
        })) == 0 else { return }
        try write { insertSamples(keys: keys, at: now()) }
        defaults.set(true, forKey: DemoLearningData.flagKey)
        LearningChange.post()
    }

    private func insertSamples(keys: [String], at stamp: Date) {
        for (index, sentence) in DemoLearningData.sentences.enumerated() {
            let key = keys[index]
            let row = ReadSentenceRecord(
                sentenceKey: key, bookID: nil, bookTitle: DemoLearningData.bookTitle, origin: "card",
                sourceText: sentence.text, translatedText: sentence.translation, sourceLanguage: "ja",
                targetLanguage: "zh-Hans", providerIdentifier: "demo", pageIndex: index, at: stamp
            )
            row.unknownOrigin = true
            context.insert(row)
        }
        var itemKeys: [String] = []
        for demo in DemoLearningData.items {
            let itemKey = "demo|" + LearningItemRules.itemKey(kind: demo.kind, language: DemoLearningData.language, canonical: demo.canonical)
            itemKeys.append(itemKey)
            let item = LearningItemRecord(itemKey: itemKey, kind: demo.kind, language: DemoLearningData.language, canonical: demo.canonical, at: stamp)
            item.surface = demo.surface
            item.reading = demo.reading
            item.meaning = demo.meaning
            item.level = demo.level
            item.levelSource = demo.levelSource
            item.isHomograph = demo.homograph
            item.dictConfirmed = demo.kind == "word"
            item.status = "suggested"
            item.sourceCount = 1
            context.insert(item)
            context.insert(LearningItemSourceRecord(itemKey: itemKey, sentenceKey: keys[demo.sentenceIndex], fragment: demo.surface, at: stamp))
        }
        makeDemoSet(itemKeys: itemKeys, sentenceKeys: keys, at: stamp)
    }

    private func makeDemoSet(itemKeys: [String], sentenceKeys: [String], at stamp: Date) {
        let set = QuizSetRecord(at: stamp)
        set.scopeJson = Self.demoScopeJson
        set.status = "ready"
        set.prepared = false
        let drafts: [(Int, String)] = [
            (0, JerreaderJSONValue.object([
                "type": .string(QuizTypes.wordMeaning), "prompt": .string("「散歩」在这句里是什么意思？"),
                "sentence": .string(DemoLearningData.sentences[0].text),
                "options": .array(["散步", "跑步", "买东西", "搬家"].map { .string($0) }), "answer": .int(0),
            ]).serialized()),
            (1, JerreaderJSONValue.object([
                "type": .string(QuizTypes.cloze), "prompt": .string("选出填入空格的词"),
                "sentence": .string("彼は＿＿を守る人だと思う。"), "blank": .string("約束"),
                "options": .array(["約束", "試合", "手紙", "散歩"].map { .string($0) }), "answer": .int(0),
            ]).serialized()),
            (2, JerreaderJSONValue.object([
                "type": .string(QuizTypes.sentenceOrder), "prompt": .string("把这些小段排回原句"),
                "parts": .array(["試合は続いた", "雨が降っているにも", "かかわらず、"].map { .string($0) }),
                "order": .array([1, 2, 0].map { .int($0) }),
            ]).serialized()),
        ]
        for (position, payload) in drafts.enumerated() {
            let question = QuizQuestionRecord(setId: set.id, at: stamp)
            question.position = position
            question.itemKey = itemKeys[drafts[position].0 == 0 ? 0 : (drafts[position].0 == 1 ? 1 : 6)]
            question.sentenceKey = sentenceKeys[min(position == 0 ? 0 : (position == 1 ? 1 : 2), sentenceKeys.count - 1)]
            question.type = QuizPayloadView(json: payload.1)?.type ?? ""
            question.payloadJson = payload.1
            question.questionHash = "demo-\(position)"
            context.insert(question)
        }
        set.questionCount = drafts.count
        context.insert(set)
    }

    // A single save on the main actor. Rollback must never undo unrelated pending user edits.
    private func write(_ changes: () throws -> Void) throws {
        if context.hasChanges { try context.save() }
        do {
            try changes()
            try commit(context)
        } catch {
            context.rollback()
            throw error
        }
    }

    // The original seed used a private key. 2.10.0 backup restore recomputed the
    // key from plain text, so require the rest of the sample identity as well.
    private static func samples(in context: ModelContext) throws -> [ReadSentenceRecord] {
        try context.fetch(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate {
            $0.providerIdentifier == "demo" && $0.bookID == nil
        })).filter { row in
            guard let index = row.pageIndex, DemoLearningData.sentences.indices.contains(index),
                  row.bookTitle == DemoLearningData.bookTitle, row.unknownOrigin,
                  row.origin == "card", row.locatorJSON == nil, row.regionJSON == nil, row.cropFileName == nil
            else { return false }
            let sample = DemoLearningData.sentences[index]
            return row.sourceText == sample.text && row.translatedText == sample.translation &&
                ["demo|" + sample.text, sample.text].contains {
                    ReadSentenceRules.key(bookID: nil, pageIndex: index, text: $0) == row.sentenceKey
                }
        }
    }

    private static func matches(_ link: LearningItemSourceRecord, _ row: ReadSentenceRecord) -> DemoLearningData.Item? {
        DemoLearningData.items.first { sample in
            sample.sentenceIndex == row.pageIndex && link.createdAt == row.firstReadAt &&
            [link.itemKey, String(link.itemKey.dropFirst(5))].contains(
                LearningItemRules.itemKey(kind: sample.kind, language: DemoLearningData.language, canonical: sample.canonical)) &&
            (link.itemKey.hasPrefix("demo|") || link.itemKey.hasPrefix(sample.kind + "|")) &&
            link.fragment == sample.surface && (link.senseNote.isEmpty || link.senseNote == sample.meaning)
        }
    }

    private func isUntouched(_ item: LearningItemRecord, sample: DemoLearningData.Item, created: Date) throws -> Bool {
        if item.itemKey.hasPrefix("demo|"), item.createdAt == created,
           item.meaning == sample.meaning, item.grammarNoteIdsJson == nil,
           item.lookupKey == nil || item.lookupKey?.hasPrefix("demo|") == true {
            if item.status == "accepted" && item.kind == "word" && item.lookupKey == nil { return false }
            let key = item.itemKey
            return try context.fetchCount(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate { $0.itemKey == key })) == 0
        }
        guard item.createdAt == created, item.updatedAt == created, item.status == "suggested",
              item.sourceCount == 1, item.lookupKey == nil, item.grammarNoteIdsJson == nil,
              item.kind == sample.kind, item.language == DemoLearningData.language, item.canonical == sample.canonical,
              item.surface == sample.surface, item.reading == sample.reading, item.meaning == sample.meaning,
              item.level == sample.level, item.levelSource == sample.levelSource, item.isHomograph == sample.homograph,
              item.dictConfirmed == (sample.kind == "word") else { return false }
        let key = item.itemKey
        let lookup = item.language + "|" + item.canonical
        if try context.fetchCount(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate {
            $0.itemKey == key || $0.itemKey == lookup
        })) > 0 { return false }
        if sample.kind == "word" {
            return try context.fetchCount(FetchDescriptor<WordLookupRecord>(predicate: #Predicate {
                $0.lookupKey == lookup && $0.isFavorite
            })) == 0
        }
        return try context.fetchCount(FetchDescriptor<GrammarLevelCacheRecord>(predicate: #Predicate {
            $0.grammarKey == lookup && $0.source == "user"
        })) == 0
    }

    /// Only detach links created with an identified sample. A shared item key is never proof of ownership.
    func clear() throws {
        try write {
            let scope = Self.demoScopeJson
            let sets = try context.fetch(FetchDescriptor<QuizSetRecord>(predicate: #Predicate { $0.scopeJson == scope }))
            let demoIDs = Set(sets.map(\.id))
            var removed: [String: (DemoLearningData.Item, Date)] = [:]
            var removedLinks = Set<UUID>()
            for sentence in try Self.samples(in: context) {
                let key = sentence.sentenceKey
                let links = try context.fetch(FetchDescriptor<LearningItemSourceRecord>(predicate: #Predicate { $0.sentenceKey == key }))
                var keepSentence = false
                for link in links {
                    guard let sample = Self.matches(link, sentence) else { keepSentence = true; continue }
                    removed[link.itemKey] = (sample, link.createdAt)
                    removedLinks.insert(link.id)
                    context.delete(link)
                }
                let referenced = try context.fetch(FetchDescriptor<QuizQuestionRecord>(predicate: #Predicate {
                    $0.sentenceKey == key
                })).contains { !demoIDs.contains($0.setId) }
                if !keepSentence && !referenced { context.delete(sentence) }
            }
            for (key, origin) in removed {
                guard let item = try context.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate {
                    $0.itemKey == key
                })).first else { continue }
                let count = try context.fetch(FetchDescriptor<LearningItemSourceRecord>(predicate: #Predicate {
                    $0.itemKey == key
                })).filter { !removedLinks.contains($0.id) }.count
                let usedInQuiz = try context.fetch(FetchDescriptor<QuizQuestionRecord>(predicate: #Predicate {
                    $0.itemKey == key
                })).contains { !demoIDs.contains($0.setId) }
                if count == 0, !usedInQuiz, try isUntouched(item, sample: origin.0, created: origin.1) {
                    context.delete(item)
                } else {
                    item.sourceCount = count
                }
            }
            for word in try context.fetch(FetchDescriptor<WordLookupRecord>()) where word.lookupKey.hasPrefix("demo|") {
                context.delete(word)
            }
            for state in try context.fetch(FetchDescriptor<FSRSStateRecord>()) where state.itemKind == "word" && state.itemKey.hasPrefix("demo|") {
                context.delete(state)
            }
            if context.container.schema.entities.contains(where: { $0.name == "LearningLink" }) {
                let feedback = Set(sets.map { "feedback:" + $0.id.uuidString })
                for link in try context.fetch(FetchDescriptor<LearningLink>()) where
                    link.key.hasPrefix("pausedWord:demo|") || feedback.contains(link.key) { context.delete(link) }
            }
            for set in sets {
                let id = set.id
                for q in try context.fetch(FetchDescriptor<QuizQuestionRecord>(predicate: #Predicate { $0.setId == id })) { context.delete(q) }
                for a in try context.fetch(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate { $0.setId == id })) { context.delete(a) }
                context.delete(set)
            }
        }
        LearningChange.post()
    }

    static func hasDemo(in context: ModelContext) -> Bool {
        let scope = demoScopeJson
        if (try? context.fetchCount(FetchDescriptor<QuizSetRecord>(predicate: #Predicate { $0.scopeJson == scope }))) ?? 0 > 0 {
            return true
        }
        // Old or partially restored data can have sources but no quiz set.
        for sentence in (try? samples(in: context)) ?? [] {
            let key = sentence.sentenceKey
            let links = try? context.fetch(FetchDescriptor<LearningItemSourceRecord>(predicate: #Predicate { $0.sentenceKey == key }))
            if links?.contains(where: { matches($0, sentence) != nil }) == true { return true }
        }
        return false
    }
}

struct QuizReviewCandidate: Identifiable {
    let question: QuizQuestionRecord
    let correct: Bool
    let hint: Bool
    let kind: String
    let focus: String
    let source: String
    let translation: String
    let meaning: String
    let language: LanguageCode
    let origin: ReadSentenceRecord?
    let originalFavorite: TranslationFavoriteRecord?
    let originalWord: WordLookupRecord?

    var id: UUID { question.id }
    var label: String { kind == "w" || kind == "g" ? focus : source }
    let entry: WordExplanation?
    var preview: String { entry.map { "收这个词：" + ($0.lemma ?? $0.surfaceForm) } ?? ("收这句：" + source) }

    static func lookup(_ focus: String, language: LanguageCode, source: String) async -> WordExplanation? {
        let hit: BundledDictionaryEntry?
        switch language {
        case .english: hit = await BundledDictionaryStore.shared.english(focus)
        case .japanese: hit = await BundledDictionaryStore.shared.japanese(focus)
        case .simplifiedChinese: hit = nil
        }
        guard let hit, !hit.lemma.isEmpty, !hit.definitions.isEmpty else { return nil }
        return WordExplanation(surfaceForm: hit.lemma, lemma: hit.lemma, reading: hit.reading, language: language,
            partOfSpeech: hit.partOfSpeech, definitions: hit.definitions, inflectionNote: hit.inflectionNote,
            usageNote: hit.usageNote, sentenceContext: source, examTags: hit.examTags, entryID: hit.entryID)
    }

    @MainActor static func candidates(_ set: QuizSetRecord, in context: ModelContext) async throws -> [Self] {
        let group = set.id
        let answers = try context.fetch(FetchDescriptor<QuizAnswerRecord>(predicate: #Predicate { $0.setId == group },
            sortBy: [SortDescriptor(\.answeredAt)]))
        let byID = Dictionary(answers.map { ($0.questionId, $0) }, uniquingKeysWith: { first, _ in first })
        var rows: [Self] = []
        for q in try QuizAnswering(context: context).snapshot(set).questions {
            guard let answer = byID[q.id], !answer.correct || answer.usedHint,
                  let payload = JerreaderStrictJSON.parse(q.payloadJson),
                  let source = QuizTextGate.original(payload) else { continue }
            let key = q.sentenceKey ?? ""
            let origin = try context.fetch(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { $0.sentenceKey == key })).first
            var favorite: TranslationFavoriteRecord?
            var word: WordLookupRecord?
            if let item = q.itemKey, item.hasPrefix("sentence|") {
                let k = String(item.dropFirst(9))
                favorite = try context.fetch(FetchDescriptor<TranslationFavoriteRecord>(predicate: #Predicate { $0.favoriteKey == k })).first
            }
            if let item = q.itemKey, item.hasPrefix("word|") {
                word = WordLookupStore.find(key: String(item.dropFirst(5)), in: context)
            }
            let focus = payload["focus"]?.stringValue ?? word?.surfaceForm ?? ""
            let kind = payload["kind"]?.stringValue ?? (q.type == QuizTypes.wordMeaning && !focus.isEmpty ? "w" : "m")
            let language = payload["language"]?.stringValue.flatMap(LanguageCode.init(rawValue:)) ??
                origin.flatMap { LanguageCode(rawValue: $0.sourceLanguage) } ?? favorite?.sourceLanguage ?? word?.language ??
                (source.allSatisfy { !$0.isLetter || $0.isASCII } ? .english : .japanese)
            let meaning: String
            if case .int(let index) = payload["answer"] { meaning = payload["options"]?[index]?.stringValue ?? "" }
            else { meaning = "" }
            let translation = favorite?.translatedText ?? origin?.translatedText ?? payload["translation"]?.stringValue ??
                (kind == "m" && q.type == QuizTypes.wordMeaning ? meaning : payload["y"]?.stringValue ?? "")
            let target = LearningLoop.target(correct: answer.correct, hint: answer.usedHint, selected: true, kind: kind)
            let entry: WordExplanation?
            if let word, word.isFavorite { entry = word.wordExplanation }
            else { entry = target == "word" ? await lookup(focus, language: language, source: source) : nil }
            try Task.checkCancellation()
            rows.append(Self(question: q, correct: answer.correct, hint: answer.usedHint, kind: kind, focus: focus,
                        source: source, translation: translation, meaning: meaning, language: language, origin: origin,
                        originalFavorite: favorite, originalWord: word, entry: entry))
        }
        return rows
    }
}

@MainActor
struct QuizReviewUndo {
    let start: TimeInterval
    let actions: [() -> Void]
    func undo(in context: ModelContext) throws {
        guard LearningLoop.undoable(milliseconds: Int((ProcessInfo.processInfo.systemUptime - start) * 1000)) else { return }
        for action in actions.reversed() { action() }
        do { try context.save(); LearningChange.post() } catch { context.rollback(); throw error }
    }
}

extension QuizAnswering {
    /// Accelerating a card doesn't answer it. Save both representations of the due date, keeping its interval.
    func addToReview(_ selected: [QuizReviewCandidate]) throws -> QuizReviewUndo {
        let stamp = now()
        var undo: [() -> Void] = []
        var changed = Set<String>()
        func advance(_ data: Data?, _ kind: String, _ key: String) throws -> Data {
            var state = WordReviewState.decode(data)
            if state.isNew { state.lastScheduledAt = stamp }
            state.dueAt = min(stamp, state.dueAt == .distantPast ? stamp : state.dueAt)
            state.mark = nil
            state.paused = false
            if let fsrs = FSRSRows.row(kind: kind, key: key, in: context), fsrs.dueAt > stamp {
                let old = fsrs.dueAt
                let revision = fsrs.updatedAt
                fsrs.dueAt = stamp
                undo.append { if fsrs.dueAt == stamp && fsrs.updatedAt == revision { fsrs.dueAt = old } }
            }
            return try JSONEncoder().encode(state)
        }
        do {
            for candidate in selected {
                let location = QuizSourceLink.request(candidate.question, in: context)
                let book = candidate.origin?.bookID ?? candidate.originalFavorite?.bookID ?? location?.bookID ?? candidate.originalWord?.sourceBookID
                let title = candidate.origin?.bookTitle ?? candidate.originalFavorite?.bookTitle ?? candidate.originalWord?.sourceBookTitle
                if let explanation = candidate.entry {
                    let key = candidate.originalWord.flatMap { $0.isFavorite ? $0.lookupKey : nil }
                        ?? WordLookupRecord.makeLookupKey(for: explanation)
                    guard changed.insert("word|" + key).inserted else { continue }
                    let existing = WordLookupStore.find(key: key, in: context)
                    let row = existing ?? WordLookupRecord(explanation: explanation, sourceBookID: book, sourceBookTitle: title,
                        lookupCount: 0, createdAt: stamp, lastLookedUpAt: stamp, isFavorite: true, isInHistory: false)
                    let old = row.reviewData, saved = row.isFavorite, last = row.lastLookedUpAt
                    if existing == nil { context.insert(row) }
                    var createdPlace: WordEncounterRecord?
                    if existing == nil, let book {
                        let page = candidate.origin?.pageIndex ?? candidate.originalFavorite?.pageIndex ?? location?.pageIndex
                        let encounterKey = WordEncounterRules.key(lookupKey: key, bookID: book.uuidString,
                            pageIndex: page, sentence: candidate.source)
                        let place = WordEncounterRecord(encounterKey: encounterKey, lookupKey: key,
                            bookID: book, bookTitle: title, sourceKind: page == nil ? .book : .comic,
                            sentence: candidate.source, surface: candidate.focus, translation: candidate.translation,
                            locatorJSON: candidate.origin?.locatorJSON ?? candidate.originalFavorite?.locatorJSON ?? location?.locatorJSON,
                            pageIndex: page, regionJSON: candidate.origin?.regionJSON ?? candidate.originalFavorite?.regionJSON, at: stamp)
                        context.insert(place)
                        createdPlace = place
                    }
                    let updated = try advance(old, FSRSRows.word, key)
                    row.isFavorite = true
                    row.reviewData = updated
                    undo.append {
                        guard row.reviewData == updated && row.lastLookedUpAt == last && row.isFavorite else { return }
                        if existing == nil {
                            if let createdPlace {
                                guard createdPlace.lastSeenAt == stamp else { return }
                                context.delete(createdPlace)
                            }
                            context.delete(row)
                        } else { row.reviewData = old; row.isFavorite = saved }
                    }
                } else {
                    let text = candidate.source
                    let lang = candidate.language.rawValue
                    let page = candidate.origin?.pageIndex ?? candidate.originalFavorite?.pageIndex ?? location?.pageIndex
                    let matches = try context.fetch(FetchDescriptor<TranslationFavoriteRecord>(
                        predicate: #Predicate { $0.sourceText == text && $0.sourceLanguageRawValue == lang }))
                    let existing = candidate.originalFavorite ?? matches.first {
                        $0.bookID == book && (text.utf16.count > 8 || $0.pageIndex == page)
                    }
                    let key = existing?.favoriteKey ?? book.map { TranslationFavoriteStore.identity($0, text, candidate.language, page) }
                        ?? "quiz-" + LearningText.sha256Hex(lang + "|" + text)
                    guard changed.insert("sentence|" + key).inserted else { continue }
                    let row = existing ?? TranslationFavoriteRecord(favoriteKey: key, sourceText: text,
                        translatedText: candidate.translation, sourceLanguage: candidate.language, targetLanguage: .simplifiedChinese,
                        providerIdentifier: "quiz", bookID: book, bookTitle: title,
                        locatorJSON: candidate.origin?.locatorJSON ?? location?.locatorJSON, createdAt: stamp, updatedAt: stamp)
                    if existing == nil {
                        row.sourceKindRawValue = candidate.origin?.sourceKind ?? (page == nil ? "book" : "comic")
                        row.pageIndex = page
                        row.regionJSON = candidate.origin?.regionJSON
                        context.insert(row)
                    }
                    let old = row.reviewData, revision = row.updatedAt
                    let updated = try advance(old, FSRSRows.sentence, key)
                    row.reviewData = updated
                    undo.append {
                        guard row.reviewData == updated && row.updatedAt == revision else { return }
                        if existing == nil { context.delete(row) } else { row.reviewData = old }
                    }
                }
            }
            try context.save()
            LearningChange.post()
            return QuizReviewUndo(start: ProcessInfo.processInfo.systemUptime, actions: undo)
        } catch {
            for action in undo.reversed() { action() }
            context.rollback()
            throw error
        }
    }
}
