import XCTest

/// 2.10.0 R3 (docs/SPEC_2.10.0.md section 4, 原文点词对照): the whole chain in
/// one test, over the sample text (an original Japanese passage the app
/// writes in Debug builds) with the Mock translation and `MockAlignmentAI`
/// (`--jerreader-mock-alignment-ui-test`; no network, no book text):
///
/// 展开原文 → a tap on the okurigana of a conjugated verb highlights the whole
/// verb → the translation's matching part lights → the same word again clears
/// it → a particle sends no request and says there is no counterpart → a long
/// press selects a stretch and 对照 sends it → the long-press menu still has
/// 拷贝, 查询 and 翻译.
///
/// The app answers a UI test of this kind through two debug elements: the
/// 原文 text view's value lists where each character is (screen points), and
/// `alignment-diagnostic` says what was highlighted and what the mock was sent.
@MainActor
final class JerreaderTapWordAlignmentUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    // MARK: Helpers

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private var page: XCUIElement { app.webViews.firstMatch }

    private var translationText: XCUIElement {
        app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
    }

    /// An entry of the edit menu, whether the system lists it as a menu item or a button.
    private func menuEntry(_ title: String) -> XCUIElement {
        app.descendants(matching: .any)
            .matching(NSPredicate(format: "label == %@ AND (elementType == %d OR elementType == %d)",
                                  title, XCUIElement.ElementType.menuItem.rawValue, XCUIElement.ElementType.button.rawValue))
            .firstMatch
    }

    private func attach(_ name: String) {
        Thread.sleep(forTimeInterval: 0.6)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func launch() {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test", "--jerreader-mock-alignment-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
            "-translation.quickSentenceEnabled", "YES",
            "-reader.window.outsideTap", "closeOnly",
        ]
        app.launch()
        XCTAssertTrue(app.buttons["阅读设置"].waitForExistence(timeout: 60), "The sample book must open")
        // The standard layout, as the window tests choose it.
        app.buttons["阅读设置"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        let segment = app.buttons["readerLayout-standard"]
        for _ in 0 ..< 4 where !segment.isHittable { app.swipeUp() }
        if segment.isHittable { segment.tap() }
        sheet.buttons["完成"].tap()
        Thread.sleep(forTimeInterval: 1.0)
        // The first page.
        for _ in 0 ..< 6 {
            let match = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", "[0-9]+%")).firstMatch
            guard match.exists, match.label != "0%" else { break }
            page.swipeRight()
            Thread.sleep(forTimeInterval: 1.0)
        }
    }

    private static let textPoints: [(CGFloat, CGFloat)] = [
        (0.50, 0.30), (0.46, 0.36), (0.54, 0.24), (0.42, 0.42), (0.58, 0.33), (0.38, 0.27),
    ]

    private func translateASentence() {
        XCTAssertTrue(page.waitForExistence(timeout: 20), "the page must be showing")
        for (x, y) in Self.textPoints {
            page.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
            if translationText.waitForExistence(timeout: 6) { break }
        }
        XCTAssertTrue(translationText.exists, "a tap on a sentence must translate it")
        Thread.sleep(forTimeInterval: 0.6)
    }

    private func openSource() {
        let toggle = element("translation-card-source-toggle")
        if toggle.waitForExistence(timeout: 3) {
            toggle.tap()
        } else {
            app.buttons["更多翻译操作"].tap()
            let item = app.buttons["展开原文"]
            XCTAssertTrue(item.waitForExistence(timeout: 3), "更多 offers 展开原文")
            item.tap()
        }
    }

    private var sourceText: XCUIElement { app.textViews["translation-card-source-text"] }

    /// "index:x,y,w,h;..." of the 原文 text view → the frame of each character.
    private func characterFrames() -> [Int: CGRect] {
        let value = (sourceText.value as? String) ?? ""
        var frames: [Int: CGRect] = [:]
        for part in value.split(separator: ";") {
            let pieces = part.split(separator: ":")
            guard pieces.count == 2, let index = Int(pieces[0]) else { continue }
            let numbers = pieces[1].split(separator: ",").compactMap { Double($0) }
            guard numbers.count == 4 else { continue }
            frames[index] = CGRect(x: numbers[0], y: numbers[1], width: numbers[2], height: numbers[3])
        }
        return frames
    }

    private func tapCharacter(_ index: Int, in frames: [Int: CGRect]) {
        guard let frame = frames[index] else {
            XCTFail("no frame for character \(index)")
            return
        }
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: frame.midX, dy: frame.midY))
            .tap()
    }

    /// The diagnostic: "source=a-b;translation=c-d,e-f;requests=N;waiting=0|1;hint=0|1;sent=…".
    private func diagnostic() -> [String: String] {
        var fields: [String: String] = [:]
        let label = element("alignment-diagnostic").label
        // "sent=" runs to the end and may hold semicolons.
        let head = label.components(separatedBy: ";sent=")
        for piece in head[0].split(separator: ";") {
            let pair = piece.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            if pair.count == 2 { fields[String(pair[0])] = String(pair[1]) }
        }
        fields["sent"] = head.count > 1 ? head[1...].joined(separator: ";sent=") : ""
        return fields
    }

    private func waitForDiagnostic(_ message: String, timeout: TimeInterval = 8, _ condition: ([String: String]) -> Bool) {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if element("alignment-diagnostic").exists, condition(diagnostic()) { return }
            Thread.sleep(forTimeInterval: 0.25)
        }
        XCTFail("\(message): " + element("alignment-diagnostic").label)
    }

    private func range(_ text: String?) -> (Int, Int)? {
        guard let text, text != "-", !text.isEmpty else { return nil }
        let pieces = text.split(separator: ",").first?.split(separator: "-").compactMap { Int($0) } ?? []
        return pieces.count == 2 ? (pieces[0], pieces[1]) : nil
    }

    // MARK: The chain

    func testTapAWordLightsItsCounterpartInTheTranslation() throws {
        executionTimeAllowance = 600
        launch()
        translateASentence()
        openSource()
        XCTAssertTrue(sourceText.waitForExistence(timeout: 8), "原文 must open")
        XCTAssertTrue(element("alignment-diagnostic").waitForExistence(timeout: 8), "the diagnostic must be there")
        Thread.sleep(forTimeInterval: 0.8)
        attach("reader-window-source-expanded__s01__ios")

        let source = (sourceText.label as String).replacingOccurrences(of: "原文：", with: "")
        let chars = Array(source.utf16)
        let frames = characterFrames()
        XCTAssertFalse(frames.isEmpty, "the 原文 must say where its characters are")

        // 1. A conjugated verb: tap its okurigana; the whole verb is found.
        let verbs = ["向かった", "確かめた", "広がった", "笑った", "座った", "開いた", "読めた", "書かれて",
                     "歌った", "思った", "なった", "広げた", "つぶやいた", "書き加えた", "書き写した", "冷たかった",
                     "下げて", "外して", "置いてあった", "あった"]
        var verbRange: NSRange?
        for verb in verbs {
            let found = (source as NSString).range(of: verb)
            if found.location != NSNotFound { verbRange = found; break }
        }
        let verb = try XCTUnwrap(verbRange, "the sentence must hold a verb of the list: \(source)")
        let verbSurface = (source as NSString).substring(with: verb)
        tapCharacter(verb.location + 1, in: frames)
        waitForDiagnostic("the verb must be highlighted") { range($0["source"]) != nil }
        let unit = try XCTUnwrap(range(diagnostic()["source"]))
        XCTAssertLessThanOrEqual(unit.0, verb.location + 1)
        XCTAssertGreaterThan(unit.1, verb.location + 1, "the unit holds the tapped okurigana")
        XCTAssertGreaterThanOrEqual(unit.1 - unit.0, 2, "the unit is a whole verb, not a character (\(verbSurface))")
        // The wait of the mock: the small spinner at the top right of the translation.
        waitForDiagnostic("the translation area waits for the answer") { $0["waiting"] == "1" }
        attach("reader-window-source-expanded__s02__ios")
        waitForDiagnostic("the translation must light") { range($0["translation"]) != nil && $0["waiting"] == "0" }
        let fields = diagnostic()
        XCTAssertEqual(fields["requests"], "1")
        XCTAssertTrue((fields["sent"] ?? "").contains("【"), "the request marks the word with 【】: \(fields["sent"] ?? "")")
        XCTAssertTrue((fields["sent"] ?? "").contains("】"))
        let marked = (fields["sent"] ?? "").components(separatedBy: "【").last?.components(separatedBy: "】").first ?? ""
        XCTAssertEqual(marked.utf16.count, unit.1 - unit.0, "the 【】 holds the highlighted unit")
        XCTAssertEqual(range(fields["translation"]).map { $0.1 - $0.0 }, 4, "the mock answered Mock")
        attach("reader-window-source-expanded__s03__ios")

        // 2. The same word again clears it and sends nothing.
        tapCharacter(verb.location + 1, in: frames)
        waitForDiagnostic("the second tap must clear") { range($0["source"]) == nil }
        XCTAssertEqual(diagnostic()["requests"], "1", "no new request")

        // 3. A particle: highlighted, no request, the counterpart line.
        var particle: Int?
        for mark in ["を", "は"] {
            let found = (source as NSString).range(of: mark)
            if found.location != NSNotFound, found.location > 0 { particle = found.location; break }
        }
        let particleIndex = try XCTUnwrap(particle, "the sentence must hold を or は: \(source)")
        tapCharacter(particleIndex, in: frames)
        waitForDiagnostic("the particle must be highlighted") { range($0["source"]) != nil }
        XCTAssertEqual(diagnostic()["requests"], "1", "a particle sends nothing")
        XCTAssertTrue(element("alignment-no-correspondence").waitForExistence(timeout: 3), "the card says there is no counterpart")
        XCTAssertEqual(diagnostic()["translation"], "", "nothing lights in the translation")
        attach("reader-window-source-expanded__s04__ios")
        tapCharacter(particleIndex, in: frames)
        waitForDiagnostic("a second tap clears the particle and hint") {
            range($0["source"]) == nil && $0["hint"] == "0"
        }
        XCTAssertEqual(diagnostic()["requests"], "1")
        XCTAssertEqual(diagnostic()["translation"], "")
        attach("reader-window-particle-cleared")


        // 4. A long press selects a stretch; 对照 sends it; the menu keeps 拷贝, 查询, 翻译.
        let anchor = frames[min(chars.count - 3, max(0, verb.location - 4))] ?? frames[2]!
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: anchor.midX, dy: anchor.midY))
            .press(forDuration: 1.2)
        let compare = menuEntry("对照")
        XCTAssertTrue(compare.waitForExistence(timeout: 6), "the long-press menu offers 对照")
        XCTAssertTrue(menuEntry("拷贝").exists, "拷贝 stays")
        XCTAssertTrue(menuEntry("翻译").exists || menuEntry("Translate").exists, "翻译 stays")
        XCTAssertTrue(menuEntry("查询").exists || menuEntry("Look Up").exists, "查询 stays")
        compare.tap()
        waitForDiagnostic("对照 must send the selection") { $0["requests"] == "2" }
        waitForDiagnostic("the two parts must light") {
            ($0["translation"] ?? "").split(separator: ",").count == 2 && $0["waiting"] == "0"
        }
        XCTAssertTrue((diagnostic()["sent"] ?? "").contains("【"), "the selection is marked with 【】")
        attach("reader-window-source-expanded__s03b__ios")
    }
}
