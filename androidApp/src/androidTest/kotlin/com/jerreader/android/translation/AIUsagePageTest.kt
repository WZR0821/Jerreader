package com.jerreader.android.translation

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.learning.LearningUiFixtureActivity
import com.jerreader.android.test.AccessibilityDriver
import com.jerreader.android.usage.AIUsageRecording
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.translation.TranslationRequest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.9.0 AI 用量 on the device, offline: two requests go through the real request code to a
 * scripted transport (one answered with usage, one refused), and the 用量 page of the AI 大模型
 * settings shows the numbers they left. Nothing leaves the device and nothing is shared with the
 * app's own records: the fixture activity keeps its database in memory.
 */
class AIUsagePageTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val names = mutableListOf<String>()

    @After fun removeSettings() {
        names.forEach(context::deleteSharedPreferences)
    }

    @Test fun theUsagePageShowsWhatMockRequestsRecorded() = runBlocking<Unit> {
        val driver = AccessibilityDriver(instrumentation, "android-ai-usage")
        val intent = Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java).putExtra("aiModels", true)
        ActivityScenario.launch<LearningUiFixtureActivity>(intent).use {
            // The fixture's own in-memory store now counts the requests of this process.
            val repository = checkNotNull(AIUsageRecording.repository)
            val settings = AndroidTranslationSettingsStore(
                context,
                ProviderKeyStore(),
                ("test_ai_usage_" + UUID.randomUUID()).also(names::add)
            ).apply {
                updateProviderMode(TranslationProviderMode.DIRECT_API)
                addProvider(AIProviderEntry.preset(AIProviderKind.DEEPSEEK), "ds-key")
                changeProviders { it.activating("deepSeek") }
            }
            val answered = """{"choices":[{"message":{"role":"assistant","content":"你好"}}],"usage":{"prompt_tokens":1200,"completion_tokens":300,"total_tokens":1587}}"""
            val transport = Scripted(
                TranslationHttpResponse(200, answered),
                TranslationHttpResponse(401, """{"error":{"message":"Authentication Fails"}}""")
            )
            val service = ConfiguredTranslationService(
                settings,
                transport = transport
            )
            val request = TranslationRequest("こんにちは", LanguageCode.JAPANESE)
            assertEquals("你好", service.translate(request.copy(ignoreCache = true)).translatedText)
            val refused = runCatching { service.translate(request.copy(ignoreCache = true)) }.exceptionOrNull()
            assertTrue("got $refused", refused is TranslationFailure.ProviderRejected)
            // The two records are written in the background.
            driver.waitForState("both requests counted") {
                repository.events().takeIf { it.size == 2 }
            }

            with(driver) {
                // 设置 › AI 大模型: the top card shows today's and the month's tokens, 1200 in, 300 out, 87 unclassified.
                // The refused request is a failure with no tokens and no estimate: providers do not
                // bill a rejected request (shared/parity/ai_usage.json `recording`, 12-08).
                val rows = repository.daily("")
                assertEquals(2L, rows.sumOf { it.requests })
                assertEquals(1L, rows.sumOf { it.failures })
                assertEquals(0L, rows.sumOf { it.estimatedRequests })
                assertEquals(1200L, rows.sumOf { it.inputTokens })
                assertEquals(300L, rows.sumOf { it.outputTokens })
                val total = repository.tokensOn()
                assertEquals(1587L, total)
                val shown = com.jerreader.shared.translation.AIUsageNumberFormat.tokens(total)
                waitForNode("the usage line of the top card") { it.mentions("今天 $shown tokens · 本月 $shown") }
                capture("android-ai-usage-top-card")

                // 用量: totals, by model, by feature, the latest requests.
                click("the usage line") { it.mentions("今天 $shown tokens") }
                waitForNode("the 用量 page") { it.says("用量") }
                waitForNode("the total") { it.mentions("$shown tokens") }
                waitForNode("2 次请求") { it.mentions("2 次请求") }
                waitForNode("unclassified tokens") { it.mentions("未归类 87") }
                waitForNode("the model") { it.says("deepseek-flash") }
                waitForNode("the feature 翻译") { it.says("翻译") }
                waitForNode("the failed request") { it.says("失败") }
                capture("android-ai-usage-page")

                // 清空用量记录 asks first, then empties the page.
                click("清空用量记录")
                waitForNode("the question") { it.says("清空用量记录？") }
                click("清空")
                waitForNode("an empty page") { it.mentions("这段时间还没有用量记录。") }
                assertTrue(repository.daily("").isEmpty())
                assertTrue(repository.events().isEmpty())
                assertEquals(0L, repository.tokensOn())
            }
        }
    }

    private class Scripted(vararg replies: TranslationHttpResponse) : TranslationHttpTransport {
        private val queue = replies.toMutableList()

        override suspend fun post(url: String, headers: Map<String, String>, body: String): TranslationHttpResponse =
            queue.removeAt(0)
    }
}
