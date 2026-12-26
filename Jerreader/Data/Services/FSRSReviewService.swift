import Foundation
import SwiftData

// 2.10.0 (R3 batch 2): 复习调度 on FSRS (FSRS-6 default parameters, 10-minute
// learning and relearning step, no fuzz; 不认识 = Again, 模糊 = Hard, 认识 =
// Good). The Swift side of Android's FsrsReview.kt. The FSRS state is the truth
// for the next due time; the old review record (`WordReviewState` in
// `reviewData`) is still written with the answer and the same due time, so
// everything that counts what is due, new or known (今天页, the queue, backups
// of older shape) keeps reading one thing.

enum FSRSRows {
    static let word = "word"
    static let sentence = "sentence"
    /// 2.10.0 (R3 第一组补齐): a grammar point of 整理 (itemKey = `LearningItemRecord.itemKey`); the same key on Android.
    static let grammar = "grammar"

    static func card(_ row: FSRSStateRecord) -> JerreaderFSRSCard {
        JerreaderFSRSCard(
            state: JerreaderFSRSState(rawValue: row.state) ?? .learning, step: row.step,
            stability: row.stability, difficulty: row.difficulty,
            dueAtMinutes: JerreaderFSRSScheduler.minutes(from: row.dueAt),
            lastReviewAtMinutes: row.lastReviewAt.map(JerreaderFSRSScheduler.minutes(from:))
        )
    }

    static func apply(_ card: JerreaderFSRSCard, to row: FSRSStateRecord) {
        row.state = card.state.rawValue
        row.step = card.step
        row.stability = card.stability
        row.difficulty = card.difficulty
        row.dueAt = JerreaderFSRSScheduler.date(fromMinutes: card.dueAtMinutes)
        row.lastReviewAt = card.lastReviewAtMinutes.map(JerreaderFSRSScheduler.date(fromMinutes:))
    }

    /// The old ladder record as an FSRS card, or nil for one never answered (a new word).
    static func legacyCard(_ state: WordReviewState) -> JerreaderFSRSCard? {
        LearningFSRSBridge.legacyCard(
            step: state.step, answerCount: state.answers.count, lastAnswerAt: state.answers.last?.at,
            dueAt: state.dueAt == .distantPast ? nil : state.dueAt
        )
    }

    static func startingCard(kind: String, key: String, legacy: WordReviewState, in context: ModelContext) -> JerreaderFSRSCard? {
        let stored = legacy.isNew ? nil : row(kind: kind, key: key, in: context)
        return stored.map(card) ?? legacyCard(legacy)
    }

    static func scheduledCard(kind: String, key: String, in context: ModelContext) -> JerreaderFSRSCard? {
        guard let row = row(kind: kind, key: key, in: context), row.reps > 0 else { return nil }
        return card(row)
    }

    static func unknownCount(_ state: WordReviewState) -> Int { state.answers.filter { !$0.known }.count }

    static func row(kind: String, key: String, in context: ModelContext) -> FSRSStateRecord? {
        let stateKey = kind + "|" + key
        return (try? context.fetch(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate { $0.stateKey == stateKey })))?.first
    }

    static func grade(_ grade: ReviewGrade) -> JerreaderFSRSGrade {
        switch grade {
        case .unknown: return .unknown
        case .fuzzy: return .fuzzy
        case .known: return .known
        }
    }
}

@MainActor
final class FSRSReviewService {
    private let context: ModelContext
    private let scheduler: JerreaderFSRSScheduler
    private let now: () -> Date

    init(context: ModelContext, scheduler: JerreaderFSRSScheduler = .app, now: @escaping () -> Date = { Date() }) {
        self.context = context
        self.scheduler = scheduler
        self.now = now
    }

    /// Grades one answer; returns the review record to store (the ladder step and answers as before, the due time
    /// from FSRS). The FSRS row is inserted or updated in the context; the caller saves.
    func grade(
        itemKind: String, itemKey: String, legacy: WordReviewState, grade: ReviewGrade, at answeredAt: Date, bookID: UUID?, forecast: ReviewForecast? = nil
    ) -> WordReviewState {
        var ladder = legacy
        ladder.grade(grade, at: answeredAt, bookID: bookID)
        ladder.answers[ladder.answers.count - 1].reviewGrade = grade.rawValue
        ladder.answers[ladder.answers.count - 1].eventID = UUID()
        // A record that was reset (no answers) starts again; otherwise the stored FSRS state, else the old record
        // converted, else a new card.
        let stored: FSRSStateRecord? = legacy.isNew ? nil : FSRSRows.row(kind: itemKind, key: itemKey, in: context)
        let converted = stored == nil ? FSRSRows.legacyCard(legacy) : nil
        let atMinutes = JerreaderFSRSScheduler.minutes(from: answeredAt)
        let card = stored.map(FSRSRows.card) ?? converted ?? JerreaderFSRSCard.new(atMinutes: atMinutes)
        let next = forecast?.answer(FSRSRows.grade(grade), atMinutes: atMinutes)
            ?? scheduler.review(card, grade: FSRSRows.grade(grade), atMinutes: atMinutes)
        let reps = (stored?.reps ?? legacy.answers.count) + 1
        let lapses = (stored?.lapses ?? FSRSRows.unknownCount(legacy)) + (grade == .unknown ? 1 : 0)
        let migrated = stored?.migratedFromLegacy ?? (converted != nil)
        let row: FSRSStateRecord
        if let existing = FSRSRows.row(kind: itemKind, key: itemKey, in: context) {
            row = existing
        } else {
            row = FSRSStateRecord(itemKind: itemKind, itemKey: itemKey, at: now())
            context.insert(row)
        }
        FSRSRows.apply(next, to: row)
        row.reps = reps
        row.lapses = lapses
        row.migratedFromLegacy = migrated
        row.updatedAt = now()
        ladder.dueAt = row.dueAt
        return ladder
    }
}

/// 旧复习记录换算 (once at start-up, safe to run again): every word and saved sentence that was answered before and
/// has no FSRS state yet gets one, converted by `convertLegacy` (stability = the ladder days, due time unchanged).
/// The old `reviewData` is left as it is.
@MainActor
struct LegacyReviewMigration {
    let context: ModelContext
    var now: () -> Date = { Date() }

    @discardableResult
    func run() -> Int {
        let stamp = now()
        let existing = Set(((try? context.fetch(FetchDescriptor<FSRSStateRecord>())) ?? []).map(\.stateKey))
        var added = 0
        func consider(kind: String, key: String, data: Data?) {
            guard !existing.contains(kind + "|" + key) else { return }
            let state = WordReviewState.decode(data)
            guard let card = FSRSRows.legacyCard(state) else { return }
            let row = FSRSStateRecord(itemKind: kind, itemKey: key, at: stamp)
            FSRSRows.apply(card, to: row)
            row.reps = state.answers.count
            row.lapses = FSRSRows.unknownCount(state)
            row.migratedFromLegacy = true
            context.insert(row)
            added += 1
        }
        for word in (try? context.fetch(FetchDescriptor<WordLookupRecord>())) ?? [] {
            consider(kind: FSRSRows.word, key: word.lookupKey, data: word.reviewData)
        }
        for favorite in (try? context.fetch(FetchDescriptor<TranslationFavoriteRecord>())) ?? [] {
            consider(kind: FSRSRows.sentence, key: favorite.favoriteKey, data: favorite.reviewData)
        }
        if added > 0 { try? context.save() }
        return added
    }
}
