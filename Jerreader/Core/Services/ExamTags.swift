import Foundation

// 2.10.0 (R3 batch 2): English levels from ECDICT's exam tag column, the Swift side of Android's
// shared/lexical/ExamTags.kt (notes/R3-schema.md section 2, `level` for English).

/// A word's level is the easiest exam that lists it: `CET4`, `CET6`, `考研`, `IELTS`, `TOEFL`, `GRE`.
/// 中考 and 高考 are not levels.
enum ExamTags {
    /// ECDICT tag text -> level label, easiest first.
    private static let ladder: [(tag: String, label: String)] = [
        ("四级", "CET4"), ("六级", "CET6"), ("考研", "考研"), ("雅思", "IELTS"), ("托福", "TOEFL"), ("GRE", "GRE"),
    ]

    /// The tags of a stored `tags` cell (space, tab or comma separated).
    static func split(_ cell: String?) -> [String] {
        (cell ?? "").components(separatedBy: CharacterSet(charactersIn: " \t,"))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
    }

    /// The level label of `tags`, or nil when no listed exam has the word.
    static func level(_ tags: [String]) -> String? { ladder.first { tags.contains($0.tag) }?.label }

    /// The labels of every listed exam, for showing next to a word.
    static func labels(_ tags: [String]) -> [String] { ladder.filter { tags.contains($0.tag) }.map(\.label) }
}
