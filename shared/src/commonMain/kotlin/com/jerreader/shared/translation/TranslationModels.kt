package com.jerreader.shared.translation

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.library.ReaderTapArbitration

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
    val ignoreCache: Boolean = false,
    /**
     * Where the sentence was read (2.10.0 读过的句子): set by the reader that asks (book, PDF, comic); null for a
     * translation that is not reading (the translate page, a settings test), which is never recorded. It takes
     * no part in the cache key.
     */
    val reading: ReadingOrigin? = null
)

/**
 * The place a translated sentence came from, for the 读过的句子 record (notes/R3-schema.md 第 1 节).
 * [sourceKind] is `book` (also PDF) or `comic`; [origin] is `card` (a translation card) or `page` (a block of 整页翻译).
 */
data class ReadingOrigin(
    val bookId: String?,
    val bookTitle: String?,
    val sourceKind: String = SOURCE_KIND_BOOK,
    val origin: String = ORIGIN_CARD,
    val locatorJson: String? = null,
    val pageIndex: Int? = null,
    /** `{"x":..,"y":..,"w":..,"h":..}` (0-1, top-left origin) of a comic bubble. */
    val regionJson: String? = null,
    val cropFileName: String? = null
) {
    companion object {
        const val SOURCE_KIND_BOOK = "book"
        const val SOURCE_KIND_COMIC = "comic"
        const val ORIGIN_CARD = "card"
        const val ORIGIN_PAGE = "page"
        const val ORIGIN_BACKFILL = "backfill"
    }
}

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

enum class ReaderEdgeMode(val title: String) {
    OFF("关"), BLANK("仅空白处"), FULL("整侧");

    fun contains(x: Double, width: Double, comic: Boolean = false): Boolean {
        val distance = minOf(x, width - x)
        if (distance <= ReaderTapArbitration.SYSTEM_EDGE || this == OFF) return false
        val max = if (this == BLANK) (width * 0.12).coerceIn(36.0, 56.0) else
            ReaderTapArbitration.edgeWidth(if (comic) ReaderTapArbitration.Surface.COMIC else ReaderTapArbitration.Surface.BOOK, width)
        return distance <= max
    }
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
    val backendAccessTokenPresent: Boolean = false,
    /**
     * 窗口不透明度 (2.10.0): null until the slider is moved, then the default of the
     * material the window is drawn on (see [com.jerreader.shared.library.ReaderWindowSettings.resolvedOpacity]).
     */
    val windowOpacity: Double? = null,
    /** 窗口打开时点别处 (2.10.0): 只关闭 by default. */
    val windowOutsideTap: ReaderTapArbitration.OutsideTapSetting = ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY,
    val readerEdgeMode: ReaderEdgeMode = ReaderEdgeMode.BLANK
) {
    companion object {
        const val DEFAULT_TRANSLATION_PROMPT =
            "你是一名专业文学翻译。请把选中的 {source_language} 原文准确、自然地翻译成 {target_language}。保留语气、段落与专有名词，只输出译文，不要添加标题、解释、引号或备选版本。上下文只用于消歧，不要额外翻译上下文。"
        const val DEFAULT_GRAMMAR_PROMPT =
            "你是一名精确的语言教师，但回答必须简洁。请用 {response_language} 解释选中的 {source_language} 内容，上下文只用于消歧。\n" +
            "\n" +
            "句子按以下格式回答：\n" +
            "句意：用一句话说明。\n" +
            "句子主干：只列核心结构。\n" +
            "关键语法：只解释最影响理解的 1–3 点。\n" +
            "\n" +
            "日语优先助词、活用和省略；英语优先从句、时态、语态和修饰。不影响理解的知识不展开。若只选中单词或短语，仅给出原形、词性、语境义和必要的活用。不重复原文，不写文学评论；通常控制在 220 个中文字以内，复杂句最多 350 字。"
        /** The default before 2.10.0 (R6-RM-3); a stored copy of it counts as "not customised" and follows the new default. */
        const val LEGACY_GRAMMAR_PROMPT =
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
