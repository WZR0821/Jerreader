import CoreGraphics
import ImageIO
import Foundation
import SwiftData
import XCTest
@testable import Jerreader

@MainActor
final class WordEncounterTests: XCTestCase {
    private var workspace: URL!
    private var media: LearningMediaStore!

    override func setUp() async throws {
        workspace = FileManager.default.temporaryDirectory
            .appendingPathComponent("JerreaderEncounterTests-\(UUID().uuidString)", isDirectory: true)
        media = LearningMediaStore(directory: workspace.appendingPathComponent("LearningMedia", isDirectory: true))
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: workspace)
    }

    // MARK: Migration

    func testVersion2StoreMigratesToVersion3WithDataIntactAndDefaultsForNewFields() throws {
        try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
        let url = workspace.appendingPathComponent("v2.store")
        let wordID = UUID(), favoriteID = UUID(), noteID = UUID()
        do {
            let schema = Schema(versionedSchema: JerreaderSchemaV2.self)
            let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, url: url)])
            let word = JerreaderSchemaV2.WordLookupRecord()
            word.id = wordID; word.lookupKey = "ja|猫"; word.surfaceForm = "猫"; word.languageRawValue = "ja"
            word.isFavorite = true; word.isInHistory = true; word.definitionsData = Data("[\"猫\"]".utf8)
            word.reviewData = try JSONEncoder().encode(WordReviewState(step: 2))
            container.mainContext.insert(word)
            let favorite = JerreaderSchemaV2.TranslationFavoriteRecord()
            favorite.id = favoriteID; favorite.favoriteKey = "k"; favorite.sourceText = "猫がいる。"
            favorite.translatedText = "有猫。"; favorite.sourceLanguageRawValue = "ja"
            favorite.targetLanguageRawValue = "zh-Hans"; favorite.providerIdentifier = "mock"
            favorite.practiceData = Data("p".utf8)
            container.mainContext.insert(favorite)
            let note = JerreaderSchemaV2.GrammarNoteRecord()
            note.id = noteID; note.title = "が"; note.sentence = "猫がいる。"; note.explanation = "主语"
            container.mainContext.insert(note)
            try container.mainContext.save()
        }
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        let upgraded = try ModelContainer(for: schema, migrationPlan: JerreaderMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, url: url)])
        let context = upgraded.mainContext
        let word = try XCTUnwrap(context.fetch(FetchDescriptor<WordLookupRecord>()).first)
        XCTAssertEqual(word.id, wordID)
        XCTAssertEqual(WordReviewState.decode(word.reviewData).step, 2)
        let favorite = try XCTUnwrap(context.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first)
        XCTAssertEqual(favorite.id, favoriteID)
        XCTAssertEqual(favorite.translatedText, "有猫。")
        XCTAssertEqual(favorite.practiceData, Data("p".utf8))
        XCTAssertNil(favorite.reviewData)
        XCTAssertEqual(favorite.sourceKindRawValue, "book")
        XCTAssertNil(favorite.pageIndex)
        XCTAssertNil(favorite.regionJSON)
        XCTAssertNil(favorite.cropFileName)
        XCTAssertEqual(try context.fetch(FetchDescriptor<GrammarNoteRecord>()).first?.id, noteID)
        XCTAssertTrue(try context.fetch(FetchDescriptor<WordEncounterRecord>()).isEmpty)
    }

    // MARK: Encounters

    func testSamePlaceCountsOnceMoreAndFillsWhatWasMissing() throws {
        let context = try makeContainer().mainContext
        let book = UUID()
        var input = WordEncounterInput(lookupKey: "ja|食べる", bookID: book, bookTitle: "本", sentence: "昨日、ご飯を食べました。")
        let first = try WordEncounterStore.record(input, at: Date(timeIntervalSince1970: 100), media: media, in: context)
        input.sentence = "昨日、 ご飯を食べました。"
        input.translation = "昨天吃了饭。"
        input.locatorJSON = "{\"href\":\"a\"}"
        let again = try WordEncounterStore.record(input, at: Date(timeIntervalSince1970: 200), media: media, in: context)
        XCTAssertEqual(first.id, again.id)
        XCTAssertEqual(again.seenCount, 2)
        XCTAssertEqual(again.lastSeenAt, Date(timeIntervalSince1970: 200))
        XCTAssertEqual(again.firstSeenAt, Date(timeIntervalSince1970: 100))
        XCTAssertEqual(again.translation, "昨天吃了饭。")
        XCTAssertEqual(again.locatorJSON, "{\"href\":\"a\"}")
        // Ensuring the place without counting it again.
        let ensured = try WordEncounterStore.record(input, countsSighting: false, media: media, in: context)
        XCTAssertEqual(ensured.seenCount, 2)
        // Another book is another encounter.
        input.bookID = UUID()
        try WordEncounterStore.record(input, media: media, in: context)
        let all = WordEncounterStore.encounters(for: "ja|食べる", in: context)
        XCTAssertEqual(all.count, 2)
        XCTAssertEqual(WordEncounterStore.encounterSummary(for: "ja|食べる", in: context),
            WordEncounterSummary(bookCount: 2, seenTotal: 3))
    }

    func testAWordKeepsThirtyEncountersWithTheFirstAndDropsTheCropsOfTheOthers() throws {
        let context = try makeContainer().mainContext
        let book = UUID()
        for index in 0 ..< 33 {
            let input = WordEncounterInput(lookupKey: "ja|猫", bookID: book, bookTitle: "本", sentence: "猫の文\(index)")
            let record = try WordEncounterStore.record(
                input, at: Date(timeIntervalSince1970: Double(1000 + index)), media: media, in: context)
            if index < 3 {
                record.cropFileName = try media.write(Data("crop\(index)".utf8))
                try context.save()
            }
        }
        let all = WordEncounterStore.encounters(for: "ja|猫", in: context)
        XCTAssertEqual(all.count, WordEncounterRules.cap)
        // The first encounter stays; of the others the least recently seen went.
        XCTAssertTrue(all.contains { $0.sentence == "猫の文0" })
        XCTAssertFalse(all.contains { $0.sentence == "猫の文1" })
        XCTAssertFalse(all.contains { $0.sentence == "猫の文2" })
        let files = (try? FileManager.default.contentsOfDirectory(atPath: media.directory.path)) ?? []
        XCTAssertEqual(files.count, 1, "only the kept first encounter's crop remains")
    }

    func testRemovingTheWordRemovesItsEncountersAndCropsButUnstarringKeepsThemInHistory() throws {
        let context = try makeContainer().mainContext
        let book = UUID()
        let record = try WordLookupStore.record(explanation("猫"), sourceBookID: book, in: context)
        record.isFavorite = true
        try context.save()
        let encounter = try WordEncounterStore.record(
            WordEncounterInput(lookupKey: record.lookupKey, bookID: book, bookTitle: "本", sentence: "猫がいる。"),
            media: media, in: context)
        encounter.cropFileName = try media.write(Data("c".utf8))
        try context.save()
        try WordLookupStore.setFavorite(false, for: record, in: context)
        XCTAssertEqual(WordEncounterStore.encounters(for: record.lookupKey, in: context).count, 1, "still in history")
        try WordLookupStore.removeFromHistory(record, media: media, in: context)
        XCTAssertTrue(try context.fetch(FetchDescriptor<WordLookupRecord>()).isEmpty)
        XCTAssertTrue(try context.fetch(FetchDescriptor<WordEncounterRecord>()).isEmpty)
        XCTAssertEqual((try? FileManager.default.contentsOfDirectory(atPath: media.directory.path))?.count, 0)
    }

    func testDeletingOneEncounterDeletesItsCrop() throws {
        let context = try makeContainer().mainContext
        let record = try WordEncounterStore.record(
            WordEncounterInput(lookupKey: "ja|猫", bookID: UUID(), sentence: "猫"), media: media, in: context)
        record.cropFileName = try media.write(Data("c".utf8))
        try context.save()
        try WordEncounterStore.delete(record, media: media, in: context)
        XCTAssertTrue(try context.fetch(FetchDescriptor<WordEncounterRecord>()).isEmpty)
        XCTAssertEqual((try? FileManager.default.contentsOfDirectory(atPath: media.directory.path))?.count, 0)
    }

    func testWordsBelongToABookByEncounterOrOldSource() throws {
        let context = try makeContainer().mainContext
        let book = UUID(), other = UUID()
        let a = try WordLookupStore.record(explanation("猫"), sourceBookID: other, in: context)
        let b = try WordLookupStore.record(explanation("犬"), sourceBookID: book, in: context)
        let c = try WordLookupStore.record(explanation("鳥"), sourceBookID: other, in: context)
        for word in [a, b, c] { word.isFavorite = true }
        try context.save()
        try WordEncounterStore.record(
            WordEncounterInput(lookupKey: a.lookupKey, bookID: book, sentence: "猫"), media: media, in: context)
        let belonging = Set(WordEncounterStore.words(belongingTo: book, in: context).map(\.lookupKey))
        XCTAssertEqual(belonging, [a.lookupKey, b.lookupKey])
    }

    func testBackfillMakesOneEncounterPerWordSentenceAndRunsOnce() async throws {
        let context = try makeContainer().mainContext
        let comic = BookRecord(title: "漫画", author: "", sourceFormat: BookFormat.comic.rawValue,
            localFileName: "c.cbz", fileFingerprint: "c")
        context.insert(comic)
        let word = try WordLookupStore.record(explanation("猫", sentence: "猫がいる。"),
            sourceBookID: comic.id, sourceBookTitle: "漫画", in: context)
        try WordLookupStore.record(explanation("犬", sentence: nil), in: context)
        let defaults = UserDefaults(suiteName: "JerreaderEncounterTests.\(UUID().uuidString)")!
        let made = await WordEncounterBackfill.runIfNeeded(in: context, defaults: defaults)
        XCTAssertEqual(made, 1)
        let encounter = try XCTUnwrap(context.fetch(FetchDescriptor<WordEncounterRecord>()).first)
        XCTAssertEqual(encounter.lookupKey, word.lookupKey)
        XCTAssertEqual(encounter.sentence, "猫がいる。")
        XCTAssertEqual(encounter.sourceKind, .comic)
        XCTAssertEqual(encounter.seenCount, 1)
        XCTAssertEqual(encounter.firstSeenAt, word.createdAt)
        XCTAssertEqual(encounter.lastSeenAt, word.lastLookedUpAt)
        XCTAssertNil(encounter.pageIndex)
        let again = await WordEncounterBackfill.runIfNeeded(in: context, defaults: defaults)
        XCTAssertEqual(again, 0)
    }

    // MARK: Status, marks, sessions

    func testMarkedAndNewWordsAreNotDueAndAnsweredOnesAre() throws {
        let context = try makeContainer().mainContext
        let now = Date(timeIntervalSince1970: 1_000_000)
        let fresh = try favoriteWord("新", in: context)
        let due = try favoriteWord("旧", in: context)
        let marked = try favoriteWord("既", in: context)
        for word in [due, marked] {
            var state = WordReviewState()
            state.grade(.known, at: now.addingTimeInterval(-3 * 86_400))
            word.reviewData = try JSONEncoder().encode(state)
        }
        try LearningStore.setMark(WordReviewState.markKnown, for: marked, in: context)
        XCTAssertEqual(LearningStore.status(of: fresh), .new)
        XCTAssertEqual(LearningStore.status(of: marked), .known)
        XCTAssertEqual(LearningStore.dueWords(at: now, in: context).map(\.id), [due.id])
        XCTAssertEqual(LearningStore.dueWordCount(at: now, in: context), 1)
        try LearningStore.clearMark(for: marked, in: context)
        XCTAssertEqual(LearningStore.dueWordCount(at: now, in: context), 2)
        // The review session: due first, then new words within the allowance.
        let session = LearningStore.reviewSession(at: now, in: context)
        XCTAssertEqual(Set(session.map(\.id)), [fresh.id, due.id, marked.id])
        XCTAssertEqual(session.first(where: { $0.id == fresh.id }) != nil, true)
        XCTAssertEqual(session.last?.id, fresh.id, "new words after due ones")
    }

    func testFavoriteSentencesReviewOnTheSameLadderAndBelongToTheirBook() throws {
        let context = try makeContainer().mainContext
        let now = Date(timeIntervalSince1970: 2_000_000)
        let book = UUID()
        let store = TranslationFavoriteStore(modelContext: context, media: media)
        for text in ["一つ目。", "二つ目。"] {
            _ = try store.setFavorite(true, bookID: book, bookTitle: "本", locatorJSON: nil,
                result: TranslationResult(sourceText: text, translatedText: "译", sourceLanguage: .japanese,
                    targetLanguage: .simplifiedChinese, providerIdentifier: "mock", providerVersion: "1", isFromCache: false))
        }
        XCTAssertEqual(LearningStore.dueFavoriteCount(bookID: book, at: now, in: context), 0, "never answered: new, not due")
        let favorite = try XCTUnwrap(context.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first)
        try LearningStore.grade(favorite, .known, at: now.addingTimeInterval(-2 * 86_400), in: context)
        XCTAssertEqual(LearningStore.state(of: favorite).step, 1)
        XCTAssertEqual(LearningStore.dueFavoriteCount(at: now.addingTimeInterval(86_400), in: context), 1)
        let counts = LearningStore.todayCounts(at: now, in: context)
        XCTAssertEqual(counts.newSentences, 1)
        // Answered 2 days before `now` on the 1-day step: due since yesterday.
        XCTAssertEqual(counts.dueSentences, 1)
        XCTAssertEqual(LearningStore.dueFavoriteCount(bookID: UUID(), at: now, in: context), 0)
    }

    func testLookingAFavoriteWordUpAgainOnALaterDayStepsItBackAndBringsItIntoToday() throws {
        let context = try makeContainer().mainContext
        let word = try favoriteWord("猫", in: context)
        var state = WordReviewState()
        state.grade(.known, at: Date(timeIntervalSince1970: 0))
        state.grade(.known, at: Date(timeIntervalSince1970: 1))
        word.reviewData = try JSONEncoder().encode(state)
        let now = Date(timeIntervalSince1970: 10 * 86_400)
        let applied = LearningStore.applyRelookup(to: word, previousLookupAt: now.addingTimeInterval(-2 * 86_400),
            now: now, in: context)
        XCTAssertTrue(applied)
        let after = LearningStore.state(of: word)
        XCTAssertEqual(after.step, 1)
        XCTAssertEqual(after.dueAt, now)
        XCTAssertFalse(LearningStore.applyRelookup(to: word, previousLookupAt: now, now: now, in: context))
    }

    // MARK: Crops

    func testCropIsMarginedScaledAndAJPEGAndAttachingStoresAFile() throws {
        let page = try makePage(width: 2000, height: 3000)
        let jpeg = try XCTUnwrap(LearningMediaStore.cropJPEG(from: page, blockBounds: CGRect(x: 0.2, y: 0.2, width: 0.4, height: 0.2)))
        XCTAssertEqual(Array(jpeg.prefix(2)), [0xFF, 0xD8])
        let source = try XCTUnwrap(CGImageSourceCreateWithData(jpeg as CFData, nil))
        let size = try XCTUnwrap(CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any])
        let width = size[kCGImagePropertyPixelWidth] as? Int ?? 0
        let height = size[kCGImagePropertyPixelHeight] as? Int ?? 0
        XCTAssertEqual(max(width, height), LearningMediaStore.maximumSide)
        // Block 0.4 x 0.2 of a 2000 x 3000 page, 15% more on each side: 1040 x 780 px.
        XCTAssertEqual(Double(width) / Double(height), 1040.0 / 780.0, accuracy: 0.02)
        let edge = LearningMediaStore.cropRegion(for: CGRect(x: 0, y: 0.9, width: 0.2, height: 0.1))
        XCTAssertEqual(edge.minX, 0, accuracy: 1e-9)
        XCTAssertEqual(edge.minY, 0.885, accuracy: 1e-9)
        XCTAssertEqual(edge.width, 0.23, accuracy: 1e-9)
        XCTAssertEqual(edge.height, 0.115, accuracy: 1e-9)

        let context = try makeContainer().mainContext
        let record = try WordEncounterStore.record(
            WordEncounterInput(lookupKey: "ja|猫", bookID: UUID(), sentence: "猫"), media: media, in: context)
        WordEncounterStore.attachCrop(jpeg, toEncounterKey: record.encounterKey, media: media, in: context)
        let name = try XCTUnwrap(record.cropFileName)
        XCTAssertEqual(media.data(for: name), jpeg)
        XCTAssertTrue(name.hasSuffix(".jpg"))
    }

    func testMissingPageDoesNotGuessWhichShortBalloonToRemoveOrIllustrate() throws {
        let context = try makeContainer().mainContext
        let store = TranslationFavoriteStore(modelContext: context, media: media)
        let book = UUID()
        let result = TranslationResult(sourceText: "ドキドキ", translatedText: "怦怦", sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese, providerIdentifier: "mock", providerVersion: "1", isFromCache: false)
        for page in [4, 5] {
            try store.setFavorite(true, bookID: book, bookTitle: "漫", locatorJSON: nil, result: result,
                                  comic: .init(pageIndex: page, regionJSON: nil))
        }
        store.attachCrop(Data("ambiguous".utf8), bookID: book, result: result)
        try store.setFavorite(false, bookID: book, bookTitle: "漫", locatorJSON: nil, result: result)
        let records = try context.fetch(FetchDescriptor<TranslationFavoriteRecord>())
        XCTAssertEqual(records.count, 2)
        XCTAssertTrue(records.allSatisfy { $0.cropFileName == nil })
        store.attachCrop(Data("page-5".utf8), bookID: book, result: result, pageIndex: 4)
        let name = try XCTUnwrap(records.first { $0.pageIndex == 4 }?.cropFileName)
        XCTAssertEqual(media.data(for: name), Data("page-5".utf8))
        XCTAssertNil(records.first { $0.pageIndex == 5 }?.cropFileName)
    }

    func testComicFavoriteKeepsPlaceAndCropAndDeletingItRemovesTheCrop() throws {
        let context = try makeContainer().mainContext
        let store = TranslationFavoriteStore(modelContext: context, media: media)
        let book = UUID()
        let result = TranslationResult(sourceText: "ドキドキ", translatedText: "怦怦", sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese, providerIdentifier: "mock", providerVersion: "1", isFromCache: false)
        let region = LearningRegion(x: 0.1, y: 0.2, w: 0.3, h: 0.4).jsonString
        _ = try store.setFavorite(true, bookID: book, bookTitle: "漫", locatorJSON: "{}", result: result,
            comic: .init(pageIndex: 4, regionJSON: region))
        store.attachCrop(Data("jpeg".utf8), bookID: book, result: result)
        let record = try XCTUnwrap(context.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first)
        XCTAssertEqual(record.sourceKind, .comic)
        XCTAssertEqual(record.pageIndex, 4)
        XCTAssertEqual(LearningRegion.decode(record.regionJSON), LearningRegion(x: 0.1, y: 0.2, w: 0.3, h: 0.4))
        let name = try XCTUnwrap(record.cropFileName)
        XCTAssertTrue(media.exists(name))
        _ = try store.setFavorite(false, bookID: book, bookTitle: "漫", locatorJSON: "{}", result: result)
        XCTAssertFalse(media.exists(name))
    }

    // MARK: Backup

    func testBackupRoundTripKeepsEncountersFavoritesAndCropBytesAndRemapsBooks() async throws {
        try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
        let sourceMedia = LearningMediaStore(directory: workspace.appendingPathComponent("source-media"))
        let targetMedia = LearningMediaStore(directory: workspace.appendingPathComponent("target-media"))
        let source = try makeContainer().mainContext
        let oldBook = BookRecord(id: UUID(), title: "漫画", author: "", sourceFormat: BookFormat.comic.rawValue,
            localFileName: "c.cbz", fileFingerprint: "round-trip")
        let newBook = BookRecord(id: UUID(), title: "漫画", author: "", sourceFormat: BookFormat.comic.rawValue,
            localFileName: "c2.cbz", fileFingerprint: "round-trip")
        source.insert(oldBook)
        let target = try makeContainer().mainContext
        target.insert(newBook)

        let word = try WordLookupStore.record(explanation("猫", sentence: "猫がいる。"), sourceBookID: oldBook.id, in: source)
        word.isFavorite = true
        let bookEncounter = try WordEncounterStore.record(
            WordEncounterInput(lookupKey: word.lookupKey, bookID: oldBook.id, bookTitle: "漫画", sentence: "猫がいる。",
                surface: "猫", translation: "有猫。", locatorJSON: "{\"href\":\"x\"}"),
            at: Date(timeIntervalSince1970: 100), media: sourceMedia, in: source)
        let cropBytes = Data((0 ..< 64).map { UInt8($0) })
        let comicEncounter = try WordEncounterStore.record(
            WordEncounterInput(lookupKey: word.lookupKey, bookID: oldBook.id, bookTitle: "漫画",
                sourceKind: .comic, isSoundEffect: true, sentence: "ニャー", pageIndex: 7,
                regionJSON: LearningRegion(x: 0.1, y: 0.2, w: 0.3, h: 0.4).jsonString),
            at: Date(timeIntervalSince1970: 200), media: sourceMedia, in: source)
        comicEncounter.cropFileName = try sourceMedia.write(cropBytes)
        let favoriteCrop = Data("favorite-crop".utf8)
        let favorite = TranslationFavoriteRecord(favoriteKey: "old", sourceText: "ニャー", translatedText: "喵",
            sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "mock",
            bookID: oldBook.id, bookTitle: "漫画", locatorJSON: nil)
        favorite.sourceKindRawValue = "comic"; favorite.pageIndex = 7
        favorite.regionJSON = comicEncounter.regionJSON
        favorite.cropFileName = try sourceMedia.write(favoriteCrop)
        var review = WordReviewState(); review.grade(.known, at: Date(timeIntervalSince1970: 5), bookID: oldBook.id)
        favorite.reviewData = try JSONEncoder().encode(review)
        source.insert(favorite)
        try source.save()

        let archive = workspace.appendingPathComponent("learning.\(LibraryBackupService.fileExtension)")
        let defaults = UserDefaults(suiteName: "JerreaderEncounterTests.\(UUID().uuidString)")!
        _ = try await LibraryBackupService(rootDirectoryURL: workspace.appendingPathComponent("s"), defaults: defaults,
            media: sourceMedia).exportArchive(context: source, to: archive, options: LibraryBackupOptions(scopes: [.learning]))
        _ = try await LibraryBackupService(rootDirectoryURL: workspace.appendingPathComponent("t"), defaults: defaults,
            media: targetMedia).importArchive(from: archive, context: target)

        let encounters = try target.fetch(FetchDescriptor<WordEncounterRecord>())
        XCTAssertEqual(encounters.count, 2)
        XCTAssertTrue(encounters.allSatisfy { $0.bookID == newBook.id })
        let restoredBook = try XCTUnwrap(encounters.first { $0.pageIndex == nil })
        XCTAssertEqual(restoredBook.sentence, "猫がいる。")
        XCTAssertEqual(restoredBook.surface, "猫")
        XCTAssertEqual(restoredBook.translation, "有猫。")
        XCTAssertEqual(restoredBook.locatorJSON, "{\"href\":\"x\"}")
        XCTAssertEqual(restoredBook.firstSeenAt, bookEncounter.firstSeenAt)
        XCTAssertEqual(restoredBook.encounterKey, WordEncounterRules.key(
            lookupKey: word.lookupKey, bookID: newBook.id.uuidString, pageIndex: nil, sentence: "猫がいる。"))
        let restoredComic = try XCTUnwrap(encounters.first { $0.pageIndex == 7 })
        XCTAssertTrue(restoredComic.isSoundEffect)
        XCTAssertEqual(restoredComic.sourceKind, .comic)
        XCTAssertEqual(restoredComic.regionJSON, comicEncounter.regionJSON)
        XCTAssertEqual(targetMedia.data(for: try XCTUnwrap(restoredComic.cropFileName)), cropBytes)

        let restoredFavorite = try XCTUnwrap(target.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first)
        XCTAssertEqual(restoredFavorite.sourceKind, .comic)
        XCTAssertEqual(restoredFavorite.pageIndex, 7)
        XCTAssertEqual(restoredFavorite.regionJSON, favorite.regionJSON)
        XCTAssertEqual(targetMedia.data(for: try XCTUnwrap(restoredFavorite.cropFileName)), favoriteCrop)
        let restoredReview = LearningStore.state(of: restoredFavorite)
        XCTAssertEqual(restoredReview.step, 1)
        XCTAssertEqual(restoredReview.answers.first?.bookID, newBook.id)
        XCTAssertEqual(restoredFavorite.bookID, newBook.id)
    }

    func testOldBackupWithoutNewFieldsStillRestores() throws {
        let json = #"{"books":[],"bookmarks":[],"annotations":[],"words":[],"favorites":[{"id":"\#(UUID().uuidString)","favoriteKey":"k","sourceText":"a","translatedText":"b","sourceLanguageRawValue":"en","targetLanguageRawValue":"zh-Hans","providerIdentifier":"mock","createdAt":0,"updatedAt":0}]}"#
        let records = try JSONDecoder().decode(BackupRecords.self, from: Data(json.utf8))
        XCTAssertNil(records.encounters)
        XCTAssertNil(records.favorites[0].cropFileName)
        XCTAssertNil(records.favorites[0].sourceKindRawValue)
    }

    // MARK: Helpers

    /// A ModelContext does not keep its container alive; the test holds them until it ends.
    private var heldContainers: [ModelContainer] = []

    private func makeContainer() throws -> ModelContainer {
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        heldContainers.append(container)
        return container
    }

    private func explanation(_ word: String, sentence: String? = "文。") -> WordExplanation {
        WordExplanation(surfaceForm: word, lemma: nil, reading: nil, language: .japanese, partOfSpeech: nil,
            definitions: ["意味"], usageNote: nil, sentenceContext: sentence)
    }

    private func favoriteWord(_ word: String, in context: ModelContext) throws -> WordLookupRecord {
        let record = try WordLookupStore.record(explanation(word), in: context)
        record.isFavorite = true
        try context.save()
        return record
    }

    private func makePage(width: Int, height: Int) throws -> CGImage {
        let context = try XCTUnwrap(CGContext(data: nil, width: width, height: height, bitsPerComponent: 8,
            bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.setFillColor(CGColor(red: 0.9, green: 0.8, blue: 0.7, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        return try XCTUnwrap(context.makeImage())
    }
}
