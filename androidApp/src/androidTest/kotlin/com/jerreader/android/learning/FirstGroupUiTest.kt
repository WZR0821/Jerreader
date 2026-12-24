package com.jerreader.android.learning

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 2.10.0 R3 第一组补齐 on the learning fixture (an empty database, no AI set up): 看演示 writes the demo, the Today card
 * says 演示数据, 昨天读到的 offers its 8 items, 全部加入 puts them in the notebook, 语法 lists the grammar points in 语法点库,
 * 词语 shows 中日同形异义 on 手紙, 清除演示 removes the demo quiz and removes only the demo-owned entries.
 */
class FirstGroupUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before fun resetTheDemoFlag() {
        instrumentation.targetContext.getSharedPreferences("jerreader_learning_demo", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun find(text: String): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        var found: AccessibilityNodeInfo? = null
        fun search(node: AccessibilityNodeInfo?) {
            if (node == null || found != null) return
            if (node.text?.toString()?.lineSequence()?.any { it == text } == true || node.contentDescription?.toString() == text) found = node
            for (i in 0 until node.childCount) search(node.getChild(i))
        }
        search(instrumentation.uiAutomation.rootInActiveWindow)
        return found
    }

    private fun waitFor(text: String): AccessibilityNodeInfo {
        val end = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < end) {
            instrumentation.waitForIdleSync()
            find(text)?.let { return it }
            SystemClock.sleep(200)
        }
        capture("first-group-failure")
        error("Missing visible UI: $text")
    }

    // The six words may have equal timestamps. 手紙 can land below the first LazyColumn viewport.
    private fun verifyAcceptedWord() {
        waitFor("新词")
        repeat(4) {
            if (find("手紙")?.isVisibleToUser == true && find("中日同形异义")?.isVisibleToUser == true) return
            val automation = instrumentation.uiAutomation
            val bounds = android.graphics.Rect()
            checkNotNull(automation.rootInActiveWindow).getBoundsInScreen(bounds)
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, fraction: Float) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    bounds.exactCenterX(), bounds.top + bounds.height() * fraction, 0)
                try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, .72f)
            for (step in 1..12) {
                SystemClock.sleep(25)
                send(MotionEvent.ACTION_MOVE, .72f - .02f * step)
            }
            send(MotionEvent.ACTION_UP, .48f)
            instrumentation.waitForIdleSync()
            automation.waitForIdle(300, 5_000)
        }
        waitFor("手紙")
        waitFor("中日同形异义")
    }

    private fun waitGone(text: String) {
        val end = SystemClock.uptimeMillis() + 20_000
        while (find(text) != null) {
            check(SystemClock.uptimeMillis() < end) { "still showing: $text" }
            SystemClock.sleep(200)
        }
    }

    private fun tap(text: String) {
        var node: AccessibilityNodeInfo? = waitFor(text)
        while (node != null && !node.isClickable) node = node.parent
        check(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Cannot tap $text" }
        com.jerreader.android.test.recordControl(instrumentation, text)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(300)
    }

    private fun capture(name: String) {
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(300, 5_000)
        SystemClock.sleep(750)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun repeatedStandaloneLookupShowsTheExistingFavorite() {
        val intent = Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("empty", true).putExtra("section", "translate")
        ActivityScenario.launch<LearningUiFixtureActivity>(intent).use {
            tap("词语")
            if (find("翻译服务：本机翻译") == null && find("本机翻译") == null) {
                tap(if (find("翻译服务：AI 大模型") != null) "翻译服务：AI 大模型" else "AI 大模型")
                tap("本机翻译")
            }
            check(find("翻译服务：本机翻译") != null || find("本机翻译") != null)
            fun nodes(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
                if (node == null) return emptyList()
                return listOf(node) + (0 until node.childCount).flatMap { nodes(node.getChild(it)) }
            }
            fun visibleNodes() = nodes(instrumentation.uiAutomation.rootInActiveWindow)
            fun lookup() {
                if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
                // The section tab also says 翻译. The action sits below the input.
                var button: AccessibilityNodeInfo? = visibleNodes().filter { it.text?.toString() == "翻译" }
                    .maxBy { android.graphics.Rect().apply { it.getBoundsInScreen(this) }.top }
                while (button != null && !button.isClickable) button = button.parent
                check(button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                com.jerreader.android.test.recordControl(instrumentation, "翻译")
                instrumentation.waitForIdleSync()
            }
            fun enter(text: String) {
                val args = android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                check(visibleNodes().single { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
                waitFor(text)
            }
            enter("camera")
            lookup()
            tap("收藏")
            waitFor("已收藏")
            capture("standalone-saved")
            tap("清空")
            waitGone("已收藏")
            enter("camera")
            lookup()
            waitFor("已收藏")
            capture("standalone-saved-again")
        }
    }

    @Test fun cacheGroupsAndLocalDemo() {
        ActivityScenario.launch<LearningUiFixtureActivity>(Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("empty", true).putExtra("cachePractice", true).putExtra("cachePaging", true)).use {
            tap("练习")
            tap("从翻译缓存出题 · 本机练习")
            waitFor("雨停了。")
            tap("看答案")
            tap("模糊")
            tap("下一题")
            waitFor("雨停了。1")
            fun editable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null || node.isEditable) return node
                for (i in 0 until node.childCount) editable(node.getChild(i))?.let { return it }
                return null
            }
            waitFor("确认答案")
            val answer = checkNotNull(editable(instrumentation.uiAutomation.rootInActiveWindow))
            val input = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "7")
            }
            check(answer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, input))
            waitFor("7")
            tap("确认答案")
            waitFor("与原句不同")
            waitFor("雨がやんだ。1")
            capture("cache-answered")
            tap("完成")
            tap("换一组")
            waitFor("雨停了。5")
            tap("看答案")
            tap("不认识")
            tap("看结果")
            waitFor("本次结果")
            capture("cache-next-results")
            tap("返回")
            tap("完成")
            tap("使用说明")
            waitFor("学习怎么用")
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            tap("试一题")
            tap("看答案")
            check(find("加入复习") == null)
            tap("完成")
        }
    }

    @Test fun fromCacheToDueReview() {
        ActivityScenario.launch<LearningUiFixtureActivity>(Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("empty", true).putExtra("cachePractice", true)).use {
            tap("练习")
            tap("从翻译缓存出题 · 本机练习")
            waitFor("雨停了。")
            check(find("讲解") == null)
            capture("cache-cloze")
            tap("提示")
            tap("提示")
            tap("看答案")
            check(find("加入复习") == null)
            tap("收藏译文")
            waitFor("取消收藏")
            tap("认识")
            capture("cache-favorited")
            tap("完成")
            check(find("今天复习 · 已译句 1") == null)
            tap("从翻译缓存出题 · 本机练习")
            tap("看答案")
            waitFor("取消收藏")
            tap("取消收藏")
            waitFor("收藏译文")
            tap("完成")
        }
    }

    private fun launchEmpty(): ActivityScenario<LearningUiFixtureActivity> =
        ActivityScenario.launch(Intent(instrumentation.targetContext, LearningUiFixtureActivity::class.java).putExtra("empty", true))

    @Test fun suggestionsWaitForReleaseInBothDirections() {
        launchEmpty().use { scenario ->
            lateinit var fixture: LearningUiFixtureActivity
            scenario.onActivity { fixture = it }
            fun state(label: String) = kotlinx.coroutines.runBlocking { fixture.suggestionState(label) }
            tap("看演示")
            waitFor("整理建议")
            tap("查看")
            waitFor("全部忽略")
            val automation = instrumentation.uiAutomation
            for (right in listOf(true, false)) {
                val label = listOf("散歩", "約束", "守る", "試合", "手紙", "慣れる")
                    .first { find(it)?.isVisibleToUser == true }
                check(state(label) == "suggested")
                val target = android.graphics.Rect().also(waitFor(label)::getBoundsInScreen)
                val screen = android.graphics.Rect().also(checkNotNull(automation.rootInActiveWindow)::getBoundsInScreen)
                // Clear the 55% full-swipe threshold even after touch slop, in either direction.
                val travel = 0.68f
                val down = SystemClock.uptimeMillis()
                fun send(action: Int, progress: Float) {
                    val fraction = if (right) 0.15f + progress else 0.85f - progress
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        screen.left + screen.width() * fraction, target.exactCenterY(), 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
                }
                send(MotionEvent.ACTION_DOWN, 0f)
                try {
                    for (i in 1..12) {
                        SystemClock.sleep(35)
                        send(MotionEvent.ACTION_MOVE, travel * i / 12)
                    }
                    SystemClock.sleep(650)
                    // A left swipe pushes the word beyond the viewport before UP.
                    // Its accessibility node is not proof of a decision.
                    val held = state(label)
                    check(held == "suggested") { "$label changed to $held while held" }
                } finally {
                    send(MotionEvent.ACTION_UP, travel)
                }
                val expected = if (right) "accepted" else "dismissed"
                val deadline = SystemClock.uptimeMillis() + 6_000
                while (state(label) != expected && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
                check(state(label) == expected) { "$label expected $expected, got ${state(label)}" }
                waitGone(label)
                SystemClock.sleep(450)
            }
        }
    }

    @Test fun theDemoFromTheButtonToTheGrammarLibraryAndBack() {
        launchEmpty().use {
            waitFor("没有配置 AI？先看看整理出来是什么样")
            capture("learning-today__s02-demo-offered__android")
            tap("看演示")
            waitFor("演示数据（自写样句）")
            waitFor("整理建议")
            waitFor("找到 6 个词、2 个语法点")
            capture("learning-today-digest__s01__android")
            // The questions of the demo set are ready for the quiz.
            waitFor("演示题组")
            waitFor("共 3 题 · 离线可做")
            waitFor("开始已备题")
            tap("收藏词并存入语法库")
            waitGone("整理建议")
            tap("词句本")
            waitFor("词语")
            verifyAcceptedWord()
            capture("learning-notebook-words__homograph__android")
            tap("语法")
            waitFor("语法点库")
            waitFor("〜にもかかわらず")
            waitFor("〜そうに見える")
            waitFor("N2 · AI 估")
            capture("learning-notebook-grammar__library__android")
            tap("今天")
            waitFor("清除演示")
            tap("清除演示")
            waitFor("确认清除")
            tap("取消")
            waitGone("确认清除")
            tap("清除演示")
            waitFor("确认清除")
            tap("确认清除")
            waitGone("清除演示")
            waitGone("演示题组")
            waitGone("开始已备题")
            assertNull(find("继续答题"))
            assertNull(find("清除演示"))
            assertNull(find("看演示"))
            assertNull(find("演示数据（自写样句）"))
            assertNotNull(find("今天"))
            capture("learning-today__after-demo-clear__android")
            tap("词句本")
            tap("语法")
            waitFor("还没有语法点或收藏。")
            assertNull(find("〜にもかかわらず"))
            assertNull(find("〜そうに見える"))
            capture("learning-notebook-grammar__after-demo-clear__android")
            tap("词语")
            waitFor("词语还是空的")
            assertNull(find("手紙"))
            capture("learning-notebook-words__after-demo-clear__android")
        }
    }

    /** R6 key page 作答: the demo's prepared set opened from the Today card shows its first question and keeps all three answers. */
    @Test fun theDemoSetOpensOnItsFirstQuestion() {
        launchEmpty().use {
            waitFor("没有配置 AI？先看看整理出来是什么样")
            tap("看演示")
            waitFor("演示题组")
            waitFor("共 3 题 · 离线可做")
            waitFor("开始已备题")
            tap("开始已备题")
            waitFor("看提示")
            capture("learning-quiz-session__s01__android")

            // A demo is hidden in normal history but must have a readable result.
            tap("跑步")
            waitFor("答错了")
            tap("下一题")
            tap("看提示")
            tap("約束")
            waitFor("答对了（使用了提示）")
            tap("下一题")
            tap("雨が降っているにも")
            tap("かかわらず、")
            tap("試合は続いた")
            tap("确定")
            waitFor("答对了")
            tap("看结果")
            waitFor("答对 2 / 3")
            tap("查看答卷")
            waitFor("朝早く起きて、公園を散歩した。")
            waitFor("彼は＿＿を守る人だと思う。")
            waitFor("把这些小段排回原句")
            waitFor("答错")
            waitFor("答对")
            assertNull(find("没有有效答题记录。"))
            capture("learning-demo-answers__three__android")
        }
    }
}
