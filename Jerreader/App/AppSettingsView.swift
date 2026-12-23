import SwiftData
import SwiftUI
import UIKit

struct AppSettingsView: View {
    @ObservedObject var translationSettings: TranslationSettingsStore
    var resetCount = 0
    @State private var settingsPath = NavigationPath()
    @AppStorage(JerreaderThemePreferences.storageKey)
    private var themeColorRawValue = JerreaderThemeColorChoice.ocean.rawValue
    @AppStorage(ReaderAppearanceDefaults.themeKey)
    private var readerThemeRawValue = ReaderThemeChoice.light.rawValue
    @AppStorage(ReaderAppearanceDefaults.readingModeKey)
    private var readingModeRawValue = ReaderReadingMode.paginated.rawValue
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.colorScheme) private var colorScheme

    private var themeColor: JerreaderThemeColorChoice {
        JerreaderThemeColorChoice(rawValue: themeColorRawValue) ?? .ocean
    }

    /// The home page fills one screen exactly: its rows share whatever height
    /// a taller phone leaves over, so nothing scrolls and no gap is left above
    /// the tab bar. A system list cannot do that, so the groups are drawn here
    /// to look like one: each row reports its frame, and one paper card per
    /// group is drawn behind the rows. Large text or a short screen still scrolls.
    var body: some View {
        NavigationStack(path: $settingsPath) {
            OneScreenPage(identifier: "settingsHome") { size in
                // The margin the system gives a grouped list at this width.
                let margin: CGFloat = size.width >= 400 ? 20 : 16
                FillStack {
                    header
                    Group {
                        groupTitle("阅读")
                        row("界面主题", value: themeColor.title, icon: "PALETTE_FILLED",
                            tint: JerreaderTheme.accent(for: themeColor), id: "themeSettingsLink",
                            group: 0, position: .first, edge: margin)
                        row("默认阅读排版", value: readerDefaultsSummary, icon: "textformat.size",
                            tint: SettingsTint.reading, id: "readerDefaultsLink",
                            group: 0, position: .last, edge: margin)
                    }
                    Group {
                        groupTitle("翻译")
                        row("翻译与 AI", value: translationSettings.provider.title,
                            icon: "character.bubble.fill", tint: SettingsTint.translation,
                            id: "translationSettingsLink", group: 1, position: .first, edge: margin)
                        row("AI 大模型", value: aiModelsSummary, warn: aiModelsNeedKey, icon: "SPARKLES",
                            tint: SettingsTint.models, id: "aiModelsSettingsLink",
                            group: 1, position: .last, edge: margin)
                    }
                    Group {
                        groupTitle("数据与帮助")
                        row("备份与恢复", icon: "EXTERNAL_DRIVE_FILLED", tint: SettingsTint.backup,
                            id: "backupSettingsLink", group: 2, position: .first, edge: margin)
                        row("数据与隐私", icon: "HAND_FILLED", tint: SettingsTint.privacy,
                            id: "privacySettingsLink", group: 2, position: .middle, edge: margin)
                        row("操作指南", icon: "questionmark.circle", tint: SettingsTint.guide,
                            id: "guideSettingsLink", group: 2, position: .last, edge: margin)
                    }
                    credit
                }
                .backgroundPreferenceValue(SettingsGroupFrames.self) { groups in
                    SettingsGroupCards(groups: groups)
                }
                .padding(.horizontal, margin)
                .padding(.top, size.width < 600 ? 16 : 0)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .storePage(.settings)
            .navigationDestination(for: String.self) { route in
                switch route {
                case "themeSettingsLink": AppThemeColorSettingsView()
                case "readerDefaultsLink": GlobalReaderDefaultsView()
                case "translationSettingsLink": TranslationSettingsDetailView(
                                settings: translationSettings,
                                quickSentenceEnabled: quickSentenceBinding,
                                disablesTapPageTurnsDuringQuickTranslation:
                                    disablesTapPageTurnsDuringQuickTranslationBinding,
                                showsQuickSentenceToggle: true
                            )
                case "aiModelsSettingsLink": AIModelsView(store: translationSettings)
                case "backupSettingsLink": LibraryBackupSettingsView(translationSettings: translationSettings)
                case "privacySettingsLink": DataPrivacySettingsView()
                case "guideSettingsLink": AppGuideView()
                default: EmptyView()
                }
            }
        }
        .onChange(of: resetCount) { _, _ in
            if !settingsPath.isEmpty { settingsPath = NavigationPath() }
        }
        .tint(JerreaderTheme.accent(for: themeColor))
    }

    @Environment(\.storeReducedMotion) private var reduceMotion

    private var header: some View {
        HStack(spacing: 6) {
            VStack(alignment: .leading, spacing: 6) {
                Image("BrandMark").resizable().scaledToFill().frame(width: 36, height: 36)
                    .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                    .accessibilityHidden(true)
                Text("Jerreader").font(.headline).lineLimit(1).minimumScaleFactor(0.65)
            }.frame(maxWidth: .infinity, alignment: .leading)
            HStack(alignment: .bottom, spacing: 0) {
                ForEach(JerreaderThemeColorChoice.visible) { choice in
                    windowBook(choice)
                }
            }
            .overlay(alignment: .bottom) {
                Rectangle().fill(JerreaderTheme.line).frame(height: 3).offset(y: 3)
            }
        }
        .padding(.horizontal, 10).padding(.vertical, 9)
        .frame(maxHeight: .infinity)
        .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
        .sensoryFeedback(.selection, trigger: themeColorRawValue)
        .stretch(20)
    }

    private func windowBook(_ choice: JerreaderThemeColorChoice) -> some View {
        let picked = themeColor.canonical == choice
        let p = choice.storefront.palette(dark: colorScheme == .dark)
        return StoreThemeButton(choice: choice, isSelected: picked, apply: {
            themeColorRawValue = choice.rawValue
        }) {
            ZStack {
                (p.button.first ?? p.accent).storeColor
                if picked {
                    StoreThumbnail(choice: choice, cover: true)
                } else {
                    Text(choice.title.map { String($0) }.joined(separator: "\n"))
                        .font(.system(size: 14, weight: .semibold, design: .serif)).lineSpacing(2)
                        .foregroundStyle(p.buttonText.storeColor)
                }
                HStack(spacing: 0) {
                    LinearGradient(colors: [.black.opacity(0.18), .clear, .white.opacity(0.12), .clear],
                                   startPoint: .leading, endPoint: .trailing).frame(width: 6)
                    Spacer(minLength: 0)
                }
            }
            .frame(width: picked ? 78 : 33, height: 125)
            .clipShape(RoundedRectangle(cornerRadius: 3, style: .continuous))
            .frame(width: picked ? 84 : 44)
            .contentShape(Rectangle())
            .animation(reduceMotion ? nil : .easeInOut(duration: picked ? 0.52 : 0.42), value: picked)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("主题，\(choice.title)")
        .accessibilityAddTraits(picked ? .isSelected : [])
        .accessibilityIdentifier("window-theme-\(choice.rawValue)")
    }


    /// A group title, level with the icon tiles below it. On a taller phone it
    /// takes up to 8 pt more above itself, which separates the groups.
    private func groupTitle(_ title: String) -> some View {
        StoreGroupLabel(text: title)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
            .padding(.horizontal, 16).padding(.top, 12).padding(.bottom, 5)
            .accessibilityAddTraits(.isHeader)
            .stretch(8)
    }

    private var credit: some View {
        VStack(spacing: 5) {
            StoreGroupLabel(text: "Jerry Wong")
                .accessibilityIdentifier("developerCredit")
            Text("Jerreader \(versionText) 测试版").font(.caption).foregroundStyle(JerreaderTheme.text)
                .accessibilityIdentifier("appVersionLabel")
        }
        .frame(maxWidth: .infinity).padding(.top, 12).padding(.bottom, 8)
    }

    /// A row in the style of the system Settings app: coloured icon tile, title,
    /// and the current value on the trailing side.
    /// - Parameters:
    ///   - group: which paper card the row sits on.
    ///   - edge: the space after the chevron, which follows the page margin as in a system list.
    private func row(
        _ title: String, value: String? = nil, warn: Bool = false, icon: String, tint: Color,
        id: String, group: Int, position: GroupPosition, edge: CGFloat
    ) -> some View {
        // Large text puts the value under the title instead of squeezing both onto one line.
        let text = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2)) : AnyLayout(HStackLayout(spacing: 8))
        return NavigationLink(value: id) {
            HStack(spacing: 14) {
                JerreaderIconTile(systemImage: icon, tint: tint, size: 30)
                text {
                    Text(title).foregroundStyle(JerreaderTheme.text).layoutPriority(1)
                    if !typeSize.isAccessibilitySize { Spacer(minLength: 0) }
                    if let value {
                        Text(value).foregroundStyle(warn ? Color.orange : JerreaderTheme.secondaryText)
                            .lineLimit(typeSize.isAccessibilitySize ? nil : 2)
                            .truncationMode(.middle)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                JerreaderSymbol(name: "chevron.right", size: 16)
                    .foregroundStyle(Color(uiColor: .tertiaryLabel))
            }
            .padding(.leading, 16).padding(.trailing, edge).padding(.vertical, 7)
            // The row takes whatever height the page hands it.
            .frame(maxHeight: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(SettingsGroupRowStyle(position: position, separatorInset: 60))
        .accessibilityIdentifier(id)
        .anchorPreference(key: SettingsGroupFrames.self, value: .bounds) { [group: [$0]] }
        .stretch(22)
    }

    private var readerDefaultsSummary: String {
        let theme = ReaderThemeChoice(rawValue: readerThemeRawValue) ?? .light
        let mode = ReaderReadingMode(rawValue: readingModeRawValue) ?? .paginated
        return "\(theme.title) · \(mode.title)"
    }

    private var aiModelsHasKey: Bool {
        translationSettings.keyedProviderIDs.contains(translationSettings.aiProviders.activeID)
    }

    /// The provider in use, or 未设置 while it has no key.
    private var aiModelsSummary: String {
        let providers = translationSettings.aiProviders
        return aiModelsHasKey ? providers.displayName(for: providers.activeID) : "未设置"
    }

    /// Orange only when translation already depends on the missing key.
    private var aiModelsNeedKey: Bool {
        !aiModelsHasKey && translationSettings.provider == .directAPI
    }

    private var quickSentenceBinding: Binding<Bool> {
        Binding(
            get: { translationSettings.quickSentenceTranslationEnabled },
            set: { translationSettings.quickSentenceTranslationEnabled = $0 }
        )
    }

    private var disablesTapPageTurnsDuringQuickTranslationBinding: Binding<Bool> {
        Binding(
            get: {
                translationSettings.disablesTapPageTurnsDuringQuickTranslation
            },
            set: {
                translationSettings.disablesTapPageTurnsDuringQuickTranslation = $0
            }
        )
    }

    private var versionText: String {
        Bundle.main.object(
            forInfoDictionaryKey: "CFBundleShortVersionString"
        ) as? String ?? "—"
    }
}

/// The frames of the settings home rows, by group, so that one paper card can
/// be drawn behind each group.
private struct SettingsGroupFrames: PreferenceKey {
    static var defaultValue: [Int: [Anchor<CGRect>]] { [:] }

    static func reduce(value: inout [Int: [Anchor<CGRect>]], nextValue: () -> [Int: [Anchor<CGRect>]]) {
        value.merge(nextValue()) { $0 + $1 }
    }
}

/// One paper card per group of the settings home, behind its rows: paper,
/// a 0.75 pt hairline and, in light mode, the e1 shadow.
private struct SettingsGroupCards: View {
    let groups: [Int: [Anchor<CGRect>]]

    var body: some View {
        GeometryReader { proxy in
            ForEach(groups.keys.sorted(), id: \.self) { key in
                card(in: frame(of: key, in: proxy))
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private func frame(of key: Int, in proxy: GeometryProxy) -> CGRect {
        (groups[key] ?? []).reduce(CGRect.null) { $0.union(proxy[$1]) }
    }

    @ViewBuilder
    private func card(in frame: CGRect) -> some View {
        if !frame.isNull, frame.width > 0, frame.height > 0 {
            Color.clear
                .frame(width: frame.width, height: frame.height)
                .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card)
                .position(x: frame.midX, y: frame.midY)
        }
    }
}

/// A row of a settings home group. The group's card is drawn behind the rows,
/// so a row adds only its pressed tint and the hairline above it.
private struct SettingsGroupRowStyle: ButtonStyle {
    var position: GroupPosition
    /// Where the hairline above the row starts: level with the row's title.
    var separatorInset: CGFloat

    func makeBody(configuration: Configuration) -> some View {
        let top: CGFloat = position.roundsTop ? JerreaderRadius.card : 0
        let bottom: CGFloat = position.roundsBottom ? JerreaderRadius.card : 0
        configuration.label
            .background {
                UnevenRoundedRectangle(topLeadingRadius: top, bottomLeadingRadius: bottom,
                                       bottomTrailingRadius: bottom, topTrailingRadius: top,
                                       style: .continuous)
                    .fill(JerreaderTheme.text.opacity(configuration.isPressed ? 0.07 : 0))
            }
            .overlay(alignment: .top) {
                if !position.roundsTop { SettingsHairline().padding(.leading, separatorInset) }
            }
            // The tint comes at once and fades out after the finger lifts.
            .animation(configuration.isPressed ? nil : JerreaderMotion.quick, value: configuration.isPressed)
    }
}

/// A one-pixel line in the hairline colour.
private struct SettingsHairline: View {
    @Environment(\.displayScale) private var displayScale

    var body: some View {
        Rectangle().fill(JerreaderTheme.line).frame(height: 1 / max(displayScale, 1))
    }
}

/// 界面主题 (2.0.1). The page used to be one row of five swatches; it now
/// covers everything the app's own pages can be set to:
///
/// 1. 预览 — a small continue-reading card and two buttons in the chosen
///    colours, so a change shows before the reader leaves the page;
/// 2. 外观模式 — follow the system, or hold light or dark;
/// 3. 主题风格 — four storefronts. The chosen one carries a 2 pt
///    ring in its own colour and a check; the switch springs (`stateChange`)
///    and ticks (selection haptic);
/// 4. 背景质感 — scene artwork;
/// 5. 阅读纸张 — a way to 默认阅读排版, where the reader's paper is set. It is
///    a link rather than a control so that page's 同步应用到现有书籍 rule
///    stays the only way a paper reaches the books.
///
/// Android: `SettingsRoute.THEME` in `SettingsScreen.kt`, the same five blocks.
private struct AppThemeColorSettingsView: View {
    @AppStorage(JerreaderThemePreferences.storageKey)
    private var selectedRawValue = JerreaderThemeColorChoice.ocean.rawValue
    @AppStorage(JerreaderThemePreferences.appearanceModeKey)
    private var appearanceModeRawValue = JerreaderAppearanceMode.system.rawValue
    @AppStorage(JerreaderThemePreferences.backdropGlowKey)
    private var backdropGlow = true
    @AppStorage(ReaderAppearanceDefaults.themeKey)
    private var readerThemeRawValue = ReaderThemeChoice.light.rawValue
    @Environment(\.storeReducedMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize

    private var selected: JerreaderThemeColorChoice {
        (JerreaderThemeColorChoice(rawValue: selectedRawValue) ?? .ocean).canonical
    }

    private var appearanceMode: Binding<JerreaderAppearanceMode> {
        Binding(
            get: { JerreaderAppearanceMode(rawValue: appearanceModeRawValue) ?? .system },
            set: { appearanceModeRawValue = $0.rawValue }
        )
    }

    private static let swatchColumns = Array(repeating: GridItem(.flexible(), spacing: 0), count: 4)

    var body: some View {
        Form {
            Section {
                ThemePreviewCard(
                    choice: selected,
                    paper: ReaderThemeChoice(rawValue: readerThemeRawValue) ?? .light
                )
                    .listRowInsets(EdgeInsets(top: 14, leading: 14, bottom: 14, trailing: 14))
            } header: {
                Text("预览").settingsHeader()
            }

            Section {
                if typeSize.isAccessibilitySize {
                    // Large text: one row per mode, as the system lists them.
                    Picker("外观模式", selection: appearanceMode) {
                        ForEach(JerreaderAppearanceMode.allCases) { mode in
                            Text(mode.title).tag(mode)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } else {
                    JerreaderPillPicker(
                        options: JerreaderAppearanceMode.allCases.map { mode in
                            JerreaderPillPicker<JerreaderAppearanceMode>.Option(
                                value: mode,
                                title: mode.title,
                                identifier: "appearanceMode-\(mode.rawValue)"
                            )
                        },
                        selection: appearanceMode
                    )
                    .accessibilityElement(children: .contain)
                    .accessibilityLabel("外观模式")
                }
            } header: {
                Text("外观模式").settingsHeader()
            } footer: {
                Text("只影响书架、学习和设置等页面。阅读页的明暗跟随所选的阅读纸张。")
            }

            Section {
                if typeSize.isAccessibilitySize {
                    // Large text: one row per colour, so every name and detail fits.
                    ForEach(JerreaderThemeColorChoice.visible) { choice in
                        listRow(choice)
                    }
                } else {
                    LazyVGrid(columns: Self.swatchColumns, spacing: 14) {
                        ForEach(JerreaderThemeColorChoice.visible) { choice in
                            swatch(choice)
                        }
                    }
                    .padding(.vertical, 6)
                    .animation(JerreaderMotion.choose(JerreaderMotion.stateChange, reduceMotion: reduceMotion),
                               value: selectedRawValue)
                    .listRowInsets(EdgeInsets(top: 8, leading: 8, bottom: 8, trailing: 8))
                    VStack(alignment: .leading, spacing: 3) {
                        Text(selected.title).font(.headline)
                        Text(selected.detail).font(.subheadline).foregroundStyle(JerreaderTheme.secondaryText)
                    }
                    .padding(.vertical, 4)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("themeSelectedSummary")
                }
            } header: {
                Text("主题风格").settingsHeader()
            } footer: {
                Text("切换主题会同时改变场景、按钮和卡片的样式。")
            }

            Section {
                NavigationLink("招牌字体开源许可") {
                    StoreFontLicenses()
                }
                Toggle("背景质感", isOn: $backdropGlow)
                    .accessibilityIdentifier("themeBackdropGlow")
            } header: {
                Text("背景").settingsHeader()
            } footer: {
                Text("显示当前主题的场景和桌面。关闭后使用纯色背景。")
            }

            Section {
                NavigationLink {
                    GlobalReaderDefaultsView()
                } label: {
                    LabeledContent("阅读纸张") {
                        Text((ReaderThemeChoice(rawValue: readerThemeRawValue) ?? .light).title)
                    }
                }
                .accessibilityIdentifier("themeReaderPaperLink")
            } header: {
                Text("阅读页").settingsHeader()
            } footer: {
                Text("阅读页的纸张、字体和间距不随界面主题变化，在“默认阅读排版”里单独设置。")
            }
        }
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("界面主题")
        .navigationBarTitleDisplayMode(.inline)
        .tint(JerreaderTheme.accent(for: selected))
        .sensoryFeedback(.selection, trigger: selectedRawValue)
        .sensoryFeedback(.selection, trigger: backdropGlow)
    }

    /// A 44 pt colour circle inside a 54 pt ring, with the colour's name under it.
    private func swatch(_ choice: JerreaderThemeColorChoice) -> some View {
        let isSelected = choice == selected
        let tint = JerreaderTheme.accent(for: choice)
        return StoreThemeButton(choice: choice, isSelected: isSelected, apply: { select(choice) }) {
            VStack(spacing: 8) {
                ZStack {
                    Circle()
                        .strokeBorder(tint, lineWidth: 2)
                        .frame(width: 54, height: 54)
                        .scaleEffect(isSelected || reduceMotion ? 1 : 0.84)
                        .opacity(isSelected ? 1 : 0)
                    StoreThumbnail(choice: choice)
                        .overlay { Circle().strokeBorder(JerreaderTheme.text.opacity(0.08), lineWidth: 0.5) }
                    JerreaderSymbol(name: "checkmark", size: 20)
                        .foregroundStyle(JerreaderTheme.onPrimaryAction)
                        .frame(width: 28, height: 28).background(tint, in: Circle())
                        .scaleEffect(isSelected || reduceMotion ? 1 : 0.5)
                        .opacity(isSelected ? 1 : 0)
                }
                .frame(width: 54, height: 54)
                Text(choice.title)
                    .font(.caption.weight(isSelected ? .semibold : .regular))
                    .foregroundStyle(isSelected ? JerreaderTheme.text : JerreaderTheme.secondaryText)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.94))
        .accessibilityLabel("\(choice.title)，\(choice.detail)")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier("themeSwatch-\(choice.rawValue)")
    }

    /// The large-text row: swatch, name and detail, and the check on the chosen one.
    private func listRow(_ choice: JerreaderThemeColorChoice) -> some View {
        let isSelected = choice == selected
        let tint = JerreaderTheme.accent(for: choice)
        return StoreThemeButton(choice: choice, isSelected: isSelected, apply: { select(choice) }) {
            HStack(spacing: 14) {
                Circle()
                    .fill(tint)
                    .frame(width: 44, height: 44)
                    .overlay { Circle().strokeBorder(JerreaderTheme.text.opacity(0.08), lineWidth: 0.5) }
                    .padding(3)
                    .overlay { Circle().strokeBorder(tint, lineWidth: 2).opacity(isSelected ? 1 : 0) }
                VStack(alignment: .leading, spacing: 3) {
                    Text(choice.title).foregroundStyle(JerreaderTheme.text)
                    Text(choice.detail).font(.caption).foregroundStyle(JerreaderTheme.secondaryText)
                }
                Spacer(minLength: 0)
                if isSelected {
                    JerreaderSymbol(name: "checkmark", size: 20).foregroundStyle(tint)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier("themeSwatch-\(choice.rawValue)")
    }

    private func select(_ choice: JerreaderThemeColorChoice) {
        guard choice != selected else { return }
        selectedRawValue = choice.rawValue
    }
}

/// Where everything in the theme preview is drawn (2.10.0 R2, SPEC 3.8). Design
/// units: the preview is 344 wide (two panes of 168 and 8 between) and 190
/// high, and is scaled as a whole to the row, so Android draws the same
/// picture from this table (notes/R2-i-jia.md has it as a table of numbers).
/// A rect is x, y, width, height from the pane's top left.
enum ThemePreviewMetrics {
    static let paneWidth: CGFloat = 168
    static let paneHeight: CGFloat = 190
    static let paneGap: CGFloat = 8
    static let paneRadius: CGFloat = 16
    static var width: CGFloat { paneWidth * 2 + paneGap }

    // 书架 pane: the canvas, the large title, the 继续阅读 hero, three covers, the floating tab bar.
    static let titleOrigin = CGPoint(x: 14, y: 12)
    static let titleSize: CGFloat = 22
    static let hero = CGRect(x: 12, y: 46, width: 144, height: 48)
    static let heroRadius: CGFloat = 10
    static let heroEyebrowOrigin = CGPoint(x: 22, y: 53)
    static let heroEyebrowSize: CGFloat = 7.5
    static let heroTitleOrigin = CGPoint(x: 22, y: 64)
    static let heroTitleSize: CGFloat = 12
    static let heroBar = CGRect(x: 22, y: 83, width: 124, height: 3)
    static let heroBarProgress: CGFloat = 0.42
    static let covers = [
        CGRect(x: 12, y: 104, width: 42, height: 56),
        CGRect(x: 63, y: 104, width: 42, height: 56),
        CGRect(x: 114, y: 104, width: 42, height: 56),
    ]
    static let coverRadius: CGFloat = 4
    static let coverSpineWidth: CGFloat = 3
    static let tabBar = CGRect(x: 16, y: 166, width: 136, height: 20)
    static let tabBarRadius: CGFloat = 10
    static let tabItemCenters: [CGFloat] = [40, 84, 128]
    static let tabItemSize: CGFloat = 8
    static let tabSelectedBlock = CGSize(width: 38, height: 16)

    // 阅读 pane: the paper, two bar capsules, six lines with a selection, the translation window.
    static let barLeft = CGRect(x: 8, y: 8, width: 78, height: 16)
    static let barRight = CGRect(x: 112, y: 8, width: 48, height: 16)
    static let barRadius: CGFloat = 8
    static let lineOriginY: CGFloat = 36
    static let lineStep: CGFloat = 12
    static let lineHeight: CGFloat = 4
    static let lineX: CGFloat = 12
    static let lineWidths: [CGFloat] = [144, 138, 144, 120, 144, 96]
    static let selection = CGRect(x: 12, y: 57, width: 100, height: 8)
    static let window = CGRect(x: 12, y: 102, width: 144, height: 72)
    static let windowRadius: CGFloat = 14
    static let windowGrabber = CGRect(x: 66, y: 108, width: 36, height: 3)
    static let windowWordOrigin = CGPoint(x: 22, y: 116)
    static let windowWordSize: CGFloat = 12
    static let windowLines = [CGRect(x: 22, y: 135, width: 104, height: 4), CGRect(x: 22, y: 144, width: 76, height: 4)]
    static let windowDetail = CGRect(x: 108, y: 154, width: 40, height: 14)
    static let windowDetailSize: CGFloat = 7
}

/// The preview at the top of 界面主题 (2.10.0): a corner of the shelf and a
/// corner of a reading page, drawn from shapes in `choice`'s colours and the
/// reader's paper, as the two screens look (SPEC 3.8). Every colour is taken
/// from `choice` rather than from the stored theme, so the card follows the
/// swatch the moment it is tapped. Nothing here can be pressed; VoiceOver
/// reads it as one description.
private struct ThemePreviewCard: View {
    let choice: JerreaderThemeColorChoice
    let paper: ReaderThemeChoice

    @Environment(\.colorScheme) private var colorScheme
    private typealias M = ThemePreviewMetrics

    var body: some View {
        GeometryReader { proxy in
            let scale = proxy.size.width / M.width
            HStack(spacing: M.paneGap * scale) {
                shelfPane(scale)
                readerPane(scale)
            }
        }
        .aspectRatio(M.width / M.paneHeight, contentMode: .fit)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(choice.title)主题的界面预览：书架一角和阅读页一角")
        .accessibilityIdentifier("themePreview")
    }

    // MARK: Pieces

    private func place<Content: View>(_ frame: CGRect, _ scale: CGFloat, @ViewBuilder _ content: () -> Content) -> some View {
        content()
            .frame(width: frame.width * scale, height: frame.height * scale)
            .offset(x: frame.minX * scale, y: frame.minY * scale)
    }

    private func pane<Content: View>(_ scale: CGFloat, background: Color, @ViewBuilder _ content: () -> Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: M.paneRadius * scale, style: .continuous)
        return ZStack(alignment: .topLeading) { content() }
            .frame(width: M.paneWidth * scale, height: M.paneHeight * scale, alignment: .topLeading)
            .background(background, in: shape)
            .clipShape(shape)
            .overlay { shape.strokeBorder(JerreaderTheme.line, lineWidth: 0.75) }
    }

    // MARK: 书架

    private func shelfPane(_ scale: CGFloat) -> some View {
        let accent = JerreaderTheme.accent(for: choice)
        let heroShape = RoundedRectangle(cornerRadius: M.heroRadius * scale, style: .continuous)
        return pane(scale, background: JerreaderTheme.canvas(for: choice)) {
            Text("书架")
                .font(.system(size: M.titleSize * scale, weight: .bold))
                .foregroundStyle(JerreaderTheme.text)
                .fixedSize()
                .offset(x: M.titleOrigin.x * scale, y: M.titleOrigin.y * scale)

            // The 继续阅读 hero, on the gradient of the hero cards.
            place(M.hero, scale) {
                heroShape.fill(
                    LinearGradient(
                        colors: [JerreaderTheme.accentDeep(for: choice), JerreaderTheme.ink],
                        startPoint: .topLeading, endPoint: .bottomTrailing
                    )
                )
            }
            Text("继续阅读")
                .font(.system(size: M.heroEyebrowSize * scale, weight: .semibold))
                .foregroundStyle(Color.white.opacity(0.76))
                .fixedSize()
                .offset(x: M.heroEyebrowOrigin.x * scale, y: M.heroEyebrowOrigin.y * scale)
            Text("こころ")
                .font(.system(size: M.heroTitleSize * scale, weight: .semibold, design: .serif))
                .foregroundStyle(Color.white)
                .fixedSize()
                .offset(x: M.heroTitleOrigin.x * scale, y: M.heroTitleOrigin.y * scale)
            place(M.heroBar, scale) {
                ZStack(alignment: .leading) {
                    Capsule().fill(Color.white.opacity(0.22))
                    Capsule().fill(Color.white)
                        .frame(width: M.heroBar.width * M.heroBarProgress * scale)
                }
            }

            // Three covers: the accent, the ink and a pale accent.
            ForEach(Array(M.covers.enumerated()), id: \.offset) { index, frame in
                let fill = [accent, JerreaderTheme.ink, accent.opacity(0.4)][index]
                place(frame, scale) {
                    ZStack(alignment: .topLeading) {
                        RoundedRectangle(cornerRadius: M.coverRadius * scale, style: .continuous).fill(fill)
                        Rectangle().fill(Color.white.opacity(0.22))
                            .frame(width: M.coverSpineWidth * scale)
                        RoundedRectangle(cornerRadius: 1 * scale)
                            .fill(Color.white.opacity(0.5))
                            .frame(width: (frame.width - 16) * scale, height: 3 * scale)
                            .offset(x: 10 * scale, y: 12 * scale)
                        RoundedRectangle(cornerRadius: 1 * scale)
                            .fill(Color.white.opacity(0.3))
                            .frame(width: (frame.width - 24) * scale, height: 3 * scale)
                            .offset(x: 10 * scale, y: 19 * scale)
                    }
                    .clipShape(RoundedRectangle(cornerRadius: M.coverRadius * scale, style: .continuous))
                }
            }

            // The tab bar, floating off the bottom: three marks, the first selected.
            place(M.tabBar, scale) {
                Capsule().fill(JerreaderTheme.paper.opacity(0.94))
                    .overlay { Capsule().strokeBorder(JerreaderTheme.line, lineWidth: 0.5) }
                    .shadow(color: JerreaderTheme.shadowTint.opacity(colorScheme == .dark ? 0 : 0.12), radius: 4 * scale, y: 2 * scale)
            }
            place(
                CGRect(
                    x: M.tabItemCenters[0] - M.tabSelectedBlock.width / 2,
                    y: M.tabBar.midY - M.tabSelectedBlock.height / 2,
                    width: M.tabSelectedBlock.width, height: M.tabSelectedBlock.height
                ), scale
            ) {
                Capsule().fill(JerreaderTheme.accentFill(for: choice))
            }
            ForEach(Array(M.tabItemCenters.enumerated()), id: \.offset) { index, center in
                place(
                    CGRect(x: center - M.tabItemSize / 2, y: M.tabBar.midY - M.tabItemSize / 2,
                           width: M.tabItemSize, height: M.tabItemSize), scale
                ) {
                    RoundedRectangle(cornerRadius: 2.5 * scale, style: .continuous)
                        .fill(index == 0 ? accent : JerreaderTheme.text.opacity(0.38))
                }
            }
        }
    }

    // MARK: 阅读

    private func readerPane(_ scale: CGFloat) -> some View {
        let ink: Color = paper == .dark ? .white : Color(red: 0.07, green: 0.07, blue: 0.07)
        let accent = JerreaderTheme.accent(for: choice)
        return pane(scale, background: paper.paperColor) {
            // The two bar capsules: close and the title on the left, the buttons on the right.
            Group {
            place(M.barLeft, scale) {
                Capsule().fill(ink.opacity(0.07))
                    .overlay { Capsule().strokeBorder(ink.opacity(0.14), lineWidth: 0.5) }
            }
            place(CGRect(x: M.barLeft.minX + 8, y: M.barLeft.midY - 3, width: 6, height: 6), scale) {
                Image(systemName: "xmark").font(.system(size: 5.5 * scale, weight: .bold)).foregroundStyle(ink.opacity(0.7))
            }
            place(CGRect(x: M.barLeft.minX + 22, y: M.barLeft.midY - 2, width: 46, height: 4), scale) {
                Capsule().fill(ink.opacity(0.32))
            }
            place(M.barRight, scale) {
                Capsule().fill(ink.opacity(0.07))
                    .overlay { Capsule().strokeBorder(ink.opacity(0.14), lineWidth: 0.5) }
            }
            ForEach(0 ..< 3, id: \.self) { index in
                place(CGRect(x: M.barRight.minX + 11 + CGFloat(index) * 13, y: M.barRight.midY - 2, width: 4, height: 4), scale) {
                    Circle().fill(ink.opacity(0.5))
                }
            }
            }

            // The selection under the third line, then the six lines of text.
            Group {
            place(M.selection, scale) {
                RoundedRectangle(cornerRadius: 2 * scale, style: .continuous).fill(JerreaderTheme.accentFill(for: choice))
            }
            ForEach(Array(M.lineWidths.enumerated()), id: \.offset) { index, width in
                place(CGRect(x: M.lineX, y: M.lineOriginY + CGFloat(index) * M.lineStep, width: width, height: M.lineHeight), scale) {
                    Capsule().fill(ink.opacity(0.3))
                }
            }
            }

            // The translation window: grabber, the word, its meaning, 详细.
            Group {
            let windowShape = RoundedRectangle(cornerRadius: M.windowRadius * scale, style: .continuous)
            place(M.window, scale) {
                windowShape.fill(JerreaderTheme.paper)
                    .overlay { windowShape.strokeBorder(JerreaderTheme.line, lineWidth: 0.5) }
                    .shadow(color: JerreaderTheme.shadowTint.opacity(colorScheme == .dark ? 0 : 0.16), radius: 6 * scale, y: 3 * scale)
            }
            place(M.windowGrabber, scale) { Capsule().fill(JerreaderTheme.text.opacity(0.22)) }
            Text("言葉")
                .font(.system(size: M.windowWordSize * scale, weight: .bold))
                .foregroundStyle(JerreaderTheme.text)
                .fixedSize()
                .offset(x: M.windowWordOrigin.x * scale, y: M.windowWordOrigin.y * scale)
            ForEach(Array(M.windowLines.enumerated()), id: \.offset) { index, frame in
                place(frame, scale) { Capsule().fill(JerreaderTheme.text.opacity(index == 0 ? 0.32 : 0.2)) }
            }
            place(M.windowDetail, scale) {
                Text("详细")
                    .font(.system(size: M.windowDetailSize * scale, weight: .semibold))
                    .foregroundStyle(accent)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(JerreaderTheme.accentFill(for: choice), in: Capsule())
            }
            }
        }
    }
}

private struct GlobalReaderDefaultsView: View {
    @Environment(\.modelContext) private var modelContext
    @Query private var books: [BookRecord]
    @AppStorage(ReaderAppearanceDefaults.fontPointSizeKey)
    private var fontPointSize = ReaderFontSizing.basePointSize
    @AppStorage(ReaderAppearanceDefaults.themeKey)
    private var themeRawValue = ReaderThemeChoice.light.rawValue
    @AppStorage(ReaderAppearanceDefaults.readingModeKey)
    private var readingModeRawValue = ReaderReadingMode.paginated.rawValue
    @AppStorage(ReaderAppearanceDefaults.fontFamilyKey)
    private var fontRawValue = ReaderFontChoice.serif.rawValue
    @AppStorage(ReaderAppearanceDefaults.lineHeightKey)
    private var lineHeight = 1.4
    @AppStorage(ReaderAppearanceDefaults.paragraphSpacingKey)
    private var paragraphSpacing = 0.0
    @AppStorage(ReaderAppearanceDefaults.pageMarginsKey)
    private var pageMargins = 1.0
    @AppStorage(ReaderInterfaceDefaults.verticalMarginsKey)
    private var verticalMargins = 1.0
    @AppStorage(ReaderAppearanceDefaults.customBackgroundHexKey)
    private var customBackgroundHex = ""
    @AppStorage(ReaderAppearanceDefaults.customSelectionColorHexKey)
    private var customSelectionColorHex = ""
    @AppStorage(ReaderAppearanceDefaults.appliesToExistingBooksKey)
    private var appliesToExistingBooks = false
    @AppStorage(ReaderTextOrientationDefaults.storageKey)
    private var japaneseOrientationRawValue =
        ReaderTextOrientationChoice.publication.rawValue
    @AppStorage(ReaderAppearanceDefaults.showsProgressKey)
    private var showsReadingProgress = true
    @State private var isConfirmingApply = false
    @State private var didApply = false
    @State private var applyErrorMessage: String?
    @State private var synchronizationTask: Task<Void, Never>?

    var body: some View {
        Form {
            Section {
                Toggle(
                    "同步应用到现有全部书籍",
                    isOn: $appliesToExistingBooks
                )
                Text(
                    appliesToExistingBooks
                        ? "已开启：本页每次修改都会立即同步到书架中的现有书籍；单本书之后仍可单独调整。"
                        : "关闭时只作为新导入书籍的默认值；也可用下方按钮手动应用一次。"
                )
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)

                if appliesToExistingBooks {
                    Label {
                        Text("已自动同步到 \(books.count) 本现有书籍").foregroundStyle(JerreaderTheme.secondaryText)
                    } icon: {
                        JerreaderSymbol(name: "checkmark.circle.fill", size: 20)
                            .foregroundStyle(JerreaderTheme.jade)
                    }
                } else {
                    Button {
                        isConfirmingApply = true
                    } label: {
                        JerreaderLabel(title: "立即应用到书架中的现有书籍", icon: "books.vertical", size: 20)
                    }
                }

                Text("只覆盖阅读排版，不会修改阅读位置、书签、划线、批注或笔记。")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
            } header: {
                Text("应用范围").settingsHeader()
            }

            Section {
                // The 2.0 pill control in place of the system segments, so the
                // chosen option carries the theme colour.
                JerreaderPillPicker(
                    options: ReaderReadingMode.allCases.map { mode in
                        JerreaderPillPicker<ReaderReadingMode>.Option(value: mode, title: mode.title)
                    },
                    selection: readingModeBinding
                )
                .accessibilityElement(children: .contain)
                .accessibilityLabel("翻页方式")
                Text(readingModeBinding.wrappedValue.detail)
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                Toggle("显示可拖动阅读进度", isOn: $showsReadingProgress)
            } header: {
                Text("翻页与导航").settingsHeader()
            } footer: {
                Text(
                    appliesToExistingBooks
                        ? "当前排版会同步到现有书籍；阅读位置、书签与批注不受影响。"
                        : "当前排版只会自动用于以后导入的新书。"
                )
            }

            Section {
                Picker("字体", selection: fontBinding) {
                    ForEach(ReaderFontChoice.allCases) { font in
                        Text(font.title).tag(font)
                    }
                }
                LabeledContent("字号") {
                    Text("\(fontPointSize.formatted(.number.precision(.fractionLength(1)))) 号")
                        .foregroundStyle(JerreaderTheme.secondaryText)
                        .monospacedDigit()
                }
                Slider(
                    value: $fontPointSize,
                    in: ReaderFontSizing.pointSizeRange,
                    step: ReaderFontSizing.pointSizeStep
                )
            } header: {
                Text("字体与字号").settingsHeader()
            }

            Section {
                LabeledContent("行间距") {
                    Text(lineHeight.formatted(.number.precision(.fractionLength(1))))
                        .monospacedDigit()
                }
                Slider(value: $lineHeight, in: 1 ... 2.2, step: 0.1)
                LabeledContent("段间距") {
                    Text(paragraphSpacing.formatted(.number.precision(.fractionLength(1))))
                        .monospacedDigit()
                }
                Slider(value: $paragraphSpacing, in: 0 ... 2, step: 0.1)
                LabeledContent("左右边距") {
                    Text(pageMargins.formatted(.number.precision(.fractionLength(1))))
                        .monospacedDigit()
                }
                Slider(value: $pageMargins, in: 0.5 ... 2, step: 0.1)
                    .accessibilityLabel("左右边距")
                LabeledContent("上下边距") {
                    Text(verticalMargins.formatted(.number.precision(.fractionLength(1))))
                        .monospacedDigit()
                }
                Slider(
                    value: $verticalMargins,
                    in: ReaderInterfaceDefaults.verticalMarginsRange,
                    step: 0.1
                )
                .accessibilityLabel("上下边距")
                .accessibilityIdentifier("readerDefaultsVerticalMargins")
            } header: {
                Text("间距").settingsHeader()
            } footer: {
                Text("上下边距是正文离屏幕上下两端的留白，对所有书立即生效，不分单本；PDF 按页面本身显示，不受影响。")
            }

            Section {
                Picker("预设背景", selection: themeBinding) {
                    ForEach(ReaderThemeChoice.allCases) { theme in
                        Text(theme.title).tag(theme)
                    }
                }
                Toggle("自定义背景颜色", isOn: customBackgroundEnabledBinding)
                if !customBackgroundHex.isEmpty {
                    ColorPicker(
                        "选择背景颜色",
                        selection: customBackgroundColorBinding,
                        supportsOpacity: false
                    )
                }
                Toggle(
                    "自定义选区颜色",
                    isOn: customSelectionColorEnabledBinding
                )
                if !customSelectionColorHex.isEmpty {
                    ColorPicker(
                        "选择选区颜色",
                        selection: customSelectionColorBinding,
                        supportsOpacity: false
                    )
                }
            } header: {
                Text("背景").settingsHeader()
            }

            Section {
                JerreaderPillPicker(
                    options: ReaderTextOrientationChoice.allCases.map { orientation in
                        JerreaderPillPicker<ReaderTextOrientationChoice>.Option(
                            value: orientation, title: orientation.title
                        )
                    },
                    selection: japaneseOrientationBinding
                )
                .accessibilityElement(children: .contain)
                .accessibilityLabel("默认版式")
                Text(japaneseOrientationBinding.wrappedValue.detail)
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
            } header: {
                Text("日文原版排版").settingsHeader()
            }
        }
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("默认阅读排版")
        .navigationBarTitleDisplayMode(.inline)
        .confirmationDialog(
            "将当前默认排版应用到所有现有书籍？",
            isPresented: $isConfirmingApply,
            titleVisibility: .visible
        ) {
            Button("应用到 \(books.count) 本书") {
                applyToExistingBooks()
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("会覆盖现有书籍各自保存的排版，但不会修改阅读位置、书签、划线、批注或笔记。")
        }
        .alert("排版已应用", isPresented: $didApply) {
            Button("好") {}
        } message: {
            Text("以后仍可在每本书的阅读设置中单独调整。")
        }
        .alert(
            "排版保存失败",
            isPresented: Binding(
                get: { applyErrorMessage != nil },
                set: { if !$0 { applyErrorMessage = nil } }
            )
        ) {
            Button("好") { applyErrorMessage = nil }
        } message: {
            Text(applyErrorMessage ?? "")
        }
        .onChange(of: appliesToExistingBooks) {
            if appliesToExistingBooks {
                applyToExistingBooks(showsConfirmation: false)
            } else {
                synchronizationTask?.cancel()
            }
        }
        .onChange(of: currentEditorPreferences) {
            if appliesToExistingBooks {
                scheduleSynchronization()
            }
        }
        .onDisappear {
            synchronizationTask?.cancel()
        }
    }

    private var themeBinding: Binding<ReaderThemeChoice> {
        Binding(
            get: { ReaderThemeChoice(rawValue: themeRawValue) ?? .light },
            set: {
                themeRawValue = $0.rawValue
                customBackgroundHex = ""
            }
        )
    }

    private var readingModeBinding: Binding<ReaderReadingMode> {
        Binding(
            get: {
                ReaderReadingMode(rawValue: readingModeRawValue) ?? .paginated
            },
            set: { readingModeRawValue = $0.rawValue }
        )
    }

    private var fontBinding: Binding<ReaderFontChoice> {
        Binding(
            get: { ReaderFontChoice(rawValue: fontRawValue) ?? .serif },
            set: { fontRawValue = $0.rawValue }
        )
    }

    private var japaneseOrientationBinding:
        Binding<ReaderTextOrientationChoice>
    {
        Binding(
            get: {
                ReaderTextOrientationChoice(
                    rawValue: japaneseOrientationRawValue
                ) ?? .publication
            },
            set: { japaneseOrientationRawValue = $0.rawValue }
        )
    }

    private var customBackgroundEnabledBinding: Binding<Bool> {
        Binding(
            get: { !customBackgroundHex.isEmpty },
            set: {
                customBackgroundHex =
                    $0 ? ReaderCustomBackground.initialHex : ""
            }
        )
    }

    private var customBackgroundColorBinding: Binding<Color> {
        Binding(
            get: {
                Color(
                    uiColor: ReaderCustomBackground.uiColor(
                        hex: customBackgroundHex
                    ) ?? UIColor(
                        red: 0.93,
                        green: 0.96,
                        blue: 0.98,
                        alpha: 1
                    )
                )
            },
            set: {
                customBackgroundHex =
                    ReaderCustomBackground.hex(from: UIColor($0))
                    ?? ReaderCustomBackground.initialHex
            }
        )
    }

    private var customSelectionColorEnabledBinding: Binding<Bool> {
        Binding(
            get: { !customSelectionColorHex.isEmpty },
            set: {
                customSelectionColorHex = $0 ? "#317DC2" : ""
            }
        )
    }

    private var customSelectionColorBinding: Binding<Color> {
        Binding(
            get: {
                Color(
                    uiColor: ReaderCustomBackground.uiColor(
                        hex: customSelectionColorHex
                    ) ?? UIColor(
                        red: 0.19,
                        green: 0.49,
                        blue: 0.76,
                        alpha: 1
                    )
                )
            },
            set: {
                customSelectionColorHex =
                    ReaderCustomBackground.hex(from: UIColor($0))
                    ?? ""
            }
        )
    }

    private var currentEditorPreferences: ReaderAppearancePreferences {
        ReaderAppearancePreferences(
            fontSize: ReaderFontSizing.scale(fromPointSize: fontPointSize),
            theme: themeBinding.wrappedValue,
            readingMode: readingModeBinding.wrappedValue,
            fontChoice: fontBinding.wrappedValue,
            lineHeight: lineHeight,
            paragraphSpacing: paragraphSpacing,
            pageMargins: pageMargins,
            customBackgroundHex: customBackgroundHex,
            customSelectionColorHex: customSelectionColorHex,
            japaneseTextOrientation: japaneseOrientationBinding.wrappedValue
        )
    }

    private func applyToExistingBooks(showsConfirmation: Bool = true) {
        let preferences = currentEditorPreferences
        for book in books {
            ReaderAppearanceDefaults.apply(preferences, to: book)
        }
        do {
            try modelContext.save()
            didApply = showsConfirmation
        } catch {
            modelContext.rollback()
            applyErrorMessage = "无法将当前排版写入书架，本次修改已撤销。请检查可用存储空间后重试。"
        }
    }

    private func scheduleSynchronization() {
        synchronizationTask?.cancel()
        synchronizationTask = Task { @MainActor in
            do {
                try await Task.sleep(for: .milliseconds(350))
                guard !Task.isCancelled, appliesToExistingBooks else { return }
                applyToExistingBooks(showsConfirmation: false)
            } catch {
                return
            }
        }
    }
}

struct TranslationSettingsDetailView: View {
    @ObservedObject var settings: TranslationSettingsStore
    @Binding var quickSentenceEnabled: Bool
    @Binding var disablesTapPageTurnsDuringQuickTranslation: Bool
    let showsQuickSentenceToggle: Bool
    /// No longer shows anything (2.2.3: the AI actions are in the card's 更多).
    var showsAIActionBarToggle = false

    var body: some View {
        Form {
            TranslationPreferencesSection(
                settings: settings,
                quickSentenceEnabled: $quickSentenceEnabled,
                disablesTapPageTurnsDuringQuickTranslation:
                    $disablesTapPageTurnsDuringQuickTranslation,
                showsQuickSentenceToggle: showsQuickSentenceToggle,
                showsAIActionBarToggle: showsAIActionBarToggle
            )
            // 2.10.0 (R3): the settings home is one fixed screen, so 学习与 AI is a row of this page.
            Section {
                NavigationLink {
                    LearningAISettingsView(translationSettings: settings)
                } label: {
                    LabeledContent("学习与 AI") {
                        Text(LearningSettingsOptions.proactivityTitle(LearningSettings(defaults: .standard).proactivity))
                    }
                }
                .accessibilityIdentifier("learningAISettingsLink")
            } footer: {
                Text("主动度、每日用量、学习用的模型、复习提醒和读过的句子。")
            }
            Section {
                NavigationLink("离线资源") { OfflineDictionaryView() }
            } footer: {
                Text("基础查词无需下载。系统句段翻译的语言包由 iOS 在首次使用时管理，扩展词典在此按需准备。")
            }
        }
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .scrollDismissesKeyboard(.interactively)
        .navigationTitle("翻译与 AI")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct DataPrivacySettingsView: View {
    var body: some View {
        Form {
            Section {
                fact("书籍、书架与学习记录默认只保存在本机", icon: "books.vertical", tint: JerreaderTheme.accent)
                fact("API Key 只保存在本机安全存储", icon: "lock", tint: SettingsTint.guide)
                fact("在线 AI 只接收你主动选择的文字与必要上下文", icon: "checkmark.shield", tint: SettingsTint.privacy)
                fact("导入的书籍是只读输入，阅读与翻译不会改写它", icon: "character.book.closed",
                     tint: SettingsTint.reading)
            } header: {
                Text("本机数据").settingsHeader()
            }
            Section {
                fact("备份需要你先授权一个文件夹", icon: "square.and.arrow.down", tint: SettingsTint.backup)
            } header: { Text("写出副本").settingsHeader() } footer: {
                Text("密钥不会写入书籍、日志或安装包。备份只写入你选择的位置。")
            }
            // 2.10.0 (R3): what each feature sends to the model, one line each.
            Section {
                ForEach(LearningPrivacyFacts.sends, id: \.feature) { fact in
                    LabeledContent(fact.feature) {
                        Text(fact.what).font(.footnote).foregroundStyle(JerreaderTheme.secondaryText).multilineTextAlignment(.trailing)
                    }
                    .accessibilityElement(children: .combine)
                }
            } header: {
                Text("哪些功能会发送什么").settingsHeader()
            } footer: {
                Text(LearningPrivacyFacts.neverSent)
            }
            .accessibilityIdentifier("privacy-sends")
            // 2.10.0: the settings home is one fixed screen, so the 拍照导入
            // switches sit here rather than in a new row of it.
            PhotoScanSettingsSection()
        }
        .scrollContentBackground(.hidden)
        .background(JerreaderCanvasBackground())
        .navigationTitle("数据与隐私")
        .navigationBarTitleDisplayMode(.inline)
    }

    /// One promise about the data: a 30 pt tile and the sentence beside it.
    private func fact(_ title: String, icon: String, tint: Color) -> some View {
        HStack(spacing: 14) {
            JerreaderIconTile(systemImage: icon, tint: tint, size: 30)
            Text(LocalizedStringKey(title))
                .frame(maxWidth: .infinity, alignment: .leading)
                .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .combine)
    }
}

private struct SettingsSectionHeader: View {
    let title: String
    let systemImage: String

    var body: some View {
        JerreaderLabel(title: title, icon: systemImage, size: 15)
            .settingsHeader()
            .accessibilityAddTraits(.isHeader)
    }
}

struct TranslationPreferencesSection: View {
    @Environment(\.storeReducedMotion) private var reduceMotion
    @ObservedObject var settings: TranslationSettingsStore
    @Binding var quickSentenceEnabled: Bool
    @Binding var disablesTapPageTurnsDuringQuickTranslation: Bool
    let showsQuickSentenceToggle: Bool
    /// Kept for callers; since 2.2.3 the card's AI actions are always in its
    /// 更多 menu, so there is no 翻译卡片显示 AI 按钮 to show.
    var showsAIActionBarToggle = false
    @State private var connectionTestState: TranslationConnectionTestState = .idle
    @State private var connectionTestTask: Task<Void, Never>?

    var body: some View {
        Section {
            if showsQuickSentenceToggle {
                Toggle("轻点正文快速翻译", isOn: $quickSentenceEnabled)

                JerreaderPillPicker(
                    options: ReaderQuickTranslationUnit.allCases.map { unit in
                        JerreaderPillPicker<ReaderQuickTranslationUnit>.Option(value: unit, title: unit.title)
                    },
                    selection: $settings.quickTranslationUnit
                )
                .disabled(!quickSentenceEnabled)
                .opacity(quickSentenceEnabled ? 1 : 0.45)
                .accessibilityElement(children: .contain)
                .accessibilityLabel("翻译范围")

                ReaderEdgeModePicker()

                Text(
                    quickSentenceEnabled
                        ? quickSentenceInteractionDescription
                        : "关闭后，EPUB 中轻点词语直接查词并记入学习记录，轻点空白处控制阅读界面；长按和拖动选区仍可翻译。"
                )
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)
            } else {
                Text("PDF 可轻点句子或段落直接翻译；没有文字层的扫描页会在本机按需 OCR。长按仍可精确框选已有文字层的内容。")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
            }

            Picker("翻译服务", selection: $settings.provider) {
                ForEach(TranslationProviderChoice.allCases) { provider in
                    Text(provider.title).tag(provider)
                }
            }

            Picker("原文语言", selection: $settings.sourceLanguageChoice) {
                ForEach(TranslationSourceLanguageChoice.allCases) { language in
                    Text(language.title).tag(language)
                }
            }

            Picker("目标语言", selection: $settings.targetLanguage) {
                ForEach(LanguageCode.allCases, id: \.self) { language in
                    Text(language.displayName).tag(language)
                }
            }

            if settings.sourceLanguageChoice.languageCode
                == settings.targetLanguage
            {
                Label {
                    Text("原文和目标语言不能相同，请选择另一个目标语言或使用自动识别。")
                } icon: {
                    JerreaderSymbol(name: "exclamationmark.triangle", size: 15)
                }
                .font(.caption)
                .foregroundStyle(.orange)
            } else {
                Text("支持中文、英语与日语之间任意方向互译；自动识别会结合选中文字和书籍语言。")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
            }

            Picker("译文位置", selection: $settings.displayMode) {
                ForEach(TranslationDisplayMode.allCases) { mode in
                    Text(mode.title).tag(mode)
                }
            }

            Text(settings.displayMode.detail)
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)

            Toggle("翻译完成时触感反馈", isOn: $settings.translationHapticsEnabled)

            Text(
                settings.translationHapticsEnabled
                    ? "译文或 AI 句子结构分析完成时提供轻触反馈。"
                    : "翻译相关操作不会触发振动。"
            )
            .font(.caption)
            .foregroundStyle(JerreaderTheme.secondaryText)

            Toggle("短暂失败自动重试一次", isOn: $settings.automaticRetryEnabled)

            Picker("备用翻译服务", selection: $settings.fallbackProvider) {
                ForEach(TranslationFallbackChoice.allCases) { provider in
                    Text(provider.title).tag(provider)
                }
            }

            Text(fallbackDescription)
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)

            if settings.provider != .apple {
                DisclosureGroup("提示词与 AI 行为") {
                    VStack(alignment: .leading, spacing: 14) {
                        promptEditor(
                            title: "翻译提示词",
                            text: $settings.translationPromptTemplate,
                            reset: settings.resetTranslationPrompt
                        )
                        Divider()
                        promptEditor(
                            title: "句子结构分析提示词",
                            text: $settings.grammarAnalysisPromptTemplate,
                            reset: settings.resetGrammarAnalysisPrompt
                        )
                        Text("可使用 {source_language}、{target_language} 和 {response_language} 占位符。修改提示词后会生成新的缓存版本，不会误用旧结果。")
                            .font(.caption)
                            .foregroundStyle(JerreaderTheme.secondaryText)
                    }
                    .padding(.vertical, 8)
                }
            }

            if settings.provider == .directAPI {
                // Providers, keys and models live on their own page, as in the
                // settings home's AI 大模型 row.
                NavigationLink {
                    AIModelsView(store: settings)
                } label: {
                    LabeledContent("AI 大模型") {
                        Text(activeModelSummary).fixedSize(horizontal: false, vertical: true)
                    }
                }
                .accessibilityIdentifier("aiModelsLink")

                configurationStatus(
                    message: settings.directAPIConfigurationMessage,
                    isReady: settings.directAPIConfiguration != nil
                )

                connectionTestButton
            } else if settings.provider == .backendProxy {
                TextField(
                    "https://example.com/translate",
                    text: $settings.backendEndpoint
                )
                .textContentType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.URL)

                TextField("模型名称（可选）", text: $settings.backendModel)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()

                SecureField("代理访问凭据（可选）", text: $settings.backendAccessToken)
                    .textContentType(.password)

                configurationStatus(
                    message: settings.backendConfigurationMessage,
                    isReady: settings.backendConfiguration != nil
                )

                connectionTestButton

                DisclosureGroup("AI 代理接入说明") {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("代理凭据只保存在本机钥匙串中。请填写你自己控制的 HTTPS 代理，不要直接填写供应商原始 API Key。")
                        Text("代理需接受 text、可选 context、sourceLanguage、targetLanguage、model，并返回 translatedText 或 translation。")
                    }
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .padding(.vertical, 6)
                }
            } else {
                Label {
                    Text("Apple 翻译首次使用时可能需要数分钟下载语言包；请保持 App 在前台。若长时间无进展，可先在 Apple“翻译”App 中下载对应语言。")
                } icon: {
                    JerreaderSymbol(name: "arrow.down.to.line", size: 15)
                }
                .font(.caption)
                .foregroundStyle(JerreaderTheme.secondaryText)
            }
        } header: {
            SettingsSectionHeader(title: "翻译", systemImage: "character.bubble")
        }
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: settings.provider
        )
        .sensoryFeedback(.selection, trigger: settings.provider)
        .sensoryFeedback(
            .success,
            trigger: connectionTestState == .success
        )
        .onChange(of: settings.provider) {
            resetConnectionTest()
        }
        .onChange(of: settings.sourceLanguageChoice) {
            resetConnectionTest()
        }
        .onChange(of: settings.targetLanguage) {
            resetConnectionTest()
        }
        .onChange(of: settings.aiProviders) {
            resetConnectionTest()
        }
        .onChange(of: settings.keyedProviderIDs) {
            resetConnectionTest()
        }
        .onChange(of: settings.backendEndpoint) {
            resetConnectionTest()
        }
        .onChange(of: settings.backendModel) {
            resetConnectionTest()
        }
        .onChange(of: settings.backendAccessToken) {
            resetConnectionTest()
        }
        .onChange(of: settings.translationPromptTemplate) {
            resetConnectionTest()
        }
        .onChange(of: settings.grammarAnalysisPromptTemplate) {
            resetConnectionTest()
        }
        .onDisappear {
            connectionTestTask?.cancel()
            connectionTestTask = nil
        }
    }

    private var quickSentenceInteractionDescription: String {
        let target = settings.quickTranslationUnit == .sentence
            ? "句子"
            : "段落"
        return "轻点正文翻译当前\(target)。长按可智能补全，拖动手柄后按最终框选内容翻译。"
    }

    /// The provider and model in use, as the AI 大模型 row shows them.
    private var activeModelSummary: String {
        let entry = settings.aiProviders.active
        let model = entry.model.trimmingCharacters(in: .whitespacesAndNewlines)
        return model.isEmpty ? entry.displayName : "\(entry.displayName) · \(model)"
    }

    /// Ready reads in jade (the success colour), missing setup in orange.
    private func configurationStatus(message: String, isReady: Bool) -> some View {
        let tint = isReady ? JerreaderTheme.jade : Color.orange
        return Label {
            Text(message)
        } icon: {
            JerreaderSymbol(name: isReady ? "checkmark.shield" : "exclamationmark.triangle", size: 16)
        }
        .font(.caption)
        .foregroundStyle(tint)
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(tint.opacity(0.12), in: RoundedRectangle(cornerRadius: JerreaderRadius.small, style: .continuous))
    }

    private func promptEditor(
        title: String,
        text: Binding<String>,
        reset: @escaping () -> Void
    ) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(title)
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Button("恢复默认", action: reset)
                    .font(.caption.weight(.semibold))
                    .buttonStyle(.plain)
            }
            TextEditor(text: text)
                .font(.footnote)
                .frame(minHeight: 128)
                .padding(6)
                .background(
                    JerreaderTheme.paper,
                    in: RoundedRectangle(cornerRadius: 10)
                )
                .overlay {
                    RoundedRectangle(cornerRadius: 10)
                        .stroke(JerreaderTheme.line, lineWidth: 0.75)
                }
        }
    }

    @ViewBuilder
    private var connectionTestButton: some View {
        Button {
            testConnection()
        } label: {
            HStack(spacing: 9) {
                if connectionTestState == .testing {
                    ProgressView()
                        .controlSize(.small)
                } else {
                    Image(systemName: connectionTestState.symbol)
                }
                Text(connectionTestState.title)
            }
        }
        .buttonStyle(JerreaderTintedButtonStyle(height: 40))
        .disabled(!canTestConnection || connectionTestState == .testing)

        if let message = connectionTestState.detail {
            Text(message)
                .font(.caption)
                .foregroundStyle(connectionTestState.isFailure ? JerreaderTheme.vermilion : JerreaderTheme.secondaryText)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var canTestConnection: Bool {
        guard settings.sourceLanguageChoice.languageCode
            != settings.targetLanguage
        else { return false }
        switch settings.provider {
        case .apple:
            return false
        case .directAPI:
            return settings.directAPIConfiguration != nil
        case .backendProxy:
            return settings.backendConfiguration != nil
        }
    }

    private var fallbackDescription: String {
        guard let fallback = settings.fallbackProvider.provider else {
            return "缓存始终优先；网络短暂中断时可自动重试一次，但不会把文字发送给其他服务。"
        }
        if fallback == settings.provider {
            return "备用服务与当前服务相同，不会重复切换；请选择另一个已配置的服务。"
        }
        switch fallback {
        case .apple:
            return "主服务短暂失败或超时后，会自动尝试 Apple 系统翻译。"
        case .directAPI:
            return settings.directAPIConfiguration == nil
                ? "请先在「设置 → AI 大模型」填好 API Key，否则备用切换不会执行。"
                : "主服务短暂失败或超时后，会把同一段选中文字发送给正在用的 AI 大模型。"
        case .backendProxy:
            return settings.backendConfiguration == nil
                ? "请先完成 AI 代理配置，否则备用切换不会执行。"
                : "主服务短暂失败或超时后，会把同一段选中文字发送给已配置的 AI 代理。"
        }
    }

    private func testConnection() {
        connectionTestTask?.cancel()
        connectionTestState = .testing

        let service: (any TranslationService)?
        switch settings.provider {
        case .apple:
            service = nil
        case .directAPI:
            service = settings.directAPIConfiguration.map {
                DirectAITranslationService(configuration: $0)
            }
        case .backendProxy:
            service = settings.backendConfiguration.map {
                BackendTranslationService(configuration: $0)
            }
        }

        guard let service else {
            connectionTestState = .failure("配置尚未完成。")
            return
        }

        let target = settings.targetLanguage
        let source: LanguageCode =
            settings.sourceLanguageChoice.languageCode
            ?? (target == .english ? .japanese : .english)
        let sample = source == .japanese ? "こんにちは。" : "Hello."
        connectionTestTask = Task { @MainActor in
            do {
                // Counted under 测试连接 (2.9.0).
                _ = try await AIUsageContext.$feature.withValue(.test) {
                    try await service.translate(
                        text: sample,
                        sourceLanguage: source,
                        targetLanguage: target
                    )
                }
                guard !Task.isCancelled else { return }
                connectionTestState = .success
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                connectionTestState = .failure(
                    (error as? LocalizedError)?.errorDescription
                        ?? "连接失败，请检查网络、模型和凭据。"
                )
            }
            connectionTestTask = nil
        }
    }

    private func resetConnectionTest() {
        connectionTestTask?.cancel()
        connectionTestTask = nil
        connectionTestState = .idle
    }
}

private enum TranslationConnectionTestState: Equatable {
    case idle
    case testing
    case success
    case failure(String)

    var title: String {
        switch self {
        case .idle: return "测试连接"
        case .testing: return "正在测试…"
        case .success: return "连接成功"
        case .failure: return "重新测试"
        }
    }

    var symbol: String {
        switch self {
        case .idle: return "bolt.horizontal.circle"
        case .testing: return "clock"
        case .success: return "checkmark.circle.fill"
        case .failure: return "arrow.clockwise.circle"
        }
    }

    var detail: String? {
        switch self {
        case .idle:
            return "测试只发送固定短句，不会发送书籍内容。"
        case .testing:
            return "正在验证地址、模型和凭据。"
        case .success:
            return "配置可正常返回译文。"
        case let .failure(message):
            return message
        }
    }

    var isFailure: Bool {
        if case .failure = self { return true }
        return false
    }
}

private struct StoreFontLicenses: View {
    private let fonts = [
        ("霞鹜文楷", "lxgw"), ("思源黑体", "notosanssc"), ("思源宋体", "notoserifsc")
    ]

    var body: some View {
        List(fonts, id: \.1) { title, file in
            NavigationLink(title) {
                ScrollView {
                    if let url = Bundle.main.url(forResource: "OFL_" + file, withExtension: "txt", subdirectory: "Storefront"),
                       let license = try? String(contentsOf: url, encoding: .utf8) {
                        Text(verbatim: license).textSelection(.enabled).padding()
                    }
                }
                .navigationTitle(title)
            }
        }
        .navigationTitle("招牌字体开源许可")
    }
}
