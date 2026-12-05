package com.jerreader.shared.parity

import com.jerreader.shared.library.ReaderOutlinePathCommand
import com.jerreader.shared.library.ReaderOutlineVertex
import com.jerreader.shared.library.ReaderRubyAnnotationRects
import com.jerreader.shared.library.ReaderSelectionOutline
import com.jerreader.shared.library.ReaderSelectionOutlineMode
import com.jerreader.shared.library.ReaderSelectionOutlineOptions
import com.jerreader.shared.library.ReaderSelectionOutlineResult
import com.jerreader.shared.library.ReaderSelectionRect
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * Selection outlines: the same cases iOS runs against the page script
 * (`jerreaderSelectionOutline`) and the Swift twin in host-test suite
 * `selection-outline`, read from shared/parity/selection_outline.json — the
 * hand-written cases and the seeded random sweep.
 */
class SelectionOutlineParityTest {

    @Test
    fun outlinesMatchTheSharedCases() {
        val fixture = fixture("selection_outline.json")
        val cases = fixture.getJSONArray("cases")
        assertTrue(cases.length() >= 26, "selection_outline.json should carry at least 26 cases")
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            checkCase(case.getString("name"), case)
        }
        val sweep = fixture.getJSONArray("sweep")
        assertTrue(sweep.length() >= 40, "selection_outline.json should carry at least 40 sweep selections")
        for (index in 0 until sweep.length()) {
            checkCase("sweep #$index", sweep.getJSONObject(index))
        }
    }

    /** A whole chapter selected in a scrolled book (2.5.0): one rounded rectangle per line, quickly. */
    @Test
    fun aWholeChapterIsOneRectanglePerLine() {
        val chapter = (0 until 300).flatMap { k ->
            (0 until 20).map { i -> ReaderSelectionRect(20.0 + 15 * i, 100.0 + 30 * k, 15.0, 20.0) }
        }
        val started = System.nanoTime()
        val result = ReaderSelectionOutline.outline(chapter, emptyList(), vertical = false)
        val seconds = (System.nanoTime() - started) / 1e9
        assertEquals(300, result.rings.size)
        assertTrue(result.rings.all { it.size == 4 }, "every line is a rectangle")
        assertTrue(seconds < 5, "a chapter took $seconds s")
        checkRings("a chapter", result, comic = false)
    }

    @Test
    fun nothingSelectedGivesNoRings() {
        val result = ReaderSelectionOutline.outline(emptyList(), emptyList(), vertical = true)
        assertTrue(result.rings.isEmpty())
        assertNull(result.bounds)
        assertTrue(ReaderSelectionOutline.pathCommands(result.rings).isEmpty())
    }

    @Test
    fun pathCommandsRoundEveryCornerWithOneCurve() {
        // A 20 x 10 box at (10, 30) with radius 3: four curves, the first
        // starting 3 to the right of the top-left corner, moved by (1, 2).
        val ring = listOf(
            ReaderOutlineVertex(10.0, 30.0, 3.0),
            ReaderOutlineVertex(30.0, 30.0, 3.0),
            ReaderOutlineVertex(30.0, 40.0, 3.0),
            ReaderOutlineVertex(10.0, 40.0, 3.0)
        )
        val commands = ReaderSelectionOutline.pathCommands(listOf(ring), dx = 1.0, dy = 2.0)
        // Per corner a move or line plus a curve, then the close.
        assertEquals(9, commands.size)
        assertEquals(ReaderOutlinePathCommand.MoveTo(11.0, 35.0), commands[0])
        val pull = 3.0 * ReaderSelectionOutline.KAPPA
        val firstCurve = commands[1] as ReaderOutlinePathCommand.CubicTo
        assertTrue(abs(firstCurve.x1 - 11.0) < 1e-9 && abs(firstCurve.y1 - (35.0 - pull)) < 1e-9)
        assertTrue(abs(firstCurve.x2 - (14.0 - pull)) < 1e-9 && abs(firstCurve.y2 - 32.0) < 1e-9)
        assertTrue(abs(firstCurve.x - 14.0) < 1e-9 && abs(firstCurve.y - 32.0) < 1e-9)
        assertEquals(ReaderOutlinePathCommand.LineTo(28.0, 32.0), commands[2])
        assertEquals(ReaderOutlinePathCommand.Close, commands.last())
        // Square corners are plain lines.
        val square = ReaderSelectionOutline.pathCommands(listOf(ring.map { it.copy(r = 0.0) }))
        assertEquals(
            listOf(
                ReaderOutlinePathCommand.MoveTo(10.0, 30.0),
                ReaderOutlinePathCommand.LineTo(30.0, 30.0),
                ReaderOutlinePathCommand.LineTo(30.0, 40.0),
                ReaderOutlinePathCommand.LineTo(10.0, 40.0),
                ReaderOutlinePathCommand.Close
            ),
            square
        )
    }

    private fun checkCase(name: String, case: JSONObject) {
        val vertical = case.getBoolean("vertical")
        val options = options(case.optJSONObject("options"))
        val annotations = case.getJSONArray("annotations").let { array ->
            List(array.length()) { i ->
                val annotation = array.getJSONObject(i)
                ReaderRubyAnnotationRects(
                    baseIndices = annotation.getJSONArray("base").let { base -> List(base.length()) { base.getInt(it) } },
                    rects = annotation.getJSONArray("rects").rects(),
                    baseFullySelected = annotation.optBoolean("fullySelected", true)
                )
            }
        }
        val result = ReaderSelectionOutline.outline(case.getJSONArray("base").rects(), annotations, vertical, options)
        val expected = case.getJSONArray("rings").rings()
        assertTrue(matches(result.rings, expected), "$name: expected $expected, got ${result.rings}")
        val bounds = if (case.isNull("bounds")) null else case.getJSONArray("bounds")
        if (bounds == null) {
            assertNull(result.bounds, "$name: expected no bounds")
        } else {
            val got = result.bounds
            assertTrue(
                got != null && close(got.x, bounds.getDouble(0)) && close(got.y, bounds.getDouble(1)) &&
                    close(got.right, bounds.getDouble(2)) && close(got.bottom, bounds.getDouble(3)),
                "$name: bounds $got"
            )
        }
        checkRings(name, result, options.mode == ReaderSelectionOutlineMode.COMIC)
        checkCommands(name, result.rings)
    }

    private fun checkRings(name: String, result: ReaderSelectionOutlineResult, comic: Boolean) {
        if (comic && result.rings.isNotEmpty()) {
            assertEquals(1, result.rings.size, "$name: a comic selection is one block")
        }
        for (ring in result.rings) {
            assertTrue(ring.size >= 4 && ring.size % 2 == 0, "$name: ring with ${ring.size} corners")
            var area = 0.0
            ring.forEachIndexed { k, p ->
                val n = ring[(k + 1) % ring.size]
                area += p.x * n.y - n.x * p.y
                val length = abs(n.x - p.x) + abs(n.y - p.y)
                assertTrue(p.x == n.x || p.y == n.y, "$name: diagonal edge at $p")
                assertTrue(length >= 0.5, "$name: edge of $length at $p")
                assertTrue(p.r >= 0.0 && p.r <= length / 2.0 + 1e-9, "$name: radius ${p.r} on an edge of $length")
                assertTrue(
                    p.y > ring[0].y || (p.y == ring[0].y && p.x >= ring[0].x),
                    "$name: ring does not start at its top-left corner"
                )
            }
            assertTrue(area > 0.0, "$name: ring is not clockwise on screen")
        }
    }

    private fun checkCommands(name: String, rings: List<List<ReaderOutlineVertex>>) {
        val commands = ReaderSelectionOutline.pathCommands(rings)
        val moves = commands.count { it is ReaderOutlinePathCommand.MoveTo }
        val closes = commands.count { it == ReaderOutlinePathCommand.Close }
        val curves = commands.count { it is ReaderOutlinePathCommand.CubicTo }
        assertEquals(rings.size, moves, "$name: subpaths")
        assertEquals(rings.size, closes, "$name: closed subpaths")
        assertEquals(rings.sumOf { ring -> ring.count { it.r > 0.0 } }, curves, "$name: one curve per rounded corner")
    }

    private fun options(json: JSONObject?): ReaderSelectionOutlineOptions {
        if (json == null) return ReaderSelectionOutlineOptions()
        fun optional(key: String): Double? = if (json.has(key) && !json.isNull(key)) json.getDouble(key) else null
        return ReaderSelectionOutlineOptions(
            mode = if (json.optString("mode") == "comic") ReaderSelectionOutlineMode.COMIC else ReaderSelectionOutlineMode.TEXT,
            pageExtent = optional("pageExtent"),
            pageOrigin = optional("pageOrigin") ?: 0.0,
            padding = optional("padding"),
            maxRadius = optional("maxRadius"),
            fontSize = optional("fontSize")
        )
    }

    private fun close(a: Double, b: Double): Boolean = abs(a - b) <= 0.001

    private fun matches(actual: List<List<ReaderOutlineVertex>>, expected: List<List<ReaderOutlineVertex>>): Boolean =
        actual.size == expected.size && actual.zip(expected).all { (got, want) ->
            got.size == want.size && got.zip(want).all { (a, b) -> close(a.x, b.x) && close(a.y, b.y) && close(a.r, b.r) }
        }

    private fun JSONArray.rects(): List<ReaderSelectionRect> = List(length()) { index ->
        val r = getJSONArray(index)
        ReaderSelectionRect(x = r.getDouble(0), y = r.getDouble(1), width = r.getDouble(2), height = r.getDouble(3))
    }

    private fun JSONArray.rings(): List<List<ReaderOutlineVertex>> = List(length()) { index ->
        val ring = getJSONArray(index)
        List(ring.length()) { k ->
            val v = ring.getJSONArray(k)
            ReaderOutlineVertex(v.getDouble(0), v.getDouble(1), v.getDouble(2))
        }
    }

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
        error("parity fixture $name not found above ${File("").absolutePath}")
    }
}
