// Host-test stand-in for `AIUsageRecorder` (Jerreader/Data/Services/AIUsageStore.swift): the real one writes to
// SwiftData, which the host target (macOS 13) does not have. Used only by the `photo-scan-cloud` suite.
final class AIUsageRecorder: AIUsageRecording, @unchecked Sendable {
    static let shared = AIUsageRecorder()
    func record(_ record: AIUsageRecord) {}
}

/// Stand-in for `TranslationCacheStore` (Data/Services/TranslationCacheStore.swift, SwiftData): only the two
/// statics `BackendTranslationService` calls, which this suite never reaches.
enum TranslationCacheStore {
    static func normalizedText(_ text: String) -> String { text }
    static func cacheKey(
        text: String, contextText: String? = nil, sourceLanguage: LanguageCode, targetLanguage: LanguageCode,
        providerIdentifier: String = "", providerVersion: String = ""
    ) -> String { text }
}
