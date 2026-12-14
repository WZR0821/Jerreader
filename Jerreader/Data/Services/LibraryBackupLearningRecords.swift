import Foundation

// 2.10.0 (R3 batch 1): the backup shape of the nine new tables, minus the task
// queue. Foundation only (host-tested). Every array is optional: an archive
// written before this version lacks them and restores as it did. The names
// are the ones of notes R3-schema.md section 12; Android writes the same
// array keys with its own time fields (epoch millis).

struct BackupReadSentence: Codable, Equatable, Sendable {
    var id: UUID
    var sentenceKey: String
    var bookID: UUID?
    var bookTitle: String?
    var sourceKind: String
    var origin: String
    var sourceText: String
    var translatedText: String
    var sourceLanguage: String
    var targetLanguage: String
    var providerIdentifier: String
    var locatorJSON: String?
    var pageIndex: Int?
    var regionJSON: String?
    var cropFileName: String?
    var firstReadAt: Date
    var lastReadAt: Date
    var seenCount: Int
    var unknownOrigin: Bool
    var organizedAt: Date?
}

struct BackupLearningItem: Codable, Equatable, Sendable {
    var id: UUID
    var itemKey: String
    var kind: String
    var language: String
    var canonical: String
    var surface: String
    var reading: String?
    var meaning: String
    var level: String?
    var levelSource: String?
    var dictConfirmed: Bool
    var isHomograph: Bool
    var status: String
    var lookupKey: String?
    var grammarNoteIdsJson: String?
    var sourceCount: Int
    var createdAt: Date
    var updatedAt: Date
}

struct BackupLearningItemSource: Codable, Equatable, Sendable {
    var id: UUID
    var itemKey: String
    var sentenceKey: String
    var fragment: String
    var senseNote: String
    var createdAt: Date
}

struct BackupGrammarLevel: Codable, Equatable, Sendable {
    var grammarKey: String
    var level: String
    var source: String
    var model: String?
    var estimatedAt: Date
}

struct BackupQuizSet: Codable, Equatable, Sendable {
    var id: UUID
    var createdAt: Date
    var scopeJson: String
    var status: String
    var questionCount: Int
    var prepared: Bool
    var providerId: String?
    var model: String?
    var finishedAt: Date?
}

struct BackupQuizQuestion: Codable, Equatable, Sendable {
    var id: UUID
    var setId: UUID
    var position: Int
    var type: String
    var itemKey: String?
    var sentenceKey: String?
    var payloadJson: String
    var questionHash: String
    var status: String
    var createdAt: Date
}

struct BackupQuizAnswer: Codable, Equatable, Sendable {
    var id: UUID
    var questionId: UUID
    var setId: UUID
    var answeredAt: Date
    var correct: Bool
    var usedHint: Bool
    var grade: String
    var chosenJson: String?
    var elapsedMs: Int?
    var explanationText: String?
    var explanationNote: String?
}

struct BackupFSRSState: Codable, Equatable, Sendable {
    var stateKey: String
    var itemKind: String
    var itemKey: String
    var state: String
    var step: Int?
    var stability: Double?
    var difficulty: Double?
    var dueAt: Date
    var lastReviewAt: Date?
    var reps: Int
    var lapses: Int
    var migratedFromLegacy: Bool
    var updatedAt: Date
}

/// The eight optional arrays, as they sit in the archive's records.
struct BackupLearningFoundation: Codable, Equatable, Sendable {
    var readSentences: [BackupReadSentence]?
    var learningItems: [BackupLearningItem]?
    var learningItemSources: [BackupLearningItemSource]?
    var grammarLevels: [BackupGrammarLevel]?
    var quizSets: [BackupQuizSet]?
    var quizQuestions: [BackupQuizQuestion]?
    var quizAnswers: [BackupQuizAnswer]?
    var fsrsStates: [BackupFSRSState]?

    var isEmpty: Bool {
        [readSentences?.count, learningItems?.count, learningItemSources?.count, grammarLevels?.count,
         quizSets?.count, quizQuestions?.count, quizAnswers?.count, fsrsStates?.count]
            .allSatisfy { ($0 ?? 0) == 0 }
    }
}
