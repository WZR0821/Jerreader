package com.jerreader.android.translation

import com.jerreader.shared.translation.AIChatMessage
import com.jerreader.shared.translation.AIChatRole
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.9.0 AI 用量: which streamed requests ask for usage (shared/parity/ai_usage.json `streamOptions`). */
class DirectAIRequestsUsageTest {
    private val messages = listOf(AIChatMessage(AIChatRole.SYSTEM, "Translate."), AIChatMessage(AIChatRole.USER, "こんにちは"))

    private fun direct(kind: AIProviderKind, style: AIAPIStyle) = DirectAIConfiguration(
        kind = kind,
        displayName = kind.title,
        endpoint = "https://example.test/v1/chat/completions",
        model = "model-test",
        apiKey = "test-key",
        style = style,
        reasoning = null
    )

    private fun body(kind: AIProviderKind, style: AIAPIStyle, stream: Boolean) =
        JSONObject(DirectAIRequests.prepared(direct(kind, style), messages, quick = true, stream = stream).body)

    @Test fun theListedProvidersAskForUsageInAChatStream() {
        listOf(
            AIProviderKind.OPENAI, AIProviderKind.DEEPSEEK, AIProviderKind.QWEN,
            AIProviderKind.DOUBAO, AIProviderKind.KIMI, AIProviderKind.GEMINI
        ).forEach { kind ->
            val options = body(kind, AIAPIStyle.CHAT_COMPLETIONS, stream = true).optJSONObject("stream_options")
            assertTrue(kind.raw, options != null && options.getBoolean("include_usage"))
        }
    }

    @Test fun theOthersAreLeftAlone() {
        listOf(AIProviderKind.ZHIPU, AIProviderKind.MINIMAX, AIProviderKind.OPENAI_COMPATIBLE).forEach { kind ->
            assertFalse(kind.raw, body(kind, AIAPIStyle.CHAT_COMPLETIONS, stream = true).has("stream_options"))
        }
        // A whole answer already has its usage; only a chat stream is asked.
        assertFalse(body(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS, stream = false).has("stream_options"))
        assertFalse(body(AIProviderKind.OPENAI, AIAPIStyle.RESPONSES, stream = true).has("stream_options"))
        assertFalse(body(AIProviderKind.ANTHROPIC, AIAPIStyle.ANTHROPIC_MESSAGES, stream = true).has("stream_options"))
    }

    @Test fun theTextSentIsKeptForTheEstimate() {
        val prepared = DirectAIRequests.prepared(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS), messages, true, true)
        assertEquals("Translate.こんにちは", prepared.inputText)
    }
}
