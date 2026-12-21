@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.jerreader.shared.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * The rubber band of an iOS scroll view in place of Android's stretch (2.10.0,
 * R2 A5): past an end the content follows the finger with growing resistance,
 * `d * (1 - 1 / (x * 0.55 / d + 1))` for a pull of x on a viewport d (the
 * UIScrollView curve), and settles back on a critically damped spring when
 * let go. A fling that runs into the end overshoots a little, in proportion
 * to its speed, and comes back. Provided to every scrollable in the app by
 * [JerreaderTheme]; the system's own effect is not used.
 */
internal object JerreaderRubberBandFactory : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = RubberBandOverscrollEffect()
    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = 0x52424e44
}

internal fun rubberBandDisplacement(pull: Float, viewport: Float): Float {
    if (viewport <= 0f || pull == 0f) return 0f
    val x = abs(pull)
    return sign(pull) * viewport * min(0.10f, 1f - 1f / (x * 0.48f / viewport + 1f))
}

internal class RubberBandOverscrollEffect : OverscrollEffect {
    private var pull by mutableStateOf(Offset.Zero)
    private var viewport by mutableStateOf(IntSize.Zero)

    override val isInProgress: Boolean get() = pull != Offset.Zero

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset
    ): Offset {
        // Only a finger pulls the band; flings and programmatic scrolls stop at the end.
        if (source != NestedScrollSource.UserInput) return performScroll(delta)
        var remaining = delta
        // A pull already out is taken back first.
        if (pull != Offset.Zero) {
            val undoX = undo(pull.x, delta.x)
            val undoY = undo(pull.y, delta.y)
            pull = Offset(pull.x + undoX, pull.y + undoY)
            remaining = Offset(delta.x - undoX, delta.y - undoY)
        }
        val consumed = performScroll(remaining)
        val left = remaining - consumed
        if (left != Offset.Zero) pull = Offset(pull.x + left.x, pull.y + left.y)
        return delta
    }

    /** How much of [delta] shortens [pull] (they point opposite ways). */
    private fun undo(pull: Float, delta: Float): Float = when {
        pull > 0f && delta < 0f -> max(delta, -pull)
        pull < 0f && delta > 0f -> min(delta, -pull)
        else -> 0f
    }

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        val consumed = performFling(velocity)
        val left = velocity - consumed
        // A fling that met the end: a small overshoot, then back.
        if (pull == Offset.Zero && (left.x != 0f || left.y != 0f)) {
            pull = Offset(
                (left.x * 0.05f).coerceIn(-viewport.width * 0.12f, viewport.width * 0.12f),
                (left.y * 0.05f).coerceIn(-viewport.height * 0.12f, viewport.height * 0.12f)
            )
        }
        val start = pull
        if (start == Offset.Zero) return
        animate(1f, 0f, animationSpec = spring(dampingRatio = 0.92f, stiffness = 290f, visibilityThreshold = 0.002f)) { fraction, _ ->
            pull = Offset(start.x * fraction, start.y * fraction)
        }
        pull = Offset.Zero
    }

    @Deprecated("Legacy Compose overscroll hook. New implementations should use OverscrollEffect.node.")
    override val effectModifier: Modifier = Modifier
        .onSizeChanged { viewport = it }
        .graphicsLayer {
            translationX = rubberBandDisplacement(pull.x, viewport.width.toFloat())
            translationY = rubberBandDisplacement(pull.y, viewport.height.toFloat())
        }
}
