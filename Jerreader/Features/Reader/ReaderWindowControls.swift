import SwiftUI
import UIKit

extension EnvironmentValues {
    @Entry var readerPanelOpen: Binding<Bool> = .constant(false)
    @Entry var readerPaper: Binding<ReaderPaperPreference> = .constant(ReaderPaperPreference())
}

struct ReaderPaperProvider: ViewModifier {
    @AppStorage private var data: Data?
    @AppStorage("reader.window.blur") private var oldLevel = 2
    @AppStorage(ReaderWindowSettings.opacityKey) private var oldOpacity: Double?

    init(kind: String) {
        _data = AppStorage("reader.paper." + kind)
    }

    func body(content: Content) -> some View {
        let stored = data.flatMap { try? JSONDecoder().decode(ReaderPaperPreference.self, from: $0) }
            ?? ReaderPaperPreference(legacyLevel: oldLevel, legacyOpacity: oldOpacity)
#if DEBUG
        // Exercise the production defaults without touching saved paper settings.
        let current = ProcessInfo.processInfo.arguments.contains("--jerreader-store-default-paper")
            ? ReaderPaperPreference() : stored
#else
        let current = stored
#endif
        content.environment(\.readerPaper, Binding(
            get: { current },
            set: { data = try? JSONEncoder().encode($0) }
        ))
    }
}

/// The small floating layer of 更多 (3.0.0): the transparency slider first,
/// then whatever rows the window has. The word window has the slider only.
struct ReaderWindowOpacityPopover<Items: View>: View {
    private let showsSlider: Bool
    private let items: Items

    init(showsSlider: Bool = true, @ViewBuilder items: () -> Items) {
        self.showsSlider = showsSlider
        self.items = items()
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                if showsSlider {
                    ReaderPaperControls(quick: true)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                }
                items
            }
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18))
        .clipShape(RoundedRectangle(cornerRadius: 18))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("window-opacity-popover")
    }
}

extension ReaderWindowOpacityPopover where Items == EmptyView {
    init() {
        self.init { EmptyView() }
    }
}

/// One row of 更多 in place of a system menu item: it acts, then `close`.
struct ReaderWindowMenuButtonStyle: PrimitiveButtonStyle {
    var close: () -> Void = {}

    func makeBody(configuration: Configuration) -> some View {
        Button(role: configuration.role) {
            configuration.trigger()
            close()
        } label: {
            configuration.label
                .foregroundStyle(configuration.role == .destructive ? Color.red : Color.primary)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .padding(.horizontal, 16)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// A checked row of 更多, as the system menu drew a toggle.
struct ReaderWindowMenuToggleStyle: ToggleStyle {
    var close: () -> Void

    func makeBody(configuration: Configuration) -> some View {
        Button {
            configuration.isOn.toggle()
            close()
        } label: {
            HStack {
                configuration.label
                Spacer(minLength: 8)
                if configuration.isOn {
                    Image(systemName: "checkmark").accessibilityHidden(true)
                }
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .padding(.horizontal, 16)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(configuration.isOn ? .isSelected : [])
    }
}

/// 透明度 (3.0.0 规格 9.9): 100 minus the stored opacity, to the right is clearer.
struct ReaderPaperControls: View {
    @Environment(\.readerPaper) private var preference
    @Environment(\.accessibilityReduceTransparency) private var reduced
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.layoutDirection) private var direction
    @State private var dragStart: Int?
    @GestureState private var touching = false
    let quick: Bool

    private var transparency: Int { 100 - preference.wrappedValue.percent }

    // The system thumb expands while held. Keep one travel range and one
    // starting value throughout the stroke, including the release event.
    private func opacityDrag(width: CGFloat) -> some Gesture {
        let inset: CGFloat
        if #available(iOS 26.0, *) { inset = 18 } else { inset = 14 }
        func apply(_ movement: CGSize) {
            guard dragStart != nil || abs(movement.width) > abs(movement.height) else { return }
            let start = dragStart ?? transparency
            if dragStart == nil { dragStart = start }
            let next = ReaderPaperPreference.dragPercent(
                start: start, distance: direction == .rightToLeft ? -movement.width : movement.width,
                track: width - 2 * inset
            )
            preference.wrappedValue.percent = 100 - next
        }
        return DragGesture(minimumDistance: 2)
            .updating($touching) { _, state, _ in state = true }
            .onChanged { apply($0.translation) }
            .onEnded {
                apply($0.translation)
                dragStart = nil
            }
    }

    var body: some View {
        let solid = reduced || contrast == .increased
        let value = solid ? 0.0 : Double(transparency) / 100
        let text = value.formatted(.percent.precision(.fractionLength(0)))
        VStack(alignment: .leading, spacing: quick ? 6 : 10) {
            HStack {
                Text("透明度")
                    .font(.subheadline.weight(.semibold))
                Spacer(minLength: 12)
                Text(text)
                    .font(.subheadline)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .monospacedDigit()
                    .accessibilityIdentifier(quick ? "window-opacity-popover-value" : "reader-window-opacity-value")
            }
            Slider(
                value: Binding(get: { value }, set: { preference.wrappedValue.percent = 100 - Int(($0 * 100).rounded()) }),
                in: 0...1, step: 0.01
            )
            .overlay {
                if !solid {
                    GeometryReader { proxy in
                        Color.clear.contentShape(Rectangle())
                            .simultaneousGesture(opacityDrag(width: proxy.size.width))
                            .accessibilityHidden(true)
                    }
                }
            }
            .onChange(of: touching) { _, active in
                if !active { dragStart = nil }
            }
            .disabled(solid)
            .accessibilityLabel("透明度")
            .accessibilityValue(text)
            .accessibilityIdentifier(quick ? "window-opacity-popover-slider" : "reader-window-opacity")
            if solid {
                Text("系统设置了降低透明度")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
            }
            if !quick {
                Button("恢复默认") { preference.wrappedValue = ReaderPaperPreference() }
                    .buttonStyle(.borderless)
                    .disabled(solid)
            }
        }
    }
}
