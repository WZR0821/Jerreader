package com.jerreader.android.learning

import com.jerreader.android.ui.interfaceDensity
import com.jerreader.shared.ui.JerreaderAccent
import com.jerreader.shared.ui.JerreaderAppearanceMode
import android.content.Intent
import android.net.Uri
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.MainActivity
import com.jerreader.android.reader.ReaderActivity
import com.jerreader.android.test.createSyntheticEpub
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.library.LibraryBackupScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LearningUiParityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fontScaleManaged: Boolean
        get() = InstrumentationRegistry.getArguments().getString("jerreaderFontScaleManaged") == "true"
    @org.junit.After fun resetFontScale() { if (!fontScaleManaged) setSystemFontScale(false) }
    private fun find(text: String, last: Boolean = false): AccessibilityNodeInfo? {
        // A new LazyColumn item can render before the accessibility cache is
        // invalidated. Always query the current tree when looking for results.
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        val matches = mutableListOf<AccessibilityNodeInfo>()
        fun search(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val label = node.contentDescription?.toString()
            val sectionLink = text in listOf("全部小说", "全部漫画") &&
                label?.matches(Regex(text.removePrefix("全部") + "，[0-9]+ 本")) == true &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK && it.label?.toString() == text }
            if (node.text?.toString()?.lineSequence()?.any { it == text } == true || label == text || sectionLink) matches += node
            for (i in 0 until node.childCount) search(node.getChild(i))
        }
        search(instrumentation.uiAutomation.rootInActiveWindow)
        return if (last) matches.lastOrNull() else matches.firstOrNull()
    }
    private fun waitFor(text: String, last: Boolean = false): AccessibilityNodeInfo {
        // Cold software-rendered devices can still be building the local dictionary.
        // Wait for the requested UI state, below the production lookup's 30 s deadline.
        val end = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < end) {
            instrumentation.waitForIdleSync()
            find(text, last)?.let { return it }
            SystemClock.sleep(200)
        }
        capture("android-failure")
        val visible = mutableListOf<String>()
        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null) return
            node.text?.toString()?.let { visible += it }
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }
        collect(instrumentation.uiAutomation.rootInActiveWindow)
        error("Missing visible UI: $text; visible: ${visible.joinToString(" | ")}")
    }
    /**
     * Compose reports `selected` as isSelected on a Role.Tab node and as isChecked on any other role, and the
     * text can sit on a child of the node that carries the state (the old hub test walked up as well).
     */
    private fun isOn(start: AccessibilityNodeInfo): Boolean {
        var node: AccessibilityNodeInfo? = start
        while (node != null) {
            if (node.isSelected || node.isChecked) return true
            node = node.parent
        }
        return false
    }
    private fun tap(text: String, last: Boolean = false) = tapNode(waitFor(text, last))
    private fun tapNode(start: AccessibilityNodeInfo) {
        var node: AccessibilityNodeInfo? = start
        while (node != null && !node.isClickable) node = node.parent
        check(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Cannot tap ${start.text ?: start.contentDescription}" }
        com.jerreader.android.test.recordControl(instrumentation, start.text ?: start.contentDescription)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(300)
    }
    private fun boundsOf(node: AccessibilityNodeInfo): android.graphics.Rect =
        android.graphics.Rect().also { node.getBoundsInScreen(it) }
    /** Every node whose text has [text] as a line (or, [partial], contains it) or whose description is it, top to bottom. */
    private fun findAll(text: String, partial: Boolean = false): List<AccessibilityNodeInfo> {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun search(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val own = node.text?.toString()
            val description = node.contentDescription?.toString()
            val hit = if (partial) own?.contains(text) == true || description?.contains(text) == true
            else own?.lineSequence()?.any { it == text } == true || description == text
            if (hit) found += node
            for (i in 0 until node.childCount) search(node.getChild(i))
        }
        search(instrumentation.uiAutomation.rootInActiveWindow)
        return found.sortedBy { boundsOf(it).top }
    }
    private fun waitForContaining(text: String): AccessibilityNodeInfo {
        val end = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < end) {
            instrumentation.waitForIdleSync()
            findAll(text, partial = true).firstOrNull()?.let { return it }
            SystemClock.sleep(200)
        }
        capture("android-failure")
        error("Missing visible UI containing: $text")
    }
    private fun waitGone(text: String) {
        val end = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < end) {
            instrumentation.waitForIdleSync()
            if (findAll(text).isEmpty()) return
            SystemClock.sleep(200)
        }
        capture("android-failure")
        error("Still visible: $text")
    }
    /** The control (or one of the three levels above its text) is disabled. */
    private fun isDisabled(text: String): Boolean {
        var node: AccessibilityNodeInfo? = waitFor(text)
        var depth = 0
        while (node != null && depth < 4) {
            if (!node.isEnabled) return true
            node = node.parent
            depth++
        }
        return false
    }
    private fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, fromX, fromY)
        repeat(12) { step ->
            SystemClock.sleep(25)
            send(MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * (step + 1) / 12, fromY + (toY - fromY) * (step + 1) / 12)
        }
        send(MotionEvent.ACTION_UP, toX, toY)
        settleScreen()
    }
    /** Slides the row that holds [node] to the left, as a finger does to reach its 删除. */
    private fun swipeLeftOn(node: AccessibilityNodeInfo) {
        // The finger goes down inside the row: 92% of the screen width lands on the card's padding, past the
        // row's right edge, and nothing slides.
        val bounds = boundsOf(node)
        val screen = boundsOf(checkNotNull(instrumentation.uiAutomation.rootInActiveWindow))
        drag(bounds.right - bounds.width() * .1f, bounds.exactCenterY(), screen.left + screen.width() * .08f, bounds.exactCenterY())
    }
    private fun scrollToTop() {
        val screen = boundsOf(checkNotNull(instrumentation.uiAutomation.rootInActiveWindow))
        repeat(8) { drag(screen.exactCenterX(), screen.top + screen.height() * .40f, screen.exactCenterX(), screen.top + screen.height() * .80f) }
    }
    /** Every line of text and description seen while the page is dragged [rounds] times: a list only shows what is on screen. */
    private fun textsWhileScrolling(rounds: Int = 6): Set<String> {
        val seen = linkedSetOf<String>()
        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null) return
            node.text?.toString()?.lineSequence()?.forEach { seen += it }
            node.contentDescription?.toString()?.let { seen += it }
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }
        repeat(rounds) {
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            collect(instrumentation.uiAutomation.rootInActiveWindow)
            scrollForward()
        }
        return seen
    }
    private fun windowHeightDp(): Float =
        boundsOf(checkNotNull(instrumentation.uiAutomation.rootInActiveWindow)).height() / instrumentation.targetContext.interfaceDensity
    /** What 回到原文 and 继续读 asked the reader to open: the fixture answers instead of starting a reader (learningSourceOpener). */
    private fun waitForOpened(count: Int): LearningOpenedSource {
        val end = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < end) {
            if (LearningUiFixtureActivity.openedSources.size >= count) return LearningUiFixtureActivity.openedSources[count - 1]
            SystemClock.sleep(100)
        }
        capture("android-failure")
        error("The reader was not asked to open the source (request $count)")
    }
    private fun waitEnabled(text: String) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < end) {
            if (!isDisabled(text)) return
            SystemClock.sleep(200)
        }
        error("Still disabled: $text")
    }
    /** Taps the 回到原文 under the card that shows [text]. */
    private fun openSourceNear(text: String) {
        waitFor("回到原文") // the button waits for the shelf to load
        val anchorTop = boundsOf(waitFor(text)).top
        val button = findAll("回到原文").firstOrNull { boundsOf(it).top >= anchorTop }
        tapNode(checkNotNull(button) { "No 回到原文 under $text" })
    }
    private fun back() {
        val now = SystemClock.uptimeMillis()
        check(instrumentation.uiAutomation.injectInputEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0), true))
        check(instrumentation.uiAutomation.injectInputEvent(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0), true))
        settleScreen()
    }
    private fun longPress(text: String) {
        var node: AccessibilityNodeInfo? = waitFor(text)
        while (node != null && !node.isLongClickable) node = node.parent
        check(node?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true) { "Cannot long press $text" }
        settleScreen()
    }
    private fun waitForFolderPicker() {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            val provider = instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString().orEmpty()
            if (provider.contains("documentsui", ignoreCase = true)) return
            SystemClock.sleep(200)
        }
        capture("android-folder-picker-failure")
        error("The system folder picker did not open")
    }
    private fun scrollForward() = drag(.70f, .45f)
    private fun scrollBackward() = drag(.45f, .70f)
    private fun drag(from: Float, to: Float) {
        val bounds = android.graphics.Rect()
        checkNotNull(instrumentation.uiAutomation.rootInActiveWindow).getBoundsInScreen(bounds)
        val x = bounds.exactCenterX()
        val start = bounds.top + bounds.height() * from
        val end = bounds.top + bounds.height() * to
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, start)
        repeat(12) { step ->
            SystemClock.sleep(25)
            send(MotionEvent.ACTION_MOVE, start + (end - start) * (step + 1) / 12)
        }
        send(MotionEvent.ACTION_UP, end)
        settleScreen()
    }
    private fun reveal(text: String) {
        // Let a newly inserted LazyColumn result reach accessibility and the
        // renderer before scrolling. Whole-page actions can skip a short card.
        settleScreen()
        repeat(12) {
            if (find(text)?.isVisibleToUser == true) return
            scrollForward()
        }
        waitFor(text)
    }
    /** [reveal] upwards: a page that kept its scroll position can hold [text] above the screen. */
    private fun revealAbove(text: String) {
        settleScreen()
        repeat(12) {
            if (find(text)?.isVisibleToUser == true) return
            scrollBackward()
        }
        waitFor(text)
    }
    /**
     * A one-screen page shows [last] without scrolling, and a drag does not
     * move [anchor]: the page is exactly as tall as the room it has.
     */
    private fun assertOneScreen(anchor: String, last: String? = null) {
        val before = android.graphics.Rect().also { waitFor(anchor).getBoundsInScreen(it) }
        last?.let { check(waitFor(it).isVisibleToUser) { "$it must show without scrolling" } }
        scrollForward()
        val after = android.graphics.Rect().also { waitFor(anchor).getBoundsInScreen(it) }
        assertEquals("$anchor moved: the page must fit one screen without scrolling", before, after)
    }
    private fun settleScreen() {
        instrumentation.waitForIdleSync()
        // Accessibility events can precede the software renderer's next frame.
        // Wait for both asynchronous Room data and the rendered screen to settle.
        instrumentation.uiAutomation.waitForIdle(300, 5_000)
        SystemClock.sleep(750)
    }
    private fun capture(name: String) {
        val transientHint = name == "u2-large-hint"
        var recordedHint: String? = null
        if (transientHint) {
            // Inspect the live hint in the main Compose hierarchy before
            // encoding PNG. The permanent button has a description, not text.
            val automation = instrumentation.uiAutomation
            val deadline = SystemClock.uptimeMillis() + 1300
            fun findHint(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null) return null
                if (node.isVisibleToUser && node.text?.toString() == "搜索书籍") return node
                for (i in 0 until node.childCount) findHint(node.getChild(i))?.let { return it }
                return null
            }
            while (SystemClock.uptimeMillis() < deadline) {
                if (android.os.Build.VERSION.SDK_INT >= 33) automation.clearCache()
                val node = findHint(automation.rootInActiveWindow)
                if (node != null) {
                    val bounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
                    recordedHint = "text=${node.text}; description=${node.contentDescription}; visible=${node.isVisibleToUser}; " +
                        "rect=${bounds.left},${bounds.top},${bounds.width()},${bounds.height()}; before screenshot"
                    break
                }
                SystemClock.sleep(30)
            }
            SystemClock.sleep(130)
        } else settleScreen()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        val nodes = mutableListOf<String>()
        recordedHint?.let { nodes.add(it) }
        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null) return
            if (node.text != null || node.contentDescription != null) {
                val rect = if (name.startsWith("u2-")) {
                    val frame = android.graphics.Rect().also { node.getBoundsInScreen(it) }
                    "; rect=${frame.left},${frame.top},${frame.width()},${frame.height()}"
                } else ""
                nodes += "text=${node.text}; description=${node.contentDescription}; visible=${node.isVisibleToUser}; selected=${node.isSelected}; clickable=${node.isClickable}$rect"
            }
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }
        collect(instrumentation.uiAutomation.rootInActiveWindow)
        File(directory, "$name.txt").writeText(nodes.joinToString("\n"))
    }
    private fun setSystemFontScale(large: Boolean) {
        if (fontScaleManaged) {
            assertEquals("The supervisor must prepare actual system font scale before attaching UiAutomation",
                if (large) 1.5f else 1f, instrumentation.targetContext.resources.configuration.fontScale, 0.01f)
            return
        }
        // Dialog windows derive density from system configuration, not the content-only LocalDensity override.
        val descriptor = instrumentation.uiAutomation.executeShellCommand("settings put system font_scale " + if (large) "1.5" else "1.0")
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        instrumentation.waitForIdleSync()
    }
    /**
     * The learning fixture (LearningUiFixtureSeed, the same data as iOS `LearningUIFixture`). [large] is the
     * 1.5 system font with the dark theme; [dark] is the dark theme at the normal size.
     */
    private fun launch(
        empty: Boolean = false, large: Boolean = false, dark: Boolean = false,
        section: String = "today", wordCount: Int = 1, answerNote: Boolean = false, locations: Boolean = false
    ): ActivityScenario<LearningUiFixtureActivity> {
        setSystemFontScale(large)
        return ActivityScenario.launch<LearningUiFixtureActivity>(Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("empty", empty).putExtra("large", large).putExtra("dark", dark)
            .putExtra("locations", locations).putExtra("cachePractice", locations)
            .putExtra("section", section).putExtra("wordCount", wordCount).putExtra("answerNote", answerNote)).also { scenario ->
            scenario.onActivity { assertEquals(if (large) 1.5f else 1f, it.resources.configuration.fontScale, 0.01f) }
        }
    }

    private fun setInput(value: String) {
        fun editable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || node.isEditable) return node
            for (i in 0 until node.childCount) editable(node.getChild(i))?.let { return it }
            return null
        }
        var input: AccessibilityNodeInfo? = null
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (input == null && SystemClock.uptimeMillis() < deadline) {
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            instrumentation.waitForIdleSync()
            input = editable(instrumentation.uiAutomation.rootInActiveWindow)
            if (input == null) SystemClock.sleep(200)
        }
        if (input == null) capture("android-input-not-ready")
        val field = checkNotNull(input) { "The returned page did not expose its editable input" }
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
        SystemClock.sleep(400)
        waitFor(value)
    }

    private fun launchContextual(large: Boolean = false, failSave: Boolean = false): ActivityScenario<LearningUiFixtureActivity> {
        setSystemFontScale(large)
        return ActivityScenario.launch<LearningUiFixtureActivity>(Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("contextual", true).putExtra("large", large).putExtra("failSave", failSave)).also { scenario ->
            scenario.onActivity { assertEquals(if (large) 1.5f else 1f, it.resources.configuration.fontScale, 0.01f) }
        }
    }

    // U1 uses the real shelf, settings and learning composables. Only their
    // publications and learning records live in the isolated in-memory fixture.
    private fun homeIntent(theme: JerreaderAccent = JerreaderAccent.OCEAN, empty: Boolean = false): Intent =
        Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("storeChoice", theme.name).putExtra("storeTexture", true)
            .putExtra("storeMany", !empty).putExtra("storeShelf", true)
            .putExtra("locations", !empty).putExtra("empty", empty)

    @Test fun homeLastOfSixAndReducedMotion() {
        val labels = listOf("银河铁道之夜", "山月记", "坊っちゃん", "风之又三郎", "雪国", "浮云").map { "$it，还没读" }
        for (reduced in listOf(false, true)) {
            ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent()
                .putExtra("store300", true).putExtra("storeReduced", reduced)).use {
                waitFor("接着读")
                assertEquals("小说，300 本", waitFor("全部小说").contentDescription.toString())
                val targets = labels.map { waitFor(it) }
                for (node in targets) {
                    check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Did not activate " + node.contentDescription }
                    SystemClock.sleep(76)
                }
                waitFor("还没开始")
                SystemClock.sleep(1600)
                assertEquals(listOf(labels.last()), labels.filter { waitFor(it).stateDescription?.toString() == "已放到桌上" })
                waitFor("浮云")
                capture(if (reduced) "u3-six-reduced" else "u3-six")
            }
        }
    }

    @Test fun homeThemeBooksAndSwatchesStayInSync() {
        val context = instrumentation.targetContext
        val preferences = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val original = preferences.preferences.value
        fun selected(name: String) {
            val deadline = SystemClock.uptimeMillis() + 8_000
            while (SystemClock.uptimeMillis() < deadline) {
                if (find(name)?.let(::isOn) == true) return
                SystemClock.sleep(150)
            }
            assertTrue("Expected selected theme: $name", isOn(waitFor(name)))
        }
        try {
            preferences.updateAppearanceMode(JerreaderAppearanceMode.LIGHT)
            preferences.updateTheme(JerreaderAccent.OCEAN)
            preferences.updateBackdropGlow(true)
            ActivityScenario.launch<com.jerreader.android.MainActivity>(
                Intent(context, com.jerreader.android.MainActivity::class.java)
            ).use {
                tap("设置", last = true)
                selected("主题，玻璃书店")
                tap("主题，老图书馆")
                selected("主题，老图书馆")
                SystemClock.sleep(1250)
                capture("u3-window-selected")
                tap("界面主题")
                selected("老图书馆")
                tap("玻璃书店")
                selected("玻璃书店")
                SystemClock.sleep(1250)
                back()
                selected("主题，玻璃书店")
                assertEquals(JerreaderAccent.OCEAN, preferences.preferences.value.theme)
                capture("u3-window-restored")
            }
        } finally {
            preferences.updateTheme(original.theme)
            preferences.updateAppearanceMode(original.appearanceMode)
            preferences.updateBackdropGlow(original.backdropGlow)
        }
    }

    @Test fun homeBeadExpansionKeepsTheDesk() {
        ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent().putExtra("storeIdle", true)).use {
            waitFor("接着读")
            waitFor("展开底栏")
            capture("u3-idle")
            tap("展开底栏")
            waitFor("学习")
            waitFor("接着读")
            capture("u3-expanded")
        }
    }

    @Test fun homeBookMenusAndAccessibility() {
        ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent()).use {
            waitFor("雨停了。")
            assertEquals("小说，16 本", waitFor("全部小说").contentDescription.toString())
            assertEquals("漫画，1 本", waitFor("全部漫画").contentDescription.toString())
            val spine = "银河铁道之夜，还没读"
            val actions = waitFor(spine).actionList.mapNotNull { it.label?.toString() }
            for (label in listOf("打开", "编辑书籍信息", "更换封面", "删除")) assertTrue("$actions", label in actions)
            fun menu(name: String) {
                for (item in listOf("开始阅读", "编辑书籍信息", "更换封面", "删除")) waitFor(item)
                capture("u2-menu-$name")
                back()
                waitGone("更换封面")
            }
            longPress(spine)
            menu("spine")
            val source = "雨がやんだ。"
            fun leaf(): AccessibilityNodeInfo {
                var current: AccessibilityNodeInfo? = waitForContaining(source)
                while (current != null && current.actionList.none { it.label?.toString() == "下一本" }) current = current.parent
                return checkNotNull(current) { "The desk must let TalkBack change books" }
            }
            val page = leaf()
            assertTrue(page.actionList.any { it.label?.toString() == "上一本" })
            check(page.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            settleScreen()
            menu("desk")
            val next = leaf()
            check(next.performAction(next.actionList.first { it.label?.toString() == "下一本" }.id))
            waitFor("漫画练习")
            val previous = leaf()
            check(previous.performAction(previous.actionList.first { it.label?.toString() == "上一本" }.id))
            waitFor("中日阅读练习")
            tap(spine)
            settleScreen()
            assertEquals("已放到桌上", waitFor(spine).stateDescription.toString())
        }
    }

    @Test fun homeThemeGeometryAndSearch() {
        for (theme in JerreaderAccent.visible) {
            ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent(theme)).use {
                waitFor("接着读")
                waitFor("雨停了。")
                capture("u2-" + theme.storefront.name.lowercase() + "-home")
                if (theme == JerreaderAccent.OCEAN) {
                    tap("搜索书籍")
                    capture("u2-search-keyboard")
                    setInput("Jerreader")
                    waitFor("漫画")
                    waitFor("小说")
                    capture("u2-search-groups")
                    tap("取消")
                    waitFor("接着读")
                }
            }
        }
    }

    @Test fun homeTotalsRemainWhenGrowthIsOff() {
        val preferences = (instrumentation.targetContext.applicationContext as
            com.jerreader.android.JerreaderApplication).graph.appSettings
        val initial = preferences.preferences.value.growthEnabled
        try {
            preferences.updateGrowthEnabled(false)
            launch().use {
                tap("练习")
                tap("阅读成长报告")
                waitFor("记录并显示成长报告")
                assertFalse(preferences.preferences.value.growthEnabled)
                for (title in listOf("累计阅读", "已开始", "平均进度")) waitForContaining(title)
                capture("u2-totals")
            }
        } finally { preferences.updateGrowthEnabled(initial) }
    }

    @Test fun homeDarkHeaderAndSingleBook() {
        for (theme in JerreaderAccent.visible) {
            ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent(theme).putExtra("dark", true)).use {
                waitFor("接着读")
                waitFor("书架更多操作")
                capture("u2-" + theme.storefront.name.lowercase() + "-dark-home")
            }
        }
        ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent().putExtra("storeMany", false)).use {
            waitFor("接着读")
            assertEquals("小说，1 本", waitFor("全部小说").contentDescription.toString())
            waitForContaining("导入小说")
            capture("u2-only-book")
            tap("全部小说")
            waitFor("返回书架")
            waitFor("1 本")
            capture("u2-only-grid")
        }
    }

    @Test fun homeDisabledHistoryHidesThePreviousLine() {
        val application = instrumentation.targetContext.applicationContext as com.jerreader.android.JerreaderApplication
        val history = application.graph.learningAISettings
        val original = history.current()
        try {
            history.update { it.copy(savesHistory = false, autoQuiz = false) }
            ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent()).use {
                waitFor("接着读")
                capture("u2-private")
                val text = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui/u2-private.txt").readText()
                check("雨がやんだ。" !in text && "雨停了。" !in text)
            }
        } finally {
            history.update { original }
            // The next instrumentation process may start before apply() writes
            // the restored setting. Wait for this preference file only.
            val prefs = application.getSharedPreferences(LearningAISettingsStore.PREFERENCES_NAME, 0)
            check(prefs.edit().commit())
            check(prefs.getBoolean("learning.savesHistory", true) == original.savesHistory)
        }
    }

    @Test fun homeManagementAndImport() {
        ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent()).use {
            for (group in listOf("全部小说", "全部漫画")) {
                tap(group)
                waitFor("返回书架")
                capture("u2-" + if (group == "全部小说") "novels" else "comics")
                tap("返回书架")
                waitFor("接着读")
            }
            tap("书架更多操作")
            waitFor("批量整理漫画")
            waitFor("批量整理小说")
            capture("u2-actions")
            tap("批量整理漫画")
            waitFor("已选择 0 本")
            tap("漫画练习")
            waitFor("已选择 1 本")
            capture("u2-batch-comic")
            back()
            waitFor("接着读")
        }
        ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent(empty = true)).use {
            waitFor("从备份恢复")
            capture("u2-empty")
            tap("导入书籍")
            waitFor("先选择文件格式")
            tap("漫画")
            waitFor("只选 CBZ 文件")
            capture("u2-import")
        }
    }

    @Test fun homeLargeFontHint() {
        setSystemFontScale(true)
        ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent().putExtra("large", true)).use {
            waitFor("全部小说")
            capture("u2-large")
            val target = waitFor("搜索书籍")
            val button = generateSequence(target) { it.parent }.first { it.isLongClickable }
            check(button.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            // The long-press hint is visible for 1.6 s. Capture before it disappears.
            capture("u2-large-hint")
            val file = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui/u2-large-hint.txt")
            check(file.readText().contains("text=搜索书籍;"))
        }
    }

    @Test fun homeRotationRetainsTheDesk() {
        val app = instrumentation.targetContext.applicationContext as com.jerreader.android.JerreaderApplication
        check(app.graph.learningAISettings.current().savesHistory) { "Previous case left sentence history disabled" }
        ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent()).use { scenario ->
            waitFor("接着读")
            val start = waitFor("雨停了。").text.toString()
            for ((direction, key) in listOf(
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE to "landscape",
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to "portrait"
            )) {
                scenario.onActivity { it.requestedOrientation = direction }
                val deadline = SystemClock.uptimeMillis() + 15000
                while (SystemClock.uptimeMillis() < deadline) {
                    val bounds = android.graphics.Rect()
                    instrumentation.uiAutomation.rootInActiveWindow?.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty && (bounds.width() > bounds.height()) == (key == "landscape")) break
                    SystemClock.sleep(150)
                }
                waitFor("接着读")
                val frame = android.graphics.Rect()
                checkNotNull(instrumentation.uiAutomation.rootInActiveWindow).getBoundsInScreen(frame)
                check((frame.width() > frame.height()) == (key == "landscape"))
                check(waitFor("雨停了。").text.toString() == start)
                waitFor("中日阅读练习")
                capture("u2-" + key)
            }
        }
    }

    @Test fun homeDarkSystemButtonsInMainActivity() {
        val context = instrumentation.targetContext
        val settings = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val initial = settings.preferences.value
        try {
            settings.updateAppearanceMode(JerreaderAppearanceMode.DARK)
            settings.updateTheme(JerreaderAccent.OCEAN)
            ActivityScenario.launch<com.jerreader.android.MainActivity>(
                Intent(context, com.jerreader.android.MainActivity::class.java)
            ).use { screen ->
                waitFor("全部小说")
                capture("u2-main-dark")
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val barFlags = android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        instrumentation.uiAutomation.executeShellCommand("dumpsys window displays")
                    ).bufferedReader().useLines { lines ->
                        lines.filter { "mLastAppearance" in it || "mLastNavigationBarColorWindow" in it ||
                            "mLastSystemBarAttributes" in it || "mLastBehavior" in it }.joinToString("\n")
                    }
                    File(context.getExternalFilesDir(null), "learning-ui/u2-navigation.txt").writeText(barFlags)
                }
                screen.onActivity { activity ->
                    val window = activity.window
                    val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                    check(!bars.isAppearanceLightNavigationBars && !bars.isAppearanceLightStatusBars) {
                        "MainActivity in dark mode must request light icons on both system bars"
                    }
                }
            }
        } finally {
            settings.updateTheme(initial.theme)
            settings.updateAppearanceMode(initial.appearanceMode)
        }
    }

    @Test fun homeDockLearningAndSettings() {
        val context = instrumentation.targetContext
        val preferences = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val original = preferences.preferences.value
        try {
            preferences.updateAppearanceMode(JerreaderAppearanceMode.LIGHT)
            preferences.updateTheme(JerreaderAccent.OCEAN)
            preferences.updateBackdropGlow(true)
            ActivityScenario.launch<LearningUiFixtureActivity>(homeIntent()).use {
                waitFor("接着读")
                tap("学习", last = true)
                tap("练习")
                waitFor("使用说明")
                capture("u2-dock-practice")
                tap("书架", last = true)
                waitFor("接着读")
            }
            for (theme in JerreaderAccent.visible) {
                preferences.updateTheme(theme)
                ActivityScenario.launch<com.jerreader.android.MainActivity>(
                    Intent(context, com.jerreader.android.MainActivity::class.java)
                ).use {
                    tap("设置", last = true)
                    waitFor("默认阅读排版")
                    waitFor("数据与帮助")
                    capture("u2-dock-" + theme.storefront.name.lowercase() + "-settings")
                    tap("书架", last = true)
                    waitFor("全部小说")
                }
            }
        } finally {
            preferences.updateTheme(original.theme)
            preferences.updateAppearanceMode(original.appearanceMode)
            preferences.updateBackdropGlow(original.backdropGlow)
        }
    }

    @Test fun studyGlassDockAndSettingsPages() {
        val context = instrumentation.targetContext
        val settings = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val original = settings.preferences.value
        try {
            settings.updateTheme(JerreaderAccent.OCEAN)
            settings.updateAppearanceMode(JerreaderAppearanceMode.LIGHT)
            settings.updateBackdropGlow(true)
            launch().use {
                waitFor("开始复习 · 5")
                waitFor("学习", last = true)
                capture("u4-glass-light-today")
                tap("练习")
                waitFor("练最近译句")
                capture("u4-glass-light-practice")
                tap("使用说明")
                waitFor("学习怎么用")
                scrollForward()
                waitFor("学习", last = true)
                capture("u4-glass-light-guide")
            }
            ActivityScenario.launch<com.jerreader.android.MainActivity>(
                Intent(context, com.jerreader.android.MainActivity::class.java)).use {
                tap("设置", last = true)
                tap("AI 大模型")
                waitFor("添加供应商")
                capture("u4-settings-models")
            }
        } finally {
            settings.updateTheme(original.theme)
            settings.updateAppearanceMode(original.appearanceMode)
            settings.updateBackdropGlow(original.backdropGlow)
        }
    }

    @Test fun studyResultAndPickerPaper() = replayFromCache(paperOnly = true)
    @Test fun studyOfflineQuizToSingleBookReview() = replayFromCache(paperOnly = false)

    @Test fun studyTodayAndScoreOrder() {
        val context = instrumentation.targetContext
        val settings = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val original = settings.preferences.value
        try {
            settings.updateTheme(JerreaderAccent.OCEAN)
            settings.updateAppearanceMode(JerreaderAppearanceMode.LIGHT)
            settings.updateBackdropGlow(true)
            launch().use {
                waitFor("开始复习 · 5")
                waitFor("在读")
                capture("u4-glass-light-today")
            }
            replayFromCache(paperOnly = true, scoreOnly = true)
        } finally {
            settings.updateTheme(original.theme)
            settings.updateAppearanceMode(original.appearanceMode)
            settings.updateBackdropGlow(original.backdropGlow)
        }
    }

    private fun replayFromCache(paperOnly: Boolean, scoreOnly: Boolean = false) {
        val replay = instrumentation.context.assets.open("quiz_replay.json").bufferedReader().use {
            org.json.JSONObject(it.readText()).getJSONArray("cases").getJSONObject(1)
        }
        check(replay.getString("only") == "w")
        val store = java.util.UUID.randomUUID().toString()
        val movie = if (paperOnly) null else com.jerreader.android.test.U0Movie("u4-replay", 100)
        fun reveal(text: String): AccessibilityNodeInfo {
            repeat(7) {
                find(text)?.let { return it }
                if (it == 0) settleScreen() else scrollForward()
            }
            return waitFor(text)
        }
        try {
            val context = instrumentation.targetContext
            ActivityScenario.launch<LearningUiFixtureActivity>(Intent(context, LearningUiFixtureActivity::class.java)
                .putExtra("empty", true).putExtra("replayStore", store).putExtra("quizReplay", replay.toString())).use {
                waitFor("今天")
                tapNode(reveal("开始已备题"))
                val choices = listOf("准备", "无聊", "教给我", "并不是", "感觉", "不用着急", "握", "清楚地")
                for ((i, choice) in choices.withIndex()) {
                    val option = reveal(choice)
                    if (!paperOnly) capture("u4-replay-question-" + (i + 1))
                    tapNode(option)
                    val next = if (i < choices.lastIndex) "下一题" else "看结果"
                    reveal(next)
                    if (i == 2 && !paperOnly) capture("u4-replay-explanation")
                    tap(next)
                }
                waitFor("答对 6 / 8")
                waitFor("做完了")
                waitFor("答错或用过提示")
                reveal("收这个词：任せる")
                assertNull("only two distinct mistakes", find("最薄弱的点"))
                capture("u4-replay-result")
                if (scoreOnly) return
                fun checked(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
                    if (node == null) return emptyList()
                    if (node.isCheckable && node.isChecked && node.isClickable) return listOf(node)
                    return (0 until node.childCount).flatMap { checked(node.getChild(it)) }
                }
                val boxes = checked(instrumentation.uiAutomation.rootInActiveWindow).sortedBy { boundsOf(it).top }
                assertEquals(2, boxes.size)
                tapNode(boxes.first())
                tapNode(reveal("把选中的 1 条加进今天的复习"))
                waitFor("已加进今天的复习")
                if (!paperOnly) capture("u4-replay-added")
                tapNode(reveal("完成"))
                waitFor("开始复习 · 1")
                waitFor("到期 1 · 新 0")
                if (!paperOnly) capture("u4-replay-due")
                tap("自己选")
                tap("全部书籍")
                tap("中日阅读练习")
                waitFor("任せる")
                capture("u4-replay-picker")
                if (paperOnly) return
                tap("开始复习 · 1 张")
                waitFor("本组已完成 0 / 1")
                tap("显示释义")
                waitFor("回到原文")
                capture("u4-replay-review")
                tap("认识")
                waitFor("本组 1 张 · 认识 1 · 模糊 0 · 不认识 0")
                capture("u4-replay-graded")
                tap("继续读《中日阅读练习》")
                assertEquals("ui-book", waitForOpened(1).bookId)
            }
            ActivityScenario.launch<LearningUiFixtureActivity>(Intent(context, LearningUiFixtureActivity::class.java)
                .putExtra("empty", true).putExtra("replayStore", store).putExtra("replayLookup", true)).use {
                waitFor("开始复习 · 1")
                waitFor("到期 1 · 新 0")
                capture("u4-replay-reopened")
            }
        } finally { movie?.finish() }
    }


    @Test fun nativeHomeBothAppearances() {
        for (dark in listOf(false, true)) {
            val prefix = if (dark) "u5-native-dark-" else "u5-native-light-"
            ActivityScenario.launch<LearningUiFixtureActivity>(
                homeIntent(JerreaderAccent.NATIVE).putExtra("dark", dark)
                    .putExtra("storeIdle", true).putExtra("storeComics", true)
            ).use {
                waitFor("接着读")
                waitFor("全部小说")
                waitFor("全部漫画")
                capture(prefix + "home")
                waitFor("展开底栏")
                capture(prefix + "bead")
                tap("展开底栏")
                waitFor("学习")
                waitFor("接着读")
            }
        }
    }

    @Test fun nativeStudyBothAppearances() {
        nativeScreens(false)
        nativeScreens(true)
    }

    @Test fun nativeLight() = nativeScreens(false)
    @Test fun nativeDark() = nativeScreens(true)

    private fun nativeScreens(dark: Boolean) {
        val choice = JerreaderAccent.NATIVE
        val context = instrumentation.targetContext
        studyPages(choice, dark)
        ActivityScenario.launch<LearningUiFixtureActivity>(Intent(context, LearningUiFixtureActivity::class.java)
            .putExtra("storeChoice", choice.name).putExtra("dark", dark)).use {
            tap("开始复习 · 5")
            waitFor("本组已完成 0 / 5")
            tap("显示释义")
            waitFor("认识")
            waitFor("不认识")
        }
    }

    @Test fun nativeThemeChoicesPersist() {
        val context = instrumentation.targetContext
        val settings = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val original = settings.preferences.value.theme
        fun openPage() {
            tap("设置", last = true)
            tap("界面主题")
            waitFor("外观模式")
        }
        fun select(choice: JerreaderAccent) {
            if (choice == JerreaderAccent.NATIVE) reveal(choice.title) else revealAbove(choice.title)
            tap(choice.title)
            val end = SystemClock.uptimeMillis() + 8000
            while (SystemClock.uptimeMillis() < end) {
                if (settings.preferences.value.theme == choice && find(choice.title)?.let(::isOn) == true) return
                SystemClock.sleep(150)
            }
            assertEquals(choice, settings.preferences.value.theme)
            assertTrue(isOn(waitFor(choice.title)))
        }
        fun start() = ActivityScenario.launch<com.jerreader.android.MainActivity>(
            Intent(context, com.jerreader.android.MainActivity::class.java))
        try {
            settings.updateTheme(JerreaderAccent.NATIVE)
            start().use {
                openPage()
                for (choice in JerreaderAccent.visible.filterNot { it == JerreaderAccent.NATIVE }) {
                    select(choice)
                    select(JerreaderAccent.NATIVE)
                }
            }
            val stored = com.jerreader.android.settings.AndroidAppSettingsStore(context).preferences.value.theme
            assertEquals(JerreaderAccent.NATIVE, stored)
            start().use {
                openPage()
                reveal("原生")
                assertTrue(isOn(waitFor("原生")))
                assertNull(find("背景质感"))
                recordThemeLaunch("before", JerreaderAccent.NATIVE)
            }
        } finally {
            if (settings.preferences.value.theme != original) settings.updateTheme(original)
        }
    }

    // Request this method after nativeThemeChoicesPersist as a separate instrumentation
    // process on a clean AVD. The two receipts also work independently on an older store.
    @Test fun savedThemeOnProcessStart() {
        val context = instrumentation.targetContext
        val settings = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val onLaunch = settings.preferences.value.theme
        val persisted = com.jerreader.android.settings.AndroidAppSettingsStore(context).preferences.value.theme
        assertEquals(persisted, onLaunch)
        ActivityScenario.launch<com.jerreader.android.MainActivity>(
            Intent(context, com.jerreader.android.MainActivity::class.java)).use {
            tap("设置", last = true)
            tap("界面主题")
            waitFor("外观模式")
            reveal(onLaunch.title)
            assertTrue(isOn(waitFor(onLaunch.title)))
            if (onLaunch == JerreaderAccent.NATIVE) {
                assertNull(find("背景质感"))
                capture("u4-native-cold-themes")
            }
            recordThemeLaunch("after", onLaunch)
        }
    }

    private fun recordThemeLaunch(stage: String, selected: JerreaderAccent) {
        val context = instrumentation.targetContext
        val stored = context.getSharedPreferences("jerreader_app_settings", android.content.Context.MODE_PRIVATE)
            .getString("app.theme", null)
        assertEquals(selected, JerreaderAccent.fromStorage(stored))
        val directory = File(context.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        File(directory, "u4-theme-" + stage + ".txt").writeText(
            "pid=" + android.os.Process.myPid() + "\nstored=" + (stored ?: "absent") +
                "\nselected=" + selected.storageValue + "\n")
    }

    @Test fun studyGlassLight() = studyPages(JerreaderAccent.OCEAN, false)
    @Test fun studyLibraryLight() = studyPages(JerreaderAccent.AMBER, false)
    @Test fun studyGlassDark() = studyPages(JerreaderAccent.OCEAN, true)
    @Test fun studyLibraryDark() = studyPages(JerreaderAccent.AMBER, true)

    @Test fun studyRevisedGlass() = studyPages(JerreaderAccent.OCEAN, false, revised = true)
    @Test fun studyRevisedLibrary() = studyPages(JerreaderAccent.AMBER, true, revised = true)

    private fun studyPages(choice: JerreaderAccent, dark: Boolean, revised: Boolean = false) {
        val context = instrumentation.targetContext
        val settings = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val original = settings.preferences.value
        val native = choice == JerreaderAccent.NATIVE
        val name = (if (native) "u5-" else "u4-") + choice.storefront.name.lowercase() + if (dark) "-dark-" else "-light-"
        try {
            settings.updateTheme(choice)
            settings.updateAppearanceMode(if (dark) JerreaderAppearanceMode.DARK else JerreaderAppearanceMode.LIGHT)
            settings.updateBackdropGlow(true)
            ActivityScenario.launch<LearningUiFixtureActivity>(Intent(context, LearningUiFixtureActivity::class.java)
                .putExtra("storeChoice", choice.name).putExtra("dark", dark).putExtra("storeIdle", revised)).use {
                waitFor("开始复习 · 5")
                if (revised && find("展开底栏") != null) tap("展开底栏")
                capture(name + "today")
                if (revised) {
                    waitFor("展开底栏")
                    capture(name + "today-bead")
                    tap("展开底栏")
                }
                waitFor("到期 1 · 新 4")
                waitFor("今天已复习 0 张，共 5 张")
                for ((tab, anchor, page) in listOf(Triple("词句本", "新词 2", "notebook"),
                    Triple("练习", "练最近译句", "practice"), Triple("翻译", "词语", "translate"))) {
                    if (revised && page == "translate") continue
                    if (revised && find("展开底栏") != null) tap("展开底栏")
                    tap(tab)
                    waitFor(anchor)
                    if (!native || page == "notebook") capture(name + page)
                    if (revised) {
                        waitFor("展开底栏")
                        capture(name + page + "-bead")
                        tap("展开底栏")
                    }
                }
            }
            ActivityScenario.launch<com.jerreader.android.MainActivity>(
                Intent(context, com.jerreader.android.MainActivity::class.java)).use {
                tap("设置", last = true)
                waitFor("默认阅读排版")
                if (!revised) capture(name + "settings")
                tap("界面主题")
                waitFor("外观模式")
                if (!native) capture(name + "themes")
            }
        } finally {
            settings.updateTheme(original.theme)
            settings.updateAppearanceMode(original.appearanceMode)
            settings.updateBackdropGlow(original.backdropGlow)
        }
    }

    @Test fun studyTouchThemeAndLongCard() {
        val context = instrumentation.targetContext
        for ((choice, dark) in listOf(JerreaderAccent.OCEAN to false, JerreaderAccent.AMBER to true)) {
            val name = "u4-" + choice.storefront.name.lowercase() + if (dark) "-dark-" else "-light-"
            ActivityScenario.launch<LearningUiFixtureActivity>(Intent(context, LearningUiFixtureActivity::class.java)
                .putExtra("storeChoice", choice.name).putExtra("dark", dark)
                .putExtra("themeTouch", true).putExtra("storeIdle", true)).use {
                waitFor("外观模式")
                waitFor("展开底栏")
                capture(name + "themes-bead")
            }
            ActivityScenario.launch<LearningUiFixtureActivity>(Intent(context, LearningUiFixtureActivity::class.java)
                .putExtra("storeChoice", choice.name).putExtra("dark", dark).putExtra("longCards", true)).use {
                tap("开始复习 · 5")
                waitFor("本组已完成 0 / 5")
                tap("显示释义")
                waitFor("认识")
                capture(name + "review")
            }
        }
    }

    @Test fun studySettingsAndThemePersistence() {
        val context = instrumentation.targetContext
        val settings = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val original = settings.preferences.value
        val names = listOf("老图书馆", "紫藤花廊", "清水展厅", "玻璃书店")
        fun selected(label: String) {
            val until = SystemClock.uptimeMillis() + 8_000
            while (SystemClock.uptimeMillis() < until) {
                if (find(label)?.let(::isOn) == true) return
                SystemClock.sleep(150)
            }
            assertTrue("Expected selection: " + label, isOn(waitFor(label)))
        }
        fun start() = ActivityScenario.launch<com.jerreader.android.MainActivity>(
            Intent(context, com.jerreader.android.MainActivity::class.java))
        try {
            settings.updateAppearanceMode(JerreaderAppearanceMode.LIGHT)
            settings.updateTheme(JerreaderAccent.OCEAN)
            start().use {
                tap("设置", last = true)
                names.forEachIndexed { i, name ->
                    tap("主题，" + name)
                    selected("主题，" + name)
                    tap("界面主题")
                    selected(name)
                    val next = names[(i + 2) % names.size]
                    tap(next)
                    selected(next)
                    back()
                    selected("主题，" + next)
                }
            }
            start().use {
                tap("设置", last = true)
                selected("主题，紫藤花廊")
                capture("u4-settings-relaunched")
                for ((label, anchor) in listOf("默认阅读排版" to "字体与字号", "翻译与 AI" to "翻译服务",
                    "AI 大模型" to "添加供应商", "备份与恢复" to "备份中心",
                    "数据与隐私" to "写出副本", "操作指南" to "快速开始")) {
                    tap(label)
                    waitFor(anchor)
                    if (label == "操作指南") reveal("学习怎么用")
                    capture("u4-settings-route-" + label)
                    back()
                    waitFor("主题，老图书馆")
                }
            }
        } finally {
            settings.updateTheme(original.theme)
            settings.updateAppearanceMode(original.appearanceMode)
            settings.updateBackdropGlow(original.backdropGlow)
        }
    }

    @Test fun studyGuideFromEmptyTodayAndPractice() {
        launch(empty = true).use {
            tap("学习怎么用")
            waitFor("读的时候收")
            capture("u4-guide-from-today")
            back()
            tap("练习")
            tap("使用说明")
            waitFor("读的时候收")
            capture("u4-guide-from-practice")
            back()
            reveal("原句挖空")
        }
    }

    @Test fun studyTwentyWordSwipes() = stressReview("word")
    @Test fun studyTwentyLineSwipes() = stressReview("line")
    @Test fun studyTwentyComicSwipes() = stressReview("comic")

    private fun stressReview(kind: String) {
        val context = instrumentation.targetContext
        ActivityScenario.launch<LearningUiFixtureActivity>(Intent(context, LearningUiFixtureActivity::class.java)
            .putExtra("reviewStress", kind)).use {
            tap("自己选")
            tap("开始复习 · 20 张")
            val screen = context.resources.displayMetrics
            repeat(20) { i ->
                val position = "本组已完成 " + i + " / 20"
                waitFor(position)
                tap(if (kind == "line") "显示译文" else "显示释义")
                val gradeBounds = boundsOf(waitFor("认识"))
                val progressBounds = boundsOf(waitFor(position))
                fun assertFixedControls() {
                    assertEquals("Progress moved on $kind card $i", progressBounds, boundsOf(waitFor(position)))
                    assertEquals("Rating moved on $kind card $i", gradeBounds, boundsOf(waitFor("认识")))
                }
                val x = screen.widthPixels * .5f
                val y = progressBounds.bottom + 146f * screen.density
                val side = if (i % 2 == 0) 1 else -1
                val distance = 73f * screen.density
                if (i == 0) capture("u4-stress-" + kind + "-before")
                drag(x, y + distance, x, y - distance)
                assertFixedControls()
                if (i == 0) capture("u4-stress-" + kind + "-inside")
                drag(x, y - distance, x, y + distance)
                assertFixedControls()
                if (i == 0) capture("u4-stress-" + kind + "-returned")
                drag(x, y, x + 124f * screen.density * side, y)
            }
            waitFor("本组 20 张 · 认识 10 · 模糊 0 · 不认识 10")
            capture("u4-stress-" + kind + "-result")
        }
    }

    @Test fun studyReviewDragAndSingleGrade() {
        val context = instrumentation.targetContext
        ActivityScenario.launch<LearningUiFixtureActivity>(Intent(context, LearningUiFixtureActivity::class.java)
            .putExtra("longCards", true)).use {
            tap("开始复习 · 5")
            waitFor("本组已完成 0 / 5")
            val metrics = context.resources.displayMetrics
            val x = metrics.widthPixels * .43f
            val y = boundsOf(waitFor("食べる")).centerY() + 52 * metrics.density
            val dx = 116 * metrics.density
            capture("u4-review-front")
            drag(x, y, x + dx, y)
            waitFor("本组已完成 0 / 5")
            assertNull(find("认识"))
            tap("显示释义")
            waitFor("认识")
            capture("u4-review-back")
            val pressed = SystemClock.uptimeMillis()
            fun finger(action: Int, px: Float) {
                val event = MotionEvent.obtain(pressed, SystemClock.uptimeMillis(), action, px, y, 0)
                try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            finger(MotionEvent.ACTION_DOWN, x)
            try {
                for (index in 1..8) {
                    SystemClock.sleep(32)
                    finger(MotionEvent.ACTION_MOVE, x + dx * index / 8)
                }
                capture("u4-review-drag")
            } finally { finger(MotionEvent.ACTION_UP, x + dx) }
            waitFor("本组已完成 1 / 5")
            waitFor("躊躇う")
            tap("显示释义")
            val button = waitFor("模糊")
            tapNode(button)
            button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            waitFor("本组已完成 2 / 5")
            tap("显示译文")
            waitFor("不认识")
            capture("u4-review-sentence")
            drag(x, y, x - dx, y)
            waitFor("本组已完成 3 / 5")
            tap("显示释义")
            waitFor("认识")
            capture("u4-review-comic")
            tap("认识")
            waitFor("本组已完成 4 / 5")
            tap("显示译文")
            tap("认识")
            waitFor("本组 5 张 · 认识 3 · 模糊 1 · 不认识 1")
            capture("u4-review-end")
        }
    }

    @Test fun storefrontGlassLight() = storefrontPages(JerreaderAccent.OCEAN, false)
    @Test fun storefrontGlassDark() = storefrontPages(JerreaderAccent.OCEAN, true)
    @Test fun storefrontOtherLight() {
        JerreaderAccent.visible.drop(1).forEach { storefrontPages(it, false) }
    }
    @Test fun storefrontOtherDark() {
        JerreaderAccent.visible.drop(1).forEach { storefrontPages(it, true) }
    }

    private fun storefrontPages(choice: JerreaderAccent, dark: Boolean) {
        val context = instrumentation.targetContext
        val settings = (context.applicationContext as com.jerreader.android.JerreaderApplication).graph.appSettings
        val original = settings.preferences.value
        val glass = choice == JerreaderAccent.OCEAN
        val name = "u1-" + choice.storefront.name.lowercase() + if (dark) "-dark-" else "-light-"
        fun fixture(shelf: Boolean = false, many: Boolean = false, empty: Boolean = false,
                    texture: Boolean = true, background: Boolean? = null, opaque: Boolean = false): ActivityScenario<LearningUiFixtureActivity> {
            val intent = Intent(context, LearningUiFixtureActivity::class.java)
                .putExtra("storeChoice", choice.name).putExtra("storeTexture", texture)
                .putExtra("dark", dark).putExtra("empty", empty)
                .putExtra("storeMany", many).putExtra("storeShelf", shelf)
                .putExtra("storeOpaque", opaque)
            if (background != null) intent.putExtra("storeBackgroundOnly", background)
            return ActivityScenario.launch(intent)
        }
        val invalidScrolls = mutableListOf<String>()
        fun scrollMoved(key: String, fraction: Float): Boolean {
            // Use exactly the two saved frames. Ignore the clock, the fixed
            // header and the dock. The finer header check uses the originals.
            val dir = File(context.getExternalFilesDir(null), "learning-ui")
            fun sample(suffix: String): Bitmap {
                val file = File(dir, name + key + suffix + ".png")
                val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                return checkNotNull(android.graphics.BitmapFactory.decodeFile(file.path, options))
            }
            val first = sample("-scroll-start")
            val second = sample("-scroll")
            try {
                require(first.width == second.width && first.height == second.height)
                val height = first.height * fraction
                var moved = 0
                var count = 0
                for (y in (height * .39f).toInt() until (height * .69f).toInt()) {
                    for (x in first.width / 20 until first.width * 19 / 20) {
                        val a = first.getPixel(x, y)
                        val b = second.getPixel(x, y)
                        if (kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)) >= 18) moved++
                        count++
                    }
                }
                return count > 0 && moved > count / 100
            } finally {
                first.recycle()
                second.recycle()
            }
        }
        // Only resize the test Activity's content. Keep the physical guest, font
        // scale, status bar and actual screen composables unchanged.
        fun <T : android.app.Activity> checkHeader(scenario: ActivityScenario<T>, key: String) {
            var previous = 0
            var fraction = 1f
            scenario.onActivity { activity ->
                val content = activity.findViewById<android.view.View>(android.R.id.content)
                previous = content.layoutParams.height
                val height = minOf(content.height, (content.width * 1.02f).toInt())
                fraction = height.toFloat() / content.rootView.height
                content.layoutParams = content.layoutParams.apply { this.height = height }
            }
            try {
                settleScreen()
                capture(name + key + "-scroll-start")
                // The floating dock sits at 72–89% of this shorter content
                // area. Starting there activates a tab instead of a list.
                drag(.63f * fraction, .38f * fraction)
                capture(name + key + "-scroll")
                val learning = find("今天") != null && find("词句本") != null
                if (learning != (key != "settings")) invalidScrolls += "$key changed page"
                if (!scrollMoved(key, fraction)) invalidScrolls += "$key did not scroll"
            } finally {
                scenario.onActivity { activity ->
                    val content = activity.findViewById<android.view.View>(android.R.id.content)
                    content.layoutParams = content.layoutParams.apply { height = previous }
                }
                settleScreen()
            }
        }
        fun settingsPage(texture: Boolean) {
            settings.updateBackdropGlow(texture)
            ActivityScenario.launch<com.jerreader.android.MainActivity>(
                Intent(context, com.jerreader.android.MainActivity::class.java)
            ).use {
                tap("设置", last = true)
                waitFor("默认阅读排版")
                capture(name + if (texture) "settings" else "flat-settings")
                if (texture && glass) {
                    checkHeader(it, "settings")
                    scrollBackward()
                    tap("界面主题")
                    waitFor("玻璃书店")
                    capture(name + "theme")
                }
            }
        }
        try {
            settings.updateTheme(choice)
            settings.updateAppearanceMode(if (dark) JerreaderAppearanceMode.DARK else JerreaderAppearanceMode.LIGHT)
            settings.updateBackdropGlow(true)
            fixture(shelf = true, many = true).use {
                waitFor("书架更多操作")
                waitFor("全部小说")
                capture(name + "home")
                if (glass) {
                    tap("全部小说")
                    waitFor("返回书架")
                    scrollForward()
                    capture(name + "all")
                    // The first drag records a scrolled grid. Search is revealed
                    // by pulling down at its top, not by scrolling further down.
                    scrollBackward()
                    if (find("搜索书名、作者、系列、文件夹或标签")?.isVisibleToUser != true) {
                        scrollBackward()
                    }
                    setInput("银河")
                    waitFor("清除搜索")
                    waitFor("银河铁道之夜")
                    capture(name + "search")
                }
            }
            if (glass) {
                fixture(shelf = true).use { waitFor("全部小说"); capture(name + "few") }
                fixture(shelf = true, empty = true).use { waitFor("把第一本书放进来"); capture(name + "empty") }
            }
            fixture().use {
                waitFor("开始复习 · 5")
                capture(name + "today")
                if (glass) {
                    checkHeader(it, "today")
                    for ((title, anchor, page) in listOf(Triple("词句本", "新词 2", "notebook"),
                        Triple("练习", "词语复习", "practice"), Triple("翻译", "词语", "translate"))) {
                        tap(title)
                        waitFor(anchor)
                        capture(name + page)
                        checkHeader(it, page)
                    }
                }
            }
            if (glass) fixture().use {
                tap("开始复习 · 5")
                waitFor("食べる")
                capture(name + "review")
            }
            settingsPage(true)
            for (home in listOf(true, false)) fixture(empty = true, background = home).use {
                settleScreen()
                capture(name + if (home) "background-home" else "background-page")
            }
            if (glass) {
                fixture(shelf = true, many = true, texture = false).use { waitFor("全部小说"); capture(name + "flat-home") }
                fixture(texture = false).use { waitFor("开始复习 · 5"); capture(name + "flat-today") }
                settingsPage(false)
                fixture(opaque = true).use { waitFor("开始复习 · 5"); capture(name + "opaque-today") }
                assertTrue("Invalid scroll evidence: $invalidScrolls", invalidScrolls.isEmpty())
            }
        } finally {
            settings.updateTheme(original.theme)
            settings.updateAppearanceMode(original.appearanceMode)
            settings.updateBackdropGlow(original.backdropGlow)
        }
    }

    @Test fun primaryTabsAndLocalModels() {
        setSystemFontScale(false)
        val intent = Intent(instrumentation.targetContext, com.jerreader.android.MainActivity::class.java)
        ActivityScenario.launch<com.jerreader.android.MainActivity>(intent).use {
            waitFor("书架"); capture("android-library")
            waitFor("全部小说"); waitFor("全部漫画"); waitFor("把第一本书放进来")
            waitFor("本机保存，不会上传"); waitFor("从备份恢复")
            tap("书架更多操作")
            for (option in listOf("最近", "书名", "作者", "批量整理小说", "批量整理漫画")) waitFor(option)
            tap("最近")
            // As on iOS, "+" first asks for a format; the system picker then
            // accepts only that type and greys the other files out.
            tap("导入电子书"); waitFor("先选择文件格式"); waitFor("选择文档"); capture("android-import-options")
            check(find("只选 AZW3 文件") == null) { "书籍 lists only book formats" }
            fun openAndCancel(format: String) {
                tap("只选 " + format + " 文件")
                waitForFolderPicker()
                capture("android-import-picker-" + format.lowercase())
                back()
                waitFor("先选择文件格式")
                reveal("选择 " + format + " 文件")
            }
            openAndCancel("PDF")
            capture("android-import-options-pdf")
            for (format in listOf("EPUB", "DOCX", "TXT")) openAndCancel(format)
            reveal("兼容模式"); tap("兼容模式"); waitForFolderPicker(); back()
            waitFor("先选择文件格式")
            tap("取消"); waitGone("先选择文件格式")
            waitFor("书架")
            // 漫画: its own empty section, and "+" lists the comic formats.
            tap("全部漫画"); waitFor("返回书架"); waitFor("导入漫画文件")
            capture("android-library-comics-empty")
            tap("导入漫画文件"); waitFor("先选择文件格式"); waitFor("导入漫画")
            waitFor("只选 AZW3 文件"); waitFor("只选 MOBI 文件"); waitFor("只选 CBZ 文件")
            check(find("只选 DOCX 文件") == null) { "漫画 lists only comic formats" }
            for (format in listOf("AZW3", "MOBI", "CBZ")) openAndCancel(format)
            capture("android-import-options-comics")
            tap("取消"); settleScreen(); check(find("先选择文件格式") == null)
            tap("返回书架"); tap("全部小说"); waitFor("导入电子书"); tap("返回书架")
            waitFor("把第一本书放进来")
            tap("学习"); waitFor("今天"); waitFor("去书架"); capture("android-main-today")
            tap("翻译"); waitFor("词语"); capture("android-main-learning"); assertOneScreen("服务")
            setInput("practice draft")
            tap("设置"); waitFor("默认阅读排版"); capture("android-settings"); assertOneScreen("默认阅读排版", last = "Jerry Wong")
            tap("界面主题"); waitFor("玻璃书店"); waitFor("学习"); capture("android-settings-theme")
            // 2.0.1: the page also carries 外观模式, five themes and 背景质感.
            waitFor("外观模式"); waitFor("跟随系统"); waitFor("紫藤花廊"); waitFor("清水展厅")
            tap("老图书馆"); tap("玻璃书店")
            reveal("背景质感"); capture("android-settings-theme-lower")
            tap("深色"); capture("android-settings-theme-dark"); tap("跟随系统")
            // 2.0.1: leaving 设置 from a sub-page and coming back lands on
            // its first page, as on iOS, rather than on the page left open.
            tap("学习"); waitFor("practice draft")
            tap("设置"); waitFor("默认阅读排版"); settleScreen()
            check(find("主题风格") == null) { "设置 must reopen on its first page" }
            tap("默认阅读排版"); waitFor("字体与字号"); waitFor("学习"); capture("android-settings-reader")
            reveal("日文原版排版"); capture("android-settings-reader-lower"); back()
            tap("数据与隐私"); waitFor("写出副本"); waitFor("学习"); capture("android-settings-privacy"); back()
            tap("备份与恢复"); waitFor("备份中心"); waitFor("立即备份"); waitFor("学习"); capture("android-settings-backup")
            // Fresh installations should choose a visible external folder,
            // rather than silently writing a backup into the app sandbox.
            tap("立即备份"); waitForFolderPicker(); capture("android-backup-folder-picker"); back()
            waitFor("备份中心"); reveal("从备份文件夹恢复"); tap("从备份文件夹恢复")
            waitForFolderPicker(); back(); waitFor("备份中心"); back()
            tap("操作指南"); waitFor("快速开始"); waitFor("学习"); capture("android-settings-guide"); back()
            tap("翻译与 AI"); waitFor("翻译服务"); capture("android-settings-translation"); reveal("离线资源"); tap("离线资源")
            // 2.2.3: the bundled ECDICT and JMdict lead the page; the full
            // ECDICT download now follows the sentence models further down.
            waitFor("内置词典"); waitFor("英汉词典：ECDICT 常用词 58,249 条 · MIT")
            waitFor("日汉 / 日英词典：JMdict 常用词 22,671 条 · CC BY-SA 4.0")
            check(find("来源与许可") == null)
            check(find("仅使用 Wi-Fi 下载") == null)
            check(find("查词") == null)
            capture("android-offline-resources")
            reveal("中日句段翻译"); reveal("完整英汉词库（可选下载）"); reveal("卸载"); waitFor("下载")
            capture("android-offline-resources-lower")
            back(); back(); reveal("Jerry Wong"); capture("android-about")
            tap("学习"); waitFor("practice draft")
            tap("词句本"); tap("翻译"); waitFor("practice draft"); capture("android-draft-restored")
        }
    }

    @Test fun contextualLookupActionsAndAI() {
        launchContextual().use {
            waitFor("吃"); capture("android-contextual-result")
            reveal("加入生词本"); tap("加入生词本"); waitFor("取消收藏")
            tap("取消收藏"); waitFor("加入生词本")
            tap("复制词条"); waitFor("词条内容已复制到剪贴板。"); tap("好")
            reveal("开始解析"); tap("开始解析"); waitFor("重新解析")
            // The disclosure shares its title with the card above it: go to the end and take the lower one.
            settleScreen(); repeat(4) { scrollForward() }
            tap("AI 语境建议", last = true)
            reveal("这是离线测试的语境建议：原句描述已经发生的动作。")
            capture("android-contextual-ai")
        }
    }
    @Test fun contextualInputEditingClearsPreviousResult() {
        launchContextual().use {
            waitFor("吃")
            setInput("こうせい")
            assertNull(find("词典释义 · 中文"))
            tap("查询")
            waitFor("选择词条 / 释义")
            assertNull(find("词典释义 · 中文"))
            reveal("校正（こうせい）"); tap("校正（こうせい）")
            reveal("词典释义 · 中文")
            assertNull(find("选择词条 / 释义"))
            reveal("更换词条 / 释义"); tap("更换词条 / 释义")
            waitFor("选择词条 / 释义"); assertNull(find("词典释义 · 中文"))
            reveal("校正（こうせい）"); tap("校正（こうせい）")
            reveal("词典释义 · 中文"); capture("android-contextual-selected-sense")
        }
    }
    // Two tests rather than one: the device run sets the system font before a
    // test starts, so each test gets a single font size.
    @Test fun contextualLargeFont() {
        launchContextual(large = true).use {
            waitFor("语境查词"); reveal("吃"); capture("android-contextual-large-result")
            reveal("加入生词本"); capture("android-contextual-large-actions")
            // At this font the button sits at the bottom edge, and the
            // confirmation line added above the card pushes it below the
            // screen, so scroll to it.
            tap("加入生词本"); reveal("取消收藏")
        }
    }
    @Test fun contextualPersistenceFailure() {
        launchContextual(failSave = true).use {
            waitFor("释义仍可查看；可点击收藏重试保存。"); tap("好")
            waitFor("吃"); capture("android-contextual-save-failure")
        }
    }
    @Test fun aiModelsProvidersAndModels() {
        // The AI 大模型 pages on fixture settings: requests are fakes, the key
        // lives in memory, and nothing leaves the device.
        setSystemFontScale(false)
        ActivityScenario.launch<LearningUiFixtureActivity>(Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("aiModels", true)).use {
            waitFor("Jerreader 正在用"); waitFor("这个供应商还没有填 API Key，填好后才能翻译。")
            capture("android-ai-models")
            tap("添加供应商"); waitFor("推荐"); capture("android-ai-add-provider")
            // 套餐: the ChatGPT plan card and Claude's API credits. Nothing here
            // signs in or opens a page, so the test stays offline.
            tap("套餐"); waitFor("Continue with ChatGPT"); waitFor("Claude 套餐额度")
            check(find("账号与模型") == null) { "Signed out, there is no account row" }
            capture("android-ai-add-provider-plan")
            reveal("Coding Plan、Token Plan 这类编程套餐的条款只允许在编程工具里使用，阅读翻译不在其列，所以这里不提供。")
            waitFor("Claude Max / Ultra 的 API 额度")
            capture("android-ai-add-provider-plan-claude")
            tap("预设"); waitFor("推荐")
            tap("Claude"); waitFor("claude-sonnet-5-5")
            tap("显示密钥"); setInput("sk-ui-fixture")
            reveal("测试连接"); tap("测试连接"); waitFor("连接正常，用时 0.4 秒。点“添加”保存。")
            capture("android-ai-provider-setup")
            tap("添加"); waitFor("已添加 Claude，它现在是正在用的模型。")
            tap("用它翻译"); waitFor("翻译服务已换成 AI 大模型。")
            check(find("用它翻译") == null)
            capture("android-ai-models-added")
            tap("换模型"); waitFor("claude-sonnet-5-5"); capture("android-ai-model-switcher")
            tap("claude-sonnet-5-5"); waitFor("已换成 Claude 的 claude-sonnet-5-5。")
            tap("Claude", last = true); waitFor("已填写"); capture("android-ai-provider-detail")
            reveal("添加模型"); tap("添加模型"); tap("获取可用模型"); tap("mock-text-latest")
            waitFor("已添加 mock-text-latest。")
            // 2.9.0: 用量与余额 above 模型 puts the fourth model under the fold.
            reveal("mock-text-latest"); tap("mock-text-latest"); reveal("测试连接"); tap("测试连接"); waitFor("连接正常，用时 0.4 秒")
            capture("android-ai-model-detail")
            reveal("删除这个模型"); tap("删除这个模型"); tap("删除")
            // Back on the provider page, still scrolled to its model list; the
            // key row (已填写) is above 用量与余额 since 2.9.0.
            revealAbove("已填写")
            check(find("mock-text-latest") == null)
            // 2.10.0 (R2 test, spec 2.6): the page no longer says it added the model it just deleted. The notice
            // was shown above (waitFor "已添加 mock-text-latest。" after the add) and sits at the top of the page, so
            // look there, scrolled all the way up, for any "已添加 mock" notice before asserting it is gone.
            repeat(4) { scrollBackward() }
            settleScreen()
            check(findAll("已添加 mock", partial = true).isEmpty()) { "The deleted model's notice is still on the page" }
            check(find("已添加 mock-text-latest。") == null)
        }
    }

    @Test fun japaneseAndChineseLookupWorkWithoutNetwork() {
        launch(empty = true, section = "translate").use {
            tap("自动识别"); tap("日语"); tap("词语"); setInput("食べる"); tap("翻译", last = true)
            // 2.2.3: the bundled JMdict answers first, one sense a line.
            waitFor("吃；食用（to eat）")
            // The dictionary entry takes the spare height; 清空 and 翻译 must
            // stay in the input area all the same.
            waitFor("清空"); capture("android-japanese-offline-result")
            // Both menus name Chinese "简体中文", as on iOS, and the result card
            // repeats the target as a plain label. Set the target first, while
            // the source still reads 日语, so the first match is always the menu.
            tap("简体中文"); tap("日语", last = true); tap("日语"); tap("简体中文", last = true); setInput("阅读"); capture("android-chinese-before-query"); tap("翻译", last = true)
            waitFor("読む（よむ）"); capture("android-chinese-offline-result")
        }
    }

    @Test fun bundledDictionaryFindsNonCoreWordsAndHandlesMisses() {
        launch(empty = true, section = "translate").use {
            tap("词语"); tap("自动识别"); tap("日语")
            // 2.2.3: JMdict, ahead of the Wiktionary lexicon, has this word.
            setInput("曖昧"); tap("翻译", last = true); waitFor("含糊；模糊不清（vague; ambiguous; unclear）"); waitFor("清空")
            capture("android-dictionary-japanese")
        }
    }

    // MARK: 学习页 (2.7.0, SPEC §5). The seed is LearningUiFixtureSeed: the same data as iOS LearningUIFixture, whose
    // numbers these tests expect too: 开始复习 · 5, 到期 1 · 新 4, 词句本 8 · 已掌握 1, and 新词 2 / 学习中 1 / 熟悉 1 / 已掌握 1.

    // Locate an action under the requested book. On a short window only the
    // first book's row of actions is initially in the accessibility tree.
    private fun todayBookAction(title: String, label: String): AccessibilityNodeInfo {
        reveal(title)
        repeat(5) {
            val row = find(title)?.let(::boundsOf)
            if (row != null) {
                val nextBook = if (title == "中日阅读练习") find("漫画练习")?.let(::boundsOf)?.top else null
                val limit = nextBook ?: Int.MAX_VALUE
                findAll(label).firstOrNull {
                    val box = boundsOf(it)
                    it.isVisibleToUser && !box.isEmpty && box.top >= row.bottom && box.bottom <= limit
                }?.let { return it }
            }
            drag(.68f, .54f)
        }
        capture("android-today-missing-book-action")
        error("Missing $label under $title")
    }

    @Test fun fourTabsOpenOnTodayWithItsNumbers() {
        launch().use {
            waitFor("开始复习 · 5")
            var previousX = -1
            for (title in listOf("今天", "词句本", "练习", "翻译")) {
                val centerX = boundsOf(waitFor(title)).centerX()
                assertTrue("tab $title is after the tab before it", centerX > previousX)
                previousX = centerX
            }
            assertTrue("今天 is the page it opens on", isOn(waitFor("今天")))
            assertNull(find("生词本")); assertNull(find("历史"))
            waitFor("到期 1 · 新 4")
            waitFor("今天已复习 0 张，共 5 张")
            for ((title, counts) in listOf("中日阅读练习" to "待复习 1 · 词句 6", "漫画练习" to "待复习 0 · 词句 2")) {
                reveal(title)
                reveal(counts)
                todayBookAction(title, "继续读")
                todayBookAction(title, "练这本")
            }
            reveal("新收 4")
            assertTrue("nothing was looked up in two places yet", findAll("查过多次", partial = true).isEmpty())
            reveal("词句本 8 · 已掌握 1")
            assertNull("the two kind buttons moved to 练习", find("词语 1"))
            capture("android-today")
        }
    }

    @Test fun todayFitsOneScreen() {
        // As on iPhone, the short guide fits; the review box and two books
        // may scroll, with the last action resting above the dock.
        launch(empty = true).use {
            waitFor("去书架")
            if (windowHeightDp() >= 850f) assertOneScreen("去书架", last = "学习设置")
            capture("android-today-short")
        }
        launch().use {
            assertTrue(waitFor("开始复习 · 5").isVisibleToUser)
            capture("android-today-long")
            reveal("词句本 8 · 已掌握 1")
            reveal("学习设置")
            scrollForward()
            val last = waitFor("学习设置")
            val gap = boundsOf(checkNotNull(instrumentation.uiAutomation.rootInActiveWindow)).bottom - boundsOf(last).bottom
            assertTrue("settings behind the dock: $gap px", last.isVisibleToUser && gap >= 108 * instrumentation.targetContext.interfaceDensity - 1)
            capture("android-today-end")
        }
    }

    @Test fun todayReviewGroupRunsFromTheSourceToTheEnd() {
        launch().use {
            tap("开始复习 · 5")
            // The book opened last comes first: its due word, its new word, then its sentence; the comic after.
            waitFor("食べる")
            waitFor("毎朝、ご飯を食べる。"); waitFor("中日阅读练习")
            waitFor("本组已完成 0 / 5")
            capture("android-review-word-front")
            tap("显示释义")
            waitFor("たべる"); waitFor("每天早上吃饭。"); waitFor("回到原文")
            capture("android-review-word-back")
            tap("认识")

            waitFor("躊躇う"); tap("显示释义"); tap("模糊")

            waitFor("毎日、日本語の本を読む。")
            tap("显示译文"); waitFor("每天读日语书。"); capture("android-review-sentence-back")
            tap("认识")

            waitFor("ドキドキ"); waitFor("漫画裁图")
            tap("显示释义"); tap("认识")

            waitFor("漫画裁图")
            assertNull("the front has no text beside the crop", find("胸が高鳴る…！"))
            tap("显示译文"); waitFor("识字原文"); waitFor("心怦怦直跳……！")
            tap("不认识")

            waitFor("本组 5 张 · 认识 3 · 模糊 1 · 不认识 1")
            waitFor("继续读《中日阅读练习》")
            assertNull("nothing more to review today", find("再来一组"))
            capture("android-review-end")
            back()
            waitFor("今天的做完了")
            assertTrue(findAll("开始复习", partial = true).isEmpty())
            assertFalse(waitFor("今天的做完了").isClickable)
            waitFor("今天已复习 5 张，共 5 张")
        }
    }

    @Test fun practiceOnlyThisBookAndOpeningTheSource() {
        launch().use {
            waitFor("开始复习 · 5")
            tapNode(todayBookAction("漫画练习", "练这本"))
            waitFor("《漫画练习》")
            waitFor("ドキドキ")
            assertNull("only this book's cards", find("食べる"))
            waitFor("本组已完成 0 / 2")
            waitFor("漫画裁图")
            capture("android-review-comic-word")
            tap("显示释义"); waitFor("识字原文")
            tap("回到原文")
            val opened = waitForOpened(1)
            assertEquals("ui-comic", opened.bookId)
            assertTrue(opened.locatorJson, opened.locatorJson?.contains("page-3.jpg") == true)
            assertTrue("the balloon to outline: ${opened.regionJson}", opened.regionJson?.contains("\"x\":0.12") == true)
            tap("认识")
            waitFor("漫画裁图"); tap("显示译文"); tap("认识")
            waitFor("本组 2 张 · 认识 2 · 模糊 0 · 不认识 0")
            waitFor("继续读《漫画练习》")
        }
    }

    @Test fun notebookSegmentsStatusBarAndFilters() {
        launch().use {
            tap("词句本")
            waitFor("词语"); waitFor("句子与台词"); waitFor("语法")
            // The status bar, with its numbers.
            waitFor("新词 2"); waitFor("学习中 1"); waitFor("熟悉 1"); waitFor("已掌握 1")
            val shown = textsWhileScrolling()
            assertTrue("食べる is in the list", "食べる" in shown)
            assertTrue("躊躇う was met three times in one book", "见过 3 次" in shown)
            assertFalse("已忽略 is not in the list", "猫" in shown)
            assertFalse("a word only in the history is not in the notebook", "図書館" in shown)
            scrollToTop()
            capture("android-notebook-words")

            tap("新词 2")
            waitFor("躊躇う"); waitFor("ドキドキ")
            assertNull(find("食べる"))
            assertTrue("新词 is the picked status", isOn(waitFor("新词 2")))
            capture("android-notebook-status-new")
            tap("新词 2")
            reveal("食べる"); scrollToTop()

            // 拟声词, 已忽略, 最近查过.
            tap("筛选：全部"); tap("拟声词")
            waitFor("ドキドキ"); assertNull(find("躊躇う")); assertNull(find("食べる"))
            capture("android-notebook-sound-effects")
            tap("筛选：拟声词"); tap("已忽略")
            waitFor("猫"); assertNull(find("食べる"))
            assertNull("the status bar is for the notebook's own states", find("新词 2"))
            tap("筛选：已忽略"); tap("最近查过")
            reveal("図書館")
            capture("android-notebook-recent")
            scrollToTop()
            tap("筛选：最近查过"); tap("全部", last = true)
            waitFor("新词 2")

            // 句子与台词 and its 来源 menu.
            tap("句子与台词")
            waitFor("毎日、日本語の本を読む。")
            reveal("胸が高鳴る…！")
            assertTrue("the line has its crop beside it", find("裁图") != null)
            capture("android-notebook-sentences")
            scrollToTop()
            tap("来源：全部"); tap("漫画台词")
            waitFor("胸が高鳴る…！"); assertNull(find("毎日、日本語の本を読む。"))
            tap("来源：漫画台词"); tap("小说原句")
            waitFor("毎日、日本語の本を読む。"); assertNull(find("胸が高鳴る…！"))
            tap("来源：小说原句"); tap("全部", last = true)
            waitFor("胸が高鳴る…！")

            // 语法, moved here from 练习与工具.
            tap("语法")
            waitFor("〜ながら：同时进行的动作")
            capture("android-notebook-grammar")
        }
    }

    @Test fun shelfStripFiltersToOneBookAndOpensItsReview() {
        launch().use {
            tap("词句本")
            waitFor("全部书籍")
            val comicCover = waitFor("漫画练习，2 条")
            val bookCover = waitFor("中日阅读练习，6 条")
            assertTrue("the book read last is first", boundsOf(bookCover).left < boundsOf(comicCover).left)
            tap("漫画练习，2 条")
            waitFor("《漫画练习》 1 词 · 1 句 · 待复习 0")
            waitFor("ドキドキ"); assertNull(find("食べる"))
            waitFor("新词 1")
            assertTrue("a row with a crop shows its thumbnail", find("裁图") != null)
            capture("android-notebook-book")
            tap("中日阅读练习，6 条")
            waitFor("《中日阅读练习》 5 词 · 1 句 · 待复习 1")
            waitEnabled("练这本")
            tap("练这本")
            waitFor("《中日阅读练习》")
            waitFor("食べる")
            waitFor("本组已完成 0 / 3")
            back()
            waitFor("《中日阅读练习》 5 词 · 1 句 · 待复习 1")
            tap("继续读")
            val opened = waitForOpened(1)
            assertEquals("ui-book", opened.bookId)
            assertNull("继续读 opens where the reader left off", opened.locatorJson)
            tap("全部书籍")
            waitGone("《中日阅读练习》 5 词 · 1 句 · 待复习 1")
        }
    }

    @Test fun sentenceRowOpensTheSourceAtItsPlaceAndPage() {
        launch().use {
            tap("词句本"); tap("句子与台词")
            // The book's sentence was saved after the comic's line, so it is the first row.
            reveal("毎日、日本語の本を読む。")
            openSourceNear("毎日、日本語の本を読む。")
            val book = waitForOpened(1)
            assertEquals("ui-book", book.bookId)
            assertTrue(book.locatorJson, book.locatorJson?.contains("fixture-chapter.xhtml") == true)
            reveal("胸が高鳴る…！")
            openSourceNear("胸が高鳴る…！")
            val comic = waitForOpened(2)
            assertEquals("ui-comic", comic.bookId)
            assertTrue(comic.locatorJson, comic.locatorJson?.contains("page-3.jpg") == true)
            assertTrue(comic.regionJson, comic.regionJson?.contains("\"x\":0.12") == true)
        }
    }

    @Test fun openWordSourceAfterRestoringMissingLocator() = checkRestoredWordSource(null)
    @Test fun openWordAfterLearningThenLibrary() = checkRestoredWordSource("direct")
    @Test fun openWordAfterLearningThenReimport() = checkRestoredWordSource("reimport")

    @OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)
    private fun checkRestoredWordSource(mode: String?) = runBlocking<Unit> {
        val context = instrumentation.targetContext
        val graph = (context.applicationContext as JerreaderApplication).graph
        check(com.jerreader.android.ui.learningSourceOpener == null)
        val folder = File(context.cacheDir, "source-return-" + System.nanoTime()).apply { mkdirs() }
        val epub = File(folder, "jump.epub")
        createSyntheticEpub(epub, fillerParagraphs = 25)
        val book = graph.importService.importPublication(Uri.fromFile(epub)).book
        var target = book.id
        val prefix = if (mode == null) "note-source" else "note-source-$mode"
        val dao = graph.database.learningDao()
        var generated: String? = null
        try {
            val sentence = "用于验收目录跳转和 Locator 恢复。"
            val locator = """{"href":"EPUB/chapter-two.xhtml","type":"application/xhtml+xml","locations":{"progression":0.0},"text":{"highlight":"$sentence"}}"""
            val lookup = graph.learningRecords.recordLookup(WordExplanation("Locator", "Locator", null,
                LanguageCode.ENGLISH, "noun", listOf("定位"), sentenceContext = sentence, providerIdentifier = "mock-offline"),
                book.id, book.title, favorite = true)
            val input = EncounterInput(book.id, book.title, sentence)
            val place = graph.learningRecords.recordEncounter(lookup.lookupKey, input)
            generated = place.id
            assertNull(place.locatorJson)
            suspend fun archive(name: String): File {
                val out = File(folder, "$name.jerbackup.zip")
                val scopes = if (mode != null && name == "later")
                    setOf(LibraryBackupScope.LIBRARY, LibraryBackupScope.READING, LibraryBackupScope.LEARNING)
                else setOf(LibraryBackupScope.LEARNING)
                out.outputStream().use { graph.backupService.writeArchiveTo(it, scopes) }
                return out
            }
            val old = archive("first")
            val full = graph.learningRecords.recordEncounter(lookup.lookupKey, input.copy(
                translation = "定位恢复测试", locatorJson = locator, surface = "Locator"))
            assertEquals(place.id, full.id)
            val recent = archive("later")
            dao.deleteEncounter(place.id)
            if (mode == null) {
                for (file in listOf(old, recent, old, recent)) graph.backupService.restore(Uri.fromFile(file))
            } else {
                // Only the generated publication and its synthetic history are reset.
                dao.deleteWordsByBookId(book.id)
                graph.bookService.delete(book.id)
                assertNull(graph.database.bookDao().findById(book.id))
                graph.backupService.restore(Uri.fromFile(old))
                assertNull(graph.database.bookDao().findById(book.id))
                val before = checkNotNull(dao.encounterByKey(place.encounterKey))
                assertEquals(1, before.seenCount)
                assertNull(before.locatorJson)
                if (mode == "reimport") {
                    target = graph.importService.importPublication(Uri.fromFile(epub)).book.id
                    assertNotEquals(book.id, target)
                }
                repeat(2) { graph.backupService.restore(Uri.fromFile(recent)) }
                assertEquals(1, dao.allEncounters().count { it.lookupKey == lookup.lookupKey })
            }
            val key = com.jerreader.shared.learning.WordEncounterRules.key(lookup.lookupKey, target, null, sentence)
            val saved = checkNotNull(dao.encounterByKey(key))
            assertEquals(target, saved.bookId)
            assertEquals(place.id, saved.id)
            assertEquals(2, saved.seenCount)
            assertEquals(locator, saved.locatorJson)
            assertEquals("定位恢复测试", saved.translation)
            // The reader's own shortcut hides 回到原文. Enter through the ordinary notebook.
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
                tap("学习")
                tap("词句本")
                reveal("Locator")
                tap("Locator")
                waitFor("词条详情")
                reveal("回到原文")
                capture("$prefix-detail")
                tap("回到原文")
                val activity = withTimeout(20_000) {
                    var current: ReaderActivity? = null
                    while (current == null) {
                        current = withContext(Dispatchers.Main) {
                            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                                .filterIsInstance<ReaderActivity>().singleOrNull()
                        }
                        if (current == null) delay(100)
                    }
                    checkNotNull(current)
                }
                try {
                    assertEquals(target, activity.intent.getStringExtra(ReaderActivity.EXTRA_BOOK_ID))
                    assertEquals(locator, activity.intent.getStringExtra(ReaderActivity.EXTRA_INITIAL_LOCATOR))
                    withTimeout(20_000) {
                        while (!withContext(Dispatchers.Main) {
                            val nav = activity.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>()
                                .firstOrNull { it.view != null } ?: return@withContext false
                            nav.currentLocator.value.href.toString().endsWith("chapter-two.xhtml") &&
                                nav.evaluateJavascript("document.body.innerText.includes('$sentence')") == "true"
                        }) delay(100)
                    }
                    capture("$prefix-reader")
                    instrumentation.sendStatus(2, android.os.Bundle().apply {
                        val tag = if (mode == null) "RETURN-11" else "RETURN-12 mode=$mode"
                        putString("source", "$tag reader=Readium book=$target chapter=2 sentence=$sentence original=" + book.id)
                    })
                } finally { withContext(Dispatchers.Main) { activity.finish() } }
            }
        } finally {
            if (mode != null) {
                generated?.let { dao.deleteEncounter(it) }
                dao.deleteWordsByBookId(book.id)
                dao.deleteWordsByBookId(target)
            }
            graph.bookService.delete(target)
            folder.deleteRecursively()
        }
    }

    @Test fun wordDetailMarksStatusListsSourcesAndOpensThem() {
        launch().use {
            tap("词句本")
            reveal("躊躇う"); tap("躊躇う")
            waitFor("词条详情")
            waitFor("新词")
            capture("android-word-detail")

            // 标为已掌握 changes the status; 恢复自动 undoes it.
            tap("状态")
            waitFor("忽略这个词")
            assertNull("no mark yet", find("恢复自动"))
            tap("标为已掌握")
            waitFor("已掌握")
            tap("状态")
            waitFor("恢复自动")
            assertNull(find("标为已掌握"))
            tap("恢复自动")
            waitFor("新词")

            // 出处: newest first, the oldest tagged 初见.
            reveal("在 1 本书里见过 3 次")
            assertEquals("only the oldest source is 初见", 1, findAll("初见").size)
            val newest = waitFor("躊躇わず走り出した。")
            val oldest = waitFor("彼は躊躇うことなく扉を開けた。")
            assertTrue("the latest source is first", boundsOf(newest).top < boundsOf(oldest).top)
            capture("android-word-sources")

            // 回到原文 on the first source.
            waitFor("回到原文")
            tapNode(checkNotNull(findAll("回到原文").firstOrNull()) { "No 回到原文 on a source" })
            val opened = waitForOpened(1)
            assertEquals("ui-book", opened.bookId)

            // Slide a source left to delete it.
            reveal("躊躇わず走り出した。")
            swipeLeftOn(waitFor("躊躇わず走り出した。"))
            waitGone("躊躇わず走り出した。")
            waitFor("在 1 本书里见过 2 次")
            waitFor("彼は躊躇うことなく扉を開けた。")
            capture("android-word-source-deleted")
        }
    }

    @Test fun comicWordDetailShowsItsCropAndSoundEffectTag() {
        launch().use {
            tap("词句本")
            reveal("ドキドキ"); tap("ドキドキ")
            waitFor("词条详情")
            reveal("漫画裁图")
            val crop = boundsOf(waitFor("漫画裁图"))
            val density = instrumentation.targetContext.interfaceDensity
            assertTrue("a crop is at most 180 dp tall: ${crop.height()} px", crop.height() <= 180 * density + 1)
            waitFor("拟声词"); waitFor("初见")
            capture("android-word-detail-comic")
            tap("回到原文")
            val opened = waitForOpened(1)
            assertEquals("ui-comic", opened.bookId)
            assertTrue(opened.locatorJson, opened.locatorJson?.contains("page-3.jpg") == true)
            assertTrue(opened.regionJson, opened.regionJson?.contains("\"x\":0.12") == true)
        }
    }

    @Test fun wordDetailKeepsItsCopyAndFavoriteActions() {
        launch().use {
            tap("词句本")
            reveal("食べる"); tap("食べる")
            waitFor("词条详情"); waitFor("查询上下文")
            tap("复制"); waitFor("词条内容已复制到剪贴板。"); tap("好")
            tap("已收藏"); waitFor("收藏"); tap("收藏"); waitFor("已收藏")
            back()
            // Back keeps the list where it was (食べる in view), as iOS does; the status bar is above it.
            waitFor("食べる")
            scrollToTop()
            waitFor("新词 2")
        }
    }

    @Test fun practicePageListsTheTwoReviewsClozeAndTheReport() {
        launch().use {
            tap("练习")
            waitFor("词语复习"); waitFor("句子与台词复习"); waitFor("原句挖空"); waitFor("阅读成长报告")
            assertNull("the grammar notebook moved to 词句本", find("语法知识库"))
            waitForContaining("到期 1 · 新 2")
            capture("android-practice")

            // 句子与台词复习 with a scope.
            tap("句子与台词复习")
            waitFor("本组 2 张")
            capture("android-review-intro")
            tap("范围：全部"); tap("漫画练习")
            waitFor("本组 1 张")
            tap("范围：漫画练习"); tap("全部", last = true)
            waitFor("本组 2 张")
            tap("开始复习")
            waitFor("毎日、日本語の本を読む。"); waitFor("中日阅读练习")
            tap("显示译文"); waitFor("每天读日语书。")
            capture("android-review-sentence-back")
            tap("认识")
            waitFor("漫画裁图")
            tap("显示译文"); tap("认识")
            waitFor("本组 2 张 · 认识 2 · 模糊 0 · 不认识 0")
            back()

            // 词语复习, then the cloze cards and the report.
            tap("词语复习")
            waitFor("本组 3 张"); waitFor("管理复习")
            // learning-word-review__default: the page before 开始复习 (iOS shoots it right after the practice row's tap).
            capture("android-review-word-default")
            back()
            tap("原句挖空")
            tap("开始练习 · 可编辑"); tap("显示答案与译文"); waitFor("每天读日语书。")
            capture("android-sentence-cloze-answer")
            back(); back()
            tap("阅读成长报告")
            waitFor("记录并显示成长报告"); waitFor("20.0 分钟")
            capture("android-growth")
            back()
            assertNull(find("离线学习包"))
        }
    }

    @Test fun manageWordPauseResumeCancelAndConfirmReset() {
        launch().use { scenario ->
            lateinit var fixture: LearningUiFixtureActivity
            scenario.onActivity { fixture = it }
            fun state() = kotlinx.coroutines.runBlocking { fixture.managedWordState("食べる") }
            fun action(label: String) {
                reveal("食べる")
                repeat(3) {
                    val top = boundsOf(waitFor("食べる")).top
                    val button = findAll(label).firstOrNull { it.isVisibleToUser && boundsOf(it).top >= top }
                    if (button != null) {
                        tapNode(button)
                        return
                    }
                    scrollForward()
                }
                error("Missing $label on the due card")
            }
            tap("练习")
            tap("词语复习")
            waitFor("本组 3 张")
            val before = state()
            assertEquals(1, before.history.size)
            action("暂停")
            waitFor("已暂停")
            scrollToTop()
            waitFor("本组 2 张")
            assertEquals(before.copy(paused = true), state())
            action("恢复")
            scrollToTop()
            waitFor("本组 3 张")
            assertEquals(before, state())
            action("重置进度")
            waitForContaining("会从新词开始")
            capture("android-reset-confirmation")
            tap("取消")
            waitFor("食べる")
            assertEquals(before, state())
            action("重置进度")
            tap("确认重置")
            waitFor("食べる")
            settleScreen()
            assertEquals(before.resetSchedule(), state())
            capture("android-reset-history-kept")
            back()
            waitFor("词语复习")
        }
    }

    @Test fun searchSavedAnswerByBookSentenceExplanationAndTag() {
        launch(answerNote = true).use {
            tap("词句本"); tap("笔记")
            val note = "我的笔记 #focus"
            waitFor(note)
            for ((i, term) in listOf("日本語の本", "中日阅读练习", "阅读动词", "#focus").withIndex()) {
                setInput(term + "xyz")
                waitFor("没有匹配的笔记。")
                setInput(term)
                waitFor(note)
                capture("saved-note-match-$i")
            }
            setInput("options")
            waitFor("没有匹配的笔记。")
            setInput("")
            waitFor(note)
        }
    }

    @Test fun editingClozeKeepsTheUpdatedQuestion() {
        launch().use {
            tap("练习"); tap("原句挖空"); tap("开始练习 · 可编辑")
            tap("编辑练习卡")
            setInput("xyz")
            tap("保存并练习")
            waitFor("请指定原句中存在的内容，并填写题面。")
            setInput("日本語")
            waitGone("请指定原句中存在的内容，并填写题面。")
            tap("保存并练习")
            tap("显示答案与译文")
            waitFor("答案：日本語")
            capture("cloze-edited")
            back(); tap("开始练习 · 可编辑"); tap("编辑练习卡")
            waitFor("日本語")
            capture("cloze-persisted")
        }
    }

    @Test fun organizationWithoutAILeavesTheNotebookIntact() {
        // The AI 整理 row is there only while there are read sentences to organise.
        launch(locations = true).use { scenario ->
            lateinit var fixture: LearningUiFixtureActivity
            scenario.onActivity { fixture = it }
            val before = kotlinx.coroutines.runBlocking { fixture.manualLearningTaskIds() }
            reveal("AI 整理")
            tap("AI 整理")
            // No AI yet: the AI 大模型 panel opens over the page, and closing it lands on 今天 again.
            waitFor("添加供应商")
            capture("organize-unconfigured")
            back()
            tap("词句本"); waitFor("新词 2")
            tap("今天"); waitFor("开始复习 · 5")
            assertEquals(before, kotlinx.coroutines.runBlocking { fixture.manualLearningTaskIds() })
        }
    }

    @Test fun choosingEachMatchingCacheOriginRoutesToThatExactBook() {
        launch(locations = true).use {
            tap("练习")
            val start = "从翻译缓存出题"
            reveal(start); tap(start)
            waitFor("练习 1 / 1")
            tapNode(waitForContaining("看").let { find("看答案") ?: find("看译文") ?: it })
            for ((index, title) in listOf("漫画练习", "中日阅读练习").withIndex()) {
                waitFor("选择出处"); tap("选择出处")
                val choice = waitForContaining(" · $title")
                capture("cache-locations-$index")
                tapNode(choice)
                val target = waitForOpened(index + 1)
                assertEquals(if (index == 0) "ui-comic" else "ui-book", target.bookId)
                assertTrue(target.locatorJson?.contains(if (index == 0) "page-3.jpg" else "fixture-chapter.xhtml") == true)
                waitFor("选择出处")
            }
        }
    }

    @Test fun longNotebookOriginalExpandsAndCollapses() {
        launch(locations = true).use {
            tap("词句本"); tap("句子与台词")
            waitFor("展开原文")
            fun height(): Int {
                val rect = android.graphics.Rect()
                waitForContaining("やっと海が見えた。").getBoundsInScreen(rect)
                return rect.height()
            }
            val before = height()
            capture("long-before")
            tap("展开原文")
            waitFor("收起原文")
            capture("long-expanded")
            assertTrue(height() > before)
            tap("收起原文")
            waitFor("展开原文")
            capture("long-collapsed")
            assertEquals(before, height())
        }
    }

    @Test fun saveWordContextAsANewLinkedGrammarNote() {
        launch(locations = true).use {
            tap("词句本")
            reveal("躊躇う"); tap("躊躇う")
            waitFor("词条详情"); waitFor("词典释义 · 中文")
            waitForContaining("犹豫")
            reveal("展开 AI 语境建议"); tap("展开 AI 语境建议")
            reveal("保存到语法知识库"); tap("保存到语法知识库")
            waitFor("保存语法")
            capture("grammar-create")
            tap("保存")
            waitFor("词条详情")
            back(); waitFor("语法"); tap("语法")
            reveal("決断を躊躇う。")
            waitFor("动词原形在这里表示犹豫。")
            waitForContaining("中日阅读练习")
            capture("grammar-created")
        }
    }

    @Test fun grammarSourceReturnsToTheSameNote() {
        launch().use {
            tap("词句本"); tap("语法")
            waitFor("〜ながら：同时进行的动作")
            tap("回到原书原句")
            val source = waitForOpened(1)
            assertEquals("ui-book", source.bookId)
            assertTrue(source.locatorJson?.contains("fixture-chapter.xhtml") == true)
            waitFor("音楽を聞きながら、本を読む。")
            tap("词语"); waitFor("新词 2")
            tap("语法"); waitFor("〜ながら：同时进行的动作")
            capture("grammar-returned")
        }
    }

    @Test fun grammarNotebookEditsAndDeletes() {
        launch().use {
            tap("词句本"); tap("语法")
            waitFor("〜ながら：同时进行的动作"); capture("android-grammar")
            tap("编辑")
            waitFor("日语"); waitFor("音楽を聞きながら、本を読む。")
            tap("日语"); waitFor("英语"); back(); waitFor("保存语法")
            capture("android-grammar-editor")
            tap("取消"); tap("删除"); waitFor("删除这条语法收藏？"); tap("取消")
            val title = "〜ながら：同时进行的动作"
            waitFor(title)
            tap("编辑")
            var tags: AccessibilityNodeInfo? = waitFor("同时进行，接续")
            while (tags != null && !tags.isEditable) tags = tags.parent
            val args = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "tagxyz")
            }
            check(tags?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true)
            waitFor("tagxyz")
            tap("保存")
            waitFor(title)
            waitForContaining("tagxyz")
            setInput("tagxyzq")
            waitFor("没有找到匹配的语法。")
            setInput("tagxyz")
            waitFor(title)
            capture("android-grammar-tag")
            tap("删除")
            waitFor("删除这条语法收藏？")
            tap("删除", last = true)
            waitGone("删除这条语法收藏？")
            waitGone(title)
            // Deleting a result keeps the active search, as on iOS.
            waitFor("tagxyz")
            waitFor("没有找到匹配的语法。")
            capture("android-grammar-deleted")
            setInput("")
            waitGone("tagxyz")
            waitFor("还没有语法点或收藏。")
            check(find(title) == null)
            capture("android-grammar-empty")
        }
    }

    @Test fun savingSheetResistsBackPullAndScrim() {
        val target = Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("sheetProbe", "saving")
        ActivityScenario.launch<LearningUiFixtureActivity>(target).use {
            fun editor(): android.graphics.Rect {
                waitFor("正在处理副本…")
                return android.graphics.Rect().also(waitFor("编辑页面")::getBoundsInScreen)
            }
            val before = editor()
            back()
            settleScreen()
            check(editor() == before)
            val screen = android.graphics.Rect().also(checkNotNull(instrumentation.uiAutomation.rootInActiveWindow)::getBoundsInScreen)
            drag(before.exactCenterX(), before.exactCenterY(), before.exactCenterX(), screen.bottom * 0.91f)
            check(editor() == before)
            val top = (before.top - instrumentation.targetContext.resources.displayMetrics.density * 18).coerceAtLeast(1f)
            drag(screen.exactCenterX(), top, screen.exactCenterX(), top)
            check(editor() == before)
            capture("u5-editor-saving")
        }
    }

    @Test fun folderBrowserKeepsTheImportSheetUnderIt() {
        val target = Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("sheetProbe", "folder")
        ActivityScenario.launch<LearningUiFixtureActivity>(target).use { scenario ->
            fun showBrowser() {
                waitFor("选择文档的传输方式")
                reveal("浏览文件夹")
                tap("浏览文件夹")
                waitFor("忘记授权")
            }
            showBrowser()
            tap("取消")
            showBrowser()
            try {
                scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                settleScreen()
                waitFor("忘记授权")
                capture("u5-import-landscape")
                back()
                waitFor("选择文档的传输方式")
            } finally {
                scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                settleScreen()
            }
            waitFor("选择文档的传输方式")
        }
    }

    @Test fun libraryListsTheFixtureBooksAndEditsOne() {
        launch().use {
            tap("书架"); tap("全部小说"); waitFor("返回书架")
            reveal("中日阅读练习"); capture("android-library-populated")
            reveal("中日阅读练习的更多操作"); tap("中日阅读练习的更多操作"); tap("编辑书籍信息"); waitFor("管理书籍"); waitFor("更换封面"); capture("android-book-editor")
            tap("更换封面"); waitForFolderPicker(); capture("android-cover-picker"); back()
            waitFor("管理书籍"); check(find("撤销新封面") == null); waitFor("中日阅读练习")
            tap("取消")
        }
    }

    /**
     * R6 key pages, shots only (named by the audit checklist, `<page>__<state>__android`): 批量整理 with nothing
     * picked and with one book picked, from the fixture shelf.
     */
    @Test fun keyPageBatchOrganizeSheet() {
        launch().use {
            tap("书架"); waitFor("全部小说")
            tap("全部漫画"); waitFor("返回书架"); tap("返回书架")
            tap("全部小说"); waitFor("返回书架"); tap("返回书架")
            tap("书架更多操作"); waitFor("批量整理小说"); tap("批量整理小说")
            waitFor("已选择 0 本")
            capture("library-batch-organize__s01__android")
            tap("中日阅读练习"); waitFor("已选择 1 本")
            capture("library-batch-organize__s02__android")
        }
    }

    /** R6 key pages: 一键出题's range page (practice › 一键出题); the fixture has no AI, so the no-AI footnote shows as well. */
    @Test fun keyPageOneTapQuizRangePage() {
        launch().use { scenario ->
            fun taskIds(): Set<String> {
                lateinit var fixture: LearningUiFixtureActivity
                scenario.onActivity { fixture = it }
                return kotlinx.coroutines.runBlocking { fixture.manualLearningTaskIds() }
            }
            tap("练习"); waitFor("词语复习"); tap("AI 出题")
            waitFor("来源")
            capture("learning-practice-ai__s01__android")
            val originalTasks = taskIds()
            waitFor("哪本书：所有书籍（不限书）")
            fun choose(name: String, before: String, after: String) {
                tap("$name：$before")
                tap(after)
                waitFor("$name：$after")
            }
            choose("来源", "收藏", "翻译缓存")
            choose("来源", "翻译缓存", "收藏")
            choose("哪本书", "所有书籍（不限书）", "漫画练习")
            choose("哪本书", "漫画练习", "所有书籍（不限书）")
            choose("时间", "不限时间", "近七天")
            choose("时间", "近七天", "不限时间")
            choose("语言", "不限语言", "日语")
            choose("题型", "不限题型", "词义或句意")
            for (label in listOf("句子", "N5", "到期")) {
                reveal(label)
                tap(label)
                assertTrue(isOn(waitFor(label)))
            }
            reveal("20 题")
            tap("20 题")
            assertTrue(isOn(waitFor("20 题")))
            capture("learning-scope-selected")
            reveal("清空筛选")
            tap("清空筛选")
            assertFalse(isOn(waitFor("到期")))
            assertTrue(isOn(waitFor("20 题")))
            revealAbove("题型：不限题型")
            waitFor("语言：不限语言")
            revealAbove("来源：收藏")
            waitFor("哪本书：所有书籍（不限书）")
            // The label carries the number of rows, which depends on the fixture.
            settleScreen()
            repeat(12) {
                if (findAll("查看将发送的材料（", partial = true).none { it.isVisibleToUser }) scrollForward()
            }
            val materials = waitForContaining("查看将发送的材料（").text.toString()
            tap(materials)
            waitFor("收起材料")
            capture("learning-scope-sources")
            tap("收起材料")
            waitFor(materials)
            reveal("配置 AI")
            // The help text is a separate line below the button and may still be below the fold.
            reveal("也可以回到练习页，选择免费的本机练习。")
            waitForContaining("免费的本机练习")
            capture("learning-practice-ai__s03__android")
            assertEquals("Preview and filters never enqueue a request", originalTasks, taskIds())
            back()
            waitFor("词语复习")
            assertEquals("Backing out of setup is local", originalTasks, taskIds())
            capture("quiz-setup-cancelled")
        }
    }

    /** R6 key pages: 学习与 AI (under 翻译与 AI) and the translation cache's 存储 group (under 备份与恢复). */
    @Test fun keyPageLearningAiAndTranslationCacheSettings() {
        setSystemFontScale(false)
        val intent = Intent(instrumentation.targetContext, com.jerreader.android.MainActivity::class.java)
        ActivityScenario.launch<com.jerreader.android.MainActivity>(intent).use {
            waitFor("书架")
            tap("设置"); waitFor("默认阅读排版")
            tap("翻译与 AI"); waitFor("翻译服务")
            reveal("学习与 AI"); tap("学习与 AI"); waitFor("主动度")
            capture("settings-learning-ai__default__android")
            // R6 甲: the consent switch sits in 后台任务 with 仅 Wi-Fi 时自动做 and 暂停后台任务, as on iOS.
            fun flip(label: String) {
                reveal(label)
                tap(label, last = true)
            }
            val current = LearningAISettingsStore(instrumentation.targetContext)
            val before = current.current()
            // The label is a child of the toggleable node on some Android versions.
            // Wait for both the saved preference and the control to reflect the new value.
            fun checkHistory(enabled: Boolean) {
                val end = SystemClock.uptimeMillis() + 6_000
                do {
                    val stored = LearningAISettingsStore(instrumentation.targetContext).current()
                    var n = find("译后自动用 AI 出题", last = true)
                    while (n != null && !n.isCheckable && !n.isClickable && n.isEnabled) n = n.parent
                    if (stored.savesHistory == enabled && n?.isEnabled == enabled && (enabled || !stored.autoQuiz)) return
                    SystemClock.sleep(180)
                } while (SystemClock.uptimeMillis() < end)
                capture("settings-history-state-failure")
                fail("Expected history=$enabled and corresponding switch state, saved=" +
                    LearningAISettingsStore(instrumentation.targetContext).current().savesHistory)
            }
            if (!before.savesHistory) flip("保存已译句历史")
            flip("保存已译句历史")
            checkHistory(false)
            flip("保存已译句历史")
            checkHistory(true)
            flip("译后自动用 AI 出题")
            waitFor("先不用")
            capture("settings-learning-ai__consent__android")
            tap("先不用")
            assertTrue(!isOn(waitFor("译后自动用 AI 出题", last = true)))
            assertFalse(LearningAISettingsStore(instrumentation.targetContext).current().autoQuiz)
            reveal("同意发送读过的句子")
            for (label in listOf("仅 Wi-Fi 时自动做", "暂停后台任务")) { flip(label); flip(label) }
            back(); waitFor("翻译服务"); back()
            waitFor("默认阅读排版")
            tap("备份与恢复"); waitFor("备份中心")
            reveal("翻译缓存上限")
            capture("settings-translation-cache__default__android")
        }
    }

    /**
     * 2.10.0 R2 (R1-导入-1, R1-导入-2): the import page stays open when the system picker returns a file that
     * cannot be imported, and says why on the page; changing the format takes the reason away; a good pick
     * closes the page. (The fixture stands in for the view model's answer; the view model's own answers are
     * ImportFileSelectionTest's.) The line under the format buttons is the new one.
     */
    @Test fun importPageStaysOpenAndSaysWhyOnAWrongPick() {
        launch().use {
            tap("书架"); waitFor("全部小说")
            tap("导入电子书"); waitFor("选择文档的传输方式")
            waitFor("选到不支持的文件时会提示，不会导入。")
            check(find("系统文件选择器里，其他格式的文件会变灰、不能选。") == null) { "The old footnote is still there" }
            tap("只选 EPUB 文件")
            // The sheet stays under the picker's return, and the reason is on it.
            waitFor("这不是 EPUB 文件，请重新选择。"); waitFor("选择文档的传输方式")
            capture("android-import-wrong-file")
            tap("只选 PDF 文件"); waitGone("这不是 EPUB 文件，请重新选择。")
            waitGone("选择文档的传输方式")
            check(find("这不是 EPUB 文件，请重新选择。") == null)
        }
    }

    @Test fun emptyLearningPages() {
        launch(empty = true).use {
            waitFor("去书架")
            waitFor("在书或漫画里点译，收藏词或句子就能开始复习。只想练习，也可以用翻译缓存。")
            waitFor("看演示")
            assertNull("no source materials available", find("出题"))
            capture("android-empty-today")
            // The guide also contains “开始复习”. Reject a stand-alone label, a
            // counted title, or an actionable node containing those words.
            assertFalse("an empty page has no review button", findAll("开始复习", partial = true).any { node ->
                sequenceOf(node.text, node.contentDescription).filterNotNull().any { label ->
                    label.toString().lineSequence().any { it.trimStart().startsWith("开始复习") }
                } || generateSequence(node) { it.parent }.take(3).any { it.isClickable }
            })
            tap("词句本"); waitFor("词语还是空的"); capture("android-empty-notebook")
            tap("句子与台词"); waitFor("还没有收藏的句子")
            tap("语法"); waitFor("还没有语法点或收藏。")
            tap("练习"); reveal("词语复习"); capture("android-empty-practice")
            tap("词语复习")
            waitFor("现在没有到期的，也没有新的可学。")
            assertTrue("nothing to begin", isDisabled("开始复习"))
            capture("android-empty-review")
            back()
            tap("今天"); tap("去书架")
            waitFor("把第一本书放进来")
        }
    }

    @Test fun darkLearningPages() { appearancePages(large = false, dark = true, prefix = "android-dark") }
    @Test fun largeDarkLearningPages() {
        appearancePages(large = true, dark = true, prefix = "android-large-dark")
        val context = instrumentation.targetContext
        setSystemFontScale(true)
        ActivityScenario.launch<com.jerreader.android.MainActivity>(Intent(context, com.jerreader.android.MainActivity::class.java)).use {
            tap("设置", last = true)
            waitFor("默认阅读排版")
            capture("u4-large-settings-top")
            reveal("操作指南")
            capture("u4-large-settings-bottom")
            tap("操作指南")
            reveal("学习怎么用")
            capture("u4-large-guide-start")
            reveal("导出词句和笔记")
            capture("u4-large-guide-end")
        }
    }

    /** One screenshot of each learning page and a review card, in the dark theme and at the large system font. */
    private fun appearancePages(large: Boolean, dark: Boolean, prefix: String) {
        launch(large = large, dark = dark).use {
            waitFor("开始复习 · 5"); capture("$prefix-today")
            tap("词句本"); waitFor("新词 2"); capture("$prefix-notebook")
            tap("练习"); reveal("词语复习"); capture("$prefix-practice")
            tap("词句本"); reveal("躊躇う"); tap("躊躇う")
            waitFor("词条详情"); reveal("在 1 本书里见过 3 次"); capture("$prefix-detail")
            back()
            tap("今天"); tap("开始复习 · 5")
            waitFor("食べる"); capture("$prefix-review")
            tap("显示释义"); waitFor("たべる"); capture("$prefix-review-back")
        }
    }

    @Test fun thousandLearningRecordsRemainSearchableAndScrollable() {
        launch(wordCount = 1000).use {
            tap("词句本"); waitFor("导出生词与译文收藏")
            reveal("食べる"); capture("android-vocabulary-large-data")
            tap("食べる"); waitFor("词条详情"); waitFor("已收藏"); waitFor("复制"); back()
            scrollToTop()
            setInput("単語1000"); waitForRecord("単語1000")
            tap("単語1000", last = true); waitFor("词条详情"); back(); waitForRecord("単語1000")
            assertNull("Returning from a detail must preserve the active search", find("食べる"))
            setInput("未收录xyz"); waitFor("没有匹配内容")
            // The list still scrolls through the large set.
            setInput("単語"); waitForRecord("単語2")
            repeat(10) { scrollForward() }
            val numbers = findAll("単語", partial = true).mapNotNull { node ->
                node.text?.toString()?.lineSequence()?.firstOrNull { it.startsWith("単語") }?.removePrefix("単語")?.toIntOrNull()
            }
            assertTrue("Scrolling must reach later records: $numbers", numbers.any { it >= 6 })
            // 今天 counts the group (at most 10 words and 5 sentences) however many words wait.
            tap("今天")
            tapNode(waitForContaining("开始复习 · "))
            waitFor("食べる"); tap("显示释义"); tap("认识")
            waitForContaining("本组已完成 1 / ")
            capture("android-review-large-data")
        }
    }

    private fun waitForRecord(text: String) {
        val end = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < end) {
            var node = find(text, last = true)
            var isInput = false
            val exists = node != null
            while (node != null) { if (node.isEditable) isInput = true; node = node.parent }
            if (exists && !isInput) return
            SystemClock.sleep(200)
        }
        error("Search result row missing: $text")
    }
}
