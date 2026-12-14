package com.jerreader.shared.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The press feedback of iOS in place of the Material ripple (2.10.0, SPEC 3.6):
 * the pressed thing darkens by 8% of the foreground (white in dark mode) and
 * settles back when let go, with the press / release springs of
 * [JerreaderMotion]. Rounded to the smaller of 12dp and the pressed thing's
 * half height, since an indication cannot know the shape it sits on.
 */
internal object JerreaderPressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource)
    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = -17

    private class PressNode(private val source: InteractionSource) :
        Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
        private val level = Animatable(0f)

        override fun onAttach() {
            coroutineScope.launch {
                var presses = 0
                source.interactions.collect { interaction ->
                    when (interaction) {
                        is PressInteraction.Press -> presses++
                        is PressInteraction.Release, is PressInteraction.Cancel -> presses = (presses - 1).coerceAtLeast(0)
                        else -> Unit
                    }
                    if (presses > 0) level.animateTo(1f, JerreaderMotion.press())
                    else level.animateTo(0f, JerreaderMotion.release())
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            val v = level.value
            if (v > 0.001f) {
                val dark = currentValueOf(LocalJerreaderColors).isDark
                val radius = minOf(12.dp.toPx(), size.minDimension / 2f)
                drawRoundRect(
                    color = (if (dark) Color.White else Color.Black).copy(alpha = 0.08f * v.coerceIn(0f, 1f)),
                    cornerRadius = CornerRadius(radius, radius)
                )
            }
        }
    }
}
