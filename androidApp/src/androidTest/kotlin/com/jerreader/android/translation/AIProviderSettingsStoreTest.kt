package com.jerreader.android.translation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.translation.chatgptplan.ChatGPTPlan
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanAccount
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanModel
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.ContextExplanationRequest
import com.jerreader.shared.translation.ReaderEdgeMode
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationFallbackMode
import com.jerreader.shared.translation.TranslationPreferences
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.translation.TranslationService
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AI 大模型 settings as the app keeps them: what carries over from the
 * settings before providers kept lists, the translation cache identity, backups
 * without keys, and the request each format sends. Every store here uses its
 * own preferences file, so the app's own settings are not touched.
 */
class AIProviderSettingsStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val names = mutableListOf<String>()

    @After fun removeSettings() {
        names.forEach(context::deleteSharedPreferences)
    }

    private fun preferencesName(): String =
        ("test_ai_providers_" + UUID.randomUUID()).also(names::add)

    private fun store(keys: ProviderKeyStore = ProviderKeyStore(), name: String = preferencesName()) =
        AndroidTranslationSettingsStore(context, keys, name)

    @Test fun oldTapTurnSettingYieldsToAnExplicitEdgeChoiceOnReopen() {
        val name = preferencesName()
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        fun reopen() = store(name = name).preferences.value.readerEdgeMode
        assertEquals(ReaderEdgeMode.BLANK, reopen())
        for (disabled in listOf(true, false)) {
            assertTrue(prefs.edit().putBoolean("quick.disablesTapPageTurns", disabled).commit())
            assertEquals(if (disabled) ReaderEdgeMode.OFF else ReaderEdgeMode.FULL, reopen())
        }
        for (mode in ReaderEdgeMode.entries) {
            store(name = name).updateEdgeMode(mode)
            assertEquals(mode, reopen())
            assertEquals(mode != ReaderEdgeMode.FULL, prefs.getBoolean("quick.disablesTapPageTurns", false))
        }
    }

    @Test fun freshInstallKeepsTheCacheIdentityItHadBefore() {
        val settings = store()
        assertEquals(AIProviderSettings.fresh, settings.aiProviders.value)
        assertTrue(settings.keyedProviderIDs.value.isEmpty())
        val expected = listOf(
            "ON_DEVICE", "NONE",
            "DEEPSEEK", "https://api.deepseek.com/chat/completions", "deepseek-v4-flash",
            "", "",
            TranslationPreferences.DEFAULT_TRANSLATION_PROMPT,
            TranslationPreferences.DEFAULT_GRAMMAR_PROMPT
        ).joinToString("\u001F")
        assertEquals(expected, settings.cacheNamespace())
        assertEquals("DeepSeek 还没有填 API Key。", settings.directAPIConfigurationMessage())
        assertNull(settings.directConfiguration())
    }

    @Test fun oldSettingsCarryOverWithTheirKeysAndCache() {
        val name = preferencesName()
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            .putString("provider.mode", "DIRECT_API")
            .putString("direct.provider", "KIMI")
            .putString("direct.model.KIMI", "kimi-k2.6-custom")
            .commit()
        val keys = ProviderKeyStore(mutableMapOf("direct-api-KIMI" to "kimi-key", "direct-api-DEEPSEEK" to "ds-key"))
        val settings = store(keys, name)

        val providers = settings.aiProviders.value
        assertEquals("kimi", providers.activeID)
        assertEquals(listOf("deepSeek", "kimi"), providers.entries.map { it.id })
        assertEquals(setOf("deepSeek", "kimi"), settings.keyedProviderIDs.value)
        assertEquals("kimi-key", settings.apiKey("kimi"))
        val parts = settings.cacheNamespace().split("\u001F")
        assertEquals(9, parts.size)
        assertEquals(listOf("KIMI", "https://api.moonshot.cn/v1/chat/completions", "kimi-k2.6-custom"), parts.subList(2, 5))

        val direct = settings.currentServiceConfiguration().direct
        assertNotNull(direct)
        assertEquals("https://api.moonshot.cn/v1/chat/completions", direct!!.endpoint)
        assertEquals("kimi-k2.6-custom", direct.model)
        assertEquals("kimi-key", direct.apiKey)
        assertEquals(AIAPIStyle.CHAT_COMPLETIONS, direct.style)
        assertEquals("Kimi · kimi-k2.6-custom", settings.directAPIConfigurationMessage())

        // The migrated list is saved, so it reads back the same.
        assertEquals(providers, store(keys, name).aiProviders.value)
        // A key saved again moves to the provider's own account.
        settings.saveKey(" new-key ", "kimi")
        assertEquals("new-key", keys.values["direct-api-kimi"])
        assertFalse("direct-api-KIMI" in keys.values)
        assertEquals("new-key", settings.apiKey("kimi"))
    }

    @Test fun aStoredCopyOfTheOldGrammarDefaultFollowsTheNewDefault() {
        // R6-RM-3: the default is now the iOS text; an old stored default is "not customised", an edited one stays.
        val name = preferencesName()
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            .putString("grammar.prompt", TranslationPreferences.LEGACY_GRAMMAR_PROMPT).commit()
        assertEquals(TranslationPreferences.DEFAULT_GRAMMAR_PROMPT, store(name = name).preferences.value.grammarAnalysisPromptTemplate)
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putString("grammar.prompt", "我自己的讲解提示词").commit()
        assertEquals("我自己的讲解提示词", store(name = name).preferences.value.grammarAnalysisPromptTemplate)
    }

    @Test fun formatAndReasoningTakePartInTheCacheIdentity() {
        val settings = store()
        settings.saveKey("ds-key", "deepSeek")
        val plain = settings.cacheNamespace().split("\u001F")
        assertEquals(listOf("DEEPSEEK", "https://api.deepseek.com/chat/completions", "deepseek-flash"), plain.subList(2, 5))
        assertEquals(9, plain.size)

        settings.changeProviders { providers ->
            providers.updating("deepSeek") { entry ->
                entry.copy(models = entry.models.map {
                    if (it.id == entry.model) it.copy(style = AIAPIStyle.ANTHROPIC_MESSAGES, reasoning = AIReasoningEffort.HIGH) else it
                })
            }
        }
        val tuned = settings.cacheNamespace().split("\u001F")
        assertEquals("https://api.deepseek.com/messages", tuned[3])
        assertEquals(listOf("style:anthropicMessages", "reasoning:high"), tuned.drop(9))
    }

    @Test fun addingAndRemovingProvidersFollowsTheKeys() {
        val keys = ProviderKeyStore()
        val settings = store(keys)
        // The default has no key, so the new provider takes its place.
        assertTrue(settings.addProvider(AIProviderEntry.preset(AIProviderKind.ANTHROPIC), "ant-key"))
        assertEquals(listOf("anthropic"), settings.aiProviders.value.entries.map { it.id })
        assertEquals(setOf("anthropic"), settings.keyedProviderIDs.value)
        // Now a key is in use: the next one is kept beside it.
        assertFalse(settings.addProvider(AIProviderEntry.preset(AIProviderKind.OPENAI), "oa-key"))
        assertEquals("anthropic", settings.aiProviders.value.activeID)
        assertTrue(runCatching { settings.removeProvider("anthropic") }.exceptionOrNull() is AIProviderSettingsError.RemovingActiveProvider)
        assertTrue(runCatching {
            settings.addProvider(AIProviderEntry.preset(AIProviderKind.KIMI).copy(baseURL = "http://api.moonshot.cn/v1"), "k")
        }.exceptionOrNull() is AIProviderSettingsError.InvalidAddress)

        settings.saveProvider("openAI", name = "ignored", baseURL = " https://proxy.example.test/v1 ", key = "oa-key-2")
        val openAI = settings.aiProviders.value.entry("openAI")!!
        assertEquals("https://proxy.example.test/v1", openAI.baseURL)
        assertNull(openAI.name)
        assertEquals("oa-key-2", keys.values["direct-api-openAI"])

        settings.removeProvider("openAI")
        assertNull(settings.aiProviders.value.entry("openAI"))
        assertFalse("direct-api-openAI" in keys.values)
        assertEquals(setOf("anthropic"), settings.keyedProviderIDs.value)
    }

    @Test fun backupsCarryProvidersButNoKeys() {
        val source = store(ProviderKeyStore())
        source.addProvider(AIProviderEntry.preset(AIProviderKind.ANTHROPIC), "sk-ant-secret")
        source.updateProviderMode(TranslationProviderMode.DIRECT_API)
        val backup = source.backupJson()
        assertFalse(backup.toString().contains("sk-ant-secret"))
        assertNotNull(backup.optJSONObject("aiProviders"))
        assertEquals("ANTHROPIC", backup.getString("directProvider"))
        assertEquals("https://api.anthropic.com/v1/messages", backup.getString("directEndpoint"))
        assertEquals("claude-haiku-5-5", backup.getString("directModel"))

        val restored = store(ProviderKeyStore())
        restored.restoreFromBackup(JSONObject(backup.toString()))
        assertEquals(source.aiProviders.value, restored.aiProviders.value)
        assertEquals(TranslationProviderMode.DIRECT_API, restored.preferences.value.providerMode)
        assertTrue(restored.keyedProviderIDs.value.isEmpty())
        assertEquals("Claude 还没有填 API Key。", restored.directAPIConfigurationMessage())
    }

    @Test fun anOlderBackupPutsItsProviderInUse() {
        val settings = store()
        settings.restoreFromBackup(
            JSONObject()
                .put("providerMode", "DIRECT_API")
                .put("directProvider", "OPENAI")
                .put("directEndpoint", "https://api.openai.com/v1/responses")
                .put("directModel", "gpt-5.2")
        )
        val providers = settings.aiProviders.value
        assertEquals(listOf("openAI"), providers.entries.map { it.id })
        assertEquals(AIModelEntry("gpt-5.2", AIAPIStyle.RESPONSES), providers.active.activeModel)
        assertEquals(TranslationProviderMode.DIRECT_API, settings.preferences.value.providerMode)
    }

    /** 2.1.0 §7: signing in from the reader is all the AI buttons need. */
    @Test fun aSignedInPlanAnswersTheAIFeaturesWithoutChangingTranslation() {
        val settings = store()
        assertNull(settings.preferredAIProviderMode())
        assertFalse(settings.isAIFeatureConfigured())

        settings.chatGPTPlanSignedIn(ChatGPTPlanAccount("reader@example.test", "plus"), listOf(ChatGPTPlanModel("gpt-a", "GPT A")))
        // The plan is put in use; translation stays on the device.
        assertEquals(ChatGPTPlan.PROVIDER_ID, settings.aiProviders.value.activeID)
        assertEquals(TranslationProviderMode.ON_DEVICE, settings.preferences.value.providerMode)
        assertEquals(TranslationProviderMode.DIRECT_API, settings.preferredAIProviderMode())
        assertTrue(settings.isAIFeatureConfigured())
        val ai = checkNotNull(settings.aiFeatureConfiguration())
        assertEquals(AIProviderKind.CHATGPT_PLAN, ai.direct?.kind)
        assertEquals("gpt-a", ai.direct?.model)
        assertEquals("ml-kit-translate-17.0.3", settings.currentServiceConfiguration().model)
        assertEquals(settings.cacheNamespace(), settings.aiFeatureCacheNamespace())
    }

    @Test fun aSignedInPlanNotInUseStandsInForTheAIFeaturesOnly() {
        val settings = store()
        // The account's models could not be fetched at sign-in: the plan is not put in use.
        settings.chatGPTPlanSignedIn(ChatGPTPlanAccount("reader@example.test", "plus"), emptyList())
        assertEquals("deepSeek", settings.aiProviders.value.activeID)
        assertFalse(settings.isAIFeatureConfigured())
        val translation = settings.currentServiceConfiguration()

        settings.chatGPTPlanModelsRefreshed(listOf(ChatGPTPlanModel("gpt-a", "GPT A")))
        assertEquals("deepSeek", settings.aiProviders.value.activeID)
        assertNull(settings.preferredAIProviderMode())
        assertTrue(settings.isAIFeatureConfigured())
        val ai = checkNotNull(settings.aiFeatureConfiguration())
        assertEquals(AIProviderKind.CHATGPT_PLAN, ai.direct?.kind)
        assertEquals(TranslationProviderMode.DIRECT_API, ai.preferences.providerMode)
        // Translation still goes where the user chose.
        assertEquals(translation, settings.currentServiceConfiguration())
        assertEquals(TranslationProviderMode.ON_DEVICE, settings.preferences.value.providerMode)
        // The plan's answers are cached apart from the provider in use, and badged as the plan's.
        val namespace = settings.aiFeatureCacheNamespace()
        assertTrue(namespace.startsWith(settings.cacheNamespace()))
        assertFalse(namespace == settings.cacheNamespace())
        val service = ConfiguredTranslationService(settings, NoOnDeviceTranslation, RecordingTransport())
        assertEquals(
            "GPT A",
            service.cachedExplanationSource(
                ContextExplanationRequest("猫が鳴いた。", "朝、猫が鳴いた。", LanguageCode.JAPANESE)
            )?.modelName
        )

        // AI 大模型 chosen for translation while its provider has no key: the plan answers the AI features.
        settings.updateProviderMode(TranslationProviderMode.DIRECT_API)
        assertEquals(TranslationProviderMode.DIRECT_API, settings.preferredAIProviderMode())
        assertNull(settings.currentServiceConfiguration().direct)
        assertEquals(AIProviderKind.CHATGPT_PLAN, settings.aiFeatureConfiguration()?.direct?.kind)

        settings.updateProviderMode(TranslationProviderMode.ON_DEVICE)
        settings.chatGPTPlanSignedOut()
        assertFalse(settings.isAIFeatureConfigured())
        assertEquals(settings.cacheNamespace(), settings.aiFeatureCacheNamespace())
    }

    @Test fun eachFormatSendsItsOwnRequest() = runBlocking {
        val settings = store()
        val transport = RecordingTransport()
        val service = ConfiguredTranslationService(settings, NoOnDeviceTranslation, transport)
        settings.updateProviderMode(TranslationProviderMode.DIRECT_API)
        val request = TranslationRequest("Hello.", LanguageCode.ENGLISH, LanguageCode.CHINESE_SIMPLIFIED)

        assertTrue(runCatching { service.translate(request) }.exceptionOrNull() is TranslationFailure.AIModelNotReady)
        assertTrue(transport.calls.isEmpty())

        // Claude: a thinking block before the answer has no text.
        settings.addProvider(AIProviderEntry.preset(AIProviderKind.ANTHROPIC), "ant-key")
        transport.reply = """{"content":[{"type":"thinking","thinking":"…"},{"type":"text","text":"你好。"}]}"""
        val claude = service.translate(request)
        assertEquals("你好。", claude.translatedText)
        assertEquals("Claude", claude.providerIdentifier)
        transport.last.let { call ->
            assertEquals("https://api.anthropic.com/v1/messages", call.url)
            assertEquals("ant-key", call.headers["x-api-key"])
            assertEquals("2023-06-01", call.headers["anthropic-version"])
            assertEquals("application/json", call.headers["Accept"])
            val body = JSONObject(call.body)
            assertEquals("claude-haiku-5-5", body.getString("model"))
            assertEquals(AIRequestTuning.ANTHROPIC_OUTPUT_TOKENS, body.getInt("max_tokens"))
            assertEquals("low", body.getJSONObject("output_config").getString("effort"))
            assertEquals("SOURCE:\nHello.", body.getJSONArray("messages").getJSONObject(0).getString("content"))
        }

        // Gemini's own format: the model is in the path and the key in a header.
        val gemini = AIProviderEntry(
            id = "gemini", kind = AIProviderKind.GEMINI, name = null,
            baseURL = "https://generativelanguage.googleapis.com/v1beta", model = "gemini-3.6-flash",
            models = listOf(AIModelEntry("gemini-3.6-flash", AIAPIStyle.GEMINI_NATIVE))
        )
        settings.saveKey("gem-key", "gemini")
        settings.changeProviders { it.copy(entries = it.entries + gemini).activating("gemini") }
        transport.reply = """{"candidates":[{"content":{"parts":[{"text":"你"},{"text":"好"}]}}]}"""
        assertEquals("你好", service.translate(request).translatedText)
        transport.last.let { call ->
            assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.6-flash:generateContent", call.url)
            assertEquals("gem-key", call.headers["x-goog-api-key"])
            assertFalse(call.url.contains("key="))
        }

        // OpenAI compatible: DeepSeek turns thinking off for a translation.
        settings.addProvider(AIProviderEntry.preset(AIProviderKind.DEEPSEEK), "ds-key")
        settings.changeProviders { it.activating("deepSeek") }
        transport.reply = """{"choices":[{"message":{"role":"assistant","content":"你好"}}]}"""
        assertEquals("你好", service.translate(request).translatedText)
        transport.last.let { call ->
            assertEquals("https://api.deepseek.com/chat/completions", call.url)
            assertEquals("Bearer ds-key", call.headers["Authorization"])
            val body = JSONObject(call.body)
            assertFalse(body.getBoolean("stream"))
            assertFalse(body.has("temperature"))
            assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        }

        // Responses: a reasoning item without content comes before the message.
        settings.addProvider(AIProviderEntry.preset(AIProviderKind.OPENAI), "oa-key")
        settings.changeProviders { it.activating("openAI") }
        transport.reply = """{"output":[{"type":"reasoning","summary":[]},{"type":"message","content":[{"type":"output_text","text":"你好"}]}]}"""
        assertEquals("你好", service.translate(request).translatedText)
        assertEquals("https://api.openai.com/v1/responses", transport.last.url)
        assertEquals("none", JSONObject(transport.last.body).getJSONObject("reasoning").getString("effort"))

        // A connection test uses the configuration it is given, saved or not.
        val unsaved = AIProviderEntry.preset(AIProviderKind.KIMI)
        val direct = settings.configuration(unsaved, unsaved.activeModel, " kimi-key ")
        transport.reply = """{"choices":[{"message":{"content":"你好"}}]}"""
        assertTrue(service.testConnection(direct) >= 0.0)
        assertEquals("https://api.moonshot.cn/v1/chat/completions", transport.last.url)
        assertEquals("Bearer kimi-key", transport.last.headers["Authorization"])
        assertTrue(runCatching { settings.configuration(unsaved, unsaved.activeModel, " ") }.exceptionOrNull() is AIProviderSettingsError.MissingKey)
    }

    /** The AI 代理 gets the requests iOS sends, from the settings the app keeps. */
    @Test fun theProxyGetsTheRequestsIOSSends() = runBlocking {
        val settings = store()
        val transport = RecordingTransport()
        val service = ConfiguredTranslationService(settings, NoOnDeviceTranslation, transport)
        settings.updateProviderMode(TranslationProviderMode.BACKEND_PROXY)
        settings.updateBackendEndpoint("https://proxy.example.test/translate")
        settings.updateBackendModel("house-model")
        settings.updateBackendAccessToken("proxy-token")

        transport.reply = """{"translatedText":"你好。"}"""
        val translated = service.translate(TranslationRequest("Hello.", LanguageCode.ENGLISH, LanguageCode.CHINESE_SIMPLIFIED))
        assertEquals("你好。", translated.translatedText)
        assertEquals("AI 代理", translated.providerIdentifier)
        transport.last.let { call ->
            assertEquals("https://proxy.example.test/translate", call.url)
            assertEquals("Bearer proxy-token", call.headers["Authorization"])
            assertEquals("1", call.headers[AIProxyProtocol.VERSION_HEADER])
            assertNotNull(call.headers[AIProxyProtocol.IDEMPOTENCY_HEADER])
            val body = JSONObject(call.body)
            assertEquals("Hello.", body.getString("text"))
            assertEquals("house-model", body.getString("model"))
            assertFalse(body.has("operation"))
        }

        // An explanation sends the selection and its context apart, and the
        // answer is read where iOS reads it.
        transport.reply = """{"translatedText":"不是这个","explanation":"这是解析。"}"""
        val explained = service.explain(
            ContextExplanationRequest("猫が鳴いた。", "朝、猫が鳴いた。", LanguageCode.JAPANESE)
        )
        assertEquals("这是解析。", explained.explanation)
        transport.last.let { call ->
            assertNull(call.headers[AIProxyProtocol.IDEMPOTENCY_HEADER])
            val body = JSONObject(call.body)
            assertEquals("explain", body.getString("task"))
            assertEquals("grammar", body.getString("analysisMode"))
            assertEquals("猫が鳴いた。", body.getString("text"))
            assertEquals("朝、猫が鳴いた。", body.getString("context"))
            assertFalse(body.has("operation"))
        }
    }

    /**
     * Cancelling a streamed request closes its connection, so the read
     * waiting on it fails with an IOException (2.1.0): that stays a
     * cancellation, and the fallback is never asked. A connection that fails
     * on its own still falls back, and the answer names the fallback, so the
     * cache keeps it apart from the configured service's answers.
     */
    @Test fun aCancelledReadNeverFallsBack() = runBlocking<Unit> {
        val settings = store()
        settings.updateProviderMode(TranslationProviderMode.DIRECT_API)
        settings.addProvider(AIProviderEntry.preset(AIProviderKind.DEEPSEEK), "ds-key")
        settings.changeProviders { it.activating("deepSeek") }
        settings.updateFallbackMode(TranslationFallbackMode.ON_DEVICE)
        val fallback = CountingTranslation()
        val reading = CompletableDeferred<Unit>()
        val waiting = object : TranslationHttpTransport {
            override suspend fun post(url: String, headers: Map<String, String>, body: String): TranslationHttpResponse =
                error("Only a streamed request is expected.")

            override suspend fun postStreaming(
                url: String,
                headers: Map<String, String>,
                body: String,
                onLine: (String) -> Unit
            ): TranslationHttpResponse {
                reading.complete(Unit)
                try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                }
                throw IOException("Socket closed")
            }
        }
        val request = TranslationRequest("Hello.", LanguageCode.ENGLISH, LanguageCode.CHINESE_SIMPLIFIED)
        var thrown: Throwable? = null
        val job = launch {
            try {
                ConfiguredTranslationService(settings, fallback, waiting).translateStreaming(request) {}
            } catch (error: Throwable) {
                thrown = error
                throw error
            }
        }
        reading.await()
        job.cancelAndJoin()
        assertTrue("got $thrown", thrown is CancellationException)
        assertEquals(0, fallback.calls)

        val offline = TranslationHttpTransport { _, _, _ -> throw IOException("offline") }
        val answer = ConfiguredTranslationService(settings, fallback, offline).translateStreaming(request) {}
        assertEquals("本机译文", answer.translatedText)
        assertEquals(TranslationProviderMode.ON_DEVICE, answer.fallbackProvider)
        assertEquals(1, fallback.calls)
    }

    /**
     * 2.10.0 窗口不透明度 and 窗口打开时点别处: not stored until the slider moves,
     * written under the keys iOS uses, read back by a new store on the same
     * file, clamped to 0–1, and carried by a backup (an older archive without
     * them leaves both as they are).
     */
    @Test fun theWindowSettingsAreStoredReadBackAndTravelInBackups() {
        val name = preferencesName()
        val first = store(name = name)
        assertNull("never moved: no stored opacity", first.preferences.value.windowOpacity)
        assertEquals(
            com.jerreader.shared.library.ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY,
            first.preferences.value.windowOutsideTap
        )
        first.updateWindowOpacity(0.35)
        first.updateWindowOutsideTap(com.jerreader.shared.library.ReaderTapArbitration.OutsideTapSetting.LOOKUP_NEW)
        assertEquals(0.35, first.preferences.value.windowOpacity!!, 1e-6)
        val shared = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        assertEquals(0.35f, shared.getFloat("reader.window.opacity", -1f), 1e-6f)
        assertEquals("lookupNew", shared.getString("reader.window.outsideTap", null))

        val second = store(name = name)
        assertEquals("a new store reads the stored opacity", 0.35, second.preferences.value.windowOpacity!!, 1e-6)
        assertEquals(
            com.jerreader.shared.library.ReaderTapArbitration.OutsideTapSetting.LOOKUP_NEW,
            second.preferences.value.windowOutsideTap
        )
        second.updateWindowOpacity(7.0)
        assertEquals("above 1 is clamped", 1.0, second.preferences.value.windowOpacity!!, 1e-6)
        second.updateWindowOpacity(-3.0)
        assertEquals("below 0 is clamped", 0.0, second.preferences.value.windowOpacity!!, 1e-6)
        second.updateWindowOpacity(0.6)

        val archive = second.backupJson()
        assertEquals(0.6, archive.getDouble("windowOpacity"), 1e-6)
        assertEquals("lookupNew", archive.getString("windowOutsideTap"))
        val restored = store()
        restored.restoreFromBackup(archive)
        assertEquals(0.6, restored.preferences.value.windowOpacity!!, 1e-6)
        assertEquals(
            com.jerreader.shared.library.ReaderTapArbitration.OutsideTapSetting.LOOKUP_NEW,
            restored.preferences.value.windowOutsideTap
        )
        // An archive from before 2.10.0 has neither key: both stay as they are.
        val older = JSONObject(archive.toString()).apply { remove("windowOpacity"); remove("windowOutsideTap") }
        restored.restoreFromBackup(older)
        assertEquals(0.6, restored.preferences.value.windowOpacity!!, 1e-6)
        assertEquals(
            com.jerreader.shared.library.ReaderTapArbitration.OutsideTapSetting.LOOKUP_NEW,
            restored.preferences.value.windowOutsideTap
        )
    }
}

class ProviderKeyStore(val values: MutableMap<String, String> = mutableMapOf()) : TranslationCredentialStore {
    override fun read(account: String): String? = values[account]
    override fun save(account: String, secret: String?) {
        if (secret.isNullOrBlank()) values.remove(account) else values[account] = secret.trim()
    }
}

private class RecordingTransport : TranslationHttpTransport {
    data class Call(val url: String, val headers: Map<String, String>, val body: String)

    val calls = mutableListOf<Call>()
    var reply = "{}"
    val last: Call get() = calls.last()

    override suspend fun post(url: String, headers: Map<String, String>, body: String): TranslationHttpResponse {
        calls += Call(url, headers, body)
        return TranslationHttpResponse(200, reply)
    }
}

/** The on-device translator answering as the fallback, counting what it is asked. */
private class CountingTranslation : TranslationService {
    override val identifier = "counting"
    var calls = 0

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        calls += 1
        return TranslationResult("本机译文", LanguageCode.ENGLISH, request.targetLanguage, "本机翻译 · 离线")
    }
}

private object NoOnDeviceTranslation : TranslationService {
    override val identifier = "none"
    override suspend fun translate(request: TranslationRequest): TranslationResult =
        throw TranslationFailure.ServiceUnavailable
}
