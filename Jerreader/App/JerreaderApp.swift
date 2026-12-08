@preconcurrency import SwiftData
import SwiftUI

@main
struct JerreaderApp: App {
    private let modelContainer: ModelContainer?
    private let storeErrorDescription: String?

    init() {
        do {
#if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture") {
                let schema = Schema(versionedSchema: JerreaderSchemaV3.self)
                let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
                if !ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-empty") {
                    try LearningUIFixture.seed(container.mainContext)
                }
                modelContainer = container
                storeErrorDescription = nil
                return
            }
#endif
            let container = try ModelContainer(
                for: Schema(versionedSchema: JerreaderSchemaV3.self),
                migrationPlan: JerreaderMigrationPlan.self
            )
            modelContainer = container
            storeErrorDescription = nil
            // 2.7.0: the one-time fill of encounters from old words' sentences,
            // after launch and in slices.
            Task { @MainActor in
                await WordEncounterBackfill.runIfNeeded(in: container.mainContext)
            }
        } catch {
            modelContainer = nil
            storeErrorDescription = error.localizedDescription
        }
    }

#if DEBUG
    private var learningFixtureColorScheme: ColorScheme? {
        let arguments = ProcessInfo.processInfo.arguments
        guard arguments.contains("--jerreader-learning-ui-fixture") else { return nil }
        return arguments.contains("--jerreader-learning-ui-dark") ? .dark : .light
    }
#endif

    var body: some Scene {
        WindowGroup {
            if let modelContainer {
                ContentView()
                    .modelContainer(modelContainer)
                    .dynamicTypeSize(...DynamicTypeSize.xLarge)
#if DEBUG
                    .modifier(LearningFixtureColorScheme(scheme: learningFixtureColorScheme))
#endif
            } else {
                DataStoreRecoveryView(
                    detail: storeErrorDescription ?? "未知错误"
                )
                .dynamicTypeSize(...DynamicTypeSize.xLarge)
            }
        }
    }
}

#if DEBUG
/// Holds the learning UI fixture to its light or dark scheme. Any other launch
/// gets no `preferredColorScheme` at all, as in a release build. On iOS 26 the
/// debug build with a `nil` there stayed light when the system went dark
/// under 跟随系统 (2.8.0, `testAppearanceModeFollowsOrHoldsAgainstTheSystem`).
private struct LearningFixtureColorScheme: ViewModifier {
    let scheme: ColorScheme?

    func body(content: Content) -> some View {
        if let scheme {
            content.preferredColorScheme(scheme)
        } else {
            content
        }
    }
}
#endif

private struct DataStoreRecoveryView: View {
    let detail: String

    var body: some View {
        ContentUnavailableView {
            Label("无法打开本机数据", systemImage: "externaldrive.badge.exclamationmark")
        } description: {
            Text("书架数据库没有成功打开。App 不会自动删除或重建数据，以免丢失书籍和进度。\n\n\(detail)")
        }
        .padding(30)
    }
}
