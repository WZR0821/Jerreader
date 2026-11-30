import SwiftUI

// 漫画的卡片和设置（2.2.0）。

/// The comic row on the translation card: what Jerreader read off the page,
/// with 改字, 这不是字 and 让 AI 看图. The card keeps this row in place while
/// the translation under it loads and arrives (`comicTranslationBody`), so
/// the dialog of 改字 and its draft live here across those changes.
struct ReaderComicSourceRow: View {
    let model: EPUBReaderViewModel
    @State private var isEditing = false
    @State private var draft = ""

    var body: some View {
        if let source = model.comicCardSourceText {
            VStack(alignment: .leading, spacing: 8) {
                Text("识别出的原文")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Text(source)
                    .font(.callout)
                    .textSelection(.enabled)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityLabel("识别出的原文：\(source)")
                    .accessibilityIdentifier("comic-card-source")

                // Rows that wrap on a narrow card: every button whole, none
                // behind a sideways scroll.
                ReaderCardFlowLayout(spacing: 8, lineSpacing: 8) {
                    chip("改字", systemImage: "pencil", identifier: "comic-card-correct") {
                        draft = source
                        isEditing = true
                    }
                    .accessibilityHint("改正识别错的字，改好后重新翻译")
                    chip("这不是字", systemImage: "xmark.circle", identifier: "comic-card-not-text") {
                        model.markComicBlockNotText()
                    }
                    .accessibilityHint("记住这里不是字，以后点到这里直接翻页")
                    chip("让 AI 看图", systemImage: "eye", identifier: "comic-card-ai-vision") {
                        model.askAIToReadComicBlock()
                    }
                    .disabled(model.currentComicVision?.phase == .loading)
                    .accessibilityHint("把这一块的图发给你设置的 AI 模型，让它读字并翻译")
                }

                visionContent

                Divider()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .alert("改正原文", isPresented: $isEditing) {
                TextField("原文", text: $draft)
                Button("取消", role: .cancel) {}
                Button("重新翻译") {
                    model.correctComicReading(draft)
                }
            } message: {
                Text("改好的原文会记在这本书里，下次点到这里直接用。")
            }
        }
    }

    @ViewBuilder
    private var visionContent: some View {
        switch model.currentComicVision?.phase {
        case nil:
            EmptyView()
        case .loading?:
            HStack(spacing: 8) {
                ProgressView()
                    .controlSize(.small)
                Text("AI 正在看图…")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            .accessibilityElement(children: .combine)
        case let .answer(answer)?:
            VStack(alignment: .leading, spacing: 6) {
                if !answer.source.isEmpty {
                    labeled("AI 读出的原文", answer.source)
                }
                labeled("AI 译文", answer.translation)
                if let note = answer.note {
                    labeled("说明", note)
                }
                if !answer.source.isEmpty, answer.source != model.comicCardSourceText {
                    Button {
                        model.correctComicReading(answer.source)
                    } label: {
                        Label("用 AI 读出的原文重新翻译", systemImage: "arrow.triangle.2.circlepath")
                            .font(.footnote)
                    }
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier("comic-card-ai-vision-adopt")
                }
            }
            .padding(10)
            .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .accessibilityIdentifier("comic-card-ai-vision-answer")
        case let .failure(message)?:
            Text(message)
                .font(.footnote)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("comic-card-ai-vision-failure")
        }
    }

    private func labeled(_ title: String, _ text: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.caption2)
                .foregroundStyle(.secondary)
            Text(text)
                .font(.callout)
                .textSelection(.enabled)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }

    private func chip(
        _ title: String,
        systemImage: String,
        identifier: String,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Label(title, systemImage: systemImage)
                .font(.footnote)
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
        .controlSize(.small)
        .accessibilityIdentifier(identifier)
    }
}

/// Inline dictionary view on a comic sound-effect card, with a shortcut to the
/// full 语境查词 sheet, matching Android 1:1.
struct ReaderComicSoundLookupView: View {
    let lookup: ReaderComicSoundLookup
    let onOpenContextualLookup: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(lookup.headword)
                    .font(.headline.weight(.semibold))
                    .textSelection(.enabled)
                if let reading = lookup.reading, !reading.isEmpty, reading != lookup.headword {
                    Text(reading)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                }
            }
            ForEach(Array(lookup.definitions.enumerated()), id: \.offset) { _, definition in
                Text("· \(definition)")
                    .font(.body)
                    .lineSpacing(4)
                    .textSelection(.enabled)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Button(action: onOpenContextualLookup) {
                Label("语境查词", systemImage: "character.book.closed")
                    .font(.footnote)
            }
            .buttonStyle(.bordered)
            .buttonBorderShape(.capsule)
            .controlSize(.small)
            .padding(.top, 2)
            .accessibilityIdentifier("comic-card-open-lookup")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Book-scoped comic settings: page direction and resetting learned corrections / not-text marks.
struct ReaderComicBookSettingsRows: View {
    let model: EPUBReaderViewModel

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("翻页方向")
                .font(.subheadline.weight(.semibold))
            JerreaderPillPicker(
                options: ComicReadingDirection.allCases.map { direction in
                    JerreaderPillPicker<ComicReadingDirection>.Option(
                        value: direction,
                        title: direction.title,
                        identifier: "comicDirection-\(direction.rawValue)"
                    )
                },
                selection: Binding(
                    get: { model.comicReadingDirection ?? .rightToLeft },
                    set: { model.setComicDirection($0) }
                )
            )
            Text("只对这本漫画生效。点屏幕左右边缘也能翻页；点对白、旁白或拟声词就在本机识字并翻译，长按后拖出一个框可以只框住要翻的字。")
                .font(.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .readerSettingsRow()

        if model.comicHasLearnedChanges {
            ReaderSettingsDivider()
            Button(role: .destructive) {
                model.resetComicLearnedChanges()
            } label: {
                HStack {
                    Text("重置本书改字与误标记录")
                    Spacer()
                    Image(systemName: "arrow.counterclockwise")
                        .font(.footnote)
                }
            }
            .readerSettingsRow()
        }
    }
}

/// App-wide comic defaults: background balloon prescan and dashed balloon markers.
struct ReaderComicDefaultSettingsRows: View {
    let model: EPUBReaderViewModel
    @AppStorage(ComicReaderDefaults.prescanKey) private var prescansBalloons = true
    @AppStorage(ComicReaderDefaults.markersKey) private var showsMarkers = false

    var body: some View {
        VStack(alignment: .leading, spacing: JerreaderSpacing.xs) {
            Toggle("翻到一页先读出气泡", isOn: $prescansBalloons)
            note("在本机后台读这一页的对白，点的时候更快，也能把前后几句当作语境。关掉后只在点的时候识字。")
        }
        .readerSettingsRow()

        ReaderSettingsDivider()

        VStack(alignment: .leading, spacing: JerreaderSpacing.xs) {
            Toggle("用虚线框标出读到的气泡", isOn: $showsMarkers)
                .disabled(!prescansBalloons)
                .onChange(of: showsMarkers) {
                    model.comicMarkersChanged()
                }
            note("需要先打开上一项。")
        }
        .readerSettingsRow()
    }

    private func note(_ text: String) -> some View {
        Text(text)
            .font(.caption)
            .foregroundStyle(.secondary)
            .fixedSize(horizontal: false, vertical: true)
    }
}
