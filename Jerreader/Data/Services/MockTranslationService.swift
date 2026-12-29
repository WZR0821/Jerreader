import Foundation

struct MockTranslationService: StreamingTranslationService, StreamingContextExplanationService, AIActionService {
    /// 直译's fixed answer: the two lines the instruction asks for.
    static let literalText = "直译：这是 Mock 直译结果，按原文语序逐词对应。\n差别：Mock 直译保留原文语序，现有译文读起来更自然。"
    /// 追问's fixed answer.
    static let followUpText = "Mock 追问回答：先给结论，再指出原文依据。"
    /// 读懂's fixed answer, before the selected sentence.
    static let comprehensionText = "Mock 读懂：这段话的大意已在离线环境中给出。"
    /// 指代's fixed answer, before the selected sentence.
    static let referenceText = "Mock 指代：句中省略的主语指前文的人物。"
    /// The pieces a streamed answer arrives in.
    static let streamedPieceCount = 4

    /// Whether answers arrive in `streamedPieceCount` pieces, as a streaming
    /// model's would (2.1.0); off, each answer comes whole.
    var streamsPartialText = false
    /// The pause before each piece.
    var pieceDelay: Duration = .milliseconds(80)
    /// How a comic page is answered (2.5.0 整页翻译).
    var pageBehavior: MockPageTranslationBehavior

    init(
        streamsPartialText: Bool = false,
        pieceDelay: Duration = .milliseconds(80),
        pageBehavior: MockPageTranslationBehavior = MockPageTranslationBehavior()
    ) {
        self.streamsPartialText = streamsPartialText
        self.pieceDelay = pieceDelay
        self.pageBehavior = pageBehavior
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
            targetLanguage: targetLanguage,
            onPartialText: nil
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

    func translate(
        text: String,
        context: String?,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode,
        onPartialText: AIPartialTextHandler?
    ) async throws -> TranslationResult {
        let result = try wholeTranslation(
            text: text, sourceLanguage: sourceLanguage, targetLanguage: targetLanguage
        )
        try await stream(result.translatedText, to: onPartialText)
        return result
    }

    func explain(
        _ request: ContextExplanationRequest
    ) async throws -> ContextExplanationResult {
        try await explain(request, onPartialText: nil)
    }

    func explain(
        _ request: ContextExplanationRequest,
        onPartialText: AIPartialTextHandler?
    ) async throws -> ContextExplanationResult {
        let result = try wholeExplanation(request)
        try await stream(result.explanation, to: onPartialText)
        return result
    }

    /// 直译 and 追问: a fixed answer for each, so UI tests know what to wait for.
    func respond(
        to request: AIActionRequest,
        onPartialText: AIPartialTextHandler?
    ) async throws -> AICompletion {
        guard request.conversation.contains(where: { $0.role == .user }) else {
            throw ServiceError.emptyText
        }
        let text = request.action == .literal ? Self.literalText : Self.followUpText
        try await stream(text, to: onPartialText)
        return AICompletion(text: text)
    }

    /// Hands `text` on in pieces, pausing before each; nothing when not streaming.
    private func stream(_ text: String, to handler: AIPartialTextHandler?) async throws {
        guard streamsPartialText, let handler else { return }
        let characters = Array(text)
        let size = max(1, (characters.count + Self.streamedPieceCount - 1) / Self.streamedPieceCount)
        var end = 0
        while end < characters.count {
            try await Task.sleep(for: pieceDelay)
#if DEBUG
            if end > 0 && ProcessInfo.processInfo.arguments.contains("--jerreader-resize-stream") {
                // Leave time for a real finger drag between the first two updates.
                if end == size { try await Task.sleep(for: .seconds(14)) }
            }
            // Keep the last chunk in flight while measuring the first partial.
            // Otherwise the complete 4 × 80 ms answer can supersede it during growth.
            if end + size >= characters.count,
               ProcessInfo.processInfo.arguments.contains("--jerreader-probe-stream") {
                try await Task.sleep(for: .seconds(2))
            }
#endif
            end = min(characters.count, end + size)
            await handler(String(characters[..<end]))
        }
    }

    private func wholeTranslation(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) throws -> TranslationResult {
        let normalizedText = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalizedText.isEmpty else {
            throw ServiceError.emptyText
        }
        guard normalizedText.count <= 2_000 else {
            throw ServiceError.textTooLong
        }

        let detectedLanguage = sourceLanguage ?? detectLanguage(in: normalizedText)
        guard LanguageCode.allCases.contains(detectedLanguage),
              LanguageCode.allCases.contains(targetLanguage),
              detectedLanguage != targetLanguage
        else {
            throw ServiceError.unsupportedLanguage
        }

        let knownTranslations: [String: String] = [
            "ja|zh-Hans|彼は静かに本を閉じ、窓の外を見た。": "他静静地合上书，望向窗外。",
            "en|zh-Hans|The evening light faded behind the hills.": "暮色渐渐隐没在群山之后。",
            "zh-Hans|en|他打开了窗户。": "He opened the window.",
            "zh-Hans|ja|他打开了窗户。": "彼は窓を開けた。",
        ]
        let key = "\(detectedLanguage.rawValue)|\(targetLanguage.rawValue)|\(normalizedText)"
        var answer = knownTranslations[key] ?? "这是 Mock 翻译结果，用于离线开发与界面测试。"
#if DEBUG
        // UI tests of a window that has to scroll (`--jerreader-mock-long-translation`):
        // the answer repeats a sentence of the tester's own until it is long.
        if ProcessInfo.processInfo.arguments.contains("--jerreader-resize-short") {
            answer = "Mock 翻译结果"
        } else if ProcessInfo.processInfo.arguments.contains("--jerreader-resize-ten") {
            answer = (1...10).map { "Mock 翻译结果 \($0)" }.joined(separator: "\n")
        } else if ProcessInfo.processInfo.arguments.contains("--jerreader-mock-long-translation") {
            answer += String(repeating: "这是一段为了检查窗口滚动而写的很长的 Mock 译文，不出自任何书籍，只用来让浮窗里的文字多过一屏。", count: 7)
        }
#endif

        return TranslationResult(
            sourceText: normalizedText,
            translatedText: answer,
            sourceLanguage: detectedLanguage,
            targetLanguage: targetLanguage,
            providerIdentifier: "mock",
            providerVersion: "1.0",
            isFromCache: false
        )
    }

    private func wholeExplanation(
        _ request: ContextExplanationRequest
    ) throws -> ContextExplanationResult {
        let focusedText = request.focusedText.trimmingCharacters(
            in: .whitespacesAndNewlines
        )
        guard !focusedText.isEmpty else {
            throw ServiceError.emptyText
        }
        // The reading lens behind 读懂 and 指代 has fixed answers of its own.
        switch request.lens?.mode {
        case .comprehension?:
            return ContextExplanationResult(
                explanation: Self.comprehensionText + "\n当前选句：\(focusedText)",
                providerIdentifier: "mock-explanation",
                providerVersion: "1.0"
            )
        case .reference?:
            return ContextExplanationResult(
                explanation: Self.referenceText + "\n当前选句：\(focusedText)",
                providerIdentifier: "mock-explanation",
                providerVersion: "1.0"
            )
        case .grammar?, .contextMeaning?, nil:
            break
        }
        return ContextExplanationResult(
            explanation: """
            句子主干
            Mock 服务会识别主语、谓语与核心补语。

            成分拆解
            当前选句：\(focusedText)

            语法要点
            测试环境保留真实异步流程，但不会访问外网。
            """,
            providerIdentifier: "mock-explanation",
            providerVersion: "1.0"
        )
    }

    private func detectLanguage(in text: String) -> LanguageCode {
        if text.unicodeScalars.contains(where: { (0x3040 ... 0x30FF).contains($0.value) }) {
            return .japanese
        }
        if text.unicodeScalars.contains(where: { (0x4E00 ... 0x9FFF).contains($0.value) }) {
            return .simplifiedChinese
        }
        return .english
    }
}

/// How the mock answers a comic page (2.5.0), so UI tests can reach each
/// outcome of 整页翻译 without a network.
struct MockPageTranslationBehavior: Equatable, Sendable {
    enum Failure: Equatable, Sendable {
        /// Answers without numbers, twice: 格式不符.
        case formatMismatch
        /// The ChatGPT plan's quota is used up, which stops continuous translation.
        case usageLimit
        /// A passing failure.
        case unavailable
    }

    /// Blocks left out of the answer, which keep their original text. More
    /// than three in ten of a request makes it 格式不符.
    var missingNumbers: Set<Int> = []
    /// Fails every page this way instead of answering.
    var failure: Failure?

    init(missingNumbers: Set<Int> = [], failure: Failure? = nil) {
        self.missingNumbers = missingNumbers
        self.failure = failure
    }
}

extension MockTranslationService: PageTranslationService {
    /// A block's fixed translation, which UI tests look for.
    static func pageTranslationText(number: Int) -> String {
        "Mock 译文 \(number)"
    }

    func pageTranslationPlan(for input: MangaPageTranslationInput) -> MangaPageTranslationPlan {
        MangaPageTranslationProtocol.plan(for: input, mode: .wholePage)
    }

    /// Goes through the real numbered protocol: the answer is written as a
    /// model would write it, streamed in pieces when `streamsPartialText`.
    func translatePage(
        _ input: MangaPageTranslationInput,
        onPartial: MangaPagePartialHandler?
    ) async throws -> MangaPageTranslationResult {
        let behavior = pageBehavior
        let outcome = try await MangaPageTranslationRunner.run(input, onPartial: onPartial) { request, onText in
            switch behavior.failure {
            case .usageLimit?:
                throw ServiceError.planUsageLimitReached
            case .unavailable?:
                throw ServiceError.temporarilyUnavailable
            case .formatMismatch?:
                return MangaPageBatchAnswer(text: "Mock 没有按编号回答。")
            case nil:
                break
            }
            let text = request.tags.compactMap { tag -> String? in
                guard let number = request.blockNumber(ofTag: tag), !behavior.missingNumbers.contains(number)
                else { return nil }
                return "[\(tag)] " + Self.pageTranslationText(number: number)
            }.joined(separator: "\n")
            try await stream(text, to: onText)
            return MangaPageBatchAnswer(text: text)
        }
        return outcome.result(providerIdentifier: "mock", providerVersion: "1.0")
    }
}
