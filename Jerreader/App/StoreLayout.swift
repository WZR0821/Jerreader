import Foundation

/// A.3 uses the available window, including split view, in points.
struct StoreLayout: Equatable {
    let remaining: Int
    let shelf: Int
    let desk: Double
    var compact: Bool { desk < 150 }
    var scrolls: Bool { desk < 120 }

    init(height: Int, safeTop: Int, bottom: Int, pageWidth: Double, isPad: Bool) {
        remaining = height - safeTop - 241 - bottom
        let reserved = isPad ? 180 : (remaining >= 400 ? 160 : 128)
        shelf = min(isPad ? 210 : 176, max(isPad ? 130 : 100, (remaining - reserved) / 2))
        desk = min(Double(remaining - shelf * 2), pageWidth * 1.42 - 24)
    }
}

enum JerreaderRadius {
    static let cover: CGFloat = 6
    static let small: CGFloat = 10
    static let control: CGFloat = 14
    static let card: CGFloat = 20
    static let hero: CGFloat = 26
    static let sheet: CGFloat = 28

    static let leaf: CGFloat = 4
    static let binding: CGFloat = 3
    static let spine: CGFloat = 2
    static let highlight: CGFloat = 3
    static let capsule: CGFloat = 999

    /// The theme selects both the minimum and its independent control radius.
    /// Library and wisteria share a minimum but use different controls.
    static func inner(outer: CGFloat, gap: CGFloat, floor theme: StoreTheme) -> CGFloat {
        if outer >= capsule { return capsule }
        if gap > 16 {
            let control = theme.palette(dark: false).radii.secondaryButton
            return min(outer, control == capsule ? 14 : control)
        }
        let minimum: CGFloat = switch theme {
        case .glass: 6
        case .library, .wisteria: 4
        case .concrete: 0
        case .native: 6
        }
        return max(outer - gap, minimum)
    }
}
