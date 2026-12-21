package com.jerreader.android.translation

import com.jerreader.android.translation.chatgptplan.ChatGPTPlanCompletion
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanMessageContext
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanMessages
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanServiceFailure
import com.jerreader.android.usage.AIUsageMeter
import com.jerreader.android.usage.declaringAIFeature
import com.jerreader.shared.ai.AIDailyLimitDecision
import com.jerreader.shared.ai.AIDailyLimitPolicy
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.LearningAISettings
import com.jerreader.shared.ai.StructuredCall
import com.jerreader.shared.ai.StructuredFormat
import com.jerreader.shared.ai.StructuredRequest
import com.jerreader.shared.ai.StructuredResult
import com.jerreader.shared.ai.StructuredText
import com.jerreader.shared.ai.StrictJson
import com.jerreader.shared.ai.StructuredTransport
import com.jerreader.shared.ai.StructuredTransportResult
import com.jerreader.shared.ai.StructuredValidator
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationProviderMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Where the day's token count comes from (the usage store); a test passes a number. */
fun interface AIDailyUsageSource {
    suspend fun tokensToday(): Long
}

/** The learning settings as the service reads them (the store, or a test's fixed value). */
fun interface LearningAISettingsSource {
    fun current(): LearningAISettings
}

/** Which model a structured call asks. */
enum class StructuredModelChoice {
    /** 学习任务单独选的模型，没选就和 AI 功能用同一个。 */
    Learning,

    /** The model the AI features use (讲解等). */
    AIFeatures
}

/** What the learning tasks send through; the app's [StructuredAIService], or [MockStructuredAI] in tests. */
interface StructuredAIPort {
    suspend fun <T> run(request: StructuredAIRequest<T>): StructuredAIResponse<T>

    /**
     * One plain-text question and answer (点词对照: the answer is a few words, not JSON): no format retry. Null when
     * nothing was sent or the request failed.
     */
    suspend fun runText(
        feature: AIFeature,
        system: String,
        user: String,
        maxOutputTokens: Int,
        trigger: AITrigger = AITrigger.Manual,
        model: StructuredModelChoice = StructuredModelChoice.AIFeatures,
        /** Sent as temperature in a chat completions body; null = none (iOS: 点词对照 0, 讲一下 and 本句义 0.2). */
        temperature: Double? = null
    ): String?
}

/** One structured call of a learning function; [validator] is its structure check plus local per-item check. */
class StructuredAIRequest<T>(
    val feature: AIFeature,
    val system: String,
    val user: String,
    val validator: StructuredValidator<T>,
    val trigger: AITrigger = AITrigger.Manual,
    val model: StructuredModelChoice = StructuredModelChoice.Learning,
    val maxOutputTokens: Int = 4096,
    /** Ask for the service's JSON mode where the format has one; off by default (the prompt asks for JSON). */
    val jsonMode: Boolean = false
)

/** Why nothing was sent. */
enum class StructuredStop {
    /** An automatic task met the 每日用量上限. */
    DailyLimit,

    /** No model is set up or signed in for it; [StructuredAIResponse.failure] has the reason. */
    NotConfigured
}

/**
 * [result] is null only when [stopped] is set. [limitNotice] is true when a manual call went ahead at or over
 * the day's limit (the screen tells the reader). [failure] is why the last request was refused or dropped
 * (a quota, a key, the settings, the network), kept so a queue can stop on a quota and a screen can say it.
 */
class StructuredAIResponse<T>(
    val result: StructuredResult<T>?,
    val stopped: StructuredStop?,
    val limitNotice: Boolean,
    val failure: Throwable?
)

/**
 * The general structured-call port (2.10.0 地基), split out of the multi-turn text port: the flow is
 * [StructuredCall] (learning requests stop after one attempt); this class is the host side that sends each request in the
 * format of the chosen model (four API formats), through the signed-in ChatGPT plan, or through the AI 代理, and
 * counts every request as one usage record under the function's feature id. Tests pass a fake [TranslationHttpTransport].
 */
class StructuredAIService internal constructor(
    private val models: StructuredModelResolver,
    private val learningSettings: LearningAISettingsSource,
    private val dailyUsage: AIDailyUsageSource,
    private val transport: TranslationHttpTransport,
    private val usageMeter: AIUsageMeter,
    private val planCompletion: ChatGPTPlanCompletion,
    private val session: com.jerreader.android.data.LearningSessionDao? = null
) : StructuredAIPort {
    constructor(
        settings: AndroidTranslationSettingsStore,
        learningSettings: LearningAISettingsSource,
        dailyUsage: AIDailyUsageSource,
        transport: TranslationHttpTransport = UrlConnectionTranslationTransport(singleAttempt = true),
        usageMeter: AIUsageMeter = AIUsageMeter(),
        session: com.jerreader.android.data.LearningSessionDao? = null
    ) : this(
        session = session,
        models = SettingsModelResolver(settings, learningSettings),
        learningSettings = learningSettings,
        dailyUsage = dailyUsage,
        transport = transport,
        usageMeter = usageMeter,
        planCompletion = ChatGPTPlanCompletion(settings.chatGPTPlanSession) { settings.chatGPTPlanConsentNeeded = true }
    )

    private val runner = ModelRequestRunner(transport, usageMeter)

    override suspend fun <T> run(request: StructuredAIRequest<T>): StructuredAIResponse<T> =
        declaringAIFeature(request.feature) { running(request) }

    private suspend fun <T> running(request: StructuredAIRequest<T>): StructuredAIResponse<T> {
        val permission = permissionFor(request.trigger, request.model)
        val limit = learningSettings.current().dailyLimitOrNull
        val decision = AIDailyLimitPolicy.decide(limit, if (limit == null) 0L else dailyUsage.tokensToday(), request.trigger)
        if (decision == AIDailyLimitDecision.StopAutomatic) {
            return StructuredAIResponse(null, StructuredStop.DailyLimit, limitNotice = false, failure = null)
        }
        val configuration = try {
            models.resolve(request.model)
        } catch (error: TranslationFailure) {
            return StructuredAIResponse(null, StructuredStop.NotConfigured, limitNotice = false, failure = error)
        }
        if (request.trigger == AITrigger.Automatic && request.model == StructuredModelChoice.Learning &&
            (learningSettings as? com.jerreader.android.learning.LearningAISettingsStore)?.allowsAutomatic(request.feature == AIFeature.QUIZ) == false)
            return StructuredAIResponse(null, StructuredStop.NotConfigured, limitNotice = false, failure = null)
        val port = Port(configuration, request.feature, permission, request.model == StructuredModelChoice.Learning)
        val result = StructuredCall.run(
            transport = port,
            request = StructuredRequest(
                format = port.format,
                model = configuration.direct?.model ?: configuration.model,
                system = request.system,
                user = request.user,
                jsonMode = request.jsonMode,
                maxOutputTokens = request.maxOutputTokens
            ),
            validator = request.validator,
            allowFormatRetry = request.model != StructuredModelChoice.Learning
        )
        if (result.items?.isNotEmpty() == true) port.pending?.let { key ->
            kotlin.coroutines.coroutineContext[com.jerreader.android.learning.LearningPermission]?.committed?.add {
                session?.remove(key)
            }
        }
        return StructuredAIResponse(
            result = result,
            stopped = null,
            limitNotice = decision == AIDailyLimitDecision.AllowedWithNotice,
            failure = port.lastFailure
        )
    }

    override suspend fun runText(
        feature: AIFeature,
        system: String,
        user: String,
        maxOutputTokens: Int,
        trigger: AITrigger,
        model: StructuredModelChoice,
        temperature: Double?
    ): String? = declaringAIFeature(feature) {
        val permission = permissionFor(trigger, model)
        val limit = learningSettings.current().dailyLimitOrNull
        val decision = AIDailyLimitPolicy.decide(limit, if (limit == null) 0L else dailyUsage.tokensToday(), trigger)
        if (decision == AIDailyLimitDecision.StopAutomatic) return@declaringAIFeature null
        val configuration = try {
            models.resolve(model)
        } catch (error: TranslationFailure) {
            return@declaringAIFeature null
        }
        if (trigger == AITrigger.Automatic && model == StructuredModelChoice.Learning &&
            (learningSettings as? com.jerreader.android.learning.LearningAISettingsStore)?.allowsAutomatic(feature == AIFeature.QUIZ) == false)
            return@declaringAIFeature null
        val port = Port(configuration, feature, permission, model == StructuredModelChoice.Learning)
        val answer = port.send(
            StructuredRequest(
                format = port.format,
                model = configuration.direct?.model ?: configuration.model,
                system = system,
                user = user,
                jsonMode = false,
                maxOutputTokens = maxOutputTokens,
                temperature = temperature
            )
        )
        if (answer !is StructuredTransportResult.Response || answer.status !in 200..299) return@declaringAIFeature null
        StructuredText.extract(port.format, StrictJson.parse(answer.body)).trim().takeIf { it.isNotEmpty() }
    }

    private suspend fun permissionFor(trigger: AITrigger, model: StructuredModelChoice): Long? {
        if (trigger != AITrigger.Automatic || model != StructuredModelChoice.Learning) return null
        return kotlin.coroutines.coroutineContext[com.jerreader.android.learning.LearningPermission]?.revision
            ?: (learningSettings as? com.jerreader.android.learning.LearningAISettingsStore)?.permissionRevision
    }

    /** The host's send: one HTTP request per call, in the format of the model. */
    private inner class Port(
        private val configuration: TranslationServiceConfiguration,
        private val feature: AIFeature,
        private val permission: Long?,
        private val learning: Boolean
    ) : StructuredTransport {
        private fun permitted(): Boolean {
            if (permission == null) return true
            val store = learningSettings as? com.jerreader.android.learning.LearningAISettingsStore ?: return false
            return store.permissionRevision == permission && store.allowsAutomatic(feature == AIFeature.QUIZ)
        }

        var lastFailure: Throwable? = null
            private set

        private val direct: DirectAIConfiguration? get() = configuration.direct?.takeUnless { configuration.isProxy }
        private val plan: DirectAIConfiguration? get() = direct?.takeIf { it.kind.usesAccountSignIn }

        val format: StructuredFormat = when (direct?.style) {
            AIAPIStyle.RESPONSES -> StructuredFormat.Responses
            AIAPIStyle.ANTHROPIC_MESSAGES -> StructuredFormat.AnthropicMessages
            AIAPIStyle.GEMINI_NATIVE -> StructuredFormat.GeminiNative
            // The AI 代理 answers as chat completions do (its text is wrapped that way).
            AIAPIStyle.CHAT_COMPLETIONS, null -> StructuredFormat.ChatCompletions
        }

        override suspend fun send(request: StructuredRequest): StructuredTransportResult {
            lastFailure = null
            if (!permitted()) return StructuredTransportResult.Failure("revoked")
            val claim = if (permission != null && session != null &&
                feature in setOf(AIFeature.QUIZ, AIFeature.ORGANIZE, AIFeature.GRADING)) {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(request.user.toByteArray()).joinToString("") { "%02x".format(it) }
                val key = "attempt:" + feature.id + ":" + digest
                if (session.reserve(com.jerreader.android.data.LearningLink(key, "pending")) < 0)
                    return StructuredTransportResult.Failure("alreadyAttempted")
                key
            } else null
            if (!permitted()) return StructuredTransportResult.Failure("revoked")
            val response = transmit(request)
            if (!permitted()) return StructuredTransportResult.Failure("revoked")
            // Only a successful, validated result may release an automatic batch for a future session.
            pending = claim
            return response
        }

        var pending: String? = null
            private set

        private suspend fun transmit(request: StructuredRequest): StructuredTransportResult {
            plan?.let { return sendThroughPlan(it, request) }
            val prepared = if (configuration.isProxy) {
                AIProxyProtocol.structured(configuration, feature.id, request.system, request.user)
            } else {
                directPrepared(requireNotNull(direct), request)
            }
            val sent = runner.structured(configuration, prepared, request.format)
            lastFailure = sent.failure
            return sent.result
        }

        /** The fixture's body for the format, plus the model's own reasoning and output fields (least thinking, as a translation). */
        private fun directPrepared(direct: DirectAIConfiguration, request: StructuredRequest): PreparedRequest {
            val body = JSONObject(request.body().toJson())
            if (body.has("model")) body.put("model", direct.wireModel)
            val extra = AIRequestTuning.extraFields(direct.kind, direct.style, direct.model, direct.reasoning, quick = true)
            extra.keys().forEach { key ->
                val limits = body.optJSONObject("generationConfig")
                if (key == "generationConfig" && limits != null) {
                    val fields = extra.getJSONObject(key)
                    fields.keys().forEach { if (!limits.has(it)) limits.put(it, fields.get(it)) }
                } else body.put(key, extra.get(key))
            }
            val headers = buildMap {
                put("Content-Type", "application/json; charset=utf-8")
                put("Accept", "application/json")
                when (direct.style) {
                    AIAPIStyle.RESPONSES, AIAPIStyle.CHAT_COMPLETIONS -> put("Authorization", "Bearer ${direct.apiKey}")
                    AIAPIStyle.GEMINI_NATIVE -> put("x-goog-api-key", direct.apiKey)
                    AIAPIStyle.ANTHROPIC_MESSAGES -> {
                        put("x-api-key", direct.apiKey)
                        put("anthropic-version", "2023-06-01")
                    }
                }
            }
            val url = if (direct.style == AIAPIStyle.GEMINI_NATIVE) {
                DirectAIRequests.geminiURL(direct.endpoint, direct.wireModel, stream = false)
            } else {
                direct.endpoint
            }
            return PreparedRequest(url, headers, body.toString(), request.system + request.user)
        }

        /**
         * Through the signed-in ChatGPT plan: its Responses session answers with the text, which is wrapped
         * as a Responses body for the same extraction. A usage limit or sign-in that ended is a refusal with
         * the plan's own words in [lastFailure]; nothing is retried here.
         */
        private suspend fun sendThroughPlan(direct: DirectAIConfiguration, request: StructuredRequest): StructuredTransportResult =
            try {
                val text = usageMeter.track(usageTarget(direct), request.system + request.user) { counted ->
                    val answer = planCompletion.complete(direct, request.system, request.user, quick = true, attempt = counted,
                        allowAuthReplay = !learning)
                    counted.succeeded = true
                    answer
                }
                StructuredTransportResult.Response(200, JSONObject().put("output_text", text).toString())
            } catch (error: CancellationException) {
                throw error
            } catch (error: ChatGPTPlanServiceFailure) {
                lastFailure = ChatGPTPlanMessages.translationFailure(error, ChatGPTPlanMessageContext.EXPLANATION)
                StructuredTransportResult.Failure(error.message.orEmpty())
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                lastFailure = TranslationFailure.ServiceUnavailable
                StructuredTransportResult.Failure(error.message.orEmpty())
            }
    }
}

/** Which service a structured call goes to; throws [TranslationFailure] when none can be called. */
internal fun interface StructuredModelResolver {
    fun resolve(choice: StructuredModelChoice): TranslationServiceConfiguration
}

/** The app's resolver: the learning model when one is chosen and can be called, else the AI features' model. */
internal class SettingsModelResolver(
    private val settings: AndroidTranslationSettingsStore,
    private val learningSettings: LearningAISettingsSource
) : StructuredModelResolver {
    override fun resolve(choice: StructuredModelChoice): TranslationServiceConfiguration {
        if (choice == StructuredModelChoice.Learning) {
            val own = learningSettings.current()
            if (own.hasOwnModel) {
                val entry = settings.aiProviders.value.entry(own.modelProviderId)
                // An empty model is the entry's own default model.
                val model = entry?.let { found ->
                    if (own.model.isBlank()) found.activeModel else found.models.firstOrNull { it.id == own.model }
                }
                if (entry != null && model != null) {
                    runCatching { settings.configuration(entry, model, settings.apiKey(entry.id)) }.getOrNull()?.let { direct ->
                        return TranslationServiceConfiguration(
                            preferences = settings.preferences.value.copy(providerMode = TranslationProviderMode.DIRECT_API),
                            endpoint = direct.endpoint,
                            model = direct.model,
                            credential = direct.apiKey,
                            direct = direct
                        )
                    }
                }
                // A model that was removed or lost its key: the AI features' model answers, as 自动 does.
            }
        }
        val configuration = settings.aiFeatureConfiguration() ?: throw TranslationFailure.ConfigurationMissing
        if (!configuration.isProxy && configuration.direct == null) throw TranslationFailure.AIModelNotReady
        if (configuration.isProxy && configuration.endpoint.isBlank()) throw TranslationFailure.ConfigurationMissing
        return configuration
    }
}
