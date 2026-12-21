package com.jerreader.android.translation

import com.jerreader.android.usage.AIUsageMeter
import com.jerreader.android.usage.AIUsageTarget
import com.jerreader.shared.ai.StructuredFormat
import com.jerreader.shared.ai.StructuredText
import com.jerreader.shared.ai.StructuredTransportResult
import com.jerreader.shared.ai.StrictJson
import com.jerreader.shared.translation.AIUsage
import com.jerreader.shared.translation.AIUsageAccumulator
import com.jerreader.shared.translation.AIUsageWire
import com.jerreader.shared.translation.ProviderFailureDetails
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationInputPolicy
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** A checked, complete answer and what it cost, when the provider said. */
internal data class ModelAnswer(val text: String, val usage: AIUsage? = null)

/** The AI 代理 gets the requests iOS sends; see [AIProxyProtocol]. */
internal val TranslationServiceConfiguration.isProxy: Boolean
    get() = preferences.providerMode == com.jerreader.shared.translation.TranslationProviderMode.BACKEND_PROXY

/** The usage wire format of a request style; the raw values are the same. */
internal val AIAPIStyle.usageWire: AIUsageWire
    get() = AIUsageWire.fromRaw(raw) ?: AIUsageWire.CHAT_COMPLETIONS

/** The provider entry a request is counted under. */
internal fun usageTarget(direct: DirectAIConfiguration): AIUsageTarget =
    AIUsageTarget(direct.providerId.ifEmpty { direct.kind.raw }, direct.displayName, direct.model)

/** Who a request through [configuration] is counted under: the AI 代理, or the model called directly. */
internal fun usageTarget(configuration: TranslationServiceConfiguration): AIUsageTarget =
    if (configuration.isProxy) {
        AIUsageTarget(PROXY_USAGE_ID, PROXY_USAGE_NAME, AIProxyProtocol.model(configuration) ?: PROXY_USAGE_NAME)
    } else {
        configuration.direct?.let(::usageTarget) ?: AIUsageTarget("", "", configuration.model)
    }

internal const val PROXY_USAGE_ID = "backendProxy"
internal const val PROXY_USAGE_NAME = "AI 代理"

/** Keeps [details] with this refusal; its text, which the reader sees, stays the same. */
internal fun TranslationFailure.ProviderRejected.withDetails(details: ProviderFailureDetails): TranslationFailure.ProviderRejected =
    apply { if (cause == null) initCause(details) }

/**
 * Sends the HTTP requests of a model called directly or of the AI 代理, one
 * attempt at a time, and counts each attempt (2.9.0, [AIUsageMeter]): success,
 * failure and cancellation each leave a record, a retry is a record of its
 * own. The sending, retrying and failing are what [ConfiguredTranslationService]
 * did itself before 2.9.0; they moved here unchanged.
 */
internal class ModelRequestRunner(
    private val transport: TranslationHttpTransport,
    private val meter: AIUsageMeter
) {
    private sealed class TextAttempt {
        data class Done(val answer: ModelAnswer) : TextAttempt()
        data class Again(val failure: Throwable) : TextAttempt()
    }

    private sealed class StreamAttempt {
        data class Done(val answer: ModelAnswer) : StreamAttempt()
        data object Again : StreamAttempt()
    }

    /**
     * Sends [prepared], built once so that a retry is the same request, with
     * the same idempotency key for the AI 代理.
     */
    suspend fun text(
        configuration: TranslationServiceConfiguration,
        prepared: PreparedRequest,
        isExplanation: Boolean
    ): ModelAnswer {
        val attempts = if (configuration.preferences.automaticRetryEnabled) 2 else 1
        val target = usageTarget(configuration)
        val wire = configuration.direct?.style?.usageWire?.takeUnless { configuration.isProxy }
        var lastFailure: Throwable? = null
        repeat(attempts) { attempt ->
            val isLastAttempt = attempt == attempts - 1
            try {
                val outcome = meter.track<TextAttempt>(target, prepared.inputText) { counted ->
                    val response = transport.post(prepared.url, prepared.headers, prepared.body)
                    if (response.statusCode !in 200..299) {
                        counted.refused()
                        val failure = providerFailure(response)
                        if (response.statusCode !in 500..599 || isLastAttempt) throw failure
                        return@track TextAttempt.Again(failure)
                    }
                    counted.transportSucceeded = true
                    counted.usage = wire?.let { AIUsageAccumulator.ofBody(it, response.body) }
                    val translated = parseTranslation(configuration, response.body, isExplanation).trim()
                    counted.received = { translated }
                    if (!TranslationInputPolicy.isVisiblyNonEmpty(translated)) {
                        throw TranslationFailure.ServiceUnavailable
                    }
                    counted.succeeded = true
                    TextAttempt.Done(ModelAnswer(translated, counted.usage))
                }
                when (outcome) {
                    is TextAttempt.Done -> return outcome.answer
                    is TextAttempt.Again -> lastFailure = outcome.failure
                }
            } catch (error: CancellationException) {
                // A cancelled or timed-out request must reach the caller as
                // that, not as 服务不可用.
                throw error
            } catch (error: TranslationFailure) {
                throw error
            } catch (error: IOException) {
                // Cancelling closes the connection, so the read fails with an
                // IOException; the caller must still see the cancellation.
                currentCoroutineContext().ensureActive()
                lastFailure = error
                if (isLastAttempt) throw TranslationFailure.ServiceUnavailable
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                throw TranslationFailure.ServiceUnavailable
            }
        }
        throw lastFailure ?: TranslationFailure.ServiceUnavailable
    }

    /** What one structured request left: the answer for the flow, and why a refused or failed request was. */
    internal data class StructuredSend(val result: StructuredTransportResult, val failure: Throwable?)

    /**
     * One request of the general structured-call flow ([com.jerreader.shared.ai.StructuredCall], 2.10.0):
     * exactly one HTTP request, counted as one usage record under the caller's feature. No retry here: the
     * flow decides (a failed request is never retried, a bad answer once with a changed message). A refusal
     * comes back as its status and body so the flow degrades, with the provider's reason in [StructuredSend.failure];
     * a dropped connection is a [StructuredTransportResult.Failure]. The AI 代理's answer text is wrapped as a
     * chat-completions body so the same text extraction reads it.
     */
    suspend fun structured(
        configuration: TranslationServiceConfiguration,
        prepared: PreparedRequest,
        format: StructuredFormat
    ): StructuredSend {
        val target = usageTarget(configuration)
        val wire = configuration.direct?.style?.usageWire?.takeUnless { configuration.isProxy }
        try {
            return meter.track(target, prepared.inputText) { counted ->
                val response = transport.post(prepared.url, prepared.headers, prepared.body)
                if (response.statusCode !in 200..299) {
                    counted.refused()
                    return@track StructuredSend(
                        StructuredTransportResult.Response(response.statusCode, response.body),
                        providerFailure(response)
                    )
                }
                counted.transportSucceeded = true
                counted.usage = wire?.let { AIUsageAccumulator.ofBody(it, response.body) }
                val body = if (configuration.isProxy) proxyBody(response.body) else response.body
                val text = runCatching { StructuredText.extract(format, StrictJson.parse(body)) }.getOrDefault("")
                counted.received = { text }
                counted.succeeded = text.isNotBlank()
                StructuredSend(StructuredTransportResult.Response(response.statusCode, body), null)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            return StructuredSend(StructuredTransportResult.Failure(error.message.orEmpty()), TranslationFailure.ServiceUnavailable)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            return StructuredSend(StructuredTransportResult.Failure(error.message.orEmpty()), TranslationFailure.ServiceUnavailable)
        }
    }

    /** The proxy's answer text as the body of a chat-completions answer. */
    private fun proxyBody(body: String): String {
        val text = runCatching { AIProxyProtocol.explanationText(body) }.getOrDefault("")
        return JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", text))))
            .toString()
    }

    /**
     * Sends a streamed [prepared] request and shows its text while it arrives
     * (2.1.0). The answer counts only when the stream ends the way its format
     * ends a whole answer: a stream cut off, stopped at a limit or refused
     * fails, so its text was shown but is never returned or cached. A service
     * that ignores `stream` and answers with one JSON body is read as before.
     * Like [text] it tries once more after a server error or a dropped
     * connection, but only while no text has been shown.
     */
    suspend fun streaming(
        configuration: TranslationServiceConfiguration,
        prepared: PreparedRequest,
        isExplanation: Boolean,
        onPartial: (String) -> Unit
    ): ModelAnswer {
        val style = configuration.requireDirect().style
        val attempts = if (configuration.preferences.automaticRetryEnabled) 2 else 1
        val target = usageTarget(configuration)
        repeat(attempts) { attempt ->
            val isLastAttempt = attempt == attempts - 1
            val reader = AIStreamReader(style, onPartial)
            try {
                val outcome = meter.track<StreamAttempt>(target, prepared.inputText) { counted ->
                    counted.received = { reader.decoder.text }
                    try {
                        val response = transport.postStreaming(prepared.url, prepared.headers, prepared.body, reader::line)
                        if (response.statusCode !in 200..299) {
                            counted.refused()
                            val failure = providerFailure(response)
                            if (response.statusCode !in 500..599 || isLastAttempt) throw failure
                            return@track StreamAttempt.Again
                        }
                        counted.transportSucceeded = true
                        reader.plainResponse?.let { body ->
                            counted.usage = AIUsageAccumulator.ofBody(style.usageWire, body)
                            val text = parseTranslation(configuration, body, isExplanation).trim()
                            counted.received = { text }
                            if (!TranslationInputPolicy.isVisiblyNonEmpty(text)) throw TranslationFailure.ServiceUnavailable
                            counted.succeeded = true
                            return@track StreamAttempt.Done(ModelAnswer(text, counted.usage))
                        }
                        when (val finished = reader.decoder.finish()) {
                            AIStreamOutcome.Completed -> {
                                val text = reader.decoder.answer.trim()
                                counted.received = { text }
                                if (!TranslationInputPolicy.isVisiblyNonEmpty(text)) throw TranslationFailure.ServiceUnavailable
                                counted.succeeded = true
                                StreamAttempt.Done(ModelAnswer(text, reader.decoder.usage))
                            }
                            is AIStreamOutcome.Failed -> throw TranslationFailure.ProviderRejected(streamFailureMessage(finished))
                                .withDetails(ProviderFailureDetails.of(null, finished.code))
                            // Stopped at the output limit or by a safety filter: what came is not the whole
                            // answer, so the translation fails; the request itself ended normally and counts
                            // as a success (fixture `recording`).
                            is AIStreamOutcome.Incomplete -> {
                                counted.succeeded = true
                                throw TranslationFailure.ServiceUnavailable
                            }
                            AIStreamOutcome.Interrupted -> throw IOException("The stream ended before its last event.")
                        }
                    } finally {
                        // What the provider said, also of a stream that did not end well.
                        if (counted.usage == null) counted.usage = reader.decoder.usage
                    }
                }
                when (outcome) {
                    is StreamAttempt.Done -> return outcome.answer
                    StreamAttempt.Again -> Unit
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: TranslationFailure) {
                throw error
            } catch (error: IOException) {
                // Cancelling closes the connection, so the read fails with an
                // IOException: that is a cancellation, which must neither fail
                // over to the fallback nor be retried.
                currentCoroutineContext().ensureActive()
                if (isLastAttempt || reader.hasShownText) throw TranslationFailure.ServiceUnavailable
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                throw TranslationFailure.ServiceUnavailable
            }
        }
        throw TranslationFailure.ServiceUnavailable
    }

    private fun TranslationServiceConfiguration.requireDirect(): DirectAIConfiguration =
        direct ?: throw TranslationFailure.AIModelNotReady

    private fun streamFailureMessage(failure: AIStreamOutcome.Failed): String {
        // Streaming errors may contain the same arbitrary echoes as HTTP errors.
        val message = failure.message.orEmpty().lowercase()
        if ("thinking" in message || "reasoning_effort" in message) {
            return "服务商拒绝了当前推理档位，请检查模型和推理设置。"
        }
        return when (failure.code) {
            "INVALID_ARGUMENT" -> "翻译服务返回 INVALID_ARGUMENT，请检查模型和参数。"
            "model_not_found", "NOT_FOUND" -> "找不到所选模型，请检查模型 ID。"
            else -> "翻译服务返回错误。"
        }
    }

    private fun parseTranslation(
        configuration: TranslationServiceConfiguration,
        body: String,
        isExplanation: Boolean
    ): String {
        if (configuration.isProxy) {
            return if (isExplanation) {
                AIProxyProtocol.explanationText(body)
            } else {
                AIProxyProtocol.translatedText(body)
            }
        }
        val json = JSONObject(body)
        val style = configuration.direct?.style ?: throw TranslationFailure.AIModelNotReady
        return when (style) {
            AIAPIStyle.CHAT_COMPLETIONS -> {
                val content = json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.opt("content")
                when (content) {
                    is String -> content
                    // Some compatible services answer with a list of parts.
                    is JSONArray -> joinedText(content)
                    else -> ""
                }
            }

            // A thinking block comes before the answer and has no text.
            AIAPIStyle.ANTHROPIC_MESSAGES -> joinedText(json.optJSONArray("content"))

            AIAPIStyle.GEMINI_NATIVE -> {
                val candidates = json.optJSONArray("candidates")
                buildString {
                    repeat(candidates?.length() ?: 0) { index ->
                        append(joinedText(candidates?.optJSONObject(index)?.optJSONObject("content")?.optJSONArray("parts")))
                    }
                }
            }

            AIAPIStyle.RESPONSES -> json.optString("output_text").ifBlank {
                // A reasoning item without content can come before the message.
                val output = json.optJSONArray("output") ?: return@ifBlank ""
                buildString {
                    repeat(output.length()) { index ->
                        append(joinedText(output.optJSONObject(index)?.optJSONArray("content")))
                    }
                }
            }
        }
    }

    /** The `text` of every part that has one, joined. */
    private fun joinedText(parts: JSONArray?): String = buildString {
        repeat(parts?.length() ?: 0) { index ->
            val part = parts?.optJSONObject(index) ?: return@repeat
            if (part.opt("text") is String) append(part.optString("text"))
        }
    }

    /**
     * A refused request (2.5.0): the provider's own words for the reader, with
     * its status and error code kept as [ProviderFailureDetails], so a key
     * that does not work (401, 403), the settings (400, 404, 405, 415, 422)
     * or a used-up balance, quota or rate (402, 429, `insufficient_quota`,
     * `rate_limit_…`, `billing_…`) stop 「本次阅读一直开着」 as on iOS.
     */
    internal fun providerFailure(response: TranslationHttpResponse): TranslationFailure.ProviderRejected {
        val error = providerErrorObject(response.body)
        val code = listOf("code", "type", "status").firstNotNullOfOrNull { key ->
            (error?.opt(key) as? String)?.trim()?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_.-]{0,63}")) }
        }
        val message = error?.optString("message").orEmpty().lowercase()
        // Never display an arbitrary provider echo of a passage, key or URL.
        val label = if (code == "INVALID_ARGUMENT") code else "HTTP " + response.statusCode
        val detail = when {
            response.statusCode in listOf(400, 422) && ("thinking" in message || "reasoning_effort" in message) -> {
                val level = if ("minimal" in message) " MINIMAL" else ""
                "$label · 当前模型拒绝了$level 推理档位。请检查模型和推理设置。"
            }
            code == "model_not_found" || code == "NOT_FOUND" ->
                "$label · 找不到所选模型，请检查模型 ID 和接口地址。"
            else -> "翻译服务返回 $label。"
        }
        return TranslationFailure.ProviderRejected(detail)
            .withDetails(ProviderFailureDetails.of(response.statusCode, code))
    }

    private fun providerErrorObject(body: String): JSONObject? {
        if (body.length > 262_144) return null
        var value: Any? = runCatching { org.json.JSONTokener(body).nextValue() }.getOrNull()
        repeat(6) {
            when (val current = value) {
                is JSONArray -> value = current.opt(0)
                is JSONObject -> {
                    val nested = current.opt("error")
                    if (nested !is JSONObject && nested !is JSONArray) return current
                    value = nested
                }
                else -> return null
            }
        }
        return null
    }
}
