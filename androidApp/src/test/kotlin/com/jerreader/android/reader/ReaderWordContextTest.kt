package com.jerreader.android.reader

import com.jerreader.shared.domain.LanguageCode
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderWordContextTest {
    @Test fun onlyTappedOccurrence() {
        val result = ReaderWordContext.sentence("昨日も図書館へ。今朝は", "図書館", "を出た。風が吹く。", LanguageCode.JAPANESE)
        assertEquals("今朝は図書館を出た。", result)
    }

    @Test fun noHeadingOrNextParagraph() {
        assertEquals("春の朝、ミナは走った。", ReaderWordContext.sentence(
            "第一章　朝の図書館\n春の朝、", "ミナ", "は走った。\n次の段落", LanguageCode.JAPANESE
        ))
    }
}
