import UIKit
import XCTest

extension XCUIElement {
    /// In immersive mode, the whole bar hides four seconds after the touch.
    /// Resolve the control's centre while the bar is still in the element tree.
    /// A predicate wait between the two touches can outlive the bar.
    @MainActor
    func tapReaderChrome(in app: XCUIApplication, revealingWith strip: XCUIElement) {
        let centre = CGVector(dx: 0.5, dy: 0.5)
        guard strip.exists else {
            coordinate(withNormalizedOffset: centre).tap()
            return
        }
        let rect = frame
        XCTAssertFalse(rect.isEmpty)
        let origin = app.coordinate(withNormalizedOffset: .zero)
        let destination = origin.withOffset(CGVector(dx: rect.midX, dy: rect.midY))
        strip.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.8)).tap()
        destination.tap()
    }
}

/// Uses an in-memory SwiftData store. No book or learning data is overwritten.
///
/// The seed (`LearningUIFixture`): a book 中日阅读练习 and a comic 漫画练习; words
/// 食べる (学习中, due), 躊躇う (新词, two sources), 静か (熟悉), 学校 (已掌握), 猫
/// (已忽略), ドキドキ (新词, a sound effect with a comic crop) and 図書館 (history
/// only); a favorite sentence of each book; one grammar note.
@MainActor
final class JerreaderLearningUITests: XCTestCase {
    private var app: XCUIApplication!

    private func launch(
        empty: Bool = false, large: Bool = false, dark: Bool = false, standalone: Bool = false, shorter: Int = 0, locations: Bool = false
    ) {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-learning-ui-open",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"]
        if locations { app.launchArguments += ["--jerreader-cache-practice", "--jerreader-learning-locations"] }
        if standalone { app.launchArguments += ["--jerreader-standalone-translator-ui-test"] }
        if empty { app.launchArguments += ["--jerreader-learning-ui-empty"] }
        if large { app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"] }
        if dark { app.launchArguments += ["--jerreader-learning-ui-dark"] }
        if shorter > 0 { app.launchArguments += ["--jerreader-fixture-shorter=\(shorter)"] }
        app.launch()
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 20))
        if dark { assertDarkAppearance() }
    }

    private func assertDarkAppearance() {
        guard let image = app.screenshot().image.cgImage,
              let margin = image.cropping(to: CGRect(
                x: (5 * CGFloat(image.width) / app.windows.firstMatch.frame.width).rounded(.down),
                y: CGFloat(image.height / 2), width: 1, height: 1
              )) else { XCTFail("Missing rendered appearance sample"); return }
        var pixel = [UInt8](repeating: 0, count: 4)
        let rendered = pixel.withUnsafeMutableBytes { bytes -> Bool in
            guard let context = CGContext(data: bytes.baseAddress, width: 1, height: 1,
                bitsPerComponent: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue)
            else { return false }
            context.draw(margin, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            return true
        }
        XCTAssertTrue(rendered)
        XCTAssertGreaterThan(pixel[3], 200)
        XCTAssertLessThan(pixel.prefix(3).max() ?? 255, 80, "Dark mode must be present in the rendered canvas")
    }

    private func capture(_ name: String) {
        // A SwiftUI transition can still be rendering after its new AX nodes
        // exist. Preserve a settled frame rather than a blend of two pages.
        var screenshot = app.screenshot()
        var previousPixels = screenshot.pngRepresentation
        var stableFrames = 0
        let deadline = Date().addingTimeInterval(5)
        while stableFrames < 2 && Date() < deadline {
            Thread.sleep(forTimeInterval: 0.2)
            screenshot = app.screenshot()
            let pixels = screenshot.pngRepresentation
            stableFrames = pixels == previousPixels ? stableFrames + 1 : 0
            previousPixels = pixels
        }
        XCTAssertEqual(stableFrames, 2, "The page must settle before its visual reference is captured")
        let attachment = XCTAttachment(screenshot: screenshot)
        attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }

    // MARK: Finding things

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private func element(containing text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    private func shows(_ text: String, timeout: TimeInterval = 5) -> Bool {
        element(containing: text).waitForExistence(timeout: timeout)
    }

    /// `shows` for a row below the fold of a long list: scrolls down until it is in
    /// the tree, then back to the top.
    private func showsScrolling(_ text: String) -> Bool {
        let target = element(containing: text)
        var found = target.waitForExistence(timeout: 2)
        var swipes = 0
        while !found, swipes < 6 {
            app.swipeUp()
            swipes += 1
            found = target.waitForExistence(timeout: 1)
        }
        for _ in 0..<swipes { app.swipeDown() }
        return found
    }

    private func gone(_ text: String) -> Bool {
        let predicate = NSPredicate(format: "exists == false")
        let target = element(containing: text)
        let result = XCTWaiter().wait(for: [expectation(for: predicate, evaluatedWith: target)], timeout: 3)
        return result == .completed
    }

    private func tab(_ title: String) {
        let button = app.buttons[title]
        XCTAssertTrue(button.waitForExistence(timeout: 5), "tab \(title)")
        button.tap()
    }

    /// Scrolls until `target` can be touched.
    private func reveal(_ target: XCUIElement) {
        for _ in 0..<8 {
            if target.exists && target.isHittable { return }
            app.swipeUp()
        }
    }

    private func back() {
        app.navigationBars.buttons.firstMatch.tap()
    }

    /// A secondary page keeps the tab bar. iOS 26 minimizes it once a page
    /// has been scrolled down (only the current tab shows, as a small round
    /// button) and can keep it so on the next page until the next scroll up;
    /// a pull down at the top only bounces and does not count, so the page is
    /// scrolled down a little and back up first (2.8.0).
    private func assertTabBarStays(on page: String) {
        let learning = app.primaryDestination("学习")
        for _ in 0..<2 where !learning.exists {
            app.swipeUp()
            app.swipeDown()
        }
        XCTAssertTrue(learning.exists, "\(page): the tab bar is gone")
    }

    private func openMenu(_ identifier: String, choose title: String) {
        let menu = element(identifier)
        XCTAssertTrue(menu.waitForExistence(timeout: 5), identifier)
        menu.tap()
        let item = app.buttons[title].firstMatch
        XCTAssertTrue(item.waitForExistence(timeout: 3), "menu item \(title)")
        item.tap()
    }

    // MARK: 四个页签和今天

    func testFourTabsOpenOnTodayWithItsNumbers() {
        launch()
        let titles = ["今天", "词句本", "练习", "翻译"]
        var previousX: CGFloat = -1
        for title in titles {
            let button = app.buttons[title]
            XCTAssertTrue(button.waitForExistence(timeout: 5), "tab \(title)")
            XCTAssertGreaterThan(button.frame.midX, previousX, "\(title) is after the tab before it")
            previousX = button.frame.midX
        }
        XCTAssertTrue(app.buttons["今天"].isSelected, "今天 is the page it opens on")
        XCTAssertFalse(app.buttons["生词本"].exists)
        XCTAssertFalse(app.buttons["历史"].exists)

        let start = element("today-start-review")
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertEqual(start.label, "开始复习 · 5", "1 due word, 2 new words and 2 new sentences")
        XCTAssertEqual(element("today-due-new").label, "到期 1 · 新 4")
        XCTAssertEqual(element("today-ring").label, "今天已复习 0 张，共 5 张")
        XCTAssertTrue(element("continue-中日阅读练习").exists)
        XCTAssertTrue(element("practice-漫画练习").exists)
        XCTAssertTrue(shows("待复习 1 · 词句 6"), "the book: one due word; five words and a sentence")
        XCTAssertTrue(shows("待复习 0 · 词句 2"), "the comic: a sound effect and a line")
        XCTAssertEqual(element("today-new-count").label, "新收 4")
        XCTAssertFalse(element("today-repeated-count").exists)
        XCTAssertEqual(element("today-open-notebook").label, "词句本 8 · 已掌握 1")
        XCTAssertFalse(app.buttons["词语 1"].exists, "the two kind buttons moved to 练习")
        capture("ios-today")
        app.terminate()
    }

    func testTodayFitsOneScreenOnA932PointPhone() {
        // 3.0 §6: a short Today fits, while the full card box and two
        // books can scroll. Check both at a 932-point viewport.
        let shorter = max(0, Int(UIScreen.main.bounds.height.rounded()) - 932)
        launch(empty: true, shorter: shorter)
        let end = element("today-settings")
        XCTAssertTrue(element("today-empty-guide").waitForExistence(timeout: 5))
        XCTAssertTrue(end.waitForExistence(timeout: 5))
        let before = end.frame
        XCTAssertTrue(end.isHittable)
        XCTAssertLessThanOrEqual(before.maxY, app.primaryTabStrip.frame.minY - CGFloat(shorter) + 0.5)
        app.swipeUp()
        XCTAssertEqual(end.frame.minY, before.minY, accuracy: 0.5, "short content stays on one screen")
        capture("ios-today-932-short")
        app.terminate()

        launch(shorter: shorter)
        let start = element("today-start-review")
        XCTAssertTrue(start.waitForExistence(timeout: 5) && start.isHittable)
        let last = element("today-open-notebook")
        XCTAssertTrue(last.waitForExistence(timeout: 5))
        let settings = element("today-settings")
        XCTAssertTrue(settings.waitForExistence(timeout: 5))
        let barTop = app.primaryTabStrip.frame.minY - CGFloat(shorter)
        XCTAssertLessThanOrEqual(start.frame.maxY, barTop + 0.5)
        capture("ios-today-932")
        if settings.frame.maxY > barTop { app.swipeUp() }
        let footer = app.frame.maxY - CGFloat(shorter) - settings.frame.maxY
        print("TODAY-FOOTER space=\(footer) last=\(settings.frame) dock=\(barTop)")
        XCTAssertGreaterThanOrEqual(footer, 107.5, "108 pt clear of the screen edge at rest")
        XCTAssertLessThanOrEqual(settings.frame.maxY, barTop + 0.5)
        XCTAssertTrue(settings.isHittable)
        XCTAssertLessThanOrEqual(last.frame.maxY, barTop + 0.5, "the notebook is clear of the dock")
        XCTAssertTrue(last.isHittable)
        capture("ios-today-932-end")
        app.terminate()
    }

    func testTodayReviewGroupRunsFromTheSourceToTheEnd() {
        launch()
        element("today-start-review").tap()
        // Book 中日阅读练习 first (opened last): the due word, then the new one, then its sentence.
        XCTAssertTrue(app.staticTexts["食べる"].waitForExistence(timeout: 5))
        XCTAssertTrue(shows("毎朝、ご飯を食べる。"), "the front is the sentence the word was met in")
        XCTAssertTrue(shows("中日阅读练习"), "and the book")
        XCTAssertEqual(element("review-progress").label, "本组已完成 0 / 5")
        capture("ios-review-word-front")
        element("review-reveal").tap()
        XCTAssertTrue(app.staticTexts["たべる"].waitForExistence(timeout: 5))
        XCTAssertTrue(shows("每天早上吃饭。"), "the sentence's translation")
        XCTAssertTrue(element("review-open-source").exists)
        capture("ios-review-word-back")
        app.buttons["认识"].tap()

        XCTAssertTrue(app.staticTexts["躊躇う"].waitForExistence(timeout: 5))
        element("review-reveal").tap()
        app.buttons["模糊"].tap()

        XCTAssertTrue(shows("毎日、日本語の本を読む。"), "the book's sentence")
        element("review-reveal").tap()
        XCTAssertTrue(shows("每天读日语书。"))
        app.buttons["认识"].tap()

        XCTAssertTrue(app.staticTexts["ドキドキ"].waitForExistence(timeout: 5))
        XCTAssertTrue(element("review-crop").exists, "a word with a crop shows the crop")
        element("review-reveal").tap()
        app.buttons["认识"].tap()

        XCTAssertTrue(element("review-crop").waitForExistence(timeout: 5), "a line shows only its picture")
        XCTAssertFalse(app.staticTexts["胸が高鳴る…！"].exists, "the front has no text beside the crop")
        element("review-reveal").tap()
        XCTAssertTrue(shows("识字原文"))
        XCTAssertTrue(shows("心怦怦直跳"))
        app.buttons["不认识"].tap()

        XCTAssertEqual(element("review-result").label, "本组 5 张 · 认识 3 · 模糊 1 · 不认识 1")
        XCTAssertTrue(app.buttons["继续读《中日阅读练习》"].exists, "the book with most of the cards")
        XCTAssertFalse(element("review-again").exists, "nothing more to review today")
        capture("ios-review-end")
        back()
        XCTAssertTrue(element("today-finished").waitForExistence(timeout: 5))
        XCTAssertEqual(element("today-finished").label, "今天的做完了")
        XCTAssertFalse(element("today-start-review").exists, "completed groups cannot be started again")
        XCTAssertTrue(element("today-growth").isEnabled)
        XCTAssertEqual(element("today-ring").label, "今天已复习 5 张，共 5 张")
        app.terminate()
    }

    func testPracticeOnlyThisBookAndOpeningTheSource() {
        launch()
        element("practice-漫画练习").tap()
        XCTAssertTrue(element("review-book-title").waitForExistence(timeout: 5))
        XCTAssertEqual(element("review-book-title").label, "《漫画练习》")
        XCTAssertTrue(app.navigationBars["练这本"].exists)
        XCTAssertTrue(app.staticTexts["ドキドキ"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["食べる"].exists, "only this book's cards")
        XCTAssertEqual(element("review-progress").label, "本组已完成 0 / 2")
        XCTAssertTrue(element("review-crop").exists)
        capture("ios-review-comic-word")
        element("review-reveal").tap()
        XCTAssertTrue(shows("识字原文"))
        let open = element("review-open-source")
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        open.tap()
        // The fixture's books are not publications: a stand-in names where the reader was asked to open.
        XCTAssertTrue(element("learning-reader-stub").waitForExistence(timeout: 5))
        XCTAssertEqual(element("learning-reader-stub-title").label, "漫画练习")
        XCTAssertTrue(element("learning-reader-stub-region").label.hasPrefix("页 3 "), element("learning-reader-stub-region").label)
        XCTAssertTrue(element("learning-reader-stub-region").label.contains("0.12"), "the balloon to outline")
        element("learning-reader-stub-close").tap()
        XCTAssertTrue(app.buttons["认识"].waitForExistence(timeout: 5))
        app.buttons["认识"].tap()
        XCTAssertTrue(element("review-crop").waitForExistence(timeout: 5))
        element("review-reveal").tap()
        app.buttons["认识"].tap()
        XCTAssertEqual(element("review-result").label, "本组 2 张 · 认识 2 · 模糊 0 · 不认识 0")
        XCTAssertTrue(app.buttons["继续读《漫画练习》"].exists)
        app.terminate()
    }

    // MARK: 词句本

    func testNotebookSegmentsStatusBarAndFilters() {
        executionTimeAllowance = 300
        launch()
        tab("词句本")
        XCTAssertTrue(app.buttons["词语"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["句子与台词"].exists)
        XCTAssertTrue(app.buttons["语法"].exists)
        // Status bar, with its numbers.
        XCTAssertTrue(app.buttons["新词 2"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["学习中 1"].exists)
        XCTAssertTrue(app.buttons["熟悉 1"].exists)
        XCTAssertTrue(app.buttons["已掌握 1"].exists)
        XCTAssertTrue(showsScrolling("食べる"), "the row below the fold of the list")
        XCTAssertTrue(showsScrolling("在 1 本书里见过 3 次"), "躊躇う was met three times in one book")
        XCTAssertTrue(gone("猫"), "已忽略 is not in the list")
        XCTAssertTrue(gone("図書館"), "a word only in the history is not in the notebook")
        capture("ios-notebook-words")

        app.buttons["新词 2"].tap()
        XCTAssertTrue(shows("躊躇う"))
        XCTAssertTrue(shows("ドキドキ"))
        XCTAssertTrue(gone("食べる"))
        XCTAssertTrue(app.buttons["新词 2"].isSelected)
        capture("ios-notebook-status-new")
        app.buttons["新词 2"].tap()
        XCTAssertTrue(showsScrolling("食べる"), "the same button clears the filter")

        // 拟声词, 已忽略, 最近查过.
        openMenu("notebook-filter-menu", choose: "拟声词")
        XCTAssertTrue(shows("ドキドキ"))
        XCTAssertTrue(gone("躊躇う"))
        XCTAssertTrue(gone("食べる"))
        capture("ios-notebook-sound-effects")
        openMenu("notebook-filter-menu", choose: "已忽略")
        XCTAssertTrue(shows("猫"))
        XCTAssertTrue(gone("食べる"))
        XCTAssertFalse(app.buttons["新词 2"].exists, "the status bar is for the notebook's own states")
        openMenu("notebook-filter-menu", choose: "最近查过")
        XCTAssertTrue(shows("図書館"), "最近查过 is the old 历史")
        capture("ios-notebook-recent")
        openMenu("notebook-filter-menu", choose: "全部")
        XCTAssertTrue(app.buttons["新词 2"].waitForExistence(timeout: 5))

        // 句子与台词 and its 来源 menu.
        app.buttons["句子与台词"].tap()
        XCTAssertTrue(shows("毎日、日本語の本を読む。"))
        XCTAssertTrue(shows("胸が高鳴る…！"))
        XCTAssertTrue(element("learning-crop-thumbnail").exists, "the line has its crop beside it")
        XCTAssertEqual(app.buttons.matching(identifier: "notebook-open-source").count, 2, "回到原文 on both rows")
        capture("ios-notebook-sentences")
        openMenu("notebook-source-menu", choose: "漫画台词")
        XCTAssertTrue(shows("胸が高鳴る…！"))
        XCTAssertTrue(gone("毎日、日本語の本を読む。"))
        openMenu("notebook-source-menu", choose: "小说原句")
        XCTAssertTrue(shows("毎日、日本語の本を読む。"))
        XCTAssertTrue(gone("胸が高鳴る…！"))
        openMenu("notebook-source-menu", choose: "全部")

        // 语法, moved here from 练习与工具.
        app.buttons["语法"].tap()
        XCTAssertTrue(app.staticTexts["〜ながら：同时进行的动作"].waitForExistence(timeout: 5))
        capture("ios-notebook-grammar")
        app.terminate()
    }

    func testLongNotebookOriginalExpandsAndCollapses() {
        launch(locations: true)
        tab("词句本")
        app.buttons["句子与台词"].tap()
        let expand = app.buttons["展开原文"]
        XCTAssertTrue(expand.waitForExistence(timeout: 6))
        let sentence = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "やっと海が見えた。")).firstMatch
        let height = sentence.frame.height
        capture("notebook-long-before")
        expand.tap()
        let collapse = app.buttons["收起原文"]
        XCTAssertTrue(collapse.waitForExistence(timeout: 5))
        capture("notebook-long-expanded")
        XCTAssertGreaterThan(sentence.frame.height, height)
        collapse.tap()
        XCTAssertTrue(expand.waitForExistence(timeout: 5))
        capture("notebook-long-after")
        XCTAssertEqual(sentence.frame.height, height, accuracy: 1)
        app.terminate()
    }

    // A fresh in-memory library per case. Only the sentence and explanation
    // use the Mock. Word lookup, saves, notebook queries and the editor are real.
    private func translateOffline(_ text: String, word: Bool = false, sampleAnalysis: Bool = false) {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-standalone-translator-ui-test", "--jerreader-offline-result-actions",
            "-translation.sourceLanguageChoice", word ? "english" : "japanese",
            "-translation.targetLanguage", "zh-Hans", "-translation.provider", "apple",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"
        ]
        if sampleAnalysis { app.launchArguments.append("--jerreader-sample-analysis") }
        app.launch()
        let input = element("standalone-translation-input")
        XCTAssertTrue(input.waitForExistence(timeout: 20))
        if word { app.buttons["词语"].firstMatch.tap() }
        input.tap()
        input.typeText(text)
        element("standalone-translate-button").tap()
        let analyse = element("standalone-translation-analyse")
        XCTAssertTrue(analyse.waitForExistence(timeout: 15))
        XCTAssertEqual(analyse.label, "AI 结构分析")
        XCTAssertEqual(element("standalone-translation-add").exists, word)
    }

    private func resultSnapshot(_ name: String) {
        Thread.sleep(forTimeInterval: 0.5)
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "u6-" + name
        shot.lifetime = .keepAlways
        add(shot)
    }

    func testWordResultAddsOnceAndUnstarringEnablesAdd() {
        executionTimeAllowance = 210
        translateOffline("serendipity", word: true)
        let add = element("standalone-translation-add")
        let run = element("standalone-translate-button")
        let rows = app.buttons.matching(NSPredicate(format: "label CONTAINS[c] %@", "serendipity"))
        func checkNotebook() {
            tab("词句本")
            XCTAssertTrue(rows.firstMatch.waitForExistence(timeout: 6))
            XCTAssertEqual(rows.count, 1)
        }
        func checkAdded() {
            XCTAssertTrue(add.waitForExistence(timeout: 6))
            XCTAssertEqual(add.label, "已加入生词本")
            XCTAssertFalse(add.isEnabled)
        }
        XCTAssertTrue(add.isEnabled)
        XCTAssertEqual(add.label, "加入生词本")
        resultSnapshot("word-buttons")
        add.tap()
        checkAdded()
        resultSnapshot("word-added")
        checkNotebook()
        rows.firstMatch.tap()
        XCTAssertTrue(app.navigationBars["词条详情"].waitForExistence(timeout: 6))
        let count = element(containing: "最近查询 · 1 次")
        reveal(count)
        XCTAssertTrue(count.exists)
        resultSnapshot("word-count")
        app.navigationBars["词条详情"].buttons.firstMatch.tap()
        tab("翻译")
        XCTAssertTrue(run.waitForExistence(timeout: 6))
        run.tap()
        let star = app.buttons.matching(NSPredicate(format: "label == %@", "已收藏")).firstMatch
        XCTAssertTrue(star.waitForExistence(timeout: 10))
        checkAdded()
        reveal(star)
        star.tap()
        XCTAssertTrue(add.isEnabled)
        XCTAssertEqual(add.label, "加入生词本")
        resultSnapshot("word-unstarred")
        add.tap()
        checkAdded()
        checkNotebook()
        resultSnapshot("word-one-row")
    }

    func testSentenceAnalysisReportsMissingConfiguration() {
        translateOffline("雨がやんだ。")
        element("standalone-translation-analyse").tap()
        let message = element(containing: "请先在设置中设置 AI 大模型或 AI 代理")
        XCTAssertTrue(message.waitForExistence(timeout: 6))
        reveal(message)
        XCTAssertFalse(element("standalone-translation-save-grammar").exists)
        resultSnapshot("no-ai")
    }

    func testGrammarEditorSurvivesRotationAndSavesJustOnce() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        executionTimeAllowance = 210
        let device = XCUIDevice.shared
        device.orientation = .portrait
        defer { device.orientation = .portrait }
        let sentence = "雨がやんだ。"
        translateOffline(sentence, sampleAnalysis: true)
        element("standalone-translation-analyse").tap()
        let save = element("standalone-translation-save-grammar")
        XCTAssertTrue(save.waitForExistence(timeout: 10))
        reveal(save)
        resultSnapshot("sample-analysis")
        let editor = app.navigationBars["保存语法"]
        for attempt in 1 ... 2 {
            save.tap()
            XCTAssertTrue(editor.waitForExistence(timeout: 6))
            if attempt == 1 {
                for orientation: UIDeviceOrientation in [.landscapeLeft, .portrait] {
                    device.orientation = orientation
                    let wide = orientation == .landscapeLeft
                    let bounds = app.frame
                    XCTAssertEqual(bounds.width > bounds.height, wide)
                    XCTAssertTrue(editor.exists)
                    XCTAssertTrue(editor.buttons["保存"].isEnabled)
                    resultSnapshot(wide ? "editor-landscape" : "editor-portrait")
                }
            }
            editor.buttons["保存"].tap()
            XCTAssertTrue(editor.waitForNonExistence(timeout: 8))
        }
        tab("词句本")
        tab("语法")
        XCTAssertTrue(app.staticTexts[sentence].firstMatch.waitForExistence(timeout: 6))
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "label == %@", "编辑")).count, 1)
        resultSnapshot("grammar-one-entry")
    }

    func testWordDictionaryAndNewGrammarFromContext() {
        launch(locations: true)
        tab("词句本")
        let row = element(containing: "躊躇う")
        XCTAssertTrue(row.waitForExistence(timeout: 6))
        row.tap()
        XCTAssertTrue(app.navigationBars["词条详情"].waitForExistence(timeout: 5))
        XCTAssertTrue(shows("词典释义"))
        XCTAssertTrue(shows("犹豫；踌躇"))
        let examples = element(containing: "展开词典例句")
        reveal(examples)
        examples.tap()
        XCTAssertTrue(shows("他犹豫了一下。"))
        capture("dictionary-example-expanded")
        let advice = element(containing: "展开 AI 语境建议")
        reveal(advice)
        advice.tap()
        let save = app.buttons["保存到语法知识库"]
        reveal(save)
        save.tap()
        XCTAssertTrue(app.navigationBars["保存语法"].waitForExistence(timeout: 5))
        capture("grammar-new")
        app.buttons["保存"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["保存语法"].waitForNonExistence(timeout: 5))
        back()
        app.buttons["语法"].tap()
        XCTAssertTrue(shows("決断を躊躇う。"))
        XCTAssertTrue(shows("动词原形在这里表示犹豫。"))
        XCTAssertTrue(shows("中日阅读练习"))
        capture("grammar-created")
        app.terminate()
    }

    func testCacheChoosesBothExactOrigins() {
        launch(locations: true)
        tab("练习")
        XCTAssertTrue(element("practice-cache").waitForExistence(timeout: 8))
        element("practice-cache").tap()
        XCTAssertTrue(element("practice-reveal").waitForExistence(timeout: 5))
        element("practice-reveal").tap()
        for (name, locator) in [("漫画练习", "page-3.jpg"), ("中日阅读练习", "fixture-chapter.xhtml")] {
            let choose = app.buttons["选择出处"]
            XCTAssertTrue(choose.waitForExistence(timeout: 6))
            choose.tap()
            let option = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", name)).firstMatch
            XCTAssertTrue(option.waitForExistence(timeout: 5))
            option.tap()
            XCTAssertTrue(element("learning-reader-stub-locator").waitForExistence(timeout: 5))
            XCTAssertEqual(element("learning-reader-stub-title").label, name)
            XCTAssertTrue(element("learning-reader-stub-locator").label.contains(locator))
            capture("cache-source-" + locator)
            element("learning-reader-stub-close").tap()
            XCTAssertTrue(choose.waitForExistence(timeout: 6))
        }
        app.terminate()
    }

    func testExpandCollapseAcceptAndFavoriteGrammarExample() {
        launch(locations: true)
        let open = element("today-suggestions-open")
        if !open.isHittable { app.swipeUp() }
        XCTAssertTrue(open.waitForExistence(timeout: 6))
        open.tap()
        let item = element("suggestion-〜がやむ")
        XCTAssertTrue(item.waitForExistence(timeout: 5))
        let expanded = NSPredicate(format: "label CONTAINS %@", "雨がやんだ。")
        XCTAssertFalse(expanded.evaluate(with: item))
        item.tap()
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: expanded, object: item)], timeout: 5), .completed)
        capture("suggestion-expanded")
        item.tap()
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: NSCompoundPredicate(notPredicateWithSubpredicate: expanded), object: item)], timeout: 5), .completed)
        capture("suggestion-collapsed")
        item.swipeRight(velocity: .slow)
        let accept = app.buttons["存入语法库"]
        if accept.waitForExistence(timeout: 2) { accept.tap() }
        XCTAssertTrue(element("suggestions-empty").waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        tab("词句本")
        app.buttons["语法"].tap()
        XCTAssertTrue(app.staticTexts["〜がやむ"].waitForExistence(timeout: 5))
        app.buttons["收藏例句并复习"].tap()
        let saved = app.buttons["例句已收藏"]
        XCTAssertTrue(saved.waitForExistence(timeout: 6))
        XCTAssertFalse(saved.isEnabled)
        capture("grammar-example-saved")
        app.terminate()
    }

    func testGrammarSourceReturnsToTheSameNote() {
        launch()
        tab("词句本")
        app.buttons["语法"].tap()
        let open = app.buttons["回到原书原句"]
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        open.tap()
        XCTAssertTrue(element("learning-reader-stub-locator").waitForExistence(timeout: 5))
        XCTAssertEqual(element("learning-reader-stub-title").label, "中日阅读练习")
        XCTAssertTrue(element("learning-reader-stub-locator").label.contains("fixture-chapter.xhtml"))
        capture("grammar-reader-target")
        element("learning-reader-stub-close").tap()
        XCTAssertTrue(app.staticTexts["音楽を聞きながら、本を読む。"].waitForExistence(timeout: 5))
        capture("grammar-returned")
        app.terminate()
    }

    func testGrammarEditSearchAndConfirmDeletion() {
        executionTimeAllowance = 180
        launch()
        tab("词句本")
        app.buttons["语法"].tap()
        let title = app.staticTexts["〜ながら：同时进行的动作"]
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        func openEditor() -> XCUIElement {
            let edit = app.buttons["编辑"].firstMatch
            for _ in 0 ..< 3 where !edit.isHittable { app.swipeUp() }
            XCTAssertTrue(edit.isHittable)
            edit.tap()
            XCTAssertTrue(app.navigationBars["保存语法"].waitForExistence(timeout: 5))
            let tags = app.textFields.matching(NSPredicate(format: "placeholderValue == %@", "标签，用逗号分隔")).firstMatch
            XCTAssertTrue(tags.waitForExistence(timeout: 5))
            tags.tap()
            return tags
        }
        openEditor().typeText("discardxyz")
        app.navigationBars["保存语法"].buttons["取消"].tap()
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        XCTAssertTrue(gone("discardxyz"))
        openEditor().typeText("tagxyz")
        app.navigationBars["保存语法"].buttons["保存"].tap()
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        XCTAssertTrue(shows("tagxyz"))
        let field = app.textFields["grammar-search"].firstMatch
        for _ in 0 ..< 3 where !field.isHittable { app.swipeDown() }
        field.tap()
        field.typeText("tagxyzq")
        XCTAssertTrue(shows("没有找到匹配的语法"))
        field.typeText(XCUIKeyboardKey.delete.rawValue + "\n")
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        capture("ios-grammar-matched-tag")
        let remove = app.buttons["删除"].firstMatch
        for _ in 0 ..< 3 where !remove.isHittable { app.swipeUp() }
        remove.tap()
        let alert = app.alerts.firstMatch
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["取消"].tap()
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        remove.tap()
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["删除"].tap()
        XCTAssertTrue(shows("没有找到匹配的语法"))
        XCTAssertFalse(title.exists)
        capture("ios-grammar-deleted")
        app.terminate()
    }

    func testShelfStripFiltersToOneBookAndOpensItsReview() {
        launch()
        tab("词句本")
        let comicCover = element("shelf-漫画练习")
        XCTAssertTrue(comicCover.waitForExistence(timeout: 5))
        XCTAssertTrue(element("shelf-中日阅读练习").exists)
        XCTAssertTrue(element("shelf-all").exists)
        XCTAssertLessThan(element("shelf-中日阅读练习").frame.minX, comicCover.frame.minX, "the book read last is first")
        comicCover.tap()
        XCTAssertEqual(element("notebook-book-summary").label, "《漫画练习》 1 词 · 1 句 · 待复习 0")
        XCTAssertTrue(shows("ドキドキ"))
        XCTAssertTrue(gone("食べる"))
        XCTAssertTrue(app.buttons["新词 1"].exists, "the status bar counts the book's words")
        XCTAssertTrue(element("learning-crop-thumbnail").exists, "a row with a crop shows its thumbnail")
        capture("ios-notebook-book")
        element("shelf-中日阅读练习").tap()
        XCTAssertEqual(element("notebook-book-summary").label, "《中日阅读练习》 5 词 · 1 句 · 待复习 1")
        element("notebook-practice-book").tap()
        XCTAssertEqual(element("review-book-title").label, "《中日阅读练习》")
        XCTAssertTrue(app.staticTexts["食べる"].waitForExistence(timeout: 5))
        XCTAssertEqual(element("review-progress").label, "本组已完成 0 / 3", "two words and the sentence of this book")
        back()
        element("notebook-continue-book").tap()
        XCTAssertEqual(element("learning-reader-stub-title").label, "中日阅读练习")
        XCTAssertEqual(element("learning-reader-stub-locator").label, "位置 上次位置")
        element("learning-reader-stub-close").tap()
        element("shelf-all").tap()
        XCTAssertFalse(element("notebook-book-summary").exists)
        app.terminate()
    }

    func testSentenceRowOpensTheSourceAtItsPlaceAndPage() {
        launch()
        tab("词句本")
        app.buttons["句子与台词"].tap()
        XCTAssertTrue(shows("胸が高鳴る…！"))
        let open = app.buttons.matching(identifier: "notebook-open-source")
        XCTAssertEqual(open.count, 2)
        // Rows are newest first: the book's sentence was saved after the line.
        open.element(boundBy: 1).tap()
        XCTAssertEqual(element("learning-reader-stub-title").label, "漫画练习")
        XCTAssertTrue(element("learning-reader-stub-region").label.hasPrefix("页 3 "))
        XCTAssertTrue(element("learning-reader-stub-locator").label.contains("page-3.jpg"))
        element("learning-reader-stub-close").tap()
        open.element(boundBy: 0).tap()
        XCTAssertEqual(element("learning-reader-stub-title").label, "中日阅读练习")
        XCTAssertTrue(element("learning-reader-stub-locator").label.contains("fixture-chapter.xhtml"))
        element("learning-reader-stub-close").tap()
        app.terminate()
    }

    func testReaderAndSetupFromPracticeAreReachable() {
        launch()
        let resume = element("continue-中日阅读练习")
        XCTAssertTrue(resume.waitForExistence(timeout: 8))
        resume.tap()
        let title = element("learning-reader-stub-title")
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        XCTAssertEqual(title.label, "中日阅读练习")
        capture("today-resume-target")
        element("learning-reader-stub-close").tap()
        XCTAssertTrue(resume.waitForExistence(timeout: 5))
        tab("练习")
        element("practice-quiz").tap()
        XCTAssertTrue(element("quiz-setup").waitForExistence(timeout: 5))
        XCTAssertTrue(shows("翻译缓存暂无合适材料，已选收藏。"))
        let configure = element("quiz-make")
        for _ in 0 ..< 5 where !configure.isHittable { app.swipeUp() }
        XCTAssertEqual(configure.label, "配置 AI")
        configure.tap()
        let models = app.navigationBars["AI 大模型"]
        XCTAssertTrue(models.waitForExistence(timeout: 5))
        capture("practice-ai-models")
        models.swipeDown()
        XCTAssertTrue(models.waitForNonExistence(timeout: 5))
        XCTAssertTrue(configure.isEnabled)
        XCTAssertFalse(element("quiz-start-ready").exists)
        back()
        XCTAssertTrue(element("practice-quiz").waitForExistence(timeout: 5))
        app.terminate()
    }

    func testFavoriteReturnsViaRepeatedLookups() {
        launch()
        tab("词句本")
        let row = element(containing: "躊躇う")
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        row.tap()
        XCTAssertTrue(app.navigationBars["词条详情"].waitForExistence(timeout: 5))
        let star = app.buttons["已收藏"].firstMatch
        for _ in 0 ..< 4 where !star.isHittable { app.swipeUp() }
        star.tap()
        if app.navigationBars["词条详情"].exists {
            XCTAssertTrue(app.buttons["收藏"].firstMatch.waitForExistence(timeout: 5))
            back()
        }
        tab("今天")
        let repeated = element("today-repeated-count")
        XCTAssertTrue(repeated.waitForExistence(timeout: 5))
        XCTAssertEqual(repeated.label, "查过多次、还没收 1")
        let collect = app.buttons["收下 躊躇う"].firstMatch
        if !collect.isHittable { app.swipeUp() }
        capture("today-repeated-word")
        collect.tap()
        XCTAssertTrue(repeated.waitForNonExistence(timeout: 5))
        XCTAssertEqual(element("today-start-review").label, "开始复习 · 5")
        tab("词句本")
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["新词 2"].exists)
        capture("collected-back-in-notebook")
        app.terminate()
    }

    func testWordDetailMarksStatusListsSourcesAndOpensThem() {
        launch()
        tab("词句本")
        let row = element(containing: "躊躇う")
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        row.tap()
        XCTAssertTrue(app.navigationBars["词条详情"].waitForExistence(timeout: 5))
        let status = app.staticTexts.matching(identifier: "word-status").firstMatch
        XCTAssertTrue(status.waitForExistence(timeout: 5))
        XCTAssertEqual(status.label, "新词")
        capture("ios-word-detail")

        // 标为已掌握 changes the status; 恢复自动 undoes it.
        element("word-status-menu").tap()
        XCTAssertTrue(app.buttons["忽略这个词"].waitForExistence(timeout: 3))
        XCTAssertFalse(app.buttons["恢复自动"].exists, "no mark yet")
        app.buttons["标为已掌握"].tap()
        XCTAssertTrue(waitForLabel(status, "已掌握"))
        element("word-status-menu").tap()
        XCTAssertTrue(app.buttons["恢复自动"].waitForExistence(timeout: 3))
        XCTAssertFalse(app.buttons["标为已掌握"].exists)
        app.buttons["恢复自动"].tap()
        XCTAssertTrue(waitForLabel(status, "新词"))

        // 出处: newest first, the oldest tagged 初见.
        let summary = element("word-sources-summary")
        reveal(summary)
        XCTAssertEqual(summary.label, "在 1 本书里见过 3 次")
        XCTAssertEqual(app.staticTexts.matching(NSPredicate(format: "label == %@", "初见")).count, 1, "only the oldest source is 初见")
        XCTAssertTrue(shows("彼は躊躇うことなく扉を開けた。"))
        XCTAssertTrue(shows("躊躇わず走り出した。"))
        let newest = app.staticTexts["躊躇わず走り出した。"]
        let oldest = app.staticTexts["彼は躊躇うことなく扉を開けた。"]
        XCTAssertLessThan(newest.frame.minY, oldest.frame.minY, "the latest source is first")
        capture("ios-word-sources")

        // 回到原文 on a source.
        let open = app.buttons.matching(identifier: "word-source-open").firstMatch
        reveal(open)
        open.tap()
        XCTAssertEqual(element("learning-reader-stub-title").label, "中日阅读练习")
        element("learning-reader-stub-close").tap()

        // Slide a source left to delete it.
        reveal(newest)
        newest.swipeLeft()
        let delete = app.buttons["删除"]
        XCTAssertTrue(delete.waitForExistence(timeout: 3))
        capture("ios-word-source-swipe")
        delete.tap()
        XCTAssertTrue(gone("躊躇わず走り出した。"))
        XCTAssertEqual(element("word-sources-summary").label, "在 1 本书里见过 2 次")
        XCTAssertTrue(shows("彼は躊躇うことなく扉を開けた。"))
        app.terminate()
    }

    private func waitForLabel(_ target: XCUIElement, _ label: String, timeout: TimeInterval = 5) -> Bool {
        let predicate = NSPredicate(format: "label == %@", label)
        return XCTWaiter().wait(for: [expectation(for: predicate, evaluatedWith: target)], timeout: timeout) == .completed
    }

    func testComicWordDetailShowsItsCropAndSoundEffectTag() {
        launch()
        tab("词句本")
        let row = element(containing: "ドキドキ")
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        row.tap()
        XCTAssertTrue(app.navigationBars["词条详情"].waitForExistence(timeout: 5))
        let crop = element("word-source-crop")
        reveal(crop)
        XCTAssertTrue(crop.exists)
        XCTAssertLessThanOrEqual(crop.frame.height, 180.5, "a crop is at most 180 points tall")
        XCTAssertTrue(shows("拟声词"))
        XCTAssertTrue(shows("初见"))
        capture("ios-word-detail-comic")
        let open = app.buttons.matching(identifier: "word-source-open").firstMatch
        reveal(open)
        open.tap()
        XCTAssertEqual(element("learning-reader-stub-title").label, "漫画练习")
        XCTAssertTrue(element("learning-reader-stub-region").label.hasPrefix("页 3 "))
        element("learning-reader-stub-close").tap()
        app.terminate()
    }

    // MARK: 练习

    func testManageReviewPauseCancelResetAndReturn() {
        launch()
        tab("练习")
        element("practice-words").tap()
        let count = element("review-intro-count")
        XCTAssertTrue(waitForLabel(count, "本组 3 张"))
        XCTAssertTrue(shows("食べる"))
        let pause = app.buttons["暂停"].firstMatch
        pause.tap()
        XCTAssertTrue(shows("已暂停"))
        XCTAssertTrue(waitForLabel(count, "本组 2 张"))
        let reset = app.buttons["重置进度"].firstMatch
        reset.tap()
        XCTAssertTrue(app.alerts.firstMatch.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "食べる")).firstMatch.exists)
        app.buttons["取消"].firstMatch.tap()
        XCTAssertTrue(shows("已暂停"))
        capture("ios-review-paused")
        reset.tap()
        app.buttons["确认重置"].tap()
        XCTAssertTrue(shows("已暂停"))
        XCTAssertTrue(waitForLabel(count, "本组 2 张"))
        app.buttons["恢复"].firstMatch.tap()
        XCTAssertTrue(waitForLabel(count, "本组 3 张"))
        XCTAssertTrue(gone("已暂停"))
        capture("ios-review-resumed")
        back()
        tab("今天")
        XCTAssertTrue(waitForLabel(element("today-due-new"), "到期 0 · 新 5"))
        app.terminate()
    }

    /// Only the final controls shared with reading and the app's bottom inset.
    /// Never start a paid task from this suite.
    func testQuizSetupBottomControls() {
        launch()
        let make = element("today-quiz-make")
        XCTAssertTrue(make.waitForExistence(timeout: 10))
        make.tap()
        let last = app.buttons["30 题"].firstMatch
        revealQuizControl(last)
        last.tap()
        XCTAssertTrue(last.isSelected)
        capture("quiz-count-last")
        let first = app.buttons["10 题"].firstMatch
        first.tap()
        XCTAssertTrue(first.isSelected)
        app.terminate()

        launch(large: true)
        XCTAssertTrue(make.waitForExistence(timeout: 10))
        make.tap()
        let action = element("quiz-make")
        revealQuizControl(action)
        guard action.label == "配置 AI" else {
            XCTFail("Expected an unconfigured, offline fixture")
            return
        }
        capture("quiz-setup-bottom-large")
        action.tap()
        let title = app.navigationBars["AI 大模型"]
        XCTAssertTrue(title.waitForExistence(timeout: 8))
        capture("quiz-setup-opened-models")
        let handle = title.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        let bottom = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.86))
        handle.press(forDuration: 0.05, thenDragTo: bottom)
        XCTAssertTrue(title.waitForNonExistence(timeout: 6))
        revealQuizControl(action)
        capture("quiz-setup-returned")
        app.terminate()
    }

    private func revealQuizControl(_ control: XCUIElement) {
        let frame = app.windows.firstMatch.frame
        for _ in 0..<5 {
            if control.exists, control.isHittable, control.frame.maxY <= frame.maxY - 34 { break }
            app.swipeUp()
        }
        XCTAssertTrue(control.isHittable)
        XCTAssertLessThanOrEqual(control.frame.maxY, frame.maxY - 34)
    }

    func testQuizScopePreviewAndResetStayLocal() {
        executionTimeAllowance = 240
        launch()
        XCTAssertTrue(shows("翻译缓存 0 · 收藏 8"))
        element("today-quiz-make").tap()
        XCTAssertTrue(shows("翻译缓存暂无合适材料，已选收藏。"))
        func choose(_ id: String, _ label: String) {
            openMenu(id, choose: label)
            let value = element(id)
            let selected = NSPredicate(format: "value CONTAINS %@ OR label CONTAINS %@", label, label)
            XCTAssertTrue(value.waitForExistence(timeout: 5))
            XCTAssertTrue(selected.evaluate(with: value), "\(id) should show \(label), got \(value.label) / \(String(describing: value.value))")
        }
        choose("quiz-source", "翻译缓存")
        choose("quiz-source", "收藏")
        choose("quiz-book", "漫画练习")
        choose("quiz-book", "所有书籍（不限书）")
        choose("quiz-time", "近七天")
        choose("quiz-time", "不限时间")
        choose("quiz-language", "日语")
        choose("quiz-type", "词义或句意")
        let filters = ["quiz-kind-sentence", "quiz-level-N5", "quiz-state-due"]
        for filter in filters {
            let button = element(filter)
            XCTAssertTrue(button.waitForExistence(timeout: 5))
            button.tap()
            XCTAssertTrue(button.isSelected, filter)
        }
        let twenty = app.buttons["20 题"].firstMatch
        if !twenty.isHittable { app.swipeUp() }
        twenty.tap()
        XCTAssertTrue(twenty.isSelected)
        capture("ios-quiz-selected")
        element("quiz-reset-filters").tap()
        XCTAssertTrue(twenty.isSelected)
        for filter in filters { XCTAssertFalse(element(filter).isSelected) }
        XCTAssertTrue(shows("将从收藏发送 8 条材料"))
        let preview = element("quiz-preview")
        // Resetting the material list can scroll the form back to its
        // beginning. A prefetched disclosure row may still exist below the dock.
        for _ in 0 ..< 3 {
            if preview.exists && preview.isHittable && preview.frame.maxY < app.primaryTabStrip.frame.minY - 48 { break }
            app.swipeUp()
        }
        XCTAssertTrue(preview.waitForExistence(timeout: 5) && preview.isHittable)
        preview.tap()
        XCTAssertTrue(shows("释义　"))
        capture("ios-quiz-materials")
        preview.tap()
        XCTAssertTrue(gone("释义　"))
        XCTAssertTrue(element("quiz-make").isEnabled)
        XCTAssertEqual(element("quiz-make").label, "配置 AI")
        XCTAssertFalse(element("quiz-cancel").exists)
        back()
        XCTAssertTrue(element("today-quiz-make").waitForExistence(timeout: 5))
        XCTAssertFalse(element("today-quiz-start").exists)
        app.terminate()
    }

    func testPracticePageListsTheTwoReviewsClozeAndTheReport() {
        executionTimeAllowance = 300
        launch()
        tab("练习")
        for identifier in ["practice-words", "practice-sentences", "practice-cloze", "practice-growth"] {
            XCTAssertTrue(element(identifier).waitForExistence(timeout: 5), identifier)
        }
        XCTAssertFalse(app.buttons["语法知识库"].exists, "the grammar notebook moved to 词句本")
        XCTAssertTrue(shows("到期 1 · 新 2"))
        capture("ios-practice")

        // 句子与台词复习 with a scope.
        element("practice-sentences").tap()
        XCTAssertTrue(app.navigationBars["句子与台词复习"].waitForExistence(timeout: 5))
        XCTAssertEqual(element("review-intro-count").label, "本组 2 张")
        capture("ios-review-intro")
        element("review-scope").tap()
        app.buttons["漫画练习"].tap()
        XCTAssertTrue(waitForLabel(element("review-intro-count"), "本组 1 张"))
        element("review-scope").tap()
        app.buttons["全部"].tap()
        XCTAssertTrue(waitForLabel(element("review-intro-count"), "本组 2 张"))
        element("review-begin").tap()
        XCTAssertTrue(shows("毎日、日本語の本を読む。"))
        XCTAssertTrue(shows("中日阅读练习"))
        element("review-reveal").tap()
        XCTAssertTrue(shows("每天读日语书。"))
        capture("ios-review-sentence-back")
        app.buttons["认识"].tap()
        XCTAssertTrue(element("review-crop").waitForExistence(timeout: 5))
        element("review-reveal").tap()
        app.buttons["认识"].tap()
        XCTAssertTrue(element("review-result").waitForExistence(timeout: 5))
        back()

        // 词语复习, then the cloze cards and the report.
        element("practice-words").tap()
        XCTAssertTrue(app.navigationBars["词语复习"].waitForExistence(timeout: 5))
        XCTAssertEqual(element("review-intro-count").label, "本组 3 张")
        XCTAssertTrue(shows("管理复习"))
        back()
        element("practice-cloze").tap()
        XCTAssertTrue(app.navigationBars["原句挖空"].waitForExistence(timeout: 5))
        app.buttons.containing(.staticText, identifier: "毎日、日本語の本を読む。").firstMatch.tap()
        app.buttons["显示答案与译文"].tap()
        XCTAssertTrue(app.staticTexts["每天读日语书。"].waitForExistence(timeout: 5))
        capture("ios-sentence-cloze-answer")
        app.navigationBars.buttons.firstMatch.tap()
        back()
        element("practice-growth").tap()
        XCTAssertTrue(app.navigationBars["阅读成长报告"].waitForExistence(timeout: 5))
        capture("ios-growth")
        app.terminate()
    }

    func testEmptyLearningPages() {
        launch(empty: true)
        XCTAssertTrue(element("today-empty-guide").waitForExistence(timeout: 5))
        XCTAssertFalse(element("today-start-review").exists, "an empty page has no review button")
        XCTAssertTrue(app.buttons["去书架"].exists)
        capture("ios-empty-today")
        tab("词句本")
        XCTAssertTrue(shows("词语还是空的"))
        capture("ios-empty-notebook")
        app.buttons["句子与台词"].tap()
        XCTAssertTrue(shows("还没有收藏的句子"))
        app.buttons["语法"].tap()
        XCTAssertTrue(shows("还没有语法点或收藏。"))
        app.buttons["笔记"].tap()
        XCTAssertTrue(shows("在词条、收藏句或答题讲解中保存笔记后，可在这里查看。"))
        tab("练习")
        XCTAssertTrue(element("practice-words").waitForExistence(timeout: 5))
        capture("ios-empty-practice")
        element("practice-words").tap()
        XCTAssertTrue(element("review-intro-count").waitForExistence(timeout: 5))
        XCTAssertFalse(element("review-begin").isEnabled)
        capture("ios-empty-review")
        back()
        tab("今天")
        app.buttons["去书架"].tap()
        XCTAssertTrue(app.primaryDestination("书架").waitForExistence(timeout: 5))
        XCTAssertTrue(app.primaryDestination("书架").isSelected, "去书架 goes to the shelf")
        app.terminate()
    }

    func testSettingsSecondaryPages() {
        // Six pages with a dozen screenshots took 110–119 s on iOS 26, and
        // its minimized tab bar adds a scroll on some pages (2.8.0).
        executionTimeAllowance = 240
        launch(empty: true, standalone: true)
        let draftInput = app.descendants(matching: .any).matching(identifier: "standalone-translation-input").firstMatch
        XCTAssertTrue(draftInput.waitForExistence(timeout: 5))
        draftInput.tap(); draftInput.typeText("practice draft")
        app.buttons["词句本"].tap(); app.buttons["翻译"].tap()
        XCTAssertEqual(draftInput.value as? String, "practice draft")
        expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: app.keyboards.firstMatch)
        waitForExpectations(timeout: 5)
        app.primaryDestination("设置").tap()
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
        capture("ios-settings-root")
        let routes = [("界面主题", "界面主题", "theme"), ("默认阅读排版", "默认阅读排版", "reader"),
                      ("翻译与 AI", "翻译与 AI", "translation"), ("操作指南", "操作指南", "guide"),
                      ("备份与恢复", "备份中心", "backup"), ("数据与隐私", "数据与隐私", "privacy")]
        for (label, title, name) in routes {
            let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 5)); row.tap()
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5))
            assertTabBarStays(on: name)
            capture("ios-settings-" + name)
            if name == "theme" { assertThemePage() }
            if name == "reader" {
                for _ in 0..<5 {
                    if app.staticTexts["日文原版排版"].isHittable { break }
                    app.swipeUp()
                }
                capture("ios-settings-reader-lower")
            }
            if name == "guide" {
                let item = element(containing: "学习怎么用")
                for _ in 0..<14 {
                    if item.exists && item.isHittable { break }
                    app.swipeUp()
                }
                XCTAssertTrue(item.exists, "the guide describes 今天、词句本、练习、翻译")
                capture("ios-settings-guide-learning")
            }
            app.navigationBars.buttons.firstMatch.tap()
            XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
        }
        // 2.0.1: 设置 opens on its home page again after the reader has been
        // somewhere else. It used to keep whichever sub-page was open last.
        let privacy = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "数据与隐私")).firstMatch
        XCTAssertTrue(privacy.waitForExistence(timeout: 5)); privacy.tap()
        XCTAssertTrue(app.navigationBars["数据与隐私"].waitForExistence(timeout: 5))
        app.primaryDestination("学习").tap()
        XCTAssertTrue(draftInput.waitForExistence(timeout: 5))
        XCTAssertEqual(draftInput.value as? String, "practice draft")
        capture("ios-draft-restored")
        app.primaryDestination("设置").tap()
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.navigationBars["数据与隐私"].exists)
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "界面主题")).firstMatch.exists)
        capture("ios-settings-reopened")
        app.terminate()
    }

    /// 界面主题 (3.0): the five preview cards, 外观模式, 背景质感 and the
    /// way to the reader's paper. Choosing a colour moves the selection and
    /// the summary under the swatches.
    private func assertThemePage() {
        let anything = app.descendants(matching: .any)
        XCTAssertTrue(app.buttons["themeSwatch-ocean"].waitForExistence(timeout: 5))
        XCTAssertFalse(anything.matching(identifier: "themePreview").firstMatch.exists, "the 2.x preview was retired")
        for mode in ["system", "light", "dark"] {
            XCTAssertTrue(app.buttons["appearanceMode-" + mode].exists, "Missing 外观模式 option \(mode)")
        }
        XCTAssertTrue(app.buttons["appearanceMode-system"].isSelected)
        let colours = ["ocean", "amber", "wisteria", "graphite", "native"]
        for alias in ["forest", "berry", "teal", "terracotta"] {
            XCTAssertFalse(app.buttons["themeSwatch-" + alias].exists)
        }
        for (colour, title) in zip(colours, ["玻璃书店", "老图书馆", "紫藤花廊", "清水展厅", "原生"]) {
            let card = app.buttons["themeSwatch-" + colour]
            XCTAssertTrue(card.exists, "Missing theme colour \(colour)")
            XCTAssertTrue(card.label.hasPrefix(title), "Wrong preview for \(colour): \(card.label)")
            XCTAssertTrue(card.isHittable, "theme card \(colour) must be reachable on the first screen")
        }
        let ocean = app.buttons["themeSwatch-ocean"]
        let graphite = app.buttons["themeSwatch-graphite"]
        // A run that stopped half way may have left another colour chosen.
        if !ocean.isSelected {
            ocean.tap()
            expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: ocean)
            waitForExpectations(timeout: 5)
        }
        graphite.tap()
        expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: graphite)
        waitForExpectations(timeout: 5)
        XCTAssertFalse(ocean.isSelected)
        let summary = anything.matching(identifier: "themeSelectedSummary").firstMatch
        XCTAssertTrue(summary.exists)
        XCTAssertTrue(summary.label.contains("清水展厅"), "The summary still reads: \(summary.label)")
        capture("ios-settings-theme-graphite")
        ocean.tap()
        expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: ocean)
        waitForExpectations(timeout: 5)

        let glow = app.switches["themeBackdropGlow"]
        let paper = anything.matching(identifier: "themeReaderPaperLink").firstMatch
        for _ in 0..<5 {
            if glow.exists && glow.isHittable && paper.exists && paper.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(glow.waitForExistence(timeout: 5))
        XCTAssertEqual(glow.value as? String, "1")
        XCTAssertTrue(paper.exists)
        capture("ios-settings-theme-lower")
        // 阅读纸张 opens 默认阅读排版 and comes back here, not to the home page.
        paper.tap()
        XCTAssertTrue(app.navigationBars["默认阅读排版"].waitForExistence(timeout: 5))
        let margins = app.sliders["readerDefaultsVerticalMargins"]
        for _ in 0..<6 {
            if margins.exists && margins.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(margins.exists, "默认阅读排版 must offer 上下边距")
        capture("ios-settings-reader-margins")
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars["界面主题"].waitForExistence(timeout: 5))
    }

    func testOfflineResourcesHaveOneSettingsEntry() {
        executionTimeAllowance = 300
        launch(empty: true, standalone: true)
        app.primaryDestination("设置").tap()
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "翻译与 AI")).firstMatch.tap()
        let resources = app.buttons["离线资源"].firstMatch
        for _ in 0..<12 { if resources.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(resources.waitForExistence(timeout: 5)); resources.tap()
        XCTAssertTrue(app.staticTexts["完整英汉词库（可选下载）"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["内置词典"].exists, "离线资源 lists the bundled dictionaries first")
        XCTAssertTrue(app.buttons["下载"].exists)
        XCTAssertTrue(app.buttons["卸载"].exists)
        XCTAssertFalse(app.buttons["查看完整许可（离线可用）"].exists)
        XCTAssertFalse(app.buttons["查词"].exists)
        XCTAssertFalse(app.textFields["输入日语、假名或中文词语"].exists)
        capture("ios-offline-resources")
        app.terminate()
    }

    // MARK: 深色和大字号

    /// A walk over the new pages, for the two screenshots the spec asks for:
    /// dark mode, and the large text size.
    private func walkLearningPages(_ prefix: String) {
        XCTAssertTrue(element("today-start-review").waitForExistence(timeout: 10))
        capture("\(prefix)-today")
        tab("词句本")
        XCTAssertTrue(app.buttons["新词 2"].waitForExistence(timeout: 5))
        capture("\(prefix)-notebook-words")
        app.buttons["句子与台词"].tap()
        XCTAssertTrue(shows("胸が高鳴る…！"))
        capture("\(prefix)-notebook-sentences")
        app.buttons["词语"].tap()
        let row = element(containing: "ドキドキ")
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        row.tap()
        XCTAssertTrue(app.navigationBars["词条详情"].waitForExistence(timeout: 5))
        reveal(element("word-source-crop"))
        capture("\(prefix)-word-detail")
        back()
        tab("今天")
        element("today-start-review").tap()
        XCTAssertTrue(app.staticTexts["食べる"].waitForExistence(timeout: 5))
        capture("\(prefix)-review-front")
        element("review-reveal").tap()
        XCTAssertTrue(app.buttons["认识"].waitForExistence(timeout: 5))
        capture("\(prefix)-review-back")
        back()
        tab("练习")
        XCTAssertTrue(element("practice-words").waitForExistence(timeout: 5))
        capture("\(prefix)-practice")
    }

    func testDarkLearningPages() {
        launch(dark: true)
        walkLearningPages("ios-dark")
        app.terminate()
    }

    func testLargeTextLearningPages() {
        launch(large: true)
        walkLearningPages("ios-large")
        app.terminate()
    }
}

@MainActor
final class JerreaderSelectionUITests: XCTestCase {
    /// The chapter the real-book checks open. 2.5.0: they run on the book a
    /// tester placed in the app's tmp/JerreaderUITestBook.epub (the one the
    /// furigana-region checks use), whose first text chapter is p-001; the
    /// generated fixture they ran on before has a single chapter, which opens
    /// whatever is asked for.
    private var realBookHref: String {
        ProcessInfo.processInfo.environment["JERREADER_RUBY_BOOK_HREF"] ?? "p-001"
    }

    /// The page's live text node for the ruby target: its whole base text,
    /// or, for a ruby with a reading per kanji (翔しよう太た), which WebKit
    /// exposes kanji by kanji, the first kanji lying inside the target's frame.
    private func liveRubyBase(
        _ target: XCUIElement,
        text: String,
        in app: XCUIApplication
    ) -> XCUIElement {
        let whole = app.staticTexts[text].firstMatch
        if whole.waitForExistence(timeout: 5) || text.count < 2 { return whole }
        let area = target.frame.insetBy(dx: -6, dy: -6)
        let candidates = app.staticTexts.matching(
            NSPredicate(format: "label == %@", String(text.prefix(1)))
        )
        for index in 0 ..< min(candidates.count, 16) {
            let candidate = candidates.element(boundBy: index)
            let frame = candidate.frame
            if area.contains(CGPoint(x: frame.midX, y: frame.midY)) {
                return candidate
            }
        }
        return whole
    }

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    func testStandaloneTranslatorShowsDirectionModeAndProviderControls() {
        let app = XCUIApplication()
        app.launchArguments = [
            "-translation.sourceLanguageChoice", "automatic",
            "-translation.targetLanguage", "zh-Hans",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        let learningTab = app.primaryDestination("学习")
        XCTAssertTrue(learningTab.waitForExistence(timeout: 20))
        learningTab.tap()
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 8))

        let translateSection = app.buttons["翻译"].firstMatch
        XCTAssertTrue(translateSection.waitForExistence(timeout: 5))
        translateSection.tap()

        let mode = app.descendants(matching: .any)
            .matching(identifier: "standalone-translation-mode")
            .firstMatch
        let provider = app.descendants(matching: .any)
            .matching(identifier: "standalone-translation-provider")
            .firstMatch
        let input = app.descendants(matching: .any)
            .matching(identifier: "standalone-translation-input")
            .firstMatch
        let translateButton = app.descendants(matching: .any)
            .matching(identifier: "standalone-translate-button")
            .firstMatch

        XCTAssertTrue(mode.waitForExistence(timeout: 5))
        XCTAssertTrue(provider.exists)
        XCTAssertTrue(input.exists)
        XCTAssertTrue(translateButton.exists)
        XCTAssertTrue(app.staticTexts["自动识别"].exists)
        XCTAssertTrue(app.staticTexts["简体中文"].exists)
        XCTAssertTrue(app.staticTexts["译文会显示在这里"].exists)

        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "standalone-translator-redesign"
        attachment.lifetime = .keepAlways
        add(attachment)
        app.terminate()
    }

    /// 2.2.3: offline 词语 answers from the bundled JMdict first, one sense a
    /// line, as Android's `japaneseAndChineseLookupWorkWithoutNetwork`.
    func testStandaloneWordModeAnswersFromTheBundledDictionary() {
        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "-translation.sourceLanguageChoice", "japanese",
            "-translation.targetLanguage", "zh-Hans",
            "-translation.provider", "apple",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        let learningTab = app.primaryDestination("学习")
        XCTAssertTrue(learningTab.waitForExistence(timeout: 20))
        learningTab.tap()
        let translateSection = app.buttons["翻译"].firstMatch
        XCTAssertTrue(translateSection.waitForExistence(timeout: 5))
        translateSection.tap()

        let wordMode = app.buttons["词语"].firstMatch
        XCTAssertTrue(wordMode.waitForExistence(timeout: 5))
        wordMode.tap()
        let input = app.descendants(matching: .any)
            .matching(identifier: "standalone-translation-input")
            .firstMatch
        XCTAssertTrue(input.waitForExistence(timeout: 5))
        input.tap()
        input.typeText("食べる")
        app.descendants(matching: .any)
            .matching(identifier: "standalone-translate-button")
            .firstMatch
            .tap()

        let result = app.staticTexts
            .matching(identifier: "standalone-translation-result")
            .firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 20), "no 词语 result")
        let text = result.label
        XCTAssertTrue(
            text.split(separator: "\n").contains("吃；食用（to eat）"),
            "the bundled JMdict, one sense a line: \(text)"
        )
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "standalone-word-bundled-dictionary"
        attachment.lifetime = .keepAlways
        add(attachment)

        let favorite = app.buttons["standalone-translation-favorite"]
        XCTAssertTrue(favorite.waitForExistence(timeout: 5))
        XCTAssertEqual(favorite.label, "收藏")
        favorite.tap()
        XCTAssertTrue(favorite.wait(for: \.label, toEqual: "已收藏", timeout: 5))
        app.buttons["standalone-translate-button"].firstMatch.tap()
        XCTAssertTrue(result.waitForExistence(timeout: 10))
        XCTAssertTrue(favorite.wait(for: \.label, toEqual: "已收藏", timeout: 5))
        let saved = XCTAttachment(screenshot: app.screenshot())
        saved.name = "standalone-word-still-favorite"
        saved.lifetime = .keepAlways
        add(saved)
        app.terminate()
    }

    func testIPadShellUsesWholePortraitAndLandscapeWindow() throws {
        // The window sizes below only describe an iPad. On an iPhone
        // destination this used to fail rather than skip, which made a red
        // suite the normal state and hid the failures that matter.
        try XCTSkipUnless(
            UIDevice.current.userInterfaceIdiom == .pad,
            "iPad 专用：请在 iPad 模拟器上运行"
        )

        let device = XCUIDevice.shared
        device.orientation = .portrait
        addTeardownBlock {
            device.orientation = .portrait
        }

        let app = XCUIApplication()
        app.launchArguments = [
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        XCTAssertTrue(
            app.buttons["全部小说"].waitForExistence(timeout: 15),
            "The library shell did not finish launching"
        )
        XCTAssertTrue(
            app.buttons["导入电子书"].waitForExistence(timeout: 5),
            "The always-available import toolbar action is missing"
        )

        let window = app.windows.firstMatch
        XCTAssertTrue(window.exists)
        let portraitFrame = window.frame
        XCTAssertEqual(portraitFrame.minX, 0, accuracy: 1)
        XCTAssertEqual(portraitFrame.minY, 0, accuracy: 1)
        XCTAssertGreaterThan(portraitFrame.height, portraitFrame.width)
        XCTAssertGreaterThanOrEqual(portraitFrame.width, 800)

        let portraitAttachment = XCTAttachment(
            screenshot: XCUIScreen.main.screenshot()
        )
        portraitAttachment.name = "ipad-library-portrait"
        portraitAttachment.lifetime = .keepAlways
        add(portraitAttachment)

        device.orientation = .landscapeLeft
        let landscapeExpectation = XCTNSPredicateExpectation(
            predicate: NSPredicate { _, _ in
                let frame = window.frame
                return frame.width > frame.height
            },
            object: window
        )
        XCTAssertEqual(
            XCTWaiter.wait(for: [landscapeExpectation], timeout: 8),
            .completed,
            "The app window did not adapt to landscape"
        )

        let landscapeFrame = window.frame
        XCTAssertEqual(landscapeFrame.minX, 0, accuracy: 1)
        XCTAssertEqual(landscapeFrame.minY, 0, accuracy: 1)
        XCTAssertGreaterThan(landscapeFrame.width, landscapeFrame.height)
        XCTAssertGreaterThanOrEqual(landscapeFrame.width, 1_000)
        XCTAssertTrue(app.buttons["全部小说"].exists)
        XCTAssertTrue(app.buttons["导入电子书"].exists)

        // The automation coordinate space switches before CoreAnimation has
        // necessarily committed the last rotation frame. Give the separate
        // app process one short settling interval so the retained QA image is
        // a final landscape frame rather than a half-rotated transition.
        Thread.sleep(forTimeInterval: 1)
        let landscapeAttachment = XCTAttachment(
            screenshot: XCUIScreen.main.screenshot()
        )
        landscapeAttachment.name = "ipad-library-landscape"
        landscapeAttachment.lifetime = .keepAlways
        add(landscapeAttachment)
        app.terminate()
    }

    // Keep the system's existing window arrangement. A full-screen launch
    // cannot provide evidence for either of these two window modes.
    func testIPadShellInCompactSplitWindow() throws {
        try checkIPadWindow(compact: true)
    }

    func testIPadShellInOffsetWindow() throws {
        try checkIPadWindow(compact: false)
    }

    private func checkIPadWindow(compact: Bool) throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        let app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "-AppleLanguages", "(zh-Hans)"]
        app.launch()
        defer { app.terminate() }
        let window = app.windows.firstMatch
        let action = app.buttons["导入电子书"].firstMatch
        XCTAssertTrue(action.waitForExistence(timeout: 15))
        let original = window.frame
        // On iPadOS 26 a full-screen window can expose a system resize
        // handle. Drag that handle, never an in-app stand-in for a window.
        func resize(to point: CGPoint) {
            let origin = window.coordinate(withNormalizedOffset: .zero)
            let start = window.coordinate(withNormalizedOffset: CGVector(dx: 1, dy: 1))
                .withOffset(CGVector(dx: -9, dy: -9))
            let frame = window.frame
            let end = origin.withOffset(CGVector(dx: point.x - frame.minX, dy: point.y - frame.minY))
            start.press(forDuration: 0.25, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.4)
            Thread.sleep(forTimeInterval: 1)
        }
        let wasFull = abs(original.minX) <= 1 && abs(original.minY) <= 1 && original.width >= 800
        if #available(iOS 26.0, *), wasFull {
            resize(to: CGPoint(x: compact ? 410 : 650, y: original.maxY - (compact ? 12 : 265)))
            captureIPad(app, name: compact ? "resize-compact" : "resize-free")
        }
        defer {
            if wasFull, window.exists, window.frame != original {
                resize(to: CGPoint(x: original.maxX - 3, y: original.maxY - 3))
                captureIPad(app, name: "resize-restored")
            }
        }
        let frame = window.frame
        if compact {
            try XCTSkipUnless(window.horizontalSizeClass == .compact, "需要系统窄分屏")
        } else {
            try XCTSkipUnless(abs(frame.minX) > 1 || abs(frame.minY) > 1, "需要非零原点的系统窗口")
        }
        let localBounds = CGRect(origin: .zero, size: frame.size).insetBy(dx: -1, dy: -1)
        for control in [action, app.buttons["全部小说"].firstMatch] {
            XCTAssertTrue(control.isHittable)
            let relative = control.frame.offsetBy(dx: -frame.minX, dy: -frame.minY)
            XCTAssertTrue(localBounds.contains(relative), "window \(frame), control \(relative)")
        }
        let image = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        image.name = "ipad-\(compact ? "compact" : "offset")-\(frame)"
        image.lifetime = .keepAlways
        add(image)
        action.tap()
        XCTAssertTrue(app.navigationBars["导入小说"].waitForExistence(timeout: 5))
        let cancel = app.navigationBars["导入小说"].buttons["取消"].firstMatch
        XCTAssertTrue(cancel.isHittable)
        captureIPad(app, name: compact ? "compact-import" : "offset-import")
        cancel.tap()
        XCTAssertTrue(app.navigationBars["导入小说"].waitForNonExistence(timeout: 6))
    }

    func testIPadLibrarySheetsAndTabs() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        defer { app.terminate() }

        func tap(_ label: String) {
            let sidebar = app.cells[label].firstMatch
            let button = ["学习", "设置"].contains(label) && sidebar.exists
                ? sidebar : app.buttons[label].firstMatch
            XCTAssertTrue(button.waitForExistence(timeout: 12), label)
            XCTAssertTrue(button.isHittable, label)
            button.tap()
        }
        func checkSheet(_ title: String, _ name: String) {
            let bar = app.navigationBars[title].firstMatch
            XCTAssertTrue(bar.waitForExistence(timeout: 8))
            let cancel = bar.buttons["取消"].firstMatch
            XCTAssertTrue(cancel.isHittable)
            captureIPad(app, name: name)
            cancel.tap()
            XCTAssertTrue(bar.waitForNonExistence(timeout: 6))
        }

        tap("导入电子书")
        let choose = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "选择文档")).firstMatch
        XCTAssertTrue(choose.waitForExistence(timeout: 8))
        if !choose.isHittable { app.scrollViews.firstMatch.swipeUp() }
        XCTAssertTrue(choose.isHittable)
        checkSheet("导入小说", "S01-import")

        // The current book is open on the desk. Its cover and long-press
        // menu are in the full collection, even when it is the only novel.
        tap("全部小说")
        XCTAssertTrue(app.buttons["排序方式"].firstMatch.waitForExistence(timeout: 8))
        let cover = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "中日阅读练习，作者 Jerreader")).firstMatch
        XCTAssertTrue(cover.waitForExistence(timeout: 8))
        if !cover.isHittable { app.swipeUp() }
        XCTAssertTrue(cover.isHittable)
        cover.press(forDuration: 1.1)
        tap("编辑书籍信息")
        checkSheet("管理书籍", "S03-book")
        tap("书架更多操作")
        tap("批量整理小说")
        tap("全选")
        XCTAssertTrue(app.staticTexts["已选择 1 本"].waitForExistence(timeout: 5))
        checkSheet("批量整理", "S04-batch")

        tap("学习")
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 8))
        captureIPad(app, name: "learning")
        tap("设置")
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 8))
        captureIPad(app, name: "settings")
        tap("aiModelsSettingsLink")
        tap("switchModelButton")
        XCTAssertTrue(app.navigationBars["换模型"].waitForExistence(timeout: 8))
        captureIPad(app, name: "model-picker")
        tap("closeModelSwitcher")
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 8))
    }

    func testIPadLargeTextInDarkLandscape() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        let app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-learning-ui-dark",
            "--jerreader-learning-ui-open", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"]
        app.launch()
        defer { app.terminate() }
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 20))
        XCTAssertGreaterThan(app.windows.firstMatch.frame.width, app.windows.firstMatch.frame.height)
        captureIPad(app, name: "learning-dark-AX")
        app.swipeUp()
        captureIPad(app, name: "learning-dark-AX-scroll")
        let sidebar = app.cells["设置"].firstMatch
        let settings = sidebar.exists ? sidebar : app.buttons["设置"].firstMatch
        XCTAssertTrue(settings.isHittable)
        settings.tap()
        let link = app.buttons["aiModelsSettingsLink"].firstMatch
        XCTAssertTrue(link.waitForExistence(timeout: 8))
        if !link.isHittable { app.swipeUp() }
        link.tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 8))
        captureIPad(app, name: "models-dark-AX")
    }

    private func captureIPad(_ app: XCUIApplication, name: String) {
        Thread.sleep(forTimeInterval: 0.6)
        let image = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        image.name = "ipad-" + name
        image.lifetime = .keepAlways
        add(image)
        print("iPad \(name) window \(app.windows.firstMatch.frame)")
    }

    func testPrimaryTabsKeepAConsistentFullScreenShell() throws {
        executionTimeAllowance = 300
        let device = XCUIDevice.shared
        device.orientation = .portrait
        addTeardownBlock {
            device.orientation = .portrait
        }

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-AppleInterfaceStyle", "Light", "-ApplePersistenceIgnoreState", "YES"
        ]
        app.launch()

        XCTAssertTrue(
            app.buttons["全部小说"].waitForExistence(timeout: 15)
        )

        let window = app.windows.firstMatch
        XCTAssertTrue(window.exists)
        XCTAssertEqual(window.frame.minX, 0, accuracy: 1)
        XCTAssertEqual(window.frame.minY, 0, accuracy: 1)

        let libraryAttachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        libraryAttachment.name = "iphone-library-refined-ui"
        libraryAttachment.lifetime = .keepAlways
        add(libraryAttachment)

        // 书籍｜漫画 (2.5.0) under the date line; a UI test run starts on 书籍.
        let booksShelf = app.buttons["全部小说"]
        let comicsShelf = app.buttons["全部漫画"]
        XCTAssertTrue(booksShelf.waitForExistence(timeout: 5))
        XCTAssertTrue(comicsShelf.exists)
        XCTAssertTrue(app.staticTexts["把第一本书放进来"].exists)
        app.buttons["导入电子书"].tap()
        XCTAssertTrue(app.navigationBars["导入小说"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["先选择文件格式"].waitForExistence(timeout: 5))
        let chooseDocument = app.buttons.matching(
            NSPredicate(format: "label BEGINSWITH %@", "选择文档")
        ).firstMatch
        XCTAssertTrue(chooseDocument.waitForExistence(timeout: 5))
        XCTAssertTrue(chooseDocument.isHittable, "选择文档 must show without scrolling")
        Thread.sleep(forTimeInterval: 0.6)
        let importAttachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        importAttachment.name = "ios-import-options"
        importAttachment.lifetime = .keepAlways
        add(importAttachment)
        func chooseAndCancel(_ format: String) {
            let choice = app.buttons["只选 \(format) 文件"]
            choice.tap()
            let close = app.buttons.matching(NSPredicate(format: "label IN %@", ["取消", "关闭", "Cancel", "Close", "Dismiss"])).firstMatch
            let hidden = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == false"), object: choice)
            XCTAssertEqual(XCTWaiter.wait(for: [hidden], timeout: 10), .completed, "\(format) picker presented")
            let image = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            image.name = "ios-import-picker-\(format)"
            image.lifetime = .keepAlways
            add(image)
            if close.waitForExistence(timeout: 4), close.isHittable {
                close.tap()
            } else {
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).press(forDuration: 0.1,
                    thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.92)))
            }
            let restored = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: choice)
            XCTAssertEqual(XCTWaiter.wait(for: [restored], timeout: 10), .completed, "cancel returns to \(format)")
        }
        for format in ["EPUB", "DOCX", "TXT", "PDF"] { chooseAndCancel(format) }
        XCTAssertTrue(
            app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "选择 PDF 文件"))
                .firstMatch.waitForExistence(timeout: 5)
        )
        Thread.sleep(forTimeInterval: 0.4)
        let pdfAttachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        pdfAttachment.name = "ios-import-options-pdf"
        pdfAttachment.lifetime = .keepAlways
        add(pdfAttachment)
        // 书籍 lists only the book formats.
        XCTAssertTrue(app.buttons["只选 DOCX 文件"].exists)
        XCTAssertFalse(app.buttons["只选 AZW3 文件"].exists)
        XCTAssertFalse(app.buttons["只选 CBZ 文件"].exists)
        XCTAssertFalse(app.buttons["只选 截图或图片"].exists)
        app.navigationBars["导入小说"].buttons["取消"].tap()
        XCTAssertTrue(
            app.staticTexts["先选择文件格式"].waitForNonExistence(timeout: 5),
            "The import sheet did not close"
        )

        // 漫画: its own empty section, and "+" lists the comic formats.
        comicsShelf.tap()
        XCTAssertTrue(
            app.staticTexts["把下一本漫画放进来"].waitForExistence(timeout: 5),
            "The comics section did not show"
        )
        XCTAssertTrue(app.navigationBars.firstMatch.buttons.firstMatch.exists)
        Thread.sleep(forTimeInterval: 0.5)
        let comicsAttachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        comicsAttachment.name = "iphone-library-comics-empty"
        comicsAttachment.lifetime = .keepAlways
        add(comicsAttachment)

        app.navigationBars.firstMatch.buttons.firstMatch.tap()
        let comicImport = app.buttons["导入漫画文件"]
        XCTAssertTrue(comicImport.waitForExistence(timeout: 5))
        comicImport.tap()
        XCTAssertTrue(app.navigationBars["导入漫画"].waitForExistence(timeout: 5))
        for format in ["EPUB", "PDF", "AZW3", "MOBI", "CBZ"] {
            XCTAssertTrue(app.buttons["只选 \(format) 文件"].exists, "Missing 只选 \(format) 文件")
        }
        XCTAssertFalse(app.buttons["只选 DOCX 文件"].exists)
        XCTAssertFalse(app.buttons["只选 TXT 文件"].exists)
        // 截图／图片 (2.6.0): only on 漫画; the photo picker, pictures from
        // “文件” or a whole folder take the place of the file picker.
        app.buttons["只选 截图或图片"].tap()
        XCTAssertTrue(app.buttons["screenshot-source-photos"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["screenshot-source-files"].exists)
        XCTAssertTrue(app.buttons["screenshot-source-folder"].exists)
        Thread.sleep(forTimeInterval: 0.4)
        let screenshotImportAttachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screenshotImportAttachment.name = "ios-import-options-screenshots"
        screenshotImportAttachment.lifetime = .keepAlways
        add(screenshotImportAttachment)
        for format in ["AZW3", "MOBI", "CBZ"] { chooseAndCancel(format) }
        XCTAssertTrue(
            app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "选择 CBZ 文件"))
                .firstMatch.waitForExistence(timeout: 5)
        )
        Thread.sleep(forTimeInterval: 0.4)
        let comicImportAttachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        comicImportAttachment.name = "ios-import-options-comics"
        comicImportAttachment.lifetime = .keepAlways
        add(comicImportAttachment)
        app.navigationBars["导入漫画"].buttons["取消"].tap()
        XCTAssertTrue(
            app.staticTexts["先选择文件格式"].waitForNonExistence(timeout: 5),
            "The comics import sheet did not close"
        )

        // Back to 书籍, which the next launch remembers.
        booksShelf.tap()
        XCTAssertTrue(app.staticTexts["把下一本书放进来"].waitForExistence(timeout: 5))
        app.navigationBars.firstMatch.buttons.firstMatch.tap()

        let learningTab = app.primaryDestination("学习")
        XCTAssertTrue(learningTab.waitForExistence(timeout: 5))
        learningTab.tap()
        XCTAssertTrue(
            app.navigationBars["学习"].waitForExistence(timeout: 5)
        )
        let learningAttachment = XCTAttachment(
            screenshot: XCUIScreen.main.screenshot()
        )
        learningAttachment.name = "iphone-learning-refined-ui"
        learningAttachment.lifetime = .keepAlways
        add(learningAttachment)

        let settingsTab = app.primaryDestination("设置")
        XCTAssertTrue(settingsTab.waitForExistence(timeout: 5))
        settingsTab.tap()
        XCTAssertTrue(
            app.navigationBars["设置"].waitForExistence(timeout: 5)
        )
        XCTAssertTrue(
            app.staticTexts["默认阅读排版"].waitForExistence(timeout: 5)
        )
        XCTAssertTrue(app.staticTexts["界面主题"].exists)
        XCTAssertTrue(app.staticTexts["翻译与 AI"].exists)
        XCTAssertFalse(app.staticTexts["把阅读调成喜欢的样子"].exists)
        let settingsAttachment = XCTAttachment(
            screenshot: XCUIScreen.main.screenshot()
        )
        settingsAttachment.name = "iphone-settings-refined-ui"
        settingsAttachment.lifetime = .keepAlways
        add(settingsAttachment)

        let author = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS %@", "Jerry Wong")
        ).firstMatch
        for _ in 0..<4 {
            if author.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(author.waitForExistence(timeout: 5))
        XCTAssertTrue(author.isHittable)
        let aboutAttachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        aboutAttachment.name = "iphone-about-refined-ui"
        aboutAttachment.lifetime = .keepAlways
        add(aboutAttachment)

        XCTAssertEqual(window.frame.minX, 0, accuracy: 1)
        XCTAssertEqual(window.frame.minY, 0, accuracy: 1)
        app.terminate()
    }

    func testDamagedBookNamesTheFailedManualBackup() throws {
        let app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-damaged-backup-fixture", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        defer { app.terminate() }
        let settings = app.primaryDestination("设置")
        XCTAssertTrue(settings.waitForExistence(timeout: 15))
        settings.tap()
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
        let link = app.staticTexts["备份与恢复"]
        if !link.waitForExistence(timeout: 2) { app.swipeUp() }
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        XCTAssertTrue(app.navigationBars["备份中心"].waitForExistence(timeout: 5))
        let target = app.descendants(matching: .any).matching(NSPredicate(
            format: "label CONTAINS %@ OR value == %@", "测试备份", "测试备份")).firstMatch
        XCTAssertTrue(target.waitForExistence(timeout: 5))
        let button = app.buttons["立即备份"]
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        let alert = app.alerts["手动备份没有完成"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        XCTAssertTrue(alert.staticTexts["《月夜》未通过校验，本次没有生成备份。已有备份已保留。"].exists)
        XCTAssertFalse(app.alerts["手动备份完成"].exists)
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "backup-damaged-book"
        shot.lifetime = .keepAlways
        add(shot)
    }

    func testBackupCenterExposesSchedulingScopeLimitsAndRestore() throws {
        executionTimeAllowance = 300
        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        XCTAssertTrue(
            app.buttons["全部小说"].waitForExistence(timeout: 15)
        )
        let settingsTab = app.primaryDestination("设置")
        XCTAssertTrue(settingsTab.waitForExistence(timeout: 5))
        settingsTab.tap()
        XCTAssertTrue(
            app.navigationBars["设置"].waitForExistence(timeout: 5)
        )

        let backupLink = app.staticTexts["备份与恢复"]
        if !backupLink.waitForExistence(timeout: 2) {
            app.swipeUp()
        }
        XCTAssertTrue(backupLink.waitForExistence(timeout: 5))
        backupLink.tap()
        XCTAssertTrue(
            app.navigationBars["备份中心"].waitForExistence(timeout: 5)
        )

        let automaticSwitch = app.switches["自动备份"]
        XCTAssertTrue(automaticSwitch.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["立即备份"].exists)
        XCTAssertFalse(app.staticTexts["自动策略"].exists)
        app.buttons["更多备份选项"].tap()
        let policyHeader = app.staticTexts["自动策略"]
        scrollToElement(policyHeader, in: app)
        XCTAssertTrue(policyHeader.waitForExistence(timeout: 5))

        for (identifier, name) in [
            ("backup-interval-picker", "备份间隔"),
            ("backup-retention-picker", "保存时间"),
            ("backup-count-picker", "最多保留"),
            ("backup-capacity-picker", "总容量上限")
        ] {
            let element = app.descendants(matching: .any)[identifier]
            scrollToElement(element, in: app)
            XCTAssertTrue(
                element.waitForExistence(timeout: 5),
                "备份中心没有显示“\(name)”"
            )
        }
        for label in [
            "备份位置", "自动备份范围", "手动备份", "恢复",
        ] {
            let element = app.staticTexts[label]
            scrollToElement(element, in: app)
            XCTAssertTrue(element.waitForExistence(timeout: 5))
        }
        for label in ["选择备份文件夹", "从备份文件夹恢复", "选择单个备份文件"] {
            let button = app.buttons[label].firstMatch
            scrollToElement(button, in: app)
            XCTAssertTrue(button.isHittable, label)
            let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            shot.name = "iphone-backup-\(label)"
            shot.lifetime = .keepAlways
            add(shot)
        }
        let managedHeader = app.staticTexts.matching(NSPredicate(format: "label IN %@",
            ["当前文件夹中的备份", "本机旧备份（可导出）"])).firstMatch
        scrollToElement(managedHeader, in: app)
        XCTAssertTrue(managedHeader.waitForExistence(timeout: 5))

        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = "iphone-backup-center"
        attachment.lifetime = .keepAlways
        add(attachment)

        app.terminate()
    }

    /// A reinstall lands on an empty shelf, which is exactly when the user has
    /// a backup to bring back and no reason to go looking in 设置 for it.
    func testEmptyShelfOffersRestoringFromABackup() throws {
        let app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-standalone-translator-ui-test", "-AppleLanguages", "(zh-Hans)",
            "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"]
        app.launch()
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 20))
        let dock = app.buttons["dock-书架"]
        if dock.exists { dock.tap() } else { app.tabBars.buttons["书架"].tap() }
        XCTAssertTrue(app.buttons["全部小说"].waitForExistence(timeout: 15))
        XCTAssertTrue(app.buttons["全部漫画"].exists)
        let restore = app.buttons["library-restore-backup"]
        XCTAssertTrue(restore.waitForExistence(timeout: 5))
        XCTAssertEqual(restore.value as? String, "装过 Jerreader 的话，选择以前的备份文件夹即可恢复书架、进度和备份计划。")
        XCTAssertTrue(app.staticTexts["本机保存，不会上传"].exists)

        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = "iphone-empty-library-restore-entry"
        attachment.lifetime = .keepAlways
        add(attachment)

        restore.tap()
        let cancel = app.buttons.matching(NSPredicate(format: "label IN %@", ["取消", "关闭", "Cancel", "Close", "Dismiss"]))
        let open = app.buttons.matching(NSPredicate(format: "label IN %@", ["打开", "Open", "选取", "Choose"])).firstMatch
        func dismissFolderPicker() {
            if let button = cancel.allElementsBoundByIndex.first(where: { $0.isHittable }) {
                button.tap()
            } else {
                // On iOS 26 the system button may be an unlabelled cross.
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).press(forDuration: 0.1,
                    thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.92)))
            }
            XCTAssertTrue(open.waitForNonExistence(timeout: 10))
        }
        XCTAssertTrue(open.waitForExistence(timeout: 15), "The system folder picker must open")
        Thread.sleep(forTimeInterval: 0.5)
        let pickerAttachment = XCTAttachment(screenshot: app.screenshot())
        pickerAttachment.name = "ios-backup-folder-picker"
        pickerAttachment.lifetime = .keepAlways
        add(pickerAttachment)
        dismissFolderPicker()
        XCTAssertTrue(
            app.navigationBars["备份中心"].waitForExistence(timeout: 8)
        )
        let reopen = app.buttons["从备份文件夹恢复"]
        scrollToElement(reopen, in: app)
        XCTAssertTrue(reopen.isHittable)
        reopen.tap()
        XCTAssertTrue(open.waitForExistence(timeout: 15), "Cancelling must not break the next picker session")
        dismissFolderPicker()
        XCTAssertTrue(app.navigationBars["备份中心"].waitForExistence(timeout: 8))

        app.terminate()
    }

    private func scrollToElement(
        _ element: XCUIElement,
        in app: XCUIApplication
    ) {
        for _ in 0..<5 where !element.exists || !element.isHittable {
            app.swipeUp()
        }
        for _ in 0..<10 where !element.exists || !element.isHittable {
            app.swipeDown()
        }
    }

    func testPhysicalLongPressHighlightsKanjiInHorizontalLayout() throws {
        try verifyPhysicalRubyLongPress(orientation: "horizontal")
    }

    func testPhysicalLongPressHighlightsKanjiInPublicationLayout() throws {
        try verifyPhysicalRubyLongPress(orientation: "publication")
    }

    func testUIKitLongPressFallbackHighlightsKanjiWhenNativeCallbackIsMissing() throws {
        try verifyPhysicalRubyLongPress(
            orientation: "horizontal",
            forcesNativeCallbackMiss: true
        )
    }

    func testRealBookSwitchesReliablyBetweenOriginalVerticalAndHorizontal()
        throws
    {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1"
        else {
            throw XCTSkip("Place tmp/JerreaderUITestBook.epub and enable the real-ruby UI test")
        }
        // Three layouts of the real book and two page swipes.
        executionTimeAllowance = 360

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=\(realBookHref)",
            "--jerreader-selection-orientation=publication",
            "--jerreader-selection-controls-visible",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()
        XCTAssertTrue(
            app.otherElements["selection-ruby-target"].waitForExistence(
                timeout: 60
            ),
            "no ruby target: "
                + String(describing: app.otherElements["selection-ui-test-progress"].value)
        )
        let diagnostic = app.otherElements["layout-diagnostic-status"]
        XCTAssertTrue(diagnostic.waitForExistence(timeout: 5))
        waitForLayout(
            diagnostic,
            prefix: "publication|vertical-rl|rtl|"
        )

        openReaderSettings(in: app)
        XCTAssertTrue(app.buttons["横排"].waitForExistence(timeout: 5))
        app.buttons["横排"].tap()
        app.buttons["完成"].tap()
        // The trailing variant field is the load-bearing assertion: a stale
        // `cjk-vertical` stylesheet would keep Readium's vertical pagination
        // module active even though the text itself already reads horizontally.
        waitForLayout(
            diagnostic,
            prefix: "horizontal|horizontal-tb|ltr|paginated|cjk-horizontal"
        )
        verifyPageSwipe(in: app, diagnostic: diagnostic, rightToLeft: false)

        openReaderSettings(in: app)
        XCTAssertTrue(app.buttons["原版"].waitForExistence(timeout: 5))
        app.buttons["原版"].tap()
        app.buttons["完成"].tap()
        waitForLayout(
            diagnostic,
            prefix: "publication|vertical-rl|rtl|"
        )
        verifyPageSwipe(in: app, diagnostic: diagnostic, rightToLeft: true)

        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "reader-original-horizontal-switch-roundtrip"
        attachment.lifetime = .keepAlways
        add(attachment)
        app.terminate()
    }

    // 2.5.0: split in two. On the real book every accessibility query takes
    // about 2.5 s (a page holds hundreds of text runs), and the single test
    // ran past the runner's cap before it reached the shelf.
    func testRealBookExposesReaderCustomizationControls() throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1"
        else {
            throw XCTSkip("Place tmp/JerreaderUITestBook.epub and enable the real-ruby UI test")
        }
        executionTimeAllowance = 360

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=\(realBookHref)",
            "--jerreader-selection-orientation=horizontal",
            "--jerreader-selection-controls-visible",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        // Only the open reader is needed here, not the ruby target the
        // selection hook prepares (2.5.0: waiting for it took most of the
        // 180 seconds on the real book).
        let readerSettings = app.buttons["阅读设置"]
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "the real book opens")
        tapVisibleControlByCoordinate(readerSettings, in: app)
        XCTAssertTrue(
            app.navigationBars["阅读与翻译"].waitForExistence(timeout: 5)
        )
        XCTAssertTrue(
            app.buttons["逐页"].exists || app.buttons["滚动"].exists
        )
        // From iOS 26 the bars are glass and the two sliders are gone (2.8.0).
        if #available(iOS 26.0, *) {
            XCTAssertFalse(app.sliders["顶部栏透明度"].exists)
            XCTAssertFalse(app.sliders["底部栏透明度"].exists)
        } else {
            let topOpacity = app.sliders["顶部栏透明度"]
            revealReaderSetting(topOpacity, in: app)
            XCTAssertTrue(topOpacity.waitForExistence(timeout: 5))
            topOpacity.adjust(toNormalizedSliderPosition: 0.35)
            let bottomOpacity = app.sliders["底部栏透明度"]
            revealReaderSetting(bottomOpacity, in: app)
            XCTAssertTrue(bottomOpacity.waitForExistence(timeout: 5))
            bottomOpacity.adjust(toNormalizedSliderPosition: 0.75)
        }
        let immersion = app.switches["隐藏状态栏"]
        revealReaderSetting(immersion, in: app)
        XCTAssertTrue(immersion.exists)
        let initialImmersionValue = try XCTUnwrap(immersion.value as? String)
        tapReaderSwitch(immersion, in: app)
        let immersionChanged = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value != %@", initialImmersionValue), object: immersion)
        // 2.6.0: 15 s, not 5. On the real book each query takes about 2.5 s,
        // so 5 s allowed one or two looks; the switch had turned within a
        // second in the recording of the run that failed.
        XCTAssertEqual(XCTWaiter.wait(for: [immersionChanged], timeout: 15), .completed)
        XCTAssertTrue(app.switches["日语注音"].exists)
        let controlsAttachment = XCTAttachment(screenshot: app.screenshot())
        controlsAttachment.name = "reader-interface-controls"
        controlsAttachment.lifetime = .keepAlways
        add(controlsAttachment)
        let customBackground = app.switches["自定义背景颜色"]
        for _ in 0 ..< 3 where !customBackground.exists {
            app.swipeUp()
        }
        XCTAssertTrue(customBackground.waitForExistence(timeout: 3))
        XCTAssertFalse(app.staticTexts["听书与跟读"].exists)
        XCTAssertFalse(app.staticTexts["朗读速度"].exists)

        let settingsAttachment = XCTAttachment(screenshot: app.screenshot())
        settingsAttachment.name = "reader-customization-settings"
        settingsAttachment.lifetime = .keepAlways
        add(settingsAttachment)

        app.buttons["完成"].tap()
        let statusOption = XCTAttachment(screenshot: app.screenshot())
        statusOption.name = "reader-status-bar-option"
        statusOption.lifetime = .keepAlways
        add(statusOption)
        tapVisibleControlByCoordinate(app.buttons["阅读设置"], in: app)
        let restoreImmersion = app.switches["隐藏状态栏"]
        revealReaderSetting(restoreImmersion, in: app)
        XCTAssertTrue(restoreImmersion.waitForExistence(timeout: 5))
        tapReaderSwitch(restoreImmersion, in: app)
        // A single snapshot of the real book can outlast the predicate's
        // polling window. Read the result of the tap before waiting for a change.
        if restoreImmersion.value as? String != initialImmersionValue {
            let immersionRestored = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", initialImmersionValue), object: restoreImmersion)
            XCTAssertEqual(XCTWaiter.wait(for: [immersionRestored], timeout: 5), .completed)
        }
        app.buttons["完成"].tap()
        app.terminate()
    }

    func testRealBookExposesBookManagementControls() throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1"
        else {
            throw XCTSkip("Place tmp/JerreaderUITestBook.epub and enable the real-ruby UI test")
        }
        executionTimeAllowance = 180

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=\(realBookHref)",
            "--jerreader-selection-orientation=horizontal",
            "--jerreader-selection-controls-visible",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        let closeReader = app.buttons["关闭阅读器"]
        XCTAssertTrue(closeReader.waitForExistence(timeout: 60), "the real book opens")
        tapVisibleControlByCoordinate(closeReader, in: app)
        XCTAssertTrue(app.buttons["全部小说"].waitForExistence(timeout: 8))
        app.buttons["全部小说"].tap()
        let libraryMore = app.buttons["书架更多操作"]
        XCTAssertTrue(libraryMore.waitForExistence(timeout: 5))
        libraryMore.tap()
        XCTAssertTrue(app.buttons["批量整理小说"].waitForExistence(timeout: 3))
        let shelfMenu = XCTAttachment(screenshot: app.screenshot())
        shelfMenu.name = "library-shelf-menu"
        shelfMenu.lifetime = .keepAlways
        add(shelfMenu)
        // On the title, left of the menu: since 2.5.0 the menu (with 格式)
        // reaches past the middle of the bar, and a tap on it keeps it open.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.07, dy: 0.33)).tap()
        let menuClosed = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "exists == false"),
            object: app.buttons["批量整理小说"]
        )
        XCTAssertEqual(XCTWaiter.wait(for: [menuClosed], timeout: 5), .completed, "the shelf menu closes")

        let managementMenus = app.buttons.matching(
            NSPredicate(format: "label ENDSWITH '的更多操作'")
        )
        XCTAssertTrue(managementMenus.firstMatch.waitForExistence(timeout: 5))
        XCTAssertGreaterThan(managementMenus.count, 0)
        let selectedTitle = String(managementMenus.firstMatch.label.dropLast("的更多操作".count))
        XCTAssertFalse(selectedTitle.isEmpty)

        // 2.8.0: 删除 asks first. Kept for the check of where a confirmation
        // dialog appears from iOS 26 (a popover there, an action sheet
        // before); 取消, or a tap outside where it has none, keeps the book.
        managementMenus.firstMatch.tap()
        let delete = app.buttons["删除"]
        XCTAssertTrue(delete.waitForExistence(timeout: 3), "the book's menu offers 删除")
        delete.tap()
        let confirmDelete = app.buttons["删除本地副本"]
        XCTAssertTrue(confirmDelete.waitForExistence(timeout: 5), "删除 asks first")
        Thread.sleep(forTimeInterval: 0.6)
        let deleteDialog = XCTAttachment(screenshot: app.screenshot())
        deleteDialog.name = "library-delete-confirmation"
        deleteDialog.lifetime = .keepAlways
        add(deleteDialog)
        let cancelDelete = app.buttons["取消"]
        if cancelDelete.exists, cancelDelete.isHittable {
            cancelDelete.tap()
        } else {
            // The popover hangs on the tile's ⋯ button; the top of the screen is outside it.
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.07)).tap()
        }
        let dialogClosed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: confirmDelete)
        XCTAssertEqual(XCTWaiter.wait(for: [dialogClosed], timeout: 5), .completed, "the dialog closes")
        XCTAssertTrue(managementMenus.firstMatch.waitForExistence(timeout: 5), "取消 keeps the book")

        managementMenus.firstMatch.tap()
        XCTAssertTrue(app.buttons["编辑书籍信息"].waitForExistence(timeout: 3))
        app.buttons["编辑书籍信息"].tap()

        XCTAssertTrue(app.navigationBars["管理书籍"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["更换封面"].exists)
        XCTAssertTrue(app.bookTitleEditor(displaying: selectedTitle).isHittable, "The selected book's title is editable")
        XCTAssertTrue(app.textFields["作者"].exists)
        XCTAssertTrue(app.textFields["系列（可选）"].exists)
        XCTAssertTrue(app.textFields["文件夹，例如：日本文学"].exists)

        let managementAttachment = XCTAttachment(screenshot: app.screenshot())
        managementAttachment.name = "book-metadata-management"
        managementAttachment.lifetime = .keepAlways
        add(managementAttachment)
        app.terminate()
    }

    func testRealBookTranslationDoesNotExposeTemporarySpeechControls() throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1"
        else {
            throw XCTSkip("Place tmp/JerreaderUITestBook.epub and enable the real-ruby UI test")
        }

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=\(realBookHref)",
            "--jerreader-selection-orientation=horizontal",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        let rubyTarget = app.otherElements["selection-ruby-target"]
        XCTAssertTrue(rubyTarget.waitForExistence(timeout: 60))
        let expectedBaseText = try XCTUnwrap(rubyTarget.value as? String)
        let visibleBase = liveRubyBase(rubyTarget, text: expectedBaseText, in: app)
        XCTAssertTrue(visibleBase.exists)
        tapVisibleControlByCoordinate(visibleBase, in: app)

        XCTAssertFalse(
            app.buttons["朗读当前句段"].waitForExistence(timeout: 3)
        )
        XCTAssertFalse(app.buttons["停止朗读"].exists)

        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "reader-speech-controls-temporarily-removed"
        attachment.lifetime = .keepAlways
        add(attachment)
        app.terminate()
    }

    func testLongParagraphTranslationUsesBoundedScrollableFloatingWindow()
        throws
    {
        try verifyTranslationFloatingWindow(mode: "paragraph")
    }

    func testVerticalTranslationFloatsToTheLeftOrRightOfOriginalText() throws {
        try verifyTranslationFloatingWindow(mode: "vertical")
    }

    func testTranslationAvoidanceAcrossEdgesWithFurigana() throws {
        executionTimeAllowance = 360
        for mode in ["paragraph-top", "paragraph-bottom", "vertical-left", "vertical-right"] {
            try verifyTranslationFloatingWindow(mode: mode, showsControlsAndFurigana: true)
        }
    }

    // 2.5.0: one test per direction. Together, two launches of the real book
    // took 178 of the runner's 180 seconds.
    func testActualHorizontalTapTranslationAvoidsOriginalWithFurigana() throws {
        try verifyActualTapTranslationAvoidsOriginal(orientation: "horizontal")
    }

    func testActualVerticalTapTranslationAvoidsOriginalWithFurigana() throws {
        try verifyActualTapTranslationAvoidsOriginal(orientation: "publication")
    }

    private func verifyActualTapTranslationAvoidsOriginal(orientation: String) throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1" else {
            throw XCTSkip("Provide a Japanese EPUB in tmp/JerreaderUITestBook.epub")
        }
        executionTimeAllowance = 180
        do {
            let app = XCUIApplication()
            app.launchArguments = ["--jerreader-selection-ui-test", "--jerreader-selection-test-href=\(realBookHref)",
                "--jerreader-selection-orientation=\(orientation)", "--jerreader-offline-translation-ui-test",
                "-ApplePersistenceIgnoreState", "YES"]
            app.launch()
            let target = app.otherElements["selection-ruby-target"]
            XCTAssertTrue(target.waitForExistence(timeout: 60))
            let base = try XCTUnwrap(target.value as? String)
            let text = liveRubyBase(target, text: base, in: app)
            XCTAssertTrue(text.exists)
            let tappedTextFrame = text.frame
            tapVisibleControlByCoordinate(text, in: app)
            let result = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
            XCTAssertTrue(result.waitForExistence(timeout: 15), "Offline Mock must finish through the real tap pipeline")
            let card = app.descendants(matching: .any).matching(identifier: "translation-card-diagnostic").firstMatch
            let original = app.otherElements["translation-source-diagnostic"]
            XCTAssertTrue(card.waitForExistence(timeout: 8)); XCTAssertTrue(original.exists)
            Thread.sleep(forTimeInterval: 0.5)
            XCTAssertTrue(original.frame.contains(CGPoint(x: tappedTextFrame.midX, y: tappedTextFrame.midY)),
                          "The real request rectangle must contain the actual tapped DOM glyph "
                          + "(request \(original.frame), glyph \(tappedTextFrame), now \(text.frame))")
            XCTAssertFalse(card.frame.intersects(original.frame), "Actual \(orientation) result covers the selected original")
            XCTAssertFalse(card.frame.intersects(tappedTextFrame), "The real DOM glyph must remain visible")
            let plain = XCTAttachment(screenshot: app.screenshot()); plain.name = "translation-actual-\(orientation)-plain"; plain.lifetime = .keepAlways; add(plain)
            // This is Japanese source text, not a Japanese translation.
            // The source action is in the header or in More on a narrow card.
            let source = app.buttons["translation-card-source-toggle"]
            if source.exists {
                tapVisibleControlByCoordinate(source, in: app)
            } else {
                tapVisibleControlByCoordinate(app.buttons["更多翻译操作"], in: app)
                let expand = app.buttons["展开原文"]
                XCTAssertTrue(expand.waitForExistence(timeout: 5))
                expand.tap()
            }
            let toggle = app.buttons["translation-card-source-furigana-toggle"]
            XCTAssertTrue(toggle.waitForExistence(timeout: 8))
            let expanded = XCTAttachment(screenshot: app.screenshot())
            expanded.name = "translation-actual-\(orientation)-expanded"
            expanded.lifetime = .keepAlways
            add(expanded)
            tapVisibleControlByCoordinate(toggle, in: app)
            let furigana = app.descendants(matching: .any)
                .matching(identifier: "translation-card-source-furigana").firstMatch
            XCTAssertTrue(furigana.waitForExistence(timeout: 8))
            XCTAssertTrue(toggle.isSelected)
            Thread.sleep(forTimeInterval: 0.6)
            XCTAssertFalse(card.frame.intersects(original.frame), "Furigana height must be remeasured and avoided")
            XCTAssertFalse(card.frame.intersects(tappedTextFrame), "Furigana must not cover the real DOM glyph")
            XCTAssertGreaterThanOrEqual(card.frame.minX, 0)
            XCTAssertLessThanOrEqual(card.frame.maxX, app.windows.firstMatch.frame.maxX + 1)
            let ruby = XCTAttachment(screenshot: app.screenshot()); ruby.name = "translation-actual-\(orientation)-furigana"; ruby.lifetime = .keepAlways; add(ruby)
            app.terminate()
        }
    }

    private func verifyTranslationFloatingWindow(mode: String, showsControlsAndFurigana: Bool = false) throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1"
        else {
            throw XCTSkip("Place tmp/JerreaderUITestBook.epub and enable the real-ruby UI test")
        }

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=\(realBookHref)",
            "--jerreader-selection-orientation=\(mode.hasPrefix("vertical") ? "publication" : "horizontal")",
            "--jerreader-translation-overlay-ui-test=\(mode)",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        if showsControlsAndFurigana {
            app.launchArguments += ["--jerreader-selection-controls-visible", "--jerreader-furigana-ui-test",
                "-translation.displayMode", "topBanner"]
        }
        app.launch()

        let original = app.descendants(matching: .any)
            .matching(identifier: "translation-source-diagnostic")
            .firstMatch
        let floatingWindow = app.descendants(matching: .any)
            .matching(identifier: "translation-card-diagnostic")
            .firstMatch
        let setup = app.otherElements["selection-ui-test-progress"]
        XCTAssertTrue(original.waitForExistence(timeout: 60),
                      "no overlay (\(mode)): " + String(describing: setup.value))
        XCTAssertTrue(floatingWindow.waitForExistence(timeout: 30))
        // Read both frames only once the card has stayed for a moment: a
        // card a late location change closes is gone by then (2.5.0).
        Thread.sleep(forTimeInterval: 1.0)
        XCTAssertTrue(original.exists, "overlay closed (\(mode)): " + String(describing: setup.value))

        let originalFrame = original.frame
        let windowFrame = floatingWindow.frame
        XCTAssertFalse(originalFrame.isEmpty)
        XCTAssertFalse(windowFrame.isEmpty)
        XCTAssertGreaterThanOrEqual(windowFrame.height, 285)
        // Unexpanded translations use at most 55% of the safe viewport.
        let safeHeight = try XCTUnwrap(Double(floatingWindow.value as? String ?? ""))
        XCTAssertGreaterThan(safeHeight, 0)
        XCTAssertLessThanOrEqual(safeHeight, Double(app.frame.height))
        XCTAssertLessThanOrEqual(windowFrame.height, CGFloat(safeHeight) * 0.55 + 1)
        XCTAssertTrue(app.frame.insetBy(dx: -1, dy: -1).contains(windowFrame))
        XCTAssertFalse(
            windowFrame.intersects(originalFrame),
            "The translation window covers the original text: window=\(windowFrame) original=\(originalFrame)"
        )

        if mode.hasPrefix("vertical") {
            let isLeft = windowFrame.maxX <= originalFrame.minX + 1
            let isRight = windowFrame.minX >= originalFrame.maxX - 1
            XCTAssertTrue(
                isLeft || isRight,
                "The vertical translation window is not beside the original column"
            )
            XCTAssertGreaterThanOrEqual(windowFrame.width, 143)
        }

        let start = app.coordinate(withNormalizedOffset: .zero).withOffset(
            CGVector(dx: windowFrame.midX, dy: windowFrame.midY + 70)
        )
        let end = app.coordinate(withNormalizedOffset: .zero).withOffset(
            CGVector(dx: windowFrame.midX, dy: windowFrame.midY - 70)
        )
        start.press(forDuration: 0.05, thenDragTo: end)
        XCTAssertTrue(floatingWindow.exists)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "translation-floating-window-\(mode)"
        attachment.lifetime = .keepAlways
        add(attachment)
        app.terminate()
    }

    /// Readium's accessibility scroll container can incorrectly claim nearby
    /// SwiftUI controls or text as descendants that need scrolling. Tapping an
    /// already-visible screen coordinate avoids a spurious AX scroll action
    /// without weakening the existence and geometry assertions.
    private func tapVisibleControlByCoordinate(
        _ element: XCUIElement,
        in app: XCUIApplication
    ) {
        let frame = element.frame
        XCTAssertFalse(frame.isEmpty)
        guard !frame.isEmpty else { return }
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: frame.midX, dy: frame.midY))
            .tap()
    }

    private func tapReaderSwitch(_ element: XCUIElement, in app: XCUIApplication) {
        let frame = element.frame
        XCTAssertFalse(frame.isEmpty)
        guard !frame.isEmpty else { return }
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(
            dx: frame.maxX - min(frame.width / 2, 22), dy: frame.midY
        )).tap()
    }

    private func revealReaderSetting(_ element: XCUIElement, in app: XCUIApplication) {
        let viewport = app.windows.firstMatch.frame.insetBy(dx: 12, dy: 110)
        for attempt in 0 ..< 12 {
            if element.exists {
                let frame = element.frame
                if element.isHittable && viewport.contains(
                    CGPoint(x: frame.midX, y: frame.midY)
                ) { return }
                if !frame.isEmpty && frame.midY < viewport.minY {
                    app.swipeDown()
                    continue
                }
            }
            // A reopened Form can retain its previous scroll position. Search
            // both directions when an offscreen lazy row has no frame yet.
            if attempt < 4 { app.swipeUp() } else { app.swipeDown() }
        }
        XCTAssertTrue(element.isHittable, "Reader setting could not be revealed: \(element.label)")
    }

    private func openReaderSettings(in app: XCUIApplication) {
        let readerSettings = app.buttons["阅读设置"]
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 5))
        tapVisibleControlByCoordinate(readerSettings, in: app)
        XCTAssertTrue(
            app.navigationBars["阅读与翻译"].waitForExistence(timeout: 5)
        )
    }

    private func waitForLayout(
        _ diagnostic: XCUIElement,
        prefix: String
    ) {
        let expectation = XCTNSPredicateExpectation(
            predicate: NSPredicate(
                format: "value BEGINSWITH %@",
                prefix
            ),
            object: diagnostic
        )
        let result = XCTWaiter.wait(for: [expectation], timeout: 12)
        if result != .completed {
            let observed = diagnostic.value as? String
            XCTAssertTrue(observed?.hasPrefix(prefix) == true,
                          "Expected \(prefix), observed \(observed ?? "nil")")
        }
    }

    private func verifyPageSwipe(in app: XCUIApplication, diagnostic: XCUIElement, rightToLeft: Bool) {
        func viewport() -> (x: Double, width: Double, maximum: Double, paging: Bool)? {
            guard let value = diagnostic.value as? String else { return nil }
            let fields = Dictionary(uniqueKeysWithValues: value.split(separator: "|").compactMap { field -> (String, String)? in
                let parts = field.split(separator: "=", maxSplits: 1)
                guard parts.count == 2 else { return nil }
                return (String(parts[0]), String(parts[1]))
            })
            guard let x = fields["x"].flatMap(Double.init),
                  let width = fields["w"].flatMap(Double.init), width > 1,
                  let maximum = fields["max"].flatMap(Double.init)
            else { return nil }
            return (x, width, maximum, fields["paging"] == "true")
        }
        // Right after a layout switch the page can still be moving to its
        // first page; the swipe is measured from a position that held still
        // over two readings.
        var resting: (x: Double, width: Double, maximum: Double, paging: Bool)?
        var lastX: Double?
        for _ in 0..<24 {
            if let current = viewport(), current.paging {
                if let lastX, abs(lastX - current.x) < 0.6 {
                    resting = current
                    break
                }
                lastX = current.x
            }
            Thread.sleep(forTimeInterval: 0.25)
        }
        guard let before = resting ?? viewport() else { XCTFail("Missing live viewport diagnostics"); return }
        XCTAssertTrue(before.paging)
        let frame = app.windows.firstMatch.frame
        let start = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(
            dx: frame.width * (rightToLeft ? 0.22 : 0.78), dy: frame.height * 0.52))
        let end = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(
            dx: frame.width * (rightToLeft ? 0.78 : 0.22), dy: frame.height * 0.52))
        start.press(forDuration: 0.05, thenDragTo: end)
        var settled = false
        var stable = 0
        var previous: Double?
        for _ in 0..<40 {
            Thread.sleep(forTimeInterval: 0.25)
            guard let after = viewport(), after.paging else { continue }
            let moved = rightToLeft ? before.x - after.x : after.x - before.x
            let distance = rightToLeft ? after.maximum - after.x : after.x
            let aligned = abs(distance - (distance / after.width).rounded() * after.width) < 0.6
                || abs(after.x) < 0.6 || abs(after.x - after.maximum) < 0.6
            if moved > after.width * 0.5 && aligned {
                stable = previous.map { abs($0 - after.x) < 0.6 } == true ? stable + 1 : 1
                previous = after.x
                if stable >= 2 { settled = true; break }
            }
        }
        XCTAssertTrue(
            settled,
            "A physical swipe must settle on a page: from x=\(before.x) to \(diagnostic.value ?? "nil")"
        )
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = rightToLeft ? "reader-vertical-swipe-pinned" : "reader-horizontal-swipe-pinned"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func verifyPhysicalRubyLongPress(
        orientation: String,
        forcesNativeCallbackMiss: Bool = false
    ) throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1"
        else {
            throw XCTSkip("Place tmp/JerreaderUITestBook.epub and enable the real-ruby UI test")
        }
        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=\(realBookHref)",
            "--jerreader-selection-orientation=\(orientation)",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        if forcesNativeCallbackMiss {
            app.launchArguments.append("--jerreader-selection-force-native-callback-miss")
        }
        app.launch()

        let rubyTarget = app.otherElements["selection-ruby-target"]
        XCTAssertTrue(
            rubyTarget.waitForExistence(timeout: 60),
            "The real EPUB did not expose a visible ruby target"
        )
        let expectedBaseText = try XCTUnwrap(rubyTarget.value as? String)
        XCTAssertFalse(expectedBaseText.isEmpty)

        // Readium may finish a vertical-writing reflow after the diagnostic
        // readiness target is published. Query the live WebKit accessibility
        // node immediately before the gesture instead of pressing the target's
        // potentially stale frame. This keeps the test on the visible kanji in
        // both horizontal and publication layouts.
        let visibleBase = liveRubyBase(rubyTarget, text: expectedBaseText, in: app)
        XCTAssertTrue(
            visibleBase.exists,
            "The expected base kanji is not visible in the current Readium page"
        )
        let targetFrame = visibleBase.frame
        XCTAssertFalse(targetFrame.isEmpty)

        // Press the current base-glyph coordinate in the WKWebView.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0))
            .withOffset(CGVector(dx: targetFrame.midX, dy: targetFrame.midY))
            .press(forDuration: 0.85)

        // Assert our app-owned overlay first. Waiting for the simulator-only
        // Apple Translation sheet would hide the app's accessibility tree and
        // turn a visually correct selection into a false-negative test.
        let baseHighlight = app.otherElements["epub-base-selection-highlight"]
        let didExposeBaseHighlight = baseHighlight.waitForExistence(timeout: 2)
        let diagnostic = app.otherElements["selection-diagnostic-status"]
        let diagnosticValue = diagnostic.exists
            ? (diagnostic.value as? String ?? "missing value")
            : "missing diagnostic element"

        // UI automation can subsequently open Apple's simulator-only
        // Translation sheet and hide the app's accessibility tree. The
        // existence result above was captured before that sheet appears.
        XCTAssertTrue(
            didExposeBaseHighlight,
            "A physical long press did not produce the independent base-text highlight: "
                + diagnosticValue
        )
        let baseHighlightFrame = baseHighlight.frame
        XCTAssertFalse(baseHighlightFrame.isEmpty)
        XCTAssertEqual(baseHighlight.value as? String, expectedBaseText)
        XCTAssertTrue(
            baseHighlightFrame.insetBy(dx: -2, dy: -2).intersects(targetFrame),
            "The base-text highlight is not aligned with the pressed kanji. "
                + "highlight=\(baseHighlightFrame) target=\(targetFrame)"
        )

        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = forcesNativeCallbackMiss
            ? "physical-ruby-long-press-fallback-\(orientation)"
            : "physical-ruby-long-press-\(orientation)"
        attachment.lifetime = .keepAlways
        add(attachment)
        app.terminate()
    }
}

/// 设置 and 学习 › 翻译 each fill the room between their bars exactly: the
/// content is as tall as the room, nothing moves on a drag, and the last
/// element ends just above the tab bar. `--jerreader-fixture-shorter` takes height off the
/// bottom of a page to stand in for a shorter phone. The AI model pages are
/// checked on the way. Every sheet is cancelled, so nothing is saved.
@MainActor
final class JerreaderOneScreenUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func launch(_ extra: [String] = []) {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty",
            "--jerreader-standalone-translator-ui-test", "--jerreader-one-screen-probe",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"
        ] + extra
        app.launch()
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 20))
    }

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private func attach(_ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private var translateLast: XCUIElement { element("standalone-translation-provider-help") }
    private var settingsLast: XCUIElement { element("appVersionLabel") }

    /// What the page's scroll view reports about itself in test builds.
    private func reading(_ page: String) -> [String: CGFloat] {
        let probe = element(page + "Probe")
        XCTAssertTrue(probe.waitForExistence(timeout: 5), page)
        var values: [String: CGFloat] = [:]
        for part in probe.label.split(separator: " ") {
            let pair = part.split(separator: "=")
            if pair.count == 2, let number = Double(pair[1]) { values[String(pair[0])] = CGFloat(number) }
        }
        return values
    }

    /// Drags from the middle of `element` by `dy` points. A drag that starts
    /// on a label moves the page itself, not an input or a result that
    /// scrolls on its own.
    private func drag(from element: XCUIElement, by dy: CGFloat) {
        let start = element.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: dy)))
    }

    /// The page is one screen: content as tall as its room, still after drags
    /// both ways, and `last` ending `gap` points above the tab bar.
    private func assertOneScreen(_ page: String, last: XCUIElement, gap: ClosedRange<CGFloat>,
                                 shorter: CGFloat = 0, _ name: String) {
        XCTAssertTrue(last.waitForExistence(timeout: 5), name)
        let before = last.frame
        for _ in 0..<2 {
            drag(from: last, by: -260)
            drag(from: last, by: 60)
        }
        let values = reading(page)
        let space = app.primaryTabStrip.frame.minY - shorter - last.frame.maxY
        print("ONESCREEN \(name) \(values) space=\(space) last=\(last.frame) window=\(app.windows.firstMatch.frame)")
        XCTAssertEqual(values["content"] ?? -1, values["room"] ?? -2, accuracy: 0.5, "\(name): \(values)")
        XCTAssertEqual(values["moved"] ?? -1, 0, accuracy: 0.5, "\(name) moved: \(values)")
        XCTAssertEqual(last.frame.minY, before.minY, accuracy: 0.5, name)
        XCTAssertTrue(gap.contains(space), "\(name): \(space) points under the last element")
    }

    private func showSettings() {
        app.primaryDestination("设置").tap()
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
    }

    func testBothMainScreensFillOneScreen() {
        launch()
        assertOneScreen("standalone-translation-page", last: translateLast, gap: 12...24, "翻译")
        attach("one-screen-translate")
        showSettings()
        let title = app.navigationBars["设置"].frame.height
        assertOneScreen("settingsHome", last: settingsLast, gap: 4...16, "设置")
        XCTAssertEqual(app.navigationBars["设置"].frame.height, title, accuracy: 0.5, "The storefront title stays fixed")
        attach("one-screen-settings")
        app.terminate()
    }

    func testBothMainScreensInDarkAppearance() {
        launch(["--jerreader-learning-ui-dark"])
        assertOneScreen("standalone-translation-page", last: translateLast, gap: 12...24, "翻译 深色")
        attach("one-screen-translate-dark")
        showSettings()
        assertOneScreen("settingsHome", last: settingsLast, gap: 4...16, "设置 深色")
        attach("one-screen-settings-dark")
        element("aiModelsSettingsLink").tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 5))
        attach("ai-models-dark")
        app.terminate()
    }

    // Account for the actual simulator. The 874 pt model also has a 3 pt
    // taller status bar than the 932 and 852 pt models.
    private func assertShorterPhoneGetsOneScreen(_ height: Int) {
        // The test runner can have a different screen from the app.
        launch()
        let screen = Int(app.windows.firstMatch.frame.height.rounded())
        let shorter = screen - (screen == 956 ? 62 : 59) - height + (height == 874 ? 62 : 59)
        guard shorter >= 0 else { return XCTFail("Need a phone tall enough for \(height) pt, got \(screen)") }
        if shorter > 0 {
            app.terminate()
            launch(["--jerreader-fixture-shorter=\(shorter)"])
        }
        XCTAssertEqual(app.windows.firstMatch.frame.height, CGFloat(screen), accuracy: 0.5)
        assertOneScreen("standalone-translation-page", last: translateLast, gap: 12...24,
                        shorter: CGFloat(shorter), "翻译 −\(shorter)")
        attach("one-screen-translate-shorter-\(shorter)")
        showSettings()
        assertOneScreen("settingsHome", last: settingsLast, gap: 4...16,
                        shorter: CGFloat(shorter), "设置 −\(shorter)")
        attach("one-screen-settings-shorter-\(shorter)")
        app.terminate()
    }

    func testOneScreenOn932PointPhone() { assertShorterPhoneGetsOneScreen(932) }

    func testOneScreenOn874PointPhone() { assertShorterPhoneGetsOneScreen(874) }

    func testOneScreenOn852PointPhone() { assertShorterPhoneGetsOneScreen(852) }

    func testAIModelPagesListClaudeChatGPTAndDeepSeekFirst() {
        launch()
        showSettings()
        let link = element("aiModelsSettingsLink")
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 5))
        XCTAssertTrue(element("activeModelCard").exists)
        XCTAssertTrue(element("provider-deepSeek").exists)
        attach("ai-models")

        // One list, no domestic or overseas groups, Claude, ChatGPT and DeepSeek on top.
        element("addProviderButton").tap()
        XCTAssertTrue(app.navigationBars["添加供应商"].waitForExistence(timeout: 5))
        let presets = ["anthropic", "openAI", "deepSeek", "qwen", "doubao", "kimi", "zhipu", "minimax", "gemini"]
            .map { element("preset-" + $0) }
        XCTAssertTrue(presets[0].waitForExistence(timeout: 5))
        XCTAssertTrue(presets[1].exists && presets[2].exists && presets[3].exists)
        let tops = presets.filter { $0.exists }.map { $0.frame.minY }
        XCTAssertEqual(tops, tops.sorted(), "Presets out of order: \(tops)")
        XCTAssertFalse(app.staticTexts["国内"].exists)
        XCTAssertFalse(app.staticTexts["海外"].exists)
        attach("ai-add-provider")

        // 套餐 shows the ChatGPT plan and Claude's API credits. Nothing here is
        // tapped that signs in or opens a page, so the test stays offline.
        let planTab = element("addProviderMode").buttons["套餐"]
        XCTAssertTrue(planTab.waitForExistence(timeout: 5))
        planTab.tap()
        XCTAssertTrue(element("planChatGPTCard").waitForExistence(timeout: 5))
        XCTAssertTrue(element("continueWithChatGPTButton").exists)
        XCTAssertFalse(element("planAccountLink").exists, "Signed out, there is no account row")
        attach("ai-add-provider-plan")
        app.swipeUp()
        XCTAssertTrue(element("planClaudeCard").waitForExistence(timeout: 5))
        XCTAssertTrue(element("planCodingNote").waitForExistence(timeout: 5))
        attach("ai-add-provider-plan-claude")
        element("cancelAddProvider").tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 5))

        element("provider-deepSeek").tap()
        XCTAssertTrue(app.navigationBars["DeepSeek"].waitForExistence(timeout: 5))
        let flash = element("model-deepseek-flash")
        XCTAssertTrue(flash.waitForExistence(timeout: 5))
        // The provider's List creates offscreen model rows lazily.
        let pro = element("model-deepseek-v4-pro")
        for _ in 0..<3 where !(pro.exists && pro.isHittable) { app.swipeUp() }
        XCTAssertTrue(pro.waitForExistence(timeout: 5))
        XCTAssertTrue(pro.isHittable)
        attach("ai-provider-deepseek")
        for _ in 0..<3 where !(flash.exists && flash.isHittable) { app.swipeDown() }
        XCTAssertTrue(flash.isHittable)
        flash.tap()
        XCTAssertTrue(app.navigationBars["模型"].waitForExistence(timeout: 5))
        XCTAssertTrue(element("apiStylePicker").exists)
        XCTAssertTrue(element("reasoningPicker").exists)
        // The model already in use needs the key to translate, not to be put in use.
        XCTAssertTrue(app.staticTexts["这个供应商还没有填 API Key，填好后才能翻译。"].exists)
        XCTAssertFalse(app.staticTexts["这个供应商还没有填 API Key，填好后才能设为正在用。"].exists)
        attach("ai-model-deepseek-flash")
        app.navigationBars["模型"].buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars["DeepSeek"].waitForExistence(timeout: 5))
        app.navigationBars["DeepSeek"].buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 5))

        element("switchModelButton").tap()
        XCTAssertTrue(app.navigationBars["换模型"].waitForExistence(timeout: 5))
        XCTAssertTrue(element("switch-deepSeek-deepseek-flash").exists)
        attach("ai-switch-model")
        element("closeModelSwitcher").tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 5))

        element("aiHelpButton").tap()
        XCTAssertTrue(app.navigationBars["说明"].waitForExistence(timeout: 5))
        attach("ai-help")
        element("closeAIHelp").tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 5))
        app.terminate()
    }

    /// 2.9.0: one scripted request (9000 in, 4000 of them cached, 3000 out,
    /// under 翻译) goes through the real counting; the card of 设置 › AI 大模型
    /// and the 用量 page show what it left. Nothing goes over the network.
    func testUsagePageShowsWhatAMockRequestCounted() {
        launch(["--jerreader-usage-ui-fixture"])
        showSettings()
        let link = element("aiModelsSettingsLink")
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        XCTAssertTrue(app.navigationBars["AI 大模型"].waitForExistence(timeout: 5))

        let line = element("usageSummaryLine")
        XCTAssertTrue(line.waitForExistence(timeout: 5))
        let expected = NSPredicate(format: "label == %@", "今天 1.2 万 tokens · 本月 1.2 万")
        wait(for: [expectation(for: expected, evaluatedWith: line)], timeout: 15)
        attach("ai-models-usage-line")

        element("usageSummaryRow").tap()
        XCTAssertTrue(app.navigationBars["用量"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["1.2 万 tokens"].waitForExistence(timeout: 5), "合计")
        XCTAssertTrue(
            app.staticTexts["1 次请求 · 输入 9000 · 输出 3000 · 缓存命中 4000 · 调用成功 1 · 传输成功 1/1 · 有正文 1/1 · 未归类 87"].exists,
            "请求数、输入、输出、缓存命中、传输、正文和未知差额"
        )
        XCTAssertTrue(
            app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "翻译")).firstMatch.exists, "按功能"
        )
        XCTAssertTrue(element("usageDetailRow").exists, "最近明细")
        attach("usage-page")

        app.swipeUp()
        element("clearUsageButton").tap()
        app.buttons["清空"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["这段时间还没有用量记录。"].waitForExistence(timeout: 5))
        attach("usage-page-cleared")
        app.terminate()
    }
}

/// The two reader layouts on the book a tester copied into the simulator's
/// `tmp/JerreaderUITestBook.epub`, or on a generated Japanese TXT without one.
/// The book file is only read; the screenshots are kept as attachments.
@MainActor
final class JerreaderReaderLayoutUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private var readerSettings: XCUIElement { app.buttons["阅读设置"] }

    /// The bars only fade out and are hidden from VoiceOver, so XCUITest still
    /// finds their buttons. Whether they show is read from the reveal strips,
    /// which exist only while the immersive layout has its bars away.
    private var revealTop: XCUIElement { app.buttons["reader-reveal-top"] }
    private var revealBottom: XCUIElement { app.buttons["reader-reveal-bottom"] }

    /// Taps a reveal strip near its left end. The top strip's centre lies on
    /// the Dynamic Island, which keeps the touch from the app, and the bottom
    /// one's on the home indicator.
    private func tapStrip(_ strip: XCUIElement, dy: CGFloat) {
        strip.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: dy)).tap()
    }

    /// Opens 阅读设置 with a touch at its centre. In the immersive layout the
    /// page runs under the bars, and XCUITest's accessibility hit test finds
    /// the web view there, so an element tap gives up as not hittable.
    private func openReaderSettings() {
        readerSettings.tapReaderChrome(in: app, revealingWith: revealTop)
    }

    private func waitUntilGone(_ element: XCUIElement, timeout: TimeInterval, _ message: String) {
        // AX may spend an entire polling interval obtaining one real-book snapshot.
        // Read its final state before deciding that the sheet failed to close.
        XCTAssertTrue(element.waitForNonExistence(timeout: timeout) || !element.exists, message)
    }

    private func attach(_ name: String) {
        // Let the bars finish fading before the frame is kept.
        Thread.sleep(forTimeInterval: 0.8)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// Picks a layout in 阅读设置 → 阅读界面 and closes the sheet.
    private func chooseLayout(_ title: String) {
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 10))
        openReaderSettings()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        // 界面布局 is a pill picker; each option carries readerLayout-<mode>.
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

    /// Keeps the 阅读与翻译 sheet section by section, and its 翻译与 AI page,
    /// for the side-by-side check against Android.
    private func captureSettingsSheet() {
        openReaderSettings()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        attach("reader-sheet-1")
        for page in 2 ... 4 {
            app.swipeUp()
            attach("reader-sheet-\(page)")
        }
        let translation = app.buttons
            .matching(NSPredicate(format: "label BEGINSWITH '翻译与 AI'"))
            .firstMatch
        for _ in 0 ..< 3 where !translation.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(translation.isHittable, "翻译与 AI must be reachable")
        translation.tap()
        let detail = app.navigationBars["翻译与 AI"]
        XCTAssertTrue(detail.waitForExistence(timeout: 5))
        attach("reader-sheet-translation")
        let back = detail.buttons["阅读与翻译"]
        (back.exists ? back : detail.buttons.firstMatch).tap()
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        sheet.buttons["完成"].tap()
        waitUntilGone(sheet, timeout: 5, "the settings sheet closes")
    }

    func testStandardAndImmersiveLayouts() {
        executionTimeAllowance = 300
        app = XCUIApplication()
        // On the sample text, not a real book a tester may have copied into
        // the simulator: on that book's page every element query takes a
        // second or two, and this test went past the runner's three-minute
        // cap (run 20261122-023903). The layouts do not depend on the book.
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()

        // The bars stay in the element tree either way, so this only waits
        // for the book. A run that stopped early may have left the immersive
        // layout on; chooseLayout brings its bars back first.
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")

        chooseLayout("标准")
        XCTAssertFalse(revealTop.exists)
        Thread.sleep(forTimeInterval: 5)
        XCTAssertFalse(revealTop.exists, "the standard layout keeps its bars")
        attach("reader-layout-standard")
        captureSettingsSheet()

        chooseLayout("沉浸")
        XCTAssertTrue(revealTop.waitForExistence(timeout: 6), "the immersive layout starts without bars")
        XCTAssertTrue(revealBottom.exists)
        attach("reader-layout-immersive")

        tapStrip(revealTop, dy: 0.8)
        waitUntilGone(revealTop, timeout: 3, "the top strip brings the bars back")
        attach("reader-layout-immersive-bars")
        XCTAssertTrue(revealTop.waitForExistence(timeout: 9), "the bars hide again on their own")

        XCTAssertTrue(revealBottom.exists)
        tapStrip(revealBottom, dy: 0.4)
        waitUntilGone(revealBottom, timeout: 3, "the bottom strip brings the bars back")

        // A snapshot may take longer than the four-second auto-hide timer.
        // Check the second hide too, then reveal once from a known state.
        XCTAssertTrue(revealTop.waitForExistence(timeout: 9), "the bottom reveal also times out")
        chooseLayout("标准")
        XCTAssertFalse(revealTop.exists)
        app.terminate()
    }

    /// 2.8.0: the bars over each reading theme, for looking at: from iOS 26
    /// they are glass with the page showing through, before the solid bars.
    /// The immersive layout with its bars called back, then the standard
    /// one, in 浅色, 护眼 and 深色; the test leaves 浅色 and 标准 on.
    func testBarsOverEachReadingTheme() {
        executionTimeAllowance = 240
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")

        for theme in ["护眼", "深色", "浅色"] {
            chooseTheme(theme)
            chooseLayout("沉浸")
            XCTAssertTrue(revealTop.waitForExistence(timeout: 6), "the immersive layout starts without bars")
            tapStrip(revealTop, dy: 0.8)
            waitUntilGone(revealTop, timeout: 3, "the top strip brings the bars back")
            attach("reader-glass-\(theme)-immersive")
            // The bars hide again on their own; chooseLayout then calls
            // them back before it taps 阅读设置 (a tap while they fade out
            // would miss).
            XCTAssertTrue(revealTop.waitForExistence(timeout: 9), "the bars hide again on their own")
            chooseLayout("标准")
            attach("reader-glass-\(theme)-standard")
        }
        app.terminate()
    }

    /// Picks a reading theme in 阅读设置 (its swatch reads 「<theme>背景」).
    private func chooseTheme(_ title: String) {
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 10))
        openReaderSettings()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        let swatch = app.buttons["\(title)背景"]
        // Drag within the settings sheet. A whole-app flick can start
        // over the reader and can also send the swatches past the top.
        for _ in 0..<6 where !swatch.isHittable {
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.82))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.24))
            from.press(forDuration: 0.05, thenDragTo: to, withVelocity: .fast, thenHoldForDuration: 0.25)
        }
        XCTAssertTrue(swatch.isHittable, "the \(title) swatch must be reachable")
        swatch.tap()
        sheet.buttons["完成"].tap()
        waitUntilGone(sheet, timeout: 5, "the settings sheet closes")
    }

    /// 阅读导航 opens at half height over the page. From iOS 26 (2.8.0) the
    /// sheet is the system's glass with the page showing through it; before,
    /// the canvas. The screenshots are for looking at; the test only checks
    /// that the sheet opens at half height and closes.
    func testHalfHeightNavigationSheet() {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")
        XCTAssertTrue(app.webViews.firstMatch.waitForExistence(timeout: 20), "wait for the page before navigation")
        // Start navigation checks from the persistent standard bars, even
        // when the previous test left an immersive page open.
        if revealTop.exists { chooseLayout("标准") }
        // 2.9.0: 目录 is the title block of the top bar now.
        let open = app.buttons["reader-title-button"]
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        open.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let sheet = app.navigationBars["阅读导航"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        XCTAssertGreaterThan(sheet.frame.minY, app.windows.firstMatch.frame.height / 3,
                             "阅读导航 opens at half height")
        attach("reader-navigation-half-sheet")
        // Pulled down by its title bar, which does not scroll.
        let grip = sheet.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        grip.press(forDuration: 0.05, thenDragTo: grip.withOffset(CGVector(dx: 0, dy: 500)))
        waitUntilGone(sheet, timeout: 5, "阅读导航 closes")
        app.terminate()
    }

    /// 2.9.0: the title block of the top bar (the book and the chapter, with
    /// a small chevron) is the button for 阅读导航, as the 目录 button of the
    /// right-hand capsule was, which is gone. The name stays 目录与阅读导航; the
    /// value is the book and the chapter. It opens on 目录.
    func testTitleButtonOpensReaderNavigationOnTheContents() {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")
        XCTAssertTrue(app.webViews.firstMatch.waitForExistence(timeout: 20), "wait for the page before navigation")
        // Start navigation checks from the persistent standard bars, even
        // when the previous test left an immersive page open.
        if revealTop.exists { chooseLayout("标准") }
        let title = app.buttons["reader-title-button"]
        XCTAssertTrue(title.waitForExistence(timeout: 5), "the title block is a button")
        XCTAssertEqual(title.label, "目录与阅读导航")
        XCTAssertFalse((title.value as? String ?? "").isEmpty, "its value is the book and the chapter")
        XCTAssertEqual(
            app.buttons.matching(NSPredicate(format: "label == %@", "目录与阅读导航")).count, 1,
            "the right-hand capsule has no 目录 button of its own"
        )
        XCTAssertTrue(app.buttons["添加当前书签"].exists || app.buttons["移除当前书签"].exists, "书签 stays")
        XCTAssertTrue(readerSettings.exists, "字体 stays")
        attach("reader-title-button")

        title.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let sheet = app.navigationBars["阅读导航"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5), "the title opens 阅读导航")
        // The sample is a TXT, imported as one chapter: 目录 lists one entry,
        // titled with the book, and marks it as where the reader is.
        XCTAssertTrue(app.buttons["目录"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["目录"].isSelected, "it opens on 目录")
        let entry = app.collectionViews.buttons
            .matching(NSPredicate(format: "label BEGINSWITH %@", "Jerreader 测试书"))
            .firstMatch
        XCTAssertTrue(entry.waitForExistence(timeout: 8), "目录 lists the book's entry")
        XCTAssertTrue(entry.isSelected, "the entry the reader is in is marked")
        attach("reader-title-button-opened")
        let grip = sheet.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        grip.press(forDuration: 0.05, thenDragTo: grip.withOffset(CGVector(dx: 0, dy: 500)))
        waitUntilGone(sheet, timeout: 5, "阅读导航 closes")
        app.terminate()
    }

    /// Opens 阅读设置 and returns its navigation bar.
    private func openSettingsSheet() -> XCUIElement {
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 10))
        openReaderSettings()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        return sheet
    }

    private func closeSettingsSheet(_ sheet: XCUIElement) {
        sheet.buttons["完成"].tap()
        waitUntilGone(sheet, timeout: 5, "the settings sheet closes")
    }

    /// Scrolls the sheet a short way without a fling, so a control a few rows
    /// down is not thrown past the top of the screen.
    private func nudgeSheetUp() {
        let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.74))
        let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.50))
        from.press(forDuration: 0.05, thenDragTo: to)
    }

    private func reveal(_ element: XCUIElement, _ message: String) {
        // A `for … where` loop would keep querying the element after it came
        // into reach (about three seconds a query on the real book's page).
        var nudges = 0
        while nudges < 14, !element.isHittable {
            nudgeSheetUp()
            nudges += 1
        }
        XCTAssertTrue(element.isHittable, message)
    }

    /// Picks a paper in 阅读设置 → 背景 and closes the sheet.
    private func choosePaper(_ title: String) {
        let sheet = openSettingsSheet()
        let swatch = app.buttons["\(title)背景"]
        reveal(swatch, "the \(title) paper must be reachable")
        swatch.tap()
        XCTAssertTrue(swatch.isSelected, "\(title) must become the paper")
        closeSettingsSheet(sheet)
    }

    /// Drags 阅读设置 → 版面 → 上下边距 to one end and closes the sheet.
    private func setVerticalMargins(toEnd position: CGFloat, expecting label: String) {
        let sheet = openSettingsSheet()
        let slider = app.sliders["上下边距"]
        reveal(slider, "上下边距 must be reachable")
        // R6-T3 (R6-T1-ios-4): on iOS 26 a single adjust() to the far end can stop short (read 1.1 of
        // 0...4 when asked for 0), which is 标准, not 窄. Ask again until the thumb is at the end.
        for _ in 0 ..< 5 {
            slider.adjust(toNormalizedSliderPosition: position)
            if abs(slider.normalizedSliderPosition - position) <= 0.05 { break }
        }
        var reads = app.staticTexts[label].waitForExistence(timeout: 3)
        // R6-T3 (R6-T1-ios-4): the value sits in the row above the slider; once the sheet has been
        // scrolled to make the slider reachable, that row can be under the navigation bar, where
        // the list no longer holds it. Scroll back a little and look again before calling it wrong.
        for _ in 0 ..< 3 where !reads {
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.62))
            from.press(forDuration: 0.05, thenDragTo: to)
            reads = app.staticTexts[label].waitForExistence(timeout: 2)
        }
        XCTAssertTrue(
            reads,
            "上下边距 must read \(label) at this end (slider at \(String(describing: slider.value)), position \(slider.normalizedSliderPosition))"
        )
        closeSettingsSheet(sheet)
    }

    private var mockTranslation: XCUIElement {
        app.textViews
            .matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果"))
            .firstMatch
    }

    /// Taps a sentence of the sample text and waits for its translation, so
    /// the frame kept afterwards shows the highlight the tap drew.
    private func translateASentence() {
        let page = app.webViews.firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 20), "the page must be showing")
        // The page is tapped by position: how a web view hands its text to
        // accessibility is not something this check should depend on. One
        // point can fall between two lines or columns, so a few are tried,
        // spread both ways; all of them are in the upper half, where the
        // first page has text, and none is near a page-turn edge.
        let points: [(CGFloat, CGFloat)] = [
            (0.50, 0.30), (0.46, 0.36), (0.54, 0.24), (0.42, 0.42), (0.58, 0.33), (0.38, 0.27),
        ]
        for (x, y) in points {
            page.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
            if mockTranslation.waitForExistence(timeout: 6) { break }
        }
        XCTAssertTrue(mockTranslation.exists, "a tap on a sentence must translate it")
        Thread.sleep(forTimeInterval: 0.6)
    }

    /// Puts the translation card away, and with it the highlight on the page.
    private func closeTranslation() {
        let close = app.buttons["关闭翻译"]
        XCTAssertTrue(close.waitForExistence(timeout: 5), "the card has 关闭翻译")
        close.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        waitUntilGone(mockTranslation, timeout: 5, "关闭翻译 puts the card away")
    }

    /// 2.0.1. Two things a reader reported after 2.0.0:
    ///
    /// - the highlight a tap draws kept its outline and lost its fill on every
    ///   paper but plain white, because ReadiumCSS forces backgrounds inside
    ///   the page to transparent on tinted and dark papers;
    /// - only the side margins could be set, not the gap above and below.
    ///
    /// The frames kept here are the evidence: a tapped sentence on each
    /// paper, then the page with 上下边距 at each end. Whether the fill is
    /// there is read off the frames; the unit test
    /// `testQuickSentenceHighlightKeepsItsFillUnderReadiumThemeRules` holds
    /// the computed colours.
    ///
    /// One paper per test and the margins in a test of their own: the safe
    /// runner caps a UI test at three minutes, and the four papers and the
    /// margins together went past it (run 20261122-023903). The papers run in
    /// name order and end on 浅色.
    func testSelectionFillOn1Sepia() {
        checkSelectionFill(paper: "护眼", name: "sepia")
    }

    func testSelectionFillOn2CoolGray() {
        checkSelectionFill(paper: "冷灰", name: "cool-gray")
    }

    func testSelectionFillOn3Dark() {
        checkSelectionFill(paper: "深色", name: "dark")
    }

    func testSelectionFillOn4Light() {
        checkSelectionFill(paper: "浅色", name: "light")
    }

    func testVerticalMarginsAtBothEnds() {
        executionTimeAllowance = 180
        launchSampleTextWithMockTranslation()
        setVerticalMargins(toEnd: 1, expecting: "宽")
        attach("reader-vertical-margins-widest")
        setVerticalMargins(toEnd: 0, expecting: "窄")
        attach("reader-vertical-margins-none")
        app.terminate()
    }

    /// 2.5.0 on the sample text, with the Mock standing in for an AI model:
    /// a tapped sentence is translated; the card's caption (the direction
    /// and who translated) sits on one line between 更多 and 关闭; 更多 is
    /// the short menu, without the entries 2.5.0 took out; AI 解读 opens the
    /// explanation page on 读懂这段 instead of an answer on the card, and its
    /// lens row switches to 语境词义. The card is at most half the screen and
    /// keeps clear of the selection. Android's `ReaderAIActionBarTest`
    /// walks the same.
    func testCardMenuIsShortAndAIReadingOpensTheExplanationPage() {
        executionTimeAllowance = UIDevice.current.userInterfaceIdiom == .pad ? 480 : 180
        launchSampleTextWithMockTranslation(cardAI: true, extraArguments: ["--jerreader-unmarked-sample"])
        translateASentence()
        attach("card-menu-translation")

        assertTranslationHeader("translation")
        assertCaptionFitsTheHeader("translation", mentions: ["Mock"])
        checkCardGeometry("translation")

        func checkNoPractice(_ step: String) {
            let labels = app.buttons.allElementsBoundByIndex.filter(\.isHittable).map(\.label)
            XCTAssertFalse(labels.contains { $0.contains("练习") || $0.contains("出题") },
                           "\(step) exposed a practice action: \(labels)")
            let proof = XCTAttachment(string: labels.joined(separator: "\n"))
            proof.name = "card-actions-\(step)"
            proof.lifetime = .keepAlways
            add(proof)
        }
        let sourceToggle = cardElement("translation-card-source-toggle")
        XCTAssertTrue(sourceToggle.waitForExistence(timeout: 5))
        sourceToggle.tap()
        let sourceSection = cardElement("translation-card-source-section")
        XCTAssertTrue(sourceSection.waitForExistence(timeout: 5))
        attach("card-menu-source-expanded")
        checkNoPractice("expanded")
        openCardMenu("the card has 更多")
        let secondary = app.buttons["其他操作"].firstMatch
        XCTAssertTrue(secondary.waitForExistence(timeout: 5))
        attach("card-menu-open")
        for removed in Self.entriesTakenOutOfTheCardMenu + ["重新翻译", "翻译设置"] {
            XCTAssertFalse(app.buttons[removed].exists, "更多 still offers \(removed)")
        }
        for kept in ["复制译文", "AI 解读"] {
            XCTAssertTrue(app.buttons[kept].exists, "更多 no longer offers \(kept)")
        }
        XCTAssertTrue(app.sliders["window-opacity-popover-slider"].exists, "更多 no longer offers 透明度")
        checkNoPractice("main")
        secondary.tap()
        let retry = app.buttons["重新翻译"].firstMatch
        XCTAssertTrue(retry.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["翻译设置"].exists, "Service recovery is only offered on failure")
        attach("card-menu-other")
        // Tapping a sentence does not create a long-press selection.
        XCTAssertFalse(app.buttons["拷贝原文"].exists)
        XCTAssertFalse(app.buttons["快速划线"].exists)
        assertSecondaryMenuSource("translation", mentions: ["Mock"])
        checkNoPractice("other")
        // Dismiss 更多 with a tap away from its panel.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.05, dy: 0.12)).tap()
        waitUntilGone(retry, timeout: 5, "其他操作 closes")
        if secondary.exists && secondary.isHittable {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.05, dy: 0.12)).tap()
        }
        waitUntilGone(secondary, timeout: 5, "更多 closes")
        attach("card-menu-after-dismissal")
        XCTAssertTrue(sourceSection.exists)
        sourceToggle.tap()
        waitUntilGone(sourceSection, timeout: 5, "原文 closes")
        attach("card-menu-source-collapsed")
        openCardMenu("reopen 更多 for AI 解读")
        let aiReading = app.buttons["AI 解读"].firstMatch
        XCTAssertTrue(aiReading.waitForExistence(timeout: 3), "the card's 更多 offers AI 解读")
        XCTAssertTrue(aiReading.wait(for: \.isHittable, toEqual: true, timeout: 5),
                      "AI 解读 must be reachable in the open menu")
        aiReading.tap()

        let page = checkAIReadingPageAnswers("AI 解读")
        let answer = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Mock 读懂")).firstMatch
        answer.coordinate(withNormalizedOffset: CGVector(dx: 0.24, dy: 0.45)).press(forDuration: 1.2)
        let copy = app.descendants(matching: .any).matching(NSPredicate(format: "label IN %@", ["拷贝", "复制", "Copy"])).firstMatch
        XCTAssertTrue(copy.waitForExistence(timeout: 5), "AI answer supports partial selection")
        XCTAssertTrue(page.exists)
        attach("u5-answer-selection")
        answer.coordinate(withNormalizedOffset: CGVector(dx: 0.72, dy: 0.45)).tap()
        let contextMeaning = app.buttons["ai_reading_lens_context_meaning"]
        XCTAssertTrue(contextMeaning.waitForExistence(timeout: 3), "the page offers 语境词义")
        contextMeaning.tap()
        let meaning = app.staticTexts
            .matching(NSPredicate(format: "label CONTAINS %@", "Mock 服务会识别主语"))
            .firstMatch
        XCTAssertTrue(meaning.waitForExistence(timeout: 10), "语境词义 answers on the same page")
        attach("card-ai-reading-context-meaning")

        page.buttons["完成"].tap()
        waitUntilGone(page, timeout: 5, "完成 closes the explanation page")
        XCTAssertFalse(
            app.descendants(matching: .any).matching(identifier: "card-ai-result").firstMatch.exists,
            "an AI answer opened on the card"
        )
        app.terminate()
    }

    /// 2.8.0: the card's text is set by UIKit to justify it, and a long
    /// press still selects part of it: a word, with the edit menu's 拷贝.
    /// The opened 原文 does the same. The card stays where it is.
    func testNativeSentenceTapAndCardTextSelection() {
        verifyTranslationSelection(native: true)
    }

    func testCardTextSelectsPartOfItself() {
        verifyTranslationSelection(native: false)
    }

    private func verifyTranslationSelection(native: Bool) {
        executionTimeAllowance = 180
        launchSampleTextWithMockTranslation(extraArguments: ["--jerreader-unmarked-sample",
            "-translation.quickSentenceEnabled", "YES"] + (native ? ["-appearance.theme-color", "native"] : []))
        if native { attach("u4-native-reader") }
        translateASentence()
        if native { attach("u4-native-tap") }
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 5), "the card is open")
        let textFrame = settledFrame(of: mockTranslation)
        let copy = app.descendants(matching: .any).matching(NSPredicate(
            format: "label IN %@", ["拷贝", "Copy", "复制"]
        )).firstMatch

        mockTranslation.coordinate(withNormalizedOffset: CGVector(dx: 0.35, dy: 0.25)).press(forDuration: 1.2)
        XCTAssertTrue(copy.waitForExistence(timeout: 5), "a long press on the translation offers 拷贝")
        attach(native ? "u4-native-selection" : "card-translation-selection")
        XCTAssertEqual(mockTranslation.frame.minY, textFrame.minY, accuracy: 2, "the long press moved the card")
        XCTAssertTrue(app.buttons["关闭翻译"].exists, "the long press closed the card")

        // A tap elsewhere in the translation puts the selection away.
        mockTranslation.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: 0.5)).tap()
        let toggle = cardElement("translation-card-source-toggle")
        XCTAssertTrue(toggle.waitForExistence(timeout: 5), "a book's card offers 原文")
        toggle.tap()
        let reading = cardElement("translation-card-source-text")
        XCTAssertTrue(reading.waitForExistence(timeout: 5), "原文 opens the passage")
        reading.coordinate(withNormalizedOffset: CGVector(dx: 0.35, dy: 0.25)).press(forDuration: 1.2)
        XCTAssertTrue(copy.waitForExistence(timeout: 5), "a long press on 原文 offers 拷贝")
        attach("card-source-selection")
        app.terminate()
    }

    /// 2.6.1: a book's card has 原文 too, as a comic's has since 2.6.0. It
    /// opens the passage under the translation with 注音 and 修订; 修订
    /// edits the passage in the card, saying it is not kept in the book, and
    /// 重新翻译 translates the corrected passage with 原文 still open on it.
    func testBookCardRevisesItsPassageInTheCard() {
        checkBookRevision(largeLandscape: false)
    }

    func testIPadRevisionInLandscapeWithLargeText() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        exerciseLandscapeRevision()
    }

    func testIPhoneRevisionInLandscapeWithLargeText() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .phone)
        exerciseLandscapeRevision()
    }

    private func exerciseLandscapeRevision() {
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        checkBookRevision(largeLandscape: true)
    }

    private func checkBookRevision(largeLandscape: Bool) {
        executionTimeAllowance = 180
        let compactLandscape = largeLandscape && UIDevice.current.userInterfaceIdiom == .phone
        var arguments = largeLandscape
            ? ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"] : []
        // In a compact-height sheet, full-screen swipes can skip the layout picker.
        // Set the same initial preference used by the window tests before opening the book.
        if compactLandscape { arguments += ["-reader.layoutMode", "standard"] }
        launchSampleTextWithMockTranslation(cardAI: largeLandscape, extraArguments: arguments)
        if compactLandscape {
            // On the short page the upper third is the chapter heading and
            // white space. Tap the first line of the fixture's first paragraph.
            let paragraph = app.webViews.firstMatch.staticTexts
                .matching(NSPredicate(format: "label BEGINSWITH %@", "春の朝、ミナ")).firstMatch
            XCTAssertTrue(paragraph.waitForExistence(timeout: 10))
            paragraph.coordinate(withNormalizedOffset: CGVector(dx: 0.35, dy: 0.22)).tap()
            XCTAssertTrue(mockTranslation.waitForExistence(timeout: 12))
        } else {
            translateASentence()
        }

        var toggle = cardElement("translation-card-source-toggle")
        if compactLandscape {
            let card = cardElement("translation-card-diagnostic")
            XCTAssertTrue(card.waitForExistence(timeout: 5))
            // The card can move from below the sentence to its side as the
            // streamed translation arrives. Read the settled header, like measureSideCard.
            let first = card.frame
            let bounds = settledFrame(of: card)
            let more = cardElement("translation-card-more")
            XCTAssertTrue(more.waitForExistence(timeout: 5))
            let close = app.buttons["关闭翻译"].firstMatch
            XCTAssertTrue(close.waitForExistence(timeout: 5))
            print("REVISION card \(first) -> \(bounds), more \(more.frame), close \(close.frame), source \(toggle.exists ? String(describing: toggle.frame) : "menu")")
            attach("iphone-landscape-settled-header")
            XCTAssertTrue(app.windows.firstMatch.frame.insetBy(dx: -1, dy: -1).contains(bounds))
            XCTAssertTrue(bounds.insetBy(dx: -1, dy: -1).contains(more.frame))
            XCTAssertTrue(bounds.insetBy(dx: -1, dy: -1).contains(close.frame))
            if bounds.width < 256 {
                // ReaderCardHeaderMetrics moves 原文 into 更多 on narrow cards.
                XCTAssertFalse(toggle.exists)
                XCTAssertFalse(cardElement("translation-favorite").exists)
                let grabber = cardElement("translation-card-drag-handle")
                XCTAssertTrue(grabber.exists)
                XCTAssertLessThanOrEqual(more.frame.maxX, grabber.frame.minX)
                XCTAssertLessThanOrEqual(grabber.frame.maxX, close.frame.minX)
                more.tap()
                toggle = app.buttons.matching(NSPredicate(
                    format: "identifier == %@ OR label == %@", "translation-menu-source-toggle", "展开原文"
                )).firstMatch
                XCTAssertTrue(toggle.waitForExistence(timeout: 5))
                XCTAssertTrue(cardElement("translation-favorite").waitForExistence(timeout: 5))
                attach("iphone-narrow-source-menu")
            }
        }
        XCTAssertTrue(toggle.waitForExistence(timeout: 5), "a book's card offers 原文")
        toggle.tap()
        XCTAssertTrue(cardElement("translation-card-source-section").waitForExistence(timeout: 5), "原文 opens the passage")
        let reading = cardElement("translation-card-source-text")
        XCTAssertTrue(reading.waitForExistence(timeout: 5), "the section shows the passage")
        let original = reading.label
        XCTAssertTrue(cardElement("translation-card-source-furigana-toggle").exists, "a Japanese passage offers 注音")
        attach("book-card-source-open")

        let revise = cardElement("translation-card-source-revise")
        XCTAssertTrue(revise.waitForExistence(timeout: 5), "the section offers 修订")
        if compactLandscape {
            let scroll = cardElement("translation-result-scroll-view")
            XCTAssertTrue(scroll.waitForExistence(timeout: 5))
            let viewport = settledFrame(of: scroll)
            let visible = viewport.intersection(reading.frame)
            print("REVISION source \(reading.frame), visible \(visible), viewport \(viewport)")
            XCTAssertGreaterThanOrEqual(visible.height, min(30, reading.frame.height),
                                        "opening 原文 should reveal the first line before any manual swipe")
            // At accessibility sizes 修订 is below the reading and the language
            // row. Scroll the visible card body even if the text is clipped.
            for _ in 0 ..< 4 where !revise.isHittable {
                scroll.swipeUp(velocity: .slow)
            }
            XCTAssertTrue(revise.isHittable)
        }
        revise.tap()
        // At accessibility sizes the editor moves to the system dialog.
        let alert = app.alerts["原文修订"]
        if largeLandscape {
            XCTAssertTrue(alert.waitForExistence(timeout: 8))
            XCTAssertTrue(alert.buttons["取消"].isHittable)
            alert.buttons["取消"].tap()
            XCTAssertTrue(alert.waitForNonExistence(timeout: 5))
            XCTAssertEqual(reading.label, original)
            revise.tap()
            XCTAssertTrue(alert.waitForExistence(timeout: 8))
        }
        let editor = largeLandscape ? alert.textFields.firstMatch : cardElement("translation-card-source-editor")
        XCTAssertTrue(editor.waitForExistence(timeout: 5), "修订 opens the passage editor")
        let note = app.staticTexts["只翻译这次输入的文字，不会记在这本书里。"]
        XCTAssertTrue(note.waitForExistence(timeout: 3), "修订 on a book says the text is not kept")
        editor.tap()
        editor.typeText("XYZ")
        attach("book-card-source-editing")
        let commit = largeLandscape ? alert.buttons["重新翻译"] : cardElement("translation-card-source-commit")
        XCTAssertTrue(commit.waitForExistence(timeout: 3), "修订 offers 重新翻译")
        XCTAssertTrue(commit.isEnabled, "重新翻译 is offered once the passage differs")
        if largeLandscape {
            let bounds = app.windows.firstMatch.frame
            XCTAssertGreaterThan(bounds.width, bounds.height)
            let cancel = alert.buttons["取消"]
            let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            shot.name = UIDevice.current.userInterfaceIdiom == .pad ? "ipad-revision-actions" : "iphone-revision-actions"
            shot.lifetime = .keepAlways
            add(shot)
            XCTAssertTrue(commit.isHittable)
            XCTAssertTrue(cancel.isHittable)
            XCTAssertFalse(commit.frame.intersects(cancel.frame))
            XCTAssertTrue(bounds.insetBy(dx: -1, dy: -1).contains(alert.frame))
            if let keyboard = app.keyboards.allElementsBoundByIndex.first {
                XCTAssertFalse(keyboard.frame.intersects(commit.frame))
                XCTAssertFalse(keyboard.frame.intersects(cancel.frame))
            }
        }
        commit.tap()
        if largeLandscape { XCTAssertTrue(alert.waitForNonExistence(timeout: 8)) }

        let revised = app.descendants(matching: .any)
            .matching(NSPredicate(format: "identifier == %@ AND label CONTAINS %@", "translation-card-source-text", "XYZ"))
            .firstMatch
        XCTAssertTrue(revised.waitForExistence(timeout: 20), "原文 stays open on the corrected passage (was \(original))")
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 20), "the corrected passage is translated")
        XCTAssertFalse(cardElement("translation-card-source-editor").exists, "重新翻译 leaves 修订")
        attach("book-card-source-revised")
        app.terminate()
    }

    /// 2.9.0: the opened 原文 has a 语言 row, 源语言 → 目标语言, two menus. Each
    /// change translates this card again (the Mock answers); the card shows
    /// what 自动 came out as, and 翻译设置 are not touched. Japanese into
    /// Japanese is no translation, so that choice leaves the card without
    /// one until another target is chosen.
    func testLanguageRowOfTheOpenedSourceTranslatesTheCardAgain() {
        executionTimeAllowance = 180
        // The card's 源语言 follows 翻译设置 until the card picks its own, and
        // another test can leave 翻译设置 on 日语 in the simulator: start on 自动.
        launchSampleTextWithMockTranslation(extraArguments: [
            "-translation.sourceLanguageChoice", "automatic",
            "-translation.targetLanguage", "zh-Hans",
        ])
        translateASentence()
        let toggle = cardElement("translation-card-source-toggle")
        XCTAssertTrue(toggle.waitForExistence(timeout: 5), "a book's card offers 原文")
        toggle.tap()
        let source = cardElement("translation-card-source-language")
        let target = cardElement("translation-card-target-language")
        XCTAssertTrue(source.waitForExistence(timeout: 5), "原文 holds the 源语言 menu")
        XCTAssertTrue(target.exists, "原文 holds the 目标语言 menu")
        XCTAssertEqual(source.value as? String, "自动（日语）", "自动 shows what it came out as")
        XCTAssertEqual(target.value as? String, "简体中文")
        attach("card-language-row")

        // 目标语言 日语: Japanese into Japanese.
        chooseCardLanguage(from: target, option: "日语")
        waitUntilGone(mockTranslation, timeout: 10, "a language into itself is not translated")
        XCTAssertEqual(cardElement("translation-card-target-language").value as? String, "日语")
        XCTAssertTrue(cardElement("translation-card-source-section").exists, "原文 stays open")
        attach("card-language-same")

        // Back to 简体中文: translated again.
        chooseCardLanguage(from: cardElement("translation-card-target-language"), option: "简体中文")
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 20), "the card translates again")
        XCTAssertEqual(cardElement("translation-card-source-language").value as? String, "自动（日语）")

        // 源语言 英语: the same text, asked as English.
        chooseCardLanguage(from: cardElement("translation-card-source-language"), option: "英语")
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 20), "the card translates from the language chosen")
        XCTAssertEqual(cardElement("translation-card-source-language").value as? String, "英语")
        XCTAssertEqual(cardElement("translation-card-target-language").value as? String, "简体中文")
        attach("card-language-english")

        // 自动 again: back to what the text says.
        chooseCardLanguage(from: cardElement("translation-card-source-language"), option: "自动")
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 20))
        XCTAssertEqual(cardElement("translation-card-source-language").value as? String, "自动（日语）")
        app.terminate()
    }

    /// Opens a 语言 menu and takes `option` from it.
    private func chooseCardLanguage(from menu: XCUIElement, option: String) {
        XCTAssertTrue(menu.waitForExistence(timeout: 5), "the menu for \(option)")
        menu.tap()
        let item = app.buttons[option]
        XCTAssertTrue(item.waitForExistence(timeout: 5), "the menu lists \(option)")
        item.tap()
    }

    private func cardElement(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    /// What 2.5.0 took out of the card's 更多: 句子结构, 读懂这段, 省略与指代
    /// and AI 阅读透镜 are AI 解读 now; 划线 and 添加笔记 are 划线与笔记;
    /// 直译对照, 追问, 语境查词 and 查看翻译来源 are gone.
    private static let entriesTakenOutOfTheCardMenu = [
        "句子结构", "读懂这段", "省略与指代", "直译对照", "追问", "AI 阅读透镜",
        "语境查词 / 修改词语", "查看翻译来源", "划线", "添加笔记", "编辑划线与批注",
    ]

    func testReaderSegmentsLetVerticalDragsScrollTheSettingsList() {
        launchSampleTextWithMockTranslation(vertical: true)
        defer { app.terminate() }
        let sheet = openSettingsSheet()
        let choices = (0...2).map { app.buttons["readerTurnEffect-\($0)"].firstMatch }
        guard choices[1].waitForExistence(timeout: 5),
              let original = choices.first(where: { $0.isSelected }) else {
            return XCTFail("Missing current page-turn effect")
        }
        let other = choices[0].isSelected ? choices[1] : choices[0]
        original.press(forDuration: 0.08, thenDragTo: other)
        XCTAssertTrue(other.isSelected, "horizontal drag changes the effect")
        original.tap()
        XCTAssertTrue(original.isSelected, "tap restores the original effect")
        let center = choices[1]
        let before = center.frame.midY
        XCTAssertTrue(center.isHittable)
        let start = center.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: -175)),
                    withVelocity: .slow, thenHoldForDuration: 0.3)
        let shift = before - center.frame.midY
        print("SEGMENT-SCROLL shift=\(shift)")
        XCTAssertGreaterThan(shift, 90)
        XCTAssertTrue(original.isSelected, "vertical movement must not change the effect")
        closeSettingsSheet(sheet)
    }

    /// 2.1.0 §11 also wants the card side by side with Android's in light and
    /// dark, across the page and in vertical text. The walk above keeps light
    /// across the page; these keep the other three, as step 6 of Android's
    /// `ReaderAIActionBarTest` does: a sentence is tapped, the card and its
    /// caption are checked and their frames kept as card-caption-<paper>-
    /// <orientation>, then AI 解读 opens the explanation page (2.5.0; it
    /// answered on the card before). Across the page the card is at most
    /// half the screen and clear of the selection. Beside a vertical column
    /// it is the narrow side card, its caption still one line between 更多
    /// and 关闭, and it keeps clear of the sentence.
    ///
    /// The sample text has no vertical styles of its own, so the vertical
    /// runs open it as a vertical publication
    /// (`--jerreader-sample-vertical-ui-test`, Debug only; the book's record
    /// keeps its own layout). One state per test for the runner's
    /// three-minute cap; they run in name order and end on 浅色.
    func testCardAIOn1DarkHorizontal() {
        checkCardCaptionAndAIReading(paper: "深色", vertical: false, name: "dark-horizontal")
    }

    func testCardAIOn2DarkVertical() {
        checkCardCaptionAndAIReading(paper: "深色", vertical: true, name: "dark-vertical")
    }

    func testCardAIOn3LightVertical() {
        checkCardCaptionAndAIReading(paper: "浅色", vertical: true, name: "light-vertical")
    }

    private func checkCardCaptionAndAIReading(paper: String, vertical: Bool, name: String) {
        executionTimeAllowance = 180
        launchSampleTextWithMockTranslation(cardAI: true, vertical: vertical)
        choosePaper(paper)
        translateASentence()
        // Measured before anything is judged, so a failed check still
        // leaves its frame.
        let sideCard = vertical ? measureSideCard() : nil
        attach("card-caption-\(name)")

        if let sideCard {
            assertSideCard(sideCard, name)
            checkCardClearOfTheSentence(name)
        } else {
            checkCardGeometry(name)
        }
        assertCaptionFitsTheHeader(name, mentions: ["Mock"])
        if vertical {
            checkSideCardSource(name)
        }

        chooseFromCardMenu("AI 解读", "\(name): the card's 更多 offers AI 解读")
        _ = checkAIReadingPageAnswers("AI 解读, \(name)")
        app.terminate()
    }

    /// 2.6.1: the side card has no room for 原文 in its header (its caption
    /// was cut to 「日…」 and the capsule covered the grabber), so 原文 is
    /// first in 更多 (展开原文, then 收起原文), and 修订 types in the
    /// dialog rather than in the narrow card; its 取消 leaves 原文 open.
    private func checkSideCardSource(_ step: String) {
        XCTAssertFalse(
            cardElement("translation-card-source-toggle").exists,
            "\(step): 原文 in the side card's header"
        )
        chooseFromCardMenu("展开原文", "\(step): the side card's 更多 offers 展开原文")
        let section = cardElement("translation-card-source-section")
        XCTAssertTrue(section.waitForExistence(timeout: 5), "\(step): 展开原文 opens the passage")
        let revise = cardElement("translation-card-source-revise")
        XCTAssertTrue(revise.waitForExistence(timeout: 5), "\(step): the opened passage offers 修订")
        attach("card-source-\(step)")
        revise.tap()
        let dialog = app.alerts["原文修订"]
        XCTAssertTrue(dialog.waitForExistence(timeout: 5), "\(step): 修订 on the side card types in the dialog")
        XCTAssertFalse(cardElement("translation-card-source-editor").exists, "\(step): 修订 typed in the narrow card")
        let field = dialog.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        let before = field.value as? String
        XCTAssertFalse(before?.isEmpty ?? true)
        attach("card-source-dialog-\(step)")
        field.tap()
        field.typeText("ABC")
        dialog.buttons["取消"].tap()
        let dismissed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: dialog)
        XCTAssertEqual(XCTWaiter.wait(for: [dismissed], timeout: 5), .completed, "\(step): 取消 closes the dialog")
        XCTAssertTrue(section.exists, "\(step): 取消 leaves 原文 open")
        revise.tap()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, before, "Cancel discarded the typed draft")
        field.tap()
        field.typeText("XYZ")
        attach("card-source-edit-\(step)")
        dialog.buttons["重新翻译"].tap()
        let revised = app.descendants(matching: .any)
            .matching(NSPredicate(format: "identifier == %@ AND label CONTAINS %@",
                                  "translation-card-source-text", "XYZ")).firstMatch
        XCTAssertTrue(revised.waitForExistence(timeout: 15))
        XCTAssertTrue(mockTranslation.waitForExistence(timeout: 15))
        XCTAssertFalse(dialog.exists)
        attach("card-source-committed-\(step)")
        chooseFromCardMenu("收起原文", "\(step): 更多 offers 收起原文 while it is open")
        let closed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: section)
        XCTAssertEqual(XCTWaiter.wait(for: [closed], timeout: 5), .completed, "\(step): 收起原文 puts the passage away")
    }

    /// The explanation page that AI 解读 opens (2.5.0): titled AI 解读, on
    /// 读懂这段, with the Mock's answer. Returns its navigation bar.
    private func checkAIReadingPageAnswers(_ step: String) -> XCUIElement {
        let page = app.navigationBars["AI 解读"]
        XCTAssertTrue(page.waitForExistence(timeout: 5), "\(step): the explanation page opens")
        let answer = app.staticTexts
            .matching(NSPredicate(format: "label CONTAINS %@", "Mock 读懂"))
            .firstMatch
        XCTAssertTrue(answer.waitForExistence(timeout: 10), "\(step): the page answers 读懂这段 first")
        let comprehension = app.buttons["ai_reading_lens_comprehension"]
        XCTAssertTrue(comprehension.exists && comprehension.isSelected, "\(step): 读懂这段 is the lens shown")
        attach("card-ai-reading-\(step)")
        return page
    }

    /// 2.8.0: the header holds 原文 on the left and 更多 and 关闭 on the
    /// right (更多 on the left of a side card, which has 原文 in 更多),
    /// all in one row; what the card is about heads 更多, and VoiceOver
    /// reads it from one element at the grabber, which names the direction
    /// (and each of `mentions`) and is not in the way of the buttons.
    private func assertCaptionFitsTheHeader(_ step: String, mentions: [String] = []) {
        let caption = app.descendants(matching: .any)
            .matching(identifier: "translation-card-caption").firstMatch
        let more = app.buttons["更多翻译操作"]
        let close = app.buttons["关闭翻译"]
        guard caption.waitForExistence(timeout: 5), more.exists, close.exists else {
            XCTFail("\(step): the card has no caption, 更多 or 关闭")
            return
        }
        let frame = caption.frame
        let source = app.descendants(matching: .any)
            .matching(identifier: "translation-card-source-toggle").firstMatch
        print("CARD-HEADER \(step): \(caption.label) \(frame), 更多 \(more.frame), 关闭 \(close.frame), 原文 \(source.exists ? "\(source.frame)" : "-")")
        XCTAssertLessThan(more.frame.midX, close.frame.midX, "\(step): 更多 \(more.frame) is not left of 关闭 \(close.frame)")
        XCTAssertEqual(more.frame.midY, close.frame.midY, accuracy: 1, "\(step): 更多 and 关闭 are not on one row")
        XCTAssertFalse(frame.intersects(more.frame), "\(step): the caption element \(frame) is over 更多")
        XCTAssertFalse(frame.intersects(close.frame), "\(step): the caption element \(frame) is over 关闭")
        XCTAssertEqual(frame.midY, more.frame.midY, accuracy: 4, "\(step): the caption element is not in the header")
        if source.exists {
            XCTAssertLessThan(source.frame.maxX, frame.minX + 1, "\(step): 原文 \(source.frame) is not left of the grabber")
            XCTAssertGreaterThan(more.frame.minX, frame.maxX - 1, "\(step): 更多 \(more.frame) is not right of the grabber")
            XCTAssertEqual(source.frame.midY, more.frame.midY, accuracy: 1, "\(step): 原文 is not in the buttons' row")
        }
        XCTAssertTrue(caption.label.contains("译为"), "\(step): the caption \(caption.label) has no direction")
        for part in mentions {
            // Who translated shows once the streamed translation is whole.
            let deadline = Date().addingTimeInterval(5)
            while !caption.label.contains(part), Date() < deadline {
                Thread.sleep(forTimeInterval: 0.2)
            }
            XCTAssertTrue(caption.label.contains(part), "\(step): the caption \(caption.label) lacks \(part)")
        }
    }

    /// The direction is spoken by the header. The secondary menu keeps
    /// the provider without duplicating the direction in the visible menu.
    private func assertSecondaryMenuSource(_ step: String, mentions: [String]) {
        for part in mentions {
            let mention = app.descendants(matching: .any)
                .matching(NSPredicate(format: "label CONTAINS %@", "来源：\(part)")).firstMatch
            XCTAssertTrue(mention.exists, "\(step): 更多 does not name who translated (\(part))")
        }
    }

    /// The card and the sentence, and the card's header buttons, in window
    /// points, read before 更多 is opened.
    private struct SideCardLayout {
        var card: CGRect?
        var sentence: CGRect?
        var buttons: [String: CGRect] = [:]
    }

    /// Measures the card once it holds still (a streamed translation grows
    /// it, and the placement may move it once more). Nothing is judged here.
    private func measureSideCard() -> SideCardLayout {
        var layout = SideCardLayout()
        let card = app.descendants(matching: .any).matching(identifier: "translation-card-diagnostic").firstMatch
        let sentence = app.descendants(matching: .any).matching(identifier: "translation-source-diagnostic").firstMatch
        if card.waitForExistence(timeout: 5) {
            layout.card = settledFrame(of: card)
        }
        if sentence.waitForExistence(timeout: 5) {
            layout.sentence = sentence.frame
        }
        for label in ["更多翻译操作", "关闭翻译"] {
            let button = app.buttons[label]
            if button.waitForExistence(timeout: 3) {
                layout.buttons[label] = button.frame
            }
        }
        return layout
    }

    /// Beside a vertical column (§4): the sentence runs down the page, so
    /// the text really is vertical; the card is the narrow side card
    /// (144–220); and its header keeps 更多 and 关闭 whole inside it, on
    /// one row.
    private func assertSideCard(_ layout: SideCardLayout, _ step: String) {
        guard let card = layout.card, let sentence = layout.sentence else {
            XCTFail("\(step): the card or the selection marker was missing before 更多")
            return
        }
        print("CARD-AI \(step): card \(card), sentence \(sentence), buttons \(layout.buttons)")
        XCTAssertGreaterThan(
            sentence.height, sentence.width,
            "\(step): the sentence \(sentence) does not run down the page; the text is not vertical"
        )
        XCTAssertLessThanOrEqual(card.width, 221, "\(step): the card \(card) is wider than a side card")
        guard let more = layout.buttons["更多翻译操作"], let close = layout.buttons["关闭翻译"] else {
            XCTFail("\(step): the card's header has no 更多 or 关闭: \(layout.buttons)")
            return
        }
        XCTAssertLessThan(more.midX, close.midX, "\(step): 更多 \(more) is not left of 关闭 \(close)")
        XCTAssertEqual(more.midY, close.midY, accuracy: 1, "\(step): 更多 and 关闭 are not on one row")
        for (label, frame) in layout.buttons {
            XCTAssertTrue(
                frame.minX >= card.minX - 1 && frame.maxX <= card.maxX + 1,
                "\(step): \(label) \(frame) sticks out of the card \(card)"
            )
        }
    }

    /// On a wide card the favorite action belongs beside More and Close.
    private func assertTranslationHeader(_ step: String) {
        let favorite = app.buttons["translation-favorite"]
        XCTAssertTrue(favorite.waitForExistence(timeout: 5))
        XCTAssertTrue(["收藏译文", "取消收藏译文"].contains(favorite.label))
        XCTAssertFalse(favorite.frame.intersects(app.buttons["更多翻译操作"].frame))
        XCTAssertTrue(app.buttons["更多翻译操作"].waitForExistence(timeout: 5), "\(step): the card has 更多")
        XCTAssertTrue(app.buttons["关闭翻译"].exists, "\(step): the card has 关闭")
        let chips = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "card-ai-chip-"))
        XCTAssertEqual(chips.count, 0, "\(step): the card still shows AI chips")
        for label in ["朗读当前句段", "加入生词本"] {
            XCTAssertFalse(app.buttons[label].exists, "\(step): the card still shows \(label) outside 更多")
        }
        XCTAssertFalse(
            app.descendants(matching: .any).matching(identifier: "translation-source-badge").firstMatch.exists,
            "\(step): the card still shows its source badge"
        )
    }

    /// Opens the card's 更多 menu.
    private func openCardMenu(_ message: String) {
        let menu = app.buttons["更多翻译操作"]
        XCTAssertTrue(menu.waitForExistence(timeout: 5), "\(message): the card has 更多")
        menu.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
    }

    /// Opens the card's 更多 menu and chooses `title` in it.
    private func chooseFromCardMenu(_ title: String, _ message: String) {
        openCardMenu(message)
        let item = app.buttons[title].firstMatch
        XCTAssertTrue(item.waitForExistence(timeout: 3), message)
        item.tap()
    }

    /// Beside a vertical column the card stays in the window and off the
    /// sentence it was opened from, as Android's `assertClearOfTheSentence`.
    private func checkCardClearOfTheSentence(_ step: String) {
        let card = app.descendants(matching: .any).matching(identifier: "translation-card-diagnostic").firstMatch
        let sentence = app.descendants(matching: .any).matching(identifier: "translation-source-diagnostic").firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5), "\(step): the card marker must exist")
        XCTAssertTrue(sentence.waitForExistence(timeout: 5), "\(step): the selection marker must exist")
        let cardFrame = settledFrame(of: card)
        let sentenceFrame = sentence.frame
        let window = app.windows.firstMatch.frame
        print("CARD-AI \(step): card \(cardFrame), sentence \(sentenceFrame), window \(window)")
        XCTAssertTrue(
            window.insetBy(dx: -1, dy: -1).contains(cardFrame),
            "\(step): card \(cardFrame) leaves the window \(window)"
        )
        XCTAssertFalse(
            cardFrame.intersects(sentenceFrame),
            "\(step): card \(cardFrame) covers the selection \(sentenceFrame)"
        )
    }

    /// The element's frame once two reads 0.3 s apart agree, or the last
    /// read after about six seconds.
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

    private func checkSelectionFill(paper: String, name: String) {
        // The runner's cap; the default is two minutes.
        executionTimeAllowance = 180
        launchSampleTextWithMockTranslation()
        choosePaper(paper)
        translateASentence()
        attach("reader-selection-\(name)")
        closeTranslation()
        app.terminate()
    }

    private func launchSampleTextWithMockTranslation(
        cardAI: Bool = false, vertical: Bool = false, extraArguments: [String] = []
    ) {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ] + extraArguments
        if cardAI {
            // The Mock stands in for an AI model and streams its answers;
            // the bar is shown whatever an earlier run left in 阅读设置.
            app.launchArguments += ["--jerreader-card-ai-ui-test", "-reader.aiActionBar.hidden", "NO"]
        }
        if vertical {
            // This launch reads the sample text in vertical columns.
            app.launchArguments += ["--jerreader-sample-vertical-ui-test"]
        }
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")
        XCTAssertTrue(app.webViews.firstMatch.waitForExistence(timeout: 20), "wait for the page before settings")
        if !extraArguments.contains("-reader.layoutMode") { chooseLayout("标准") }
    }

    /// 2.1.0 §11: the card is at most half the screen high and keeps clear
    /// of the selection, read off the two diagnostic markers.
    private func checkCardGeometry(_ step: String) {
        // Let the card settle at its new height first.
        Thread.sleep(forTimeInterval: 0.6)
        let card = app.descendants(matching: .any).matching(identifier: "translation-card-diagnostic").firstMatch
        let source = app.descendants(matching: .any).matching(identifier: "translation-source-diagnostic").firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5), "\(step): the card marker must exist")
        XCTAssertTrue(source.waitForExistence(timeout: 5), "\(step): the selection marker must exist")
        let window = app.windows.firstMatch.frame
        let cardFrame = card.frame
        let sourceFrame = source.frame
        XCTAssertLessThanOrEqual(
            cardFrame.height, window.height / 2 + 1,
            "\(step): card \(cardFrame) in window \(window)"
        )
        XCTAssertFalse(
            cardFrame.intersects(sourceFrame),
            "\(step): card \(cardFrame) covers the selection \(sourceFrame)"
        )
    }

    /// 2.0.1 follow-up: the selection fill on a real book's own stylesheets
    /// (a commercial vertical Japanese EPUB with publisher CSS), one preset
    /// paper per test. The sample text only proves the fill on the reader's
    /// own markup. One paper per test because the safe runner caps a UI test
    /// at three minutes, and on a real book's page every element query takes
    /// a second or two: one trip through the settings sheet is most of that.
    /// They run in name order and end on 浅色.
    ///
    /// Needs the book a tester copied into the simulator's
    /// `tmp/JerreaderUITestBook.epub`; without it the hook falls back to the
    /// sample text and these are skipped.
    func testRealBookSelectionFillOn1Sepia() throws {
        try checkRealBookSelectionFill(paper: "护眼", name: "sepia")
    }

    func testRealBookSelectionFillOn2CoolGray() throws {
        try checkRealBookSelectionFill(paper: "冷灰", name: "cool-gray")
    }

    func testRealBookSelectionFillOn3Dark() throws {
        try checkRealBookSelectionFill(paper: "深色", name: "dark")
    }

    func testRealBookSelectionFillOn4Light() throws {
        try checkRealBookSelectionFill(paper: "浅色", name: "light")
    }

    private func checkRealBookSelectionFill(paper: String, name: String) throws {
        // The runner's cap; the default is two minutes.
        executionTimeAllowance = 300
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-mock-translation-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")
        let realTitle = app.staticTexts
            .matching(NSPredicate(format: "label CONTAINS %@", "ナミヤ"))
            .firstMatch
        guard realTitle.waitForExistence(timeout: 5) else {
            app.terminate()
            throw XCTSkip("No real book was copied into the simulator")
        }
        // Each step costs a lot on this page, so only what is not already
        // in place is done: the layout and the chapter stay from the run
        // before.
        if revealTop.exists {
            chooseLayout("标准")
        }
        let onChapterOne = app.staticTexts
            .matching(NSPredicate(format: "label BEGINSWITH %@", "第一章"))
            .firstMatch
        if !onChapterOne.exists {
            // The book opens on its cover the first time.
            app.buttons["reader-title-button"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            let chapter = app.buttons
                .matching(NSPredicate(format: "label BEGINSWITH %@", "第一章"))
                .firstMatch
            XCTAssertTrue(chapter.waitForExistence(timeout: 8), "the contents list the first chapter")
            chapter.tap()
            waitUntilGone(chapter, timeout: 8, "choosing a chapter closes the contents")
            Thread.sleep(forTimeInterval: 1.5)
        }

        choosePaper(paper)
        translateASentence()
        attach("realbook-selection-\(name)")
        closeTranslation()
        app.terminate()
    }

    /// 2.0.1 follow-up: the selection fill on 自定义背景颜色, which only had
    /// a unit test (computed styles in a web view) and no frame. On the
    /// sample text, which is quick to drive; it turns the colour off again.
    func testSelectionFillOnCustomBackground() {
        executionTimeAllowance = 180
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")
        chooseLayout("标准")
        setCustomBackground(true)
        translateASentence()
        attach("reader-selection-custom-background")
        closeTranslation()
        setCustomBackground(false)
        app.terminate()
    }

    /// Turns 阅读设置 → 背景 → 自定义背景颜色 on or off and closes the sheet.
    private func setCustomBackground(_ enabled: Bool) {
        let sheet = openSettingsSheet()
        let toggle = app.switches["自定义背景颜色"]
        reveal(toggle, "自定义背景颜色 must be reachable")
        let wanted = enabled ? "1" : "0"
        if toggle.value as? String != wanted {
            // The switch sits at the trailing end of its row.
            toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        }
        expectation(for: NSPredicate(format: "value == %@", wanted), evaluatedWith: toggle)
        waitForExpectations(timeout: 5)
        closeSettingsSheet(sheet)
    }

    /// 外观模式 (2.0.1): 跟随系统 has to follow the system while the app is
    /// open, and 浅色 / 深色 have to hold against it. Only the setting's own
    /// parameters were checked before; this flips the simulator's appearance.
    func testAppearanceModeFollowsOrHoldsAgainstTheSystem() { checkAppearance(.system) }
    func testExplicitLightSurvivesColdStartInDarkSystem() { checkAppearance(.light) }
    func testExplicitDarkSurvivesColdStartInLightSystem() { checkAppearance(.dark) }

    private enum AppearanceScenario { case system, light, dark }

    private func checkAppearance(_ scenario: AppearanceScenario) {
        let device = XCUIDevice.shared
        let original = device.appearance
        addTeardownBlock { device.appearance = original }
        func setSystem(dark: Bool) {
            let value = dark ? type(of: original).dark : type(of: original).light
            device.appearance = value
            let until = Date().addingTimeInterval(6)
            while device.appearance != value, Date() < until {
                Thread.sleep(forTimeInterval: 0.25)
            }
            XCTAssertEqual(device.appearance, value)
            print("SYSTEM-APPEARANCE requested=\(value.rawValue) actual=\(device.appearance.rawValue)")
        }
        app = XCUIApplication()
        app.launchArguments = [
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        func openTheme() {
            app.launch()
            let settingsTab = app.primaryDestination("设置")
            XCTAssertTrue(settingsTab.waitForExistence(timeout: 30))
            settingsTab.tap()
            XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
            let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "界面主题")).firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 5))
            row.tap()
            XCTAssertTrue(app.navigationBars["界面主题"].waitForExistence(timeout: 5))
        }
        openTheme()

        let followSystem = app.buttons["appearanceMode-system"]
        let light = app.buttons["appearanceMode-light"]
        let dark = app.buttons["appearanceMode-dark"]
        func choose(_ mode: XCUIElement) {
            if !mode.isSelected { mode.tap() }
            expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: mode)
            waitForExpectations(timeout: 5)
        }

        func check(_ name: String, dark: Bool) {
            let brightness = app.readerCanvasBrightness()
            attach(name)
            print("APPEARANCE-BRIGHTNESS \(name)=\(brightness)")
            XCTAssertGreaterThanOrEqual(brightness, 0, "Cannot read pixels for " + name)
            if dark { XCTAssertLessThan(brightness, 0.3, name) }
            else { XCTAssertGreaterThan(brightness, 0.7, name) }
        }
        defer { app.terminate() }
        switch scenario {
        case .system:
            setSystem(dark: false)
            choose(followSystem)
            check("appearance-follow-system-light", dark: false)
            setSystem(dark: true)
            Thread.sleep(forTimeInterval: 1.5)
            check("appearance-follow-system-dark", dark: true)
            device.press(.home)
            Thread.sleep(forTimeInterval: 2)
            let home = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            home.name = "appearance-home-screen-after-dark"
            home.lifetime = .keepAlways
            add(home)
            app.activate()
            XCTAssertTrue(app.navigationBars["界面主题"].waitForExistence(timeout: 8))
            check("appearance-follow-system-dark-after-return", dark: true)
            app.terminate()
            openTheme()
            XCTAssertTrue(followSystem.isSelected)
            check("appearance-system-cold-dark", dark: true)
        case .light:
            setSystem(dark: true)
            choose(followSystem)
            choose(light)
            check("appearance-light-after-system-dark", dark: false)
            app.terminate()
            openTheme()
            XCTAssertTrue(light.isSelected)
            check("appearance-light-under-dark-system", dark: false)
            choose(followSystem)
            check("appearance-returned-to-system", dark: true)
        case .dark:
            setSystem(dark: true)
            choose(followSystem)
            choose(dark)
            setSystem(dark: false)
            check("appearance-dark-after-system-light", dark: true)
            app.terminate()
            openTheme()
            XCTAssertTrue(dark.isSelected)
            check("appearance-dark-under-light-system", dark: true)
            choose(followSystem)
            check("appearance-final-system-light", dark: false)
        }
    }

    /// 2.0 opens a book from the shelf with the iOS 18 zoom transition, which
    /// on its own can also be dismissed by a downward swipe or a pinch. In a
    /// reader that would close the book by accident, so the reader turns
    /// those gestures off; only 关闭阅读器 closes it.
    func testReaderOpenedFromShelfIgnoresDismissGestures() {
        app = XCUIApplication()
        // On the sample text for the same reason as the layout test above.
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")
        chooseLayout("标准")

        let close = app.buttons["关闭阅读器"]
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        close.tap()
        waitUntilGone(readerSettings, timeout: 8, "关闭阅读器 returns to the shelf")

        // The book was just read, so the shelf leads with its 继续阅读 card,
        // whose cover is a zoom source like the grid covers.
        let hero = app.buttons["home-primary"].firstMatch
        XCTAssertTrue(hero.waitForExistence(timeout: 8), "the shelf shows the book just read")
        XCTAssertEqual(hero.label, "接着读")
        XCTAssertTrue(app.staticTexts["home-title"].exists)
        attach("library-continue-reading")
        hero.tap()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 30), "the desk reopens the reader")
        Thread.sleep(forTimeInterval: 1.5)

        func assertStillReading(_ gesture: String) {
            Thread.sleep(forTimeInterval: 1.5)
            XCTAssertTrue(readerSettings.exists, "\(gesture) must not close the reader")
            XCTAssertTrue(close.exists, "\(gesture) must not close the reader")
        }
        app.swipeDown(velocity: .fast)
        assertStillReading("a fast downward swipe")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.28))
            .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.96)))
        assertStillReading("a long downward drag")
        app.pinch(withScale: 0.4, velocity: -2)
        assertStillReading("a pinch")
        attach("reader-after-dismiss-gestures")

        close.tap()
        waitUntilGone(readerSettings, timeout: 8, "关闭阅读器 still closes the reader")
        XCTAssertTrue(hero.waitForExistence(timeout: 8), "the reader closes back to the shelf")
        app.terminate()
    }

    /// 2.0.1, two shelf fixes that had no test:
    ///
    /// - 批量整理 used to start with 修改文件夹 on and its folder empty, so a
    ///   batch that only added a tag moved every chosen book out of its
    ///   folder. It now starts off.
    /// - When the folder being filtered on lost its last book, the filter
    ///   stayed on: an empty shelf, and no folder row left to switch back.
    ///   The shelf now falls back to 全部书籍.
    /// - (Found by this test, 11-21) a book row in 批量整理 only answered taps
    ///   on its title and circle, not the gap between them; the row is tapped
    ///   in its middle on purpose.
    ///
    /// Uses the sample text book and leaves it with no folder and no tag.
    func testBatchTaggingKeepsTheFolderAndAnEmptiedFolderFilterFallsBack() {
        executionTimeAllowance = 360
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")
        chooseLayout("标准")
        let close = app.buttons["关闭阅读器"]
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        close.tap()
        waitUntilGone(readerSettings, timeout: 8, "关闭阅读器 returns to the shelf")

        let allNovels = app.buttons["全部小说"].firstMatch
        XCTAssertTrue(allNovels.waitForExistence(timeout: 8))
        allNovels.tap()
        let folder = "批量整理测试"
        let tag = "标签" + String(UUID().uuidString.prefix(6))
        editSampleBook(folder: folder)
        let chip = app.buttons["\(folder)，1 本"]
        XCTAssertTrue(chip.waitForExistence(timeout: 5), "the folder shows on the shelf")

        let shelfMore = app.buttons["书架更多操作"]
        XCTAssertTrue(shelfMore.waitForExistence(timeout: 5))
        shelfMore.tap()
        let batchEntry = app.buttons["批量整理小说"]
        XCTAssertTrue(batchEntry.waitForExistence(timeout: 3))
        batchEntry.tap()
        let batch = app.navigationBars["批量整理"]
        XCTAssertTrue(batch.waitForExistence(timeout: 5))
        // Long-lived simulator stores also contain annotated sample books.
        // Select the exact one in this folder before scrolling to the editor.
        let row = app.collectionViews.buttons.matching(NSPredicate(
            format: "label BEGINSWITH %@ AND label CONTAINS %@", "Jerreader 测试书、", folder
        )).firstMatch
        for _ in 0..<12 where !row.exists || !row.isHittable { app.swipeUp() }
        XCTAssertTrue(row.isHittable, "the sample book is in the list")
        row.tap() // its middle, where the row is blank
        let selected = expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: row)
        wait(for: [selected], timeout: 3)
        let changesFolder = app.switches["修改文件夹"]
        for _ in 0..<8 where !changesFolder.exists || !changesFolder.isHittable { app.swipeUp() }
        XCTAssertTrue(changesFolder.waitForExistence(timeout: 3))
        XCTAssertEqual(changesFolder.value as? String, "0", "修改文件夹 starts off")
        let addsTags = app.switches["追加标签"]
        for _ in 0..<5 where !addsTags.exists || !addsTags.isHittable { app.swipeUp() }
        XCTAssertTrue(addsTags.isHittable)
        addsTags.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        XCTAssertEqual(addsTags.value as? String, "1", "追加标签 turns on")
        let tagField = app.textFields["标签，用逗号分隔"]
        for _ in 0..<3 where !tagField.exists || !tagField.isHittable { app.swipeUp() }
        XCTAssertTrue(tagField.waitForExistence(timeout: 3))
        tagField.tap()
        tagField.typeText(tag)
        attach("batch-organize-tag-only")
        batch.buttons["应用"].tap()
        waitUntilGone(batch, timeout: 5, "应用 closes 批量整理")
        XCTAssertTrue(chip.waitForExistence(timeout: 5), "adding a tag keeps the book in its folder")

        chip.tap()
        Thread.sleep(forTimeInterval: 0.8)
        XCTAssertTrue(sampleBookMenu.exists, "the folder holds the sample book")
        attach("shelf-filtered-to-folder")

        // The folder loses its only book while it is the filter.
        editSampleBook(folder: "", removingTag: tag)
        waitUntilGone(chip, timeout: 5, "the emptied folder leaves the shelf")
        XCTAssertFalse(
            app.staticTexts["请清除搜索文字，或切换文件夹、格式。"].exists,
            "the shelf must not stay filtered on a folder that is gone"
        )
        XCTAssertTrue(sampleBookMenu.waitForExistence(timeout: 5), "the shelf shows every book again")
        attach("shelf-after-folder-emptied")
        app.terminate()
    }

    /// 2.0.1: in 阅读导航 → 批注, 编辑 did nothing until the panel was closed
    /// by hand. The editor and the panel were two sheets of the reader
    /// screen, and only one shows at a time; the editor now opens over the
    /// panel. The highlight made here is deleted from that editor.
    func testEditingAHighlightFromTheNavigationPanelOpensOverIt() {
        executionTimeAllowance = 300
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 60), "The sample book must open")
        chooseLayout("标准")

        let panel = app.navigationBars["阅读导航"]
        let rows = app.collectionViews.cells
        let noAnnotations = app.staticTexts["还没有划线或笔记"]
        // Highlights a run that stopped early left on the sample text go first.
        openAnnotationsPanel()
        for _ in 0 ..< 6 where rows.firstMatch.exists {
            let before = rows.count
            rows.firstMatch.swipeLeft()
            let remove = app.buttons["删除"]
            if remove.waitForExistence(timeout: 2) {
                remove.tap()
            }
            let fewer = XCTNSPredicateExpectation(
                predicate: NSPredicate(format: "count < %d", before),
                object: rows
            )
            _ = XCTWaiter.wait(for: [fewer], timeout: 3)
        }
        XCTAssertTrue(noAnnotations.waitForExistence(timeout: 3), "the book starts with no highlight")
        panel.buttons["完成"].tap()
        waitUntilGone(panel, timeout: 5, "完成 closes the panel")

        // 2.5.0: 划线与笔记 opens the editor, whose 保存 makes the highlight.
        translateASentence()
        let cardMenu = app.buttons["更多翻译操作"]
        XCTAssertTrue(cardMenu.waitForExistence(timeout: 5), "the card has its more menu")
        cardMenu.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let highlight = app.buttons["划线与笔记"]
        XCTAssertTrue(highlight.waitForExistence(timeout: 3), "the card's menu offers 划线与笔记")
        highlight.tap()
        // 2.5.0 review: the editor is titled 划线与笔记 for a new highlight
        // and an old one alike; only an old one can be deleted.
        let newNote = app.navigationBars["划线与笔记"]
        XCTAssertTrue(newNote.waitForExistence(timeout: 5), "划线与笔记 opens the editor")
        XCTAssertFalse(app.buttons["删除划线与笔记"].exists, "a new highlight has nothing to delete")
        newNote.buttons["保存"].tap()
        waitUntilGone(newNote, timeout: 5, "保存 closes the editor")
        if app.buttons["关闭翻译"].waitForExistence(timeout: 2) {
            closeTranslation()
        }

        openAnnotationsPanel()
        XCTAssertTrue(rows.firstMatch.waitForExistence(timeout: 5), "the highlight is listed")
        XCTAssertEqual(rows.count, 1)
        rows.firstMatch.swipeRight()
        let edit = app.buttons["编辑"]
        XCTAssertTrue(edit.waitForExistence(timeout: 3), "swiping a row offers 编辑")
        edit.tap()

        let editor = app.navigationBars["划线与笔记"]
        XCTAssertTrue(editor.waitForExistence(timeout: 5), "编辑 opens the editor at once")
        // iOS 26 stacks the editor over the panel at the same height and
        // leaves the covered panel out of the accessibility tree (2.8.0);
        // that the panel stayed open is checked once the editor closes.
        if #unavailable(iOS 26) {
            XCTAssertTrue(panel.exists, "the panel stays open under the editor")
        }
        attach("annotation-editor-over-navigation")

        // At the panel's half height the delete button is below the screen,
        // and XCUITest still calls it hittable, so its frame is checked
        // against the window. A swipe on the editor's title bar did not
        // always pull the sheet up (run 20261122-023903), so the form just
        // under the title is dragged up, which grows the sheet or scrolls
        // it, until the button is on screen.
        // iOS 26 builds the form's rows only as they come on screen, so the
        // button may not exist until the form has been dragged up (2.8.0).
        let delete = app.buttons["删除划线与笔记"]
        let screen = app.windows.firstMatch.frame
        let origin = app.coordinate(withNormalizedOffset: .zero)
        for _ in 0 ..< 4 where !(delete.exists && delete.frame.maxY <= screen.maxY - 24) {
            origin.withOffset(CGVector(dx: screen.midX, dy: editor.frame.maxY + 36))
                .press(forDuration: 0.05, thenDragTo: origin.withOffset(
                    CGVector(dx: screen.midX, dy: screen.minY + 90)))
            Thread.sleep(forTimeInterval: 0.8)
        }
        attach("annotation-editor-full-height")
        XCTAssertTrue(delete.waitForExistence(timeout: 3), "编辑 opens the form of the saved highlight, which can delete it")
        XCTAssertLessThanOrEqual(delete.frame.maxY, screen.maxY - 24, "the delete button is on screen")
        delete.tap()
        waitUntilGone(editor, timeout: 5, "删除 closes the editor")
        XCTAssertTrue(panel.exists, "and leaves the panel")
        XCTAssertTrue(noAnnotations.waitForExistence(timeout: 5), "the highlight is gone")
        attach("annotation-deleted-from-navigation")
        panel.buttons["完成"].tap()
        waitUntilGone(panel, timeout: 5, "完成 closes the panel")
        app.terminate()
    }

    /// Opens 阅读导航 on its 批注 tab.
    private func openAnnotationsPanel() {
        app.buttons["reader-title-button"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        XCTAssertTrue(app.navigationBars["阅读导航"].waitForExistence(timeout: 5))
        let annotationsTab = app.buttons["批注"]
        XCTAssertTrue(annotationsTab.waitForExistence(timeout: 3))
        annotationsTab.tap()
        Thread.sleep(forTimeInterval: 0.6)
    }

    private var sampleBookMenu: XCUIElement {
        app.buttons
            .matching(NSPredicate(format: "label == %@", "Jerreader 测试书的更多操作"))
            .firstMatch
    }

    /// Sets the sample book's folder in 管理书籍; with `removingTag`, first
    /// checks that the tag is there and then tries to clear the tags.
    ///
    /// A unique tag prevents a previous run's leftover from satisfying the check.
    private func editSampleBook(folder: String, removingTag tag: String? = nil) {
        let menu = sampleBookMenu
        XCTAssertTrue(menu.waitForExistence(timeout: 8), "the sample book is on the shelf")
        for _ in 0 ..< 4 where !menu.isHittable {
            app.swipeUp()
        }
        menu.tap()
        let edit = app.buttons["编辑书籍信息"]
        XCTAssertTrue(edit.waitForExistence(timeout: 3))
        edit.tap()
        let bar = app.navigationBars["管理书籍"]
        XCTAssertTrue(bar.waitForExistence(timeout: 5))

        let folderField = app.textFields["文件夹，例如：日本文学"]
        for _ in 0 ..< 4 where !folderField.isHittable {
            app.swipeUp()
        }
        replaceText(in: folderField, with: folder, placeholder: "文件夹，例如：日本文学")
        if let tag {
            // The tags field grows with its text (axis: .vertical), so it is a
            // text view, and once it holds text its placeholder is not its
            // label. Find it by what 批量整理 put in it.
            let holdsTag = NSPredicate(format: "value CONTAINS %@", tag)
            let tagViews = app.textViews.matching(holdsTag)
            let tags = tagViews.count > 0 ? tagViews.firstMatch : app.textFields.matching(holdsTag).firstMatch
            if !tags.waitForExistence(timeout: 3) {
                let tree = XCTAttachment(string: app.debugDescription)
                tree.name = "book-edit-tree"
                tree.lifetime = .keepAlways
                add(tree)
            }
            XCTAssertTrue(tags.exists, "批量整理 added the tag to the book")
            // The keyboard the folder field brought up covers the field.
            let returnKey = app.keyboards.buttons
                .matching(NSPredicate(format: "label ==[c] %@", "return"))
                .firstMatch
            if !tags.isHittable, returnKey.exists {
                returnKey.tap()
            }
            for _ in 0 ..< 3 where !tags.isHittable {
                app.swipeUp()
            }
            replaceText(in: tags, with: "", placeholder: "标签，用逗号分隔")
        }
        attach("book-edit-folder-\(folder.isEmpty ? "cleared" : "set")")
        bar.buttons["保存"].tap()
        waitUntilGone(bar, timeout: 8, "保存 closes 管理书籍")
    }

    /// Empties a text field and types `text`. The texts here are short, so a
    /// tap in the middle of the field lands after the last character.
    private func replaceText(in field: XCUIElement, with text: String, placeholder: String) {
        field.tap()
        let current = (field.value as? String) ?? ""
        if !current.isEmpty, current != placeholder {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: current.count + 2))
        }
        if !text.isEmpty {
            field.typeText(text)
        }
    }
}

/// 2.1.0 §2 on a real book: a selection over Japanese with furigana is one
/// region. Each selected kanji and its reading lie in one tile, with no gap
/// and no second outline between them, and each selected line is one tile;
/// for a tapped sentence and for a long-press selection, in vertical and in
/// horizontal text. The book is the one a tester placed in the simulator's
/// `tmp/JerreaderUITestBook.epub`, never kept in the project, and it is only
/// read. The run needs `JERREADER_RUN_REAL_RUBY_UI_TESTS=1` (passed through
/// xcodebuild as `TEST_RUNNER_JERREADER_RUN_REAL_RUBY_UI_TESTS`). Each case
/// keeps the whole screen and a crop around the selection,
/// `ios-ruby-<quick|native>-<vertical|horizontal>` and `…-crop`, and prints
/// what was painted as counts and frames: no log line, message or text
/// attachment quotes the book. Android checks the same four cases in
/// ReaderRubySelectionTest, on a book of its own.
@MainActor
final class JerreaderRubyRegionUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        // A fault in the first case still leaves the second its frames.
        continueAfterFailure = true
        executionTimeAllowance = 420
    }

    // Keep the cases separate even with extra time for slow AX snapshots. On the real book
    // every query takes seconds, so launching takes about 30 s, the tap about
    // 20 s and each long press with its checks 40-50 s: all three presses in
    // one case ran to 175-180 s on 11-23 and past 180 s on 11-24. So each
    // writing direction has four cases: the tap and the quarter press, then
    // the centre, then three quarters, all on the ruby's first kanji; then a
    // press in the middle of a ruby of two or more kanji.
    func testRubyRegionsOnARealBook1Vertical() throws {
        try checkRubyRegions(orientation: "publication", name: "vertical", quickTap: true, presses: [("quarter", 0.25)])
    }

    func testRubyRegionsOnARealBook2VerticalCentre() throws {
        try checkRubyRegions(orientation: "publication", name: "vertical", quickTap: false, presses: [("centre", 0.5)])
    }

    func testRubyRegionsOnARealBook3VerticalThreeQuarters() throws {
        try checkRubyRegions(
            orientation: "publication", name: "vertical", quickTap: false, presses: [("three-quarters", 0.75)]
        )
    }

    func testRubyRegionsOnARealBook4Horizontal() throws {
        try checkRubyRegions(orientation: "horizontal", name: "horizontal", quickTap: true, presses: [("quarter", 0.25)])
    }

    func testRubyRegionsOnARealBook5HorizontalCentre() throws {
        try checkRubyRegions(orientation: "horizontal", name: "horizontal", quickTap: false, presses: [("centre", 0.5)])
    }

    func testRubyRegionsOnARealBook6HorizontalThreeQuarters() throws {
        try checkRubyRegions(
            orientation: "horizontal", name: "horizontal", quickTap: false, presses: [("three-quarters", 0.75)]
        )
    }

    func testRubyRegionsOnARealBook7VerticalMiddle() throws {
        try checkRubyRegions(orientation: "publication", name: "vertical", quickTap: false, presses: [], middle: true)
    }

    func testRubyRegionsOnARealBook8HorizontalMiddle() throws {
        try checkRubyRegions(orientation: "horizontal", name: "horizontal", quickTap: false, presses: [], middle: true)
    }

    // MARK: 2.10.0 the reading window on the real book

    /// The user's picture 2 (vertical): a tapped sentence's window does not
    /// cover the tapped column, and its last row is whole. Frames only: the
    /// book's words are never quoted.
    func testVerticalTapInsideChapterPreservesColumnWhenExpanded() throws {
        try requireRealBook()
        let geometry = launchRealBook(orientation: "publication", progression: 0.48)
        let target = try XCTUnwrap(settled(geometry, timeout: 25, where: { $0.target != nil })?.target)
        let glyph = target.firstRect
        let folder = ProcessInfo.processInfo.environment["JERREADER_CAPTURE_FOLDER"].map { URL(fileURLWithPath: $0) }
        func captureFrame(_ name: String) throws {
            if let folder { try app.screenshot().pngRepresentation.write(to: folder.appendingPathComponent("shot-1-\(name).png")) }
        }
        try captureFrame("before")
        if let folder {
            try Data().write(to: folder.appendingPathComponent("1.go"))
            Thread.sleep(forTimeInterval: 1.2)
        }
        defer {
            if let folder { try? Data().write(to: folder.appendingPathComponent("1.end")) }
            app.terminate()
        }
        coordinate(glyph.center).tap()
        let card = app.descendants(matching: .any).matching(identifier: "translation-card-diagnostic").firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 12))
        Thread.sleep(forTimeInterval: 0.9)
        let small = card.frame
        try captureFrame("small")
        let toggle = app.descendants(matching: .any).matching(identifier: "translation-card-source-toggle").firstMatch
        if toggle.waitForExistence(timeout: 8), toggle.isHittable {
            toggle.tap()
        } else {
            let menu = app.buttons["更多翻译操作"]
            guard menu.waitForExistence(timeout: 8) else {
                XCTFail("The translated sentence must provide a source toggle or menu.")
                return
            }
            menu.tap()
            let expand = app.buttons["展开原文"]
            XCTAssertTrue(expand.waitForExistence(timeout: 5))
            expand.tap()
        }
        XCTAssertTrue(app.textViews["translation-card-source-text"].waitForExistence(timeout: 6))
        Thread.sleep(forTimeInterval: 1)
        let big = card.frame
        try captureFrame("expanded")
        print("VERTICAL-48 glyph=\(glyph) small=\(small) big=\(big)")
        XCTAssertFalse(small.intersects(glyph))
        XCTAssertFalse(big.intersects(glyph))
        XCTAssertGreaterThan(big.height, small.height)
        XCTAssertEqual(big.minX, small.minX, accuracy: 1)
        XCTAssertTrue(app.windows.firstMatch.frame.insetBy(dx: -1, dy: -1).contains(big))
    }

    func testRealBookVerticalTapWindowKeepsClearOfTheTappedColumnAndShowsItsLastRow() throws {
        try requireRealBook()
        let geometry = launchRealBook(orientation: "publication")
        guard let target = settled(geometry, timeout: 25, where: { $0.target != nil })?.target else {
            XCTFail("The ruby to tap was never measured")
            return
        }
        let kanji = target.firstRect
        coordinate(kanji.center).tap()
        let card = app.descendants(matching: .any)
            .matching(identifier: "translation-card-diagnostic").firstMatch
        let text = app.textViews
            .matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 20), "the window must open on a tap")
        XCTAssertTrue(text.waitForExistence(timeout: 20), "the translation must arrive")
        Thread.sleep(forTimeInterval: 1.0)
        guard let painted = settled(geometry, timeout: 10, where: { $0.kind == "quick" && !$0.tiles.isEmpty })
        else {
            XCTFail("the tapped sentence was never painted: \(RubyRegionGeometry.summary(of: geometry.value))")
            return
        }
        let cardFrame = card.frame
        let screen = app.windows.firstMatch.frame
        // The column that was tapped: the selected run holding the kanji.
        let column = painted.tileRects.first { $0.insetBy(dx: -1, dy: -1).contains(kanji.center) } ?? kanji
        print("REAL-WINDOW vertical card=\(cardFrame) column=\(column) kanji=\(kanji) screen=\(screen)")
        XCTAssertFalse(cardFrame.intersects(column), "the window covers the tapped column: \(cardFrame) over \(column)")
        XCTAssertFalse(cardFrame.intersects(kanji), "the window covers the tapped kanji")
        XCTAssertTrue(
            screen.insetBy(dx: -1, dy: -1).contains(cardFrame),
            "the window leaves the screen: \(cardFrame) in \(screen)"
        )
        // The last row is whole: the text ends inside the scrolling part.
        let scroll = app.descendants(matching: .any)
            .matching(identifier: "translation-result-scroll-view").firstMatch
        XCTAssertTrue(scroll.waitForExistence(timeout: 5), "the window's scroll part must exist")
        let textFrame = text.frame
        let scrollFrame = scroll.frame
        print("REAL-WINDOW vertical text=\(textFrame) scroll=\(scrollFrame)")
        XCTAssertLessThanOrEqual(textFrame.maxY, scrollFrame.maxY + 1, "the last row is cut off: \(textFrame) in \(scrollFrame)")
        XCTAssertGreaterThanOrEqual(textFrame.minY, scrollFrame.minY - 1, "the first row is cut off")
        XCTAssertTrue(scroll.frame.maxY <= cardFrame.maxY + 1 && scroll.frame.minY >= cardFrame.minY - 1,
                      "the scrolling part leaves the window")
        capture("ios-vertical-window", around: [column, cardFrame])
        app.terminate()
    }

    /// The user's picture 1 (horizontal): a sentence that begins with one
    /// kanji with a reading at the end of a line and goes on in the next is
    /// painted as one block. The page names such a kanji by geometry; the
    /// check taps it and counts what was painted.
    func testRealBookHorizontalSentenceFromALineEndKanjiIsOneBlock() throws {
        try requireRealBook()
        // Begin just before page 17 of the local chapter. Establish that
        // the real book reached the requested position before looking
        // for a sentence with a reading across the line break.
        let geometry = launchRealBook(orientation: "horizontal", progression: 0.24)
        let start = try XCTUnwrap(settled(geometry, timeout: 20, where: { page in
            guard let scroll = page.scroll, scroll.count >= 3, scroll[2] > 0 else { return false }
            return abs(scroll[0] / scroll[2] - 0.24) < 0.04
        })?.scroll, "The reader did not reach the requested horizontal chapter position.")
        print("REAL-WINDOW horizontal start offset=\(start[0]) width=\(start[2])")
        var picked: CGRect?
        var lastOffset: CGFloat?
        var stuck = 0
        for turn in 0 ..< 8 {
            if let page = settled(geometry, timeout: 15, where: { _ in true }) {
                if let found = page.lineEndSentences?.first {
                    picked = RubyRegionGeometry.rect(found)
                    break
                }
                // The page must have moved since the last turn; a chapter
                // that ends stops the search (three swipes went nowhere).
                let offset = page.scroll?.first
                stuck = (turn > 0 && offset == lastOffset) ? stuck + 1 : 0
                if stuck >= 3 { break }
                lastOffset = offset
                print("REAL-WINDOW horizontal: no sentence begins at a line end with a reading on page \(turn + 1), offset \(String(describing: offset)), counts \(page.lineEndCounts ?? [])")
            }
            app.webViews.firstMatch.swipeLeft()
            Thread.sleep(forTimeInterval: 1.5)
        }
        guard let kanji = picked else {
            app.terminate()
            throw XCTSkip("No sentence in the pages searched begins at a line end with a reading")
        }
        print("REAL-WINDOW horizontal: tapping the character at \(kanji)")
        for attempt in 1 ... 2 {
            coordinate(kanji.center).tap()
            if app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果"))
                .firstMatch.waitForExistence(timeout: 10) { break }
            print("REAL-WINDOW horizontal: no window after tap \(attempt)")
        }
        guard let painted = settled(geometry, timeout: 10, where: { $0.kind == "quick" && !$0.tiles.isEmpty })
        else {
            XCTFail("the tapped sentence was never painted: \(RubyRegionGeometry.summary(of: geometry.value))")
            return
        }
        let tiles = painted.tileRects
        let first = tiles.first { $0.insetBy(dx: -1, dy: -1).contains(kanji.center) }
        print("REAL-WINDOW horizontal: tiles=\(tiles) rings=\(painted.rings ?? -1) lines=\(painted.lines)")
        XCTAssertGreaterThanOrEqual(tiles.count, 2, "the sentence should run over two or more lines")
        XCTAssertNotNil(first, "the tapped character lies in no tile")
        if let first {
            XCTAssertLessThan(first.width, kanji.width * 4.6, "the first line should hold only a few characters: \(first)")
        }
        // Lines that run on under one another along the line are one block.
        let ordered = tiles.sorted { $0.minY < $1.minY }
        var blocks = ordered.isEmpty ? 0 : 1
        for (above, below) in zip(ordered, ordered.dropFirst())
        where min(above.maxX, below.maxX) - max(above.minX, below.minX) <= 0 {
            blocks += 1
        }
        XCTAssertGreaterThanOrEqual(
            ordered.count - blocks, 1,
            "the picked sentence should have a line running on under the first: \(tiles)"
        )
        XCTAssertEqual(
            painted.rings, blocks,
            "the sentence must be painted as \(blocks) block(s) for tiles \(tiles), not \(painted.rings ?? -1)"
        )
        capture("ios-selection-line-end-ruby", around: tiles)
        app.terminate()
    }

    private func requireRealBook() throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1" else {
            throw XCTSkip("Place a Japanese EPUB with furigana in the app's tmp/JerreaderUITestBook.epub "
                + "and set JERREADER_RUN_REAL_RUBY_UI_TESTS=1")
        }
    }

    /// Opens the real book at its first text chapter, in the layout asked
    /// for, with the Mock translation, and returns the geometry marker.
    /// `progression` opens the chapter that far in (a UI-test launch argument
    /// of the reader), for checks that cannot afford the pages before it.
    private func launchRealBook(orientation: String, progression: Double? = nil) -> XCUIElement {
        let href = ProcessInfo.processInfo.environment["JERREADER_RUBY_BOOK_HREF"] ?? "p-001"
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test", "--jerreader-sample-book-ui-test",
            "--jerreader-ruby-region-ui-test", "--jerreader-offline-translation-ui-test",
            "--jerreader-selection-test-href=\(href)",
            "--jerreader-selection-orientation=\(orientation)",
            "-ApplePersistenceIgnoreState", "YES"
        ] + (progression.map { ["--jerreader-selection-test-progression=\($0)"] } ?? [])
        app.launch()
        XCTAssertTrue(app.otherElements["selection-ruby-target"].waitForExistence(timeout: 60), "no ruby on the first page")
        let layout = app.otherElements["layout-diagnostic-status"]
        let expected = orientation == "publication" ? "publication|vertical-rl|" : "horizontal|horizontal-tb|"
        XCTAssertTrue(
            waitUntil(timeout: 20) { (layout.value as? String)?.hasPrefix(expected) == true },
            "The page is not laid out \(orientation): \(String(describing: layout.value))"
        )
        let geometry = app.otherElements["ruby-region-geometry"]
        XCTAssertTrue(geometry.waitForExistence(timeout: 5))
        return geometry
    }

    private func checkRubyRegions(
        orientation: String,
        name: String,
        quickTap: Bool,
        presses: [(place: String, fraction: CGFloat)],
        middle: Bool = false
    ) throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1" else {
            throw XCTSkip(
                "Place a Japanese EPUB with furigana in the app's tmp/JerreaderUITestBook.epub "
                    + "and set JERREADER_RUN_REAL_RUBY_UI_TESTS=1"
            )
        }
        // The book's first text chapter; in the book this was written on it
        // is p-001.
        let href = ProcessInfo.processInfo.environment["JERREADER_RUBY_BOOK_HREF"] ?? "p-001"
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-sample-book-ui-test",
            "--jerreader-ruby-region-ui-test",
            "--jerreader-selection-test-href=\(href)",
            "--jerreader-selection-orientation=\(orientation)",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        guard app.otherElements["selection-ruby-target"].waitForExistence(timeout: 60) else {
            capture("ios-ruby-page-\(name)", around: [])
            XCTFail("The placed book showed no ruby on the first page of \(href)")
            return
        }
        let layout = app.otherElements["layout-diagnostic-status"]
        let expectedLayout = orientation == "publication"
            ? "publication|vertical-rl|"
            : "horizontal|horizontal-tb|"
        XCTAssertTrue(
            waitUntil(timeout: 20) { (layout.value as? String)?.hasPrefix(expectedLayout) == true },
            "The page is not laid out \(name): \(String(describing: layout.value))"
        )
        let geometry = app.otherElements["ruby-region-geometry"]
        XCTAssertTrue(geometry.waitForExistence(timeout: 5))
        // Vertical text can still be settling: the ruby is measured until it
        // holds still.
        guard let page = settled(geometry, timeout: 20, where: { $0.target != nil }),
              let target = page.target
        else {
            capture("ios-ruby-page-\(name)", around: [])
            XCTFail("The ruby to press was never measured: \(RubyRegionGeometry.summary(of: geometry.value))")
            return
        }
        print("RUBY-REGION \(name) layout=\(String(describing: layout.value)) target at \(target.firstRect)")
        // The page as it opened, before anything is pressed, to tell a page
        // drawn out of place from the start from one moved by a press.
        let openedName = "ios-ruby-opened-\(name)-\(presses.first?.place ?? (middle ? "middle" : "tap"))"
        let opened = XCTAttachment(screenshot: app.screenshot())
        opened.name = openedName
        opened.lifetime = .keepAlways
        add(opened)
        let openedValue = geometry.value as? String
        print("RUBY-REGION \(name) when opened: \(RubyRegionGeometry.summary(of: openedValue))")
        if let report = openedValue.flatMap(RubyRegionGeometry.decode)?.layerReport {
            print("RUBY-REGION \(name) layers when opened:\n\(report)")
        }

        if quickTap { checkQuickTap(on: target, geometry: geometry, name: name) }
        if !presses.isEmpty { checkLongPress(geometry: geometry, name: name, presses: presses) }
        if middle {
            guard page.twoKanji != nil else {
                app.terminate()
                throw XCTSkip("The first page of the book shows no ruby of two or more kanji")
            }
            checkMiddlePress(geometry: geometry, name: name)
        }
        app.terminate()
    }

    /// A long press in the middle of a ruby of two or more kanji selects a
    /// word that holds one of them, its furigana inside one region. Where the
    /// first kanji's reading is longer than it, the middle lies in the blank
    /// room the reading leaves between the kanji; Android's WebView selected
    /// nothing there, or a word further on (11-24), and both readers now
    /// count such a press as the ruby's nearest kanji. The log says whether
    /// the point was in that room, by frames only.
    private func checkMiddlePress(geometry: XCUIElement, name: String) {
        let label = "native \(name) middle"
        let shot = "ios-ruby-native-\(name)-middle"
        guard let page = settled(geometry, timeout: 8, where: { $0.twoKanji != nil }),
              let ruby = page.twoKanji
        else {
            XCTFail("\(label): the ruby to press was lost: \(RubyRegionGeometry.summary(of: geometry.value))")
            return
        }
        let point = ruby.frameRect.center
        let inRoom = !ruby.glyphRects.contains { $0.contains(point) }
        print(
            "RUBY-REGION \(label) at \(point): \(ruby.glyphRects.count) kanji at \(ruby.glyphRects), "
                + "in the room between them=\(inRoom)"
        )
        guard let painted = longPress(at: point, geometry: geometry, label: label) else {
            capture(shot, around: [])
            XCTFail("\(label): a long press at \(point) in the middle of the ruby at \(ruby.frameRect) painted no selection")
            return
        }
        let holdsKanji = painted.tileRects.contains { tile in
            ruby.glyphRects.contains { tile.insetBy(dx: -0.5, dy: -0.5).contains($0.center) }
        }
        print("RUBY-REGION \(label): tiles hold a kanji of the ruby=\(holdsKanji)")
        XCTAssertTrue(
            holdsKanji,
            "\(label): a long press at \(point) must select a kanji of the ruby at \(ruby.glyphRects), "
                + "the tiles are \(painted.tileRects)"
        )
        let highlight = app.otherElements["epub-base-selection-highlight"]
        let highlighted = highlight.exists ? (highlight.value as? String ?? "") : ""
        capture(shot, around: painted.regionRects + ruby.glyphRects)
        report(painted, label, highlighted: highlighted)
        assertOneRegion(painted, label)
        checkPageHeldStill(geometry: geometry, painted: painted, label: label, shot: shot)
    }

    /// The page holds still under a painted selection. The selection view is
    /// drawn once in window points and follows the page only when the
    /// selection or the reading position changes; on 11-25 the screenshot of
    /// the vertical three-quarters press showed the text 33 pt above its
    /// selection and cut off along the top of the reader, though the frames
    /// read just before it were right. So the frames are read again after the
    /// screenshot and, with a second screenshot, 3 s later: each selected
    /// kanji must stay where it was painted and inside a tile.
    private func checkPageHeldStill(
        geometry: XCUIElement,
        painted: RubyRegionGeometry,
        label: String,
        shot: String
    ) {
        let after = geometry.value as? String
        print("RUBY-REGION \(label) after the screenshot: \(RubyRegionGeometry.summary(of: after))")
        Thread.sleep(forTimeInterval: 3)
        let later = XCTAttachment(screenshot: app.screenshot())
        later.name = shot + "-later"
        later.lifetime = .keepAlways
        add(later)
        let last = geometry.value as? String
        print("RUBY-REGION \(label) 3 s later: \(RubyRegionGeometry.summary(of: last))")
        if let report = last.flatMap(RubyRegionGeometry.decode)?.layerReport {
            print("RUBY-REGION \(label) layers 3 s later:\n\(report)")
        }
        let selected = painted.rubies.filter { $0.selected == "whole" }
        for (when, raw) in [("after the screenshot", after), ("3 s later", last)] {
            guard let now = raw.flatMap(RubyRegionGeometry.decode) else {
                XCTFail("\(label): \(when) the frames could not be read: \(RubyRegionGeometry.summary(of: raw))")
                continue
            }
            let held = now.rubies.filter { $0.selected == "whole" }
            guard held.count == selected.count else {
                XCTFail("\(label): \(when) \(held.count) kanji are selected whole, \(selected.count) were painted")
                continue
            }
            for (was, ruby) in zip(selected, held) {
                let moved = max(
                    abs(ruby.kanjiRect.minX - was.kanjiRect.minX),
                    abs(ruby.kanjiRect.minY - was.kanjiRect.minY)
                )
                XCTAssertLessThanOrEqual(
                    moved,
                    2,
                    "\(label): \(when) the selected kanji moved from \(was.kanjiRect) to \(ruby.kanjiRect)"
                )
                XCTAssertTrue(
                    now.tileRects.contains { $0.insetBy(dx: -0.5, dy: -0.5).contains(ruby.kanjiRect.center) },
                    "\(label): \(when) the selected kanji at \(ruby.kanjiRect) lies outside the tiles \(now.tileRects)"
                )
            }
        }
    }

    /// A tap on the ruby's first kanji highlights its sentence.
    private func checkQuickTap(
        on target: RubyRegionGeometry.Target,
        geometry: XCUIElement,
        name: String
    ) {
        let label = "quick \(name)"
        let card = app.textViews
            .matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果"))
            .firstMatch
        for attempt in 1 ... 2 {
            coordinate(target.firstRect.center).tap()
            if card.waitForExistence(timeout: 8) { break }
            print("RUBY-REGION \(label): no card after tap \(attempt)")
        }
        XCTAssertTrue(card.exists, "\(label): a tap on the ruby at \(target.firstRect) must translate its sentence")
        guard let painted = settled(geometry, timeout: 8, where: {
            $0.kind == "quick" && !$0.tiles.isEmpty
        }) else {
            capture("ios-ruby-\(label.replacingOccurrences(of: " ", with: "-"))", around: [])
            XCTFail("\(label): the tapped sentence was never painted: \(RubyRegionGeometry.summary(of: geometry.value))")
            return
        }
        capture("ios-ruby-quick-\(name)", around: painted.regionRects)
        report(painted, label)
        assertOneRegion(painted, label)

        // The card and its highlight go before the long press.
        let close = app.buttons["关闭翻译"]
        if close.waitForExistence(timeout: 5) {
            close.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        }
        XCTAssertNotNil(
            settled(geometry, timeout: 8, where: { $0.kind == "none" }),
            "\(label): 关闭翻译 must clear the sentence's highlight"
        )
        Thread.sleep(forTimeInterval: 0.8)
    }

    /// A long press anywhere on the ruby's first kanji selects a word that
    /// holds that kanji, its furigana inside one region.
    ///
    /// WebKit takes the word that ends at the caret it finds under the finger
    /// when that caret sits on a word boundary, so a press on the first half
    /// of a word's first character used to select the word before it (on
    /// 11-23 the centre of the vertical kanji selected the character above
    /// it). The page's long-press word guard now selects the word under the
    /// finger. Every press is judged: a quarter of the way along the line
    /// (the case that used to fail), the centre, and three quarters, each in
    /// a case of its own (the test cases above say why). Were a case to press
    /// more than once, the card is closed between presses, so each press
    /// makes a selection of its own.
    private func checkLongPress(geometry: XCUIElement, name: String, presses: [(place: String, fraction: CGFloat)]) {
        let label = "native \(name)"
        guard let page = settled(geometry, timeout: 8, where: { $0.target != nil }),
              let target = page.target
        else {
            XCTFail("\(label): the ruby to press was lost: \(RubyRegionGeometry.summary(of: geometry.value))")
            return
        }
        let kanji = target.firstRect
        for (index, press) in presses.enumerated() {
            let point = page.vertical
                ? CGPoint(x: kanji.midX, y: kanji.minY + kanji.height * press.fraction)
                : CGPoint(x: kanji.minX + kanji.width * press.fraction, y: kanji.midY)
            let pressLabel = "\(label) \(press.place)"
            let last = index == presses.count - 1
            let shot = "ios-ruby-native-\(name)-\(press.place)"
            guard let painted = longPress(at: point, geometry: geometry, label: pressLabel) else {
                capture(shot, around: [])
                XCTFail("\(pressLabel): a long press at \(point) on the kanji at \(kanji) painted no selection")
                closeCard(geometry: geometry, label: pressLabel)
                continue
            }
            let holdsKanji = painted.tileRects.contains {
                $0.insetBy(dx: -0.5, dy: -0.5).contains(kanji.center)
            }
            print("RUBY-REGION \(pressLabel) at \(point): tiles hold the pressed kanji=\(holdsKanji)")
            XCTAssertTrue(
                holdsKanji,
                "\(pressLabel): a long press at \(point) must select the kanji at \(kanji), "
                    + "the tiles are \(painted.tileRects)"
            )
            let highlight = app.otherElements["epub-base-selection-highlight"]
            let highlighted = highlight.exists ? (highlight.value as? String ?? "") : ""
            capture(shot, around: painted.regionRects + [kanji])
            report(painted, pressLabel, highlighted: highlighted)
            assertOneRegion(painted, pressLabel)
            checkPageHeldStill(geometry: geometry, painted: painted, label: pressLabel, shot: shot)
            if !last { closeCard(geometry: geometry, label: pressLabel) }
        }
    }

    /// One long press, and the selection it paints once that holds still.
    private func longPress(
        at point: CGPoint,
        geometry: XCUIElement,
        label: String
    ) -> RubyRegionGeometry? {
        for attempt in 1 ... 2 {
            let before = geometry.value as? String
            coordinate(point).press(forDuration: 0.85)
            _ = waitUntil(timeout: 3) { (geometry.value as? String) != before }
            if let painted = settled(geometry, timeout: 8, where: {
                $0.kind == "native" && !$0.tiles.isEmpty
            }) {
                return painted
            }
            print("RUBY-REGION \(label): nothing painted after press \(attempt): \(RubyRegionGeometry.summary(of: geometry.value))")
        }
        return nil
    }

    /// 关闭翻译 ends the selection with the card, so the next press starts
    /// from nothing selected.
    private func closeCard(geometry: XCUIElement, label: String) {
        let close = app.buttons["关闭翻译"]
        if close.waitForExistence(timeout: 5) {
            close.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        } else {
            XCTFail("\(label): the long press opened no card to close")
        }
        XCTAssertNotNil(
            settled(geometry, timeout: 8, where: { $0.kind == "none" }),
            "\(label): 关闭翻译 must clear the selection: \(RubyRegionGeometry.summary(of: geometry.value))"
        )
        Thread.sleep(forTimeInterval: 0.8)
    }

    /// Every reading of a selected kanji lies in the tile that holds that
    /// kanji, and each selected line is one tile: kanji, readings and the
    /// kana between them painted once, under one outline.
    private func assertOneRegion(_ geometry: RubyRegionGeometry, _ label: String) {
        let tiles = geometry.tileRects
        XCTAssertFalse(tiles.isEmpty, "\(label): nothing was painted")
        let checked = geometry.checkedRubies
        XCTAssertFalse(checked.isEmpty, "\(label): the selection holds no kanji with a reading: \(geometry.summary)")
        // The frames name each ruby: the messages leave the book's words out.
        for ruby in checked {
            let reading = ruby.readingRect
            let kanji = ruby.kanjiRect
            XCTAssertTrue(
                reading.width > 0.5 && reading.height > 0.5,
                "\(label): the reading of the kanji at \(kanji) was not laid out: \(reading)"
            )
            guard let holder = tiles.first(where: { $0.insetBy(dx: -0.5, dy: -0.5).contains(reading.center) })
            else {
                XCTFail("\(label): the reading \(reading) of the kanji at \(kanji) lies outside every tile \(tiles)")
                continue
            }
            XCTAssertTrue(
                holder.insetBy(dx: -0.5, dy: -0.5).contains(kanji.center),
                "\(label): the reading \(reading) and its kanji \(kanji) are in different tiles \(tiles)"
            )
        }
        if geometry.lines > 0 {
            XCTAssertEqual(
                tiles.count,
                geometry.lines,
                "\(label): \(geometry.lines) selected line(s) painted as \(tiles.count) tiles \(tiles)"
            )
        }
        for (index, tile) in tiles.enumerated() {
            for other in tiles[(index + 1)...] where sharesLine(tile, other, vertical: geometry.vertical) {
                XCTFail("\(label): two tiles on one line, \(tile) and \(other)")
            }
        }
    }

    /// Two tiles are on one line when they share at least 55% of the shorter
    /// cross extent, the rule the tiles themselves are grouped by.
    private func sharesLine(_ first: CGRect, _ second: CGRect, vertical: Bool) -> Bool {
        let firstSpan = vertical ? (first.minX, first.maxX) : (first.minY, first.maxY)
        let secondSpan = vertical ? (second.minX, second.maxX) : (second.minY, second.maxY)
        let overlap = min(firstSpan.1, secondSpan.1) - max(firstSpan.0, secondSpan.0)
        let shorter = min(firstSpan.1 - firstSpan.0, secondSpan.1 - secondSpan.0)
        return overlap > 0 && shorter > 0 && overlap / shorter >= 0.55
    }

    /// What was painted, as counts and frames: the real book is the
    /// user's own copy, so neither the log nor the result bundle quotes it.
    private func report(_ geometry: RubyRegionGeometry, _ label: String, highlighted: String? = nil) {
        print(
            "RUBY-REGION \(label): \(geometry.summary)"
                + (highlighted.map { " highlighted=\($0.count) characters" } ?? "")
        )
        let attachment = XCTAttachment(string: geometry.details)
        attachment.name = "ios-ruby-\(label.replacingOccurrences(of: " ", with: "-"))-geometry"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// The whole screen, then a crop around `rects` (window points).
    private func capture(_ name: String, around rects: [CGRect]) {
        let screenshot = app.screenshot()
        let whole = XCTAttachment(screenshot: screenshot)
        whole.name = name
        whole.lifetime = .keepAlways
        add(whole)
        let window = app.windows.firstMatch.frame
        guard let first = rects.first,
              let image = screenshot.image.cgImage,
              window.width > 0
        else { return }
        let scale = CGFloat(image.width) / window.width
        let union = rects.dropFirst().reduce(first) { $0.union($1) }
        let area = union.insetBy(dx: -56, dy: -56)
            .intersection(CGRect(origin: .zero, size: window.size))
        guard !area.isNull, !area.isEmpty,
              let cropped = image.cropping(to: CGRect(
                  x: area.minX * scale,
                  y: area.minY * scale,
                  width: area.width * scale,
                  height: area.height * scale
              ).integral)
        else { return }
        let crop = XCTAttachment(image: UIImage(cgImage: cropped, scale: scale, orientation: .up))
        crop.name = name + "-crop"
        crop.lifetime = .keepAlways
        add(crop)
    }

    private func coordinate(_ point: CGPoint) -> XCUICoordinate {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0))
            .withOffset(CGVector(dx: point.x, dy: point.y))
    }

    private func waitUntil(timeout: TimeInterval, _ condition: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.3)
        }
        return condition()
    }

    /// The geometry once two reads in a row agree and `condition` holds.
    private func settled(
        _ element: XCUIElement,
        timeout: TimeInterval,
        where condition: (RubyRegionGeometry) -> Bool
    ) -> RubyRegionGeometry? {
        let deadline = Date().addingTimeInterval(timeout)
        var previous: String?
        var samples = 0
        while samples < 2 || Date() < deadline {
            let raw = element.value as? String
            samples += 1
            if let raw, raw == previous,
               let geometry = RubyRegionGeometry.decode(raw),
               condition(geometry) {
                return geometry
            }
            previous = raw
            Thread.sleep(forTimeInterval: 0.3)
        }
        return nil
    }
}

/// What `ruby-region-geometry` reports, in window points.
private struct RubyRegionGeometry: Decodable {
    struct Ruby: Decodable {
        let base: String
        let reading: String
        let kanji: [CGFloat]
        let readingFrame: [CGFloat]
        let selected: String

        var kanjiRect: CGRect { RubyRegionGeometry.rect(kanji) }
        var readingRect: CGRect { RubyRegionGeometry.rect(readingFrame) }
    }

    struct Target: Decodable {
        let base: String
        let first: [CGFloat]
        let frame: [CGFloat]

        var firstRect: CGRect { RubyRegionGeometry.rect(first) }
    }

    /// A ruby of two or more kanji on the page: its base's frame and each
    /// kanji's.
    struct TwoKanji: Decodable {
        let frame: [CGFloat]
        let glyphs: [[CGFloat]]

        var frameRect: CGRect { RubyRegionGeometry.rect(frame) }
        var glyphRects: [CGRect] { glyphs.map(RubyRegionGeometry.rect) }
    }

    enum CodingKeys: String, CodingKey {
        case kind, text, vertical, lines, tiles, rubies, target, twoKanji, scroll, webFrame, page, offsets
        case layers, webViews, rings, lineEndSentences, lineEndCounts
    }

    let kind: String
    let text: String
    let vertical: Bool
    let lines: Int
    let tiles: [[CGFloat]]
    let rubies: [Ruby]
    let target: Target?
    let twoKanji: TwoKanji?
    /// Where the page sat, numbers only: the scroll view's offset x and y,
    /// content width and height, height and top and bottom insets; the web
    /// view's frame; the page's scroll x and y, viewport width and height,
    /// visual viewport's offset and page top, scroll and client heights, the
    /// body's top, the root's scroll top, and the body's scroll top and left,
    /// scroll and client heights; and the vertical offsets the reader had to
    /// correct.
    let scroll: [CGFloat]?
    let webFrame: [CGFloat]?
    let page: [CGFloat]?
    let offsets: [[CGFloat]]?
    /// How WebKit put the page on screen (class names and numbers, one view
    /// or layer a line) and every web view Readium holds; see
    /// `rubyRegionUITestLayers(of:)` in the reader.
    let layers: [String]?
    let webViews: [[CGFloat]]?
    /// How many outlines the tapped sentence was painted as (quick taps).
    let rings: Int?
    /// The first character of sentences that begin in the last few characters
    /// of a line, with a reading among them, and go on in the next line.
    let lineEndSentences: [[CGFloat]]?
    let lineEndCounts: [Int]?
    var raw = ""

    /// `layers` and `webViews` for the log, one a line.
    var layerReport: String {
        (["webViews=\(webViews ?? [])"] + (layers ?? [])).joined(separator: "\n")
    }

    var tileRects: [CGRect] { tiles.map(Self.rect) }

    /// The kanji the selection holds whole; without a range to read, the
    /// ones the tiles cover.
    var checkedRubies: [Ruby] {
        if lines >= 0 {
            return rubies.filter { $0.selected == "whole" }
        }
        return rubies.filter { ruby in
            tileRects.contains { $0.insetBy(dx: -0.5, dy: -0.5).contains(ruby.kanjiRect.center) }
        }
    }

    /// What a crop around the selection has to show.
    var regionRects: [CGRect] {
        tileRects + checkedRubies.flatMap { [$0.kanjiRect, $0.readingRect] }
    }

    /// The geometry without the book's words, for logs and messages:
    /// kind, layout, counts and frames.
    var summary: String {
        let whole = rubies.filter { $0.selected == "whole" }.count
        let pressed = target.map { String(describing: $0.firstRect) } ?? "none"
        let counts = "lines=\(lines) text=\(text.count) characters rubies=\(rubies.count) whole=\(whole)"
        return "kind=\(kind) vertical=\(vertical) \(counts) checked=\(checkedRubies.count) "
            + "tiles=\(tileRects) target=\(pressed)"
            + " scroll=\(scroll ?? []) web=\(webFrame ?? []) page=\(page ?? []) offsets=\(offsets ?? [])"
    }

    /// `summary`, then each ruby's selection state and frames, one a line.
    var details: String {
        var rows = [summary]
        for (index, ruby) in rubies.enumerated() {
            let kanji = "kanji (\(ruby.base.count)) at \(ruby.kanjiRect)"
            let reading = "reading (\(ruby.reading.count)) at \(ruby.readingRect)"
            rows.append("ruby \(index) \(ruby.selected): \(kanji), \(reading)")
        }
        return rows.joined(separator: "\n")
    }

    /// `summary` of what the marker holds now: its status word until a page
    /// is measured.
    static func summary(of value: Any?) -> String {
        guard let raw = value as? String else { return "no value" }
        if raw == "pending" || raw == "unavailable" { return raw }
        return decode(raw)?.summary ?? "undecodable (\(raw.count) characters)"
    }

    static func decode(_ raw: String) -> RubyRegionGeometry? {
        guard let data = raw.data(using: .utf8),
              var geometry = try? JSONDecoder().decode(RubyRegionGeometry.self, from: data)
        else { return nil }
        geometry.raw = raw
        return geometry
    }

    static func rect(_ numbers: [CGFloat]) -> CGRect {
        guard numbers.count == 4 else { return .null }
        return CGRect(x: numbers[0], y: numbers[1], width: numbers[2], height: numbers[3])
    }
}

private extension CGRect {
    var center: CGPoint { CGPoint(x: midX, y: midY) }
}

/// 2.5.0 整页翻译 on a comic: a one-page comic the app draws for the test
/// (`--jerreader-comic-ui-test`), read by a scripted recognizer and
/// translated by the Mock, so the run needs neither Live Text nor a
/// network. 整页翻译 asks first in a sheet whose count of what is sent fills
/// in once the page has been read; 只翻这一页 lays the translations over the
/// page; 原图／译文 switches between them; and a tap on a translated balloon
/// opens the card with the page's translation, without a new request. While
/// 本次阅读一直开着, the button turns it off without asking; 停止 drops what
/// was still arriving; a page translated before is shown again without
/// being asked about. Each launch starts with nothing kept, unless told to
/// keep it (`--jerreader-comic-ui-test-keeps-translations`).
@MainActor
final class JerreaderComicPageTranslationUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = false
    }

    private func launch(_ extra: [String] = []) {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-comic-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-reader.layoutMode", "standard",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ] + extra
        app.launch()
    }

    func testPaperTurnCancelsThenAdvancesOnePageEachWay() {
        executionTimeAllowance = 240
        launch(["--jerreader-comic-turn-test", "-reader.turnEffect", "2"])
        _ = translateButton()
        func page(_ index: Int) -> XCUIElement {
            app.descendants(matching: .any).matching(NSPredicate(format: "identifier == %@ AND label == %@",
                "comic-page", "第 \(index) 页")).firstMatch
        }
        XCTAssertTrue(page(1).waitForExistence(timeout: 20))
        let first = page(1)
        let start = first.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.4))
        start.press(forDuration: 0.06, thenDragTo: start.withOffset(CGVector(dx: -26, dy: 1)),
                    withVelocity: .slow, thenHoldForDuration: 0.4)
        Thread.sleep(forTimeInterval: 0.8)
        XCTAssertTrue(first.isHittable)
        attach("comic-curl-cancel")
        for (target, label) in [(2, "下一页"), (3, "下一页"), (2, "上一页"), (1, "上一页")] {
            let button = app.buttons[label].firstMatch
            XCTAssertTrue(button.waitForExistence(timeout: 6))
            button.tap()
            XCTAssertTrue(page(target).waitForExistence(timeout: 10))
            Thread.sleep(forTimeInterval: 0.8)
            XCTAssertTrue(page(target).isHittable)
            attach("comic-curl-\(label)-\(target)")
        }
        app.terminate()
    }

    func testManualBoxFromComicControls() {
        launch()
        _ = translateButton()
        let select = app.buttons["comic-select-box"]
        XCTAssertTrue(select.waitForExistence(timeout: 10))
        select.tap()
        let page = app.descendants(matching: .any).matching(identifier: "comic-page").firstMatch
        let start = page.coordinate(withNormalizedOffset: CGVector(dx: 0.27, dy: 0.4))
        start.press(forDuration: 0.1, thenDragTo: page.coordinate(withNormalizedOffset: CGVector(dx: 0.73, dy: 0.6)))
        let card = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 30))
        XCTAssertFalse(app.staticTexts["拖出一个框，只框住要翻的字。"].exists)
        attach("comic-box-card")
        app.terminate()
    }

    /// 整页翻译, once the drawn comic is open.
    private func translateButton() -> XCUIElement {
        let translate = app.buttons["comic-page-translate"]
        XCTAssertTrue(translate.waitForExistence(timeout: 60), "the drawn comic must open")
        return translate
    }

    /// Taps 整页翻译 and waits for its sheet; returns 只翻这一页.
    private func askToTranslate(_ translate: XCUIElement) -> XCUIElement {
        translate.tap()
        let once = app.buttons["comic-page-translate-once"]
        XCTAssertTrue(once.waitForExistence(timeout: 5), "整页翻译 asks first")
        return once
    }

    func testPageTranslationAsksShowsTheTranslationAndAnswersTheCard() {
        executionTimeAllowance = 180
        launch(["--jerreader-count-translation-requests"])
        let once = askToTranslate(translateButton())
        let cost = app.staticTexts
            .matching(NSPredicate(format: "label CONTAINS %@", "会消耗 AI 的 token；只发文字，不发图片。"))
            .firstMatch
        XCTAssertTrue(cost.waitForExistence(timeout: 5), "the sheet says what is sent and what it costs")
        // What is sent is counted once the page has been read, in the sheet already open.
        let plan = app.staticTexts
            .matching(NSPredicate(format: "label CONTAINS %@", "次请求"))
            .firstMatch
        XCTAssertTrue(plan.waitForExistence(timeout: 30), "the sheet fills in the count once the page is read")
        XCTAssertTrue(app.buttons["comic-page-translate-session"].exists)
        XCTAssertTrue(app.buttons["comic-page-translate-cancel"].exists)
        attach("comic-page-translate-confirm")
        once.tap()
        waitUntilGone(once, timeout: 5, "the sheet closes")

        // The translations are laid over the page; 原图／译文 shows only now.
        let toggle = app.buttons["comic-page-translate-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 30), "the page shows its translation")
        let page = app.descendants(matching: .any).matching(identifier: "comic-page").firstMatch
        XCTAssertTrue(page.exists)
        waitForValue(toggle, "正在显示译文")
        waitForValue(page, "正在显示译文")
        waitUntilGone(
            app.descendants(matching: .any).matching(identifier: "comic-page-translate-progress").firstMatch,
            timeout: 20, "the progress pill goes once the page is done"
        )
        let translatedHeight = toggle.frame.height
        let translatedCenter = toggle.frame.midX
        XCTAssertGreaterThanOrEqual(translatedHeight, 44)
        XCTAssertFalse(app.buttons["comic-select-box"].exists)
        attach("comic-page-translated")

        toggle.tap()
        waitForValue(toggle, "正在显示原图")
        waitForValue(page, "正在显示原图")
        let selectBox = app.buttons["comic-select-box"]
        XCTAssertTrue(selectBox.waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.frame.height, translatedHeight, accuracy: 1, "原图／译文 should stay on one line")
        XCTAssertLessThanOrEqual(toggle.frame.maxX, selectBox.frame.minX + 1)
        XCTAssertEqual(toggle.frame.midX, translatedCenter, accuracy: 1, "原译切换不应移动点击位置")
        attach("comic-page-original")
        toggle.tap()
        waitForValue(toggle, "正在显示译文")

        // The big balloon is in the middle of the page: its card shows what
        // the page was translated into (the Mock's page answer), not a new
        // translation of the block (which would read Mock 翻译结果).
        let counter = app.descendants(matching: .any)["reader-card-service-attempts"]
        XCTAssertTrue(counter.waitForExistence(timeout: 5))
        let before = counter.value as? String
        XCTAssertEqual(before, "0")
        page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let card = app.textViews
            .matching(NSPredicate(format: "label CONTAINS %@", "Mock 译文 2"))
            .firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 20), "the card shows the page's translation")
        attach("comic-page-translate-card")
        XCTAssertFalse(card.label.contains("Mock 翻译结果"))
        XCTAssertEqual(counter.value as? String, before, "the block reuses its page answer")
        app.terminate()
    }

    /// 2.9.0 已是中文: every balloon reads as simplified Chinese
    /// (`--jerreader-comic-ui-test-chinese`) and the target is 简体中文. A tap
    /// opens a card with the reading under 已是中文, and nothing is
    /// translated; 整页翻译 has nothing to send and says so.
    func testABalloonReadAsChineseIsAlreadyChinese() {
        executionTimeAllowance = 180
        launch(["--jerreader-comic-ui-test-chinese"])
        let translate = translateButton()
        let page = app.descendants(matching: .any).matching(identifier: "comic-page").firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 10))
        page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let reading = app.textViews
            .matching(NSPredicate(format: "label CONTAINS %@", "已是中文，原文：说什么呢"))
            .firstMatch
        XCTAssertTrue(reading.waitForExistence(timeout: 20), "the card shows the reading as already Chinese")
        XCTAssertFalse(
            app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch.exists,
            "nothing is translated"
        )
        XCTAssertFalse(
            app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "原文与目标语言相同")).firstMatch.exists,
            "not the old failure"
        )
        attach("comic-already-chinese-card")
        let close = app.buttons["关闭翻译"]
        if close.exists { close.tap() }

        translate.tap()
        let notice = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", "原文已经是目标语言"))
            .firstMatch
        XCTAssertTrue(notice.waitForExistence(timeout: 30), "整页翻译 has nothing to send")
        XCTAssertFalse(app.buttons["comic-page-translate-toggle"].exists, "nothing is laid over the page")
        attach("comic-already-chinese-page")
        app.terminate()
    }

    /// 本次阅读一直开着 lights the button; tapping it again turns that off at
    /// once, with no question, and says so.
    func testTheButtonTurnsContinuousTranslationOffWithoutAsking() {
        executionTimeAllowance = 180
        launch()
        let translate = translateButton()
        _ = askToTranslate(translate)
        app.buttons["comic-page-translate-session"].tap()
        let toggle = app.buttons["comic-page-translate-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 30), "the page shows its translation")
        waitForValue(translate, "本次阅读一直开着")
        attach("comic-page-translate-continuous")

        translate.tap()
        // The notice is one accessibility element with the message as its label.
        let notice = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", "已关闭整页翻译"))
            .firstMatch
        XCTAssertTrue(notice.waitForExistence(timeout: 5), "it says 一直开着 is off")
        XCTAssertFalse(app.buttons["comic-page-translate-once"].exists, "nothing is asked")
        let off = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "NOT (value == %@)", "本次阅读一直开着"), object: translate
        )
        XCTAssertEqual(XCTWaiter.wait(for: [off], timeout: 5), .completed, "the button is no longer lit")
        // The page keeps what it was translated into.
        XCTAssertTrue(toggle.exists)
        attach("comic-page-translate-continuous-off")
        app.terminate()
    }

    /// 停止 on the progress pill: the page stops; what was still arriving
    /// goes, and no failure is shown.
    func testStopDropsWhatWasStillArriving() {
        executionTimeAllowance = 180
        launch(["--jerreader-comic-ui-test-slow"])
        let once = askToTranslate(translateButton())
        let plan = app.staticTexts
            .matching(NSPredicate(format: "label CONTAINS %@", "次请求"))
            .firstMatch
        XCTAssertTrue(plan.waitForExistence(timeout: 30), "the page is read first")
        once.tap()
        let stop = app.buttons["comic-page-translate-stop"]
        XCTAssertTrue(stop.waitForExistence(timeout: 20), "the progress pill offers 停止")
        attach("comic-page-translate-stop")
        stop.tap()
        waitUntilGone(
            app.descendants(matching: .any).matching(identifier: "comic-page-translate-progress").firstMatch,
            timeout: 5, "the progress pill goes"
        )
        waitUntilGone(app.buttons["comic-page-translate-toggle"], timeout: 5, "nothing unfinished stays on the page")
        XCTAssertFalse(
            app.descendants(matching: .any).matching(identifier: "comic-page-translate-failure").firstMatch.exists,
            "a stop is not a failure"
        )
        attach("comic-page-translate-stopped")
        app.terminate()
    }

    /// A page translated in an earlier launch is shown again from the
    /// device: the sheet, if it opened while the page was being read, goes
    /// by itself, and nothing has to be confirmed.
    func testAPageTranslatedBeforeIsShownWithoutConfirming() {
        executionTimeAllowance = 240
        launch()
        let once = askToTranslate(translateButton())
        once.tap()
        let toggle = app.buttons["comic-page-translate-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 30), "the page shows its translation")
        waitUntilGone(
            app.descendants(matching: .any).matching(identifier: "comic-page-translate-progress").firstMatch,
            timeout: 20, "the page is done"
        )
        app.terminate()

        launch(["--jerreader-comic-ui-test-keeps-translations"])
        translateButton().tap()
        let keptToggle = app.buttons["comic-page-translate-toggle"]
        XCTAssertTrue(keptToggle.waitForExistence(timeout: 30), "the kept translation is shown")
        waitForValue(keptToggle, "正在显示译文")
        waitUntilGone(app.buttons["comic-page-translate-once"], timeout: 30, "nothing is left to confirm")
        attach("comic-page-translate-kept")
        app.terminate()
    }

    private func waitForValue(_ element: XCUIElement, _ value: String, timeout: TimeInterval = 5) {
        let shown = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", value), object: element)
        XCTAssertEqual(XCTWaiter.wait(for: [shown], timeout: timeout), .completed, "\(element) should read \(value)")
    }

    private func waitUntilGone(_ element: XCUIElement, timeout: TimeInterval, _ message: String) {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        XCTAssertEqual(XCTWaiter.wait(for: [gone], timeout: timeout), .completed, message)
    }

    private func attach(_ name: String) {
        Thread.sleep(forTimeInterval: 0.6)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}


@MainActor
extension XCUIApplication {
    /// A growing field can expose either kind of editor. Match its value
    /// so the single-line author cannot stand in for the title.
    func bookTitleEditor(displaying title: String) -> XCUIElement {
        let matches = NSPredicate(format: "value == %@", title)
        let multiline = textViews.matching(matches).firstMatch
        return multiline.exists ? multiline : textFields.matching(matches).firstMatch
    }

    /// The brightness (0…1) of the canvas a few points in from the left edge,
    /// where every page of the app shows only its background.
    func readerCanvasBrightness() -> CGFloat {
        Thread.sleep(forTimeInterval: 1.2)
        let shot = screenshot().image
        guard let image = shot.cgImage, shot.size.width > 0 else { return -1 }
        let scale = CGFloat(image.width) / shot.size.width
        var total: CGFloat = 0
        let rows: [CGFloat] = [0.40, 0.55, 0.70]
        for row in rows {
            guard let sample = image.cropping(to: CGRect(
                x: (5 * scale).rounded(.down),
                y: (CGFloat(image.height) * row).rounded(.down),
                width: 1,
                height: 1
            )) else { return -1 }
            var pixel = [UInt8](repeating: 0, count: 4)
            let drawn = pixel.withUnsafeMutableBytes { bytes -> Bool in
                guard let context = CGContext(
                    data: bytes.baseAddress, width: 1, height: 1,
                    bitsPerComponent: 8, bytesPerRow: 4,
                    space: CGColorSpaceCreateDeviceRGB(),
                    bitmapInfo: CGBitmapInfo.byteOrder32Big.rawValue
                        | CGImageAlphaInfo.premultipliedLast.rawValue
                ) else { return false }
                context.draw(sample, in: CGRect(x: 0, y: 0, width: 1, height: 1))
                return true
            }
            guard drawn else { return -1 }
            total += CGFloat(Int(pixel[0]) + Int(pixel[1]) + Int(pixel[2])) / (3 * 255)
        }
        return total / CGFloat(rows.count)
    }
}
