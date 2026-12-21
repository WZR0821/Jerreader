package com.jerreader.shared.translation

import org.json.JSONArray
import org.json.JSONObject

/** The four wire formats a usage count is read from; raw values are the saved settings'. */
enum class AIUsageWire(val raw: String) {
    CHAT_COMPLETIONS("chatCompletions"),
    RESPONSES("responses"),
    ANTHROPIC_MESSAGES("anthropicMessages"),
    GEMINI_NATIVE("geminiNative");

    companion object {
        fun fromRaw(raw: String?): AIUsageWire? = entries.firstOrNull { it.raw == raw }
    }
}

/**
 * Reads what a provider says an answer cost (fixture `normalization`): feed
 * it every event of a stream, or the one body of a whole answer. Each field
 * takes the last value reported, never a sum; a field the provider does not
 * report stays null.
 */
class AIUsageAccumulator(private val wire: AIUsageWire) {
    private var input: Int? = null
    private var cached: Int? = null
    private var output: Int? = null
    private var reasoning: Int? = null
    private var total: Int? = null
    private var tools: Int? = null

    // Anthropic reports the input in three parts, Gemini the output in two.
    private var anthropicInput: Int? = null
    private var anthropicCacheWrite: Int? = null
    private var anthropicCacheRead: Int? = null
    private var geminiCandidates: Int? = null
    private var geminiThoughts: Int? = null

    /** What was reported so far; null when nothing was. */
    val usage: AIUsage?
        get() {
            val result = AIUsage(input, output, cached, reasoning, total, tools)
            return result.takeUnless(AIUsage::isEmpty)
        }

    /** One event of a stream, or a whole body. */
    fun feed(json: JSONObject) {
        when (wire) {
            AIUsageWire.CHAT_COMPLETIONS -> {
                chat(json.opt("usage"))
                // Some services put it in the choice.
                chat(((json.opt("choices") as? JSONArray)?.opt(0) as? JSONObject)?.opt("usage"))
            }

            // `response.completed`, `.incomplete` and `.failed` carry it in `response`; a whole body has it at the top.
            AIUsageWire.RESPONSES -> responses((json.opt("response") as? JSONObject)?.opt("usage") ?: json.opt("usage"))

            // `message_start` carries it in `message`, `message_delta` and a whole body at the top.
            AIUsageWire.ANTHROPIC_MESSAGES ->
                anthropic((json.opt("message") as? JSONObject)?.opt("usage") ?: json.opt("usage"))

            AIUsageWire.GEMINI_NATIVE -> gemini(json.opt("usageMetadata"))
        }
    }

    private fun chat(value: Any?) {
        val fields = value as? JSONObject ?: return
        number(fields, "total_tokens")?.let { total = it }
        number(fields, "prompt_tokens")?.let { input = it }
        number(fields, "completion_tokens")?.let { output = it }
        val cacheRead = number(fields.opt("prompt_tokens_details") as? JSONObject, "cached_tokens")
            ?: number(fields, "prompt_cache_hit_tokens")
        cacheRead?.let { cached = it }
        number(fields.opt("completion_tokens_details") as? JSONObject, "reasoning_tokens")?.let { reasoning = it }
    }

    private fun responses(value: Any?) {
        val fields = value as? JSONObject ?: return
        number(fields, "total_tokens")?.let { total = it }
        number(fields, "input_tokens")?.let { input = it }
        number(fields, "output_tokens")?.let { output = it }
        number(fields.opt("input_tokens_details") as? JSONObject, "cached_tokens")?.let { cached = it }
        number(fields.opt("output_tokens_details") as? JSONObject, "reasoning_tokens")?.let { reasoning = it }
    }

    private fun anthropic(value: Any?) {
        val fields = value as? JSONObject ?: return
        number(fields, "input_tokens")?.let { anthropicInput = it }
        number(fields, "cache_creation_input_tokens")?.let { anthropicCacheWrite = it }
        number(fields, "cache_read_input_tokens")?.let { anthropicCacheRead = it }
        number(fields, "output_tokens")?.let { output = it }
        val parts = listOfNotNull(anthropicInput, anthropicCacheWrite, anthropicCacheRead)
        if (parts.isNotEmpty()) input = parts.sumOf { it.toLong() }.takeIf { it <= Int.MAX_VALUE }?.toInt()
        anthropicCacheRead?.let { cached = it }
    }

    private fun gemini(value: Any?) {
        val fields = value as? JSONObject ?: return
        number(fields, "totalTokenCount")?.let { total = it }
        number(fields, "toolUsePromptTokenCount")?.let { tools = it }
        number(fields, "promptTokenCount")?.let { input = it }
        number(fields, "cachedContentTokenCount")?.let { cached = it }
        number(fields, "candidatesTokenCount")?.let { geminiCandidates = it }
        number(fields, "thoughtsTokenCount")?.let { geminiThoughts = it }
        if (geminiCandidates != null || geminiThoughts != null) {
            output = ((geminiCandidates ?: 0).toLong() + (geminiThoughts ?: 0))
                .takeIf { it <= Int.MAX_VALUE }?.toInt()
        }
        geminiThoughts?.let { reasoning = it }
    }

    private fun number(fields: JSONObject?, name: String): Int? =
        (fields?.opt(name) as? Number)?.toDouble()
            ?.takeIf { it >= 0 && it <= Int.MAX_VALUE && it % 1.0 == 0.0 }?.toInt()

    companion object {
        /** The usage of one whole (not streamed) answer; null when it names none. */
        fun ofBody(wire: AIUsageWire, body: JSONObject): AIUsage? =
            AIUsageAccumulator(wire).apply { feed(body) }.usage

        /** [ofBody] for a body that is still text; null when it is not JSON. */
        fun ofBody(wire: AIUsageWire, body: String): AIUsage? {
            val json = try {
                JSONObject(body)
            } catch (_: Exception) {
                return null
            }
            return ofBody(wire, json)
        }
    }
}

/** Reads DeepSeek's `/user/balance` answer into the shared rules. */
object DeepSeekBalanceParser {
    /** Null when the body is not a balance answer or lists no currency. */
    fun parse(body: String): DeepSeekBalance? {
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            return null
        }
        val infos = json.opt("balance_infos") as? JSONArray ?: return null
        val entries = (0 until infos.length()).mapNotNull { index ->
            val info = infos.opt(index) as? JSONObject ?: return@mapNotNull null
            val currency = info.opt("currency") as? String ?: return@mapNotNull null
            DeepSeekBalanceEntry(
                currency = currency,
                total = amount(info.opt("total_balance")),
                granted = amount(info.opt("granted_balance")),
                toppedUp = amount(info.opt("topped_up_balance"))
            )
        }
        return DeepSeekBalanceRules.summarize(json.optBoolean("is_available", true), entries)
    }

    /** Amounts stay decimal strings; a number is written as it was read. */
    private fun amount(value: Any?): String = when (value) {
        is String -> value
        is Number -> value.toString()
        else -> "0"
    }
}
