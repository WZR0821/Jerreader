import Foundation
import SwiftData

/// Where the reader met a word, once (2.7.0 §2.1): in one book at one place
/// (a comic: one balloon on one page). The same place again only moves
/// `lastSeenAt` and `seenCount`.
@Model
final class WordEncounterRecord: Identifiable {
    @Attribute(.unique) var id: UUID
    @Attribute(.unique) var encounterKey: String
    var lookupKey: String
    var bookID: UUID?
    var bookTitle: String?
    /// `LearningSourceKind` raw value: "book" or "comic".
    var sourceKindRawValue: String = LearningSourceKind.book.rawValue
    var isSoundEffect: Bool = false
    var sentence: String?
    /// The word as written in the sentence (not part of the key); nil when unknown.
    var surface: String?
    var translation: String?
    var locatorJSON: String?
    var pageIndex: Int?
    var regionJSON: String?
    /// A file in `LearningMediaStore.directory`, never a path.
    var cropFileName: String?
    var firstSeenAt: Date
    var lastSeenAt: Date
    var seenCount: Int = 1

    init(
        id: UUID = UUID(),
        encounterKey: String,
        lookupKey: String,
        bookID: UUID?,
        bookTitle: String?,
        sourceKind: LearningSourceKind = .book,
        isSoundEffect: Bool = false,
        sentence: String? = nil,
        surface: String? = nil,
        translation: String? = nil,
        locatorJSON: String? = nil,
        pageIndex: Int? = nil,
        regionJSON: String? = nil,
        cropFileName: String? = nil,
        at date: Date = Date()
    ) {
        self.id = id
        self.encounterKey = encounterKey
        self.lookupKey = lookupKey
        self.bookID = bookID
        self.bookTitle = bookTitle
        sourceKindRawValue = sourceKind.rawValue
        self.isSoundEffect = isSoundEffect
        self.sentence = sentence
        self.surface = surface
        self.translation = translation
        self.locatorJSON = locatorJSON
        self.pageIndex = pageIndex
        self.regionJSON = regionJSON
        self.cropFileName = cropFileName
        firstSeenAt = date
        lastSeenAt = date
        seenCount = 1
    }

    var sourceKind: LearningSourceKind {
        LearningSourceKind(rawValue: sourceKindRawValue) ?? .book
    }

    var rulesEntry: WordEncounterRules.Entry {
        WordEncounterRules.Entry(
            id: id.uuidString,
            bookID: bookID?.uuidString,
            lastSeenAtMs: WordEncounterRules.milliseconds(lastSeenAt),
            firstSeenAtMs: WordEncounterRules.milliseconds(firstSeenAt)
        )
    }
}

/// Where a learning record came from.
enum LearningSourceKind: String, Codable, CaseIterable, Sendable {
    case book
    case comic
}

/// A comic place as the spec stores it: `{"x":0.12,"y":0.30,"w":0.10,"h":0.25}`,
/// relative to the whole page, 0 to 1, origin top left.
struct LearningRegion: Codable, Equatable, Sendable {
    var x: Double
    var y: Double
    var w: Double
    var h: Double

    init(x: Double, y: Double, w: Double, h: Double) {
        self.x = x; self.y = y; self.w = w; self.h = h
    }

    init(_ rect: CGRect) {
        self.init(x: Double(rect.minX), y: Double(rect.minY), w: Double(rect.width), h: Double(rect.height))
    }

    var rect: CGRect { CGRect(x: x, y: y, width: w, height: h) }

    var jsonString: String? {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return (try? encoder.encode(self)).flatMap { String(data: $0, encoding: .utf8) }
    }

    static func decode(_ json: String?) -> LearningRegion? {
        json.flatMap { $0.data(using: .utf8) }.flatMap { try? JSONDecoder().decode(Self.self, from: $0) }
    }
}
