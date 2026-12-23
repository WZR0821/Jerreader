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

    static func main() throws {
        let source = URL(fileURLWithPath: "shared/data/Storefront/titles.json")
        let signs = try JSONDecoder().decode(StoreTitlePaths.self, from: Data(contentsOf: source)).outlines()
        let required = Set("书架学习设置今天复习全部小说全部漫画".map { String($0) })
        for theme in StoreTheme.allCases {
            precondition(Set((signs[theme.rawValue] ?? [:]).keys) == required)
        }
        precondition(StoreTitlePaths.parse("M 10 20 Q 1 Z") == nil)
        let file = URL(fileURLWithPath: "shared/parity/home_layout.json")
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: file))
        precondition(fixture.cases.count == 19)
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
        precondition(StoreTheme.resolve("") == .glass)
        precondition(StoreTheme.allCases.map { $0.palette(dark: false).storedAs } ==
            ["ocean", "amber", "wisteria", "graphite"])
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
                }
                check(p.paperText, p.homePaper)
                check(p.paperSecondary, p.homePaper)
                p.label.forEach { check(p.shelfLabelText, $0) }
                p.button.forEach { check(p.buttonText, $0) }
            }
        }
        print("19 home layouts, 8 stored names, 8 palettes. Minimum label contrast \(minimum)")
    }
}
