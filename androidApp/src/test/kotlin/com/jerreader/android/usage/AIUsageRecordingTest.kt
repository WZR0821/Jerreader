package com.jerreader.android.usage

import com.jerreader.android.data.TranslationCacheDao
import com.jerreader.android.data.TranslationCacheEntity
import com.jerreader.android.translation.AIAPIStyle
import com.jerreader.android.translation.AIProviderKind
import com.jerreader.android.translation.CachedTranslationService
import com.jerreader.android.translation.DirectAIConfiguration
import com.jerreader.android.translation.DirectAIRequests
import com.jerreader.android.translation.FakePlanClient
import com.jerreader.android.translation.MemoryPlanStore
import com.jerreader.android.translation.chatgptplan.ChatGPTPlan
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanCompletion
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanCredential
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanHttpResponse
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanServiceFailure
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanSession
import com.jerreader.android.translation.ModelRequestRunner
import com.jerreader.android.translation.TranslationCacheRepository
import com.jerreader.android.translation.TranslationHttpResponse
import com.jerreader.android.translation.TranslationHttpTransport
import com.jerreader.android.translation.TranslationServiceConfiguration
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.AIChatMessage
import com.jerreader.shared.translation.AIChatRole
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.AIUsage
import com.jerreader.shared.translation.AIUsageEstimator
import com.jerreader.shared.translation.StreamingTranslationService
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationPreferences
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import java.io.IOException
import java.net.SocketTimeoutException
import java.lang.reflect.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.9.0 AI 用量: every HTTP request that is sent leaves exactly one record, however it ends; a
 * retry is a request of its own; an answer from the local cache is not a request. The real
 * request code ([ModelRequestRunner]) runs against a scripted transport, so no request leaves
 * the device.
 */
class AIUsageRecordingTest {
    private val sink = RecordingSink()
    private val meter = AIUsageMeter(sink = { sink }, clock = { 1_800_000_000_000L })

    private val direct = DirectAIConfiguration(
        kind = AIProviderKind.DEEPSEEK,
        displayName = "DeepSeek",
        endpoint = "https://api.deepseek.com/chat/completions",
        model = "deepseek-flash",
        apiKey = "test-key",
        style = AIAPIStyle.CHAT_COMPLETIONS,
        reasoning = null,
        providerId = "deepSeek"
    )

    private fun configuration(retry: Boolean = false) = TranslationServiceConfiguration(
        preferences = TranslationPreferences(providerMode = TranslationProviderMode.DIRECT_API, automaticRetryEnabled = retry),
        endpoint = direct.endpoint,
        model = direct.model,
        credential = direct.apiKey,
        direct = direct
    )

    private val messages = listOf(
        AIChatMessage(AIChatRole.SYSTEM, "Translate."),
        AIChatMessage(AIChatRole.USER, "こんにちは")
    )

    private fun streamed() = DirectAIRequests.prepared(direct, messages, quick = true, stream = true)

    private fun whole() = DirectAIRequests.prepared(direct, messages, quick = true, stream = false)

    private fun stream(vararg events: String) = events.joinToString("\n\n") { "data: $it" } + "\n\ndata: [DONE]\n"

    private fun runner(vararg answers: Any) = ModelRequestRunner(ScriptedTransport(*answers), meter)

    @Test fun googleArrayRefusalRetainsTheReasonButNeverEchoesTheInput() {
        val body = """[{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"Thinking level MINIMAL unsupported, Bearer private_echo"}}]"""
        val error = runner().providerFailure(TranslationHttpResponse(400, body))
        assertTrue(error.detail.contains("INVALID_ARGUMENT"))
        assertTrue(error.detail.contains("MINIMAL"))
        assertFalse(error.detail.contains("private_echo"))
    }

    @Test fun aStreamThatReportsUsageIsCountedAsReported() = runBlocking<Unit> {
        val body = stream(
            """{"choices":[{"index":0,"delta":{"content":"你好"}}]}""",
            """{"choices":[{"index":0,"delta":{"content":""},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":8,""" +
                """"prompt_tokens_details":{"cached_tokens":4},"completion_tokens_details":{"reasoning_tokens":3}}}"""
        )
        val answer = withContext(AIUsageFeature(AIFeature.TRANSLATE)) {
            runner(ok(body)).streaming(configuration(), streamed(), isExplanation = false) {}
        }
        assertEquals("你好", answer.text)
        assertEquals(AIUsage(10, 8, 4, 3), answer.usage)
        val record = sink.records.single()
        assertEquals(AIUsage(10, 8, 4, 3), record.usage)
        assertFalse(record.estimated)
        assertTrue(record.success)
        assertEquals(AIFeature.TRANSLATE, record.feature)
        assertEquals(AIUsageTarget("deepSeek", "DeepSeek", "deepseek-flash"), record.target)
        assertEquals(1_800_000_000_000L, record.timeMillis)
    }

    @Test fun aSuccessWithoutUsageIsEstimatedAndMarked() = runBlocking<Unit> {
        val body = stream("""{"choices":[{"index":0,"delta":{"content":"你好"},"finish_reason":"stop"}]}""")
        val prepared = streamed()
        runner(ok(body)).streaming(configuration(), prepared, isExplanation = false) {}
        val record = sink.records.single()
        assertTrue(record.success)
        assertTrue(record.estimated)
        // The estimate counts every text part sent, joined with nothing between them.
        assertEquals("Translate.こんにちは", prepared.inputText)
        assertEquals(AIUsageEstimator.tokens("Translate.こんにちは"), record.usage.inputTokens)
        assertEquals(AIUsageEstimator.tokens("你好"), record.usage.outputTokens)
        assertNull(record.usage.cachedInputTokens)
        // Nobody declared a feature.
        assertEquals(AIFeature.OTHER, record.feature)
    }

    @Test fun aRefusalIsACountedFailureWithNoTokensAndNothingEstimated() = runBlocking<Unit> {
        val failure = runCatching {
            runner(TranslationHttpResponse(401, """{"error":{"message":"bad key"}}"""))
                .streaming(configuration(), streamed(), isExplanation = false) {}
        }.exceptionOrNull()
        assertTrue(failure is TranslationFailure.ProviderRejected)
        val record = sink.records.single()
        assertFalse(record.success)
        // A rejected request is not billed: zero tokens, and not marked as an estimate.
        assertFalse(record.estimated)
        assertEquals(AIUsage(inputTokens = 0, outputTokens = 0), record.usage)
    }

    @Test fun aRefusedWholeRequestIsCountedTheSame() = runBlocking<Unit> {
        val failure = runCatching {
            runner(TranslationHttpResponse(429, """{"error":{"code":"rate_limit_exceeded"}}"""))
                .text(configuration(), whole(), isExplanation = false)
        }.exceptionOrNull()
        assertTrue(failure is TranslationFailure.ProviderRejected)
        val record = sink.records.single()
        assertFalse(record.success)
        assertFalse(record.estimated)
        assertEquals(AIUsage(inputTokens = 0, outputTokens = 0), record.usage)
    }

    @Test fun aRetryIsARequestOfItsOwn() = runBlocking<Unit> {
        val good = stream("""{"choices":[{"index":0,"delta":{"content":"好"},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":1}}""")
        val answer = runner(TranslationHttpResponse(503, "busy"), ok(good))
            .streaming(configuration(retry = true), streamed(), isExplanation = false) {}
        assertEquals("好", answer.text)
        assertEquals(2, sink.records.size)
        assertFalse(sink.records[0].success)
        assertFalse(sink.records[0].estimated)
        assertEquals(AIUsage(inputTokens = 0, outputTokens = 0), sink.records[0].usage)
        assertTrue(sink.records[1].success)
        assertEquals(AIUsage(5, 1), sink.records[1].usage)
    }

    @Test fun aWholeAnswerIsCountedToo() = runBlocking<Unit> {
        val body = """{"choices":[{"message":{"role":"assistant","content":"你好"}}],"usage":{"prompt_tokens":12,"completion_tokens":2,"prompt_cache_hit_tokens":6}}"""
        val answer = runner(ok(body)).text(configuration(), whole(), isExplanation = false)
        assertEquals("你好", answer.text)
        assertEquals(AIUsage(12, 2, 6, null), answer.usage)
        val record = sink.records.single()
        assertEquals(AIUsage(12, 2, 6, null), record.usage)
        assertFalse(record.estimated)
        assertTrue(record.success)
    }

    @Test fun aStreamThatBrokeKeepsTheTextItShowedForTheEstimate() = runBlocking<Unit> {
        // No finish reason and no [DONE]: the stream ended in the middle.
        val cut = "data: " + """{"choices":[{"index":0,"delta":{"content":"今日は"}}]}""" + "\n"
        val failure = runCatching {
            runner(ok(cut)).streaming(configuration(), streamed(), isExplanation = false) {}
        }.exceptionOrNull()
        assertEquals(TranslationFailure.ServiceUnavailable, failure)
        val record = sink.records.single()
        assertFalse(record.success)
        assertEquals(AIUsageEstimator.tokens("今日は"), record.usage.outputTokens)
    }

    @Test fun aCancelledRequestIsCountedAndStaysCancelled() = runBlocking<Unit> {
        val stopped = ScriptedTransport(CancellationException("stop"))
        val failure = runCatching {
            ModelRequestRunner(stopped, meter).text(configuration(), whole(), isExplanation = false)
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertFalse(sink.records.single().success)
        assertTrue(sink.records.single().cancelled)
    }

    @Test fun aCancelledCredentialLookupCannotCreateAnUnsentRequest() = runBlocking<Unit> {
        val target = AIUsageTarget("plan", "Plan", "m")
        val failure = runCatching {
            meter.track<Unit>(target, "synthetic") {
                it.awaitingCredentials()
                throw CancellationException("cancelled before send")
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertTrue(sink.records.isEmpty())
        runCatching {
            meter.track<Unit>(target, "synthetic") {
                it.recordRefusedRequest()
                it.awaitingCredentials()
                throw IOException("refresh rejected")
            }
        }
        assertEquals(1, sink.records.size)
        assertFalse(sink.records.single().success)
        assertEquals(0, sink.records.single().usage.inputTokens)
    }

    @Test fun aFailingSinkNeverBreaksTheRequest() = runBlocking<Unit> {
        val broken = AIUsageMeter(sink = { AIUsageSink { throw IOException("disk full") } })
        val body = """{"choices":[{"message":{"role":"assistant","content":"你好"}}]}"""
        val answer = ModelRequestRunner(ScriptedTransport(ok(body)), broken).text(configuration(), whole(), isExplanation = false)
        assertEquals("你好", answer.text)
    }

    @Test fun aNestedCallKeepsTheFeatureItsCallerDeclared() = runBlocking<Unit> {
        withContext(AIUsageFeature(AIFeature.PAGE_TRANSLATE)) {
            declaringAIFeature(AIFeature.TRANSLATE) {
                runner(ok("""{"choices":[{"message":{"content":"好"}}]}""")).text(configuration(), whole(), isExplanation = false)
            }
        }
        assertEquals(AIFeature.PAGE_TRANSLATE, sink.records.single().feature)
    }

    @Test fun anAnswerFromTheLocalCacheIsNotARequest() = runBlocking<Unit> {
        val rows = mutableMapOf<String, TranslationCacheEntity>()
        val dao = Proxy.newProxyInstance(
            TranslationCacheDao::class.java.classLoader,
            arrayOf(TranslationCacheDao::class.java)
        ) { _, method, args ->
            when (method.name) {
                "cache" -> rows[args[0] as String]
                "upsert" -> {
                    val value = args[0] as TranslationCacheEntity
                    rows[value.cacheKey] = value
                    Unit
                }
                "touch" -> Unit
                "delete" -> {
                    rows.remove(args[0] as String)
                    Unit
                }
                else -> error("Unexpected DAO call: ${method.name}")
            }
        } as TranslationCacheDao
        val body = stream("""{"choices":[{"index":0,"delta":{"content":"你好"},"finish_reason":"stop"}],"usage":{"prompt_tokens":3,"completion_tokens":1}}""")
        val runner = ModelRequestRunner(ScriptedTransport(ok(body)), meter)
        var sent = 0
        val delegate = object : StreamingTranslationService {
            override val identifier = "metered"
            override suspend fun translate(request: TranslationRequest): TranslationResult = translateStreaming(request) {}
            override suspend fun translateStreaming(request: TranslationRequest, onPartial: (String) -> Unit): TranslationResult {
                sent++
                val answer = withContext(AIUsageFeature(AIFeature.TRANSLATE)) {
                    runner.streaming(configuration(), streamed(), isExplanation = false, onPartial = onPartial)
                }
                return TranslationResult(answer.text, LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "metered", usage = answer.usage)
            }
        }
        val service = CachedTranslationService(
            delegate = delegate,
            cache = TranslationCacheRepository(dao),
            translationNamespaceBase = { "test" },
            explanationNamespaceBase = { "test" },
            cachedAnswerSource = { _, _, _ -> AIAnswerSource("deepseek-flash", isAIModel = true) }
        )
        val request = TranslationRequest("こんにちは", LanguageCode.JAPANESE)
        assertFalse(service.translateStreaming(request) {}.isFromCache)
        assertEquals(1, sink.records.size)
        // The second time the cache answers: nothing is sent, nothing is counted.
        assertTrue(service.translateStreaming(request) {}.isFromCache)
        assertEquals(1, sent)
        assertEquals(1, sink.records.size)
    }

    // A 2xx answer that ends at a length limit is a success: its text was received and used.
    @Test fun aChatAnswerCutAtTheLengthLimitIsASuccess() = runBlocking<Unit> {
        val body = stream(
            """{"choices":[{"index":0,"delta":{"content":"今日は"}}]}""",
            """{"choices":[{"index":0,"delta":{},"finish_reason":"length"}],"usage":{"prompt_tokens":11,"completion_tokens":3}}"""
        )
        val failure = runCatching {
            runner(ok(body)).streaming(configuration(), streamed(), isExplanation = false) {}
        }.exceptionOrNull()
        // The translation itself still fails: the answer is not whole.
        assertEquals(TranslationFailure.ServiceUnavailable, failure)
        val record = sink.records.single()
        assertTrue(record.success)
        assertFalse(record.estimated)
        assertEquals(AIUsage(11, 3), record.usage)
    }

    @Test fun aResponsesAnswerThatIsIncompleteIsASuccess() = runBlocking<Unit> {
        val responses = direct.copy(
            kind = AIProviderKind.OPENAI,
            endpoint = "https://api.openai.com/v1/responses",
            style = AIAPIStyle.RESPONSES,
            providerId = "openAI"
        )
        val configuration = configuration().copy(direct = responses, endpoint = responses.endpoint)
        val prepared = DirectAIRequests.prepared(responses, messages, quick = true, stream = true)
        val body = stream(
            """{"type":"response.output_text.delta","delta":"今日は"}""",
            """{"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"},"usage":{"input_tokens":7,"output_tokens":9}}}"""
        )
        val failure = runCatching {
            runner(ok(body)).streaming(configuration, prepared, isExplanation = false) {}
        }.exceptionOrNull()
        assertEquals(TranslationFailure.ServiceUnavailable, failure)
        val record = sink.records.single()
        assertTrue(record.success)
        assertFalse(record.estimated)
        assertEquals(AIUsage(7, 9), record.usage)
    }

    @Test fun anAnthropicAnswerCutAtMaxTokensIsASuccess() = runBlocking<Unit> {
        val anthropic = direct.copy(
            kind = AIProviderKind.ANTHROPIC,
            endpoint = "https://api.anthropic.com/v1/messages",
            style = AIAPIStyle.ANTHROPIC_MESSAGES,
            providerId = "anthropic"
        )
        val configuration = configuration().copy(direct = anthropic, endpoint = anthropic.endpoint)
        val prepared = DirectAIRequests.prepared(anthropic, messages, quick = true, stream = true)
        val body = stream(
            """{"type":"message_start","message":{"usage":{"input_tokens":5,"cache_creation_input_tokens":0,"cache_read_input_tokens":2,"output_tokens":1}}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"今日は"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"max_tokens"},"usage":{"output_tokens":12}}""",
            """{"type":"message_stop"}"""
        )
        val failure = runCatching {
            runner(ok(body)).streaming(configuration, prepared, isExplanation = false) {}
        }.exceptionOrNull()
        assertEquals(TranslationFailure.ServiceUnavailable, failure)
        val record = sink.records.single()
        assertTrue(record.success)
        assertFalse(record.estimated)
        assertEquals(7, record.usage.inputTokens)
        assertEquals(12, record.usage.outputTokens)
    }

    // A 2xx stream that breaks, times out or is cancelled is a failure; what it reported is kept
    // and the side it did not report is estimated from the text.
    @Test fun aBrokenStreamKeepsWhatItReportedAndEstimatesTheRest() = runBlocking<Unit> {
        val cut = "data: " + """{"choices":[{"index":0,"delta":{"content":"今日は"}}]}""" + "\n\n" +
            "data: " + """{"choices":[],"usage":{"prompt_tokens":9}}""" + "\n"
        val failure = runCatching {
            runner(ok(cut)).streaming(configuration(), streamed(), isExplanation = false) {}
        }.exceptionOrNull()
        assertEquals(TranslationFailure.ServiceUnavailable, failure)
        val record = sink.records.single()
        assertFalse(record.success)
        assertTrue(record.estimated)
        assertEquals(9, record.usage.inputTokens)
        assertEquals(AIUsageEstimator.tokens("今日は"), record.usage.outputTokens)
    }

    @Test fun aBrokenStreamThatReportedBothSidesIsNotAnEstimate() = runBlocking<Unit> {
        val cut = "data: " + """{"choices":[{"index":0,"delta":{"content":"今日は"}}],"usage":{"prompt_tokens":9,"completion_tokens":2}}""" + "\n"
        runCatching { runner(ok(cut)).streaming(configuration(), streamed(), isExplanation = false) {} }
        val record = sink.records.single()
        assertFalse(record.success)
        assertFalse(record.estimated)
        assertEquals(AIUsage(9, 2), record.usage)
    }

    @Test fun aStreamThatTimesOutAfterItStartedIsAFailureEstimatedFromTheTextSoFar() = runBlocking<Unit> {
        val transport = object : TranslationHttpTransport {
            override suspend fun post(url: String, headers: Map<String, String>, body: String): TranslationHttpResponse =
                error("streamed")

            override suspend fun postStreaming(
                url: String,
                headers: Map<String, String>,
                body: String,
                onLine: (String) -> Unit
            ): TranslationHttpResponse {
                onLine("data: " + """{"choices":[{"index":0,"delta":{"content":"今日は"}}]}""")
                onLine("")
                throw SocketTimeoutException("read timed out")
            }
        }
        val failure = runCatching {
            ModelRequestRunner(transport, meter).streaming(configuration(), streamed(), isExplanation = false) {}
        }.exceptionOrNull()
        assertEquals(TranslationFailure.ServiceUnavailable, failure)
        val record = sink.records.single()
        assertFalse(record.success)
        assertTrue(record.estimated)
        assertEquals(AIUsageEstimator.tokens("Translate.こんにちは"), record.usage.inputTokens)
        assertEquals(AIUsageEstimator.tokens("今日は"), record.usage.outputTokens)
    }

    @Test fun aStreamCancelledAfterItStartedIsAFailureThatKeepsItsUsage() = runBlocking<Unit> {
        val transport = object : TranslationHttpTransport {
            override suspend fun post(url: String, headers: Map<String, String>, body: String): TranslationHttpResponse =
                error("streamed")

            override suspend fun postStreaming(
                url: String,
                headers: Map<String, String>,
                body: String,
                onLine: (String) -> Unit
            ): TranslationHttpResponse {
                onLine("data: " + """{"choices":[{"index":0,"delta":{"content":"今日は"}}],"usage":{"prompt_tokens":6}}""")
                onLine("")
                throw CancellationException("stop")
            }
        }
        val failure = runCatching {
            ModelRequestRunner(transport, meter).streaming(configuration(), streamed(), isExplanation = false) {}
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        val record = sink.records.single()
        assertFalse(record.success)
        assertTrue(record.estimated)
        assertEquals(6, record.usage.inputTokens)
        assertEquals(AIUsageEstimator.tokens("今日は"), record.usage.outputTokens)
    }

    // The ChatGPT plan: a 401 is answered with a fresh token and the request sent again. Both
    // requests were sent, so each is a record: the refused one a failure with no tokens.
    @Test fun thePlansResendAfterARefreshedTokenIsARecordOfItsOwn() = runBlocking<Unit> {
        val completedBody = ChatGPTPlanHttpResponse(
            200,
            "data: " + """{"type":"response.completed","response":{"output":[{"type":"message","content":[{"type":"output_text","text":"好"}]}],"usage":{"input_tokens":20,"output_tokens":4}}}""" + "\n\n"
        )
        for (streaming in listOf(false, true)) {
            sink.records.clear()
            val client = FakePlanClient { request ->
                when {
                    request.url == ChatGPTPlan.TOKEN_URL ->
                        ChatGPTPlanHttpResponse(200, """{"access_token":"access-2","refresh_token":"refresh-2"}""")
                    request.headers["Authorization"] == "Bearer access-1" -> ChatGPTPlanHttpResponse(401, "")
                    else -> completedBody
                }
            }
            val completion = ChatGPTPlanCompletion(ChatGPTPlanSession(MemoryPlanStore(credential()), client, now = { 1_800_000_000_000L }))
            val plan = direct.copy(
                kind = AIProviderKind.CHATGPT_PLAN,
                endpoint = ChatGPTPlan.RESPONSES_URL,
                style = AIAPIStyle.RESPONSES,
                providerId = "chatGPTPlan"
            )
            val text = withContext(AIUsageFeature(AIFeature.EXPLAIN)) {
                meter.track(AIUsageTarget("chatGPTPlan", "ChatGPT 套餐", plan.model), "Translate.こんにちは") { counted ->
                    val answer = if (streaming) {
                        completion.completeStreaming(plan, "Translate.", listOf("user" to "こんにちは"), true, counted) {}.text
                    } else {
                        completion.complete(plan, "Translate.", "こんにちは", true, counted)
                    }
                    counted.succeeded = true
                    answer
                }
            }
            assertEquals("好", text)
            assertEquals("streaming=$streaming", 2, sink.records.size)
            val refused = sink.records[0]
            assertFalse(refused.success)
            assertFalse(refused.estimated)
            assertEquals(AIUsage(inputTokens = 0, outputTokens = 0), refused.usage)
            assertEquals(AIFeature.EXPLAIN, refused.feature)
            val sent = sink.records[1]
            assertTrue(sent.success)
            assertFalse(sent.estimated)
            assertEquals(AIUsage(20, 4), sent.usage)
        }
    }

    @Test fun aPlanRefusalThatIsNotAnExpiredTokenIsOneFailureWithNoTokens() = runBlocking<Unit> {
        val client = FakePlanClient { ChatGPTPlanHttpResponse(429, """{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}""") }
        val completion = ChatGPTPlanCompletion(ChatGPTPlanSession(MemoryPlanStore(credential()), client, now = { 1_800_000_000_000L }))
        val plan = direct.copy(kind = AIProviderKind.CHATGPT_PLAN, endpoint = ChatGPTPlan.RESPONSES_URL, style = AIAPIStyle.RESPONSES)
        val failure = runCatching {
            meter.track(AIUsageTarget("chatGPTPlan", "ChatGPT 套餐", plan.model), "Translate.") { counted ->
                completion.complete(plan, "Translate.", "こんにちは", true, counted)
            }
        }.exceptionOrNull()
        assertTrue(failure is ChatGPTPlanServiceFailure.UsageLimitReached)
        val record = sink.records.single()
        assertFalse(record.success)
        assertFalse(record.estimated)
        assertEquals(AIUsage(inputTokens = 0, outputTokens = 0), record.usage)
    }

    @Test fun aPlanAnswerCutAtItsLimitIsASuccess() = runBlocking<Unit> {
        val client = FakePlanClient {
            ChatGPTPlanHttpResponse(
                200,
                "data: " + """{"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"},"usage":{"input_tokens":8,"output_tokens":6}}}""" + "\n\n"
            )
        }
        val completion = ChatGPTPlanCompletion(ChatGPTPlanSession(MemoryPlanStore(credential()), client, now = { 1_800_000_000_000L }))
        val plan = direct.copy(kind = AIProviderKind.CHATGPT_PLAN, endpoint = ChatGPTPlan.RESPONSES_URL, style = AIAPIStyle.RESPONSES)
        val failure = runCatching {
            meter.track(AIUsageTarget("chatGPTPlan", "ChatGPT 套餐", plan.model), "Translate.") { counted ->
                completion.complete(plan, "Translate.", "こんにちは", true, counted)
            }
        }.exceptionOrNull()
        assertTrue(failure is ChatGPTPlanServiceFailure.ResultNotFound)
        val record = sink.records.single()
        assertTrue(record.success)
        assertEquals(AIUsage(8, 6), record.usage)
    }

    private fun credential() = ChatGPTPlanCredential(
        clientID = "app_saved",
        accessToken = "access-1",
        refreshToken = "refresh-1",
        expiresAtMillis = 1_800_000_000_000L + 3_600_000,
        email = null,
        planType = "plus",
        signedInAtMillis = 1_800_000_000_000L
    )

    private fun ok(body: String) = TranslationHttpResponse(200, body)

    private class RecordingSink : AIUsageSink {
        val records = mutableListOf<AIUsageRecord>()
        override fun record(record: AIUsageRecord) {
            records += record
        }
    }

    /** Answers in turn; an answer that is an exception is thrown instead. */
    private class ScriptedTransport(vararg answers: Any) : TranslationHttpTransport {
        private val queue = answers.toMutableList()

        override suspend fun post(url: String, headers: Map<String, String>, body: String): TranslationHttpResponse {
            val next = queue.removeAt(0)
            if (next is Throwable) throw next
            return next as TranslationHttpResponse
        }
    }
}
