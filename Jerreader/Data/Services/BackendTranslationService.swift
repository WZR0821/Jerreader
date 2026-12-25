import CryptoKit
import Foundation

protocol BackendTranslationHTTPClient: Sendable {
    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse)

    /// Sends `request` and hands its body on a line at a time while it
    /// arrives (2.1.0), without the line breaks and with the blank lines
    /// that end Server-Sent Events. `response` sees the status first and may
    /// throw to stop; `line` returns false to stop reading. Stopping early,
    /// or being cancelled, closes the connection.
    func lines(
        for request: URLRequest,
        response: (HTTPURLResponse) async throws -> Void,
        line: (String) async throws -> Bool
    ) async throws
}

extension BackendTranslationHTTPClient {
    /// For a client that only has whole bodies: the lines once all have arrived.
    func lines(
        for request: URLRequest,
        response: (HTTPURLResponse) async throws -> Void,
        line: (String) async throws -> Bool
    ) async throws {
        let (data, http) = try await data(for: request)
        try await response(http)
        for text in AIStreamLineSplitter.lines(of: data) {
            try Task.checkCancellation()
            guard try await line(text) else { return }
        }
    }
}

struct URLSessionBackendTranslationHTTPClient: BackendTranslationHTTPClient, ChatGPTPlanHTTPClient {
    /// The session `lines` reads streams with (2.1.0). A shown stream asks
    /// to wait 80 s for its next bytes, and the shared session's own limit
    /// is 60 s; which of the two URLSession keeps when a request asks for
    /// more is not documented, so this session's limit is 80 s too and an
    /// 80 s request is not cut at 60 s either way. Requests read in one
    /// piece (`data`) keep the shared session.
    static let streamingSession: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = DirectAITranslationService.streamingRequestTimeout
        #if DEBUG
        U6AI.install(configuration)
        #endif
        return URLSession(configuration: configuration)
    }()

    private let session: URLSession
    private let streamingSession: URLSession

    init(
        session: URLSession = .shared,
        streamingSession: URLSession = URLSessionBackendTranslationHTTPClient.streamingSession
    ) {
        #if DEBUG && targetEnvironment(simulator)
        // The fixture may run after .shared has been created. Install its
        // offline handler on non-streaming requests as well (e.g. balance).
        if U6AI.isOn && session === URLSession.shared {
            let configuration = URLSessionConfiguration.ephemeral
            U6AI.install(configuration)
            self.session = URLSession(configuration: configuration)
        } else {
            self.session = session
        }
        #else
        self.session = session
        #endif
        self.streamingSession = streamingSession
    }

    #if DEBUG && targetEnvironment(simulator)
    /// Drive the reader's real loading and retry states without a DNS lookup or a network connection.
    private func simulateReaderFailure(_ request: URLRequest) async throws {
        let process = ProcessInfo.processInfo
        guard process.arguments.contains("--jerreader-learning-ui-fixture"),
              process.environment["JERREADER_U6_READER_OFFLINE"] == "1" else { return }
        if request.url?.host == "loading.invalid" { try await Task.sleep(for: .seconds(40)) }
        throw URLError(.notConnectedToInternet)
    }
    #endif

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        #if DEBUG && targetEnvironment(simulator)
        try await simulateReaderFailure(request)
        #endif
        let (data, response) = try await session.data(for: request)
        guard let response = response as? HTTPURLResponse else {
            throw ServiceError.temporarilyUnavailable
        }
        return (data, response)
    }

    func lines(
        for request: URLRequest,
        response: (HTTPURLResponse) async throws -> Void,
        line: (String) async throws -> Bool
    ) async throws {
        #if DEBUG && targetEnvironment(simulator)
        try await simulateReaderFailure(request)
        #endif
        let (bytes, urlResponse) = try await streamingSession.bytes(for: request)
        let task = bytes.task
        var finished = false
        // Leaving early, by a throw, a cancellation or `line`, closes the connection.
        defer { if !finished { task.cancel() } }
        guard let http = urlResponse as? HTTPURLResponse else {
            throw ServiceError.temporarilyUnavailable
        }
        try await response(http)
        // `bytes.lines` would drop the blank lines that end an event and
        // break a line at U+2028, so the bytes are split here.
        var splitter = AIStreamLineSplitter()
        for try await byte in bytes {
            if let text = splitter.append(byte) {
                guard try await line(text) else { return }
            }
        }
        if let text = splitter.finish() { _ = try await line(text) }
        finished = true
    }
}

struct BackendTranslationService: TranslationService, ContextExplanationService, AIActionService {
    static let providerIdentifier = "ai-backend-proxy"
    static let explanationRequestTimeout: TimeInterval = 60

    let configuration: BackendTranslationConfiguration
    private let client: any BackendTranslationHTTPClient
    private let usageRecorder: any AIUsageRecording

    init(
        configuration: BackendTranslationConfiguration,
        client: any BackendTranslationHTTPClient = URLSessionBackendTranslationHTTPClient(),
        usageRecorder: any AIUsageRecording = AIUsageRecorder.shared
    ) {
        self.configuration = configuration
        self.client = client
        self.usageRecorder = usageRecorder
    }

    /// Counts one request the proxy was sent (2.9.0). The proxy reports no
    /// usage, so both sides are estimated from the text.
    private func recordRequest(sent: [String?], received: String, succeeded: Bool,
                               cancelled: Bool = false, transportSucceeded: Bool = true) {
        usageRecorder.record(AIUsageRecord.make(
            feature: AIUsageContext.feature,
            providerID: AIUsageRecord.proxyID,
            model: configuration.model ?? "default",
            reported: nil,
            inputText: sent.compactMap { $0 }.joined(),
            outputText: received,
            succeeded: succeeded, cancelled: cancelled, transportSucceeded: transportSucceeded
        ))
    }

    /// A non-2xx answer: one failure, no tokens, nothing estimated.
    private func recordRefused() {
        usageRecorder.record(AIUsageRecord.refused(
            feature: AIUsageContext.feature,
            providerID: AIUsageRecord.proxyID,
            model: configuration.model ?? "default"
        ))
    }

    var providerVersion: String {
        Self.providerVersion(for: configuration)
    }

    static func providerVersion(for configuration: BackendTranslationConfiguration) -> String {
        let value = [
            configuration.endpoint.absoluteString,
            configuration.model ?? "default",
            configuration.translationPromptTemplate,
            configuration.grammarAnalysisPromptTemplate,
            "jerreader-proxy-v1",
        ].joined(separator: "\u{001F}")
        let digest = SHA256.hash(data: Data(value.utf8))
        return digest.prefix(12).map { String(format: "%02x", $0) }.joined()
    }

    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        try await translate(
            text: text,
            context: nil,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage
        )
    }

    func translate(
        text: String,
        context: String?,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        let sourceText = TranslationCacheStore.normalizedText(text)
        let normalizedContext = context.map(TranslationCacheStore.normalizedText)
            .flatMap { value in
                value.isEmpty || value == sourceText ? nil : value
            }
        guard !sourceText.isEmpty else { throw ServiceError.emptyText }
        guard sourceText.count <= 2_000 else { throw ServiceError.textTooLong }
        guard let sourceLanguage,
              LanguageCode.allCases.contains(sourceLanguage),
              LanguageCode.allCases.contains(targetLanguage),
              sourceLanguage != targetLanguage
        else {
            throw ServiceError.unsupportedLanguage
        }
        guard configuration.endpoint.scheme?.lowercased() == "https",
              configuration.endpoint.host?.isEmpty == false
        else {
            throw ServiceError.invalidConfiguration
        }

        let body = RequestBody(
            text: sourceText,
            context: normalizedContext,
            sourceLanguage: sourceLanguage.rawValue,
            targetLanguage: targetLanguage.rawValue,
            model: configuration.model,
            prompt: AIPromptTemplateDefaults.rendered(
                configuration.translationPromptTemplate,
                sourceLanguage: sourceLanguage,
                targetLanguage: targetLanguage
            )
        )
        var request = URLRequest(url: configuration.endpoint)
        request.httpMethod = "POST"
        request.timeoutInterval = 30
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("1", forHTTPHeaderField: "X-Jerreader-Translation-Protocol")
        request.setValue(
            TranslationCacheStore.cacheKey(
                text: sourceText,
                contextText: normalizedContext,
                sourceLanguage: sourceLanguage,
                targetLanguage: targetLanguage,
                providerIdentifier: Self.providerIdentifier,
                providerVersion: providerVersion
            ),
            forHTTPHeaderField: "X-Jerreader-Idempotency-Key"
        )
        if let token = configuration.accessToken, !token.isEmpty {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        request.httpBody = try JSONEncoder().encode(body)

        let sent = [body.prompt, body.text, body.context]
        let data: Data
        let response: HTTPURLResponse
        try Task.checkCancellation()
        do {
            (data, response) = try await client.data(for: request)
        } catch is CancellationError {
            recordRequest(sent: sent, received: "", succeeded: false, cancelled: true, transportSucceeded: false)
            throw CancellationError()
        } catch let error as ServiceError {
            recordRequest(sent: sent, received: "", succeeded: false, transportSucceeded: false)
            throw error
        } catch {
            recordRequest(sent: sent, received: "", succeeded: false, transportSucceeded: false)
            throw ServiceError.temporarilyUnavailable
        }

        // 401/403 a key, 400/404/405/415/422 the settings, 402/429 or a
        // quota, rate or billing code a used-up balance (2.5.0), else passing.
        guard (200 ..< 300).contains(response.statusCode) else {
            recordRefused()
            throw AIProviderFailureKind.error(statusCode: response.statusCode, body: data)
        }

        let payload: ResponseBody
        do {
            payload = try JSONDecoder().decode(ResponseBody.self, from: data)
        } catch {
            recordRequest(sent: sent, received: "", succeeded: false)
            throw ServiceError.resultNotFound
        }
        guard let translatedText = TranslationOutputPolicy.displayText(
            payload.translatedText ?? payload.translation ?? ""
        ) else {
            recordRequest(sent: sent, received: "", succeeded: false)
            throw ServiceError.resultNotFound
        }
        recordRequest(sent: sent, received: translatedText, succeeded: true)

        return TranslationResult(
            sourceText: sourceText,
            translatedText: translatedText,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            providerIdentifier: Self.providerIdentifier,
            providerVersion: providerVersion,
            isFromCache: false
        )
    }

    func explain(
        _ explanationRequest: ContextExplanationRequest
    ) async throws -> ContextExplanationResult {
        let explanationRequest = ContextExplanationInputPolicy.prepared(
            explanationRequest
        )
        let focusedText = explanationRequest.focusedText
        let context = [explanationRequest.contextText,
            explanationRequest.isWordLookup ? explanationRequest.dictionaryEntry.map {
                "词典候选资料（仅供参考，若不适合原句请指出）：\n" + $0
            } : nil].compactMap { $0 }.joined(separator: "\n\n").nilIfBlankForLookup
        guard !focusedText.isEmpty else { throw ServiceError.emptyText }
        guard focusedText.count <= 2_000 else { throw ServiceError.textTooLong }
        guard configuration.endpoint.scheme?.lowercased() == "https",
              configuration.endpoint.host?.isEmpty == false
        else {
            throw ServiceError.invalidConfiguration
        }

        var request = URLRequest(url: configuration.endpoint)
        request.httpMethod = "POST"
        // Grammar analysis is intentionally allowed more time than a normal
        // translation. Reasoning-capable models commonly need longer than the
        // old 30–35 second window, which made an otherwise healthy request look
        // like a permanent failure in the explanation sheet.
        request.timeoutInterval = Self.explanationRequestTimeout
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("1", forHTTPHeaderField: "X-Jerreader-Translation-Protocol")
        if let token = configuration.accessToken, !token.isEmpty {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        let body = ExplanationRequestBody(
            task: "explain",
            analysisMode: explanationRequest.lens?.mode.rawValue ?? "grammar",
            text: focusedText,
            context: context,
            sourceLanguage: explanationRequest.sourceLanguage?.rawValue,
            responseLanguage: explanationRequest.responseLanguage.rawValue,
            model: configuration.model,
            prompt: explanationRequest.systemInstruction(
                grammarPrompt: AIPromptTemplateDefaults.rendered(
                    configuration.grammarAnalysisPromptTemplate,
                    sourceLanguage: explanationRequest.sourceLanguage,
                    responseLanguage: explanationRequest.responseLanguage,
                    fallback: AIPromptTemplateDefaults.grammarAnalysis
                )
            )
        )
        request.httpBody = try JSONEncoder().encode(body)
        let sent = [body.prompt, body.text, body.context]

        let data: Data
        let response: HTTPURLResponse
        try Task.checkCancellation()
        do {
            (data, response) = try await client.data(for: request)
        } catch is CancellationError {
            recordRequest(sent: sent, received: "", succeeded: false, cancelled: true, transportSucceeded: false)
            throw CancellationError()
        } catch let error as ServiceError {
            recordRequest(sent: sent, received: "", succeeded: false, transportSucceeded: false)
            throw error
        } catch {
            recordRequest(sent: sent, received: "", succeeded: false, transportSucceeded: false)
            throw ServiceError.temporarilyUnavailable
        }

        // 401/403 a key, 400/404/405/415/422 the settings, 402/429 or a
        // quota, rate or billing code a used-up balance (2.5.0), else passing.
        guard (200 ..< 300).contains(response.statusCode) else {
            recordRefused()
            throw AIProviderFailureKind.error(statusCode: response.statusCode, body: data)
        }

        let payload: ExplanationResponseBody
        do {
            payload = try JSONDecoder().decode(ExplanationResponseBody.self, from: data)
        } catch {
            recordRequest(sent: sent, received: "", succeeded: false)
            throw ServiceError.resultNotFound
        }
        guard let explanation = TranslationOutputPolicy.displayText(
            payload.explanation
                ?? payload.answer
                ?? payload.translatedText
                ?? payload.translation
                ?? ""
        ) else {
            recordRequest(sent: sent, received: "", succeeded: false)
            throw ServiceError.resultNotFound
        }
        recordRequest(sent: sent, received: explanation, succeeded: true)
        return ContextExplanationResult(
            explanation: explanation,
            providerIdentifier: Self.providerIdentifier,
            providerVersion: providerVersion
        )
    }

    /// 直译 and 追问 through the proxy (2.1.0): one turn, with the
    /// conversation flattened into `text` and the instruction as `prompt`.
    /// The proxy answers in one piece, so nothing is streamed.
    func respond(
        to actionRequest: AIActionRequest,
        onPartialText: AIPartialTextHandler?
    ) async throws -> AICompletion {
        let text = actionRequest.flattened.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { throw ServiceError.emptyText }
        guard configuration.endpoint.scheme?.lowercased() == "https",
              configuration.endpoint.host?.isEmpty == false
        else {
            throw ServiceError.invalidConfiguration
        }

        var request = URLRequest(url: configuration.endpoint)
        request.httpMethod = "POST"
        request.timeoutInterval = Self.explanationRequestTimeout
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("1", forHTTPHeaderField: "X-Jerreader-Translation-Protocol")
        if let token = configuration.accessToken, !token.isEmpty {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        let body = ExplanationRequestBody(
            task: "explain",
            analysisMode: actionRequest.action.rawValue,
            text: text,
            context: nil,
            sourceLanguage: actionRequest.sourceLanguage?.rawValue,
            responseLanguage: actionRequest.responseLanguage.rawValue,
            model: configuration.model,
            prompt: actionRequest.instruction
        )
        request.httpBody = try JSONEncoder().encode(body)
        let sent = [body.prompt, body.text]

        let data: Data
        let response: HTTPURLResponse
        try Task.checkCancellation()
        do {
            (data, response) = try await client.data(for: request)
        } catch is CancellationError {
            recordRequest(sent: sent, received: "", succeeded: false, cancelled: true, transportSucceeded: false)
            throw CancellationError()
        } catch let error as ServiceError {
            recordRequest(sent: sent, received: "", succeeded: false, transportSucceeded: false)
            throw error
        } catch {
            recordRequest(sent: sent, received: "", succeeded: false, transportSucceeded: false)
            throw ServiceError.temporarilyUnavailable
        }
        // 401/403 a key, 400/404/405/415/422 the settings, 402/429 or a
        // quota, rate or billing code a used-up balance (2.5.0), else passing.
        guard (200 ..< 300).contains(response.statusCode) else {
            recordRefused()
            throw AIProviderFailureKind.error(statusCode: response.statusCode, body: data)
        }
        let payload: ExplanationResponseBody
        do {
            payload = try JSONDecoder().decode(ExplanationResponseBody.self, from: data)
        } catch {
            recordRequest(sent: sent, received: "", succeeded: false)
            throw ServiceError.resultNotFound
        }
        guard let answer = TranslationOutputPolicy.displayText(
            payload.explanation ?? payload.answer ?? payload.translatedText ?? payload.translation ?? ""
        ) else {
            recordRequest(sent: sent, received: "", succeeded: false)
            throw ServiceError.resultNotFound
        }
        recordRequest(sent: sent, received: answer, succeeded: true)
        return AICompletion(text: answer)
    }

    private struct RequestBody: Encodable {
        let text: String
        let context: String?
        let sourceLanguage: String
        let targetLanguage: String
        let model: String?
        let prompt: String?
    }

    private struct ResponseBody: Decodable {
        let translatedText: String?
        let translation: String?
    }

    private struct ExplanationRequestBody: Encodable {
        let task: String
        let analysisMode: String
        let text: String
        let context: String?
        let sourceLanguage: String?
        let responseLanguage: String
        let model: String?
        let prompt: String?
    }

    private struct ExplanationResponseBody: Decodable {
        let explanation: String?
        let answer: String?
        let translatedText: String?
        let translation: String?
    }
}

struct DirectAITranslationService: StreamingTranslationService, StreamingContextExplanationService, AIActionService {
    static let explanationRequestTimeout: TimeInterval = 60
    /// How long a request whose text shows while it arrives waits for its
    /// next bytes (2.1.0), as Android's STREAM_READ_TIMEOUT_MILLIS: longer
    /// than the reader's own quiet limits (30 s for a translation, 70 s for
    /// an AI answer), so theirs decide and say so in their own words.
    static let streamingRequestTimeout: TimeInterval = 80

    let configuration: DirectAITranslationConfiguration
    private let client: any BackendTranslationHTTPClient
    /// Hands out the access token of a ChatGPT plan; unused by other providers.
    private let planSession: ChatGPTPlanSession
    /// Called when OpenAI says the plan's use was never granted, so the next
    /// sign-in shows the consent page again.
    private let planConsentNeeded: @Sendable () -> Void
    /// Takes the record of every request that goes out (2.9.0).
    private let usageRecorder: any AIUsageRecording

    init(
        configuration: DirectAITranslationConfiguration,
        client: any BackendTranslationHTTPClient = URLSessionBackendTranslationHTTPClient(),
        planSession: ChatGPTPlanSession = .shared,
        planConsentNeeded: @escaping @Sendable () -> Void = { ChatGPTPlanRegistration.setConsentNeeded(true) },
        usageRecorder: any AIUsageRecording = AIUsageRecorder.shared
    ) {
        self.configuration = configuration
        self.client = client
        self.planSession = planSession
        self.planConsentNeeded = planConsentNeeded
        self.usageRecorder = usageRecorder
    }

    /// Counts one request that went out (2.9.0): success, failure or a break
    /// in the stream alike, and each try of a retry. `reported` is what the
    /// service said it cost; without it the sides are estimated from the
    /// text sent (`conversation` and the instruction) and the text received.
    private func recordRequest(
        reported: AIUsage?,
        systemInstruction: String,
        conversation: [AIChatMessage],
        received: String,
        succeeded: Bool,
        cancelled: Bool = false,
        transportSucceeded: Bool = true
    ) {
        let sent = systemInstruction + conversation.filter { $0.role != .system }.map(\.text).joined()
        usageRecorder.record(AIUsageRecord.make(
            feature: AIUsageContext.feature,
            providerID: configuration.usageProviderID,
            model: configuration.model,
            reported: reported,
            inputText: sent,
            outputText: received,
            succeeded: succeeded, cancelled: cancelled, transportSucceeded: transportSucceeded
        ))
    }

    /// A non-2xx answer: one failure, no tokens, nothing estimated (2.9.0:
    /// a refused request is not billed, so it is not estimated either).
    private func recordRefused() {
        usageRecorder.record(AIUsageRecord.refused(
            feature: AIUsageContext.feature,
            providerID: configuration.usageProviderID,
            model: configuration.model
        ))
    }

    var providerIdentifier: String {
        Self.providerIdentifier(for: configuration.provider)
    }

    var providerVersion: String {
        Self.providerVersion(for: configuration)
    }

    static func providerIdentifier(for provider: DirectAIProviderChoice) -> String {
        "direct-ai-\(provider.rawValue)"
    }

    static func providerVersion(for configuration: DirectAITranslationConfiguration) -> String {
        var parts = [
            configuration.provider.rawValue,
            configuration.endpoint.absoluteString,
            configuration.model,
            configuration.translationPromptTemplate,
            configuration.grammarAnalysisPromptTemplate,
            // v2: the context is tagged and the request says not to
            // translate it, so results cached from v1 prompts, which some
            // models answered with the whole paragraph, are not reused.
            "jerreader-direct-api-v2",
        ]
        // Added only when set, so a configuration in its provider's original
        // format keeps the cache identity it had before formats were chosen.
        if configuration.style != configuration.provider.legacyStyle {
            parts.append("style:" + configuration.style.rawValue)
        }
        if let reasoning = configuration.reasoning {
            parts.append("reasoning:" + reasoning.rawValue)
        }
        let value = parts.joined(separator: "\u{001F}")
        let digest = SHA256.hash(data: Data(value.utf8))
        return digest.prefix(12).map { String(format: "%02x", $0) }.joined()
    }

    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        try await translate(
            text: text,
            context: nil,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage
        )
    }

    func translate(
        text: String,
        context: String?,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        try await translate(
            text: text,
            context: context,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            onPartialText: nil
        )
    }

    /// Streams the answer (2.1.0): `onPartialText` sees the text so far,
    /// the result is the whole validated answer.
    func translate(
        text: String,
        context: String?,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode,
        onPartialText: AIPartialTextHandler?
    ) async throws -> TranslationResult {
        let sourceText = TranslationCacheStore.normalizedText(text)
        let normalizedContext = context.map(TranslationCacheStore.normalizedText)
            .flatMap { value in
                value.isEmpty || value == sourceText ? nil : value
            }
        guard !sourceText.isEmpty else { throw ServiceError.emptyText }
        guard sourceText.count <= 2_000 else { throw ServiceError.textTooLong }
        guard let sourceLanguage,
              LanguageCode.allCases.contains(sourceLanguage),
              LanguageCode.allCases.contains(targetLanguage),
              sourceLanguage != targetLanguage
        else {
            throw ServiceError.unsupportedLanguage
        }
        try validateConfiguration()

        let prompt = TranslationPrompt(
            sourceText: sourceText,
            context: normalizedContext,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            template: configuration.translationPromptTemplate
        )
        let answer = try await completion(
            systemInstruction: prompt.systemInstruction,
            conversation: [AIChatMessage(.user, prompt.userContent)],
            onPartialText: onPartialText
        )

        guard let translatedText = TranslationOutputPolicy.displayText(answer.text) else {
            throw ServiceError.resultNotFound
        }

        return TranslationResult(
            sourceText: sourceText,
            translatedText: translatedText,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            providerIdentifier: providerIdentifier,
            providerVersion: providerVersion,
            isFromCache: false
        )
    }

    func explain(
        _ explanationRequest: ContextExplanationRequest
    ) async throws -> ContextExplanationResult {
        try await explain(explanationRequest, onPartialText: nil)
    }

    /// Streams the explanation (2.1.0), as `translate` does the translation.
    func explain(
        _ explanationRequest: ContextExplanationRequest,
        onPartialText: AIPartialTextHandler?
    ) async throws -> ContextExplanationResult {
        let explanationRequest = ContextExplanationInputPolicy.prepared(
            explanationRequest
        )
        let focusedText = explanationRequest.focusedText
        let context = [explanationRequest.contextText,
            explanationRequest.isWordLookup ? explanationRequest.dictionaryEntry.map {
                "词典候选资料（仅供参考，若不适合原句请指出）：\n" + $0
            } : nil].compactMap { $0 }.joined(separator: "\n\n").nilIfBlankForLookup
        guard !focusedText.isEmpty else { throw ServiceError.emptyText }
        guard focusedText.count <= 2_000 else { throw ServiceError.textTooLong }
        try validateConfiguration()

        let systemInstruction = explanationRequest.systemInstruction(
            grammarPrompt: AIPromptTemplateDefaults.rendered(
                configuration.grammarAnalysisPromptTemplate,
                sourceLanguage: explanationRequest.sourceLanguage,
                responseLanguage: explanationRequest.responseLanguage,
                fallback: AIPromptTemplateDefaults.grammarAnalysis
            )
        )
        let userContent: String
        if let context {
            userContent = """
            SELECTED TEXT:
            \(focusedText)

            READING CONTEXT:
            \(context)
            """
        } else {
            userContent = "SELECTED TEXT:\n\(focusedText)"
        }
        let answer = try await completion(
            systemInstruction: systemInstruction,
            conversation: [AIChatMessage(.user, userContent)],
            timeoutInterval: Self.explanationRequestTimeout,
            quick: false,
            onPartialText: onPartialText
        )

        guard let explanation = TranslationOutputPolicy.displayText(answer.text) else {
            throw ServiceError.resultNotFound
        }
        return ContextExplanationResult(
            explanation: explanation,
            providerIdentifier: providerIdentifier,
            providerVersion: providerVersion
        )
    }

    /// 直译 and 追问 (2.1.0): the instruction, then every turn as a message
    /// of its own, for the four formats and the ChatGPT plan alike.
    func respond(
        to request: AIActionRequest,
        onPartialText: AIPartialTextHandler?
    ) async throws -> AICompletion {
        guard request.conversation.contains(where: { $0.role == .user }) else {
            throw ServiceError.emptyText
        }
        try validateConfiguration()
        let answer = try await completion(
            systemInstruction: request.instruction,
            conversation: request.conversation,
            timeoutInterval: Self.explanationRequestTimeout,
            quick: request.action == .literal,
            onPartialText: onPartialText
        )
        guard let text = TranslationOutputPolicy.displayText(answer.text) else {
            throw ServiceError.resultNotFound
        }
        return AICompletion(text: text, usage: answer.usage)
    }

    private func validateConfiguration() throws {
        guard configuration.endpoint.scheme?.lowercased() == "https",
              configuration.endpoint.host?.isEmpty == false,
              !configuration.model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !configuration.apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else {
            throw ServiceError.invalidConfiguration
        }
    }

    /// Sends one request and returns the model's answer. Every format streams
    /// (2.1.0); `onPartialText` sees the visible answer each time it grows.
    /// A service that answers with one JSON body instead is read as before.
    /// - Parameter quick: a translation, as opposed to an explanation; 自动
    ///   reasoning is lighter for it.
    /// - Parameter timeoutInterval: the limit for an answer shown only when
    ///   whole; one shown while it arrives waits `streamingRequestTimeout`.
    private func completion(
        systemInstruction: String,
        conversation: [AIChatMessage],
        timeoutInterval: TimeInterval = 30,
        quick: Bool = true,
        onPartialText: AIPartialTextHandler? = nil
    ) async throws -> AICompletion {
        let timeoutInterval = onPartialText == nil ? timeoutInterval : Self.streamingRequestTimeout
        if configuration.provider.usesAccountSignIn {
            return try await planCompletion(
                systemInstruction: systemInstruction, conversation: conversation,
                timeoutInterval: timeoutInterval, quick: quick, onPartialText: onPartialText
            )
        }
        let request = try makeRequest(
            systemInstruction: systemInstruction,
            conversation: conversation,
            timeoutInterval: timeoutInterval,
            quick: quick
        )
        var reader = AIStreamReader(format: AIStreamFormat(configuration.style))
        // A refused request's body is read (up to 16 KB) for the error code it
        // names, so a used-up balance or rate (2.5.0) is told from a passing
        // failure; `AIProviderFailureKind` reads it with the status.
        var refusedStatus: Int?
        var refusedBody = ""
        // From here the request is sent, and whatever happens is counted (2.9.0).
        func count(_ usage: AIUsage?, received: String, succeeded: Bool, cancelled: Bool = false, completed: Bool = true) {
            recordRequest(
                reported: usage, systemInstruction: systemInstruction, conversation: conversation,
                received: received, succeeded: succeeded, cancelled: cancelled, transportSucceeded: completed
            )
        }
        try Task.checkCancellation()
        do {
            try await streamLines(for: request) { response in
                if !(200 ..< 300).contains(response.statusCode) { refusedStatus = response.statusCode }
            } line: { line in
                if refusedStatus != nil {
                    refusedBody += line + "\n"
                    return refusedBody.utf8.count < 16_384
                }
                if reader.read(line), let onPartialText {
                    await onPartialText(reader.decoder.text)
                }
                return !reader.isFinished
            }
        } catch {
            if refusedStatus != nil {
                // The answer was a refusal; its body broke off.
                recordRefused()
            } else {
                // 2xx, then cancelled, dropped or timed out: the usage that
                // came and the text so far are counted, the rest estimated.
                count(reader.decoder.usage, received: reader.decoder.answer, succeeded: false,
                      cancelled: error is CancellationError || Task.isCancelled, completed: false)
            }
            throw error
        }
        if let refusedStatus {
            recordRefused()
            throw AIProviderFailureKind.error(statusCode: refusedStatus, body: Data(refusedBody.utf8))
        }
        if let body = reader.plainBody {
            let usage = AIUsageAccumulator.usage(inBody: body, format: AIStreamFormat(configuration.style))
            do {
                let text = try decodedText(from: body)
                // An answer with no text is a failure that keeps its usage.
                count(usage, received: text, succeeded: Self.hasAnswerText(text))
                return AICompletion(text: text, usage: usage)
            } catch {
                count(usage, received: "", succeeded: false)
                throw error
            }
        }
        let decoder = reader.decoder
        let usage = decoder.usage
        switch decoder.finish() {
        case .completed:
            count(usage, received: decoder.answer, succeeded: Self.hasAnswerText(decoder.answer))
            return AICompletion(text: decoder.answer, usage: usage)
        case .incomplete:
            // Cut short by a length or safety stop: not the whole answer, so
            // it is neither shown as a result nor cached (2.1.0), as on the
            // plan path and on Android. Its text so far was only shown. For
            // the count it is a success (2.9.0): the request ended normally
            // and its tokens were spent.
            count(usage, received: decoder.answer, succeeded: true)
            throw ServiceError.resultNotFound
        case .failed(let code, _):
            count(usage, received: decoder.answer, succeeded: false)
            throw Self.streamError(code: code)
        case .interrupted:
            count(usage, received: decoder.answer, succeeded: false)
            throw ServiceError.temporarilyUnavailable
        }
    }

    /// Whether an answer has text to show: an empty one is counted as a failure.
    private static func hasAnswerText(_ text: String) -> Bool {
        !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// An error event in a stream that began with a 2xx status: a key, the
    /// settings, a used-up balance or rate (2.5.0), else passing.
    private static func streamError(code: String?) -> any Error {
        AIProviderFailureKind.error(statusCode: nil, code: code)
    }

    /// A request paid by a ChatGPT plan: a current access token, one retry
    /// with a fresh token when it is refused, and success only on
    /// `response.completed`, so a cut-off answer is never shown or cached.
    private func planCompletion(
        systemInstruction: String,
        conversation: [AIChatMessage],
        timeoutInterval: TimeInterval,
        quick: Bool,
        onPartialText: AIPartialTextHandler?
    ) async throws -> AICompletion {
        let extra = AIRequestTuning.extraFields(
            kind: configuration.provider,
            style: .responses,
            model: configuration.model,
            reasoning: configuration.reasoning,
            quick: quick
        )
        func request(_ token: String) throws -> URLRequest {
            if conversation.count == 1, let only = conversation.first, only.role == .user {
                return try ChatGPTPlanRequests.responses(
                    accessToken: token, model: configuration.model, instructions: systemInstruction,
                    input: only.text, extra: extra, timeoutInterval: timeoutInterval
                )
            }
            return try ChatGPTPlanRequests.responses(
                accessToken: token, model: configuration.model, instructions: systemInstruction,
                turns: conversation.map { (role: $0.role.rawValue, text: $0.text) },
                extra: extra, timeoutInterval: timeoutInterval
            )
        }
        // Each request that goes out is counted, the one retried with a fresh
        // token too (2.9.0).
        var token = try await planAccessToken(rejected: nil)
        var attempt = try await planAttempt(
            try request(token), systemInstruction: systemInstruction, conversation: conversation,
            onPartialText: onPartialText
        )
        if case .refused(401, _, _) = attempt {
            token = try await planAccessToken(rejected: token)
            attempt = try await planAttempt(
                try request(token), systemInstruction: systemInstruction, conversation: conversation,
                onPartialText: onPartialText
            )
        }
        switch attempt {
        case .refused(let status, let body, let requestID):
            // OpenAI's own reason is kept: the status, the code and the request id.
            if ChatGPTPlanErrorBody(body).needsConsent { planConsentNeeded() }
            throw Self.serviceError(ChatGPTPlanRefusal.classify(
                status: status, body: body, requestID: requestID
            ))
        case .streamed(let outcome, let usage):
            switch outcome {
            case .completed(let text):
                let answer = text.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !answer.isEmpty else { throw ServiceError.resultNotFound }
                return AICompletion(text: answer, usage: usage)
            case .failed(let code, let message):
                throw Self.serviceError(ChatGPTPlanRefusal.streamFailure(code: code, message: message))
            case .incomplete:
                throw ServiceError.resultNotFound
            case .interrupted:
                throw ServiceError.temporarilyUnavailable
            }
        }
    }

    private enum PlanAttempt {
        case refused(status: Int, body: Data, requestID: String?)
        /// How the stream ended, and what it said the answer cost.
        case streamed(ChatGPTPlanStreamOutcome, AIUsage)
    }

    /// One plan request: a refusal's body, or the stream read as it arrives.
    /// The request is counted here (2.9.0), whichever way it ends.
    private func planAttempt(
        _ request: URLRequest,
        systemInstruction: String,
        conversation: [AIChatMessage],
        onPartialText: AIPartialTextHandler?
    ) async throws -> PlanAttempt {
        var status = 0
        var requestID: String?
        var refusal: [String] = []
        var refusalBytes = 0
        var decoder = ChatGPTPlanStreamDecoder()
        func count(succeeded: Bool, cancelled: Bool = false, completed: Bool = true) {
            recordRequest(
                reported: decoder.usage, systemInstruction: systemInstruction, conversation: conversation,
                received: decoder.text, succeeded: succeeded, cancelled: cancelled, transportSucceeded: completed
            )
        }
        try Task.checkCancellation()
        do {
            try await streamLines(for: request) { response in
                status = response.statusCode
                requestID = response.value(forHTTPHeaderField: "x-request-id")
            } line: { line in
                guard (200 ..< 300).contains(status) else {
                    // An error body is small; more than this is not read.
                    refusal.append(line)
                    refusalBytes += line.utf8.count + 1
                    return refusalBytes < 65_536
                }
                if decoder.feed(line), let onPartialText {
                    await onPartialText(decoder.text)
                }
                return decoder.outcome == nil
            }
        } catch {
            if status != 0, !(200 ..< 300).contains(status) {
                recordRefused()
            } else {
                count(succeeded: false, cancelled: error is CancellationError || Task.isCancelled, completed: false)
            }
            throw error
        }
        guard (200 ..< 300).contains(status) else {
            recordRefused()
            return .refused(status: status, body: Data(refusal.joined(separator: "\n").utf8), requestID: requestID)
        }
        let outcome = decoder.finish()
        // A length cut-off (`response.incomplete`) ended normally: a success
        // for the count, though it is not shown (2.9.0). A failed or broken
        // stream is a failure.
        // A stop for a content filter or the output limit counts as a success
        // whatever came; a normal end with no text is a failure that keeps
        // its usage (shared/parity/ai_usage.json `recording`).
        switch outcome {
        case .completed(let text): count(succeeded: Self.hasAnswerText(text))
        case .incomplete: count(succeeded: true)
        case .failed, .interrupted: count(succeeded: false)
        }
        return .streamed(outcome, decoder.usage)
    }

    private static func serviceError(_ refusal: ChatGPTPlanRefusal) -> ServiceError {
        switch refusal {
        case .signInRequired: return .planSignInRequired
        case .usageLimit: return .planUsageLimitReached
        case .temporary: return .temporarilyUnavailable
        case .rejected(let message): return .planRequestRejected(message)
        }
    }

    private func planAccessToken(rejected: String?) async throws -> String {
        do {
            return try await planSession.accessToken(rejected: rejected)
        } catch is CancellationError {
            throw CancellationError()
        } catch ChatGPTPlanError.signInRequired {
            throw ServiceError.planSignInRequired
        } catch {
            throw ServiceError.temporarilyUnavailable
        }
    }

    /// Reads a response a line at a time; a dropped or cancelled connection
    /// becomes the same errors a whole-body request had.
    private func streamLines(
        for request: URLRequest,
        response: (HTTPURLResponse) async throws -> Void,
        line: (String) async throws -> Bool
    ) async throws {
        do {
            try await client.lines(for: request, response: response, line: line)
        } catch is CancellationError {
            throw CancellationError()
        } catch let error as ServiceError {
            throw error
        } catch {
            // URLSession reports a cancelled task as URLError.cancelled.
            if Task.isCancelled { throw CancellationError() }
            throw ServiceError.temporarilyUnavailable
        }
        try Task.checkCancellation()
    }

    /// - Parameter quick: a translation, as opposed to an explanation; 自动
    ///   reasoning is lighter for it.
    private func makeRequest(
        systemInstruction: String,
        conversation: [AIChatMessage],
        timeoutInterval: TimeInterval = 30,
        quick: Bool = true
    ) throws -> URLRequest {
        var request = URLRequest(url: requestURL)
        request.httpMethod = "POST"
        request.timeoutInterval = timeoutInterval
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        // A service that does not stream answers with JSON, which is read too.
        request.setValue("text/event-stream, application/json", forHTTPHeaderField: "Accept")
        let turns = conversation.filter { $0.role != .system }
        let messages: [[String: String]] = turns.map { turn in
            ["role": turn.role.rawValue, "content": turn.text]
        }

        var body: [String: Any]
        switch configuration.style {
        case .responses:
            request.setValue(
                "Bearer \(configuration.apiKey)",
                forHTTPHeaderField: "Authorization"
            )
            body = [
                "model": configuration.wireModel,
                "instructions": systemInstruction,
                "stream": true,
            ]
            // One question goes out as a plain string, as before streaming.
            if turns.count == 1, let only = turns.first, only.role == .user {
                body["input"] = only.text
            } else {
                body["input"] = messages
            }

        case .chatCompletions:
            request.setValue(
                "Bearer \(configuration.apiKey)",
                forHTTPHeaderField: "Authorization"
            )
            let system: [String: String] = ["role": "system", "content": systemInstruction]
            body = [
                "model": configuration.wireModel,
                "messages": [system] + messages,
                "stream": true,
            ]
            // The last chunk reports the usage only when asked (2.9.0), and
            // only for the providers known to accept the option.
            if AIStreamOptions.sendsIncludeUsage(provider: configuration.provider, style: .chatCompletions) {
                body["stream_options"] = ["include_usage": true]
            }

        case .geminiNative:
            request.setValue(configuration.apiKey, forHTTPHeaderField: "x-goog-api-key")
            let contents: [[String: Any]] = turns.map { turn in
                let role = turn.role == .assistant ? "model" : "user"
                let parts: [[String: String]] = [["text": turn.text]]
                return ["role": role, "parts": parts]
            }
            let instruction: [String: Any] = ["parts": [["text": systemInstruction]]]
            body = [
                "systemInstruction": instruction,
                "contents": contents,
            ]

        case .anthropicMessages:
            request.setValue(configuration.apiKey, forHTTPHeaderField: "x-api-key")
            request.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
            body = [
                "model": configuration.wireModel,
                "max_tokens": AIRequestTuning.anthropicOutputTokens,
                "system": systemInstruction,
                "messages": messages,
                "stream": true,
            ]
        }

        // Reasoning and output fields of the chosen model; none for most
        // models on 自动, which leaves the body as it was.
        let extra = AIRequestTuning.extraFields(
            kind: configuration.provider,
            style: configuration.style,
            model: configuration.model,
            reasoning: configuration.reasoning,
            quick: quick
        )
        body.merge(extra) { _, added in added }
        request.httpBody = try JSONSerialization.data(withJSONObject: body, options: [.sortedKeys])
        return request
    }

    /// Gemini streams from `:streamGenerateContent` with `alt=sse`; the other
    /// formats stream from their own address.
    private var requestURL: URL {
        guard configuration.style == .geminiNative else {
            return configuration.endpoint
        }
        let url = configuration.endpoint
            .appendingPathComponent("models")
            .appendingPathComponent("\(configuration.wireModel):streamGenerateContent")
        guard var components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return url }
        var items = (components.queryItems ?? []).filter { $0.name != "alt" }
        items.append(URLQueryItem(name: "alt", value: "sse"))
        components.queryItems = items
        return components.url ?? url
    }

    private func decodedText(from data: Data) throws -> String {
        do {
            switch configuration.style {
            case .responses:
                let response = try JSONDecoder().decode(OpenAIResponsesResponse.self, from: data)
                if let outputText = response.outputText?.nilIfBlank {
                    return outputText
                }
                return (response.output ?? [])
                    // Responses from reasoning-capable models can contain a
                    // reasoning item without `content` before the final
                    // message. Requiring content on every item caused the
                    // entire otherwise valid response to fail decoding.
                    .flatMap { $0.content ?? [] }
                    .compactMap(\.text)
                    .joined()

            case .chatCompletions:
                let response = try JSONDecoder().decode(ChatCompletionsResponse.self, from: data)
                return response.choices.first?.message.content ?? ""

            case .geminiNative:
                let response = try JSONDecoder().decode(GeminiResponse.self, from: data)
                return (response.candidates ?? [])
                    .flatMap { $0.content?.parts ?? [] }
                    // A thinking model's thought summary is not the answer.
                    .filter { $0.thought != true }
                    .compactMap(\.text)
                    .joined()

            case .anthropicMessages:
                let response = try JSONDecoder().decode(AnthropicResponse.self, from: data)
                return response.content.compactMap(\.text).joined()
            }
        } catch {
            throw ServiceError.resultNotFound
        }
    }

    private struct TranslationPrompt {
        static let contextInstruction =
            "只翻译 <source> 里的原文。<context> 是原文所在的上下文，只用来理解原文，不要翻译它，也不要把它写进输出。"

        let systemInstruction: String
        let userContent: String

        init(
            sourceText: String,
            context: String?,
            sourceLanguage: LanguageCode,
            targetLanguage: LanguageCode,
            template: String
        ) {
            systemInstruction = AIPromptTemplateDefaults.rendered(
                template,
                sourceLanguage: sourceLanguage,
                targetLanguage: targetLanguage
            )
            if let context {
                // A custom prompt may not say what the context is for, and
                // some models then translate it as well, so one selected
                // sentence came back with its whole paragraph. The request
                // itself says which part to translate.
                userContent = """
                \(Self.contextInstruction)

                <source>
                \(sourceText)
                </source>

                <context>
                \(context)
                </context>
                """
            } else {
                userContent = "SOURCE:\n\(sourceText)"
            }
        }
    }

    private struct OpenAIResponsesResponse: Decodable {
        let outputText: String?
        let output: [OutputItem]?

        enum CodingKeys: String, CodingKey {
            case outputText = "output_text"
            case output
        }

        struct OutputItem: Decodable {
            let content: [Content]?
        }

        struct Content: Decodable {
            let text: String?
        }
    }

    private struct ChatCompletionsResponse: Decodable {
        let choices: [Choice]

        struct Choice: Decodable {
            let message: Message
        }

        struct Message: Decodable {
            let content: String?
        }
    }

    private struct GeminiResponse: Decodable {
        let candidates: [Candidate]?

        struct Candidate: Decodable {
            let content: Content?
        }

        struct Content: Decodable {
            let parts: [Part]?
        }

        struct Part: Decodable {
            let text: String?
            let thought: Bool?
        }
    }

    private struct AnthropicResponse: Decodable {
        let content: [Content]

        struct Content: Decodable {
            let text: String?
        }
    }
}

// MARK: - 整页翻译 (2.5.0)

/// A model called directly or through the ChatGPT plan gets the whole page in
/// numbered requests (`MangaPageTranslationRunner`): streamed, with the least
/// thinking 自动 allows for a translation, and the streaming timeout of any
/// shown answer. Nothing here falls back to another service: a page with
/// numbered lines must never reach a system translator as plain text.
extension DirectAITranslationService: PageTranslationService {
    func pageTranslationPlan(for input: MangaPageTranslationInput) -> MangaPageTranslationPlan {
        MangaPageTranslationProtocol.plan(for: input, mode: .wholePage)
    }

    func translatePage(
        _ input: MangaPageTranslationInput,
        onPartial: MangaPagePartialHandler?
    ) async throws -> MangaPageTranslationResult {
        try validateConfiguration()
        let outcome = try await MangaPageTranslationRunner.run(input, onPartial: onPartial) { request, onText in
            try await pageAnswer(request, onText: onText)
        }
        return outcome.result(providerIdentifier: providerIdentifier, providerVersion: providerVersion)
    }

    /// One numbered request. `completion` refuses an answer that stopped at a
    /// length limit (`resultNotFound`) or whose stream ended without its last
    /// event (`temporarilyUnavailable`); here the text that had arrived is
    /// kept as a cut answer, so the runner keeps the blocks it finished and
    /// asks again for the rest. A refusal, a plan out of quota or signed out
    /// and every failure before any text stay failures.
    private func pageAnswer(
        _ request: MangaPageTranslationRequest,
        onText: @escaping @Sendable (String) async -> Void
    ) async throws -> MangaPageBatchAnswer {
        let shown = PageAnswerText()
        do {
            let answer = try await completion(
                systemInstruction: request.systemInstruction,
                conversation: [AIChatMessage(.user, request.userContent)],
                quick: true,
                onPartialText: { text in
                    shown.set(text)
                    await onText(text)
                }
            )
            return MangaPageBatchAnswer(text: answer.text)
        } catch let error as ServiceError where error == .resultNotFound || error == .temporarilyUnavailable {
            let text = shown.text
            guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw error }
            return MangaPageBatchAnswer(text: text, cutShort: true)
        }
    }
}

/// The AI 代理 has no numbered requests: each block is one translation with
/// the page's text as its context, so a page costs one request per block.
extension BackendTranslationService: PageTranslationService {
    func pageTranslationPlan(for input: MangaPageTranslationInput) -> MangaPageTranslationPlan {
        MangaPageTranslationProtocol.plan(for: input, mode: .perBlock)
    }

    func translatePage(
        _ input: MangaPageTranslationInput,
        onPartial: MangaPagePartialHandler?
    ) async throws -> MangaPageTranslationResult {
        let outcome = try await MangaPagePerBlockTranslator.run(input, onPartial: onPartial) { block, context in
            try await translate(
                text: block.text,
                context: context,
                sourceLanguage: input.sourceLanguage,
                targetLanguage: input.targetLanguage
            ).translatedText
        }
        return outcome.result(providerIdentifier: Self.providerIdentifier, providerVersion: providerVersion)
    }
}

/// The text of a numbered answer so far, kept for when its stream is cut.
private final class PageAnswerText: @unchecked Sendable {
    private let lock = NSLock()
    private var value = ""

    var text: String {
        lock.lock()
        defer { lock.unlock() }
        return value
    }

    func set(_ text: String) {
        lock.lock()
        value = text
        lock.unlock()
    }
}

private extension String {
    var nilIfBlank: String? {
        let trimmed = trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}

private extension String {
    var nilIfBlankForLookup: String? { isEmpty ? nil : self }
}
