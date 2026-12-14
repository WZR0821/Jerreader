import Foundation

/// Splits what someone typed into a tag field (single book or 批量整理) into tags.
/// The separators are the same on both platforms: ASCII comma, full-width comma
/// (，) and the enumeration comma (、), plus a line break. Blank pieces are dropped
/// and the rest are trimmed; duplicates are removed later by `BookRecord.normalizedTags`.
enum BookTagInput {
    static let separators = CharacterSet(charactersIn: ",，、\n")

    static func pieces(from text: String) -> [String] {
        text.components(separatedBy: separators)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }
}
