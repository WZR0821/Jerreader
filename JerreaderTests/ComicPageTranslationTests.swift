import Foundation
import XCTest
@testable import Jerreader

// 2.5.0 整页翻译: the services' page entry with a scripted network (nothing
// leaves the device), the mock UI tests use, and the store translated pages
// are kept in. The protocol itself (requests, batches, reading answers) is
// checked against shared/parity/page_translation_protocol.json by the
// host-test suite `page-translation-protocol`.

/// Answers each request with the next scripted response, a line at a time,
/// and keeps the requests.
private final class PageScriptClient: BackendTranslationHTTPClient, ChatGPTPlanHTTPClient, @unchecked Sendable {
    struct Reply {
        let status: Int
        let body: String
    }

    private let lock = NSLock()
    private var replies: [Reply]
    private var recorded: [URLRequest] = []

    init(_ replies: [Reply]) {
        self.replies = replies
    }

    var requests: [URLRequest] { lock.withLock { recorded } }

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let reply = try next(request)
        return (Data(reply.body.utf8), response(request, reply.status))
    }

    func lines(
        for request: URLRequest,
        response respond: (HTTPURLResponse) async throws -> Void,
        line: (String) async throws -> Bool
    ) async throws {
        let reply = try next(request)
        try await respond(response(request, reply.status))
        for text in AIStreamLineSplitter.lines(of: Data(reply.body.utf8)) {
            try Task.checkCancellation()
            guard try await line(text) else { return }
        }
    }

    private func next(_ request: URLRequest) throws -> Reply {
        try lock.withLock {
            recorded.append(request)
            guard !replies.isEmpty else { throw URLError(.notConnectedToInternet) }
            return replies.removeFirst()
        }
    }

    private func response(_ request: URLRequest, _ status: Int) -> HTTPURLResponse {
        HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: "HTTP/1.1",
                        headerFields: ["Content-Type": "text/event-stream"])!
    }
}

private struct PagePlanStore: ChatGPTPlanCredentialStoring {
    func load() throws -> ChatGPTPlanCredential? {
        ChatGPTPlanCredential(
            clientID: "issued-test-client", accessToken: "plan-token", refreshToken: "plan-r1", idToken: nil,
            expiresAt: Date().addingTimeInterval(3600), email: "reader@example.test", planType: "plus",
            signedInAt: Date()
        )
    }

    func save(_ credential: ChatGPTPlanCredential?) throws {}
}

private actor HandedOn {
    var blocks: [MangaPageBlockTranslation] = []
    /// How many times blocks were handed on.
    var calls = 0

    func add(_ items: [MangaPageBlockTranslation]) {
        blocks += items
        calls += 1
    }
}

private enum PageFixture {
    static let input = MangaPageTranslationInput(
        blocks: [
            MangaPageTextBlock(number: 1, text: "おい、\n待てよ！", isVertical: true),
            MangaPageTextBlock(number: 2, text: "なんだよ", isVertical: true),
            MangaPageTextBlock(number: 3, text: "その夜……", isVertical: true, isCaption: true),
            MangaPageTextBlock(number: 4, text: "はい！", isVertical: true),
        ],
        sourceLanguage: .japanese,
        targetLanguage: .simplifiedChinese,
        bookTitle: "测试漫画",
        previousPageTail: [MangaPageContextLine(text: "前の頁", translation: "上一页")]
    )

    /// A Chat Completions event stream of `pieces`, ended by `finish`
    /// (nil: the stream stops without saying how).
    static func chat(_ pieces: [String], finish: String? = "stop") -> String {
        var lines: [String] = []
        for piece in pieces {
            lines += ["data: " + json(["choices": [["index": 0, "delta": ["content": piece]]]]), ""]
        }
        if let finish {
            lines += ["data: " + json(["choices": [["index": 0, "delta": [String: String](), "finish_reason": finish]]]), ""]
            lines.append("data: [DONE]")
        }
        return lines.joined(separator: "\n") + "\n"
    }

    /// A Responses event stream of the ChatGPT plan.
    static func plan(_ pieces: [String]) -> String {
        var lines: [String] = []
        for piece in pieces {
            lines += ["event: response.output_text.delta",
                      "data: " + json(["type": "response.output_text.delta", "delta": piece]), ""]
        }
        lines += ["event: response.completed",
                  "data: " + json(["type": "response.completed", "response": ["output": [Any]()]]), ""]
        return lines.joined(separator: "\n") + "\n"
    }

    static func json(_ object: Any) -> String {
        String(decoding: try! JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]), as: UTF8.self)
    }

    static func deepSeek(_ client: PageScriptClient) -> DirectAITranslationService {
        DirectAITranslationService(
            configuration: DirectAITranslationConfiguration(
                provider: .deepSeek,
                endpoint: URL(string: "https://api.deepseek.test/chat/completions")!,
                model: "deepseek-flash",
                apiKey: "test-key",
                style: .chatCompletions
            ),
            client: client,
            planConsentNeeded: {}
        )
    }

    static func planService(_ client: PageScriptClient) -> DirectAITranslationService {
        DirectAITranslationService(
            configuration: DirectAITranslationConfiguration(
                provider: .chatGPTPlan, endpoint: ChatGPTPlan.responsesURL, model: "gpt-test",
                apiKey: "chatgpt-plan", style: .responses
            ),
            client: client,
            planSession: ChatGPTPlanSession(store: PagePlanStore(), client: client),
            planConsentNeeded: {}
        )
    }

    static func body(_ request: URLRequest) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(request.httpBody)) as? [String: Any])
    }

    /// The user turn of a Chat Completions request.
    static func userContent(_ request: URLRequest) throws -> String {
        let messages = try XCTUnwrap(body(request)["messages"] as? [[String: Any]])
        return try XCTUnwrap(messages.last?["content"] as? String)
    }
}

final class ComicPageTranslationServiceTests: XCTestCase {
    func testAPageGoesInOneStreamedRequestAndBlocksArriveAsTheyFinish() async throws {
        let client = PageScriptClient([.init(status: 200, body: PageFixture.chat(
            ["[1] 喂，等", "等！\n[2] 干什", "么啊\n[3] 那天", "夜里……\n[4] 是！"]
        ))])
        let handed = HandedOn()
        let result = try await PageFixture.deepSeek(client).translatePage(PageFixture.input) { await handed.add($0) }

        XCTAssertEqual(result.translations, [1: "喂，等等！", 2: "干什么啊", 3: "那天夜里……", 4: "是！"])
        XCTAssertEqual(result.missing, [])
        XCTAssertEqual(result.requestCount, 1)
        XCTAssertEqual(result.providerIdentifier, "direct-ai-deepSeek")
        let blocks = await handed.blocks
        XCTAssertEqual(blocks.map(\.number), [1, 2, 3, 4])
        let calls = await handed.calls
        XCTAssertGreaterThan(calls, 1, "blocks arrive while the answer streams")

        let request = try XCTUnwrap(client.requests.first)
        XCTAssertEqual(request.timeoutInterval, DirectAITranslationService.streamingRequestTimeout)
        let body = try PageFixture.body(request)
        XCTAssertEqual(body["stream"] as? Bool, true)
        // A translation: DeepSeek's thinking is off, as for one sentence.
        XCTAssertEqual((body["thinking"] as? [String: Any])?["type"] as? String, "disabled")
        let messages = try XCTUnwrap(body["messages"] as? [[String: Any]])
        XCTAssertEqual(messages.count, 2)
        let system = try XCTUnwrap(messages.first?["content"] as? String)
        XCTAssertTrue(system.hasSuffix(AIReadingActionPolicy.guardSentence))
        let user = try PageFixture.userContent(request)
        XCTAssertFalse(user.contains("测试漫画") || user.contains("前の頁") || user.contains("上一页") || user.contains("<context>"), user)
        XCTAssertTrue(user.hasSuffix("[1] おい、待てよ！\n[2] なんだよ\n[3] その夜……\n[4] はい！"), user)
    }

    func testAMissingNumberKeepsItsBlockInTheOriginal() async throws {
        let client = PageScriptClient([.init(status: 200, body: PageFixture.chat(["[1] 甲\n[2] 乙\n[4] 丁"]))])
        let result = try await PageFixture.deepSeek(client).translatePage(PageFixture.input, onPartial: nil)
        XCTAssertEqual(result.translations, [1: "甲", 2: "乙", 4: "丁"])
        XCTAssertEqual(result.missing, [3])
    }

    func testAnAnswerWithoutNumbersIsAskedOnceMoreThenFails() async throws {
        let retried = PageScriptClient([
            .init(status: 200, body: PageFixture.chat(["好的，这一页的意思是……"])),
            .init(status: 200, body: PageFixture.chat(["[1] 甲\n[2] 乙\n[3] 丙\n[4] 丁"])),
        ])
        let result = try await PageFixture.deepSeek(retried).translatePage(PageFixture.input, onPartial: nil)
        XCTAssertEqual(result.translations.count, 4)
        XCTAssertEqual(result.requestCount, 2)
        XCTAssertEqual(retried.requests.count, 2)

        let ignored = PageScriptClient([
            .init(status: 200, body: PageFixture.chat(["甲乙丙丁"])),
            .init(status: 200, body: PageFixture.chat(["[1] 甲\n乙丙丁"])),
        ])
        do {
            _ = try await PageFixture.deepSeek(ignored).translatePage(PageFixture.input, onPartial: nil)
            XCTFail("an answer that ignores the numbering twice fails")
        } catch {
            XCTAssertEqual(error as? MangaPageTranslationError, .formatMismatch)
            XCTAssertFalse(MangaPageTranslationPolicy.stopsContinuousTranslation(error))
        }
    }

    func testACutAnswerKeepsWhatFinishedAndAsksForTheRest() async throws {
        let client = PageScriptClient([
            .init(status: 200, body: PageFixture.chat(["[1] 甲\n[2] 乙\n[3] 那天"], finish: "length")),
            .init(status: 200, body: PageFixture.chat(["[1] 那天夜里……\n[2] 是！"])),
        ])
        let handed = HandedOn()
        let result = try await PageFixture.deepSeek(client).translatePage(PageFixture.input) { await handed.add($0) }
        XCTAssertEqual(result.translations, [1: "甲", 2: "乙", 3: "那天夜里……", 4: "是！"])
        XCTAssertEqual(result.requestCount, 2)
        let followUp = try PageFixture.userContent(XCTUnwrap(client.requests.last))
        XCTAssertTrue(followUp.contains("おい、待てよ！\nなんだよ\n</context>"), followUp)
        XCTAssertTrue(followUp.hasSuffix("[1] その夜……\n[2] はい！"), followUp)
        let blocks = await handed.blocks
        XCTAssertEqual(blocks.map(\.number), [1, 2, 3, 4], "the cut block is never handed on half-written")

        // A stream that stops without its end event is read the same way.
        let dropped = PageScriptClient([
            .init(status: 200, body: PageFixture.chat(["[1] 甲\n[2] 乙\n[3] 那"], finish: nil)),
            .init(status: 200, body: PageFixture.chat(["[1] 丙\n[2] 丁"])),
        ])
        let again = try await PageFixture.deepSeek(dropped).translatePage(PageFixture.input, onPartial: nil)
        XCTAssertEqual(again.translations, [1: "甲", 2: "乙", 3: "丙", 4: "丁"])
    }

    func testRefusalsAreTheServicesOwnErrors() async throws {
        let refused = PageScriptClient([.init(status: 401, body: #"{"error":{"message":"bad key"}}"#)])
        do {
            _ = try await PageFixture.deepSeek(refused).translatePage(PageFixture.input, onPartial: nil)
            XCTFail("a refused key fails")
        } catch {
            XCTAssertEqual(error as? ServiceError, .authenticationFailed)
            XCTAssertTrue(MangaPageTranslationPolicy.stopsContinuousTranslation(error))
            XCTAssertEqual(MangaPageTranslationPolicy.failureCategory(error), "auth")
        }
        let down = PageScriptClient([.init(status: 503, body: "")])
        do {
            _ = try await PageFixture.deepSeek(down).translatePage(PageFixture.input, onPartial: nil)
            XCTFail("a server error fails")
        } catch {
            XCTAssertEqual(error as? ServiceError, .temporarilyUnavailable)
            XCTAssertFalse(MangaPageTranslationPolicy.stopsContinuousTranslation(error))
            XCTAssertEqual(MangaPageTranslationPolicy.failureCategory(error), "unavailable")
        }
    }

    /// A used-up balance, quota or rate (2.5.0): its own error, not asked
    /// again, and it stops continuous translation.
    func testAUsedUpBalanceOrRateStopsContinuousTranslation() async throws {
        let replies: [PageScriptClient.Reply] = [
            .init(status: 402, body: #"{"error":{"message":"Insufficient Balance","type":"unknown_error","code":"invalid_request_error"}}"#),
            .init(status: 429, body: #"{"error":{"message":"You exceeded your current quota.","type":"insufficient_quota","code":"insufficient_quota"}}"#),
            .init(status: 429, body: ""),
            .init(status: 400, body: #"{"error":{"message":"Billing is not active.","code":"billing_not_active"}}"#),
        ]
        for reply in replies {
            let client = PageScriptClient([reply])
            do {
                _ = try await PageFixture.deepSeek(client).translatePage(PageFixture.input, onPartial: nil)
                XCTFail("\(reply.status) fails")
            } catch {
                XCTAssertTrue(error is AIProviderLimitError, "\(reply.status): \(error)")
                XCTAssertTrue(MangaPageTranslationPolicy.stopsContinuousTranslation(error), "\(reply.status)")
                XCTAssertEqual(MangaPageTranslationPolicy.failureCategory(error), "quota", "\(reply.status)")
            }
            XCTAssertEqual(client.requests.count, 1, "\(reply.status) is not asked again")
        }
    }

    /// A follow-up refused after a cut answer (2.5.0): the finished blocks
    /// are kept, with the refusal as the page's failure.
    func testARefusalAfterSomeBlocksKeepsThem() async throws {
        let client = PageScriptClient([
            .init(status: 200, body: PageFixture.chat(["[1] 甲\n[2] 乙\n[3] 那天"], finish: "length")),
            .init(status: 429, body: #"{"error":{"code":"rate_limit_exceeded"}}"#),
        ])
        let result = try await PageFixture.deepSeek(client).translatePage(PageFixture.input, onPartial: nil)
        XCTAssertEqual(result.translations, [1: "甲", 2: "乙"])
        XCTAssertEqual(result.missing, [3, 4])
        XCTAssertEqual(result.requestCount, 2)
        let failure = try XCTUnwrap(result.failure)
        XCTAssertEqual(failure as? AIProviderLimitError, AIProviderLimitError(statusCode: 429, code: "rate_limit_exceeded"))
        XCTAssertTrue(MangaPageTranslationPolicy.stopsContinuousTranslation(failure))

        let whole = PageScriptClient([.init(status: 200, body: PageFixture.chat(["[1] 甲\n[2] 乙\n[3] 丙\n[4] 丁"]))])
        let done = try await PageFixture.deepSeek(whole).translatePage(PageFixture.input, onPartial: nil)
        XCTAssertNil(done.failure, "a page that went through has no failure")
    }

    func testThePlanTranslatesAPageAndItsUsedUpQuotaStopsContinuousTranslation() async throws {
        let client = PageScriptClient([.init(status: 200, body: PageFixture.plan(["[1] 甲\n[2] 乙", "\n[3] 丙\n[4] 丁"]))])
        let result = try await PageFixture.planService(client).translatePage(PageFixture.input, onPartial: nil)
        XCTAssertEqual(result.translations, [1: "甲", 2: "乙", 3: "丙", 4: "丁"])
        XCTAssertEqual(client.requests.first?.url, ChatGPTPlan.responsesURL)

        let limited = PageScriptClient([.init(
            status: 429,
            body: #"{"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"You have hit your usage limit."}}"#
        )])
        do {
            _ = try await PageFixture.planService(limited).translatePage(PageFixture.input, onPartial: nil)
            XCTFail("a used-up plan fails")
        } catch {
            XCTAssertEqual(error as? ServiceError, .planUsageLimitReached)
            XCTAssertTrue(MangaPageTranslationPolicy.stopsContinuousTranslation(error))
        }
        XCTAssertEqual(limited.requests.count, 1, "a used-up plan is not asked again")
    }

    func testAPageThatCannotBeSentMakesNoRequest() async throws {
        let client = PageScriptClient([])
        let empty = MangaPageTranslationInput(
            blocks: [MangaPageTextBlock(number: 1, text: "  ")], sourceLanguage: .japanese, targetLanguage: .simplifiedChinese
        )
        do {
            _ = try await PageFixture.deepSeek(client).translatePage(empty, onPartial: nil)
            XCTFail("an empty page fails")
        } catch {
            XCTAssertEqual(error as? ServiceError, .emptyText)
        }
        XCTAssertTrue(client.requests.isEmpty)
    }

    func testTheProxyTranslatesBlockByBlockWithThePageAsContext() async throws {
        let client = PageScriptClient([
            .init(status: 200, body: #"{"translatedText":"喂，等等！"}"#),
            .init(status: 503, body: ""),
            .init(status: 200, body: #"{"translatedText":"那天夜里……"}"#),
            .init(status: 200, body: #"{"translatedText":"是！"}"#),
        ])
        let service = BackendTranslationService(
            configuration: BackendTranslationConfiguration(
                endpoint: URL(string: "https://proxy.example.test/translate")!, model: "house", accessToken: "token"
            ),
            client: client
        )
        XCTAssertEqual(service.pageTranslationPlan(for: PageFixture.input).mode, .perBlock)
        XCTAssertEqual(service.pageTranslationPlan(for: PageFixture.input).requestCount, 4)
        let handed = HandedOn()
        let result = try await service.translatePage(PageFixture.input) { await handed.add($0) }
        XCTAssertEqual(result.translations, [1: "喂，等等！", 3: "那天夜里……", 4: "是！"])
        XCTAssertEqual(result.missing, [2], "a passing failure leaves its block in the original")
        XCTAssertEqual(result.failure as? ServiceError, .temporarilyUnavailable, "and is the page's failure")
        XCTAssertEqual(result.requestCount, 4)
        XCTAssertEqual(result.providerIdentifier, BackendTranslationService.providerIdentifier)
        let first = try PageFixture.body(XCTUnwrap(client.requests.first))
        XCTAssertEqual(first["text"] as? String, "おい、待てよ！")
        XCTAssertEqual(first["context"] as? String, "おい、待てよ！ なんだよ その夜…… はい！")
        let count = await handed.calls
        XCTAssertEqual(count, 3)

        let refused = PageScriptClient([.init(status: 401, body: "")])
        let stopped = BackendTranslationService(configuration: service.configuration, client: refused)
        do {
            _ = try await stopped.translatePage(PageFixture.input, onPartial: nil)
            XCTFail("a refused proxy stops the page")
        } catch {
            XCTAssertEqual(error as? ServiceError, .authenticationFailed)
        }
        XCTAssertEqual(refused.requests.count, 1, "nothing more is sent after a refusal")

        // Out of quota after a block (2.5.0): that block is kept and nothing more is sent.
        let limited = PageScriptClient([
            .init(status: 200, body: #"{"translatedText":"喂，等等！"}"#),
            .init(status: 429, body: ""),
        ])
        let kept = try await BackendTranslationService(configuration: service.configuration, client: limited)
            .translatePage(PageFixture.input, onPartial: nil)
        XCTAssertEqual(kept.translations, [1: "喂，等等！"])
        XCTAssertEqual(kept.missing, [2, 3, 4])
        XCTAssertEqual(kept.requestCount, 2)
        XCTAssertTrue(kept.failure is AIProviderLimitError)
        XCTAssertEqual(limited.requests.count, 2)
    }

    func testTheDirectPlanSaysHowManyRequestsAPageTakes() {
        let service = PageFixture.deepSeek(PageScriptClient([]))
        let plan = service.pageTranslationPlan(for: PageFixture.input)
        XCTAssertEqual(plan, MangaPageTranslationPlan(mode: .wholePage, requestCount: 1, blockCount: 4, characterCount: 19))
    }

    func testTheMockAnswersThroughTheNumberedProtocol() async throws {
        let handed = HandedOn()
        let streaming = MockTranslationService(streamsPartialText: true, pieceDelay: .milliseconds(1))
        let result = try await streaming.translatePage(PageFixture.input) { await handed.add($0) }
        XCTAssertEqual(result.translations, [
            1: MockTranslationService.pageTranslationText(number: 1),
            2: MockTranslationService.pageTranslationText(number: 2),
            3: MockTranslationService.pageTranslationText(number: 3),
            4: MockTranslationService.pageTranslationText(number: 4),
        ])
        let blocks = await handed.blocks
        XCTAssertEqual(blocks.map(\.number), [1, 2, 3, 4])

        let missing = MockTranslationService(pageBehavior: MockPageTranslationBehavior(missingNumbers: [2]))
        let partial = try await missing.translatePage(PageFixture.input, onPartial: nil)
        XCTAssertEqual(partial.missing, [2])

        for (failure, expected) in [
            (MockPageTranslationBehavior.Failure.formatMismatch, MangaPageTranslationError.formatMismatch as any Error),
            (.usageLimit, ServiceError.planUsageLimitReached),
            (.unavailable, ServiceError.temporarilyUnavailable),
        ] {
            let failing = MockTranslationService(pageBehavior: MockPageTranslationBehavior(failure: failure))
            do {
                _ = try await failing.translatePage(PageFixture.input, onPartial: nil)
                XCTFail("\(failure) fails")
            } catch {
                XCTAssertEqual(String(describing: error), String(describing: expected))
            }
        }
    }
}

final class ComicPageTranslationStoreTests: XCTestCase {
    private var root: URL!
    private let book = UUID(uuidString: "8F0B1C6E-2D7A-4C1B-9E3F-00000000A001")!
    private let otherBook = UUID(uuidString: "8F0B1C6E-2D7A-4C1B-9E3F-00000000A002")!

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("page-translations-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: root)
    }

    private func store(now: Date = Date(timeIntervalSince1970: 1_800_000_000)) -> ComicPageTranslationStore {
        ComicPageTranslationStore(rootDirectoryURL: root, now: { now })
    }

    private func key(_ page: String = "page-a", provider: String = "provider-1", target: LanguageCode = .simplifiedChinese) -> ComicPageTranslationKey {
        ComicPageTranslationKey(pageFingerprint: page, targetLanguage: target, providerVersion: provider)
    }

    private var bookDirectory: URL {
        root.appendingPathComponent("ComicPageTranslations").appendingPathComponent(book.uuidString.lowercased())
    }

    func testBlocksAreSavedPerPageAndReadBack() {
        let store = store()
        XCTAssertTrue(store.translations(for: key(), bookID: book).isEmpty)
        XCTAssertTrue(store.save(["b1": "甲", "b2": "乙"], source: "direct-ai-deepSeek", for: key(), bookID: book))
        XCTAssertTrue(store.save(["b2": "乙乙", "b3": "丙"], source: "mock", for: key(), bookID: book))
        let page = store.translations(for: key(), bookID: book)
        XCTAssertEqual(page.mapValues(\.text), ["b1": "甲", "b2": "乙乙", "b3": "丙"])
        XCTAssertEqual(page["b1"]?.source, "direct-ai-deepSeek")
        XCTAssertEqual(page["b3"]?.source, "mock")
        XCTAssertEqual(page["b3"]?.savedAt, 1_800_000_000_000)
        // A fresh store reads the same from disk.
        XCTAssertEqual(self.store().translations(for: key(), bookID: book), page)
        XCTAssertFalse(FileManager.default.fileExists(atPath: bookDirectory.path + "/x.part"))
    }

    func testAnotherServiceLanguageOrProtocolIsAnotherTranslation() {
        let store = store()
        store.save(["b1": "甲"], source: "a", for: key(), bookID: book)
        XCTAssertTrue(store.translations(for: key(provider: "provider-2"), bookID: book).isEmpty)
        XCTAssertTrue(store.translations(for: key(target: .english), bookID: book).isEmpty)
        let otherProtocol = ComicPageTranslationKey(
            pageFingerprint: "page-a", targetLanguage: .simplifiedChinese, providerVersion: "provider-1",
            protocolVersion: "manga-page-v0"
        )
        XCTAssertTrue(store.translations(for: otherProtocol, bookID: book).isEmpty)
        XCTAssertTrue(store.translations(for: key("page-b"), bookID: book).isEmpty)
        XCTAssertTrue(store.translations(for: key(), bookID: otherBook).isEmpty)
    }

    func testInvalidatingABlockForgetsItInEveryTranslationOfThePageOnly() {
        let store = store()
        store.save(["b1": "甲", "b2": "乙"], source: "a", for: key(), bookID: book)
        store.save(["b1": "A", "b2": "B"], source: "b", for: key(provider: "provider-2", target: .english), bookID: book)
        store.save(["b1": "页二"], source: "a", for: key("page-b"), bookID: book)
        XCTAssertTrue(store.invalidate(blockKeys: ["b1"], pageFingerprint: "page-a", bookID: book))
        XCTAssertEqual(store.translations(for: key(), bookID: book).mapValues(\.text), ["b2": "乙"])
        XCTAssertEqual(store.translations(for: key(provider: "provider-2", target: .english), bookID: book).mapValues(\.text), ["b2": "B"])
        XCTAssertEqual(store.translations(for: key("page-b"), bookID: book).mapValues(\.text), ["b1": "页二"])
        // A page left without blocks leaves no file.
        store.invalidate(blockKeys: ["b1"], pageFingerprint: "page-b", bookID: book)
        let files = (try? FileManager.default.contentsOfDirectory(atPath: bookDirectory.path)) ?? []
        XCTAssertEqual(files.count, 2)
    }

    func testAnUnreadableFileIsSetAsideAndThePageStartsOver() throws {
        let store = store()
        store.save(["b1": "甲"], source: "a", for: key(), bookID: book)
        let file = try XCTUnwrap(FileManager.default.contentsOfDirectory(at: bookDirectory, includingPropertiesForKeys: nil).first)
        try Data("{ not json".utf8).write(to: file)
        XCTAssertTrue(store.translations(for: key(), bookID: book).isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path + ".corrupt"))
        XCTAssertEqual(try Data(contentsOf: file.appendingPathExtension("corrupt")), Data("{ not json".utf8))
        XCTAssertTrue(store.save(["b2": "乙"], source: "a", for: key(), bookID: book))
        XCTAssertEqual(store.translations(for: key(), bookID: book).mapValues(\.text), ["b2": "乙"])
    }

    func testABookIsClearedAndItsSizeCounted() {
        let store = store()
        XCTAssertEqual(store.byteCount(for: book), 0)
        store.save(["b1": "甲"], source: "a", for: key(), bookID: book)
        store.save(["b1": "乙"], source: "a", for: key("page-b"), bookID: book)
        store.save(["b1": "丙"], source: "a", for: key(), bookID: otherBook)
        let size = store.byteCount(for: book)
        XCTAssertGreaterThan(size, 100)
        store.removeBook(book)
        XCTAssertEqual(store.byteCount(for: book), 0)
        XCTAssertTrue(store.translations(for: key(), bookID: book).isEmpty)
        XCTAssertEqual(store.translations(for: key(), bookID: otherBook).mapValues(\.text), ["b1": "丙"])
    }

    func testMovingABookCarriesItsPagesAndTheTargetWinsAClash() {
        let store = store()
        store.save(["b1": "旧甲", "b2": "旧乙"], source: "a", for: key(), bookID: book)
        store.save(["b9": "页二"], source: "a", for: key("page-b"), bookID: book)
        // Nothing at the target yet: the whole folder moves.
        XCTAssertTrue(store.move(fromBook: book, toBook: otherBook))
        XCTAssertEqual(store.translations(for: key(), bookID: otherBook).mapValues(\.text), ["b1": "旧甲", "b2": "旧乙"])
        XCTAssertEqual(store.byteCount(for: book), 0)

        // Both have the page: the target's blocks win, the rest join them.
        store.save(["b1": "新甲"], source: "a", for: key(), bookID: book)
        store.save(["b7": "页三"], source: "a", for: key("page-c"), bookID: book)
        XCTAssertTrue(store.move(fromBook: book, toBook: otherBook))
        XCTAssertEqual(store.translations(for: key(), bookID: otherBook).mapValues(\.text), ["b1": "旧甲", "b2": "旧乙"])
        XCTAssertEqual(store.translations(for: key("page-c"), bookID: otherBook).mapValues(\.text), ["b7": "页三"])
        XCTAssertEqual(store.translations(for: key("page-b"), bookID: otherBook).mapValues(\.text), ["b9": "页二"])
        XCTAssertFalse(FileManager.default.fileExists(atPath: bookDirectory.path))
        XCTAssertTrue(store.move(fromBook: book, toBook: otherBook), "moving a book with nothing saved does nothing")
    }

    func testABlockKeyFollowsItsPlaceAndCorrectedText() {
        let bounds = CGRect(x: 0.123, y: 0.456, width: 0.2, height: 0.05)
        let key = ComicPageBlockKey.make(bounds: bounds, text: "おい、\n待てよ！")
        XCTAssertTrue(key.hasPrefix("12,46,20,5#"), key)
        XCTAssertEqual(key, ComicPageBlockKey.make(bounds: bounds.offsetBy(dx: 0.001, dy: 0), text: "おい、待てよ！"))
        XCTAssertNotEqual(key, ComicPageBlockKey.make(bounds: bounds, text: "おい、待ってよ！"))
        XCTAssertNotEqual(key, ComicPageBlockKey.make(bounds: bounds.offsetBy(dx: 0.02, dy: 0), text: "おい、待てよ！"))
    }

    func testSavingFromManyTasksAtOnceKeepsEveryBlock() async {
        let store = store()
        let page = key()
        let book = self.book
        await withTaskGroup(of: Void.self) { group in
            for index in 0 ..< 40 {
                group.addTask { store.save(["b\(index)": "译\(index)"], source: "a", for: page, bookID: book) }
            }
        }
        XCTAssertEqual(store.translations(for: page, bookID: book).count, 40)
    }
}
