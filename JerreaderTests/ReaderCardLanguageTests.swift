import SwiftData
import XCTest
@testable import Jerreader

/// 2.9.0: the title button of the reader's top bar, 原文 on the card's header,
/// and 源语言 / 目标语言 in the card's 原文 section (docs/SPEC_2.9.0.md
/// sections 1 to 3).
@MainActor
final class ReaderCardLanguageTests: XCTestCase {
    // MARK: Section 1 · the title button

    func testTitleButtonKeepsTheOldButtonsNameAndSaysBookAndChapter() {
        XCTAssertEqual(ReaderTitleButtonAccessibility.label(isComic: false), "目录与阅读导航")
        XCTAssertEqual(ReaderTitleButtonAccessibility.label(isComic: true), "书签列表")
        XCTAssertEqual(
            ReaderTitleButtonAccessibility.value(bookTitle: "雪国", chapterTitle: "第一章"),
            "雪国，第一章"
        )
        // No chapter yet, or the chapter is the book's name: the book alone.
        XCTAssertEqual(ReaderTitleButtonAccessibility.value(bookTitle: "雪国", chapterTitle: " "), "雪国")
        XCTAssertEqual(ReaderTitleButtonAccessibility.value(bookTitle: "雪国", chapterTitle: "雪国"), "雪国")
        XCTAssertEqual(ReaderTitleButtonAccessibility.value(bookTitle: "", chapterTitle: "序"), "序")
    }

    // MARK: Section 2 · 原文 in the header

    func testSourceToggleCapsuleStartsTenFromTheCardEdgeAndItsTargetAtTheEdge() {
        XCTAssertEqual(ReaderCardHeaderMetrics.sourceToggleVisualInset, 10)
        // The 8 of the 10 that is target without being capsule: the 10 less the header's 2.
        XCTAssertEqual(ReaderCardHeaderMetrics.sourceToggleLeadingSpace, 8)
        // The same 10 as the 关闭 circle: 2 + (44 - 28) / 2.
        let closeCircleInset = ReaderCardHeaderMetrics.horizontalPadding + (ReaderCardHeaderMetrics.buttonHitSize - 28) / 2
        XCTAssertEqual(ReaderCardHeaderMetrics.sourceToggleVisualInset, closeCircleInset)
    }

    func testTheGrabberClearsTheMovedCapsuleAtEveryWidthThatHoldsIt() {
        let least = ReaderCardHeaderMetrics.sourceToggleLeastCardWidth
        XCTAssertEqual(least, 256, "the least width is unchanged by the 8 the capsule moved")
        typealias Space = ReaderCardHeaderMetrics.Space
        XCTAssertEqual(Space(width: 220), .compact)
        XCTAssertEqual(Space(width: 255.9), .compact)
        XCTAssertEqual(Space(width: 256), .source)
        XCTAssertEqual(Space(width: 287.9), .source)
        XCTAssertEqual(Space(width: 288), .sourceAndFavorite)
        for width in Int(least) ... 1200 {
            let cardWidth = CGFloat(width)
            XCTAssertTrue(ReaderCardHeaderMetrics.headerHoldsSourceToggle(cardWidth: cardWidth))
            XCTAssertTrue(
                ReaderCardHeaderMetrics.grabberClearsSourceToggle(cardWidth: cardWidth, gap: 4),
                "cardWidth=\(width)"
            )
        }
        // At 256: the capsule ends at 70, the grabber is 110 to 146, the
        // buttons begin at 166, so 40 and 20 are clear.
        XCTAssertTrue(ReaderCardHeaderMetrics.grabberClearsSourceToggle(cardWidth: least, gap: 20))
        XCTAssertFalse(ReaderCardHeaderMetrics.grabberClearsSourceToggle(cardWidth: least, gap: 21))
        XCTAssertFalse(ReaderCardHeaderMetrics.headerHoldsSourceToggle(cardWidth: least - 1))
        // A capsule as wide as the card would not clear it.
        XCTAssertFalse(ReaderCardHeaderMetrics.grabberClearsSourceToggle(cardWidth: least, gap: 4, toggleWidth: least))
    }

    // MARK: Section 3 · the 语言 row

    func testTheRowOffersTheAppsOwnLanguagesInTheOrderOfTranslationSettings() {
        XCTAssertEqual(ReaderCardLanguage.sourceChoices, [.automatic, .japanese, .english, .simplifiedChinese])
        XCTAssertEqual(ReaderCardLanguage.targetLanguages, [.simplifiedChinese, .english, .japanese])
        XCTAssertEqual(ReaderCardLanguage.sourceChoices, TranslationSourceLanguageChoice.allCases)
        XCTAssertEqual(Set(ReaderCardLanguage.targetLanguages), Set(LanguageCode.allCases))
        XCTAssertEqual(
            ReaderCardLanguage.sourceChoices.map(ReaderCardLanguage.menuTitle(for:)),
            ["自动", "日语", "英语", "简体中文"]
        )
        XCTAssertEqual(ReaderCardLanguage.targetLanguages.map(ReaderCardLanguage.targetLabel), ["简体中文", "英语", "日语"])
    }

    func testAutomaticShowsWhatItCameOutAs() {
        XCTAssertEqual(ReaderCardLanguage.sourceLabel(choice: .automatic, detected: .japanese), "自动（日语）")
        XCTAssertEqual(ReaderCardLanguage.sourceLabel(choice: .automatic, detected: .simplifiedChinese), "自动（简体中文）")
        XCTAssertEqual(ReaderCardLanguage.sourceLabel(choice: .automatic, detected: nil), "自动")
        // A language chosen is shown as itself, whatever the text looks like.
        XCTAssertEqual(ReaderCardLanguage.sourceLabel(choice: .english, detected: .japanese), "英语")
        // What the request goes from comes first, the block's own reading after it.
        XCTAssertEqual(ReaderCardLanguage.detectedLanguage(recognized: .english, requested: .japanese), .japanese)
        XCTAssertEqual(ReaderCardLanguage.detectedLanguage(recognized: .english, requested: nil), .english)
        XCTAssertNil(ReaderCardLanguage.detectedLanguage(recognized: nil, requested: nil))
    }

    func testBookWideSourceIsOfferedOnAComicOnceItsLanguageIsNotTheBooks() {
        // 自动 is not a language to keep.
        XCTAssertFalse(ReaderCardLanguage.offersBookWideSource(choice: .automatic, bookLanguageTag: nil, isComic: true))
        // A book's card never has it.
        XCTAssertFalse(ReaderCardLanguage.offersBookWideSource(choice: .english, bookLanguageTag: nil, isComic: false))
        // A comic with no language tag, or another one.
        XCTAssertTrue(ReaderCardLanguage.offersBookWideSource(choice: .english, bookLanguageTag: nil, isComic: true))
        XCTAssertTrue(ReaderCardLanguage.offersBookWideSource(choice: .english, bookLanguageTag: "", isComic: true))
        XCTAssertTrue(ReaderCardLanguage.offersBookWideSource(choice: .english, bookLanguageTag: "ja", isComic: true))
        // The book already has it, however its tag is written.
        XCTAssertFalse(ReaderCardLanguage.offersBookWideSource(choice: .japanese, bookLanguageTag: "ja-JP", isComic: true))
        XCTAssertFalse(ReaderCardLanguage.offersBookWideSource(choice: .simplifiedChinese, bookLanguageTag: "zh-Hans", isComic: true))
    }

    func testChoicesMapToTheComicReadersLanguagesAndTheBooksTags() {
        XCTAssertNil(ReaderCardLanguage.mangaLanguage(for: .automatic))
        XCTAssertEqual(ReaderCardLanguage.mangaLanguage(for: .japanese), .japanese)
        XCTAssertEqual(ReaderCardLanguage.mangaLanguage(for: .english), .english)
        XCTAssertEqual(ReaderCardLanguage.mangaLanguage(for: .simplifiedChinese), .chinese)
        XCTAssertNil(ReaderCardLanguage.bookLanguageTag(for: .automatic))
        for choice in ReaderCardLanguage.sourceChoices {
            // A tag written for the book is read back as the same language.
            guard let tag = ReaderCardLanguage.bookLanguageTag(for: choice) else { continue }
            XCTAssertEqual(MangaTextLanguage(bookLanguage: tag), ReaderCardLanguage.mangaLanguage(for: choice))
        }
    }

    // MARK: 本书都用这个源语言 keeps the pages turning the same way

    func testAComicWhoseDirectionOnlyItsLanguageDecidesKeepsItWhenTheLanguageChanges() throws {
        // No direction of its own, no language: it opens right to left, and in
        // English it would open left to right (ComicReadingDirection.fallback).
        let opening = ComicReadingDirection.opening(explicit: nil, language: nil)
        XCTAssertEqual(opening, .rightToLeft)
        XCTAssertEqual(ComicReadingDirection.opening(explicit: nil, language: "en"), .leftToRight)

        let keep = ComicReadingDirection.overrideToKeep(explicit: nil, storedOverride: nil, current: opening)
        XCTAssertEqual(keep, .rightToLeft, "the direction in force is stored before the language changes")

        // Stored the way the reader does, it is what the next opening reads.
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("ReaderCardLanguageTests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let bookID = UUID()
        let store = ComicBookStateStore(rootDirectoryURL: root)
        XCTAssertTrue(ComicStateEditor(bookID: bookID, store: store).setDirectionOverride(keep).isSaved)
        let reopened = ComicBookStateStore(rootDirectoryURL: root).state(for: bookID).directionOverride
            ?? ComicReadingDirection.opening(explicit: nil, language: "en")
        XCTAssertEqual(reopened, .rightToLeft, "after 本书都用 英语 the pages still turn right to left")
    }

    func testNothingIsStoredWhenTheDirectionIsAlreadyFixedOrTheReadersChoice() {
        // The file, a detected strip or a declared right-to-left says it.
        XCTAssertNil(ComicReadingDirection.overrideToKeep(
            explicit: .webtoon, storedOverride: nil, current: .webtoon
        ))
        XCTAssertNil(ComicReadingDirection.overrideToKeep(
            explicit: .rightToLeft, storedOverride: nil, current: .rightToLeft
        ))
        // The reader chose one already; it is not replaced.
        XCTAssertNil(ComicReadingDirection.overrideToKeep(
            explicit: nil, storedOverride: .leftToRight, current: .leftToRight
        ))
        // An explicit direction wins over the language whatever the language.
        XCTAssertEqual(ComicReadingDirection.opening(explicit: .rightToLeft, language: "en"), .rightToLeft)
        XCTAssertEqual(ComicReadingDirection.opening(explicit: .leftToRight, language: "ja"), .leftToRight)
    }

    func testAComicBlockReadAsChineseIsAlreadyChineseWithAChineseTarget() {
        // 已是中文 (2.9.0): a comic's block; a book's card keeps the old words.
        XCTAssertEqual(ReaderTranslationDisplayError.sourceIsTarget(.simplifiedChinese, onComicBlock: true), .alreadyChinese)
        XCTAssertEqual(ReaderTranslationDisplayError.sourceIsTarget(.simplifiedChinese, onComicBlock: false), .sameLanguage)
        XCTAssertEqual(ReaderTranslationDisplayError.sourceIsTarget(.japanese, onComicBlock: true), .sameLanguage)
        XCTAssertEqual(ReaderTranslationDisplayError.alreadyChinese.message, "已是中文")
        XCTAssertFalse(ReaderTranslationDisplayError.alreadyChinese.canRetry)
        XCTAssertFalse(ReaderTranslationDisplayError.likelyChinese.canRetry)
    }

    // MARK: The card's own languages, in the model

    func testALanguageChosenOnTheCardChangesOnlyThatCard() throws {
        let (model, container, _) = try makeModel()
        defer { withExtendedLifetime(container) {} }
        let settings = model.translationSettings

        model.requestTranslation(for: selection("The evening light faded behind the hills."))
        let first = try XCTUnwrap(model.translationState.request)
        XCTAssertEqual(first.sourceLanguage, .english)
        XCTAssertEqual(first.targetLanguage, .simplifiedChinese)
        XCTAssertEqual(model.cardSourceChoice, .automatic)
        XCTAssertNil(model.cardTargetLanguageOverride)

        // 目标语言: a new request for the same text, into the language chosen.
        model.chooseCardTargetLanguage(.japanese)
        let toJapanese = try XCTUnwrap(model.translationState.request)
        XCTAssertNotEqual(toJapanese.id, first.id, "choosing a language asks again")
        XCTAssertEqual(toJapanese.sourceText, first.sourceText)
        XCTAssertEqual(toJapanese.sourceLanguage, .english)
        XCTAssertEqual(toJapanese.targetLanguage, .japanese)
        guard case .loading = model.translationState else { return XCTFail("the card translates again") }

        // 源语言: from the language chosen, into the target kept.
        model.chooseCardSourceLanguage(.simplifiedChinese)
        let fromChinese = try XCTUnwrap(model.translationState.request)
        XCTAssertEqual(fromChinese.sourceLanguage, .simplifiedChinese)
        XCTAssertEqual(fromChinese.targetLanguage, .japanese)
        XCTAssertEqual(model.cardSourceChoice, .simplifiedChinese)

        // 翻译设置 are what they were.
        XCTAssertEqual(settings.targetLanguage, .simplifiedChinese)
        XCTAssertEqual(settings.sourceLanguageChoice, .automatic)

        // The same language again asks for nothing.
        model.chooseCardSourceLanguage(.simplifiedChinese)
        model.chooseCardTargetLanguage(.japanese)
        XCTAssertEqual(model.translationState.request?.id, fromChinese.id)

        // 自动 goes back to what the text says.
        model.chooseCardSourceLanguage(.automatic)
        XCTAssertEqual(model.translationState.request?.sourceLanguage, .english)
        XCTAssertEqual(model.cardSourceChoice, .automatic)
    }

    func testTheSameSourceAndTargetIsAFailureTheRowCanLeave() throws {
        let (model, container, _) = try makeModel()
        defer { withExtendedLifetime(container) {} }

        model.requestTranslation(for: selection("The evening light faded behind the hills."))
        model.chooseCardTargetLanguage(.japanese)
        model.chooseCardSourceLanguage(.japanese)
        guard case let .failure(_, error) = model.translationState else {
            return XCTFail("a language into itself is not translated")
        }
        XCTAssertEqual(error, .sameLanguage)
        model.chooseCardTargetLanguage(.simplifiedChinese)
        guard case .loading = model.translationState else { return XCTFail("another target translates again") }
        XCTAssertEqual(model.translationState.request?.sourceLanguage, .japanese)
    }

    func testRevisingThePassageKeepsTheCardsLanguagesAndAnotherCardStartsOver() throws {
        let (model, container, _) = try makeModel()
        defer { withExtendedLifetime(container) {} }

        model.requestTranslation(for: selection("The evening light faded behind the hills."))
        model.chooseCardTargetLanguage(.japanese)
        model.chooseCardSourceLanguage(.simplifiedChinese)

        // 原文修订 on a book's card: the same card, so the same languages.
        model.reviseBookSource("夕阳在山后渐渐隐去。")
        let revised = try XCTUnwrap(model.translationState.request)
        XCTAssertEqual(revised.sourceText, "夕阳在山后渐渐隐去。")
        XCTAssertEqual(revised.sourceLanguage, .simplifiedChinese)
        XCTAssertEqual(revised.targetLanguage, .japanese)

        // Another selection is another card: 翻译设置 again.
        model.requestTranslation(for: selection("A different sentence entirely."))
        let other = try XCTUnwrap(model.translationState.request)
        XCTAssertEqual(other.sourceLanguage, .english)
        XCTAssertEqual(other.targetLanguage, .simplifiedChinese)
        XCTAssertNil(model.cardTargetLanguageOverride)
        XCTAssertEqual(model.cardSourceChoice, .automatic)

        // Closing the card drops what was chosen on it.
        model.chooseCardTargetLanguage(.english)
        model.dismissTranslation()
        XCTAssertNil(model.cardTargetLanguageOverride)
        XCTAssertNil(model.cardSourceChoiceOverride)
        XCTAssertEqual(model.effectiveTargetLanguage, .simplifiedChinese)
    }

    func testABooksCardNeverOffersTheBookWideSourceAndHasNoRecognizedLanguage() throws {
        let (model, container, _) = try makeModel()
        defer { withExtendedLifetime(container) {} }
        model.requestTranslation(for: selection("The evening light faded behind the hills."))
        model.chooseCardSourceLanguage(.english)
        XCTAssertFalse(model.cardOffersBookWideSourceLanguage)
        XCTAssertNil(model.cardRecognizedLanguage, "only a comic's block has a reading language of its own")
    }

    // MARK: Helpers

    private func makeModel() throws -> (EPUBReaderViewModel, ModelContainer, BookRecord) {
        let container = try ModelContainer(
            for: BookRecord.self,
            TranslationCacheRecord.self,
            TranslationFavoriteRecord.self,
            ReadingBookmarkRecord.self,
            ReadingAnnotationRecord.self,
            WordLookupRecord.self,
            WordEncounterRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let book = BookRecord(
            title: "Test Book",
            author: "Test Author",
            language: "en",
            localFileName: "unused.epub",
            fileFingerprint: UUID().uuidString
        )
        container.mainContext.insert(book)
        try container.mainContext.save()
        let suiteName = "JerreaderTests.CardLanguage.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defaults.removePersistentDomain(forName: suiteName)
        let settings = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: CardLanguageCredentialStore()
        )
        settings.provider = .apple
        settings.sourceLanguageChoice = .automatic
        settings.targetLanguage = .simplifiedChinese
        let model = EPUBReaderViewModel(
            book: book,
            modelContext: container.mainContext,
            lexicalLookupService: MockLexicalLookupService(),
            translationSettings: settings
        )
        return (model, container, book)
    }

    private func selection(_ text: String) -> ReaderSelectionPayload {
        ReaderSelectionPayload(text: text, locatorJSON: nil, frame: nil)
    }
}

@MainActor
private final class CardLanguageCredentialStore: TranslationCredentialStoring {
    private var secrets: [String: String] = [:]

    func readSecret(account: String) throws -> String? { secrets[account] }

    func saveSecret(_ secret: String?, account: String) throws { secrets[account] = secret }
}
