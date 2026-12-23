import UIKit
import UIKit.UIGestureRecognizerSubclass
import SwiftUI

/// The same state machine is fed real touches and the time-stamped parity traces.
struct ShelfContact {
    enum Phase { case touching, scrolling, lifting, choosing, menu }
    private(set) var phase = Phase.touching
    private(set) var slot: Int
    private let start: CGFloat
    let pitch: CGFloat
    let longPress: Int
    private let ends: [CGFloat]
    private static func index(_ x: CGFloat, _ ends: [CGFloat], _ pitch: CGFloat) -> Int {
        if ends.isEmpty { return Int(floor(x / pitch)) }
        if x < 0 { return -1 }
        var lo = 0, hi = ends.count
        while lo < hi {
            let mid = (lo + hi) / 2
            if x < ends[mid] { hi = mid } else { lo = mid + 1 }
        }
        return lo
    }
    init(x: CGFloat, pitch: CGFloat, longPress: Int, ends: [CGFloat] = []) {
        self.ends = ends
        start = x
        self.pitch = pitch
        self.longPress = longPress
        slot = Self.index(x, ends, pitch)
    }
    mutating func update(ms: Int, x: CGFloat) {
        if phase == .scrolling || phase == .menu { return }
        let moved = abs(x - start) > 6
        if phase == .touching && ms < 200 {
            if moved { phase = .scrolling }
            return
        }
        if phase != .choosing && ms >= longPress { phase = .menu; return }
        if moved { phase = .choosing }
        else if phase == .touching { phase = .lifting }
        slot = Self.index(x, ends, pitch)
    }
    func end(inside: Bool, desk: Int) -> String {
        if phase == .scrolling { return "scroll" }
        if !inside { return "cancel" }
        if phase == .menu { return "menu:\(slot)" }
        return slot == desk ? "open:\(slot)" : "draw:\(slot)"
    }
}

final class ShelfRecognizer: UIGestureRecognizer {
    var changed: ((Int?, CGFloat, String?) -> Void)?
    var beginDrag: (() -> Bool)?
    var coast: ((CGFloat) -> Void)?
    private var interrupted = false
    private var previousTime: TimeInterval = 0
    private var velocity: CGFloat = 0
    var pitch: CGFloat = 36
    var ends: [CGFloat] = []
    var desk = 5
    var position: CGFloat = 0
    var shelfSize: CGSize = .zero
    var converter: UIGestureRecognizerRepresentableCoordinateSpaceConverter?
    private func point(_ t: UITouch) -> CGPoint {
        converter?.convert(globalPoint: t.location(in: nil)) ?? t.location(in: view)
    }
    private var contact: ShelfContact?
    private var down = TimeInterval.zero
    private var previous = CGPoint.zero
    private var hold: Task<Void, Never>?
    private var menuDisplayed = false
    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        guard let t = touches.first, contact == nil else { state = .cancelled; return }
        interrupted = beginDrag?() ?? false
        velocity = 0
        previousTime = t.timestamp
        down = t.timestamp
        previous = point(t)
        let duration = Int(UILongPressGestureRecognizer().minimumPressDuration * 1000)
        contact = ShelfContact(x: previous.x - position, pitch: pitch, longPress: duration, ends: ends)
        state = .began
        hold = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(200))
            guard !Task.isCancelled else { return }
            self?.sample(ms: 200, end: false)
            try? await Task.sleep(for: .milliseconds(max(0, duration - 200)))
            guard !Task.isCancelled else { return }
            self?.sample(ms: duration, end: false)
        }
    }
    private func sample(ms: Int, end: Bool, delta: CGFloat = 0) {
        guard !menuDisplayed, var value = contact else { return }
        value.update(ms: ms, x: previous.x - position)
        contact = value
        let inside = CGRect(origin: .zero, size: shelfSize).contains(previous) && (0..<(ends.isEmpty ? 19 : ends.count)).contains(value.slot)
        if value.phase == .menu || end {
            hold?.cancel()
            menuDisplayed = value.phase == .menu
            let action = interrupted && value.phase == .touching ? "cancel" : value.end(inside: inside, desk: desk)
            changed?(nil, 0, action)
            if value.phase == .scrolling { coast?(velocity) }
        } else if value.phase == .scrolling {
            hold?.cancel()
            changed?(nil, delta, nil)
        } else if value.phase != .touching {
            changed?(inside ? value.slot : nil, 0, nil)
        }
    }
    private func move(_ touches: Set<UITouch>, end: Bool) {
        guard let t = touches.first else { return }
        let before = previous
        previous = point(t)
        let elapsed = t.timestamp - previousTime
        if elapsed > 0.09 { velocity = 0 }
        else if elapsed > 0 && (!end || previous != before) {
            let instant = (previous.x - before.x) / elapsed
            let k = min(1, elapsed * 32)
            velocity += (instant - velocity) * k
        }
        previousTime = t.timestamp
        sample(ms: Int(((t.timestamp - down) * 1000).rounded()), end: end, delta: previous.x - before.x)
        state = end ? .ended : .changed
    }
    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) { move(touches, end: false) }
    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) { move(touches, end: true) }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) {
        if !menuDisplayed { changed?(nil, 0, "cancel") }
        state = .cancelled
    }
    override func reset() {
        hold?.cancel()
        contact = nil
        menuDisplayed = false
        super.reset()
    }
}

struct ShelfRecognizerBridge: UIGestureRecognizerRepresentable {
    var desk: Int
    var position: CGFloat
    var size: CGSize
    var ends: [CGFloat] = []
    var beginDrag: (() -> Bool)? = nil
    var coast: ((CGFloat) -> Void)? = nil
    var changed: (Int?, CGFloat, String?) -> Void
    func makeUIGestureRecognizer(context: Context) -> ShelfRecognizer {
        let r = ShelfRecognizer(target: nil, action: nil)
        updateUIGestureRecognizer(r, context: context)
        return r
    }
    func updateUIGestureRecognizer(_ recognizer: ShelfRecognizer, context: Context) {
        recognizer.beginDrag = beginDrag
        recognizer.coast = coast
        recognizer.changed = changed
        recognizer.desk = desk
        recognizer.ends = ends
        recognizer.converter = context.converter
        recognizer.position = position
        recognizer.shelfSize = size
    }
    func handleUIGestureRecognizerAction(_ recognizer: ShelfRecognizer, context: Context) {}
}
