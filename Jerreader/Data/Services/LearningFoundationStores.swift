import CryptoKit
import Foundation
import Network
import OSLog
import SwiftData

// 2.10.0 (R3 batch 1): the writers and readers of the new tables. The rules
// are in `LearningFoundationRules.swift`; the table spec is notes R3-schema.md.

// MARK: - Read sentences

struct ReadSentenceInput: Sendable {
    var bookID: UUID?
    var bookTitle: String?
    var sourceKind: LearningSourceKind = .book
    /// "card", "page" or "backfill".
    var origin = "card"
    var sourceText: String
    var translatedText: String
    var sourceLanguage: String
    var targetLanguage: String
    var providerIdentifier: String
    var locatorJSON: String?
    var pageIndex: Int?
    var regionJSON: String?
    var date = Date()
    var storedKey: String?
}

@MainActor
enum ReadSentenceStore {
    private static let log = Logger(subsystem: Bundle.main.bundleIdentifier ?? "Jerreader", category: "ReadSentence")

    /// Keeps one sentence the reader showed a translation of. The same
    /// sentence on the same page of the same book again only counts. A
    /// translation with nothing to keep (empty either side) writes nothing.
    @discardableResult
    static func record(_ input: ReadSentenceInput, in context: ModelContext) -> ReadSentenceRecord? {
        guard LearningSettings(defaults: .standard).savesHistory else { return nil }
        let source = TranslationCacheStore.normalizedText(input.sourceText)
        let translated = input.translatedText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !source.isEmpty, !translated.isEmpty else { return nil }
        let key = input.practiceKey
        let descriptor = FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { $0.sentenceKey == key })
        do {
            if let existing = try context.fetch(descriptor).first {
                existing.seenCount += 1
                existing.lastReadAt = max(existing.lastReadAt, input.date)
                existing.translatedText = translated
                existing.providerIdentifier = input.providerIdentifier
                if let locator = input.locatorJSON { existing.locatorJSON = locator }
                if let region = input.regionJSON { existing.regionJSON = region }
                try context.save()
                PreparedSentenceOrders.prepare(input, in: context)
                return existing
            }
            let record = ReadSentenceRecord(
                sentenceKey: key, bookID: input.bookID, bookTitle: input.bookTitle,
                sourceKind: input.sourceKind.rawValue, origin: input.origin,
                sourceText: source, translatedText: translated,
                sourceLanguage: input.sourceLanguage, targetLanguage: input.targetLanguage,
                providerIdentifier: input.providerIdentifier, locatorJSON: input.locatorJSON,
                pageIndex: input.pageIndex, regionJSON: input.regionJSON, at: input.date
            )
            context.insert(record)
            try context.save()
            PreparedSentenceOrders.prepare(input, in: context)
            return record
        } catch {
            context.rollback()
            log.notice("A read sentence could not be saved.")
            return nil
        }
    }

    /// 清空 (every sentence) or 按书清.
    static func clear(bookID: UUID? = nil, in context: ModelContext) throws {
        var query = FetchDescriptor<ReadSentenceRecord>()
        if let bookID { query.predicate = #Predicate { $0.bookID == bookID } }
        let rows = try context.fetch(query)
        let keys = Set(rows.map(\.sentenceKey))
        if context.container.schema.entities.contains(where: { $0.name == "LearningLink" }) {
            for link in try context.fetch(FetchDescriptor<LearningLink>()) {
                if link.key.hasPrefix("legacy:") {
                    if bookID == nil || keys.contains(String(link.key.dropFirst(7))) { context.delete(link) }
                } else if link.key.hasPrefix("returning:") || link.key.hasPrefix("cache:") {
                    if bookID == nil || keys.contains(link.value) { context.delete(link) }
                }
            }
        }
        let enrolled = try context.fetch(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate {
            $0.itemKind == "direct" || $0.itemKind == "archivedDirect"
        }))
        for row in enrolled where bookID == nil || keys.contains(row.itemKey) { context.delete(row) }
        for row in rows { context.delete(row) }
        try context.save()
    }
}

// MARK: - Explanation results

/// 讲解 answers kept in the translation cache table (as Android's
/// `CachedTranslationService.explaining`): the key hashes the request's
/// semantic identity, and the provider version carries `|explain|guard-v2`, so
/// an explanation never answers a translation of the same text.
@MainActor
enum ExplanationResultStore {
    nonisolated static let versionSuffix = "|explain|guard-v2"

    nonisolated static func cacheKey(forIdentity identity: String) -> String {
        "explain-" + SHA256.hash(data: Data(identity.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func result(forIdentity identity: String, in context: ModelContext) -> ContextExplanationResult? {
        let key = cacheKey(forIdentity: identity)
        let descriptor = FetchDescriptor<TranslationCacheRecord>(predicate: #Predicate { $0.cacheKey == key })
        guard let record = try? context.fetch(descriptor).first,
              record.providerVersion.hasSuffix(versionSuffix)
        else { return nil }
        let version = String(record.providerVersion.dropLast(versionSuffix.count))
        let result = ContextExplanationResult(
            explanation: record.translatedText, providerIdentifier: record.providerIdentifier, providerVersion: version
        )
        guard let valid = ContextExplanationOutputPolicy.validated(result) else {
            context.delete(record)
            try? context.save()
            return nil
        }
        record.lastAccessedAt = Date()
        record.accessCount += 1
        try? context.save()
        return valid
    }

    static func store(
        _ result: ContextExplanationResult, identity: String, focusedText: String,
        sourceLanguage: LanguageCode?, responseLanguage: LanguageCode, in context: ModelContext
    ) {
        guard let valid = ContextExplanationOutputPolicy.validated(result) else { return }
        let key = cacheKey(forIdentity: identity)
        let descriptor = FetchDescriptor<TranslationCacheRecord>(predicate: #Predicate { $0.cacheKey == key })
        if let record = try? context.fetch(descriptor).first {
            record.translatedText = valid.explanation
            record.lastAccessedAt = Date()
            record.accessCount += 1
        } else {
            context.insert(TranslationCacheRecord(
                cacheKey: key, sourceText: focusedText, translatedText: valid.explanation,
                sourceLanguage: sourceLanguage ?? responseLanguage, targetLanguage: responseLanguage,
                providerIdentifier: valid.providerIdentifier, providerVersion: valid.providerVersion + versionSuffix
            ))
        }
        try? context.save()
    }
}

// MARK: - Learning usage today

enum LearningUsageToday {
    /// The same local-day total as the usage page across all features.
    static func tokens(in context: ModelContext, now: Date = Date(), calendar: Calendar = .current) -> Int {
        let day = AIUsageDay.key(for: now, calendar: calendar)
        let descriptor = FetchDescriptor<AIUsageDayRecord>(predicate: #Predicate { $0.day == day })
        let rows = (try? context.fetch(descriptor)) ?? []
        let legacy = rows.reduce(0) { $0 + $1.inputTokens + $1.outputTokens }
        let keys = rows.map(\.key)
        guard !keys.isEmpty else { return legacy }
        let extras = FetchDescriptor<AIUsageDaySupplement>(predicate: #Predicate { keys.contains($0.key) })
        return ((try? context.fetch(extras)) ?? []).reduce(legacy) { $0 + $1.adjustment }
    }
}

// MARK: - Learning model

extension TranslationSettingsStore {
    /// The configuration the learning tasks call: the provider entry and model
    /// chosen under 学习与 AI when set and usable, else what the AI features
    /// call (the translation one).
    func learningConfiguration(settings: LearningSettings) -> DirectAITranslationConfiguration? {
        let providerID = settings.modelProviderId
        guard !providerID.isEmpty, let entry = aiProviders.entry(providerID) else { return aiFeatureConfiguration }
        let wanted = settings.model.trimmingCharacters(in: .whitespacesAndNewlines)
        let model = entry.models.first { $0.id == wanted }
            ?? (wanted.isEmpty ? entry.activeModel : AIModelEntry(id: wanted, style: entry.activeModel.style))
        return (try? configuration(entry: entry, model: model, key: apiKey(for: entry.id))) ?? aiFeatureConfiguration
    }
}

// MARK: - Task queue

/// Whether the device is on a network the user allows for background work.
enum LearningNetwork {
    /// True on Wi-Fi or a wired link, false on cellular or a personal hotspot
    /// (an "expensive" path) and offline. One look at the current path.
    static func isOnWiFi(timeout: TimeInterval = 1.5, allowMetered: Bool = false) async -> Bool {
        await withCheckedContinuation { continuation in
            let probe = PathProbe(continuation)
            probe.monitor.pathUpdateHandler = { path in
                let ok = path.status == .satisfied && (allowMetered || (!path.isExpensive
                    && (path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet))))
                probe.finish(ok)
            }
            probe.monitor.start(queue: DispatchQueue(label: "jerreader.learning.network"))
            DispatchQueue.global().asyncAfter(deadline: .now() + timeout) { probe.finish(false) }
        }
    }

    /// Answers once, whichever of the path update and the timeout comes first.
    private final class PathProbe: @unchecked Sendable {
        let monitor = NWPathMonitor()
        private let lock = NSLock()
        private var continuation: CheckedContinuation<Bool, Never>?

        init(_ continuation: CheckedContinuation<Bool, Never>) { self.continuation = continuation }

        func finish(_ value: Bool) {
            lock.lock()
            let pending = continuation
            continuation = nil
            lock.unlock()
            guard let pending else { return }
            monitor.cancel()
            pending.resume(returning: value)
        }
    }
}

/// The background queue of learning jobs: kept in `LearningTaskRecord`, one
/// run at a time, a failed job tried once more, held by the pause switch, by
/// "Wi-Fi only" and (automatic jobs) by the day's token cap. What a job does
/// is the caller's `handler`; the second batch adds the real ones.
@MainActor
final class LearningTaskQueue {
    enum RunOutcome: Equatable {
        case nothingQueued
        case held(LearningTaskRules.Gate)
        case ran(kind: String, state: LearningTaskState)
    }

    struct Failure: Error {
        var category: String
        /// False for a failure another try cannot cure (no consent, no model, the quota is used up): the job stops as failed.
        var retry = true
    }

    private let context: ModelContext
    private let settings: () -> LearningSettings
    private let onWiFi: () async -> Bool
    private let now: () -> Date

    init(
        context: ModelContext,
        settings: @escaping () -> LearningSettings = { LearningSettings(defaults: .standard) },
        onWiFi: @escaping () async -> Bool = { await LearningNetwork.isOnWiFi() },
        now: @escaping () -> Date = { Date() }
    ) {
        self.context = context
        self.settings = settings
        self.onWiFi = onWiFi
        self.now = now
    }

    /// The provider may have received the request before an interruption.
    func recoverInterrupted() {
        let descriptor = FetchDescriptor<LearningTaskRecord>(predicate: #Predicate {
            $0.state == "running" || ($0.state == "queued" && $0.attempts > 0)
        })
        for task in (try? context.fetch(descriptor)) ?? [] {
            task.state = LearningTaskState.failed.rawValue
            task.lastError = "interrupted"
            task.finishedAt = now()
            task.updatedAt = now()
        }
        try? context.save()
    }

    /// Queues a job. The same `dedupeKey` while it is queued or running does
    /// nothing; after it ended it is queued again only when `requeueFinished`.
    @discardableResult
    func enqueue(
        kind: LearningTaskKind, dedupeKey: String, payloadJson: String = "{}", auto: Bool,
        requeueFinished: Bool = false
    ) -> LearningTaskRecord? {
        var content = payloadJson
        if auto {
            var fields = TaskPayload.object(payloadJson)
            fields["permissionRevision"] = UserDefaults.standard.integer(forKey: LearningSettings.revisionKey)
            guard let data = try? JSONSerialization.data(withJSONObject: fields, options: [.sortedKeys]) else { return nil }
            content = String(decoding: data, as: UTF8.self)
        }
        let descriptor = FetchDescriptor<LearningTaskRecord>(predicate: #Predicate { $0.dedupeKey == dedupeKey })
        if let existing = try? context.fetch(descriptor).first {
            let state = LearningTaskState(rawValue: existing.state)
            guard requeueFinished, state != .queued, state != .running else { return existing }
            existing.state = LearningTaskState.queued.rawValue
            existing.attempts = 0
            existing.lastError = nil
            existing.payloadJson = content
            existing.auto = auto
            existing.updatedAt = now()
            existing.startedAt = nil
            existing.finishedAt = nil
            try? context.save()
            return existing
        }
        let task = LearningTaskRecord(kind: kind.rawValue, dedupeKey: dedupeKey, payloadJson: content, auto: auto, at: now())
        context.insert(task)
        try? context.save()
        return task
    }

    func pendingCount() -> Int {
        let queued = LearningTaskState.queued.rawValue
        let descriptor = FetchDescriptor<LearningTaskRecord>(predicate: #Predicate { $0.state == queued })
        return (try? context.fetchCount(descriptor)) ?? 0
    }

    /// Runs the oldest queued job the gates allow. `handler` throws to fail it.
    @discardableResult
    func runNext(handler: @MainActor (LearningTaskRecord) async throws -> Void) async -> RunOutcome {
        let queued = LearningTaskState.queued.rawValue
        var descriptor = FetchDescriptor<LearningTaskRecord>(
            predicate: #Predicate { $0.state == queued }, sortBy: [SortDescriptor(\.createdAt)]
        )
        descriptor.fetchLimit = 50
        let waiting = (try? context.fetch(descriptor)) ?? []
        guard !waiting.isEmpty else { return .nothingQueued }
        let current = settings()
        let wifi = current.wifiOnly ? await onWiFi() : true
        let tokens = LearningUsageToday.tokens(in: context, now: now())
        var firstHeld: LearningTaskRules.Gate?
        for task in waiting {
            let gate = LearningTaskRules.gate(auto: task.auto, settings: current, onWiFi: wifi, tokensToday: tokens)
            guard gate == .run else {
                firstHeld = firstHeld ?? gate
                continue
            }
            return await run(task, handler: handler)
        }
        return .held(firstHeld ?? .paused)
    }

    private func run(_ task: LearningTaskRecord, handler: @MainActor (LearningTaskRecord) async throws -> Void) async -> RunOutcome {
        task.state = LearningTaskState.running.rawValue
        task.attempts += 1
        task.startedAt = now()
        task.updatedAt = now()
        do { try context.save() } catch {
            task.state = "failed"
            task.lastError = "storage"
            return .ran(kind: task.kind, state: .failed)
        }
        var succeeded = false
        var cancelled = false
        var noRetry = false
        do {
            try await handler(task)
            succeeded = true
            task.lastError = nil
        } catch is CancellationError {
            cancelled = true
        } catch let failure as Failure {
            task.lastError = failure.category
            noRetry = !failure.retry
        } catch {
            task.lastError = "other"
        }
        if task.state == "cancelled" { cancelled = true }
        let state = LearningTaskRules.stateAfter(
            succeeded: succeeded, cancelled: cancelled, attempts: noRetry ? max(task.attempts, LearningTaskRules.maxAttempts) : task.attempts
        )
        task.state = state.rawValue
        task.updatedAt = now()
        if state != .queued { task.finishedAt = now() }
        do {
            try context.save()
        } catch {
            // A completed request cannot be replayed to repair a local save failure.
            task.state = LearningTaskState.failed.rawValue
            task.lastError = "storage"
            return .ran(kind: task.kind, state: .failed)
        }
        if state == .succeeded { LearningChange.post() }
        return .ran(kind: task.kind, state: state)
    }
}

extension ReadSentenceInput {
    var practiceKey: String {
        if let storedKey { return storedKey }
        let base = ReadSentenceRules.key(bookID: bookID?.uuidString, pageIndex: pageIndex, text: sourceText)
        let location = pageIndex == nil ? (locatorJSON ?? "") : ""
        let region = regionJSON ?? ""
        if location.isEmpty && region.isEmpty && sourceLanguage == "ja" && targetLanguage == "zh-Hans" { return base }
        let identity = [sourceLanguage, targetLanguage, location, region].map { "\($0.utf8.count):\($0)" }.joined()
        return ReadSentenceRules.key(bookID: base, pageIndex: nil, text: Data(identity.utf8).base64EncodedString())
    }
}

/// Only a completed tap can enqueue this optional, text-only request. Keep at
/// most one request running and never update a question already on screen.
@MainActor
enum PreparedSentenceOrders {
    private static var busy = false
    private static var recent: [(String, [String])] = []
    private static func allows(_ s: LearningSettings) -> Bool {
        s.autoQuiz && s.sentencesConsent && s.proactivity != .quiet && s.savesHistory && !s.queuePaused
    }
    private static func key(_ input: ReadSentenceInput) -> String {
        input.practiceKey + "|" + input.translatedText
    }
    static func lookup(_ input: ReadSentenceInput) -> [String] {
        guard allows(LearningSettings(defaults: .standard)) else { return [] }
        return recent.first { $0.0 == key(input) }?.1 ?? []
    }
    static func prepare(_ input: ReadSentenceInput, in context: ModelContext) {
        let settings = LearningSettings(defaults: .standard)
        guard !busy, allows(settings), input.bookID != nil, input.origin == "card", ReaderPracticeRules.canOrder(input.sourceText),
              input.translatedText.count <= 1000, input.providerIdentifier != "demo",
              input.providerIdentifier != "local-dictionary", lookup(input).isEmpty else { return }
        busy = true
        let revision = LearningAttempt.revision
        Task { @MainActor in
            defer { busy = false }
            guard await LearningNetwork.isOnWiFi(allowMetered: !settings.wifiOnly) else { return }
            let now = LearningSettings(defaults: .standard)
            guard revision == LearningAttempt.revision, allows(now), now.wifiOnly == settings.wifiOnly,
                  LearningTaskRules.gate(auto: true, settings: now, onWiFi: true, tokensToday: LearningUsageToday.tokens(in: context)) == .run else { return }
            guard let claim = try? LearningAttempt.reserve("order", key(input), in: context) else { return }
            let answer = await LearningTextPorts.make(in: context).run(feature: .quiz,
                system: ReaderPracticeRules.orderPrompt,
                user: input.sourceText + "\n译文 " + input.translatedText, maxOutputTokens: 450, auto: true)
            guard revision == LearningAttempt.revision, allows(LearningSettings(defaults: .standard)), let answer,
                  let parts = ReaderPracticeRules.order(input.sourceText, response: answer) else { return }
            context.delete(claim)
            try? context.save()
            recent.insert((key(input), Array(parts.dropFirst()) + [parts[0]]), at: 0)
            if recent.count > 48 { recent.removeLast() }
        }
    }
}
