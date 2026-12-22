import UIKit
import XCTest

/// 2.10.0 (docs/SPEC_2.10.0.md 3.4): the tab bar is fixed and equal on all
/// three tabs, with no 继续阅读 bar over it and no shrinking while the shelf
/// scrolls. The selection block's spring is the system's; these tests keep
/// frames of the switching and of a slow drag along the bar so the motion can
/// be looked at (`motion-*` attachments), and note when each step starts in
/// `/tmp/r2-i1-marks.txt` so frames grabbed from the host with
/// `simctl io screenshot` can be lined up with them.
@MainActor
final class JerreaderTabBarMotionUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    override func tearDown() async throws {
        XCUIDevice.shared.appearance = .light
    }

    // MARK: Equal and fixed

    func testTabBarIsTheSameOnEveryTabAndDoesNotCollapse() {
        executionTimeAllowance = 300
        launchShelfAfterReading()
        let bar = app.tabBars.firstMatch
        XCTAssertTrue(bar.waitForExistence(timeout: 10))
        Thread.sleep(forTimeInterval: 1.0)
        let shelf = bar.frame
        XCTAssertFalse(
            app.descendants(matching: .any).matching(identifier: "library-continue-accessory").firstMatch.exists,
            "no 继续阅读 bar over the tab bar"
        )
        attach("motion-shelf")

        // Scrolling the shelf down does not shrink the bar (it used to).
        for _ in 0 ..< 3 { app.swipeUp() }
        Thread.sleep(forTimeInterval: 0.8)
        XCTAssertEqual(app.tabBars.firstMatch.frame.width, shelf.width, accuracy: 0.5, "the shelf scrolled: bar width")
        XCTAssertEqual(app.tabBars.firstMatch.frame.height, shelf.height, accuracy: 0.5, "the shelf scrolled: bar height")
        XCTAssertTrue(app.tabBars.buttons["学习"].exists, "all three tabs stay while the shelf scrolls")
        XCTAssertTrue(app.tabBars.buttons["设置"].exists)
        attach("motion-shelf-scrolled")

        for title in ["学习", "设置", "书架"] {
            app.tabBars.buttons[title].tap()
            Thread.sleep(forTimeInterval: 1.2)
            let frame = app.tabBars.firstMatch.frame
            XCTAssertEqual(frame.width, shelf.width, accuracy: 0.5, "\(title): bar width")
            XCTAssertEqual(frame.height, shelf.height, accuracy: 0.5, "\(title): bar height")
            XCTAssertEqual(frame.minY, shelf.minY, accuracy: 0.5, "\(title): bar position")
            attach("motion-tab-\(title)")
        }
        app.terminate()
    }

    // MARK: Frames

    /// Switching tabs, one tap each, with a burst of frames after every tap;
    /// then a slow drag along the bar from one end to the other and back, with
    /// a held pause in the middle and at each end for the host frames.
    func testTabSwitchingAndDragFrames() {
        executionTimeAllowance = 400
        launchShelfAfterReading()
        let bar = app.tabBars.firstMatch
        XCTAssertTrue(bar.waitForExistence(timeout: 10))
        Thread.sleep(forTimeInterval: 1.0)
        mark("start")

        // Tab to tab, as a thumb would go.
        let order = ["学习", "设置", "书架", "设置", "学习", "书架"]
        for (index, title) in order.enumerated() {
            mark("tap-\(index)-\(title)")
            app.tabBars.buttons[title].tap()
            for frame in 0 ..< 4 {
                attachQuick("motion-switch-\(index)-\(title)-\(frame)")
            }
            Thread.sleep(forTimeInterval: 0.8)
        }

        // The drag: press on the selected tab and move slowly to the far end.
        let frame = app.tabBars.firstMatch.frame
        let y = frame.midY
        let window = app.windows.firstMatch
        func point(_ x: CGFloat) -> XCUICoordinate {
            window.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: x, dy: y))
        }
        let left = frame.minX + frame.width * 0.17
        let middle = frame.midX
        let right = frame.maxX - frame.width * 0.17
        mark("drag-right")
        point(left).press(forDuration: 0.4, thenDragTo: point(right), withVelocity: .slow, thenHoldForDuration: 1.5)
        attach("motion-drag-right-end")
        mark("drag-middle")
        point(right).press(forDuration: 0.4, thenDragTo: point(middle), withVelocity: .slow, thenHoldForDuration: 1.5)
        attach("motion-drag-middle-end")
        mark("drag-left")
        point(middle).press(forDuration: 0.4, thenDragTo: point(left), withVelocity: .slow, thenHoldForDuration: 1.5)
        attach("motion-drag-left-end")
        // A plain press and hold on a tab that is not selected.
        mark("hold-middle")
        point(middle).press(forDuration: 2.0)
        attach("motion-hold-end")
        mark("end")
        app.terminate()
    }

    // MARK: Helpers

    private func launchShelfAfterReading() {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        let close = app.buttons["关闭阅读器"]
        XCTAssertTrue(close.waitForExistence(timeout: 60), "The sample book must open")
        close.tap()
        let hero = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "继续阅读，")).firstMatch
        XCTAssertTrue(hero.waitForExistence(timeout: 10), "the shelf shows the book just read")
    }

    private func mark(_ text: String) {
        let line = String(format: "%.3f %@\n", Date().timeIntervalSince1970, text)
        let url = URL(fileURLWithPath: "/tmp/r2-i1-marks.txt")
        if let handle = try? FileHandle(forWritingTo: url) {
            handle.seekToEndOfFile()
            handle.write(Data(line.utf8))
            try? handle.close()
        } else {
            try? line.write(to: url, atomically: false, encoding: .utf8)
        }
    }

    private func attach(_ name: String) {
        Thread.sleep(forTimeInterval: 0.4)
        attachQuick(name)
    }

    private func attachQuick(_ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
