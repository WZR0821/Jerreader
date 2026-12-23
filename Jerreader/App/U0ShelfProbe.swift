#if DEBUG
import UIKit
import UIKit.UIGestureRecognizerSubclass
import SwiftUI

/// The same state machine is fed real touches and the time-stamped parity traces.
struct ProbeShelfContact {
    enum Phase { case touching, scrolling, lifting, choosing, menu }
    private(set) var phase = Phase.touching
    private(set) var slot: Int
    private let start: CGFloat
    let pitch: CGFloat
    let longPress: Int
    init(x: CGFloat, pitch: CGFloat, longPress: Int) {
        start = x
        self.pitch = pitch
        self.longPress = longPress
        slot = Int(floor(x / pitch))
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
        slot = Int(floor(x / pitch))
    }
    func end(inside: Bool, desk: Int) -> String {
        if phase == .scrolling { return "scroll" }
        if phase == .menu { return "menu:\(slot)" }
        if !inside { return "cancel" }
        return slot == desk ? "open:\(slot)" : "draw:\(slot)"
    }
}

private final class ProbeRecognizer: UIGestureRecognizer {
    var changed: ((Int?, CGFloat, String?) -> Void)?
    var pitch: CGFloat = 36
    var desk = 5
    var position: CGFloat = 0
    var shelfSize: CGSize = .zero
    var converter: UIGestureRecognizerRepresentableCoordinateSpaceConverter?
    private func point(_ t: UITouch) -> CGPoint {
        converter?.convert(globalPoint: t.location(in: nil)) ?? t.location(in: view)
    }
    private var contact: ProbeShelfContact?
    private var down = TimeInterval.zero
    private var previous = CGPoint.zero
    private var hold: Task<Void, Never>?
    private var menuDisplayed = false
    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        guard let t = touches.first, contact == nil else { state = .cancelled; return }
        down = t.timestamp
        previous = point(t)
        let duration = Int(UILongPressGestureRecognizer().minimumPressDuration * 1000)
        contact = ProbeShelfContact(x: previous.x - position, pitch: pitch, longPress: duration)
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
        let inside = CGRect(origin: .zero, size: shelfSize).contains(previous) && (0..<19).contains(value.slot)
        if value.phase == .menu || end {
            hold?.cancel()
            menuDisplayed = value.phase == .menu
            changed?(nil, 0, value.end(inside: inside, desk: desk))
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

private struct ShelfRecognizerBridge: UIGestureRecognizerRepresentable {
    var desk: Int
    var position: CGFloat
    var size: CGSize
    var changed: (Int?, CGFloat, String?) -> Void
    func makeUIGestureRecognizer(context: Context) -> ProbeRecognizer {
        let r = ProbeRecognizer(target: nil, action: nil)
        updateUIGestureRecognizer(r, context: context)
        return r
    }
    func updateUIGestureRecognizer(_ recognizer: ProbeRecognizer, context: Context) {
        recognizer.changed = changed
        recognizer.desk = desk
        recognizer.converter = context.converter
        recognizer.position = position
        recognizer.shelfSize = size
    }
    func handleUIGestureRecognizerAction(_ recognizer: ProbeRecognizer, context: Context) {}
}

/// Orthographic projection about the common edge of two perpendicular faces.
nonisolated struct ProbeBinding: View, Animatable {
    var angle: Double
    var title = "銀河鉄道の夜"
    var animatableData: Double {
        get { angle }
        set { angle = newValue }
    }
    @MainActor var body: some View {
        let radians = min(.pi / 2, max(0, angle))
        let spine = 34 * cos(radians)
        let cover = 110 * sin(radians)
        ZStack(alignment: .leading) {
            spineFace
                .scaleEffect(x: cos(radians), y: 1, anchor: .leading)
            ZStack {
                LinearGradient(colors: [Color(red: 0.06, green: 0.21, blue: 0.23), .teal, Color(red: 0.06, green: 0.26, blue: 0.25)], startPoint: .topLeading, endPoint: .bottomTrailing)
                Rectangle().strokeBorder(.yellow.opacity(0.55), lineWidth: 0.8).padding(7)
                VStack(spacing: 13) {
                    Image(systemName: "moon.stars").font(.title2)
                    Text(title).font(.system(size: 14, design: .serif))
                    Text("宮沢賢治").font(.caption2)
                }.foregroundStyle(.white)
            }
            .frame(width: 110, height: 156)
            .scaleEffect(x: sin(radians), y: 1, anchor: .leading)
            .offset(x: max(0, spine - 0.35))
        }.frame(width: spine + cover, height: 156, alignment: .leading)
    }
    @MainActor private var spineFace: some View {
        ZStack {
            LinearGradient(colors: [.black, .teal, .black.opacity(0.88)], startPoint: .leading, endPoint: .trailing)
            ProbeVertical(text: title, size: 11.5, ink: .white).frame(width: 24, height: 118)
        }.frame(width: 34, height: 156)
    }
}

struct ProbeShelf: View {
    private let names = ["檸檬", "春と修羅", "こころ", "銀河鉄道の夜"]
    @State private var raised: Int?
    @State private var tilt: Double = 0
    @State private var position: CGFloat = 0
    @State private var result = "点书脊或按住挑书"
    @State private var menu = false
    @State private var active = 3
    @State private var flight = 0.0
    @State private var takeoff: Task<Void, Never>?
    private func draw(_ index: Int) {
        takeoff?.cancel()
        active = index
        flight = 0
        takeoff = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(16))
            guard !Task.isCancelled else { return }
            withAnimation(.easeOut(duration: 0.092)) { flight = 0.2 }
            try? await Task.sleep(for: .milliseconds(92))
            guard !Task.isCancelled else { return }
            withAnimation(.easeIn(duration: 0.138)) { flight = 0.8 }
            try? await Task.sleep(for: .milliseconds(138))
            guard !Task.isCancelled else { return }
            withAnimation(.easeOut(duration: 0.230)) { flight = 1 }
        }
    }
    private func lift(_ i: Int) -> CGFloat {
        guard let raised else { return 0 }
        return 15 * cos(CGFloat(min(4, abs(i - raised))) * .pi / 8)
    }
    var body: some View {
        VStack {
            Text(result).accessibilityIdentifier("probe-result")
            GeometryReader { geo in
                let width = geo.size.width
                ZStack(alignment: .topLeading) {
                    ZStack(alignment: .bottomLeading) {
                        HStack(alignment: .bottom, spacing: 2) {
                            ForEach(0..<19, id: \.self) { i in
                                let h = 156 - CGFloat((i % 3) * 7)
                                ZStack {
                                    Color(hue: Double(i % 8) / 9, saturation: 0.4, brightness: 0.58)
                                    LinearGradient(colors: [.black.opacity(0.25), .white.opacity(0.12), .clear, .black.opacity(0.28)], startPoint: .leading, endPoint: .trailing)
                                    ProbeVertical(text: names[i % 4], size: 11.5, ink: .white)
                                        .frame(width: 22, height: 103)
                                }
                                .frame(width: 34, height: h)
                                .opacity(active == i ? 0 : 1)
                                .rotationEffect(.degrees(tilt), anchor: .bottom)
                                .offset(y: -lift(i))
                                .animation(.easeOut(duration: 0.16), value: raised)
                            }
                        }.offset(x: position)
                    }
                    .frame(width: width, height: 180, alignment: .bottomLeading)
                    .clipped().contentShape(Rectangle())
                    .gesture(ShelfRecognizerBridge(desk: active, position: position, size: CGSize(width: width, height: 180)) { lifted, delta, action in
                        raised = lifted
                        if delta != 0 {
                            position = min(0, max(min(0, width - 682), position + delta))
                            tilt = min(5, max(-5, -delta * 0.3))
                        }
                        if let action {
                            withAnimation(.easeOut(duration: 0.18)) { tilt = 0 }
                            result = action
                            if action.hasPrefix("menu") { menu = true }
                            if action.hasPrefix("draw"), let item = Int(action.split(separator: ":").last ?? "") {
                                draw(item)
                            }
                        }
                    })
                    .accessibilityElement(children: .ignore).accessibilityIdentifier("probe-shelf")
                    .accessibilityLabel("试选书架")
                    Rectangle().fill(.brown.gradient).frame(height: 8).offset(y: 180)
                    let progress = max(0, (flight - 0.2) / 0.8)
                    let turn = max(0, (progress - 0.75) * 4)
                    let origin = CGFloat(active * 36 + 17) + position
                    ProbeBinding(angle: turn * .pi / 2, title: names[active % 4])
                        .position(x: origin + (width / 2 - origin) * turn,
                                  y: 102 - 22 * min(1, flight * 5) + 224 * progress)
                        .allowsHitTesting(false)
                }
            }.frame(height: 392)
            Button("抽书转面") { draw(3) }.buttonStyle(.borderedProminent)
            Slider(value: $flight, in: 0...1).accessibilityLabel("转面进度")
        }
        .padding(.horizontal, 20)
        .confirmationDialog("管理书籍", isPresented: $menu) {
            Button("打开") { result = "打开" }
            Button("取消", role: .cancel) {}
        }
        .onDisappear { takeoff?.cancel() }
    }
}
#endif
