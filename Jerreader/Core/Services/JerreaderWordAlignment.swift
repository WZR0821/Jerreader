import Foundation

// 2.10.0 R3 原文点词、译文同步高亮 (SPEC 4): prompt assembly, reply parsing, the no-request decision,
// the dictionary fallback, and the 250 ms / per-card-cache timing. Pure functions and one value-type state
// machine; every offset is a UTF-16 code unit offset, start inclusive, end exclusive.
// NOT here: cutting a tapped position into a word (点词切分, designed by the R3 host session).

/// A half-open range of UTF-16 code unit offsets.
public struct JerreaderUTF16Range: Hashable, Equatable, Comparable, Sendable {
    public var start: Int
    public var end: Int
    public init(_ start: Int, _ end: Int) { self.start = start; self.end = end }
    public static func < (a: JerreaderUTF16Range, b: JerreaderUTF16Range) -> Bool {
        a.start != b.start ? a.start < b.start : a.end < b.end
    }
}

public enum JerreaderWordAlignment {
    /// Shown under the 原文 area for a word without its own counterpart.
    public static let noCorrespondenceHint = "这个词在译文里没有单独对应"
    public static let debounceMs = 250
    /// Request parameters (not part of the strings): plain text, no JSON mode, reasoning off; usage recorded under `translate`.
    public static let maxOutputTokens = 32
    public static let temperature = 0.0
    public static let usageFeatureID = "translate"
}

// MARK: prompt

public enum JerreaderWordAlignmentPrompt {
    /// The system message, byte for byte: nothing else (no example, no format note).
    public static let system = "从译文中找出与原文【】内词语对应的部分，原样摘出；多段用|分隔；没有对应输出：无。原文是活用形或带助动词时，返回译文里对应的短语。只输出结果。"

    /// "译文：" + translation + "\n原文：" + source with 【 at `start` and 】 at `end`. Nothing is escaped or removed.
    /// nil when the range is empty, outside the source, or would split a surrogate pair.
    public static func user(translation: String, source: String, start: Int, end: Int) -> String? {
        let u = Array(source.utf16)
        guard start >= 0, start < end, end <= u.count else { return nil }
        func isLow(_ c: UInt16) -> Bool { c >= 0xDC00 && c < 0xE000 }
        func isHigh(_ c: UInt16) -> Bool { c >= 0xD800 && c < 0xDC00 }
        if start > 0, isHigh(u[start - 1]), isLow(u[start]) { return nil }
        if end < u.count, isHigh(u[end - 1]), isLow(u[end]) { return nil }
        let bracketed = String(decoding: u[0..<start], as: UTF16.self) + "【"
            + String(decoding: u[start..<end], as: UTF16.self) + "】"
            + String(decoding: u[end...], as: UTF16.self)
        return "译文：" + translation + "\n原文：" + bracketed
    }
}

// MARK: parse

public struct JerreaderAlignmentResult: Equatable, Sendable {
    public var correspondence: Bool
    /// Sorted, merged ranges in the translation (empty when there is no correspondence).
    public var ranges: [JerreaderUTF16Range]
    public static let none = JerreaderAlignmentResult(correspondence: false, ranges: [])
}

public enum JerreaderWordAlignmentParser {
    /// Parses the model's plain-text reply against the translation. No second request is ever made.
    /// "无" / "无。" -> none. Otherwise split on ASCII `|`, trim, drop empties; each piece must occur in the
    /// translation exactly; pieces are placed in order (first occurrence at or after the end of the previous
    /// placed piece, else the first occurrence anywhere); a piece not found anywhere is dropped (the found
    /// ones still count); none found -> none. Placed ranges are sorted and overlapping/touching ones merged.
    public static func parse(reply: String, translation: String) -> JerreaderAlignmentResult {
        let t = reply.trimmingCharacters(in: .whitespacesAndNewlines)
        if t == "无" || t == "无。" { return .none }
        let pieces = t.split(separator: "|", omittingEmptySubsequences: false)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        if pieces.isEmpty { return .none }
        let hay = Array(translation.utf16)
        var chosen: [JerreaderUTF16Range] = []
        var cursor = 0
        for p in pieces {
            let n = Array(p.utf16)
            guard let i = firstIndex(of: n, in: hay, from: cursor) ?? firstIndex(of: n, in: hay, from: 0) else { continue }
            chosen.append(JerreaderUTF16Range(i, i + n.count))
            cursor = i + n.count
        }
        if chosen.isEmpty { return .none }
        chosen.sort()
        var merged: [JerreaderUTF16Range] = []
        for r in chosen {
            if let last = merged.last, r.start <= last.end {
                merged[merged.count - 1].end = max(last.end, r.end)
            } else {
                merged.append(r)
            }
        }
        return JerreaderAlignmentResult(correspondence: true, ranges: merged)
    }

    static func firstIndex(of n: [UInt16], in h: [UInt16], from: Int) -> Int? {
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

// MARK: decision without a request

public enum JerreaderTapKind: String, Equatable {
    /// A plain tap on a recognised unit (or on white space when `unit` is nil).
    case tap
    /// A long-press selection sent with the menu entry 对照 (the function-word rule does not apply).
    case selection
}

public struct JerreaderTapDecision: Equatable {
    public var ignoresTap = false
    public var sendsRequest = false
    public var showsNoCorrespondenceLine = false
    public var highlightsSource = false
    /// True when the translation is not an AI translation: no AI request, the dictionary fallback applies.
    public var usesFallback = false
}

public enum JerreaderWordAlignmentDecision {
    /// Decides what a tap does before any request is made.
    /// - revision state of the 原文 area: nothing at all.
    /// - no unit (white space): nothing is sent, shown or highlighted.
    /// - function word (single particle, punctuation, article) on a plain tap: highlight the source, show the
    ///   "no counterpart" line, send nothing. A long-press selection is always treated as a content request.
    /// - translation not AI (system / on-device / offline / request failed): fallback, no AI request.
    public static func decide(isRevisionState: Bool, hasUnit: Bool, isFunctionWord: Bool,
                              kind: JerreaderTapKind, translationIsAI: Bool) -> JerreaderTapDecision {
        var d = JerreaderTapDecision()
        if isRevisionState { d.ignoresTap = true; return d }
        guard hasUnit else { return d }
        d.highlightsSource = true
        if kind == .tap && isFunctionWord { d.showsNoCorrespondenceLine = true; return d }
        if !translationIsAI { d.usesFallback = true; return d }
        d.sendsRequest = true
        return d
    }
}

// MARK: dictionary fallback

/// The dictionary side of the fallback, kept a protocol so the host can plug in the ja-zh / ecdict lookup.
public protocol JerreaderGlossLookup {
    /// The first dictionary entry's gloss text of the tapped unit's dictionary form
    /// (ja: ja-zh `zh` field; en: ecdict translation lines). nil when the word is not in the dictionary.
    func firstEntryGloss(forSurface surface: String, language: String) -> String?
}

public struct JerreaderFallbackResult: Equatable {
    public var candidates: [String]
    public var matched: String?
    public var range: JerreaderUTF16Range?
}

public enum JerreaderWordAlignmentFallback {
    /// Gloss candidates, in dictionary order: delete text in （）/(); for `en` delete leading part-of-speech tags
    /// (`n.` `vt.` `adj.` ... at the start of a line); split on ； ; ， , 、 / and newlines; split again on … ～ 〜 ~;
    /// trim; drop empty and duplicates (first kept). Candidates shorter than 2 UTF-16 units are discarded unless
    /// every candidate is that short.
    public static func candidates(entryZh: String, language: String) -> [String] {
        let s = removeBracketed(entryZh)
        var out: [String] = []
        for var line in s.split(separator: "\n", omittingEmptySubsequences: false).map(String.init) {
            if language == "en" { line = stripLeadingPOS(line) }
            for part in line.split(whereSeparator: { "；;，,、/".contains($0) }) {
                for frag in part.split(whereSeparator: { "…～〜~".contains($0) }) {
                    let g = frag.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !g.isEmpty { out.append(g) }
                }
            }
        }
        var seen = Set<String>(), res: [String] = []
        for g in out where !seen.contains(g) { seen.insert(g); res.append(g) }
        let long = res.filter { $0.utf16.count >= 2 }
        return long.isEmpty ? res : long
    }

    /// Searches the candidates (longest first, equal length in dictionary order) in the translation as exact
    /// substrings. The first candidate with any occurrence matches; with several occurrences the one whose centre,
    /// as a fraction of the translation length, is nearest the centre of the tapped range as a fraction of the
    /// source length wins (a tie takes the earlier one; compared exactly, in integers).
    public static func match(entryZh: String, language: String, translation: String, sourceLength: Int,
                             tapStart: Int, tapEnd: Int) -> JerreaderFallbackResult {
        let cands = candidates(entryZh: entryZh, language: language)
        let order = cands.indices.sorted { a, b in
            let la = cands[a].utf16.count, lb = cands[b].utf16.count
            return la != lb ? la > lb : a < b
        }
        let hay = Array(translation.utf16)
        let tLen = max(hay.count, 1), sLen = max(sourceLength, 1)
        let tapCentre2 = tapStart + tapEnd
        for i in order {
            let g = Array(cands[i].utf16)
            var best: Int?
            var bestDist = 0
            var k = 0
            while let j = JerreaderWordAlignmentParser.firstIndex(of: g, in: hay, from: k) {
                // |occurrenceCentre/T - tapCentre/S| * 2*T*S, an integer
                let dist = abs((2 * j + g.count) * sLen - tapCentre2 * tLen)
                if best == nil || dist < bestDist { best = j; bestDist = dist }
                k = j + 1
            }
            if let b = best {
                return JerreaderFallbackResult(candidates: cands, matched: cands[i], range: JerreaderUTF16Range(b, b + g.count))
            }
        }
        return JerreaderFallbackResult(candidates: cands, matched: nil, range: nil)
    }

    /// Convenience that asks the lookup for the unit's gloss first. nil when the dictionary has no entry.
    public static func match(lookup: JerreaderGlossLookup, language: String, translation: String,
                             source: String, start: Int, end: Int) -> JerreaderFallbackResult? {
        let u = Array(source.utf16)
        guard start >= 0, start < end, end <= u.count else { return nil }
        let surface = String(decoding: u[start..<end], as: UTF16.self)
        guard let zh = lookup.firstEntryGloss(forSurface: surface, language: language) else { return nil }
        return match(entryZh: zh, language: language, translation: translation, sourceLength: u.count,
                     tapStart: start, tapEnd: end)
    }

    static func removeBracketed(_ s: String) -> String {
        let opens: Set<Character> = ["（", "("], closes: Set<Character> = ["）", ")"]
        let chars = Array(s)
        var out = ""
        var i = 0
        while i < chars.count {
            if opens.contains(chars[i]), let j = (i + 1..<chars.count).first(where: { closes.contains(chars[$0]) }) {
                i = j + 1
            } else {
                out.append(chars[i]); i += 1
            }
        }
        return out
    }

    /// Removes `^\s*(?:[a-z]{1,6}\.\s*)+` (case-insensitive) when at least one tag is there.
    static func stripLeadingPOS(_ line: String) -> String {
        let u = Array(line.unicodeScalars)
        func isSpace(_ c: Unicode.Scalar) -> Bool { c.properties.isWhitespace }
        func isLetter(_ c: Unicode.Scalar) -> Bool { (c.value >= 65 && c.value <= 90) || (c.value >= 97 && c.value <= 122) }
        var i = 0
        while i < u.count, isSpace(u[i]) { i += 1 }
        var matched = false
        var end = i
        while true {
            var j = end, letters = 0
            while j < u.count, isLetter(u[j]) { j += 1; letters += 1 }
            guard letters >= 1, letters <= 6, j < u.count, u[j] == "." else { break }
            j += 1
            while j < u.count, isSpace(u[j]) { j += 1 }
            end = j
            matched = true
        }
        guard matched else { return line }
        var v = String.UnicodeScalarView()
        v.append(contentsOf: u[end...])
        return String(v)
    }
}

// MARK: per-card state: 250 ms debounce and cache

public struct JerreaderAlignmentRequest: Equatable {
    /// When the request goes out (tap time + 250 ms).
    public var atMs: Int
    public var range: JerreaderUTF16Range
}

/// The word-alignment state of one translation card. All times are caller-supplied milliseconds, so the host can drive
/// it with a real timer (`advance(toMs:)` from the timer callback) and tests can drive it with fake time.
/// Every operation first lets time pass up to its own `atMs`, so a pending request that fell due is returned by that call.
public struct JerreaderWordAlignmentCard {
    public let translation: String
    public private(set) var selection: JerreaderUTF16Range?
    public private(set) var pending: JerreaderAlignmentRequest?
    /// Insertion-ordered cache keys; the value is the parsed (or fallback) result for that source range.
    public private(set) var cacheKeys: [JerreaderUTF16Range] = []
    private var cache: [JerreaderUTF16Range: JerreaderAlignmentResult] = [:]
    private var inFlight: Set<JerreaderUTF16Range> = []
    private var hintShown = false

    public init(translation: String) { self.translation = translation }

    /// When the host's timer should fire next (the pending request's due time), nil when nothing is pending.
    public var nextTimerMs: Int? { pending?.atMs }

    /// The result to show for the current selection (nil: nothing selected, or still waiting).
    public var displayedResult: JerreaderAlignmentResult? { selection.flatMap { cache[$0] } }
    /// True while the selection waits for an answer (the small spinner at the top right of the translation area).
    public var isWaiting: Bool { selection.map { cache[$0] == nil } ?? false }
    public func cached(_ range: JerreaderUTF16Range) -> JerreaderAlignmentResult? { cache[range] }

    /// Lets time pass: a pending request whose time has come goes out (and is then in flight, never cancelled).
    public mutating func advance(toMs t: Int) -> [JerreaderAlignmentRequest] {
        guard let p = pending, p.atMs <= t else { return [] }
        pending = nil
        inFlight.insert(p.range)
        return [p]
    }

    /// A tap on a recognised unit that may send. Tapping the current selection again clears it. Otherwise the unit is
    /// selected at once; from the cache it shows at once and sends nothing; else a request goes out 250 ms later unless
    /// another tap replaces it (extension beyond the fixture: nothing is sent for a range already in flight).
    public mutating func tap(_ range: JerreaderUTF16Range, atMs t: Int) -> [JerreaderAlignmentRequest] {
        let sent = advance(toMs: t)
        pending = nil
        if selection == range {
            selection = nil
        } else {
            selection = range
            if cache[range] == nil && !inFlight.contains(range) {
                pending = JerreaderAlignmentRequest(atMs: t + JerreaderWordAlignment.debounceMs, range: range)
            }
        }
        return sent
    }

    /// A tap on empty space (or a function word / white space that clears the highlight): clears the selection and drops a pending request.
    public mutating func tapEmpty(atMs t: Int) -> [JerreaderAlignmentRequest] {
        let sent = advance(toMs: t)
        selection = nil
        pending = nil
        return sent
    }

    /// An answer arrives (any time after its request went out): stored under the tapped range; it shows only if that
    /// range is the current selection (`displayedResult`).
    public mutating func receive(range: JerreaderUTF16Range, result: JerreaderAlignmentResult, atMs t: Int) -> [JerreaderAlignmentRequest] {
        let sent = advance(toMs: t)
        inFlight.remove(range)
        if cache[range] == nil { cacheKeys.append(range) }
        cache[range] = result
        return sent
    }

    public mutating func receive(range: JerreaderUTF16Range, reply: String, atMs t: Int) -> [JerreaderAlignmentRequest] {
        receive(range: range, result: JerreaderWordAlignmentParser.parse(reply: reply, translation: translation), atMs: t)
    }

    /// The request failed: no retry; the host falls back to the dictionary and stores that result with `receive(range:result:atMs:)`.
    public mutating func requestFailed(range: JerreaderUTF16Range) { inFlight.remove(range) }

    /// "这个词在译文里没有单独对应" is shown once per card: true the first time it is asked for.
    public mutating func takeNoCorrespondenceHint() -> Bool {
        if hintShown { return false }
        hintShown = true
        return true
    }
}
