import CryptoKit
import Darwin
import Foundation
@preconcurrency import ReadiumShared
import ReadiumZIPFoundation
import SwiftData
import UIKit
import UniformTypeIdentifiers
import XCTest
@testable import Jerreader

#if DEBUG
private final class RestoreDigestProbe: @unchecked Sendable {
    struct Sample {
        var bytes = 0, chunks = 0, main = 0, responsive = 0, lastBeat = 0
        var start = ProcessInfo.processInfo.systemUptime, last = 0.0
    }
    private var samples: [URL: Sample] = [:]
    private let lock = NSLock()

    func chunk(_ url: URL, _ bytes: Int, _ main: Bool) {
        let index = lock.withLock {
            var sample = samples[url] ?? Sample()
            sample.bytes += bytes
            if sample.lastBeat == sample.chunks && sample.chunks > 0 { sample.responsive += 1 }
            sample.chunks += 1
            sample.main += main ? 1 : 0
            sample.last = ProcessInfo.processInfo.systemUptime
            samples[url] = sample
            return sample.chunks
        }
        // Count a heartbeat only if the main queue ran it before another
        // chunk of this file was hashed. Never block or delay the worker.
        DispatchQueue.main.async {
            self.lock.withLock {
                self.samples[url]?.lastBeat = index
            }
        }
    }

    func snapshot() -> [URL: Sample] { lock.withLock { samples } }
}
#endif

@MainActor
final class LibraryBackupServiceTests: XCTestCase {
    func testAnUnknownStorefrontFallsBackButAMissingPreferenceKeepsTheCurrentTheme() {
        let target = isolatedDefaults()
        defer { clear(target) }
        let key = JerreaderThemePreferences.storageKey
        XCTAssertEqual(JerreaderThemePreferences.current(defaults: target), .native)
        LibraryBackupService.restoreDefaults([key: .string("native")], defaults: target)
        XCTAssertEqual(target.string(forKey: key), "native")
        target.set("amber", forKey: key)
        LibraryBackupService.restoreDefaults([:], defaults: target)
        XCTAssertEqual(JerreaderThemePreferences.current(defaults: target), .amber)
        LibraryBackupService.restoreDefaults([key: .string("future-theme")], defaults: target)
        XCTAssertEqual(JerreaderThemePreferences.current(defaults: target), .native)
    }

    func testVersion1UpgradePreservesFavoritesAndAddsEmptyLearningState() throws {
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent("migration.store")
        let wordID = UUID()
        do {
            let schema = Schema(versionedSchema: JerreaderSchemaV1.self)
            let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, url: url)])
            let old = JerreaderSchemaV1.WordLookupRecord()
            old.id = wordID; old.lookupKey = "ja|猫"; old.surfaceForm = "猫"
            old.languageRawValue = "ja"; old.isFavorite = true; old.isInHistory = true
            old.definitionsData = Data("[\"猫\"]".utf8)
            container.mainContext.insert(old)
            try container.mainContext.save()
        }
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        let upgraded = try ModelContainer(for: schema, migrationPlan: JerreaderMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, url: url)])
        let word = try XCTUnwrap(upgraded.mainContext.fetch(FetchDescriptor<WordLookupRecord>()).first)
        XCTAssertEqual(word.id, wordID)
        XCTAssertTrue(word.isFavorite)
        XCTAssertEqual(word.definitions, ["猫"])
        XCTAssertNil(word.reviewData)
        XCTAssertTrue(try upgraded.mainContext.fetch(FetchDescriptor<GrammarNoteRecord>()).isEmpty)
    }

    func testNewLearningFieldsRoundTripAndOldBackupDefaults() throws {
        let source = try makeContainer()
        let book = BookRecord(title: "来源", author: "作者", localFileName: "source.epub", fileFingerprint: "feature-round-trip")
        book.activityData = try JSONEncoder().encode(ReadingActivity(days: ["2026-09-07": ReadingDay(seconds: 600, queries: 2)]))
        source.mainContext.insert(book)
        let word = WordLookupRecord(explanation: WordExplanation(surfaceForm: "cat", lemma: nil, reading: nil,
            language: .english, partOfSpeech: nil, definitions: ["猫"], usageNote: nil, sentenceContext: "The cat slept."),
            sourceBookID: book.id, isFavorite: true)
        var review = WordReviewState(); review.grade(.known, at: Date(), bookID: book.id)
        word.reviewData = try JSONEncoder().encode(review)
        source.mainContext.insert(word)
        let favorite = TranslationFavoriteRecord(favoriteKey: "practice", sourceText: "The cat slept.", translatedText: "猫睡了。",
            sourceLanguage: .english, targetLanguage: .simplifiedChinese, providerIdentifier: "mock", bookID: book.id,
            bookTitle: book.title, locatorJSON: nil)
        favorite.practiceData = try JSONEncoder().encode(SentencePractice(answer: "cat", prompt: "The ____ slept."))
        source.mainContext.insert(favorite)
        source.mainContext.insert(GrammarNoteRecord(GrammarNoteDraft(title: "过去时", sentence: "The cat slept.",
            explanation: "slept 是过去式。", language: "en", tags: "时态", bookID: book.id, bookTitle: book.title)))
        try source.mainContext.save()
        let snapshot = try LibraryBackupService.snapshot(context: source.mainContext, options: .full)
        let data = try JSONEncoder().encode(snapshot.records)
        let restoredRecords = try JSONDecoder().decode(BackupRecords.self, from: data)
        let target = try makeContainer()
        _ = try LibraryBackupService.merge(records: restoredRecords, scopes: LibraryBackupOptions.full.scopes, into: target.mainContext)
        try target.mainContext.save()
        XCTAssertEqual(WordReviewState.decode(try target.mainContext.fetch(FetchDescriptor<WordLookupRecord>()).first?.reviewData), review)
        XCTAssertEqual(try target.mainContext.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first?.practiceData, favorite.practiceData)
        XCTAssertEqual(try target.mainContext.fetch(FetchDescriptor<BookRecord>()).first?.activityData, book.activityData)
        XCTAssertEqual(try target.mainContext.fetch(FetchDescriptor<GrammarNoteRecord>()).first?.tags, "时态")
        let legacy = Data("{\"books\":[],\"bookmarks\":[],\"annotations\":[],\"favorites\":[],\"words\":[]}".utf8)
        XCTAssertNil(try JSONDecoder().decode(BackupRecords.self, from: legacy).grammarNotes)
    }

    func testBackupImportPickerAllowsICloudProviderDataFallback() throws {
        let types = LibraryBackupImportPolicy.allowedContentTypes

        XCTAssertEqual(types.first, .jerreaderBackup)
        XCTAssertTrue(types.contains(.archive))
        XCTAssertTrue(types.contains(.data))
        XCTAssertTrue(
            types.contains(.item),
            "A File Provider dynamic UTI must not leave an existing backup greyed out."
        )
        XCTAssertTrue(
            UTType.jerreaderBackup.conforms(to: .archive),
            "The precise backup type must remain an archive while the picker also accepts provider fallbacks."
        )
    }

    func testFullBackupRoundTripRestoresPublicationReadingAndAllowedSettings() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let sourceRoot = workspace.appendingPathComponent("source", isDirectory: true)
        let targetRoot = workspace.appendingPathComponent("target", isDirectory: true)
        let archiveURL = workspace.appendingPathComponent(
            "round-trip.\(LibraryBackupService.fileExtension)"
        )
        let sourceDefaults = isolatedDefaults()
        let targetDefaults = isolatedDefaults()
        defer {
            clear(sourceDefaults)
            clear(targetDefaults)
        }

        let sourceContainer = try makeContainer()
        let sourceContext = sourceContainer.mainContext
        let locator = makeLocator()
        let locatorJSON = try XCTUnwrap(locator.readerJSONString)
        let sourceBookID = UUID()
        let publicationData = Data("test-publication".utf8)
        let book = BookRecord(
            id: sourceBookID,
            title: "备份测试书",
            author: "测试作者",
            language: "ja",
            localFileName: "backup-test.epub",
            coverFileName: "backup-test.jpg",
            fileFingerprint: EPUBImportService.sha256Hex(publicationData),
            lastOpenedAt: Date(timeIntervalSince1970: 1_700_000_000),
            lastReadLocatorJSON: locatorJSON,
            lastReadProgress: 0.42,
            totalReadingSeconds: 321,
            category: "小说",
            tags: ["日语"],
            readerTheme: "sepia",
            readerPDFPaperModeEnabled: true
        )
        sourceContext.insert(book)
        sourceContext.insert(
            ReadingBookmarkRecord(
                bookmarkKey: ReadingBookmarkStore.key(
                    bookID: sourceBookID,
                    locator: locator
                ),
                bookID: sourceBookID,
                bookTitle: book.title,
                locatorJSON: locatorJSON,
                chapterTitle: "第一章",
                excerpt: "吾輩は猫である。",
                progress: 0.42
            )
        )
        try sourceContext.save()

        let sourceDirectories = try LibraryPaths.prepareDirectories(
            rootDirectoryURL: sourceRoot
        )
        let coverData = Data("test-cover".utf8)
        try publicationData.write(
            to: sourceDirectories.books.appendingPathComponent(book.localFileName)
        )
        try coverData.write(
            to: sourceDirectories.covers.appendingPathComponent(
                try XCTUnwrap(book.coverFileName)
            )
        )
        sourceDefaults.set("dark", forKey: ReaderAppearanceDefaults.themeKey)
        sourceDefaults.set(0.35, forKey: ReaderInterfaceDefaults.topTransparencyKey)
        sourceDefaults.set(0.75, forKey: ReaderInterfaceDefaults.bottomTransparencyKey)
        sourceDefaults.set(true, forKey: ReaderInterfaceDefaults.japaneseFuriganaKey)
        sourceDefaults.set(false, forKey: ReaderInterfaceDefaults.immersiveReadingKey)
        sourceDefaults.set(ReaderLayoutMode.immersive.rawValue, forKey: ReaderInterfaceDefaults.layoutModeKey)
        sourceDefaults.set(2.3, forKey: ReaderInterfaceDefaults.verticalMarginsKey)
        // 2.0.1: the two 界面主题 options travel with the theme colour.
        sourceDefaults.set(
            JerreaderAppearanceMode.dark.rawValue,
            forKey: JerreaderThemePreferences.appearanceModeKey
        )
        sourceDefaults.set("forest", forKey: JerreaderThemePreferences.storageKey)
        sourceDefaults.set(false, forKey: JerreaderThemePreferences.backdropGlowKey)
        sourceDefaults.set(
            "must-not-leave-device",
            forKey: "test.secret.apiKey"
        )

        let exported = try await LibraryBackupService(
            rootDirectoryURL: sourceRoot,
            defaults: sourceDefaults
        ).exportArchive(
            context: sourceContext,
            to: archiveURL,
            options: .full
        )

        XCTAssertEqual(exported.scopes, LibraryBackupOptions.full.scopes)
        XCTAssertEqual(exported.summary.books, 1)
        XCTAssertGreaterThan(exported.fileSize, 0)

        let targetContainer = try makeContainer()
        let targetContext = targetContainer.mainContext
        let result = try await LibraryBackupService(
            rootDirectoryURL: targetRoot,
            defaults: targetDefaults
        ).importArchive(from: archiveURL, context: targetContext)

        XCTAssertEqual(result.restored.books, 1)
        XCTAssertEqual(result.restored.bookmarks, 1)
        XCTAssertTrue(result.didRestoreSettings)
        let restoredBook = try XCTUnwrap(
            try targetContext.fetch(FetchDescriptor<BookRecord>()).first
        )
        XCTAssertEqual(restoredBook.lastReadProgress, 0.42, accuracy: 0.0001)
        XCTAssertEqual(restoredBook.totalReadingSeconds, 321)
        XCTAssertEqual(restoredBook.category, "小说")
        XCTAssertTrue(restoredBook.readerPDFPaperModeEnabled)
        let restoredDirectories = try LibraryPaths.prepareDirectories(
            rootDirectoryURL: targetRoot
        )
        XCTAssertEqual(
            try Data(
                contentsOf: restoredDirectories.books.appendingPathComponent(
                    restoredBook.localFileName
                )
            ),
            publicationData
        )
        XCTAssertEqual(
            targetDefaults.string(forKey: ReaderAppearanceDefaults.themeKey),
            "dark"
        )
        XCTAssertEqual(targetDefaults.double(forKey: ReaderInterfaceDefaults.topTransparencyKey), 0.35)
        XCTAssertEqual(targetDefaults.double(forKey: ReaderInterfaceDefaults.bottomTransparencyKey), 0.75)
        XCTAssertTrue(targetDefaults.bool(forKey: ReaderInterfaceDefaults.japaneseFuriganaKey))
        XCTAssertFalse(targetDefaults.bool(forKey: ReaderInterfaceDefaults.immersiveReadingKey))
        XCTAssertEqual(ReaderInterfaceDefaults.layoutMode(defaults: targetDefaults), .immersive)
        XCTAssertEqual(ReaderInterfaceDefaults.verticalMargins(defaults: targetDefaults), 2.3)
        XCTAssertEqual(JerreaderThemePreferences.appearanceMode(defaults: targetDefaults), .dark)
        XCTAssertEqual(JerreaderThemePreferences.current(defaults: targetDefaults), .forest)
        XCTAssertEqual(JerreaderThemePreferences.current(defaults: targetDefaults).canonical, .amber)
        XCTAssertEqual(
            targetDefaults.object(forKey: JerreaderThemePreferences.backdropGlowKey) as? Bool,
            false
        )
        XCTAssertNil(targetDefaults.object(forKey: "test.secret.apiKey"))
    }

    func testDisjointLookupCountsAndOverlappingSnapshotsDoNotReplay() throws {
        let source = try makeContainer(), target = try makeContainer()
        let word = WordExplanation(surfaceForm: "猫", lemma: "猫", reading: "ねこ", language: .japanese,
            partOfSpeech: "名词", definitions: ["猫"], usageNote: nil, sentenceContext: nil)
        func row(_ count: Int, _ start: TimeInterval) -> WordLookupRecord {
            WordLookupRecord(explanation: word, sourceBookID: nil, sourceBookTitle: nil,
                lookupCount: count, createdAt: Date(timeIntervalSince1970: start),
                lastLookedUpAt: Date(timeIntervalSince1970: start + 3), isFavorite: true, isInHistory: true)
        }
        let local = row(2, 100)
        target.mainContext.insert(local)
        source.mainContext.insert(row(3, 10))
        try source.mainContext.save()
        try target.mainContext.save()
        for _ in 0..<3 {
            let incoming = try LibraryBackupService.snapshot(context: source.mainContext, options: LibraryBackupOptions(scopes: [.learning]))
            _ = try LibraryBackupService.merge(records: incoming.records, scopes: [.learning], into: target.mainContext)
            try target.mainContext.save()
            XCTAssertEqual(local.lookupCount, 5)
        }
        local.lookupCount += 1
        let reverse = try LibraryBackupService.snapshot(context: target.mainContext, options: LibraryBackupOptions(scopes: [.learning]))
        // An old aggregate without source identities still can't prove the overlap.
        var legacy = reverse.records
        legacy.words[0].lookupParts = nil
        _ = try LibraryBackupService.merge(records: legacy, scopes: [.learning], into: source.mainContext)
        try source.mainContext.save()
        XCTAssertEqual(try source.mainContext.fetch(FetchDescriptor<WordLookupRecord>()).first?.lookupCount, 3)
        XCTAssertEqual(try source.mainContext.fetch(FetchDescriptor<LearningReceipt>()).first?.pending, 6)
        for _ in 0..<2 {
            _ = try LibraryBackupService.merge(records: reverse.records, scopes: [.learning], into: source.mainContext)
            try source.mainContext.save()
            XCTAssertEqual(try source.mainContext.fetch(FetchDescriptor<WordLookupRecord>()).first?.lookupCount, 6)
        }
    }

    func testRestoreFailureRollsBackLearningBeforeExplicitRetry() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        let source = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let dest = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let context = dest.mainContext
        func insert(_ key: String, in db: ModelContext) throws {
            db.insert(TranslationFavoriteRecord(favoriteKey: key, sourceText: key, translatedText: "例句",
                sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "mock",
                bookID: nil, bookTitle: nil, locatorJSON: nil))
            db.insert(FSRSStateRecord(itemKind: "sentence", itemKey: key))
            let note = PersonalCardNote(word: false, card: key, title: key, book: "", text: key + " 笔记")
            db.insert(LearningLink(note.id, try note.encoded()))
            try db.save()
        }
        try insert("雨が降る。", in: source.mainContext)
        try insert("雪が降る。", in: context)
        let file = workspace.appendingPathComponent("rollback." + LibraryBackupService.fileExtension)
        let service = LibraryBackupService(rootDirectoryURL: workspace.appendingPathComponent("library"))
        _ = try await service.exportArchive(context: source.mainContext, to: file, options: LibraryBackupOptions(scopes: [.learning]))
        let original = try Data(contentsOf: file)
        var reachedCommit = false
        do {
            _ = try await service.importArchive(from: file, context: context) { pending in
                reachedCommit = true
                XCTAssertEqual(try pending.fetchCount(FetchDescriptor<TranslationFavoriteRecord>()), 2)
                throw CocoaError(.fileWriteOutOfSpace)
            }
            XCTFail("A failed commit must not finish the restore")
        } catch LibraryBackupError.storageUnavailable {}
        XCTAssertTrue(reachedCommit)
        XCTAssertFalse(context.hasChanges)
        XCTAssertEqual(try context.fetch(FetchDescriptor<TranslationFavoriteRecord>()).map(\.sourceText), ["雪が降る。"])
        XCTAssertEqual(try context.fetch(FetchDescriptor<FSRSStateRecord>()).map(\.itemKey), ["雪が降る。"])
        XCTAssertEqual(try LibraryBackupLearningFoundation.export(from: context).cardNotes?.map(\.text), ["雪が降る。 笔记"])
        _ = try await service.importArchive(from: file, context: context)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<TranslationFavoriteRecord>()), 2)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<FSRSStateRecord>()), 2)
        XCTAssertEqual(try LibraryBackupLearningFoundation.export(from: context).cardNotes?.count, 2)
        XCTAssertEqual(try Data(contentsOf: file), original)
    }

    func testReimportRetainsOneFavoriteNoteAndScheduleAcrossThreeRestores() throws {
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        let db = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let context = db.mainContext
        let old = UUID(), new = UUID(), key = "original-key"
        let book = BookRecord(id: old, title: "小说", author: "", localFileName: "one.epub", fileFingerprint: "exact-match")
        context.insert(book)
        let text = "今日は雨です。"
        let favorite = TranslationFavoriteRecord(favoriteKey: key, sourceText: text, translatedText: "今天下雨。",
            sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "mock",
            bookID: old, bookTitle: "小说", locatorJSON: nil)
        context.insert(favorite)
        context.insert(FSRSStateRecord(itemKind: "sentence", itemKey: key))
        let note = PersonalCardNote(word: false, card: key, title: text, book: "小说", text: "用户修改")
        context.insert(LearningLink(note.id, try note.encoded()))
        let lineKey = ReadSentenceRules.key(bookID: old.uuidString, pageIndex: nil, text: text)
        context.insert(ReadSentenceRecord(sentenceKey: lineKey, bookID: old, bookTitle: "小说", sourceText: text,
            translatedText: "今天下雨。", sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "mock"))
        try context.save()
        let snapshot = try LibraryBackupService.snapshot(context: context, options: LibraryBackupOptions(scopes: [.learning]))
        context.delete(book)
        try context.save()
        context.insert(BookRecord(id: new, title: "小说", author: "", localFileName: "two.epub", fileFingerprint: "exact-match"))
        try context.save()
        for _ in 0..<3 {
            _ = try LibraryBackupService.merge(records: snapshot.records, scopes: [.learning], into: context)
            try context.save()
            let favorites = try context.fetch(FetchDescriptor<TranslationFavoriteRecord>())
            XCTAssertEqual(favorites.map(\.favoriteKey), [key])
            XCTAssertEqual(favorites.compactMap(\.bookID), [new])
            XCTAssertEqual(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).compactMap(\.bookID), [new])
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<FSRSStateRecord>()), 1)
            XCTAssertEqual(try LibraryBackupLearningFoundation.export(from: context).cardNotes, [note])
        }
        for row in try context.fetch(FetchDescriptor<ReadSentenceRecord>()) { context.delete(row) }
        try context.save()
        let rebuilt = try LibraryBackupService.merge(records: snapshot.records, scopes: [.learning], into: context)
        try context.save()
        XCTAssertFalse(rebuilt.isEmpty)
        XCTAssertEqual(rebuilt.learningRows, 1)
        XCTAssertTrue(rebuilt.description.contains("1 条学习记录"))
        let repeated = try LibraryBackupService.merge(records: snapshot.records, scopes: [.learning], into: context)
        XCTAssertTrue(repeated.isEmpty)
    }

    func testLegacyBookmarkSurvivesReopenAndTogglesAtTheRestoredLocator() async throws {
        let root = temporaryDirectory()
        let defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let file = root.appendingPathComponent("shelf.store")
        let archive = root.appendingPathComponent("old." + LibraryBackupService.fileExtension)
        let service = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        let locator = makeLocator()
        let json = try XCTUnwrap(locator.readerJSONString)
        let date = Date(timeIntervalSince1970: 1000)
        let bookID = UUID(), markID = UUID()
        let key = ReadingBookmarkStore.key(bookID: bookID, locator: locator)
        do {
            let db = try makeContainer(at: file)
            let context = db.mainContext
            let book = BookRecord(id: bookID, title: "旧漫画", author: "作者", sourceFormat: BookFormat.comic.rawValue,
                                  localFileName: "old.cbz", fileFingerprint: "old-comic")
            context.insert(book)
            context.insert(ReadingBookmarkRecord(id: markID, bookmarkKey: "local", bookID: bookID, bookTitle: book.title,
                locatorJSON: json, chapterTitle: "第一章", progress: 0.42, createdAt: date))
            try context.save()
            _ = try await service.exportArchive(context: context, to: archive, options: .init(scopes: [.reading]))
            do {
                _ = try await service.importArchive(from: archive, context: context) { _ in
                    throw LibraryBackupError.storageUnavailable
                }
                XCTFail("Injected commit failure was ignored")
            } catch LibraryBackupError.storageUnavailable {}
        }
        var expected = markID
        for pass in 1...3 {
            let db = try makeContainer(at: file)
            let context = db.mainContext
            let book = try XCTUnwrap(context.fetch(FetchDescriptor<BookRecord>()).first)
            let store = ReadingBookmarkStore(modelContext: context)
            let prior = try XCTUnwrap(store.bookmarks(for: bookID).first)
            XCTAssertEqual(prior.id, expected)
            XCTAssertEqual(prior.bookmarkKey, pass == 1 ? "local" : key)
            if pass > 1 { XCTAssertTrue(store.isBookmarked(bookID: bookID, locator: locator)) }
            let result = try await service.importArchive(from: archive, context: context)
            XCTAssertEqual(result.restored.bookmarks, 0)
            let marks = store.bookmarks(for: bookID)
            XCTAssertEqual(marks.map(\.id), [expected])
            XCTAssertEqual(marks.first?.locatorJSON, json)
            if expected == markID { XCTAssertEqual(marks.first?.createdAt, date) }
            XCTAssertTrue(store.isBookmarked(bookID: bookID, locator: locator))
            XCTAssertEqual(marks.first?.bookmarkKey, key)
            // First reopen the migrated row itself before testing a new ID.
            if pass == 1 {
                print("BOOKMARK-QA pass=1 rollback=local migrated=true originalID=true locator=true createdAt=true")
                continue
            }
            XCTAssertFalse(try store.toggle(book: book, locator: locator, chapterTitle: "第一章"))
            XCTAssertFalse(store.isBookmarked(bookID: bookID, locator: locator))
            XCTAssertEqual(store.bookmarks(for: bookID).count, 0)
            XCTAssertTrue(try store.toggle(book: book, locator: locator, chapterTitle: "第一章"))
            XCTAssertTrue(store.isBookmarked(bookID: bookID, locator: locator))
            let final = store.bookmarks(for: bookID)
            XCTAssertEqual(final.count, 1)
            expected = try XCTUnwrap(final.first?.id)
            print("BOOKMARK-QA pass=\(pass) reopened=true duplicateImports=\(result.restored.bookmarks) counts=\(marks.count)->0->\(final.count) bookmarked=true")
        }
    }

    func testMergeRemapsEveryRelationshipToMatchingExistingBook() throws {
        let sourceContainer = try makeContainer()
        let sourceContext = sourceContainer.mainContext
        let backupBookID = UUID()
        let locator = makeLocator()
        let locatorJSON = try XCTUnwrap(locator.readerJSONString)
        let backupBook = BookRecord(
            id: backupBookID,
            title: "同一本书",
            author: "作者",
            localFileName: "source.epub",
            fileFingerprint: "same-fingerprint",
            lastOpenedAt: Date(timeIntervalSince1970: 2_000),
            lastReadLocatorJSON: locatorJSON,
            lastReadProgress: 0.7
        )
        sourceContext.insert(backupBook)
        sourceContext.insert(
            ReadingBookmarkRecord(
                bookmarkKey: "legacy-bookmark-key",
                bookID: backupBookID,
                bookTitle: backupBook.title,
                locatorJSON: locatorJSON,
                chapterTitle: "章节",
                progress: 0.7
            )
        )
        sourceContext.insert(
            ReadingAnnotationRecord(
                annotationKey: "legacy-annotation-key",
                bookID: backupBookID,
                bookTitle: backupBook.title,
                locatorJSON: locatorJSON,
                selectedText: "选中文字",
                chapterTitle: "章节",
                progress: 0.7
            )
        )
        sourceContext.insert(
            TranslationFavoriteRecord(
                favoriteKey: "legacy-favorite-key",
                sourceText: "Hello",
                translatedText: "你好",
                sourceLanguage: .english,
                targetLanguage: .simplifiedChinese,
                providerIdentifier: "mock",
                bookID: backupBookID,
                bookTitle: backupBook.title,
                locatorJSON: locatorJSON
            )
        )
        sourceContext.insert(
            WordLookupRecord(
                explanation: WordExplanation(
                    surfaceForm: "猫",
                    lemma: "猫",
                    reading: "ねこ",
                    language: .japanese,
                    partOfSpeech: "名词",
                    definitions: ["猫科动物"],
                    usageNote: nil,
                    sentenceContext: "吾輩は猫である。"
                ),
                sourceBookID: backupBookID,
                sourceBookTitle: backupBook.title
            )
        )
        try sourceContext.save()
        let snapshot = try LibraryBackupService.snapshot(
            context: sourceContext,
            options: LibraryBackupOptions(scopes: [.reading, .learning])
        )

        let targetContainer = try makeContainer()
        let targetContext = targetContainer.mainContext
        let existingBookID = UUID()
        targetContext.insert(
            BookRecord(
                id: existingBookID,
                title: "本机书名",
                author: "作者",
                localFileName: "existing.epub",
                fileFingerprint: "same-fingerprint",
                lastOpenedAt: Date(timeIntervalSince1970: 1_000),
                lastReadProgress: 0.1
            )
        )
        try targetContext.save()

        let first = try LibraryBackupService.merge(
            records: snapshot.records,
            scopes: [.reading, .learning],
            into: targetContext
        )
        try targetContext.save()

        XCTAssertEqual(first.books, 1)
        XCTAssertEqual(first.bookmarks, 1)
        XCTAssertEqual(first.annotations, 1)
        XCTAssertEqual(first.favorites, 1)
        XCTAssertEqual(first.words, 1)
        XCTAssertEqual(
            try targetContext.fetch(FetchDescriptor<BookRecord>()).count,
            1
        )
        XCTAssertTrue(
            try targetContext.fetch(FetchDescriptor<ReadingBookmarkRecord>())
                .allSatisfy { $0.bookID == existingBookID }
        )
        XCTAssertTrue(
            try targetContext.fetch(FetchDescriptor<ReadingAnnotationRecord>())
                .allSatisfy { $0.bookID == existingBookID }
        )
        XCTAssertTrue(
            try targetContext.fetch(FetchDescriptor<TranslationFavoriteRecord>())
                .allSatisfy { $0.bookID == existingBookID }
        )
        XCTAssertTrue(
            try targetContext.fetch(FetchDescriptor<WordLookupRecord>())
                .allSatisfy { $0.sourceBookID == existingBookID }
        )

        let second = try LibraryBackupService.merge(
            records: snapshot.records,
            scopes: [.reading, .learning],
            into: targetContext
        )
        try targetContext.save()
        XCTAssertTrue(second.isEmpty)

        // The same locator under pre-normalization keys and another book ID
        // must still refer to these records, including a newer local edit.
        let localMark = try XCTUnwrap(targetContext.fetch(FetchDescriptor<ReadingBookmarkRecord>()).first)
        let localNote = try XCTUnwrap(targetContext.fetch(FetchDescriptor<ReadingAnnotationRecord>()).first)
        localMark.bookmarkKey = "pre-normalization-mark"
        localNote.annotationKey = "pre-normalization-note"
        localNote.noteText = "本机后来补写的内容"
        try targetContext.save()
        let third = try LibraryBackupService.merge(
            records: snapshot.records,
            scopes: [.reading, .learning],
            into: targetContext
        )
        try targetContext.save()
        XCTAssertTrue(third.isEmpty)
        let check = ModelContext(targetContext.container)
        XCTAssertEqual(try check.fetch(FetchDescriptor<ReadingBookmarkRecord>()).map(\.id), [localMark.id])
        let notes = try check.fetch(FetchDescriptor<ReadingAnnotationRecord>())
        XCTAssertEqual(notes.map(\.id), [localNote.id])
        XCTAssertEqual(notes.first?.noteText, "本机后来补写的内容")
    }

    func testRestoreRepairsMissingEPUBAndBrokenComicKeepingNewerLocalMarks() async throws {
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        for comic in [false, true] {
            let root = temporaryDirectory()
            defer { try? FileManager.default.removeItem(at: root) }
            let directories = try LibraryPaths.prepareDirectories(rootDirectoryURL: root)
            let importer = EPUBImportService(rootDirectoryURL: root)
            let fileName: String
            if comic {
                let page = UIGraphicsImageRenderer(size: CGSize(width: 120, height: 160)).pngData { c in
                    UIColor.cyan.setFill()
                    c.fill(CGRect(x: 0, y: 0, width: 120, height: 160))
                }
                let cbz = try await importer.writeComicArchive(
                    title: "恢复测试", author: nil, language: "ja", direction: .leftToRight,
                    fingerprint: "fixture", pageCount: 2
                ) { @Sendable _ in (page, "png") }
                fileName = cbz.localFileName
            } else {
                fileName = "sample.epub"
                _ = try await writeVerticalJapaneseEPUB(to: directories.books.appendingPathComponent(fileName))
            }
            let original = directories.books.appendingPathComponent(fileName)
            let bytes = try Data(contentsOf: original)
            let fingerprint = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
            let container = try makeContainer()
            let context = container.mainContext
            let book = BookRecord(title: "测试书", author: "测试", sourceFormat: comic ? "comic" : "epub",
                                  localFileName: fileName, fileFingerprint: fingerprint)
            context.insert(book)
            try context.save()
            let archive = root.appendingPathComponent("recover." + LibraryBackupService.fileExtension)
            let service = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
            _ = try await service.exportArchive(context: context, to: archive, options: .full)
            let json = try XCTUnwrap(makeLocator().readerJSONString)
            let bookmark = ReadingBookmarkRecord(bookmarkKey: "local", bookID: book.id, bookTitle: book.title,
                locatorJSON: json, chapterTitle: "第一章", progress: 0.3)
            let mark = ReadingAnnotationRecord(annotationKey: "mark", bookID: book.id, bookTitle: book.title,
                locatorJSON: json, selectedText: "test", noteText: "保留手写笔记", chapterTitle: "第一章", progress: 0.3)
            context.insert(bookmark)
            context.insert(mark)
            try context.save()
            if comic { try Data("broken".utf8).write(to: original, options: .atomic) }
            else { try FileManager.default.removeItem(at: original) }
            _ = try await service.importArchive(from: archive, context: context)
            let repaired = directories.books.appendingPathComponent(book.localFileName)
            XCTAssertEqual(try Data(contentsOf: repaired), bytes)
            let date = try repaired.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
            if comic {
                let pages = try await importer.libraryComicPages(localFileName: book.localFileName)
                XCTAssertEqual(pages.hrefs.count, 2)
                XCTAssertEqual(try Data(contentsOf: original), Data("broken".utf8))
            } else {
                let publication = try await EPUBPublicationService(rootDirectoryURL: root).open(book: book)
                XCTAssertFalse(publication.readingOrder.isEmpty)
                publication.close()
            }
            _ = try await service.importArchive(from: archive, context: context)
            let verify = ModelContext(container)
            XCTAssertEqual(try verify.fetch(FetchDescriptor<BookRecord>()).map(\.id), [book.id])
            XCTAssertEqual(try verify.fetch(FetchDescriptor<BookRecord>()).first?.localFileName, repaired.lastPathComponent)
            XCTAssertEqual(try verify.fetch(FetchDescriptor<ReadingBookmarkRecord>()).map(\.id), [bookmark.id])
            XCTAssertEqual(try verify.fetch(FetchDescriptor<ReadingAnnotationRecord>()).map(\.id), [mark.id])
            XCTAssertEqual(try verify.fetch(FetchDescriptor<ReadingAnnotationRecord>()).first?.noteText, "保留手写笔记")
            XCTAssertEqual(try Data(contentsOf: repaired), bytes)
            XCTAssertEqual(try repaired.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate, date)
        }
        for failure in [ReaderError.missingBookFile, .invalidComic] {
            let text = try XCTUnwrap(failure.errorDescription)
            XCTAssertTrue(text.contains("保留书架记录") && text.contains("备份与恢复"))
            XCTAssertFalse(text.contains("删除"))
        }
    }

    func testLegacyUUIDDirectCBZ() async throws { try await exerciseConverted("cbz", legacy: true) }
    func testLegacyUUIDConvertedCBZ() async throws { try await exerciseConverted("epub", legacy: true) }

    func testDirectCBZRestore() async throws { try await exerciseConverted("cbz") }
    func testConvertedComicRestore() async throws { try await exerciseConverted("epub") }
    func testScreenshotComicRestore() async throws { try await exerciseConverted("screenshot") }
    func testPhotoComicRestore() async throws { try await exerciseConverted("photo") }
    func testConvertedTXTRestore() async throws { try await exerciseConverted("txt") }
    func testConvertedDOCXRestore() async throws { try await exerciseConverted("docx") }
    func testDeflateDamageInTXTBody() async throws { try await exerciseConverted("txt", deflateOnly: true) }
    func testDeflateDamageInDOCXBody() async throws { try await exerciseConverted("docx", deflateOnly: true) }

    func testConversionReadErrorsDoNotAuthorizeReplacement() {
        for error in [CancellationError(), CocoaError(.fileReadNoPermission), POSIXError(.EIO),
                      CocoaError(.fileWriteOutOfSpace), Archive.ArchiveError.cancelledOperation,
                      Archive.ArchiveError.unreadableArchive] as [Error] {
            XCTAssertFalse(EPUBImportService.isDamagedConversion(error))
        }
    }

    private func breakChapterStream(_ bytes: Data, at url: URL) async throws {
        let name = "OEBPS/chapter.xhtml"
        let range = try XCTUnwrap(bytes.range(of: Data(name.utf8)))
        let header = range.lowerBound - 30
        guard header >= 0, bytes[header ..< header + 4] == Data([80, 75, 3, 4]) else {
            return XCTFail("Expected local ZIP header")
        }
        func word(_ field: Int) -> Int { Int(bytes[header + field]) + (Int(bytes[header + field + 1]) << 8) }
        XCTAssertEqual(word(8), 8)
        XCTAssertEqual(word(26), name.utf8.count)
        let payload = range.upperBound + word(28)
        var damaged = bytes
        damaged[payload] |= 0b110 // reserved Deflate block type, leaving the ZIP directory intact
        XCTAssertNotEqual(damaged, bytes)
        try damaged.write(to: url, options: .atomic)
        let saved = try Data(contentsOf: url)
        XCTAssertEqual(saved.count, bytes.count)
        XCTAssertEqual(saved[..<payload], bytes[..<payload])
        XCTAssertEqual(saved[(payload + 1)...], bytes[(payload + 1)...])
        let zip = try await Archive(url: url, accessMode: .read)
        let entries = try await zip.entries()
        let chapter = try XCTUnwrap(entries.first { $0.path == name })
        XCTAssertTrue(chapter.isCompressed)
        for entry in entries where entry.path != name {
            let crc = try await zip.extract(entry) { _ in }
            XCTAssertEqual(crc, entry.checksum)
        }
        do {
            _ = try await zip.extract(chapter) { _ in }
            XCTFail("The chapter must fail during decompression")
        } catch {
            print("DEFLATE-QA length=\(saved.count) entries=\(entries.count) oneByte=\(payload) error=\(String(reflecting: error))")
            XCTAssertEqual(String(describing: error), "corruptedData")
            XCTAssertTrue(EPUBImportService.isDamagedConversion(error))
        }
    }

    // Foundation can return the ZIP entry's cached modification date during
    // the run loop in which the test atomically replaced it with a broken file.
    private func diskIdentity(_ path: URL) throws -> String {
        var info = stat()
        let status = path.withUnsafeFileSystemRepresentation { name -> Int32 in
            guard let name else { return -1 }
            return Darwin.lstat(name, &info)
        }
        guard status == 0 else { throw POSIXError(.EIO) }
        return "\(info.st_ino)/\(info.st_mtimespec.tv_sec)/\(info.st_mtimespec.tv_nsec)"
    }

    private func exerciseConverted(_ kind: String, deflateOnly: Bool = false, legacy: Bool = false) async throws {
        let root = temporaryDirectory()
        let defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        let books = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books
        let importer = EPUBImportService(rootDirectoryURL: root)
        let store = ScreenshotComicStore(rootDirectoryURL: root)
        func picture(_ index: Int) throws -> ScreenshotPreparedPicture {
            let url = root.appendingPathComponent("image-\(index).png")
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            let image = UIGraphicsImageRenderer(size: CGSize(width: 340, height: 540), format: format)
            try image.pngData { c in
                UIColor.white.setFill()
                c.fill(CGRect(x: 0, y: 0, width: 340, height: 540))
                UIColor.blue.setFill()
                for y in stride(from: 10, to: 500, by: 54) {
                    c.fill(CGRect(x: (y + index * 67) % 205, y: y, width: 128, height: 35))
                }
            }.write(to: url)
            return try ScreenshotComicPipeline.prepare(ScreenshotSourcePicture(
                fileURL: url, fileName: url.lastPathComponent, selectionIndex: index
            ))
        }
        let book: BookRecord
        if let source = ScreenshotComicSource(rawValue: kind) {
            let created = try await importer.writeScreenshotComic(
                try (0 ..< 3).map(picture), webtoon: false, title: kind, language: "ja",
                direction: .rightToLeft, source: source
            )
            book = BookRecord(title: kind, author: "", sourceFormat: BookFormat.comic.rawValue,
                              localFileName: created.archive.localFileName,
                              coverFileName: created.archive.coverFileName,
                              fileFingerprint: ScreenshotComicMarker.newFingerprint(source: source))
            XCTAssertEqual(created.addedPages, 3)
            XCTAssertTrue(store.save(created.record, for: book.id))
        } else {
            let url = root.appendingPathComponent("生成书.\(kind)")
            switch kind {
            case "cbz":
                var pages: [String: Data] = [:]
                for i in 0 ..< 3 {
                    _ = try picture(i)
                    pages["000\(i + 1).png"] = try Data(contentsOf: root.appendingPathComponent("image-\(i).png"))
                }
                try await createArchive(at: url, entries: pages)
            case "epub":
                try await writeBackupComicEPUB(to: url, pages: 3)
            case "txt":
                try "第一章　朝\n\n窓の外には雨が降っていた。".write(to: url, atomically: true, encoding: .utf8)
            default:
                let xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body><w:p><w:r><w:t>窓の外には雨が降っていた。</w:t></w:r></w:p></w:body></w:document>
                """
                try await createArchive(at: url, entries: ["word/document.xml": Data(xml.utf8)])
            }
            let item = try await importer.importBook(from: url, existingFingerprints: [], asComic: kind == "epub")
            book = BookRecord(title: item.title, author: item.author, language: item.language,
                              sourceFormat: item.sourceFormat.rawValue, localFileName: item.localFileName,
                              coverFileName: item.coverFileName, fileFingerprint: item.fileFingerprint)
            XCTAssertEqual(item.sourceFormat, ["epub", "cbz"].contains(kind) ? .comic : (kind == "txt" ? .text : .docx))
        }
        let source = root.appendingPathComponent("生成书.\(kind)")
        let originalSource = deflateOnly ? try Data(contentsOf: source) : nil
        let originalTime = deflateOnly ? try diskIdentity(source) : nil
        let container = try makeContainer()
        let context = container.mainContext
        context.insert(book)
        try context.save()
        let bytes = try Data(contentsOf: books.appendingPathComponent(book.localFileName))
        if kind == "cbz" {
            XCTAssertTrue(book.localFileName.hasSuffix("-direct.cbz"))
            XCTAssertEqual(EPUBImportService.sha256Hex(bytes), book.fileFingerprint)
        } else {
            XCTAssertNotEqual(EPUBImportService.sha256Hex(bytes), book.fileFingerprint)
        }
        let archive = root.appendingPathComponent("old." + LibraryBackupService.fileExtension)
        let service = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        _ = try await service.exportArchive(context: context, to: archive, options: .full)

        if legacy {
            try await checkLegacyComic(kind, source: archive, bytes: bytes, root: root.appendingPathComponent("legacy"))
            return
        }

        func read(_ item: BookRecord) async throws -> [String] {
            let service = EPUBPublicationService(rootDirectoryURL: root)
            let pub = try await service.open(book: item)
            defer { pub.close(); service.finishBookFileAccess() }
            var locators: [String] = []
            for link in pub.readingOrder {
                let data = await ComicEPUBInspector.data(of: pub, link: link)
                XCTAssertFalse(try XCTUnwrap(data).isEmpty)
                if deflateOnly {
                    XCTAssertTrue(String(decoding: try XCTUnwrap(data), as: UTF8.self).contains("窓の外には雨が降っていた。"))
                }
                let locator = Locator(href: link.url(), mediaType: link.mediaType ?? .xhtml, title: kind,
                                      locations: .init(progression: 0.63, totalProgression: 0.63))
                locators.append(try XCTUnwrap(locator.readerJSONString))
            }
            return locators
        }
        let pages = try await read(book)
        let json = try XCTUnwrap(pages.first)
        if book.format == .comic { XCTAssertEqual(pages.count, 3) }
        book.lastReadProgress = 0.63
        book.lastReadLocatorJSON = json
        book.lastOpenedAt = Date()
        let bookmark = ReadingBookmarkRecord(bookmarkKey: "local", bookID: book.id, bookTitle: book.title,
            locatorJSON: json, chapterTitle: kind, progress: 0.63)
        let note = ReadingAnnotationRecord(annotationKey: "note", bookID: book.id, bookTitle: book.title,
            locatorJSON: json, selectedText: "雨", noteText: "备份之后", chapterTitle: kind, progress: 0.63)
        context.insert(bookmark)
        context.insert(note)
        try context.save()

        if book.format == .comic {
            try await checkComicArchives(kind: kind, root: root, book: book, container: container,
                                         service: service, bytes: bytes, note: note, bookmark: bookmark)
        }
        for mode in deflateOnly ? ["deflate"] : ["missing", "damaged", "healthy"] {
            let before = books.appendingPathComponent(book.localFileName)
            if mode == "deflate" {
                try await breakChapterStream(bytes, at: before)
                let bad = root.appendingPathComponent("bad." + LibraryBackupService.fileExtension)
                try await rejectedExportAndLegacyCopy(service, context: context, root: root, bad: bad)
                let old = try diskIdentity(before)
                let damaged = try Data(contentsOf: before)
                do {
                    _ = try await service.importArchive(from: bad, context: context)
                    XCTFail("Matching archive digest must not hide corrupt compressed text")
                } catch LibraryBackupError.unverifiedBook(let title) {
                    XCTAssertEqual(title, book.title)
                    print("DEFLATE-QA \(kind) rejected=\(title)")
                }
                XCTAssertEqual(book.localFileName, before.lastPathComponent)
                XCTAssertEqual(try diskIdentity(before), old)
                XCTAssertEqual(try Data(contentsOf: before), damaged)
            }
            if mode == "missing" { try FileManager.default.removeItem(at: before) }
            if mode == "damaged" {
                // Keep ZIP signature and the first entries, lose the central directory.
                try bytes.prefix(bytes.count / 2).write(to: before, options: .atomic)
            }
            let previous = mode == "missing" ? nil : try Data(contentsOf: before)
            let time = mode == "missing" ? nil : try diskIdentity(before)
            if mode == "damaged" {
                let cached = try before.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
                print("MTIME-QA \(kind) cachedSeconds=\(cached?.timeIntervalSince1970 ?? -1) replaced=\(time ?? "-")")
            }
            _ = try await service.importArchive(from: archive, context: context)
            let verify = ModelContext(container)
            let rows = try verify.fetch(FetchDescriptor<BookRecord>())
            XCTAssertEqual(rows.map(\.id), [book.id])
            let row = try XCTUnwrap(rows.first)
            let after = books.appendingPathComponent(row.localFileName)
            XCTAssertEqual(after == before, mode == "healthy")
            XCTAssertEqual(row.lastReadProgress, 0.63)
            XCTAssertEqual(row.lastReadLocatorJSON, json)
            XCTAssertEqual(try verify.fetch(FetchDescriptor<ReadingBookmarkRecord>()).map(\.id), [bookmark.id])
            let notes = try verify.fetch(FetchDescriptor<ReadingAnnotationRecord>())
            XCTAssertEqual(notes.map(\.id), [note.id])
            XCTAssertEqual(notes.first?.noteText, "备份之后")
            let modified = try diskIdentity(after)
            let reopened = try await read(row)
            XCTAssertEqual(reopened.count, pages.count)
            XCTAssertEqual(try Data(contentsOf: after), bytes)
            XCTAssertEqual(try diskIdentity(after), modified)
            if let previous {
                XCTAssertEqual(try Data(contentsOf: before), previous)
                let kept = try diskIdentity(before)
                XCTAssertEqual(kept, time)
                print("MTIME-QA \(kind) \(mode) before=\(time ?? "-") after=\(kept)")
            }
            print("REPAIR-QA \(kind) \(mode) links=\(reopened.count) progress=\(row.lastReadProgress) notes=\(notes.count)")
        }
        if deflateOnly {
            XCTAssertEqual(try diskIdentity(source), originalTime)
            XCTAssertEqual(try Data(contentsOf: source), originalSource)
        }
        if let source = ScreenshotComicSource(rawValue: kind) {
            let target = try await importer.screenshotComicAppendTarget(
                localFileName: book.localFileName, record: store.record(for: book.id)
            )
            let newer = try await importer.writeScreenshotComic(
                [try picture(3)], webtoon: false, title: kind, language: "ja",
                direction: .rightToLeft, source: source, appendingTo: target
            )
            XCTAssertTrue(store.save(newer.record, for: book.id))
            book.localFileName = newer.archive.localFileName
            try context.save()
            let path = books.appendingPathComponent(book.localFileName)
            let payload = try Data(contentsOf: path)
            let time = try diskIdentity(path)
            XCTAssertNotEqual(payload, bytes)
            _ = try await service.importArchive(from: archive, context: context)
            XCTAssertEqual(book.localFileName, newer.archive.localFileName)
            let kept = try await read(book)
            XCTAssertEqual(kept.count, 4)
            XCTAssertEqual(store.record(for: book.id)?.pages.count, 4)
            XCTAssertEqual(try Data(contentsOf: path), payload)
            XCTAssertEqual(try diskIdentity(path), time)
            print("REPAIR-QA \(kind) newer links=\(kept.count)")
        }
    }

    private func checkLegacyComic(_ kind: String, source: URL, bytes: Data, root: URL) async throws {
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let files = FileManager.default
        let service = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        let container = try makeContainer()
        let context = container.mainContext
        _ = try await service.importArchive(from: source, context: context)
        let row = try XCTUnwrap(context.fetch(FetchDescriptor<BookRecord>()).first)
        let books = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books
        // Reproduce 38ff37a's uniqueRestoredName on the restored bytes.
        XCTAssertTrue(row.localFileName.hasSuffix(kind == "cbz" ? "-direct.cbz" : "-converted.cbz"))
        let name = UUID().uuidString.lowercased() + ".cbz"
        try files.moveItem(at: books.appendingPathComponent(row.localFileName), to: books.appendingPathComponent(name))
        row.localFileName = name
        try context.save()
        let good = root.appendingPathComponent("good." + LibraryBackupService.fileExtension)
        try await legacyCopy(context: context, root: root, at: good)
        let goodBytes = try Data(contentsOf: good)
        let exported = root.appendingPathComponent("separate." + LibraryBackupService.fileExtension)
        _ = try await service.exportArchive(context: context, to: exported)
        let reader = EPUBImportService(rootDirectoryURL: root)
        let original = try await reader.libraryComicPages(localFileName: name).fingerprints
        XCTAssertEqual(original.count, 3)
        XCTAssertNotEqual(original[0], original[1])
        var contents = [String: Data]()
        let archive = try await Archive(url: books.appendingPathComponent(name), accessMode: .read)
        for entry in try await archive.entries() {
            let temp = root.appendingPathComponent(UUID().uuidString)
            let crc = try await archive.extract(entry, to: temp)
            XCTAssertEqual(crc, entry.checksum)
            contents[entry.path] = try Data(contentsOf: temp)
        }
        let pages = contents.keys.filter { $0 != "ComicInfo.xml" }.sorted()
        guard pages.count == 3 else { return XCTFail("Expected three different pictures") }
        let limits = LibraryBackupPolicy(automaticEnabled: true, intervalDays: 7, retentionDays: 0,
            maximumBackupCount: 1, maximumTotalBytes: 0, automaticScopes: [.library], lastAutomaticBackupAt: nil)
        func protectLastGood(_ candidate: URL, _ label: String) async throws {
            let folder = root.appendingPathComponent("vault-" + label)
            try files.createDirectory(at: folder, withIntermediateDirectories: true)
            let kept = folder.appendingPathComponent("original." + LibraryBackupService.fileExtension)
            try files.copyItem(at: source, to: kept)
            let saved = try Data(contentsOf: kept)
            // Give the candidate an unambiguously newer manifest date.
            let newer = folder.appendingPathComponent("newer." + LibraryBackupService.fileExtension)
            try await legacyCopy(context: context, root: root, at: newer, date: Date().addingTimeInterval(3600))
            let vault = LibraryBackupVault(backupDirectoryURL: folder, libraryRootDirectoryURL: root, defaults: defaults)
            let listed = try await vault.listBackups()
            XCTAssertEqual(listed.map(\.url.lastPathComponent), [newer.lastPathComponent, kept.lastPathComponent])
            let result = try await vault.prune(using: limits)
            XCTAssertEqual(result.removedCount, 0)
            XCTAssertEqual(try Data(contentsOf: kept), saved)
            XCTAssertTrue(files.fileExists(atPath: candidate.path))
            print("LEGACY-VAULT kind=\(kind) case=\(label) candidates=\(listed.count) removed=\(result.removedCount) good=unchanged")
        }
        if kind == "epub" {
            try await protectLastGood(good, "inferred")
            do {
                _ = try await service.exportArchive(context: context, to: good)
                XCTFail("An inferred conversion cannot replace the only verified backup")
            } catch LibraryBackupError.invalidBackupCopy(let title) { XCTAssertEqual(title, row.title) }
            XCTAssertEqual(try Data(contentsOf: good), goodBytes)
        }
        if kind == "epub" {
            // Only exchange two payloads. Keep the original numbered names,
            // stored image entries, deflated metadata and page count.
            let local = books.appendingPathComponent(name)
            let swapped = root.appendingPathComponent("same-layout.cbz")
            var reordered = contents
            reordered[pages[0]] = contents[pages[1]]
            reordered[pages[1]] = contents[pages[0]]
            try await createArchive(at: swapped, entries: reordered, storeImages: true)
            let copy = try await Archive(url: swapped, accessMode: .read)
            let beforeLayout = try await archive.entries().map { "\($0.path)|\($0.isCompressed)" }
            let afterLayout = try await copy.entries().map { "\($0.path)|\($0.isCompressed)" }
            XCTAssertEqual(beforeLayout, afterLayout)
            let changed = try Data(contentsOf: swapped)
            try changed.write(to: local, options: .atomic)
            let version = try diskIdentity(local)
            let inverted = [original[1], original[0], original[2]]
            let decoded = try await reader.libraryComicPages(localFileName: name)
            XCTAssertEqual(decoded.fingerprints, inverted)
            let separate = root.appendingPathComponent("unverified." + LibraryBackupService.fileExtension)
            let saved = try await service.exportArchive(context: context, to: separate)
            XCTAssertEqual(saved.unverifiedOrder, [row.title])
            XCTAssertFalse(saved.comicOrderWarning.isEmpty)
            try await protectLastGood(separate, "same-layout")
            let unchanged = try Data(contentsOf: separate)
            do {
                _ = try await service.exportArchive(context: context, to: good)
                XCTFail("An ambiguous copy must not replace an existing archive")
            } catch LibraryBackupError.invalidBackupCopy(let title) { XCTAssertEqual(title, row.title) }
            XCTAssertEqual(try Data(contentsOf: good), goodBytes)
            // A lone old copy has no trusted page list. Preserve it for
            // recovery, report the ambiguity, and never use it for pruning.
            for (suffix, input, expected) in [("original", good, original), ("swapped", separate, inverted)] {
                let target = root.appendingPathComponent("empty-" + suffix)
                let fresh = try makeContainer()
                let restore = LibraryBackupService(rootDirectoryURL: target, defaults: defaults)
                let result = try await restore.importArchive(from: input, context: fresh.mainContext)
                XCTAssertEqual(result.archive.unverifiedOrder, [row.title])
                let restored = try XCTUnwrap(fresh.mainContext.fetch(FetchDescriptor<BookRecord>()).first)
                let hashes = try await EPUBImportService(rootDirectoryURL: target)
                    .libraryComicPages(localFileName: restored.localFileName).fingerprints
                XCTAssertEqual(hashes, expected)
                print("ORDER-QA empty=\(suffix) warning=true pages=\(hashes)")
            }
            for input in [source, good] {
                do {
                    _ = try await service.importArchive(from: input, context: context)
                    XCTFail("A different page sequence must not count as repaired")
                } catch LibraryBackupError.conflictingComicPages(let title) { XCTAssertEqual(title, row.title) }
                XCTAssertEqual(try diskIdentity(local), version)
                XCTAssertEqual(try Data(contentsOf: local), changed)
                XCTAssertEqual(try Data(contentsOf: good), goodBytes)
                let actual = try await reader.libraryComicPages(localFileName: name).fingerprints
                XCTAssertEqual(actual, inverted)
            }
            try bytes.write(to: local, options: .atomic)
            let clean = try diskIdentity(local)
            do {
                _ = try await service.importArchive(from: separate, context: context)
                XCTFail("Do not replace intact pages with an ambiguous swapped copy")
            } catch LibraryBackupError.conflictingComicPages(let title) { XCTAssertEqual(title, row.title) }
            XCTAssertEqual(try Data(contentsOf: separate), unchanged)
            XCTAssertEqual(try Data(contentsOf: local), bytes)
            XCTAssertEqual(try diskIdentity(local), clean)
            let last = try await reader.libraryComicPages(localFileName: name).fingerprints
            XCTAssertEqual(last, original)
            _ = try await service.importArchive(from: good, context: context)
            print("ORDER-QA existing=both-directions conflicts=3 sameOrder=accepted layout=\(afterLayout) originals=unchanged")
        }
        for variant in ["swap", "gap"] {
            let path = books.appendingPathComponent(row.localFileName)
            XCTAssertNotNil(UUID(uuidString: path.deletingPathExtension().lastPathComponent))
            XCTAssertEqual(path.pathExtension, "cbz")
            var entries = contents
            if variant == "swap" {
                entries[pages[0]] = contents[pages[1]]
                entries[pages[1]] = contents[pages[0]]
            } else { entries[pages[1]] = nil }
            let repacked = root.appendingPathComponent(variant + ".cbz")
            try await createArchive(at: repacked, entries: entries, storeImages: variant == "gap")
            let broken = try Data(contentsOf: repacked)
            try broken.write(to: path, options: .atomic)
            let version = try diskIdentity(path)
            let actual = try await reader.libraryComicPages(localFileName: row.localFileName).fingerprints
            XCTAssertEqual(actual, variant == "swap" ? [original[1], original[0], original[2]] : [original[0], original[2]])
            let bad = root.appendingPathComponent(variant + "." + LibraryBackupService.fileExtension)
            try await rejectedExportAndLegacyCopy(service, context: context, root: root, bad: bad)
            try await protectLastGood(bad, variant)
            for existing in [false, true] {
                let target = existing ? root : root.appendingPathComponent("fresh-" + variant)
                let db = existing ? container : try makeContainer()
                let restore = LibraryBackupService(rootDirectoryURL: target, defaults: defaults)
                let folder = try LibraryPaths.prepareDirectories(rootDirectoryURL: target).books
                let prior = try files.contentsOfDirectory(atPath: folder.path).sorted()
                do {
                    _ = try await restore.importArchive(from: bad, context: db.mainContext)
                    XCTFail("Previously repacked legacy backup accepted")
                } catch LibraryBackupError.unverifiedBook(let title) { XCTAssertEqual(title, row.title) }
                XCTAssertEqual(try db.mainContext.fetchCount(FetchDescriptor<BookRecord>()), existing ? 1 : 0)
                XCTAssertEqual(try files.contentsOfDirectory(atPath: folder.path).sorted(), prior)
                XCTAssertEqual(try diskIdentity(path), version)
                _ = try await restore.importArchive(from: existing ? good : exported, context: db.mainContext)
                let check = ModelContext(db)
                let rows = try check.fetch(FetchDescriptor<BookRecord>())
                XCTAssertEqual(rows.count, 1)
                let repaired = try XCTUnwrap(rows.first)
                if existing { XCTAssertEqual(repaired.id, row.id) }
                XCTAssertEqual(try Data(contentsOf: folder.appendingPathComponent(repaired.localFileName)), bytes)
                let opened = try await EPUBImportService(rootDirectoryURL: target)
                    .libraryComicPages(localFileName: repaired.localFileName)
                XCTAssertEqual(opened.fingerprints, original)
                XCTAssertEqual(try diskIdentity(path), version)
                XCTAssertEqual(try Data(contentsOf: path), broken)
                print("LEGACY-CBZ kind=\(kind) file=\(path.lastPathComponent) change=\(variant) decoded=\(actual.count) existing=\(existing) export=rejected bad=rejected good=restored pages=\(opened.fingerprints.count) original=unchanged")
            }
        }
    }

    private func checkComicArchives(
        kind: String, root: URL, book: BookRecord, container: ModelContainer,
        service: LibraryBackupService, bytes: Data, note: ReadingAnnotationRecord, bookmark: ReadingBookmarkRecord
    ) async throws {
        let context = container.mainContext
        let files = FileManager.default
        let good = root.appendingPathComponent("with-marks." + LibraryBackupService.fileExtension)
        let bad = root.appendingPathComponent("damaged." + LibraryBackupService.fileExtension)
        let books = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books
        let path = books.appendingPathComponent(book.localFileName)
        let originalName = book.localFileName
        _ = try await service.exportArchive(context: context, to: good)
        let archive = try await Archive(url: path, accessMode: .read)
        var entries = [String: Data]()
        for entry in try await archive.entries() where entry.type == .file {
            let temp = root.appendingPathComponent(UUID().uuidString)
            let crc = try await archive.extract(entry, to: temp)
            XCTAssertEqual(crc, entry.checksum)
            entries[entry.path] = try Data(contentsOf: temp)
        }
        let pages = entries.keys.filter { $0 != "ComicInfo.xml" }.sorted()
        guard pages.count == 3 else { return XCTFail("Expected a three-page CBZ") }
        if kind == "epub" {
            // The container, table of contents and checksums remain valid.
            entries[pages[1]] = Data("not an image".utf8)
        } else {
            // Both pictures still decode. Only the source hash or the
            // saved page-by-page hashes distinguish this from the original.
            let first = try XCTUnwrap(entries[pages[0]])
            XCTAssertNotEqual(first, entries[pages[1]])
            entries[pages[0]] = entries[pages[1]]
            entries[pages[1]] = first
        }
        let repacked = root.appendingPathComponent("repacked.cbz")
        try await createArchive(at: repacked, entries: entries)
        let broken = try Data(contentsOf: repacked)
        XCTAssertNotEqual(broken, bytes)
        try broken.write(to: path, options: .atomic)
        let prior = try diskIdentity(path)
        try await rejectedExportAndLegacyCopy(service, context: context, root: root, bad: bad)
        let kept = ScreenshotComicStore(rootDirectoryURL: root).record(for: book.id)
        if kind == "screenshot" || kind == "photo" { XCTAssertEqual(kept?.pages.count, 3) }
        for existing in [false, true] {
            let target = existing ? root : root.appendingPathComponent("empty-comic")
            let targetDB = existing ? container : try makeContainer()
            let destination = existing ? service : LibraryBackupService(rootDirectoryURL: target, defaults: isolatedDefaults())
            let folder = try LibraryPaths.prepareDirectories(rootDirectoryURL: target).books
            let contents = try files.contentsOfDirectory(atPath: folder.path).sorted()
            do {
                _ = try await destination.importArchive(from: bad, context: targetDB.mainContext)
                XCTFail("Unreadable or mismatched comic was restored")
            } catch LibraryBackupError.unverifiedBook(let title) {
                XCTAssertEqual(title, book.title)
            }
            let previous = ModelContext(targetDB)
            XCTAssertEqual(try previous.fetchCount(FetchDescriptor<BookRecord>()), existing ? 1 : 0)
            XCTAssertEqual(try previous.fetchCount(FetchDescriptor<ReadingAnnotationRecord>()), existing ? 1 : 0)
            XCTAssertEqual(try files.contentsOfDirectory(atPath: folder.path).sorted(), contents)
            XCTAssertEqual(book.localFileName, originalName)
            XCTAssertEqual(try Data(contentsOf: path), broken)
            XCTAssertEqual(try diskIdentity(path), prior)
            _ = try await destination.importArchive(from: good, context: targetDB.mainContext)
            let check = ModelContext(targetDB)
            let rows = try check.fetch(FetchDescriptor<BookRecord>())
            XCTAssertEqual(rows.count, 1)
            let row = try XCTUnwrap(rows.first)
            XCTAssertEqual(row.fileFingerprint, book.fileFingerprint)
            XCTAssertNotEqual(row.localFileName, originalName)
            if kind == "cbz" { XCTAssertTrue(row.localFileName.hasSuffix("-direct.cbz")) }
            let notes = try check.fetch(FetchDescriptor<ReadingAnnotationRecord>())
            let marks = try check.fetch(FetchDescriptor<ReadingBookmarkRecord>())
            XCTAssertEqual(notes.count, 1)
            XCTAssertEqual(notes.first?.noteText, note.noteText)
            XCTAssertEqual(notes.first?.bookID, row.id)
            XCTAssertEqual(marks.count, 1)
            XCTAssertEqual(marks.first?.bookID, row.id)
            let locator = try Locator(jsonString: bookmark.locatorJSON)
            XCTAssertTrue(ReadingBookmarkStore(modelContext: check).isBookmarked(bookID: row.id, locator: locator))
            if existing {
                XCTAssertEqual(notes.first?.id, note.id)
                XCTAssertEqual(marks.first?.id, bookmark.id)
                XCTAssertEqual(marks.first?.createdAt, bookmark.createdAt)
            }
            let restored = folder.appendingPathComponent(row.localFileName)
            let version = try diskIdentity(restored)
            let loaded = try await EPUBImportService(rootDirectoryURL: target).libraryComicPages(localFileName: row.localFileName)
            XCTAssertEqual(loaded.fingerprints.count, 3)
            XCTAssertEqual(try Data(contentsOf: restored), bytes)
            XCTAssertEqual(try diskIdentity(restored), version)
            if let kept {
                XCTAssertEqual(loaded.fingerprints, kept.pages.map(\.sha256))
                XCTAssertEqual(ScreenshotComicStore(rootDirectoryURL: target).record(for: row.id), kept)
            }
            XCTAssertEqual(try diskIdentity(path), prior)
            XCTAssertEqual(try Data(contentsOf: path), broken)
            print("COMIC-QA kind=\(kind) existing=\(existing) bad=rejected good=opened pages=\(loaded.fingerprints.count) notes=\(notes.count) bookmarks=\(marks.count) original=unchanged")
        }
    }

    func testDirectEPUBSourceDigestOnRestore() async throws { try await checkDirectRestore(.epub) }
    func testDirectPDFSourceDigestOnRestore() async throws { try await checkDirectRestore(.pdf) }

    private func checkDirectRestore(_ format: BookFormat) async throws {
        let root = temporaryDirectory()
        let defaults = isolatedDefaults()
        let files = FileManager.default
        defer { clear(defaults); try? files.removeItem(at: root) }
        let books = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books
        let source = root.appendingPathComponent("原书.\(format.rawValue)")
        if format == .epub {
            try await writeVerticalJapaneseEPUB(to: source)
        } else {
            try UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 320, height: 480)).writePDF(to: source) { c in
                for page in 1 ... 2 {
                    c.beginPage()
                    NSString(string: "Library page \(page)").draw(at: CGPoint(x: 30, y: 50), withAttributes: [
                        .font: UIFont.systemFont(ofSize: 20)
                    ])
                }
            }
        }
        let original = try Data(contentsOf: source)
        let identity = try diskIdentity(source)
        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: source, existingFingerprints: [])
        XCTAssertEqual(imported.sourceFormat, format)
        XCTAssertEqual(imported.fileFingerprint, EPUBImportService.sha256Hex(original))
        let book = BookRecord(title: imported.title, author: imported.author, sourceFormat: imported.sourceFormat.rawValue,
                              localFileName: imported.localFileName, coverFileName: imported.coverFileName,
                              fileFingerprint: imported.fileFingerprint)
        let container = try makeContainer()
        let db = container.mainContext
        db.insert(book)
        try db.save()
        let service = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        let good = root.appendingPathComponent("good." + LibraryBackupService.fileExtension)
        let bad = root.appendingPathComponent("bad." + LibraryBackupService.fileExtension)
        let path = books.appendingPathComponent(book.localFileName)
        XCTAssertEqual(try Data(contentsOf: path), original)
        _ = try await service.exportArchive(context: db, to: good, options: .full)
        let broken = Data(repeating: 0x62, count: original.count)
        try broken.write(to: path, options: .atomic)
        try await rejectedExportAndLegacyCopy(service, context: db, root: root, bad: bad)
        let json = try XCTUnwrap(makeLocator().readerJSONString)
        book.lastOpenedAt = Date()
        book.lastReadLocatorJSON = json
        book.lastReadProgress = 0.71
        let mark = ReadingBookmarkRecord(bookmarkKey: "later", bookID: book.id, bookTitle: book.title,
            locatorJSON: json, chapterTitle: "", progress: 0.71)
        let note = ReadingAnnotationRecord(annotationKey: "note", bookID: book.id, bookTitle: book.title,
            locatorJSON: json, selectedText: "page", noteText: "比两份备份都新", chapterTitle: "", progress: 0.71)
        db.insert(mark)
        db.insert(note)
        try db.save()

        func verifyShelf() throws {
            let check = ModelContext(container)
            let records = try check.fetch(FetchDescriptor<BookRecord>())
            XCTAssertEqual(records.map(\.id), [book.id])
            let row = try XCTUnwrap(records.first)
            XCTAssertEqual(row.localFileName, book.localFileName)
            XCTAssertEqual(row.fileFingerprint, imported.fileFingerprint)
            XCTAssertEqual(row.lastReadProgress, 0.71)
            XCTAssertEqual(row.lastReadLocatorJSON, json)
            XCTAssertEqual(try check.fetch(FetchDescriptor<ReadingBookmarkRecord>()).map(\.id), [mark.id])
            let notes = try check.fetch(FetchDescriptor<ReadingAnnotationRecord>())
            XCTAssertEqual(notes.map(\.id), [note.id])
            XCTAssertEqual(notes.first?.noteText, "比两份备份都新")
        }
        for state in ["damaged", "missing", "healthy"] {
            let before = books.appendingPathComponent(book.localFileName)
            if state == "missing" { try files.removeItem(at: before) }
            let old = state == "missing" ? nil : try diskIdentity(before)
            let prior = try files.contentsOfDirectory(atPath: books.path).sorted()
            do {
                _ = try await service.importArchive(from: bad, context: db)
                XCTFail("A digest of the already damaged file cannot authenticate the original")
            } catch let error as LibraryBackupError {
                guard case .unverifiedBook(let name) = error else { return XCTFail("\(error)") }
                XCTAssertEqual(name, imported.title)
                XCTAssertTrue(error.localizedDescription.contains(imported.title))
                print("DIRECT-QA \(format.rawValue) \(state) bad=rejected name=\(name)")
            }
            try verifyShelf()
            XCTAssertEqual(book.localFileName, before.lastPathComponent)
            XCTAssertEqual(try files.contentsOfDirectory(atPath: books.path).sorted(), prior)
            if let old {
                XCTAssertEqual(try diskIdentity(before), old)
                XCTAssertEqual(try Data(contentsOf: before), state == "healthy" ? original : broken)
            }
            _ = try await service.importArchive(from: good, context: db)
            try verifyShelf()
            let current = books.appendingPathComponent(book.localFileName)
            XCTAssertEqual(current == before, state == "healthy")
            let currentID = try diskIdentity(current)
            let reader = EPUBPublicationService(rootDirectoryURL: root)
            let pub = try await reader.open(book: book)
            XCTAssertFalse(pub.readingOrder.isEmpty)
            pub.close()
            reader.finishBookFileAccess()
            XCTAssertEqual(try Data(contentsOf: current), original)
            XCTAssertEqual(try diskIdentity(current), currentID)
            if let old {
                XCTAssertEqual(try diskIdentity(before), old)
                XCTAssertEqual(try Data(contentsOf: before), state == "healthy" ? original : broken)
            }
            print("DIRECT-QA \(format.rawValue) \(state) good=opened switched=\(before != current) progress=\(book.lastReadProgress)")
        }
        let empty = try makeContainer()
        let other = LibraryBackupService(rootDirectoryURL: root.appendingPathComponent("empty"), defaults: defaults)
        do {
            _ = try await other.importArchive(from: bad, context: empty.mainContext)
            XCTFail("A broken copy must not enter an empty shelf")
        } catch LibraryBackupError.unverifiedBook(let name) {
            XCTAssertEqual(name, imported.title)
        }
        XCTAssertEqual(try empty.mainContext.fetchCount(FetchDescriptor<BookRecord>()), 0)
        XCTAssertEqual(try diskIdentity(source), identity)
        XCTAssertEqual(try Data(contentsOf: source), original)
        print("DIRECT-QA \(format.rawValue) empty=rejected source=unchanged")
    }

    func testRejectedConvertedRepairNamesBookAndRollsBackFiles() async throws {
        let root = temporaryDirectory()
        let defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        let books = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books
        let source = root.appendingPathComponent("雨天.txt")
        try "雨の日は家で本を読みます。".write(to: source, atomically: true, encoding: .utf8)
        let item = try await EPUBImportService(rootDirectoryURL: root).importBook(from: source, existingFingerprints: [])
        let book = BookRecord(title: "雨天", author: "", sourceFormat: item.sourceFormat.rawValue,
                              localFileName: item.localFileName, fileFingerprint: item.fileFingerprint)
        let container = try makeContainer()
        let db = container.mainContext
        db.insert(book)
        try db.save()
        let path = books.appendingPathComponent(item.localFileName)
        let service = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        let good = root.appendingPathComponent("good." + LibraryBackupService.fileExtension)
        let bad = root.appendingPathComponent("bad." + LibraryBackupService.fileExtension)
        _ = try await service.exportArchive(context: db, to: good, options: .full)
        let broken = Data("truncated".utf8)
        try broken.write(to: path, options: .atomic)
        try await rejectedExportAndLegacyCopy(service, context: db, root: root, bad: bad)
        let before = try FileManager.default.contentsOfDirectory(atPath: books.path).sorted()
        var reached = false
        do {
            _ = try await service.importArchive(from: bad, context: db)
            XCTFail("A matching digest for an unreadable conversion is insufficient")
        } catch let error as LibraryBackupError {
            guard case .unverifiedBook("雨天") = error else { return XCTFail("\(error)") }
            XCTAssertTrue(error.localizedDescription.contains("雨天"))
            print("REPAIR-QA warning=\(error.localizedDescription)")
        }
        do {
            _ = try await service.importArchive(from: good, context: db) { _ in
                reached = true
                XCTAssertNotEqual(book.localFileName, item.localFileName)
                throw CocoaError(.fileWriteOutOfSpace)
            }
            XCTFail("The failed save must undo the change of file")
        } catch LibraryBackupError.storageUnavailable {}
        XCTAssertTrue(reached)
        XCTAssertFalse(db.hasChanges)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: books.path).sorted(), before)
        XCTAssertEqual(book.localFileName, item.localFileName)
        let saved = try ModelContext(container).fetch(FetchDescriptor<BookRecord>()).map(\.localFileName)
        XCTAssertEqual(saved, [item.localFileName])
        print("ROLLBACK-QA retained=\(book.localFileName) saved=\(saved) original=\(item.localFileName)")
        XCTAssertEqual(try Data(contentsOf: path), broken)
        _ = try await service.importArchive(from: good, context: db)
        XCTAssertNotEqual(book.localFileName, item.localFileName)
        XCTAssertEqual(try Data(contentsOf: path), broken)
        let result = try ModelContext(container).fetch(FetchDescriptor<BookRecord>()).map(\.localFileName)
        XCTAssertEqual(result, [book.localFileName])
        let reader = EPUBPublicationService(rootDirectoryURL: root)
        let pub = try await reader.open(book: book)
        XCTAssertFalse(pub.readingOrder.isEmpty)
        pub.close()
        reader.finishBookFileAccess()
    }

#if DEBUG
    func testLargeDuplicateBooksHashOffMainWithMainQueueProgress() async throws {
        let root = temporaryDirectory()
        let defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        let books = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books
        let container = try makeContainer()
        let db = container.mainContext
        let size: Int64 = 32 * 1024 * 1024
        var samples: [(URL, String, Date, Int)] = []
        for i in 1 ... 3 {
            let path = books.appendingPathComponent("large-\(i).epub")
            try await writeVerticalJapaneseEPUB(to: path, uncompressedTestBytes: size)
            let data = try Data(contentsOf: path)
            let sha = EPUBImportService.sha256Hex(data)
            let time = try XCTUnwrap(path.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate)
            db.insert(BookRecord(title: "large \(i)", author: "", localFileName: path.lastPathComponent, fileFingerprint: sha))
            samples.append((path, sha, time, data.count))
        }
        try db.save()
        let archive = root.appendingPathComponent("large." + LibraryBackupService.fileExtension)
        var service = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        _ = try await service.exportArchive(context: db, to: archive, options: LibraryBackupOptions(scopes: [.library]))
        let probe = RestoreDigestProbe()
        service.digestChunkObserver = { probe.chunk($0, $1, $2) }
        _ = try await service.importArchive(from: archive, context: db)
        let stats = probe.snapshot()
        let names = Set(try db.fetch(FetchDescriptor<BookRecord>()).map(\.localFileName))
        XCTAssertEqual(stats.count, 6)
        XCTAssertEqual(stats.values.reduce(0) { $0 + $1.bytes }, 2 * samples.reduce(0) { $0 + $1.3 })
        for (path, stat) in stats {
            print("DIGEST-QA \(path.lastPathComponent) bytes=\(stat.bytes) chunks=\(stat.chunks) main=\(stat.main) mainBetweenChunks=\(stat.responsive) ms=\(Int(1000 * (stat.last - stat.start)))")
            XCTAssertGreaterThanOrEqual(stat.bytes, Int(size))
            XCTAssertEqual(stat.main, 0)
            XCTAssertGreaterThan(stat.responsive, 0)
        }
        for (path, sha, time, count) in samples {
            XCTAssertTrue(names.contains(path.lastPathComponent))
            XCTAssertEqual(stats[path]?.bytes, count)
            XCTAssertEqual(EPUBImportService.sha256Hex(try Data(contentsOf: path)), sha)
            XCTAssertEqual(try path.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate, time)
        }
    }
#endif

    func testExportRefusesMissingRequiredPublication() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let container = try makeContainer()
        let context = container.mainContext
        context.insert(
            BookRecord(
                title: "缺少文件",
                author: "作者",
                localFileName: "missing.epub",
                fileFingerprint: "missing-publication"
            )
        )
        try context.save()

        do {
            _ = try await LibraryBackupService(
                rootDirectoryURL: workspace.appendingPathComponent("library")
            ).exportArchive(
                context: context,
                to: workspace.appendingPathComponent(
                    "invalid.\(LibraryBackupService.fileExtension)"
                ),
                options: LibraryBackupOptions(scopes: [.library])
            )
            XCTFail("A full publication backup must not silently omit a book.")
        } catch let error as LibraryBackupError {
            guard case .missingBookFile = error else {
                return XCTFail("Unexpected backup error: \(error)")
            }
        }
    }

    func testFailedExportPreservesExistingDestinationAndLeavesNoPartialFile() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let container = try makeContainer()
        let context = container.mainContext
        context.insert(
            BookRecord(
                title: "缺少文件",
                author: "作者",
                localFileName: "missing.epub",
                fileFingerprint: "missing-publication-existing-destination"
            )
        )
        try context.save()

        let destination = workspace.appendingPathComponent(
            "existing.\(LibraryBackupService.fileExtension)"
        )
        try FileManager.default.createDirectory(
            at: workspace,
            withIntermediateDirectories: true
        )
        let original = Data("previous-valid-backup".utf8)
        try original.write(to: destination)

        do {
            _ = try await LibraryBackupService(
                rootDirectoryURL: workspace.appendingPathComponent("library")
            ).exportArchive(
                context: context,
                to: destination,
                options: LibraryBackupOptions(scopes: [.library])
            )
            XCTFail("The missing publication must fail the replacement export.")
        } catch let error as LibraryBackupError {
            guard case .missingBookFile = error else {
                return XCTFail("Unexpected backup error: \(error)")
            }
        }

        XCTAssertEqual(try Data(contentsOf: destination), original)
        let partials = try FileManager.default.contentsOfDirectory(
            at: workspace,
            includingPropertiesForKeys: nil
        ).filter { $0.lastPathComponent.hasSuffix(".partial") }
        XCTAssertTrue(partials.isEmpty)
    }

    func testRestoreValidatesPublicationEvenWhenMatchingBookAlreadyExists() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let sourceContainer = try makeContainer()
        sourceContainer.mainContext.insert(
            BookRecord(
                title: "同一本书",
                author: "作者",
                localFileName: "source.epub",
                fileFingerprint: "existing-corrupt-check"
            )
        )
        try sourceContainer.mainContext.save()
        var snapshot = try LibraryBackupService.snapshot(
            context: sourceContainer.mainContext,
            options: LibraryBackupOptions(scopes: [.library])
        )
        let expectedData = Data("expected-publication".utf8)
        let expectedHash = SHA256.hash(data: expectedData)
            .map { String(format: "%02x", $0) }
            .joined()
        snapshot.records.books[0].archivedFileSHA256 = expectedHash
        snapshot.records.books[0].archivedFileSize = Int64(expectedData.count)

        let archiveURL = workspace.appendingPathComponent(
            "corrupt-existing.\(LibraryBackupService.fileExtension)"
        )
        let manifest = BackupManifest(
            version: 2,
            createdAt: Date(),
            appVersion: "test",
            appBuild: "1",
            summary: snapshot.summary,
            scopes: [.library]
        )
        try await createArchive(
            at: archiveURL,
            entries: [
                "manifest.json": try backupEncoder().encode(manifest),
                "records.json": try backupEncoder().encode(snapshot.records),
                "Books/source.epub": Data("corrupted-publication".utf8),
            ]
        )

        let targetContainer = try makeContainer()
        targetContainer.mainContext.insert(
            BookRecord(
                title: "本机已有书",
                author: "作者",
                localFileName: "existing.epub",
                fileFingerprint: "existing-corrupt-check"
            )
        )
        try targetContainer.mainContext.save()

        do {
            _ = try await LibraryBackupService(
                rootDirectoryURL: workspace.appendingPathComponent("target")
            ).importArchive(
                from: archiveURL,
                context: targetContainer.mainContext
            )
            XCTFail("A matching local book must not bypass archive integrity checks.")
        } catch let error as LibraryBackupError {
            guard case .archiveUnreadable = error else {
                return XCTFail("Unexpected restore error: \(error)")
            }
        }
        XCTAssertEqual(
            try targetContainer.mainContext.fetch(
                FetchDescriptor<BookRecord>()
            ).count,
            1
        )
    }

    func testPolicyDueDateHonorsEnabledIntervalAndLastSuccess() {
        let now = Date(timeIntervalSince1970: 1_000_000)
        var policy = LibraryBackupPolicy(
            automaticEnabled: true,
            intervalDays: 7,
            retentionDays: 30,
            maximumBackupCount: 5,
            maximumTotalBytes: 1_000,
            automaticScopes: [.settings],
            lastAutomaticBackupAt: nil
        )
        XCTAssertTrue(policy.isDue(at: now))

        policy.lastAutomaticBackupAt = now.addingTimeInterval(-6 * 86_400)
        XCTAssertFalse(policy.isDue(at: now))
        policy.lastAutomaticBackupAt = now.addingTimeInterval(-7 * 86_400)
        XCTAssertTrue(policy.isDue(at: now))
        policy.automaticEnabled = false
        XCTAssertFalse(policy.isDue(at: now))
    }

    func testDamagedLibraryCannotPublishOrRetireTheLastWorkingBackups() async throws {
        let root = temporaryDirectory()
        let defaults = isolatedDefaults()
        let files = FileManager.default
        defer { clear(defaults); try? files.removeItem(at: root) }
        let folder = root.appendingPathComponent("vault", isDirectory: true)
        try files.createDirectory(at: folder, withIntermediateDirectories: true)
        try LibraryBackupDirectoryStore(defaults: defaults).selectDirectory(folder)
        let settings = LibraryBackupPolicyStore(defaults: defaults)
        settings.automaticEnabled = true
        settings.intervalDays = 1
        settings.maximumBackupCount = 2
        settings.retentionDays = 0
        settings.maximumTotalBytes = 0
        let last = Date().addingTimeInterval(-172_800)
        settings.markAutomaticSuccess(at: last)
        XCTAssertTrue(settings.policy.isDue())
        XCTAssertTrue(settings.policy.options.includes(.library))
        let vault = LibraryBackupVault(libraryRootDirectoryURL: root, defaults: defaults)
        let source = try await writeVerticalJapaneseEPUB(to: root.appendingPathComponent("clean.epub"))
        let imported = try await EPUBImportService(rootDirectoryURL: root).importBook(from: source, existingFingerprints: [])
        let book = BookRecord(title: "月夜", author: "", localFileName: imported.localFileName,
                              coverFileName: imported.coverFileName, fileFingerprint: imported.fileFingerprint)
        let db = try makeContainer()
        let context = db.mainContext
        context.insert(book)
        let mark = ReadingAnnotationRecord(annotationKey: "kept", bookID: book.id, bookTitle: book.title,
            locatorJSON: try XCTUnwrap(makeLocator().readerJSONString), selectedText: "夜", noteText: "原批注",
            chapterTitle: "", progress: 0.5)
        context.insert(mark)
        try context.save()
        let path = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books.appendingPathComponent(book.localFileName)
        let original = try Data(contentsOf: path)
        var kept: [URL: Data] = [:]
        for _ in 1...2 {
            let info = try await vault.createBackup(context: context, options: .full, kind: .manual)
            kept[info.url] = try Data(contentsOf: info.url)
        }
        func checkOriginals() throws {
            XCTAssertEqual(kept.count, 2)
            for (url, bytes) in kept { XCTAssertEqual(try Data(contentsOf: url), bytes) }
        }
        let badBytes = Data(repeating: 0, count: original.count)
        try badBytes.write(to: path, options: .atomic)
        let badIdentity = try diskIdentity(path)
        let message = "《月夜》未通过校验，本次没有生成备份。已有备份已保留。"
        for turn in 1...2 {
            await LibraryBackupAutomation.shared.performIfDue(context: context, defaults: defaults, libraryRootDirectoryURL: root)
            let current = LibraryBackupPolicyStore(defaults: defaults)
            XCTAssertEqual(current.lastAutomaticBackupAt, last)
            XCTAssertEqual(current.lastAutomaticError, message)
            XCTAssertTrue(current.policy.isDue())
            try checkOriginals()
            do {
                _ = try await vault.createBackup(context: context, options: .full, kind: .manual)
                XCTFail("Manual backup announced a broken library")
            } catch {
                XCTAssertEqual(error.localizedDescription, message)
            }
            try checkOriginals()
            let actual = try files.contentsOfDirectory(atPath: folder.path)
            XCTAssertEqual(Set(actual), Set(kept.keys.map(\.lastPathComponent)))
            print("VAULT-QA round=\(turn) automatic=failed due=true manual=failed files=\(actual.count) message=\(message)")
        }
        let service = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        do {
            _ = try await service.exportArchive(context: context, to: try XCTUnwrap(kept.keys.first))
            XCTFail("Do not replace a working destination")
        } catch { XCTAssertEqual(error.localizedDescription, message) }
        try checkOriginals()
        // Two previously created bad archives are newer than either good
        // file. Both pass a manifest-only listing and would evict both.
        for i in 1...2 {
            try await legacyCopy(context: context, root: root,
                at: folder.appendingPathComponent("bad-\(i)." + LibraryBackupService.fileExtension),
                date: Date().addingTimeInterval(Double(i * 60)))
        }
        let listed = try await vault.listBackups()
        XCTAssertEqual(listed.count, 4)
        XCTAssertTrue(listed.prefix(2).allSatisfy { $0.url.lastPathComponent.hasPrefix("bad-") })
        let result = try await vault.prune(using: settings.policy)
        XCTAssertEqual(result.removedCount, 0)
        try checkOriginals()
        for (i, url) in kept.keys.enumerated() {
            let target = root.appendingPathComponent("restored-\(i)")
            let other = try makeContainer()
            let restore = LibraryBackupService(rootDirectoryURL: target, defaults: isolatedDefaults())
            let result = try await restore.importArchive(from: url, context: other.mainContext)
            XCTAssertEqual(result.restored.books, 1)
            let check = ModelContext(other)
            let row = try XCTUnwrap(check.fetch(FetchDescriptor<BookRecord>()).first)
            XCTAssertEqual(row.fileFingerprint, imported.fileFingerprint)
            XCTAssertEqual(try check.fetch(FetchDescriptor<ReadingAnnotationRecord>()).first?.noteText, "原批注")
            let reader = EPUBPublicationService(rootDirectoryURL: target)
            let pub = try await reader.open(book: row)
            XCTAssertFalse(pub.readingOrder.isEmpty)
            pub.close()
            reader.finishBookFileAccess()
            let file = try LibraryPaths.prepareDirectories(rootDirectoryURL: target).books.appendingPathComponent(row.localFileName)
            XCTAssertEqual(try Data(contentsOf: file), original)
        }
        XCTAssertEqual(try Data(contentsOf: path), badBytes)
        XCTAssertEqual(try diskIdentity(path), badIdentity)
        print("VAULT-QA limit=2 olderGood=2 newerBroken=2 removed=\(result.removedCount) reopened=2 annotations=2")
        // A verified survivor still permits normal age/count/size cleanup.
        try original.write(to: path, options: .atomic)
        let newer = folder.appendingPathComponent("new-good." + LibraryBackupService.fileExtension)
        try await legacyCopy(context: context, root: root, at: newer, date: Date().addingTimeInterval(300))
        let normal = try await vault.prune(using: settings.policy)
        XCTAssertEqual(normal.removedCount, 3)
        let valid = try await service.verifyArchive(at: newer)
        XCTAssertTrue(valid)
    }

    // Three real archives, a limit of two. Inspect and restore only files
    // that survive pruning, with an independent directory for each restore.
    private func retainedHistory(_ name: String, root: URL, source: ModelContainer,
                                 scopes: Set<LibraryBackupScope> = [.learning],
                                 media: LearningMediaStore? = nil, redundant: Bool,
                                 replace: () throws -> ModelContainer) async throws -> (old: URL, newest: URL) {
        let folder = root.appendingPathComponent(name)
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let vault = LibraryBackupVault(backupDirectoryURL: folder, libraryRootDirectoryURL: root, defaults: defaults)
        let limits = LibraryBackupPolicy(automaticEnabled: true, intervalDays: 1, retentionDays: 0,
            maximumBackupCount: 2, maximumTotalBytes: 0, automaticScopes: scopes, lastAutomaticBackupAt: nil)
        let options = LibraryBackupOptions(scopes: scopes)
        func save(_ db: ModelContainer, _ index: Int) async throws -> URL {
            if let media {
                let url = folder.appendingPathComponent("\(index)." + LibraryBackupService.fileExtension)
                _ = try await LibraryBackupService(rootDirectoryURL: root, defaults: defaults, media: media)
                    .exportArchive(context: db.mainContext, to: url, options: options)
                return url
            }
            let saved = try await vault.createBackup(context: db.mainContext, options: options,
                                                     kind: index == 2 ? .automatic : .manual)
            return saved.url
        }
        let old = try await save(source, 0)
        let bytes = try Data(contentsOf: old)
        let next = try replace()
        let middle = try await save(next, 1)
        let first = try await vault.prune(using: limits)
        XCTAssertEqual(first.removedCount, 0)
        XCTAssertEqual(try Data(contentsOf: old), bytes)
        let latest = try await save(next, 2)
        let result = try await vault.prune(using: limits)
        let files = try await vault.listBackups()
        XCTAssertEqual(files.count, redundant ? 2 : 3, name)
        XCTAssertEqual(result.removedCount, redundant ? 1 : 0, name)
        XCTAssertEqual(result.protectedCount, redundant ? 0 : 1, name)
        XCTAssertTrue(FileManager.default.fileExists(atPath: middle.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: latest.path))
        let present = FileManager.default.fileExists(atPath: old.path)
        XCTAssertEqual(present, !redundant, name)
        if present { XCTAssertEqual(try Data(contentsOf: old), bytes) }
        print("SAFE-COPY \(name) kept=\(files.count) removed=\(result.removedCount) protected=\(result.protectedCount) old=\(present ? "unchanged" : "removed") sha=\(EPUBImportService.sha256Hex(bytes))")
        return (old, latest)
    }

    func testRestoringNotesAndDailyTotalsAcrossEpubAndPdf() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let source = try makeContainer(), writer = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        let start = Date(timeIntervalSince1970: 1_780_000_000)
        let calendar = ReadingActivity.dayCalendar
        let monday = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 7)))
        let mon = "2026-12-07", tue = "2026-12-08"
        let dates: [[String: Double]] = [[mon: 3600], [mon: 600, tue: 2400], [tue: 2400], [mon: 3600]]
        let labels = ["", "旧笔记", "补写的正文", "同刻另一段"]
        var books: [BookRecord] = [], notes: [ReadingAnnotationRecord] = []
        for format in [BookFormat.epub, .pdf] {
            let url = root.appendingPathComponent("原书." + format.rawValue)
            if format == .epub { try await writeVerticalJapaneseEPUB(to: url) }
            else {
                try UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 320, height: 480)).writePDF(to: url) { c in
                    c.beginPage()
                    ("Moon" as NSString).draw(at: CGPoint(x: 30, y: 50), withAttributes: nil)
                }
            }
            let sample = try await EPUBImportService(rootDirectoryURL: root).importBook(from: url, existingFingerprints: [])
            let book = BookRecord(title: format.rawValue, author: "", sourceFormat: format.rawValue,
                localFileName: sample.localFileName, coverFileName: sample.coverFileName, fileFingerprint: sample.fileFingerprint)
            let json = try XCTUnwrap(makeLocator().readerJSONString)
            let mark = ReadingAnnotationRecord(annotationKey: ReadingAnnotationStore.key(bookID: book.id, locatorJSON: json,
                selectedText: "月"), bookID: book.id, bookTitle: book.title, locatorJSON: json, selectedText: "月",
                noteText: "", chapterTitle: "", progress: 0.42, createdAt: start, updatedAt: start)
            source.mainContext.insert(book)
            source.mainContext.insert(mark)
            books.append(book)
            notes.append(mark)
        }
        var files: [URL] = []
        for i in dates.indices {
            for book in books {
                book.activityData = try JSONEncoder().encode(ReadingActivity(days: dates[i].mapValues { ReadingDay(seconds: $0) }))
                book.totalReadingSeconds = i == 3 ? 12000 : dates[i].values.reduce(0, +)
            }
            for note in notes {
                note.noteText = labels[i]
                note.updatedAt = start.addingTimeInterval(Double(min(i, 2)))
            }
            try source.mainContext.save()
            let file = root.appendingPathComponent("\(i)." + LibraryBackupService.fileExtension)
            _ = try await writer.exportArchive(context: source.mainContext, to: file, options: .init(scopes: [.library, .reading]))
            files.append(file)
        }
        for (i, pair) in [[0,2], [2,0], [1,2], [2,1], [0,1], [1,0], [2,2], [2,3], [3,2]].enumerated() {
            let target = try makeContainer()
            let reader = LibraryBackupService(rootDirectoryURL: root.appendingPathComponent("target-\(i)"), defaults: defaults)
            var days: [String: Double] = [:], total = 0.0
            for (step, index) in (pair + pair).enumerated() {
                _ = try await reader.importArchive(from: files[index], context: target.mainContext)
                days.merge(dates[index], uniquingKeysWith: max)
                let sum = days.values.reduce(0, +)
                total = max(total, sum, index == 3 ? 12000 : 0)
                let expected = step == 0 ? labels[index] : (pair.contains(3)
                    ? pair.map { labels[$0] }.joined(separator: "\n\n") : labels[pair.max()!])
                let db = ModelContext(target)
                let all = try db.fetch(FetchDescriptor<BookRecord>())
                let marks = try db.fetch(FetchDescriptor<ReadingAnnotationRecord>())
                XCTAssertEqual(all.count, 2)
                XCTAssertEqual(marks.count, 2)
                for book in all {
                    let mark = try XCTUnwrap(marks.first { $0.bookID == book.id })
                    XCTAssertEqual(mark.id, notes.first { $0.bookID == book.id }?.id)
                    XCTAssertEqual(mark.noteText, expected)
                    XCTAssertEqual(book.totalReadingSeconds, total)
                    XCTAssertEqual(ReadingActivity.decode(book.activityData).days.mapValues(\.seconds), days)
                    let growth = try ReadingGrowthSnapshot(request: .init(activities: [book.activityData], reviews: [],
                        start: monday, bookID: book.id, calendar: calendar, enabled: true))
                    XCTAssertEqual(growth.seconds, sum)
                    print("MERGE-READ pair=\(i) step=\(step) type=\(book.title) total=\(book.totalReadingSeconds) growth=\(growth.seconds) note=\(mark.noteText.replacingOccurrences(of: "\n", with: "|"))")
                }
            }
        }
    }

    func testRestoringReadingUnionsDaysWithoutRewindingTheLocator() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let url = try await writeVerticalJapaneseEPUB(to: root.appendingPathComponent("history.epub"))
        let sample = try await EPUBImportService(rootDirectoryURL: root).importBook(from: url, existingFingerprints: [])
        let first = ReadingDay(seconds: 90.5, queries: 2), last = ReadingDay(seconds: 20, queries: 1)
        let latest = try XCTUnwrap(makeLocator().readerJSONString)
        let date = Date(timeIntervalSince1970: 1_780_000_000)
        let old = root.appendingPathComponent("old." + LibraryBackupService.fileExtension)
        let new = root.appendingPathComponent("new." + LibraryBackupService.fileExtension)
        for recent in [false, true] {
            let db = try makeContainer()
            let book = BookRecord(title: "日历", author: "", localFileName: sample.localFileName,
                                  coverFileName: sample.coverFileName, fileFingerprint: sample.fileFingerprint)
            let earlier = try XCTUnwrap(Locator(href: AnyURL(string: "first.xhtml")!,
                mediaType: .xhtml, title: "旧页", locations: .init(progression: 0.15)).readerJSONString)
            book.lastReadLocatorJSON = recent ? latest : earlier
            book.lastOpenedAt = date.addingTimeInterval(recent ? 100 : 0)
            book.lastReadProgress = recent ? 0.42 : 0.15
            book.readerFontSize = recent ? 1.25 : 1
            book.totalReadingSeconds = recent ? 80 : 600
            book.activityData = try JSONEncoder().encode(ReadingActivity(days: recent
                ? ["2026-12-02": ReadingDay(seconds: 15, queries: 8), "2026-12-03": last]
                : ["2026-12-01": first, "2026-12-02": ReadingDay(seconds: 100, queries: 3)]))
            db.mainContext.insert(book)
            try db.mainContext.save()
            _ = try await LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
                .exportArchive(context: db.mainContext, to: recent ? new : old, options: .init(scopes: [.library, .reading]))
        }
        for forward in [true, false] {
            let target = try makeContainer(), tag = forward ? "forward" : "reverse"
            let service = LibraryBackupService(rootDirectoryURL: root.appendingPathComponent(tag), defaults: defaults)
            let order = forward ? [old, new] : [new, old]
            for (step, archive) in (order + order).enumerated() {
                _ = try await service.importArchive(from: archive, context: target.mainContext)
                let context = ModelContext(target)
                let rows = try context.fetch(FetchDescriptor<BookRecord>())
                XCTAssertEqual(rows.count, 1)
                let book = try XCTUnwrap(rows.first)
                XCTAssertEqual(book.fileFingerprint, sample.fileFingerprint)
                if step == 0 { continue }
                XCTAssertEqual(book.lastOpenedAt, date.addingTimeInterval(100))
                XCTAssertEqual(book.lastReadLocatorJSON, latest)
                XCTAssertEqual(book.lastReadProgress, 0.42)
                XCTAssertEqual(book.readerFontSize, 1.25)
                XCTAssertEqual(book.totalReadingSeconds, 600)
                let days = ReadingActivity.decode(book.activityData).days
                XCTAssertEqual(days, ["2026-12-01": first, "2026-12-02": ReadingDay(seconds: 100, queries: 8), "2026-12-03": last])
                let middle = try XCTUnwrap(days["2026-12-02"])
                print("JOIN-READ \(tag) step=\(step) total=\(book.totalReadingSeconds) progress=\(book.lastReadProgress) days=\(days.count) middle=\(middle.seconds)/\(middle.queries)")
            }
        }
    }

    func testPruningProtectsBookLookupCountWithTheSameEncounter() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        let instant = Date(timeIntervalSince1970: 1_780_000_000)
        let term = WordExplanation(surfaceForm: "月", lemma: nil, reading: nil, language: .japanese,
            partOfSpeech: nil, definitions: ["月"], usageNote: nil, sentenceContext: nil)
        let other = try makeContainer()
        other.mainContext.insert(WordLookupRecord(explanation: term, lookupCount: 10,
            createdAt: instant.addingTimeInterval(100), lastLookedUpAt: instant.addingTimeInterval(109), isFavorite: true))
        try other.mainContext.save()
        let independent = try LibraryBackupService.snapshot(context: other.mainContext, options: .init(scopes: [.learning]))
        for equivalent in [false, true] {
            let tag = equivalent ? "linked-same" : "linked-less"
            let bookID = UUID()
            let source = try makeContainer()
            func addBook(_ db: ModelContext, _ id: UUID) {
                db.insert(BookRecord(id: id, title: "月", author: "", localFileName: "moon.epub", fileFingerprint: "moon-file"))
            }
            addBook(source.mainContext, bookID)
            let word = WordLookupRecord(explanation: term, sourceBookID: bookID, lookupCount: 1, createdAt: instant,
                                        lastLookedUpAt: instant, isFavorite: true)
            source.mainContext.insert(word)
            let place = try WordEncounterStore.record(WordEncounterInput(lookupKey: word.lookupKey,
                bookID: bookID, bookTitle: "月", sentence: "月だ。"), at: instant, in: source.mainContext)
            try source.mainContext.save()
            _ = try LibraryBackupService.merge(records: independent.records, scopes: [.learning], into: source.mainContext)
            try source.mainContext.save()
            XCTAssertEqual(word.lookupCount, 11)
            XCTAssertEqual(word.sourceBookID, bookID)
            let pair = try await retainedHistory(tag, root: root, source: source, redundant: equivalent) {
                // Hold even the timestamps fixed so that only the count can protect the old copy.
                if !equivalent { word.lookupCount = 1 }
                try source.mainContext.save()
                return source
            }
            let target = try makeContainer(), newID = UUID()
            addBook(target.mainContext, newID)
            try target.mainContext.save()
            let service = LibraryBackupService(rootDirectoryURL: root.appendingPathComponent("to-" + tag), defaults: defaults)
            for (step, file) in [pair.newest, equivalent ? pair.newest : pair.old, pair.newest].enumerated() {
                _ = try await service.importArchive(from: file, context: target.mainContext)
                let words = try target.mainContext.fetch(FetchDescriptor<WordLookupRecord>())
                let places = try target.mainContext.fetch(FetchDescriptor<WordEncounterRecord>())
                XCTAssertEqual(words.count, 1)
                let saved = try XCTUnwrap(words.first)
                XCTAssertEqual(saved.sourceBookID, newID)
                XCTAssertEqual(saved.lookupCount, !equivalent && step == 0 ? 1 : 11)
                XCTAssertTrue(saved.isInHistory)
                XCTAssertEqual(places.map(\.id), [place.id])
                XCTAssertEqual(places.first?.bookID, newID)
                XCTAssertEqual(places.first?.seenCount, 1)
                print("JOIN-BOOK \(tag) step=\(step) count=\(saved.lookupCount) places=\(places.count)")
            }
        }
    }

    func testIndependentLookupThenFullSnapshotsAndComicSightings() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        let media = LearningMediaStore(directory: root.appendingPathComponent("media"))
        let writer = LibraryBackupService(rootDirectoryURL: root, defaults: defaults, media: media)
        let jpeg = UIGraphicsImageRenderer(size: CGSize(width: 32, height: 24)).jpegData(withCompressionQuality: 0.9) {
            UIColor.blue.setFill()
            $0.fill(CGRect(x: 0, y: 0, width: 32, height: 24))
        }
        let image = try media.write(jpeg)
        let term = WordExplanation(surfaceForm: "月", lemma: nil, reading: nil, language: .japanese,
            partOfSpeech: nil, definitions: ["月"], usageNote: nil, sentenceContext: nil)
        let base = Date(timeIntervalSince1970: 1_780_000_000)
        let a = try makeContainer(), b = try makeContainer()
        let first = WordLookupRecord(explanation: term, lookupCount: 1, createdAt: base, lastLookedUpAt: base, isFavorite: true)
        let start = base.addingTimeInterval(100)
        let next = WordLookupRecord(explanation: term, lookupCount: 1, createdAt: start, lastLookedUpAt: start, isFavorite: true)
        a.mainContext.insert(first)
        b.mainContext.insert(next)
        func file(_ label: String) -> URL { root.appendingPathComponent(label + "." + LibraryBackupService.fileExtension) }
        let options = LibraryBackupOptions(scopes: [.learning])
        try a.mainContext.save()
        _ = try await writer.exportArchive(context: a.mainContext, to: file("0"), options: options)
        let input = WordEncounterInput(lookupKey: next.lookupKey, bookID: UUID(), bookTitle: "漫画",
                                       sourceKind: .comic, sentence: "月だ。", pageIndex: 3)
        var placeID: UUID?
        for n in 1...12 {
            next.lookupCount = n
            next.lastLookedUpAt = start.addingTimeInterval(Double(n - 1))
            let place = try WordEncounterStore.record(input, at: next.lastLookedUpAt, media: media, in: b.mainContext)
            if n == 1 { place.cropFileName = image; placeID = place.id }
            guard [1, 10, 12].contains(n) else { continue }
            XCTAssertEqual(place.seenCount, n)
            try b.mainContext.save()
            _ = try await writer.exportArchive(context: b.mainContext, to: file(String(n)), options: options)
        }
        for (i, order) in [[0, 1, 10, 12], [12, 10, 1, 0], [1, 0, 10, 12]].enumerated() {
            var db = try makeContainer()
            let store = LearningMediaStore(directory: root.appendingPathComponent("target-\(i)"))
            let reader = LibraryBackupService(rootDirectoryURL: root.appendingPathComponent("t\(i)"), defaults: defaults, media: store)
            var hasA = false, highest = 0
            var review = WordReviewState()
            review.grade(.known, at: base.addingTimeInterval(500))
            for (step, n) in (order + order).enumerated() {
                _ = try await reader.importArchive(from: file(String(n)), context: db.mainContext)
                if step == 0 {
                    let word = try XCTUnwrap(db.mainContext.fetch(FetchDescriptor<WordLookupRecord>()).first)
                    word.reviewData = try JSONEncoder().encode(review)
                    try db.mainContext.save()
                }
                if (step == 1 && i != 1) || step == 3 {
                    let again = file("merged-\(i)-\(step)")
                    _ = try await reader.exportArchive(context: db.mainContext, to: again, options: options)
                    db = try makeContainer()
                    for _ in 0..<2 { _ = try await reader.importArchive(from: again, context: db.mainContext) }
                }
                hasA = hasA || n == 0
                highest = max(highest, n)
                let check = ModelContext(db)
                let words = try check.fetch(FetchDescriptor<WordLookupRecord>())
                XCTAssertEqual(words.count, 1)
                let word = try XCTUnwrap(words.first)
                XCTAssertEqual(word.lookupCount, highest + (hasA ? 1 : 0))
                XCTAssertEqual(WordReviewState.decode(word.reviewData), review)
                let places = try check.fetch(FetchDescriptor<WordEncounterRecord>())
                XCTAssertEqual(places.count, highest == 0 ? 0 : 1)
                if highest > 0 {
                    let place = try XCTUnwrap(places.first)
                    XCTAssertEqual(place.id, placeID)
                    XCTAssertEqual(place.seenCount, highest)
                    XCTAssertEqual(place.firstSeenAt, start)
                    XCTAssertEqual(place.lastSeenAt, start.addingTimeInterval(Double(highest - 1)))
                    XCTAssertEqual(store.data(for: try XCTUnwrap(place.cropFileName)), jpeg)
                }
                print("MERGE-WORD order=\(i) step=\(step) input=\(n) total=\(word.lookupCount) place=\(places.first?.seenCount ?? 0) last=\(places.first?.lastSeenAt.timeIntervalSince1970 ?? 0) answers=\(review.answers.count) id=\(places.first?.id.uuidString ?? "-")")
            }
        }
    }

    func testLearningThenLibraryReattachesEncounterAcrossBookIDs() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let epub = root.appendingPathComponent("learn.epub")
        try await writeVerticalJapaneseEPUB(to: epub)
        func imported(_ at: URL) async throws -> BookRecord {
            let value = try await EPUBImportService(rootDirectoryURL: at).importBook(from: epub, existingFingerprints: [])
            return BookRecord(title: "月", author: "", localFileName: value.localFileName, coverFileName: value.coverFileName,
                              fileFingerprint: value.fileFingerprint)
        }
        let db = try makeContainer(), book = try await imported(root)
        db.mainContext.insert(book)
        let term = WordExplanation(surfaceForm: "月", lemma: nil, reading: nil, language: .japanese,
            partOfSpeech: nil, definitions: ["月"], usageNote: nil, sentenceContext: nil)
        let word = WordLookupRecord(explanation: term, sourceBookID: book.id, sourceBookTitle: "月", isFavorite: true)
        db.mainContext.insert(word)
        let media = LearningMediaStore(directory: root.appendingPathComponent("media"))
        let jpeg = UIGraphicsImageRenderer(size: CGSize(width: 32, height: 24)).jpegData(withCompressionQuality: 0.91) {
            UIColor.orange.setFill(); $0.fill(CGRect(x: 0, y: 0, width: 32, height: 24))
        }
        let writer = LibraryBackupService(rootDirectoryURL: root, defaults: defaults, media: media)
        var input = WordEncounterInput(lookupKey: word.lookupKey, bookID: book.id, bookTitle: "月",
                                       sourceKind: .comic, sentence: "月だ。", pageIndex: 3)
        let place = try WordEncounterStore.record(input, media: media, in: db.mainContext)
        try db.mainContext.save()
        let old = root.appendingPathComponent("old." + LibraryBackupService.fileExtension)
        let full = root.appendingPathComponent("full." + LibraryBackupService.fileExtension)
        _ = try await writer.exportArchive(context: db.mainContext, to: old, options: .init(scopes: [.learning]))
        input.locatorJSON = try XCTUnwrap(makeLocator().readerJSONString)
        input.translation = "是月亮。"
        input.regionJSON = #"{"x":0.1,"y":0.2,"width":0.3,"height":0.4}"#
        place.cropFileName = try media.write(jpeg)
        _ = try WordEncounterStore.record(input, media: media, in: db.mainContext)
        try db.mainContext.save()
        _ = try await writer.exportArchive(context: db.mainContext, to: full, options: .init(scopes: [.library, .learning, .reading]))
        for mode in ["direct", "reimport"] {
            let dir = root.appendingPathComponent(mode)
            let target = try makeContainer(), context = target.mainContext
            let images = LearningMediaStore(directory: dir.appendingPathComponent("images"))
            let reader = LibraryBackupService(rootDirectoryURL: dir, defaults: defaults, media: images)
            _ = try await reader.importArchive(from: old, context: context)
            XCTAssertTrue(try context.fetch(FetchDescriptor<BookRecord>()).isEmpty)
            let prior = try XCTUnwrap(context.fetch(FetchDescriptor<WordEncounterRecord>()).first)
            XCTAssertNil(prior.bookID)
            XCTAssertNil(prior.locatorJSON)
            XCTAssertEqual(prior.seenCount, 1)
            var expected = book.id
            if mode == "reimport" {
                let local = try await imported(dir)
                XCTAssertNotEqual(local.id, book.id)
                XCTAssertEqual(local.fileFingerprint, book.fileFingerprint)
                expected = local.id
                context.insert(local)
                try context.save()
            }
            for pass in 1...2 {
                _ = try await reader.importArchive(from: full, context: context)
                let check = ModelContext(target)
                let records = try check.fetch(FetchDescriptor<WordEncounterRecord>())
                XCTAssertEqual(try check.fetch(FetchDescriptor<BookRecord>()).map(\.id), [expected])
                XCTAssertEqual(records.count, 1)
                let saved = try XCTUnwrap(records.first)
                XCTAssertEqual(saved.bookID, expected)
                XCTAssertEqual(saved.id, place.id)
                XCTAssertEqual(saved.encounterKey, WordEncounterRules.key(lookupKey: word.lookupKey,
                    bookID: expected.uuidString, pageIndex: 3, sentence: input.sentence))
                XCTAssertEqual(saved.seenCount, 2)
                XCTAssertEqual(saved.translation, input.translation)
                XCTAssertEqual(saved.locatorJSON, input.locatorJSON)
                XCTAssertEqual(saved.regionJSON, input.regionJSON)
                XCTAssertEqual(images.data(for: try XCTUnwrap(saved.cropFileName)), jpeg)
                print("BOOK-12 mode=\(mode) pass=\(pass) original=\(book.id) actual=\(expected) seen=\(saved.seenCount) fields=ok jpeg=\(jpeg.count)")
            }
        }
    }

    func testThreeIndependentPeriodsInEveryOrder() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let service = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        let options = LibraryBackupOptions(scopes: [.learning])
        let term = WordExplanation(surfaceForm: "月", lemma: nil, reading: nil, language: .japanese,
            partOfSpeech: nil, definitions: ["月"], usageNote: nil, sentenceContext: nil)
        func file(_ tag: String) -> URL { root.appendingPathComponent(tag + "." + LibraryBackupService.fileExtension) }
        for (label, hour) in [("A", 9), ("B", 12), ("C", 15)] {
            let db = try makeContainer()
            let date = Date(timeIntervalSince1970: 1_780_012_800 + Double(hour * 3600))
            let word = WordLookupRecord(explanation: term, createdAt: date, lastLookedUpAt: date, isFavorite: true)
            db.mainContext.insert(word)
            let input = WordEncounterInput(lookupKey: word.lookupKey, bookID: nil, bookTitle: nil, sentence: "月だ。")
            for n in 1...(label == "B" ? 10 : 1) {
                word.lookupCount = n
                word.lastLookedUpAt = date.addingTimeInterval(Double(n - 1))
                let saved = try WordEncounterStore.record(input, at: word.lastLookedUpAt, in: db.mainContext)
                XCTAssertEqual(saved.seenCount, n)
                try db.mainContext.save()
                if n == 1 || n == 10 {
                    _ = try await service.exportArchive(context: db.mainContext, to: file(n == 1 ? label : "B10"), options: options)
                }
            }
        }
        for plan in ["ABC", "ACB", "BAC", "BCA", "CAB", "CBA"] {
            var db = try makeContainer()
            func check(_ stage: String, _ count: Int) throws {
                let records = try LibraryBackupService.snapshot(context: db.mainContext, options: options).records
                XCTAssertEqual(records.words.count, 1)
                XCTAssertEqual(records.encounters?.count, 1)
                let word = try XCTUnwrap(records.words.first), place = try XCTUnwrap(records.encounters?.first)
                XCTAssertEqual(word.lookupCount, count)
                XCTAssertEqual(place.seenCount, count)
                XCTAssertEqual(word.lookupParts?.count, 2)
                XCTAssertEqual(place.seenParts?.count, 2)
                XCTAssertEqual(word.periods?.count, 3)
                XCTAssertEqual(place.periods, word.periods)
                print("GAP-12 plan=\(plan) stage=\(stage) lookup=\(word.lookupCount) seen=\(place.seenCount) ranges=3")
            }
            for pass in 1...2 {
                for (i, label) in plan.enumerated() {
                    _ = try await service.importArchive(from: file(String(label)), context: db.mainContext)
                    if pass == 1 && i == 1 && plan.last == "B" {
                        let gap = file(plan + "-gap")
                        _ = try await service.exportArchive(context: db.mainContext, to: gap, options: options)
                        db = try makeContainer()
                        _ = try await service.importArchive(from: gap, context: db.mainContext)
                    }
                }
                try check("pass\(pass)", 3)
            }
            _ = try await service.importArchive(from: file("B10"), context: db.mainContext)
            try check("grown", 12)
            _ = try await service.exportArchive(context: db.mainContext, to: file(plan), options: options)
            db = try makeContainer()
            _ = try await service.importArchive(from: file(plan), context: db.mainContext)
            try check("alone", 12)
            for label in plan.map({ String($0) }) + ["B10"] {
                _ = try await service.importArchive(from: file(label), context: db.mainContext)
            }
            try check("replay", 12)
        }
    }

    func testSourceTotalsAndLaterEncounterDetailsInPopulatedStores() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let options = LibraryBackupOptions(scopes: [.learning])
        let media = LearningMediaStore(directory: root.appendingPathComponent("media"))
        let writer = LibraryBackupService(rootDirectoryURL: root, defaults: defaults, media: media)
        let jpeg = UIGraphicsImageRenderer(size: CGSize(width: 32, height: 24)).jpegData(withCompressionQuality: 0.91) {
            UIColor.blue.setFill(); $0.fill(CGRect(x: 0, y: 0, width: 32, height: 24))
        }
        let term = WordExplanation(surfaceForm: "月", lemma: nil, reading: nil, language: .japanese,
            partOfSpeech: nil, definitions: ["月"], usageNote: nil, sentenceContext: nil)
        let instant = Date(timeIntervalSince1970: 1_780_000_000)
        let locator = try XCTUnwrap(makeLocator().readerJSONString)
        let region = #"{"x":0.1,"y":0.2,"width":0.3,"height":0.4}"#
        let bookID = UUID()
        func file(_ label: String) -> URL { root.appendingPathComponent(label + "." + LibraryBackupService.fileExtension) }
        var review = WordReviewState()
        review.grade(.known, at: instant.addingTimeInterval(500))
        for name in ["A", "B"] {
            let start = instant.addingTimeInterval(name == "A" ? 0 : 100)
            let db = try makeContainer(), context = db.mainContext
            let word = WordLookupRecord(explanation: term, createdAt: start, lastLookedUpAt: start, isFavorite: true)
            word.reviewData = try JSONEncoder().encode(review)
            context.insert(word)
            var input = WordEncounterInput(lookupKey: word.lookupKey, bookID: bookID, bookTitle: "漫画",
                                           sourceKind: .comic, sentence: "月だ。", pageIndex: 3)
            for n in 1...10 {
                let date = start.addingTimeInterval(Double(n - 1))
                word.lookupCount = n
                word.lastLookedUpAt = date
                let mark = try WordEncounterStore.record(input, at: date, media: media, in: context)
                XCTAssertEqual(mark.seenCount, n)
                if n == 1 {
                    mark.cropFileName = try media.write(jpeg)
                    try context.save()
                    _ = try await writer.exportArchive(context: context, to: file(name + "1"), options: options)
                    input.locatorJSON = locator
                    input.translation = "是月亮。"
                    input.surface = "月"
                    input.regionJSON = region
                    if name == "B" {
                        let filled = try WordEncounterStore.record(input, countsSighting: false, at: date, media: media, in: context)
                        XCTAssertEqual(filled.seenCount, 1)
                        _ = try await writer.exportArchive(context: context, to: file("equal"), options: options)
                    }
                }
            }
            _ = try await writer.exportArchive(context: context, to: file(name + "10"), options: options)
        }
        let join = try makeContainer()
        for label in ["A1", "B10"] {
            _ = try await writer.importArchive(from: file(label), context: join.mainContext)
        }
        _ = try await writer.exportArchive(context: join.mainContext, to: file("joined"), options: options)
        let plans = [["joined"], ["A1","joined"], ["B1","joined"], ["B10","joined"],
                     ["A1","B1","A10"], ["A10","B1","A1"], ["B1","equal"], ["B1","B10"]]
        for (i, plan) in plans.enumerated() {
            let url = root.appendingPathComponent("store-\(i).sqlite")
            var db = try makeContainer(at: url)
            let images = LearningMediaStore(directory: root.appendingPathComponent("pictures-\(i)"))
            let reader = LibraryBackupService(rootDirectoryURL: root.appendingPathComponent("restore-\(i)"),
                                              defaults: defaults, media: images)
            let expected = i == 6 ? 1 : (i == 7 ? 10 : 11)
            var id: UUID?
            for stage in ["restore", "repeat", "reopen", "export", "replay"] {
                if stage == "reopen" { db = try makeContainer(at: url) }
                if stage == "export" {
                    _ = try await reader.exportArchive(context: db.mainContext, to: file("out-\(i)"), options: options)
                    db = try makeContainer()
                    _ = try await reader.importArchive(from: file("out-\(i)"), context: db.mainContext)
                }
                if stage != "reopen" && stage != "export" {
                    for label in plan { _ = try await reader.importArchive(from: file(label), context: db.mainContext) }
                }
                let context = ModelContext(db)
                let words = try context.fetch(FetchDescriptor<WordLookupRecord>())
                let places = try context.fetch(FetchDescriptor<WordEncounterRecord>())
                XCTAssertEqual(words.count, 1); XCTAssertEqual(places.count, 1)
                let word = try XCTUnwrap(words.first), place = try XCTUnwrap(places.first)
                if id == nil { id = place.id }
                XCTAssertEqual(place.id, id)
                XCTAssertEqual(word.lookupCount, expected)
                XCTAssertEqual(place.seenCount, expected)
                XCTAssertEqual(place.firstSeenAt, instant.addingTimeInterval(i >= 6 ? 100 : 0))
                XCTAssertEqual(place.lastSeenAt, instant.addingTimeInterval(i == 4 || i == 5 || i == 6 ? 100 : 109))
                XCTAssertEqual(place.translation, "是月亮。")
                XCTAssertEqual(place.locatorJSON, locator)
                XCTAssertEqual(place.surface, "月")
                XCTAssertEqual(place.regionJSON, region)
                XCTAssertEqual(images.data(for: try XCTUnwrap(place.cropFileName)), jpeg)
                XCTAssertEqual(WordReviewState.decode(word.reviewData), review)
                print("SOURCE-11 plan=\(i) stage=\(stage) lookup=\(word.lookupCount) seen=\(place.seenCount) last=\(place.lastSeenAt.timeIntervalSince1970) id=\(place.id) fields=ok")
            }
        }
    }

    func testRestoreLookupSnapshotsInBothOrdersAndRepeat() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        let source = try makeContainer(), origin = Date(timeIntervalSince1970: 1_780_000_000)
        let term = WordExplanation(surfaceForm: "moon", lemma: nil, reading: nil, language: .english,
            partOfSpeech: nil, definitions: ["月"], usageNote: nil, sentenceContext: nil)
        let word = WordLookupRecord(explanation: term, createdAt: origin, lastLookedUpAt: origin, isFavorite: true)
        source.mainContext.insert(word)
        let writer = LibraryBackupService(rootDirectoryURL: root, defaults: defaults)
        func archive(_ count: Int) -> URL { root.appendingPathComponent("\(count)." + LibraryBackupService.fileExtension) }
        for count in [1, 10, 12] {
            word.lookupCount = count
            word.lastLookedUpAt = origin.addingTimeInterval(Double(count - 1))
            try source.mainContext.save()
            _ = try await writer.exportArchive(context: source.mainContext, to: archive(count), options: .init(scopes: [.learning]))
        }
        for order in [[1, 10, 12], [12, 10, 1]] {
            let db = try makeContainer(), tag = order[0] == 1 ? "forward" : "reverse"
            let reader = LibraryBackupService(rootDirectoryURL: root.appendingPathComponent(tag), defaults: defaults)
            var expected = 0
            for (step, count) in (order + order).enumerated() {
                _ = try await reader.importArchive(from: archive(count), context: db.mainContext)
                let rows = try db.mainContext.fetch(FetchDescriptor<WordLookupRecord>())
                XCTAssertEqual(rows.count, 1)
                let saved = try XCTUnwrap(rows.first)
                expected = max(expected, count)
                XCTAssertEqual(saved.id, word.id)
                XCTAssertEqual(saved.lookupCount, expected)
                XCTAssertEqual(saved.createdAt, origin)
                XCTAssertEqual(saved.lastLookedUpAt, origin.addingTimeInterval(Double(expected - 1)))
                XCTAssertTrue(saved.isInHistory)
                print("JOIN-LOOKUP \(tag) step=\(step) input=\(count) count=\(saved.lookupCount) last=\(Int(saved.lastLookedUpAt.timeIntervalSince(origin)))")
            }
        }
    }

    func testPruningKeepsDailyActivityAndTotal() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let url = try await writeVerticalJapaneseEPUB(to: root.appendingPathComponent("daily.epub"))
        let sample = try await EPUBImportService(rootDirectoryURL: root).importBook(from: url, existingFingerprints: [])
        func days(_ caseName: String) -> ReadingActivity {
            let day = caseName == "day-moved" ? "2026-12-03" : "2026-12-01"
            return ReadingActivity(days: [
                day: ReadingDay(seconds: caseName == "day-time" ? 120 : 120.5, queries: caseName == "day-queries" ? 3 : 4),
                "2026-12-02": caseName == "day-grown" ? ReadingDay(seconds: 90, queries: 5) : ReadingDay(seconds: 60, queries: 1)
            ])
        }
        func total(_ name: String) -> Double { name == "day-total" ? 500 : (name == "day-grown" ? 630 : 600) }
        func make(_ name: String) throws -> ModelContainer {
            let db = try makeContainer()
            let book = BookRecord(title: "日历", author: "", localFileName: sample.localFileName,
                                  coverFileName: sample.coverFileName, fileFingerprint: sample.fileFingerprint)
            book.activityData = try JSONEncoder().encode(days(name))
            book.totalReadingSeconds = total(name)
            db.mainContext.insert(book)
            try db.mainContext.save()
            return db
        }
        for name in ["day-moved", "day-time", "day-queries", "day-total", "day-same", "day-grown"] {
            let redundant = ["day-same", "day-grown"].contains(name)
            let pair = try await retainedHistory(name, root: root, source: make("old"),
                scopes: [.library, .reading], redundant: redundant) { try make(name) }
            for old in redundant ? [false] : [true, false] {
                let tag = name + (old ? "-old" : "-new")
                let target = try makeContainer()
                let service = LibraryBackupService(rootDirectoryURL: root.appendingPathComponent(tag), defaults: defaults)
                XCTAssertEqual(try target.mainContext.fetchCount(FetchDescriptor<BookRecord>()), 0)
                _ = try await service.importArchive(from: old ? pair.old : pair.newest, context: target.mainContext)
                let rows = try target.mainContext.fetch(FetchDescriptor<BookRecord>())
                XCTAssertEqual(rows.count, 1)
                let book = try XCTUnwrap(rows.first)
                XCTAssertEqual(book.fileFingerprint, sample.fileFingerprint)
                let saved = ReadingActivity.decode(book.activityData)
                XCTAssertEqual(saved, days(old ? "old" : name))
                XCTAssertEqual(book.totalReadingSeconds, total(old ? "old" : name))
                for (date, value) in saved.days.sorted(by: { $0.key < $1.key }) {
                    print("SAFE-DAY \(tag) \(date) seconds=\(value.seconds) queries=\(value.queries) total=\(book.totalReadingSeconds)")
                }
            }
        }
    }

    func testPruningKeepsStandaloneLookupHistory() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        let word = WordExplanation(surfaceForm: "moon", lemma: nil, reading: nil, language: .english,
                                   partOfSpeech: nil, definitions: ["月"], usageNote: nil, sentenceContext: nil)
        let id = UUID()
        let origin = Date(timeIntervalSince1970: 1_780_000_000)
        func row(_ name: String) -> WordLookupRecord {
            let separate = name == "lookup-fresh" || name == "lookup-separate"
            let start = origin.addingTimeInterval(separate ? 100 : 0)
            let count = ["lookup-less", "lookup-fresh"].contains(name) ? 1 : (name == "lookup-grown" ? 12 : 10)
            let end: TimeInterval = name == "lookup-earlier" ? 8 : (name == "lookup-grown" ? 11 : (name == "lookup-fresh" ? 0 : 9))
            return WordLookupRecord(id: separate ? UUID() : id, explanation: word, lookupCount: count,
                createdAt: start, lastLookedUpAt: start.addingTimeInterval(end), isFavorite: true, isInHistory: name != "lookup-hidden")
        }
        func make(_ record: WordLookupRecord) throws -> ModelContainer {
            let db = try makeContainer()
            db.mainContext.insert(record)
            try db.mainContext.save()
            return db
        }
        for name in ["lookup-fresh", "lookup-less", "lookup-separate", "lookup-hidden", "lookup-earlier", "lookup-same", "lookup-grown"] {
            let redundant = ["lookup-same", "lookup-grown"].contains(name)
            let first = row("old"), next = row(name)
            let before = try make(first), after = try make(next)
            let pair = try await retainedHistory(name, root: root, source: before, redundant: redundant) { after }
            for old in redundant ? [false] : [true, false] {
                let tag = name + (old ? "-old" : "-new")
                let service = LibraryBackupService(rootDirectoryURL: root.appendingPathComponent(tag), defaults: defaults)
                let target = try makeContainer()
                let db = target.mainContext
                XCTAssertEqual(try db.fetchCount(FetchDescriptor<WordLookupRecord>()), 0)
                let expected = old ? first : next
                for pass in 1...2 {
                    _ = try await service.importArchive(from: old ? pair.old : pair.newest, context: db)
                    let rows = try db.fetch(FetchDescriptor<WordLookupRecord>())
                    XCTAssertEqual(rows.count, 1)
                    let saved = try XCTUnwrap(rows.first)
                    XCTAssertEqual(saved.id, expected.id)
                    XCTAssertEqual(saved.lookupKey, expected.lookupKey)
                    XCTAssertTrue(saved.isFavorite)
                    XCTAssertNil(saved.sourceBookID)
                    XCTAssertNil(saved.reviewData)
                    XCTAssertEqual(try db.fetchCount(FetchDescriptor<WordEncounterRecord>()), 0)
                    XCTAssertEqual(saved.lookupCount, expected.lookupCount)
                    XCTAssertEqual(saved.isInHistory, expected.isInHistory)
                    XCTAssertEqual(saved.createdAt, expected.createdAt)
                    XCTAssertEqual(saved.lastLookedUpAt, expected.lastLookedUpAt)
                    print("SAFE-WORD \(tag) pass=\(pass) count=\(saved.lookupCount) visible=\(saved.isInHistory) start=\(Int(saved.createdAt.timeIntervalSince1970)) last=\(Int(saved.lastLookedUpAt.timeIntervalSince1970))")
                }
                if name == "lookup-fresh" || name == "lookup-separate" {
                    for pass in 1...2 {
                        _ = try await service.importArchive(from: old ? pair.newest : pair.old, context: db)
                        let merged = try XCTUnwrap(db.fetch(FetchDescriptor<WordLookupRecord>()).first)
                        XCTAssertEqual(merged.lookupCount, first.lookupCount + next.lookupCount)
                        XCTAssertEqual(merged.createdAt, first.createdAt)
                        XCTAssertEqual(merged.lastLookedUpAt, next.lastLookedUpAt)
                        XCTAssertTrue(merged.isInHistory)
                        print("SAFE-MERGE \(tag) pass=\(pass) count=\(merged.lookupCount) visible=\(merged.isInHistory)")
                    }
                }
            }
        }
    }

    func testPruningBindsComicCropsToTheirRecords() async throws {
        let root = temporaryDirectory(), defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        let jpeg = UIGraphicsImageRenderer(size: CGSize(width: 32, height: 24)).jpegData(withCompressionQuality: 0.9) {
            UIColor.blue.setFill()
            $0.fill(CGRect(x: 0, y: 0, width: 32, height: 24))
        }
        var damaged = jpeg
        damaged[0] ^= 0xff
        XCTAssertNotNil(UIImage(data: jpeg))
        XCTAssertNotEqual(jpeg, damaged)
        for kind in ["place", "favorite"] {
            for action in ["missing", "changed", "same"] {
                let name = "\(kind)-\(action)"
                let media = LearningMediaStore(directory: root.appendingPathComponent("source-" + name))
                let file = try media.write(jpeg)
                let source = try makeContainer(), bookID = UUID()
                if kind == "place" {
                    let word = WordLookupRecord(explanation: WordExplanation(surfaceForm: "猫", lemma: "猫",
                        reading: nil, language: .japanese, partOfSpeech: nil, definitions: ["猫"],
                        usageNote: nil, sentenceContext: nil), sourceBookID: bookID, isFavorite: true)
                    source.mainContext.insert(word)
                    let item = try WordEncounterStore.record(WordEncounterInput(lookupKey: word.lookupKey,
                        bookID: bookID, bookTitle: "漫画", sourceKind: .comic, sentence: "猫だ。", pageIndex: 3),
                        media: media, in: source.mainContext)
                    item.cropFileName = file
                } else {
                    let item = TranslationFavoriteRecord(favoriteKey: "comic", sourceText: "猫だ。", translatedText: "是猫。",
                        sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "mock",
                        bookID: bookID, bookTitle: "漫画", locatorJSON: nil)
                    item.sourceKindRawValue = "comic"
                    item.pageIndex = 3
                    item.cropFileName = file
                    source.mainContext.insert(item)
                }
                try source.mainContext.save()
                let pair = try await retainedHistory(name, root: root, source: source, media: media,
                                                     redundant: action == "same") {
                    if action == "missing" { media.delete(file) }
                    if action == "changed" { try media.write(damaged, named: file) }
                    return source
                }
                for old in action == "same" ? [false] : [true, false] {
                    let tag = name + (old ? "-old" : "-new")
                    let folder = root.appendingPathComponent(tag)
                    let target = try makeContainer(), store = LearningMediaStore(directory: folder.appendingPathComponent("media"))
                    let service = LibraryBackupService(rootDirectoryURL: folder, defaults: defaults, media: store)
                    XCTAssertFalse(store.exists(file))
                    _ = try await service.importArchive(from: old ? pair.old : pair.newest, context: target.mainContext)
                    let restored: String?
                    if kind == "place" {
                        let entries = try target.mainContext.fetch(FetchDescriptor<WordEncounterRecord>())
                        XCTAssertEqual(entries.count, 1)
                        let item = try XCTUnwrap(entries.first)
                        XCTAssertEqual(item.sentence, "猫だ。")
                        XCTAssertEqual(item.pageIndex, 3)
                        restored = item.cropFileName
                    } else {
                        let entries = try target.mainContext.fetch(FetchDescriptor<TranslationFavoriteRecord>())
                        XCTAssertEqual(entries.count, 1)
                        let item = try XCTUnwrap(entries.first)
                        XCTAssertEqual(item.translatedText, "是猫。")
                        XCTAssertEqual(item.pageIndex, 3)
                        restored = item.cropFileName
                    }
                    let expected: Data? = old || action == "same" ? jpeg : (action == "missing" ? nil : damaged)
                    XCTAssertEqual(restored, expected == nil ? nil : file)
                    let bytes = store.data(for: file)
                    XCTAssertEqual(bytes, expected)
                    let hash = bytes.map { EPUBImportService.sha256Hex($0) } ?? "none"
                    print("SAFE-CROP \(tag) bytes=\(bytes?.count ?? 0) sha=\(hash) original=\(EPUBImportService.sha256Hex(jpeg))")
                    if action == "same" { continue }
                    let db = target.mainContext
                    var review = WordReviewState()
                    review.grade(.known, at: Date(timeIntervalSince1970: 1_780_000_000))
                    let graded = try JSONEncoder().encode(review)
                    if kind == "place" {
                        let word = try XCTUnwrap(db.fetch(FetchDescriptor<WordLookupRecord>()).first)
                        word.reviewData = graded
                    } else {
                        let favorite = try XCTUnwrap(db.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first)
                        favorite.reviewData = graded
                    }
                    try db.save()
                    var repaired: String?
                    for pass in 1...2 {
                        _ = try await service.importArchive(from: old ? pair.newest : pair.old, context: db)
                        let name: String
                        if kind == "place" {
                            let places = try db.fetch(FetchDescriptor<WordEncounterRecord>())
                            XCTAssertEqual(places.count, 1)
                            XCTAssertEqual(places.first?.seenCount, 1)
                            name = try XCTUnwrap(places.first?.cropFileName)
                            let words = try db.fetch(FetchDescriptor<WordLookupRecord>())
                            XCTAssertEqual(words.count, 1)
                            XCTAssertEqual(WordReviewState.decode(words.first?.reviewData), review)
                        } else {
                            let favorites = try db.fetch(FetchDescriptor<TranslationFavoriteRecord>())
                            XCTAssertEqual(favorites.count, 1)
                            name = try XCTUnwrap(favorites.first?.cropFileName)
                            XCTAssertEqual(WordReviewState.decode(favorites.first?.reviewData), review)
                        }
                        let actual = try XCTUnwrap(store.data(for: name))
                        XCTAssertEqual(actual, jpeg)
                        if let repaired { XCTAssertEqual(name, repaired) }
                        repaired = name
                        if !old && action == "changed" {
                            XCTAssertNotEqual(name, file)
                            XCTAssertEqual(store.data(for: file), damaged)
                        }
                        print("JOIN-CROP \(tag) pass=\(pass) sha=\(EPUBImportService.sha256Hex(actual)) answers=\(review.history.count)")
                    }
                    if action == "changed" && old {
                        let local = UIGraphicsImageRenderer(size: CGSize(width: 32, height: 24)).jpegData(withCompressionQuality: 0.9) {
                            UIColor.red.setFill()
                            $0.fill(CGRect(x: 0, y: 0, width: 32, height: 24))
                        }
                        XCTAssertNotEqual(local, jpeg)
                        try store.write(local, named: file)
                        _ = try await service.importArchive(from: pair.old, context: db)
                        let kept: String?
                        if kind == "place" {
                            kept = try db.fetch(FetchDescriptor<WordEncounterRecord>()).first?.cropFileName
                        } else {
                            kept = try db.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first?.cropFileName
                        }
                        XCTAssertEqual(kept, file)
                        XCTAssertEqual(store.data(for: file), local)
                        print("JOIN-LOCAL \(kind) original=\(EPUBImportService.sha256Hex(jpeg)) kept=\(EPUBImportService.sha256Hex(local))")
                    }
                }
            }
        }
    }

    func testPruningMatchesEachBookAndRecordAcrossArchives() async throws {
        let root = temporaryDirectory()
        let files = FileManager.default
        let defaults = isolatedDefaults()
        defer { clear(defaults); try? files.removeItem(at: root) }
        try files.createDirectory(at: root, withIntermediateDirectories: true)
        let importer = EPUBImportService(rootDirectoryURL: root)
        let a = try await writeVerticalJapaneseEPUB(to: root.appendingPathComponent("a.epub"))
        let b = try await writeVerticalJapaneseEPUB(to: root.appendingPathComponent("b.epub"), repetitions: 2)
        let first = try await importer.importBook(from: a, existingFingerprints: [])
        let second = try await importer.importBook(from: b, existingFingerprints: [])
        XCTAssertNotEqual(first.fileFingerprint, second.fileFingerprint)
        let bookID = UUID(), secondID = UUID(), noteID = UUID(), markID = UUID(), wordID = UUID()
        let stableLocator = makeLocator()
        let stableJSON = try XCTUnwrap(stableLocator.readerJSONString)
        let instant = Date(timeIntervalSince1970: 1_780_000_000)
        let limits = LibraryBackupPolicy(automaticEnabled: true, intervalDays: 1, retentionDays: 0,
            maximumBackupCount: 2, maximumTotalBytes: 0, automaticScopes: LibraryBackupOptions.full.scopes,
            lastAutomaticBackupAt: nil)

        // Independent databases deliberately reuse IDs. A link is only equal if
        // its book's fingerprint also matches. Keep unrelated rows identical.
        func library(_ scenario: String, changed: Bool) throws -> ModelContainer {
            let db = try makeContainer()
            let context = db.mainContext
            let sample = changed && scenario == "other-book" ? second : first
            context.insert(BookRecord(id: bookID, title: "同名", author: "", localFileName: sample.localFileName,
                coverFileName: sample.coverFileName, fileFingerprint: sample.fileFingerprint))
            if scenario == "other-owner" {
                context.insert(BookRecord(id: secondID, title: "同名", author: "", localFileName: second.localFileName,
                    coverFileName: second.coverFileName, fileFingerprint: second.fileFingerprint))
            }
            let marks = changed && scenario == "other-marks"
            let locator = marks ? Locator(href: AnyURL(string: "next.xhtml")!, mediaType: .xhtml, title: "第二章", locations: .init(progression: 0.5)) : stableLocator
            let json = marks ? (try XCTUnwrap(locator.readerJSONString)) : stableJSON
            context.insert(ReadingBookmarkRecord(id: marks ? UUID() : markID,
                bookmarkKey: ReadingBookmarkStore.key(bookID: bookID, locator: locator), bookID: bookID,
                bookTitle: "同名", locatorJSON: json, chapterTitle: "", progress: 0.4, createdAt: instant))
            let owner = changed && scenario == "other-owner" ? secondID : bookID
            let text = marks || (changed && scenario == "edited-note") ? "笔记乙" : "笔记甲"
            context.insert(ReadingAnnotationRecord(id: marks ? UUID() : noteID, annotationKey: "page",
                bookID: owner, bookTitle: "同名", locatorJSON: json, selectedText: "夜", noteText: text,
                chapterTitle: "", progress: 0.4, createdAt: instant, updatedAt: instant))
            let term = changed && scenario == "other-word" ? "star" : "moon"
            let word = WordLookupRecord(id: wordID, explanation: WordExplanation(surfaceForm: term, lemma: nil,
                reading: nil, language: .english, partOfSpeech: nil, definitions: [term], usageNote: nil, sentenceContext: nil),
                sourceBookID: bookID, isFavorite: true)
            var state = WordReviewState()
            state.grade(changed && ["other-review", "other-word"].contains(scenario) ? .unknown : .known,
                        at: instant, bookID: bookID)
            word.reviewData = try JSONEncoder().encode(state)
            context.insert(word)
            try context.save()
            return db
        }

        func verify(_ urls: [URL], against source: ModelContainer, name: String) async throws {
            let fresh = try makeContainer()
            let target = root.appendingPathComponent("restore-" + name)
            let service = LibraryBackupService(rootDirectoryURL: target, defaults: defaults)
            XCTAssertTrue(try fresh.mainContext.fetch(FetchDescriptor<BookRecord>()).isEmpty)
            for url in urls { _ = try await service.importArchive(from: url, context: fresh.mainContext) }
            let original = ModelContext(source), restored = ModelContext(fresh)
            let books = try restored.fetch(FetchDescriptor<BookRecord>())
            let expected = try original.fetch(FetchDescriptor<BookRecord>())
            XCTAssertEqual(books.count, expected.count)
            let folder = try LibraryPaths.prepareDirectories(rootDirectoryURL: target).books
            for book in expected {
                let copy = try XCTUnwrap(books.first { $0.id == book.id })
                XCTAssertEqual(copy.fileFingerprint, book.fileFingerprint)
                let bytes = try Data(contentsOf: folder.appendingPathComponent(copy.localFileName))
                XCTAssertEqual(EPUBImportService.sha256Hex(bytes), book.fileFingerprint)
            }
            func single<T: PersistentModel>(_ type: T.Type, _ context: ModelContext) throws -> T {
                let rows = try context.fetch(FetchDescriptor<T>())
                XCTAssertEqual(rows.count, 1)
                return try XCTUnwrap(rows.first)
            }
            let mark = try single(ReadingBookmarkRecord.self, original)
            let saved = try single(ReadingBookmarkRecord.self, restored)
            XCTAssertEqual(saved.id, mark.id)
            XCTAssertEqual(saved.bookID, mark.bookID)
            XCTAssertEqual(saved.locatorJSON, mark.locatorJSON)
            let note = try single(ReadingAnnotationRecord.self, original)
            let annotation = try single(ReadingAnnotationRecord.self, restored)
            XCTAssertEqual(annotation.id, note.id)
            XCTAssertEqual(annotation.bookID, note.bookID)
            XCTAssertEqual(annotation.locatorJSON, note.locatorJSON)
            XCTAssertEqual(annotation.noteText, note.noteText)
            let word = try single(WordLookupRecord.self, original)
            let actual = try single(WordLookupRecord.self, restored)
            XCTAssertEqual(actual.lookupKey, word.lookupKey)
            XCTAssertEqual(actual.surfaceForm, word.surfaceForm)
            XCTAssertEqual(actual.sourceBookID, word.sourceBookID)
            let state = WordReviewState.decode(actual.reviewData)
            XCTAssertEqual(state, WordReviewState.decode(word.reviewData))
            XCTAssertEqual(state.answers.count, 1)
            XCTAssertEqual(state.answers.first?.bookID, bookID)
            print("COPY-QA restore=\(name) books=\(books.count) marks=1 notes=1 words=1 reviews=1 term=\(actual.surfaceForm) due=\(Int(state.dueAt.timeIntervalSince1970))")
        }

        for name in ["other-book", "other-marks", "edited-note", "other-word", "other-review", "other-owner", "split"] {
            let vault = LibraryBackupVault(backupDirectoryURL: root.appendingPathComponent(name),
                                          libraryRootDirectoryURL: root, defaults: defaults)
            let old = try library(name, changed: false)
            let original = try await vault.createBackup(context: old.mainContext, options: .full, kind: .manual)
            let bytes = try Data(contentsOf: original.url)
            let split = name == "split"
            let next = split ? old : (try library(name, changed: true))
            let part = try await vault.createBackup(context: next.mainContext,
                options: split ? LibraryBackupOptions(scopes: [.library]) : .full, kind: .manual)
            let interim = try await vault.prune(using: limits)
            XCTAssertEqual(interim.removedCount, 0)
            XCTAssertEqual(try Data(contentsOf: original.url), bytes)
            let latest = try await vault.createBackup(context: next.mainContext,
                options: split ? LibraryBackupOptions(scopes: [.reading, .learning]) : .full, kind: .automatic)
            let ordered = try await vault.listBackups()
            XCTAssertEqual(ordered.map { $0.url.lastPathComponent },
                           [latest, part, original].map { $0.url.lastPathComponent })
            let seconds = ordered.map { Int($0.createdAt.timeIntervalSince1970) }
            let writes = try ordered.map { info in
                try XCTUnwrap(info.url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate)
                    .timeIntervalSince1970
            }
            let result = try await vault.prune(using: limits)
            let remaining = try await vault.listBackups()
            XCTAssertEqual(remaining.first?.url.lastPathComponent, latest.url.lastPathComponent)
            print("PRUNE-ORDER \(name) manifest=\(seconds) modified=\(writes) latest=\(files.fileExists(atPath: latest.url.path))")
            XCTAssertEqual(remaining.count, split ? 2 : 3)
            XCTAssertEqual(result.removedCount, split ? 1 : 0)
            XCTAssertEqual(result.protectedCount, split ? 0 : 1)
            if split {
                XCTAssertFalse(files.fileExists(atPath: original.url.path))
                try await verify([part.url, latest.url], against: old, name: name)
            } else {
                XCTAssertEqual(try Data(contentsOf: original.url), bytes)
                try await verify([original.url], against: old, name: name + "-old")
                try await verify([latest.url], against: next, name: name + "-new")
            }
            print("COPY-QA case=\(name) limit=2 kept=\(remaining.count) old=\(split ? "removed" : "unchanged") sha=\(EPUBImportService.sha256Hex(bytes))")
        }
    }

    func testChangingBackupScopesPreservesLastRestorableRecords() async throws {
        let cases: [(String, Set<LibraryBackupScope>, Set<LibraryBackupScope>)] = [
            ("full-settings", LibraryBackupOptions.full.scopes, [.settings]),
            ("full-books", LibraryBackupOptions.full.scopes, [.library]),
            ("records-settings", [.reading, .learning], [.settings])
        ]
        let root = temporaryDirectory()
        let defaults = isolatedDefaults()
        defer { clear(defaults); try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let source = try await writeVerticalJapaneseEPUB(to: root.appendingPathComponent("chapter.epub"))
        let imported = try await EPUBImportService(rootDirectoryURL: root).importBook(from: source, existingFingerprints: [])
        let db = try makeContainer()
        let context = db.mainContext
        let book = BookRecord(title: "月夜", author: "", localFileName: imported.localFileName,
            coverFileName: imported.coverFileName, fileFingerprint: imported.fileFingerprint)
        context.insert(book)
        let locator = makeLocator()
        let json = try XCTUnwrap(locator.readerJSONString)
        context.insert(ReadingBookmarkRecord(bookmarkKey: ReadingBookmarkStore.key(bookID: book.id, locator: locator),
            bookID: book.id, bookTitle: book.title, locatorJSON: json, chapterTitle: "", progress: 0.3))
        context.insert(ReadingAnnotationRecord(annotationKey: "note", bookID: book.id, bookTitle: book.title,
            locatorJSON: json, selectedText: "夜", noteText: "保留笔记", chapterTitle: "", progress: 0.3))
        let word = WordLookupRecord(explanation: WordExplanation(surfaceForm: "moon", lemma: nil, reading: nil,
            language: .english, partOfSpeech: nil, definitions: ["月"], usageNote: nil, sentenceContext: "The moon."),
            sourceBookID: book.id, isFavorite: true)
        var review = WordReviewState()
        review.grade(.known, at: Date(timeIntervalSince1970: 1_780_000_000), bookID: book.id)
        word.reviewData = try JSONEncoder().encode(review)
        context.insert(word)
        try context.save()
        let booksOnly = root.appendingPathComponent("book." + LibraryBackupService.fileExtension)
        _ = try await LibraryBackupService(rootDirectoryURL: root, defaults: defaults).exportArchive(
            context: context, to: booksOnly, options: LibraryBackupOptions(scopes: [.library]))
        for (name, old, new) in cases {
            let folder = root.appendingPathComponent(name)
            let vault = LibraryBackupVault(backupDirectoryURL: folder, libraryRootDirectoryURL: root, defaults: defaults)
            let limits = LibraryBackupPolicy(automaticEnabled: true, intervalDays: 1, retentionDays: 0,
                maximumBackupCount: 2, maximumTotalBytes: 0, automaticScopes: new, lastAutomaticBackupAt: nil)
            let first = try await vault.createBackup(context: context, options: LibraryBackupOptions(scopes: old), kind: .manual)
            let saved = try Data(contentsOf: first.url)
            for i in 1...3 {
                let latest = try await vault.createBackup(context: context, options: LibraryBackupOptions(scopes: new),
                                                          kind: i == 1 ? .manual : .automatic)
                let result = try await vault.prune(using: limits)
                XCTAssertTrue(FileManager.default.fileExists(atPath: latest.url.path))
                if i >= 2 { XCTAssertEqual(result.protectedCount, 1) }
                XCTAssertEqual(try Data(contentsOf: first.url), saved)
            }
            let listed = try await vault.listBackups()
            XCTAssertEqual(listed.count, 3)
            let fresh = try makeContainer()
            let target = root.appendingPathComponent("restore-" + name)
            let restore = LibraryBackupService(rootDirectoryURL: target, defaults: defaults)
            // A records-only backup deliberately carries no book files.
            if !old.contains(.library) { _ = try await restore.importArchive(from: booksOnly, context: fresh.mainContext) }
            _ = try await restore.importArchive(from: first.url, context: fresh.mainContext)
            let check = ModelContext(fresh)
            let restored = try XCTUnwrap(check.fetch(FetchDescriptor<BookRecord>()).first)
            XCTAssertEqual(restored.fileFingerprint, book.fileFingerprint)
            XCTAssertEqual(try check.fetch(FetchDescriptor<ReadingBookmarkRecord>()).map(\.bookID), [restored.id])
            XCTAssertEqual(try check.fetch(FetchDescriptor<ReadingAnnotationRecord>()).map(\.noteText), ["保留笔记"])
            let words = try check.fetch(FetchDescriptor<WordLookupRecord>())
            XCTAssertEqual(words.map(\.surfaceForm), ["moon"])
            XCTAssertEqual(WordReviewState.decode(words.first?.reviewData), review)
            print("SCOPE-QA \(name) limit=2 kept=\(listed.count) archive=unchanged books=1 bookmarks=1 notes=1 words=1 reviews=1")
        }
    }

    func testManagedVaultPrunesOldestByCountAndPreservesNewestOverSizeLimit() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let vault = LibraryBackupVault(
            backupDirectoryURL: workspace.appendingPathComponent(
                "backups",
                isDirectory: true
            ),
            libraryRootDirectoryURL: workspace.appendingPathComponent(
                "library",
                isDirectory: true
            ),
            defaults: isolatedDefaults()
        )
        let container = try makeContainer()
        for _ in 0 ..< 3 {
            _ = try await vault.createBackup(
                context: container.mainContext,
                options: LibraryBackupOptions(scopes: [.settings])
            )
        }
        var listedBackups = try await vault.listBackups()
        XCTAssertEqual(listedBackups.count, 3)

        let countResult = try await vault.prune(
            using: LibraryBackupPolicy(
                automaticEnabled: true,
                intervalDays: 7,
                retentionDays: 0,
                maximumBackupCount: 2,
                maximumTotalBytes: 0,
                automaticScopes: [.settings],
                lastAutomaticBackupAt: nil
            )
        )
        XCTAssertEqual(countResult.removedCount, 1)
        listedBackups = try await vault.listBackups()
        XCTAssertEqual(listedBackups.count, 2)

        let sizeResult = try await vault.prune(
            using: LibraryBackupPolicy(
                automaticEnabled: true,
                intervalDays: 7,
                retentionDays: 0,
                maximumBackupCount: 20,
                maximumTotalBytes: 1,
                automaticScopes: [.settings],
                lastAutomaticBackupAt: nil
            )
        )
        listedBackups = try await vault.listBackups()
        XCTAssertEqual(listedBackups.count, 1)
        XCTAssertTrue(sizeResult.isOverLimit)
        XCTAssertGreaterThan(sizeResult.remainingBytes, 1)
    }

    func testManagedVaultRemovesOnlyStalePartialExports() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let backupDirectory = workspace.appendingPathComponent(
            "backups",
            isDirectory: true
        )
        try FileManager.default.createDirectory(
            at: backupDirectory,
            withIntermediateDirectories: true
        )
        let stalePartial = backupDirectory.appendingPathComponent(
            ".interrupted.\(LibraryBackupService.fileExtension).partial"
        )
        let activePartial = backupDirectory.appendingPathComponent(
            ".active.\(LibraryBackupService.fileExtension).partial"
        )
        try Data("stale".utf8).write(to: stalePartial)
        try Data("active".utf8).write(to: activePartial)
        try FileManager.default.setAttributes(
            [.modificationDate: Date().addingTimeInterval(-25 * 60 * 60)],
            ofItemAtPath: stalePartial.path
        )

        let vault = LibraryBackupVault(
            backupDirectoryURL: backupDirectory,
            libraryRootDirectoryURL: workspace.appendingPathComponent("library"),
            defaults: isolatedDefaults()
        )
        _ = try await vault.listBackups()

        XCTAssertFalse(FileManager.default.fileExists(atPath: stalePartial.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: activePartial.path))
    }

    func testBackupDefaultValuePreservesNumberKinds() {
        XCTAssertEqual(BackupDefaultValue(NSNumber(value: true)), .bool(true))
        XCTAssertEqual(BackupDefaultValue(NSNumber(value: 7)), .integer(7))
        XCTAssertEqual(
            BackupDefaultValue(NSNumber(value: 1.25)),
            .double(1.25)
        )
    }

    func testSelectedBackupFolderPersistsAndVaultUsesItForManualAndAutomaticFiles() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let selectedFolder = workspace.appendingPathComponent(
            "iCloud-like-folder",
            isDirectory: true
        )
        try FileManager.default.createDirectory(
            at: selectedFolder,
            withIntermediateDirectories: true
        )
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let directoryStore = LibraryBackupDirectoryStore(defaults: defaults)
        try directoryStore.selectDirectory(selectedFolder)

        XCTAssertTrue(directoryStore.hasCustomDirectory)
        XCTAssertEqual(directoryStore.displayName, "iCloud-like-folder")

        let vault = LibraryBackupVault(
            libraryRootDirectoryURL: workspace.appendingPathComponent("library"),
            defaults: defaults
        )
        let container = try makeContainer()
        let automatic = try await vault.createBackup(
            context: container.mainContext,
            options: LibraryBackupOptions(scopes: [.settings])
        )
        let manual = try await vault.createBackup(
            context: container.mainContext,
            options: LibraryBackupOptions(scopes: [.settings]),
            kind: .manual
        )

        XCTAssertEqual(
            automatic.url.deletingLastPathComponent().standardizedFileURL,
            selectedFolder.standardizedFileURL
        )
        XCTAssertTrue(automatic.url.lastPathComponent.hasPrefix("自动备份-"))
        XCTAssertTrue(manual.url.lastPathComponent.hasPrefix("手动备份-"))

        let relaunchedVault = LibraryBackupVault(
            libraryRootDirectoryURL: workspace.appendingPathComponent("library"),
            defaults: defaults
        )
        let relaunchedBackups = try await relaunchedVault.listBackups()
        XCTAssertEqual(relaunchedBackups.count, 2)

        directoryStore.useDefaultDirectory()
        XCTAssertFalse(directoryStore.hasCustomDirectory)
        XCTAssertEqual(directoryStore.displayName, "App 本地/Jerreader Backups")
    }

    func testMissingSelectedBackupFolderDoesNotSilentlyFallBackToAppStorage() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let selectedFolder = workspace.appendingPathComponent(
            "folder-that-will-move",
            isDirectory: true
        )
        try FileManager.default.createDirectory(
            at: selectedFolder,
            withIntermediateDirectories: true
        )
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        try LibraryBackupDirectoryStore(defaults: defaults)
            .selectDirectory(selectedFolder)
        try FileManager.default.removeItem(at: selectedFolder)

        do {
            _ = try await LibraryBackupVault(defaults: defaults).listBackups()
            XCTFail("A missing selected folder must not fall back to local storage.")
        } catch LibraryBackupError.backupFolderUnavailable {
            // Expected: the UI asks the user to select the folder again.
        } catch {
            XCTFail("Unexpected error: \(error)")
        }
    }

    func testPolicyStoreReloadsPreferencesRestoredIntoDefaults() {
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let store = LibraryBackupPolicyStore(defaults: defaults)

        LibraryBackupService.restoreDefaults(
            [
                "backup.automatic.enabled": .bool(true),
                "backup.automatic.intervalDays": .integer(14),
                "backup.retention.days": .integer(90),
                "backup.retention.maximumCount": .integer(10),
                "backup.retention.maximumBytes": .double(
                    Double(500 * 1_024 * 1_024)
                ),
                "backup.automatic.scopes": .strings([
                    LibraryBackupScope.learning.rawValue,
                    LibraryBackupScope.settings.rawValue,
                ]),
            ],
            defaults: defaults
        )
        store.reloadPreferences()

        XCTAssertTrue(store.automaticEnabled)
        XCTAssertEqual(store.intervalDays, 14)
        XCTAssertEqual(store.retentionDays, 90)
        XCTAssertEqual(store.maximumBackupCount, 10)
        XCTAssertEqual(store.maximumTotalBytes, 500 * 1_024 * 1_024)
        XCTAssertEqual(store.automaticScopes, [.learning, .settings])
    }

    func testPolicyStoreNormalizesInvalidRuntimeValuesWithoutRecursing() {
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let store = LibraryBackupPolicyStore(defaults: defaults)

        store.intervalDays = 2
        store.retentionDays = 12
        store.maximumBackupCount = 4
        store.maximumTotalBytes = 42
        store.automaticScopes = []

        XCTAssertEqual(store.intervalDays, 7)
        XCTAssertEqual(store.retentionDays, 30)
        XCTAssertEqual(store.maximumBackupCount, 5)
        XCTAssertEqual(
            store.maximumTotalBytes,
            2 * 1_024 * 1_024 * 1_024
        )
        XCTAssertEqual(store.automaticScopes, [.settings])
        XCTAssertEqual(defaults.integer(forKey: "backup.automatic.intervalDays"), 7)
        XCTAssertEqual(defaults.integer(forKey: "backup.retention.days"), 30)
        XCTAssertEqual(defaults.integer(forKey: "backup.retention.maximumCount"), 5)
        XCTAssertEqual(
            Int64(defaults.double(forKey: "backup.retention.maximumBytes")),
            2 * 1_024 * 1_024 * 1_024
        )
        XCTAssertEqual(
            defaults.stringArray(forKey: "backup.automatic.scopes"),
            [LibraryBackupScope.settings.rawValue]
        )
    }

    // MARK: - Inheriting the backup regimen

    /// The point of the manifest carrying the regimen: a user who backs up
    /// only their reading progress still gets their schedule, retention and
    /// folder back on the new installation.
    func testArchiveCarriesTheBackupRegimenEvenWithoutTheSettingsScope() async throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let backupFolder = workspace.appendingPathComponent(
            "书房备份",
            isDirectory: true
        )
        try FileManager.default.createDirectory(
            at: backupFolder,
            withIntermediateDirectories: true
        )
        let archiveURL = workspace.appendingPathComponent(
            "regimen.\(LibraryBackupService.fileExtension)"
        )
        let sourceDefaults = isolatedDefaults()
        let targetDefaults = isolatedDefaults()
        defer {
            clear(sourceDefaults)
            clear(targetDefaults)
        }

        let sourcePolicy = LibraryBackupPolicyStore(defaults: sourceDefaults)
        sourcePolicy.automaticEnabled = true
        sourcePolicy.intervalDays = 3
        sourcePolicy.retentionDays = 90
        sourcePolicy.maximumBackupCount = 10
        sourcePolicy.maximumTotalBytes = 500 * 1_024 * 1_024
        sourcePolicy.automaticScopes = [.reading, .learning]
        try LibraryBackupDirectoryStore(defaults: sourceDefaults)
            .selectDirectory(backupFolder)

        let container = try makeContainer()
        let exported = try await LibraryBackupService(
            rootDirectoryURL: workspace.appendingPathComponent("source"),
            defaults: sourceDefaults
        ).exportArchive(
            context: container.mainContext,
            to: archiveURL,
            // Deliberately not `.settings`: the regimen must not ride on it.
            options: LibraryBackupOptions(scopes: [.reading])
        )

        let targetContainer = try makeContainer()
        let result = try await LibraryBackupService(
            rootDirectoryURL: workspace.appendingPathComponent("target"),
            defaults: targetDefaults
        ).importArchive(
            from: archiveURL,
            context: targetContainer.mainContext
        )

        XCTAssertFalse(result.didRestoreSettings)
        let profile = try XCTUnwrap(result.inheritedProfile)
        XCTAssertEqual(profile.folderDisplayName, "书房备份")
        XCTAssertEqual(
            profile.folderURL?.standardizedFileURL,
            backupFolder.standardizedFileURL
        )

        let targetPolicy = LibraryBackupPolicyStore(defaults: targetDefaults)
        XCTAssertTrue(targetPolicy.automaticEnabled)
        XCTAssertEqual(targetPolicy.intervalDays, 3)
        XCTAssertEqual(targetPolicy.retentionDays, 90)
        XCTAssertEqual(targetPolicy.maximumBackupCount, 10)
        XCTAssertEqual(targetPolicy.maximumTotalBytes, 500 * 1_024 * 1_024)
        XCTAssertEqual(targetPolicy.automaticScopes, [.reading, .learning])
        // The chain continues from the archive rather than firing at once.
        XCTAssertEqual(
            targetPolicy.lastAutomaticBackupAt?.timeIntervalSince1970 ?? 0,
            exported.createdAt.timeIntervalSince1970,
            accuracy: 1
        )
    }

    /// An archive from a build that offered other choices must not leave the
    /// pickers showing a row nothing can select.
    func testInheritedRegimenFallsBackForChoicesThisBuildNoLongerOffers() {
        let defaults = isolatedDefaults()
        defer { clear(defaults) }

        LibraryBackupPolicyStore.apply(
            LibraryBackupProfile(
                automaticEnabled: true,
                intervalDays: 2,
                retentionDays: 12,
                maximumBackupCount: 4,
                maximumTotalBytes: 42,
                automaticScopes: [],
                folderDisplayName: nil,
                folderPath: nil
            ),
            lastAutomaticBackupAt: nil,
            defaults: defaults
        )

        let store = LibraryBackupPolicyStore(defaults: defaults)
        XCTAssertTrue(store.automaticEnabled)
        XCTAssertEqual(store.intervalDays, 7)
        XCTAssertEqual(store.retentionDays, 30)
        XCTAssertEqual(store.maximumBackupCount, 5)
        XCTAssertEqual(store.maximumTotalBytes, 2 * 1_024 * 1_024 * 1_024)
        XCTAssertEqual(store.automaticScopes, LibraryBackupOptions.full.scopes)
        XCTAssertNil(store.lastAutomaticBackupAt)
    }

    func testAdoptingAReachableFolderTakesItOverAsTheBackupFolder() throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let first = workspace.appendingPathComponent("first", isDirectory: true)
        let second = workspace.appendingPathComponent("second", isDirectory: true)
        for folder in [first, second] {
            try FileManager.default.createDirectory(
                at: folder,
                withIntermediateDirectories: true
            )
        }
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let store = LibraryBackupDirectoryStore(defaults: defaults)
        try store.selectDirectory(first)

        XCTAssertTrue(store.adoptDirectory(second))
        XCTAssertEqual(store.displayName, "second")
        XCTAssertTrue(store.isSelectedDirectory(second))
        // Adopting what is already selected is a no-op success.
        XCTAssertTrue(store.adoptDirectory(second))
    }

    /// A folder named by an archive from another device is usually not
    /// reachable here. Failing to adopt it must not cost the user the folder
    /// they already had.
    func testReadoptingSameButMissingFolderDoesNotReportHealthyAuthorization() throws {
        let folder = temporaryDirectory()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let store = LibraryBackupDirectoryStore(defaults: defaults)
        try store.selectDirectory(folder)
        try FileManager.default.removeItem(at: folder)
        XCTAssertFalse(store.adoptDirectory(folder))
        XCTAssertThrowsError(try store.selectedDirectoryAccess())
    }

    func testUnavailableOldFolderDoesNotBlockAnUnrelatedFilePickerURL() throws {
        let workspace = temporaryDirectory()
        let oldFolder = workspace.appendingPathComponent("old", isDirectory: true)
        try FileManager.default.createDirectory(at: oldFolder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: workspace) }
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let store = LibraryBackupDirectoryStore(defaults: defaults)
        try store.selectDirectory(oldFolder)
        try FileManager.default.removeItem(at: oldFolder)

        let newlyPicked = workspace.appendingPathComponent("fresh.jerreader-backup")
        XCTAssertNil(try store.accessIfNeeded(for: newlyPicked))
        // The broken grant still reports an error for files which need it.
        XCTAssertThrowsError(try store.accessIfNeeded(for: oldFolder.appendingPathComponent("old.jerreader-backup")))
    }

    func testAdoptingAnUnreachableFolderLeavesThePreviousSelectionIntact() throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let kept = workspace.appendingPathComponent("kept", isDirectory: true)
        try FileManager.default.createDirectory(
            at: kept,
            withIntermediateDirectories: true
        )
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let store = LibraryBackupDirectoryStore(defaults: defaults)
        try store.selectDirectory(kept)

        let missing = workspace.appendingPathComponent(
            "never-existed",
            isDirectory: true
        )
        XCTAssertFalse(store.adoptDirectory(missing))
        XCTAssertTrue(store.hasCustomDirectory)
        XCTAssertEqual(store.displayName, "kept")
        XCTAssertTrue(store.isSelectedDirectory(kept))
        XCTAssertNotNil(try store.selectedDirectoryAccess())
    }

    /// Failing to adopt a folder when none was selected must leave the app on
    /// its local folder rather than on a half-written selection.
    func testFailedAdoptionFromDefaultFolderStaysOnTheDefaultFolder() throws {
        let workspace = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: workspace) }
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let store = LibraryBackupDirectoryStore(defaults: defaults)

        XCTAssertFalse(
            store.adoptDirectory(
                workspace.appendingPathComponent("nowhere", isDirectory: true)
            )
        )
        XCTAssertFalse(store.hasCustomDirectory)
        XCTAssertEqual(store.displayName, "App 本地/Jerreader Backups")
        XCTAssertNil(store.customDirectoryPath)
    }

    /// The app's own folder carries no folder hint: its path dies with the
    /// installation, so promising it to the next one would be a lie.
    func testDefaultFolderProducesNoFolderHint() {
        let defaults = isolatedDefaults()
        defer { clear(defaults) }
        let profile = LibraryBackupPolicyStore.currentProfile(defaults: defaults)
        XCTAssertNil(profile.folderDisplayName)
        XCTAssertNil(profile.folderPath)
        XCTAssertNil(profile.folderURL)
    }

    private func makeContainer(at url: URL? = nil) throws -> ModelContainer {
        try ModelContainer(
            for: BookRecord.self,
            ReadingBookmarkRecord.self,
            ReadingAnnotationRecord.self,
            TranslationFavoriteRecord.self,
            WordLookupRecord.self,
            WordEncounterRecord.self,
            GrammarNoteRecord.self, LearningReceipt.self, LearningLink.self,
            configurations: url.map { ModelConfiguration(url: $0) } ?? ModelConfiguration(isStoredInMemoryOnly: true)
        )
    }

    private func makeLocator() -> Locator {
        Locator(
            href: AnyURL(string: "chapter.xhtml")!,
            mediaType: .xhtml,
            title: "第一章",
            locations: .init(progression: 0.42, totalProgression: 0.42)
        )
    }

    private func temporaryDirectory() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent(
            "JerreaderBackupTests-\(UUID().uuidString)",
            isDirectory: true
        )
    }

    private func isolatedDefaults() -> UserDefaults {
        let suite = "JerreaderBackupTests.\(UUID().uuidString)"
        return UserDefaults(suiteName: suite)!
    }

    private func clear(_ defaults: UserDefaults) {
        for key in defaults.dictionaryRepresentation().keys {
            defaults.removeObject(forKey: key)
        }
    }

    private func backupEncoder() -> JSONEncoder {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.sortedKeys]
        return encoder
    }

    /// Reproduce the old v2 writer, which trusted whatever it read from
    /// Books. Recompute the archive digest, keeping the real source identity.
    private func legacyCopy(context: ModelContext, root: URL, at url: URL, date: Date = Date()) async throws {
        let options = LibraryBackupOptions(scopes: [.library, .reading])
        var snapshot = try LibraryBackupService.snapshot(context: context, options: options,
            screenshotComics: ScreenshotComicStore(rootDirectoryURL: root))
        XCTAssertEqual(snapshot.records.books.count, 1)
        var book = snapshot.records.books[0]
        let path = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books.appendingPathComponent(book.localFileName)
        let data = try Data(contentsOf: path)
        book.archivedFileSHA256 = EPUBImportService.sha256Hex(data)
        book.archivedFileSize = Int64(data.count)
        book.coverFileName = nil
        snapshot.records.books[0] = book
        let manifest = BackupManifest(version: 2, createdAt: date, appVersion: "test", appBuild: "97",
                                      summary: snapshot.summary, scopes: [.library, .reading])
        try await createArchive(at: url, entries: [
            "manifest.json": try backupEncoder().encode(manifest),
            "records.json": try backupEncoder().encode(snapshot.records),
            "Books/" + book.localFileName: data
        ])
    }

    private func rejectedExportAndLegacyCopy(
        _ service: LibraryBackupService, context: ModelContext, root: URL, bad: URL
    ) async throws {
        let book = try XCTUnwrap(context.fetch(FetchDescriptor<BookRecord>()).first)
        do {
            _ = try await service.exportArchive(context: context, to: bad, options: .full)
            XCTFail("A damaged local book must not produce a new backup")
        } catch LibraryBackupError.invalidBackupCopy(let name) {
            XCTAssertEqual(name, book.title)
            print("EXPORT-QA rejected=\(name) kind=\(book.sourceFormat)")
        }
        XCTAssertFalse(FileManager.default.fileExists(atPath: bad.path))
        try await legacyCopy(context: context, root: root, at: bad)
    }

    private func createArchive(
        at url: URL,
        entries: [String: Data],
        storeImages: Bool = false
    ) async throws {
        try FileManager.default.createDirectory(
            at: url.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        let archive = try await Archive(url: url, accessMode: .create)
        for (path, data) in entries.sorted(by: { $0.key < $1.key }) {
            try await archive.addEntry(
                with: path,
                type: .file,
                uncompressedSize: Int64(data.count),
                compressionMethod: storeImages && path != "ComicInfo.xml" ? .none : .deflate
            ) { position, size in
                let start = min(Int(position), data.count)
                let end = min(start + size, data.count)
                return data.subdata(in: start ..< end)
            }
        }
    }
}
