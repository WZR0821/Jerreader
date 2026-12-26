import Foundation

// Host test for 2.10.0's two shared reader rules: where the floating window goes
// (ReaderWindowPlacement) and what one tap does (ReaderTapArbitration), against
// shared/parity/reader_window_placement.json and reader_tap_arbitration.json,
// the same cases Android's ReaderWindowParityTest reads. Nothing leaves the Mac.
// Run from the repository root (safe_ios_validation.py host-test does), with the
// sources listed for the "reader-window" suite there.

@main
struct ReaderWindowTests {
    nonisolated(unsafe) static var failures = 0
    nonisolated(unsafe) static var checks = 0
    static let tolerance = 0.001

    static func fail(_ message: String) {
        failures += 1
        print("FAIL " + message)
    }

    static func expect(_ condition: Bool, _ message: @autoclosure () -> String) {
        checks += 1
        if !condition { fail(message()) }
    }

    static func load(_ name: String) -> [String: Any] {
        let url = URL(fileURLWithPath: "shared/parity/" + name)
        guard let data = try? Data(contentsOf: url),
              let fixture = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else {
            print("FAIL cannot read shared/parity/\(name) (run from the repository root)")
            exit(1)
        }
        return fixture
    }

    static func main() {
        let window = load("reader_window_placement.json")
        let windowCases = window["cases"] as? [[String: Any]] ?? []
        let windowDefaults = window["defaults"] as? [String: Any] ?? [:]
        expect(windowCases.count >= 20, "at least 20 placement cases")
        windowCases.forEach { checkPlacement($0, defaults: windowDefaults) }
        // 2.10.0 R2 (R1-窗口-4): windows with a fixed footer row, the same cases as Android's footerPlacementMatchesTheFixture.
        let footerCases = (window["footerCases"] as? [String: Any])?["cases"] as? [[String: Any]] ?? []
        expect(footerCases.count >= 3, "at least 3 footer cases")
        footerCases.forEach { checkPlacement($0, defaults: windowDefaults) }
        // 3.0.0 SPEC 9.8: dragging a bottom corner.
        let resizeCases = (window["resizeCases"] as? [String: Any])?["cases"] as? [[String: Any]] ?? []
        expect(resizeCases.count >= 8, "at least 8 resize cases")
        resizeCases.forEach(checkResize)

        let tap = load("reader_tap_arbitration.json")
        let tapCases = tap["cases"] as? [[String: Any]] ?? []
        let tapDefaults = tap["defaults"] as? [String: Any] ?? [:]
        expect(tapCases.count >= 20, "at least 20 tap cases")
        tapCases.forEach { checkTap($0, defaults: tapDefaults) }

        print("reader-window: \(checks) checks, \(failures) failures")
        exit(failures == 0 ? 0 : 1)
    }

    // MARK: JSON helpers

    static func number(_ value: Any?) -> Double? {
        if value is NSNull { return nil }
        return (value as? NSNumber)?.doubleValue
    }

    static func numbers(_ value: Any?) -> [Double]? {
        guard let array = value as? [Any] else { return nil }
        let result = array.compactMap { number($0) }
        return result.count == array.count ? result : nil
    }

    static func rect(_ value: Any?) -> ReaderWindowPlacement.Rect? {
        guard let n = numbers(value), n.count == 4 else { return nil }
        return .init(x: n[0], y: n[1], width: n[2], height: n[3])
    }

    static func bool(_ value: Any?) -> Bool? {
        if value is NSNull { return nil }
        return (value as? NSNumber)?.boolValue
    }

    static func string(_ value: Any?) -> String? {
        value as? String
    }

    // MARK: Placement

    static func checkPlacement(_ item: [String: Any], defaults: [String: Any]) {
        let name = item["name"] as? String ?? "?"
        var merged = defaults
        for (key, value) in item["input"] as? [String: Any] ?? [:] { merged[key] = value }
        guard let screen = numbers(merged["screen"]), screen.count == 2,
              let safe = rect(merged["safe"]),
              let focus = rect(merged["focus"]),
              let selection = rect(merged["selection"]),
              let kind = string(merged["kind"]).flatMap(ReaderWindowPlacement.Kind.init(rawValue:)),
              let contentHeight = number(merged["contentHeight"]),
              let headerHeight = number(merged["headerHeight"]),
              let lineHeight = number(merged["lineHeight"]),
              let expected = item["expected"] as? [String: Any],
              let expectedFrame = numbers(expected["frame"]), expectedFrame.count == 4
        else {
            fail("\(name): the case is malformed")
            return
        }
        var input = ReaderWindowPlacement.Input(
            screenWidth: screen[0],
            screenHeight: screen[1],
            safe: safe,
            focus: focus,
            selection: selection,
            vertical: bool(merged["vertical"]) ?? false,
            kind: kind,
            contentHeight: contentHeight,
            headerHeight: headerHeight,
            lineHeight: lineHeight,
            contentWidth: number(merged["contentWidth"]) ?? 240
        )
        input.lockedSide = string(merged["lockedSide"]).flatMap(ReaderWindowPlacement.Edge.init(rawValue:))
        input.lockedAnchor = string(merged["lockedAnchor"]).flatMap(ReaderWindowPlacement.Anchor.init(rawValue:))
        if let origin = numbers(merged["userOrigin"]), origin.count == 2 {
            input.userOrigin = .init(x: origin[0], y: origin[1])
        }
        input.prefersBelow = bool(merged["prefersBelow"])
        input.paragraph = bool(merged["paragraph"]) ?? false
        input.footerHeight = number(merged["footerHeight"]) ?? 0
        if let size = numbers(merged["userSize"]), size.count == 2 {
            input.userSize = .init(width: size[0], height: size[1])
        }

        let output = ReaderWindowPlacement.place(input)
        let actual = [output.frame.x, output.frame.y, output.frame.width, output.frame.height]
        for (index, label) in ["x", "y", "width", "height"].enumerated() {
            expect(abs(actual[index] - expectedFrame[index]) <= tolerance,
                   "\(name): frame \(label) \(actual[index]) expected \(expectedFrame[index])")
        }
        expect(output.edge.rawValue == string(expected["edge"]),
               "\(name): edge \(output.edge.rawValue) expected \(string(expected["edge"]) ?? "nil")")
        expect(output.anchor.rawValue == string(expected["anchor"]),
               "\(name): anchor \(output.anchor.rawValue) expected \(string(expected["anchor"]) ?? "nil")")
        expect(abs(output.bodyVisibleHeight - (number(expected["bodyVisibleHeight"]) ?? .nan)) <= tolerance,
               "\(name): body \(output.bodyVisibleHeight) expected \(String(describing: number(expected["bodyVisibleHeight"])))")
        expect(output.needsScroll == bool(expected["needsScroll"]),
               "\(name): needsScroll \(output.needsScroll)")
    }

    static func checkResize(_ item: [String: Any]) {
        let name = item["name"] as? String ?? "?"
        guard let start = rect(item["start"]),
              let corner = string(item["corner"]).flatMap(ReaderWindowPlacement.Corner.init(rawValue:)),
              let delta = numbers(item["delta"]), delta.count == 2,
              let safe = rect(item["safe"]),
              let screenWidth = number(item["screenWidth"]),
              let vertical = bool(item["vertical"]),
              let expected = rect((item["expected"] as? [String: Any])?["frame"])
        else {
            fail("\(name): the case is malformed")
            return
        }
        let bounds = ReaderWindowPlacement.movementBounds(safe: safe, screenWidth: screenWidth, vertical: vertical)
        let output = ReaderWindowPlacement.resized(start, corner: corner, dx: delta[0], dy: delta[1], bounds: bounds)
        let actual = [output.x, output.y, output.width, output.height]
        let wanted = [expected.x, expected.y, expected.width, expected.height]
        for (index, label) in ["x", "y", "width", "height"].enumerated() {
            expect(abs(actual[index] - wanted[index]) <= tolerance,
                   "\(name): resized \(label) \(actual[index]) expected \(wanted[index])")
        }
    }

    // MARK: Tap

    static func checkTap(_ item: [String: Any], defaults: [String: Any]) {
        let name = item["name"] as? String ?? "?"
        var merged = defaults
        for (key, value) in item["input"] as? [String: Any] ?? [:] { merged[key] = value }
        guard let expected = string((item["expected"] as? [String: Any])?["action"]) else {
            fail("\(name): the case is malformed")
            return
        }
        var input = ReaderTapArbitration.Input()
        input.windowOpen = bool(merged["windowOpen"]) ?? false
        input.inWindow = bool(merged["inWindow"]) ?? false
        input.outsideTapSetting = string(merged["outsideTapSetting"])
            .flatMap(ReaderTapArbitration.OutsideTapSetting.init(rawValue:)) ?? .closeOnly
        input.hasSelection = bool(merged["hasSelection"]) ?? false
        input.barsVisible = bool(merged["barsVisible"]) ?? false
        input.readingMode = string(merged["readingMode"])
            .flatMap(ReaderTapArbitration.ReadingMode.init(rawValue:)) ?? .paged
        input.vertical = bool(merged["vertical"]) ?? false
        input.pageDirection = string(merged["pageDirection"])
            .flatMap(ReaderTapArbitration.PageDirection.init(rawValue:)) ?? .leftToRight
        input.surface = string(merged["surface"])
            .flatMap(ReaderTapArbitration.Surface.init(rawValue:)) ?? .book
        input.x = number(merged["x"]) ?? 0
        input.startX = number(merged["startX"]) ?? input.x
        input.viewWidth = number(merged["viewWidth"]) ?? 0
        input.hit = string(merged["hit"]).flatMap(ReaderTapArbitration.Hit.init(rawValue:)) ?? .blank
        input.msSinceScrollEnd = number(merged["msSinceScrollEnd"])
        input.msSinceLongPress = number(merged["msSinceLongPress"])
        input.msSinceWindowClosed = number(merged["msSinceWindowClosed"])
        input.moved = bool(merged["moved"]) ?? false
        input.holdMs = number(merged["holdMs"]) ?? 0
        input.fingers = Int(number(merged["fingers"]) ?? 1)
        input.tapTranslate = bool(merged["tapTranslate"]) ?? false
        input.edgeTapNoPageTurn = bool(merged["edgeTapNoPageTurn"]) ?? false
        input.scrollPageTurnDisabled = bool(merged["scrollPageTurnDisabled"]) ?? true

        let actual = ReaderTapArbitration.decide(input).rawValue
        expect(actual == expected, "\(name): action \(actual) expected \(expected)")
    }
}
