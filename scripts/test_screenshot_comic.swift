import Foundation

// Host test for screenshot comics (2.6.0): sorting, crops, duplicates, blank
// pictures, overlaps and vertical-strip pages (ScreenshotComicRules.swift)
// against shared/parity/screenshot_comic.json, the same cases Android's
// ScreenshotComicParityTest runs: the same pictures drawn from the same ops,
// every result compared with the case's expected JSON, plus rules every result keeps.
// Run from the repository root (safe_ios_validation.py host-test does).
// `--emit <file>` also writes what every case gave, by section, as JSON.

@main
struct ScreenshotComicTests {
    static var checks = 0
    static var failures = 0

    static let sections = ["sort", "filenameTime", "naturalCompare", "signature", "blank", "solidCrop", "stableBands",
                           "fingerprint", "compare", "nearIdentical", "batch", "photoBatch", "overlap", "slice", "webtoon", "suggest",
                           "defaultWebtoon"]

    static func expect(_ condition: Bool, _ message: @autoclosure () -> String) {
        checks += 1
        if !condition {
            failures += 1
            print("FAIL " + message())
        }
    }

    // MARK: - JSON

    static func int(_ value: Any?) -> Int { (value as? NSNumber)?.intValue ?? 0 }
    static func ints(_ value: Any?) -> [Int] { (value as? [Any])?.map { int($0) } ?? [] }
    static func objects(_ value: Any?) -> [[String: Any]] { value as? [[String: Any]] ?? [] }
    static func strings(_ value: Any?) -> [String] { value as? [String] ?? [] }
    static func box(_ value: Any?) -> ScreenshotBox {
        let v = ints(value)
        return ScreenshotBox(x0: v[0], y0: v[1], x1: v[2], y1: v[3])
    }
    static func boxJSON(_ b: ScreenshotBox) -> [Int] { [b.x0, b.y0, b.x1, b.y1] }
    static func pagesJSON(_ pages: [ScreenshotPage]) -> [[[Int]]] {
        pages.map { $0.pieces.map { [$0.picture, $0.box.x0, $0.box.y0, $0.box.x1, $0.box.y1] } }
    }

    /// Both sides as Foundation objects after a JSON round trip, compared as such.
    static func same(_ expected: Any, _ actual: Any) -> Bool {
        guard let data = try? JSONSerialization.data(withJSONObject: ["v": actual], options: [.fragmentsAllowed]),
              let back = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let value = back["v"] else {
            return false
        }
        return (expected as AnyObject).isEqual(value as AnyObject)
    }

    static func describe(_ value: Any) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: ["v": value], options: [.sortedKeys, .fragmentsAllowed]),
              let text = String(data: data, encoding: .utf8) else { return "\(value)" }
        return String(text.dropFirst(5).dropLast())
    }

    static func fnv(_ bytes: [UInt8]) -> String {
        var hash: UInt32 = 0x811C_9DC5
        for byte in bytes {
            hash ^= UInt32(byte)
            hash = hash &* 16_777_619
        }
        let s = String(hash, radix: 16)
        return String(repeating: "0", count: 8 - s.count) + s
    }

    static func hex64(_ v: UInt64) -> String {
        let s = String(v, radix: 16)
        return String(repeating: "0", count: 16 - s.count) + s
    }

    static func load() -> [String: Any] {
        let url = URL(fileURLWithPath: "shared/parity/screenshot_comic.json")
        guard let data = try? Data(contentsOf: url),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            print("FAIL cannot read shared/parity/screenshot_comic.json (run from the repository root)")
            exit(1)
        }
        return object
    }

    // MARK: - Pictures

    struct Picture {
        var width: Int
        var height: Int
        var rgba: [UInt8]
        func channel(_ x: Int, _ y: Int, _ c: Int) -> Int { Int(rgba[(y * width + x) * 4 + c]) }
    }

    static func draw(_ specs: [[String: Any]]) -> [String: Picture] {
        var out: [String: Picture] = [:]
        for spec in specs {
            let w = int(spec["width"])
            let h = int(spec["height"])
            var px = [UInt8](repeating: 0, count: w * h * 4)
            for i in stride(from: 3, to: px.count, by: 4) { px[i] = 255 }
            func set(_ x: Int, _ y: Int, _ color: [Int]) {
                let i = (y * w + x) * 4
                for c in 0..<3 { px[i + c] = UInt8(truncatingIfNeeded: color[c]) }
            }
            func get(_ x: Int, _ y: Int, _ c: Int) -> Int { Int(px[(y * w + x) * 4 + c]) }
            for op in objects(spec["ops"]) {
                if op["fill"] != nil {
                    let color = ints(op["fill"])
                    for y in 0..<h { for x in 0..<w { set(x, y, color) } }
                } else if op["rect"] != nil && op["color"] != nil && op["copy"] == nil {
                    let r = ints(op["rect"])
                    let color = ints(op["color"])
                    for y in max(0, r[1])..<min(h, r[3]) { for x in max(0, r[0])..<min(w, r[2]) { set(x, y, color) } }
                } else if op["ellipse"] != nil {
                    let e = ints(op["ellipse"])
                    let color = ints(op["color"])
                    let a = e[2] - e[0]
                    let b = e[3] - e[1]
                    for y in 0..<h {
                        for x in 0..<w {
                            let dx: Int = 2 * x + 1 - e[0] - e[2]
                            let dy: Int = 2 * y + 1 - e[1] - e[3]
                            let left: Int = dx * dx * b * b + dy * dy * a * a
                            let right: Int = a * a * b * b
                            if left <= right { set(x, y, color) }
                        }
                    }
                } else if op["blocks"] != nil {
                    let r = ints(op["blocks"])
                    let cell = int(op["cell"])
                    let seed = int(op["seed"])
                    let colors = (op["colors"] as? [Any] ?? []).map { ints($0) }
                    for y in max(0, r[1])..<min(h, r[3]) {
                        for x in max(0, r[0])..<min(w, r[2]) {
                            let cx = (x - r[0]) / cell
                            let cy = (y - r[1]) / cell
                            let n: Int = (cx * 131 + cy * 197 + cx * cy * 17 + seed * 7919) % 1009
                            set(x, y, colors[n % colors.count])
                        }
                    }
                } else if let name = op["copy"] as? String {
                    let src = out[name]!
                    let from = ints(op["from"])
                    let r = ints(op["rect"])
                    for y in r[1]..<r[3] {
                        for x in r[0]..<r[2] {
                            let sx = from[0] + x - r[0]
                            let sy = from[1] + y - r[1]
                            set(x, y, (0..<3).map { src.channel(sx, sy, $0) })
                        }
                    }
                } else if let name = op["scale"] as? String {
                    let src = out[name]!
                    for y in 0..<h {
                        for x in 0..<w { set(x, y, (0..<3).map { (c: Int) -> Int in src.channel(x * src.width / w, y * src.height / h, c) }) }
                    }
                } else if op["gradient"] != nil {
                    let r = ints(op["gradient"])
                    let from = ints(op["from"])
                    let to = ints(op["to"])
                    let steps: Int = max(1, r[3] - r[1] - 1)
                    for y in r[1]..<r[3] {
                        let step: Int = y - r[1]
                        var color: [Int] = []
                        for c in 0..<3 {
                            let delta: Int = (to[c] - from[c]) * step / steps
                            color.append(from[c] + delta)
                        }
                        for x in r[0]..<r[2] { set(x, y, color) }
                    }
                } else if op["noise"] != nil {
                    let amplitude = int(op["noise"])
                    let seed = int(op["seed"])
                    let r = op["rect"] != nil ? ints(op["rect"]) : [0, 0, w, h]
                    for y in r[1]..<r[3] {
                        for x in r[0]..<r[2] {
                            let n: Int = (x * 131 + y * 197 + x * y * 17 + seed * 7919) % 1009
                            let offset: Int = n % (2 * amplitude + 1) - amplitude
                            set(x, y, (0..<3).map { (c: Int) -> Int in max(0, min(255, get(x, y, c) + offset)) })
                        }
                    }
                } else {
                    print("FAIL unknown op \(op)")
                    exit(1)
                }
            }
            out[spec["name"] as! String] = Picture(width: w, height: h, rgba: px)
        }
        return out
    }

    // MARK: - Results

    static func digest(_ s: ScreenshotSignature) -> [String: Any] {
        ["size": [s.width, s.height, s.bins, s.bands], "pixelHash": hex64(s.pixelHash), "rowMean": fnv(s.rowMean),
         "rowSpread": fnv(s.rowSpread), "columnMean": fnv(s.columnMean), "columnSpread": fnv(s.columnSpread),
         "thumb": fnv(s.thumb.map { UInt8(truncatingIfNeeded: $0) })]
    }

    static func printJSON(_ f: ScreenshotFingerprint) -> [String: Any] {
        ["horizontal": hex64(f.horizontal), "vertical": hex64(f.vertical), "thumbSize": [f.thumbWidth, f.thumbHeight],
         "thumb": fnv(f.thumb.map { UInt8(truncatingIfNeeded: $0) })]
    }

    /// Pages hold every row of `pieces` once, in order; each page within the height rules but the last of a strip.
    static func checkPages(_ label: String, _ pieces: [ScreenshotPiece], _ pages: [ScreenshotPage]) {
        var wanted: [[Int]] = []
        for p in pieces { for y in p.box.y0..<p.box.y1 { wanted.append([p.picture, y]) } }
        var got: [[Int]] = []
        for page in pages { for p in page.pieces { for y in p.box.y0..<p.box.y1 { got.append([p.picture, y]) } } }
        expect(got == wanted, "\(label): pages do not hold the pieces' rows once in order")
        var k = 0
        while k < pages.count {
            let width = pages[k].pieces[0].box.width
            var end = k
            while end + 1 < pages.count && pages[end + 1].pieces[0].box.width == width { end += 1 }
            let minimum = max(1, width * ScreenshotComicRules.pageMinPercent / 100)
            let most = max(minimum, width * ScreenshotComicRules.pageMaxPercent / 100)
            for i in k...end {
                let h = pages[i].height
                expect(h <= most || end == k, "\(label): page \(i) is \(h) rows (most \(most))")
                expect(h >= width * ScreenshotComicRules.pageMinPercent / 100 || i == end, "\(label): page \(i) is \(h) rows, too short")
            }
            k = end + 1
        }
    }

    static func actualResults(_ root: [String: Any]) -> [String: [Any]] {
        let pictures = draw(objects(root["pictures"]))
        var sigs: [String: ScreenshotSignature] = [:]
        func sig(_ name: String) -> ScreenshotSignature {
            if let s = sigs[name] { return s }
            let p = pictures[name]!
            let s = ScreenshotComicRules.signature(width: p.width, height: p.height, rgba: p.rgba)
            sigs[name] = s
            return s
        }
        var out: [String: [Any]] = [:]

        out["sort"] = objects(root["sort"]).map { c -> Any in
            let items = objects(c["items"]).map {
                ScreenshotSortItem(fileName: $0["fileName"] as! String,
                                   captureTimeMillis: ($0["captureTime"] as? NSNumber).map { $0.int64Value },
                                   selectionIndex: int($0["selection"]))
            }
            let order = ScreenshotComicRules.sortOrder(items)
            expect(order.sorted() == Array(items.indices), "sort \(c["name"] ?? ""): not a permutation")
            return order
        }
        out["filenameTime"] = objects(root["filenameTime"]).map { c -> Any in
            ScreenshotComicRules.filenameTime(c["name"] as! String).map { String($0) as Any } ?? NSNull()
        }
        out["naturalCompare"] = objects(root["naturalCompare"]).map { c -> Any in
            let a = c["a"] as! String
            let b = c["b"] as! String
            let ab = ScreenshotComicRules.naturalCompare(a, b)
            expect(ab == -ScreenshotComicRules.naturalCompare(b, a), "naturalCompare \(a) / \(b) is not antisymmetric")
            return ab
        }
        out["signature"] = objects(root["signature"]).map { digest(sig($0["picture"] as! String)) }
        out["blank"] = objects(root["blank"]).map { ScreenshotComicRules.blankKind(sig($0["picture"] as! String)).rawValue }
        out["solidCrop"] = objects(root["solidCrop"]).map { c -> Any in
            let within = box(c["within"])
            let got = ScreenshotComicRules.solidCrop(sig(c["picture"] as! String), within: within)
            expect(got.x0 >= within.x0 && got.y0 >= within.y0 && got.x1 <= within.x1 && got.y1 <= within.y1 && !got.isEmpty,
                   "solidCrop \(c["picture"] ?? ""): \(got) leaves \(within)")
            return boxJSON(got)
        }
        out["stableBands"] = objects(root["stableBands"]).map { c -> Any in
            let bands = ScreenshotComicRules.stableBands(strings(c["pictures"]).map { sig($0) })
            return [bands.top, bands.bottom]
        }
        out["fingerprint"] = objects(root["fingerprint"]).map { c -> Any in
            printJSON(ScreenshotComicRules.fingerprint(sig(c["picture"] as! String), box: box(c["box"])))
        }
        out["compare"] = objects(root["compare"]).map { c -> Any in
            let a = ScreenshotComicRules.fingerprint(sig(c["a"] as! String), box: box(c["boxA"]))
            let b = ScreenshotComicRules.fingerprint(sig(c["b"] as! String), box: box(c["boxB"]))
            let relation = ScreenshotComicRules.compareFingerprints(a, b)
            expect(relation == ScreenshotComicRules.compareFingerprints(b, a), "compare \(c["b"] ?? ""): not symmetric")
            return ["relation": relation.rawValue, "distance": ScreenshotComicRules.hashDistance(a, b)] as [String: Any]
        }
        out["nearIdentical"] = objects(root["nearIdentical"]).map {
            ScreenshotComicRules.nearIdentical(sig($0["a"] as! String), sig($0["b"] as! String))
        }
        func batchResult(_ c: [String: Any], mode: ScreenshotBatchMode) -> Any {
            let names = strings(c["pictures"])
            let existing = objects(c["existing"]).map { e -> ScreenshotFingerprint in
                let s = sig(e["picture"] as! String)
                return ScreenshotComicRules.fingerprint(s, box: .full(width: s.width, height: s.height))
            }
            let known = ((c["knownBands"] as? [Any]) ?? []).map { value -> ScreenshotSizeBands in
                let v = ints(value)
                return ScreenshotSizeBands(width: v[0], height: v[1], bands: ScreenshotBands(top: v[2], bottom: v[3]))
            }
            let batch = ScreenshotComicRules.analyzeBatch(names.map { sig($0) }, existing: existing, knownBands: known, mode: mode)
            let label = c["name"] as? String ?? ""
            for (i, item) in batch.items.enumerated() {
                let s = sig(names[i])
                let b = item.box
                expect(!b.isEmpty && b.x0 >= 0 && b.y0 >= 0 && b.x1 <= s.width && b.y1 <= s.height,
                       "batch \(label) #\(i): box \(b) outside the picture")
                let u = item.unifiedBox
                expect(u.x0 <= b.x0 && u.y0 <= b.y0 && u.x1 >= b.x1 && u.y1 >= b.y1, "batch \(label) #\(i): unified \(u) does not hold \(b)")
            }
            return [
                "items": batch.items.map { item -> [String: Any] in
                    ["blank": item.blank.rawValue, "box": boxJSON(item.box), "unified": boxJSON(item.unifiedBox),
                     "duplicate": item.duplicate.rawValue, "duplicateOf": item.duplicateOf,
                     "duplicateOfExisting": item.duplicateOfExisting, "overlap": item.overlap]
                },
                "suggestWebtoon": batch.suggestWebtoon,
                "bands": batch.bands.map { [$0.width, $0.height, $0.bands.top, $0.bands.bottom] }
            ] as [String: Any]
        }
        out["batch"] = objects(root["batch"]).map { batchResult($0, mode: .screenshot) }
        // Photo pages (2.10.0): the same result shape; the case says "mode": "photo".
        out["photoBatch"] = objects(root["photoBatch"]).map { c -> Any in
            expect(c["mode"] as? String == "photo", "photoBatch \(c["name"] ?? ""): mode is not photo")
            let result = batchResult(c, mode: .photo)
            let names = strings(c["pictures"])
            let items = (result as? [String: Any])?["items"] as? [[String: Any]] ?? []
            for (i, item) in items.enumerated() {
                let s = sig(names[i])
                expect(boxJSON(.full(width: s.width, height: s.height)) == item["box"] as? [Int]
                    && item["unified"] as? [Int] == item["box"] as? [Int],
                       "photoBatch \(c["name"] ?? "") #\(i): box is not the whole picture")
                expect(item["duplicate"] as? String != "identical", "photoBatch \(c["name"] ?? "") #\(i): identical in photo mode")
                expect(item["overlap"] as? Int == 0, "photoBatch \(c["name"] ?? "") #\(i): overlap in photo mode")
            }
            return result
        }
        out["overlap"] = objects(root["overlap"]).map { c -> Any in
            let boxA = box(c["boxA"])
            let boxB = box(c["boxB"])
            let o = ScreenshotComicRules.overlap(sig(c["a"] as! String), boxA, sig(c["b"] as! String), boxB)
            expect(o >= 0 && o <= min(boxA.height, boxB.height), "overlap \(c["b"] ?? ""): \(o) out of range")
            return o
        }
        out["slice"] = objects(root["slice"]).map { c -> Any in
            let names = strings(c["pictures"])
            let pieces = ((c["pieces"] as? [Any]) ?? []).map { value -> ScreenshotPiece in
                let v = ints(value)
                return ScreenshotPiece(picture: v[0], box: ScreenshotBox(x0: v[1], y0: v[2], x1: v[3], y1: v[4]))
            }
            let pages = ScreenshotComicRules.slicePages(names.map { sig($0) }, pieces)
            checkPages("slice \(c["name"] ?? "")", pieces, pages)
            return pagesJSON(pages)
        }
        out["webtoon"] = objects(root["webtoon"]).map { c -> Any in
            let names = strings(c["pictures"])
            let boxes = ((c["boxes"] as? [Any]) ?? []).map { box($0) }
            let previous = c["previous"] as? [String: Any]
            let plan = ScreenshotComicRules.planWebtoon(names.map { sig($0) }, boxes: boxes,
                                                        previous: previous.map { sig($0["picture"] as! String) },
                                                        previousBox: previous.map { box($0["box"]) })
            var pieces: [ScreenshotPiece] = []
            for (i, b) in boxes.enumerated() where plan.overlaps[i] < b.height {
                pieces.append(ScreenshotPiece(picture: i, box: ScreenshotBox(x0: b.x0, y0: b.y0 + plan.overlaps[i], x1: b.x1, y1: b.y1)))
            }
            checkPages("webtoon \(c["name"] ?? "")", pieces, plan.pages)
            return ["overlaps": plan.overlaps, "pages": pagesJSON(plan.pages)] as [String: Any]
        }
        out["suggest"] = objects(root["suggest"]).map { c -> Any in
            ScreenshotComicRules.suggestWebtoon(((c["boxes"] as? [Any]) ?? []).map { box($0) }, overlaps: ints(c["overlaps"]))
        }
        out["defaultWebtoon"] = objects(root["defaultWebtoon"]).map { c -> Any in
            let sizes = ((c["sizes"] as? [Any]) ?? []).map { value -> (width: Int, height: Int) in
                let v = ints(value)
                return (width: v[0], height: v[1])
            }
            return ScreenshotComicRules.defaultToWebtoon(sizes)
        }
        return out
    }

    static func main() {
        let arguments = CommandLine.arguments
        let root = load()
        let actual = actualResults(root)
        for section in sections {
            let cases = objects(root[section])
            let got = actual[section] ?? []
            expect(!cases.isEmpty, "\(section): no cases")
            expect(cases.count == got.count, "\(section): \(got.count) results for \(cases.count) cases")
            for (k, c) in cases.enumerated() where k < got.count {
                let label = "\(section) \(c["name"] as? String ?? String(k))"
                guard let want = c["expected"] else {
                    expect(false, "\(label): no expected value")
                    continue
                }
                expect(same(want, got[k]), "\(label): got \(describe(got[k])), expected \(describe(want))")
            }
        }
        if let flag = arguments.firstIndex(of: "--emit"), flag + 1 < arguments.count {
            let data = try! JSONSerialization.data(withJSONObject: actual, options: [.prettyPrinted, .sortedKeys])
            try! data.write(to: URL(fileURLWithPath: arguments[flag + 1]))
        }
        print("screenshot-comic: \(checks - failures) of \(checks) checks passed")
        exit(failures == 0 ? 0 : 1)
    }
}
