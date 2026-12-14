import SwiftUI
import UIKit

/// 窗口不透明度 in the window's 更多 (2.10.0 SPEC 2.3): a small popover with
/// one slider. It reads and writes the same key as the slider in 阅读设置
/// (`ReaderWindowSettings.opacityKey`), with the same range and default.
struct ReaderWindowOpacityPopover: View {
    @AppStorage(ReaderWindowSettings.opacityKey)
    private var windowOpacity: Double?
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    var body: some View {
        let hasBlur = JerreaderGlassCardSurface<RoundedRectangle>.drawsGlass(
            reduceTransparency: reduceTransparency
        )
        let range = hasBlur ? ReaderWindowSettings.blurRange : ReaderWindowSettings.solidRange
        let value = ReaderWindowSettings.resolvedOpacity(stored: windowOpacity, hasBlur: hasBlur)
        let text = value.formatted(.percent.precision(.fractionLength(0)))
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("窗口不透明度")
                    .font(.subheadline.weight(.semibold))
                Spacer(minLength: 12)
                Text(text)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .accessibilityIdentifier("window-opacity-popover-value")
            }
            Slider(
                value: Binding(get: { value }, set: { windowOpacity = $0 }),
                in: range,
                step: 0.05
            )
            .accessibilityLabel("窗口不透明度")
            .accessibilityValue(text)
            .accessibilityIdentifier("window-opacity-popover-slider")
            ReaderBlurControl(opacity: $windowOpacity)
            Text("文字始终不透明。")
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        .padding(16)
        .frame(width: 280)
        .presentationCompactAdaptation(.popover)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("window-opacity-popover")
    }
}

/// The 更多 button of the word window: a menu with 窗口不透明度…, the same
/// button as the translation window's (28pt circle in a 44pt hit area, in the
/// header beside 关闭).
struct ReaderWindowMoreMenu: View {
    @State private var showsOpacity = false
    let menuIdentifier: String
    let opacityItemIdentifier: String

    var body: some View {
        Menu {
            Button {
                // The menu is still closing: a popover raised in the same
                // turn is dropped, so it waits for the menu to be gone.
                Task { @MainActor in
                    try? await Task.sleep(for: .milliseconds(350))
                    showsOpacity = true
                }
            } label: {
                Label("窗口不透明度…", systemImage: "circle.lefthalf.filled")
            }
            .accessibilityIdentifier(opacityItemIdentifier)
        } label: {
            ReaderCardIconLabel(systemImage: "ellipsis", size: 15, circle: 28)
        }
        .menuOrder(.fixed)
        .accessibilityLabel("更多操作")
        .accessibilityIdentifier(menuIdentifier)
        .popover(isPresented: $showsOpacity) {
            ReaderWindowOpacityPopover()
        }
    }
}

/// The action row of a window a long press made (2.10.0 SPEC 2.3): 划线 and
/// 拷贝, the two the system menu had. 划线 is the one the 更多 menu's 划线与笔记
/// saves in the default colour; 拷贝 copies the selected text.
struct ReaderWindowActionRow: View {
    let model: EPUBReaderViewModel

    var body: some View {
        HStack(spacing: 8) {
            if model.canAnnotateCurrentSelection {
                let annotated = model.isCurrentSelectionAnnotated
                rowButton(
                    title: annotated ? "已划线" : "划线",
                    systemImage: "highlighter",
                    identifier: "translation-window-highlight"
                ) {
                    model.addHighlightForCurrentSelection()
                    if model.isCurrentSelectionAnnotated {
                        model.cardAI.showToast("已划线")
                    }
                }
                .disabled(annotated)
            }
            rowButton(
                title: "拷贝",
                systemImage: "doc.on.doc",
                identifier: "translation-window-copy"
            ) {
                guard let text = model.translationState.request?.sourceText, !text.isEmpty else { return }
                UIPasteboard.general.string = text
                model.cardAI.showToast("已拷贝")
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 16)
        .frame(height: ReaderWindowActionRowMetrics.height)
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("translation-window-actions")
    }

    private func rowButton(
        title: String,
        systemImage: String,
        identifier: String,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Image(systemName: systemImage)
                    .font(.system(size: 13, weight: .semibold))
                    .accessibilityHidden(true)
                Text(title)
            }
            .font(.footnote.weight(.semibold))
            .foregroundStyle(JerreaderTheme.accent)
            .padding(.horizontal, 12)
            .frame(minHeight: 34)
            .background(JerreaderTheme.accentFill, in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.96))
        .accessibilityIdentifier(identifier)
    }
}

struct ReaderBlurControl: View {
    @Binding var opacity: Double?
    @AppStorage("reader.window.blur") private var level = 2
    @Environment(\.accessibilityReduceTransparency) private var reduced
    @Environment(\.colorSchemeContrast) private var contrast
    var body: some View {
        VStack(alignment: .leading) {
            HStack {
                Text("背景模糊")
                Spacer()
                Button("重置") { level = 2; opacity = nil }.buttonStyle(.borderless)
            }
            Picker("背景模糊", selection: $level) {
                Text("关").tag(0); Text("轻").tag(1); Text("中").tag(2); Text("强").tag(3)
            }.pickerStyle(.segmented).accessibilityIdentifier("reader-blur")
            if reduced || contrast == .increased { Text("系统辅助设置已启用实底。").font(.caption) }
            ZStack {
                Text("雨がやんだ。窓から光が差し込んでいた。").font(.caption)
                Text("雨停了。").padding(6).modifier(JerreaderGlassCardSurface(
                    shape: RoundedRectangle(cornerRadius: 8), paper: Color(uiColor: .systemBackground),
                    dark: false, hasShadow: false, paperOpacity: opacity ?? 0.25))
            }.accessibilityHidden(true)
        }
    }
}
