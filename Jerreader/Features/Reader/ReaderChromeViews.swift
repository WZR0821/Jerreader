import SwiftUI

// 2.0 阅读器界面的视图组件，按 docs/DESIGN_2.0.md 实现。
//
// Reader chrome (the top and bottom bars), the pieces of the 阅读设置 sheet
// and the small controls of the translation card. Values come from
// docs/DESIGN_2.0.md §7 阅读器; Android mirrors them in the reader screen.

// MARK: - Metrics

enum ReaderChromeMetrics {
    /// The hit frame of every bar and card button.
    static let hitSize: CGFloat = 44
    /// The circle drawn behind a top-bar icon.
    static let iconCircle: CGFloat = 36
    /// Bar glyphs.
    static let iconSize: CGFloat = 22
    /// The bottom bar's filled 轻点翻译 circle; with the 44pt slots it keeps
    /// the bottom bar as compact as in 1.7.0 (about 78pt with progress).
    static let translateCircle: CGFloat = 40
    /// How far a bar travels while it fades in or out.
    static let barTravel: CGFloat = 12
}

// MARK: - Bars

/// The background of a reader bar: the system bar material under the page
/// colour at 78%, so a bar reads as part of the page but still frosts text
/// passing under it in the immersive layout. A 0.5pt `line` hairline runs
/// along the edge that faces the page. `opacity` is the user's 顶部栏/底部栏
/// 透明度 turned into an opacity (1 at 0% transparency), and the surface
/// carries on into the safe area of its screen edge, as a system bar does.
/// It only draws: the layout frame of the bar is untouched.
struct ReaderBarSurface: View {
    let pageColor: Color
    let opacity: Double
    /// The screen edge the bar sits on.
    let edge: VerticalEdge

    var body: some View {
        ZStack {
            Rectangle().fill(Material.bar)
            Rectangle().fill(pageColor.opacity(0.78))
        }
        .overlay(alignment: edge == .top ? .bottom : .top) {
            Rectangle()
                .fill(JerreaderTheme.line)
                .frame(height: 0.5)
        }
        .opacity(opacity)
        .ignoresSafeArea(.container, edges: edge == .top ? .top : .bottom)
        .accessibilityHidden(true)
    }
}

/// A top-bar icon: the glyph sits in a 36pt circle inside a 44pt hit frame.
/// The circle is clear at rest, an 8% wash while pressed, and the accent
/// fill with an accent glyph while the button is on (a bookmarked page).
struct ReaderBarIconButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var isOn = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(isOn ? JerreaderTheme.accent : Color.primary)
            .frame(width: ReaderChromeMetrics.iconCircle, height: ReaderChromeMetrics.iconCircle)
            .background {
                Circle().fill(circleFill(pressed: configuration.isPressed))
            }
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.92 : 1)
            .frame(width: ReaderChromeMetrics.hitSize, height: ReaderChromeMetrics.hitSize)
            .contentShape(Rectangle())
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
            .animation(reduceMotion ? nil : JerreaderMotion.stateChange, value: isOn)
    }

    private func circleFill(pressed: Bool) -> Color {
        if isOn {
            return pressed ? JerreaderTheme.accent.opacity(0.24) : JerreaderTheme.accentFill
        }
        return Color.primary.opacity(pressed ? 0.08 : 0)
    }
}

/// A page-turn glyph in the bottom bar: primary at 62%, with a 40pt wash
/// while pressed. The whole slot is the hit area.
struct ReaderPageButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(Color.primary.opacity(isEnabled ? 0.62 : 0.26))
            .frame(width: 40, height: 40)
            .background {
                Circle().fill(Color.primary.opacity(configuration.isPressed ? 0.08 : 0))
            }
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.92 : 1)
            .frame(maxWidth: .infinity, minHeight: ReaderChromeMetrics.hitSize)
            .contentShape(Rectangle())
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
    }
}

/// The bottom bar's one solid accent control, 轻点翻译, as a 40pt circle.
/// On: accent fill, `onPrimaryAction` glyph and an accent-tinted e2 shadow.
/// Off: the accent tint with a 1pt accent ring and no shadow.
struct ReaderTranslateToggleButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let isOn: Bool

    func makeBody(configuration: Configuration) -> some View {
        let size = ReaderChromeMetrics.translateCircle
        configuration.label
            .foregroundStyle(isOn ? JerreaderTheme.onPrimaryAction : JerreaderTheme.accent)
            .frame(width: size, height: size)
            .background {
                Circle().fill(isOn ? JerreaderTheme.accent : JerreaderTheme.accentFill)
            }
            .overlay {
                Circle()
                    .strokeBorder(JerreaderTheme.accent.opacity(isOn ? 0 : 0.28), lineWidth: 1)
            }
            .jerreaderElevation(
                .raised,
                cornerRadius: size / 2,
                tint: isOn ? JerreaderTheme.accent : Color.clear
            )
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.92 : 1)
            .frame(maxWidth: .infinity, minHeight: ReaderChromeMetrics.hitSize)
            .contentShape(Rectangle())
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
            .animation(reduceMotion ? nil : JerreaderMotion.stateChange, value: isOn)
    }
}

/// 章节刻度尺 (3.0.0 SPEC 9.6), the reading-position slider: 61 ticks, long
/// where a chapter starts, the current one in the accent and tallest; a 3pt
/// tube while the bars are away, from which the ticks stand up. It fills the
/// frame it is given and draws along its foot. Rules are
/// `ReaderRuler`'s: only a touch beside the current place moves it, keeping
/// its offset from the finger, so a tap elsewhere never moves the book.
/// `onEditingChanged` fires `true` when a drag picks it up and `false` once
/// when it ends or is cancelled. VoiceOver sees a standard adjustable Slider
/// with the same binding, label and value.
/// `isMirrored` (a right-to-left comic, 2.2.0) starts the ruler at the right
/// edge and dragging left reads on; `value` is the same.
struct ReaderProgressSlider: View {
    @Environment(\.storeReducedMotion) private var reduceMotion
    @Binding var value: Double
    let accessibilityLabelText: String
    let accessibilityValueText: String
    var isMirrored = false
    /// The cells drawn long (`ReaderRuler.marks`).
    var marks: [Int] = []
    /// The little sign over the finger.
    var tipText = ""
    /// The bars are out: the ticks stand up from the tube.
    var isRaised = true
    /// Set while 回到原处 slides the ruler back.
    var slideAnimation: Animation? = nil
    let onEditingChanged: (Bool) -> Void

    /// Finger position minus the current place when the drag began; nil while idle.
    @State private var grabOffset: Double? = nil
    /// The current touch began beside the current place's reach, so it is ignored until it ends.
    @State private var ignoresCurrentTouch = false
    @State private var chapterCrossings = 0
    @GestureState private var isTouching = false

    var body: some View {
        GeometryReader { proxy in
            let width = Double(proxy.size.width)
            ZStack {
                ReaderRulerTicks(
                    value: Self.clamped(value),
                    rise: isRaised ? 1 : 0,
                    lift: grabOffset == nil ? 0 : 1,
                    marks: Set(marks),
                    isMirrored: isMirrored
                )
                .animation(slideAnimation, value: value)
                .animation(reduceMotion ? nil : .spring(response: 0.42, dampingFraction: 0.7), value: isRaised)
                .animation(reduceMotion ? nil : JerreaderMotion.press, value: grabOffset != nil)
                // The raised ticks may reach above the row without growing it.
                .frame(width: proxy.size.width, height: ReaderRulerTicks.height)
                .frame(height: proxy.size.height, alignment: .bottom)
                .allowsHitTesting(false)

                if grabOffset != nil, !tipText.isEmpty {
                    let share = ReaderRuler.tipCentre(value, mirrored: isMirrored)
                    let usable = max(width - ReaderRuler.thumbSize, 1)
                    Text(tipText)
                        .font(.footnote.weight(.semibold))
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .padding(.horizontal, 13)
                        .padding(.vertical, 5)
                        .background(.regularMaterial, in: Capsule())
                        // Clear of the tallest raised tick (14 × 2.68) and the finger.
                        .position(
                            x: CGFloat(ReaderRuler.thumbSize / 2 + usable * share),
                            y: proxy.size.height - 62
                        )
                        .allowsHitTesting(false)
                        .accessibilityIdentifier("reader-ruler-tip")
                }
            }
            .frame(width: proxy.size.width, height: proxy.size.height)
            .contentShape(Rectangle())
            .gesture(dragGesture(width: width))
        }
        .onChange(of: isTouching) { _, touching in
            if !touching { endDrag() }
        }
        .sensoryFeedback(.impact(weight: .light), trigger: chapterCrossings)
        .accessibilityRepresentation {
            Slider(value: $value, in: 0 ... 1, onEditingChanged: onEditingChanged)
                .accessibilityLabel(accessibilityLabelText)
                .accessibilityValue(accessibilityValueText)
        }
    }

    private func dragGesture(width: Double) -> some Gesture {
        DragGesture(minimumDistance: 0, coordinateSpace: .local)
            .updating($isTouching) { _, touching, _ in
                touching = true
            }
            .onChanged { drag in
                var anchor = grabOffset
                if anchor == nil {
                    guard !ignoresCurrentTouch else { return }
                    guard let offset = ReaderRuler.grab(
                        width: width,
                        value: value,
                        mirrored: isMirrored,
                        startX: Double(drag.startLocation.x)
                    ) else {
                        ignoresCurrentTouch = true
                        return
                    }
                    anchor = offset
                    grabOffset = offset
                    onEditingChanged(true)
                }
                guard let grab = anchor else { return }
                let next = ReaderRuler.dragValue(
                    width: width,
                    grab: grab,
                    mirrored: isMirrored,
                    x: Double(drag.location.x)
                )
                if next != value {
                    let starts = marks.map { Double($0) / Double(ReaderRuler.lastCell) }
                    if ReaderRuler.crossesChapter(starts: starts, from: value, to: next) {
                        chapterCrossings += 1
                    }
                    value = next
                }
            }
            .onEnded { _ in
                endDrag()
            }
    }

    /// Ends a drag exactly once, whether it finished or was cancelled.
    private func endDrag() {
        ignoresCurrentTouch = false
        guard grabOffset != nil else { return }
        grabOffset = nil
        onEditingChanged(false)
    }

    private static func clamped(_ value: Double) -> Double {
        value.isFinite ? min(max(value, 0), 1) : 0
    }
}

/// The ruler's one Canvas: the tube (`rise` 0) and the standing ticks
/// (`rise` 1), raised about the finger by `lift`. Cell i sits at
/// 11 + (width − 22) × i ÷ 60.
private nonisolated struct ReaderRulerTicks: View, Animatable {
    static let height: CGFloat = 48

    var value: Double
    var rise: Double
    var lift: Double
    let marks: Set<Int>
    let isMirrored: Bool

    var animatableData: AnimatablePair<Double, AnimatablePair<Double, Double>> {
        get { AnimatablePair(value, AnimatablePair(rise, lift)) }
        set {
            value = newValue.first
            rise = newValue.second.first
            lift = newValue.second.second
        }
    }

    @MainActor var body: some View {
        Canvas { context, size in
            let inset = ReaderRuler.thumbSize / 2
            let usable = max(Double(size.width) - ReaderRuler.thumbSize, 1)
            let last = ReaderRuler.lastCell
            let baseline = Double(size.height) - 1
            let standing = min(max(rise, 0), 1)

            if standing < 1 {
                let track = CGRect(x: inset, y: baseline - 3, width: usable, height: 3)
                context.fill(
                    Path(roundedRect: track, cornerRadius: 1.5),
                    with: .color(Color.primary.opacity(0.16 * (1 - standing)))
                )
                let filled = usable * value
                let fill = CGRect(x: inset + (isMirrored ? usable - filled : 0), y: baseline - 3, width: filled, height: 3)
                context.fill(
                    Path(roundedRect: fill, cornerRadius: 1.5),
                    with: .color(JerreaderTheme.accent.opacity(0.74 * (1 - standing)))
                )
            }

            guard rise > 0 else { return }
            let current = ReaderRuler.tick(value)
            // Narrow rows keep a gap between neighbours.
            let tickWidth = min(2, usable / Double(last) * 0.6)
            for cell in 0 ... last {
                let isCurrent = cell == current
                let isMark = marks.contains(cell)
                let base: Double = isCurrent ? 14 : (isMark ? 12 : 7)
                let raised = 1 + (ReaderRuler.scale(cell: cell, finger: value * Double(last)) - 1) * lift
                let tickHeight = max(3, base * raised * rise)
                let place = Double(isMirrored ? last - cell : cell) / Double(last)
                let rect = CGRect(
                    x: inset + usable * place - tickWidth / 2,
                    y: baseline - tickHeight,
                    width: tickWidth,
                    height: tickHeight
                )
                let color: Color = isCurrent
                    ? JerreaderTheme.accent
                    : (isMark ? Color.primary : Color.secondary.opacity(0.55))
                context.fill(
                    Path(roundedRect: rect, cornerRadius: tickWidth / 2),
                    with: .color(color.opacity(standing))
                )
            }
        }
    }
}

/// The thin tube left at the foot of an immersive page while the bars are away.
struct ReaderRulerTube: View {
    let value: Double
    let isMirrored: Bool

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: isMirrored ? .trailing : .leading) {
                Capsule().fill(Color.primary.opacity(0.16))
                Capsule()
                    .fill(JerreaderTheme.accent.opacity(0.74))
                    .frame(width: proxy.size.width * CGFloat(min(max(value, 0), 1)))
            }
        }
        .frame(height: 3)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// One of the blank sheets that turn while the ruler is dragged.
struct ReaderRulerSheet: Identifiable {
    let id = UUID()
    let turnsBack: Bool
}

/// The sheet itself: the reading paper turning about the spine once.
struct ReaderRulerSheetView: View {
    let color: Color
    let turnsBack: Bool
    let spineOnRight: Bool
    @State private var turned = false

    var body: some View {
        let spine: UnitPoint = spineOnRight ? .trailing : .leading
        let edge: UnitPoint = spineOnRight ? .leading : .trailing
        let away: Double = spineOnRight ? 90 : -90
        let angle: Double = turnsBack ? (turned ? 0 : away) : (turned ? away : 0)
        color
            .overlay {
                LinearGradient(
                    colors: [.black.opacity(0.14), .clear, .black.opacity(0.07)],
                    startPoint: spine,
                    endPoint: edge
                )
            }
            .shadow(color: .black.opacity(0.28), radius: 10)
            .rotation3DEffect(.degrees(angle), axis: (x: 0, y: 1, z: 0), anchor: spine, perspective: 0.45)
            .onAppear {
                withAnimation(.timingCurve(0.45, 0, 0.55, 1, duration: ReaderRuler.sheetDuration / 1000)) {
                    turned = true
                }
            }
    }
}

/// Bars come and go by fading while they travel 12pt towards their own
/// edge, on `JerreaderMotion.chrome` (0.20s ease-out, no bounce). With
/// Reduce Motion they only cross-fade (`JerreaderMotion.reduced`). Offset and
/// opacity leave the layout frame alone, so measured bar heights and the
/// page between the bars never change.
private struct ReaderChromeBarTransition: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let isVisible: Bool
    let edge: VerticalEdge

    func body(content: Content) -> some View {
        let travel = reduceMotion ? 0 : ReaderChromeMetrics.barTravel
        content
            .offset(y: isVisible ? 0 : (edge == .top ? -travel : travel))
            .opacity(isVisible ? 1 : 0)
            .animation(
                JerreaderMotion.choose(JerreaderMotion.chrome, reduceMotion: reduceMotion),
                value: isVisible
            )
    }
}

extension View {
    func readerChromeBar(isVisible: Bool, edge: VerticalEdge) -> some View {
        modifier(ReaderChromeBarTransition(isVisible: isVisible, edge: edge))
    }
}

// MARK: - Translation card

/// A round icon action on the translation card: a 32pt wash in a 44pt hit
/// frame, secondary glyph; the accent tint and glyph while on (a favourite).
struct ReaderCardIconButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var isEnabled
    var isOn = false
    var circle: CGFloat = 32

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(isOn ? JerreaderTheme.accent : Color.primary)
            .frame(width: circle, height: circle)
            .background {
                Circle().fill(
                    isOn
                        ? JerreaderTheme.accentFill
                        : Color.primary.opacity(configuration.isPressed ? 0.12 : 0.06)
                )
            }
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.9 : 1)
            .opacity(isEnabled ? 1 : 0.45)
            .frame(width: ReaderChromeMetrics.hitSize, height: ReaderChromeMetrics.hitSize)
            .contentShape(Rectangle())
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
            .animation(reduceMotion ? nil : JerreaderMotion.stateChange, value: isOn)
    }
}

/// The wash of the card's 44pt header, its 签条 (2.6.0, DESIGN_2.0 §9.8):
/// the accent over the paper, vermilion after a failure, a stronger accent
/// while the reading is typed in. The one place a card shows the theme's
/// colour as a surface.
enum ReaderCardBandTone: Equatable {
    case standard
    case failure
    case editing

    func color(dark: Bool) -> Color {
        switch self {
        case .standard:
            return JerreaderTheme.accent.opacity(dark ? 0.10 : 0.06)
        case .failure:
            return JerreaderTheme.vermilion.opacity(dark ? 0.12 : 0.08)
        case .editing:
            return JerreaderTheme.accent.opacity(dark ? 0.14 : 0.10)
        }
    }
}

/// A text action on the card (2.6.0): 15pt semibold accent, its glyph
/// before it; the hit area reaches 12pt above and below the label
/// without making the card taller. 40% while disabled. A switch that is
/// on (注音) sits on an accent-tint capsule drawn just outside the label,
/// so turning it on moves nothing.
struct ReaderCardTextButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var isEnabled
    var isOn = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(JerreaderTheme.accent)
            .opacity(isEnabled ? (configuration.isPressed ? 0.55 : 1) : 0.4)
            .background {
                Capsule()
                    .fill(JerreaderTheme.accentFill)
                    .padding(.horizontal, -8)
                    .padding(.vertical, -3)
                    .opacity(isOn ? 1 : 0)
            }
            .contentShape(Rectangle().inset(by: -12))
            .animation(reduceMotion ? nil : JerreaderMotion.stateChange, value: isOn)
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
    }
}

/// The one filled button on the card (2.6.0), only in 原文修订: a 32pt
/// accent capsule, 14pt sides, `onPrimaryAction` 15pt semibold text,
/// pressed to 0.97; 40% while disabled.
struct ReaderCardProminentButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(JerreaderTheme.onPrimaryAction)
            .lineLimit(1)
            .padding(.horizontal, 14)
            .frame(minHeight: 32)
            .background(JerreaderTheme.accent, in: Capsule())
            .opacity(isEnabled ? 1 : 0.4)
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.97 : 1)
            .contentShape(Capsule())
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
    }
}

/// 翻译中 on the card (2.6.0, DESIGN_2.0 §9.8): two bars where the
/// translation's first two lines will be (12 high, a line of 25.5 apart,
/// the full width and 62% of it). Nothing moves for 0.5s, then a sweep
/// crosses them every 1.2s; after 2s `detail` takes their place in the
/// same 44pt, so a slow translation explains itself without the card
/// growing. With Reduce Motion the bars stay still.
struct ReaderCardSkeleton: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.colorScheme) private var colorScheme
    /// What VoiceOver says (正在翻译…, 正在查询词典…).
    let title: String
    let detail: String
    /// The card's paper, which the sweep lightens the bars towards.
    let paper: Color
    @State private var sweeps = false
    @State private var sweepPhase: CGFloat = 0
    @State private var showsDetail = false

    var body: some View {
        ZStack(alignment: .leading) {
            GeometryReader { proxy in
                bars(width: proxy.size.width)
            }
            .frame(height: 44)
            .opacity(showsDetail ? 0 : 1)

            if showsDetail {
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .lineLimit(2)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .transition(.opacity)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .task {
            try? await Task.sleep(for: .milliseconds(500))
            guard !Task.isCancelled else { return }
            if !reduceMotion {
                sweeps = true
                withAnimation(.linear(duration: 1.2).repeatForever(autoreverses: false)) {
                    sweepPhase = 1
                }
            }
            try? await Task.sleep(for: .milliseconds(1_500))
            guard !Task.isCancelled else { return }
            withAnimation(JerreaderMotion.choose(.easeOut(duration: 0.2), reduceMotion: reduceMotion)) {
                showsDetail = true
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(showsDetail ? "\(title)\(detail)" : title)
        .accessibilityAddTraits(.updatesFrequently)
    }

    private func bars(width: CGFloat) -> some View {
        let barFill = Color.primary.opacity(colorScheme == .dark ? 0.10 : 0.07)
        let band = max(width * 0.45, 1)
        return ZStack(alignment: .topLeading) {
            Rectangle().fill(barFill)
            if sweeps {
                LinearGradient(
                    colors: [paper.opacity(0), paper.opacity(0.55), paper.opacity(0)],
                    startPoint: UnitPoint(x: 0, y: 0.3),
                    endPoint: UnitPoint(x: 1, y: 0.7)
                )
                .frame(width: band)
                .offset(x: -band + sweepPhase * (width + band))
            }
        }
        .frame(width: width, height: 44, alignment: .topLeading)
        .mask(alignment: .topLeading) {
            VStack(alignment: .leading, spacing: 13.5) {
                Capsule().frame(width: width, height: 12)
                Capsule().frame(width: width * 0.62, height: 12)
            }
            .padding(.top, 6)
        }
        .accessibilityHidden(true)
    }
}

// MARK: - 阅读设置 sheet

/// A titled group of settings on paper, the 2.0 replacement for a Form
/// section: a 13pt semibold secondary title, the rows on a paper card
/// (radius 20, `line` stroke, e1 in light mode) and an optional 13pt
/// secondary footer. A group with no rows shows only its title and footer.
struct ReaderSettingsCard<Content: View>: View {
    let title: String
    let footer: String?
    let hasRows: Bool
    let content: Content

    init(
        _ title: String,
        footer: String? = nil,
        hasRows: Bool = true,
        @ViewBuilder content: () -> Content
    ) {
        self.title = title
        self.footer = footer
        self.hasRows = hasRows
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.xs) {
            // Title and footer sit straight on the scene, so both take the text colour (spec A.1).
            Text(title)
                .font(.footnote.weight(.semibold))
                .foregroundStyle(JerreaderTheme.text)
                .padding(.horizontal, JerreaderSpacing.xxs)
                .accessibilityAddTraits(.isHeader)

            if hasRows {
                VStack(alignment: .leading, spacing: 0) {
                    content
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
            }

            if let footer {
                Text(footer)
                    .font(.footnote)
                    .foregroundStyle(JerreaderTheme.text)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, JerreaderSpacing.xxs)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// The hairline between two rows of a `ReaderSettingsCard`, inset 16pt.
struct ReaderSettingsDivider: View {
    var body: some View {
        Rectangle()
            .fill(JerreaderTheme.line)
            .frame(height: 0.5)
            .padding(.leading, JerreaderSpacing.md)
            .accessibilityHidden(true)
    }
}

extension View {
    /// One row of a `ReaderSettingsCard`: 16pt sides, 11pt top and bottom,
    /// at least 44pt tall.
    func readerSettingsRow() -> some View {
        frame(maxWidth: .infinity, minHeight: 22, alignment: .leading)
            .padding(.horizontal, JerreaderSpacing.md)
            .padding(.vertical, 11)
    }
}

/// A round background swatch: 44pt with a 1pt hairline; the chosen one
/// gets a 2pt accent ring 2pt outside it and a check. The ring grows from
/// 90% and the check from 60% on `JerreaderMotion.stateChange`; with Reduce
/// Motion they only fade.
struct ReaderThemeSwatch: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let color: Color
    let title: String
    let isSelected: Bool
    /// White on a dark swatch, the accent on a light one.
    let checkColor: Color

    var body: some View {
        VStack(spacing: JerreaderSpacing.xs) {
            ZStack {
                Circle()
                    .strokeBorder(JerreaderTheme.accent, lineWidth: 2)
                    .frame(width: 52, height: 52)
                    .scaleEffect(isSelected || reduceMotion ? 1 : 0.9)
                    .opacity(isSelected ? 1 : 0)
                Circle()
                    .fill(color)
                    .frame(width: 44, height: 44)
                    .overlay {
                        Circle().strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
                    }
                JerreaderSymbol(name: "CHECK", size: 18)
                    .foregroundStyle(checkColor)
                    .scaleEffect(isSelected || reduceMotion ? 1 : 0.6)
                    .opacity(isSelected ? 1 : 0)
            }
            .frame(width: 52, height: 52)

            Text(title)
                .font(.caption.weight(isSelected ? .semibold : .regular))
                .foregroundStyle(isSelected ? JerreaderTheme.accent : Color.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .frame(maxWidth: .infinity)
        .contentShape(Rectangle())
        .animation(
            JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion),
            value: isSelected
        )
    }
}

/// A minus or a plus on the icon grid (24 units, 1.65 stroke, round caps,
/// arms from 3 to 21 like the drawn PLUS icon). The drawn icon set has no
/// minus, so both are built from capsules here to match each other.
struct ReaderStepGlyph: View {
    let isPlus: Bool
    var size: CGFloat = 12

    var body: some View {
        let stroke = max(size * 1.65 / 24, 1)
        let length = size * 18 / 24 + stroke
        ZStack {
            Capsule().frame(width: length, height: stroke)
            if isPlus {
                Capsule().frame(width: stroke, height: length)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

/// 字号 as "A − value + A": a small A with a minus, the size rolling as it
/// changes, a plus with a large A, on a muted capsule. Each tap moves one
/// `step` (the slider's old step, so every size stays reachable) and
/// holding a button repeats it. Each step ticks a selection haptic.
struct ReaderFontSizeStepper: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let value: Double
    let range: ClosedRange<Double>
    let step: Double
    let valueText: String
    let onStep: (Double) -> Void

    var body: some View {
        HStack(spacing: 2) {
            Button {
                move(by: -step)
            } label: {
                HStack(spacing: 3) {
                    Text("A")
                        .font(.system(size: 13, weight: .semibold))
                    ReaderStepGlyph(isPlus: false, size: 11)
                }
            }
            .buttonStyle(ReaderStepperButtonStyle())
            .disabled(value <= range.lowerBound + 0.001)
            .accessibilityLabel("减小字号")

            Text(valueText)
                .font(.subheadline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(.primary)
                .contentTransition(reduceMotion ? .opacity : .numericText(value: value))
                .animation(
                    JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion),
                    value: value
                )
                .lineLimit(1)
                .frame(minWidth: 62)

            Button {
                move(by: step)
            } label: {
                HStack(spacing: 3) {
                    ReaderStepGlyph(isPlus: true, size: 11)
                    Text("A")
                        .font(.system(size: 19, weight: .semibold))
                }
            }
            .buttonStyle(ReaderStepperButtonStyle())
            .disabled(value >= range.upperBound - 0.001)
            .accessibilityLabel("增大字号")
        }
        .padding(3)
        .background(JerreaderTheme.mutedSurface, in: Capsule())
        .buttonRepeatBehavior(.enabled)
        .sensoryFeedback(.selection, trigger: value)
    }

    private func move(by delta: Double) {
        let next = min(max(value + delta, range.lowerBound), range.upperBound)
        guard abs(next - value) > 0.0001 else { return }
        onStep(next)
    }
}

/// A key of the font-size stepper: a paper capsule at least 52×38 on the
/// stepper's muted track.
struct ReaderStepperButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(Color.primary.opacity(isEnabled ? 0.86 : 0.28))
            .frame(minWidth: 52, minHeight: 38)
            .background {
                Capsule()
                    .fill(JerreaderTheme.paper)
                    .opacity(configuration.isPressed ? 0.55 : 1)
            }
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.94 : 1)
            .contentShape(Capsule())
            .animation(
                reduceMotion ? nil : (configuration.isPressed ? JerreaderMotion.press : JerreaderMotion.release),
                value: configuration.isPressed
            )
    }
}

// MARK: - Title button (2.9.0)

/// The reader's title block is the button for 阅读导航 (it replaced the 目录
/// button of the right capsule). Its accessibility name is the old button's.
enum ReaderTitleButtonAccessibility {
    static let identifier = "reader-title-button"

    static func label(isComic: Bool) -> String {
        isComic ? "书签列表" : "目录与阅读导航"
    }

    /// The book and, when there is one, the chapter: "书名，章节".
    static func value(bookTitle: String, chapterTitle: String) -> String {
        let book = bookTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        let chapter = chapterTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        if chapter.isEmpty || chapter == book { return book }
        if book.isEmpty { return chapter }
        return "\(book)，\(chapter)"
    }
}

/// 阅读导航 zooms out of the title button on iOS 26
/// (`matchedTransitionSource` + `navigationTransition(.zoom)`). It is not
/// verified against the half-height sheet: if the sheet misbehaves or the
/// UI tests turn unstable, set `isEnabled` to false and the sheet opens as
/// before (docs/SPEC_2.9.0.md section 1).
enum ReaderNavigationTransition {
    static let isEnabled = true

    static var isActive: Bool { isEnabled && JerreaderGlass.isActive }
}

extension View {
    /// Marks this view as the place 阅读导航 grows from.
    @ViewBuilder
    func readerNavigationTransitionSource(id: String, in namespace: Namespace.ID) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), ReaderNavigationTransition.isActive {
            matchedTransitionSource(id: id, in: namespace)
        } else {
            self
        }
        #else
        self
        #endif
    }

    /// The sheet's side of the zoom started by `readerNavigationTransitionSource`.
    @ViewBuilder
    func readerNavigationZoomTransition(id: String, in namespace: Namespace.ID) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), ReaderNavigationTransition.isActive {
            navigationTransition(.zoom(sourceID: id, in: namespace))
        } else {
            self
        }
        #else
        self
        #endif
    }
}


/// Only the first replacement of the loading bars gets a clock. The streamed text
/// and its final answer share an identity. At rest this returns the native text
/// directly, with no mask, timer, gesture or overlay in its selection path.
struct ReaderInkReveal: ViewModifier {
    let active: Bool
    @State private var start = Date()
    @State private var finished = false
    @Environment(\.colorScheme) private var scheme
    private var sample: Bool {
#if DEBUG
        ProcessInfo.processInfo.arguments.contains("--jerreader-ink-midpoint")
#else
        false
#endif
    }

    @ViewBuilder func body(content: Content) -> some View {
        if active && !finished {
            let hold = sample
            let shade = Color.primary.opacity(scheme == .dark ? 0.10 : 0.07)
            TimelineView(.animation(paused: hold)) { tick in
                let p = hold ? CGFloat(0.5) : CGFloat(min(1, max(0, tick.date.timeIntervalSince(start) / 0.24)))
                content
                    .mask(alignment: .topLeading) {
                        Canvas { context, size in
                            let edge = min(51, size.height)
                            context.fill(Path(CGRect(x: 0, y: 0, width: size.width * p, height: edge)), with: .color(.white))
                            if size.height > edge {
                                context.fill(Path(CGRect(x: 0, y: edge, width: size.width, height: (size.height - edge) * p)), with: .color(.white))
                            }
                        }
                    }
                    .overlay(alignment: .topLeading) {
                        Canvas { context, size in
                            let x = size.width * p
                            for n in 0...1 {
                                let width = (n == 0 ? size.width : size.width * 0.62) - x
                                guard width > 0 else { continue }
                                let bar = CGRect(x: x, y: n == 0 ? 6 : 31.5, width: width, height: 12)
                                context.fill(Path(roundedRect: bar, cornerRadius: 6), with: .color(shade))
                            }
                        }
                        .frame(height: 44).allowsHitTesting(false).accessibilityHidden(true)
                    }
            }
            .task {
                guard !hold else { return }
                start = Date()
                try? await Task.sleep(for: .milliseconds(240))
                guard !Task.isCancelled else { return }
                var transaction = Transaction()
                transaction.disablesAnimations = true
                withTransaction(transaction) { finished = true }
            }
        } else {
            content
        }
    }
}


/// Drawn outside the navigator. A new page starts at its saved state and never
/// replays the previous page's event. No display link runs while resting.
struct ReaderBookmarkFlag: View {
    let marked: Bool
    let event: Int
    let chrome: Bool
    private var appearance = StoreAppearance()
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var last: Int?
    @State private var motion = 0
    @State private var start = Date()
    @State private var holding = false
    @State private var from = 10.0

    init(marked: Bool, event: Int, chrome: Bool) {
        self.marked = marked
        self.event = event
        self.chrome = chrome
    }

    private var ink: Color {
        let p = appearance.palette
        switch p.theme {
        case .concrete: return (appearance.dark ? UInt32(0xff8e9599) : UInt32(0xff5b6167)).storeColor
        case .native: return p.accent.storeColor
        default: return p.ribbon.storeColor
        }
    }

    var body: some View {
        GeometryReader { proxy in
            let limit = chrome ? 44.0 : min(44, max(10, Double(proxy.safeAreaInsets.top)))
            TimelineView(.animation(paused: holding || reduced || motion == 0)) { tick in
                let t = max(0, Int(tick.date.timeIntervalSince(start) * 1000))
                let frame = PageBookmark.frame(marked: marked, change: reduced ? 0 : motion, ms: t, from: from)
                let height = min(limit, frame.length)
                if height > 0 {
                    let x = frame.tip
                    Path { path in
                        path.move(to: CGPoint(x: 4, y: 0))
                        path.addLine(to: CGPoint(x: 14, y: 0))
                        path.addLine(to: CGPoint(x: 14 + x, y: height))
                        path.addLine(to: CGPoint(x: 9 + x, y: max(0, height - 3)))
                        path.addLine(to: CGPoint(x: 4 + x, y: height))
                        path.closeSubpath()
                    }.fill(ink).frame(width: 18, height: 44)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
            .padding(.trailing, 47).ignoresSafeArea(.container, edges: .top)
        }
        .task(id: reduced ? 0 : event) {
            defer { if !Task.isCancelled { motion = 0; holding = false } }
            guard last != nil, last != event, !reduced else {
                last = event
                return
            }
            last = event
            let now = Date()
            from = motion > 0
                ? PageBookmark.frame(marked: true, change: 1, ms: Int(now.timeIntervalSince(start) * 1000)).length : 10
            motion = event
            holding = false
            start = now
            do {
                if event > 0 {
                    try await Task.sleep(for: .milliseconds(520))
                    holding = true
                    try await Task.sleep(for: .milliseconds(1200))
                    holding = false
                }
                try await Task.sleep(for: .milliseconds(240))
            } catch { return }
        }
    }
}
