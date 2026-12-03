import Foundation

/// Word lookup, local layers first (2.2.3):
/// English: bundled ECDICT common words → the downloaded full ECDICT → online.
/// Japanese: bundled JMdict → the Wiktionary lexicon → online.
struct OfflineFirstLexicalLookupService: LexicalLookupService {
    var fallback: any LexicalLookupService = WiktionaryLexicalLookupService()
    var bundled: BundledDictionaryStore = .shared
    func lookup(word: String, sentenceContext: String?, language: LanguageCode) async throws -> WordExplanation {
        try Task.checkCancellation()
        if let explanation = await Self.bundledExplanation(word: word, sentenceContext: sentenceContext,
                                                           language: language, store: bundled) {
            try Task.checkCancellation()
            return explanation
        }
        try Task.checkCancellation()
        if language == .japanese, let entry = JapaneseChineseLexicon.shared.japanese(word,
            candidates: WiktionaryLexicalLookupService.lookupCandidates(for: word, language: language)) {
            return WordExplanation(surfaceForm: word, lemma: entry.term, reading: entry.reading,
                language: language, partOfSpeech: entry.partOfSpeech, definitions: [entry.definition],
                inflectionNote: JapaneseChineseLexicon.shared.inflectionNote(word, entry: entry),
                usageNote: entry.attribution + " · 离线释义", sentenceContext: sentenceContext)
        }
        if language == .english {
            let candidates = WiktionaryLexicalLookupService.lookupCandidates(for: word, language: language)
            let entry = await OfflineDictionaryPackageStore.shared.lookup(candidates: candidates)
            try Task.checkCancellation()
            if let entry {
                return WordExplanation(surfaceForm: word, lemma: entry.term, reading: entry.reading,
                    language: language, partOfSpeech: entry.partOfSpeech,
                    definitions: entry.definition.components(separatedBy: .newlines).filter { !$0.isEmpty },
                    usageNote: "离线词库：ECDICT · MIT", sentenceContext: sentenceContext)
            }
        }
        try Task.checkCancellation()
        return try await fallback.lookup(word: word, sentenceContext: sentenceContext, language: language)
    }

    /// The bundled dictionaries' answer alone, or nil when they have no
    /// entry (or the file is missing). Never touches the network.
    static func bundledExplanation(
        word: String,
        sentenceContext: String?,
        language: LanguageCode,
        store: BundledDictionaryStore = .shared
    ) async -> WordExplanation? {
        let entry: BundledDictionaryEntry?
        switch language {
        case .english:
            entry = await store.english(word)
        case .japanese:
            let term = WiktionaryLexicalLookupService.normalizedLookupTerm(word)
            let candidates = WiktionaryLexicalLookupService.lookupCandidates(for: term, language: .japanese)
            entry = await store.japanese(term, candidates: candidates)
        case .simplifiedChinese:
            entry = nil
        }
        guard let entry, !entry.definitions.isEmpty else { return nil }
        return WordExplanation(surfaceForm: word, lemma: entry.lemma, reading: entry.reading,
            language: language, partOfSpeech: entry.partOfSpeech, definitions: entry.definitions,
            inflectionNote: entry.inflectionNote, usageNote: entry.usageNote, sentenceContext: sentenceContext)
    }
}
