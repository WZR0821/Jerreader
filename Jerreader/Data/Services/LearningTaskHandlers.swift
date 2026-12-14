import Foundation
import SwiftData

// 2.10.0 (R3 batch 2): the three background tasks of the learning features on
// the queue of batch 1: 整理 (organize), 备题 (quiz_prepare) and 分级 (grade).
// They are the Swift side of Android's learning/LearningTaskHandlers.kt: the
// same prompts and validators (`LearningTaskLogic.swift`), the same table
// writes, the same failure classes. What cannot be cured by another try
// (no consent, no model, the day's cap, a used-up quota, too little material)
// stops the job as failed; everything else is tried once more by the queue.

typealias LearningTaskFailure = LearningTaskQueue.Failure

/// The failure a response with no usable answer ends in, or nil when it parsed.
@MainActor
func learningFailure<Item>(of response: LearningAIResponse<Item>) -> LearningTaskFailure? {
    switch response.stopped {
    case .dailyLimit?: return LearningTaskFailure(category: "dailyLimit", retry: false)
    case .notConfigured?: return LearningTaskFailure(category: "notConfigured", retry: false)
    case nil: break
    }
    if let result = response.result, result.outcome == .parsed { return nil }
    if response.quotaExhausted { return LearningTaskFailure(category: "quota", retry: false) }
    let reason = response.result?.degradedReason?.rawValue ?? "requestFailed"
    return LearningTaskFailure(category: "degraded:" + reason)
}

private enum TaskPayload {
    static func object(_ json: String) -> [String: Any] {
        (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] ?? [:]
    }
}

// MARK: - 整理

/// 整理: unorganised read sentences, 20 a request, become words and grammar points, checked against the sentence
/// before they are kept.
@MainActor
final class OrganizeTaskHandler {
    static let defaultMaxBatches = 5

    private let context: ModelContext
    private let ai: any LearningAIPort
    private let settings: () -> LearningSettings
    private let lexicon: any LearningLexicon
    /// Called when new grammar points are waiting for a level (the host queues 分级); the flag is "automatic".
    private let needsGrading: (Bool) -> Void
    private let now: () -> Date

    init(
        context: ModelContext, ai: any LearningAIPort, settings: @escaping () -> LearningSettings,
        lexicon: any LearningLexicon, needsGrading: @escaping (Bool) -> Void = { _ in }, now: @escaping () -> Date = { Date() }
    ) {
        self.context = context
        self.ai = ai
        self.settings = settings
        self.lexicon = lexicon
        self.needsGrading = needsGrading
        self.now = now
    }

    /// Payload: `{"bookId":..?, "beforeMs":..?, "maxBatches":..?}`; all optional.
    func handle(_ task: LearningTaskRecord) async throws {
        let current = settings()
        guard current.sentencesConsent else { throw LearningTaskFailure(category: "noConsent", retry: false) }
        let payload = TaskPayload.object(task.payloadJson)
        let bookID = (payload["bookId"] as? String).flatMap(UUID.init(uuidString:))
        let before = (payload["beforeMs"] as? Double).map { Date(timeIntervalSince1970: $0 / 1000) } ?? .distantFuture
        let maxBatches = min(max((payload["maxBatches"] as? Int) ?? Self.defaultMaxBatches, 1), 20)
        var batches = 0
        var grammarWaiting = false
        while batches < maxBatches {
            try Task.checkCancellation()
            let rows = unorganized(bookID: bookID, before: before, limit: OrganizePrompt.sentencesPerRequest)
            if rows.isEmpty { break }
            let askable = rows.filter {
                LearningText.length($0.sourceText) <= OrganizePrompt.maxSentenceChars && $0.sourceText.contains { $0.isLetter }
            }
            let skipped = Set(rows.map(\.sentenceKey)).subtracting(askable.map(\.sentenceKey))
            if !skipped.isEmpty { markOrganized(rows.filter { skipped.contains($0.sentenceKey) }) }
            if askable.isEmpty { continue }
            let texts = askable.map(\.sourceText)
            let response = await ai.run(
                feature: .organize, system: OrganizePrompt.system, user: OrganizePrompt.user(texts),
                validator: OrganizeValidator(sentences: texts), auto: task.auto, maxOutputTokens: OrganizePrompt.maxOutputTokens
            )
            if let failure = learningFailure(of: response) {
                // The cap reached part way: what was done stays done, the rest waits for the next run.
                if failure.category == "dailyLimit", batches > 0 { break }
                throw failure
            }
            let stamp = now()
            for item in response.result?.items ?? [] where askable.indices.contains(item.sentence) {
                if await store(item, sentence: askable[item.sentence], proactivity: current.proactivity, at: stamp), item.kind == "grammar" {
                    grammarWaiting = true
                }
            }
            markOrganized(askable)
            batches += 1
        }
        if grammarWaiting { needsGrading(task.auto) }
    }

    private func unorganized(bookID: UUID?, before: Date, limit: Int) -> [ReadSentenceRecord] {
        var descriptor: FetchDescriptor<ReadSentenceRecord>
        if let bookID {
            descriptor = FetchDescriptor(predicate: #Predicate { $0.organizedAt == nil && $0.bookID == bookID && $0.firstReadAt < before })
        } else {
            descriptor = FetchDescriptor(predicate: #Predicate { $0.organizedAt == nil && $0.firstReadAt < before })
        }
        descriptor.sortBy = [SortDescriptor(\.firstReadAt)]
        descriptor.fetchLimit = limit
        return (try? context.fetch(descriptor)) ?? []
    }

    private func markOrganized(_ rows: [ReadSentenceRecord]) {
        let stamp = now()
        for row in rows { row.organizedAt = stamp }
        try? context.save()
    }

    /// Saves one item and its source; true when it is a grammar point still without a level.
    private func store(_ item: OrganizeItem, sentence: ReadSentenceRecord, proactivity: LearningProactivity, at stamp: Date) async -> Bool {
        let language = sentence.sourceLanguage
        let key = LearningItemRules.itemKey(kind: item.kind, language: language, canonical: item.canonical)
        let keyDescriptor = FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.itemKey == key })
        let existing = (try? context.fetch(keyDescriptor))?.first
        if existing?.status == "dismissed" { return false }
        var needsLevel = false
        let row: LearningItemRecord
        if let existing {
            row = existing
        } else {
            let canonical = LearningItemRules.normalizedCanonical(item.canonical, language: language)
            let info = item.kind == "word"
                ? await lexicon.wordInfo(language: language, canonical: canonical)
                : WordDictionaryInfo(confirmed: false, level: nil)
            let grammarKey = LearningItemRules.grammarKey(language: language, canonical: canonical)
            let cached = item.kind == "grammar" ? grammarLevel(grammarKey) : nil
            row = LearningItemRecord(itemKey: key, kind: item.kind, language: language, canonical: canonical, at: stamp)
            row.surface = item.fragment
            row.reading = item.reading
            row.meaning = item.meaning
            row.level = info.level ?? cached?.level
            row.levelSource = info.level != nil ? "list" : cached?.source
            row.dictConfirmed = info.confirmed
            row.isHomograph = item.homograph
            row.status = LearningProactivityRules.newItemStatus(proactivity)
            needsLevel = item.kind == "grammar" && cached == nil && language == LanguageCode.japanese.rawValue
            context.insert(row)
        }
        let pair = key + "|" + sentence.sentenceKey
        let pairDescriptor = FetchDescriptor<LearningItemSourceRecord>(predicate: #Predicate { $0.pairKey == pair })
        if ((try? context.fetchCount(pairDescriptor)) ?? 0) == 0 {
            context.insert(LearningItemSourceRecord(
                itemKey: key, sentenceKey: sentence.sentenceKey, fragment: item.fragment, senseNote: item.meaning, at: stamp
            ))
            row.sourceCount += 1
            row.updatedAt = stamp
        }
        try? context.save()
        return needsLevel
    }

    private func grammarLevel(_ key: String) -> GrammarLevelCacheRecord? {
        let descriptor = FetchDescriptor<GrammarLevelCacheRecord>(predicate: #Predicate { $0.grammarKey == key })
        return (try? context.fetch(descriptor))?.first
    }
}

// MARK: - 分级

/// 分级: grammar points without a level get an AI estimate, each point once; a point the reader set (`user`) is never touched.
@MainActor
final class GradingTaskHandler {
    private let context: ModelContext
    private let ai: any LearningAIPort
    private let now: () -> Date

    init(context: ModelContext, ai: any LearningAIPort, now: @escaping () -> Date = { Date() }) {
        self.context = context
        self.ai = ai
        self.now = now
    }

    func handle(_ task: LearningTaskRecord) async throws {
        // Points whose level is already cached take it from there, without a request.
        let japanese = LanguageCode.japanese.rawValue
        let descriptor = FetchDescriptor<LearningItemRecord>(
            predicate: #Predicate { $0.kind == "grammar" && $0.language == japanese && $0.level == nil },
            sortBy: [SortDescriptor(\.createdAt)]
        )
        let pending = ((try? context.fetch(descriptor)) ?? []).filter { $0.status != "dismissed" }
        var toAsk: [String: [LearningItemRecord]] = [:]
        var order: [String] = []
        for item in pending {
            let key = LearningItemRules.grammarKey(language: item.language, canonical: item.canonical)
            let cacheDescriptor = FetchDescriptor<GrammarLevelCacheRecord>(predicate: #Predicate { $0.grammarKey == key })
            if let cached = (try? context.fetch(cacheDescriptor))?.first {
                item.level = cached.level
                item.levelSource = cached.source
                item.updatedAt = now()
            } else {
                if toAsk[key] == nil { order.append(key) }
                toAsk[key, default: []].append(item)
            }
        }
        try? context.save()
        let keys = Array(order.prefix(GradingPrompt.maxPerRequest))
        if keys.isEmpty { return }
        let labels = keys.map { toAsk[$0]?.first?.canonical ?? "" }
        let response = await ai.run(
            feature: .grading, system: GradingPrompt.system, user: GradingPrompt.user(labels),
            validator: GradingValidator(count: keys.count), auto: task.auto, maxOutputTokens: GradingPrompt.maxOutputTokens
        )
        if let failure = learningFailure(of: response) { throw failure }
        let stamp = now()
        for graded in response.result?.items ?? [] where keys.indices.contains(graded.index) {
            let key = keys[graded.index]
            let cacheDescriptor = FetchDescriptor<GrammarLevelCacheRecord>(predicate: #Predicate { $0.grammarKey == key })
            if let existing = (try? context.fetch(cacheDescriptor))?.first {
                // A level the reader set is not overwritten (the cache row says so).
                if existing.source != "user" { existing.level = graded.level; existing.source = "ai"; existing.estimatedAt = stamp }
            } else {
                context.insert(GrammarLevelCacheRecord(grammarKey: key, level: graded.level, source: "ai", model: nil, at: stamp))
            }
            for item in toAsk[key] ?? [] {
                item.level = graded.level
                item.levelSource = "ai"
                item.updatedAt = stamp
            }
        }
        try? context.save()
    }
}

// MARK: - 备题

/// 备题: picks accepted words and grammar points, one question each, and asks the model for the parts a local rule cannot
/// make (distractors, the cut of a sentence, the two meanings). The answer, the blank and the quoted sentence are local.
@MainActor
final class QuizPrepareTaskHandler {
    static let defaultCount = 10
    static let minQuestions = 3

    private let context: ModelContext
    private let ai: any LearningAIPort
    private let now: () -> Date
    private let random: QuizRandom

    init(context: ModelContext, ai: any LearningAIPort, now: @escaping () -> Date = { Date() }, random: QuizRandom = QuizRandom()) {
        self.context = context
        self.ai = ai
        self.now = now
        self.random = random
    }

    /// Payload: `{"count":10, "prepared":true}`.
    func handle(_ task: LearningTaskRecord) async throws {
        let payload = TaskPayload.object(task.payloadJson)
        let count = min(max((payload["count"] as? Int) ?? Self.defaultCount, Self.minQuestions), 30)
        let prepared = (payload["prepared"] as? Bool) ?? true
        // 2.10.0 (R3 batch 3): a manual set can carry a scope (`QuizScope`, the same keys as Android); none is today's recommendation.
        let scope = QuizScope(payload: payload)
        let materials = QuizPlanner.plan(seeds(limit: count * 2, scope: scope), count: count)
        if materials.count < Self.minQuestions { throw LearningTaskFailure(category: "notEnoughMaterial", retry: false) }
        let response = await ai.run(
            feature: .quiz, system: QuizPrompt.system, user: QuizPrompt.user(materials),
            validator: QuizValidator(materials: materials, random: random), auto: task.auto, maxOutputTokens: QuizPrompt.maxOutputTokens
        )
        if let failure = learningFailure(of: response) { throw failure }
        let removed = removedHashes()
        var seen = Set<String>()
        var drafts: [QuizDraft] = []
        for draft in response.result?.items ?? [] {
            let hash = draft.questionHash
            if removed.contains(hash) || !seen.insert(hash).inserted { continue }
            drafts.append(draft)
        }
        if drafts.isEmpty { throw LearningTaskFailure(category: "noQuestions") }
        let stamp = now()
        let set = QuizSetRecord(at: stamp)
        set.scopeJson = Self.scopeJson(count: count, scope: scope)
        set.status = "ready"
        set.questionCount = drafts.count
        set.prepared = prepared
        context.insert(set)
        for (position, draft) in drafts.enumerated() {
            let question = QuizQuestionRecord(setId: set.id, at: stamp)
            question.position = position
            question.type = draft.material.type
            question.itemKey = draft.material.itemKey
            question.sentenceKey = draft.material.sentenceKey
            question.payloadJson = draft.payloadJson
            question.questionHash = draft.questionHash
            question.status = "pending"
            context.insert(question)
        }
        try? context.save()
    }

    /// What the set records of its range: the scope itself, or `{"count":N,"source":"auto"}` for the recommendation.
    static func scopeJson(count: Int, scope: QuizScope?) -> String {
        guard let scope, !scope.isRecommendation else {
            return JerreaderJSONValue.object(["count": .int(count), "source": .string("auto")]).serialized()
        }
        return scope.json.serialized()
    }

    private func removedHashes() -> Set<String> {
        let descriptor = FetchDescriptor<QuizQuestionRecord>(predicate: #Predicate { $0.status == "removed" })
        return Set(((try? context.fetch(descriptor)) ?? []).map(\.questionHash))
    }

    private func seeds(limit: Int, scope: QuizScope? = nil) -> [QuizSeed] {
        let descriptor = FetchDescriptor<LearningItemRecord>(
            predicate: #Predicate { $0.status == "accepted" }, sortBy: [SortDescriptor(\.updatedAt)]
        )
        let stamp = now()
        var out: [QuizSeed] = []
        for item in (try? context.fetch(descriptor)) ?? [] {
            if out.count >= limit { break }
            let itemKey = item.itemKey
            let sourceDescriptor = FetchDescriptor<LearningItemSourceRecord>(
                predicate: #Predicate { $0.itemKey == itemKey }, sortBy: [SortDescriptor(\.createdAt)]
            )
            let sources = (try? context.fetch(sourceDescriptor)) ?? []
            guard let first = sources.first else { continue }
            let keys = sources.map(\.sentenceKey)
            let sentenceDescriptor = FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { keys.contains($0.sentenceKey) })
            let rows = (try? context.fetch(sentenceDescriptor)) ?? []
            let byKey = Dictionary(rows.map { ($0.sentenceKey, $0.sourceText) }, uniquingKeysWith: { current, _ in current })
            let sentences = sources.compactMap { source in byKey[source.sentenceKey].map { (key: source.sentenceKey, text: $0) } }
            if sentences.isEmpty { continue }
            if let scope, !scope.isRecommendation, !scope.admits(facts(of: item, sentences: rows), now: stamp) { continue }
            out.append(QuizSeed(
                itemKey: item.itemKey, kind: item.kind, language: item.language, fragment: first.fragment,
                reading: item.reading, meaning: item.meaning, sentences: sentences
            ))
        }
        return out
    }

    /// What the scope filter looks at: the kind and level, the books and the last time it was read, whether it is a
    /// favourite word, and where it stands in the review (never answered = new).
    private func facts(of item: LearningItemRecord, sentences: [ReadSentenceRecord]) -> QuizScope.Facts {
        let word = item.lookupKey.flatMap { WordLookupStore.find(key: $0, in: context) }
        let stateKind = item.kind == "word" ? FSRSRows.word : "grammar"
        let stateKey = item.kind == "word" ? (item.lookupKey ?? "") : item.itemKey
        let row = stateKey.isEmpty ? nil : FSRSRows.row(kind: stateKind, key: stateKey, in: context)
        return QuizScope.Facts(
            kind: item.kind, level: item.level, bookIds: Set(sentences.compactMap { $0.bookID?.uuidString }),
            lastSeen: sentences.map(\.lastReadAt).max() ?? item.updatedAt, isFavorite: word?.isFavorite ?? false,
            state: row.map { $0.reps == 0 ? "new" : $0.state } ?? "new", dueAt: row?.dueAt
        )
    }
}

// MARK: - The queue's one handler

/// Hands each job of the queue to its task handler by kind.
@MainActor
final class LearningTaskDispatcher {
    let organize: OrganizeTaskHandler
    let grading: GradingTaskHandler
    let quiz: QuizPrepareTaskHandler

    init(organize: OrganizeTaskHandler, grading: GradingTaskHandler, quiz: QuizPrepareTaskHandler) {
        self.organize = organize
        self.grading = grading
        self.quiz = quiz
    }

    func handle(_ task: LearningTaskRecord) async throws {
        switch LearningTaskKind(rawValue: task.kind) {
        case .organize?: try await organize.handle(task)
        case .grade?: try await grading.handle(task)
        case .quizPrepare?: try await quiz.handle(task)
        case nil: throw LearningTaskFailure(category: "unknownKind", retry: false)
        }
    }
}
