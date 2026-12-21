import Foundation

private final class SinglePostDelegate: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

extension URLSessionBackendTranslationHTTPClient {
    // Do not replay a learning POST at another location.
    static let learning = URLSessionBackendTranslationHTTPClient(session:
        URLSession(configuration: .ephemeral, delegate: SinglePostDelegate(), delegateQueue: nil))
}

/// The general structured-output call of the learning features (2.10.0 R3,
/// SPEC 4 地基): "ask for structured output, parse it, check it on the device,
/// degrade if invalid" (`JerreaderStructuredCall.run`), with the
/// HTTP part supplied here for the four API formats, the ChatGPT plan and any
/// service address (a proxy is a custom address of one of the formats). It
/// stands beside the multi-turn text path of `DirectAITranslationService`,
/// whose requests are tied to the reading actions and stream; this one asks
/// for a whole body and counts every request that goes out under the feature
/// the caller names. A learning action makes only one attempt.
struct AIStructuredCaller: Sendable {
    static let requestTimeout: TimeInterval = 60

    let configuration: DirectAITranslationConfiguration
    let client: any BackendTranslationHTTPClient
    let planSession: ChatGPTPlanSession
    let usageRecorder: any AIUsageRecording

    init(
        configuration: DirectAITranslationConfiguration,
        client: any BackendTranslationHTTPClient = URLSessionBackendTranslationHTTPClient(),
        planSession: ChatGPTPlanSession = .shared,
        usageRecorder: any AIUsageRecording = AIUsageRecorder.shared
    ) {
        self.configuration = configuration
        self.client = client
        self.planSession = planSession
        self.usageRecorder = usageRecorder
    }

    static func format(of style: AIAPIStyle) -> JerreaderAPIFormat {
        switch style {
        case .chatCompletions: return .chatCompletions
        case .responses: return .responses
        case .anthropicMessages: return .anthropicMessages
        case .geminiNative: return .geminiNative
        }
    }

    private static func streamFormat(of format: JerreaderAPIFormat) -> AIStreamFormat {
        switch format {
        case .chatCompletions: return .chatCompletions
        case .responses: return .responses
        case .anthropicMessages: return .anthropicMessages
        case .geminiNative: return .gemini
        }
    }

    /// Runs one structured call. A cancelled call or a failed request ends
    /// degraded (`requestFailed`), never thrown; the caller falls back to its
    /// local rules.
    func run<V: JerreaderStructuredValidator>(
        feature: AIUsageFeature,
        system: String,
        user: String,
        validator: V,
        maxOutputTokens: Int? = nil,
        temperature: Double? = nil,
        observe: (@Sendable (_ status: Int, _ body: Data) -> Void)? = nil
    ) async -> JerreaderStructuredResult<V.Item> {
        let format = Self.format(of: configuration.style)
        let extra = Self.jsonFields(AIRequestTuning.extraFields(
            kind: configuration.provider, style: configuration.style, model: configuration.model,
            reasoning: configuration.reasoning, quick: true
        ))
        return await JerreaderStructuredCall.run(
            format: format, model: configuration.wireModel, system: system, user: user, validator: validator,
            maxOutputTokens: maxOutputTokens, temperature: temperature, extraFields: extra,
            allowFormatRetry: ![AIUsageFeature.quiz, .quizExplain, .organize, .grading].contains(feature)
        ) { request in
            let reply = try await send(request, feature: feature)
            observe?(reply.status, reply.body)
            return reply
        }
    }

    // MARK: send

    /// One request, counted once. Throws on a network failure or cancellation
    /// (`JerreaderStructuredCall` ends the call as degraded).
    func send(_ request: JerreaderStructuredRequest, feature: AIUsageFeature) async throws -> JerreaderHTTPResult {
        guard Self.isUsable(configuration) else { throw ServiceError.invalidConfiguration }
        if configuration.provider.usesAccountSignIn {
            return try await sendPlan(request, feature: feature)
        }
        let urlRequest = try makeRequest(request)
        let sent = request.system + request.user
        try Task.checkCancellation()
        do {
            let (data, response) = try await client.data(for: urlRequest)
            guard (200 ..< 300).contains(response.statusCode) else {
                record(refused: true, usage: nil, inputText: sent, outputText: "", succeeded: false, feature: feature)
                return JerreaderHTTPResult(status: response.statusCode, body: Data(data.prefix(16_384)))
            }
            let format = Self.format(of: configuration.style)
            let usage = AIUsageAccumulator.usage(inBody: data, format: Self.streamFormat(of: format))
            let text = JerreaderStrictJSON.parse(data).map { JerreaderStructuredText.answerText(format: format, body: $0) } ?? ""
            record(
                refused: false, usage: usage, inputText: sent, outputText: text,
                succeeded: !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, feature: feature
            )
            return JerreaderHTTPResult(status: response.statusCode, body: data)
        } catch {
            let cancelled = Task.isCancelled || error is CancellationError
            // Sent, and nothing came back: one failed request, estimated from what went out.
            record(refused: false, usage: nil, inputText: sent, outputText: "", succeeded: false,
                   feature: feature, cancelled: cancelled, transportSucceeded: false)
            if cancelled { throw CancellationError() }
            throw error
        }
    }

    private func record(
        refused: Bool, usage: AIUsage?, inputText: String, outputText: String, succeeded: Bool, feature: AIUsageFeature,
        cancelled: Bool = false, transportSucceeded: Bool = true
    ) {
        if refused {
            usageRecorder.record(AIUsageRecord.refused(
                feature: feature, providerID: configuration.usageProviderID, model: configuration.model
            ))
        } else {
            usageRecorder.record(AIUsageRecord.make(
                feature: feature, providerID: configuration.usageProviderID, model: configuration.model,
                reported: usage, inputText: inputText, outputText: outputText, succeeded: succeeded,
                cancelled: cancelled, transportSucceeded: transportSucceeded
            ))
        }
    }

    private static func isUsable(_ configuration: DirectAITranslationConfiguration) -> Bool {
        configuration.endpoint.scheme?.lowercased() == "https"
            && configuration.endpoint.host?.isEmpty == false
            && !configuration.model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !configuration.apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// The URL and headers of a format; the body is the one the flow built.
    func makeRequest(_ request: JerreaderStructuredRequest) throws -> URLRequest {
        var url = configuration.endpoint
        if request.format == .geminiNative {
            url = url.appendingPathComponent("models").appendingPathComponent("\(configuration.wireModel):generateContent")
        }
        var urlRequest = URLRequest(url: url)
        urlRequest.httpMethod = "POST"
        urlRequest.timeoutInterval = Self.requestTimeout
        urlRequest.setValue("application/json", forHTTPHeaderField: "Content-Type")
        urlRequest.setValue("application/json", forHTTPHeaderField: "Accept")
        switch request.format {
        case .responses, .chatCompletions:
            urlRequest.setValue("Bearer \(configuration.apiKey)", forHTTPHeaderField: "Authorization")
        case .geminiNative:
            urlRequest.setValue(configuration.apiKey, forHTTPHeaderField: "x-goog-api-key")
        case .anthropicMessages:
            urlRequest.setValue(configuration.apiKey, forHTTPHeaderField: "x-api-key")
            urlRequest.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
        }
        urlRequest.httpBody = Data(request.body.serialized().utf8)
        return urlRequest
    }

    // MARK: ChatGPT plan

    /// The plan only streams. The stream is read whole and handed to the flow
    /// as a Responses body with its text and usage, so the flow sees the same
    /// shape as from the other formats. Only translation alignment may refresh a token and resend.
    /// Learning requests stop after the first refusal, including plain text explanations.
    private func sendPlan(_ request: JerreaderStructuredRequest, feature: AIUsageFeature) async throws -> JerreaderHTTPResult {
        let extra = AIRequestTuning.extraFields(
            kind: configuration.provider, style: .responses, model: configuration.model,
            reasoning: configuration.reasoning, quick: true
        )
        var token: String
        do { token = try await planSession.accessToken(rejected: nil) } catch is CancellationError { throw CancellationError() } catch {
            return JerreaderHTTPResult(status: 401, body: Data())
        }
        var attempt = try await planAttempt(request, token: token, extra: extra, feature: feature)
        if attempt.status == 401 && feature == .translate {
            do { token = try await planSession.accessToken(rejected: token) } catch is CancellationError { throw CancellationError() } catch {
                return JerreaderHTTPResult(status: 401, body: Data())
            }
            attempt = try await planAttempt(request, token: token, extra: extra, feature: feature)
        }
        return attempt
    }

    private func planAttempt(
        _ request: JerreaderStructuredRequest, token: String, extra: [String: Any], feature: AIUsageFeature
    ) async throws -> JerreaderHTTPResult {
        let urlRequest = try ChatGPTPlanRequests.responses(
            accessToken: token, model: configuration.model, instructions: request.system, input: request.user,
            extra: extra, timeoutInterval: Self.requestTimeout
        )
        var status = 0
        var refusal: [String] = []
        var decoder = ChatGPTPlanStreamDecoder()
        let sent = request.system + request.user
        try Task.checkCancellation()
        do {
            try await client.lines(for: urlRequest, response: { status = $0.statusCode }) { line in
                guard (200 ..< 300).contains(status) else {
                    refusal.append(line)
                    return refusal.count < 400
                }
                decoder.feed(line)
                return decoder.outcome == nil
            }
        } catch {
            let cancelled = Task.isCancelled || error is CancellationError
            if status != 0, !(200 ..< 300).contains(status) {
                record(refused: true, usage: nil, inputText: sent, outputText: "", succeeded: false, feature: feature)
            } else {
                record(refused: false, usage: decoder.usage, inputText: sent, outputText: decoder.text,
                       succeeded: false, feature: feature, cancelled: cancelled, transportSucceeded: false)
            }
            if cancelled { throw CancellationError() }
            throw error
        }
        guard (200 ..< 300).contains(status) else {
            record(refused: true, usage: nil, inputText: sent, outputText: "", succeeded: false, feature: feature)
            return JerreaderHTTPResult(status: status, body: Data(refusal.joined(separator: "\n").utf8))
        }
        let outcome = decoder.finish()
        switch outcome {
        case let .completed(text):
            let answer = text.trimmingCharacters(in: .whitespacesAndNewlines)
            record(
                refused: false, usage: decoder.usage, inputText: sent, outputText: answer,
                succeeded: !answer.isEmpty, feature: feature
            )
            let body = JerreaderJSONValue.object(["output_text": .string(answer)])
            return JerreaderHTTPResult(status: 200, body: Data(body.serialized().utf8))
        case .incomplete:
            record(refused: false, usage: decoder.usage, inputText: sent, outputText: decoder.text, succeeded: true, feature: feature)
            return JerreaderHTTPResult(status: 502, body: Data())
        case .failed, .interrupted:
            record(refused: false, usage: decoder.usage, inputText: sent, outputText: decoder.text, succeeded: false, feature: feature)
            return JerreaderHTTPResult(status: 502, body: Data())
        }
    }

    // MARK: helpers

    /// Provider switches (output limits, reasoning) as flow fields.
    static func jsonFields(_ fields: [String: Any]) -> [String: JerreaderJSONValue] {
        fields.compactMapValues(jsonValue)
    }

    private static func jsonValue(_ value: Any) -> JerreaderJSONValue? {
        switch value {
        case let value as Bool: return .bool(value)
        case let value as Int: return .int(value)
        case let value as Double: return .double(value)
        case let value as String: return .string(value)
        case let value as [String: Any]: return .object(jsonFields(value))
        case let value as [Any]: return .array(value.compactMap(jsonValue))
        default: return nil
        }
    }
}

/// The structured call through the AI 代理 (the app's own backend protocol):
/// the request body is the one Android sends (task `explain`, analysisMode
/// `structured`, feature id, text = the user message, prompt = the system
/// sentence, responseLanguage `zh-Hans`, model when there is one); the reply
/// text is read from explanation, answer, translatedText, translation in that
/// order and handed to the flow as a chat-completions body, so the same flow
/// checks it. Each send is one usage record under `AIUsageRecord.proxyID`.
struct AIStructuredProxyCaller: Sendable {
    let configuration: BackendTranslationConfiguration
    let client: any BackendTranslationHTTPClient
    let usageRecorder: any AIUsageRecording

    init(
        configuration: BackendTranslationConfiguration,
        client: any BackendTranslationHTTPClient = URLSessionBackendTranslationHTTPClient(),
        usageRecorder: any AIUsageRecording = AIUsageRecorder.shared
    ) {
        self.configuration = configuration
        self.client = client
        self.usageRecorder = usageRecorder
    }

    func run<V: JerreaderStructuredValidator>(
        feature: AIUsageFeature, system: String, user: String, validator: V,
        maxOutputTokens: Int? = nil,
        observe: (@Sendable (_ status: Int, _ body: Data) -> Void)? = nil
    ) async -> JerreaderStructuredResult<V.Item> {
        await JerreaderStructuredCall.run(
            format: .chatCompletions, model: configuration.model ?? "", system: system, user: user, validator: validator,
            maxOutputTokens: maxOutputTokens,
            allowFormatRetry: ![AIUsageFeature.quiz, .quizExplain, .organize, .grading].contains(feature)
        ) { request in
            let reply = try await send(request, feature: feature)
            observe?(reply.status, reply.body)
            return reply
        }
    }

    func makeRequest(_ request: JerreaderStructuredRequest, feature: AIUsageFeature) throws -> URLRequest {
        var urlRequest = URLRequest(url: configuration.endpoint)
        urlRequest.httpMethod = "POST"
        urlRequest.timeoutInterval = AIStructuredCaller.requestTimeout
        urlRequest.setValue("application/json", forHTTPHeaderField: "Content-Type")
        urlRequest.setValue("application/json", forHTTPHeaderField: "Accept")
        urlRequest.setValue("1", forHTTPHeaderField: "X-Jerreader-Translation-Protocol")
        if let token = configuration.accessToken, !token.isEmpty {
            urlRequest.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        var body: [String: JerreaderJSONValue] = [
            "task": .string("explain"),
            "analysisMode": .string("structured"),
            "feature": .string(feature.rawValue),
            "text": .string(request.user),
            "prompt": .string(request.system),
            "responseLanguage": .string("zh-Hans"),
        ]
        if let model = configuration.model, !model.isEmpty { body["model"] = .string(model) }
        urlRequest.httpBody = Data(JerreaderJSONValue.object(body).serialized().utf8)
        return urlRequest
    }

    func send(_ request: JerreaderStructuredRequest, feature: AIUsageFeature) async throws -> JerreaderHTTPResult {
        guard configuration.endpoint.scheme?.lowercased() == "https", configuration.endpoint.host?.isEmpty == false else {
            throw ServiceError.invalidConfiguration
        }
        let urlRequest = try makeRequest(request, feature: feature)
        let sent = request.system + request.user
        func count(_ text: String, _ succeeded: Bool, response: Bool = true, cancelled: Bool = false) {
            usageRecorder.record(AIUsageRecord.make(
                feature: feature, providerID: AIUsageRecord.proxyID, model: configuration.model ?? "",
                reported: nil, inputText: sent, outputText: text, succeeded: succeeded,
                cancelled: cancelled, transportSucceeded: response
            ))
        }
        try Task.checkCancellation()
        do {
            let (data, response) = try await client.data(for: urlRequest)
            guard (200 ..< 300).contains(response.statusCode) else {
                usageRecorder.record(AIUsageRecord.refused(
                    feature: feature, providerID: AIUsageRecord.proxyID, model: configuration.model ?? ""
                ))
                return JerreaderHTTPResult(status: response.statusCode, body: Data(data.prefix(16_384)))
            }
            let reply = JerreaderStrictJSON.parse(data)
            var text = ""
            for key in ["explanation", "answer", "translatedText", "translation"] {
                if let value = reply?[key]?.stringValue, !value.isEmpty { text = value; break }
            }
            count(text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            let wrapped = JerreaderJSONValue.object([
                "choices": .array([.object(["message": .object(["content": .string(text)])])]),
            ])
            return JerreaderHTTPResult(status: response.statusCode, body: Data(wrapped.serialized().utf8))
        } catch {
            let cancelled = Task.isCancelled || error is CancellationError
            count("", false, response: false, cancelled: cancelled)
            if cancelled { throw CancellationError() }
            throw error
        }
    }
}
