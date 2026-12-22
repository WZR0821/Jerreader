package com.jerreader.android.reader

import com.jerreader.android.ui.interfaceDensity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderTapArbitration
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.translation.MockTranslationService
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.ui.TranslationCardState
import com.jerreader.shared.ui.BookSearchPhase
import com.jerreader.android.test.AccessibilityDriver
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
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
 * 2.10.0 on the developer's own real Japanese book, the Android twin of the two
 * real-book cases in iOS `JerreaderSelectionUITests`, for the user's two
 * pictures:
 *
 *  - picture 2 (vertical): a tapped sentence's window keeps clear of the tapped
 *    column, stays on the screen, and its text ends on a whole row; a long press
 *    on the same kanji keeps the window off the pressed column too;
 *  - picture 1 (horizontal): a sentence that begins with a one-kanji ruby at the
 *    end of a line and goes on in the next is one outline.
 *
 * The page names the sentences by geometry (a one-kanji ruby, last on its line,
 * that starts a sentence); nothing of the book's text is written to the report.
 * The book is staged by scripts/android_device_validation.py as for
 * [ReaderRealRubyBookTest] and never enters the repository. Screenshots and the
 * numbers (frames and counts only) go to learning-ui.
 */
@OptIn(ExperimentalReadiumApi::class)
class ReaderRealBookWindowTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val problems = mutableListOf<String>()
    private val summary = JSONArray()

    @Test
    fun verticalDragSettlesAndExpansionPreservesTheGlyph() = withBook { activity ->
        val driver = AccessibilityDriver(instrumentation, "reading")
        withContext(Dispatchers.Main) {
            activity.applyAppearance(activity.currentAppearance.copy(scroll = false, orientation = ReaderTextOrientation.VERTICAL))
        }
        delay(1700)
        check(setOrientation(activity, ReaderTextOrientation.VERTICAL))
        val ruby = findRuby(activity, VISIBLE_RUBY_SCRIPT, "vertical")
        val graph = (instrumentation.targetContext.applicationContext as JerreaderApplication).graph
        graph.translationSettings.updateQuickTranslationUnit(QuickTranslationUnit.PARAGRAPH)
        delay(850)
        suspend fun number(script: String) = evaluate(activity, script)?.trim('"')?.toDoubleOrNull() ?: -1.0
        val before = number("Math.abs(scrollX)")
        checkNotNull(tapUntilWindow(activity, ruby.kanjiRect, "expanded"))
        val small = settledFrame(activity)
        if (driver.findNode { with(driver) { it.says("原文") } } != null) {
            driver.click("原文")
        } else {
            driver.click("更多翻译操作")
            driver.click("展开原文")
        }
        delay(1300)
        val big = settledFrame(activity)
        val glyph = kanjiOnScreen(activity, ruby)
        val hidden = withContext(Dispatchers.Main) {
            check(activity.bookSource.isExpanded)
            activity.windowScrollProbeForTesting?.hiddenPx
        }
        summary.put(JSONObject().put("expanded", big.toShortString()).put("glyph", glyph.toShortString())
            .put("hiddenPx", hidden).put("small", small.toShortString()))
        driver.capture("vertical-expanded")
        if (RectF.intersects(big, glyph) || big.height() < small.height() - 1) problems += "expansion $big glyph $glyph"
        withContext(Dispatchers.Main) { activity.dismissTranslationForTesting() }
        delay(900)
        val dm = instrumentation.targetContext.resources.displayMetrics
        suspend fun drag(distance: Float) {
            val t = SystemClock.uptimeMillis()
            fun finger(action: Int, x: Float) =
                send(action, PointF(dm.widthPixels * x, dm.heightPixels * .45f), t, SystemClock.uptimeMillis())
            finger(MotionEvent.ACTION_DOWN, .36f)
            for (i in 1..16) {
                SystemClock.sleep(30)
                finger(MotionEvent.ACTION_MOVE, .36f + distance * i / 16)
            }
            SystemClock.sleep(280)
            finger(MotionEvent.ACTION_UP, .36f + distance)
            delay(1050)
        }
        drag(.288f)
        val after = number("Math.abs(scrollX)")
        val base = number("window.__jrPages?.nearest()")
        val pages = number("window.__jrPages?.cuts.length")
        summary.put(JSONObject().put("before", before).put("after", after).put("index", base).put("pages", pages))
        if (kotlin.math.abs(before - after) > 1 || base < 0) problems += "slow drag $before -> $after index $base"
        drag(.50f)
        suspend fun checkPage(index: Int) {
            if (!waitFor(2500) {
                    number("Math.abs(Math.abs(scrollX)-window.__jrPages.at($index))") in 0.0..1.0
                }) error("Expected $index, got " + evaluate(activity, "[scrollX,window.__jrPages?.nearest(),window.__jrPages?.cuts?.slice(0,3)]"))
        }
        checkPage(base.toInt() + 1)
        driver.capture("vertical-page-two")
        val turns = minOf(20, (pages - base - 1).toInt())
        for (step in 2..turns) {
            withContext(Dispatchers.Main) { activity.turnPageForTesting(true) }
            checkPage(base.toInt() + step)
        }
        for (step in turns - 1 downTo 0) {
            withContext(Dispatchers.Main) { activity.turnPageForTesting(false) }
            checkPage(base.toInt() + step)
        }
        summary.put(JSONObject().put("roundTrip", turns))
        // Exercise the real spine transition in both directions, including a
        // short final page whose logical start is past the last scroll offset.
        val resource = withContext(Dispatchers.Main) { checkNotNull(navigator(activity)).currentLocator.value.href }
        evaluate(activity, "window.scrollTo(-document.documentElement.scrollWidth,0)")
        delay(1100)
        checkPage(pages.toInt() - 1)
        withContext(Dispatchers.Main) { activity.turnPageForTesting(true) }
        check(waitFor(16000) { navigator(activity)?.currentLocator?.value?.href != resource &&
            pageReady(activity) && number("window.__jrPages?.nearest()") == 0.0 }) { "next chapter did not start on its first page" }
        delay(600)
        withContext(Dispatchers.Main) { activity.turnPageForTesting(false) }
        check(waitFor(16000) { navigator(activity)?.currentLocator?.value?.href == resource &&
            pageReady(activity) && number("window.__jrPages?.nearest()") == pages - 1 }) { "previous chapter did not reopen on its last page" }
        checkPage(pages.toInt() - 1)
        summary.put(JSONObject().put("returnedToLast", pages.toInt() - 1))
        evaluate(activity, "window.scrollTo(0,0)")
        delay(1100)
        withContext(Dispatchers.Main) { activity.applyAppearance(activity.currentAppearance.copy(scroll = true)) }
        delay(1600)
        val free = number("Math.abs(scrollX)")
        drag(.288f)
        val scrolled = number("Math.abs(scrollX)")
        summary.put(JSONObject().put("free", free).put("scrolled", scrolled))
        assertTrue("scroll mode should still scroll", scrolled - free > 20)
    }

    @Test
    fun bookSearchShowsExcerptsAndCanLoadMore() = withBook { activity ->
        val driver = AccessibilityDriver(instrumentation, "search")
        suspend fun search(term: String, expected: BookSearchPhase, count: Int) {
            withContext(Dispatchers.Main) { activity.searchBookFor(term) }
            val received = waitFor(20000) { activity.searchPhase == expected && activity.visibleSearchCount == count }
            assertTrue("$term ${activity.searchPhase} ${activity.visibleSearchCount}", received)
            delay(700)
        }
        // One fixture has exactly 65 matches. The longer book fills the first batch.
        withContext(Dispatchers.Main) { activity.searchBookFor("電話") }
        check(waitFor(20_000) {
            (activity.searchPhase == BookSearchPhase.RESULTS && activity.visibleSearchCount == 65) ||
                (activity.searchPhase == BookSearchPhase.MORE && activity.visibleSearchCount == 80)
        })
        delay(700)
        driver.capture("search-results")
        val countLabel = if (activity.visibleSearchCount == 65) "65 处匹配" else "已显示 80 条"
        check(driver.findNode { with(driver) { it.mentions(countLabel) } } != null)
        check(driver.findNode { with(driver) { it.mentions("无法搜索") } } == null)
        val origin = withContext(Dispatchers.Main) { checkNotNull(navigator(activity)).currentLocator.value.href }
        driver.click("a matching excerpt") { with(driver) { it.mentions("電話") && (it.text?.length ?: 0) > 4 } }
        delay(450)
        driver.capture("search-opening-chapter")
        // Record geometry, never the book text. Decorations can split the match
        // across text nodes, so measure each original character independently.
        val locate = """
            (() => {
              const tree=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);
              let first=null;
              const hits=[];
              for(let n=tree.nextNode();n;n=tree.nextNode()){
                if(n.parentElement.closest('rt,rp,style,script,[hidden]')) continue;
                for(let i=0;i<n.length;i++){
                  if(first && n.data[i]==='話'){
                    for(const [node,pos] of [first,[n,i]]){
                      const r=document.createRange();r.setStart(node,pos);r.setEnd(node,pos+1);
                      const b=r.getBoundingClientRect();
                      hits.push([b.left,b.top,b.right,b.bottom]);
                    }
                    break;
                  }
                  first=n.data[i]==='電'?[n,i]:null;
                }
                if(hits.length) break;
              }
              // Match the half-CSS-pixel rounding allowance of VerticalPageContainer.
              const p=window.__jrPages, at=p?.at(p.index);
              const rtl=getComputedStyle(document.body).writingMode.endsWith('rl');
              const span=p ? Math.min(innerWidth,(p.cuts[p.index+1]??(at+innerWidth))-at) : innerWidth;
              const left=rtl ? innerWidth-span : 0, right=rtl ? innerWidth : span;
              const visible=hits.length===2 && hits.every(([l,t,r,b])=>
                r>l && b>t && l>=left-.5 && r<=right+.5 && t>=-.5 && b<=innerHeight+.5);
              const anchor=p?.anchor?.getBoundingClientRect();
              return {visible,hits,w:innerWidth,h:innerHeight,x:scrollX,y:scrollY,left,right,
                anchorX:anchor?.left,anchorY:anchor?.top,offset:p?.quoteOffset,nav:p?.navigation,
                mode:getComputedStyle(document.body).writingMode, page:window.__jrPages?.nearest(),
                pages:window.__jrPages?.cuts.length,ready:document.readyState};
            })()
        """.trimIndent()
        suspend fun arrived(reader: ReaderActivity): Boolean {
            var last = ""
            val start = SystemClock.elapsedRealtime()
            val seen = waitFor(15_000) {
                val moved = navigator(reader)?.currentLocator?.value?.href?.let { it != origin } == true
                val idle = reader.findViewById<View>(com.jerreader.android.R.id.reader_loading)?.visibility == View.GONE
                val ready = pageReady(reader)
                val geometry = runCatching { evaluate(reader, locate)?.let { decodeJsonObject(it) } }.getOrNull() ?: JSONObject()
                geometry.put("changedChapter", moved).put("idle", idle).put("bridge", ready)
                val state = geometry.toString()
                if (last != state) {
                    last = state
                    summary.put(geometry.put("ms", SystemClock.elapsedRealtime() - start))
                }
                moved && idle && ready && geometry.optBoolean("visible")
            }
            writeSummary()
            return seen
        }
        val landed = arrived(activity)
        driver.capture("search-settled")
        if (!landed) problems += "Search did not land on the first match"
        delay(450)
        driver.capture("search-arrived")
        val graph = (instrumentation.targetContext.applicationContext as JerreaderApplication).graph
        val initial = withContext(Dispatchers.Main) { activity.currentAppearance }
        val margins = graph.appSettings.preferences.value.verticalMargins
        val enlarged = initial.copy(lineHeight = 2.0, paragraphSpacing = 1.0, pageMargins = 2.0)
        val show = ReaderActivity::class.java.getDeclaredMethod("showAppearance").apply { isAccessible = true }
        val sheet = ReaderActivity::class.java.getDeclaredField("appearanceSheetWindow").apply { isAccessible = true }
        try {
            for ((step, appearance) in listOf(
                "large" to enlarged,
                "line" to enlarged.copy(lineHeight = initial.lineHeight),
                "paragraph" to initial.copy(pageMargins = enlarged.pageMargins),
                "sides" to initial, "vertical" to initial
            )) {
                withContext(Dispatchers.Main) { show.invoke(activity) }
                delay(1250)
                withContext(Dispatchers.Main) {
                    activity.applyAppearance(appearance)
                    if (step == "large") graph.appSettings.updateVerticalMargins(4f)
                    if (step == "vertical") graph.appSettings.updateVerticalMargins(margins)
                }
                delay(1250)
                withContext(Dispatchers.Main) {
                    val window = checkNotNull(sheet.get(activity) as? android.view.Window)
                    (window.callback as android.app.Dialog).dismiss()
                }
                delay(2200)
                val found = arrived(activity)
                driver.capture("search-restore-$step")
                if (!found) problems += "First match no longer visible after $step"
            }
            for ((name, orientation) in listOf(
                "landscape" to android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                "portrait" to android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            )) {
                withContext(Dispatchers.Main) { activity.requestedOrientation = orientation }
                delay(2600)
                val landscape = withContext(Dispatchers.Main) {
                    activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                }
                if (landscape != (name == "landscape") || !arrived(activity)) problems += "Rotation failed at $name"
                driver.capture("search-$name")
            }
        } finally {
            graph.appSettings.updateVerticalMargins(margins)
            withContext(Dispatchers.Main) {
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        afterReopen = { reader ->
            if (!arrived(reader)) problems += "First match missing on reopen"
            driver.capture("search-reopened")
        }
        check(driver.findNode { with(driver) { it.mentions("65 处匹配") } } == null)
        search("の", BookSearchPhase.MORE, 80)
        for (count in listOf(160, 240)) {
            driver.click("继续加载")
            check(waitFor(12000) {
                activity.visibleSearchCount == count && activity.searchPhase == BookSearchPhase.MORE
            }) { "Expected $count and MORE, got ${activity.visibleSearchCount} and ${activity.searchPhase}" }
            driver.waitForNode("$count results") { with(driver) { it.mentions("已显示 $count 条") } }
            driver.waitForNode("load next page") { with(driver) { it.says("继续加载") } }
            driver.capture("search-more-$count")
        }
        driver.click("完成")
        delay(650)
        search("zzzNoSuchResult7102", BookSearchPhase.EMPTY, 0)
        check(driver.findNode { with(driver) { it.mentions("没有找到匹配结果") } } != null)
        driver.click("完成")
        Unit
    }

    @Test
    fun rotatingWithATranslationKeepsTheVerticalChapterStartOnReopen() = withBook { activity ->
        if (!setOrientation(activity, ReaderTextOrientation.PUBLICATION)) {
            check(setOrientation(activity, ReaderTextOrientation.VERTICAL))
        }
        // Skip front matter. Locate the same first body glyph after each
        // layout without putting any of the private text in the report.
        val firstGlyph = """
            (() => {
              const pages = window.__jrPages;
              if (!pages || pages.cuts.length < 5 || pages.index !== 0 ||
                  pages.nearest() !== 0 || Math.abs(scrollX) > 1) return null;
              const p = Array.from(document.querySelectorAll('p')).find(
                  p => !p.closest('nav') && p.textContent.trim().length >= 15);
              if (!p) return null;
              const walker = document.createTreeWalker(p, NodeFilter.SHOW_TEXT);
              while (walker.nextNode()) {
                const node = walker.currentNode;
                if (!node.data.trim() || node.parentElement.closest('rt,rp,a')) continue;
                const offset = node.data.length - node.data.trimStart().length;
                const range = document.createRange();
                range.setStart(node, offset);
                range.setEnd(node, offset + (node.data.codePointAt(offset) > 65535 ? 2 : 1));
                const r = range.getBoundingClientRect();
                if (r.width && r.height && r.left >= 0 && r.right <= innerWidth &&
                    r.top >= 0 && r.bottom <= innerHeight) return r.toJSON();
                return null;
              }
              return null;
            })()
        """.trimIndent()
        suspend fun ready(reader: ReaderActivity) = withContext(Dispatchers.Main) {
            reader.findViewById<View>(com.jerreader.android.R.id.reader_loading)?.visibility == View.GONE
        } && pageReady(reader)
        for (chapter in 0..8) {
            check(waitFor(15_000) { ready(activity) })
            delay(SETTLE_MILLIS)
            if (findRubyOrNull(activity, firstGlyph) != null) break
            check(chapter < 8) { "No long chapter with visible opening text" }
            val previous = navigator(activity)?.currentLocator?.value?.href
            withContext(Dispatchers.Main) { activity.goToAdjacentChapter(1) }
            check(waitFor(15_000) { navigator(activity)?.currentLocator?.value?.href != previous })
        }
        val chapterHref = checkNotNull(navigator(activity)).currentLocator.value.href
        suspend fun verifyOpening(reader: ReaderActivity, label: String) {
            check(waitFor(15_000) { ready(reader) && !reader.isReaderWindowOpen() }) { label }
            capture("vertical-rotation-$label")
            val locator = checkNotNull(navigator(reader)).currentLocator.value
            val glyph = findRubyOrNull(reader, firstGlyph)
            summary.put(JSONObject().put("step", label).put("sameChapter", locator.href == chapterHref)
                .put("openingVisible", glyph != null).put("progression", locator.locations.progression))
            check(locator.href == chapterHref && glyph != null) { "Chapter opening lost at $label" }
        }
        try {
            for ((label, orientation) in listOf(
                "landscape" to android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                "portrait" to android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            )) {
                val glyph = checkNotNull(findRubyOrNull(activity, firstGlyph))
                checkNotNull(tapUntilWindow(activity, glyph.kanjiRect, label))
                capture("vertical-rotation-before-$label")
                withContext(Dispatchers.Main) {
                    check(activity.isReaderWindowOpen())
                    activity.requestedOrientation = orientation
                }
                check(waitFor(10_000) {
                    val dm = activity.resources.displayMetrics
                    (dm.widthPixels > dm.heightPixels) == (label == "landscape")
                })
                verifyOpening(activity, label)
            }
        } finally {
            withContext(Dispatchers.Main) {
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        afterReopen = { verifyOpening(it, "reopened") }
    }

    @Test
    fun aVerticalTapWindowKeepsClearOfTheTappedColumnAndShowsItsLastRow() = withBook { activity ->
        val vertical = setOrientation(activity, ReaderTextOrientation.PUBLICATION)
        if (!vertical) setOrientation(activity, ReaderTextOrientation.VERTICAL)
        val ruby = findRuby(activity, VISIBLE_RUBY_SCRIPT, "vertical")
        val kanji = ruby.kanjiRect
        val kanjiPoint = PointF(kanji.centerX(), kanji.centerY())
        for (unit in listOf(QuickTranslationUnit.SENTENCE, QuickTranslationUnit.PARAGRAPH)) {
            val label = "vertical-" + unit.name.lowercase()
            val graph = (instrumentation.targetContext.applicationContext as JerreaderApplication).graph
            graph.translationSettings.updateQuickTranslationUnit(unit)
            withContext(Dispatchers.Main) { activity.dismissTranslationForTesting() }
            delay(800)
            tapUntilWindow(activity, kanji, label) ?: continue
            val frame = settledFrame(activity)
            val (at, scale) = checkNotNull(pageMapping(activity)) { "no page on screen" }
            val outline = quickBoxes(activity)
                .map { RectF(at[0] + it.left * scale, at[1] + it.top * scale, at[0] + it.right * scale, at[1] + it.bottom * scale) }
                .firstOrNull { it.contains(ruby.screenCenter.x, ruby.screenCenter.y) }
                ?: RectF(ruby.screenCenter.x - 4, ruby.screenCenter.y - 4, ruby.screenCenter.x + 4, ruby.screenCenter.y + 4)
            // A paragraph that wraps onto the column before it is an L-shaped outline whose box also holds
            // the empty notch beside the column; the tapped column is the strip of that box the tapped
            // kanji stands in (its width, a quarter of it more on each side for the reading), full height.
            val kanjiBox = kanjiOnScreen(activity, ruby)
            val column = RectF(
                maxOf(outline.left, kanjiBox.left - kanjiBox.width() / 4),
                outline.top,
                minOf(outline.right, kanjiBox.right + kanjiBox.width() / 4 + kanjiBox.width() / 2),
                outline.bottom
            )
            val metrics = instrumentation.targetContext.resources.displayMetrics
            val screen = RectF(0f, 0f, metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat())
            val hidden = withContext(Dispatchers.Main) { activity.windowScrollProbeForTesting?.hiddenPx ?: 0 }
            val fixed = 46 * instrumentation.targetContext.interfaceDensity
            val line = (25.5f * instrumentation.targetContext.interfaceDensity * instrumentation.targetContext.resources.configuration.fontScale).roundToInt()
            val body = frame.height() - fixed
            val remainder = if (line > 0) body.roundToInt() % line else 0
            summary.put(
                JSONObject().put("step", label).put("window", frame.toShortString()).put("column", column.toShortString()).put("outlineBox", outline.toShortString())
                    .put("screen", screen.toShortString()).put("hiddenPx", hidden).put("bodyPx", body).put("linePx", line)
                    .put("remainderPx", remainder)
            )
            if (RectF.intersects(frame, column)) problems += "$label: the window $frame covers the tapped column $column (outline box $outline)"
            if (RectF.intersects(frame, kanjiOnScreen(activity, ruby))) problems += "$label: the window covers the tapped kanji"
            if (frame.left < -1 || frame.top < -1 || frame.right > screen.right + 1 || frame.bottom > screen.bottom + 1) {
                problems += "$label: the window $frame leaves the screen $screen"
            }
            // A body that scrolls shows whole rows: its height is a whole number of lines (±3 px).
            if (hidden > 0 && line > 0 && remainder > 3 && line - remainder > 3) {
                problems += "$label: the body ${body}px holds no whole number of ${line}px rows (remainder $remainder)"
            }
            capture(if (unit == QuickTranslationUnit.SENTENCE) "android-vertical-window" else "android-vertical-window-paragraph", frame, column)
            withContext(Dispatchers.Main) { activity.dismissTranslationForTesting() }
        }
        // A long press on the same kanji: the window keeps off the pressed column.
        val graph = (instrumentation.targetContext.applicationContext as JerreaderApplication).graph
        graph.translationSettings.updateQuickTranslationUnit(QuickTranslationUnit.SENTENCE)
        delay(800)
        val press = checkNotNull(screenPoint(activity, kanjiPoint)) { "no page on screen" }
        longPress(press)
        val opened = waitFor(15_000) { activity.currentTranslationState is TranslationCardState.Success && activity.translationCardFrameForTesting != null }
        if (!opened) {
            problems += "vertical-longpress: no window after the long press"
            capture("android-vertical-longpress-failure")
        } else {
            val frame = settledFrame(activity)
            val pressed = RectF(press.x - 6, press.y - 6, press.x + 6, press.y + 6)
            summary.put(JSONObject().put("step", "vertical-longpress").put("window", frame.toShortString()).put("press", pressed.toShortString()))
            if (RectF.intersects(frame, pressed)) problems += "vertical-longpress: the window $frame covers the pressed glyph"
            capture("android-vertical-window-longpress", frame, pressed)
        }
        withContext(Dispatchers.Main) { activity.closeSelectionMenuForTesting() }
    }

    @Test
    fun aSentenceFromALineEndKanjiIsOneOutline() = withBook { activity ->
        setOrientation(activity, ReaderTextOrientation.HORIZONTAL)
        var picked: Ruby? = null
        for (turn in 0 until MAX_PAGE_TURNS) {
            picked = findRubyOrNull(activity, LINE_END_RUBY_SCRIPT)
            if (picked != null) break
            turnPage(activity)
        }
        val ruby = checkNotNull(picked) { "No sentence in $MAX_PAGE_TURNS pages starts with a one-kanji ruby at a line end" }
        summary.put(JSONObject().put("step", "line-end-found").put("page", withContext(Dispatchers.Main) {
            navigator(activity)?.currentLocator?.value?.locations?.totalProgression ?: -1.0
        }))
        val kanji = ruby.kanjiRect
        tapUntilWindow(activity, kanji, "horizontal-line-end")
        val outline = awaitOutline(activity)
        if (outline == null) {
            problems += "horizontal-line-end: the tapped sentence was never painted"
            capture("android-selection-line-end-ruby-failure")
            return@withBook
        }
        val rings = outline.getInt("rings")
        val boxes = outline.getJSONArray("boxes").boxes()
        summary.put(JSONObject().put("step", "horizontal-line-end").put("rings", rings).put("subpaths", outline.getJSONArray("subpaths")).put("boxes", boxes.size).put("boxRects", outline.getJSONArray("boxes")).put("kanji", kanji.toString()))
        val union = RectF(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
        if (union.height() < kanji.height() * 1.6f) problems += "horizontal-line-end: the outline ($union) covers one line only; kanji $kanji"
        if (!union.contains(kanji.centerX(), kanji.centerY())) problems += "horizontal-line-end: the outline lies off the kanji"
        if (rings != 1) problems += "horizontal-line-end: the sentence is painted as $rings outlines, not one continuous block"
        val subpaths = outline.getJSONArray("subpaths")
        for (index in 0 until subpaths.length()) {
            if (subpaths.getInt(index) != 1) problems += "horizontal-line-end: outline $index has ${subpaths.getInt(index)} separate contours"
        }
        val (at, scale) = checkNotNull(pageMapping(activity))
        val crop = RectF(at[0] + union.left * scale, at[1] + union.top * scale, at[0] + union.right * scale, at[1] + union.bottom * scale)
        capture("android-selection-line-end-ruby", crop)
    }

    // MARK: setup

    private var afterReopen: (suspend (ReaderActivity) -> Unit)? = null

    private fun withBook(body: suspend (ReaderActivity) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val originalService = graph.translationService
        val originalSettings = graph.translationSettings.preferences.value
        val originalLayout = graph.appSettings.preferences.value.layoutMode
        val source = File(context.cacheDir, "jerreader-real-window-${UUID.randomUUID()}.epub")
        try { copyStagedBook(source) } catch (error: Throwable) { source.delete(); throw error }
        fun nanos(file: File) = if (android.os.Build.VERSION.SDK_INT >= 27)
            android.system.Os.stat(file.path).st_mtim.let { it.tv_sec to it.tv_nsec } else null
        val sourceTime = nanos(source)
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        val storedFile = graph.publicationStore.resolvePublication(book.publicationFileName)
        val storedTime = nanos(storedFile)
        val storedSnapshot = PublicationIntegrity.capture(storedFile)
        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            graph.translationService = MockTranslationService()
            graph.translationSettings.updateQuickTranslationEnabled(true)
            graph.translationSettings.updateQuickTranslationUnit(QuickTranslationUnit.SENTENCE)
            graph.translationSettings.updateWindowOutsideTap(ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY)
            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val activity = waitForActivityAndNavigator(scenario)
                val original = withContext(Dispatchers.Main) { activity.currentAppearance }
                try { body(activity) } finally { withContext(Dispatchers.Main) { activity.applyAppearance(original) } }
            }
            afterReopen?.let { verify ->
                ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                    verify(waitForActivityAndNavigator(scenario))
                }
            }
            if (nanos(source) != sourceTime || nanos(storedFile) != storedTime) problems += "File timestamp changed"
            if (!PublicationIntegrity.isUnchanged(sourceSnapshot)) problems += "the staged copy changed"
            if (!PublicationIntegrity.isUnchanged(storedSnapshot)) problems += "the imported book file changed"
        } finally {
            graph.appSettings.updateLayoutMode(originalLayout)
            graph.translationService = originalService
            graph.translationSettings.updateWindowOutsideTap(originalSettings.windowOutsideTap)
            graph.translationSettings.updateQuickTranslationUnit(originalSettings.quickTranslationUnit)
            graph.translationSettings.updateQuickTranslationEnabled(originalSettings.quickTranslationEnabled)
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
        File(directory, "android-realwindow-summary.json").writeText(
            JSONObject().put("steps", summary).put("problems", JSONArray(problems)).toString(2)
        )
    }

    // MARK: the page

    /** In CSS pixels: the kanji's box and its centre, and the same centre on the screen. */
    private class Ruby(val kanji: RectF, val screenCenter: PointF) {
        val kanjiRect: RectF get() = kanji
    }

    private suspend fun kanjiOnScreen(activity: ReaderActivity, ruby: Ruby): RectF {
        val (at, scale) = checkNotNull(pageMapping(activity)) { "no page on screen" }
        return RectF(
            at[0] + ruby.kanji.left * scale, at[1] + ruby.kanji.top * scale,
            at[0] + ruby.kanji.right * scale, at[1] + ruby.kanji.bottom * scale
        )
    }

    private suspend fun findRuby(activity: ReaderActivity, script: String, label: String): Ruby {
        repeat(MAX_PAGE_TURNS) {
            findRubyOrNull(activity, script)?.let { return it }
            turnPage(activity)
        }
        error("$label: no ruby in view within $MAX_PAGE_TURNS pages")
    }

    private suspend fun findRubyOrNull(activity: ReaderActivity, script: String): Ruby? {
        val json = evaluate(activity, script)?.let(::decodeJsonObject) ?: return null
        val rect = RectF(
            json.getDouble("left").toFloat(), json.getDouble("top").toFloat(),
            json.getDouble("right").toFloat(), json.getDouble("bottom").toFloat()
        )
        val screen = screenPoint(activity, PointF(rect.centerX(), rect.centerY())) ?: return null
        return Ruby(rect, screen)
    }

    /** Taps the kanji for real until the window shows (twice at most). */
    private suspend fun tapUntilWindow(activity: ReaderActivity, kanji: RectF, label: String): Unit? {
        for (attempt in 1..2) {
            val point = checkNotNull(screenPoint(activity, PointF(kanji.centerX(), kanji.centerY()))) { "no page on screen" }
            tap(point)
            if (waitFor(15_000) { activity.currentTranslationState is TranslationCardState.Success && activity.translationCardFrameForTesting != null }) {
                delay(1_000)
                return Unit
            }
            summary.put(JSONObject().put("step", "$label-no-window-after-tap-$attempt"))
            withContext(Dispatchers.Main) { activity.dismissTranslationForTesting() }
            delay(800)
        }
        problems += "$label: no window opened after two taps"
        capture("android-realwindow-$label-failure")
        return null
    }

    private suspend fun settledFrame(activity: ReaderActivity): RectF {
        var previous: RectF? = null
        repeat(40) {
            delay(200)
            val now = withContext(Dispatchers.Main) { activity.translationCardFrameForTesting?.let(::RectF) }
            if (now != null && now == previous) return now
            previous = now
        }
        return checkNotNull(previous) { "the window was never measured" }
    }

    /** The quick highlight's outlines (svg boxes), in client coordinates. */
    private suspend fun quickBoxes(activity: ReaderActivity): List<RectF> =
        awaitOutline(activity)?.getJSONArray("boxes")?.boxes().orEmpty()

    private suspend fun awaitOutline(activity: ReaderActivity): JSONObject? {
        repeat(60) {
            evaluate(activity, OUTLINE_SCRIPT)?.let(::decodeJsonObject)?.let { return it }
            delay(100)
        }
        return null
    }

    private suspend fun turnPage(activity: ReaderActivity) {
        val before = withContext(Dispatchers.Main) { navigator(activity)?.currentLocator?.value }
        withContext(Dispatchers.Main) { activity.turnPageForTesting(forward = true) }
        repeat(50) {
            val now = withContext(Dispatchers.Main) { navigator(activity)?.currentLocator?.value }
            if (now != null && now != before && pageReady(activity)) { delay(SETTLE_MILLIS); return }
            delay(100)
        }
        delay(SETTLE_MILLIS)
    }

    private suspend fun setOrientation(activity: ReaderActivity, orientation: ReaderTextOrientation): Boolean {
        val current = withContext(Dispatchers.Main) { activity.currentAppearance }
        if (current.orientation != orientation) {
            withContext(Dispatchers.Main) { activity.applyAppearance(current.copy(orientation = orientation)) }
        }
        val forced = when (orientation) {
            ReaderTextOrientation.HORIZONTAL -> false
            ReaderTextOrientation.VERTICAL -> true
            ReaderTextOrientation.PUBLICATION -> null
        }
        repeat(150) {
            val applied = withContext(Dispatchers.Main) { navigator(activity)?.settings?.value }
            if (applied != null && (forced == null || applied.verticalText == forced) && pageReady(activity)) {
                delay(SETTLE_MILLIS)
                return applied.verticalText
            }
            delay(100)
        }
        error("Readium did not lay the book out with orientation=$orientation")
    }

    private suspend fun pageReady(activity: ReaderActivity): Boolean = evaluate(
        activity,
        "document.readyState === 'complete' && typeof globalThis.__jerreaderNativeSelectionSchedule === 'function'"
    ) == "true"

    private suspend fun waitFor(timeoutMillis: Long, condition: suspend () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (withContext(Dispatchers.Main) { condition() }) return true
            delay(100)
        }
        return false
    }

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

    /** The page WebView's screen origin and the CSS-to-screen scale. */
    private suspend fun pageMapping(activity: ReaderActivity): Pair<IntArray, Float>? {
        val cssWidth = evaluate(activity, "innerWidth")?.toFloatOrNull()?.takeIf { it > 0f } ?: return null
        return withContext(Dispatchers.Main) {
            val webView = pageWebView(activity) ?: return@withContext null
            IntArray(2).also(webView::getLocationOnScreen) to webView.width / cssWidth
        }
    }

    private suspend fun screenPoint(activity: ReaderActivity, css: PointF): PointF? {
        val (at, scale) = pageMapping(activity) ?: return null
        return PointF(at[0] + css.x * scale, at[1] + css.y * scale)
    }

    // MARK: touch and screen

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

    private fun send(action: Int, point: PointF, down: Long, time: Long) {
        val event = MotionEvent.obtain(down, time, action, point.x, point.y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
    }

    /** The screen, and (when given) a crop around [around] and [also], both screen pixels, no book text named. */
    private fun capture(name: String, vararg around: RectF) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(1_500)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try {
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (around.isNotEmpty()) {
                val margin = 48
                val left = (around.minOf { it.left }.toInt() - margin).coerceIn(0, bitmap.width - 1)
                val top = (around.minOf { it.top }.toInt() - margin).coerceIn(0, bitmap.height - 1)
                val right = (around.maxOf { it.right }.toInt() + margin).coerceIn(left + 1, bitmap.width)
                val bottom = (around.maxOf { it.bottom }.toInt() + margin).coerceIn(top + 1, bitmap.height)
                val part = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
                try { File(directory, "$name-crop.png").outputStream().use { part.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                finally { part.recycle() }
            }
        } finally {
            bitmap.recycle()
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

    private fun JSONArray.boxes(): List<RectF> = List(length()) {
        val box = getJSONObject(it)
        RectF(box.getDouble("left").toFloat(), box.getDouble("top").toFloat(), box.getDouble("right").toFloat(), box.getDouble("bottom").toFloat())
    }

    private companion object {
        const val STAGED_BOOK = "/data/local/tmp/JerreaderRealRubyBook.epub"
        const val BYTES_ARGUMENT = "jerreaderRealRubyBytes"
        const val MAX_PAGE_TURNS = 40
        const val LONG_PRESS_MILLIS = 1_200L
        const val SETTLE_MILLIS = 600L

        /** The quick highlight's svg outlines: how many, how many contours each, and their boxes. */
        val OUTLINE_SCRIPT = """
            (() => {
              const overlay = document.getElementById('jerreader-quick-selection-highlight');
              if (!overlay) return null;
              const svgs = Array.from(overlay.querySelectorAll('svg'));
              if (!svgs.length) return null;
              const boxes = svgs.map((svg) => {
                const rect = svg.getBoundingClientRect();
                return { left: rect.left, top: rect.top, right: rect.right, bottom: rect.bottom };
              });
              const subpaths = Array.from(overlay.querySelectorAll('path'))
                .map((path) => (path.getAttribute('d') || '').split(/[Mm]/).length - 1);
              return JSON.stringify({ rings: svgs.length, subpaths: subpaths, boxes: boxes });
            })()
        """.trimIndent()

        /** The first ruby in running text with its kanji and reading both in view: the box of its first kanji. */
        val VISIBLE_RUBY_SCRIPT = """
            (() => {
              const visible = (rect) => rect.width > 0.5 && rect.height > 0.5;
              const inView = (rect) => rect.left >= 4 && rect.top >= 4 && rect.right <= innerWidth - 4 && rect.bottom <= innerHeight - 4;
              const rubies = Array.from(document.querySelectorAll('ruby'));
              for (const ruby of rubies) {
                if (ruby.parentElement?.closest('a,h1,h2,h3,h4,h5,h6,rt,rp,ruby')) continue;
                const readings = Array.from(ruby.querySelectorAll('rt')).flatMap((rt) => Array.from(rt.getClientRects())).filter(visible);
                const walker = document.createTreeWalker(ruby, NodeFilter.SHOW_TEXT);
                let first = null;
                const bases = [];
                while (walker.nextNode()) {
                  const node = walker.currentNode;
                  if (!node.data.trim().length || node.parentElement?.closest('rt,rp')) continue;
                  const whole = document.createRange();
                  whole.selectNodeContents(node);
                  bases.push(...Array.from(whole.getClientRects()).filter(visible));
                  if (!first) {
                    const glyph = document.createRange();
                    const at = node.data.length - node.data.trimStart().length;
                    glyph.setStart(node, at);
                    glyph.setEnd(node, at + 1);
                    first = Array.from(glyph.getClientRects()).find(visible) || null;
                  }
                }
                if (!readings.length || !bases.length || !first) continue;
                if (!readings.every(inView) || !bases.every(inView)) continue;
                const block = ruby.parentElement?.closest('p,div,li,blockquote,dd,td');
                if (!block || (block.textContent || '').replace(/\s/g, '').length < 12) continue;
                return JSON.stringify({ left: first.left, top: first.top, right: first.right, bottom: first.bottom });
              }
              return null;
            })()
        """.trimIndent()

        /**
         * A ruby of one character that is the last on its line and starts a sentence, horizontal text only
         * (the page decides; no text leaves it): the box of that kanji. As iOS `startsSentenceAtLineEnd`.
         */
        val LINE_END_RUBY_SCRIPT = """
            (() => {
              const visible = (rect) => rect.width > 0.5 && rect.height > 0.5;
              const inView = (rect) => rect.left >= 4 && rect.top >= 4 && rect.right <= innerWidth - 4 && rect.bottom <= innerHeight - 4;
              const isBase = (node) => !node.parentElement?.closest('rt,rp,script,style,noscript');
              const sentenceEnds = '。！？!?」』';
              const bases = document.createTreeWalker(document.body || document.documentElement, NodeFilter.SHOW_TEXT, {
                acceptNode: (node) => isBase(node) && node.data.trim() ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT
              });
              const firstCharRect = (node) => {
                const at = node.data.length - node.data.trimStart().length;
                const one = document.createRange();
                one.setStart(node, at);
                one.setEnd(node, Math.min(at + 1, node.data.length));
                return Array.from(one.getClientRects()).find(visible) || null;
              };
              for (const ruby of document.querySelectorAll('ruby')) {
                if ((getComputedStyle(ruby).writingMode || '').startsWith('vertical')) continue;
                const walker = document.createTreeWalker(ruby, NodeFilter.SHOW_TEXT, {
                  acceptNode: (node) => isBase(node) && node.data.trim() ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT
                });
                while (walker.nextNode()) {
                  const node = walker.currentNode;
                  if (node.data.trim().length !== 1) continue;
                  const kanji = firstCharRect(node);
                  if (!kanji || !inView(kanji)) continue;
                  bases.currentNode = node;
                  const before = bases.previousNode();
                  if (!before || !sentenceEnds.includes(before.data.trimEnd().slice(-1))) continue;
                  bases.currentNode = node;
                  const after = bases.nextNode();
                  const next = after ? firstCharRect(after) : null;
                  if (!next || !(next.top > kanji.top + kanji.height * 0.5)) continue;
                  return JSON.stringify({ left: kanji.left, top: kanji.top, right: kanji.right, bottom: kanji.bottom });
                }
              }
              return null;
            })()
        """.trimIndent()
    }
}
