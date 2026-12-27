import XCTest

/// The UI-test bundle's principal class (Info-stamp.plist, NSPrincipalClass),
/// made once when the bundle is loaded: it says which build this bundle is and
/// when its binary was written (brief-r2-stamp.md). The app it drives is a
/// separate process; its stamp is the one the safe entry reads off the built
/// Jerreader.app, so APP is "-" here.
@objc(JerreaderUITestStampObserver)
final class JerreaderUITestStampObserver: NSObject {
    override init() {
        super.init()
        let bundle = Bundle(for: JerreaderUITestStampObserver.self)
        let own = bundle.object(forInfoDictionaryKey: "JerreaderBuildStamp") as? String ?? ""
        let written = (try? bundle.executableURL?.resourceValues(forKeys: [.contentModificationDateKey])
            .contentModificationDate)?.timeIntervalSince1970 ?? 0
        let line = "JERREADER_TEST_STAMP=\(own.isEmpty ? "none" : own) APP=- XCTEST_MTIME=\(Int(written))"
        print(line)
        FileHandle.standardError.write(Data((line + "\n").utf8))
    }
}

/// 2.10.0 R2 (L-I1): the import page that stays open on a wrong pick (R1-导入-1),
/// and 删模型 taking "已添加 …" away (SPEC 2.6). Each test stays well under the
/// runner's cap.
@MainActor
final class JerreaderR2UITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private func attach(_ name: String) {
        Thread.sleep(forTimeInterval: 0.6)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    // MARK: 导入页

    /// 选择 PDF 文件 answers with a file that is not a PDF (the launch argument
    /// stands in for the system picker). The page stays open, says why in one
    /// line, and the line goes when another format is chosen.
    func testAWrongPickKeepsTheImportPageOpenAndSaysWhy() {
        executionTimeAllowance = 150
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-import-wrong-pick-ui-test", "-library.directoryMode", "NO",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-AppleInterfaceStyle", "Light", "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(app.buttons["全部小说"].waitForExistence(timeout: 20))
        app.buttons["导入电子书"].tap()
        let page = app.navigationBars["导入小说"]
        XCTAssertTrue(page.waitForExistence(timeout: 5))
        let note = app.staticTexts["选到不支持的文件时会提示，不会导入。"]
        XCTAssertTrue(note.waitForExistence(timeout: 5), "the footnote of 2.10.0")
        XCTAssertFalse(
            app.staticTexts["系统文件选择器里，其他格式的文件会变灰、不能选。"].exists, "the old footnote is gone"
        )
        XCTAssertFalse(element("import-pick-problem").exists, "nothing is wrong before a pick")

        app.buttons["只选 PDF 文件"].tap()
        let choose = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "选择 PDF 文件")).firstMatch
        XCTAssertTrue(choose.waitForExistence(timeout: 5))
        XCTAssertTrue(
            choose.label.contains("选到不支持的文件时会提示，不会导入。"),
            "the card says the same sentence: \(choose.label)"
        )
        let problem = element("import-pick-problem")
        XCTAssertTrue(problem.waitForExistence(timeout: 5), "a wrong pick is answered on the page")
        XCTAssertEqual(problem.label, "这不是 PDF 文件，请重新选择。")
        XCTAssertTrue(page.exists, "the import page stays open")
        attach("ios-import-wrong-pick-light")

        // A second wrong pick says it again, on the same page.
        choose.tap()
        XCTAssertTrue(problem.waitForExistence(timeout: 5))
        XCTAssertTrue(page.exists)

        // Another format: the old complaint is not about it.
        app.buttons["只选 EPUB 文件"].tap()
        XCTAssertTrue(problem.waitForNonExistence(timeout: 5), "choosing another format clears the line")
        app.terminate()
    }

    func testMultiplePicksShowCountsAndStayOnShelf() {
        executionTimeAllowance = 150
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-import-batch-ui-test", "-library.directoryMode", "NO",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES"
        ]
        app.launch()
        defer { app.terminate() }
        for round in 1...2 {
            XCTAssertTrue(app.buttons["全部小说"].waitForExistence(timeout: 20))
            app.buttons["导入电子书"].tap()
            XCTAssertTrue(app.navigationBars["导入小说"].waitForExistence(timeout: 8))
            let choose = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "选择文档")).firstMatch
            XCTAssertTrue(choose.waitForExistence(timeout: 5))
            if !choose.isHittable { app.swipeUp() }
            choose.tap()
            let result = app.alerts["导入完成"]
            XCTAssertTrue(result.waitForExistence(timeout: 30))
            let counts = round == 1 ? "成功 2 本，重复 1 本，失败 1 本。" : "成功 0 本，重复 3 本，失败 1 本。"
            XCTAssertTrue(result.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", counts)).firstMatch.exists)
            attach("ios-import-summary-\(round)")
            result.buttons["好"].tap()
            XCTAssertTrue(result.waitForNonExistence(timeout: 5))
            XCTAssertTrue(app.buttons["全部小说"].exists)
            for title in ["清晨", "黄昏"] {
                XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", title))
                    .firstMatch.waitForExistence(timeout: 5))
            }
            attach("ios-import-shelf-\(round)")
        }
    }

    // MARK: AI 大模型

    /// A model added by hand is announced on the provider's page ("已添加 …");
    /// once that model is deleted the page no longer says so.
    func testDeletingAModelTakesTheAddedNoticeAway() {
        executionTimeAllowance = 150
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-standalone-translator-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-AppleInterfaceStyle", "Light", "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 20))
        app.primaryDestination("设置").tap()
        let link = element("aiModelsSettingsLink")
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 5))
        element("provider-deepSeek").tap()
        XCTAssertTrue(app.navigationBars["DeepSeek"].waitForExistence(timeout: 5))

        let name = "r2-notice-model"
        let addButton = element("addModelButton")
        // A long List builds its rows lazily: scroll until the button is there.
        for _ in 0 ..< 8 where !(addButton.exists && addButton.isHittable) { app.swipeUp() }
        XCTAssertTrue(addButton.waitForExistence(timeout: 5))
        addButton.tap()
        let field = element("modelField")
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        element("addTypedModelButton").tap()
        let notice = app.staticTexts["已添加 \(name)。"]
        XCTAssertTrue(notice.waitForExistence(timeout: 5), "adding a model is announced on the provider's page")
        attach("ios-ai-provider-added-notice")

        let model = element("model-" + name)
        XCTAssertTrue(model.waitForExistence(timeout: 5))
        model.tap()
        XCTAssertTrue(app.navigationBars["模型"].waitForExistence(timeout: 5))
        let delete = element("deleteModelButton")
        for _ in 0 ..< 8 where !(delete.exists && delete.isHittable) { app.swipeUp() }
        XCTAssertTrue(delete.waitForExistence(timeout: 5))
        delete.tap()
        let confirm = app.buttons["删除"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 5), "删除 asks first")
        confirm.tap()
        XCTAssertTrue(app.navigationBars["DeepSeek"].waitForExistence(timeout: 5), "back on the provider's page")
        XCTAssertTrue(model.waitForNonExistence(timeout: 5), "the model is gone from the list")
        XCTAssertTrue(notice.waitForNonExistence(timeout: 5), "the notice about a model that is gone goes with it")
        attach("ios-ai-provider-after-delete")
        app.terminate()
    }
}

/// 2.10.0 R2 (R1 遗留 6): the selection matrix on the developer's own real
/// Japanese book (the one placed in the app's tmp/JerreaderUITestBook.epub, as
/// for the other real-book tests; skipped without it): five lines (five columns
/// in vertical text) selected with furigana on, horizontal and vertical, at the
/// least (1.0) and the most (2.2) 行间距. The launch hook selects the lines
/// with at least two rubies horizontally or one vertically, turning pages until it finds them.
/// The pictures hold the book's text: they stay on this Mac and no note or log
/// quotes them. Named `sel-<h|v>-ruby-<min|max>-5`, as Android's.
@MainActor
final class JerreaderSelectionMatrixUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testHorizontalLeastLineSpacing() throws { try run(vertical: false, spacing: "min") }
    func testHorizontalMostLineSpacing() throws { try run(vertical: false, spacing: "max") }
    func testVerticalLeastLineSpacing() throws { try run(vertical: true, spacing: "min") }
    func testVerticalMostLineSpacing() throws { try run(vertical: true, spacing: "max") }

    private func run(vertical: Bool, spacing: String) throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1" else {
            throw XCTSkip("Place a Japanese EPUB with furigana in the app's tmp/JerreaderUITestBook.epub and set JERREADER_RUN_REAL_RUBY_UI_TESTS=1")
        }
        executionTimeAllowance = 700
        // R6-T3 (R6-T1-ios-3): a column of vertical text holds about twice the characters of a
        // horizontal line, so five columns need a long paragraph with furigana and the first
        // chapter has none that sits whole on one page. The hook searches one chapter only
        // (page turning stops at its end), so without a chapter named in the environment the
        // test tries the book's chapters in turn until one has such a block.
        let named = ProcessInfo.processInfo.environment["JERREADER_RUBY_BOOK_HREF"]
        let hrefs = named.map { [$0] } ?? ["p-001", "p-003", "p-004"]
        var found = false
        var lastValue = ""
        for href in hrefs {
            app = XCUIApplication()
            app.launchArguments = [
                "--jerreader-selection-ui-test", "--jerreader-sample-book-ui-test",
                "--jerreader-selection-test-href=\(href)",
                "--jerreader-selection-orientation=\(vertical ? "publication" : "horizontal")",
                "--jerreader-test-line-height=\(spacing == "min" ? "1.0" : "2.2")",
                "--jerreader-select-five-lines",
                "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
                "-ApplePersistenceIgnoreState", "YES",
            ]
            app.launch()
            let progress = app.otherElements["selection-ui-test-progress"]
            XCTAssertTrue(progress.waitForExistence(timeout: 90), "the book must open (is it placed in tmp?)")
            // The hook writes "five-lines=<lines>/<rubies>/<characters>/<pages turned>" (or none) when it is done.
            let done = XCTNSPredicateExpectation(
                predicate: NSPredicate(format: "value CONTAINS %@", "five-lines="), object: progress
            )
            XCTAssertEqual(XCTWaiter.wait(for: [done], timeout: 150), .completed, "the five lines were never tried")
            lastValue = progress.value as? String ?? ""
            print("SELECTION-MATRIX \(vertical ? "v" : "h") \(spacing) \(href) \(lastValue.components(separatedBy: "five-lines=").last ?? "")")
            if !lastValue.contains("five-lines=none") { found = true; break }
            app.terminate()
        }
        XCTAssertTrue(found, "no block with five full lines and rubies was found in any chapter tried")
        // A DOM Range alone isn't evidence: a pending page turn can clear
        // the visible outline after the script has already counted five lines.
        Thread.sleep(forTimeInterval: 1.5)
        let highlight = app.otherElements["epub-base-selection-highlight"]
        let painted = highlight.waitForExistence(timeout: 5)
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "sel-\(vertical ? "v" : "h")-ruby-\(spacing)-5"
        shot.lifetime = .keepAlways
        add(shot)
        XCTAssertTrue(painted && highlight.exists, "Five-line selection must still be visible after capture")
        let bounds = highlight.frame.intersection(app.frame)
        XCTAssertFalse(bounds.isEmpty)
        let counts = lastValue.components(separatedBy: "five-lines=").last?
            .prefix { $0 != ";" }.split(separator: "/").compactMap { Int($0) } ?? []
        guard counts.count == 4 else { return XCTFail("Missing five-line geometry counts") }
        XCTAssertEqual(counts[0], 5)
        XCTAssertGreaterThanOrEqual(counts[1], vertical ? 1 : 2)
        app.terminate()
    }
}
