import SwiftData
import XCTest
@testable import Jerreader

@MainActor
final class TranslationFavoriteStoreTests: XCTestCase {
    func testFavoriteRoundTripPersistsTranslationContext() throws {
        let container = try makeContainer()
        let store = TranslationFavoriteStore(modelContext: container.mainContext)
        let bookID = UUID()
        let result = makeResult(translatedText: "夜色很安静。")

        XCTAssertFalse(
            store.isFavorite(
                bookID: bookID,
                sourceText: result.sourceText,
                sourceLanguage: .english,
                targetLanguage: .simplifiedChinese
            )
        )
        XCTAssertTrue(
            try store.setFavorite(
                true,
                bookID: bookID,
                bookTitle: "Quiet Night",
                locatorJSON: #"{"href":"chapter.xhtml"}"#,
                result: result
            )
        )

        let records = try container.mainContext.fetch(
            FetchDescriptor<TranslationFavoriteRecord>()
        )
        let record = try XCTUnwrap(records.first)
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(record.sourceText, result.sourceText)
        XCTAssertEqual(record.translatedText, result.translatedText)
        XCTAssertEqual(record.sourceLanguage, .english)
        XCTAssertEqual(record.targetLanguage, .simplifiedChinese)
        XCTAssertEqual(record.bookID, bookID)
        XCTAssertEqual(record.bookTitle, "Quiet Night")
    }

    func testEquivalentFavoriteUpdatesInsteadOfDuplicatingAndCanBeRemoved() throws {
        let container = try makeContainer()
        let store = TranslationFavoriteStore(modelContext: container.mainContext)
        let bookID = UUID()

        _ = try store.setFavorite(
            true,
            bookID: bookID,
            bookTitle: "Book",
            locatorJSON: nil,
            result: makeResult(sourceText: "  The night was quiet. ", translatedText: "旧译文")
        )
        _ = try store.setFavorite(
            true,
            bookID: bookID,
            bookTitle: "Book",
            locatorJSON: nil,
            result: makeResult(sourceText: "The   night was quiet.", translatedText: "新译文")
        )

        var records = try container.mainContext.fetch(
            FetchDescriptor<TranslationFavoriteRecord>()
        )
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(records.first?.translatedText, "新译文")

        _ = try store.setFavorite(
            false,
            bookID: bookID,
            bookTitle: "Book",
            locatorJSON: nil,
            result: makeResult(sourceText: "The night was quiet.", translatedText: "新译文")
        )
        records = try container.mainContext.fetch(
            FetchDescriptor<TranslationFavoriteRecord>()
        )
        XCTAssertTrue(records.isEmpty)
    }

    func testFavoriteKeySeparatesBooksAndLanguagePairs() {
        let bookID = UUID()
        let base = TranslationFavoriteStore.favoriteKey(
            bookID: bookID,
            sourceText: "Text",
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese
        )
        let anotherBook = TranslationFavoriteStore.favoriteKey(
            bookID: UUID(),
            sourceText: "Text",
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese
        )
        let anotherTarget = TranslationFavoriteStore.favoriteKey(
            bookID: bookID,
            sourceText: "Text",
            sourceLanguage: .english,
            targetLanguage: .japanese
        )

        XCTAssertNotEqual(base, anotherBook)
        XCTAssertNotEqual(base, anotherTarget)
    }

    func testShortComicLinesStaySeparateAndResumeOnRefavorite() throws {
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let context = container.mainContext
        let store = TranslationFavoriteStore(modelContext: context)
        let book = UUID()
        func toggle(_ enabled: Bool, _ page: Int, _ text: String) throws {
            try store.setFavorite(enabled, bookID: book, bookTitle: "漫画", locatorJSON: nil,
                result: makeResult(sourceText: "Right?", translatedText: text), comic: .init(pageIndex: page, regionJSON: nil))
        }
        try toggle(true, 4, "是吧？")
        try toggle(true, 5, "右边？")
        try toggle(true, 4, "对吗？")
        let cards = try context.fetch(FetchDescriptor<TranslationFavoriteRecord>())
        XCTAssertEqual(cards.count, 2)
        let card = try XCTUnwrap(cards.first { $0.pageIndex == 4 })
        let key = card.favoriteKey
        try LearningStore.grade(card, .unknown, in: context)
        let review = card.reviewData
        XCTAssertEqual(LearningStore.todayCounts(in: context).reviewedToday, 1)
        try toggle(false, 4, "对吗？")
        XCTAssertEqual(LearningStore.todayCounts(in: context).reviewedToday, 1)
        XCTAssertEqual(LearningStore.todayCounts(in: context).introducedSentences, 1)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<TranslationFavoriteRecord>()), 1)
        try toggle(true, 4, "是吗？")
        let restored = try XCTUnwrap(context.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first { $0.pageIndex == 4 })
        XCTAssertEqual(restored.favoriteKey, key)
        XCTAssertEqual(restored.reviewData, review)
        XCTAssertEqual(LearningStore.todayCounts(in: context).reviewedToday, 1)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<FSRSStateRecord>()), 1)
    }

    func testCardNotesRemapAndKeepLocalEditsAndRemovalsAcrossThreeRestores() throws {
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        func container() throws -> ModelContainer {
            try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        }
        let from = try container(), to = try container()
        let source = from.mainContext, target = to.mainContext
        for note in [PersonalCardNote(word: false, card: "old", title: "文", book: "本", text: "旧 #标签"),
                     PersonalCardNote(word: true, card: "word", title: "词", book: "本", text: "旧"),
                     PersonalCardNote(word: true, card: "demo|word", title: "词", book: "本", text: "演示")] {
            try LearningUpgrade.put(note.id, note.encoded(), in: source)
        }
        try source.save()
        let data = try LibraryBackupLearningFoundation.export(from: source)
        XCTAssertEqual(data.cardNotes?.count, 2)
        func restore() throws {
            try LibraryBackupLearningFoundation.merge(data, bookIDMap: [:], favoriteRemap: ["old": "new"], into: target)
            try target.save()
        }
        try restore()
        let saved = try XCTUnwrap(LearningUpgrade.link("memo:sentence:new", in: target))
        XCTAssertEqual(PersonalCardNote.read(key: saved.key, value: saved.value)?.text, "旧 #标签")
        XCTAssertNil(try LearningUpgrade.link("memo:sentence:old", in: target))
        let local = PersonalCardNote(word: true, card: "word", title: "词", book: "本", text: "本机修改")
        try LearningUpgrade.put(local.id, local.encoded(), in: target)
        try LearningUpgrade.put(saved.key, "", in: target)
        try target.save()
        try restore()
        try restore()
        XCTAssertEqual(try LibraryBackupLearningFoundation.export(from: target).cardNotes, [local])
        XCTAssertEqual(try target.fetchCount(FetchDescriptor<FSRSStateRecord>()), 0)
    }

    func testDetachedWordReviewRestoresOnceWithoutRevivingLookupHistory() throws {
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        func container() throws -> ModelContainer {
            try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        }
        let from = try container(), to = try container()
        let source = from.mainContext, target = to.mainContext
        let old = UUID(), mapped = UUID()
        let explanation = WordExplanation(surfaceForm: "went", lemma: "go", reading: nil,
            language: .english, partOfSpeech: "动词", definitions: ["去"], usageNote: nil, sentenceContext: nil)
        let row = try WordLookupStore.record(explanation, in: source)
        try WordLookupStore.setFavorite(true, for: row, in: source)
        try LearningStore.gradeWord(row, .known, bookID: old, in: source)
        let before = WordReviewState.decode(row.reviewData)
        try WordLookupStore.removeFromHistory(row, in: source)
        try WordLookupStore.setFavorite(false, for: row, in: source)
        let archive = try JSONEncoder().encode(LibraryBackupLearningFoundation.export(from: source))
        let data = try JSONDecoder().decode(BackupLearningFoundation.self, from: archive)
        XCTAssertEqual(data.scheduleLinks?.filter { $0.word == true }.count, 1)
        for _ in 0..<3 {
            try LibraryBackupLearningFoundation.merge(data, bookIDMap: [old: mapped], into: target)
            try target.save()
        }
        XCTAssertEqual(try target.fetchCount(FetchDescriptor<WordLookupRecord>()), 0)
        let new = try WordLookupStore.record(explanation, in: target)
        XCTAssertFalse(new.isFavorite)
        try WordLookupStore.setFavorite(true, for: new, in: target)
        let after = WordReviewState.decode(new.reviewData)
        XCTAssertEqual(after.answers.map(\.eventID), before.answers.map(\.eventID))
        XCTAssertEqual(after.answers.first?.bookID, mapped)
        XCTAssertEqual(after.dueAt, before.dueAt)
        XCTAssertEqual(try target.fetchCount(FetchDescriptor<FSRSStateRecord>()), 1)
        XCTAssertNil(try LibraryBackupLearningFoundation.export(from: target).scheduleLinks)
    }

    func testPauseSurvivesThreeRestoresIntoAnotherBookIDWithoutRevivingConsent() throws {
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        func container() throws -> ModelContainer {
            try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        }
        let from = try container(), to = try container()
        let source = from.mainContext, target = to.mainContext
        let old = UUID(), mapped = UUID()
        let result = makeResult(sourceText: "Right?", translatedText: "对吗？")
        func save(_ enabled: Bool, _ context: ModelContext, book: UUID) throws {
            try TranslationFavoriteStore(modelContext: context).setFavorite(enabled, bookID: book, bookTitle: "漫画",
                locatorJSON: nil, result: result, comic: .init(pageIndex: 4, regionJSON: nil))
        }
        try save(true, source, book: old)
        let card = try XCTUnwrap(source.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first)
        try LearningStore.grade(card, .unknown, in: source)
        let before = WordReviewState.decode(card.reviewData)
        try save(false, source, book: old)
        try LearningUpgrade.put("attempt:test", "NOT_PORTABLE", in: source)
        try source.save()
        let archive = try JSONEncoder().encode(LibraryBackupLearningFoundation.export(from: source))
        XCTAssertFalse(String(decoding: archive, as: UTF8.self).contains("NOT_PORTABLE"))
        let foundation = try JSONDecoder().decode(BackupLearningFoundation.self, from: archive)
        XCTAssertEqual(foundation.scheduleLinks?.count, 1)
        for _ in 0..<3 {
            try LibraryBackupLearningFoundation.merge(foundation, bookIDMap: [old: mapped], into: target)
            try target.save()
        }
        XCTAssertEqual(try target.fetchCount(FetchDescriptor<TranslationFavoriteRecord>()), 0)
        try save(true, target, book: mapped)
        let resumed = try XCTUnwrap(target.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first)
        let after = WordReviewState.decode(resumed.reviewData)
        XCTAssertEqual(after.dueAt, before.dueAt)
        XCTAssertEqual(after.answers.map(\.eventID), before.answers.map(\.eventID))
        XCTAssertEqual(after.answers.first?.bookID, mapped)
        XCTAssertEqual(try target.fetchCount(FetchDescriptor<FSRSStateRecord>()), 1)
        XCTAssertNil(try LearningUpgrade.link("attempt:test", in: target))
    }

    func testLaterFavoriteTakesOverAnIndependentScheduleWithoutInventingRatings() throws {
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let context = container.mainContext
        let store = TranslationFavoriteStore(modelContext: context)
        let book = UUID(), due = Date(timeIntervalSince1970: 10_000)
        let result = makeResult(sourceText: "Right?", translatedText: "对吗？")
        let source = ReadSentenceRecord(sentenceKey: "s", bookID: book, bookTitle: "漫画", sourceKind: "comic",
            sourceText: result.sourceText, translatedText: result.translatedText, sourceLanguage: result.sourceLanguage.rawValue,
            targetLanguage: result.targetLanguage.rawValue, providerIdentifier: result.providerIdentifier, pageIndex: 4)
        context.insert(source)
        let old = FSRSStateRecord(itemKind: "direct", itemKey: "s", dueAt: due)
        old.lastReviewAt = due.addingTimeInterval(-600)
        old.reps = 2
        context.insert(old)
        try LearningUpgrade.run(in: context)
        for _ in 0..<2 {
            try store.setFavorite(true, bookID: book, bookTitle: "漫画", locatorJSON: nil, result: result,
                                  comic: .init(pageIndex: 4, regionJSON: nil))
            let card = try XCTUnwrap(context.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first)
            let state = WordReviewState.decode(card.reviewData)
            XCTAssertEqual(old.stateKey, "sentence|" + card.favoriteKey)
            XCTAssertTrue(state.answers.isEmpty && !state.isNew)
            XCTAssertFalse(state.isDue(at: due.addingTimeInterval(-1)))
            XCTAssertTrue(state.isDue(at: due))
            try store.delete(card)
            XCTAssertEqual(old.stateKey, "direct|s")
            XCTAssertEqual(old.reps, 2)
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<FSRSStateRecord>()), 1)
        }
    }

    private func makeContainer() throws -> ModelContainer {
        try ModelContainer(
            for: TranslationFavoriteRecord.self,
            WordEncounterRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
    }

    private func makeResult(
        sourceText: String = "The night was quiet.",
        translatedText: String
    ) -> TranslationResult {
        TranslationResult(
            sourceText: TranslationCacheStore.normalizedText(sourceText),
            translatedText: translatedText,
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese,
            providerIdentifier: TranslationCacheStore.appleProviderIdentifier,
            providerVersion: TranslationCacheStore.appleProviderVersion,
            isFromCache: false
        )
    }
}
