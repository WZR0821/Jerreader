package com.jerreader.android.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 拍照导入 (2.10.0 R6 T3): the two switches default as the design says, same as iOS testTheTwoSwitchesDefaultAsTheDesignSays. */
class PhotoScanSwitchesDefaultTest {
    @Test
    fun localFlattenIsOnAndCloudAssistIsOffUntilDisclosed() {
        val defaults = AndroidAppPreferences()
        assertTrue(defaults.photoScanLocalModelFlatten)
        assertFalse(defaults.photoScanCloudAssist)
        assertFalse(defaults.photoScanCloudAssistDisclosed)
    }
}
