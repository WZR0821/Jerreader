import XCTest
@testable import Jerreader

// 2.10.0 R3 (SPEC 4, 原文点词对照): what one card's controller does with taps:
// the 250 ms wait that sends only the last word, function words that send
// nothing and say so once, the day's cap and the unready word tables that
// answer from the dictionary or only highlight, the per-card cache. The model
// is `MockAlignmentAI`; the word under the finger is a stand-in for the table.

@MainActor
final class TapWordAlignmentControllerTests: XCTestCase {
    private let source = "彼は静かに本を閉じ、窓の外を見た。"
    private let translation = "他静静地合上书，望向窗外。"

    private func controller(
        ai: MockAlignmentAI?,
        cap: Int = 0,
        tokens: Int = 0,
        translationIsAI: Bool = true,
        unit: @escaping @Sendable (String, TapWordLanguage, Int) -> TapWordUnit? = { _, _, offset in
            TapWordUnit(start: offset, end: offset + 2, isFunction: false)
        },
        gloss: @escaping (String, TapWordLanguage) async -> String? = { _, _ in nil }
    ) -> TapWordAlignmentController {
        TapWordAlignmentController(
            card: .init(source: source, translation: translation, sourceLanguage: .ja, translationIsAI: translationIsAI),
            ai: ai,
            tokensToday: { tokens },
            dailyCap: { cap },
            unitProvider: unit,
            glossProvider: gloss
        )
    }

    private func settle(_ milliseconds: Int = 700) async {
        try? await Task.sleep(nanoseconds: UInt64(milliseconds) * 1_000_000)
    }

    func testTwoTapsInsideTheWaitSendOnlyTheLastWord() async {
        let ai = MockAlignmentAI { _ in "合上书" }
        let controller = controller(ai: ai)
        controller.tapSource(utf16Offset: 4)
        try? await Task.sleep(nanoseconds: 80_000_000)
        controller.tapSource(utf16Offset: 6)
        await settle()
        XCTAssertEqual(ai.requests.count, 1)
        XCTAssertTrue(ai.requests[0].user.contains("【"), ai.requests[0].user)
        XCTAssertEqual(controller.sourceRange, JerreaderUTF16Range(6, 8))
        XCTAssertEqual(controller.translationRanges, [JerreaderUTF16Range(4, 7)])
        XCTAssertEqual(ai.requests[0].maxOutputTokens, 32)
        XCTAssertEqual(ai.requests[0].temperature, 0)
    }

    func testTheSameWordAgainClearsAndACachedWordSendsNothing() async {
        let ai = MockAlignmentAI { _ in "合上书" }
        let controller = controller(ai: ai)
        controller.tapSource(utf16Offset: 4)
        await settle()
        XCTAssertEqual(ai.requests.count, 1)
        controller.tapSource(utf16Offset: 4)
        await settle(100)
        XCTAssertNil(controller.sourceRange)
        XCTAssertTrue(controller.translationRanges.isEmpty)
        controller.tapSource(utf16Offset: 4)
        await settle(500)
        XCTAssertEqual(ai.requests.count, 1, "the answer is kept with the card")
        XCTAssertEqual(controller.translationRanges, [JerreaderUTF16Range(4, 7)])
    }

    func testAFunctionWordSendsNothingAndSaysSoOnce() async {
        let ai = MockAlignmentAI { _ in "合上书" }
        let controller = controller(ai: ai, unit: { _, _, offset in
            TapWordUnit(start: offset, end: offset + 1, isFunction: true)
        })
        controller.tapSource(utf16Offset: 1)
        await settle(500)
        XCTAssertEqual(ai.requests.count, 0)
        XCTAssertEqual(controller.sourceRange, JerreaderUTF16Range(1, 2))
        XCTAssertEqual(controller.noCorrespondenceHint, JerreaderWordAlignment.noCorrespondenceHint)
        controller.tapSource(utf16Offset: 1)
        await settle(100)
        XCTAssertNil(controller.sourceRange)
        XCTAssertNil(controller.noCorrespondenceHint, "clearing a function word also removes its hint")
        XCTAssertTrue(controller.translationRanges.isEmpty)
        controller.tapSource(utf16Offset: 9)
        await settle(500)
        XCTAssertEqual(ai.requests.count, 0)
        XCTAssertNil(controller.noCorrespondenceHint, "said once per card")
    }

    func testTheDaysCapAnswersFromTheDictionary() async {
        let ai = MockAlignmentAI { _ in "合上书" }
        let controller = controller(ai: ai, cap: 1000, tokens: 1000, gloss: { surface, _ in "合上；关上" })
        controller.tapSource(utf16Offset: 4)
        await settle(800)
        XCTAssertEqual(ai.requests.count, 0, "held at the cap")
        XCTAssertEqual(controller.translationRanges.count, 1, "the dictionary found 合上")
    }

    func testATranslationThatIsNotAIUsesTheDictionaryAlone() async {
        let ai = MockAlignmentAI { _ in "合上书" }
        let controller = controller(ai: ai, translationIsAI: false, gloss: { _, _ in "合上" })
        controller.tapSource(utf16Offset: 4)
        await settle(800)
        XCTAssertEqual(ai.requests.count, 0)
        XCTAssertEqual(controller.translationRanges.count, 1)
        controller.compare(selection: NSRange(location: 1, length: 1))
        await settle(500)
        XCTAssertTrue(ai.requests.isEmpty)
    }

    func testTablesNotReadyOnlyHighlight() async {
        let ai = MockAlignmentAI { _ in "合上书" }
        let controller = controller(ai: ai, unit: { _, _, offset in
            TapWordUnit(start: offset, end: offset + 1, isFunction: false, isFallback: true)
        })
        controller.tapSource(utf16Offset: 4)
        await settle(600)
        XCTAssertEqual(ai.requests.count, 0)
        XCTAssertEqual(controller.sourceRange, JerreaderUTF16Range(4, 5))
        XCTAssertTrue(controller.translationRanges.isEmpty)
        XCTAssertFalse(controller.isWaiting)
    }

    func testAFailedRequestIsNotRetriedAndFallsBackToTheDictionary() async {
        let ai = MockAlignmentAI { _ in nil }
        let controller = controller(ai: ai, gloss: { _, _ in "合上" })
        controller.tapSource(utf16Offset: 4)
        await settle(900)
        XCTAssertEqual(ai.requests.count, 1)
        XCTAssertEqual(controller.translationRanges.count, 1)
        XCTAssertFalse(controller.isWaiting)
    }

    func testASelectionIsAContentRequestEvenOnAParticle() async {
        let ai = MockAlignmentAI { _ in "窗外" }
        let controller = controller(ai: ai)
        controller.compare(selection: NSRange(location: 1, length: 1))
        await settle(700)
        XCTAssertEqual(ai.requests.count, 1)
        XCTAssertTrue(ai.requests[0].user.contains("彼【は】静かに"), ai.requests[0].user)
    }

    func testTappingEmptySpaceClearsAndRevisionIgnoresTaps() async {
        let ai = MockAlignmentAI { _ in "合上书" }
        let controller = controller(ai: ai)
        controller.tapSource(utf16Offset: 4)
        await settle(100)
        controller.tapSource(utf16Offset: nil)
        XCTAssertNil(controller.sourceRange)
        controller.isRevisionState = true
        controller.tapSource(utf16Offset: 4)
        await settle(500)
        XCTAssertNil(controller.sourceRange)
        XCTAssertEqual(ai.requests.count, 0)
    }
}
