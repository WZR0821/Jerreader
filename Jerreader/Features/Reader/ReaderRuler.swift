import Foundation

/// The chapter ruler over the reading progress, 3.0.0 SPEC 9.6 and A.5. Pure
/// functions only. Android's twin is shared/.../library/ReaderRuler.kt; both
/// read shared/parity/reader_ruler.json (rules in that file's `rule`).
///
/// A "progression" is 0...1 through the book. A "cell" is one of the 61 marks
/// (0...60); a cell position may be fractional (progression * 60). Widths and
/// x are points (dp on Android) from the ruler's left edge, times milliseconds.
enum ReaderRuler {
    /// The last cell's index; there are `lastCell + 1` cells.
    static let lastCell = 60
    /// Cells this far from the finger are not raised.
    static let raiseReach = 7.0
    /// How much taller a cell gets for every cell nearer the finger.
    static let raiseStep = 0.24
    static let minimumMarkSpacing = 2
    /// The present progress slider's thumb and the slop beside it.
    static let thumbSize = 22.0
    static let grabSlop = 14.0
    static let tipRange = 0.12 ... 0.88
    static let riffleStep = 1.1
    static let riffleInterval = 95.0
    static let sheetDuration = 360.0
    static let maximumSheets = 3
    static let pageTurnsToForgetOrigin = 3

    private static func clamped(_ progression: Double) -> Double {
        progression.isFinite ? min(max(progression, 0), 1) : 0
    }

    // MARK: Cells

    static func tick(_ progression: Double) -> Int {
        Int((clamped(progression) * Double(lastCell) + 0.5).rounded(.down))
    }

    /// The height factor of `cell`; `finger` is the finger's cell position,
    /// nil when nobody is dragging.
    static func scale(cell: Int, finger: Double?) -> Double {
        guard let finger else { return 1 }
        return 1 + max(0, raiseReach - abs(Double(cell) - finger)) * raiseStep
    }

    static func percent(_ progression: Double) -> Int {
        Int((clamped(progression) * 100 + 0.5).rounded(.down))
    }

    /// The centre of the little sign over the finger, as a share of the
    /// ruler's drawn width from its left; `mirrored` with the ruler.
    static func tipCentre(_ progression: Double, mirrored: Bool = false) -> Double {
        let centre = min(max(clamped(progression), tipRange.lowerBound), tipRange.upperBound)
        return mirrored ? 1 - centre : centre
    }

    // MARK: Chapters

    struct OutlineEntry: Equatable, Sendable {
        var depth: Int
        /// Where it starts in the book; nil while not resolved.
        var start: Double?

        init(depth: Int, start: Double?) {
            self.depth = depth
            self.start = start
        }
    }

    /// The cells that are drawn long: the chapter starts of the shallowest
    /// depth with at least two entries (none: every entry), at least two
    /// cells apart, ascending.
    static func marks(_ outline: [OutlineEntry]) -> [Int] {
        let usable: [(depth: Int, start: Double)] = outline.compactMap { entry in
            guard let start = entry.start, start.isFinite, start >= 0, start <= 1 else { return nil }
            return (entry.depth, start)
        }
        var picked = usable.map(\.start)
        for depth in Set(usable.map(\.depth)).sorted() {
            let level = usable.filter { $0.depth == depth }
            if level.count >= 2 {
                picked = level.map(\.start)
                break
            }
        }
        var result: [Int] = []
        for cell in Set(picked.map { tick($0) }).sorted() {
            if let last = result.last, cell - last < minimumMarkSpacing { continue }
            result.append(cell)
        }
        return result
    }

    /// The index of the last start (in reading order) at or before
    /// `progression`; nil before the first.
    static func chapterIndex(starts: [Double], progression: Double) -> Int? {
        starts.lastIndex { $0 <= progression + 1e-6 }
    }

    /// Whether going `from` one place `to` another passes a chapter start:
    /// one haptic per update however many it passed.
    static func crossesChapter(starts: [Double], from: Double, to: Double) -> Bool {
        let low = min(from, to)
        let high = max(from, to)
        return starts.contains { $0 > low + 1e-9 && $0 <= high + 1e-9 }
    }

    // MARK: Dragging (as ReaderProgressSlider)

    /// The finger's offset from the current place when the touch can pick it
    /// up; nil when it is too far, and the touch is ignored until it lifts.
    static func grab(width: Double, value: Double, mirrored: Bool, startX: Double) -> Double? {
        let usable = max(width - thumbSize, 1)
        let position = mirrored ? 1 - clamped(value) : clamped(value)
        let offset = startX - (thumbSize / 2 + usable * position)
        return abs(offset) <= thumbSize / 2 + grabSlop ? offset : nil
    }

    /// The progression under a finger at `x` that picked up with `grab`.
    static func dragValue(width: Double, grab: Double, mirrored: Bool, x: Double) -> Double {
        let usable = max(width - thumbSize, 1)
        let position = clamped((x - grab - thumbSize / 2) / usable)
        return mirrored ? 1 - position : position
    }

    // MARK: Blank sheets turning while dragging

    struct Riffle: Equatable, Sendable {
        /// The finger's cell position at the last sheet (or the touch down).
        var lastCell: Double
        var lastSheetMs: Double?
        /// When each sheet still turning started.
        var turning: [Double] = []

        /// A drag that starts with the finger at `cell`.
        init(cell: Double) {
            lastCell = cell
        }
    }

    struct RiffleStep: Equatable, Sendable {
        var state: Riffle
        /// nil: no new sheet. Otherwise whether it turns backwards (the
        /// finger went to a lower progression).
        var sheetTurnsBack: Bool?
    }

    static func riffle(_ state: Riffle, ms: Double, cell: Double, reduceMotion: Bool = false) -> RiffleStep {
        var next = state
        next.turning.removeAll { ms - $0 >= sheetDuration }
        let waited = state.lastSheetMs.map { ms - $0 >= riffleInterval } ?? true
        guard !reduceMotion, abs(cell - state.lastCell) > riffleStep, waited,
              next.turning.count < maximumSheets
        else { return RiffleStep(state: next, sheetTurnsBack: nil) }
        next.turning.append(ms)
        next.lastCell = cell
        next.lastSheetMs = ms
        return RiffleStep(state: next, sheetTurnsBack: cell < state.lastCell)
    }

    // MARK: 回到原处

    /// The place left by the first drag. `Origin()` holds nothing, which is
    /// also what returning there and closing the book leave behind.
    struct Origin: Equatable, Sendable {
        var place: Double?
        var pageTurns = 0

        init() {}
    }

    /// A drag was let go: it started at `from` and lands at `to`.
    static func dragged(_ state: Origin, from: Double, to: Double) -> Origin {
        var next = Origin()
        let place = state.place ?? from
        if isACellApart(to, place) { next.place = place }
        return next
    }

    /// The reader turned a page some other way; the third one forgets.
    static func pageTurned(_ state: Origin) -> Origin {
        guard state.place != nil else { return state }
        var next = state
        next.pageTurns += 1
        return next.pageTurns >= pageTurnsToForgetOrigin ? Origin() : next
    }

    /// The N of 回到原处 N%, or nil when the pill is not shown.
    static func originPercent(_ state: Origin, here: Double, dragging: Bool = false) -> Int? {
        guard !dragging, let place = state.place, isACellApart(here, place) else { return nil }
        return percent(place)
    }

    private static func isACellApart(_ a: Double, _ b: Double) -> Bool {
        abs(a - b) * Double(lastCell) >= 1 - 1e-9
    }
}


/// The page-edge marker follows the shelf ribbon’s 120 Hz damped spring.
/// A new page always starts with change zero, including a bookmarked one.
enum PageBookmark {
    static func frame(marked: Bool, change: Int, ms: Int, from: Double = 10) -> (length: Double, tip: Double) {
        func ease(_ elapsed: Int, _ duration: Int) -> Double {
            let x = min(1, max(0, Double(elapsed) / Double(duration)))
            return x * x * (3 - 2 * x)
        }
        if change == 0 { return (marked ? 10 : 0, 0) }
        if change < 0 { return (from * (1 - ease(ms, 240)), 0) }
        if ms >= 520 { return (44 - 34 * ease(ms - 1720, 240), 0) }
        var tip = 0.0, velocity = 103.0
        for _ in 0..<max(0, ms * 120 / 1000) {
            velocity -= (tip * 260 + velocity * 16) / 120
            tip += velocity / 120
        }
        return (44 * ease(ms, 420), tip * (1 - ease(ms - 420, 100)))
    }
}
