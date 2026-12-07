import Foundation
import OSLog
import SwiftData

/// What the reader knows about one meeting with a word (2.7.0 §2.1).
struct WordEncounterInput: Sendable {
    var lookupKey: String
    var bookID: UUID?
    var bookTitle: String?
    var sourceKind: LearningSourceKind = .book
    var isSoundEffect = false
    /// A book: the sentence. A comic: the balloon's text (the corrected one if the reader fixed it).
    var sentence: String?
    /// The word as written in the sentence.
    var surface: String?
    /// The card's translation at that moment.
    var translation: String?
    var locatorJSON: String?
    var pageIndex: Int?
    var regionJSON: String?
}

/// "在 X 本书里见过 Y 次".
struct WordEncounterSummary: Equatable, Sendable {
    var bookCount: Int
    var seenTotal: Int
}

@MainActor
enum WordEncounterStore {
    private static let log = Logger(
        subsystem: Bundle.main.bundleIdentifier ?? "Jerreader",
        category: "WordEncounter"
    )

    /// Writes one encounter: the same place again (same key) moves its time and
    /// count (unless `countsSighting` is false) and fills what was missing; a new place is added, and a word keeps
    /// at most `WordEncounterRules.cap`, the oldest going first with their crops.
    @discardableResult
    static func record(
        _ input: WordEncounterInput,
        countsSighting: Bool = true,
        at date: Date = Date(),
        media: LearningMediaStore = .shared,
        in modelContext: ModelContext
    ) throws -> WordEncounterRecord {
        let key = WordEncounterRules.key(
            lookupKey: input.lookupKey,
            bookID: input.bookID?.uuidString,
            pageIndex: input.pageIndex,
            sentence: input.sentence
        )
        var descriptor = FetchDescriptor<WordEncounterRecord>(predicate: #Predicate { $0.encounterKey == key })
        descriptor.fetchLimit = 1
        do {
            let result: WordEncounterRecord
            if let existing = try modelContext.fetch(descriptor).first {
                if countsSighting {
                    existing.lastSeenAt = date
                    existing.seenCount += 1
                }
                if existing.translation?.isEmpty != false { existing.translation = input.translation?.trimmedOrNil }
                if existing.surface == nil { existing.surface = input.surface?.trimmedOrNil }
                if existing.regionJSON == nil { existing.regionJSON = input.regionJSON }
                if existing.locatorJSON == nil { existing.locatorJSON = input.locatorJSON }
                if input.isSoundEffect { existing.isSoundEffect = true }
                if let title = input.bookTitle?.trimmedOrNil { existing.bookTitle = title }
                result = existing
            } else {
                result = WordEncounterRecord(
                    encounterKey: key,
                    lookupKey: input.lookupKey,
                    bookID: input.bookID,
                    bookTitle: input.bookTitle?.trimmedOrNil,
                    sourceKind: input.sourceKind,
                    isSoundEffect: input.isSoundEffect,
                    sentence: input.sentence?.trimmedOrNil,
                    surface: input.surface?.trimmedOrNil,
                    translation: input.translation?.trimmedOrNil,
                    locatorJSON: input.locatorJSON,
                    pageIndex: input.pageIndex,
                    regionJSON: input.regionJSON,
                    at: date
                )
                modelContext.insert(result)
            }
            let removed = try prune(lookupKey: input.lookupKey, keeping: result, in: modelContext)
            try modelContext.save()
            releaseCrops(removed, media: media, in: modelContext)
            return result
        } catch {
            modelContext.rollback()
            throw WordLookupStoreError.persistenceFailed
        }
    }

    /// Every encounter of a word, the latest first.
    static func encounters(for lookupKey: String, in modelContext: ModelContext) -> [WordEncounterRecord] {
        let descriptor = FetchDescriptor<WordEncounterRecord>(predicate: #Predicate { $0.lookupKey == lookupKey })
        let found = (try? modelContext.fetch(descriptor)) ?? []
        return found.sorted {
            $0.lastSeenAt == $1.lastSeenAt ? $0.id.uuidString > $1.id.uuidString : $0.lastSeenAt > $1.lastSeenAt
        }
    }

    /// The encounter a review card shows (fixture `rotate`): in `bookID` if the word
    /// has any there, turn by turn with the number of answers.
    static func reviewEncounter(
        for lookupKey: String,
        answers: Int,
        bookID: UUID? = nil,
        in modelContext: ModelContext
    ) -> WordEncounterRecord? {
        let all = encounters(for: lookupKey, in: modelContext)
        guard let id = WordEncounterRules.rotate(all.map(\.rulesEntry), bookID: bookID?.uuidString, answers: answers) else {
            return nil
        }
        return all.first { $0.id.uuidString == id }
    }

    /// Deletes one encounter and its crop (a swipe in the word's detail).
    static func delete(
        _ record: WordEncounterRecord,
        media: LearningMediaStore = .shared,
        in modelContext: ModelContext
    ) throws {
        let crop = record.cropFileName
        modelContext.delete(record)
        do {
            try modelContext.save()
        } catch {
            modelContext.rollback()
            throw WordLookupStoreError.persistenceFailed
        }
        if let crop { releaseCrops([crop], media: media, in: modelContext) }
    }

    /// The best encounter (fixture `best`): in `bookID` if there is one, else the latest.
    static func best(for lookupKey: String, bookID: UUID? = nil, in modelContext: ModelContext) -> WordEncounterRecord? {
        let all = encounters(for: lookupKey, in: modelContext)
        guard let id = WordEncounterRules.best(all.map(\.rulesEntry), bookID: bookID?.uuidString) else { return nil }
        return all.first { $0.id.uuidString == id }
    }

    /// How many books a word was met in, and how many times in all.
    static func encounterSummary(for lookupKey: String, in modelContext: ModelContext) -> WordEncounterSummary {
        let all = encounters(for: lookupKey, in: modelContext)
        return WordEncounterSummary(
            bookCount: Set(all.compactMap(\.bookID)).count,
            seenTotal: all.reduce(0) { $0 + $1.seenCount }
        )
    }

    /// The favorite words that belong to a book (fixture `belongs`): met in it, or
    /// the old `sourceBookID` is it. `favoritesOnly: false` takes history words too.
    static func words(
        belongingTo bookID: UUID,
        favoritesOnly: Bool = true,
        in modelContext: ModelContext
    ) -> [WordLookupRecord] {
        let encountered = Set(
            ((try? modelContext.fetch(FetchDescriptor<WordEncounterRecord>(
                predicate: #Predicate { $0.bookID == bookID }
            ))) ?? []).map(\.lookupKey)
        )
        let all = (try? modelContext.fetch(FetchDescriptor<WordLookupRecord>())) ?? []
        return all.filter { word in
            (!favoritesOnly || word.isFavorite)
                && (word.sourceBookID == bookID || encountered.contains(word.lookupKey))
        }
    }

    /// Sets the crop of an encounter written without one, from a JPEG made in the
    /// background. Failing only logs (2.7.0 §2.4): the encounter is already saved.
    static func attachCrop(
        _ jpeg: Data,
        toEncounterKey key: String,
        media: LearningMediaStore = .shared,
        in modelContext: ModelContext
    ) {
        var descriptor = FetchDescriptor<WordEncounterRecord>(predicate: #Predicate { $0.encounterKey == key })
        descriptor.fetchLimit = 1
        do {
            guard let record = try modelContext.fetch(descriptor).first, record.cropFileName == nil else { return }
            let name = try media.write(jpeg)
            record.cropFileName = name
            do {
                try modelContext.save()
            } catch {
                modelContext.rollback()
                media.delete(name)
                throw error
            }
        } catch {
            log.notice("A learning crop could not be stored: \(error.localizedDescription, privacy: .public)")
        }
    }

    /// Stages the deletion of all encounters of a word, to be saved together with
    /// the word's own deletion. Returns the crop files to hand to `releaseCrops`
    /// after the save.
    static func stageDeleteAll(forLookupKey lookupKey: String, in modelContext: ModelContext) -> Set<String> {
        var crops: Set<String> = []
        let descriptor = FetchDescriptor<WordEncounterRecord>(predicate: #Predicate { $0.lookupKey == lookupKey })
        for record in (try? modelContext.fetch(descriptor)) ?? [] {
            if let name = record.cropFileName { crops.insert(name) }
            modelContext.delete(record)
        }
        return crops
    }

    /// Deletes the crop files no record refers to any more (after the save).
    static func releaseCrops(_ names: Set<String>, media: LearningMediaStore = .shared, in modelContext: ModelContext) {
        for name in names where !isReferenced(name, in: modelContext) {
            media.delete(name)
        }
    }

    static func isReferenced(_ fileName: String, in modelContext: ModelContext) -> Bool {
        var encounters = FetchDescriptor<WordEncounterRecord>(predicate: #Predicate { $0.cropFileName == fileName })
        encounters.fetchLimit = 1
        var favorites = FetchDescriptor<TranslationFavoriteRecord>(predicate: #Predicate { $0.cropFileName == fileName })
        favorites.fetchLimit = 1
        return ((try? modelContext.fetchCount(encounters)) ?? 0) > 0
            || ((try? modelContext.fetchCount(favorites)) ?? 0) > 0
    }

    /// A word's lookup key changed: its encounters follow it.
    static func moveEncounters(from oldKey: String, to newKey: String, in modelContext: ModelContext) {
        guard oldKey != newKey else { return }
        let descriptor = FetchDescriptor<WordEncounterRecord>(predicate: #Predicate { $0.lookupKey == oldKey })
        for record in (try? modelContext.fetch(descriptor)) ?? [] {
            record.lookupKey = newKey
        }
    }

    /// Deletes the encounters over the cap (never `keeping`); returns their crops.
    private static func prune(
        lookupKey: String,
        keeping kept: WordEncounterRecord,
        in modelContext: ModelContext
    ) throws -> Set<String> {
        let descriptor = FetchDescriptor<WordEncounterRecord>(predicate: #Predicate { $0.lookupKey == lookupKey })
        let all = try modelContext.fetch(descriptor)
        guard all.count > WordEncounterRules.cap else { return [] }
        let overflow = Set(WordEncounterRules.overflow(all.map(\.rulesEntry)))
        var crops: Set<String> = []
        for record in all where overflow.contains(record.id.uuidString) && record.id != kept.id {
            if let name = record.cropFileName { crops.insert(name) }
            modelContext.delete(record)
        }
        return crops
    }
}

extension String {
    /// The trimmed text, or nil when nothing is left.
    var trimmedOrNil: String? {
        let trimmed = trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}
