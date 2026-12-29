import SwiftUI
import UIKit

/// The word window's layer (2.10.0 SPEC 2.3, 轻点词): the same floating
/// window as the translation, placed by `ReaderWindowPlacement` with kind
/// word, in the same `ReaderWindowLayout` pass. Its body is the word card:
/// the word, its reading and part of speech, one or two core meanings, 发音,
/// 加入生词本 and 详细 (which opens the whole contextual lookup sheet).
///
/// Left for the next rounds and not drawn (no empty rows): AI 本句义, and 留痕
/// (the last meaning and sentence of the word).
struct ReaderWordWindowLayer: View {
    let model: EPUBReaderViewModel
    let window: ReaderWordWindowState
    let topChromeHeight: CGFloat
    let bottomChromeHeight: CGFloat

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    /// Where the reader dragged the window (top left in this layer); nil until
    /// they do, and gone with the window.
    @State private var keyboardFrame: CGRect?
    @State private var manualOrigin: CGPoint?
    /// The size the reader dragged the window to, and the drag in progress.
    @State private var userSize: CGSize?
    @State private var resizeStart: CGRect?
    @GestureState private var dragState = ReaderWordWindowDragState.inactive
    @State private var layoutState = ReaderWindowLayoutState()
    /// 更多 always offers transparency and takes the action row in a short window.
    @State private var panelOpen = false

    var body: some View {
        GeometryReader { geometry in
            let selection = localFrame(window.selectionFrame, in: geometry)
            let focus = localFrame(window.focusFrame, in: geometry)
            let vertical = ReaderTranslationLayoutPolicy.usesVerticalSideAvoidance(
                isReflowable: model.isReflowableBook,
                preservesPublicationOrientation: model.textOrientation == .publication,
                publicationIsVertical: model.publicationLayout.verticalText,
                isJapaneseBook: model.isJapaneseBook,
                selectionFrame: selection
            )
            let canvas = placementInput(in: geometry, selection: selection, focus: focus, vertical: vertical)
            let base = ReaderWindowSpace.avoiding(keyboardFrame, in: canvas)
            // In a 108-point window the fixed rows used to leave only 20
            // points under a 22-point fade. Keep a readable line above it.
            let actionsInMenu = ReaderWordWindowFooter.isOffered(window.phase) &&
                userSize.map { $0.height < 44 + ReaderWordWindowFooter.height + 44 } == true
            ZStack {
                if panelOpen {
                    Color.clear.contentShape(Rectangle()).onTapGesture { panelOpen = false }
                        .accessibilityLabel("关闭更多操作")
                        .accessibilityAddTraits(.isButton)
                }
                ReaderWindowLayout(
                    base: base,
                    state: layoutState,
                    requestID: window.id,
                    manualOrigin: manualOrigin,
                    dragOffset: dragState.translation,
                    avoidsKeyboard: base.safe != canvas.safe,
                    maximumHeightOverride: nil,
                    prefersTop: false,
                    compactMenu: true,
                    userSize: userSize
                ) {
                    ReaderWordWindowCard(
                        model: model,
                        window: window,
                        isDragging: dragState.isActive || resizeStart != nil,
                        isResized: userSize != nil,
                        actionsInMenu: actionsInMenu,
                        handleGesture: dragGesture(),
                        onMore: { panelOpen = true }
                    )
                    .environment(\.readerResizeTextWidth,
                                 ReaderWindowResizing.textWidth(userSize, start: resizeStart))
                    .modifier(ReaderWindowResizing(
                        layoutState: layoutState,
                        bounds: base.movementBounds,
                        userSize: $userSize,
                        userOrigin: $manualOrigin,
                        start: $resizeStart
                    ))
                    .modifier(ReaderWindowAppear(
                        origin: ReaderWindowMotion.origin(
                            focus: window.focusFrame,
                            selection: window.selectionFrame
                        ),
                        layer: geometry.frame(in: .global)
                    ))
                    .allowsHitTesting(!panelOpen)
                    if panelOpen {
                        ReaderWindowOpacityPopover {
                            if actionsInMenu {
                                ReaderWordWindowActions(model: model, window: window, isResized: true) {
                                    panelOpen = false
                                }
                            }
                        }
                        .accessibilityAction(.escape) { panelOpen = false }
                    }
                }
                .transaction { transaction in
                    if dragState.isActive || resizeStart != nil {
                        transaction.disablesAnimations = true
                        transaction.animation = nil
                    }
                }
            }
            .onChange(of: base.safe) { if userSize == nil { manualOrigin = nil } }
        }
        .background(ReaderKeyboardGuide(frame: $keyboardFrame))
    }

    /// The width the card would like (placement keeps it within 200–280):
    /// room for the action row, or for the word and its longest meaning.
    static func naturalWidth(for window: ReaderWordWindowState) -> Double {
        let titleFont = UIFont.preferredFont(forTextStyle: .title2)
        let bodyFont = UIFont.preferredFont(forTextStyle: .body)
        func width(_ text: String, _ font: UIFont) -> Double {
            Double((text as NSString).size(withAttributes: [.font: font]).width.rounded(.up))
        }
        let headword = window.content?.headword ?? window.word
        var wanted = width(headword, titleFont) + 32
        for meaning in window.content?.meanings ?? [] {
            wanted = max(wanted, width(meaning, bodyFont) + 32)
        }
        return max(wanted, 248)
    }

    private func localFrame(_ frame: CGRect?, in geometry: GeometryProxy) -> CGRect? {
        ReaderTranslationOverlayPlacement.localSelectionFrame(
            frame,
            relativeTo: geometry.frame(in: .global)
        )
    }

    private func placementInput(
        in geometry: GeometryProxy,
        selection: CGRect?,
        focus: CGRect?,
        vertical: Bool
    ) -> ReaderWindowPlacement.Input {
        func rect(_ frame: CGRect?) -> ReaderWindowPlacement.Rect {
            guard let frame, !frame.isNull, !frame.isInfinite else {
                return ReaderWindowPlacement.Rect(x: 0, y: 0, width: 0, height: 0)
            }
            return ReaderWindowPlacement.Rect(
                x: frame.minX, y: frame.minY, width: frame.width, height: frame.height
            )
        }
        let top = max(geometry.safeAreaInsets.top, model.isChromeVisible ? topChromeHeight + 12 : 12)
        let bottom = max(geometry.safeAreaInsets.bottom, model.isChromeVisible ? bottomChromeHeight + 12 : 12)
        let font = JerreaderParagraphLayout.font(for: dynamicTypeSize, maximumPointSize: nil)
        // The fixed action row under the meanings counts in the header's height
        // and raises the cap by its own (2.10.0 R2, the shared rule).
        let footer = ReaderWordWindowFooter.isOffered(window.phase) ? Double(ReaderWordWindowFooter.height) : 0
        return ReaderWindowPlacement.Input(
            screenWidth: geometry.size.width,
            screenHeight: geometry.size.height,
            safe: ReaderWindowPlacement.Rect(
                x: geometry.safeAreaInsets.leading,
                y: top,
                width: max(1, geometry.size.width - geometry.safeAreaInsets.leading - geometry.safeAreaInsets.trailing),
                height: max(geometry.size.height - top - bottom, 1)
            ),
            focus: rect(focus ?? selection),
            selection: rect(selection),
            vertical: vertical,
            kind: .word,
            contentHeight: ReaderWindowPlacement.minimumHeight,
            headerHeight: 44 + footer,
            lineHeight: Double(font.lineHeight + 5),
            contentWidth: Self.naturalWidth(for: window),
            footerHeight: footer
        )
    }

    private func dragGesture() -> some Gesture {
        DragGesture(minimumDistance: 2, coordinateSpace: .global)
            .updating($dragState) { value, state, transaction in
                transaction.disablesAnimations = true
                transaction.animation = nil
                state = ReaderWordWindowDragState(translation: value.translation, isActive: true)
            }
            .onEnded { value in
                // Thrown away by the header (SPEC 2.4), as the translation.
                let frame = layoutState.lastFrame
                if ReaderWindowDismissal.shouldDismiss(
                    translationX: value.translation.width,
                    translationY: value.translation.height,
                    velocityX: value.velocity.width,
                    velocityY: value.velocity.height,
                    windowWidth: frame.width,
                    windowHeight: frame.height
                ) {
                    model.dismissTranslation()
                    return
                }
                var transaction = Transaction(animation: nil)
                transaction.disablesAnimations = true
                withTransaction(transaction) {
                    manualOrigin = frame.origin
                }
            }
    }
}

private struct ReaderWordWindowDragState: Equatable {
    let translation: CGSize
    let isActive: Bool

    static let inactive = ReaderWordWindowDragState(translation: .zero, isActive: false)
}

/// The word window itself: header (grabber and 关闭) over the word card.
private struct ReaderWordWindowCard<HandleGesture: Gesture>: View {
    @Environment(\.readerPaper) private var preference
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorScheme) private var colorScheme
    let model: EPUBReaderViewModel
    let window: ReaderWordWindowState
    let isDragging: Bool
    let isResized: Bool
    let actionsInMenu: Bool
    let handleGesture: HandleGesture
    let onMore: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: JerreaderRadius.card, style: .continuous)
        VStack(spacing: 0) {
            header
                .readerWindowRow(0)
            cardBody
                .readerWindowRow(1)
            if ReaderWordWindowFooter.isOffered(window.phase) && !actionsInMenu {
                ReaderWordWindowActions(model: model, window: window, isResized: isResized)
                    .readerWindowRow(2)
            }
        }
        .frame(minHeight: 88, alignment: .top)
        .jerreaderGlassCardSurface(
            in: shape,
            paper: colorScheme == .dark ? JerreaderTheme.raisedPaper : JerreaderTheme.paper,
            dark: colorScheme == .dark,
            hasShadow: colorScheme != .dark && !isDragging,
            paperOpacity: Double(preference.wrappedValue.percent) / 100,
            contribution: preference.wrappedValue.contribution
        )
        .animation(
            reduceMotion || isDragging || ReaderWindowMotion.isGrowing ? nil : JerreaderMotion.stateChange,
            value: window.phase
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("word-window")
    }

    // MARK: Header

    private var header: some View {
        ZStack {
            // The grabber and its drag zone: the bar itself with 12 around it.
            Color.clear
                .frame(width: ReaderCardHeaderMetrics.grabberWidth + 24, height: 5 + 24)
                .contentShape(Rectangle())
                .gesture(handleGesture)
                .accessibilityElement()
                .accessibilityLabel("移动查词浮窗")
                .accessibilityHint("拖动到屏幕中的其他位置")
                .accessibilityIdentifier("word-window-drag-handle")

            HStack(spacing: 0) {
                Spacer(minLength: 0)
                Button(action: onMore) {
                    JerreaderSymbol(name: "ellipsis", size: 15)
                }
                .buttonStyle(ReaderCardIconButtonStyle(circle: 28))
                .accessibilityLabel("更多操作")
                .accessibilityIdentifier("word-window-more")
                Button {
                    model.dismissTranslation()
                } label: {
                    JerreaderSymbol(name: "xmark", size: 15)
                }
                .buttonStyle(ReaderCardIconButtonStyle(circle: 30))
                .accessibilityLabel("关闭查词")
                .accessibilityIdentifier("word-window-close")
            }
            .padding(.trailing, ReaderCardHeaderMetrics.horizontalPadding)
        }
        .frame(height: 44)
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
        .overlay {
            Capsule(style: .continuous)
                .fill(Color.primary.opacity(colorScheme == .dark ? 0.4 : 0.22))
                .frame(width: 36, height: 5)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
    }

    // MARK: Body

    private var cardBody: some View {
        ScrollView(.vertical) {
            VStack(alignment: .leading, spacing: 8) {
                titleBlock
                meaningsBlock
                senseBlock
                previousBlock
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.top, 2)
            .padding(.bottom, ReaderWordWindowFooter.isOffered(window.phase) ? 4 : 12)
            .modifier(ReaderResizeTextWidth())
        }
        .scrollBounceBehavior(.basedOnSize)
        .modifier(ReaderWindowFootFade())
        .accessibilityIdentifier("word-window-scroll-view")
    }

    private var titleBlock: some View {
        let content = window.content
        return VStack(alignment: .leading, spacing: 3) {
            Text(content?.headword ?? window.word)
                .font(.title2.weight(.bold))
                .foregroundStyle(.primary)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("word-window-headword")
            if content?.reading != nil || content?.partOfSpeech != nil || window.isHomograph {
                HStack(spacing: 8) {
                    if let reading = content?.reading {
                        Text(reading)
                            .font(.subheadline)
                            .foregroundStyle(JerreaderTheme.secondaryText)
                            .accessibilityIdentifier("word-window-reading")
                    }
                    if let partOfSpeech = content?.partOfSpeech {
                        Text(partOfSpeech)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(JerreaderTheme.accent)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 2)
                            .background(JerreaderTheme.accentFill, in: Capsule())
                            .lineLimit(1)
                            .accessibilityIdentifier("word-window-pos")
                    }
                    if window.isHomograph {
                        LearningChip(text: WordCardRules.homographLabel, tint: JerreaderTheme.vermilion)
                            .accessibilityIdentifier("word-window-homograph")
                    }
                }
            }
        }
    }

    /// 本句里：… , one line from the AI after about a second; nothing is drawn when none came (the window does not
    /// show the lookup count).
    @ViewBuilder
    private var senseBlock: some View {
        if let sense = window.senseLine {
            Text(WordCardRules.senseLine(sense))
                .font(.subheadline)
                .foregroundStyle(.primary)
                .fixedSize(horizontal: false, vertical: true)
                .transition(.opacity)
                .accessibilityIdentifier("word-window-sense")
        }
    }

    /// 上次：意思 · 原句 of a word being learned.
    @ViewBuilder
    private var previousBlock: some View {
        if let previous = window.previousLine {
            Text(previous)
                .font(.footnote)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("word-window-previous")
        }
    }

    @ViewBuilder
    private var meaningsBlock: some View {
        switch window.phase {
        case .loading:
            ProgressView()
                .controlSize(.small)
                .accessibilityLabel("正在查词")
                .accessibilityIdentifier("word-window-loading")
        case let .loaded(content):
            if content.meanings.isEmpty {
                unknownNote
            } else {
                // A long press selects any part of it (2.8.0), as on the translation.
                JerreaderParagraphText(
                    text: content.meaningsText,
                    accessibilityText: "词义：\(content.meaningsText)",
                    identifier: "word-window-meanings"
                )
            }
        case .notFound:
            unknownNote
        }
    }

    private var unknownNote: some View {
        Text(ReaderWordWindowState.notFoundMessage)
            .font(.subheadline)
            .foregroundStyle(JerreaderTheme.secondaryText)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityIdentifier("word-window-unknown")
    }
}

// The same row is available in 更多 when a manual resize leaves no room below the text.
private struct ReaderWordWindowActions: View {
    let model: EPUBReaderViewModel
    let window: ReaderWordWindowState
    let isResized: Bool
    var close: () -> Void = {}

    /// 发音 · 加入生词本 · 详细 in one row 44 high that does not scroll with
    /// the meanings (a word the dictionary does not have: 详细 alone). When
    /// the three do not fit with their icons (a narrow side window beside a
    /// vertical column, a large system font) the icons go first, then the
    /// gaps close up; the row never wraps to a second line.
    var body: some View {
        Group {
            if isResized {
                // A size of the reader's own: icons alone when the row is full
                // (200, the narrowest, always holds the three).
                ViewThatFits(in: .horizontal) {
                    footerButtons(compact: false, spacing: 8)
                    footerButtons(compact: true, iconOnly: true, spacing: 2)
                }
            } else {
                ViewThatFits(in: .horizontal) {
                    footerButtons(compact: false, spacing: 8)
                    footerButtons(compact: true, spacing: 8)
                    footerButtons(compact: true, spacing: 2)
                }
            }
        }
        .padding(.horizontal, 16)
        .frame(height: ReaderWordWindowFooter.height)
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("word-window-actions")
    }

    private func footerButtons(compact: Bool, iconOnly: Bool = false, spacing: CGFloat) -> some View {
        HStack(spacing: spacing) {
            if case .loaded = window.phase {
                speakButton
                addButton(compact: compact, iconOnly: iconOnly)
            }
            Spacer(minLength: 0)
            detailButton(compact: compact, iconOnly: iconOnly)
        }
    }

    private var speakButton: some View {
        Button {
            model.toggleWordWindowSpeech()
            close()
        } label: {
            Image(systemName: model.isSpeakingWordWindow ? "stop.fill" : "speaker.wave.2")
                .font(.system(size: 14, weight: .semibold))
                .accessibilityHidden(true)
        }
        .buttonStyle(ReaderCardIconButtonStyle(isOn: model.isSpeakingWordWindow, circle: 32))
        .accessibilityLabel(model.isSpeakingWordWindow ? "停止发音" : "发音")
        .accessibilityIdentifier("word-window-speak")
    }

    @ViewBuilder
    private func addButton(compact: Bool, iconOnly: Bool) -> some View {
        if window.content != nil {
            let isIn = window.isInVocabulary
            Button {
                model.addWordWindowToVocabulary()
                close()
            } label: {
                HStack(spacing: 5) {
                    if !compact || iconOnly {
                        JerreaderSymbol(name: isIn ? "bookmark.fill" : "bookmark", size: 13)
                    }
                    if !iconOnly {
                        Text(isIn ? "已加入" : "加入生词本")
                    }
                }
                .font(.footnote.weight(.semibold))
                .foregroundStyle(JerreaderTheme.accent)
                .padding(.horizontal, 12)
                .frame(minHeight: 36)
                .background(JerreaderTheme.accentFill, in: Capsule())
                .contentShape(Capsule())
            }
            .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.96))
            .disabled(isIn)
            .accessibilityLabel(isIn ? "已加入生词本" : "加入生词本")
            .accessibilityIdentifier("word-window-add")
        }
    }

    private func detailButton(compact: Bool, iconOnly: Bool) -> some View {
        Button {
            model.openWordWindowDetail()
            close()
        } label: {
            HStack(spacing: 3) {
                if !iconOnly {
                    Text("详细")
                }
                if !compact || iconOnly {
                    Image(systemName: "chevron.right")
                        .font(.system(size: 10, weight: .bold))
                }
            }
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.primary)
            .padding(.horizontal, 12)
            .frame(minHeight: 36)
            .background(Color.primary.opacity(0.06), in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.96))
        .accessibilityLabel("详细")
        .accessibilityHint("打开完整的语境查词")
        .accessibilityIdentifier("word-window-detail")
    }
}
