package com.jerreader.shared.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JerreaderGlassTests {
    @Test
    fun theLevelFollowsTheApiLevel() {
        assertEquals(GlassLevel.Flat, glassLevelFor(24, highContrastText = false))
        assertEquals(GlassLevel.Flat, glassLevelFor(30, highContrastText = false))
        assertEquals(GlassLevel.Blur, glassLevelFor(31, highContrastText = false))
        assertEquals(GlassLevel.Blur, glassLevelFor(32, highContrastText = false))
        assertEquals(GlassLevel.Refract, glassLevelFor(33, highContrastText = false))
        assertEquals(GlassLevel.Refract, glassLevelFor(36, highContrastText = false))
    }

    @Test
    fun highContrastTextTakesTheSolidColourOnEveryApiLevel() {
        for (sdk in listOf(24, 31, 33, 36)) {
            assertEquals(GlassLevel.Opaque, glassLevelFor(sdk, highContrastText = true))
        }
    }

    @Test
    fun everyStyleKeepsTheTextReadable() {
        for (role in GlassRole.entries) {
            for (dark in listOf(false, true)) {
                val style = GlassStyles.of(role, dark)
                // Less see-through than the tint the blur sits under, never fully clear.
                assertTrue(style.tintAlpha in 0.5f..0.9f, "$role dark=$dark tint ${style.tintAlpha}")
                assertTrue(style.flatAlpha in 0.85f..0.97f, "$role dark=$dark flat ${style.flatAlpha}")
                assertTrue(style.flatAlpha > style.tintAlpha)
                // The old bars were 0.92: the flat bar is a little more see-through.
                if (role == GlassRole.Bar) assertTrue(style.flatAlpha < 0.92f)
                assertTrue(style.blur.value > 0f)
            }
        }
    }

    @Test
    fun barsDoNotRefract() {
        assertEquals(0f, GlassStyles.of(GlassRole.Bar, dark = false).lensAmount.value)
        assertEquals(0f, GlassStyles.of(GlassRole.Bar, dark = true).lensAmount.value)
        assertTrue(GlassStyles.of(GlassRole.Card, dark = false).lensAmount.value > 0f)
    }
}
