package com.jerreader.shared.ui

import androidx.compose.ui.geometry.Offset
import com.jerreader.shared.library.LibraryBook
import kotlin.test.*

class HomeTransferTests {
    @Test fun variableWidthsMenuCutoffAndInterruptions() {
        val books = List(300) { i ->
            LibraryBook("b$i", "合成 $i", null, "ja", "$i.epub", null, "fixture-$i", 10, 0, 0, null, null, null)
        }
        val art = books.mapIndexed { i, book -> book.id to SpineArt.from(book.fingerprint).copy(pages = 50 + i * 2) }.toMap()
        val slots = ShelfSlot.line(books, 176f, false, art)
        assertTrue(slots.last().width > slots.first().width)
        val ends = slots.map { it.end }
        for (i in listOf(0, 2, 14, 57, 298, 299)) for (time in listOf(150L, 250L, 350L, 500L)) {
            repeat(20) {
                val x = slots[i].center + it / 30f
                val touch = ShelfContact(x, 500, ends)
                touch.update(time, x)
                assertEquals((if (time == 500L) "menu:" else "draw:") + i, touch.end(true, -1))
            }
        }
        val state = HomeTransfer()
        repeat(6) { i ->
            state.start(ShelfOrigin(slots[i], Offset(slots[i].center, 140f)), books.getOrNull(i - 1)?.id, false)
            assertEquals(books[i].id, state.trip?.source?.slot?.book?.id)
            assertEquals(if (i == 0) 110 else 20, state.trip?.delay)
            assertNull(state.hidden)
        }
        state.finish()
        assertNull(state.trip)
        assertNull(state.pending)
        assertTrue(state.pages && state.translation)
        state.start(ShelfOrigin(slots[6], Offset.Zero), books[5].id, true)
        assertNull(state.trip)
    }
}
