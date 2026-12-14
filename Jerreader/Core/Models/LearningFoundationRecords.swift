import Foundation
import SwiftData

// 2.10.0 (R3, Schema V5): the tables the learning features of the second and
// third batch use, all built at once. Fields and meanings follow the 2.10.0
// notes `R3-schema.md`; Android's Room 12 has the same nine tables. Nothing
// here changes an existing model.

/// A sentence the reader showed a translation of (one per book, page and text).
/// Local only; goes into the 学习记录 backup.
@Model
final class ReadSentenceRecord {
    @Attribute(.unique) var id: UUID
    /// `ReadSentenceRules.key(...)`.
    @Attribute(.unique) var sentenceKey: String
    var bookID: UUID?
    var bookTitle: String?
    /// `LearningSourceKind` raw value: "book" (PDF too) or "comic".
    var sourceKind: String = LearningSourceKind.book.rawValue
    /// "card", "page" or "backfill".
    var origin: String = "card"
    var sourceText: String = ""
    var translatedText: String = ""
    var sourceLanguage: String = ""
    var targetLanguage: String = ""
    var providerIdentifier: String = ""
    var locatorJSON: String?
    var pageIndex: Int?
    var regionJSON: String?
    var cropFileName: String?
    var firstReadAt: Date
    var lastReadAt: Date
    var seenCount: Int = 1
    var unknownOrigin: Bool = false
    var organizedAt: Date?

    init(
        id: UUID = UUID(), sentenceKey: String, bookID: UUID?, bookTitle: String?,
        sourceKind: String = LearningSourceKind.book.rawValue, origin: String = "card",
        sourceText: String, translatedText: String, sourceLanguage: String, targetLanguage: String,
        providerIdentifier: String, locatorJSON: String? = nil, pageIndex: Int? = nil,
        regionJSON: String? = nil, at date: Date = Date()
    ) {
        self.id = id
        self.sentenceKey = sentenceKey
        self.bookID = bookID
        self.bookTitle = bookTitle
        self.sourceKind = sourceKind
        self.origin = origin
        self.sourceText = sourceText
        self.translatedText = translatedText
        self.sourceLanguage = sourceLanguage
        self.targetLanguage = targetLanguage
        self.providerIdentifier = providerIdentifier
        self.locatorJSON = locatorJSON
        self.pageIndex = pageIndex
        self.regionJSON = regionJSON
        firstReadAt = date
        lastReadAt = date
    }
}

/// A word or grammar point the AI found in the read sentences (整理结果).
@Model
final class LearningItemRecord {
    @Attribute(.unique) var id: UUID
    /// `kind|language|canonical`.
    @Attribute(.unique) var itemKey: String
    /// "word" or "grammar".
    var kind: String = "word"
    var language: String = ""
    var canonical: String = ""
    var surface: String = ""
    var reading: String?
    var meaning: String = ""
    var level: String?
    /// "list", "ai" or "user".
    var levelSource: String?
    var dictConfirmed: Bool = false
    var isHomograph: Bool = false
    /// "suggested", "accepted" or "dismissed".
    var status: String = "suggested"
    var lookupKey: String?
    var grammarNoteIdsJson: String?
    var sourceCount: Int = 0
    var createdAt: Date
    var updatedAt: Date

    init(id: UUID = UUID(), itemKey: String, kind: String, language: String, canonical: String, at date: Date = Date()) {
        self.id = id
        self.itemKey = itemKey
        self.kind = kind
        self.language = language
        self.canonical = canonical
        createdAt = date
        updatedAt = date
    }
}

/// One sentence an item was found in.
@Model
final class LearningItemSourceRecord {
    @Attribute(.unique) var id: UUID
    /// `itemKey|sentenceKey`: SwiftData has no composite unique, Room has (itemKey, sentenceKey).
    @Attribute(.unique) var pairKey: String
    var itemKey: String
    var sentenceKey: String
    var fragment: String = ""
    var senseNote: String = ""
    var createdAt: Date

    init(id: UUID = UUID(), itemKey: String, sentenceKey: String, fragment: String, senseNote: String = "", at date: Date = Date()) {
        self.id = id
        pairKey = itemKey + "|" + sentenceKey
        self.itemKey = itemKey
        self.sentenceKey = sentenceKey
        self.fragment = fragment
        self.senseNote = senseNote
        createdAt = date
    }
}

/// The AI's estimate of a grammar point's level, made once.
@Model
final class GrammarLevelCacheRecord {
    /// `language|canonical`.
    @Attribute(.unique) var grammarKey: String
    var level: String = ""
    /// "ai" or "user".
    var source: String = "ai"
    var model: String?
    var estimatedAt: Date

    init(grammarKey: String, level: String, source: String = "ai", model: String? = nil, at date: Date = Date()) {
        self.grammarKey = grammarKey
        self.level = level
        self.source = source
        self.model = model
        estimatedAt = date
    }
}

@Model
final class QuizSetRecord {
    @Attribute(.unique) var id: UUID
    var createdAt: Date
    var scopeJson: String = "{}"
    /// "preparing", "ready", "doing", "done" or "expired".
    var status: String = "preparing"
    var questionCount: Int = 0
    var prepared: Bool = false
    var providerId: String?
    var model: String?
    var finishedAt: Date?

    init(id: UUID = UUID(), at date: Date = Date()) {
        self.id = id
        createdAt = date
    }
}

@Model
final class QuizQuestionRecord {
    @Attribute(.unique) var id: UUID
    var setId: UUID
    var position: Int = 0
    var type: String = ""
    var itemKey: String?
    var sentenceKey: String?
    var payloadJson: String = "{}"
    var questionHash: String = ""
    /// "pending", "answered" or "removed".
    var status: String = "pending"
    var createdAt: Date

    init(id: UUID = UUID(), setId: UUID, at date: Date = Date()) {
        self.id = id
        self.setId = setId
        createdAt = date
    }
}

@Model
final class QuizAnswerRecord {
    @Attribute(.unique) var id: UUID
    var questionId: UUID
    var setId: UUID
    var answeredAt: Date
    var correct: Bool = false
    var usedHint: Bool = false
    /// "unknown", "fuzzy" or "known".
    var grade: String = "unknown"
    var chosenJson: String?
    var elapsedMs: Int?
    var explanationText: String?
    var explanationNote: String?

    init(id: UUID = UUID(), questionId: UUID, setId: UUID, at date: Date = Date()) {
        self.id = id
        self.questionId = questionId
        self.setId = setId
        answeredAt = date
    }
}

/// The FSRS state of a word or a saved sentence. The old step ladder stays on
/// the word / favorite (`reviewData`) until the second batch moves review here.
@Model
final class FSRSStateRecord {
    /// `itemKind|itemKey`.
    @Attribute(.unique) var stateKey: String
    /// "word" (itemKey = lookupKey), "sentence" (itemKey = favoriteKey) or, since R3 第一组补齐, "grammar"
    /// (itemKey = the 整理 item's itemKey). Only added: a column of strings, so no migration step is needed.
    var itemKind: String = "word"
    var itemKey: String = ""
    /// "learning", "review" or "relearning".
    var state: String = "learning"
    var step: Int?
    var stability: Double?
    var difficulty: Double?
    var dueAt: Date
    var lastReviewAt: Date?
    var reps: Int = 0
    var lapses: Int = 0
    var migratedFromLegacy: Bool = false
    var updatedAt: Date

    init(itemKind: String, itemKey: String, dueAt: Date = Date(), at date: Date = Date()) {
        stateKey = itemKind + "|" + itemKey
        self.itemKind = itemKind
        self.itemKey = itemKey
        self.dueAt = dueAt
        updatedAt = date
    }
}

/// A job of the background queue. Not in the backup.
@Model
final class LearningTaskRecord {
    @Attribute(.unique) var id: UUID
    /// "organize", "quiz_prepare" or "grade".
    var kind: String = ""
    @Attribute(.unique) var dedupeKey: String
    var payloadJson: String = "{}"
    /// An automatic task is held by the day's token cap; a manual one is not.
    var auto: Bool = true
    /// "queued", "running", "succeeded", "failed" or "cancelled".
    var state: String = "queued"
    var attempts: Int = 0
    var lastError: String?
    var createdAt: Date
    var updatedAt: Date
    var startedAt: Date?
    var finishedAt: Date?

    init(id: UUID = UUID(), kind: String, dedupeKey: String, payloadJson: String = "{}", auto: Bool = true, at date: Date = Date()) {
        self.id = id
        self.kind = kind
        self.dedupeKey = dedupeKey
        self.payloadJson = payloadJson
        self.auto = auto
        createdAt = date
        updatedAt = date
    }
}
