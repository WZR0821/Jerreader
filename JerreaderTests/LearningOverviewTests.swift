import Foundation
import SwiftData
import SwiftUI
import XCTest
@testable import Jerreader

/// 2.7.0 学习页 (今天｜词句本): the rules behind the screens, then the builders
/// against an in-memory store.
@MainActor
final class LearningOverviewTests: XCTestCase {
    private let day: TimeInterval = 86_400
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private var calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }()
    private var workspace: URL!
    private var media: LearningMediaStore!

    override func setUp() async throws {
        workspace = FileManager.default.temporaryDirectory
            .appendingPathComponent("JerreaderLearningOverviewTests-\(UUID().uuidString)", isDirectory: true)
        media = LearningMediaStore(directory: workspace.appendingPathComponent("LearningMedia", isDirectory: true))
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: workspace)
    }

    // MARK: 今天的数字

    func testSummaryRingIsReviewedOverReviewedPlusDuePlusNew() {
        let counts = LearningStore.TodayCounts(
            dueWords: 2, dueSentences: 1, newWords: 3, newSentences: 1,
            introducedWords: 0, introducedSentences: 0, reviewedToday: 3
        )
        let summary = LearningTodaySummary(counts: counts, sessionCount: 5)
        XCTAssertEqual(summary.reviewed, 3)
        XCTAssertEqual(summary.due, 3)
        XCTAssertEqual(summary.new, 4)
        XCTAssertEqual(summary.total, 10)
        XCTAssertEqual(summary.fraction, 0.3, accuracy: 0.0001)
        XCTAssertEqual(summary.detail, "到期 3 · 新 4")
        XCTAssertEqual(summary.buttonTitle, "开始复习 · 5")
        XCTAssertTrue(summary.hasWork)
    }

    func testSummaryAtZeroSaysTheDayIsDoneAndTheRingIsEmptyWithoutWork() {
        let empty = LearningTodaySummary()
        XCTAssertEqual(empty.fraction, 0)
        XCTAssertFalse(empty.hasWork)
        XCTAssertEqual(empty.buttonTitle, "今天的做完了")
        var done = LearningTodaySummary()
        done.reviewed = 4
        XCTAssertEqual(done.fraction, 1, accuracy: 0.0001)
        XCTAssertEqual(done.buttonTitle, "今天的做完了")
        XCTAssertEqual(done.detail, "到期 0 · 新 0")
    }

    func testRepeatedLookupsNeedTwoPlacesInTheLastWeek() {
        let sightings = [
            LearningRecentRules.Sighting(lookupKey: "ja|a", lastSeenAt: now.addingTimeInterval(-1 * day)),
            LearningRecentRules.Sighting(lookupKey: "ja|a", lastSeenAt: now.addingTimeInterval(-3 * day)),
            LearningRecentRules.Sighting(lookupKey: "ja|b", lastSeenAt: now.addingTimeInterval(-1 * day)),
            LearningRecentRules.Sighting(lookupKey: "ja|b", lastSeenAt: now.addingTimeInterval(-9 * day)),
            LearningRecentRules.Sighting(lookupKey: "ja|c", lastSeenAt: now.addingTimeInterval(-2 * day)),
            LearningRecentRules.Sighting(lookupKey: "ja|c", lastSeenAt: now.addingTimeInterval(-3 * day)),
            LearningRecentRules.Sighting(lookupKey: "ja|c", lastSeenAt: now.addingTimeInterval(-4 * day)),
        ]
        XCTAssertEqual(LearningRecentRules.repeatedKeys(sightings, now: now, calendar: calendar), ["ja|c", "ja|a"])
    }

    func testNewlyCollectedAreTheNeverAnsweredOnesAfterTheLastReview() {
        let fresh = LearningRecentRules.Candidate(id: UUID(), stamp: now.addingTimeInterval(-3_600), isNew: true)
        let older = LearningRecentRules.Candidate(id: UUID(), stamp: now.addingTimeInterval(-3 * day), isNew: true)
        let answered = LearningRecentRules.Candidate(id: UUID(), stamp: now, isNew: false)
        let lastReview = now.addingTimeInterval(-day)
        XCTAssertEqual(
            LearningRecentRules.newlyCollected([older, answered, fresh], lastReviewAt: lastReview).map(\.id), [fresh.id]
        )
        XCTAssertEqual(
            LearningRecentRules.newlyCollected([older, answered, fresh], lastReviewAt: nil).map(\.id), [fresh.id, older.id]
        )
    }

    // MARK: 词语筛选

    private func item(
        _ surface: String, _ status: VocabularyStatus, favorite: Bool = true, history: Bool = true,
        books: Set<UUID> = [], sound: Bool = false, due: Bool = false, activity: TimeInterval = 0
    ) -> NotebookWordItem {
        NotebookWordItem(
            id: UUID(), lookupKey: "ja|\(surface)", surface: surface, reading: nil, definition: "意味 \(surface)",
            status: status, isFavorite: favorite, isInHistory: history,
            lastLookedUpAt: now.addingTimeInterval(activity), bookIDs: books, hasSoundEffect: sound,
            bookCount: books.count, seenTotal: books.count, cropFileName: nil, isDue: due,
            activityAt: now.addingTimeInterval(activity), haystack: "\(surface) 意味 \(surface)"
        )
    }

    func testWordFilterByStatusBarMenuAndBook() {
        let book = UUID(), other = UUID()
        let words = [
            item("新", .new, books: [book], activity: 5),
            item("学", .learning, books: [book], activity: 4),
            item("熟", .familiar, books: [other], activity: 3),
            item("掌", .known, books: [book, other], activity: 2),
            item("忽", .ignored, books: [book], activity: 1),
            item("音", .new, books: [other], sound: true, activity: 6),
            item("史", .new, favorite: false, books: [], activity: 7),
        ]
        func surfaces(_ query: NotebookWordQuery) -> [String] {
            NotebookWordFilter.apply(words, query).map(\.surface)
        }
        XCTAssertEqual(surfaces(NotebookWordQuery()), ["音", "新", "学", "熟", "掌"], "全部 leaves out 已忽略 and what is not collected")
        XCTAssertEqual(surfaces(NotebookWordQuery(status: .new)), ["音", "新"])
        XCTAssertEqual(surfaces(NotebookWordQuery(status: .known)), ["掌"])
        XCTAssertEqual(surfaces(NotebookWordQuery(menu: .ignored)), ["忽"])
        XCTAssertEqual(surfaces(NotebookWordQuery(menu: .soundEffect)), ["音"])
        XCTAssertEqual(surfaces(NotebookWordQuery(menu: .recent)), ["史", "音", "新", "学", "熟", "掌", "忽"], "最近查过 is the history, newest first")
        XCTAssertEqual(surfaces(NotebookWordQuery(bookID: book)), ["新", "学", "掌"])
        XCTAssertEqual(surfaces(NotebookWordQuery(bookID: other, status: .new)), ["音"])
        XCTAssertEqual(surfaces(NotebookWordQuery(search: "意味 熟")), ["熟"])
        XCTAssertEqual(surfaces(NotebookWordQuery(search: "没有")), [])
    }

    func testStatusCountsFollowTheBookAndLeaveOutIgnored() {
        let book = UUID()
        let words = [
            item("a", .new, books: [book]), item("b", .new), item("c", .known, books: [book]),
            item("d", .ignored, books: [book]), item("e", .learning, favorite: false, books: [book]),
        ]
        let all = NotebookWordFilter.statusCounts(words, bookID: nil)
        XCTAssertEqual(all[.new], 2)
        XCTAssertEqual(all[.known], 1)
        XCTAssertNil(all[.learning], "a word that is only in the history has no status")
        let inBook = NotebookWordFilter.statusCounts(words, bookID: book)
        XCTAssertEqual(inBook[.new], 1)
        XCTAssertEqual(inBook[.known], 1)
    }

    func testSentenceFilterBySourceBookAndSearch() {
        let book = UUID(), comic = UUID()
        func sentence(_ text: String, kind: LearningSourceKind, bookID: UUID, at: TimeInterval) -> NotebookSentenceItem {
            NotebookSentenceItem(
                id: UUID(), sourceText: text, translatedText: "译 \(text)", bookID: bookID, bookTitle: "书",
                sourceKind: kind, cropFileName: kind == .comic ? "a.jpg" : nil, locatorJSON: "{}", pageIndex: nil,
                regionJSON: nil, isDue: false, updatedAt: now.addingTimeInterval(at), haystack: "\(text) 译 \(text) 书"
            )
        }
        let items = [
            sentence("本一", kind: .book, bookID: book, at: 1),
            sentence("漫一", kind: .comic, bookID: comic, at: 3),
            sentence("本二", kind: .book, bookID: book, at: 2),
        ]
        XCTAssertEqual(NotebookSentenceFilter.apply(items, bookID: nil, source: .all, search: "").map(\.sourceText), ["漫一", "本二", "本一"])
        XCTAssertEqual(NotebookSentenceFilter.apply(items, bookID: nil, source: .comic, search: "").map(\.sourceText), ["漫一"])
        XCTAssertEqual(NotebookSentenceFilter.apply(items, bookID: nil, source: .book, search: "").map(\.sourceText), ["本二", "本一"])
        XCTAssertEqual(NotebookSentenceFilter.apply(items, bookID: book, source: .all, search: "二").map(\.sourceText), ["本二"])
    }

    func testShelfListsBooksByRecentActivityWithTheSummaryLine() {
        let book = UUID(), comic = UUID(), gone = UUID()
        let words = [
            item("a", .learning, books: [book], due: true, activity: 10),
            item("b", .new, books: [book], activity: 20),
            item("c", .new, books: [comic], activity: 30),
            item("x", .ignored, favorite: false, books: [book], activity: 99),
            item("y", .new, books: [gone], activity: 40),
        ]
        let sentences = [
            NotebookSentenceItem(
                id: UUID(), sourceText: "s", translatedText: "t", bookID: book, bookTitle: "书", sourceKind: .book,
                cropFileName: nil, locatorJSON: nil, pageIndex: nil, regionJSON: nil, isDue: true,
                updatedAt: now.addingTimeInterval(5), haystack: "s"
            ),
        ]
        let shelf = NotebookShelfBuilder.entries(words: words, sentences: sentences, books: [book: "书", comic: "漫画"])
        XCTAssertEqual(shelf.map(\.title), ["漫画", "书"])
        XCTAssertEqual(shelf[1].wordCount, 2)
        XCTAssertEqual(shelf[1].sentenceCount, 1)
        XCTAssertEqual(shelf[1].due, 2)
        XCTAssertEqual(shelf[1].summaryLine, "《书》 2 词 · 1 句 · 待复习 2")
        XCTAssertEqual(shelf[0].count, 1)
    }

    func testSeenLineSaysHowManyBooksAndTimes() {
        XCTAssertEqual(learningSeenLine(bookCount: 2, seenTotal: 5), "在 2 本书里见过 5 次")
        XCTAssertEqual(learningSeenLine(bookCount: 0, seenTotal: 1), "在 1 本书里见过 1 次")
        XCTAssertNil(learningSeenLine(bookCount: 0, seenTotal: 0))
    }

    func testSourceAccessNeedsABookOnTheShelfAndAKnownPlace() {
        let book = UUID()
        XCTAssertTrue(LearningSourceAccess.canOpen(bookID: book, locatorJSON: "{}", shelfIDs: [book]))
        XCTAssertFalse(LearningSourceAccess.canOpen(bookID: book, locatorJSON: nil, shelfIDs: [book]))
        XCTAssertFalse(LearningSourceAccess.canOpen(bookID: book, locatorJSON: "", shelfIDs: [book]))
        XCTAssertFalse(LearningSourceAccess.canOpen(bookID: book, locatorJSON: "{}", shelfIDs: []))
        XCTAssertFalse(LearningSourceAccess.canOpen(bookID: nil, locatorJSON: "{}", shelfIDs: [book]))
    }

    func testTheWordIsTintedWhereItWasWrittenOrBoldWhereItIsFound() {
        let tinted = LearningSentenceMarkup.attributed("躊躇わず走り出した。", surface: "躊躇わ", word: "躊躇う")
        let tintedRuns = tinted.runs.filter { $0.backgroundColor != nil }
        XCTAssertEqual(tintedRuns.count, 1)
        XCTAssertEqual(String(tinted[tintedRuns[0].range].characters), "躊躇わ")
        let bold = LearningSentenceMarkup.attributed("毎朝、ご飯を食べる。", surface: nil, word: "食べる")
        XCTAssertTrue(bold.runs.filter { $0.backgroundColor != nil }.isEmpty)
        XCTAssertEqual(bold.runs.filter { $0.font != nil }.count, 1)
        let plain = LearningSentenceMarkup.attributed("猫がいる。", surface: nil, word: "犬")
        XCTAssertEqual(plain.runs.count, 1)
    }

    // MARK: 构造器

    /// A ModelContext does not keep its container alive; the test holds them until it ends.
    private var heldContainers: [ModelContainer] = []

    private func makeContext() throws -> ModelContext {
        let schema = Schema(versionedSchema: JerreaderSchemaV3.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        heldContainers.append(container)
        return container.mainContext
    }

    private func makeBook(_ title: String, comic: Bool = false, opened: TimeInterval?, in context: ModelContext) -> BookRecord {
        let book = BookRecord(
            title: title, author: "A", language: "ja",
            sourceFormat: comic ? BookFormat.comic.rawValue : BookFormat.epub.rawValue,
            localFileName: "\(title).epub", fileFingerprint: "fp-\(title)",
            lastOpenedAt: opened.map { now.addingTimeInterval($0) }
        )
        context.insert(book)
        return book
    }

    private func makeWord(
        _ surface: String, review: WordReviewState?, book: BookRecord? = nil, favorite: Bool = true, in context: ModelContext
    ) throws -> WordLookupRecord {
        let word = WordLookupRecord(
            explanation: WordExplanation(
                surfaceForm: surface, lemma: nil, reading: nil, language: .japanese, partOfSpeech: nil,
                definitions: ["意味"], usageNote: nil, sentenceContext: nil
            ),
            sourceBookID: book?.id, sourceBookTitle: book?.title, createdAt: now.addingTimeInterval(-10 * day),
            lastLookedUpAt: now.addingTimeInterval(-10 * day), isFavorite: favorite
        )
        if let review { word.reviewData = try JSONEncoder().encode(review) }
        context.insert(word)
        return word
    }

    @discardableResult
    private func meet(
        _ word: WordLookupRecord, in book: BookRecord, sentence: String, page: Int? = nil, at: TimeInterval,
        sound: Bool = false, crop: Bool = false, context: ModelContext
    ) throws -> WordEncounterRecord {
        let record = try WordEncounterStore.record(
            WordEncounterInput(
                lookupKey: word.lookupKey, bookID: book.id, bookTitle: book.title,
                sourceKind: book.format == .comic ? .comic : .book, isSoundEffect: sound,
                sentence: sentence, surface: word.surfaceForm, locatorJSON: "{\"href\":\"x\"}", pageIndex: page
            ),
            at: now.addingTimeInterval(at), media: media, in: context
        )
        if crop {
            WordEncounterStore.attachCrop(Data([0xFF, 0xD8, 0xFF, 0xD9]), toEncounterKey: record.encounterKey, media: media, in: context)
        }
        return record
    }

    func testOverviewCountsDueAndNewAndListsTheBooksBeingRead() throws {
        let context = try makeContext()
        let book = makeBook("本", opened: -60, in: context)
        let comic = makeBook("漫", comic: true, opened: -3_600, in: context)
        _ = makeBook("没打开过", opened: nil, in: context)
        let learning = try makeWord(
            "食べる",
            review: WordReviewState(step: 1, dueAt: now.addingTimeInterval(-day),
                answers: [ReviewAnswer(at: now.addingTimeInterval(-2 * day), known: true)]),
            book: book, in: context
        )
        try meet(learning, in: book, sentence: "毎朝、ご飯を食べる。", at: -2 * day, context: context)
        let fresh = try makeWord("躊躇う", review: nil, book: book, in: context)
        try meet(fresh, in: book, sentence: "躊躇わず走った。", at: -3_600, context: context)
        let sound = try makeWord("ドキドキ", review: nil, book: comic, in: context)
        try meet(sound, in: comic, sentence: "ドキドキ", page: 2, at: -7_200, sound: true, context: context)
        let favorite = TranslationFavoriteRecord(
            favoriteKey: "k", sourceText: "文。", translatedText: "句。", sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese, providerIdentifier: "t", bookID: book.id, bookTitle: book.title,
            locatorJSON: nil, createdAt: now.addingTimeInterval(-60), updatedAt: now.addingTimeInterval(-60)
        )
        context.insert(favorite)
        try context.save()

        let overview = LearningOverviewBuilder.build(in: context, now: now, calendar: calendar)
        XCTAssertFalse(overview.isEmpty)
        XCTAssertEqual(overview.summary.due, 1)
        XCTAssertEqual(overview.summary.new, 3, "two new words and one new sentence")
        XCTAssertEqual(overview.summary.sessionCount, 4)
        XCTAssertEqual(overview.summary.buttonTitle, "开始复习 · 4")
        XCTAssertEqual(overview.summary.reviewed, 0)
        XCTAssertEqual(overview.books.map(\.book.title), ["本", "漫"], "only opened books, the latest first")
        XCTAssertEqual(overview.books[0].due, 1)
        XCTAssertEqual(overview.books[0].total, 3, "two words and the sentence of 本")
        XCTAssertTrue(overview.books[0].canPractice)
        XCTAssertEqual(overview.books[1].total, 1)
        XCTAssertEqual(overview.notebookWordCount, 3)
        XCTAssertEqual(overview.notebookSentenceCount, 1)
        // Looked up long ago (10 days) and never reviewed: still new after the last (non-existent) review.
        XCTAssertGreaterThanOrEqual(overview.newlyCollectedCount, 1)
    }

    func testEmptyStoreShowsTheGuide() throws {
        let overview = LearningOverviewBuilder.build(in: try makeContext(), now: now, calendar: calendar)
        XCTAssertTrue(overview.isEmpty)
        XCTAssertEqual(overview.summary.sessionCount, 0)
        XCTAssertFalse(overview.summary.hasWork)
    }

    func testRepeatedLookupsOfAWordNotCollectedAreOffered() throws {
        let context = try makeContext()
        let book = makeBook("本", opened: -60, in: context)
        let word = try makeWord("曖昧", review: nil, book: book, favorite: false, in: context)
        try meet(word, in: book, sentence: "曖昧な返事。", at: -2 * day, context: context)
        try meet(word, in: book, sentence: "曖昧な態度。", at: -3_600, context: context)
        try context.save()
        let overview = LearningOverviewBuilder.build(in: context, now: now, calendar: calendar)
        XCTAssertEqual(overview.repeatedCount, 1)
        XCTAssertEqual(overview.repeatedTags.map(\.text), ["曖昧"])
        try WordLookupStore.setFavorite(true, forKey: word.lookupKey, in: context)
        XCTAssertEqual(LearningOverviewBuilder.build(in: context, now: now, calendar: calendar).repeatedCount, 0)
    }

    func testNotebookDataCarriesStatusSourcesAndTheLatestCrop() throws {
        let context = try makeContext()
        let book = makeBook("本", opened: -60, in: context)
        let comic = makeBook("漫", comic: true, opened: -3_600, in: context)
        var known = WordReviewState(); known.mark = WordReviewState.markKnown
        let word = try makeWord("躊躇う", review: known, book: book, in: context)
        try meet(word, in: book, sentence: "躊躇わず走った。", at: -2 * day, context: context)
        try meet(word, in: comic, sentence: "ためらう…", page: 4, at: -3_600, sound: true, crop: true, context: context)
        let history = try makeWord("図書館", review: nil, favorite: false, in: context)
        history.lastLookedUpAt = now
        try context.save()

        let data = NotebookDataBuilder.build(in: context, now: now)
        let item = try XCTUnwrap(data.words.first { $0.lookupKey == word.lookupKey })
        XCTAssertEqual(item.status, .known)
        XCTAssertEqual(item.bookCount, 2)
        XCTAssertEqual(item.seenTotal, 2)
        XCTAssertTrue(item.hasSoundEffect)
        XCTAssertNotNil(item.cropFileName, "the thumbnail follows the crop, not the kind of source")
        XCTAssertEqual(item.bookIDs, [book.id, comic.id])
        let lookedUp = try XCTUnwrap(data.words.first { $0.surface == "図書館" })
        XCTAssertFalse(lookedUp.isFavorite)
        XCTAssertEqual(data.shelf.map(\.title), ["漫", "本"], "the comic was met more recently")
        let filtered = NotebookWordFilter.apply(data.words, NotebookWordQuery(bookID: comic.id, status: .known))
        XCTAssertEqual(filtered.map(\.surface), ["躊躇う"])
    }

    func testReviewCardRotatesThroughSourcesAndOpensTheRightPlace() throws {
        let context = try makeContext()
        let book = makeBook("本", opened: -60, in: context)
        let word = try makeWord("食べる", review: nil, book: book, in: context)
        let first = try meet(word, in: book, sentence: "一つ目。", at: -3 * day, context: context)
        let second = try meet(word, in: book, sentence: "二つ目。", at: -day, context: context)
        try context.save()
        let entry = LearningStore.SessionEntry(kind: .word, id: word.id)

        let card = try XCTUnwrap(ReviewCardContext.load(entry, scopeBookID: nil, in: context))
        XCTAssertEqual(card.encounter?.id, first.id, "no answers yet: the earliest")
        XCTAssertEqual(card.status, .new)
        let request = try XCTUnwrap(card.openRequest(shelfIDs: [book.id]))
        XCTAssertEqual(request.bookID, book.id)
        XCTAssertEqual(request.locatorJSON, "{\"href\":\"x\"}")
        XCTAssertNil(card.openRequest(shelfIDs: []), "the book is gone from the shelf")

        var state = WordReviewState()
        state.grade(.known, at: now, bookID: book.id)
        word.reviewData = try JSONEncoder().encode(state)
        let next = try XCTUnwrap(ReviewCardContext.load(entry, scopeBookID: nil, in: context))
        XCTAssertEqual(next.encounter?.id, second.id, "one answer: the next source")

        try LearningStore.setMark(WordReviewState.markIgnored, for: word, in: context)
        XCTAssertNil(ReviewCardContext.load(entry, scopeBookID: nil, in: context), "an ignored word leaves the group")
    }

    func testAWordWithoutSourcesShowsOnlyTheWord() throws {
        let context = try makeContext()
        let word = try makeWord("古い", review: nil, in: context)
        let card = try XCTUnwrap(ReviewCardContext.load(.init(kind: .word, id: word.id), scopeBookID: nil, in: context))
        XCTAssertNil(card.encounter)
        XCTAssertNil(card.openRequest(shelfIDs: []))
    }

    func testSentenceCardOpensAComicPageWithItsRegion() throws {
        let context = try makeContext()
        let comic = makeBook("漫", comic: true, opened: -60, in: context)
        let line = TranslationFavoriteRecord(
            favoriteKey: "line", sourceText: "胸が高鳴る…！", translatedText: "心怦怦直跳……！", sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese, providerIdentifier: "t", bookID: comic.id, bookTitle: comic.title,
            locatorJSON: "{\"href\":\"p3\"}"
        )
        line.sourceKindRawValue = LearningSourceKind.comic.rawValue
        line.pageIndex = 2
        line.regionJSON = LearningRegion(x: 0.1, y: 0.2, w: 0.3, h: 0.4).jsonString
        context.insert(line)
        try context.save()
        let card = try XCTUnwrap(ReviewCardContext.load(.init(kind: .sentence, id: line.id), scopeBookID: nil, in: context))
        let request = try XCTUnwrap(card.openRequest(shelfIDs: [comic.id]))
        XCTAssertEqual(request.pageIndex, 2)
        XCTAssertEqual(request.region, LearningRegion(x: 0.1, y: 0.2, w: 0.3, h: 0.4))
    }

    func testReviewModesLimitTheGroupToTheirKind() {
        XCTAssertEqual(ReviewSessionView.Mode.mixed.limits, ReviewSessionRules.Limits())
        XCTAssertEqual(ReviewSessionView.Mode.words.limits.sentences, 0)
        XCTAssertEqual(ReviewSessionView.Mode.sentences.limits.words, 0)
        XCTAssertEqual(ReviewSessionView.Mode.sentences.limits.sentences, 10)
        var tally = ReviewTally()
        tally.add(.known); tally.add(.known); tally.add(.fuzzy); tally.add(.unknown)
        XCTAssertEqual(tally, ReviewTally(unknown: 1, fuzzy: 1, known: 2))
    }
}
