package com.jerreader.shared.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import com.jerreader.shared.library.PageBookmark
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jerreader.shared.library.ReaderRuler
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.TimeSource

// 章节刻度尺 (3.0.0 SPEC 9.6), iOS ReaderChromeViews.swift. The rules are
// ReaderRuler's; these are its drawing and the state the reader keeps for it.

/** What the overlay draws while a finger drags the ruler; [bounds] is the ruler's row in the window. */
internal data class ReaderRulerDrag(
    val bounds: Rect,
    val value: Double,
    val marks: List<Int>,
    val mirrored: Boolean,
    val tip: String
)

internal data class ReaderRulerSheet(val id: Int, val turnsBack: Boolean)

/** One per open reader, shared by the bar, [ReaderRulerSheets] and [ReaderRulerOverlay]. */
@Stable
class ReaderRulerState {
    internal var drag by mutableStateOf<ReaderRulerDrag?>(null)
    internal var sheets by mutableStateOf(emptyList<ReaderRulerSheet>())
        private set
    internal var origin by mutableStateOf(ReaderRuler.Origin())
        private set
    /** Bumped by the pill, so the bar slides to [returnTarget]. */
    internal var returnRequest by mutableStateOf(0)
        private set
    internal var returnTarget: Double? = null
        private set
    private var riffle: ReaderRuler.Riffle? = null
    private var sheetSerial = 0
    private var place: String? = null
    /** Places reported for a moment after this are the ruler's own jump landing. */
    private var jumpedAt: TimeSource.Monotonic.ValueTimeMark? = null
    private var turnedAt: TimeSource.Monotonic.ValueTimeMark? = null

    /** The book reports where it is; a new place the ruler did not ask for is a page turn. */
    fun arrived(at: String) {
        val previous = place
        place = at
        if (previous == null || previous == at || riffle != null) return
        if (jumpedAt?.let { it.elapsedNow().inWholeMilliseconds < JUMP_SETTLE_MILLIS } == true) return
        // One turn can be reported twice (a vertical page's cut, then Readium).
        if (turnedAt?.let { it.elapsedNow().inWholeMilliseconds < SAME_TURN_MILLIS } == true) return
        turnedAt = TimeSource.Monotonic.markNow()
        origin = ReaderRuler.pageTurned(origin)
    }

    internal fun startDrag(value: Double) {
        riffle = ReaderRuler.Riffle(lastCell = value * ReaderRuler.LAST_CELL)
    }

    internal fun turnSheet(value: Double, ms: Long, reduceMotion: Boolean) {
        val state = riffle ?: return
        val step = ReaderRuler.riffle(state, ms.toDouble(), value * ReaderRuler.LAST_CELL, reduceMotion)
        riffle = step.state
        val turnsBack = step.sheetTurnsBack ?: return
        sheets = sheets + ReaderRulerSheet(++sheetSerial, turnsBack)
    }

    internal fun endSheet(id: Int) {
        sheets = sheets.filter { it.id != id }
    }

    internal fun endDrag(from: Double, to: Double?) {
        riffle = null
        drag = null
        if (to != null && to != from) {
            origin = ReaderRuler.dragged(origin, from, to)
            jumpedAt = TimeSource.Monotonic.markNow()
        }
    }

    internal fun takeOrigin(): Double? {
        val target = origin.place ?: return null
        origin = ReaderRuler.Origin()
        jumpedAt = TimeSource.Monotonic.markNow()
        returnTarget = target
        returnRequest += 1
        return target
    }

    /** The bar's side of [takeOrigin]; null once taken, or too late to matter. */
    internal fun consumeReturn(): Double? {
        val target = returnTarget
        returnTarget = null
        val recent = jumpedAt?.let { it.elapsedNow().inWholeMilliseconds < JUMP_SETTLE_MILLIS } == true
        return target?.takeIf { recent }
    }

    private companion object {
        const val JUMP_SETTLE_MILLIS = 1_500L
        const val SAME_TURN_MILLIS = 400L
    }
}

/**
 * The tube (`rise` 0) and the standing ticks (`rise` 1), raised about the
 * finger by `lift`. Cell i sits at 11 + (width − 22) × i ÷ 60.
 */
internal fun DrawScope.drawReaderRuler(
    left: Float,
    width: Float,
    baseline: Float,
    value: Double,
    rise: Float,
    lift: Float,
    marks: List<Int>,
    mirrored: Boolean,
    accent: Color,
    ink: Color,
    soft: Color
) {
    val inset = (ReaderRuler.THUMB_SIZE / 2).toFloat().dp.toPx()
    val usable = max(width - inset * 2, 1f)
    val start = left + inset
    val last = ReaderRuler.LAST_CELL
    val standing = rise.coerceIn(0f, 1f)
    val tube = 3.dp.toPx()

    if (standing < 1f) {
        val radius = CornerRadius(tube / 2, tube / 2)
        drawRoundRect(
            ink.copy(alpha = 0.16f * (1 - standing)),
            topLeft = Offset(start, baseline - tube),
            size = Size(usable, tube),
            cornerRadius = radius
        )
        val filled = usable * value.toFloat().coerceIn(0f, 1f)
        drawRoundRect(
            accent.copy(alpha = 0.74f * (1 - standing)),
            topLeft = Offset(if (mirrored) start + usable - filled else start, baseline - tube),
            size = Size(filled, tube),
            cornerRadius = radius
        )
    }
    if (rise <= 0f) return
    val current = ReaderRuler.tick(value)
    // Narrow rows keep a gap between neighbours.
    val tickWidth = min(2.dp.toPx(), usable / last * 0.6f)
    for (cell in 0..last) {
        val isCurrent = cell == current
        val isMark = cell in marks
        val base = if (isCurrent) 14.dp else if (isMark) 12.dp else 7.dp
        val raised = 1f + (ReaderRuler.scale(cell, value * last).toFloat() - 1f) * lift
        val height = max(tube, base.toPx() * raised * rise)
        val color = if (isCurrent) accent else if (isMark) ink else soft
        val x = start + usable * (if (mirrored) last - cell else cell) / last
        drawRoundRect(
            color.copy(alpha = color.alpha * standing),
            topLeft = Offset(x - tickWidth / 2, baseline - height),
            size = Size(tickWidth, height),
            cornerRadius = CornerRadius(tickWidth / 2, tickWidth / 2)
        )
    }
}

/**
 * The blank sheets that turn while the ruler is dragged: over the page, under
 * the bars, taking no touch.
 */
@Composable
fun ReaderRulerSheets(
    state: ReaderRulerState,
    pageColor: Color,
    spineOnRight: Boolean,
    modifier: Modifier = Modifier
) {
    Box(modifier.fillMaxSize()) {
        state.sheets.forEach { sheet ->
            key(sheet.id) {
                val turn = remember { Animatable(0f) }
                LaunchedEffect(Unit) {
                    turn.animateTo(
                        1f,
                        tween(ReaderRuler.SHEET_DURATION.toInt(), easing = CubicBezierEasing(0.45f, 0f, 0.55f, 1f))
                    )
                    state.endSheet(sheet.id)
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val away = if (spineOnRight) 90f else -90f
                            val progress = if (sheet.turnsBack) 1f - turn.value else turn.value
                            rotationY = away * progress
                            transformOrigin = TransformOrigin(if (spineOnRight) 1f else 0f, 0.5f)
                            cameraDistance = 16f * density
                            shadowElevation = 10.dp.toPx()
                        }
                        .background(pageColor)
                        .background(
                            Brush.horizontalGradient(
                                if (spineOnRight) {
                                    listOf(Color.Black.copy(alpha = 0.07f), Color.Transparent, Color.Black.copy(alpha = 0.14f))
                                } else {
                                    listOf(Color.Black.copy(alpha = 0.14f), Color.Transparent, Color.Black.copy(alpha = 0.07f))
                                }
                            )
                        )
                )
            }
        }
    }
}

/**
 * Over the bars: the ruler being dragged (its ticks reach above the bar) with
 * its little sign, 回到原处, and the thin tube of an immersive page whose bars
 * are away. Only the pill takes touches.
 */
@Composable
fun ReaderRulerOverlay(
    state: ReaderRulerState,
    progress: Double,
    pageColor: Color,
    mirrored: Boolean,
    showsTube: Boolean,
    pillBottom: Dp,
    tubeBottom: Dp,
    onSeek: (Double) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = jerreaderPalette
    val ink = MaterialTheme.colorScheme.onSurface
    val soft = colors.secondaryText.copy(alpha = 0.55f)
    val reduced = LocalJerreaderReduceMotion.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
        if (showsTube) {
            Canvas(Modifier.fillMaxSize()) {
                val side = (34 - ReaderRuler.THUMB_SIZE / 2).toFloat().dp.toPx()
                drawReaderRuler(
                    left = side,
                    width = size.width - side * 2,
                    baseline = size.height - tubeBottom.toPx(),
                    value = progress,
                    rise = 0f,
                    lift = 0f,
                    marks = emptyList(),
                    mirrored = mirrored,
                    accent = colors.accent,
                    ink = ink,
                    soft = soft
                )
            }
        }
        state.drag?.let { drag ->
            val lift = remember { Animatable(if (reduced) 1f else 0f) }
            LaunchedEffect(Unit) { lift.animateTo(1f, tween(120)) }
            Canvas(Modifier.fillMaxSize()) {
                drawReaderRuler(
                    left = drag.bounds.left - origin.x,
                    width = drag.bounds.width,
                    baseline = drag.bounds.bottom - origin.y - 1.dp.toPx(),
                    value = drag.value,
                    rise = 1f,
                    lift = lift.value,
                    marks = drag.marks,
                    mirrored = drag.mirrored,
                    accent = colors.accent,
                    ink = ink,
                    soft = soft
                )
            }
            if (drag.tip.isNotEmpty()) {
                Text(
                    text = drag.tip,
                    modifier = Modifier
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(
                                constraints.copy(minWidth = 0, minHeight = 0, maxWidth = min(drag.bounds.width.roundToInt(), constraints.maxWidth))
                            )
                            val inset = (ReaderRuler.THUMB_SIZE / 2).toFloat().dp.toPx()
                            val usable = max(drag.bounds.width - inset * 2, 1f)
                            val share = ReaderRuler.tipCentre(drag.value, drag.mirrored).toFloat()
                            val centre = drag.bounds.left - origin.x + inset + usable * share
                            // Clear of the tallest raised tick (14 × 2.68) and the finger.
                            val bottom = drag.bounds.bottom - origin.y - 48.dp.toPx()
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                val x = (centre - placeable.width / 2f).roundToInt()
                                    .coerceIn(0, max(constraints.maxWidth - placeable.width, 0))
                                placeable.place(x, (bottom - placeable.height).roundToInt())
                            }
                        }
                        // iOS's capsule is material with no shadow; the hairline keeps it off the page here.
                        .background(pageColor, CircleShape)
                        .border(0.5.dp, colors.line, CircleShape)
                        .padding(horizontal = 13.dp, vertical = 5.dp)
                        .testTag("reader-ruler-tip"),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis
                )
            }
        }
        val percent = ReaderRuler.originPercent(state.origin, progress, dragging = state.drag != null)
        var shown by remember { mutableStateOf(0) }
        if (percent != null) shown = percent
        AnimatedVisibility(
            visible = percent != null,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = pillBottom),
            enter = if (reduced) fadeIn() else fadeIn() + scaleIn(initialScale = 0.8f) + slideInVertically { it / 2 },
            exit = if (reduced) fadeOut() else fadeOut() + scaleOut(targetScale = 0.8f) + slideOutVertically { it / 2 }
        ) {
            Box(
                Modifier
                    .height(46.dp)
                    .jerreaderElevation(JerreaderElevation.RAISED, CircleShape)
                    .clip(CircleShape)
                    .background(pageColor, CircleShape)
                    .border(0.5.dp, colors.line, CircleShape)
                    .clickable(role = Role.Button) { state.takeOrigin()?.let(onSeek) }
                    .padding(horizontal = 20.dp)
                    .testTag("reader-return-origin"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "回到原处 $shown%",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent,
                    maxLines = 1
                )
            }
        }
    }
}


/** Pure drawing above Readium or the comic page. No pointer or accessibility target. */
@Composable
fun ReaderBookmarkFlag(page: String, marked: Boolean, event: Int, chrome: Boolean, inset: androidx.compose.ui.unit.Dp) {
    val reduced = LocalJerreaderReduceMotion.current
    val colors = jerreaderPalette
    val p = colors.store
    val ink = when (p.theme) {
        StoreTheme.CONCRETE -> androidx.compose.ui.graphics.Color(if (colors.isDark) 0xff8e9599 else 0xff5b6167)
        StoreTheme.NATIVE -> p.accent
        else -> p.ribbon
    }
    key(page) {
        val seen = remember { intArrayOf(event) }
        var sample by remember { mutableStateOf<PageBookmark.Frame?>(null) }
        LaunchedEffect(event, reduced) {
            if (seen[0] == event || reduced) {
                seen[0] = event
                sample = null
                return@LaunchedEffect
            }
            seen[0] = event
            val initial = sample?.length ?: 10.0
            suspend fun travel(offset: Int, duration: Int) {
                val start = withFrameNanos { it }
                var elapsed = 0
                do {
                    sample = PageBookmark.frame(marked, event, offset + elapsed, initial)
                    if (elapsed == duration) break
                    elapsed = withFrameNanos { ((it - start) / 1_000_000L).toInt().coerceIn(0, duration) }
                } while (true)
            }
            if (event > 0) {
                travel(0, 520)
                kotlinx.coroutines.delay(1200)
                travel(1720, 240)
            } else travel(0, 240)
            sample = null
        }
        val frame = sample ?: PageBookmark.frame(marked, 0, 0)
        if (frame.length > 0) Canvas(Modifier.fillMaxSize()) {
            val x = size.width - 56.dp.toPx()
            val height = frame.length.toFloat().dp.toPx().coerceAtMost(if (chrome) 44.dp.toPx() else maxOf(10.dp.toPx(), inset.toPx()))
            val tip = x + frame.tip.toFloat().dp.toPx()
            val half = 5.dp.toPx()
            drawPath(androidx.compose.ui.graphics.Path().apply {
                moveTo(x - half, 0f)
                lineTo(x + half, 0f)
                lineTo(tip + half, height)
                lineTo(tip, (height - 3.dp.toPx()).coerceAtLeast(0f))
                lineTo(tip - half, height)
                close()
            }, ink)
        }
    }
}
