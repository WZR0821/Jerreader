import XCTest

/// 2.6.0 截图成册 → 竖向条漫: four phone screenshots the app draws for the
/// test (`--jerreader-screenshot-comic-ui-test`) are made into a vertical
/// comic through the same writer the import sheet uses, and opened. Every
/// balloon reads as テストです (`--jerreader-comic-ui-test`) and the Mock
/// translates it, so the run needs neither Live Text nor a network.
@MainActor
final class JerreaderScreenshotComicUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = false
    }

    func testWriteFailureKeepsTheEditedBatch() {
        executionTimeAllowance = 120
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty", "--jerreader-missing-screenshot",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"
        ]
        app.launch()
        func element(_ id: String) -> XCUIElement {
            app.descendants(matching: .any).matching(identifier: id).firstMatch
        }
        let summary = element("screenshot-import-summary")
        let confirm = element("screenshot-import-confirm")
        XCTAssertTrue(summary.waitForExistence(timeout: 25))
        func order() -> [String] {
            (summary.value as? String ?? "").components(separatedBy: ",")
        }
        let before = order()
        XCTAssertEqual(before.count, 4)
        let first = element("screenshot-cell-1")
        let next = element("screenshot-cell-2")
        // Give the system drag enough travel after the lift and a stationary
        // target before release. The numbered cells change identity on a move.
        let center = CGVector(dx: 0.5, dy: 0.42)
        first.coordinate(withNormalizedOffset: center).press(
            forDuration: 1.3, thenDragTo: next.coordinate(withNormalizedOffset: center),
            withVelocity: XCUIGestureVelocity(rawValue: 105), thenHoldForDuration: 1.0
        )
        var swapped = before
        swapped.swapAt(0, 1)
        let reordered = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "value == %@", swapped.joined(separator: ",")), object: summary
        )
        XCTAssertEqual(XCTWaiter.wait(for: [reordered], timeout: 5), .completed,
                       "the grid must release its drag highlight after swapping, got \(order())")
        let edited = order()
        XCTAssertEqual(edited, swapped)
        XCTAssertEqual(edited.sorted(), before.sorted())
        XCTAssertTrue(confirm.isEnabled)
        attach("u6-reordered")
        confirm.tap()
        let alert = app.alerts["截图成册"]
        XCTAssertTrue(alert.waitForExistence(timeout: 15))
        attach("u6-write-failed")
        alert.buttons["好"].tap()
        XCTAssertTrue(summary.waitForExistence(timeout: 5))
        XCTAssertEqual(order(), edited)
        XCTAssertTrue(confirm.isEnabled)
        attach("u6-kept-order")
        next.tap()
        XCTAssertNotEqual(order(), edited, "The returned review grid must still be editable")
        element("screenshot-import-cancel").tap()
    }

    func testScreenshotsOpenAsAStripThatScrollsAndAnswersTaps() {
        executionTimeAllowance = 240
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-screenshot-comic-ui-test", "--jerreader-comic-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-reader.layoutMode", "standard",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()

        // The new comic opens as a strip, on its first page.
        let strip = app.descendants(matching: .any).matching(identifier: "comic-webtoon-strip").firstMatch
        XCTAssertTrue(strip.waitForExistence(timeout: 90), "the screenshots open as 竖向条漫")
        let firstValue = strip.value as? String ?? ""
        XCTAssertTrue(firstValue.hasPrefix("第 1 / "), "the strip starts on its first page, read \(firstValue)")
        attach("screenshot-comic-strip")

        // A tap on the balloon of the first screenshot reads it and opens the card.
        let page = strip.descendants(matching: .any).matching(identifier: "comic-page").firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 20), "the strip's pages are comic pages")
        page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let translation = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
        XCTAssertTrue(translation.waitForExistence(timeout: 30), "a tap on a balloon opens the card")
        // 2.6.0: the original is folded under 原文 in the card's header.
        let toggle = app.descendants(matching: .any).matching(identifier: "translation-card-source-toggle").firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 10), "the card offers 原文")
        toggle.tap()
        let source = app.descendants(matching: .any).matching(identifier: "translation-card-source-section").firstMatch
        XCTAssertTrue(source.waitForExistence(timeout: 10), "原文 opens the original")
        let reading = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "テストです")).firstMatch
        XCTAssertTrue(reading.waitForExistence(timeout: 10), "the card shows what the balloon reads")
        let revise = app.descendants(matching: .any).matching(identifier: "translation-card-source-revise").firstMatch
        XCTAssertTrue(revise.exists, "原文 offers 修订")
        attach("screenshot-comic-card")

        // The expanded card can cover the lower end of the strip.
        // Start above the card, in the visible part of the first balloon.
        let start = page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.4))
        XCTAssertTrue(strip.frame.contains(start.screenPoint))
        XCTAssertLessThan(start.screenPoint.y, toggle.frame.minY)
        let finish = strip.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.12))
        XCTAssertGreaterThan(start.screenPoint.y - finish.screenPoint.y, 40)
        start.press(forDuration: 0.05, thenDragTo: finish, withVelocity: .fast, thenHoldForDuration: 0.05)
        attach("screenshot-comic-after-drag-gesture")
        XCTAssertTrue(waitGone(source, timeout: 10), "the card closes once the strip scrolls")
        attach("screenshot-comic-after-first-drag")
        drag(strip, from: 0.9, to: 0.1)
        drag(strip, from: 0.9, to: 0.1)
        let moved = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value != %@", firstValue), object: strip)
        XCTAssertEqual(XCTWaiter.wait(for: [moved], timeout: 10), .completed, "the page read follows the scroll")
        attach("screenshot-comic-strip-scrolled")
        app.terminate()
    }

    /// 2.10.0 R2 (SPEC 2.4, R1 遗留 7): with a window open, a tap outside it only
    /// closes it on a comic as well: the strip does not move, no second window
    /// opens, and the tap does not reach the balloon under it. (PDF has no
    /// drawn fixture; its rule is the same pure function, covered by
    /// ReaderWindowInteractionTests.)
    func testATapAwayFromTheComicWindowOnlyClosesIt() {
        executionTimeAllowance = 200
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-screenshot-comic-ui-test", "--jerreader-comic-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-reader.layoutMode", "standard", "-reader.window.outsideTap", "closeOnly",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        let strip = app.descendants(matching: .any).matching(identifier: "comic-webtoon-strip").firstMatch
        XCTAssertTrue(strip.waitForExistence(timeout: 90), "the screenshots open as 竖向条漫")
        let page = strip.descendants(matching: .any).matching(identifier: "comic-page").firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 20))
        page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let translation = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
        XCTAssertTrue(translation.waitForExistence(timeout: 30), "a tap on a balloon opens the window")
        Thread.sleep(forTimeInterval: 1.0)
        let before = strip.value as? String ?? ""
        // Tap the visible balloon above the translation, not the bottom
        // toolbar. If this event leaks through it will reopen the card.
        let outside = page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.4))
        let header = app.descendants(matching: .any).matching(identifier: "translation-card-source-toggle").firstMatch
        XCTAssertTrue(header.waitForExistence(timeout: 5))
        XCTAssertTrue(strip.frame.contains(outside.screenPoint))
        XCTAssertLessThan(outside.screenPoint.y, header.frame.minY)
        attach("screenshot-comic-before-outside-tap")
        outside.tap()
        attach("screenshot-comic-after-tap-gesture")

        XCTAssertTrue(waitGone(translation, timeout: 6), "a tap outside closes the window")
        Thread.sleep(forTimeInterval: 1.5)
        XCTAssertFalse(translation.exists, "the same tap must not open another window")
        XCTAssertEqual(strip.value as? String ?? "", before, "the strip did not move")
        attach("screenshot-comic-after-outside-tap")
        app.terminate()
    }

    /// A quick finger drag up the strip, from and to fractions of its height.
    private func drag(_ strip: XCUIElement, from start: CGFloat, to end: CGFloat) {
        let from = strip.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: start))
        let to = strip.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: end))
        from.press(forDuration: 0.05, thenDragTo: to, withVelocity: .fast, thenHoldForDuration: 0.05)
    }

    private func waitGone(_ element: XCUIElement, timeout: TimeInterval) -> Bool {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        return XCTWaiter.wait(for: [gone], timeout: timeout) == .completed
    }

    private func attach(_ name: String) {
        Thread.sleep(forTimeInterval: 0.6)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
