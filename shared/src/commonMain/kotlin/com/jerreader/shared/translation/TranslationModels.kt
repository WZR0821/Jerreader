package com.jerreader.shared.translation

import com.jerreader.shared.domain.LanguageCode

data class TranslationRequest(
    val text: String,
    val sourceLanguage: LanguageCode?,
    val targetLanguage: LanguageCode = LanguageCode.CHINESE_SIMPLIFIED,
    /**
     * The text around [text] in the book (2.1.0), see [ReaderTranslationContext].
     * AI models get it to understand the sentence and are told not to translate it.
     */
    val context: String? = null,
    /** When true (manual retry), bypasses the local translation cache and overwrites it. */
    val ignoreCache: Boolean = false
)

data class TranslationResult(
    val translatedText: String,
    val sourceLanguage: LanguageCode,
    val targetLanguage: LanguageCode,
    val providerIdentifier: String,
    val isFromCache: Boolean = false,
    /** Who answered, for the source badge; null when unknown. */
    val answerSource: AIAnswerSource? = null,
    /** The tokens the answer took, when the provider said (2.1.0). */
    val usage: AIUsage? = null,
    /**
     * The fallback service that answered after the configured one failed
     * (2.1.0), or null when the configured service answered. The cache keeps
     * such an answer under the fallback's namespace, as iOS keeps it under
     * the fallback provider's identity.
     */
    val fallbackProvider: TranslationProviderMode? = null
)

/**
 * The source badge of an answer (2.1.0) and what its 「发送给模型的内容」 sheet
 * shows. [isAIModel] is false for the system translator, which never gets
 * 「含上下文」.
 */
data class AIAnswerSource(
    val modelName: String,
    val isAIModel: Boolean,
    /** The context that went with the request, when one did. */
    val sentContext: String? = null
) {
    val usedContext: Boolean get() = isAIModel && !sentContext.isNullOrBlank()

    val badge: String
        get() = if (isAIModel) AIReadingActionPolicy.badge(modelName, usedContext) else modelName.trim()
}

sealed class TranslationFailure(message: String) : Exception(message) {
    data object EmptyInput : TranslationFailure("请选择需要翻译的文本。")
    data object TextTooLong : TranslationFailure("选中文本超过 2,000 个字符。")
    data object UnsupportedLanguage : TranslationFailure("暂不支持该语言方向。")
    data object ConfigurationMissing : TranslationFailure("请先在“设置 → 翻译与 AI”中配置翻译服务。")
    data object InvalidConfiguration : TranslationFailure("翻译服务配置无效，请检查 HTTPS 地址、模型和密钥。")
    data object AIModelNotReady : TranslationFailure("AI 大模型还没设置好，请先到「设置 → AI 大模型」填写 API Key 并选择模型。")
    data class ProviderRejected(val detail: String) : TranslationFailure(detail)
    data class LocalModelsMissing(val languages: String) : TranslationFailure("尚未下载${languages}语言包。请前往“设置 → 翻译与 AI → 离线资源”准备；基础查词无需下载。")
    data object ServiceUnavailable : TranslationFailure("翻译服务暂时不可用。")
}

enum class QuickTranslationUnit {
    SENTENCE,
    PARAGRAPH
}

enum class TranslationSourceChoice(val language: LanguageCode?) {
    AUTOMATIC(null),
    JAPANESE(LanguageCode.JAPANESE),
    ENGLISH(LanguageCode.ENGLISH),
    CHINESE_SIMPLIFIED(LanguageCode.CHINESE_SIMPLIFIED)
}

enum class TranslationProviderMode {
    ON_DEVICE,
    DIRECT_API,
    BACKEND_PROXY
}

enum class TranslationFallbackMode {
    NONE,
    ON_DEVICE,
    DIRECT_API,
    BACKEND_PROXY;

    val providerMode: TranslationProviderMode?
        get() = when (this) {
            NONE -> null
            ON_DEVICE -> TranslationProviderMode.ON_DEVICE
            DIRECT_API -> TranslationProviderMode.DIRECT_API
            BACKEND_PROXY -> TranslationProviderMode.BACKEND_PROXY
        }
}

enum class TranslationDisplayMode {
    NEAR_SELECTION,
    TOP_BANNER
}

data class TranslationPreferences(
    // iOS ships Apple Translation as the key-free default. On Android the
    // equivalent no-key path is the on-device model, so quick translation works
    // before the user configures any AI provider.
    val providerMode: TranslationProviderMode = TranslationProviderMode.ON_DEVICE,
    // The AI 大模型 providers, their models and keys live in the Android
    // settings store, which also writes them to backups.
    val backendEndpoint: String = "",
    val backendModel: String = "",
    val sourceChoice: TranslationSourceChoice = TranslationSourceChoice.AUTOMATIC,
    val targetLanguage: LanguageCode = LanguageCode.CHINESE_SIMPLIFIED,
    val quickTranslationEnabled: Boolean = true,
    val quickTranslationUnit: QuickTranslationUnit = QuickTranslationUnit.SENTENCE,
    val disablesTapPageTurnsDuringQuickTranslation: Boolean = true,
    val displayMode: TranslationDisplayMode = TranslationDisplayMode.NEAR_SELECTION,
    val translationHapticsEnabled: Boolean = true,
    val automaticRetryEnabled: Boolean = true,
    val fallbackMode: TranslationFallbackMode = TranslationFallbackMode.NONE,
    val translationPromptTemplate: String = DEFAULT_TRANSLATION_PROMPT,
    val grammarAnalysisPromptTemplate: String = DEFAULT_GRAMMAR_PROMPT,
    val backendAccessTokenPresent: Boolean = false
) {
    companion object {
        const val DEFAULT_TRANSLATION_PROMPT =
            "你是一名专业文学翻译。请把选中的 {source_language} 原文准确、自然地翻译成 {target_language}。保留语气、段落与专有名词，只输出译文，不要添加标题、解释、引号或备选版本。上下文只用于消歧，不要额外翻译上下文。"
        const val DEFAULT_GRAMMAR_PROMPT =
            "你是一名精确的语言教师，但回答必须简洁。请用 {response_language} 解释选中的 {source_language} 内容，上下文只用于消歧。句子按以下格式回答：句意；句子主干；关键语法。日语优先助词、活用和省略；英语优先从句、时态、语态和修饰。只解释最影响理解的 1–3 点，不写文学评论，通常控制在 220 个中文字以内。"
    }
}

fun TranslationPreferences.renderedPrompt(source: LanguageCode?): String =
    translationPromptTemplate
        .ifBlank { TranslationPreferences.DEFAULT_TRANSLATION_PROMPT }
        .replace("{source_language}", source?.displayName() ?: "自动识别的语言")
        .replace("{target_language}", targetLanguage.displayName())
        .replace("{response_language}", targetLanguage.displayName())

fun TranslationPreferences.renderedGrammarPrompt(source: LanguageCode?): String =
    grammarAnalysisPromptTemplate
        .ifBlank { TranslationPreferences.DEFAULT_GRAMMAR_PROMPT }
        .replace("{source_language}", source?.displayName() ?: "自动识别的语言")
        .replace("{target_language}", targetLanguage.displayName())
        .replace("{response_language}", LanguageCode.CHINESE_SIMPLIFIED.displayName())

fun LanguageCode.displayName(): String = when (this) {
    LanguageCode.JAPANESE -> "日语"
    LanguageCode.ENGLISH -> "英语"
    LanguageCode.CHINESE_SIMPLIFIED -> "简体中文"
}
