package com.jerreader.android.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.jerreader.shared.library.ReaderWindowPlacement
import com.jerreader.shared.ui.JerreaderRadius
import com.jerreader.shared.ui.ReaderWindowSized
import com.jerreader.shared.ui.jerreaderPalette
import kotlin.math.floor

/** The size the reader dragged a window to (3.0.0 SPEC 9.8), in dp; null: it sizes itself. Never stored. */
class ReaderWindowUserSize {
    var size by mutableStateOf<ReaderWindowPlacement.Size?>(null)
    var resizing by mutableStateOf(false)

    /** What composition draws from: while a corner is dragged it changes only every 8dp. */
    val shown: ReaderWindowSized? by derivedStateOf {
        size?.let { own ->
            fun stepped(value: Double) = (if (resizing) floor(value / 8) * 8 else value).dp
            ReaderWindowSized(stepped(own.width), stepped(own.height), resizing)
        }
    }

    fun clear() {
        size = null
        resizing = false
    }
}

/**
 * The two bottom corners that resize a reader window, as iOS `ReaderWindowResizing`: a 44 target
 * astride each, 16 in from the side (the text starts there) and 24 up from the foot, with an arc on
 * the one farther from its screen edge. Drawn over the card, so the card's own touches are unchanged.
 */
@Composable
internal fun BoxScope.ReaderWindowCorners(
    userSize: ReaderWindowUserSize,
    window: ReaderWindowLayoutState,
    /** The window's new top left (px of the floating layer), for the caller's header drag. */
    onMoved: (Float, Float) -> Unit,
    /** Double tap: the caller forgets the place too. */
    onReset: () -> Unit
) {
    val scale = LocalDensity.current.density
    val moved by rememberUpdatedState(onMoved)
    val reset by rememberUpdatedState(onReset)
    var arcOnLeft by remember { mutableStateOf(false) }
    var dragged by remember { mutableStateOf<ReaderWindowPlacement.Corner?>(null) }

    fun frame() = ReaderWindowPlacement.Rect(
        x = (window.placedX / scale).toDouble(),
        y = (window.placedY / scale).toDouble(),
        width = (window.placedWidthPx / scale).toDouble(),
        height = (window.placedHeightPx / scale).toDouble()
    )
    fun resize(from: ReaderWindowPlacement.Rect, corner: ReaderWindowPlacement.Corner, dx: Double, dy: Double) {
        val bounds = window.movementBounds ?: return
        if (!bounds.isUsable) return
        val result = ReaderWindowPlacement.resized(from, corner, dx, dy, bounds)
        userSize.size = ReaderWindowPlacement.Size(result.width, result.height)
        moved((result.x * scale).toFloat(), (result.y * scale).toFloat())
    }

    Box(
        Modifier.matchParentSize().onGloballyPositioned { at ->
            arcOnLeft = at.positionInRoot().x + at.size.width / 2f > at.findRootCoordinates().size.width / 2f
        }
    )
    for (corner in ReaderWindowPlacement.Corner.entries) {
        val left = corner == ReaderWindowPlacement.Corner.BOTTOM_LEFT
        val far = if (arcOnLeft) ReaderWindowPlacement.Corner.BOTTOM_LEFT else ReaderWindowPlacement.Corner.BOTTOM_RIGHT
        val showsArc = corner == (dragged ?: far)
        var pressed by remember { mutableStateOf(false) }
        val color = if (pressed) MaterialTheme.colorScheme.onSurface
            else jerreaderPalette.secondaryText.copy(alpha = 0.6f)
        fun step(points: Double) = resize(frame(), corner, if (left) -points else points, points)
        Canvas(
            Modifier
                .align(if (left) AbsoluteAlignment.BottomLeft else AbsoluteAlignment.BottomRight)
                .absoluteOffset(x = if (left) (-28).dp else 28.dp, y = 20.dp)
                .size(44.dp)
                .systemGestureExclusion()
                .then(
                    if (showsArc) Modifier
                        .testTag("window-resize-handle")
                        .semantics {
                            contentDescription = "调整窗口大小"
                            customActions = listOf(
                                CustomAccessibilityAction("放大") { step(40.0); true },
                                CustomAccessibilityAction("缩小") { step(-40.0); true }
                            )
                        }
                    else Modifier
                )
                .pointerInput(userSize, window, scale) {
                    // Counted between the touches themselves: a busy page may see them late.
                    var tapped = 0L
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val again = down.uptimeMillis - tapped < viewConfiguration.doubleTapTimeoutMillis
                        tapped = 0L
                        pressed = true
                        var start: ReaderWindowPlacement.Rect? = null
                        var total = Offset.Zero
                        try {
                            do {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                total += change.positionChange()
                                // Nothing until the finger really moves.
                                if (start == null && total.getDistance() > viewConfiguration.touchSlop) {
                                    start = frame()
                                    userSize.resizing = true
                                    dragged = corner
                                }
                                start?.let { from ->
                                    change.consume()
                                    resize(from, corner, (total.x / scale).toDouble(), (total.y / scale).toDouble())
                                }
                                if (!change.pressed && start == null && !change.isConsumed) {
                                    change.consume()
                                    if (again) {
                                        userSize.clear()
                                        reset()
                                    } else if (change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                        tapped = change.uptimeMillis
                                    }
                                }
                            } while (change.pressed)
                        } finally {
                            pressed = false
                            userSize.resizing = false
                            dragged = null
                        }
                    }
                }
        ) {
            if (!showsArc) return@Canvas
            // Concentric with the card's corner, the stroke inside its edge. The corner is at
            // (28, 24) of the left target and (16, 24) of the right one.
            val card = JerreaderRadius.card.toPx()
            val radius = card - 1.5.dp.toPx()
            val centre = Offset(if (left) 28.dp.toPx() + card else 16.dp.toPx() - card, 24.dp.toPx() - card)
            drawArc(
                color = color,
                startAngle = (if (left) 135f else 45f) - 28f,
                sweepAngle = 56f,
                useCenter = false,
                topLeft = Offset(centre.x - radius, centre.y - radius),
                size = Size(radius * 2, radius * 2),
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}
