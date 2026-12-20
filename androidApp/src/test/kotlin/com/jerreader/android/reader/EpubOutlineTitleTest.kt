package com.jerreader.android.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class EpubOutlineTitleTest {
    @Test
    fun activeOutlineRowReplacesRepeatedBookName() {
        assertEquals("第五章", EpubOutline.displayTitle(" 第五章 ", "白夜行"))
        assertEquals("第五章", EpubOutline.displayTitle("第五章", "5"))
    }

    @Test
    fun unreadableOrMissingOutlineKeepsTheReaderTitle() {
        assertEquals("序章", EpubOutline.displayTitle("  ", "序章"))
        assertEquals("表紙", EpubOutline.displayTitle(null, "表紙"))
    }
}
