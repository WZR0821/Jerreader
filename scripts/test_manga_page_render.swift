import Foundation

// Host test for whole-page comic translation (2.5.0): erasing the source text
// (MangaPageEraser.swift) and typesetting the translation
// (MangaPageTypesetter.swift) against shared/parity/manga_erase.json and
// manga_typeset.json, the same cases Android's MangaPageRenderParityTest runs.
// Run from the repository root (safe_ios_validation.py host-test does).
// `--emit <file>` also writes what every case gave, by name, as JSON: the
// source of a new case's "expected".

@main
struct MangaPageRenderTests {
    static var checks = 0
    static var failures = 0
    static var emitted: [String: Any] = [:]

    static func expect(_ condition: Bool, _ message: @autoclosure () -> String) {
        checks += 1
        if !condition {
            failures += 1
            print("FAIL " + message())
        }
    }

    static func load(_ name: String) -> [String: Any] {
        let url = URL(fileURLWithPath: "shared/parity/" + name)
        guard let data = try? Data(contentsOf: url),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            print("FAIL cannot read shared/parity/" + name + " (run from the repository root)")
            exit(1)
        }
        return object
    }

    // MARK: - JSON

    static func number(_ value: Any?) -> Double? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        return number.doubleValue
    }

    static func int(_ value: Any?) -> Int? { number(value).map { Int($0) } }

    static func ints(_ value: Any?) -> [Int] { (value as? [Any])?.compactMap { int($0) } ?? [] }

    static func objects(_ value: Any?) -> [[String: Any]] { value as? [[String: Any]] ?? [] }

    static func rows(_ value: Any?) -> [String] { value as? [String] ?? [] }

    static func span(_ value: Any?) -> MangaEraseSpan {
        let v = ints(value)
        return MangaEraseSpan(x0: v[0], y0: v[1], x1: v[2], y1: v[3])
    }

    /// Rows of 0/1 (or label digits) as a flat array, and the row length.
    static func grid(_ rows: [String]) -> (values: [Int], width: Int) {
        var values: [Int] = []
        for row in rows {
            for character in row { values.append(Int(String(character)) ?? 0) }
        }
        return (values, rows.first?.count ?? 0)
    }

    static func rowStrings(_ mask: [UInt8], width: Int) -> [String] {
        guard width > 0 else { return [] }
        var out: [String] = []
        var index = 0
        while index < mask.count {
            out.append(mask[index ..< index + width].map { String($0) }.joined())
            index += width
        }
        return out
    }

    // MARK: - Drawing

    /// Whether pixel (x, y) is in a shape: rect / ellipse / all.
    static func contains(_ shape: [String: Any], _ x: Int, _ y: Int) -> Bool {
        if shape["all"] as? Bool == true { return true }
        if let rect = shape["rect"] {
            let r = ints(rect)
            return x >= r[0] && x < r[2] && y >= r[1] && y < r[3]
        }
        if let ellipse = shape["ellipse"] {
            let e = ints(ellipse)
            let a = e[2] - e[0], b = e[3] - e[1]
            let dx = 2 * x + 1 - e[0] - e[2], dy = 2 * y + 1 - e[1] - e[3]
            return dx * dx * b * b + dy * dy * a * a <= a * a * b * b
        }
        if let rects = shape["rects"] as? [Any] {
            for rect in rects {
                let r = ints(rect)
                if x >= r[0] && x < r[2] && y >= r[1] && y < r[3] { return true }
            }
        }
        return false
    }

    /// 1 where the shapes, added and subtracted in order, cover.
    static func shapeMask(_ shapes: [[String: Any]], width: Int, height: Int) -> [UInt8] {
        var mask = [UInt8](repeating: 0, count: width * height)
        for shape in shapes {
            let value: UInt8 = shape["subtract"] as? Bool == true ? 0 : 1
            for y in 0 ..< height {
                for x in 0 ..< width where contains(shape, x, y) { mask[y * width + x] = value }
            }
        }
        return mask
    }

    static func paintColor(_ op: [String: Any], _ x: Int, _ y: Int, width: Int) -> [Int] {
        if let color = op["color"] { return ints(color) }
        if let tone = op["tone"] as? [String: Any] {
            let period = int(tone["period"]) ?? 1, dot = int(tone["dot"]) ?? 0
            return x % period < dot && y % period < dot ? ints(tone["on"]) : ints(tone["off"])
        }
        if let gradient = op["gradient"] as? [String: Any] {
            let from = ints(gradient["from"]), to = ints(gradient["to"])
            return (0 ..< 3).map { from[$0] + (to[$0] - from[$0]) * x / max(1, width - 1) }
        }
        if let grain = op["grain"] as? [String: Any] {
            let color = ints(grain["color"]), amplitude = int(grain["amplitude"]) ?? 0
            let n = (x * 131 + y * 197 + x * y * 17) % 1009
            let offset = n % (2 * amplitude + 1) - amplitude
            return color.map { max(0, min(255, $0 + offset)) }
        }
        return [255, 255, 255]
    }

    /// The case's picture and stroke mask.
    static func draw(_ item: [String: Any]) -> (image: MangaRGBAImage, ink: [UInt8]) {
        let w = int(item["width"])!, h = int(item["height"])!
        var pixels = [UInt8](repeating: 255, count: w * h * 4)
        var ink = [UInt8](repeating: 0, count: w * h)
        func set(_ x: Int, _ y: Int, _ color: [Int]) {
            let i = (y * w + x) * 4
            pixels[i] = UInt8(color[0])
            pixels[i + 1] = UInt8(color[1])
            pixels[i + 2] = UInt8(color[2])
            pixels[i + 3] = 255
        }
        for op in objects(item["ops"]) {
            if let halo = op["halo"] {
                let color = ints(halo)
                var rects: [[Int]] = []
                if let rect = op["rect"] { rects.append(ints(rect)) }
                for rect in (op["rects"] as? [Any]) ?? [] { rects.append(ints(rect)) }
                for r in rects {
                    for y in max(0, r[1] - 1) ..< min(h, r[3] + 1) {
                        for x in max(0, r[0] - 1) ..< min(w, r[2] + 1) { set(x, y, color) }
                    }
                }
            }
            let marks = op["ink"] as? Bool == true
            for y in 0 ..< h {
                for x in 0 ..< w where contains(op, x, y) {
                    set(x, y, paintColor(op, x, y, width: w))
                    if marks { ink[y * w + x] = 1 }
                }
            }
        }
        return (MangaRGBAImage(width: w, height: h, pixels: pixels), ink)
    }

    static func fnv1a(_ bytes: [UInt8]) -> String {
        var hash: UInt32 = 0x811C_9DC5
        for byte in bytes {
            hash ^= UInt32(byte)
            hash = hash &* 16_777_619
        }
        return String(format: "%08x", hash)
    }

    // MARK: - Erasing

    static func runErase(_ root: [String: Any]) {
        var emittedCases: [String: Any] = [:]
        for item in objects(root["erase"]) {
            let name = item["name"] as? String ?? "?"
            let (image, ink) = draw(item)
            let w = image.width, h = image.height
            var interior: [UInt8]?
            if let shapes = item["interior"] as? [[String: Any]] { interior = shapeMask(shapes, width: w, height: h) }
            let glyph = number(item["glyphSize"]) ?? 10
            let ratio = number(item["resolutionRatio"]) ?? 1
            // 2.5.0 review: a case may lower the push–pull limit to try it on a small picture.
            let limit = int(item["pixelLimit"]) ?? MangaPageEraser.pushPullPixelLimit
            let result = MangaPageEraser.erase(image, ink: ink, interior: interior, glyphSize: glyph, resolutionRatio: ratio,
                                               pixelLimit: limit)
            var alphaSum = 0
            for i in 0 ..< w * h { alphaSum += Int(result.patch[i * 4 + 3]) }
            let m = result.measures
            let got: [String: Any] = [
                "fill": result.fill.rawValue,
                "issues": result.issues.map(\.rawValue),
                "erased": result.erasedPixels,
                "grow": result.growRadius,
                "bounds": [result.bounds.x0, result.bounds.y0, result.bounds.x1, result.bounds.y1],
                "background": [result.background.red, result.background.green, result.background.blue],
                "ink": [result.ink.red, result.ink.green, result.ink.blue],
                "measures": [m.ink, m.outside, m.grown, m.clipped, m.intruding, m.residual],
                "alphaSum": alphaSum,
                "checksum": fnv1a(result.patch),
            ]
            emittedCases[name] = got
            if let expected = item["expected"] as? [String: Any] {
                expect(expected["fill"] as? String == result.fill.rawValue, "erase \(name): fill \(result.fill.rawValue), expected \(expected["fill"] ?? "?")")
                expect(rows(expected["issues"]) == result.issues.map(\.rawValue),
                       "erase \(name): issues \(result.issues.map(\.rawValue)), expected \(rows(expected["issues"]))")
                for key in ["erased", "grow", "alphaSum"] {
                    expect(int(expected[key]) == got[key] as? Int, "erase \(name): \(key) \(got[key] ?? "?"), expected \(expected[key] ?? "?")")
                }
                for key in ["bounds", "background", "ink", "measures"] {
                    expect(ints(expected[key]) == got[key] as? [Int], "erase \(name): \(key) \(got[key] ?? "?"), expected \(expected[key] ?? "?")")
                }
                expect(expected["checksum"] as? String == got["checksum"] as? String,
                       "erase \(name): checksum \(got["checksum"] ?? "?"), expected \(expected["checksum"] ?? "?")")
            } else {
                fail("erase \(name): no expected values")
            }
            // Rules every patch keeps, whatever the case expects.
            var inside = interior ?? [UInt8](repeating: 1, count: w * h)
            if interior != nil, abs(ratio - 1) >= 0.001 {
                inside = MangaPageEraser.erode(inside, width: w, height: h, radius: 1)
            }
            var outsideDrawn = 0, premultiplied = true, inkLeft = 0, opaque = 0
            for i in 0 ..< w * h {
                let alpha = result.patch[i * 4 + 3]
                if alpha != 0 && inside[i] == 0 { outsideDrawn += 1 }
                for c in 0 ..< 3 where result.patch[i * 4 + c] > alpha { premultiplied = false }
                if ink[i] == 1 && inside[i] == 1 && result.fill != .none && alpha != 255 { inkLeft += 1 }
                if alpha == 255 { opaque += 1 }
            }
            expect(outsideDrawn == 0, "erase \(name): \(outsideDrawn) patch pixels outside the inside")
            expect(premultiplied, "erase \(name): patch is not premultiplied")
            expect(inkLeft == 0, "erase \(name): \(inkLeft) stroke pixels inside not covered")
            expect(opaque == result.erasedPixels, "erase \(name): \(opaque) opaque pixels, erasedPixels \(result.erasedPixels)")
        }
        emitted["erase"] = emittedCases

        for item in objects(root["growRadius"]) {
            let glyph = number(item["glyphSize"]) ?? 0, ratio = number(item["resolutionRatio"]) ?? 0
            let got = MangaPageEraser.growRadius(glyphSize: glyph, resolutionRatio: ratio)
            expect(got == int(item["expected"]), "growRadius(\(glyph), \(ratio)) = \(got), expected \(item["expected"] ?? "?")")
        }
        for item in objects(root["labelMask"]) {
            let name = item["name"] as? String ?? "?"
            let (labels, labelsWidth) = grid(rows(item["labels"]))
            let s = span(item["span"])
            let mask = MangaPageEraser.labelMask(labels.map { Int32($0) }, labelsWidth: labelsWidth, span: s,
                                                 ids: Set(ints(item["ids"]).map { Int32($0) }))
            let got = rowStrings(mask, width: s.width)
            expect(got == rows(item["expected"]), "labelMask \(name): \(got), expected \(rows(item["expected"]))")
        }
        for item in objects(root["interiorMask"]) {
            let name = item["name"] as? String ?? "?"
            let (labels, labelsWidth) = grid(rows(item["whiteLabels"]))
            let s = span(item["span"])
            let enclosed = grid(rows(item["enclosed"])).values.map { $0 == 1 }
            let mask = MangaPageEraser.interiorMask(whiteLabels: labels.map { Int32($0) }, labelsWidth: labelsWidth, span: s,
                                                    whiteLabel: Int32(int(item["whiteLabel"]) ?? 0), enclosed: enclosed,
                                                    enclosedSpan: span(item["enclosedSpan"]))
            let got = rowStrings(mask, width: s.width)
            expect(got == rows(item["expected"]), "interiorMask \(name): \(got), expected \(rows(item["expected"]))")
        }
        for item in objects(root["resample"]) {
            let name = item["name"] as? String ?? "?"
            let source = grid(rows(item["mask"])).values.map { UInt8($0) }
            let sourceSize = ints(item["sourceSize"]), targetSize = ints(item["targetSize"])
            let target = span(item["target"])
            let mask = MangaPageEraser.resample(source, source: span(item["source"]), sourceWidth: sourceSize[0],
                                                sourceHeight: sourceSize[1], target: target, targetWidth: targetSize[0],
                                                targetHeight: targetSize[1])
            let got = rowStrings(mask, width: target.width)
            expect(got == rows(item["expected"]), "resample \(name): \(got), expected \(rows(item["expected"]))")
        }
        for item in objects(root["morphology"]) {
            let name = item["name"] as? String ?? "?"
            let (values, width) = grid(rows(item["mask"]))
            let mask = values.map { UInt8($0) }
            let height = rows(item["mask"]).count
            let radius = int(item["radius"]) ?? 0
            let out: [UInt8]
            switch item["op"] as? String {
            case "dilate": out = MangaPageEraser.dilate(mask, width: width, height: height, radius: radius)
            case "erode": out = MangaPageEraser.erode(mask, width: width, height: height, radius: radius)
            default: out = MangaPageEraser.close(mask, width: width, height: height, radius: radius)
            }
            let got = rowStrings(out, width: width)
            expect(got == rows(item["expected"]), "morphology \(name): \(got), expected \(rows(item["expected"]))")
        }
    }

    static func fail(_ message: String) {
        checks += 1
        failures += 1
        print("FAIL " + message)
    }

    // MARK: - Typesetting

    static func request(_ item: [String: Any]) -> MangaTypesetRequest {
        let vertical = item["vertical"] as? Bool ?? true
        var frame = MangaTypesetRect(x: 0, y: 0, width: 0, height: 0)
        var profile: [MangaTypesetRange?] = []
        if let spec = item["profileMask"] as? [String: Any] {
            let size = ints(spec["size"]), origin = ints(spec["origin"])
            let mask = shapeMask(objects(spec["shapes"]), width: size[0], height: size[1])
            profile = MangaPageTypesetter.profile(mask: mask, width: size[0], height: size[1], vertical: vertical,
                                                  count: int(spec["count"]) ?? 0, originX: Double(origin[0]),
                                                  originY: Double(origin[1]))
            frame = MangaTypesetRect(x: Double(origin[0]), y: Double(origin[1]), width: Double(size[0]), height: Double(size[1]))
        }
        if let values = item["frame"] as? [Any] {
            let v = values.compactMap { number($0) }
            frame = MangaTypesetRect(x: v[0], y: v[1], width: v[2], height: v[3])
        }
        if let samples = item["profile"] as? [Any] {
            profile = samples.map { sample in
                guard let pair = sample as? [Any] else { return nil }
                let v = pair.compactMap { number($0) }
                return MangaTypesetRange(lower: v[0], upper: v[1])
            }
        }
        var request = MangaTypesetRequest(text: item["text"] as? String ?? "", vertical: vertical, frame: frame,
                                          profile: profile, sourceGlyphSize: number(item["sourceGlyphSize"]) ?? 20)
        if let padding = number(item["padding"]) { request.padding = padding }
        if let gap = number(item["lineGap"]) { request.lineGap = gap }
        if let scale = number(item["maximumScale"]) { request.maximumScale = scale }
        if let scale = number(item["minimumScale"]) { request.minimumScale = scale }
        if let breaks = item["preferredBreaks"] as? [Any] { request.preferredBreaks = Set(breaks.compactMap { int($0) }) }
        if let bounds = item["sourceBounds"] as? [Any] {
            let v = bounds.compactMap { number($0) }
            request.sourceBounds = MangaTypesetRect(x: v[0], y: v[1], width: v[2], height: v[3])
        }
        return request
    }

    /// The originals of each column (vertical) or row.
    static func lines(_ result: MangaTypesetResult, vertical: Bool) -> [String] {
        guard vertical else { return result.glyphs.map(\.original) }
        var out: [String] = []
        var column: Double?
        for glyph in result.glyphs {
            if let column, abs(column - glyph.x) < 1e-6 {
                out[out.count - 1] += glyph.original
            } else {
                out.append(glyph.original)
            }
            column = glyph.x
        }
        return out
    }

    static func near(_ a: Double?, _ b: Double?) -> Bool {
        guard let a, let b else { return false }
        return abs(a - b) <= 0.01
    }

    static func rounded(_ value: Double) -> Double { (value * 1000).rounded() / 1000 }

    static func runTypeset(_ root: [String: Any]) {
        var emittedCases: [String: Any] = [:]
        for item in objects(root["typeset"]) {
            let name = item["name"] as? String ?? "?"
            let request = request(item)
            let result = MangaPageTypesetter.layout(request)
            // 2.5.0 review: a vertical request may come back in rows.
            let gotLines = lines(result, vertical: result.vertical)
            let glyphRows: [[Any]] = result.glyphs.map {
                [$0.text, $0.original, rounded($0.x), rounded($0.y), $0.kind.rawValue, $0.fallback.rawValue,
                 rounded($0.extent), rounded($0.room)]
            }
            emittedCases[name] = [
                "fontSize": rounded(result.fontSize), "lineGap": rounded(result.lineGap), "lineCount": result.lineCount,
                "truncated": result.truncated, "lines": gotLines, "glyphs": glyphRows, "vertical": result.vertical,
            ] as [String: Any]
            guard let expected = item["expected"] as? [String: Any] else {
                fail("typeset \(name): no expected values")
                continue
            }
            expect(near(number(expected["fontSize"]), result.fontSize), "typeset \(name): font size \(result.fontSize), expected \(expected["fontSize"] ?? "?")")
            expect(near(number(expected["lineGap"]), result.lineGap), "typeset \(name): line gap \(result.lineGap), expected \(expected["lineGap"] ?? "?")")
            expect(int(expected["lineCount"]) == result.lineCount, "typeset \(name): \(result.lineCount) lines, expected \(expected["lineCount"] ?? "?")")
            expect(expected["truncated"] as? Bool == result.truncated, "typeset \(name): truncated \(result.truncated)")
            let wantVertical = expected["vertical"] as? Bool ?? request.vertical
            expect(wantVertical == result.vertical, "typeset \(name): vertical \(result.vertical), expected \(wantVertical)")
            expect(rows(expected["lines"]) == gotLines, "typeset \(name): lines \(gotLines), expected \(rows(expected["lines"]))")
            let wanted = (expected["glyphs"] as? [[Any]]) ?? []
            expect(wanted.count == result.glyphs.count, "typeset \(name): \(result.glyphs.count) glyphs, expected \(wanted.count)")
            for (index, (row, glyph)) in zip(wanted, result.glyphs).enumerated() {
                let same = row.count == 8 && row[0] as? String == glyph.text && row[1] as? String == glyph.original
                    && near(number(row[2]), glyph.x) && near(number(row[3]), glyph.y)
                    && row[4] as? String == glyph.kind.rawValue && row[5] as? String == glyph.fallback.rawValue
                    && near(number(row[6]), glyph.extent) && near(number(row[7]), glyph.room)
                expect(same, "typeset \(name): glyph \(index) \(glyph), expected \(row)")
            }
            // Rules every layout keeps: inside the frame, within the scales.
            let frame = request.frame, size = result.fontSize
            for glyph in result.glyphs {
                let halfAcross = size / 2, halfAlong = glyph.extent / 2
                let (hx, hy) = result.vertical ? (halfAcross, halfAlong) : (halfAlong, halfAcross)
                expect(glyph.x - hx >= frame.x - 1e-6 && glyph.x + hx <= frame.maxX + 1e-6
                    && glyph.y - hy >= frame.y - 1e-6 && glyph.y + hy <= frame.maxY + 1e-6,
                    "typeset \(name): \(glyph.original) at (\(glyph.x), \(glyph.y)) leaves the frame")
            }
            if !result.glyphs.isEmpty {
                let source = max(request.sourceGlyphSize, 1)
                expect(size >= source * min(request.minimumScale, request.maximumScale) - 1e-6
                    && size <= source * request.maximumScale + 1e-6, "typeset \(name): font size \(size) out of scale")
                expect(gotLines.count == result.lineCount, "typeset \(name): \(gotLines.count) lines drawn, lineCount \(result.lineCount)")
            }
        }
        emitted["typeset"] = emittedCases

        var emittedProfiles: [String: Any] = [:]
        for item in objects(root["profiles"]) {
            let name = item["name"] as? String ?? "?"
            let size = ints(item["size"]), origin = ints(item["origin"])
            let mask = shapeMask(objects(item["shapes"]), width: size[0], height: size[1])
            let got = MangaPageTypesetter.profile(mask: mask, width: size[0], height: size[1],
                                                  vertical: item["vertical"] as? Bool ?? true, count: int(item["count"]) ?? 0,
                                                  originX: Double(origin[0]), originY: Double(origin[1]))
            let gotRows: [Any] = got.map { range in
                guard let range else { return NSNull() }
                return [range.lower, range.upper]
            }
            emittedProfiles[name] = gotRows
            let wanted = (item["expected"] as? [Any]) ?? []
            var same = wanted.count == got.count
            for (sample, range) in zip(wanted, got) {
                if let pair = sample as? [Any], let range {
                    same = same && near(number(pair[0]), range.lower) && near(number(pair[1]), range.upper)
                } else {
                    same = same && sample is NSNull && range == nil
                }
            }
            expect(same, "profile \(name): \(gotRows), expected \(wanted)")
        }
        emitted["profiles"] = emittedProfiles
    }

    static func main() {
        let arguments = CommandLine.arguments
        let erase = load("manga_erase.json")
        expect(int(erase["pushPullPixelLimit"]) == MangaPageEraser.pushPullPixelLimit,
               "push–pull pixel limit \(MangaPageEraser.pushPullPixelLimit), expected \(erase["pushPullPixelLimit"] ?? "?")")
        let samples = objects(erase["translationInk"])
        expect(!samples.isEmpty, "missing translation ink cases")
        for sample in samples {
            func color(_ key: String) -> MangaEraseColor {
                let v = ints(sample[key])
                return MangaEraseColor(red: v[0], green: v[1], blue: v[2])
            }
            let actual = color("ink").forTranslation(on: color("background"))
            expect(actual == color("expected"), "translation ink \(sample): \(actual)")
        }
        runErase(erase)
        runTypeset(load("manga_typeset.json"))
        if let flag = arguments.firstIndex(of: "--emit"), flag + 1 < arguments.count {
            let data = try! JSONSerialization.data(withJSONObject: emitted, options: [.prettyPrinted, .sortedKeys])
            try! data.write(to: URL(fileURLWithPath: arguments[flag + 1]))
        }
        print("manga-page-render: \(checks - failures) of \(checks) checks passed")
        exit(failures == 0 ? 0 : 1)
    }
}
