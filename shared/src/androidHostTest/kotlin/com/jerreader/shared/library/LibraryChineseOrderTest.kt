package com.jerreader.shared.library

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryChineseOrderTest {
    @Test fun archivePageNumbersDoNotChangeWithTheShelfLocale() {
        val previous = Locale.getDefault()
        val pages = listOf("表紙.png", "ページ10.jpg", "ページ2.jpg")
        try {
            for (locale in listOf(Locale.SIMPLIFIED_CHINESE, Locale.JAPAN, Locale.US)) {
                Locale.setDefault(locale)
                assertEquals(
                    listOf("ページ2.jpg", "ページ10.jpg", "表紙.png"),
                    pages.sortedWith(Comparator(LibraryNaturalOrder::comparePathComponent))
                )
            }
        } finally {
            Locale.setDefault(previous)
        }
    }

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
