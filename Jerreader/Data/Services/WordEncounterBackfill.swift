import Foundation
import OSLog
import SwiftData

/// The one-time fill of encounters from the sentences words already carry
/// (2.7.0 §7.1): every word record with a `sentenceContext` gets one encounter
/// in its source book, without a place or region.
@MainActor
enum WordEncounterBackfill {
    static let flagKey = "learning.encounterBackfill.v1"
    private static let log = Logger(
        subsystem: Bundle.main.bundleIdentifier ?? "Jerreader",
        category: "WordEncounter"
    )

    /// Runs once (the flag is set when it finished), in slices that let the
    /// interface breathe. Returns how many encounters were made.
    @discardableResult
    static func runIfNeeded(
        in modelContext: ModelContext,
        defaults: UserDefaults = .standard,
        sliceSize: Int = 200
    ) async -> Int {
        guard !defaults.bool(forKey: flagKey) else { return 0 }
        do {
            let made = try await run(in: modelContext, sliceSize: sliceSize)
            defaults.set(true, forKey: flagKey)
            return made
        } catch {
            modelContext.rollback()
            log.notice("The encounter backfill failed and will run again at the next launch.")
            return 0
        }
    }

    static func run(in modelContext: ModelContext, sliceSize: Int = 200) async throws -> Int {
        let words = try modelContext.fetch(FetchDescriptor<WordLookupRecord>())
        let comics = Set(
            try modelContext.fetch(FetchDescriptor<BookRecord>())
                .filter { $0.format == .comic }.map(\.id)
        )
        var keys = Set(try modelContext.fetch(FetchDescriptor<WordEncounterRecord>()).map(\.encounterKey))
        var made = 0
        for (offset, word) in words.enumerated() {
            if offset > 0, offset % sliceSize == 0 {
                try modelContext.save()
                await Task.yield()
            }
            guard let sentence = word.sentenceContext?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !sentence.isEmpty
            else { continue }
            let key = WordEncounterRules.key(
                lookupKey: word.lookupKey, bookID: word.sourceBookID?.uuidString,
                pageIndex: nil, sentence: sentence
            )
            guard keys.insert(key).inserted else { continue }
            let record = WordEncounterRecord(
                encounterKey: key,
                lookupKey: word.lookupKey,
                bookID: word.sourceBookID,
                bookTitle: word.sourceBookTitle,
                sourceKind: word.sourceBookID.map(comics.contains) == true ? .comic : .book,
                sentence: sentence,
                surface: word.surfaceForm,
                at: word.createdAt
            )
            record.lastSeenAt = word.lastLookedUpAt
            modelContext.insert(record)
            made += 1
        }
        try modelContext.save()
        return made
    }
}
