import SwiftData
import XCTest
@testable import Jerreader

// 2.10.0 (R3 batch 1): Schema V5 (the nine learning tables), the read-sentence
// store, the explanation store, the task queue, the structured caller and the
// backup arrays. The pure rules are in the host suites `learning-foundation`
// and `r3-logic`; these need SwiftData and the app's services, so they run on a
// simulator (not run in the r3a copy: merged first, run by the host).

private final class FoundationUsageSpy: AIUsageRecording, @unchecked Sendable {
    private let lock = NSLock()
    private var kept: [AIUsageRecord] = []
    var records: [AIUsageRecord] { lock.withLock { kept } }
    func record(_ record: AIUsageRecord) { lock.withLock { kept.append(record) } }
}

private struct LearningPlanFixture: ChatGPTPlanCredentialStoring {
    func load() throws -> ChatGPTPlanCredential? {
        ChatGPTPlanCredential(clientID: "sample", accessToken: "access", refreshToken: "refresh", idToken: nil,
                              expiresAt: Date().addingTimeInterval(3600), email: "reader@example.test",
                              planType: "plus", signedInAt: Date())
    }
    func save(_ credential: ChatGPTPlanCredential?) throws {}
}

private final class FoundationScriptedClient: BackendTranslationHTTPClient, ChatGPTPlanHTTPClient, @unchecked Sendable {
    struct Reply {
        var status = 200
        var body: String
        var cancelled = false
    }
    private let lock = NSLock()
    private var replies: [Reply]
    private var sent: [URLRequest] = []
    init(_ replies: [Reply]) { self.replies = replies }
    var requests: [URLRequest] { lock.withLock { sent } }

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let reply = lock.withLock { () -> Reply in
            sent.append(request)
            return replies.count > 1 ? replies.removeFirst() : replies[0]
        }
        if reply.cancelled { throw CancellationError() }
        let http = HTTPURLResponse(url: request.url!, statusCode: reply.status, httpVersion: "HTTP/1.1", headerFields: nil)!
        return (Data(reply.body.utf8), http)
    }
}

@MainActor
final class LearningFoundationStoreTests: XCTestCase {
    private var held: [ModelContainer] = []

    private func makeContext() throws -> ModelContext {
        let schema = Schema(versionedSchema: JerreaderSchemaV7.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        held.append(container)
        return container.mainContext
    }

    // MARK: migration

    func testV5SnapshotUpgradeAndRollback() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let original = dir.appendingPathComponent("original")
        let copy = dir.appendingPathComponent("upgrade")
        let rollback = dir.appendingPathComponent("rollback")
        let fm = FileManager.default
        try fm.createDirectory(at: original, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: dir) }
        let old = Schema(versionedSchema: JerreaderSchemaV5.self)
        func open(_ folder: URL, _ schema: Schema) throws -> ModelContainer {
            let config = ModelConfiguration(schema: schema, url: folder.appendingPathComponent("test.store"))
            return try ModelContainer(for: schema, configurations: [config])
        }
        let id = UUID()
        try autoreleasepool {
            let db = try open(original, old)
            db.mainContext.insert(ReadSentenceRecord(sentenceKey: "s", bookID: id, bookTitle: "A",
                sourceText: "原文", translatedText: "译文", sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "p"))
            db.mainContext.insert(TranslationCacheRecord(cacheKey: "x", sourceText: "原文", translatedText: "译文",
                sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "p", providerVersion: "v"))
            try db.mainContext.save()
        }
        let snapshot = try fm.contentsOfDirectory(at: original, includingPropertiesForKeys: nil)
            .filter { !$0.hasDirectoryPath }
        let bytes = try snapshot.map { try Data(contentsOf: $0) }
        try fm.copyItem(at: original, to: copy)
        let v7 = Schema(versionedSchema: JerreaderSchemaV7.self)
        let upgraded = try ModelContainer(for: v7, migrationPlan: JerreaderMigrationPlan.self,
            configurations: [ModelConfiguration(schema: v7, url: copy.appendingPathComponent("test.store"))])
        let context = upgraded.mainContext
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<AIUsageEventSupplement>()), 0)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<AIUsageDaySupplement>()), 0)
        try LearningUpgrade.run(in: context)
        try LearningUpgrade.run(in: context)
        XCTAssertEqual(try LearningUpgrade.link("cache:x:s", in: context)?.value, "s")
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningLink>()), 2)
        XCTAssertEqual(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).first?.bookID, id)
        context.insert(LearningReceipt(key: "interrupted", applied: 3))
        context.rollback()
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningReceipt>()), 0)
        try fm.copyItem(at: original, to: rollback)
        let restored = try open(rollback, old)
        XCTAssertEqual(try restored.mainContext.fetch(FetchDescriptor<ReadSentenceRecord>()).first?.bookID, id)
        XCTAssertEqual(try snapshot.map { try Data(contentsOf: $0) }, bytes)
    }

    func testV4StoreOpensAsV7WithTheNewTablesEmpty() throws {
        let workspace = FileManager.default.temporaryDirectory
            .appendingPathComponent("LearningFoundationMigration-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: workspace) }
        let url = workspace.appendingPathComponent("v4.store")
        let bookID: UUID
        do {
            let schema = Schema(versionedSchema: JerreaderSchemaV4.self)
            let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, url: url)])
            let book = BookRecord(title: "雪国", author: "川端康成", localFileName: "a.epub", fileFingerprint: "migration-v4")
            bookID = book.id
            container.mainContext.insert(book)
            container.mainContext.insert(AIUsageDayRecord(day: "2026-12-09", providerID: "deepSeek", model: "m", feature: "translate"))
            try container.mainContext.save()
        }
        let schema = Schema(versionedSchema: JerreaderSchemaV7.self)
        let upgraded = try ModelContainer(
            for: schema, migrationPlan: JerreaderMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, url: url)]
        )
        held.append(upgraded)
        let context = upgraded.mainContext
        XCTAssertEqual(try context.fetch(FetchDescriptor<BookRecord>()).first?.id, bookID)
        XCTAssertEqual(try context.fetch(FetchDescriptor<AIUsageDayRecord>()).count, 1)
        XCTAssertTrue(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).isEmpty)
        XCTAssertTrue(try context.fetch(FetchDescriptor<LearningItemRecord>()).isEmpty)
        XCTAssertTrue(try context.fetch(FetchDescriptor<LearningTaskRecord>()).isEmpty)
        XCTAssertTrue(try context.fetch(FetchDescriptor<FSRSStateRecord>()).isEmpty)
        // The new tables take rows.
        context.insert(ReadSentenceRecord(
            sentenceKey: "k", bookID: bookID, bookTitle: "雪国", sourceText: "猫", translatedText: "cat",
            sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "p"
        ))
        context.insert(FSRSStateRecord(itemKind: "word", itemKey: "ja|猫"))
        // 2.10.0 R3 第一组补齐: itemKind "grammar" is only a new value of the same column.
        context.insert(FSRSStateRecord(itemKind: FSRSRows.grammar, itemKey: "grammar|ja|〜ながら"))
        try context.save()
        XCTAssertEqual(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).count, 1)
        let grammarRows = try context.fetch(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate { $0.itemKind == "grammar" }))
        XCTAssertEqual(grammarRows.map(\.stateKey), ["grammar|grammar|ja|〜ながら"], "a grammar row takes its place beside the word rows")
        XCTAssertEqual(try context.fetch(FetchDescriptor<FSRSStateRecord>()).count, 2)
    }

    // MARK: read sentences

    func testReadSentenceIsKeptOncePerBookPageAndText() throws {
        let context = try makeContext()
        let book = UUID()
        let input = ReadSentenceInput(
            bookID: book, bookTitle: "雪国", sourceText: "猫が  好き。", translatedText: "喜欢猫。",
            sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "p"
        )
        let first = try XCTUnwrap(ReadSentenceStore.record(input, in: context))
        XCTAssertEqual(first.seenCount, 1)
        XCTAssertEqual(first.sourceText, "猫が 好き。")
        var again = input
        again.sourceText = "猫が好き。 "
        again.date = input.date.addingTimeInterval(60)
        let second = try XCTUnwrap(ReadSentenceStore.record(again, in: context))
        XCTAssertEqual(second.id, first.id)
        XCTAssertEqual(second.seenCount, 2)
        XCTAssertEqual(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).count, 1)
        // Another page of a comic is another sentence; so is another book.
        var page = input
        page.pageIndex = 2
        page.sourceKind = .comic
        XCTAssertNotNil(ReadSentenceStore.record(page, in: context))
        var other = input
        other.bookID = UUID()
        XCTAssertNotNil(ReadSentenceStore.record(other, in: context))
        XCTAssertEqual(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).count, 3)
        // Nothing to keep, nothing written.
        var empty = input
        empty.translatedText = "  "
        XCTAssertNil(ReadSentenceStore.record(empty, in: context))
        context.insert(FSRSStateRecord(itemKind: "direct", itemKey: input.practiceKey))
        context.insert(FSRSStateRecord(itemKind: "direct", itemKey: other.practiceKey))
        context.insert(FSRSStateRecord(itemKind: "word", itemKey: "ja|雨"))
        try context.save()
        try ReadSentenceStore.clear(bookID: book, in: context)
        XCTAssertEqual(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).count, 1)
        XCTAssertEqual(try context.fetch(FetchDescriptor<FSRSStateRecord>()).filter { $0.itemKind == "direct" }.map(\.itemKey), [other.practiceKey])
        try ReadSentenceStore.clear(in: context)
        XCTAssertEqual(try context.fetch(FetchDescriptor<FSRSStateRecord>()).map(\.itemKind), ["word"])
        XCTAssertTrue(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).isEmpty)
    }

    // MARK: explanation results

    func testExplanationResultsAreKeptInTheCacheTableApartFromTranslations() throws {
        let context = try makeContext()
        let identity = "identity-1"
        XCTAssertNil(ExplanationResultStore.result(forIdentity: identity, in: context))
        let result = ContextExplanationResult(explanation: "です体の丁寧な言い方。", providerIdentifier: "direct-ai-deepSeek", providerVersion: "v1")
        ExplanationResultStore.store(result, identity: identity, focusedText: "ですます", sourceLanguage: .japanese, responseLanguage: .simplifiedChinese, in: context)
        let back = try XCTUnwrap(ExplanationResultStore.result(forIdentity: identity, in: context))
        XCTAssertEqual(back, result)
        let row = try XCTUnwrap(context.fetch(FetchDescriptor<TranslationCacheRecord>()).first)
        XCTAssertTrue(row.providerVersion.hasSuffix(ExplanationResultStore.versionSuffix))
        // A translation of the same text under the same provider is not this row.
        let store = TranslationCacheStore(modelContext: context)
        XCTAssertNil(store.result(for: "ですます", sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "direct-ai-deepSeek", providerVersion: "v1"))
    }

    // MARK: task queue

    func testReopeningAQueuedOrRunningManualActionDoesNotSubmitItAgain() async throws {
        let context = try makeContext()
        let queue = LearningTaskQueue(context: context, settings: { LearningSettings() }, onWiFi: { true })
        for kind in [LearningTaskKind.organize, .quizPrepare] {
            let key = kind.rawValue + "|same-selection"
            func request() -> LearningTaskRecord? {
                queue.enqueue(kind: kind, dedupeKey: key, auto: false, requeueFinished: true)
            }
            let original = try XCTUnwrap(request())
            XCTAssertTrue(request() === original)
            var calls = 0
            let result = await queue.runNext { running in
                calls += 1
                XCTAssertTrue(running === original)
                XCTAssertTrue(request() === original)
                XCTAssertEqual(running.state, "running")
            }
            XCTAssertEqual(result, .ran(kind: kind.rawValue, state: .succeeded))
            let next = await queue.runNext { _ in calls += 1 }
            XCTAssertEqual(next, .nothingQueued)
            XCTAssertEqual(calls, 1)
        }
    }

    func testQueueWaitsForExplicitRetryAfterAFailure() async throws {
        let context = try makeContext()
        var settings = LearningSettings()
        settings.wifiOnly = false
        let queue = LearningTaskQueue(context: context, settings: { settings }, onWiFi: { true })
        let task = try XCTUnwrap(queue.enqueue(kind: .organize, dedupeKey: "organize|d1", auto: false))
        XCTAssertTrue(queue.enqueue(kind: .organize, dedupeKey: "organize|d1", auto: false) === task, "the same key is not queued twice")
        var runs = 0
        let first = await queue.runNext { _ in runs += 1; throw LearningTaskQueue.Failure(category: "http-500") }
        XCTAssertEqual(first, .ran(kind: "organize", state: .failed))
        XCTAssertEqual(task.lastError, "http-500")
        let second = await queue.runNext { _ in runs += 1; throw LearningTaskQueue.Failure(category: "http-500") }
        XCTAssertEqual(second, .nothingQueued)
        XCTAssertEqual(runs, 1)
        // Asked for again by hand, it runs and succeeds.
        queue.enqueue(kind: .organize, dedupeKey: "organize|d1", auto: false, requeueFinished: true)
        let third = await queue.runNext { _ in }
        XCTAssertEqual(third, .ran(kind: "organize", state: .succeeded))
    }

    func testQueueIsHeldByThePauseTheNetworkAndTheCap() async throws {
        let context = try makeContext()
        var settings = LearningSettings()
        var wifi = true
        let queue = LearningTaskQueue(context: context, settings: { settings }, onWiFi: { wifi })
        queue.enqueue(kind: .quizPrepare, dedupeKey: "prep", auto: true)
        settings.queuePaused = true
        var ran = 0
        let paused = await queue.runNext { _ in ran += 1 }
        XCTAssertEqual(paused, .held(.paused))
        settings.queuePaused = false
        wifi = false
        let offWiFi = await queue.runNext { _ in ran += 1 }
        XCTAssertEqual(offWiFi, .held(.needsWiFi))
        wifi = true
        // Today's tokens (all features) reach the cap: the automatic task waits.
        let day = AIUsageDay.key(for: Date())
        let usage = AIUsageDayRecord(day: day, providerID: "p", model: "m", feature: "organize")
        usage.inputTokens = 150_000
        usage.outputTokens = 60_000
        context.insert(usage)
        try context.save()
        XCTAssertEqual(LearningUsageToday.tokens(in: context), 210_000)
        let capped = await queue.runNext { _ in ran += 1 }
        XCTAssertEqual(capped, .held(.heldByCap))
        XCTAssertEqual(ran, 0)
        // A manual task is not held by the cap.
        queue.enqueue(kind: .grade, dedupeKey: "grade-now", auto: false)
        let manual = await queue.runNext { _ in ran += 1 }
        XCTAssertEqual(manual, .ran(kind: "grade", state: .succeeded))
    }

    func testAnUnknownResultNeverResends() throws {
        let context = try makeContext()
        let queue = LearningTaskQueue(context: context)
        let task = try XCTUnwrap(queue.enqueue(kind: .organize, dedupeKey: "x", auto: true))
        task.state = LearningTaskState.running.rawValue
        try context.save()
        queue.recoverInterrupted()
        XCTAssertEqual(task.state, LearningTaskState.failed.rawValue)
        XCTAssertEqual(task.lastError, "interrupted")
    }

    // MARK: backup

    func testBackupArraysRoundTripAndKeepTheBookAcrossARemap() throws {
        let source = try makeContext()
        let oldBook = UUID()
        ReadSentenceStore.record(ReadSentenceInput(
            bookID: oldBook, bookTitle: "雪国", sourceText: "猫が好き。", translatedText: "喜欢猫。",
            sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "p"
        ), in: source)
        let sentence = try XCTUnwrap(source.fetch(FetchDescriptor<ReadSentenceRecord>()).first)
        source.insert(LearningItemRecord(itemKey: "word|ja|猫", kind: "word", language: "ja", canonical: "猫"))
        source.insert(LearningItemSourceRecord(itemKey: "word|ja|猫", sentenceKey: sentence.sentenceKey, fragment: "猫"))
        source.insert(GrammarLevelCacheRecord(grammarKey: "ja|〜うちに", level: "N3"))
        let set = QuizSetRecord()
        source.insert(set)
        let question = QuizQuestionRecord(setId: set.id)
        question.sentenceKey = sentence.sentenceKey
        source.insert(question)
        source.insert(QuizAnswerRecord(questionId: question.id, setId: set.id))
        source.insert(FSRSStateRecord(itemKind: "word", itemKey: "ja|猫"))
        source.insert(FSRSStateRecord(itemKind: FSRSRows.grammar, itemKey: "grammar|ja|〜ながら"))
        try source.save()

        let exported = try LibraryBackupLearningFoundation.export(from: source)
        XCTAssertFalse(exported.isEmpty)
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let carried = try decoder.decode(BackupLearningFoundation.self, from: encoder.encode(exported))

        let target = try makeContext()
        let newBook = UUID()
        let added = try LibraryBackupLearningFoundation.merge(carried, bookIDMap: [oldBook: newBook], into: target)
        XCTAssertEqual(added, 9)
        let restored = try XCTUnwrap(target.fetch(FetchDescriptor<ReadSentenceRecord>()).first)
        XCTAssertEqual(restored.bookID, newBook)
        XCTAssertEqual(restored.sentenceKey, ReadSentenceRules.key(bookID: newBook.uuidString, pageIndex: nil, text: "猫が好き。"))
        XCTAssertNotEqual(restored.sentenceKey, sentence.sentenceKey)
        // The sources and the question follow the new key.
        XCTAssertEqual(try target.fetch(FetchDescriptor<LearningItemSourceRecord>()).first?.sentenceKey, restored.sentenceKey)
        XCTAssertEqual(try target.fetch(FetchDescriptor<QuizQuestionRecord>()).first?.sentenceKey, restored.sentenceKey)
        XCTAssertEqual(try target.fetch(FetchDescriptor<FSRSStateRecord>(predicate: #Predicate { $0.itemKind == "grammar" })).count, 1, "the grammar row travels in the backup")
        // Restoring again adds nothing.
        XCTAssertEqual(try LibraryBackupLearningFoundation.merge(carried, bookIDMap: [oldBook: newBook], into: target), 0)
    }

    func testAnOlderArchiveWithoutTheArraysStillDecodes() throws {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let json = #"{"books":[],"bookmarks":[],"annotations":[],"favorites":[],"words":[]}"#
        let records = try decoder.decode(BackupRecords.self, from: Data(json.utf8))
        XCTAssertNil(records.readSentences)
        XCTAssertTrue(records.learningFoundation.isEmpty)
    }

    // MARK: structured caller

    private func caller(
        _ style: AIAPIStyle, replies: [FoundationScriptedClient.Reply], spy: FoundationUsageSpy
    ) -> (AIStructuredCaller, FoundationScriptedClient) {
        let client = FoundationScriptedClient(replies)
        let endpoint = style == .geminiNative
            ? "https://api.example.test/v1beta" : "https://api.example.test/v1/chat/completions"
        let configuration = DirectAITranslationConfiguration(
            provider: .deepSeek, endpoint: URL(string: endpoint)!, model: "model-x", apiKey: "test-key",
            style: style, entryID: "deepSeek"
        )
        return (AIStructuredCaller(configuration: configuration, client: client, usageRecorder: spy), client)
    }

    private func chatBody(_ answer: String) -> String {
        let escaped = answer.replacingOccurrences(of: "\"", with: "\\\"")
        return #"{"choices":[{"message":{"content":"\#(escaped)"}}],"usage":{"prompt_tokens":40,"completion_tokens":12}}"#
    }

    func testStructuredCallParsesAndCountsOneRecordPerSend() async throws {
        let spy = FoundationUsageSpy()
        let good = #"{"terms":[{"sentence":0,"surface":"猫"}]}"#
        let (caller, client) = caller(.chatCompletions, replies: [.init(body: chatBody(good))], spy: spy)
        let result = await caller.run(
            feature: .organize, system: "s", user: "u", validator: JerreaderTermsValidator(sentences: ["猫が好き。"])
        )
        XCTAssertEqual(result.outcome, .parsed)
        XCTAssertEqual(result.requestCount, 1)
        XCTAssertEqual(spy.records.count, 1)
        XCTAssertEqual(spy.records.first?.feature, .organize)
        XCTAssertEqual(spy.records.first?.inputTokens, 40)
        let request = try XCTUnwrap(client.requests.first)
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer test-key")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: try XCTUnwrap(request.httpBody)) as? [String: Any])
        XCTAssertEqual(body["stream"] as? Bool, false)
    }

    func testStructuredCallCountsCancellationAndEmptyContentIndependently() async throws {
        let spy = FoundationUsageSpy()
        let empty = #"{"choices":[],"usage":{"total_tokens":87}}"#
        let (service, client) = caller(.chatCompletions, replies: [
            .init(body: empty), .init(body: "", cancelled: true)
        ], spy: spy)
        for _ in 0..<2 {
            let answer = await service.run(
                feature: .organize, system: "s", user: "u", validator: JerreaderTermsValidator(sentences: ["猫。"])
            )
            XCTAssertNotEqual(answer.outcome, .parsed)
        }
        XCTAssertEqual(client.requests.count, 2)
        XCTAssertEqual(spy.records.map(\.cancelled), [false, true])
        XCTAssertEqual(spy.records.map(\.transportSucceeded), [true, false])
        XCTAssertEqual(spy.records.map(\.succeeded), [false, false])
        XCTAssertEqual(spy.records.first?.accounting.unknown, 87)
        XCTAssertEqual(spy.records.first?.estimated, false)
    }

    func testLearningStopsAtFirstPlanRefusal() async throws {
        let client = FoundationScriptedClient([.init(status: 401, body: "")])
        let spy = FoundationUsageSpy()
        let config = DirectAITranslationConfiguration(provider: .chatGPTPlan,
            endpoint: URL(string: "https://api.example.test/v1/responses")!, model: "gpt-test",
            apiKey: "chatgpt-plan", style: .responses, entryID: "chatGPTPlan")
        let caller = AIStructuredCaller(configuration: config, client: client,
            planSession: ChatGPTPlanSession(store: LearningPlanFixture(), client: client), usageRecorder: spy)
        let result = await caller.run(feature: .quiz, system: "s", user: "u", validator: JerreaderTermsValidator(sentences: ["猫が好き。"]))
        XCTAssertEqual(result.outcome, .degraded)
        XCTAssertEqual(client.requests.count, 1)
        XCTAssertEqual(spy.records.count, 1)
    }

    func testLearningCountsOneSendEvenOnBadFormat() async throws {
        let spy = FoundationUsageSpy()
        let good = #"{"terms":[{"sentence":0,"surface":"猫"}]}"#
        let (caller, client) = caller(
            .chatCompletions, replies: [.init(body: chatBody("not json")), .init(body: chatBody(good))], spy: spy
        )
        let result = await caller.run(
            feature: .quiz, system: "s", user: "u", validator: JerreaderTermsValidator(sentences: ["猫が好き。"])
        )
        XCTAssertEqual(result.outcome, .degraded)
        XCTAssertEqual(result.degradedReason, .notJSON)
        XCTAssertEqual(result.requestCount, 1)
        XCTAssertEqual(spy.records.count, 1)
        XCTAssertEqual(client.requests.count, 1)
    }

    func testStructuredCallDegradesOnAFailedRequestWithoutARetry() async throws {
        let spy = FoundationUsageSpy()
        let (caller, client) = caller(.chatCompletions, replies: [.init(status: 500, body: "{}")], spy: spy)
        let result = await caller.run(
            feature: .grading, system: "s", user: "u", validator: JerreaderTermsValidator(sentences: ["a"])
        )
        XCTAssertEqual(result.outcome, .degraded)
        XCTAssertEqual(result.degradedReason, .requestFailed)
        XCTAssertEqual(client.requests.count, 1)
        XCTAssertEqual(spy.records.count, 1)
        XCTAssertEqual(spy.records.first?.succeeded, false)
    }

    func testProxyStructuredBodyAndReplyOrder() async throws {
        let spy = FoundationUsageSpy()
        let client = FoundationScriptedClient([.init(body: #"{"answer":"{\"terms\":[{\"sentence\":0,\"surface\":\"猫\"}]}"}"#)])
        let proxy = AIStructuredProxyCaller(
            configuration: BackendTranslationConfiguration(endpoint: URL(string: "https://proxy.example.test/t")!, model: "m", accessToken: "t"),
            client: client, usageRecorder: spy
        )
        let result = await proxy.run(feature: .organize, system: "sys", user: "usr", validator: JerreaderTermsValidator(sentences: ["猫が好き。"]))
        XCTAssertEqual(result.outcome, .parsed)
        XCTAssertEqual(spy.records.count, 1)
        XCTAssertEqual(spy.records.first?.providerID, AIUsageRecord.proxyID)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: try XCTUnwrap(client.requests.first?.httpBody)) as? [String: Any])
        XCTAssertEqual(body["task"] as? String, "explain")
        XCTAssertEqual(body["analysisMode"] as? String, "structured")
        XCTAssertEqual(body["feature"] as? String, "organize")
        XCTAssertEqual(body["text"] as? String, "usr")
        XCTAssertEqual(body["prompt"] as? String, "sys")
        XCTAssertEqual(body["responseLanguage"] as? String, "zh-Hans")
        XCTAssertEqual(body["model"] as? String, "m")
    }

    func testEachFormatHasItsOwnAddressAndHeaders() throws {
        let spy = FoundationUsageSpy()
        let gemini = caller(.geminiNative, replies: [.init(body: "{}")], spy: spy).0
        let request = JerreaderStructuredRequestBuilder.request(format: .geminiNative, model: "model-x", system: "s", user: "u")
        let urlRequest = try gemini.makeRequest(request)
        XCTAssertEqual(urlRequest.url?.absoluteString, "https://api.example.test/v1beta/models/model-x:generateContent")
        XCTAssertEqual(urlRequest.value(forHTTPHeaderField: "x-goog-api-key"), "test-key")
        let anthropic = caller(.anthropicMessages, replies: [.init(body: "{}")], spy: spy).0
        let anthropicRequest = try anthropic.makeRequest(
            JerreaderStructuredRequestBuilder.request(format: .anthropicMessages, model: "model-x", system: "s", user: "u")
        )
        XCTAssertEqual(anthropicRequest.value(forHTTPHeaderField: "x-api-key"), "test-key")
        XCTAssertEqual(anthropicRequest.value(forHTTPHeaderField: "anthropic-version"), "2023-06-01")
    }
}
