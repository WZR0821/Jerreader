import Foundation
import SwiftData

/// 翻译页译文下面的「加入生词本」和「保存到语法知识库」存什么（3.0.0，同安卓）。
@MainActor
enum StandaloneResultActions {
    /// 词典或以前已经记过的词只加星：不另计一次查词，也不拿这次的译文盖掉原来的释义。
    /// 没记过的用这次的原文和译文记一条。
    static func addToVocabulary(
        _ result: TranslationResult,
        looked record: WordLookupRecord?,
        in modelContext: ModelContext
    ) throws {
        if let record {
            try WordLookupStore.setFavorite(true, for: record, in: modelContext)
            return
        }
        let explanation = WordExplanation(
            surfaceForm: result.sourceText, lemma: nil, reading: nil,
            language: result.sourceLanguage, partOfSpeech: nil,
            definitions: [result.translatedText],
            usageNote: "释义来自本次译文。", sentenceContext: nil
        )
        let key = WordLookupRecord.makeLookupKey(for: explanation)
        if try WordLookupStore.setFavorite(true, forKey: key, in: modelContext) { return }
        let saved = try WordLookupStore.record(explanation, in: modelContext)
        try WordLookupStore.setFavorite(true, for: saved, in: modelContext)
    }

    static func grammarNoteDraft(for result: TranslationResult, explanation: String) -> GrammarNoteDraft {
        GrammarNoteDraft(title: String(result.sourceText.prefix(40)), sentence: result.sourceText,
            explanation: explanation, language: result.sourceLanguage.rawValue)
    }
}

extension TranslationSettingsStore {
    /// 阅读器以外（查词、翻译页）讲解找谁回答：服务选了 AI 代理就用代理，
    /// 否则用 AI 大模型或已登录的套餐（2.1.0 §7），再不行用代理；都没有就是 nil。
    var explanationService: (service: any ContextExplanationService, identifier: String, version: String)? {
#if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        if arguments.contains("--jerreader-offline-result-actions") {
            guard arguments.contains("--jerreader-sample-analysis") else { return nil }
            return (MockTranslationService(), "offline-sample", "1")
        }
#endif
        if provider != .backendProxy || backendConfiguration == nil,
           let configuration = aiFeatureConfiguration
        {
            let service = DirectAITranslationService(configuration: configuration)
            return (service, service.providerIdentifier, service.providerVersion)
        }
        guard let configuration = backendConfiguration else { return nil }
        return (
            BackendTranslationService(configuration: configuration),
            BackendTranslationService.providerIdentifier,
            BackendTranslationService.providerVersion(for: configuration)
        )
    }
}
