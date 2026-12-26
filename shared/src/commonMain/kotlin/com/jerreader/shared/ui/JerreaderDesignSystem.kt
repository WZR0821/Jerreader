package com.jerreader.shared.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min

// Jerreader 2.0「纸墨」design system. The values come from
// docs/DESIGN_2.0.md, and iOS keeps the same ones in
// Jerreader/App/JerreaderDesignSystem.swift.

// region Tokens

object JerreaderSpacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 20.dp
    val xl = 24.dp
    val xxl = 32.dp
}

object JerreaderRadius {
    val leaf = 4.dp
    val binding = 3.dp
    val spine = 2.dp
    val highlight = 3.dp
    const val CAPSULE = 999f

    /** Shared minimum and control radius are selected by theme, including
     * library and wisteria which have distinct controls but the same minimum. */
    fun inner(outer: Float, gap: Float, floor: StoreTheme): Float {
        if (outer >= CAPSULE) return CAPSULE
        if (gap > 16f) {
            val control = StoreTokens.palette(floor, false).radii.secondaryButton
            return minOf(outer, if (control == CAPSULE) 14f else control)
        }
        val minimum = when (floor) {
            StoreTheme.GLASS -> 6f
            StoreTheme.LIBRARY, StoreTheme.WISTERIA -> 4f
            StoreTheme.CONCRETE -> 0f
            StoreTheme.NATIVE -> 6f
        }
        return maxOf(outer - gap, minimum)
    }

    val cover = 6.dp
    val small = 10.dp
    val control = 14.dp
    val card = 20.dp
    val hero = 26.dp
    val sheet = 28.dp
}

/** e1 cards, e2 hero cards and covers, e3 floating controls. */
enum class JerreaderElevation(val opacity: Float, val radius: Dp, val y: Dp) {
    CARD(0.06f, 8.dp, 4.dp),
    RAISED(0.12f, 16.dp, 8.dp),
    FLOATING(0.18f, 24.dp, 12.dp);

    /** Compose draws shadows from an elevation; this one gives about the iOS blur. */
    internal val elevation: Dp get() = radius / 2
}

/** The 2.0 motion table, the Compose half of `JerreaderMotion`. */
object JerreaderMotion {
    // 2.10.0 (R2 A1): values are design_tokens.json motion.*.androidTarget, the
    // SwiftUI durations/bounces converted to spring stiffness and damping ratio.
    /** SwiftUI's easeOut curve, UIKit's ease-out. */
    val EaseOutCurve = CubicBezierEasing(0f, 0f, 0.58f, 1f)
    /** SwiftUI's easeInOut curve. */
    val EaseInOutCurve = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
    /** Small fades and a favourite toggling. */
    fun <T> quick(): FiniteAnimationSpec<T> = tween(durationMillis = 160, easing = EaseOutCurve)
    /** Pressing down: fast and flat. */
    fun <T> press(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1542.1f)
    /** Letting go: a small overshoot. */
    fun <T> release(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.75f, stiffness = 438.6f)
    fun <T> stateChange(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.88f, stiffness = 385.5f)
    fun <T> selection(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.77f, stiffness = 685.4f)
    fun <T> reveal(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.86f, stiffness = 157.9f)
    fun <T> hero(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.84f, stiffness = 223.8f)
    /** Reader bars: frequent, so short and without bounce. */
    fun <T> chrome(): FiniteAnimationSpec<T> = tween(durationMillis = 200, easing = EaseOutCurve)
    fun <T> reduced(): FiniteAnimationSpec<T> = tween(durationMillis = 180, easing = EaseInOutCurve)

    /** The delay of the `order`th item of a staggered first appearance. */
    fun revealDelayMillis(order: Int): Long = min(max(order, 0) * 40L, 300L)
}

/** The theme colours of the current composition. */
val jerreaderPalette: JerreaderColors
    @Composable get() = LocalJerreaderColors.current

/**
 * 减弱动态效果 (2.6.0), the Compose half of iOS `accessibilityReduceMotion`:
 * the activities provide it from the system's animator duration scale (0 =
 * animations off). Where it is on, movement becomes a short cross-fade
 * ([JerreaderMotion.reduced]), nothing shimmers or pulses, and colour changes stay.
 */
val LocalJerreaderReduceMotion = staticCompositionLocalOf { false }

// endregion

// region Modifiers

/**
 * A soft ink shadow in light mode; in dark mode no shadow but a 1dp white 6%
 * edge, which reads better on dark surfaces.
 */
fun Modifier.jerreaderElevation(
    level: JerreaderElevation,
    shape: Shape = RoundedCornerShape(JerreaderRadius.card),
    tint: Color? = null
): Modifier = this.composed {
    val colors = LocalJerreaderColors.current
    if (colors.isDark) {
        Modifier.border(1.dp, Color.White.copy(alpha = 0.06f), shape)
    } else {
        // Android multiplies this alpha by the platform's shadow alpha (about
        // 0.19 for the key light), so 5x lands near the iOS opacities.
        val shadowColor = (tint ?: jerreaderHex(0x1B2433)).copy(alpha = min(1f, level.opacity * 5f))
        Modifier.shadow(
            elevation = level.elevation,
            shape = shape,
            clip = false,
            ambientColor = shadowColor,
            spotColor = shadowColor
        )
    }
}

/**
 * The e1–e3 shadow drawn only outside [shape] (2.10.0 D1). `Modifier.shadow`
 * also fills the inside of a translucent surface: its umbra, with straight
 * corners once the elevation is deeper than the radius, showed through a
 * window or bar as a grey frame round a square inner panel. The values are
 * iOS's own (opacity, blur radius, y), not the 5x fudge of [jerreaderElevation].
 * Light paper only; on dark the caller draws none.
 */
fun Modifier.jerreaderOutsideShadow(
    level: JerreaderElevation,
    shape: Shape,
    tint: Color = jerreaderHex(0x1B2433)
): Modifier = this.dropShadow(
    shape,
    androidx.compose.ui.graphics.shadow.Shadow(
        radius = level.radius,
        color = tint.copy(alpha = level.opacity),
        offset = androidx.compose.ui.unit.DpOffset(0.dp, level.y)
    )
)

/**
 * The soft shadow of a floating glass surface, measured off the iOS 26 shots
 * (2.10.0 A2, 12-11): iOS draws these with the system's glass shadow, not with
 * a token. On white paper the bar's shadow darkens about 7% at its lower edge
 * and 3% at its upper one and reaches 30 pt out (blur sigma about 15, y 8,
 * opacity about 0.11); a window's is much fainter, about 1% at the edge.
 * Compose's `dropShadow` takes a blur radius whose sigma is about 0.58 x the
 * radius, so 25dp is a sigma of 15; SwiftUI's own radius is twice its sigma.
 */
enum class JerreaderGlassShadow(val opacity: Float, val radius: Dp, val y: Dp) {
    /** The reader's top and bottom bar capsules. */
    BAR(0.11f, 25.dp, 8.dp),
    /** The word and translation windows over the page. */
    WINDOW(0.03f, 24.dp, 4.dp),
    /** A navigation bar's glass text button (返回, 继续): a small version of the bar's. */
    PILL(0.07f, 16.dp, 4.dp)
}

/** [jerreaderOutsideShadow] with the measured glass values of [shadow]. */
fun Modifier.jerreaderOutsideShadow(
    shadow: JerreaderGlassShadow,
    shape: Shape,
    tint: Color = jerreaderHex(0x1B2433)
): Modifier = this.dropShadow(
    shape,
    androidx.compose.ui.graphics.shadow.Shadow(
        radius = shadow.radius,
        color = tint.copy(alpha = shadow.opacity),
        offset = androidx.compose.ui.unit.DpOffset(0.dp, shadow.y)
    )
)

/** Default callers take the board silhouette from the current storefront. */
fun Modifier.jerreaderPaperCard(
    shape: Shape? = null,
    raised: Boolean = false
): Modifier = storePanel(raised = raised, customShape = shape?.takeUnless { it == RoundedCornerShape(JerreaderRadius.card) })

/**
 * Shrinks the view while [interactionSource] is pressed: down quickly and
 * flat, back up with a small spring, as on iOS.
 */
fun Modifier.jerreaderPressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.97f
): Modifier = this.composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (pressed) JerreaderMotion.press() else JerreaderMotion.release(),
        label = "press"
    )
    Modifier.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * A tappable card (2.10.0, R2 A5): shrinks to 0.97 while pressed and dims to
 * 94% (tokens `button.pressScale`, `button.pressOpacity`), instead of the
 * darkening of the shared indication. Put it first in the chain so the whole
 * card, background and border included, scales.
 */
fun Modifier.jerreaderCardClickable(
    enabled: Boolean = true,
    role: androidx.compose.ui.semantics.Role? = androidx.compose.ui.semantics.Role.Button,
    onClickLabel: String? = null,
    onClick: () -> Unit
): Modifier = this.composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val dim by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.94f else 1f,
        animationSpec = if (pressed) JerreaderMotion.press() else JerreaderMotion.release(),
        label = "cardPressDim"
    )
    Modifier
        .jerreaderPressScale(source, pressedScale = 0.97f)
        .graphicsLayer { alpha = dim.coerceIn(0f, 1f) }
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = role, onClickLabel = onClickLabel, onClick = onClick)
}

/**
 * The staggered first appearance: fade in, rise 12dp and grow from 98%.
 * Runs once per composition of the item; the system's animator scale turns it
 * off along with every other animation. A negative [rise] (2.6.0) comes down
 * from above instead: a card under what it is about falls towards it. With
 * [LocalJerreaderReduceMotion] it only fades in, in 0.18 s.
 */
fun Modifier.jerreaderReveal(order: Int = 0, rise: Dp = 12.dp): Modifier = this.composed {
    val reduceMotion = LocalJerreaderReduceMotion.current
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(JerreaderMotion.revealDelayMillis(order))
        progress.animateTo(1f, if (reduceMotion) JerreaderMotion.reduced() else JerreaderMotion.reveal())
    }
    Modifier.graphicsLayer {
        val value = progress.value
        alpha = value.coerceIn(0f, 1f)
        if (!reduceMotion) {
            translationY = (1f - value) * rise.toPx()
            val scale = 0.98f + 0.02f * value
            scaleX = scale
            scaleY = scale
        }
    }
}

/** The app canvas: paper (dark: ink) with a faint static accent wash at the top left. */
fun Modifier.jerreaderCanvasBackground(home: Boolean = false): Modifier =
    this.clip(androidx.compose.ui.graphics.RectangleShape).storeScene(home)

fun Modifier.jerreaderHeroBackground(shape: Shape? = null): Modifier =
    storePanel(StorePanelKind.HERO, raised = true, customShape = shape?.takeUnless { it == RoundedCornerShape(JerreaderRadius.hero) })

/** Spine shade, gloss, a rounded edge and a two-layer shadow on a book cover. */
fun Modifier.jerreaderBookCover(
    shape: Shape = RoundedCornerShape(JerreaderRadius.cover),
    elevated: Boolean = true
): Modifier = this.composed {
    val colors = LocalJerreaderColors.current
    val base = if (elevated && !colors.isDark) {
        Modifier.drawWithCache {
            val spread = 6.dp.toPx()
            val shade = Brush.verticalGradient(listOf(Color.Black.copy(.18f), Color.Transparent),
                startY = size.height, endY = size.height + spread)
            val side = Brush.horizontalGradient(listOf(Color.Black.copy(.09f), Color.Transparent),
                startX = size.width, endX = size.width + spread / 2)
            onDrawBehind {
                drawRect(shade, Offset(1.dp.toPx(), size.height), Size(size.width, spread))
                drawRect(side, Offset(size.width, 2.dp.toPx()), Size(spread / 2, size.height))
            }
        }
    } else if (colors.isDark) {
        // Drawn over the cover, so it stays visible on dark art.
        Modifier.border(1.dp, Color.White.copy(alpha = 0.06f), shape)
    } else {
        Modifier
    }
    base.clip(shape).drawWithContent {
        drawContent()
        val spine = max(size.width * 0.08f, 2f)
        drawRect(
            Brush.horizontalGradient(
                colors = listOf(Color.Black.copy(alpha = 0.22f), Color.Black.copy(alpha = 0f)),
                startX = 0f,
                endX = spine
            ),
            size = Size(spine, size.height)
        )
        drawRect(Color.White.copy(alpha = 0.12f), topLeft = Offset(spine, 0f), size = Size(1f, size.height))
        drawRect(
            Brush.linearGradient(
                colors = listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0f)),
                start = Offset.Zero,
                end = Offset(size.width / 2, size.height / 2)
            )
        )
    }
}

/** A one-off bounce of an icon, for a bookmark or star that was just set. */
fun Modifier.jerreaderBounce(trigger: Any?): Modifier = this.composed {
    val scale = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(trigger) {
        if (first[0]) {
            first[0] = false
            return@LaunchedEffect
        }
        scale.animateTo(1f, keyframes {
            durationMillis = 420
            1f at 0
            1.22f at 120
            0.96f at 240
            1f at 420
        })
    }
    Modifier.graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

// endregion

// region Small pieces

/** A tinted rounded square with an icon: the leading mark of a tool row. */
@Composable
fun JerreaderIconTile(
    icon: JerreaderIcon,
    modifier: Modifier = Modifier,
    tint: Color = jerreaderPalette.accent,
    size: Dp = 36.dp
) {
    Box(
        modifier = modifier
            .size(size)
            .storePanel(StorePanelKind.TILE),
        contentAlignment = Alignment.Center
    ) {
        JerreaderGlyph(icon, tint, Modifier.size(size * 0.5f))
    }
}

/** The small accent label above a title, such as 继续阅读. */
@Composable
fun JerreaderEyebrow(text: String, modifier: Modifier = Modifier, tint: Color = jerreaderPalette.accent) {
    Text(
        text = text,
        modifier = modifier,
        color = tint,
        fontSize = 12.sp,
        lineHeight = 14.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
        maxLines = 1
    )
}

/** A large rounded number that rolls when it changes, with an icon and a label. */
@Composable
fun JerreaderStatValue(
    value: Int,
    label: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    icon: JerreaderIcon? = null,
    tint: Color = jerreaderPalette.accent,
    foreground: Color = MaterialTheme.colorScheme.onSurface,
    secondary: Color = jerreaderPalette.secondaryText,
    size: Int = 22
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (icon != null) {
                JerreaderGlyph(icon, tint, Modifier.padding(bottom = 3.dp).size((size * 0.62f).dp))
            }
            AnimatedContent(
                targetState = value,
                transitionSpec = {
                    val up = targetState > initialState
                    (slideInVertically(JerreaderMotion.stateChange()) { if (up) it / 2 else -it / 2 } + fadeIn())
                        .togetherWith(slideOutVertically(JerreaderMotion.stateChange()) { if (up) -it / 2 else it / 2 } + fadeOut())
                },
                label = "stat"
            ) { shown ->
                Text(
                    text = shown.toString(),
                    color = foreground,
                    fontSize = size.sp,
                    lineHeight = (size * 1.2f).sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Default,
                    maxLines = 1
                )
            }
            if (unit != null) {
                Text(
                    text = unit,
                    color = secondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 3.dp)
                )
            }
        }
        Text(
            text = label,
            color = secondary,
            fontSize = 12.sp,
            lineHeight = 14.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** A capsule progress bar that grows from zero to its value. */
@Composable
fun JerreaderProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    tint: Color = jerreaderPalette.accent,
    track: Color = tint.copy(alpha = 0.14f),
    height: Dp = 4.dp
) {
    val target = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val shown = remember { Animatable(0f) }
    LaunchedEffect(target) { shown.animateTo(target, JerreaderMotion.stateChange()) }
    Canvas(modifier.fillMaxWidth().height(height)) {
        val radius = androidx.compose.ui.geometry.CornerRadius(size.height / 2, size.height / 2)
        drawRoundRect(track, cornerRadius = radius)
        val value = shown.value.coerceIn(0f, 1f)
        if (value > 0f) {
            drawRoundRect(tint, size = Size(max(size.width * value, size.height), size.height), cornerRadius = radius)
        }
    }
}

/** A ring that grows from zero to its value. */
@Composable
fun JerreaderProgressRing(
    progress: Float,
    modifier: Modifier = Modifier,
    tint: Color = jerreaderPalette.accent,
    track: Color = tint.copy(alpha = 0.16f),
    lineWidth: Dp = 6.dp
) {
    val target = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val shown = remember { Animatable(0f) }
    LaunchedEffect(target) { shown.animateTo(target, JerreaderMotion.hero()) }
    Canvas(modifier) {
        val stroke = lineWidth.toPx()
        val diameter = min(size.width, size.height) - stroke
        val topLeft = Offset((size.width - diameter) / 2, (size.height - diameter) / 2)
        drawArc(track, 0f, 360f, false, topLeft, Size(diameter, diameter), style = Stroke(stroke))
        drawArc(
            tint, -90f, 360f * shown.value.coerceIn(0f, 1f), false, topLeft, Size(diameter, diameter),
            style = Stroke(stroke, cap = StrokeCap.Round)
        )
    }
}

// endregion

// region Segmented picker

data class JerreaderPillOption<T>(
    val value: T,
    val title: String,
    val icon: JerreaderIcon? = null,
    val testTag: String? = null
)

/**
 * The lens previews the drag. Only releasing it changes the page and ticks.
 */
@Composable
fun <T> JerreaderPillPicker(
    options: List<JerreaderPillOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    stacked: Boolean = false,
    minHeight: Dp = 36.dp,
    glass: Boolean = false
) {
    val colors = jerreaderPalette
    val haptics = LocalHapticFeedback.current
    val index = options.indexOfFirst { it.value == selected }.coerceAtLeast(0)
    val p = colors.store
    val reduce = LocalJerreaderReduceMotion.current
    val track = RoundedCornerShape(p.radii.segmentBar.dp)
    var drag by remember(options.size) { mutableStateOf<Float?>(null) }
    val select = { i: Int ->
        val option = options.getOrNull(i)
        if (option != null && selected != option.value) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            onSelect(option.value)
        }
    }
    val latestSelect by androidx.compose.runtime.rememberUpdatedState(select)
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth()
            .glassSurface(track, GlassRole.Track, colors.mutedSurface, sampleBackdrop = glass)
            .padding(4.dp)
            .pointerInput(options.size) {
                detectHorizontalDragGestures(
                    onDragStart = { drag = it.x },
                    onDragCancel = { drag = null },
                    onDragEnd = {
                        drag?.let { x ->
                            if (options.isNotEmpty() && size.width > 0)
                                latestSelect((x * options.size / size.width).toInt().coerceIn(0, options.lastIndex))
                        }
                        drag = null
                    }
                ) { change, _ -> drag = change.position.x }
            }
    ) {
        val gap = 0.dp
        val count = max(options.size, 1)
        val itemWidth = maxWidth / count
        val offset by animateDpAsState(
            targetValue = itemWidth * index,
            animationSpec = spring(StoreMotion.lensDampingRatio, StoreMotion.lensStiffness),
            label = "pill"
        )
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier.offset {
                    val x = drag?.let { (it - itemWidth.toPx() / 2).coerceIn(0f, itemWidth.toPx() * (count - 1)) }
                    IntOffset(x?.toInt() ?: (if (reduce) itemWidth * index else offset).roundToPx(), 0)
                }.width(itemWidth).fillMaxHeight()
                    .graphicsLayer {
                        scaleX = if (drag != null && !reduce) 1.04f else 1f
                        scaleY = if (drag != null && !reduce) 0.98f else 1f
                    }.storeLens(sampleBackdrop = glass)
            )
        }
        val width = with(LocalDensity.current) { maxWidth.toPx() }
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            val preview = drag?.takeIf { width > 0 }?.let { (it * count / width).toInt().coerceIn(0, count - 1) } ?: index
            options.forEachIndexed { i, option ->
                val isSelected = option.value == selected
                val source = remember { MutableInteractionSource() }
                val textColor = if (drag != null && preview == i) p.accent else p.text
                val iconColor = if (preview == i) p.accent else p.text
                Box(
                    modifier = Modifier
                        .width(itemWidth)
                        .heightIn(min = minHeight)
                        .jerreaderPressScale(source)
                        .clickable(interactionSource = source, indication = null, role = Role.Tab) {
                            if (!isSelected) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onSelect(option.value)
                            }
                        }
                        .semantics { this.selected = isSelected }
                        .then(option.testTag?.let { Modifier.testTag(it) } ?: Modifier),
                    contentAlignment = Alignment.Center
                ) {
                    if (stacked) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.padding(vertical = 4.dp)) {
                            option.icon?.let { JerreaderGlyph(it, iconColor, Modifier.size(17.dp).jerreaderBounce(isSelected)) }
                            Text(option.title, color = textColor, fontSize = 12.sp, lineHeight = 14.5.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, textAlign = TextAlign.Center)
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 6.dp)) {
                            option.icon?.let { JerreaderGlyph(it, iconColor, Modifier.size(15.dp).jerreaderBounce(isSelected)) }
                            Text(option.title, color = textColor, fontSize = 15.sp, lineHeight = 18.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

// endregion

// region Buttons

/** The one filled accent action of a screen: a capsule with a faint top light. */
@Composable
fun JerreaderPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: JerreaderIcon? = null,
    enabled: Boolean = true,
    height: Dp = 50.dp,
    fullWidth: Boolean = true,
    /** The accent glow under the button; iOS's borderedProminent bar buttons (校对照片 添加照片) have none. */
    glow: Boolean = true
) {
    val colors = jerreaderPalette
    val source = remember { MutableInteractionSource() }
    val base = if (fullWidth) modifier.fillMaxWidth() else modifier
    Box(
        modifier = base
            .heightIn(min = height)
            .jerreaderPressScale(source)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .storeButtonFill()
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            icon?.let { JerreaderGlyph(it, colors.store.buttonText, Modifier.size(18.dp)) }
            Text(text, color = colors.store.buttonText, fontSize = 17.sp, lineHeight = 20.5.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A quieter action: accent text on an accent tint. */
@Composable
fun JerreaderTintedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: JerreaderIcon? = null,
    enabled: Boolean = true,
    tint: Color = jerreaderPalette.store.text,
    height: Dp = 44.dp,
    fullWidth: Boolean = false,
    subtitle: String? = null,
    backgroundTint: Color? = null
) {
    val source = remember { MutableInteractionSource() }
    val base = if (fullWidth) modifier.fillMaxWidth() else modifier
    Box(
        modifier = base
            .heightIn(min = height)
            .jerreaderPressScale(source)
            .then(if (backgroundTint == null) Modifier.storePanel(StorePanelKind.SECONDARY)
                  else Modifier.background(backgroundTint, RoundedCornerShape(jerreaderPalette.store.radii.secondaryButton.dp)))
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            icon?.let { JerreaderGlyph(it, tint, Modifier.size(16.dp)) }
            val ink = tint.copy(alpha = if (enabled) 1f else 0.45f)
            if (subtitle == null) {
                Text(text, color = ink, fontSize = 15.sp, lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(text, color = ink, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(subtitle, color = ink, fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

// endregion

// region Covers

object JerreaderGeneratedCoverPalette {
    /** 藍 臙脂 松葉 柿 鈍色 藤 黄土 青磁: top and bottom of each wash. */
    val palettes: List<Pair<Long, Long>> = listOf(
        0x2C4A73L to 0x172A45L,
        0x8C3B4AL to 0x4E1F2BL,
        0x2F5D4EL to 0x18352CL,
        0xB45E3AL to 0x6E3420L,
        0x4B5563L to 0x262C35L,
        0x6A5A9EL to 0x3A2F5EL,
        0xA5793AL to 0x5E4320L,
        0x4E8A86L to 0x284B49L
    )

    /**
     * Stable across launches and platforms: `h = h * 31 + byte` over the
     * UTF-8 bytes, wrapping at 32 bits, as the Swift version does.
     */
    fun paletteIndex(title: String): Int {
        var hash = 0u
        for (byte in title.encodeToByteArray()) {
            hash = hash * 31u + byte.toUByte().toUInt()
        }
        return (hash % palettes.size.toUInt()).toInt()
    }
}

/** The cover of a book that has none: an ink-wash pair chosen by the title. */
@Composable
fun JerreaderGeneratedCover(
    title: String,
    modifier: Modifier = Modifier,
    author: String? = null,
    compact: Boolean = false,
    showsText: Boolean = true
) {
    val (top, bottom) = JerreaderGeneratedCoverPalette.palettes[JerreaderGeneratedCoverPalette.paletteIndex(title)]
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(jerreaderHex(top), jerreaderHex(bottom)))),
        contentAlignment = Alignment.Center
    ) {
        if (showsText) Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
            modifier = Modifier.padding(if (compact) 10.dp else 16.dp)
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = if (compact) 14.sp else 19.sp,
                lineHeight = if (compact) 17.sp else 23.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(
                Modifier
                    .width(if (compact) 22.dp else 30.dp)
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.5f))
            )
            if (!author.isNullOrBlank()) {
                Text(
                    text = author,
                    color = Color.White.copy(alpha = 0.75f),
                    fontSize = if (compact) 10.sp else 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// endregion
