import Foundation

// 2.10.0 (R3 batch 3b): the one plain-text request of 原文点词对照. One request,
// no format retry, no JSON check (the answer is the translation's own words
// cut out, or 无); counted once under 翻译. `MockAlignmentAI` keeps what was
// sent for the request-count and 【】 assertions of the tests.

@MainActor
protocol AlignmentAIPort: AnyObject {
    /// Whether a model can be asked at all (a configured model or the AI 代理).
    var isAvailable: Bool { get }
    /// One request. nil: it failed or nothing can be sent; the caller falls back to the dictionary.
    func run(system: String, user: String, maxOutputTokens: Int, temperature: Double) async -> String?
}

@MainActor
final class AlignmentAIService: AlignmentAIPort {
    private let settings: () -> LearningSettings
    private let translationSettings: @MainActor () -> TranslationSettingsStore

    init(
        settings: @escaping () -> LearningSettings = { LearningSettings(defaults: .standard) },
        translationSettings: @escaping @MainActor () -> TranslationSettingsStore = { TranslationSettingsStore() }
    ) {
        self.settings = settings
        self.translationSettings = translationSettings
    }

    var isAvailable: Bool {
        let store = translationSettings()
        if store.provider == .backendProxy, store.backendConfiguration != nil { return true }
        return store.learningConfiguration(settings: settings()) != nil
    }

    func run(system: String, user: String, maxOutputTokens: Int, temperature: Double) async -> String? {
        let learning = settings()
        let store = translationSettings()
        if learning.modelProviderId.isEmpty, store.provider == .backendProxy, let backend = store.backendConfiguration {
            let request = JerreaderStructuredRequestBuilder.request(
                format: .chatCompletions, model: backend.model ?? "", system: system, user: user,
                maxOutputTokens: maxOutputTokens, temperature: temperature
            )
            guard let reply = try? await AIStructuredProxyCaller(configuration: backend).send(request, feature: .translate)
            else { return nil }
            return Self.text(of: reply, format: .chatCompletions)
        }
        guard let configuration = store.learningConfiguration(settings: learning) else { return nil }
        let caller = AIStructuredCaller(configuration: configuration)
        let format = AIStructuredCaller.format(of: configuration.style)
        let extra = AIStructuredCaller.jsonFields(AIRequestTuning.extraFields(
            kind: configuration.provider, style: configuration.style, model: configuration.model,
            reasoning: configuration.reasoning, quick: true
        ))
        let request = JerreaderStructuredRequestBuilder.request(
            format: format, model: configuration.model, system: system, user: user,
            maxOutputTokens: maxOutputTokens, temperature: temperature, extraFields: extra
        )
        guard let reply = try? await caller.send(request, feature: .translate) else { return nil }
        return Self.text(of: reply, format: format)
    }

    private static func text(of reply: JerreaderHTTPResult, format: JerreaderAPIFormat) -> String? {
        guard (200 ..< 300).contains(reply.status), let body = JerreaderStrictJSON.parse(reply.body) else { return nil }
        let text = JerreaderStructuredText.answerText(format: format, body: body)
        return text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : text
    }
}

/// Tests and the UI test: answers from `answer` (the user message in, the reply out; nil = the request failed),
/// after `delayMs`, and keeps every request.
@MainActor
final class MockAlignmentAI: AlignmentAIPort {
    struct Request: Equatable { let system: String; let user: String; let maxOutputTokens: Int; let temperature: Double }

    var isAvailable = true
    var delayMs = 0
    var answer: (String) -> String?
    private(set) var requests: [Request] = []

    init(delayMs: Int = 0, answer: @escaping (String) -> String?) {
        self.delayMs = delayMs
        self.answer = answer
    }

    func run(system: String, user: String, maxOutputTokens: Int, temperature: Double) async -> String? {
        requests.append(Request(system: system, user: user, maxOutputTokens: maxOutputTokens, temperature: temperature))
        if delayMs > 0 { try? await Task.sleep(nanoseconds: UInt64(delayMs) * 1_000_000) }
        return answer(user)
    }
}

#if DEBUG
extension MockAlignmentAI {
    /// `--jerreader-mock-alignment-ui-test`: the Mock translation is one fixed sentence, so the answers are fixed
    /// too: the first request (a tap on a verb) answers "Mock"; the second (对照 on a selection) answers two
    /// separate parts of the sentence. Each answer takes 2.5 s, so the waiting state can be seen.
    static func forUITest() -> MockAlignmentAI {
        var asked = 0
        return MockAlignmentAI(delayMs: 2500) { _ in
            asked += 1
            return asked == 1 ? "Mock" : "翻译|测试"
        }
    }
}
#endif
