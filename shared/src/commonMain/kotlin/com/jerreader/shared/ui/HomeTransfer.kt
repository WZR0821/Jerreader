package com.jerreader.shared.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryShelfKind
import kotlin.math.*

internal class HomeTransfer {
    class Trip(val source: ShelfOrigin, val previous: ShelfOrigin?, val delay: Int)
    var trip by mutableStateOf<Trip?>(null)
    var pending by mutableStateOf<String?>(null)
    val parked = mutableMapOf<LibraryShelfKind, ShelfOrigin>()
    var hidden by mutableStateOf<String?>(null)
    var pages by mutableStateOf(true)
    var translation by mutableStateOf(true)
    var push by mutableFloatStateOf(0f)
    var destination by mutableStateOf(Rect.Zero)
    var root by mutableStateOf(Offset.Zero)

    fun start(origin: ShelfOrigin, old: String?, reduced: Boolean) {
        val interrupted = trip != null
        finish()
        if (reduced) return
        val returning = if (interrupted) null else parked.values.firstOrNull { it.slot.book.id == old }
        trip = Trip(origin, returning, if (interrupted) 20 else 110)
        hidden = returning?.slot?.book?.id
        pages = false
        translation = false
    }
    fun finish() {
        trip = null
        pending = null
        hidden = null
        pages = true
        translation = true
        push = 0f
    }
}

private val travelCurve = CubicBezierEasing(.32f, .72f, 0f, 1f)
private val openingCurve = CubicBezierEasing(.22f, 1f, .36f, 1f)
private val closingCurve = CubicBezierEasing(.45f, 0f, .8f, .7f)
private val sweepCurve = CubicBezierEasing(.4f, 0f, .4f, 1f)

@Composable
internal fun TransferOverlay(state: HomeTransfer, rtl: Boolean, column: HomeColumnContent, cover: @Composable (LibraryBook) -> Unit) {
    val trip = state.trip ?: return
    val haptic = LocalHapticFeedback.current
    var ms by remember(trip) { mutableFloatStateOf(0f) }
    val delay = trip.delay.toFloat()
    LaunchedEffect(trip) {
        val start = withFrameNanos { it }
        var landed = false
        while (state.trip === trip) {
            val time = withFrameNanos { (it - start) / 1_000_000f }
            if (state.trip !== trip) break
            ms = time
            if (time >= 550) state.hidden = null
            if (time >= delay + 445) state.pages = true
            if (time >= delay + 460 && !landed) {
                landed = true
                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            }
            if (time >= delay + 1010) state.translation = true
            if (time >= delay + 1330) { state.finish(); break }
        }
    }
    val dest = state.destination
    if (dest.width <= 0) return
    fun part(at: Float, span: Float) = ((ms - at) / span).coerceIn(0f, 1f)
    val color = jerreaderPalette.store.ribbon
    val glow = remember(color) { Brush.horizontalGradient(listOf(Color.Transparent, color, Color.Transparent)) }
    @Composable fun beam(origin: ShelfOrigin, at: Float) {
        val t = part(at, 760f)
        if (t > 0f && t < 1f) {
            Spacer(Modifier.offset((origin.center.x - 66).dp, (origin.center.y + origin.slot.height / 2 - 1).dp)
                .size(132.dp, 6.dp).graphicsLayer { alpha = .62f * sin(t * PI.toFloat()) }.background(glow))
        }
    }
    @Composable fun moving(origin: ShelfOrigin, amount: Float, lift: Float, unfold: Float, rightToLeft: Boolean) {
        val slot = origin.slot
        val face = slot.height * .705f
        val turn = if (slot.face) 1f else min(1f, amount * 1.35f)
        val scale = 1 + (dest.width / 2 / face - 1) * amount
        val side = if (rightToLeft) -1f else 1f
        val target = dest.center.x + side * dest.width / 4
        val x = origin.center.x + (target - origin.center.x) * amount
        val y = origin.center.y + (dest.center.y - origin.center.y) * amount - 22 * lift * (1 - amount)
        Box(Modifier.offset((x - face * scale / 2).dp, (y - slot.height * scale / 2).dp)
            .requiredSize((face * scale).dp, (slot.height * scale).dp)
            .graphicsLayer {
                transformOrigin = TransformOrigin(if (rightToLeft) 1f else 0f, .5f)
                rotationY = -side * 178f * unfold
                cameraDistance = 900.dp.toPx()
                alpha = ((.65f - unfold) * 6f).coerceIn(0f, 1f)
            }, contentAlignment = androidx.compose.ui.Alignment.Center) {
            Box(Modifier.requiredSize(face.dp, slot.height.dp).graphicsLayer { scaleX = scale; scaleY = scale }) {
                BookBinding(slot, turn, face / 2, 0f, column, cover)
            }
        }
    }
    Box(Modifier.fillMaxSize().clearAndSetSemantics {}) {
        trip.previous?.let {
            if (ms < 550) moving(it, 1 - travelCurve.transform(part(210f, 340f)), 0f,
                1 - closingCurve.transform(part(0f, 210f)), it.rtl)
            beam(it, 260f)
        }
        beam(trip.source, 0f)
        if (ms < delay + 940) moving(trip.source, travelCurve.transform(part(delay + 92, 368f)),
            travelCurve.transform(part(delay, 92f)), openingCurve.transform(part(delay + 460, 480f)), rtl)
        val sweep = sweepCurve.transform(part(delay + 650, 560f))
        if (sweep > 0 && sweep < 1) {
            val page = dest.width / 2
            Box(Modifier.offset((dest.left + if (rtl) page else 0f).dp, dest.top.dp)
                .requiredSize(page.dp, dest.height.dp).graphicsLayer { clip = true }) {
                val t = if (rtl) 1 - sweep else sweep
                Spacer(Modifier.offset((page * (1.5f * t - .5f)).dp)
                    .size((page * .48f).dp, dest.height.dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(.38f), Color.Transparent))))
            }
        }
    }
}
