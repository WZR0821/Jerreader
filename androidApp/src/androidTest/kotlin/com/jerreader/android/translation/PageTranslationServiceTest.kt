package com.jerreader.android.translation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanMessages
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.AIReadingActionPolicy
import com.jerreader.shared.translation.MangaPageBlockTranslation
import com.jerreader.shared.translation.MangaPageContextLine
import com.jerreader.shared.translation.MangaPageTextBlock
import com.jerreader.shared.translation.MangaPageTranslationFailure
import com.jerreader.shared.translation.MangaPageTranslationInput
import com.jerreader.shared.translation.MangaPageTranslationPlan
import com.jerreader.shared.translation.MangaPageTranslationPolicy
import com.jerreader.shared.translation.ProviderFailureDetails
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.translation.TranslationService
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.5.0 整页翻译 through the configured service, with a scripted transport
 * in place of the network: a model called directly gets the page in numbered
 * streamed requests, the AI 代理 and ML Kit one block at a time. The same
 * cases as iOS `ComicPageTranslationServiceTests`. Every store uses its own
 * preferences file, so the app's own settings are not touched.
 */
class PageTranslationServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val names = mutableListOf<String>()

    @After fun removeSettings() {
        names.forEach(context::deleteSharedPreferences)
    }

    private fun store(): AndroidTranslationSettingsStore =
        AndroidTranslationSettingsStore(context, ProviderKeyStore(), ("test_page_translation_" + UUID.randomUUID()).also(names::add))

    /** DeepSeek called directly, as the app sets it up. */
    private fun deepSeek(): AndroidTranslationSettingsStore = store().apply {
        updateProviderMode(TranslationProviderMode.DIRECT_API)
        addProvider(AIProviderEntry.preset(AIProviderKind.DEEPSEEK), "ds-key")
        changeProviders { it.activating("deepSeek") }
    }

    private fun proxy(): AndroidTranslationSettingsStore = store().apply {
        updateProviderMode(TranslationProviderMode.BACKEND_PROXY)
        updateBackendEndpoint("https://proxy.example.test/translate")
        updateBackendModel("house-model")
        updateBackendAccessToken("proxy-token")
    }

    private fun page(
        texts: List<String>,
        captions: Set<Int> = emptySet(),
        tail: List<MangaPageContextLine> = emptyList()
    ) = MangaPageTranslationInput(
        blocks = texts.mapIndexed { index, text ->
            MangaPageTextBlock(index + 1, text, isVertical = true, isCaption = (index + 1) in captions)
        },
        sourceLanguage = LanguageCode.JAPANESE,
        targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
        bookTitle = "测试漫画",
        previousPageTail = tail
    )

    // A model called directly

    @Test fun aWholePageGoesInOneStreamedRequest() = runBlocking<Unit> {
        val settings = deepSeek()
        val transport = ScriptedTransport(ok(chatStream("[1] 喂，等等！\n[2] 干什么啊\n[3] 那天夜里……")))
        val service = ConfiguredTranslationService(settings, NoDeviceTranslation(), transport)
        val input = page(
            listOf("おい、\n待てよ！", "なんだよ", "その夜……"),
            captions = setOf(3),
            tail = listOf(MangaPageContextLine("前の頁", "上一页"))
        )
        assertEquals(MangaPageTranslationPlan(MangaPageTranslationPlan.Mode.WHOLE_PAGE, 1, 3, 16), service.pageTranslationPlan(input))

        val partials = mutableListOf<MangaPageBlockTranslation>()
        val result = service.translatePage(input) { partials.addAll(it) }
        assertEquals(mapOf(1 to "喂，等等！", 2 to "干什么啊", 3 to "那天夜里……"), result.translations)
        assertTrue(result.missing.isEmpty())
        assertEquals(1, result.requestCount)
        assertEquals(service.pageTranslationIdentity(), result.providerVersion)
        // Handed on while the answer streamed, a block at a time.
        assertEquals(listOf(1, 2, 3), partials.map { it.number })

        val call = transport.calls.single()
        assertEquals("https://api.deepseek.com/chat/completions", call.url)
        val body = JSONObject(call.body)
        assertTrue(body.getBoolean("stream"))
        // The least thinking: DeepSeek's is turned off, as for a translation.
        assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        val messages = body.getJSONArray("messages")
        val system = messages.getJSONObject(0)
        assertEquals("system", system.getString("role"))
        assertTrue(system.getString("content").startsWith("你是漫画翻译。"))
        assertTrue(system.getString("content").endsWith(AIReadingActionPolicy.GUARD))
        val user = messages.getJSONObject(1).getString("content")
        assertTrue(user, listOf("测试漫画", "前の頁", "上一页", "<context>").none { it in user })
        assertTrue(user, user.contains("其中 [3] 是旁白或说明框，其余是对白。"))
        assertTrue(user, user.endsWith("[1] おい、待てよ！\n[2] なんだよ\n[3] その夜……"))
    }

    @Test fun aMissingNumberKeepsItsBlockInTheOriginal() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok(chatStream("[1] 甲\n[2] 乙\n[4] 丁")))
        val service = ConfiguredTranslationService(deepSeek(), NoDeviceTranslation(), transport)
        val result = service.translatePage(page(listOf("あ", "い", "う", "え")), null)
        assertEquals(mapOf(1 to "甲", 2 to "乙", 4 to "丁"), result.translations)
        assertEquals(listOf(3), result.missing)
    }

    @Test fun anAnswerWithoutNumbersIsAskedOnceMore() = runBlocking<Unit> {
        val retried = ScriptedTransport(ok(chatStream("以下是译文：甲乙丙")), ok(chatStream("[1] 甲\n[2] 乙\n[3] 丙")))
        val result = ConfiguredTranslationService(deepSeek(), NoDeviceTranslation(), retried)
            .translatePage(page(listOf("あ", "い", "う")), null)
        assertEquals(3, result.translations.size)
        assertEquals(2, result.requestCount)
        assertEquals(retried.calls[0].body, retried.calls[1].body)

        // Twice: 格式不符, which the reader may retry; it does not stop continuous translation.
        val twice = ScriptedTransport(ok(chatStream("甲乙丙")), ok(chatStream("[1] 甲\n丙")))
        val service = ConfiguredTranslationService(deepSeek(), NoDeviceTranslation(), twice)
        val failure = runCatching { service.translatePage(page(listOf("あ", "い", "う")), null) }.exceptionOrNull()
        assertEquals(MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.FORMAT_MISMATCH), failure)
        assertFalse(service.stopsContinuousTranslation(failure!!))
        assertEquals(2, twice.calls.size)
    }

    /** Stopped at the length limit, or the stream dropped: the rest is asked for again. */
    @Test fun aCutAnswerIsFollowedUp() = runBlocking<Unit> {
        for (cut in listOf(chatStream("[1] 甲\n[2] 乙\n[3] 丙", finish = "length"), chatStream("[1] 甲\n[2] 乙\n[3] 丙", finish = null))) {
            val transport = ScriptedTransport(ok(cut), ok(chatStream("[1] 丙丙\n[2] 丁")))
            val partials = mutableListOf<MangaPageBlockTranslation>()
            val result = ConfiguredTranslationService(deepSeek(), NoDeviceTranslation(), transport)
                .translatePage(page(listOf("あ", "い", "う", "え"))) { partials.addAll(it) }
            assertEquals(mapOf(1 to "甲", 2 to "乙", 3 to "丙丙", 4 to "丁"), result.translations)
            assertEquals(2, result.requestCount)
            assertEquals(2, transport.calls.size)
            val followUp = JSONObject(transport.calls[1].body).getJSONArray("messages").getJSONObject(1).getString("content")
            assertTrue(followUp, followUp.contains("あ\nい\n</context>"))
            assertTrue(followUp, followUp.endsWith("[1] う\n[2] え"))
            assertEquals(listOf(1, 2, 3, 4), partials.map { it.number })
        }
    }

    @Test fun refusalsReachTheCaller() = runBlocking<Unit> {
        val refused = ScriptedTransport(TranslationHttpResponse(401, """{"error":{"message":"Authentication Fails"}}"""))
        val failure = runCatching {
            ConfiguredTranslationService(deepSeek(), NoDeviceTranslation(), refused).translatePage(page(listOf("あ")), null)
        }.exceptionOrNull()
        // Provider messages can echo user text or credentials. Only expose the status
        // while preserving the structured cause for the page translation policy.
        assertEquals(TranslationFailure.ProviderRejected("翻译服务返回 HTTP 401。"), failure)
        assertEquals(401, (failure?.cause as? ProviderFailureDetails)?.statusCode)
        assertEquals("A refusal is not retried", 1, refused.calls.size)
        // A refused key stops continuous translation, as on iOS (2.5.0).
        assertTrue(MangaPageTranslationPolicy.stopsContinuousTranslation(failure!!))
        assertEquals("auth", MangaPageTranslationPolicy.failureCategory(failure))

        // A server error is tried once more, then reaches the caller.
        val down = ScriptedTransport(TranslationHttpResponse(503, "{}"), TranslationHttpResponse(503, "{}"))
        val unavailable = runCatching {
            ConfiguredTranslationService(deepSeek(), NoDeviceTranslation(), down).translatePage(page(listOf("あ")), null)
        }.exceptionOrNull()
        assertEquals(TranslationFailure.ProviderRejected("翻译服务返回 HTTP 503。"), unavailable)
        assertEquals(503, (unavailable?.cause as? ProviderFailureDetails)?.statusCode)
        assertEquals(2, down.calls.size)
        assertFalse(MangaPageTranslationPolicy.stopsContinuousTranslation(unavailable!!))
        assertEquals("unavailable", MangaPageTranslationPolicy.failureCategory(unavailable))
    }

    /** A used-up balance, quota or rate (2.5.0): not retried, and it stops continuous translation. */
    @Test fun aUsedUpBalanceOrRateStopsContinuousTranslation() = runBlocking<Unit> {
        val replies = listOf(
            TranslationHttpResponse(402, """{"error":{"message":"Insufficient Balance","type":"unknown_error","code":"invalid_request_error"}}"""),
            TranslationHttpResponse(429, """{"error":{"message":"You exceeded your current quota.","type":"insufficient_quota","code":"insufficient_quota"}}"""),
            TranslationHttpResponse(429, "{}"),
            TranslationHttpResponse(400, """{"error":{"message":"Billing is not active.","code":"billing_not_active"}}""")
        )
        for (reply in replies) {
            val transport = ScriptedTransport(reply)
            val service = ConfiguredTranslationService(deepSeek(), NoDeviceTranslation(), transport)
            val failure = runCatching { service.translatePage(page(listOf("あ")), null) }.exceptionOrNull()
            assertTrue("got $failure", failure is TranslationFailure.ProviderRejected)
            assertTrue("${reply.statusCode} stops", service.stopsContinuousTranslation(failure!!))
            assertEquals("quota", MangaPageTranslationPolicy.failureCategory(failure))
            assertEquals("${reply.statusCode} is not retried", 1, transport.calls.size)
        }
    }

    /** A later batch refused (2.5.0): the first batch's blocks are kept, with the refusal as the failure. */
    @Test fun aRefusalAfterTheFirstBatchKeepsItsBlocks() = runBlocking<Unit> {
        val texts = (1..32).map { "第${it}句" }
        val first = (1..30).joinToString("\n") { "[$it] 句$it" }
        val transport = ScriptedTransport(ok(chatStream(first)), TranslationHttpResponse(429, "{}"))
        val service = ConfiguredTranslationService(deepSeek(), NoDeviceTranslation(), transport)
        val result = service.translatePage(page(texts), null)
        assertEquals(30, result.translations.size)
        assertEquals(listOf(31, 32), result.missing)
        assertEquals(2, result.requestCount)
        val failure = result.failure
        assertTrue("got $failure", failure is TranslationFailure.ProviderRejected)
        assertTrue(service.stopsContinuousTranslation(failure!!))
        assertEquals("quota", MangaPageTranslationPolicy.failureCategory(failure))
    }

    @Test fun whatStopsContinuousTranslation() = runBlocking<Unit> {
        // No key: nothing is sent, and continuous translation stops.
        val transport = ScriptedTransport()
        val settings = store().apply { updateProviderMode(TranslationProviderMode.DIRECT_API) }
        val service = ConfiguredTranslationService(settings, NoDeviceTranslation(), transport)
        val failure = runCatching { service.translatePage(page(listOf("あ")), null) }.exceptionOrNull()
        assertEquals(TranslationFailure.AIModelNotReady, failure)
        assertTrue(service.stopsContinuousTranslation(failure!!))
        assertTrue(transport.calls.isEmpty())

        // The ChatGPT plan out of quota or signed out stops it too.
        assertTrue(service.stopsContinuousTranslation(TranslationFailure.ProviderRejected(ChatGPTPlanMessages.USAGE_LIMIT_TRANSLATION)))
        assertTrue(service.stopsContinuousTranslation(TranslationFailure.ProviderRejected(ChatGPTPlanMessages.SIGN_IN_TRANSLATION)))
        // A passing failure or a cut answer fails only its page.
        assertFalse(service.stopsContinuousTranslation(TranslationFailure.ServiceUnavailable))
        assertFalse(service.stopsContinuousTranslation(MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.CUT_SHORT)))
    }

    // One block at a time

    @Test fun theProxyTranslatesBlockByBlockWithThePageAsContext() = runBlocking<Unit> {
        val transport = ScriptedTransport()
        transport.answer = { body ->
            val text = JSONObject(body).getString("text")
            if (text == "なんだよ") {
                TranslationHttpResponse(503, "{}")
            } else {
                TranslationHttpResponse(200, JSONObject().put("translatedText", "译:$text").toString())
            }
        }
        val settings = proxy()
        val service = ConfiguredTranslationService(settings, NoDeviceTranslation(), transport)
        val input = page(listOf("おい、\n待てよ！", "なんだよ", "その夜……"))
        val plan = service.pageTranslationPlan(input)
        assertEquals(MangaPageTranslationPlan.Mode.PER_BLOCK, plan.mode)
        assertEquals(3, plan.requestCount)

        val result = service.translatePage(input, null)
        assertEquals(mapOf(1 to "译:おい、待てよ！", 3 to "译:その夜……"), result.translations)
        assertEquals("A block the proxy could not translate keeps its original", listOf(2), result.missing)
        assertEquals(3, result.requestCount)
        assertEquals("AI 代理", result.providerIdentifier)
        // The passing failure of the block left out is the page's failure.
        assertEquals(TranslationFailure.ProviderRejected("翻译服务返回 HTTP 503。"), result.failure)
        // The block that failed was tried twice, as any proxy request.
        assertEquals(4, transport.calls.size)
        transport.calls.forEach { call ->
            assertEquals("https://proxy.example.test/translate", call.url)
            assertEquals("おい、待てよ！ なんだよ その夜……", JSONObject(call.body).getString("context"))
        }

        // Every block refused: the refusal reaches the caller.
        val refusing = ScriptedTransport()
        refusing.answer = { TranslationHttpResponse(401, "{}") }
        val failure = runCatching {
            ConfiguredTranslationService(settings, NoDeviceTranslation(), refusing).translatePage(input, null)
        }.exceptionOrNull()
        assertTrue("got $failure", failure is TranslationFailure.ProviderRejected)
        assertEquals("A refused proxy is asked once", 1, refusing.calls.size)

        // Out of quota after a block (2.5.0): that block is kept and nothing more is sent.
        val limited = ScriptedTransport()
        limited.answer = { body ->
            if (JSONObject(body).getString("text") == "なんだよ") {
                TranslationHttpResponse(429, "{}")
            } else {
                TranslationHttpResponse(200, JSONObject().put("translatedText", "译").toString())
            }
        }
        val kept = ConfiguredTranslationService(settings, NoDeviceTranslation(), limited).translatePage(input, null)
        assertEquals(mapOf(1 to "译"), kept.translations)
        assertEquals(listOf(2, 3), kept.missing)
        assertEquals(2, limited.calls.size)
        assertEquals("quota", MangaPageTranslationPolicy.failureCategory(kept.failure!!))
    }

    @Test fun onDeviceTranslatesBlockByBlock() = runBlocking<Unit> {
        val settings = store()
        assertEquals(TranslationProviderMode.ON_DEVICE, settings.preferences.value.providerMode)
        val transport = ScriptedTransport()
        val device = NoDeviceTranslation { request -> "本机:" + request.text }
        val service = ConfiguredTranslationService(settings, device, transport)
        val result = service.translatePage(page(listOf("おい、\n待てよ！", "なんだよ")), null)
        assertEquals(mapOf(1 to "本机:おい、待てよ！", 2 to "本机:なんだよ"), result.translations)
        assertEquals("Android 本机翻译", result.providerIdentifier)
        assertTrue(transport.calls.isEmpty())

        // A language pack that is missing stops the page at its first block.
        val missing = NoDeviceTranslation { throw TranslationFailure.LocalModelsMissing("日语") }
        val stopped = ConfiguredTranslationService(settings, missing, transport)
        val failure = runCatching { stopped.translatePage(page(listOf("あ", "い")), null) }.exceptionOrNull()
        assertTrue("got $failure", failure is TranslationFailure.LocalModelsMissing)
        assertTrue(stopped.stopsContinuousTranslation(failure!!))
        assertEquals(1, missing.calls)
    }

    @Test fun thePageIdentityFollowsTheService() {
        val settings = deepSeek()
        val service = ConfiguredTranslationService(settings, NoDeviceTranslation(), ScriptedTransport())
        val deepSeekIdentity = service.pageTranslationIdentity()
        assertEquals(24, deepSeekIdentity.length)
        assertEquals(deepSeekIdentity, service.pageTranslationIdentity())
        settings.updateProviderMode(TranslationProviderMode.ON_DEVICE)
        assertNotEquals(deepSeekIdentity, service.pageTranslationIdentity())
    }

    // Fakes

    private fun ok(body: String) = TranslationHttpResponse(200, body)

    /** An OpenAI-compatible streamed answer in pieces of three characters; [finish] null ends it without a last event. */
    private fun chatStream(text: String, finish: String? = "stop"): String = buildString {
        text.chunked(3).forEach { piece ->
            val delta = JSONObject().put("content", piece)
            val chunk = JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta)))
            append("data: ").append(chunk.toString()).append("\n\n")
        }
        if (finish != null) {
            val last = JSONObject().put("index", 0).put("delta", JSONObject()).put("finish_reason", finish)
            append("data: ").append(JSONObject().put("choices", JSONArray().put(last)).toString()).append("\n\n")
            append("data: [DONE]\n\n")
        }
    }

    /** Answers each request with the next reply, or with [answer] when set; keeps what was sent. */
    private class ScriptedTransport(vararg replies: TranslationHttpResponse) : TranslationHttpTransport {
        data class Call(val url: String, val headers: Map<String, String>, val body: String)

        private val replies = ArrayDeque(replies.toList())
        val calls = mutableListOf<Call>()
        var answer: ((String) -> TranslationHttpResponse)? = null

        override suspend fun post(url: String, headers: Map<String, String>, body: String): TranslationHttpResponse {
            calls += Call(url, headers, body)
            answer?.let { return it(body) }
            return replies.removeFirstOrNull() ?: TranslationHttpResponse(503, "{}")
        }
    }

    /** The on-device translator: refuses unless given what to answer. */
    private class NoDeviceTranslation(
        private val translating: ((TranslationRequest) -> String)? = null
    ) : TranslationService {
        override val identifier = "device"
        var calls = 0

        override suspend fun translate(request: TranslationRequest): TranslationResult {
            calls += 1
            val text = translating?.invoke(request) ?: throw TranslationFailure.ServiceUnavailable
            return TranslationResult(text, request.sourceLanguage ?: LanguageCode.JAPANESE, request.targetLanguage, "本机翻译 · 离线")
        }
    }
}
