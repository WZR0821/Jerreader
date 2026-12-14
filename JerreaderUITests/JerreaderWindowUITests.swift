import XCTest

/// 2.10.0 (docs/SPEC_2.10.0.md 2.3, 2.4): the reading window in one place.
/// A tapped word opens the word card window and not the whole panel; 详细
/// opens the panel; a tap outside an open window only closes it; a long press
/// opens the window directly with 划线 and 拷贝; the window's own text still
/// selects part of itself; 窗口不透明度 sits in 更多; the grabber flings the
/// window away; 关闭 has a 44 point hit area.
///
/// Every test reads the sample text (an original Japanese passage the app
/// writes in Debug builds) with the Mock translation; no book text is kept
/// here. Each test stays under the runner's three-minute cap.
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
        launch(quickTranslation: false, extra: ["--jerreader-mock-learning-ai", "--jerreader-homograph-ui-test"])
        tapWord()
        XCTAssertTrue(element("word-window-detail").waitForExistence(timeout: 10), "the dictionary answers first")
        XCTAssertTrue(element("word-window-sense").waitForExistence(timeout: 12), "the sense follows about a second later")
        XCTAssertTrue(element("word-window-sense").label.hasPrefix("本句里："), "the row says what it is")
        XCTAssertTrue(element("word-window-homograph").exists, "the 中日同形异义 mark")
        attach("reader-window-word__s02-sense__ios")
        attach("reader-window-word__s03-homograph__ios")
    }

    /// In 安静 the window asks nothing and shows no sense row.
    func testTheWordWindowAsksNothingInQuiet() {
        executionTimeAllowance = 150
        launch(quickTranslation: false, extra: ["--jerreader-mock-learning-ai", "-learning.proactivity", "quiet"])
        tapWord()
        XCTAssertTrue(element("word-window-detail").waitForExistence(timeout: 10))
        Thread.sleep(forTimeInterval: 3.5)
        XCTAssertFalse(element("word-window-sense").exists, "no request, no row")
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
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    // MARK: Opening windows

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
        launch(quickTranslation: false)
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
        launch(quickTranslation: false)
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
        let from = mockTranslation.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8))
        let to = mockTranslation.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1))
        from.press(forDuration: 0.05, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.3)
        Thread.sleep(forTimeInterval: 0.8)
        XCTAssertTrue(mockTranslation.exists, "the window stays open while its text scrolls")
        attach("ios-vertical-long-translation-scrolled")
        app.terminate()
    }

    // MARK: 3. Long press

    func testLongPressOpensTheWindowAtOnceWithHighlightAndCopyRow() {
        executionTimeAllowance = 180
        launch(quickTranslation: true)
        longPressASentence()
        XCTAssertTrue(element("translation-window-actions").waitForExistence(timeout: 5), "the action row")
        let highlight = element("translation-window-highlight")
        let copy = element("translation-window-copy")
        XCTAssertTrue(highlight.exists, "划线 is in the window's action row")
        XCTAssertTrue(copy.exists, "拷贝 is in the window's action row")
        attach("long-press-window-actions")
        // The system's own edit menu does not show over the window.
        let systemCopy = app.menuItems.matching(NSPredicate(format: "label IN %@", ["拷贝", "Copy", "复制"]))
        XCTAssertEqual(systemCopy.count, 0, "the system edit menu showed beside the window")

        highlight.tap()
        let done = element("translation-window-highlight")
        XCTAssertTrue(
            NSPredicate(format: "label CONTAINS %@", "已划线").evaluate(with: done),
            "划线 turns into 已划线: \(done.label)"
        )
        app.terminate()
    }

    // MARK: 4. The window's own text selects part of itself

    // testCardTextSelectsPartOfItself in JerreaderSelectionUITests holds the
    // translation window's long press; the word window's is above.

    // MARK: 5. Opacity in 更多

    func testOpacityInMoreIsTheSliderOfTheReadingSettings() {
        executionTimeAllowance = 180
        launch(quickTranslation: true)
        translateASentence()
        let more = app.buttons["更多翻译操作"]
        XCTAssertTrue(more.waitForExistence(timeout: 5))
        more.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let item = app.buttons["窗口不透明度…"].firstMatch
        XCTAssertTrue(item.waitForExistence(timeout: 3), "更多 offers 窗口不透明度…")
        attach("window-more-menu")
        item.tap()
        let slider = app.sliders.matching(NSPredicate(format: "label == %@", "窗口不透明度")).firstMatch
        let shown = slider.waitForExistence(timeout: 6)
        attach("window-opacity-popover-opened")
        XCTAssertTrue(shown, "窗口不透明度… shows its slider")
        func percent(_ slider: XCUIElement) -> Int {
            Int(((slider.value as? String) ?? "").dropLast()) ?? -1
        }
        // The setting outlives a run, so go to the thin end first, then to the
        // opaque end. The accessibility adjust moves in coarse steps and may
        // stop short of an end; what counts is that the value follows it.
        slider.adjust(toNormalizedSliderPosition: 0.0)
        Thread.sleep(forTimeInterval: 0.6)
        let low = percent(slider)
        for label in ["关", "轻", "中", "强"] {
            app.buttons[label].firstMatch.tap()
            XCTAssertEqual(percent(slider), low, "Blur must not change opacity")
        }
        attach("window-opacity-blurred")
        app.buttons["重置"].firstMatch.tap()
        slider.adjust(toNormalizedSliderPosition: 1.0)
        Thread.sleep(forTimeInterval: 0.6)
        let high = percent(slider)
        XCTAssertGreaterThanOrEqual(high - low, 30, "moving the slider changes the value: \(low)% -> \(high)%")
        let after = slider.value as? String
        attach("window-opacity-popover-max")
        let chosen = after ?? ""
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
        XCTAssertTrue(settingsValue.exists, "阅读设置 has 窗口不透明度")
        XCTAssertEqual(settingsValue.label, chosen, "the two sliders are one setting")
        app.terminate()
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
