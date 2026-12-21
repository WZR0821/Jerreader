import Foundation

/// 让 AI 看图 (2.2.0): when the reader asks, and only then, the picture of
/// one block of a comic goes to the AI model they set up, which reads the
/// text off it and translates it. Nothing is sent by itself; a whole page
/// or volume is never sent.
struct ComicVisionAnswer: Equatable, Sendable {
    /// The text as the model read it; empty when it did not say.
    let source: String
    let translation: String
    /// A sound word, a tone or a pun, in a line; nil when there is none.
    let note: String?
}

enum ComicVisionError: LocalizedError, Equatable, Sendable {
    /// No AI model is set up.
    case noModel
    /// A ChatGPT plan or the AI proxy: they cannot be sent pictures here.
    case unsupportedProvider
    case invalidConfiguration
    /// The model refused the request, most likely as it cannot see pictures.
    case imageRejected
    case notFound
    case authenticationFailed
    case unreadableAnswer
    case failed

    var errorDescription: String? {
        switch self {
        case .noModel:
            return "先在 设置 → 翻译与 AI 里接入一个 AI 模型，才能让 AI 看图。"
        case .unsupportedProvider:
            return "ChatGPT 套餐和 AI 代理暂时不能看图。请换成填了 API Key 的模型再试。"
        case .invalidConfiguration:
            return "AI 模型的地址、模型名或 API Key 不完整，请到设置里检查。"
        case .imageRejected:
            return "这个模型没有接受图片，可能不支持看图。换一个能看图的模型再试。"
        case .notFound:
            return "AI 接口地址或模型名称不存在（HTTP 404），请到设置里检查地址和模型名。"
        case .authenticationFailed:
            return "AI 服务拒绝了 API Key，请到设置里检查。"
        case .unreadableAnswer:
            return "AI 的回答里没有读到文字，请重试。"
        case .failed:
            return "AI 暂时没有回答，请稍后重试。"
        }
    }
}

struct ComicVisionAIService: Sendable {
    static let requestTimeout: TimeInterval = 60

    let configuration: DirectAITranslationConfiguration
    private let client: any BackendTranslationHTTPClient
    private let usageRecorder: any AIUsageRecording

    init(
        configuration: DirectAITranslationConfiguration,
        client: any BackendTranslationHTTPClient = URLSessionBackendTranslationHTTPClient(),
        usageRecorder: any AIUsageRecording = AIUsageRecorder.shared
    ) {
        self.configuration = configuration
        self.client = client
        self.usageRecorder = usageRecorder
    }

    /// Counts the request that went out (2.9.0), under 看图识字. The picture
    /// is not text: only the instruction and the question are estimated, when
    /// the service reports no usage.
    private func recordRequest(
        reported: AIUsage?,
        prompt: (system: String, question: String),
        received: String,
        succeeded: Bool,
        cancelled: Bool = false,
        transportSucceeded: Bool = true
    ) {
        usageRecorder.record(AIUsageRecord.make(
            feature: .vision,
            providerID: configuration.usageProviderID,
            model: configuration.model,
            reported: reported,
            inputText: prompt.system + prompt.question,
            outputText: received,
            succeeded: succeeded, cancelled: cancelled, transportSucceeded: transportSucceeded
        ))
    }

    /// Whether pictures can go to this model: not a ChatGPT plan, whose
    /// requests go through its own sign-in.
    static func canSendPictures(_ configuration: DirectAITranslationConfiguration) -> Bool {
        !configuration.provider.usesAccountSignIn
    }

    /// - Parameters:
    ///   - imageJPEG: the block, a little larger than its outline.
    ///   - recognized: what Jerreader read off it, which may be wrong.
    ///   - context: the balloons around it, in reading order.
    func read(
        imageJPEG: Data,
        recognized: String?,
        context: String?,
        targetLanguage: LanguageCode
    ) async throws -> ComicVisionAnswer {
        guard Self.canSendPictures(configuration) else { throw ComicVisionError.unsupportedProvider }
        guard configuration.endpoint.scheme?.lowercased() == "https",
              configuration.endpoint.host?.isEmpty == false,
              !configuration.model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !configuration.apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { throw ComicVisionError.invalidConfiguration }
        let prompt = Self.prompt(recognized: recognized, context: context, targetLanguage: targetLanguage)
        let request = try Self.makeRequest(
            configuration: configuration,
            system: prompt.system,
            question: prompt.question,
            imageJPEG: imageJPEG
        )
        let data: Data
        let response: HTTPURLResponse
        try Task.checkCancellation()
        do {
            (data, response) = try await client.data(for: request)
        } catch {
            let cancelled = Task.isCancelled || error is CancellationError || (error as? URLError)?.code == .cancelled
            recordRequest(reported: nil, prompt: prompt, received: "", succeeded: false,
                          cancelled: cancelled, transportSucceeded: false)
            if cancelled { throw CancellationError() }
            throw ComicVisionError.failed
        }
        guard (200 ..< 300).contains(response.statusCode) else {
            usageRecorder.record(AIUsageRecord.refused(
                feature: .vision, providerID: configuration.usageProviderID, model: configuration.model
            ))
            switch response.statusCode {
            case 401, 403:
                throw ComicVisionError.authenticationFailed
            case 404:
                throw ComicVisionError.notFound
            case 400, 413, 415, 422:
                throw ComicVisionError.imageRejected
            default:
                throw ComicVisionError.failed
            }
        }
        // A whole (not streamed) answer: its usage is in the body.
        let usage = AIUsageAccumulator.usage(inBody: data, format: AIStreamFormat(configuration.style))
        guard let text = Self.answerText(from: data, style: configuration.style),
              let answer = Self.parse(text)
        else {
            recordRequest(
                reported: usage, prompt: prompt,
                received: Self.answerText(from: data, style: configuration.style) ?? "", succeeded: false
            )
            throw ComicVisionError.unreadableAnswer
        }
        recordRequest(reported: usage, prompt: prompt, received: text, succeeded: true)
        return answer
    }

    // MARK: Request

    static func prompt(
        recognized: String?,
        context: String?,
        targetLanguage: LanguageCode
    ) -> (system: String, question: String) {
        let system = """
        你是漫画翻译助手。图里是漫画的一块文字：对白气泡、旁白，或表示声音和动作的拟声词。\
        先照原样抄出图里的文字：日文竖排从右往左一列一列读，振假名（小字注音）不要抄。\
        再把它翻成\(targetLanguage.displayName)，口吻贴合漫画对白。\
        只输出一个 JSON 对象，不要输出别的文字：\
        {"source": "原文", "translation": "译文", "note": "拟声词、语气或双关的一句说明，没有就写空字符串"}
        """
        var lines = ["请看图里的文字。"]
        if let recognized, !recognized.isEmpty {
            lines.append("本机识别的结果（可能有错，以图为准）：\(recognized)")
        }
        if let context, !context.isEmpty {
            lines.append("前后的对白，只作参考，不要翻译：\n\(context)")
        }
        return (system, lines.joined(separator: "\n"))
    }

    static func makeRequest(
        configuration: DirectAITranslationConfiguration,
        system: String,
        question: String,
        imageJPEG: Data
    ) throws -> URLRequest {
        let image = imageJPEG.base64EncodedString()
        let dataURL = "data:image/jpeg;base64,\(image)"
        var url = configuration.endpoint
        if configuration.style == .geminiNative {
            url = url.appendingPathComponent("models")
                .appendingPathComponent("\(configuration.wireModel):generateContent")
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = requestTimeout
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let body: [String: Any]
        switch configuration.style {
        case .responses:
            request.setValue("Bearer \(configuration.apiKey)", forHTTPHeaderField: "Authorization")
            body = [
                "model": configuration.wireModel,
                "instructions": system,
                "input": [[
                    "role": "user",
                    "content": [
                        ["type": "input_text", "text": question],
                        ["type": "input_image", "image_url": dataURL],
                    ],
                ]],
            ]
        case .chatCompletions:
            request.setValue("Bearer \(configuration.apiKey)", forHTTPHeaderField: "Authorization")
            body = [
                "model": configuration.wireModel,
                "messages": [
                    ["role": "system", "content": system],
                    [
                        "role": "user",
                        "content": [
                            ["type": "text", "text": question],
                            ["type": "image_url", "image_url": ["url": dataURL]],
                        ],
                    ] as [String: Any],
                ],
            ]
        case .anthropicMessages:
            request.setValue(configuration.apiKey, forHTTPHeaderField: "x-api-key")
            request.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
            body = [
                "model": configuration.wireModel,
                "max_tokens": AIRequestTuning.anthropicOutputTokens,
                "system": system,
                "messages": [[
                    "role": "user",
                    "content": [
                        [
                            "type": "image",
                            "source": ["type": "base64", "media_type": "image/jpeg", "data": image],
                        ] as [String: Any],
                        ["type": "text", "text": question],
                    ],
                ]],
            ]
        case .geminiNative:
            request.setValue(configuration.apiKey, forHTTPHeaderField: "x-goog-api-key")
            body = [
                "systemInstruction": ["parts": [["text": system]]],
                "contents": [[
                    "role": "user",
                    "parts": [
                        ["inline_data": ["mime_type": "image/jpeg", "data": image]] as [String: Any],
                        ["text": question],
                    ],
                ]],
            ]
        }
        request.httpBody = try JSONSerialization.data(withJSONObject: body, options: [.sortedKeys])
        return request
    }

    // MARK: Answer

    /// The visible text of a whole (not streamed) answer; thinking is left out.
    static func answerText(from data: Data, style: AIAPIStyle) -> String? {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        var parts: [String] = []
        switch style {
        case .responses:
            if let text = object["output_text"] as? String, !text.isEmpty { return text }
            for item in object["output"] as? [[String: Any]] ?? [] {
                if let itemType = item["type"] as? String, itemType != "message" { continue }
                for content in item["content"] as? [[String: Any]] ?? [] {
                    if let contentType = content["type"] as? String,
                       contentType != "output_text",
                       contentType != "text"
                    {
                        continue
                    }
                    if let text = content["text"] as? String { parts.append(text) }
                }
            }
        case .chatCompletions:
            let message = (object["choices"] as? [[String: Any]])?.first?["message"] as? [String: Any]
            if let text = message?["content"] as? String { return text }
            for content in message?["content"] as? [[String: Any]] ?? [] {
                if let text = content["text"] as? String { parts.append(text) }
            }
        case .anthropicMessages:
            for content in object["content"] as? [[String: Any]] ?? [] where content["type"] as? String == "text" {
                if let text = content["text"] as? String { parts.append(text) }
            }
        case .geminiNative:
            for candidate in object["candidates"] as? [[String: Any]] ?? [] {
                let content = candidate["content"] as? [String: Any]
                for part in content?["parts"] as? [[String: Any]] ?? [] where part["thought"] as? Bool != true {
                    if let text = part["text"] as? String { parts.append(text) }
                }
            }
        }
        let joined = parts.joined()
        return joined.isEmpty ? nil : joined
    }

    /// The JSON object the prompt asks for, fenced or not; a model that
    /// answered in plain words has its whole answer taken as the translation.
    static func parse(_ answer: String) -> ComicVisionAnswer? {
        let trimmed = answer.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if let start = trimmed.firstIndex(of: "{"), let end = trimmed.lastIndex(of: "}"), start < end,
           let data = String(trimmed[start ... end]).data(using: .utf8),
           let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        {
            func field(_ key: String) -> String {
                (object[key] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            }
            let translation = field("translation")
            if !translation.isEmpty {
                let note = field("note")
                return ComicVisionAnswer(source: field("source"), translation: translation, note: note.isEmpty ? nil : note)
            }
        }
        return ComicVisionAnswer(source: "", translation: trimmed, note: nil)
    }
}
