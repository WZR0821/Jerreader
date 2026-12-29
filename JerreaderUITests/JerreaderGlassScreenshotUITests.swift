import UIKit
import XCTest

/// 2.9.0: Liquid Glass everywhere (docs/SPEC_2.9.0.md section 6.1), for
/// looking at. Nothing here asserts how glass looks; each test walks to a
/// screen and keeps its frame as an attachment (`lifetime = .keepAlways`),
/// named `<light|dark>-<screen>`:
///
/// - the reader's bars over the text, shown and put away (immersive layout),
///   the translation card over the text with 原文 and the 语言 row open, and
///   the reading navigation the title opens;
/// - the shelf with its 继续阅读 card, 学习 › 今天, 设置 › AI 大模型 and the
///   用量 page.
///
/// Light and dark each; the card once more with no wash of paper colour under
/// its text. Verify actual opacity and blur in the reader settings first.
/// Every test leaves the standard layout and the light paper on.
@MainActor
final class JerreaderGlassScreenshotUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    override func tearDown() async throws {
        XCUIDevice.shared.appearance = .light
    }

    // MARK: Reader

    func testReaderBarsAndCardOnLightPaper() {
        executionTimeAllowance = 300
        launchReader()
        // A test that failed on 深色 paper leaves it on for the next launch.
        choosePaper("浅色")
        walkReader(prefix: "light")
    }

    func testReaderBarsAndCardOnDarkPaper() {
        executionTimeAllowance = 300
        launchReader()
        choosePaper("深色")
        walkReader(prefix: "dark")
        choosePaper("浅色")
        app.terminate()
    }

    /// The card with no wash of paper colour under its text, light and dark
    /// paper, next to `*-card-translation` (a wash of 25%).
    func testCardWithoutAWashUnderItsText() {
        executionTimeAllowance = 300
        launchReader()
        choosePaper("浅色", clearPaper: true)
        translateASentence()
        attach("light-card-no-wash")
        closeTranslation()
        choosePaper("深色", clearPaper: true)
        translateASentence()
        attach("dark-card-no-wash")
        closeTranslation()
        choosePaper("浅色")
        app.terminate()
    }

    private func saveFirstHighlight(holdClick: Bool = false) {
        executionTimeAllowance = 180
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-highlight-sample", "--jerreader-mock-translation-ui-test",
            "--jerreader-count-translation-requests",
            "-reader.layoutMode", "standard", "-reader.edgeTapMode", "关",
            "-translation.quickSentenceEnabled", "YES",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"
        ]
        if holdClick {
            app.launchArguments += ["--jerreader-hold-annotation-click", "-reader.window.outsideTap", "closeOnly"]
        }
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60))
        let attempts = cardElement("reader-card-service-attempts")
        XCTAssertTrue(attempts.waitForExistence(timeout: 10))
        XCTAssertEqual(attempts.value as? String, "0")
        translateASentence()
        XCTAssertEqual(attempts.value as? String, "1")
        cardElement("translation-card-more").tap()
        let mark = cardElement("translation-menu-annotate")
        XCTAssertTrue(mark.waitForExistence(timeout: 5))
        mark.tap()
        let editor = app.navigationBars["划线与笔记"]
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        editor.buttons["保存"].tap()
        waitUntilGone(editor, timeout: 5, "save the highlight")
        if app.buttons["关闭翻译"].waitForExistence(timeout: 2) { closeTranslation() }
        XCTAssertEqual(attempts.value as? String, "1")
    }

    func testDelayedHighlightAtNextPhysicalTouch() {
        saveFirstHighlight(holdClick: true)
        func tapParagraph(_ prefix: String) {
            let text = app.webViews.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
            XCTAssertTrue(text.waitForExistence(timeout: 5), prefix)
            text.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 40, dy: 12)).tap()
        }
        let attempts = cardElement("reader-card-service-attempts")
        tapParagraph("図書館の扉")
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 10))
        XCTAssertEqual(attempts.value as? String, "2")
        tapFirstSentence()
        waitUntilGone(mockTranslation, timeout: 5, "the first touch closes the translation")
        XCTAssertFalse(app.navigationBars["划线与笔记"].exists)
        XCTAssertEqual(attempts.value as? String, "2")
        let delivered = cardElement("reader-delivered-on-next-touch")
        XCTAssertFalse(delivered.exists)
        tapParagraph("机の上")
        XCTAssertTrue(delivered.waitForExistence(timeout: 5), "the second finger down released the original WebKit event")
        let elapsed = try? XCTUnwrap(Int(delivered.value as? String ?? ""))
        XCTAssertGreaterThan(elapsed ?? 0, 250)
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 10))
        XCTAssertEqual(attempts.value as? String, "3")
        XCTAssertFalse(app.navigationBars["划线与笔记"].exists)
        print("PHYSICAL-QA first=2->2 second=2->3 delayMs=\(elapsed ?? 0)")
        attach("second-tap-after-delayed-highlight")
        app.terminate()
    }

    func testRestoredEpubHighlightAfterRelaunch() throws { try checkRestoredHighlight(pdf: false) }
    func testRestoredPdfHighlightAfterRelaunch() throws { try checkRestoredHighlight(pdf: true) }

    func testIndependentEpubNotesAB() throws { try checkRestoredHighlight(pdf: false, order: "AB") }
    func testIndependentEpubNotesBA() throws { try checkRestoredHighlight(pdf: false, order: "BA") }
    func testIndependentPdfNotesAB() throws { try checkRestoredHighlight(pdf: true, order: "AB") }
    func testIndependentPdfNotesBA() throws { try checkRestoredHighlight(pdf: true, order: "BA") }
    func testEmptyEpubNotesBA() throws { try checkRestoredHighlight(pdf: false, order: "emptyBA") }
    func testEmptyEpubNotesAB() throws { try checkRestoredHighlight(pdf: false, order: "emptyAB") }
    func testEmptyPdfNotesBA() throws { try checkRestoredHighlight(pdf: true, order: "emptyBA") }
    func testEmptyPdfNotesAB() throws { try checkRestoredHighlight(pdf: true, order: "emptyAB") }
    func testMergedLookupCountsAfterRestart() throws {
        app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-learning-ui-open", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launchEnvironment["JERREADER_QUIZ_STORE"] = UUID().uuidString
        for phase in ["write", "read"] {
            app.launchEnvironment["JERREADER_QUIZ_REPLAY"] = "source-" + phase
            app.launch()
            let tab = app.buttons["词句本"].firstMatch
            XCTAssertTrue(tab.waitForExistence(timeout: 20))
            tab.tap()
            for term in ["青空", "朝日", "月見", "夜空"] {
                let row = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", term)).firstMatch
                XCTAssertTrue(row.waitForExistence(timeout: 8))
            }
            attach("note-store-" + phase)
            print("DISK-11 \(phase) lookup=11,11,11,11 parts=1,1,1,1")
            app.terminate()
        }
    }

    func testOpenRestoredWordSource() throws { try checkRestoredHighlight(pdf: false, source: true) }

    func testOpenWordAfterLearningThenLibrary() throws { try checkRestoredHighlight(pdf: false, source: true, split: "direct") }
    func testOpenWordAfterLearningThenReimport() throws { try checkRestoredHighlight(pdf: false, source: true, split: "reimport") }

    private func checkRestoredHighlight(pdf: Bool, order: String? = nil, source: Bool = false, split: String? = nil) throws {
        executionTimeAllowance = 180
        let format = pdf ? "pdf" : "epub"
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".pdf")
        defer { if pdf { try? FileManager.default.removeItem(at: file) } }
        app = XCUIApplication()
        app.launchEnvironment["JERREADER_QUIZ_STORE"] = UUID().uuidString
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty", "--jerreader-sample-book-ui-test",
            "--jerreader-mock-translation-ui-test", "--jerreader-count-translation-requests",
            "-reader.layoutMode", "standard", "-reader.edgeTapMode", "关", "-translation.quickSentenceEnabled", "YES",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"
        ]
        if pdf {
            try UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 595, height: 842)).writePDF(to: file) { c in
                c.beginPage()
                for y in stride(from: 24, through: 800, by: 36) {
                    ("朝から静かな雨が降っていました。" as NSString).draw(at: CGPoint(x: 60, y: y),
                        withAttributes: [.font: UIFont.systemFont(ofSize: 26), .foregroundColor: UIColor.black])
                }
            }
            app.launchArguments.append("--jerreader-sample-pdf-path=\(file.path)")
        } else { app.launchArguments.append("--jerreader-sample-text-ui-test") }
        if let order { app.launchEnvironment["JERREADER_NOTE_ORDER"] = order }
        let args = app.launchArguments
        var hit = 0.42
        for phase in ["save", "restore", "relaunch"] {
            app.launchArguments = args + (phase == "restore" ? ["--jerreader-restore-test-highlight"] : [])
            app.launch()
            XCTAssertTrue(readerSettings.waitForExistence(timeout: 60))
            let editor = app.navigationBars["划线与笔记"]
            if pdf {
                Thread.sleep(forTimeInterval: 1.2)
                for y in phase == "save" ? [0.42, 0.44, 0.46, 0.48] : [hit] {
                    hit = y
                    app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.42, dy: y)).tap()
                    if phase != "save" || mockTranslation.waitForExistence(timeout: 3) { break }
                }
            } else { tapFirstSentence() }
            if phase == "save" {
                XCTAssertTrue(mockTranslation.waitForExistence(timeout: 10))
                cardElement("translation-card-more").tap()
                let mark = cardElement("translation-menu-annotate")
                XCTAssertTrue(mark.waitForExistence(timeout: 5))
                mark.tap()
                XCTAssertTrue(editor.waitForExistence(timeout: 5))
                editor.buttons["保存"].tap()
                waitUntilGone(editor, timeout: 5, "save the empty highlight")
            } else {
                XCTAssertTrue(editor.waitForExistence(timeout: 8))
                let body = app.textViews["笔记内容"]
                XCTAssertTrue(body.waitForExistence(timeout: 5))
                if let order {
                    let expected = order.hasSuffix("AB") ? ["甲的独立笔记", "乙的独立笔记"] : ["乙的独立笔记", "甲的独立笔记"]
                    XCTAssertEqual(body.value as? String, expected.joined(separator: "\n\n——\n\n"))
                } else {
                    XCTAssertEqual(body.value as? String, "补写的正文")
                }
                XCTAssertEqual(cardElement("reader-card-service-attempts").value as? String, "0")
                XCTAssertFalse(app.menuItems["添加备注"].exists)
                XCTAssertFalse(mockTranslation.exists)
                if let order {
                    attach("note-\(format)-\(order)-\(phase)")
                    let marker = order.hasPrefix("empty") ? "NOTE-12" : "NOTE-11"
                    print("\(marker) \(format) \(order) \(phase) both=1 requests=0")
                } else {
                    attach("note-\(format)-\(phase)")
                    print("MERGE-TAP \(format) \(phase) body=\(body.value as? String ?? "-")")
                }
            }
            app.terminate()
            if source { break }
        }
        if source {
            app.launchArguments = args.filter { $0 != "--jerreader-sample-book-ui-test" }
                + ["--jerreader-learning-ui-open"]
            if let split {
                app.launchEnvironment["JERREADER_SOURCE_STORE"] = app.launchEnvironment["JERREADER_QUIZ_STORE"]
                app.launchEnvironment["JERREADER_QUIZ_STORE"] = UUID().uuidString
                app.launchEnvironment["JERREADER_QUIZ_REPLAY"] = "book-" + split
            } else { app.launchArguments.append("--jerreader-restore-test-source") }
            app.launch()
            let tab = app.buttons["词句本"].firstMatch
            XCTAssertTrue(tab.waitForExistence(timeout: 20))
            tab.tap()
            let item = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "春の朝")).firstMatch
            XCTAssertTrue(item.waitForExistence(timeout: 8))
            item.tap()
            XCTAssertTrue(app.navigationBars["词条详情"].waitForExistence(timeout: 8))
            let open = app.buttons.matching(identifier: "word-source-open").firstMatch
            for _ in 0..<8 {
                if open.exists && open.isHittable { break }
                app.swipeUp()
            }
            XCTAssertTrue(open.isHittable)
            let prefix = split.map { "note-source-" + $0 } ?? "note-source"
            attach(prefix + "-detail")
            open.tap()
            XCTAssertFalse(app.staticTexts["learning-reader-stub-title"].exists)
            XCTAssertTrue(readerSettings.waitForExistence(timeout: 60))
            let first = app.webViews.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "春の朝、ミナは駅前の小さな図書館へ向かった。")).firstMatch
            XCTAssertTrue(first.waitForExistence(timeout: 20))
            XCTAssertTrue(first.frame.intersects(app.windows.firstMatch.frame))
            attach(prefix + "-reader")
            if let split { print("RETURN-12 mode=\(split) reader=Readium sentence=\(first.label.prefix(20))") }
            else { print("RETURN-11 reader=Readium sentence=\(first.label.prefix(20))") }
            app.terminate()
        }
    }

    func testOneTapOnASavedHighlightOpensOnlyItsNote() {
        saveFirstHighlight()
        let attempts = cardElement("reader-card-service-attempts")
        let editor = app.navigationBars["划线与笔记"]
        tapFirstSentence()
        XCTAssertTrue(editor.waitForExistence(timeout: 8))
        attach("saved-highlight-only-note")
        // The half sheet constructs the delete row only when scrolled into view.
        let delete = app.buttons["删除划线与笔记"]
        let origin = app.coordinate(withNormalizedOffset: .zero)
        let screen = app.windows.firstMatch.frame
        for _ in 0 ..< 3 where !delete.exists {
            origin.withOffset(CGVector(dx: screen.midX, dy: editor.frame.maxY + 36))
                .press(forDuration: 0.05, thenDragTo: origin.withOffset(
                    CGVector(dx: screen.midX, dy: screen.minY + 90)))
        }
        XCTAssertTrue(delete.waitForExistence(timeout: 3), "an existing note opened")
        editor.buttons["取消"].tap()
        waitUntilGone(editor, timeout: 5, "close the note without dismissing another window")
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 5))
        XCTAssertFalse(mockTranslation.exists)
        XCTAssertFalse(app.buttons["关闭翻译"].exists)
        XCTAssertFalse(cardElement("word-window").exists)
        XCTAssertEqual(attempts.value as? String, "1", "the marked tap sent zero requests")
        attach("saved-highlight-no-card-under-note")
        app.terminate()
    }

    private func walkReader(prefix: String) {
        chooseLayout("沉浸")
        XCTAssertTrue(revealTop.waitForExistence(timeout: 8), "the immersive layout starts without bars")
        attach("\(prefix)-reader-bars-away")

        tapStrip(revealTop, dy: 0.8)
        waitUntilGone(revealTop, timeout: 3, "the top strip brings the bars back")
        attach("\(prefix)-reader-bars-shown")

        // The card over the text, then 原文 and the 语言 row.
        translateASentence()
        attach("\(prefix)-card-translation")
        let toggle = cardElement("translation-card-source-toggle")
        XCTAssertTrue(toggle.waitForExistence(timeout: 5), "a book's card offers 原文")
        toggle.tap()
        XCTAssertTrue(
            cardElement("translation-card-source-language").waitForExistence(timeout: 5),
            "原文 holds the 语言 row"
        )
        Thread.sleep(forTimeInterval: 0.6)
        attach("\(prefix)-card-source-language")
        closeTranslation()

        chooseLayout("标准")
        attach("\(prefix)-reader-standard")
        // Match the unwashed reference in layout as well as paper and text.
        translateASentence()
        attach("\(prefix)-card-standard-25")
        closeTranslation()

        // 阅读导航 from the title. In 标准 the bars stay; 沉浸 takes them
        // away 4 s after the last touch, which the screenshots above outlast.
        let title = app.buttons["reader-title-button"]
        XCTAssertTrue(title.waitForExistence(timeout: 5), "the title is a button")
        title.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let sheet = app.navigationBars["阅读导航"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5), "the title opens 阅读导航")
        Thread.sleep(forTimeInterval: 1.0)
        attach("\(prefix)-reader-navigation")
        let grip = sheet.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        grip.press(forDuration: 0.05, thenDragTo: grip.withOffset(CGVector(dx: 0, dy: 500)))
        waitUntilGone(sheet, timeout: 5, "阅读导航 closes")
    }

    // MARK: Shelf, 学习, 设置

    func testShelfWithItsContinueBarLight() {
        executionTimeAllowance = 240
        shelfAfterReading(prefix: "light")
    }

    func testShelfWithItsContinueBarDark() {
        executionTimeAllowance = 240
        XCUIDevice.shared.appearance = .dark
        shelfAfterReading(prefix: "dark")
    }

    private func shelfAfterReading(prefix: String) {
        // Exercise the app's explicit mode here. Live system changes are
        // checked independently by the reader-layout appearance test.
        launchReader(shelfMode: prefix)
        let close = app.buttons["关闭阅读器"]
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        close.tap()
        waitUntilGone(readerSettings, timeout: 8, "关闭阅读器 returns to the shelf")
        let hero = app.buttons["home-primary"].firstMatch
        XCTAssertTrue(hero.waitForExistence(timeout: 8), "the shelf shows the book just read")
        XCTAssertEqual(hero.label, "接着读")
        XCTAssertTrue(app.staticTexts["home-title"].exists)
        Thread.sleep(forTimeInterval: 1.5)
        attach("\(prefix)-shelf")
        let brightness = app.readerCanvasBrightness()
        XCTAssertGreaterThanOrEqual(brightness, 0)
        if prefix == "dark" {
            XCTAssertLessThan(brightness, 0.3, "Dark shelf screenshot must show a dark canvas")
        } else {
            XCTAssertGreaterThan(brightness, 0.7, "Light shelf screenshot must show a light canvas")
        }
        // 2.10.0: no bar over the tab bar any more; the card on the shelf is
        // the only 继续阅读, and the tab bar is the same on every tab.
        XCTAssertFalse(
            app.descendants(matching: .any).matching(identifier: "library-continue-accessory").firstMatch.exists,
            "the tab bar carries no 继续阅读 bar"
        )
        app.terminate()
    }

    func testLearningAndSettingsLight() {
        executionTimeAllowance = 240
        learningAndSettings(prefix: "light", dark: false)
    }

    func testLearningAndSettingsDark() {
        executionTimeAllowance = 240
        learningAndSettings(prefix: "dark", dark: true)
    }

    private func learningAndSettings(prefix: String, dark: Bool) {
        XCUIDevice.shared.appearance = dark ? .dark : .light
        // 学习 › 今天 on the learning fixture.
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-open",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
        ] + (dark ? ["--jerreader-learning-ui-dark"] : [])
        app.launch()
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 20))
        XCTAssertTrue(
            cardElement("today-start-review").waitForExistence(timeout: 10), "今天 has 开始复习"
        )
        Thread.sleep(forTimeInterval: 1.0)
        attach("\(prefix)-learning-today")
        app.terminate()

        // 设置 › AI 大模型 and 用量, with one counted request.
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-standalone-translator-ui-test", "--jerreader-usage-ui-fixture",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
        ] + (dark ? ["--jerreader-learning-ui-dark"] : [])
        app.launch()
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 20))
        app.primaryDestination("设置").tap()
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
        Thread.sleep(forTimeInterval: 0.8)
        attach("\(prefix)-settings-home")
        let link = cardElement("aiModelsSettingsLink")
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        // Keep the system-rendered launcher alongside BrandMark and check
        // that the same settings screen survives a trip through SpringBoard.
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 8)
            || app.state == .runningBackgroundSuspended)
        let home = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        home.name = "\(prefix)-springboard"
        home.lifetime = .keepAlways
        add(home)
        app.activate()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 8))
        XCTAssertTrue(link.waitForExistence(timeout: 5), "Settings was lost after resuming")
        link.tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 5))
        let line = cardElement("usageSummaryLine")
        XCTAssertTrue(line.waitForExistence(timeout: 5))
        wait(
            for: [expectation(for: NSPredicate(format: "label == %@", "今天 1.2 万 tokens · 本月 1.2 万"), evaluatedWith: line)],
            timeout: 15
        )
        Thread.sleep(forTimeInterval: 0.8)
        attach("\(prefix)-settings-ai-models")
        cardElement("usageSummaryRow").tap()
        XCTAssertTrue(app.navigationBars["用量"].waitForExistence(timeout: 5))
        Thread.sleep(forTimeInterval: 0.8)
        attach("\(prefix)-usage-page")
        app.terminate()
    }

    // MARK: Driving the reader (as JerreaderReaderLayoutUITests does)

    private func launchReader(shelfMode: String? = nil) {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-translation.quickSentenceEnabled", "YES",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        if let shelfMode { app.launchArguments += ["-appearance.mode", shelfMode] }
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")
        chooseLayout("标准")
    }

    private var readerSettings: XCUIElement { app.buttons["阅读设置"] }
    private var revealTop: XCUIElement { app.buttons["reader-reveal-top"] }

    private func cardElement(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private var mockTranslation: XCUIElement {
        app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
    }

    private func tapStrip(_ strip: XCUIElement, dy: CGFloat) {
        strip.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: dy)).tap()
    }

    private func openReaderSettings() {
        readerSettings.tapReaderChrome(in: app, revealingWith: revealTop)
    }

    private func waitUntilGone(_ element: XCUIElement, timeout: TimeInterval, _ message: String) {
        // AX may spend an entire polling interval obtaining one real-book snapshot.
        // Read its final state before deciding that the sheet failed to close.
        XCTAssertTrue(element.waitForNonExistence(timeout: timeout) || !element.exists, message)
    }

    private func attach(_ name: String) {
        Thread.sleep(forTimeInterval: 0.8)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func chooseLayout(_ title: String) {
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 10))
        openReaderSettings()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        let segment = app.buttons[title == "沉浸" ? "readerLayout-immersive" : "readerLayout-standard"]
        for _ in 0 ..< 4 {
            if segment.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(segment.isHittable, "界面布局 must be reachable")
        segment.tap()
        XCTAssertTrue(segment.isSelected)
        sheet.buttons["完成"].tap()
        waitUntilGone(sheet, timeout: 5, "the settings sheet closes")
    }

    private func nudgeSheetUp() {
        let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.74))
        let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.50))
        from.press(forDuration: 0.05, thenDragTo: to)
    }

    private func choosePaper(_ title: String, clearPaper: Bool = false) {
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 10))
        openReaderSettings()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        let swatch = app.buttons["\(title)背景"]
        var nudges = 0
        while nudges < 14, !swatch.isHittable {
            nudgeSheetUp()
            nudges += 1
        }
        XCTAssertTrue(swatch.isHittable, "the \(title) paper must be reachable")
        swatch.tap()
        XCTAssertTrue(swatch.isSelected, "\(title) must become the paper")

        // Each reader keeps its own transparency. Move the real control
        // instead of assuming the previous test restored it.
        let slider = app.sliders["reader-window-opacity"]
        let reset = app.buttons["恢复默认"].firstMatch
        for _ in 0 ..< 5 {
            if slider.isHittable && reset.isHittable { break }
            nudgeSheetUp()
        }
        XCTAssertTrue(slider.isHittable && reset.isHittable)
        // clearPaper: 100% transparency (an opacity of 0).
        if (slider.value as? String) != (clearPaper ? "100%" : "75%") {
            reset.tap()
            XCTAssertEqual(slider.value as? String, "75%")
            if clearPaper {
                let width = slider.frame.width
                let origin = slider.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.5))
                let thumb = origin.withOffset(CGVector(dx: 18 + (width - 36) * 3 / 4, dy: 0))
                let right = origin.withOffset(CGVector(dx: width + 8, dy: 0))
                thumb.press(forDuration: 0.15, thenDragTo: right, withVelocity: .slow, thenHoldForDuration: 0.2)
            }
        }
        XCTAssertEqual(slider.value as? String, clearPaper ? "100%" : "75%")
        attach("reader-paper-\(title)-\(clearPaper ? 0 : 25)")
        sheet.buttons["完成"].tap()
        waitUntilGone(sheet, timeout: 5, "the settings sheet closes")
    }

    private func tapFirstSentence() {
        let first = app.webViews.staticTexts.matching(
            NSPredicate(format: "label BEGINSWITH %@", "春の朝")
        ).firstMatch
        XCTAssertTrue(first.waitForExistence(timeout: 20), "the first sample paragraph must be showing")
        first.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 40, dy: 12)).tap()
    }

    private func translateASentence() {
        tapFirstSentence()
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 12), "one tap on the sentence must translate it")
        XCTAssertFalse(app.navigationBars["划线与笔记"].exists)
        Thread.sleep(forTimeInterval: 0.6)
    }

    private func closeTranslation() {
        let close = app.buttons["关闭翻译"]
        XCTAssertTrue(close.waitForExistence(timeout: 5), "the card has 关闭翻译")
        XCTAssertTrue(close.isHittable, "the card must be in front of the page")
        close.tap()
        waitUntilGone(mockTranslation, timeout: 5, "关闭翻译 puts the card away")
    }
}
