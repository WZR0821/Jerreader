#if DEBUG
import Foundation
import CryptoKit
import SwiftData
import UIKit

/// 3.0.0 U6 screenshots: both platforms show shared/parity/u6-shots-seed.json. The UI test hands the file over in
/// JERREADER_U6_SEED. Only the in-memory store, a throwaway defaults suite with its own keys and new files in the
/// learning media folder are written.
@MainActor
enum U6ShotsSeed {
    struct Seed: Decodable {
        struct Book: Decodable {
            let id: UUID, title: String, author: String, language: String, format: String, progress: Double
            let addedAt: String, openedAt: String?, category: String, series: String, tags: [String], readingSeconds: Double
        }
        struct ReadingDayRow: Decodable { let book: UUID; let daysAgo: Int; let seconds: Double; let queries: Int }
        struct Answer: Decodable { let at: String; let known: Bool; let book: UUID }
        struct Review: Decodable { let step: Int; let dueAt: String?; let mark: String?; let answers: [Answer] }
        struct Word: Decodable {
            let surface: String, reading: String, meaning: String, sentence: String?, book: UUID, at: String
            let favorite: Bool, review: Review?
        }
        struct Encounter: Decodable {
            let id: UUID, word: String, book: UUID, sentence: String, surface: String, translation: String?
            let seen: Int, at: String, locator: Locator, page: Int?, region: LearningRegion?, crop: String?, sound: Bool
        }
        struct Locator: Codable {
            struct Locations: Codable { var progression: Double?; var position: Int? }
            var href: String, type: String, locations: Locations
        }
        struct Sentence: Decodable {
            let key: String, source: String, translation: String, book: UUID, at: String, comic: Bool
            let language: String?, page: Int?, region: LearningRegion?, crop: String?, locator: Locator?
            let practiceAnswer: String?, practicePrompt: String?
        }
        struct Grammar: Decodable {
            let id: UUID, title: String, sentence: String, explanation: String, language: String, tags: String, book: UUID, at: String
        }
        struct Bookmark: Decodable { let id: UUID, book: UUID, chapter: String, excerpt: String, progress: Double, at: String }
        struct Annotation: Decodable {
            let id: UUID, book: UUID, chapter: String, text: String, note: String, color: String, progress: Double, at: String
        }
        struct ReadSentence: Decodable { let id: UUID, book: UUID, source: String, translation: String, language: String, at: String }
        struct Cache: Decodable { let key: String, source: String, translation: String, language: String, at: String }
        struct Question: Decodable {
            let id: UUID, answerId: UUID, prompt: String, sentence: String, options: [String]
            let answer: Int, chosen: Int, correct: Bool, sentenceKey: String, y: String?
        }
        struct Quiz: Decodable { let setId: UUID, createdAt: String, finishedAt: String, questions: [Question] }
        struct UsageDay: Decodable {
            let daysAgo: Int, provider: String, model: String, feature: String
            let requests: Int, failures: Int, estimated: Int, input: Int, cached: Int, output: Int, reasoning: Int
        }
        struct UsageEvent: Decodable {
            let minutesAgo: Int, provider: String, model: String, feature: String
            let input: Int, cached: Int, output: Int, reasoning: Int?, estimated: Bool, success: Bool
        }
        struct Provider: Decodable { let id: String, name: String, baseURL: String, fakeKey: String, models: [String] }
        struct Backup: Decodable {
            struct Summary: Decodable {
                let books: Int, bookmarks: Int, annotations: Int, favorites: Int, words: Int, grammarNotes: Int
            }
            let createdAt: String, sizeBytes: Int64, scopes: [String], iosName: String, iosSummary: Summary
        }
        struct Message: Decodable { let title: String, body: String }

        let books: [Book], readingDays: [ReadingDayRow], words: [Word], encounters: [Encounter], sentences: [Sentence]
        let grammar: [Grammar], bookmarks: [Bookmark], annotations: [Annotation], readSentences: [ReadSentence]
        let translationCache: [Cache], quiz: Quiz, usageDays: [UsageDay], usageEvents: [UsageEvent], provider: Provider
        let backupFolderName: String, backups: [Backup], backupDone: Message, backupFailed: Message
    }

    /// Nil on every launch but a fixture launch that was handed the seed.
    static let current: Seed? = {
        let process = ProcessInfo.processInfo
        guard process.arguments.contains("--jerreader-learning-ui-fixture"),
              let text = process.environment["JERREADER_U6_SEED"] else { return nil }
        #if targetEnvironment(simulator)
        if process.arguments.contains("--jerreader-keyboard-probe") { U6KeyboardProbe.start() }
        #endif
        do { return try JSONDecoder().decode(Seed.self, from: Data(text.utf8)) }
        catch { fatalError("u6-shots-seed.json: \(error)") }
    }()

    private final class MemoryCredentials: TranslationCredentialStoring {
        var values: [String: String] = [:]
        func readSecret(account: String) throws -> String? { values[account] }
        func saveSecret(_ secret: String?, account: String) throws { values[account] = secret }
    }

    /// Translation settings and keys of this launch alone: the suite is emptied first, the keys live in memory.
    static let storage: (defaults: UserDefaults, credentials: any TranslationCredentialStoring)? = {
        guard let provider = current?.provider, let defaults = UserDefaults(suiteName: "u6-shots") else { return nil }
        defaults.removePersistentDomain(forName: "u6-shots")
        let entry: [String: Any] = ["id": provider.id, "kind": "openAICompatible", "name": provider.name,
            "baseURL": provider.baseURL, "model": provider.models.first ?? "",
            "models": provider.models.map { ["id": $0, "style": "chatCompletions"] }]
        var entries: [[String: Any]] = [entry]
        var activeID = provider.id
        // The AI 大模型 pages: more providers, or a ChatGPT plan, beside the seed's one.
        let variant = U6AI.variant
        if variant?.hasPrefix("extra") == true {
            let flash: [[String: String]] = [["id": "deepseek-flash", "style": "chatCompletions"]]
            let claude: [[String: String]] = ["claude-haiku-5-5", "claude-sonnet-5-5", "claude-opus-5-5"]
                .map { ["id": $0, "style": "anthropicMessages"] }
            entries.append(["id": "deepSeek", "kind": "deepSeek", "baseURL": "https://api.deepseek.com",
                            "model": "deepseek-flash", "models": flash])
            entries.append(["id": "anthropic", "kind": "anthropic", "baseURL": "https://api.anthropic.com/v1",
                            "model": "claude-haiku-5-5", "models": claude])
            if variant == "extra-active" { activeID = "deepSeek" }
        }
        if variant?.hasPrefix("plan") == true {
            let models = U6AI.planModels
            let rows: [[String: String]] = models.map { ["id": $0.slug, "style": "responses"] }
            entries.append(["id": "chatGPTPlan", "kind": "chatGPTPlan", "baseURL": "https://api.openai.com/v1",
                            "model": models[0].slug, "models": rows])
            if variant == "plan-active" { activeID = "chatGPTPlan" }
            defaults.set(Dictionary(uniqueKeysWithValues: models.map { ($0.slug, $0.displayName) }),
                         forKey: ChatGPTPlanRegistration.modelNamesKey)
        }
        let settings: [String: Any] = ["activeID": activeID, "entries": entries]
        if let data = try? JSONSerialization.data(withJSONObject: settings) {
            defaults.set(String(decoding: data, as: UTF8.self), forKey: "translation.aiProviders.v1")
        }
        let credentials = MemoryCredentials()
        credentials.values["direct-api-\(provider.id)"] = provider.fakeKey
        if variant?.hasPrefix("extra") == true { credentials.values["direct-api-deepSeek"] = provider.fakeKey }
        if let plan = U6AI.planCredential, let data = try? JSONEncoder().encode(plan) {
            credentials.values[ChatGPTPlan.credentialAccount] = String(decoding: data, as: UTF8.self)
        }
        if U6AI.isOn { URLProtocol.registerClass(U6CannedAI.self) }
        // Learning area: the provider without its key, and a canned AI proxy at fixture.invalid.
        let environment = ProcessInfo.processInfo.environment
        if environment["JERREADER_U6_NO_KEY"] == "1" { credentials.values.removeAll() }
        if environment["JERREADER_U6_PROXY"] == "1" { URLProtocol.registerClass(U6CannedProxy.self) }
        return (defaults, credentials)
    }()

    // MARK: Backup page (no real folder is read or written)

    static var backups: [LibraryBackupArchiveInfo]? {
        current?.backups.map { row in
            let s = row.iosSummary
            return LibraryBackupArchiveInfo(
                url: URL(fileURLWithPath: "/u6-shots/\(row.iosName)"), createdAt: date(row.createdAt),
                appVersion: "3.0.0", appBuild: "96",
                scopes: Set(row.scopes.compactMap { LibraryBackupScope(rawValue: $0) }),
                summary: LibraryBackupSummary(books: s.books, bookmarks: s.bookmarks, annotations: s.annotations,
                    favorites: s.favorites, words: s.words, grammarNotes: s.grammarNotes),
                fileSize: row.sizeBytes)
        }
    }

    /// What 立即备份 answers with when the test asks for the done or the failed box.
    static var backupResult: Seed.Message? {
        switch ProcessInfo.processInfo.environment["JERREADER_U6_BACKUP"] {
        case "done": current?.backupDone
        case "failed": current?.backupFailed
        default: nil
        }
    }

    static func failReaderDefaultsIfRequested() throws {
        if current != nil && ProcessInfo.processInfo.environment["JERREADER_U6_FAIL_DEFAULTS"] == "1" {
            throw CocoaError(.fileWriteUnknown)
        }
    }

    // MARK: Library and learning rows

    private static func date(_ text: String) -> Date {
        guard let value = ISO8601DateFormatter().date(from: text) else { fatalError("u6-shots-seed.json date \(text)") }
        return value
    }

    private static func json(_ locator: Seed.Locator?) -> String? {
        guard let locator else { return nil }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return (try? encoder.encode(locator)).map { String(decoding: $0, as: UTF8.self) }
    }

    private static func defaultLocator(_ progress: Double) -> String {
        json(Seed.Locator(href: "fixture-chapter.xhtml", type: "application/xhtml+xml",
                          locations: .init(progression: progress))) ?? "{}"
    }

    #if targetEnvironment(simulator)
    // Files does not expose the app's Documents folder when opening in place is off.
    // Hand back only a named synthetic input from this run's temporary directory.
    private(set) static var pickedComic: URL?
    private(set) static var brokenPicture: URL?

    static func holds(_ state: String) -> Bool {
        current != nil && ProcessInfo.processInfo.environment["JERREADER_U6_HOLD"] == state
    }
    #endif

    static func seed(_ context: ModelContext) throws {
        guard let seed = current else { return }
        #if targetEnvironment(simulator)
        if ProcessInfo.processInfo.environment["JERREADER_U6_VERIFY_ORDER"] == "1" {
            // Use the app's zh_CN launch locale, not the XCTest runner's locale.
            let titles = ["随笔", "教材", "小说", "あさ", "カメラ", "Apple", "Zebra", "第2卷", "第10卷"]
            let sorted = titles.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
            print("U6 localizedStandardCompare", Locale.current.identifier, sorted)
            guard sorted == ["第2卷", "第10卷", "教材", "随笔", "小说", "Apple", "Zebra", "あさ", "カメラ"] else {
                throw NSError(domain: "U6.ShelfOrder", code: 1,
                              userInfo: [NSLocalizedDescriptionKey: sorted.joined(separator: "、")])
            }
        }
        // Create the folder bookmark in the app that resolves it. A bookmark created
        // relative to the UI runner's sandbox can be stale in the app's sandbox.
        let preferences = UserDefaults.standard
        if let path = preferences.string(forKey: "jerreader.u6FixtureFolder") {
            let root = URL(fileURLWithPath: path, isDirectory: true).resolvingSymlinksInPath()
            let parent = root.deletingLastPathComponent()
            guard root.lastPathComponent == "root", parent.lastPathComponent.hasPrefix("u6-home-"),
                  UUID(uuidString: String(parent.lastPathComponent.dropFirst("u6-home-".count))) != nil,
                  parent.deletingLastPathComponent().lastPathComponent == "tmp" else {
                throw CocoaError(.fileReadInvalidFileName)
            }
            let data = try root.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil,
                                             relativeTo: nil)
            preferences.register(defaults: ["library.authorizedDirectory": data])
            switch ProcessInfo.processInfo.environment["JERREADER_U6_DOCUMENT"] {
            case "comic":
                // Model an earlier conversion that kept pages 1 and 2 only. Its source
                // fingerprint is of the original EPUB, as it is for a real conversion.
                let source = root.appendingPathComponent("06 夏の画帖.epub")
                pickedComic = source
                let hash = SHA256.hash(data: try Data(contentsOf: source)).map { String(format: "%02x", $0) }.joined()
                let file = UUID().uuidString.lowercased() + "-converted.cbz"
                let target = try LibraryPaths.bookURL(fileName: file)
                try FileManager.default.copyItem(at: parent.appendingPathComponent("legacy.cbz"), to: target)
                context.insert(BookRecord(id: UUID(uuidString: "00000000-0000-4000-8000-000000000099")!,
                                          title: "夏の画帖", author: "未知作者", language: "ja", sourceFormat: "comic",
                                          localFileName: file, fileFingerprint: hash))
            case "broken": brokenPicture = parent.appendingPathComponent("u6-broken.png")
            default: break
            }
        }
        #endif
        let now = Date()

        var books: [UUID: BookRecord] = [:]
        for (index, row) in seed.books.enumerated() {
            let comic = row.format == "comic"
            let record = BookRecord(
                id: row.id, title: row.title, author: row.author, language: row.language, sourceFormat: row.format,
                localFileName: "u6-\(index).\(comic ? "cbz" : row.format)", fileFingerprint: "u6-\(index)",
                importedAt: date(row.addedAt), lastOpenedAt: row.openedAt.map(date), lastReadProgress: row.progress,
                totalReadingSeconds: row.readingSeconds, category: row.category, series: row.series, tags: row.tags)
            var days: [String: ReadingDay] = [:]
            for day in seed.readingDays where day.book == row.id {
                let key = ReadingActivity.key(now.addingTimeInterval(-Double(day.daysAgo) * 86_400))
                days[key] = ReadingDay(seconds: day.seconds, queries: day.queries)
            }
            if !days.isEmpty { record.activityData = try JSONEncoder().encode(ReadingActivity(days: days)) }
            context.insert(record)
            books[row.id] = record
        }

        #if targetEnvironment(simulator)
        if ProcessInfo.processInfo.environment["JERREADER_U6_BATCH_500"] == "1" {
            // Only the in-memory book list used by the batch sheet is enlarged.
            let count = seed.books.filter { $0.format != "comic" }.count
            for index in count..<500 {
                context.insert(BookRecord(
                    id: UUID(), title: "样例小说 \(index + 1)", author: "读鼠", language: "zh-Hans",
                    sourceFormat: "epub", localFileName: "u6-batch-\(index).epub",
                    fileFingerprint: "u6-batch-\(index)", importedAt: now.addingTimeInterval(-Double(index))))
            }
        }
        #endif

        var words: [String: WordLookupRecord] = [:]
        for row in seed.words {
            let record = WordLookupRecord(
                explanation: WordExplanation(surfaceForm: row.surface, lemma: row.surface, reading: row.reading,
                    language: .japanese, partOfSpeech: nil, definitions: [row.meaning], usageNote: nil,
                    sentenceContext: row.sentence),
                sourceBookID: row.book, sourceBookTitle: books[row.book]?.title, createdAt: date(row.at),
                lastLookedUpAt: date(row.at), isFavorite: row.favorite, isInHistory: true)
            if let review = row.review {
                var state = WordReviewState()
                state.step = review.step
                if let due = review.dueAt { state.dueAt = date(due) }
                state.mark = review.mark
                state.answers = review.answers.map { ReviewAnswer(at: date($0.at), known: $0.known, bookID: $0.book) }
                record.reviewData = try JSONEncoder().encode(state)
            }
            context.insert(record)
            words[row.surface] = record
        }
        for row in seed.encounters {
            guard let word = words[row.word], let book = books[row.book] else { continue }
            let key = WordEncounterRules.key(lookupKey: word.lookupKey, bookID: row.book.uuidString,
                                             pageIndex: row.page, sentence: row.sentence)
            let record = WordEncounterRecord(
                id: row.id, encounterKey: key, lookupKey: word.lookupKey, bookID: row.book, bookTitle: book.title,
                sourceKind: book.format == .comic ? .comic : .book, isSoundEffect: row.sound, sentence: row.sentence,
                surface: row.surface, translation: row.translation, locatorJSON: json(row.locator), pageIndex: row.page,
                regionJSON: row.region?.jsonString, cropFileName: try row.crop.map(crop), at: date(row.at))
            record.seenCount = row.seen
            context.insert(record)
        }

        for (index, row) in seed.sentences.enumerated() {
            let at = date(row.at)
            let record = TranslationFavoriteRecord(
                favoriteKey: row.key, sourceText: row.source, translatedText: row.translation,
                sourceLanguage: LanguageCode(rawValue: row.language ?? "ja") ?? .japanese,
                targetLanguage: .simplifiedChinese, providerIdentifier: "offline", bookID: row.book,
                bookTitle: books[row.book]?.title, locatorJSON: json(row.locator) ?? defaultLocator(0.4 + Double(index) / 100),
                createdAt: at, updatedAt: at)
            if let answer = row.practiceAnswer, let prompt = row.practicePrompt {
                record.practiceData = try JSONEncoder().encode(SentencePractice(answer: answer, prompt: prompt))
            }
            if row.comic {
                record.sourceKindRawValue = LearningSourceKind.comic.rawValue
                record.pageIndex = row.page
                record.regionJSON = row.region?.jsonString
                record.cropFileName = try row.crop.map(crop)
            }
            context.insert(record)
        }

        for row in seed.grammar {
            context.insert(GrammarNoteRecord(GrammarNoteDraft(
                id: row.id, title: row.title, sentence: row.sentence, explanation: row.explanation,
                language: row.language, tags: row.tags, bookID: row.book, bookTitle: books[row.book]?.title,
                locatorJSON: defaultLocator(0.4), updatedAt: date(row.at))))
        }
        for row in seed.bookmarks {
            context.insert(ReadingBookmarkRecord(
                id: row.id, bookmarkKey: "u6-" + row.id.uuidString, bookID: row.book,
                bookTitle: books[row.book]?.title ?? "", locatorJSON: defaultLocator(row.progress),
                chapterTitle: row.chapter, excerpt: row.excerpt, progress: row.progress, createdAt: date(row.at)))
        }
        for row in seed.annotations {
            context.insert(ReadingAnnotationRecord(
                id: row.id, annotationKey: "u6-" + row.id.uuidString, bookID: row.book,
                bookTitle: books[row.book]?.title ?? "", locatorJSON: defaultLocator(row.progress),
                selectedText: row.text, noteText: row.note,
                color: ReadingAnnotationColor(rawValue: row.color) ?? .yellow, chapterTitle: row.chapter,
                progress: row.progress, createdAt: date(row.at), updatedAt: date(row.at)))
        }
        for row in seed.readSentences {
            context.insert(ReadSentenceRecord(
                id: row.id, sentenceKey: ReadSentenceRules.key(bookID: row.book.uuidString, pageIndex: nil, text: row.source),
                bookID: row.book, bookTitle: books[row.book]?.title, sourceText: row.source,
                translatedText: row.translation, sourceLanguage: row.language, targetLanguage: "zh-Hans",
                providerIdentifier: "offline", locatorJSON: defaultLocator(0.4), at: date(row.at)))
        }
        for row in seed.translationCache {
            context.insert(TranslationCacheRecord(
                cacheKey: row.key, sourceText: row.source, translatedText: row.translation,
                sourceLanguage: LanguageCode(rawValue: row.language) ?? .japanese, targetLanguage: .simplifiedChinese,
                providerIdentifier: "offline", providerVersion: "1", createdAt: date(row.at), lastAccessedAt: date(row.at)))
        }

        let set = QuizSetRecord(id: seed.quiz.setId, at: date(seed.quiz.createdAt))
        set.scopeJson = #"{"type":"word_meaning"}"#
        set.status = "done"
        set.questionCount = seed.quiz.questions.count
        set.prepared = true
        set.providerId = seed.provider.id
        set.model = seed.provider.models.first
        set.finishedAt = date(seed.quiz.finishedAt)
        context.insert(set)
        for (position, row) in seed.quiz.questions.enumerated() {
            let question = QuizQuestionRecord(id: row.id, setId: set.id, at: date(seed.quiz.createdAt))
            question.position = position
            question.type = "word_meaning"
            question.sentenceKey = row.sentenceKey
            let payload: [String: Any] = ["type": "word_meaning", "prompt": row.prompt, "sentence": row.sentence,
                "options": row.options, "answer": row.answer, "y": row.y ?? ""]
            question.payloadJson = String(decoding: try JSONSerialization.data(withJSONObject: payload, options: [.sortedKeys]), as: UTF8.self)
            question.questionHash = "u6-\(position)"
            question.status = "answered"
            context.insert(question)
            let answer = QuizAnswerRecord(id: row.answerId, questionId: row.id, setId: set.id, at: date(seed.quiz.finishedAt))
            answer.correct = row.correct
            answer.grade = row.correct ? "known" : "unknown"
            answer.chosenJson = "[\(row.chosen)]"
            context.insert(answer)
        }

        let noUsage = ProcessInfo.processInfo.environment["JERREADER_U6_NO_USAGE"] == "1"
        for row in noUsage ? [] : seed.usageDays {
            let day = AIUsageDay.key(for: now.addingTimeInterval(-Double(row.daysAgo) * 86_400))
            let record = AIUsageDayRecord(day: day, providerID: row.provider, model: row.model, feature: row.feature)
            record.requests = row.requests
            record.failures = row.failures
            record.estimates = row.estimated
            record.inputTokens = row.input
            record.cachedInputTokens = row.cached
            record.outputTokens = row.output
            record.reasoningTokens = row.reasoning
            context.insert(record)
        }
        for row in noUsage ? [] : seed.usageEvents {
            context.insert(AIUsageDetailRecord(AIUsageRecord(
                date: now.addingTimeInterval(-Double(row.minutesAgo) * 60),
                feature: AIUsageFeature(rawValue: row.feature) ?? .translate, providerID: row.provider, model: row.model,
                inputTokens: row.input, cachedInputTokens: row.cached, outputTokens: row.output,
                reasoningTokens: row.reasoning ?? 0, estimated: row.estimated, succeeded: row.success)))
        }
        try context.save()
    }

    /// A comic balloon drawn as a JPEG in the learning media folder.
    private static func crop(_ text: String) throws -> String {
        let size = CGSize(width: 320, height: 180)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: size, format: format).image { renderer in
            UIColor(white: 0.93, alpha: 1).setFill()
            renderer.fill(CGRect(origin: .zero, size: size))
            UIColor.white.setFill()
            UIColor.black.setStroke()
            let bubble = UIBezierPath(ovalIn: CGRect(x: 30, y: 24, width: 260, height: 132))
            bubble.lineWidth = 3
            bubble.fill()
            bubble.stroke()
            let paragraph = NSMutableParagraphStyle()
            paragraph.alignment = .center
            (text as NSString).draw(in: CGRect(x: 40, y: 70, width: 240, height: 50), withAttributes:
                [.font: UIFont.boldSystemFont(ofSize: 26), .foregroundColor: UIColor.black, .paragraphStyle: paragraph])
        }
        guard let data = image.jpegData(compressionQuality: 0.8) else { throw CocoaError(.fileWriteUnknown) }
        return try LearningMediaStore.shared.write(data)
    }
}

/// 3.0.0 U6, the AI 大模型 pages. With JERREADER_U6_AI set (the HTTP status to answer with) every request of
/// this launch is answered by `U6CannedAI`, so none reaches a network, the ChatGPT plan's keychain item is
/// neither read nor written, and 登录 ends at once with an account that is not real.
enum U6AI {
    private static func value(_ key: String) -> String? {
        let process = ProcessInfo.processInfo
        guard process.arguments.contains("--jerreader-learning-ui-fixture") else { return nil }
        return process.environment[key]
    }

    static var status: Int? { value("JERREADER_U6_AI").flatMap(Int.init) }
    static var isOn: Bool { status != nil }
    /// "extra", "extra-active", "plan", "plan-active" or "plan-out": what stands beside the seed's provider.
    static var variant: String? { value("JERREADER_U6_AI_SET") }

    static func install(_ configuration: URLSessionConfiguration) {
        if isOn { configuration.protocolClasses = [U6CannedAI.self] }
    }

    static let planAccount = ChatGPTPlanAccount(email: "reader@example.com", planType: "plus")
    static let planModels = [ChatGPTPlanModel(slug: "gpt-6.1-sol", displayName: "GPT-6.1 Sol"),
                             ChatGPTPlanModel(slug: "gpt-6-luna", displayName: "GPT-6 Luna")]

    static var planCredential: ChatGPTPlanCredential? {
        guard isOn, variant == "plan" || variant == "plan-active" else { return nil }
        return ChatGPTPlanCredential(
            clientID: "u6-client", accessToken: "u6-fake-access", refreshToken: "u6-fake-refresh", idToken: nil,
            expiresAt: Date(timeIntervalSinceNow: 30 * 86_400), email: planAccount.email,
            planType: planAccount.planType, signedInAt: Date())
    }
}

/// The same answers as Android's U6AIModelsShotsTest gives.
final class U6CannedAI: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool {
        U6AI.isOn && ["http", "https"].contains(request.url?.scheme ?? "")
    }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        guard let url = request.url, let status = U6AI.status else { return }
        let refused = #"{"error":{"message":"Incorrect API key provided.","type":"invalid_request_error"}}"#
        let answer: (Int, String)
        if url.path.hasSuffix("/user/balance") {
            answer = (200, #"{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"23.45","granted_balance":"0.00","topped_up_balance":"23.45"}]}"#)
        } else if url.path.hasSuffix("/models") {
            let ids = url.host == "api.openai.com" ? ["gpt-6.1-sol", "gpt-6-luna"] : ["demo-mini", "demo-pro", "demo-lite"]
            let rows = ids.map { #"{"id":"\#($0)","visibility":"list"}"# }.joined(separator: ",")
            answer = (status, status == 200 ? #"{"data":[\#(rows)]}"# : refused)
        } else if url.path.hasSuffix("/chat/completions") {
            answer = (status, status == 200
                ? #"{"choices":[{"index":0,"message":{"role":"assistant","content":"你好。"},"finish_reason":"stop"}]}"#
                : refused)
        } else {
            answer = (404, "{}")
        }
        guard let response = HTTPURLResponse(url: url, statusCode: answer.0, httpVersion: "HTTP/1.1",
                                             headerFields: ["Content-Type": "application/json"]) else { return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(answer.1.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

/// The AI proxy's two answers (the same strings as Android's fake service), so that the translate page shows a
/// translation and an analysis with no network. Only `URLSession.shared` asks it; only the proxy route uses that.
private final class U6CannedProxy: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "fixture.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        // Only a translation carries an idempotency key.
        let body = request.value(forHTTPHeaderField: "X-Jerreader-Idempotency-Key") != nil
            ? #"{"translatedText":"雨停了就去散步吧。"}"#
            : #"{"explanation":"「やんだら」是「やむ」的た形加「ら」，表示雨停以后。「散歩に行こう」是提议一起去散步。"}"#
        guard let url = request.url, let response = HTTPURLResponse(
            url: url, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])
        else { return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}
#endif

#if DEBUG && targetEnvironment(simulator)
/// The isolated menu check only. Never record the responder's value or any input.
@MainActor
private enum U6KeyboardProbe {
    static var observer: NSObjectProtocol?
    static var responderType: String?
    static let url = FileManager.default.temporaryDirectory.appendingPathComponent("u6-menu-focus.txt")

    static func start() {
        try? "menu probe started\n".write(to: url, atomically: true, encoding: .utf8)
        observer = NotificationCenter.default.addObserver(
            forName: UIResponder.keyboardDidShowNotification, object: nil, queue: .main
        ) { _ in
            MainActor.assumeIsolated {
                logResponder()
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { logResponder() }
            }
        }
    }

    static func logResponder() {
        responderType = nil
        UIApplication.shared.sendAction(#selector(UIResponder.u6CaptureResponder(_:)), to: nil, from: nil, for: nil)
        let line = "U6 keyboard visible, first responder = " + (responderType ?? "unresolved")
        NSLog("%@", line)
        let previous = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
        try? (previous + line + "\n").write(to: url, atomically: true, encoding: .utf8)
    }
}

private extension UIResponder {
    @objc func u6CaptureResponder(_ sender: Any?) {
        U6KeyboardProbe.responderType = String(reflecting: type(of: self))
    }
}
#endif
