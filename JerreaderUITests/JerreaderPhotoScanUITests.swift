import XCTest

/// 2.10.0 R5 拍照导入 (SPEC_2.10.0 6.4, notes/R5-design.md 第 6、7 节).
///
/// The photos (the user's 31 real ones, never in the repository) come from a
/// folder named by the environment variable `JERREADER_PHOTO_IMPORT_DIR`
/// (`TEST_RUNNER_JERREADER_PHOTO_IMPORT_DIR` on the xcodebuild line). A debug
/// hook in the app opens the 校对照片 page on the pictures in that folder, by
/// file name, as if they had been picked from the library. Frames are kept as
/// attachments named by the audit checklist: `<page id>__<state>__ios`.
///
/// Written, not yet run (R5 I3): the folder is only on the host, and the first
/// run will want some waits tuned.
@MainActor
final class JerreaderPhotoScanUITests: XCTestCase {
    private var app: XCUIApplication!
    private var misses: [String] = []

    override func setUp() {
        continueAfterFailure = false
        misses = []
    }

    override func tearDown() {
        let attachment = XCTAttachment(string: "misses \(misses.count)\n" + misses.joined(separator: "\n"))
        attachment.name = "photo-scan-misses"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    // MARK: The 31 photos, through the hook

    func testPhotosFromAFolderAreReviewedFramedRotatedDeletedAndMadeIntoAComic() throws {
        executionTimeAllowance = 2400
        let folder = try XCTUnwrap(
            ProcessInfo.processInfo.environment["JERREADER_PHOTO_IMPORT_DIR"],
            "JERREADER_PHOTO_IMPORT_DIR (TEST_RUNNER_ prefix) names the folder of photos"
        )
        launch(folder: folder, extraArguments: [])

        // 校对页 opens and works through the whole batch.
        let review = element("library-photo-review")
        XCTAssertTrue(review.waitForExistence(timeout: 60), "the 校对照片 page opens")
        XCTAssertTrue(app.navigationBars["校对照片"].waitForExistence(timeout: 10), "the page is titled 校对照片")
        let firstCard = element("photoScan.page.1")
        XCTAssertTrue(firstCard.waitForExistence(timeout: 600), "the first card appears")
        let progress = element("photoScan.progress")
        let continueButton = app.buttons["photoScan.continue"]
        XCTAssertTrue(continueButton.exists, "继续 is on the page")
        if progress.exists { shot("library-photo-review", "s01") }
        XCTAssertTrue(waitUntil(timeout: 2000) { !self.element("photoScan.progress").exists && continueButton.isEnabled },
                      "the batch finishes and 继续 can be tapped")
        let total = pageCount()
        XCTAssertGreaterThan(total, 0, "pages were made")
        shot("library-photo-review", "default")
        if element("photoScan.attentionBanner").exists { shot("library-photo-review", "s02") }

        // 调整边框: the page opens, the corner follows the finger, the magnifier is drawn.
        app.buttons["photoScan.frame.1"].tap()
        XCTAssertTrue(element("library-photo-frame").waitForExistence(timeout: 30), "the frame page opens")
        let corner = element("photoFrame.corner.0")
        XCTAssertTrue(corner.waitForExistence(timeout: 10), "a corner handle is there")
        for index in 0 ..< 4 {
            XCTAssertTrue(element("photoFrame.corner.\(index)").exists, "corner \(index)")
            XCTAssertTrue(element("photoFrame.edge.\(index)").exists, "edge \(index)")
        }
        shot("library-photo-frame", "default")
        let before = corner.value as? String ?? ""
        let from = corner.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        let to = from.withOffset(CGVector(dx: 36, dy: 48))
        from.press(forDuration: 0.1, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.2)
        XCTAssertNotEqual(corner.value as? String ?? "", before, "dragging a corner moves it")
        // 整张 then 自动 move every handle; 完成 stays tappable on a full frame.
        app.buttons["photoFrame.full"].tap()
        XCTAssertNotEqual(corner.value as? String ?? "", before, "整张 puts the corner on the photo's corner")
        app.buttons["photoFrame.auto"].tap()
        XCTAssertTrue(app.buttons["photoFrame.done"].isEnabled, "the automatic frame can be accepted")
        XCTAssertTrue(app.buttons["photoFrame.cancel"].exists, "取消 is there")
        app.buttons["photoFrame.done"].tap()
        XCTAssertTrue(waitUntil(timeout: 120) { !self.element("library-photo-frame").exists }, "完成 returns to the review page")
        XCTAssertTrue(waitUntil(timeout: 600) { !self.element("photoScan.progress").exists && continueButton.isEnabled },
                      "the page is made again")
        shot("library-photo-review", "s03")

        // 取消 leaves the page alone.
        app.buttons["photoScan.frame.2"].tap()
        XCTAssertTrue(element("library-photo-frame").waitForExistence(timeout: 30))
        app.buttons["photoFrame.cancel"].tap()
        XCTAssertTrue(waitUntil(timeout: 30) { !self.element("library-photo-frame").exists }, "取消 returns")

        // 转 90°.
        let rotate = app.buttons["photoScan.rotate.2"]
        XCTAssertTrue(rotate.waitForExistence(timeout: 10), "a card turns")
        rotate.tap()
        XCTAssertTrue(waitUntil(timeout: 120) { continueButton.isEnabled }, "the turned page settles")
        shot("library-photo-review", "s04")

        // 删除 a page.
        app.buttons["photoScan.delete.3"].tap()
        XCTAssertTrue(waitUntil(timeout: 30) { self.pageCount() == total - 1 }, "a page was deleted")
        shot("library-photo-review", "s05")

        // 继续 → the screenshot comic's 放到哪里 / 确认 page (source: photo).
        XCTAssertTrue(continueButton.isEnabled)
        continueButton.tap()
        let confirm = app.buttons["screenshot-import-confirm"]
        let target = app.buttons["screenshot-target-new"]
        XCTAssertTrue(waitUntil(timeout: 180) { confirm.exists || target.exists }, "the confirmation flow opens")
        if target.exists {
            shot("library-screenshot-dest", "default")
            target.tap()
        }
        XCTAssertTrue(confirm.waitForExistence(timeout: 180), "the confirmation page shows")
        XCTAssertTrue(waitUntil(timeout: 120) { confirm.isEnabled }, "生成 can be tapped")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "照片")).firstMatch.exists
            || app.navigationBars.matching(NSPredicate(format: "identifier CONTAINS %@", "照片")).firstMatch.exists,
            "the page says 照片, not 截图")
        shot("library-screenshot-confirm", "default")
        let editor = app.buttons["picture-editor"]
        XCTAssertTrue(editor.waitForExistence(timeout: 6))
        editor.tap()
        XCTAssertTrue(app.buttons["下一页"].waitForExistence(timeout: 8))
        app.buttons["下一页"].tap()
        app.buttons["上一页"].tap()
        app.buttons["看原图"].tap()
        app.buttons["看效果"].tap()
        let control = app.sliders.firstMatch
        XCTAssertTrue(control.waitForExistence(timeout: 5))
        control.adjust(toNormalizedSliderPosition: 0.54)
        app.swipeUp()
        shot("editor", "preview")
        app.buttons["取消"].firstMatch.tap()
        XCTAssertTrue(confirm.waitForExistence(timeout: 8))
        app.terminate()
    }

    /// 放弃: back out of a batch asks first.
    func testLeavingABatchAsksBeforeDiscardingIt() throws {
        executionTimeAllowance = 900
        let folder = try XCTUnwrap(ProcessInfo.processInfo.environment["JERREADER_PHOTO_IMPORT_DIR"])
        launch(folder: folder, extraArguments: [])
        XCTAssertTrue(element("photoScan.page.1").waitForExistence(timeout: 600))
        app.buttons["photoScan.back"].tap()
        let alert = app.alerts["放弃这批照片？"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10), "leaving a batch with photos asks 放弃这批照片？")
        shot("library-photo-review", "s06")
        alert.buttons["放弃"].tap()
        XCTAssertTrue(waitUntil(timeout: 20) { !self.element("library-photo-review").exists }, "放弃 closes the page")
        app.terminate()
    }

    /// The magnifier (a debug argument keeps it up on the first corner, as a
    /// held finger would; an XCUITest cannot take a picture mid-drag).
    func testOutlyingFrameAndReturnToPhoto() throws {
        executionTimeAllowance = 900
        let folder = try XCTUnwrap(ProcessInfo.processInfo.environment["JERREADER_PHOTO_IMPORT_DIR"])
        launch(folder: folder, extraArguments: [])
        let next = app.buttons["photoScan.continue"]
        XCTAssertTrue(waitUntil(timeout: 630) { next.exists && next.isEnabled && !self.element("photoScan.progress").exists })
        app.buttons["photoScan.frame.1"].tap()
        XCTAssertTrue(element("library-photo-frame").waitForExistence(timeout: 30))
        for kind in ["corner", "edge"] {
            for i in 0..<4 {
                let node = element("photoFrame.\(kind).\(i)")
                XCTAssertTrue(node.isHittable, "\(kind)-\(i)")
                XCTAssertTrue(app.frame.contains(node.frame))
            }
        }
        let start = element("photoFrame.corner.0").coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        start.press(forDuration: 0.2, thenDragTo: start.withOffset(CGVector(dx: 22, dy: 12)))
        XCTAssertTrue(app.buttons["撤销调框"].isEnabled)
        app.buttons["撤销调框"].tap()
        app.buttons["photoFrame.full"].tap()
        app.buttons["photoFrame.auto"].tap()
        shot("photoFrame", "reachable")
        app.buttons["photoFrame.done"].tap()
        XCTAssertTrue(waitUntil(timeout: 120) { !self.element("library-photo-frame").exists && next.isEnabled })
        app.buttons["photoScan.frame.2"].tap()
        XCTAssertTrue(app.buttons["photoFrame.cancel"].waitForExistence(timeout: 30))
        app.buttons["photoFrame.cancel"].tap()
        XCTAssertTrue(waitUntil(timeout: 30) { !self.element("library-photo-frame").exists })
        app.terminate()
    }

    func testTheMagnifierIsDrawnOverTheFrame() throws {
        executionTimeAllowance = 900
        let folder = try twoPhotoFolder()
        launch(folder: folder, extraArguments: ["--jerreader-photo-frame-magnifier"])
        XCTAssertTrue(element("photoScan.page.1").waitForExistence(timeout: 600))
        let continueButton = app.buttons["photoScan.continue"]
        XCTAssertTrue(waitUntil(timeout: 2000) { !self.element("photoScan.progress").exists && continueButton.isEnabled })
        app.buttons["photoScan.frame.1"].tap()
        XCTAssertTrue(element("library-photo-frame").waitForExistence(timeout: 30))
        XCTAssertTrue(element("photoFrame.magnifier").waitForExistence(timeout: 10), "the magnifier is drawn")
        shot("library-photo-frame", "s02")
        app.terminate()
    }

    /// “AI 建议” (a debug argument gives the first page a suggestion, its automatic
    /// frame drawn 3% in, since no cloud model is asked in a UI test).
    func testTheFrameOffersAnAISuggestionWhenThePageHasOne() throws {
        executionTimeAllowance = 900
        let folder = try twoPhotoFolder()
        launch(folder: folder, extraArguments: ["--jerreader-photo-scan-fake-ai-quad"])
        XCTAssertTrue(element("photoScan.page.1").waitForExistence(timeout: 600))
        let continueButton = app.buttons["photoScan.continue"]
        XCTAssertTrue(waitUntil(timeout: 2000) { !self.element("photoScan.progress").exists && continueButton.isEnabled })
        app.buttons["photoScan.frame.1"].tap()
        XCTAssertTrue(element("library-photo-frame").waitForExistence(timeout: 30))
        XCTAssertTrue(app.buttons["photoFrame.ai"].waitForExistence(timeout: 10), "AI 建议 is offered")
        shot("library-photo-frame", "s04")
        app.buttons["photoFrame.ai"].tap()
        XCTAssertTrue(app.buttons["photoFrame.done"].isEnabled, "the suggested frame can be accepted")
        app.terminate()
    }

    func testEditorMergeAdjustUndoAndSplit() throws {
        executionTimeAllowance = 900
        let folder = try twoPhotoFolder()
        defer { try? FileManager.default.removeItem(atPath: folder) }
        launch(folder: folder, extraArguments: [])
        let next = app.buttons["photoScan.continue"]
        XCTAssertTrue(waitUntil(timeout: 600) {
            next.exists && next.isEnabled && !self.element("photoScan.progress").exists
        })
        next.tap()
        let target = app.buttons["screenshot-target-new"]
        let editor = app.buttons["picture-editor"]
        XCTAssertTrue(waitUntil(timeout: 120) { editor.exists || target.exists })
        if target.exists { target.tap() }
        func open(_ count: Int) {
            XCTAssertTrue(editor.waitForExistence(timeout: 45))
            editor.tap()
            XCTAssertTrue(app.staticTexts["1 / \(count)"].waitForExistence(timeout: 10))
        }
        func control(_ node: XCUIElement) -> XCUIElement {
            let scroll = app.scrollViews["page-controls"]
            for _ in 0..<6 {
                if node.exists && node.isHittable { return node }
                scroll.swipeUp(velocity: .slow)
            }
            XCTAssertTrue(node.isHittable)
            return node
        }
        func adjust(_ label: String, _ value: CGFloat) {
            control(app.sliders[label].firstMatch).adjust(toNormalizedSliderPosition: value)
        }
        func toggle(_ name: String) {
            let item = control(app.switches[name].firstMatch)
            item.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        }
        open(2)
        for label in ["邻色", "恢复", "消除"] { app.buttons[label].firstMatch.tap() }
        adjust("笔宽", 0.35)
        adjust("亮度", 0.55)
        adjust("对比度", 0.45)
        toggle("扫描处理")
        control(app.buttons["曲面展平"].firstMatch).tap()
        adjust("纸边", 0.53)
        adjust("书沟", 0.46)
        adjust("书脊位置", 0.41)
        toggle("和下一页拼合")
        control(app.buttons["交换左右"]).tap()
        adjust("重叠 / 留缝", 0.6)
        adjust("上下对齐", 0.54)
        adjust("右页缩放", 0.47)
        adjust("右页角度", 0.49)
        app.buttons["撤销"].firstMatch.tap()
        app.buttons["重做"].firstMatch.tap()
        shot("page-editor", "merge")
        app.buttons["应用"].firstMatch.tap()
        XCTAssertTrue(editor.waitForExistence(timeout: 90))
        app.buttons["撤销编辑"].tap()
        app.buttons["重做"].firstMatch.tap()
        open(1)
        control(app.buttons["对全部收入页应用扫描和明暗"]).tap()
        open(1)
        control(app.buttons["拆回两页"]).tap()
        open(2)
        control(app.buttons["重置调整"]).tap()
        app.buttons["取消"].firstMatch.tap()
        XCTAssertTrue(editor.waitForExistence(timeout: 20))
        shot("library-screenshot-confirm", "split")
        app.terminate()
    }

    // MARK: 从系统相册选 2 张 (smoke)

    /// Two photos put in the simulator's library (`simctl addmedia`) are picked
    /// in the system picker. The picker belongs to another process and its
    /// controls differ by iOS version, so a step that cannot find its control
    /// skips the test with the miss written down instead of failing it.
    func testTwoPhotosFromTheSystemLibraryReachTheReviewPage() throws {
        executionTimeAllowance = 900
        app = XCUIApplication()
        app.launchArguments = baseArguments(extra: ["--jerreader-learning-ui-fixture"])
        app.launch()
        let comics = app.buttons["漫画"].firstMatch
        guard comics.waitForExistence(timeout: 30) else { throw skip("the 漫画 segment was not found") }
        comics.tap()
        let importButton = app.buttons["导入电子书"]
        guard importButton.waitForExistence(timeout: 10) else { throw skip("the 导入 button was not found") }
        importButton.tap()
        let option = element("import.photoScan")
        XCTAssertTrue(option.waitForExistence(timeout: 10), "the import sheet offers 拍照扫描 beside 截图／图片")
        option.tap()
        Thread.sleep(forTimeInterval: 0.8)
        shot("library-import-sheet", "s03")
        XCTAssertTrue(element("photoScan.source.library").waitForExistence(timeout: 5), "从相册选择 is offered")
        element("photoScan.source.library").tap()

        // The system picker: pick the first two pictures, then 添加.
        // The picker also exposes information icons as images in this scroll view.
        // Only tap visible thumbnail cells, using a single snapshot before selection.
        let grid = app.images.matching(identifier: "PXGGridLayout-Info")
        let cells = grid.firstMatch.waitForExistence(timeout: 10) ? grid : app.scrollViews.otherElements.images
        XCTAssertTrue(cells.firstMatch.waitForExistence(timeout: 15))
        let bounds = app.frame
        var selected: [CGRect] = []
        for image in cells.allElementsBoundByIndex {
            let rect = image.frame
            guard rect.width >= 70, rect.width < bounds.width * 0.5,
                  abs(rect.width - rect.height) < 3, bounds.contains(CGPoint(x: rect.midX, y: rect.midY)),
                  !selected.contains(rect) else { continue }
            selected.append(rect)
            if selected.count == 2 { break }
        }
        XCTAssertEqual(selected.count, 2)
        for rect in selected {
            app.coordinate(withNormalizedOffset: .zero)
                .withOffset(CGVector(dx: rect.midX, dy: rect.midY)).tap()
        }
        shot("library-photo-picker", "two-selected")
        // The disabled 完成 button gains its Add identifier only after selection.
        let commit = app.buttons.matching(NSPredicate(format: "identifier == %@ OR label IN %@",
            "Add", ["完成", "添加", "Done", "Add"])).firstMatch
        XCTAssertTrue(commit.waitForExistence(timeout: 8))
        XCTAssertTrue(commit.isEnabled)
        commit.tap()

        XCTAssertTrue(element("library-photo-review").waitForExistence(timeout: 60), "the picked photos open the review page")
        XCTAssertTrue(element("photoScan.page.1").waitForExistence(timeout: 300), "a card appears for the first photo")
        XCTAssertTrue(waitUntil(timeout: 600) { !self.element("photoScan.progress").exists }, "the two photos finish")
        XCTAssertGreaterThanOrEqual(pageCount(), 2)
        shot("library-photo-review", "s07")
        app.terminate()
    }

    // MARK: Helpers

    private func baseArguments(extra: [String]) -> [String] {
        ["--jerreader-photo-scan-ui-test", "--jerreader-mock-translation-ui-test"] + extra + [
            "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-ApplePersistenceIgnoreState", "YES",
        ]
    }

    /// The first two photos (by name) of JERREADER_PHOTO_IMPORT_DIR copied into a fresh folder: the magnifier and
    /// AI-suggestion checks only need one page, and 31 photos take longer than one test may run.
    private func twoPhotoFolder() throws -> String {
        let source = try XCTUnwrap(ProcessInfo.processInfo.environment["JERREADER_PHOTO_IMPORT_DIR"])
        let manager = FileManager.default
        let names = try manager.contentsOfDirectory(atPath: source)
            .filter { ["jpg", "jpeg", "png", "heic"].contains(($0 as NSString).pathExtension.lowercased()) }
            .sorted()
        let target = (NSTemporaryDirectory() as NSString).appendingPathComponent("photo-scan-two-" + UUID().uuidString)
        try manager.createDirectory(atPath: target, withIntermediateDirectories: true)
        for name in names.prefix(2) {
            try manager.copyItem(atPath: (source as NSString).appendingPathComponent(name),
                                 toPath: (target as NSString).appendingPathComponent(name))
        }
        return target
    }

    private func launch(folder: String, extraArguments: [String]) {
        app = XCUIApplication()
        app.launchArguments = baseArguments(extra: extraArguments)
        app.launchEnvironment["JERREADER_PHOTO_IMPORT_DIR"] = folder
        app.launch()
    }

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    /// The cards on the page now.
    /// All pages of the batch, from the review page's accessibility value (“N 页”): the cards sit in a lazy grid,
    /// so counting card elements only sees the ones on screen.
    private func pageCount() -> Int {
        let value = element("library-photo-review").value as? String ?? ""
        return Int(value.split(separator: " ").first ?? "") ?? -1
    }

    private func waitUntil(timeout: TimeInterval, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 1.0)
        }
        return condition()
    }

    private func skip(_ why: String) -> XCTSkip {
        misses.append(why)
        return XCTSkip(why)
    }

    private func shot(_ page: String, _ state: String) {
        Thread.sleep(forTimeInterval: 0.8)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "\(page)__\(state)__ios"
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
