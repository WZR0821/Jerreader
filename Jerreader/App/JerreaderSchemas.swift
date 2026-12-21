import Foundation
@preconcurrency import SwiftData

// Frozen persisted properties of the shipping 1.3.5 schema. Keep these unchanged:
// migration must recognize the database written before learning features existed.
enum JerreaderSchemaV1: VersionedSchema {
    static let versionIdentifier = Schema.Version(1, 0, 0)
    static let models: [any PersistentModel.Type] = [
        BookRecord.self,
        WordLookupRecord.self,
        TranslationCacheRecord.self,
        TranslationFavoriteRecord.self,
        ReadingBookmarkRecord.self,
        ReadingAnnotationRecord.self,
    ]

    @Model
    final class BookRecord {
        @Attribute(.unique) var id: UUID
        var publicationIdentifier: String?
        var title: String
        var author: String
        var language: String?
        var sourceFormat: String = BookFormat.epub.rawValue
        var localFileName: String
        var coverFileName: String?
        @Attribute(.unique) var fileFingerprint: String
        var importedAt: Date
        var lastOpenedAt: Date?
        var lastReadLocatorJSON: String?
        var lastReadProgress: Double = 0
        var totalReadingSeconds: Double = 0
        var category: String = ""
        var series: String = ""
        var tags: [String] = []
        var readerFontSize: Double = 1.0
        var readerTheme: String = "light"
        var readerScrollEnabled: Bool = false
        var readerFontFamily: String = "serif"
        var readerLineHeight: Double = 1.4
        var readerParagraphSpacing: Double = 0.0
        var readerPageMargins: Double = 1.0
        var readerCustomBackgroundHex: String = ""
        var readerCustomSelectionColorHex: String = ""
        var readerSpeechRate: Double = 1.0
        var readerTextOrientation: String = ReaderTextOrientationChoice.publication.rawValue
        var readerPDFPaperModeEnabled: Bool = false
        var readerDetectedPublicationLayout: String = ""
        init() {
            id = UUID()
            title = ""
            author = ""
            localFileName = ""
            fileFingerprint = ""
            importedAt = Date()
        }
    }

    @Model
    final class WordLookupRecord {
        @Attribute(.unique) var id: UUID
        @Attribute(.unique) var lookupKey: String
        var surfaceForm: String
        var lemma: String?
        var reading: String?
        var languageRawValue: String
        var partOfSpeech: String?
        var definitionsData: Data
        var inflectionNote: String?
        var examplesData: Data = Data("[]".utf8)
        var usageNote: String?
        var aiAnalysis: String?
        var aiProviderIdentifier: String?
        var sentenceContext: String?
        var sourceBookID: UUID?
        var sourceBookTitle: String?
        var lookupCount: Int
        var createdAt: Date
        var lastLookedUpAt: Date
        var isFavorite: Bool
        var isInHistory: Bool
        init() {
            id = UUID()
            lookupKey = ""
            surfaceForm = ""
            languageRawValue = ""
            definitionsData = Data()
            lookupCount = 0
            createdAt = Date()
            lastLookedUpAt = Date()
            isFavorite = false
            isInHistory = false
        }
    }

    @Model
    final class TranslationCacheRecord {
        @Attribute(.unique) var cacheKey: String
        var sourceText: String
        var translatedText: String
        var sourceLanguageRawValue: String
        var targetLanguageRawValue: String
        var providerIdentifier: String
        var providerVersion: String
        var createdAt: Date
        var lastAccessedAt: Date
        var accessCount: Int
        init() {
            cacheKey = ""
            sourceText = ""
            translatedText = ""
            sourceLanguageRawValue = ""
            targetLanguageRawValue = ""
            providerIdentifier = ""
            providerVersion = ""
            createdAt = Date()
            lastAccessedAt = Date()
            accessCount = 0
        }
    }

    @Model
    final class TranslationFavoriteRecord {
        @Attribute(.unique) var id: UUID
        @Attribute(.unique) var favoriteKey: String
        var sourceText: String
        var translatedText: String
        var sourceLanguageRawValue: String
        var targetLanguageRawValue: String
        var providerIdentifier: String
        var bookID: UUID?
        var bookTitle: String?
        var locatorJSON: String?
        var createdAt: Date
        var updatedAt: Date
        init() {
            id = UUID()
            favoriteKey = ""
            sourceText = ""
            translatedText = ""
            sourceLanguageRawValue = ""
            targetLanguageRawValue = ""
            providerIdentifier = ""
            createdAt = Date()
            updatedAt = Date()
        }
    }

    @Model
    final class ReadingBookmarkRecord {
        @Attribute(.unique) var id: UUID
        @Attribute(.unique) var bookmarkKey: String
        var bookID: UUID
        var bookTitle: String
        var locatorJSON: String
        var chapterTitle: String
        var excerpt: String?
        var progress: Double
        var createdAt: Date
        init() {
            id = UUID()
            bookmarkKey = ""
            bookID = UUID()
            bookTitle = ""
            locatorJSON = ""
            chapterTitle = ""
            progress = 0
            createdAt = Date()
        }
    }

    @Model
    final class ReadingAnnotationRecord {
        @Attribute(.unique) var id: UUID
        @Attribute(.unique) var annotationKey: String
        var bookID: UUID
        var bookTitle: String
        var locatorJSON: String
        var anchorJSON: String?
        var selectedText: String
        var noteText: String
        var colorRawValue: String
        var chapterTitle: String
        var progress: Double
        var createdAt: Date
        var updatedAt: Date
        init() {
            id = UUID()
            annotationKey = ""
            bookID = UUID()
            bookTitle = ""
            locatorJSON = ""
            selectedText = ""
            noteText = ""
            colorRawValue = ""
            chapterTitle = ""
            progress = 0
            createdAt = Date()
            updatedAt = Date()
        }
    }
}

// Frozen persisted properties of the 2.6.1 schema (2.0.0 through 2.6.1). Keep these
// unchanged: 2.7.0 added WordEncounterRecord and new TranslationFavoriteRecord
// fields in version 3, and the store written by 2.6.1 must migrate from here.
enum JerreaderSchemaV2: VersionedSchema {
    static let versionIdentifier = Schema.Version(2, 0, 0)
    static let models: [any PersistentModel.Type] = [
        BookRecord.self,
        WordLookupRecord.self,
        TranslationCacheRecord.self,
        TranslationFavoriteRecord.self,
        ReadingBookmarkRecord.self,
        ReadingAnnotationRecord.self,
        GrammarNoteRecord.self,
    ]

    @Model
    final class BookRecord {
        @Attribute(.unique) var id: UUID
        var publicationIdentifier: String?
        var title: String
        var author: String
        var language: String?
        var sourceFormat: String = BookFormat.epub.rawValue
        var localFileName: String
        var coverFileName: String?
        @Attribute(.unique) var fileFingerprint: String
        var importedAt: Date
        var lastOpenedAt: Date?
        var lastReadLocatorJSON: String?
        var lastReadProgress: Double = 0
        var activityData: Data?
        var totalReadingSeconds: Double = 0
        var category: String = ""
        var series: String = ""
        var tags: [String] = []
        var readerFontSize: Double = 1.0
        var readerTheme: String = "light"
        var readerScrollEnabled: Bool = false
        var readerFontFamily: String = "serif"
        var readerLineHeight: Double = 1.4
        var readerParagraphSpacing: Double = 0.0
        var readerPageMargins: Double = 1.0
        var readerCustomBackgroundHex: String = ""
        var readerCustomSelectionColorHex: String = ""
        var readerSpeechRate: Double = 1.0
        var readerTextOrientation: String = ReaderTextOrientationChoice.publication.rawValue
        var readerPDFPaperModeEnabled: Bool = false
        var readerDetectedPublicationLayout: String = ""
        init() {
            id = UUID()
            title = ""
            author = ""
            localFileName = ""
            fileFingerprint = ""
            importedAt = Date()
        }
    }

    @Model
    final class WordLookupRecord {
        @Attribute(.unique) var id: UUID
        @Attribute(.unique) var lookupKey: String
        var surfaceForm: String
        var lemma: String?
        var reading: String?
        var languageRawValue: String
        var partOfSpeech: String?
        var definitionsData: Data
        var inflectionNote: String?
        var examplesData: Data = Data("[]".utf8)
        var usageNote: String?
        var aiAnalysis: String?
        var aiProviderIdentifier: String?
        var sentenceContext: String?
        var sourceBookID: UUID?
        var sourceBookTitle: String?
        var lookupCount: Int
        var createdAt: Date
        var lastLookedUpAt: Date
        var isFavorite: Bool
        var isInHistory: Bool
        var reviewData: Data?
        init() {
            id = UUID()
            lookupKey = ""
            surfaceForm = ""
            languageRawValue = ""
            definitionsData = Data()
            lookupCount = 0
            createdAt = Date()
            lastLookedUpAt = Date()
            isFavorite = false
            isInHistory = false
        }
    }

    @Model
    final class TranslationCacheRecord {
        @Attribute(.unique) var cacheKey: String
        var sourceText: String
        var translatedText: String
        var sourceLanguageRawValue: String
        var targetLanguageRawValue: String
        var providerIdentifier: String
        var providerVersion: String
        var createdAt: Date
        var lastAccessedAt: Date
        var accessCount: Int
        init() {
            cacheKey = ""
            sourceText = ""
            translatedText = ""
            sourceLanguageRawValue = ""
            targetLanguageRawValue = ""
            providerIdentifier = ""
            providerVersion = ""
            createdAt = Date()
            lastAccessedAt = Date()
            accessCount = 0
        }
    }

    @Model
    final class TranslationFavoriteRecord {
        @Attribute(.unique) var id: UUID
        @Attribute(.unique) var favoriteKey: String
        var sourceText: String
        var translatedText: String
        var sourceLanguageRawValue: String
        var targetLanguageRawValue: String
        var providerIdentifier: String
        var bookID: UUID?
        var bookTitle: String?
        var locatorJSON: String?
        var createdAt: Date
        var updatedAt: Date
        var practiceData: Data?
        init() {
            id = UUID()
            favoriteKey = ""
            sourceText = ""
            translatedText = ""
            sourceLanguageRawValue = ""
            targetLanguageRawValue = ""
            providerIdentifier = ""
            createdAt = Date()
            updatedAt = Date()
        }
    }

    @Model
    final class ReadingBookmarkRecord {
        @Attribute(.unique) var id: UUID
        @Attribute(.unique) var bookmarkKey: String
        var bookID: UUID
        var bookTitle: String
        var locatorJSON: String
        var chapterTitle: String
        var excerpt: String?
        var progress: Double
        var createdAt: Date
        init() {
            id = UUID()
            bookmarkKey = ""
            bookID = UUID()
            bookTitle = ""
            locatorJSON = ""
            chapterTitle = ""
            progress = 0
            createdAt = Date()
        }
    }

    @Model
    final class ReadingAnnotationRecord {
        @Attribute(.unique) var id: UUID
        @Attribute(.unique) var annotationKey: String
        var bookID: UUID
        var bookTitle: String
        var locatorJSON: String
        var anchorJSON: String?
        var selectedText: String
        var noteText: String
        var colorRawValue: String
        var chapterTitle: String
        var progress: Double
        var createdAt: Date
        var updatedAt: Date
        init() {
            id = UUID()
            annotationKey = ""
            bookID = UUID()
            bookTitle = ""
            locatorJSON = ""
            selectedText = ""
            noteText = ""
            colorRawValue = ""
            chapterTitle = ""
            progress = 0
            createdAt = Date()
            updatedAt = Date()
        }
    }
    @Model
    final class GrammarNoteRecord {
        @Attribute(.unique) var id: UUID
        var title: String
        var sentence: String
        var explanation: String
        var language: String
        var tags: String
        var bookID: UUID?
        var bookTitle: String?
        var locatorJSON: String?
        var updatedAt: Date
        init() {
            id = UUID()
            title = ""
            sentence = ""
            explanation = ""
            language = ""
            tags = ""
            updatedAt = Date()
        }
    }
}

// The model types as of 2.7.0 (2.9.0 changed none of these, so V3 and V4 name
// the same live types; V4 is V3 and the two usage tables).
enum JerreaderSchemaV3: VersionedSchema {
    static let versionIdentifier = Schema.Version(3, 0, 0)
    static let models: [any PersistentModel.Type] = [
        BookRecord.self,
        WordLookupRecord.self,
        TranslationCacheRecord.self,
        TranslationFavoriteRecord.self,
        ReadingBookmarkRecord.self,
        ReadingAnnotationRecord.self,
        GrammarNoteRecord.self,
        WordEncounterRecord.self,
    ]
}

// The live model types, as of 2.9.0: V3 and the AI usage tables (day totals
// and the last 30 days of requests). Not in the backup.
enum JerreaderSchemaV4: VersionedSchema {
    static let versionIdentifier = Schema.Version(4, 0, 0)
    static let models: [any PersistentModel.Type] = [
        BookRecord.self,
        WordLookupRecord.self,
        TranslationCacheRecord.self,
        TranslationFavoriteRecord.self,
        ReadingBookmarkRecord.self,
        ReadingAnnotationRecord.self,
        GrammarNoteRecord.self,
        WordEncounterRecord.self,
        AIUsageDayRecord.self,
        AIUsageDetailRecord.self,
    ]
}

// 2.10.0 (R3): V4 and the nine tables of the learning features (read
// sentences, organized items and their sources, grammar levels, quizzes,
// FSRS states, the task queue). Only tables were added, so V4 still names the
// same live types and needed no frozen copy. Spec: notes R3-schema.md.
enum JerreaderSchemaV5: VersionedSchema {
    static let versionIdentifier = Schema.Version(5, 0, 0)
    static let models: [any PersistentModel.Type] = JerreaderSchemaV4.models + [
        ReadSentenceRecord.self,
        LearningItemRecord.self,
        LearningItemSourceRecord.self,
        GrammarLevelCacheRecord.self,
        QuizSetRecord.self,
        QuizQuestionRecord.self,
        QuizAnswerRecord.self,
        FSRSStateRecord.self,
        LearningTaskRecord.self,
    ]
}

// Keep V1...V5 and all their @Model types frozen. These tables carry only new state.
@Model
final class LearningReceipt {
    @Attribute(.unique) var key: String
    var applied: Int
    var pending: Int
    init(key: String, applied: Int = 0, pending: Int = 0) {
        self.key = key
        self.applied = applied
        self.pending = pending
    }
}

@Model
final class LearningLink {
    @Attribute(.unique) var key: String
    var value: String
    init(_ key: String, _ value: String) {
        self.key = key
        self.value = value
    }
}

enum JerreaderSchemaV6: VersionedSchema {
    static let versionIdentifier = Schema.Version(6, 0, 0)
    static let models: [any PersistentModel.Type] = JerreaderSchemaV5.models + [
        LearningReceipt.self, LearningLink.self
    ]
}

enum JerreaderSchemaV7: VersionedSchema {
    static let versionIdentifier = Schema.Version(7, 0, 0)
    static let models: [any PersistentModel.Type] = JerreaderSchemaV6.models + [
        AIUsageEventSupplement.self, AIUsageDaySupplement.self
    ]
}

enum JerreaderMigrationPlan: SchemaMigrationPlan {
    static let schemas: [any VersionedSchema.Type] = [
        JerreaderSchemaV1.self, JerreaderSchemaV2.self, JerreaderSchemaV3.self, JerreaderSchemaV4.self,
        JerreaderSchemaV5.self, JerreaderSchemaV6.self, JerreaderSchemaV7.self,
    ]
    static let stages: [MigrationStage] = [
        .lightweight(fromVersion: JerreaderSchemaV1.self, toVersion: JerreaderSchemaV2.self),
        .lightweight(fromVersion: JerreaderSchemaV2.self, toVersion: JerreaderSchemaV3.self),
        .lightweight(fromVersion: JerreaderSchemaV3.self, toVersion: JerreaderSchemaV4.self),
        .lightweight(fromVersion: JerreaderSchemaV4.self, toVersion: JerreaderSchemaV5.self),
        .lightweight(fromVersion: JerreaderSchemaV5.self, toVersion: JerreaderSchemaV6.self),
        .lightweight(fromVersion: JerreaderSchemaV6.self, toVersion: JerreaderSchemaV7.self),
    ]
}
