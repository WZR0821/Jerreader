#if DEBUG
import Foundation

/// `--jerreader-usage-ui-fixture` (UI tests, 2.9.0): one request goes through
/// the real service and the real counting with a scripted answer, so the 用量
/// page has numbers a test knows: 9000 in (4000 of them cached), 3000 out, 87 unclassified, one
/// request, under 翻译. Nothing goes over the network.
enum AIUsageUIFixture {
    static let argument = "--jerreader-usage-ui-fixture"

    static var isRequested: Bool { ProcessInfo.processInfo.arguments.contains(argument) }

    static func run() {
        Task.detached {
            let configuration = DirectAITranslationConfiguration(
                provider: .deepSeek,
                endpoint: URL(string: "https://api.deepseek.com/chat/completions")!,
                model: "deepseek-flash",
                apiKey: "fixture-key",
                style: .chatCompletions,
                entryID: DirectAIProviderChoice.deepSeek.rawValue
            )
            let service = DirectAITranslationService(
                configuration: configuration,
                client: ScriptedUsageClient(),
                usageRecorder: AIUsageRecorder.shared
            )
            _ = try? await AIUsageContext.$feature.withValue(.translate) {
                try await service.translate(
                    text: "Hello.", sourceLanguage: .english, targetLanguage: .simplifiedChinese
                )
            }
        }
    }
}

private struct ScriptedUsageClient: BackendTranslationHTTPClient {
    private static let lines = [
        #"data: {"choices":[{"index":0,"delta":{"content":"你好。"},"finish_reason":"stop"}]}"#,
        "",
        #"data: {"choices":[],"usage":{"prompt_tokens":9000,"completion_tokens":3000,"total_tokens":12087,"prompt_tokens_details":{"cached_tokens":4000}}}"#,
        "",
        "data: [DONE]",
    ]

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        (Data(Self.lines.joined(separator: "\n").utf8), response(for: request))
    }

    func lines(
        for request: URLRequest,
        response handle: (HTTPURLResponse) async throws -> Void,
        line: (String) async throws -> Bool
    ) async throws {
        try await handle(response(for: request))
        for text in Self.lines {
            guard try await line(text) else { return }
        }
    }

    private func response(for request: URLRequest) -> HTTPURLResponse {
        HTTPURLResponse(
            url: request.url!, statusCode: 200, httpVersion: "HTTP/1.1",
            headerFields: ["Content-Type": "text/event-stream"]
        )!
    }
}
#endif
