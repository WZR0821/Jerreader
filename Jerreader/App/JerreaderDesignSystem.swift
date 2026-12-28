import SwiftUI
import UIKit

// Jerreader 2.0「纸墨」design system. The values come from
// docs/DESIGN_2.0.md, and Android keeps the same ones in
// shared/src/commonMain/kotlin/com/jerreader/shared/ui/JerreaderDesignSystem.kt.

// MARK: - Colours beyond the accent

extension UIColor {
    /// `0xRRGGBB`.
    convenience init(jerreaderHex hex: UInt32, alpha: CGFloat = 1) {
        self.init(
            red: CGFloat((hex >> 16) & 0xFF) / 255,
            green: CGFloat((hex >> 8) & 0xFF) / 255,
            blue: CGFloat(hex & 0xFF) / 255,
            alpha: alpha
        )
    }
}

extension JerreaderTheme {
    /// A colour that follows light and dark mode.
    static func dynamic(light: UInt32, dark: UInt32) -> Color {
        Color(uiColor: UIColor { traits in
            UIColor(jerreaderHex: traits.userInterfaceStyle == .dark ? dark : light)
        })
    }

    /// 朱: due reviews, reminders.
    static var vermilion: Color { color(\.danger) }
    /// 金: streaks and achievements.
    static var gold: Color { color(\.gold) }
    /// 青: mastered, done.
    static var jade: Color { color(\.success) }
    /// 墨: the dark end of the hero gradient.
    static let ink = dynamic(light: 0x1B2433, dark: 0x0B0E13)
    /// The tint of light-mode shadows: ink rather than pure black.
    static let shadowTint = Color(uiColor: UIColor(jerreaderHex: 0x1B2433))
}

// MARK: - Spacing, radii, elevation

enum JerreaderSpacing {
    static let xxs: CGFloat = 4
    static let xs: CGFloat = 8
    static let sm: CGFloat = 12
    static let md: CGFloat = 16
    static let lg: CGFloat = 20
    static let xl: CGFloat = 24
    static let xxl: CGFloat = 32
}

enum JerreaderElevation: Sendable {
    /// e1: cards.
    case card
    /// e2: hero cards and book covers.
    case raised
    /// e3: floating controls.
    case floating

    var opacity: Double {
        switch self {
        case .card: return 0.06
        case .raised: return 0.12
        case .floating: return 0.18
        }
    }

    var radius: CGFloat {
        switch self {
        case .card: return 8
        case .raised: return 16
        case .floating: return 24
        }
    }

    var y: CGFloat {
        switch self {
        case .card: return 4
        case .raised: return 8
        case .floating: return 12
        }
    }
}

/// A soft ink shadow in light mode; in dark mode no shadow but a 1pt
/// white 6% edge, which reads better on dark surfaces.
private struct JerreaderElevationModifier: ViewModifier {
    @Environment(\.colorScheme) private var colorScheme

    let level: JerreaderElevation
    let cornerRadius: CGFloat
    let tint: Color?

    func body(content: Content) -> some View {
        let dark = colorScheme == .dark
        content
            .shadow(
                color: dark ? .clear : (tint ?? JerreaderTheme.shadowTint).opacity(level.opacity),
                radius: dark ? 0 : level.radius,
                y: dark ? 0 : level.y
            )
            .overlay {
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(Color.white.opacity(dark ? 0.06 : 0), lineWidth: 1)
                    .allowsHitTesting(false)
            }
    }
}

// MARK: - Motion

extension JerreaderMotion {
    static let press = Animation.spring(duration: 0.16, bounce: 0)
    static let release = Animation.spring(duration: 0.30, bounce: 0.25)
    static let selection = Animation.snappy(duration: 0.24, extraBounce: 0.08)
    static let hero = Animation.spring(duration: 0.42, bounce: 0.16)
    /// Reader bars: frequent, so short and without bounce.
    static let chrome = Animation.easeOut(duration: 0.20)
    /// What every animation becomes with Reduce Motion on.
    static let reduced = Animation.easeInOut(duration: 0.18)

    static func choose(_ animation: Animation, reduceMotion: Bool) -> Animation {
        reduceMotion ? reduced : animation
    }

    /// The delay of the `order`th item of a staggered first appearance.
    static func revealDelay(_ order: Int) -> Double {
        min(Double(max(order, 0)) * 0.04, 0.3)
    }
}

/// A one-off bounce of an icon, for a bookmark or star that was just set.
/// The app's icons are drawn images rather than SF Symbols, so this scales
/// the view instead of using a symbol effect.
private struct JerreaderBounceModifier<Trigger: Equatable & Sendable>: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let trigger: Trigger

    func body(content: Content) -> some View {
        if reduceMotion {
            content
        } else {
            content.keyframeAnimator(initialValue: 1.0, trigger: trigger) { view, scale in
                view.scaleEffect(scale)
            } keyframes: { _ in
                KeyframeTrack(\.self) {
                    CubicKeyframe(1.22, duration: 0.12)
                    CubicKeyframe(0.96, duration: 0.12)
                    SpringKeyframe(1.0, duration: 0.18, spring: .snappy)
                }
            }
        }
    }
}

extension View {
    func jerreaderElevation(
        _ level: JerreaderElevation,
        cornerRadius: CGFloat = JerreaderRadius.card,
        tint: Color? = nil
    ) -> some View {
        modifier(JerreaderElevationModifier(level: level, cornerRadius: cornerRadius, tint: tint))
    }

    func jerreaderBounce<Trigger: Equatable & Sendable>(trigger: Trigger) -> some View {
        modifier(JerreaderBounceModifier(trigger: trigger))
    }

    /// Sets an accessibility identifier only when there is one, so an
    /// identifier set further in is not replaced by an empty one.
    @ViewBuilder
    func jerreaderIdentifier(_ identifier: String?) -> some View {
        if let identifier, !identifier.isEmpty {
            accessibilityIdentifier(identifier)
        } else {
            self
        }
    }
}

// MARK: - Small pieces

/// A monochrome symbol on a small material tile.
struct JerreaderIconTile: View {
    let systemImage: String
    var tint: Color = JerreaderTheme.accent
    var size: CGFloat = 36

    var body: some View {
        JerreaderSymbol(name: systemImage, size: size * 0.5)
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(StorePanel(kind: .tile))
            .accessibilityHidden(true)
    }
}

/// The small accent label above a title, such as 继续阅读.
struct JerreaderEyebrow: View {
    let text: String
    var tint: Color = JerreaderTheme.accent

    var body: some View {
        Text(text)
            .font(.caption.weight(.semibold))
            .tracking(0.6)
            .foregroundStyle(tint)
    }
}

/// A large rounded number that rolls when it changes, with an icon and a label.
struct JerreaderStatValue: View {
    let value: Int
    var unit: String?
    let label: String
    var systemImage: String?
    var tint: Color = JerreaderTheme.accent
    /// Text colour of the number; white on a hero card.
    var foreground: Color = JerreaderTheme.text
    var secondary: Color = JerreaderTheme.secondaryText
    var size: CGFloat = 22

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .firstTextBaseline, spacing: 3) {
                if let systemImage {
                    JerreaderSymbol(name: systemImage, size: size * 0.62)
                        .foregroundStyle(tint)
                        .alignmentGuide(.firstTextBaseline) { $0[VerticalAlignment.bottom] - 2 }
                }
                Text(value, format: .number)
                    .font(.system(size: size, weight: .bold, design: .rounded))
                    .monospacedDigit()
                    .foregroundStyle(foreground)
                    .contentTransition(.numericText(value: Double(value)))
                    .animation(JerreaderMotion.stateChange, value: value)
                if let unit {
                    Text(unit)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(secondary)
                }
            }
            Text(label)
                .font(.caption)
                .foregroundStyle(secondary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .accessibilityElement(children: .combine)
    }
}

/// A capsule progress bar that grows from zero to its value.
struct JerreaderProgressBar: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shown: Double = 0

    let progress: Double
    var tint: Color = JerreaderTheme.accent
    var track: Color?
    var height: CGFloat = 4

    private var target: Double { min(max(progress.isFinite ? progress : 0, 0), 1) }

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Capsule().fill(track ?? tint.opacity(0.14))
                Capsule()
                    .fill(tint)
                    .frame(width: max(proxy.size.width * shown, shown > 0 ? height : 0))
            }
        }
        .frame(height: height)
        .onAppear { grow(to: target) }
        .onChange(of: target) { _, value in grow(to: value) }
        .accessibilityHidden(true)
    }

    private func grow(to value: Double) {
        withAnimation(JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion)) {
            shown = value
        }
    }
}

/// A ring that grows from zero to its value.
struct JerreaderProgressRing: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shown: Double = 0

    let progress: Double
    var tint: Color = JerreaderTheme.accent
    var track: Color?
    var lineWidth: CGFloat = 6

    private var target: Double { min(max(progress.isFinite ? progress : 0, 0), 1) }

    var body: some View {
        ZStack {
            Circle()
                .stroke(track ?? tint.opacity(0.16), lineWidth: lineWidth)
            Circle()
                .trim(from: 0, to: shown)
                .stroke(tint, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                .rotationEffect(.degrees(-90))
        }
        .padding(lineWidth / 2)
        .onAppear { grow(to: target) }
        .onChange(of: target) { _, value in grow(to: value) }
        .accessibilityHidden(true)
    }

    private func grow(to value: Double) {
        withAnimation(JerreaderMotion.choose(JerreaderMotion.hero, reduceMotion: reduceMotion)) {
            shown = value
        }
    }
}

// MARK: - Segmented picker

/// Reject vertical pans before they begin, so a settings list can scroll
/// even when a finger starts inside a segment. Ordinary taps go to Button.
private struct SegmentPan: UIGestureRecognizerRepresentable {
    let changed: (CGFloat?) -> Void
    let commit: (CGFloat) -> Void

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard let pan = gestureRecognizer as? UIPanGestureRecognizer else { return false }
            let velocity = pan.velocity(in: pan.view)
            return abs(velocity.x) > abs(velocity.y)
        }
    }

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UIPanGestureRecognizer {
        let pan = UIPanGestureRecognizer()
        pan.maximumNumberOfTouches = 1
        pan.delegate = context.coordinator
        return pan
    }

    func handleUIGestureRecognizerAction(_ pan: UIPanGestureRecognizer, context: Context) {
        switch pan.state {
        case .began, .changed: changed(context.converter.localLocation.x)
        case .ended:
            changed(nil)
            let delta = pan.translation(in: pan.view)
            if abs(delta.x) > abs(delta.y) { commit(context.converter.localLocation.x) }
        case .cancelled, .failed: changed(nil)
        default: break
        }
    }
}

/// A single native target for a segment inside a page that is still loading.
/// Keep control tracking and the parent's pan recognizer in UIKit. A pan
/// cancels the press, and a normal release sends just one primary action.
private struct SegmentControl: UIViewRepresentable {
    let title: String
    let selected: Bool
    let choose: () -> Void

    final class Control: UIButton {
        var choose: (() -> Void)?
        @objc func didChooseSegment() { choose?() }
    }

    func makeUIView(context: Context) -> Control {
        let button = Control(frame: .zero)
        button.isAccessibilityElement = true
        button.addTarget(button, action: #selector(Control.didChooseSegment), for: .primaryActionTriggered)
        return button
    }

    func updateUIView(_ button: Control, context: Context) {
        button.accessibilityLabel = title
        button.isSelected = selected
        button.isEnabled = context.environment.isEnabled
        button.choose = choose
    }
}

/// A glass lens sliding behind the native, individually labelled buttons.
struct JerreaderPillPicker<Value: Hashable>: View {
    struct Option: Identifiable {
        let value: Value
        let title: String
        var systemImage: String?
        var identifier: String?

        var id: Value { value }
    }

    enum Layout {
        /// Icon beside the title, one row.
        case inline
        /// Icon above the title, as on the learning tabs.
        case stacked
    }

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var dragX: CGFloat?
    var appearance = StoreAppearance()

    let options: [Option]
    @Binding var selection: Value
    var layout: Layout = .inline
    var minHeight: CGFloat = 36
    var glassTrack = false
    var surface = JerreaderSurfacePolicy()
    var tracksTapsWithControl = false

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 0) {
                ForEach(options) { option in optionButton(option) }
            }
            .background {
                GeometryReader { geo in
                    let width = geo.size.width / CGFloat(max(1, options.count))
                    let index = options.firstIndex { $0.value == selection } ?? 0
                    let x = min(max(0, (dragX ?? 0) - width / 2), max(0, geo.size.width - width))
                    StoreLens()
                        .frame(width: width)
                        .scaleEffect(x: dragX == nil || reduceMotion ? 1 : 1.04,
                                     y: dragX == nil || reduceMotion ? 1 : 0.98)
                        .offset(x: dragX == nil ? width * CGFloat(index) : x)
                        .animation(reduceMotion || dragX != nil ? nil :
                            .interpolatingSpring(stiffness: StoreMotion.lensStiffness, damping: StoreMotion.lensDamping),
                                   value: selection)
                }
            }
            .onGeometryChange(for: CGFloat.self, of: { $0.size.width }) { trackWidth = $0 }
            .gesture(SegmentPan(changed: { dragX = $0 }, commit: { x in
                guard !options.isEmpty, trackWidth > 0 else { return }
                let index = Int(x / trackWidth * CGFloat(options.count))
                selection = options[min(max(0, index), options.count - 1)].value
            }))
            .onDisappear { dragX = nil }
            .padding(4)
            .background {
                let shape = RoundedRectangle(cornerRadius: appearance.palette.radii.segmentBar)
                if surface.solid { shape.fill(JerreaderTheme.mutedSurface) }
                else if #available(iOS 26, *), JerreaderGlass.isActive { Color.clear.glassEffect(.regular, in: shape) }
                else { shape.fill(.regularMaterial) }
            }

            Picker("切换栏目", selection: $selection) {
                ForEach(options) { option in Text(option.title).tag(option.value) }
            }
            .pickerStyle(.menu)
            .frame(minHeight: 44)
        }
        .sensoryFeedback(.selection, trigger: selection)
    }

    @State private var trackWidth: CGFloat = 0

    private var previewed: Value {
        guard let dragX, trackWidth > 0, !options.isEmpty else { return selection }
        let i = Int(dragX / trackWidth * CGFloat(options.count))
        return options[min(max(0, i), options.count - 1)].value
    }

    @ViewBuilder
    private func optionButton(_ option: Option) -> some View {
        let selected = option.value == selection
        let face = label(for: option, selected: previewed == option.value)
            .foregroundStyle(dragX != nil && previewed == option.value ? JerreaderTheme.accent : JerreaderTheme.text)
            .frame(maxWidth: .infinity, minHeight: minHeight)
            .contentShape(Rectangle())
        if tracksTapsWithControl {
            face.allowsHitTesting(false).accessibilityHidden(true)
                .overlay {
                    SegmentControl(title: option.title, selected: selected) {
                        if selection != option.value { selection = option.value }
                    }
                    .jerreaderIdentifier(option.identifier)
                }
        } else {
            Button {
                if !selected { selection = option.value }
            } label: { face }
            .buttonStyle(.plain)
            .jerreaderIdentifier(option.identifier)
            .accessibilityAddTraits(selected ? .isSelected : [])
        }
    }

    @ViewBuilder
    private func label(for option: Option, selected: Bool) -> some View {
        switch layout {
        case .inline:
            HStack(spacing: 6) {
                if let icon = option.systemImage {
                    JerreaderSymbol(name: icon, size: 15)
                        .foregroundStyle(selected ? JerreaderTheme.accent : JerreaderTheme.text)
                        .jerreaderBounce(trigger: selected)
                }
                Text(option.title)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
        case .stacked:
            VStack(spacing: 3) {
                if let icon = option.systemImage {
                    JerreaderSymbol(name: icon, size: 17)
                        .foregroundStyle(selected ? JerreaderTheme.accent : JerreaderTheme.text)
                        .jerreaderBounce(trigger: selected)
                }
                Text(option.title)
                    .font(.caption.weight(.semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
            }
            .padding(.vertical, 4)
        }
    }
}

// MARK: - Buttons

/// The primary action uses the label colour paired with its material.
struct JerreaderPrimaryButtonStyle: ButtonStyle {
    var appearance = StoreAppearance()
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var height: CGFloat = 50
    var fullWidth = true

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .foregroundStyle(appearance.palette.buttonText.storeColor)
            .lineLimit(1)
            .frame(maxWidth: fullWidth ? .infinity : nil, minHeight: height)
            .padding(.horizontal, 20)
            .background(StoreButtonFill())
            .opacity(isEnabled ? 1 : 0.45)
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
    }
}

/// A quieter action on the secondary panel.
struct JerreaderTintedButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var height: CGFloat = 44
    var fullWidth = false
    var tint: Color = JerreaderTheme.text

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(tint)
            .lineLimit(1)
            .frame(maxWidth: fullWidth ? .infinity : nil, minHeight: height)
            .padding(.horizontal, 18)
            .background(StorePanel(kind: .secondary))
            .opacity(isEnabled ? 1 : 0.45)
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
    }
}

// MARK: - Hero card

struct JerreaderHeroBackground: View {
    var cornerRadius: CGFloat = JerreaderRadius.hero

    var body: some View {
        StorePanel(kind: .hero, raised: true, radius: cornerRadius == JerreaderRadius.hero ? nil : cornerRadius)
    }
}

// MARK: - Book covers

/// Spine shade, gloss, a rounded edge and a two-layer shadow on a cover.
private struct JerreaderBookCoverModifier: ViewModifier {
    @Environment(\.colorScheme) private var colorScheme

    let cornerRadius: CGFloat
    let elevated: Bool

    func body(content: Content) -> some View {
        let dark = colorScheme == .dark
        content
            .overlay(alignment: .leading) {
                GeometryReader { proxy in
                    HStack(spacing: 0) {
                        LinearGradient(
                            colors: [Color.black.opacity(0.22), Color.black.opacity(0)],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                        .frame(width: max(proxy.size.width * 0.08, 2))
                        Rectangle()
                            .fill(Color.white.opacity(0.12))
                            .frame(width: 1)
                        Spacer(minLength: 0)
                    }
                }
                .allowsHitTesting(false)
            }
            .overlay {
                LinearGradient(
                    colors: [Color.white.opacity(0.10), Color.white.opacity(0)],
                    startPoint: .topLeading,
                    endPoint: .center
                )
                .allowsHitTesting(false)
            }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(Color.white.opacity(dark ? 0.06 : 0), lineWidth: 1)
                    .allowsHitTesting(false)
            }
            .shadow(color: dark || !elevated ? .clear : Color.black.opacity(0.18), radius: 2, y: 1)
            .shadow(
                color: dark || !elevated ? .clear : JerreaderTheme.shadowTint.opacity(JerreaderElevation.raised.opacity),
                radius: JerreaderElevation.raised.radius,
                y: JerreaderElevation.raised.y
            )
    }
}

extension View {
    func jerreaderBookCover(cornerRadius: CGFloat = JerreaderRadius.cover, elevated: Bool = true) -> some View {
        modifier(JerreaderBookCoverModifier(cornerRadius: cornerRadius, elevated: elevated))
    }
}

/// The cover of a book that has none: one of eight ink-wash colour pairs,
/// chosen by the title, with the title and author set on it.
struct JerreaderGeneratedCover: View {
    static let palettes: [(top: UInt32, bottom: UInt32)] = [
        (0x2C4A73, 0x172A45), // 藍
        (0x8C3B4A, 0x4E1F2B), // 臙脂
        (0x2F5D4E, 0x18352C), // 松葉
        (0xB45E3A, 0x6E3420), // 柿
        (0x4B5563, 0x262C35), // 鈍色
        (0x6A5A9E, 0x3A2F5E), // 藤
        (0xA5793A, 0x5E4320), // 黄土
        (0x4E8A86, 0x284B49), // 青磁
    ]

    /// Stable across launches and platforms: `h = h * 31 + byte` over the
    /// UTF-8 bytes, wrapping at 32 bits.
    static func paletteIndex(for title: String) -> Int {
        var hash: UInt32 = 0
        for byte in title.utf8 {
            hash = hash &* 31 &+ UInt32(byte)
        }
        return Int(hash % UInt32(palettes.count))
    }

    let title: String
    var author: String?
    /// Smaller type for grid-sized covers.
    var compact = false
    var showsText = true

    var body: some View {
        let pair = Self.palettes[Self.paletteIndex(for: title)]
        ZStack {
            LinearGradient(
                colors: [Color(uiColor: UIColor(jerreaderHex: pair.top)), Color(uiColor: UIColor(jerreaderHex: pair.bottom))],
                startPoint: .top,
                endPoint: .bottom
            )
            if showsText { lettering }
        }
        .accessibilityHidden(true)
    }

    private var lettering: some View {
        VStack(spacing: compact ? 6 : 10) {
            Spacer(minLength: 0)
            Text(title)
                .font(.system(size: compact ? 14 : 19, weight: .bold))
                .foregroundStyle(Color.white)
                .multilineTextAlignment(.center)
                .lineLimit(4)
                .minimumScaleFactor(0.7)
            Rectangle()
                .fill(Color.white.opacity(0.5))
                .frame(width: compact ? 22 : 30, height: 1)
            if let author, !author.isEmpty {
                Text(author)
                    .font(.system(size: compact ? 10 : 12, weight: .medium))
                    .foregroundStyle(Color.white.opacity(0.75))
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(compact ? 10 : 16)
    }
}

// MARK: - Liquid Glass (2.8.0)

/// iOS 26 Liquid Glass. The rule (docs/SPEC_2.8.0.md): paper for content,
/// glass for the controls that float above it. Every iOS 26 check lives in
/// this section; the rest of the app asks these helpers. On iOS 18, when built
/// with an SDK older than iOS 26, or with `UIDesignRequiresCompatibility` set,
/// everything draws as it did before 2.8.0.
enum JerreaderGlass {
    /// The system draws Liquid Glass.
    static var isActive: Bool {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--jerreader-force-legacy") { return false }
        #endif
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            return Bundle.main.object(forInfoDictionaryKey: "UIDesignRequiresCompatibility") as? Bool != true
        }
        #endif
        return false
    }
}

/// App-drawn surfaces share the same accessibility decision. System bars
/// and sheets retain their native accessibility and scroll-edge behaviour.
struct JerreaderSurfacePolicy: DynamicProperty {
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var typeSize

    // Supply the same policy inputs to the isolated UI fixture without
    // changing the simulator's accessibility configuration.
    static func needsOpaqueSurfaces(_ reduce: Bool, _ contrast: ColorSchemeContrast) -> Bool {
        #if DEBUG
        if fixtureOpaque { return true }
        #endif
        return reduce || contrast == .increased
    }

    #if DEBUG
    private static let fixtureOpaque = ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture")
        && ProcessInfo.processInfo.arguments.contains("--jerreader-store-opaque")
    #endif

    var solid: Bool { Self.needsOpaqueSurfaces(reduceTransparency, contrast) || typeSize.isAccessibilitySize }
    var drawsGlass: Bool { JerreaderGlass.isActive && !solid }
}

private struct FloatingGlass<S: Shape>: ViewModifier {
    var shape: S
    var interactive: Bool
    var page: Color?
    var policy = JerreaderSurfacePolicy()

    @ViewBuilder func body(content: Content) -> some View {
        if policy.solid {
            content
                .background(page ?? JerreaderTheme.raisedPaper, in: shape)
                .overlay { shape.stroke(Color.primary.opacity(0.5), lineWidth: 1).allowsHitTesting(false) }
        } else {
            #if compiler(>=6.2)
            if #available(iOS 26.0, *), JerreaderGlass.isActive {
                if let page {
                    content.glassEffect(.regular.tint(page.opacity(0.10)).interactive(), in: shape)
                        .overlay { shape.stroke(Color.primary.opacity(0.14), lineWidth: 0.5).allowsHitTesting(false) }
                } else {
                    content.glassEffect(interactive ? .regular.interactive() : .regular, in: shape)
                }
            } else {
                content.background(page ?? JerreaderTheme.raisedPaper, in: shape)
            }
            #else
            content.background(page ?? JerreaderTheme.raisedPaper, in: shape)
            #endif
        }
    }
}

extension View {
    /// Compact iPad windows use the same bottom tabs as a phone. Leave
    /// the regular-width sidebar available while working through a quiz.
    func jerreaderFocusPage() -> some View {
        modifier(FocusPageTabs())
    }
}

private struct FocusPageTabs: ViewModifier {
    @Environment(\.horizontalSizeClass) private var sizeClass

    func body(content: Content) -> some View {
        content.toolbarVisibility(sizeClass == .compact ? .hidden : .automatic, for: .tabBar)
    }
}

extension View {
    /// The tab bar's background: `color` before iOS 26. From iOS 26 the bar is
    /// the system's floating glass, and a background would only cover it.
    @ViewBuilder
    func jerreaderTabBarBackground(_ color: Color) -> some View {
        if JerreaderGlass.isActive {
            self
        } else {
            toolbarBackground(color, for: .tabBar)
                .toolbarBackground(.visible, for: .tabBar)
        }
    }

    /// The background of a sheet that opens at half height: the canvas before
    /// iOS 26. From iOS 26 a half-height sheet is glass, which turns opaque by
    /// itself as the sheet is pulled to full height; a canvas would cover it.
    @ViewBuilder
    func jerreaderSheetBackground() -> some View {
        if JerreaderGlass.isActive {
            self
        } else {
            background(JerreaderCanvasBackground())
        }
    }

    /// Glass in `shape` from iOS 26; before, whatever `otherwise` draws. For
    /// the controls that float over a page: the reader's bars, its notices.
    /// `interactive` lets the glass answer a touch, for a shape that is one
    /// button; a group of buttons leaves it off and each button shows its own
    /// press.
    @ViewBuilder
    func jerreaderGlass<S: Shape, Fallback: View>(
        in shape: S,
        interactive: Bool = false,
        @ViewBuilder otherwise: (Self) -> Fallback
    ) -> some View {
        if JerreaderGlass.isActive {
            modifier(FloatingGlass(shape: shape, interactive: interactive))
        } else {
            otherwise(self)
        }
    }

    /// Glass in `shape` from iOS 26; before iOS 26 nothing is drawn.
    func jerreaderGlass<S: Shape>(in shape: S, interactive: Bool = false) -> some View {
        jerreaderGlass(in: shape, interactive: interactive) { $0 }
    }

    /// A reader bar capsule (2.10.0), from iOS 26: interactive glass (it
    /// answers a press), a very light wash of the page colour and a 0.5pt
    /// hairline, so the bar can be seen on white and sepia paper, where plain
    /// glass over the page is nearly invisible. Nothing before iOS 26.
    @ViewBuilder
    func jerreaderReaderBarGlass<S: InsettableShape>(in shape: S, page: Color) -> some View {
        if JerreaderGlass.isActive {
            modifier(FloatingGlass(shape: shape, interactive: true, page: page))
        } else {
            background(page, in: shape)
        }
    }

    /// Draws the glass shapes inside as one group from iOS 26, as Apple asks
    /// for neighbouring glass: they render together and blend where they come
    /// within `spacing` of each other.
    @ViewBuilder
    func jerreaderGlassContainer(spacing: CGFloat) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), JerreaderGlass.isActive {
            GlassEffectContainer(spacing: spacing) { self }
        } else {
            self
        }
        #else
        self
        #endif
    }

    /// A capsule track behind a row of controls: glass from iOS 26 when
    /// `glass` is set, otherwise `fallback`.
    @ViewBuilder
    func jerreaderCapsuleTrack(glass: Bool, fallback: Color) -> some View {
        #if compiler(>=6.2)
        if glass, #available(iOS 26.0, *), JerreaderGlass.isActive {
            glassEffect(.regular, in: Capsule())
        } else {
            background(fallback, in: Capsule())
        }
        #else
        background(fallback, in: Capsule())
        #endif
    }
}

// MARK: - Liquid Glass everywhere (2.9.0, docs/SPEC_2.9.0.md section 6.1)

// The user asked for glass throughout ("都做玻璃效果，跟随系统强度"). The
// system's own glass (the `.regular` variant only, never `.clear`) follows the
// Liquid Glass slider and the "Reduce Transparency" and "Increase Contrast"
// settings by itself. What the app draws around it (the page-colour fade
// behind the reader's bars, the paper that stands in for glass, the tint that
// keeps text readable on a card, the outline) reads those two settings and
// turns opaque, with a clear edge, when they are on.

extension JerreaderGlass {
    /// How much of the card's paper colour lies under its text on glass, so
    /// the page behind it does not run through the words. At most 35%.
    /// DEBUG builds read `--jerreader-glass-card-tint=<0...0.35>` so the two
    /// can be compared on screenshots.
    static var cardReadability: Double {
#if DEBUG
        let prefix = "--jerreader-glass-card-tint="
        if let argument = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix(prefix) }),
           let value = Double(argument.dropFirst(prefix.count)) {
            return min(max(value, 0), 0.35)
        }
#endif
        return 0.25
    }
}

/// The page colour fading out under a reader bar that floats over the text
/// (both layouts since 2.10.0), so the book's title and the page's first line
/// do not run into each other behind the glass. It covers the bar and the safe
/// area behind it, then fades over `tail` more points onto the page. With
/// Reduce Transparency or Increase Contrast it is opaque under the bar and
/// ends in a clear hairline.
struct JerreaderEdgeFade: View {
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast

    let color: Color
    /// The screen edge the bar is on.
    let edge: VerticalEdge
    /// How far the fade goes on past the bar.
    var tail: CGFloat = 16

    private var solid: Bool { reduceTransparency || contrast == .increased }

    var body: some View {
        // 2.10.0: 42% / 22% (was 97% / 88%, which turned the glass of the
        // bars into a solid strip of the page colour).
        let strong = solid ? 1.0 : 0.42
        let weak = solid ? 1.0 : 0.22
        let top = edge == .top
        // Under the bar, into the safe area behind it.
        LinearGradient(
            colors: [color.opacity(top ? strong : weak), color.opacity(top ? weak : strong)],
            startPoint: .top, endPoint: .bottom
        )
        .ignoresSafeArea(.container, edges: top ? .top : .bottom)
        .overlay(alignment: top ? .bottom : .top) {
            if solid {
                Rectangle().fill(JerreaderTheme.line).frame(height: contrast == .increased ? 1 : 0.5)
            }
        }
        // Then the tail, onto the page.
        .overlay(alignment: top ? .bottom : .top) {
            LinearGradient(
                colors: [color.opacity(weak), color.opacity(0)],
                startPoint: top ? .top : .bottom, endPoint: top ? .bottom : .top
            )
            .frame(height: tail)
            .offset(y: top ? tail : -tail)
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// The surface of the translation and lookup card (2.9.0): from iOS 26 a
/// `.regular` glass card in the card's corner radius, with a light wash of its
/// paper colour under the text so the page behind does not run through the
/// words; no paper outline and no shadow. Before iOS 26, or with Reduce
/// Transparency on, the paper card it was: paper, a hairline, the e3 shadow.
/// Buttons inside stay filled and tinted and take no glass of their own.
struct JerreaderGlassCardSurface<S: InsettableShape>: ViewModifier {
    var surface = JerreaderSurfacePolicy()

    let shape: S
    /// Paper in light mode, the raised paper of floating things in dark mode.
    let paper: Color
    let dark: Bool
    let hasShadow: Bool
    /// 窗口不透明度 (2.10.0): the share of `paper` laid over the glass, or
    /// over nothing without it. Nil keeps what 2.9.0 drew (25% on glass, the
    /// whole paper without).
    var paperOpacity: Double?
    var contribution: Double = 0.68

    @ViewBuilder
    func body(content: Content) -> some View {
        if let paperOpacity {
            let solid = surface.solid
            // Keep the page clear at 0%. With no blur, use only a small
            // rim around foreground ink to separate overlapping lines.
            let edge = solid || contribution > 0 ? 0.0 : max(0, 1 - paperOpacity / 0.75)
            content
                .shadow(color: paper.opacity(edge), radius: 1.25, x: 0, y: 0)
                .background(paper.opacity(solid ? 1 : paperOpacity), in: shape)
                .background {
                    if !solid && contribution > 0 && paperOpacity < 1 {
                        // Fading a blur against unfiltered text leaves a second,
                        // sharp line behind the translation. At the middle stop
                        // mix the glass with a thin blur instead of raw glyphs.
                        ZStack {
                            if contribution >= 0.68 && contribution < 1 {
                                shape.fill(.ultraThinMaterial)
                            }
                            #if compiler(>=6.2)
                            if #available(iOS 26.0, *), surface.drawsGlass {
                                Color.clear.glassEffect(.regular, in: shape).opacity(contribution)
                            } else {
                                shape.fill(.regularMaterial).opacity(contribution)
                            }
                            #else
                            shape.fill(.regularMaterial).opacity(contribution)
                            #endif
                        }.allowsHitTesting(false)
                    }
                }
                .clipShape(shape)
                .overlay { shape.strokeBorder(Color.primary.opacity(solid ? 0.5 : 0.12), lineWidth: 1).allowsHitTesting(false) }
        } else { defaultCard(content) }
    }

    @ViewBuilder
    private func defaultCard(_ content: Content) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), surface.drawsGlass {
            content
                .background(paper.opacity(paperOpacity ?? JerreaderGlass.cardReadability), in: shape)
                .clipShape(shape)
                .glassEffect(.regular, in: shape)
        } else {
            paperCard(content)
        }
        #else
        paperCard(content)
        #endif
    }

    private func paperCard(_ content: Content) -> some View {
        content
            .background(paper.opacity(paperOpacity ?? 1), in: shape)
            .clipShape(shape)
            .overlay {
                // Dark: a white 8% edge instead of the shadow (DESIGN_2.0 §4).
                shape
                    .strokeBorder(
                        surface.solid ? Color.primary.opacity(0.5) : (dark ? Color.white.opacity(0.08) : JerreaderTheme.line),
                        lineWidth: dark ? 1 : 0.75
                    )
                    .allowsHitTesting(false)
            }
            // e3 on light paper; none on dark paper or while the card moves.
            .shadow(
                color: hasShadow
                    ? JerreaderTheme.shadowTint.opacity(JerreaderElevation.floating.opacity)
                    : .clear,
                radius: hasShadow ? JerreaderElevation.floating.radius : 0,
                y: hasShadow ? JerreaderElevation.floating.y : 0
            )
    }
}

/// A list row's background in glass: for the top card of a settings page. A
/// row of a grouped list is clipped to the group's corners by the list.
private struct JerreaderGlassListRow: ViewModifier {
    var surface = JerreaderSurfacePolicy()

    func body(content: Content) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), surface.drawsGlass {
            content.listRowBackground(Color.clear.glassEffect(.regular, in: Rectangle()))
        } else {
            content
        }
        #else
        content
        #endif
    }
}

extension View {
    /// Page-colour glass for the translation and lookup card; see
    /// `JerreaderGlassCardSurface`.
    func jerreaderGlassCardSurface<S: InsettableShape>(
        in shape: S,
        paper: Color,
        dark: Bool,
        hasShadow: Bool,
        paperOpacity: Double? = nil,
        contribution: Double = 0.68
    ) -> some View {
        modifier(JerreaderGlassCardSurface(
            shape: shape, paper: paper, dark: dark, hasShadow: hasShadow, paperOpacity: paperOpacity, contribution: contribution
        ))
    }

    /// The rows it is put on draw glass from iOS 26 (unless Reduce
    /// Transparency is on) instead of the list's own row colour.
    func jerreaderGlassListRow() -> some View {
        modifier(JerreaderGlassListRow())
    }

    /// Glass in `shape` washed with `tint`, from iOS 26: the glass version of
    /// a filled main button. Before iOS 26, whatever `otherwise` draws.
    @ViewBuilder
    func jerreaderGlassProminent<S: Shape, Fallback: View>(
        in shape: S,
        tint: Color,
        isEnabled: Bool = true,
        @ViewBuilder otherwise: (Self) -> Fallback
    ) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), JerreaderGlass.isActive, isEnabled {
            glassEffect(.regular.tint(tint).interactive(), in: shape)
        } else {
            otherwise(self)
        }
        #else
        otherwise(self)
        #endif
    }

    /// A half-height sheet whose body is a list: the list's own background
    /// would cover the sheet's glass, so from iOS 26 it is let go.
    @ViewBuilder
    func jerreaderSheetListBackground() -> some View {
        if JerreaderGlass.isActive {
            scrollContentBackground(.hidden)
        } else {
            self
        }
    }
}

// MARK: - Adaptive sheets

extension View {
    /// Use the system page width on iPad. Keep the grabber available when
    /// scrolling takes priority and only offer medium when it is usable.
    func jerreaderPageSheet(expandable: Bool = false) -> some View {
        modifier(JerreaderPageSheet(expandable: expandable))
            .environment(\.phoneDockInset, 0)
    }

    /// Phone-sized initial stop, with an escape to full height for long text.
    func jerreaderShortSheet(height: CGFloat) -> some View {
        modifier(JerreaderShortSheet(height: height))
    }
}

private struct JerreaderPageSheet: ViewModifier {
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.verticalSizeClass) private var verticalSize
    let expandable: Bool

    func body(content: Content) -> some View {
        let medium = expandable && verticalSize != .compact && !typeSize.isAccessibilitySize
        content
            .presentationSizing(.page)
            .presentationDetents(medium ? [.medium, .large] : [.large])
            .presentationDragIndicator(.visible)
            .presentationContentInteraction(.scrolls)
            .scrollDismissesKeyboard(.interactively)
    }
}

private struct JerreaderShortSheet: ViewModifier {
    @Environment(\.dynamicTypeSize) private var typeSize
    let height: CGFloat

    func body(content: Content) -> some View {
        content
            .presentationSizing(.form)
            .presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.height(height), .large])
            .presentationDragIndicator(.visible)
            .presentationContentInteraction(.scrolls)
    }
}

extension View {
    func jerreaderAdaptivePicker() -> some View { modifier(AdaptivePickerStyle()) }
}

private struct AdaptivePickerStyle: ViewModifier {
    @Environment(\.dynamicTypeSize) private var typeSize

    @ViewBuilder func body(content: Content) -> some View {
        if typeSize.isAccessibilitySize {
            content.pickerStyle(.menu)
        } else {
            content.pickerStyle(.segmented)
        }
    }
}
