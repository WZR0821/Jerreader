package com.jerreader.shared.ui

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.TranslationResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 2.8.0: what the card is about is the head of 更多, a row a part in full,
 * and one TalkBack node over the grabber reads the same parts.
 */
class TranslationCardCaptionTests {

    private fun result(model: String? = "Mock") = TranslationResult(
        translatedText = "她回家了。",
        sourceLanguage = LanguageCode.JAPANESE,
        targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
        providerIdentifier = "mock",
        answerSource = model?.let { AIAnswerSource(it, isAIModel = true) }
    )

    private fun parts(
        state: TranslationCardState,
        directionOverride: String? = null,
        lookupHint: String? = null,
        typed: Boolean = false,
        requestSource: LanguageCode? = null,
        requestTarget: LanguageCode? = null
    ) = cardCaptionParts(state, requestSource, requestTarget, directionOverride, lookupHint, typed)

    @Test
    fun aFinishedTranslationNamesTheDirectionTheModelAndTheCount() {
        val shown = parts(TranslationCardState.Success("彼女は帰った。", result()), lookupHint = "第 3 次查 · 上次 昨天")
        assertEquals(listOf("日语 → 简体中文", "来源：Mock", "第 3 次查"), shown.map { it.text })
        assertEquals(listOf("日语译为简体中文", "来源：Mock", "第 3 次查"), shown.map { it.spoken })
        assertEquals("日语译为简体中文，来源：Mock，第 3 次查", captionSpoken(shown))
    }

    @Test
    fun theModelWaitsForTheWholeTranslation() {
        val streaming = parts(TranslationCardState.Success("彼女は帰った。", result(), isStreaming = true))
        assertEquals(listOf("日语 → 简体中文"), streaming.map { it.text })
        val unnamed = parts(TranslationCardState.Success("彼女は帰った。", result(model = " ")))
        assertEquals(listOf("日语 → 简体中文"), unnamed.map { it.text })
    }

    @Test
    fun loadingNamesTheRequestsDirectionAndAFailureSaysItIsNotDone() {
        val loading = TranslationCardState.Loading("hello")
        assertTrue(parts(loading).isEmpty(), "no direction is known yet")
        assertEquals(
            listOf("自动识别 → 简体中文"),
            parts(loading, requestTarget = LanguageCode.CHINESE_SIMPLIFIED).map { it.text }
        )
        assertEquals(
            "自动识别语言，译为简体中文",
            parts(loading, requestTarget = LanguageCode.CHINESE_SIMPLIFIED).single().spoken
        )
        assertEquals(
            listOf("日语 → 简体中文"),
            parts(loading, requestSource = LanguageCode.JAPANESE, requestTarget = LanguageCode.CHINESE_SIMPLIFIED).map { it.text }
        )
        assertEquals(listOf("翻译未完成"), parts(TranslationCardState.Failure("hello", "没有网络")).map { it.text })
    }

    @Test
    fun aSoundEffectSaysSoundEffectAndDictionaryAndNamesNoTranslator() {
        val shown = parts(TranslationCardState.Success("ドン", result()), directionOverride = "拟声词 · 词典", lookupHint = "第 2 次查")
        assertEquals(listOf("拟声词", "词典"), shown.map { it.text })
    }

    @Test
    fun aTypedEntryIsOnlyThatUntilSomethingIsTranslated() {
        val shown = parts(TranslationCardState.Loading(""), typed = true, lookupHint = "第 2 次查")
        assertEquals(listOf("输入原文"), shown.map { it.text })
        assertEquals("输入原文", captionSpoken(shown))
    }

    @Test
    fun aHintWithNoCountAddsNoRow() {
        assertEquals(
            listOf("日语 → 简体中文", "来源：Mock"),
            parts(TranslationCardState.Success("a", result()), lookupHint = "  ").map { it.text }
        )
        assertTrue(captionSpoken(emptyList()).isEmpty())
    }
}
