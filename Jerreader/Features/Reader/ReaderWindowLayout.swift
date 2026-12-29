import SwiftUI
import UIKit

/// Remember whether a touch started while a compact, nonmodal iPad
/// menu was up. UIKit can dismiss it before Readium reports the tap.
/// Never claim a gesture or place a hit target over the reader.
struct ReaderMenuTouchMonitor: UIViewRepresentable {
    let update: (Bool) -> Void

    func makeUIView(context: Context) -> Monitor {
        let view = Monitor()
        view.isUserInteractionEnabled = false
        view.accessibilityElementsHidden = true
        return view
    }

    func updateUIView(_ view: Monitor, context: Context) {
        view.report = update
    }

    final class Monitor: UIView, UIGestureRecognizerDelegate {
        var report: ((Bool) -> Void)?
        private let observer = UITapGestureRecognizer()

        override func didMoveToWindow() {
            super.didMoveToWindow()
            observer.view?.removeGestureRecognizer(observer)
            guard let window else {
                report?(false)
                return
            }
            observer.delegate = self
            observer.cancelsTouchesInView = false
            window.addGestureRecognizer(observer)
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            if let window { report?(hasActiveMenu(in: window)) }
            return false
        }

        private func hasActiveMenu(in view: UIView) -> Bool {
            guard !view.isHidden, view.isUserInteractionEnabled else { return false }
            for case let interaction as UIContextMenuInteraction in view.interactions {
                // SwiftUI buttons can report .compact even at rest. An
                // open menu also has a location inside its source view.
                if interaction.menuAppearance == .compact,
                   view.bounds.contains(interaction.location(in: view)) { return true }
            }
            return view.subviews.reversed().contains { hasActiveMenu(in: $0) }
        }
    }
}

/// The guide reports the intersection in this layer's coordinates, even
/// when the window moves on screen or an undocked keyboard crosses its edge.
struct ReaderKeyboardGuide: UIViewRepresentable {
    @Binding var frame: CGRect?

    func makeUIView(context: Context) -> Probe {
        let view = Probe()
        view.isUserInteractionEnabled = false
        view.accessibilityElementsHidden = true
        let guide = view.keyboardLayoutGuide
        guide.followsUndockedKeyboard = true
        guide.usesBottomSafeArea = false
        // A constrained child ensures a layout pass as the guide moves.
        let marker = UIView()
        marker.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(marker)
        NSLayoutConstraint.activate([
            marker.leadingAnchor.constraint(equalTo: guide.leadingAnchor),
            marker.trailingAnchor.constraint(equalTo: guide.trailingAnchor),
            marker.topAnchor.constraint(equalTo: guide.topAnchor),
            marker.bottomAnchor.constraint(equalTo: guide.bottomAnchor)
        ])
        return view
    }

    func updateUIView(_ view: Probe, context: Context) {
        view.report = { frame = $0 }
    }

    final class Probe: UIView {
        var report: ((CGRect?) -> Void)?
        private var previous: CGRect?

        override func layoutSubviews() {
            super.layoutSubviews()
            let overlap = bounds.intersection(keyboardLayoutGuide.layoutFrame)
            let current = overlap.isEmpty ? nil : overlap
            guard current != previous else { return }
            previous = current
            DispatchQueue.main.async { [weak self] in
                guard let self, self.window != nil, self.previous == current else { return }
                self.report?(current)
            }
        }
    }
}

/// Only restrict the usable canvas. The shared placement algorithm still
/// decides the anchor, side, line count and final position within it.
enum ReaderWindowSpace {
    static func avoiding(_ keyboard: CGRect?, in original: ReaderWindowPlacement.Input) -> ReaderWindowPlacement.Input {
        guard let keyboard, !keyboard.isEmpty, !keyboard.isInfinite else { return original }
        let safe = original.safe
        let canvas = CGRect(x: safe.x, y: safe.y, width: safe.width, height: safe.height)
        let obstacle = keyboard.intersection(canvas)
        guard !obstacle.isEmpty else { return original }

        let gap: CGFloat = 12
        let choices = [
            CGRect(x: canvas.minX, y: canvas.minY, width: canvas.width,
                   height: max(0, obstacle.minY - canvas.minY - gap)),
            CGRect(x: canvas.minX, y: obstacle.maxY + gap, width: canvas.width,
                   height: max(0, canvas.maxY - obstacle.maxY - gap)),
            CGRect(x: canvas.minX, y: canvas.minY, width: max(0, obstacle.minX - canvas.minX - gap),
                   height: canvas.height),
            CGRect(x: obstacle.maxX + gap, y: canvas.minY, width: max(0, canvas.maxX - obstacle.maxX - gap),
                   height: canvas.height)
        ]
        // Prefer a usable editor over a thin strip. A side region may
        // keep all of the original's vertical space beside a floating board.
        func score(_ rect: CGRect) -> CGFloat {
            min(rect.width, 352) * min(rect.height, 360)
        }
        guard let region = choices.filter({ $0.width >= 176 && $0.height >= 88 })
            .max(by: { score($0) < score($1) }) else { return original }
        var adjusted = original
        adjusted.safe = .init(x: region.minX, y: region.minY, width: region.width, height: region.height)
        return adjusted
    }
}

/// Re-measure after a geometry or anchor change, never for each token of
/// a streaming answer. Ignore sub-point noise from the navigator.
struct ReaderWindowLock: Equatable {
    let request: UUID?
    let size: CGSize
    let safe: ReaderWindowPlacement.Rect
    let selection: CGRect
    let focus: CGRect
    let vertical: Bool
    let lineHeight: Double

    init(request: UUID?, input: ReaderWindowPlacement.Input) {
        func anchor(_ r: ReaderWindowPlacement.Rect) -> CGRect {
            guard r.isUsable else { return .zero }
            return CGRect(x: r.x.rounded(), y: r.y.rounded(), width: r.width.rounded(), height: r.height.rounded())
        }
        self.request = request
        size = CGSize(width: input.screenWidth, height: input.screenHeight)
        safe = input.safe
        selection = anchor(input.selection)
        focus = anchor(input.focus)
        vertical = input.vertical
        lineHeight = input.lineHeight
    }
}

/// What the window layout remembers between two passes (2.10.0 SPEC 2.3): the
/// side it settled on when its content first showed, which rectangle that side
/// was measured from, and where it ended up. A plain reference: the layout
/// reads and writes it during a pass, nothing observes it.
final class ReaderWindowLayoutState: @unchecked Sendable {
    /// What the lock belongs to (the request and where it is anchored); a
    /// different key starts the window over.
    private(set) var lockKey: ReaderWindowLock?
    private(set) var lockedSide: ReaderWindowPlacement.Edge?
    private(set) var lockedAnchor: ReaderWindowPlacement.Anchor?
    /// Where the window sat in the layer after the latest pass.
    private(set) var lastFrame: CGRect = .zero
    var panelReference: CGRect?

    func prepare(key: ReaderWindowLock) {
        guard lockKey != key else { return }
        lockKey = key
        panelReference = nil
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
    let requestID: UUID?
    /// Where the reader left the window after dragging it (top left).
    let manualOrigin: CGPoint?
    /// The drag in progress.
    let dragOffset: CGSize
    let avoidsKeyboard: Bool
    /// A taller cap than the standard one: what 让 AI 看图 brings back on a
    /// comic's card and 原文修订 may take half the height. The existing
    /// comic exception, kept outside the shared rules.
    let maximumHeightOverride: CGFloat?
    /// 顶部悬浮: the window sits at the top of the safe area.
    let prefersTop: Bool
    var compactMenu = false
    /// The size the reader dragged the window to (3.0.0 SPEC 9.8).
    var userSize: CGSize? = nil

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
        state.prepare(key: ReaderWindowLock(request: requestID, input: base))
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
        var input = original
        input.lockedSide = state.lockedSide
        input.lockedAnchor = state.lockedAnchor
        input.userOrigin = nil

        // A size of the reader's own: the placement's frame as it is. No
        // raised cap, 顶部悬浮 or settling, keyboard or not.
        if let userSize {
            input.userSize = ReaderWindowPlacement.Size(
                width: Double(userSize.width), height: Double(userSize.height)
            )
            if let manualOrigin {
                input.userOrigin = ReaderWindowPlacement.Point(
                    x: Double(manualOrigin.x + dragOffset.width),
                    y: Double(manualOrigin.y + dragOffset.height)
                )
            }
            let sized = ReaderWindowPlacement.place(input).frame
            let frame = CGRect(x: sized.x, y: sized.y, width: sized.width, height: sized.height)
            state.record(frame: frame)
            return frame
        }

        // The width first (a side window beside a vertical column may be
        // narrowed), then the window measured at that width.
        input.contentHeight = ReaderWindowPlacement.minimumHeight
        let width = CGFloat(ReaderWindowPlacement.place(input).frame.width)
        let measured = window.sizeThatFits(ProposedViewSize(width: width, height: nil)).height
        input.contentHeight = Double(max(measured, 0))
        var output = ReaderWindowPlacement.place(input)
        if !avoidsKeyboard { state.lock(output) }

        if let override = maximumHeightOverride {
            output = Self.raiseCap(output, to: Double(override), input: input)
        }
        if !avoidsKeyboard, prefersTop, !input.vertical {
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
        if !avoidsKeyboard, manualOrigin != nil || dragOffset != .zero {
            let from = manualOrigin ?? CGPoint(x: output.frame.x, y: output.frame.y)
            input.userOrigin = ReaderWindowPlacement.Point(
                x: Double(from.x + dragOffset.width),
                y: Double(from.y + dragOffset.height)
            )
            var moved = output
            let safe = input.safe.isUsable ? input.safe : ReaderWindowPlacement.Rect(
                x: 0, y: 0, width: input.screenWidth, height: input.screenHeight
            )
            let bounds = ReaderWindowPlacement.movementBounds(
                safe: safe, screenWidth: input.screenWidth, vertical: input.vertical
            )
            let leftBound = bounds.minX
            let rightBound = bounds.maxX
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

extension EnvironmentValues {
    /// The width the window's text is set at while a corner is being dragged:
    /// whole steps of 8, so it is not reflowed for every point. Nil: the
    /// window's own width.
    @Entry var readerResizeTextWidth: CGFloat? = nil
}

struct ReaderResizeTextWidth: ViewModifier {
    @Environment(\.readerResizeTextWidth) private var width

    func body(content: Content) -> some View {
        content
            .frame(width: width, alignment: .topLeading)
            .frame(maxWidth: width == nil ? nil : .infinity, alignment: .topLeading)
    }
}

/// The two bottom corners that resize the reader's window (3.0.0 SPEC 9.8):
/// a 44pt target astride each, 16 in from the side (the text starts there) and
/// 24 up from the foot, with an arc on the one farther from its screen edge.
struct ReaderWindowResizing: ViewModifier {
    let layoutState: ReaderWindowLayoutState
    let bounds: ReaderWindowPlacement.Rect
    @Binding var userSize: CGSize?
    @Binding var userOrigin: CGPoint?
    /// The window's frame when the drag in progress began; nil: none.
    @Binding var start: CGRect?

    /// From `ReaderWindowAppear`, which reads it clear of its own transforms.
    @Environment(\.readerWindowOnRight) private var arcOnLeft
    @State private var dragged: ReaderWindowPlacement.Corner?

    static func textWidth(_ size: CGSize?, start: CGRect?) -> CGFloat? {
        guard let size, start != nil else { return nil }
        return (size.width / 8).rounded(.down) * 8
    }

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottomLeading) {
                corner(.bottomLeft).offset(x: -28, y: 20)
            }
            .overlay(alignment: .bottomTrailing) {
                corner(.bottomRight).offset(x: 28, y: 20)
            }
    }

    private func corner(_ corner: ReaderWindowPlacement.Corner) -> some View {
        let far: ReaderWindowPlacement.Corner = arcOnLeft ? .bottomLeft : .bottomRight
        return ReaderWindowCorner(
            corner: corner,
            showsArc: corner == (dragged ?? far),
            bounds: bounds,
            availableHeight: bounds.maxY - Double(layoutState.lastFrame.minY),
            drag: { drag(corner, $0) },
            end: {
                dragged = nil
                start = nil
            },
            reset: {
                userSize = nil
                userOrigin = nil
                start = nil
            },
            step: { points in
                resize(
                    layoutState.lastFrame, corner: corner,
                    dx: corner == .bottomRight ? points : -points, dy: points
                )
            }
        )
    }

    private func drag(_ corner: ReaderWindowPlacement.Corner, _ translation: CGSize) {
        if start == nil {
            // Nothing until the finger really moves.
            guard abs(translation.width) >= 2 || abs(translation.height) >= 2 else { return }
            start = layoutState.lastFrame
        }
        guard let from = start else { return }
        dragged = corner
        resize(from, corner: corner, dx: translation.width, dy: translation.height)
    }

    private func resize(_ from: CGRect, corner: ReaderWindowPlacement.Corner, dx: CGFloat, dy: CGFloat) {
        let result = ReaderWindowPlacement.resized(
            ReaderWindowPlacement.Rect(x: from.minX, y: from.minY, width: from.width, height: from.height),
            corner: corner, dx: Double(dx), dy: Double(dy), bounds: bounds
        )
        userSize = CGSize(width: result.width, height: result.height)
        userOrigin = CGPoint(x: result.x, y: result.y)
    }
}

private struct ReaderWindowCorner: View {
    let corner: ReaderWindowPlacement.Corner
    let showsArc: Bool
    let bounds: ReaderWindowPlacement.Rect
    let availableHeight: Double
    let drag: (CGSize) -> Void
    let end: () -> Void
    let reset: () -> Void
    let step: (CGFloat) -> Void
    @GestureState private var touching = false

    var body: some View {
        let left = corner == .bottomLeft
        let middle: Double = left ? 135 : 45
        return Path { path in
            // Concentric with the card's corner, the stroke inside its edge.
            path.addArc(
                center: CGPoint(x: left ? 28 + JerreaderRadius.card : 16 - JerreaderRadius.card,
                                y: 24 - JerreaderRadius.card),
                radius: JerreaderRadius.card - 1.5,
                startAngle: .degrees(middle - 28),
                endAngle: .degrees(middle + 28),
                clockwise: false
            )
        }
        .stroke(
            showsArc ? (touching ? Color.primary : Color.secondary.opacity(0.6)) : Color.clear,
            style: StrokeStyle(lineWidth: 3, lineCap: .round)
        )
        .frame(width: 44, height: 44)
        .contentShape(Rectangle())
        .gesture(
            DragGesture(minimumDistance: 0, coordinateSpace: .global)
                .updating($touching) { _, state, _ in state = true }
                .onChanged { drag($0.translation) }
                .onEnded { _ in end() }
        )
        .simultaneousGesture(TapGesture(count: 2).onEnded { reset() })
        // Ended or taken away by the system alike.
        .onChange(of: touching) { _, isTouching in
            if !isTouching { end() }
        }
        .accessibilityElement()
        .accessibilityLabel("调整窗口大小")
        .accessibilityAction(named: "放大") { step(40) }
        .accessibilityAction(named: "缩小") { step(-40) }
        .accessibilityIdentifier("window-resize-handle")
#if DEBUG
        .accessibilityValue(ProcessInfo.processInfo.arguments.contains("--jerreader-resize-selection")
            ? "\(bounds.width),\(availableHeight)" : "")
#endif
        .accessibilityHidden(!showsArc)
    }
}
