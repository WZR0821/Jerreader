package com.jerreader.android.ui

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.9.0 liquid glass on Android: one screenshot per scene, light and dark, to
 * look at (what the bars, cards and tracks do with what is behind them), into
 * the same `learning-ui` folder as the other screenshot tests. The assertions
 * only say that each scene drew; the judgement is the screenshots'.
 *
 * Scenes (see [GlassFixtureActivity]): the reader's bars and the translation
 * card over body text, each as the book reader has them (no backdrop: a tint)
 * and as the comic reader has them (a blurred page); the shelf with its title
 * area and tab bar over covers scrolling under them; the learning hub's
 * section bar over the canvas. The device's own level is used, and one more
 * shot of the reader's bars is pinned to Flat to show the Android 11 look.
 */
class GlassSurfacesScreenshotTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun readerBarsAndCardsOverTheText() {
        for (dark in listOf(false, true)) {
            for (scene in listOf("reader-flat", "reader-glass", "card-flat", "card-glass")) shoot(scene, dark)
        }
        shoot("reader-glass", dark = false, level = "Flat")
        shoot("reader-glass", dark = true, level = "Opaque")
        File(directory(), "glass-device.txt").writeText("sdk=${Build.VERSION.SDK_INT}\n")
    }

    @Test
    fun shelfLearningAndTabBar() {
        for (dark in listOf(false, true)) {
            for (scene in listOf("shelf", "learning")) shoot(scene, dark)
        }
    }

    private fun shoot(scene: String, dark: Boolean, level: String? = null) {
        val intent = Intent(instrumentation.targetContext, GlassFixtureActivity::class.java)
            .putExtra("scene", scene)
            .putExtra("dark", dark)
            .apply { if (level != null) putExtra("level", level) }
        ActivityScenario.launch<GlassFixtureActivity>(intent).use {
            instrumentation.waitForIdleSync()
            // An idle main thread is not a drawn frame: the emulator renders in
            // software, at 300 ms to over a second a frame.
            SystemClock.sleep(2_000)
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot of $scene" }
            val name = "glass-$scene-${if (dark) "dark" else "light"}${level?.let { "-" + it.lowercase() } ?: ""}"
            try {
                val file = File(directory(), "$name.png")
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                assertTrue("$name is empty", file.length() > 0)
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun directory(): File =
        File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
}
