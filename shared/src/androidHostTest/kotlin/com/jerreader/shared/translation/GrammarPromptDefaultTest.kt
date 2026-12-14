package com.jerreader.shared.translation

import com.jerreader.shared.domain.LanguageCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** R6-RM-3: the 讲解 default prompt is the same text as iOS `AIPromptTemplateDefaults.grammarAnalysis`, newlines included. */
class GrammarPromptDefaultTest {
    private val iosText =
            "你是一名精确的语言教师，但回答必须简洁。请用 {response_language} 解释选中的 {source_language} 内容，上下文只用于消歧。\n" +
            "\n" +
            "句子按以下格式回答：\n" +
            "句意：用一句话说明。\n" +
            "句子主干：只列核心结构。\n" +
            "关键语法：只解释最影响理解的 1–3 点。\n" +
            "\n" +
            "日语优先助词、活用和省略；英语优先从句、时态、语态和修饰。不影响理解的知识不展开。若只选中单词或短语，仅给出原形、词性、语境义和必要的活用。不重复原文，不写文学评论；通常控制在 220 个中文字以内，复杂句最多 350 字。"

    @Test fun theDefaultIsTheIosTextByteForByte() {
        assertEquals(iosText, TranslationPreferences.DEFAULT_GRAMMAR_PROMPT)
        assertEquals(iosText, TranslationPreferences().grammarAnalysisPromptTemplate)
        assertTrue(TranslationPreferences.DEFAULT_GRAMMAR_PROMPT.contains("{response_language}"))
    }

    @Test fun theOldDefaultIsKeptOnlyToRecogniseAStoredCopy() {
        assertNotEquals(TranslationPreferences.DEFAULT_GRAMMAR_PROMPT, TranslationPreferences.LEGACY_GRAMMAR_PROMPT)
        assertTrue(TranslationPreferences.LEGACY_GRAMMAR_PROMPT.contains("220 个中文字以内"))
    }

    @Test fun theRenderedPromptFillsTheSamePlaceholders() {
        val text = TranslationPreferences().renderedGrammarPrompt(LanguageCode.JAPANESE)
        assertTrue(!text.contains("{response_language}") && !text.contains("{source_language}"))
        assertTrue(text.contains("\n句意：用一句话说明。\n"))
    }
}
