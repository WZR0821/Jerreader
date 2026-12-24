import Foundation

// 2.10.0 R3 general structured-call port (SPEC 4 "地基"): request -> extract text -> strict JSON ->
// structure check -> local per-item check -> ONE format retry -> degrade. Pure logic: the HTTP send is a
// closure the host supplies, so the same flow serves the four API formats, the ChatGPT plan and proxies.

public enum JerreaderAPIFormat: String, CaseIterable, Equatable, Sendable {
    case chatCompletions, responses, anthropicMessages, geminiNative
}

public enum JerreaderStructuredFailure: String, Equatable, Sendable {
    case notJSON, badStructure, noValidItems, requestFailed
}

public enum JerreaderStructuredOutcome: String, Equatable, Sendable {
    case parsed, degraded
}

// MARK: request body

public struct JerreaderStructuredRequest: Equatable, Sendable {
    public var format: JerreaderAPIFormat
    public var model: String
    public var system: String
    public var user: String
    /// The JSON body to send. For Gemini the model goes into the address, not the body.
    public var body: JerreaderJSONValue
}

public enum JerreaderStructuredRequestBuilder {
    /// Non-streaming body with the system and user messages in the shape of each format.
    /// `maxOutputTokens` / `temperature` are optional; Anthropic requires max_tokens, so it defaults to 4096 there.
    /// `extraFields` are merged into the top level last (provider switches such as a JSON mode).
    public static func body(format: JerreaderAPIFormat, model: String, system: String, user: String,
                            maxOutputTokens: Int? = nil, temperature: Double? = nil,
                            extraFields: [String: JerreaderJSONValue] = [:]) -> JerreaderJSONValue {
        var o: [String: JerreaderJSONValue] = [:]
        switch format {
        case .chatCompletions:
            o["model"] = .string(model)
            o["stream"] = .bool(false)
            o["messages"] = .array([
                .object(["role": .string("system"), "content": .string(system)]),
                .object(["role": .string("user"), "content": .string(user)]),
            ])
            if let m = maxOutputTokens { o["max_tokens"] = .int(m) }
            if let t = temperature { o["temperature"] = .double(t) }
        case .responses:
            o["model"] = .string(model)
            o["stream"] = .bool(false)
            o["instructions"] = .string(system)
            o["input"] = .string(user)
            if let m = maxOutputTokens { o["max_output_tokens"] = .int(m) }
            if let t = temperature { o["temperature"] = .double(t) }
        case .anthropicMessages:
            o["model"] = .string(model)
            o["stream"] = .bool(false)
            o["system"] = .string(system)
            o["messages"] = .array([.object(["role": .string("user"), "content": .string(user)])])
            o["max_tokens"] = .int(maxOutputTokens ?? 4096)
            if let t = temperature { o["temperature"] = .double(t) }
        case .geminiNative:
            o["systemInstruction"] = .object(["parts": .array([.object(["text": .string(system)])])])
            o["contents"] = .array([.object(["role": .string("user"), "parts": .array([.object(["text": .string(user)])])])])
            var gc: [String: JerreaderJSONValue] = [:]
            if let m = maxOutputTokens { gc["maxOutputTokens"] = .int(m) }
            if let t = temperature { gc["temperature"] = .double(t) }
            if !gc.isEmpty { o["generationConfig"] = .object(gc) }
        }
        for (k, v) in extraFields {
            if k == "generationConfig", case .object(let fields) = v, case .object(let limits)? = o[k] {
                o[k] = .object(fields.merging(limits) { _, limit in limit })
            } else {
                o[k] = v
            }
        }
        return .object(o)
    }

    public static func request(format: JerreaderAPIFormat, model: String, system: String, user: String,
                               maxOutputTokens: Int? = nil, temperature: Double? = nil,
                               extraFields: [String: JerreaderJSONValue] = [:]) -> JerreaderStructuredRequest {
        JerreaderStructuredRequest(format: format, model: model, system: system, user: user,
                                   body: body(format: format, model: model, system: system, user: user,
                                              maxOutputTokens: maxOutputTokens, temperature: temperature, extraFields: extraFields))
    }
}

// MARK: answer text and JSON extraction

public enum JerreaderStructuredText {
    /// The answer text of a 2xx response body. "" when the body has no text.
    public static func answerText(format: JerreaderAPIFormat, body: JerreaderJSONValue) -> String {
        switch format {
        case .chatCompletions:
            return body["choices"]?[0]?["message"]?["content"]?.stringValue ?? ""
        case .responses:
            if let ot = body["output_text"]?.stringValue, !ot.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return ot
            }
            var out = ""
            for item in body["output"]?.arrayValue ?? [] {
                for part in item["content"]?.arrayValue ?? [] { out += part["text"]?.stringValue ?? "" }
            }
            return out
        case .anthropicMessages:
            var out = ""
            for part in body["content"]?.arrayValue ?? [] {
                let type = part["type"]?.stringValue ?? "text"
                if type == "text" { out += part["text"]?.stringValue ?? "" }
            }
            return out
        case .geminiNative:
            var out = ""
            for cand in body["candidates"]?.arrayValue ?? [] {
                for part in cand["content"]?["parts"]?.arrayValue ?? [] {
                    if part["thought"]?.isTrue == true { continue }
                    out += part["text"]?.stringValue ?? ""
                }
            }
            return out
        }
    }

    private static let trimSet: Set<Unicode.Scalar> = [" ", "\t", "\r", "\n", "\u{FEFF}"]

    private static func trimmed(_ a: ArraySlice<Unicode.Scalar>, _ set: Set<Unicode.Scalar>) -> ArraySlice<Unicode.Scalar> {
        var lo = a.startIndex, hi = a.endIndex
        while lo < hi, set.contains(a[lo]) { lo += 1 }
        while hi > lo, set.contains(a[hi - 1]) { hi -= 1 }
        return a[lo..<hi]
    }

    private static func indexOf(_ needle: [Unicode.Scalar], in a: ArraySlice<Unicode.Scalar>) -> Int? {
        guard needle.count <= a.count else { return nil }
        var i = a.startIndex
        while i + needle.count <= a.endIndex {
            if Array(a[i..<i + needle.count]) == needle { return i }
            i += 1
        }
        return nil
    }

    /// The candidate JSON object text: trim spaces and U+FEFF; if the text has ``` take what follows the first
    /// ``` (an optional language word up to the first newline is skipped) up to the next ``` or the end;
    /// then the substring from the first { to the last }. nil when there is no such substring.
    /// (Whether it is valid JSON is `JerreaderStrictJSON`'s job.)
    public static func jsonObjectCandidate(_ text: String) -> String? {
        let all = Array(text.unicodeScalars)
        var s = trimmed(all[...], trimSet)
        let fence: [Unicode.Scalar] = ["`", "`", "`"]
        if let f = indexOf(fence, in: s) {
            var rest = s[(f + 3)...]
            if let g = indexOf(fence, in: rest) { rest = rest[rest.startIndex..<g] }
            s = rest
            if let nl = s.firstIndex(of: "\n") {
                let first = trimmed(s[s.startIndex..<nl], [" ", "\t", "\r", "\n", "\u{0B}", "\u{0C}"])
                let isWord = first.isEmpty || first.allSatisfy { u in
                    let c = Character(u); return c.isLetter || c.isNumber
                }
                if isWord { s = s[(nl + 1)...] }
            }
        }
        guard let i = s.firstIndex(of: "{"), let j = s.lastIndex(of: "}"), j >= i else { return nil }
        var v = String.UnicodeScalarView()
        v.append(contentsOf: s[i...j])
        return String(v)
    }

    /// Candidate parsed strictly; nil unless the top level is an object.
    public static func jsonObject(_ text: String) -> (text: String, value: JerreaderJSONValue)? {
        guard let cand = jsonObjectCandidate(text), let v = JerreaderStrictJSON.parse(cand), v.objectValue != nil else { return nil }
        return (cand, v)
    }
}

// MARK: validators

public struct JerreaderDroppedItem: Equatable, Sendable {
    public var index: Int
    public var reason: String
    public init(index: Int, reason: String) { self.index = index; self.reason = reason }
}

public enum JerreaderValidation<Item> {
    case badStructure
    /// `modelItemCount` is how many items the model gave; kept items are those that passed the local check.
    case checked(items: [Item], dropped: [JerreaderDroppedItem], modelItemCount: Int)
}

public protocol JerreaderStructuredValidator {
    associatedtype Item
    /// Structure check plus local per-item check of a parsed top-level object.
    func validate(_ object: JerreaderJSONValue) -> JerreaderValidation<Item>
    /// Optional: names the field the model most often gets wrong. Added to the retry message after a badStructure
    /// failure only (R6-RM-1); nil = the generic reason alone.
    var badStructureHint: String? { get }
    /// Optional salvage of independent rows. The transport envelope is always parsed strictly.
    func recover(_ text: String) -> JerreaderJSONValue?
}

public extension JerreaderStructuredValidator {
    var badStructureHint: String? { nil }
    func recover(_ text: String) -> JerreaderJSONValue? { nil }
}

/// The reference validator of the fixture (`validators.terms`).
public struct JerreaderTermsItem: Equatable {
    public var sentence: Int
    public var surface: String
    public var reading: String?
}

public struct JerreaderTermsValidator: JerreaderStructuredValidator {
    public var sentences: [String]
    public init(sentences: [String]) { self.sentences = sentences }

    public func validate(_ object: JerreaderJSONValue) -> JerreaderValidation<JerreaderTermsItem> {
        guard let terms = object["terms"]?.arrayValue else { return .badStructure }
        var parsed: [JerreaderTermsItem] = []
        for t in terms {
            guard let o = t.objectValue, case .int(let sentence)? = o["sentence"],
                  let surface = o["surface"]?.stringValue,
                  !surface.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return .badStructure }
            var reading: String?
            switch o["reading"] {
            case nil, .null?: reading = nil
            case .string(let r)?: reading = r
            default: return .badStructure
            }
            parsed.append(JerreaderTermsItem(sentence: sentence, surface: surface, reading: reading))
        }
        var kept: [JerreaderTermsItem] = []
        var dropped: [JerreaderDroppedItem] = []
        for (i, t) in parsed.enumerated() {
            if t.sentence < 0 || t.sentence >= sentences.count {
                dropped.append(.init(index: i, reason: "sentenceOutOfRange"))
            } else if !JerreaderText.containsExactly(sentences[t.sentence], t.surface) {
                dropped.append(.init(index: i, reason: "surfaceNotInSentence"))
            } else {
                kept.append(t)
            }
        }
        return .checked(items: kept, dropped: dropped, modelItemCount: parsed.count)
    }
}

// MARK: the flow

public struct JerreaderStructuredResult<Item> {
    public var outcome: JerreaderStructuredOutcome
    /// How many requests were sent (each one leaves one usage record under the caller's feature id).
    public var requestCount: Int
    public var items: [Item]?
    public var dropped: [JerreaderDroppedItem]
    /// Why the first attempt was retried (nil when there was no retry).
    public var retryReason: JerreaderStructuredFailure?
    public var degradedReason: JerreaderStructuredFailure?
}

public struct JerreaderHTTPResult: Sendable {
    public var status: Int
    public var body: Data
    public init(status: Int, body: Data) { self.status = status; self.body = body }
}

extension JerreaderStructuredResult: Sendable where Item: Sendable {}

public enum JerreaderStructuredCall {
    public static let retrySuffixTemplate = "\n\n上一次的回答不符合要求：{reason}。请只输出符合要求的 JSON，不要加说明。"
    public static let retryReasons: [JerreaderStructuredFailure: String] = [
        .notJSON: "不是有效的 JSON",
        .badStructure: "缺少必须的字段或字段类型不对",
        .noValidItems: "内容在原文里找不到",
    ]

    public static func retryUserMessage(user: String, reason: JerreaderStructuredFailure, hint: String? = nil) -> String {
        var text = retryReasons[reason] ?? ""
        if reason == .badStructure, let hint, !hint.isEmpty { text += "（" + hint + "）" }
        return user + retrySuffixTemplate.replacingOccurrences(of: "{reason}", with: text)
    }

    /// Runs the flow. `send` does the HTTP call for a request and throws on a network error or cancellation.
    /// A non-2xx status, a thrown error or a cancelled call ends the call as degraded/requestFailed with NO
    /// format retry. After a format failure exactly one retry is sent (same system, user + suffix, no earlier
    /// answer); a second failure degrades with the second failure's code and `retryReason` = the first's.
    public static func run<V: JerreaderStructuredValidator>(
        format: JerreaderAPIFormat, model: String, system: String, user: String, validator: V,
        maxOutputTokens: Int? = nil, temperature: Double? = nil, extraFields: [String: JerreaderJSONValue] = [:],
        allowFormatRetry: Bool = true,
        send: (JerreaderStructuredRequest) async throws -> JerreaderHTTPResult
    ) async -> JerreaderStructuredResult<V.Item> {
        var firstReason: JerreaderStructuredFailure?
        var lastFailure: JerreaderStructuredFailure = .notJSON
        let attempts = allowFormatRetry ? 2 : 1
        for attempt in 0..<attempts {
            let u = attempt == 0 ? user : retryUserMessage(user: user, reason: firstReason!, hint: validator.badStructureHint)
            let req = JerreaderStructuredRequestBuilder.request(format: format, model: model, system: system, user: u,
                                                                 maxOutputTokens: maxOutputTokens, temperature: temperature,
                                                                 extraFields: extraFields)
            let res: JerreaderHTTPResult
            do { res = try await send(req) } catch {
                return JerreaderStructuredResult(outcome: .degraded, requestCount: attempt + 1, items: nil, dropped: [],
                                                 retryReason: firstReason, degradedReason: .requestFailed)
            }
            guard (200..<300).contains(res.status) else {
                return JerreaderStructuredResult(outcome: .degraded, requestCount: attempt + 1, items: nil, dropped: [],
                                                 retryReason: firstReason, degradedReason: .requestFailed)
            }
            let (failure, items, dropped) = evaluate(format: format, data: res.body, validator: validator)
            if failure == nil {
                return JerreaderStructuredResult(outcome: .parsed, requestCount: attempt + 1, items: items, dropped: dropped,
                                                 retryReason: firstReason, degradedReason: nil)
            }
            lastFailure = failure!
            if attempt == 0 && allowFormatRetry { firstReason = failure }
        }
        return JerreaderStructuredResult(outcome: .degraded, requestCount: attempts, items: nil, dropped: [],
                                         retryReason: firstReason, degradedReason: lastFailure)
    }

    /// Steps 2-5 for one response body.
    public static func evaluate<V: JerreaderStructuredValidator>(
        format: JerreaderAPIFormat, data: Data, validator: V
    ) -> (JerreaderStructuredFailure?, [V.Item]?, [JerreaderDroppedItem]) {
        guard let body = JerreaderStrictJSON.parse(data) else { return (.notJSON, nil, []) }
        let text = JerreaderStructuredText.answerText(format: format, body: body)
        guard let obj = JerreaderStructuredText.jsonObject(text)?.value ?? validator.recover(text) else { return (.notJSON, nil, []) }
        switch validator.validate(obj) {
        case .badStructure:
            return (.badStructure, nil, [])
        case .checked(let items, let dropped, let n):
            if n > 0 && items.isEmpty { return (.noValidItems, nil, dropped) }
            return (nil, items, dropped)
        }
    }
}

// MARK: exact text helpers (code-point exact; Swift's own `contains` folds canonical equivalents)

public enum JerreaderText {
    /// Substring test on the UTF-8 bytes: exact, no Unicode normalisation.
    public static func containsExactly(_ haystack: String, _ needle: String) -> Bool {
        let h = Array(haystack.utf8), n = Array(needle.utf8)
        return firstIndex(of: n, in: h, from: 0) != nil
    }

    /// First occurrence of `needle` in `hay` at or after `from` (byte offsets), nil if none. Empty needle: nil.
    static func firstIndex(of n: [UInt8], in h: [UInt8], from: Int) -> Int? {
        guard !n.isEmpty, n.count <= h.count, from >= 0 else { return nil }
        var i = from
        let last = h.count - n.count
        while i <= last {
            if h[i] == n[0] {
                var k = 1
                while k < n.count, h[i + k] == n[k] { k += 1 }
                if k == n.count { return i }
            }
            i += 1
        }
        return nil
    }
}
