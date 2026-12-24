import CoreGraphics
import Foundation

/// Settings and small rules of the reader's floating window (2.10.0 SPEC 2.3,
/// 2.4). The placement is `ReaderWindowPlacement`; the tap decision is
/// `ReaderTapArbitration`. Android stores the same two settings under the same
/// keys.
/// Local presentation only. Legacy opacity initializes just the active bank.
struct ReaderPaperPreference: Codable, Equatable, Sendable {
    var level = 2
    var blurred = 25
    var plain = 92

    init(legacyLevel: Int = 2, legacyOpacity: Double? = nil) {
        level = min(max(legacyLevel, 0), 3)
        if let value = legacyOpacity, value.isFinite {
            percent = Int((min(max(value, 0), 1) * 100).rounded())
        }
    }

    var percent: Int {
        get { level == 0 ? plain : blurred }
        set {
            let bounded = min(100, max(0, newValue))
            if level == 0 { plain = bounded } else { blurred = bounded }
        }
    }

    static func dragPercent(start: Int, distance: CGFloat, track: CGFloat) -> Int {
        guard track.isFinite, track > 0, distance.isFinite else { return start }
        let value = CGFloat(start) + 100 * (distance / track)
        return Int(min(100, max(0, value)).rounded())
    }

    /// The blur is always 中 (3.0.0 规格 9.9). A stored `level` only says which
    /// of the two numbers was in use, so an old setting looks as it did.
    var contribution: Double { 0.68 }
}

enum ReaderWindowSettings {
    /// 透明度 as stored: how much of the window's paper colour lies over the glass
    /// or blur, 0...1. The text is always opaque. A nil stored value is the
    /// default of the material in use.
    static let opacityKey = "reader.window.opacity"
    /// 窗口打开时点别处: "closeOnly" (the default) or "lookupNew".
    static let outsideTapKey = "reader.window.outsideTap"

    /// With glass or blur under the window: the 25% iOS 26 has worn since 2.9.0.
    static let blurDefaultOpacity = 0.25
    /// With nothing to see through (before iOS 26, or Reduce Transparency).
    static let solidDefaultOpacity = 0.92
    static let blurRange = 0.0 ... 1.0
    static let solidRange = 0.0 ... 1.0

    /// The opacity the window paints its paper at. `stored` is the number in
    /// the settings (nil: never moved); `hasBlur` says whether glass is drawn.
    static func resolvedOpacity(stored: Double?, hasBlur: Bool) -> Double {
        let range = hasBlur ? blurRange : solidRange
        let fallback = hasBlur ? blurDefaultOpacity : solidDefaultOpacity
        guard let stored, stored.isFinite else { return fallback }
        return min(max(stored, range.lowerBound), range.upperBound)
    }

    enum OutsideTap: String, CaseIterable, Identifiable {
        case closeOnly
        case lookupNew

        var id: Self { self }

        var title: String {
            switch self {
            case .closeOnly: return "只关闭"
            case .lookupNew: return "直接查新的"
            }
        }

        static func resolved(_ raw: String?) -> OutsideTap {
            raw.flatMap(OutsideTap.init(rawValue:)) ?? .closeOnly
        }
    }
}

/// Throwing the window away by its header (2.10.0 SPEC 2.4): the finger lets
/// go fast enough, or the window has been dragged off its place by 40% of its
/// own size.
enum ReaderWindowDismissal {
    /// Points per second of the release.
    static let minimumVelocity = 900.0
    /// Fraction of the window's width or height it has been dragged away.
    static let distanceFraction = 0.4

    static func shouldDismiss(
        translationX: Double,
        translationY: Double,
        velocityX: Double,
        velocityY: Double,
        windowWidth: Double,
        windowHeight: Double
    ) -> Bool {
        let speed = (velocityX * velocityX + velocityY * velocityY).squareRoot()
        if speed >= minimumVelocity { return true }
        if abs(translationX) > windowWidth * distanceFraction { return true }
        if abs(translationY) > windowHeight * distanceFraction { return true }
        return false
    }
}

/// A reader surface whose taps go through `ReaderTapArbitration` while a
/// window is open (2.10.0 SPEC 2.4). The book (EPUB) conforms; the PDF and
/// comic hosts conform when they are wired.
@MainActor
protocol ReaderWindowTapGated: AnyObject {
    /// Whether a window is on screen. A tap that reaches the surface is
    /// outside it, since the window is a SwiftUI layer over the page.
    var isWindowOpen: (() -> Bool)? { get set }
    /// 窗口打开时点别处; nil reads as 只关闭.
    var windowOutsideTapSetting: (() -> ReaderTapArbitration.OutsideTapSetting)? { get set }
    /// Milliseconds since the window closed, nil when it never has.
    var millisecondsSinceWindowClosed: (() -> Double?)? { get set }
    var onOutsideTapClose: (() -> Void)? { get set }
}

/// The action row of a window a long press made (SPEC 2.3): which windows
/// have it and how tall it is. The row sits under the scrolling text, so the
/// placement counts its height with the header.
enum ReaderWindowActionRowMetrics {
    static let height: CGFloat = 44

    /// Only a long press (a word or a passage selected, "smart" or "precise")
    /// brings 划线 and 拷贝; a tapped sentence, a comic balloon and a page
    /// the sentence was expanded across do not.
    static func isOffered(for trigger: ReaderTranslationTrigger?) -> Bool {
        switch trigger {
        case .smartSelection, .preciseSelection: return true
        case .quickSentence, .quickWord, .crossPageExpansion, nil: return false
        }
    }
}

/// What a moving selection handle does to a window the reader has dragged
/// (SPEC 2.3: once dragged, the position no longer changes by itself, until
/// the window closes).
enum ReaderWindowFollow {
    /// Whether the position the reader dragged the window to survives a new
    /// request. It does when the window stays open and the new request is a
    /// selection that moved (a handle drag); it does not when the window
    /// closed (`newRequestID` nil, or none before) or another tap took it over.
    static func keepsManualPosition(
        previousRequestID: UUID?,
        newRequestID: UUID?,
        newTrigger: ReaderTranslationTrigger?,
        sameAnchor: Bool = false
    ) -> Bool {
        guard previousRequestID != nil, newRequestID != nil else { return false }
        // Retry and language changes renew the request on the same card.
        if sameAnchor { return true }
        switch newTrigger {
        case .smartSelection, .preciseSelection: return true
        default: return false
        }
    }
}
