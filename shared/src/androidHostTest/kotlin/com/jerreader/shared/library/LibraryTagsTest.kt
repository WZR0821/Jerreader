package com.jerreader.shared.library

import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryTagsTest {
    @Test
    fun splitsAtEveryCommaStyleAndNewLine() {
        assertEquals(listOf("小说", "日语", "N2", "旧书"), splitLibraryTags("小说、日语, N2，旧书"))
        assertEquals(listOf("a", "b", "c"), splitLibraryTags(" a\nb、、 c "))
    }

    @Test
    fun blankInputGivesNoTags() {
        assertEquals(emptyList(), splitLibraryTags(" 、， , \n"))
    }
}
