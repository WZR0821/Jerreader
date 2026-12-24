import SwiftData
import XCTest
@testable import Jerreader

@MainActor
final class StandaloneResultActionsTests: XCTestCase {
    func testAddingATranslationSavesOneFavoriteWord() throws {
        let container = try makeContainer()
        let context = container.mainContext

        try StandaloneResultActions.addToVocabulary(result(), looked: nil, in: context)
        try StandaloneResultActions.addToVocabulary(result(), looked: nil, in: context)

        let records = try context.fetch(FetchDescriptor<WordLookupRecord>())
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(records.first?.surfaceForm, "serendipity")
        XCTAssertEqual(records.first?.definitions, ["意外发现"])
        XCTAssertEqual(records.first?.usageNote, "释义来自本次译文。")
        XCTAssertEqual(records.first?.lookupCount, 1)
        XCTAssertEqual(records.first?.isFavorite, true)
    }

    func testAddingAWordAlreadyRecordedKeepsItsEntryAndCount() throws {
        let container = try makeContainer()
        let context = container.mainContext
        let looked = try WordLookupStore.record(
            WordExplanation(surfaceForm: "serendipity", lemma: nil, reading: nil, language: .english,
                partOfSpeech: "名词", definitions: ["机缘巧合"], usageNote: "词典", sentenceContext: nil),
            in: context
        )

        try StandaloneResultActions.addToVocabulary(result(), looked: nil, in: context)
        XCTAssertTrue(looked.isFavorite)
        XCTAssertEqual(looked.definitions, ["机缘巧合"])
        XCTAssertEqual(looked.lookupCount, 1)

        try StandaloneResultActions.addToVocabulary(result(), looked: looked, in: context)
        XCTAssertEqual(try context.fetch(FetchDescriptor<WordLookupRecord>()).count, 1)
        XCTAssertEqual(looked.lookupCount, 1)
    }

    func testGrammarDraftCarriesTheSentenceAndAShortTitle() {
        let sentence = String(repeating: "あ", count: 50)
        let draft = StandaloneResultActions.grammarNoteDraft(
            for: TranslationResult(sourceText: sentence, translatedText: "啊", sourceLanguage: .japanese,
                targetLanguage: .simplifiedChinese, providerIdentifier: "test", providerVersion: "1",
                isFromCache: false),
            explanation: "句意"
        )
        XCTAssertEqual(draft.title.count, 40)
        XCTAssertEqual(draft.sentence, sentence)
        XCTAssertEqual(draft.explanation, "句意")
        XCTAssertEqual(draft.language, LanguageCode.japanese.rawValue)
        XCTAssertNil(draft.bookID)
        XCTAssertTrue(draft.isValid)
    }

    private func result() -> TranslationResult {
        TranslationResult(sourceText: "serendipity", translatedText: "意外发现", sourceLanguage: .english,
            targetLanguage: .simplifiedChinese, providerIdentifier: "test", providerVersion: "1",
            isFromCache: false)
    }

    private func makeContainer() throws -> ModelContainer {
        try ModelContainer(
            for: WordLookupRecord.self,
            WordEncounterRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
    }
}
