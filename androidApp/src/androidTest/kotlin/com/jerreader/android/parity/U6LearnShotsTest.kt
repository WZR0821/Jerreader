package com.jerreader.android.parity

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import com.jerreader.android.ui.learningListStateKey
import com.jerreader.android.ui.interfaceDensity
import com.jerreader.android.ui.learningSourceOpener
import com.jerreader.android.data.PersonalCardNote
import com.jerreader.android.data.LearningLink
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import com.jerreader.android.AppGraph
import com.jerreader.android.learning.LearningUiFixtureActivity
import com.jerreader.android.test.AccessibilityDriver
import com.jerreader.android.translation.AIDailyUsageSource
import com.jerreader.android.translation.CachedTranslationService
import com.jerreader.android.translation.StructuredAIService
import com.jerreader.android.translation.TranslationHttpResponse
import com.jerreader.android.translation.TranslationHttpTransport
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.ContextExplanationRequest
import com.jerreader.shared.translation.ContextExplanationResult
import com.jerreader.shared.translation.ContextExplanationService
import com.jerreader.shared.translation.TranslationProviderMode
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.translation.TranslationService
import org.junit.Test

private const val DEMO_ANSWER = "（演示）这一句里的意思。"
private const val SENTENCE = "雨がやんだら、散歩に行こう。"

/** The AI proxy's two answers, the same strings as iOS's `U6CannedProxy`. */
private class U6Proxy : TranslationService, ContextExplanationService {
    override val identifier = "ai-backend-proxy"

    override suspend fun translate(request: TranslationRequest) = TranslationResult(
        "雨停了就去散步吧。", request.sourceLanguage ?: LanguageCode.JAPANESE, request.targetLanguage, identifier
    )

    override suspend fun explain(request: ContextExplanationRequest) = ContextExplanationResult(
        "「やんだら」是「やむ」的た形加「ら」，表示雨停以后。「散歩に行こう」是提议一起去散步。", identifier
    )
}

/**
 * 3.0.0 U6, the learning and translate area (checklists L, N, Q and T). iOS's twin is U6LearnShotsUITests: the same
 * ids, names and states.
 */
class U6LearnShotsTest : U6ShotsCase() {
    private val nodes by lazy { AccessibilityDriver(instrumentation, "u6-learn") }
    private val providerId get() = seed.json.getJSONObject("provider").getString("id")
    private val fakeKey get() = seed.json.getJSONObject("provider").getString("fakeKey")

    // ----- entrances -------------------------------------------------------------------------------

    /** The learning tab on the seed, then one of its four sections. */
    private fun open(section: String = "今天", configure: suspend AppGraph.() -> Unit = {}) {
        launch(configure = configure)
        tap("学习")
        if (section != "今天") tap(section)
    }

    private fun openNoKey(section: String = "今天") {
        val id = providerId
        open(section) { translationSettings.saveKey("", id) }
    }

    /** The learning tab on an empty store with no AI set up, where 看演示 is offered. */
    private fun openEmpty() {
        // The app keeps the demo flag in its own preferences, not in the test's.
        instrumentation.targetContext.getSharedPreferences("jerreader_learning_demo", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val id = providerId
        launch {
            database.clearAllTables()
            translationSettings.saveKey("", id)
        }
        tap("学习")
    }

    /** The key back and every structured AI call answered here; after 看演示, which wants no AI. */
    private fun offlineAI() {
        graph.translationSettings.saveKey(fakeKey, providerId)
        val body = """{"choices":[{"message":{"role":"assistant","content":"$DEMO_ANSWER"},"finish_reason":"stop"}]}"""
        val transport = TranslationHttpTransport { _, _, _ -> TranslationHttpResponse(200, body) }
        val service = StructuredAIService(
            graph.translationSettings, graph.learningAISettings, AIDailyUsageSource { 0L }, transport = transport
        )
        replace("structuredAI", service)
    }

    private fun offlineProxy() {
        val service = CachedTranslationService(U6Proxy(), graph.translationCache, graph.translationSettings)
        replace("cachedTranslationService", service)
        graph.translationService = service
    }

    private fun replace(field: String, value: Any) {
        AppGraph::class.java.getDeclaredField(field).apply { isAccessible = true }.set(graph, value)
    }

    // ----- helpers ---------------------------------------------------------------------------------

    /** The rest of a long page, one frame a screen (light only). */
    private fun pages(id: String, name: String, most: Int = 4) {
        if (dark) return
        for (page in 2..most) {
            if (!scroll()) return
            shot(id, name, "scroll-$page")
        }
    }

    /** Opens a menu, takes it, closes it. */
    private fun popup(label: String, id: String, name: String, state: String) {
        if (tapStarting(label)) {
            shot(id, name, state)
            back()
        }
    }

    private fun pause(millis: Long = 800) {
        SystemClock.sleep(millis)
        instrumentation.waitForIdleSync()
    }

    private fun waitUntil(seconds: Int, read: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + seconds * 1000L
        while (!read()) {
            if (SystemClock.uptimeMillis() > end) return false
            pause(300)
        }
        return true
    }

    private fun containing(part: String): AccessibilityNodeInfo? = nodes.findNode {
        it.isVisibleToUser && (it.text?.contains(part) == true || it.contentDescription?.contains(part) == true)
    }

    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var item: AccessibilityNodeInfo? = node
        while (item != null && !item.isClickable) item = item.parent
        return item
    }

    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

    /** The lowest control saying [label] under the page's own top: the section bar has a 翻译 too. */
    private fun tapInPage(label: String): Boolean {
        val top = instrumentation.targetContext.resources.displayMetrics.heightPixels / 4
        val node = reveal(label) {
            var found: AccessibilityNodeInfo? = null
            nodes.findNode { node ->
                val same = node.text?.toString() == label || node.contentDescription?.toString() == label
                if (same && node.isVisibleToUser && bounds(node).top > top) found = node
                false
            }
            found
        }?.let(::clickable) ?: return false
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        pause()
        return true
    }

    private fun longPress(label: String) {
        val node = find(label)?.let(::clickable)
        if (node == null || !node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) miss(label, "no long press")
        pause()
    }

    /** One horizontal drag across the row saying [label]; [by] is a share of the screen's width. */
    private fun swipe(label: String, by: Float) {
        val node = reveal(label) ?: return
        swipeAt(bounds(node).exactCenterY(), by)
    }

    private fun swipeAt(y: Float, by: Float) {
        val width = instrumentation.targetContext.resources.displayMetrics.widthPixels.toFloat()
        val from = width / 2f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, from)
        repeat(10) { step ->
            SystemClock.sleep(30)
            send(MotionEvent.ACTION_MOVE, from + width * by * (step + 1) / 10f)
        }
        SystemClock.sleep(200)
        send(MotionEvent.ACTION_UP, from + width * by)
        pause()
    }

    /** Puts [words] in the page's text field, the keyboard up. */
    private fun enter(words: String): Boolean {
        val node = reveal("text field") { nodes.findNode { it.isEditable && it.isVisibleToUser } } ?: return false
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        pause(600)
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, words)
        }
        val field = nodes.findNode { it.isEditable && it.isFocused } ?: node
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
            miss("text field", "could not type")
            return false
        }
        pause()
        return true
    }

    /** Back until [label] shows: the first press may only close the keyboard. */
    private fun backTo(label: String) {
        repeat(4) {
            if (find(label) != null) return
            back()
        }
        if (find(label) == null) miss(label, "could not get back")
    }

    // ----- 今天 and 练习 (L) -----------------------------------------------------------------------

    @Test
    fun todayPage() = eachAppearance {
        open()
        waitFor("自己选")
        shot("L08", "today")
        pages("L08", "today")
        open("练习")
        waitFor("AI 出题")
        shot("L09", "practice")
        pages("L09", "practice")
    }

    @Test
    fun todayDialogs() = eachAppearance {
        openNoKey()
        if (tap("AI 整理")) {
            pause()
            shot("L04", "today-no-ai")
        }
        open()
        if (tap("AI 整理") && waitFor("确认发送")) shot("L05", "organize-confirm")
    }

    @Test
    fun emptyStates() = eachAppearance {
        openEmpty()
        waitFor("学习怎么用")
        shot("L01", "today-empty")
        pages("L01", "today-empty")
        tap("词句本")
        shot("N00", "notebook", "words-empty", darkToo = true)
        if (!dark) {
            listOf("句子与台词" to "sentences-empty", "语法" to "grammar-empty", "笔记" to "notes-empty")
                .forEach { (title, state) -> if (tap(title)) shot("N00", "notebook", state) }
            tap("练习")
            shot("L09", "practice", "empty")
            listOf(
                Triple("练习记录", "Q08", "quiz-history"), Triple("原句挖空", "L15", "sentence-practice"),
                Triple("AI 出题", "Q01", "quiz-setup"), Triple("词语复习", "Q10", "review-word")
            ).forEach { (tool, id, name) ->
                if (tap(tool)) {
                    pause()
                    shot(id, name, "empty")
                    backTo("阅读成长报告")
                }
            }
            if (tap("阅读成长报告")) {
                pause()
                shot("L16", "reading-growth", "empty")
            }
        }
    }

    @Test
    fun demoSuggestions() = eachAppearance {
        openEmpty()
        if (!tap("看演示")) return@eachAppearance
        waitFor("查看")
        shot("L08", "today", "demo", darkToo = true)
        if (tap("清除演示") && waitFor("确认清除")) {
            shot("L02", "clear-demo-confirm")
            cancel()
        }
        openEmpty()
        tap("看演示")
        if (!tap("查看")) return@eachAppearance
        waitFor("全部忽略")
        shot("L06", "suggestions")
        if (!dark) {
            if (tap("散歩")) {
                shot("L06", "suggestions", "row-expanded")
                tap("散歩")
            }
            // The shifted title leaves the viewport. Reuse the measured row
            // centre for the return drag and check the action before capture.
            val rowY = bounds(reveal("散歩") ?: return@eachAppearance).exactCenterY()
            swipeAt(rowY, -0.32f)
            if (waitFor("忽略")) shot("L06", "suggestions", "swipe-left")
            swipeAt(rowY, 0.22f)
            if (find("收藏这个词") == null) swipeAt(rowY, 0.32f)
            if (waitFor("收藏这个词")) shot("L06", "suggestions", "swipe-right")
            swipeAt(rowY, -0.22f)
        }
        if (tap("收藏词并存入语法库")) {
            waitFor("没有等你确认的内容了。")
            if (!dark) shot("L06", "suggestions", "empty")
        }
        backTo("词句本")
        tap("词句本")
        if (tap("语法")) {
            pause()
            shot("N00", "notebook", "grammar-library", darkToo = true)
            if (tap("这些我都认识") && waitFor("都认识，移出语法点库")) {
                shot("L07", "grammar-all-known")
                back()
            }
        }
    }

    @Test
    fun recentPracticePanelAndGrowth() = eachAppearance {
        open("练习")
        waitFor("AI 出题")
        if (!dark) popup("按书练", "L11", "practice-by-book", "menu")
        if (tap("已译句")) {
            pause()
            shot("L11", "practice-by-book")
            backTo("AI 出题")
        }
        if (tap("使用说明")) {
            pause()
            shot("L10", "practice-help")
            pages("L10", "practice-help", 3)
            backTo("学习")
        }
        open("练习")
        if (tap("阅读成长报告")) {
            pause()
            shot("L16", "reading-growth")
            pages("L16", "reading-growth")
        }
    }

    /** Just the short board and the anchored action on the next exercise. */
    @Test
    fun weeksNative() = ratingAndWeeks("native", night = false)

    @Test
    fun weeksNativeDark() = ratingAndWeeks("native", night = true)

    @Test
    fun weeksOcean() = ratingAndWeeks("ocean", night = false)

    @Test
    fun weeksOceanDark() = ratingAndWeeks("ocean", night = true)

    @Test
    fun weeksAmber() = ratingAndWeeks("amber", night = false)

    @Test
    fun weeksAmberDark() = ratingAndWeeks("amber", night = true)

    @Test
    fun weeksWisteria() = ratingAndWeeks("wisteria", night = false)

    @Test
    fun weeksWisteriaDark() = ratingAndWeeks("wisteria", night = true)

    @Test
    fun weeksGraphite() = ratingAndWeeks("graphite", night = false)

    @Test
    fun weeksGraphiteDark() = ratingAndWeeks("graphite", night = true)

    // Only the pending appearances. Keep the same checks and real animation
    // time as the individual probes without launching a runner for every card.
    @Test
    fun remainingDarkWeeks() {
        for (theme in listOf("native", "ocean")) ratingAndWeeks(theme, night = true)
    }

    @Test
    fun remainingAmberWeeks() {
        ratingAndWeeks("amber", night = false)
        ratingAndWeeks("amber", night = true)
    }

    @Test
    fun remainingGraphiteWeeks() {
        ratingAndWeeks("graphite", night = false)
        ratingAndWeeks("graphite", night = true)
    }

    private fun ratingAndWeeks(theme: String, night: Boolean) = eachAppearance(night) {
        val choice = com.jerreader.android.settings.AppThemeChoice.valueOf(theme.uppercase())
        val days = seed.json.getJSONArray("readingDays")
        if ((0 until days.length()).none { days.getJSONObject(it).optInt("daysAgo") == 16 }) {
            days.put(org.json.JSONObject(days.getJSONObject(0).toString()).put("daysAgo", 16))
        }
        open("练习") { appSettings.updateTheme(choice) }
        if (!tap("词语复习")) return@eachAppearance
        // The count is fetched asynchronously. A disabled Compose button can
        // already have a click action in the accessibility tree.
        if (!waitUntil(20) {
                containing("本组 ") != null && find("开始复习")?.let(::clickable)?.isEnabled == true
            }) {
            miss("Q10", "review plan not ready")
            return@eachAppearance
        }
        if (!tap("开始复习") || !waitFor("显示释义")) return@eachAppearance
        if (containing("分钟后") != null) miss("Q10", "schedule visible before reveal")
        if (!tap("显示释义")) return@eachAppearance
        if (!waitUntil(12) { containing("10 分钟后") != null }) miss("Q10", "no FSRS delay after reveal")
        shot("Q10", "review-word", "revealed-$theme", darkToo = true)
        open("练习") { appSettings.updateTheme(choice) }
        if (!tap("阅读成长报告")) return@eachAppearance
        fun week() = nodes.findNode { it.isVisibleToUser && it.contentDescription?.contains(" – ") == true }
        if (!waitUntil(15) { week() != null }) {
            miss("L16", "date strip not visible")
            return@eachAppearance
        }
        pause(1100)
        shot("L16", "reading-growth", "week-$theme", darkToo = true)
        if (theme == "native" && !dark) {
            val original = checkNotNull(week()).contentDescription.toString()
            fun navigate(label: String) {
                val current = checkNotNull(week())
                val command = current.actionList.firstOrNull { it.label?.toString() == label }
                if (command == null || !current.performAction(command.id)) miss("L16", "action unavailable: $label")
                pause(800)
            }
            navigate("上一周")
            if (week()?.contentDescription?.toString() == original) miss("L16", "previous week did not move")
            shot("L16", "reading-growth", "previous-native")
            navigate("下一周")
            if (week()?.contentDescription?.toString() != original) miss("L16", "did not return to this week")
        }
    }

    @Test
    fun practicePanel() = eachAppearance {
        open("练习")
        if (!tap("练最近译句") || !waitFor("看答案")) return@eachAppearance
        shot("L12", "practice")
        if (!dark && tap("提示")) shot("L12", "practice", "hint")
        if (!tap("看答案") || !waitFor("认识")) return@eachAppearance
        shot("L12", "practice", "revealed", darkToo = true)
        if (!tap("认识") || !tap("下一题") || !waitFor("AI 换一道")) return@eachAppearance
        if (enter("読む")) {
            shot("L12", "practice", "keyboard")
            if (tap("AI 换一道") && waitFor("确认换题")) shot("L13", "replace-question-confirm")
        } else miss("L12", "second exercise did not accept input")
    }

    @Test
    fun practiceSession() = eachAppearance {
        open("练习")
        if (!tap("练最近译句")) return@eachAppearance
        pause()
        val seen = mutableSetOf<String>()
        var asked = false
        for (turn in 0 until 6) {
            val field = nodes.findNode { it.isEditable && it.isVisibleToUser } != null
            val kind = if (field) "cloze" else if (find("撤回") != null) "order" else "meaning"
            if (seen.add(kind)) shot("L12", "practice", if (seen.size == 1) "default" else kind)
            if (!dark && find("提示") != null && seen.add("hint") && tap("提示")) shot("L12", "practice", "hint")
            if (!asked && field && find("AI 换一道") != null && enter("読む")) {
                shot("L12", "practice", "keyboard")
                if (tap("AI 换一道") && waitFor("确认换题")) {
                    shot("L13", "replace-question-confirm")
                    back()
                    asked = true
                }
            }
            val answer = reveal("看答案") { find("看答案") ?: find("看译文") }?.let(::clickable) ?: break
            answer.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            pause()
            if (seen.add("revealed")) shot("L12", "practice", "revealed", darkToo = true)
            if (!tap("认识")) break
            val next = reveal("下一题") { find("下一题") ?: find("看结果") } ?: break
            if (find("下一题") != null) {
                tap("下一题")
                continue
            }
            clickable(next)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            pause()
            if (waitFor("返回")) shot("L14", "practice-result")
            break
        }
        if (!asked) miss("L13", "no cloze question with AI 换一道")
    }

    @Test
    fun sentencePractice() = eachAppearance {
        open("练习")
        if (!tap("原句挖空")) return@eachAppearance
        pause()
        shot("L15", "sentence-practice")
        if (tapStarting("开始练习")) {
            shot("L15", "sentence-practice", "test", darkToo = true)
            if (!dark) {
                if (tap("显示答案与译文")) shot("L15", "sentence-practice", "answer")
                if (tap("编辑练习卡")) shot("L15", "sentence-practice", "editor")
            }
            backTo("制作练习卡")
        }
        if (!dark && tap("制作练习卡")) shot("L15", "sentence-practice", "new-card")
    }

    // ----- 词句本 (N) ------------------------------------------------------------------------------

    @Test fun learningDockGeometry() = dockGeometry(false)

    // The managed large-font selector makes the safe runner set 1.5 before launch.
    @Test fun largeDarkLearningPages() = dockGeometry(true)

    @Test fun grammarKeyboardActions() = grammarKeyboard(false)

    // This selector uses the runner's existing 1.5 system font preset.
    @Test fun contextualLargeFont() = grammarKeyboard(true)

    private fun grammarKeyboard(large: Boolean) = eachAppearance(large) {
        val scale = instrumentation.targetContext.resources.configuration.fontScale
        check(kotlin.math.abs(scale - if (large) 1.5f else 1f) < .02f)
        val previous = learningSourceOpener
        try {
            for (keyboard in listOf(true, false)) {
                val mode = if (keyboard) "ime" else "closed"
                for ((i, action) in listOf("回到原书原句", "编辑", "删除").withIndex()) {
                    // Start each tap from the same focused search, independent of
                    // whether showing a sheet or a confirmation dismissed the IME.
                    var book = ""
                    var location = ""
                    open("词句本") {
                        val dao = database.learningDao()
                        val source = dao.allGrammarNotes().first { it.bookId != null && it.locatorJson != null }
                        book = checkNotNull(source.bookId)
                        location = checkNotNull(source.locatorJson)
                        repeat(16) { n ->
                            dao.upsertGrammarNote(source.copy(id = "audit-grammar-$n", title = "检验语法 $n",
                                sentence = "雨が降ったら。", explanation = "条件表达", tags = "练习",
                                locatorJson = if (n == 15) location else null, updatedAt = 1000L - n))
                        }
                    }
                    check(tap("语法") && enter("检验语法"))
                    check(waitUntil(6) { imeBottom() > 0 && nodes.findNode { it.isEditable && it.isFocused } != null })
                    if (!keyboard) {
                        back()
                        check(waitUntil(6) { imeBottom() == 0 })
                    }
                    val label = "grammar-$mode-$i"
                    val card = measureList(label, keyboard)
                    var button: Rect? = null
                    nodes.findNode { node ->
                        if (node.isVisibleToUser && (node.text?.toString() == action || node.contentDescription?.toString() == action)) {
                            clickable(node)?.takeIf { it.isEnabled }?.let {
                                val rect = bounds(it)
                                if (rect.top >= card.first - 1 && rect.bottom <= card.second + 1 && !rect.isEmpty) button = rect
                            }
                        }
                        false
                    }
                    val rect = checkNotNull(button) { "$label missing $action in $card" }
                    val screen = instrumentation.targetContext.resources.displayMetrics
                    check(rect.top >= 0 && rect.bottom <= screen.heightPixels - imeBottom() &&
                        rect.left >= 0 && rect.right <= screen.widthPixels)
                    check((imeBottom() > 0) == keyboard)
                    val opened = java.util.concurrent.atomic.AtomicBoolean(false)
                    learningSourceOpener = { _, _, id, locator, _ ->
                        opened.set(id == book && locator == location)
                        true
                    }
                    val down = SystemClock.uptimeMillis()
                    for (type in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), type,
                            rect.exactCenterX(), rect.exactCenterY(), 0)
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
                    }
                    when (action) {
                        "回到原书原句" -> check(waitUntil(5) { opened.get() })
                        "编辑" -> check(waitFor("保存语法") && containing("检验语法 15") != null)
                        "删除" -> check(waitFor("删除这条语法收藏？"))
                    }
                    if (i != 0) {
                        shot("N", "grammar-action", "$mode-$i", darkToo = true)
                        check(tap("取消"))
                    }
                    instrumentation.sendStatus(2, Bundle().apply {
                        putString("grammarAction", "$label font=$scale card=$card action=$action bounds=$rect tapped=true")
                    })
                }
            }
        } finally {
            learningSourceOpener = previous
        }
    }

    private fun dockGeometry(large: Boolean) = eachAppearance(large) {
        val scale = instrumentation.targetContext.resources.configuration.fontScale
        check((scale > 1.3f) == large) { "fontScale=$scale" }
        // More than a screen of real rows, including local-only notes.
        for (name in listOf("words", "sentences")) {
            val rows = seed.json.getJSONArray(name)
            val first = (0 until rows.length()).map(rows::getJSONObject).first {
                if (name == "words") it.getBoolean("favorite") else !it.getBoolean("comic")
            }
            repeat(14) { index ->
                val row = org.json.JSONObject(first.toString())
                if (name == "words") row.put("surface", "本地词条$index").put("meaning", "例句和释义。".repeat(80))
                else row.put("key", "test-$index").put("source", "テスト $index")
                rows.put(row)
            }
        }
        for ((kind, tab) in listOf("words" to "词语", "lines" to "句子与台词", "notes" to "笔记")) {
            open("词句本") {
                repeat(14) { i ->
                    val memo = PersonalCardNote(true, "ja|本地词条$i", "本地词条$i", "测试书", "练习记录 $i")
                    database.sessionDao().save(LearningLink(memo.key, memo.json().toString()))
                }
            }
            if (kind != "words") check(tap(tab))
            pause()
            val field = checkNotNull(reveal("搜索框") { nodes.findNode { it.isEditable && it.isVisibleToUser } })
            check(field.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            check(waitUntil(6) { imeBottom() > 0 }) { "$kind: no keyboard" }
            measureList("$kind-ime", keyboard = true)
            back()
            check(waitUntil(6) { imeBottom() == 0 })
            measureList("$kind-closed", keyboard = false)
        }
        // Make the first review long even when a pre-existing due word precedes the new entries.
        seed.rows("words").forEach { it.put("meaning", "例句和释义。".repeat(80)) }
        open("练习")
        check(tap("词语复习"))
        check(waitUntil(15) { find("开始复习")?.let(::clickable)?.isEnabled == true })
        check(tap("开始复习"))
        repeat(10) { n ->
            if (containing("· 认识") == null) {
                check(waitFor("显示释义") && tap("显示释义"))
                check(waitFor("认识"))
                if (n == 0) measureList("review", keyboard = false)
                check(tap("认识"))
                pause()
            }
        }
        check(waitUntil(10) { containing("· 认识") != null || find("今天的做完了") != null })
        measureList("finished", keyboard = false)
    }

    private fun imeBottom(): Int {
        var bottom = 0
        checkNotNull(scenario).onActivity {
            bottom = it.window.decorView.rootWindowInsets.getInsets(android.view.WindowInsets.Type.ime()).bottom
        }
        return bottom
    }

    private fun scrollLongReviewToEnd(list: SemanticsNode) {
        fun body(parent: SemanticsNode): SemanticsNode? {
            for (item in parent.children) {
                if (item.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) != null)
                    return item
                body(item)?.let { return it }
            }
            return null
        }
        var actual = -1f
        var max = 0f
        val page = checkNotNull(scenario)
        page.onActivity {
            val content = checkNotNull(body(list)) { "No scrollable review face" }
            val axis = checkNotNull(content.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
            check(axis.maxValue() > 0f)
            val scroll = checkNotNull(content.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.ScrollBy)?.action)
            check(scroll(0f, axis.maxValue()))
        }
        check(waitUntil(6) {
            page.onActivity {
                val axis = checkNotNull(body(list)?.config?.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
                actual = axis.value()
                max = axis.maxValue()
            }
            max > 0f && actual >= max - 1
        }) { "Inner review at $actual of $max" }
        instrumentation.sendStatus(2, Bundle().apply { putString("jerreaderReviewScroll", "$actual/$max") })
    }

    private fun measureList(label: String, keyboard: Boolean): Pair<Float, Float> {
        var node: SemanticsNode? = null
        fun visit(item: SemanticsNode) {
            if (item.config.getOrNull(learningListStateKey) != null && !item.boundsInWindow.isEmpty) node = item
            else for (child in item.children) visit(child)
        }
        fun find(view: View) {
            if (view is RootForTest) visit(view.semanticsOwner.unmergedRootSemanticsNode)
            else if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))
        }
        checkNotNull(scenario).onActivity { find(it.window.decorView) }
        val target = checkNotNull(node) { "No visible list for $label" }
        val list = checkNotNull(target.config.getOrNull(learningListStateKey))
        kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                list.scrollToItem(list.layoutInfo.totalItemsCount - 1)
            }
        }
        pause()
        if (label == "review") scrollLongReviewToEnd(target)
        val ime = imeBottom()
        check((ime > 0) == keyboard) { "$label ime=$ime" }
        var result = ""
        var lastBounds = 0f to 0f
        checkNotNull(scenario).onActivity { activity ->
            val layout = list.layoutInfo
            val last = layout.visibleItemsInfo.last()
            check(last.index == layout.totalItemsCount - 1 && !list.canScrollForward)
            val screen = activity.window.decorView.height
            val density = activity.interfaceDensity
            val bottom = target.boundsInWindow.top + last.offset + last.size - layout.viewportStartOffset
            lastBounds = bottom - last.size to bottom
            if (label.startsWith("grammar-")) {
                check(last.key == "audit-grammar-15" && list.canScrollBackward)
            }
            val gap = (screen - bottom - ime) / density
            val endInset = layout.afterContentPadding / density
            val navigation = activity.window.decorView.rootWindowInsets
                .getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            // HomeNavigation is 62 high plus at least 21 below it. A three-button
            // system navigation bar can be taller; DockPage adds 25 above, once.
            val expected = if (keyboard) 0f else 62f + maxOf(21f, navigation / density) + 25f
            result = "$label screen=$screen ime=$ime nav=$navigation density=$density last=$bottom " +
                "gapDp=$gap padDp=$endInset expected=$expected scroll=${list.canScrollBackward}"
            check(kotlin.math.abs(endInset - expected) <= 1f) { result }
            // A short result card stays top-aligned. Only a scrollable page has a fixed end gap.
            if (list.canScrollBackward) check(kotlin.math.abs(gap - endInset) < 3f) { result }
            else check(gap >= endInset - 2f) { result }
        }
        instrumentation.sendStatus(2, Bundle().apply { putString("jerreaderDock", result) })
        shot("L", "audit-dock", label, darkToo = true)
        return lastBounds
    }

    @Test
    fun notebookMenus() = eachAppearance {
        open("词句本")
        waitFor("食べる")
        popup("筛选：", "N01", "notebook-filter", "default")
        popup("导出生词与译文收藏", "N03", "notebook-export", "default")
        if (tapStarting("筛选：") && tapStarting("这些我都认识（") && waitFor("标为已掌握")) {
            shot("N04", "notebook-know-all")
            back()
        }
        if (tapStarting("筛选：") && tap("最近查过")) {
            shot("N01", "notebook-filter", "filtered", darkToo = true)
            if (tapStarting("筛选：") && tap("清空历史")) {
                shot("N05", "notebook-clear-history")
                back()
            }
        }
        if (!dark && tapStarting("筛选：") && tap("已忽略")) shot("N01", "notebook-filter", "ignored")
    }

    @Test
    fun notebookWords() = eachAppearance {
        open("词句本")
        waitFor("食べる")
        shot("N00", "notebook", "words", darkToo = true)
        pages("N00", "notebook", 2)
        if (!dark) open("词句本")
        if (!dark && tapStarting("已掌握 ")) {
            shot("N00", "notebook", "status-filtered")
            tapStarting("已掌握 ")
        }
        if (reveal("食べる") != null) {
            swipe("食べる", -0.4f)
            shot("N02", "word-row-actions", "swipe-left", darkToo = true)
            if (!dark) {
                open("词句本")
                reveal("食べる")
                longPress("食べる")
                shot("N02", "word-row-actions", "long-press")
                back()
            }
        }
        if (!dark) open("词句本")
        if (!dark && tapStarting("筛选：") && tap("最近查过") && reveal("食べる") != null) {
            swipe("食べる", 0.4f)
            shot("N02", "word-row-actions", "swipe-right")
        }
    }

    @Test
    fun dockEndLearningDetails() {
        open("词句本")
        if (tap("食べる") && waitFor("状态")) dockEnd("N06", "word-detail")
        open("练习")
        if (tap("AI 出题") && waitFor("来源")) dockEnd("Q01", "quiz-setup")
        openEmpty()
        if (tap("看演示") && tap("查看") && waitFor("全部忽略")) dockEnd("L06", "suggestions")
    }

    @Test
    fun wordDetailAndNotes() = eachAppearance {
        open("词句本")
        if (!tap("食べる")) return@eachAppearance
        waitFor("状态")
        shot("N06", "word-detail")
        pages("N06", "word-detail")
        open("词句本")
        tap("食べる")
        popup("状态", "N07", "word-status", "default")
        if (!tap("个人笔记与标签")) return@eachAppearance
        waitFor("保存修改")
        shot("N10", "personal-note")
        if (enter("早饭时想起来的词。#动词")) {
            if (!dark) shot("N10", "personal-note", "keyboard")
            tap("保存修改")
            pause(1500)
        }
        if (find("保存修改") == null) tap("个人笔记与标签")
        if (!dark && tap("删除笔记")) {
            shot("N10", "personal-note", "delete-confirm")
            cancel()
        }
        backTo("笔记")
        if (tap("笔记")) {
            pause()
            shot("N11", "notes")
        }
    }

    @Test
    fun notebookSentencesAndGrammar() = eachAppearance {
        open("词句本")
        if (tap("句子与台词")) {
            pause()
            shot("N00", "notebook", "sentences", darkToo = true)
            if (!dark && scroll()) shot("N00", "notebook", "sentences-scroll-2")
            if (!dark) {
                open("词句本")
                tap("句子与台词")
                popup("来源：", "N01", "notebook-filter", "source-menu")
                val line = "町には昔の面影が残っている。"
                if (reveal(line) != null) {
                    swipe(line, -0.4f)
                    shot("N02", "sentence-row-actions", "swipe-left")
                    open("词句本")
                    tap("句子与台词")
                    reveal(line)
                    longPress(line)
                    shot("N02", "sentence-row-actions", "long-press")
                    back()
                }
            }
        }
        open("词句本")
        if (tap("语法")) {
            pause()
            shot("N00", "notebook", "grammar", darkToo = true)
            if (!dark && scroll()) shot("N00", "notebook", "grammar-scroll-2")
            if (tap("删除") && waitFor("取消")) {
                shot("N09", "delete-grammar-confirm")
                cancel()
            }
            if (!dark && tap("编辑") && waitFor("保存")) shot("N08", "save-grammar", "edit")
        }
    }

    // ----- 出题与答题 (Q) --------------------------------------------------------------------------

    @Test
    fun quizSetupHistoryAndAnswerSheet() = eachAppearance {
        open("练习")
        if (tap("AI 出题")) {
            pause()
            shot("Q01", "quiz-setup")
            pages("Q01", "quiz-setup", 3)
            if (!dark) {
                open("练习")
                tap("AI 出题")
                popup("来源", "Q01", "quiz-setup", "source-menu")
                if (tapStarting("查看将发送的材料")) shot("Q01", "quiz-setup", "preview")
                openNoKey("练习")
                if (tap("AI 出题")) {
                    pause()
                    shot("Q01", "quiz-setup", "no-ai")
                }
            }
        }
        open("练习")
        if (!tap("练习记录")) return@eachAppearance
        pause()
        shot("Q08", "quiz-history")
        if (tapStarting("查看答卷")) {
            shot("Q09", "answer-sheet")
            pages("Q09", "answer-sheet")
        }
    }

    /** The demo's three ready questions, from 开始已备题 to the result. */
    @Test
    fun quizWalk() = eachAppearance {
        openEmpty()
        tap("看演示")
        if (!tap("开始已备题")) return@eachAppearance
        offlineAI()
        waitFor("跑步")
        shot("Q02", "quiz")
        // 1: a wrong choice, 讲一下, 存成笔记, 查看笔记.
        tap("跑步")
        waitFor("答错了")
        if (!dark) shot("Q02", "quiz", "wrong")
        if (tap("讲一下") && waitFor(DEMO_ANSWER)) {
            reveal("存成笔记")
            shot("Q05", "quiz-explain")
            if (tap("存成笔记")) {
                if (!dark) shot("Q05", "quiz-explain", "saved")
                if (tap("查看笔记")) {
                    pause()
                    shot("N12", "answer-note")
                    pages("N12", "answer-note", 3)
                    if (!dark && tap("删除笔记")) {
                        shot("N12", "answer-note", "delete-confirm")
                        cancel()
                    }
                    back()
                }
            }
        }
        tap("下一题")
        // 2: the hint, then the right word.
        if (tap("看提示") && !dark) shot("Q02", "quiz", "hint")
        tap("約束")
        if (!dark) shot("Q02", "quiz", "correct")
        tap("下一题")
        // 3: the order question.
        if (waitFor("雨が降っているにも")) {
            shot("Q03", "quiz-order")
            tap("雨が降っているにも")
            if (!dark) shot("Q03", "quiz-order", "partial")
            tap("かかわらず、")
            tap("試合は続いた")
            if (!dark) shot("Q03", "quiz-order", "filled")
            tap("确定")
            waitFor("题有问题")
            if (!dark) shot("Q03", "quiz-order", "answered")
        }
        if (tap("题有问题") && waitFor("确认移除")) {
            shot("Q04", "remove-question-confirm")
            cancel()
        }
        tap("看结果")
        if (!waitFor("完成")) return@eachAppearance
        shot("Q06", "quiz-result")
        pages("Q06", "quiz-result", 3)
        if (tapStarting("把选中的") && !dark) shot("Q06", "quiz-result", "added")
        if (tap("答错了")) {
            pause()
            shot("Q07", "weak-point-detail")
        }
    }

    // ----- 复习卡 ----------------------------------------------------------------------------------

    /** Grades 认识 until the group is done, taking the first front and back of each card kind. */
    private fun reviewGroup(kind: () -> String) {
        if (waitUntil(5) { find("开始复习") != null }) {
            shot("Q10", "review-${kind()}", "intro")
            tap("开始复习")
        }
        val seen = mutableSetOf<String>()
        fun answerButton() = find("显示释义") ?: find("显示译文")
        fun finished() = containing("· 认识") != null || find("今天的做完了") != null
        for (turn in 0 until 12) {
            pause()
            if (finished()) break
            if (!waitUntil(5) { answerButton() != null }) break
            val name = kind()
            val first = seen.add(name)
            if (first) shot("Q10", "review-$name")
            answerButton()?.let(::clickable)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            pause()
            if (first) shot("Q10", "review-$name", "revealed", darkToo = true)
            if (!tap("认识")) break
        }
        if (waitUntil(8) { finished() }) shot("Q10", "review-finished") else miss("Q10", "review not finished")
    }

    @Test
    fun reviewWords() = eachAppearance {
        open("练习")
        if (!tap("词语复习")) return@eachAppearance
        waitFor("开始复习")
        if (!dark) popup("范围", "Q10", "review-word", "scope-menu")
        reviewGroup { "word" }
        open("练习")
        tap("词语复习")
        if (reveal("重置进度") != null) {
            shot("Q11", "review-manage")
            if (tap("重置进度") && waitFor("确认重置")) {
                shot("Q11", "review-reset-confirm")
                cancel()
            }
        }
    }

    @Test
    fun reviewSentencesAndComic() = eachAppearance {
        open("练习")
        if (!tap("句子与台词复习")) return@eachAppearance
        waitFor("开始复习")
        reviewGroup { if (find("漫画裁图") != null) "comic" else "sentence" }
    }

    @Test
    fun pickedOrder() = eachAppearance {
        open()
        if (!tap("自己选") || !waitFor("可跨筛选勾选。不勾时复习当前筛选的全部卡片。")) return@eachAppearance
        if (!waitUntil(10) { containing("面影") != null && containing("食べる") != null }) {
            miss("Q12", "due rows missing")
            return@eachAppearance
        }
        val rows = listOf("面影", "食べる", "静か", "学校", "The light stayed").mapNotNull { part ->
            containing(part)?.let { bounds(it).centerY() }
        }
        if (rows.size != 5 || !rows.zipWithNext().all { (a, b) -> a < b }) miss("Q12", "Chinese ordering: $rows")
        shot("Q12", "review-picker")
        if (!dark && tapStarting("食べる") && waitFor("开始复习 · 1 张")) shot("Q12", "review-picker", "checked")
    }

    @Test
    fun reviewPicker() = eachAppearance {
        open()
        if (!tap("自己选")) return@eachAppearance
        waitFor("可跨筛选勾选。不勾时复习当前筛选的全部卡片。")
        shot("Q12", "review-picker")
        if (!dark) {
            if (tapStarting("食べる")) shot("Q12", "review-picker", "checked")
            if (tap("语法")) shot("Q12", "review-picker", "grammar")
            if (tap("全部书籍") && tap("春天的河流")) {
                waitFor("这个范围内还没有卡片。")
                shot("Q12", "review-picker", "empty")
            }
        }
    }

    // ----- 翻译 (T) --------------------------------------------------------------------------------

    @Test
    fun grammarEditorActions() = eachAppearance {
        if (!dark) {
            open("词句本")
            if (tap("语法") && tap("编辑") && waitFor("保存")) shot("N08", "save-grammar", "edit")
        }
        openGrammarSheet(includeMenus = false)
    }

    @Test
    fun proxyAndGrammarForm() = eachAppearance {
        openGrammarSheet(includeMenus = false, includeProvider = true)
    }

    private fun openGrammarSheet(includeMenus: Boolean, includeProvider: Boolean = false) {
        open("翻译") {
            translationSettings.updateProviderMode(TranslationProviderMode.BACKEND_PROXY)
            translationSettings.updateBackendEndpoint("https://fixture.invalid/translate")
        }
        offlineProxy()
        tap("句子")
        if (includeMenus || includeProvider) shot("T02", "translate")
        if (includeMenus && !dark) {
            popup("翻译服务：", "T02", "translate", "service-menu")
            popup("原文语言：", "T02", "translate", "source-menu")
            popup("译文语言：", "T02", "translate", "target-menu")
        }
        enter(SENTENCE)
        if (includeMenus && !dark) shot("T02", "translate", "keyboard")
        tapInPage("翻译")
        if (!waitFor("雨停了就去散步吧。") || reveal("AI 结构分析") == null) return
        if (includeMenus) shot("T02", "translate", "result", darkToo = true)
        if (tap("AI 结构分析") && waitFor("语法与结构分析")) {
            reveal("保存到语法知识库")
            if (includeMenus) shot("T02", "translate", "analysis", darkToo = true)
            if (tap("保存到语法知识库") && waitFor("保存语法")) shot("N08", "save-grammar")
        }
    }

    @Test
    fun translateSentence() = eachAppearance { openGrammarSheet(includeMenus = true) }

    @Test
    fun translateWordAndNoAI() = eachAppearance {
        if (!requested("T02", "translate", "word-added") && selectedFrames.isNotEmpty() &&
            !requested("T02", "translate", "word-result") && !requested("T02", "translate", "no-ai")) return@eachAppearance
        open("翻译") { translationSettings.updateProviderMode(TranslationProviderMode.ON_DEVICE) }
        tap("词语")
        shot("T02", "translate", "word", darkToo = true)
        enter("serendipity")
        tapInPage("翻译")
        if (waitFor("加入生词本", 30)) {
            reveal("加入生词本")
            shot("T02", "translate", "word-result", darkToo = true)
            // Scrolling the nested dictionary can move the action above
            // the viewport. Capture the transition while it is still visible.
            if (tap("加入生词本") && waitFor("已加入生词本")) shot("T02", "translate", "word-added", darkToo = true)
            if (requested("T02", "translate", "scroll-2")) pages("T02", "translate", 3)
        }
        if (!requested("T02", "translate", "no-ai")) return@eachAppearance
        val id = providerId
        open("翻译") {
            translationSettings.updateProviderMode(TranslationProviderMode.DIRECT_API)
            translationSettings.saveKey("", id)
        }
        tap("句子")
        enter(SENTENCE)
        tapInPage("翻译")
        pause(2000)
        shot("T02", "translate", "no-ai", darkToo = true)
    }

    @Test
    fun offlineResources() = eachAppearance {
        launch()
        tap("设置")
        waitFor("界面主题")
        tap("翻译与 AI")
        if (!tap("离线资源")) return@eachAppearance
        pause(1500)
        shot("T05", "offline-resources")
        pages("T05", "offline-resources")
    }

    /** The same word and sentence as the iOS reader, using the bundled dictionary. */
    @Test
    fun grammarGuidance() = eachAppearance {
        open("词句本")
        if (tap("语法") && waitFor("编辑") &&
            waitFor("在解析结果中保存已有解释，可在这里编辑标题、语言、解释和标签。")) {
            shot("N00", "notebook", "grammar", darkToo = true)
        }
    }

    @Test
    fun contextualBundledEntry() = lookupEntry(bundled = true)

    @Test
    fun contextualLookup() = lookupEntry(bundled = false)

    @Test
    fun lookupAndAnswerNote() {
        lookupEntry(bundled = true, firstPageOnly = true)
        eachAppearance {
            openEmpty()
            if (!tap("看演示") || !tap("开始已备题")) return@eachAppearance
            offlineAI()
            if (!waitFor("跑步") || !tap("跑步") || !waitFor("答错了")) return@eachAppearance
            if (!tap("讲一下") || !waitFor(DEMO_ANSWER)) return@eachAppearance
            if (reveal("存成笔记") == null || !tap("存成笔记") || !tap("查看笔记")) return@eachAppearance
            if (waitFor("我的笔记")) shot("N12", "answer-note")
        }
    }

    private fun lookupEntry(bundled: Boolean, firstPageOnly: Boolean = false) = eachAppearance {
        if (!requested("T01", "contextual-lookup", "default") &&
            (dark || !requested("T01", "contextual-lookup", "scroll-2"))) return@eachAppearance
        val intent = Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("contextual", true).putExtra("dark", dark)
            .putExtra("bundledEntry", bundled)
            .putExtra("word", "匂い").putExtra("wordContext", "図書館の扉を開けると、紙の匂いがふわりと広がった。")
        ActivityScenario.launch<LearningUiFixtureActivity>(intent).use {
            if (waitUntil(75) { containing("匂い") != null && containing("正在查询") == null &&
                    (!bundled || containing("JMdict") != null) &&
                    (containing("加入生词本") != null || containing("取消收藏") != null) }) {
                pause(600)
                shot("T01", "contextual-lookup")
                if (!firstPageOnly) pages("T01", "contextual-lookup", if (bundled) 2 else 3)
            } else miss("T01", "lookup sheet not shown")
        }
    }
}
