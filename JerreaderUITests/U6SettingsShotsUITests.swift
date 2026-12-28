import XCTest

/// 3.0.0 U6, the settings area (checklist G). Android's twin is parity/U6SettingsShotsTest.kt: the same ids,
/// names and states.
@MainActor
final class U6SettingsShotsUITests: U6ShotsCase {
    /// The settings tab, then the row that opens the page.
    private func open(_ link: String?, _ arguments: [String] = [], pins: [String: String] = [:],
                      environment: [String: String] = [:]) {
        launch(["--jerreader-store-settings"] + arguments, pins: pins, environment: environment)
        wait(element("themeSettingsLink"), "settings home", timeout: 30)
        if let link { tap(element(link), link) }
    }

    func testDockEndAppearanceAndReading() throws {
        open("themeSettingsLink")
        try checkDockEnd("界面主题", shotName: ("G02", "theme"))
        back()
        guard tap(element("readerDefaultsLink"), "默认阅读排版") else { return }
        try checkDockEnd("默认阅读排版")
    }

    func testDockEndTranslationAndChildren() throws {
        open("translationSettingsLink")
        try checkDockEnd("翻译与 AI", shotName: ("G06", "translation"))
        guard tap(button("离线资源"), "离线资源") else { return }
        try checkDockEnd("离线资源")
        back()
        guard tap(element("learningAISettingsLink"), "学习与 AI") else { return }
        try checkDockEnd("学习与 AI", shotName: ("G07", "learning-ai"))
        open("translationSettingsLink", pins: ["translation.provider": "directAPI"])
        guard tap(element("aiModelsLink"), "第二层 AI 大模型") else { return }
        try checkDockEnd("翻译与 AI / AI 大模型")
    }

    func testDockEndModelsBackupAndPrivacy() throws {
        open("aiModelsSettingsLink")
        try checkDockEnd("AI 大模型")
        back()
        guard tap(element("backupSettingsLink"), "备份与恢复") else { return }
        try checkDockEnd("备份与恢复")
        back()
        guard tap(element("privacySettingsLink"), "数据与隐私") else { return }
        try checkDockEnd("数据与隐私", shotName: ("G17", "privacy"))
    }

    func testDockEndGuide() throws {
        open("guideSettingsLink")
        try checkDockEnd("操作指南", shotName: ("G18", "guide"))
    }

    func testHomeThemeAndFonts() {
        eachAppearance {
            open(nil)
            shot("G01", "settings-home")
            tap(element("themeSettingsLink"), "themeSettingsLink")
            wait(element("themeSwatch-ocean"), "theme page")
            shot("G02", "theme")
            if reveal(button("招牌字体开源许可"), "G02 bottom") {
                shot("G02", "theme", "bottom")
                button("招牌字体开源许可").tap()
                wait(text("霞鹜文楷"), "font licences")
                shot("G19", "font-licences")
            }
        }
    }

    /// Stop when a heading is visible, including headings for disabled groups.
    /// Smaller steps keep the next short group in the lazy list's accessibility tree.
    private func frameGroup(_ title: String) -> Bool {
        // The lazy list can coalesce 间距 with its first row. Its fourth slider
        // is always addressable and lies about 400 pt below the section title.
        let spacing = title == "间距"
        // A backup list header can include the count and size. Its restore heading
        // shares a label with each row's button, so only use the heading there.
        let label = title == "当前文件夹中的备份" ? "label BEGINSWITH %@" : "label == %@"
        let matches = app.descendants(matching: title == "恢复" ? .staticText : .any)
            .matching(NSPredicate(format: label, title))
        let screen = app.frame
        let height = screen.height
        var previousHeadingY: CGFloat?
        for step in 0..<8 {
            let slider = element("readerDefaultsVerticalMargins")
            let y: CGFloat
            if spacing {
                if step > 0 {
                    let sample = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
                    sample.name = "spacing-position-\(step)"
                    sample.lifetime = .keepAlways
                    add(sample)
                }
                y = slider.exists ? slider.frame.midY / height - 0.43 : 1
            } else if let heading = matches.allElementsBoundByIndex.first {
                let frame = heading.frame
                y = frame.midY / height
                // The last sections cannot always reach the upper third. A drag
                // that settles on the same visible heading has reached the end.
                if let previousHeadingY, abs(frame.midY - previousHeadingY) < 2,
                   y > 0.36, frame.maxY < height * 0.86, heading.isHittable {
                    return true
                }
                previousHeadingY = frame.midY
            } else {
                previousHeadingY = nil
                y = 1
            }
            if (0.14...0.36).contains(y) { return true }
            // A fast flick can skip a complete group when automatic backup is enabled.
            // Drag by its measured offset, hold to stop deceleration, then recheck.
            let distance = min(0.32, max(-0.32, y - 0.23))
            // StoreSettingsList is inset 20 pt. Drag in its row padding, inside
            // the list and to the left of the font slider (which starts at 36 pt).
            let x = spacing ? 0.5 : 28 / screen.width
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: distance < 0 ? 0.31 : 0.71))
            let end = start.withOffset(CGVector(dx: 0, dy: -height * distance))
            start.press(forDuration: 0.1, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.55)
            Thread.sleep(forTimeInterval: 0.4)
        }
        miss(title, "group heading is not visible")
        return false
    }

    func testReaderDefaults() {
        eachAppearance {
            open("readerDefaultsLink")
            wait(text("应用范围"), "reader defaults")
            shot("G03", "reader-defaults")
            if !dark {
                for (title, state) in [("字体与字号", "font"), ("间距", "spacing"), ("背景", "background"),
                                       ("日文原版排版", "orientation")] where needsShot("G03", "reader-defaults", state) && frameGroup(title) {
                    shot("G03", "reader-defaults", state)
                }
            }
            guard needsShot("G04", "apply-existing") || (!dark && needsShot("G04", "apply-existing", "done")) else { return }
            open("readerDefaultsLink")
            if tap(button("立即应用到书架中的现有书籍"), "apply to books") {
                if wait(button("应用到 10 本书"), "apply dialog") {
                    shot("G04", "apply-existing")
                    button("应用到 10 本书").tap()
                    if !dark && wait(text("排版已应用"), "applied box") { shot("G04", "apply-existing", "done") }
                }
            }
        }
    }

    func testReaderDefaultsVariantsAndFailure() {
        eachAppearance {
            if !dark && (needsShot("G04", "apply-existing", "failed") || needsShot("G03", "reader-defaults", "sync-on")) {
                open("readerDefaultsLink", environment: ["JERREADER_U6_FAIL_DEFAULTS": "1"])
                if tap(button("立即应用到书架中的现有书籍"), "apply to books"), tap(button("应用到 10 本书"), "apply dialog"),
                   wait(text("排版保存失败"), "failure box") {
                    shot("G04", "apply-existing", "failed")
                }
                open("readerDefaultsLink", pins: ["reader.defaults.appliesToExistingBooks": "<true/>"])
                shot("G03", "reader-defaults", "sync-on")
            }
            open("readerDefaultsLink", pins: ["reader.defaults.customBackgroundHex": "#EEF3F8",
                                              "reader.defaults.customSelectionColorHex": "#317DC2"])
            if section("背景") {
                shot("G03", "reader-defaults", "custom-colors", darkToo: true)
                let color = button(beginning: "选择背景颜色")
                if reveal(color, "colour picker") {
                    // ColorPicker only opens from the colour well, not the form label.
                    let frame = color.frame
                    let x = frame.width > 80 ? 1 - 15 / frame.width : 0.5
                    color.coordinate(withNormalizedOffset: CGVector(dx: x, dy: 0.5)).tap()
                    let picker = app.descendants(matching: .any).matching(NSPredicate(
                        format: "label IN %@", ["颜色", "Colors", "网格", "光谱", "Grid", "Spectrum"]
                    )).firstMatch
                    if wait(picker, "system colour picker", timeout: 5) { shot("G05", "color-picker") }
                }
            }
        }
    }

    func testTranslation() {
        eachAppearance {
            open("translationSettingsLink")
            wait(button(beginning: "翻译服务"), "translation page")
            shot("G06", "translation")
            if !dark {
                if tap(button(beginning: "翻译服务"), "service menu") {
                    shot("G06", "translation", "service-menu")
                    cancel()
                }
                for page in 2...4 {
                    if !scroll() { break }
                    shot("G06", "translation", "scroll-\(page)")
                }
                open("translationSettingsLink", pins: ["translation.provider": "directAPI"])
                if reveal(element("aiModelsLink"), "ai rows") {
                    shot("G06", "translation", "ai")
                    if tap(button("提示词与 AI 行为"), "prompts") {
                        scroll()
                        shot("G06", "translation", "ai-prompts")
                    }
                }
                open("translationSettingsLink", pins: ["translation.provider": "backendProxy"])
                if tap(button("AI 代理接入说明"), "proxy guide") {
                    scroll()
                    shot("G06", "translation", "proxy-guide")
                }
            }
        }
    }

    private func learningAI(pins: [String: String] = [:]) {
        open("translationSettingsLink", pins: pins)
        tap(element("learningAISettingsLink"), "learningAISettingsLink")
        wait(element("learning-proactivity"), "learning and AI")
    }

    func testLearningAI() {
        eachAppearance {
            learningAI()
            shot("G07", "learning-ai")
            if tap(button("积极"), "proactivity") {
                if wait(button("同意并继续"), "consent box") { shot("G08", "consent") }
                cancel()
            }
            if !dark {
                if tap(button(beginning: "每日上限"), "cap menu") {
                    shot("G07", "learning-ai", "cap-menu")
                    cancel()
                }
                if tap(element("learning-model"), "model menu") {
                    shot("G07", "learning-ai", "model-menu")
                    cancel()
                }
                for (title, state) in [("后台任务", "send"), ("读过的句子", "sentences")] where section(title) {
                    shot("G07", "learning-ai", state)
                }
            }
        }
    }

    /// Do not pan the list under a menu. The menu entries can be exposed as
    /// buttons, menu items or the label nested inside the menu item.
    private func chooseMenuEntry(_ title: String) -> Bool {
        let entry = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label == %@", title)).firstMatch
        guard wait(entry, "menu entry " + title, timeout: 3) else { return false }
        entry.tap()
        return true
    }

    func testLearningAIDialogs() {
        eachAppearance {
            learningAI()
            if !dark, needsShot("G08", "consent", "auto-quiz"), toggle(element("learning-auto-quiz"), "auto quiz") {
                if wait(button("同意并继续"), "auto quiz box") { shot("G08", "consent", "auto-quiz") }
                cancel()
            }
            if needsShot("G09", "clear-sentences"), tap(element("learning-clear-sentences"), "clear all") {
                if wait(text("清空读过的句子？"), "clear dialog") { shot("G09", "clear-sentences") }
                cancel()
            }
            if !dark {
                let books = element("learning-clear-book")
                if reveal(books, "clear by book") {
                    let title = "中日阅读练习"
                    let item = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", title)).firstMatch
                    books.coordinate(withNormalizedOffset: CGVector(dx: 0.14, dy: 0.5)).tap()
                    if wait(item, "book in menu", timeout: 4) {
                        shot("G09", "clear-sentences", "book-menu")
                        item.tap()
                        if wait(button("清空这本书"), "book dialog") { shot("G09", "clear-sentences", "book") }
                        cancel()
                    }
                }
                learningAI(pins: ["review.reminder.enabled": "YES"])
                if section("复习提醒") { shot("G07", "learning-ai", "reminder") }
            }
        }
    }

    func testBackupPage() {
        eachAppearance {
            open("backupSettingsLink")
            wait(button("立即备份"), "backup page")
            shot("G12", "backup")
            if !dark {
                for (title, state) in [("恢复", "restore"), ("当前文件夹中的备份", "list")] where needsShot("G12", "backup", state) && frameGroup(title) {
                    shot("G12", "backup", state)
                }
            }
            let cacheFrames = dark ? ["default", "confirm"] : ["default", "limit-menu", "confirm", "cleared"]
            if cacheFrames.contains(where: { needsShot("G10", "translation-cache", $0) }), section("翻译缓存") {
                shot("G10", "translation-cache")
                if !dark, tap(element("cache-limit"), "cache limit") {
                    shot("G10", "translation-cache", "limit-menu")
                    cancel()
                }
                if tap(element("cache-clear"), "cache clear") {
                    if wait(button("清理"), "cache dialog") {
                        shot("G10", "translation-cache", "confirm", darkToo: true)
                        if !dark {
                            button("清理").tap()
                            Thread.sleep(forTimeInterval: 0.8)
                            shot("G10", "translation-cache", "cleared")
                        }
                    }
                }
            }
            if !dark, needsShot("G12", "backup", "notes"), section("重要说明") { shot("G12", "backup", "notes") }
        }
    }

    func testBackupMoreOptions() {
        for (auto, prefix) in [("NO", "more"), ("YES", "auto-on")] {
            let remaining = [prefix + "-policy", prefix + "-scope", prefix + "-manual", prefix]
            guard remaining.contains(where: { needsShot("G12", "backup", $0) }) else { continue }
            open("backupSettingsLink", pins: ["backup.automatic.enabled": auto])
            if auto == "YES" { shot("G12", "backup", "auto-on") }
            if tap(button("更多备份选项"), "more options") {
                shot("G12", "backup", auto == "NO" ? "more" : "auto-on-more")
                for (title, state) in [("自动策略", "policy"), ("自动备份范围", "scope"), ("手动备份", "manual")]
                where needsShot("G12", "backup", "\(prefix)-\(state)") && frameGroup(title) {
                    shot("G12", "backup", "\(prefix)-\(state)")
                }
            }
        }
    }

    private func firstRow(pins: [String: String] = [:]) -> Bool {
        open("backupSettingsLink", pins: pins)
        return reveal(button("恢复"), "backup row")
    }

    private var rowMenu: XCUIElement {
        app.buttons.matching(NSPredicate(format: "identifier == %@ OR label == %@ OR label == %@",
                                         "ellipsis.circle", "更多", "More")).firstMatch
    }

    func testBackupRowsAndResults() {
        eachAppearance {
            if needsShot("G13", "backup-menu") || needsShot("G14", "delete-backup") || needsShot("G15", "restore-backup"), firstRow() {
                if tap(rowMenu, "row menu") {
                    shot("G13", "backup-menu")
                    if chooseMenuEntry("删除") {
                        if wait(text("删除这份备份？"), "delete dialog") { shot("G14", "delete-backup") }
                        cancel()
                    }
                }
                if tap(button("恢复"), "restore in row") {
                    if wait(button("开始恢复"), "restore dialog") { shot("G15", "restore-backup") }
                    cancel()
                }
            }
            for result in dark ? ["done"] : ["done", "failed"] {
                guard needsShot("G16", "backup-result", result == "done" ? "default" : "failed") else { continue }
                open("backupSettingsLink", environment: ["JERREADER_U6_BACKUP": result])
                if tap(button("立即备份"), "back up now"), wait(button("好"), "result box") {
                    shot("G16", "backup-result", result == "done" ? "default" : "failed")
                }
            }
        }
    }

    func testPrivacyAndPhotoScan() {
        let pins = ["photoScan.localModelFlatten": "YES", "photoScan.cloudAssistDisclosed": "NO"]
        eachAppearance {
            open("privacySettingsLink", pins: pins)
            wait(text("本机数据"), "privacy page")
            shot("G17", "privacy")
            if !dark, section("哪些功能会发送什么") { shot("G17", "privacy", "sends") }
            if reveal(element("photoScan.setting.cloudAssist"), "photo scan switches") {
                scroll()
                shot("G11", "photo-scan")
                if toggle(element("photoScan.setting.cloudAssist"), "cloud assist") {
                    if wait(button("打开"), "disclosure box") { shot("G11", "photo-scan", "confirm") }
                    cancel()
                }
            }
        }
    }

    /// The guide from top to bottom: one frame per section header, more where a section is longer than a screen.
    func testGuide() {
        let sections = [("快速开始", "quick-start"), ("学习怎么用", "learning"), ("如何导入", "import"),
                        ("如何阅读与翻译", "reading"), ("功能介绍", "features"), ("日文版式", "japanese"),
                        ("翻译 API 如何使用", "api"), ("AI 套餐", "plan"), ("备份与恢复", "backup"),
                        ("格式说明", "formats")]
        eachAppearance {
            if dark && !needsShot("G18", "guide") { return }
            open("guideSettingsLink")
            guard wait(text("快速开始"), "guide") else { return }
            shot("G18", "guide")
            if dark { return }

            // A fixed swipe can carry a heading from the lower half past the
            // navigation bar. Move relative to the visible heading instead.
            let height = app.frame.height
            var page = 1
            for (index, entry) in sections.enumerated() {
                var previousY: CGFloat?
                var reached = false
                for _ in 0 ..< 7 {
                    let heading = text(entry.0)
                    if heading.exists {
                        let y = heading.frame.midY / height
                        print("guide heading \(entry.1) y=\(y)")
                        if y > 0.105 && y < 0.88,
                           y < 0.39 || previousY.map({ abs($0 - y) < 0.015 }) == true {
                            reached = true
                            break
                        }
                        previousY = y
                        moveGuide(by: min(0.45, max(-0.28, y - 0.24)))
                    } else if let previousY, previousY < 0.95 {
                        // An overshot title can disappear from the lazy list.
                        moveGuide(by: -0.18)
                    } else {
                        moveGuide(by: 0.44)
                        if index > 0 {
                            page += 1
                            shot("G18", "guide", "\(sections[index - 1].1)-\(page)")
                        }
                    }
                }
                guard reached else {
                    miss(entry.0, "section not reached")
                    continue
                }
                page = 1
                shot("G18", "guide", entry.1)
                if entry.1 == "api" { openDisclosures() }
            }
        }
    }

    private func moveGuide(by delta: CGFloat) {
        let y: CGFloat = delta > 0 ? 0.74 : 0.30
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y - delta))
        start.press(forDuration: 0.05, thenDragTo: end, withVelocity: XCUIGestureVelocity(rawValue: 340),
                    thenHoldForDuration: 0.50)
    }

    /// The three ways to translate, folded until tapped.
    private func openDisclosures() {
        for (number, label) in ["方案一", "方案二", "方案三"].enumerated() {
            let state = "api-open-\(number + 1)"
            guard needsShot("G18", "guide", state) else { continue }
            let row = button(beginning: label)
            guard tap(row, label) else { continue }
            // The expanded row can scroll itself while it is laying out.
            // Measure the title again after settling, above the expanded text.
            Thread.sleep(forTimeInterval: 0.7)
            let height = app.frame.height
            for _ in 0 ..< 3 {
                let y = row.frame.minY / height
                print("guide \(state) title y=\(y)")
                if (0.13 ... 0.31).contains(y) && row.isHittable { break }
                moveGuide(by: min(0.4, max(-0.30, y - 0.19)))
            }
            if row.isHittable, (0.12 ... 0.45).contains(row.frame.minY / height) {
                shot("G18", "guide", state)
            } else {
                miss(state, "expanded title not visible")
            }
            if reveal(row, label) { row.tap() }
        }
    }
}
