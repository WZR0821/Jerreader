package com.jerreader.android.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/** The reasons a PDF page cannot be read say what iOS says for them. */
class PdfOcrFailureTest {
    @Test
    fun eachReasonSaysWhatIosSays() {
        assertEquals(
            mapOf(
                PdfOcrFailure.PAGE_UNREADABLE to "无法读取这一页，请重新打开 PDF 后再试。",
                PdfOcrFailure.IMAGE_FAILED to "无法生成这一页的 OCR 图像。",
                PdfOcrFailure.RECOGNITION_FAILED to "本页文字识别失败，请稍后重试。",
                PdfOcrFailure.TEXT_NOT_LOCATED to "无法定位识别到的文字，请重新点击。"
            ),
            PdfOcrFailure.entries.associateWith { it.message }
        )
    }
}
