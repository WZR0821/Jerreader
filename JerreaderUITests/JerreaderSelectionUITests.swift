import UIKit
import XCTest

/// Uses an in-memory SwiftData store. No book or learning data is overwritten.
@MainActor
final class JerreaderLearningUITests: XCTestCase {
    private let tools = ["生词复习", "原句练习卡", "语法知识库", "阅读成长报告"]

    private func launch(empty: Bool = false, large: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--jerreader-learning-ui-fixture", "--jerreader-standalone-translator-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES"]
        if empty { app.launchArguments += ["--jerreader-learning-ui-empty"] }
        if large { app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM", "--jerreader-learning-ui-dark"] }
        app.launch()
        XCTAssertTrue(app.navigationBars["学习"].waitForExistence(timeout: 20))
        if large { assertDarkAppearance(app) }
        return app
    }

    private func assertDarkAppearance(_ app: XCUIApplication) {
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

    private func open(_ title: String, app: XCUIApplication) {
        app.buttons["练习与工具"].tap()
        let action = title == "生词复习" ? "开始复习" : title
        let item = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", action)).firstMatch
        for _ in 0..<6 {
            if item.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(item.waitForExistence(timeout: 5)); item.tap()
        XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5))
    }

    private func capture(_ name: String, app: XCUIApplication) {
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

    private func showPractice(_ app: XCUIApplication) {
        let practice = app.buttons["练习与工具"]
        practice.tap()
        XCTAssertTrue(app.staticTexts["今日练习"].waitForExistence(timeout: 5))
        expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: practice)
        waitForExpectations(timeout: 5)
    }

    func testJapaneseLearningWorkflow() {
        let app = launch()
        XCTAssertFalse(app.buttons["日语 → 中文"].exists)
        XCTAssertFalse(app.buttons["中文 → 日语"].exists)
        XCTAssertFalse(app.navigationBars["学习"].buttons["练习与工具"].exists)
        let vocabularyX = app.buttons["生词本"].frame.midX
        let practiceX = app.buttons["练习与工具"].frame.midX
        XCTAssertGreaterThan(practiceX, vocabularyX)
        XCTAssertLessThan(practiceX, app.buttons["历史"].frame.midX)
        capture("ios-learning-hub", app: app)
        app.buttons["生词本"].tap()
        XCTAssertTrue(app.staticTexts["食べる"].waitForExistence(timeout: 5))
        capture("ios-vocabulary", app: app)
        let savedWord = app.staticTexts["食べる"].firstMatch
        XCTAssertTrue(savedWord.waitForExistence(timeout: 5)); savedWord.tap()
        XCTAssertTrue(app.navigationBars["词条详情"].waitForExistence(timeout: 5))
        capture("ios-word-detail", app: app)
        app.buttons["复制"].tap()
        XCTAssertTrue(app.alerts["已复制"].waitForExistence(timeout: 5)); app.alerts.buttons["好"].tap()
        app.buttons["已收藏"].tap()
        XCTAssertTrue(app.buttons["收藏"].waitForExistence(timeout: 5)); app.buttons["收藏"].tap()
        XCTAssertTrue(app.buttons["已收藏"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        app.buttons["历史"].tap()
        XCTAssertTrue(app.staticTexts["食べる"].waitForExistence(timeout: 5))
        capture("ios-history", app: app)
        app.buttons["翻译"].tap()
        app.tabBars.buttons["书架"].tap()
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", "所有书籍")).firstMatch.waitForExistence(timeout: 5))
        capture("ios-library-populated", app: app)
        let bookMenu = app.buttons["中日阅读练习的更多操作"].firstMatch
        XCTAssertTrue(bookMenu.waitForExistence(timeout: 5))
        bookMenu.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        XCTAssertTrue(app.buttons["编辑书籍信息"].waitForExistence(timeout: 5))
        app.buttons["编辑书籍信息"].tap()
        XCTAssertTrue(app.navigationBars["管理书籍"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["更换封面"].exists)
        capture("ios-book-editor", app: app)
        app.buttons["取消"].tap(); app.tabBars.buttons["学习"].tap()
        app.buttons["练习与工具"].tap()
        XCTAssertTrue(app.staticTexts["今日练习"].waitForExistence(timeout: 5))
        capture("ios-practice", app: app)
        app.buttons["开始复习"].tap()
        XCTAssertTrue(app.navigationBars[tools[0]].waitForExistence(timeout: 5))
        app.buttons["开始复习"].tap()
        app.buttons["显示释义"].tap()
        XCTAssertTrue(app.staticTexts["たべる"].exists)
        capture("ios-review-answer", app: app)
        app.buttons["认识"].tap()
        XCTAssertTrue(app.staticTexts["本组复习完成"].exists)
        app.navigationBars.buttons.firstMatch.tap()
        open(tools[1], app: app)
        capture("ios-sentences", app: app)
        app.buttons.containing(.staticText, identifier: "毎日、日本語の本を読む。").firstMatch.tap()
        app.buttons["显示答案与译文"].tap()
        XCTAssertTrue(app.staticTexts["每天读日语书。"].exists)
        capture("ios-sentence-answer", app: app)
        app.navigationBars.buttons.firstMatch.tap()
        app.navigationBars.buttons.firstMatch.tap()
        open(tools[2], app: app)
        capture("ios-grammar", app: app)
        app.buttons["编辑"].tap()
        XCTAssertTrue(app.navigationBars["保存语法"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["音楽を聞きながら、本を読む。"].exists)
        capture("ios-grammar-editor", app: app)
        app.buttons["取消"].tap()
        app.buttons["删除"].tap()
        XCTAssertTrue(app.alerts["删除这条语法收藏？"].waitForExistence(timeout: 5))
        app.alerts.buttons["取消"].tap()
        XCTAssertTrue(app.staticTexts["〜ながら：同时进行的动作"].exists)
        app.navigationBars.buttons.firstMatch.tap()
        open(tools[3], app: app)
        capture("ios-growth", app: app)
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertFalse(app.buttons["离线学习包"].exists)
        app.terminate()
    }

    func testEmptyLearningPages() {
        let app = launch(empty: true)
        showPractice(app)
        capture("ios-empty-practice", app: app)
        app.buttons["生词本"].tap(); capture("ios-empty-vocabulary", app: app)
        app.buttons["历史"].tap(); capture("ios-empty-history", app: app)
        for (index, title) in tools.enumerated() {
            open(title, app: app)
            capture("ios-empty-\(index)", app: app)
            app.navigationBars.buttons.firstMatch.tap()
        }
        app.terminate()
    }

    func testSettingsSecondaryPages() {
        let app = launch(empty: true)
        let draftInput = app.descendants(matching: .any).matching(identifier: "standalone-translation-input").firstMatch
        XCTAssertTrue(draftInput.waitForExistence(timeout: 5))
        draftInput.tap(); draftInput.typeText("practice draft")
        app.buttons["生词本"].tap(); app.buttons["翻译"].tap()
        XCTAssertEqual(draftInput.value as? String, "practice draft")
        expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: app.keyboards.firstMatch)
        waitForExpectations(timeout: 5)
        app.tabBars.buttons["设置"].tap()
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
        capture("ios-settings-root", app: app)
        let routes = [("界面主题", "界面主题", "theme"), ("默认阅读排版", "默认阅读排版", "reader"),
                      ("翻译与 AI", "翻译与 AI", "translation"), ("操作指南", "操作指南", "guide"),
                      ("备份与恢复", "备份中心", "backup"), ("数据与隐私", "数据与隐私", "privacy")]
        for (label, title, name) in routes {
            let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 5)); row.tap()
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5))
            XCTAssertTrue(app.tabBars.buttons["学习"].exists)
            capture("ios-settings-" + name, app: app)
            if name == "theme" { assertThemePage(app) }
            if name == "reader" {
                for _ in 0..<5 {
                    if app.staticTexts["日文原版排版"].isHittable { break }
                    app.swipeUp()
                }
                capture("ios-settings-reader-lower", app: app)
            }
            app.navigationBars.buttons.firstMatch.tap()
            XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
        }
        // 2.0.1: 设置 opens on its home page again after the reader has been
        // somewhere else. It used to keep whichever sub-page was open last.
        let privacy = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "数据与隐私")).firstMatch
        XCTAssertTrue(privacy.waitForExistence(timeout: 5)); privacy.tap()
        XCTAssertTrue(app.navigationBars["数据与隐私"].waitForExistence(timeout: 5))
        app.tabBars.buttons["学习"].tap()
        XCTAssertTrue(draftInput.waitForExistence(timeout: 5))
        XCTAssertEqual(draftInput.value as? String, "practice draft")
        capture("ios-draft-restored", app: app)
        app.tabBars.buttons["设置"].tap()
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.navigationBars["数据与隐私"].exists)
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "界面主题")).firstMatch.exists)
        capture("ios-settings-reopened", app: app)
        app.terminate()
    }

    /// 界面主题 (2.0.1): the preview, 外观模式, eight colours, 背景光晕 and the
    /// way to the reader's paper. Choosing a colour moves the selection and
    /// the summary under the swatches.
    private func assertThemePage(_ app: XCUIApplication) {
        let anything = app.descendants(matching: .any)
        XCTAssertTrue(anything.matching(identifier: "themePreview").firstMatch.waitForExistence(timeout: 5))
        for mode in ["system", "light", "dark"] {
            XCTAssertTrue(app.buttons["appearanceMode-" + mode].exists, "Missing 外观模式 option \(mode)")
        }
        XCTAssertTrue(app.buttons["appearanceMode-system"].isSelected)
        let colours = ["ocean", "forest", "wisteria", "amber", "berry", "teal", "terracotta", "graphite"]
        for colour in colours {
            XCTAssertTrue(app.buttons["themeSwatch-" + colour].exists, "Missing theme colour \(colour)")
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
        XCTAssertTrue(summary.label.contains("石墨"), "The summary still reads: \(summary.label)")
        capture("ios-settings-theme-graphite", app: app)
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
        capture("ios-settings-theme-lower", app: app)
        // 阅读纸张 opens 默认阅读排版 and comes back here, not to the home page.
        paper.tap()
        XCTAssertTrue(app.navigationBars["默认阅读排版"].waitForExistence(timeout: 5))
        let margins = app.sliders["readerDefaultsVerticalMargins"]
        for _ in 0..<6 {
            if margins.exists && margins.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(margins.exists, "默认阅读排版 must offer 上下边距")
        capture("ios-settings-reader-margins", app: app)
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars["界面主题"].waitForExistence(timeout: 5))
    }

    func testOfflineResourcesHaveOneSettingsEntry() {
        let app = launch(empty: true)
        app.tabBars.buttons["设置"].tap()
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
        capture("ios-offline-resources", app: app)
        app.terminate()
    }

    func testLargeTextDarkLearningPages() {
        let app = launch(large: true)
        showPractice(app)
        capture("ios-large-dark-practice", app: app)
        app.buttons["生词本"].tap(); capture("ios-large-dark-vocabulary", app: app)
        app.buttons["历史"].tap(); capture("ios-large-dark-history", app: app)
        for (index, title) in tools.enumerated() {
            open(title, app: app)
            capture("ios-large-dark-\(index)", app: app)
            app.navigationBars.buttons.firstMatch.tap()
        }
        app.terminate()
    }
}

@MainActor
final class JerreaderSelectionUITests: XCTestCase {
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

        let learningTab = app.tabBars.buttons["学习"]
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
            "-translation.sourceLanguageChoice", "japanese",
            "-translation.targetLanguage", "zh-Hans",
            "-translation.provider", "apple",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        let learningTab = app.tabBars.buttons["学习"]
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
            app.navigationBars["书架"].waitForExistence(timeout: 15),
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
        XCTAssertTrue(app.navigationBars["书架"].exists)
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

    func testPrimaryTabsKeepAConsistentFullScreenShell() throws {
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
            app.navigationBars["书架"].waitForExistence(timeout: 15)
        )

        let window = app.windows.firstMatch
        XCTAssertTrue(window.exists)
        XCTAssertEqual(window.frame.minX, 0, accuracy: 1)
        XCTAssertEqual(window.frame.minY, 0, accuracy: 1)

        let libraryAttachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        libraryAttachment.name = "iphone-library-refined-ui"
        libraryAttachment.lifetime = .keepAlways
        add(libraryAttachment)

        // "+" first asks for a format. The sheet opens at full height, so the
        // button that opens the system picker shows without scrolling.
        app.buttons["导入电子书"].tap()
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
        app.buttons["只选 PDF 文件"].tap()
        XCTAssertTrue(
            app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "选择 PDF 文件"))
                .firstMatch.waitForExistence(timeout: 5)
        )
        Thread.sleep(forTimeInterval: 0.4)
        let pdfAttachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        pdfAttachment.name = "ios-import-options-pdf"
        pdfAttachment.lifetime = .keepAlways
        add(pdfAttachment)
        app.navigationBars["导入电子书"].buttons["取消"].tap()
        XCTAssertTrue(
            app.staticTexts["先选择文件格式"].waitForNonExistence(timeout: 5),
            "The import sheet did not close"
        )

        let learningTab = app.tabBars.buttons["学习"]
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

        let settingsTab = app.tabBars.buttons["设置"]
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

    func testBackupCenterExposesSchedulingScopeLimitsAndRestore() throws {
        let app = XCUIApplication()
        app.launchArguments = [
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        XCTAssertTrue(
            app.navigationBars["书架"].waitForExistence(timeout: 15)
        )
        let settingsTab = app.tabBars.buttons["设置"]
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
        app.tabBars.buttons["书架"].tap()

        XCTAssertTrue(
            app.navigationBars["书架"].waitForExistence(timeout: 15)
        )
        let restore = app.buttons["library-restore-backup"]
        XCTAssertTrue(restore.waitForExistence(timeout: 5))
        XCTAssertTrue(
            app.staticTexts["装过 Jerreader 的话，选择以前的备份文件夹即可恢复书架、进度和备份计划。"]
                .exists
        )

        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = "iphone-empty-library-restore-entry"
        attachment.lifetime = .keepAlways
        add(attachment)

        restore.tap()
        let cancel = app.buttons.matching(NSPredicate(format: "label IN %@", ["取消", "Cancel"])).firstMatch
        XCTAssertTrue(cancel.waitForExistence(timeout: 15), "The system folder picker must open")
        Thread.sleep(forTimeInterval: 0.5)
        let pickerAttachment = XCTAttachment(screenshot: app.screenshot())
        pickerAttachment.name = "ios-backup-folder-picker"
        pickerAttachment.lifetime = .keepAlways
        add(pickerAttachment)
        cancel.tap()
        XCTAssertTrue(
            app.navigationBars["备份中心"].waitForExistence(timeout: 8)
        )
        let reopen = app.buttons["从备份文件夹恢复"]
        scrollToElement(reopen, in: app)
        XCTAssertTrue(reopen.isHittable)
        reopen.tap()
        XCTAssertTrue(cancel.waitForExistence(timeout: 10), "Cancelling must not break the next picker session")
        cancel.tap()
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
            throw XCTSkip("Inject UITestRubyBook.epub and enable the real-ruby UI test")
        }

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=part0005",
            "--jerreader-selection-orientation=publication",
            "--jerreader-selection-controls-visible",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()
        XCTAssertTrue(
            app.otherElements["selection-ruby-target"].waitForExistence(
                timeout: 35
            )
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

    func testRealBookExposesReaderCustomizationAndBookManagementControls() throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1"
        else {
            throw XCTSkip("Inject UITestRubyBook.epub and enable the real-ruby UI test")
        }

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=part0005",
            "--jerreader-selection-orientation=horizontal",
            "--jerreader-selection-controls-visible",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        XCTAssertTrue(
            app.otherElements["selection-ruby-target"].waitForExistence(timeout: 35)
        )
        let readerSettings = app.buttons["阅读设置"]
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 5))
        tapVisibleControlByCoordinate(readerSettings, in: app)
        XCTAssertTrue(
            app.navigationBars["阅读与翻译"].waitForExistence(timeout: 5)
        )
        XCTAssertTrue(
            app.buttons["逐页"].exists || app.buttons["滚动"].exists
        )
        let topOpacity = app.sliders["顶部栏透明度"]
        revealReaderSetting(topOpacity, in: app)
        XCTAssertTrue(topOpacity.waitForExistence(timeout: 5))
        topOpacity.adjust(toNormalizedSliderPosition: 0.35)
        let bottomOpacity = app.sliders["底部栏透明度"]
        revealReaderSetting(bottomOpacity, in: app)
        XCTAssertTrue(bottomOpacity.waitForExistence(timeout: 5))
        bottomOpacity.adjust(toNormalizedSliderPosition: 0.75)
        let immersion = app.switches["隐藏状态栏"]
        revealReaderSetting(immersion, in: app)
        XCTAssertTrue(immersion.exists)
        let initialImmersionValue = try XCTUnwrap(immersion.value as? String)
        tapReaderSwitch(immersion, in: app)
        let immersionChanged = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value != %@", initialImmersionValue), object: immersion)
        XCTAssertEqual(XCTWaiter.wait(for: [immersionChanged], timeout: 5), .completed)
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
        let immersionRestored = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", initialImmersionValue), object: restoreImmersion)
        XCTAssertEqual(XCTWaiter.wait(for: [immersionRestored], timeout: 5), .completed)
        app.buttons["完成"].tap()
        let closeReader = app.buttons["关闭阅读器"]
        XCTAssertTrue(closeReader.waitForExistence(timeout: 5))
        tapVisibleControlByCoordinate(closeReader, in: app)
        XCTAssertTrue(app.navigationBars["书架"].waitForExistence(timeout: 8))
        let libraryMore = app.buttons["书架更多操作"]
        XCTAssertTrue(libraryMore.waitForExistence(timeout: 5))
        libraryMore.tap()
        XCTAssertTrue(app.buttons["批量整理书籍"].waitForExistence(timeout: 3))
        app.navigationBars["书架"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()

        let managementMenus = app.buttons.matching(
            NSPredicate(format: "label ENDSWITH '的更多操作'")
        )
        XCTAssertTrue(managementMenus.firstMatch.waitForExistence(timeout: 5))
        XCTAssertGreaterThan(managementMenus.count, 0)
        managementMenus.firstMatch.tap()
        XCTAssertTrue(app.buttons["编辑书籍信息"].waitForExistence(timeout: 3))
        app.buttons["编辑书籍信息"].tap()

        XCTAssertTrue(app.navigationBars["管理书籍"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["更换封面"].exists)
        XCTAssertTrue(app.textFields["书名"].exists)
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
            throw XCTSkip("Inject UITestRubyBook.epub and enable the real-ruby UI test")
        }

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=part0005",
            "--jerreader-selection-orientation=horizontal",
            "-ApplePersistenceIgnoreState",
            "YES"
        ]
        app.launch()

        let rubyTarget = app.otherElements["selection-ruby-target"]
        XCTAssertTrue(rubyTarget.waitForExistence(timeout: 35))
        let expectedBaseText = try XCTUnwrap(rubyTarget.value as? String)
        let visibleBase = app.staticTexts[expectedBaseText].firstMatch
        XCTAssertTrue(visibleBase.waitForExistence(timeout: 5))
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
        executionTimeAllowance = 180
        for mode in ["paragraph-top", "paragraph-bottom", "vertical-left", "vertical-right"] {
            try verifyTranslationFloatingWindow(mode: mode, showsControlsAndFurigana: true)
        }
    }

    func testActualHorizontalAndVerticalTapTranslationAvoidsOriginalWithFurigana() throws {
        guard ProcessInfo.processInfo.environment["JERREADER_RUN_REAL_RUBY_UI_TESTS"] == "1" else {
            throw XCTSkip("Inject the synthetic EPUB for actual Readium tap geometry")
        }
        for orientation in ["horizontal", "publication"] {
            let app = XCUIApplication()
            app.launchArguments = ["--jerreader-selection-ui-test", "--jerreader-selection-test-href=part0005",
                "--jerreader-selection-orientation=\(orientation)", "--jerreader-offline-translation-ui-test",
                "-ApplePersistenceIgnoreState", "YES"]
            app.launch()
            let target = app.otherElements["selection-ruby-target"]
            XCTAssertTrue(target.waitForExistence(timeout: 40))
            let base = try XCTUnwrap(target.value as? String)
            let text = app.staticTexts[base].firstMatch
            XCTAssertTrue(text.waitForExistence(timeout: 5))
            let tappedTextFrame = text.frame
            tapVisibleControlByCoordinate(text, in: app)
            let result = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
            XCTAssertTrue(result.waitForExistence(timeout: 15), "Offline Mock must finish through the real tap pipeline")
            let card = app.descendants(matching: .any).matching(identifier: "translation-card-diagnostic").firstMatch
            let original = app.otherElements["translation-source-diagnostic"]
            XCTAssertTrue(card.waitForExistence(timeout: 8)); XCTAssertTrue(original.exists)
            Thread.sleep(forTimeInterval: 0.5)
            XCTAssertTrue(original.frame.contains(CGPoint(x: tappedTextFrame.midX, y: tappedTextFrame.midY)),
                          "The real request rectangle must contain the actual tapped DOM glyph")
            XCTAssertFalse(card.frame.intersects(original.frame), "Actual \(orientation) result covers the selected original")
            XCTAssertFalse(card.frame.intersects(tappedTextFrame), "The real DOM glyph must remain visible")
            let plain = XCTAttachment(screenshot: app.screenshot()); plain.name = "translation-actual-\(orientation)-plain"; plain.lifetime = .keepAlways; add(plain)
            tapVisibleControlByCoordinate(app.buttons["更多翻译操作"], in: app)
            let toggle = app.descendants(matching: .any).matching(NSPredicate(format: "identifier == %@ OR label == %@", "reader-furigana-toggle", "日语注音")).firstMatch
            XCTAssertTrue(toggle.waitForExistence(timeout: 5)); toggle.tap()
            let furigana = app.descendants(matching: .any).matching(NSPredicate(
                format: "identifier == %@ OR label == %@", "japanese-source-furigana", "原文注音")).firstMatch
            XCTAssertTrue(furigana.waitForExistence(timeout: 8))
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
            throw XCTSkip("Inject UITestRubyBook.epub and enable the real-ruby UI test")
        }

        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=part0005",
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
        XCTAssertTrue(original.waitForExistence(timeout: 60))
        XCTAssertTrue(floatingWindow.waitForExistence(timeout: 30))

        let originalFrame = original.frame
        let windowFrame = floatingWindow.frame
        XCTAssertFalse(originalFrame.isEmpty)
        XCTAssertFalse(windowFrame.isEmpty)
        XCTAssertGreaterThanOrEqual(windowFrame.height, 285)
        XCTAssertLessThanOrEqual(windowFrame.height, 306)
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
        XCTAssertEqual(
            XCTWaiter.wait(for: [expectation], timeout: 12),
            .completed,
            "Unexpected layout state: \(diagnostic.value ?? "nil")"
        )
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
        guard let before = viewport() else { XCTFail("Missing live viewport diagnostics"); return }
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
        XCTAssertTrue(settled, "A physical swipe must settle on a page: \(diagnostic.value ?? "nil")")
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
            throw XCTSkip("Inject UITestRubyBook.epub and enable the real-ruby UI test")
        }
        let app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-selection-ui-test",
            "--jerreader-selection-test-href=part0005",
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
            rubyTarget.waitForExistence(timeout: 35),
            "The real EPUB did not expose a visible ruby target"
        )
        let expectedBaseText = try XCTUnwrap(rubyTarget.value as? String)
        XCTAssertFalse(expectedBaseText.isEmpty)

        // Readium may finish a vertical-writing reflow after the diagnostic
        // readiness target is published. Query the live WebKit accessibility
        // node immediately before the gesture instead of pressing the target's
        // potentially stale frame. This keeps the test on the visible kanji in
        // both horizontal and publication layouts.
        let visibleBase = app.staticTexts[expectedBaseText].firstMatch
        XCTAssertTrue(
            visibleBase.waitForExistence(timeout: 5),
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
/// element ends just above the tab bar. Meant for the 440 × 956 iPhone 16 Pro
/// Max, the tallest iPhone: `--jerreader-fixture-shorter` takes height off the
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
        let space = app.tabBars.firstMatch.frame.minY - shorter - last.frame.maxY
        print("ONESCREEN \(name) \(values) space=\(space) last=\(last.frame) window=\(app.windows.firstMatch.frame)")
        XCTAssertEqual(values["content"] ?? -1, values["room"] ?? -2, accuracy: 0.5, "\(name): \(values)")
        XCTAssertEqual(values["moved"] ?? -1, 0, accuracy: 0.5, "\(name) moved: \(values)")
        XCTAssertEqual(last.frame.minY, before.minY, accuracy: 0.5, name)
        XCTAssertTrue(gap.contains(space), "\(name): \(space) points under the last element")
    }

    private func showSettings() {
        app.tabBars.buttons["设置"].tap()
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
    }

    func testBothMainScreensFillOneScreen() {
        launch()
        assertOneScreen("standalone-translation-page", last: translateLast, gap: 12...24, "翻译")
        attach("one-screen-translate")
        showSettings()
        let title = app.navigationBars["设置"].frame.height
        assertOneScreen("settingsHome", last: settingsLast, gap: 4...16, "设置")
        XCTAssertEqual(app.navigationBars["设置"].frame.height, title, accuracy: 0.5, "The large title stays large")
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

    // On the 16 Pro Max (956 points, 62 under the status bar) taking these
    // off the bottom leaves the room of a 932-point phone with 59 (15 Pro Max,
    // 16 Plus), of the 874-point 16 Pro with 62, and of the 852-point 16 with
    // 59. One phone per test keeps each well inside its time allowance.
    private func assertShorterPhoneGetsOneScreen(_ shorter: Int) {
        launch(["--jerreader-fixture-shorter=\(shorter)"])
        assertOneScreen("standalone-translation-page", last: translateLast, gap: 12...24,
                        shorter: CGFloat(shorter), "翻译 −\(shorter)")
        attach("one-screen-translate-shorter-\(shorter)")
        showSettings()
        assertOneScreen("settingsHome", last: settingsLast, gap: 4...16,
                        shorter: CGFloat(shorter), "设置 −\(shorter)")
        attach("one-screen-settings-shorter-\(shorter)")
        app.terminate()
    }

    func testOneScreenOn932PointPhone() { assertShorterPhoneGetsOneScreen(21) }

    func testOneScreenOn874PointPhone() { assertShorterPhoneGetsOneScreen(82) }

    func testOneScreenOn852PointPhone() { assertShorterPhoneGetsOneScreen(101) }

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
        XCTAssertTrue(element("model-deepseek-v4-pro").exists)
        attach("ai-provider-deepseek")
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
        readerSettings.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
    }

    private func waitUntilGone(_ element: XCUIElement, timeout: TimeInterval, _ message: String) {
        let gone = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "exists == false"),
            object: element
        )
        XCTAssertEqual(XCTWaiter.wait(for: [gone], timeout: timeout), .completed, message)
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
        if revealTop.exists {
            tapStrip(revealTop, dy: 0.8)
            waitUntilGone(revealTop, timeout: 3, "the bars come back before 阅读设置")
        }
        openReaderSettings()
        let sheet = app.navigationBars["阅读与翻译"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        // 界面布局 is a pill picker; each option carries readerLayout-<mode>.
        let segment = app.buttons[title == "沉浸" ? "readerLayout-immersive" : "readerLayout-standard"]
        for _ in 0 ..< 4 where !segment.isHittable {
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

        // Leave the simulator in the default layout.
        chooseLayout("标准")
        XCTAssertFalse(revealTop.exists)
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
        for _ in 0 ..< 14 where !element.isHittable {
            nudgeSheetUp()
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
        slider.adjust(toNormalizedSliderPosition: position)
        XCTAssertTrue(
            app.staticTexts[label].waitForExistence(timeout: 3),
            "上下边距 must read \(label) at this end"
        )
        closeSettingsSheet(sheet)
    }

    private var mockTranslation: XCUIElement {
        app.staticTexts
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

    /// 2.1.0 §11 on the sample text, with the Mock standing in for an AI
    /// model: a tapped sentence is translated, 读懂这段 from the card's 更多
    /// menu (2.2.3: the card shows only the translation) streams its answer
    /// (part of it shows while 生成中… is still there), then 追问 with its
    /// first preset question gets its answer. After each answer the card is
    /// at most half the screen and keeps clear of the selection. The frames
    /// are kept for the side-by-side check against Android.
    func testCardAIBarStreamsComprehensionAndAFollowUp() {
        executionTimeAllowance = 180
        launchSampleTextWithMockTranslation(cardAI: true)
        translateASentence()
        attach("card-ai-translation")

        assertCardShowsOnlyTheTranslation("translation")
        chooseFromCardMenu("读懂这段", "the card's 更多 offers 读懂这段")
        let generating = app.descendants(matching: .any).matching(identifier: "card-ai-generating").firstMatch
        XCTAssertTrue(generating.waitForExistence(timeout: 3), "读懂 shows 生成中… while it streams")
        let partial = streamedPartialAnswer(containing: "Mock 读懂", timeout: 8)
        XCTAssertNotNil(partial, "part of the 读懂 answer shows while 生成中… is still there")
        waitUntilGone(generating, timeout: 8, "读懂 finishes")
        let answer = app.staticTexts
            .matching(NSPredicate(format: "label CONTAINS %@", "当前选句："))
            .firstMatch
        XCTAssertTrue(answer.waitForExistence(timeout: 5), "the whole 读懂 answer shows")
        if let partial {
            XCTAssertTrue(
                compact(answer.label).hasPrefix(compact(partial)),
                "the streamed text \(partial) begins the answer \(answer.label)"
            )
            if compact(partial).count >= compact(answer.label).count {
                XCTContext.runActivity(named: "The partial seen was already the whole answer") { _ in }
            }
        }
        checkCardGeometry("读懂")
        attach("card-ai-comprehension")

        chooseFromCardMenu("追问", "the card's 更多 offers 追问")
        tapCardControl(app.buttons["card-ai-preset-0"], "追问 offers preset questions")
        let reply = app.staticTexts
            .matching(NSPredicate(format: "label CONTAINS %@", "Mock 追问回答"))
            .firstMatch
        XCTAssertTrue(reply.waitForExistence(timeout: 10), "the follow-up answer arrives")
        waitUntilGone(generating, timeout: 8, "追问 finishes")
        let whole = app.staticTexts
            .matching(NSPredicate(format: "label == %@", "Mock 追问回答：先给结论，再指出原文依据。"))
            .firstMatch
        XCTAssertTrue(whole.waitForExistence(timeout: 5), "the whole follow-up answer shows")
        checkCardGeometry("追问")
        attach("card-ai-follow-up")
        app.terminate()
    }

    /// 2.1.0 §11 also wants the card side by side with Android's in light and
    /// dark, across the page and in vertical text. The walk above keeps light
    /// across the page; these keep the other three with 读懂's answer on the
    /// card, as step 8 of Android's `ReaderAIActionBarTest` does: a sentence
    /// is tapped, 读懂 answers, the card is checked and its frame kept as
    /// card-ai-<paper>-<orientation>. Across the page the card is at most
    /// half the screen and clear of the selection. Beside a vertical column
    /// it is the narrow side card, its chips wrap onto more rows within it
    /// instead of scrolling sideways, and it keeps clear of the sentence.
    ///
    /// The sample text has no vertical styles of its own, so the vertical
    /// runs open it as a vertical publication
    /// (`--jerreader-sample-vertical-ui-test`, Debug only; the book's record
    /// keeps its own layout). One state per test for the runner's
    /// three-minute cap; they run in name order and end on 浅色.
    func testCardAIOn1DarkHorizontal() {
        checkCardAIAnswer(paper: "深色", vertical: false, name: "dark-horizontal")
    }

    func testCardAIOn2DarkVertical() {
        checkCardAIAnswer(paper: "深色", vertical: true, name: "dark-vertical")
    }

    func testCardAIOn3LightVertical() {
        checkCardAIAnswer(paper: "浅色", vertical: true, name: "light-vertical")
    }

    private func checkCardAIAnswer(paper: String, vertical: Bool, name: String) {
        executionTimeAllowance = 180
        launchSampleTextWithMockTranslation(cardAI: true, vertical: vertical)
        choosePaper(paper)
        translateASentence()
        // Measured before 读懂这段 and judged once the frame is kept, so a
        // failed check still leaves its frame.
        let sideCard = vertical ? measureSideCard() : nil

        chooseFromCardMenu("读懂这段", "\(name): the card's 更多 offers 读懂这段")
        let answer = app.staticTexts
            .matching(NSPredicate(format: "label CONTAINS %@", "当前选句："))
            .firstMatch
        XCTAssertTrue(answer.waitForExistence(timeout: 10), "\(name): the 读懂 answer shows")
        let generating = app.descendants(matching: .any).matching(identifier: "card-ai-generating").firstMatch
        waitUntilGone(generating, timeout: 8, "\(name): 读懂 finishes")
        checkAnswerTitleStaysInView(name)
        attach("card-ai-\(name)")

        if let sideCard {
            assertSideCard(sideCard, name)
            checkCardClearOfTheSentence("读懂, \(name)")
        } else {
            checkCardGeometry("读懂, \(name)")
        }
        app.terminate()
    }

    /// The answer's title stays in view (2.1.0 §4): the card follows the
    /// answer until its title reaches the top, as Android's does, so 收起 is
    /// still on screen in the card's scrolling part once it has answered.
    private func checkAnswerTitleStaysInView(_ step: String) {
        let viewport = app.descendants(matching: .any)
            .matching(identifier: "translation-result-scroll-view").firstMatch
        let collapse = app.buttons["card-ai-collapse"]
        guard viewport.waitForExistence(timeout: 3), collapse.waitForExistence(timeout: 3) else {
            XCTFail("\(step): the card's scrolling part or the answer's 收起 is missing")
            return
        }
        // The last scroll to the answer is animated.
        var inView = false
        var frames = (collapse: CGRect.zero, viewport: CGRect.zero)
        for _ in 0 ..< 15 {
            frames = (collapse.frame, viewport.frame)
            inView = frames.collapse.minY >= frames.viewport.minY - 1
                && frames.collapse.maxY <= frames.viewport.maxY + 1
            if inView { break }
            Thread.sleep(forTimeInterval: 0.2)
        }
        print("CARD-AI \(step): 收起 \(frames.collapse), scrolling part \(frames.viewport)")
        XCTAssertTrue(
            inView,
            "\(step): the answer's 收起 \(frames.collapse) is out of the card's view \(frames.viewport)"
        )
    }

    /// The card and the sentence, and the card's header buttons, in window
    /// points, read before 读懂这段 opens an answer.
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
            XCTFail("\(step): the card or the selection marker was missing before 读懂这段")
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

    /// 2.2.3: the card shows the translation under a header with 更多 and
    /// 关闭, and nothing else: no AI chips, no favourite or read-aloud
    /// buttons, no source badge.
    private func assertCardShowsOnlyTheTranslation(_ step: String) {
        XCTAssertTrue(app.buttons["更多翻译操作"].waitForExistence(timeout: 5), "\(step): the card has 更多")
        XCTAssertTrue(app.buttons["关闭翻译"].exists, "\(step): the card has 关闭")
        let chips = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "card-ai-chip-"))
        XCTAssertEqual(chips.count, 0, "\(step): the card still shows AI chips")
        for label in ["收藏译文", "取消收藏译文", "朗读当前句段", "加入生词本"] {
            XCTAssertFalse(app.buttons[label].exists, "\(step): the card still shows \(label) outside 更多")
        }
        XCTAssertFalse(
            app.descendants(matching: .any).matching(identifier: "translation-source-badge").firstMatch.exists,
            "\(step): the card still shows its source badge"
        )
    }

    /// Opens the card's 更多 menu and chooses `title` in it.
    private func chooseFromCardMenu(_ title: String, _ message: String) {
        let menu = app.buttons["更多翻译操作"]
        XCTAssertTrue(menu.waitForExistence(timeout: 5), "\(message): the card has 更多")
        menu.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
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

    private func launchSampleTextWithMockTranslation(cardAI: Bool = false, vertical: Bool = false) {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
            "--jerreader-mock-translation-ui-test",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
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
        chooseLayout("标准")
    }

    /// Taps a control of the card at its centre, after scrolling the card's
    /// result area until the control is in it. The card floats over the web
    /// view, whose accessibility hit test can swallow an element tap.
    private func tapCardControl(_ element: XCUIElement, _ message: String) {
        XCTAssertTrue(element.waitForExistence(timeout: 5), message)
        revealInCard(element)
        let frame = element.frame
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: frame.midX, dy: frame.midY))
            .tap()
    }

    /// Drags the card's result area a short way at a time, without a fling,
    /// until `element`'s centre is inside it.
    private func revealInCard(_ element: XCUIElement) {
        let scroll = app.descendants(matching: .any)
            .matching(identifier: "translation-result-scroll-view")
            .firstMatch
        guard scroll.exists else { return }
        for _ in 0 ..< 5 {
            let visible = scroll.frame.insetBy(dx: 0, dy: 8)
            let centre = CGPoint(x: element.frame.midX, y: element.frame.midY)
            if visible.contains(centre) { return }
            let distance = min(visible.height * 0.5, 200)
            let dy = centre.y < visible.minY ? distance : -distance
            let start = scroll.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: dy)))
            Thread.sleep(forTimeInterval: 0.5)
        }
    }

    /// The answer text of the AI bar while 生成中… still shows beside it, or
    /// nil when the answer finished before a partial one was seen. Read from
    /// one snapshot of the bar, so the two are seen at the same moment.
    private func streamedPartialAnswer(containing marker: String, timeout: TimeInterval) -> String? {
        let bar = app.descendants(matching: .any).matching(identifier: "card-ai-bar").firstMatch
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if let snapshot = try? bar.snapshot() {
                var generating = false
                var text: String?
                func walk(_ element: any XCUIElementSnapshot) {
                    if element.identifier == "card-ai-generating" || element.label == "生成中…" {
                        generating = true
                    }
                    if element.label.contains(marker),
                       text == nil || element.identifier == "card-ai-result-text" {
                        text = element.label
                    }
                    for child in element.children {
                        walk(child)
                    }
                }
                walk(snapshot)
                if let text { return generating ? text : nil }
            }
            Thread.sleep(forTimeInterval: 0.1)
        }
        return nil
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

    private func compact(_ text: String) -> String {
        text.filter { !$0.isWhitespace }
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
        executionTimeAllowance = 180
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
            app.buttons["目录与阅读导航"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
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

    /// The brightness (0…1) of the canvas a few points in from the left edge,
    /// where every page of the app shows only its background.
    private func canvasBrightness() -> CGFloat {
        Thread.sleep(forTimeInterval: 1.2)
        let shot = app.screenshot().image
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

    /// 外观模式 (2.0.1): 跟随系统 has to follow the system while the app is
    /// open, and 浅色 / 深色 have to hold against it. Only the setting's own
    /// parameters were checked before; this flips the simulator's appearance.
    func testAppearanceModeFollowsOrHoldsAgainstTheSystem() {
        let device = XCUIDevice.shared
        device.appearance = .light
        addTeardownBlock { device.appearance = .light }
        app = XCUIApplication()
        app.launchArguments = [
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
            "-ApplePersistenceIgnoreState", "YES",
        ]
        app.launch()
        let settingsTab = app.tabBars.buttons["设置"]
        XCTAssertTrue(settingsTab.waitForExistence(timeout: 30))
        settingsTab.tap()
        XCTAssertTrue(app.navigationBars["设置"].waitForExistence(timeout: 5))
        let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "界面主题")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        row.tap()
        XCTAssertTrue(app.navigationBars["界面主题"].waitForExistence(timeout: 5))

        let followSystem = app.buttons["appearanceMode-system"]
        let light = app.buttons["appearanceMode-light"]
        let dark = app.buttons["appearanceMode-dark"]
        func choose(_ mode: XCUIElement) {
            if !mode.isSelected { mode.tap() }
            expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: mode)
            waitForExpectations(timeout: 5)
        }

        choose(followSystem)
        let systemLight = canvasBrightness()
        attach("appearance-follow-system-light")
        XCTAssertGreaterThan(systemLight, 0.7, "跟随系统 under a light system is light")

        device.appearance = .dark
        Thread.sleep(forTimeInterval: 1.5)
        let systemDark = canvasBrightness()
        attach("appearance-follow-system-dark")
        // A control for the step above: the home screen shows whether the
        // simulator itself went dark, whatever this app does. Then the app
        // is brought back, which also reapplies the mode (scene phase).
        device.press(.home)
        Thread.sleep(forTimeInterval: 2)
        let home = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        home.name = "appearance-home-screen-after-dark"
        home.lifetime = .keepAlways
        add(home)
        app.activate()
        XCTAssertTrue(app.navigationBars["界面主题"].waitForExistence(timeout: 8))
        let systemDarkAfterReturn = canvasBrightness()
        attach("appearance-follow-system-dark-after-return")
        XCTAssertLessThan(
            systemDarkAfterReturn, 0.3,
            "跟随系统 is dark once the app comes back (live: \(systemDark))"
        )
        XCTAssertLessThan(systemDark, 0.3, "跟随系统 must turn dark with the system, without a relaunch")

        choose(light)
        let heldLight = canvasBrightness()
        attach("appearance-light-under-dark-system")
        XCTAssertGreaterThan(heldLight, 0.7, "浅色 holds light while the system is dark")

        choose(followSystem)
        let backToSystem = canvasBrightness()
        XCTAssertLessThan(backToSystem, 0.3, "going back to 跟随系统 takes effect at once")

        choose(dark)
        device.appearance = .light
        let heldDark = canvasBrightness()
        attach("appearance-dark-under-light-system")
        XCTAssertLessThan(heldDark, 0.3, "深色 holds dark while the system is light")

        choose(followSystem)
        XCTAssertGreaterThan(canvasBrightness(), 0.7)
        app.terminate()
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
        let hero = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "继续阅读，")).firstMatch
        XCTAssertTrue(hero.waitForExistence(timeout: 8), "the shelf shows the book just read")
        attach("library-continue-reading")
        hero.tap()
        XCTAssertTrue(readerSettings.waitForExistence(timeout: 30), "the 继续阅读 card opens the reader")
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

        let folder = "批量整理测试"
        let tag = "界面测试标签"
        editSampleBook(folder: folder)
        let chip = app.buttons["\(folder)，1 本"]
        XCTAssertTrue(chip.waitForExistence(timeout: 5), "the folder shows on the shelf")

        let shelfMore = app.buttons["书架更多操作"]
        XCTAssertTrue(shelfMore.waitForExistence(timeout: 5))
        shelfMore.tap()
        let batchEntry = app.buttons["批量整理书籍"]
        XCTAssertTrue(batchEntry.waitForExistence(timeout: 3))
        batchEntry.tap()
        let batch = app.navigationBars["批量整理"]
        XCTAssertTrue(batch.waitForExistence(timeout: 5))
        let changesFolder = app.switches["修改文件夹"]
        XCTAssertTrue(changesFolder.waitForExistence(timeout: 3))
        XCTAssertEqual(changesFolder.value as? String, "0", "修改文件夹 starts off")
        let addsTags = app.switches["追加标签"]
        XCTAssertTrue(addsTags.exists)
        addsTags.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        XCTAssertEqual(addsTags.value as? String, "1", "追加标签 turns on")
        let tagField = app.textFields["标签，用逗号分隔"]
        XCTAssertTrue(tagField.waitForExistence(timeout: 3))
        tagField.tap()
        tagField.typeText(tag)
        let row = app.collectionViews.buttons
            .matching(NSPredicate(format: "label CONTAINS %@", "测试书"))
            .firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 3), "the sample book is in the list")
        row.tap() // its middle, where the row is blank
        // The row itself, not 已选择 1 本: with the keyboard up and more books
        // on the shelf the form can scroll that header out of view.
        let selected = expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: row)
        wait(for: [selected], timeout: 3)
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
            app.staticTexts["请清除搜索文字或切换文件夹。"].exists,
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

        translateASentence()
        let cardMenu = app.buttons["更多翻译操作"]
        XCTAssertTrue(cardMenu.waitForExistence(timeout: 5), "the card has its more menu")
        cardMenu.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let highlight = app.buttons["划线"]
        XCTAssertTrue(highlight.waitForExistence(timeout: 3), "the card's menu offers 划线")
        highlight.tap()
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

        let editor = app.navigationBars["编辑批注"]
        XCTAssertTrue(editor.waitForExistence(timeout: 5), "编辑 opens the editor at once")
        XCTAssertTrue(panel.exists, "the panel stays open under the editor")
        attach("annotation-editor-over-navigation")

        // At the panel's half height the delete button is below the screen,
        // and XCUITest still calls it hittable, so its frame is checked
        // against the window. A swipe on the editor's title bar did not
        // always pull the sheet up (run 20261122-023903), so the form just
        // under the title is dragged up, which grows the sheet or scrolls
        // it, until the button is on screen.
        let delete = app.buttons["删除划线与笔记"]
        XCTAssertTrue(delete.waitForExistence(timeout: 3))
        let screen = app.windows.firstMatch.frame
        let origin = app.coordinate(withNormalizedOffset: .zero)
        for _ in 0 ..< 4 where delete.frame.maxY > screen.maxY - 24 {
            origin.withOffset(CGVector(dx: screen.midX, dy: editor.frame.maxY + 36))
                .press(forDuration: 0.05, thenDragTo: origin.withOffset(
                    CGVector(dx: screen.midX, dy: screen.minY + 90)))
            Thread.sleep(forTimeInterval: 0.8)
        }
        attach("annotation-editor-full-height")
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
        app.buttons["目录与阅读导航"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        XCTAssertTrue(app.navigationBars["阅读导航"].waitForExistence(timeout: 5))
        let annotationsTab = app.buttons["批注"]
        XCTAssertTrue(annotationsTab.waitForExistence(timeout: 3))
        annotationsTab.tap()
        Thread.sleep(forTimeInterval: 0.6)
    }

    private var sampleBookMenu: XCUIElement {
        app.buttons
            .matching(NSPredicate(format: "label CONTAINS %@ AND label ENDSWITH %@", "测试书", "的更多操作"))
            .firstMatch
    }

    /// Sets the sample book's folder in 管理书籍; with `removingTag`, first
    /// checks that the tag is there and then tries to clear the tags.
    ///
    /// The clearing does not take yet: in run 20261122-005046 on iOS 18.2 the
    /// tap left the cursor before the text, so the deletes removed nothing
    /// and the tag stays on the sample book. Nothing asserts on it, but on a
    /// simulator that has run this test before, "批量整理 added the tag" also
    /// passes on the leftover tag.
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
        executionTimeAllowance = 180
    }

    // Each case keeps well inside the 3-minute allowance. On the real book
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
        let card = app.staticTexts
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
        while Date() < deadline {
            let raw = element.value as? String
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
        case layers, webViews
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
