import CoreGraphics
import Foundation
import JavaScriptCore

// Host test for the selection outline. Runs jerreaderSelectionOutline from
// ReaderSelectionTileScript.source in JavaScriptCore and the Swift twin
// ReaderSelectionOutline against shared/parity/selection_outline.json (the
// cases Android's SelectionOutlineParityTest reads), checks the two agree
// with each other on seeded random selections too, that
// jerreaderOutlinePathData parses and draws what cgPath draws, that the
// page painter (ReaderSelectionTileScript.paintSource) draws one SVG per ring
// where the ring is, with every declaration !important, and that the tiles
// still pass shared/parity/selection_tiles.json.
// Run from the repository root (safe_ios_validation.py host-test does).

@main
struct SelectionOutlineTests {
    static var failures = 0
    static let tolerance = 0.001

    static func fail(_ message: String) {
        failures += 1
        if failures <= 40 { print("FAIL " + message) }
    }

    static func expect(_ condition: Bool, _ message: @autoclosure () -> String) {
        if !condition { fail(message()) }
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

    // MARK: JavaScript

    static func makeContext() -> JSContext {
        guard let context = JSContext() else {
            print("FAIL cannot create a JavaScriptCore context")
            exit(1)
        }
        context.exceptionHandler = { _, value in
            fail("JavaScript exception: " + (value?.toString() ?? "unknown"))
        }
        context.evaluateScript(ReaderSelectionTileScript.source)
        context.evaluateScript(ReaderSelectionTileScript.paintSource)
        // Fixture rects are [x, y, width, height]; the scripts take DOMRect-like
        // objects. Vertices come back as [x, y, r].
        context.evaluateScript(#"""
        function fixtureRect(r) { return { left: r[0], top: r[1], right: r[0] + r[2], bottom: r[1] + r[3] }; }
        function fixtureAnnotations(list) {
          return (list || []).map((a) => {
            const out = { base: a.base, rects: a.rects.map(fixtureRect) };
            if (Object.prototype.hasOwnProperty.call(a, 'fullySelected')) out.fullySelected = a.fullySelected;
            return out;
          });
        }
        function jerreaderSelectionOutlineFixture(json) {
          const input = JSON.parse(json);
          const result = jerreaderSelectionOutline(input.base.map(fixtureRect),
            fixtureAnnotations(input.annotations), !!input.vertical, input.options);
          return JSON.stringify({
            rings: result.rings.map((ring) => ring.map((p) => [p.x, p.y, p.r])),
            bounds: result.bounds ? [result.bounds.left, result.bounds.top,
              result.bounds.right, result.bounds.bottom] : null,
            path: jerreaderOutlinePathData(result.rings, input.dx || 0, input.dy || 0)
          });
        }
        // Just enough of a page for jerreaderPaintSelectionOutline: elements
        // keep their namespace, attributes, inline style and children.
        function jerreaderFakeElement(ns, tag) {
          return {
            namespaceURI: ns, tagName: tag, attributes: {}, children: [], style: { cssText: '' },
            setAttribute(name, value) { this.attributes[name] = String(value); },
            appendChild(child) { this.children.push(child); return child; }
          };
        }
        function jerreaderPaintFixture(json) {
          const input = JSON.parse(json);
          const outline = jerreaderSelectionOutline(input.base.map(fixtureRect),
            fixtureAnnotations(input.annotations), !!input.vertical, input.options);
          globalThis.document = {
            createElementNS: (ns, tag) => jerreaderFakeElement(ns, tag),
            createElement: (tag) => jerreaderFakeElement(null, tag)
          };
          const overlay = jerreaderFakeElement(null, 'div');
          overlay.getBoundingClientRect = () => ({ left: input.origin[0], top: input.origin[1] });
          const drawn = jerreaderPaintSelectionOutline(overlay, outline.rings, input.paint);
          return JSON.stringify({
            drawn,
            shapes: overlay.children.map((svg) => ({
              ns: svg.namespaceURI, tag: svg.tagName, css: svg.style.cssText, attributes: svg.attributes,
              paths: svg.children.map((path) => ({
                ns: path.namespaceURI, tag: path.tagName, d: path.attributes.d || '', css: path.style.cssText
              }))
            }))
          });
        }
        function jerreaderSelectionTilesFixture(json) {
          const input = JSON.parse(json);
          const tiles = jerreaderSelectionTiles(input.base.map(fixtureRect),
            fixtureAnnotations(input.annotations), !!input.vertical);
          return JSON.stringify(tiles.map((t) => [t.left, t.top, t.width, t.height]));
        }
        """#)
        return context
    }

    struct Outcome {
        var rings: [[[Double]]]
        var bounds: [Double]?
        var path: String
    }

    static func call(_ context: JSContext, _ function: String, _ input: [String: Any]) -> Any? {
        guard let data = try? JSONSerialization.data(withJSONObject: input),
              let json = String(data: data, encoding: .utf8),
              let fn = context.objectForKeyedSubscript(function),
              let output = fn.call(withArguments: [json])?.toString(),
              let outputData = output.data(using: .utf8) else { return nil }
        return try? JSONSerialization.jsonObject(with: outputData)
    }

    static func jsOutline(_ context: JSContext, _ input: [String: Any]) -> Outcome? {
        guard let object = call(context, "jerreaderSelectionOutlineFixture", input) as? [String: Any] else {
            return nil
        }
        return Outcome(
            rings: rings(object["rings"]),
            bounds: (object["bounds"] as? [Any])?.map(number),
            path: object["path"] as? String ?? ""
        )
    }

    // MARK: Swift

    static func rect(_ value: Any) -> CGRect {
        let r = (value as? [Any] ?? []).map(number)
        guard r.count == 4 else { return .null }
        return CGRect(x: r[0], y: r[1], width: r[2], height: r[3])
    }

    static func options(_ value: Any?) -> ReaderSelectionOutline.Options {
        let o = value as? [String: Any] ?? [:]
        func optional(_ key: String) -> Double? { o[key].map(number) }
        return ReaderSelectionOutline.Options(
            mode: o["mode"] as? String == "comic" ? .comic : .text,
            pageExtent: optional("pageExtent"),
            pageOrigin: optional("pageOrigin") ?? 0,
            padding: optional("padding"),
            maxRadius: optional("maxRadius"),
            fontSize: optional("fontSize")
        )
    }

    static func swiftOutline(_ input: [String: Any]) -> ReaderSelectionOutline.Result {
        let base = (input["base"] as? [Any] ?? []).map(rect)
        let annotations = (input["annotations"] as? [[String: Any]] ?? []).map { a in
            ReaderSelectionOutline.Annotation(
                baseIndices: (a["base"] as? [Any] ?? []).map { Int(number($0)) },
                rects: (a["rects"] as? [Any] ?? []).map(rect),
                fullySelected: a["fullySelected"] as? Bool ?? true
            )
        }
        return ReaderSelectionOutline.outline(
            base: base, annotations: annotations,
            vertical: input["vertical"] as? Bool ?? false, options: options(input["options"])
        )
    }

    static func flatten(_ rings: [[ReaderSelectionOutline.Vertex]]) -> [[[Double]]] {
        rings.map { ring in ring.map { [$0.x, $0.y, $0.r] } }
    }

    static func flatten(_ bounds: CGRect?) -> [Double]? {
        bounds.map { [Double($0.minX), Double($0.minY), Double($0.maxX), Double($0.maxY)] }
    }

    // MARK: Comparison

    static func number(_ value: Any) -> Double { (value as? NSNumber)?.doubleValue ?? .nan }

    static func rings(_ value: Any?) -> [[[Double]]] {
        (value as? [Any] ?? []).map { ring in
            (ring as? [Any] ?? []).map { vertex in (vertex as? [Any] ?? []).map(number) }
        }
    }

    static func same(_ a: [Double], _ b: [Double], _ tolerance: Double) -> Bool {
        if a.count != b.count { return false }
        for (x, y) in zip(a, b) where !(abs(x - y) <= tolerance) { return false }
        return true
    }

    static func same(_ a: [[[Double]]], _ b: [[[Double]]], _ tolerance: Double) -> Bool {
        if a.count != b.count { return false }
        for (ra, rb) in zip(a, b) {
            if ra.count != rb.count { return false }
            for (va, vb) in zip(ra, rb) where !same(va, vb, tolerance) { return false }
        }
        return true
    }

    static func same(_ a: [Double]?, _ b: [Double]?, _ tolerance: Double) -> Bool {
        switch (a, b) {
        case (nil, nil): return true
        case let (x?, y?): return same(x, y, tolerance)
        default: return false
        }
    }

    // MARK: Path data

    enum Segment: Equatable {
        case move(Double, Double)
        case line(Double, Double)
        case curve(Double, Double, Double, Double, Double, Double)
        case close
    }

    /// Parses `M x y`, `L x y`, `C x1 y1 x2 y2 x y` and `Z`; nil when malformed.
    static func parse(_ d: String) -> [Segment]? {
        let tokens = d.split(separator: " ").map(String.init)
        var segments: [Segment] = []
        var k = 0
        func numbers(_ count: Int) -> [Double]? {
            guard k + count <= tokens.count else { return nil }
            var out: [Double] = []
            for token in tokens[k..<(k + count)] {
                guard let value = Double(token), value.isFinite,
                      let dot = token.firstIndex(of: "."),
                      token.distance(from: dot, to: token.endIndex) == 3 else { return nil }
                out.append(value)
            }
            k += count
            return out
        }
        while k < tokens.count {
            let command = tokens[k]
            k += 1
            switch command {
            case "M":
                guard let n = numbers(2) else { return nil }
                segments.append(.move(n[0], n[1]))
            case "L":
                guard let n = numbers(2) else { return nil }
                segments.append(.line(n[0], n[1]))
            case "C":
                guard let n = numbers(6) else { return nil }
                segments.append(.curve(n[0], n[1], n[2], n[3], n[4], n[5]))
            case "Z":
                segments.append(.close)
            default:
                return nil
            }
        }
        return segments
    }

    static func segments(_ path: CGPath) -> [Segment] {
        var out: [Segment] = []
        path.applyWithBlock { element in
            let p = element.pointee.points
            switch element.pointee.type {
            case .moveToPoint: out.append(.move(Double(p[0].x), Double(p[0].y)))
            case .addLineToPoint: out.append(.line(Double(p[0].x), Double(p[0].y)))
            case .addCurveToPoint:
                out.append(.curve(Double(p[0].x), Double(p[0].y), Double(p[1].x), Double(p[1].y),
                                  Double(p[2].x), Double(p[2].y)))
            case .closeSubpath: out.append(.close)
            default: out.append(.close)
            }
        }
        return out
    }

    static func values(_ segment: Segment) -> (String, [Double]) {
        switch segment {
        case let .move(x, y): return ("M", [x, y])
        case let .line(x, y): return ("L", [x, y])
        case let .curve(a, b, c, d, e, f): return ("C", [a, b, c, d, e, f])
        case .close: return ("Z", [])
        }
    }

    /// The page script's path data and the Swift path draw the same thing
    /// (the data keeps two decimals).
    static func checkPath(_ name: String, _ d: String, _ rings: [[ReaderSelectionOutline.Vertex]],
                          dx: Double, dy: Double) {
        guard let parsed = parse(d) else {
            fail(name + ": path data does not parse: " + String(d.prefix(120)))
            return
        }
        let drawn = segments(ReaderSelectionOutline.cgPath(rings, dx: CGFloat(dx), dy: CGFloat(dy)))
        expect(parsed.count == drawn.count,
               name + ": path data has \(parsed.count) segments, cgPath \(drawn.count)")
        for (a, b) in zip(parsed, drawn) {
            let (ka, va) = values(a)
            let (kb, vb) = values(b)
            if ka != kb || va.count != vb.count || !zip(va, vb).allSatisfy({ abs($0 - $1) <= 0.006 }) {
                fail(name + ": path data \(a) but cgPath \(b)")
                return
            }
        }
        let moves = parsed.filter { if case .move = $0 { return true } else { return false } }.count
        let closes = parsed.filter { $0 == .close }.count
        let curves = parsed.filter { if case .curve = $0 { return true } else { return false } }.count
        let rounded = rings.reduce(0) { $0 + $1.filter { $0.r > 0 }.count }
        expect(moves == rings.count && closes == rings.count,
               name + ": \(moves) subpaths for \(rings.count) rings")
        expect(curves == rounded, name + ": \(curves) curves for \(rounded) rounded corners")
        if let first = rings.first?.first, let last = rings.first?.last, case let .move(x, y)? = parsed.first {
            // The first subpath starts where the first corner's curve begins,
            // on the edge coming in from the last corner.
            let inX = first.x > last.x ? 1.0 : first.x < last.x ? -1.0 : 0
            let inY = first.y > last.y ? 1.0 : first.y < last.y ? -1.0 : 0
            expect(abs(x - (first.x - inX * first.r + dx)) <= 0.006 && abs(y - (first.y - inY * first.r + dy)) <= 0.006,
                   name + ": path starts at (\(x), \(y))")
        }
    }

    // MARK: Painting

    /// The inline declarations of a style, name to value without `!important`;
    /// nil when one is not `!important` (ReadiumCSS would beat it).
    static func importantDeclarations(_ css: String) -> [String: String]? {
        var out: [String: String] = [:]
        for declaration in css.split(separator: ";") {
            let text = declaration.trimmingCharacters(in: .whitespaces)
            if text.isEmpty { continue }
            guard text.hasSuffix(" !important"), let colon = text.firstIndex(of: ":") else { return nil }
            let value = text[text.index(after: colon)...].dropLast(" !important".count)
            out[String(text[..<colon])] = String(value)
        }
        return out
    }

    static func px(_ value: String?) -> Double? {
        guard let value, value.hasSuffix("px") else { return nil }
        return Double(value.dropLast(2))
    }

    /// One SVG per ring, placed at the ring against the overlay's origin and
    /// as large as the ring, its path the ring's own path data moved there.
    static func checkPaint(_ context: JSContext, _ name: String, _ input: [String: Any],
                           paint: [String: Any], origin: (Double, Double)) {
        var withPaint = input
        withPaint["paint"] = paint
        withPaint["origin"] = [origin.0, origin.1]
        guard let result = call(context, "jerreaderPaintFixture", withPaint) as? [String: Any],
              let shapes = result["shapes"] as? [[String: Any]] else {
            fail(name + ": the painter returned nothing")
            return
        }
        let rings = swiftOutline(input).rings
        expect(number(result["drawn"] as Any) == Double(rings.count) && shapes.count == rings.count,
               name + ": painted \(shapes.count) shapes for \(rings.count) rings")
        for (ring, shape) in zip(rings, shapes) {
            guard let box = bounds(ring) else { continue }
            expect(shape["ns"] as? String == "http://www.w3.org/2000/svg" && shape["tag"] as? String == "svg",
                   name + ": the shape is not an SVG element in the SVG namespace")
            expect((shape["attributes"] as? [String: Any])?["aria-hidden"] as? String == "true",
                   name + ": the shape is not hidden from accessibility")
            guard let style = importantDeclarations(shape["css"] as? String ?? "") else {
                fail(name + ": an svg declaration is not !important: \(shape["css"] ?? "")")
                continue
            }
            for (property, value) in [("position", "absolute"), ("display", "block"), ("overflow", "visible"),
                                      ("max-width", "none"), ("max-height", "none"),
                                      ("mix-blend-mode", "normal"), ("pointer-events", "none")] {
                expect(style[property] == value, name + ": svg \(property) is \(style[property] ?? "missing")")
            }
            let placed = [px(style["left"]), px(style["top"]), px(style["width"]), px(style["height"])]
            let wanted = [Double(box.minX) - origin.0, Double(box.minY) - origin.1, Double(box.width), Double(box.height)]
            expect(zip(placed, wanted).allSatisfy { a, b in a.map { abs($0 - b) <= 1e-9 } ?? false },
                   name + ": svg placed at \(placed), expected \(wanted)")
            let paths = shape["paths"] as? [[String: Any]] ?? []
            guard paths.count == 1, let path = paths.first else {
                fail(name + ": the svg holds \(paths.count) paths")
                continue
            }
            expect(path["ns"] as? String == "http://www.w3.org/2000/svg" && path["tag"] as? String == "path",
                   name + ": the shape's path is not an SVG path")
            guard let pathStyle = importantDeclarations(path["css"] as? String ?? "") else {
                fail(name + ": a path declaration is not !important: \(path["css"] ?? "")")
                continue
            }
            let stroke = (paint["stroke"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "none"
            expect(pathStyle["fill"] == paint["fill"] as? String, name + ": path fill \(pathStyle["fill"] ?? "missing")")
            expect(pathStyle["stroke"] == stroke, name + ": path stroke \(pathStyle["stroke"] ?? "missing")")
            expect(pathStyle["stroke-width"] == "0.75px", name + ": stroke width \(pathStyle["stroke-width"] ?? "missing")")
            checkPath(name + " painted", path["d"] as? String ?? "", [ring],
                      dx: -Double(box.minX), dy: -Double(box.minY))
        }
    }

    static func bounds(_ ring: [ReaderSelectionOutline.Vertex]) -> CGRect? {
        guard let first = ring.first else { return nil }
        var minX = first.x, minY = first.y, maxX = first.x, maxY = first.y
        for p in ring {
            minX = min(minX, p.x)
            minY = min(minY, p.y)
            maxX = max(maxX, p.x)
            maxY = max(maxY, p.y)
        }
        return CGRect(x: minX, y: minY, width: maxX - minX, height: maxY - minY)
    }

    // MARK: Ring invariants

    static func checkRings(_ name: String, _ rings: [[ReaderSelectionOutline.Vertex]], comic: Bool) {
        if comic && !rings.isEmpty { expect(rings.count == 1, name + ": a comic selection gave \(rings.count) rings") }
        for ring in rings {
            guard ring.count >= 4, ring.count % 2 == 0 else {
                fail(name + ": ring with \(ring.count) corners")
                continue
            }
            var area = 0.0
            for (k, p) in ring.enumerated() {
                let n = ring[(k + 1) % ring.count]
                area += p.x * n.y - n.x * p.y
                let length = abs(n.x - p.x) + abs(n.y - p.y)
                expect(p.x == n.x || p.y == n.y, name + ": diagonal edge at (\(p.x), \(p.y))")
                expect(length >= 0.5, name + ": edge of \(length) at (\(p.x), \(p.y))")
                expect(p.r >= 0 && p.r <= length / 2 + 1e-9, name + ": radius \(p.r) on an edge of \(length)")
                expect((p.x * 64).rounded() == p.x * 64 && (p.y * 64).rounded() == p.y * 64,
                       name + ": (\(p.x), \(p.y)) is off the 1/64 grid")
                expect(p.y > ring[0].y || (p.y == ring[0].y && p.x >= ring[0].x),
                       name + ": ring does not start at its top-left corner")
            }
            expect(area > 0, name + ": ring is not clockwise on screen")
        }
    }

    // MARK: Random selections

    struct Random {
        var state: UInt64
        mutating func next() -> Double {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return Double(state >> 11) / Double(1 << 53)
        }
    }

    /// A paragraph-like selection: a few lines of pieces, some odd sizes and
    /// offsets, readings beside some pieces, sometimes paginated or comic.
    static func randomInput(_ random: inout Random) -> [String: Any] {
        let vertical = random.next() < 0.5
        let comic = random.next() < 0.3
        let t = comic ? 20 + (random.next() * 20).rounded(.down) : 14 + (random.next() * 12).rounded(.down)
        let pitch = t * (1.1 + random.next() * 1.6)
        let lineCount = 1 + Int(random.next() * 5)
        var base: [[Double]] = []
        for line in 0..<lineCount {
            var u = 20 + (random.next() * 80).rounded(.down)
            let end = u + 30 + (random.next() * 250).rounded(.down)
            while u < end {
                let length = 4 + random.next() * 60
                let dv = random.next() < 0.15 ? (random.next() - 0.5) * t * 0.8 : 0
                let v = 100 + Double(line) * pitch + dv
                let thickness = t + (random.next() < 0.15 ? (random.next() - 0.5) * t * 0.6 : 0)
                let u0 = u + (random.next() < 0.1 ? random.next() * 3 : 0)
                base.append(vertical ? [v, u0, thickness, length] : [u0, v, length, thickness])
                u = u0 + length + (random.next() < 0.15 ? random.next() * t * 2 : 0)
            }
        }
        var annotations: [[String: Any]] = []
        for _ in 0..<Int(random.next() * 5) {
            let i = Int(random.next() * Double(base.count))
            let b = base[i]
            let thick = t * (0.3 + random.next() * 0.3)
            let gap = random.next() < 0.8 ? random.next() * 3 : random.next() * 3 * t
            let along = (vertical ? b[1] : b[0]) + (random.next() - 0.5) * 10
            let length = 3 + random.next() * 50
            let before = vertical ? random.next() < 0.2 : random.next() < 0.8
            let rect: [Double]
            if vertical {
                rect = before ? [b[0] - gap - thick, along, thick, length] : [b[0] + b[2] + gap, along, thick, length]
            } else {
                rect = before ? [along, b[1] - gap - thick, length, thick] : [along, b[1] + b[3] + gap, length, thick]
            }
            annotations.append(["base": [i], "rects": [rect], "fullySelected": comic || random.next() < 0.8])
        }
        var options: [String: Any] = [:]
        if comic {
            options["mode"] = "comic"
            if random.next() < 0.5 { options["fontSize"] = t }
        } else if random.next() < 0.2 {
            options["pageExtent"] = 300
            options["pageOrigin"] = 0
        }
        return ["vertical": vertical, "base": base, "annotations": annotations, "options": options,
                "dx": 3.25, "dy": -7.5]
    }

    // MARK: Main

    static func main() {
        let context = makeContext()
        let fixture = load("selection_outline.json")
        let cases = fixture["cases"] as? [[String: Any]] ?? []
        expect(cases.count >= 26, "selection_outline.json should carry at least 26 cases, found \(cases.count)")

        for testCase in cases {
            let name = testCase["name"] as? String ?? "?"
            let expected = rings(testCase["rings"])
            let expectedBounds = (testCase["bounds"] as? [Any])?.map(number)
            let comic = (testCase["options"] as? [String: Any])?["mode"] as? String == "comic"
            guard let js = jsOutline(context, testCase) else {
                fail(name + ": script returned nothing")
                continue
            }
            let swift = swiftOutline(testCase)
            let swiftRings = flatten(swift.rings)
            expect(same(js.rings, expected, tolerance), name + ": script gave \(js.rings), expected \(expected)")
            expect(same(swiftRings, expected, tolerance), name + ": Swift gave \(swiftRings), expected \(expected)")
            expect(same(js.rings, swiftRings, 1e-9), name + ": script and Swift disagree")
            expect(same(js.bounds, expectedBounds, tolerance), name + ": script bounds \(js.bounds ?? [])")
            expect(same(flatten(swift.bounds), expectedBounds, tolerance),
                   name + ": Swift bounds \(flatten(swift.bounds) ?? [])")
            checkRings(name, swift.rings, comic: comic)
            checkPath(name, js.path, swift.rings, dx: 0, dy: 0)
        }

        // The page painter draws every fixture case where its rings are, one
        // SVG per ring; without a stroke colour it draws no stroke.
        let paint: [String: Any] = [
            "fill": "rgba(64, 145, 209, 0.3)", "stroke": "rgba(40, 100, 160, 0.64)", "strokeWidth": 0.75
        ]
        for testCase in cases {
            checkPaint(context, "paint " + (testCase["name"] as? String ?? "?"), testCase,
                       paint: paint, origin: (-3.5, 12.25))
        }
        if let first = cases.first {
            checkPaint(context, "paint without a stroke", first,
                       paint: ["fill": "rgba(1, 2, 3, 0.4)", "stroke": ""], origin: (0, 0))
        }

        // The fixture's seeded random selections (Kotlin checks them too).
        let fixed = fixture["sweep"] as? [[String: Any]] ?? []
        expect(fixed.count >= 40, "selection_outline.json should carry at least 40 sweep selections, found \(fixed.count)")
        for (index, testCase) in fixed.enumerated() {
            let name = "sweep #\(index)"
            let expected = rings(testCase["rings"])
            let expectedBounds = (testCase["bounds"] as? [Any])?.map(number)
            guard let js = jsOutline(context, testCase) else {
                fail(name + ": script returned nothing")
                continue
            }
            let swift = swiftOutline(testCase)
            expect(same(js.rings, expected, tolerance) && same(js.bounds, expectedBounds, tolerance),
                   name + ": script gave \(js.rings)")
            expect(same(flatten(swift.rings), expected, tolerance) && same(flatten(swift.bounds), expectedBounds, tolerance),
                   name + ": Swift gave \(flatten(swift.rings))")
            let comic = (testCase["options"] as? [String: Any])?["mode"] as? String == "comic"
            checkRings(name, swift.rings, comic: comic)
        }

        // Script and Swift agree on seeded random selections, coordinate for
        // coordinate; the outlines keep their invariants and draw the same.
        var random = Random(state: 0x5EED_2026_1204)
        let sweep = 400
        for round in 0..<sweep {
            let input = randomInput(&random)
            let name = "random #\(round)"
            guard let js = jsOutline(context, input) else {
                fail(name + ": script returned nothing")
                continue
            }
            let swift = swiftOutline(input)
            expect(same(js.rings, flatten(swift.rings), 1e-9) && same(js.bounds, flatten(swift.bounds), 1e-9),
                   name + ": script and Swift disagree on \(input)")
            let comic = (input["options"] as? [String: Any])?["mode"] as? String == "comic"
            checkRings(name, swift.rings, comic: comic)
            checkPath(name, js.path, swift.rings, dx: 3.25, dy: -7.5)
        }

        // An empty selection has no rings and no bounds in either.
        let empty: [String: Any] = ["vertical": true, "base": [[Double]](), "annotations": [[String: Any]]()]
        let emptyJS = jsOutline(context, empty)
        expect(emptyJS?.rings.isEmpty == true && emptyJS?.bounds == nil && emptyJS?.path == "",
               "an empty selection should give no rings in the script")
        let emptySwift = swiftOutline(empty)
        expect(emptySwift.rings.isEmpty && emptySwift.bounds == nil, "an empty selection should give no rings in Swift")

        // A whole chapter selected in a scrolled book (2.5.0): 6,000 boxes on
        // 300 lines come back as 300 rounded rectangles, quickly, in both.
        var chapter: [[Double]] = []
        for k in 0..<300 {
            for i in 0..<20 { chapter.append([20 + 15 * Double(i), 100 + 30 * Double(k), 15, 20]) }
        }
        let whole: [String: Any] = ["vertical": false, "base": chapter, "annotations": [[String: Any]]()]
        let jsStart = Date()
        let wholeJS = jsOutline(context, whole)
        let jsSeconds = Date().timeIntervalSince(jsStart)
        let swiftStart = Date()
        let wholeSwift = swiftOutline(whole)
        let swiftSeconds = Date().timeIntervalSince(swiftStart)
        expect(wholeJS?.rings.count == 300 && wholeSwift.rings.count == 300,
               "a chapter gave \(wholeJS?.rings.count ?? -1) / \(wholeSwift.rings.count) rings, expected 300")
        expect(same(wholeJS?.rings ?? [], flatten(wholeSwift.rings), 1e-9), "a chapter: script and Swift disagree")
        expect(wholeSwift.rings.allSatisfy { $0.count == 4 }, "a chapter: every line is a rectangle")
        expect(jsSeconds < 5 && swiftSeconds < 5,
               "a chapter took \(jsSeconds) s in the script and \(swiftSeconds) s in Swift")
        checkRings("a chapter", wholeSwift.rings, comic: false)

        // The tiles keep passing their own cases (they share the annotation
        // pairing with the outline).
        let tileCases = load("selection_tiles.json")["cases"] as? [[String: Any]] ?? []
        expect(tileCases.count >= 10, "selection_tiles.json should carry at least 10 cases")
        for testCase in tileCases {
            let name = testCase["name"] as? String ?? "?"
            let expected = (testCase["tiles"] as? [Any] ?? []).map { ($0 as? [Any] ?? []).map(number) }
            let actual = (call(context, "jerreaderSelectionTilesFixture", testCase) as? [Any] ?? [])
                .map { ($0 as? [Any] ?? []).map(number) }
            expect(same([actual], [expected], tolerance), "tiles " + name + ": expected \(expected), got \(actual)")
        }

        if failures > 0 {
            print("selection outline: \(failures) failure(s)")
            exit(1)
        }
        print("selection outline: \(cases.count) fixture cases (outline and page painting), "
            + "\(fixed.count) fixture sweep selections, "
            + "\(sweep) random selections and \(tileCases.count) tile cases passed")
    }
}
