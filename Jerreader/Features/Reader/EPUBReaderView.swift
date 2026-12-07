import SwiftData
import SwiftUI
import UIKit
@preconcurrency import Translation

struct EPUBReaderScreen: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    /// With accessibility text sizes 手输 keeps its dialog (2.6.0).
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    // `@State` owns the observable model for the life of the screen.
    @State private var model: EPUBReaderViewModel
    /// What is typed in 手输 (2.2.3 §4).
    @State private var comicTypedDraft = ""
    @State private var isShowingNavigation = false
    @State private var navigationSection: ReaderNavigationSection = .contents
    @State private var isShowingSettings = false
    @State private var scrubbedProgress: Double?
    @State private var isScrubbing = false
    @State private var scrubSettleTask: Task<Void, Never>?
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
    /// The 2.0 bar with its progress rows (6 + 18 + 26 + 48), so the first
    /// layout already matches the measured height.
    @State private var bottomChromeHeight: CGFloat = 78
    /// Bumped by the bookmark button only, so the bounce and the haptic
    /// follow a tap rather than every page that happens to be bookmarked.
    @State private var bookmarkAddedCount = 0
    @State private var bookmarkRemovedCount = 0

    init(
        book: BookRecord,
        modelContext: ModelContext,
        translationSettings: TranslationSettingsStore,
        initialLocatorJSON: String? = nil,
        flashRegion: LearningRegion? = nil
    ) {
        _model = State(
            initialValue: EPUBReaderViewModel(
                book: book,
                modelContext: modelContext,
                translationSettings: translationSettings,
                initialLocatorJSON: initialLocatorJSON,
                flashRegion: flashRegion
            )
        )
    }

    var body: some View {
        ZStack {
            // Only the layout mode moves the page: showing or hiding the bars
            // in the immersive layout must never make Readium paginate again.
            readerContent
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .clipped()
                .padding(.top, reservesChromeSpace ? topChromeHeight : 0)
                .padding(.bottom, reservesChromeSpace ? bottomChromeHeight : 0)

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
                    onOpenSettings: { isShowingSettings = true }
                )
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
        // The follow-up field's keyboard must not resize the page, which
        // would make Readium paginate again; the card moves above the
        // keyboard by itself (ReaderTranslationLayer).
        .ignoresSafeArea(.keyboard)
        .background(readerBackground.ignoresSafeArea())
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
        .alert(
            "输入原文",
            isPresented: Binding(
                get: { model.isComicTypedEntryPresented },
                set: { model.isComicTypedEntryPresented = $0 }
            )
        ) {
            TextField("原文", text: $comicTypedDraft)
            Button("取消", role: .cancel) {
                comicTypedDraft = ""
            }
            Button("翻译") {
                let text = comicTypedDraft
                comicTypedDraft = ""
                model.translateComicTypedText(text)
            }
        } message: {
            Text(model.comicTypedEntryRemembers
                ? "输入的原文会记在这本书里，下次点到这里直接用。"
                : "只翻译这次输入的文字，不会记在这本书里。")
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
            ReaderNavigationSheet(model: model, initialSection: navigationSection) {
                isShowingNavigation = false
            }
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .sheet(
            isPresented: $isShowingSettings,
            // A comic page shows only translations made with the settings
            // as they are now (2.5.0).
            onDismiss: { model.comicPageTranslationSettingsMayHaveChanged() }
        ) {
            ReaderSettingsView(model: model)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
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
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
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
        }
        .sheet(isPresented: $model.isShowingContextExplanation) {
            ReaderContextExplanationSheet(model: model)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .modifier(ReaderCompanionSheets(companion: model.companion) { term in
            model.search(term)
            navigationSection = .search
            isShowingNavigation = true
        })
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
                    .foregroundStyle(.secondary)
            }
            .multilineTextAlignment(.center)
            .jerreaderPaperCard(padding: 26, radius: JerreaderRadius.hero, hasShadow: true)
            .padding(28)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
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

    /// The translation layer makes its own entrance (`jerreaderReveal` in
    /// ReaderTranslationOverlay), so only its removal is a transition.
    private var translationLayerTransition: AnyTransition {
        .asymmetric(
            insertion: .identity,
            removal: reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.98))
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
                    height: max(geometry.safeAreaInsets.top + edge, 12),
                    identifier: "reader-reveal-top"
                )
                Spacer(minLength: 0)
                immersiveRevealZone(
                    height: max(geometry.safeAreaInsets.bottom + edge, 12),
                    identifier: "reader-reveal-bottom"
                )
            }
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

    /// Close, the book and chapter, then 目录, 书签, AI and Aa. 44pt tall: the
    /// title block is capped at xxxLarge so the bar does not crowd the page.
    private var topChromeBar: some View {
        HStack(spacing: 0) {
            chromeButton(systemImage: "xmark") {
                model.flushProgress()
                dismiss()
            }
            .accessibilityLabel("关闭阅读器")

            VStack(alignment: .leading, spacing: 1) {
                Text(model.book.title)
                    .font(.headline)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                Text(model.chapterTitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
            .padding(.leading, 4)

            Spacer(minLength: 4)

            chromeButton(systemImage: "list.bullet") {
                navigationSection = model.isComicBook ? .bookmarks : .contents
                isShowingNavigation = true
            }
            .accessibilityLabel(model.isComicBook ? "书签列表" : "目录与阅读导航")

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
                    } else {
                        bookmarkRemovedCount += 1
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

            if model.isComicBook {
                // Only once the comic is open (as on Android): before that
                // there is no page to read.
                if model.comicController != nil {
                    comicPageTranslateButton
                }
            } else {
                ReaderCompanionChromeButton(companion: model.companion, ringColor: readerBackground) {
                    model.noteChromeInteraction()
                    model.presentReadingCompanion()
                }
            }

            chromeButton(systemImage: "textformat") {
                isShowingSettings = true
            }
            .accessibilityLabel("阅读设置")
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

    /// Three rows: the chapter and the percentage, the progress slider, then
    /// the page buttons around the filled 轻点翻译 circle.
    private var bottomChromeBar: some View {
        VStack(spacing: 0) {
            if showsReadingProgress {
                // One compact row, as in 1.7.0: the bars stay small so the page
                // keeps its height. While dragging, the chapter the thumb is
                // over matters far more than the raw percentage, so it takes
                // the accent colour.
                HStack(spacing: 10) {
                    Text(scrubbedProgress == nil ? currentChapterLabel : scrubTargetLabel)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(
                            scrubbedProgress == nil ? .secondary : JerreaderTheme.accent
                        )
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .frame(maxWidth: 104, alignment: .leading)
                        .animation(nil, value: scrubbedProgress)

                    ReaderProgressSlider(
                        value: readerProgressBinding,
                        accessibilityLabelText: "快速调整阅读进度",
                        accessibilityValueText: scrubbedProgress == nil
                            ? "\(currentChapterLabel)，\(progressLabel)"
                            : "\(scrubTargetLabel)，\(progressLabel)",
                        // A right-to-left comic reads on leftwards, as its
                        // 下一页 arrow below points (2.2.0).
                        isMirrored: model.isComicBook && model.comicReadingDirection == .rightToLeft,
                        onEditingChanged: { isEditing in
                            handleProgressEditing(isEditing)
                        }
                    )
                    .onChange(of: model.progress) {
                        releaseScrubbedProgress()
                    }

                    Text(progressLabel)
                        .font(.caption.monospacedDigit().weight(.semibold))
                        .foregroundStyle(.secondary)
                        .contentTransition(.numericText())
                        .frame(minWidth: 34, alignment: .trailing)
                }
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .padding(.horizontal, 6)
                .frame(minHeight: 32)

                // 本章还剩约 N 分钟 (2.1.0 §9, EPUB only): a caption under the
                // progress row that takes no room while there is no estimate.
                if let estimate = model.chapterTimeEstimate {
                    Text(estimate)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.tail)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                        .padding(.horizontal, 6)
                        .padding(.bottom, 2)
                        .accessibilityIdentifier("chapter-time-estimate")
                }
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
                } else if model.isComicBook, model.comicPageTranslation.hasTranslation {
                    comicOriginalTranslationSwitch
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
            Image(systemName: "exclamationmark.book.closed.fill")
                .font(.system(size: 30, weight: .medium))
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
                .foregroundStyle(.secondary)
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
            set: { scrubbedProgress = min(max($0, 0), 1) }
        )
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
            return
        }
        guard let target = scrubbedProgress else { return }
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
        switch model.theme {
        case .light: return .white
        case .sepia: return Color(red: 0.98, green: 0.96, blue: 0.91)
        case .coolGray: return Color(red: 0.93, green: 0.96, blue: 0.98)
        case .dark: return .black
        }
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
                    .background(JerreaderTheme.paper, in: Circle())
                    .overlay {
                        Circle()
                            .strokeBorder(JerreaderTheme.accent.opacity(0.28), lineWidth: 1)
                    }
                    .jerreaderElevation(.card, cornerRadius: 22)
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
            .background(JerreaderTheme.paper, in: Capsule())
            .overlay {
                Capsule()
                    .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
            }
            .jerreaderElevation(.raised, cornerRadius: 21)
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
            .background(JerreaderTheme.paper, in: Capsule())
            .overlay {
                Capsule()
                    .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
            }
            .jerreaderElevation(.raised, cornerRadius: 21)

            Spacer()
        }
        .padding(.top, noticeTopClearance)
        .safeAreaPadding(.top, 8)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("comic-reading-bar")
    }

    // MARK: 整页翻译 (2.5.0)

    /// 整页翻译 on a comic's top bar, where books have the AI companion;
    /// filled while 本次阅读一直开着, when a tap turns that off at once.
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
                        .padding(.horizontal, 12)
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
            .frame(maxWidth: .infinity, minHeight: ReaderChromeMetrics.hitSize)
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
            .background(JerreaderTheme.paper, in: Capsule())
            .overlay {
                Capsule()
                    .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
            }
            .jerreaderElevation(.raised, cornerRadius: 21)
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
            .background(JerreaderTheme.paper, in: Capsule())
            .overlay {
                Capsule()
                    .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
            }
            .jerreaderElevation(.raised, cornerRadius: 21)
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
            .background(JerreaderTheme.paper, in: Capsule())
            .overlay {
                Capsule()
                    .strokeBorder(JerreaderTheme.line, lineWidth: 0.75)
            }
            .jerreaderElevation(.raised, cornerRadius: 21)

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
    let model: EPUBReaderViewModel
    /// The bars' measured heights, which the card keeps clear of while they show.
    let topChromeHeight: CGFloat
    let bottomChromeHeight: CGFloat
    let onOpenSettings: () -> Void
    @ObservedObject private var settings: TranslationSettingsStore
    @State private var cardHeight: CGFloat = 108
    @State private var manualPosition: CGPoint?
    @State private var isSelectionMoving = false
    @State private var latestSelectionMovementAt = Date.distantPast
    @State private var selectionSettleTask: Task<Void, Never>?
    @GestureState private var dragState = TranslationOverlayDragState.inactive
    /// Where the keyboard is on screen while it shows, for the follow-up field.
    @State private var keyboardFrame: CGRect?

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

    var body: some View {
        GeometryReader { geometry in
            let proposedCardWidth = preferredCardWidth(in: geometry)
            let overlayLayout = layout(
                in: geometry,
                cardWidth: proposedCardWidth
            )
            let cardWidth = overlayLayout.cardWidth
            // While a follow-up is being typed the card sits just above the
            // keyboard and may cover the text for that time (2.1.0 §5); once
            // the keyboard goes, it keeps clear of the selection again.
            let keyboardTop = composingKeyboardTop(in: geometry)
            let maximumCardHeight = keyboardTop.map {
                composingMaximumCardHeight(above: $0, in: geometry)
            } ?? overlayLayout.maximumCardHeight
            // Position against the card's measured height. The expanded
            // policy only raises the *maximum* available to long translations;
            // it must never force a short result to fill that viewport.
            let positioningCardHeight = min(
                max(cardHeight, 108),
                maximumCardHeight
            )
            let automaticPosition = keyboardTop.map {
                CGPoint(x: geometry.size.width / 2, y: $0 - 12 - positioningCardHeight / 2)
            } ?? overlayLayout.position
            let basePosition = keyboardTop == nil
                ? manualPosition ?? automaticPosition
                : automaticPosition
            let targetPosition = clamp(
                CGPoint(
                    x: basePosition.x + dragState.translation.width,
                    y: basePosition.y + dragState.translation.height
                ),
                in: geometry,
                cardWidth: cardWidth,
                cardHeight: positioningCardHeight,
                keyboardTop: keyboardTop
            )
            ZStack {
            // 原文修订 with the keyboard up (2.6.0): a tap on the page only
            // puts the keyboard away; the card keeps what was typed (HIG,
            // popovers). Once it is down, taps reach the page again.
            if model.isRevisingComicSource, keyboardTop != nil {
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
            ReaderTranslationOverlay(
                model: model,
                maximumCardHeight: maximumCardHeight,
                usesCompactHeader: cardWidth < ReaderCardHeaderMetrics.sourceToggleLeastCardWidth,
                isDragging: dragState.isActive || isSelectionMoving,
                onOpenSettings: onOpenSettings,
                handleGesture: dragGesture(
                    from: basePosition,
                    in: geometry,
                    cardWidth: cardWidth,
                    cardHeight: positioningCardHeight
                ),
                // 2.6.0: the card comes from the text it is about — rising
                // when it sits above it, dropping when it sits below.
                revealOffset: localSelectionFrame(in: geometry).map {
                    targetPosition.y < $0.midY ? 12 : -12
                } ?? 12
            )
            .frame(width: cardWidth)
            // `position` otherwise proposes the whole viewport height to the
            // card. Hugging the ideal height keeps short status/error text
            // compact instead of turning every result into a large panel.
            .fixedSize(horizontal: false, vertical: true)
            .background {
                GeometryReader { cardGeometry in
                    Color.clear.preference(
                        key: TranslationCardHeightKey.self,
                        value: cardGeometry.size.height
                    )
#if DEBUG
                    .preference(key: TranslationCardFrameKey.self,
                                value: cardGeometry.frame(in: .global))
#endif
                }
            }
            .position(targetPosition)
            // While the native selection handles are moving, make the card
            // almost transparent and non-interactive so it cannot trap a
            // handle underneath itself. It returns after the frame settles.
            .opacity(isSelectionMoving ? 0.16 : 1)
            .scaleEffect(isSelectionMoving ? 0.97 : 1)
            .allowsHitTesting(!isSelectionMoving)
            .animation(
                reduceMotion || dragState.isActive || isSelectionMoving || manualPosition != nil
                    ? nil
                    : .spring(response: 0.22, dampingFraction: 0.9),
                value: automaticPosition
            )
            .animation(
                reduceMotion ? nil : .easeOut(duration: 0.12),
                value: isSelectionMoving
            )
            .transaction { transaction in
                if dragState.isActive || isSelectionMoving {
                    transaction.disablesAnimations = true
                    transaction.animation = nil
                }
            }
            }
        }
        .onPreferenceChange(TranslationCardHeightKey.self) { height in
            // SwiftUI delivers preference callbacks from a Sendable closure
            // under Swift 6. Hop explicitly to the main actor before touching
            // view state; the tolerance prevents measurement feedback loops.
            Task { @MainActor in
                guard height > 0,
                      height.isFinite,
                      abs(height - cardHeight) > 0.5
                else { return }
                cardHeight = height
            }
        }
#if DEBUG
        .onPreferenceChange(TranslationCardFrameKey.self) { frame in
            guard !frame.isNull, !frame.isEmpty else { return }
            Task { @MainActor in
                model.installTranslationUITestCard(frameInWindow: frame)
            }
        }
#endif
        .onChange(of: model.translationAnchorFrame) {
            manualPosition = nil
            beginSelectionAdjustment()
        }
        .onChange(of: model.presentedTranslationRequest?.id) {
            manualPosition = nil
        }
        .onChange(of: settings.displayMode) {
            manualPosition = nil
            isSelectionMoving = false
            selectionSettleTask?.cancel()
            selectionSettleTask = nil
        }
        // The screen ignores the keyboard's safe area so the page never
        // re-paginates; the card follows the keyboard from its frame instead.
        .onReceive(
            NotificationCenter.default.publisher(for: UIResponder.keyboardWillChangeFrameNotification)
        ) { notification in
            keyboardFrame = notification.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? CGRect
        }
        .onReceive(
            NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)
        ) { _ in
            keyboardFrame = nil
        }
        .onChange(of: model.cardAI.isComposing) { _, isComposing in
            // Back from typing, the card keeps clear of the selection again.
            if !isComposing { manualPosition = nil }
        }
        .onChange(of: model.isRevisingComicSource) { _, isRevising in
            // The same after 原文修订 (2.6.0).
            if !isRevising { manualPosition = nil }
        }
        .onDisappear {
            selectionSettleTask?.cancel()
            selectionSettleTask = nil
        }
    }

    /// The keyboard's top edge in this layer while a follow-up or a comic's
    /// 原文修订 (2.6.0) is being typed; nil while neither is, or the
    /// keyboard is away.
    private func composingKeyboardTop(in geometry: GeometryProxy) -> CGFloat? {
        guard model.cardAI.isComposing || model.isRevisingComicSource,
              let keyboardFrame,
              !keyboardFrame.isNull,
              !keyboardFrame.isEmpty
        else { return nil }
        let top = keyboardFrame.minY - geometry.frame(in: .global).minY
        guard top.isFinite, top < geometry.size.height - 1 else { return nil }
        // A hardware keyboard leaves only its small bar: then the bottom bar
        // still limits the card. Leave room for the card's smallest height.
        let line = min(top, geometry.size.height - bottomInset(in: geometry) + 12)
        return max(line, topInset(in: geometry) + 120)
    }

    /// The room between the top bar and the keyboard, up to the card's usual
    /// limit, while a follow-up is being typed.
    private func composingMaximumCardHeight(
        above keyboardTop: CGFloat,
        in geometry: GeometryProxy
    ) -> CGFloat {
        let room = keyboardTop - 12 - topInset(in: geometry)
        return max(min(preferredMaximumCardHeight(in: geometry), room), 108)
    }

    /// The same for every card since 2.2.3: a comic's card no longer
    /// carries its reading and buttons above the translation.
    private func minimumOverlayCardHeight(in geometry: GeometryProxy) -> CGFloat {
        108
    }

    private func layout(
        in geometry: GeometryProxy,
        cardWidth: CGFloat
    ) -> ReaderTranslationOverlayPlacement.Layout {
        let usesVerticalSideAvoidance = usesVerticalSideAvoidance(in: geometry)
        let allowsHorizontalAvoidance = usesVerticalSideAvoidance
            || prefersExpandedMaximumHeight
        let preferredMaximumHeight = preferredMaximumCardHeight(in: geometry)
        let minCardHeight = minimumOverlayCardHeight(in: geometry)
        let proposedCardHeight = min(
            max(cardHeight, minCardHeight),
            preferredMaximumHeight
        )
        return ReaderTranslationOverlayPlacement.layout(
            selectionFrame: localSelectionFrame(in: geometry),
            horizontalAvoidanceFrame: usesVerticalSideAvoidance
                ? localFocusFrame(in: geometry)
                : nil,
            viewportSize: geometry.size,
            cardSize: CGSize(width: cardWidth, height: proposedCardHeight),
            topInset: topInset(in: geometry),
            bottomInset: bottomInset(in: geometry),
            horizontalInset: horizontalInset(in: geometry),
            gap: ReaderTranslationLayoutPolicy.selectionGap(
                isParagraph: isQuickParagraphTranslation,
                usesVerticalSideAvoidance: usesVerticalSideAvoidance
            ),
            minimumCardHeight: minCardHeight,
            preferredMaximumCardHeight: preferredMaximumHeight,
            prefersTop: settings.displayMode == .topBanner
                && !usesVerticalSideAvoidance,
            prefersHorizontalAvoidance: allowsHorizontalAvoidance,
            minimumHorizontalCardWidth: usesVerticalSideAvoidance ? 144 : 220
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

    /// As Android's card (2.2.3): as wide as the screen allows, up to 320pt,
    /// whatever the phase or the translation's length; beside a vertical
    /// column at most 220 (320 on a wide screen), and the placement may
    /// narrow it further.
    private func preferredCardWidth(in geometry: GeometryProxy) -> CGFloat {
        let width = min(max(geometry.size.width - 32, 1), 320)
        guard usesVerticalSideAvoidance(in: geometry) else { return width }
        return min(width, geometry.size.width >= 700 ? 320 : 220)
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

    private var prefersExpandedMaximumHeight: Bool {
        guard case let .success(request, result, _) = model.translationState else {
            return false
        }
        return ReaderTranslationViewportPolicy.prefersExpandedMaximumHeight(
            sourceCharacterCount: request.sourceText.count,
            translatedCharacterCount: result.translatedText.count,
            isParagraph: isQuickParagraphTranslation
        )
    }

    private func preferredMaximumCardHeight(
        in geometry: GeometryProxy
    ) -> CGFloat {
        // What 让 AI 看图 brought back on a comic's card may take half the
        // height outside the safe areas; the placement still keeps the card
        // off the selection and shrinks it to the larger side when half does
        // not fit. (AI answers no longer open on the card since 2.5.0.)
        // 修订 in the 原文 section the same (2.6.0): the picture strip, the
        // field and 重新翻译 above the keyboard.
        guard model.isRevisingComicSource
                || (model.isComicBook && model.currentComicVision != nil)
        else {
            return standardMaximumCardHeight(in: geometry)
        }
        let available = geometry.size.height
            - geometry.safeAreaInsets.top
            - geometry.safeAreaInsets.bottom
        return max(available / 2, standardMaximumCardHeight(in: geometry))
    }

    private func standardMaximumCardHeight(
        in geometry: GeometryProxy
    ) -> CGFloat {
        if prefersExpandedMaximumHeight {
            return min(
                max(geometry.size.height * 0.38, 260),
                geometry.size.width >= 700 ? 360 : 300
            )
        }
        return min(
            max(geometry.size.height * 0.30, 166),
            geometry.size.width >= 700 ? 286 : 246
        )
    }

    private func horizontalInset(in geometry: GeometryProxy) -> CGFloat {
        usesVerticalSideAvoidance(in: geometry) ? 12 : 16
    }

    private func dragGesture(
        from basePosition: CGPoint,
        in geometry: GeometryProxy,
        cardWidth: CGFloat,
        cardHeight: CGFloat
    ) -> some Gesture {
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
                let proposed = CGPoint(
                    x: basePosition.x + value.translation.width,
                    y: basePosition.y + value.translation.height
                )
                var transaction = Transaction(animation: nil)
                transaction.disablesAnimations = true
                withTransaction(transaction) {
                    manualPosition = clamp(
                        proposed,
                        in: geometry,
                        cardWidth: cardWidth,
                        cardHeight: cardHeight
                    )
                }
            }
    }

    private func clamp(
        _ position: CGPoint,
        in geometry: GeometryProxy,
        cardWidth: CGFloat,
        cardHeight: CGFloat,
        keyboardTop: CGFloat? = nil
    ) -> CGPoint {
        ReaderTranslationOverlayPlacement.clampedPosition(
            position,
            viewportSize: geometry.size,
            cardSize: CGSize(width: cardWidth, height: cardHeight),
            topInset: topInset(in: geometry),
            bottomInset: keyboardTop.map { geometry.size.height - $0 + 12 }
                ?? bottomInset(in: geometry),
            horizontalInset: horizontalInset(in: geometry)
        )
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

private struct TranslationCardHeightKey: PreferenceKey {
    static let defaultValue: CGFloat = 0

    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        let next = nextValue()
        if next.isFinite, next > 0 { value = next }
    }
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

private struct TranslationTextHeightKey: PreferenceKey {
    static let defaultValue: CGFloat = 54

    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

/// The card's translation, 17pt with 5pt between lines (2.6.0: unchanged).
/// While a model streams it a 6pt accent dot follows the last character,
/// its opacity going 0.35 ↔ 1 every 0.9s (steady with Reduce Motion); the
/// finished translation is the plain text, so it lays out exactly as it
/// did in 2.5.0. One view either way, so the text never cross-fades with
/// itself when the stream completes.
private struct ReaderCardTranslationText: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let text: String
    let isStreaming: Bool

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !isStreaming || reduceMotion)) { context in
            line(dotOpacity: reduceMotion ? 1 : Self.dotOpacity(at: context.date))
                .font(.body)
                .lineSpacing(5)
                .textSelection(.enabled)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func line(dotOpacity: Double) -> Text {
        guard isStreaming else { return Text(text) }
        return Text(text)
            + Text(verbatim: "\u{2009}")
            + Text(Image(systemName: "circle.fill"))
                .font(.system(size: 6))
                .foregroundStyle(JerreaderTheme.accent.opacity(dotOpacity))
    }

    /// 0.35 → 1 → 0.35, 0.9s each way, eased in and out.
    private static func dotOpacity(at date: Date) -> Double {
        let cycle = date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1.8) / 0.9
        let progress = cycle <= 1 ? cycle : 2 - cycle
        let eased = progress * progress * (3 - 2 * progress)
        return 0.35 + 0.65 * eased
    }
}

/// The translate card's header widths (2.6.1).
enum ReaderCardHeaderMetrics {
    /// The narrowest card whose header holds 原文, once a book's card got it
    /// too: the grabber clears the widest capsule (60) by 4 and the caption
    /// keeps 60. Narrower — the side card beside a vertical column, 144 to
    /// 220 — 原文 is first in 更多 and 修订 types in the dialog. Android
    /// `TranslationCardHeaderMetrics.sourceToggleLeastCardWidth` is the same.
    static let sourceToggleLeastCardWidth: CGFloat = 256
}

private struct ReaderTranslationOverlay<HandleGesture: Gesture>: View {
    @AppStorage(ReaderInterfaceDefaults.japaneseFuriganaKey)
    private var japaneseFuriganaEnabled = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let model: EPUBReaderViewModel
    let maximumCardHeight: CGFloat
    /// The card is narrower than `sourceToggleLeastCardWidth` (2.6.1): the
    /// side card beside a vertical column, 144–220. Its header has no room
    /// for 原文, which is first in 更多 instead, and 修订 types in the dialog.
    let usesCompactHeader: Bool
    let isDragging: Bool
    let onOpenSettings: () -> Void
    let handleGesture: HandleGesture
    /// Where the card rises from as it appears: +12 below it when it sits
    /// above the text, −12 when below (2.6.0).
    let revealOffset: CGFloat
    @State private var translatedContentHeight: CGFloat = 54
    /// 原文修订 in the system dialog (2.6.0 §5.3: accessibility text sizes,
    /// or no room above the keyboard). The dialog and its draft live on the
    /// card, so a translation arriving does not close them.
    @State private var isShowingSourceDialog = false
    @State private var sourceDialogDraft = ""
    @State private var sourceDialogNote = ""
    @State private var sourceDialogDraftKey: String?
    @State private var enlargedComicImage: ReaderComicBlockImage?
    /// The word 上次见 opened (2.7.0): its lookup key.
    @State private var previousEncounterWord: String?

    /// The header (更多, the caption, 关闭), reserved above the scrolling text.
    private static var headerHeight: CGFloat { 44 }

    // 2.2.3: the card shows only the translation, under a header with 更多 on
    // the left and 关闭 on the right. 2.5.0 puts a caption between them (the
    // direction, who translated, a word's lookup count, a comic's reading),
    // moves the grabber to the top of the header and cuts 更多 down to the
    // actions; AI answers open in the explanation page, not on the card.
    // Android's card is the same (shared/.../ui/TranslationCard.kt).
    //
    // 2.6.0 (DESIGN_2.0 §9.8): the same size, in two layers — the header is
    // a 签条 washed with the theme's accent (vermilion after a failure),
    // over paper that is raisedPaper in dark mode. A comic card adds 原文
    // beside 关闭: it opens the reading under the translation, with 注音
    // and 修订 (原文修订 in the card).
    var body: some View {
        let shape = RoundedRectangle(cornerRadius: JerreaderRadius.card, style: .continuous)
        let dark = colorScheme == .dark
        VStack(spacing: 0) {
            overlayHeader

            translationBody
        }
        .frame(minHeight: 88, alignment: .top)
        .background(cardPaper, in: shape)
        .clipShape(shape)
        .overlay {
            // Dark: a white 8% edge instead of the shadow (§4).
            shape
                .strokeBorder(
                    dark ? Color.white.opacity(0.08) : JerreaderTheme.line,
                    lineWidth: dark ? 1 : 0.75
                )
                .allowsHitTesting(false)
        }
        // e3 on light paper; none on dark paper or while the card moves.
        .shadow(
            color: showsShadow
                ? JerreaderTheme.shadowTint.opacity(JerreaderElevation.floating.opacity)
                : .clear,
            radius: showsShadow ? JerreaderElevation.floating.radius : 0,
            y: showsShadow ? JerreaderElevation.floating.y : 0
        )
        .animation(
            reduceMotion || isDragging ? nil : JerreaderMotion.stateChange,
            value: translationPhaseIdentity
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
        .onChange(of: model.translationState.request?.id) {
            guard !model.isComicBook else { return }
            translatedContentHeight = 54
        }
        // How long the translation took, in the log (2.2.3 §4).
        .onChange(of: translationPhaseIdentity, initial: true) {
            model.noteTranslationPhase()
        }
        // 原文修订 that cannot be typed in the card goes to the dialog.
        .onChange(of: needsSourceDialog, initial: true) { _, needs in
            if needs { moveSourceRevisionToDialog() }
        }
        .alert("原文修订", isPresented: $isShowingSourceDialog) {
            TextField("原文", text: $sourceDialogDraft)
            Button("取消", role: .cancel) {}
            Button("重新翻译") {
                let source = model.cardSourceText ?? ""
                guard ReaderComicSourceRevision.canCommit(sourceDialogDraft, original: source) else { return }
                if let key = sourceDialogDraftKey {
                    model.forgetComicSourceDraft(key)
                }
                model.reviseComicSource(sourceDialogDraft.trimmingCharacters(in: .whitespacesAndNewlines))
            }
        } message: {
            Text(sourceDialogNote)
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
        .jerreaderReveal(order: 0, offset: revealOffset)
        .accessibilityElement(children: .contain)
    }

    private var showsShadow: Bool {
        colorScheme != .dark && !isDragging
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
                onToggleFurigana: { model.toggleComicSourceFurigana() },
                onRevise: { beginSourceRevision() },
                onCancelRevision: { model.cancelComicSourceRevision() }
            ) {
                if let revision {
                    sourceEditor(revision)
                }
            }
            .id(Self.sourceSectionID)
            .transition(.opacity)
        }
    }

    /// The scroll position of the 原文 section.
    private static var sourceSectionID: String { "comic-source-section" }

    /// 原文 beside 关闭 on a comic's card (2.6.0), and on a book's (2.6.1):
    /// opens and closes the 原文 section; ⌄ while closed, ⌃ while open. A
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
                .foregroundStyle(isOpen ? JerreaderTheme.accent : Color.secondary)
                .padding(.horizontal, 9)
                .frame(height: 28)
                .background(
                    isOpen ? JerreaderTheme.accentFill : Color.primary.opacity(0.06),
                    in: Capsule()
                )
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

    /// 更多 on the left and 关闭 on the right over a drag zone that fills the
    /// header, with the caption between them (2.5.0); a 36×5 grabber at the
    /// top centre shows the card can be moved. The buttons sit on top of the
    /// drag zone and the caption lets touches through to it, so the hit
    /// targets cannot overlap whatever the card's width (the side card can be
    /// 144pt wide). The header keeps its 44pt: the caption is one line.
    ///
    /// 2.6.0 (DESIGN_2.0 §9.8): the header is the card's 签条, washed with
    /// `bandTone` over the paper; its words stop growing at xLarge so they
    /// stay clear of the grabber. A comic card's caption says the same as a
    /// book card's (no reading); 原文 sits before 关闭.
    private var overlayHeader: some View {
        let tone = bandTone
        return ZStack {
            tone.color(dark: colorScheme == .dark)
                .allowsHitTesting(false)
                .accessibilityHidden(true)

            dragHandle

            HStack(spacing: 0) {
                translationActionsMenu
                cardCaption
                    .padding(.horizontal, 4)
                    .frame(maxWidth: .infinity)
                    // A caption that cannot shrink any further is cut at
                    // the buttons, never drawn under them.
                    .clipped()
                sourceToggle
                closeButton
            }
            .padding(.horizontal, 2)
        }
        .frame(height: Self.headerHeight)
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
        .animation(
            reduceMotion ? JerreaderMotion.reduced : JerreaderMotion.stateChange,
            value: tone
        )
        .overlay(alignment: .top) {
            Capsule(style: .continuous)
                .fill(Color.primary.opacity(colorScheme == .dark ? 0.4 : 0.2))
                .frame(width: 36, height: 5)
                .padding(.top, 6)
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

    /// One part of the caption; a lower `priority` is cut first.
    private struct CaptionPart {
        /// The direction in the accent (DESIGN_2.0 §9.8), 翻译未完成 after
        /// a failure, the rest in the secondary colour.
        enum Style {
            case direction
            case failure
            case secondary
        }

        let text: String
        /// 日→中: shown instead of `text` when the card is too narrow for it.
        var shortText: String? = nil
        let spoken: String
        let priority: Double
        var style: Style = .secondary
    }

    /// The caption's line, as Android's `TranslationCardCaption`: the most
    /// important part is measured first and gets the room it needs, each
    /// next one what is left, ending in "…"; a part left less than
    /// `leastWidth` is left out instead of showing as a lone " · ". The
    /// direction takes its short form when even it does not fit. Subviews:
    /// one text per part, then one short text per index in `shortened`;
    /// the ones not shown are placed out of sight (the caller clips).
    private struct CardCaptionLayout: Layout {
        let priorities: [Double]
        let shortened: [Int]
        /// Room for the separator rule and about two characters of the 12pt caption.
        /// (Computed: the card view is generic, which allows no stored
        /// static properties in the types nested in it.)
        static var leastWidth: CGFloat { 36 }

        private struct Choice {
            let subview: Int
            let size: CGSize
        }

        private func choices(width: CGFloat, subviews: Subviews) -> [Int: Choice] {
            var remaining = width
            var chosen: [Int: Choice] = [:]
            let order = priorities.indices.sorted { left, right in
                priorities[left] != priorities[right]
                    ? priorities[left] > priorities[right]
                    : left < right
            }
            for part in order where part < subviews.count {
                guard remaining >= Self.leastWidth || chosen.isEmpty else { continue }
                var subview = part
                if let shortAt = shortened.firstIndex(of: part),
                   priorities.count + shortAt < subviews.count,
                   subviews[part].sizeThatFits(.unspecified).width > remaining
                {
                    subview = priorities.count + shortAt
                }
                let size = subviews[subview].sizeThatFits(
                    ProposedViewSize(width: max(remaining, 0), height: nil)
                )
                chosen[part] = Choice(subview: subview, size: size)
                remaining -= size.width
            }
            return chosen
        }

        func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
            let chosen = choices(width: proposal.width ?? .infinity, subviews: subviews)
            return CGSize(
                width: chosen.values.reduce(0) { $0 + $1.size.width },
                height: chosen.values.map(\.size.height).max() ?? 0
            )
        }

        func placeSubviews(
            in bounds: CGRect,
            proposal: ProposedViewSize,
            subviews: Subviews,
            cache: inout ()
        ) {
            let chosen = choices(width: bounds.width, subviews: subviews)
            var shown = Set<Int>()
            var x = bounds.minX
            for part in priorities.indices {
                guard let choice = chosen[part] else { continue }
                subviews[choice.subview].place(
                    at: CGPoint(x: x, y: bounds.midY),
                    anchor: .leading,
                    proposal: ProposedViewSize(choice.size)
                )
                shown.insert(choice.subview)
                x += choice.size.width
            }
            for index in subviews.indices where !shown.contains(index) {
                subviews[index].place(
                    at: CGPoint(x: bounds.minX - 10_000, y: bounds.midY),
                    anchor: .leading,
                    proposal: .zero
                )
            }
        }
    }

    /// What the card is about, in one caption line between 更多 and 关闭
    /// (2.5.0; the first lines of 更多 before): the direction (翻译未完成
    /// after a failure, 拟声词｜词典 on a sound effect, 输入原文 for 手输),
    /// who translated, and a word's 第 N 次查. It never wraps and never makes
    /// the card taller: a narrow card cuts who translated first, then the
    /// count. Android's caption is the same
    /// (shared/.../ui/TranslationCard.kt).
    private var captionParts: [CaptionPart] {
        var parts: [CaptionPart] = []
        // 手输 before anything is translated: the card is only the editor.
        if model.translationState == .idle,
           model.comicSourceRevision?.kind == .typedEntry
        {
            return [CaptionPart(text: "输入原文", spoken: "输入原文", priority: 3, style: .direction)]
        }
        if model.isComicSoundCard {
            // The 拟声词 tag is in the 原文 section; the caption says what the card is.
            return [
                CaptionPart(text: "拟声词", spoken: "拟声词", priority: 3, style: .direction),
                CaptionPart(text: "词典", spoken: "词典", priority: 1),
            ]
        }
        if let direction = eyebrowText {
            parts.append(
                CaptionPart(
                    text: direction,
                    shortText: shortEyebrowText,
                    spoken: spokenEyebrowText ?? direction,
                    priority: 3,
                    style: isFailure ? .failure : .direction
                )
            )
        }
        // A comic's reading is not in the caption since 2.6.0: 原文 beside
        // 关闭 opens it under the translation.
        if !model.isComicSoundCard,
           let name = model.translationAnswerSource?.modelName
               .trimmingCharacters(in: .whitespacesAndNewlines),
           !name.isEmpty
        {
            parts.append(CaptionPart(text: name, spoken: "来源：\(name)", priority: 0))
        }
        if let count = model.currentLookupHint
            .flatMap({ $0.components(separatedBy: " · ").first })?
            .trimmingCharacters(in: .whitespacesAndNewlines),
           !count.isEmpty
        {
            parts.append(CaptionPart(text: count, spoken: count, priority: 2))
        }
        return parts
    }

    @ViewBuilder
    private var cardCaption: some View {
        let parts = captionParts
        if parts.isEmpty {
            Color.clear
                .frame(height: 1)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        } else {
            // Each part, then the short forms (the direction's 日→中) of the
            // parts that have one; CardCaptionLayout shows one of the two.
            let shortened = parts.indices.filter { parts[$0].shortText != nil }
            CardCaptionLayout(
                priorities: parts.map(\.priority),
                shortened: shortened
            ) {
                ForEach(Array(parts.enumerated()), id: \.offset) { index, part in
                    captionPartView(part.text, style: part.style, separated: index > 0)
                }
                ForEach(shortened, id: \.self) { index in
                    captionPartView(parts[index].shortText ?? "", style: parts[index].style, separated: index > 0)
                }
            }
            .clipped()
            .allowsHitTesting(false)
            // The parts left out are parked out of sight, and an element
            // made of the texts would span them too: VoiceOver gets one
            // element with the caption's own frame, which reads every part.
            .accessibilityHidden(true)
            .overlay {
                Color.clear
                    .allowsHitTesting(false)
                    .accessibilityElement()
                    .accessibilityLabel(parts.map(\.spoken).joined(separator: "，"))
                    .accessibilityIdentifier("translation-card-caption")
            }
        }
    }

    /// One part of the caption (2.6.0): 12pt, the direction semibold in the
    /// accent (翻译未完成 in the primary colour behind a vermilion mark), the
    /// rest regular in the secondary colour; after the first, a 0.5×10
    /// rule with 6pt either side stands for the old " · ".
    private func captionPartView(_ text: String, style: CaptionPart.Style, separated: Bool) -> some View {
        HStack(spacing: 0) {
            if separated {
                Rectangle()
                    .fill(Color.primary.opacity(0.15))
                    .frame(width: 0.5, height: 10)
                    .padding(.horizontal, 6)
            }
            switch style {
            case .direction:
                Text(text)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(JerreaderTheme.accent)
            case .failure:
                HStack(spacing: 3) {
                    Image(systemName: "exclamationmark.circle.fill")
                        .font(.caption)
                        .foregroundStyle(JerreaderTheme.vermilion)
                    Text(text)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.primary)
                }
            case .secondary:
                Text(text)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .lineLimit(1)
        .truncationMode(.tail)
    }

    private var dragHandle: some View {
        Color.clear
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(handleGesture)
            .accessibilityElement()
            .accessibilityLabel("移动翻译浮窗")
            .accessibilityHint("拖动到屏幕中的其他位置")
    }

    private var closeButton: some View {
        Button {
            model.dismissTranslation()
        } label: {
            JerreaderSymbol(name: "xmark", size: 15)
        }
        .buttonStyle(ReaderCardIconButtonStyle(circle: 28))
        .accessibilityLabel("关闭翻译")
    }

    /// What can be done with the card, in groups (2.5.0: at most eight
    /// entries on a book's card, down from seventeen): a comic's own group;
    /// 收藏译文, 复制译文, 朗读; AI 解读, 划线与笔记, 加入生词本 and, for a
    /// sentence a page edge cut, 扩展跨页句段; 日语注音, after a failure the
    /// other source languages and 翻译设置, then 重新翻译. What the card is
    /// about is its caption instead. Android's menu has the same groups,
    /// entries and words.
    private var translationActionsMenu: some View {
        Menu {
            // 2.6.1: a card too narrow for 原文 in the header has it here.
            if usesCompactHeader, offersSourceSection, model.cardSourceText != nil {
                Section {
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
            }

            if let source = model.comicCardSourceText {
                comicMenuSection(source: source)
            }

            Section {
                if case let .success(_, result, _) = model.translationState {
                    if !model.isComicSoundCard {
                        Button {
                            model.toggleTranslationFavorite()
                        } label: {
                            Label(
                                model.isCurrentTranslationFavorite ? "取消收藏译文" : "收藏译文",
                                systemImage: model.isCurrentTranslationFavorite ? "star.slash" : "star"
                            )
                        }
                    }

                    if let displayText = TranslationOutputPolicy.displayText(result.translatedText) {
                        Button {
                            UIPasteboard.general.string = displayText
                            model.cardAI.showToast("已复制译文")
                        } label: {
                            Label("复制译文", systemImage: "doc.on.doc")
                        }
                    }
                }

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
            }

            Section {
                // The explanation page, on 读懂这段; its lens row switches
                // to 语境词义, 省略与指代 and 日语语法. AI answers no longer
                // open on the card (2.5.0).
                if case .success = model.translationState, !model.isComicSoundCard {
                    Button {
                        // Without an AI model, 先接入一个 AI 模型 first (2.5.0).
                        model.requestAIReadingFromCard()
                    } label: {
                        Label("AI 解读", systemImage: "sparkle.magnifyingglass")
                    }
                    .accessibilityIdentifier("translation-menu-ai-reading")
                }

                // 划线 and 添加笔记 in one (2.5.0): the editor, where the
                // colour and the note are chosen; 保存 makes the highlight.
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
                if model.canAddCurrentSelectionToVocabulary, usesCompactHeader {
                    Button {
                        model.addCurrentSelectionToVocabulary()
                    } label: {
                        Label(
                            model.isAddingCurrentSelectionToVocabulary
                                ? "正在查询词形…"
                                : model.isCurrentSelectionInVocabulary
                                ? "已加入生词本"
                                : "加入生词本",
                            systemImage: model.isAddingCurrentSelectionToVocabulary
                                ? "hourglass"
                                : model.isCurrentSelectionInVocabulary
                                ? "bookmark.fill"
                                : "bookmark"
                        )
                    }
                    .disabled(
                        model.isCurrentSelectionInVocabulary
                            || model.isAddingCurrentSelectionToVocabulary
                    )
                }

                // Only for a sentence a page edge cut (2.5.0,
                // `offersCrossPageExpansion`); never on a comic, whose
                // balloons stand on their own.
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

            Section {
                if !model.isComicSoundCard,
                   model.translationState.request?.sourceLanguage == .japanese
                    || model.translationState.request?.targetLanguage == .japanese
                {
                    Toggle("日语注音", isOn: $japaneseFuriganaEnabled)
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
        } label: {
            ReaderCardIconLabel(systemImage: "ellipsis", size: 15, circle: 28)
        }
        .menuOrder(.fixed)
        .accessibilityLabel("更多翻译操作")
        .accessibilityIdentifier("translation-card-more")
    }

    /// What can be done about a comic card's reading (2.2.0, 2.2.3 §5.1,
    /// §6.6): 原文修订 (改字 before 2.6.0; the same as 修订 in the open
    /// 原文 section), 只读到部分 with the block's picture and 调整范围,
    /// 让 AI 看图 and 这不是字.
    @ViewBuilder
    private func comicMenuSection(source: String) -> some View {
        Section {
            Button {
                beginSourceRevision()
            } label: {
                Label("原文修订", systemImage: "pencil")
            }
            .accessibilityHint("改正识别错的字，改好后重新翻译")
            .accessibilityIdentifier("translation-menu-source-revision")

            if model.comicCardIsPartial {
                Text("只读到部分")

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

    private var isFailure: Bool {
        if case .failure = model.translationState { return true }
        return false
    }

    /// The language direction, as the result reports it once it is in: the
    /// first part of the caption (自动识别 → … while the source language
    /// is not known yet), as Android's.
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
            return "翻译未完成"
        }
    }

    private func directionText(from source: LanguageCode?, to target: LanguageCode) -> String {
        let from = source?.displayName ?? "自动识别"
        return "\(from) → \(target.displayName)"
    }

    /// The direction one character a side (日→中, 自动→中), for a card too
    /// narrow for the full one (DESIGN_2.0 §9.4), as Android's. VoiceOver
    /// still reads the full direction.
    private var shortEyebrowText: String? {
        guard !model.isComicSoundCard else { return nil }
        switch model.translationState {
        case let .loading(request):
            return shortDirectionText(from: request.sourceLanguage, to: request.targetLanguage)
        case let .success(_, result, _):
            return shortDirectionText(from: result.sourceLanguage, to: result.targetLanguage)
        case .idle, .failure:
            return nil
        }
    }

    private func shortDirectionText(from source: LanguageCode?, to target: LanguageCode) -> String {
        let from = source.map(Self.shortLanguageName) ?? "自动"
        return "\(from)→\(Self.shortLanguageName(target))"
    }

    nonisolated private static func shortLanguageName(_ language: LanguageCode) -> String {
        switch language {
        case .japanese: return "日"
        case .english: return "英"
        case .simplifiedChinese: return "中"
        }
    }

    /// The direction as VoiceOver reads it: 「日语译为简体中文」, as Android's.
    private var spokenEyebrowText: String? {
        guard !model.isComicSoundCard else { return nil }
        switch model.translationState {
        case let .loading(request):
            return spokenDirection(from: request.sourceLanguage, to: request.targetLanguage)
        case let .success(_, result, _):
            return spokenDirection(from: result.sourceLanguage, to: result.targetLanguage)
        case .idle, .failure:
            return nil
        }
    }

    private func spokenDirection(from source: LanguageCode?, to target: LanguageCode) -> String {
        guard let source else { return "自动识别语言，译为\(target.displayName)" }
        return "\(source.displayName)译为\(target.displayName)"
    }

    private var maximumContentHeight: CGFloat {
        // The header (44) is outside the ScrollView; a long card then fills
        // `maximumCardHeight` exactly.
        max(maximumCardHeight - Self.headerHeight, 54)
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
                    }
                    .scrollBounceBehavior(.basedOnSize)
                    .scrollDismissesKeyboard(.interactively)
                    .frame(maxHeight: maximumContentHeight)
                case .status:
                    ScrollView(.vertical) {
                        VStack(alignment: .leading, spacing: 0) {
                            statusContent
                            comicSourceSection
                        }
                    }
                    .scrollBounceBehavior(.basedOnSize)
                    .scrollDismissesKeyboard(.interactively)
                    .frame(maxHeight: maximumContentHeight)
                }
            }
            .id(translationBodyIdentity)
            .transition(
                .opacity.combined(with: .scale(scale: 0.985, anchor: .top))
            )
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
                                .transition(
                                    .opacity.combined(with: .scale(scale: 0.985, anchor: .top))
                                )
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
        let shownHeight = ReaderTranslationContentMetric.height(
            measured: translatedContentHeight,
            maximum: maximumContentHeight
        )
        return ScrollView(.vertical) {
            content()
                .background {
                    GeometryReader { geometry in
                        Color.clear.preference(
                            key: TranslationTextHeightKey.self,
                            value: geometry.size.height
                        )
                    }
                }
        }
        .frame(height: shownHeight)
        .scrollIndicators(
            translatedContentHeight > maximumContentHeight + 0.5
                ? .visible
                : .hidden
        )
        .scrollBounceBehavior(.basedOnSize)
        .scrollDismissesKeyboard(.interactively)
        .accessibilityIdentifier(identifier)
        .scrollDisabled(translatedContentHeight <= shownHeight + 0.5)
        .onPreferenceChange(TranslationTextHeightKey.self) { value in
            Task { @MainActor in
                guard value.isFinite,
                      value > 0,
                      abs(value - translatedContentHeight) > 0.5
                else { return }
                translatedContentHeight = value
            }
        }
    }

    /// The translation. AI answers open in the explanation page since 2.5.0
    /// (更多 › AI 解读), not under it.
    private func translationTextContent(_ text: String, isStreaming: Bool) -> some View {
        translatedText(text, isStreaming: isStreaming)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.top, 2)
            .padding(.bottom, 14)
    }

    private func translatedText(_ text: String, isStreaming: Bool) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            if let lookup = model.currentComicSoundLookup {
                ReaderComicSoundLookupView(lookup: lookup)
            } else {
                if japaneseFuriganaEnabled,
                   model.translationState.request?.targetLanguage == .japanese {
                    JapaneseFuriganaText(text: text)
                } else {
                    // 2.6.0: while a model streams it, an accent dot pulses
                    // after the last character; it goes with the stream.
                    ReaderCardTranslationText(text: text, isStreaming: isStreaming)
                }
                // 日语注音 from 更多: the original with its readings, under
                // the translation (2.2.3: the translation comes first).
                // A comic's open 原文 section has its own 注音; not twice.
                if japaneseFuriganaEnabled,
                   let request = model.translationState.request,
                   request.sourceLanguage == .japanese,
                   !(offersSourceSection && (model.isComicSourceExpanded || shownRevision != nil)) {
                    Divider()
                    Text("原文注音")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    JapaneseFuriganaText(text: request.sourceText)
                        .accessibilityIdentifier("japanese-source-furigana")
                }
            }
            cardLearningRows
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityLabel("译文：\(text)")
    }

    // MARK: 学习 (2.7.0)

    /// What a word's card says about learning: the rest of 第 N 次查 · 上次 … ·
    /// 状态 · 已排进今天的复习 (the caption holds 第 N 次查), 上次见, and 加入生词本.
    @ViewBuilder
    private var cardLearningRows: some View {
        if let tail = lookupHintTail {
            Text(tail)
                .font(.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("card-lookup-hint")
        }
        if let previous = model.cardPreviousEncounter {
            previousEncounterRow(previous)
        }
        if !usesCompactHeader, model.canAddCurrentSelectionToVocabulary {
            addToVocabularyButton
        }
    }

    private var lookupHintTail: String? {
        guard let hint = model.currentLookupHint else { return nil }
        let parts = hint.components(separatedBy: " · ")
        guard parts.count > 1 else { return nil }
        return parts.dropFirst().joined(separator: " · ")
    }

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
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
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

    /// 加入生词本 at the first level of a word's card (2.7.0).
    private var addToVocabularyButton: some View {
        let isIn = model.isCurrentSelectionInVocabulary
        let isAdding = model.isAddingCurrentSelectionToVocabulary
        return Button {
            model.addCurrentSelectionToVocabulary()
        } label: {
            HStack(spacing: 6) {
                JerreaderSymbol(name: isIn ? "bookmark.fill" : "bookmark", size: 14)
                Text(isAdding ? "正在查询词形…" : isIn ? "已加入生词本" : "加入生词本")
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(JerreaderTheme.accent)
            .padding(.horizontal, 14)
            .frame(minHeight: 36)
            .background(JerreaderTheme.accentFill, in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(JerreaderPressButtonStyle(pressedScale: 0.96))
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
        case .loading:
            ReaderCardSkeleton(title: loadingTitle, detail: loadingDetail, paper: cardPaper)
        case .success:
            EmptyView()
        case let .failure(_, error):
            VStack(alignment: .leading, spacing: 4) {
                Text(error.message)
                    .font(.subheadline)
                    .fixedSize(horizontal: false, vertical: true)
                if error.canRetry {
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
            Form {
                Section("原文") {
                    Text(draft.selectedText)
                        .font(.body)
                        .textSelection(.enabled)
                }

                Section("划线颜色") {
                    HStack(spacing: 18) {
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
                            .accessibilityLabel(option.title)
                            .accessibilityAddTraits(color == option ? .isSelected : [])
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 4)
                }

                Section("笔记") {
                    TextEditor(text: $noteText)
                        .frame(minHeight: 130)
                        .scrollContentBackground(.hidden)
                        .accessibilityLabel("笔记内容")
                }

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
            .background(JerreaderCanvasBackground())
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
            .background(JerreaderCanvasBackground())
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
                    .foregroundStyle(.secondary)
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
                                .foregroundStyle(.secondary)
                        }
                    }

                    if let basis = model.readingLensBasis(for: request) {
                        Text(basis)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }

                    Text(result.explanation)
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
                .foregroundStyle(.secondary)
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
                .foregroundStyle(.secondary)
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
    var initialSection: ReaderNavigationSection = .contents
    let onNavigate: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var section: ReaderNavigationSection = .contents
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
            .background(JerreaderCanvasBackground())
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
            section = initialSection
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
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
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
                "这本书没有目录",
                systemImage: "list.bullet.rectangle",
                description: Text("这份文件既没有目录，也只有一个正文文件。仍可使用页面左右区域、底部按钮或进度条阅读。")
            )
        } else {
            let currentID = model.currentOutlineItem?.id
            ScrollViewReader { proxy in
                List(model.outline) { item in
                    let isCurrent = item.id == currentID
                    Button {
                        model.go(to: item)
                        onNavigate()
                    } label: {
                        HStack(spacing: 10) {
                            // The marker is a filled bar rather than a check:
                            // it reads as "you are here", not "done".
                            RoundedRectangle(cornerRadius: 1.5)
                                .fill(isCurrent ? JerreaderTheme.accent : .clear)
                                .frame(width: 3)

                            Text(item.title)
                                .foregroundStyle(isCurrent ? JerreaderTheme.accent : .primary)
                                .fontWeight(isCurrent ? .semibold : .regular)
                                .padding(.leading, CGFloat(item.depth) * 16)
                                .frame(maxWidth: .infinity, alignment: .leading)

                            if let start = item.startProgression {
                                Text("\(Int((start * 100).rounded()))%")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .listRowBackground(
                        isCurrent
                            ? JerreaderTheme.accent.opacity(0.10)
                            : Color.clear
                    )
                    .id(item.id)
                    .accessibilityAddTraits(isCurrent ? .isSelected : [])
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
                .onAppear {
                    // Opening the contents of a book you are 60% through must
                    // not start at chapter one.
                    guard let currentID else { return }
                    proxy.scrollTo(currentID, anchor: .center)
                }
            }
        }
    }

    private var searchView: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass")
                    .foregroundStyle(.secondary)

                TextField("搜索整本书", text: $query)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .onSubmit { model.search(query) }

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

                Button("搜索") { model.search(query) }
                    .font(.subheadline.weight(.semibold))
                    .disabled(query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .padding(12)
            .background(JerreaderTheme.paper, in: RoundedRectangle(cornerRadius: 14))
            .padding(14)

            if model.isSearching {
                VStack(spacing: 12) {
                    ProgressView()
                    Text("正在搜索整本书…")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if let message = model.searchErrorMessage {
                ContentUnavailableView(
                    "无法搜索",
                    systemImage: "magnifyingglass",
                    description: Text(message)
                )
            } else if !model.searchResults.isEmpty {
                List(model.searchResults) { result in
                    Button {
                        model.go(to: result)
                        onNavigate()
                    } label: {
                        VStack(alignment: .leading, spacing: 7) {
                            HStack {
                                Text(result.chapterTitle)
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(JerreaderTheme.accent)
                                    .lineLimit(1)
                                Spacer()
                                if let progress = result.progress {
                                    Text("\(Int((progress * 100).rounded()))%")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(.tertiary)
                                }
                            }

                            let text = result.text
                            (
                                Text(text.before ?? "") +
                                Text(text.highlight ?? "").bold().foregroundColor(JerreaderTheme.accent) +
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
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
            } else if !model.lastSearchQuery.isEmpty {
                ContentUnavailableView.search(text: model.lastSearchQuery)
            } else {
                ContentUnavailableView(
                    "搜索书中内容",
                    systemImage: "text.magnifyingglass",
                    description: Text("输入词语或句子，可从结果直接跳转到原文位置。")
                )
            }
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
                                    .foregroundStyle(JerreaderTheme.accent)
                            }
                            if let excerpt = bookmark.excerpt {
                                Text(excerpt)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(2)
                            }
                            Text(bookmark.createdAt, format: .dateTime.month().day().hour().minute())
                                .font(.caption2)
                                .foregroundStyle(.tertiary)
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
                                        .foregroundStyle(JerreaderTheme.accent)
                                        .lineLimit(1)
                                    Spacer()
                                    Text("\(Int((annotation.progress * 100).rounded()))%")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(.tertiary)
                                }

                                Text(annotation.selectedText)
                                    .font(.subheadline)
                                    .foregroundStyle(.primary)
                                    .lineLimit(3)

                                if !annotation.noteText.isEmpty {
                                    Label(annotation.noteText, systemImage: "note.text")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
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
        let confirmation = model.comicPageTranslationConfirmation ?? lastShown
        VStack(alignment: .leading, spacing: JerreaderSpacing.sm) {
            Text(ComicPageTranslationPolicy.title)
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("comic-page-translate-title")

            Text(confirmation?.message ?? "")
                .font(.subheadline)
                .foregroundStyle(.secondary)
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
                        .foregroundStyle(.secondary)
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
            if abs(measured - height) > 0.5 { height = measured }
        }
        .presentationDetents([.height(height)])
        .presentationDragIndicator(.visible)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("comic-page-translate-confirm")
    }
}
