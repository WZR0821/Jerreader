import Foundation
import SwiftData

// 2.10.0 (R3 batch 2): what the learning tasks send through. `LearningAIPort` is
// the Swift side of Android's `StructuredAIPort`: the app's `LearningAIService`
// (the real send, counted per request) or `MockLearningAI` (tests and the
// device tests that must not reach the network). Both run the one flow,
// `JerreaderStructuredCall.run`, so a mock exercises the same extract, strict
// JSON, structure check and local validation as a real call.

/// Why nothing was sent.
enum LearningAIStop: Equatable, Sendable {
    /// An automatic task met the day's token cap.
    case dailyLimit
    /// No model is set up or signed in for it.
    case notConfigured
    case noConsent
}

/// `result` is nil only when `stopped` is set. `limitNotice` is true when a manual
/// call went ahead at or over the day's cap (the screen tells the reader).
/// `quotaExhausted` is true when the service refused for a used-up quota or
/// balance, which another try cannot cure.
struct LearningAIResponse<Item> {
    var result: JerreaderStructuredResult<Item>?
    var stopped: LearningAIStop?
    var limitNotice = false
    var quotaExhausted = false
}

extension LearningAIResponse: Sendable where Item: Sendable {}

@MainActor
protocol LearningAIPort: AnyObject {
    /// One structured call of a learning function; `validator` is its structure check plus local per-item check.
    /// `auto` is a background task (held by the day's cap); a manual one is never held.
    func run<V: JerreaderStructuredValidator & Sendable>(
        feature: AIUsageFeature, system: String, user: String, validator: V, auto: Bool, maxOutputTokens: Int
    ) async -> LearningAIResponse<V.Item> where V.Item: Sendable
}

/// What a refusal body says about the quota (the same words as Android's check).
enum LearningAIQuota {
    static let keywords = ["quota", "limit", "insufficient", "额度", "余额", "用完"]

    static func isExhausted(status: Int, body: Data) -> Bool {
        guard status >= 400 else { return false }
        let text = String(decoding: body.prefix(2_048), as: UTF8.self).lowercased()
        return keywords.contains { text.contains($0) }
    }
}

// MARK: - The app's port

/// The real port: the learning model when one is chosen under 学习与 AI and can be called, else the model the AI
/// features use, or the AI 代理 when that is how the reader translates. Every request counts one usage record under
/// the task's feature. The day's cap is checked before the first request of a call.
@MainActor
final class LearningAIService: LearningAIPort {
    private let settings: () -> LearningSettings
    private let translationSettings: @MainActor () -> TranslationSettingsStore
    private let tokensToday: @MainActor () -> Int

    init(
        settings: @escaping () -> LearningSettings = { LearningSettings(defaults: .standard) },
        translationSettings: @escaping @MainActor () -> TranslationSettingsStore = { TranslationSettingsStore() },
        tokensToday: @escaping @MainActor () -> Int
    ) {
        self.settings = settings
        self.translationSettings = translationSettings
        self.tokensToday = tokensToday
    }

    func run<V: JerreaderStructuredValidator & Sendable>(
        feature: AIUsageFeature, system: String, user: String, validator: V, auto: Bool, maxOutputTokens: Int
    ) async -> LearningAIResponse<V.Item> where V.Item: Sendable {
        let revision = LearningAttempt.revision
        if auto {
            let before = settings()
            guard await LearningNetwork.isOnWiFi(allowMetered: !before.wifiOnly),
                  before == settings(), revision == LearningAttempt.revision, before.allowsAutomatic(feature) else {
                return LearningAIResponse(result: nil, stopped: .noConsent)
            }
        }
        let learning = settings()
        let verdict = LearningUsageCap.verdict(
            auto: auto, tokensToday: learning.dailyTokenCap > 0 ? tokensToday() : 0, cap: learning.dailyTokenCap
        )
        if verdict == .stopped { return LearningAIResponse(result: nil, stopped: .dailyLimit) }
        let store = translationSettings()
        let reply = LastReply()
        let observe: @Sendable (Int, Data) -> Void = { status, body in reply.set(status, body) }
        let result: JerreaderStructuredResult<V.Item>
        if learning.modelProviderId.isEmpty, store.provider == .backendProxy, let backend = store.backendConfiguration {
            result = await AIStructuredProxyCaller(configuration: backend, client: URLSessionBackendTranslationHTTPClient.learning).run(
                feature: feature, system: system, user: user, validator: validator,
                maxOutputTokens: maxOutputTokens, observe: observe
            )
        } else if let configuration = store.learningConfiguration(settings: learning) {
            result = await AIStructuredCaller(configuration: configuration, client: URLSessionBackendTranslationHTTPClient.learning).run(
                feature: feature, system: system, user: user, validator: validator,
                maxOutputTokens: maxOutputTokens, observe: observe
            )
        } else {
            return LearningAIResponse(result: nil, stopped: .notConfigured)
        }
        if auto && (revision != LearningAttempt.revision || !settings().allowsAutomatic(feature)) {
            return LearningAIResponse(result: nil, stopped: .noConsent)
        }
        let last = reply.get()
        return LearningAIResponse(
            result: result, stopped: nil, limitNotice: verdict == .allowedWithNotice,
            quotaExhausted: LearningAIQuota.isExhausted(status: last.status, body: last.body)
        )
    }

    /// The last HTTP answer of a call, kept for the quota check.
    private final class LastReply: @unchecked Sendable {
        private let lock = NSLock()
        private var status = 0
        private var body = Data()

        func set(_ status: Int, _ body: Data) {
            lock.lock()
            self.status = status
            self.body = body
            lock.unlock()
        }

        func get() -> (status: Int, body: Data) {
            lock.lock()
            defer { lock.unlock() }
            return (status, body)
        }
    }
}

// MARK: - The mock

/// 结构化调用的 Mock: every request goes through the real flow; the answer text comes from `answer` (nil = the request
/// failed with a 500). `requests` keeps what was sent, for request-count and prompt assertions.
@MainActor
final class MockLearningAI: LearningAIPort {
    /// The answer text of a request; nil = the request failed with a 500. Runs off the main actor, so it must not touch app state.
    var answer: @Sendable (JerreaderStructuredRequest) -> String?
    var stopped: LearningAIStop?
    var quotaExhausted = false
    private let log = RequestLog()

    var requests: [JerreaderStructuredRequest] { log.all() }

    init(answer: @escaping @Sendable (JerreaderStructuredRequest) -> String?) {
        self.answer = answer
    }

    func run<V: JerreaderStructuredValidator & Sendable>(
        feature: AIUsageFeature, system: String, user: String, validator: V, auto: Bool, maxOutputTokens: Int
    ) async -> LearningAIResponse<V.Item> where V.Item: Sendable {
        if let stopped { return LearningAIResponse(result: nil, stopped: stopped) }
        let answer = self.answer
        let log = self.log
        let result = await JerreaderStructuredCall.run(
            format: .chatCompletions, model: "mock", system: system, user: user, validator: validator,
            maxOutputTokens: maxOutputTokens, allowFormatRetry: false
        ) { @Sendable request in
            log.add(request)
            guard let text = answer(request) else { return JerreaderHTTPResult(status: 500, body: Data()) }
            let body = JerreaderJSONValue.object([
                "choices": .array([.object(["message": .object(["role": .string("assistant"), "content": .string(text)])])]),
            ])
            return JerreaderHTTPResult(status: 200, body: Data(body.serialized().utf8))
        }
        return LearningAIResponse(result: result, stopped: nil, quotaExhausted: quotaExhausted)
    }

    private final class RequestLog: @unchecked Sendable {
        private let lock = NSLock()
        private var kept: [JerreaderStructuredRequest] = []
        func add(_ request: JerreaderStructuredRequest) { lock.lock(); kept.append(request); lock.unlock() }
        func all() -> [JerreaderStructuredRequest] { lock.lock(); defer { lock.unlock() }; return kept }
    }
}

extension LearningSettings {
    func allowsAutomatic(_ feature: AIUsageFeature) -> Bool {
        LearningSessionRules.allowsAutomatic(consent: sentencesConsent, history: savesHistory, paused: queuePaused,
            quiet: proactivity == .quiet, autoQuiz: autoQuiz, quiz: feature == .quiz)
    }
}
