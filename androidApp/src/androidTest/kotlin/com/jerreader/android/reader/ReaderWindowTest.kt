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
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.test.createSyntheticEpub
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderTapArbitration
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.translation.MockTranslationService
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.ui.TranslationCardState
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
        waitForNode("划线 in the window", activity) { it.says("划线") }
        waitForNode("拷贝 in the window", activity) { it.says("拷贝") }
        for (menuItem in listOf("翻译", "查词", "划线/批注")) {
            assertTrue("The system menu offers $menuItem", allWindowNodes().none { it.says(menuItem) })
        }
        capture("android-window-long-press")
        click(activity, "划线")
        waitForNode("已划线 after 划线", activity) { it.says("已划线") }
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

    // MARK: opacity, flick

    /**
     * 更多 › 窗口不透明度… opens the small panel; its slider writes the same
     * setting the reading settings read.
     */
    @Test
    fun theOpacityPanelInMoreChangesTheSharedSetting() = withReader { activity ->
        tapElement(activity, "english-word")
        waitForTranslation(activity)
        click(activity, "更多翻译操作")
        click(activity, "窗口不透明度…")
        val slider = waitForNode("the opacity slider", activity) { it.rangeInfo != null }
        capture("android-window-opacity-panel")
        val target = 0.55f
        val arguments = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target) }
        check(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, arguments)) {
            "The slider took no progress"
        }
        val graph = (instrumentation.targetContext.applicationContext as JerreaderApplication).graph
        waitUntil("the stored opacity", activity) {
            graph.translationSettings.preferences.value.windowOpacity?.let { abs(it - target) < 0.011 } == true
        }
        // The reading settings read the same key.
        val fresh = AndroidTranslationSettingsStore(instrumentation.targetContext)
        assertEquals(target.toDouble(), fresh.preferences.value.windowOpacity ?: -1.0, 0.011)
        waitForNode("55% in the panel", activity) { it.mentions("55%") }
        capture("android-window-opacity-55")
        val prefs = instrumentation.targetContext.getSharedPreferences("reader.surface", 0)
        val activeBlur = com.jerreader.shared.ui.readerBlurLevel
        assertEquals(prefs.getInt("blur", 2).coerceIn(0, 3), activeBlur.value)
        for ((level, label) in listOf("关", "轻", "中", "强").withIndex()) {
            click(activity, label)
            waitUntil("blur level $level", activity) { prefs.getInt("blur", -1) == level }
            assertEquals(level, activeBlur.value)
            assertEquals(target.toDouble(), graph.translationSettings.preferences.value.windowOpacity ?: -1.0, 0.011)
        }
        capture("android-window-opacity-blurred")
        click(activity, "重置")
        waitUntil("blur restored", activity) { prefs.getInt("blur", -1) == 2 }
        assertEquals(2, activeBlur.value)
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

    private fun withReader(
        filler: Int = 0,
        quick: Boolean = true,
        edgesTurnPages: Boolean = false,
        body: suspend (ReaderActivity) -> Unit
    ) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val originalService = graph.translationService
        val originalSettings = graph.translationSettings.preferences.value
        val originalLayout = graph.appSettings.preferences.value.layoutMode
        val source = File(context.cacheDir, "jerreader-window-${UUID.randomUUID()}.epub")
        createSyntheticEpub(source, fillerParagraphs = filler)
        source.setLastModified(1_700_700_000_000)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            graph.translationService = MockTranslationService()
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
        } finally {
            graph.appSettings.updateLayoutMode(originalLayout)
            graph.translationService = originalService
            graph.translationSettings.updateQuickTranslationEnabled(originalSettings.quickTranslationEnabled)
            graph.translationSettings.updateQuickTranslationUnit(originalSettings.quickTranslationUnit)
            graph.translationSettings.updateEdgeMode(originalSettings.readerEdgeMode)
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

    private fun capture(name: String) {
        instrumentation.waitForIdleSync()
        // An idle main thread is not a drawn frame on the software-rendered emulator.
        SystemClock.sleep(1_500)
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
