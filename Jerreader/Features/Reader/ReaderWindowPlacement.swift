import Foundation

/// Where the reader's floating window (word card or translation) goes, 2.10.0
/// SPEC 2.3 "位置和大小". One pure function: everything is measured in one call,
/// with no asynchronous write-back. Android's twin is
/// shared/.../library/ReaderWindowPlacement.kt; both read
/// shared/parity/reader_window_placement.json (docs in that file's description).
///
/// Units are points (dp on Android) in screen coordinates, y down. The rules
/// follow `ReaderTranslationOverlayPlacement` (ReaderModels.swift) except where
/// SPEC 2.3 says otherwise; the notes in
/// R1-w2-window-rules.md list which
/// value comes from which line there.
enum ReaderWindowPlacement {
    struct Rect: Equatable, Sendable {
        var x: Double
        var y: Double
        var width: Double
        var height: Double

        var minX: Double { x }
        var minY: Double { y }
        var maxX: Double { x + width }
        var maxY: Double { y + height }
        var midX: Double { x + width / 2 }
        var midY: Double { y + height / 2 }

        var isUsable: Bool {
            x.isFinite && y.isFinite && width.isFinite && height.isFinite
                && width > 0 && height > 0
        }

        func intersection(_ other: Rect) -> Rect? {
            let left = max(minX, other.minX)
            let top = max(minY, other.minY)
            let right = min(maxX, other.maxX)
            let bottom = min(maxY, other.maxY)
            guard right > left, bottom > top else { return nil }
            return Rect(x: left, y: top, width: right - left, height: bottom - top)
        }
    }

    struct Point: Equatable, Sendable {
        var x: Double
        var y: Double
    }

    struct Size: Equatable, Sendable {
        var width: Double
        var height: Double
    }

    /// The window's two bottom corners, the ones the reader can drag to resize it (3.0.0 SPEC 9.8).
    enum Corner: String, Sendable {
        case bottomLeft
        case bottomRight
    }

    enum Kind: String, Sendable {
        case word
        case translation
    }

    enum Edge: String, Sendable {
        case above
        case below
        case left
        case right
        /// No usable anchor: the window sits at the top of the safe area.
        case overlay
    }

    /// Which rectangle the window was placed against.
    enum Anchor: String, Sendable {
        case selection
        case focus
        case none
    }

    struct Input: Sendable {
        var screenWidth: Double
        var screenHeight: Double
        /// Where a window may sit, bars already taken off.
        var safe: Rect
        /// The tapped line (the tapped column in vertical writing).
        var focus: Rect
        /// The outer frame of the whole selection.
        var selection: Rect
        var vertical: Bool
        var kind: Kind
        /// Natural height of header plus body.
        var contentHeight: Double
        var headerHeight: Double
        var lineHeight: Double
        /// A word card's natural content width.
        var contentWidth: Double
        /// The edge settled when the content first showed; nil until then.
        var lockedSide: Edge?
        /// Which rectangle that edge was measured from; nil: worked out again.
        var lockedAnchor: Anchor?
        /// Where the reader dragged the window to (top left).
        var userOrigin: Point?
        /// nil: the side with more room (a tie goes above), as iOS does today.
        var prefersBelow: Bool?
        /// A paragraph translation keeps a wider gap (26, else 18).
        var paragraph: Bool
        /// 2.10.0 R2 (R1-窗口-4): the part of `headerHeight` that is a fixed row
        /// under the body (the word window's 发音 / 加入生词本 / 详细, 44). The
        /// height cap is raised by it, so that taking the row out of the
        /// scrolling body leaves the body as tall as it was. Zero for a
        /// window without such a row and for the translation window.
        var footerHeight: Double
        /// 3.0.0 SPEC 9.8: the size the reader dragged the window to; nil (and
        /// a non-finite size) sizes it automatically. With it the window is
        /// that size, held between 200 x 108 and the safe area, its top left at
        /// `userOrigin` (nil: where the automatic window starts), and it is not
        /// moved off the selection.
        var userSize: Size?

        var movementBounds: Rect {
            ReaderWindowPlacement.movementBounds(safe: safe, screenWidth: screenWidth, vertical: vertical)
        }

        init(
            screenWidth: Double,
            screenHeight: Double,
            safe: Rect,
            focus: Rect,
            selection: Rect,
            vertical: Bool = false,
            kind: Kind = .translation,
            contentHeight: Double,
            headerHeight: Double,
            lineHeight: Double,
            contentWidth: Double = 240,
            lockedSide: Edge? = nil,
            lockedAnchor: Anchor? = nil,
            userOrigin: Point? = nil,
            prefersBelow: Bool? = nil,
            paragraph: Bool = false,
            footerHeight: Double = 0,
            userSize: Size? = nil
        ) {
            self.screenWidth = screenWidth
            self.screenHeight = screenHeight
            self.safe = safe
            self.focus = focus
            self.selection = selection
            self.vertical = vertical
            self.kind = kind
            self.contentHeight = contentHeight
            self.headerHeight = headerHeight
            self.lineHeight = lineHeight
            self.contentWidth = contentWidth
            self.lockedSide = lockedSide
            self.lockedAnchor = lockedAnchor
            self.userOrigin = userOrigin
            self.prefersBelow = prefersBelow
            self.paragraph = paragraph
            self.footerHeight = footerHeight
            self.userSize = userSize
        }
    }

    struct Output: Equatable, Sendable {
        var frame: Rect
        var edge: Edge
        var anchor: Anchor
        /// The body's visible height (the window less its header); a whole
        /// number of lines whenever the body scrolls.
        var bodyVisibleHeight: Double
        /// The content is taller than the window: scroll inside, fade the foot.
        var needsScroll: Bool
    }

    // MARK: Constants (see the notes for where each comes from)

    static let minimumHeight = 108.0
    /// The narrowest a window the reader resizes may get (SPEC 9.8).
    static let userMinimumWidth = 200.0
    static let translationMaximumWidth = 320.0
    static let translationScreenMargin = 32.0
    static let wordWidthRange = 200.0...280.0
    static let sideWidth = 220.0
    static let minimumSideWidth = 144.0
    static let horizontalMargin = 16.0
    static let verticalHorizontalMargin = 12.0
    static let verticalGap = 12.0
    static let wordGap = 18.0
    static let paragraphGap = 26.0
    private static let epsilon = 1e-9

    static func maximumHeight(kind: Kind, screenHeight: Double) -> Double {
        switch kind {
        case .translation: return min(max(screenHeight * 0.38, 260), 300)
        case .word: return screenHeight / 3
        }
    }

    // MARK: Layout

    private struct Fit {
        var height: Double
        var body: Double
        var scrolls: Bool
    }

    static func place(_ input: Input) -> Output {
        let screenWidth = max(input.screenWidth, 1)
        let screenHeight = max(input.screenHeight, 1)
        let screen = Rect(x: 0, y: 0, width: screenWidth, height: screenHeight)
        let safe = input.safe.isUsable ? input.safe : screen
        let safeHeight = max(safe.height, 1)
        let minHeight = min(minimumHeight, safeHeight)
        let cap = min(
            max(maximumHeight(kind: input.kind, screenHeight: screenHeight) + max(input.footerHeight, 0), minHeight),
            safeHeight
        )
        let bounds = movementBounds(safe: safe, screenWidth: screenWidth, vertical: input.vertical)
        let left = bounds.minX
        let right = bounds.maxX
        let header = max(input.headerHeight, 0)
        let line = max(input.lineHeight, 1)
        let content = max(input.contentHeight, 0)
        let gap = input.vertical ? verticalGap : (input.paragraph ? paragraphGap : wordGap)

        // The height the window takes when `budget` points are free: the
        // content, or the budget (at most the cap) cut to whole body lines.
        func fit(_ budget: Double) -> Fit {
            let limit = max(min(budget, cap), minHeight)
            if content <= limit + epsilon {
                let height = max(content, minHeight)
                return Fit(height: height, body: max(height - header, 0), scrolls: false)
            }
            let fitting = floor((limit - header) / line + epsilon)
            let required = ceil((minHeight - header) / line - epsilon)
            let lines = max(fitting, required, 1)
            let height = min(header + lines * line, safeHeight)
            return Fit(height: height, body: max(height - header, 0), scrolls: true)
        }
        let whole = fit(cap)

        func widthFor(_ kind: Kind) -> Double {
            let wanted: Double
            switch kind {
            case .translation:
                wanted = min(max(screenWidth - translationScreenMargin, 1), translationMaximumWidth)
            case .word:
                wanted = min(max(input.contentWidth, wordWidthRange.lowerBound), wordWidthRange.upperBound)
            }
            return min(wanted, max(right - left, 1))
        }

        func clampX(_ x: Double, _ width: Double) -> Double {
            min(max(x, left), max(left, right - width))
        }
        func clampY(_ y: Double, _ height: Double) -> Double {
            min(max(y, safe.minY), max(safe.minY, safe.maxY - height))
        }

        func usable(_ rect: Rect) -> Rect? {
            rect.isUsable ? rect.intersection(screen) : nil
        }
        let selectionRect = usable(input.selection)
        let focusRect = usable(input.focus)
        let selectionAnchor = selectionRect ?? focusRect
        let focusAnchor = focusRect ?? selectionRect

        func roomAbove(_ a: Rect) -> Double { max(a.minY - gap - safe.minY, 0) }
        func roomBelow(_ a: Rect) -> Double { max(safe.maxY - gap - a.maxY, 0) }

        // Above or below `anchor`, growing away from it; the near edge stays
        // put while the content streams in, and a safe edge shifts it whole.
        func stacked(
            _ anchor: Rect, _ name: Anchor, below: Bool, centerX: Double, width: Double
        ) -> Output {
            let room = below ? roomBelow(anchor) : roomAbove(anchor)
            let sized = fit(max(room, minHeight))
            let top = below ? anchor.maxY + gap : anchor.minY - gap - sized.height
            return Output(
                frame: Rect(
                    x: clampX(centerX - width / 2, width),
                    y: clampY(top, sized.height),
                    width: width,
                    height: sized.height
                ),
                edge: below ? .below : .above,
                anchor: name,
                bodyVisibleHeight: sized.body,
                needsScroll: sized.scrolls
            )
        }

        // Rule 3: the whole selection first, then the tapped line, then the
        // roomier side of the tapped line, shrunk to it.
        func chooseStacked(centerX: Double, width: Double, useSelectionFirst: Bool) -> Output {
            var candidates: [(Anchor, Rect)] = []
            if useSelectionFirst, let selectionRect { candidates.append((.selection, selectionRect)) }
            if let focusAnchor { candidates.append((.focus, focusAnchor)) }
            for (name, anchor) in candidates {
                let above = roomAbove(anchor)
                let below = roomBelow(anchor)
                let aboveFits = above >= whole.height
                let belowFits = below >= whole.height
                guard aboveFits || belowFits else { continue }
                let placeBelow = aboveFits && belowFits
                    ? (input.prefersBelow ?? (below > above))
                    : belowFits
                return stacked(anchor, name, below: placeBelow, centerX: centerX, width: width)
            }
            let anchor = focusAnchor ?? screen
            let above = roomAbove(anchor)
            let below = roomBelow(anchor)
            let placeBelow = above == below ? (input.prefersBelow ?? false) : below > above
            return stacked(anchor, .focus, below: placeBelow, centerX: centerX, width: width)
        }

        func side(_ anchor: Rect, left onLeft: Bool, width: Double) -> Output {
            let sized = whole
            let x = onLeft ? anchor.minX - gap - width : anchor.maxX + gap
            return Output(
                frame: Rect(
                    x: clampX(x, width),
                    y: clampY(anchor.midY - sized.height / 2, sized.height),
                    width: width,
                    height: sized.height
                ),
                edge: onLeft ? .left : .right,
                anchor: .focus,
                bodyVisibleHeight: sized.body,
                needsScroll: sized.scrolls
            )
        }

        func overlay() -> Output {
            let width = widthFor(input.kind)
            return Output(
                frame: Rect(
                    x: clampX(screenWidth / 2 - width / 2, width),
                    y: clampY(safe.minY, whole.height),
                    width: width,
                    height: whole.height
                ),
                edge: .overlay,
                anchor: .none,
                bodyVisibleHeight: whole.body,
                needsScroll: whole.scrolls
            )
        }

        func placeHorizontal() -> Output {
            let width = widthFor(input.kind)
            let centerSource = input.kind == .word ? focusAnchor : selectionAnchor
            let centerX = (centerSource ?? screen).midX
            if let locked = input.lockedSide, locked == .above || locked == .below {
                let below = locked == .below
                let anchor: (Anchor, Rect)
                if input.lockedAnchor == .focus, let focusAnchor {
                    anchor = (.focus, focusAnchor)
                } else if input.lockedAnchor == .selection, let selectionAnchor {
                    anchor = (.selection, selectionAnchor)
                } else if let selectionAnchor,
                          (below ? roomBelow(selectionAnchor) : roomAbove(selectionAnchor)) >= minHeight {
                    anchor = (.selection, selectionAnchor)
                } else {
                    anchor = (.focus, focusAnchor ?? screen)
                }
                return stacked(anchor.1, anchor.0, below: below, centerX: centerX, width: width)
            }
            if input.lockedSide == .overlay { return overlay() }
            return chooseStacked(centerX: centerX, width: width, useSelectionFirst: true)
        }

        func placeVertical() -> Output {
            let anchor = focusAnchor ?? screen
            let roomLeft = max(anchor.minX - gap - left, 0)
            let roomRight = max(right - gap - anchor.maxX, 0)
            let stackedWidth = widthFor(input.kind)

            if let locked = input.lockedSide {
                switch locked {
                case .left, .right:
                    let room = locked == .left ? roomLeft : roomRight
                    if room >= minimumSideWidth {
                        return side(anchor, left: locked == .left, width: min(sideWidth, floor(room)))
                    }
                case .above, .below:
                    return stacked(
                        anchor, .focus, below: locked == .below,
                        centerX: anchor.midX, width: stackedWidth
                    )
                case .overlay:
                    return overlay()
                }
            }

            let leftFits = roomLeft >= sideWidth
            let rightFits = roomRight >= sideWidth
            if leftFits || rightFits {
                let onLeft = leftFits && rightFits ? roomLeft >= roomRight : leftFits
                return side(anchor, left: onLeft, width: sideWidth)
            }
            if max(roomLeft, roomRight) >= minimumSideWidth {
                let onLeft = roomLeft >= roomRight
                return side(anchor, left: onLeft, width: floor(onLeft ? roomLeft : roomRight))
            }
            // Neither side holds even 144: above or below the column, never on it.
            return chooseStacked(centerX: anchor.midX, width: stackedWidth, useSelectionFirst: false)
        }

        var result: Output
        if selectionAnchor == nil {
            result = overlay()
        } else if input.vertical {
            result = placeVertical()
        } else {
            result = placeHorizontal()
        }

        // Preserve a stable edge until it obscures the expanded selection.
        func avoiding(_ a: Rect, _ name: Anchor) -> Output? {
            let above = roomAbove(a), below = roomBelow(a)
            let l = a.minX - gap - left, r = right - gap - a.maxX
            func lateral() -> Output? {
                guard max(l, r) >= minimumSideWidth else { return nil }
                let onLeft: Bool
                switch input.lockedSide {
                case .left: onLeft = l >= minimumSideWidth
                case .right: onLeft = r < minimumSideWidth
                default: onLeft = l >= r
                }
                var candidate = side(a, left: onLeft, width: min(sideWidth, floor(onLeft ? l : r)))
                candidate.anchor = name
                return candidate
            }
            if input.vertical, let candidate = lateral() { return candidate }
            let down: Bool
            switch input.lockedSide {
            case .below: down = below >= minHeight
            case .above: down = above < minHeight
            default: down = below > above
            }
            if max(above, below) >= minHeight {
                let center = input.kind == .word ? (focusAnchor?.midX ?? a.midX) : a.midX
                let candidate = stacked(a, name, below: down, centerX: center, width: widthFor(input.kind))
                if candidate.frame.intersection(a) == nil { return candidate }
            }
            return lateral()
        }
        if let selectionAnchor, result.frame.intersection(selectionAnchor) != nil {
            if let candidate = avoiding(selectionAnchor, .selection) {
                result = candidate
            } else if let focusAnchor, result.frame.intersection(focusAnchor) != nil {
                result = avoiding(focusAnchor, .focus) ?? result
            }
        }

        // A size of the reader's own: exactly that, within the safe area. The
        // edge and anchor stay the automatic ones.
        if let size = input.userSize, size.width.isFinite, size.height.isFinite {
            let origin = input.userOrigin ?? Point(x: result.frame.x, y: result.frame.y)
            result.frame = userFrame(size: size, origin: origin, safe: bounds)
            result.bodyVisibleHeight = max(result.frame.height - header, 0)
            result.needsScroll = content > result.frame.height + epsilon
            return result
        }

        if let origin = input.userOrigin {
            result.frame.x = clampX(origin.x, result.frame.width)
            result.frame.y = clampY(origin.y, result.frame.height)
            result.frame = settledFrame(result.frame, safe: safe, left: left, right: right,
                                        selection: input.selection, focus: input.focus)
        }
        return result
    }

    // MARK: Resizing (SPEC 9.8)

    /// Moving and resizing share the same screen insets. A wider safe inset already includes the margin.
    static func movementBounds(safe: Rect, screenWidth: Double, vertical: Bool) -> Rect {
        let margin = vertical ? verticalHorizontalMargin : horizontalMargin
        let left = max(safe.minX, margin)
        let right = min(safe.maxX, screenWidth - margin)
        guard right > left else { return safe }
        return Rect(x: left, y: safe.minY, width: right - left, height: safe.height)
    }

    /// The rectangle of a window whose size the reader chose: not below
    /// 200 x 108, not past `safe` (which wins when it is smaller than that),
    /// moved only as far as needed to be inside `safe`.
    static func userFrame(size: Size, origin: Point, safe: Rect) -> Rect {
        let width = min(max(size.width, userMinimumWidth), max(safe.width, 1))
        let height = min(max(size.height, minimumHeight), max(safe.height, 1))
        return Rect(
            x: min(max(origin.x, safe.minX), max(safe.minX, safe.maxX - width)),
            y: min(max(origin.y, safe.minY), max(safe.minY, safe.maxY - height)),
            width: width,
            height: height
        )
    }

    /// Where a corner drag puts the window: `start` is its frame when the drag
    /// began and `dx` / `dy` the finger's whole movement since then (not the
    /// last step). The opposite top corner stays put; only a window that has to
    /// grow to the minimum (a narrow side window at the screen's edge) is pushed
    /// back inside `safe`. The result goes back in as `userOrigin` and `userSize`.
    static func resized(_ start: Rect, corner: Corner, dx: Double, dy: Double, bounds safe: Rect) -> Rect {
        guard start.isUsable, safe.isUsable else { return start }
        let moveX = dx.isFinite ? dx : 0
        let moveY = dy.isFinite ? dy : 0
        let dragsRight = corner == .bottomRight
        let minimumWidth = min(userMinimumWidth, safe.width)
        let widest = dragsRight ? safe.maxX - start.minX : start.maxX - safe.minX
        let width = min(
            max(start.width + (dragsRight ? moveX : -moveX), minimumWidth),
            max(widest, minimumWidth)
        )
        let minimum = min(minimumHeight, safe.height)
        let height = min(max(start.height + moveY, minimum), max(safe.maxY - start.minY, minimum))
        return userFrame(
            size: Size(width: width, height: height),
            origin: Point(x: dragsRight ? start.minX : start.maxX - width, y: start.minY),
            safe: safe
        )
    }

    // Mirror Kotlin. Keep the measured size and use only one axis to
    // correct a collision. An exact fit takes priority over the 2 pt gap.
    static func settledFrame(_ moved: Rect, safe: Rect, left: Double, right: Double,
                             selection: Rect, focus: Rect) -> Rect {
        func clear(_ anchor: Rect) -> Rect? {
            guard anchor.isUsable else { return nil }
            guard moved.intersection(anchor) != nil else { return moved }
            var above = moved, below = moved, before = moved, after = moved
            above.y = max(safe.minY, anchor.minY - moved.height - 2)
            below.y = min(safe.maxY - moved.height, anchor.maxY + 2)
            before.x = max(left, anchor.minX - moved.width - 2)
            after.x = min(right - moved.width, anchor.maxX + 2)
            func distance(_ candidate: Rect) -> Double {
                abs(candidate.x - moved.x) + abs(candidate.y - moved.y)
            }
            return [above, below, before, after].filter { $0.intersection(anchor) == nil }
                .min { distance($0) < distance($1) }
        }
        return clear(selection) ?? clear(focus) ?? moved
    }
}
