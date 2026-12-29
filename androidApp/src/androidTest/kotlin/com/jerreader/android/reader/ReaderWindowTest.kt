package com.jerreader.android.reader

import com.jerreader.android.ui.interfaceDensity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.test.createSyntheticEpub
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderTapArbitration
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.translation.MockTranslationService
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationService
import com.jerreader.shared.ui.TranslationCardState
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/**
 * 2.10.0 the reading window on a device (SPEC 2.3 and 2.4), the Android twin of
 * iOS `JerreaderWindowUITests`, on the synthetic book, offline with the mock
 * service. Taps and presses are real touch events through UiAutomation; the
 * window's own controls are tapped through accessibility, as TalkBack would.
 * The real-book cases (the vertical window and the line-end selection) are
 * [ReaderRealBookWindowTest].
 */
@OptIn(ExperimentalReadiumApi::class)
class ReaderWindowTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val density get() = instrumentation.targetContext.interfaceDensity

    @Test fun storefrontReaderLight() = storefrontReader(false)
    @Test fun storefrontReaderDark() = storefrontReader(true)

    private fun storefrontReader(dark: Boolean) = withReader(filler = 18, glass = true) { activity ->
        val name = if (dark) "u1-glass-dark-" else "u1-glass-light-"
        withContext(Dispatchers.Main) {
            val paper = if (dark) com.jerreader.shared.library.ReaderThemeOption.DARK
                else com.jerreader.shared.library.ReaderThemeOption.LIGHT
            activity.applyAppearance(activity.currentAppearance.copy(theme = paper, customBackgroundHex = ""))
        }
        delay(1600)
        capture(name + "reader")
        tapElement(activity, "english-word")
        waitForTranslation(activity)
        capture(name + "window")
    }

    // MARK: taps and the window's two ways out

    /**
     * A tap on a word (轻点翻译 off) opens the word window, not the full sheet;
     * 详细 closes the window and opens the sheet.
     */
    @Test
    fun tappingAWordOpensTheWordWindowAndOnlyDetailOpensThePanel() = withReader(quick = false) { activity ->
        // The first tap after the re-layout can fall into the protection window that follows a
        // page turn or scroll (SPEC: ReaderTapArbitration), which is a rule, not a fault: tap again.
        // "went" sits inside the left page-turn strip (paged, 轻点翻译 off): tap a word clear of the edges.
        tapWordIn(activity, "opened")
        if (!pollUntil(5_000, activity) { activity.currentWordLookupState != null }) {
            delay(1_600)
            tapWordIn(activity, "opened")
        }
        waitUntil("the word window", activity) { activity.currentWordLookupState != null }
        waitUntil("the word window's answer", activity, timeoutMillis = 60_000) {
            activity.currentWordLookupState.let { it != null && it !is com.jerreader.shared.ui.WordLookupCardState.Loading }
        }
        // 2.10.0 R2 (R1-窗口-4): the buttons are a fixed row under the window's body, so 详细 is there without
        // any scrolling, however long the entry, and it sits in the bottom 44 dp of the window.
        val detail = waitForNode("详细 on the word window", activity) { it.says("详细") }
        waitUntil("a measured window", activity) { activity.translationCardFrameForTesting != null }
        val frame = checkNotNull(activity.translationCardFrameForTesting)
        val detailBounds = Rect().also { detail.getBoundsInScreen(it) }
        // The window's frame is in screen pixels like the node's bounds (see translationCardFrameForTesting).
        val slack = 3 * density
        assertTrue(
            "详细 is not in the window's fixed bottom row: ${detailBounds.toShortString()} in window ${frame.toShortString()}",
            detailBounds.bottom <= frame.bottom + slack && detailBounds.top >= frame.bottom - 44 * density - slack
        )
        // Its body, when it holds more than it shows, scrolls above the row and the row stays: nothing to scroll here is fine too.
        val scrollable = findNode {
            it.className?.toString() != "android.webkit.WebView" &&
                it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD.toInt() } &&
                Rect().also { box -> it.getBoundsInScreen(box) }.let { box ->
                    box.top >= frame.top - slack && box.bottom <= frame.bottom + slack
                }
        }
        scrollable?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        delay(500)
        val afterNode = findNode { it.says("详细") } ?: fail("详细 is gone after the window's body was scrolled (window open: ${activity.isReaderWindowOpen()})")
        val after = Rect().also { afterNode.getBoundsInScreen(it) }
        assertEquals("The row moved while the body scrolled", detailBounds.top, after.top)
        assertFalse("A tap on a word opened the full sheet", activity.contextualLookupOpenForTesting)
        assertTrue("The word window is a window", activity.isReaderWindowOpen())
        capture("android-window-word")
        click(activity, "详细")
        waitUntil("the full sheet after 详细", activity) { activity.contextualLookupOpenForTesting }
        waitUntil("the window gone after 详细", activity) { activity.currentWordLookupState == null }
    }

    /**
     * R2 L-A2, the word window at its 272 dp: 发音, 加入生词本 and 详细 sit in one row, none folded
     * onto a second line or pressed against its neighbour, each at least 44 dp to touch.
     * What was measured goes to android-window-word-buttons.json.
     */
    @Test
    fun theWordWindowHoldsItsThreeButtonsInOneRowAt272Dp() = withReader(quick = false) { activity ->
        tapWordIn(activity, "opened")
        if (!pollUntil(5_000, activity) { activity.currentWordLookupState != null }) {
            delay(1_600)
            tapWordIn(activity, "opened")
        }
        waitUntil("the word window's answer", activity, timeoutMillis = 60_000) {
            activity.currentWordLookupState.let { it != null && it !is com.jerreader.shared.ui.WordLookupCardState.Loading }
        }
        waitForNode("详细 on the word window", activity) { it.says("详细") }
        waitUntil("a measured window", activity) { activity.translationCardFrameForTesting != null }
        delay(600)
        val frame = settledFrame(activity)
        // R6 乙: 发音 is an icon button (spoken 发音 / 停止发音); 加入生词本 and 详细 are capsules (spoken the same).
        val labels = listOf("发音", "停止发音", "加入生词本", "已加入生词本", "详细")
        val found = labels.mapNotNull { label ->
            findNode { it.says(label) }?.let { node ->
                // The touch target is the clickable around the text, not the text.
                var target: AccessibilityNodeInfo? = node
                while (target != null && !target.isClickable) target = target.parent
                label to Rect().also((target ?: node)::getBoundsInScreen)
            }
        }
        val detail = checkNotNull(found.firstOrNull { it.first == "详细" }) { "No 详细 on the word window" }
        assertTrue("Expected 发音 and 加入生词本 beside 详细, saw ${found.map { it.first }}", found.size >= 2)
        val widthDp = frame.width() / density
        val summary = found.joinToString(",") { (label, box) ->
            "{\"label\":\"$label\",\"leftDp\":${box.left / density},\"topDp\":${box.top / density},\"widthDp\":${box.width() / density},\"heightDp\":${box.height() / density}}"
        }
        saveSummary("android-window-word-buttons.json", "{\"windowWidthDp\": $widthDp, \"buttons\": [$summary]}")
        capture("android-window-word-buttons")
        assertEquals("The word window is 272 dp wide", 272.0, widthDp.toDouble(), 1.0)
        for ((label, box) in found) {
            assertTrue("$label is under 44 dp to touch: ${box.height() / density} dp", box.height() >= 44 * density - 1)
            assertTrue("$label leaves the window: $box in $frame", box.left >= frame.left - 1 && box.right <= frame.right + 1)
            assertTrue("$label is not in the row of 详细 (folded onto another line): $box vs ${detail.second}",
                abs(box.top - detail.second.top) <= 2 * density)
        }
        val ordered = found.sortedBy { it.second.left }
        for (index in 1 until ordered.size) {
            assertTrue("${ordered[index - 1].first} and ${ordered[index].first} overlap",
                ordered[index - 1].second.right <= ordered[index].second.left + 1)
        }
    }

    /**
     * R2 L-A2, how far the window's first frame is from its settled height: the window is sampled from the
     * moment it first has a frame until two reads agree; the first frame, the first frame with the translation
     * in and the settled one go to android-window-first-frame.json.
     */
    @Test
    fun theWindowsFirstFrameHeightIsMeasuredAgainstItsSettledHeight() = withReader { activity ->
        tapElement(activity, "english-word")
        class Sample(val atMillis: Long, val heightDp: Float, val answered: Boolean)
        val samples = mutableListOf<Sample>()
        val start = SystemClock.uptimeMillis()
        var settled: RectF? = null
        var unchanged = 0
        while (SystemClock.uptimeMillis() - start < 15_000) {
            val (frame, answered) = withContext(Dispatchers.Main) {
                activity.translationCardFrameForTesting?.let(::RectF) to (activity.currentTranslationState is TranslationCardState.Success)
            }
            if (frame != null) {
                val sample = Sample(SystemClock.uptimeMillis() - start, frame.height() / density, answered)
                if (samples.lastOrNull()?.heightDp == sample.heightDp && answered) unchanged += 1 else unchanged = 0
                samples += sample
                if (unchanged >= 6) { settled = frame; break }
            }
            delay(40)
        }
        val last = checkNotNull(settled) { "The window's height never settled" }
        val first = samples.first()
        val firstAnswered = samples.firstOrNull { it.answered } ?: first
        val settledDp = last.height() / density
        saveSummary("android-window-first-frame.json",
            "{\"firstFrameHeightDp\": ${first.heightDp}, \"firstFrameAtMs\": ${first.atMillis}, " +
                "\"firstAnsweredFrameHeightDp\": ${firstAnswered.heightDp}, \"firstAnsweredFrameAtMs\": ${firstAnswered.atMillis}, " +
                "\"settledHeightDp\": $settledDp, \"firstMinusSettledDp\": ${first.heightDp - settledDp}, " +
                "\"firstAnsweredMinusSettledDp\": ${firstAnswered.heightDp - settledDp}, \"samples\": ${samples.size}}")
    }

    /**
     * A tap away from the open window only closes it: the page does not turn
     * (an edge tap), and no new window opens (a tap on text).
     */
    @Test
    fun aTapAwayFromTheWindowOnlyClosesItAndTheReaderStaysOnItsPage() = withReader(filler = 80) { activity ->
        // A tap on other text: closed, and nothing new opens.
        tapElement(activity, "english-word")
        waitForTranslation(activity)
        val position = locatorProgress(activity)
        delay(600)
        val target = textClearOfWindow(activity, listOf("japanese-word", "japanese-sentence"))
        // What the page said of the window's selection when the tap came (the evidence for the
        // 2.10.0 fix: Readium forwards a tap only over a collapsed selection).
        val probeBefore = clickProbe(activity)
        tap(target)
        val closed = pollUntil(8_000, activity) { !activity.isReaderWindowOpen() }
        val probeAfter = clickProbe(activity)
        val taps = withContext(Dispatchers.Main) { activity.tapDiagnosticsForTesting }
        saveSummary("android-window-click-probe.json", "{\"before\": $probeBefore, \"after\": $probeAfter, \"closed\": $closed, \"native\": \"$taps\"}")
        if (!closed) fail("The window closed by a tap on text ($probeAfter; $taps)")
        delay(1_500)
        assertFalse("A tap away from the window opened a new one", activity.isReaderWindowOpen())
        assertEquals("The tap on text turned the page", position, locatorProgress(activity), 1e-9)
        capture("android-window-outside-tap")

        // The left edge strip, clear of the window: closed, the page stays.
        tapElement(activity, "english-word")
        waitForTranslation(activity)
        delay(600)
        val edge = PointF(screenWidth() * 0.08f, awayFromWindowY(activity))
        tap(edge)
        waitUntil("the window closed by an edge tap", activity) { !activity.isReaderWindowOpen() }
        delay(1_500)
        assertEquals("The edge tap turned the page", position, locatorProgress(activity), 1e-9)
        assertFalse("The edge tap opened a window", activity.isReaderWindowOpen())
    }

    /**
     * The window of a long press (the user's own selection, handles and all) is closed by a tap
     * on other text too, and that tap only closes it: same page, no new window.
     */
    @Test
    fun aTapAwayFromALongPressWindowOnlyClosesIt() = withReader(filler = 80) { activity ->
        longPress(screenPoint(activity, elementCenter(activity, "japanese-word"))!!)
        waitUntil("the long press's window", activity) { activity.currentTranslationState is TranslationCardState.Success }
        waitUntil("a measured window", activity) { activity.translationCardFrameForTesting != null }
        val position = locatorProgress(activity)
        // Several follow-up reads of the selection pass; the window must not close on its own.
        delay(1_500)
        assertTrue("The long press's window closed by itself", activity.isReaderWindowOpen())
        val target = textClearOfWindow(activity, listOf("english-word", "japanese-sentence"))
        val probeBefore = clickProbe(activity)
        tap(target)
        val closed = pollUntil(8_000, activity) { !activity.isReaderWindowOpen() }
        val probeAfter = clickProbe(activity)
        val taps = withContext(Dispatchers.Main) { activity.tapDiagnosticsForTesting }
        saveSummary("android-window-click-probe-longpress.json", "{\"before\": $probeBefore, \"after\": $probeAfter, \"closed\": $closed, \"native\": \"$taps\"}")
        if (!closed) fail("The window closed by a tap on text after a long press ($probeAfter; $taps)")
        delay(1_500)
        assertFalse("A tap away from the long press window opened a new one", activity.isReaderWindowOpen())
        assertEquals("The tap on text turned the page", position, locatorProgress(activity), 1e-9)
        capture("android-window-long-press-outside-tap")
    }

    /**
     * 2.10.0 the window follows the selection while its handles move, event-driven (no read every 300 ms):
     * a long press opens the window on a word; the selection then changes the way a dragged handle changes
     * it (a new range in the page, `selectionchange`), and the window translates what is now selected,
     * the page's notes having come through the follow channel; with the selection still, no note comes.
     */
    @Test
    fun theWindowFollowsAMovedSelectionByTheChannelAndStaysQuietWhileItStandsStill() = withReader { activity ->
        longPress(screenPoint(activity, elementCenter(activity, "japanese-word"))!!)
        waitUntil("the long press's window", activity) { activity.currentTranslationState is TranslationCardState.Success }
        waitUntil("a measured window", activity) { activity.translationCardFrameForTesting != null }
        val first = (withContext(Dispatchers.Main) { activity.currentTranslationState } as TranslationCardState.Success).sourceText
        // Let the channel open and the first notes (the long press's own selection settling) go by.
        delay(1_500)
        val quiet = withContext(Dispatchers.Main) { activity.selectionMovesForTesting() }
        delay(1_500)
        assertEquals("Notes came while the selection stood still", quiet, withContext(Dispatchers.Main) { activity.selectionMovesForTesting() })
        // What dragging an end handle does to the page's selection: the same selection, longer, never empty in
        // between (a new range made from nothing would end WebView's selection mode and with it the following).
        withContext(Dispatchers.Main) {
            navigator(activity)?.evaluateJavascript(
                "(() => { const selection = getSelection(); for (let i = 0; i < 3; i++) selection.modify('extend', 'forward', 'character');" +
                    " return selection.toString().length; })()"
            )
        }
        waitUntil("a note of the moved selection", activity) { activity.selectionMovesForTesting() > quiet }
        // The window answers the new selection: a translation of other text, or, for a single word, the word window.
        val followed = pollUntil(12_000, activity) {
            val state = activity.currentTranslationState
            (state is TranslationCardState.Success && state.sourceText != first) || activity.currentWordLookupState != null
        }
        val now = withContext(Dispatchers.Main) { activity.currentTranslationState }
        saveSummary("android-window-follow.json",
            "{\"followed\": $followed, \"firstLength\": ${first.length}, \"nowState\": \"${now?.let { it::class.simpleName }}\", " +
                "\"nowLength\": ${(now as? TranslationCardState.Success)?.sourceText?.length ?: -1}, " +
                "\"wordWindow\": ${withContext(Dispatchers.Main) { activity.currentWordLookupState != null }}, " +
                "\"movesAfterSelectionChange\": ${withContext(Dispatchers.Main) { activity.selectionMovesForTesting() }}, \"quietBefore\": $quiet, " +
                "\"lastRead\": \"${withContext(Dispatchers.Main) { activity.followDiagnosticsForTesting() }}\"}")
        if (!followed) fail("The window did not follow the moved selection (see android-window-follow.json)")
        assertTrue("The window closed while following", activity.isReaderWindowOpen())
        capture("android-window-follows-selection")
    }

    /** The back gesture closes the window first; the reader stays open. */
    @Test
    fun theBackGestureClosesTheWindowBeforeTheReader() = withReader { activity ->
        tapElement(activity, "english-word")
        waitForTranslation(activity)
        delay(400)
        back()
        waitUntil("the window closed by back", activity) { !activity.isReaderWindowOpen() }
        delay(500)
        assertFalse("The first back left the reader", activity.isFinishing)
        capture("android-window-back")
        back()
        waitUntil("the reader left by the second back", activity) { activity.isFinishing }
    }

    // MARK: long press

    /**
     * A long press opens the window at once, with no system menu (翻译、查词、
     * 划线/批注), and the window carries 划线 and 拷贝.
     */
    @Test
    fun aLongPressOpensTheWindowAtOnceWithItsOwnRowAndNoSystemMenu() = withReader { activity ->
        val menus = activity.selectionMenusOpenedForTesting()
        // A Japanese word: a long press on a single English word opens the word window instead.
        longPress(screenPoint(activity, elementCenter(activity, "japanese-word"))!!)
        waitUntil("the long press's window", activity) { activity.currentTranslationState is TranslationCardState.Success }
        assertTrue("WebView's selection did not start", activity.selectionMenusOpenedForTesting() > menus)
        assertTrue(allWindowNodes().none { it.says("划线") || it.says("拷贝") })
        click(activity, "更多翻译操作")
        click(activity, "其他操作")
        waitForNode("selection copy", activity) { it.says("拷贝原文") }
        waitForNode("quick highlight", activity) { it.says("快速划线") }
        for (menuItem in listOf("翻译", "查词", "划线/批注")) {
            assertTrue("The system menu offers $menuItem", allWindowNodes().none { it.says(menuItem) })
        }
        capture("android-window-long-press")
        val source = (activity.currentTranslationState as TranslationCardState.Success).sourceText.trim()
        val bookId = checkNotNull(activity.intent.getStringExtra(ReaderActivity.EXTRA_BOOK_ID))
        val records = (activity.application as JerreaderApplication).graph.readerRecords
        assertTrue(records.observeAnnotations(bookId).first().isEmpty())
        // Observe frames before the tap. The popup can still own the active
        // accessibility window while the two-second Compose notice is drawn.
        val decor = activity.window.decorView
        val drawn = CompletableDeferred<Long>()
        val observer = ViewTreeObserver.OnDrawListener {
            if (!drawn.isCompleted && hasHighlightNotice(decor)) drawn.complete(SystemClock.elapsedRealtime())
        }
        withContext(Dispatchers.Main) { decor.viewTreeObserver.addOnDrawListener(observer) }
        val started = SystemClock.elapsedRealtime()
        val noticeMs = try {
            click(activity, "快速划线")
            withTimeoutOrNull(10_000) { drawn.await() - started }
        } finally {
            withContext(Dispatchers.Main) { decor.viewTreeObserver.removeOnDrawListener(observer) }
        }
        if (noticeMs != null) {
            delay(300) // Allow the entrance animation to show before the screenshot.
            capture("android-window-highlight-saved", settle = false)
        }
        // Check Room even if the notice wasn't observed. A missing UI event
        // and a missing write should be distinguishable in the report.
        val rows = withTimeoutOrNull(10_000) { records.observeAnnotations(bookId).first { it.isNotEmpty() } }
        val saved = rows?.singleOrNull()
        instrumentation.sendStatus(2, Bundle().apply {
            putString("jerreaderHighlight", "noticeMs=$noticeMs rows=${rows?.size ?: 0} " +
                "sourceMatches=${saved?.selectedText?.trim() == source} emptyNote=${saved?.noteText?.isEmpty()}")
        })
        if (saved == null) fail("Expected one saved highlight, found ${rows?.size ?: 0}, noticeMs=$noticeMs")
        assertEquals(source, saved.selectedText.trim())
        assertTrue(saved.noteText.isEmpty())
        if (noticeMs == null) fail("Highlight saved but 已划线 was not visible")
    }

    private fun hasHighlightNotice(view: View): Boolean {
        fun hasText(node: SemanticsNode, inNotice: Boolean): Boolean {
            val notice = inNotice || node.config.contains(SemanticsProperties.LiveRegion)
            if (notice && node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "已划线" } == true &&
                !node.boundsInWindow.isEmpty) return true
            return node.children.any { hasText(it, notice) }
        }
        if (!view.isShown || view is WebView) return false
        if (view is RootForTest) return hasText(view.semanticsOwner.unmergedRootSemanticsNode, false)
        return view is ViewGroup && (view.childCount - 1 downTo 0).any { hasHighlightNotice(view.getChildAt(it)) }
    }

    /**
     * Text in the window still selects a part of itself by a long press
     * (the user's "绝对不能删"): the TextView holds a selection shorter than
     * its text, and the window stays open.
     */
    @Test
    fun textInsideTheWindowSelectsAPartOfItself() = withReader { activity ->
        tapElement(activity, "english-word")
        waitForTranslation(activity)
        delay(600)
        val node = waitForNode("the translation text", activity) {
            it.className?.toString() == "android.widget.TextView" && it.text?.contains("[测试译文]") == true
        }
        val bounds = Rect().also(node::getBoundsInScreen)
        val length = node.text.length
        longPress(PointF(bounds.left + 10 * density + bounds.width() * 0.15f, bounds.top + 12 * density))
        var start = -1
        var end = -1
        waitUntilOffMain("a selection inside the window text") {
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            val fresh = findNode { it.className?.toString() == "android.widget.TextView" && it.text?.contains("[测试译文]") == true }
            start = fresh?.textSelectionStart ?: -1
            end = fresh?.textSelectionEnd ?: -1
            start in 0 until end
        }
        assertTrue("The selection must be a part of the text, not all of it ($start..$end of $length)", end - start < length)
        assertTrue("Selecting closed the window", activity.isReaderWindowOpen())
        capture("android-window-text-selection")
    }

    /** Compare a software draw of the actual Readium viewport to its on-screen pixels. Synthetic text only. */
    @Test fun webViewBackgroundSample() = withReader(filler = 60) { activity ->
        val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val info = withContext(Dispatchers.Main) {
            val page = checkNotNull(pageWebView(activity))
            val origin = IntArray(2).also { page.getLocationOnScreen(it) }
            val visible = Rect()
            check(page.getGlobalVisibleRect(visible))
            check(visible.intersect(0, 0, screen.width, screen.height))
            val bitmap = Bitmap.createBitmap(visible.width(), visible.height(), Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.translate((origin[0] - visible.left - page.scrollX).toFloat(),
                (origin[1] - visible.top - page.scrollY).toFloat())
            val start = SystemClock.elapsedRealtimeNanos()
            page.draw(canvas)
            Triple(visible, bitmap, (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0)
        }
        val (bounds, sample, millis) = info
        try {
            val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
            File(directory, "u5-webview-sample.png").outputStream().use { sample.compress(Bitmap.CompressFormat.PNG, 100, it) }
            File(directory, "u5-webview-screen.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
            saveSummary("u5-webview-sample.json", JSONObject().put("x", bounds.left).put("y", bounds.top)
                .put("width", sample.width).put("height", sample.height).put("drawMs", millis).toString())
        } finally {
            screen.recycle()
            sample.recycle()
        }
    }

    @Test fun restoredEpubNote() = epubNote(false)
    @Test fun restoredEpubNoteAfterRelaunch() = epubNote(true)

    private fun epubNote(afterRestart: Boolean) = restoredNoteScenario("epub", afterRestart,
        create = { createSyntheticEpub(it) },
        open = { scenario ->
            val activity = waitForActivityAndNavigator(scenario)
            delay(1000)
            setOrientation(activity, ReaderTextOrientation.HORIZONTAL)
            activity
        },
        save = { activity, id ->
            val locator = withContext(Dispatchers.Main) {
                checkNotNull(navigator(activity)?.currentLocator?.value).toJSON().put("text", JSONObject()
                    .put("before", "She went home. Then she ").put("highlight", "opened").put("after", " a book."))
            }
            (activity.application as JerreaderApplication).graph.readerRecords
                .saveAnnotation(id, "EPUB", locator.toString(), "opened", "", "yellow", "", 0.0)
        },
        tap = { activity -> tap(checkNotNull(screenPoint(activity, englishWordCenter(activity, "opened")))) },
        capture = { capture(it) })

    @Test fun markedEpubTapWithOpenWindows() {
        val service = CountingTapService()
        withReader(service = service) { activity ->
            val graph = (activity.application as JerreaderApplication).graph
            val bookId = checkNotNull(activity.intent.getStringExtra(ReaderActivity.EXTRA_BOOK_ID))
            val locator = withContext(Dispatchers.Main) {
                checkNotNull(navigator(activity)?.currentLocator?.value).toJSON().put("text", JSONObject()
                    .put("before", "She went home. Then she ").put("highlight", "opened").put("after", " a book."))
            }
            val note = graph.readerRecords.saveAnnotation(bookId, "EPUB", locator.toString(), "opened", "本地批注", "yellow", "", 0.0)
            delay(1800)
            suspend fun target() = checkNotNull(screenPoint(activity, englishWordCenter(activity, "opened")))
            checkMarkedTap(activity, "epub", service, note.id, { target() }, ::tap)
            graph.readerRecords.deleteAnnotation(note.id)
            delay(1800)
            tap(target())
            waitForTranslation(activity)
            check(service.calls.get() == 1)
            instrumentation.sendStatus(2, Bundle().apply { putString("markedTap", "epub plain requests=0->1") })
            capture("audit-epub-plain-after-removing-mark")
        }
    }

    @Test fun resizedShortSelection() = resizedSelection("short")
    @Test fun resizedLongSelection() = resizedSelection("long")
    @Test fun resizedStreamingSelection() = resizedSelection("stream")
    @Test fun resizedMeaningSelection() = resizedSelection("word")

    private fun resizedSelection(kind: String) = withReader { activity ->
        val before = locatorProgress(activity)
        val line = "晨光 照进书房"
        val body = if (kind == "short") line else List(10) { "$line 第${it + 1}行" }.joinToString("\n")
        val answer = com.jerreader.shared.translation.TranslationResult(body,
            com.jerreader.shared.domain.LanguageCode.ENGLISH,
            com.jerreader.shared.domain.LanguageCode.CHINESE_SIMPLIFIED, "mock")
        val source = "The light came through the window."
        withContext(Dispatchers.Main) {
            if (kind == "word") {
                val card = previousWordCard("晨光 照进书房，清晨的光线")
                activity.showWordLookupForTesting(com.jerreader.shared.ui.WordLookupCardState.Loading(card.analysis))
                activity.showWordLookupForTesting(card)
            } else {
                activity.showTranslationForTesting(TranslationCardState.Loading(source))
                activity.showTranslationForTesting(TranslationCardState.Success(source, answer, isStreaming = kind == "stream"))
            }
        }
        waitUntil("placed $kind", activity) { activity.translationCardFrameForTesting != null }
        val start = settledFrame(activity)
        withContext(Dispatchers.Main) {
            activity.dragTranslationCardForTesting(-start.right, -start.bottom)
        }
        delay(400)
        val safe = withContext(Dispatchers.Main) { RectF(checkNotNull(activity.translationSafeAreaForTesting)) }
        val width = screenWidth()
        val height = instrumentation.targetContext.resources.displayMetrics.heightPixels.toFloat()
        for (shape in listOf("min", "max", "tall", "wide")) {
            val id = "$kind-$shape"
            val largeWidth = shape == "max" || shape == "wide"
            val largeHeight = shape == "max" || shape == "tall"
            val old = settledFrame(activity)
            // Inside the 44 dp touch target, with room to overshoot each clamp.
            drag(PointF(old.right - 6 * density, old.bottom - 6 * density),
                PointF(if (largeWidth) width - 2 else old.left + 145 * density,
                    if (largeHeight) height - 2 else old.top + 68 * density), 640)
            val resized = settledFrame(activity)
            check(kotlin.math.abs(resized.left - old.left) <= 2 * density &&
                kotlin.math.abs(resized.top - old.top) <= 2 * density) { "$id moved $old -> $resized" }
            check(if (largeWidth) width - resized.right < 20 * density else
                kotlin.math.abs(resized.width() / density - 200) < 2) { "$id width: $resized safe=$safe" }
            check(if (largeHeight) kotlin.math.abs(safe.bottom - resized.bottom) < 2 * density else
                kotlin.math.abs(resized.height() / density - 108) < 2) { "$id height: $resized safe=$safe" }
            if (kind == "stream") {
                withContext(Dispatchers.Main) {
                    activity.showTranslationForTesting(TranslationCardState.Success(source,
                        answer.copy(translatedText = body + "。".repeat(1 + listOf("min","max","tall","wide").indexOf(shape))),
                        isStreaming = true))
                }
                check(settledFrame(activity) == resized)
            }
            if (kind == "word") {
                if (largeHeight) {
                    waitForNode("fixed word actions", activity) { it.says("详细") }
                } else {
                    check(findNode { it.says("详细") } == null)
                    click(activity, "更多操作")
                    waitForNode("transparency", activity) { it.rangeInfo != null }
                    val adjusted = settledFrame(activity)
                    for (label in listOf("发音", "加入生词本", "详细")) {
                        val node = waitForNode(label, activity) { it.says(label) }
                        val bounds = Rect().also(node::getBoundsInScreen)
                        check(node.isVisibleToUser && !bounds.isEmpty && !RectF.intersects(RectF(bounds), adjusted))
                    }
                    capture("audit-selection-$id-more")
                    back()
                    waitForNode("word retained", activity) { it.says("关闭查词") }
                    check(settledFrame(activity) == resized)
                }
            }
            selectAndCopy(activity, id, resized)
            check(settledFrame(activity) == resized) { "$id selection moved the window" }
            val after = locatorProgress(activity)
            assertEquals(before, after, 0.0001)
            instrumentation.sendStatus(2, Bundle().apply {
                putString("jerreaderPosition", "$id after=$resized progress=$before->$after")
            })
        }
    }

    private suspend fun selectAndCopy(activity: ReaderActivity, id: String, box: RectF) {
        fun text(): AccessibilityNodeInfo? = findNode {
            it.className?.toString() == "android.widget.TextView" && it.text?.contains("晨光") == true
        }
        val scroll = withContext(Dispatchers.Main) { activity.windowScrollProbeForTesting?.state }
        if (scroll != null) withContext(Dispatchers.Main) {
            scroll.scrollTo(if (id.startsWith("word")) scroll.maxValue else 0)
        }
        delay(350)
        val node = checkNotNull(text()) { "$id no selectable body in $box" }
        val full = node.text.toString()
        val bounds = Rect().also(node::getBoundsInScreen)
        val top = maxOf(bounds.top.toFloat(), box.top + 44 * density)
        val bottom = minOf(bounds.bottom.toFloat(), box.bottom - 4 * density)
        val point = PointF(bounds.left + 15 * density, minOf(top + 10 * density, (top + bottom) / 2))
        check(box.contains(point.x, point.y)) { "$id $point not in $box text=$bounds" }
        longPress(point)
        var selected = ""
        waitUntilOffMain("$id partial selection at $point text=$bounds frame=$box") {
            val current = text() ?: return@waitUntilOffMain false
            val a = current.textSelectionStart
            val b = current.textSelectionEnd
            if (a >= 0 && b in (a + 1)..full.length && b - a < full.length) selected = full.substring(a, b)
            selected.isNotEmpty()
        }
        val copy = waitForNode("system copy for $id", activity) { node ->
            node.text?.toString() in listOf("复制", "Copy", "COPY") && node.packageName?.toString() != "com.android.systemui" &&
                node.className?.toString() != "android.widget.Button"
        }
        capture("audit-selection-$id")
        val action = Rect().also(copy::getBoundsInScreen)
        tap(PointF(action.exactCenterX(), action.exactCenterY()))
        waitUntilOffMain("$id copy did not copy the selection") {
            val copied = withContext(Dispatchers.Main) {
                val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
                clipboard.primaryClip?.getItemAt(0)?.text?.toString()
            }
            copied == selected && text()?.let { it.textSelectionEnd <= it.textSelectionStart } == true
        }
        instrumentation.sendStatus(2, Bundle().apply {
            putString("jerreaderSelection", "$id frame=$box copied=${selected.length}/${full.length}")
        })
    }

    @Test fun dragBothTranslationCorners() = withReader { activity ->
        tapElement(activity, "english-word")
        waitForTranslation(activity)
        val before = locatorProgress(activity)
        com.jerreader.android.test.checkReaderCorners("novel") {
            withContext(Dispatchers.Main) { activity.translationCardFrameForTesting }
        }
        assertEquals(before, locatorProgress(activity), 0.0001)
    }

    @Test fun dragBothWordCorners() = withReader(quick = false) { activity ->
        tapWordIn(activity, "opened")
        waitForNode("word window ready", activity) { it.says("详细") }
        com.jerreader.android.test.checkReaderCorners("word") {
            withContext(Dispatchers.Main) { activity.translationCardFrameForTesting }
        }
        waitForNode("word window restored", activity) { it.says("详细") }
        Unit
    }

    /** Silent, bounded device capture. Only our synthetic reader is on screen. */
    private suspend fun clip(name: String, body: suspend () -> Unit) {
        val ui = instrumentation.uiAutomation
        val tmp = "/data/local/tmp/jerreader-$name-${UUID.randomUUID()}.mp4"
        val recorder = ui.executeShellCommand("screenrecord --time-limit 7 --size 720x1564 --bit-rate 6000000 $tmp")
        try {
            delay(1100)
            body()
        } finally {
            val message = android.os.ParcelFileDescriptor.AutoCloseInputStream(recorder).bufferedReader().use { it.readText() }
            val out = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
            try {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("cat $tmp")).use { input ->
                    File(out, "$name.mp4").outputStream().use { input.copyTo(it) }
                }
                if (message.isNotBlank()) File(out, "$name-recorder.txt").writeText(message)
            } finally {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("rm -f $tmp")).use { it.readBytes() }
            }
        }
    }

    @Test fun selectTextInOfflineReadingAnswer() = withReader { activity ->
        val graph = (instrumentation.targetContext.applicationContext as JerreaderApplication).graph
        val original = graph.translationSettings.preferences.value.providerMode
        try {
            check(graph.translationService is MockTranslationService)
            graph.translationSettings.updateProviderMode(com.jerreader.shared.translation.TranslationProviderMode.DIRECT_API)
            tapElement(activity, "english-word")
            waitForTranslation(activity)
            click(activity, "更多翻译操作")
            click(activity, "AI 解读")
            val answer = waitForNode("offline comprehension", activity) { it.mentions(MockTranslationService.COMPREHENSION_TEXT) }
            val box = Rect().also(answer::getBoundsInScreen)
            longPress(PointF(box.left + 26 * density, box.top + 11 * density))
            capture("u5-ai-answer-selection")
            waitForNode("copy selected answer", activity) {
                it.mentions("复制") || it.mentions("Copy") || it.textSelectionEnd > it.textSelectionStart && it.textSelectionStart >= 0
            }
            assertTrue(activity.isReaderWindowOpen())
        } finally {
            graph.translationSettings.updateProviderMode(original)
        }
    }

    @Test fun sentenceOpeningClip() = withReader(filler = 24) { activity ->
        val point = checkNotNull(screenPoint(activity, elementCenter(activity, "english-word")))
        clip("u5-sentence") {
            tap(point)
            waitForTranslation(activity)
            delay(1850)
            capture("u5-sentence-open")
            back()
            delay(950)
            tap(point)
        }
        waitForTranslation(activity)
    }

    @Test fun turnAcrossChaptersAndBack() {
        val prefs = instrumentation.targetContext.getSharedPreferences("reader.surface", 0)
        val previous = prefs.all["turnEffect"] as? Int
        prefs.edit().putInt("turnEffect", 2).commit()
        try {
            withReader(edgesTurnPages = true, paperLanguage = "en") { activity ->
                suspend fun chapter() = withContext(Dispatchers.Main) {
                    navigator(activity)?.currentLocator?.value?.href?.toString()?.substringBefore('#')
                }
                val initial = checkNotNull(chapter())
                val from = PointF(screenWidth() * 0.78f, screenHeightMiddle())
                val to = PointF(screenWidth() * 0.22f, from.y)
                for (i in 1..5) {
                    if (chapter()?.endsWith("chapter-two.xhtml") == true) break
                    drag(from, to, 380)
                    delay(1800)
                }
                check(chapter()?.endsWith("chapter-two.xhtml") == true) { "Did not reach chapter two" }
                drag(to, from, 380)
                waitUntil("chapter one restored", activity) { chapter() == initial }
            }
        } finally {
            val edit = prefs.edit()
            if (previous == null) edit.remove("turnEffect") else edit.putInt("turnEffect", previous)
            edit.commit()
        }
    }

    @Test fun turnEnglishPaper() = turnPaper(false)
    @Test fun turnJapanesePaper() = turnPaper(true)

    fun turnEnglishFifty() = turnPaper(vertical = false, fiftyOnly = true)

    private fun turnPaper(vertical: Boolean, fiftyOnly: Boolean = false) {
        val prefs = instrumentation.targetContext.getSharedPreferences("reader.surface", 0)
        val previous = prefs.all["turnEffect"] as? Int
        prefs.edit().putInt("turnEffect", 2).commit()
        try {
            withReader(filler = 980, edgesTurnPages = true, paperLanguage = if (vertical) "ja" else "en") { activity ->
                if (vertical) setOrientation(activity, ReaderTextOrientation.VERTICAL)
                delay(1900)
                val width = screenWidth()
                val y = screenHeightMiddle()
                val direction = if (vertical) 1 else -1
                val start = PointF(width * (if (vertical) 0.21f else 0.79f), y)
                val end = PointF(width - start.x, y)
                if (fiftyOnly) {
                    waitUntil("first page ready", activity, 15_000) { activity.isPaperReady }
                    val samples = org.json.JSONArray()
                    repeat(50) { index ->
                        val last = locatorProgress(activity)
                        drag(start, end, 275)
                        delay(650)
                        waitUntil("paper turn ${index + 1}", activity, 15_000) {
                            locatorProgress(activity) > last && activity.isPaperReady
                        }
                        if ((index + 1) % 5 == 0) {
                            val memory = android.os.Debug.MemoryInfo()
                            android.os.Debug.getMemoryInfo(memory)
                            samples.put(JSONObject().put("turn", index + 1).put("pssKiB", memory.totalPss))
                            saveSummary("u6-english-turn-memory.json", samples.toString())
                        }
                    }
                    check(samples.length() == 10)
                    return@withReader
                }
                val before = locatorProgress(activity)
                val edge = if (vertical) 10 * density else width - 10 * density
                drag(PointF(edge, y), PointF(edge + direction * width * 0.26f, y), 320)
                delay(1100)
                assertEquals("10 dp belongs to the system", before, locatorProgress(activity), 0.0001)
                val key = if (vertical) "ja" else "en"
                fun paper(view: View): ReaderPaperView? {
                    if (view is ReaderPaperView) return view
                    if (view is ViewGroup) for (i in 0 until view.childCount) paper(view.getChildAt(i))?.let { return it }
                    return null
                }
                waitUntil("picture of the page", activity, 15_000) { activity.isPaperReady }
                val down = SystemClock.uptimeMillis()
                send(MotionEvent.ACTION_DOWN, start, down, down)
                var current = start
                var drawn = false
                try {
                    for (step in 1..12) {
                        delay(32)
                        current = PointF(start.x + (end.x - start.x) * step / 22, y)
                        send(MotionEvent.ACTION_MOVE, current, down, SystemClock.uptimeMillis())
                    }
                    delay(280)
                    drawn = withContext(Dispatchers.Main) {
                        paper(activity.window.decorView)?.let { it.isShown && it.progress in 0.02f..0.98f } == true
                    }
                    capture("u5-curl-$key-mid", settle = false)
                    for (step in 11 downTo 0) {
                        delay(28)
                        current = PointF(start.x + (end.x - start.x) * step / 22, y)
                        send(MotionEvent.ACTION_MOVE, current, down, SystemClock.uptimeMillis())
                    }
                } finally {
                    send(MotionEvent.ACTION_UP, current, down, SystemClock.uptimeMillis())
                }
                // A software-rendered guest draws about two frames a second.
                delay(1500)
                waitUntil("cancelled drag back on its page", activity, 10_000) {
                    activity.isPaperReady && abs(locatorProgress(activity) - before) < 0.0001
                }
                delay(800)
                assertEquals("A cancelled drag must restore progress", before, locatorProgress(activity), 0.0001)
                suspend fun advance() {
                    // Leave enough mid-turn frames for the software-rendered screen recording.
                    waitUntil("picture of the next page", activity, 15_000) { activity.isPaperReady }
                    val last = locatorProgress(activity)
                    drag(start, end, 850)
                    delay(1300)
                    waitUntil("next page", activity, 10_000) { locatorProgress(activity) > last }
                }
                clip(if (vertical) "u6-page-turn-ja" else "u5-page-turn") {
                    advance()
                    if (!vertical) advance()
                }
                val after = locatorProgress(activity)
                assertTrue("No forward movement: $before to $after", after > before)
                capture("u5-curl-$key-advanced")
                check(drawn) { "The page moved, but no curl was drawn: $key" }

            }
        } finally {
            val edit = prefs.edit()
            if (previous == null) edit.remove("turnEffect") else edit.putInt("turnEffect", previous)
            edit.commit()
        }
    }

    @Test fun rulerDragAndReturn() = withReader(filler = 640, paperLanguage = "en") { activity ->
        val bar = waitForNode("chapter ruler", activity) { it.mentions("快速调整阅读进度") || it.rangeInfo != null }
        val box = Rect().also(bar::getBoundsInScreen)
        val before = locatorProgress(activity)
        val down = SystemClock.uptimeMillis()
        fun at(fraction: Float) = PointF(box.left + fraction * box.width(), box.exactCenterY())
        send(MotionEvent.ACTION_DOWN, at(0.035f), down, down)
        try {
            for (step in 1..12) {
                delay(48)
                send(MotionEvent.ACTION_MOVE, at(0.035f + 0.047f * step), down, SystemClock.uptimeMillis())
            }
            delay(400)
            capture("u5-novel-ruler", settle = false)
        } finally {
            send(MotionEvent.ACTION_UP, at(0.6f), down, SystemClock.uptimeMillis())
        }
        waitUntil("ruler lands", activity) { locatorProgress(activity) > before }
        val origin = waitForNode("return to reading position", activity) { it.mentions("回到原处") }
        tap(Rect().also(origin::getBoundsInScreen).let { PointF(it.exactCenterX(), it.exactCenterY()) })
        waitUntil("ruler returned to origin", activity) { abs(locatorProgress(activity) - before) < 0.0001 }
    }

    // MARK: opacity, flick

    /**
     * The first row of 更多 is the 透明度 slider; it writes the same setting
     * the reading settings read, as 100 minus what it shows.
     */
    @Test
    fun theOpacityPanelInMoreChangesTheSharedSetting() = withReader(filler = 30) { activity ->
        tapElement(activity, "english-word")
        waitForTranslation(activity)
        click(activity, "更多翻译操作")
        val slider = waitForNode("the transparency slider", activity) { it.rangeInfo != null }
        val prefs = instrumentation.targetContext.getSharedPreferences("reader.surface", 0)
        fun otherReaders() = prefs.all.filterKeys { it.startsWith("pdf.") || it.startsWith("comic.") }
        val baseline = otherReaders()
        capture("android-window-opacity-panel")
        val target = 0.45f
        val arguments = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target) }
        check(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, arguments)) {
            "The slider took no progress"
        }
        waitUntil("novel opacity", activity) { prefs.getInt("novel.plain", -1) == 55 }
        waitForNode("45% in 更多", activity) { it.mentions("45%") }
        capture("android-window-opacity-55")
        val card = RectF(checkNotNull(activity.translationCardFrameForTesting))
        val panel = Rect().also(slider::getBoundsInScreen)
        check(!RectF.intersects(card, RectF(panel))) { "Transparency slider $panel covers translation $card" }
        for (percent in listOf(0, 10, 20, 25, 50, 75, 85, 100)) {
            val control = waitForNode("novel opacity slider", activity) { it.rangeInfo != null }
            val args = Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, percent / 100f)
            }
            check(control.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
            waitUntil("novel transparency $percent", activity) { prefs.getInt("novel.plain", -1) == 100 - percent }
            waitForNode("$percent% reported", activity) { it.says("$percent%") }
            delay(350)
            val after = waitForNode("opacity control", activity) { it.rangeInfo != null }
            assertEquals(panel, Rect().also(after::getBoundsInScreen))
            assertEquals(card, activity.translationCardFrameForTesting)
            capture("android-window-opacity-$percent")
            back()
            waitUntilOffMain("更多 dismissed with card intact") {
                findNode { it.rangeInfo != null && it.mentions("透明度") } == null &&
                    findNode { it.says("更多翻译操作") } != null
            }
            delay(400)
            capture("android-paper-closed-$percent")
            assertEquals(100 - percent, prefs.getInt("novel.plain", -1))
            click(activity, "更多翻译操作")
            waitForNode("restored $percent%", activity) { it.says("$percent%") }
        }
        // Physical drag both ways after re-opening at 100%. Confirm that
        // pressing the thumb itself does not jump and release does not revert.
        val y = panel.exactCenterY()
        val thumb = PointF(panel.right - density * 14, y)
        val down = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, thumb, down, down)
        val afterDown = try {
            delay(250)
            prefs.getInt("novel.plain", -1)
        } finally {
            send(MotionEvent.ACTION_UP, thumb, down, SystemClock.uptimeMillis())
        }
        assertEquals(0, afterDown)
        val left = PointF(panel.left + density, y)
        drag(thumb, left, 950)
        waitForNode("drag to zero", activity) { it.says("0%") }
        capture("android-paper-drag-zero")
        drag(PointF(panel.left + density * 14, y), PointF(panel.exactCenterX(), y), 950)
        waitUntil("drag from zero", activity) { prefs.getInt("novel.plain", -1) in 45..55 }
        val released = prefs.getInt("novel.plain", -1)
        delay(800)
        assertEquals(released, prefs.getInt("novel.plain", -1))
        capture("android-paper-drag-back")
        val atDefault = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 0.08f) }
        val control = waitForNode("slider for the default", activity) { it.rangeInfo != null }
        check(control.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, atDefault))
        waitUntil("novel paper at the default", activity) { prefs.getInt("novel.plain", -1) == 92 }
        waitForNode("8% at the default", activity) { it.mentions("8%") }
        capture("android-window-opacity-reset")
        assertEquals(baseline, otherReaders())
    }

    /**
     * A quick drag of the header past the speed threshold throws the window
     * away; a slow short one only moves it.
     */
    @Test
    fun aFlickOfTheHeaderClosesTheWindowAndASlowDragOnlyMovesIt() = withReader { activity ->
        tapElement(activity, "english-word")
        waitForTranslation(activity)
        delay(600)
        var frame = settledFrame(activity)
        val grip = PointF(frame.centerX(), frame.top + 22 * density)
        // Slow and short: 25 dp over a second.
        drag(grip, PointF(grip.x, grip.y + 25 * density), durationMillis = 1_000)
        delay(600)
        assertTrue("A slow drag closed the window", activity.isReaderWindowOpen())
        val moved = settledFrame(activity)
        assertTrue("A slow drag did not move the window: $frame -> $moved", moved != frame)
        capture("android-window-slow-drag")
        frame = moved
        // Fast: 130 dp in 100 ms.
        val from = PointF(frame.centerX(), frame.top + 22 * density)
        drag(from, PointF(from.x, from.y + 130 * density), durationMillis = 100)
        waitUntil("the window thrown away", activity) { !activity.isReaderWindowOpen() }
    }

    // MARK: edges

    /**
     * The edge strips turn pages by the book's reading direction: right for
     * the next page in horizontal text, left in vertical.
     */
    @Test
    fun theEdgeStripsTurnPagesTowardsTheReadingDirection() = withReader(filler = 120, edgesTurnPages = true) { activity ->
        for (vertical in listOf(false, true)) {
            setOrientation(activity, if (vertical) ReaderTextOrientation.VERTICAL else ReaderTextOrientation.HORIZONTAL)
            // The strip that turns forward follows the book's page direction (the arbitration's input is
            // Readium's reading progression): the synthetic book is left to right, so it is the right one
            // in both layouts; a Japanese vertical book is right to left and has it on the left.
            val rtl = withContext(Dispatchers.Main) {
                navigator(activity)?.settings?.value?.readingProgression ==
                    org.readium.r2.navigator.preferences.ReadingProgression.RTL
            }
            val forward = PointF(if (rtl) screenWidth() * 0.08f else screenWidth() * 0.92f, screenHeightMiddle())
            val backward = PointF(screenWidth() - forward.x, forward.y)
            val before = locatorProgress(activity)
            // The tap rules ignore a tap soon after a page turn or re-layout (1.5 s).
            delay(2_200)
            tap(forward)
            if (!pollUntil(10_000, activity) { locatorProgress(activity) > before + 1e-6 }) {
                fail("The next page did not come, vertical=$vertical (${withContext(Dispatchers.Main) { activity.tapDiagnosticsForTesting }})")
            }
            val after = locatorProgress(activity)
            delay(2_200)
            tap(backward)
            waitUntil("back to the first page, vertical=$vertical", activity) { locatorProgress(activity) < after - 1e-6 }
            capture("android-window-edges-" + if (vertical) "vertical" else "horizontal")
            // R2 L-A2 evidence: which strip turned forward, by the reading progression Readium reported.
            saveSummary("android-window-edges-${if (vertical) "vertical" else "horizontal"}.json",
                "{\"vertical\": $vertical, \"readingProgressionIsRtl\": $rtl, \"forwardStrip\": \"${if (rtl) "left" else "right"}\", \"forwardTurned\": true, \"backTurned\": true}")
        }
    }

    /**
     * 顶部悬浮 is a preference, not permission to cover the sentence being translated (2.10.0, as iOS): a tap on
     * the line at the top of the page, with the window set to float at the top, gets a window that does not
     * touch that line, which a window at the top would; a sentence further down gets the window at the top.
     */
    @Test
    fun aTopBannerWindowNeverCoversTheSentenceItIsAbout() = withReader { activity ->
        val context = instrumentation.targetContext
        val settings = ((context.applicationContext as JerreaderApplication).graph).translationSettings
        val original = settings.preferences.value.displayMode
        try {
            settings.updateDisplayMode(com.jerreader.shared.translation.TranslationDisplayMode.TOP_BANNER)
            delay(500)
            val line = cssRectOnScreen(activity, "body > p")
            val top = PointF(line.centerX(), line.centerY())
            tap(top)
            waitForTranslation(activity)
            delay(600)
            val frame = settledFrame(activity)
            saveSummary("android-window-top-banner.json",
                "{\"windowTopDp\": ${frame.top / density}, \"windowBottomDp\": ${frame.bottom / density}, \"lineTopDp\": ${line.top / density}, \"lineBottomDp\": ${line.bottom / density}}")
            capture("android-window-top-banner-over-first-line")
            assertFalse("The window covers the line it is about: window=$frame line=$line", RectF.intersects(frame, line))
        } finally {
            settings.updateDisplayMode(original)
        }
    }

    /**
     * R6 key pages, shots only: the synthetic book as it opens, in the standard layout whose bars always show
     * (reader-book, and the same screen for the top and the bottom bar).
     */
    @Test
    fun keyPageReaderOpensWithItsBars() = withReader { _ ->
        delay(1_000)
        capture("reader-book__default__android")
        capture("reader-chrome-top__default__android")
        capture("reader-chrome-bottom__default__android")
    }

    // MARK: helpers

    /** Resolve actual text on the current page, then touch the screen. A
     * translated mock result by itself is not proof we hit the intended text. */
    @Test
    fun tapSentencesAcrossBothWritingModesWithoutMovingThePage() = withReader(tapGrid = true) { activity ->
        val results = org.json.JSONArray()
        val issues = mutableListOf<String>()
        for (orientation in listOf(ReaderTextOrientation.HORIZONTAL, ReaderTextOrientation.VERTICAL)) {
            setOrientation(activity, orientation)
            delay(1800)
            val mode = if (orientation == ReaderTextOrientation.HORIZONTAL) "h" else "v"
            val grid = visibleSentenceGrid(activity)
            val targets = grid.getJSONArray("targets")
            val original = locatorProgress(activity)
            capture("tap-grid-$mode-before")
            // The outermost vertical column may lie inside the OS gesture strip.
            // Exercise that tap too, but expect no lookup and no page turn there.
            val edgePoints = grid.getJSONArray("edges")
            for (index in 0 until edgePoints.length()) {
                val item = edgePoints.getJSONObject(index)
                val point = checkNotNull(screenPoint(activity, PointF(
                    item.getDouble("x").toFloat(), item.getDouble("y").toFloat()
                )))
                tap(point)
                delay(900)
                val progress = locatorProgress(activity)
                val (open, diagnostics) = withContext(Dispatchers.Main) {
                    activity.isReaderWindowOpen() to activity.tapDiagnosticsForTesting
                }
                item.put("tapX", point.x).put("tapY", point.y)
                    .put("before", original).put("after", progress)
                    .put("open", open).put("gate", diagnostics)
                saveSummary("tap-edge-$mode.json", grid.toString())
                capture("tap-edge-$mode-$index")
                assertFalse("window in system gesture area: $diagnostics", open)
                assertEquals("system edge turned a page", original, progress, 0.00001)
            }
            for (i in 0 until targets.length()) {
                val target = targets.getJSONObject(i)
                val label = "tap-grid-$mode-$i"
                val point = checkNotNull(screenPoint(activity, PointF(
                    target.getDouble("x").toFloat(), target.getDouble("y").toFloat()
                )))
                tap(point)
                delay(400)
                target.put("gate", withContext(Dispatchers.Main) { activity.tapDiagnosticsForTesting })
                    .put("tapX", point.x).put("tapY", point.y)
                saveSummary("tap-attempt-$mode.json", grid.toString())
                waitForTranslation(activity)
                val card = settledFrame(activity)
                val (sentence, selection) = withContext(Dispatchers.Main) {
                    (activity.currentTranslationState as TranslationCardState.Success).sourceText to
                        checkNotNull(activity.translationSelectionFrameForTesting())
                }
                capture(label)
                click(activity, "关闭翻译")
                waitUntil("dismiss $label", activity) { !activity.isReaderWindowOpen() }
                val progress = locatorProgress(activity)
                fun rectangle(r: RectF) = org.json.JSONArray(listOf(r.left, r.top, r.right, r.bottom))
                val overlap = RectF()
                if (overlap.setIntersect(card, selection)) issues += "$label: $overlap"
                if (sentence.trim() != target.getString("sentence")) issues += "$label: wrong sentence $sentence"
                if (abs(progress - original) > 0.00001) issues += "$label: reading position changed"
                results.put(target.put("label", label).put("tapX", point.x).put("tapY", point.y)
                    .put("actual", sentence).put("card", rectangle(card)).put("selection", rectangle(selection))
                    .put("overlapPx", overlap.width() * overlap.height()).put("before", original).put("after", progress))
                saveSummary("tap-grid.json", results.toString())
            }
            capture("tap-grid-$mode-after")
        }
        assertTrue(issues.joinToString(), issues.isEmpty())
    }

    private suspend fun visibleSentenceGrid(activity: ReaderActivity): org.json.JSONObject {
        // Mirror screenPoint's transform and the publication view's actual density.
        val (left, right) = withContext(Dispatchers.Main) {
            val view = checkNotNull(navigator(activity)?.publicationView)
            val web = checkNotNull(pageWebView(activity))
            val origin = IntArray(2).also(view::getLocationOnScreen)
            val page = IntArray(2).also(web::getLocationOnScreen)
            val edge = ReaderTapArbitration.SYSTEM_EDGE * view.resources.displayMetrics.density
            val offset = origin[0] - page[0]
            check(web.width > 0)
            (offset + edge) / web.width to (offset + view.width - edge) / web.width
        }
        val script = """
            (() => {
              const glyphs=[], range=document.createRange();
              const w=innerWidth, h=innerHeight;
              for (const span of document.querySelectorAll('[data-spot]')) {
                const lines=Array.from(span.getClientRects());
                if (!lines.length || !lines.every(r => r.left>=0 && r.right<=w && r.top>=0 && r.bottom<=h)) continue;
                const text=span.firstChild;
                for (let i=0;i<text.length-1;i++) {
                  if (/[0-9]/.test(text.data[i])) continue;
                  range.setStart(text,i); range.setEnd(text,i+1);
                  const r=range.getBoundingClientRect();
                  if (r.width && r.height) glyphs.push({sentence:text.data,x:r.left+r.width/2,y:r.top+r.height/2});
                }
              }
              const minX=$left*w, maxX=$right*w;
              const usable=glyphs.filter(g=>g.x>minX+1 && g.x<maxX-1);
              const targets=[], edges=[];
              const closest=(list,x,y)=>{
                const distance=g=>Math.hypot(g.x/w-x,g.y/h-y);
                return list.reduce((a,b)=>distance(a)<distance(b)?a:b);
              };
              for (const x of [0,1]) {
                const edge=closest(glyphs,x,0);
                if (edge.x<minX-1 || edge.x>maxX+1) edges.push(edge);
              }
              for (const y of [0,.5,1]) for (const x of [0,.5,1]) {
                targets.push({...closest(usable,x,y),w,h});
              }
              return JSON.stringify({minX,maxX,targets,edges});
            })()
        """.trimIndent()
        val raw = withContext(Dispatchers.Main) { navigator(activity)?.evaluateJavascript(script) }
        return checkNotNull(decodeJsonObject(checkNotNull(raw)))
    }

    /** Place the same word at opposite corners and in the centre, using
     * the real glyph rectangles after pagination. This also exercises the
     * no-entry path without any online dictionary. */
    @Test
    fun wordWindowAtThreeLocationsAndUnknownDetail() = withReader(quick = false, wordGrid = true) { activity ->
        val script = """
            (() => {
              const words=[];
              for (const span of document.querySelectorAll('[data-placed-word]')) {
                const rects=Array.from(span.getClientRects());
                if (rects.length!==1) continue;
                const r=rects[0], x=(r.left+r.right)/2, y=(r.top+r.bottom)/2;
                if (x<24 || x>innerWidth-24 || r.top<0 || r.bottom>innerHeight) continue;
                words.push({x,y,word:span.textContent});
              }
              const find=(x,y,word)=>{
                const score=r=>Math.hypot(r.x/innerWidth-x,r.y/innerHeight-y);
                return words.filter(r=>r.word===word).sort((a,b)=>score(a)-score(b))[0];
              };
              return JSON.stringify({targets:[find(0,0,'opened'),find(.5,.5,'opened'),
                find(1,1,'opened'),find(.5,.5,'zylberquax')]});
            })()
        """.trimIndent()
        val raw = withContext(Dispatchers.Main) { navigator(activity)?.evaluateJavascript(script) }
        val items = checkNotNull(decodeJsonObject(checkNotNull(raw))).getJSONArray("targets")
        val original = locatorProgress(activity)
        val evidence = org.json.JSONArray()
        for (index in 0 until items.length()) {
            val item = items.getJSONObject(index)
            val point = checkNotNull(screenPoint(activity, PointF(
                item.getDouble("x").toFloat(), item.getDouble("y").toFloat()
            )))
            tap(point)
            waitUntil("word answer at $index", activity, timeoutMillis = 30000) {
                val state = activity.currentWordLookupState
                state != null && state !is com.jerreader.shared.ui.WordLookupCardState.Loading
            }
            waitForNode("word actions", activity) { it.says("详细") }
            val (word, anchor) = withContext(Dispatchers.Main) {
                checkNotNull(activity.currentWordLookupState).analysis.surfaceForm to
                    checkNotNull(activity.translationSelectionFrameForTesting())
            }
            val card = settledFrame(activity)
            fun rect(r: RectF) = org.json.JSONArray(listOf(r.left, r.top, r.right, r.bottom))
            evidence.put(item.put("actual", word).put("tapX", point.x).put("tapY", point.y)
                .put("anchor", rect(anchor)).put("card", rect(card)).put("before", original))
            capture("word-location-$index")
            saveSummary("word-location.json", evidence.toString())
            assertEquals(item.getString("word"), word)
            assertFalse("word covered at $index", RectF.intersects(card, anchor))
            when (index) {
                0 -> {
                    click(activity, "更多操作")
                    val slider = waitForNode("paper slider", activity) { it.rangeInfo != null }
                    val sliderBox = RectF(Rect().also(slider::getBoundsInScreen))
                    val cardAfter = settledFrame(activity)
                    capture("word-location-paper")
                    assertFalse(sliderBox.isEmpty)
                    assertFalse("更多 covers word card", RectF.intersects(sliderBox, cardAfter))
                    assertFalse("更多 covers selection", RectF.intersects(sliderBox, anchor))
                    check(!RectF.intersects(anchor, cardAfter))
                    back()
                    waitForNode("word retained", activity) { it.says("关闭查词") }
                    capture("word-location-paper-closed")
                    click(activity, "关闭查词")
                }
                1 -> back()
                2 -> {
                    click(activity, "加入生词本")
                    waitForNode("word saved", activity) { it.says("已加入生词本") || it.says("已加入") }
                    capture("word-location-added")
                    click(activity, "关闭查词")
                }
                else -> {
                    assertTrue(findNode { it.says("加入生词本") } == null)
                    click(activity, "详细")
                    waitUntil("unknown word detail", activity) { activity.contextualLookupOpenForTesting }
                    // The offline lookup shows a separate alert above the detail sheet.
                    val unavailable = checkNotNull(com.jerreader.shared.lexical.LexicalLookupFailure.ServiceUnavailable.message)
                    waitForNode("offline lookup alert", activity) { it.says("无法完成查词") }
                    waitForNode("offline lookup reason", activity) { it.says(unavailable) }
                    capture("word-location-unavailable")
                    click(activity, "好")
                    waitForNode("detail retained after alert", activity) { it.says("语境查词") }
                    waitForNode("unknown query retained", activity) { it.isEditable && it.says(word) }
                    assertTrue(findNode { it.says("无法完成查词") } == null)
                    capture("word-location-detail")
                    back()
                    waitUntil("detail dismissed", activity) { !activity.contextualLookupOpenForTesting }
                }
            }
            waitUntil("word window dismissed", activity) { !activity.isReaderWindowOpen() }
            delay(550)
            val progress = locatorProgress(activity)
            item.put("after", progress)
            saveSummary("word-location.json", evidence.toString())
            capture("word-location-closed-$index")
            assertFalse(activity.isFinishing)
            assertEquals(original, progress, 0.00001)
        }
    }

    @Test
    fun lateSelectionAnswerCannotDisplaceANewerWordLookup() {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finished = kotlinx.coroutines.CompletableDeferred<Unit>()
        val delayed = object : TranslationService {
            override val identifier = "delayed-offline"
            override suspend fun translate(request: TranslationRequest) =
                withContext(kotlinx.coroutines.NonCancellable) {
                    kotlinx.coroutines.withTimeout(30_000) { release.await() }
                    MockTranslationService().translate(request).also { finished.complete(Unit) }
                }
        }
        withReader(quick = false, service = delayed) { activity ->
            try {
                val target = englishWordCenter(activity, "opened")
                longPress(checkNotNull(screenPoint(activity, elementCenter(activity, "japanese-word"))))
                waitUntil("translation pending", activity) { activity.currentTranslationState is TranslationCardState.Loading }
                val word = withContext(Dispatchers.Main) { checkNotNull(activity.lookupAtForTesting(target)) }
                release.complete(Unit)
                kotlinx.coroutines.withTimeout(10_000) { finished.await() }
                delay(600)
                withContext(Dispatchers.Main) {
                    assertEquals(word, activity.currentWordLookupState)
                    assertTrue(activity.currentTranslationState == null)
                }
                capture("android-window-late-selection")
            } finally {
                release.complete(Unit)
            }
        }
    }

    private fun withReader(
        filler: Int = 0,
        glass: Boolean = false,
        quick: Boolean = true,
        edgesTurnPages: Boolean = false,
        tapGrid: Boolean = false,
        wordGrid: Boolean = false,
        paperLanguage: String? = null,
        service: TranslationService = MockTranslationService(),
        body: suspend (ReaderActivity) -> Unit
    ) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val originalService = graph.translationService
        val originalSettings = graph.translationSettings.preferences.value
        val originalLayout = graph.appSettings.preferences.value.layoutMode
        val originalTheme = graph.appSettings.preferences.value.theme
        val source = File(context.cacheDir, "jerreader-window-${UUID.randomUUID()}.epub")
        createSyntheticEpub(source, fillerParagraphs = filler, tapGrid = tapGrid, wordGrid = wordGrid, paperLanguage = paperLanguage)
        source.setLastModified(1_700_700_000_000)
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        try {
            val stored = PublicationIntegrity.capture(graph.publicationStore.resolvePublication(book.publicationFileName))
            if (glass) graph.appSettings.updateTheme(com.jerreader.shared.ui.JerreaderAccent.OCEAN)
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            graph.translationService = service
            graph.translationSettings.updateQuickTranslationEnabled(quick)
            graph.translationSettings.updateQuickTranslationUnit(QuickTranslationUnit.SENTENCE)
            // Choose the edge policy for this case and restore all three modes on exit.
            graph.translationSettings.updateDisablesTapPageTurns(!edgesTurnPages)
            graph.translationSettings.updateWindowOutsideTap(ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY)
            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val activity = waitForActivityAndNavigator(scenario)
                delay(1_000)
                // Paginated, as the page-turn and edge rules are about pages.
                val current = withContext(Dispatchers.Main) { activity.currentAppearance }
                if (current.scroll) {
                    withContext(Dispatchers.Main) { activity.applyAppearance(current.copy(scroll = false)) }
                }
                setOrientation(activity, current.orientation.let { ReaderTextOrientation.HORIZONTAL })
                // The page-turn / scroll protection window of the tap rules (1.5 s) must have run out.
                delay(2_000)
                body(activity)
            }
            assertTrue("fixture changed", PublicationIntegrity.isUnchanged(sourceSnapshot))
            assertTrue("stored EPUB changed", PublicationIntegrity.isUnchanged(stored))
        } finally {
            if (glass) graph.appSettings.updateTheme(originalTheme)
            graph.appSettings.updateLayoutMode(originalLayout)
            graph.translationService = originalService
            graph.translationSettings.updateQuickTranslationEnabled(originalSettings.quickTranslationEnabled)
            graph.translationSettings.updateQuickTranslationUnit(originalSettings.quickTranslationUnit)
            graph.translationSettings.updateEdgeMode(originalSettings.readerEdgeMode)
            graph.translationSettings.updateWindowOutsideTap(originalSettings.windowOutsideTap)
            // Never moved (null) goes back to never moved: a leftover 0.55 would show in every later capture.
            originalSettings.windowOpacity?.let(graph.translationSettings::updateWindowOpacity)
                ?: graph.translationSettings.clearWindowOpacity()
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    private fun screenWidth() = instrumentation.targetContext.resources.displayMetrics.widthPixels.toFloat()
    private fun screenHeightMiddle() = instrumentation.targetContext.resources.displayMetrics.heightPixels * 0.5f

    /** A y on the page where the window is not, for a tap on the edge strip. */
    private fun awayFromWindowY(activity: ReaderActivity): Float {
        val frame = checkNotNull(activity.translationCardFrameForTesting) { "No window frame" }
        val height = instrumentation.targetContext.resources.displayMetrics.heightPixels
        val middle = height * 0.5f
        return if (middle in (frame.top - 12 * density)..(frame.bottom + 12 * density)) {
            if (frame.top > height * 0.45f) height * 0.3f else height * 0.7f
        } else middle
    }

    /** A screen point on the first paragraph (or else one of [ids]) clear of the window by 12 dp. */
    private suspend fun textClearOfWindow(activity: ReaderActivity, ids: List<String>): PointF {
        val frame = checkNotNull(activity.translationCardFrameForTesting) { "No window frame" }
        val clear = RectF(frame).apply { inset(-12f * density, -12f * density) }
        val candidates = listOf(firstParagraphCenter(activity)) + ids.map { elementCenter(activity, it) }
        val target = candidates.firstNotNullOfOrNull { css ->
            screenPoint(activity, css)?.takeUnless { clear.contains(it.x, it.y) }
        }
        return checkNotNull(target) { "No text lies clear of the window: $frame" }
    }

    /** The page's record of the last click (selection state, counts only), as JSON text. */
    private suspend fun clickProbe(activity: ReaderActivity): String {
        val raw = withContext(Dispatchers.Main) {
            navigator(activity)?.evaluateJavascript("JSON.stringify(globalThis.__jerreaderClickProbe || null)")
        } ?: "null"
        // evaluateJavascript hands a JSON string back quoted.
        return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: raw
    }

    private fun saveSummary(name: String, json: String) {
        File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
            .resolve(name).writeText(json)
    }

    private suspend fun pollUntil(timeoutMillis: Long, activity: ReaderActivity, condition: suspend () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (withContext(Dispatchers.Main) { condition() }) return true
            delay(100)
        }
        return false
    }

    private suspend fun waitForTranslation(activity: ReaderActivity) {
        waitUntil("a translated window", activity) { activity.currentTranslationState is TranslationCardState.Success }
        waitUntil("a measured window", activity) { activity.translationCardFrameForTesting != null }
    }

    /** The window's frame once two reads 150 ms apart agree. */
    private suspend fun settledFrame(activity: ReaderActivity): RectF {
        var previous: RectF? = null
        repeat(40) {
            delay(150)
            val now = withContext(Dispatchers.Main) { activity.translationCardFrameForTesting?.let(::RectF) }
            if (now != null && now == previous) return now
            previous = now
        }
        error("The window kept moving")
    }

    private suspend fun locatorProgress(activity: ReaderActivity): Double = withContext(Dispatchers.Main) {
        // totalProgression stays null on the synthetic book (the footer reads 0%): the place in the chapter, then.
        navigator(activity)?.currentLocator?.value?.locations?.let { (it.position ?: 0) * 10.0 + (it.progression ?: 0.0) } ?: 0.0
    }

    private suspend fun setOrientation(activity: ReaderActivity, orientation: ReaderTextOrientation) {
        val current = withContext(Dispatchers.Main) { activity.currentAppearance }
        if (current.orientation != orientation) {
            withContext(Dispatchers.Main) { activity.applyAppearance(current.copy(orientation = orientation)) }
        }
        val forced = orientation == ReaderTextOrientation.VERTICAL
        repeat(150) {
            val applied = withContext(Dispatchers.Main) { navigator(activity)?.settings?.value }
            val ready = withContext(Dispatchers.Main) {
                navigator(activity)?.evaluateJavascript(
                    "document.readyState === 'complete' && typeof globalThis.__jerreaderNativeSelectionSchedule === 'function'"
                )
            } == "true"
            if (applied != null && applied.verticalText == forced && ready) {
                delay(800)
                return
            }
            delay(100)
        }
        error("Readium did not lay the book out with orientation=$orientation")
    }

    // MARK: touch

    private suspend fun tapElement(activity: ReaderActivity, id: String) {
        delay(300)
        tap(checkNotNull(screenPoint(activity, elementCenter(activity, id))) { "The page is not on screen" })
    }

    private suspend fun tapWordIn(activity: ReaderActivity, word: String) {
        delay(300)
        tap(checkNotNull(screenPoint(activity, englishWordCenter(activity, word))) { "The page is not on screen" })
    }

    private fun tap(point: PointF) {
        val down = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, point, down, down)
        SystemClock.sleep(60)
        send(MotionEvent.ACTION_UP, point, down, down + 60)
        instrumentation.waitForIdleSync()
    }

    private fun longPress(point: PointF) {
        val down = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, point, down, down)
        SystemClock.sleep(LONG_PRESS_MILLIS)
        send(MotionEvent.ACTION_UP, point, down, down + LONG_PRESS_MILLIS)
        instrumentation.waitForIdleSync()
    }

    private fun drag(from: PointF, to: PointF, durationMillis: Long) {
        val steps = 12
        val down = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, from, down, down)
        for (step in 1..steps) {
            SystemClock.sleep(durationMillis / steps)
            val at = PointF(from.x + (to.x - from.x) * step / steps, from.y + (to.y - from.y) * step / steps)
            send(MotionEvent.ACTION_MOVE, at, down, down + durationMillis * step / steps)
        }
        send(MotionEvent.ACTION_UP, to, down, down + durationMillis)
        instrumentation.waitForIdleSync()
    }

    private fun send(action: Int, point: PointF, down: Long, time: Long) {
        val event = MotionEvent.obtain(down, time, action, point.x, point.y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
    }

    private fun back() {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            check(instrumentation.uiAutomation.injectInputEvent(
                KeyEvent(time, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK, 0), true))
        }
    }

    // MARK: accessibility

    private fun AccessibilityNodeInfo.says(label: String): Boolean =
        text?.toString()?.lineSequence()?.any { it.trim() == label } == true || contentDescription?.toString() == label

    private fun AccessibilityNodeInfo.mentions(value: String): Boolean =
        text?.toString()?.contains(value) == true || contentDescription?.toString()?.contains(value) == true

    private fun allWindowNodes(): List<AccessibilityNodeInfo> {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            found += node
            for (index in 0 until node.childCount) visit(node.getChild(index))
        }
        // Every window (a popup and a floating toolbar are windows of their own), else the active one.
        val automation = instrumentation.uiAutomation
        runCatching {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
        }
        val roots = automation.windows.mapNotNull { it.root }
        if (roots.isEmpty()) visit(automation.rootInActiveWindow) else roots.forEach(::visit)
        return found
    }

    private fun findNode(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        allWindowNodes().firstOrNull(matches)

    private suspend fun waitForNode(
        what: String,
        activity: ReaderActivity,
        matches: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo {
        repeat(80) {
            instrumentation.waitForIdleSync()
            findNode(matches)?.let { return it }
            delay(100)
        }
        fail("Not on screen: $what")
    }

    private suspend fun click(activity: ReaderActivity, label: String) {
        var node: AccessibilityNodeInfo? = waitForNode(label, activity) { it.says(label) }
        while (node != null && !node.isClickable) node = node.parent
        check(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Could not tap $label" }
        com.jerreader.android.test.recordControl(instrumentation, label)
        delay(300)
    }

    private suspend fun waitUntil(what: String, activity: ReaderActivity, timeoutMillis: Long = 10_000, condition: suspend () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (withContext(Dispatchers.Main) { condition() }) return
            delay(100)
        }
        fail("Timed out waiting for $what")
    }

    /** For conditions that ask accessibility, which must not be asked from the main thread. */
    private suspend fun waitUntilOffMain(what: String, timeoutMillis: Long = 10_000, condition: suspend () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            delay(150)
        }
        fail("Timed out waiting for $what")
    }

    private fun fail(message: String): Nothing {
        runCatching {
            val nodes = allWindowNodes().joinToString("\n") {
                "text=${it.text}; description=${it.contentDescription}; class=${it.className}; clickable=${it.isClickable}"
            }
            val name = "android-window-failure-" + message.filter { it.isLetterOrDigit() }.take(40)
            File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
                .resolve("$name.txt").writeText(nodes)
            capture(name)
        }
        error(message)
    }

    private fun capture(name: String, settle: Boolean = true) {
        if (settle) {
            instrumentation.waitForIdleSync()
            // An idle main thread is not a drawn frame on the software-rendered emulator.
            SystemClock.sleep(1_500)
        }
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try { File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }

    // MARK: the page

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

    private suspend fun elementCenter(activity: ReaderActivity, id: String): PointF = cssCenter(activity, "#$id")

    /** The first body paragraph (a Chinese line above the sentences the tests open windows on). */
    private suspend fun firstParagraphCenter(activity: ReaderActivity): PointF = cssCenter(activity, "body > p")

    /** The centre of the word \"[word]\" in the English sentence: clear of the page-turn strips at the edges. */
    private suspend fun englishWordCenter(activity: ReaderActivity, word: String): PointF {
        repeat(100) {
            val raw = withContext(Dispatchers.Main) {
                navigator(activity)?.evaluateJavascript(
                    """
                    (() => {
                      const paragraph = document.getElementById('english-sentence');
                      if (!paragraph) return null;
                      const walker = document.createTreeWalker(paragraph, NodeFilter.SHOW_TEXT);
                      while (walker.nextNode()) {
                        const node = walker.currentNode;
                        const at = node.data.indexOf('$word');
                        if (at < 0) continue;
                        const range = document.createRange();
                        range.setStart(node, at);
                        range.setEnd(node, at + ${word.length});
                        const rect = range.getBoundingClientRect();
                        return JSON.stringify({x: rect.left + rect.width / 2, y: rect.top + rect.height / 2});
                      }
                      return null;
                    })()
                    """.trimIndent()
                )
            }
            raw?.let(::decodeJsonObject)?.let { json -> return PointF(json.getDouble("x").toFloat(), json.getDouble("y").toFloat()) }
            delay(100)
        }
        error("The word is not on the page: $word")
    }

    /** The element's box on the screen, in pixels. */
    private suspend fun cssRectOnScreen(activity: ReaderActivity, selector: String): RectF {
        repeat(100) {
            val raw = withContext(Dispatchers.Main) {
                navigator(activity)?.evaluateJavascript(
                    """
                    (() => {
                      const element = document.querySelector('$selector');
                      if (!element) return null;
                      const rect = element.getBoundingClientRect();
                      return JSON.stringify({l: rect.left, t: rect.top, r: rect.right, b: rect.bottom});
                    })()
                    """.trimIndent()
                )
            }
            val json = raw?.let(::decodeJsonObject)
            if (json != null) {
                val topLeft = screenPoint(activity, PointF(json.getDouble("l").toFloat(), json.getDouble("t").toFloat()))
                val bottomRight = screenPoint(activity, PointF(json.getDouble("r").toFloat(), json.getDouble("b").toFloat()))
                if (topLeft != null && bottomRight != null) return RectF(topLeft.x, topLeft.y, bottomRight.x, bottomRight.y)
            }
            delay(100)
        }
        error("Readium did not expose the test element box: $selector")
    }

    private suspend fun cssCenter(activity: ReaderActivity, selector: String): PointF {
        repeat(100) {
            val raw = withContext(Dispatchers.Main) {
                navigator(activity)?.evaluateJavascript(
                    """
                    (() => {
                      const element = document.querySelector('$selector');
                      if (!element) return null;
                      const rect = element.getBoundingClientRect();
                      return JSON.stringify({x: rect.left + rect.width / 2, y: rect.top + rect.height / 2});
                    })()
                    """.trimIndent()
                )
            }
            raw?.let(::decodeJsonObject)?.let { json -> return PointF(json.getDouble("x").toFloat(), json.getDouble("y").toFloat()) }
            delay(100)
        }
        error("Readium did not expose the test element position: $selector")
    }

    private fun pageWebView(activity: ReaderActivity): WebView? {
        val found = mutableListOf<WebView>()
        fun visit(view: View) {
            if (view is WebView) found += view
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        navigator(activity)?.publicationView?.let(::visit)
        val rect = Rect()
        return found.filter { it.isShown && it.getGlobalVisibleRect(rect) }
            .maxByOrNull { if (it.getGlobalVisibleRect(rect)) rect.width() * rect.height() else 0 }
    }

    /** A point in the page's CSS pixels, on the screen. */
    private suspend fun screenPoint(activity: ReaderActivity, css: PointF): PointF? {
        val cssWidth = withContext(Dispatchers.Main) { navigator(activity)?.evaluateJavascript("innerWidth") }
            ?.toFloatOrNull()?.takeIf { it > 0f } ?: return null
        return withContext(Dispatchers.Main) {
            val webView = pageWebView(activity) ?: return@withContext null
            val at = IntArray(2).also(webView::getLocationOnScreen)
            val scale = webView.width / cssWidth
            PointF(at[0] + css.x * scale, at[1] + css.y * scale)
        }
    }

    private fun decodeJsonObject(raw: String): JSONObject? {
        if (raw == "null") return null
        return when (val decoded = JSONTokener(raw).nextValue()) {
            is JSONObject -> decoded
            is String -> JSONObject(decoded)
            else -> null
        }
    }

    private companion object {
        const val LONG_PRESS_MILLIS = 1_200L
    }
}
