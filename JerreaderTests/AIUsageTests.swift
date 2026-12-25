import SwiftData
import XCTest
@testable import Jerreader

// 2.9.0 (docs/SPEC_2.9.0.md section 5): the AI usage counting. The wire
// formats' usage, the stream option, the estimate and the balance rules are
// also read from shared/parity/ai_usage.json by the host test `ai-usage`;
// here: what each service leaves behind for each request, the store, the V3 to
// V4 migration and the balance's asking rules.

/// Keeps the records it is handed.
private final class UsageSpy: AIUsageRecording, @unchecked Sendable {
    private let lock = NSLock()
    private var kept: [AIUsageRecord] = []

    var records: [AIUsageRecord] { lock.withLock { kept } }

    func record(_ record: AIUsageRecord) {
        lock.withLock { kept.append(record) }
    }
}

/// Answers the scripted replies in turn, a line at a time for a stream and as
/// one body for `data`; the last reply repeats.
private final class ScriptedClient: BackendTranslationHTTPClient, ChatGPTPlanHTTPClient, @unchecked Sendable {
    struct Reply {
        var status = 200
        var lines: [String] = []
        /// Thrown before any response, as a dropped connection is.
        var failure: (any Error)?
        /// Thrown after the lines, as a connection that breaks mid-stream is.
        var breaksAfterLines = false

        var body: Data { Data(lines.joined(separator: "\n").utf8) }
    }

    private let lock = NSLock()
    private var replies: [Reply]
    private var sent: [URLRequest] = []

    init(_ replies: [Reply]) { self.replies = replies }

    convenience init(status: Int = 200, lines: [String]) {
        self.init([Reply(status: status, lines: lines)])
    }

    var requests: [URLRequest] { lock.withLock { sent } }

    private func next(_ request: URLRequest) -> Reply {
        lock.withLock {
            sent.append(request)
            return replies.count > 1 ? replies.removeFirst() : replies[0]
        }
    }

    private func http(_ request: URLRequest, _ status: Int) -> HTTPURLResponse {
        HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: "HTTP/1.1", headerFields: nil)!
    }

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let reply = next(request)
        if let failure = reply.failure { throw failure }
        return (reply.body, http(request, reply.status))
    }

    func lines(
        for request: URLRequest,
        response: (HTTPURLResponse) async throws -> Void,
        line: (String) async throws -> Bool
    ) async throws {
        let reply = next(request)
        if let failure = reply.failure { throw failure }
        try await response(http(request, reply.status))
        for text in reply.lines {
            guard try await line(text) else { return }
        }
        if reply.breaksAfterLines { throw URLError(.networkConnectionLost) }
    }
}

private enum Chat {
    static func content(_ text: String, finish: String? = nil, usage: String? = nil) -> [String] {
        let finishPart = finish.map { #","finish_reason":"\#($0)""# } ?? ""
        let usagePart = usage.map { #","usage":\#($0)"# } ?? ""
        return [#"data: {"choices":[{"index":0,"delta":{"content":"\#(text)"}\#(finishPart)}]\#(usagePart)}"#, ""]
    }

    static let usageChunk = [
        #"data: {"choices":[],"usage":{"prompt_tokens":120,"completion_tokens":30,"prompt_tokens_details":{"cached_tokens":64},"completion_tokens_details":{"reasoning_tokens":10}}}"#,
        "", "data: [DONE]",
    ]
}

private func deepSeek(
    _ client: ScriptedClient,
    spy: UsageSpy,
    entryID: String? = "deepSeek",
    provider: DirectAIProviderChoice = .deepSeek,
    style: AIAPIStyle = .chatCompletions
) -> DirectAITranslationService {
    DirectAITranslationService(
        configuration: DirectAITranslationConfiguration(
            provider: provider,
            endpoint: URL(string: "https://api.example.test/v1/chat/completions")!,
            model: "model-x",
            apiKey: "k",
            style: style,
            entryID: entryID
        ),
        client: client,
        usageRecorder: spy
    )
}

@MainActor
final class AIUsageRecordingTests: XCTestCase {
    private func translate(_ service: DirectAITranslationService, feature: AIUsageFeature? = nil) async throws {
        func run() async throws {
            _ = try await service.translate(
                text: "Hello.", sourceLanguage: .english, targetLanguage: .simplifiedChinese
            )
        }
        if let feature {
            try await AIUsageContext.$feature.withValue(feature) { try await run() }
        } else {
            try await run()
        }
    }

    func testASuccessfulStreamLeavesOneRecordWithTheReportedUsage() async throws {
        let spy = UsageSpy()
        let client = ScriptedClient(lines: Chat.content("你好。", finish: "stop") + Chat.usageChunk)
        try await translate(deepSeek(client, spy: spy), feature: .translate)
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertEqual(spy.records.count, 1)
        XCTAssertEqual(record.feature, .translate)
        XCTAssertEqual(record.providerID, "deepSeek")
        XCTAssertEqual(record.model, "model-x")
        XCTAssertEqual(record.inputTokens, 120)
        XCTAssertEqual(record.cachedInputTokens, 64)
        XCTAssertEqual(record.outputTokens, 30)
        XCTAssertEqual(record.reasoningTokens, 10)
        XCTAssertFalse(record.estimated)
        XCTAssertTrue(record.succeeded)
    }

    func testARequestNobodyDeclaredIsCountedUnderOther() async throws {
        let spy = UsageSpy()
        try await translate(deepSeek(ScriptedClient(lines: Chat.content("你好。", finish: "stop") + Chat.usageChunk), spy: spy))
        XCTAssertEqual(spy.records.map(\.feature), [.other])
    }

    func testAConfigurationWithoutAnEntryIsCountedUnderItsProvider() async throws {
        let spy = UsageSpy()
        let service = deepSeek(ScriptedClient(lines: Chat.content("你好。", finish: "stop")), spy: spy, entryID: nil)
        try await translate(service)
        XCTAssertEqual(spy.records.map(\.providerID), ["deepSeek"])
    }

    func testAStreamThatNeverReportsUsageIsEstimatedAndMarked() async throws {
        let spy = UsageSpy()
        let client = ScriptedClient(lines: Chat.content("你好。", finish: "stop"))
        let service = deepSeek(client, spy: spy)
        try await translate(service, feature: .translate)
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertTrue(record.estimated)
        XCTAssertTrue(record.succeeded)
        // The input is the instruction and the user message joined; the output the text received.
        let body = try XCTUnwrap(client.requests.first?.httpBody)
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
        let messages = try XCTUnwrap(json["messages"] as? [[String: String]])
        let sent = messages.compactMap { $0["content"] }.joined()
        XCTAssertEqual(record.inputTokens, AIUsageEstimate.tokens(for: sent))
        XCTAssertEqual(record.outputTokens, AIUsageEstimate.tokens(for: "你好。"))
        XCTAssertEqual(record.outputTokens, 3, "你好 is 8 units, 。 is 4 more: (12 + 3) / 4")
    }

    func testARefusedRequestIsCountedAsAFailure() async throws {
        let spy = UsageSpy()
        let client = ScriptedClient(status: 401, lines: [#"{"error":{"message":"bad key"}}"#])
        do {
            try await translate(deepSeek(client, spy: spy), feature: .test)
            XCTFail("a refused request throws")
        } catch {}
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertEqual(spy.records.count, 1)
        XCTAssertFalse(record.succeeded)
        // A refused request is zero and is not estimated: it is not billed.
        XCTAssertFalse(record.estimated)
        XCTAssertEqual(record.feature, .test)
        XCTAssertEqual([record.inputTokens, record.cachedInputTokens, record.outputTokens, record.reasoningTokens], [0, 0, 0, 0])
    }

    func testAStreamThatBreaksKeepsTheUsageAndTheTextItHad() async throws {
        let spy = UsageSpy()
        // Usage on the first chunk, then no end: interrupted.
        let lines = Chat.content("你好", usage: #"{"prompt_tokens":50,"completion_tokens":2}"#)
        let client = ScriptedClient(lines: lines)
        do {
            try await translate(deepSeek(client, spy: spy), feature: .translate)
            XCTFail("an interrupted stream throws")
        } catch {}
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertFalse(record.succeeded)
        XCTAssertEqual(record.inputTokens, 50)
        XCTAssertEqual(record.outputTokens, 2)
        XCTAssertFalse(record.estimated)
    }

    func testAConnectionThatDropsMidStreamIsCountedWithTheTextReceived() async throws {
        let spy = UsageSpy()
        var reply = ScriptedClient.Reply(lines: Chat.content("こんにちは"))
        reply.breaksAfterLines = true
        do {
            try await translate(deepSeek(ScriptedClient([reply]), spy: spy), feature: .translate)
            XCTFail("a dropped connection throws")
        } catch {}
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertFalse(record.succeeded)
        XCTAssertTrue(record.estimated)
        XCTAssertEqual(record.outputTokens, AIUsageEstimate.tokens(for: "こんにちは"))
    }

    func testARequestThatNeverGotAnAnswerIsCounted() async throws {
        let spy = UsageSpy()
        var reply = ScriptedClient.Reply()
        reply.failure = URLError(.notConnectedToInternet)
        do {
            try await translate(deepSeek(ScriptedClient([reply]), spy: spy))
            XCTFail("an unreachable service throws")
        } catch {}
        XCTAssertEqual(spy.records.count, 1)
        XCTAssertEqual(spy.records.first?.succeeded, false)
        XCTAssertEqual(spy.records.first?.outputTokens, 0)
    }

    func testAnAnswerCutByTheLengthLimitIsASuccessThatCostWhatItSaid() async throws {
        let spy = UsageSpy()
        let client = ScriptedClient(lines: Chat.content("你", finish: "length") + Chat.usageChunk)
        do {
            try await translate(deepSeek(client, spy: spy), feature: .pageTranslate)
            XCTFail("a cut answer throws")
        } catch {}
        let record = try XCTUnwrap(spy.records.first)
        // The service answered 2xx and ended normally: the count calls it a
        // success even though the app shows no result for it.
        XCTAssertTrue(record.succeeded)
        XCTAssertFalse(record.estimated)
        XCTAssertEqual(record.inputTokens, 120)
        XCTAssertEqual(record.outputTokens, 30)
        XCTAssertEqual(record.feature, .pageTranslate)
    }

    func testAContentFilterStopIsASuccessThatCostWhatItSaid() async throws {
        let spy = UsageSpy()
        let client = ScriptedClient(lines: Chat.content("你", finish: "content_filter") + Chat.usageChunk)
        do {
            try await translate(deepSeek(client, spy: spy), feature: .translate)
            XCTFail("a filtered answer throws")
        } catch {}
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertTrue(record.succeeded)
        XCTAssertFalse(record.estimated)
        XCTAssertEqual([record.inputTokens, record.outputTokens], [120, 30])
    }

    func testAnAnswerWithNoTextIsAFailureThatKeepsItsUsage() async throws {
        let spy = UsageSpy()
        // Ends normally (stop) with usage, but nothing was said.
        let client = ScriptedClient(lines: Chat.content("", finish: "stop") + Chat.usageChunk)
        do {
            try await translate(deepSeek(client, spy: spy), feature: .translate)
        } catch {}
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertFalse(record.succeeded)
        XCTAssertFalse(record.estimated)
        XCTAssertEqual([record.inputTokens, record.outputTokens], [120, 30], "the usage is kept, not zeroed")
    }

    func testEveryTryOfARetryIsARequest() async throws {
        let spy = UsageSpy()
        let broken = ScriptedClient.Reply(lines: Chat.content("你"))
        let good = ScriptedClient.Reply(lines: Chat.content("你好。", finish: "stop") + Chat.usageChunk)
        let service = deepSeek(ScriptedClient([broken, good]), spy: spy)
        do { try await translate(service, feature: .translate) } catch {}
        try await translate(service, feature: .translate)
        XCTAssertEqual(spy.records.map(\.succeeded), [false, true])
        XCTAssertEqual(spy.records.map(\.feature), [.translate, .translate])
    }

    func testTextThatFailsBeforeAnythingIsSentIsNotCounted() async throws {
        let spy = UsageSpy()
        let client = ScriptedClient(lines: Chat.content("x", finish: "stop"))
        let service = deepSeek(client, spy: spy)
        do {
            _ = try await service.translate(text: " ", sourceLanguage: .english, targetLanguage: .simplifiedChinese)
            XCTFail("empty text throws")
        } catch {}
        do {
            _ = try await service.translate(text: "Hello.", sourceLanguage: .english, targetLanguage: .english)
            XCTFail("the same language throws")
        } catch {}
        XCTAssertTrue(spy.records.isEmpty, "no request went out")
        XCTAssertTrue(client.requests.isEmpty)
    }

    func testAWholeJSONBodyAnswerIsReadForItsUsage() async throws {
        let spy = UsageSpy()
        let body = #"{"choices":[{"message":{"role":"assistant","content":"你好。"}}],"usage":{"prompt_tokens":100,"completion_tokens":20,"prompt_cache_hit_tokens":80}}"#
        let service = deepSeek(ScriptedClient(lines: [body]), spy: spy)
        try await translate(service, feature: .explain)
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertEqual(record.inputTokens, 100)
        XCTAssertEqual(record.cachedInputTokens, 80)
        XCTAssertEqual(record.outputTokens, 20)
        XCTAssertFalse(record.estimated)
        XCTAssertEqual(record.feature, .explain)
    }

    func testTheCompletionOfAnActionCarriesTheUsageToo() async throws {
        let spy = UsageSpy()
        let client = ScriptedClient(lines: Chat.content("直译。", finish: "stop") + Chat.usageChunk)
        let request = AIActionRequest.literal(
            source: "Hello.", translation: "你好。", context: nil,
            sourceLanguage: .english, responseLanguage: .simplifiedChinese
        )
        let completion = try await AIUsageContext.$feature.withValue(.action) {
            try await deepSeek(client, spy: spy).respond(to: request, onPartialText: nil)
        }
        XCTAssertEqual(completion.usage?.inputTokens, 120)
        XCTAssertEqual(spy.records.map(\.feature), [.action])
    }

    // MARK: Asking a stream for its usage

    func testOnlyTheKnownProvidersAreSentIncludeUsage() async throws {
        let cases: [(DirectAIProviderChoice, Bool)] = [
            (.deepSeek, true), (.openAI, true), (.kimi, true), (.zhipu, false),
            (.minimax, false), (.openAICompatible, false),
        ]
        for (provider, asked) in cases {
            let client = ScriptedClient(lines: Chat.content("你好。", finish: "stop"))
            try await translate(deepSeek(client, spy: UsageSpy(), provider: provider))
            let body = try XCTUnwrap(client.requests.first?.httpBody)
            let json = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
            let options = json["stream_options"] as? [String: Bool]
            XCTAssertEqual(options?["include_usage"], asked ? true : nil, "\(provider)")
            XCTAssertEqual(json["stream"] as? Bool, true)
        }
        // The other formats are never sent it.
        let responses = ScriptedClient(lines: [
            #"data: {"type":"response.completed","response":{"output":[{"type":"message","content":[{"type":"output_text","text":"你好。"}]}]}}"#, "",
        ])
        try await translate(deepSeek(responses, spy: UsageSpy(), provider: .openAI, style: .responses))
        let body = try XCTUnwrap(responses.requests.first?.httpBody)
        XCTAssertNil((try? JSONSerialization.jsonObject(with: body) as? [String: Any])?["stream_options"])
    }

    // MARK: Plan, proxy, vision

    func testThePlanReadsTheResponsesUsageAndCountsAFailedRequestToo() async throws {
        let ok = ScriptedClient(lines: [
            #"data: {"type":"response.output_text.delta","delta":"你好。"}"#, "",
            #"data: {"type":"response.completed","response":{"output":[{"type":"message","content":[{"type":"output_text","text":"你好。"}]}],"usage":{"input_tokens":30,"input_tokens_details":{"cached_tokens":10},"output_tokens":5,"output_tokens_details":{"reasoning_tokens":1}}}}"#, "",
        ])
        let spy = UsageSpy()
        try await translate(planService(ok, spy: spy), feature: .translate)
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertEqual(spy.records.count, 1)
        XCTAssertEqual(record.providerID, "chatGPTPlan")
        XCTAssertEqual([record.inputTokens, record.cachedInputTokens, record.outputTokens, record.reasoningTokens], [30, 10, 5, 1])
        XCTAssertTrue(record.succeeded)
        XCTAssertFalse(record.estimated)

        let refused = ScriptedClient(status: 429, lines: [#"{"error":{"code":"usage_limit_reached"}}"#])
        let refusedSpy = UsageSpy()
        do {
            try await translate(planService(refused, spy: refusedSpy), feature: .translate)
            XCTFail("a plan out of quota throws")
        } catch {}
        XCTAssertEqual(refusedSpy.records.count, 1)
        XCTAssertEqual(refusedSpy.records.first?.succeeded, false)
        XCTAssertEqual(refusedSpy.records.first?.estimated, false)
        XCTAssertEqual(refusedSpy.records.first?.inputTokens, 0)
        XCTAssertEqual(refusedSpy.records.first?.outputTokens, 0)

        let cut = ScriptedClient(lines: [
            #"data: {"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"},"usage":{"input_tokens":30,"output_tokens":64}}}"#, "",
        ])
        let cutSpy = UsageSpy()
        do {
            try await translate(planService(cut, spy: cutSpy), feature: .translate)
            XCTFail("a cut answer throws")
        } catch {}
        XCTAssertEqual(cutSpy.records.first?.outputTokens, 64)
        XCTAssertEqual(cutSpy.records.first?.succeeded, true)
    }

    private func planService(_ client: ScriptedClient, spy: UsageSpy) -> DirectAITranslationService {
        let credential = ChatGPTPlanCredential(
            clientID: "issued-test-client", accessToken: "plan-token", refreshToken: "plan-r1", idToken: nil,
            expiresAt: Date().addingTimeInterval(3600), email: "reader@example.test", planType: "plus", signedInAt: Date()
        )
        return DirectAITranslationService(
            configuration: DirectAITranslationConfiguration(
                provider: .chatGPTPlan, endpoint: ChatGPTPlan.responsesURL, model: "gpt-test",
                apiKey: "chatgpt-plan", style: .responses, entryID: "chatGPTPlan"
            ),
            client: client,
            planSession: ChatGPTPlanSession(store: UsageFixedPlanStore(credential: credential), client: client),
            planConsentNeeded: {},
            usageRecorder: spy
        )
    }

    func testTheProxyHasNoUsageSoItIsEstimated() async throws {
        let spy = UsageSpy()
        let client = ScriptedClient(lines: [#"{"translatedText":"你好。"}"#])
        let service = BackendTranslationService(
            configuration: BackendTranslationConfiguration(
                endpoint: URL(string: "https://proxy.example.test/translate")!, model: nil, accessToken: nil
            ),
            client: client,
            usageRecorder: spy
        )
        _ = try await AIUsageContext.$feature.withValue(.translate) {
            try await service.translate(text: "Hello.", sourceLanguage: .english, targetLanguage: .simplifiedChinese)
        }
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertEqual(record.providerID, AIUsageRecord.proxyID)
        XCTAssertEqual(record.model, "default")
        XCTAssertTrue(record.estimated)
        XCTAssertTrue(record.succeeded)
        XCTAssertEqual(record.outputTokens, AIUsageEstimate.tokens(for: "你好。"))

        let refused = BackendTranslationService(
            configuration: BackendTranslationConfiguration(
                endpoint: URL(string: "https://proxy.example.test/translate")!, model: "m", accessToken: nil
            ),
            client: ScriptedClient(status: 500, lines: ["oops"]),
            usageRecorder: spy
        )
        do {
            _ = try await refused.translate(text: "Hello.", sourceLanguage: .english, targetLanguage: .simplifiedChinese)
            XCTFail("a failing proxy throws")
        } catch {}
        XCTAssertEqual(spy.records.map(\.succeeded), [true, false])
        XCTAssertEqual(spy.records.last?.model, "m")
        XCTAssertEqual(spy.records.last?.estimated, false)
        XCTAssertEqual(spy.records.last?.inputTokens, 0)
        XCTAssertEqual(spy.records.last?.outputTokens, 0)
    }

    func testTheComicVisionRequestIsCountedUnderVisionWithItsWholeBodyUsage() async throws {
        let spy = UsageSpy()
        let answer = #"{"choices":[{"message":{"content":"{\"source\":\"あ\",\"translation\":\"啊\",\"note\":\"\"}"}}],"usage":{"prompt_tokens":900,"completion_tokens":40}}"#
        let service = ComicVisionAIService(
            configuration: DirectAITranslationConfiguration(
                provider: .openAI, endpoint: URL(string: "https://api.example.test/v1/chat/completions")!,
                model: "vision-x", apiKey: "k", style: .chatCompletions, entryID: "openAI"
            ),
            client: ScriptedClient(lines: [answer]),
            usageRecorder: spy
        )
        let result = try await service.read(
            imageJPEG: Data([0xFF, 0xD8, 0xFF]), recognized: "あ", context: nil, targetLanguage: .simplifiedChinese
        )
        XCTAssertEqual(result.translation, "啊")
        let record = try XCTUnwrap(spy.records.first)
        XCTAssertEqual(record.feature, .vision)
        XCTAssertEqual(record.providerID, "openAI")
        XCTAssertEqual([record.inputTokens, record.outputTokens], [900, 40])
        XCTAssertFalse(record.estimated)

        let refused = ComicVisionAIService(
            configuration: DirectAITranslationConfiguration(
                provider: .openAI, endpoint: URL(string: "https://api.example.test/v1/chat/completions")!,
                model: "vision-x", apiKey: "k", style: .chatCompletions
            ),
            client: ScriptedClient(status: 400, lines: ["no pictures"]),
            usageRecorder: spy
        )
        do {
            _ = try await refused.read(imageJPEG: Data([1]), recognized: nil, context: nil, targetLanguage: .simplifiedChinese)
            XCTFail("a refusal throws")
        } catch {}
        XCTAssertEqual(spy.records.map(\.succeeded), [true, false])
    }
}

private struct UsageFixedPlanStore: ChatGPTPlanCredentialStoring {
    let credential: ChatGPTPlanCredential
    func load() throws -> ChatGPTPlanCredential? { credential }
    func save(_ credential: ChatGPTPlanCredential?) throws {}
}

// MARK: - The store

@MainActor
final class AIUsageStoreTests: XCTestCase {
    private var held: [ModelContainer] = []

    private func makeContainer() throws -> ModelContainer {
        let schema = Schema(versionedSchema: JerreaderSchemaV7.self)
        let container = try ModelContainer(
            for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)]
        )
        held.append(container)
        return container
    }

    private func record(
        _ feature: AIUsageFeature = .translate, provider: String = "deepSeek", model: String = "m",
        input: Int = 100, cached: Int = 40, output: Int = 20, reasoning: Int = 5,
        estimated: Bool = false, succeeded: Bool = true, at date: Date = Date()
    ) -> AIUsageRecord {
        AIUsageRecord(
            date: date, feature: feature, providerID: provider, model: model, inputTokens: input,
            cachedInputTokens: cached, outputTokens: output, reasoningTokens: reasoning,
            estimated: estimated, succeeded: succeeded
        )
    }

    func testRequestsOfTheSameDayProviderModelAndFeatureShareOneRow() async throws {
        let container = try makeContainer()
        let recorder = AIUsageRecorder(container: container)
        recorder.record(record())
        recorder.record(record(estimated: true))
        recorder.record(record(succeeded: false))
        recorder.record(record(.explain))
        recorder.record(record(model: "other"))
        await recorder.flush()

        let context = ModelContext(container)
        let rows = AIUsageReading.dayRows(in: context)
        XCTAssertEqual(rows.count, 3, "translate, explain, and the other model")
        let shared = try XCTUnwrap(rows.first { $0.feature == "translate" && $0.model == "m" })
        XCTAssertEqual(shared.requests, 3)
        XCTAssertEqual(shared.failures, 1)
        XCTAssertEqual(shared.estimates, 1)
        XCTAssertEqual(shared.inputTokens, 300)
        XCTAssertEqual(shared.cachedInputTokens, 120)
        XCTAssertEqual(shared.outputTokens, 60)
        XCTAssertEqual(shared.reasoningTokens, 15)
        XCTAssertEqual(shared.day, AIUsageDay.key(for: Date()))
        XCTAssertEqual(AIUsageReading.details(in: context).count, 5, "a detail row for every request")
        XCTAssertEqual(
            AIUsageSummary.totals(rows, in: .today, now: Date()).requests, 5
        )
    }

    func testDetailsOlderThanThirtyDaysGoAndTheTotalsStay() async throws {
        let container = try makeContainer()
        let store = AIUsageStore(modelContainer: container)
        let old = Calendar.current.date(byAdding: .day, value: -40, to: Date())!
        let recent = Calendar.current.date(byAdding: .day, value: -10, to: Date())!
        try await store.apply([record(at: old), record(at: recent), record()])
        let cutoff = Calendar.current.date(byAdding: .day, value: -AIUsageSummary.detailRetentionDays, to: Date())!
        try await store.pruneDetails(before: cutoff)

        let context = ModelContext(container)
        XCTAssertEqual(AIUsageReading.details(in: context).count, 2)
        let rows = AIUsageReading.dayRows(in: context)
        XCTAssertEqual(rows.count, 3, "each day keeps its total")
        XCTAssertEqual(rows.reduce(0) { $0 + $1.requests }, 3)
        // Newest first.
        let dates = AIUsageReading.details(in: context).map(\.date)
        XCTAssertEqual(dates, dates.sorted(by: >))
    }

    func testClearingEmptiesBothTables() async throws {
        let container = try makeContainer()
        let recorder = AIUsageRecorder(container: container)
        recorder.record(record())
        recorder.record(record(.vision))
        await recorder.flush()
        await recorder.clear()
        let context = ModelContext(container)
        XCTAssertTrue(AIUsageReading.dayRows(in: context).isEmpty)
        XCTAssertTrue(AIUsageReading.details(in: context).isEmpty)
        // And it counts again afterwards.
        recorder.record(record())
        await recorder.flush()
        XCTAssertEqual(AIUsageReading.dayRows(in: ModelContext(container)).first?.requests, 1)
    }

    func testARecorderWithNoStoreDropsTheRecordWithoutFailing() async {
        let recorder = AIUsageRecorder()
        recorder.record(record())
        await recorder.flush()
    }

    func testAChangeIsAnnounced() async throws {
        let container = try makeContainer()
        let recorder = AIUsageRecorder(container: container)
        let announced = expectation(forNotification: .aiUsageDidChange, object: nil)
        recorder.record(record())
        await fulfillment(of: [announced], timeout: 5)
    }

    // MARK: Schema

    func testVersion6UsageSurvivesMigrationAndSupplementPruning() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let url = dir.appendingPathComponent("v6.store")
        let now = Date()
        let dateKey = AIUsageDay.key(for: now)
        do {
            let old = Schema(versionedSchema: JerreaderSchemaV6.self)
            let container = try ModelContainer(for: old, configurations: [ModelConfiguration(schema: old, url: url)])
            let day = AIUsageDayRecord(day: dateKey, providerID: "deepSeek", model: "m", feature: "translate")
            day.requests = 1
            day.inputTokens = 100
            day.outputTokens = 20
            container.mainContext.insert(day)
            container.mainContext.insert(AIUsageDetailRecord(record(at: now)))
            container.mainContext.insert(LearningLink("kept", "unchanged"))
            try container.mainContext.save()
        }
        let schema = Schema(versionedSchema: JerreaderSchemaV7.self)
        let db = try ModelContainer(for: schema, migrationPlan: JerreaderMigrationPlan.self,
                                    configurations: [ModelConfiguration(schema: schema, url: url)])
        held.append(db)
        XCTAssertEqual(try db.mainContext.fetch(FetchDescriptor<LearningLink>()).first?.value, "unchanged")
        XCTAssertEqual(AIUsageReading.details(in: db.mainContext).first?.accounting.measured, 0)
        let store = AIUsageStore(modelContainer: db)
        var next = record(input: 10, cached: 0, output: 3, reasoning: 0, succeeded: false, at: now)
        next.cancelled = true
        next.providerTotalTokens = 100
        try await store.apply([next])
        let rows = AIUsageReading.dayRows(in: ModelContext(db))
        XCTAssertEqual(rows.count, 1)
        XCTAssertEqual(rows.first?.accounting.unknown, 87)
        XCTAssertEqual(rows.first?.accounting.cancelled, 1)
        var totals = AIUsageTotals()
        totals.add(try XCTUnwrap(rows.first))
        XCTAssertEqual(totals.totalTokens, 220)
        XCTAssertEqual(LearningUsageToday.tokens(in: ModelContext(db), now: now), 220)
        try await store.pruneDetails(before: now.addingTimeInterval(1))
        XCTAssertEqual(try ModelContext(db).fetchCount(FetchDescriptor<AIUsageEventSupplement>()), 0)
        XCTAssertEqual(try ModelContext(db).fetchCount(FetchDescriptor<AIUsageDaySupplement>()), 1)
        try await store.clear()
        XCTAssertEqual(try ModelContext(db).fetchCount(FetchDescriptor<AIUsageDaySupplement>()), 0)
    }

    func testVersion3StoreMigratesToVersion4KeepingItsDataAndGainsTheUsageTables() async throws {
        let workspace = FileManager.default.temporaryDirectory
            .appendingPathComponent("AIUsageMigration-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: workspace) }
        let url = workspace.appendingPathComponent("v3.store")
        let bookID: UUID
        do {
            let schema = Schema(versionedSchema: JerreaderSchemaV3.self)
            let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, url: url)])
            let book = BookRecord(title: "雪国", author: "川端康成", localFileName: "a.epub", fileFingerprint: "migration-v3")
            bookID = book.id
            container.mainContext.insert(book)
            let word = WordLookupRecord(explanation: WordExplanation(
                surfaceForm: "猫", lemma: nil, reading: nil, language: .japanese, partOfSpeech: nil,
                definitions: ["猫"], usageNote: nil, sentenceContext: nil
            ))
            container.mainContext.insert(word)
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
        XCTAssertEqual(try context.fetch(FetchDescriptor<WordLookupRecord>()).count, 1)
        XCTAssertTrue(try context.fetch(FetchDescriptor<AIUsageDayRecord>()).isEmpty)
        XCTAssertTrue(try context.fetch(FetchDescriptor<AIUsageDetailRecord>()).isEmpty)

        // The new tables take records in the migrated store.
        let recorder = AIUsageRecorder(container: upgraded)
        recorder.record(record())
        await recorder.flush()
        XCTAssertEqual(AIUsageReading.dayRows(in: ModelContext(upgraded)).first?.requests, 1)
    }

    func testTheUsageTablesAreNotPartOfTheBackup() throws {
        let sources = ["LibraryBackupRecords.swift", "LibraryBackupService.swift", "LibraryBackupPolicy.swift"]
            .compactMap { name -> String? in
                let url = URL(fileURLWithPath: #filePath)
                    .deletingLastPathComponent().deletingLastPathComponent()
                    .appendingPathComponent("Jerreader/Data/Services/\(name)")
                return try? String(contentsOf: url, encoding: .utf8)
            }
        // The sources are in the repository when tests run from it; on a device
        // without them the check has nothing to read and says so.
        try XCTSkipIf(sources.isEmpty, "the backup sources are not readable here")
        for source in sources {
            XCTAssertFalse(source.contains("AIUsage"), "usage is not backed up")
        }
        XCTAssertFalse(TranslationSettingsStore.backupDefaultKeys.contains { $0.lowercased().contains("usage") })
    }
}

// MARK: - Balance

@MainActor
final class AIBalanceStoreTests: XCTestCase {
    private final class Clock: @unchecked Sendable {
        private let lock = NSLock()
        private var date = Date(timeIntervalSince1970: 1_800_000_000)
        var now: Date { lock.withLock { date } }
        func advance(_ seconds: TimeInterval) { lock.withLock { date = date.addingTimeInterval(seconds) } }
    }

    private static let body = #"{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"110.00","granted_balance":"10.00","topped_up_balance":"100.00"}]}"#

    private func store(_ client: ScriptedClient, clock: Clock) -> AIBalanceStore {
        AIBalanceStore(service: AIBalanceService(client: client), now: { clock.now })
    }

    func testItAsksOnceInThirtySecondsAndAgainAfterwards() async throws {
        let client = ScriptedClient(lines: [Self.body])
        let clock = Clock()
        let balances = store(client, clock: clock)
        let sent = await balances.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "sk-1")
        XCTAssertTrue(sent)
        XCTAssertEqual(balances.state(for: "deepSeek"), .loaded(try XCTUnwrap(AIBalance.parse(Data(Self.body.utf8)))))
        XCTAssertEqual(client.requests.first?.url?.absoluteString, "https://api.deepseek.com/user/balance")
        XCTAssertEqual(client.requests.first?.value(forHTTPHeaderField: "Authorization"), "Bearer sk-1")

        clock.advance(29)
        let again = await balances.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "sk-1")
        XCTAssertFalse(again, "29 seconds is not enough")
        XCTAssertEqual(client.requests.count, 1)
        clock.advance(2)
        let later = await balances.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com/v1", apiKey: "sk-1")
        XCTAssertTrue(later)
        XCTAssertEqual(client.requests.count, 2)
    }

    /// Answers after a pause, and ends as URLSession does when its task is cancelled.
    private struct SlowClient: BackendTranslationHTTPClient {
        let body: String
        func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
            do { try await Task.sleep(for: .milliseconds(200)) } catch { throw URLError(.cancelled) }
            let response = HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!
            return (Data(body.utf8), response)
        }
    }

    func testARowThatIsRedrawnDoesNotLoseTheAnswer() async throws {
        let clock = Clock()
        let balances = AIBalanceStore(service: AIBalanceService(client: SlowClient(body: Self.body)), now: { clock.now })
        let row = Task { await balances.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "sk-1") }
        while balances.refreshing.isEmpty { await Task.yield() }
        row.cancel()
        _ = await row.value
        XCTAssertEqual(balances.state(for: "deepSeek"), .loaded(try XCTUnwrap(AIBalance.parse(Data(Self.body.utf8)))))
    }

    func testAnotherKeyIsAskedAtOnce() async {
        let client = ScriptedClient(lines: [Self.body])
        let balances = store(client, clock: Clock())
        await balances.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "sk-1")
        let other = await balances.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "sk-2")
        XCTAssertTrue(other)
        XCTAssertEqual(client.requests.count, 2)
    }

    func testNoKeyAndOtherProvidersAreNeverAsked() async {
        let client = ScriptedClient(lines: [Self.body])
        let balances = store(client, clock: Clock())
        let withoutKey = await balances.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "  ")
        let other = await balances.refresh(entryID: "openAI", baseURL: "https://api.openai.com/v1", apiKey: "sk-1")
        XCTAssertFalse(withoutKey || other)
        XCTAssertTrue(client.requests.isEmpty)
        XCTAssertEqual(balances.state(for: "deepSeek"), .idle)
        XCTAssertFalse(AIBalanceStore.hasBalance(baseURL: "https://api.openai.com/v1"))
        XCTAssertTrue(AIBalanceStore.hasBalance(baseURL: "https://api.deepseek.com/v1/"))
    }

    func testAFailureSaysWhy() async {
        let clock = Clock()
        let rejected = store(ScriptedClient(status: 401, lines: ["{}"]), clock: clock)
        await rejected.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "bad")
        XCTAssertEqual(rejected.state(for: "deepSeek"), .failed("API Key 被拒绝（HTTP 401）"))
        XCTAssertEqual(
            AIUsageNaming.balanceLine(rejected.state(for: "deepSeek"), refreshing: false),
            "余额查询失败：API Key 被拒绝（HTTP 401）"
        )

        let busy = store(ScriptedClient(status: 503, lines: ["{}"]), clock: clock)
        await busy.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "k")
        XCTAssertEqual(busy.state(for: "deepSeek"), .failed("服务返回 HTTP 503"))

        var offline = ScriptedClient.Reply()
        offline.failure = URLError(.notConnectedToInternet)
        let down = store(ScriptedClient([offline]), clock: clock)
        await down.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "k")
        XCTAssertEqual(down.state(for: "deepSeek"), .failed("网络连接失败"))

        let odd = store(ScriptedClient(lines: [#"{"hello":1}"#]), clock: clock)
        await odd.refresh(entryID: "deepSeek", baseURL: "https://api.deepseek.com", apiKey: "k")
        XCTAssertEqual(odd.state(for: "deepSeek"), .failed("返回里没有余额信息"))
    }

    func testTheBalanceLineAndNumbersReadAsTheScreensWriteThem() throws {
        let balance = try XCTUnwrap(AIBalance.parse(Data(Self.body.utf8)))
        XCTAssertEqual(AIUsageNaming.balanceLine(.loaded(balance), refreshing: false), "余额 ¥110.00")
        let empty = try XCTUnwrap(AIBalance.parse(Data(
            #"{"is_available":false,"balance_infos":[{"currency":"CNY","total_balance":"0.00","granted_balance":"0.00","topped_up_balance":"0.00"}]}"#.utf8
        )))
        XCTAssertEqual(AIUsageNaming.balanceLine(.loaded(empty), refreshing: false), "余额 ¥0.00 · 余额不足")
        XCTAssertNil(AIUsageNaming.balanceLine(.idle, refreshing: false))
        XCTAssertEqual(AIUsageNaming.balanceLine(.idle, refreshing: true), "余额 查询中…")

        var totals = AIUsageTotals()
        totals.add(AIUsageDayRow(
            day: "2026-12-08", providerID: "p", model: "m", feature: "translate", requests: 3, failures: 1,
            estimates: 2, inputTokens: 12_000, cachedInputTokens: 3_000, outputTokens: 800, reasoningTokens: 0
        ))
        XCTAssertEqual(AIUsageNaming.line(totals), "3 次请求 · 输入 1.2 万 · 输出 800 · 缓存命中 3000 · 失败 1 · 含估算")
        XCTAssertEqual(AIUsageNaming.line(AIUsageTotals()), "0 次请求 · 输入 0 · 输出 0")

        // Drawn, a line breaks only after a "· ": no ordinary space is left
        // anywhere else and the characters of a part are joined.
        let line = "1 次请求 · 输入 1.2 万 · 缓存命中 4000"
        let drawn = AIUsageNaming.drawn(line)
        XCTAssertEqual(
            drawn.replacingOccurrences(of: "\u{2060}", with: "").replacingOccurrences(of: "\u{00A0}", with: " "),
            line
        )
        XCTAssertEqual(drawn.components(separatedBy: " ").count, 3, "the two spaces left follow a ·")
        XCTAssertTrue(drawn.contains("缓\u{2060}存\u{2060}命\u{2060}中\u{2060}\u{00A0}\u{2060}4"))
        XCTAssertTrue(drawn.contains("\u{00A0}· 缓"))
        XCTAssertEqual(AIUsageNaming.noUsage, "这段时间还没有用量记录。")
    }
}
