package com.jerreader.android.reader

import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderFontOption
import com.jerreader.shared.library.ReaderInterfaceDefaults
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.library.ReaderThemeOption
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.preferences.FontFamily
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.navigator.preferences.ReadingProgression
import org.readium.r2.navigator.preferences.Color as ReadiumColor
import org.readium.r2.shared.ExperimentalReadiumApi

@OptIn(ExperimentalReadiumApi::class)
fun ReaderAppearance.toEpubPreferences(base: EpubPreferences = EpubPreferences()): EpubPreferences =
    base.copy(
        backgroundColor = appearanceBackgroundColor(),
        textColor = customPageUsesLightText()?.let { light ->
            ReadiumColor(if (light) CUSTOM_PAGE_LIGHT_INK else CUSTOM_PAGE_DARK_INK)
        } ?: if (theme == ReaderThemeOption.COOL_GRAY) ReadiumColor(COOL_GRAY_INK) else null,
        fontSize = fontScale,
        theme = when (customPageUsesLightText()) {
            true -> Theme.DARK
            false -> Theme.LIGHT
            null -> theme.toReadiumTheme()
        },
        scroll = scroll,
        fontFamily = when (font) {
            ReaderFontOption.PUBLICATION -> null
            ReaderFontOption.SERIF -> FontFamily.SERIF
            ReaderFontOption.SANS_SERIF -> FontFamily.SANS_SERIF
            ReaderFontOption.OPEN_DYSLEXIC -> FontFamily.OPEN_DYSLEXIC
        },
        lineHeight = lineHeight,
        paragraphSpacing = paragraphSpacing,
        pageMargins = pageMargins,
        publisherStyles = false,
        readingProgression = when (orientation) {
            ReaderTextOrientation.HORIZONTAL -> ReadingProgression.LTR
            ReaderTextOrientation.PUBLICATION,
            ReaderTextOrientation.VERTICAL -> null
        },
        verticalText = when (orientation) {
            ReaderTextOrientation.PUBLICATION -> null
            ReaderTextOrientation.HORIZONTAL -> false
            ReaderTextOrientation.VERTICAL -> true
        }
    )

@OptIn(ExperimentalReadiumApi::class)
fun EpubPreferences.toReaderAppearance(): ReaderAppearance = ReaderAppearance(
    fontScale = fontSize ?: 1.0,
    theme = when {
        backgroundColor?.int.let { it == COOL_GRAY_ARGB || it == COOL_GRAY_LEGACY_ARGB } -> ReaderThemeOption.COOL_GRAY
        theme == Theme.DARK -> ReaderThemeOption.DARK
        theme == Theme.SEPIA -> ReaderThemeOption.SEPIA
        else -> ReaderThemeOption.LIGHT
    },
    scroll = scroll ?: false,
    font = when (fontFamily) {
        FontFamily.SERIF -> ReaderFontOption.SERIF
        FontFamily.SANS_SERIF -> ReaderFontOption.SANS_SERIF
        FontFamily.OPEN_DYSLEXIC -> ReaderFontOption.OPEN_DYSLEXIC
        else -> ReaderFontOption.PUBLICATION
    },
    lineHeight = lineHeight ?: 1.4,
    paragraphSpacing = paragraphSpacing ?: 0.0,
    pageMargins = pageMargins ?: 1.0,
    orientation = when (verticalText) {
        true -> ReaderTextOrientation.VERTICAL
        false -> ReaderTextOrientation.HORIZONTAL
        null -> ReaderTextOrientation.PUBLICATION
    },
    customBackgroundHex = backgroundColor?.int
        ?.takeUnless { it == COOL_GRAY_ARGB || it == COOL_GRAY_LEGACY_ARGB }
        ?.toRgbHex()
        .orEmpty()
)

private fun ReaderThemeOption.toReadiumTheme(): Theme = when (this) {
    ReaderThemeOption.LIGHT -> Theme.LIGHT
    ReaderThemeOption.SEPIA -> Theme.SEPIA
    ReaderThemeOption.COOL_GRAY -> Theme.LIGHT
    ReaderThemeOption.DARK -> Theme.DARK
}

/**
 * A custom page colour brings its own ink, as on iOS
 * (`ReaderCustomBackground.prefersLightText`): light text on a dark colour,
 * dark text on a light one, whichever theme is selected underneath. Until
 * 2.0.1 the text kept the theme's colour, so switching 自定义背景颜色 on over
 * the night theme gave near-white text on the near-white default colour while
 * the bars, which already went by the colour's brightness, turned light.
 * Null when no custom colour is set.
 */
private fun ReaderAppearance.customPageUsesLightText(): Boolean? =
    parseRgbHex(customBackgroundHex)?.let { ReaderInterfaceDefaults.prefersDarkChrome(this) }

/** The cool-grey page's ink, 17212B as on iOS (2.10.0). */
private val COOL_GRAY_INK: Int = 0xFF17212B.toInt()
private val CUSTOM_PAGE_LIGHT_INK: Int = 0xFFF4F7FA.toInt()
private val CUSTOM_PAGE_DARK_INK: Int = 0xFF17212B.toInt()

private fun ReaderAppearance.appearanceBackgroundColor(): ReadiumColor? {
    parseRgbHex(customBackgroundHex)?.let { return ReadiumColor(it) }
    return if (theme == ReaderThemeOption.COOL_GRAY) ReadiumColor(COOL_GRAY_ARGB) else null
}

private fun parseRgbHex(value: String): Int? {
    val digits = value.trim().removePrefix("#")
    if (digits.length != 6 || digits.any { it !in "0123456789abcdefABCDEF" }) return null
    return (0xFF000000L or (digits.toLongOrNull(16) ?: return null)).toInt()
}

private fun Int.toRgbHex(): String = "#%06X".format(this and 0x00FFFFFF)

/** 2.10.0: the cool-grey page is EEF3F8 as on iOS; stored preferences still hold the old EEF3F6, which reads back as cool grey too. */
private val COOL_GRAY_ARGB: Int = 0xFFEEF3F8.toInt()
private val COOL_GRAY_LEGACY_ARGB: Int = 0xFFEEF3F6.toInt()
