import XCTest

/// 2.10.0 R3 (iOS 界面, writer B): the learning screens with the fixture store and the mock model
/// (`--jerreader-learning-ui-fixture`, no network). Not run in the r3ui copy; the host runs them after merging back.
@MainActor
final class JerreaderLearningUIUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws { continueAfterFailure = false }

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private func launch(_ extra: [String] = []) {
        app = XCUIApplication()
        app.launchArguments = [
            "--jerreader-learning-ui-fixture", "--jerreader-learning-ui-empty", "--jerreader-mock-learning-ai",
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-AppleInterfaceStyle", "Light",
            "-ApplePersistenceIgnoreState", "YES",
        ] + extra
        app.launch()
    }

    private func attach(_ name: String) {
        Thread.sleep(forTimeInterval: 0.6)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func openLearningTab() {
        let tab = app.tabBars.buttons["学习"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20))
        tab.tap()
    }

    func testClearDemoFromToday() {
        launch()
        openLearningTab()
        let demo = element("today-demo")
        XCTAssertTrue(demo.waitForExistence(timeout: 12))
        demo.tap()
        XCTAssertTrue(element("today-suggestions-summary").waitForExistence(timeout: 8))
        XCTAssertEqual(demo.label, "清除演示")
        demo.tap()
        XCTAssertTrue(demo.waitForNonExistence(timeout: 8))
        XCTAssertFalse(element("today-suggestions-summary").exists)
        XCTAssertFalse(element("today-quiz-start").exists)
    }

    /// 演示 → 整理结果 → 加入一个词 → 做一组演示题（选择、填空、排序）→ 结果页。
    func testDemoSuggestionsAndAQuizSetFromStartToFinish() {
        executionTimeAllowance = 240
        launch()
        openLearningTab()
        let demo = element("today-demo")
        XCTAssertTrue(demo.waitForExistence(timeout: 10), "empty store, no AI: the demo is offered")
        demo.tap()
        XCTAssertTrue(element("today-suggestions-summary").waitForExistence(timeout: 5))
        attach("learning-today-with-demo")
        attach("learning-today-digest__s01__ios")
        element("today-suggestions-open").tap()
        XCTAssertTrue(element("learning-suggestions").waitForExistence(timeout: 5))
        XCTAssertTrue(element("suggestion-散歩").exists)
        element("suggestions-accept-all").tap()
        XCTAssertTrue(element("suggestions-empty").waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        let start = element("today-quiz-start")
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        start.tap()
        XCTAssertTrue(element("quiz-session").waitForExistence(timeout: 5))
        // 1 选择题：答案是第 0 项。先看提示：去掉两个错项（与安卓一致），再答。
        let hint = element("quiz-hint")
        XCTAssertTrue(hint.waitForExistence(timeout: 3))
        attach("learning-quiz-session__s01__ios")
        let optionsBefore = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'quiz-option-'")).count
        hint.tap()
        let optionsAfter = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'quiz-option-'")).count
        XCTAssertEqual(optionsBefore - optionsAfter, 2, "看提示 takes two wrong options away")
        XCTAssertFalse(hint.isEnabled, "one hint per question")
        XCTAssertTrue(element("quiz-option-0").exists, "the right option stays")
        attach("learning-quiz-session__s02-hint__ios")
        element("quiz-option-0").tap()
        XCTAssertTrue(element("quiz-result").waitForExistence(timeout: 3))
        element("quiz-next").tap()
        // 2 填空：故意答错，应出现“讲一下”，点后出讲解（Mock）。
        element("quiz-option-1").tap()
        XCTAssertTrue(element("quiz-explain").waitForExistence(timeout: 3))
        element("quiz-explain").tap()
        XCTAssertTrue(element("quiz-explanation").waitForExistence(timeout: 5))
        element("quiz-next").tap()
        // 3 排序：按 1,2,0 点。
        for part in [1, 2, 0] { element("quiz-part-\(part)").tap() }
        XCTAssertTrue(element("quiz-result").waitForExistence(timeout: 3))
        element("quiz-next").tap()
        XCTAssertTrue(element("quiz-score").waitForExistence(timeout: 3))
        attach("quiz-summary")
    }

    func testSettingsLearningAIPageAndTheCacheSection() {
        executionTimeAllowance = 150
        launch()
        let tab = app.tabBars.buttons["设置"]
        XCTAssertTrue(tab.waitForExistence(timeout: 20))
        tab.tap()
        // 翻译与 AI → 学习与 AI
        let translation = element("translationSettingsLink")
        XCTAssertTrue(translation.waitForExistence(timeout: 10))
        translation.tap()
        let link = element("learningAISettingsLink")
        // The row sits below the first screen of this long form.
        for _ in 0 ..< 4 where !link.exists || !link.isHittable { app.swipeUp() }
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        XCTAssertTrue(element("learning-ai-settings").waitForExistence(timeout: 5))
        XCTAssertTrue(element("learning-daily-cap").exists)
        func flip(_ id: String) {
            let toggle = app.switches[id].firstMatch
            for _ in 0..<4 where !toggle.exists || !toggle.isHittable { app.swipeUp(velocity: .slow) }
            XCTAssertTrue(toggle.isHittable, id)
            toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.91, dy: 0.5)).tap()
        }
        flip("learning-history")
        XCTAssertFalse(app.switches["learning-auto-quiz"].firstMatch.isEnabled)
        flip("learning-history")
        flip("learning-auto-quiz")
        let decline = app.buttons["先不用"].firstMatch
        XCTAssertTrue(decline.waitForExistence(timeout: 5))
        attach("settings-learning-ai__consent__ios")
        decline.tap()
        XCTAssertEqual(app.switches["learning-auto-quiz"].firstMatch.value as? String, "0")
        for id in ["learning-wifi-only", "learning-queue-paused"] { flip(id); flip(id) }
        // 提醒行在首屏下方，列表懒加载：向上滑到它出现为止（R6-T1-ios-1）。
        let reminder = element("learning-reminder")
        for _ in 0 ..< 6 where !reminder.exists { app.swipeUp() }
        XCTAssertTrue(reminder.waitForExistence(timeout: 5))
        let clear = element("learning-clear-sentences")
        for _ in 0 ..< 6 where !clear.exists { app.swipeUp() }
        XCTAssertTrue(clear.exists)
        app.swipeDown(); app.swipeDown(); app.swipeDown(); app.swipeDown()
        attach("settings-learning-ai")
        attach("settings-learning-ai__default__ios")
    }

    /// 词句本 › 词语: 级别 and 来源 in the filter menu, and 这些我都认识 on what the filter lists.
    func testNotebookWordFiltersAndKnowAll() {
        executionTimeAllowance = 240
        launch()
        openLearningTab()
        let demo = element("today-demo")
        XCTAssertTrue(demo.waitForExistence(timeout: 10))
        demo.tap()
        element("today-suggestions-open").tap()
        XCTAssertTrue(element("learning-suggestions").waitForExistence(timeout: 5))
        element("suggestions-accept-all").tap()
        XCTAssertTrue(element("suggestions-empty").waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        let notebook = app.buttons["词句本"].firstMatch
        XCTAssertTrue(notebook.waitForExistence(timeout: 5))
        notebook.tap()
        let menu = element("notebook-filter-menu")
        XCTAssertTrue(menu.waitForExistence(timeout: 8))
        XCTAssertTrue(app.staticTexts["散歩"].waitForExistence(timeout: 8), "the accepted demo words are in the notebook")
        menu.tap()
        XCTAssertTrue(element("notebook-level-menu").waitForExistence(timeout: 3), "级别")
        XCTAssertTrue(element("notebook-source-word-menu").exists, "来源")
        XCTAssertTrue(element("notebook-know-all").exists, "这些我都认识")
        attach("learning-notebook-filters__default__ios")
        // 来源 → 收藏: the words 整理 put in are not "收藏", so the list empties.
        element("notebook-source-word-menu").tap()
        XCTAssertFalse(app.staticTexts["散歩"].waitForExistence(timeout: 2), "整理的词不算手动收藏")
        menu.tap()
        element("notebook-source-word-menu").tap()
        XCTAssertTrue(app.staticTexts["散歩"].waitForExistence(timeout: 5), "来源 → AI 整理 lists them")
        menu.tap()
        element("notebook-know-all").tap()
        let confirm = app.buttons["标为已掌握"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 3))
        confirm.tap()
        element("status-known").tap()
        XCTAssertTrue(app.staticTexts["散歩"].waitForExistence(timeout: 5), "the listed words are 已掌握 now")
    }
}

extension JerreaderLearningUIUITests {
    func testFreshResumeSummaryIncludesAllQuestions() {
        launch()
        openLearningTab()
        func openQuiz() {
            XCTAssertTrue(element("today-quiz-start").waitForExistence(timeout: 8))
            element("today-quiz-start").tap()
            XCTAssertTrue(element("quiz-option-0").waitForExistence(timeout: 6))
        }
        XCTAssertTrue(element("today-demo").waitForExistence(timeout: 10))
        element("today-demo").tap()
        openQuiz()
        element("quiz-option-0").tap()
        XCTAssertTrue(element("quiz-next").waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        openQuiz()
        attach("fresh-resume")
        element("quiz-option-0").tap()
        element("quiz-next").tap()
        for part in [1,2,0] { element("quiz-part-\(part)").tap() }
        element("quiz-next").tap()
        XCTAssertTrue(element("quiz-score").waitForExistence(timeout: 5))
        attach("fresh-summary")
        XCTAssertTrue(element("quiz-score").label.contains("3 / 3"), element("quiz-score").label)
    }
}

extension JerreaderLearningUIUITests {
    func testCacheGroupsAndLocalDemo() {
        launch(["--jerreader-cache-practice", "--jerreader-cache-paging"])
        openLearningTab()
        let cache = element("practice-cache")
        XCTAssertTrue(cache.waitForExistence(timeout: 15))
        cache.tap()
        XCTAssertTrue(app.staticTexts["雨停了。"].waitForExistence(timeout: 6))
        element("practice-reveal").tap()
        app.buttons["模糊"].tap()
        app.buttons["下一题"].tap()
        XCTAssertTrue(app.staticTexts["雨停了。1"].waitForExistence(timeout: 6))
        let answer = element("practice-entry")
        XCTAssertTrue(answer.waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["确认答案"].isEnabled)
        answer.tap()
        answer.typeText("7")
        app.buttons["确认答案"].tap()
        XCTAssertTrue(app.staticTexts["与原句不同"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.staticTexts["雨がやんだ。1"].exists)
        attach("cache-answered")
        app.buttons["完成"].firstMatch.tap()
        app.buttons["换一组"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["雨停了。5"].waitForExistence(timeout: 6))
        element("practice-reveal").tap()
        app.buttons["不认识"].tap()
        app.buttons["看结果"].tap()
        XCTAssertTrue(app.navigationBars["本次结果"].waitForExistence(timeout: 6))
        attach("cache-next-results")
        app.buttons["返回"].firstMatch.tap()
        app.buttons["完成"].firstMatch.tap()
        element("practice-help").tap()
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "试一题")).firstMatch.tap()
        XCTAssertTrue(element("practice-reveal").waitForExistence(timeout: 10))
        element("practice-reveal").tap()
        XCTAssertFalse(element("practice-enroll").exists)
        app.buttons["完成"].firstMatch.tap()
    }

    func testPracticeFromOnlyCachedTranslation() {
        launch(["--jerreader-cache-practice"])
        openLearningTab()
        let cache = element("practice-cache")
        XCTAssertTrue(cache.waitForExistence(timeout: 12))
        cache.tap()
        XCTAssertTrue(element("practice-entry").waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["雨停了。"].exists)
        XCTAssertFalse(app.staticTexts["讲解"].exists)
        attach("cache-cloze")
        app.buttons["提示"].tap()
        app.buttons["提示"].tap()
        element("practice-reveal").tap()
        XCTAssertTrue(element("practice-enroll").waitForExistence(timeout: 5))
        element("practice-enroll").tap()
        XCTAssertTrue(app.buttons["已加入复习"].waitForExistence(timeout: 5))
        app.buttons["认识"].tap()
        attach("cache-enrolled")
        app.buttons["完成"].firstMatch.tap()
        let review = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "今天复习 · 已译句")).firstMatch
        XCTAssertTrue(review.waitForExistence(timeout: 6))
        review.tap()
        XCTAssertTrue(element("practice-reveal").waitForExistence(timeout: 6))
        element("practice-reveal").tap()
        app.buttons["认识"].tap()
        XCTAssertTrue(app.staticTexts["已安排下次复习。"].waitForExistence(timeout: 6))
        app.buttons["完成"].firstMatch.tap()
        XCTAssertTrue(review.waitForNonExistence(timeout: 6))
    }
}
