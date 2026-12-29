import Foundation

struct SentencePractice: Codable, Equatable {
    var answer: String
    var prompt: String

    static func make(source: String, answer: String) -> Self? {
        let term = answer.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !term.isEmpty, source.contains(term) else { return nil }
        return Self(answer: term, prompt: source.replacingOccurrences(of: term, with: "［____］"))
    }

    static func decode(_ data: Data?) -> Self? {
        data.flatMap { try? JSONDecoder().decode(Self.self, from: $0) }
    }
}

enum ReaderPracticeRules {
    static func missingWord(_ text: String) -> String {
        let words = text.split { !$0.isLetter && !$0.isNumber || "がをはにでとへも".contains($0) }
        guard !words.isEmpty else { return text.first(where: { $0.isLetter || $0.isNumber }).map(String.init) ?? "" }
        return String(words[words.count / 2].prefix(12))
    }

    static func acceptedIndices<ID: Hashable>(valid: Set<ID>, answers: [ID]) -> [Int] {
        var seen = Set<ID>()
        return answers.indices.filter { valid.contains(answers[$0]) && seen.insert(answers[$0]).inserted }
    }

    static let orderPrompt = "只给第一行的原句插入 2 到 7 个半角竖线 |，分成 3 到 8 个不同的意义片段。所有字符、标点和空格必须原样保留，标点跟随词语。下一行译文仅供参考。直接输出加竖线的原句，不要引号、代码块或说明。例如 今日、|雨が|やんだ。"

    static func canOrder(_ text: String) -> Bool {
        (6...500).contains(text.trimmingCharacters(in: .whitespacesAndNewlines).utf16.count) &&
            !text.contains("|") && text.filter { $0.isLetter || $0.isNumber }.count >= 3
    }

    static func order(_ text: String, response: String) -> [String]? {
        guard canOrder(text), response.utf16.count <= text.utf16.count + 7 else { return nil }
        let parts = response.components(separatedBy: "|")
        return validOrder(text, pieces: parts) ? parts : nil
    }

    static func validOrder(_ text: String, pieces: [String]) -> Bool {
        let tokens = pieces.map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
        return (3...8).contains(pieces.count) && pieces.joined() == text &&
            Set(tokens).count == tokens.count && tokens.allSatisfy { $0.contains { $0.isLetter || $0.isNumber } }
    }

    static func commits(progress: Double, cancelled: Bool) -> Bool { !cancelled && progress >= 0.5 }
    static func joinedWidth(_ left: Int, _ right: Int, overlap: Int) -> Int {
        left + right - min(overlap, min(left, right) - 1)
    }
}

enum LearningSessionRules {
    static func allowsAutomatic(consent: Bool, history: Bool, paused: Bool, quiet: Bool, autoQuiz: Bool, quiz: Bool) -> Bool {
        consent && history && !paused && !quiet && (!quiz || autoQuiz)
    }

    static func reconnect(_ old: String, _ target: String, _ live: Bool, _ fingerprintMatch: Bool) -> Bool {
        !old.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !target.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && old != target && !live && fingerprintMatch
    }

    // Older dictionary lookups can carry a lemma's reading alongside an inflected form.
    static func faceReading(_ surface: String, _ lemma: String?, _ reading: String?) -> String? {
        let base = lemma?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard base.isEmpty || base == surface, let value = reading?.trimmingCharacters(in: .whitespacesAndNewlines),
              !value.isEmpty else { return nil }
        return value
    }

    static func sentenceTranslation(_ raw: String?, _ meanings: [String]) -> String? {
        guard let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty,
              !meanings.contains(where: {
                  let gloss = $0.trimmingCharacters(in: .whitespacesAndNewlines)
                  let term = String(gloss.prefix(while: { $0 != "(" && $0 != "（" }))
                  return gloss == value || term.trimmingCharacters(in: .whitespacesAndNewlines) == value
              }) else { return nil }
        return value
    }

    static func firstRatings(_ days: [String]) -> [Int] {
        var used = Set<String>()
        return days.indices.filter { used.insert(days[$0]).inserted }
    }

    // nil means explicitly unrestricted. An unselected book uses "" and fails closed.
    static func admits(_ book: String?, _ origin: String?, _ batch: Bool) -> Bool {
        !batch && (book == nil || (book != "" && book == origin))
    }

    // Inclusive intervals. Old archives without a verified split cover the entire span.
    static func periods(_ raw: [[Int64]]?, _ first: Int64, _ last: Int64, _ sources: Int) -> [[Int64]] {
        guard first > 0, last >= first else { return [] }
        guard let raw, raw.count <= sources, raw.first?.first == first, raw.last?.last == last,
              raw.allSatisfy({ $0.count == 2 && $0[0] <= $0[1] }), unionPeriods(raw) == raw
        else { return [[first, last]] }
        return raw
    }

    static func unionPeriods(_ rows: [[Int64]]) -> [[Int64]] {
        var result: [[Int64]] = []
        for row in rows.sorted(by: { $0[0] < $1[0] }) {
            if let prior = result.last, row[0] <= prior[1] {
                result[result.count - 1][1] = max(prior[1], row[1])
            } else { result.append(row) }
        }
        return result
    }

    // If the archive contains every local source it also proves that the other
    // parts were independent. Otherwise only known sources may grow on overlap.
    static func mergeSources(_ local: [String: Int], _ archive: [String: Int], independent: Bool) -> [String: Int] {
        let includeNew = independent || local.keys.allSatisfy { archive[$0] != nil }
        var result = local
        for (key, count) in archive where includeNew || local[key] != nil {
            result[key] = max(local[key] ?? 0, count)
        }
        return result
    }

    static func restored(_ local: Int, _ incoming: Int, _ already: Int, _ independent: Bool,
                         sameHistory: Bool = false) -> Int {
        if sameHistory { return max(local, incoming) }
        guard independent || already > 0, incoming > already, already >= 0 else { return local }
        let sum = local.addingReportingOverflow(incoming - already)
        return sum.overflow ? local : sum.partialValue
    }

    static func total(_ reviewed: Int, _ due: Int, _ fresh: Int, _ relearning: Int) -> Int {
        reviewed + due + fresh - min(reviewed, due, relearning)
    }
}
