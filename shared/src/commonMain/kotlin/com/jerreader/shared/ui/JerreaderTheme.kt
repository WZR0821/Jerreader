package com.jerreader.shared.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** Raw names and order are a storage contract, including pre-3.0 backups. */
enum class JerreaderAccent {
    OCEAN, FOREST, WISTERIA, AMBER, BERRY, TEAL, TERRACOTTA, GRAPHITE,
    /** 3.0.0: 原生, the storefront without scenes or effects. */
    NATIVE;

    // Preserve every pre-3.0 spelling on Android. The fifth choice has a shared raw id.
    val storageValue: String get() = if (this == NATIVE) "native" else name
    val storefront: StoreTheme get() = StoreTokens.resolve(name.lowercase())
    val canonical: JerreaderAccent get() = valueOf(StoreTokens.palette(storefront, false).storedAs.uppercase())
    val title: String get() = StoreTokens.palette(storefront, false).title
    val detail: String get() = StoreTokens.palette(storefront, false).detail

    companion object {
        fun fromStorage(raw: String?): JerreaderAccent =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NATIVE

        val visible: List<JerreaderAccent> get() = StoreTheme.entries.map {
            valueOf(StoreTokens.palette(it, false).storedAs.uppercase())
        }
    }

    internal fun hex(dark: Boolean): Long =
        StoreTokens.palette(storefront, dark).accent.toArgb().toLong() and 0xFFFFFF

    internal fun rgb(dark: Boolean): Triple<Float, Float, Float> {
        val value = hex(dark)
        return Triple(
            ((value shr 16) and 0xFF) / 255f,
            ((value shr 8) and 0xFF) / 255f,
            (value and 0xFF) / 255f
        )
    }
}

/**
 * 外观模式 (2.0.1): whether the app's own pages follow the system's light or
 * dark setting or hold one of them. The reader page is not governed by this —
 * it takes light or dark from the paper the book is read on.
 *
 * iOS stores the same raw values under `appearance.mode`.
 */
enum class JerreaderAppearanceMode(val title: String, val storageValue: String) {
    SYSTEM("跟随系统", "system"),
    LIGHT("浅色", "light"),
    DARK("深色", "dark");

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun fromStorage(raw: String?): JerreaderAppearanceMode =
            entries.firstOrNull { it.storageValue == raw } ?: SYSTEM
    }
}

/** Whether to show scene artwork (界面主题 → 背景质感). */
// Window-local registration for a visible dark wooden header.
val LocalWalnutHeaders = staticCompositionLocalOf { androidx.compose.runtime.mutableIntStateOf(0) }
internal val LocalHomeWindowDensity = staticCompositionLocalOf<Density?> { null }

/** Use the uncapped system preference to reflow controls. The 19/17 type cap stays in force. */
val largeInterfaceLayout: Boolean
    @Composable get() = (LocalHomeWindowDensity.current ?: LocalDensity.current).fontScale >= 1.25f
val LocalJerreaderBackdropGlow = staticCompositionLocalOf { true }

/** Tokens that Material's `ColorScheme` has no slot for. */
data class JerreaderColors(
    val store: StorePalette,
    val accent: Color,
    val accentFill: Color,
    val canvas: Color,
    val paper: Color,
    val raisedPaper: Color,
    val mutedSurface: Color,
    val line: Color,
    val onAccent: Color,
    val secondaryText: Color,
    /** The light-mode accent in both modes: the deep end of a hero gradient. */
    val accentDeep: Color = accent,
    /** 朱: due reviews and reminders. */
    val vermilion: Color = store.danger,
    /** 金: streaks and achievements. */
    val gold: Color = store.gold,
    /** 青: mastered, done. */
    val jade: Color = store.success,
    /** 墨: the dark end of a hero gradient. */
    val ink: Color = Color(0xFF1B2433),
    val isDark: Boolean = false
) {
    /** iOS's system red: what a `Button(role: .destructive)` in a list, a menu or a confirmation is written in. */
    val destructive: Color get() = if (isDark) Color(0xFFFF4245) else Color(0xFFFF383C)
}

/** `0xRRGGBB` as an opaque colour. */
internal fun jerreaderHex(value: Long, alpha: Float = 1f): Color =
    Color(0xFF000000 or value).copy(alpha = alpha)

val LocalJerreaderColors = staticCompositionLocalOf {
    jerreaderColors(JerreaderAccent.NATIVE, dark = false)
}

fun jerreaderColors(accent: JerreaderAccent, dark: Boolean, solid: Boolean = false): JerreaderColors {
    val p = StoreTokens.palette(accent.storefront, dark)
    return JerreaderColors(
        store = p,
        accent = p.accent,
        accentFill = p.accent.copy(alpha = if (dark) 0.22f else 0.12f),
        canvas = p.canvas,
        paper = p.homePaper,
        raisedPaper = p.homePaper,
        mutedSurface = if (p.plain) p.label.first() else p.canvas,
        line = if (solid) p.separator.copy(alpha = (p.separator.alpha * 2f).coerceAtMost(1f)) else p.separator,
        onAccent = if (p.plain) p.buttonText else if (dark) jerreaderHex(0x0B0F14) else Color.White,
        secondaryText = if (solid) p.text else p.secondaryText,
        accentDeep = StoreTokens.palette(accent.storefront, false).accent,
        ink = jerreaderHex(if (dark) 0x0B0E13 else 0x1B2433),
        isDark = dark
    )
}

val ColorScheme.plainSecondary: Color get() = onSurfaceVariant

/** SwiftUI's `.tertiary` on the same text: the foreground at a quarter. */
val ColorScheme.plainTertiary: Color get() = onSurface.copy(alpha = .25f)

fun jerreaderColorScheme(accent: JerreaderAccent, dark: Boolean, solid: Boolean = false): ColorScheme {
    val colors = jerreaderColors(accent, dark, solid)
    val onSurface = colors.store.text
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = colors.accent,
        onPrimary = colors.onAccent,
        primaryContainer = colors.accentFill,
        onPrimaryContainer = if (dark) colors.accent else colors.accent,
        inversePrimary = colors.accent,
        secondary = colors.accent,
        onSecondary = colors.onAccent,
        secondaryContainer = colors.accentFill,
        onSecondaryContainer = colors.accent,
        tertiary = colors.accent,
        onTertiary = colors.onAccent,
        tertiaryContainer = colors.accentFill,
        onTertiaryContainer = colors.accent,
        error = colors.vermilion,
        onError = colors.paper,
        background = colors.canvas,
        onBackground = onSurface,
        surface = colors.paper,
        onSurface = onSurface,
        surfaceVariant = colors.mutedSurface,
        // Secondary labels also sit on translucent groups above the storefront.
        onSurfaceVariant = androidx.compose.ui.graphics.lerp(colors.secondaryText, onSurface, .42f),
        surfaceTint = colors.accent,
        inverseSurface = onSurface,
        inverseOnSurface = colors.paper,
        outline = colors.line,
        outlineVariant = colors.line,
        scrim = Color.Black,
        surfaceBright = colors.raisedPaper,
        surfaceDim = colors.mutedSurface,
        surfaceContainerLowest = colors.raisedPaper,
        surfaceContainerLow = colors.paper,
        surfaceContainer = colors.paper,
        surfaceContainerHigh = colors.raisedPaper,
        surfaceContainerHighest = colors.raisedPaper
    )
}

/**
 * Explicit type scale. Material's defaults render far larger than the iOS app
 * on a phone, which is what made the settings and reader panels feel loose and
 * disorganised, so every size used by Jerreader screens is pinned here.
 */
private val jerreaderTypography = Typography(
    displayLarge = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold),
    displayMedium = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold),
    displaySmall = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold),
    headlineLarge = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontSize = 22.sp, lineHeight = 26.5.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 26.5.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 24.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 20.5.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 18.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 20.5.sp, letterSpacing = 0.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 16.sp, letterSpacing = 0.sp),
    labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 18.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 14.5.sp, letterSpacing = 0.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 13.sp)
)

/**
 * SwiftUI's line height, kept even by a line on its own. The default style
 * pads a lone line of Chinese that is shorter than the CJK font back out to
 * the font's height (about 1.45 em), which leaves titles, labels, group titles
 * and two-line rows 2–4 points further apart than on iOS. The tight mode holds
 * the line height and lets the glyphs reach past it, as SwiftUI does.
 */
val ExactSystemLineHeight = LineHeightStyle(
    LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both, LineHeightStyle.Mode.Tight
)

/**
 * SwiftUI gives a line of Chinese the height of the system font's line, the
 * same as a line of Latin text. Compose grows a line to the taller CJK
 * fallback font unless the line height is enforced on every line, which is
 * what this does, so text-heavy pages stack up the way they do on iOS.
 *
 * With the default [style] the first and last lines of a block are still
 * padded out to the CJK font (about 1.45 em), so a line on its own keeps that
 * height; the pages tuned against iOS with that behaviour use it.
 * [ExactSystemLineHeight] holds every line, a lone one included, to the line height.
 */
fun Typography.withSystemLineHeights(
    style: LineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
): Typography {
    fun TextStyle.fixed() = copy(lineHeightStyle = style)
    return copy(
        displayLarge = displayLarge.fixed(), displayMedium = displayMedium.fixed(), displaySmall = displaySmall.fixed(),
        headlineLarge = headlineLarge.fixed(), headlineMedium = headlineMedium.fixed(), headlineSmall = headlineSmall.fixed(),
        titleLarge = titleLarge.fixed(), titleMedium = titleMedium.fixed(), titleSmall = titleSmall.fixed(),
        bodyLarge = bodyLarge.fixed(), bodyMedium = bodyMedium.fixed(), bodySmall = bodySmall.fixed(),
        labelLarge = labelLarge.fixed(), labelMedium = labelMedium.fixed(), labelSmall = labelSmall.fixed()
    )
}

/** Lays [content] out with [withSystemLineHeights] applied to the current type scale. */
@Composable
fun SystemLineHeights(content: @Composable () -> Unit) {
    val typography = MaterialTheme.typography
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme,
        typography = remember(typography) { typography.withSystemLineHeights() },
        shapes = MaterialTheme.shapes,
        content = content
    )
}

/** Matches the iOS 16pt card radius used from 1.1.0. */
private val jerreaderShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(22.dp)
)

/** iOS's logical screen width the interface is normalised to (iPhone 16 Plus and the like). */
const val JERREADER_REFERENCE_WIDTH_DP = 430f

/**
 * Debug switch for the density normalisation (default on). The debug build's
 * MainActivity turns it off when started with the boolean extra
 * `jerreader_normalize_density=false`; the release build never reads it.
 */
object JerreaderInterfaceScale {
    @Volatile var enabled: Boolean = true
}

/**
 * The density the interface is laid out in. In portrait with a system width of
 * at most 600 dp it is the window width in pixels over 430, otherwise the
 * system's own value (landscape, tablets, split screen wider than a phone, or
 * [enabled] off). Every place that turns pixels into dp for a Compose layout
 * must use this (through `LocalDensity` or `interfaceDensityOf(context)`), not
 * `displayMetrics.density`; CSS pixels of a WebView stay on the system density.
 */
fun jerreaderInterfaceDensity(widthPx: Int, heightPx: Int, systemDensity: Float, enabled: Boolean = true): Float {
    if (!enabled || widthPx <= 0 || heightPx <= 0 || systemDensity <= 0f) return systemDensity
    if (widthPx >= heightPx) return systemDensity
    if (widthPx / systemDensity > 600f) return systemDensity
    return widthPx / JERREADER_REFERENCE_WIDTH_DP
}

@Composable
fun JerreaderTheme(
    accent: JerreaderAccent = JerreaderAccent.NATIVE,
    dark: Boolean = isSystemInDarkTheme(),
    backdropGlow: Boolean = true,
    /**
     * A density the host already worked out, for roots that are not the whole
     * window (an overlay ComposeView, a dialog window), where the container
     * size says nothing about the screen. Null: derive it from the window.
     */
    densityOverride: Float? = null,
    content: @Composable () -> Unit
) {
    val glass = currentGlassLevel()
    val solid = glass == GlassLevel.Opaque
    val colors = remember(accent, dark, solid) { jerreaderColors(accent, dark, solid) }
    // Match iOS's extra-large cap (body 17 -> 19 pt). Publication text keeps
    // its own Readium font preference and is not limited by this UI policy.
    val systemDensity = LocalDensity.current
    // 2.10.0 比例归一: on a portrait phone one dp is 1/430 of the screen width,
    // so a layout measured on iOS (430 pt wide) lands on the same fractions.
    val container = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val interfaceDensity = Density(
        densityOverride ?: jerreaderInterfaceDensity(container.width, container.height, systemDensity.density, JerreaderInterfaceScale.enabled),
        systemDensity.fontScale.coerceIn(0.5f, 19f / 17f)
    )
    val scheme = remember(accent, dark, solid) { jerreaderColorScheme(accent, dark, solid) }
    CompositionLocalProvider(
        LocalWalnutHeaders provides remember { androidx.compose.runtime.mutableIntStateOf(0) },
        LocalHomeWindowDensity provides systemDensity,
        LocalJerreaderColors provides colors,
        LocalGlassLevel provides glass,
        LocalDensity provides interfaceDensity,
        // 原生 has no backdrop.
        LocalJerreaderBackdropGlow provides (backdropGlow && !colors.store.plain)
    ) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = jerreaderShapes,
            typography = jerreaderTypography
        ) {
            // Text with no colour of its own takes LocalContentColor, which is
            // black until a Surface sets it. The 2.0 pages paint their own
            // canvas behind transparent scaffolds (contentColorFor(Transparent)
            // falls back to LocalContentColor), so start from the theme's
            // foreground, as iOS `.primary` does; otherwise titles stay black
            // on the dark canvas.
            CompositionLocalProvider(
                LocalContentColor provides scheme.onBackground,
                // 2.10.0: iOS's press (a darkening), not the Material ripple.
                androidx.compose.foundation.LocalIndication provides JerreaderPressIndication,
                // 2.10.0: the iOS rubber band at the ends of every list, not the Android stretch.
                androidx.compose.foundation.LocalOverscrollFactory provides JerreaderRubberBandFactory,
                content = content
            )
        }
    }
}
