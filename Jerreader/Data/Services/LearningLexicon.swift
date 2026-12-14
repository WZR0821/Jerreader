import Foundation

// 2.10.0 (R3 batch 2): what the built-in dictionaries say about a word the
// 整理 task found: whether it is there (词典确认) and its list level. Japanese
// levels come from `jlpt_levels.tsv` (bundled; the same file as shared/data and
// Android's asset) by JMdict entry id; English levels from ECDICT's exam tags.

extension JlptLevelTable {
    /// The bundled list, read once; empty when the file is missing (levels are then left out).
    static let bundled: JlptLevelTable = {
        guard let url = Bundle.main.url(forResource: resourceName, withExtension: resourceExtension),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return JlptLevelTable() }
        return JlptLevelTable.parse(text)
    }()
}

/// What the built-in dictionary says about a word: whether it is there and its list level.
struct WordDictionaryInfo: Equatable, Sendable {
    var confirmed: Bool
    var level: String?
}

protocol LearningLexicon: Sendable {
    func wordInfo(language: String, canonical: String) async -> WordDictionaryInfo
}

/// The bundled JMdict (JLPT by entry id) and ECDICT (exam tags); other languages are not confirmed.
struct BundledLearningLexicon: LearningLexicon {
    var store: BundledDictionaryStore = .shared
    var jlpt: JlptLevelTable = .bundled

    func wordInfo(language: String, canonical: String) async -> WordDictionaryInfo {
        switch language {
        case LanguageCode.japanese.rawValue:
            guard let entry = await store.japanese(canonical) else { return WordDictionaryInfo(confirmed: false, level: nil) }
            return WordDictionaryInfo(confirmed: true, level: jlpt.level(entryID: entry.entryID))
        case LanguageCode.english.rawValue:
            guard let entry = await store.english(canonical) else { return WordDictionaryInfo(confirmed: false, level: nil) }
            return WordDictionaryInfo(confirmed: true, level: ExamTags.level(entry.examTags))
        default:
            return WordDictionaryInfo(confirmed: false, level: nil)
        }
    }
}
