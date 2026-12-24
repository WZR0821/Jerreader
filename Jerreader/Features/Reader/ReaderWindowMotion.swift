import SwiftUI
#if DEBUG
import UIKit
#endif

// 3.0.0 SPEC 9.3 and A.5: a reader window grows out of the tapped character and
// goes back into it. The window is laid out at its final size from the start;
// only scale, place and opacity move, so no frame redraws its glass or shadow,
// and a translation that arrives while it grows goes in when it is done.

@MainActor
enum ReaderWindowMotion {
    /// Where on the window layer the open window shrinks to as it closes; nil
    /// when its character is no longer on screen: it fades where it is.
    static var collapseAnchor: UnitPoint?

    /// The last tap a PDF or comic page made a window from (window
    /// coordinates): their requests carry no frame of the tapped character.
    static var tapInWindow: CGPoint?

    /// How long a window takes to look full size. Its content stays as it is
    /// meanwhile: putting the text in holds the main thread, and the growth
    /// would be over by the next frame.
    static let growth: Duration = .milliseconds(500)

    /// When the window growing now is done; nil or past: none is.
    static var growthEnds: ContinuousClock.Instant?

    static var isGrowing: Bool {
        growthEnds.map { ContinuousClock.now < $0 } ?? false
    }

    /// Returns once no window is growing, at once when none is.
    static func grown() async {
        while let end = growthEnds, ContinuousClock.now < end, !Task.isCancelled {
            try? await ContinuousClock().sleep(until: end, tolerance: nil)
        }
    }

    /// The character a window grows from, in window coordinates.
    static func origin(focus: CGRect?, selection: CGRect?) -> CGPoint? {
        if let focus, !focus.isNull, !focus.isEmpty {
            return CGPoint(x: focus.midX, y: focus.midY)
        }
        guard let selection, !selection.isNull, !selection.isEmpty else { return nil }
        let tap = tapInWindow ?? CGPoint(x: selection.midX, y: selection.midY)
        return CGPoint(
            x: min(max(tap.x, selection.minX), selection.maxX),
            y: min(max(tap.y, selection.minY), selection.maxY)
        )
    }
}

extension EnvironmentValues {
    /// Whether the window's rows have been told to come in.
    @Entry var readerWindowRowsShown = true
    /// Whether the window sits right of its layer's middle.
    @Entry var readerWindowOnRight = false
}

/// The window coming out of `origin` (window coordinates; nil only fades).
struct ReaderWindowAppear: ViewModifier {
    let origin: CGPoint?
    /// The layer the window closes within, window coordinates.
    let layer: CGRect

    /// The side of the character the window starts from.
    private static let seed: CGFloat = 24

    @Environment(\.storeReducedMotion) private var reduced
    /// The window as first laid out.
    @State private var frame: CGRect?
    @State private var shown = false
    @State private var placed = false
    @State private var grown = false
    @State private var onRight = false

    func body(content: Content) -> some View {
        let scale = startScale
        let offset = startOffset
        content
            .environment(\.readerWindowRowsShown, shown)
            .environment(\.readerWindowOnRight, onRight)
            .scaleEffect(x: grown ? 1 : scale.width, y: grown ? 1 : scale.height)
            .offset(placed ? .zero : offset)
            .opacity(shown ? 1 : 0)
            // Outside the three above: read inside them, the place on screen
            // changes, and is worked out again, with every frame.
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { new in
                let isRight = new.midX > layer.midX
                if isRight != onRight { onRight = isRight }
                if frame == nil, !new.isEmpty {
#if DEBUG
                    ReaderOpeningTrace.mark("firstLayout")
#endif
                    frame = new
                }
            }
            .onChange(of: frame != nil) { _, ready in
                if ready { appear() }
            }
            .onChange(of: origin, initial: true) { aimClose() }
            .onChange(of: layer) { aimClose() }
    }

    private var startScale: CGSize {
        guard !reduced, origin != nil, let frame else { return CGSize(width: 1, height: 1) }
        return CGSize(width: min(1, Self.seed / frame.width), height: min(1, Self.seed / frame.height))
    }

    private var startOffset: CGSize {
        guard !reduced, let origin, let frame else { return .zero }
        return CGSize(width: origin.x - frame.midX, height: origin.y - frame.midY)
    }

    private func appear() {
        if reduced {
            placed = true
            grown = true
            withAnimation(.easeInOut(duration: 0.18)) { shown = true }
            return
        }
        let grows = origin != nil
        if grows { ReaderWindowMotion.growthEnds = ContinuousClock.now + ReaderWindowMotion.growth }
        // A window's first layout (its text, its glass) can hold the main thread
        // for a while, and a spring started before that is over by the next frame.
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(16))
            if grows { ReaderWindowMotion.growthEnds = ContinuousClock.now + ReaderWindowMotion.growth }
#if DEBUG
            ReaderOpeningTrace.mark("animation")
#endif
            withAnimation(.easeOut(duration: 0.09)) { shown = true }
            withAnimation(.interpolatingSpring(stiffness: 330, damping: 29)) { placed = true }
#if DEBUG
            withAnimation(.interpolatingSpring(stiffness: 210, damping: 21.5).delay(0.07),
                          completionCriteria: .logicallyComplete) {
                grown = true
            } completion: {
                ReaderOpeningTrace.mark("grown")
            }
#else
            withAnimation(.interpolatingSpring(stiffness: 210, damping: 21.5).delay(0.07)) { grown = true }
#endif
        }
    }

    private func aimClose() {
        guard let origin, layer.width > 0, layer.height > 0, layer.contains(origin) else {
            ReaderWindowMotion.collapseAnchor = nil
            return
        }
        ReaderWindowMotion.collapseAnchor = UnitPoint(
            x: (origin.x - layer.minX) / layer.width,
            y: (origin.y - layer.minY) / layer.height
        )
    }
}

/// The closing half: the whole window layer shrinks about the character. The
/// anchor is read as it closes, so a turned page can take it away first.
private struct ReaderWindowCollapse: ViewModifier {
    let closed: Bool

    func body(content: Content) -> some View {
        let anchor = ReaderWindowMotion.collapseAnchor
        content
            .scaleEffect(closed && anchor != nil ? 0.06 : 1, anchor: anchor ?? .center)
            .opacity(closed ? 0 : 1)
    }
}

extension AnyTransition {
    @MainActor static var readerWindowClose: AnyTransition {
        .modifier(active: ReaderWindowCollapse(closed: true), identity: ReaderWindowCollapse(closed: false))
    }
}

/// Row `index` of a window (header, body, action row) comes in after the
/// window has started to grow, each a little after the one above.
private struct ReaderWindowRow: ViewModifier {
    let index: Int
    @Environment(\.readerWindowRowsShown) private var shown
    @Environment(\.storeReducedMotion) private var reduced

    func body(content: Content) -> some View {
        content
            .opacity(shown ? 1 : 0)
            .animation(
                reduced ? nil : .easeOut(duration: 0.38).delay(0.21 + Double(index) * 0.085),
                value: shown
            )
    }
}

extension View {
    func readerWindowRow(_ index: Int) -> some View {
        modifier(ReaderWindowRow(index: index))
    }
}

#if DEBUG
/// Only installed for the offline opening test. Fail immediately so no tap is claimed.
@MainActor
final class ReaderOpeningTrace: UIGestureRecognizer {
    private static weak var active: ReaderOpeningTrace?
    private var displayLink: CADisplayLink?
    private var start = 0.0
    private var frames: [Int] = []
    private var events: [String: Int] = [:]
    private var report: UIView?

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        state = .failed
        guard let touch = touches.first else { return }
        displayLink?.invalidate()
        report?.removeFromSuperview()
        Self.active = self
        start = touch.timestamp
        events = [:]
        frames = []
        let link = CADisplayLink(target: self, selector: #selector(sample))
        displayLink = link
        link.add(to: .main, forMode: .common)
    }

    private var elapsed: Int { Int(((CACurrentMediaTime() - start) * 1_000).rounded()) }

    static func mark(_ name: String) {
        guard let trace = active, trace.events[name] == nil else { return }
        trace.events[name] = trace.elapsed
    }

    @objc private func sample() {
        let time = elapsed
        frames.append(time)
        // On past the text: the update that puts it in lies between two callbacks.
        let text = [events["stream"], events["answer"]].compactMap { $0 }.min()
        let mounted = text.map { shown in frames.filter { $0 > shown }.count >= 2 } ?? false
        guard (events["grown"] != nil && mounted) || time > 8_000 else { return }
        displayLink?.invalidate()
        displayLink = nil
        guard Self.active === self, let window = view?.window else { return }
        Self.active = nil
        // Preserve actual callback times, including missed vsyncs. Report the first
        // interval from finger-down separately from consecutive display callbacks.
        // The growth is also reported by itself, cut to its half second.
        let begin = events["animation"] ?? 0
        let end = begin + 500
        let growthGap = zip(frames, frames.dropFirst()).map { min($0.1, end) - max($0.0, begin) }.max() ?? 0
        let data: [String: Any] = ["framesMs": frames, "eventsMs": events,
                                   "growthFrames": frames.filter { $0 >= begin && $0 <= end }.count,
                                   "growthMaxGapMs": max(0, growthGap),
                                   "maxGapMs": zip(frames, frames.dropFirst()).map { $0.1 - $0.0 }.max() ?? 0]
        guard let bytes = try? JSONSerialization.data(withJSONObject: data, options: .sortedKeys) else { return }
        let marker = UIView(frame: CGRect(x: 4, y: window.bounds.midY, width: 1, height: 1))
        marker.isUserInteractionEnabled = false
        marker.isAccessibilityElement = true
        marker.accessibilityIdentifier = "reader-opening-trace"
        marker.accessibilityLabel = "点句帧间隔"
        marker.accessibilityValue = String(decoding: bytes, as: UTF8.self)
        window.addSubview(marker)
        report = marker
    }
}
#endif
