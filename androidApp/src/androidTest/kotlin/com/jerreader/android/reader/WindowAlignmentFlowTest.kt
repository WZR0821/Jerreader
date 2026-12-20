package com.jerreader.android.reader

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.ActionMode
import android.view.Menu
import android.view.MenuInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.test.createSyntheticEpub
import com.jerreader.android.translation.MockStructuredAI
import com.jerreader.android.translation.StructuredAIPort
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.ui.TranslationCardState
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
 * 点词对照 on the real window (2.10.0 SPEC 269): 展开原文 → tap the okurigana of a conjugated verb, the whole verb is
 * washed and the matching part of the translation too → tap it again, cleared → tap a particle, nothing is sent → a long
 * press selects a stretch and 对照 sends it → the long press still copies. The model is a mock; the request count and the
 * 【】 strings it received are asserted. The sentences are made up for the test.
 */
class WindowAlignmentFlowTest {
    private val sourceText = "彼は昨日、新しい本を買った。"
    private val translatedText = "他昨天买了一本新书。"

    @Test
    fun tapCompareFlowOnTheWindow() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val epub = File(context.cacheDir, "jerreader-align-${UUID.randomUUID()}.epub")
        createSyntheticEpub(epub)
        val book = graph.importService.importPublication(Uri.fromFile(epub)).book
        val original: StructuredAIPort = graph.alignmentAI
        val mock = MockStructuredAI { sent ->
            when {
                "【買った】" in sent.user -> "买了"
                "【新しい】" in sent.user -> "新"
                else -> "无"
            }
        }
        graph.alignmentAI = mock
        val settingsBefore = graph.learningAISettings.current()
        graph.learningAISettings.update { it.copy(dailyTokenCap = 0L) }
        try {
            // The word tables are built in the background; wait until a unit comes back whole.
            val ready = withContext(Dispatchers.IO) {
                var ok = false
                repeat(150) {
                    if (!ok) {
                        val r = graph.tapWords.unitAt(sourceText, LanguageCode.JAPANESE, sourceText.indexOf("った"))
                        ok = r.unit != null && !r.degraded
                        if (!ok) Thread.sleep(200)
                    }
                }
                ok
            }
            assertTrue("the tap-word tables never became ready", ready)

            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val activity = waitForNavigator(scenario)
                // The chapter finishing its load clears a window that is already open: wait for the page first.
                awaitChapterLoaded(activity)
                kotlinx.coroutines.delay(1200)
                withContext(Dispatchers.Main) {
                    // A2 丁: with a sentence's frame under it (a real selection leaves one), the window sits below
                    // the sentence as on iOS, not at the top of the safe area as a card with no anchor does.
                    activity.showTranslationAnchoredForTesting(
                        TranslationCardState.Success(
                            sourceText = sourceText,
                            result = TranslationResult(
                                translatedText, LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "mock",
                                answerSource = AIAnswerSource("mock-model", isAIModel = true)
                            ),
                            isStreaming = false
                        ),
                        android.graphics.RectF(24f, 96f, 344f, 128f)
                    )
                }
                withContext(Dispatchers.Main) { activity.bookSource.toggleExpanded() }
                val source = awaitText(activity) { it.text.toString() == sourceText }
                val translation = awaitText(activity) { it.text.toString() == translatedText }
                debugState = { runBlocking(Dispatchers.Main) { "src=${washed(source)} tr=${washed(translation)} requests=${mock.textRequests.size} srcAttached=${source.isAttachedToWindow}" } }

                // 1. Tap the okurigana of 買った.
                val verbStart = sourceText.indexOf("買った")
                tapAt(source, verbStart + 2)
                awaitUntil("the verb washed") { washed(source) == listOf(verbStart until verbStart + 3) }
                awaitUntil("the model asked once") { mock.textRequests.size == 1 }
                assertTrue(mock.textRequests[0].user, "【買った】" in mock.textRequests[0].user)
                val matchStart = translatedText.indexOf("买了")
                awaitUntil("the translation washed") { washed(translation) == listOf(matchStart until matchStart + 2) }
                screenshot("window-compare-highlight")

                // 2. Tap the same word: cleared, no new question.
                tapAt(source, verbStart + 2)
                try {
                    awaitUntil("cleared") { washed(source).isEmpty() && washed(translation).isEmpty() }
                } catch (e: IllegalStateException) {
                    screenshot("window-compare-failure")
                    throw e
                }
                assertEquals(1, mock.textRequests.size)

                // 3. A particle sends nothing.
                val particle = sourceText.indexOf("は")
                tapAt(source, particle)
                awaitUntil("only the particle is highlighted") {
                    washed(source) == listOf(particle until particle + 1) && washed(translation).isEmpty()
                }
                screenshot("window-compare-particle")
                assertEquals("a particle must not be sent", 1, mock.textRequests.size)
                tapAt(source, particle)
                awaitUntil("the second tap clears the particle") {
                    washed(source).isEmpty() && washed(translation).isEmpty()
                }
                assertEquals("clearing sends nothing", 1, mock.textRequests.size)
                screenshot("window-compare-particle-cleared")

                // 4. A long press selects a stretch; 对照 sends exactly that.
                val wordStart = sourceText.indexOf("新しい")
                longPress(source, wordStart + 1)
                awaitUntil("a selection") { source.hasSelection() }
                val selectedStart = minOf(source.selectionStart, source.selectionEnd)
                val selectedEnd = maxOf(source.selectionStart, source.selectionEnd)
                val selected = sourceText.substring(selectedStart, selectedEnd)
                // The menu the card adds to: 对照 comes last and nothing is dropped.
                val menu = PopupMenu(source.context, source).menu
                val callback = checkNotNull(source.customSelectionActionModeCallback)
                var finished = false
                val mode = FakeActionMode(menu) { finished = true }
                withContext(Dispatchers.Main) {
                    menu.add(Menu.NONE, android.R.id.copy, 0, "复制")
                    assertTrue(callback.onCreateActionMode(mode, menu))
                }
                val titles = (0 until menu.size()).map { menu.getItem(it).title.toString() }
                assertEquals(listOf("复制", "对照"), titles)
                val compare = menu.getItem(1)
                // The long press still copies (before 对照 washes the text and the selection goes).
                withContext(Dispatchers.Main) { source.onTextContextMenuItem(android.R.id.copy) }
                val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .primaryClip?.getItemAt(0)?.text?.toString()
                assertEquals(selected, clip)
                withContext(Dispatchers.Main) { callback.onActionItemClicked(mode, compare) }
                assertTrue(finished)
                awaitUntil("the compared request") { mock.textRequests.size == 2 }
                assertTrue(mock.textRequests[1].user, "【$selected】" in mock.textRequests[1].user)
                assertEquals("requests", 2, mock.textRequests.size)
            }
        } finally {
            graph.alignmentAI = original
            graph.learningAISettings.update { settingsBefore }
            graph.bookService.delete(book.id)
            epub.delete()
        }
    }

    // ---- helpers ----

    private fun washed(view: TextView): List<IntRange> {
        val spanned = view.text as? Spanned ?: return emptyList()
        return spanned.getSpans(0, spanned.length, BackgroundColorSpan::class.java)
            .map { spanned.getSpanStart(it) until spanned.getSpanEnd(it) }.sortedBy { it.first }
    }

    private var debugState: () -> String = { "" }
    private fun debugState(): String = debugState.invoke()

    private suspend fun awaitUntil(what: String, timeoutMs: Long = 6000, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (withContext(Dispatchers.Main) { runCatching(check).getOrDefault(false) }) return
            kotlinx.coroutines.delay(100)
        }
        error("timed out: $what; now source/translation washed: ${debugState()}")
    }

    private suspend fun awaitText(activity: ReaderActivity, match: (TextView) -> Boolean): TextView {
        var found: TextView? = null
        awaitUntil("a text view on the card") {
            found = textViews(activity.window.decorView).firstOrNull(match)
            found != null
        }
        return checkNotNull(found)
    }

    private fun textViews(root: View): List<TextView> {
        val out = mutableListOf<TextView>()
        fun walk(v: View) {
            if (v is TextView) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun pointOf(view: TextView, offset: Int): Pair<Float, Float> {
        val layout = checkNotNull(view.layout)
        val line = layout.getLineForOffset(offset)
        val x = (layout.getPrimaryHorizontal(offset) + layout.getPrimaryHorizontal(offset + 1)) / 2f
        val y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
        val at = IntArray(2).also { view.getLocationOnScreen(it) }
        return (at[0] + view.totalPaddingLeft + x) to (at[1] + view.totalPaddingTop + y)
    }

    private fun tapAt(view: TextView, offset: Int) {
        val (x, y) = runBlocking(Dispatchers.Main) { pointOf(view, offset) }
        val down = SystemClock.uptimeMillis()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down + 60, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun longPress(view: TextView, offset: Int) {
        val (x, y) = runBlocking(Dispatchers.Main) { pointOf(view, offset) }
        val down = SystemClock.uptimeMillis()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
        SystemClock.sleep(900)
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down + 900, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        SystemClock.sleep(500)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try { File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }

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

    /** An action mode that only holds a menu and says when it was finished. */
    private class FakeActionMode(private val menu: Menu, private val onFinish: () -> Unit) : ActionMode() {
        override fun setTitle(title: CharSequence?) = Unit
        override fun setTitle(resId: Int) = Unit
        override fun setSubtitle(subtitle: CharSequence?) = Unit
        override fun setSubtitle(resId: Int) = Unit
        override fun setCustomView(view: View?) = Unit
        override fun invalidate() = Unit
        override fun finish() = onFinish()
        override fun getMenu(): Menu = menu
        override fun getTitle(): CharSequence? = null
        override fun getSubtitle(): CharSequence? = null
        override fun getCustomView(): View? = null
        override fun getMenuInflater(): MenuInflater? = null
    }
}
