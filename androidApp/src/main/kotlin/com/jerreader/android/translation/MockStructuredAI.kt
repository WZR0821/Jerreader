package com.jerreader.android.translation

import com.jerreader.shared.ai.StructuredCall
import com.jerreader.shared.ai.StructuredFormat
import com.jerreader.shared.ai.StructuredRequest
import com.jerreader.shared.ai.StructuredTransport
import com.jerreader.shared.ai.StructuredTransportResult
import org.json.JSONArray
import org.json.JSONObject

/**
 * 结构化调用的 Mock (2.10.0 R3 第二批): the learning tasks' tests (and the device tests that must not reach the network)
 * run on it. Every request goes through the real [StructuredCall] flow (extract, strict JSON, validator, one format retry),
 * the answer text comes from [answer] (null = the request failed). [requests] keeps what was sent, for the token and
 * request-count assertions.
 */
class MockStructuredAI(private val answer: (StructuredRequest) -> String?) : StructuredAIPort {
    val requests = mutableListOf<StructuredRequest>()
    var stopped: StructuredStop? = null
    var failure: Throwable? = null

    override suspend fun <T> run(request: StructuredAIRequest<T>): StructuredAIResponse<T> {
        stopped?.let { return StructuredAIResponse(null, it, limitNotice = false, failure = failure) }
        val transport = StructuredTransport { sent ->
            requests += sent
            val text = answer(sent)
            if (text == null) StructuredTransportResult.Failure("mock") else StructuredTransportResult.Response(200, completion(text))
        }
        val result = StructuredCall.run(
            transport,
            StructuredRequest(StructuredFormat.ChatCompletions, "mock", request.system, request.user, request.jsonMode, request.maxOutputTokens),
            request.validator, allowFormatRetry = request.model != StructuredModelChoice.Learning
        )
        return StructuredAIResponse(result, null, limitNotice = false, failure = failure)
    }

    /** The plain-text asks (点词对照), in order; [answer] sees them as a one-turn request, null = failed. */
    val textRequests = mutableListOf<StructuredRequest>()

    override suspend fun runText(
        feature: com.jerreader.shared.translation.AIFeature,
        system: String,
        user: String,
        maxOutputTokens: Int,
        trigger: com.jerreader.shared.ai.AITrigger,
        model: StructuredModelChoice,
        temperature: Double?
    ): String? {
        if (stopped != null) return null
        val sent = StructuredRequest(StructuredFormat.ChatCompletions, "mock", system, user, false, maxOutputTokens, temperature)
        textRequests += sent
        return answer(sent)
    }

    private fun completion(text: String): String = JSONObject().put(
        "choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", text)))
    ).toString()
}
