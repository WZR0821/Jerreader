@preconcurrency import SwiftData
import SwiftUI

@main
struct JerreaderApp: App {
    private let modelContainer: ModelContainer?
    private let storeErrorDescription: String?

#if DEBUG
    @State private var replayReady = false
    @State private var replayFailure: String?
#endif

    init() {
        do {
#if DEBUG
            if U0HomeLab.requested {
                modelContainer = nil
                storeErrorDescription = nil
                return
            }
            if ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil &&
                !ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture") {
                // The unit test host must never migrate a previously installed library or drain its queue.
                let schema = Schema(versionedSchema: JerreaderSchemaV7.self)
                modelContainer = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
                storeErrorDescription = nil
                return
            }
            if ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture") {
                // 2.10.0 (R3): every fixture launch starts without the demo flag, so 看演示 is offered again.
                UserDefaults.standard.removeObject(forKey: DemoLearningData.flagKey)
                // New installs open in 原生; fixtures written for 玻璃书店 keep it unless they pick another.
                UserDefaults.standard.register(defaults: [JerreaderThemePreferences.storageKey: "ocean"])
                let schema = Schema(versionedSchema: JerreaderSchemaV7.self)
                let config: ModelConfiguration
                if let name = ProcessInfo.processInfo.environment["JERREADER_QUIZ_STORE"], let id = UUID(uuidString: name) {
                    let url = FileManager.default.temporaryDirectory.appendingPathComponent("quiz-" + id.uuidString + ".store")
                    config = ModelConfiguration(schema: schema, url: url, cloudKitDatabase: .none)
                } else {
                    config = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
                }
                let container = try ModelContainer(for: schema, configurations: [config])
                if ProcessInfo.processInfo.arguments.contains("--jerreader-damaged-backup-fixture") {
                    // Only the in-memory UI fixture gets this temporary folder
                    // grant. Use the real manual backup path and its error UI.
                    let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                    let prefs = UserDefaults.standard
                    var args = prefs.volatileDomain(forName: UserDefaults.argumentDomain)
                    args["backup.directory.bookmark"] = try folder.bookmarkData(
                        options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)
                    args["backup.directory.displayName"] = "测试备份"
                    args["backup.directory.path"] = folder.path
                    args["backup.automatic.enabled"] = false
                    prefs.removeVolatileDomain(forName: UserDefaults.argumentDomain)
                    prefs.setVolatileDomain(args, forName: UserDefaults.argumentDomain)
                    let name = UUID().uuidString + ".epub"
                    let path = try LibraryPaths.prepareDirectories().books.appendingPathComponent(name)
                    try Data("damaged".utf8).write(to: path)
                    container.mainContext.insert(BookRecord(title: "月夜", author: "测试", localFileName: name,
                        fileFingerprint: EPUBImportService.sha256Hex(Data("original".utf8))))
                    try container.mainContext.save()
                } else if U6ShotsSeed.current != nil {
                    try U6ShotsSeed.seed(container.mainContext)
                } else if !ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-empty") {
                    try LearningUIFixture.seed(container.mainContext)
                }
                // Exercise the real merge on the selection the UI test just saved, in its isolated disk store.
                if ProcessInfo.processInfo.arguments.contains("--jerreader-restore-test-highlight"),
                   let name = ProcessInfo.processInfo.environment["JERREADER_QUIZ_STORE"], UUID(uuidString: name) != nil {
                    let context = container.mainContext
                    let blank = try LibraryBackupService.snapshot(context: context, options: .init(scopes: [.reading])).records
                    if blank.books.count == 1, blank.annotations.count == 1, blank.annotations[0].noteText.isEmpty {
                        var old = blank
                        old.annotations[0].noteText = "旧笔记"
                        old.annotations[0].updatedAt.addTimeInterval(10)
                        var latest = old
                        latest.annotations[0].noteText = "补写的正文"
                        latest.annotations[0].updatedAt.addTimeInterval(10)
                        var sequence = [old, latest, blank, old, latest]
                        if let order = ProcessInfo.processInfo.environment["JERREADER_NOTE_ORDER"] {
                            let reverse = order.hasSuffix("BA")
                            var first = blank, other = blank
                            first.annotations[0].noteText = reverse ? "乙的独立笔记" : "甲的独立笔记"
                            first.annotations[0].updatedAt.addTimeInterval(reverse ? 20 : 10)
                            other.annotations[0].id = UUID()
                            other.annotations[0].noteText = reverse ? "甲的独立笔记" : "乙的独立笔记"
                            other.annotations[0].updatedAt.addTimeInterval(reverse ? 10 : 20)
                            if order.hasPrefix("empty") {
                                // The blank belongs to the second writer. Swap authors and relative dates.
                                other.annotations[0].id = blank.annotations[0].id
                                first.annotations[0].id = UUID()
                                first.annotations[0].updatedAt = blank.annotations[0].updatedAt.addingTimeInterval(reverse ? 10 : 20)
                                other.annotations[0].updatedAt = blank.annotations[0].updatedAt.addingTimeInterval(reverse ? 20 : 10)
                                sequence = [blank, first, other, blank, first, other]
                            } else { sequence = [first, other, first, other] }
                        }
                        let emptyFirst = ProcessInfo.processInfo.environment["JERREADER_NOTE_ORDER"]?.hasPrefix("empty") == true
                        for (index, records) in sequence.enumerated() {
                            _ = try LibraryBackupService.merge(records: records, scopes: [.reading], into: context)
                            try context.save()
                            if emptyFirst && (index == 1 || index == sequence.count - 1) {
                                let exported = try LibraryBackupService.snapshot(context: context, options: .init(scopes: [.reading])).records
                                guard exported.annotations.count == 1, exported.annotations[0].id == blank.annotations[0].id,
                                      exported.annotations[0].noteSourceID == sequence[1].annotations[0].id
                                else { throw CocoaError(.fileReadCorruptFile) }
                                let copy = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
                                _ = try LibraryBackupService.merge(records: exported, scopes: [.library, .reading], into: copy.mainContext)
                                try copy.mainContext.save()
                                let check = try LibraryBackupService.snapshot(context: copy.mainContext, options: .init(scopes: [.reading])).records
                                guard check.annotations.count == 1, check.annotations[0].noteSourceID == sequence[1].annotations[0].id,
                                      check.annotations[0].noteText == exported.annotations[0].noteText else { throw CocoaError(.fileReadCorruptFile) }
                                _ = try LibraryBackupService.merge(records: check, scopes: [.reading], into: context)
                                try context.save()
                            }
                        }
                    }
                }
                if ProcessInfo.processInfo.arguments.contains("--jerreader-restore-test-source"),
                   let name = ProcessInfo.processInfo.environment["JERREADER_QUIZ_STORE"], UUID(uuidString: name) != nil {
                    try Self.restoreTestSource(in: container.mainContext)
                }
                if ProcessInfo.processInfo.arguments.contains("--jerreader-cache-practice") {
                    for (key, text, result, version) in [("t", "雨がやんだ。", "雨停了。", "1"), ("e", "空", "讲解", "1|explain|test")] {
                        container.mainContext.insert(TranslationCacheRecord(cacheKey: key, sourceText: text, translatedText: result,
                            sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "offline", providerVersion: version))
                    }
                    if ProcessInfo.processInfo.arguments.contains("--jerreader-cache-paging") {
                        for i in 1...5 {
                            let row = TranslationCacheRecord(cacheKey: "page\(i)", sourceText: "雨がやんだ。\(i)", translatedText: "雨停了。\(i)",
                                sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "offline", providerVersion: "1")
                            row.lastAccessedAt = Date().addingTimeInterval(-Double(i)*60)
                            container.mainContext.insert(row)
                        }
                    }
                    try container.mainContext.save()
                }
                modelContainer = container
                storeErrorDescription = nil
                // 2.9.0: the usage page of a UI test reads what a scripted request counted.
                if AIUsageUIFixture.isRequested {
                    AIUsageRecorder.shared.install(container)
                    AIUsageUIFixture.run()
                }
                return
            }
#endif
            let container = try ModelContainer(
                for: Schema(versionedSchema: JerreaderSchemaV7.self),
                migrationPlan: JerreaderMigrationPlan.self
            )
            try LearningUpgrade.run(in: container.mainContext)
            modelContainer = container
            storeErrorDescription = nil
            // 2.9.0: the AI requests are counted into this store.
            AIUsageRecorder.shared.install(container)
            // 2.10.0 (R3 batch 2): the learning tasks' queue, the caps, the FSRS states and the reminders.
            LearningServices.shared.install(container)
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
    // A real imported book and locator in the isolated UI store, with no reader stub.
    @discardableResult
    @MainActor private static func restoreTestSource(in context: ModelContext) throws -> BackupRecords {
        guard let mark = try context.fetch(FetchDescriptor<ReadingAnnotationRecord>()).first,
              mark.selectedText.contains("春の朝") else { throw CocoaError(.fileReadCorruptFile) }
        let term = WordExplanation(surfaceForm: "春の朝", lemma: nil, reading: nil, language: .japanese,
            partOfSpeech: nil, definitions: ["春天的早晨"], usageNote: nil, sentenceContext: mark.selectedText)
        let word = WordLookupRecord(explanation: term, sourceBookID: mark.bookID, sourceBookTitle: mark.bookTitle, isFavorite: true)
        context.insert(word)
        var input = WordEncounterInput(lookupKey: word.lookupKey, bookID: mark.bookID, bookTitle: mark.bookTitle,
                                       sentence: mark.selectedText)
        let record = try WordEncounterStore.record(input, in: context)
        let options = LibraryBackupOptions(scopes: [.learning])
        let old = try LibraryBackupService.snapshot(context: context, options: options).records
        input.locatorJSON = mark.locatorJSON
        input.translation = "春天的早晨，米娜去了图书馆。"
        _ = try WordEncounterStore.record(input, in: context)
        let recent = try LibraryBackupService.snapshot(context: context, options: options).records
        context.delete(record)
        try context.save()
        for snapshot in [old, recent, old, recent] {
            _ = try LibraryBackupService.merge(records: snapshot, scopes: [.learning], into: context)
            try context.save()
        }
        guard let saved = try context.fetch(FetchDescriptor<WordEncounterRecord>()).first,
              saved.seenCount == 2, saved.translation == input.translation, saved.bookID == mark.bookID,
              saved.locatorJSON == mark.locatorJSON else { throw CocoaError(.fileReadCorruptFile) }
        return old
    }

    // The first launch created the real book and locator. The second uses a separate empty store.
    @MainActor private static func restoreSplitSource(_ mode: String, into target: ModelContext) async throws {
        let env = ProcessInfo.processInfo.environment
        guard let from = UUID(uuidString: env["JERREADER_SOURCE_STORE"] ?? ""),
              let to = UUID(uuidString: env["JERREADER_QUIZ_STORE"] ?? ""), from != to,
              try target.fetchCount(FetchDescriptor<BookRecord>()) == 0 else { throw CocoaError(.fileReadCorruptFile) }
        let tmp = FileManager.default.temporaryDirectory
        let schema = Schema(versionedSchema: JerreaderSchemaV7.self)
        let source = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema,
            url: tmp.appendingPathComponent("quiz-" + from.uuidString + ".store"), cloudKitDatabase: .none)])
        let old = try restoreTestSource(in: source.mainContext)
        let full = try LibraryBackupService.snapshot(context: source.mainContext, options: .init(scopes: [.library, .learning, .reading])).records
        guard let item = full.encounters?.first, let original = full.books.first, item.bookID == original.id,
              let first = old.encounters?.first, item.id == first.id, first.locatorJSON == nil else { throw CocoaError(.fileReadCorruptFile) }
        _ = try LibraryBackupService.merge(records: old, scopes: [.learning], into: target)
        try target.save()
        let detached = try target.fetch(FetchDescriptor<WordEncounterRecord>())
        guard detached.count == 1, detached[0].bookID == nil, detached[0].seenCount == 1 else { throw CocoaError(.fileReadCorruptFile) }
        var expected = original.id
        if mode == "book-reimport" {
            let imported = try await EPUBImportService().importBook(from: tmp.appendingPathComponent("Jerreader 测试书.txt"),
                                                                    existingFingerprints: [])
            guard imported.fileFingerprint == original.fileFingerprint else { throw CocoaError(.fileReadCorruptFile) }
            let book = BookRecord(title: imported.title, author: imported.author, sourceFormat: imported.sourceFormat.rawValue,
                localFileName: imported.localFileName, coverFileName: imported.coverFileName, fileFingerprint: imported.fileFingerprint)
            expected = book.id
            target.insert(book)
            try target.save()
        }
        for _ in 0..<2 {
            _ = try LibraryBackupService.merge(records: full, scopes: [.library, .learning, .reading], into: target)
            try target.save()
        }
        let rows = try target.fetch(FetchDescriptor<WordEncounterRecord>())
        guard rows.count == 1, rows[0].id == item.id, rows[0].bookID == expected, rows[0].seenCount == 2,
              rows[0].translation == item.translation, rows[0].locatorJSON == item.locatorJSON,
              try target.fetchCount(FetchDescriptor<BookRecord>()) == 1 else { throw CocoaError(.fileReadCorruptFile) }
    }

    private var learningFixtureColorScheme: ColorScheme? {
        let arguments = ProcessInfo.processInfo.arguments
        guard arguments.contains("--jerreader-learning-ui-fixture") else { return nil }
        return arguments.contains("--jerreader-learning-ui-dark") ? .dark : .light
    }
#endif

    var body: some Scene {
        WindowGroup {
#if DEBUG
            if let modelContainer, !replayReady, ProcessInfo.processInfo.arguments.contains("--jerreader-learning-ui-fixture"),
               let data = ProcessInfo.processInfo.environment["JERREADER_QUIZ_REPLAY"] {
                Text(replayFailure ?? "正在回放本机题组").task {
                    do {
                        if data == "book-direct" || data == "book-reimport" {
                            try await Self.restoreSplitSource(data, into: modelContainer.mainContext)
                        } else {
                            try await LearningUIFixture.replay(data, in: modelContainer.mainContext)
                        }
                        replayReady = true
                    } catch { replayFailure = "回放失败 " + String(describing: error) }
                }
            } else if ProcessInfo.processInfo.arguments.contains("--jerreader-store-background-home") {
                JerreaderCanvasBackground(home: true)
                    .modifier(LearningFixtureColorScheme(scheme: learningFixtureColorScheme))
            } else if ProcessInfo.processInfo.arguments.contains("--jerreader-store-background-page") {
                JerreaderCanvasBackground()
                    .modifier(LearningFixtureColorScheme(scheme: learningFixtureColorScheme))
            } else if let i = ProcessInfo.processInfo.arguments.firstIndex(of: "--jerreader-home-pane"),
                      ProcessInfo.processInfo.arguments.indices.contains(i + 1),
                      let width = Int(ProcessInfo.processInfo.arguments[i + 1]), [390, 580, 670].contains(width) {
                mainContent.frame(width: CGFloat(width))
                    .environment(\.horizontalSizeClass, width < 600 ? .compact : .regular)
            } else if ProcessInfo.processInfo.arguments.contains("--jerreader-compact-review") {
                mainContent.frame(width: 375, height: 667).environment(\.horizontalSizeClass, .compact)
            } else if ProcessInfo.processInfo.arguments.contains("--jerreader-store-narrow") {
                // A constrained pane exercises the same fallback on iPad without
                // manipulating the host window manager or any neighbouring app.
                mainContent.frame(width: 390).environment(\.horizontalSizeClass, .compact)
            } else if U0HomeLab.requested {
                U0HomeLab()
            } else if let page = IconGalleryList.requestedPage {
                IconGalleryView(page: page)
            } else {
                mainContent
            }
#else
            mainContent
#endif
        }
    }

    @ViewBuilder
    private var mainContent: some View {
        if let modelContainer {
            ContentView()
                .modelContainer(modelContainer)
#if DEBUG
                .modifier(LearningFixtureColorScheme(scheme: learningFixtureColorScheme))
#endif
        } else {
            DataStoreRecoveryView(
                detail: storeErrorDescription ?? "未知错误"
            )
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
