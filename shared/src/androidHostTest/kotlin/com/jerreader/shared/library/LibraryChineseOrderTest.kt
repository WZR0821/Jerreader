package com.jerreader.shared.library

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryChineseOrderTest {
    @Test fun simplifiedChineseShelf() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            val input = listOf("随笔", "教材", "小说", "あさ", "カメラ", "Apple", "Zebra", "第2卷", "第10卷")
            assertEquals(
                listOf("第2卷", "第10卷", "教材", "随笔", "小说", "Apple", "Zebra", "あさ", "カメラ"),
                input.sortedWith(LibraryNaturalOrder)
            )
        } finally {
            Locale.setDefault(previous)
        }
    }
}
