package com.jerreader.shared.parity

import com.jerreader.shared.library.ReaderTapArbitration
import com.jerreader.shared.library.ReaderWindowPlacement
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.10.0 reader window rules: reads shared/parity/reader_window_placement.json and
 * shared/parity/reader_tap_arbitration.json against the shared Kotlin rules (where the floating
 * window goes, and what one tap does). iOS runs the same files in its host-test suite
 * "reader-window", so a change on one side that the other does not make fails one of the two.
 */
class ReaderWindowParityTest {
    private val tolerance = 0.001

    @Test
    fun windowPlacementMatchesTheFixture() {
        val fixture = fixture("reader_window_placement.json")
        val cases = fixture.getJSONArray("cases").objects()
        assertTrue(cases.size >= 20, "at least 20 placement cases")
        checkPlacementCases(fixture.getJSONObject("defaults"), cases)
    }

    /** 2.10.0 R2: a window with a fixed footer row (the word window's actions); Android only so far. */
    @Test
    fun footerPlacementMatchesTheFixture() {
        val fixture = fixture("reader_window_placement.json")
        val footer = fixture.getJSONObject("footerCases")
        val cases = footer.getJSONArray("cases").objects()
        assertTrue(cases.size >= 3, "at least 3 footer cases")
        checkPlacementCases(fixture.getJSONObject("defaults"), cases)
    }

    /** 3.0.0 SPEC 9.8: dragging a bottom corner. */
    @Test
    fun cornerResizeMatchesTheFixture() {
        val cases = fixture("reader_window_placement.json").getJSONObject("resizeCases").getJSONArray("cases").objects()
        assertTrue(cases.size >= 8, "at least 8 resize cases")
        cases.forEach { case ->
            val name = case.getString("name")
            val corner = assertNotNull(ReaderWindowPlacement.Corner.fromRaw(case.getString("corner")), "$name: corner")
            val delta = doubles(case.getJSONArray("delta"))
            val bounds = ReaderWindowPlacement.movementBounds(
                rect(case.getJSONArray("safe")), case.getDouble("screenWidth"), case.getBoolean("vertical")
            )
            val output = ReaderWindowPlacement.resized(
                rect(case.getJSONArray("start")), corner, delta[0], delta[1], bounds
            )
            val frame = doubles(case.getJSONObject("expected").getJSONArray("frame"))
            val actual = listOf(output.x, output.y, output.width, output.height)
            listOf("x", "y", "width", "height").forEachIndexed { index, label ->
                assertEquals(frame[index], actual[index], tolerance, "$name: resized $label")
            }
        }
    }

    private fun checkPlacementCases(defaults: JSONObject, cases: List<JSONObject>) {
        cases.forEach { case ->
            val name = case.getString("name")
            val input = merged(defaults, case.getJSONObject("input"))
            val screen = doubles(input.getJSONArray("screen"))
            val rawOrigin = input.optJSONArray("userOrigin")
            val rawSize = input.optJSONArray("userSize")
            val placement = ReaderWindowPlacement.Input(
                screenWidth = screen[0],
                screenHeight = screen[1],
                safe = rect(input.getJSONArray("safe")),
                focus = rect(input.getJSONArray("focus")),
                selection = rect(input.getJSONArray("selection")),
                vertical = input.optBoolean("vertical", false),
                kind = assertNotNull(ReaderWindowPlacement.Kind.fromRaw(input.getString("kind")), "$name: kind"),
                contentHeight = input.getDouble("contentHeight"),
                headerHeight = input.getDouble("headerHeight"),
                lineHeight = input.getDouble("lineHeight"),
                contentWidth = input.optDouble("contentWidth", 240.0),
                lockedSide = optString(input, "lockedSide")?.let {
                    assertNotNull(ReaderWindowPlacement.Edge.fromRaw(it), "$name: lockedSide")
                },
                lockedAnchor = optString(input, "lockedAnchor")?.let {
                    assertNotNull(ReaderWindowPlacement.Anchor.fromRaw(it), "$name: lockedAnchor")
                },
                userOrigin = rawOrigin?.let { ReaderWindowPlacement.Point(it.getDouble(0), it.getDouble(1)) },
                prefersBelow = if (input.isNull("prefersBelow")) null else input.getBoolean("prefersBelow"),
                paragraph = input.optBoolean("paragraph", false),
                footerHeight = input.optDouble("footerHeight", 0.0),
                userSize = rawSize?.let { ReaderWindowPlacement.Size(it.getDouble(0), it.getDouble(1)) }
            )
            val output = ReaderWindowPlacement.place(placement)
            val expected = case.getJSONObject("expected")
            val frame = doubles(expected.getJSONArray("frame"))
            val actual = listOf(output.frame.x, output.frame.y, output.frame.width, output.frame.height)
            listOf("x", "y", "width", "height").forEachIndexed { index, label ->
                assertEquals(frame[index], actual[index], tolerance, "$name: frame $label")
            }
            assertEquals(expected.getString("edge"), output.edge.raw, "$name: edge")
            assertEquals(expected.getString("anchor"), output.anchor.raw, "$name: anchor")
            assertEquals(expected.getDouble("bodyVisibleHeight"), output.bodyVisibleHeight, tolerance, "$name: body")
            assertEquals(expected.getBoolean("needsScroll"), output.needsScroll, "$name: needsScroll")
        }
    }

    @Test
    fun tapArbitrationMatchesTheFixture() {
        val fixture = fixture("reader_tap_arbitration.json")
        val defaults = fixture.getJSONObject("defaults")
        val cases = fixture.getJSONArray("cases").objects()
        assertTrue(cases.size >= 20, "at least 20 tap cases")
        cases.forEach { case ->
            val name = case.getString("name")
            val raw = merged(defaults, case.getJSONObject("input"))
            val x = raw.optDouble("x", 0.0)
            val input = ReaderTapArbitration.Input(
                windowOpen = raw.optBoolean("windowOpen", false),
                inWindow = raw.optBoolean("inWindow", false),
                outsideTapSetting = assertNotNull(
                    ReaderTapArbitration.OutsideTapSetting.fromRaw(raw.optString("outsideTapSetting", "closeOnly")),
                    "$name: outsideTapSetting"
                ),
                hasSelection = raw.optBoolean("hasSelection", false),
                barsVisible = raw.optBoolean("barsVisible", false),
                readingMode = assertNotNull(
                    ReaderTapArbitration.ReadingMode.fromRaw(raw.optString("readingMode", "paged")), "$name: readingMode"
                ),
                vertical = raw.optBoolean("vertical", false),
                pageDirection = assertNotNull(
                    ReaderTapArbitration.PageDirection.fromRaw(raw.optString("pageDirection", "ltr")), "$name: pageDirection"
                ),
                surface = assertNotNull(
                    ReaderTapArbitration.Surface.fromRaw(raw.optString("surface", "book")), "$name: surface"
                ),
                x = x,
                startX = if (raw.isNull("startX")) x else raw.getDouble("startX"),
                viewWidth = raw.optDouble("viewWidth", 0.0),
                hit = assertNotNull(ReaderTapArbitration.Hit.fromRaw(raw.optString("hit", "blank")), "$name: hit"),
                msSinceScrollEnd = optDouble(raw, "msSinceScrollEnd"),
                msSinceLongPress = optDouble(raw, "msSinceLongPress"),
                msSinceWindowClosed = optDouble(raw, "msSinceWindowClosed"),
                moved = raw.optBoolean("moved", false),
                holdMs = raw.optDouble("holdMs", 0.0),
                fingers = raw.optInt("fingers", 1),
                tapTranslate = raw.optBoolean("tapTranslate", false),
                edgeTapNoPageTurn = raw.optBoolean("edgeTapNoPageTurn", false),
                scrollPageTurnDisabled = raw.optBoolean("scrollPageTurnDisabled", true)
            )
            val expected = case.getJSONObject("expected").getString("action")
            assertEquals(expected, ReaderTapArbitration.decide(input).raw, "$name: action")
        }
    }

    private fun merged(defaults: JSONObject, overrides: JSONObject): JSONObject {
        val result = JSONObject(defaults.toString())
        overrides.keys().forEach { key -> result.put(key, overrides.get(key)) }
        return result
    }

    private fun optString(json: JSONObject, key: String): String? = if (json.isNull(key)) null else json.getString(key)

    private fun optDouble(json: JSONObject, key: String): Double? = if (json.isNull(key)) null else json.getDouble(key)

    private fun doubles(array: JSONArray): List<Double> = List(array.length()) { array.getDouble(it) }

    private fun rect(array: JSONArray): ReaderWindowPlacement.Rect {
        val values = doubles(array)
        return ReaderWindowPlacement.Rect(values[0], values[1], values[2], values[3])
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun fixture(name: String): JSONObject {
        // Gradle runs host tests from the module directory; walk up so the test
        // also finds the file when run from the repository root.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, "parity/$name"), File(dir, "shared/parity/$name"))) {
                if (candidate.isFile) return JSONObject(candidate.readText())
            }
            dir = dir.parentFile
        }
        error("parity fixture $name not found")
    }
}
