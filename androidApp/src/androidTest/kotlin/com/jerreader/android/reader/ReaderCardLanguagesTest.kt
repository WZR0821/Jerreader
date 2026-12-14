package com.jerreader.android.reader

import android.content.Context
import android.content.Intent
import android.graphics.PointF
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.test.AccessibilityDriver
import com.jerreader.android.test.createSyntheticEpub
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.translation.MockTranslationService
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.translation.TranslationSourceChoice
import com.jerreader.shared.ui.TranslationCardLanguagePolicy
import com.jerreader.shared.ui.TranslationCardState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/**
 * 2.9.0 SPEC 3 on a book's card, offline with the mock service: 原文 opens a
 * 语言 row, 源语言 → 目标语言, under the passage. Changing the target, then the
 * source, translates this card again between the new pair (the card's own
 * request, not the settings'); 自动 shows what it found, 「自动（…）」; the
 * settings stay as they were, and the next card starts from them again. A
 * book's card has no 本书都用这个源语言.
 *
 * Every control is tapped through accessibility, as TalkBack would.
 */
@OptIn(ExperimentalReadiumApi::class)
class ReaderCardLanguagesTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val policy = TranslationCardLanguagePolicy

    @Test
    fun changingEitherLanguageTranslatesThisCardAgainBetweenTheNewPair() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val originalService = graph.translationService
        val originalTranslation = graph.translationSettings.preferences.value
        val originalInterface = graph.appSettings.preferences.value
        val source = File(context.cacheDir, "jerreader-card-languages-${UUID.randomUUID()}.epub")
        createSyntheticEpub(source)
        source.setLastModified(1_700_600_000_000)
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        val storedSnapshot = PublicationIntegrity.capture(graph.publicationStore.resolvePublication(book.publicationFileName))
        val driver = AccessibilityDriver(instrumentation, "android-card-languages")

        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            graph.translationService = MockTranslationService()
            graph.translationSettings.updateProviderMode(TranslationProviderMode.DIRECT_API)
            graph.translationSettings.updateQuickTranslationEnabled(true)
            graph.translationSettings.updateQuickTranslationUnit(QuickTranslationUnit.SENTENCE)
            // The settings' pair, which the card starts from: 自动 into 简体中文.
            graph.translationSettings.updateSourceChoice(TranslationSourceChoice.AUTOMATIC)
            graph.translationSettings.updateTargetLanguage(LanguageCode.CHINESE_SIMPLIFIED)
            val intent = Intent(context, ReaderActivity::class.java)
                .putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)

            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val activity = waitForActivityAndNavigator(scenario)
                val point = elementCenter(activity, "english-word")
                with(driver) {
                    suspend fun finished(
                        what: String,
                        wanted: (TranslationCardState.Success) -> Boolean
                    ): TranslationCardState.Success = waitForState(what) {
                        withContext(Dispatchers.Main) {
                            (activity.currentTranslationState as? TranslationCardState.Success)
                                ?.takeIf { !it.isStreaming && wanted(it) }
                        }
                    }

                    // 1. A tapped sentence, translated between the settings' pair; 原文 opens the 语言 row.
                    val first = withContext(Dispatchers.Main) { activity.translateAtForTesting(point) }
                    assertTrue("Expected a sentence translation, got $first", first is TranslationCardState.Success)
                    click("原文")
                    waitForNode("the 语言 row") { it.says(policy.ROW_TITLE) }
                    val sourcePill = waitForNode("the source menu") { it.mentions("源语言，") }
                    assertTrue(
                        "自动 shows what it found: ${sourcePill.contentDescription}",
                        sourcePill.contentDescription.toString().startsWith("源语言，自动（")
                    )
                    waitForNode("the target menu, still the settings'") {
                        it.says("目标语言，${policy.name(LanguageCode.CHINESE_SIMPLIFIED)}")
                    }
                    assertFalse("a book's card has no 本书都用这个源语言", findNode { it.mentions(policy.USE_FOR_BOOK) } != null)
                    capture("android-card-languages-open")

                    // 2. 目标语言 to 日语: this card is translated again into it.
                    click("the target menu") { it.mentions("目标语言，") }
                    waitForNode("the target options") { it.says(policy.name(LanguageCode.JAPANESE)) }
                    capture("android-card-languages-target-menu")
                    click(policy.name(LanguageCode.JAPANESE))
                    val intoJapanese = finished("the translation into 日语") { it.result.targetLanguage == LanguageCode.JAPANESE }
                    assertEquals("She went home.", intoJapanese.sourceText)
                    waitForNode("the target menu now says 日语") { it.says("目标语言，日语") }
                    assertTrue("原文 stays open", withContext(Dispatchers.Main) { activity.bookSource.isExpanded })

                    // 3. 源语言 to 英语: again, between 英语 and 日语.
                    click("the source menu") { it.mentions("源语言，") }
                    waitForNode("the source options") { it.says(policy.name(LanguageCode.ENGLISH)) }
                    click(policy.name(LanguageCode.ENGLISH))
                    val fromEnglish = finished("the translation from 英语") {
                        it.result.sourceLanguage == LanguageCode.ENGLISH && it.result.targetLanguage == LanguageCode.JAPANESE
                    }
                    assertEquals("[测试译文] She went home.", fromEnglish.result.translatedText)
                    waitForNode("the source menu now says 英语") { it.says("源语言，英语") }
                    waitForNode("the target menu still says 日语") { it.says("目标语言，日语") }
                    capture("android-card-languages-changed")

                    // 4. 自动 again: judged as the settings judge it, into 日语 still.
                    click("the source menu") { it.mentions("源语言，") }
                    waitForNode("the source options, 自动 first") { it.says(policy.AUTOMATIC) }
                    click(policy.AUTOMATIC)
                    waitForNode("the source menu says 自动 and what it found") { it.mentions("源语言，自动（") }
                    finished("the translation with 自动") {
                        it.result.targetLanguage == LanguageCode.JAPANESE && it.result.sourceLanguage != LanguageCode.ENGLISH
                    }

                    // 5. Only this card: the settings are as they were, and the next card starts from them.
                    val settings = graph.translationSettings.preferences.value
                    assertEquals(TranslationSourceChoice.AUTOMATIC, settings.sourceChoice)
                    assertEquals(LanguageCode.CHINESE_SIMPLIFIED, settings.targetLanguage)
                    withContext(Dispatchers.Main) { activity.dismissTranslationForTesting() }
                    val again = withContext(Dispatchers.Main) { activity.translateAtForTesting(point) }
                    assertTrue("Expected a sentence translation, got $again", again is TranslationCardState.Success)
                    finished("the next card's translation") { it.result.targetLanguage == LanguageCode.CHINESE_SIMPLIFIED }
                    click("原文")
                    waitForNode("the next card's target menu, the settings' again") {
                        it.says("目标语言，${policy.name(LanguageCode.CHINESE_SIMPLIFIED)}")
                    }
                }
            }
            assertTrue(PublicationIntegrity.isUnchanged(sourceSnapshot))
            assertTrue(PublicationIntegrity.isUnchanged(storedSnapshot))
        } finally {
            graph.translationService = originalService
            graph.translationSettings.updateProviderMode(originalTranslation.providerMode)
            graph.translationSettings.updateQuickTranslationEnabled(originalTranslation.quickTranslationEnabled)
            graph.translationSettings.updateQuickTranslationUnit(originalTranslation.quickTranslationUnit)
            graph.translationSettings.updateSourceChoice(originalTranslation.sourceChoice)
            graph.translationSettings.updateTargetLanguage(originalTranslation.targetLanguage)
            graph.appSettings.updateLayoutMode(originalInterface.layoutMode)
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    private fun navigator(activity: ReaderActivity): EpubNavigatorFragment? =
        activity.supportFragmentManager.fragments
            .filterIsInstance<EpubNavigatorFragment>()
            .firstOrNull { it.view != null }

    private fun waitForActivityAndNavigator(scenario: ActivityScenario<ReaderActivity>): ReaderActivity {
        var ready: ReaderActivity? = null
        repeat(100) {
            scenario.onActivity { activity ->
                if (activity.supportFragmentManager.fragments.any { it is EpubNavigatorFragment && it.view != null }) {
                    ready = activity
                }
            }
            ready?.let { return it }
            SystemClock.sleep(100)
        }
        error("ReaderActivity did not attach Readium's EPUB navigator")
    }

    private suspend fun elementCenter(activity: ReaderActivity, id: String): PointF {
        repeat(100) {
            val raw = withContext(Dispatchers.Main) {
                navigator(activity)?.evaluateJavascript(
                    """
                    (() => {
                      const element = document.getElementById('$id');
                      if (!element) return null;
                      const rect = element.getBoundingClientRect();
                      return JSON.stringify({x: rect.left + rect.width / 2, y: rect.top + rect.height / 2});
                    })()
                    """.trimIndent()
                )
            }
            raw?.let(::decodeJsonObject)?.let { json ->
                return PointF(json.getDouble("x").toFloat(), json.getDouble("y").toFloat())
            }
            SystemClock.sleep(100)
        }
        error("Readium did not expose the test element position")
    }

    private fun decodeJsonObject(raw: String): JSONObject? {
        if (raw == "null") return null
        return when (val decoded = JSONTokener(raw).nextValue()) {
            is JSONObject -> decoded
            is String -> JSONObject(decoded)
            else -> null
        }
    }
}
