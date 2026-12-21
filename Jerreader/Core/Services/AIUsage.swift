import Foundation
import CoreFoundation

// 2.9.0 (docs/SPEC_2.9.0.md section 5): what a model's answer cost, read from
// the service's own report, and the estimate used when it reports nothing.
// Foundation only, so the host tests compile it alone; the rules are the ones
// of shared/parity/ai_usage.json, which Android's parser reads too.

/// What a model said one answer cost, when the service said so. Every field
/// can be missing. `inputTokens` counts every input token, cached ones
/// included; `cachedInputTokens` is the cache-read part of it. `outputTokens`
/// counts every output token, reasoning included; `reasoningTokens` is that part.
struct AIUsage: Equatable, Sendable {
    var inputTokens: Int?
    var cachedInputTokens: Int?
    var outputTokens: Int?
    var reasoningTokens: Int?
    var providerTotalTokens: Int?
    var toolInputTokens: Int?

    init(
        inputTokens: Int? = nil,
        cachedInputTokens: Int? = nil,
        outputTokens: Int? = nil,
        reasoningTokens: Int? = nil,
        providerTotalTokens: Int? = nil,
        toolInputTokens: Int? = nil
    ) {
        self.inputTokens = inputTokens
        self.cachedInputTokens = cachedInputTokens
        self.outputTokens = outputTokens
        self.reasoningTokens = reasoningTokens
        self.providerTotalTokens = providerTotalTokens
        self.toolInputTokens = toolInputTokens
    }

    var isEmpty: Bool {
        inputTokens == nil && cachedInputTokens == nil && outputTokens == nil && reasoningTokens == nil
            && providerTotalTokens == nil && toolInputTokens == nil
    }
}

/// The four formats a model is called in directly.
enum AIStreamFormat: Equatable, Sendable {
    case responses
    case chatCompletions
    case anthropicMessages
    case gemini
}

/// Reads the usage object of a response, a body or a stream event, into an
/// `AIUsage`. In a stream every field takes the last value reported, never a
/// sum (a service that reports running totals on every chunk would be counted
/// again and again otherwise); a field a later report leaves out keeps what
/// was reported before.
struct AIUsageAccumulator: Equatable, Sendable {
    private(set) var usage = AIUsage()
    /// Anthropic reports the input in three parts that are added.
    private var anthropicInput: Int?
    private var anthropicCacheWrite: Int?
    private var anthropicCacheRead: Int?
    private var geminiCandidates: Int?

    init() {}

    /// Reads `value`, the usage object of the format: `usage` for the first
    /// three, `usageMetadata` for Gemini.
    mutating func add(_ value: Any?, format: AIStreamFormat) {
        guard let fields = value as? [String: Any] else { return }
        if format == .chatCompletions || format == .responses {
            set(\.providerTotalTokens, Self.int(fields["total_tokens"]))
        }
        switch format {
        case .chatCompletions:
            set(\.inputTokens, Self.int(fields["prompt_tokens"]))
            set(\.outputTokens, Self.int(fields["completion_tokens"]))
            let promptDetails = fields["prompt_tokens_details"] as? [String: Any]
            // OpenAI names the cached part in the details, DeepSeek beside them.
            set(\.cachedInputTokens, Self.int(promptDetails?["cached_tokens"]) ?? Self.int(fields["prompt_cache_hit_tokens"]))
            set(\.reasoningTokens, Self.int((fields["completion_tokens_details"] as? [String: Any])?["reasoning_tokens"]))
        case .responses:
            set(\.inputTokens, Self.int(fields["input_tokens"]))
            set(\.outputTokens, Self.int(fields["output_tokens"]))
            set(\.cachedInputTokens, Self.int((fields["input_tokens_details"] as? [String: Any])?["cached_tokens"]))
            set(\.reasoningTokens, Self.int((fields["output_tokens_details"] as? [String: Any])?["reasoning_tokens"]))
        case .anthropicMessages:
            if let tokens = Self.int(fields["input_tokens"]) { anthropicInput = tokens }
            if let tokens = Self.int(fields["cache_creation_input_tokens"]) { anthropicCacheWrite = tokens }
            if let tokens = Self.int(fields["cache_read_input_tokens"]) { anthropicCacheRead = tokens }
            if anthropicInput != nil || anthropicCacheWrite != nil || anthropicCacheRead != nil {
                let sum = (anthropicInput ?? 0) + (anthropicCacheWrite ?? 0) + (anthropicCacheRead ?? 0)
                usage.inputTokens = sum <= Int(Int32.max) ? sum : nil
            }
            set(\.cachedInputTokens, anthropicCacheRead)
            set(\.outputTokens, Self.int(fields["output_tokens"]))
        case .gemini:
            set(\.inputTokens, Self.int(fields["promptTokenCount"]))
            set(\.cachedInputTokens, Self.int(fields["cachedContentTokenCount"]))
            set(\.providerTotalTokens, Self.int(fields["totalTokenCount"]))
            set(\.toolInputTokens, Self.int(fields["toolUsePromptTokenCount"]))
            if let count = Self.int(fields["candidatesTokenCount"]) { geminiCandidates = count }
            set(\.reasoningTokens, Self.int(fields["thoughtsTokenCount"]))
            if geminiCandidates != nil || usage.reasoningTokens != nil {
                let sum = (geminiCandidates ?? 0) + (usage.reasoningTokens ?? 0)
                usage.outputTokens = sum <= Int(Int32.max) ? sum : nil
            }
        }
    }

    /// The usage of a whole (not streamed) body of `format`; nil when it has none.
    static func usage(inBody data: Data, format: AIStreamFormat) -> AIUsage? {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }
        return usage(inObject: object, format: format)
    }

    static func usage(inObject object: [String: Any], format: AIStreamFormat) -> AIUsage? {
        var reader = AIUsageAccumulator()
        reader.add(object[format == .gemini ? "usageMetadata" : "usage"], format: format)
        return reader.usage.isEmpty ? nil : reader.usage
    }

    private mutating func set(_ path: WritableKeyPath<AIUsage, Int?>, _ value: Int?) {
        if let value { usage[keyPath: path] = value }
    }

    private static func int(_ value: Any?) -> Int? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
              let tokens = Int(exactly: number.doubleValue), (0...Int(Int32.max)).contains(tokens) else { return nil }
        return tokens
    }
}

// MARK: - Estimate

/// What a request is counted as when the service reported nothing: quarter
/// units over the Unicode scalars. 4 for each scalar of the kana, the CJK
/// ideographs, hangul and the full-width forms (the ranges below), 0 for
/// whitespace, 1 for any other; tokens = (units + 3) / 4.
enum AIUsageEstimate {
    static func tokens(for text: String) -> Int {
        var units = 0
        for scalar in text.unicodeScalars {
            // The ranges are judged first: U+3000, the ideographic space, is in
            // the CJK symbols range and counts 4, as on Android.
            if isWide(scalar.value) {
                units += 4
            } else if !scalar.properties.isWhitespace {
                units += 1
            }
        }
        return (units + 3) / 4
    }

    private static func isWide(_ value: UInt32) -> Bool {
        switch value {
        case 0x3000 ... 0x303F, 0x3040 ... 0x309F, 0x30A0 ... 0x30FF, 0x3400 ... 0x4DBF,
             0x4E00 ... 0x9FFF, 0xAC00 ... 0xD7AF, 0xFF00 ... 0xFFEF:
            return true
        default:
            return false
        }
    }
}
