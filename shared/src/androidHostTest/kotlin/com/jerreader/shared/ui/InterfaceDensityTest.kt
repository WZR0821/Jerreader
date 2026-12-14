package com.jerreader.shared.ui

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InterfaceDensityTest {
    private fun near(expected: Float, actual: Float) = assertTrue(abs(expected - actual) < 0.0005f, "expected $expected, was $actual")

    @Test
    fun portraitPhonesGetWidthOver430() {
        near(2.5116f, jerreaderInterfaceDensity(1080, 2340, 2.75f))
        near(2.8047f, jerreaderInterfaceDensity(1206, 2622, 3.0f))
    }

    @Test
    fun landscapeKeepsTheSystemDensity() {
        assertEquals(2.75f, jerreaderInterfaceDensity(2340, 1080, 2.75f))
    }

    @Test
    fun tabletsWiderThan600DpKeepTheSystemDensity() {
        assertEquals(2.0f, jerreaderInterfaceDensity(1600, 2560, 2.0f))
    }

    @Test
    fun switchedOffKeepsTheSystemDensity() {
        assertEquals(2.75f, jerreaderInterfaceDensity(1080, 2340, 2.75f, enabled = false))
    }

    @Test
    fun unknownSizesKeepTheSystemDensity() {
        assertEquals(2.75f, jerreaderInterfaceDensity(0, 0, 2.75f))
    }
}
