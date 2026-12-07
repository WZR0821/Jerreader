import Foundation
import OSLog
import SwiftData

/// Where a comic card's text is on its page (2.7.0).
struct ComicLearningPlace: Equatable, Sendable {
    let pageIndex: Int
    /// The block in 0…1 page coordinates, origin top left.
    let bounds: CGRect

    var regionJSON: String? { LearningRegion(bounds).jsonString }
}

/// What the reader knows about the place a word was met at, ahead of the
/// word's own lookup (2.7.0 §1.2): the card's sentence, its translation, and for
/// a comic the page, the balloon and a way to cut the crop.
struct ReaderEncounterContext: Sendable {
    var bookID: UUID?
    var bookTitle: String?
    var sourceKind: LearningSourceKind = .book
    var sentence: String?
    var surface: String?
    var translation: String?
    var locatorJSON: String?
    var pageIndex: Int?
    var regionJSON: String?
    var isSoundEffect = false
    /// Cuts the crop (a comic); runs in the background.
    var makeCrop: (@MainActor () async -> Data?)?
}

@MainActor
enum ReaderEncounterWriter {
    private static let log = Logger(
        subsystem: Bundle.main.bundleIdentifier ?? "Jerreader",
        category: "WordEncounter"
    )

    /// Writes the encounter of `lookupKey` and, for a comic, cuts its crop in the
    /// background. A failure is only logged: the lookup itself is saved already.
    /// `wantsCrop`: the word is in 词句本, so the comic crop is cut too.
    /// `countsSighting` false: the place is only ensured, not counted again
    /// (the card's lookup counted it).
    static func write(
        _ context: ReaderEncounterContext,
        lookupKey: String,
        countsSighting: Bool = true,
        wantsCrop: Bool = false,
        media: LearningMediaStore = .shared,
        in modelContext: ModelContext
    ) {
        let input = WordEncounterInput(
            lookupKey: lookupKey,
            bookID: context.bookID,
            bookTitle: context.bookTitle,
            sourceKind: context.sourceKind,
            isSoundEffect: context.isSoundEffect,
            sentence: context.sentence,
            surface: context.surface,
            translation: context.translation,
            locatorJSON: context.locatorJSON,
            pageIndex: context.pageIndex,
            regionJSON: context.regionJSON
        )
        let record: WordEncounterRecord
        do {
            record = try WordEncounterStore.record(
                input, countsSighting: countsSighting, media: media, in: modelContext
            )
        } catch {
            log.notice("An encounter could not be saved.")
            return
        }
        // Crops only for words the reader has collected (2.7.0 §7.1 item 6).
        guard wantsCrop, let makeCrop = context.makeCrop, record.cropFileName == nil else { return }
        let key = record.encounterKey
        Task { @MainActor in
            guard let jpeg = await makeCrop() else {
                log.notice("A learning crop could not be made.")
                return
            }
            WordEncounterStore.attachCrop(jpeg, toEncounterKey: key, media: media, in: modelContext)
        }
    }
}
