import UIKit
import XCTest

/// 2.10.0 R2: the iOS pictures the Android pages are lined up against
/// (SPEC_2.10.0 3.4-3.8, 7.2). Nothing here asserts how a page looks; each test
/// walks pages and keeps each frame as an attachment named by the audit
/// checklist: `<page id>__<state slug>__ios`, with `-dark` after the slug for the
/// dark frame (prework/audit/checklist.json). Light frames take every state the
/// fixtures reach; dark frames only `default`. Run on the 430x932 pt simulator.
///
/// A step that cannot find its control does not fail the test: the picture is
/// skipped and the miss is attached as `shot-misses`, so one moved button does
/// not cost the other 30 frames of the run.
@MainActor
final class JerreaderParityShotsUITests: XCTestCase {
    private var app: XCUIApplication!
    private var dark = false
    private var misses: [String] = []
    private var taken = 0

    override func setUp() async throws {
        continueAfterFailure = true
        misses = []
        taken = 0
    }

    override func tearDown() async throws {
        let note = "frames \(taken); misses \(misses.count)\n" + misses.joined(separator: "\n")
        let attachment = XCTAttachment(string: note)
        attachment.name = "shot-misses"
        attachment.lifetime = .keepAlways
        add(attachment)
        XCTAssertTrue(misses.isEmpty, note)
        print("PARITY-SHOTS " + note.replacingOccurrences(of: "\n", with: " | "))
        XCUIDevice.shared.appearance = .light
    }

    private func setAppearance(dark: Bool) {
        self.dark = dark
        XCUIDevice.shared.appearance = dark ? .dark : .light
    }

    // U1. All pages use the app's navigation stacks. The two blank plates
    // use the same background view with the foreground removed for sampling.
    private func shelfLaunch(_ raw: String = "ocean", width: Int? = nil,
                             history: Bool = true, empty: Bool = false, large: Bool = false, manyResults: Bool = false,
                             motionFixture: [String] = [], mutableTheme: Bool = false) {
        app?.terminate()
        app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "-AppleLanguages", "(zh-Hans)",
            "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
            "-appearance.backdrop-glow", "YES",
            "-learning.disableHistory", history ? "NO" : "YES"]
        // NSArgumentDomain wins over AppStorage. Pin the colour only in
        // screenshot fixtures, never in a test that changes this preference.
        if !mutableTheme { app.launchArguments += ["-appearance.theme-color", raw] }
        if manyResults { app.launchArguments.append("--jerreader-search-rows") }
        if dark { app.launchArguments.append("--jerreader-learning-ui-dark") }
        app.launchArguments += motionFixture
        if empty { app.launchArguments.append("--jerreader-learning-ui-empty") }
        else { app.launchArguments += ["--jerreader-store-many", "--jerreader-learning-locations"] }
        if large { app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"] }
        if let width { app.launchArguments += ["--jerreader-home-pane", String(width)] }
        app.launch()
        let anchor = empty ? element("home-primary") : element("home-title")
        XCTAssertTrue(anchor.waitForExistence(timeout: 20))
    }

    func testHomeLastOfSixAndReducedMotion() {
        executionTimeAllowance = 220
        defer { app.terminate() }
        let names = ["银河铁道之夜", "山月记", "坊っちゃん", "风之又三郎", "雪国", "浮云"]
        for reduced in [false, true] {
            shelfLaunch(motionFixture: ["--jerreader-store-300"] + (reduced ? ["--jerreader-store-reduced"] : []))
            XCTAssertEqual(element("全部小说").label, "小说，300 本")
            let buttons = names.map { name in
                app.buttons.matching(NSPredicate(format: "label == %@", name + "，还没读")).firstMatch
            }
            for button in buttons {
                guard button.waitForExistence(timeout: 8) else { return XCTFail("Missing a visible spine") }
            }
            let points = buttons.map { $0.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)) }
            for point in points { point.tap() }
            let visible = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND value == %@",
                                                          "home-book-", "已放到桌上"))
            XCTAssertTrue(visible.firstMatch.waitForExistence(timeout: 8))
            Thread.sleep(forTimeInterval: 1.6)
            XCTAssertEqual(visible.count, 1)
            XCTAssertEqual(visible.firstMatch.label, "浮云，还没读")
            XCTAssertEqual(element("home-title").label, "浮云")
            attach(reduced ? "u3-six-reduced" : "u3-six")
        }
    }

    func testHomeDockLeavesContentGesturesIntact() {
        executionTimeAllowance = 190
        defer { app.terminate() }
        shelfLaunch(motionFixture: ["--jerreader-store-300", "--jerreader-check-viewport"])
        let title = element("home-title").label
        let first = app.buttons.matching(NSPredicate(format: "label == %@", "银河铁道之夜，还没读")).firstMatch
        guard first.waitForExistence(timeout: 8) else { return XCTFail("Missing first spine") }
        let y = first.frame.midY / app.frame.height
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.84, dy: y))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.23, dy: y))
        start.press(forDuration: 0.09, thenDragTo: end, withVelocity: .fast, thenHoldForDuration: 0)
        XCTAssertTrue(first.waitForNonExistence(timeout: 6))
        XCTAssertEqual(element("home-title").label, title)
        let count = element("全部小说")
        let complete = NSPredicate(format: "value BEGINSWITH %@", "rows:")
        guard XCTWaiter.wait(for: [expectation(for: complete, evaluatedWith: count)], timeout: 14) == .completed,
              let report = count.value as? String else { return XCTFail("No completed shelf glide") }
        let samples = report.split(separator: ":").compactMap { Int($0) }
        print("SHELF-300 " + report)
        let sample = XCTAttachment(string: report)
        sample.name = "shelf-body-counts"
        sample.lifetime = .keepAlways
        add(sample)
        guard samples.count == 4 else { return XCTFail(report) }
        XCTAssertEqual(samples[0], samples[1], report)
        XCTAssertGreaterThan(samples[3], samples[2], report)
        attach("u3-shelf-fling")

        storeLaunch("ocean", "today")
        let today = app.buttons["今天"].firstMatch
        let practice = app.buttons["练习"].firstMatch
        guard today.isHittable && practice.isHittable else { return XCTFail("Missing learning segments") }
        today.press(forDuration: 0.12, thenDragTo: practice)
        XCTAssertTrue(element("practice-help").waitForExistence(timeout: 8))
        attach("u3-learning-drag")

        storeLaunch("ocean", "settings", short: true)
        let scroll = app.scrollViews["settingsHome"].firstMatch
        guard scroll.waitForExistence(timeout: 5) else { return XCTFail("Missing settings list") }
        let link = element("themeSettingsLink")
        let origin = link.frame.minY
        scroll.swipeUp(velocity: .fast)
        let credit = element("appVersionLabel")
        XCTAssertTrue(credit.waitForExistence(timeout: 5))
        XCTAssertLessThanOrEqual(credit.frame.maxY, scroll.frame.maxY + 2)
        XCTAssertTrue(!link.exists || link.frame.minY < origin - 24)
        attach("u3-settings-fling")
        scroll.swipeDown(velocity: .fast)
        guard link.isHittable else { return XCTFail("Settings row no longer tappable") }
        link.tap()
        XCTAssertTrue(element("themeSwatch-ocean").waitForExistence(timeout: 8))
    }

    func testHomeBeadAndThemeBook() {
        executionTimeAllowance = 160
        shelfLaunch(motionFixture: ["--jerreader-touch-only"], mutableTheme: true)
        defer { app.terminate() }
        let title = element("home-title").label
        print("DOCK-INPUT", element("home-tabs").value as? String ?? "unavailable")
        let bead = element("home-bead")
        guard bead.waitForExistence(timeout: 10) else { return XCTFail("Phone dock did not collapse") }
        attach("u3-idle")
        bead.tap()
        XCTAssertTrue(element("dock-设置").waitForExistence(timeout: 3))
        XCTAssertEqual(element("home-title").label, title)
        element("dock-设置").tap()
        let library = element("window-theme-amber")
        guard library.waitForExistence(timeout: 8) else { return XCTFail("No theme books") }
        let target = library.isSelected ? "wisteria" : "amber"
        let book = element("window-theme-" + target)
        book.tap()
        let picked = NSPredicate(format: "isSelected == true")
        XCTAssertEqual(XCTWaiter.wait(for: [expectation(for: picked, evaluatedWith: book)], timeout: 8), .completed)
        attach("u3-window-selected")
        element("themeSettingsLink").tap()
        XCTAssertTrue(element("themeSwatch-" + target).waitForExistence(timeout: 8))
        XCTAssertTrue(element("themeSwatch-" + target).isSelected)
        let ocean = element("themeSwatch-ocean")
        ocean.tap()
        XCTAssertEqual(XCTWaiter.wait(for: [expectation(for: picked, evaluatedWith: ocean)], timeout: 8), .completed)
        app.navigationBars.firstMatch.buttons.firstMatch.tap()
        XCTAssertTrue(element("window-theme-ocean").waitForExistence(timeout: 8))
        XCTAssertTrue(element("window-theme-ocean").isSelected)
        attach("u3-window-restored")
    }

    func testHomeBookMenusAndAccessibility() {
        shelfLaunch()
        defer { app.terminate() }
        let quote = element("home-quote")
        XCTAssertTrue(quote.waitForExistence(timeout: 10))
        XCTAssertEqual(element("全部小说").label, "小说，16 本")
        XCTAssertEqual(element("全部漫画").label, "漫画，1 本")
        let spine = app.descendants(matching: .any).matching(
            NSPredicate(format: "label == %@", "银河铁道之夜，还没读")).firstMatch
        guard spine.waitForExistence(timeout: 6) else { return XCTFail("Missing spine title and progress") }
        func menu(_ item: XCUIElement, name: String) {
            item.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).press(forDuration: 1.1)
            let cover = app.buttons["更换封面"].firstMatch
            guard cover.waitForExistence(timeout: 4) else { return XCTFail("Missing cover action on " + name) }
            for action in ["开始阅读", "编辑书籍信息", "删除"] { XCTAssertTrue(app.buttons[action].firstMatch.exists) }
            attach("u2-menu-" + name)
            // Verify the action itself and avoid tapping through to another book.
            app.buttons["编辑书籍信息"].firstMatch.tap()
            let sheet = app.navigationBars["管理书籍"].firstMatch
            guard sheet.waitForExistence(timeout: 6) else { return XCTFail("Edit action did not open") }
            sheet.buttons["取消"].firstMatch.tap()
            XCTAssertTrue(sheet.waitForNonExistence(timeout: 5))
            XCTAssertTrue(quote.waitForExistence(timeout: 5))
        }
        menu(spine, name: "spine")
        menu(quote, name: "desk")
        let center = spine.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        XCTAssertLessThan(center.screenPoint.y, element("全部小说").frame.minY)
        center.tap()
        let active = app.descendants(matching: .any).matching(
            NSPredicate(format: "label == %@ AND value == %@", "银河铁道之夜，还没读", "已放到桌上")).firstMatch
        XCTAssertTrue(active.waitForExistence(timeout: 6))
        XCTAssertEqual(element("home-title").label, "银河铁道之夜")
        attach("u2-spine-selected")
    }

    func testHomeCloseDuringEntryAndReopen() {
        executionTimeAllowance = 180
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-interrupt-entry", "-AppleLanguages", "(zh-Hans)",
            "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"
        ]
        app.launch()
        defer { app.terminate() }
        guard readerSettings.waitForExistence(timeout: 60) else { return XCTFail("No sample reader") }
        app.buttons["关闭阅读器"].firstMatch.tapReaderChrome(in: app, revealingWith: revealTop)
        let button = element("home-primary")
        func closed(_ count: Int) -> Bool {
            let predicate = NSPredicate(format: "exists == true AND value == %@", "closed-" + String(count))
            return XCTWaiter.wait(for: [expectation(for: predicate, evaluatedWith: button)], timeout: 12) == .completed
        }
        guard closed(1) else { return XCTFail("No first return to desk") }
        let title = element("home-title").label
        for (i, delay) in [100, 200, 400].enumerated() {
            button.tap()
            guard closed(i + 2) else { return XCTFail("Did not return at \(delay) ms") }
            XCTAssertTrue(button.isHittable)
            XCTAssertEqual(element("home-title").label, title)
            XCTAssertFalse(app.webViews.firstMatch.exists)
            attach("u3-close-" + String(delay))
        }
        button.tap()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 30))
        XCTAssertTrue(app.webViews.firstMatch.waitForExistence(timeout: 15))
        app.buttons["关闭阅读器"].firstMatch.tapReaderChrome(in: app, revealingWith: revealTop)
        XCTAssertTrue(closed(5))
        XCTAssertEqual(element("home-title").label, title)
    }

    func testHomeShowsLastTranslationWithoutTurningAPage() {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test", "--jerreader-card-ai-ui-test",
            "-reader.aiActionBar.hidden", "NO", "-translation.quickSentenceEnabled", "YES",
            "-learning.disableHistory", "NO", "-reader.window.outsideTap", "closeOnly",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"
        ]
        app.launch()
        defer { app.terminate() }
        guard readerSettings.waitForExistence(timeout: 60) else { return XCTFail("Sample did not open") }
        chooseLayout("标准")
        let page = app.webViews.firstMatch
        guard page.waitForExistence(timeout: 15) else { return XCTFail("No sample page") }
        let toggle = element("translation-card-source-toggle")
        for point in [CGVector(dx: 0.5, dy: 0.36), CGVector(dx: 0.46, dy: 0.30), CGVector(dx: 0.5, dy: 0.42)] {
            page.coordinate(withNormalizedOffset: point).tap()
            if toggle.waitForExistence(timeout: 5) { break }
        }
        guard toggle.exists else { return XCTFail("Sentence did not open") }
        toggle.tap()
        let text = element("translation-card-source-text")
        guard text.waitForExistence(timeout: 6) else { return XCTFail("Missing source text") }
        let expected = ((text.value as? String) ?? text.label).trimmingCharacters(in: .whitespacesAndNewlines)
        XCTAssertFalse(expected.isEmpty)
        attach("u2-last-translation")
        app.buttons["关闭翻译"].firstMatch.tap()
        app.buttons["关闭阅读器"].firstMatch.tapReaderChrome(in: app, revealingWith: revealTop)
        let quote = element("home-quote")
        guard quote.waitForExistence(timeout: 10) else { return XCTFail("No last sentence on desk") }
        XCTAssertEqual(quote.label, expected)
        attach("u2-after-close")
    }

    func testHomeDeskAndBookSearch() {
        executionTimeAllowance = 300
        shelfLaunch()
        XCTAssertTrue(element("home-quote").waitForExistence(timeout: 10))
        attach("u2-glass-desk")
        let title = element("home-title").label
        let quote = element("home-quote").frame
        let dock = app.buttons["dock-学习"].firstMatch
        if dock.exists {
            XCTAssertTrue(dock.label == "学习")
            XCTAssertTrue((dock.value as? String)?.contains("第 2 个") == true)
            XCTAssertLessThan(quote.maxY, dock.frame.minY)
            XCTAssertLessThan(element("home-primary").frame.maxY, dock.frame.minY)
            XCTAssertTrue(element("home-primary").isHittable)
        }
        app.swipeUp()
        XCTAssertEqual(element("home-quote").frame.minY, quote.minY, accuracy: 2)
        XCTAssertEqual(element("home-title").label, title)
        let search = app.buttons["dock-搜索"].firstMatch
        if search.exists { search.tap() }
        else { app.buttons["搜索"].firstMatch.tap() }
        let field = element("home-search")
        XCTAssertTrue(field.waitForExistence(timeout: 6))
        let keyboard = app.keyboards.firstMatch
        if !keyboard.waitForExistence(timeout: 4) {
            attach("u2-search-before-focus")
            field.tap()
        }
        guard keyboard.waitForExistence(timeout: 6) else { return XCTFail("Missing search keyboard") }
        XCTAssertLessThanOrEqual(field.frame.maxY, keyboard.frame.minY + 2)
        attach("u2-search-keyboard")
        field.typeText("Jerreader")
        XCTAssertTrue(app.staticTexts["小说"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["漫画"].waitForExistence(timeout: 5))
        attach("u2-search-groups")
        if app.frame.width >= 600 && app.frame.height > app.frame.width {
            // A floating sidebar would intercept both the first result and Cancel.
            XCTAssertTrue(app.staticTexts["小说"].firstMatch.isHittable)
            XCTAssertTrue(app.buttons["取消"].firstMatch.isHittable)
        }
        app.buttons["取消"].tap()
        XCTAssertTrue(element("home-title").waitForExistence(timeout: 6))
        XCTAssertEqual(element("home-title").label, title)
        XCTAssertFalse(field.exists)
        if app.frame.width >= 600 {
            // Grid management has its own phone coverage. Check the status bar
            // above the light walnut lintel on the full-size tablet instead.
            shelfLaunch("amber")
            XCTAssertTrue(element("home-primary").waitForExistence(timeout: 6))
            XCTAssertEqual(element("home-quote").label, "雨がやんだ。")
            attach("u2-library-home", wholeScreen: true)
            app.terminate()
            return
        }
        XCTAssertTrue(tapIfThere(app.buttons["全部小说"].firstMatch, "全部小说"))
        do {
            attach("u2-novels")
            app.navigationBars.firstMatch.buttons.firstMatch.tap()
        }
        XCTAssertTrue(tapIfThere(app.buttons["全部漫画"].firstMatch, "全部漫画"))
        do {
            attach("u2-comics")
            app.navigationBars.firstMatch.buttons.firstMatch.tap()
        }
        XCTAssertTrue(tapIfThere(app.buttons["书架更多操作"].firstMatch, "书架更多操作"))
        do {
            XCTAssertTrue(app.buttons["批量整理漫画"].waitForExistence(timeout: 4))
            XCTAssertTrue(app.buttons["批量整理小说"].exists)
            attach("u2-actions")
            app.buttons["批量整理漫画"].firstMatch.tap()
            XCTAssertTrue(app.navigationBars["批量整理"].waitForExistence(timeout: 6))
            app.buttons["全选"].firstMatch.tap()
            XCTAssertTrue(app.staticTexts["已选择 1 本"].waitForExistence(timeout: 5))
            attach("u2-batch-comic")
            app.buttons["取消"].firstMatch.tap()
            XCTAssertTrue(element("home-primary").waitForExistence(timeout: 6))
        }
        app.terminate()
    }

    func testHomeTotalsRemainWhenGrowthIsOff() {
        app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-learning-ui-open",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
            "-jerreader.growth.enabled", "NO"]
        app.launch()
        defer { app.terminate() }
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 20))
        tab("练习")
        let report = element("practice-growth")
        guard report.waitForExistence(timeout: 10) else { return XCTFail("Missing reading report") }
        report.tap()
        let toggle = app.switches.matching(NSPredicate(format: "label CONTAINS %@", "记录并显示成长报告")).firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 6))
        XCTAssertEqual(toggle.value as? String, "0")
        for label in ["累计阅读", "已开始", "平均进度"] {
            let value = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", label))
            XCTAssertTrue(value.firstMatch.waitForExistence(timeout: 5), label)
        }
        attach("u2-totals")
    }

    func testHomeSEKeyboardRows() {
        shelfLaunch(manyResults: true)
        defer { app.terminate() }
        XCTAssertLessThanOrEqual(app.frame.width, 375)
        let quote = element("home-quote")
        XCTAssertTrue(quote.waitForExistence(timeout: 6))
        XCTAssertEqual(quote.label, "雨がやんだ。")
        let y = quote.frame.minY
        if element("home-bead").exists { element("home-bead").tap() }
        let dock = element("dock-学习")
        XCTAssertLessThan(quote.frame.maxY, dock.frame.minY)
        XCTAssertLessThan(element("home-primary").frame.maxY, dock.frame.minY)
        XCTAssertTrue(element("home-primary").isHittable)
        attach("u2-se-home", wholeScreen: true)
        // Swiping from the desk now deliberately opens the book. Start in
        // the free part of the comic shelf to check vertical page scrolling.
        let freeShelf = app.coordinate(withNormalizedOffset: CGVector(dx: 0.77, dy: 0.53))
        let topShelf = app.coordinate(withNormalizedOffset: CGVector(dx: 0.77, dy: 0.24))
        freeShelf.press(forDuration: 0.05, thenDragTo: topShelf, withVelocity: .fast, thenHoldForDuration: 0)
        XCTAssertEqual(quote.frame.minY, y, accuracy: 2)
        XCTAssertFalse(element("reader-title-button").exists)
        if element("home-bead").exists { element("home-bead").tap() }
        element("dock-搜索").tap()
        let field = element("home-search")
        guard field.waitForExistence(timeout: 6) else { return XCTFail("Search field missing") }
        let keyboard = app.keyboards.firstMatch
        XCTAssertTrue(keyboard.waitForExistence(timeout: 5))
        // On a new SE, the system's slide-to-type introduction can occupy
        // the keyboard rectangle even though typeText already works.
        let intro = app.buttons.matching(NSPredicate(format: "label IN %@", ["Continue", "继续"])).firstMatch
        if intro.waitForExistence(timeout: 2), intro.frame.intersects(keyboard.frame) { intro.tap() }
        XCTAssertTrue(keyboard.keys.firstMatch.waitForExistence(timeout: 5))
        field.typeText("Jerreader")
        let results = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Jerreader"))
        guard results.element(boundBy: 2).waitForExistence(timeout: 5), keyboard.exists else {
            return XCTFail("Expected at least three matching books with the keyboard up")
        }
        let third = results.element(boundBy: 2)
        XCTAssertTrue(third.isHittable)
        XCTAssertLessThanOrEqual(third.frame.maxY, field.frame.minY)
        XCTAssertLessThanOrEqual(field.frame.maxY, keyboard.frame.minY + 2)
        attach("u2-se-keyboard-three")
    }

    func testHomeDarkHeaderControls() {
        executionTimeAllowance = 180
        setAppearance(dark: true)
        for (raw, key) in [("ocean", "glass"), ("amber", "library"), ("wisteria", "wisteria"), ("graphite", "concrete")] {
            shelfLaunch(raw)
            XCTAssertTrue(element("home-quote").waitForExistence(timeout: 10))
            XCTAssertTrue(app.buttons["书架更多操作"].firstMatch.isHittable)
            attach("u2-" + key + "-dark-home")
        }
        app.terminate()
    }

    func testHomeThemeGeometryAndHistory() {
        executionTimeAllowance = 300
        for (raw, key) in [("ocean", "glass"), ("amber", "library"), ("wisteria", "wisteria"), ("graphite", "concrete")] {
            shelfLaunch(raw)
            XCTAssertTrue(element("home-quote").waitForExistence(timeout: 10))
            XCTAssertTrue(element("home-primary").isHittable)
            XCTAssertEqual(element("home-quote").label, "雨がやんだ。")
            attach("u2-" + key + "-home")
            let names = ["全部小说", "全部漫画", "home-title", "home-quote", "home-primary", "dock-学习", "dock-搜索"]
            let measurements = names.compactMap { id -> String? in
                let control = self.element(id)
                guard control.exists else { return nil }
                let rect = control.frame
                return "\(id)\t\(rect.minX)\t\(rect.minY)\t\(rect.width)\t\(rect.height)"
            }
            let values = XCTAttachment(string: measurements.joined(separator: "\n"))
            values.name = "u2-" + key + "-geometry"
            values.lifetime = .keepAlways
            add(values)
        }
        shelfLaunch(history: false)
        XCTAssertFalse(element("home-quote").exists)
        XCTAssertTrue(element("home-primary").isHittable)
        attach("u2-private")
        shelfLaunch(empty: true)
        let restore = element("library-restore-backup")
        XCTAssertTrue(restore.waitForExistence(timeout: 5))
        XCTAssertTrue(restore.isHittable)
        XCTAssertEqual(restore.label, "从备份恢复")
        attach("u2-empty")
        element("home-primary").tap()
        XCTAssertTrue(app.buttons["漫画"].waitForExistence(timeout: 5))
        app.buttons["漫画"].tap()
        XCTAssertTrue(app.buttons["只选 CBZ 文件"].waitForExistence(timeout: 5))
        attach("u2-import")
        app.terminate()
    }

    func testHomeRotateAndResize() {
        executionTimeAllowance = 300
        defer { XCUIDevice.shared.orientation = .portrait }
        shelfLaunch()
        let label = element("home-title").label
        for (direction, key) in [(UIDeviceOrientation.landscapeLeft, "landscape"), (.portrait, "portrait")] {
            XCUIDevice.shared.orientation = direction
            XCTAssertTrue(element("home-title").waitForExistence(timeout: 8))
            XCTAssertEqual(element("home-title").label, label)
            attach("u2-" + key, wholeScreen: true)
        }
        if app.frame.width >= 600 {
            for width in [390, 580, 670] {
                shelfLaunch(width: width)
                XCTAssertEqual(element("home-title").label, label)
                attach("u2-pane-" + String(width))
            }
        }
        shelfLaunch(large: true)
        if app.buttons["dock-学习"].exists {
            let tab = app.buttons["dock-学习"].firstMatch
            // The screenshot uses the screen, not an application query which waits for idle.
            tab.press(forDuration: 0.72)
            let snap = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            snap.name = "u2-dock-hint"
            snap.lifetime = .keepAlways
            add(snap)
            taken += 1
            XCTAssertTrue(element("home-title").exists)
            XCTAssertFalse(tab.isSelected)
        }
        attach("u2-large")
        app.terminate()
    }

    func testHomeDockKeepsTheDeskAcrossLearningAndSettings() {
        executionTimeAllowance = 180
        setAppearance(dark: false)
        shelfLaunch()
        let name = element("home-title").label
        func selectTab(_ name: String) {
            let custom = app.buttons["dock-" + name].firstMatch
            let cell = app.cells[name].firstMatch
            let system = cell.exists ? cell : app.buttons[name].firstMatch
            XCTAssertTrue(tapIfThere(custom.exists ? custom : system, name))
        }
        selectTab("学习")
        tab("练习")
        XCTAssertTrue(element("practice-help").waitForExistence(timeout: 8))
        attach("u2-dock-practice")
        selectTab("设置")
        XCTAssertTrue(element("themeSettingsLink").waitForExistence(timeout: 8))
        attach("u2-dock-settings")
        selectTab("书架")
        XCTAssertTrue(element("home-title").waitForExistence(timeout: 8))
        XCTAssertEqual(element("home-title").label, name)
        app.terminate()
    }

    private func storeLaunch(_ raw: String, _ page: String, many: Bool = false,
                             empty: Bool = false, texture: Bool = true, narrow: Bool = false, opaque: Bool = false, short: Bool = false,
                             longCards: Bool = false, compactReview: Bool = false, touchOnly: Bool = false) {
        let reduction = short && page == "settings" ? max(0, Int(app.frame.height.rounded()) - 432) : 0
        app?.terminate()
        app = XCUIApplication()
        var args = ["--jerreader-learning-ui-fixture", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
                    "-ApplePersistenceIgnoreState", "YES", "-appearance.theme-color", raw,
                    "-appearance.backdrop-glow", texture ? "YES" : "NO", "-library.directoryMode", "NO"]
        if touchOnly { args.append("--jerreader-touch-only") }
        if longCards { args.append("--jerreader-long-review") }
        if compactReview { args.append("--jerreader-compact-review") }
        if page == "today" { args.append("--jerreader-learning-ui-open") }
        if page == "settings" { args.append("--jerreader-store-settings") }
        if page.hasPrefix("background-") { args.append("--jerreader-store-" + page) }
        if dark { args.append("--jerreader-learning-ui-dark") }
        if short {
            args.append(page == "settings" ? "--jerreader-fixture-shorter=\(reduction)" : "--jerreader-store-scroll-room")
        }
        if narrow { args.append("--jerreader-store-narrow") }
        if opaque { args.append("--jerreader-store-opaque") }
        if many { args.append("--jerreader-store-many") }
        if empty { args.append("--jerreader-learning-ui-empty") }
        app.launchArguments = args
        app.launch()
        let anchor: XCUIElement
        switch page {
        case "settings": anchor = element("themeSettingsLink")
        case "today": anchor = element("today-start-review")
        case "background-page", "background-home": anchor = app.windows.firstMatch
        default: anchor = element("home-primary")
        }
        if !anchor.waitForExistence(timeout: 20) { miss(page, "missing page anchor for " + raw) }
    }

    private func storeScroll(_ forward: Bool = true) {
        let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.56, dy: forward ? 0.70 : 0.43))
        let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.56, dy: forward ? 0.43 : 0.70))
        from.press(forDuration: 0.08, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.18)
    }

    private func storeGlass(_ night: Bool) {
        executionTimeAllowance = 600
        setAppearance(dark: night)
        let prefix = "u1-glass-" + (night ? "dark-" : "light-")
        func frame(_ key: String) { attach(prefix + key) }
        storeLaunch("ocean", "home", many: true)
        frame("home")
        guard tapIfThere(app.buttons["全部小说"].firstMatch, "全部小说") else { return }
        let field = app.searchFields.firstMatch
        if !field.isHittable {
            app.swipeDown()
            if !field.isHittable {
                let search = app.buttons.matching(NSPredicate(format: "label IN %@", ["搜索", "Search"])).firstMatch
                if search.isHittable { search.tap() }
            }
        }
        if field.waitForExistence(timeout: 4), field.isHittable {
            field.tap()
            field.typeText("Jerreader")
            frame("search")
        } else { miss("search", "no hittable system search field") }
        storeLaunch("ocean", "home", many: true)
        XCTAssertTrue(tapIfThere(app.buttons["全部小说"].firstMatch, "全部小说"))
        storeScroll()
        frame("all")
        storeLaunch("ocean", "home")
        frame("few")
        storeLaunch("ocean", "home", empty: true)
        frame("empty")
        storeLaunch("ocean", "today")
        frame("today")
        for (tabName, key) in [("词句本", "notebook"), ("练习", "practice"), ("翻译", "translate")] {
            tab(tabName)
            frame(key)
        }
        storeLaunch("ocean", "today")
        if tapIfThere(element("today-start-review"), "today-start-review") {
            if element("review-reveal").waitForExistence(timeout: 12) { frame("review") }
            else { miss("review", "no review card") }
        }
        storeLaunch("ocean", "settings")
        frame("settings")
        if tapIfThere(element("themeSettingsLink"), "themeSettingsLink") { frame("theme") }
        for page in ["home", "today", "settings"] {
            storeLaunch("ocean", page, many: page == "home", texture: false)
            frame("flat-" + page)
        }
        app.terminate()
    }

    private func storeHeaders(_ night: Bool) {
        executionTimeAllowance = 360
        setAppearance(dark: night)
        let prefix = "u1-glass-" + (night ? "dark-" : "light-")
        func frame(_ key: String) { attach(prefix + key) }
        storeLaunch("ocean", "today", opaque: true)
        frame("opaque-today")
        for page in ["background-home", "background-page"] {
            storeLaunch("ocean", page, empty: true)
            frame(page)
        }
        // Keep the whole window stable and use the existing short-page
        // fixtures. The two screenshots of each pair have identical insets.
        func checkHeader(_ key: String) {
            let edge = app.coordinate(withNormalizedOffset: CGVector(dx: 0.56, dy: 0))
            frame(key + "-scroll-start")
            edge.withOffset(CGVector(dx: 0, dy: 335)).press(forDuration: 0.08,
                thenDragTo: edge.withOffset(CGVector(dx: 0, dy: 188)), withVelocity: .slow, thenHoldForDuration: 0.2)
            frame(key + "-scroll")
        }
        // The full-height panel uses the same control ink as the short
        // scroll test. Keep its screenshot for the contrast check.
        storeLaunch("ocean", "today")
        tab("练习")
        XCTAssertTrue(element("practice-help").waitForExistence(timeout: 8))
        frame("practice")
        storeLaunch("ocean", "today", short: true)
        checkHeader("today")
        for (tabName, key) in [("词句本", "notebook"), ("练习", "practice"), ("翻译", "translate")] {
            tab(tabName)
            checkHeader(key)
        }
        storeLaunch("ocean", "settings", short: true)
        checkHeader("settings")
        app.terminate()
    }

    func testStudyOfflineQuizToSingleBookReview() throws {
        executionTimeAllowance = 360
        setAppearance(dark: false)
        try replayFromCache()
    }

    func testStudyRevisedGlass() throws { try revisedPanels(dark: false) }
    func testStudyRevisedLibrary() throws { try revisedPanels(dark: true) }

    private func revisedPanels(dark: Bool) throws {
        executionTimeAllowance = 510
        setAppearance(dark: dark)
        let theme = dark ? "amber" : "ocean"
        let prefix = dark ? "u4-library-dark-portrait-" : "u4-glass-light-portrait-"
        storeLaunch(theme, "today")
        XCTAssertTrue(element("today-ring").waitForExistence(timeout: 8))
        attach(prefix + "today")
        tab("词句本")
        XCTAssertTrue(element("shelf-all").waitForExistence(timeout: 8))
        attach(prefix + "notebook")
        tab("翻译")
        let note = element("standalone-translation-provider-help")
        XCTAssertTrue(note.waitForExistence(timeout: 8))
        attach(prefix + "translate")
        XCTAssertLessThanOrEqual(note.frame.maxY, app.frame.maxY - 83)
        storeLaunch(theme, "settings")
        element("themeSettingsLink").tap()
        XCTAssertTrue(element("themeSwatch-" + theme).waitForExistence(timeout: 8))
        attach(prefix + "themes")
        backIfThere()
        element("guideSettingsLink").tap()
        XCTAssertTrue(element("guide-learning").waitForExistence(timeout: 8))
        storeScroll()
        attach(prefix + "guide")
        try replayFromCache(theme: theme, prefix: prefix)
    }

    private func replayFromCache(theme: String? = nil, prefix: String = "u4-replay-") throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "quiz_replay", withExtension: "json"))
        let json = try XCTUnwrap(try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        let cases = try XCTUnwrap(json["cases"] as? [[String: Any]])
        let item = cases[1]
        XCTAssertEqual(item["only"] as? String, "w")
        let raw = try JSONSerialization.data(withJSONObject: item.filter { ["rows", "raw", "accepted"].contains($0.key) })
        let store = UUID().uuidString
        func open(_ value: String) {
            app?.terminate()
            app = XCUIApplication()
            app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
                "--jerreader-learning-ui-open", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
            if let theme {
                app.launchArguments += ["-appearance.theme-color", theme, "-appearance.backdrop-glow", "YES"]
                if dark { app.launchArguments.append("--jerreader-learning-ui-dark") }
            }
            app.launchEnvironment["JERREADER_QUIZ_STORE"] = store
            app.launchEnvironment["JERREADER_QUIZ_REPLAY"] = value
            app.launch()
        }
        func press(_ target: XCUIElement, _ name: String) throws {
            guard target.waitForExistence(timeout: 12) else { throw NSError(domain: "找不到 " + name, code: 1) }
            for _ in 0..<4 where !target.isHittable { app.swipeUp() }
            XCTAssertTrue(target.isHittable, name)
            target.tap()
        }
        open(String(decoding: raw, as: UTF8.self))
        try press(element("today-quiz-start"), "开始已备题")
        let choices = ["准备", "无聊", "教给我", "并不是", "感觉", "不用着急", "握", "清楚地"]
        for (i, answer) in choices.enumerated() {
            let button = app.buttons.matching(NSPredicate(format: "label == %@", answer)).firstMatch
            XCTAssertTrue(button.waitForExistence(timeout: 8))
            if theme == nil { attach("u4-replay-question-\(i + 1)") }
            try press(button, answer)
            let feedback = element("quiz-result")
            XCTAssertTrue(feedback.waitForExistence(timeout: 8))
            XCTAssertEqual(feedback.label, [1, 2].contains(i) ? "答错了" : "答对了")
            if i == 2 && theme == nil { attach("u4-replay-explanation") }
            try press(element("quiz-next"), "下一题")
        }
        XCTAssertTrue(element("quiz-score").waitForExistence(timeout: 8))
        XCTAssertEqual(element("quiz-score").label, "答对 6 / 8")
        XCTAssertFalse(app.staticTexts["最薄弱的点"].exists)
        try press(app.buttons["取消选择無茶"].firstMatch, "只收任せる")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "收这个词：任せる")).firstMatch.exists)
        attach(prefix + "result")
        try press(element("quiz-review-add"), "加入今天")
        XCTAssertTrue(element("quiz-review-undo").waitForExistence(timeout: 4))
        if theme == nil { attach("u4-replay-added") }
        try press(element("quiz-done"), "完成")
        XCTAssertTrue(element("today-start-review").waitForExistence(timeout: 8))
        XCTAssertEqual(element("today-due-new").label, "到期 1 · 新 0")
        if theme == nil { attach("u4-replay-due") }
        try press(element("today-manual-review"), "自己选")
        try press(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "按书")).firstMatch, "按书")
        try press(app.buttons["中日阅读练习"].firstMatch, "中日阅读练习")
        let start = element("review-manual-start")
        XCTAssertTrue(start.waitForExistence(timeout: 8))
        if app.frame.width < 600 {
            // Dock height 62, lower edge 21 from the screen bottom, then a 12 pt gap.
            XCTAssertLessThanOrEqual(start.frame.maxY, app.frame.maxY - 95 + 0.5)
        }
        attach(prefix + "picker")
        if theme != nil { return }
        try press(element("review-manual-start"), "开始复习")
        try press(element("review-reveal"), "显示释义")
        attach("u4-replay-review")
        try press(app.buttons["认识"].firstMatch, "认识")
        XCTAssertTrue(element("review-result").waitForExistence(timeout: 8))
        XCTAssertEqual(element("review-result").label, "本组 1 张 · 认识 1 · 模糊 0 · 不认识 0")
        attach("u4-replay-graded")
        try press(element("review-continue"), "继续读")
        XCTAssertTrue(element("learning-reader-stub-title").waitForExistence(timeout: 8))
        XCTAssertEqual(element("learning-reader-stub-title").label, "中日阅读练习")
        attach("u4-replay-source")
        open("lookup")
        XCTAssertTrue(element("today-start-review").waitForExistence(timeout: 10))
        XCTAssertEqual(element("today-due-new").label, "到期 1 · 新 0")
        attach("u4-replay-reopened")
    }

    func testStudySettingsRoutesAndPersistence() throws {
        executionTimeAllowance = 300
        setAppearance(dark: false)
        app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-store-settings",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"]
        app.launch()
        let themes = ["amber", "wisteria", "graphite", "ocean"]
        let picked = NSPredicate(format: "isSelected == true")
        func selected(_ identifier: String) throws {
            let control = element(identifier)
            let task = XCTNSPredicateExpectation(predicate: picked, object: control)
            guard XCTWaiter.wait(for: [task], timeout: 8) == .completed else { throw NSError(domain: identifier, code: 1) }
        }
        let root = element("themeSettingsLink")
        XCTAssertTrue(root.waitForExistence(timeout: 20))
        let original = try XCTUnwrap(themes.first { element("window-theme-" + $0).isSelected })
        defer {
            if element("window-theme-" + original).isHittable { element("window-theme-" + original).tap() }
        }
        for theme in themes {
            let book = element("window-theme-" + theme)
            book.tap()
            try selected("window-theme-" + theme)
            root.tap()
            let card = element("themeSwatch-" + theme)
            XCTAssertTrue(card.waitForExistence(timeout: 8))
            try selected("themeSwatch-" + theme)
            let target = themes[(try XCTUnwrap(themes.firstIndex(of: theme)) + 2) % themes.count]
            element("themeSwatch-" + target).tap()
            try selected("themeSwatch-" + target)
            backIfThere()
            try selected("window-theme-" + target)
        }
        app.terminate()
        app.launch()
        XCTAssertTrue(root.waitForExistence(timeout: 20))
        try selected("window-theme-wisteria")
        attach("u4-settings-relaunched")
        for (id, title) in [("readerDefaultsLink", "默认阅读排版"), ("translationSettingsLink", "翻译与 AI"),
            ("aiModelsSettingsLink", "AI 大模型"), ("backupSettingsLink", "备份中心"),
            ("privacySettingsLink", "数据与隐私"), ("guideSettingsLink", "操作指南")] {
            let row = element(id)
            guard tapIfThere(row, id) else { return }
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 8), title)
            attach("u4-settings-" + id)
            backIfThere()
            XCTAssertTrue(root.waitForExistence(timeout: 6))
        }
    }


    func testNativeLight() throws { try nativeScreens(dark: false) }
    func testNativeDark() throws { try nativeScreens(dark: true) }

    private func nativeScreens(dark: Bool) throws {
        executionTimeAllowance = 360
        continueAfterFailure = false
        setAppearance(dark: dark)
        defer { XCUIDevice.shared.orientation = .portrait }
        if UIDevice.current.userInterfaceIdiom == .pad {
            XCUIDevice.shared.orientation = dark ? .landscapeLeft : .portrait
        }
        let prefix = "u5-native-" + (dark ? "dark-" : "light-")
        shelfLaunch("native", motionFixture: ["--jerreader-store-comics", "--jerreader-touch-only"])
        // 原生 keeps the shared home: spines on both shelves and the book on the desk.
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label == %@", "银河铁道之夜，还没读")).firstMatch
            .waitForExistence(timeout: 8))
        XCTAssertTrue(element("home-primary").exists)
        attach(prefix + "home")
        if UIDevice.current.userInterfaceIdiom == .phone {
            let bead = element("home-bead")
            XCTAssertTrue(bead.waitForExistence(timeout: 12))
            bead.tap()
            XCTAssertTrue(element("dock-设置").waitForExistence(timeout: 5))
            XCTAssertTrue(element("home-primary").exists)
        }
        storeLaunch("native", "today", touchOnly: true)
        XCTAssertTrue(element("today-ring").waitForExistence(timeout: 8))
        attach(prefix + "today")
        element("today-start-review").tap()
        XCTAssertTrue(element("review-reveal").waitForExistence(timeout: 8))
        element("review-reveal").tap()
        XCTAssertTrue(app.buttons["认识"].firstMatch.waitForExistence(timeout: 6))
        // In iPad landscape the sidebar control precedes the navigation back button.
        let back = app.navigationBars.buttons["BackButton"].firstMatch
        XCTAssertTrue(back.waitForExistence(timeout: 6))
        back.tap()
        XCTAssertTrue(element("today-start-review").waitForExistence(timeout: 8))
        for (title, anchor, page) in [("词句本", "notebook-segments", "notebook"),
                                      ("练习", "practice-recent", "practice"),
                                      ("翻译", "standalone-translation-input", "translate")] {
            tab(title)
            XCTAssertTrue(element(anchor).waitForExistence(timeout: 8), title)
            if page == "notebook" { attach(prefix + page) }
        }
        storeLaunch("native", "settings", touchOnly: true)
        for link in ["themeSettingsLink", "readerDefaultsLink", "translationSettingsLink", "aiModelsSettingsLink",
                     "backupSettingsLink", "privacySettingsLink", "guideSettingsLink"] {
            XCTAssertTrue(element(link).waitForExistence(timeout: 6), link)
        }
        attach(prefix + "settings")
        element("themeSettingsLink").tap()
        XCTAssertTrue(element("themeSwatch-native").waitForExistence(timeout: 8))
        XCTAssertTrue(element("themeSwatch-native").isSelected)
        XCTAssertFalse(app.switches["背景质感"].exists)
    }

    func testNativeCoverPickerCanCancelBackToEditor() {
        executionTimeAllowance = 145
        continueAfterFailure = false
        shelfLaunch("native")
        defer { app.terminate() }
        let spine = app.descendants(matching: .any).matching(
            NSPredicate(format: "label == %@", "银河铁道之夜，还没读")).firstMatch
        XCTAssertTrue(spine.waitForExistence(timeout: 8))
        spine.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).press(forDuration: 1.1)
        app.buttons["编辑书籍信息"].firstMatch.tap()
        let editor = app.navigationBars["管理书籍"].firstMatch
        XCTAssertTrue(editor.waitForExistence(timeout: 8))
        let choose = app.buttons["更换封面"].firstMatch
        choose.tap()
        let predicate = NSPredicate(format: "label IN %@", ["取消", "Cancel", "关闭", "Close", "完成", "Done"])
        var close: XCUIElement?
        for _ in 0..<15 {
            Thread.sleep(forTimeInterval: 0.4)
            if choose.exists && choose.isHittable { continue }
            close = app.buttons.matching(predicate).allElementsBoundByIndex.first { $0.isHittable }
            if close != nil { break }
        }
        guard let close else { return XCTFail("No dismissal control in the system image picker") }
        close.tap()
        XCTAssertTrue(choose.wait(for: \.isHittable, toEqual: true, timeout: 8))
        XCTAssertTrue(editor.exists)
        XCTAssertFalse(app.buttons["撤销新封面"].exists)
        editor.buttons["取消"].firstMatch.tap()
        XCTAssertTrue(editor.waitForNonExistence(timeout: 6))
        XCTAssertTrue(element("home-primary").exists)
    }

    func testNativeThemeChoicesPersist() throws {
        executionTimeAllowance = 300
        continueAfterFailure = false
        setAppearance(dark: false)
        app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-store-settings",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"]
        let themes = ["ocean", "wisteria", "graphite", "amber", "native"]
        func openChoices() {
            let root = element("themeSettingsLink")
            XCTAssertTrue(root.waitForExistence(timeout: 20))
            root.tap()
            XCTAssertTrue(element("themeSwatch-ocean").waitForExistence(timeout: 8))
        }
        func select(_ theme: String) {
            let row = element("themeSwatch-" + theme)
            if !row.isHittable { app.swipeUp() }
            if !row.isHittable { app.swipeDown() }
            XCTAssertTrue(row.isHittable, theme)
            row.tap()
            let selected = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isSelected == true"), object: row)
            XCTAssertEqual(XCTWaiter.wait(for: [selected], timeout: 8), .completed, theme)
        }
        app.launch()
        openChoices()
        let original = try XCTUnwrap(themes.first { element("themeSwatch-" + $0).isSelected })
        defer { if original != "native" { select(original) } }
        if original != "native" { select("native") }
        for choice in themes.dropLast() {
            select(choice)
            select("native")
        }
        app.terminate()
        app.launch()
        openChoices()
        XCTAssertTrue(element("themeSwatch-native").isSelected)
    }

    func testStudyCompactLight() { studyPages(dark: false, compact: true) }
    func testStudyCompactDark() { studyPages(dark: true, compact: true) }
    func testStudyLight() { studyPages(dark: false) }
    func testStudyDark() { studyPages(dark: true) }
    func testStudyLandscapeLight() { studyPages(dark: false, landscape: true) }
    func testStudyLandscapeDark() { studyPages(dark: true, landscape: true) }
    func testStudyNarrow() { studyPages(dark: false, narrow: true) }

    private func studyPages(dark: Bool, landscape: Bool = false, narrow: Bool = false, compact: Bool = false) {
        executionTimeAllowance = 420
        setAppearance(dark: dark)
        defer { XCUIDevice.shared.orientation = .portrait }
        XCUIDevice.shared.orientation = landscape ? .landscapeLeft : .portrait
        for raw in (narrow || compact) ? ["ocean"] : ["ocean", "amber"] {
            let prefix = "u4-" + (raw == "ocean" ? "glass-" : "library-") + (dark ? "dark-" : "light-") +
                (landscape ? "landscape-" : narrow ? "390pt-" : compact ? "375x667-" : "portrait-")
            let touchOnly = !compact && !narrow && (raw == "ocean" ? !dark : dark)
            storeLaunch(raw, "today", narrow: narrow, compactReview: compact, touchOnly: touchOnly)
            if landscape { XCTAssertGreaterThan(app.frame.width, app.frame.height) }
            XCTAssertTrue(element("today-ring").waitForExistence(timeout: 8))
            func dockShots(_ page: String) {
                let both = !narrow && !compact && app.frame.width < 600 && (raw == "ocean" ? !dark : dark)
                let bead = element("home-bead")
                if both, bead.exists { bead.tap() }
                attach(prefix + page)
                if both, page != "translate" {
                    guard bead.waitForExistence(timeout: 12) else { return XCTFail("Dock stayed expanded on " + page) }
                    attach(prefix + page + "-bead")
                    bead.tap()
                }
            }
            dockShots("today")
            for (title, anchor, page) in [("词句本", "notebook-segments", "notebook"),
                                          ("练习", "practice-recent", "practice"),
                                          ("翻译", "standalone-translation-input", "translate")] {
                tab(title)
                XCTAssertTrue(element(anchor).waitForExistence(timeout: 8), title)
                dockShots(page)
            }
            storeLaunch(raw, "settings", narrow: narrow, compactReview: compact, touchOnly: touchOnly)
            attach(prefix + "settings")
            if tapIfThere(element("themeSettingsLink"), "themeSettingsLink") {
                XCTAssertTrue(element("themeSwatch-ocean").waitForExistence(timeout: 8))
                dockShots("themes")
            }
        }
    }

    func testStudyLargeSettingsAndGuide() {
        setAppearance(dark: true)
        app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-store-settings",
            "--jerreader-learning-ui-dark", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"]
        app.launch()
        XCTAssertTrue(element("themeSettingsLink").waitForExistence(timeout: 14))
        attach("u4-large-settings-top")
        let guide = element("guideSettingsLink")
        for _ in 0..<5 where !guide.isHittable { app.swipeUp() }
        attach("u4-large-settings-bottom")
        guard tapIfThere(guide, "操作指南") else { return }
        let first = element("guide-learning")
        for _ in 0..<8 where !first.isHittable { app.swipeUp() }
        XCTAssertTrue(first.exists)
        attach("u4-large-guide-start")
        let last = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "导出词句和笔记")).firstMatch
        for _ in 0..<18 where !last.isHittable { app.swipeUp() }
        XCTAssertTrue(last.exists)
        attach("u4-large-guide-end")
    }

    func testStudyGuideFromEmptyTodayAndPractice() {
        setAppearance(dark: false)
        app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-learning-ui-open", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        guard tapIfThere(element("today-learning-guide"), "学习怎么用") else { return }
        XCTAssertTrue(element("guide-learning").waitForExistence(timeout: 8))
        attach("u4-guide-from-today")
        backIfThere()
        tab("练习")
        guard tapIfThere(element("practice-help"), "使用说明") else { return }
        XCTAssertTrue(element("guide-learning").waitForExistence(timeout: 8))
        attach("u4-guide-from-practice")
    }

    func testStudyTwentyWordSwipes() { stressReview("word") }
    func testStudyTwentyLineSwipes() { stressReview("line") }
    func testStudyTwentyComicSwipes() { stressReview("comic") }

    private func stressReview(_ kind: String) {
        executionTimeAllowance = 360
        continueAfterFailure = false
        setAppearance(dark: false)
        app = XCUIApplication()
        app.launchEnvironment["JERREADER_REVIEW_STRESS"] = kind
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-learning-ui-open",
                               "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        guard tapIfThere(element("today-manual-review"), "自己选"),
              tapIfThere(element("review-manual-start"), "20 张") else { return }
        for index in 0..<20 {
            let progress = element("review-progress")
            let expected = "本组已完成 \(index) / 20"
            let ready = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", expected), object: progress)
            XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 6), .completed, expected)
            element("review-reveal").tap()
            let sheet = element("review-sheet")
            if index == 0 { attach("u4-stress-" + kind + "-before") }
            sheet.swipeUp(velocity: .fast)
            XCTAssertEqual(progress.label, expected)
            XCTAssertTrue(app.buttons["认识"].firstMatch.isHittable)
            if index == 0 { attach("u4-stress-" + kind + "-inside") }
            sheet.swipeDown(velocity: .fast)
            XCTAssertEqual(progress.label, expected)
            XCTAssertTrue(app.buttons["认识"].firstMatch.isHittable)
            if index == 0 { attach("u4-stress-" + kind + "-returned") }
            if index.isMultiple(of: 2) { sheet.swipeRight(velocity: .fast) } else { sheet.swipeLeft(velocity: .fast) }
        }
        XCTAssertTrue(element("review-result").waitForExistence(timeout: 8))
        XCTAssertEqual(element("review-result").label, "本组 20 张 · 认识 10 · 模糊 0 · 不认识 10")
        attach("u4-stress-" + kind + "-result")
    }

    func testStudyLongReview() {
        setAppearance(dark: false)
        for compact in [true, false] {
            let prefix = compact ? "u4-review-375x667-" : "u4-review-"
            storeLaunch("ocean", "today", longCards: true, compactReview: compact)
            guard tapIfThere(element("today-start-review"), "today-start-review") else { return }
            let reveal = element("review-reveal")
            XCTAssertTrue(reveal.waitForExistence(timeout: 10))
            attach(prefix + "front")
            let sheet = element("review-sheet")
            guard sheet.waitForExistence(timeout: 8) else { return XCTFail("Missing card scroll area") }
            sheet.swipeRight()
            XCTAssertTrue(reveal.isHittable)
            XCTAssertFalse(app.buttons["认识"].exists)
            reveal.tap()
            let known = app.buttons["认识"].firstMatch
            XCTAssertTrue(known.waitForExistence(timeout: 6))
            attach(prefix + "back")
            let bottom = compact ? app.frame.midY + 667.0 / 2 : app.frame.maxY
            for label in ["不认识", "模糊", "认识"] {
                let button = app.buttons[label].firstMatch
                XCTAssertTrue(button.isHittable, label)
                XCTAssertLessThanOrEqual(button.frame.maxY, bottom - 83, label)
            }
            sheet.swipeUp()
            XCTAssertTrue(known.isHittable)
            sheet.swipeRight()
            let progress = element("review-progress")
            func verify(_ done: Int) {
                let expected = "本组已完成 \(done) / 5"
                let ready = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", expected), object: progress)
                XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 6), .completed, expected)
            }
            verify(1)
            if compact { continue }
            reveal.tap()
            app.buttons["模糊"].firstMatch.doubleTap()
            verify(2)
            reveal.tap()
            attach(prefix + "sentence")
            sheet.swipeLeft()
            verify(3)
            reveal.tap()
            attach(prefix + "comic")
            known.tap()
            verify(4)
            reveal.tap()
            known.tap()
            XCTAssertTrue(app.staticTexts["本组 5 张 · 认识 3 · 模糊 1 · 不认识 1"].firstMatch.waitForExistence(timeout: 8))
            attach(prefix + "end")
        }
    }

    func testStoreGlassLight() { storeGlass(false) }
    func testStoreGlassDark() { storeGlass(true) }

    func testStoreHeadersLight() { storeHeaders(false) }
    func testStoreHeadersDark() { storeHeaders(true) }

    private func storeOther(_ night: Bool) {
        executionTimeAllowance = 660
        setAppearance(dark: night)
        for (raw, key) in [("amber", "library"), ("wisteria", "wisteria"), ("graphite", "concrete")] {
            for page in ["home", "today", "settings", "background-home", "background-page"] {
                storeLaunch(raw, page, many: page == "home", empty: page.hasPrefix("background-"))
                attach("u1-\(key)-\(night ? "dark" : "light")-\(page)")
            }
        }
        app.terminate()
    }

    func testStoreOtherLight() { storeOther(false) }
    func testStoreOtherDark() { storeOther(true) }

    func testStoreTabletWindows() {
        executionTimeAllowance = 360
        setAppearance(dark: false)
        defer { XCUIDevice.shared.orientation = .portrait }
        XCUIDevice.shared.orientation = .landscapeLeft
        storeLaunch("ocean", "home", many: true)
        let window = app.windows.firstMatch
        XCTAssertGreaterThan(window.frame.width, window.frame.height)
        attach("u1-ipad-landscape", wholeScreen: true)
        let learning = app.cells["学习"].firstMatch
        if !learning.isHittable {
            let toggle = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ OR label CONTAINS %@ OR label CONTAINS[c] %@", "侧边栏", "边栏", "sidebar")).firstMatch
            if toggle.isHittable { toggle.tap() }
        }
        func sidebarItem(_ name: String) -> XCUIElement {
            let cell = app.cells[name].firstMatch
            return cell.exists ? cell : app.buttons[name].firstMatch
        }
        let link = sidebarItem("学习")
        if link.waitForExistence(timeout: 6), link.isHittable, link.frame.midX < window.frame.width * 0.30 {
            attach("u1-ipad-sidebar", wholeScreen: true)
            link.tap()
            XCTAssertTrue(element("today-start-review").waitForExistence(timeout: 10))
            attach("u1-ipad-landscape-today", wholeScreen: true)
        } else {
            miss("iPad sidebar", "no visible learning item in the leading column")
        }
        if tapIfThere(sidebarItem("设置"), "iPad sidebar 设置") {
            XCTAssertTrue(element("themeSettingsLink").waitForExistence(timeout: 10))
            attach("u1-ipad-landscape-settings", wholeScreen: true)
        }
        XCUIDevice.shared.orientation = .portrait
        storeLaunch("amber", "settings")
        attach("u1-library-light-settings")
        for page in ["home", "today", "settings"] {
            storeLaunch("ocean", page, many: page == "home", narrow: true)
            attach("u1-ipad-390pt-" + page)
        }
        app.terminate()
    }

    func testStoreReaderLight() { setAppearance(dark: false); translationWindow(storeShots: true) }
    func testStoreReaderDark() { setAppearance(dark: true); translationWindow(storeShots: true) }


    // MARK: Tests

    func testIconGallery() {
        executionTimeAllowance = 500
        setAppearance(dark: false)
        for page in 1 ... 6 {
            app = XCUIApplication()
            app.launchArguments = [
                "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
                "--jerreader-icon-gallery", "--jerreader-icon-gallery-page=\(page)",
                "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
            ]
            app.launch()
            guard element("icon-gallery").waitForExistence(timeout: 20) else {
                miss("icons", "page \(page) did not open (the last page may simply not exist)")
                app.terminate()
                continue
            }
            Thread.sleep(forTimeInterval: 0.8)
            attach("icons-grid-light-p\(page)")
            app.terminate()
        }
    }

    private enum ShelfOperation { case fields, tags, deletion }

    func testBookShelfBatchFields() { exerciseShelf(comic: false, .fields) }
    func testBookShelfBatchAndTagSearch() { exerciseShelf(comic: false, .tags) }
    func testBookShelfEditAndDelete() { exerciseShelf(comic: false, .deletion) }
    func testComicShelfBatchFields() { exerciseShelf(comic: true, .fields) }
    func testComicShelfBatchAndTagSearch() { exerciseShelf(comic: true, .tags) }
    func testComicShelfEditAndDelete() { exerciseShelf(comic: true, .deletion) }

    private func exerciseShelf(comic: Bool, _ operation: ShelfOperation) {
        continueAfterFailure = false
        launchFixture()
        defer { app.terminate() }
        let title = comic ? "漫画练习" : "中日阅读练习"
        let kind = comic ? "漫画" : "小说"
        let key = comic ? "comic-batch" : "book-batch"
        let marker = comic ? "QAcomic" : "QAbook"
        func tap(_ label: String) {
            let control = app.buttons[label].firstMatch
            XCTAssertTrue(control.waitForExistence(timeout: 8), label)
            control.tap()
        }
        func field(_ label: String) -> XCUIElement {
            let field = app.textFields[label].firstMatch
            XCTAssertTrue(field.waitForExistence(timeout: 6), label)
            return field
        }
        func toggle(_ label: String) {
            let control = app.switches.matching(NSPredicate(format: "label CONTAINS %@", label)).firstMatch
            XCTAssertTrue(control.waitForExistence(timeout: 6), label)
            if !control.isHittable { app.swipeUp() }
            let old = control.value as? String
            control.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
            XCTAssertNotEqual(control.value as? String, old)
        }
        func batch() {
            tap("书架更多操作")
            tap("批量整理" + kind)
            XCTAssertTrue(app.navigationBars["批量整理"].waitForExistence(timeout: 8))
            XCTAssertFalse(app.buttons["应用"].isEnabled)
            if operation == .tags {
                tap("全选")
                XCTAssertTrue(app.staticTexts["已选择 1 本"].waitForExistence(timeout: 4))
                return
            }
            tap("全选")
            XCTAssertTrue(app.staticTexts["已选择 1 本"].waitForExistence(timeout: 4))
            tap("取消全选")
            XCTAssertTrue(app.staticTexts["已选择 0 本"].waitForExistence(timeout: 4))
            let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", title)).firstMatch
            XCTAssertTrue(row.isHittable)
            row.tap()
            XCTAssertTrue(app.staticTexts["已选择 1 本"].waitForExistence(timeout: 4))
        }
        XCTAssertTrue(app.buttons["书架更多操作"].waitForExistence(timeout: 20))
        tap("全部" + kind)
        let cover = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title + "，作者 Jerreader")).firstMatch
        XCTAssertTrue(cover.waitForExistence(timeout: 8))
        if !cover.isHittable { app.swipeUp() }
        switch operation {
        case .fields:
            batch()
            for (name, prompt) in [("修改文件夹", "新文件夹；留空可移出文件夹"), ("修改系列", "系列；留空可清除")] {
                toggle(name)
                XCTAssertTrue(field(prompt).exists)
                toggle(name)
                XCTAssertFalse(app.textFields[prompt].exists)
            }
            toggle("修改语言")
            shot(key, "language")
            toggle("修改语言")
            tap("取消")
            XCTAssertTrue(app.navigationBars["批量整理"].waitForNonExistence(timeout: 6))
        case .tags:
            batch()
            toggle("追加标签")
            let tag = field("标签，用逗号分隔")
            tag.tap()
            tag.typeText("discarded")
            tap("取消")
            XCTAssertTrue(app.navigationBars["批量整理"].waitForNonExistence(timeout: 6))
            batch()
            toggle("追加标签")
            tag.tap()
            tag.typeText(marker)
            XCTAssertTrue(app.buttons["应用"].isEnabled)
            shot(key, "tag")
            tap("应用")
            XCTAssertTrue(app.navigationBars["批量整理"].waitForNonExistence(timeout: 6))
            app.swipeDown()
            let search = app.searchFields.firstMatch
            XCTAssertTrue(search.waitForExistence(timeout: 6))
            search.tap()
            search.typeText("discarded")
            XCTAssertTrue(cover.waitForNonExistence(timeout: 6))
            search.buttons.firstMatch.tap()
            search.typeText(marker)
            XCTAssertTrue(cover.waitForExistence(timeout: 6))
            shot(key, "search")
            search.buttons.firstMatch.tap()
            XCTAssertTrue(cover.exists)
        case .deletion:
            shot(key, "start")
            app.swipeUp()
            let dock = element("dock-书架")
            let bar = dock.exists ? dock : app.tabBars.firstMatch
            XCTAssertTrue(bar.waitForExistence(timeout: 5))
            shot(key, "last-row")
            XCTAssertLessThanOrEqual(cover.frame.maxY, bar.frame.minY, "Last row must clear the tab bar")
            XCTAssertTrue(cover.isHittable)
            cover.press(forDuration: 1.1)
            tap("编辑书籍信息")
            XCTAssertTrue(app.navigationBars["管理书籍"].waitForExistence(timeout: 8))
            shot(key, "edit")
            tap("取消")
            cover.press(forDuration: 1.1)
            tap("删除")
            XCTAssertTrue(app.buttons["删除本地副本"].waitForExistence(timeout: 6))
            XCTAssertTrue(app.staticTexts["删除《\(title)》？"].waitForExistence(timeout: 4))
            shot(key, "delete")
            let dismiss = app.buttons.matching(NSPredicate(format: "label IN %@", ["取消", "关闭", "Cancel", "Close", "Dismiss"])).firstMatch
            if dismiss.waitForExistence(timeout: 2) && dismiss.isHittable {
                dismiss.tap()
            } else {
                // A compact confirmation popover can omit the cancel action.
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.10)).tap()
            }
            XCTAssertTrue(app.buttons["删除本地副本"].waitForNonExistence(timeout: 6))
            XCTAssertTrue(cover.isHittable)
            shot(key, "cancelled")
            cover.press(forDuration: 1.1)
            tap("删除")
            tap("删除本地副本")
            XCTAssertTrue(cover.waitForNonExistence(timeout: 8))
            shot(key, "removed")
        }
    }

    func testShelfLight() {
        executionTimeAllowance = 600
        setAppearance(dark: false)
        shelfWithBooks(everyState: true)
        emptyShelf()
    }

    func testShelfDark() {
        executionTimeAllowance = 300
        setAppearance(dark: true)
        shelfWithBooks(everyState: false)
    }

    func testReaderLight() {
        executionTimeAllowance = 800
        setAppearance(dark: false)
        reader(everyState: true)
    }

    // Keep each paper within the standard per-test time allowance, including
    // a return to light paper. Slow devices can take 30 s per settings visit.
    func testReaderPaperVariants() { checkPaper("深色", key: "dark") }
    func testReaderSepiaPaper() { checkPaper("护眼", key: "sepia") }
    func testReaderGrayPaper() { checkPaper("冷灰", key: "gray") }

    private func checkPaper(_ paper: String, key: String) {
        setAppearance(dark: false)
        defer { app?.terminate() }
        guard openStandardReader() else { return }
        choosePaper(paper)
        Thread.sleep(forTimeInterval: 0.6)
        shot("reader-book", "paper-\(key)")
        choosePaper("浅色")
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 5))
        XCTAssertFalse(app.navigationBars["阅读与翻译"].exists)
    }

    func testReaderDark() {
        executionTimeAllowance = 500
        setAppearance(dark: true)
        reader(everyState: false)
    }

    func testLearningLight() {
        executionTimeAllowance = 800
        setAppearance(dark: false)
        learning(everyState: true)
    }

    func testLearningDark() {
        executionTimeAllowance = 600
        setAppearance(dark: true)
        learning(everyState: false)
    }

    func testSettingsLight() {
        executionTimeAllowance = 800
        setAppearance(dark: false)
        settings(everyState: true)
    }

    func testSettingsDark() {
        executionTimeAllowance = 600
        setAppearance(dark: true)
        settings(everyState: false)
    }

    /// R6 key pages: the translation window on a tapped sentence (reader-window-translation s03).
    func testTranslationWindowLight() {
        executionTimeAllowance = 300
        setAppearance(dark: false)
        translationWindow()
    }

    /// R6 key pages: a text-layer PDF the test draws itself (reader-pdf default, s01, and a tapped-sentence frame).
    func testPDFLight() {
        executionTimeAllowance = 300
        setAppearance(dark: false)
        pdfReader()
    }

    /// R6 key pages: the comic reader (the drawn screenshot strip).
    func testComicLight() {
        executionTimeAllowance = 300
        setAppearance(dark: false)
        comicReader()
    }

    // MARK: 书架

    private func launchFixture(empty: Bool = false, openLearning: Bool = false, usage: Bool = false) {
        app?.terminate()
        app = XCUIApplication()
        var arguments = [
            "--jerreader-learning-ui-fixture",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
        ]
        if empty { arguments.append("--jerreader-learning-ui-empty") }
        if openLearning { arguments.append("--jerreader-learning-ui-open") }
        if usage { arguments += ["--jerreader-standalone-translator-ui-test", "--jerreader-usage-ui-fixture"] }
        if dark { arguments.append("--jerreader-learning-ui-dark") }
        app.launchArguments = arguments
        app.launch()
    }

    private func shelfWithBooks(everyState: Bool) {
        launchFixture()
        guard app.navigationBars["书架"].waitForExistence(timeout: 20) || app.buttons["导入电子书"].waitForExistence(timeout: 10) else {
            miss("library", "the shelf did not open")
            return
        }
        Thread.sleep(forTimeInterval: 1.5)
        shot("library", "default")
        shot("tabbar", "s01")
        guard everyState else { app.terminate(); return }

        // ⋯ menu, sort menu.
        if tapIfThere(app.buttons["书架更多操作"], "library-more-menu") {
            Thread.sleep(forTimeInterval: 0.8)
            shot("library-more-menu", "s02")
            dismissMenu()
        }
        // 导入小说.
        if tapIfThere(app.buttons["导入电子书"], "library-import-sheet") {
            Thread.sleep(forTimeInterval: 1.0)
            shot("library-import-sheet", "s01")
        }

        // The cover's own menu, then 管理书籍.
        launchFixture()
        // The separate sort control and the grid tiles live on 全部小说.
        // The currently open book can be on the desk instead of a spine.
        guard tapIfThere(app.buttons["全部小说"].firstMatch, "library novels grid") else { return }
        if tapIfThere(app.buttons["排序方式"], "library-sort-menu") {
            XCTAssertTrue(app.buttons["书名"].firstMatch.waitForExistence(timeout: 5))
            shot("library-sort-menu", "s02")
            dismissMenu()
        }
        let cover = app.buttons.matching(NSPredicate(
            format: "label BEGINSWITH %@", "中日阅读练习，作者 Jerreader")).firstMatch
        if cover.waitForExistence(timeout: 15) {
            cover.press(forDuration: 1.2)
            Thread.sleep(forTimeInterval: 1.0)
            shot("library-tile-menu", "default")
            let manage = app.buttons["编辑书籍信息"].firstMatch
            if tapIfThere(manage, "library-manage-book") {
                XCTAssertTrue(app.navigationBars["管理书籍"].waitForExistence(timeout: 10))
                Thread.sleep(forTimeInterval: 0.8)
                shot("library-manage-book", "default")
            } else { XCTFail("未能从书架菜单进入管理书籍") }
        } else {
            miss("library-tile-menu", "no cover button with the fixture title")
        }

        // 批量整理, and its tag field.
        launchFixture()
        if tapIfThere(app.buttons["书架更多操作"], "library-batch-organize") {
            let batch = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "批量整理")).firstMatch
            if tapIfThere(batch, "library-batch-organize batch item") {
                _ = app.navigationBars["批量整理"].waitForExistence(timeout: 5)
                Thread.sleep(forTimeInterval: 1.0)
                shot("library-batch-organize", "s01")
                let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "中日阅读练习")).firstMatch
                if row.exists { row.tap() }
                Thread.sleep(forTimeInterval: 0.5)
                shot("library-batch-organize", "s02")
                // The row's centre is its label; the switch sits at the right edge.
                let tags = app.switches.matching(NSPredicate(format: "label CONTAINS %@", "追加标签")).firstMatch
                if tags.waitForExistence(timeout: 6) {
                    tags.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
                    Thread.sleep(forTimeInterval: 0.6)
                    shot("library-batch-organize", "s03")
                } else {
                    miss("library-batch-organize", "no 追加标签 switch")
                }
            }
        }

        // 漫画 shelf: its import sheet.
        launchFixture()
        let comics = app.buttons["全部漫画"].firstMatch
        if tapIfThere(comics, "library comics segment") {
            Thread.sleep(forTimeInterval: 1.0)
            shot("library", "s06")
            app.navigationBars.firstMatch.buttons.firstMatch.tap()
            if tapIfThere(app.buttons["导入漫画文件"], "library-import-sheet comics") {
                Thread.sleep(forTimeInterval: 1.0)
                shot("library-import-sheet", "s02")
            }
        }
        app.terminate()
    }

    private func emptyShelf() {
        launchFixture(empty: true)
        guard app.buttons["导入电子书"].waitForExistence(timeout: 20) else {
            miss("library", "the empty shelf did not open")
            return
        }
        Thread.sleep(forTimeInterval: 1.5)
        shot("library", "s01")
        if tapIfThere(app.buttons["全部漫画"].firstMatch, "library empty comics section") {
            Thread.sleep(forTimeInterval: 1.0)
            shot("library", "s02")
        }
        app.terminate()
    }

    // MARK: 阅读器（样书）

    private var readerSettings: XCUIElement { app.buttons["阅读设置"] }
    private var revealTop: XCUIElement { app.buttons["reader-reveal-top"] }

    private func openStandardReader() -> Bool {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        guard readerSettings.waitForExistence(timeout: 60) else {
            miss("reader-book", "the sample book did not open")
            return false
        }
        chooseLayout("标准")
        return true
    }

    private func reader(everyState: Bool) {
        guard openStandardReader() else { return }
        // Paper is a book setting, independent of system appearance.
        choosePaper(dark ? "深色" : "浅色")
        Thread.sleep(forTimeInterval: 0.8)
        shot("reader-book", "default")
        shot("reader-book", "s01")
        shot("reader-chrome-top", "default")
        shot("reader-chrome-top", "s01")
        shot("reader-chrome-bottom", "default")

        if everyState {
            chooseLayout("沉浸")
            if revealTop.exists {
                revealTop.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.8)).tap()
                waitUntilGone(revealTop, timeout: 3)
            }
            shot("reader-chrome-top", "s02")
            shot("reader-book", "s02")
            chooseLayout("标准")

            // 阅读与翻译 (the settings root).
            if tapIfThere(readerSettings, "reader-settings") {
                _ = app.navigationBars["阅读与翻译"].waitForExistence(timeout: 5)
                Thread.sleep(forTimeInterval: 1.0)
                shot("reader-settings", "default")
                shot("reader-settings", "s01")
                let done = app.navigationBars["阅读与翻译"].buttons["完成"]
                if done.exists { done.tap() }
                waitUntilGone(app.navigationBars["阅读与翻译"], timeout: 5)
            }
        }

        // 阅读导航 from the title.
        let title = app.buttons["reader-title-button"]
        if title.waitForExistence(timeout: 5) {
            title.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            let sheet = app.navigationBars["阅读导航"]
            if sheet.waitForExistence(timeout: 5) {
                Thread.sleep(forTimeInterval: 1.0)
                shot("reader-nav", "default")
                if everyState {
                    shot("reader-nav", "s01")
                    for (segment, state) in [("搜索", "s03"), ("书签", "s08"), ("批注", "s10")] {
                        let button = app.buttons[segment].firstMatch
                        if button.exists {
                            button.tap()
                            Thread.sleep(forTimeInterval: 0.8)
                            shot("reader-nav", state)
                        } else {
                            miss("reader-nav", "no \(segment) segment")
                        }
                    }
                }
                let grip = sheet.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
                grip.press(forDuration: 0.05, thenDragTo: grip.withOffset(CGVector(dx: 0, dy: 500)))
                waitUntilGone(sheet, timeout: 5)
            } else {
                miss("reader-nav", "the navigation sheet did not open")
            }
        } else {
            miss("reader-nav", "no title button")
        }
        if dark { choosePaper("浅色") }
        app.terminate()
    }

    private func translationWindow(storeShots: Bool = false) {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test",
            "--jerreader-card-ai-ui-test", "-reader.aiActionBar.hidden", "NO",
            "-translation.quickSentenceEnabled", "YES", "-reader.window.outsideTap", "closeOnly",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
        ]
        if storeShots { app.launchArguments += ["-appearance.theme-color", "ocean", "--jerreader-store-default-paper"] }
        app.launch()
        guard readerSettings.waitForExistence(timeout: 60) else {
            miss("reader-window-translation", "the sample book did not open")
            return
        }
        chooseLayout("标准")
        if storeShots {
            choosePaper(dark ? "深色" : "浅色")
            attach(dark ? "u1-glass-dark-reader" : "u1-glass-light-reader")
        }
        let page = app.webViews.firstMatch
        guard page.waitForExistence(timeout: 20) else {
            miss("reader-window-translation", "no page")
            app.terminate()
            return
        }
        let mock = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
        let points: [(CGFloat, CGFloat)] = [(0.50, 0.30), (0.46, 0.36), (0.54, 0.24), (0.42, 0.42), (0.58, 0.33), (0.38, 0.27)]
        for (x, y) in points {
            page.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
            if mock.waitForExistence(timeout: 6) { break }
        }
        if mock.exists {
            Thread.sleep(forTimeInterval: 0.8)
            if storeShots { attach(dark ? "u1-glass-dark-window" : "u1-glass-light-window") }
            else { shot("reader-window-translation", "s03") }
        } else {
            miss("reader-window-translation", "a tap on a sentence did not open the translation window")
        }
        app.terminate()
    }

    /// One A4 page of invented Japanese (no book's text), drawn with UIGraphicsPDFRenderer so it has a text layer.
    private func writeSamplePDF() throws -> URL {
        let url = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("jerreader-parity-sample.pdf")
        try? FileManager.default.removeItem(at: url)
        let bounds = CGRect(x: 0, y: 0, width: 595, height: 842)
        let style = NSMutableParagraphStyle()
        style.lineSpacing = 14
        let attributes: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 26),
            .foregroundColor: UIColor.black,
            .paragraphStyle: style,
        ]
        let text = "朝から静かな雨が降っていました。私は小さな図書館で、新しい本をゆっくり読みました。帰りに温かいお茶を買って、家へ歩きました。"
        try UIGraphicsPDFRenderer(bounds: bounds).writePDF(to: url) { context in
            context.beginPage()
            (text as NSString).draw(in: CGRect(x: 60, y: 260, width: 475, height: 420), withAttributes: attributes)
        }
        return url
    }

    private func pdfReader() {
        let sample: URL
        do {
            sample = try writeSamplePDF()
        } catch {
            miss("reader-pdf", "could not draw the sample PDF: \(error)")
            return
        }
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-pdf-path=\(sample.path)",
            "--jerreader-mock-translation-ui-test",
            "-translation.quickSentenceEnabled", "YES", "-reader.window.outsideTap", "closeOnly",
            "-reader.layoutMode", "standard",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        guard readerSettings.waitForExistence(timeout: 60) else {
            miss("reader-pdf", "the sample PDF did not open")
            app.terminate()
            return
        }
        Thread.sleep(forTimeInterval: 2)
        // Opened, no window: the frame the Android page is lined up against.
        shot("reader-pdf", "default")
        shot("reader-pdf", "s01")
        // A tap on a sentence (tap translation is on) opens the window; the page position of the text is not known
        // in advance, so a few points inside the middle band are tried.
        let mock = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
        let window = app.windows.firstMatch
        outer: for y in stride(from: 0.30, through: 0.62, by: 0.04) {
            for x in [0.42, 0.55] {
                window.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
                if mock.waitForExistence(timeout: 3) { break outer }
            }
        }
        if mock.exists {
            Thread.sleep(forTimeInterval: 0.8)
            attach("reader-pdf__s02-window__ios")
        } else {
            miss("reader-pdf", "a tap on the PDF text did not open the translation window")
        }
        app.terminate()
    }

    private func comicReader() {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-screenshot-comic-ui-test", "--jerreader-comic-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-reader.layoutMode", "standard",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        let strip = element("comic-webtoon-strip")
        guard strip.waitForExistence(timeout: 90) else {
            miss("reader-comic", "the screenshot comic did not open")
            app.terminate()
            return
        }
        Thread.sleep(forTimeInterval: 1.5)
        shot("reader-comic", "default")
        shot("reader-comic", "s02")
        shot("reader-chrome-top", "s05")
        app.terminate()
    }

    // MARK: 学习

    /// 开始复习, the first card's front (显示释义) and, after a tap on it, its back. True when the session began.
    private func reviewCardFrontAndBack() -> Bool {
        let begin = element("review-begin")
        guard begin.waitForExistence(timeout: 5), begin.isEnabled else {
            miss("learning-word-review", "开始复习 is missing or disabled")
            return false
        }
        begin.tap()
        let reveal = element("review-reveal")
        guard reveal.waitForExistence(timeout: 10) else {
            miss("learning-word-review", "no card after 开始复习")
            return true
        }
        Thread.sleep(forTimeInterval: 0.6)
        shot("learning-word-review", "s04")
        reveal.tap()
        _ = app.buttons["认识"].waitForExistence(timeout: 5)
        Thread.sleep(forTimeInterval: 0.8)
        shot("learning-word-review", "s05")
        return true
    }

    private func learning(everyState: Bool) {
        launchFixture(openLearning: true)
        guard app.navigationBars["学习"].waitForExistence(timeout: 20), element("today-start-review").waitForExistence(timeout: 10) else {
            miss("learning-today", "the learning page did not open")
            return
        }
        Thread.sleep(forTimeInterval: 1.0)
        shot("learning-today", "default")
        shot("learning-hub", "s01")
        shot("tabbar", "s02")

        tab("词句本")
        _ = app.buttons["词语"].waitForExistence(timeout: 5)
        Thread.sleep(forTimeInterval: 0.8)
        shot("learning-notebook-words", "default")
        if everyState {
            shot("learning-notebook-words", "s01")
            shot("learning-hub", "s02")
            // A word's page.
            let word = app.staticTexts["学校"].firstMatch
            if tapIfThere(word, "learning-word-detail") {
                Thread.sleep(forTimeInterval: 1.2)
                shot("learning-word-detail", "default")
                backIfThere()
            }
            // The filter and a search with nothing in it.
            let filter = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "筛选")).firstMatch
            if tapIfThere(filter, "learning-notebook-words filter menu") {
                Thread.sleep(forTimeInterval: 0.8)
                shot("learning-notebook-words", "s10")
                dismissMenu()
            }
        }
        tab("句子与台词")
        Thread.sleep(forTimeInterval: 0.6)
        shot("learning-notebook-sentences", "default")
        tab("语法")
        Thread.sleep(forTimeInterval: 0.6)
        shot("learning-notebook-grammar", "default")
        if everyState {
            let note = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "ながら")).firstMatch
            if tapIfThere(note, "learning-grammar-detail") {
                Thread.sleep(forTimeInterval: 1.0)
                shot("learning-grammar-detail", "default")
                backIfThere()
            }
        }

        tab("练习")
        _ = element("practice-words").waitForExistence(timeout: 5)
        Thread.sleep(forTimeInterval: 0.8)
        shot("learning-practice", "default")
        shot("learning-hub", "s03")
        shot("learning-practice", "s01")
        for (identifier, page) in [
            ("practice-words", "learning-word-review"), ("practice-sentences", "learning-sentence-review"),
            ("practice-cloze", "learning-sentence-cloze"), ("practice-growth", "learning-growth-report"),
        ] {
            let row = element(identifier)
            guard row.waitForExistence(timeout: 5) else { miss(page, "no row \(identifier)"); continue }
            row.tap()
            Thread.sleep(forTimeInterval: 1.2)
            shot(page, "default")
            // R6: 开始复习 on the word cards, front then flipped (s04, s05).
            let startedReview = page == "learning-word-review" && reviewCardFrontAndBack()
            if app.navigationBars.buttons.firstMatch.exists {
                app.navigationBars.buttons.firstMatch.tap()
                _ = element("practice-words").waitForExistence(timeout: 5)
                // A running group may need a second step back to the practice list.
                if startedReview, !element("practice-words").exists, app.navigationBars.buttons.firstMatch.exists {
                    app.navigationBars.buttons.firstMatch.tap()
                    _ = element("practice-words").waitForExistence(timeout: 5)
                }
            }
        }

        // 一键出题: its range page.
        let quiz = element("practice-quiz")
        if tapIfThere(quiz, "learning-practice-ai") {
            Thread.sleep(forTimeInterval: 1.2)
            shot("learning-practice-ai", "default")
            shot("learning-practice-ai", "s01")
            if app.navigationBars.buttons.firstMatch.exists {
                app.navigationBars.buttons.firstMatch.tap()
                _ = element("practice-words").waitForExistence(timeout: 5)
            }
        }

        tab("翻译")
        Thread.sleep(forTimeInterval: 1.0)
        shot("learning-translate-word", "default")
        shot("learning-hub", "s04")
        app.terminate()

        if everyState {
            launchFixture(empty: true, openLearning: true)
            if app.navigationBars["学习"].waitForExistence(timeout: 20) {
                Thread.sleep(forTimeInterval: 1.0)
                shot("learning-today", "s02")
                shot("learning-hub", "s05")
                tab("词句本")
                Thread.sleep(forTimeInterval: 0.8)
                shot("learning-notebook-words", "s02")
                tab("练习")
                Thread.sleep(forTimeInterval: 0.8)
                shot("learning-practice", "s02")
            }
            app.terminate()
        }
    }

    // MARK: 设置

    private func settings(everyState: Bool) {
        launchFixture(empty: true, usage: true)
        guard app.navigationBars["学习"].waitForExistence(timeout: 20) else {
            miss("settings-home", "the app did not open")
            return
        }
        let settingsTab = element("dock-设置")
        if settingsTab.exists { settingsTab.tap() }
        else { app.tabBars.buttons["设置"].tap() }
        guard app.navigationBars["设置"].waitForExistence(timeout: 5) else {
            miss("settings-home", "no settings page")
            return
        }
        Thread.sleep(forTimeInterval: 1.0)
        shot("settings-home", "default")
        shot("tabbar", "s03")
        shot("settings-home", "s01")

        openRow("themeSettingsLink", "界面主题", "settings-theme")
        Thread.sleep(forTimeInterval: 1.0)
        shot("settings-theme", "default")
        shot("settings-theme", "s01")
        shot("settings-theme", "s06")
        if everyState {
            for _ in 0 ..< 2 { app.swipeUp() }
            Thread.sleep(forTimeInterval: 0.6)
            shot("settings-theme", "lower")
        }
        backIfThere()

        openRow("readerDefaultsLink", "默认阅读排版", "settings-reader-defaults")
        Thread.sleep(forTimeInterval: 1.0)
        shot("settings-reader-defaults", "default")
        backIfThere()

        openRow("translationSettingsLink", "翻译与 AI", "settings-translation")
        Thread.sleep(forTimeInterval: 1.0)
        shot("settings-translation", "default")
        shot("settings-translation", "s01")
        // 学习与 AI (2.10.0): a row of this page.
        let learningAI = element("learningAISettingsLink")
        if !learningAI.exists { app.swipeUp() }
        if tapIfThere(learningAI, "settings-learning-ai") {
            Thread.sleep(forTimeInterval: 1.2)
            shot("settings-learning-ai", "default")
            backIfThere()
        }
        let offline = app.buttons["离线资源"].firstMatch
        if !offline.exists { app.swipeUp() }
        if tapIfThere(offline, "settings-offline") {
            Thread.sleep(forTimeInterval: 1.2)
            shot("settings-offline", "default")
            backIfThere()
        }
        backIfThere()

        openRow("aiModelsSettingsLink", "AI 大模型", "settings-ai-models")
        Thread.sleep(forTimeInterval: 1.5)
        shot("settings-ai-models", "default")
        shot("settings-ai-models", "s01")
        if everyState {
            sheet("aiHelpButton", "ai-models-info-sheet", "default", close: "closeAIHelp")
            sheet("switchModelButton", "ai-models-switch-sheet", "default", close: "closeModelSwitcher")
            sheet("addProviderButton", "ai-add-provider", "default", close: "cancelAddProvider")
        }
        // A provider's page, and the usage page.
        let provider = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "provider-")).firstMatch
        if tapIfThere(provider, "ai-provider-detail") {
            Thread.sleep(forTimeInterval: 1.2)
            shot("ai-provider-detail", "default")
            backIfThere()
        }
        let usage = element("usageSummaryRow")
        if tapIfThere(usage, "ai-usage") {
            Thread.sleep(forTimeInterval: 1.2)
            shot("ai-usage", "default")
            backIfThere()
        }
        backIfThere()

        openRow("backupSettingsLink", "备份与恢复", "settings-backup")
        Thread.sleep(forTimeInterval: 1.2)
        shot("settings-backup", "default")
        // 翻译缓存 section, further down the same page.
        let cacheLimit = element("cache-limit")
        for _ in 0 ..< 3 where !cacheLimit.isHittable { app.swipeUp() }
        if cacheLimit.exists {
            Thread.sleep(forTimeInterval: 0.6)
            shot("settings-translation-cache", "default")
        } else {
            miss("settings-translation-cache", "no cache-limit row on the backup page")
        }
        backIfThere()
        openRow("privacySettingsLink", "数据与隐私", "settings-privacy")
        Thread.sleep(forTimeInterval: 1.0)
        shot("settings-privacy", "default")
        backIfThere()
        openRow("guideSettingsLink", "操作指南", "settings-guide")
        Thread.sleep(forTimeInterval: 1.0)
        shot("settings-guide", "default")
        app.terminate()
    }

    private func openRow(_ identifier: String, _ title: String, _ page: String) {
        var row = element(identifier)
        if !row.waitForExistence(timeout: 5) {
            row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
        }
        if !tapIfThere(row, page) { return }
        _ = app.navigationBars.firstMatch.waitForExistence(timeout: 5)
    }

    /// Opens a sheet by the control's identifier, takes it, closes it.
    private func sheet(_ opener: String, _ page: String, _ state: String, close: String) {
        let button = element(opener)
        guard tapIfThere(button, page) else { return }
        Thread.sleep(forTimeInterval: 1.2)
        shot(page, state)
        let closer = element(close)
        if closer.exists { closer.tap() } else {
            let grip = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.12))
            grip.press(forDuration: 0.05, thenDragTo: grip.withOffset(CGVector(dx: 0, dy: 500)))
        }
        Thread.sleep(forTimeInterval: 0.8)
    }

    // MARK: Driving

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private func tab(_ title: String) {
        let button = app.buttons[title]
        if button.waitForExistence(timeout: 5) { button.tap() } else { miss("tab", "no segment \(title)") }
    }

    @discardableResult
    private func tapIfThere(_ target: XCUIElement, _ what: String) -> Bool {
        guard target.waitForExistence(timeout: 6) else {
            miss(what, "control not found")
            return false
        }
        target.tap()
        return true
    }

    private func backIfThere() {
        let back = app.navigationBars.buttons.firstMatch
        if back.exists { back.tap() }
        Thread.sleep(forTimeInterval: 0.6)
    }

    /// A pop-up menu closes on a tap in the dimmed part of the screen.
    private func dismissMenu() {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.62)).tap()
        Thread.sleep(forTimeInterval: 0.6)
    }

    private func waitUntilGone(_ element: XCUIElement, timeout: TimeInterval) {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        _ = XCTWaiter.wait(for: [gone], timeout: timeout)
    }

    private func miss(_ page: String, _ why: String) {
        misses.append("\(page): \(why)")
    }

    /// `<page>__<state>__ios`; the dark pass adds `-dark` to the state.
    private func shot(_ page: String, _ state: String) {
        attach("\(page)__\(state)\(dark ? "-dark" : "")__ios")
    }

    private func attach(_ name: String, wholeScreen: Bool = false) {
        Thread.sleep(forTimeInterval: 0.8)
        // The landscape iPad app crop can stop at the portrait width and leave
        // a black strip. Preserve the full physical display, including its sidebar.
        let landscapePad = UIDevice.current.userInterfaceIdiom == .pad && XCUIDevice.shared.orientation.isLandscape
        let attachment = XCTAttachment(screenshot: (wholeScreen || landscapePad) ? XCUIScreen.main.screenshot() : app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        taken += 1
    }

    private func chooseLayout(_ title: String) {
        guard readerSettings.waitForExistence(timeout: 10) else { miss("reader", "no 阅读设置 for layout"); return }
        readerSettings.tapReaderChrome(in: app, revealingWith: revealTop)
        let sheet = app.navigationBars["阅读与翻译"]
        guard sheet.waitForExistence(timeout: 5) else { miss("reader", "settings sheet did not open"); return }
        let segment = app.buttons[title == "沉浸" ? "readerLayout-immersive" : "readerLayout-standard"]
        for _ in 0 ..< 4 {
            if segment.isHittable { break }
            app.swipeUp()
        }
        if segment.isHittable { segment.tap() } else { miss("reader", "界面布局 not reachable") }
        sheet.buttons["完成"].tap()
        waitUntilGone(sheet, timeout: 5)
    }

    private func choosePaper(_ title: String) {
        guard readerSettings.waitForExistence(timeout: 10) else { miss("reader", "no 阅读设置 for paper"); return }
        readerSettings.tapReaderChrome(in: app, revealingWith: revealTop)
        let sheet = app.navigationBars["阅读与翻译"]
        guard sheet.waitForExistence(timeout: 5) else { miss("reader", "settings sheet did not open"); return }
        let swatch = app.buttons["\(title)背景"]
        var nudges = 0
        while nudges < 14, !swatch.isHittable {
            // Move one visible sheet at a time. Hold the end so inertia
            // cannot carry the swatches past the top of the sheet.
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.82))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.24))
            from.press(forDuration: 0.05, thenDragTo: to, withVelocity: .fast, thenHoldForDuration: 0.25)
            nudges += 1
        }
        if swatch.isHittable { swatch.tap() } else { miss("reader", "the \(title) paper not reachable") }
        sheet.buttons["完成"].tap()
        waitUntilGone(sheet, timeout: 5)
    }
}
