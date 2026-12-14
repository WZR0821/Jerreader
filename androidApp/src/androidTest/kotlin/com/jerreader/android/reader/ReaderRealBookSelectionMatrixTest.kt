package com.jerreader.android.reader

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderTextOrientation
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/**
 * 2.10.0 R2 (R1 leftover 6), the selection matrix on the developer's own real Japanese book: five lines
 * selected (five columns in vertical text), furigana on, in horizontal and in vertical text, at the least and
 * at the most the 行间距 slider gives (1.0 and 2.2). One picture each, named as iOS names its twins:
 * `sel-<h|v>-ruby-<min|max>-5.png`. The selection is made by script on a page the page itself picks by geometry
 * (a block with five or more full lines in view, rubies among them); the selection bridge paints it as it
 * paints a finger's. The test also checks that an outline was painted, and counts only: nothing of the book's
 * text is written down, but the pictures show the page. The book is staged by scripts/android_device_validation.py
 * as for [ReaderRealRubyBookTest] and never enters the repository.
 */
@OptIn(ExperimentalReadiumApi::class)
class ReaderRealBookSelectionMatrixTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val problems = mutableListOf<String>()
    private val summary = JSONArray()

    @Test
    fun fiveLinesSelectedInHorizontalAndVerticalTextAtTheLeastAndMostLineSpacing() = withBook { activity ->
        val graph = (instrumentation.targetContext.applicationContext as JerreaderApplication).graph
        val originalFurigana = graph.appSettings.preferences.value.japaneseFuriganaEnabled
        graph.appSettings.updateJapaneseFurigana(true)
        try {
            for ((vertical, spacing) in listOf(false to "min", false to "max", true to "min", true to "max")) {
                val label = "sel-${if (vertical) "v" else "h"}-ruby-$spacing-5"
                try {
                    runCase(activity, label, vertical, if (spacing == "min") 1.0 else 2.2)
                } catch (error: Throwable) {
                    problems += "$label: ${error.message}"
                    capture("$label-failure")
                }
            }
        } finally {
            graph.appSettings.updateJapaneseFurigana(originalFurigana)
        }
    }

    private suspend fun runCase(activity: ReaderActivity, label: String, vertical: Boolean, lineHeight: Double) {
        val orientation = if (vertical) ReaderTextOrientation.VERTICAL else ReaderTextOrientation.HORIZONTAL
        val current = withContext(Dispatchers.Main) { activity.currentAppearance }
        withContext(Dispatchers.Main) { activity.applyAppearance(current.copy(orientation = orientation, lineHeight = lineHeight)) }
        for (attempt in 0 until 150) {
            val applied = withContext(Dispatchers.Main) { navigator(activity)?.settings?.value }
            if (applied != null && applied.verticalText == vertical && pageReady(activity)) break
            delay(100)
        }
        delay(SETTLE_MILLIS * 2)
        // Forward from where the last case left the book, then, if the end came first, back through it.
        var picked: JSONObject? = null
        val turns = mutableListOf<Int>()
        for (forward in listOf(true, false)) {
            var done = 0
            for (turn in 0..MAX_PAGE_TURNS) {
                picked = evaluate(activity, FIVE_LINES_SCRIPT)?.let(::decodeJsonObject)
                if (picked != null) break
                if (!turnPage(activity, forward)) break
                done += 1
            }
            turns += done
            if (picked != null) break
        }
        val progress = withContext(Dispatchers.Main) { navigator(activity)?.currentLocator?.value?.locations?.totalProgression }
        val found = checkNotNull(picked) { "no block with five full lines and rubies; pages turned forward/back $turns, ended at progression $progress" }
        // The bridge paints on the next frame after selectionchange.
        delay(1_200)
        val painted = evaluate(
            activity,
            "(document.getElementById('jerreader-native-selection-highlight')?.querySelectorAll('svg,path,div').length || 0)"
        )?.toIntOrNull() ?: 0
        summary.put(
            JSONObject().put("label", label).put("vertical", vertical).put("lineHeight", lineHeight)
                .put("lines", found.getInt("lines")).put("rubies", found.getInt("rubies")).put("chars", found.getInt("chars"))
                .put("outlineNodes", painted)
        )
        if (painted == 0) problems += "$label: the selection was not painted"
        if (found.getInt("rubies") < 2) problems += "$label: only ${found.getInt("rubies")} rubies among the five lines"
        capture(label)
        evaluate(activity, "getSelection().removeAllRanges(); true")
    }

    // MARK: setup

    private fun withBook(body: suspend (ReaderActivity) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val originalLayout = graph.appSettings.preferences.value.layoutMode
        val source = File(context.cacheDir, "jerreader-real-selection-${UUID.randomUUID()}.epub")
        try { copyStagedBook(source) } catch (error: Throwable) { source.delete(); throw error }
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        val storedSnapshot = PublicationIntegrity.capture(graph.publicationStore.resolvePublication(book.publicationFileName))
        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val activity = waitForActivityAndNavigator(scenario)
                val original = withContext(Dispatchers.Main) { activity.currentAppearance }
                try { body(activity) } finally {
                    withContext(Dispatchers.Main) { activity.applyAppearance(original) }
                    // Let the page finish loading what the layout change asked for before the book goes (a late
                    // resource read of a deleted book killed the process: "zip file closed").
                    delay(3_000)
                }
            }
            delay(2_000)
            if (!PublicationIntegrity.isUnchanged(sourceSnapshot)) problems += "the staged copy changed"
            if (!PublicationIntegrity.isUnchanged(storedSnapshot)) problems += "the imported book file changed"
        } finally {
            graph.appSettings.updateLayoutMode(originalLayout)
            graph.bookService.delete(book.id)
            source.delete()
            writeSummary()
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    private fun copyStagedBook(target: File) {
        val expected = InstrumentationRegistry.getArguments().getString(BYTES_ARGUMENT)?.toLongOrNull()
        assumeTrue("Runs from scripts/safe_android_build.sh test with JERREADER_ANDROID_REAL_RUBY_EPUB", expected != null)
        val descriptor = instrumentation.uiAutomation.executeShellCommand("cat $STAGED_BOOK")
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input -> target.outputStream().use { input.copyTo(it) } }
        assertTrue("The staged book arrived with ${target.length()} of $expected bytes", target.length() == expected)
    }

    private fun writeSummary() {
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        File(directory, "android-selection-matrix-summary.json").writeText(
            JSONObject().put("steps", summary).put("problems", JSONArray(problems)).toString(2)
        )
    }

    // MARK: the page

    /**
     * Turns a page; false when the page did not change on three tries a second apart (the end or the start of
     * the book, or a layout still settling after a spacing change on the slow emulator).
     */
    private suspend fun turnPage(activity: ReaderActivity, forward: Boolean): Boolean {
        repeat(3) {
            val before = withContext(Dispatchers.Main) { navigator(activity)?.currentLocator?.value }
            withContext(Dispatchers.Main) { activity.turnPageForTesting(forward = forward) }
            repeat(50) {
                val now = withContext(Dispatchers.Main) { navigator(activity)?.currentLocator?.value }
                if (now != null && now != before && pageReady(activity)) { delay(SETTLE_MILLIS); return true }
                delay(100)
            }
            delay(1_000)
        }
        return false
    }

    private suspend fun pageReady(activity: ReaderActivity): Boolean = evaluate(
        activity,
        "document.readyState === 'complete' && typeof globalThis.__jerreaderNativeSelectionSchedule === 'function'"
    ) == "true"

    private suspend fun evaluate(activity: ReaderActivity, script: String): String? =
        withContext(Dispatchers.Main) { navigator(activity)?.evaluateJavascript(script) }

    private fun navigator(activity: ReaderActivity): EpubNavigatorFragment? =
        activity.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().firstOrNull { it.view != null }

    private fun waitForActivityAndNavigator(scenario: ActivityScenario<ReaderActivity>): ReaderActivity {
        var ready: ReaderActivity? = null
        repeat(100) {
            scenario.onActivity { activity -> if (navigator(activity) != null) ready = activity }
            ready?.let { return it }
            SystemClock.sleep(100)
        }
        error("ReaderActivity did not attach Readium's EPUB navigator")
    }

    private fun decodeJsonObject(raw: String): JSONObject? {
        if (raw == "null") return null
        return when (val decoded = JSONTokener(raw).nextValue()) {
            is JSONObject -> decoded
            is String -> JSONObject(decoded)
            else -> null
        }
    }

    /** The whole screen as it is, a PNG in learning-ui (the entry pulls it back). */
    private fun capture(name: String) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(1_500)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try { File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }

    private companion object {
        const val STAGED_BOOK = "/data/local/tmp/JerreaderRealRubyBook.epub"
        const val BYTES_ARGUMENT = "jerreaderRealRubyBytes"
        const val MAX_PAGE_TURNS = 60
        const val SETTLE_MILLIS = 600L

        /**
         * Five consecutive lines (columns, in vertical text) of running text, all fully in view, with at
         * least two rubies among them, across paragraphs where they run on: selects from the first character
         * of the first to the last of the fifth and answers counts only.
         */
        val FIVE_LINES_SCRIPT = """
            (() => {
              const visible = (rect) => rect.width > 0.5 && rect.height > 0.5;
              const inView = (rect) => rect.left >= 2 && rect.top >= 2 && rect.right <= innerWidth - 2 && rect.bottom <= innerHeight - 2;
              const blocks = Array.from(document.querySelectorAll('p,div,li,blockquote,dd'));
              const lines = [];
              for (const block of blocks) {
                if (block.querySelector('p,div,li,blockquote,dd')) continue;
                if (block.closest('h1,h2,h3,h4,h5,h6,rt,rp,a,nav,script,style')) continue;
                const vertical = (getComputedStyle(block).writingMode || '').startsWith('vertical');
                const walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT, {
                  acceptNode: (node) => node.data.trim() && !node.parentElement?.closest('rt,rp,script,style')
                    ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT
                });
                let previous = null;
                let current = null;
                while (walker.nextNode()) {
                  const node = walker.currentNode;
                  for (let offset = 0; offset < node.data.length; offset++) {
                    if (/\s/.test(node.data[offset])) continue;
                    const one = document.createRange();
                    one.setStart(node, offset);
                    one.setEnd(node, offset + 1);
                    const rect = Array.from(one.getClientRects()).find(visible);
                    if (!rect) continue;
                    const newLine = !previous || (vertical
                      ? Math.abs(rect.left - previous.left) > previous.width * 0.5 || rect.top < previous.top - previous.height * 2
                      : Math.abs(rect.top - previous.top) > previous.height * 0.5 || rect.left < previous.left - previous.width * 2);
                    if (newLine) { current = {chars: [], ok: true}; lines.push(current); }
                    current.chars.push({node, offset});
                    if (!inView(rect)) current.ok = false;
                    previous = rect;
                  }
                }
              }
              for (let i = 0; i + 5 <= lines.length; i++) {
                const window5 = lines.slice(i, i + 5);
                if (!window5.every((line) => line.ok)) continue;
                const first = window5[0].chars[0];
                const lastLine = window5[4].chars;
                const last = lastLine[lastLine.length - 1];
                const range = document.createRange();
                range.setStart(first.node, first.offset);
                range.setEnd(last.node, last.offset + 1);
                const rubies = Array.from(document.querySelectorAll('ruby')).filter((ruby) => range.intersectsNode(ruby)).length;
                if (rubies < 2) continue;
                const selection = getSelection();
                selection.removeAllRanges();
                selection.addRange(range);
                return JSON.stringify({
                  lines: 5, rubies: rubies, chars: window5.reduce((sum, line) => sum + line.chars.length, 0)
                });
              }
              return null;
            })()
        """.trimIndent()
    }
}
