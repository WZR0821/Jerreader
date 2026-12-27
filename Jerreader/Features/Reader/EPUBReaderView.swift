import SwiftData
import SwiftUI
import UIKit
@preconcurrency import Translation

extension EnvironmentValues {
    @Entry var shelfZoomSource: Bool? = nil
}

private struct ReaderWindowAnchor: UIViewRepresentable {
    let view: UIView
    func makeUIView(context: Context) -> UIView { view }
    func updateUIView(_ uiView: UIView, context: Context) {}
}

struct EPUBReaderScreen: View {
    @Environment(\.shelfZoomSource) private var zoomSource
    @State private var closeAnchor = UIView()
    @State private var showOpeningStatus = false
    @State private var closing = false
#if DEBUG
    // XCTest's next tap waits for a presentation to settle. Exercise the actual
    // close handler before that instead, only in the generated sample session.
    @MainActor private static var interruptionDelays = [100, 200, 400]
#endif
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    /// With accessibility text sizes 手输 keeps its dialog (2.6.0).
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    // `@State` owns the observable model for the life of the screen.
    @State private var model: EPUBReaderViewModel
    @State private var isShowingNavigation = false
    @State private var foldedChapters: Set<UUID> = []
    @State private var lastSearchHit: UUID?
    /// Source of the zoom from the title button into 阅读导航 (iOS 26).
    @Namespace private var navigationTransitionNamespace
    private static let navigationTransitionID = "reader-title-navigation"
    @State private var isShowingSettings = false
    @State private var opensTranslationSettings = false
    @State private var scrubbedProgress: Double?
    @State private var isScrubbing = false
    @State private var scrubSettleTask: Task<Void, Never>?
    // 章节刻度尺 (3.0.0 SPEC 9.6).
    @State private var rulerStart = 0.0
    @State private var riffle: ReaderRuler.Riffle?
    @State private var riffleSheets: [ReaderRulerSheet] = []
    @State private var rulerOrigin = ReaderRuler.Origin()
    /// Locations reported until then are the ruler's own jump landing, not page turns.
    @State private var rulerJumpSettles = Date.distantPast
    @State private var rulerSlidesBack = false
    @AppStorage(ReaderAppearanceDefaults.showsProgressKey)
    private var showsReadingProgress = true
    @AppStorage(ReaderInterfaceDefaults.immersiveReadingKey)
    private var immersiveReading = true
    @AppStorage(ReaderInterfaceDefaults.topTransparencyKey)
    private var topBarTransparency = ReaderInterfaceDefaults.barTransparency
    @AppStorage(ReaderInterfaceDefaults.bottomTransparencyKey)
    private var bottomBarTransparency = ReaderInterfaceDefaults.barTransparency
    @AppStorage(ReaderInterfaceDefaults.layoutModeKey)
    private var layoutModeRawValue = ReaderLayoutMode.standard.rawValue
    @AppStorage(ReaderInterfaceDefaults.verticalMarginsKey)
    private var verticalMargins = 1.0
    /// Measured, so the page sits exactly between the bars in the standard
    /// layout whatever the text size or the progress-row setting.
    @State private var topChromeHeight: CGFloat = 44
    @ScaledMetric(relativeTo: .caption) private var chapterCellHeight: CGFloat = 32
    /// The 2.0 bar with its progress rows (6 + 18 + 26 + 48), so the first
    /// layout already matches the measured height.
    @State private var bottomChromeHeight: CGFloat = 78
    /// Bumped by the bookmark button only, so the bounce and the haptic
    /// follow a tap rather than every page that happens to be bookmarked.
    @State private var bookmarkAddedCount = 0
    @State private var bookmarkEvent = 0
    @State private var bookmarkRemovedCount = 0

    init(
        book: BookRecord,
        modelContext: ModelContext,
        translationSettings: TranslationSettingsStore,
        initialLocatorJSON: String? = nil,
        initialComicPage: Int? = nil,
        flashRegion: LearningRegion? = nil
    ) {
        _model = State(
            initialValue: EPUBReaderViewModel(
                book: book,
                modelContext: modelContext,
                translationSettings: translationSettings,
                initialLocatorJSON: initialLocatorJSON,
                initialComicPage: initialComicPage,
                flashRegion: flashRegion
            )
        )
    }

    private var readerPaperKind: String {
        model.isComicBook ? "comic" : (model.book.format == .pdf ? "pdf" : "novel")
    }

    @ViewBuilder
    private var readerPageLayers: some View {
        // Only the layout mode moves the page: showing or hiding the bars
        // in the immersive layout must never make Readium paginate again.
        readerContent
            .transaction { $0.animation = nil }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .clipped()
            .padding(.top, reservesChromeSpace ? topChromeHeight : 0)
            .padding(.bottom, reservesChromeSpace ? bottomChromeHeight : 0)

        rulerLayers

        ReaderBookmarkFlag(marked: model.isCurrentLocationBookmarked,
                           event: bookmarkEvent,
                           chrome: model.isChromeVisible)
            .id(model.bookmarkPageKey)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .zIndex(1.5)
    }

    private var readerLayers: some View {
        ZStack {
            readerPageLayers

            // Each bar fades and slides on its own (see `readerChrome`); the
            // pair stops taking touches and leaves VoiceOver as one.
            readerChrome
                .allowsHitTesting(model.isChromeVisible)
                .accessibilityHidden(!model.isChromeVisible)
                .zIndex(1)

            if model.layoutMode == .immersive, !model.isChromeVisible {
                immersiveRevealZones
                    .zIndex(1)
            }

            if model.isQuickSentenceTranslationEnabled,
               model.isQuickTranslationIndicatorVisible,
               !model.isChromeVisible,
               model.presentedTranslationRequest == nil,
               model.readerActivityMessage == nil
            {
                quickTranslationIndicator
                    .onAppear {
                        model.quickTranslationIndicatorDidAppear()
                    }
                    .onDisappear {
                        model.quickTranslationIndicatorDidDisappear()
                    }
                    .zIndex(1)
            }

            // 输入原文 (手输, 2.6.0) is a card before anything is translated.
            if model.presentedTranslationRequest != nil || model.isRevisingComicSource {
                ReaderTranslationLayer(
                    model: model,
                    topChromeHeight: topChromeHeight,
                    bottomChromeHeight: bottomChromeHeight,
                    onOpenSettings: {
                        opensTranslationSettings = true
                        openReaderSettings()
                    }
                )
                .transition(translationLayerTransition)
                .zIndex(2)
            }

            // 轻点词 (2.10.0): the word card, the same window as the translation.
            if let wordWindow = model.wordWindow {
                ReaderWordWindowLayer(
                    model: model,
                    window: wordWindow,
                    topChromeHeight: topChromeHeight,
                    bottomChromeHeight: bottomChromeHeight
                )
                .id(wordWindow.id)
                .transition(translationLayerTransition)
                .zIndex(2)
            }

            if model.isComicReading {
                comicReadingBar
                    .transition(.opacity.combined(with: .scale(scale: 0.96)))
                    .zIndex(3)
            } else if let activity = model.readerActivityMessage {
                readerActivityIndicator(activity)
                    .transition(.opacity.combined(with: .scale(scale: 0.96)))
                    .zIndex(3)
            } else if let progress = model.comicPageTranslation.progress {
                // 整页翻译 (2.5.0): 识字 i/n, then 翻译中…, gone once the page is done.
                comicPageTranslationProgress(progress)
                    .transition(.opacity.combined(with: .scale(scale: 0.96)))
                    .zIndex(3)
            } else if model.comicPageTranslation.failed {
                comicPageTranslationFailureBar
                    .transition(.move(edge: .top).combined(with: .opacity))
                    .zIndex(3)
            }

            // 已存为笔记 and the other short notices of the card's AI bar.
            if let toast = model.cardAI.toast, model.readerActivityMessage == nil {
                VStack {
                    ReaderCardAIToastView(text: toast.text)
                    Spacer(minLength: 0)
                }
                .padding(.top, noticeTopClearance)
                .safeAreaPadding(.top, 8)
                .allowsHitTesting(false)
                .id(toast.id)
                .transition(.move(edge: .top).combined(with: .opacity))
                .zIndex(3)
            }

            // A comic's 已记住 / 没有保存成功 with 撤销 or 重试 (2.2.2).
            if let notice = model.comicStateNotice, model.readerActivityMessage == nil {
                comicStateNoticeBar(notice)
                    .id(model.comicStateNoticeSerial)
                    .transition(.move(edge: .top).combined(with: .opacity))
                    .zIndex(4)
            }
        }
    }

    private var animatedReader: some View {
        readerLayers
        // The follow-up field's keyboard must not resize the page, which
        // would make Readium paginate again; the card moves above the
        // keyboard by itself (ReaderTranslationLayer).
        .modifier(ReaderPaperProvider(kind: readerPaperKind))
        .ignoresSafeArea(.keyboard)
        .background(readerBackground.ignoresSafeArea())
        .background(ReaderWindowAnchor(view: closeAnchor).allowsHitTesting(false).accessibilityHidden(true))
        .task {
            guard zoomSource == true else { return }
            try? await Task.sleep(for: .milliseconds(900))
            if !Task.isCancelled { showOpeningStatus = true }
        }
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: model.presentedTranslationRequest?.id
        )
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: model.isRevisingComicSource
        )
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: model.readerActivityMessage
        )
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: model.cardAI.toast?.id
        )
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: model.comicStateNoticeSerial
        )
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: model.isComicReading
        )
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: model.comicPageTranslation
        )
    }

    var body: some View {
        animatedReader
#if DEBUG
        .overlay(alignment: .topLeading) {
            if ProcessInfo.processInfo.arguments.contains("--jerreader-count-translation-requests") {
                Color.clear.frame(width: 1, height: 1)
                    .accessibilityElement()
                    .accessibilityIdentifier("reader-card-service-attempts")
                    .accessibilityLabel("翻译请求次数")
                    .accessibilityValue(Text(String(model.cardServiceAttempts)))
                    .allowsHitTesting(false)
            }
        }
#endif
        // 整页翻译这一页？ (2.5.0): a sheet, not an alert, so the count of
        // what is sent fills in once the page has been read (an alert keeps
        // the message it opened with). Pulling it down is 取消.
        .sheet(
            isPresented: Binding(
                get: { model.isComicPageTranslationConfirmationPresented },
                set: { model.isComicPageTranslationConfirmationPresented = $0 }
            ),
            onDismiss: { model.cancelComicPageTranslation() }
        ) {
            ComicPageTranslationConfirmationSheet(model: model)
        }
        .background {
            if model.isComicTypedEntryPresented {
                ReaderSourceAlert(
                    isPresented: $model.isComicTypedEntryPresented,
                    title: "输入原文",
                    message: model.comicTypedEntryRemembers
                        ? "输入的原文会记在这本书里，下次点到这里直接用。"
                        : "只翻译这次输入的文字，不会记在这本书里。",
                    initialText: "",
                    submit: "翻译",
                    onSubmit: model.translateComicTypedText
                )
                .frame(width: 0, height: 0)
            }
        }
        // The immersive layout is full screen by definition; the standard one
        // keeps the separate status-bar choice.
        .statusBarHidden(immersiveReading || model.layoutMode == .immersive)
        .preferredColorScheme(prefersDarkReaderChrome ? .dark : .light)
        // The bookmark haptic now belongs to the bookmark button, so turning
        // onto a bookmarked page no longer buzzes.
        .sensoryFeedback(
            .selection,
            trigger: model.isQuickSentenceTranslationEnabled
        )
        .task {
            model.setReadingActive(scenePhase == .active)
            await model.load()
            model.setReadingActive(scenePhase == .active)
#if DEBUG
            await model.prepareSelectionUITestIfNeeded()
#endif
            // The page has settled: before the first sentence is tapped.
            try? await Task.sleep(for: .seconds(1))
            if !Task.isCancelled { JerreaderParagraphTextView.warmUp() }
        }
        .translationTask(model.translationConfiguration) { session in
            let service: any TranslationService = AppleTranslationService(session: session)
            await model.performPendingTranslation(using: service)
        }
        // 整页翻译 with the system translator (2.5.0): a session of its own,
        // so a page and the card never wait on each other.
        .translationTask(model.pageTranslationConfiguration) { session in
            await model.performApplePageTranslation(using: AppleTranslationService(session: session))
        }
        .sheet(isPresented: $isShowingNavigation) {
            ReaderNavigationSheet(model: model, foldedChapters: $foldedChapters, lastSearchHit: $lastSearchHit) {
                isShowingNavigation = false
            }
            .readerNavigationZoomTransition(id: Self.navigationTransitionID, in: navigationTransitionNamespace)
            .jerreaderPageSheet(expandable: true)
        }
        .sheet(
            isPresented: $isShowingSettings,
            // A comic page shows only translations made with the settings
            // as they are now (2.5.0).
            onDismiss: { model.comicPageTranslationSettingsMayHaveChanged() }
        ) {
            ReaderSettingsView(model: model, translationOnly: opensTranslationSettings)
                .modifier(ReaderPaperProvider(kind: readerPaperKind))
                .jerreaderPageSheet()
        }
        .sheet(item: $model.presentedAnnotationEditor) { draft in
            ReaderAnnotationEditor(
                draft: draft,
                onSave: { note, color in
                    model.saveAnnotation(draft, noteText: note, color: color)
                },
                onDelete: draft.annotationID == nil
                    ? nil
                    : { model.deletePresentedAnnotation() }
            )
            .jerreaderPageSheet(expandable: true)
        }
        .sheet(
            isPresented: $model.isShowingContextualLookup,
            onDismiss: { model.contextualLookupDismissed() }
        ) {
            NavigationStack {
                LookupView(translationSettings: model.translationSettings,
                    initialWord: model.shortTapLookup?.word
                        ?? model.translationState.request?.sourceText ?? "",
                    initialContext: model.shortTapLookup?.context
                        ?? model.translationState.request?.contextText
                        ?? model.translationState.request?.sourceText ?? "",
                    language: model.shortTapLookup?.language
                        ?? model.translationState.request?.sourceLanguage,
                    sourceBookID: model.book.id, sourceBookTitle: model.book.title,
                    cardCountedLookup: model.cardCountedLookup,
                    encounterContext: model.cardEncounterContext)
                    .navigationTitle("语境查词")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement: .confirmationAction) {
                        Button("关闭") { model.isShowingContextualLookup = false }
                    } }
            }
            .jerreaderPageSheet()
        }
        .sheet(isPresented: $model.isShowingContextExplanation) {
            ReaderContextExplanationSheet(model: model)
                .jerreaderPageSheet(expandable: true)
        }
        .modifier(ReaderCardAISheets(model: model, cardAI: model.cardAI))
        .alert(
            "阅读器提示",
            isPresented: Binding(
                get: { model.readerAlertMessage != nil },
                set: { if !$0 { model.readerAlertMessage = nil } }
            )
        ) {
            Button("好") { model.readerAlertMessage = nil }
        } message: {
            Text(model.readerAlertMessage ?? "")
        }
        .onChange(of: scenePhase) {
            model.setReadingActive(scenePhase == .active)
        }
        .onChange(of: layoutModeRawValue) {
            model.setLayoutMode(ReaderLayoutMode(rawValue: layoutModeRawValue) ?? .standard)
        }
        .onChange(of: verticalMargins) {
            model.controller?.refreshContentInsets()
        }
#if DEBUG
        .task {
            guard zoomSource == true,
                  ProcessInfo.processInfo.arguments.contains("--jerreader-interrupt-entry"),
                  ProcessInfo.processInfo.arguments.contains("--jerreader-sample-text-ui-test"),
                  let ms = Self.interruptionDelays.first else { return }
            Self.interruptionDelays.removeFirst()
            do { try await Task.sleep(for: .milliseconds(ms)) } catch { return }
            closeReader()
        }
#endif
        .onDisappear {
            model.close()
        }
    }

    @ViewBuilder
    private var readerContent: some View {
        switch model.loadState {
        case .loading:
            VStack(spacing: 16) {
                JerreaderLoadingGlyph(systemImage: "book.pages.fill", size: 68)
                Text("正在打开《\(model.book.title)》")
                    .font(.headline)
                Text("正在由 Readium 解析 \(model.book.format.displayName) 内容")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
            }
            .multilineTextAlignment(.center)
            .jerreaderPaperCard(padding: 26, radius: JerreaderRadius.hero, hasShadow: true)
            .padding(28)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .opacity(zoomSource == true && !showOpeningStatus ? 0 : 1)
        case .ready:
            if let controller = model.controller {
                PublicationReaderContainer(controller: controller)
            } else {
                readerFailure(ReaderError.navigatorUnavailable.localizedDescription)
            }
        case let .failed(message):
            readerFailure(message)
        }
    }

    /// The standard layout lays the page out between the bars; the immersive
    /// one lets them float over a full-screen page.
    private var reservesChromeSpace: Bool {
        model.layoutMode == .standard
    }

    /// The window layers make their own entrance (`ReaderWindowAppear`), so
    /// only their removal is a transition.
    private var translationLayerTransition: AnyTransition {
        .asymmetric(
            insertion: .identity,
            removal: reduceMotion
                ? .opacity.animation(.easeInOut(duration: 0.18))
                : .readerWindowClose.animation(.interpolatingSpring(stiffness: 300, damping: 34))
        )
    }

    private var readerChrome: some View {
        VStack(spacing: 0) {
            // Heights are measured before the show/hide offset, which never
            // moves the layout frame, so the page keeps its place.
            topChromeBar
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                    if abs(height - topChromeHeight) > 0.5 { topChromeHeight = height }
                }
                .readerChromeBar(isVisible: model.isChromeVisible, edge: .top)

            Spacer(minLength: 0)

            bottomChromeBar
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                    if abs(height - bottomChromeHeight) > 0.5 { bottomChromeHeight = height }
                }
                .readerChromeBar(isVisible: model.isChromeVisible, edge: .bottom)
        }
    }

    /// In the immersive layout a tap on the text looks a word up or
    /// translates, so the blank strips above and below the text bring the bars
    /// back. Each covers the safe area and the page's own edge inset, never a
    /// line of text.
    private var immersiveRevealZones: some View {
        GeometryReader { geometry in
            // The strip follows 上下边距 so it never reaches a line of text, but
            // keeps a height a finger can find when the margin is set to none
            // on a phone with no safe area at that edge.
            let edge = max(
                (model.isReflowableBook
                    ? ReaderInterfaceDefaults.pageEdgeInset(verticalMargins: verticalMargins)
                    : ReaderInterfaceDefaults.contentEdgeInset) - 2,
                0
            )
            VStack(spacing: 0) {
                immersiveRevealZone(
                    height: geometry.safeAreaInsets.top + max(edge, model.book.format == .pdf ? 44 : 12),
                    identifier: "reader-reveal-top"
                )
                Spacer(minLength: 0)
                immersiveRevealZone(
                    height: geometry.safeAreaInsets.bottom + max(edge, model.book.format == .pdf ? 44 : 12),
                    identifier: "reader-reveal-bottom"
                )
            }
            // Keep both corner targets inside the page's system gesture boundary.
            .padding(.horizontal, ReaderTapArbitration.systemEdge + 1)
            .ignoresSafeArea()
        }
    }

    private func immersiveRevealZone(height: CGFloat, identifier: String) -> some View {
        Button {
            model.showReaderControls()
        } label: {
            Color.clear
                .frame(maxWidth: .infinity)
                .frame(height: height)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("显示阅读控制")
        .accessibilityIdentifier(identifier)
    }

    /// Close, the book and chapter (the button for 目录), then 书签, AI and Aa. 44pt tall: the
    /// title block is capped at xxxLarge so the bar does not crowd the page.
    /// Before iOS 26 the bar is a strip of the page colour over the bar
    /// material. From iOS 26 (2.8.0) two glass capsules float over the page:
    /// close with the title on the left, the buttons on the right.
    @ViewBuilder
    private var topChromeBar: some View {
        if JerreaderGlass.isActive {
            HStack(spacing: 8) {
                HStack(spacing: 0) {
                    closeChromeButton
                    chromeTitle
                        .padding(.leading, 2)
                        .padding(.trailing, 16)
                }
                .jerreaderReaderBarGlass(in: Capsule(), page: readerBackground)

                Spacer(minLength: 4)

                chromeTrailingButtons
                    .padding(.horizontal, 2)
                    .jerreaderReaderBarGlass(in: Capsule(), page: readerBackground)
            }
            .jerreaderGlassContainer(spacing: 8)
            .padding(.horizontal, 10)
            .frame(maxWidth: 780)
            .frame(maxWidth: .infinity)
            // 2.9.0: over the text the page colour fades out under the bar, so
            // the book's title is not read through the glass over the first
            // line. 2.10.0: in the standard layout too, and lighter.
            .background {
                JerreaderEdgeFade(color: readerBackground, edge: .top)
            }
        } else {
            HStack(spacing: 0) {
                closeChromeButton
                chromeTitle
                    .padding(.leading, 4)
                Spacer(minLength: 4)
                chromeTrailingButtons
            }
            .padding(.horizontal, 6)
            .frame(maxWidth: 780)
            .frame(maxWidth: .infinity)
            .background {
                ReaderBarSurface(
                    pageColor: readerBackground,
                    opacity: ReaderInterfaceDefaults.backgroundOpacity(topBarTransparency),
                    edge: .top
                )
            }
        }
    }

    private var closeChromeButton: some View {
        chromeButton(systemImage: "xmark") { closeReader() }
            .accessibilityLabel("关闭阅读器")
    }

    private func closeReader() {
        guard !closing else { return }
        model.flushProgress()
        guard let zoomSource, !zoomSource || !model.onOpeningScreen,
              let window = closeAnchor.window,
              let page = window.snapshotView(afterScreenUpdates: false) else {
            dismiss()
            return
        }
        closing = true
        // Uncover the live shelf immediately. Only this transient view fades,
        // so a new selection can start before the previous dismissal ends.
        page.frame = window.bounds
        page.isUserInteractionEnabled = false
        page.accessibilityElementsHidden = true
        window.addSubview(page)
        var transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) { dismiss() }
        let reduced = reduceMotion
        UIView.animate(withDuration: reduced ? 0.18 : (zoomSource ? 0.36 : 0.24), delay: 0, options: [.curveEaseOut, .allowUserInteraction]) {
            page.alpha = 0
            if !reduced { page.transform = CGAffineTransform(scaleX: 0.94, y: 0.94) }
        } completion: { _ in page.removeFromSuperview() }
    }

    /// The book and the chapter, one line each, as one button (2.9.0): it
    /// opens 阅读导航 as the 目录 button on the right did (a comic opens on its
    /// 书签). The small chevron after the book name says it opens something.
    /// The accessibility name stays 目录与阅读导航 (书签列表 on a comic); the
    /// value is the book and the chapter.
    private var chromeTitle: some View {
        Button {
            model.noteChromeInteraction()
            openReaderNavigation()
        } label: {
            VStack(alignment: .leading, spacing: 1) {
                HStack(spacing: 4) {
                    Text(model.book.title)
                        .font(.headline)
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Image(systemName: "chevron.down")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .accessibilityHidden(true)
                }
                Text(model.chapterTitle)
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .lineLimit(1)
            }
            .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
            .frame(minHeight: ReaderChromeMetrics.hitSize)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        // An empty layer is the source: the zoom hides what it starts from, which
        // left the capsule blank for as long as the half-height sheet stood open.
        .background {
            Color.clear.readerNavigationTransitionSource(id: Self.navigationTransitionID, in: navigationTransitionNamespace)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(ReaderTitleButtonAccessibility.label(isComic: model.isComicBook))
        .accessibilityValue(
            ReaderTitleButtonAccessibility.value(
                bookTitle: model.book.title,
                chapterTitle: model.chapterTitle
            )
        )
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier(ReaderTitleButtonAccessibility.identifier)
    }

    /// Readium's page takes the first responder as it appears and keeps it under a
    /// sheet; a menu opened in 阅读设置 then brought up the software keyboard. The
    /// app takes no key presses from the page, so it lets go before the sheet opens.
    private func openReaderSettings() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
        isShowingSettings = true
    }

    /// 阅读导航 opens on 目录, or on 书签 for a comic.
    private func openReaderNavigation() {
        model.dismissTranslation()  // 2.10.0: opening 目录 closes the window.
        isShowingNavigation = true
    }

    /// 书签, AI (整页翻译 on a comic) and Aa. The 目录 button moved into the
    /// title in 2.9.0.
    private var chromeTrailingButtons: some View {
        HStack(spacing: 0) {
            // Bookmarking is a one-tap, frequently repeated action and its
            // state is worth showing continuously; burying it in a menu
            // hid both the action and whether the page was already saved.
            // Adding one bounces the glyph with a success haptic; removing
            // one gives a light tap.
            Button {
                model.noteChromeInteraction()
                let wasBookmarked = model.isCurrentLocationBookmarked
                model.toggleBookmark()
                if model.isCurrentLocationBookmarked != wasBookmarked {
                    if model.isCurrentLocationBookmarked {
                        bookmarkAddedCount += 1
                        bookmarkEvent = bookmarkAddedCount
                    } else {
                        bookmarkRemovedCount += 1
                        bookmarkEvent = -bookmarkRemovedCount
                    }
                }
            } label: {
                JerreaderSymbol(
                    name: model.isCurrentLocationBookmarked ? "bookmark.fill" : "bookmark",
                    size: ReaderChromeMetrics.iconSize
                )
                .jerreaderBounce(trigger: bookmarkAddedCount)
            }
            .buttonStyle(ReaderBarIconButtonStyle(isOn: model.isCurrentLocationBookmarked))
            .accessibilityLabel(
                model.isCurrentLocationBookmarked
                    ? "移除当前书签"
                    : "添加当前书签"
            )
            .accessibilityAddTraits(
                model.isCurrentLocationBookmarked ? .isSelected : []
            )
            .sensoryFeedback(.success, trigger: bookmarkAddedCount)
            .sensoryFeedback(.impact(weight: .light), trigger: bookmarkRemovedCount)

            // Only once the comic is open (as on Android): before that
            // there is no page to read.
            if model.isComicBook, model.comicController != nil {
                comicPageTranslateButton
            }

            chromeButton(systemImage: "textformat") {
                model.dismissTranslation()  // 2.10.0: opening 设置 closes the window.
                opensTranslationSettings = false
                openReaderSettings()
            }
            .accessibilityLabel("阅读设置")
        }
    }

    /// The bottom bar. Before iOS 26 a strip of the page colour; from iOS 26
    /// (2.8.0) one glass panel floating over the page.
    @ViewBuilder
    private var bottomChromeBar: some View {
        if JerreaderGlass.isActive {
            bottomChromeContent
                .padding(.horizontal, 12)
                .padding(.top, 4)
                .padding(.bottom, 2)
                .jerreaderGlass(in: RoundedRectangle(cornerRadius: 26, style: .continuous))
                .padding(.horizontal, 10)
                .frame(maxWidth: 660)
                .frame(maxWidth: .infinity)
                // As under the top bar (2.9.0, both layouts from 2.10.0).
                .background {
                    JerreaderEdgeFade(color: readerBackground, edge: .bottom)
                }
        } else {
            bottomChromeContent
                .padding(.horizontal, 12)
                .padding(.top, 2)
                .frame(maxWidth: 660)
                .frame(maxWidth: .infinity)
                .background {
                    ReaderBarSurface(
                        pageColor: readerBackground,
                        opacity: ReaderInterfaceDefaults.backgroundOpacity(bottomBarTransparency),
                        edge: .bottom
                    )
                }
        }
    }

    /// Two rows: the chapter and the percentage over the chapter ruler, then
    /// the page buttons around the filled 轻点翻译 circle.
    private var bottomChromeContent: some View {
        VStack(spacing: 0) {
            if showsReadingProgress {
                // One compact row, as in 1.7.0: the bars stay small so the page
                // keeps its height. A line of small text over the ruler, which
                // takes the whole width; while dragging the text fades, as the
                // sign over the finger says it.
                ZStack(alignment: .top) {
                    ReaderProgressSlider(
                        value: readerProgressBinding,
                        accessibilityLabelText: "快速调整阅读进度",
                        accessibilityValueText: scrubbedProgress == nil
                            ? "\(currentChapterLabel)，\(progressLabel)"
                            : "\(scrubTargetLabel)，\(progressLabel)",
                        // A right-to-left comic reads on leftwards, as its
                        // 下一页 arrow below points (2.2.0).
                        isMirrored: isRulerMirrored,
                        marks: rulerMarks,
                        tipText: rulerTipText,
                        isRaised: model.isChromeVisible,
                        slideAnimation: rulerSlidesBack && !reduceMotion
                            ? .interpolatingSpring(stiffness: 90, damping: 18)
                            : nil,
                        onEditingChanged: { isEditing in
                            handleProgressEditing(isEditing)
                        }
                    )
                    .onChange(of: model.progress) {
                        releaseScrubbedProgress()
                    }
                    .accessibilitySortPriority(1)

                    HStack(alignment: .firstTextBaseline, spacing: 10) {
                        // A long chapter name leaves the estimate out first.
                        HStack(alignment: .firstTextBaseline, spacing: 0) {
                            Text(scrubbedProgress == nil ? currentChapterLabel : scrubTargetLabel)
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(scrubbedProgress == nil ? JerreaderTheme.secondaryText : JerreaderTheme.accent)
                                .lineLimit(1)
                                .truncationMode(.middle)
                                .animation(nil, value: scrubbedProgress)
                                .layoutPriority(1)
                                .accessibilitySortPriority(3)
                            if let estimate = model.chapterTimeEstimate, scrubbedProgress == nil {
                                Text(" · ")
                                    .font(.caption2)
                                    .foregroundStyle(JerreaderTheme.secondaryText)
                                    .lineLimit(1)
                                    .accessibilityHidden(true)
                                Text(estimate)
                                    .font(.caption2)
                                    .foregroundStyle(JerreaderTheme.secondaryText)
                                    .lineLimit(1)
                                    .accessibilitySortPriority(2)
                                    .accessibilityIdentifier("chapter-time-estimate")
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)

                        Text(progressLabel)
                            .font(.caption.monospacedDigit().weight(.semibold))
                            .foregroundStyle(JerreaderTheme.secondaryText)
                            .lineLimit(1)
                            .contentTransition(.numericText())
                            .frame(minWidth: 34, alignment: .trailing)
                    }
                    // Touches go to the ruler under the text.
                    .allowsHitTesting(false)
                    .opacity(isScrubbing ? 0 : 1)
                    .animation(reduceMotion ? nil : .easeOut(duration: 0.15), value: isScrubbing)
                }
                // VoiceOver reads the row as before: chapter, estimate, slider, percentage.
                .accessibilityElement(children: .contain)
                // The height the row had; large text grows it.
                .frame(height: max(32, chapterCellHeight))
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .padding(.horizontal, 6)
            }

            HStack(spacing: 0) {
                if model.canGoToAdjacentChapter {
                    pageButton(systemImage: "chevron.backward.2") {
                        model.goToPreviousChapter()
                    }
                    .accessibilityLabel("上一章")
                }

                pageButton(systemImage: "chevron.left") {
                    if model.isComicBook, model.comicReadingDirection == .rightToLeft {
                        model.goForward()
                    } else {
                        model.goBackward()
                    }
                }
                .accessibilityLabel(
                    model.isComicBook && model.comicReadingDirection == .rightToLeft ? "下一页" : "上一页"
                )

                if model.supportsQuickSentenceTranslation {
                    Button {
                        model.noteChromeInteraction()
                        model.setQuickSentenceTranslationEnabled(
                            !model.isQuickSentenceTranslationEnabled
                        )
                    } label: {
                        JerreaderSymbol(
                            name: model.isQuickSentenceTranslationEnabled
                                ? "character.bubble.fill"
                                : "character.bubble",
                            size: ReaderChromeMetrics.iconSize
                        )
                        .jerreaderBounce(trigger: model.isQuickSentenceTranslationEnabled)
                    }
                    .buttonStyle(
                        ReaderTranslateToggleButtonStyle(isOn: model.isQuickSentenceTranslationEnabled)
                    )
                    .accessibilityLabel(
                        model.isQuickSentenceTranslationEnabled
                            ? "关闭轻点翻译"
                            : "开启轻点翻译"
                    )
                    .accessibilityHint(
                        model.isQuickSentenceTranslationEnabled && model.isReflowableBook
                            ? "关闭后轻点词语直接查词"
                            : "开启后轻点正文即可翻译当前\(model.quickTranslationUnit.title)"
                    )
                } else if model.isComicBook {
                    if model.comicPageTranslation.hasTranslation { comicOriginalTranslationSwitch }
                    // Both pictures use the same four slots. A second tap
                    // on the switch must not land on the crop or page button.
                    if model.comicPageTranslation.showsTranslation {
                        Color.clear
                            .frame(width: 40, height: 40)
                            .frame(maxWidth: .infinity, minHeight: ReaderChromeMetrics.hitSize)
                            .allowsHitTesting(false)
                            .accessibilityHidden(true)
                    } else {
                        pageButton(systemImage: "viewfinder") { model.armComicBoxSelection() }
                            .accessibilityLabel("框选识字")
                            .accessibilityIdentifier("comic-select-box")
                    }
                }

                pageButton(systemImage: "chevron.right") {
                    if model.isComicBook, model.comicReadingDirection == .rightToLeft {
                        model.goBackward()
                    } else {
                        model.goForward()
                    }
                }
                .accessibilityLabel(
                    model.isComicBook && model.comicReadingDirection == .rightToLeft ? "上一页" : "下一页"
                )

                if model.canGoToAdjacentChapter {
                    pageButton(systemImage: "chevron.forward.2") {
                        model.goToNextChapter()
                    }
                    .accessibilityLabel("下一章")
                }
            }
        }
    }

    /// A top-bar icon (22pt drawn glyph in a 36pt circle, 44pt hit frame).
    private func chromeButton(
        systemImage: String,
        action: @escaping () -> Void
    ) -> some View {
        Button {
            model.noteChromeInteraction()
            action()
        } label: {
            JerreaderSymbol(name: systemImage, size: ReaderChromeMetrics.iconSize)
        }
        .buttonStyle(ReaderBarIconButtonStyle())
    }

    /// A bare page-turn glyph in the page's own colours.
    private func pageButton(
        systemImage: String,
        action: @escaping () -> Void
    ) -> some View {
        Button {
            model.noteChromeInteraction()
            action()
        } label: {
            JerreaderSymbol(name: systemImage, size: ReaderChromeMetrics.iconSize)
        }
        .buttonStyle(ReaderPageButtonStyle())
    }

    private func readerFailure(_ message: String) -> some View {
        VStack(spacing: 18) {
            JerreaderSymbol(name: "exclamationmark.triangle", size: 30)
                .foregroundStyle(JerreaderTheme.vermilion)
                .frame(width: 68, height: 68)
                .background(
                    JerreaderTheme.vermilion.opacity(0.12),
                    in: RoundedRectangle(cornerRadius: JerreaderRadius.card, style: .continuous)
                )
                .accessibilityHidden(true)
            Text("无法打开这本书")
                .font(.title2.weight(.bold))
            Text(message)
                .font(.body)
                .foregroundStyle(JerreaderTheme.text)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 12) {
                Button("返回书架") { dismiss() }
                    .buttonStyle(JerreaderTintedButtonStyle())

                Button {
                    Task { await model.load() }
                } label: {
                    JerreaderLabel(title: "重新打开", icon: "arrow.clockwise", size: 16)
                }
                .buttonStyle(JerreaderPrimaryButtonStyle(height: 44, fullWidth: false))
            }
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var progressLabel: String {
        "\(Int(((scrubbedProgress ?? model.progress) * 100).rounded()))%"
    }

    /// Chapter shown when the reader is not scrubbing. Falls back to the
    /// running chapter title Readium reports for books without an outline.
    private var currentChapterLabel: String {
        if model.isComicBook {
            return model.comicPageLabel(at: nil)
        }
        return model.currentOutlineItem?.title
            ?? model.chapterTitle.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Chapter under the thumb during a drag. Resolved from the outline without
    /// navigating, so dragging stays cheap and the book does not jump around
    /// until the finger lifts.
    private var scrubTargetLabel: String {
        if model.isComicBook {
            return model.comicPageLabel(at: scrubbedProgress)
        }
        guard let target = scrubbedProgress else { return currentChapterLabel }
        return model.outlineItem(atProgression: target)?.title ?? currentChapterLabel
    }

    private var readerProgressBinding: Binding<Double> {
        Binding(
            get: { scrubbedProgress ?? model.progress },
            set: {
                let next = min(max($0, 0), 1)
                scrubbedProgress = next
                turnBlankSheet(at: next)
            }
        )
    }

    private var isRulerMirrored: Bool {
        model.isComicBook && model.comicReadingDirection == .rightToLeft
    }

    private var rulerSheetsSpineOnRight: Bool {
        model.isComicBook ? isRulerMirrored : model.publicationLayout.rightToLeft
    }

    /// Entries made up for a book without a contents list get no long tick.
    private var rulerMarks: [Int] {
        ReaderRuler.marks(model.outline.filter { !$0.isGenerated }.map {
            ReaderRuler.OutlineEntry(depth: $0.depth, start: $0.startProgression)
        })
    }

    /// A comic names the page; a book its chapter and the percentage, or the
    /// percentage alone without a contents list.
    private var rulerTipText: String {
        if model.isComicBook { return scrubTargetLabel }
        guard model.outline.contains(where: { !$0.isGenerated }) else { return progressLabel }
        return "\(scrubTargetLabel)，\(progressLabel)"
    }

    private func turnBlankSheet(at progression: Double) {
        guard isScrubbing, let state = riffle else { return }
        let step = ReaderRuler.riffle(
            state,
            ms: ProcessInfo.processInfo.systemUptime * 1000,
            cell: progression * Double(ReaderRuler.lastCell),
            reduceMotion: reduceMotion
        )
        riffle = step.state
        guard let turnsBack = step.sheetTurnsBack else { return }
        let sheet = ReaderRulerSheet(turnsBack: turnsBack)
        riffleSheets.append(sheet)
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(Int(ReaderRuler.sheetDuration)))
            riffleSheets.removeAll { $0.id == sheet.id }
        }
    }

    /// The ruler's blank sheets over the page and under the bars, the tube of
    /// an immersive page whose bars are away, and 回到原处 above the bars.
    @ViewBuilder
    private var rulerLayers: some View {
        ForEach(riffleSheets) { sheet in
            ReaderRulerSheetView(
                color: readerBackground,
                turnsBack: sheet.turnsBack,
                spineOnRight: rulerSheetsSpineOnRight
            )
            .ignoresSafeArea()
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .zIndex(0.5)
        }

        if model.layoutMode == .immersive, showsReadingProgress {
            ReaderRulerTube(value: model.progress, isMirrored: isRulerMirrored)
                .padding(.horizontal, 34)
                .padding(.bottom, 4)
                .frame(maxHeight: .infinity, alignment: .bottom)
                .opacity(model.isChromeVisible ? 0 : 1)
                .zIndex(0.6)
        }

        rulerOriginLayer
            .zIndex(1.5)
    }

    /// 回到原处 N%, over the foot of the page until three page turns.
    private var rulerOriginLayer: some View {
        let percent = ReaderRuler.originPercent(
            rulerOrigin,
            here: scrubbedProgress ?? model.progress,
            dragging: isScrubbing
        )
        return VStack(spacing: 0) {
            Spacer(minLength: 0)
            if let percent {
                Button {
                    returnToRulerOrigin()
                } label: {
                    Text("回到原处 \(percent)%")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(JerreaderTheme.accent)
                        .padding(.horizontal, 20)
                        .frame(height: 46)
                        .contentShape(Capsule())
                        .jerreaderGlass(in: Capsule(), interactive: true) {
                            $0.background(readerBackground, in: Capsule())
                                .jerreaderElevation(.raised, cornerRadius: 23)
                        }
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("reader-return-origin")
                .padding(.bottom, model.isChromeVisible ? bottomChromeHeight + 10 : 20)
                .transition(
                    reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.8)).combined(with: .offset(y: 24))
                )
            }
        }
        .frame(maxWidth: .infinity)
        .animation(reduceMotion ? nil : .spring(response: 0.5, dampingFraction: 0.75), value: percent != nil)
        .onChange(of: model.pageTurnCount) {
            guard !isScrubbing, Date() > rulerJumpSettles else { return }
            // Scrolling reports many places; count one turn at most every 0.4 s.
            rulerJumpSettles = Date().addingTimeInterval(0.4)
            rulerOrigin = ReaderRuler.pageTurned(rulerOrigin)
        }
    }

    private func returnToRulerOrigin() {
        guard let place = rulerOrigin.place else { return }
        rulerOrigin = ReaderRuler.Origin()
        model.noteChromeInteraction()
        rulerSlidesBack = true
        scrubbedProgress = place
        seekFromRuler(to: place)
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(900))
            rulerSlidesBack = false
        }
    }

    private func handleProgressEditing(_ isEditing: Bool) {
        model.setChromeAutoHideSuspended(isEditing)
        isScrubbing = isEditing
        scrubSettleTask?.cancel()
        scrubSettleTask = nil
        if isEditing {
            if scrubbedProgress == nil {
                scrubbedProgress = model.progress
            }
            rulerStart = scrubbedProgress ?? model.progress
            riffle = ReaderRuler.Riffle(cell: rulerStart * Double(ReaderRuler.lastCell))
            rulerSlidesBack = false
            return
        }
        riffle = nil
        guard let target = scrubbedProgress else { return }
        if target != rulerStart {
            rulerOrigin = ReaderRuler.dragged(rulerOrigin, from: rulerStart, to: target)
        }
        seekFromRuler(to: target)
    }

    private func seekFromRuler(to target: Double) {
        rulerJumpSettles = Date().addingTimeInterval(1.5)
        scrubSettleTask?.cancel()
        model.seek(to: target)
        // The new page arrives a moment after the finger lifts. The thumb
        // stays where it was dropped until then; letting go of it at once
        // sent it back to the old position first and then forward again.
        scrubSettleTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(1200))
            guard !Task.isCancelled, !isScrubbing else { return }
            scrubbedProgress = nil
        }
    }

    /// The page the drag asked for has been reported, so the slider can
    /// follow the book again.
    private func releaseScrubbedProgress() {
        guard !isScrubbing, scrubbedProgress != nil else { return }
        scrubSettleTask?.cancel()
        scrubSettleTask = nil
        scrubbedProgress = nil
    }

    private var readerBackground: Color {
        if let color = ReaderCustomBackground.uiColor(
            hex: model.customBackgroundHex
        ) {
            return Color(uiColor: color)
        }
        return model.theme.paperColor
    }

    private var prefersDarkReaderChrome: Bool {
        if !model.customBackgroundHex.isEmpty {
            return ReaderCustomBackground.prefersLightText(
                hex: model.customBackgroundHex
            )
        }
        return model.theme == .dark
    }

    private var quickTranslationIndicator: some View {
        GeometryReader { geometry in
            Button {
                model.showReaderControls()
            } label: {
                JerreaderSymbol(name: "character.bubble.fill", size: 18)
                    .foregroundStyle(JerreaderTheme.accent)
                    .frame(width: 44, height: 44)
                    .jerreaderGlass(in: Circle(), interactive: true) { indicator in
                        indicator
                            .background(JerreaderTheme.paper, in: Circle())
                            .overlay {
                                Circle()
                                    .strokeBorder(JerreaderTheme.accent.opacity(0.28), lineWidth: 1)
                            }
                            .jerreaderElevation(.card, cornerRadius: 22)
                    }
            }
            .buttonStyle(.plain)
            .accessibilityLabel(
                "\(model.quickTranslationUnit.shortTitle)翻译已开启"
            )
            .accessibilityHint("轻点显示阅读控制；提示图标会自动淡出，但轻点翻译保持开启")
            // Keep the persistent mode indicator in the page's outer gutter,
            // rather than over the first line of every page. The compact icon
            // uses much less reading area than the previous top title pill.
            .position(
                x: max(18, geometry.size.width - 18),
                y: min(
                    geometry.size.height - geometry.safeAreaInsets.bottom - 72,
                    max(geometry.safeAreaInsets.top + 72, geometry.size.height * 0.30)
                )
            )
        }
        .allowsHitTesting(true)
    }

    /// Notices at the top of the screen sit under the top bar while it shows,
    /// never over the book's title or the bar's buttons.
    private var noticeTopClearance: CGFloat {
        model.isChromeVisible ? topChromeHeight : 0
    }

    /// The notice of a comic edit: what was (or was not) saved, and 撤销 or
    /// 重试 beside it. Only the pill takes touches; the page around it does not.
    private func comicStateNoticeBar(_ notice: ComicStateNotice) -> some View {
        VStack {
            HStack(spacing: 12) {
                Text(notice.message)
                    .font(.caption.weight(.semibold))
                    .fixedSize(horizontal: false, vertical: true)
                if let action = notice.action {
                    Button(action.title) {
                        model.performComicStateNoticeAction(
                            inCard: !dynamicTypeSize.isAccessibilitySize
                        )
                    }
                    .font(.caption.weight(.bold))
                    .foregroundStyle(JerreaderTheme.accent)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("comic-state-notice-\(action.rawValue)")
                }
            }
            .padding(.horizontal, 16)
            .frame(minHeight: 42)
            .jerreaderGlass(in: Capsule()) { notice in
                notice
                    .background(JerreaderTheme.paper, in: Capsule())
                    .overlay {
                        Capsule()
                            .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
                    }
                    .jerreaderElevation(.raised, cornerRadius: 21)
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("comic-state-notice")

            Spacer(minLength: 0)
        }
        .padding(.top, noticeTopClearance)
        .padding(.horizontal, 16)
        .safeAreaPadding(.top, 8)
    }

    /// 正在识字… with 取消, 框选 and 手输 (2.2.3 §4): the reader can stop a
    /// slow read, box the text instead, or type it.
    private var comicReadingBar: some View {
        VStack {
            HStack(spacing: 12) {
                ProgressView()
                    .controlSize(.small)
                    .tint(JerreaderTheme.accent)
                Text("正在识字…")
                    .font(.caption.weight(.semibold))
                    .accessibilityAddTraits(.updatesFrequently)
                comicReadingButton("取消", identifier: "comic-reading-cancel") {
                    model.cancelComicReading()
                }
                comicReadingButton("框选", identifier: "comic-reading-box") {
                    model.armComicBoxSelection()
                }
                comicReadingButton("手输", identifier: "comic-reading-type") {
                    model.beginComicTypedEntry(inCard: !dynamicTypeSize.isAccessibilitySize)
                }
            }
            .padding(.horizontal, 16)
            .frame(minHeight: 42)
            .jerreaderGlass(in: Capsule()) { notice in
                notice
                    .background(JerreaderTheme.paper, in: Capsule())
                    .overlay {
                        Capsule()
                            .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
                    }
                    .jerreaderElevation(.raised, cornerRadius: 21)
            }

            Spacer()
        }
        .padding(.top, noticeTopClearance)
        .safeAreaPadding(.top, 8)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("comic-reading-bar")
    }

    // MARK: 整页翻译 (2.5.0)

    /// 整页翻译 on a comic's top bar, filled while 本次阅读一直开着, when a tap turns that off at once.
    private var comicPageTranslateButton: some View {
        let isOn = model.comicPageTranslation.isContinuous
        return Button {
            model.noteChromeInteraction()
            model.requestComicPageTranslation()
        } label: {
            JerreaderSymbol(
                name: isOn ? "character.bubble.fill" : "character.bubble",
                size: ReaderChromeMetrics.iconSize
            )
        }
        .buttonStyle(ReaderBarIconButtonStyle(isOn: isOn))
        .accessibilityLabel("整页翻译")
        .accessibilityValue(isOn ? ComicPageTranslationPolicy.sessionTitle : "")
        .accessibilityHint(isOn ? "轻点关闭“一直开着”" : "先说明要发送的内容，确认后翻译这一页")
        .accessibilityAddTraits(isOn ? .isSelected : [])
        .accessibilityIdentifier("comic-page-translate")
    }

    /// 原图／译文, between the page buttons where books have 轻点翻译; only on
    /// a page 整页翻译 translated.
    private var comicOriginalTranslationSwitch: some View {
        let showsTranslation = model.comicPageTranslation.showsTranslation
        return Button {
            model.noteChromeInteraction()
            model.toggleComicPageTranslationOriginal()
        } label: {
            HStack(spacing: 0) {
                ForEach(0 ..< 2, id: \.self) { index in
                    let chosen = index == 0 ? !showsTranslation : showsTranslation
                    Text(index == 0 ? "原图" : "译文")
                        .font(.subheadline.weight(chosen ? .semibold : .regular))
                        .foregroundStyle(chosen ? JerreaderTheme.onPrimaryAction : JerreaderTheme.accent)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 6)
                        .background {
                            Capsule().fill(chosen ? JerreaderTheme.accent : Color.clear)
                        }
                }
            }
            .padding(2)
            .background(JerreaderTheme.accentFill.opacity(0.5), in: Capsule())
            .overlay {
                Capsule().strokeBorder(JerreaderTheme.accent.opacity(0.28), lineWidth: 1)
            }
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            // Reserve two single-line labels even when the other buttons share the width.
            .frame(minWidth: 104, maxWidth: .infinity, minHeight: ReaderChromeMetrics.hitSize)
            .contentShape(Rectangle())
            .animation(reduceMotion ? nil : JerreaderMotion.stateChange, value: showsTranslation)
        }
        .buttonStyle(.plain)
        .sensoryFeedback(.selection, trigger: showsTranslation)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("原图／译文")
        .accessibilityValue(showsTranslation ? "正在显示译文" : "正在显示原图")
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("comic-page-translate-toggle")
    }

    /// 识字 i/n, then 翻译中…, while the page on screen is read and
    /// translated, with 停止 (2.5.0): the page stops, what it finished stays.
    private func comicPageTranslationProgress(_ label: String) -> some View {
        VStack {
            HStack(spacing: 10) {
                HStack(spacing: 10) {
                    ProgressView()
                        .controlSize(.small)
                        .tint(JerreaderTheme.accent)
                    Text(label)
                        .font(.caption.weight(.semibold))
                        .monospacedDigit()
                        .accessibilityAddTraits(.updatesFrequently)
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("comic-page-translate-progress")

                comicReadingButton(ComicPageTranslationPolicy.stopTitle, identifier: "comic-page-translate-stop") {
                    model.stopComicPageTranslation()
                }
                .accessibilityLabel("停止整页翻译")
            }
            .padding(.leading, 16)
            .padding(.trailing, 8)
            .frame(minHeight: 42)
            .jerreaderGlass(in: Capsule()) { notice in
                notice
                    .background(JerreaderTheme.paper, in: Capsule())
                    .overlay {
                        Capsule()
                            .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
                    }
                    .jerreaderElevation(.raised, cornerRadius: 21)
            }
            .accessibilityElement(children: .contain)

            Spacer(minLength: 0)
        }
        .padding(.top, noticeTopClearance)
        .safeAreaPadding(.top, 8)
    }

    /// 这一页没翻成，可以再试一次 with 重试.
    private var comicPageTranslationFailureBar: some View {
        VStack {
            HStack(spacing: 12) {
                Text(ComicPageTranslationPolicy.failureMessage)
                    .font(.caption.weight(.semibold))
                    .fixedSize(horizontal: false, vertical: true)
                comicReadingButton("重试", identifier: "comic-page-translate-retry") {
                    model.retryComicPageTranslation()
                }
            }
            .padding(.horizontal, 16)
            .frame(minHeight: 42)
            .jerreaderGlass(in: Capsule()) { notice in
                notice
                    .background(JerreaderTheme.paper, in: Capsule())
                    .overlay {
                        Capsule()
                            .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
                    }
                    .jerreaderElevation(.raised, cornerRadius: 21)
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("comic-page-translate-failure")

            Spacer(minLength: 0)
        }
        .padding(.top, noticeTopClearance)
        .padding(.horizontal, 16)
        .safeAreaPadding(.top, 8)
    }

    private func comicReadingButton(
        _ title: String,
        identifier: String,
        action: @escaping () -> Void
    ) -> some View {
        Button(title, action: action)
            .font(.caption.weight(.bold))
            .foregroundStyle(JerreaderTheme.accent)
            .frame(minWidth: 32, minHeight: 44)
            .accessibilityIdentifier(identifier)
    }

    private func readerActivityIndicator(_ message: String) -> some View {
        VStack {
            HStack(spacing: 10) {
                ProgressView()
                    .controlSize(.small)
                    .tint(JerreaderTheme.accent)
                Text(message)
                    .font(.caption.weight(.semibold))
            }
            .padding(.horizontal, 16)
            .frame(minHeight: 42)
            .jerreaderGlass(in: Capsule()) { notice in
                notice
                    .background(JerreaderTheme.paper, in: Capsule())
                    .overlay {
                        Capsule()
                            .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
                    }
                    .jerreaderElevation(.raised, cornerRadius: 21)
            }

            Spacer()
        }
        .padding(.top, noticeTopClearance)
        .safeAreaPadding(.top, 8)
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(message)
    }

}

private struct ReaderTranslationLayer: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let model: EPUBReaderViewModel
    /// The bars' measured heights, which the card keeps clear of while they show.
    let topChromeHeight: CGFloat
    let bottomChromeHeight: CGFloat
    let onOpenSettings: () -> Void
    @ObservedObject private var settings: TranslationSettingsStore
    /// Where the reader dragged the window (top left in this layer); nil
    /// until they do, and gone again with the window (2.10.0 SPEC 2.3).
    @State private var manualOrigin: CGPoint?
    /// The size the reader dragged the window to (3.0.0 SPEC 9.8), and the
    /// corner drag in progress.
    @State private var userSize: CGSize?
    @State private var resizeStart: CGRect?
    @State private var isSelectionMoving = false
    @State private var latestSelectionMovementAt = Date.distantPast
    @State private var selectionSettleTask: Task<Void, Never>?
    @GestureState private var dragState = TranslationOverlayDragState.inactive
    /// Intersection with this overlay, including undocked keyboards.
    @State private var keyboardFrame: CGRect?
    /// The side the window settled on and where it sits (`ReaderWindowLayout`).
    @State private var layoutState = ReaderWindowLayoutState()
    @State private var measuredHeader: ReaderCardHeaderMetrics.Space?
    // Opening 更多 reserves space beside the window. Keep the actions of
    // the header the reader tapped even if this makes the window narrower.
    @State private var panelHeader: ReaderCardHeaderMetrics.Space?
    private var panelOpen: Bool { panelHeader != nil }
    /// What 更多 opens over the card: held here, the panel closes with the tap.
    @State private var enlargedComicImage: ReaderComicBlockImage?
    /// The word 上次见 opened (2.7.0): its lookup key.
    @State private var previousEncounterWord: String?

    init(
        model: EPUBReaderViewModel,
        topChromeHeight: CGFloat,
        bottomChromeHeight: CGFloat,
        onOpenSettings: @escaping () -> Void
    ) {
        self.model = model
        self.topChromeHeight = topChromeHeight
        self.bottomChromeHeight = bottomChromeHeight
        self.onOpenSettings = onOpenSettings
        _settings = ObservedObject(wrappedValue: model.translationSettings)
    }

    /// 更多 over the card: a second copy of the card view that draws its rows.
    private func morePanel(header: ReaderCardHeaderMetrics.Space, maximumCardHeight: CGFloat) -> some View {
        ReaderTranslationOverlay(
            model: model,
            maximumCardHeight: maximumCardHeight,
            header: header,
            isDragging: false,
            onOpenSettings: onOpenSettings,
            handleGesture: dragGesture(),
            isMorePanel: true,
            enlargedComicImage: $enlargedComicImage,
            previousEncounterWord: $previousEncounterWord
        )
        .accessibilityAction(.escape) { panelHeader = nil }
    }

    var body: some View {
        GeometryReader { geometry in
            let vertical = usesVerticalSideAvoidance(in: geometry)
            let standardCap = CGFloat(ReaderWindowPlacement.maximumHeight(
                kind: .translation,
                screenHeight: geometry.size.height
            ))
            // What 让 AI 看图 brought back on a comic's card may take half the
            // height outside the safe areas, and so may 修订 in the 原文
            // section (2.6.0): the comic exception to the shared cap. It
            // stays with this caller, not in `ReaderWindowPlacement`.
            let comicOverride: CGFloat? = {
                guard model.isRevisingComicSource
                        || (model.isComicBook && model.currentComicVision != nil)
                else { return nil }
                let available = geometry.size.height
                    - geometry.safeAreaInsets.top
                    - geometry.safeAreaInsets.bottom
                return max(available / 2, standardCap)
            }()
            let canvas = placementInput(in: geometry, vertical: vertical)
            let base = ReaderWindowSpace.avoiding(keyboardFrame, in: canvas)
            let avoidsKeyboard = base.safe != canvas.safe
            // The layout measures both texts together. A cap is not a requested height.
            let safeHeight = CGFloat(base.safe.height)
            let extended = model.isComicSourceExpanded || comicOverride != nil
            let cap: CGFloat? = min(safeHeight, max(comicOverride ?? 0, safeHeight * (extended ? 0.82 : 0.55)))
            let maximumCardHeight = userSize.map { min($0.height, safeHeight) } ?? cap ?? standardCap
            // The narrow side card (beside a vertical column) has no room for
            // 原文 in its header.
            // A minimum-height probe only predicts the first frame. A taller
            // result can move sideways even for a horizontal sentence.
            let header = measuredHeader ?? ReaderCardHeaderMetrics.Space(width: CGFloat(ReaderWindowPlacement.place({
                var probe = base
                probe.contentHeight = ReaderWindowPlacement.minimumHeight
                probe.userSize = userSize.map {
                    ReaderWindowPlacement.Size(width: Double($0.width), height: Double($0.height))
                }
                return probe
            }()).frame.width))
            ZStack {
            if UIDevice.current.userInterfaceIdiom == .pad {
                ReaderMenuTouchMonitor { [weak model] in model?.touchBeganInReaderMenu = $0 }
                    .allowsHitTesting(false)
            }
            // 原文修订 with the keyboard up (2.6.0): a tap on the page only
            // puts the keyboard away; the card keeps what was typed (HIG,
            // popovers). Once it is down, taps reach the page again.
            if model.isRevisingComicSource, keyboardFrame != nil {
                Color.clear
                    .contentShape(Rectangle())
                    .onTapGesture {
                        UIApplication.shared.sendAction(
                            #selector(UIResponder.resignFirstResponder),
                            to: nil,
                            from: nil,
                            for: nil
                        )
                    }
                    .accessibilityHidden(true)
            }
            if panelOpen {
                Color.clear.contentShape(Rectangle()).onTapGesture { panelHeader = nil }
                    .accessibilityLabel("关闭更多操作")
            }
            ReaderWindowLayout(
                base: base,
                state: layoutState,
                requestID: model.presentedTranslationRequest?.id,
                manualOrigin: manualOrigin,
                dragOffset: dragState.translation,
                avoidsKeyboard: avoidsKeyboard,
                maximumHeightOverride: cap,
                prefersTop: settings.displayMode == .topBanner,
                compactMenu: true,
                userSize: userSize
            ) {
                ReaderTranslationOverlay(
                    model: model,
                    maximumCardHeight: maximumCardHeight,
                    header: header,
                    isDragging: dragState.isActive || isSelectionMoving || resizeStart != nil,
                    onOpenSettings: onOpenSettings,
                    handleGesture: dragGesture(),
                    enlargedComicImage: $enlargedComicImage,
                    previousEncounterWord: $previousEncounterWord
                )
                .onGeometryChange(for: ReaderCardHeaderMetrics.Space.self) {
                    ReaderCardHeaderMetrics.Space(width: $0.size.width)
                } action: { measuredHeader = $0 }
                .environment(\.readerResizeTextWidth,
                             ReaderWindowResizing.textWidth(userSize, start: resizeStart))
                .modifier(ReaderWindowResizing(
                    layoutState: layoutState,
                    bounds: base.movementBounds,
                    userSize: $userSize,
                    userOrigin: $manualOrigin,
                    start: $resizeStart
                ))
                // 3.0.0 SPEC 9.3: out of the tapped character.
                .modifier(ReaderWindowAppear(
                    origin: ReaderWindowMotion.origin(
                        focus: model.presentedTranslationRequest?.focusFrame,
                        selection: model.translationAnchorFrame
                            ?? model.presentedTranslationRequest?.selectionFrame
                    ),
                    layer: geometry.frame(in: .global)
                ))
#if DEBUG
                .background {
                    GeometryReader { cardGeometry in
                        Color.clear
                            .preference(
                                key: TranslationCardFrameKey.self,
                                value: cardGeometry.frame(in: .global)
                            )
                    }
                }
#endif
                // While the native selection handles are moving, make the card
                // almost transparent and non-interactive so it cannot trap a
                // handle underneath itself. It returns after the frame settles.
                .opacity(isSelectionMoving ? 0.16 : 1)
                .scaleEffect(isSelectionMoving ? 0.97 : 1)
                .allowsHitTesting(!isSelectionMoving && !panelOpen)
                if let panelHeader { morePanel(header: panelHeader, maximumCardHeight: maximumCardHeight) }
            }
            .environment(\.readerPanelOpen, Binding(
                get: { panelOpen }, set: { panelHeader = $0 ? header : nil }
            ))
            .animation(
                reduceMotion || dragState.isActive || isSelectionMoving || manualOrigin != nil
                    ? nil
                    : .spring(response: 0.22, dampingFraction: 0.9),
                value: model.translationAnchorFrame
            )
            .animation(
                reduceMotion ? nil : .easeOut(duration: 0.12),
                value: isSelectionMoving
            )
            .transaction { transaction in
                if dragState.isActive || isSelectionMoving || resizeStart != nil {
                    transaction.disablesAnimations = true
                    transaction.animation = nil
                }
            }
            }
            .onChange(of: base.safe) { if userSize == nil { manualOrigin = nil } }
        }
        .background(ReaderKeyboardGuide(frame: $keyboardFrame))
#if DEBUG
        .onPreferenceChange(TranslationCardFrameKey.self) { frame in
            guard !frame.isNull, !frame.isEmpty else { return }
            Task { @MainActor in
                model.installTranslationUITestCard(frameInWindow: frame)
            }
        }
#endif
        .onChange(of: model.translationAnchorFrame) {
            beginSelectionAdjustment()
        }
        .onChange(of: model.presentedTranslationRequest) { previous, new in
            guard previous?.id != new?.id else { return }
            panelHeader = nil
            // A selection handle moved: the window follows the new text but
            // stays where the reader put it. Closing, or another tap, starts
            // it over.
            if !ReaderWindowFollow.keepsManualPosition(
                previousRequestID: previous?.id,
                newRequestID: new?.id,
                newTrigger: new?.trigger,
                sameAnchor: previous?.bookID == new?.bookID && previous?.sourceText == new?.sourceText
                    && previous?.locatorJSON == new?.locatorJSON && previous?.focusFrame == new?.focusFrame
            ) {
                manualOrigin = nil
                userSize = nil
                resizeStart = nil
            }
        }
        .onChange(of: settings.displayMode) {
            manualOrigin = nil
            userSize = nil
            isSelectionMoving = false
            selectionSettleTask?.cancel()
            selectionSettleTask = nil
        }
        .onChange(of: model.cardAI.isComposing) { _, isComposing in
            // Back from typing, the card keeps clear of the selection again.
            if !isComposing, userSize == nil { manualOrigin = nil }
        }
        .onChange(of: model.isRevisingComicSource) { _, isRevising in
            // The same after 原文修订 (2.6.0).
            if !isRevising, userSize == nil { manualOrigin = nil }
        }
        .onDisappear {
            selectionSettleTask?.cancel()
            selectionSettleTask = nil
        }
    }

    /// The window's line height for the whole-line rule: the paragraph text's
    /// line plus its spacing at the current Dynamic Type size.
    private var bodyLineHeight: Double {
        let font = JerreaderParagraphLayout.font(for: dynamicTypeSize, maximumPointSize: nil)
        return Double(font.lineHeight + 5)
    }

    /// Everything `ReaderWindowPlacement` needs but the content height and
    /// the settled side (the layout fills those in while it measures).
    private func placementInput(
        in geometry: GeometryProxy,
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
        let selection = localSelectionFrame(in: geometry)
        let top = topInset(in: geometry)
        let bottom = bottomInset(in: geometry)
        return ReaderWindowPlacement.Input(
            screenWidth: geometry.size.width,
            screenHeight: geometry.size.height,
            safe: ReaderWindowPlacement.Rect(
                x: geometry.safeAreaInsets.leading,
                y: top,
                width: max(1, geometry.size.width - geometry.safeAreaInsets.leading - geometry.safeAreaInsets.trailing),
                height: max(geometry.size.height - top - bottom, 1)
            ),
            focus: rect(localFocusFrame(in: geometry) ?? selection),
            selection: rect(selection),
            vertical: vertical,
            kind: .translation,
            contentHeight: ReaderWindowPlacement.minimumHeight,
            headerHeight: 44,
            lineHeight: bodyLineHeight,
            paragraph: isQuickParagraphTranslation
        )
    }

    private func localSelectionFrame(in geometry: GeometryProxy) -> CGRect? {
        guard let windowFrame = model.translationAnchorFrame
                ?? model.presentedTranslationRequest?.selectionFrame
        else { return nil }

        return ReaderTranslationOverlayPlacement.localSelectionFrame(
            windowFrame,
            relativeTo: geometry.frame(in: .global)
        )
    }

    private func localFocusFrame(in geometry: GeometryProxy) -> CGRect? {
        ReaderTranslationOverlayPlacement.localSelectionFrame(
            model.presentedTranslationRequest?.focusFrame,
            relativeTo: geometry.frame(in: .global)
        )
    }

    private func usesVerticalSideAvoidance(
        in geometry: GeometryProxy
    ) -> Bool {
        ReaderTranslationLayoutPolicy.usesVerticalSideAvoidance(
            isReflowable: model.isReflowableBook,
            preservesPublicationOrientation: model.textOrientation == .publication,
            publicationIsVertical: model.publicationLayout.verticalText,
            isJapaneseBook: model.isJapaneseBook,
            selectionFrame: localSelectionFrame(in: geometry)
        )
    }

    private var isQuickParagraphTranslation: Bool {
        model.presentedTranslationRequest?.trigger == .quickSentence
            && model.quickTranslationUnit == .paragraph
    }

    private func dragGesture() -> some Gesture {
        DragGesture(minimumDistance: 2, coordinateSpace: .global)
            .updating($dragState) { value, state, transaction in
                transaction.disablesAnimations = true
                transaction.animation = nil
                state = TranslationOverlayDragState(
                    translation: value.translation,
                    isActive: true
                )
            }
            .onEnded { value in
                // Thrown away by the header (2.10.0 SPEC 2.4): fast enough on
                // release, or 40% of the window's size from where it was.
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
                // The last pass of the drag already holds the move, clamped
                // into the safe area.
                var transaction = Transaction(animation: nil)
                transaction.disablesAnimations = true
                withTransaction(transaction) {
                    manualOrigin = frame.origin
                }
            }
    }

    private func topInset(in geometry: GeometryProxy) -> CGFloat {
        max(geometry.safeAreaInsets.top, model.isChromeVisible ? topChromeHeight + 12 : 12)
    }

    private func bottomInset(in geometry: GeometryProxy) -> CGFloat {
        max(geometry.safeAreaInsets.bottom, model.isChromeVisible ? bottomChromeHeight + 12 : 12)
    }

    private func beginSelectionAdjustment() {
        guard settings.displayMode == .nearSelection,
              model.presentedTranslationRequest != nil
        else {
            isSelectionMoving = false
            selectionSettleTask?.cancel()
            selectionSettleTask = nil
            return
        }

        latestSelectionMovementAt = Date()
        isSelectionMoving = true
        guard selectionSettleTask == nil else { return }

        selectionSettleTask = Task { @MainActor in
            while !Task.isCancelled {
                let remaining = 0.15 - Date().timeIntervalSince(latestSelectionMovementAt)
                if remaining <= 0 {
                    break
                }
                do {
                    try await Task.sleep(
                        for: .milliseconds(max(Int((remaining * 1_000).rounded(.up)), 1))
                    )
                } catch {
                    return
                }
            }
            guard !Task.isCancelled else { return }
            isSelectionMoving = false
            selectionSettleTask = nil
        }
    }
}

private struct TranslationOverlayDragState: Equatable {
    let translation: CGSize
    let isActive: Bool

    static let inactive = TranslationOverlayDragState(
        translation: .zero,
        isActive: false
    )
}

#if DEBUG
private struct TranslationCardFrameKey: PreferenceKey {
    static let defaultValue = CGRect.null

    static func reduce(value: inout CGRect, nextValue: () -> CGRect) {
        let next = nextValue()
        if !next.isNull, !next.isEmpty {
            value = next
        }
    }
}
#endif

/// The card's scroll position follows its 原文 section (2.6.0 on a comic's
/// card, 2.6.1 on a book's too): to its top when it opens, to its bottom
/// when 修订 starts and when the keyboard shrinks the card during 修订.
private struct ReaderSourceSectionFollower: ViewModifier {
    let isExpanded: Bool
    let revisionID: UUID?
    let maximumCardHeight: CGFloat
    let scroll: (UnitPoint) -> Void

    func body(content: Content) -> some View {
        content
            .onChange(of: isExpanded) { _, isOpen in
                guard isOpen else { return }
                scroll(.top)
            }
            .onChange(of: revisionID) { _, id in
                guard id != nil else { return }
                scroll(.bottom)
            }
            .onChange(of: maximumCardHeight) {
                guard revisionID != nil else { return }
                scroll(.bottom)
            }
    }
}

/// The window's scroll foot (2.10.0 SPEC 2.3): while there is more text under
/// the visible part, its last 22pt fade out; at the end they do not.
struct ReaderWindowFootFade: ViewModifier {
    @State private var hasMoreBelow = false

    func body(content: Content) -> some View {
        content
            .onScrollGeometryChange(for: Bool.self) { geometry in
                geometry.contentOffset.y + geometry.containerSize.height
                    < geometry.contentSize.height - 1
            } action: { _, more in
                hasMoreBelow = more
            }
            .mask {
                VStack(spacing: 0) {
                    Rectangle()
                    LinearGradient(
                        colors: [.black, hasMoreBelow ? .clear : .black],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                    .frame(height: 22)
                }
            }
    }
}

/// The translate card's header widths (2.6.1) and, from 2.9.0, where 原文
/// sits. Android `TranslationCardHeaderMetrics` is the same set of numbers.
enum ReaderCardHeaderMetrics {
    /// Between each button's hit area and the card's edge on the right, and
    /// on the left of the narrow header's 更多.
    static let horizontalPadding: CGFloat = 2
    /// One button's hit area.
    static let buttonHitSize: CGFloat = 44
    /// 2.9.0: the 原文 capsule's left edge is 10 from the card's edge, as the
    /// right-hand 关闭 circle's right edge is (2 + (44 - 28) / 2). The hit
    /// area still starts at the card's edge; the first 8 of it is room
    /// around the capsule (before 2.9.0 the capsule's edge was at 2).
    static let sourceToggleVisualInset: CGFloat = 10
    /// The part of `sourceToggleVisualInset` that is hit area without being
    /// capsule or the header's own 2.
    static let sourceToggleLeadingSpace: CGFloat = sourceToggleVisualInset - horizontalPadding
    /// The widest the capsule gets: 原文 at xLarge, 2, the 9 chevron, 9 each side.
    static let sourceToggleMaxWidth: CGFloat = 60
    /// The centred grabber.
    static let grabberWidth: CGFloat = 36

    /// The narrowest card whose header holds 原文, once a book's card got it
    /// too: 原文 (capsule at most 60, its left edge at 10) on the left and 更多
    /// and 关闭 (88) on the right keep clear of the centred grabber (2.8.0).
    /// Narrower — the side card beside a vertical column, 144 to 220 — 原文
    /// is first in 更多, 更多 sits on the left and 修订 types in the dialog.
    /// Android `TranslationCardHeaderMetrics.sourceToggleLeastCardWidth` is
    /// the same.
    ///
    /// 2.9.0 re-checked 256 for the capsule moving 8 right: the capsule now
    /// ends at 10 + 60 = 70, and at 256 the grabber (110 to 146) is 40 clear of
    /// it; the buttons begin at 256 - 2 - 88 = 166, 20 clear of the grabber.
    /// That right-hand gap decides the width and did not change, so 256 stays.
    static let sourceToggleLeastCardWidth: CGFloat = 256

    /// Only changes when a control moves between the header and 更多.
    /// The fixed-height header does not feed back into window placement.
    enum Space: Equatable, Sendable {
        case compact, source, sourceAndFavorite

        init(width: CGFloat) {
            if !ReaderCardHeaderMetrics.headerHoldsSourceToggle(cardWidth: width) { self = .compact }
            else { self = width >= 288 ? .sourceAndFavorite : .source }
        }
    }

    /// Whether 原文 sits in the header at this width rather than in 更多.
    static func headerHoldsSourceToggle(cardWidth: CGFloat) -> Bool {
        cardWidth >= sourceToggleLeastCardWidth
    }

    /// Whether the centred grabber clears the wide header's pieces with
    /// `gap` to spare: the capsule (`toggleWidth` wide, its left edge at
    /// `sourceToggleVisualInset`) on the left, 更多 and 关闭 on the right.
    static func grabberClearsSourceToggle(
        cardWidth: CGFloat,
        gap: CGFloat = 0,
        toggleWidth: CGFloat = sourceToggleMaxWidth
    ) -> Bool {
        let grabberLeft = cardWidth / 2 - grabberWidth / 2
        let grabberRight = cardWidth / 2 + grabberWidth / 2
        let toggleRight = sourceToggleVisualInset + toggleWidth
        let buttonsLeft = cardWidth - horizontalPadding - buttonHitSize * 2
        return toggleRight + gap <= grabberLeft && grabberRight + gap <= buttonsLeft
    }
}

private struct ReaderTranslationOverlay<HandleGesture: Gesture>: View {
    @State private var loadingRequest: UUID?
    @AppStorage(ReaderInterfaceDefaults.japaneseFuriganaKey)
    private var japaneseFuriganaEnabled = false
    /// 窗口不透明度 (2.10.0): nil until the slider is moved.
    @Environment(\.readerPaper) private var preference
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var surface = JerreaderSurfacePolicy()
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let model: EPUBReaderViewModel
    let maximumCardHeight: CGFloat
    /// The card is narrower than `sourceToggleLeastCardWidth` (2.6.1): the
    /// side card beside a vertical column, 144–220. Its header has no room
    /// for 原文, which is first in 更多 instead, and 修订 types in the dialog.
    let header: ReaderCardHeaderMetrics.Space
    private var usesCompactHeader: Bool { header == .compact }
    private var hasFavoriteSpace: Bool { header == .sourceAndFavorite }
    let isDragging: Bool
    let onOpenSettings: () -> Void
    let handleGesture: HandleGesture
    /// This copy draws 更多's floating layer instead of the card.
    var isMorePanel = false
    @Binding var enlargedComicImage: ReaderComicBlockImage?
    /// The word 上次见 opened (2.7.0): its lookup key.
    @Binding var previousEncounterWord: String?
    /// 原文修订 in the system dialog (2.6.0 §5.3: accessibility text sizes,
    /// or no room above the keyboard). The dialog and its draft live on the
    /// card, so a translation arriving does not close them.
    @State private var isShowingSourceDialog = false
    @State private var sourceDialogDraft = ""
    @State private var sourceDialogNote = ""
    @State private var sourceDialogDraftKey: String?
    /// 更多 is open: the small floating layer with the slider and the rows.
    @Environment(\.readerPanelOpen) private var paperPanel
    /// 更多 › 其他操作 is showing in place of the first rows.
    @State private var showsOtherActions = false

    /// The header (原文, the grabber, 更多 and 关闭), reserved above the
    /// scrolling text.
    private static var headerHeight: CGFloat { 44 }

    // 2.2.3: the card shows only the translation, under a header with 更多 on
    // the left and 关闭 on the right. 2.5.0 puts a caption between them (the
    // direction, who translated, a comic's reading),
    // moves the grabber to the top of the header and cuts 更多 down to the
    // actions; AI answers open in the explanation page, not on the card.
    // Android's card is the same (shared/.../ui/TranslationCard.kt).
    //
    // 2.6.0 (DESIGN_2.0 §9.8): the same size, in two layers — the header is
    // a 签条 washed with the theme's accent (vermilion after a failure),
    // over paper that is raisedPaper in dark mode. A comic card adds 原文
    // beside 关闭: it opens the reading under the translation, with 注音
    // and 修订 (原文修订 in the card).
    //
    // 2.8.0: the header is 原文 | grabber | 更多 关闭; the caption heads 更多.
    var body: some View {
        if isMorePanel {
            morePanel
        } else {
            card
        }
    }

    @ViewBuilder
    private var card: some View {
        let shape = RoundedRectangle(cornerRadius: JerreaderRadius.card, style: .continuous)
        let dark = colorScheme == .dark
        VStack(spacing: 0) {
            overlayHeader
                .readerWindowRow(0)

            translationBody
                .readerWindowRow(1)

        }
        .frame(minHeight: 88, alignment: .top)
        // 2.9.0: glass from iOS 26, the paper card with Reduce Transparency
        // or before iOS 26 (JerreaderGlassCardSurface).
        .jerreaderGlassCardSurface(
            in: shape,
            paper: cardPaper,
            dark: dark,
            hasShadow: showsShadow,
            paperOpacity: Double(preference.wrappedValue.percent) / 100,
            contribution: preference.wrappedValue.contribution
        )
#if DEBUG
        .onAppear { ReaderOpeningTrace.mark("surfaceMounted") }
#endif
        .animation(
            reduceMotion || isDragging || ReaderWindowMotion.isGrowing ? nil : .easeOut(duration: 0.24),
            value: translationBodyIdentity
        )
        // Into and out of 原文修订: the old content goes in 0.12s, the new
        // comes in 0.2s, without a bounce.
        .animation(
            reduceMotion ? JerreaderMotion.reduced : .easeOut(duration: 0.2),
            value: shownRevision?.id
        )
        .sensoryFeedback(
            .success,
            trigger: translationPhaseIdentity
        ) { oldValue, newValue in
            model.translationSettings.translationHapticsEnabled
                && oldValue != newValue
                && newValue.hasPrefix("success")
        }
        // A streamed translation keeps its measured height into its result,
        // so the card does not shrink and grow again when it completes. A
        // comic's body keeps its height until the new request is measured
        // (2.2.0).
        // How long the translation took, in the log (2.2.3 §4).
        .onChange(of: translationPhaseIdentity, initial: true) {
            model.noteTranslationPhase()
        }
        // 原文修订 that cannot be typed in the card goes to the dialog.
        .onChange(of: needsSourceDialog, initial: true) { _, needs in
            if needs { moveSourceRevisionToDialog() }
        }
        .background {
            if isShowingSourceDialog {
                ReaderSourceAlert(
                    isPresented: $isShowingSourceDialog,
                    title: "原文修订",
                    message: sourceDialogNote,
                    initialText: sourceDialogDraft,
                    submit: "重新翻译"
                ) { draft in
                    let source = model.cardSourceText ?? ""
                    guard ReaderComicSourceRevision.canCommit(draft, original: source) else { return }
                    if let key = sourceDialogDraftKey {
                        model.forgetComicSourceDraft(key)
                    }
                    model.reviseComicSource(draft.trimmingCharacters(in: .whitespacesAndNewlines))
                }
                .frame(width: 0, height: 0)
            }
        }
        .sheet(item: $enlargedComicImage) { item in
            ReaderComicBlockImageSheet(item: item) {
                enlargedComicImage = nil
            }
        }
        .sheet(isPresented: Binding(
            get: { previousEncounterWord != nil },
            set: { if !$0 { previousEncounterWord = nil } }
        )) {
            if let key = previousEncounterWord {
                NavigationStack {
                    LearningWordDetailLoader(lookupKey: key)
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) {
                                Button("完成") { previousEncounterWord = nil }
                            }
                        }
                }
                // Inside the reader already: no 回到原文 on the detail's sources.
                .environment(\.learningHidesOpenSource, true)
            }
        }
        .accessibilityElement(children: .contain)
    }

    private var showsShadow: Bool {
        colorScheme != .dark && !isDragging
    }

    /// The card is glass (iOS 26, Reduce Transparency off) and not paper.
    private var cardIsGlass: Bool {
        surface.drawsGlass
    }

    /// Paper in light mode; in dark mode the raised paper of floating
    /// things (DESIGN_2.0 §2), so the card stands off a dark page.
    private var cardPaper: Color {
        colorScheme == .dark ? JerreaderTheme.raisedPaper : JerreaderTheme.paper
    }

    // MARK: 原文修订 (2.6.0)

    /// 原文修订 on screen: none while it is on its way to the dialog.
    private var shownRevision: ReaderComicSourceRevision? {
        needsSourceDialog ? nil : model.comicSourceRevision
    }

    /// Accessibility text sizes type in the dialog (the 44pt header does
    /// not grow with them), and so does a card with less than a one-line
    /// field's room above the keyboard (§5.3), and the narrow side card
    /// beside a vertical column (2.6.1).
    private var needsSourceDialog: Bool {
        guard model.comicSourceRevision != nil else { return false }
        return dynamicTypeSize.isAccessibilitySize
            || maximumCardHeight < ReaderComicSourceEditorPlan.oneLine
            || usesCompactHeader
    }

    private func moveSourceRevisionToDialog() {
        guard let revision = model.comicSourceRevision else { return }
        if revision.kind == .revise {
            sourceDialogDraft = model.comicSourceStartingText(for: revision)
            sourceDialogNote = revision.note
            sourceDialogDraftKey = revision.draftKey
            isShowingSourceDialog = true
        }
        // 输入原文 goes to the reader's 手输 dialog.
        model.moveComicSourceRevisionToDialog()
    }

    /// 修订 in the 原文 section, 更多 › 原文修订, or 填入原文修订: the section
    /// opens in 修订.
    private func beginSourceRevision(prefill: String? = nil) {
        model.beginComicSourceRevision(prefill: prefill)
    }

    private func sourceEditor(_ revision: ReaderComicSourceRevision) -> some View {
        ReaderComicSourceEditor(
            revision: revision,
            startingText: model.comicSourceStartingText(for: revision),
            language: model.comicSourceLanguage,
            maximumCardHeight: maximumCardHeight,
            picture: revision.hasPicture ? model.comicCardBlockImage() : nil,
            onDraftChange: { model.updateComicSourceDraft($0) },
            onCommit: { model.commitComicSourceRevision($0) },
            onCancelRevision: { model.cancelComicSourceRevision() },
            onShowPicture: {
                if let image = model.comicCardBlockImage() {
                    enlargedComicImage = ReaderComicBlockImage(image: image)
                }
            }
        )
        .id(revision.id)
        .transition(
            .asymmetric(
                insertion: .opacity.combined(with: .offset(y: reduceMotion ? 0 : 6)),
                removal: .opacity
            )
        )
    }

    /// Whether the card has a 原文 section to open: a card with a reading
    /// (a comic's, or a book's passage since 2.6.1), or 输入原文 (手输) on a
    /// comic card of its own.
    private var offersSourceSection: Bool {
        model.cardSourceText != nil || shownRevision != nil
    }

    /// The 原文 section under a comic's translation (2.6.0), while 原文 is
    /// open or in 修订.
    @ViewBuilder
    private var comicSourceSection: some View {
        let revision = shownRevision
        if offersSourceSection, model.isComicSourceExpanded || revision != nil {
            let source = model.cardSourceText.map { TranslationCacheStore.normalizedText($0) } ?? ""
            ReaderComicSourceSection(
                source: source,
                language: model.comicSourceLanguage,
                isPartial: revision == nil && model.comicCardIsPartial,
                isRevised: revision == nil && model.comicCardIsRevised,
                isSoundEffect: revision == nil && model.isComicSoundCard,
                offersFurigana: model.comicSourceLanguage == .japanese && !source.isEmpty,
                showsFurigana: model.comicSourceShowsFurigana,
                isRevising: revision != nil,
                languages: languageControls,
                alignment: model.alignmentController,
                onToggleFurigana: { model.toggleComicSourceFurigana() },
                onRevise: { beginSourceRevision() }
            ) {
                if let revision {
                    sourceEditor(revision)
                }
            }
            .id(Self.sourceSectionID)
            .transition(.opacity)
        }
    }

    /// 语言 in the 原文 section (2.9.0): 源语言 and 目标语言 of this card. A
    /// card with no translation yet (输入原文) and a sound effect (a
    /// dictionary answer) have none.
    private var languageControls: ReaderCardLanguageControls? {
        guard let request = model.translationState.request, !model.isComicSoundCard else { return nil }
        var requested = request.sourceLanguage
        if case let .success(_, result, _) = model.translationState {
            requested = result.sourceLanguage
        }
        return ReaderCardLanguageControls(
            sourceChoice: model.cardSourceChoice,
            detected: ReaderCardLanguage.detectedLanguage(
                recognized: model.cardRecognizedLanguage,
                requested: requested
            ),
            target: request.targetLanguage,
            offersBookWideSource: model.cardOffersBookWideSourceLanguage,
            onChooseSource: { model.chooseCardSourceLanguage($0) },
            onChooseTarget: { model.chooseCardTargetLanguage($0) },
            onUseForBook: { model.useCardSourceLanguageForWholeBook() }
        )
    }

    /// The scroll position of the 原文 section.
    private static var sourceSectionID: String { "comic-source-section" }

    /// 原文 on a comic's card (2.6.0), and on a book's (2.6.1); on the left
    /// of the header since 2.8.0, beside 关闭 before: opens and closes the
    /// 原文 section; ⌄ while closed, ⌃ while open. A
    /// 28pt capsule in a 44pt hit area, as the icon buttons; it never makes
    /// the card taller.
    @ViewBuilder
    private var sourceToggle: some View {
        if offersSourceSection, model.cardSourceText != nil, !usesCompactHeader {
            let isOpen = model.isComicSourceExpanded
            Button {
                model.toggleComicSourceExpanded()
            } label: {
                HStack(spacing: 2) {
                    Text("原文")
                        .font(.caption.weight(.semibold))
                    Image(systemName: isOpen ? "chevron.up" : "chevron.down")
                        .font(.system(size: 9, weight: .bold))
                }
                .foregroundStyle(isOpen ? JerreaderTheme.accent : Color.primary)
                .padding(.horizontal, 9)
                .frame(height: 28)
                // Closed: the text colour at 6%, as the circles on the right.
                .background(
                    isOpen ? JerreaderTheme.accentFill : Color.primary.opacity(0.06),
                    in: Capsule()
                )
                // 2.9.0: the capsule's left edge is 10 from the card's edge
                // (the header gives this button no padding of its own); the
                // hit area starts at the card's edge.
                .padding(.leading, ReaderCardHeaderMetrics.sourceToggleVisualInset)
                .frame(minWidth: ReaderChromeMetrics.hitSize, minHeight: ReaderChromeMetrics.hitSize)
                .contentShape(Rectangle())
            }
            .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.92))
            .fixedSize()
            .sensoryFeedback(.selection, trigger: isOpen)
            .accessibilityLabel("原文")
            .accessibilityValue(isOpen ? "已展开" : "已收起")
            .accessibilityHint("展开或收起识别出的原文，可加注音、修订")
            .accessibilityIdentifier("translation-card-source-toggle")
        }
    }

    /// A streamed translation's text so far, while it is still the request
    /// on the card.
    private func streamingText(for request: ReaderTranslationRequest) -> String? {
        guard let streaming = model.streamingTranslation,
              streaming.requestID == request.id
        else { return nil }
        return TranslationOutputPolicy.displayText(streaming.text)
    }

    private var showsFavorite: Bool {
        if case .success = model.translationState { return !model.isComicSoundCard }
        return false
    }

    private var handleOffset: CGFloat { hasFavoriteSpace && showsFavorite ? -22 : 0 }

    private var favoriteAction: some View {
        Button {
            model.toggleTranslationFavorite()
        } label: {
            Label(model.isCurrentTranslationFavorite ? "取消收藏译文" : "收藏译文",
                  systemImage: model.isCurrentTranslationFavorite ? "star.fill" : "star")
        }
        .accessibilityIdentifier("translation-favorite")
    }

    private var overlayHeader: some View {
        let tone = bandTone
        return ZStack {
            // On a glass card (2.9.0) the 签条 has no wash of its own: the
            // accent is not laid over the glass. A failure and 修订 still
            // tint it, since they say something.
            (cardIsGlass && tone == .standard ? Color.clear : tone.color(dark: colorScheme == .dark))
                .allowsHitTesting(false)
                .accessibilityHidden(true)

            dragHandle.offset(x: handleOffset)

            HStack(spacing: 0) {
                if usesCompactHeader {
                    translationActionsMenu
                } else {
                    sourceToggle
                }
                Spacer(minLength: 0)
                if hasFavoriteSpace && showsFavorite {
                    favoriteAction
                        .labelStyle(.iconOnly)
                        .buttonStyle(ReaderCardIconButtonStyle(circle: 28))
                }
                if !usesCompactHeader {
                    translationActionsMenu
                }
                closeButton
            }
            // 原文 reaches to the card's edge (its capsule is inset 10 inside
            // its hit area); the narrow header's 更多 keeps the 2.
            .padding(.leading, usesCompactHeader ? ReaderCardHeaderMetrics.horizontalPadding : 0)
            .padding(.trailing, ReaderCardHeaderMetrics.horizontalPadding)

            cardCaption.offset(x: handleOffset)
        }
        .frame(height: Self.headerHeight)
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
        .animation(
            reduceMotion ? JerreaderMotion.reduced : JerreaderMotion.stateChange,
            value: tone
        )
        .overlay {
            Capsule(style: .continuous)
                .fill(Color.primary.opacity(colorScheme == .dark ? 0.4 : 0.22))
                .frame(width: 36, height: 5)
                .offset(x: handleOffset)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
    }

    /// The 签条's wash: the accent, vermilion after a failure, a stronger
    /// accent while the reading is typed in (修订).
    private var bandTone: ReaderCardBandTone {
        if shownRevision != nil { return .editing }
        return isFailure ? .failure : .standard
    }

    /// One line of what the card is about, at the top of 更多 (2.8.0).
    private struct CaptionPart {
        let text: String
        let spoken: String
        let systemImage: String
    }

    /// What the card is about (2.8.0: at the top of 更多; a caption line
    /// in the header from 2.5.0): the direction (翻译未完成 after a
    /// failure, 拟声词 and 词典 on a sound effect, 输入原文 for 手输) and who
    /// translated; how often a word was looked up is in 词条详情. Android's menu heads the same
    /// (shared/.../ui/TranslationCard.kt).
    private var captionParts: [CaptionPart] {
        var parts: [CaptionPart] = []
        // 手输 before anything is translated: the card is only the editor.
        if model.translationState == .idle,
           model.comicSourceRevision?.kind == .typedEntry
        {
            return [CaptionPart(text: "输入原文", spoken: "输入原文", systemImage: "keyboard")]
        }
        if model.isComicSoundCard {
            // The 拟声词 tag is in the 原文 section; this says what the card is.
            return [
                CaptionPart(text: "拟声词", spoken: "拟声词", systemImage: "waveform"),
                CaptionPart(text: "词典", spoken: "词典", systemImage: "character.book.closed"),
            ]
        }
        if let direction = eyebrowText {
            parts.append(
                CaptionPart(
                    text: direction,
                    spoken: spokenEyebrowText ?? direction,
                    systemImage: isFailure ? "exclamationmark.circle" : "translate"
                )
            )
        }
        if let name = model.translationAnswerSource?.modelName
            .trimmingCharacters(in: .whitespacesAndNewlines),
            !name.isEmpty
        {
            parts.append(CaptionPart(text: "来源：\(name)", spoken: "来源：\(name)", systemImage: "cpu"))
        }
        return parts
    }

    /// What the card is about for VoiceOver, which does not open 更多 to
    /// find it: one element at the grabber that reads every part. It is
    /// not drawn and lets touches through to the drag zone.
    @ViewBuilder
    private var cardCaption: some View {
        let parts = captionParts
        if !parts.isEmpty {
            Color.clear
                .frame(width: 36, height: 20)
                .allowsHitTesting(false)
                .accessibilityElement()
                .accessibilityLabel(parts.map(\.spoken).joined(separator: "，"))
                .accessibilityIdentifier("translation-card-caption")
        }
    }

    /// The top of 更多: what the card is about, one line a part, not
    /// pressable.
    @ViewBuilder
    private var cardCaptionMenuSection: some View {
        let parts = captionParts.filter { $0.systemImage != "translate" || !offersSourceSection }
        if !parts.isEmpty {
            Divider()
            Section {
                ForEach(Array(parts.enumerated()), id: \.offset) { _, part in
                    Label(part.text, systemImage: part.systemImage)
                        .font(.footnote)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                        .padding(.horizontal, 16)
                        .frame(maxWidth: .infinity, minHeight: 28, alignment: .leading)
                        .accessibilityLabel(part.spoken)
                }
            }
        }
    }

    /// 2.10.0: the drag zone is the grabber itself with 12 above and below
    /// (and 12 each side), not the header's whole empty width: a touch beside
    /// it falls through to the page.
    private var dragHandle: some View {
        Color.clear
            .frame(
                width: ReaderCardHeaderMetrics.grabberWidth + 24,
                height: 5 + 24
            )
            .contentShape(Rectangle())
            .gesture(handleGesture)
            .accessibilityElement()
            .accessibilityLabel("移动翻译浮窗")
            .accessibilityHint("拖动到屏幕中的其他位置")
            .accessibilityIdentifier("translation-card-drag-handle")
    }

    private var closeButton: some View {
        Button {
            model.dismissTranslation()
        } label: {
            JerreaderSymbol(name: "xmark", size: 15)
        }
        // 2.10.0: a 30pt circle in the 44pt hit area.
        .buttonStyle(ReaderCardIconButtonStyle(circle: 30))
        .accessibilityLabel("关闭翻译")
    }

    private var translationActionsMenu: some View {
        Button {
            paperPanel.wrappedValue = true
        } label: {
            JerreaderSymbol(name: "ellipsis", size: 15)
        }
        .buttonStyle(ReaderCardIconButtonStyle(circle: 28))
        .accessibilityLabel("更多翻译操作")
        .accessibilityIdentifier("translation-card-more")
    }

    /// 更多 (3.0.0 规格 9.9): the slider, then what the system menu held, in
    /// the same order, with the same conditions and identifiers.
    private var morePanel: some View {
        ReaderWindowOpacityPopover(showsSlider: !showsOtherActions) {
            Group {
                if showsOtherActions {
                    Button("返回", systemImage: "chevron.backward") { showsOtherActions = false }
                        .buttonStyle(ReaderWindowMenuButtonStyle())
                    Divider()
                    secondaryActions
                } else {
                    primaryActions
                    Button {
                        showsOtherActions = true
                    } label: {
                        HStack {
                            Text("其他操作")
                            Spacer(minLength: 8)
                            Image(systemName: "chevron.forward").accessibilityHidden(true)
                        }
                    }
                    .buttonStyle(ReaderWindowMenuButtonStyle())
                    .accessibilityIdentifier("translation-menu-other")
#if DEBUG
                    .accessibilityValue(comicLookupEvidence)
#endif
                }
            }
            .buttonStyle(ReaderWindowMenuButtonStyle { paperPanel.wrappedValue = false })
            .toggleStyle(ReaderWindowMenuToggleStyle { paperPanel.wrappedValue = false })
        }
    }

#if DEBUG
    // Only the offline fixture discloses how many scripted readings were
    // combined and whether this card counted a dictionary lookup.
    private var comicLookupEvidence: String {
        guard ComicPageTranslationUITest.isActive,
              ProcessInfo.processInfo.arguments.contains("--jerreader-menu-lookup-evidence"),
              let request = model.translationState.request else { return "" }
        let parts = request.sourceText.components(separatedBy: ComicPageTranslationUITest.reading)
        let eligible = ReaderVocabularyCandidate.term(from: request.sourceText, language: request.sourceLanguage) != nil
        let recorded = model.cardCountedLookup != nil
        return "occurrences=\(parts.count - 1) characters=\(request.sourceText.count) eligible=\(eligible) recorded=\(recorded)"
    }
#endif

    @ViewBuilder
    private var primaryActions: some View {
        // 2.6.1: a card too narrow for 原文 in the header has it here.
        if usesCompactHeader, offersSourceSection, model.cardSourceText != nil {
            Button {
                model.toggleComicSourceExpanded()
            } label: {
                Label(
                    model.isComicSourceExpanded ? "收起原文" : "展开原文",
                    systemImage: "quote.opening"
                )
            }
            .accessibilityHint("展开或收起原文，可加注音、修订")
            .accessibilityIdentifier("translation-menu-source-toggle")
        }

        if !hasFavoriteSpace && showsFavorite { favoriteAction }
        if case let .success(_, result, _) = model.translationState {
            if let displayText = TranslationOutputPolicy.displayText(result.translatedText) {
                Button {
                    UIPasteboard.general.string = displayText
                    model.cardAI.showToast("已复制译文")
                } label: {
                    Label("复制译文", systemImage: "doc.on.doc")
                }
            }
        }

        if case .success = model.translationState, !model.isComicSoundCard {
            Button {
                // Without an AI model, 先接入一个 AI 模型 first (2.5.0).
                model.requestAIReadingFromCard()
            } label: {
                Label("AI 解读", systemImage: "sparkle.magnifyingglass")
            }
            .accessibilityIdentifier("translation-menu-ai-reading")
        }

        if model.offersDictionaryLookup {
            Button {
                model.openContextualLookupFromCard()
            } label: {
                Label("查词典", systemImage: "character.book.closed")
            }
            .accessibilityIdentifier("translation-menu-dictionary")
        }

        // 2.7.0: 加入生词本 sits on the card itself; only a card too
        // narrow for it keeps it in 更多.
        if !model.offersDictionaryLookup { annotationAction }
    }

    @ViewBuilder
    private var annotationAction: some View {
        if model.canAnnotateCurrentSelection {
            Button {
                model.editCurrentSelectionAnnotation()
            } label: {
                Label(
                    "划线与笔记",
                    systemImage: model.isCurrentSelectionAnnotated ? "pencil.line" : "highlighter"
                )
            }
            .accessibilityIdentifier("translation-menu-annotate")
        }

        // 查词典 (2.5.0): with 轻点翻译 on, a word opens this card
        // rather than the word sheet, so the bundled dictionary and
        // the lookup sheet are reached from here; a word's card and a
        // comic's, never a sentence's.
    }

    @ViewBuilder
    private var secondaryActions: some View {
        Section {
            if model.offersDictionaryLookup { annotationAction }
            if model.offersSelectionActionRow {
                if model.canAnnotateCurrentSelection {
                    Button("快速划线", systemImage: "highlighter") {
                        model.addHighlightForCurrentSelection()
                        if model.isCurrentSelectionAnnotated { model.cardAI.showToast("已划线") }
                    }
                    .disabled(model.isCurrentSelectionAnnotated)
                }
                Button("拷贝原文", systemImage: "doc.on.doc") {
                    guard let text = model.translationState.request?.sourceText else { return }
                    UIPasteboard.general.string = text
                    model.cardAI.showToast("已拷贝")
                }
            }
            if model.canAddCurrentSelectionToVocabulary { addToVocabularyButton }
            if let previous = model.cardPreviousEncounter { previousEncounterRow(previous) }
            if SpeechFeatureAvailability.isEnabled,
               model.translationState.request?.sourceLanguage != nil
            {
                Button {
                    model.toggleTranslationSpeech()
                } label: {
                    Label(
                        model.isSpeakingTranslationSource ? "停止朗读" : "朗读当前句段",
                        systemImage: model.isSpeakingTranslationSource ? "stop.fill" : "speaker.wave.2"
                    )
                }
            }
            if model.offersCrossPageExpansion {
                Button {
                    model.expandTranslationAcrossPage()
                } label: {
                    Label(
                        model.isExpandingCrossPageTranslation
                            ? "正在扩展跨页句段…"
                            : "扩展跨页句段",
                        systemImage: "rectangle.split.2x1"
                    )
                }
                .disabled(!model.canExpandTranslationAcrossPage)
            }
        }
        Divider()
        Section {
            if model.translationState.request?.targetLanguage == .japanese && !model.isComicSoundCard {
                Toggle("译文注音", isOn: $japaneseFuriganaEnabled)
                    .accessibilityIdentifier("reader-furigana-toggle")
            }
            if case let .failure(failedRequest, _) = model.translationState {
                let options: [(LanguageCode, String)] = [
                    (.japanese, "源语言：日语"),
                    (.english, "源语言：英语"),
                    (.simplifiedChinese, "源语言：简体中文")
                ]
                ForEach(options, id: \.0) { code, title in
                    if code != failedRequest.sourceLanguage {
                        Button {
                            model.changeTranslationSource(code)
                        } label: {
                            Label(title, systemImage: "arrow.left.arrow.right")
                        }
                    }
                }

                Button {
                    onOpenSettings()
                } label: {
                    Label("翻译设置", systemImage: "gearshape")
                }
            }

            Button {
                model.retryTranslation()
            } label: {
                Label("重新翻译", systemImage: "arrow.clockwise")
            }
            .disabled(!model.canRetryTranslation)
        }
        if let source = model.comicCardSourceText {
            Divider()
            comicMenuSection(source: source)
        }
        cardCaptionMenuSection
    }

    @ViewBuilder
    private func comicMenuSection(source: String) -> some View {
        Section {
            if model.comicCardIsPartial {
                Text("只读到部分")
                    .font(.footnote)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .padding(.horizontal, 16)
                    .frame(maxWidth: .infinity, minHeight: 28, alignment: .leading)

                Button {
                    if let image = model.comicCardBlockImage() {
                        enlargedComicImage = ReaderComicBlockImage(image: image)
                    }
                } label: {
                    Label("查看这一块原图", systemImage: "photo")
                }

                Button {
                    model.armComicBoxSelection()
                } label: {
                    Label("调整范围", systemImage: "crop")
                }
                .accessibilityHint("重新拖出一个框，只框住要翻的字")
            }

            // Typed text (手输) has no block on the page to look at or mark.
            if model.comicCardHasBlock {
                Button {
                    model.askAIToReadComicBlock()
                } label: {
                    Label("让 AI 看图", systemImage: "eye")
                }
                .disabled(model.currentComicVision?.phase == .loading)
                .accessibilityHint("把这一块的图发给你设置的 AI 模型，让它读字并翻译")

                Button(role: .destructive) {
                    model.markComicBlockNotText()
                } label: {
                    Label("这不是字", systemImage: "xmark.circle")
                }
                .accessibilityHint("记住这里不是字，以后点到这里直接翻页；之后几秒内可以撤销")
            }
        }
    }

    /// 已是中文 (2.9.0): a comic block read as Chinese with a Chinese
    /// target. Not a failure: the card shows the reading under the words.
    private var isAlreadyChinese: Bool {
        if case .failure(_, .alreadyChinese) = model.translationState { return true }
        return false
    }

    private var isFailure: Bool {
        if case .failure = model.translationState { return !isAlreadyChinese }
        return false
    }

    /// The language direction, as the result reports it once it is in: the
    /// first line at the top of 更多 (自动识别 → … while the source
    /// language is not known yet), as Android's.
    private var eyebrowText: String? {
        if model.isComicSoundCard {
            return "拟声词 · 词典"
        }
        switch model.translationState {
        case .idle:
            return nil
        case let .loading(request):
            return directionText(from: request.sourceLanguage, to: request.targetLanguage)
        case let .success(_, result, _):
            return directionText(from: result.sourceLanguage, to: result.targetLanguage)
        case .failure:
            return isAlreadyChinese ? "已是中文" : "翻译未完成"
        }
    }

    private func directionText(from source: LanguageCode?, to target: LanguageCode) -> String {
        let from = source?.displayName ?? "自动识别"
        return "\(from) → \(target.displayName)"
    }

    /// The direction as VoiceOver reads it: 「日语译为简体中文」, as Android's.
    private var spokenEyebrowText: String? {
        guard !model.isComicSoundCard else { return nil }
        switch model.translationState {
        case let .loading(request):
            return spokenDirection(from: request.sourceLanguage, to: request.targetLanguage)
        case let .success(_, result, _):
            return spokenDirection(from: result.sourceLanguage, to: result.targetLanguage)
        case .failure:
            return isAlreadyChinese ? "已是中文，不用翻译" : nil
        case .idle:
            return nil
        }
    }

    private func spokenDirection(from source: LanguageCode?, to target: LanguageCode) -> String {
        guard let source else { return "自动识别语言，译为\(target.displayName)" }
        return "\(source.displayName)译为\(target.displayName)"
    }

    /// What the body shows. A streamed translation and its result are one
    /// text view, so the text does not cross-fade with itself when the
    /// stream completes.
    private enum BodyContent {
        case text(String, isStreaming: Bool)
        case invalid
        case status
    }

    private var bodyContent: BodyContent {
        switch model.translationState {
        case let .success(_, result, _):
            guard let text = TranslationOutputPolicy.displayText(result.translatedText) else {
                return .invalid
            }
            return .text(text, isStreaming: false)
        case let .loading(request):
            guard let partial = streamingText(for: request) else { return .status }
            return .text(partial, isStreaming: true)
        case let .failure(request, .alreadyChinese):
            // 已是中文: the reading itself, selectable as a translation is.
            return .text(request.sourceText, isStreaming: false)
        case .idle, .failure:
            return .status
        }
    }

    /// The body's identity: a streamed translation keeps its view into its
    /// result; every other change of phase replaces the body, as before.
    private var translationBodyIdentity: String {
        switch model.translationState {
        case let .loading(request):
            return streamingText(for: request) == nil
                ? translationPhaseIdentity
                : "text-\(request.id.uuidString)"
        case let .success(request, _, _):
            return "text-\(request.id.uuidString)"
        case .idle, .failure:
            return translationPhaseIdentity
        }
    }

    @ViewBuilder
    private var translationBody: some View {
        if model.isComicBook {
            comicTranslationBody
        } else {
            readerTranslationBody
        }
    }

    private var bodyTransition: AnyTransition {
        if reduceMotion { return .identity }
        if case .loading = model.translationState { return .identity }
        if case .text = bodyContent { return .identity }
        return .opacity.combined(with: .scale(scale: 0.985, anchor: .top))
    }

    /// A book's body. 2.6.1: under it, while 原文 is open, the 原文
    /// section with 注音 and 修订, as on a comic's card, in every phase (a
    /// corrected passage shows while it is translated).
    private var readerTranslationBody: some View {
        ScrollViewReader { proxy in
            Group {
                switch bodyContent {
                case let .text(text, isStreaming):
                    measuredScrollView(
                        identifier: isStreaming
                            ? "translation-streaming-scroll-view"
                            : "translation-result-scroll-view"
                    ) {
                        VStack(alignment: .leading, spacing: 0) {
                            translationTextContent(text, isStreaming: isStreaming)
                            comicSourceSection
                        }
                    }
                case .invalid:
                    ScrollView(.vertical) {
                        VStack(alignment: .leading, spacing: 0) {
                            invalidTranslationContent
                            comicSourceSection
                        }
                        .modifier(ReaderResizeTextWidth())
                    }
                    .scrollBounceBehavior(.basedOnSize)
                    .scrollDismissesKeyboard(.interactively)
                    .modifier(ReaderWindowFootFade())
                case .status:
                    ScrollView(.vertical) {
                        VStack(alignment: .leading, spacing: 0) {
                            statusContent
                            comicSourceSection
                        }
                        .modifier(ReaderResizeTextWidth())
                    }
                    .scrollBounceBehavior(.basedOnSize)
                    .scrollDismissesKeyboard(.interactively)
                    .modifier(ReaderWindowFootFade())
                }
            }
            .id(translationBodyIdentity)
            .transition(bodyTransition)
            .modifier(sourceSectionFollower(proxy))
        }
    }

    /// A comic's body (2.2.0): the phase in one scroll view measured whole,
    /// and under it what 让 AI 看图 brought back, once asked for from 更多.
    ///
    /// 2.6.0: between them, while 原文 is open, the 原文 section with 注音
    /// and 修订 (`comicSourceSection`); 输入原文 (手输) has no translation
    /// yet and shows the section alone. Opening it, or 修订 in it, scrolls
    /// it into view.
    private var comicTranslationBody: some View {
        ScrollViewReader { proxy in
            measuredScrollView(identifier: comicScrollIdentifier) {
                VStack(alignment: .leading, spacing: 0) {
                    if model.translationState.request != nil {
                        // Old and new phase overlap while they cross-fade instead of
                        // stacking, so the card does not grow for the moment.
                        ZStack(alignment: .topLeading) {
                            comicPhaseContent
                                .id(translationBodyIdentity)
                                .transition(bodyTransition)
                        }
                    }
                    comicSourceSection
                    if model.currentComicVision != nil {
                        ReaderComicVisionAnswer(model: model) { reading in
                            beginSourceRevision(prefill: reading)
                        }
                            .padding(.horizontal, 16)
                            .padding(.bottom, 14)
                    }
                }
            }
            .modifier(sourceSectionFollower(proxy))
        }
    }

    /// Keeps the 原文 section in view: opening it, 修订 in it, and the
    /// keyboard rising (which shrinks the card, the field and 重新翻译 stay
    /// in view) scroll the card to it. A comic's body and a book's (2.6.1).
    private func sourceSectionFollower(_ proxy: ScrollViewProxy) -> ReaderSourceSectionFollower {
        ReaderSourceSectionFollower(
            isExpanded: model.isComicSourceExpanded,
            revisionID: shownRevision?.id,
            maximumCardHeight: maximumCardHeight,
            scroll: { anchor in scrollToSourceSection(proxy, anchor: anchor) }
        )
    }

    /// Scrolls the card to the 原文 section once it has been laid out.
    private func scrollToSourceSection(_ proxy: ScrollViewProxy, anchor: UnitPoint) {
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(60))
            withAnimation(reduceMotion ? nil : JerreaderMotion.stateChange) {
                proxy.scrollTo(Self.sourceSectionID, anchor: anchor)
            }
        }
    }

    @ViewBuilder
    private var comicPhaseContent: some View {
        switch bodyContent {
        case let .text(text, isStreaming):
            translationTextContent(text, isStreaming: isStreaming)
        case .invalid:
            invalidTranslationContent
        case .status:
            statusContent
        }
    }

    private var comicScrollIdentifier: String {
        switch bodyContent {
        case let .text(_, isStreaming):
            return isStreaming ? "translation-streaming-scroll-view" : "translation-result-scroll-view"
        case .invalid, .status:
            return "translation-status-scroll-view"
        }
    }

    /// The scrolling part of the card, as tall as its content up to
    /// `maximumContentHeight`.
    private func measuredScrollView<Content: View>(
        identifier: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        // 2.10.0: the window decides the height (`ReaderWindowLayout`: the
        // content up to the cap, then a whole number of lines); the scroll
        // view takes what it is given, and fades its foot while more text
        // is below.
        ScrollView(.vertical) {
            content()
                .modifier(ReaderResizeTextWidth())
        }
        .scrollBounceBehavior(.basedOnSize)
        .scrollDismissesKeyboard(.interactively)
        .accessibilityIdentifier(identifier)
        .modifier(ReaderWindowFootFade())
    }

    /// The translation. AI answers open in the explanation page since 2.5.0
    /// (更多 › AI 解读), not under it.
    @ViewBuilder
    private func translationTextContent(_ text: String, isStreaming: Bool) -> some View {
        translatedText(text, isStreaming: isStreaming)
            .frame(maxWidth: .infinity, alignment: .leading)
            .modifier(ReaderInkReveal(active: !reduceMotion && !isAlreadyChinese && loadingRequest != nil
                && loadingRequest == model.translationState.request?.id))
            .padding(.horizontal, 16)
            .padding(.top, 2)
            .padding(.bottom, 8)
    }

    private func translatedText(_ text: String, isStreaming: Bool) -> some View {
        // 原文点词对照 (2.10.0): the words the tapped one of the 原文 matches.
        let alignment = model.alignmentController
        let highlights = alignment?.translationRanges
            .map { NSRange(location: $0.start, length: $0.end - $0.start) } ?? []
        return VStack(alignment: .leading, spacing: 10) {
            if let lookup = model.currentComicSoundLookup {
                ReaderComicSoundLookupView(lookup: lookup)
            } else {
                if japaneseFuriganaEnabled,
                   model.translationState.request?.targetLanguage == .japanese {
                    JapaneseFuriganaText(text: text, highlightRanges: highlights, scrollsHighlightIntoView: true)
                } else {
                    if isAlreadyChinese {
                        // 2.9.0: what the card shows is the reading, not a
                        // translation; nothing was sent.
                        Text("已是中文")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(JerreaderTheme.secondaryText)
                            .accessibilityHidden(true)
                            .accessibilityIdentifier("translation-card-already-chinese")
                    }
                    // 2.6.0: while a model streams it, an accent dot pulses
                    // after the last character; it goes with the stream.
                    // 2.8.0: justified, and a long press selects any part.
                    JerreaderParagraphText(
                        text: text,
                        language: model.translationState.request?.targetLanguage,
                        isStreaming: isStreaming,
                        accessibilityText: isAlreadyChinese ? "已是中文，原文：\(text)" : "译文：\(text)",
                        highlightRanges: highlights,
                        scrollsHighlightIntoView: true
                    )
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .overlay(alignment: .topTrailing) {
            if alignment?.isWaiting == true {
                ProgressView()
                    .controlSize(.small)
                    .accessibilityLabel("正在找对应的词")
                    .accessibilityIdentifier("alignment-waiting")
            }
        }
        .accessibilityLabel(isAlreadyChinese ? "已是中文，原文：\(text)" : "译文：\(text)")
    }

    // MARK: 学习 (2.7.0)

    /// 上次见：「…」《书名》; a comic's line comes with its crop. A tap opens the word.
    private func previousEncounterRow(_ previous: ReaderPreviousEncounter) -> some View {
        Button {
            previousEncounterWord = previous.lookupKey
        } label: {
            HStack(spacing: 8) {
                if let crop = previous.cropFileName {
                    LearningCropThumbnail(fileName: crop, side: 32)
                }
                Text(previousEncounterText(previous))
                    .font(.footnote)
                    .foregroundStyle(JerreaderTheme.secondaryText)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .contentShape(Rectangle())
        }
        .accessibilityLabel(previousEncounterText(previous))
        .accessibilityHint("打开这个词的详情")
        .accessibilityIdentifier("card-previous-encounter")
    }

    private func previousEncounterText(_ previous: ReaderPreviousEncounter) -> String {
        var text = "上次见："
        if !previous.snippet.isEmpty { text += "「\(previous.snippet)」" }
        if let title = previous.bookTitle, !title.isEmpty { text += "《\(title)》" }
        return text
    }

    /// Uses the existing vocabulary transaction from the secondary menu.
    private var addToVocabularyButton: some View {
        let isIn = model.isCurrentSelectionInVocabulary
        let isAdding = model.isAddingCurrentSelectionToVocabulary
        return Button {
            model.addCurrentSelectionToVocabulary()
        } label: {
            Label(
                isAdding ? "正在查询词形…" : isIn ? "已加入生词本" : "加入生词本",
                systemImage: isIn ? "bookmark.fill" : "bookmark"
            )
        }
        .disabled(isIn || isAdding)
        .accessibilityIdentifier("card-add-to-vocabulary")
    }

    /// An empty translation, with ↻ 重新翻译 where the old hint pointed to
    /// 更多 (2.6.0).
    private var invalidTranslationContent: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("译文内容为空。")
                .font(.subheadline)
            retryButton
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16)
        .padding(.top, 2)
        .padding(.bottom, 14)
    }

    private var statusContent: some View {
        VStack(alignment: .leading, spacing: 10) {
            translationContent
        }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.top, 2)
            .padding(.bottom, 14)
            .fixedSize(horizontal: false, vertical: true)
    }

    /// 2.6.0 (DESIGN_2.0 §9.8): 翻译中 is two bars shaped like the coming
    /// lines (`ReaderCardSkeleton`, 44pt, about 6pt more than 2.5.0's
    /// spinner); a failure says what went wrong at 15pt with ↻ 重新翻译 (or
    /// 翻译设置 when retrying cannot help) right under it, instead of
    /// sending the reader to 更多.
    @ViewBuilder
    private var translationContent: some View {
        switch model.translationState {
        case .idle:
            EmptyView()
        case let .loading(request):
            ReaderCardSkeleton(title: loadingTitle, detail: loadingDetail, paper: cardPaper)
                .onAppear { loadingRequest = request.id }
        case .success:
            EmptyView()
        case let .failure(_, error):
            VStack(alignment: .leading, spacing: 4) {
                Text(error.message)
                    .font(.subheadline)
                    .fixedSize(horizontal: false, vertical: true)
                if error == .likelyChinese {
                    // 像是中文 (2.9.0): read the block again in Chinese,
                    // as 原文 › 源语言 › 简体中文 does.
                    Button {
                        model.chooseCardSourceLanguage(.simplifiedChinese)
                    } label: {
                        Text("按简体中文重新识字")
                    }
                    .buttonStyle(ReaderCardTextButtonStyle())
                    .accessibilityIdentifier("translation-card-reread-chinese")
                } else if error.canRetry {
                    retryButton
                } else {
                    Button {
                        onOpenSettings()
                    } label: {
                        Text("翻译设置")
                    }
                    .buttonStyle(ReaderCardTextButtonStyle())
                    .accessibilityIdentifier("translation-card-settings")
                }
            }
        }
    }

    /// ↻ 重新翻译 on the card (2.6.0); greyed out while a retry cools down.
    private var retryButton: some View {
        Button {
            model.retryTranslation()
        } label: {
            HStack(spacing: 4) {
                JerreaderSymbol(name: "arrow.clockwise", size: 13)
                Text("重新翻译")
            }
        }
        .buttonStyle(ReaderCardTextButtonStyle())
        .disabled(!model.canRetryTranslation)
        .accessibilityIdentifier("translation-card-retry")
    }

    private var loadingDetail: String {
        if model.isComicSoundCard {
            return "正在查询本地词典…"
        }
        guard let provider = model.translationState.request?.provider else {
            return "正在准备翻译服务"
        }
        return provider == .apple
            ? "首次使用可能需要数分钟下载语言包；请确认系统提示并保持 App 在前台。"
            : "正在安全请求所选 AI 服务"
    }

    private var loadingTitle: String {
        if model.isComicSoundCard {
            return "正在查询词典…"
        }
        return model.translationState.request?.provider == .apple
            ? "正在准备 Apple 翻译…"
            : "正在翻译…"
    }

    private var translationPhaseIdentity: String {
        switch model.translationState {
        case .idle:
            return "idle"
        case let .loading(request):
            return "loading-\(request.id.uuidString)"
        case let .success(request, _, _):
            return "success-\(request.id.uuidString)"
        case let .failure(request, _):
            return "failure-\(request.id.uuidString)"
        }
    }
}

private struct ReaderAnnotationEditor: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let draft: ReaderAnnotationEditorDraft
    let onSave: (String, ReadingAnnotationColor) -> Void
    let onDelete: (() -> Void)?

    @State private var noteText: String
    @State private var color: ReadingAnnotationColor

    init(
        draft: ReaderAnnotationEditorDraft,
        onSave: @escaping (String, ReadingAnnotationColor) -> Void,
        onDelete: (() -> Void)?
    ) {
        self.draft = draft
        self.onSave = onSave
        self.onDelete = onDelete
        _noteText = State(initialValue: draft.noteText)
        _color = State(initialValue: draft.color)
    }

    var body: some View {
        NavigationStack {
            StoreSettingsList {
                Section {
                    Text(draft.selectedText)
                        .font(.body)
                        .textSelection(.enabled)
                } header: { Text("原文").sectionTitle() }

                Section {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 44))]) {
                        ForEach(ReadingAnnotationColor.allCases) { option in
                            Button {
                                withAnimation(reduceMotion ? nil : JerreaderMotion.stateChange) {
                                    color = option
                                }
                            } label: {
                                Circle()
                                    .fill(option.tintColor)
                                    .frame(width: 30, height: 30)
                                    .overlay {
                                        if color == option {
                                            Image(systemName: "checkmark")
                                                .font(.caption.bold())
                                                .foregroundStyle(.white)
                                        }
                                    }
                                    .overlay {
                                        Circle()
                                            .stroke(
                                                color == option
                                                    ? Color.primary.opacity(0.42)
                                                    : Color.clear,
                                                lineWidth: 2
                                            )
                                    }
                            }
                            .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.90))
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityLabel(option.title)
                            .accessibilityAddTraits(color == option ? .isSelected : [])
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 4)
                } header: { Text("划线颜色").sectionTitle() }

                Section {
                    TextEditor(text: $noteText)
                        .frame(minHeight: 130)
                        .scrollContentBackground(.hidden)
                        .accessibilityLabel("笔记内容")
                } header: { Text("笔记").sectionTitle() }

                if let onDelete {
                    Section {
                        Button("删除划线与笔记", role: .destructive) {
                            onDelete()
                            dismiss()
                        }
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .jerreaderSheetBackground()
            .navigationTitle("划线与笔记")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        onSave(noteText, color)
                        dismiss()
                    }
                    .fontWeight(.semibold)
                }
            }
        }
        .tint(JerreaderTheme.accent)
        .frame(maxWidth: 680)
        .sensoryFeedback(.selection, trigger: color)
    }
}

private struct ReaderContextExplanationSheet: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dismiss) private var dismiss
    let model: EPUBReaderViewModel

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if activeLensMode != nil {
                    lensSelector
                    if !model.isComicBook {
                        companionModePicker
                    }
                    Divider()
                }
                Group {
                    switch model.contextExplanationState {
                    case .idle:
                        ProgressView()
                    case let .loading(request):
                        explanationLoading(request)
                    case let .success(request, result):
                        explanationResult(request: request, result: result)
                    case let .failure(request, error):
                        explanationFailure(request: request, error: error)
                    }
                }
                .id(explanationPhaseIdentity)
                .transition(
                    .opacity.combined(with: .scale(scale: 0.985, anchor: .top))
                )
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .jerreaderSheetBackground()
            .navigationTitle(activeLensMode == nil ? "AI 句子结构分析" : "AI 解读")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { dismiss() }
                }
            }
        }
        .tint(JerreaderTheme.accent)
        .frame(maxWidth: 720)
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: explanationPhaseIdentity
        )
        .sensoryFeedback(
            .success,
            trigger: explanationPhaseIdentity
        ) { oldValue, newValue in
            model.translationSettings.translationHapticsEnabled
                && oldValue != newValue
                && newValue.hasPrefix("success")
        }
        .onDisappear {
            model.dismissContextExplanation()
        }
    }

    private func explanationLoading(
        _ request: ReaderContextExplanationRequest
    ) -> some View {
        VStack(spacing: 20) {
            JerreaderLoadingGlyph(systemImage: "SPARKLES", size: 72)

            VStack(spacing: 6) {
                Text(request.lens.map { "正在生成“\($0.mode.title)”…" } ?? "正在分析句子结构与语法…")
                    .font(.headline)
                Text(request.lens == nil ? "前后文只用于判断省略、指代与词义" : "只依据选中文字和有限前后文，不剧透")
                    .font(.caption)
                    .foregroundStyle(JerreaderTheme.secondaryText)
            }

            focusedText(request.focusedText)
        }
        .frame(maxWidth: 560)
        .padding(28)
        .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.card, hasShadow: true)
        .padding(24)
    }

    private func explanationResult(
        request: ReaderContextExplanationRequest,
        result: ContextExplanationResult
    ) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                focusedText(request.focusedText)
                // Only grammar answers belong in the grammar notebook.
                if request.lens == nil || request.lens?.mode == .grammar {
                    SaveGrammarNoteButton(draft: model.grammarNoteDraft(request: request, result: result))
                }

                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 11) {
                        JerreaderSymbol(name: "SPARKLES", size: 18)
                            .foregroundStyle(JerreaderTheme.onPrimaryAction)
                            .frame(width: 34, height: 34)
                            .background(
                                JerreaderTheme.primaryAction,
                                in: RoundedRectangle(cornerRadius: JerreaderRadius.small, style: .continuous)
                            )

                        VStack(alignment: .leading, spacing: 2) {
                            Text(request.lens?.mode.title ?? "语法与结构分析")
                                .font(.headline)
                            Text(request.lens?.mode.detail ?? "拆解句子成分、修饰关系与重点语法")
                                .font(.caption2)
                                .foregroundStyle(JerreaderTheme.secondaryText)
                        }
                    }

                    if let basis = model.readingLensBasis(for: request) {
                        Text(basis)
                            .font(.caption2)
                            .foregroundStyle(JerreaderTheme.secondaryText)
                            .fixedSize(horizontal: false, vertical: true)
                    }

                    Text(readerAnswerDisplay(result.explanation))
                        .font(.body)
                        .lineSpacing(6)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .jerreaderPaperCard(padding: 20, radius: JerreaderRadius.card)
                .jerreaderReveal(order: 1)

                JerreaderStatusPill(
                    title: "只发送所选文字与有限前后文",
                    systemImage: "lock.shield"
                )
            }
            .frame(maxWidth: 680)
            .frame(maxWidth: .infinity)
            .padding(20)
        }
    }

    private func explanationFailure(
        request: ReaderContextExplanationRequest?,
        error: ReaderContextExplanationError
    ) -> some View {
        VStack(spacing: 18) {
            JerreaderSymbol(name: "WARNING", size: 32)
                .foregroundStyle(JerreaderTheme.vermilion)
                .frame(width: 72, height: 72)
                .background(
                    JerreaderTheme.vermilion.opacity(0.12),
                    in: RoundedRectangle(cornerRadius: JerreaderRadius.card, style: .continuous)
                )
            Text(request?.lens == nil ? "暂时无法完成语法分析" : "AI 解读暂不可用")
                .font(.title3.bold())
            Text(error.message)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            if request != nil, error.canRetry {
                Button {
                    model.retryContextExplanation()
                } label: {
                    JerreaderLabel(title: "重新生成", icon: "arrow.clockwise", size: 16)
                }
                .buttonStyle(JerreaderPrimaryButtonStyle(height: 44, fullWidth: false))
            }
        }
        .padding(28)
        .frame(maxWidth: 520)
        .jerreaderPaperCard(padding: 0, radius: JerreaderRadius.hero, hasShadow: true)
        .padding(24)
    }

    private func focusedText(_ text: String) -> some View {
        HStack(alignment: .top, spacing: 11) {
            Image(systemName: "quote.opening")
                .font(.caption.weight(.bold))
                .foregroundStyle(JerreaderTheme.accent)
                .padding(.top, 2)

            Text(text)
                .font(.subheadline)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .lineLimit(5)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(15)
        .background(
            JerreaderTheme.accentFill.opacity(0.58),
            in: RoundedRectangle(cornerRadius: 15, style: .continuous)
        )
        .overlay {
            RoundedRectangle(cornerRadius: 15, style: .continuous)
                .stroke(JerreaderTheme.accent.opacity(0.12), lineWidth: 0.75)
        }
        .accessibilityLabel("所选原文：\(text)")
    }

    private var explanationPhaseIdentity: String {
        switch model.contextExplanationState {
        case .idle:
            return "idle"
        case let .loading(request):
            return "loading-\(request.id.uuidString)"
        case let .success(request, _):
            return "success-\(request.id.uuidString)"
        case let .failure(request, _):
            return "failure-\(request?.id.uuidString ?? "none")"
        }
    }
}

extension ReaderContextExplanationSheet {
    fileprivate var activeLensMode: AIReadingLensMode? {
        switch model.contextExplanationState {
        case .idle:
            return nil
        case let .loading(request), let .success(request, _):
            return request.lens?.mode
        case let .failure(request, _):
            return request?.lens?.mode
        }
    }

    /// Kept per book; choosing the other one asks the shown lens again.
    fileprivate var companionModePicker: some View {
        JerreaderPillPicker(
            options: ReadingCompanionMode.allCases.map { mode in
                JerreaderPillPicker<ReadingCompanionMode>.Option(
                    value: mode,
                    title: "按\(mode.title)读"
                )
            },
            selection: Binding(
                get: { model.companion.mode },
                set: { newMode in
                    guard newMode != model.companion.mode, let lens = activeLensMode else { return }
                    model.companion.setMode(newMode)
                    model.requestContextExplanation(lensMode: lens)
                }
            )
        )
        .padding(.horizontal, 16)
        .padding(.bottom, 10)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("读法")
        .accessibilityIdentifier("ai_reading_companion_mode")
    }

    /// Switching lens asks the same passage a different question.
    fileprivate var lensSelector: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(AIReadingLensMode.allCases) { mode in
                    let isActive = mode == activeLensMode
                    Button {
                        guard !isActive else { return }
                        model.requestContextExplanation(lensMode: mode)
                    } label: {
                        Text(mode.title)
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 14)
                            .frame(minHeight: 36)
                            .foregroundStyle(isActive ? JerreaderTheme.onPrimaryAction : Color.primary.opacity(0.72))
                            .background(
                                isActive ? JerreaderTheme.primaryAction : JerreaderTheme.paper,
                                in: Capsule()
                            )
                            .overlay {
                                Capsule()
                                    .strokeBorder(JerreaderTheme.line, lineWidth: isActive ? 0 : 0.75)
                            }
                            .contentShape(Capsule())
                    }
                    .buttonStyle(JerreaderPressButtonStyle())
                    .accessibilityHint(mode.detail)
                    .accessibilityAddTraits(isActive ? .isSelected : [])
                    .accessibilityIdentifier("ai_reading_lens_\(mode.rawValue)")
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
        }
    }
}

private struct ReaderNavigationSheet: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let model: EPUBReaderViewModel
    @Binding var foldedChapters: Set<UUID>
    @Binding var lastSearchHit: UUID?
    let onNavigate: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var section: ReaderNavigationSection

    // A sheet can retain the presenting closure from before the title tap.
    // Derive its initial tab from the book when the sheet is constructed.
    init(model: EPUBReaderViewModel, foldedChapters: Binding<Set<UUID>>,
         lastSearchHit: Binding<UUID?>, onNavigate: @escaping () -> Void) {
        self.model = model
        _foldedChapters = foldedChapters
        _lastSearchHit = lastSearchHit
        self.onNavigate = onNavigate
        _section = State(initialValue: model.isComicBook ? .bookmarks : .contents)
    }

    @State private var query = ""
    /// Edited on top of this sheet. The reader screen has its own editor
    /// sheet, but it cannot open while this one is up.
    @State private var editingDraft: ReaderAnnotationEditorDraft?

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                // The pill picker ticks its own selection haptic.
                JerreaderPillPicker(
                    options: ReaderNavigationSection.allCases.map { item in
                        JerreaderPillPicker<ReaderNavigationSection>.Option(
                            value: item,
                            title: item.title,
                            systemImage: item.systemImage
                        )
                    },
                    selection: $section
                )
                .accessibilityElement(children: .contain)
                .accessibilityLabel("阅读导航")
                .padding(.horizontal, 16)
                .padding(.vertical, 10)

                Divider()

                navigationContent
                    .id(section)
                    .transition(
                        .opacity.combined(with: .scale(scale: 0.99, anchor: .top))
                    )
            }
            .jerreaderSheetBackground()
            .navigationTitle("阅读导航")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { dismiss() }
                }
            }
        }
        .tint(JerreaderTheme.accent)
        .animation(
            reduceMotion ? nil : JerreaderMotion.stateChange,
            value: section
        )
        .onAppear {
            query = model.lastSearchQuery
            model.resumeInterruptedSearch()
        }
        .onDisappear {
            model.cancelSearch()
        }
        .sheet(item: $editingDraft) { draft in
            ReaderAnnotationEditor(
                draft: draft,
                onSave: { note, color in
                    model.saveAnnotation(draft, noteText: note, color: color)
                },
                onDelete: {
                    guard let annotation = model.annotations.first(where: {
                        $0.id == draft.annotationID
                    }) else { return }
                    model.deleteAnnotation(annotation)
                }
            )
            .jerreaderPageSheet(expandable: true)
        }
    }

    @ViewBuilder
    private var navigationContent: some View {
        switch section {
        case .contents:
            contentsView
        case .search:
            searchView
        case .bookmarks:
            bookmarksView
        case .annotations:
            annotationsView
        }
    }

    @ViewBuilder
    private var contentsView: some View {
        if model.outline.isEmpty {
            ContentUnavailableView(
                "没有可跳转的目录",
                systemImage: "list.bullet.rectangle",
                description: Text("可用阅读界面底部的按钮翻页，或拖动进度条跳转。")
            )
        } else {
            let currentID = model.currentOutlineItem?.id
            let rows = ReaderOutlineBuilder.rows(model.outline, collapsed: foldedChapters)
            ScrollViewReader { proxy in
                List(rows) { row in
                    chapterRow(row, current: row.id == currentID)
                        .id(row.id)
                        .listRowBackground(row.id == currentID ? JerreaderTheme.accent.opacity(0.10) : Color.clear)
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
                .task(id: currentID) {
                    guard let currentID else { return }
                    foldedChapters.subtract(ReaderOutlineBuilder.ancestors(model.outline, of: currentID))
                    await Task.yield()
                    guard !Task.isCancelled else { return }
                    proxy.scrollTo(currentID, anchor: .center)
                }
            }
        }
    }

    private func chapterRow(_ row: ReaderOutlineBuilder.Row, current: Bool) -> some View {
        let item = row.item
        let folded = foldedChapters.contains(item.id)
        return HStack(spacing: 6) {
            RoundedRectangle(cornerRadius: 1.5)
                .fill(current ? JerreaderTheme.accent : .clear).frame(width: 3)
            if row.hasChildren {
                Button {
                    withAnimation(reduceMotion ? nil : JerreaderMotion.stateChange) {
                        if folded { foldedChapters.remove(item.id) }
                        else { foldedChapters.insert(item.id) }
                    }
                } label: {
                    Image(systemName: folded ? "chevron.right" : "chevron.down")
                        .font(.caption.bold()).frame(width: 40, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel((folded ? "展开" : "收起") + item.title)
            }
            Button {
                if item.link.href.isEmpty { return }
                model.go(to: item)
                onNavigate()
            } label: {
                HStack {
                    Text(item.title)
                        .foregroundStyle(current ? JerreaderTheme.accent : .primary)
                        .fontWeight(current ? .semibold : .regular)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if let start = item.startProgression {
                        Text("\(Int((start * 100).rounded()))%")
                            .font(.caption.monospacedDigit()).foregroundStyle(JerreaderTheme.secondaryText)
                    }
                }.frame(minHeight: 44).contentShape(Rectangle())
            }
            .disabled(item.link.href.isEmpty)
            .accessibilityAddTraits(current ? .isSelected : [])
        }
        .padding(.leading, CGFloat(min(5, item.depth)) * 16)
        .buttonStyle(.plain)
    }

    private var searchView: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass")
                    .foregroundStyle(.secondary)

                TextField("搜索整本书", text: $query)
                    .accessibilityIdentifier("reader-search-query")
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .onSubmit { if !model.isSearching { model.search(query) } }

                if !query.isEmpty {
                    Button {
                        query = ""
                        model.search("")
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(.secondary)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("清除搜索")
                }

                Button(model.isSearching ? "搜索中…" : "搜索") { model.search(query) }
                    .accessibilityIdentifier("reader-search-submit")
                    .font(.subheadline.weight(.semibold))
                    .disabled(model.isSearching || query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .padding(12)
            .background(JerreaderTheme.paper, in: RoundedRectangle(cornerRadius: 14))
            .padding(14)

            if !model.searchResults.isEmpty {
                HStack {
                    Text(searchCountText)
                        .font(.caption)
                        .foregroundStyle(JerreaderTheme.text)
                    Spacer()
                    if model.isSearching {
                        ProgressView().controlSize(.small)
                    } else if model.searchPhase == .more || model.searchPhase == .failed {
                        Button(model.searchPhase == .more ? "继续加载" : "重试") { model.loadMoreSearchResults() }
                            .font(.subheadline)
                    }
                }
                .frame(minHeight: 32)
                .padding(.horizontal, 16)

                ScrollViewReader { proxy in
                    List {
                        ForEach(model.searchResults) { result in
                            Button {
                                lastSearchHit = result.id
                                model.go(to: result)
                                onNavigate()
                            } label: {
                                VStack(alignment: .leading, spacing: 7) {
                                    HStack {
                                        Text(result.chapterTitle)
                                            .font(.caption.weight(.semibold))
                                            .foregroundStyle(JerreaderTheme.secondaryText)
                                            .lineLimit(1)
                                        Spacer()
                                        if let progress = result.progress {
                                            Text("\(Int((progress * 100).rounded()))%")
                                                .font(.caption2.monospacedDigit())
                                                .foregroundStyle(JerreaderTheme.secondaryText)
                                        }
                                    }

                                    let text = result.text
                                    (
                                        Text(text.before ?? "") +
                                        Text(text.highlight ?? "").bold().foregroundColor(.primary) +
                                        Text(text.after ?? "")
                                    )
                                    .font(.subheadline)
                                    .foregroundStyle(.primary)
                                    .lineLimit(3)
                                }
                                .padding(.vertical, 4)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                        if model.searchPhase == .more {
                            Button {
                                model.loadMoreSearchResults()
                            } label: {
                                Text("继续加载")
                                    .frame(maxWidth: .infinity, minHeight: 32)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.borderless)
                        }
                    }
                    .listStyle(.plain)
                    .scrollContentBackground(.hidden)
                    .onAppear {
                        if let lastSearchHit { proxy.scrollTo(lastSearchHit, anchor: .center) }
                    }
                }
            } else if model.isSearching {
                VStack(spacing: 12) {
                    ProgressView()
                    Text("正在搜索整本书…")
                        .font(.subheadline)
                        .foregroundStyle(JerreaderTheme.text)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if model.searchPhase == .empty {
                ContentUnavailableView(
                    "没有找到匹配结果",
                    systemImage: "magnifyingglass",
                    description: Text("试试更短的词或检查输入。")
                )
            } else if model.searchPhase == .unsupported || model.searchPhase == .failed {
                ContentUnavailableView(
                    "无法搜索",
                    systemImage: "magnifyingglass",
                    description: Text(model.searchErrorMessage ?? "")
                )
            } else {
                ContentUnavailableView(
                    "搜索书中内容",
                    systemImage: "text.magnifyingglass",
                    description: Text("输入词语或句子，可从结果直接跳转到原文位置。")
                )
            }
        }
        .onChange(of: query) {
            if query.trimmingCharacters(in: .whitespacesAndNewlines) != model.lastSearchQuery {
                model.search("")
            }
        }
    }

    private var searchCountText: String {
        let count = model.searchResults.count
        return switch model.searchPhase {
        case .results: "找到 \(count) 处匹配"
        case .failed: "已显示 \(count) 条 · 读取中断"
        default: "已显示 \(count) 条"
        }
    }

    @ViewBuilder
    private var bookmarksView: some View {
        if model.bookmarks.isEmpty {
            ContentUnavailableView(
                "还没有书签",
                systemImage: "bookmark",
                description: Text("回到正文后，点按顶部书签按钮即可保存当前页。")
            )
        } else {
            List {
                ForEach(model.bookmarks) { bookmark in
                    Button {
                        model.go(to: bookmark)
                        onNavigate()
                    } label: {
                        VStack(alignment: .leading, spacing: 7) {
                            HStack {
                                Text(bookmark.chapterTitle)
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(.primary)
                                    .lineLimit(1)
                                Spacer()
                                Text("\(Int((bookmark.progress * 100).rounded()))%")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(JerreaderTheme.secondaryText)
                            }
                            if let excerpt = bookmark.excerpt {
                                Text(excerpt)
                                    .font(.caption)
                                    .foregroundStyle(JerreaderTheme.secondaryText)
                                    .lineLimit(2)
                            }
                            Text(bookmark.createdAt, format: .dateTime.month().day().hour().minute())
                                .font(.caption2)
                                .foregroundStyle(JerreaderTheme.secondaryText)
                        }
                        .padding(.vertical, 4)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .swipeActions {
                        Button(role: .destructive) {
                            model.deleteBookmark(bookmark)
                        } label: {
                            Label("删除", systemImage: "trash")
                        }
                    }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
        }
    }

    @ViewBuilder
    private var annotationsView: some View {
        if model.annotations.isEmpty {
            ContentUnavailableView(
                "还没有划线或笔记",
                systemImage: "highlighter",
                description: Text("选择正文后，从译文浮窗的更多菜单添加划线或笔记。")
            )
        } else {
            List {
                ForEach(model.annotations) { annotation in
                    Button {
                        model.go(to: annotation)
                        onNavigate()
                    } label: {
                        HStack(alignment: .top, spacing: 11) {
                            Circle()
                                .fill(annotation.color.tintColor)
                                .frame(width: 9, height: 9)
                                .padding(.top, 6)

                            VStack(alignment: .leading, spacing: 7) {
                                HStack {
                                    Text(annotation.chapterTitle)
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(JerreaderTheme.secondaryText)
                                        .lineLimit(1)
                                    Spacer()
                                    Text("\(Int((annotation.progress * 100).rounded()))%")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(JerreaderTheme.secondaryText)
                                }

                                Text(annotation.selectedText)
                                    .font(.subheadline)
                                    .foregroundStyle(.primary)
                                    .lineLimit(3)

                                if !annotation.noteText.isEmpty {
                                    Label(annotation.noteText, systemImage: "note.text")
                                        .font(.caption)
                                        .foregroundStyle(JerreaderTheme.secondaryText)
                                        .lineLimit(2)
                                }
                            }
                        }
                        .padding(.vertical, 4)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .swipeActions(edge: .leading, allowsFullSwipe: false) {
                        Button {
                            editingDraft = model.annotationDraft(for: annotation)
                        } label: {
                            Label("编辑", systemImage: "pencil")
                        }
                        .tint(JerreaderTheme.accent)
                    }
                    .swipeActions {
                        Button(role: .destructive) {
                            model.deleteAnnotation(annotation)
                        } label: {
                            Label("删除", systemImage: "trash")
                        }
                    }
                    .contextMenu {
                        Button {
                            editingDraft = model.annotationDraft(for: annotation)
                        } label: {
                            Label("编辑批注", systemImage: "pencil")
                        }
                    }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
        }
    }
}

private extension ReadingAnnotationColor {
    var tintColor: Color {
        switch self {
        case .yellow: return Color(red: 0.90, green: 0.66, blue: 0.16)
        case .blue: return Color(red: 0.22, green: 0.55, blue: 0.88)
        case .mint: return Color(red: 0.20, green: 0.69, blue: 0.58)
        case .pink: return Color(red: 0.91, green: 0.43, blue: 0.52)
        case .purple: return Color(red: 0.53, green: 0.43, blue: 0.82)
        }
    }
}

private enum ReaderNavigationSection: String, CaseIterable, Identifiable {
    case contents
    case search
    case bookmarks
    case annotations

    var id: Self { self }

    var title: String {
        switch self {
        case .contents: return "目录"
        case .search: return "搜索"
        case .bookmarks: return "书签"
        case .annotations: return "批注"
        }
    }

    var systemImage: String {
        switch self {
        case .contents: return "list.bullet"
        case .search: return "magnifyingglass"
        case .bookmarks: return "bookmark"
        case .annotations: return "highlighter"
        }
    }
}

/// 整页翻译这一页？ (2.5.0) as a short sheet: what is sent, to whom and what
/// it costs, then 只翻这一页, 本次阅读一直开着 and 取消. A sheet rather than
/// an alert because the count of what is sent (约 M 字 / 共 N 段 / R 次请求)
/// only comes once the page has been read, and an alert keeps the message it
/// opened with. The buttons keep the alert's accessibility identifiers.
private struct ComicPageTranslationConfirmationSheet: View {
    let model: EPUBReaderViewModel
    @State private var height: CGFloat = 320
    /// What it said last, kept while the sheet slides away after a choice.
    @State private var lastShown: ReaderComicPageTranslationConfirmation?

    var body: some View {
        ScrollView {
            confirmationContent
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .scrollBounceBehavior(.basedOnSize)
        .jerreaderShortSheet(height: height)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("comic-page-translate-confirm")
    }

    private var confirmationContent: some View {
        let confirmation = model.comicPageTranslationConfirmation ?? lastShown
        return VStack(alignment: .leading, spacing: JerreaderSpacing.sm) {
            Text(ComicPageTranslationPolicy.title)
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("comic-page-translate-title")

            Text(confirmation?.message ?? "")
                .font(.subheadline)
                .foregroundStyle(JerreaderTheme.secondaryText)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("comic-page-translate-message")

            if let hint = confirmation?.hint {
                // Centred: the spinner has no text baseline to sit on.
                HStack(alignment: .center, spacing: JerreaderSpacing.xs) {
                    if confirmation?.isReading == true {
                        ProgressView()
                            .controlSize(.mini)
                    }
                    Text(hint)
                        .font(.footnote)
                        .foregroundStyle(JerreaderTheme.secondaryText)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("comic-page-translate-hint")
            }

            VStack(spacing: JerreaderSpacing.xs) {
                Button {
                    model.confirmComicPageTranslation(continuous: false)
                } label: {
                    Text(ComicPageTranslationPolicy.onceTitle)
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("comic-page-translate-once")

                Button {
                    model.confirmComicPageTranslation(continuous: true)
                } label: {
                    Text(ComicPageTranslationPolicy.sessionTitle)
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .accessibilityIdentifier("comic-page-translate-session")

                Button(role: .cancel) {
                    model.cancelComicPageTranslation()
                } label: {
                    Text("取消")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderless)
                .accessibilityIdentifier("comic-page-translate-cancel")
            }
            .controlSize(.large)
            .padding(.top, JerreaderSpacing.xs)
        }
        .padding(.horizontal, JerreaderSpacing.lg)
        .padding(.top, JerreaderSpacing.xl)
        .padding(.bottom, JerreaderSpacing.xs)
        .tint(JerreaderTheme.accent)
        .onChange(of: model.comicPageTranslationConfirmation, initial: true) { _, shown in
            if let shown { lastShown = shown }
        }
        // As tall as what it says, so it grows as the plan comes in.
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { measured in
            if measured > 0, abs(measured - height) > 0.5 { height = measured }
        }
    }
}

/// The reader can have the opposite appearance to the library. On iOS 26
/// a SwiftUI alert sometimes uses the window's light glass with a dark
/// reader's light text. Give the whole system alert one local appearance.
private struct ReaderSourceAlert: UIViewControllerRepresentable {
    @Environment(\.colorScheme) private var scheme
    @Binding var isPresented: Bool
    let title: String
    let message: String
    let initialText: String
    let submit: String
    let onSubmit: (String) -> Void

    func makeUIViewController(context: Context) -> Presenter { Presenter() }

    func updateUIViewController(_ controller: Presenter, context: Context) {
        controller.content = self
        controller.style = scheme == .dark ? .dark : .light
        controller.alert?.overrideUserInterfaceStyle = controller.style
    }

    static func dismantleUIViewController(_ controller: Presenter, coordinator: ()) {
        controller.content = nil
        if let alert = controller.alert, !alert.isBeingDismissed {
            alert.dismiss(animated: false)
        }
    }

    final class Presenter: UIViewController {
        var content: ReaderSourceAlert?
        weak var alert: UIAlertController?
        var style = UIUserInterfaceStyle.unspecified

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            guard let content, content.isPresented, alert == nil else { return }
            let dialog = UIAlertController(title: content.title, message: content.message, preferredStyle: .alert)
            dialog.overrideUserInterfaceStyle = style
            dialog.addTextField { field in
                field.placeholder = "原文"
                field.text = content.initialText
                field.textColor = .label
            }
            dialog.addAction(UIAlertAction(title: "取消", style: .cancel) { [weak self] _ in
                self?.finish(nil)
            })
            dialog.addAction(UIAlertAction(title: content.submit, style: .default) { [weak self, weak dialog] _ in
                self?.finish(dialog?.textFields?.first?.text ?? "")
            })
            alert = dialog
            present(dialog, animated: true)
        }

        private func finish(_ text: String?) {
            guard let content else { return }
            self.content = nil
            alert = nil
            content.isPresented = false
            if let text { content.onSubmit(text) }
        }
    }
}
