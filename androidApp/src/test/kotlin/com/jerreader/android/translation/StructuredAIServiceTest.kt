package com.jerreader.android.translation

import com.jerreader.android.translation.chatgptplan.ChatGPTPlan
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanCompletion
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanCredential
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanHttpResponse
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanSession
import com.jerreader.android.usage.AIUsageMeter
import com.jerreader.android.usage.AIUsageRecord
import com.jerreader.android.usage.AIUsageSink
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.DegradedReason
import com.jerreader.shared.ai.LearningAISettings
import com.jerreader.shared.ai.RetryReason
import com.jerreader.shared.ai.StructuredOutcome
import com.jerreader.shared.ai.TermItem
import com.jerreader.shared.ai.TermsValidator
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationPreferences
import com.jerreader.shared.translation.TranslationProviderMode
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.10.0 通用结构化调用口 on the host side: the real request code runs against a scripted transport, so the four
 * API formats, the ChatGPT plan and the AI 代理 each send what they should, and every send leaves one usage
 * record under the function's feature. The flow itself (retry once, degrade) is pinned by the parity fixture.
 */
class StructuredAIServiceTest {
    private val sink = RecordingSink()
    private val meter = AIUsageMeter(sink = { sink }, clock = { 1_800_000_000_000L })
    private val sentences = listOf("彼は走っている。", "私は学生です。")
    private val goodAnswer = """{"terms":[{"sentence":0,"surface":"走って","reading":"はしって"}]}"""

    private fun direct(kind: AIProviderKind, style: AIAPIStyle, endpoint: String = "https://api.example.test/v1/chat/completions") =
        DirectAIConfiguration(kind, kind.title, endpoint, "model-x", "key-1", style, null, providerId = kind.raw)

    private fun configuration(direct: DirectAIConfiguration) = TranslationServiceConfiguration(
        preferences = TranslationPreferences(providerMode = TranslationProviderMode.DIRECT_API),
        endpoint = direct.endpoint, model = direct.model, credential = direct.apiKey, direct = direct
    )

    private fun proxyConfiguration() = TranslationServiceConfiguration(
        preferences = TranslationPreferences(providerMode = TranslationProviderMode.BACKEND_PROXY),
        endpoint = "https://proxy.example.test/jerreader", model = "proxy-model", credential = "proxy-token"
    )

    private var limit: Long = 0
    private var used: Long = 0

    private fun service(
        configuration: TranslationServiceConfiguration?,
        transport: TranslationHttpTransport,
        plan: ChatGPTPlanCompletion = ChatGPTPlanCompletion(ChatGPTPlanSession(MemoryPlanStore(null), FakePlanClient { ChatGPTPlanHttpResponse(500, "") })),
        asked: MutableList<StructuredModelChoice> = mutableListOf()
    ) = StructuredAIService(
        models = { choice ->
            asked += choice
            configuration ?: throw TranslationFailure.ConfigurationMissing
        },
        learningSettings = { LearningAISettings(dailyTokenCap = limit) },
        dailyUsage = { used },
        transport = transport,
        usageMeter = meter,
        planCompletion = plan
    )

    private fun request(trigger: AITrigger = AITrigger.Manual, user: String = "0: 彼は走っている。") = StructuredAIRequest(
        feature = AIFeature.ORGANIZE,
        system = "Return JSON.",
        user = user,
        validator = TermsValidator(sentences),
        trigger = trigger
    )

    @Test fun aChatCompletionsCallSendsOneRequestAndCountsIt() = runBlocking<Unit> {
        val transport = Scripted(ok(chat(goodAnswer, usage = """{"prompt_tokens":30,"completion_tokens":12}""")))
        val response = service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), transport).run(request())
        val result = response.result!!
        assertEquals(StructuredOutcome.Parsed, result.outcome)
        assertEquals(listOf(TermItem(0, "走って", "はしって")), result.items)
        assertEquals(1, result.requestCount)
        val sent = transport.sent.single()
        assertEquals("https://api.example.test/v1/chat/completions", sent.url)
        assertEquals("Bearer key-1", sent.headers["Authorization"])
        val body = JSONObject(sent.body)
        assertEquals("model-x", body.getString("model"))
        assertFalse(body.getBoolean("stream"))
        assertEquals("system", body.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertEquals("Return JSON.", body.getJSONArray("messages").getJSONObject(0).getString("content"))
        assertEquals("0: 彼は走っている。", body.getJSONArray("messages").getJSONObject(1).getString("content"))
        val record = sink.records.single()
        assertEquals(AIFeature.ORGANIZE, record.feature)
        assertTrue(record.success)
        assertEquals(30, record.usage.inputTokens)
        assertEquals(12, record.usage.outputTokens)
    }

    @Test fun aChatCompletionsBodyCarriesTheOutputLimitAndNoTemperatureForAStructuredTask() = runBlocking<Unit> {
        // R6-RM-2: the same limits as iOS (整理 1600, 出题 1800, 分级 400); the structured tasks send no temperature.
        for (limit in listOf(1600, 1800, 400)) {
            val transport = Scripted(ok(chat(goodAnswer)))
            service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), transport).run(
                StructuredAIRequest(AIFeature.ORGANIZE, "Return JSON.", "0: 彼は走っている。", TermsValidator(sentences), maxOutputTokens = limit)
            )
            val body = JSONObject(transport.sent.single().body)
            assertEquals(limit, body.getInt("max_tokens"))
            assertFalse(body.has("temperature"))
        }
    }

    @Test fun aPlainTextAskSendsItsLimitAndTemperatureInTheChatCompletionsBody() = runBlocking<Unit> {
        val transport = Scripted(ok(chat("猫")))
        val text = service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), transport)
            .runText(AIFeature.TRANSLATE, "sys", "usr", 32, AITrigger.Automatic, StructuredModelChoice.AIFeatures, 0.0)
        assertEquals("猫", text)
        val body = JSONObject(transport.sent.single().body)
        assertEquals(32, body.getInt("max_tokens"))
        assertEquals(0.0, body.getDouble("temperature"), 0.0)
        // No temperature given: none sent.
        val plain = Scripted(ok(chat("猫")))
        service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), plain)
            .runText(AIFeature.TRANSLATE, "sys", "usr", 60, AITrigger.Automatic)
        assertFalse(JSONObject(plain.sent.single().body).has("temperature"))
    }

    @Test fun theResponsesFormatSendsInstructionsAndInput() = runBlocking<Unit> {
        val transport = Scripted(ok("""{"output_text":${JSONObject.quote(goodAnswer)}}"""))
        val response = service(configuration(direct(AIProviderKind.OPENAI, AIAPIStyle.RESPONSES, "https://api.example.test/v1/responses")), transport).run(request())
        assertEquals(StructuredOutcome.Parsed, response.result!!.outcome)
        val body = JSONObject(transport.sent.single().body)
        assertEquals("Return JSON.", body.getString("instructions"))
        assertEquals("0: 彼は走っている。", body.getString("input"))
        assertEquals("Bearer key-1", transport.sent.single().headers["Authorization"])
    }

    @Test fun theAnthropicFormatSendsItsOwnHeadersAndLimit() = runBlocking<Unit> {
        val transport = Scripted(ok("""{"content":[{"type":"text","text":${JSONObject.quote(goodAnswer)}}],"usage":{"input_tokens":20,"output_tokens":9}}"""))
        val response = service(configuration(direct(AIProviderKind.ANTHROPIC, AIAPIStyle.ANTHROPIC_MESSAGES, "https://api.example.test/v1/messages")), transport).run(request())
        assertEquals(StructuredOutcome.Parsed, response.result!!.outcome)
        val sent = transport.sent.single()
        assertEquals("key-1", sent.headers["x-api-key"])
        assertEquals("2023-06-01", sent.headers["anthropic-version"])
        val body = JSONObject(sent.body)
        assertEquals("Return JSON.", body.getString("system"))
        assertEquals(4096, body.getInt("max_tokens"))
        assertEquals(20, sink.records.single().usage.inputTokens)
    }

    @Test fun theGeminiFormatNamesTheModelInTheAddress() = runBlocking<Unit> {
        val transport = Scripted(ok("""{"candidates":[{"content":{"parts":[{"text":${JSONObject.quote(goodAnswer)}}]}}],"usageMetadata":{"promptTokenCount":15,"candidatesTokenCount":6}}"""))
        val response = service(configuration(direct(AIProviderKind.GEMINI, AIAPIStyle.GEMINI_NATIVE, "https://api.example.test/v1beta")), transport).run(request())
        assertEquals(StructuredOutcome.Parsed, response.result!!.outcome)
        val sent = transport.sent.single()
        assertEquals("https://api.example.test/v1beta/models/model-x:generateContent", sent.url)
        assertEquals("key-1", sent.headers["x-goog-api-key"])
        val body = JSONObject(sent.body)
        assertFalse(body.has("model"))
        assertEquals("Return JSON.", body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"))
    }

    @Test fun emptyContentKeepsTheReportedTotalWithoutClaimingSuccess() = runBlocking<Unit> {
        val transport = Scripted(ok("""{"choices":[],"usage":{"total_tokens":87}}"""))
        val response = service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), transport).run(request())
        assertEquals(StructuredOutcome.Degraded, response.result!!.outcome)
        val record = sink.records.single()
        assertFalse(record.success)
        assertTrue(record.transportSucceeded)
        assertFalse(record.contentReceived)
        assertFalse(record.estimated)
        assertEquals(87, record.usage.providerTotalTokens)
        assertEquals(0, record.usage.inputTokens)
        assertEquals(0, record.usage.outputTokens)
    }

    @Test fun learningDoesNotResendAnInvalidResponse() = runBlocking<Unit> {
        val transport = Scripted(ok(chat("not json at all")), ok(chat(goodAnswer)))
        val response = service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), transport).run(request())
        val result = response.result!!
        assertEquals(StructuredOutcome.Degraded, result.outcome)
        assertEquals(1, result.requestCount)
        assertEquals(1, sink.records.size)
        assertEquals(AIFeature.ORGANIZE, sink.records.single().feature)
        assertEquals(1, transport.sent.size)
    }

    @Test fun aRefusedRequestDegradesAtOnceAndKeepsTheProvidersReason() = runBlocking<Unit> {
        val transport = Scripted(TranslationHttpResponse(401, """{"error":{"message":"bad key"}}"""))
        val response = service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), transport).run(request())
        val result = response.result!!
        assertEquals(StructuredOutcome.Degraded, result.outcome)
        assertEquals(DegradedReason.RequestFailed, result.degradedReason)
        assertEquals(1, result.requestCount)
        assertEquals(1, transport.sent.size)
        assertTrue(response.failure is TranslationFailure.ProviderRejected)
        val record = sink.records.single()
        assertFalse(record.success)
        assertEquals(0, record.usage.inputTokens)
    }

    @Test fun aDroppedConnectionDegradesWithoutARetry() = runBlocking<Unit> {
        val transport = Scripted(IOException("reset"))
        val response = service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), transport).run(request())
        assertEquals(DegradedReason.RequestFailed, response.result!!.degradedReason)
        assertEquals(1, transport.sent.size)
        assertFalse(sink.records.single().success)
        assertNotNull(response.failure)
    }

    @Test fun anAutomaticCallStopsAtTheDailyLimitAndAManualOneGoesOnWithANotice() = runBlocking<Unit> {
        limit = 1_000
        used = 1_000
        val stopped = Scripted()
        val auto = service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), stopped)
            .run(request(AITrigger.Automatic))
        assertNull(auto.result)
        assertEquals(StructuredStop.DailyLimit, auto.stopped)
        assertTrue(stopped.sent.isEmpty())
        assertTrue(sink.records.isEmpty())

        val manualTransport = Scripted(ok(chat(goodAnswer)))
        val manual = service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), manualTransport)
            .run(request(AITrigger.Manual))
        assertEquals(StructuredOutcome.Parsed, manual.result!!.outcome)
        assertTrue(manual.limitNotice)

        // Under the limit, or no limit: nothing to say.
        used = 10
        val under = service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), Scripted(ok(chat(goodAnswer))))
            .run(request(AITrigger.Automatic))
        assertFalse(under.limitNotice)
        assertEquals(StructuredOutcome.Parsed, under.result!!.outcome)
    }

    @Test fun withNoModelNothingIsSent() = runBlocking<Unit> {
        val transport = Scripted()
        val response = service(null, transport).run(request())
        assertNull(response.result)
        assertEquals(StructuredStop.NotConfigured, response.stopped)
        assertEquals(TranslationFailure.ConfigurationMissing, response.failure)
        assertTrue(transport.sent.isEmpty())
    }

    @Test fun learningCallsAskForTheLearningModelByDefault() = runBlocking<Unit> {
        val asked = mutableListOf<StructuredModelChoice>()
        service(configuration(direct(AIProviderKind.DEEPSEEK, AIAPIStyle.CHAT_COMPLETIONS)), Scripted(ok(chat(goodAnswer))), asked = asked)
            .run(request())
        assertEquals(listOf(StructuredModelChoice.Learning), asked)
    }

    @Test fun theProxyGetsAStructuredTaskAndItsAnswerTextIsRead() = runBlocking<Unit> {
        val transport = Scripted(ok("""{"explanation":${JSONObject.quote(goodAnswer)}}"""))
        val response = service(proxyConfiguration(), transport).run(request())
        assertEquals(StructuredOutcome.Parsed, response.result!!.outcome)
        val sent = transport.sent.single()
        assertEquals("https://proxy.example.test/jerreader", sent.url)
        assertEquals("Bearer proxy-token", sent.headers["Authorization"])
        val body = JSONObject(sent.body)
        assertEquals("explain", body.getString("task"))
        assertEquals("structured", body.getString("analysisMode"))
        assertEquals("organize", body.getString("feature"))
        assertEquals("Return JSON.", body.getString("prompt"))
        assertEquals("0: 彼は走っている。", body.getString("text"))
        assertEquals("proxy-model", body.getString("model"))
        assertEquals(AIFeature.ORGANIZE, sink.records.single().feature)
    }

    @Test fun theChatGPTPlanAnswersThroughItsSession() = runBlocking<Unit> {
        val client = FakePlanClient { completed(goodAnswer) }
        val clock = 1_800_000_000_000L
        val credential = ChatGPTPlanCredential(
            clientID = "app_saved", accessToken = "access-1", refreshToken = "refresh-1", expiresAtMillis = clock + 3_600_000,
            email = null, planType = "plus", signedInAtMillis = clock
        )
        val plan = ChatGPTPlanCompletion(ChatGPTPlanSession(MemoryPlanStore(credential), client, now = { clock }))
        val planDirect = DirectAIConfiguration(
            AIProviderKind.CHATGPT_PLAN, AIProviderKind.CHATGPT_PLAN.title, ChatGPTPlan.RESPONSES_URL, "gpt-test",
            "chatgpt-plan-session", AIAPIStyle.RESPONSES, null, providerId = "chatgptPlan"
        )
        val transport = Scripted()
        val response = service(configuration(planDirect), transport, plan).run(request())
        assertEquals(StructuredOutcome.Parsed, response.result!!.outcome)
        assertTrue(transport.sent.isEmpty())
        val body = JSONObject(client.requests.single().body!!)
        assertEquals("Return JSON.", body.getString("instructions"))
        assertEquals(AIFeature.ORGANIZE, sink.records.single().feature)
        assertTrue(sink.records.single().success)
    }

    // helpers

    private fun completed(text: String): ChatGPTPlanHttpResponse = ChatGPTPlanHttpResponse(
        200,
        ChatGPTPlanProtocolTest.sse(
            JSONObject().put("type", "response.completed").put(
                "response",
                JSONObject().put(
                    "output",
                    org.json.JSONArray().put(
                        JSONObject().put("type", "message").put(
                            "content", org.json.JSONArray().put(JSONObject().put("type", "output_text").put("text", text))
                        )
                    )
                )
            ).toString()
        )
    )

    private fun ok(body: String) = TranslationHttpResponse(200, body)

    private fun chat(content: String, usage: String? = null): String =
        """{"choices":[{"message":{"role":"assistant","content":${JSONObject.quote(content)}}}]""" +
            (usage?.let { ""","usage":$it""" } ?: "") + "}"

    private class RecordingSink : AIUsageSink {
        val records = mutableListOf<AIUsageRecord>()
        override fun record(record: AIUsageRecord) {
            records += record
        }
    }

    private class Sent(val url: String, val headers: Map<String, String>, val body: String)

    /** Answers in turn; an answer that is an exception is thrown instead. */
    private class Scripted(vararg answers: Any) : TranslationHttpTransport {
        private val queue = answers.toMutableList()
        val sent = mutableListOf<Sent>()

        override suspend fun post(url: String, headers: Map<String, String>, body: String): TranslationHttpResponse {
            sent += Sent(url, headers, body)
            val next = queue.removeAt(0)
            if (next is Throwable) throw next
            return next as TranslationHttpResponse
        }
    }
}
