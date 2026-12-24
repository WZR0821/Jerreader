import Foundation

@main
enum StorefrontChecks {
    private struct Fixture: Decodable {
        struct Case: Decodable {
            struct Result: Decodable {
                let R, shelf: Int
                let desk: Double
                let scrolls, compact: Bool
            }
            let name: String
            let height, safeTop, bottom: Int
            let pageWidth: Double
            let isPad: Bool
            let expect: Result
        }
        let cases: [Case]
    }

    private static func luminance(_ argb: UInt32) -> Double {
        func linear(_ bits: Int) -> Double {
            let v = Double((argb >> bits) & 255) / 255
            return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }

    static func checkHome() throws {
        struct DeskTests: Decodable {
            struct Case: Decodable {
                struct Expected: Decodable {
                    let desk, quote, nextID: String?
                    let button: String
                    let queue: [String]
                }
                let name: String
                let books: [HomeDesk.Volume]
                let lines: [HomeDesk.Line]
                let selected: String?
                let history, loading: Bool
                let expected: Expected
            }
            struct Transition: Decodable {
                let name, event, selected, want: String
                let before, after: [HomeDesk.Volume]
                let progress: Double
            }
            let cases: [Case]
            let transitions: [Transition]
        }
        struct SpineTests: Decodable {
            struct Sample: Decodable {
                let fingerprint, name: String
                let pixels: [Int]
                let base, band: Int
            }
            struct Size: Decodable {
                let kind: String
                let pages: Int
                let width, height, shelf: Double
            }
            struct Chapter: Decodable { let bytes: Int64; let pages: Int }
            let fallback: [Int]
            let samples: [Sample]
            let sizes: [Size]
            let epub: [Chapter]
        }
        func fixture<T: Decodable>(_ filename: String) throws -> T {
            let file = URL(fileURLWithPath: "shared/parity/\(filename).json")
            return try JSONDecoder().decode(T.self, from: Data(contentsOf: file))
        }
        struct NestedCases: Decodable {
            struct Pair: Decodable {
                let theme: String
                let outer, gap, inner: CGFloat
            }
            let cases: [Pair]
        }
        let nested: NestedCases = try fixture("nested_radius")
        precondition(nested.cases.count == 50)
        for pair in nested.cases {
            guard let theme = StoreTheme(rawValue: pair.theme) else { fatalError(pair.theme) }
            let radius = JerreaderRadius.inner(outer: pair.outer, gap: pair.gap, floor: theme)
            precondition(radius == pair.inner, "Unexpected inner corner for \(pair)")
        }
        let d: DeskTests = try fixture("home_desk")
        precondition(d.cases.count >= 15)
        for c in d.cases {
            let desk = HomeDesk(c.books, selected: c.selected, loading: c.loading)
            let e = c.expected
            precondition(desk.current?.id == e.desk && desk.button == e.button && desk.recent == e.queue, c.name)
            precondition(desk.sentence(c.lines, history: c.history) == e.quote, c.name)
            precondition(desk.neighbor(1) == e.nextID, c.name)
            if desk.current?.id == e.queue.first { precondition(desk.neighbor(-1) == e.queue.last, c.name) }
        }
        precondition(d.transitions.count >= 8)
        for t in d.transitions {
            let before = HomeDesk(t.before, selected: t.selected)
            let selected: String?
            switch t.event {
            case "delete": selected = before.successor
            case "read", "restart": selected = nil
            case "import", "tab", "failed": selected = before.current?.id
            default: fatalError(t.event)
            }
            let after = HomeDesk(t.after, selected: selected)
            precondition(after.current?.id == t.want && after.current?.progress == t.progress, t.name)
        }
        let a: SpineTests = try fixture("spine_art")
        precondition(a.fallback == SpineArt.palette && a.samples.count >= 8)
        for c in a.samples {
            precondition(c.pixels.isEmpty || c.pixels.count == 24 * 36)
            let art = SpineArt(fingerprint: c.fingerprint, pixels: c.pixels)
            precondition(art.base == c.base && art.band == c.band && SpineArt.contrast(art.base, art.ink) >= 4.5, c.name)
        }
        for c in a.sizes {
            let size = SpineArt.size(c.kind, pages: c.pages, shelf: c.shelf)
            precondition(abs(size.width - c.width) < 0.00001 && abs(size.height - c.height) < 0.00001)
        }
        for c in a.epub { precondition(SpineArt.epubPages(c.bytes) == c.pages) }
        print("\(d.cases.count) desk scenarios, \(a.samples.count) spine palettes, \(a.sizes.count) sizes, \(a.epub.count) EPUB boundaries")
    }

    static func main() throws {
        try checkHome()
        let source = URL(fileURLWithPath: "shared/data/Storefront/titles.json")
        let signs = try JSONDecoder().decode(StoreTitlePaths.self, from: Data(contentsOf: source)).outlines()
        let required = Set("书架学习设置今天复习全部小说全部漫画".map { String($0) })
        for theme in StoreTheme.allCases where theme != .native {
            precondition(Set((signs[theme.rawValue] ?? [:]).keys) == required)
        }
        precondition(signs[StoreTheme.native.rawValue] == nil)
        precondition(StoreTitlePaths.parse("M 10 20 Q 1 Z") == nil)
        let file = URL(fileURLWithPath: "shared/parity/home_layout.json")
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: file))
        precondition(fixture.cases.count == 20)
        for c in fixture.cases {
            let layout = StoreLayout(height: c.height, safeTop: c.safeTop, bottom: c.bottom,
                                     pageWidth: c.pageWidth, isPad: c.isPad)
            let e = c.expect
            precondition(layout.remaining == e.R && layout.shelf == e.shelf && abs(layout.desk - e.desk) < 0.001
                         && layout.scrolls == e.scrolls && layout.compact == e.compact, c.name)
        }
        let keys = ["ocean", "forest", "wisteria", "amber", "berry", "teal", "terracotta", "graphite"]
        precondition(keys.map(StoreTheme.resolve) ==
            [.glass, .library, .wisteria, .library, .wisteria, .glass, .library, .concrete])
        precondition(StoreTheme.resolve("") == .native)
        precondition(StoreTheme.resolve("native") == .native)
        precondition(StoreTheme.resolve("a-newer-theme") == .native)
        precondition(StoreTheme.allCases.map { $0.palette(dark: false).storedAs } ==
            ["ocean", "amber", "wisteria", "graphite", "native"])
        var minimum = Double.infinity
        for theme in StoreTheme.allCases {
            for dark in [true, false] {
                let p = theme.palette(dark: dark)
                func check(_ fg: UInt32, _ bg: UInt32, _ threshold: Double = 4.5) {
                    precondition(fg >> 24 == 255 && bg >> 24 == 255)
                    let a = luminance(fg), b = luminance(bg)
                    let ratio = (max(a, b) + 0.05) / (min(a, b) + 0.05)
                    precondition(ratio >= threshold, "\(theme) \(dark) \(fg) \(bg) \(ratio)")
                    if threshold == 4.5 { minimum = min(ratio, minimum) }
                }
                for surface in [p.canvas, p.homePaper] {
                    for label in [p.text, p.secondaryText, p.accent, p.danger, p.success, p.gold] {
                        check(label, surface)
                    }
                    check(p.accent, surface, 3)
                    check(p.placeholder, surface, 3)
                }
                check(p.paperText, p.homePaper)
                check(p.paperSecondary, p.homePaper)
                p.label.forEach { check(p.shelfLabelText, $0) }
                p.button.forEach { check(p.buttonText, $0) }
                // 原生 also sets text on its fill (chips, tracks, secondary buttons).
                if theme == .native {
                    for label in [p.text, p.secondaryText, p.accent, p.danger, p.success, p.gold] {
                        check(label, p.label[0])
                    }
                }
            }
        }
        print("20 home layouts, 9 stored names, 10 palettes. Minimum label contrast \(minimum)")
    }
}
