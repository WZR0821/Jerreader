package com.jerreader.shared.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The system back gesture seen from shared code (2.10.0, R2 A5). The Android
 * host provides one through [LocalJerreaderBackGesture]; with none, back just
 * dismisses. [Observe] reports the gesture's progress (0..1) while it drags,
 * then either commits (released past the threshold) or cancels.
 */
interface JerreaderBackGesture {
    @Composable
    fun Observe(
        enabled: Boolean,
        onProgress: suspend (Float) -> Unit,
        onStart: () -> Unit,
        onCommit: suspend () -> Unit,
        onCancel: suspend () -> Unit
    )
}

/** Set once at start-up by the Android app; read as the local's default, so every window sees it. */
object JerreaderBackGestureRegistry {
    var host: JerreaderBackGesture? = null
}

val LocalJerreaderBackGesture = androidx.compose.runtime.staticCompositionLocalOf<JerreaderBackGesture?> { JerreaderBackGestureRegistry.host }

/** The floating (medium) sheet's inset from the sides and the bottom, and its corner radius, in dp (iOS 26, measured on the 430-wide simulator). */
private const val FLOAT_INSET_DP = 10f
private const val FLOAT_RADIUS_DP = 40f

/** The large sheet's top corner radius (iOS 26 measured about 36). */
private const val LARGE_RADIUS_DP = 36f

/** The two rests of a [JerreaderSheet], as iOS `presentationDetents([.medium, .large])`. */
enum class JerreaderSheetDetent { Medium, Large }

/**
 * The app's one bottom sheet (2.10.0, R2 A4/A5), the Android side of an iOS
 * system sheet: top corners 36dp at large and a floating 40dp-round card at medium, a 36 x 5 grabber, a
 * centred title with an optional trailing action capsule (iOS 完成), and two
 * detents. Medium is half the container, large is the container minus the
 * status bar. Dragging the header (grabber and title) moves it: it settles on
 * the nearer detent, a quick flick up or down goes to the next one, and
 * pulling medium well below its rest, or flicking it down, dismisses.
 *
 * Put it in a full-screen host (a dialog window with MATCH_PARENT, or the
 * root of a page); it fills that host, dims nothing itself (the dialog's own
 * dim shows), and a tap above the sheet dismisses. [content] gets the sheet
 * body below the header, with the navigation bar already kept clear, and
 * decides its own scrolling. Everything is read from the theme tokens, so it
 * follows light and dark and the accent.
 *
 * To use it elsewhere: `JerreaderSheet(title = "…", onDismiss = { … }) { … }`;
 * pass `allowMedium = false` for a sheet that only rests large, and
 * `actionLabel = null` for one without the trailing capsule.
 */
@Composable
fun JerreaderSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    initialDetent: JerreaderSheetDetent = JerreaderSheetDetent.Large,
    allowMedium: Boolean = true,
    actionLabel: String? = "完成",
    /** Runs on the trailing capsule instead of dismissing (iOS 应用); null dismisses. */
    onAction: (() -> Unit)? = null,
    actionEnabled: Boolean = true,
    /** A leading capsule that dismisses (iOS 取消); null shows none. */
    leadingLabel: String? = null,
    /** Let the system back gesture pull the sheet down with the finger (needs [LocalJerreaderBackGesture]). */
    followsBackGesture: Boolean = false,
    /** False while the sheet must stay (iOS `interactiveDismissDisabled`): nothing closes it and a pull springs back. */
    canDismiss: Boolean = true,
    /** The title at the leading edge, for a sheet with a header of its own on iOS (原图). */
    leadingTitle: Boolean = false,
    /** Paint the theme's scene behind the whole sheet, header included, instead of the flat canvas. */
    scene: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = jerreaderPalette
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
    ) {
        val containerPx = with(density) { maxHeight.toPx() }
        val topGapPx = with(density) { (WindowInsets.statusBars.getTop(density) + 8.dp.roundToPx()).toFloat() }
        val largePx = (containerPx - topGapPx).coerceAtLeast(1f)
        val mediumPx = if (allowMedium) containerPx * 0.5f else largePx
        val restPx = if (initialDetent == JerreaderSheetDetent.Large || !allowMedium) largePx else mediumPx
        val sheetHeight = remember { Animatable(0f) }
        val dismissing = remember { booleanArrayOf(false) }
        val backGestureFrom = remember { floatArrayOf(0f) }
        val dragFrom = remember { floatArrayOf(0f) }
        val mayDismiss by rememberUpdatedState(canDismiss)

        fun restNear(height: Float) =
            if (!allowMedium || abs(height - largePx) <= abs(height - mediumPx)) largePx else mediumPx

        /** [from] is where the sheet was before the finger moved it; it returns there when it may not close. */
        fun dismiss(from: Float = sheetHeight.value) {
            if (dismissing[0]) return
            if (!mayDismiss) {
                scope.launch { sheetHeight.animateTo(restNear(from), JerreaderMotion.stateChange()) }
                return
            }
            dismissing[0] = true
            scope.launch {
                sheetHeight.animateTo(0f, JerreaderMotion.chrome())
                onDismiss()
            }
        }
        LaunchedEffect(largePx, mediumPx) {
            if (!dismissing[0]) sheetHeight.animateTo(restPx.coerceIn(0f, largePx), JerreaderMotion.stateChange())
        }
        if (followsBackGesture) {
            LocalJerreaderBackGesture.current?.Observe(
                enabled = !dismissing[0] && canDismiss,
                onProgress = { progress ->
                    // The sheet sinks to 65% of its height as the gesture completes.
                    sheetHeight.snapTo(backGestureFrom[0] * (1f - 0.35f * progress))
                },
                onStart = { backGestureFrom[0] = sheetHeight.value },
                onCommit = { dismiss(backGestureFrom[0]) },
                onCancel = { sheetHeight.animateTo(backGestureFrom[0], JerreaderMotion.stateChange()) }
            )
        }
        // A tap on the dim above the sheet.
        Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { dismiss() })

        val drag = rememberDraggableState { delta ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                sheetHeight.snapTo((sheetHeight.value - delta).coerceIn(0f, largePx))
            }
        }
        // iOS 26: at its medium rest the sheet floats (inset from both sides and the bottom, round
        // all over); as it rises to large it eases to full width, flush with the bottom.
        val largeShare = if (!allowMedium || largePx <= mediumPx) 1f
        else ((sheetHeight.value - mediumPx) / (largePx - mediumPx)).coerceIn(0f, 1f)
        val floatShare = 1f - largeShare
        val inset = (FLOAT_INSET_DP * floatShare).dp
        val cornerBottom = (FLOAT_RADIUS_DP * floatShare).dp
        val sheetShape = RoundedCornerShape(
            topStart = lerp(FLOAT_RADIUS_DP.dp, LARGE_RADIUS_DP.dp, largeShare),
            topEnd = lerp(FLOAT_RADIUS_DP.dp, LARGE_RADIUS_DP.dp, largeShare),
            bottomStart = cornerBottom,
            bottomEnd = cornerBottom
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = inset, end = inset, bottom = inset)
                .height(with(density) { sheetHeight.value.coerceIn(0f, largePx).toDp() })
                .shadow((10f * floatShare).dp, sheetShape, clip = false)
                .clip(sheetShape)
                .background(colors.canvas)
                .then(if (scene) Modifier.jerreaderCanvasBackground() else Modifier)
                // Swallow taps on the sheet so they do not reach the dismiss layer.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .draggable(
                        state = drag,
                        orientation = Orientation.Vertical,
                        onDragStarted = { dragFrom[0] = sheetHeight.value },
                        onDragStopped = { velocity ->
                            val now = sheetHeight.value
                            val flick = 1400f
                            val target = when {
                                velocity > flick -> if (allowMedium && now > mediumPx * 1.15f) mediumPx else 0f
                                velocity < -flick -> largePx
                                now < mediumPx * 0.7f && allowMedium -> 0f
                                now < largePx * 0.5f && !allowMedium -> 0f
                                abs(now - mediumPx) < abs(now - largePx) -> mediumPx
                                else -> largePx
                            }
                            if (target == 0f) {
                                if (mayDismiss) haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                dismiss(dragFrom[0])
                            } else {
                                sheetHeight.animateTo(target, JerreaderMotion.stateChange())
                            }
                        }
                    )
            ) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
                        .size(width = 36.dp, height = 5.dp)
                        .background(colors.secondaryText.copy(alpha = 0.35f), CircleShape)
                        .semantics { contentDescription = "拖动调整高度" }
                )
                Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(top = 12.dp), contentAlignment = Alignment.Center) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = if (leadingTitle) Modifier.align(Alignment.CenterStart).padding(start = 16.dp) else Modifier
                    )
                    if (leadingLabel != null) {
                        GlassBarTextButton(leadingLabel, { dismiss() }, Modifier.align(Alignment.CenterStart).padding(start = 20.dp),
                            enabled = canDismiss)
                    }
                    if (actionLabel != null) {
                        GlassBarTextButton(
                            actionLabel,
                            { if (onAction != null) onAction() else dismiss() },
                            Modifier.align(Alignment.CenterEnd).padding(end = 20.dp),
                            enabled = actionEnabled,
                            emphasized = true
                        )
                    }
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars),
                content = content
            )
        }
    }
}

/**
 * [JerreaderSheet] hosted in its own full-width dialog window, for the places
 * that used a Material `ModalBottomSheet` (2.10.0, R2 A5). Same parameters as
 * [JerreaderSheet]; the dialog supplies the dim and the back key.
 */
@Composable
fun JerreaderSheetDialog(
    title: String,
    onDismiss: () -> Unit,
    initialDetent: JerreaderSheetDetent = JerreaderSheetDetent.Large,
    allowMedium: Boolean = true,
    actionLabel: String? = "完成",
    onAction: (() -> Unit)? = null,
    actionEnabled: Boolean = true,
    leadingLabel: String? = null,
    canDismiss: Boolean = true,
    leadingTitle: Boolean = false,
    scene: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    JerreaderDialog(
        onDismissRequest = { if (canDismiss) onDismiss() },
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = canDismiss,
            usePlatformDefaultWidth = false
        )
    ) {
        DialogDimAmount(IOS_DIALOG_DIM)
        JerreaderSheet(
            title = title,
            onDismiss = onDismiss,
            initialDetent = initialDetent,
            allowMedium = allowMedium,
            actionLabel = actionLabel,
            onAction = onAction,
            actionEnabled = actionEnabled,
            leadingLabel = leadingLabel,
            followsBackGesture = true,
            canDismiss = canDismiss,
            leadingTitle = leadingTitle,
            scene = scene,
            content = content
        )
    }
}

/**
 * A short action sheet as tall as what it holds (2.10.0, the iOS `.sheet` with
 * `presentationDetents([.height(…)])` and a drag indicator, as 整页翻译这一页？):
 * a 40dp-round card floating 10dp in from the sides and the bottom, a 36 x 5
 * grabber, then [content] padded 20 / 24 / 20 / 8 so it holds its own title,
 * lines and buttons. A caller can offer a large detent as well. The dialog supplies
 * the dim and the back key; a tap above the card or a pull down dismisses.
 */
@Composable
fun JerreaderActionSheetDialog(
    onDismiss: () -> Unit,
    expandable: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = jerreaderPalette
    JerreaderDialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        DialogDimAmount(IOS_DIALOG_DIM)
        val scope = rememberCoroutineScope()
        val haptics = LocalHapticFeedback.current
        val pull = remember { Animatable(0f) }
        val cardHeight = remember { intArrayOf(0) }
        // Negative pull grows the surface from the bottom. Measure the content
        // separately so a late OCR hint never changes the compact stop twice.
        val travel = remember { intArrayOf(0) }
        val drag = rememberDraggableState { delta ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                pull.snapTo((pull.value + delta).coerceAtLeast(-travel[0].toFloat()))
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() }
        ) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(FLOAT_INSET_DP.dp)
                    .offset { IntOffset(0, pull.value.roundToInt().coerceAtLeast(0)) }
                    .onSizeChanged { cardHeight[0] = it.height }
                    .clip(RoundedCornerShape(FLOAT_RADIUS_DP.dp))
                    .background(colors.canvas)
                    // Swallow taps on the card so they do not reach the dismiss layer.
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .draggable(
                        state = drag,
                        orientation = Orientation.Vertical,
                        onDragStopped = { velocity ->
                            val rise = travel[0].toFloat()
                            if (rise > 0 && (velocity < -1400f || (velocity <= 1400f && -pull.value > rise / 2))) {
                                pull.animateTo(-rise, JerreaderMotion.stateChange())
                            } else if (pull.value > cardHeight[0] * 0.3f || (pull.value >= 0 && velocity > 1400f)) {
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                // Past the bottom edge, with the card's inset.
                                pull.animateTo(cardHeight[0] * 1.2f, JerreaderMotion.chrome())
                                onDismiss()
                                // Still here: the caller kept it open, so it comes back up.
                                delay(300)
                                pull.animateTo(0f, JerreaderMotion.stateChange())
                            } else {
                                pull.animateTo(0f, JerreaderMotion.stateChange())
                            }
                        }
                    )
                    .layout { measurable, constraints ->
                        val body = measurable.measure(constraints)
                        travel[0] = if (expandable && constraints.hasBoundedHeight)
                            (constraints.maxHeight - body.height - 28.dp.roundToPx()).coerceAtLeast(0) else 0
                        val extra = (-pull.value.roundToInt()).coerceIn(0, travel[0])
                        layout(body.width, body.height + extra) { body.placeRelative(0, 0) }
                    }
                    .windowInsetsPadding(WindowInsets.navigationBars)
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 6.dp)
                        .size(width = 36.dp, height = 5.dp)
                        .background(colors.secondaryText.copy(alpha = 0.35f), CircleShape)
                )
                Column(
                    Modifier.fillMaxWidth().padding(start = 20.dp, top = 24.dp, end = 20.dp, bottom = 8.dp),
                    content = content
                )
            }
        }
    }
}

/**
 * A Compose dialog that keeps the app's interface density (2.10.0 比例归一, 430 units across).
 * A dialog window composes in a view of its own, which provides LocalDensity afresh from the
 * system, so without this everything in a sheet or alert drew 6-9% larger than the page behind it.
 */
@Composable
internal fun JerreaderDialog(
    onDismissRequest: () -> Unit,
    properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties(),
    content: @Composable () -> Unit
) {
    val outer = LocalDensity.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides outer, content = content)
    }
}
