import UIKit
import XCTest

/// 3.0.0 U6, the learning and translate area (checklists L, N, Q and T). Android's twin is
/// parity/U6LearnShotsTest.kt: the same ids, names and states.
@MainActor
final class U6LearnShotsUITests: U6ShotsCase {
    private static let learning = ["--jerreader-learning-ui-open", "--jerreader-mock-learning-ai"]
    private static let proxy = ["translation.provider": "backendProxy",
                                "translation.backendEndpoint": "https://fixture.invalid/translate"]

    // MARK: Entrances

    /// The learning tab on the seed, then one of its four sections.
    private func open(_ section: String = "今天", pins: [String: String] = [:], environment: [String: String] = [:]) {
        launch(Self.learning, pins: pins, environment: environment)
        wait(button("今天"), "learning tab", timeout: 30)
        if section != "今天" { tap(button(section), section) }
    }

    /// The learning tab on an empty store with no AI set up, where 看演示 is offered. The seed is taken out of the
    /// environment and the app started again, so that the pins stay the base's.
    private func openEmpty() {
        launch(Self.learning + ["--jerreader-learning-ui-empty"])
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "JERREADER_U6_SEED")
        app.launch()
        wait(button("今天"), "empty learning tab", timeout: 30)
    }

    // MARK: Helpers

    /// The rest of a long page, one frame a screen (light only).
    private func pages(_ id: String, _ name: String, most: Int = 4) {
        if dark { return }
        for page in 2...most {
            if !scroll() { return }
            shot(id, name, "scroll-\(page)")
        }
    }

    private func labelled(_ part: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label CONTAINS %@", part)).firstMatch
    }

    private func segment(_ control: String, _ title: String) -> XCUIElement {
        element(control).buttons[title].firstMatch
    }

    private func pause(_ seconds: TimeInterval = 0.8) { Thread.sleep(forTimeInterval: seconds) }

    /// Opens a menu, takes it, closes it.
    private func popup(_ control: XCUIElement, _ id: String, _ name: String, _ state: String) {
        guard tap(control, "\(id) \(state)") else { return }
        pause()
        shot(id, name, state)
        cancel()
    }

    func testDockEndLearningDetails() throws {
        open("词句本")
        guard tap(text("食べる"), "食べる"), wait(element("word-status-menu"), "词条详情") else { return }
        try checkDockEnd("词条详情")
        open("练习")
        guard tap(element("practice-quiz"), "AI 出题"), wait(element("quiz-source"), "出题设置") else { return }
        try checkDockEnd("出题设置")
        openEmpty()
        guard tap(element("today-demo"), "看演示"), tap(element("today-suggestions-open"), "查看"),
              wait(element("learning-suggestions"), "整理结果") else { return }
        try checkDockEnd("整理结果")
    }

    // MARK: 今天 and 练习 (L)

    // Keep the launch-heavy flows independent on a loaded simulator. Never
    // walk an appearance whose evidence is already complete.
    private func openNewPracticeCard() {
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "制作练习卡")).firstMatch
        guard reveal(row, "制作练习卡") else { return }
        row.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        guard wait(app.textFields.firstMatch, "挖空词输入框"),
              wait(app.textViews.firstMatch, "可编辑题面"),
              wait(button("保存并练习"), "新卡保存按钮") else { return }
        pause()
        shot("L15", "sentence-practice", "new-card")
    }

    func testRetakePracticeEditor() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        guard needsShot("L15", "sentence-practice", "new-card") else { return }
        open("练习")
        if tap(element("practice-cloze"), "原句挖空") { openNewPracticeCard() }
    }

    func testRetakeSuggestionPage() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        eachAppearance {
            guard needsShot("L06", "suggestions") else { return }
            openEmpty()
            guard tap(element("today-demo"), "看演示"),
                  tap(element("today-suggestions-open"), "查看"),
                  wait(element("learning-suggestions"), "整理结果") else { return }
            shot("L06", "suggestions")
        }
    }

    func testRetakeLearningRows() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        eachAppearance {
            if needsShot("L05", "organize-confirm") {
                open(environment: ["JERREADER_U6_VERIFY_ORDER": "1"])
                if tap(button("AI 整理"), "AI 整理"), wait(button("确认发送"), "organize sheet") {
                    shot("L05", "organize-confirm")
                }
            }
            if needsShot("N00", "notebook", "sentences") {
                open("词句本")
                if tap(segment("notebook-segments", "句子与台词"), "句子与台词") {
                    pause()
                    shot("N00", "notebook", "sentences", darkToo: true)
                }
            }
        }
    }

    func testRetakeNotebookHistory() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        eachAppearance {
            guard needsShot("N01", "notebook-filter", "filtered") || needsShot("N05", "notebook-clear-history") else { return }
            open("词句本")
            if tap(element("notebook-filter-menu"), "filter menu"), tap(button("最近查过"), "最近查过") {
                pause()
                shot("N01", "notebook-filter", "filtered", darkToo: true)
                if needsShot("N05", "notebook-clear-history"),
                   tap(element("notebook-filter-menu"), "filter menu"), tap(button("清空历史"), "清空历史") {
                    pause()
                    shot("N05", "notebook-clear-history")
                }
            }
        }
    }

    func testTodayPage() {
        eachAppearance {
            open()
            wait(element("today-start-review"), "today review card")
            shot("L08", "today")
            pages("L08", "today")
            open("练习")
            wait(element("practice-quiz"), "practice tools")
            shot("L09", "practice")
            pages("L09", "practice")
        }
    }

    func testTodayDialogs() {
        eachAppearance {
            open(environment: ["JERREADER_U6_NO_KEY": "1"])
            if tap(button("AI 整理"), "AI 整理 without AI") {
                pause()
                shot("L04", "today-no-ai")
            }
            open()
            if tap(button("AI 整理"), "AI 整理") {
                wait(button("确认发送"), "organize sheet")
                shot("L05", "organize-confirm")
            }
        }
    }

    func testEmptyStates() {
        eachAppearance {
            openEmpty()
            wait(element("today-learning-guide"), "empty today card")
            shot("L01", "today-empty")
            pages("L01", "today-empty")
            tap(button("词句本"), "词句本")
            shot("N00", "notebook", "words-empty", darkToo: true)
            if !dark {
                for (title, state) in [("句子与台词", "sentences-empty"), ("语法", "grammar-empty"),
                                       ("笔记", "notes-empty")] {
                    if tap(segment("notebook-segments", title), title) { pause(); shot("N00", "notebook", state) }
                }
                tap(button("练习"), "练习")
                shot("L09", "practice", "empty")
                if tap(element("practice-history"), "history") { pause(); shot("Q08", "quiz-history", "empty"); back() }
                if tap(element("practice-cloze"), "cloze") { pause(); shot("L15", "sentence-practice", "empty"); back() }
                if tap(element("practice-quiz"), "quiz setup") { pause(); shot("Q01", "quiz-setup", "empty"); back() }
                if tap(element("practice-words"), "word review") { pause(); shot("Q10", "review-word", "empty"); back() }
                if tap(element("practice-growth"), "growth") { pause(); shot("L16", "reading-growth", "empty") }
            }
        }
    }

    func testDemoSuggestions() {
        eachAppearance {
            openEmpty()
            guard tap(element("today-demo"), "看演示") else { return }
            wait(element("today-suggestions-open"), "demo suggestions")
            shot("L08", "today", "demo", darkToo: true)
            if reveal(button("清除演示"), "清除演示") {
                button("清除演示").tap()
                if wait(button("确认清除"), "clear demo alert") {
                    shot("L02", "clear-demo-confirm")
                    cancel()
                }
            }
            openEmpty()
            tap(element("today-demo"), "看演示")
            guard tap(element("today-suggestions-open"), "查看") else { return }
            wait(element("learning-suggestions"), "suggestions page")
            shot("L06", "suggestions")
            if !dark {
                let row = element("suggestion-散歩")
                if tap(row, "suggestion row") { pause(); shot("L06", "suggestions", "row-expanded"); row.tap(); pause() }
                if reveal(row, "suggestion row") {
                    row.swipeLeft()
                    pause()
                    shot("L06", "suggestions", "swipe-left")
                    row.swipeRight()
                    pause()
                    row.swipeRight()
                    pause()
                    shot("L06", "suggestions", "swipe-right")
                    row.swipeLeft()
                    pause()
                }
            }
            if tap(element("suggestions-accept-all"), "accept all") {
                wait(element("suggestions-empty"), "no suggestions left")
                if !dark { shot("L06", "suggestions", "empty") }
            }
            back()
            tap(button("词句本"), "词句本")
            if tap(segment("notebook-segments", "语法"), "语法") {
                pause()
                shot("N00", "notebook", "grammar-library", darkToo: true)
                if tap(element("grammar-all-known"), "这些我都认识") {
                    wait(button("都认识，移出语法点库"), "know all grammar")
                    shot("L07", "grammar-all-known")
                    cancel()
                }
            }
        }
    }

    func testRecentPracticePanelAndGrowth() {
        eachAppearance {
            open("练习")
            wait(element("practice-quiz"), "practice tools")
            if !dark {
                popup(button("按书练"), "L11", "practice-by-book", "menu")
            }
            if tap(button("已译句"), "已译句") {
                wait(button("完成"), "sentence list")
                shot("L11", "practice-by-book")
                button("完成").tap()
                pause()
            }
            if tap(element("practice-help"), "使用说明") {
                pause()
                shot("L10", "practice-help")
                pages("L10", "practice-help", most: 3)
                back()
            }
            if tap(element("practice-growth"), "阅读成长报告") {
                pause()
                shot("L16", "reading-growth")
                pages("L16", "reading-growth")
            }
        }
    }

    func testLongSentenceList() throws {
        // Keep the shared fixture unchanged. The larger list is for this check alone.
        let path = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("shared/parity/u6-shots-seed.json")
        var seed = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: path)) as? [String: Any])
        let rows = try XCTUnwrap(seed["readSentences"] as? [[String: String]])
        seed["readSentences"] = (1...180).map { i -> [String: String] in
            var row = rows[(i - 1) % rows.count]
            row["id"] = UUID().uuidString
            row["source"] = "第" + String(i) + "話　" + (row["source"] ?? "")
            return row
        }
        let text = String(decoding: try JSONSerialization.data(withJSONObject: seed), as: UTF8.self)
        open("练习", environment: ["JERREADER_U6_SEED": text])
        guard tap(button("已译句"), "已译句"), wait(button("完成"), "长列表") else { return }
        let list = app.collectionViews.firstMatch
        guard wait(list, "已译句列表") else { return }
        let target = list
        func visible() -> [String] {
            list.staticTexts.allElementsBoundByIndex.filter { $0.frame.intersects(list.frame) }.map { $0.label }
        }
        let first = visible()
        let options = XCTMeasureOptions()
        options.iterationCount = 2
        measure(metrics: [XCTOSSignpostMetric.scrollingAndDecelerationMetric], options: options) {
            target.swipeUp(velocity: .fast)
        }
        pause()
        XCTAssertNotEqual(first, visible())
        attachFrame("L11", "practice-by-book", "scroll")
        for _ in 0..<2 { target.swipeDown(velocity: .fast) }
        XCTAssertTrue(button("完成").isHittable)
        button("完成").tap()
    }

    func testPracticeSession() {
        eachAppearance {
            open("练习")
            guard tap(element("practice-recent"), "练最近译句") else { return }
            pause()
            var seen = Set<String>()
            var asked = false
            for _ in 0..<6 {
                let entry = element("practice-entry")
                let kind = entry.exists ? "cloze" : button("撤回").exists ? "order" : "meaning"
                if seen.insert(kind).inserted {
                    shot("L12", "practice", seen.count == 1 ? "default" : kind, darkToo: false)
                }
                if !dark && button("提示").exists && button("提示").isHittable && seen.insert("hint").inserted {
                    button("提示").tap()
                    pause()
                    shot("L12", "practice", "hint")
                }
                if !asked && entry.exists && button("AI 换一道").exists {
                    entry.tap()
                    entry.typeText("読む")
                    pause()
                    shot("L12", "practice", "keyboard")
                    if tap(button("AI 换一道"), "AI 换一道"), wait(button("确认换题"), "replace dialog") {
                        shot("L13", "replace-question-confirm")
                        cancel()
                        asked = true
                    }
                }
                guard tap(element("practice-reveal"), "看答案") else { break }
                pause()
                if seen.insert("revealed").inserted { shot("L12", "practice", "revealed", darkToo: true) }
                guard tap(button("认识"), "认识") else { break }
                pause()
                if reveal(button("下一题").exists ? button("下一题") : button("看结果"), "next or result") {
                    if button("下一题").exists { button("下一题").tap(); pause(); continue }
                    button("看结果").tap()
                    wait(button("返回"), "result sheet")
                    shot("L14", "practice-result")
                }
                break
            }
            if !asked { miss("L13", "no cloze question with AI 换一道") }
        }
    }

    func testSentencePractice() {
        eachAppearance {
            open("练习")
            guard tap(element("practice-cloze"), "原句挖空") else { return }
            pause()
            shot("L15", "sentence-practice")
            if tap(labelled("开始练习"), "practice card") {
                pause()
                shot("L15", "sentence-practice", "test", darkToo: true)
                if !dark {
                    if tap(button("显示答案与译文"), "show answer") { pause(); shot("L15", "sentence-practice", "answer") }
                    if tap(button("编辑练习卡"), "edit card") { pause(); shot("L15", "sentence-practice", "editor") }
                }
                back()
            }
            if !dark, needsShot("L15", "sentence-practice", "new-card") {
                openNewPracticeCard()
            }
        }
    }

    // MARK: 词句本 (N)

    func testNotebookMenus() {
        eachAppearance {
            open("词句本")
            wait(element("notebook-filter-menu"), "notebook")
            popup(element("notebook-filter-menu"), "N01", "notebook-filter", "default")
            popup(button("导出生词与译文收藏"), "N03", "notebook-export", "default")
            if tap(element("notebook-filter-menu"), "filter menu"), tap(element("notebook-know-all"), "know all") {
                wait(button("标为已掌握"), "know all dialog")
                shot("N04", "notebook-know-all")
                cancel()
            }
        }
    }

    func testNotebookHistoryFilter() {
        checkNotebookHistoryFilter(inDarkMode: false)
    }

    func testDarkNotebookHistoryFilter() {
        checkNotebookHistoryFilter(inDarkMode: true)
    }

    // Each appearance starts with the same unfiltered fixture and has its
    // own normal XCTest time limit, including launch and cancellation.
    private func checkNotebookHistoryFilter(inDarkMode: Bool) {
        eachAppearance {
            guard dark == inDarkMode else { return }
            open("词句本")
            wait(element("notebook-filter-menu"), "notebook")
            if tap(element("notebook-filter-menu"), "filter menu"), tap(button("最近查过"), "最近查过") {
                pause()
                shot("N01", "notebook-filter", "filtered", darkToo: true)
                if tap(element("notebook-filter-menu"), "filter menu"), tap(button("清空历史"), "清空历史") {
                    let confirmation = app.descendants(matching: .any).matching(
                        NSPredicate(format: "label CONTAINS %@", "清空查词历史")
                    ).firstMatch
                    guard wait(confirmation, "清空查词历史确认框") else { return }
                    shot("N05", "notebook-clear-history")
                    cancel()
                    XCTAssertTrue(confirmation.waitForNonExistence(timeout: 5))
                }
            }
            if !dark, tap(element("notebook-filter-menu"), "filter menu"), tap(button("已忽略"), "已忽略") {
                pause()
                shot("N01", "notebook-filter", "ignored")
            }
        }
    }

    func testNotebookWords() {
        if !needsShot("N00", "notebook", "words") {
            if needsShot("N02", "word-row-actions", "long-press") {
                open("词句本")
                contextAction(text("食べる"), "word-row-actions")
            }
            if needsShot("N02", "word-row-actions", "swipe-right") {
                open("词句本")
                revealFavoriteAction()
            }
            return
        }
        eachAppearance {
            open("词句本")
            wait(element("notebook-filter-menu"), "notebook")
            shot("N00", "notebook", "words", darkToo: true)
            pages("N00", "notebook", most: 2)
            if !dark { open("词句本") }
            if !dark, tap(element("status-known"), "已掌握 drawer") {
                pause()
                shot("N00", "notebook", "status-filtered")
                element("status-known").tap()
                pause()
            }
            if reveal(text("食べる"), "食べる") {
                text("食べる").swipeLeft()
                pause()
                shot("N02", "word-row-actions", "swipe-left", darkToo: true)
                if !dark {
                    open("词句本")
                    contextAction(text("食べる"), "word-row-actions")
                }
            }
            if !dark {
                open("词句本")
                revealFavoriteAction()
            }
        }
    }

    private func contextAction(_ target: XCUIElement, _ name: String) {
        guard reveal(target, name) else { return }
        target.press(forDuration: 1.2)
        if wait(button("取消收藏"), "取消收藏菜单") {
            shot("N02", name, "long-press")
        }
    }

    private func revealFavoriteAction() {
        guard tap(element("notebook-filter-menu"), "filter menu"), tap(button("最近查过"), "最近查过"),
              reveal(text("食べる"), "食べる in history") else { return }
        let y = text("食べる").frame.midY / app.frame.height
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.24, dy: y))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.54, dy: y))
        start.press(forDuration: 0.08, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.3)
        pause()
        guard button("收藏").exists || button("取消收藏").exists else { miss("N02", "no leading action"); return }
        shot("N02", "word-row-actions", "swipe-right")
    }

    func testWordDetailAndNotes() {
        eachAppearance {
            open("词句本")
            guard tap(text("食べる"), "食べる") else { return }
            wait(element("word-status-menu"), "word detail")
            shot("N06", "word-detail")
            pages("N06", "word-detail")
            open("词句本")
            tap(text("食べる"), "食べる")
            popup(element("word-status-menu"), "N07", "word-status", "default")
            guard capturePersonalNote() else { return }
            back()
            back()
            if tap(segment("notebook-segments", "笔记"), "笔记") {
                pause()
                shot("N11", "notes")
            }
        }
    }

    private func capturePersonalNote() -> Bool {
        guard tap(button("个人笔记与标签"), "个人笔记与标签") else { return false }
        wait(button("保存修改"), "note editor")
        shot("N10", "personal-note")
        let editor = app.textViews.firstMatch
        if tap(editor, "note text") {
            editor.typeText("早饭时想起来的词。#动词")
            pause()
            if !dark { shot("N10", "personal-note", "keyboard") }
            tap(button("保存修改"), "保存修改")
            pause(1.5)
        }
        if !button("保存修改").exists { tap(button("个人笔记与标签"), "note again") }
        if !dark, tap(button("删除笔记"), "删除笔记") {
            pause()
            shot("N10", "personal-note", "delete-confirm")
            cancel()
        }
        return true
    }

    func testPersonalNoteHeadings() {
        eachAppearance {
            open("词句本")
            guard tap(text("食べる"), "食べる"),
                  wait(element("word-status-menu"), "word detail") else { return }
            _ = capturePersonalNote()
        }
    }

    func testNotebookSentencesAndGrammar() {
        if !needsShot("N00", "notebook", "sentences") {
            open("词句本")
            if tap(segment("notebook-segments", "句子与台词"), "句子与台词") {
                contextAction(text("町には昔の面影が残っている。"), "sentence-row-actions")
            }
            return
        }
        eachAppearance {
            open("词句本")
            if tap(segment("notebook-segments", "句子与台词"), "句子与台词") {
                pause()
                shot("N00", "notebook", "sentences", darkToo: true)
                pages("N00", "notebook", most: 2)
                if !dark {
                    open("词句本")
                    tap(segment("notebook-segments", "句子与台词"), "句子与台词")
                    popup(element("notebook-source-menu"), "N01", "notebook-filter", "source-menu")
                    let line = text("町には昔の面影が残っている。")
                    if reveal(line, "sentence row") {
                        line.swipeLeft()
                        pause()
                        shot("N02", "sentence-row-actions", "swipe-left")
                        open("词句本")
                        if tap(segment("notebook-segments", "句子与台词"), "句子与台词") {
                            contextAction(line, "sentence-row-actions")
                        }
                    }
                }
            }
            open("词句本")
            if tap(segment("notebook-segments", "语法"), "语法") {
                pause()
                shot("N00", "notebook", "grammar", darkToo: true)
                pages("N00", "notebook", most: 2)
                if tap(button("删除"), "delete grammar"), wait(button("取消"), "delete alert") {
                    shot("N09", "delete-grammar-confirm")
                    cancel()
                }
                if !dark {
                    if tap(button("编辑"), "edit grammar") {
                        wait(button("保存"), "grammar editor")
                        shot("N08", "save-grammar", "edit")
                    }
                }
            }
        }
    }

    // MARK: 出题与答题 (Q)

    func testQuizSetupHistoryAndAnswerSheet() {
        eachAppearance {
            open("练习")
            if tap(element("practice-quiz"), "AI 出题") {
                wait(element("quiz-source"), "quiz setup")
                shot("Q01", "quiz-setup")
                pages("Q01", "quiz-setup", most: 3)
                if !dark {
                    open("练习")
                    tap(element("practice-quiz"), "AI 出题")
                    popup(element("quiz-source"), "Q01", "quiz-setup", "source-menu")
                    if tap(labelled("查看将发送的材料"), "material preview") {
                        pause()
                        shot("Q01", "quiz-setup", "preview")
                    }
                    open("练习", environment: ["JERREADER_U6_NO_KEY": "1"])
                    if tap(element("practice-quiz"), "AI 出题 without AI") {
                        pause()
                        shot("Q01", "quiz-setup", "no-ai")
                    }
                }
            }
            historyAndAnswerSheet()
        }
    }

    private func historyAndAnswerSheet() {
        open("练习")
        guard tap(element("practice-history"), "练习记录") else { return }
        pause()
        shot("Q08", "quiz-history")
        if tap(labelled("查看答卷"), "answer sheet row") {
            pause()
            shot("Q09", "answer-sheet")
            pages("Q09", "answer-sheet")
        }
    }

    func testDarkQuizHistory() {
        eachAppearance { if dark { historyAndAnswerSheet() } }
    }

    /// Start on the three demo questions, then stop on the first wrong answer.
    private func firstQuestion(includeNotes: Bool) {
        openEmpty()
        tap(element("today-demo"), "看演示")
        guard tap(element("today-quiz-start"), "开始已备题") else { return }
        wait(element("quiz-option-1"), "first question")
        if includeNotes { shot("Q02", "quiz") }
        // 1: a wrong choice, 讲一下, 存成笔记, 查看笔记.
        tap(element("quiz-option-1"), "wrong option")
        wait(element("quiz-explain"), "feedback")
        if !dark { shot("Q02", "quiz", "wrong") }
        guard includeNotes else { return }
        if tap(element("quiz-explain"), "讲一下"), wait(element("quiz-explanation"), "explanation") {
            reveal(element("quiz-save-note"), "存成笔记")
            shot("Q05", "quiz-explain")
            if tap(element("quiz-save-note"), "存成笔记") {
                pause()
                if !dark { shot("Q05", "quiz-explain", "saved") }
                if tap(button("查看笔记"), "查看笔记") {
                    pause()
                    shot("N12", "answer-note")
                    pages("N12", "answer-note", most: 3)
                    if !dark, tap(button("删除笔记"), "删除笔记") {
                        pause()
                        shot("N12", "answer-note", "delete-confirm")
                        cancel()
                    }
                    back()
                }
            }
        }
    }

    private func remainingQuestions(onlyMissing: Bool = false) {
        tap(element("quiz-next"), "next")
        // 2: the hint, then the right word.
        wait(element("quiz-hint"), "second question")
        if !onlyMissing, tap(element("quiz-hint"), "看提示") {
            pause()
            if !dark { shot("Q02", "quiz", "hint") }
        }
        let right = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'quiz-option-' AND label CONTAINS %@", "約束")).firstMatch
        tap(right, "約束")
        pause()
        if !dark { shot("Q02", "quiz", "correct") }
        tap(element("quiz-next"), "next")
        // 3: the order question.
        if wait(element("quiz-part-1"), "order question") {
            shot("Q03", "quiz-order")
            tap(element("quiz-part-1"), "part 1")
            if !dark { shot("Q03", "quiz-order", "partial") }
            tap(element("quiz-part-2"), "part 2")
            tap(element("quiz-part-0"), "part 0")
            if !dark { shot("Q03", "quiz-order", "filled") }
            tap(element("quiz-order-confirm"), "确定")
            wait(element("quiz-result"), "order result")
            if !dark { shot("Q03", "quiz-order", "answered") }
        }
        if tap(element("quiz-report"), "题有问题"), wait(button("确认移除"), "remove alert") {
            shot("Q04", "remove-question-confirm")
            cancel()
        }
        tap(element("quiz-next"), "next")
        guard wait(element("quiz-score"), "quiz result") else { return }
        shot("Q06", "quiz-result")
        pages("Q06", "quiz-result", most: 3)
        if !onlyMissing, tap(element("quiz-review-add"), "add to review") {
            pause(0.3)
            if !dark { shot("Q06", "quiz-result", "added") }
        }
        if tap(labelled("答错了"), "weak point") {
            pause()
            shot("Q07", "weak-point-detail")
        }
    }

    func testQuizWalk() {
        eachAppearance {
            firstQuestion(includeNotes: true)
            guard wait(element("quiz-next"), "next after first answer") else { return }
            remainingQuestions()
        }
    }

    func testDarkQuizExplanationAndNote() {
        eachAppearance { if dark { firstQuestion(includeNotes: true) } }
    }

    func testDarkQuizOrderAndWeakPoint() {
        eachAppearance {
            guard dark else { return }
            firstQuestion(includeNotes: false)
            guard wait(element("quiz-next"), "next after first answer") else { return }
            remainingQuestions(onlyMissing: true)
        }
    }

    // Partial captures keep the original demo questions, split by appearance and destination.
    func testAnswerNoteLight() { firstQuestion(includeNotes: true) }

    func testWeakPointLight() {
        firstQuestion(includeNotes: false)
        guard wait(element("quiz-next"), "next after first answer") else { return }
        remainingQuestions(onlyMissing: true)
    }

    // MARK: 复习卡

    /// Grades 认识 until the group is done, taking the first front and back of each card kind.
    private func reviewGroup(_ kind: (() -> (String, String))) {
        if element("review-begin").waitForExistence(timeout: 5) {
            shot("Q10", "review-" + kind().1, "intro", darkToo: false)
            tap(element("review-begin"), "开始复习")
        }
        var seen = Set<String>()
        for _ in 0..<12 {
            pause()
            if element("review-result").exists { break }
            guard element("review-reveal").waitForExistence(timeout: 5) else { break }
            let (suffix, name) = kind()
            let first = seen.insert(suffix).inserted
            if first { shot("Q10", "review-" + name) }
            element("review-reveal").tap()
            pause()
            if first { shot("Q10", "review-" + name, "revealed", darkToo: true) }
            guard tap(button("认识"), "认识") else { break }
        }
        if wait(element("review-result"), "review finished") { shot("Q10", "review-finished", "default", darkToo: false) }
    }

    /// The accessibility-size picker may collapse into a menu. Neither route retries a missed tap.
    private func enterPadPractice() -> Bool {
        let today = button("今天")
        let practice = button("练习")
        let menu = button(beginning: "切换栏目")
        guard today.waitForExistence(timeout: 6) || menu.waitForExistence(timeout: 15) else {
            miss("学习", "section picker did not appear")
            return false
        }
        pause()
        if !practice.exists {
            let picker = menu.exists ? menu : today
            guard picker.isHittable else {
                miss("切换栏目", "menu is not hittable")
                return false
            }
            picker.tap()
        }
        guard practice.waitForExistence(timeout: 5),
              practice.wait(for: \.isHittable, toEqual: true, timeout: 5), practice.isEnabled else {
            miss("练习", "practice is not tappable")
            return false
        }
        practice.tap()
        return wait(element("practice-words"), "轻点一次后未进入练习", timeout: 12)
    }

    // Keep the cold launches in batches of five within the 240-second per-method budget.
    func testColdPracticePadPortrait01To05() throws { try coldPractice(.pad, .portrait, 1...5) }
    func testColdPracticePadPortrait06To10() throws { try coldPractice(.pad, .portrait, 6...10) }
    func testColdPracticePadLandscape01To05() throws { try coldPractice(.pad, .landscapeLeft, 1...5) }
    func testColdPracticePadLandscape06To10() throws { try coldPractice(.pad, .landscapeLeft, 6...10) }
    func testColdPracticePhone01To05() throws { try coldPractice(.phone, .portrait, 1...5) }
    func testColdPracticePhone06To10() throws { try coldPractice(.phone, .portrait, 6...10) }
    // The missed first tap occurred with the illustrated learning page on
    // both form factors. Keep the original native-theme runs intact.
    func testColdPracticeOceanPhone() throws { try coldPractice(.phone, .portrait, 1...5, theme: "ocean") }
    func testColdPracticeOceanPadPortrait() throws { try coldPractice(.pad, .portrait, 1...5, theme: "ocean") }
    func testColdPracticeOceanPadLandscape() throws { try coldPractice(.pad, .landscapeLeft, 1...5, theme: "ocean") }

    private func coldPractice(
        _ idiom: UIUserInterfaceIdiom, _ orientation: UIDeviceOrientation, _ attempts: ClosedRange<Int>, theme: String = "native"
    ) throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == idiom)
        let device = idiom == .phone ? "phone" : (orientation.isLandscape ? "pad-landscape" : "pad-portrait")
        XCUIDevice.shared.orientation = orientation
        defer { XCUIDevice.shared.orientation = .portrait }
        for index in attempts {
            // launch terminates the previous process. Never make a second attempt in that process.
            launch(Self.learning, pins: ["appearance.theme-color": theme])
            let sample = theme == "native" ? "E8-\(device)-\(index)" : "E8-\(theme)-\(device)-\(index)"
            let today = button("今天")
            let practice = button("练习")
            let words = element("practice-words")
            guard today.waitForExistence(timeout: 30), practice.waitForExistence(timeout: 5),
                  practice.wait(for: \.isHittable, toEqual: true, timeout: 5),
                  today.isSelected, !practice.isSelected, practice.isEnabled,
                  !words.exists, (app.frame.width > app.frame.height) == orientation.isLandscape else {
                recordPractice(sample, "taps=0, start state unavailable, app=\(app.frame)", passed: false)
                continue
            }
            let target = practice.frame
            practice.tap()
            let entered = words.waitForExistence(timeout: 12)
            let selected = practice.exists && practice.isSelected
            let stayed = today.exists && today.isSelected
            let note = "taps=1, targetCenter=(\(target.midX),\(target.midY)), frame=\(target), "
                + "todaySelected=\(stayed), practiceSelected=\(selected), practice-words=\(entered), "
                + "practice-growth=\(element("practice-growth").exists)"
            recordPractice(sample, note, passed: entered && selected && !stayed)
        }
    }

    private func recordPractice(_ sample: String, _ note: String, passed: Bool) {
        let outcome = "\(sample) \(passed ? "PASS" : "FAIL") \(note)"
        print(outcome)
        let log = XCTAttachment(string: outcome)
        log.name = sample
        log.lifetime = .keepAlways
        add(log)
        if !passed {
            let frame = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            frame.name = sample + "-failure"
            frame.lifetime = .keepAlways
            add(frame)
            miss(sample, note)
        }
    }

    /// Supplement only the scrolled narrow frame, without repeating the Q10 or L16 cover shots.
    func testPadNarrowForecastThirdGrade() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        XCUIDevice.shared.orientation = .portrait
        launch(Self.learning + [
            "--jerreader-store-narrow", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"
        ], pins: ["appearance.theme-color": "native"])
        guard enterPadPractice(), tap(element("practice-words"), "词语复习"),
              tap(element("review-begin"), "开始复习"), tap(element("review-reveal"), "显示释义"),
              wait(button("不认识"), "预告") else { return }
        let third = button("认识")
        let first = button("不认识")
        let firstHeight = first.frame.height
        _ = scroll(distance: 0.28)
        pause()
        let dockTop = [element("home-tabs"), element("home-bead"), button("书架")]
            .filter { $0.exists && $0.frame.minY > app.frame.midY }
            .map { $0.frame.minY }.min() ?? app.frame.maxY - 34
        guard third.waitForExistence(timeout: 5), third.isHittable, third.frame.height >= 44,
              abs(third.frame.height - firstHeight) < 1,
              third.frame.minX >= app.frame.midX - 195.5, third.frame.maxX <= app.frame.midX + 195.5,
              third.frame.minY >= app.frame.minY, third.frame.maxY <= dockTop,
              (third.value as? String)?.hasSuffix("后") == true else {
            miss("Q10", "滚动后未完整显示第三枚评级按钮和下次复习时间")
            return
        }
        attachFrame("Q10", "review-word", "ipad-390pt-scrolled")
    }

    func testPadForecastAndWeekEdges() throws {
        try padLearningFrames([(.portrait, "portrait", []), (.landscapeLeft, "landscape", [])])
    }

    func testPadNarrowForecastAndWeekEdges() throws {
        try padLearningFrames([(.portrait, "390pt", ["--jerreader-store-narrow"])])
    }

    private func padLearningFrames(_ modes: [(UIDeviceOrientation, String, [String])]) throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        defer { XCUIDevice.shared.orientation = .portrait }
        for (orientation, name, args) in modes {
            XCUIDevice.shared.orientation = orientation
            let pins = ["appearance.theme-color": "native"]
            let maxText = name == "390pt" ? ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"] : []
            launch(Self.learning + args + maxText, pins: pins)
            guard enterPadPractice(),
                  tap(element("practice-words"), "词语复习"), tap(element("review-begin"), "开始复习"),
                  tap(element("review-reveal"), "显示释义"), wait(button("不认识"), "预告") else { return }
            let controls = ["不认识", "模糊", "认识"].map { button($0) }
            for control in controls {
                XCTAssertTrue((control.value as? String)?.hasSuffix("后") == true)
                XCTAssertGreaterThanOrEqual(control.frame.height, 44)
                XCTAssertLessThan(abs(control.frame.height - controls[0].frame.height), 1)
                XCTAssertGreaterThanOrEqual(control.frame.minX, app.frame.minX)
                XCTAssertLessThanOrEqual(control.frame.maxX, app.frame.maxX)
            }
            if name == "390pt" {
                for control in controls {
                    XCTAssertGreaterThanOrEqual(control.frame.minX, app.frame.midX - 195.5)
                    XCTAssertLessThanOrEqual(control.frame.maxX, app.frame.midX + 195.5)
                }
            }
            shot("Q10", "review-word", "ipad-" + name)
            launch(Self.learning + args, pins: pins)
            guard enterPadPractice(), tap(element("practice-growth"), "阅读成长报告"),
                  wait(element("growth-week"), "周日期") else { return }
            pause(1.2)
            shot("L16", "reading-growth", "ipad-" + name)
        }
    }

    func testWeeksNative() { ratingAndWeeks("native") }
    func testWeeksOcean() { ratingAndWeeks("ocean") }
    func testWeeksAmber() { ratingAndWeeks("amber") }
    func testWeeksWisteria() { ratingAndWeeks("wisteria") }
    func testWeeksGraphite() { ratingAndWeeks("graphite") }

    private func ratingAndWeeks(_ theme: String) {
        eachAppearance {
            let pins = ["appearance.theme-color": theme]
            open("练习", pins: pins)
            guard tap(element("practice-words"), "词语复习"),
                  tap(element("review-begin"), "开始复习"),
                  wait(element("review-reveal"), "显示释义") else { return }
            XCTAssertFalse(button("不认识").exists)
            element("review-reveal").tap()
            guard wait(button("不认识"), "复习评级") else { return }
            XCTAssertEqual(button("不认识").value as? String, "10 分钟后")
            let heights = ["不认识", "模糊", "认识"].map { button($0).frame.height }
            XCTAssertLessThan((heights.max() ?? 0) - (heights.min() ?? 0), 1)
            shot("Q10", "review-word", "revealed-" + theme, darkToo: true)
            guard openWeeklyReport(pins) != nil else { return }
            shot("L16", "reading-growth", "week-" + theme, darkToo: true)
        }
    }

    private func openWeeklyReport(_ pins: [String: String]) -> XCUIElement? {
        let path = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("shared/parity/u6-shots-seed.json")
        guard let raw = try? Data(contentsOf: path),
              var seed = try? JSONSerialization.jsonObject(with: raw) as? [String: Any],
              var days = seed["readingDays"] as? [[String: Any]], var earlier = days.first else {
            XCTFail("缺少阅读记录样本")
            return nil
        }
        earlier["daysAgo"] = 16
        days.append(earlier)
        seed["readingDays"] = days
        guard let data = try? JSONSerialization.data(withJSONObject: seed) else { XCTFail("样本编码失败"); return nil }
        open("练习", pins: pins, environment: ["JERREADER_U6_SEED": String(decoding: data, as: UTF8.self)])
        guard tap(element("practice-growth"), "阅读成长报告") else { return nil }
        let strip = element("growth-week")
        guard wait(strip, "周日期") else { return nil }
        pause(1.1)
        return strip
    }

    // Separate the gesture check so it can run on its own without retaking
    // the ten pairs of rating and growth images.
    func testGrowthWeekSwipe() {
        XCUIDevice.shared.appearance = .light
        guard let strip = openWeeklyReport(["appearance.theme-color": "native"]) else { return }
        guard wait(element("growth-reading-days"), "本周阅读天数") else { return }
        func value() -> String {
            let tiles = app.descendants(matching: .any).matching(identifier: "growth-reading-days")
            XCTAssertEqual(tiles.count, 1, "只读当前周的统计")
            let tile = tiles.firstMatch
            XCTAssertTrue(app.frame.contains(CGPoint(x: tile.frame.midX, y: tile.frame.midY)))
            return tile.label + " " + (tile.value as? String ?? "")
        }
        let original = strip.label
        let currentDays = value()
        print("U6 current week", strip.frame, original, currentDays)
        strip.swipeRight()
        pause(0.9)
        let earlier = strip.label
        guard earlier != original else { return XCTFail("右滑周条没有进入上一周") }
        let earlierDays = value()
        print("U6 previous week", earlier, earlierDays)
        XCTAssertNotEqual(earlierDays, currentDays)
        shot("L16", "reading-growth", "previous-native")
        strip.coordinate(withNormalizedOffset: CGVector(dx: 0.94, dy: 0.5)).tap()
        pause(0.8)
        XCTAssertEqual(strip.label, original)
        XCTAssertEqual(value(), currentDays)
        strip.swipeLeft()
        pause(0.5)
        XCTAssertEqual(strip.label, original)
        strip.coordinate(withNormalizedOffset: CGVector(dx: 0.06, dy: 0.5)).tap()
        pause(0.8)
        XCTAssertEqual(strip.label, earlier)
        XCTAssertEqual(value(), earlierDays)
        let y = element("growth-reading-days").frame.midY / app.frame.height
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.75, dy: y))
        let finish = app.coordinate(withNormalizedOffset: CGVector(dx: 0.25, dy: y))
        start.press(forDuration: 0.08, thenDragTo: finish, withVelocity: .slow, thenHoldForDuration: 0.1)
        pause(0.8)
        XCTAssertEqual(strip.label, original)
        XCTAssertEqual(value(), currentDays)
    }

    func testReviewWords() {
        eachAppearance {
            open("练习")
            guard tap(element("practice-words"), "词语复习") else { return }
            wait(element("review-begin"), "word review")
            if !dark, tap(element("review-scope"), "范围") {
                pause()
                shot("Q10", "review-word", "scope-menu")
                cancel()
            }
            reviewGroup { ("word", "word") }
            reviewManagement()
        }
    }

    func testRetakeReviewManagement() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        eachAppearance {
            if needsShot("Q11", "review-manage") || needsShot("Q11", "review-reset-confirm") {
                reviewManagement()
            }
        }
    }

    private func reviewManagement() {
        open("练习")
        tap(element("practice-words"), "词语复习")
        if reveal(button("重置进度"), "重置进度") {
            shot("Q11", "review-manage")
            button("重置进度").tap()
            if wait(button("确认重置"), "reset alert") {
                shot("Q11", "review-reset-confirm")
                cancel()
            }
        }
    }

    func testReviewSentencesAndComic() {
        eachAppearance {
            open("练习")
            guard tap(element("practice-sentences"), "句子与台词复习") else { return }
            wait(element("review-begin"), "sentence review")
            reviewGroup {
                self.element("review-crop").exists ? ("comic", "comic") : ("sentence", "sentence")
            }
        }
    }

    func testReviewPicker() {
        eachAppearance {
            guard needsShot("Q12", "review-picker") || (!dark && (needsShot("Q12", "review-picker", "empty") ||
                needsShot("Q12", "review-picker", "checked"))) else { return }
            open()
            guard tap(element("today-manual-review"), "自己选") else { return }
            wait(element("review-manual-start"), "picker")
            shot("Q12", "review-picker")
            if !dark {
                let card = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "食べる")).firstMatch
                guard reveal(card, "pick a card") else { return }
                card.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
                guard wait(button("清空勾选"), "勾选后的清空按钮"),
                      wait(button("开始复习 · 1 张"), "已选一张卡") else { return }
                pause()
                shot("Q12", "review-picker", "checked")
                if tap(button("语法"), "语法 filter") {
                    pause()
                    guard wait(button("开始复习 · 1 张"), "跨类别保留一张卡") else { return }
                    shot("Q12", "review-picker", "grammar")
                }
                if tap(button(beginning: "按书"), "按书"), tap(button("春天的河流"), "没有卡片的书"),
                   wait(text("这个范围内还没有卡片。"), "复习空范围"),
                   wait(button("开始复习 · 1 张"), "空范围保留一张卡") {
                    shot("Q12", "review-picker", "empty")
                }
            }
        }
    }

    // MARK: 翻译 (T)

    private func enter(_ words: String) {
        let input = element("standalone-translation-input")
        if tap(input, "translation input") { input.typeText(words) }
        pause()
    }

    private func mode(_ title: String) {
        tap(segment("standalone-translation-mode", title), title)
        pause()
    }

    func testTranslateSentence() {
        sentenceShots(includeGrammarEditor: true)
    }

    /// The grammar editor has its own colour check. Keep the sentence menus,
    /// keyboard, result and analysis independently capturable.
    func testRetakeSentenceScreens() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        sentenceShots(includeGrammarEditor: false)
    }

    private func sentenceShots(includeGrammarEditor: Bool) {
        eachAppearance {
            open("翻译", pins: Self.proxy, environment: ["JERREADER_U6_PROXY": "1"])
            mode("句子")
            shot("T02", "translate")
            if !dark {
                popup(element("standalone-translation-provider"), "T02", "translate", "service-menu")
                popup(button(beginning: "原文语言"), "T02", "translate", "source-menu")
                popup(button(beginning: "译文语言"), "T02", "translate", "target-menu")
            }
            enter("雨がやんだら、散歩に行こう。")
            if !dark { shot("T02", "translate", "keyboard") }
            tap(element("standalone-translate-button"), "翻译")
            guard wait(element("standalone-translation-result"), "translation") else { return }
            wait(element("standalone-translation-analyse"), "AI 结构分析")
            shot("T02", "translate", "result", darkToo: true)
            if tap(element("standalone-translation-analyse"), "AI 结构分析"),
               wait(element("standalone-translation-analysis"), "analysis") {
                reveal(element("standalone-translation-save-grammar"), "save grammar")
                shot("T02", "translate", "analysis", darkToo: true)
                if includeGrammarEditor, tap(element("standalone-translation-save-grammar"), "保存到语法知识库") {
                    wait(button("保存"), "grammar editor")
                    shot("N08", "save-grammar")
                }
            }
        }
    }

    func testTranslateWordAndNoAI() {
        eachAppearance {
            if needsShot("T02", "translate", "word-added") || needsShot("T02", "translate", "word-result")
                || needsShot("T02", "translate", "word") || (!dark && needsShot("T02", "translate", "scroll-2")) {
                translateWordAndAdd()
            }
            guard needsShot("T02", "translate", "no-ai") else { return }
            translateWithoutKey()
        }
    }

    func testRetakeTranslationAction() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        eachAppearance {
            if needsShot("T02", "translate", "word-added") || needsShot("T02", "translate", "word-result") {
                translateWordAndAdd()
            }
        }
    }

    func testRetakeTranslationWithoutKey() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        eachAppearance {
            if needsShot("T02", "translate", "no-ai") { translateWithoutKey() }
        }
    }

    private func translateWordAndAdd() {
        open("翻译")
        mode("词语")
        shot("T02", "translate", "word", darkToo: true)
        let word = "serendipity"
        let field = element("standalone-translation-input")
        guard tap(field, "translation input") else { return }
        // Let the keyboard finish moving before typing into the focused field.
        // Re-resolving the multiline field during that transition can stall XCTest.
        pause(0.6)
        app.typeText(word)
        pause()
        guard field.value as? String == word else {
            miss("词语翻译输入", "typed word missing from the translation field")
            return
        }
        tap(element("standalone-translate-button"), "翻译")
        if wait(element("standalone-translation-result"), "word result") {
            reveal(element("standalone-translation-add"), "加入生词本")
            shot("T02", "translate", "word-result", darkToo: true)
            // Only the output scrolls. A page-wide return swipe starts in the input field.
            if !dark && needsShot("T02", "translate", "scroll-2") {
                // The outer OneScreenPage and the dictionary are both scroll views.
                // Keep a screen point in the output, even after its text moves offscreen.
                let frame = element("standalone-translation-result").frame
                guard !frame.isEmpty, app.frame.contains(CGPoint(x: frame.midX, y: frame.midY)) else {
                    miss("词语翻译结果", "no visible result to scroll")
                    return
                }
                let start = app.coordinate(withNormalizedOffset: .zero).withOffset(
                    CGVector(dx: frame.midX - app.frame.minX, dy: frame.midY - app.frame.minY)
                )
                let end = start.withOffset(CGVector(dx: 0, dy: app.frame.maxY - frame.midY - 60))
                pages("T02", "translate", most: 3)
                for _ in 0..<2 {
                    let add = element("standalone-translation-add")
                    if add.exists && add.isHittable { break }
                    start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .fast, thenHoldForDuration: 0.3)
                }
            }
            if tap(element("standalone-translation-add"), "加入生词本"), wait(button("已加入生词本"), "已加入生词本") {
                shot("T02", "translate", "word-added", darkToo: true)
            }
        }
    }

    private func translateWithoutKey() {
        open("翻译", pins: ["translation.provider": "directAPI"], environment: ["JERREADER_U6_NO_KEY": "1"])
        mode("句子")
        enter("雨がやんだら、散歩に行こう。")
        tap(element("standalone-translate-button"), "翻译")
        pause(2)
        shot("T02", "translate", "no-ai", darkToo: true)
    }

    func testOfflineResources() {
        eachAppearance {
            launch(["--jerreader-store-settings"])
            wait(element("themeSettingsLink"), "settings home", timeout: 30)
            tap(element("translationSettingsLink"), "翻译与 AI")
            guard tap(button("离线资源"), "离线资源") else { return }
            pause(1.5)
            shot("T05", "offline-resources")
            pages("T05", "offline-resources")
        }
    }

    /// 语境查词 is reached from the reader: the sample book, a tapped word, 详细.
    func testContextualLookup() {
        eachAppearance {
            app?.terminate()
            app = XCUIApplication()
            app.launchArguments = [
                "--jerreader-sample-book-ui-test", "--jerreader-sample-text-ui-test",
                "--jerreader-mock-translation-ui-test",
                "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
                "-appearance.theme-color", "ocean", "-appearance.mode", dark ? "dark" : "light",
                "-translation.quickSentenceEnabled", "NO", "-reader.layoutMode", "standard",
                "-reader.window.outsideTap", "closeOnly",
            ]
            app.launch()
            guard wait(app.webViews.firstMatch, "sample book", timeout: 60) else { return }
            pause(3)
            let window = element("word-window")
            for (x, y) in [(0.50, 0.30), (0.46, 0.36), (0.54, 0.24), (0.42, 0.42), (0.58, 0.33), (0.38, 0.27)] {
                app.webViews.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
                if window.waitForExistence(timeout: 6) { break }
            }
            let detail = element("word-window-detail")
            guard wait(detail, "word window", timeout: 10) else { return }
            detail.tap()
            guard wait(app.navigationBars["语境查词"], "lookup panel") else { return }
            pause(1.5)
            shot("T01", "contextual-lookup")
            pages("T01", "contextual-lookup", most: 3)
        }
    }
}
