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
        let result = solve(window, in: bounds)
        window.place(
            at: CGPoint(x: bounds.minX + result.minX, y: bounds.minY + result.minY),
            anchor: .topLeading,
            proposal: ProposedViewSize(width: result.width, height: result.height)
        )
    }

    private func solve(_ window: LayoutSubview, in bounds: CGRect) -> CGRect {
        state.prepare(key: lockKey)
        var input = base
        input.lockedSide = state.lockedSide
        input.lockedAnchor = state.lockedAnchor
        input.userOrigin = nil

        // The width first (a side window beside a vertical column may be
        // narrowed), then the window measured at that width.
        input.contentHeight = ReaderWindowPlacement.minimumHeight
        let width = CGFloat(ReaderWindowPlacement.place(input).frame.width)
        let measured = window.sizeThatFits(ProposedViewSize(width: width, height: nil)).height
        input.contentHeight = Double(max(measured, 0))
        var output = ReaderWindowPlacement.place(input)
        state.lock(output)

        if let override = maximumHeightOverride {
            output = Self.raiseCap(output, to: Double(override), input: input)
        }
        if let keyboardTop {
            output = Self.aboveKeyboard(output, keyboardTop: Double(keyboardTop), input: input)
        } else if prefersTop, !input.vertical {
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
            output = moved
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
        let height = min(input.contentHeight, cap, max(room, ReaderWindowPlacement.minimumHeight))
        guard height > output.frame.height else { return output }
        if output.edge == .above { result.frame.y = output.frame.maxY - height }
        result.frame.height = height
        result.frame.y = min(max(result.frame.y, safe.minY), max(safe.minY, safe.maxY - height))
        result.bodyVisibleHeight = height - input.headerHeight
        result.needsScroll = input.contentHeight > height + 0.5
        return result
    }

    /// Typing a follow-up: the window sits just above the keyboard, centred,
    /// and may cover the text for that time (2.1.0 section 5).
    nonisolated static func aboveKeyboard(
        _ output: ReaderWindowPlacement.Output,
        keyboardTop: Double,
        input: ReaderWindowPlacement.Input
    ) -> ReaderWindowPlacement.Output {
        var result = output
        let room = keyboardTop - 12 - input.safe.minY
        let cap = max(
            min(ReaderWindowPlacement.maximumHeight(kind: input.kind, screenHeight: input.screenHeight), room),
            ReaderWindowPlacement.minimumHeight
        )
        let height = min(max(input.contentHeight, ReaderWindowPlacement.minimumHeight), cap)
        result.frame.height = height
        result.frame.y = keyboardTop - 12 - height
        result.frame.x = min(
            max(input.screenWidth / 2 - result.frame.width / 2, 16),
            max(16, input.screenWidth - 16 - result.frame.width)
        )
        result.bodyVisibleHeight = height - input.headerHeight
        result.needsScroll = input.contentHeight > height + 0.5
        return result
    }
}
