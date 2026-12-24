import CryptoKit
import Foundation
import SwiftData

// 2.10.0 (R3 batch 2): the three background tasks of the learning features on
// the queue of batch 1: 整理 (organize), 备题 (quiz_prepare) and 分级 (grade).
// They are the Swift side of Android's learning/LearningTaskHandlers.kt: the
// same prompts and validators (`LearningTaskLogic.swift`), the same table
// writes, and the same single-attempt rule for every learning request.

typealias LearningTaskFailure = LearningTaskQueue.Failure

/// The failure a response with no usable answer ends in, or nil when it parsed.
@MainActor
func learningFailure<Item>(of response: LearningAIResponse<Item>) -> LearningTaskFailure? {
    switch response.stopped {
    case .noConsent?: return LearningTaskFailure(category: "noConsent", retry: false)
    case .dailyLimit?: return LearningTaskFailure(category: "dailyLimit", retry: false)
    case .notConfigured?: return LearningTaskFailure(category: "notConfigured", retry: false)
    case nil: break
    }
    if let result = response.result, result.outcome == .parsed { return nil }
    if response.quotaExhausted { return LearningTaskFailure(category: "quota", retry: false) }
    let reason = response.result?.degradedReason?.rawValue ?? "requestFailed"
    return LearningTaskFailure(category: "degraded:" + reason)
}

enum TaskPayload {
    static func object(_ json: String) -> [String: Any] {
        (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] ?? [:]
    }
}

// Persist before handoff. A crash, a bad reply or a lost connection must never
// allow the next automatic task to replay a batch with an unknown result.
@MainActor
enum LearningAttempt {
    static var revision: Int { UserDefaults.standard.integer(forKey: LearningSettings.revisionKey) }

    static func check(_ task: LearningTaskRecord) throws {
        try Task.checkCancellation()
        if task.state == "cancelled" { throw CancellationError() }
        if task.auto, let expected = TaskPayload.object(task.payloadJson)["permissionRevision"] as? Int,
           expected != revision { throw LearningTaskFailure(category: "noConsent", retry: false) }
    }

    static func reserve(_ feature: String, _ input: String, in context: ModelContext) throws -> LearningLink {
        let digest = SHA256.hash(data: Data(input.utf8)).map { String(format: "%02x", $0) }.joined()
        let key = "attempt:" + feature + ":" + digest
        guard try LearningUpgrade.link(key, in: context) == nil else {
            throw LearningTaskFailure(category: "alreadyAttempted", retry: false)
        }
        let claim = LearningLink(key, "pending")
        context.insert(claim)
        do { try context.save() } catch { context.rollback(); throw error }
        return claim
    }

    static func begin(_ task: LearningTaskRecord, _ input: String, in context: ModelContext) throws -> LearningLink? {
        try check(task)
        guard task.auto, context.container.schema.entities.contains(where: { $0.name == "LearningLink" }) else { return nil }
        return try reserve(task.kind, input, in: context)
    }

    static func validate<T>(_ response: LearningAIResponse<T>, _ task: LearningTaskRecord,
                            _ claim: LearningLink?, in context: ModelContext) throws {
        try check(task)
        if response.stopped != nil, let claim {
            context.delete(claim)
            try context.save()
        }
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
        guard !task.auto || (current.sentencesConsent && current.proactivity != .quiet && current.savesHistory) else { throw LearningTaskFailure(category: "noConsent", retry: false) }
        let payload = TaskPayload.object(task.payloadJson)
        let bookID = (payload["bookId"] as? String).flatMap(UUID.init(uuidString:))
        let before = (payload["beforeMs"] as? Double).map { Date(timeIntervalSince1970: $0 / 1000) } ?? .distantFuture
        let maxBatches = min(max((payload["maxBatches"] as? Int) ?? Self.defaultMaxBatches, 1), 20)
        let selected = payload["confirmed"] as? [String]
        if let selected, selected.isEmpty || Set(selected).count != selected.count {
            throw LearningTaskFailure(category: "materialsChanged", retry: false)
        }
        var batches = 0
        var grammarWaiting = false
        while batches < maxBatches {
            try Task.checkCancellation()
            if task.auto {
                let latest = settings()
                guard latest.sentencesConsent && latest.savesHistory && latest.proactivity != .quiet && !latest.queuePaused else {
                    throw LearningTaskFailure(category: "noConsent", retry: false)
                }
            }
            let rows: [ReadSentenceRecord]
            if let selected {
                let per = OrganizePrompt.sentencesPerRequest
                let keys = Array(selected.dropFirst(batches * per).prefix(per))
                if keys.isEmpty { break }
                if let bookID, try context.fetchCount(FetchDescriptor<BookRecord>(predicate: #Predicate { $0.id == bookID })) == 0 {
                    throw LearningTaskFailure(category: "materialsChanged", retry: false)
                }
                let matches = try context.fetch(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { keys.contains($0.sentenceKey) }))
                rows = try keys.map { key in
                    guard let line = matches.first(where: { $0.sentenceKey == key }), line.organizedAt == nil,
                          line.origin != "page", line.providerIdentifier != "demo", line.firstReadAt < before,
                          bookID == nil || line.bookID == bookID else {
                        throw LearningTaskFailure(category: "materialsChanged", retry: false)
                    }
                    return line
                }
            } else {
                rows = unorganized(bookID: bookID, before: before, limit: OrganizePrompt.sentencesPerRequest)
            }
            if rows.isEmpty { break }
            let askable = rows.filter {
                LearningText.length($0.sourceText) <= OrganizePrompt.maxSentenceChars && $0.sourceText.contains { $0.isLetter }
            }
            let skipped = Set(rows.map(\.sentenceKey)).subtracting(askable.map(\.sentenceKey))
            if selected != nil && !skipped.isEmpty { throw LearningTaskFailure(category: "materialsChanged", retry: false) }
            if !skipped.isEmpty { try markOrganized(rows.filter { skipped.contains($0.sentenceKey) }) }
            if askable.isEmpty { continue }
            let texts = askable.map(\.sourceText)
            let claim = try LearningAttempt.begin(task, OrganizePrompt.user(texts), in: context)
            let response = await ai.run(
                feature: .organize, system: OrganizePrompt.system, user: OrganizePrompt.user(texts),
                validator: OrganizeValidator(sentences: texts), auto: task.auto, maxOutputTokens: OrganizePrompt.maxOutputTokens
            )
            try LearningAttempt.validate(response, task, claim, in: context)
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
            if let claim { context.delete(claim) }
            try markOrganized(askable)
            batches += 1
        }
        if grammarWaiting && task.auto { needsGrading(true) }
    }

    private func unorganized(bookID: UUID?, before: Date, limit: Int) -> [ReadSentenceRecord] {
        var descriptor: FetchDescriptor<ReadSentenceRecord>
        if let bookID {
            descriptor = FetchDescriptor(predicate: #Predicate { $0.organizedAt == nil && $0.origin != "page" && $0.providerIdentifier != "demo" && $0.bookID == bookID && $0.firstReadAt < before })
        } else {
            descriptor = FetchDescriptor(predicate: #Predicate { $0.organizedAt == nil && $0.origin != "page" && $0.providerIdentifier != "demo" && $0.firstReadAt < before })
        }
        descriptor.sortBy = [SortDescriptor(\.firstReadAt)]
        descriptor.fetchLimit = limit
        return (try? context.fetch(descriptor)) ?? []
    }

    private func markOrganized(_ rows: [ReadSentenceRecord]) throws {
        let stamp = now()
        for row in rows { row.organizedAt = stamp }
        try context.save()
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
        let pending = ((try? context.fetch(descriptor)) ?? []).filter { $0.status != "dismissed" && !$0.itemKey.hasPrefix("demo|") }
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
        let claim = try LearningAttempt.begin(task, GradingPrompt.user(labels), in: context)
        let response = await ai.run(
            feature: .grading, system: GradingPrompt.system, user: GradingPrompt.user(labels),
            validator: GradingValidator(count: keys.count), auto: task.auto, maxOutputTokens: GradingPrompt.maxOutputTokens
        )
        try LearningAttempt.validate(response, task, claim, in: context)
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
            for item in toAsk[key] ?? [] where item.levelSource != "user" && item.level == nil {
                item.level = graded.level
                item.levelSource = "ai"
                item.updatedAt = stamp
            }
        }
        if let claim { context.delete(claim) }
        try context.save()
    }
}

// MARK: - 备题

/// 备题: picks accepted words and grammar points, one question each, and asks the model for the parts a local rule cannot
/// make (distractors, the cut of a sentence, the two meanings). The answer, the blank and the quoted sentence are local.
@MainActor
final class QuizPrepareTaskHandler {
    static let defaultCount = 10
    static let minQuestions = 1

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
        let seeds = try QuizSources.seeds(scope ?? QuizScope(), in: context, now: now(), automatic: task.auto)
        let materials = QuizAuthor.plan(seeds, count: count, requested: scope?.questionType)
        if let expected = payload["digest"] as? String, expected != QuizSources.digest(materials) {
            throw LearningTaskFailure(category: "materialsChanged", retry: false)
        }
        if materials.count < Self.minQuestions { throw LearningTaskFailure(category: "notEnoughMaterial", retry: false) }
        let legacy = scope?.questionType.map { QuizAuthor.legacy.contains($0) } ?? false
        let batches = stride(from: 0, to: materials.count, by: 20).map { offset in
            materials[offset..<min(offset + 20, materials.count)].enumerated().map { index, material in
                var row = material
                row.index = index
                return row
            }
        }
        let inputs = batches.map { legacy ? QuizPrompt.user($0) : QuizAuthor.user($0) }
        let claim = try LearningAttempt.begin(task, inputs.joined(separator: "\n"), in: context)
        var candidates: [QuizDraft] = []
        for (batch, input) in zip(batches, inputs) {
            try LearningAttempt.check(task)
            let response: LearningAIResponse<QuizDraft>
            if legacy {
                response = await ai.run(feature: .quiz, system: QuizPrompt.system, user: input,
                    validator: QuizValidator(materials: batch, random: random), auto: task.auto, maxOutputTokens: QuizPrompt.maxOutputTokens)
            } else {
                response = await ai.run(feature: .quiz, system: QuizAuthor.system(batch), user: input,
                    validator: AuthoredQuizValidator(rows: batch, random: random), auto: task.auto, maxOutputTokens: 4096)
            }
            try LearningAttempt.validate(response, task, claim, in: context)
            if let failure = learningFailure(of: response) {
                if candidates.isEmpty { throw failure }
                break
            }
            candidates += response.result?.items ?? []
        }
        if !legacy && !candidates.isEmpty {
            try LearningAttempt.check(task)
            let audit = QuizAudit(drafts: candidates)
            let response = await ai.run(feature: .quiz, system: QuizAuthorPrompt.audit, user: audit.user,
                validator: audit, auto: task.auto, maxOutputTokens: 1600)
            try LearningAttempt.check(task)
            if let result = response.result, result.outcome == .parsed, let accepted = result.items { candidates = accepted }
        }
        let removed = removedHashes()
        var seen = Set<String>()
        var drafts: [QuizDraft] = []
        for draft in candidates {
            let hash = draft.questionHash
            if removed.contains(hash) || !seen.insert(hash).inserted { continue }
            drafts.append(draft)
            if drafts.count == count { break }
        }
        if drafts.isEmpty { throw LearningTaskFailure(category: "noQuestions", retry: false) }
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
        if let claim { context.delete(claim) }
        let key = "quiz:" + task.id.uuidString
        if let link = try context.fetch(FetchDescriptor<LearningLink>(predicate: #Predicate { $0.key == key })).first {
            link.value = set.id.uuidString
        } else { context.insert(LearningLink(key, set.id.uuidString)) }
        try context.save()
    }

    /// What the set records of its range: the scope itself, or `{"count":N,"source":"auto"}` for the recommendation.
    static func scopeJson(count: Int, scope: QuizScope?) -> String {
        guard let scope, !scope.isRecommendation else {
            return JerreaderJSONValue.object(["count": .int(count), "source": .string("auto")]).serialized()
        }
        guard case .object(var object) = scope.json else { return scope.json.serialized() }
        object["count"] = .int(count)
        return JerreaderJSONValue.object(object).serialized()
    }

    private func removedHashes() -> Set<String> {
        let descriptor = FetchDescriptor<QuizQuestionRecord>(predicate: #Predicate { $0.status == "removed" })
        return Set(((try? context.fetch(descriptor)) ?? []).map(\.questionHash))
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
        if task.auto {
            let revision = TaskPayload.object(task.payloadJson)["permissionRevision"] as? Int
            guard revision == UserDefaults.standard.integer(forKey: LearningSettings.revisionKey) else {
                throw LearningTaskFailure(category: "noConsent", retry: false)
            }
        }
        switch LearningTaskKind(rawValue: task.kind) {
        case .organize?: try await organize.handle(task)
        case .grade?: try await grading.handle(task)
        case .quizPrepare?: try await quiz.handle(task)
        case nil: throw LearningTaskFailure(category: "unknownKind", retry: false)
        }
    }
}


/// Reads the two explicit sources. A book filter applies to each individual example.
@MainActor
enum QuizSources {
    static func blocked(in context: ModelContext) throws -> Set<String> {
        guard context.container.schema.entities.contains(where: { $0.name == "LearningLink" }) else { return [] }
        let rows = try context.fetch(FetchDescriptor<LearningLink>(predicate: #Predicate { $0.key.starts(with: "quizBlocked:") }))
        return Set(rows.map(\.key))
    }

    static func digest(_ materials: [QuizMaterial]) -> String {
        let bytes = Data(String(reflecting: materials).utf8)
        return Data(SHA256.hash(data: bytes)).base64EncodedString()
    }

    static func seeds(_ scope: QuizScope, in context: ModelContext, now: Date = Date(), automatic: Bool = false) throws -> [QuizSeed] {
        let blocked = try blocked(in: context)
        let book = scope.bookId
        if scope.source == .book && book == nil { return [] }
        if let book {
            guard let uuid = UUID(uuidString: book),
                  try context.fetchCount(FetchDescriptor<BookRecord>(predicate: #Predicate { $0.id == uuid })) > 0 else { return [] }
        }
        let calendar = Calendar.current
        let start = calendar.date(byAdding: .day, value: -6, to: calendar.startOfDay(for: now)) ?? now
        let history = try context.fetch(FetchDescriptor<ReadSentenceRecord>()).filter { $0.providerIdentifier != "demo" }
        let places = Dictionary(grouping: history, by: \.sourceText)
        let states = Dictionary(uniqueKeysWithValues: try context.fetch(FetchDescriptor<FSRSStateRecord>()).map { ($0.stateKey, $0) })
        let items = try context.fetch(FetchDescriptor<LearningItemRecord>())
        let tags = items.filter { $0.kind == "word" }
        var out: [QuizSeed] = []
        var seen: [String: Int] = [:]
        func add(_ id: String, _ kind: String, _ language: String, _ raw: String, _ focus: String, _ translated: String,
                 _ origin: UUID?, _ at: Date, _ sentenceKey: String, reading: String? = nil, level: String? = nil) {
            let text = QuizTextGate.line(raw), fragment = QuizTextGate.line(focus), meaning = QuizTextGate.line(translated)
            guard LearningSessionRules.admits(book, origin?.uuidString, false), QuizTextGate.admits(text, meaning, language, hasFocus: kind != "sentence"),
                  !blocked.contains(QuizTextGate.blockedKey(text)), !fragment.isEmpty, text.contains(fragment),
                  scope.language == nil || scope.language == language else { return }
            if (scope.recent || scope.source == .recent7) && !(start...now).contains(at) { return }
            let state = states[id]
            let facts = QuizScope.Facts(kind: kind, level: level, bookIds: Set([origin?.uuidString].compactMap { $0 }),
                lastSeen: at, isFavorite: scope.source == .favorites, state: (state?.reps ?? 0) > 0 ? state?.state ?? "new" : "new",
                dueAt: state?.dueAt)
            guard scope.admits(facts, now: now) else { return }
            if let i = seen[id] {
                if out[i].fragment == fragment && !out[i].sentences.contains(where: { $0.text == text }) {
                    out[i].sentences.append((key: sentenceKey, text: text))
                }
                return
            }
            seen[id] = out.count
            out.append(QuizSeed(itemKey: id, kind: kind, language: language, fragment: fragment, reading: reading,
                                meaning: meaning, sentences: [(key: sentenceKey, text: text)]))
        }
        let favorites = try context.fetch(FetchDescriptor<TranslationFavoriteRecord>(
            sortBy: [SortDescriptor(\.updatedAt, order: .reverse)])).filter { $0.providerIdentifier != "demo" }
        if scope.source == .favorites {
            let grammar = Dictionary(uniqueKeysWithValues: items.filter {
                $0.kind == "grammar" && $0.status == "accepted" && !$0.itemKey.hasPrefix("demo|")
            }.map { ($0.itemKey, $0) })
            let examples = Dictionary(grouping: try context.fetch(FetchDescriptor<LearningItemSourceRecord>())
                .filter { grammar[$0.itemKey] != nil }, by: \.sentenceKey)
            for item in favorites {
                let row = places[item.sourceText]?.first {
                    $0.bookID == item.bookID && $0.sourceLanguage == item.sourceLanguageRawValue && $0.pageIndex == item.pageIndex
                }
                let id = "sentence|" + item.favoriteKey
                if let row, scope.questionType == nil || scope.questionType == "grammar_choice" {
                    for source in examples[row.sentenceKey] ?? [] {
                        guard let point = grammar[source.itemKey], point.language == item.sourceLanguageRawValue,
                              !point.meaning.isEmpty else { continue }
                        add(id, "grammar", point.language, item.sourceText, source.fragment, item.translatedText,
                            item.bookID, item.updatedAt, row.sentenceKey, level: point.level)
                        if seen[id] != nil { break }
                    }
                }
                if seen[id] != nil { continue }
                add("sentence|" + item.favoriteKey, "sentence", item.sourceLanguageRawValue, item.sourceText, item.sourceText,
                    item.translatedText, item.bookID, item.updatedAt, row?.sentenceKey ?? "favorite:" + item.favoriteKey)
            }
            let encounters = Dictionary(grouping: try context.fetch(FetchDescriptor<WordEncounterRecord>()), by: \.lookupKey)
            let words = try context.fetch(FetchDescriptor<WordLookupRecord>(predicate: #Predicate { $0.isFavorite },
                sortBy: [SortDescriptor(\.lastLookedUpAt, order: .reverse)]))
            for word in words where word.aiProviderIdentifier != "demo" {
                let term = word.surfaceForm
                let meaning = word.definitions.first ?? ""
                let level = tags.first { $0.lookupKey == word.lookupKey }?.level
                let locations = encounters[word.lookupKey] ?? []
                for place in locations {
                    let surface = place.surface ?? term
                    let sentence = place.sentence.flatMap { $0.contains(surface) ? $0 : nil } ?? surface
                    add("word|" + word.lookupKey, "word", word.languageRawValue, sentence, surface, place.translation.flatMap { LearningText.isBlank($0) ? nil : $0 } ?? meaning,
                        place.bookID, place.lastSeenAt, "encounter:" + place.id.uuidString,
                        reading: surface == (word.lemma ?? term) ? word.reading : nil, level: level)
                }
                if locations.isEmpty {
                    let text = word.sentenceContext.flatMap { $0.contains(term) ? $0 : nil } ?? term
                    add("word|" + word.lookupKey, "word", word.languageRawValue, text, term, meaning, word.sourceBookID,
                        word.lastLookedUpAt, "lookup:" + word.lookupKey, reading: term == (word.lemma ?? term) ? word.reading : nil, level: level)
                }
            }
        } else {
            let saved = Dictionary(grouping: favorites, by: \.sourceText)
            let caches = try context.fetch(FetchDescriptor<TranslationCacheRecord>(
                sortBy: [SortDescriptor(\.lastAccessedAt, order: .reverse), SortDescriptor(\.cacheKey)]))
            for cache in caches where !cache.providerVersion.contains("|explain|") &&
                !["demo", "local-dictionary"].contains(cache.providerIdentifier) && !cache.translatedText.isEmpty {
                let matches = (places[cache.sourceText] ?? []).filter {
                    $0.sourceLanguage == cache.sourceLanguageRawValue && $0.targetLanguage == cache.targetLanguageRawValue &&
                    $0.translatedText == cache.translatedText && $0.providerIdentifier == cache.providerIdentifier
                }
                let origins = matches.filter { !$0.unknownOrigin && $0.origin == "card" && $0.bookID != nil }
                if origins.isEmpty && (automatic || matches.contains { $0.origin == "page" }) { continue }
                let choices: [ReadSentenceRecord?] = origins.isEmpty ? [nil] : origins.map { Optional($0) }
                for row in choices {
                    let archived = saved[cache.sourceText]?.first {
                        $0.sourceLanguageRawValue == cache.sourceLanguageRawValue && $0.bookID == row?.bookID &&
                        (cache.sourceText.count > 8 || $0.pageIndex == row?.pageIndex)
                    }
                    let key = archived?.favoriteKey ?? ReadSentenceRules.key(bookID: row?.bookID?.uuidString,
                        pageIndex: cache.sourceText.count <= 8 ? row?.pageIndex : nil,
                        text: cache.sourceLanguageRawValue + "|" + cache.sourceText)
                    add("sentence|" + key, "sentence", cache.sourceLanguageRawValue, cache.sourceText, cache.sourceText,
                        cache.translatedText, row?.bookID, row?.lastReadAt ?? cache.lastAccessedAt, row?.sentenceKey ?? "cache:" + cache.cacheKey)
                }
            }
        }
        return out
    }
}
