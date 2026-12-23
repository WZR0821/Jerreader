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

struct ReaderWindowOpacityPopover: View {
    var body: some View {
        ScrollView {
            ReaderPaperControls(quick: true)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18))
        .clipShape(RoundedRectangle(cornerRadius: 18))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("window-opacity-popover")
    }
}

struct ReaderPaperControls: View {
    @Environment(\.readerPaper) private var preference
    @Environment(\.accessibilityReduceTransparency) private var reduced
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.colorScheme) private var scheme
    @Environment(\.layoutDirection) private var direction
    @State private var dragStart: Int?
    @GestureState private var touching = false
    let quick: Bool

    // The system thumb expands while held. Keep one travel range and one
    // starting value throughout the stroke, including the release event.
    private func opacityDrag(width: CGFloat) -> some Gesture {
        let inset: CGFloat
        if #available(iOS 26.0, *) { inset = 18 } else { inset = 14 }
        func apply(_ movement: CGSize) {
            guard dragStart != nil || abs(movement.width) > abs(movement.height) else { return }
            let start = dragStart ?? preference.wrappedValue.percent
            if dragStart == nil { dragStart = start }
            let next = ReaderPaperPreference.dragPercent(
                start: start, distance: direction == .rightToLeft ? -movement.width : movement.width,
                track: width - 2 * inset
            )
            preference.wrappedValue.percent = next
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
        let value = solid ? 1.0 : Double(preference.wrappedValue.percent) / 100
        let text = value.formatted(.percent.precision(.fractionLength(0)))
        VStack(alignment: .leading, spacing: quick ? 6 : 10) {
            HStack {
                Text("窗口不透明度")
                    .font(.subheadline.weight(.semibold))
                Spacer(minLength: 12)
                Text(text)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .accessibilityIdentifier(quick ? "window-opacity-popover-value" : "reader-window-opacity-value")
            }
            Slider(
                value: Binding(get: { value }, set: { preference.wrappedValue.percent = Int(($0 * 100).rounded()) }),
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
            .accessibilityLabel("窗口不透明度")
            .accessibilityValue(text)
            .accessibilityIdentifier(quick ? "window-opacity-popover-slider" : "reader-window-opacity")
            HStack {
                Text("背景模糊")
                Spacer()
                Button("重置") { preference.wrappedValue = ReaderPaperPreference() }
                    .buttonStyle(.borderless)
                    .disabled(solid)
            }
            Picker("背景模糊", selection: solid ? .constant(0) : preference.level) {
                Text("关").tag(0)
                Text("轻").tag(1)
                Text("中").tag(2)
                Text("强").tag(3)
            }
            .disabled(solid || value >= 1)
            .pickerStyle(.segmented)
            .accessibilityIdentifier("reader-blur")
            Text(solid ? "系统辅助设置已启用实底。" : value >= 1 ? "降低不透明度后可调节模糊。" : "文字始终不透明。")
                .font(.caption)
                .foregroundStyle(.secondary)
            ZStack {
                Text("雨がやんだ。窓から光が差し込んでいた。").font(.caption)
                Text("雨停了。").padding(6).jerreaderGlassCardSurface(
                    in: RoundedRectangle(cornerRadius: 8),
                    paper: scheme == .dark ? JerreaderTheme.raisedPaper : JerreaderTheme.paper,
                    dark: scheme == .dark, hasShadow: false, paperOpacity: value,
                    contribution: preference.wrappedValue.contribution
                )
            }.accessibilityHidden(true)
        }
    }
}

/// The system menu can cover the headword and give PDFKit keyboard focus.
/// Keep this single action in the same layout as the word and its adjustment.
struct ReaderWindowMoreMenu: View {
    let adjust: () -> Void

    var body: some View {
        ScrollView {
            Button(action: adjust) {
                Label("窗口不透明度…", systemImage: "circle.lefthalf.filled")
                    .font(.body)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("word-window-menu-opacity")
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
        .clipShape(RoundedRectangle(cornerRadius: 16))
        .accessibilityAddTraits(.isModal)
    }
}
