import SwiftUI

/// What the window layout remembers between two passes (2.10.0 SPEC 2.3): the
/// side it settled on when its content first showed, which rectangle that side
/// was measured from, and where it ended up. A plain reference: the layout
/// reads and writes it during a pass, nothing observes it.
final class ReaderWindowLayoutState: @unchecked Sendable {
    /// What the lock belongs to (the request and where it is anchored); a
    /// different key starts the window over.
    private(set) var lockKey: String?
    private(set) var lockedSide: ReaderWindowPlacement.Edge?
    private(set) var lockedAnchor: ReaderWindowPlacement.Anchor?
    /// Where the window sat in the layer after the latest pass.
    private(set) var lastFrame: CGRect = .zero
    var panelReference: CGRect?

    func prepare(key: String) {
        guard lockKey != key else { return }
        lockKey = key
        lockedSide = nil
        lockedAnchor = nil
    }

    func lock(_ output: ReaderWindowPlacement.Output) {
        if lockedSide == nil {
            lockedSide = output.edge
            lockedAnchor = output.anchor
        }
    }

    func record(frame: CGRect) {
        lastFrame = frame
    }
}

/// The reader window's whole layer: one subview, the window, placed by
/// `ReaderWindowPlacement` in the same pass that measures it. The window is
/// measured at its width with its height unspecified (a scroll view then
/// reports its content), the pure function turns that
/// into a frame (and, when the text is taller than the cap, a whole number
/// of lines), and the window is proposed exactly that frame. There is no
/// measurement written back into view state, so a frame never lags the
/// content by a pass.
struct ReaderWindowLayout: Layout {
    /// Everything but the content height and the settled side.
    let base: ReaderWindowPlacement.Input
    let state: ReaderWindowLayoutState
    let lockKey: String
    /// Where the reader left the window after dragging it (top left).
    let manualOrigin: CGPoint?
    /// The drag in progress.
    let dragOffset: CGSize
    /// The keyboard's top edge in this layer while a follow-up is typed.
    let keyboardTop: CGFloat?
    /// A taller cap than the standard one: what 让 AI 看图 brings back on a
    /// comic's card and 原文修订 may take half the height. The existing
    /// comic exception, kept outside the shared rules.
    let maximumHeightOverride: CGFloat?
    /// 顶部悬浮: the window sits at the top of the safe area.
    let prefersTop: Bool
    var compactMenu = false

    func sizeThatFits(
        proposal: ProposedViewSize,
        subviews: Subviews,
        cache: inout ()
    ) -> CGSize {
        CGSize(
            width: proposal.width ?? CGFloat(base.screenWidth),
            height: proposal.height ?? CGFloat(base.screenHeight)
        )
    }

    func placeSubviews(
        in bounds: CGRect,
        proposal: ProposedViewSize,
        subviews: Subviews,
        cache: inout ()
    ) {
        guard let window = subviews.first else { return }
        var input = base
        if subviews.count > 1 {
            let panel = subviews[1]
            let reference = state.panelReference ?? state.lastFrame
            state.panelReference = reference
            let safe = CGRect(x: input.safe.x, y: input.safe.y, width: input.safe.width, height: input.safe.height)
            let width = max(1, min(compactMenu ? 248 : 280, safe.width - 16))
            let gap: CGFloat = 10
            let side = safe.width >= 600
            let wanted = compactMenu
                ? max(48, panel.sizeThatFits(ProposedViewSize(width: width, height: nil)).height)
                : 252
            var height = max(1, min(wanted, safe.height - (side ? 0 : gap + 108)))
            let x: CGFloat
            let y: CGFloat
            if side {
                let onLeft = reference.midX > safe.midX
                x = onLeft ? safe.minX : safe.maxX - width
                y = min(max(reference.midY - height / 2, safe.minY), safe.maxY - height)
                if onLeft { input.safe.x += width + gap }
                input.safe.width -= width + gap
            } else {
                x = min(max(reference.midX - width / 2, safe.minX), safe.maxX - width)
                var onTop = reference.midY > safe.midY
                var upper = reference.minY
                var lower = reference.maxY
                // Count the highlighted text as occupied too. In a narrow gap
                // the panel scrolls instead of hiding the selected balloon.
                if let source = input.selection.intersection(input.safe),
                   source.maxX > x, source.minX < x + width {
                    upper = min(upper, CGFloat(source.minY))
                    lower = max(lower, CGFloat(source.maxY))
                    let above = upper - safe.minY - gap
                    let below = safe.maxY - lower - gap
                    if max(above, below) >= (compactMenu ? 48 : 108) {
                        onTop = above >= below
                        height = min(height, max(above, below))
                    }
                }
                if compactMenu {
                    let nearCard = onTop ? upper - gap - height : lower + gap
                    y = min(max(nearCard, safe.minY), safe.maxY - height)
                } else {
                    y = onTop ? safe.minY : safe.maxY - height
                }
                if onTop { input.safe.y += height + gap }
                input.safe.height = max(1, input.safe.height - height - gap)
            }
            panel.place(at: CGPoint(x: bounds.minX + x, y: bounds.minY + y), anchor: .topLeading,
                        proposal: ProposedViewSize(width: width, height: height))
        } else { state.panelReference = nil }
        let result = solve(window, input: input)
        window.place(
            at: CGPoint(x: bounds.minX + result.minX, y: bounds.minY + result.minY),
            anchor: .topLeading,
            proposal: ProposedViewSize(width: result.width, height: result.height)
        )
    }

    private func solve(_ window: LayoutSubview, input original: ReaderWindowPlacement.Input) -> CGRect {
        state.prepare(key: lockKey)
        var input = original
        input.lockedSide = state.lockedSide
        input.lockedAnchor = state.lockedAnchor
        input.userOrigin = nil
        if let keyboardTop {
            input.safe.height = max(1, min(input.safe.height, Double(keyboardTop) - 12 - input.safe.minY))
            input.lockedSide = nil
            input.lockedAnchor = nil
        }

        // The width first (a side window beside a vertical column may be
        // narrowed), then the window measured at that width.
        input.contentHeight = ReaderWindowPlacement.minimumHeight
        let width = CGFloat(ReaderWindowPlacement.place(input).frame.width)
        let measured = window.sizeThatFits(ProposedViewSize(width: width, height: nil)).height
        input.contentHeight = Double(max(measured, 0))
        var output = ReaderWindowPlacement.place(input)
        if keyboardTop == nil { state.lock(output) }

        if let override = maximumHeightOverride {
            output = Self.raiseCap(output, to: Double(override), input: input)
        }
        if keyboardTop == nil, prefersTop, !input.vertical {
            // 顶部悬浮 is a preference, not permission to cover the sentence being
            // translated (the rule of the old placement): the top of the safe
            // area when that is clear of the selection, else wherever the
            // placement put the window, above or below it.
            let gap = input.paragraph
                ? ReaderWindowPlacement.paragraphGap : ReaderWindowPlacement.wordGap
            let anchor = input.selection.isUsable ? input.selection : input.focus
            var atTop = output.frame
            atTop.y = input.safe.minY
            let covers = anchor.isUsable && atTop.intersection(ReaderWindowPlacement.Rect(
                x: anchor.x - gap, y: anchor.y - gap,
                width: anchor.width + 2 * gap, height: anchor.height + 2 * gap
            )) != nil
            if !covers { output.frame.y = input.safe.minY }
        }

        // A window the reader dragged stays where it was put; a drag in
        // progress moves it from there. Neither while the keyboard is up.
        if keyboardTop == nil, manualOrigin != nil || dragOffset != .zero {
            let from = manualOrigin ?? CGPoint(x: output.frame.x, y: output.frame.y)
            input.userOrigin = ReaderWindowPlacement.Point(
                x: Double(from.x + dragOffset.width),
                y: Double(from.y + dragOffset.height)
            )
            var moved = output
            let safe = input.safe.isUsable ? input.safe : ReaderWindowPlacement.Rect(
                x: 0, y: 0, width: input.screenWidth, height: input.screenHeight
            )
            let margin = input.vertical ? 12.0 : 16.0
            let leftBound = max(safe.minX, margin)
            let rightBound = max(leftBound, min(safe.maxX, input.screenWidth - margin))
            moved.frame.x = min(max(input.userOrigin!.x, leftBound), max(leftBound, rightBound - moved.frame.width))
            moved.frame.y = min(max(input.userOrigin!.y, safe.minY), max(safe.minY, safe.maxY - moved.frame.height))
            output.frame = dragOffset != .zero ? moved.frame : ReaderWindowPlacement.settledFrame(
                moved.frame, safe: safe, left: leftBound, right: rightBound,
                selection: input.selection, focus: input.focus
            )
        }

        let frame = CGRect(
            x: output.frame.x, y: output.frame.y,
            width: output.frame.width, height: output.frame.height
        )
        state.record(frame: frame)
        return frame
    }

    /// 漫画看图 and 原文修订: the standard cap is lifted to `cap`, growing on
    /// the side the window already took.
    nonisolated static func raiseCap(
        _ output: ReaderWindowPlacement.Output,
        to cap: Double,
        input: ReaderWindowPlacement.Input
    ) -> ReaderWindowPlacement.Output {
        guard cap > output.frame.height, input.contentHeight > output.frame.height + 0.5 else {
            return output
        }
        var result = output
        let safe = input.safe.isUsable ? input.safe : ReaderWindowPlacement.Rect(
            x: 0, y: 0, width: input.screenWidth, height: input.screenHeight
        )
        let room: Double
        switch output.edge {
        case .above: room = output.frame.maxY - safe.minY
        case .below: room = safe.maxY - output.frame.minY
        default: room = safe.height
        }
        let height = min(safe.height, input.contentHeight, cap, max(room, ReaderWindowPlacement.minimumHeight))
        guard height > output.frame.height else { return output }
        if output.edge == .above { result.frame.y = output.frame.maxY - height }
        result.frame.height = height
        result.frame.y = min(max(result.frame.y, safe.minY), max(safe.minY, safe.maxY - height))
        result.bodyVisibleHeight = height - input.headerHeight
        result.needsScroll = input.contentHeight > height + 0.5
        return result
    }
}
