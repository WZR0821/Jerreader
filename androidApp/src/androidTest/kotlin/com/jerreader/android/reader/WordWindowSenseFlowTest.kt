package com.jerreader.android.reader

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.learning.WordSenseFollower
import com.jerreader.android.test.createSyntheticEpub
import com.jerreader.android.translation.StructuredAIPort
import com.jerreader.android.translation.StructuredAIRequest
import com.jerreader.android.translation.StructuredAIResponse
import com.jerreader.android.translation.StructuredModelChoice
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.LearningProactivity
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.LemmaConfidence
import com.jerreader.shared.lexical.WordAnalysis
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.lexical.WordSelectionSource
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.ui.WordLookupCardState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment

/**
 * 词卡的本句义、上次、同形异义 (2.10.0 R3 第一组补齐) on the real reader: a found word asks the model once about a second
 * later (feature explain), the answer is drawn as 本句里：…; in 安静 and past the day's cap nothing is asked and nothing is
 * drawn; a word being learned shows 上次：意思 · 原句 and an item marked 同形异义 shows the mark. The model is a mock;
 * the sentences are made up for the test.
 */
class WordWindowSenseFlowTest {
    private class RecordingAI(var answer: String? = "散步") : StructuredAIPort {
        val sent = java.util.concurrent.CopyOnWriteArrayList<Pair<AIFeature, AITrigger>>()
        @Volatile var requestedAt = 0L
        override suspend fun <T> run(request: StructuredAIRequest<T>): StructuredAIResponse<T> = error("plain text only")
        override suspend fun runText(
            feature: AIFeature, system: String, user: String, maxOutputTokens: Int, trigger: AITrigger, model: StructuredModelChoice,
            temperature: Double?
        ): String? { requestedAt = SystemClock.elapsedRealtime(); sent += feature to trigger; return answer }
    }

    private val word = "散歩"
    private val sentence = "朝早く起きて、公園を散歩した。"

    private fun analysis() = WordAnalysis(
        surfaceForm = word, normalizedForm = word, lemma = word, lemmaCandidates = listOf(word), language = LanguageCode.JAPANESE,
        confidence = LemmaConfidence.EXACT, rangeStart = sentence.indexOf(word), rangeEndExclusive = sentence.indexOf(word) + word.length,
        source = WordSelectionSource.SHORT_TAP, sentenceContext = sentence
    )

    private fun explanation(context: String = sentence) = WordExplanation(
        surfaceForm = word, lemma = word, reading = "さんぽ", language = LanguageCode.JAPANESE, partOfSpeech = "名词",
        definitions = listOf("散步"), sentenceContext = context, providerIdentifier = "mock"
    )

    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        SystemClock.sleep(500)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try { File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }

    private fun screenHas(text: String): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
        val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return false
        // Android's text index can miss Compose nodes. Traverse the actual visible tree.
        fun shows(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
            if (node == null) return false
            if (node.isVisibleToUser && (node.text?.contains(text) == true || node.contentDescription?.contains(text) == true)) return true
            for (i in 0 until node.childCount) if (shows(node.getChild(i))) return true
            return false
        }
        return shows(root)
    }

    private suspend fun waitFor(what: String, millis: Int = 6000, check: () -> Boolean) {
        var waited = 0
        while (!check()) {
            if (waited >= millis) { screenshot("word-window-failure"); error("timed out: $what") }
            kotlinx.coroutines.delay(150); waited += 150
        }
    }

    /** The chapter finishing its load clears a window that is already open: wait for the page first. */
    private suspend fun awaitChapterLoaded(activity: ReaderActivity) {
        val navigator = activity.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().first()
        repeat(200) {
            val loaded = withContext(Dispatchers.Main) {
                runCatching {
                    navigator.evaluateJavascript(
                        "(document.readyState === 'complete' && document.body && document.body.innerText.length > 0) ? 'yes' : 'no'"
                    )
                }.getOrNull()?.contains("yes") == true
            }
            if (loaded) return
            kotlinx.coroutines.delay(100)
        }
        error("the chapter never finished loading")
    }

    private fun waitForNavigator(scenario: ActivityScenario<ReaderActivity>): ReaderActivity {
        var ready: ReaderActivity? = null
        repeat(100) {
            scenario.onActivity { activity ->
                if (activity.supportFragmentManager.fragments.any { it is EpubNavigatorFragment && it.view != null }) ready = activity
            }
            ready?.let { return it }
            SystemClock.sleep(100)
        }
        error("ReaderActivity did not attach Readium's EPUB navigator")
    }

    @Test
    fun theSenseLineFollowsOnceAndIsAskedWithFeatureExplain() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val epub = File(context.cacheDir, "jerreader-sense-${UUID.randomUUID()}.epub")
        createSyntheticEpub(epub)
        val book = graph.importService.importPublication(Uri.fromFile(epub)).book
        val ai = RecordingAI("「散步」")
        val originalFollower = graph.wordSenseFollower
        val settingsBefore = graph.learningAISettings.current()
        var proactivity = LearningProactivity.Normal
        var cap: Long? = null
        graph.wordSenseFollower = WordSenseFollower(ai, { proactivity }, { cap }, { true }, { 0L }, { 0L })
        try {
            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val activity = waitForNavigator(scenario)
                awaitChapterLoaded(activity)
                kotlinx.coroutines.delay(1200)

                // Read the clock at display and request, independently of accessibility query latency.
                val shownAt = withContext(Dispatchers.Main) {
                    val before = SystemClock.elapsedRealtime()
                    activity.showWordLookupForTesting(WordLookupCardState.Loading(analysis()))
                    activity.showWordLookupForTesting(WordLookupCardState.Success(analysis(), explanation()))
                    before
                }
                waitFor("the word window") { screenHas("散步") }
                waitFor("本句里") { screenHas("本句里：散步") }
                assertTrue("request after " + (ai.requestedAt - shownAt) + " ms", ai.requestedAt - shownAt >= 1000L)
                assertEquals(listOf(AIFeature.EXPLAIN to AITrigger.Automatic), ai.sent)
                screenshot("reader-word-window__sense-line__android")

                // The same word in the same sentence is not asked twice.
                withContext(Dispatchers.Main) {
                    activity.showWordLookupForTesting(WordLookupCardState.Loading(analysis()))
                    activity.showWordLookupForTesting(WordLookupCardState.Success(analysis(), explanation()))
                }
                SystemClock.sleep(1600)
                assertEquals(1, ai.sent.size)

                // 安静: nothing is asked, nothing is drawn.
                proactivity = LearningProactivity.Quiet
                val other = "彼は約束を守る人だと思う。"
                withContext(Dispatchers.Main) {
                    activity.showWordLookupForTesting(WordLookupCardState.Loading(analysis()))
                    activity.showWordLookupForTesting(WordLookupCardState.Success(analysis(), explanation(other)))
                }
                SystemClock.sleep(1800)
                assertEquals(1, ai.sent.size)
                assertTrue(!screenHas("本句里"))

                // The day's cap reached: the follower asks nothing either (checked against the tokens the usage table holds).
                proactivity = LearningProactivity.Normal
                cap = 1L
                graph.wordSenseFollower = WordSenseFollower(ai, { proactivity }, { cap }, { true }, { 5L }, { 0L })
                val third = "手紙を書くのは久しぶりだ。"
                withContext(Dispatchers.Main) {
                    activity.showWordLookupForTesting(WordLookupCardState.Loading(analysis()))
                    activity.showWordLookupForTesting(WordLookupCardState.Success(analysis(), explanation(third)))
                }
                SystemClock.sleep(1800)
                assertEquals(1, ai.sent.size)
                assertNotNull(activity)
            }
        } finally {
            graph.wordSenseFollower = originalFollower
            graph.learningAISettings.update { settingsBefore }
        }
    }

    @Test
    fun aWordBeingLearnedShowsThePreviousLineAndAnItemMarkedHomographShowsTheMark() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val epub = File(context.cacheDir, "jerreader-prev-${UUID.randomUUID()}.epub")
        createSyntheticEpub(epub)
        val book = graph.importService.importPublication(Uri.fromFile(epub)).book
        val originalFollower = graph.wordSenseFollower
        // The model stays out of this one.
        graph.wordSenseFollower = WordSenseFollower(RecordingAI(null), { LearningProactivity.Quiet }, { null }, { false }, { 0L }, { 0L })
        try {
            // A word the reader collected, met before in another sentence, and its 整理 item marked 同形异义.
            val earlier = "昨日も公園で散歩した。"
            val key = com.jerreader.android.learning.LearningRecordRepository.wordKey(explanation(earlier))
            graph.learningRecords.recordLookup(
                explanation(earlier), favorite = true,
                encounter = com.jerreader.android.learning.EncounterInput(bookId = null, bookTitle = null, sentence = earlier, surface = word)
            )
            val dao = graph.database.learningAiDao()
            val itemKey = "word|ja|$word"
            if (dao.itemByKey(itemKey) == null) {
                dao.insertItemIgnoringExisting(
                    com.jerreader.android.data.LearningItemEntity(
                        "g1-homograph-test", itemKey, "word", "ja", word, word, "さんぽ", "散步", "N4", "list", true, true, "accepted", key, null, 1, 0, 0
                    )
                )
            }
            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val activity = waitForNavigator(scenario)
                awaitChapterLoaded(activity)
                kotlinx.coroutines.delay(1200)
                withContext(Dispatchers.Main) {
                    activity.showWordLookupForTesting(WordLookupCardState.Loading(analysis()))
                    activity.showWordLookupForTesting(WordLookupCardState.Success(analysis(), explanation()))
                }
                waitFor("上次：散步 · 昨日も公園で散歩した。") { screenHas("上次：散步 · 昨日も公園で散歩した。") }
                waitFor("中日同形异义") { screenHas("中日同形异义") }
                screenshot("reader-word-window__previous-homograph__android")
            }
        } finally {
            graph.wordSenseFollower = originalFollower
        }
    }
}
