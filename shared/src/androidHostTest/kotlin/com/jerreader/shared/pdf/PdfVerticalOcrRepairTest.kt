package com.jerreader.shared.pdf

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.7.0 SPEC 3.2 on Android: [PdfVerticalOcrRepair] on what ML Kit read of
 * two 2.7.0 evaluation pages on the emulator (the `-mlkit.json` files under `resources/pdf`,
 * synthetic pages with self-written text; the expected columns come from the
 * offline prototype the rules were tuned with), and on small made-up pages.
 */
class PdfVerticalOcrRepairTest {
    @Test
    fun heavyRubyPageMatchesThePrototype() = assertMatchesFixture("v-em40-r3-mlkit.json")

    @Test
    fun twoPageSpreadMatchesThePrototype() = assertMatchesFixture("s-em28-r2-mlkit.json")

    @Test
    fun rubyIsDroppedAColumnCutInTwoIsJoinedAndAStrayMarkTrimmed() {
        val lines = listOf(
            // One column read as two lines; a 1 before a kanji; a mark after the last character with no confidence.
            vertical("今日は1", glyphs(300.0, 100.0, "今日は1")),
            vertical(
                "人。、",
                listOf(
                    symbol("人", 300.0, 180.0, 200.0),
                    symbol("。", 300.0, 200.0, 210.0, 0.5),
                    symbol("、", 300.0, 212.0, 214.0, 0.03)
                )
            ),
            // Its ruby, narrow, a little right of it: read as a column of its own.
            vertical("きょう", glyphs(317.0, 100.0, "きょう", width = 12.0, height = 10.0)),
            vertical("明日も晴れる", glyphs(250.0, 100.0, "明日も晴れる")),
            // A folio read across: left as read.
            PdfOcrRecognizedLine("12", 190.0, 560.0, 210.0, 575.0, 0.0, glyphs(200.0, 560.0, "12"))
        )
        val result = assertNotNull(PdfVerticalOcrRepair.repair(lines, 400, 600))
        assertEquals(2, result.columnCount)
        assertEquals(3, result.rubyDropped)
        assertEquals(0, result.strayDropped)
        assertEquals(0.0, result.skewDegrees)
        assertEquals(20.0, result.em)
        assertEquals(listOf("今日は一人。", "明日も晴れる", "12"), result.lines.map { it.text })
        val first = result.lines[0]
        assertClose(PdfOcrLine("今日は一人。", 290.0 / 400, 100.0 / 600, 20.0 / 400, 110.0 / 600), first)
        assertClose(PdfOcrLine("明日も晴れる", 240.0 / 400, 100.0 / 600, 20.0 / 400, 120.0 / 600), result.lines[1])
    }

    @Test
    fun aPageWithoutVerticalLinesOrWithoutCharactersIsLeftAlone() {
        val horizontal = PdfOcrRecognizedLine("横書きの行です", 10.0, 10.0, 150.0, 30.0, 0.0, glyphs(80.0, 10.0, "横書きの行です"))
        assertNull(PdfVerticalOcrRepair.repair(List(3) { horizontal }, 400, 600))
        val withCharacters = vertical("明日も晴れるでしょう", glyphs(250.0, 100.0, "明日も晴れるでしょう"))
        val without = vertical("今日は雨が降りました", emptyList())
        assertNull(PdfVerticalOcrRepair.repair(listOf(withCharacters, without), 400, 600))
        assertNotNull(PdfVerticalOcrRepair.repair(listOf(withCharacters, withCharacters.copy(left = 190.0, right = 210.0, symbols = glyphs(200.0, 100.0, "今日は雨が降りました"))), 400, 600))
    }

    @Test
    fun aOneBeforeAKanjiIsTheKanjiOne() {
        assertEquals("一人で一枚", PdfVerticalOcrRepair.repairedOne("1人で１枚"))
        assertEquals("第21話とA1号", PdfVerticalOcrRepair.repairedOne("第21話とA1号"))
        assertEquals("ページ1", PdfVerticalOcrRepair.repairedOne("ページ1"))
    }

    // region helpers

    private fun symbol(text: String, centerX: Double, top: Double, bottom: Double, confidence: Double = 0.8, width: Double = 20.0) =
        PdfOcrSymbol(text, centerX - width / 2, top, centerX + width / 2, bottom, confidence)

    /** One symbol per character down a column centred on [centerX], [height] apart from [top]. */
    private fun glyphs(centerX: Double, top: Double, text: String, width: Double = 20.0, height: Double = 20.0): List<PdfOcrSymbol> =
        text.map { it.toString() }.mapIndexed { index, character ->
            symbol(character, centerX, top + index * height, top + (index + 1) * height, width = width)
        }

    private fun vertical(text: String, symbols: List<PdfOcrSymbol>): PdfOcrRecognizedLine {
        val left = symbols.minOfOrNull { it.left } ?: 240.0
        val right = symbols.maxOfOrNull { it.right } ?: 260.0
        val top = symbols.minOfOrNull { it.top } ?: 100.0
        val bottom = symbols.maxOfOrNull { it.bottom } ?: 300.0
        return PdfOcrRecognizedLine(text, left, top, right, bottom, 90.0, symbols)
    }

    private fun assertClose(expected: PdfOcrLine, actual: PdfOcrLine) {
        assertEquals(expected.text, actual.text)
        for ((name, pair) in listOf(
            "left" to (expected.left to actual.left), "top" to (expected.top to actual.top),
            "width" to (expected.width to actual.width), "height" to (expected.height to actual.height)
        )) {
            assertTrue(abs(pair.first - pair.second) < 1e-9, "${expected.text}: $name ${pair.second}, expected ${pair.first}")
        }
    }

    private fun assertMatchesFixture(name: String) {
        val json = fixture(name)
        val lines = json.getJSONArray("lines").objects().map { line ->
            val box = line.getJSONArray("b")
            PdfOcrRecognizedLine(
                text = line.getString("t"),
                left = box.getDouble(0),
                top = box.getDouble(1),
                right = box.getDouble(2),
                bottom = box.getDouble(3),
                angle = line.getDouble("a"),
                symbols = line.getJSONArray("sy").arrays().map { symbol ->
                    PdfOcrSymbol(
                        text = symbol.getString(0),
                        left = symbol.getDouble(1),
                        top = symbol.getDouble(2),
                        right = symbol.getDouble(3),
                        bottom = symbol.getDouble(4),
                        confidence = symbol.getDouble(5)
                    )
                }
            )
        }
        val expect = json.getJSONObject("expect")
        val result = assertNotNull(PdfVerticalOcrRepair.repair(lines, json.getInt("width"), json.getInt("height")), name)
        assertEquals(expect.getInt("columns"), result.columnCount, "$name columns")
        assertEquals(expect.getInt("ruby"), result.rubyDropped, "$name ruby")
        assertEquals(expect.getInt("stray"), result.strayDropped, "$name stray")
        assertTrue(abs(expect.getDouble("skew") - result.skewDegrees) < 1e-9, "$name skew ${result.skewDegrees}")
        assertTrue(abs(expect.getDouble("em") - result.em) < 1e-9, "$name em ${result.em}")
        val expected = expect.getJSONArray("lines").objects().map { line ->
            val box = line.getJSONArray("box")
            PdfOcrLine(line.getString("t"), box.getDouble(0), box.getDouble(1), box.getDouble(2), box.getDouble(3))
        }
        assertEquals(expected.map { it.text }, result.lines.map { it.text }, "$name texts")
        expected.zip(result.lines).forEach { (lhs, rhs) -> assertClose(lhs, rhs) }
    }

    private fun fixture(name: String): JSONObject {
        javaClass.classLoader?.getResourceAsStream("pdf/$name")?.use { return JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
        // Gradle runs host tests from the module directory; walk up so the file is found from the repository root too.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(
                File(dir, "src/androidHostTest/resources/pdf/$name"),
                File(dir, "shared/src/androidHostTest/resources/pdf/$name")
            )) {
                if (candidate.isFile) return JSONObject(candidate.readText())
            }
            dir = dir.parentFile
        }
        error("fixture pdf/$name not found above ${File("").absolutePath}")
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun JSONArray.arrays(): List<JSONArray> = List(length()) { getJSONArray(it) }

    // endregion
}
