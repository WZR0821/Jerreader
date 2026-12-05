package com.jerreader.android.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ReadiumCSS forces `background-color: transparent !important` on every
 * element of a page read on the sepia, night or a coloured paper, sizes every
 * svg like an image and blends it with multiply in sepia. Since 2.5.0 the
 * selection is an SVG outline drawn by `jerreaderPaintSelectionOutline`,
 * which writes every declaration inline and `!important`
 * (`ReaderSelectionTileScriptTest` checks the painter); this is the paint it
 * is handed. `ReaderTapTranslationTest` checks the computed colour in a real
 * WebView.
 */
class SelectionMarkerPaintTest {

    @Test
    fun paintCarriesTheThemeColoursAndTheMarkerStrokeWidth() {
        val paint = selectionOutlinePaintScript(fill = "rgba(1, 2, 3, 0.4)", stroke = "rgba(4, 5, 6, 0.9)")
        assertEquals("{ fill: 'rgba(1, 2, 3, 0.4)', stroke: 'rgba(4, 5, 6, 0.9)', strokeWidth: 0.75 }", paint)
    }

    @Test
    fun paintCanBeSplicedIntoAPageScript() {
        val paint = selectionOutlinePaintScript(fill = "rgba(1, 2, 3, 0.4)", stroke = "rgba(4, 5, 6, 0.9)")
        // An object literal on one line: no newline, backslash or `$`, and its
        // two single-quoted strings are the only quotes in it.
        assertTrue(paint, paint.none { it == '\n' || it == '\\' || it == '"' || it == '$' })
        assertEquals(paint, 4, paint.count { it == '\'' })
        assertTrue(paint, paint.startsWith("{") && paint.endsWith("}"))
    }
}
