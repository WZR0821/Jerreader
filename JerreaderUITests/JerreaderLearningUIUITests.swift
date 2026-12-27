import UIKit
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
        let tab = app.primaryDestination("学习")
        XCTAssertTrue(tab.waitForExistence(timeout: 20))
        tab.tap()
    }

    func testDemoNoteAndReportDoNotLeakIntoRealPractice() {
        executionTimeAllowance = 180
        launch()
        openLearningTab()
        let demo = element("today-demo")
        XCTAssertTrue(demo.waitForExistence(timeout: 10))
        demo.tap()
        let start = element("today-quiz-start")
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        start.tap()
        element("quiz-option-1").tap()
        let explain = element("quiz-explain")
        XCTAssertTrue(explain.waitForExistence(timeout: 5))
        explain.tap()
        let save = element("quiz-save-note")
        XCTAssertTrue(save.waitForExistence(timeout: 5))
        save.tap()
        XCTAssertFalse(save.isEnabled)
        XCTAssertEqual(save.label, "已存成笔记")
        app.buttons["查看笔记"].tap()
        XCTAssertTrue(app.navigationBars["笔记详情"].waitForExistence(timeout: 5))
        attach("ios-demo-note")
        app.navigationBars.buttons.firstMatch.tap()
        let report = element("quiz-report")
        if !report.isHittable { app.swipeUp() }
        report.tap()
        app.buttons["取消"].firstMatch.tap()
        XCTAssertTrue(element("quiz-result").exists)
        report.tap()
        app.buttons["确认移除"].tap()
        XCTAssertTrue(app.navigationBars["第 1 / 2 题"].waitForExistence(timeout: 5))
        XCTAssertFalse(element("quiz-result").exists)
        attach("ios-demo-after-report")
        app.navigationBars.buttons.firstMatch.tap()
        app.buttons["词句本"].firstMatch.tap()
        app.buttons["笔记"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["在词条、收藏句或答题讲解中保存笔记后，可在这里查看。"].waitForExistence(timeout: 5))
        app.buttons["今天"].firstMatch.tap()
        demo.tap()
        app.buttons["确认清除"].firstMatch.tap()
        XCTAssertTrue(element("today-empty-guide").waitForExistence(timeout: 5))
        XCTAssertFalse(start.exists)
        app.terminate()
    }

    func testEditedQuizNoteSurvivesNewExplanationAndDeletionRefreshesFeedback() {
        executionTimeAllowance = 200
        launch()
        openLearningTab()
        XCTAssertTrue(element("today-demo").waitForExistence(timeout: 10))
        element("today-demo").tap()
        XCTAssertTrue(element("today-quiz-start").waitForExistence(timeout: 5))
        element("today-quiz-start").tap()
        element("quiz-option-1").tap()
        element("quiz-explain").tap()
        let save = element("quiz-save-note")
        XCTAssertTrue(save.waitForExistence(timeout: 5))
        save.doubleTap()
        XCTAssertFalse(save.isEnabled)
        let open = app.buttons["查看笔记"].firstMatch
        open.tap()
        let editor = app.textViews.firstMatch
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        editor.tap()
        editor.typeText("testmemo")
        app.swipeUp()
        app.buttons["保存"].firstMatch.tap()
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        let again = app.buttons["重新讲解"].firstMatch
        if !again.isHittable { app.swipeUp() }
        again.tap()
        XCTAssertTrue(again.waitForExistence(timeout: 5))
        XCTAssertTrue(element("quiz-explanation").exists)
        open.tap()
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        XCTAssertTrue((editor.value as? String)?.contains("testmemo") == true)
        attach("edited-note-after-new-explanation")
        let delete = app.buttons["删除笔记"].firstMatch
        if !delete.isHittable { app.swipeUp() }
        delete.tap()
        app.alerts.buttons["取消"].firstMatch.tap()
        XCTAssertTrue((editor.value as? String)?.contains("testmemo") == true)
        delete.tap()
        app.alerts.buttons["删除笔记"].firstMatch.tap()
        XCTAssertTrue(save.waitForExistence(timeout: 5))
        XCTAssertTrue(save.isEnabled)
        XCTAssertFalse(open.exists)
        XCTAssertTrue(element("quiz-explanation").exists)
        attach("note-deleted-answer-retained")
        save.tap()
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        XCTAssertFalse(save.isEnabled)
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
        let cancel = app.buttons["取消"].firstMatch
        XCTAssertTrue(cancel.waitForExistence(timeout: 5))
        cancel.tap()
        XCTAssertTrue(element("today-suggestions-summary").exists)
        demo.tap()
        let confirm = app.buttons["确认清除"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        XCTAssertTrue(demo.waitForNonExistence(timeout: 8))
        XCTAssertFalse(element("today-suggestions-summary").exists)
        XCTAssertFalse(element("today-quiz-start").exists)
    }

    /// 演示 → 整理结果 → 加入一个词 → 做一组演示题（选择、填空、排序）→ 结果页。
    func testQuizSessionFinalOptionAndFeedbackAtLargeSize() {
        executionTimeAllowance = 480
        launch(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"])
        openLearningTab()
        let demo = element("today-demo")
        XCTAssertTrue(demo.waitForExistence(timeout: 10))
        demo.tap()
        let start = element("today-quiz-start")
        XCTAssertTrue(start.waitForExistence(timeout: 8))
        start.tap()
        XCTAssertTrue(element("quiz-session").waitForExistence(timeout: 8))

        func select(_ id: String, _ shot: String) {
            let button = element(id)
            let frame = app.windows.firstMatch.frame
            for _ in 0..<4 {
                if button.exists && button.isHittable && button.frame.maxY <= frame.maxY - 34 { break }
                app.swipeUp()
            }
            XCTAssertTrue(button.isHittable, id)
            XCTAssertLessThanOrEqual(button.frame.maxY, frame.maxY - 34, id)
            attach(shot)
            button.tap()
        }
        select("quiz-option-3", "quiz-session-last-choice")
        XCTAssertTrue(element("quiz-result").waitForExistence(timeout: 5))
        select("quiz-explain", "quiz-session-explain-action")
        XCTAssertTrue(element("quiz-explanation").waitForExistence(timeout: 6))
        select("quiz-next", "quiz-session-explained-next")
        XCTAssertTrue(element("quiz-option-0").waitForExistence(timeout: 5))
        select("quiz-option-0", "quiz-session-second")
        XCTAssertTrue(element("quiz-result").waitForExistence(timeout: 5))
        select("quiz-next", "quiz-session-second-next")
        // The tray holds a hint until the first choice; only 确定 judges.
        XCTAssertTrue(element("quiz-part-1").waitForExistence(timeout: 6))
        for part in [1, 2, 0] {
            XCTAssertFalse(element("quiz-result").exists)
            select("quiz-part-\(part)", "quiz-order-before-\(part)")
            if part == 1 { XCTAssertTrue(element("quiz-order-tray").waitForExistence(timeout: 4)) }
        }
        XCTAssertFalse(element("quiz-result").exists)
        select("quiz-order-confirm", "quiz-order-confirm")
        XCTAssertTrue(element("quiz-result").waitForExistence(timeout: 5))
        select("quiz-next", "quiz-session-result-action")
        let score = element("quiz-score")
        XCTAssertTrue(score.waitForExistence(timeout: 5))
        XCTAssertTrue(score.label.contains("2 / 3"), score.label)
        attach("quiz-score-after-order")
        app.terminate()
    }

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
        // A used hint stays readable. Tap its screen position again and
        // verify that the same two choices remain, including the answer.
        XCTAssertTrue(hint.wait(for: \.label, toEqual: "已看提示", timeout: 4))
        let options = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'quiz-option-'"))
        let remaining = options.allElementsBoundByIndex.map(\.identifier)
        let point = hint.frame
        app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: point.midX, dy: point.midY)).tap()
        XCTAssertEqual(options.allElementsBoundByIndex.map(\.identifier), remaining, "one hint per question")
        XCTAssertEqual(hint.label, "已看提示")
        XCTAssertTrue(element("quiz-option-0").exists, "the right option stays")
        attach("learning-quiz-session__s02-hint__ios")
        element("quiz-option-0").tap()
        XCTAssertTrue(element("quiz-result").waitForExistence(timeout: 3))
        XCTAssertEqual(element("quiz-result").label, "答对了（使用了提示）")
        element("quiz-next").tap()
        // 2 填空：故意答错，应出现“讲一下”，点后出讲解（Mock）。
        element("quiz-option-1").tap()
        XCTAssertTrue(element("quiz-explain").waitForExistence(timeout: 3))
        element("quiz-explain").tap()
        XCTAssertTrue(element("quiz-explanation").waitForExistence(timeout: 5))
        element("quiz-next").tap()
        // 3 排序：按 1,2,0 点。
        for part in [1, 2, 0] { element("quiz-part-\(part)").tap() }
        element("quiz-order-confirm").tap()
        XCTAssertTrue(element("quiz-result").waitForExistence(timeout: 3))
        element("quiz-next").tap()
        XCTAssertTrue(element("quiz-score").waitForExistence(timeout: 3))
        attach("quiz-summary")
    }

    func testSettingsLearningAIPageAndTheCacheSection() {
        executionTimeAllowance = 150
        launch()
        let tab = app.primaryDestination("设置")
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
        element("quiz-option-0").doubleTap()
        XCTAssertTrue(element("quiz-next").waitForExistence(timeout: 5))
        XCTAssertFalse(element("quiz-option-0").isEnabled)
        app.navigationBars.buttons.firstMatch.tap()
        openQuiz()
        attach("fresh-resume")
        XCTAssertTrue(element("quiz-result").waitForExistence(timeout: 5))
        element("quiz-next").tap()
        XCTAssertTrue(element("quiz-option-0").waitForExistence(timeout: 5))
        element("quiz-option-0").tap()
        element("quiz-next").tap()
        let first = element("quiz-part-1")
        first.tap()
        XCTAssertTrue(first.isSelected)
        first.tap()
        XCTAssertFalse(first.isSelected, "a second tap takes the piece back")
        first.tap()
        XCTAssertFalse(element("quiz-result").exists)
        for part in [2, 0] { element("quiz-part-\(part)").tap() }
        element("quiz-order-confirm").tap()
        element("quiz-next").tap()
        XCTAssertTrue(element("quiz-score").waitForExistence(timeout: 5))
        attach("fresh-summary")
        XCTAssertTrue(element("quiz-score").label.contains("3 / 3"), element("quiz-score").label)
        element("quiz-again").tap()
        XCTAssertTrue(element("quiz-setup").waitForExistence(timeout: 5))
        XCTAssertTrue(element("quiz-source").exists)
        attach("quiz-again-setup")
    }
}

extension JerreaderLearningUIUITests {
    func testCacheGroupsAndLocalDemo() {
        launch(["--jerreader-cache-practice", "--jerreader-cache-paging"])
        openLearningTab()
        let practice = app.buttons["练习"].firstMatch
        XCTAssertTrue(practice.waitForExistence(timeout: 8))
        practice.tap()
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
        XCTAssertTrue(app.staticTexts["读的时候收"].firstMatch.waitForExistence(timeout: 8))
        app.navigationBars.buttons.firstMatch.tap()
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "试一题")).firstMatch.tap()
        XCTAssertTrue(element("practice-reveal").waitForExistence(timeout: 10))
        element("practice-reveal").tap()
        XCTAssertFalse(element("practice-enroll").exists)
        app.buttons["认识"].tap()
        XCTAssertTrue(app.staticTexts["本次练习不留记录。"].waitForExistence(timeout: 6))
        XCTAssertFalse(element("practice-rating").exists)
        attach("demo-rated-no-history")
        app.buttons["看结果"].tap()
        XCTAssertTrue(app.navigationBars["本次结果"].waitForExistence(timeout: 6))
        app.buttons["返回"].firstMatch.tap()
        app.buttons["完成"].firstMatch.tap()
    }

    func testCacheFavoriteRemovedInNotebookAndRecollected() {
        launch(["--jerreader-cache-practice"])
        openLearningTab()
        func showCache() {
            app.buttons["练习"].firstMatch.tap()
            let cache = element("practice-cache")
            XCTAssertTrue(cache.waitForExistence(timeout: 10))
            cache.tap()
            element("practice-reveal").tap()
            XCTAssertEqual(element("practice-favorite").label, "收藏译文")
            element("practice-favorite").tap()
            XCTAssertTrue(app.buttons["取消收藏"].waitForExistence(timeout: 5))
            app.buttons["完成"].firstMatch.tap()
            app.buttons["词句本"].firstMatch.tap()
            app.buttons["句子与台词"].firstMatch.tap()
            XCTAssertTrue(app.staticTexts["雨がやんだ。"].waitForExistence(timeout: 5))
        }
        showCache()
        attach("cache-favorite-notebook")
        app.staticTexts["雨がやんだ。"].swipeLeft(velocity: .slow)
        let remove = app.buttons["取消收藏"].firstMatch
        if remove.waitForExistence(timeout: 2) { remove.tap() }
        XCTAssertTrue(app.staticTexts["还没有收藏的句子"].waitForExistence(timeout: 6))
        attach("cache-removed-notebook")
        showCache()
        XCTAssertEqual(app.staticTexts.matching(NSPredicate(format: "label == %@", "雨がやんだ。")).count, 1)
        attach("cache-recollected-notebook")
    }

    func testPracticeFromOnlyCachedTranslation() {
        launch(["--jerreader-cache-practice"])
        openLearningTab()
        let practice = app.buttons["练习"].firstMatch
        XCTAssertTrue(practice.waitForExistence(timeout: 8))
        practice.tap()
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
        XCTAssertFalse(element("practice-enroll").exists)
        let favorite = element("practice-favorite")
        XCTAssertTrue(favorite.waitForExistence(timeout: 5))
        favorite.tap()
        XCTAssertTrue(app.buttons["取消收藏"].waitForExistence(timeout: 5))
        app.buttons["认识"].tap()
        attach("cache-favorited")
        app.buttons["完成"].firstMatch.tap()
        let review = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "今天复习 · 已译句")).firstMatch
        XCTAssertFalse(review.exists)
        cache.tap()
        element("practice-reveal").tap()
        XCTAssertEqual(favorite.label, "取消收藏")
        favorite.tap()
        XCTAssertTrue(app.buttons["收藏译文"].waitForExistence(timeout: 5))
        app.buttons["完成"].firstMatch.tap()
        XCTAssertTrue(review.waitForNonExistence(timeout: 6))
    }
}

@MainActor
extension XCUIApplication {
    private var usesPhoneDock: Bool {
        frame.width < 600 || (frame.height < 540 && frame.width > frame.height)
    }

    var primaryTabStrip: XCUIElement {
        if usesPhoneDock { return descendants(matching: .any).matching(identifier: "home-tabs").firstMatch }
        return tabBars.firstMatch
    }

    /// Compact windows use the storefront dock. Wide windows use the system tabs or sidebar.
    func primaryDestination(_ title: String) -> XCUIElement {
        if usesPhoneDock { return buttons["dock-" + title].firstMatch }
        let sidebar = cells[title].firstMatch
        return sidebar.exists ? sidebar : buttons[title].firstMatch
    }
}
