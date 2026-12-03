import XCTest
@testable import Jerreader

/// The bundled dictionaries inside the app (2.2.3) and where they sit in the
/// lookup order. The data cases themselves run on the Mac in
/// scripts/test_bundled_dictionary.swift (host-test `bundled-dictionary`).
final class BundledDictionaryTests: XCTestCase {
    private struct UnreachableLookup: LexicalLookupService {
        func lookup(word: String, sentenceContext: String?, language: LanguageCode) async throws -> WordExplanation {
            throw ServiceError.temporarilyUnavailable
        }
    }

    func testBothFilesShipInTheApp() {
        XCTAssertNotNil(Bundle.main.url(forResource: BundledDictionaryInfo.englishResource, withExtension: "sqlite"))
        XCTAssertNotNil(Bundle.main.url(forResource: BundledDictionaryInfo.japaneseResource, withExtension: "sqlite"))
    }

    func testBundledEntriesAnswerBeforeTheOtherLayers() async throws {
        let service = OfflineFirstLexicalLookupService(fallback: UnreachableLookup())

        let ran = try await service.lookup(word: "ran", sentenceContext: nil, language: .english)
        XCTAssertEqual(ran.lemma, "run")
        XCTAssertEqual(ran.inflectionNote, "ran 是 run 的过去式")
        XCTAssertEqual(ran.usageNote, "内置词典：ECDICT · MIT")

        let kabushiki = try await service.lookup(word: "株式", sentenceContext: "株式を買う。", language: .japanese)
        XCTAssertEqual(kabushiki.lemma, "株式")
        XCTAssertEqual(kabushiki.reading, "かぶしき")
        XCTAssertEqual(kabushiki.definitions, ["股份（share (in a company); stock）"])
        XCTAssertEqual(kabushiki.usageNote, "内置词典：JMdict · CC BY-SA 4.0")
        XCTAssertEqual(kabushiki.sentenceContext, "株式を買う。")

        let tabemashita = try await service.lookup(word: "食べました", sentenceContext: nil, language: .japanese)
        XCTAssertEqual(tabemashita.lemma, "食べる")
        XCTAssertEqual(tabemashita.inflectionNote, "食べました → 食べる（敬体、过去式）")
    }

    func testMissingFilesLeaveTheLayerOut() async {
        let empty = BundledDictionaryStore(english: nil, japanese: nil)
        let english = await OfflineFirstLexicalLookupService.bundledExplanation(
            word: "run", sentenceContext: nil, language: .english, store: empty)
        let japanese = await OfflineFirstLexicalLookupService.bundledExplanation(
            word: "株式", sentenceContext: nil, language: .japanese, store: empty)
        XCTAssertNil(english)
        XCTAssertNil(japanese)
    }
}
