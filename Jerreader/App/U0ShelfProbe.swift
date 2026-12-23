#if DEBUG
import UIKit
import UIKit.UIGestureRecognizerSubclass
import SwiftUI

typealias ProbeShelfContact = ShelfContact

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
