package com.jerreader.android.test

import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.ui.interfaceDensity
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Drive real pointer events just outside the drawn corner. The same surface hosts all three readers. */
internal suspend fun checkReaderCorners(kind: String, frame: suspend () -> RectF?) {
    val runner = InstrumentationRegistry.getInstrumentation()
    val ui = AccessibilityDriver(runner, "$kind-resize")
    val density = runner.targetContext.interfaceDensity
    val metrics = runner.targetContext.resources.displayMetrics
    val screenWidth = metrics.widthPixels.toFloat()
    val screenHeight = metrics.heightPixels.toFloat()
    suspend fun settled(): RectF {
        var previous: RectF? = null
        repeat(30) {
            delay(200)
            val current = frame()?.let(::RectF)
            if (current != null && current == previous) return current
            previous = current
        }
        error("$kind window lost its frame")
    }
    fun finger(x: Float, y: Float, dx: Float = 0f, dy: Float = 0f) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, part: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                x + part * dx, y + part * dy, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(runner.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        if (dx != 0f || dy != 0f) for (i in 1..12) {
            SystemClock.sleep(38)
            send(MotionEvent.ACTION_MOVE, i / 12f)
        }
        SystemClock.sleep(32)
        send(MotionEvent.ACTION_UP, 1f)
    }
    // Replay both taps on one input timeline, like ReaderWindowTest.drag.
    // The binder trip for UP must not lengthen the gap before the second DOWN.
    fun doubleTap(x: Float, y: Float): List<Long> {
        val start = SystemClock.uptimeMillis()
        val delivered = mutableListOf<Long>()
        fun send(action: Int, down: Long, time: Long) {
            val remaining = time - SystemClock.uptimeMillis()
            if (remaining > 0) SystemClock.sleep(remaining)
            val event = MotionEvent.obtain(down, time, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(runner.uiAutomation.injectInputEvent(event, false)) } finally { event.recycle() }
            delivered.add(SystemClock.uptimeMillis() - start)
        }
        val second = start + 32 + 74
        send(MotionEvent.ACTION_DOWN, start, start)
        send(MotionEvent.ACTION_UP, start, start + 32)
        send(MotionEvent.ACTION_DOWN, second, second)
        send(MotionEvent.ACTION_UP, second, second + 32)
        return delivered
    }
    suspend fun tapButton(label: String) {
        val button = with(ui) { waitForNode(label) { it.says(label) } }
        val bounds = android.graphics.Rect().also(button::getBoundsInScreen)
        finger(bounds.exactCenterX(), bounds.exactCenterY())
        delay(450)
    }
    val initial = settled()
    fun near(a: Float, b: Float) = abs(a - b) <= 2 * density
    for (left in listOf(false, true)) {
        val start = settled()
        val sign = if (left) -1 else 1
        fun outside(box: RectF) = ((if (left) box.left else box.right) + sign * 8 * density)
            .coerceIn(2f, screenWidth - 2)
        fun bottom(box: RectF) = (box.bottom + 6 * density).coerceAtMost(screenHeight - 2)
        val x = outside(start)
        val y = bottom(start)
        val dx = (if (start.width() > 225 * density) -65 else 38) * sign * density
        val dy = if (start.height() > 136 * density) -32 * density else 38 * density
        finger(x, y, (x + dx).coerceIn(2f, screenWidth - 2) - x,
            (y + dy).coerceIn(2f, screenHeight - 2) - y)
        val changed = settled()
        ui.capture("u5-$kind-resize-" + if (left) "left" else "right")
        check(abs(changed.width() - start.width()) > 8 * density ||
            abs(changed.height() - start.height()) > 8 * density) { "$kind $left outside drag $start -> $changed" }
        check(near(changed.top, start.top) && (if (left) near(changed.right, start.right)
            else near(changed.left, start.left))) { "$kind opposite corner moved: $start -> $changed" }
        val handle = with(ui) { waitForNode("resize handle") { it.mentions("调整窗口大小") } }
        val hit = android.graphics.Rect().also(handle::getBoundsInScreen)
        // Accessibility clips a hit box where it extends past the display edge.
        val expected = 44 * density
        val nearestX = minOf(abs(hit.exactCenterX() - changed.left), abs(hit.exactCenterX() - changed.right))
        check((near(hit.width().toFloat(), expected) ||
            ((hit.left <= 1 || hit.right >= screenWidth - 1) && hit.width() < expected)) &&
            near(hit.height().toFloat(), expected) && nearestX < 20 * density &&
            abs(hit.exactCenterY() - changed.bottom) < 20 * density) {
            "$kind handle $hit (44 dp = $expected px) displaced from $changed"
        }
        if (left && kind in listOf("novel", "comic")) {
            // A full-card transparent drag target used to intercept the inner TextView.
            val text = ui.waitForNode("resized translation") { node ->
                val area = android.graphics.Rect().also(node::getBoundsInScreen)
                node.className?.toString() == "android.widget.TextView" && !node.text.isNullOrBlank() &&
                    area.top >= changed.top + 39 * density && changed.contains(area.exactCenterX(), area.exactCenterY())
            }
            val bounds = android.graphics.Rect().also(text::getBoundsInScreen)
            val xText = bounds.left + 30 * density
            val yText = bounds.top + 12 * density
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val touch = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, xText, yText, 0)
                touch.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(runner.uiAutomation.injectInputEvent(touch, true)) } finally { touch.recycle() }
                if (action == MotionEvent.ACTION_DOWN) delay(1200)
            }
            ui.waitForNode("selection after resizing") {
                it.text == text.text && it.textSelectionStart in 0 until it.textSelectionEnd &&
                    it.textSelectionEnd - it.textSelectionStart < text.text.length
            }
            ui.capture("u5-$kind-resized-selection")
            finger(xText, yText)
            delay(400)
        }
        val endX = outside(changed)
        val endY = bottom(changed)
        val injected = doubleTap(endX, endY)
        delay(1200)
        val reset = settled()
        val side = if (left) "left" else "right"
        runner.sendStatus(2, android.os.Bundle().apply {
            putString("jerreaderReset", "$kind $side at ($endX,$endY) inputMs=[0,32,106,138] " +
                "injectionReturnedMs=$injected initial=$initial resized=$changed reset=$reset")
        })
        ui.capture("u5-$kind-reset-$side")
        check(near(reset.width(), initial.width()) && near(reset.height(), initial.height()) &&
            near(reset.left, initial.left) && near(reset.top, initial.top)) { "$kind reset $initial -> $reset" }
    }
    if (kind in listOf("novel", "comic")) {
        tapButton("收藏译文")
        with(ui) { waitForNode("favorited") { it.says("取消收藏译文") } }
        delay(500)
        tapButton("取消收藏译文")
        with(ui) { waitForNode("removed favorite") { it.says("收藏译文") } }
        tapButton("关闭翻译")
        with(ui) { waitForGone("card closed") { it.says("关闭翻译") } }
    }
}

/** Drag from the beginning, show the transient sign, then drag back before lifting without disrupting the caller's page. */
internal suspend fun previewReaderRuler(kind: String, mirrored: Boolean) {
    val runner = InstrumentationRegistry.getInstrumentation()
    val ui = AccessibilityDriver(runner, "$kind-ruler")
    val slider = with(ui) { waitForNode("reading ruler") { it.mentions("快速调整阅读进度") || it.rangeInfo != null } }
    val frame = android.graphics.Rect().also(slider::getBoundsInScreen)
    val down = SystemClock.uptimeMillis()
    fun send(action: Int, fraction: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
            frame.left + frame.width() * (if (mirrored) 1 - fraction else fraction), frame.exactCenterY(), 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { check(runner.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
    }
    send(MotionEvent.ACTION_DOWN, 0.035f)
    try {
        repeat(12) { step ->
            delay(40)
            send(MotionEvent.ACTION_MOVE, 0.035f + (step + 1) * 0.05f)
        }
        delay(380)
        ui.capture("u5-$kind-ruler")
    } finally {
        send(MotionEvent.ACTION_MOVE, 0.035f)
        delay(100)
        send(MotionEvent.ACTION_UP, 0.035f)
    }
    delay(800)
}
