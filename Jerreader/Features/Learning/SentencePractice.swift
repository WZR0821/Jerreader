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
