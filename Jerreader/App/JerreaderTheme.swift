import SwiftUI
import UIKit

enum JerreaderThemeColorChoice: String, CaseIterable, Identifiable, Sendable {
    case ocean
    case forest
    case wisteria
    case amber
    case berry
    // 2.0.1. Appended, never reordered: the stored value is the name, and
    // Android keeps the same eight in the same order.
    case teal
    case terracotta
    case graphite
    // 3.0.0: 原生, the storefront without scenes or effects.
    case native

    var id: Self { self }

    var storefront: StoreTheme { StoreTheme.resolve(rawValue) }
    var canonical: Self { Self(rawValue: storefront.palette(dark: false).storedAs) ?? .native }
    var title: String { storefront.palette(dark: false).title }
    var detail: String { storefront.palette(dark: false).detail }
    static let visible: [Self] = StoreTheme.allCases.compactMap { Self(rawValue: $0.palette(dark: false).storedAs) }
}

/// 外观模式 (2.0.1): whether the app's own pages follow the system's light or
/// dark setting or hold one of them. The reader page is not governed by this —
/// it takes light or dark from the paper the book is read on
/// (`prefersDarkReaderChrome`).
///
/// Android mirrors this in `JerreaderAppearanceMode` (same raw values, titles).
enum JerreaderAppearanceMode: String, CaseIterable, Identifiable, Sendable {
    case system
    case light
    case dark

    var id: Self { self }

    var title: String {
        switch self {
        case .system: return "跟随系统"
        case .light: return "浅色"
        case .dark: return "深色"
        }
    }

    var interfaceStyle: UIUserInterfaceStyle {
        switch self {
        case .system: return .unspecified
        case .light: return .light
        case .dark: return .dark
        }
    }
}

enum JerreaderThemePreferences {
    static let storageKey = "appearance.theme-color"

    static let appearanceModeKey = "appearance.mode"
    /// 背景质感. The stored key remains compatible with old backups. On by default.
    static let backdropGlowKey = "appearance.backdrop-glow"

    static func current(defaults: UserDefaults = .standard) -> JerreaderThemeColorChoice {
        JerreaderThemeColorChoice(
            rawValue: defaults.string(forKey: storageKey) ?? ""
        ) ?? .native
    }

    static func appearanceMode(defaults: UserDefaults = .standard) -> JerreaderAppearanceMode {
        JerreaderAppearanceMode(
            rawValue: defaults.string(forKey: appearanceModeKey) ?? ""
        ) ?? .system
    }

    /// Holds every window of the app to `mode`, or hands them back to the
    /// system. Set on the windows rather than with `preferredColorScheme`, so
    /// going back to 跟随系统 takes effect at once and the reader's own
    /// light-or-dark choice (made on its cover) still wins for that page.
    @MainActor
    static func applyAppearanceMode(_ mode: JerreaderAppearanceMode, animated: Bool = false) {
        let style = mode.interfaceStyle
        for scene in UIApplication.shared.connectedScenes {
            guard let windowScene = scene as? UIWindowScene else { continue }
            for window in windowScene.windows where window.overrideUserInterfaceStyle != style {
                guard animated, !UIAccessibility.isReduceMotionEnabled else {
                    window.overrideUserInterfaceStyle = style
                    continue
                }
                // A short cross-fade instead of the page snapping to the other mode.
                UIView.transition(
                    with: window,
                    duration: 0.24,
                    options: [.transitionCrossDissolve, .allowUserInteraction]
                ) {
                    window.overrideUserInterfaceStyle = style
                }
            }
        }
    }
}

/// Resolve these two roles in the view's environment. A UIKit dynamic color
/// provider can run off the main actor and cannot query UIAccessibility there.
private struct StoreContrastColor: ShapeStyle, Hashable {
    enum Role { case secondaryText, separator }
    let theme: StoreTheme
    let role: Role

    func resolve(in environment: EnvironmentValues) -> Color.Resolved {
        let palette = theme.palette(dark: environment.colorScheme == .dark)
        let high = JerreaderSurfacePolicy.needsOpaqueSurfaces(environment.accessibilityReduceTransparency, environment.colorSchemeContrast)
        switch role {
        case .secondaryText:
            return (high ? palette.text : palette.secondaryText).storeColor.resolve(in: environment)
        case .separator:
            var color = palette.separator.storeColor.resolve(in: environment)
            if high { color.opacity = min(1, 2 * color.opacity) }
            return color
        }
    }
}

enum JerreaderTheme {
    static func color(_ key: KeyPath<StorePalette, UInt32>,
                      for choice: JerreaderThemeColorChoice = JerreaderThemePreferences.current()) -> Color {
        let theme = choice.storefront
        if key == \StorePalette.secondaryText {
            return Color(StoreContrastColor(theme: theme, role: .secondaryText))
        }
        if key == \StorePalette.separator {
            return Color(StoreContrastColor(theme: theme, role: .separator))
        }
        let light = theme.palette(dark: false)[keyPath: key]
        let dark = theme.palette(dark: true)[keyPath: key]
        return Color(uiColor: UIColor { traits in
            let value = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(jerreaderHex: value, alpha: CGFloat(value >> 24) / 255)
        })
    }

    static var accent: Color { accent(for: JerreaderThemePreferences.current()) }
    static func accent(for choice: JerreaderThemeColorChoice) -> Color { color(\.accent, for: choice) }

    static var accentFill: Color { accentFill(for: JerreaderThemePreferences.current()) }
    static func accentFill(for choice: JerreaderThemeColorChoice) -> Color {
        Color(uiColor: UIColor { traits in
            let dark = traits.userInterfaceStyle == .dark
            return UIColor(jerreaderHex: choice.storefront.palette(dark: dark).accent, alpha: dark ? 0.22 : 0.12)
        })
    }

    static var accentDeep: Color { accentDeep(for: JerreaderThemePreferences.current()) }
    static func accentDeep(for choice: JerreaderThemeColorChoice) -> Color {
        choice.storefront.palette(dark: false).accent.storeColor
    }

    static var canvas: Color { canvas(for: JerreaderThemePreferences.current()) }
    static func canvas(for choice: JerreaderThemeColorChoice) -> Color { color(\.canvas, for: choice) }
    static var text: Color { color(\.text) }
    static var secondaryText: Color { color(\.secondaryText) }
    static var paper: Color { color(\.homePaper) }
    static var raisedPaper: Color { paper }
    static var mutedSurface: Color { mutedSurface(for: JerreaderThemePreferences.current()) }
    static func mutedSurface(for choice: JerreaderThemeColorChoice) -> Color {
        choice == .native ? color(\.label[0], for: choice) : canvas(for: choice)
    }
    static var line: Color { color(\.separator) }

    // Existing accent controls are independent of a storefront's primary button.
    static var primaryAction: Color { accent }
    static var onPrimaryAction: Color { onPrimaryAction(for: JerreaderThemePreferences.current()) }
    static func onPrimaryAction(for choice: JerreaderThemeColorChoice) -> Color {
        choice == .native ? color(\.buttonText, for: choice) : dynamic(light: 0xFFFFFF, dark: 0x0B0F14)
    }

    static let shadow = Color.black.opacity(0.07)
    static let deepShadow = Color.black.opacity(0.10)
    static let pagePadding: CGFloat = 20
    static let cardRadius: CGFloat = 20
}

enum JerreaderMotion {
    static let quick = Animation.easeOut(duration: 0.16)
    static let stateChange = Animation.spring(duration: 0.32, bounce: 0.12)
    static let reveal = Animation.spring(duration: 0.50, bounce: 0.14)
}

private struct JerreaderPaperCardModifier: ViewModifier {
    let padding: CGFloat
    let radius: CGFloat
    let hasShadow: Bool

    func body(content: Content) -> some View {
        content.padding(padding)
            .background(StorePanel(raised: hasShadow, radius: radius == JerreaderTheme.cardRadius ? nil : radius))
    }
}

struct JerreaderPressButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var pressedScale: CGFloat = 0.97
    var pressedOpacity: Double = 0.94

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? pressedScale : 1)
            .opacity(configuration.isPressed ? pressedOpacity : 1)
            // Quick and flat going down, a little spring coming back up.
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
    }
}

private struct JerreaderRevealModifier: ViewModifier {
    @Environment(\.storeReducedMotion) private var reduceMotion
    @State private var isVisible = false

    let order: Int
    let offset: CGFloat

    func body(content: Content) -> some View {
        content
            .opacity(isVisible || reduceMotion ? 1 : 0)
            .offset(y: isVisible || reduceMotion ? 0 : offset)
            .scaleEffect(isVisible || reduceMotion ? 1 : 0.98)
            .onAppear {
                guard !isVisible else { return }
                if reduceMotion {
                    isVisible = true
                } else {
                    withAnimation(
                        JerreaderMotion.reveal.delay(JerreaderMotion.revealDelay(order))
                    ) {
                        isVisible = true
                    }
                }
            }
    }
}

extension View {
    func jerreaderPaperCard(
        padding: CGFloat = 20,
        radius: CGFloat = JerreaderTheme.cardRadius,
        hasShadow: Bool = false
    ) -> some View {
        modifier(JerreaderPaperCardModifier(padding: padding, radius: radius, hasShadow: hasShadow))
    }

    func jerreaderReveal(order: Int = 0, offset: CGFloat = 12) -> some View {
        modifier(JerreaderRevealModifier(order: order, offset: offset))
    }
}

struct JerreaderSectionTitle: View {
    let title: String
    var detail: String?
    var systemImage: String?

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            if let systemImage {
                JerreaderSymbol(name: systemImage)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(JerreaderTheme.accent)
                    .frame(width: 22, height: 22)
                    .alignmentGuide(.firstTextBaseline) { dimensions in
                        dimensions[VerticalAlignment.center]
                    }
            }

            Text(title)
                .font(.title3.weight(.semibold))

            Spacer(minLength: 8)

            if let detail {
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

struct JerreaderStatusPill: View {
    let title: String
    let systemImage: String
    var tint = JerreaderTheme.accent

    var body: some View {
        JerreaderLabel(title: title, icon: systemImage, size: 12)
            .font(.caption.weight(.semibold))
            .foregroundStyle(tint)
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(tint.opacity(0.10), in: Capsule())
            .overlay {
                Capsule()
                    .stroke(tint.opacity(0.14), lineWidth: 0.75)
            }
    }
}

struct JerreaderLoadingGlyph: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isPulsing = false

    var systemImage = "sparkles"
    var size: CGFloat = 54

    var body: some View {
        ZStack {
            Circle()
                .fill(JerreaderTheme.accent.opacity(0.10))
                .frame(width: size, height: size)
                .scaleEffect(isPulsing && !reduceMotion ? 1.14 : 0.94)
                .opacity(isPulsing && !reduceMotion ? 0.46 : 1)

            Circle()
                .fill(JerreaderTheme.accentFill)
                .frame(width: size * 0.76, height: size * 0.76)

            JerreaderSymbol(name: systemImage, size: size * 0.31)
                .font(.system(size: size * 0.31, weight: .semibold))
                .foregroundStyle(JerreaderTheme.accent)
                .rotationEffect(
                    .degrees(isPulsing && !reduceMotion ? 4 : -4)
                )
        }
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeInOut(duration: 1.05).repeatForever(autoreverses: true)) {
                isPulsing = true
            }
        }
        .onDisappear {
            isPulsing = false
        }
        .accessibilityHidden(true)
    }
}

struct JerreaderEmptyState: View {
    let title: String
    let message: String
    let systemImage: String

    var body: some View {
        VStack(spacing: 16) {
            JerreaderSymbol(name: systemImage, size: 30)
                .font(.system(size: 30, weight: .medium))
                .foregroundStyle(JerreaderTheme.accent)
                .frame(width: 68, height: 68)
                .background(JerreaderTheme.accentFill, in: RoundedRectangle(cornerRadius: 20, style: .continuous))

            VStack(spacing: 7) {
                Text(title)
                    .font(.title3.weight(.semibold))
                    .multilineTextAlignment(.center)

                Text(message)
                    .font(.subheadline)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: 340)
        .padding(28)
        .jerreaderReveal()
        .accessibilityElement(children: .combine)
    }
}

/// A single user-facing relative-time policy for the whole app. SwiftUI's
/// `.relative` date style updates every second for recent dates, which makes
/// static library and learning metadata look like a countdown. Reader-facing
/// timestamps deliberately use only minute, hour and day buckets.
enum JerreaderRelativeTime {
    static func string(from date: Date, now: Date = Date()) -> String {
        let elapsed = max(now.timeIntervalSince(date), 0)
        if elapsed < 60 {
            return "刚刚"
        }
        if elapsed < 3_600 {
            return "\(max(Int(elapsed / 60), 1)) 分钟前"
        }
        if elapsed < 86_400 {
            return "\(max(Int(elapsed / 3_600), 1)) 小时前"
        }
        return "\(max(Int(elapsed / 86_400), 1)) 天前"
    }
}

struct JerreaderRelativeTimeText: View {
    let date: Date

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { context in
            Text(JerreaderRelativeTime.string(from: date, now: context.date))
        }
    }
}

extension ReaderThemeChoice {
    /// What the page really draws, 0...1 (2.10.0 tokens, `papers.*.page`): the
    /// colour of the reader's bars and edge fade and of the round swatch in
    /// 阅读设置. The selection fill keeps its own, older values
    /// (`selectionBackground` in the table), which are not these.
    var paperRGB: (red: Double, green: Double, blue: Double) {
        switch self {
        case .light: return (1, 1, 1)
        case .sepia: return (250.0 / 255, 244.0 / 255, 232.0 / 255) // FAF4E8
        case .coolGray: return (238.0 / 255, 243.0 / 255, 248.0 / 255) // EEF3F8
        case .dark: return (0, 0, 0)
        }
    }

    var paperColor: Color {
        let rgb = paperRGB
        return Color(red: rgb.red, green: rgb.green, blue: rgb.blue)
    }
}
