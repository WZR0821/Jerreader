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
