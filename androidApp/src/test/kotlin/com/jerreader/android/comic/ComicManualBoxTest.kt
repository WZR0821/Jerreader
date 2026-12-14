package com.jerreader.android.comic

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaPixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComicManualBoxTest {
    @Test
    fun parallelColumnsCannotBeMistakenForOneBrokenRun() {
        assertEquals(true, overlapsColumnRun(0, 150, 6, 125))
        assertEquals(false, overlapsColumnRun(0, 95, 92, 150))
        assertEquals(false, overlapsColumnRun(0, 50, 60, 120))
    }

    @Test
    fun fadedColumnsKeepTheirOrderAndGainOnlyWhiteMargins() {
        val paper = MangaGrayImage(32, 100, 210)
        for (y in 0 until 100) {
            paper[y * 32 + 6] = 150
            paper[y * 32 + 24] = 180
        }
        val restored = checkNotNull(paper.fadedCaption())
        assertEquals(48, restored.width)
        assertEquals(116, restored.height)
        assertEquals(255, restored[0])
        assertEquals(0, restored[8 * 48 + 14])
        assertEquals(141, restored[8 * 48 + 32])
        assertEquals(150, paper[6])
        assertNull(MangaGrayImage(40, 40, 210).fadedCaption())
        assertNull(MangaGrayImage(40, 40, 255).fadedCaption())
    }

    @Test
    fun zoomAndReverseDirectionPreserveBothEnds() {
        val size = Size(200f, 400f)
        val a = Offset(0.125f, 0.25f)
        val b = Offset(0.15625f, 0.5f)
        assertNull(draggedComicBox(a, b, size, 1f))
        val expected = ComicUnitRect(0.125, 0.25, 0.03125, 0.25)
        assertEquals(expected, draggedComicBox(a, b, size, 2f))
        assertEquals(expected, draggedComicBox(b, a, size, 2f))
        assertEquals(MangaPixelRect(40, 80, 49, 159), expected.manualPixels(320, 320))
    }

    @Test
    fun aBoxAtThePageEdgeNeverAddsANeighbouringPixel() {
        val clipped = ComicUnitRect(-0.25, 0.75, 0.5, 0.5).clippedToPage()!!
        assertEquals(MangaPixelRect(0, 75, 24, 99), clipped.manualPixels(100, 100))
        assertNull(ComicUnitRect(1.0, 0.0, 0.1, 0.1).clippedToPage())
        assertNull(ComicUnitRect(0.1, 0.1, 0.0, 0.2).clippedToPage())
        assertNull(ComicUnitRect(0.0, Double.NaN, 0.2, 0.2).clippedToPage())
    }
}
