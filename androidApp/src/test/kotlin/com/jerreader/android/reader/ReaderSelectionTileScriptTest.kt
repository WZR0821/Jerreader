package com.jerreader.android.reader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The page-side tile merge must stay the exact script iOS tests in
 * JavaScriptCore against shared/parity/selection_tiles.json (host-test suite
 * `selection-tiles`); the Kotlin twin, ReaderSelectionRectMerger, runs the
 * same cases in SelectionTilesParityTest.
 */
class ReaderSelectionTileScriptTest {

    @Test
    fun tileScriptIsTheSameSourceAsIos() {
        assertEquals(iosScript("source"), ReaderSelectionTileScript.SOURCE)
    }

    /** 2.5.0: the SVG painter both platforms draw the selection outline with. */
    @Test
    fun paintScriptIsTheSameSourceAsIos() {
        assertEquals(iosScript("paintSource"), ReaderSelectionTileScript.PAINT_SOURCE)
    }

    @Test
    fun scriptsCanBeSplicedIntoKotlinTemplates() {
        for (
            script in listOf(
                ReaderSelectionTileScript.SOURCE,
                ReaderSelectionTileScript.PAINT_SOURCE,
                ReaderSelectionTileScript.DOM_SOURCE
            )
        ) {
            assertFalse(script.contains('$'))
            assertFalse(script.contains("\"\"\""))
        }
        assertTrue(ReaderSelectionTileScript.ALL.contains("function jerreaderSelectionTiles("))
        // 2.5.0: the outline, its SVG path data and the pairing both share.
        assertTrue(ReaderSelectionTileScript.SOURCE.contains("function jerreaderSelectionOutline("))
        assertTrue(ReaderSelectionTileScript.SOURCE.contains("function jerreaderOutlinePathData("))
        assertTrue(ReaderSelectionTileScript.SOURCE.contains("function jerreaderSelectionPairAnnotations("))
        assertTrue(ReaderSelectionTileScript.ALL.contains("function jerreaderSelectionGeometry("))
        assertTrue(ReaderSelectionTileScript.ALL.contains("function jerreaderSelectionIsVertical("))
        // The page overlays paint the outline and still hand the tiles back.
        assertTrue(ReaderSelectionTileScript.ALL.contains("function jerreaderSelectionShapes("))
        assertTrue(ReaderSelectionTileScript.ALL.contains("function jerreaderSelectionMeasure("))
        assertTrue(ReaderSelectionTileScript.ALL.contains("function jerreaderPaintSelectionOutline("))
        // Android measures off-screen boxes too: pages keep a sentence's halves apart.
        assertTrue(ReaderSelectionTileScript.ALL.contains("function jerreaderSelectionPages("))
        assertTrue(
            ReaderSelectionTileScript.DOM_SOURCE.contains(
                "return { pageExtent: width, pageOrigin: anchor.getBoundingClientRect().left };"
            )
        )
    }

    /**
     * The painter must survive ReadiumCSS: an svg is sized like an image by
     * before.css and blended with multiply in sepia by after.css, so every
     * declaration is inline and !important, and an XHTML page needs the SVG
     * namespace (a plain createElement('svg') draws nothing there).
     */
    @Test
    fun painterOutranksReadiumThemeRules() {
        val paint = ReaderSelectionTileScript.PAINT_SOURCE
        assertTrue(paint.contains("document.createElementNS(NS, 'svg')"))
        assertTrue(paint.contains("document.createElementNS(NS, 'path')"))
        assertTrue(paint.contains("const NS = 'http://www.w3.org/2000/svg';"))
        assertTrue(paint.contains("' !important;'"))
        for (
            declaration in listOf(
                "'position', 'absolute'", "'overflow', 'visible'", "'max-width', 'none'",
                "'max-height', 'none'", "'mix-blend-mode', 'normal'", "'pointer-events', 'none'",
                "'fill',", "'stroke',", "'stroke-width',"
            )
        ) {
            assertTrue("missing $declaration", paint.contains(declaration))
        }
        // The outline is drawn from the path data the parity cases check.
        assertTrue(paint.contains("jerreaderOutlinePathData([ring], -left, -top)"))
        assertFalse("no text in the drawing", paint.contains("createTextNode"))
        assertFalse(paint.contains("document.createElement('svg')"))
    }

    /** A `static let <name> = #\"\"\"` script in ReaderSelectionTileScript.swift, as Swift reads it. */
    private fun iosScript(name: String): String {
        val swift = repositoryFile("Jerreader/Features/Reader/ReaderSelectionTileScript.swift").readText()
        val opening = "static let $name = #\"\"\"\n"
        val closing = "\n    \"\"\"#"
        val start = swift.indexOf(opening)
        assertTrue("iOS script $name not found", start >= 0)
        val body = swift.substring(start + opening.length, swift.indexOf(closing, start))
        // A Swift multi-line literal drops the closing delimiter's indentation
        // (four spaces) from every line.
        return body.lines().joinToString("\n") { line ->
            if (line.isBlank()) "" else line.removePrefix("    ")
        }
    }

    private fun repositoryFile(path: String): File {
        // Gradle runs unit tests from the module directory; walk up to the repository.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, path)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$path not found above ${File("").absolutePath}")
    }
}
