import Foundation

// Host test for 3.0.0's chapter ruler rules (ReaderRuler) against
// shared/parity/reader_ruler.json, the same cases Android's
// ReaderRulerParityTest reads. Nothing leaves the Mac. Run from the repository
// root (safe_ios_validation.py host-test does), with the sources listed for
// the "reader-ruler" suite there.

@main
struct ReaderRulerTests {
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

    static func main() {
        let url = URL(fileURLWithPath: "shared/parity/reader_ruler.json")
        guard let data = try? Data(contentsOf: url),
              let fixture = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let groups = fixture["cases"] as? [String: Any]
        else {
            print("FAIL cannot read shared/parity/reader_ruler.json (run from the repository root)")
            exit(1)
        }
        let bookmarks = groups["bookmark"] as? [[String: Any]] ?? []
        expect(bookmarks.count == 8, "bookmark cases")
        for item in bookmarks {
            let sample = PageBookmark.frame(marked: item["marked"] as! Bool, change: item["change"] as! Int, ms: item["ms"] as! Int)
            expect(sample.length == number(item["length"]) && sample.tip == 0, "bookmark length or tip")
        }
        var count = 0
        for (group, check) in [
            ("scale", checkScale), ("marks", checkMarks), ("chapter", checkChapter),
            ("crossed", checkCrossed), ("percent", checkPercent), ("drag", checkDrag),
            ("riffle", checkRiffle), ("origin", checkOrigin)
        ] as [(String, ([String: Any]) -> Void)] {
            let cases = groups[group] as? [[String: Any]] ?? []
            expect(!cases.isEmpty, "no \(group) cases")
            count += cases.count
            cases.forEach(check)
        }
        expect(count >= 63, "at least 63 ruler cases, found \(count)")

        print("reader-ruler: \(count) cases, \(checks) checks, \(failures) failures")
        exit(failures == 0 ? 0 : 1)
    }

    // MARK: JSON helpers

    static func number(_ value: Any?) -> Double? {
        if value is NSNull { return nil }
        return (value as? NSNumber)?.doubleValue
    }

    static func numbers(_ value: Any?) -> [Double] {
        (value as? [Any] ?? []).compactMap { number($0) }
    }

    static func bool(_ value: Any?) -> Bool {
        (value as? NSNumber)?.boolValue ?? false
    }

    static func objects(_ value: Any?) -> [[String: Any]] {
        value as? [[String: Any]] ?? []
    }

    static func close(_ a: Double, _ b: Double) -> Bool { abs(a - b) <= tolerance }

    // MARK: Groups

    static func checkScale(_ item: [String: Any]) {
        let finger = number(item["finger"]) ?? .nan
        for pair in item["cells"] as? [[Any]] ?? [] {
            let cell = Int(number(pair[0]) ?? -1)
            let actual = ReaderRuler.scale(cell: cell, finger: finger)
            expect(close(actual, number(pair[1]) ?? .nan), "scale \(finger) cell \(cell): \(actual)")
            expect(ReaderRuler.scale(cell: cell, finger: nil) == 1, "scale idle cell \(cell)")
        }
    }

    static func checkMarks(_ item: [String: Any]) {
        let outline = objects(item["outline"]).map {
            ReaderRuler.OutlineEntry(depth: Int(number($0["depth"]) ?? 0), start: number($0["start"]))
        }
        let actual = ReaderRuler.marks(outline)
        let expected = numbers(item["ticks"]).map { Int($0) }
        expect(actual == expected, "marks \(item["name"] ?? "?"): \(actual) expected \(expected)")
    }

    static func checkChapter(_ item: [String: Any]) {
        let progression = number(item["progression"]) ?? .nan
        let actual = ReaderRuler.chapterIndex(starts: numbers(item["starts"]), progression: progression)
        let expected = number(item["index"]).map { Int($0) }
        expect(actual == expected, "chapter \(progression): \(String(describing: actual))")
    }

    static func checkCrossed(_ item: [String: Any]) {
        let from = number(item["from"]) ?? .nan
        let to = number(item["to"]) ?? .nan
        let actual = ReaderRuler.crossesChapter(starts: numbers(item["starts"]), from: from, to: to)
        expect(actual == bool(item["haptic"]), "crossed \(from) \(to): \(actual)")
    }

    static func checkPercent(_ item: [String: Any]) {
        let progression = number(item["progression"]) ?? .nan
        let tip = number(item["tipCentre"]) ?? .nan
        expect(ReaderRuler.percent(progression) == Int(number(item["percent"]) ?? -1), "percent \(progression)")
        expect(ReaderRuler.tick(progression) == Int(number(item["tick"]) ?? -1), "tick \(progression)")
        expect(close(ReaderRuler.tipCentre(progression), tip), "tipCentre \(progression)")
        expect(close(ReaderRuler.tipCentre(progression, mirrored: true), 1 - tip), "tipCentre mirrored \(progression)")
    }

    static func checkDrag(_ item: [String: Any]) {
        let name = item["name"] as? String ?? "?"
        let width = number(item["width"]) ?? .nan
        let mirrored = bool(item["mirrored"])
        let xs = numbers(item["x"])
        let grab = ReaderRuler.grab(
            width: width, value: number(item["value"]) ?? .nan, mirrored: mirrored, startX: xs[0]
        )
        expect((grab != nil) == bool(item["grabs"]), "drag \(name): grabs \(grab != nil)")
        let actual = grab.map { grab in
            xs.dropFirst().map { ReaderRuler.dragValue(width: width, grab: grab, mirrored: mirrored, x: $0) }
        } ?? []
        let expected = numbers(item["values"])
        expect(actual.count == expected.count && zip(actual, expected).allSatisfy(close),
               "drag \(name): \(actual) expected \(expected)")
    }

    static func checkRiffle(_ item: [String: Any]) {
        let name = item["name"] as? String ?? "?"
        let samples = objects(item["samples"]).map { (ms: number($0["ms"]) ?? .nan, cell: number($0["cell"]) ?? .nan) }
        var state = ReaderRuler.Riffle(cell: samples[0].cell)
        var still = state
        var actual: [String] = []
        for sample in samples.dropFirst() {
            let step = ReaderRuler.riffle(state, ms: sample.ms, cell: sample.cell)
            state = step.state
            if let back = step.sheetTurnsBack { actual.append("\(sample.ms) \(back)") }
            let reduced = ReaderRuler.riffle(still, ms: sample.ms, cell: sample.cell, reduceMotion: true)
            still = reduced.state
            expect(reduced.sheetTurnsBack == nil, "riffle \(name): a sheet with reduced motion")
        }
        let expected = objects(item["sheets"]).map { "\(number($0["ms"]) ?? .nan) \(bool($0["back"]))" }
        expect(actual == expected, "riffle \(name): \(actual) expected \(expected)")
    }

    static func checkOrigin(_ item: [String: Any]) {
        let name = item["name"] as? String ?? "?"
        var here = number(item["start"]) ?? .nan
        var state = ReaderRuler.Origin()
        var actual: [Int?] = []
        for event in objects(item["events"]) {
            switch event["kind"] as? String {
            case "drag":
                let to = number(event["to"]) ?? .nan
                state = ReaderRuler.dragged(state, from: here, to: to)
                here = to
                expect(ReaderRuler.originPercent(state, here: here, dragging: true) == nil,
                       "origin \(name): shown while dragging")
            case "page":
                state = ReaderRuler.pageTurned(state)
            case "return":
                here = state.place ?? here
                state = ReaderRuler.Origin()
            case "close":
                state = ReaderRuler.Origin()
            default:
                fail("origin \(name): unknown event")
            }
            actual.append(ReaderRuler.originPercent(state, here: here))
        }
        let expected = (item["shown"] as? [Any] ?? []).map { number($0).map { Int($0) } }
        expect(actual == expected, "origin \(name): \(actual) expected \(expected)")
    }
}
