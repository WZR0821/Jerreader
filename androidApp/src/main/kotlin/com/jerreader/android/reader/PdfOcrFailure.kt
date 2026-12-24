package com.jerreader.android.reader

/** Why a PDF page tapped for translation could not be read; 阅读器提示 says [message], iOS `PDFReaderHost`'s words. */
internal enum class PdfOcrFailure(val message: String) {
    PAGE_UNREADABLE("无法读取这一页，请重新打开 PDF 后再试。"),
    IMAGE_FAILED("无法生成这一页的 OCR 图像。"),
    RECOGNITION_FAILED("本页文字识别失败，请稍后重试。"),
    TEXT_NOT_LOCATED("无法定位识别到的文字，请重新点击。")
}
