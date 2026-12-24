package com.jerreader.shared.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 界面主题 (2.0.1): the accents and the appearance mode. The accents are
 * stored by name and iOS keeps the same nine in the same order, so the order
 * is part of the contract; each has to stay readable on the paper it is drawn
 * on and under the text drawn on it.
 */
class JerreaderThemeTests {

    @Test
    fun accentsKeepTheirStoredNamesAndOrder() {
        assertEquals(
            listOf("OCEAN", "FOREST", "WISTERIA", "AMBER", "BERRY", "TEAL", "TERRACOTTA", "GRAPHITE", "NATIVE"),
            JerreaderAccent.entries.map { it.name }
        )
        assertEquals(
            listOf("玻璃书店", "老图书馆", "紫藤花廊", "老图书馆", "紫藤花廊", "玻璃书店", "老图书馆", "清水展厅", "原生"),
            JerreaderAccent.entries.map { it.title }
        )
        assertEquals(listOf("OCEAN", "AMBER", "WISTERIA", "GRAPHITE", "NATIVE"), JerreaderAccent.visible.map { it.name })
        assertEquals(listOf("OCEAN", "AMBER", "WISTERIA", "AMBER", "WISTERIA", "OCEAN", "AMBER", "GRAPHITE", "NATIVE"),
            JerreaderAccent.entries.map { it.canonical.name })
        assertEquals(StoreTheme.NATIVE, StoreTokens.resolve("unknown"))
        for (dark in listOf(false, true)) {
            assertEquals(5, JerreaderAccent.entries.map { it.hex(dark) }.toSet().size)
        }
    }

    @Test
    fun nativeIsTheDefaultAndOnlyNewRawId() {
        assertEquals("native", JerreaderAccent.NATIVE.storageValue)
        for (dark in listOf(false, true)) {
            val colors = jerreaderColors(JerreaderAccent.NATIVE, dark)
            assertEquals(jerreaderHex(if (dark) 0x2C2C2E else 0xE9E9EE), colors.mutedSurface)
            assertEquals(jerreaderHex(if (dark) 0x06203F else 0xFFFFFF), colors.onAccent)
        }
        assertEquals(JerreaderAccent.NATIVE, JerreaderAccent.fromStorage(null))
        assertEquals(JerreaderAccent.NATIVE, JerreaderAccent.fromStorage("future"))
        for (accent in JerreaderAccent.entries) {
            if (accent != JerreaderAccent.NATIVE) assertEquals(accent.name, accent.storageValue)
            assertEquals(accent, JerreaderAccent.fromStorage(accent.storageValue))
            assertEquals(accent, JerreaderAccent.fromStorage(accent.name))
        }
    }

    @Test
    fun everyAccentReadsOnItsPaperAndUnderItsText() {
        for (accent in JerreaderAccent.entries) for (dark in listOf(false, true)) {
            val colors = jerreaderColors(accent, dark)
            val p = colors.store
            fun check(fg: Color, bg: Color, required: Double = 4.5) {
                assertEquals(1f, fg.alpha)
                assertEquals(1f, bg.alpha)
                val ratio = contrast(fg.toArgb().toLong(), bg.toArgb().toLong())
                assertTrue(ratio >= required, "$accent dark=$dark $fg on $bg = $ratio")
            }
            for (surface in listOf(colors.canvas, colors.paper)) {
                for (text in listOf(p.text, colors.secondaryText, colors.accent, colors.vermilion, colors.jade, colors.gold)) {
                    check(text, surface)
                }
                check(colors.accent, surface, 3.0)
            }
            check(colors.onAccent, colors.accent)
            check(p.paperText, p.homePaper)
            check(p.paperSecondary, p.homePaper)
            p.button.forEach { check(p.buttonText, it) }
            p.label.forEach { check(p.shelfLabelText, it) }
            assertEquals(p.text, jerreaderColors(accent, dark, solid = true).secondaryText)
        }
    }

    @Test
    fun appearanceModeFollowsTheSystemOnlyWhenAskedTo() {
        assertTrue(JerreaderAppearanceMode.SYSTEM.isDark(systemDark = true))
        assertFalse(JerreaderAppearanceMode.SYSTEM.isDark(systemDark = false))
        assertFalse(JerreaderAppearanceMode.LIGHT.isDark(systemDark = true))
        assertFalse(JerreaderAppearanceMode.LIGHT.isDark(systemDark = false))
        assertTrue(JerreaderAppearanceMode.DARK.isDark(systemDark = true))
        assertTrue(JerreaderAppearanceMode.DARK.isDark(systemDark = false))
    }

    @Test
    fun appearanceModeStorageRoundTripsAndFallsBackToTheSystem() {
        JerreaderAppearanceMode.entries.forEach { mode ->
            assertEquals(mode, JerreaderAppearanceMode.fromStorage(mode.storageValue))
        }
        // The raw values iOS stores under `appearance.mode`.
        assertEquals(
            listOf("system", "light", "dark"),
            JerreaderAppearanceMode.entries.map { it.storageValue }
        )
        assertEquals(JerreaderAppearanceMode.SYSTEM, JerreaderAppearanceMode.fromStorage(null))
        assertEquals(JerreaderAppearanceMode.SYSTEM, JerreaderAppearanceMode.fromStorage(""))
        assertEquals(JerreaderAppearanceMode.SYSTEM, JerreaderAppearanceMode.fromStorage("sepia"))
    }

    private fun contrast(first: Long, second: Long): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    /** WCAG relative luminance of `0xRRGGBB`. */
    private fun luminance(hex: Long): Double {
        fun channel(shift: Int): Double {
            val value = ((hex shr shift) and 0xFF) / 255.0
            return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
