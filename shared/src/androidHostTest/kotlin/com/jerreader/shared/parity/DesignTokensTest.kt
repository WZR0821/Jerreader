package com.jerreader.shared.parity

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.ui.graphics.toArgb
import com.jerreader.shared.ui.JerreaderAccent
import com.jerreader.shared.ui.JerreaderMotion
import com.jerreader.shared.ui.HomeDesk
import com.jerreader.shared.ui.SpineArt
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

    private fun JSONObject.rows(key: String) = getJSONArray(key).let { array ->
        List(array.length()) { array.getJSONObject(it) }
    }

    @Test
    fun homeDeskUsesTheRightBookLineAndQueue() {
        fun JSONObject.optional(key: String) = if (isNull(key)) null else getString(key)
        val cases = fixture("home_desk").rows("cases")
        assertTrue(cases.size >= 15)
        for (c in cases) {
            val name = c.getString("name")
            val books = c.rows("books").map {
                HomeDesk.Volume(it.getString("id"), it.getLong("opened"), it.getDouble("progress"), it.getLong("imported"))
            }
            val lines = c.rows("lines").map {
                HomeDesk.Line(it.getString("id"), it.getString("key"), it.getLong("time"), it.getString("origin"), it.getBoolean("demo"))
            }
            val desk = HomeDesk(books, c.optional("selected"), c.getBoolean("loading"))
            val e = c.getJSONObject("expected")
            val queue = e.getJSONArray("queue").let { a -> List(a.length()) { a.getString(it) } }
            assertEquals(e.optional("desk"), desk.current?.id, name)
            assertEquals(e.getString("button"), desk.button, name)
            assertEquals(queue, desk.recent, name)
            assertEquals(e.optional("quote"), desk.sentence(lines, c.getBoolean("history")), name)
            assertEquals(e.optional("nextID"), desk.neighbor(1), name)
            if (queue.firstOrNull() == desk.current?.id) assertEquals(queue.lastOrNull(), desk.neighbor(-1), name)
        }
    }

    @Test
    fun changingTheLibraryDoesNotInventReadingHistory() {
        fun JSONObject.volumes(key: String) = rows(key).map {
            HomeDesk.Volume(it.getString("id"), it.getLong("opened"), it.getDouble("progress"), it.getLong("imported"))
        }
        val transitions = fixture("home_desk").rows("transitions")
        assertTrue(transitions.size >= 8)
        for (t in transitions) {
            val before = HomeDesk(t.volumes("before"), t.getString("selected"))
            val selected = when (t.getString("event")) {
                "delete" -> before.successor
                "read", "restart" -> null
                "import", "tab", "failed" -> before.current?.id
                else -> error(t.getString("name"))
            }
            val after = HomeDesk(t.volumes("after"), selected)
            assertEquals(t.getString("want"), after.current?.id, t.getString("name"))
            assertEquals(t.getDouble("progress"), after.current?.progress, t.getString("name"))
        }
    }

    @Test
    fun spineColorAndDimensionsAreDeterministic() {
        val f = fixture("spine_art")
        assertEquals(SpineArt.palette, f.getJSONArray("fallback").let { a -> List(a.length()) { a.getInt(it) } })
        assertTrue(f.rows("samples").size >= 8)
        for (s in f.rows("samples")) {
            val name = s.getString("name")
            val pixels = s.getJSONArray("pixels").let { a -> IntArray(a.length()) { a.getInt(it) } }
            assertTrue(pixels.isEmpty() || pixels.size == 24 * 36, name)
            val art = SpineArt.from(s.getString("fingerprint"), pixels)
            assertEquals(s.getInt("base"), art.base, name)
            assertEquals(s.getInt("band"), art.band, name)
            assertTrue(SpineArt.contrast(art.base, art.ink) >= 4.5, name)
        }
        for (s in f.rows("sizes")) {
            val (w, h) = SpineArt.size(s.getString("kind"), s.getInt("pages"), s.getDouble("shelf"))
            assertEquals(s.getDouble("width"), w, 0.00001)
            assertEquals(s.getDouble("height"), h, 0.00001)
        }
        for (e in f.rows("epub")) assertEquals(e.getInt("pages"), SpineArt.epubPages(e.getLong("bytes")))
    }

    @Test
    fun nestedCornersRespectThemeAndCapsules() {
        val cases = fixture("nested_radius").rows("cases")
        assertEquals(50, cases.size)
        for (pair in cases) {
            val theme = StoreTheme.valueOf(pair.getString("theme").uppercase())
            val result = com.jerreader.shared.ui.JerreaderRadius.inner(
                outer = pair.getInt("outer").toFloat(), gap = pair.getInt("gap").toFloat(), floor = theme)
            assertEquals(pair.getInt("inner").toFloat(), result, pair.toString())
        }
    }

    private val tokens = fixture("design_tokens")

    @Test
    fun homeLayoutMatchesAllWindowsAndBoundaries() {
        val cases = fixture("home_layout").getJSONArray("cases")
        assertEquals(20, cases.length())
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
                    "paperSecondary" to palette.paperSecondary, "placeholder" to palette.placeholder, "ribbon" to palette.ribbon,
                    "success" to palette.success, "gold" to palette.gold, "danger" to palette.danger)
                for ((key, value) in values) {
                    assertEquals(hexOf(source.getJSONObject(key)), value.toArgb().toLong() and 0xFFFFFF, "$theme $key")
                }
                val accent = JerreaderAccent.valueOf(palette.storedAs.uppercase())
                val notes = com.jerreader.shared.ui.jerreaderColorScheme(accent, dark).onSurfaceVariant
                for (surface in listOf(palette.homePaper, palette.canvas)) {
                    assertTrue(SpineArt.contrast(notes.toArgb(), surface.toArgb()) >= 4.5, "settings notes $theme")
                    assertTrue(SpineArt.contrast(palette.placeholder.toArgb(), surface.toArgb()) >= 3.0, theme.name)
                }
                val stops = source.getJSONObject("primaryButton").getJSONArray("stops")
                assertEquals(stops.length(), palette.button.size)
                palette.button.forEachIndexed { index, color ->
                    assertEquals(hexOf(stops.getJSONObject(index).getJSONObject("color")), color.toArgb().toLong() and 0xFFFFFF)
                }
            }
        }
    }

    @Test
    fun nativeThemeKeepsOldNamesAndReadsOnItsFill() {
        val old = listOf("ocean", "forest", "wisteria", "amber", "berry", "teal", "terracotta", "graphite")
        assertEquals(listOf(StoreTheme.GLASS, StoreTheme.LIBRARY, StoreTheme.WISTERIA, StoreTheme.LIBRARY,
            StoreTheme.WISTERIA, StoreTheme.GLASS, StoreTheme.LIBRARY, StoreTheme.CONCRETE), old.map(StoreTokens::resolve))
        assertEquals(StoreTheme.NATIVE, StoreTokens.resolve("native"))
        assertEquals(StoreTheme.NATIVE, StoreTokens.resolve("a-newer-theme"))
        for (dark in listOf(false, true)) {
            val p = StoreTokens.palette(StoreTheme.NATIVE, dark)
            for (surface in listOf(p.canvas, p.homePaper, p.label.first())) {
                for (ink in listOf(p.text, p.secondaryText, p.accent, p.danger, p.success, p.gold)) {
                    assertTrue(SpineArt.contrast(ink.toArgb(), surface.toArgb()) >= 4.5, "native dark=$dark $ink on $surface")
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
