import UIKit
import XCTest

@MainActor
final class U0ProbeUITests: XCTestCase {
    private func launch(_ flags: [String] = []) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--jerreader-u0", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"] + flags
        app.launch()
        XCTAssertTrue(app.buttons["probe-tab-0"].waitForExistence(timeout: 20))
        return app
    }

    private func save(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testColumnsLensAndReveal() {
        let app = launch(["--jerreader-u0-inspect"])
        defer { app.terminate() }
        XCTAssertEqual(app.staticTexts["probe-glass"].label, "系统玻璃")
        XCTAssertTrue(app.buttons["词句本"].isSelected)
        save("ios-glass")
        app.buttons["切换主题"].tap()
        for i in 0...6 {
            Thread.sleep(forTimeInterval: 0.18)
            save("ios-reveal-\(i)")
        }
        Thread.sleep(forTimeInterval: 3)
        save("ios-dark")
    }

    func testRevealAtNormalSpeed() {
        let app = launch()
        defer { app.terminate() }
        let book = app.buttons["切换主题"]
        for turn in 0..<2 {
            book.tap()
            Thread.sleep(forTimeInterval: 1.4)
            let result = app.staticTexts["probe-glass"].value as? String ?? ""
            let record = XCTAttachment(string: result)
            record.name = "iris-turn-\(turn)"
            record.lifetime = .keepAlways
            add(record)
            print("U0 radius " + result)
            XCTAssertTrue(result.contains("duration=0.88"))
        }
        save("ios-reveal-return")
        XCTAssertTrue(app.buttons["词句本"].isSelected)
    }

    func testLegacyAndKeyboard() {
        let app = launch(["--jerreader-force-legacy"])
        defer { app.terminate() }
        XCTAssertEqual(app.staticTexts["probe-glass"].label, "旧系统材质")
        save("ios-legacy")
        app.textFields.firstMatch.tap()
        XCTAssertTrue(app.buttons["probe-tab-1"].waitForNonExistence(timeout: 3))
        save("ios-keyboard")
        XCTAssertTrue(app.keyboards.firstMatch.exists)
    }

    func testDockAndShelf() throws {
        let app = launch()
        defer { app.terminate() }
        XCTAssertEqual(app.tabBars.count, 0)
        for (i, name) in ["书架", "学习", "设置"].enumerated() {
            let button = app.buttons["probe-tab-\(i)"]
            XCTAssertEqual(button.label, name)
            XCTAssertTrue((button.value as? String)?.contains("第 \(i+1) 项") == true)
        }
        app.buttons["probe-tab-1"].tap()
        let area = app.scrollViews.firstMatch
        XCTAssertTrue(area.waitForExistence(timeout: 5))
        area.swipeUp(velocity: .slow)
        Thread.sleep(forTimeInterval: 1)
        let row = try XCTUnwrap(area.staticTexts.allElementsBoundByIndex.first { $0.isHittable && $0.frame.minY > 100 })
        let title = row.label
        let y = row.frame.minY
        save("ios-scroll-before")
        app.buttons["probe-tab-2"].tap()
        let shelf = app.descendants(matching: .any)["probe-shelf"].firstMatch
        XCTAssertTrue(shelf.waitForExistence(timeout: 5))
        save("ios-spines")
        let start = shelf.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 54, dy: 70))
        start.tap()
        let result = app.staticTexts["probe-result"]
        XCTAssertEqual(result.label, "draw:1")
        save("ios-cover")
        start.tap()
        XCTAssertEqual(result.label, "open:1")
        start.press(forDuration: 0.7)
        save("ios-menu")
        XCTAssertTrue(app.buttons["打开"].waitForExistence(timeout: 4))
        app.buttons["打开"].tap()
        app.buttons["probe-tab-1"].tap()
        XCTAssertTrue(area.staticTexts[title].waitForExistence(timeout: 4))
        XCTAssertEqual(area.staticTexts[title].frame.minY, y, accuracy: 2)
        save("ios-scroll-after")
    }

    func testDockLargeContent() {
        let app = launch(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        defer { app.terminate() }
        app.buttons["probe-tab-1"].press(forDuration: 1.5)
        save("ios-large-dock")
    }
}
