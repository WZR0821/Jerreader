import UIKit
import XCTest

/// 3.0.0 U6 page-by-page pictures of the reader (the lists out/reader*/清单.md, numbers with a D in front).
/// Android's twin is androidTest parity/U6ReaderShotsTest.kt; both open the books of
/// shared/parity/u6-reader-books.json and take the frames under the same names.
///
/// The text book, the long book and the comic are the app's own UI-test samples; the PDFs are drawn here.
/// The simulator fixture returns a delayed or immediate network error before transport.
@MainActor
final class U6ReaderShotsUITests: U6ShotsCase {
    private struct Fixture: Decodable {
        struct TextBook: Decodable { let body: String }
        struct Words: Decodable { let known: String, unknown: String }
        struct PDF: Decodable {
            let width: Double, height: Double, fontSize: Double, left: Double, top: Double, lineHeight: Double
            let lines: [String]
        }
        let textBook: TextBook, words: Words, note: String, pdf: PDF
    }

    private enum Book {
        case text, vertical, long, comic, comicSlow, comicChinese
        case pdf(String)

        var arguments: [String] {
            let sample = "--jerreader-sample-book-ui-test"
            let written = "--jerreader-sample-text-ui-test"
            switch self {
            case .text: return [sample, written]
            case .vertical: return [sample, written, "--jerreader-sample-vertical-ui-test"]
            case .long: return [sample, written, "--jerreader-search-batches"]
            case .comic: return [sample, "--jerreader-comic-ui-test"]
            case .comicSlow: return [sample, "--jerreader-comic-ui-test", "--jerreader-comic-ui-test-slow"]
            case .comicChinese: return [sample, "--jerreader-comic-ui-test", "--jerreader-comic-ui-test-chinese"]
            case .pdf(let path): return [sample, "--jerreader-sample-pdf-path=\(path)"]
            }
        }

        var isComic: Bool {
            switch self {
            case .comic, .comicSlow, .comicChinese: return true
            default: return false
            }
        }
    }

    /// Paragraph beginnings of the text book.
    private let first = "春の朝"
    private let second = "図書館の扉"

    private func parity(_ name: String) -> String {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("shared/parity/\(name)")
        do { return try String(contentsOf: url, encoding: .utf8) }
        catch { XCTFail("\(name): \(error)"); return "" }
    }

    private func fixture() -> Fixture {
        do { return try JSONDecoder().decode(Fixture.self, from: Data(parity("u6-reader-books.json").utf8)) }
        catch { fatalError("u6-reader-books.json: \(error)") }
    }

    // MARK: Opening

    /// `service` points the seed's AI provider at another address, `keyless` takes its key away.
    private func open(
        _ book: Book, quick: Bool = true, mock: Bool = true, cardAI: Bool = false, service: String? = nil,
        keyless: Bool = false, pins: [String: String] = [:], extra: [String] = []
    ) {
        var arguments = book.arguments + extra + ["--jerreader-store-default-paper"]
        if mock { arguments.append("--jerreader-mock-translation-ui-test") }
        if cardAI { arguments.append("--jerreader-card-ai-ui-test") }
        var values: [String: String] = [
            "translation.quickSentenceEnabled": quick ? "YES" : "NO",
            "reader.turnEffect": "1", "reader.window.outsideTap": "closeOnly", "reader.layoutMode": "standard", "reader.edgeTapMode": "关",
            "reader.defaults.theme": dark ? "dark" : "light",
        ]
        values.merge(pins) { _, new in new }
        var environment: [String: String] = ["JERREADER_U6_READER_OFFLINE": "1"]
        if service != nil || keyless {
            var seed = parity("u6-shots-seed.json")
            if let service { seed = seed.replacingOccurrences(of: "https://fixture.invalid/v1", with: service) }
            if keyless { seed = seed.replacingOccurrences(of: "\"u6-fixture-key\"", with: "\"\"") }
            environment["JERREADER_U6_SEED"] = seed
        }
        launch(arguments, pins: values, environment: environment)
        wait(app.buttons["阅读设置"], "the reader", timeout: 90)
        if book.isComic { wait(element("comic-page"), "comic page", timeout: 60) }
        Thread.sleep(forTimeInterval: 2)
    }

    // MARK: Helpers

    /// A tap on a control that is already on screen; never scrolls the page under a window.
    @discardableResult
    private func press(_ target: XCUIElement, _ what: String, timeout: TimeInterval = 8) -> Bool {
        guard wait(target, what, timeout: timeout) else { return false }
        guard target.isHittable else { miss(what, "not hittable"); return false }
        target.tap()
        Thread.sleep(forTimeInterval: 0.8)
        return true
    }

    private func pause(_ seconds: TimeInterval) { Thread.sleep(forTimeInterval: seconds) }

    /// A point on the first line of the paragraph that begins with `prefix`, `dx` points from its left.
    private func point(in prefix: String, dx: CGFloat) -> XCUICoordinate {
        let paragraph = app.webViews.staticTexts
            .matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
        if paragraph.waitForExistence(timeout: 10) {
            return paragraph.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: dx, dy: 12))
        }
        miss(prefix, "paragraph not exposed; touching the page")
        return app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.25))
    }

    private var card: XCUIElement { element("translation-card-more") }
    private var wordWindow: XCUIElement { element("word-window") }

    @discardableResult
    private func openCard(long: Bool = false, in prefix: String? = nil, dx: CGFloat = 40, settle: TimeInterval = 1.5) -> Bool {
        for offset in [dx, dx + 24, dx + 90] {
            let at = point(in: prefix ?? first, dx: offset)
            if long { at.press(forDuration: 1.2) } else { at.tap() }
            if card.waitForExistence(timeout: 8) { pause(settle); return true }
        }
        miss("translation window", "did not open")
        return false
    }

    @discardableResult
    private func openWord(_ word: String, in prefix: String, offsets: [CGFloat]) -> Bool {
        for dx in offsets {
            point(in: prefix, dx: dx).tap()
            guard wordWindow.waitForExistence(timeout: 6) else { continue }
            let headword = element("word-window-headword")
            if headword.waitForExistence(timeout: 6) {
                if headword.label.contains(word) {
                    pause(1.5)
                    return true
                }
            }
            press(element("word-window-close"), "close word window")
        }
        miss(word, "the word window did not open on it")
        return false
    }

    private func closeCard() { press(button("关闭翻译"), "close window") }

    @discardableResult
    private func more() -> Bool {
        // The card exposes its button while the opening transform is still scaling
        // the 44 pt hit area. XCTest cannot resolve a hit point during that transition.
        let target = card
        let deadline = ProcessInfo.processInfo.systemUptime + 8
        repeat {
            if target.exists {
                let frame = target.frame
                if abs(frame.width - 44) < 1, abs(frame.height - 44) < 1 {
                    return press(target, "更多", timeout: max(0, deadline - ProcessInfo.processInfo.systemUptime))
                }
            }
            pause(0.1)
        } while ProcessInfo.processInfo.systemUptime < deadline
        miss("更多", "translation card did not reach its full hit area")
        return false
    }

    @discardableResult
    private func otherActions() -> Bool { press(element("translation-menu-other"), "其他操作") }

    private func openNavigation() -> Bool {
        press(element("reader-title-button"), "title button") && wait(app.navigationBars["阅读导航"], "navigation")
    }

    private func closeSheet() { press(button("完成"), "完成") }

    /// Drags a half-height sheet up by its title bar.
    private func enlargeSheet() {
        let bar = app.navigationBars.element(boundBy: app.navigationBars.count - 1)
        guard wait(bar, "sheet title bar") else { return }
        let from = bar.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        from.press(forDuration: 0.1, thenDragTo: from.withOffset(CGVector(dx: 0, dy: -500)))
        pause(1.5)
    }

    private func openSettings() -> Bool {
        press(app.buttons["阅读设置"], "阅读设置") && wait(app.navigationBars["阅读与翻译"], "settings sheet")
    }

    // MARK: Body pages

    func testTextPages() {
        eachAppearance {
            open(.text)
            shot("D00", "page-novel")
            open(.vertical)
            shot("D00", "page-vertical")
        }
    }

    func testPicturePages() {
        eachAppearance {
            open(.comic)
            shot("D00", "page-comic")
            if let text = writePDF(scanned: false) {
                open(.pdf(text))
                shot("D00", "page-pdf")
            }
        }
    }

    // MARK: The translation window

    private func captureCopyToast() {
        let copy = button("复制译文")
        guard wait(copy, "复制译文"), copy.isHittable else { return }
        copy.tap()
        // This toast lasts two seconds. Capture immediately after the menu closes.
        pause(0.15)
        attachFrame("D04", "card-toast", "default")
    }

    func testRetakeWindowMenus() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        let words = fixture().words
        eachAppearance {
            if needsShot("D17", "card-more") {
                open(.text)
                if openCard(), more() { shot("D17", "card-more") }
            }
            if needsShot("D32", "word-more") {
                open(.text, quick: false)
                if openWord(words.known, in: second, offsets: [12, 30, 48]),
                   press(element("word-window-more"), "word window more") {
                    shot("D32", "word-more")
                }
            }
            if needsShot("D28", "comic-card", "other") {
                open(.comic, keyless: true)
                if tapBalloon(), more(), comicMenuRow(element("translation-menu-other"), "其他操作") {
                    XCTAssertFalse(button("加入生词本").exists)
                    shot("D28", "comic-card", "other", darkToo: true)
                }
            }
        }
    }

    func testPadBookmarkAndInk() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        defer { XCUIDevice.shared.orientation = .portrait }
        for (name, orientation) in [("portrait", UIDeviceOrientation.portrait), ("landscape", .landscapeLeft)] {
            XCUIDevice.shared.orientation = orientation
            padReadingFrames(name)
        }
    }

    func testPadNarrowBookmarkAndInk() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad)
        XCUIDevice.shared.orientation = .portrait
        padReadingFrames("390pt")
    }

    private func padReadingFrames(_ name: String) {
        let extra = ["--jerreader-ink-midpoint"] + (name == "390pt" ? ["--jerreader-store-narrow"] : [])
        open(.text, cardAI: true, pins: ["appearance.theme-color": "native"], extra: extra)
        if name == "390pt" {
            let page = app.webViews.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", first)).firstMatch
            guard wait(page, "窄窗正文", timeout: 60) else { return }
            let settings = app.buttons["阅读设置"].firstMatch.frame
            print("U6 Pad: narrow page \(page.frame), settings \(settings), screen \(app.frame)")
            XCTAssertGreaterThanOrEqual(page.frame.minX, app.frame.midX - 195.5)
            XCTAssertLessThanOrEqual(page.frame.maxX, app.frame.midX + 195.5)
            XCTAssertLessThanOrEqual(settings.maxX, app.frame.midX + 195.5)
        }
        bookmarkFrame("ipad-" + name)
        if openCard(settle: 2.2) {
            let body = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
            if wait(body, "离线译文") { shot("D24", "ink", "ipad-" + name) }
        }
    }

    func testInkNative() { pageInk("native") }
    func testInkOcean() { pageInk("ocean") }
    func testInkAmber() { pageInk("amber") }
    func testInkWisteria() { pageInk("wisteria") }
    func testInkGraphite() { pageInk("graphite") }

    // On a cold EPUB launch the toolbar is ready before the first Readium page.
    // Capture the bookmark against actual text, never against a loading spinner.
    func testBookmarkAfterColdPagination() {
        eachAppearance {
            guard dark else { return }
            open(.text, cardAI: true, pins: ["appearance.theme-color": "amber"])
            bookmarkFrame("novel-amber")
        }
    }

    private func bookmarkFrame(_ variant: String) {
        if variant.hasPrefix("novel-") || variant.hasPrefix("ipad-") {
            let paragraph = app.webViews.staticTexts
                .matching(NSPredicate(format: "label BEGINSWITH %@", first)).firstMatch
            guard wait(paragraph, "正文完成分页", timeout: 60) else { return }
            guard app.activityIndicators.firstMatch.waitForNonExistence(timeout: 30) else {
                miss("D00", "正文仍在加载")
                return
            }
        }
        guard press(button("添加当前书签"), "添加当前书签"),
              wait(button("移除当前书签"), "已保存书签") else { return }
        pause(2.1)
        shot("D00", "page-bookmark", variant, darkToo: true)
        guard press(button("移除当前书签"), "移除当前书签") else { return }
        wait(button("添加当前书签"), "书签已移除")
        pause(0.3)
    }

    private func pageInk(_ theme: String) {
        eachAppearance {
            open(.text, cardAI: true, pins: ["appearance.theme-color": theme], extra: ["--jerreader-ink-midpoint"])
            bookmarkFrame("novel-" + theme)
            if openCard(settle: 2.2) {
                let body = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
                if wait(body, "离线译文") { shot("D24", "ink", "half-" + theme, darkToo: true) }
            }
        }
    }

    func testOtherBookmarkFormats() {
        guard let path = writePDF(scanned: false) else { return }
        open(.pdf(path), pins: ["appearance.theme-color": "native"])
        bookmarkFrame("pdf-native")
        open(.comic, pins: ["appearance.theme-color": "native"])
        bookmarkFrame("comic-native")
    }

    func testSelectInkTwentyTimes() {
        open(.text, cardAI: true, pins: ["appearance.theme-color": "native"],
             extra: ["--jerreader-check-ink-selection"])
        guard openCard(settle: 2.0) else { return }
        let text = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "Mock 翻译结果")).firstMatch
        guard wait(text, "原生可选译文") else { return }
        let copy = app.descendants(matching: .any).matching(NSPredicate(
            format: "label IN %@", ["拷贝", "Copy", "复制"])).firstMatch
        for index in 1...20 {
            let point = text.coordinate(withNormalizedOffset: CGVector(dx: 0.35, dy: 0.25))
            point.press(forDuration: 1.2)
            guard copy.waitForExistence(timeout: 4), (text.value as? String)?.hasPrefix("partial-") == true else {
                XCTFail("第 \(index) 次没有选中部分译文或没有拷贝入口")
                return
            }
            print("U6 ink selection \(index)/20 \(text.value as? String ?? "")")
            text.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: 0.5)).tap()
            guard copy.waitForNonExistence(timeout: 4), (text.value as? String) == "no-partial-selection" else {
                XCTFail("第 \(index) 次未取消选区")
                return
            }
        }
    }

    func testFirstComicNavigation() {
        eachAppearance {
            open(.comic)
            guard openNavigation() else { return }
            let empty = app.descendants(matching: .any).matching(
                NSPredicate(format: "label CONTAINS %@", "还没有书签")
            ).firstMatch
            guard wait(empty, "首开漫画书签页") else { return }
            XCTAssertFalse(text("没有可跳转的目录").exists)
            shot("D14", "comic-nav")
        }
    }

    func testComicMenuLookupCondition() {
        open(.comic, keyless: true, extra: ["--jerreader-menu-lookup-evidence"])
        guard tapBalloon() else { return }
        pause(2)
        guard more() else { return }
        let other = element("translation-menu-other")
        guard wait(other, "其他操作"), let report = other.value as? String else {
            XCTFail("缺少当前漫画气泡的查词结果")
            return
        }
        guard comicMenuRow(other, "其他操作"), wait(button("重新翻译"), "重新翻译") else { return }
        let adds = button("加入生词本").exists || button("已加入生词本").exists
        print("D28 lookup \(report) action=\(adds)")
        XCTAssertTrue(report.hasPrefix("occurrences="))
        XCTAssertFalse(report.hasPrefix("occurrences=0 "))
        XCTAssertEqual(adds, report.contains("eligible=true recorded=true"))
    }

    func testCreditedTranslation() {
        eachAppearance {
            open(.text, cardAI: true)
            guard openCard(), more(), otherActions() else { return }
            let credit = app.descendants(matching: .any)
                .matching(NSPredicate(format: "label == %@", "来源：Mock")).firstMatch
            guard wait(credit, "来源：Mock"), credit.frame.intersects(app.frame) else {
                XCTFail("来源行没有显示在菜单内")
                return
            }
            shot("D19", "card-caption")
        }
    }

    func testTranslationWindow() {
        eachAppearance {
            if !needsShot("D16", "card") && needsShot("D04", "card-toast") {
                open(.text)
                if openCard(), more() { captureCopyToast() }
                return
            }
            open(.text)
            guard openCard() else { return }
            shot("D16", "card")
            if !dark, press(element("translation-favorite"), "favorite") {
                shot("D16", "card", "favorite")
            }
            if more() {
                shot("D17", "card-more")
                if otherActions() {
                    shot("D18", "card-other")
                    let retry = button("重新翻译")
                    if wait(retry, "重新翻译") { retry.swipeUp(); pause(1) }
                    shot("D19", "card-caption")
                }
            }
            // A fresh window: the panel above may be scrolled.
            open(.text)
            if openCard(), more(), needsShot("D04", "card-toast") {
                captureCopyToast()
                closeCard()
            }
            if openCard(long: true, in: second, dx: 24) { shot("D56", "long-press") }
        }
    }

    func testSourceSection() {
        eachAppearance {
            open(.text)
            guard openCard() else { return }
            guard press(element("translation-card-source-toggle"), "原文") else { return }
            shot("D20", "card-source")
            if !dark, press(button(beginning: "注音"), "注音") {
                pause(1)
                shot("D20", "card-source", "furigana")
            }
            if press(element("translation-card-source-language"), "源语言") {
                shot("D21", "card-language")
                cancel()
            }
            if press(element("translation-card-source-revise"), "修订") {
                pause(1)
                shot("D22", "card-revise")
            }
        }
    }

    func testSourceRevisionInitialCaret() throws {
        open(.text)
        guard openCard(), press(element("translation-card-source-toggle"), "原文"),
              press(element("translation-card-source-revise"), "修订") else { return }
        let paragraph = try XCTUnwrap(fixture().textBook.body.split(separator: "\n").dropFirst().first)
        let sentence = String(paragraph.prefix { $0 != "。" }) + "。"
        let editor = element("translation-card-source-editor")
        XCTAssertTrue(editor.waitForExistence(timeout: 8))
        XCTAssertEqual(editor.value as? String, sentence)
        // Tapping the field here would move the caret we are testing.
        editor.typeText("7")
        let appended = NSPredicate(format: "value == %@", sentence + "7")
        let match = XCTNSPredicateExpectation(predicate: appended, object: editor)
        XCTAssertEqual(XCTWaiter.wait(for: [match], timeout: 5), .completed)
        XCTAssertEqual(editor.value as? String, sentence + "7")
        print("D22 initial caret: \(editor.value as? String ?? "")")
    }

    func testSourceLargeFont() {
        eachAppearance {
            open(.text, pins: ["UIPreferredContentSizeCategoryName": "UICTContentSizeCategoryAccessibilityL"])
            guard openCard() else { return }
            let toggle = element("translation-card-source-toggle")
            if toggle.exists && toggle.isHittable { press(toggle, "原文") }
            else if more() { press(element("translation-menu-source-toggle"), "展开原文") }
            if press(element("translation-card-source-revise"), "修订") {
                pause(1)
                shot("D23", "revise-dialog")
            }
        }
    }

    func testCardFailureAndLoading() {
        let direct = ["translation.provider": "directAPI"]
        eachAppearance {
            open(.text, mock: false, pins: direct)
            if openCard(), wait(element("translation-card-retry"), "retry", timeout: 45) {
                pause(1)
                shot("D24", "card-failed")
            }
            open(.text, mock: false, service: "https://loading.invalid/v1", pins: direct)
            if openCard(settle: 0) {
                shot("D24", "card-loading")
                if !dark {
                    pause(3)
                    shot("D24", "card-loading", "explained")
                }
            }
        }
    }

    func testCardLongAndResize() {
        eachAppearance {
            open(.text, extra: ["--jerreader-mock-long-translation", "--jerreader-d26-layout"])
            guard openCard() else { return }
            shot("D24", "card-long")
            recordTranslationLayout("D24")
            let handle = element("window-resize-handle")
            guard wait(handle, "resize handle") else { return }
            let outward: CGFloat = handle.frame.midX > app.frame.width / 2 ? 1 : -1
            drag(handle, dx: 60 * outward, dy: 110)
            shot("D26", "card-resize")
            recordTranslationLayout("D26")
            if !dark && needsShot("D26", "card-resize", "small") {
                let again = element("window-resize-handle")
                if wait(again, "resize handle") {
                    drag(again, dx: -130 * outward, dy: -200)
                    shot("D26", "card-resize", "small")
                }
            }
        }
    }

    private func recordTranslationLayout(_ stage: String) {
        let body = app.textViews.matching(NSPredicate(format: "label CONTAINS %@", "不出自任何书籍")).firstMatch
        guard body.waitForExistence(timeout: 5), let trace = body.value as? String,
              trace.hasPrefix("E4 container="), trace.contains("浮窗@") else {
            miss(stage, "缺少译文实际排版数据")
            return
        }
        let label = "\(stage)-layout-\(dark ? "dark" : "light")"
        let report = "\(label) textViewFrame=\(body.frame)\n\(trace)"
        print(report)
        let attachment = XCTAttachment(string: report)
        attachment.name = label
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func drag(_ handle: XCUIElement, dx: CGFloat, dy: CGFloat) {
        let from = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        from.press(forDuration: 0.15, thenDragTo: from.withOffset(CGVector(dx: dx, dy: dy)),
                   withVelocity: .slow, thenHoldForDuration: 0.3)
        pause(1)
    }

    // MARK: Words

    func testWordWindow() {
        let words = fixture().words
        eachAppearance {
            open(.text, quick: false)
            if openWord(words.known, in: second, offsets: [12, 30, 48]) {
                shot("D31", "word")
                if press(element("word-window-more"), "word window more") {
                    shot("D32", "word-more")
                    cancel()
                }
                if !wordWindow.exists { openWord(words.known, in: second, offsets: [12, 30, 48]) }
                if press(element("word-window-detail"), "详细"), wait(app.navigationBars["语境查词"], "lookup panel") {
                    pause(2)
                    shot("D33", "lookup")
                }
            }
            guard !dark && needsShot("D31", "word", "unknown") else { return }
            open(.text, quick: false)
            if openWord(words.unknown, in: first, offsets: [78, 95, 62, 112]) {
                shot("D31", "word", "unknown")
            }
        }
    }

    func testPreviousEncounter() {
        let words = fixture().words
        eachAppearance {
            // Translation cards count a dictionary term only for a single-word selection.
            open(.text, quick: false, extra: ["--jerreader-encounter-sample"])
            guard openWord(words.known, in: first, offsets: [230, 242, 214, 248]) else { return }
            let add = element("word-window-add")
            if add.exists && add.isEnabled { press(add, "加入生词本") }
            if wordWindow.exists { press(element("word-window-close"), "close word window") }
            if openWord(words.known, in: second, offsets: [12, 30, 48]) {
                if wait(element("word-window-previous"), "词窗上次见") { shot("D25", "previous") }
                press(element("word-window-close"), "close word window")
            }
            if openCard(long: true, in: words.known, dx: 24), more(), otherActions(),
               wait(element("card-previous-encounter"), "上次见") {
                shot("D25", "previous", "card")
                if press(element("card-previous-encounter"), "上次见") {
                    pause(1.5)
                    shot("D25", "previous", "detail", darkToo: true)
                }
            }
        }
    }

    // MARK: AI

    func testAIReading() {
        eachAppearance {
            open(.text, cardAI: true)
            guard openCard(), more(), press(element("translation-menu-ai-reading"), "AI 解读") else { return }
            pause(2)
            shot("D41", "ai-reading")
            for (title, state) in [("读懂这段", "comprehension"), ("语境词义", "context"),
                                   ("省略与指代", "reference"), ("日语语法", "grammar")] {
                if dark && state != "grammar" { continue }
                let lens = button(title)
                if wait(lens, title) {
                    if !lens.isHittable { app.scrollViews.firstMatch.swipeLeft() }
                    if press(lens, title) {
                        pause(2)
                        shot("D41", "ai-reading", state)
                    }
                }
            }
            if !dark, press(button("按非虚构读"), "按非虚构读") {
                pause(2)
                shot("D41", "ai-reading", "nonfiction")
            }
            if !dark {
                enlargeSheet()
                shot("D41", "ai-reading", "large")
            }
            if tap(button("保存到语法知识库"), "保存到语法知识库") {
                pause(1)
                shot("D42", "grammar-editor")
            }
        }
    }

    func testAIReadingStates() {
        eachAppearance {
            if !dark {
                open(.text)
                if openCard(), more(), press(element("translation-menu-ai-reading"), "AI 解读") {
                    pause(8)
                    shot("D41", "ai-reading", "failed")
                }
                open(.text, service: "https://loading.invalid/v1")
                if openCard(), more(), press(element("translation-menu-ai-reading"), "AI 解读") {
                    shot("D41", "ai-reading", "loading")
                }
            }
            open(.text, keyless: true)
            if openCard(), more(), press(element("translation-menu-ai-reading"), "AI 解读") {
                pause(1)
                shot("D37", "ai-setup")
                if !dark {
                    enlargeSheet()
                    shot("D37", "ai-setup", "large")
                }
                if press(element("ai-setup-api-key"), "填 API Key") {
                    pause(1)
                    shot("D38", "api-key")
                }
            }
        }
    }

    // MARK: Navigation, bookmarks, notes

    func testNavigationEmpty() {
        eachAppearance {
            open(.text)
            guard openNavigation() else { return }
            shot("D09", "nav")
            shot("D10", "nav-contents")
            if press(button("书签"), "书签") { shot("D12", "nav-bookmarks") }
            if press(button("批注"), "批注") { shot("D13", "nav-notes") }
            if !dark, press(button("目录"), "目录") {
                enlargeSheet()
                shot("D09", "nav", "large")
            }
        }
    }

    func testNavigationRecords() {
        let note = fixture().note
        eachAppearance {
            open(.text)
            press(button("添加当前书签"), "添加当前书签")
            guard openCard(long: true, in: second, dx: 24), more(),
                  press(element("translation-menu-annotate"), "划线与笔记") else { return }
            pause(1.5)
            shot("D15", "annotate")
            let box = app.textViews.element(boundBy: max(0, app.textViews.count - 1))
            if box.exists && box.isHittable {
                box.tap()
                box.typeText(note)
                pause(1)
                shot("D15", "annotate", "typed")
                if !dark {
                    enlargeSheet()
                    shot("D15", "annotate", "large")
                }
            } else {
                miss("note box", "not found")
            }
            press(button("保存"), "保存")
            pause(1)
            if card.exists { closeCard() }
            guard openNavigation() else { return }
            if press(button("书签"), "书签"), wait(app.cells.firstMatch, "bookmark row") {
                shot("D12", "nav-bookmarks", "item", darkToo: true)
                if !dark {
                    app.cells.firstMatch.swipeLeft()
                    pause(1)
                    shot("D12", "nav-bookmarks", "swipe")
                    app.cells.firstMatch.swipeRight()
                    pause(1)
                }
            }
            if press(button("批注"), "批注"), wait(app.cells.firstMatch, "note row") {
                shot("D13", "nav-notes", "item", darkToo: true)
                if !dark {
                    app.cells.firstMatch.swipeLeft()
                    pause(1)
                    shot("D13", "nav-notes", "swipe-delete")
                    app.cells.firstMatch.swipeRight()
                    pause(1)
                    app.cells.firstMatch.swipeRight(velocity: .slow)
                    pause(1)
                    shot("D13", "nav-notes", "swipe-edit")
                    app.cells.firstMatch.swipeLeft()
                    pause(1)
                    app.cells.firstMatch.press(forDuration: 1.2)
                    pause(1)
                    shot("D13", "nav-notes", "menu")
                }
            }
        }
    }

    private func selectSearch() -> Bool {
        // An underlying search control can resolve first while the sheet presents.
        let choices = app.buttons.matching(NSPredicate(format: "label == %@", "搜索"))
        for _ in 0..<5 {
            if let tab = choices.allElementsBoundByIndex.first(where: { $0.isHittable }) {
                return press(tab, "搜索")
            }
            pause(0.4)
        }
        miss("搜索", "no visible reader tab")
        return false
    }

    func testNavigationSearch() {
        searchShots(includeResults: true)
    }

    func testRetakeSearchScreens() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        searchShots(includeResults: false)
    }

    private func searchShots(includeResults: Bool) {
        eachAppearance {
            open(.text)
            guard openNavigation(), selectSearch() else { return }
            shot("D11", "nav-search")
            if dark && !includeResults { return }
            let field = element("reader-search-query")
            if press(field, "search field") {
                field.typeText(fixture().words.known)
                pause(1)
                shot("D11", "nav-search", "keyboard")
                press(element("reader-search-submit"), "submit")
                pause(3)
                if includeResults { shot("D11", "nav-search", "results", darkToo: true) }
            }
            if !dark, press(button("清除搜索"), "清除搜索"), press(field, "search field") {
                field.typeText("zzzz")
                press(element("reader-search-submit"), "submit")
                pause(3)
                shot("D11", "nav-search", "none")
                open(.long)
                if openNavigation(), selectSearch(), press(element("reader-search-query"), "search field") {
                    element("reader-search-query").typeText("lantern")
                    press(element("reader-search-submit"), "submit")
                    pause(4)
                    shot("D11", "nav-search", "more")
                }
            }
        }
    }

    func testRuler() {
        eachAppearance {
            open(.long)
            let slider = app.sliders.matching(NSPredicate(format: "label == %@", "快速调整阅读进度")).firstMatch
            guard wait(slider, "ruler", timeout: 30) else { return }
            shot("D08", "ruler")
            // The knob starts at the left end, 11 pt in.
            let left = slider.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.5))
            left.withOffset(CGVector(dx: 11, dy: 0)).press(
                forDuration: 0.15, thenDragTo: left.withOffset(CGVector(dx: slider.frame.width * 0.62, dy: 0)),
                withVelocity: .slow, thenHoldForDuration: 0.75)
            pause(2)
            if wait(element("reader-return-origin"), "回到原处") { shot("D08", "ruler", "return", darkToo: true) }
        }
    }

    // MARK: Settings

    func testSettings() {
        let sections = [("阅读方式", "D44", "settings-mode"), ("阅读界面", "D45", "settings-interface"),
                        ("阅读交互", "D46", "settings-interaction"), ("字体与字号", "D47", "settings-font"),
                        ("版面", "D48", "settings-layout"), ("背景", "D49", "settings-background"),
                        ("翻译", "D50", "settings-translation")]
        eachAppearance {
            guard needsShot("D43", "settings") || sections.contains(where: { needsShot($0.1, $0.2) }) else { return }
            open(.text)
            guard openSettings() else { return }
            shot("D43", "settings")
            for (title, id, name) in sections {
                guard needsShot(id, name) else { continue }
                if title == "阅读界面" {
                    if reveal(element("readerLayout-standard"), title) { shot(id, name) }
                } else if reveal(text(title), title, swipes: 7) {
                    shot(id, name)
                }
            }
        }
    }

    func testSettingsMenus() {
        open(.text)
        guard openSettings() else { return }
        if needsShot("D47", "settings-font", "menu"), tap(button("字体"), "字体") {
            shot("D47", "settings-font", "menu")
            cancel()
        }
        if (needsShot("D49", "settings-background", "custom") || needsShot("D49", "settings-background", "picker")),
           toggle(app.switches["自定义背景颜色"], "自定义背景颜色") {
            pause(1)
            shot("D49", "settings-background", "custom")
            if tap(button(beginning: "选择背景颜色"), "选择背景颜色") {
                pause(1.5)
                shot("D49", "settings-background", "picker")
            }
        }
    }

    /// Start clean, separate from the system color picker and its text fields.
    func testOutsideMenuKeyboard() {
        open(.text, extra: ["--jerreader-keyboard-probe"])
        guard openSettings(), reveal(element("reader-window-outside-tap"), "点别处") else { return }
        let row = element("reader-window-outside-tap")
        let keyboard = app.keyboards.firstMatch
        attachFrame("D50", "settings-translation", "outside-before")
        XCTAssertFalse(keyboard.exists, "keyboard already present before opening the menu")
        row.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.5)).tap()
        pause(1)
        attachFrame("D50", "settings-translation", "outside-menu")
        XCTAssertTrue(button("直接查新的").exists, "outside-tap menu did not open")
        XCTAssertFalse(keyboard.exists, "keyboard opened with the outside-tap menu")
        dismissReaderMenu()
        guard tap(button(beginning: "翻译与 AI"), "翻译与 AI"),
              tap(button(beginning: "翻译服务"), "翻译服务"),
              wait(button("AI 代理"), "翻译服务菜单") else { return }
        pause(1)
        attachFrame("D51", "settings-translation-page", "service-menu")
        XCTAssertFalse(keyboard.exists, "keyboard opened with the service menu")
        dismissReaderMenu()
        guard tap(button(beginning: "学习与 AI"), "学习与 AI"),
              tap(element("learning-daily-cap"), "每日上限"),
              wait(button("5 万"), "每日上限菜单") else { return }
        pause(1)
        attachFrame("D52", "settings-learning", "cap-menu")
        XCTAssertFalse(keyboard.exists, "keyboard opened with the cap menu")
    }

    private func dismissReaderMenu() {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.09)).tap()
        pause(0.6)
    }

    private func openTranslationPage(models: Bool = false) -> Bool {
        open(.text, pins: models ? ["translation.provider": "directAPI"] : [:])
        guard openSettings() else { return false }
        return tap(button(beginning: "翻译与 AI"), "翻译与 AI")
    }

    private func shootSubpages(_ pages: [(String, String)]) {
        for (row, name) in pages {
            guard needsShot("D52", name) else { continue }
            let models = name == "settings-models"
            guard openTranslationPage(models: models),
                  tap(models ? element("aiModelsLink") : button(beginning: row), row) else { continue }
            pause(1)
            shot("D52", name)
        }
    }

    func testSettingsPages() {
        eachAppearance {
            if openTranslationPage() {
                pause(1)
                shot("D51", "settings-translation-page")
                if !dark {
                    for page in 2...4 {
                        if !scroll(down: true) { break }
                        shot("D51", "settings-translation-page", "scroll-\(page)")
                    }
                }
            }
            shootSubpages([("学习与 AI", "settings-learning")])
        }
    }

    func testSettingsSubpages() {
        eachAppearance { shootSubpages([("离线资源", "settings-offline"), ("AI 大模型", "settings-models")]) }
    }

    // MARK: Comic

    private func tapBalloon() -> Bool {
        let page = element("comic-page")
        guard wait(page, "comic page") else { return false }
        page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        if card.waitForExistence(timeout: 30) { pause(1.5); return true }
        miss("comic balloon", "no window")
        return false
    }

    /// The comic card has a longer menu than a sentence. Scroll the popover,
    /// not the page behind it, until its last rows can receive a tap.
    private func comicMenuRow(_ target: XCUIElement, _ title: String) -> Bool {
        let anchors = ["复制译文", "AI 解读", "展开原文", "重新翻译", "调整范围", "返回"]
        for _ in 0..<3 {
            if target.exists && target.isHittable { return press(target, title) }
            let visible = anchors.map { button($0) }.filter { $0.exists && $0.isHittable }
            guard let row = visible.max(by: { $0.frame.midY < $1.frame.midY }) else { break }
            row.swipeUp()
            pause(0.55)
        }
        return press(target, title)
    }

    func testComicWindow() {
        comicShots(includeVision: true)
    }

    func testRetakeComicActions() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["JERREADER_U6_COMPLETED"] != nil)
        comicShots(includeVision: false)
    }

    private func comicShots(includeVision: Bool) {
        eachAppearance {
            if !includeVision || !dark || needsShot("D30", "comic-vision") {
                open(.comic, keyless: true)
                if tapBalloon() {
                    shot("D28", "comic-card")
                    if includeVision, more(), comicMenuRow(element("translation-menu-other"), "其他操作") {
                        shot("D28", "comic-card", "other")
                        if comicMenuRow(button("让 AI 看图"), "让 AI 看图") {
                            pause(1)
                            shot("D30", "comic-vision")
                        }
                    }
                }
            }
            open(.comic)
            if tapBalloon(), more(), comicMenuRow(element("translation-menu-other"), "其他操作"),
               comicMenuRow(button("这不是字"), "这不是字") {
                let undo = button(beginning: "撤销")
                if wait(undo, "notice") {
                    if needsShot("D06", "comic-notice") { attachFrame("D06", "comic-notice", "default") }
                    press(undo, "撤销")
                }
            }
            if !element("comic-select-box").isHittable { open(.comic) }
            if press(element("comic-select-box"), "框选识字") {
                shot("D05", "comic-progress")
            }
        }
    }

    func testComicNavigationAndSettings() {
        eachAppearance {
            open(.comic)
            if openNavigation() {
                shot("D14", "comic-nav")
                closeSheet()
            }
            if openSettings() {
                shot("D53", "comic-settings")
                if section("所有漫画默认") { shot("D53", "comic-settings", "defaults") }
            }
        }
    }

    func testComicPageTranslation() {
        eachAppearance {
            open(.comicSlow)
            guard press(element("comic-page-translate"), "整页翻译", timeout: 30),
                  wait(element("comic-page-translate-once"), "confirm") else { return }
            pause(1)
            shot("D27", "page-translate-confirm")
            if !dark {
                // This panel has no title bar; it is dragged by its title.
                let title = element("comic-page-translate-title")
                if wait(title, "confirm title") {
                    let from = title.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
                    from.press(forDuration: 0.1, thenDragTo: from.withOffset(CGVector(dx: 0, dy: -500)))
                    pause(1.5)
                    shot("D27", "page-translate-confirm", "large")
                }
            }
            element("comic-page-translate-once").tap()
            if !dark, wait(element("comic-page-translate-progress"), "progress") {
                shot("D05", "comic-progress", "translating")
            }
            if wait(element("comic-page-translate-toggle"), "translated page", timeout: 45) {
                pause(6)
                shot("D27", "page-translate-done")
            }
        }
    }

    func testComicAlreadyChinese() {
        eachAppearance {
            open(.comicChinese)
            if tapBalloon() {
                pause(1)
                shot("D24", "card-chinese")
            }
        }
    }

    // MARK: PDF

    /// The same lines as Android draws; `scanned` puts them on the page as a picture, with no text layer.
    private func writePDF(scanned: Bool) -> String? {
        let spec = fixture().pdf
        let bounds = CGRect(x: 0, y: 0, width: spec.width, height: spec.height)
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(scanned ? "u6-scan" : "u6-text")
        let url = folder.appendingPathComponent("page.pdf")
        let attributes: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: spec.fontSize), .foregroundColor: UIColor.black,
        ]
        func drawLines() {
            for (index, line) in spec.lines.enumerated() {
                (line as NSString).draw(at: CGPoint(x: spec.left, y: spec.top + Double(index) * spec.lineHeight),
                                        withAttributes: attributes)
            }
        }
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try UIGraphicsPDFRenderer(bounds: bounds).writePDF(to: url) { context in
                context.beginPage()
                guard scanned else { drawLines(); return }
                let format = UIGraphicsImageRendererFormat()
                format.scale = 3
                format.opaque = true
                let picture = UIGraphicsImageRenderer(size: bounds.size, format: format).image { drawing in
                    UIColor.white.setFill()
                    drawing.fill(bounds)
                    drawLines()
                }
                picture.draw(in: bounds)
            }
        } catch {
            miss("PDF", "could not write: \(error)")
            return nil
        }
        return url.path
    }

    /// Screen points on the fourth line or thereabouts of the fixture page.
    private let pdfPoints: [CGFloat] = [0.34, 0.31, 0.37, 0.40, 0.28]

    private func pdfPoint(_ dy: CGFloat) -> XCUICoordinate {
        app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: dy))
    }

    func testTextPDF() {
        guard let path = writePDF(scanned: false) else { return }
        eachAppearance {
            open(.pdf(path))
            if openSettings() {
                shot("D44", "settings-pdf")
                closeSheet()
            }
        }
    }

    func testScannedPDF() {
        guard let path = writePDF(scanned: true) else { return }
        eachAppearance {
            open(.pdf(path))
            for dy in pdfPoints {
                pdfPoint(dy).press(forDuration: 0.8)
                if app.menuItems["翻译"].waitForExistence(timeout: 3) || button("翻译").waitForExistence(timeout: 1) { break }
            }
            if app.menuItems["翻译"].exists || button("翻译").exists { shot("D54", "pdf-menu") }
            else { miss("D54", "no 翻译 menu") }
            open(.pdf(path))
            for dy in pdfPoints {
                pdfPoint(dy).tap()
                if app.staticTexts["正在识别本页文字…"].waitForExistence(timeout: 2) || card.exists { break }
            }
            shot("D55", "pdf-ocr")
            if wait(card, "window over the scanned page", timeout: 40) {
                pause(1.5)
                shot("D55", "pdf-ocr", "card")
            }
        }
    }

    // MARK: A book that cannot be opened

    func testOpenFailure() {
        eachAppearance {
            guard !dark else { return }  // The error page uses the same sample paper.
            // The seed's books are shelf records without files.
            launch()
            let book = button(beginning: "中日阅读练习")
            let title = text("中日阅读练习")
            if book.waitForExistence(timeout: 20) && book.isHittable { book.tap() }
            else if !tap(title, "a seed book") { return }
            if wait(button("返回书架"), "failure page", timeout: 30) {
                pause(1)
                let help = app.staticTexts.matching(NSPredicate(
                    format: "label CONTAINS %@ AND label CONTAINS %@ AND NOT (label CONTAINS %@)",
                    "保留书架记录", "备份与恢复", "删除"
                )).firstMatch
                XCTAssertTrue(help.waitForExistence(timeout: 4))
                shot("D02", "open-failed")
            }
        }
    }
}
