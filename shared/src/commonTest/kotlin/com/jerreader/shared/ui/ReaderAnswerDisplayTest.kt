package com.jerreader.shared.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class ReaderAnswerDisplayTest {
    @Test fun markupAndStreamingText() {
        val result = readerAnswerDisplay("## 语法\n- **話** 2 * 3\n**未完")
        assertEquals("语法\n• 話 2 * 3\n**未完", result.text)
        assertEquals(listOf(0 to 2, 5 to 6), result.spanStyles.map { it.start to it.end })
    }
}
