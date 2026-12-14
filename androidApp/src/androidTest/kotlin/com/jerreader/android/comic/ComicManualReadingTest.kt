package com.jerreader.android.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicManualReadingTest {
    @Test
    fun noLocatorCanReadTheOriginalCropWithoutBorrowingTheNextCaption() = runBlocking {
        val reader = MangaPageTextReader("en")
        val page = Bitmap.createBitmap(900, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page)
        val box = ComicUnitRect(0.0, 0.0, 0.5, 0.5)
        try {
            canvas.drawColor(Color.WHITE)
            // No locator target in the analysis. Put readable ink in the original only.
            reader.prepare(0, page)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 88f
                color = Color.BLACK
            }
            canvas.drawText("OTHER", 500f, 140f, paint)
            assertTrue(reader.read(0, box, original = page) is MangaReadOutcome.Unreadable)
            canvas.drawText("BOOK", 60f, 140f, paint)
            val result = reader.read(0, box, original = page) as MangaReadOutcome.Found
            assertEquals("BOOK", result.block.text.uppercase().trim())
            assertEquals(box, result.block.bounds)
            assertTrue(result.block.isManual)
        } finally {
            reader.close()
            page.recycle()
        }
    }
}
