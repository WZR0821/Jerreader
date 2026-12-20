import Foundation

/// What one tap on the reader does, 2.10.0 SPEC 2.4 "轻点判定". One pure function
/// from the state and the touch to exactly one action. Android's twin is
/// shared/.../library/ReaderTapArbitration.kt; both read
/// shared/parity/reader_tap_arbitration.json (the rules are in that file's
/// description). Times are milliseconds since the event, nil when it never
/// happened.
enum ReaderTapArbitration {
    enum OutsideTapSetting: String, Sendable {
        /// A tap away from the open window only closes it (default).
        case closeOnly
        /// A tap away from the open window looks up what it hit.
        case lookupNew
    }

    enum ReadingMode: String, Sendable {
        case paged
        case scroll
    }

    enum PageDirection: String, Sendable {
        case leftToRight = "ltr"
        case rightToLeft = "rtl"
    }

    enum Surface: String, Sendable {
        case book
        case comic
        case pdf
    }

    enum Hit: String, Sendable {
        case word
        case text
        case blank
        case link
        case image
    }

    enum Action: String, Sendable {
        case closeWindow
        case lookupWord
        case translate
        case toggleBars
        case pageForward
        case pageBackward
        case followLink
        case none
    }

    struct Input: Sendable {
        var windowOpen = false
        var inWindow = false
        var outsideTapSetting: OutsideTapSetting = .closeOnly
        /// Does not change the action: iOS clears the selection and carries on
        /// with the normal decision, so the caller clears it.
        var hasSelection = false
        /// Does not change the action: a tap on blank toggles, shown or not.
        var barsVisible = false
        var readingMode: ReadingMode = .paged
        /// Informational: the page direction below is what turns pages.
        var vertical = false
        var pageDirection: PageDirection = .leftToRight
        var surface: Surface = .book
        /// Where the finger lifted, and where it went down, in view points.
        var x: Double = 0
        var startX: Double = 0
        var viewWidth: Double = 0
        var hit: Hit = .blank
        var msSinceScrollEnd: Double?
        var msSinceLongPress: Double?
        var msSinceWindowClosed: Double?
        /// The finger moved past the system's touch slop.
        var moved = false
        var holdMs: Double = 0
        var fingers = 1
        var tapTranslate = false
        /// 轻点翻译时轻点边缘不翻页 (only matters while tapTranslate is on).
        var edgeTapNoPageTurn = false
        /// In scroll mode the edges do not turn pages (the default there).
        var scrollPageTurnDisabled = true

        init() {}
    }

    static let maximumHoldMs = 350.0
    static let systemEdge = 20.0
    static let scrollProtectionMs = 300.0
    static let windowCloseProtectionMs = 250.0
    /// `EPUBSelectionGestureGate.defaultSuppressionDuration`, 1.5 s.
    static let longPressProtectionMs = 1500.0

    static func edgeWidth(surface: Surface, viewWidth: Double) -> Double {
        switch surface {
        case .book, .pdf: return max(84, viewWidth * 0.22)
        case .comic: return max(44, viewWidth * 0.12)
        }
    }

    /// Also applies before a reader has ever presented a card. Being
    /// outside a page-turn strip alone would still let this tap read text.
    static func isSystemEdge(x: Double, width: Double) -> Bool {
        x <= systemEdge || x >= width - systemEdge
    }

    static func decide(_ input: Input) -> Action {
        // 1. Not a tap at all.
        if input.moved || input.holdMs > maximumHoldMs || input.fingers != 1 { return .none }
        if isSystemEdge(x: input.startX, width: input.viewWidth) { return .none }

        // 2. Protection windows after another gesture.
        if let ms = input.msSinceScrollEnd, ms < scrollProtectionMs { return .none }
        if let ms = input.msSinceWindowClosed, ms < windowCloseProtectionMs { return .none }
        if let ms = input.msSinceLongPress, ms < longPressProtectionMs { return .none }

        // 3. A window is open.
        if input.windowOpen {
            if input.inWindow { return .none }
            if input.outsideTapSetting == .closeOnly { return .closeWindow }
        }

        // 4/5. The ordinary decision.
        if input.hit == .link { return .followLink }

        let edgesTurnPages = input.readingMode == .paged || !input.scrollPageTurnDisabled
        let edgeSuppressed = input.tapTranslate && input.edgeTapNoPageTurn
        if edgesTurnPages && !edgeSuppressed {
            let edge = edgeWidth(surface: input.surface, viewWidth: input.viewWidth)
            let leftward = input.pageDirection == .leftToRight ? Action.pageBackward : Action.pageForward
            let rightward = input.pageDirection == .leftToRight ? Action.pageForward : Action.pageBackward
            if input.x <= edge { return leftward }
            if input.x >= input.viewWidth - edge { return rightward }
        }

        if input.tapTranslate {
            return input.hit == .word || input.hit == .text ? .translate : .toggleBars
        }
        return input.hit == .word ? .lookupWord : .toggleBars
    }
}

/// Settings written before 2.10.2 only distinguished an explicit disable/enable.
enum ReaderEdgeMode: String, CaseIterable {
    case off = "关", blank = "仅空白处", full = "整侧"
    static let key = "reader.edgeTapMode"
    static func read(_ defaults: UserDefaults = .standard) -> Self {
        if let value = defaults.string(forKey: key), let mode = Self(rawValue: value) { return mode }
        let old = "translation.quickSentenceDisablesTapPageTurns"
        guard defaults.object(forKey: old) != nil else { return .blank }
        return defaults.bool(forKey: old) ? .off : .full
    }
    func includes(x: CGFloat, width: CGFloat, comic: Bool = false) -> Bool {
        let distance = min(x, width - x)
        guard !ReaderTapArbitration.isSystemEdge(x: x, width: width), self != .off else { return false }
        let limit = self == .blank ? min(56, max(36, width * 0.12))
            : ReaderTapArbitration.edgeWidth(surface: comic ? .comic : .book, viewWidth: width)
        return distance <= limit
    }
}
