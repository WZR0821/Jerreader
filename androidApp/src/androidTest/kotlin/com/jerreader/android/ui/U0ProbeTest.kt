package com.jerreader.android.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.test.AccessibilityDriver
import com.jerreader.android.test.U0Movie
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class U0ProbeTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val driver = AccessibilityDriver(runner, "u0")
    private val density get() = runner.targetContext.resources.displayMetrics.density
    private val output get() = File(runner.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
    private fun launch(scene: String) = ActivityScenario.launch<U0ProbeActivity>(
        Intent(runner.targetContext, U0ProbeActivity::class.java).putExtra("scene", scene)
    )

    @Test fun shelfAndColumns() {
        val spec = runner.context.assets.open("home_probes.json").bufferedReader().use { JSONObject(it.readText()) }
        val columns = spec.getJSONArray("columns")
        assertEquals(U0ProbeActivity.columns, List(columns.length()) { columns.getString(it) })
        assertEquals(40, U0ProbeActivity.columns.sumOf { it.length })
        val traces = spec.getJSONArray("traces")
        val repeats = spec.getInt("repetitions")
        assertEquals(20, repeats)
        val report = mutableListOf<String>()
        repeat(traces.length()) { i ->
            val trace = traces.getJSONObject(i)
            val samples = trace.getJSONArray("samples")
            repeat(repeats) { n ->
                val dx = n / 32f
                val contact = U0ShelfContact(trace.optInt("start", 54) + dx, 500)
                repeat(samples.length()) { j ->
                    val sample = samples.getJSONArray(j)
                    val up = j == samples.length() - 1
                    if (up && trace.has("raised")) assertEquals(trace.getInt("raised"), contact.slot)
                    val ms = sample.getLong(0)
                    val x = sample.getInt(1)
                    contact.update(ms, x + dx)
                    trace.optJSONArray("checkpoints")?.let { checks ->
                        repeat(checks.length()) { k ->
                            val checkpoint = checks.getJSONArray(k)
                            if (ms == checkpoint.getLong(0)) {
                                assertEquals(checkpoint.getInt(1), contact.slot)
                                assertEquals(com.jerreader.shared.ui.ShelfContact.Phase.Choosing, contact.phase)
                            }
                        }
                    }
                    if (ms == 200L) assertEquals(com.jerreader.shared.ui.ShelfContact.Phase.Lifting, contact.phase)
                    if (up) {
                        val inside = x in 0..359 && sample.getInt(2) in 0..159
                        assertEquals(trace.getString("name"), trace.getString("expect"), contact.end(inside, 5))
                    }
                }
            }
            report.add(trace.getString("name") + " x" + repeats + " -> " + trace.getString("expect"))
        }
        output.resolve("u0-parity.txt").writeText(report.joinToString("\n"))
    }

    private fun gesture(x: Float, y: Float, moveDp: Float = 0f, hold: Long = 0) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, dx: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x + dx * density, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(runner.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        if (hold > 0) SystemClock.sleep(hold)
        if (moveDp != 0f) repeat(10) {
            SystemClock.sleep(18)
            send(MotionEvent.ACTION_MOVE, moveDp * (it + 1) / 10)
        }
        send(MotionEvent.ACTION_UP, moveDp)
    }

    private fun frame(name: String, crop: Boolean = false) {
        val screen = checkNotNull(runner.uiAutomation.takeScreenshot())
        val w = (134 * density).toInt()
        val h = (170 * density).toInt()
        val image = if (crop) Bitmap.createBitmap(screen, (screen.width - w) / 2, (screen.height - h) / 2, w, h) else screen
        try {
            output.resolve("$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            if (image !== screen) image.recycle()
            screen.recycle()
        }
    }

    @Test fun lensDockAndReveal() = runBlocking<Unit> {
        launch("home").use { scenario ->
            with(driver) {
                val bounds = Rect()
                waitForNode("圆珠") { it.says("底栏圆珠") }.getBoundsInScreen(bounds)
                capture("android-glass")
                gesture(bounds.exactCenterX(), bounds.exactCenterY(), 201f, 300)
                waitForNode("右滑到设置") { it.mentions("选中页面 · 设置") }
                check(scenario.state == androidx.lifecycle.Lifecycle.State.RESUMED)
                capture("android-bead")
                val frames = mutableListOf<String>()
                scenario.onActivity { activity ->
                    activity.onReveal = { event, amount ->
                        frames.add("${System.nanoTime()},$event,$amount")
                    }
                }
                // Measure both directions with and without the recorder, no screenshots in flight.
                repeat(2) { run ->
                    val movie = if (run == 1) U0Movie("u0-reveal") else null
                    SystemClock.sleep(1200)
                    repeat(2) { pass ->
                        click("切换主题")
                        SystemClock.sleep(2400)
                        if (pass == 0 && movie == null) capture("android-dark")
                    }
                    movie?.finish()
                    scenario.onActivity {
                        val path = if (movie == null) "plain" else "movie"
                        output.resolve("u0-reveal-$path.csv").writeText(
                            "nanoTime,event,progress\n" + frames.joinToString("\n")
                        )
                        check(frames.count { line -> ",end," in line } == 2) { "Incomplete transition" }
                        frames.clear()
                    }
                }
            }
        }
    }

    @Test fun shelfTouchAndMenu() = runBlocking<Unit> {
        launch("shelf").use {
            with(driver) {
                val bounds = Rect()
                waitForNode("书架") { it.says("试选书架") }.getBoundsInScreen(bounds)
                capture("android-spines")
                val x = bounds.left + 54 * density
                val y = bounds.top + 70 * density
                val movie = U0Movie("u0-shelf")
                SystemClock.sleep(1200)
                gesture(x, y)
                waitForNode("抽书") { it.says("draw:1") }
                capture("android-cover")
                gesture(x, y)
                waitForNode("打开") { it.says("open:1") }
                gesture(x, y, hold = 260, moveDp = 95f)
                waitForNode("挑书") { it.says("draw:4") }
                gesture(x, y, hold = 750)
                waitForNode("菜单") { it.says("打开") }
                capture("android-menu")
                movie.finish()
            }
        }
    }

    @Test fun learningScroll() {
        launch("scroll").use { scenario ->
            val deadline = SystemClock.elapsedRealtime() + 145000
            var samples: List<List<Long>> = emptyList()
            while (samples.isEmpty() && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(800)
                scenario.onActivity { samples = it.scrollSamples }
            }
            assertEquals(4, samples.size)
            val report = samples.mapIndexed { i, frames ->
                assertEquals(120, frames.size)
                val style = if (i == 1 || i == 2) "board" else "95"
                "$style >33ms=" + frames.count { it > 33000000L } + " ns=" + frames.joinToString(",")
            }
            output.resolve("u0-scroll.txt").writeText(report.joinToString("\n"))
        }
    }

    @Test fun projection() {
        launch("angles").use { scenario ->
            runner.waitForIdleSync()
            SystemClock.sleep(1600)
            for (i in 0..28) {
                scenario.onActivity { it.projection = i / 28f }
                runner.waitForIdleSync()
                SystemClock.sleep(185)
                frame("binding-" + i.toString().padStart(2, '0'), crop = true)
            }
        }
    }
}
