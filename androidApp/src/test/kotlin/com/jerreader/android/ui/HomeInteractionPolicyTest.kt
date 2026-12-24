package com.jerreader.android.ui

import android.accessibilityservice.AccessibilityServiceInfo
import org.junit.Assert.*
import org.junit.Test

class HomeInteractionPolicyTest {
    @Test fun originalLeafKeepsItsAspectAtBothEndsAndHalfway() {
        for (w in listOf(452f, 766f, 1080f, 2340f)) {
            val h = deskLeafHeight(452, 548, w)
            assertEquals(w / 452f, h / 548f, 0.00001f)
        }
        assertTrue(deskLeafHeight(452, 548, 1080f) < 2340f)
        assertTrue(deskLeafHeight(452, 548, 2340f) > 1080f)
    }

    @Test fun ordinaryServicesDoNotDisableCollapse() {
        val ordinary = listOf(AccessibilityServiceInfo.FEEDBACK_GENERIC to 0)
        assertTrue(canCollapseDock(false, false, ordinary))
        assertFalse(canCollapseDock(true, false, ordinary))
        assertFalse(canCollapseDock(false, true, ordinary))
        assertFalse(canCollapseDock(false, false, ordinary + (AccessibilityServiceInfo.FEEDBACK_SPOKEN to 0)))
        assertFalse(canCollapseDock(false, false, ordinary + (0 to AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS)))
        assertFalse(canCollapseDock(false, false, ordinary + (0 to AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE)))
    }

    @Test fun rotationResizeAppearanceAndTurningDiscardTheEntryPage() {
        fun image() = DeskReturnImage(Any(), 1080, 2340, 16)
        for ((w, h, night) in listOf(Triple(2340, 1080, 16), Triple(720, 2340, 16), Triple(1080, 2340, 32))) {
            val saved = image()
            assertTrue(saved.validate(1080, 2340, 16))
            assertFalse(saved.validate(w, h, night))
            assertNull(saved.value)
            assertFalse(saved.validate(1080, 2340, 16))
        }
        val turned = image()
        turned.discard()
        assertNull(turned.value)
    }
}
