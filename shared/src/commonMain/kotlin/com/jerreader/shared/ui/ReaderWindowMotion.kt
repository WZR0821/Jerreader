package com.jerreader.shared.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.toSize
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 3.0.0 SPEC 9.3 and A.5: a reader window grows out of the tapped character and goes back into it.
// The window is laid out at its final size from the start; only scale, corner and opacity move.

/** The size of the character the window starts from and ends in. */
private val WINDOW_SEED = 24.dp
private val WINDOW_SEED_CORNER = 48.dp
private const val ROW_FIRST_MILLIS = 210f
private const val ROW_STEP_MILLIS = 85f
private const val ROW_FADE_MILLIS = 380f
private const val ROWS_END_MILLIS = ROW_FIRST_MILLIS + 2 * ROW_STEP_MILLIS + ROW_FADE_MILLIS

/** How far row `index` of a window's content (header, body, action row) has faded in. */
internal val LocalReaderWindowRow = compositionLocalOf<(Int) -> Float> { { 1f } }

internal fun Modifier.readerWindowRow(index: Int): Modifier = composed {
    val row = LocalReaderWindowRow.current
    graphicsLayer { alpha = row(index) }
}

/** One window's appearance. */
internal class ReaderWindowAppear {
    val place = Animatable(0f)
    val size = Animatable(0f)
    val fade = Animatable(0f)
    /** Milliseconds since the content started to come in. */
    val rows = Animatable(0f)
    var bounds by mutableStateOf<Rect?>(null)

    fun row(index: Int): Float =
        ((rows.value - ROW_FIRST_MILLIS - index * ROW_STEP_MILLIS) / ROW_FADE_MILLIS).coerceIn(0f, 1f)

    fun corner(card: Dp): Dp = lerp(WINDOW_SEED_CORNER, card, size.value.coerceIn(0f, 1f))
}

@Composable
internal fun rememberReaderWindowAppear(): ReaderWindowAppear {
    val reduceMotion = LocalJerreaderReduceMotion.current
    val appear = remember { ReaderWindowAppear() }
    LaunchedEffect(Unit) {
        if (reduceMotion) {
            appear.place.snapTo(1f)
            appear.size.snapTo(1f)
            appear.rows.snapTo(ROWS_END_MILLIS)
            appear.fade.animateTo(1f, JerreaderMotion.reduced())
        } else {
            launch { appear.fade.animateTo(1f, tween(90)) }
            launch { appear.place.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 330f)) }
            launch {
                delay(70)
                appear.size.animateTo(1f, spring(dampingRatio = 0.74f, stiffness = 210f))
            }
            appear.rows.animateTo(ROWS_END_MILLIS, tween(ROWS_END_MILLIS.toInt(), easing = LinearEasing))
        }
    }
    return appear
}

/** [origin] is the tapped character, px in the root of the window's composition; null only fades. */
internal fun Modifier.readerWindowAppear(appear: ReaderWindowAppear, origin: () -> Offset?): Modifier = composed {
    val from by rememberUpdatedState(origin)
    onGloballyPositioned { appear.bounds = Rect(it.positionInRoot(), it.size.toSize()) }
        .graphicsLayer {
            alpha = appear.fade.value.coerceIn(0f, 1f)
            val bounds = appear.bounds ?: return@graphicsLayer
            val point = from() ?: return@graphicsLayer
            if (bounds.width <= 0f || bounds.height <= 0f) return@graphicsLayer
            val grown = appear.size.value
            val startX = min(1f, WINDOW_SEED.toPx() / bounds.width)
            val startY = min(1f, WINDOW_SEED.toPx() / bounds.height)
            scaleX = startX + (1f - startX) * grown
            scaleY = startY + (1f - startY) * grown
            val left = 1f - appear.place.value
            translationX = (point.x - bounds.center.x) * left
            translationY = (point.y - bounds.center.y) * left
        }
}

/** A window that just closed: where it was (px) and the character it came from, null when that is gone. */
class ReaderWindowClosing(val frame: Rect, val anchor: Offset?)

/**
 * The paper of a closed window drawing back into its character, or fading where it stood. It takes
 * no touch and says nothing to TalkBack: the window itself is already gone.
 */
@Composable
fun ReaderWindowClosingShell(closing: ReaderWindowClosing, onFinished: () -> Unit) {
    val reduceMotion = LocalJerreaderReduceMotion.current
    val progress = remember(closing) { Animatable(0f) }
    val finished by rememberUpdatedState(onFinished)
    LaunchedEffect(closing) {
        progress.animateTo(
            1f,
            if (reduceMotion) JerreaderMotion.reduced() else spring(dampingRatio = 0.98f, stiffness = 300f)
        )
        finished()
    }
    val paper = translationCardPaper(jerreaderPalette)
    val card = JerreaderRadius.card
    val density = LocalDensity.current
    Box(
        Modifier
            .absoluteOffset { IntOffset(closing.frame.left.roundToInt(), closing.frame.top.roundToInt()) }
            .size(
                with(density) { closing.frame.width.toDp() },
                with(density) { closing.frame.height.toDp() }
            )
            .graphicsLayer {
                val gone = progress.value.coerceIn(0f, 1f)
                alpha = 1f - gone * gone
                val anchor = closing.anchor
                if (!reduceMotion && anchor != null && size.width > 0f && size.height > 0f) {
                    val startX = min(1f, WINDOW_SEED.toPx() / size.width)
                    val startY = min(1f, WINDOW_SEED.toPx() / size.height)
                    scaleX = 1f - (1f - startX) * gone
                    scaleY = 1f - (1f - startY) * gone
                    translationX = (anchor.x - closing.frame.center.x) * gone
                    translationY = (anchor.y - closing.frame.center.y) * gone
                    shape = RoundedCornerShape(lerp(card, WINDOW_SEED_CORNER, gone))
                } else {
                    shape = RoundedCornerShape(card)
                }
                clip = true
            }
            .background(paper)
            .clearAndSetSemantics { }
    )
}
