import SwiftData
import SwiftUI
import GameController

struct ContentView: View {
    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase

    @Environment(\.accessibilityVoiceOverEnabled) private var speaking
    @Environment(\.accessibilitySwitchControlEnabled) private var switchControl
    @Environment(\.storeReducedMotion) private var reduced
    private var storefront = StoreAppearance()
    @State private var themeChange = StoreThemeChange()
    @State private var dock = DockSession()
    @State private var keyboardAttached = DockSession.hardwareKeyboard
    @State private var selectedTab: AppTab
    @State private var requestedBook: UUID?
    @State private var searchVisible = false
    @State private var beforeSearch = AppTab.library
    @State private var keyboardShown = false
    @State private var placementSize = CGSize.zero
    @ObservedObject private var reminderRoute = ReviewReminderRoute.shared
    @State private var reminderReview = false
    /// Changes some moments after the reader has left 设置, which rebuilds
    /// that tab's navigation stack. Tabs keep their stacks by default, so
    /// after an hour in a book 设置 still showed whichever sub-page had been
    /// open before; coming back now always starts from the settings home
    /// page. 2.10.0: the rebuild no longer happens in the same transaction
    /// as the tab switch, where it competed with the tab bar's own glass
    /// animation (the selection block overshot and dropped frames).
    @State private var settingsVisit = 0
    @State private var settingsResetTask: Task<Void, Never>?
    @State private var incomingBookURL: URL?
    @StateObject private var translationSettings = TranslationSettingsStore()
    @AppStorage(JerreaderThemePreferences.storageKey)
    private var themeColorRawValue = JerreaderThemeColorChoice.native.rawValue
    @AppStorage(JerreaderThemePreferences.appearanceModeKey)
    private var appearanceModeRawValue = JerreaderAppearanceMode.system.rawValue

    private var themeColor: JerreaderThemeColorChoice {
        JerreaderThemeColorChoice(rawValue: themeColorRawValue) ?? .native
    }

    /// 外观模式. The UI-test fixtures pin light or dark themselves
    /// (`JerreaderApp`), so they are left alone.
    private func applyAppearanceMode(animated: Bool = false) {
#if DEBUG
        guard !ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture") else { return }
#endif
        JerreaderThemePreferences.applyAppearanceMode(
            JerreaderAppearanceMode(rawValue: appearanceModeRawValue) ?? .system,
            animated: animated
        )
    }

    init() {
#if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        let initialTab: AppTab = arguments.contains("--jerreader-store-settings") ? .settings :
            arguments.contains("--jerreader-standalone-translator-ui-test")
            || arguments.contains("--jerreader-learning-ui-open") ? .learning : .library
#else
        let initialTab: AppTab = .library
#endif
        _selectedTab = State(initialValue: initialTab)
    }

    var body: some View {
        ZStack {
            // A portrait iPad can momentarily become wider than its remaining
            // height while the keyboard and suggestions appear. Measure the
            // resizable window separately so the sidebar cannot cover search.
            Color.clear
                .onGeometryChange(for: CGSize.self) { $0.size } action: { placementSize = $0 }
                .ignoresSafeArea(.keyboard)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            tabs
        }
        .environment(\.storePlain, storefront.plain)
    }

    private var tabs: some View {
        GeometryReader { proxy in
            let width = proxy.size.width
            let height = placementSize.width == width ? placementSize.height : proxy.size.height
            let pad = width >= 600 && !(height < 540 && width > height)
            let showsDock = !pad && !searchVisible && !keyboardShown
            let bottom = showsDock ? max(0, 83 - proxy.safeAreaInsets.bottom) : 0
            TabView(selection: $selectedTab) {
                Tab("书架", systemImage: AppTab.library.symbol, value: AppTab.library) {
                    LibraryView(incomingBookURL: $incomingBookURL, openBookRequest: $requestedBook,
                                translationSettings: translationSettings)
                        .environment(\.phoneDockInset, bottom)
                        .jerreaderTabSurface(themeColor)
                        .toolbar(pad ? .automatic : .hidden, for: .tabBar)
                }
                Tab("学习", systemImage: AppTab.learning.symbol, value: AppTab.learning) {
                    LearningHubView(translationSettings: translationSettings, reminderReview: $reminderReview)
                        .environment(\.learningOpenLibrary, { selectedTab = .library })
                        .environment(\.phoneDockInset, bottom)
                        .safeAreaInset(edge: .bottom, spacing: 0) { Color.clear.frame(height: bottom).allowsHitTesting(false) }
                        .jerreaderTabSurface(themeColor)
                        .toolbar(pad ? .automatic : .hidden, for: .tabBar)
                }
                Tab("设置", systemImage: AppTab.settings.symbol, value: AppTab.settings) {
                    AppSettingsView(translationSettings: translationSettings, resetCount: settingsVisit)
                        .environment(\.phoneDockInset, bottom)
                        .safeAreaInset(edge: .bottom, spacing: 0) { Color.clear.frame(height: bottom).allowsHitTesting(false) }
                        .jerreaderTabSurface(themeColor)
                        .toolbar(pad ? .automatic : .hidden, for: .tabBar)
                }
                if pad {
                    Tab(value: AppTab.search, role: .search) { searchPage }
                }
            }
            .environment(\.storeThemeChange, themeChange)
            .environment(\.dockSession, dock)
            .tabViewStyle(.sidebarAdaptable)
            .defaultAdaptableTabBarPlacement(pad && width > height ? .sidebar : .tabBar)
            .stableTabBar()
            .overlay(alignment: .bottom) {
                if showsDock && selectedTab != .library && !dock.collapsed {
                    LinearGradient(stops: [
                        .init(color: .clear, location: 0),
                        .init(color: storefront.palette.canvas.storeColor.opacity(0.95), location: 0.76),
                        .init(color: storefront.palette.canvas.storeColor.opacity(0.95), location: 1)
                    ], startPoint: .top, endPoint: .bottom)
                        .frame(height: 108).offset(y: proxy.safeAreaInsets.bottom)
                        .allowsHitTesting(false).accessibilityHidden(true)
                        .transition(.opacity)
                }
            }
            .overlay(alignment: .bottom) {
                if showsDock {
                    HomeDock(selected: $selectedTab, session: dock) { searchVisible = true }
                        .scaleEffect(min(1, (width - 18) / 346), anchor: .bottom)
                        // The overlay is proposed the safe content rectangle.
                        // The 21 pt spec measures from the physical screen edge.
                        .padding(.bottom, 21)
                        .offset(x: dock.collapsed ? 21 - (width - min(346, width - 18)) / 2 : 0,
                                y: proxy.safeAreaInsets.bottom)
                }
            }
            .overlay { if searchVisible { searchPage } }
            .background {
                if showsDock {
                    DockTouchMonitor(session: dock, scrollable: selectedTab != .library)
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
            }
            .onChange(of: reduced, initial: true) { _, value in dock.reduced = value }
            .onReceive(NotificationCenter.default.publisher(for: .GCKeyboardDidConnect)) { _ in keyboardAttached = DockSession.hardwareKeyboard }
            .onReceive(NotificationCenter.default.publisher(for: .GCKeyboardDidDisconnect)) { _ in keyboardAttached = false }
            // 原生 keeps the dock open: it never shrinks to the bead.
            .onChange(of: showsDock && !storefront.plain && !speaking && !switchControl && !keyboardAttached &&
                      !dock.reading && !dock.reviewing && !reminderReview && scenePhase == .active,
                      initial: true) { _, allowed in
                dock.allowed = allowed
                if !allowed { dock.set(false) } else { dock.idle() }
            }
            .onChange(of: pad) { _, wide in
                if !wide && selectedTab == .search {
                    selectedTab = beforeSearch
                    searchVisible = true
                } else if wide && searchVisible {
                    searchVisible = false
                    selectedTab = .search
                }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in
            keyboardShown = true
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in
            keyboardShown = false
        }
        .tint(JerreaderTheme.accent(for: themeColor))
        .background(JerreaderCanvasBackground())
        .sensoryFeedback(.selection, trigger: selectedTab)
        .onChange(of: reminderRoute.pending, initial: true) { _, pending in
            guard pending, reminderRoute.consume() else { return }
            selectedTab = .learning
            reminderReview = true
        }
        .onChange(of: selectedTab) { previous, current in
            if current == .search { beforeSearch = previous }
            scheduleSettingsReset(previous: previous, current: current)
        }
        .onAppear { applyAppearanceMode() }
        .onChange(of: appearanceModeRawValue) { applyAppearanceMode(animated: true) }
        .onOpenURL { url in
            searchVisible = false
            selectedTab = .library
            incomingBookURL = url
        }
        .task {
#if DEBUG
            guard !ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture") else { return }
#endif
            await LibraryBackupAutomation.shared.performIfDue(
                context: modelContext
            )
        }
        .onChange(of: scenePhase) { _, phase in
#if DEBUG
            guard !ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture") else { return }
#endif
            // A window the system made since (a second scene) takes the mode too.
            if phase == .active { applyAppearanceMode() }
            guard phase == .active || phase == .background else { return }
            Task {
                await LibraryBackupAutomation.shared.performIfDue(
                    context: modelContext
                )
            }
        }
    }
}

extension ContentView {
    fileprivate var searchPage: some View {
        HomeBookSearch(dismiss: {
            searchVisible = false
            if selectedTab == .search { selectedTab = beforeSearch }
        }, open: { id in
            searchVisible = false
            selectedTab = .library
            requestedBook = id
        })
    }

    /// Resets the settings path once the reader has left it and the tab bar has settled
    /// (the switch animation is well under 0.7 s), not in the switch's own
    /// transaction. Coming back to 设置 before that cancels the rebuild, so
    /// a page the reader returns to at once stays as it was. A backup or
    /// restore still running reports its result on the page that started it,
    /// so that page is not rebuilt under it.
    fileprivate func scheduleSettingsReset(previous: AppTab, current: AppTab) {
        settingsResetTask?.cancel()
        settingsResetTask = nil
        guard previous == .settings, current != .settings else { return }
        settingsResetTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(700))
            guard !Task.isCancelled, selectedTab != .settings, !LibraryBackupActivity.isBusy else { return }
            settingsVisit += 1
        }
    }
}

private extension View {
    // Preserve the system's safe-area insets across scroll and search.
    @ViewBuilder
    func stableTabBar() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            tabBarMinimizeBehavior(.never)
        } else {
            self
        }
        #else
        self
        #endif
    }

    /// The same surface on every tab: the canvas behind the page and, before
    /// iOS 26, a canvas-coloured tab bar; from iOS 26 the system's floating
    /// glass bar. A tab bar background only takes effect when it is set on a
    /// tab's content, not on the TabView itself.
    @MainActor
    func jerreaderTabSurface(_ themeColor: JerreaderThemeColorChoice) -> some View {
        background {
            JerreaderCanvasBackground()
        }
        .jerreaderTabBarBackground(JerreaderTheme.canvas(for: themeColor))
    }
}

#Preview {
    ContentView()
        .modelContainer(
            for: [
                BookRecord.self,
                WordLookupRecord.self,
                TranslationCacheRecord.self,
                TranslationFavoriteRecord.self,
                ReadingBookmarkRecord.self,
                ReadingAnnotationRecord.self
            ],
            inMemory: true
        )
}
