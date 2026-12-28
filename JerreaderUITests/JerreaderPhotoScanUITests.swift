import XCTest
import UIKit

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

    override func setUp() async throws {
        continueAfterFailure = false
        misses = []
    }

    override func tearDown() async throws {
        let attachment = XCTAttachment(string: "misses \(misses.count)\n" + misses.joined(separator: "\n"))
        attachment.name = "photo-scan-misses"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    // MARK: The 31 photos, through the hook

    func testPhotosFromAFolderAreReviewedFramedRotatedDeletedAndMadeIntoAComic() throws {
        try reviewAndPublish(keepEveryPage: false)
    }

    func testAll31PhotosAreEditedPublishedAndReopenedInOrder() throws {
        try reviewAndPublish(keepEveryPage: true)
    }

    private func reviewAndPublish(keepEveryPage: Bool) throws {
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

        if keepEveryPage {
            XCTAssertEqual(total, 31)
            XCTAssertEqual(pageCount(), total)
        } else {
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
        }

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
        if keepEveryPage {
            XCTAssertTrue(app.staticTexts["1 / 31"].waitForExistence(timeout: 8))
            let brightness = app.sliders["亮度"].firstMatch
            XCTAssertTrue(brightness.waitForExistence(timeout: 10))
            if !brightness.isHittable { app.swipeUp() }
            // A small XCUI adjustment near the midpoint can leave the thumb at
            // zero. Check an actual edit before relying on the outer undo stack.
            let original = brightness.normalizedSliderPosition
            if UIDevice.current.userInterfaceIdiom == .pad {
                // On the wide sheet a quick XCUI adjustment can move the
                // thumb only a few points. Keep one continuous drag so that
                // exactly one undo still has to restore the original value.
                XCTAssertTrue(brightness.isHittable)
                let track = brightness.frame
                XCTAssertGreaterThan(track.width, 0)
                let thumb = brightness.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
                let darker = thumb.withOffset(CGVector(dx: -track.width * 0.25, dy: 0))
                thumb.press(forDuration: 0.35, thenDragTo: darker,
                            withVelocity: XCUIGestureVelocity(rawValue: 40), thenHoldForDuration: 0.5)
            } else {
                let thumb = brightness.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
                let darker = brightness.coordinate(withNormalizedOffset: CGVector(dx: 0.36, dy: 0.5))
                thumb.press(forDuration: 0.18, thenDragTo: darker, withVelocity: .slow, thenHoldForDuration: 0.1)
            }
            let changed = brightness.normalizedSliderPosition
            XCTAssertLessThan(changed, original - 0.04)
            XCTAssertGreaterThan(changed, 0.15)
            let undoSlider = app.buttons["撤销"].firstMatch
            XCTAssertTrue(undoSlider.isEnabled)
            undoSlider.tap()
            XCTAssertEqual(brightness.normalizedSliderPosition, original, accuracy: 0.01)
            XCTAssertFalse(undoSlider.isEnabled)
            app.buttons["重做"].firstMatch.tap()
            XCTAssertEqual(brightness.normalizedSliderPosition, changed, accuracy: 0.01)
            print("SCAN_EDIT brightness normalized before=\(original) after=\(changed)")
            shot("editor", "brightness")
            app.buttons["应用"].firstMatch.tap()
            let undo = app.buttons["撤销编辑"].firstMatch
            XCTAssertTrue(waitUntil(timeout: 90) { undo.exists && undo.isEnabled && confirm.isEnabled })
            let count = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "共 31 页，收入 31 页")).firstMatch
            XCTAssertTrue(count.waitForExistence(timeout: 10))
            shot("library-screenshot-confirm", "all31")
        } else {
            let control = app.sliders.firstMatch
            XCTAssertTrue(control.waitForExistence(timeout: 5))
            control.adjust(toNormalizedSliderPosition: 0.54)
            app.swipeUp()
            shot("editor", "preview")
            app.buttons["取消"].firstMatch.tap()
        }
        XCTAssertTrue(confirm.waitForExistence(timeout: 8))
        confirm.tap()
        let page = element("comic-page")
        XCTAssertTrue(page.waitForExistence(timeout: 180))
        shot("photo-comic", "first")
        let forward = app.buttons["下一页"].firstMatch
        XCTAssertTrue(forward.waitForExistence(timeout: 10))
        forward.tap()
        XCTAssertTrue(waitUntil(timeout: 20) { self.element("comic-page").label == "第 2 页" })
        shot("photo-comic", "second")
        let close = app.buttons["关闭阅读器"]
        XCTAssertTrue(close.waitForExistence(timeout: 8))
        close.tap()
        XCTAssertTrue(page.waitForNonExistence(timeout: 8))
        let resume = app.buttons["home-primary"]
        let title = app.staticTexts["home-title"]
        XCTAssertTrue(title.waitForExistence(timeout: 10))
        XCTAssertTrue(title.label.hasPrefix("拍照漫画"))
        XCTAssertTrue(resume.waitForExistence(timeout: 10))
        shot("photo-comic", "shelf")
        resume.tap()
        XCTAssertTrue(page.waitForExistence(timeout: 30))
        XCTAssertTrue(waitUntil(timeout: 15) { page.label == "第 2 页" })
        shot("photo-comic", "resumed")
        close.tap()
        XCTAssertTrue(page.waitForNonExistence(timeout: 8))
        app.terminate()
    }

    func testPhotoReviewReturnPositionAfterFrameEditing() throws {
        try verifyReturnPosition(page: 15)
    }

    func testPhotoReviewReturnPositionAfterFrameEditingPage25() throws {
        try verifyReturnPosition(page: 25)
    }

    private func verifyReturnPosition(page target: Int) throws {
        executionTimeAllowance = 900
        let folder = try XCTUnwrap(ProcessInfo.processInfo.environment["JERREADER_PHOTO_IMPORT_DIR"])
        launch(folder: folder, extraArguments: [])
        let next = app.buttons["photoScan.continue"]
        // Read readiness from one tree. Each independent query requests a
        // fresh snapshot of all 31 cards and competes with the scanner.
        func ready(checkAnchor: Bool) -> Bool {
            guard let snapshot = try? app.windows.firstMatch.snapshot() else { return false }
            var pending = snapshot.children
            var canContinue = false
            var anchorEnabled = !checkAnchor
            while let item = pending.popLast() {
                if item.identifier == "photoScan.progress" { return false }
                if item.identifier == "photoScan.continue" { canContinue = item.isEnabled }
                if item.identifier == "photoScan.frame.\(target)" { anchorEnabled = item.isEnabled }
                pending.append(contentsOf: item.children)
            }
            return canContinue && anchorEnabled
        }
        let preview = element("photoScan.preview")
        XCTAssertTrue(preview.waitForExistence(timeout: 60))
        shot("return-preview", "first")
        XCTAssertFalse(next.isEnabled)
        XCTAssertTrue(waitUntil(timeout: 1200) {
            if ready(checkAnchor: false) && self.pageCount() >= 25 { return true }
            Thread.sleep(forTimeInterval: 3)
            return false
        })
        XCTAssertEqual(pageCount(), 31)
        XCTAssertFalse(preview.exists)
        // Read both values from one accessibility tree. Querying live frames one
        // by one is slow, and can mix the pre- and post-scan layouts.
        func position() throws -> (first: Int, y: CGFloat) {
            let scroll = try app.scrollViews.firstMatch.snapshot()
            let viewport = scroll.frame.intersection(app.frame)
            var first: Int?
            var y: CGFloat?
            var pending = scroll.children
            while let item = pending.popLast() {
                pending.append(contentsOf: item.children)
                if item.identifier == "photoScan.frame.\(target)" {
                    y = item.frame.midY
                }
                guard item.identifier.hasPrefix("photoScan.page."),
                      let number = Int(item.identifier.dropFirst("photoScan.page.".count)) else { continue }
                let overlap = item.frame.intersection(viewport)
                if !overlap.isNull, overlap.height > 1 {
                    first = min(first ?? number, number)
                }
            }
            return (try XCTUnwrap(first), try XCTUnwrap(y))
        }
        let anchor = app.buttons["photoScan.frame.\(target)"]
        for _ in 0..<24 {
            if anchor.exists && anchor.isHittable { break }
            let y = (anchor.exists && anchor.frame.midY < app.frame.midY) ? 0.35 : 0.65
            let origin = app.coordinate(withNormalizedOffset: CGVector(dx: 0.48, dy: y))
            origin.press(forDuration: 0.12, thenDragTo: origin.withOffset(
                CGVector(dx: 0, dy: y < 0.5 ? 216 : -216)), withVelocity: .slow, thenHoldForDuration: 0.23)
        }
        XCTAssertTrue(anchor.isHittable)
        let (first, before) = try position()
        XCTAssertGreaterThan(first, 0)
        shot("return-\(target)", "before")
        for action in ["取消", "返回", "完成"] {
            for round in 1...3 {
                let started = Date().timeIntervalSince1970
                anchor.tap()
                let frame = element("library-photo-frame")
                XCTAssertTrue(frame.waitForExistence(timeout: 30))
                let handle = element("photoFrame.corner.2")
                XCTAssertTrue(handle.waitForExistence(timeout: 10))
                let start = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
                start.press(forDuration: 0.2, thenDragTo: start.withOffset(CGVector(dx: -10, dy: -10)))
                XCTAssertTrue(app.buttons["撤销调框"].isEnabled)
                if action == "返回" {
                    // The editor reserves the first 16 points on every window size.
                    let edge = app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.27))
                        .withOffset(CGVector(dx: 10, dy: 0))
                    edge.press(forDuration: 0.1, thenDragTo: edge.withOffset(CGVector(dx: 160, dy: 0)))
                } else {
                    app.buttons[action == "完成" ? "photoFrame.done" : "photoFrame.cancel"].tap()
                }
                XCTAssertTrue(frame.waitForNonExistence(timeout: 10))
                func measure(_ stage: String) throws {
                    let (visible, y) = try position()
                    let drift = abs(y - before)
                    XCTAssertEqual(visible, first)
                    let record = XCTAttachment(string: "page=\(target), action=\(action), round=\(round), stage=\(stage), y=\(y), driftPt=\(drift), first=\(first), visible=\(visible), started=\(started), at=\(Date().timeIntervalSince1970)")
                    record.lifetime = .keepAlways
                    record.name = "return-\(target)-\(action)-\(round)-\(stage)"
                    add(record)
                    XCTAssertLessThanOrEqual(drift, 2)
                }
                try measure("immediate")
                XCTAssertTrue(waitUntil(timeout: 150) { ready(checkAnchor: true) })
                Thread.sleep(forTimeInterval: 0.6)
                try measure("settled")
                if round == 3 { shot("return-\(target)", "\(action)-\(round)") }
            }
        }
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
        shot("pair", "review")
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
        shot("pair", "after-first")
        app.buttons["photoScan.frame.2"].tap()
        XCTAssertTrue(app.buttons["photoFrame.cancel"].waitForExistence(timeout: 30))
        shot("pair", "second")
        app.buttons["photoFrame.cancel"].tap()
        XCTAssertTrue(waitUntil(timeout: 30) { !self.element("library-photo-frame").exists })
        app.terminate()
    }

    func testIPadPhotoSourceAndComicConfirmation() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        executionTimeAllowance = 360
        let folder = try XCTUnwrap(ProcessInfo.processInfo.environment["JERREADER_PHOTO_IMPORT_DIR"])
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        launch(folder: folder, extraArguments: [])
        defer { app.terminate() }
        let next = app.buttons["photoScan.continue"]
        XCTAssertTrue(waitUntil(timeout: 180) { next.exists && next.isEnabled && !self.element("photoScan.progress").exists })
        app.buttons["photoScan.addMore"].tap()
        let library = app.buttons["photoScan.source.library"]
        XCTAssertTrue(library.waitForExistence(timeout: 8))
        XCTAssertTrue(library.isHittable)
        shot("S05", "source")
        app.navigationBars["添加照片"].buttons["取消"].tap()
        XCTAssertTrue(library.waitForNonExistence(timeout: 5))
        next.tap()
        let confirm = app.buttons["screenshot-import-confirm"]
        let target = app.buttons["screenshot-target-new"]
        XCTAssertTrue(waitUntil(timeout: 30) { confirm.exists || target.exists })
        if target.exists { target.tap() }
        XCTAssertTrue(confirm.waitForExistence(timeout: 30))
        let title = app.textFields["screenshot-title"]
        XCTAssertTrue(title.waitForExistence(timeout: 10))
        if !title.isHittable { app.scrollViews.firstMatch.swipeUp() }
        title.tap()
        title.typeText("iPad long local title 0123456789 abcdefghijklmnopqrstuvwxyz")
        XCTAssertTrue(confirm.isEnabled && confirm.isHittable)
        shot("S06", "title")
        app.buttons["screenshot-import-cancel"].tap()
        XCTAssertTrue(confirm.waitForNonExistence(timeout: 8))
        XCTAssertTrue(next.isHittable)
    }

    func testFullPhotoBatchFreesOneSlotAfterDeletion() throws {
        executionTimeAllowance = 600
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: 300, height: 440), format: format).image { context in
            UIColor.white.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 300, height: 440))
            UIColor.black.setFill()
            for index in 0..<8 {
                context.fill(CGRect(x: 46, y: 80 + index * 30, width: 209, height: 4))
            }
        }
        let photo = try XCTUnwrap(image.jpegData(compressionQuality: 0.9))
        for index in 1...100 {
            try photo.write(to: folder.appendingPathComponent(String(format: "%03d.jpg", index)))
        }
        launch(folder: folder.path, extraArguments: [])
        let next = app.buttons["photoScan.continue"]
        let add = app.buttons["photoScan.addMore"]
        XCTAssertTrue(waitUntil(timeout: 480) { next.exists && next.isEnabled })
        let pages = pageCount()
        // All 100 identical inputs can be identified as spreads. Removing half of
        // the first spread must not free the slot for its source photo.
        XCTAssertTrue(pages == 100 || pages == 200, "unexpected output count: \(pages)")
        XCTAssertTrue(add.exists && !add.isEnabled)
        shot("photo-capacity", "full")
        for removed in 1...(pages / 100) {
            app.buttons["photoScan.delete.1"].tap()
            XCTAssertTrue(waitUntil(timeout: 10) { self.pageCount() == pages - removed })
            if removed < pages / 100 {
                XCTAssertFalse(add.isEnabled)
                shot("photo-capacity", "half-spread")
            }
        }
        XCTAssertTrue(waitUntil(timeout: 10) { add.isEnabled })
        shot("photo-capacity", "free")
        add.tap()
        XCTAssertTrue(element("photoScan.source.library").waitForExistence(timeout: 10))
        app.buttons["取消"].firstMatch.tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !self.element("photoScan.source.library").exists })
        app.buttons["photoScan.back"].tap()
        let alert = app.alerts["放弃这批照片？"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        alert.buttons["放弃"].tap()
        XCTAssertTrue(element("library-photo-review").waitForNonExistence(timeout: 20))
    }

    /// Use just the two requested photos. Removing a review page must only
    /// remove the session's copy and release its place in the current batch.
    func testPairFramingRotationAndRemovingTheLastPage() throws {
        executionTimeAllowance = 600
        let folder = try twoPhotoFolder()
        defer { try? FileManager.default.removeItem(atPath: folder) }
        launch(folder: folder, extraArguments: [])
        let next = app.buttons["photoScan.continue"]
        let add = app.buttons["photoScan.addMore"]
        func ready() -> Bool {
            next.exists && next.isEnabled && !self.element("photoScan.progress").exists && self.pageCount() == 2
        }
        XCTAssertTrue(waitUntil(timeout: 240) { ready() })
        shot("pair", "start")
        for index in 1...2 {
            app.buttons["photoScan.frame.\(index)"].tap()
            let handle = element("photoFrame.corner.0")
            XCTAssertTrue(handle.waitForExistence(timeout: 20))
            let initial = handle.frame
            let start = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            shot("pair", "frame-\(index)")
            start.press(forDuration: 0.2, thenDragTo: start.withOffset(CGVector(dx: 22, dy: 16)))
            let undo = app.buttons["撤销调框"]
            XCTAssertTrue(undo.isEnabled)
            XCTAssertNotEqual(initial, handle.frame)
            shot("pair", "drag-\(index)")
            undo.tap()
            XCTAssertTrue(waitUntil(timeout: 5) { handle.frame == initial })
            shot("pair", "undo-\(index)")
            app.buttons["photoFrame.done"].tap()
            XCTAssertTrue(waitUntil(timeout: 120) { !handle.exists && ready() })
            shot("pair", "done-\(index)")
            app.buttons["photoScan.rotate.\(index)"].tap()
            XCTAssertTrue(waitUntil(timeout: 60) { ready() })
            shot("pair", "turn-\(index)")
        }
        app.buttons["photoScan.back"].tap()
        let alert = app.alerts["放弃这批照片？"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        alert.buttons["继续编辑"].tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !alert.exists && ready() })
        for index in [2, 1] {
            app.buttons["photoScan.delete.\(index)"].tap()
            XCTAssertTrue(waitUntil(timeout: 10) { self.pageCount() == index - 1 })
            XCTAssertEqual(next.isEnabled, index == 2)
            XCTAssertTrue(add.isEnabled)
            shot("pair", "remaining-\(index - 1)")
        }
        add.tap()
        XCTAssertTrue(element("photoScan.source.library").waitForExistence(timeout: 10))
        shot("pair", "add")
        app.buttons["取消"].firstMatch.tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !self.element("photoScan.source.library").exists })
        app.buttons["photoScan.back"].tap()
        XCTAssertTrue(element("library-photo-review").waitForNonExistence(timeout: 10))
        XCTAssertFalse(alert.exists)
        shot("pair", "closed")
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

    func testRotatedPhotoInkFollowsCurveMergeSwapAndReset() throws {
        executionTimeAllowance = 600
        let folder = try twoPhotoFolder()
        defer { try? FileManager.default.removeItem(atPath: folder) }
        launch(folder: folder, extraArguments: [])
        defer { app.terminate() }
        let next = app.buttons["photoScan.continue"]
        func ready() -> Bool {
            next.exists && next.isEnabled && !self.element("photoScan.progress").exists && self.pageCount() == 2
        }
        XCTAssertTrue(waitUntil(timeout: 240) { ready() })
        app.buttons["photoScan.rotate.1"].tap()
        XCTAssertTrue(waitUntil(timeout: 60) { ready() })
        shot("ink", "rotated")
        next.tap()
        let target = app.buttons["screenshot-target-new"]
        let editor = app.buttons["picture-editor"]
        XCTAssertTrue(waitUntil(timeout: 120) { editor.exists || target.exists })
        if target.exists { target.tap() }
        func open() {
            XCTAssertTrue(editor.waitForExistence(timeout: 45))
            editor.tap()
            XCTAssertTrue(app.staticTexts["1 / 2"].waitForExistence(timeout: 10))
        }
        let controls = app.scrollViews["page-controls"]
        func reveal(_ node: XCUIElement) -> XCUIElement {
            for _ in 0..<6 {
                if node.exists && node.isHittable { return node }
                controls.swipeUp(velocity: .slow)
            }
            XCTAssertTrue(node.isHittable)
            return node
        }
        func capture(_ name: String) {
            Thread.sleep(forTimeInterval: 1.2)
            shot("ink", name)
        }
        open()
        let undo = app.buttons["撤销"].firstMatch
        let redo = app.buttons["重做"].firstMatch
        let brightness = app.sliders["亮度"].firstMatch
        XCTAssertTrue(brightness.waitForExistence(timeout: 10))
        let zero = brightness.normalizedSliderPosition
        brightness.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).press(forDuration: 0.4)
        XCTAssertEqual(brightness.normalizedSliderPosition, zero, accuracy: 0.01)
        XCTAssertFalse(undo.isEnabled)
        app.sliders["笔宽"].firstMatch.adjust(toNormalizedSliderPosition: 0.90)
        app.buttons["消除"].firstMatch.tap()
        capture("base")
        let y = (app.staticTexts["1 / 2"].frame.maxY + undo.frame.minY) / 2
        let center = app.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: app.frame.midX, dy: y))
        func draw() {
            center.withOffset(CGVector(dx: -62, dy: 0)).press(forDuration: 0.2,
                thenDragTo: center.withOffset(CGVector(dx: 62, dy: 0)),
                withVelocity: .slow, thenHoldForDuration: 0.2)
            XCTAssertTrue(undo.isEnabled)
        }
        draw()
        capture("erased")
        app.buttons["恢复"].firstMatch.tap()
        draw()
        capture("restored")
        undo.tap()
        XCTAssertTrue(redo.isEnabled)
        capture("undo-restore")
        reveal(app.buttons["曲面展平"].firstMatch).tap()
        let edge = reveal(app.sliders["纸边"].firstMatch)
        let before = edge.normalizedSliderPosition
        edge.adjust(toNormalizedSliderPosition: 0.76)
        XCTAssertNotEqual(edge.normalizedSliderPosition, before)
        capture("curve")
        reveal(app.switches["和下一页拼合"].firstMatch)
            .coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        capture("joined")
        reveal(app.buttons["交换左右"].firstMatch).tap()
        capture("swapped")
        reveal(app.buttons["重置调整"].firstMatch).tap()
        capture("reset")
        undo.tap()
        capture("undo-reset")
        redo.tap()
        capture("redo-reset")
        app.buttons["取消"].firstMatch.tap()
        open()
        XCTAssertFalse(undo.isEnabled)
        capture("reopened")
        let scan = reveal(app.switches["扫描处理"].firstMatch)
        let toggle = scan.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5))
        toggle.tap()
        toggle.tap()
        XCTAssertEqual(scan.value as? String, "0")
        let light = reveal(brightness)
        light.adjust(toNormalizedSliderPosition: 0.72)
        XCTAssertGreaterThan(light.normalizedSliderPosition, zero + 0.05)
        capture("batch-controls")
        reveal(app.buttons["对全部收入页应用扫描和明暗"].firstMatch).tap()
        open()
        capture("batch-first")
        app.buttons["下一页"].tap()
        XCTAssertTrue(app.staticTexts["2 / 2"].waitForExistence(timeout: 10))
        capture("batch-second")
        app.buttons["取消"].firstMatch.tap()
        XCTAssertTrue(editor.waitForExistence(timeout: 25))
        app.buttons["撤销编辑"].firstMatch.tap()
        open()
        capture("undo-first")
        app.buttons["下一页"].tap()
        capture("undo-second")
        app.buttons["取消"].firstMatch.tap()
    }

    func testEditorToneCurveAndUndo() throws {
        try exerciseEditor(merge: false)
    }

    func testEditorMergeAdjustUndoAndSplit() throws {
        try exerciseEditor(merge: true)
    }

    private func exerciseEditor(merge: Bool) throws {
        executionTimeAllowance = 480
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
                // XCTest can hit a single visible point on a clipped slider, yet
                // its thumb still lies beyond the sheet. Bring the track inside.
                let viewport = scroll.frame
                if node.exists {
                    let rect = node.frame
                    if node.isHittable && rect.midY >= viewport.minY + 16 &&
                        rect.midY <= viewport.maxY - 16 { return node }
                    if rect.midY < viewport.minY + 16 {
                        scroll.swipeDown(velocity: .slow)
                        continue
                    }
                }
                scroll.swipeUp(velocity: .slow)
            }
            XCTAssertTrue(node.isHittable)
            return node
        }
        func adjust(_ label: String, _ value: CGFloat, verifyUndo: Bool = false) {
            let slider = control(app.sliders[label].firstMatch)
            let old = slider.value as? String
            XCTAssertNotNil(old, label)
            slider.adjust(toNormalizedSliderPosition: value)
            let changed = slider.value as? String
            XCTAssertNotNil(changed, label)
            XCTAssertNotEqual(changed, old, label)
            if verifyUndo {
                shot("page-editor", "slider-change")
                app.buttons["撤销"].firstMatch.tap()
                XCTAssertEqual(slider.value as? String, old, label)
                shot("page-editor", "slider-undo")
                app.buttons["重做"].firstMatch.tap()
                XCTAssertEqual(slider.value as? String, changed, label)
            }
        }
        func toggle(_ name: String) {
            let item = control(app.switches[name].firstMatch)
            item.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        }
        open(2)
        if !merge {
            for label in ["邻色", "恢复", "消除"] { app.buttons[label].firstMatch.tap() }
            adjust("笔宽", 0.35)
            adjust("亮度", 0.72, verifyUndo: true)
            adjust("对比度", 0.60)
            toggle("扫描处理")
            control(app.buttons["曲面展平"].firstMatch).tap()
            adjust("纸边", 0.70)
            adjust("书沟", 0.28)
            adjust("书脊位置", 0.32)
            shot("page-editor", "curve")
            app.buttons["应用"].firstMatch.tap()
            XCTAssertTrue(editor.waitForExistence(timeout: 90))
            app.terminate()
            return
        }
        toggle("和下一页拼合")
        control(app.buttons["交换左右"]).tap()
        adjust("重叠 / 留缝", 0.62)
        adjust("上下对齐", 0.66)
        adjust("右页缩放", 0.28)
        adjust("右页角度", 0.69, verifyUndo: true)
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
        let addBook = app.buttons.matching(NSPredicate(format: "label IN %@", ["导入电子书", "导入漫画文件"])).firstMatch
        XCTAssertTrue(addBook.waitForExistence(timeout: 30))
        addBook.tap()
        let comics = app.buttons["漫画"].firstMatch
        XCTAssertTrue(comics.waitForExistence(timeout: 8))
        if !comics.isSelected { comics.tap() }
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
        let attachment = XCTAttachment(screenshot: UIDevice.current.userInterfaceIdiom == .pad
            ? XCUIScreen.main.screenshot() : app.screenshot())
        attachment.name = "\(page)__\(state)__ios"
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
