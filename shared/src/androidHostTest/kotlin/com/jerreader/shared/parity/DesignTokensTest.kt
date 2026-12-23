package com.jerreader.shared.parity

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.ui.graphics.toArgb
import com.jerreader.shared.ui.JerreaderAccent
import com.jerreader.shared.ui.JerreaderMotion
import com.jerreader.shared.ui.StoreLayout
import com.jerreader.shared.ui.StoreTheme
import com.jerreader.shared.ui.StoreTokens
import com.jerreader.shared.ui.TabBarMetrics
import com.jerreader.shared.ui.jerreaderColors
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.json.JSONObject

/**
 * 2.10.0 (R2 A1): the Android constants against shared/parity/design_tokens.json,
 * the table both platforms are measured against. Component sizes that iOS had
 * not yet measured are null in the file and skipped here (the tab bar's iOS 26
 * numbers are filled in by the A-甲 batch's own work).
 */
class DesignTokensTest {
    private fun fixture(name: String): JSONObject {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "parity/$name.json"), File(it, "shared/parity/$name.json")) }
            .first { it.isFile }
        return JSONObject(file.readText())
    }

    private val tokens = fixture("design_tokens")

    @Test
    fun homeLayoutMatchesAllWindowsAndBoundaries() {
        val cases = fixture("home_layout").getJSONArray("cases")
        assertEquals(19, cases.length())
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val layout = StoreLayout(c.getInt("height"), c.getInt("safeTop"), c.getInt("bottom"),
                c.getDouble("pageWidth"), c.getBoolean("isPad"))
            val e = c.getJSONObject("expect")
            assertEquals(e.getInt("R"), layout.remaining, name)
            assertEquals(e.getInt("shelf"), layout.shelf, name)
            assertEquals(e.getDouble("desk"), layout.desk, 0.001, name)
            assertEquals(e.getBoolean("compact"), layout.compact, name)
            assertEquals(e.getBoolean("scrolls"), layout.scrolls, name)
        }
    }

    @Test
    fun storefrontTokensMatchTheTable() {
        assertEquals(2, tokens.getInt("version"))
        for (theme in StoreTheme.entries) {
            val entry = tokens.getJSONObject("themes").getJSONObject(theme.name.lowercase())
            for (dark in listOf(false, true)) {
                val palette = StoreTokens.palette(theme, dark)
                val source = entry.getJSONObject(if (dark) "dark" else "light")
                assertEquals(entry.getString("storedAs"), palette.storedAs)
                assertEquals(entry.getString("title"), palette.title)
                assertEquals(entry.getJSONObject("radii").getDouble("panel"), palette.radii.panel.toDouble(), 0.001)
                val values = mapOf("canvas" to palette.canvas, "text" to palette.text,
                    "secondaryText" to palette.secondaryText, "accent" to palette.accent,
                    "homePaper" to palette.homePaper, "paperText" to palette.paperText,
                    "paperSecondary" to palette.paperSecondary, "ribbon" to palette.ribbon,
                    "success" to palette.success, "gold" to palette.gold, "danger" to palette.danger)
                for ((key, value) in values) {
                    assertEquals(hexOf(source.getJSONObject(key)), value.toArgb().toLong() and 0xFFFFFF, "$theme $key")
                }
                val stops = source.getJSONObject("primaryButton").getJSONArray("stops")
                assertEquals(stops.length(), palette.button.size)
                palette.button.forEachIndexed { index, color ->
                    assertEquals(hexOf(stops.getJSONObject(index).getJSONObject("color")), color.toArgb().toLong() and 0xFFFFFF)
                }
            }
        }
    }

    private fun hexOf(o: JSONObject): Long = o.getString("hex").removePrefix("#").toLong(16)

    @Test
    fun accentColoursMatchTheTokenTableInBothModes() {
        val accents = tokens.getJSONObject("accents")
        for (accent in JerreaderAccent.entries) {
            val entry = accents.getJSONObject(accent.name.lowercase())
            assertEquals(hexOf(entry.getJSONObject("light")), accent.hex(dark = false), "${accent.name} light")
            assertEquals(hexOf(entry.getJSONObject("dark")), accent.hex(dark = true), "${accent.name} dark")
        }
    }

    @Test
    fun appColoursMatchTheTokenTable() {
        val app = tokens.getJSONObject("appColors")
        fun argb(c: androidx.compose.ui.graphics.Color): Long = c.toArgb().toLong() and 0xFFFFFF
        val semantic = app.getJSONObject("semantic")
        for ((mode, dark) in listOf("light" to false, "dark" to true)) {
            val colors = jerreaderColors(JerreaderAccent.OCEAN, dark)
            val set = app.getJSONObject(mode)
            fun check(label: String, expected: JSONObject?, actual: androidx.compose.ui.graphics.Color) {
                if (expected != null && expected.has("hex")) assertEquals(hexOf(expected), argb(actual), "$label $mode")
            }
            check("canvas", set.optJSONObject("canvas"), colors.canvas)
            check("card", set.optJSONObject("card"), colors.paper)
            check("raisedCard", set.optJSONObject("raisedCard"), colors.raisedPaper)
            check("mutedSurface", set.optJSONObject("mutedSurface"), colors.mutedSurface)
            check("line", set.optJSONObject("line"), colors.line)
            check("vermilion", semantic.optJSONObject("vermilion")?.optJSONObject(mode), colors.vermilion)
            check("gold", semantic.optJSONObject("gold")?.optJSONObject(mode), colors.gold)
            check("jade", semantic.optJSONObject("jade")?.optJSONObject(mode), colors.jade)
            check("ink", semantic.optJSONObject("ink")?.optJSONObject(mode), colors.ink)
        }
    }

    @Test
    fun motionTiersMatchTheAndroidTargets() {
        val motion = tokens.getJSONObject("motion")
        val springs = mapOf(
            "press" to JerreaderMotion.press<Float>(), "release" to JerreaderMotion.release<Float>(),
            "stateChange" to JerreaderMotion.stateChange<Float>(), "selection" to JerreaderMotion.selection<Float>(),
            "reveal" to JerreaderMotion.reveal<Float>(), "hero" to JerreaderMotion.hero<Float>()
        )
        for ((name, spec) in springs) {
            val target = motion.getJSONObject(name).getJSONObject("androidTarget")
            val spring = spec as SpringSpec<Float>
            assertTrue(abs(target.getDouble("stiffness") - spring.stiffness) < 0.06, "$name stiffness ${spring.stiffness}")
            assertTrue(abs(target.getDouble("dampingRatio") - spring.dampingRatio) < 0.006, "$name damping ${spring.dampingRatio}")
        }
        val tweens = mapOf(
            "quick" to JerreaderMotion.quick<Float>(), "chrome" to JerreaderMotion.chrome<Float>(),
            "reduced" to JerreaderMotion.reduced<Float>()
        )
        for ((name, spec) in tweens) {
            val target = motion.getJSONObject(name).getJSONObject("androidTarget")
            assertEquals(target.getInt("durationMillis"), (spec as TweenSpec<Float>).durationMillis, "$name duration")
        }
    }

    @Test
    fun motionStepForStaggeredRevealIsFortyMillisCappedAtThreeHundred() {
        assertEquals(40L, JerreaderMotion.revealDelayMillis(1))
        assertEquals(300L, JerreaderMotion.revealDelayMillis(50))
    }

    @Test
    fun tabBarMetricsMatchTheIos26Capsule() {
        val bar = tokens.getJSONObject("components").getJSONObject("tabBar").getJSONObject("ios26")
        assertEquals(bar.getDouble("height"), TabBarMetrics.Height.value.toDouble(), 0.01)
        assertEquals(bar.getDouble("distanceFromBottom"), TabBarMetrics.DistanceFromBottom.value.toDouble(), 0.01)
        assertEquals(bar.getDouble("width"), TabBarMetrics.widthFor(3).value.toDouble(), 0.5)
        assertEquals(bar.getDouble("iconSize"), TabBarMetrics.IconSize.value.toDouble(), 0.01)
        assertEquals(bar.getDouble("innerPadding"), TabBarMetrics.InnerPadding.value.toDouble(), 0.01)
        assertEquals(bar.getDouble("cornerRadius"), TabBarMetrics.Height.value.toDouble() / 2, 0.01)
        val block = bar.getJSONObject("selectedBlock")
        assertEquals(block.getDouble("width"), TabBarMetrics.SelectedWidth.value.toDouble(), 0.01)
        assertEquals(block.getDouble("height"), TabBarMetrics.SelectedHeight.value.toDouble(), 0.01)
    }
}
