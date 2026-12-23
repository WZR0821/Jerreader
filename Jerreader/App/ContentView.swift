import SwiftData
import SwiftUI

struct ContentView: View {
    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase

    @State private var selectedTab: AppTab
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
    private var themeColorRawValue = JerreaderThemeColorChoice.ocean.rawValue
    @AppStorage(JerreaderThemePreferences.appearanceModeKey)
    private var appearanceModeRawValue = JerreaderAppearanceMode.system.rawValue

    private var themeColor: JerreaderThemeColorChoice {
        JerreaderThemeColorChoice(rawValue: themeColorRawValue) ?? .ocean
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
        TabView(selection: $selectedTab) {
            LibraryView(
                incomingBookURL: $incomingBookURL,
                translationSettings: translationSettings
            )
                .jerreaderTabSurface(themeColor)
                .tabItem {
                    Label { Text("书架") } icon: { Image(uiImage: JerreaderIconImage.image("books.vertical.fill")) }
                }
                .tag(AppTab.library)

            LearningHubView(translationSettings: translationSettings, reminderReview: $reminderReview)
                .environment(\.learningOpenLibrary, { selectedTab = .library })
                .jerreaderTabSurface(themeColor)
                .tabItem {
                    Label { Text("学习") } icon: { Image(uiImage: JerreaderIconImage.image("character.book.closed.fill")) }
                }
                .tag(AppTab.learning)

            AppSettingsView(translationSettings: translationSettings, resetCount: settingsVisit)
                .jerreaderTabSurface(themeColor)
                .tabItem {
                    Label { Text("设置") } icon: { Image(uiImage: JerreaderIconImage.image("gearshape.fill")) }
                }
                .tag(AppTab.settings)
        }
        .tabViewStyle(.sidebarAdaptable)
        .stableTabBar()
        // 2.10.0: the tab bar is fixed and the same on all three tabs: it no
        // longer shrinks while the shelf scrolls and carries no 继续阅读 bar
        // (that card is the first thing on the shelf).
        .tint(JerreaderTheme.accent(for: themeColor))
        .background(JerreaderCanvasBackground())
        .sensoryFeedback(.selection, trigger: selectedTab)
        .onChange(of: reminderRoute.pending, initial: true) { _, pending in
            guard pending, reminderRoute.consume() else { return }
            selectedTab = .learning
            reminderReview = true
        }
        .onChange(of: selectedTab) { previous, current in
            scheduleSettingsReset(previous: previous, current: current)
        }
        .onAppear { applyAppearanceMode() }
        .onChange(of: appearanceModeRawValue) { applyAppearanceMode(animated: true) }
        .onOpenURL { url in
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

private enum AppTab: Hashable {
    case library
    case learning
    case settings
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
