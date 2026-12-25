package com.jerreader.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderLearningType
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** One button behind a row, as an iOS `swipeActions` button. */
internal class SwipeAction(val title: String, val icon: JerreaderIcon?, val color: Color, val run: () -> Unit)

/**
 * iOS `swipeActions` on a list row: a drag to the right shows [leading], to the left [trailing]; let go past half
 * the button and it stays open, drag past 55% of the row and the action runs at once (`allowsFullSwipe`). Vertical
 * drags stay with the list.
 */
@Composable
internal fun SwipeActionRow(
    leading: SwipeAction?,
    trailing: SwipeAction?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val button = with(density) { 84.dp.toPx() }
    var rowWidth by remember { mutableIntStateOf(0) }
    val shift = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    fun close() { scope.launch { shift.animateTo(0f) } }
    Box(
        modifier.onSizeChanged { rowWidth = it.width }.clipToBounds().draggable(
            state = rememberDraggableState { delta ->
                val next = (shift.value + delta).coerceIn(
                    if (trailing != null) -rowWidth.toFloat() else 0f,
                    if (leading != null) rowWidth.toFloat() else 0f
                )
                scope.launch { shift.snapTo(next) }
            },
            orientation = Orientation.Horizontal,
            onDragStopped = { velocity ->
                val x = shift.value
                val action = if (x > 0) leading else trailing
                when {
                    action == null || x == 0f -> shift.animateTo(0f)
                    rowWidth > 0 && abs(x) > rowWidth * 0.55f -> {
                        action.run()
                        shift.animateTo(0f)
                    }
                    // A flick back towards closed wins over the distance.
                    velocity * x < 0f && abs(velocity) > 800f -> shift.animateTo(0f)
                    abs(x) > button / 2 || velocity * x > 0f && abs(velocity) > 800f ->
                        shift.animateTo(if (x > 0) button else -button)
                    else -> shift.animateTo(0f)
                }
            }
        )
    ) {
        val x = shift.value
        val action = if (x > 0) leading else if (x < 0) trailing else null
        if (action != null) Box(
            Modifier.matchParentSize(),
            contentAlignment = if (x > 0) Alignment.CenterStart else Alignment.CenterEnd
        ) {
            Column(
                Modifier.width(with(density) { abs(x).toDp() }).fillMaxHeight()
                    .padding(horizontal = 4.dp, vertical = 5.dp)
                    .clip(RoundedCornerShape(16.dp)).background(action.color)
                    .clickable(role = Role.Button) {
                        close()
                        action.run()
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
            ) {
                action.icon?.let { JerreaderGlyph(it, Color.White, Modifier.size(20.dp)) }
                Text(action.title, color = Color.White, style = JerreaderLearningType.caption, maxLines = 1, overflow = TextOverflow.Clip)
            }
        }
        Box(Modifier.offset { IntOffset(shift.value.roundToInt(), 0) }) {
            content()
            // Open, a tap on the row closes it instead of opening the word.
            if (x != 0f) Box(
                Modifier.matchParentSize().clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = ::close
                )
            )
        }
    }
}
