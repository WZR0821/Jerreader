import UIKit
import XCTest

/// 2.10.0 (docs/SPEC_2.10.0.md 2.3, 2.4): the reading window in one place.
/// A tapped word opens the word card window and not the whole panel; 详细
/// opens the panel; a tap outside an open window only closes it; a long press
/// opens the window directly with 划线 and 拷贝; the window's own text still
/// selects part of itself; 透明度 heads 更多; the grabber flings the
/// window away; 关闭 has a 44 point hit area.
///
/// Uses generated text, PDF and comic fixtures with Mock translation.
/// The multi-step opacity tests include settling and reopening each panel.
@MainActor
final class JerreaderWindowUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    // MARK: Launching

    /// Opens the sample text. `quickTranslation` is the 轻点翻译 setting: on, a
    /// tap translates a sentence; off, it looks the word up.
    private func launch(
        quickTranslation: Bool, cardAI: Bool = true, vertical: Bool = false, longAnswer: Bool = false, extra: [String] = []
    ) {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
            "-translation.quickSentenceEnabled", quickTranslation ? "YES" : "NO",
            // An earlier immersive session can leave the settings button hidden.
            "-reader.layoutMode", "standard",
            // Start every run from the default window: opacity and 点别处.
            "-reader.window.outsideTap", "closeOnly",
        ]
        if cardAI {
            // Supplies the card's frame as a marker (translation-card-diagnostic).
            app.launchArguments += ["--jerreader-card-ai-ui-test", "-reader.aiActionBar.hidden", "NO"]
        }
        // This launch reads the sample text in vertical columns.
        if vertical { app.launchArguments += ["--jerreader-sample-vertical-ui-test"] }
        // The Mock's answer is long enough to scroll in any window.
        if longAnswer { app.launchArguments += ["--jerreader-mock-long-translation"] }
        app.launchArguments += extra
        app.launch()
        XCTAssertTrue(
            app.buttons["阅读设置"].waitForExistence(timeout: 60), "The sample book must open"
        )
        chooseStandardLayout()
        returnToTheFirstPage()
    }

    /// The simulator keeps the sample book's place from the run before; every
    /// test here taps the first page's text, so it starts from there.
    private func returnToTheFirstPage() {
        for _ in 0 ..< 6 {
            guard let now = progress(), now != "0%" else { return }
            page.swipeRight()
            Thread.sleep(forTimeInterval: 1.0)
        }
    }

    private func chooseStandardLayout() {
        let readerSettings = app.buttons["阅读设置"]
        readerSettings.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        let segment = app.buttons["readerLayout-standard"]
        for _ in 0 ..< 4 where !segment.isHittable { app.swipeUp() }
        XCTAssertTrue(segment.isHittable, "界面布局 must be reachable")
        segment.tap()
        sheet.buttons["完成"].tap()
        waitUntilGone(sheet, timeout: 5, "the settings sheet closes")
    }

    // MARK: Elements

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private var page: XCUIElement { app.webViews.firstMatch }

    private var mockTranslation: XCUIElement {
        app.textViews
            .matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果"))
            .firstMatch
    }

    private var lookupPanel: XCUIElement { app.navigationBars["语境查词"] }

    /// The reading progress, "37%", read off the bottom bar. It is the page
    /// here: the sample text is a few pages long and each turn moves it.
    private func progress() -> String? {
        let match = app.staticTexts
            .matching(NSPredicate(format: "label MATCHES %@", "[0-9]+%"))
            .firstMatch
        return match.exists ? match.label : nil
    }

    private func waitUntilGone(_ element: XCUIElement, timeout: TimeInterval, _ message: String) {
        let gone = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "exists == false"),
            object: element
        )
        XCTAssertEqual(XCTWaiter.wait(for: [gone], timeout: timeout), .completed, message)
    }

    /// 2.10.0 R3 第一组补齐: about a second after the card's answer, the Mock model's one line (本句里：…) shows under
    /// the meanings; the same card carries the 中日同形异义 mark when the word is marked so.
    func testTheWordWindowFollowsWithTheSenseAndMarksAHomograph() {
        executionTimeAllowance = 180
        launchSenseFixture(consented: true, quiet: false)
        tapWord()
        XCTAssertTrue(element("word-window-detail").waitForExistence(timeout: 10), "the dictionary answers first")
        XCTAssertTrue(element("word-window-sense").waitForExistence(timeout: 12), "the sense follows about a second later")
        XCTAssertTrue(element("word-window-sense").label.hasPrefix("本句里："), "the row says what it is")
        XCTAssertTrue(element("word-window-homograph").exists, "the 中日同形异义 mark")
        attach("reader-window-word__s02-sense__ios")
        attach("reader-window-word__s03-homograph__ios")
    }

    // Launch-only arguments on the synthetic book and offline AI port. Keep
    // all other gates open to test consent and quiet mode independently.
    private func launchSenseFixture(consented: Bool, quiet: Bool) {
        launch(quickTranslation: false, extra: [
            "--jerreader-mock-learning-ai", "--jerreader-homograph-ui-test",
            "-learning.sentencesConsent", consented ? "YES" : "NO",
            "-learning.proactivity", quiet ? "quiet" : "normal",
            "-learning.disableHistory", "NO", "-learning.queuePaused", "NO",
        ])
    }

    func testTheWordWindowAsksNothingInQuiet() {
        checkNoSenseLine(consented: true, quiet: true)
    }

    func testTheWordWindowHidesSenseWithoutConsent() {
        checkNoSenseLine(consented: false, quiet: false)
    }

    private func checkNoSenseLine(consented: Bool, quiet: Bool) {
        executionTimeAllowance = 150
        launchSenseFixture(consented: consented, quiet: quiet)
        tapWord()
        XCTAssertTrue(element("word-window-detail").waitForExistence(timeout: 10))
        Thread.sleep(forTimeInterval: 3.5)
        XCTAssertFalse(element("word-window-sense").exists)
        attach(quiet ? "word-window-quiet" : "word-window-no-consent")
    }

    private func settledFrame(of element: XCUIElement) -> CGRect {
        var previous = element.frame
        for _ in 0 ..< 20 {
            Thread.sleep(forTimeInterval: 0.3)
            let frame = element.frame
            if frame == previous { return frame }
            previous = frame
        }
        return previous
    }

    private func attach(_ name: String) {
        Thread.sleep(forTimeInterval: 0.6)
        let attachment = XCTAttachment(screenshot: UIDevice.current.userInterfaceIdiom == .pad
            ? XCUIScreen.main.screenshot() : app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    // MARK: Opening windows

    // The iPad long-press test saves a highlight at the first text point.
    // Keep its note in the library, but tap plain text for the window checks.
    private var unmarkedPadSample: [String] {
        UIDevice.current.userInterfaceIdiom == .pad ? ["--jerreader-unmarked-sample"] : []
    }

    /// Points on the first page's text, in the upper half and away from the
    /// page-turn edges. One can fall between lines; several are tried.
    private static let textPoints: [(CGFloat, CGFloat)] = [
        (0.50, 0.30), (0.46, 0.36), (0.54, 0.24), (0.42, 0.42), (0.58, 0.33), (0.38, 0.27),
    ]

    /// Taps a word (轻点翻译 off) until the word window shows.
    private func tapWord() {
        XCTAssertTrue(page.waitForExistence(timeout: 20), "the page must be showing")
        let window = element("word-window")
        for (x, y) in Self.textPoints {
            page.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
            if window.waitForExistence(timeout: 6) { break }
        }
        XCTAssertTrue(window.exists, "a tap on a word must open the word window")
        Thread.sleep(forTimeInterval: 0.6)
    }

    /// Taps a sentence (轻点翻译 on) until its translation window shows.
    private func translateASentence() {
        XCTAssertTrue(page.waitForExistence(timeout: 20), "the page must be showing")
        for (x, y) in Self.textPoints {
            page.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
            if mockTranslation.waitForExistence(timeout: 6) { break }
        }
        XCTAssertTrue(mockTranslation.exists, "a tap on a sentence must translate it")
        Thread.sleep(forTimeInterval: 0.6)
    }

    /// Long presses the page until the translation window shows.
    private func longPressASentence() {
        XCTAssertTrue(page.waitForExistence(timeout: 20), "the page must be showing")
        for (x, y) in Self.textPoints {
            page.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).press(forDuration: 1.2)
            if mockTranslation.waitForExistence(timeout: 8) { break }
        }
        XCTAssertTrue(mockTranslation.exists, "a long press on text must open the window")
        Thread.sleep(forTimeInterval: 0.6)
    }

    /// A point on the page that is clear of `frame` (the open window), in the
    /// page's page-turn edge zone when `edge` is set, else near the middle.
    private func pointClear(of frame: CGRect, edge: Bool) -> CGPoint {
        let screen = app.windows.firstMatch.frame
        let x = edge ? screen.width * 0.93 : screen.width * 0.5
        for y in stride(from: screen.height * 0.78, through: screen.height * 0.3, by: -screen.height * 0.06) {
            let point = CGPoint(x: x, y: y)
            if !frame.insetBy(dx: -16, dy: -16).contains(point) { return point }
        }
        return CGPoint(x: x, y: screen.height * 0.8)
    }

    private func tapScreen(at point: CGPoint) {
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: point.x, dy: point.y))
            .tap()
    }

    // MARK: 1. The word window

    func testTapOnAWordShowsTheWordWindowNotThePanel() {
        executionTimeAllowance = 180
        launch(quickTranslation: false, extra: unmarkedPadSample)
        tapWord()
        XCTAssertTrue(element("word-window-headword").exists, "the word window names its word")
        // 2.10.0 R2: the row appears once the dictionary has answered, and is
        // the fixed foot of the window: 44 high, under the scrolling meanings.
        XCTAssertTrue(element("word-window-detail").waitForExistence(timeout: 10), "the word window offers 详细")
        XCTAssertTrue(element("word-window-add").exists, "the word window offers 加入生词本")
        let windowFrame = settledFrame(of: element("word-window"))
        let actions = element("word-window-actions")
        XCTAssertTrue(actions.exists, "the action row")
        XCTAssertEqual(actions.frame.height, 44, accuracy: 0.6, "the row is 44 high")
        XCTAssertEqual(actions.frame.maxY, windowFrame.maxY, accuracy: 1.5, "the row is the foot of the window")
        XCTAssertLessThanOrEqual(
            element("word-window-scroll-view").frame.maxY, actions.frame.minY + 1, "the meanings scroll above the row"
        )
        XCTAssertFalse(lookupPanel.exists, "a tapped word must not open the whole panel")
        XCTAssertFalse(mockTranslation.exists, "a tapped word is not a translation")
        attach("word-window")

        element("word-window-detail").tap()
        XCTAssertTrue(lookupPanel.waitForExistence(timeout: 8), "详细 opens the whole panel")
        XCTAssertFalse(element("word-window").exists, "the window gives way to the panel")
        attach("word-window-detail-panel")
        lookupPanel.buttons["关闭"].tap()
        waitUntilGone(lookupPanel, timeout: 5, "关闭 puts the panel away")
        app.terminate()
    }

    func testIPadDraggedReaderWindowsSurviveRotation() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        executionTimeAllowance = 360
        defer { XCUIDevice.shared.orientation = .portrait }
        for word in [true, false] {
            XCUIDevice.shared.orientation = .portrait
            launch(quickTranslation: !word, extra: ["--jerreader-unmarked-sample"])
            if word { tapWord() } else { translateASentence() }
            let handle = element(word ? "word-window-drag-handle" : "translation-card-drag-handle")
            XCTAssertTrue(handle.waitForExistence(timeout: 8))
            let card = element(word ? "word-window" : "translation-card-diagnostic")
            let before = settledFrame(of: card)
            // Stay below the dismissal threshold even on a short answer.
            let offset = CGVector(dx: 0, dy: min(40, before.height * 0.32))
            let grip = settledFrame(of: handle)
            let window = app.windows.firstMatch
            let start = window.coordinate(withNormalizedOffset: .zero).withOffset(
                CGVector(dx: grip.midX - window.frame.minX, dy: grip.midY - window.frame.minY))
            attach(word ? "ipad-word-before" : "ipad-translation-before")
            start.press(forDuration: 0.2, thenDragTo: start.withOffset(offset),
                        withVelocity: .slow, thenHoldForDuration: 0.35)
            XCTAssertTrue(card.exists)
            attach(word ? "ipad-word-drag" : "ipad-translation-drag")
            XCTAssertNotEqual(settledFrame(of: handle).origin, grip.origin)
            XCUIDevice.shared.orientation = .landscapeLeft
            let bounds = app.windows.firstMatch
            let rotated = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
                bounds.frame.width > bounds.frame.height
            }, object: bounds)
            XCTAssertEqual(XCTWaiter.wait(for: [rotated], timeout: 10), .completed)
            // The new window can precede Readium's re-pagination. Keep a
            // final frame with the text visible, not the loading spinner.
            XCTAssertTrue(page.waitForExistence(timeout: 20))
            Thread.sleep(forTimeInterval: 2)
            let rect = settledFrame(of: card)
            XCTAssertFalse(rect.isEmpty)
            XCTAssertTrue(bounds.frame.insetBy(dx: -1, dy: -1).contains(rect))
            let close = app.buttons[word ? "word-window-close" : "关闭翻译"].firstMatch
            XCTAssertTrue(close.isHittable)
            attach(word ? "ipad-word-landscape" : "ipad-translation-landscape")
            close.tap()
            waitUntilGone(card, timeout: 6, "The rotated card should close")
            app.terminate()
        }
    }

    func testWordWindowCloseButtonHasA44PointHitArea() {
        executionTimeAllowance = 180
        launch(quickTranslation: false)
        tapWord()
        let close = element("word-window-close")
        XCTAssertTrue(close.exists)
        // The window springs in; a touch 3.5 pt inside the edge must wait
        // until it stands still (r1-2-final-ui-2 touched it mid-spring).
        _ = settledFrame(of: element("word-window"))
        XCTAssertGreaterThanOrEqual(close.frame.width, 43.5, "关闭查词 hit width \(close.frame)")
        XCTAssertGreaterThanOrEqual(close.frame.height, 43.5, "关闭查词 hit height \(close.frame)")
        // A touch near the corner of the hit area closes it, well outside the 30 pt circle.
        close.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.5)).tap()
        waitUntilGone(element("word-window"), timeout: 5, "a touch at the edge of 关闭's hit area closes the window")
        if element("word-window").exists { attach("word-window-close-edge-missed") }
        app.terminate()
    }

    func testWordWindowMeaningsSelectPartOfThemselves() {
        executionTimeAllowance = 180
        launch(quickTranslation: false, extra: unmarkedPadSample)
        tapWord()
        let meanings = element("word-window-meanings")
        XCTAssertTrue(meanings.waitForExistence(timeout: 5), "the word has a local meaning")
        let copy = app.descendants(matching: .any).matching(NSPredicate(
            format: "label IN %@", ["拷贝", "Copy", "复制"]
        )).firstMatch
        meanings.coordinate(withNormalizedOffset: CGVector(dx: 0.2, dy: 0.5)).press(forDuration: 1.2)
        XCTAssertTrue(copy.waitForExistence(timeout: 5), "a long press on a meaning offers 拷贝")
        XCTAssertTrue(element("word-window").exists, "the long press closed the word window")
        attach("word-window-meaning-selection")
        app.terminate()
    }

    // MARK: 2. A tap outside only closes

    /// A reserved tap must not even start a lookup or hide the toolbars.
    /// Check each side independently, since a second toggle could hide the first.
    private func checkReservedEdges(_ name: String, open: XCUIElement? = nil) throws {
        let before = try XCTUnwrap(progress())
        let screen = app.frame
        let y = open.map { pointClear(of: settledFrame(of: $0), edge: true).y } ?? screen.midY
        attach("edge-\(name)-before")
        for (side, x) in [("left", CGFloat(10)), ("right", screen.width - 10)] {
            tapScreen(at: CGPoint(x: x, y: y))
            Thread.sleep(forTimeInterval: 1.2)
            attach("edge-\(name)-\(side)")
            if let open {
                XCTAssertTrue(open.exists)
            } else {
                XCTAssertFalse(element("word-window").exists)
                XCTAssertFalse(app.buttons["关闭翻译"].firstMatch.exists)
                XCTAssertFalse(lookupPanel.exists)
            }
            XCTAssertTrue(app.buttons["阅读设置"].firstMatch.exists)
            XCTAssertEqual(progress(), before)
            print("EDGE \(name) \(side) x=\(x) y=\(y) page=\(before)")
        }
    }

    // The immersive reveal buttons sit above the page and must leave
    // the same system gesture margins as taps handled by the navigator.
    func testImmersiveCornersPDF() throws {
        executionTimeAllowance = 240
        try launchPaperPDF(immersive: true)
        defer { app.terminate() }
        try checkImmersiveCorners("pdf")
    }

    func testImmersiveCornersComic() throws {
        executionTimeAllowance = 240
        openPaperFixture(["--jerreader-screenshot-comic-ui-test", "--jerreader-comic-ui-test", "-reader.edgeTapMode", "关"], immersive: true)
        defer { app.terminate() }
        XCTAssertTrue(element("comic-webtoon-strip").waitForExistence(timeout: 90))
        try checkImmersiveCorners("comic")
    }

    func testImmersiveCornersText() throws {
        executionTimeAllowance = 240
        openPaperFixture(["--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test", "-reader.edgeTapMode", "关"], immersive: true)
        defer { app.terminate() }
        try checkImmersiveCorners("text")
    }

    private func checkImmersiveCorners(_ kind: String) throws {
        let top = app.buttons["reader-reveal-top"].firstMatch
        let bottom = app.buttons["reader-reveal-bottom"].firstMatch
        XCTAssertTrue(top.waitForExistence(timeout: 60))
        XCTAssertTrue(bottom.exists)
        Thread.sleep(forTimeInterval: 1.0)
        let width = app.frame.width
        let upperY = top.frame.maxY - 6
        let lowerY = bottom.frame.minY + 6
        let prefix = "corners-" + kind + "-"
        attach(prefix + "start")
        var wrong = [String]()
        for (label, distance, isRight, upper) in [
            ("top-in", 10.0, false, true), ("bottom-in", 10.0, true, false),
            ("top-bound", 20.0, true, true), ("bottom-bound", 20.0, false, false),
            ("top-out", 22.0, false, true), ("bottom-out", 22.0, true, false)
        ] {
            XCTAssertTrue(top.waitForExistence(timeout: 9))
            let pt = CGPoint(x: isRight ? width - distance : distance, y: upper ? upperY : lowerY)
            tapScreen(at: pt)
            Thread.sleep(forTimeInterval: 0.65)
            let revealed = !top.exists
            attach(prefix + label)
            print("CORNER \(kind) \(label) point=\(pt) revealed=\(revealed)")
            if revealed != (distance > 20) { wrong.append(label) }
            XCTAssertFalse(app.buttons["关闭翻译"].firstMatch.exists)
            XCTAssertFalse(element("word-window").exists)
        }
        XCTAssertTrue(top.waitForExistence(timeout: 9))
        attach(prefix + "returned")
        XCTAssertTrue(wrong.isEmpty, "Unexpected toolbar changes: \(wrong)")
    }

    func testSystemInsetsAroundEPUBTranslation() throws {
        executionTimeAllowance = 240
        launch(quickTranslation: true, extra: ["-reader.edgeTapMode", "仅空白处"])
        defer { app.terminate() }
        try checkReservedEdges("epub")
        translateASentence()
        try checkReservedEdges("epub-open", open: element("translation-card-diagnostic"))
    }

    func testSystemInsetsAroundWordLookup() throws {
        executionTimeAllowance = 240
        launch(quickTranslation: false, extra: ["-reader.edgeTapMode", "关"])
        defer { app.terminate() }
        try checkReservedEdges("word")
        tapWord()
        try checkReservedEdges("word-open", open: element("word-window"))
    }

    func testSystemInsetsAroundPDFTranslation() throws {
        executionTimeAllowance = 240
        try launchPaperPDF()
        defer { app.terminate() }
        try checkReservedEdges("pdf")
        tapPaperPDF()
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 15))
        try checkReservedEdges("pdf-open", open: mockTranslation)
    }

    func testSystemInsetsAroundComicBalloon() throws {
        executionTimeAllowance = 240
        openPaperFixture(["--jerreader-screenshot-comic-ui-test", "--jerreader-comic-ui-test"])
        defer { app.terminate() }
        let strip = element("comic-webtoon-strip")
        XCTAssertTrue(strip.waitForExistence(timeout: 90))
        let first = strip.descendants(matching: .any).matching(identifier: "comic-page").firstMatch
        XCTAssertTrue(first.waitForExistence(timeout: 20))
        try checkReservedEdges("comic")
        first.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 30))
        try checkReservedEdges("comic-open", open: mockTranslation)
    }

    func testTapAwayFromTheWordWindowOnlyClosesAndKeepsThePage() {
        executionTimeAllowance = 180
        launch(quickTranslation: false)
        tapWord()
        let before = progress()
        let frame = settledFrame(of: element("word-window"))
        // In the page-turn edge zone: on its own it would turn the page.
        tapScreen(at: pointClear(of: frame, edge: true))
        waitUntilGone(element("word-window"), timeout: 5, "a tap away closes the word window")
        Thread.sleep(forTimeInterval: 1.0)
        XCTAssertFalse(element("word-window").exists, "the same tap must not open a new window")
        XCTAssertFalse(lookupPanel.exists, "the same tap must not open the panel")
        XCTAssertEqual(progress(), before, "the page turned with the tap that closed the window")
        app.terminate()
    }

    func testIPadDismissMenuThenDismissTranslationWithoutTurningPage() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        launch(quickTranslation: true, extra: ["--jerreader-unmarked-sample"])
        defer { app.terminate() }
        translateASentence()
        let before = progress()
        let card = element("translation-card-diagnostic")
        let point = pointClear(of: settledFrame(of: card), edge: true)
        element("translation-card-more").tap()
        let secondary = app.buttons["其他操作"].firstMatch
        XCTAssertTrue(secondary.waitForExistence(timeout: 5))
        secondary.tap()
        let retry = app.buttons["重新翻译"].firstMatch
        XCTAssertTrue(retry.waitForExistence(timeout: 5))
        tapScreen(at: point)
        XCTAssertTrue(retry.waitForNonExistence(timeout: 5))
        XCTAssertTrue(secondary.waitForNonExistence(timeout: 5))
        XCTAssertTrue(card.exists)
        XCTAssertEqual(progress(), before)
        attach("ipad-menu-dismissed")
        tapScreen(at: point)
        XCTAssertTrue(card.waitForNonExistence(timeout: 5))
        XCTAssertEqual(progress(), before)
    }

    func testTapAwayFromTheTranslationWindowOnlyClosesAndKeepsThePage() {
        executionTimeAllowance = 180
        launch(quickTranslation: true)
        translateASentence()
        let before = progress()
        let card = element("translation-card-diagnostic")
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        let frame = settledFrame(of: card)
        tapScreen(at: pointClear(of: frame, edge: true))
        waitUntilGone(mockTranslation, timeout: 5, "a tap away closes the translation window")
        Thread.sleep(forTimeInterval: 1.0)
        XCTAssertFalse(mockTranslation.exists, "the same tap must not translate again")
        XCTAssertEqual(progress(), before, "the page turned with the tap that closed the window")
        app.terminate()
    }

    // MARK: R1 遗留 7: a long translation in vertical text

    /// In vertical text a translation too long for its window scrolls inside it
    /// and fades at the foot (SPEC 2.3); one picture of it for the audit.
    func testVerticalTextLongTranslationScrollsInsideItsWindow() {
        executionTimeAllowance = 170
        launch(quickTranslation: true, vertical: true, longAnswer: true)
        XCTAssertTrue(page.waitForExistence(timeout: 20), "the page must be showing")
        let points: [(CGFloat, CGFloat)] = [
            (0.80, 0.30), (0.72, 0.40), (0.64, 0.35), (0.86, 0.45), (0.56, 0.30), (0.70, 0.25),
            (0.50, 0.30), (0.46, 0.36), (0.40, 0.42),
        ]
        for (x, y) in points {
            page.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
            if mockTranslation.waitForExistence(timeout: 6) { break }
        }
        XCTAssertTrue(mockTranslation.exists, "a tap on a column must translate it")
        let card = element("translation-card-diagnostic")
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        let frame = settledFrame(of: card)
        let screen = app.windows.firstMatch.frame
        XCTAssertLessThanOrEqual(frame.height, screen.height / 2 + 1, "a long translation stops at the cap: \(frame)")
        attach("ios-vertical-long-translation-top")
        // A drag inside the window scrolls its text and not the page.
        let initialPage = progress()
        let initialTextY = mockTranslation.frame.minY
        let start = CGPoint(x: frame.midX, y: frame.maxY - 32)
        let end = CGPoint(x: frame.midX, y: frame.minY + 68)
        XCTAssertTrue(screen.contains(start) && screen.contains(end) && start.y > end.y)
        let origin = app.windows.firstMatch.coordinate(withNormalizedOffset: .zero)
        let from = origin.withOffset(CGVector(dx: start.x, dy: start.y))
        let to = origin.withOffset(CGVector(dx: end.x, dy: end.y))
        for _ in 0..<8 {
            from.press(forDuration: 0.08, thenDragTo: to, withVelocity: .fast, thenHoldForDuration: 0)
            Thread.sleep(forTimeInterval: 0.8)
            XCTAssertEqual(app.state, .runningForeground)
            XCTAssertTrue(mockTranslation.exists && card.exists)
            if mockTranslation.frame.maxY <= frame.maxY + 2 { break }
        }
        XCTAssertLessThan(mockTranslation.frame.minY, initialTextY - 5)
        XCTAssertLessThanOrEqual(mockTranslation.frame.maxY, frame.maxY + 2)
        XCTAssertEqual(progress(), initialPage)
        XCTAssertEqual(card.frame, frame)
        attach("ios-vertical-long-translation-scrolled")
        app.terminate()
    }

    // MARK: 3. Long press

    func testLongPressOpensTheWindowAtOnceWithHighlightAndCopyRow() {
        executionTimeAllowance = 180
        launch(quickTranslation: true, extra: ["--jerreader-highlight-sample"])
        longPressASentence()
        XCTAssertFalse(element("translation-window-actions").exists)
        app.buttons["更多翻译操作"].firstMatch.tap()
        XCTAssertTrue(app.buttons["其他操作"].firstMatch.waitForExistence(timeout: 4))
        app.buttons["其他操作"].firstMatch.tap()
        let highlight = app.buttons["快速划线"].firstMatch
        XCTAssertTrue(highlight.waitForExistence(timeout: 4))
        XCTAssertTrue(app.buttons["拷贝原文"].firstMatch.exists)
        attach("long-press-window-actions")
        highlight.tap()
        XCTAssertTrue(app.buttons["更多翻译操作"].firstMatch.waitForExistence(timeout: 4))
        app.buttons["更多翻译操作"].firstMatch.tap()
        app.buttons["其他操作"].firstMatch.tap()
        XCTAssertTrue(highlight.waitForExistence(timeout: 4))
        XCTAssertFalse(highlight.isEnabled)
        let copy = app.buttons["拷贝原文"].firstMatch
        XCTAssertTrue(copy.isHittable)
        attach("long-press-after-highlight")
        copy.tap()
        // The toast is a combined accessibility element, visible for two
        // seconds including the time the native submenu spends dismissing.
        let feedback = element("card-ai-toast")
        let label = feedback.exists ? feedback.label : ""
        attach("long-press-copy-feedback")
        XCTAssertEqual(label, "已拷贝")
        XCTAssertTrue(app.buttons["关闭翻译"].exists)
        app.terminate()
    }

    // MARK: 4. The window's own text selects part of itself

    // testCardTextSelectsPartOfItself in JerreaderSelectionUITests holds the
    // translation window's long press; the word window's is above.

    func testCurlHorizontal() throws { try checkPageCurl(vertical: false) }
    func testCurlVertical() throws { try checkPageCurl(vertical: true) }

    private func checkPageCurl(vertical: Bool) throws {
        executionTimeAllowance = 240
        continueAfterFailure = false
        launch(quickTranslation: true, vertical: vertical,
               extra: ["-reader.turnEffect", "2", "--jerreader-long-turn-book"])
        defer { app.terminate() }
        XCTAssertTrue(page.waitForExistence(timeout: 15))
        Thread.sleep(forTimeInterval: 1.8)
        let original = try XCTUnwrap(progress())
        let width = page.frame.width
        let sign: CGFloat = vertical ? 1 : -1
        func drag(inset: CGFloat, distance: CGFloat) {
            let from = page.coordinate(withNormalizedOffset: CGVector(dx: vertical ? 0 : 1, dy: 0.53))
                .withOffset(CGVector(dx: inset * sign, dy: 0))
            from.press(forDuration: 0.06, thenDragTo: from.withOffset(CGVector(dx: distance * sign, dy: 0)),
                       withVelocity: .slow, thenHoldForDuration: 0.3)
            Thread.sleep(forTimeInterval: 1.5)
        }
        drag(inset: 10, distance: width * 0.32)
        XCTAssertEqual(progress(), original, "A system-edge gesture turned the page")
        drag(inset: 30, distance: width * 0.065)
        XCTAssertEqual(progress(), original, "A short drag failed to return to its starting position")
        drag(inset: 100, distance: width * 0.45)
        let advanced = try XCTUnwrap(progress())
        attach(vertical ? "u5-turn-vertical" : "u5-turn-horizontal")
        XCTAssertNotEqual(advanced, original)
        drag(inset: width - 100, distance: -width * 0.45)
        XCTAssertEqual(progress(), original, "Previous page must recover original progress")
    }

    func testBookSearchResumesAndChangesQuery() {
        executionTimeAllowance = 260
        continueAfterFailure = false
        launch(quickTranslation: true, extra: ["--jerreader-search-batches"])
        defer { app.terminate() }
        XCTAssertTrue(page.waitForExistence(timeout: 25))
        let query = app.textFields["reader-search-query"]
        let more = app.buttons["继续加载"].firstMatch
        let done = app.navigationBars["阅读导航"].buttons["完成"].firstMatch
        func openSearch() {
            let title = app.buttons["reader-title-button"]
            XCTAssertTrue(title.waitForExistence(timeout: 10))
            title.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            XCTAssertTrue(done.waitForExistence(timeout: 10))
            if !query.exists {
                // The shelf's search button is also in the iPad accessibility tree.
                let tab = app.otherElements["阅读导航"].buttons["搜索"].firstMatch
                XCTAssertTrue(tab.waitForExistence(timeout: 8))
                tab.tap()
            }
            XCTAssertTrue(query.waitForExistence(timeout: 8))
        }
        func submit(_ term: String) {
            query.tap()
            query.typeText(term)
            app.buttons["reader-search-submit"].tap()
        }
        func expect(_ title: String) {
            XCTAssertTrue(app.staticTexts[title].firstMatch.waitForExistence(timeout: 22), title)
        }
        openSearch()
        submit("lantern")
        expect("已显示 80 条")
        attach("u5-search-first")
        done.tap()
        XCTAssertTrue(done.waitForNonExistence(timeout: 8))
        openSearch()
        expect("已显示 80 条")
        more.tap()
        expect("已显示 160 条")
        attach("u5-search-resume")
        more.tap()
        expect("找到 165 处匹配")
        XCTAssertFalse(more.exists)
        app.buttons["清除搜索"].firstMatch.tap()
        submit("beacon")
        expect("找到 1 处匹配")
        XCTAssertFalse(app.staticTexts["找到 165 处匹配"].firstMatch.exists)
        attach("u5-search-changed")
    }

    func testRulerOnTextPDFAndComic() throws {
        executionTimeAllowance = 300
        continueAfterFailure = false
        for kind in ["text", "pdf", "comic"] {
            switch kind {
            case "text": launch(quickTranslation: true, extra: ["--jerreader-long-turn-book"])
            case "pdf": try launchPaperPDF(pages: 6)
            default:
                openPaperFixture(["--jerreader-sample-book-ui-test", "--jerreader-comic-ui-test", "--jerreader-comic-turn-test", "--jerreader-test-rtl-ruler"])
            }
            let slider = app.sliders.matching(NSPredicate(format: "label == %@", "快速调整阅读进度")).firstMatch
            guard slider.waitForExistence(timeout: 24) else {
                attach("u5-missing-ruler-" + kind)
                return XCTFail("Ruler missing in " + kind)
            }
            Thread.sleep(forTimeInterval: 1.5)
            let initial = try XCTUnwrap(progress())
            let percent = try XCTUnwrap(Int(initial.dropLast()))
            let fraction = CGFloat(percent) / 100
            let mirrored = kind == "comic"
            let width = slider.frame.width
            let thumbX = 11 + (width - 22) * (mirrored ? 1 - fraction : fraction)
            let left = slider.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.5))
            let start = left.withOffset(CGVector(dx: thumbX, dy: 0))
            let end = left.withOffset(CGVector(dx: thumbX < width * 0.5 ? width * 0.89 : width * 0.11, dy: 0))
            start.press(forDuration: 0.12, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.75)
            let origin = element("reader-return-origin")
            XCTAssertTrue(origin.waitForExistence(timeout: 10), kind)
            // Wait past the temporary thumb position before checking the real locator.
            Thread.sleep(forTimeInterval: 1.6)
            XCTAssertNotEqual(try XCTUnwrap(progress()), initial, kind)
            XCTAssertTrue(origin.isHittable, kind)
            attach("u5-ruler-" + kind)
            origin.tap()
            Thread.sleep(forTimeInterval: 2)
            let restored = try XCTUnwrap(progress())
            XCTAssertLessThanOrEqual(abs(try XCTUnwrap(Int(restored.dropLast())) - percent), 2)
            app.terminate()
        }
    }

    // The gesture starts outside the visible paper. Taking coordinates from the
    // screen avoids XCTest moving them back inside the element's hit rectangle.
    func testTranslationAndWordCornerTouches() throws {
        executionTimeAllowance = 300
        continueAfterFailure = false
        for word in [false, true] {
            launch(quickTranslation: !word, extra: unmarkedPadSample)
            if word { tapWord() } else { translateASentence() }
            let card = element(word ? "word-window" : "translation-card-diagnostic")
            XCTAssertTrue(card.waitForExistence(timeout: 10))
            let original = settledFrame(of: card)
            let before = progress()
            let window = app.windows.firstMatch
            let topLeft = window.coordinate(withNormalizedOffset: .zero)
            let screen = window.frame
            for left in [false, true] {
                func corner(_ frame: CGRect) -> XCUICoordinate {
                    let x = left ? frame.minX - 7 : frame.maxX + 7
                    let y = min(screen.maxY - 6, frame.maxY + 6)
                    return topLeft.withOffset(CGVector(dx: min(screen.width - 3, max(3, x - screen.minX)),
                                                       dy: y - screen.minY))
                }
                let from = corner(original)
                let dx: CGFloat = (left ? 1 : -1) * (original.width > 230 ? 62 : -35)
                let dy: CGFloat = original.height > 145 ? -31 : 35
                from.press(forDuration: 0.15, thenDragTo: from.withOffset(CGVector(dx: dx, dy: dy)),
                           withVelocity: .slow, thenHoldForDuration: 0.15)
                let changed = settledFrame(of: card)
                attach("u5-" + (word ? "word" : "novel") + (left ? "-left" : "-right"))
                XCTAssertGreaterThan(abs(changed.width - original.width), 8)
                XCTAssertEqual(changed.minY, original.minY, accuracy: 2)
                XCTAssertEqual(left ? changed.maxX : changed.minX, left ? original.maxX : original.minX, accuracy: 2)
                XCTAssertEqual(progress(), before)
                corner(changed).doubleTap()
                let reset = settledFrame(of: card)
                XCTAssertEqual(reset.width, original.width, accuracy: 2)
                XCTAssertEqual(reset.height, original.height, accuracy: 2)
                XCTAssertEqual(reset.minX, original.minX, accuracy: 2)
                XCTAssertEqual(reset.minY, original.minY, accuracy: 2)
            }
            app.terminate()
        }
    }

    func testResizedShortSelection() throws { try checkResizedSelection("short") }
    func testResizedTenLineSelection() throws { try checkResizedSelection("ten") }
    func testResizedStreamSelection() throws { try checkResizedSelection("stream") }
    func testResizedMeaningSelection() throws { try checkResizedSelection("meaning") }

    /// Use the native menu and the real resize corners of the sample book.
    /// Both a completed copy and two selection ends must be observable.
    private func checkResizedSelection(_ kind: String) throws {
        executionTimeAllowance = 300
        let word = kind == "meaning"
        let stream = kind == "stream"
        launch(quickTranslation: !word, longAnswer: stream, extra: [
            "--jerreader-unmarked-sample", "--jerreader-resize-selection", "--jerreader-resize-" + kind
        ])
        defer { app.terminate() }
        let reading = try XCTUnwrap(progress())
        if word { tapWord() } else { translateASentence() }
        let card = element(word ? "word-window" : "translation-card-diagnostic")
        let text = word ? element("word-window-meanings") : mockTranslation
        let menu = app.descendants(matching: .any).matching(NSPredicate(
            format: "label IN %@", ["拷贝", "Copy", "复制"]
        )).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 8))
        XCTAssertTrue(text.waitForExistence(timeout: 8))
        let window = app.windows.firstMatch
        let screen = window.frame
        let origin = window.coordinate(withNormalizedOffset: .zero)
        var proof = ""
        defer {
            let log = XCTAttachment(string: proof)
            log.name = "resized-" + kind + "-measurements"
            log.lifetime = .keepAlways
            add(log)
        }
        func point(_ x: CGFloat, _ y: CGFloat) -> XCUICoordinate {
            origin.withOffset(CGVector(dx: min(screen.width - 2, max(2, x - screen.minX)),
                                       dy: min(screen.height - 3, max(3, y - screen.minY))))
        }
        func report() throws -> [Int] {
            let value = try XCTUnwrap(text.value as? String)
            let values = value.split(separator: ",").compactMap { Int($0) }
            guard values.count == 7 else { throw NSError(domain: "Missing selection data " + value, code: 1) }
            return values
        }
        func drag(left: Bool, wide: Bool, tall: Bool) {
            let frame = settledFrame(of: card)
            // Start slightly inside when growing, so the drag can reach both margins.
            let x = left ? (wide ? frame.minX + 8 : frame.minX - 5)
                         : (wide ? frame.maxX - 8 : frame.maxX + 5)
            let start = point(x, frame.maxY + 5)
            let endX = wide ? (left ? screen.minX + 2 : screen.maxX - 2)
                            : (left ? frame.maxX - 158 : frame.minX + 158)
            let endY = tall ? screen.maxY - 6 : frame.minY + 75
            start.press(forDuration: 0.15, thenDragTo: point(endX, endY),
                        withVelocity: .default, thenHoldForDuration: 0.2)
        }

        if stream { XCTAssertEqual(try report()[6], 1, "The first drag must start during streaming") }
        drag(left: false, wide: false, tall: false)
        let first = settledFrame(of: card)
        if stream {
            let partial = try report()
            XCTAssertEqual(partial[6], 1)
            for _ in 0..<60 {
                if try report()[6] == 0 { break }
                Thread.sleep(forTimeInterval: 0.3)
            }
            let full = try report()
            XCTAssertEqual(full[6], 0)
            XCTAssertGreaterThan(full[0], partial[0])
            XCTAssertEqual(first, settledFrame(of: card))
            proof += "stream \(partial[0])->\(full[0]) frame=\(first)\n"
        }
        let bounds = try XCTUnwrap(element("window-resize-handle").value as? String)
            .split(separator: ",").compactMap { Double($0) }
        XCTAssertEqual(bounds.count, 2)
        let widest = CGFloat(try XCTUnwrap(bounds.first))
        let tallest = CGFloat(try XCTUnwrap(bounds.last))
        XCTAssertGreaterThan(widest, 200)
        XCTAssertGreaterThan(tallest, 108)
        for shape in ["minimum", "maximum", "narrow-tall", "wide-short"] {
            let wide = shape == "maximum" || shape == "wide-short"
            let tall = shape == "maximum" || shape == "narrow-tall"
            if wide {
                let current = settledFrame(of: card)
                if current.minX > (screen.width - widest) / 2 + 2 {
                    drag(left: true, wide: true, tall: tall)
                }
                drag(left: false, wide: true, tall: tall)
            } else if tall {
                drag(left: true, wide: false, tall: true)
            }
            let frame = settledFrame(of: card)
            proof += "\(shape) frame=\(frame) bounds=\(bounds) progress=\(reading)\n"
            XCTAssertEqual(frame.width, wide ? widest : 200, accuracy: 2, shape)
            XCTAssertEqual(frame.height, tall ? tallest : 108, accuracy: 2, shape)
            XCTAssertEqual(frame.minY, first.minY, accuracy: 2)
            let viewport = word ? element("word-window-scroll-view").frame :
                CGRect(x: frame.minX, y: frame.minY + 44, width: frame.width, height: frame.height - 44)
            if word {
                XCTAssertGreaterThanOrEqual(viewport.intersection(frame).height, 44)
                let actions = element("word-window-actions")
                XCTAssertEqual(actions.exists, tall)
                if !tall {
                    element("word-window-more").tap()
                    let panel = element("window-opacity-popover")
                    XCTAssertTrue(panel.waitForExistence(timeout: 5))
                    let popup = settledFrame(of: panel)
                    XCTAssertFalse(popup.intersects(settledFrame(of: card)))
                    for key in ["word-window-speak", "word-window-add", "word-window-detail"] {
                        let button = element(key)
                        XCTAssertTrue(button.isHittable, key)
                        XCTAssertTrue(popup.insetBy(dx: -1, dy: -1).contains(button.frame), key)
                    }
                    proof += "more=\(popup) actions=\(actions.frame)\n"
                    attach("resized-meaning-\(shape)-more")
                    tapScreen(at: CGPoint(x: 12, y: screen.height * (popup.midY > screen.midY ? 0.16 : 0.84)))
                    waitUntilGone(panel, timeout: 5, "dismiss adjustments only")
                    XCTAssertEqual(settledFrame(of: card), frame)
                }
            }
            var info = try report()
            for _ in 0..<4 where info[4] == 0 || info[5] == 0 {
                let body = viewport.intersection(frame)
                let delta: CGFloat = text.frame.minY > body.midY ? -82 : 82
                point(body.midX, body.midY).press(forDuration: 0.08,
                    thenDragTo: point(body.midX, body.midY + delta), withVelocity: .slow, thenHoldForDuration: 0.2)
                Thread.sleep(forTimeInterval: 0.4)
                info = try report()
            }
            proof += "visible=\(info) text=\(text.frame) body=\(viewport)\n"
            XCTAssertTrue(frame.contains(CGPoint(x: CGFloat(info[4]), y: CGFloat(info[5]))), proof)
            let target = point(CGFloat(info[4]), CGFloat(info[5]))
            target.press(forDuration: 1.2)
            XCTAssertTrue(menu.waitForExistence(timeout: 5), proof)
            let selected = try report()
            proof += "selected=\(selected[1])/\(selected[0]) handles=\(selected[2])\n"
            XCTAssertGreaterThan(selected[1], 0)
            XCTAssertLessThan(selected[1], selected[0])
            XCTAssertEqual(selected[2], 2)
            attach("resized-" + kind + "-" + shape)
            menu.tap()
            XCTAssertTrue(menu.waitForNonExistence(timeout: 4))
            let copied = try report()
            XCTAssertEqual(copied[3], selected[1])
            let after = settledFrame(of: card)
            XCTAssertEqual(after, frame)
            XCTAssertEqual(try XCTUnwrap(progress()), reading)
            proof += "copied=\(copied[3]) after=\(after) progress=\(reading)\n"
            print("RESIZE-QA \(kind) \(shape) selected \(selected) copied \(copied[3]) frame \(after) progress \(reading)")
        }
    }

    private func checkPaperCorner(_ kind: String) {
        let handle = element("window-resize-handle")
        guard handle.waitForExistence(timeout: 8) else { return XCTFail("No resize handle in " + kind) }
        let start = settledFrame(of: handle)
        let middle = settledFrame(of: mockTranslation).midX
        let sign: CGFloat = start.midX < middle ? 1 : -1
        let origin = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        origin.press(forDuration: 0.15, thenDragTo: origin.withOffset(CGVector(dx: sign * 60, dy: -20)),
                     withVelocity: .slow, thenHoldForDuration: 0.15)
        let moved = settledFrame(of: handle)
        attach("u5-" + kind + "-resized")
        XCTAssertTrue(mockTranslation.exists)
        XCTAssertGreaterThan(abs(start.midX - moved.midX), 6)
        handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).doubleTap()
        let restored = settledFrame(of: handle)
        XCTAssertEqual(restored.midX, start.midX, accuracy: 2)
        XCTAssertEqual(restored.midY, start.midY, accuracy: 2)
    }

    // Only the first tap of a new process can measure off-screen text preparation.
    func testFirstSentenceOpeningThreeLaunches() {
        executionTimeAllowance = 360
        for attempt in 1 ... 3 {
            launch(quickTranslation: true, extra: [
                "--jerreader-paper-comparison", "--jerreader-unmarked-sample",
                "--jerreader-trace-opening", "--jerreader-probe-stream"
            ])
            translateASentence()
            recordOpening("u6-opening-\(attempt)", requireStream: true)
            app.terminate()
        }
    }

    // Separate from the display-link runs. Use the unmodified Mock timing.
    func testFirstSentenceOpeningRecording() {
        launch(quickTranslation: true, extra: ["--jerreader-paper-comparison", "--jerreader-unmarked-sample"])
        XCTContext.runActivity(named: "Opening recording ready") { _ in
            Thread.sleep(forTimeInterval: 2)
            translateASentence()
            Thread.sleep(forTimeInterval: 2)
        }
    }

    private func recordOpening(_ name: String, requireStream: Bool = false) {
        let trace = element("reader-opening-trace")
        if trace.waitForExistence(timeout: 10), let result = trace.value as? String {
            let report = XCTAttachment(string: result)
            report.name = name
            report.lifetime = .keepAlways
            add(report)
            XCTAssertTrue(result.contains("\"grown\""), "Opening did not finish: \(result)")
            if requireStream {
                for event in ["partialArrived", "animation", "stream"] {
                    XCTAssertTrue(result.contains("\"\(event)\""), "Missing \(event): \(result)")
                }
            }
        } else {
            XCTFail("No display-link data for the tapped sentence")
        }
    }

    // MARK: 5. 透明度 in 更多

    func testOpacityInMoreIsTheSliderOfTheReadingSettings() {
        executionTimeAllowance = 180
        launch(quickTranslation: true, extra: ["--jerreader-paper-comparison", "--jerreader-trace-opening"] + unmarkedPadSample)
        translateASentence()
        recordOpening("u5-opening-trace")
        let more = app.buttons["更多翻译操作"]
        XCTAssertTrue(more.waitForExistence(timeout: 5))
        more.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let slider = app.sliders.matching(NSPredicate(format: "label == %@", "透明度")).firstMatch
        let shown = slider.waitForExistence(timeout: 6)
        attach("window-more-menu")
        XCTAssertTrue(shown, "更多 starts with the transparency slider")
        let panel = element("window-opacity-popover")
        let card = element("translation-card-diagnostic")
        XCTAssertTrue(panel.exists && card.exists)
        XCTAssertFalse(settledFrame(of: card).intersects(panel.frame))
        let heldPanelFrame = panel.frame
        func percent(_ slider: XCUIElement) -> Int {
            Int(((slider.value as? String) ?? "").dropLast()) ?? -1
        }
        func dragToEnd(_ target: Int) {
            let value = percent(slider)
            XCTAssertTrue((0...100).contains(value))
            let width = slider.frame.width
            let inset: CGFloat = 18
            let x = inset + CGFloat(value) * (width - 2 * inset) / 100
            // A long drag can still land just outside the track. Continue
            // toward the screen edge, inside the window.
            let padding = min(40, max(0, min(slider.frame.minX,
                app.windows.firstMatch.frame.maxX - slider.frame.maxX) - 8))
            let end: CGFloat = target == 100 ? width + padding : -padding
            let origin = slider.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.5))
            origin.withOffset(CGVector(dx: x, dy: 0)).press(forDuration: 0.15,
                thenDragTo: origin.withOffset(CGVector(dx: end, dy: 0)), withVelocity: .slow, thenHoldForDuration: 0.2)
            let actual = percent(slider)
            if actual != target { attach("slider-expected-\(target)-actual-\(actual)") }
            XCTAssertEqual(actual, target)
        }
        // A stored opacity of 25% shows as 75% transparency.
        XCTAssertEqual(percent(slider), 75)
        dragToEnd(0)
        Thread.sleep(forTimeInterval: 0.6)
        let low = percent(slider)
        attach("paper-0")
        dragToEnd(100)
        Thread.sleep(forTimeInterval: 0.6)
        let high = percent(slider)
        XCTAssertEqual(heldPanelFrame, panel.frame)
        XCTAssertEqual(low, 0)
        XCTAssertEqual(high, 100)
        let chosen = slider.value as? String ?? ""
        attach("window-opacity-popover-max")
        XCTAssertTrue(element("window-opacity-popover-value").exists, "the popover's value text keeps its id")

        // Away from the popover: it closes, the window stays.
        tapScreen(at: CGPoint(x: 20, y: app.windows.firstMatch.frame.height * 0.9))
        waitUntilGone(slider, timeout: 5, "a tap outside puts the popover away")
        attach("window-opacity-after")

        // The reading settings' slider is the same setting.
        let readerSettings = app.buttons["阅读设置"]
        readerSettings.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        let settingsValue = element("reader-window-opacity-value")
        for _ in 0 ..< 6 where !settingsValue.exists || !settingsValue.isHittable { app.swipeUp() }
        XCTAssertTrue(settingsValue.exists, "阅读设置 has 透明度")
        XCTAssertEqual(settingsValue.label, chosen, "the two sliders are one setting")
        let restore = app.buttons["恢复默认"].firstMatch
        if restore.isHittable { restore.tap() }
        app.terminate()
    }

    private func dragPaper(_ slider: XCUIElement, from: Int, to: Int) throws {
        let width = slider.frame.width
        let track = width - 36
        let left = slider.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.5))
        let x = 18 + track * CGFloat(from) / 100
        let end: CGFloat = to == 0 ? -8 : to == 100 ? width + 8 : 18 + track * CGFloat(to) / 100
        left.withOffset(CGVector(dx: x, dy: 0)).press(forDuration: 0.25,
            thenDragTo: left.withOffset(CGVector(dx: end, dy: 0)), withVelocity: .slow, thenHoldForDuration: 0.25)
        let raw = try XCTUnwrap(slider.value as? String)
        let actual = try XCTUnwrap(Int(raw.dropLast()))
        print("PAPER from=\(from) target=\(to) read=\(actual) track=\(track)")
        XCTAssertEqual(actual, to)
    }

    func testPDFOpacityAndBlur() throws {
        executionTimeAllowance = 390
        try openPaperPDF()
        defer { app.terminate() }
        try checkPaperWindow("pdf")
    }

    func testComicOpacityAndBlur() throws {
        executionTimeAllowance = 390
        openPaperComic()
        defer { app.terminate() }
        try checkPaperWindow("comic")
    }

    private func openPaperPDF(theme: String? = nil) throws {
        try launchPaperPDF()
        if let theme { choosePaperTheme(theme) }
        tapPaperPDF()
    }

    private func launchPaperPDF(grid: Bool = false, words: Bool = false, immersive: Bool = false, pages: Int = 1) throws {
        let pdf = FileManager.default.temporaryDirectory.appendingPathComponent("opacity-\(UUID().uuidString).pdf")
        defer { try? FileManager.default.removeItem(at: pdf) }
        let page = CGRect(x: 0, y: 0, width: 595, height: 842)
        try UIGraphicsPDFRenderer(bounds: page).writePDF(to: pdf) { context in
            for number in 1...pages {
                context.beginPage()
                let line = words ? "朝から静かな雨が降り続く東京の公園"
                    : (grid ? "朝から静かな雨が降り続いていました。" : "朝から静かな雨が降っていました。")
                for y in stride(from: 24, through: 800, by: 36) {
                    (line as NSString).draw(at: CGPoint(x: 60, y: y), withAttributes: [
                        .font: UIFont.systemFont(ofSize: 26), .foregroundColor: UIColor.black
                    ])
                }
                if pages > 1 {
                    ("Page \(number)" as NSString).draw(at: CGPoint(x: 60, y: 810), withAttributes: nil)
                }
            }
        }
        openPaperFixture(["--jerreader-sample-book-ui-test", "-reader.edgeTapMode", "关", "--jerreader-sample-pdf-path=\(pdf.path)"], quickTranslation: !words, immersive: immersive)
        if !immersive { XCTAssertTrue(app.buttons["阅读设置"].waitForExistence(timeout: 60)) }
        Thread.sleep(forTimeInterval: 1.2)
    }

    private func tapPaperPDF() {
        attach("pdf-before")
        for y in [0.42, 0.44, 0.46, 0.48] {
            app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.42, dy: y)).tap()
            if mockTranslation.waitForExistence(timeout: 3) { break }
        }
    }

    private func openPaperComic(theme: String? = nil) {
        openPaperFixture(["--jerreader-screenshot-comic-ui-test", "--jerreader-comic-ui-test"])
        let strip = element("comic-webtoon-strip")
        XCTAssertTrue(strip.waitForExistence(timeout: 90))
        let page = strip.descendants(matching: .any).matching(identifier: "comic-page").firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 20))
        if let theme { choosePaperTheme(theme) }
        attach("comic-before")
        page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
    }

    private func choosePaperTheme(_ theme: String) {
        let label = theme == "sepia" ? "护眼" : theme == "dark" ? "深色" : "浅色"
        let settings = app.buttons["阅读设置"].firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let bar = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(bar.waitForExistence(timeout: 5))
        let choice = app.buttons[label + "背景"].firstMatch
        for _ in 0..<6 where !choice.isHittable { app.swipeUp() }
        XCTAssertTrue(choice.isHittable)
        choice.tap()
        bar.buttons["完成"].tap()
        waitUntilGone(bar, timeout: 6, "return to the sample")
        Thread.sleep(forTimeInterval: 1.2)
    }

    private func openPaperSample(_ kind: String, theme: String, reuseNovel: Bool = false) throws {
        switch kind {
        case "comic": openPaperComic(theme: theme)
        case "pdf": try openPaperPDF(theme: theme)
        default:
            if !reuseNovel { launch(quickTranslation: true) }
            choosePaperTheme(theme)
            translateASentence()
        }
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 30))
        let card = settledFrame(of: mockTranslation)
        let more = app.buttons["更多翻译操作"].firstMatch
        more.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let panel = element("window-opacity-popover")
        XCTAssertTrue(panel.waitForExistence(timeout: 5))
        XCTAssertFalse(settledFrame(of: panel).intersects(card))
        XCTAssertEqual(settledFrame(of: mockTranslation), card)
    }

    // Every format gets a genuine cold relaunch. For the slower EPUB fixture,
    // exercise the final theme change in the same reader after persistence is verified.
    func testPaperPreferenceAcrossThemesAndRelaunch() throws {
        try checkPaperRelaunch("novel", target: 50)
    }

    func testComicPaperPreferenceAcrossThemesAndRelaunch() throws {
        try checkPaperRelaunch("comic", target: 30)
    }

    func testPDFPaperPreferenceAcrossThemesAndRelaunch() throws {
        try checkPaperRelaunch("pdf", target: 20)
    }

    private func checkPaperRelaunch(_ kind: String, target: Int) throws {
        executionTimeAllowance = 660
        defer { app?.terminate() }
        for theme in ["light", "dark", "sepia"] {
            let reuse = kind == "novel" && theme == "sepia"
            if reuse {
                let panel = element("window-opacity-popover")
                let screen = app.windows.firstMatch.frame
                let y = panel.frame.midY > screen.midY ? screen.height * 0.16 : screen.height * 0.84
                tapScreen(at: CGPoint(x: 12, y: y))
                waitUntilGone(panel, timeout: 5, "close the opacity panel")
                let card = settledFrame(of: element("translation-card-diagnostic"))
                tapScreen(at: pointClear(of: card, edge: true))
                waitUntilGone(mockTranslation, timeout: 5, "close the translation before changing theme")
            } else if theme != "light" {
                app.terminate()
            }
            try openPaperSample(kind, theme: theme, reuseNovel: reuse)
            let slider = app.sliders["window-opacity-popover-slider"].firstMatch
            XCTAssertTrue(slider.waitForExistence(timeout: 5))
            if theme == "light" {
                let raw = try XCTUnwrap(slider.value as? String)
                try dragPaper(slider, from: try XCTUnwrap(Int(raw.dropLast())), to: target)
            }
            XCTAssertEqual(slider.value as? String, "\(target)%")
            attach("theme-\(kind)-\(theme)-\(target)")
            if theme == "sepia" {
                // Leave the default behind for the next run.
                try dragPaper(slider, from: target, to: 75)
            }
        }
    }

    private func openPaperFixture(_ arguments: [String], quickTranslation: Bool = true, immersive: Bool = false) {
        app = XCUIApplication()
        app.launchArguments = arguments + [
            "--jerreader-mock-translation-ui-test", "-reader.layoutMode", immersive ? "immersive" : "standard",
            "-translation.quickSentenceEnabled", quickTranslation ? "YES" : "NO", "-reader.window.outsideTap", "closeOnly",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"
        ]
        app.launch()
    }

    private func checkPaperWindow(_ kind: String) throws {
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 30))
        let bounds = settledFrame(of: mockTranslation)
        let slider = app.sliders.matching(identifier: "window-opacity-popover-slider").firstMatch
        let panel = element("window-opacity-popover")
        let more = app.buttons["更多翻译操作"].firstMatch
        func value() throws -> Int {
            let raw = try XCTUnwrap(slider.value as? String)
            return try XCTUnwrap(Int(raw.dropLast()))
        }
        func open() {
            more.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            XCTAssertTrue(slider.waitForExistence(timeout: 5))
            XCTAssertFalse(settledFrame(of: panel).intersects(bounds))
        }
        func close() {
            let screen = app.windows.firstMatch.frame
            let y = panel.frame.midY > screen.midY ? screen.height * 0.16 : screen.height * 0.84
            tapScreen(at: CGPoint(x: 12, y: y))
            waitUntilGone(slider, timeout: 5, "close only the opacity panel")
            XCTAssertTrue(mockTranslation.exists)
            XCTAssertEqual(settledFrame(of: mockTranslation), bounds)
        }
        attach(kind + "-original")
        open()
        attach(kind + "-initial")
        for target in [0, 50, 10, 75, 20, 85, 25, 100] {
            try dragPaper(slider, from: value(), to: target)
            let actual = try value()
            let name = "\(kind)-\(target)-read-\(actual)"
            attach(name + "-open")
            XCTAssertEqual(try value(), target)
            close()
            attach(name + "-closed")
            attach(name + "-repeat")
            open()
            XCTAssertEqual(try value(), target)
        }
        try dragPaper(slider, from: value(), to: 75)
        close()
        attach(kind + "-default-closed")
        checkPaperCorner(kind)
    }

    func testNovelOpacityAfterClosingAndReopeningThePanel() throws {
        executionTimeAllowance = 420
        launch(quickTranslation: true, extra: ["--jerreader-paper-comparison"])
        defer { app.terminate() }
        translateASentence()
        let original = try XCTUnwrap(progress())
        let slider = app.sliders.matching(identifier: "window-opacity-popover-slider").firstMatch
        let card = element("translation-card-diagnostic")
        let panel = element("window-opacity-popover")
        let bounds = settledFrame(of: card)
        func openPanel() {
            app.buttons["更多翻译操作"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            XCTAssertTrue(slider.waitForExistence(timeout: 5))
            XCTAssertFalse(settledFrame(of: panel).intersects(card.frame))
        }
        func value() throws -> Int {
            let raw = try XCTUnwrap(slider.value as? String)
            let percent = try XCTUnwrap(Int(raw.dropLast()))
            XCTAssertTrue((0...100).contains(percent))
            return percent
        }
        openPanel()
        attach("novel-initial")
        for target in [0, 50, 10, 75, 20, 85, 25, 100] {
            let start = try value()
            try dragPaper(slider, from: start, to: target)
            let actual = try value()
            let name = "novel-plain-\(target)-read-\(actual)"
            attach(name + "-open")
            XCTAssertEqual(try value(), actual)
            tapScreen(at: CGPoint(x: 20, y: app.windows.firstMatch.frame.height * 0.9))
            waitUntilGone(slider, timeout: 5, "dismiss only the opacity panel")
            XCTAssertTrue(mockTranslation.exists)
            XCTAssertEqual(settledFrame(of: card), bounds)
            attach(name + "-closed")
            attach(name + "-repeat")
            openPanel()
            XCTAssertEqual(try value(), actual)
        }
        try dragPaper(slider, from: value(), to: 75)
        tapScreen(at: CGPoint(x: 20, y: app.windows.firstMatch.frame.height * 0.9))
        waitUntilGone(slider, timeout: 5, "close at the default")
        app.buttons["关闭翻译"].firstMatch.tap()
        waitUntilGone(mockTranslation, timeout: 5, "dismiss translation")
        XCTAssertEqual(progress(), original)
    }

    // MARK: 6. The grabber

    func testFlingOnTheGrabberDismissesAndASlowDragOnlyMoves() {
        executionTimeAllowance = 180
        launch(quickTranslation: true)
        translateASentence()
        let handle = element("translation-card-drag-handle")
        XCTAssertTrue(handle.waitForExistence(timeout: 5), "the window has a grabber")
        let start = settledFrame(of: handle)

        // A short slow drag moves the window and keeps it.
        let from = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        from.press(forDuration: 0.2, thenDragTo: from.withOffset(CGVector(dx: 0, dy: 40)),
                   withVelocity: .slow, thenHoldForDuration: 0.2)
        Thread.sleep(forTimeInterval: 0.6)
        XCTAssertTrue(mockTranslation.exists, "a slow short drag must not close the window")
        let moved = settledFrame(of: element("translation-card-drag-handle"))
        XCTAssertNotEqual(moved.minY, start.minY, "a slow drag moves the window: \(start) -> \(moved)")
        attach("window-dragged")

        // A fast flick throws it away.
        let again = element("translation-card-drag-handle").coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        again.press(forDuration: 0.05, thenDragTo: again.withOffset(CGVector(dx: 0, dy: 120)),
                    withVelocity: XCUIGestureVelocity(rawValue: 2500), thenHoldForDuration: 0)
        waitUntilGone(mockTranslation, timeout: 5, "a fast flick dismisses the window")
        app.terminate()
    }

    /// This fixture draws only black text on a white page. Read the actual
    /// blue highlight beside the tapped stroke, independently of PDFKit ranges.
    private func hasBlueSelection(near point: CGPoint) throws -> Bool {
        let image = try XCTUnwrap(app.screenshot().image.cgImage)
        let x = CGFloat(image.width) * point.x / app.frame.width
        let y = CGFloat(image.height) * point.y / app.frame.height
        let patch = try XCTUnwrap(image.cropping(to: CGRect(x: x - 9, y: y - 9, width: 18, height: 18)))
        var pixels = [UInt8](repeating: 0, count: 18 * 18 * 4)
        try pixels.withUnsafeMutableBytes { bytes in
            let context = try XCTUnwrap(CGContext(
                data: bytes.baseAddress, width: 18, height: 18, bitsPerComponent: 8, bytesPerRow: 72,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
            ))
            context.draw(patch, in: CGRect(x: 0, y: 0, width: 18, height: 18))
        }
        return stride(from: 0, to: pixels.count, by: 4).contains { Int(pixels[$0 + 2]) - Int(pixels[$0]) > 32 }
    }

    func testPDFSentenceGrid() throws {
        executionTimeAllowance = 360
        try launchPaperPDF(grid: true)
        defer { app.terminate() }
        choosePaperTheme("light")
        let before = try XCTUnwrap(progress())
        attach("pdf-grid-before")
        let points = try textPointsOnPage(pdf: true)
        var missed = [Int]()
        // Exercise the first glyph both just after dismissing settings and
        // again after tapping the other eight positions. Both must succeed.
        let first = try XCTUnwrap(points.first)
        for (index, point) in (points + [first]).enumerated() {
            tapScreen(at: point)
            let title = "pdf-grid-\(index)"
            guard mockTranslation.waitForExistence(timeout: 8) else {
                attach(title + "-missing")
                print("PDF_GRID_MISSING \(index) point=\(point) progress=\(progress() ?? "?")")
                missed.append(index)
                continue
            }
            let text = settledFrame(of: mockTranslation)
            XCTAssertFalse(text.contains(point))
            attach(title)
            if try !hasBlueSelection(near: point) { missed.append(index) }
            app.buttons["关闭翻译"].firstMatch.tap()
            waitUntilGone(mockTranslation, timeout: 5, title)
            let after = try XCTUnwrap(progress())
            XCTAssertEqual(before, after)
            print("PDF_GRID \(index) point=\(point) text=\(text) before=\(before) after=\(after)")
        }
        attach("pdf-grid-after")
        XCTAssertTrue(missed.isEmpty, "Missing translation or wrong PDF line at grid positions \(missed)")
    }

    func testPDFTopLeftWithoutOpeningSettings() throws {
        executionTimeAllowance = 180
        try launchPaperPDF(grid: true)
        defer { app.terminate() }
        let before = try XCTUnwrap(progress())
        let points = try textPointsOnPage(pdf: true)
        let point = try XCTUnwrap(points.first)
        attach("pdf-immediate-before")
        for turn in 1...2 {
            tapScreen(at: point)
            let found = mockTranslation.waitForExistence(timeout: 8)
            attach("pdf-immediate-\(turn)")
            XCTAssertTrue(found, "No translation on tap \(turn) at \(point)")
            XCTAssertTrue(try hasBlueSelection(near: point))
            XCTAssertFalse(settledFrame(of: mockTranslation).contains(point))
            app.buttons["关闭翻译"].firstMatch.tap()
            waitUntilGone(mockTranslation, timeout: 5, "close after tap \(turn)")
            XCTAssertEqual(progress(), before)
            print("PDF_IMMEDIATE \(turn) point=\(point) progress=\(before)")
        }
    }

    func testPDFInitialGesturesKeepNativeSelectionAndZoom() throws {
        executionTimeAllowance = 240
        for gesture in ["double", "hold", "drag"] {
            try launchPaperPDF(grid: true)
            defer { app.terminate() }
            let point = try textPointsOnPage(pdf: true)[4]
            let origin = app.coordinate(withNormalizedOffset: .zero)
            let target = origin.withOffset(CGVector(dx: point.x, dy: point.y))
            attach("pdf-first-" + gesture + "-before")
            switch gesture {
            case "double":
                target.doubleTap()
            case "hold":
                target.press(forDuration: 1.2)
            default:
                target.press(forDuration: 0.06, thenDragTo: target.withOffset(CGVector(dx: 0, dy: -112)))
            }
            Thread.sleep(forTimeInterval: 1.2)
            attach("pdf-first-" + gesture + "-after")
            XCTAssertFalse(mockTranslation.exists)
            XCTAssertFalse(element("word-window").exists)
            XCTAssertFalse(app.buttons["关闭翻译"].firstMatch.exists)
        }
    }

    func testWordWindowLocationsInPDF() throws {
        executionTimeAllowance = 300
        try launchPaperPDF(words: true)
        defer { app.terminate() }
        choosePaperTheme("light")
        try checkWordLocations(pdf: true, indices: [2, 6])
    }

    func testWordWindowLocationsInEPUB() throws {
        executionTimeAllowance = 300
        launch(quickTranslation: false, extra: ["-reader.edgeTapMode", "关"])
        defer { app.terminate() }
        XCTAssertTrue(page.waitForExistence(timeout: 20))
        try checkWordLocations(pdf: false, indices: [0, 4, 8])
    }

    private func checkWordLocations(pdf: Bool, indices: [Int]) throws {
        let kind = pdf ? "pdf" : "epub"
        let prefix = "word-locations-" + kind
        let before = try XCTUnwrap(progress())
        attach(prefix + "-before")
        let points = try textPointsOnPage(pdf: pdf)
        let window = element("word-window")
        let detail = element("word-window-detail")
        for index in indices {
            let name = prefix + "-\(index)"
            let point = points[index]
            tapScreen(at: point)
            guard detail.waitForExistence(timeout: 12) else {
                attach(name + "-missing")
                XCTFail("Word did not finish loading at \(point)")
                return
            }
            let rect = settledFrame(of: window)
            let head = element("word-window-headword")
            let unknown = element("word-window-unknown")
            XCTAssertTrue(head.exists || unknown.exists)
            XCTAssertFalse(rect.contains(point))
            XCTAssertTrue(app.frame.insetBy(dx: -1, dy: -1).contains(rect))
            XCTAssertFalse(mockTranslation.exists || lookupPanel.exists)
            attach(name)
            print("WORD_LOCATION \(name) tap=\(point) card=\(rect) progress=\(before)")
            if index == indices.first {
                element("word-window-more").tap()
                let slider = element("window-opacity-popover-slider")
                XCTAssertTrue(slider.waitForExistence(timeout: 5))
                let panel = settledFrame(of: element("window-opacity-popover"))
                attach(name + "-more")
                XCTAssertFalse(panel.intersects(rect), "More must leave the word readable")
                XCTAssertTrue(app.frame.contains(panel))
                XCTAssertFalse(app.keyboards.firstMatch.exists, "More must not start keyboard input")
                let adjusted = settledFrame(of: window)
                attach(name + "-adjust")
                XCTAssertFalse(adjusted.intersects(panel))
                XCTAssertFalse(adjusted.contains(point))
                let screen = app.frame
                tapScreen(at: CGPoint(x: 12, y: screen.height * (panel.midY > screen.midY ? 0.16 : 0.84)))
                waitUntilGone(slider, timeout: 5, "dismiss only word adjustments")
                XCTAssertEqual(settledFrame(of: window), rect)
            }
            if index == indices.last {
                detail.tap()
                XCTAssertTrue(lookupPanel.waitForExistence(timeout: 10))
                XCTAssertFalse(window.exists)
                attach(name + "-detail")
                lookupPanel.buttons["关闭"].tap()
                waitUntilGone(lookupPanel, timeout: 6, "return from word details")
            } else {
                element("word-window-close").tap()
                waitUntilGone(window, timeout: 5, name)
            }
            XCTAssertEqual(progress(), before)
            attach(name + "-returned")
        }
    }

    func testHorizontalSentenceGrid() throws {
        try checkSentenceGrid(vertical: false)
    }

    func testVerticalSentenceGrid() throws {
        try checkSentenceGrid(vertical: true)
    }

    /// Locate ink on the rendered page. A fixed tap at a screen percentage can
    /// fall between lines, especially after changing the writing direction.
    private func textPointsOnPage(pdf: Bool = false) throws -> [CGPoint] {
        let image = try XCTUnwrap(app.screenshot().image.cgImage)
        let width = Int(app.frame.width)
        let height = Int(app.frame.height)
        let bounds = pdf
            ? app.frame.insetBy(dx: 26, dy: app.frame.height * 0.19).integral
            : app.frame.insetBy(dx: 26, dy: 140).intersection(page.frame).integral
        XCTAssertGreaterThan(bounds.width, 150)
        XCTAssertGreaterThan(bounds.height, 250)
        var gray = [UInt8](repeating: 0, count: width * height)
        try gray.withUnsafeMutableBytes { bytes in
            let context = try XCTUnwrap(CGContext(
                data: bytes.baseAddress, width: width, height: height, bitsPerComponent: 8,
                bytesPerRow: width, space: CGColorSpaceCreateDeviceGray(),
                bitmapInfo: CGImageAlphaInfo.none.rawValue
            ))
            context.draw(image, in: app.frame)
        }
        var points: [CGPoint] = []
        for y in [bounds.minY, bounds.midY, bounds.maxY] {
            for x in [bounds.minX, bounds.midX, bounds.maxX] {
                var closest: CGPoint?
                var distance = CGFloat.infinity
                for row in max(Int(bounds.minY), Int(y)-90)...min(Int(bounds.maxY), Int(y)+90) {
                    for col in max(Int(bounds.minX), Int(x)-70)...min(Int(bounds.maxX), Int(x)+70) {
                        let i = row * width + col
                        let contrast = abs(Int(gray[i]) - Int(gray[i + 3])) + abs(Int(gray[i]) - Int(gray[i + 3 * width]))
                        guard gray[i] < 150, contrast > 155 else { continue }
                        let p = CGPoint(x: col, y: row)
                        let offset = hypot(p.x - x, p.y - y)
                        if offset < distance { closest = p; distance = offset }
                    }
                }
                points.append(try XCTUnwrap(closest, "No text near (\(x), \(y))"))
            }
        }
        return points
    }

    private func checkSentenceGrid(vertical: Bool) throws {
        executionTimeAllowance = 420
        launch(quickTranslation: true, vertical: vertical, extra: ["-reader.edgeTapMode", "关"])
        defer { app.terminate() }
        XCTAssertTrue(page.waitForExistence(timeout: 20))
        let mode = vertical ? "v" : "h"
        let initial = try XCTUnwrap(progress())
        attach("tap-grid-\(mode)-before")
        let points = try textPointsOnPage()
        let card = element("translation-card-diagnostic")
        let original = element("translation-source-diagnostic")
        var issues = [String]()
        for (index, point) in points.enumerated() {
            let label = "tap-grid-\(mode)-\(index)"
            tapScreen(at: point)
            guard mockTranslation.waitForExistence(timeout: 10) else {
                attach(label + "-miss")
                issues.append("\(label) no translated text at \(point)")
                XCTAssertEqual(progress(), initial, label)
                if app.buttons["关闭翻译"].firstMatch.exists { break }
                continue
            }
            XCTAssertTrue(card.waitForExistence(timeout: 5))
            XCTAssertTrue(original.waitForExistence(timeout: 5))
            let frame = settledFrame(of: card)
            let selection = original.frame
            attach(label)
            print("GRID \(label) point=\(point) selection=\(selection) card=\(frame) progress=\(initial)")
            if !selection.insetBy(dx: -1, dy: -1).contains(point) { issues.append(label + " missed source") }
            if !frame.intersection(selection).isEmpty { issues.append(label + " covered source") }
            if !app.frame.insetBy(dx: -1, dy: -1).contains(frame) { issues.append(label + " outside screen") }
            app.buttons["关闭翻译"].firstMatch.tap()
            waitUntilGone(mockTranslation, timeout: 5, label + " translated text")
            XCTAssertFalse(app.buttons["关闭翻译"].firstMatch.exists, label)
            XCTAssertFalse(card.exists, label + " card marker")
            XCTAssertFalse(original.exists, label + " source marker")
            let after = try XCTUnwrap(progress())
            XCTAssertEqual(after, initial, label)
            print("GRID_CLOSED \(label) progress=\(after)")
        }
        attach("tap-grid-\(mode)-after")
        XCTAssertTrue(issues.isEmpty, issues.joined(separator: ", "))
    }

    func testTranslationWindowCloseButtonHasA44PointHitArea() {
        executionTimeAllowance = 180
        launch(quickTranslation: true)
        translateASentence()
        let close = app.buttons["关闭翻译"]
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        _ = settledFrame(of: close)
        XCTAssertGreaterThanOrEqual(close.frame.width, 43.5, "关闭翻译 hit width \(close.frame)")
        XCTAssertGreaterThanOrEqual(close.frame.height, 43.5, "关闭翻译 hit height \(close.frame)")
        close.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.5)).tap()
        waitUntilGone(mockTranslation, timeout: 5, "a touch at the edge of 关闭's hit area closes the window")
        app.terminate()
    }
}
