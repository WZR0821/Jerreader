import Foundation
@preconcurrency import SwiftData

extension Notification.Name {
    /// Posted after usage records were written or cleared (2.9.0), from any thread.
    static let aiUsageDidChange = Notification.Name("JerreaderAIUsageDidChange")
}

/// Writes the usage of the AI requests (2.9.0) on its own context, off the
/// main thread: a day total for each day, provider entry, model and feature,
/// and the request itself, which is kept 30 days.
@ModelActor
actor AIUsageStore {
    /// Adds `records` to their days and keeps each as a detail row.
    func apply(_ records: [AIUsageRecord], calendar: Calendar = .current) throws {
        guard !records.isEmpty else { return }
        for record in records {
            let day = AIUsageDay.key(for: record.date, calendar: calendar)
            let key = AIUsageDayRecord.key(
                day: day, providerID: record.providerID, model: record.model, feature: record.feature.rawValue
            )
            let descriptor = FetchDescriptor<AIUsageDayRecord>(predicate: #Predicate { $0.key == key })
            let total: AIUsageDayRecord
            if let existing = try modelContext.fetch(descriptor).first {
                total = existing
            } else {
                total = AIUsageDayRecord(
                    day: day, providerID: record.providerID, model: record.model, feature: record.feature.rawValue
                )
                modelContext.insert(total)
            }
            total.requests += 1
            if !record.succeeded { total.failures += 1 }
            if record.estimated { total.estimates += 1 }
            total.inputTokens += record.inputTokens
            total.cachedInputTokens += record.cachedInputTokens
            total.outputTokens += record.outputTokens
            total.reasoningTokens += record.reasoningTokens
            modelContext.insert(AIUsageDetailRecord(record))
        }
        try modelContext.save()
    }

    /// Drops the requests older than `cutoff`; the day totals stay.
    func pruneDetails(before cutoff: Date) throws {
        try modelContext.delete(model: AIUsageDetailRecord.self, where: #Predicate { $0.date < cutoff })
        try modelContext.save()
    }

    /// 清空用量记录: the totals and the requests.
    func clear() throws {
        try modelContext.delete(model: AIUsageDayRecord.self)
        try modelContext.delete(model: AIUsageDetailRecord.self)
        try modelContext.save()
    }
}

/// Takes the record of every request (2.9.0) and writes it in the background.
/// A failed write is dropped: counting never changes what a request does.
final class AIUsageRecorder: AIUsageRecording, @unchecked Sendable {
    /// What the services count into; it holds nothing until the app gives it
    /// its store with `install(_:)`.
    static let shared = AIUsageRecorder()

    private let lock = NSLock()
    private var store: AIUsageStore?
    /// The write of the newest record; the next one waits for it, so the
    /// records are written in the order they came.
    private var tail: Task<Void, Never>?

    init() {}

    init(container: ModelContainer) {
        store = AIUsageStore(modelContainer: container)
    }

    /// Gives the shared recorder its store, and drops the requests older than
    /// 30 days (the clean-up at launch).
    func install(_ container: ModelContainer, now: Date = Date()) {
        let store = AIUsageStore(modelContainer: container)
        lock.lock()
        self.store = store
        lock.unlock()
        let cutoff = Calendar.current.date(byAdding: .day, value: -AIUsageSummary.detailRetentionDays, to: now)
        guard let cutoff else { return }
        Task.detached(priority: .utility) {
            try? await store.pruneDetails(before: cutoff)
        }
    }

    func record(_ record: AIUsageRecord) {
        lock.lock()
        defer { lock.unlock() }
        guard let store else { return }
        let previous = tail
        tail = Task.detached(priority: .utility) {
            await previous?.value
            if (try? await store.apply([record])) != nil {
                NotificationCenter.default.post(name: .aiUsageDidChange, object: nil)
            }
        }
    }

    /// Returns once every record taken so far is written.
    func flush() async {
        let pending = lock.withLock { tail }
        await pending?.value
    }

    /// 清空用量记录.
    func clear() async {
        await flush()
        let store = lock.withLock { self.store }
        guard let store else { return }
        try? await store.clear()
        NotificationCenter.default.post(name: .aiUsageDidChange, object: nil)
    }
}

/// Reads what was stored, as plain values, on a context of the caller's own.
enum AIUsageReading {
    static func dayRows(in context: ModelContext) -> [AIUsageDayRow] {
        ((try? context.fetch(FetchDescriptor<AIUsageDayRecord>())) ?? []).map(\.row)
    }

    /// The newest requests first.
    static func details(in context: ModelContext, since: Date? = nil, limit: Int = 100) -> [AIUsageDetailRow] {
        var descriptor: FetchDescriptor<AIUsageDetailRecord>
        if let since {
            descriptor = FetchDescriptor(predicate: #Predicate { $0.date >= since }, sortBy: [SortDescriptor(\.date, order: .reverse)])
        } else {
            descriptor = FetchDescriptor(sortBy: [SortDescriptor(\.date, order: .reverse)])
        }
        descriptor.fetchLimit = limit
        return ((try? context.fetch(descriptor)) ?? []).map(\.row)
    }
}
