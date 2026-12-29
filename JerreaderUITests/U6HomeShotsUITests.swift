import UIKit
import XCTest

/// 3.0.0 U6 page-by-page screenshots: 首页、书架、导入、编辑、搜索 (H) and 截图成册、拍照扫描 (S).
/// Android's twin is androidTest parity/U6HomeShotsTest.kt: the same ids, short names and states.
@MainActor
final class U6HomeShotsUITests: U6ShotsCase {

    // MARK: Shelf

    func testHome() {
        eachAppearance {
            launch()
            guard wait(element("home-title"), "home") else { return }
            shot("H00", "home")
            if tap(spine(3), "月灯りの小径") {
                Thread.sleep(forTimeInterval: 1)
                shot("H00", "home", "selected")
            }
        }
    }

    func testHomeMenus() {
        eachAppearance {
            launch()
            if tap(button("书架更多操作"), "首页更多"), wait(button(beginning: "批量整理小说"), "首页更多菜单") {
                shot("H01", "home-menu")
                cancel()
            }
            if reveal(spine(3), "月灯りの小径") {
                spine(3).press(forDuration: 1.2)
                if wait(button("开始阅读"), "长按菜单") {
                    shot("H02", "long-press-menu")
                    cancel()
                }
            }
            if wait(element("home-quote"), "桌面的书") {
                element("home-quote").coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).press(forDuration: 1.2)
                if wait(button("开始阅读"), "桌面长按菜单") {
                    shot("H02", "long-press-menu", "desk")
                    cancel()
                }
            }
        }
    }

    private func verifyDeletionNotice() {
        let notice = app.staticTexts.matching(NSPredicate(
            format: "label CONTAINS %@ AND label CONTAINS %@ AND label CONTAINS %@",
            "阅读进度、书签和划线笔记", "备份与恢复", "备份书籍和阅读记录"
        )).firstMatch
        XCTAssertTrue(notice.waitForExistence(timeout: 4), "Explain consequences before deleting a book")
    }

    func testShelfAndDeskCancel() {
        launch()
        for (target, state) in [(spine(3), "shelf"), (element("home-quote"), "desk")] {
            guard reveal(target, state) else { continue }
            target.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).press(forDuration: 1.2)
            guard tap(button("删除"), state + " 删除"),
                  wait(button("删除本地副本"), state + " 删除确认") else { continue }
            verifyDeletionNotice()
            attachFrame("H04", "delete-confirm", state)
            cancel()
            XCTAssertTrue(button("删除本地副本").waitForNonExistence(timeout: 3))
            XCTAssertTrue(target.waitForExistence(timeout: 3))
        }
    }

    func testToastAboveKeyboard() {
        launch(environment: ["JERREADER_U6_HOLD": "toast"])
        guard openAll("全部小说"),
              tap(button("汉字与阅读 讲义的更多操作"), "PDF 更多"),
              tap(button("编辑书籍信息"), "编辑书籍信息"),
              toggle(app.switches["按漫画阅读"].firstMatch, "按漫画阅读"),
              tap(button("保存"), "保存") else { return }
        let toast = element("library-toast")
        let search = app.searchFields.firstMatch
        guard wait(toast, "全部页提示条") else { return }
        // The navigation bar can collapse its search field after editing a lower row.
        if !search.exists || !search.isHittable { scroll(down: false, distance: 0.38) }
        guard wait(search, "搜索框") else { return }
        search.tap()
        let keyboard = app.keyboards.firstMatch
        guard wait(keyboard, "搜索键盘"), wait(toast, "键盘上方的提示条") else { return }
        Thread.sleep(forTimeInterval: 0.4)
        attachFrame("H21", "toast", "keyboard")
        XCTAssertLessThanOrEqual(toast.frame.maxY, keyboard.frame.minY)
    }

    func testCardMenusAndDelete() {
        eachAppearance {
            launch()
            guard openAll("全部小说") else { return }
            let card = button("月灯りの小径，作者 北川 澄")
            let more = button("月灯りの小径的更多操作")
            if reveal(card, "月灯りの小径 封面") {
                card.press(forDuration: 1.2)
                if wait(button("删除"), "长按封面菜单") {
                    shot("H03", "card-menu")
                    cancel()
                }
            }
            if tap(more, "⋯"), wait(button("删除"), "⋯ 菜单") {
                shot("H03", "card-menu", "more")
                button("删除").tap()
                if wait(button("删除本地副本"), "删除确认") {
                    verifyDeletionNotice()
                    shot("H04", "delete-confirm")
                    cancel()
                }
            }
            if tap(more, "⋯"), tap(button("删除"), "删除"), tap(button("删除本地副本"), "删除本地副本") {
                Thread.sleep(forTimeInterval: 1.5)
                shot("H18", "book-change-notice")
            }
        }
    }

    func testAllPageMenus() {
        eachAppearance {
            if needsShot("H05", "all-menu") || needsShot("H06", "sort-menu") {
                launch()
                if openAll("全部小说") {
                    if needsShot("H05", "all-menu"), tap(button("书架更多操作"), "全部页更多"),
                       wait(button(beginning: "批量整理"), "全部页菜单") {
                        shot("H05", "all-menu")
                        // The button at 50%, 7% belongs to the open menu on a 430 pt phone.
                        app.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.62)).tap()
                        Thread.sleep(forTimeInterval: 0.6)
                    }
                    if needsShot("H06", "sort-menu"), tap(button("排序方式"), "排序胶囊"),
                       wait(button("书名"), "排序菜单") {
                        shot("H06", "sort-menu")
                    }
                }
            }
            if !dark && needsShot("H05", "all-menu", "comics") {
                launch()
                if openAll("全部漫画"), tap(button("书架更多操作"), "漫画全部页更多"),
                   wait(button(beginning: "批量整理"), "漫画全部页菜单") {
                    shot("H05", "all-menu", "comics")
                }
            }
        }
    }

    func testAllPageSearch() {
        eachAppearance {
            launch()
            guard openAll("全部小说") else { return }
            let field = app.searchFields.firstMatch
            if !field.waitForExistence(timeout: 3) { scroll(down: false, distance: 0.3) }
            guard wait(field, "搜索框") else { return }
            shot("H07", "all-search")
            field.tap()
            shot("H07", "all-search", "keyboard")
            field.typeText("雨")
            shot("H07", "all-search", "results")
            field.typeText(XCUIKeyboardKey.delete.rawValue + "龘龘")
            shot("H07", "all-search", "empty")
        }
    }

    func testDockSearch() {
        eachAppearance {
            launch()
            guard tap(element("dock-搜索"), "底栏搜索") else { return }
            let field = element("home-search")
            guard wait(field, "搜索面板") else { return }
            shot("H08", "dock-search")
            field.tap()
            field.typeText("雨")
            shot("H08", "dock-search", "results", darkToo: true)
            field.typeText(XCUIKeyboardKey.delete.rawValue + "龘龘")
            shot("H08", "dock-search", "empty")
        }
    }

    func testEmptyLibrary() {
        let seed = emptySeed()
        eachAppearance {
            launch(environment: ["JERREADER_U6_SEED": seed])
            guard wait(button("导入书籍"), "空书架") else { return }
            shot("H09", "empty-library")
            if tap(element("library-restore-backup"), "从备份恢复") {
                // The panel asks the system for a folder by itself; that picker is not one of our pages.
                let close = button("取消")
                if close.waitForExistence(timeout: 6) { close.tap() }
                Thread.sleep(forTimeInterval: 1)
                shot("H09", "empty-library", "restore")
            }
        }
    }

    // MARK: Import

    func testImportSheet() {
        eachAppearance {
            // The sheet's 小说｜漫画 switch is the remembered section itself, so it is not held by a pin here.
            launch(pins: ["library.directoryMode": "NO"])
            let comicsLeft = !button("导入电子书").waitForExistence(timeout: 5)
            guard tap(button(comicsLeft ? "导入漫画文件" : "导入电子书"), "+"),
                  !comicsLeft || tap(segment("小说"), "小说 分段"),
                  wait(button("只选 支持的全部格式"), "导入面板") else { return }
            shot("H10", "import")
            if tap(segment("漫画"), "漫画 分段") {
                shot("H10", "import", "comics")
                if tap(element("import.photoScan"), "拍照扫描") { shot("H10", "import", "photo-scan") }
                if tap(button("只选 截图或图片"), "截图或图片") { shot("H10", "import", "screenshots") }
                tap(segment("小说"), "小说 分段")
            }
            if tap(button("只看指定格式"), "只看指定格式") {
                shot("H10", "import", "folder-mode")
                tap(button("系统文件"), "系统文件")
            }
            scroll()
            scroll()
            shot("H10a", "import-platform")
        }
    }

    func testImportWrongFile() {
        eachAppearance {
            launch(["--jerreader-import-wrong-pick-ui-test"], pins: novels)
            guard tap(button("导入电子书"), "+"), tap(button("只选 PDF 文件"), "只选 PDF") else { return }
            if wait(element("import-pick-problem"), "选错格式的提示") { shot("H10b", "import-wrong-file") }
        }
    }

    func testFolderBrowser() {
        guard let root = makeFolder() else { return }
        let granted = onNovels(folderPins(root))
        let expired = onNovels(["library.directoryMode": "YES", "library.authorizedDirectory": "<data>AAAA</data>"])
        eachAppearance {
            launch(pins: granted)
            if openBrowser("导入电子书"), wait(button(beginning: "01 雨上"), "文件列表") {
                shot("H11", "folder")
                if !dark {
                    captureSubfolders()
                }
            }
            guard needsShot("H11", "folder", "expired") else { return }
            launch(pins: expired)
            if openBrowser("导入电子书"), wait(text("原文件夹授权已失效，请重新选择文件夹。"), "授权失效") {
                shot("H11", "folder", "expired", darkToo: true)
            }
        }
    }

    private func captureSubfolders() {
        let deep = app.switches["包含子文件夹"].firstMatch
        if toggle(deep, "包含子文件夹"), wait(button("8 子文件夹/夜の手紙.txt"), "含子文件夹的列表") {
            shot("H11", "folder", "subfolders")
            toggle(deep, "包含子文件夹")
        }
        if tap(button("8 子文件夹"), "子文件夹"), wait(button("上一级"), "子文件夹页") {
            shot("H11", "folder", "subfolder")
            tap(button("上一级"), "上一级")
        }
        if tap(button("9 空文件夹"), "空文件夹"), wait(text("这里没有所选格式的文件"), "空文件夹页") {
            shot("H11", "folder", "empty")
        }
    }

    func testImporting() {
        guard let root = makeFolder() else { return }
        let granted = onNovels(folderPins(root))
        eachAppearance {
            guard needsShot("H12", "importing") else { return }
            launch(pins: granted, environment: ["JERREADER_U6_HOLD": "import"])
            guard openBrowser("导入电子书"), tap(button("05 长文章.txt"), "长文章") else { return }
            let overlay = app.descendants(matching: .any)
                .matching(NSPredicate(format: "label BEGINSWITH %@", "正在导入书籍")).firstMatch
            if wait(overlay, "导入中遮罩", timeout: 15) { snap("H12", "importing") }
            _ = button("好").waitForExistence(timeout: 90)
        }
    }

    func testBatchImport() {
        eachAppearance {
            launch(["--jerreader-import-batch-ui-test"], pins: novels)
            guard tap(button("导入电子书"), "+"), tap(button(beginning: "选择文档"), "选择文档") else { return }
            if wait(text("导入完成"), "多本导入结果", timeout: 60) { shot("H13", "batch-result") }
        }
    }

    func testImportResults() {
        guard let root = makeFolder() else { return }
        let granted = onNovels(folderPins(root))
        eachAppearance {
            launch(pins: granted)
            if openBrowser("导入电子书"), tap(button(beginning: "01 雨上"), "文字 EPUB"),
               wait(text("导入成功"), "导入成功", timeout: 40) {
                shot("H14", "import-success")
            }
            guard needsShot("H15", "import-failure") else { return }
            launch(pins: granted)
            if openBrowser("导入电子书"), tap(button("02 坏文件.epub"), "坏文件"),
               wait(text("无法导入文档"), "导入失败", timeout: 40) {
                shot("H15", "import-failure")
            }
        }
    }

    func testComicRefusal() {
        guard let root = makeFolder() else { return }
        var granted = folderPins(root)
        granted["library.shelfKind"] = "comics"
        eachAppearance {
            launch(pins: granted)
            guard openAll("全部漫画"), openBrowser("导入漫画文件"), tap(button(beginning: "01 雨上"), "文字 EPUB") else { return }
            if wait(button("用原版打开"), "无法按漫画导入", timeout: 20) { shot("H16", "comic-refused") }
        }
    }

    /// A legacy conversion kept the first two pictures. Use the original three-page EPUB for preview.
    func testRegenerateConfirm() {
        guard let root = makeFolder() else { return }
        let granted = folderPins(root)
        eachAppearance {
            launch(pins: granted, environment: ["JERREADER_U6_DOCUMENT": "comic"])
            let book = spine(99)
            guard reveal(book, "夏の画帖") else { return }
            book.press(forDuration: 1.2)
            guard tap(button("从原 EPUB 重新生成"), "从原 EPUB 重新生成") else { return }
            if wait(button("重新生成"), "重新生成确认", timeout: 20) {
                shot("H17", "regenerate-confirm")
                cancel()
            }
        }
    }

    // MARK: Editing

    func testEditBook() {
        eachAppearance {
            let needsDetails = needsShot("H19", "edit-book")
            let needsBottom = !dark && needsShot("H19", "edit-book", "bottom")
            let needsKeyboard = !dark && needsShot("H19", "edit-book", "keyboard")
            let needsPDF = !dark && needsShot("H19", "edit-book", "pdf")
            let needsToast = needsShot("H21", "toast")
            guard needsDetails || needsBottom || needsKeyboard || needsPDF || needsToast else { return }
            launch(environment: ["JERREADER_U6_HOLD": "toast"])
            if needsDetails || needsBottom, openEditor(3) {
                shot("H19", "edit-book")
                if needsBottom {
                    scroll()
                    scroll()
                    shot("H19", "edit-book", "bottom")
                }
                tap(button("取消"), "取消")
            }
            if needsKeyboard, openEditor(3) {
                let title = app.bookTitleEditor(displaying: "月灯りの小径")
                if wait(title, "书名输入框") {
                    title.tap()
                    wait(app.keyboards.firstMatch, "书名键盘")
                    shot("H19", "edit-book", "keyboard")
                }
                tap(button("取消"), "取消")
            }
            if needsPDF || needsToast, openEditor(6) {
                shot("H19", "edit-book", "pdf")
                if toggle(app.switches["按漫画阅读"].firstMatch, "按漫画阅读"), tap(button("保存"), "保存"),
                   wait(element("library-toast"), "提示条") {
                    snap("H21", "toast")
                }
            }
        }
    }

    func testBatchEdit() {
        eachAppearance {
            launch()
            guard tap(button("书架更多操作"), "首页更多"), tap(button(beginning: "批量整理小说"), "批量整理小说"),
                  wait(button("全选"), "批量整理页") else { return }
            shot("H20", "batch-edit")
            if tap(button("全选"), "全选") { shot("H20", "batch-edit", "selected") }
            if toggle(app.switches["修改文件夹"].firstMatch, "修改文件夹"),
               toggle(app.switches["追加标签"].firstMatch, "追加标签") {
                shot("H20", "batch-edit", "fields")
                let field = app.textFields["新文件夹；留空可移出文件夹"].firstMatch
                if wait(field, "新文件夹输入框") {
                    field.tap()
                    let keyboard = app.keyboards.firstMatch
                    if wait(keyboard, "批量整理键盘") {
                        shot("H20", "batch-edit", "keyboard")
                        XCTAssertTrue(field.isHittable)
                        XCTAssertLessThanOrEqual(field.frame.maxY, keyboard.frame.minY)
                    }
                }
            }
        }
    }

    func testBatchSheetThemes() {
        for (theme, state) in [("wisteria", "wisteria"), ("graphite", "concrete")] {
            launch(pins: ["appearance.theme-color": theme])
            guard tap(button("书架更多操作"), "首页更多"),
                  tap(button(beginning: "批量整理小说"), "批量整理小说"),
                  wait(button("全选"), "批量整理页") else { continue }
            shot("H20", "batch-edit", state)
        }
    }

    func testBatchListOfFiveHundredBooks() {
        launch(environment: ["JERREADER_U6_BATCH_500": "1"])
        guard tap(button("书架更多操作"), "首页更多"),
              tap(button(beginning: "批量整理小说"), "批量整理小说"),
              wait(button("全选"), "批量整理页"), tap(button("全选"), "全选"),
              wait(text("已选择 500 本"), "批量整理共 500 本") else { return }
        let list = app.collectionViews.firstMatch
        guard wait(list, "批量整理列表") else { return }
        let options = XCTMeasureOptions()
        options.iterationCount = 2
        measure(metrics: [XCTOSSignpostMetric.scrollingAndDecelerationMetric], options: options) {
            list.swipeUp(velocity: .fast)
        }
        Thread.sleep(forTimeInterval: 0.8)
        XCTAssertFalse(text("已选择 500 本").exists && text("已选择 500 本").isHittable)
        attachFrame("H20", "batch-edit", "scroll-500")
        list.swipeDown(velocity: .fast)
        XCTAssertTrue(app.navigationBars["批量整理"].exists)
    }

    // MARK: 拍照扫描

    func testPhotoReview() {
        guard let photos = makePhotos(broken: false) else { return }
        eachAppearance {
            guard openReview(photos) else { return }
            shot("S08", "photo-review")
            if needsShot("S07", "add-photos"), tap(app.buttons["photoScan.addMore"].firstMatch, "添加照片"), wait(button(beginning: "从相册选择"), "添加照片面板") {
                shot("S07", "add-photos")
                cancel()
            }
            if needsShot("S09", "discard-photos"), tap(app.buttons["photoScan.back"].firstMatch, "返回"), wait(button("放弃"), "放弃这批照片") {
                shot("S09", "discard-photos")
                tap(button("继续编辑"), "继续编辑")
            }
        }
    }

    func testPhotoReviewStates() {
        guard let photos = makePhotos(broken: true) else { return }
        eachAppearance {
            let preview = !dark && needsShot("S08", "photo-review", "preview")
            launch(environment: ["JERREADER_PHOTO_IMPORT_DIR": photos.path, "JERREADER_U6_HOLD": preview ? "preview" : ""])
            if preview, wait(element("photoScan.preview"), "原图预览", timeout: 12) { snap("S08", "photo-review", "preview") }
            guard waitForPhotos() else { return }
            if wait(element("photoScan.notice"), "跳过图片的提示") {
                shot("S08", "photo-review", "skipped", darkToo: true)
            }
            guard !dark && needsShot("S08", "photo-review", "empty") else { return }
            for _ in 0..<3 {
                guard tap(app.buttons["photoScan.delete.1"].firstMatch, "删除") else { break }
                Thread.sleep(forTimeInterval: 0.8)
            }
            if wait(text("还没有照片"), "空校对页") { shot("S08", "photo-review", "empty") }
        }
    }

    func testNarrowFramePresetOrder() {
        XCUIDevice.shared.appearance = .light
        guard let photos = makePhotos(broken: false, count: 1),
              openReview(photos, ["--jerreader-frame-narrow"]) else { return }
        let crop = app.buttons["photoScan.frame.1"].firstMatch
        guard reveal(crop, "调整边框"), crop.isEnabled else { XCTFail("调框不可用"); return }
        crop.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        // The full-resolution photo is decoded off the main thread, as in PhotoScanUITests.
        func command(_ id: String, _ label: String) -> XCUIElement {
            app.descendants(matching: .any).matching(
                NSPredicate(format: "identifier == %@ OR label == %@", id, label)
            ).firstMatch
        }
        guard wait(element("library-photo-frame"), "调整边框页", timeout: 30),
              tap(command("photoFrame.presets", "调框"), "调框"),
              wait(command("photoFrame.full", "整张"), "整张"),
              wait(command("photoFrame.auto", "自动"), "自动") else { return }
        let automatic = command("photoFrame.auto", "自动")
        let full = command("photoFrame.full", "整张")
        XCTAssertLessThan(automatic.frame.midY, full.frame.midY, "调框菜单必须按底栏的顺序显示自动、整张")
        shot("S10", "frame-editor", "menu")
    }

    func testPhotoFrame() {
        guard let photos = makePhotos(broken: false) else { return }
        if needsShot("S10", "frame-editor", "menu") && !needsShot("S10", "frame-editor") {
            // At the default size ViewThatFits displays both controls inline.
            // Check its menu fallback at the largest size the bar supports.
            XCUIDevice.shared.appearance = .light
            guard openReview(photos, ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"]),
                  tap(app.buttons["photoScan.frame.1"].firstMatch, "调整边框"),
                  wait(element("library-photo-frame"), "调整边框页") else { return }
            let presets = element("photoFrame.presets")
            if presets.exists, tap(presets, "调框") {
                shot("S10", "frame-editor", "menu")
            } else if wait(element("photoFrame.auto"), "自动"), wait(element("photoFrame.full"), "整张") {
                shot("S10", "frame-editor", "inline-large")
            }
            return
        }
        eachAppearance {
            if openReview(photos), tap(app.buttons["photoScan.frame.1"].firstMatch, "调整边框"),
               wait(element("library-photo-frame"), "调整边框页") {
                shot("S10", "frame-editor")
                let presets = element("photoFrame.presets")
                if presets.exists, tap(presets, "调框") {
                    shot("S10", "frame-editor", "menu")
                    cancel()
                }
            }
            if !dark, needsShot("S10", "frame-editor", "dragging"),
               openReview(photos, ["--jerreader-photo-frame-magnifier"]), tap(app.buttons["photoScan.frame.1"].firstMatch, "调整边框"),
               wait(element("photoFrame.magnifier"), "放大镜") {
                shot("S10", "frame-editor", "dragging")
            }
        }
    }

    // MARK: 截图成册

    func testConfirmAndEdit() {
        guard let photos = makePhotos(broken: false) else { return }
        eachAppearance {
            guard openReview(photos, ["--jerreader-u6-hold-writing"]), tap(app.buttons["photoScan.continue"].firstMatch, "继续") else { return }
            let confirm = app.buttons["screenshot-import-confirm"].firstMatch
            guard wait(confirm, "确认页", timeout: 30) else { return }
            Thread.sleep(forTimeInterval: 2)
            shot("S03", "confirm-pages")
            if tap(element("picture-editor"), "编辑页面"), wait(element("page-controls"), "编辑页面控件", timeout: 30) {
                Thread.sleep(forTimeInterval: 2)
                shot("S06", "page-editor")
                scroll(distance: 0.3)
                shot("S06", "page-editor", "bottom")
                tapFront("取消")
            }
            scroll()
            shot("S03", "confirm-pages", "bottom")
            guard tap(confirm, "生成") else { return }
            // Three pages are written in a moment: the card may be gone before the frame is taken.
            if text("正在生成漫画").waitForExistence(timeout: 3) { snap("S02", "working") }
            else { miss("S02 生成中", "finished before it could be taken") }
        }
    }

    /// 放到哪里 is asked only when a screenshot comic is on the shelf already: the drawn one of the debug hook.
    func testTargetChoice() {
        guard let photos = makePhotos(broken: false) else { return }
        eachAppearance {
            launch(["--jerreader-screenshot-comic-ui-test"], environment: ["JERREADER_PHOTO_IMPORT_DIR": photos.path])
            guard waitForPhotos(), tap(app.buttons["photoScan.continue"].firstMatch, "继续") else { return }
            if wait(element("放到哪里"), "放到哪里", timeout: 20) { shot("S01", "choose-target") }
        }
    }

    /// The file picker returns a synthetic corrupt PNG. The real importer must reject it.
    func testReadFailure() {
        guard let root = makeFolder() else { return }
        eachAppearance {
            launch(pins: ["library.directoryMode": "NO", "jerreader.u6FixtureFolder": root.path],
                   environment: ["JERREADER_U6_DOCUMENT": "broken"])
            guard openAll("全部漫画"), tap(button("导入漫画文件"), "+"),
                  tap(button("只选 截图或图片"), "截图或图片"),
                  tap(element("screenshot-source-files"), "从文件选择图片") else { return }
            if wait(button("好"), "读取失败页", timeout: 40) { shot("S04", "read-failed") }
        }
    }

    // MARK: Helpers

    /// For the walks that start at the home "+" and never leave 小说: the section and the system picker, held.
    private var novels: [String: String] { ["library.shelfKind": "books", "library.directoryMode": "NO"] }

    /// The section held at 小说 on top of other pins. Not for a walk that opens 漫画.
    private func onNovels(_ pins: [String: String]) -> [String: String] {
        pins.merging(["library.shelfKind": "books"]) { _, new in new }
    }

    private func spine(_ number: Int) -> XCUIElement {
        element(String(format: "home-book-00000000-0000-4000-8000-%012d", number))
    }

    /// The topmost of several buttons with one label: a sheet leaves the ones underneath in the tree.
    private func tapFront(_ label: String) {
        let found = app.buttons.matching(NSPredicate(format: "label == %@", label)).allElementsBoundByIndex
        if let front = found.last(where: { $0.isHittable }) { front.tap() }
        else { miss(label, "not reachable") }
    }

    private func segment(_ label: String) -> XCUIElement {
        app.segmentedControls.buttons[label].firstMatch
    }

    private func openAll(_ row: String) -> Bool {
        guard tap(element(row), row) else { return false }
        return wait(button("排序方式"), row + " 页")
    }

    /// 编辑书籍信息 from the home shelf's long press menu.
    private func openEditor(_ number: Int) -> Bool {
        guard reveal(spine(number), "书脊 \(number)") else { return false }
        spine(number).press(forDuration: 1.2)
        guard tap(button("编辑书籍信息"), "编辑书籍信息") else { return false }
        return wait(button("保存"), "管理书籍")
    }

    /// The + of the page on show, then 浏览文件夹.
    private func openBrowser(_ add: String) -> Bool {
        guard tap(button(add), add), tap(button(beginning: "浏览文件夹"), "浏览文件夹") else { return false }
        return wait(app.navigationBars["只看指定格式"], "文件夹页")
    }

    /// A still frame without the base's pause, for what is on screen only for a moment.
    private func snap(_ id: String, _ name: String, _ state: String = "default") {
        if dark && state != "default" { return }
        guard needsShot(id, name, state) else { return }
        attachFrame(id, name, state)
    }

    private static func shared(_ name: String) -> URL {
        URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("shared/parity/" + name)
    }

    private func fixture(_ name: String) -> Data {
        do { return try Data(contentsOf: Self.shared("u6-home/" + name)) }
        catch { XCTFail("u6-home/\(name): \(error)"); return Data() }
    }

    /// The seed with no book and nothing that belongs to one.
    private func emptySeed() -> String {
        do {
            let data = try Data(contentsOf: Self.shared("u6-shots-seed.json"))
            var seed = try JSONSerialization.jsonObject(with: data) as? [String: Any] ?? [:]
            for key in ["books", "readingDays", "words", "encounters", "sentences", "grammar", "bookmarks",
                        "annotations", "readSentences"] {
                seed[key] = [Any]()
            }
            return String(decoding: try JSONSerialization.data(withJSONObject: seed), as: UTF8.self)
        } catch {
            XCTFail("u6-shots-seed.json: \(error)")
            return ""
        }
    }

    // MARK: Folder

    /// The folder 只看指定格式 lists, the same names Android serves.
    private func makeFolder() -> URL? {
        let base = FileManager.default.temporaryDirectory.appendingPathComponent("u6-home-\(UUID().uuidString)")
        let root = base.appendingPathComponent("root")
        let long = String(repeating: "雨がやんで、町の灯りが一つずつともった。\n", count: 60_000)
        let files: [(String, Data)] = [
            ("01 雨上がりの駅.epub", fixture("text.epub")),
            ("02 坏文件.epub", fixture("broken.epub")),
            ("03 讲义.pdf", Data("%PDF-1.4\n%%EOF\n".utf8)),
            ("04 笔记.txt", Data("雨がやんだ。\n駅を出た。\n".utf8)),
            ("05 长文章.txt", Data(long.utf8)),
            ("06 夏の画帖.epub", fixture("comic.epub")),
            ("8 子文件夹/夜の手紙.txt", Data("夜の手紙を書いた。\n".utf8)),
        ]
        do {
            let manager = FileManager.default
            try manager.createDirectory(at: root.appendingPathComponent("8 子文件夹"), withIntermediateDirectories: true)
            try manager.createDirectory(at: root.appendingPathComponent("9 空文件夹"), withIntermediateDirectories: true)
            try fixture("legacy.cbz").write(to: base.appendingPathComponent("legacy.cbz"))
            try Data("not a picture".utf8).write(to: base.appendingPathComponent("u6-broken.png"))
            for (name, data) in files { try data.write(to: root.appendingPathComponent(name)) }
        } catch {
            XCTFail("folder fixture: \(error)")
            return nil
        }
        addTeardownBlock { try? FileManager.default.removeItem(at: base) }
        return root
    }

    /// The remembered folder, as the app keeps it after the system picker.
    private func folderPins(_ root: URL) -> [String: String] {
        ["library.directoryMode": "YES", "jerreader.u6FixtureFolder": root.path]
    }

    // MARK: Photos

    /// The pictures Android draws too: a printed page lying a little askew on a dark desk, photo-001.jpg to 003,
    /// and with `broken` a fourth that cannot be read.
    private func makePhotos(broken: Bool, count: Int = 3) -> URL? {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("u6-photos-\(UUID().uuidString)")
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let size = CGSize(width: 1_600, height: 1_200)
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            for index in 0..<count {
                let data = UIGraphicsImageRenderer(size: size, format: format)
                    .jpegData(withCompressionQuality: 0.92) { context in
                        let cg = context.cgContext
                        cg.setFillColor(UIColor(red: 54 / 255, green: 40 / 255, blue: 32 / 255, alpha: 1).cgColor)
                        cg.fill(CGRect(origin: .zero, size: size))
                        cg.translateBy(x: 800, y: 600)
                        cg.rotate(by: CGFloat(index * 3 - 4) * .pi / 180)
                        cg.scaleBy(x: 0.85, y: 0.85)
                        cg.translateBy(x: -450, y: -600)
                        cg.setFillColor(UIColor(red: 248 / 255, green: 246 / 255, blue: 238 / 255, alpha: 1).cgColor)
                        cg.fill(CGRect(x: 0, y: 0, width: 900, height: 1_200))
                        let ink: [NSAttributedString.Key: Any] = [
                            .font: UIFont.systemFont(ofSize: 46),
                            .foregroundColor: UIColor(red: 25 / 255, green: 25 / 255, blue: 28 / 255, alpha: 1),
                        ]
                        for row in 0..<8 {
                            ("\(index + 1)．吾輩は猫である。名前はまだ無い。" as NSString)
                                .draw(at: CGPoint(x: 60, y: 96 + CGFloat(row) * 110), withAttributes: ink)
                        }
                    }
                try data.write(to: folder.appendingPathComponent(String(format: "photo-%03d.jpg", index + 1)))
            }
            if broken { try Data("not a picture".utf8).write(to: folder.appendingPathComponent("photo-004.jpg")) }
        } catch {
            XCTFail("photo fixture: \(error)")
            return nil
        }
        addTeardownBlock { try? FileManager.default.removeItem(at: folder) }
        return folder
    }

    private func openReview(_ photos: URL, _ arguments: [String] = []) -> Bool {
        launch(arguments, environment: ["JERREADER_PHOTO_IMPORT_DIR": photos.path])
        return waitForPhotos()
    }

    /// 继续 is enabled once every photo is made into a page.
    @discardableResult
    private func waitForPhotos() -> Bool {
        guard wait(element("library-photo-review"), "校对照片", timeout: 30) else { return false }
        let next = app.buttons["photoScan.continue"].firstMatch
        let progress = element("photoScan.progress")
        let end = Date().addingTimeInterval(90)
        while Date() < end {
            if next.exists && next.isEnabled && !progress.exists {
                Thread.sleep(forTimeInterval: 0.8)
                return true
            }
            Thread.sleep(forTimeInterval: 0.8)
        }
        guard next.exists && next.isEnabled && !progress.exists else {
            miss("校对照片", "photos not ready")
            return false
        }
        Thread.sleep(forTimeInterval: 1)
        return true
    }
}
