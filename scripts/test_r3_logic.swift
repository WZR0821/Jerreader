import Foundation

// Host suite for the R3 pure logic (2.10.0): FSRS, the structured-call flow,
// the word-alignment prompts and parser, over shared/parity/fsrs.json,
// structured_call.json and window_word_alignment.json. The test classes are
// the ones of prework/r3-swift, run through a small XCTest stand-in
// (scripts/r3_logic/R3XCTestShim.swift). Run from the repository root
// (safe_ios_validation.py host-test does).

@main
struct R3LogicHostTests {
    static func run(_ name: String, _ body: () async throws -> Void) async {
        let before = R3Shim.failures
        do { try await body() } catch {
            R3Shim.failures += 1
            print("FAIL \(name): threw \(error)")
        }
        print("\(name): \(R3Shim.failures == before ? "ok" : "FAILED")")
    }

    static func main() async {
        let fsrs = FSRSParityTests()
        try? fsrs.setUpWithError()
        await run("fsrs formulas") { try fsrs.testFormulas() }
        await run("fsrs official vectors") { try fsrs.testOfficialVectors() }
        await run("fsrs app-mode sequences") { try fsrs.testAppModeSequences() }
        await run("fsrs legacy conversion") { try fsrs.testLegacyConversion() }

        let structured = StructuredCallParityTests()
        try? structured.setUpWithError()
        await run("structured request bodies") { try structured.testRequestBodies() }
        await run("structured text extraction") { try structured.testTextExtraction() }
        await run("structured json extraction") { try structured.testJSONExtraction() }
        await run("structured strict parser") { structured.testStrictParser() }
        await run("structured flow cases") { try await structured.testFlowCases() }

        let alignment = WindowWordAlignmentParityTests()
        try? alignment.setUpWithError()
        await run("alignment prompt assembly") { try alignment.testPromptAssembly() }
        await run("alignment reply parsing") { try alignment.testReplyParsing() }
        await run("alignment no-request decisions") { try alignment.testNoRequestDecisions() }
        await run("alignment dictionary fallback") { try alignment.testDictionaryFallback() }
        await run("alignment tap sequences") { try alignment.testTapSequences() }
        await run("alignment hint once and in flight") { alignment.testHintOnceAndInFlight() }
        await run("alignment gloss rules") { alignment.testGlossRules() }

        print("r3-logic: \(R3Shim.checks - R3Shim.failures) of \(R3Shim.checks) checks passed")
        exit(R3Shim.failures == 0 ? 0 : 1)
    }
}
