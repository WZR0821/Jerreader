package com.jerreader.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle

// 2.9.0 liquid glass for Android. iOS 26 draws the system's Liquid Glass; Android has
// no such material, so this approximates it with the Backdrop library (Kyant0,
// Apache-2.0): the content behind a surface is recorded once into a layer
// (glassSource), and a glass surface (glassSurface) draws that layer blurred,
// tinted and, where the system has runtime shaders, refracted at its edges.
// An approximation, not a copy: DESIGN_2.0 §10 lists it as an exception to the
// "both ends the same" rule. Every number lives in [GlassStyles].
//
// Entry points
//  - JerreaderGlassScope { }  gives a screen its own backdrop.
//  - Modifier.glassSource()   marks the content that shows through (not the bars).
//  - Modifier.glassSurface()  makes a bar, card, pill or track out of glass.
//
// What a device gets ([GlassLevel]):
//  - Refract  Android 13+ (RuntimeShader): blur, tint, refraction, edge light.
//  - Blur     Android 12 (RenderEffect): blur and tint.
//  - Flat     older Android, or a surface with nothing recorded behind it (the
//             book reader: its page is a WebView, see below): a tint only, a
//             little more see-through than the old solid bars.
//  - Opaque   the system's 高对比度文字 is on: the solid colour, as before.
//
// The book reader's page is Readium's WebView in its own view, not part of the
// Compose tree that holds the bars and the card, so there is nothing for the
// bars to record; and Haze and Backdrop both report flicker when a WebView is
// drawn into a layer that carries a RenderEffect (Haze issues 99, 583, 689, 745).
// So the book reader's surfaces stay Flat by construction: they never sit in a
// [JerreaderGlassScope].

/** How much of the glass this device and this setting allow. Ordered: each is more than the one before. */
enum class GlassLevel { Opaque, Flat, Blur, Refract }

/** The Android level for [sdkInt] (Build.VERSION.SDK_INT) and the 高对比度文字 setting. */
fun glassLevelFor(sdkInt: Int, highContrastText: Boolean): GlassLevel = when {
    highContrastText -> GlassLevel.Opaque
    sdkInt >= 33 -> GlassLevel.Refract
    sdkInt >= 31 -> GlassLevel.Blur
    else -> GlassLevel.Flat
}

/** Tests (and screenshots) pin a level here instead of reading the device. */
val LocalGlassLevelOverride = staticCompositionLocalOf<GlassLevel?> { null }

internal val LocalGlassLevel = staticCompositionLocalOf<GlassLevel?> { null }
internal val LocalGlassBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/**
 * Whether a [glassSurface] here would draw blur under itself: a backdrop was
 * recorded for it and the device allows blur. A window's 窗口不透明度 takes
 * its default and range from this (2.10.0).
 */
@Composable
fun surfaceHasBlur(): Boolean = currentGlassLevel() >= GlassLevel.Blur && LocalGlassBackdrop.current != null

/**
 * Whether this device can blur under a window at all (a comic page can be
 * blurred, a book's WebView page never is): the settings' 窗口不透明度 takes
 * its default and range from it where there is no window to ask (2.10.0).
 */
@Composable
fun deviceAllowsBlur(): Boolean = currentGlassLevel() >= GlassLevel.Blur

/** The level this device allows; the Android actual reads the API level and 高对比度文字, iOS never blurs. */
@Composable
internal expect fun rememberPlatformGlassLevel(): GlassLevel

@Composable
fun currentGlassLevel(): GlassLevel =
    LocalGlassLevelOverride.current ?: LocalGlassLevel.current ?: rememberPlatformGlassLevel()

/**
 * Gives [content] one backdrop: the [glassSource] inside it is what every
 * [glassSurface] inside it shows through. Without a source the surfaces draw a
 * tint over what is behind, so a screen with nothing to show through need not
 * have a scope. Provides none of it below [GlassLevel.Blur].
 */
@Composable
fun JerreaderGlassScope(content: @Composable () -> Unit) {
    val level = currentGlassLevel()
    val backdrop = rememberLayerBackdrop()
    CompositionLocalProvider(
        LocalGlassLevel provides level,
        LocalGlassBackdrop provides backdrop.takeIf { level >= GlassLevel.Blur },
        content = content
    )
}

/**
 * Records this content for the surfaces of the enclosing [JerreaderGlassScope].
 * Put it on a layer that does not contain the surfaces (a surface that records
 * itself would show itself). Does nothing without a scope or below [GlassLevel.Blur].
 */
fun Modifier.glassSource(): Modifier = composed {
    val backdrop = LocalGlassBackdrop.current
    if (backdrop == null) Modifier else Modifier.layerBackdrop(backdrop)
}

/** Zero for sheets and the reader. Scrolling pages put this space inside the scroll range. */
val LocalDockClearance = compositionLocalOf { 0.dp }

// Sheet overlays are drawn inside the content layer, below the dock.
// Keep its measured clearance stable, but remove the actual tappable bar.
private val LocalDockSheets = compositionLocalOf<androidx.compose.runtime.MutableIntState?> { null }

@Composable
fun CoverDockWhileVisible() {
    val count = LocalDockSheets.current ?: return
    androidx.compose.runtime.DisposableEffect(count) {
        count.intValue++
        onDispose { count.intValue-- }
    }
}

@Composable
fun DockPage(bar: @Composable () -> Unit, content: @Composable (@Composable () -> Unit) -> Unit) {
    val density = LocalDensity.current
    val sheets = remember { mutableIntStateOf(0) }
    var barPixels by remember { mutableIntStateOf(0) }
    val inset = with(density) { barPixels.toDp() }
    JerreaderGlassScope {
        Box(Modifier.fillMaxSize()) {
            ShelfGlassSource { _, record ->
                Box(Modifier.fillMaxSize().then(record)) {
                    CompositionLocalProvider(LocalDockSheets provides sheets, LocalDockClearance provides
                        if (barPixels > 0) maxOf(108.dp, inset + 25.dp) else 0.dp) {
                        content { Spacer(Modifier.height(inset)) }
                    }
                }
            }
            if (sheets.intValue == 0) {
                Box(Modifier.align(Alignment.BottomCenter).onSizeChanged { barPixels = it.height }) { bar() }
            }
        }
    }
}

/**
 * Bind the recording modifier before entering the grid. The grid's own
 * surfaces must never draw the RenderNode they are being recorded into.
 * The toolbar and dock are siblings and still see the live backdrop.
 */
@Composable
internal fun ShelfGlassSource(content: @Composable (Dp, Modifier) -> Unit) {
    val backdrop = LocalGlassBackdrop.current
    val record = if (backdrop == null) Modifier else Modifier.layerBackdrop(backdrop)
    CompositionLocalProvider(LocalGlassBackdrop provides null) {
        BoxWithConstraints(Modifier.fillMaxSize()) { content(maxWidth, record) }
    }
}

/**
 * Lets scrolling content reach [top] above and [bottom] below the room it was
 * given, under glass bars, without moving it: the layout reports the size it
 * was given and the content is laid out that much larger and shifted up. The
 * caller adds the same [top] and [bottom] to the content's own padding, so at
 * rest every item sits where it did. Touches in the overhang do not reach the
 * content (the bars cover it).
 */
fun Modifier.scrollUnderBars(top: Dp, bottom: Dp): Modifier = layout { measurable, constraints ->
    val extraTop = top.roundToPx()
    val extraBottom = bottom.roundToPx()
    if (!constraints.hasBoundedHeight || (extraTop == 0 && extraBottom == 0)) {
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    } else {
        val taller = constraints.maxHeight + extraTop + extraBottom
        val placeable = measurable.measure(constraints.copy(minHeight = taller, maxHeight = taller))
        layout(placeable.width, constraints.maxHeight) { placeable.place(0, -extraTop) }
    }
}

/** What a glass surface is, which decides how strong the glass is. */
enum class GlassRole {
    /** A bar along a screen edge: the reader's and the tab bar. No refraction. */
    Bar,
    /** A floating card: the translation card, the lookup card. */
    Card,
    /** A capsule or round button: notices, toolbar buttons. */
    Pill,
    /** The track of a segmented control; its selected item stays a solid accent. */
    Track
}

/** The edge of a bar that faces the page, where its hairline goes. */
enum class GlassEdge { None, Top, Bottom }

/**
 * The numbers of one kind of glass, light or dark. The alphas multiply the
 * tint colour's own alpha (and the user's bar transparency, as before).
 */
@Immutable
internal class GlassStyle(
    /** Blur radius over the recorded backdrop. */
    val blur: Dp,
    /** Tint alpha with a backdrop behind (Blur, Refract). */
    val tintAlpha: Float,
    /** Tint alpha with nothing recorded behind (Flat): the old bars were 0.92. */
    val flatAlpha: Float,
    /** Refraction width and strength; 0 for none. Only drawn at [GlassLevel.Refract]. */
    val lensHeight: Dp,
    val lensAmount: Dp,
    /** The edge light of a refracting surface. */
    val highlightAlpha: Float,
    /** The 0.5dp line round (or along one edge of) the surface. */
    val hairlineAlpha: Float,
    /** Saturates what shows through, as the system glass does. */
    val vibrancy: Boolean
)

internal object GlassStyles {
    private val LightBar = GlassStyle(20.dp, 0.64f, 0.88f, 0.dp, 0.dp, 0f, 0.14f, true)
    private val DarkBar = GlassStyle(20.dp, 0.58f, 0.88f, 0.dp, 0.dp, 0f, 0.16f, true)
    private val LightCard = GlassStyle(24.dp, 0.80f, 0.94f, 14.dp, 28.dp, 0.70f, 0.12f, false)
    private val DarkCard = GlassStyle(24.dp, 0.74f, 0.94f, 14.dp, 28.dp, 0.50f, 0.14f, false)
    private val LightPill = GlassStyle(16.dp, 0.66f, 0.92f, 10.dp, 20.dp, 0.70f, 0.12f, true)
    private val DarkPill = GlassStyle(16.dp, 0.60f, 0.92f, 10.dp, 20.dp, 0.50f, 0.14f, true)
    private val LightTrack = GlassStyle(12.dp, 0.60f, 0.90f, 8.dp, 14.dp, 0.60f, 0.10f, false)
    private val DarkTrack = GlassStyle(12.dp, 0.55f, 0.90f, 8.dp, 14.dp, 0.45f, 0.12f, false)

    fun of(role: GlassRole, dark: Boolean): GlassStyle = when (role) {
        GlassRole.Bar -> if (dark) DarkBar else LightBar
        GlassRole.Card -> if (dark) DarkCard else LightCard
        GlassRole.Pill -> if (dark) DarkPill else LightPill
        GlassRole.Track -> if (dark) DarkTrack else LightTrack
    }

    /** The hairline's colour: ink on light glass, white on dark. */
    fun hairline(dark: Boolean, alpha: Float): Color =
        (if (dark) Color.White else Color(0xFF1B2433)).copy(alpha = alpha)
}

/**
 * Makes this a glass surface: [tint] (the paper, page or canvas colour it
 * stands for) over the blurred backdrop of the enclosing scope.
 * [opacity] is the user's bar transparency; [edge] puts a bar's hairline on
 * the side that faces the page. A [Shape] that is not corner based (a
 * rectangle) gets no refraction.
 */
fun Modifier.glassSurface(
    shape: Shape,
    role: GlassRole,
    tint: Color,
    opacity: Float = 1f,
    edge: GlassEdge = GlassEdge.None,
    paperAlpha: Float? = null,
    blurLevel: Int = 2,
    sampleBackdrop: Boolean = true,
    minimumFlatAlpha: Float = 0f
): Modifier = composed {
    val level = currentGlassLevel()
    val backdrop = if (sampleBackdrop) LocalGlassBackdrop.current else null
    val dark = tint.luminance() < 0.5f
    val style = GlassStyles.of(role, dark)
    val strength = if (paperAlpha != null && role == GlassRole.Card) blurLevel else 2
    val blurFactor = when (strength) { 1 -> 0.5f; 3 -> 1.6f; else -> 1f }
    val safeOpacity = opacity.coerceIn(0f, 1f)
    // 2.10.0: a window's own 窗口不透明度 replaces the role's alphas, flat or over a backdrop.
    val flatAlpha = paperAlpha?.coerceIn(0f, 1f) ?: (style.flatAlpha * safeOpacity)
    val tintShare = paperAlpha?.coerceIn(0f, 1f) ?: (style.tintAlpha * safeOpacity)
    val hairlineColor = GlassStyles.hairline(dark, style.hairlineAlpha)
    val line = Modifier.glassHairline(shape, role, edge, hairlineColor)
    when {
        level == GlassLevel.Opaque ->
            Modifier.background(tint.copy(alpha = 1f), shape).then(line)
        level < GlassLevel.Blur || backdrop == null || strength == 0 ->
            Modifier.background(tint.copy(alpha = maxOf(minimumFlatAlpha, tint.alpha * flatAlpha)), shape).then(line)
        else -> {
            val refracts = level == GlassLevel.Refract && style.lensAmount > 0.dp && shape is CornerBasedShape
            val tintColor = tint.copy(alpha = tint.alpha * tintShare)
            val effects = remember(style, refracts, blurFactor) {
                val block: BackdropEffectScope.() -> Unit = {
                    if (style.vibrancy) vibrancy()
                    blur(style.blur.toPx() * blurFactor)
                    if (refracts) lens(style.lensHeight.toPx(), style.lensAmount.toPx())
                }
                block
            }
            val highlight: (() -> Highlight?)? = if (refracts && style.highlightAlpha > 0f) {
                remember(style) { { Highlight(width = 0.5.dp, alpha = style.highlightAlpha, style = HighlightStyle.Default) } }
            } else {
                null
            }
            Modifier
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = effects,
                    highlight = highlight,
                    shadow = null,
                    onDrawSurface = { drawRect(tintColor) }
                )
                .then(line)
        }
    }
}

/** The 0.5dp line: round a card, pill or track; along one edge of a bar. */
private fun Modifier.glassHairline(shape: Shape, role: GlassRole, edge: GlassEdge, color: Color): Modifier =
    if (role == GlassRole.Bar) {
        if (edge == GlassEdge.None) {
            this
        } else {
            drawWithContent {
                drawContent()
                val thickness = 0.5.dp.toPx()
                drawRect(
                    color = color,
                    topLeft = Offset(0f, if (edge == GlassEdge.Top) 0f else size.height - thickness),
                    size = Size(size.width, thickness)
                )
            }
        }
    } else {
        border(0.5.dp, color, shape)
    }
