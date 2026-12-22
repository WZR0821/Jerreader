import SwiftUI
import UIKit

// 漫画的卡片和设置（2.2.0）。

/// What 让 AI 看图 brought back (2.2.0), under the translation of a comic
/// card. Since 2.2.3 the card shows only the translation; since 2.5.0 the
/// 更多 menu holds 让 AI 看图, 这不是字, 只读到部分 and 查词典, and since
/// 2.6.0 what was read off the page shows under 原文 beside 关闭, with
/// 注音 and 修订 (`ReaderComicSourceSection`). The answer shows
/// here once asked for, as an inset panel (DESIGN_2.0 §9.8): its reading
/// goes to 原文修订 through 填入原文修订 and is kept only once confirmed.
struct ReaderComicVisionAnswer: View {
    @Environment(\.colorScheme) private var colorScheme
    let model: EPUBReaderViewModel
    /// 填入原文修订: 原文修订 opens with the reading filled in.
    let onFillRevision: (String) -> Void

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
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
            .background(panelFill, in: panelShape)
            .accessibilityElement(children: .combine)
        case let .answer(answer)?:
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 4) {
                    Image(systemName: "eye")
                        .font(.caption.weight(.semibold))
                    JerreaderEyebrow(text: "AI 看图")
                }
                .foregroundStyle(JerreaderTheme.accent)
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isHeader)
                if !answer.source.isEmpty {
                    labeled("读出的原文", answer.source, language: model.comicSourceLanguage)
                }
                labeled("AI 译文", answer.translation, language: nil)
                if let note = answer.note {
                    Text(note)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if !answer.source.isEmpty, answer.source != model.comicCardSourceText {
                    Button {
                        onFillRevision(answer.source)
                    } label: {
                        HStack(spacing: 4) {
                            Image(systemName: "pencil")
                                .font(.footnote.weight(.semibold))
                            Text("填入原文修订")
                        }
                    }
                    .buttonStyle(ReaderCardTextButtonStyle())
                    .accessibilityHint("把 AI 读出的原文填进原文修订，确认后再重新翻译")
                    .accessibilityIdentifier("comic-card-ai-vision-adopt")
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(panelFill, in: panelShape)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("comic-card-ai-vision-answer")
        case let .failure(message)?:
            VStack(alignment: .leading, spacing: 6) {
                Text(message)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Button {
                    model.askAIToReadComicBlock()
                } label: {
                    HStack(spacing: 4) {
                        JerreaderSymbol(name: "arrow.clockwise", size: 13)
                        Text("重试")
                    }
                }
                .buttonStyle(ReaderCardTextButtonStyle())
                .accessibilityIdentifier("comic-card-ai-vision-retry")
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(panelFill, in: panelShape)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("comic-card-ai-vision-failure")
        }
    }

    /// 14pt corners, 12pt inside (§9.8).
    private var panelShape: RoundedRectangle {
        RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous)
    }

    private var panelFill: Color {
        colorScheme == .dark
            ? Color.primary.opacity(0.06)
            : JerreaderTheme.mutedSurface.opacity(0.55)
    }

    private func labeled(_ title: String, _ text: String, language: LanguageCode?) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.caption)
                .foregroundStyle(.secondary)
            Text(text)
                .font(.subheadline)
                .typesettingLanguage(ReaderCardTypesetting.language(language), isEnabled: language != nil)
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
        VStack(spacing: 0) {
            // Keep the crop outside the translucent navigation bar, even
            // when a tall speech bubble is scrolled in the medium sheet.
            HStack {
                Text("原图")
                    .font(.headline)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button("完成", action: onDone)
                    .frame(minWidth: 44, minHeight: 44)
            }
            .padding(.horizontal)
            .padding(.top, 8)
            Divider()
            Image(uiImage: item.image)
                .resizable()
                .scaledToFit()
                .padding()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .accessibilityLabel("这一块的原图")
        }
        .jerreaderPageSheet(expandable: true)
        .accessibilityIdentifier("comic-card-block-image")
    }
}

/// Inline dictionary view on a comic sound-effect card, matching Android
/// 1:1. The full lookup sheet (语境查词) opens from 更多 › 查词典 (2.5.0).
/// 2.6.0 (DESIGN_2.0 §9.8): a dictionary entry, the headword first — 20pt
/// semibold set in Japanese with its reading (15pt secondary) on the same
/// baseline, then the senses at 16pt behind hanging 5pt dots, 6pt apart.
struct ReaderComicSoundLookupView: View {
    let lookup: ReaderComicSoundLookup

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(lookup.headword)
                    .font(.title3.weight(.semibold))
                    .typesettingLanguage(ReaderCardTypesetting.language(.japanese))
                    .textSelection(.enabled)
                if let reading = lookup.reading, !reading.isEmpty, reading != lookup.headword {
                    Text(reading)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .typesettingLanguage(ReaderCardTypesetting.language(.japanese))
                        .textSelection(.enabled)
                }
            }
            ForEach(Array(lookup.definitions.enumerated()), id: \.offset) { _, definition in
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Circle()
                        .fill(.tertiary)
                        .frame(width: 5, height: 5)
                        // The dot sits at the middle of the x-height.
                        .alignmentGuide(.firstTextBaseline) { _ in 8 }
                        .accessibilityHidden(true)
                    Text(definition)
                        .font(.callout)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Book-scoped comic settings: page direction and resetting 原文修订 / not-text marks.
struct ReaderComicBookSettingsRows: View {
    @AppStorage("reader.turnEffect") private var turnEffect = 1
    let model: EPUBReaderViewModel

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            // 2.6.0: 竖向条漫 is the third way to read, so 翻页方向 became 阅读方式.
            Text("阅读方式")
                .font(.subheadline.weight(.semibold))
            JerreaderPillPicker(
                options: ComicReadingDirection.allCases.map { direction in
                    JerreaderPillPicker<ComicReadingDirection>.Option(
                        value: direction,
                        title: direction.shortTitle,
                        identifier: "comicDirection-\(direction.rawValue)"
                    )
                },
                selection: Binding(
                    get: { model.comicReadingDirection ?? .rightToLeft },
                    set: { model.setComicDirection($0) }
                )
            )
            Picker("翻页效果", selection: $turnEffect) {
                Text("无动画").tag(0)
                Text("滑动").tag(1)
                Text("仿真翻页").tag(2)
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("comic-paper-turn")
            Text("重开漫画或图片 PDF 后生效。条漫、减少动态效果和低电量模式使用普通翻页。")
                .font(.caption).foregroundStyle(.secondary)
            Text(Self.note(for: model.comicReadingDirection ?? .rightToLeft))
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
                    Text("重置本书原文修订与误标记录")
                    Spacer()
                    Image(systemName: "arrow.counterclockwise")
                        .font(.footnote)
                }
            }
            .readerSettingsRow()
        }
    }

    /// What the chosen way of reading does; Android shows the same words.
    static func note(for direction: ComicReadingDirection) -> String {
        let reading = "点对白、旁白或拟声词就在本机识字并翻译；长按文字选一个词或一行，拖动两端调整；长按空白处可以拖出一个框，只框住要翻的字。"
        switch direction {
        case .webtoon:
            return "只对这本漫画生效。页面按屏宽上下相接，上下滑动连续阅读；点空白处显示或隐藏工具栏；" + reading
        case .rightToLeft, .leftToRight:
            return "只对这本漫画生效。点屏幕左右边缘也能翻页；" + reading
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

// MARK: - 原文修订 (2.6.0)

/// A small label in the card's 原文 section (2.6.0, DESIGN_2.0 §9.8): 11pt
/// semibold in the primary colour at 75% on a tinted capsule 18pt high, so
/// gold or jade only ever colour the ground, never the small text.
struct ReaderCardTag: View {
    let text: String
    let fill: Color

    var body: some View {
        Text(text)
            .font(.caption2.weight(.semibold))
            .foregroundStyle(Color.primary.opacity(0.75))
            .lineLimit(1)
            .fixedSize()
            .padding(.horizontal, 6)
            .frame(height: 18)
            .background(fill, in: Capsule())
    }
}

/// 原文 under a comic card's translation (2.6.0, DESIGN_2.0 §9.8), opened
/// by 原文 in the header: a hairline, the small title 原文 with 只读到部分 /
/// 已修订 / 拟声词 labels, the reading as read off the page (or revised),
/// set in its language over as many lines as it takes, then 注音 (kana
/// over it, from the same readings as the book card's 原文注音) and 修订.
/// In 修订 the reading gives way to `editor` (原文修订, or 输入原文 for
/// 手输) with 取消 beside 重新翻译. The card scrolls it within its
/// usual maximum height.
struct ReaderComicSourceSection<Editor: View>: View {
    @Environment(\.colorScheme) private var colorScheme
    let source: String
    let language: LanguageCode?
    let isPartial: Bool
    let isRevised: Bool
    let isSoundEffect: Bool
    /// 注音 is offered for a Japanese reading.
    let offersFurigana: Bool
    let showsFurigana: Bool
    let isRevising: Bool
    /// 语言 under the reading (2.9.0); nil shows no row.
    let languages: ReaderCardLanguageControls?
    let onToggleFurigana: () -> Void
    let onRevise: () -> Void
    /// 原文点词对照 (2.10.0): a tap on a word of the reading finds it in the
    /// translation. nil: the reading takes no taps.
    let alignment: TapWordAlignmentController?
    let editor: Editor

    init(
        source: String,
        language: LanguageCode?,
        isPartial: Bool,
        isRevised: Bool,
        isSoundEffect: Bool,
        offersFurigana: Bool,
        showsFurigana: Bool,
        isRevising: Bool,
        languages: ReaderCardLanguageControls? = nil,
        alignment: TapWordAlignmentController? = nil,
        onToggleFurigana: @escaping () -> Void,
        onRevise: @escaping () -> Void,
        @ViewBuilder editor: () -> Editor
    ) {
        self.source = source
        self.language = language
        self.isPartial = isPartial
        self.isRevised = isRevised
        self.isSoundEffect = isSoundEffect
        self.offersFurigana = offersFurigana
        self.showsFurigana = showsFurigana
        self.isRevising = isRevising
        self.languages = languages
        self.alignment = alignment
        self.onToggleFurigana = onToggleFurigana
        self.onRevise = onRevise
        self.editor = editor()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Divider()
                .padding(.horizontal, 16)
            VStack(alignment: .leading, spacing: 8) {
                if isRevising {
                    editor
                } else {
                    titleRow
                    reading
                    if let hint = alignment?.noCorrespondenceHint {
                        Text(hint)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .transition(.opacity)
                            .accessibilityIdentifier("alignment-no-correspondence")
                    }
                    if let languages {
                        ReaderCardLanguageRow(controls: languages)
                    }
                    actions
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 10)
            .padding(.bottom, 14)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("translation-card-source-section")
    }

    private var titleRow: some View {
        HStack(spacing: 6) {
            Text("原文")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)
                .accessibilityAddTraits(.isHeader)
            if isSoundEffect {
                ReaderCardTag(text: "拟声词", fill: Color.primary.opacity(0.06))
            }
            if isPartial {
                ReaderCardTag(text: "只读到部分", fill: JerreaderTheme.gold.opacity(colorScheme == .dark ? 0.20 : 0.16))
            }
            if isRevised {
                ReaderCardTag(text: "已修订", fill: JerreaderTheme.jade.opacity(colorScheme == .dark ? 0.18 : 0.14))
            }
            Spacer(minLength: 8)
        }
        .frame(minHeight: 18)
    }

    @ViewBuilder
    private var reading: some View {
        let highlights = alignment?.sourceRange.map { [NSRange(location: $0.start, length: $0.end - $0.start)] } ?? []
        let onTap: ((Int?) -> Void)? = alignment.map { controller in { controller.tapSource(utf16Offset: $0) } }
        let onCompare: ((NSRange) -> Void)? = alignment.map { controller in { controller.compare(selection: $0) } }
        if showsFurigana, offersFurigana {
            JapaneseFuriganaText(
                text: source,
                identifier: "translation-card-source-furigana",
                highlightRanges: highlights,
                onTapOffset: onTap,
                onCompare: onCompare
            )
        } else {
            // 2.8.0: justified, and a long press selects any part.
            JerreaderParagraphText(
                text: source,
                language: language,
                lineSpacing: 3,
                accessibilityText: "原文：\(source)",
                identifier: "translation-card-source-text",
                highlightRanges: highlights,
                onTapOffset: onTap,
                onCompare: onCompare
            )
        }
#if DEBUG
        if let alignment, ProcessInfo.processInfo.arguments.contains("--jerreader-mock-alignment-ui-test") {
            // What the UI test reads: the words found, the requests sent and the last one's text.
            Color.clear
                .frame(width: 1, height: 1)
                .accessibilityElement()
                .accessibilityLabel(alignment.diagnostic)
                .accessibilityIdentifier("alignment-diagnostic")
        }
#endif
    }

    private var actions: some View {
        HStack(spacing: 20) {
            if offersFurigana {
                Button(action: onToggleFurigana) {
                    HStack(spacing: 4) {
                        Image(systemName: "textformat.size.smaller")
                            .font(.footnote.weight(.semibold))
                        Text("注音")
                    }
                }
                .buttonStyle(ReaderCardTextButtonStyle(isOn: showsFurigana))
                .accessibilityValue(showsFurigana ? "已打开" : "已关闭")
                .accessibilityHint("给原文加上假名注音")
                .accessibilityAddTraits(showsFurigana ? .isSelected : [])
                .accessibilityIdentifier("translation-card-source-furigana-toggle")
            }
            Button(action: onRevise) {
                HStack(spacing: 4) {
                    Image(systemName: "pencil")
                        .font(.footnote.weight(.semibold))
                    Text("修订")
                }
            }
            .buttonStyle(ReaderCardTextButtonStyle())
            .accessibilityLabel("原文修订")
            .accessibilityHint("改正识别错的字，改好后重新翻译")
            .accessibilityIdentifier("translation-card-source-revise")
        }
    }
}

/// What the card's 语言 row shows and does (2.9.0, docs/SPEC_2.9.0.md section
/// 3): 源语言 and 目标语言 of this one card. The model keeps the choice; the
/// row only asks for it.
struct ReaderCardLanguageControls {
    let sourceChoice: TranslationSourceLanguageChoice
    /// The language 自动 came out as, for 「自动（日语）」.
    let detected: LanguageCode?
    let target: LanguageCode
    /// 本书都用这个源语言 is offered (a comic card whose language is not the book's).
    let offersBookWideSource: Bool
    let onChooseSource: (TranslationSourceLanguageChoice) -> Void
    let onChooseTarget: (LanguageCode) -> Void
    let onUseForBook: () -> Void
}

/// 语言  [源语言 ⌄] → [目标语言 ⌄]: two system menus under the reading. A
/// card too narrow for one line puts the menus on a second one.
struct ReaderCardLanguageRow: View {
    let controls: ReaderCardLanguageControls

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    title
                    menus
                    Spacer(minLength: 0)
                }
                .fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading, spacing: 4) {
                    title
                    menus
                }
                .fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading, spacing: 4) {
                    title
                    sourceMenu
                    targetMenu
                }
            }
            if controls.offersBookWideSource {
                Button(action: controls.onUseForBook) {
                    HStack(spacing: 4) {
                        Image(systemName: "books.vertical")
                            .font(.footnote.weight(.semibold))
                        Text("本书都用这个源语言")
                    }
                }
                .buttonStyle(ReaderCardTextButtonStyle())
                .accessibilityHint("以后这本漫画都按这个语言识字和翻译")
                .accessibilityIdentifier("translation-card-source-language-book")
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("translation-card-language-row")
    }

    private var title: some View {
        Text("语言")
            .font(.caption.weight(.semibold))
            .foregroundStyle(.primary)
            .accessibilityHidden(true)
    }

    private var menus: some View {
        HStack(spacing: 6) {
            sourceMenu
            Image(systemName: "arrow.right")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.primary)
                .accessibilityHidden(true)
            targetMenu
        }
    }

    private var sourceLabel: String {
        ReaderCardLanguage.sourceLabel(choice: controls.sourceChoice, detected: controls.detected)
    }

    private var sourceMenu: some View {
        Menu {
            Picker(
                "源语言",
                selection: Binding(
                    get: { controls.sourceChoice },
                    set: { controls.onChooseSource($0) }
                )
            ) {
                ForEach(ReaderCardLanguage.sourceChoices) { choice in
                    Text(ReaderCardLanguage.menuTitle(for: choice)).tag(choice)
                }
            }
        } label: {
            menuCapsule(sourceLabel)
        }
        .accessibilityLabel("源语言")
        .accessibilityValue(sourceLabel)
        .accessibilityHint("改了就重新翻译这一张卡")
        .accessibilityIdentifier("translation-card-source-language")
    }

    private var targetMenu: some View {
        Menu {
            Picker(
                "目标语言",
                selection: Binding(
                    get: { controls.target },
                    set: { controls.onChooseTarget($0) }
                )
            ) {
                ForEach(ReaderCardLanguage.targetLanguages, id: \.self) { language in
                    Text(ReaderCardLanguage.targetLabel(language)).tag(language)
                }
            }
        } label: {
            menuCapsule(ReaderCardLanguage.targetLabel(controls.target))
        }
        .accessibilityLabel("目标语言")
        .accessibilityValue(ReaderCardLanguage.targetLabel(controls.target))
        .accessibilityHint("改了就重新翻译这一张卡")
        .accessibilityIdentifier("translation-card-target-language")
    }

    /// The text colour at 6%, as the header's circles and 原文.
    private func menuCapsule(_ text: String) -> some View {
        HStack(spacing: 4) {
            Text(text)
                .font(.footnote.weight(.medium))
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            Image(systemName: "chevron.down")
                .font(.system(size: 9, weight: .bold))
        }
        .foregroundStyle(Color.primary)
        .padding(.horizontal, 10)
        .frame(minHeight: 30)
        .background(Color.primary.opacity(0.06), in: Capsule())
        .contentShape(Capsule())
    }
}

/// The language the card sets a reading in (2.6.0), so kanji take their
/// Japanese forms rather than falling back to the Chinese ones.
enum ReaderCardTypesetting {
    /// Japanese when the language is not known (a comic's default).
    static func language(_ code: LanguageCode?) -> Locale.Language {
        Locale.Language(identifier: (code ?? .japanese).rawValue)
    }
}

/// 修订 in the card's 原文 section (原文修订, or 输入原文 for 手输; 2.6.0,
/// DESIGN_2.0 §9.8): the block's picture, the field (17pt, set in the
/// reading's language, 2–5 lines) and, under it, what happens to the text
/// beside the one filled button. The field takes focus once the editor has
/// faded in (0.2s). What does not fit above the keyboard goes in order:
/// the picture (to a 查看原图 link), the field's second line; with even
/// less room the reader uses the dialog (`ReaderComicSourceEditorPlan.make`
/// returns nil). The section around it pads it.
struct ReaderComicSourceEditor: View {
    @Environment(\.colorScheme) private var colorScheme
    @ScaledMetric(relativeTo: .body) private var lineHeight: CGFloat = 22
    let revision: ReaderComicSourceRevision
    let language: LanguageCode?
    let maximumCardHeight: CGFloat
    /// The block's picture, when there is one to show.
    let picture: UIImage?
    let onDraftChange: (String) -> Void
    let onCommit: (String) -> Void
    let onCancelRevision: () -> Void
    let onShowPicture: () -> Void
    @State private var draft: String
    @FocusState private var isFocused: Bool

    init(
        revision: ReaderComicSourceRevision,
        startingText: String,
        language: LanguageCode?,
        maximumCardHeight: CGFloat,
        picture: UIImage?,
        onDraftChange: @escaping (String) -> Void,
        onCommit: @escaping (String) -> Void,
        onCancelRevision: @escaping () -> Void,
        onShowPicture: @escaping () -> Void
    ) {
        self.revision = revision
        self.language = language
        self.maximumCardHeight = maximumCardHeight
        self.picture = picture
        self.onDraftChange = onDraftChange
        self.onCommit = onCommit
        self.onCancelRevision = onCancelRevision
        self.onShowPicture = onShowPicture
        _draft = State(initialValue: startingText)
    }

    var body: some View {
        let plan = ReaderComicSourceEditorPlan.make(
            maximumCardHeight: maximumCardHeight,
            lineHeight: lineHeight,
            hasPicture: picture != nil,
            isVertical: revision.isVertical
        ) ?? ReaderComicSourceEditorPlan.smallest
        VStack(alignment: .leading, spacing: 8) {
            if let strip = plan.pictureHeight, let picture {
                pictureStrip(picture, height: strip)
            }

            field(lines: plan.lines)

            if plan.showsPictureLink {
                Button(action: onShowPicture) {
                    HStack(spacing: 4) {
                        JerreaderSymbol(name: "photo", size: 13)
                        Text("查看原图")
                    }
                }
                .buttonStyle(ReaderCardTextButtonStyle())
                .accessibilityIdentifier("translation-card-source-picture-link")
            }

            Text(revision.note)
                .font(.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 16) { revisionActions }.fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .trailing, spacing: 12) { revisionActions }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
            .frame(minHeight: 32)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task {
            // Focus once the editor has faded in, so the keyboard does not
            // rise under an animation that is still running.
            try? await Task.sleep(for: .milliseconds(200))
            guard !Task.isCancelled else { return }
            isFocused = true
        }
    }

    @ViewBuilder
    private var revisionActions: some View {
        Button("取消", action: onCancelRevision)
            .buttonStyle(ReaderCardTextButtonStyle())
            .accessibilityLabel("取消修订")
            .accessibilityIdentifier("translation-card-source-cancel")
        Button(revision.commitTitle) {
            commit()
        }
        .buttonStyle(ReaderCardProminentButtonStyle())
        .disabled(!canCommit)
        .accessibilityIdentifier("translation-card-source-commit")
    }

    private var canCommit: Bool {
        ReaderComicSourceRevision.canCommit(draft, original: revision.original)
    }

    private func commit() {
        guard canCommit else { return }
        isFocused = false
        onCommit(draft)
    }

    private func pictureStrip(_ image: UIImage, height: CGFloat) -> some View {
        Button(action: onShowPicture) {
            Image(uiImage: image)
                .resizable()
                .scaledToFit()
                .frame(maxWidth: .infinity, maxHeight: height)
                .frame(height: height)
                .background(JerreaderTheme.mutedSurface)
                .clipShape(RoundedRectangle(cornerRadius: JerreaderRadius.small, style: .continuous))
        }
        .buttonStyle(JerreaderPressButtonStyle())
        .accessibilityLabel("这一块的原图")
        .accessibilityHint("轻点放大查看")
        .accessibilityIdentifier("translation-card-source-picture")
    }

    private func field(lines: ClosedRange<Int>) -> some View {
        let shape = RoundedRectangle(cornerRadius: JerreaderRadius.control, style: .continuous)
        return TextField("输入气泡里的字", text: $draft, axis: .vertical)
            .font(.body)
            .typesettingLanguage(ReaderCardTypesetting.language(language))
            .lineLimit(lines)
            .submitLabel(.go)
            .focused($isFocused)
            .onSubmit(commit)
            .onChange(of: draft) { old, new in
                // A field that grows downwards takes Return as a new line:
                // a Return typed at the end is 重新翻译, and pasted line
                // breaks become spaces (a reading is one line).
                guard new.contains("\n") else {
                    onDraftChange(new)
                    return
                }
                let joined = new.replacingOccurrences(of: "\n", with: "")
                if joined == old {
                    draft = old
                    commit()
                } else {
                    draft = new.replacingOccurrences(of: "\n", with: " ")
                    onDraftChange(draft)
                }
            }
            .padding(.vertical, 10)
            .padding(.horizontal, 12)
            .background(fieldFill, in: shape)
            .overlay {
                shape
                    .strokeBorder(
                        isFocused ? JerreaderTheme.accent : JerreaderTheme.line,
                        lineWidth: isFocused ? 1.5 : 1
                    )
                    .allowsHitTesting(false)
            }
            .accessibilityLabel(revision.title)
            .accessibilityIdentifier("translation-card-source-editor")
    }

    /// The field sinks one level under the card: white on light paper, the
    /// page's paper under the raised dark card.
    private var fieldFill: Color {
        colorScheme == .dark ? JerreaderTheme.paper : JerreaderTheme.raisedPaper
    }
}

/// What 修订 shows for the room it has (2.6.0, DESIGN_2.0 §9.8): the card
/// is at most `maximumCardHeight`, and the 原文 section in 修订 has to fit
/// in it under the 44pt header (the translation above scrolls away). Per
/// card height: header 44 + the section's hairline, revision note and gaps 36.5
/// + its bottom 14, then the strip and 8, the field (2 lines: 64; 1 line:
/// 42), 查看原图 and 8, 8 and the 32pt row with 取消 and 重新翻译.
struct ReaderComicSourceEditorPlan: Equatable {
    /// The picture strip's height; nil without one.
    var pictureHeight: CGFloat?
    /// 查看原图 under the field, for a picture with no room for its strip.
    var showsPictureLink: Bool
    var lines: ClosedRange<Int>

    /// The card with the strip (56 high).
    static let withPicture: CGFloat = 264
    /// A vertical block's taller strip (80 high).
    static let withTallPicture: CGFloat = 288
    /// A two-line field and nothing above it.
    static let twoLines: CGFloat = 200
    /// The link to the picture under a two-line field.
    static let twoLinesWithLink: CGFloat = 228
    /// A one-line field; below this the dialog is used.
    static let oneLine: CGFloat = 178

    static let smallest = ReaderComicSourceEditorPlan(pictureHeight: nil, showsPictureLink: false, lines: 1 ... 1)

    /// Nil when even a one-line field does not fit: then the dialog.
    static func make(
        maximumCardHeight height: CGFloat,
        lineHeight: CGFloat,
        hasPicture: Bool,
        isVertical: Bool
    ) -> ReaderComicSourceEditorPlan? {
        // Each extra line the field may grow to beyond its first two.
        func lines(above floor: CGFloat) -> ClosedRange<Int> {
            let extra = Int(max(height - floor, 0) / max(lineHeight, 1))
            return 2 ... min(5, 2 + extra)
        }
        if hasPicture, isVertical, height >= withTallPicture {
            return ReaderComicSourceEditorPlan(pictureHeight: 80, showsPictureLink: false, lines: lines(above: withTallPicture))
        }
        if hasPicture, height >= withPicture {
            return ReaderComicSourceEditorPlan(pictureHeight: 56, showsPictureLink: false, lines: lines(above: withPicture))
        }
        if hasPicture, height >= twoLinesWithLink {
            return ReaderComicSourceEditorPlan(pictureHeight: nil, showsPictureLink: true, lines: lines(above: twoLinesWithLink))
        }
        if height >= twoLines {
            return ReaderComicSourceEditorPlan(pictureHeight: nil, showsPictureLink: false, lines: lines(above: twoLines))
        }
        if height >= oneLine {
            return smallest
        }
        return nil
    }
}
