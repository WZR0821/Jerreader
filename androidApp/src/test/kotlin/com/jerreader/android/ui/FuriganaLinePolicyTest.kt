package com.jerreader.android.ui

import android.text.Layout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FuriganaLinePolicyTest {
    @Test fun preservesLineBreaksAndOnlyJustifiesCjkOnAndroid15AndLater() {
        for (sdk in listOf(24, 25, 26, 28, 29, 34, 35, 36)) {
            val japanese = furiganaLinePolicy(cjk = true, sdk = sdk)
            val latin = furiganaLinePolicy(cjk = false, sdk = sdk)
            assertEquals(Layout.BREAK_STRATEGY_SIMPLE, japanese.breakStrategy)
            assertEquals(Layout.BREAK_STRATEGY_HIGH_QUALITY, latin.breakStrategy)
            assertEquals(sdk >= 35, japanese.interCharacter)
            assertFalse(latin.interCharacter)
        }
    }
}
