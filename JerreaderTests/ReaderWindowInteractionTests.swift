import SwiftUI
import XCTest
import os
@testable import Jerreader

// 2.10.0 (docs/SPEC_2.10.0.md 2.3, 2.4): the window's two settings and the
// throw-away rule of its header. Placement and the tap decision are covered by
// the host suite `reader-window` against the shared parity files.
final class ReaderWindowInteractionTests: XCTestCase {
    func testAIAnswerMarkupPreservesMathAndUnfinishedStreamingText() {
        let result = readerAnswerDisplay("## 语法\n- **話** 2 * 3\n**未完")
        XCTAssertEqual(String(result.characters), "语法\n• 話 2 * 3\n**未完")
        XCTAssertEqual(result.runs.filter { $0.inlinePresentationIntent == .stronglyEmphasized }.count, 2)
    }

    func testLocalPaperBanksAndMigration() throws {
        for start in [0, 10, 25, 49, 92, 100] {
            for end in -1...101 {
                let distance = CGFloat(end - start) * 216 / 100
                XCTAssertEqual(ReaderPaperPreference.dragPercent(start: start, distance: distance, track: 216),
                               min(100, max(0, end)))
            }
        }
        var paper = ReaderPaperPreference(legacyOpacity: 0.37)
        XCTAssertEqual(paper.percent, 37)
        paper.level = 0
        XCTAssertEqual(paper.percent, 92)
        paper.percent = 0
        paper.level = 3
        XCTAssertEqual(paper.percent, 37)
        let data = try JSONEncoder().encode(paper)
        XCTAssertEqual(try JSONDecoder().decode(ReaderPaperPreference.self, from: data), paper)
        XCTAssertEqual((0...3).map { ReaderPaperPreference(legacyLevel: $0).contribution }, [0.68, 0.68, 0.68, 0.68])
        XCTAssertEqual((0...3).map { ReaderPaperPreference(legacyLevel: $0, legacyOpacity: 0.37).percent }, [37, 37, 37, 37])
    }

    func testOpacityDefaultsFollowTheMaterial() {
        XCTAssertEqual(ReaderWindowSettings.resolvedOpacity(stored: nil, hasBlur: true), 0.25)
        XCTAssertEqual(ReaderWindowSettings.resolvedOpacity(stored: nil, hasBlur: false), 0.92)
        XCTAssertEqual(ReaderWindowSettings.resolvedOpacity(stored: .nan, hasBlur: true), 0.25)
    }

    func testOpacityRangeIs0To1WithOrWithoutBlur() {
        XCTAssertEqual(ReaderWindowSettings.resolvedOpacity(stored: 0, hasBlur: true), 0)
        XCTAssertEqual(ReaderWindowSettings.resolvedOpacity(stored: 1.4, hasBlur: true), 1)
        XCTAssertEqual(ReaderWindowSettings.resolvedOpacity(stored: -0.3, hasBlur: true), 0)
        XCTAssertEqual(ReaderWindowSettings.resolvedOpacity(stored: 0.1, hasBlur: false), 0.1)
        XCTAssertEqual(ReaderWindowSettings.resolvedOpacity(stored: 0.6, hasBlur: false), 0.6)
        XCTAssertEqual(ReaderWindowSettings.resolvedOpacity(stored: 3, hasBlur: false), 1)
    }

    func testOutsideTapDefaultsToCloseOnly() {
        XCTAssertEqual(ReaderWindowSettings.OutsideTap.resolved(nil), .closeOnly)
        XCTAssertEqual(ReaderWindowSettings.OutsideTap.resolved("garbage"), .closeOnly)
        XCTAssertEqual(ReaderWindowSettings.OutsideTap.resolved("lookupNew"), .lookupNew)
    }

    func testKeysAreTheOnesAndroidStores() {
        XCTAssertEqual(ReaderWindowSettings.opacityKey, "reader.window.opacity")
        XCTAssertEqual(ReaderWindowSettings.outsideTapKey, "reader.window.outsideTap")
    }

    func testThrowAwayByVelocityOrByFortyPercentOfTheWindow() {
        func dismiss(_ dx: Double, _ dy: Double, vx: Double = 0, vy: Double = 0) -> Bool {
            ReaderWindowDismissal.shouldDismiss(
                translationX: dx, translationY: dy, velocityX: vx, velocityY: vy,
                windowWidth: 320, windowHeight: 200
            )
        }
        XCTAssertFalse(dismiss(0, 0))
        // Slow and short: it stays where it was put.
        XCTAssertFalse(dismiss(100, 50, vx: 300, vy: 100))
        // Fast enough, along either axis or the diagonal.
        XCTAssertTrue(dismiss(10, 10, vx: 900, vy: 0))
        XCTAssertTrue(dismiss(0, 10, vx: 0, vy: -900))
        XCTAssertTrue(dismiss(0, 0, vx: 640, vy: 640))
        XCTAssertFalse(dismiss(0, 0, vx: 899, vy: 0))
        // Dragged out more than 40% of its width or height, slowly.
        XCTAssertFalse(dismiss(128, 0))
        XCTAssertTrue(dismiss(128.5, 0))
        XCTAssertTrue(dismiss(-129, 0))
        XCTAssertFalse(dismiss(0, 80))
        XCTAssertTrue(dismiss(0, -81))
    }

    // MARK: 词卡窗口 (SPEC 2.3, 轻点词)

    private func explanation(
        surface: String = "食べた",
        lemma: String? = "食べる",
        reading: String? = "たべる",
        language: LanguageCode = .japanese,
        partOfSpeech: String? = "一段动词",
        definitions: [String]
    ) -> WordExplanation {
        WordExplanation(
            surfaceForm: surface, lemma: lemma, reading: reading, language: language,
            partOfSpeech: partOfSpeech, definitions: definitions,
            usageNote: nil, sentenceContext: nil
        )
    }

    func testWordCardTakesTheFirstTwoDifferentMeanings() {
        let meanings = ReaderWordCardContent.coreMeanings(["吃", "  ", "吃", "生活", "维持生计"])
        XCTAssertEqual(meanings, ["吃", "生活"])
        XCTAssertEqual(ReaderWordCardContent.coreMeanings(["只有一个"]), ["只有一个"])
        XCTAssertEqual(ReaderWordCardContent.coreMeanings([]), [])
    }

    func testWordCardJoinsLinesAndCutsLongMeanings() {
        XCTAssertEqual(ReaderWordCardContent.coreMeanings(["吃\n  东西"]), ["吃 东西"])
        let long = String(repeating: "字", count: 100)
        let cut = ReaderWordCardContent.coreMeanings([long])
        XCTAssertEqual(cut.count, 1)
        XCTAssertEqual(cut[0].count, ReaderWordCardContent.meaningMaximumLength)
        XCTAssertTrue(cut[0].hasSuffix("…"))
        let exact = String(repeating: "字", count: ReaderWordCardContent.meaningMaximumLength)
        XCTAssertEqual(ReaderWordCardContent.coreMeanings([exact]), [exact])
    }

    func testWordCardGivesJapaneseWordsInTheirDictionaryForm() {
        let content = ReaderWordCardContent(explanation(definitions: ["吃", "生活"]))
        XCTAssertEqual(content.headword, "食べる")
        XCTAssertEqual(content.reading, "たべる")
        XCTAssertEqual(content.partOfSpeech, "一段动词")
        XCTAssertEqual(content.meanings, ["吃", "生活"])
        XCTAssertEqual(content.meaningsText, "1. 吃\n2. 生活")
    }

    func testWordCardKeepsTheSurfaceOfOtherLanguagesAndDropsARedundantReading() {
        let english = ReaderWordCardContent(explanation(
            surface: "running", lemma: "run", reading: "/rʌn/", language: .english,
            partOfSpeech: "v.", definitions: ["跑"]
        ))
        XCTAssertEqual(english.headword, "running")
        XCTAssertEqual(english.meaningsText, "跑")
        // A kana word is its own reading; empty part of speech is nothing.
        let kana = ReaderWordCardContent(explanation(
            surface: "ドキドキ", lemma: nil, reading: "ドキドキ", partOfSpeech: " ", definitions: ["怦怦"]
        ))
        XCTAssertEqual(kana.headword, "ドキドキ")
        XCTAssertNil(kana.reading)
        XCTAssertNil(kana.partOfSpeech)
    }

    func testAWindowCountsItsLookupOnce() {
        var ledger = ReaderWordWindowLedger()
        let first = UUID()
        let second = UUID()
        XCTAssertFalse(ledger.hasRecorded(first))
        XCTAssertTrue(ledger.claim(first))
        XCTAssertFalse(ledger.claim(first))
        XCTAssertTrue(ledger.hasRecorded(first))
        // Another window is another lookup.
        XCTAssertTrue(ledger.claim(second))
    }

    func testDetailHandsTheLookupSheetTheCountOfItsOwnWindowOnly() {
        let window = UUID()
        let record = ReaderWordWindowRecord(windowID: window, key: "ja|食べる", hint: "第 2 次查")
        let counted = record.countedLookup(forWindow: window)
        XCTAssertEqual(counted, CardCountedLookup(key: "ja|食べる", hint: "第 2 次查"))
        XCTAssertNil(record.countedLookup(forWindow: UUID()))
        XCTAssertNil(record.countedLookup(forWindow: nil))
    }

    // MARK: W3d — the word card from the local dictionaries only

    private final class CountingOnlineLookup: LexicalLookupService, @unchecked Sendable {
        private let calls = OSAllocatedUnfairLock(initialState: 0)
        var callCount: Int { calls.withLock { $0 } }
        func lookup(word: String, sentenceContext: String?, language: LanguageCode) async throws -> WordExplanation {
            calls.withLock { $0 += 1 }
            throw URLError(.notConnectedToInternet)
        }
    }

    func testWordCardIsNotFoundWhenTheLocalDictionariesHaveNoAnswer() {
        XCTAssertEqual(ReaderWordWindowState.Phase.resolve(localAnswer: nil), .notFound)
        // An entry without any meaning says no more than no entry.
        XCTAssertEqual(
            ReaderWordWindowState.Phase.resolve(localAnswer: explanation(definitions: ["", "  "])),
            .notFound
        )
        XCTAssertEqual(ReaderWordWindowState.notFoundMessage, "本地词典里没有这个词")
    }

    func testWordCardLoadsWhenTheLocalDictionariesAnswer() {
        let answer = explanation(definitions: ["吃", "生活"])
        XCTAssertEqual(
            ReaderWordWindowState.Phase.resolve(localAnswer: answer),
            .loaded(ReaderWordCardContent(answer))
        )
    }

    func testLocalLookupOfAMissingWordNeverGoesOnline() async {
        let online = CountingOnlineLookup()
        let service = OfflineFirstLexicalLookupService(fallback: online)
        let english = await service.localLookup(word: "zzqxqxzz", sentenceContext: nil, language: .english)
        let japanese = await service.localLookup(word: "ぬぬぬぬぬぬぬぬ", sentenceContext: nil, language: .japanese)
        XCTAssertNil(english)
        XCTAssertNil(japanese)
        XCTAssertEqual(online.callCount, 0)
    }

    func testAServiceThatIsLocalAlreadyAnswersLocalLookupThroughLookup() async {
        struct Local: LexicalLookupService {
            func lookup(word: String, sentenceContext: String?, language: LanguageCode) async throws -> WordExplanation {
                WordExplanation(
                    surfaceForm: word, lemma: nil, reading: nil, language: language,
                    partOfSpeech: nil, definitions: ["释义"], usageNote: nil, sentenceContext: nil
                )
            }
        }
        let answer = await Local().localLookup(word: "word", sentenceContext: nil, language: .english)
        XCTAssertEqual(answer?.definitions, ["释义"])
    }

    func testAWordWindowThatIsNotFoundCountsNothingAndDetailLeavesTheCountToThePage() {
        // Not found: no record exists, so 详细 hands the page nothing and the
        // page counts the lookup itself (once).
        var ledger = ReaderWordWindowLedger()
        let window = UUID()
        XCTAssertFalse(ledger.claimLookup(phase: .notFound, window: window))
        XCTAssertFalse(ledger.claimLookup(phase: .loading, window: window))
        XCTAssertFalse(ledger.hasRecorded(window))
        // No record: the sheet is handed no count and counts it itself.
        let none: ReaderWordWindowRecord? = nil
        XCTAssertNil(none?.countedLookup(forWindow: window))
        // Found: counted once however often the answer is delivered.
        let found = ReaderWordWindowState.Phase.resolve(localAnswer: explanation(definitions: ["吃"]))
        XCTAssertTrue(ledger.claimLookup(phase: found, window: window))
        XCTAssertFalse(ledger.claimLookup(phase: found, window: window))
        // 详细 after it: the page is handed the window's own count.
        let record = ReaderWordWindowRecord(windowID: window, key: "ja|食べる", hint: nil)
        XCTAssertNotNil(record.countedLookup(forWindow: window))
    }

    // MARK: W3d — the action row and the handle following

    func testOnlyALongPressWindowHasTheActionRow() {
        XCTAssertTrue(ReaderWindowActionRowMetrics.isOffered(for: .smartSelection))
        XCTAssertTrue(ReaderWindowActionRowMetrics.isOffered(for: .preciseSelection))
        XCTAssertFalse(ReaderWindowActionRowMetrics.isOffered(for: .quickSentence))
        XCTAssertFalse(ReaderWindowActionRowMetrics.isOffered(for: .quickWord))
        XCTAssertFalse(ReaderWindowActionRowMetrics.isOffered(for: .crossPageExpansion))
        XCTAssertFalse(ReaderWindowActionRowMetrics.isOffered(for: nil))
    }

    func testADraggedWindowStaysPutWhileTheHandlesMoveTheSelection() {
        let first = UUID()
        let second = UUID()
        XCTAssertTrue(ReaderWindowFollow.keepsManualPosition(
            previousRequestID: first, newRequestID: second, newTrigger: .preciseSelection
        ))
        XCTAssertTrue(ReaderWindowFollow.keepsManualPosition(
            previousRequestID: first, newRequestID: second, newTrigger: .smartSelection
        ))
        XCTAssertTrue(ReaderWindowFollow.keepsManualPosition(
            previousRequestID: first, newRequestID: second, newTrigger: .quickSentence, sameAnchor: true
        ))
        XCTAssertFalse(ReaderWindowFollow.keepsManualPosition(
            previousRequestID: first, newRequestID: nil, newTrigger: nil, sameAnchor: true
        ))
        // Closed, newly opened, or another tap took the window: start over.
        XCTAssertFalse(ReaderWindowFollow.keepsManualPosition(
            previousRequestID: first, newRequestID: nil, newTrigger: nil
        ))
        XCTAssertFalse(ReaderWindowFollow.keepsManualPosition(
            previousRequestID: nil, newRequestID: second, newTrigger: .preciseSelection
        ))
        XCTAssertFalse(ReaderWindowFollow.keepsManualPosition(
            previousRequestID: first, newRequestID: second, newTrigger: .quickSentence
        ))
    }

    // W3e: the PDF takes the book's edge and the comic keeps its own; with a
    // window open a tap away from it only closes it, on either surface.
    func testPDFAndComicEdgesComeFromTheArbitration() {
        XCTAssertEqual(ReaderTapArbitration.edgeWidth(surface: .pdf, viewWidth: 300), 84)
        XCTAssertEqual(ReaderTapArbitration.edgeWidth(surface: .pdf, viewWidth: 430), 94.6, accuracy: 0.001)
        XCTAssertEqual(ReaderTapArbitration.edgeWidth(surface: .book, viewWidth: 430),
                       ReaderTapArbitration.edgeWidth(surface: .pdf, viewWidth: 430))
        XCTAssertEqual(ReaderTapArbitration.edgeWidth(surface: .comic, viewWidth: 300), 44)
        XCTAssertEqual(ReaderTapArbitration.edgeWidth(surface: .comic, viewWidth: 430), 51.6, accuracy: 0.001)
    }

    func testATapAwayFromAnOpenWindowOnlyClosesItOnPDFAndComic() {
        for surface in [ReaderTapArbitration.Surface.pdf, .comic] {
            var input = ReaderTapArbitration.Input()
            input.surface = surface
            input.windowOpen = true
            input.viewWidth = 430
            input.hit = .word
            // The middle of the page, and an edge: both only close.
            for x in [215.0, 60.0] {
                input.x = x
                input.startX = x
                XCTAssertEqual(ReaderTapArbitration.decide(input), .closeWindow, "\(surface) x=\(x)")
            }
            // A second tap just after the close does nothing.
            input.windowOpen = false
            input.msSinceWindowClosed = 100
            input.x = 215
            input.startX = 215
            XCTAssertEqual(ReaderTapArbitration.decide(input), .none, "\(surface)")
        }
    }
}

private struct AuditPaperProbe: View {
    @Environment(\.readerPaper) private var paper
    let loaded: @MainActor (Binding<ReaderPaperPreference>) -> Void
    var body: some View {
        ReaderPaperControls(quick: true).onAppear { loaded(paper) }
    }
}

extension ReaderWindowInteractionTests {
    @MainActor
    func testReaderPaperPersistentBanks() async throws {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String
        let phase = version == "95" ? "seed" : (ProcessInfo.processInfo.environment["JERREADER_PAPER_PHASE"] ?? "fixture")
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.frame = CGRect(x: 0, y: 0, width: 390, height: 600)
        window.windowLevel = .alert + 1
        defer { window.isHidden = true; window.rootViewController = nil }
        let pid = ProcessInfo.processInfo.processIdentifier
        var log = "build=\(version ?? "?") pid=\(pid) phase=\(phase)\n"
        let writer = version == "95"
        if phase != "fixture" { XCTAssertEqual(version, writer ? "95" : "97") }
        for level in 0...3 {
            let suite = "Jerreader.PaperQA." + (phase == "fixture" ? UUID().uuidString : "95") + ".\(level)"
            let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
            if writer { defaults.removePersistentDomain(forName: suite) }
            defer { if phase == "fixture" { defaults.removePersistentDomain(forName: suite) } }
            for (index, kind) in ["novel", "pdf", "comic"].enumerated() {
                let plain = 63 + 5 * level + index
                let blurred = 31 + 6 * level + index
                let key = "reader.paper." + kind
                if phase == "fixture" && !writer {
                    // The three integer fields stored by 95, including the inactive bank.
                    defaults.set(try JSONSerialization.data(withJSONObject: [
                        "level": level, "plain": plain, "blurred": blurred
                    ]), forKey: key)
                }
                let incoming = defaults.data(forKey: key)
                if !writer { _ = try XCTUnwrap(incoming, "No persistent 95 record in \(suite) \(key)") }
                var actual: ReaderPaperPreference?
                let probe = AuditPaperProbe { binding in
                    if writer {
                        var old = binding.wrappedValue
                        old.level = 0
                        old.percent = plain
                        old.level = 2
                        old.percent = blurred
                        old.level = level
                        binding.wrappedValue = old
                    }
                    actual = binding.wrappedValue
                }
                let root = probe.modifier(ReaderPaperProvider(kind: kind)).defaultAppStorage(defaults)
                window.rootViewController = UIHostingController(rootView: root)
                window.makeKeyAndVisible()
                for _ in 0..<100 where actual == nil { try await Task.sleep(for: .milliseconds(25)) }
                let bytes = try XCTUnwrap(defaults.data(forKey: key))
                let saved = try JSONDecoder().decode(ReaderPaperPreference.self, from: bytes)
                let displayed = try (writer ? saved : XCTUnwrap(actual))
                XCTAssertEqual(displayed, saved)
                XCTAssertEqual(saved.plain, plain)
                XCTAssertEqual(saved.blurred, blurred)
                XCTAssertEqual(saved.level, level)
                XCTAssertEqual(displayed.percent, level == 0 ? plain : blurred)
                if !writer { XCTAssertEqual(bytes, incoming) }
                log += "\(kind) \(level) \(saved.plain) \(saved.blurred) \(displayed.percent) \(bytes.base64EncodedString())\n"
                window.rootViewController = nil
            }
            if writer {
                defaults.set(Int(pid), forKey: "writtenBy")
                XCTAssertTrue(defaults.synchronize())
            } else if phase == "first" {
                XCTAssertNotEqual(defaults.integer(forKey: "writtenBy"), 0)
                defaults.set(Int(pid), forKey: "firstOpen")
                XCTAssertTrue(defaults.synchronize())
            } else if phase == "restart" {
                XCTAssertNotEqual(defaults.integer(forKey: "firstOpen"), 0)
                XCTAssertNotEqual(defaults.integer(forKey: "firstOpen"), Int(pid))
            }
        }
        print("PAPER-QA \(log)")
        let proof = XCTAttachment(string: log)
        proof.name = "reader-paper-" + phase
        proof.lifetime = .keepAlways
        add(proof)
    }
}
