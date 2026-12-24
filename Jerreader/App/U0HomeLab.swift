import SwiftUI
#if DEBUG
import CoreText

typealias ProbeVertical = VerticalText

private struct ProbeLens: View {
    var liveGlass = true
    @Environment(\.colorScheme) private var scheme
    @State private var chosen = 1
    var body: some View {
        HStack(spacing: 0) {
            ForEach(Array(["今天", "词句本", "练习", "翻译"].enumerated()), id: \.offset) { i, label in
                Button {
                    withAnimation(.interpolatingSpring(stiffness: 300, damping: 27)) { chosen = i }
                } label: {
                    Text(label).font(.system(size: 15, weight: chosen == i ? .semibold : .regular))
                        .foregroundStyle(scheme == .dark ? Color.white : Color(red: 0.102, green: 0.141, blue: 0.149))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }.buttonStyle(.plain).accessibilityAddTraits(chosen == i ? .isSelected : [])
            }
        }
        .background {
            GeometryReader { g in
                let width = g.size.width / 4
                Group {
                    if !liveGlass {
                        Capsule().fill(scheme == .dark ? Color(white: 0.30) : .white)
                    } else if #available(iOS 26, *), JerreaderGlass.isActive {
                        Color.clear.glassEffect(.regular.tint(.white.opacity(0.15)).interactive(), in: Capsule())
                    } else {
                        Capsule().fill(.regularMaterial).overlay(Capsule().stroke(.white.opacity(0.6)))
                    }
                }.frame(width: width).offset(x: width * CGFloat(chosen))
            }
        }
        .padding(4).background(.primary.opacity(0.12), in: Capsule())
        .padding(.horizontal, 20)
    }
}

struct U0HomeLab: View {
    /// A nil scene leaves the original light/dark reproduction intact.
    struct Comparison {
        let image: UIImage
        let dark: Bool
        let liveGlass: Bool
        let library: Bool
        let bookPosition: (CGPoint) -> Void
    }
    let comparison: Comparison?
    init(comparison: Comparison? = nil) {
        self.comparison = comparison
    }

    private var liveGlass: Bool { comparison?.liveGlass ?? true }

    static var requested: Bool { ProcessInfo.processInfo.arguments.contains("--jerreader-u0") }
    static let columns = ["「ちょっと待って！」", "東京駅で12分待つ。", "コーヒーとABCの本", "小さなバッグを持つ。"]
    @State private var selected = 0
    @State private var query = ""
    @FocusState private var focused: Bool
    @State private var dark = false
    @State private var reveal = ProbeIris()
    @State private var metrics = ""
    private var legacy: Bool { !JerreaderGlass.isActive }
    private let titles = ["书架", "学习", "设置"]
    private let symbols = ["books.vertical", "character.book.closed", "gearshape"]
    private var specimen: some View {
        VStack(spacing: 22) {
            ProbeLens(liveGlass: liveGlass)
            HStack(alignment: .top, spacing: 16) {
                HStack(spacing: 2) {
                    ForEach([CGFloat(10), CGFloat(11.5)], id: \.self) { size in
                        ProbeVertical(text: "銀河鉄道の夜", size: size, ink: .white)
                            .frame(width: 28, height: 110).padding(.top, 15)
                            .background(Color(red: 0.1, green: 0.31, blue: 0.28).gradient)
                            .overlay(alignment: .bottom) { Rectangle().fill(.yellow.opacity(0.6)).frame(height: 2).padding(.bottom, 12) }
                    }
                }
                HStack(alignment: .top, spacing: 0) {
                    ForEach(Array(Self.columns.reversed()), id: \.self) { text in
                        ProbeVertical(text: text, size: 17, ink: UIColor(red: 0.12, green: 0.20, blue: 0.18, alpha: 1))
                            .frame(width: 23, height: 182).padding(.vertical, 4)
                            .background(Color(red: 0.87, green: 0.91, blue: 0.82), in: RoundedRectangle(cornerRadius: 3))
                            .frame(width: 17 * 1.75)
                    }
                }
                .padding(18).background(Color(red: 0.99, green: 0.975, blue: 0.924), in: RoundedRectangle(cornerRadius: 5))
            }
            Text(comparison.map { $0.library ? "老图书馆" : "玻璃书店" } ?? (legacy ? "旧系统材质" : "系统玻璃")).font(.caption).accessibilityIdentifier("probe-glass").accessibilityValue(metrics)
            TextField("搜索", text: $query).focused($focused)
                .textFieldStyle(.roundedBorder).padding(.horizontal, 24)
            GeometryReader { g in
                Button { changeScene(g.frame(in: .global)) } label: {
                    ZStack {
                        RoundedRectangle(cornerRadius: 3).fill(bookColor.gradient)
                        Rectangle().strokeBorder(.yellow.opacity(0.65), lineWidth: 0.7).padding(5)
                        Image(systemName: dark ? "sun.max" : "moon.stars").foregroundStyle(.white)
                    }
                    .overlay(alignment: .leading) {
                        Rectangle().fill(.black.opacity(0.16)).frame(width: 4)
                    }
                }
                .buttonStyle(.plain).accessibilityLabel("切换主题")
                .shadow(color: .black.opacity(0.22), radius: 3, x: 1, y: 3)
                .onAppear {
                    let frame = g.frame(in: .global)
                    comparison?.bookPosition(CGPoint(x: frame.midX, y: frame.midY))
                }
            }.frame(width: 52, height: 72)
        }
    }
    private func changeScene(_ frame: CGRect) {
        guard let window = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first else { return }
        reveal.capture(window, point: CGPoint(x: frame.midX, y: frame.midY))
        dark.toggle()
        let inspection = ProcessInfo.processInfo.arguments.contains("--jerreader-u0-inspect")
        reveal.start(duration: inspection ? 4 : 0.88) { metrics = $0 }
    }
    private var bookColor: Color {
        if let comparison { return comparison.library ? .brown : .indigo }
        return dark ? .teal : .indigo
    }

    @ViewBuilder private var backdrop: some View {
        if let comparison {
            GeometryReader { geo in
                Image(uiImage: comparison.image)
                    .resizable().scaledToFill()
                    .frame(width: geo.size.width, height: geo.size.height)
                    .clipped()
                    .overlay(comparison.veil)
            }.ignoresSafeArea()
        } else {
            LinearGradient(colors: dark ? [Color(red: 0.10, green: 0.18, blue: 0.27), .black] : [
                Color(red: 0.96, green: 0.92, blue: 0.84), Color(red: 0.64, green: 0.83, blue: 0.76)
            ], startPoint: .topLeading, endPoint: .bottomTrailing).ignoresSafeArea()
        }
    }
    var body: some View {
        ZStack(alignment: .bottom) {
            TabView(selection: $selected) {
                ZStack { backdrop; specimen }.toolbar(.hidden, for: .tabBar).tag(0)
                ScrollView {
                    LazyVStack {
                        ForEach(0..<80, id: \.self) { n in
                            Text("练习 \(n)").frame(maxWidth: .infinity).frame(height: 56)
                                .background(.background.opacity(0.85), in: RoundedRectangle(cornerRadius: 10))
                        }
                    }.padding().padding(.bottom, 100)
                }.background { backdrop }.toolbar(.hidden, for: .tabBar).tag(1)
                ZStack { backdrop; ProbeShelf() }.toolbar(.hidden, for: .tabBar).tag(2)
            }
            .tabViewStyle(.tabBarOnly)
            if !focused {
                HStack(spacing: 0) {
                    ForEach(titles.indices, id: \.self) { i in
                        Button { selected = i } label: {
                            VStack(spacing: 3) {
                                Image(systemName: symbols[i]).font(.system(size: 21))
                                Text(titles[i]).font(.system(size: 11))
                            }.frame(maxWidth: .infinity, minHeight: 50)
                                .background(selected == i ? Color.primary.opacity(0.12) : .clear, in: Capsule())
                        }
                        .accessibilityLabel(titles[i])
                        .accessibilityValue("标签页，第 \(i + 1) 项，共 3 项")
                        .accessibilityIdentifier("probe-tab-\(i)")
                        .accessibilityAddTraits(selected == i ? .isSelected : [])
                        .accessibilityShowsLargeContentViewer { Label(titles[i], systemImage: symbols[i]) }
                    }
                }
                .foregroundStyle(.primary).padding(6).frame(width: 272, height: 62)
                .background {
                    if liveGlass {
                        Capsule().fill(.regularMaterial)
                    } else {
                        Capsule().fill(comparison?.dark == true ? Color(white: 0.18) : Color(white: 0.94))
                    }
                }
                .padding(.bottom, 12)
            }
        }
        .onDisappear { reveal.stop() }
        .preferredColorScheme((comparison?.dark ?? dark) ? .dark : .light)
        .toolbar { ToolbarItemGroup(placement: .keyboard) { Spacer(); Button("完成") { focused = false } } }
    }
}

// The two pre-decoded scenes use the same cover crop and veils as the demo.
// This comparison never changes the system color scheme mid-transition.
private extension U0HomeLab.Comparison {
    var veil: LinearGradient {
        func tint(_ r: Double, _ g: Double, _ b: Double, _ alpha: Double) -> Color {
            Color(red: r / 255, green: g / 255, blue: b / 255, opacity: alpha)
        }
        let stops: [Color]
        switch (library, dark) {
        case (false, false): stops = [tint(247,250,250,0.42), tint(243,248,247,0.52)]
        case (false, true): stops = [tint(13,19,21,0.46), tint(13,19,21,0.56)]
        case (true, false): stops = [tint(249,238,216,0.50), tint(246,232,206,0.62)]
        case (true, true): stops = [tint(26,15,8,0.36), tint(22,12,6,0.52)]
        }
        return LinearGradient(colors: stops, startPoint: .top, endPoint: .bottom)
    }
}

typealias ProbeIris = StoreIris
#endif

/// Capture the compositor result once. The live scene and its glass stay below
/// this image. A single cached quarter-circle is mirrored around the tap.
/// The renderer only transforms layers, with no per-frame path rasterization.
@MainActor
final class StoreIris: NSObject {
    var observeFrame: ((TimeInterval, TimeInterval, CGFloat?) -> Void)?
    private let snapshot = UIImageView()
    private let iris = CALayer()
    private let disk = CALayer()
    private let bands = [CALayer(), CALayer(), CALayer(), CALayer()]
    private var quarter: CGImage?
    private var reach: CGFloat = 0
    private var scale: CGFloat = 0
    private var center: CGPoint = .zero
    private var finish: Task<Void, Never>?
    private var display: CADisplayLink?
    private var times: [TimeInterval] = []

    func capture(_ window: UIWindow, point: CGPoint) {
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        stop()
        center = point
        snapshot.image = image
        snapshot.frame = window.bounds
        snapshot.isUserInteractionEnabled = false
        snapshot.accessibilityElementsHidden = true
        let r = ceil(hypot(max(point.x, snapshot.bounds.width - point.x),
                           max(point.y, snapshot.bounds.height - point.y))) + 1
        let pixelScale = window.screen.scale
        if reach != r || scale != pixelScale {
            let format = UIGraphicsImageRendererFormat()
            format.scale = pixelScale
            let renderer = UIGraphicsImageRenderer(size: CGSize(width: r, height: r), format: format)
            quarter = renderer.image { ctx in
                ctx.cgContext.setFillColor(UIColor.black.cgColor)
                ctx.cgContext.fill(CGRect(x: 0, y: 0, width: r, height: r))
                ctx.cgContext.setBlendMode(.clear)
                ctx.cgContext.fillEllipse(in: CGRect(x: -r, y: -r, width: 2 * r, height: 2 * r))
            }.cgImage
            reach = r
            scale = pixelScale
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        iris.frame = snapshot.bounds
        iris.masksToBounds = true
        disk.sublayers = nil
        disk.bounds = CGRect(x: -r, y: -r, width: 2 * r, height: 2 * r)
        disk.position = center
        disk.setAffineTransform(CGAffineTransform(scaleX: 20 / r, y: 20 / r))
        for x in [-1.0, 1.0] {
            for y in [-1.0, 1.0] {
                let corner = CALayer()
                corner.contents = quarter
                corner.bounds = CGRect(x: 0, y: 0, width: r, height: r)
                corner.position = CGPoint(x: x * r / 2, y: y * r / 2)
                corner.setAffineTransform(CGAffineTransform(scaleX: x, y: y))
                disk.addSublayer(corner)
            }
        }
        iris.addSublayer(disk)
        for (i, band) in bands.enumerated() {
            band.backgroundColor = UIColor.black.cgColor
            band.bounds = CGRect(x: 0, y: 0, width: r * 2, height: r * 2)
            band.position = bandPosition(i, radius: 20)
            iris.addSublayer(band)
        }
        snapshot.alpha = 1
        snapshot.layer.mask = iris
        window.addSubview(snapshot)
        CATransaction.commit()
    }

    private func bandPosition(_ i: Int, radius: CGFloat) -> CGPoint {
        let offset = reach + radius - 0.5 / scale
        return CGPoint(x: center.x + [offset, -offset, 0, 0][i], y: center.y + [0, 0, offset, -offset][i])
    }

    func fade(milliseconds: Int) {
        snapshot.layer.mask = nil
        finish = Task { @MainActor in
            await Task.yield()
            guard !Task.isCancelled else { return }
            UIView.animate(withDuration: Double(milliseconds) / 1000) { self.snapshot.alpha = 0 }
            try? await Task.sleep(for: .milliseconds(milliseconds + 10))
            if !Task.isCancelled { stop() }
        }
    }

    func start(duration: TimeInterval, report: (@MainActor (String) -> Void)? = nil) {
        finish = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(32))
            guard !Task.isCancelled else { return }
            if report != nil {
                let clock = CADisplayLink(target: self, selector: #selector(tick(_:)))
                display = clock
                times.removeAll(keepingCapacity: true)
                clock.add(to: .main, forMode: .common)
            }
            CATransaction.begin()
            CATransaction.setAnimationDuration(duration)
            CATransaction.setAnimationTimingFunction(CAMediaTimingFunction(controlPoints: 0.42, 0.04, 0.22, 1))
            for (i, band) in bands.enumerated() { band.position = bandPosition(i, radius: reach) }
            disk.setAffineTransform(.identity)
            CATransaction.commit()
            try? await Task.sleep(for: .seconds(duration + 0.045))
            guard !Task.isCancelled else { return }
            let spans = zip(times, times.dropFirst()).map { ($1 - $0) * 1000 }
            let metrics = "duration=\(duration) frames=\(spans.count) maxMs=\(spans.max() ?? 0) above33=\(spans.filter { $0 > 33 }.count)"
            report?(metrics)
            stop()
        }
    }

    @objc private func tick(_ sender: CADisplayLink) {
        times.append(sender.timestamp)
        observeFrame?(sender.timestamp, CACurrentMediaTime(), disk.presentation()?.affineTransform().a)
    }

    func stop() {
        finish?.cancel()
        finish = nil
        display?.invalidate()
        display = nil
        snapshot.layer.removeAllAnimations()
        snapshot.removeFromSuperview()
        snapshot.image = nil
        disk.removeAllAnimations()
        for band in bands { band.removeAllAnimations() }
        iris.removeAllAnimations()
    }
}

/// One reveal per window, shared by the shop window and the theme page.
@MainActor
final class StoreThemeChange {
    private let iris = StoreIris()
    private var change: Task<Void, Never>?
    private var accents: CALayer?

    func select(_ choice: JerreaderThemeColorChoice, from anchor: UIView?, dark: Bool, textured: Bool,
                reduced: Bool, nativeChange: Bool, apply: @escaping () -> Void) {
        change?.cancel()
        accents?.removeFromSuperlayer()
        accents = nil
        guard let anchor, let window = anchor.window else { iris.stop(); apply(); return }
        let center = anchor.convert(CGPoint(x: anchor.bounds.midX, y: anchor.bounds.midY), to: window)
        let palette = StoreTheme.resolve(choice.rawValue).palette(dark: dark)
        change = Task { @MainActor [weak self, weak window] in
            guard let self, let window else { return }
            if textured && palette.theme != .native {
                await StoreImages.shared.warm(palette, dark: dark, bounds: window.bounds.size, scale: window.screen.scale)
            }
            guard !Task.isCancelled else { return }
            // Capture before removing the previous mask, including an interrupted reveal.
            iris.capture(window, point: center)
            apply()
            if reduced || nativeChange { iris.fade(milliseconds: nativeChange ? 200 : 180); return }
            iris.start(duration: 0.88)
            do {
                try await Task.sleep(for: .milliseconds(880))
                guard textured else { return }
                accent(in: window, theme: palette.theme, point: center)
                try await Task.sleep(for: .milliseconds(palette.theme == .wisteria ? 4300 : 2000))
                accents?.removeFromSuperlayer()
                accents = nil
            } catch {}
        }
    }

    private func accent(in window: UIWindow, theme: StoreTheme, point: CGPoint) {
        let parent = CALayer()
        parent.frame = window.bounds
        parent.masksToBounds = true
        window.layer.addSublayer(parent)
        accents = parent
        let width = parent.bounds.width, height = parent.bounds.height
        let petals = theme == .wisteria
        let lamp = theme == .library
        for i in 0..<(petals ? 11 : 1) {
            let layer = CAGradientLayer()
            let color = (petals ? UIColor(red: 0.87, green: 0.76, blue: 1, alpha: 1) :
                         lamp ? UIColor(red: 1, green: 0.82, blue: 0.38, alpha: 1) : .white)
            layer.colors = [color.withAlphaComponent(0).cgColor, color.withAlphaComponent(petals ? 0.85 : 0.3).cgColor,
                            color.withAlphaComponent(0).cgColor]
            layer.startPoint = CGPoint(x: 0, y: 0.5)
            layer.endPoint = CGPoint(x: 1, y: 0.5)
            layer.bounds.size = petals ? CGSize(width: 9, height: 17) :
                CGSize(width: lamp ? width * 0.74 : width * 0.37, height: lamp ? width * 0.74 : height * 1.6)
            if lamp {
                layer.type = .radial
                layer.startPoint = CGPoint(x: 0.5, y: 0.5)
                layer.endPoint = CGPoint(x: 1, y: 1)
                layer.colors = [color.withAlphaComponent(0.38).cgColor, color.withAlphaComponent(0).cgColor]
            }
            layer.cornerRadius = petals ? 5 : 0
            layer.opacity = 0
            parent.addSublayer(layer)
            let x = width * CGFloat((i * 7) % 11 + 1) / 12
            let move = CABasicAnimation(keyPath: "position")
            move.fromValue = lamp ? point : (petals ? CGPoint(x: x, y: -20) : CGPoint(x: -width / 2, y: height / 2))
            move.toValue = lamp ? point : (petals ? CGPoint(x: x + 53, y: height * 0.77) : CGPoint(x: width * 1.5, y: height / 2))
            let turn = CABasicAnimation(keyPath: "transform.rotation")
            turn.fromValue = theme == .concrete ? 0.6 : 0.22
            turn.toValue = petals ? 6.2 : turn.fromValue
            let fade = CAKeyframeAnimation(keyPath: "opacity")
            fade.values = [0, 1, 0.82, 0]
            let group = CAAnimationGroup()
            group.duration = petals ? 3.1 : 2
            for part in [move as CAAnimation, turn, fade] { part.duration = group.duration }
            group.beginTime = CACurrentMediaTime() + Double(i) * 0.11
            group.animations = [move, turn, fade]
            layer.add(group, forKey: "arrive")
        }
    }
}

extension EnvironmentValues {
    @Entry var storeThemeChange: StoreThemeChange? = nil
}

private struct StoreTapSource: UIViewRepresentable {
    let anchor: UIView
    func makeUIView(context: Context) -> UIView { anchor }
    func updateUIView(_ view: UIView, context: Context) {}
}

struct StoreThemeButton<Label: View>: View {
    let choice: JerreaderThemeColorChoice
    let isSelected: Bool
    let apply: () -> Void
    @ViewBuilder let label: () -> Label
    @Environment(\.storeThemeChange) private var change
    @Environment(\.storeReducedMotion) private var reduced
    @State private var anchor = UIView()
    private var appearance = StoreAppearance()

    init(choice: JerreaderThemeColorChoice, isSelected: Bool, apply: @escaping () -> Void,
         @ViewBuilder label: @escaping () -> Label) {
        self.choice = choice
        self.isSelected = isSelected
        self.apply = apply
        self.label = label
    }

    var body: some View {
        Button {
            guard !isSelected else { return }
            guard let change else { apply(); return }
            // Into or out of 原生 is a plain fade (reduced already covers leaving it).
            change.select(choice, from: anchor, dark: appearance.dark, textured: appearance.artworkAllowed,
                          reduced: reduced, nativeChange: appearance.plain || choice.storefront == .native, apply: apply)
        } label: {
            label().background(StoreTapSource(anchor: anchor).allowsHitTesting(false))
        }
    }
}
