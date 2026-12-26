package com.jerreader.shared.parity

import com.jerreader.shared.library.ReaderRuler
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * 3.0.0 chapter ruler rules: reads shared/parity/reader_ruler.json against the shared Kotlin rules.
 * iOS runs the same file in its host-test suite "reader-ruler".
 */
class ReaderRulerParityTest {
    private val tolerance = 0.001

    @Test
    fun bookmarkEndsAtThePageState() = cases("bookmark").forEach { case ->
        val frame = com.jerreader.shared.library.PageBookmark.frame(
            case.getBoolean("marked"), case.getInt("change"), case.getInt("ms"))
        assertEquals(case.getDouble("length"), frame.length, tolerance)
        assertEquals(0.0, frame.tip, tolerance)
    }

    @Test
    fun theFixtureIsComplete() {
        val groups = fixture().getJSONObject("cases")
        val count = groups.keys().asSequence().sumOf { groups.getJSONArray(it).length() }
        assertTrue(count >= 63, "at least 63 ruler cases, found $count")
    }

    @Test
    fun cellScaleMatchesTheFixture() = cases("scale").forEach { case ->
        val finger = case.getDouble("finger")
        val cells = case.getJSONArray("cells")
        for (index in 0 until cells.length()) {
            val pair = cells.getJSONArray(index)
            val cell = pair.getInt(0)
            assertEquals(pair.getDouble(1), ReaderRuler.scale(cell, finger), tolerance, "scale $finger cell $cell")
            assertEquals(1.0, ReaderRuler.scale(cell, null), "scale idle cell $cell")
        }
    }

    @Test
    fun chapterMarksMatchTheFixture() = cases("marks").forEach { case ->
        val outline = case.getJSONArray("outline").objects().map {
            ReaderRuler.OutlineEntry(it.getInt("depth"), if (it.isNull("start")) null else it.getDouble("start"))
        }
        val ticks = case.getJSONArray("ticks")
        assertEquals(
            List(ticks.length()) { ticks.getInt(it) }, ReaderRuler.marks(outline), "marks ${case.getString("name")}"
        )
    }

    @Test
    fun chapterIndexMatchesTheFixture() = cases("chapter").forEach { case ->
        val progression = case.getDouble("progression")
        val expected = if (case.isNull("index")) null else case.getInt("index")
        assertEquals(
            expected, ReaderRuler.chapterIndex(doubles(case.getJSONArray("starts")), progression),
            "chapter $progression"
        )
    }

    @Test
    fun crossingAChapterMatchesTheFixture() = cases("crossed").forEach { case ->
        val from = case.getDouble("from")
        val to = case.getDouble("to")
        assertEquals(
            case.getBoolean("haptic"),
            ReaderRuler.crossesChapter(doubles(case.getJSONArray("starts")), from, to),
            "crossed $from $to"
        )
    }

    @Test
    fun percentMatchesTheFixture() = cases("percent").forEach { case ->
        val progression = case.getDouble("progression")
        val tip = case.getDouble("tipCentre")
        assertEquals(case.getInt("percent"), ReaderRuler.percent(progression), "percent $progression")
        assertEquals(case.getInt("tick"), ReaderRuler.tick(progression), "tick $progression")
        assertEquals(tip, ReaderRuler.tipCentre(progression), tolerance, "tipCentre $progression")
        assertEquals(1 - tip, ReaderRuler.tipCentre(progression, mirrored = true), tolerance, "tipCentre mirrored")
    }

    @Test
    fun draggingMatchesTheFixture() = cases("drag").forEach { case ->
        val name = case.getString("name")
        val width = case.getDouble("width")
        val mirrored = case.getBoolean("mirrored")
        val xs = doubles(case.getJSONArray("x"))
        val grab = ReaderRuler.grab(width, case.getDouble("value"), mirrored, xs[0])
        assertEquals(case.getBoolean("grabs"), grab != null, "drag $name: grabs")
        val actual = if (grab == null) emptyList() else xs.drop(1).map { ReaderRuler.dragValue(width, grab, mirrored, it) }
        val expected = doubles(case.getJSONArray("values"))
        assertEquals(expected.size, actual.size, "drag $name: count")
        expected.indices.forEach { assertEquals(expected[it], actual[it], tolerance, "drag $name: value $it") }
    }

    @Test
    fun rifflingMatchesTheFixture() = cases("riffle").forEach { case ->
        val name = case.getString("name")
        val samples = case.getJSONArray("samples").objects().map { it.getDouble("ms") to it.getDouble("cell") }
        var state = ReaderRuler.Riffle(lastCell = samples[0].second)
        var still = state
        val actual = mutableListOf<Pair<Double, Boolean>>()
        samples.drop(1).forEach { (ms, cell) ->
            val step = ReaderRuler.riffle(state, ms, cell)
            state = step.state
            step.sheetTurnsBack?.let { actual.add(ms to it) }
            val reduced = ReaderRuler.riffle(still, ms, cell, reduceMotion = true)
            still = reduced.state
            assertNull(reduced.sheetTurnsBack, "riffle $name: a sheet with reduced motion")
        }
        val expected = case.getJSONArray("sheets").objects().map { it.getDouble("ms") to it.getBoolean("back") }
        assertEquals(expected, actual, "riffle $name")
    }

    @Test
    fun returningToTheOriginMatchesTheFixture() = cases("origin").forEach { case ->
        val name = case.getString("name")
        var here = case.getDouble("start")
        var state = ReaderRuler.Origin()
        val actual = case.getJSONArray("events").objects().map { event ->
            when (val kind = event.getString("kind")) {
                "drag" -> {
                    val to = event.getDouble("to")
                    state = ReaderRuler.dragged(state, here, to)
                    here = to
                    assertNull(ReaderRuler.originPercent(state, here, dragging = true), "origin $name: shown while dragging")
                }
                "page" -> state = ReaderRuler.pageTurned(state)
                "return" -> {
                    here = state.place ?: here
                    state = ReaderRuler.Origin()
                }
                "close" -> state = ReaderRuler.Origin()
                else -> error("origin $name: unknown event $kind")
            }
            ReaderRuler.originPercent(state, here)
        }
        val shown = case.getJSONArray("shown")
        assertEquals(List(shown.length()) { if (shown.isNull(it)) null else shown.getInt(it) }, actual, "origin $name")
    }

    private fun cases(group: String): List<JSONObject> {
        val result = fixture().getJSONObject("cases").getJSONArray(group).objects()
        assertTrue(result.isNotEmpty(), "no $group cases")
        return result
    }

    private fun doubles(array: JSONArray): List<Double> = List(array.length()) { array.getDouble(it) }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun fixture(): JSONObject {
        // Gradle runs host tests from the module directory; walk up so the test
        // also finds the file when run from the repository root.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, "parity/reader_ruler.json"), File(dir, "shared/parity/reader_ruler.json"))) {
                if (candidate.isFile) return JSONObject(candidate.readText())
            }
            dir = dir.parentFile
        }
        error("parity fixture reader_ruler.json not found")
    }
}
