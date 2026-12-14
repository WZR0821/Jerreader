package com.jerreader.android.reader

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderTextOrientation
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Link

/**
 * 2.10.0 (SPEC 2.1) on a real vertical Japanese book: set to 横排, no page of
 * it may ever be laid out vertically, however it is reached.
 *
 * For the paginated layout and then for scrolling, against the book's own
 * 横排 setting kept in its stored preferences:
 *
 *  1. cold starts: every launch is a new ActivityScenario. Every reading in
 *     `ReaderActivity.writingModesAtPageLoad` (the body's computed writing mode
 *     of each page when it reported loaded) is horizontal-tb, and so is every
 *     WebView under the navigator, the preloaded ones included;
 *  2. chapter jumps from the table of contents, in a scattered order;
 *  3. page turns forward and backward across chapters;
 *  4. 排版方向 switched between 横排 and 原书: horizontal-tb when set to 横排,
 *     and vertical-rl for this book when set to 原书.
 *
 * The book is the developer's own DRM-free copy and never enters the
 * repository. scripts/android_device_validation.py stages it at [STAGED_BOOK]
 * (the file ReaderRealRubyBookTest reads) and runs this class right after that
 * one. Without the book the test is skipped. No book text is read or logged:
 * the checks and the summary hold writing-mode names and counts only.
 *
 * Every check is collected into [problems] and asserted at the end, so one
 * run reports all of them. The whole class has a [BUDGET_MILLIS] budget; a
 * section that reaches it stops and says so as a problem.
 */
@OptIn(ExperimentalReadiumApi::class)
class ReaderRealBookWritingModeTest {
    private val problems = mutableListOf<String>()
    private val summary = JSONArray()
    private var startedAt = 0L
    private var failureShots = 0

    @Test
    fun noPageOfARealBookIsEverLaidOutInTheOtherDirection() = runBlocking {
        startedAt = SystemClock.elapsedRealtime()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val source = File(context.cacheDir, "jerreader-real-writing-mode-${UUID.randomUUID()}.epub")
        try {
            copyStagedBook(source)
        } catch (error: Throwable) {
            source.delete()
            throw error
        }
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        val stored = graph.publicationStore.resolvePublication(book.publicationFileName)
        val storedSnapshot = PublicationIntegrity.capture(stored)
        val originalLayout = graph.appSettings.preferences.value.layoutMode

        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            val intent = Intent(context, ReaderActivity::class.java)
                .putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
            runLayout(graph, book.id, intent, scroll = false, counts = pagedCounts)
            if (overBudget()) {
                problems += "the time budget ran out before the scrolling layout started"
            } else {
                runLayout(graph, book.id, intent, scroll = true, counts = scrollCounts)
            }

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

    /**
     * Copies the book the device script pushed, and checks it arrived whole.
     * Run without the script's argument (every androidTest from an IDE, say),
     * there is no book and the test is skipped.
     */
    private fun copyStagedBook(target: File) {
        val expected = InstrumentationRegistry.getArguments().getString(BYTES_ARGUMENT)?.toLongOrNull()
        assumeTrue(
            "Runs from scripts/safe_android_build.sh test with JERREADER_ANDROID_REAL_RUBY_EPUB",
            expected != null
        )
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val descriptor = instrumentation.uiAutomation.executeShellCommand("cat $STAGED_BOOK")
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        assertTrue(
            "The book staged at $STAGED_BOOK arrived with ${target.length()} of $expected bytes",
            target.length() == expected
        )
    }

    // ------------------------------------------------------------------
    // One layout (paginated or scrolling)
    // ------------------------------------------------------------------

    private class Counts(val coldStarts: Int, val jumps: Int, val turns: Int, val switches: Int)

    // SPEC 2.1: paginated 10 cold starts, 5 jumps, 20 turns each way, 10 switches;
    // scrolling needs at least 3, 2, 5 and 4.
    private val pagedCounts = Counts(coldStarts = 10, jumps = 5, turns = 20, switches = 10)
    private val scrollCounts = Counts(coldStarts = 3, jumps = 3, turns = 6, switches = 4)

    private class Stats(val name: String) {
        var steps = 0
        var pagesChecked = 0
        var firstLookMismatches = 0
        var maxSettleMillis = 0L
        var loadRecords = 0
        val chapters = mutableSetOf<String>()
        val modes = mutableSetOf<String>()

        fun toJson(): JSONObject = JSONObject()
            .put("section", name)
            .put("steps", steps)
            .put("pagesChecked", pagesChecked)
            .put("firstLookMismatches", firstLookMismatches)
            .put("maxSettleMillis", maxSettleMillis)
            .put("loadRecords", loadRecords)
            .put("chaptersVisited", chapters.size)
            .put("modesSeen", JSONArray(modes.sorted()))
    }

    private enum class Expect { HORIZONTAL, PUBLICATION_VERTICAL }

    private suspend fun runLayout(
        graph: com.jerreader.android.AppGraph,
        bookId: String,
        intent: Intent,
        scroll: Boolean,
        counts: Counts
    ) {
        val layout = if (scroll) "scroll" else "paged"
        if (!storeHorizontal(graph, bookId, intent, scroll, layout)) return

        // 1. Cold starts.
        val cold = Stats("$layout-cold-start")
        for (round in 1..counts.coldStarts) {
            if (overBudget("$layout cold start $round")) break
            coldStart(intent, layout, round, cold, shot = round == 1)
        }
        summary.put(cold.toJson())
        Log.i(TAG, "$layout cold starts: ${cold.toJson()}")

        // 2–4 in one session, started from the stored 横排 setting.
        if (overBudget("$layout session")) return
        ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
            val activity = waitForActivityAndNavigator(scenario)
            awaitFirstPageLoad(activity, "$layout session start")
            val navigator = navigator(activity)
            if (navigator == null) {
                problems += "$layout session: the navigator is gone"
                return
            }
            val publication = withContext(Dispatchers.Main) { activity.openedPublication }
            if (publication == null) {
                problems += "$layout session: no publication is open"
                return
            }
            val readingOrder = publication.readingOrder
            val tableOfContents = distinctByResource(flatten(publication.tableOfContents))
            val jumpLinks = if (tableOfContents.size >= JUMP_MINIMUM_CHAPTERS) tableOfContents else distinctByResource(readingOrder)
            if (readingOrder.size < 6) problems += "$layout: the book has only ${readingOrder.size} reading-order items; too few to cross chapters"

            jumps(activity, jumpLinks, counts.jumps, layout)
            turns(activity, readingOrder, counts.turns, layout)
            switches(activity, counts.switches, layout)
        }
    }

    /**
     * Opens the book once, sets 横排 (and scrolling or not), and waits for the
     * stored preferences to say so, so the cold starts that follow read it
     * from the library.
     */
    private suspend fun storeHorizontal(
        graph: com.jerreader.android.AppGraph,
        bookId: String,
        intent: Intent,
        scroll: Boolean,
        layout: String
    ): Boolean {
        ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
            val activity = waitForActivityAndNavigator(scenario)
            awaitFirstPageLoad(activity, "$layout setup")
            withContext(Dispatchers.Main) {
                activity.applyAppearance(
                    activity.currentAppearance.copy(orientation = ReaderTextOrientation.HORIZONTAL, scroll = scroll)
                )
            }
            repeat(100) {
                val saved = graph.repository.book(bookId)?.preferencesJson?.let {
                    decodeStoredReaderPreferences(it, ReaderAppearance()).appearance
                }
                if (saved != null && saved.orientation == ReaderTextOrientation.HORIZONTAL && saved.scroll == scroll) {
                    // Let the page that the change rebuilt finish before the activity closes.
                    delay(1_000)
                    return true
                }
                delay(100)
            }
        }
        problems += "$layout: the 横排 setting was not stored in the book's preferences within 10 s"
        return false
    }

    // ------------------------------------------------------------------
    // 1. Cold starts
    // ------------------------------------------------------------------

    private suspend fun coldStart(intent: Intent, layout: String, round: Int, stats: Stats, shot: Boolean) {
        val step = "$layout cold start $round"
        ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
            val activity = waitForActivityAndNavigator(scenario)
            stats.steps++
            if (!awaitFirstPageLoad(activity, step)) return@use
            delay(SETTLE_MILLIS)
            checkPages(activity, step, Expect.HORIZONTAL, stats)
            checkLoadRecords(activity, step, stats)
            if (shot) capture("android-writingmode-$layout-horizontal-cold")
        }
        // The next launch should not find this one's window still closing.
        delay(500)
    }

    /** Waits (at most 15 s) for the first page to report loaded; records a problem when it does not. */
    private suspend fun awaitFirstPageLoad(activity: ReaderActivity, step: String): Boolean {
        val deadline = SystemClock.elapsedRealtime() + PAGE_WAIT_MILLIS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (activity.writingModesAtPageLoad.isNotEmpty() && pageReady(activity)) return true
            delay(100)
        }
        problems += "$step: no page reported loaded within ${PAGE_WAIT_MILLIS / 1000} s"
        return false
    }

    // ------------------------------------------------------------------
    // 2. Chapter jumps
    // ------------------------------------------------------------------

    private suspend fun jumps(activity: ReaderActivity, links: List<Link>, count: Int, layout: String) {
        val stats = Stats("$layout-jumps")
        if (links.size < count) problems += "$layout jumps: the book offers only ${links.size} distinct chapters for $count jumps"
        val chosen = scatter(links, count)
        for ((index, link) in chosen.withIndex()) {
            if (overBudget("$layout jump ${index + 1}")) break
            val step = "$layout jump ${index + 1}"
            stats.steps++
            activity.writingModesAtPageLoad.clear()
            go(activity, link, step, stats)
            checkPages(activity, step, Expect.HORIZONTAL, stats)
            checkLoadRecords(activity, step, stats)
        }
        if (stats.chapters.size < minOf(count, links.size)) {
            problems += "$layout jumps: ${stats.chapters.size} different chapters reached by ${chosen.size} jumps"
        }
        summary.put(stats.toJson())
        Log.i(TAG, "$layout jumps: ${stats.toJson()}")
    }

    /** [count] links spread over the whole list, in an order that is neither forward nor backward. */
    private fun scatter(links: List<Link>, count: Int): List<Link> {
        if (links.isEmpty()) return emptyList()
        val take = minOf(count, links.size)
        val spread = (0 until take).map { links[((it + 0.5) * links.size / take).toInt().coerceIn(0, links.lastIndex)] }
        // Middle first, then the far end, the near end, and so on inward.
        val order = mutableListOf<Link>()
        val remaining = spread.toMutableList()
        var pickFromEnd = false
        order += remaining.removeAt(remaining.size / 2)
        while (remaining.isNotEmpty()) {
            order += if (pickFromEnd) remaining.removeAt(remaining.lastIndex) else remaining.removeAt(0)
            pickFromEnd = !pickFromEnd
        }
        return order
    }

    private suspend fun go(activity: ReaderActivity, link: Link, step: String, stats: Stats): Boolean {
        val navigator = navigator(activity)
        if (navigator == null) {
            problems += "$step: the navigator is gone"
            return false
        }
        val target = link.url().toString().substringBefore('#')
        val accepted = withContext(Dispatchers.Main) { navigator.go(link, animated = false) }
        if (!accepted) {
            problems += "$step: Readium did not accept the link"
            return false
        }
        val deadline = SystemClock.elapsedRealtime() + PAGE_WAIT_MILLIS
        while (SystemClock.elapsedRealtime() < deadline) {
            val href = currentHref(activity)
            if (href != null && href == target && pageReady(activity)) {
                stats.chapters += href
                delay(SETTLE_MILLIS)
                return true
            }
            delay(100)
        }
        problems += "$step: the page did not arrive within ${PAGE_WAIT_MILLIS / 1000} s"
        return false
    }

    // ------------------------------------------------------------------
    // 3. Page turns across chapters
    // ------------------------------------------------------------------

    private suspend fun turns(activity: ReaderActivity, readingOrder: List<Link>, count: Int, layout: String) {
        if (readingOrder.size < 6) return
        val middle = readingOrder.size / 2

        // Forward: start on the last page of a chapter, so the first turn crosses into the next one.
        val forward = Stats("$layout-turns-forward")
        val forwardStart = Stats("$layout-turns-forward-start")
        if (go(activity, readingOrder[middle + 1], "$layout forward start", forwardStart)) {
            turn(activity, forward = false, step = "$layout forward start (back to the end of the chapter before)", stats = forwardStart)
            delay(SETTLE_MILLIS)
            forward.chapters += currentHref(activity).orEmpty()
            repeatTurns(activity, forward = true, count = count, layout = layout, stats = forward)
        }
        summary.put(forward.toJson())
        Log.i(TAG, "$layout forward turns: ${forward.toJson()}")

        // Backward: start on the first page of a chapter, so the first turn crosses back.
        val backward = Stats("$layout-turns-backward")
        val backwardStart = Stats("$layout-turns-backward-start")
        if (go(activity, readingOrder[middle + 3], "$layout backward start", backwardStart)) {
            backward.chapters += currentHref(activity).orEmpty()
            repeatTurns(activity, forward = false, count = count, layout = layout, stats = backward)
        }
        summary.put(backward.toJson())
        Log.i(TAG, "$layout backward turns: ${backward.toJson()}")
    }

    private suspend fun repeatTurns(
        activity: ReaderActivity,
        forward: Boolean,
        count: Int,
        layout: String,
        stats: Stats
    ) {
        val direction = if (forward) "forward" else "backward"
        for (index in 1..count) {
            if (overBudget("$layout $direction turn $index")) break
            val step = "$layout $direction turn $index"
            stats.steps++
            activity.writingModesAtPageLoad.clear()
            if (!turn(activity, forward, step, stats)) break
            checkPages(activity, step, Expect.HORIZONTAL, stats)
            checkLoadRecords(activity, step, stats)
        }
        if (stats.chapters.size < 2) {
            problems += "$layout $direction turns: the $count turns stayed in ${stats.chapters.size} chapter(s) and never crossed a chapter boundary"
        }
    }

    /** One page turn through the activity's own 上一页/下一页, then waits for the locator to move and the page to be ready. */
    private suspend fun turn(activity: ReaderActivity, forward: Boolean, step: String, stats: Stats): Boolean {
        val before = withContext(Dispatchers.Main) { navigator(activity)?.currentLocator?.value }
        withContext(Dispatchers.Main) { activity.turnPageForTesting(forward) }
        val deadline = SystemClock.elapsedRealtime() + PAGE_WAIT_MILLIS
        while (SystemClock.elapsedRealtime() < deadline) {
            val now = withContext(Dispatchers.Main) { navigator(activity)?.currentLocator?.value }
            if (now != null && now != before && pageReady(activity)) {
                stats.chapters += now.href.toString().substringBefore('#')
                delay(SETTLE_MILLIS)
                return true
            }
            delay(100)
        }
        problems += "$step: the page did not turn within ${PAGE_WAIT_MILLIS / 1000} s"
        return false
    }

    // ------------------------------------------------------------------
    // 4. 排版方向 switched between 横排 and 原书
    // ------------------------------------------------------------------

    private suspend fun switches(activity: ReaderActivity, count: Int, layout: String) {
        val stats = Stats("$layout-switches")
        var shotOfOriginal = false
        for (index in 1..count) {
            if (overBudget("$layout switch $index")) break
            val toOriginal = index % 2 == 1
            val orientation = if (toOriginal) ReaderTextOrientation.PUBLICATION else ReaderTextOrientation.HORIZONTAL
            val step = "$layout switch $index (to ${if (toOriginal) "原书" else "横排"})"
            stats.steps++
            activity.writingModesAtPageLoad.clear()
            withContext(Dispatchers.Main) {
                activity.applyAppearance(activity.currentAppearance.copy(orientation = orientation))
            }
            awaitRebuiltPage(activity, step)
            delay(SETTLE_MILLIS)
            if (toOriginal) {
                checkPages(activity, step, Expect.PUBLICATION_VERTICAL, stats)
                if (!shotOfOriginal) {
                    shotOfOriginal = true
                    capture("android-writingmode-$layout-original")
                }
            } else {
                checkPages(activity, step, Expect.HORIZONTAL, stats)
                checkLoadRecords(activity, step, stats)
            }
        }
        summary.put(stats.toJson())
        Log.i(TAG, "$layout switches: ${stats.toJson()}")
    }

    /**
     * After a 排版方向 change the navigator is rebuilt. Waits (at most 15 s)
     * for a page of the new one: a page-load reading, or failing that (the
     * reading is only taken when no check round is running) a loaded WebView
     * after a few seconds.
     */
    private suspend fun awaitRebuiltPage(activity: ReaderActivity, step: String) {
        val started = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - started < PAGE_WAIT_MILLIS) {
            if (pageReady(activity)) {
                if (activity.writingModesAtPageLoad.isNotEmpty()) return
                val waited = SystemClock.elapsedRealtime() - started
                if (waited >= REBUILD_FALLBACK_MILLIS && withContext(Dispatchers.Main) { webViews(activity).isNotEmpty() }) return
            }
            delay(100)
        }
        problems += "$step: the rebuilt navigator showed no loaded page within ${PAGE_WAIT_MILLIS / 1000} s"
    }

    // ------------------------------------------------------------------
    // Checks
    // ------------------------------------------------------------------

    /**
     * Reads the body's computed writing mode of every WebView under the
     * navigator (the visible page and the ones Readium preloaded) until all
     * the loaded ones agree with [expect], at most [SETTLE_LIMIT_MILLIS].
     * For 横排 a mismatch on the very first reading counts as a problem
     * "first look": the page was, at least for a moment, laid out the other way.
     */
    private suspend fun checkPages(activity: ReaderActivity, step: String, expect: Expect, stats: Stats): Boolean {
        val started = SystemClock.elapsedRealtime()
        var first = true
        var last = emptyList<String>()
        while (true) {
            val modes = readModes(activity)
            last = modes
            val loaded = modes.filter { it != LOADING }
            val wrong = loaded.filterNot { satisfies(expect, it) }
            if (first) {
                first = false
                if (wrong.isNotEmpty()) {
                    stats.firstLookMismatches++
                    if (expect == Expect.HORIZONTAL) {
                        problems += "$step: first look, ${wrong.size} of ${loaded.size} pages were ${describe(wrong)} instead of horizontal-tb"
                    }
                }
            }
            if (loaded.isNotEmpty() && wrong.isEmpty()) {
                stats.pagesChecked += loaded.size
                stats.modes += loaded
                stats.maxSettleMillis = maxOf(stats.maxSettleMillis, SystemClock.elapsedRealtime() - started)
                return true
            }
            if (SystemClock.elapsedRealtime() - started > SETTLE_LIMIT_MILLIS) break
            delay(100)
        }
        val wanted = if (expect == Expect.HORIZONTAL) "horizontal-tb" else "vertical-rl"
        problems += "$step: pages still report ${describe(last)} after ${SETTLE_LIMIT_MILLIS / 1000} s; expected $wanted"
        if (failureShots < 3) {
            failureShots++
            capture("android-writingmode-failure-$failureShots")
        }
        return false
    }

    private fun satisfies(expect: Expect, computed: String): Boolean = when (expect) {
        Expect.HORIZONTAL -> ReaderWritingModeCss.matches("horizontal", computed)
        Expect.PUBLICATION_VERTICAL -> computed.trim().trim('"').lowercase() == "vertical-rl"
    }

    /** What every page reported when it finished loading must be horizontal-tb. */
    private fun checkLoadRecords(activity: ReaderActivity, step: String, stats: Stats) {
        val records = activity.writingModesAtPageLoad.toList()
        stats.loadRecords += records.size
        stats.modes += records
        val wrong = records.filterNot { ReaderWritingModeCss.matches("horizontal", it) }
        if (wrong.isNotEmpty()) {
            problems += "$step: ${wrong.size} of ${records.size} page-load readings were ${describe(wrong)} instead of horizontal-tb"
        }
    }

    private fun describe(modes: List<String>): String =
        modes.groupingBy { it.ifEmpty { "(empty)" } }.eachCount().entries
            .joinToString(", ") { "${it.key} x${it.value}" }

    private suspend fun readModes(activity: ReaderActivity): List<String> = withContext(Dispatchers.Main) {
        webViews(activity).map { evaluateOn(it, MODE_SCRIPT) }
    }

    private suspend fun evaluateOn(page: WebView, script: String): String =
        suspendCancellableCoroutine { continuation ->
            try {
                page.evaluateJavascript(script) { raw ->
                    if (continuation.isActive) {
                        continuation.resumeWith(Result.success(raw?.trim()?.trim('"')?.ifEmpty { null } ?: LOADING))
                    }
                }
            } catch (error: Throwable) {
                if (continuation.isActive) continuation.resumeWith(Result.success(LOADING))
            }
        }

    /** Every WebView with a page in it under the navigator's view: the visible page and the preloaded ones. */
    private fun webViews(activity: ReaderActivity): List<WebView> {
        val root = navigator(activity)?.publicationView ?: return emptyList()
        val found = mutableListOf<WebView>()
        fun visit(view: View) {
            if (view is WebView) {
                if (!view.url.isNullOrEmpty() && view.url != "about:blank") found += view
                return
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        visit(root)
        return found
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun flatten(links: List<Link>): List<Link> = links.flatMap { listOf(it) + flatten(it.children) }

    /** One link per resource (a table of contents often points at several places in one file). */
    private fun distinctByResource(links: List<Link>): List<Link> {
        val seen = mutableSetOf<String>()
        return links.filter { seen.add(it.url().toString().substringBefore('#')) }
    }

    private suspend fun currentHref(activity: ReaderActivity): String? =
        withContext(Dispatchers.Main) { navigator(activity)?.currentLocator?.value?.href?.toString()?.substringBefore('#') }

    private suspend fun pageReady(activity: ReaderActivity): Boolean = try {
        withContext(Dispatchers.Main) {
            navigator(activity)?.evaluateJavascript("document.readyState === 'complete' && !!document.body")
        } == "true"
    } catch (error: Throwable) {
        false
    }

    private fun navigator(activity: ReaderActivity): EpubNavigatorFragment? =
        activity.supportFragmentManager.fragments
            .filterIsInstance<EpubNavigatorFragment>()
            .firstOrNull { it.view != null }

    private fun waitForActivityAndNavigator(scenario: ActivityScenario<ReaderActivity>): ReaderActivity {
        var ready: ReaderActivity? = null
        repeat(150) {
            scenario.onActivity { activity -> if (navigator(activity) != null) ready = activity }
            ready?.let { return it }
            SystemClock.sleep(100)
        }
        error("ReaderActivity did not attach Readium's EPUB navigator")
    }

    private fun overBudget(step: String? = null): Boolean {
        val over = SystemClock.elapsedRealtime() - startedAt > BUDGET_MILLIS
        if (over && step != null) problems += "stopped before $step: the ${BUDGET_MILLIS / 60_000}-minute budget ran out"
        return over
    }

    /** The screen, as PNG, with the other device evidence. Nothing in it is asserted. */
    private suspend fun capture(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        // An idle main thread is not a drawn frame on this software-rendered emulator.
        SystemClock.sleep(1_500)
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try {
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }

    /** Per section: steps, pages checked, settle times, modes seen. No book text. */
    private fun writeSummary() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        File(directory, "android-writingmode-summary.json").writeText(
            JSONObject()
                .put("elapsedSeconds", (SystemClock.elapsedRealtime() - startedAt) / 1000)
                .put("sections", summary)
                .put("problems", JSONArray(problems))
                .toString(2)
        )
    }

    private companion object {
        const val TAG = "JerreaderWritingMode"
        const val STAGED_BOOK = "/data/local/tmp/JerreaderRealRubyBook.epub"
        const val BYTES_ARGUMENT = "jerreaderRealRubyBytes"
        const val LOADING = "loading"

        /** At most this long for a page to load, a jump to land, or a turn to happen. */
        const val PAGE_WAIT_MILLIS = 15_000L

        /** The product re-checks live pages for about 2 s; pages that still differ after this are a problem. */
        const val SETTLE_LIMIT_MILLIS = 5_000L

        /** A rebuilt navigator with a loaded page but no page-load reading is accepted after this. */
        const val REBUILD_FALLBACK_MILLIS = 3_000L

        /** Time a freshly laid out page gets before it is measured. */
        const val SETTLE_MILLIS = 300L

        /** The whole class must finish well inside 12 minutes. */
        const val BUDGET_MILLIS = 11 * 60_000L

        /** Fewer table-of-contents entries than this and the jumps use the reading order instead. */
        const val JUMP_MINIMUM_CHAPTERS = 6

        const val MODE_SCRIPT =
            "(function(){var b=document.body;if(!b)return 'loading';return getComputedStyle(b).writingMode||'';})()"
    }
}
