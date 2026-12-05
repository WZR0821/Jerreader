import SwiftUI
import UIKit

// 漫画的卡片和设置（2.2.0）。

/// What 让 AI 看图 brought back (2.2.0), under the translation of a comic
/// card. Since 2.2.3 the card shows only the translation; since 2.5.0 what
/// was read off the page is the caption's 原文 (the small line at the top),
/// and 改字, 让 AI 看图, 这不是字, 只读到部分 and 查词典 are in its 更多
/// menu (`ReaderTranslationOverlay`). The answer shows here once asked for.
struct ReaderComicVisionAnswer: View {
    let model: EPUBReaderViewModel

    var body: some View {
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
            .frame(maxWidth: .infinity, alignment: .leading)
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
}

/// The block's picture, opened from 查看这一块原图 of a card read only in part.
struct ReaderComicBlockImage: Identifiable {
    let id = UUID()
    let image: UIImage
}

struct ReaderComicBlockImageSheet: View {
    let item: ReaderComicBlockImage
    let onDone: () -> Void

    var body: some View {
        NavigationStack {
            ScrollView([.horizontal, .vertical]) {
                Image(uiImage: item.image)
                    .resizable()
                    .scaledToFit()
                    .frame(minWidth: 320)
                    .padding()
            }
            .navigationTitle("原图")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成", action: onDone)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .accessibilityIdentifier("comic-card-block-image")
    }
}

/// Inline dictionary view on a comic sound-effect card, matching Android
/// 1:1. The full lookup sheet (语境查词) opens from 更多 › 查词典 (2.5.0).
struct ReaderComicSoundLookupView: View {
    let lookup: ReaderComicSoundLookup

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
            Text("只对这本漫画生效。点屏幕左右边缘也能翻页；点对白、旁白或拟声词就在本机识字并翻译；长按文字选一个词或一行，拖动两端调整；长按空白处可以拖出一个框，只框住要翻的字。")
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
                .onChange(of: prescansBalloons) {
                    model.comicMarkersChanged()
                }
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
