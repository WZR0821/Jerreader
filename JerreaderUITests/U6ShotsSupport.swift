import XCTest

/// 3.0.0 U6 page-by-page screenshots, the base every area's test class extends. Android's twin is
/// androidTest parity/U6ShotsSupport.kt; how to add a page is written in out/shots/样板说明.md.
///
/// A step that cannot find its control records a miss, the frame is skipped and the walk goes on. The misses
/// are attached as `shot-misses` and fail the test at the end. Run on the 430x932 pt simulator.
@MainActor
class U6ShotsCase: XCTestCase {
    var app: XCUIApplication!
    /// Set by `eachAppearance`; frames of the dark pass get `-dark` after the state.
    private(set) var dark = false
    private var misses: [String] = []
    private var taken = 0

    override func setUp() async throws {
        continueAfterFailure = true
        executionTimeAllowance = 240
        misses = []
        taken = 0
    }

    override func tearDown() async throws {
        app?.terminate()
        XCUIDevice.shared.appearance = .light
        let note = "frames \(taken); misses \(misses.count)\n" + misses.joined(separator: "\n")
        let attachment = XCTAttachment(string: note)
        attachment.name = "shot-misses"
        attachment.lifetime = .keepAlways
        add(attachment)
        XCTAssertTrue(misses.isEmpty, note)
    }

    // MARK: Launch

    /// The body once in light and once in dark.
    func eachAppearance(_ body: () -> Void) {
        for night in [false, true] {
            dark = night
            XCUIDevice.shared.appearance = night ? .dark : .light
            body()
        }
    }

    private static func seedText() -> String {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("shared/parity/u6-shots-seed.json")
        do { return try String(contentsOf: url, encoding: .utf8) }
        catch { XCTFail("u6-shots-seed.json: \(error)"); return "" }
    }

    /// Starts the app again on the seed. `pins` are UserDefaults values held by the launch arguments: they win over
    /// whatever the app writes, so leave out a key the walk itself switches.
    func launch(_ arguments: [String] = [], pins: [String: String] = [:], environment: [String: String] = [:]) {
        app?.terminate()
        app = XCUIApplication()
        var values: [String: String] = [
            "AppleLanguages": "(zh-Hans)", "AppleLocale": "zh_CN", "ApplePersistenceIgnoreState": "YES",
            "appearance.theme-color": "ocean", "appearance.mode": dark ? "dark" : "light",
            "appearance.backdrop-glow": "YES",
            "reader.defaults.theme": "light", "reader.defaults.readingMode": "paginated",
            "reader.defaults.fontFamily": "serif", "reader.defaults.fontPointSize": "17",
            "reader.defaults.lineHeight": "1.4", "reader.defaults.paragraphSpacing": "0",
            "reader.defaults.pageMargins": "1", "reader.verticalMargins": "1", "reader.showsProgress": "YES",
            "reader.defaults.appliesToExistingBooks": "NO",
            "reader.defaults.customBackgroundHex": "", "reader.defaults.customSelectionColorHex": "",
            "translation.provider": "apple",
            "learning.proactivity": "normal", "learning.dailyTokenCap": "200000", "learning.sentencesConsent": "NO",
            "review.reminder.enabled": "NO", "review.reminder.hour": "20", "review.reminder.minute": "0",
            "backup.automatic.enabled": "NO", "backup.automatic.intervalDays": "7", "backup.retention.days": "30",
            "backup.retention.maximumCount": "5", "cache.translation.maxEntries": "5000",
        ]
        values.merge(pins) { _, new in new }
        app.launchArguments = ["--jerreader-learning-ui-fixture"] + (dark ? ["--jerreader-learning-ui-dark"] : []) + arguments
        for key in values.keys.sorted() { app.launchArguments += ["-" + key, values[key]!] }
        app.launchEnvironment = ["JERREADER_U6_SEED": Self.seedText(), "TZ": "Asia/Tokyo"]
        app.launchEnvironment.merge(environment) { _, new in new }
        app.launch()
    }

    // MARK: Finding and moving

    func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    func button(_ label: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label == %@", label)).firstMatch
    }

    func button(beginning label: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
    }

    func text(_ label: String) -> XCUIElement {
        app.staticTexts.matching(NSPredicate(format: "label == %@", label)).firstMatch
    }

    @discardableResult
    func wait(_ target: XCUIElement, _ what: String, timeout: TimeInterval = 8) -> Bool {
        if target.waitForExistence(timeout: timeout) { return true }
        miss(what, "not found")
        return false
    }

    /// Scrolls down to the control if need be, then taps it.
    @discardableResult
    func tap(_ target: XCUIElement, _ what: String) -> Bool {
        guard reveal(target, what) else { return false }
        target.tap()
        return true
    }

    /// A switch is tapped at its right end: the middle of a form row does not toggle it.
    @discardableResult
    func toggle(_ target: XCUIElement, _ what: String) -> Bool {
        guard reveal(target, what) else { return false }
        target.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        return true
    }

    @discardableResult
    func reveal(_ target: XCUIElement, _ what: String, swipes: Int = 14) -> Bool {
        _ = target.waitForExistence(timeout: 4)
        for _ in 0..<swipes {
            if target.exists && target.isHittable { return true }
            // Above the screen: go back up; otherwise on down.
            if target.exists && target.frame.midY < app.frame.height * 0.2 { scroll(down: false) }
            else if !scroll(down: true) { break }
        }
        if target.exists && target.isHittable { return true }
        miss(what, "not reachable")
        return false
    }

    /// One drag of under half a screen, held at the end so that it does not fling. False when nothing moved.
    @discardableResult
    func scroll(down: Bool = true, distance: CGFloat = 0.45) -> Bool {
        let before = XCUIScreen.main.screenshot().pngRepresentation
        let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: down ? 0.72 : 0.72 - distance))
        let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: down ? 0.72 - distance : 0.72))
        from.press(forDuration: 0.05, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.3)
        Thread.sleep(forTimeInterval: 0.6)
        return XCUIScreen.main.screenshot().pngRepresentation != before
    }

    /// Brings a section's header into the upper third (or as far up as the page goes).
    @discardableResult
    func section(_ title: String, swipes: Int = 16) -> Bool {
        let header = text(title)
        for _ in 0..<swipes {
            if header.exists && header.frame.minY < app.frame.height * 0.36 { return true }
            let near = header.exists && header.frame.minY < app.frame.height * 0.7
            if !scroll(down: true, distance: near ? 0.2 : 0.45) { break }
        }
        if header.exists && header.isHittable { return true }
        miss(title, "section not reached")
        return false
    }

    /// Closes a dialog by its declining button, or a menu by a touch outside it.
    func cancel() {
        if let found = ["取消", "先不用"].map({ button($0) }).first(where: { $0.exists && $0.isHittable }) { found.tap() }
        else { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.07)).tap() }
        Thread.sleep(forTimeInterval: 0.6)
    }

    func back() {
        let button = app.navigationBars.buttons.element(boundBy: 0)
        if button.waitForExistence(timeout: 5) { button.tap() } else { miss("back", "no back button") }
    }

    // MARK: Frames

    func miss(_ page: String, _ why: String) {
        misses.append("\(page)\(dark ? " (dark)" : ""): \(why)")
    }

    /// `<id>-<name>__<state>[-dark]__ios`, the whole screen. The dark pass keeps `default` frames only, unless
    /// `darkToo` says the colours of this state differ.
    func shot(_ id: String, _ name: String, _ state: String = "default", darkToo: Bool = false) {
        if dark && state != "default" && !darkToo { return }
        // The tab bar shrinks a few seconds after the last touch; open it so that timing does not show.
        let bead = element("home-bead")
        if bead.exists && bead.isHittable { bead.tap() }
        Thread.sleep(forTimeInterval: 0.7)
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = "\(id)-\(name)__\(state)\(dark ? "-dark" : "")__ios"
        attachment.lifetime = .keepAlways
        add(attachment)
        taken += 1
    }
}
