package com.jerreader.shared.parity

import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaPageAnalysis
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextLocation
import com.jerreader.shared.manga.MangaTextLocator
import com.jerreader.shared.manga.MangaPixelRect
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real-page parity of the comic geometry (2.6.0): the Swift rules and their
 * Kotlin port must find the same blocks on the same pixels.
 *
 * Skipped unless the environment variable `JERREADER_MANGA_REAL_PAGES` names a
 * directory holding, for each page, `<id>.gray` (the grey page the Swift
 * geometry analysed: width x height bytes, row-major) and `<id>.json` (that
 * width and height, the language flags and what the Swift geometry found:
 * `pageTextBlocks`, `marginFurniture`, `liveArea`, `pageDarkBlocks` of the
 * inverted page, with each block's layout and text likeness). The files come
 * from the evaluation tool and are never part of the repository: they are
 * made of book pages.
 *
 * Every difference is printed and written to `kotlin-summary.txt` in that
 * directory; the test fails when there is one.
 */
class MangaTextRealPageParityTest {
    private val epsilon = 1e-6

    @Test
    fun realPagesMatchSwift() {
        val path = System.getenv("JERREADER_MANGA_REAL_PAGES")
        if (path.isNullOrBlank()) {
            println("manga-real-pages: JERREADER_MANGA_REAL_PAGES not set, skipped")
            return
        }
        val dir = File(path)
        assertTrue(dir.isDirectory, "JERREADER_MANGA_REAL_PAGES is not a directory")
        val ids = dir.listFiles { file -> file.extension == "json" }.orEmpty().map { it.nameWithoutExtension }.sorted()
        assertTrue(ids.isNotEmpty(), "no page exports in JERREADER_MANGA_REAL_PAGES")

        val summary = StringBuilder()
        var matching = 0
        val failing = ArrayList<String>()
        for (id in ids) {
            val differences = ArrayList<String>()
            try {
                comparePage(dir, id, differences)
            } catch (error: Throwable) {
                differences.add("exception ${error::class.simpleName}: ${error.message}")
            }
            if (differences.isEmpty()) {
                matching += 1
            } else {
                failing.add(id)
                summary.append("== $id: ${differences.size} difference(s)\n")
                for (line in differences.take(40)) summary.append("   ").append(line).append('\n')
                if (differences.size > 40) summary.append("   ... ${differences.size - 40} more\n")
            }
        }
        val header = "manga-real-pages: $matching of ${ids.size} pages match Swift block for block" +
            if (failing.isEmpty()) "" else "; differ: ${failing.joinToString(" ")}"
        println(header)
        if (summary.isNotEmpty()) println(summary)
        File(dir, "kotlin-summary.txt").writeText(header + "\n" + summary)
        assertTrue(failing.isEmpty(), header + "\n" + summary.toString().take(6000))
    }

    private fun comparePage(dir: File, id: String, diffs: MutableList<String>) {
        val json = JSONObject(File(dir, "$id.json").readText())
        val width = json.getInt("width")
        val height = json.getInt("height")
        val image = MangaGrayImage(width, height, File(dir, "$id.gray").readBytes())
        val detectsFurigana = json.getBoolean("detectsFurigana")
        val allowsVertical = json.getBoolean("allowsVertical")
        val analysis = MangaPageAnalysis(image)

        // The analysis itself first: a difference here explains the rest.
        eq(diffs, "paperWhite", analysis.paperWhite, json.getInt("paperWhite"))
        eq(diffs, "whiteThreshold", analysis.whiteThreshold, json.getInt("whiteThreshold"))
        eq(diffs, "inkThreshold", analysis.inkThreshold, json.getInt("inkThreshold"))
        eq(diffs, "inkBlobCount", analysis.inkBlobs.size, json.getInt("inkBlobCount"))
        eq(diffs, "whiteBlobCount", analysis.whiteBlobs.size, json.getInt("whiteBlobCount"))

        val blocks = MangaTextLocator.pageTextBlocks(analysis, detectsFurigana, allowsVertical)
        compareBlocks(diffs, "block", analysis, blocks, json.getJSONArray("blocks"))

        eq(diffs, "liveArea", rect(MangaTextLocator.liveArea(analysis)), json.getJSONArray("live").ints())
        eq(diffs, "marginFurniture", MangaTextLocator.marginFurniture(analysis, blocks), json.getJSONArray("margin").booleans())

        val inverted = MangaPageAnalysis(image.inverted())
        val dark = MangaTextLocator.pageDarkBlocks(inverted, detectsFurigana, allowsVertical)
        compareBlocks(diffs, "dark", inverted, dark, json.getJSONArray("dark"))
    }

    private fun compareBlocks(
        diffs: MutableList<String>,
        name: String,
        analysis: MangaPageAnalysis,
        found: List<MangaTextLocation>,
        expected: JSONArray
    ) {
        if (found.size != expected.length()) {
            diffs.add(
                "$name count ${found.size}, Swift ${expected.length()}; Kotlin " +
                    found.map { "${it.source.rawValue}${rect(it.textBounds)}" } +
                    ", Swift " + List(expected.length()) {
                        val block = expected.getJSONObject(it)
                        "${block.getString("source")}${block.getJSONArray("textBounds").ints()}"
                    }
            )
        }
        for (index in 0 until minOf(found.size, expected.length())) {
            compareBlock("$name ${index + 1}", diffs, analysis, found[index], expected.getJSONObject(index))
        }
    }

    private fun compareBlock(
        label: String,
        diffs: MutableList<String>,
        analysis: MangaPageAnalysis,
        block: MangaTextLocation,
        swift: JSONObject
    ) {
        eq(diffs, "$label source", block.source.rawValue, swift.getString("source"))
        eq(diffs, "$label bounds", rect(block.bounds), swift.getJSONArray("bounds").ints())
        eq(diffs, "$label textBounds", rect(block.textBounds), swift.getJSONArray("textBounds").ints())
        eq(diffs, "$label isInverted", block.isInverted, swift.getBoolean("isInverted"))
        eq(diffs, "$label foundOnPage", block.foundOnPage, swift.getBoolean("foundOnPage"))
        eq(diffs, "$label isVertical", block.layout.isVertical, swift.getBoolean("isVertical"))
        near(diffs, "$label glyphSize", block.layout.glyphSize, swift.getDouble("glyphSize"))
        val centers = swift.getJSONArray("lineCenters").doubles()
        if (block.layout.lineCenters.size != centers.size ||
            block.layout.lineCenters.indices.any { !close(block.layout.lineCenters[it], centers[it]) }
        ) {
            diffs.add("$label lineCenters ${block.layout.lineCenters}, Swift $centers")
        }
        eq(diffs, "$label furiganaIDs", block.layout.furiganaIDs.sorted(), swift.getJSONArray("furiganaIDs").ints())
        eq(diffs, "$label inkIDs", block.inkIDs, swift.getJSONArray("inkIDs").ints())
        eq(diffs, "$label lineCount", MangaTextLocator.textLines(analysis, block).size, swift.getInt("lineCount"))

        val likeness = MangaTextLocator.textLikeness(analysis, block.glyphIDs, block.layout)
        val swiftLikeness = swift.getJSONObject("likeness")
        eq(diffs, "$label goodCells", likeness.goodCells, swiftLikeness.getInt("goodCells"))
        eq(diffs, "$label cells", likeness.cells, swiftLikeness.getInt("cells"))
        eq(diffs, "$label largeCells", likeness.largeCells, swiftLikeness.getInt("largeCells"))
        near(diffs, "$label foreignInk", likeness.foreignInk, swiftLikeness.getDouble("foreignInk"))
        near(diffs, "$label paper", likeness.paper, swiftLikeness.getDouble("paper"))

        val region = block.region
        val swiftRegion = swift.optJSONObject("region")
        if (region == null || swiftRegion == null) {
            eq(diffs, "$label region present", region != null, swiftRegion != null)
            return
        }
        eq(diffs, "$label region.label", region.label, swiftRegion.getInt("label"))
        eq(diffs, "$label region.bounds", rect(region.bounds), swiftRegion.getJSONArray("bounds").ints())
        eq(diffs, "$label region.whiteArea", region.whiteArea, swiftRegion.getInt("whiteArea"))
        eq(diffs, "$label region.enclosedArea", region.enclosedArea, swiftRegion.getInt("enclosedArea"))
        eq(diffs, "$label region.nestedWhite", region.nestedWhite, swiftRegion.getInt("nestedWhite"))
        eq(diffs, "$label region.inkArea", region.inkArea, swiftRegion.getInt("inkArea"))
        eq(diffs, "$label region.inkCount", region.inkIDs.size, swiftRegion.getInt("inkCount"))
        eq(diffs, "$label region.enclosedTrue", region.enclosed.count { it }, swiftRegion.getInt("enclosedTrue"))
        // FNV-1a over the outline mask, as the exporter computes it.
        var hash = -3750763034362895579L // 0xcbf29ce484222325
        for (flag in region.enclosed) {
            hash = (hash xor (if (flag) 1L else 0L)) * 0x100000001b3L
        }
        eq(diffs, "$label region.enclosedHash", java.lang.Long.toUnsignedString(hash), swiftRegion.getString("enclosedHash"))
    }

    private fun rect(r: MangaPixelRect): List<Int> = listOf(r.minX, r.minY, r.maxX, r.maxY)

    private fun close(a: Double, b: Double): Boolean = abs(a - b) <= epsilon * max(1.0, max(abs(a), abs(b)))

    private fun near(diffs: MutableList<String>, what: String, actual: Double, expected: Double) {
        if (!close(actual, expected)) diffs.add("$what $actual, Swift $expected")
    }

    private fun <T> eq(diffs: MutableList<String>, what: String, actual: T, expected: T) {
        if (actual != expected) {
            val a = actual.toString()
            val e = expected.toString()
            diffs.add("$what ${if (a.length > 300) a.take(300) + "..." else a}, Swift ${if (e.length > 300) e.take(300) + "..." else e}")
        }
    }

    private fun JSONArray.ints(): List<Int> = List(length()) { getInt(it) }

    private fun JSONArray.doubles(): List<Double> = List(length()) { getDouble(it) }

    private fun JSONArray.booleans(): List<Boolean> = List(length()) { getBoolean(it) }
}
