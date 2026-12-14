import Foundation

protocol LexicalLookupService: Sendable {
    func lookup(
        word: String,
        sentenceContext: String?,
        language: LanguageCode
    ) async throws -> WordExplanation

    /// The local dictionaries' answer alone: nil when they have no entry. It
    /// never touches the network (the 2.10.0 word window shows only this).
    /// The default asks `lookup`, which is right for a service that is local
    /// already (a stub, a mock); a service that falls back online overrides it.
    func localLookup(
        word: String,
        sentenceContext: String?,
        language: LanguageCode
    ) async -> WordExplanation?
}

extension LexicalLookupService {
    func localLookup(
        word: String,
        sentenceContext: String?,
        language: LanguageCode
    ) async -> WordExplanation? {
        try? await lookup(word: word, sentenceContext: sentenceContext, language: language)
    }
}

