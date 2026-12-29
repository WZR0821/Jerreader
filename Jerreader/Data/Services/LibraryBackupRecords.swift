import Foundation
@preconcurrency import ReadiumShared
import SwiftData

// MARK: - Backup scope

enum LibraryBackupScope: String, CaseIterable, Codable, Identifiable, Sendable {
    case library
    case reading
    case learning
    case settings

    var id: Self { self }

    var title: String {
        switch self {
        case .library: return "书籍与封面"
        case .reading: return "进度、书签与批注"
        case .learning: return "学习记录与练习"
        case .settings: return "阅读与翻译偏好"
        }
    }

    var detail: String {
        switch self {
        case .library: return "包含书架元数据和实际 EPUB、PDF、DOCX/TXT 转换副本。"
        case .reading: return "包含每本书的阅读位置、排版、时长、书签和批注。"
        case .learning: return "包含生词、复习进度、原句练习卡、语法知识库和译文收藏。"
        case .settings: return "包含非敏感的全局阅读与翻译设置，不包含 API Key。"
        }
    }
}

struct LibraryBackupOptions: Equatable, Codable, Sendable {
    var scopes: Set<LibraryBackupScope>

    static let full = LibraryBackupOptions(
        scopes: Set(LibraryBackupScope.allCases)
    )

    init(scopes: Set<LibraryBackupScope>) {
        self.scopes = scopes
    }

    func includes(_ scope: LibraryBackupScope) -> Bool {
        scopes.contains(scope)
    }
}

// MARK: - Archive payload

struct BackupManifest: Codable, Sendable {
    var version: Int
    var createdAt: Date
    var appVersion: String
    var appBuild: String?
    var summary: LibraryBackupSummary
    /// Missing in v1 archives, which always represented a full backup.
    var scopes: [LibraryBackupScope]?
    /// The backup regimen this archive was produced under. Written into every
    /// archive regardless of the selected scopes, because a reinstall needs it
    /// even when the user chose not to carry reading preferences across.
    /// Absent in archives written before this existed.
    var profile: LibraryBackupProfile?

    var resolvedScopes: Set<LibraryBackupScope> {
        guard let scopes else {
            return LibraryBackupOptions.full.scopes
        }
        return Set(scopes)
    }
}

struct BackupRecords: Codable, Sendable {
    var books: [BackupBook] = []
    var bookmarks: [BackupBookmark] = []
    var annotations: [BackupAnnotation] = []
    var favorites: [BackupFavorite] = []
    var words: [BackupWord] = []
    var grammarNotes: [GrammarNoteDraft]? = nil
    /// 2.7.0: where words were met. Absent in older archives.
    var encounters: [BackupEncounter]? = nil
    // 2.10.0 (R3): the learning features' tables, notes R3-schema.md section 12.
    // Absent in older archives.
    var readSentences: [BackupReadSentence]? = nil
    var learningItems: [BackupLearningItem]? = nil
    var learningItemSources: [BackupLearningItemSource]? = nil
    var grammarLevels: [BackupGrammarLevel]? = nil
    var quizSets: [BackupQuizSet]? = nil
    var quizQuestions: [BackupQuizQuestion]? = nil
    var quizAnswers: [BackupQuizAnswer]? = nil
    var fsrsStates: [BackupFSRSState]? = nil
    var scheduleLinks: [BackupScheduleLink]? = nil
    var cardNotes: [PersonalCardNote]? = nil

    var learningFoundation: BackupLearningFoundation {
        get {
            BackupLearningFoundation(
                readSentences: readSentences, learningItems: learningItems,
                learningItemSources: learningItemSources, grammarLevels: grammarLevels,
                quizSets: quizSets, quizQuestions: quizQuestions, quizAnswers: quizAnswers,
                fsrsStates: fsrsStates, scheduleLinks: scheduleLinks, cardNotes: cardNotes
            )
        }
        set {
            readSentences = newValue.readSentences
            learningItems = newValue.learningItems
            learningItemSources = newValue.learningItemSources
            grammarLevels = newValue.grammarLevels
            quizSets = newValue.quizSets
            quizQuestions = newValue.quizQuestions
            quizAnswers = newValue.quizAnswers
            fsrsStates = newValue.fsrsStates
            scheduleLinks = newValue.scheduleLinks
            cardNotes = newValue.cardNotes
        }
    }

    /// 2.10.0: what 截图成册 and 拍照扫描 kept for the comics they made (their
    /// pages' fingerprints, bands, source), so a restored comic can still be
    /// added to. Absent in older archives, and ignored by older builds.
    var screenshotComics: [BackupScreenshotComic]? = nil
}

/// One screenshot or photo comic's kept record (`ScreenshotComicRecord`),
/// found again on restore by the book's fingerprint.
struct BackupScreenshotComic: Codable, Sendable {
    var bookID: UUID
    var fingerprint: String
    var record: ScreenshotComicRecord
}

/// A UserDefaults value restricted to the property-list types the reader uses.
enum BackupDefaultValue: Codable, Equatable, Sendable {
    case bool(Bool)
    case double(Double)
    case integer(Int)
    case string(String)
    case strings([String])

    init?(_ value: Any) {
        if let number = value as? NSNumber {
            if CFGetTypeID(number) == CFBooleanGetTypeID() {
                self = .bool(number.boolValue)
            } else {
                let type = String(cString: number.objCType)
                self = type == "f" || type == "d"
                    ? .double(number.doubleValue)
                    : .integer(number.intValue)
            }
            return
        }
        switch value {
        case let value as String: self = .string(value)
        case let value as [String]: self = .strings(value)
        default: return nil
        }
    }

    var rawValue: Any {
        switch self {
        case let .bool(value): return value
        case let .double(value): return value
        case let .integer(value): return value
        case let .string(value): return value
        case let .strings(value): return value
        }
    }
}

struct BackupBook: Codable, Sendable {
    var activityData: Data? = nil
    var id: UUID
    var publicationIdentifier: String?
    var title: String
    var author: String
    var language: String?
    var sourceFormat: String
    var localFileName: String
    var coverFileName: String?
    var fileFingerprint: String
    var importedAt: Date
    var lastOpenedAt: Date?
    var lastReadLocatorJSON: String?
    var lastReadProgress: Double
    var totalReadingSeconds: Double
    var category: String
    var series: String
    var tags: [String]
    var readerFontSize: Double
    var readerTheme: String
    var readerScrollEnabled: Bool
    var readerFontFamily: String
    var readerLineHeight: Double
    var readerParagraphSpacing: Double
    var readerPageMargins: Double
    var readerCustomBackgroundHex: String
    /// Optional for compatibility with v1/v2 backups created before custom
    /// selection colors were introduced.
    var readerCustomSelectionColorHex: String?
    var readerSpeechRate: Double
    var readerTextOrientation: String
    /// Optional so archives created before PDF paper mode remain decodable.
    var readerPDFPaperModeEnabled: Bool?
    var readerDetectedPublicationLayout: String
    /// Added in archive v2. The stored publication can differ from
    /// `fileFingerprint` for DOCX/TXT, because those formats are converted to
    /// EPUB after the incoming source is fingerprinted.
    var archivedFileSHA256: String?
    var archivedFileSize: Int64?
    var archivedCoverSHA256: String?
    var archivedCoverSize: Int64?
}

struct BackupBookmark: Codable, Sendable {
    var id: UUID
    var bookmarkKey: String
    var bookID: UUID
    var bookTitle: String
    var locatorJSON: String
    var chapterTitle: String
    var excerpt: String?
    var progress: Double
    var createdAt: Date
}

struct BackupAnnotation: Codable, Sendable {
    var id: UUID
    var annotationKey: String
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
    var noteSourceID: UUID? = nil
}

struct BackupFavorite: Codable, Sendable {
    var practiceData: Data? = nil
    var id: UUID
    var favoriteKey: String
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
    // 2.7.0 (all optional: older archives lack them).
    var reviewData: Data? = nil
    var sourceKindRawValue: String? = nil
    var pageIndex: Int? = nil
    var regionJSON: String? = nil
    var cropFileName: String? = nil
}

struct BackupEncounter: Codable, Sendable {
    var id: UUID
    var lookupKey: String
    var bookID: UUID?
    var bookTitle: String?
    var sourceKindRawValue: String
    var isSoundEffect: Bool
    var sentence: String?
    var translation: String?
    var locatorJSON: String?
    var pageIndex: Int?
    var regionJSON: String?
    var cropFileName: String?
    var firstSeenAt: Date
    var lastSeenAt: Date
    var seenCount: Int
    var surface: String? = nil
    var seenParts: [String: Int]? = nil
    var periods: [[Int64]]? = nil
    var detachedFingerprint: String? = nil
}

struct BackupWord: Codable, Sendable {
    var id: UUID
    var lookupKey: String
    var surfaceForm: String
    var lemma: String?
    var reading: String?
    var languageRawValue: String
    var partOfSpeech: String?
    var definitionsData: Data
    var examplesData: Data
    var inflectionNote: String?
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
    var reviewData: Data? = nil
    // Only confirmed contributions from other periods. The balance belongs to id.
    var lookupParts: [String: Int]? = nil
    var periods: [[Int64]]? = nil
}

private func sourceParts(_ rows: [LearningReceipt], _ kind: String) -> [UUID: [String: Int]] {
    var result: [UUID: [String: Int]] = [:]
    for row in rows where row.applied > 0 && row.key.hasPrefix(kind + ":") {
        let ids = row.key.split(separator: ":")
        if ids.count == 3, let owner = UUID(uuidString: String(ids[1])) {
            result[owner, default: [:]][String(ids[2])] = row.applied
        }
    }
    return result
}

private func confirmedParts(_ parts: [String: Int]?, id: UUID, count: Int) -> [String: Int]? {
    guard let parts, !parts.isEmpty else { return nil }
    var remaining = count
    for (key, value) in parts {
        guard let source = UUID(uuidString: key), source.uuidString == key, source != id,
              value > 0, value < remaining else { return nil }
        remaining -= value
    }
    return parts
}

// MARK: - Snapshot & merge

extension LibraryBackupService {
    /// UserDefaults keys worth carrying across a reinstall. Keychain accounts
    /// are deliberately absent.
    static func exportableDefaultKeys() -> [String] {
        [
            ReadingActivity.enabledKey,
            ReaderAppearanceDefaults.fontPointSizeKey,
            ReaderAppearanceDefaults.themeKey,
            ReaderAppearanceDefaults.readingModeKey,
            ReaderAppearanceDefaults.fontFamilyKey,
            ReaderAppearanceDefaults.lineHeightKey,
            ReaderAppearanceDefaults.paragraphSpacingKey,
            ReaderAppearanceDefaults.pageMarginsKey,
            ReaderAppearanceDefaults.customBackgroundHexKey,
            ReaderAppearanceDefaults.customSelectionColorHexKey,
            ReaderAppearanceDefaults.appliesToExistingBooksKey,
            ReaderAppearanceDefaults.showsProgressKey,
            ReaderInterfaceDefaults.topTransparencyKey,
            ReaderInterfaceDefaults.bottomTransparencyKey,
            ReaderInterfaceDefaults.japaneseFuriganaKey,
            ReaderInterfaceDefaults.immersiveReadingKey,
            ReaderInterfaceDefaults.layoutModeKey,
            ReaderInterfaceDefaults.verticalMarginsKey,
            ReaderInterfaceDefaults.aiActionBarHiddenKey,
            ReaderTextOrientationDefaults.storageKey,
            JerreaderThemePreferences.storageKey,
            JerreaderThemePreferences.appearanceModeKey,
            JerreaderThemePreferences.backdropGlowKey,
        ] + LearningSettings.Keys.all.filter { $0 != LearningSettings.Keys.sentencesConsent && $0 != "learning.autoQuiz" }
            + TranslationSettingsStore.backupDefaultKeys
            + LibraryBackupPolicyStore.backupDefaultKeys
    }

    static func exportableDefaults(
        defaults: UserDefaults = .standard
    ) -> [String: BackupDefaultValue] {
        var result: [String: BackupDefaultValue] = [:]
        for key in exportableDefaultKeys() {
            guard let value = defaults.object(forKey: key),
                  let wrapped = BackupDefaultValue(value)
            else { continue }
            result[key] = wrapped
        }
        return result
    }

    static func restoreDefaults(
        _ values: [String: BackupDefaultValue],
        defaults: UserDefaults = .standard
    ) {
        let allowed = Set(exportableDefaultKeys())
        for (key, value) in values where allowed.contains(key) {
            defaults.set(value.rawValue, forKey: key)
        }
    }

    // Provenance for restored rows only. No schema change, and no link keys in user text.
    @MainActor private static func restoreLinks(_ context: ModelContext) throws -> [String: LearningLink] {
        guard context.container.schema.entities.contains(where: { $0.name == "LearningLink" }) else { return [:] }
        let links = try context.fetch(FetchDescriptor<LearningLink>(predicate: #Predicate { $0.key.starts(with: "restore/") }))
        return Dictionary(links.map { ($0.key, $0) }, uniquingKeysWith: { first, _ in first })
    }

    private static func savedPeriods(_ value: String?) -> [[Int64]]? {
        guard let value else { return nil }
        return try? JSONDecoder().decode([[Int64]].self, from: Data(value.utf8))
    }

    @MainActor
    static func snapshot(
        context: ModelContext,
        options: LibraryBackupOptions,
        screenshotComics: ScreenshotComicStore = .shared
    ) throws -> (records: BackupRecords, summary: LibraryBackupSummary) {
        var records = BackupRecords()
        let links = try restoreLinks(context)
        let needsBookReferences =
            options.includes(.library)
            || options.includes(.reading)
            || options.includes(.learning)
        let books = needsBookReferences
            ? try context.fetch(FetchDescriptor<BookRecord>())
            : []
        records.books = books.map {
            BackupBook(
                activityData: options.includes(.reading) ? $0.activityData : nil,
                id: $0.id,
                publicationIdentifier: $0.publicationIdentifier,
                title: $0.title,
                author: $0.author,
                language: $0.language,
                sourceFormat: $0.sourceFormat,
                localFileName: $0.localFileName,
                coverFileName: $0.coverFileName,
                fileFingerprint: $0.fileFingerprint,
                importedAt: $0.importedAt,
                lastOpenedAt: options.includes(.reading) ? $0.lastOpenedAt : nil,
                lastReadLocatorJSON: options.includes(.reading)
                    ? $0.lastReadLocatorJSON
                    : nil,
                lastReadProgress: options.includes(.reading)
                    ? $0.lastReadProgress
                    : 0,
                totalReadingSeconds: options.includes(.reading)
                    ? $0.totalReadingSeconds
                    : 0,
                category: $0.category,
                series: $0.series,
                tags: $0.tags,
                readerFontSize: options.includes(.reading) ? $0.readerFontSize : 1,
                readerTheme: options.includes(.reading) ? $0.readerTheme : "light",
                readerScrollEnabled: options.includes(.reading)
                    ? $0.readerScrollEnabled
                    : false,
                readerFontFamily: options.includes(.reading)
                    ? $0.readerFontFamily
                    : "serif",
                readerLineHeight: options.includes(.reading)
                    ? $0.readerLineHeight
                    : 1.4,
                readerParagraphSpacing: options.includes(.reading)
                    ? $0.readerParagraphSpacing
                    : 0,
                readerPageMargins: options.includes(.reading)
                    ? $0.readerPageMargins
                    : 1,
                readerCustomBackgroundHex: options.includes(.reading)
                    ? $0.readerCustomBackgroundHex
                    : "",
                readerCustomSelectionColorHex: options.includes(.reading)
                    ? $0.readerCustomSelectionColorHex
                    : "",
                readerSpeechRate: options.includes(.reading) ? $0.readerSpeechRate : 1,
                readerTextOrientation: options.includes(.reading)
                    ? $0.readerTextOrientation
                    : ReaderTextOrientationChoice.publication.rawValue,
                readerPDFPaperModeEnabled: options.includes(.reading)
                    ? $0.readerPDFPaperModeEnabled
                    : false,
                readerDetectedPublicationLayout: options.includes(.reading)
                    ? $0.readerDetectedPublicationLayout
                    : "",
                archivedFileSHA256: nil,
                archivedFileSize: nil,
                archivedCoverSHA256: nil,
                archivedCoverSize: nil
            )
        }

        if options.includes(.library) {
            let kept = books.compactMap { book -> BackupScreenshotComic? in
                guard book.isScreenshotComic, let record = screenshotComics.record(for: book.id) else { return nil }
                return BackupScreenshotComic(bookID: book.id, fingerprint: book.fileFingerprint, record: record)
            }
            records.screenshotComics = kept.isEmpty ? nil : kept
        }

        if options.includes(.reading) {
            records.bookmarks = try context.fetch(
                FetchDescriptor<ReadingBookmarkRecord>()
            ).map {
                BackupBookmark(
                    id: $0.id,
                    bookmarkKey: $0.bookmarkKey,
                    bookID: $0.bookID,
                    bookTitle: $0.bookTitle,
                    locatorJSON: $0.locatorJSON,
                    chapterTitle: $0.chapterTitle,
                    excerpt: $0.excerpt,
                    progress: $0.progress,
                    createdAt: $0.createdAt
                )
            }
            records.annotations = try context.fetch(
                FetchDescriptor<ReadingAnnotationRecord>()
            ).map {
                BackupAnnotation(
                    id: $0.id,
                    annotationKey: $0.annotationKey,
                    bookID: $0.bookID,
                    bookTitle: $0.bookTitle,
                    locatorJSON: $0.locatorJSON,
                    anchorJSON: $0.anchorJSON,
                    selectedText: $0.selectedText,
                    noteText: $0.noteText,
                    colorRawValue: $0.colorRawValue,
                    chapterTitle: $0.chapterTitle,
                    progress: $0.progress,
                    createdAt: $0.createdAt,
                    updatedAt: $0.updatedAt,
                    noteSourceID: links["restore/note/" + $0.id.uuidString].flatMap { UUID(uuidString: $0.value) }
                )
            }
        }

        if options.includes(.learning) {
            records.grammarNotes = try context.fetch(FetchDescriptor<GrammarNoteRecord>()).map(\.draft)
            records.favorites = try context.fetch(
                FetchDescriptor<TranslationFavoriteRecord>()
            ).map {
                BackupFavorite(
                    practiceData: $0.practiceData,
                    id: $0.id,
                    favoriteKey: $0.favoriteKey,
                    sourceText: $0.sourceText,
                    translatedText: $0.translatedText,
                    sourceLanguageRawValue: $0.sourceLanguageRawValue,
                    targetLanguageRawValue: $0.targetLanguageRawValue,
                    providerIdentifier: $0.providerIdentifier,
                    bookID: $0.bookID,
                    bookTitle: $0.bookTitle,
                    locatorJSON: $0.locatorJSON,
                    createdAt: $0.createdAt,
                    updatedAt: $0.updatedAt,
                    reviewData: $0.reviewData,
                    sourceKindRawValue: $0.sourceKindRawValue,
                    pageIndex: $0.pageIndex,
                    regionJSON: $0.regionJSON,
                    cropFileName: $0.cropFileName
                )
            }
            let receipts = context.container.schema.entities.contains(where: { $0.name == "LearningReceipt" })
                ? try context.fetch(FetchDescriptor<LearningReceipt>()) : []
            let seen = sourceParts(receipts, "encounter")
            records.encounters = try context.fetch(FetchDescriptor<WordEncounterRecord>()).map {
                BackupEncounter(
                    id: $0.id,
                    lookupKey: $0.lookupKey,
                    bookID: $0.bookID,
                    bookTitle: $0.bookTitle,
                    sourceKindRawValue: $0.sourceKindRawValue,
                    isSoundEffect: $0.isSoundEffect,
                    sentence: $0.sentence,
                    translation: $0.translation,
                    locatorJSON: $0.locatorJSON,
                    pageIndex: $0.pageIndex,
                    regionJSON: $0.regionJSON,
                    cropFileName: $0.cropFileName,
                    firstSeenAt: $0.firstSeenAt,
                    lastSeenAt: $0.lastSeenAt,
                    seenCount: $0.seenCount,
                    surface: $0.surface,
                    seenParts: confirmedParts(seen[$0.id], id: $0.id, count: $0.seenCount),
                    periods: savedPeriods(links["restore/encounter/" + $0.id.uuidString]?.value),
                    detachedFingerprint: $0.bookID == nil ? links["restore/book/" + $0.id.uuidString]?.value : nil
                )
            }
            let parts = sourceParts(receipts, "lookup")
            records.words = try context.fetch(
                FetchDescriptor<WordLookupRecord>()
            ).filter { !$0.lookupKey.hasPrefix("demo|") }.map {
                BackupWord(
                    id: $0.id,
                    lookupKey: $0.lookupKey,
                    surfaceForm: $0.surfaceForm,
                    lemma: $0.lemma,
                    reading: $0.reading,
                    languageRawValue: $0.languageRawValue,
                    partOfSpeech: $0.partOfSpeech,
                    definitionsData: $0.definitionsData,
                    examplesData: $0.examplesData,
                    inflectionNote: $0.inflectionNote,
                    usageNote: $0.usageNote,
                    aiAnalysis: $0.aiAnalysis,
                    aiProviderIdentifier: $0.aiProviderIdentifier,
                    sentenceContext: $0.sentenceContext,
                    sourceBookID: $0.sourceBookID,
                    sourceBookTitle: $0.sourceBookTitle,
                    lookupCount: $0.lookupCount,
                    createdAt: $0.createdAt,
                    lastLookedUpAt: $0.lastLookedUpAt,
                    isFavorite: $0.isFavorite,
                    isInHistory: $0.isInHistory,
                    reviewData: $0.reviewData,
                    lookupParts: confirmedParts(parts[$0.id], id: $0.id, count: $0.lookupCount),
                    periods: savedPeriods(links["restore/lookup/" + $0.id.uuidString]?.value)
                )
            }
        }

        if options.includes(.learning) {
            let foundation = try LibraryBackupLearningFoundation.export(from: context)
            // Nothing is written when there is nothing: an archive of a user
            // who never used the learning features is the one it always was.
            if !foundation.isEmpty { records.learningFoundation = foundation }
        }

        let summary = LibraryBackupSummary(
            books: options.includes(.library) ? records.books.count : 0,
            bookmarks: records.bookmarks.count,
            annotations: records.annotations.count,
            favorites: records.favorites.count,
            words: records.words.count,
            grammarNotes: records.grammarNotes?.count
        )
        return (records, summary)
    }

    /// Merges validated records and remaps book relationships when a matching
    /// publication already exists under another UUID.
    @MainActor
    static func merge(
        records: BackupRecords,
        scopes: Set<LibraryBackupScope>,
        into context: ModelContext
    ) throws -> LibraryBackupSummary {
        var cropFiles = [CropRestore]()
        let result = try merge(records: records, scopes: scopes, into: context, cropFiles: &cropFiles)
        for crop in cropFiles where crop.local == nil { crop.attach(crop.name) }
        return result
    }

    // Attach the image only to the favorite or encounter that requested it.
    struct CropRestore {
        let name: String
        let local: String?
        let attach: @MainActor (String) -> Void
    }

    @MainActor
    static func merge(
        records: BackupRecords,
        scopes: Set<LibraryBackupScope>,
        into context: ModelContext,
        cropFiles: inout [CropRestore]
    ) throws -> LibraryBackupSummary {
        var restored = LibraryBackupSummary()
        var links = try restoreLinks(context)
        let canLink = context.container.schema.entities.contains(where: { $0.name == "LearningLink" })
        func link(_ key: String, _ value: String) {
            guard canLink else { return }
            if let row = links[key] { row.value = value }
            else {
                let row = LearningLink(key, value)
                links[key] = row
                context.insert(row)
            }
        }
        var existingBooks = try context.fetch(FetchDescriptor<BookRecord>())
        var booksByFingerprint: [String: BookRecord] = [:]
        for book in existingBooks {
            // A legacy database may predate the uniqueness constraint. Keep
            // restore deterministic instead of trapping on duplicate keys.
            if booksByFingerprint[book.fileFingerprint] == nil {
                booksByFingerprint[book.fileFingerprint] = book
            }
        }
        var usedBookIDs = Set(existingBooks.map(\.id))
        var bookIDMap: [UUID: UUID] = [:]
        var bookTitleMap: [UUID: String] = [:]
        var restoredBookIDs = Set<UUID>()

        for book in records.books {
            let record: BookRecord?
            if let existing = booksByFingerprint[book.fileFingerprint] {
                record = existing
            } else if scopes.contains(.library) {
                let id = availableID(book.id, used: &usedBookIDs)
                let created = makeBookRecord(
                    from: book,
                    id: id,
                    includesReading: scopes.contains(.reading)
                )
                context.insert(created)
                existingBooks.append(created)
                booksByFingerprint[book.fileFingerprint] = created
                record = created
                restoredBookIDs.insert(created.id)
            } else {
                record = nil
            }

            guard let record else { continue }
            bookIDMap[book.id] = record.id
            bookTitleMap[book.id] = record.title

            if scopes.contains(.reading) {
                if shouldRestoreReading(from: book, over: record) {
                    applyReading(from: book, to: record)
                    restoredBookIDs.insert(record.id)
                }
                // A newer locator need not carry the whole reading history.
                let current = ReadingActivity.decode(record.activityData)
                var merged = current
                for (day, saved) in ReadingActivity.decode(book.activityData).days {
                    let local = current.days[day] ?? ReadingDay()
                    merged.days[day] = ReadingDay(seconds: max(local.seconds, saved.seconds, 0),
                                                  queries: max(local.queries, saved.queries, 0))
                }
                if merged != current {
                    record.activityData = try JSONEncoder().encode(merged)
                    restoredBookIDs.insert(record.id)
                }
                let daily = merged.days.values.reduce(0.0) { sum, day in
                    day.seconds > 0 && (sum + day.seconds).isFinite ? sum + day.seconds : sum
                }
                let total = max(book.totalReadingSeconds, daily)
                if total > record.totalReadingSeconds {
                    record.totalReadingSeconds = total
                    restoredBookIDs.insert(record.id)
                }
            }
        }
        restored.books = restoredBookIDs.count

        // The reader queries the stored unique key, not just this merge's
        // in-memory index. Migrate legacy keys in the restore transaction.
        // Reserve all occupied keys first so SwiftData never upserts another
        // row over a pre-existing ID (including malformed legacy records).
        let localBookmarks = try context.fetch(FetchDescriptor<ReadingBookmarkRecord>())
        var usedBookmarkIDs = Set(localBookmarks.map(\.id))
        var bookmarkKeys = Set(localBookmarks.map(\.bookmarkKey))
        let mergedBookIDs = Set(bookIDMap.values)
        for mark in localBookmarks where mergedBookIDs.contains(mark.bookID) {
            guard let locator = try? Locator(jsonString: mark.locatorJSON) else { continue }
            let key = ReadingBookmarkStore.key(bookID: mark.bookID, locator: locator)
            if bookmarkKeys.insert(key).inserted { mark.bookmarkKey = key }
        }
        for item in records.bookmarks {
            guard let bookID = bookIDMap[item.bookID],
                  let locator = try? Locator(jsonString: item.locatorJSON)
            else { continue }
            let key = ReadingBookmarkStore.key(bookID: bookID, locator: locator)
            guard bookmarkKeys.insert(key).inserted else { continue }
            context.insert(
                ReadingBookmarkRecord(
                    id: availableID(item.id, used: &usedBookmarkIDs),
                    bookmarkKey: key,
                    bookID: bookID,
                    bookTitle: bookTitleMap[item.bookID] ?? item.bookTitle,
                    locatorJSON: item.locatorJSON,
                    chapterTitle: item.chapterTitle,
                    excerpt: item.excerpt,
                    progress: item.progress,
                    createdAt: item.createdAt
                )
            )
            restored.bookmarks += 1
        }

        let localAnnotations = try context.fetch(FetchDescriptor<ReadingAnnotationRecord>())
        var usedAnnotationIDs = Set(localAnnotations.map(\.id))
        var annotationKeys = Set(localAnnotations.map(\.annotationKey))
        var atSelection: [String: ReadingAnnotationRecord] = [:]
        let annotatedBooks = Set(records.annotations.compactMap { bookIDMap[$0.bookID] })
        for note in localAnnotations where annotatedBooks.contains(note.bookID) {
            let key = ReadingAnnotationStore.key(
                bookID: note.bookID, locatorJSON: note.locatorJSON, selectedText: note.selectedText
            )
            if atSelection[key] == nil || note.annotationKey == key { atSelection[key] = note }
        }
        for item in records.annotations {
            guard let bookID = bookIDMap[item.bookID] else { continue }
            let key = ReadingAnnotationStore.key(
                bookID: bookID,
                locatorJSON: item.locatorJSON,
                selectedText: item.selectedText
            )
            let source = item.noteSourceID ?? item.id
            if let note = atSelection[key] {
                let origin = "restore/note/" + note.id.uuidString
                let owner = links[origin].flatMap { UUID(uuidString: $0.value) } ?? note.id
                let incoming = item.noteText, local = note.noteText
                guard !incoming.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
                let dated = min(note.updatedAt, item.updatedAt).timeIntervalSince1970 > 0
                // Independent annotations may share a selection. Preserve their full text
                // across replay, re-export and later snapshots of the retained ID.
                let divider = "\n\n——\n\n"
                if local.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    note.noteText = incoming
                    note.updatedAt = item.updatedAt
                    if source != owner { link(origin, source.uuidString) }
                } else if owner != source || local.contains(divider) || incoming.contains(divider) {
                    var versions = local.components(separatedBy: divider)
                    for text in incoming.components(separatedBy: divider) where !versions.contains(text) {
                        versions.append(text)
                    }
                    let joined = versions.joined(separator: divider)
                    guard joined != local else { continue }
                    note.noteText = joined
                } else if dated && item.updatedAt > note.updatedAt {
                    note.noteText = incoming
                    note.updatedAt = item.updatedAt
                } else if !dated || item.updatedAt == note.updatedAt {
                    // Keep both versions when their order is unknown. Replaying either must be a no-op.
                    let a = "\n\n" + local + "\n\n", b = "\n\n" + incoming + "\n\n"
                    guard !a.contains(b) else { continue }
                    note.noteText = b.contains(a) ? incoming : local + "\n\n" + incoming
                } else { continue }
                restored.annotations += 1
                continue
            }
            guard annotationKeys.insert(key).inserted else { continue }
            let note = ReadingAnnotationRecord(
                id: availableID(item.id, used: &usedAnnotationIDs),
                annotationKey: key,
                bookID: bookID,
                bookTitle: bookTitleMap[item.bookID] ?? item.bookTitle,
                locatorJSON: item.locatorJSON,
                anchorJSON: item.anchorJSON,
                selectedText: item.selectedText,
                noteText: item.noteText,
                color: ReadingAnnotationColor(rawValue: item.colorRawValue)
                    ?? .yellow,
                chapterTitle: item.chapterTitle,
                progress: item.progress,
                createdAt: item.createdAt,
                updatedAt: item.updatedAt
            )
            context.insert(note)
            if source != note.id { link("restore/note/" + note.id.uuidString, source.uuidString) }
            atSelection[key] = note
            restored.annotations += 1
        }

        if scopes.contains(.learning) {
            let live = Set(existingBooks.map(\.id))
            var moved: [UUID: UUID] = [:]
            for book in records.books {
                guard let target = bookIDMap[book.id],
                      LearningSessionRules.reconnect(book.id.uuidString, target.uuidString, live.contains(book.id),
                        !book.fileFingerprint.isEmpty && booksByFingerprint[book.fileFingerprint]?.id == target) else { continue }
                moved[book.id] = target
            }
            if !moved.isEmpty { try reconnectBooks(moved, in: context) }
        }
        var usedFavoriteIDs = Set(
            try context.fetch(FetchDescriptor<TranslationFavoriteRecord>()).map(\.id)
        )
        let currentFavorites = try context.fetch(FetchDescriptor<TranslationFavoriteRecord>())
        var favoriteKeys = Dictionary(uniqueKeysWithValues: currentFavorites.map { ($0.favoriteKey, $0) })
        var identityMap: [String: String] = [:]
        for row in currentFavorites {
            guard let id = row.bookID, let language = row.sourceLanguage else { continue }
            let identity = TranslationFavoriteStore.identity(id, row.sourceText, language, row.pageIndex)
            identityMap[identity] = row.favoriteKey
        }
        // A reset or a local choice of schedule must also win against an old FSRS snapshot.
        var protectedSchedules = Set<String>()
        func restoredReview(_ key: String, _ local: Data?, _ incoming: Data?) throws -> Data? {
            let merged = try mergedReview(local, incoming, bookIDMap)
            if let local {
                let before = WordReviewState.decode(local)
                let after = WordReviewState.decode(merged)
                if after.dueAt == before.dueAt && after.step == before.step && after.lastScheduledAt == before.lastScheduledAt {
                    protectedSchedules.insert(key)
                }
            }
            return merged
        }
        var favoriteRemap: [String: String] = [:]
        for item in records.favorites {
            guard let source = LanguageCode(rawValue: item.sourceLanguageRawValue),
                  let target = LanguageCode(rawValue: item.targetLanguageRawValue)
            else { continue }

            let mappedBookID = item.bookID.flatMap { bookIDMap[$0] }
            let key: String
            if let mappedBookID {
                let identity = TranslationFavoriteStore.identity(mappedBookID, item.sourceText, source, item.pageIndex)
                let scoped = item.sourceText.count <= 8 && item.pageIndex != nil
                let old = TranslationFavoriteStore.favoriteKey(bookID: mappedBookID, sourceText: item.sourceText,
                                                               sourceLanguage: source, targetLanguage: target)
                key = identityMap[identity] ?? (scoped ? identity : old)
                identityMap[identity] = key
            } else {
                key = item.favoriteKey
            }
            favoriteRemap[item.favoriteKey] = key
            if let current = favoriteKeys[key] {
                if let name = item.cropFileName, LearningMediaStore.isValid(name) {
                    cropFiles.append(CropRestore(name: name, local: current.cropFileName) { current.cropFileName = $0 })
                }
                current.reviewData = try restoredReview("sentence|" + key, current.reviewData, item.reviewData)
                continue
            }
            let favoriteRecord = TranslationFavoriteRecord(
                    id: availableID(item.id, used: &usedFavoriteIDs),
                    favoriteKey: key,
                    sourceText: item.sourceText,
                    translatedText: item.translatedText,
                    sourceLanguage: source,
                    targetLanguage: target,
                    providerIdentifier: item.providerIdentifier,
                    bookID: mappedBookID,
                    bookTitle: item.bookID.flatMap { bookTitleMap[$0] }
                        ?? item.bookTitle,
                    locatorJSON: item.locatorJSON,
                    createdAt: item.createdAt,
                    updatedAt: item.updatedAt
                )
            favoriteRecord.practiceData = item.practiceData
            if let data = item.reviewData {
                favoriteRecord.reviewData = try JSONEncoder().encode(remapped(WordReviewState.decode(data), bookIDMap))
            }
            if let kind = item.sourceKindRawValue, LearningSourceKind(rawValue: kind) != nil {
                favoriteRecord.sourceKindRawValue = kind
            }
            favoriteRecord.pageIndex = item.pageIndex
            favoriteRecord.regionJSON = item.regionJSON
            if let crop = item.cropFileName, LearningMediaStore.isValid(crop) {
                cropFiles.append(CropRestore(name: crop, local: nil) { favoriteRecord.cropFileName = $0 })
            }
            favoriteKeys[key] = favoriteRecord
            context.insert(favoriteRecord)
            restored.favorites += 1
        }

        var receipts: [String: LearningReceipt] = [:]
        if context.container.schema.entities.contains(where: { $0.name == "LearningReceipt" }) {
            for row in try context.fetch(FetchDescriptor<LearningReceipt>()) { receipts[row.key] = row }
        }
        let hasReceipts = context.container.schema.entities.contains(where: { $0.name == "LearningReceipt" })
        var contributions = ["lookup": sourceParts(Array(receipts.values), "lookup"),
                             "encounter": sourceParts(Array(receipts.values), "encounter")]
        func remember(_ parts: [String: Int], under id: UUID, kind: String = "lookup") {
            guard hasReceipts else { return }
            for (source, count) in parts where source != id.uuidString {
                let key = kind + ":" + id.uuidString + ":" + source
                let row = receipts[key] ?? LearningReceipt(key: key)
                if receipts[key] == nil { receipts[key] = row; context.insert(row) }
                row.applied = max(row.applied, count)
                if row.pending <= row.applied { row.pending = 0 }
                contributions[kind, default: [:]][id, default: [:]][source] = row.applied
            }
        }
        // Match the archive's whole-second ISO 8601 resolution.
        func verifiedPeriods(_ raw: [[Int64]]?, _ dates: (Date, Date), _ sources: Int) -> [[Int64]] {
            guard let start = Int64(exactly: dates.0.timeIntervalSince1970.rounded(.down)),
                  let end = Int64(exactly: dates.1.timeIntervalSince1970.rounded(.down)) else { return [] }
            return LearningSessionRules.periods(raw, start, end, sources)
        }
        func keepPeriods(_ key: String, _ raw: [[Int64]]?, _ dates: (Date, Date), _ sources: Int) {
            guard sources > 1, let raw, !raw.isEmpty, verifiedPeriods(raw, dates, sources) == raw,
                  let data = try? JSONEncoder().encode(raw) else { return }
            link("restore/" + key, String(decoding: data, as: UTF8.self))
        }
        // Split the primary count from its receipts before comparing snapshots,
        // even if the primary ID of the incoming aggregate is different.
        func mergeCounts(_ kind: String, owner: UUID, total: Int, source: UUID, count: Int,
                         parts: [String: Int], periods: [[Int64]]?,
                         localDates: (Date, Date), incomingDates: (Date, Date)) -> Int? {
            guard hasReceipts else { return owner == source ? max(total, count) : nil }
            var local = confirmedParts(contributions[kind]?[owner], id: owner, count: total) ?? [:]
            let key = kind + ":" + owner.uuidString + ":" + source.uuidString
            // Older builds only recorded the contributing ID.
            if owner != source, receipts[key] == nil, let old = receipts[kind + ":" + source.uuidString],
               old.applied > 0, old.applied < total - local.values.reduce(0, +) {
                local[source.uuidString] = old.applied
            }
            local[owner.uuidString] = total - local.values.reduce(0, +)
            var archive = parts
            archive[source.uuidString] = count - parts.values.reduce(0, +)
            let periodKey = "restore/" + kind + "/" + owner.uuidString
            let prior = verifiedPeriods(savedPeriods(links[periodKey]?.value), localDates, local.count)
            let incoming = verifiedPeriods(periods, incomingDates, archive.count)
            let union = LearningSessionRules.unionPeriods(prior + incoming)
            // Two canonical lists are disjoint exactly when no intervals coalesced.
            let independent = !prior.isEmpty && !incoming.isEmpty && union.count == prior.count + incoming.count
            let merged = LearningSessionRules.mergeSources(local, archive, independent: independent)
            var sum = 0
            for value in merged.values {
                guard value >= 0, value <= Int.max - sum else { return nil }
                sum += value
            }
            if archive.keys.allSatisfy({ merged[$0] != nil }), merged.count > 1,
               !prior.isEmpty, !incoming.isEmpty, let data = try? JSONEncoder().encode(union) {
                link(periodKey, String(decoding: data, as: UTF8.self))
            }
            remember(merged, under: owner, kind: kind)
            for (id, n) in archive where merged[id] == nil {
                let pendingKey = kind + ":" + owner.uuidString + ":" + id
                let row = receipts[pendingKey] ?? LearningReceipt(key: pendingKey)
                if receipts[pendingKey] == nil { receipts[pendingKey] = row; context.insert(row) }
                row.pending = max(row.pending, n)
            }
            return archive.keys.contains(where: { merged[$0] != nil }) ? sum : nil
        }
        var usedWordIDs = Set(
            try context.fetch(FetchDescriptor<WordLookupRecord>()).map(\.id)
        )
        let wordsByKey = Dictionary(uniqueKeysWithValues: try context.fetch(FetchDescriptor<WordLookupRecord>()).map { ($0.lookupKey, $0) })
        var wordKeys = Set(wordsByKey.keys)
        for item in records.words {
            let incoming = confirmedParts(item.lookupParts, id: item.id, count: item.lookupCount) ?? [:]
            if let current = wordsByKey[item.lookupKey] {
                current.reviewData = try restoredReview("word|" + current.lookupKey, current.reviewData, item.reviewData)
                if item.lookupCount > 0, item.createdAt <= item.lastLookedUpAt,
                   current.id == item.id || (current.isInHistory && item.isInHistory) {
                    if let total = mergeCounts("lookup", owner: current.id, total: current.lookupCount,
                                               source: item.id, count: item.lookupCount, parts: incoming, periods: item.periods,
                                               localDates: (current.createdAt, current.lastLookedUpAt),
                                               incomingDates: (item.createdAt, item.lastLookedUpAt)) {
                        current.lookupCount = total
                        current.createdAt = min(current.createdAt, item.createdAt)
                        current.lastLookedUpAt = max(current.lastLookedUpAt, item.lastLookedUpAt)
                    }
                }
                continue
            }
            guard wordKeys.insert(item.lookupKey).inserted,
                  let language = LanguageCode(rawValue: item.languageRawValue)
            else { continue }
            let sourceBookID = item.sourceBookID.flatMap { bookIDMap[$0] }
            let record = WordLookupRecord(
                id: availableID(item.id, used: &usedWordIDs),
                explanation: WordExplanation(
                    surfaceForm: item.surfaceForm,
                    lemma: item.lemma,
                    reading: item.reading,
                    language: language,
                    partOfSpeech: item.partOfSpeech,
                    definitions: [],
                    inflectionNote: item.inflectionNote,
                    examples: [],
                    usageNote: item.usageNote,
                    sentenceContext: item.sentenceContext
                ),
                sourceBookID: sourceBookID,
                sourceBookTitle: item.sourceBookID.flatMap { bookTitleMap[$0] }
                    ?? item.sourceBookTitle,
                lookupCount: item.lookupCount,
                createdAt: item.createdAt,
                lastLookedUpAt: item.lastLookedUpAt,
                isFavorite: item.isFavorite,
                isInHistory: item.isInHistory
            )
            record.lookupKey = item.lookupKey
            record.definitionsData = item.definitionsData
            record.examplesData = item.examplesData
            if let data = item.reviewData {
                record.reviewData = try JSONEncoder().encode(remapped(WordReviewState.decode(data), bookIDMap))
            }
            record.aiAnalysis = item.aiAnalysis
            record.aiProviderIdentifier = item.aiProviderIdentifier
            context.insert(record)
            remember(incoming, under: record.id)
            keepPeriods("lookup/" + record.id.uuidString, item.periods, (item.createdAt, item.lastLookedUpAt), incoming.count + 1)
            restored.words += 1
        }

        // Where words were met (2.7.0): of words that are here now, under the
        // restored book ids, up to the cap per word.
        var existingEncounters = try context.fetch(FetchDescriptor<WordEncounterRecord>())
        var usedEncounterIDs = Set(existingEncounters.map(\.id))
        var existingEncounterIDs = usedEncounterIDs
        let fingerprints = Dictionary(records.books.map { ($0.id, $0.fileFingerprint) }, uniquingKeysWith: { first, _ in first })
        var detached: [UUID: WordEncounterRecord] = [:]
        var encountersByKey: [String: WordEncounterRecord] = [:]
        var perWord: [String: Int] = [:]
        for existing in existingEncounters {
            if existing.bookID == nil { detached[existing.id] = existing }
            encountersByKey[existing.encounterKey] = existing
            perWord[existing.lookupKey, default: 0] += 1
        }
        existingEncounters = []
        // The keys are worked out again here: the book ids may have changed. Two
        // that now share a key are one place: counts add up, the times span both.
        let newestFirst = (records.encounters ?? []).sorted { $0.lastSeenAt > $1.lastSeenAt }
        for item in newestFirst where wordKeys.contains(item.lookupKey) {
            // Keep missing books distinct without exposing a nonexistent book to the reader.
            let fingerprint = (item.bookID.flatMap { fingerprints[$0] } ?? item.detachedFingerprint)?.trimmedOrNil
            let mappedBookID = item.bookID.flatMap { bookIDMap[$0] } ?? fingerprint.flatMap { booksByFingerprint[$0]?.id }
            let key = WordEncounterRules.key(
                lookupKey: item.lookupKey,
                bookID: mappedBookID?.uuidString ?? fingerprint,
                pageIndex: item.pageIndex,
                sentence: item.sentence
            )
            if let prior = detached[item.id], let fingerprint, let target = mappedBookID,
               booksByFingerprint[fingerprint]?.id == target, encountersByKey[key] == nil,
               prior.lookupKey == item.lookupKey, prior.pageIndex == item.pageIndex,
               WordEncounterRules.key(lookupKey: prior.lookupKey, bookID: target.uuidString,
                                      pageIndex: prior.pageIndex, sentence: prior.sentence) == key {
                // Old versions lost the book ID entirely. Match those only by the original
                // encounter UUID, word, page and sentence and the verified incoming book.
                let saved = links["restore/book/" + item.id.uuidString]?.value
                guard saved == nil || saved == fingerprint else { continue }
                encountersByKey.removeValue(forKey: prior.encounterKey)
                prior.bookID = target
                prior.bookTitle = booksByFingerprint[fingerprint]?.title
                prior.encounterKey = key
                encountersByKey[key] = prior
                detached.removeValue(forKey: item.id)
            }
            let count = max(1, item.seenCount)
            let parts = confirmedParts(item.seenParts, id: item.id, count: count) ?? [:]
            if let same = encountersByKey[key] {
                if let name = item.cropFileName, LearningMediaStore.isValid(name) {
                    cropFiles.append(CropRestore(name: name, local: same.cropFileName) { same.cropFileName = $0 })
                }
                guard same.id == item.id || existingEncounterIDs.insert(item.id).inserted else { continue }
                if let total = mergeCounts("encounter", owner: same.id, total: same.seenCount, source: item.id,
                                           count: count, parts: parts, periods: item.periods,
                                           localDates: (same.firstSeenAt, same.lastSeenAt),
                                           incomingDates: (item.firstSeenAt, item.lastSeenAt)) {
                    same.seenCount = total
                    same.firstSeenAt = min(same.firstSeenAt, item.firstSeenAt)
                    same.lastSeenAt = max(same.lastSeenAt, item.lastSeenAt)
                }
                // A later lookup can fill a missing locator even without another sighting.
                if same.translation?.trimmedOrNil == nil { same.translation = item.translation }
                if same.surface?.trimmedOrNil == nil { same.surface = item.surface }
                if same.locatorJSON?.trimmedOrNil == nil { same.locatorJSON = item.locatorJSON }
                if same.regionJSON?.trimmedOrNil == nil { same.regionJSON = item.regionJSON }
                if same.bookTitle?.trimmedOrNil == nil { same.bookTitle = item.bookTitle }
                if item.isSoundEffect { same.isSoundEffect = true }
                continue
            }
            guard perWord[item.lookupKey, default: 0] < WordEncounterRules.cap,
                  existingEncounterIDs.insert(item.id).inserted else { continue }
            let record = WordEncounterRecord(
                id: availableID(item.id, used: &usedEncounterIDs),
                encounterKey: key,
                lookupKey: item.lookupKey,
                bookID: mappedBookID,
                bookTitle: item.bookID.flatMap { bookTitleMap[$0] } ?? item.bookTitle,
                sourceKind: LearningSourceKind(rawValue: item.sourceKindRawValue) ?? .book,
                isSoundEffect: item.isSoundEffect,
                sentence: item.sentence,
                surface: item.surface,
                translation: item.translation,
                locatorJSON: item.locatorJSON,
                pageIndex: item.pageIndex,
                regionJSON: item.regionJSON,
                cropFileName: nil,
                at: item.firstSeenAt
            )
            record.lastSeenAt = item.lastSeenAt
            record.seenCount = count
            if mappedBookID == nil, let fingerprint { link("restore/book/" + record.id.uuidString, fingerprint) }
            remember(parts, under: record.id, kind: "encounter")
            keepPeriods("encounter/" + record.id.uuidString, item.periods, (item.firstSeenAt, item.lastSeenAt), parts.count + 1)
            if let crop = item.cropFileName, LearningMediaStore.isValid(crop) {
                cropFiles.append(CropRestore(name: crop, local: nil) { record.cropFileName = $0 })
            }
            context.insert(record)
            encountersByKey[key] = record
            perWord[item.lookupKey, default: 0] += 1
        }

        let currentNotes = try context.fetch(FetchDescriptor<GrammarNoteRecord>())
        var noteIDs = Set(currentNotes.map(\.id))
        for var draft in records.grammarNotes ?? [] where draft.isValid && noteIDs.insert(draft.id).inserted {
            draft.bookID = draft.bookID.flatMap { bookIDMap[$0] }
            context.insert(GrammarNoteRecord(draft))
            restored.grammarNotes = (restored.grammarNotes ?? 0) + 1
        }
        // 2.10.0: the learning features' tables, when the archive has them.
        if scopes.contains(.learning), !records.learningFoundation.isEmpty {
            let added = try LibraryBackupLearningFoundation.merge(records.learningFoundation, bookIDMap: bookIDMap, favoriteRemap: favoriteRemap, protectedSchedules: protectedSchedules, into: context)
            if added > 0 { restored.learningRows = added }
            if context.container.schema.entities.contains(where: { $0.name == "LearningLink" }) {
                try LearningUpgrade.reconcileIndependent(in: context)
            }
        }
        return restored
    }

    // Only identified events can extend a populated history. Old overlapping
    // aggregates have no event identity and never inflate the local record.
    @MainActor
    private static func reconnectBooks(_ moved: [UUID: UUID], in context: ModelContext) throws {
        // Only local, orphaned book references move. Keep all other book IDs and card identities.
        func move(_ data: Data?) throws -> Data? {
            guard let data, var state = try? JSONDecoder().decode(WordReviewState.self, from: data),
                  state.history.contains(where: { $0.bookID.flatMap { moved[$0] } != nil }) else { return data }
            state.answers = state.answers.map { answer in
                var next = answer
                if let id = answer.bookID, let target = moved[id] { next.bookID = target }
                return next
            }
            state.priorAnswers = state.priorAnswers?.map { answer in
                var next = answer
                if let id = answer.bookID, let target = moved[id] { next.bookID = target }
                return next
            }
            return try JSONEncoder().encode(state)
        }
        for word in try context.fetch(FetchDescriptor<WordLookupRecord>()) {
            if let id = word.sourceBookID, let target = moved[id] { word.sourceBookID = target }
            if let data = try move(word.reviewData), data != word.reviewData { word.reviewData = data }
        }
        for row in try context.fetch(FetchDescriptor<TranslationFavoriteRecord>()) {
            if let id = row.bookID, let target = moved[id] { row.bookID = target }
            if let data = try move(row.reviewData), data != row.reviewData { row.reviewData = data }
        }
        let places = try context.fetch(FetchDescriptor<WordEncounterRecord>())
        var occupied = Set(places.map(\.encounterKey))
        for place in places {
            guard let id = place.bookID, let target = moved[id] else { continue }
            let key = WordEncounterRules.key(lookupKey: place.lookupKey, bookID: target.uuidString,
                                             pageIndex: place.pageIndex, sentence: place.sentence)
            guard occupied.insert(key).inserted else { continue }
            place.bookID = target
            place.encounterKey = key
        }
        for note in try context.fetch(FetchDescriptor<GrammarNoteRecord>()) {
            if let id = note.bookID, let target = moved[id] { note.bookID = target }
        }
        let models = Set(context.container.schema.entities.map(\.name))
        guard models.contains("ReadSentenceRecord") else { return }
        let lines = try context.fetch(FetchDescriptor<ReadSentenceRecord>())
        var keys = Set(lines.map(\.sentenceKey))
        var changed: [String: String] = [:]
        for line in lines {
            guard let id = line.bookID, let target = moved[id] else { continue }
            let old = line.sentenceKey
            let legacy = ReadSentenceRules.key(bookID: id.uuidString, pageIndex: line.pageIndex, text: line.sourceText)
            let key = old == legacy
                ? ReadSentenceRules.key(bookID: target.uuidString, pageIndex: line.pageIndex, text: line.sourceText)
                : ReadSentenceInput(bookID: target, sourceText: line.sourceText, translatedText: line.translatedText,
                    sourceLanguage: line.sourceLanguage, targetLanguage: line.targetLanguage, providerIdentifier: line.providerIdentifier,
                    locatorJSON: line.locatorJSON, pageIndex: line.pageIndex, regionJSON: line.regionJSON).practiceKey
            guard keys.insert(key).inserted else { continue }
            changed[old] = key
            line.sentenceKey = key
            line.bookID = target
        }
        if !changed.isEmpty {
            for row in try context.fetch(FetchDescriptor<LearningItemSourceRecord>()) {
                guard let key = changed[row.sentenceKey] else { continue }
                row.sentenceKey = key
                row.pairKey = row.itemKey + "|" + key
            }
            for row in try context.fetch(FetchDescriptor<QuizQuestionRecord>()) {
                if let old = row.sentenceKey, let key = changed[old] { row.sentenceKey = key }
            }
            for row in try context.fetch(FetchDescriptor<FSRSStateRecord>()) {
                guard ["direct", "archivedDirect"].contains(row.itemKind), let key = changed[row.itemKey] else { continue }
                row.itemKey = key
                row.stateKey = row.itemKind + "|" + key
            }
        }
        guard models.contains("LearningLink") else { return }
        let links = try context.fetch(FetchDescriptor<LearningLink>())
        var taken = Set(links.map(\.key))
        for link in links {
            if link.key.hasPrefix("legacy:"), let key = changed[String(link.key.dropFirst(7))] {
                if taken.insert("legacy:" + key).inserted { link.key = "legacy:" + key }
            } else if link.key.hasPrefix("returning:") || link.key.hasPrefix("cache:") {
                if let key = changed[link.value] { link.value = key }
            } else if link.key.hasPrefix("paused:") || link.key.hasPrefix("pausedWord:") {
                if let old = Data(base64Encoded: link.value), let next = try move(old), next != old {
                    link.value = next.base64EncodedString()
                }
            } else if link.key.hasPrefix("resume:") {
                let parts = link.key.split(separator: ":")
                guard parts.count == 3, let id = UUID(uuidString: String(parts[1])), let target = moved[id] else { continue }
                let next = "resume:" + target.uuidString + ":" + String(parts[2])
                if taken.insert(next).inserted { link.key = next }
            }
        }
    }

    static func mergedReview(_ local: Data?, _ incoming: Data?, _ map: [UUID: UUID]) throws -> Data? {
        guard let incoming, let decoded = try? JSONDecoder().decode(WordReviewState.self, from: incoming) else { return local }
        let other = remapped(decoded, map)
        guard let local else { return try JSONEncoder().encode(other) }
        guard var state = try? JSONDecoder().decode(WordReviewState.self, from: local) else { return local }
        var ids = Set(state.history.compactMap { $0.eventID ?? $0.quizAnswerID })
        let archived = (other.priorAnswers ?? []).filter {
            guard let id = $0.eventID ?? $0.quizAnswerID else { return false }
            return ids.insert(id).inserted
        }
        if !archived.isEmpty {
            state.priorAnswers = Array(((state.priorAnswers ?? []) + archived).sorted { $0.at < $1.at }.suffix(1000))
        }
        let additions = other.answers.filter {
            guard let id = $0.eventID ?? $0.quizAnswerID else { return false }
            return ids.insert(id).inserted
        }
        guard !additions.isEmpty || !archived.isEmpty else { return local }
        if let latest = additions.last?.at, latest > (state.history.last?.at ?? .distantPast) {
            state.dueAt = other.dueAt
            state.step = other.step
            state.lastScheduledAt = other.lastScheduledAt
        }
        state.answers = Array((state.answers + additions).sorted { $0.at < $1.at }.suffix(1000))
        return try JSONEncoder().encode(state)
    }

    /// A review state whose answers point at the restored books.
    private static func remapped(_ state: WordReviewState, _ bookIDMap: [UUID: UUID]) -> WordReviewState {
        var review = state
        review.priorAnswers = review.priorAnswers?.map { answer in
            var mapped = answer
            mapped.bookID = answer.bookID.flatMap { bookIDMap[$0] }
            return mapped
        }
        review.answers = review.answers.map { answer in
            var mapped = answer
            mapped.bookID = answer.bookID.flatMap { bookIDMap[$0] }
            return mapped
        }
        return review
    }

    private static func makeBookRecord(
        from book: BackupBook,
        id: UUID,
        includesReading: Bool
    ) -> BookRecord {
        let record = BookRecord(
            id: id,
            publicationIdentifier: book.publicationIdentifier,
            title: book.title,
            author: book.author,
            language: book.language,
            sourceFormat: book.sourceFormat,
            localFileName: book.localFileName,
            coverFileName: book.coverFileName,
            fileFingerprint: book.fileFingerprint,
            importedAt: book.importedAt,
            lastOpenedAt: includesReading ? book.lastOpenedAt : nil,
            lastReadLocatorJSON: includesReading ? book.lastReadLocatorJSON : nil,
            lastReadProgress: includesReading ? book.lastReadProgress : 0,
            totalReadingSeconds: includesReading ? book.totalReadingSeconds : 0,
            category: book.category,
            series: book.series,
            tags: book.tags,
            readerFontSize: includesReading ? book.readerFontSize : 1,
            readerTheme: includesReading ? book.readerTheme : "light",
            readerScrollEnabled: includesReading
                ? book.readerScrollEnabled
                : false,
            readerFontFamily: includesReading ? book.readerFontFamily : "serif",
            readerLineHeight: includesReading ? book.readerLineHeight : 1.4,
            readerParagraphSpacing: includesReading
                ? book.readerParagraphSpacing
                : 0,
            readerPageMargins: includesReading ? book.readerPageMargins : 1,
            readerCustomBackgroundHex: includesReading
                ? book.readerCustomBackgroundHex
                : "",
            readerCustomSelectionColorHex: includesReading
                ? (book.readerCustomSelectionColorHex ?? "")
                : "",
            readerSpeechRate: includesReading ? book.readerSpeechRate : 1,
            readerTextOrientation: includesReading
                ? book.readerTextOrientation
                : ReaderTextOrientationChoice.publication.rawValue,
            readerPDFPaperModeEnabled: includesReading
                ? (book.readerPDFPaperModeEnabled ?? false)
                : false,
            readerDetectedPublicationLayout: includesReading
                ? book.readerDetectedPublicationLayout
                : ""
        )
        record.activityData = includesReading ? book.activityData : nil
        return record
    }

    private static func shouldRestoreReading(
        from backup: BackupBook,
        over current: BookRecord
    ) -> Bool {
        guard backup.lastReadLocatorJSON != nil else {
            return current.lastReadLocatorJSON == nil && backup.totalReadingSeconds > current.totalReadingSeconds &&
                (backup.lastOpenedAt ?? .distantPast) >= (current.lastOpenedAt ?? .distantPast)
        }
        let backupDate = backup.lastOpenedAt ?? backup.importedAt
        let currentDate = current.lastOpenedAt ?? .distantPast
        return current.lastReadLocatorJSON == nil || backupDate > currentDate
    }

    private static func applyReading(
        from book: BackupBook,
        to record: BookRecord
    ) {
        record.lastOpenedAt = book.lastOpenedAt
        record.lastReadLocatorJSON = book.lastReadLocatorJSON
        record.lastReadProgress = min(max(book.lastReadProgress, 0), 1)
        record.readerFontSize = book.readerFontSize
        record.readerTheme = book.readerTheme
        record.readerScrollEnabled = book.readerScrollEnabled
        record.readerFontFamily = book.readerFontFamily
        record.readerLineHeight = book.readerLineHeight
        record.readerParagraphSpacing = book.readerParagraphSpacing
        record.readerPageMargins = book.readerPageMargins
        record.readerCustomBackgroundHex =
            ReaderCustomBackground.normalizedHex(book.readerCustomBackgroundHex) ?? ""
        record.readerCustomSelectionColorHex =
            ReaderCustomBackground.normalizedHex(
                book.readerCustomSelectionColorHex ?? ""
            ) ?? ""
        record.readerSpeechRate = min(max(book.readerSpeechRate, 0.5), 2)
        record.readerTextOrientation = book.readerTextOrientation
        record.readerPDFPaperModeEnabled =
            book.readerPDFPaperModeEnabled ?? false
        record.readerDetectedPublicationLayout =
            book.readerDetectedPublicationLayout
    }

    private static func availableID(
        _ preferred: UUID,
        used: inout Set<UUID>
    ) -> UUID {
        if used.insert(preferred).inserted {
            return preferred
        }
        var candidate = UUID()
        while !used.insert(candidate).inserted {
            candidate = UUID()
        }
        return candidate
    }
}
