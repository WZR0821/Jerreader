package com.jerreader.shared.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

/** Which side of the bubble its arrow is on. */
internal enum class PopoverArrow { LEFT, RIGHT, TOP, BOTTOM }

/** Where the bubble goes, arrow room included on all four sides, and where along its edge the arrow points. */
internal data class PopoverPlace(val offset: IntOffset, val arrow: PopoverArrow, val along: Float)

/**
 * Where iOS 26 puts a popover: beside its button with the arrow level with it when the bubble fits there, right before
 * left; otherwise above it, and only then below. [popup] is the bubble with [reach], the arrow's length, on every side.
 */
internal fun placePopover(anchor: IntRect, window: IntSize, popup: IntSize, top: Int, bottom: Int, reach: Int, margin: Int, corner: Int): PopoverPlace {
    val centerX = anchor.left + anchor.width / 2f
    val centerY = anchor.top + anchor.height / 2f
    val bodyWidth = popup.width - 2 * reach
    val bodyHeight = popup.height - 2 * reach
    val low = top + margin
    val high = window.height - bottom - margin
    val sideTop = (centerY - popup.height / 2f).roundToInt()
    if (sideTop + reach >= low && sideTop + reach + bodyHeight <= high) {
        if (anchor.right + reach + bodyWidth <= window.width - margin) {
            return PopoverPlace(IntOffset(anchor.right, sideTop), PopoverArrow.LEFT, popup.height / 2f)
        }
        if (anchor.left - reach - bodyWidth >= margin) {
            return PopoverPlace(IntOffset(anchor.left - popup.width, sideTop), PopoverArrow.RIGHT, popup.height / 2f)
        }
    }
    val x = (centerX - popup.width / 2f).roundToInt()
        .coerceIn(margin - reach, maxOf(margin - reach, window.width - margin + reach - popup.width))
    // The arrow keeps off the round corners.
    val from = (reach + corner).toFloat()
    val along = (centerX - x).coerceIn(from, maxOf(from, popup.width - from))
    return if (anchor.top - reach - bodyHeight >= low) {
        PopoverPlace(IntOffset(x, anchor.top - popup.height), PopoverArrow.BOTTOM, along)
    } else {
        // Nothing fits: below, but never past the bottom of the screen.
        val y = minOf(anchor.bottom, maxOf(low - reach, high - bodyHeight - reach))
        PopoverPlace(IntOffset(x, y), PopoverArrow.TOP, along)
    }
}

/** A 34-corner bubble inside [size] with [reach] clear around it and the arrow filling that room on one side. */
private class PopoverShape(private val arrow: PopoverArrow, private val along: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val reach = PopoverReach.toPx()
        val half = 16.dp.toPx()
        val body = Path().apply {
            addRoundRect(RoundRect(Rect(reach, reach, size.width - reach, size.height - reach), CornerRadius(PopoverCorner.toPx())))
        }
        // Drawn pointing up from the bubble's edge, then turned to its side.
        fun at(across: Float, up: Float): Offset = when (arrow) {
            PopoverArrow.TOP -> Offset(along + across, reach - up)
            PopoverArrow.BOTTOM -> Offset(along + across, size.height - reach + up)
            PopoverArrow.LEFT -> Offset(reach - up, along + across)
            PopoverArrow.RIGHT -> Offset(size.width - reach + up, along + across)
        }
        val point = Path().apply {
            fun curve(a: Offset, b: Offset, c: Offset) = cubicTo(a.x, a.y, b.x, b.y, c.x, c.y)
            val overlap = -1f
            at(-half, overlap).let { moveTo(it.x, it.y) }
            curve(at(-half * 0.5f, 0f), at(-half * 0.3f, reach), at(0f, reach))
            curve(at(half * 0.3f, reach), at(half * 0.5f, 0f), at(half, overlap))
            close()
        }
        Outline.Generic(Path.combine(PathOperation.Union, body, point))
    }
}

/**
 * iOS's popover: a 240-wide bubble whose arrow points at the thing that opened it. Call it inside the Box that holds
 * that thing and nothing else: the popup is placed against its parent's bounds. Tapping elsewhere or going back closes it.
 */
@Composable
fun JerreaderPopover(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = jerreaderPalette
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val reduced = LocalJerreaderReduceMotion.current
    val top = WindowInsets.safeDrawing.getTop(density)
    val bottom = WindowInsets.safeDrawing.getBottom(density)
    var place by remember { mutableStateOf<PopoverPlace?>(null) }
    val position = remember(density, window, top, bottom) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize
            ): IntOffset = with(density) {
                placePopover(
                    anchorBounds, window, popupContentSize, top, bottom,
                    PopoverReach.roundToPx(), 10.dp.roundToPx(), PopoverCorner.roundToPx()
                )
            }.also { place = it }.offset
        }
    }
    Popup(popupPositionProvider = position, onDismissRequest = onDismissRequest, properties = PopupProperties(focusable = true)) {
        // A popup is a window of its own and would take the system's density back (see JerreaderDialog).
        CompositionLocalProvider(LocalDensity provides density) {
            val spot = place
            val appear = remember { Animatable(0f) }
            LaunchedEffect(spot != null) {
                if (spot != null) appear.animateTo(1f, if (reduced) JerreaderMotion.reduced() else JerreaderMotion.stateChange())
            }
            val shape = remember(spot) { PopoverShape(spot?.arrow ?: PopoverArrow.TOP, spot?.along ?: 0f) }
            Column(
                modifier
                    .graphicsLayer {
                        alpha = appear.value.coerceIn(0f, 1f)
                        if (!reduced && spot != null) {
                            val scale = 0.86f + 0.14f * appear.value
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = when (spot.arrow) {
                                PopoverArrow.LEFT -> TransformOrigin(0f, 0.5f)
                                PopoverArrow.RIGHT -> TransformOrigin(1f, 0.5f)
                                PopoverArrow.TOP -> TransformOrigin(spot.along / size.width, 0f)
                                PopoverArrow.BOTTOM -> TransformOrigin(spot.along / size.width, 1f)
                            }
                        }
                    }
                    .shadow(8.dp, shape, clip = false)
                    .background(palette.raisedPaper, shape)
                    .border(0.5.dp, palette.line, shape)
                    .padding(PopoverReach)
                    .width(240.dp)
                    .heightIn(max = with(density) { (window.height - top - bottom).toDp() } - 20.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 16.dp),
                content = content
            )
        }
    }
}

/** One full-width button of a popover: a 48-high grey capsule with a 17-point label, red when it destroys something. */
@Composable
private fun PopoverButton(title: String, destructive: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val palette = jerreaderPalette
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(palette.mutedSurface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            title,
            color = if (destructive) palette.destructive else palette.accent,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            textAlign = TextAlign.Center
        )
    }
}

/**
 * iOS's `confirmationDialog`: a bold title, a grey line and the one thing it does. There is no 取消, as on iOS: a tap
 * anywhere else is the way out. Put it in the Box around the button that asks (see [JerreaderPopover]).
 */
@Composable
fun JerreaderConfirmPopover(
    title: String,
    message: String,
    action: String,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
    destructive: Boolean = false,
    actionModifier: Modifier = Modifier
) {
    JerreaderPopover(onDismissRequest) {
        Text(
            title,
            Modifier.fillMaxWidth().padding(horizontal = 14.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
        )
        Text(
            message,
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 20.dp),
            color = jerreaderPalette.secondaryText,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = MaterialTheme.typography.bodyMedium.fontSize * 1.34f)
        )
        PopoverButton(action, destructive, actionModifier) { onDismissRequest(); onConfirm() }
    }
}

/** One command of [JerreaderCommandPopover]. */
internal class PopoverCommand(val title: String, val destructive: Boolean = false, val perform: () -> Unit)

/** iOS's `confirmationDialog` with a title alone and several commands: a book held on the home shelf or the desk. */
@Composable
internal fun JerreaderCommandPopover(title: String, commands: List<PopoverCommand>, onDismissRequest: () -> Unit) {
    JerreaderPopover(onDismissRequest) {
        Text(
            title,
            Modifier.fillMaxWidth().padding(horizontal = 14.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center
        )
        Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            commands.forEach { command ->
                PopoverButton(command.title, command.destructive) { onDismissRequest(); command.perform() }
            }
        }
    }
}

private val PopoverReach = 13.dp
private val PopoverCorner = 34.dp
