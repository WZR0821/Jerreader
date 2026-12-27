package com.jerreader.android.learning

import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.MainActivity
import com.jerreader.android.test.AccessibilityDriver
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Exercise the actual bottom hit targets on the phone, including the system gesture inset. */
class QuizBottomControlsTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val ui = AccessibilityDriver(runner, "quiz-edges")
    private val screen get() = Rect().also { runner.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
    private val density get() = runner.targetContext.resources.displayMetrics.density
    private var bottomClearance = 24 * density

    private suspend fun touch(x: Int, y: Int, endY: Int = y) {
        val now = SystemClock.uptimeMillis()
        fun send(action: Int, py: Int) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x.toFloat(), py.toFloat(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(runner.uiAutomation.injectInputEvent(event, true))
            } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, y)
        if (y != endY) for (i in 1..16) {
            delay(22)
            send(MotionEvent.ACTION_MOVE, y + (endY - y) * i / 16)
        }
        delay(80)
        send(MotionEvent.ACTION_UP, endY)
        delay(620)
    }

    private suspend fun reveal(label: String): AccessibilityNodeInfo = with(ui) {
        repeat(8) {
            val area = screen
            val found = findNode { it.isVisibleToUser && it.says(label) }
            if (found != null) {
                val rect = Rect().also { found.getBoundsInScreen(it) }
                if (rect.height() >= 14 * density && rect.bottom < area.bottom - bottomClearance) return@with found
            }
            touch(area.centerX(), area.height() * 7 / 10, area.height() * 4 / 10)
        }
        fail("Unreachable quiz control: $label")
    }

    private suspend fun press(label: String, shot: String? = null) {
        val node = reveal(label)
        check(node.isEnabled) { label }
        val box = Rect().also { node.getBoundsInScreen(it) }
        if (shot != null) ui.capture("quiz-edge-$shot")
        touch(box.centerX(), box.centerY())
    }

    private fun selected(node: AccessibilityNodeInfo): Boolean =
        generateSequence(node) { it.parent }.any {
            @Suppress("DEPRECATION")
            val checked = if (Build.VERSION.SDK_INT >= 36) {
                it.getChecked() == AccessibilityNodeInfo.CHECKED_STATE_TRUE
            } else it.isChecked
            it.isSelected || checked
        }

    @Test fun rangeAndBottomActionOnTheRealSettingsRoute() = runBlocking<Unit> {
        ActivityScenario.launch<MainActivity>(Intent(runner.targetContext, MainActivity::class.java)).use { scenario ->
            with(ui) {
                click("学习")
                click("练习")
                waitForNode("练习页") { it.says("词语复习") }
                click("AI 出题")
                waitForNode("出题设置") { it.mentions("来源") }
                // Nodes behind the floating dock or the system Home key still report visible.
                // Use the same clearance as DockPage before sending real touchscreen events.
                scenario.onActivity { activity ->
                    val insets = checkNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView))
                    val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                    bottomClearance = maxOf(108 * density, nav + (62 + 25) * density)
                }
                press("30 题")
                check(selected(reveal("30 题")))
                capture("quiz-edge-last-count")
                press("10 题")
                check(selected(reveal("10 题")))
                // Do not tap any configured service or submit an online task.
                press("配置 AI", "setup-action")
                waitForNode("AI 大模型") { it.says("添加供应商") }
                capture("quiz-edge-ai-settings")
                click("返回")
                // The panel closes over the same setup page, at the same scroll position.
                waitForNode("回到出题设置") { it.says("AI 出题") }
                val action = waitForNode("恢复底部操作") { it.says("配置 AI") && it.isVisibleToUser }
                check(Rect().also { action.getBoundsInScreen(it) }.bottom < screen.bottom - bottomClearance)
                check(selected(reveal("10 题")))
                capture("quiz-edge-setup-return")
            }
        }
    }

    @Test fun lastChoiceOrderAndNextOnTheLargeDemo() = runBlocking<Unit> {
        val intent = Intent(runner.targetContext, LearningUiFixtureActivity::class.java)
            .putExtra("empty", true).putExtra("large", true)
        ActivityScenario.launch<LearningUiFixtureActivity>(intent).use {
            with(ui) {
                waitForNode("空演示") { it.says("看演示") }
                press("看演示")
                waitForNode("演示题组") { it.says("演示题组") }
                press("开始已备题")
                waitForNode("选择题") { it.mentions("散歩") }
                press("搬家", "last-choice")
                waitForNode("判错") { it.says("答错了") }
                press("下一题", "next")
                waitForNode("填空题") { it.mentions("填入") || it.mentions("彼は") }
                press("約束")
                waitForNode("判对") { it.says("答对了") }
                press("下一题")
                waitForNode("排序题") { it.mentions("排回") }
                val button = reveal("确定")
                check(generateSequence(button) { it.parent }.any { !it.isEnabled })
                capture("quiz-edge-order-disabled")
                for (part in listOf("雨が降っているにも", "かかわらず、", "試合は続いた")) press(part)
                press("确定", "order-ready")
                waitForNode("排序判对") { it.says("答对了") }
                press("看结果", "end")
                waitForNode("本次三题") { it.says("答对 2 / 3") }
                capture("quiz-edge-score")
            }
        }
    }
}
