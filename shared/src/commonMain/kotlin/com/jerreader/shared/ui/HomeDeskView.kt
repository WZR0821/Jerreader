package com.jerreader.shared.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.library.LibraryBook
import kotlin.math.*

data class DeskContent(
    val vertical: Boolean = false, val rtl: Boolean = false, val chapter: String? = null,
    val source: String? = null, val translation: String? = null, val crop: String? = null,
    val page: Int? = null
)

internal val LibraryBook.homeVolume get() = HomeDesk.Volume(id, lastOpenedAtEpochMillis ?: 0, lastReadProgress, importedAtEpochMillis)

@Composable
internal fun HomeDeskView(
    book: LibraryBook?, info: DeskContent, remaining: String?, loading: Boolean, page: Float, visible: Float,
    pad: Boolean, transfer: HomeTransfer, open: () -> Unit, actions: LibraryBookActions?, add: () -> Unit, restore: () -> Unit, swap: (Int) -> Unit,
    location: (Rect) -> Unit, column: HomeColumnContent, crop: @Composable (String, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = jerreaderPalette.store
    val reduce = LocalJerreaderReduceMotion.current
    val progress = if (book?.lastOpenedAtEpochMillis == null) 0f else book.lastReadProgress.toFloat().coerceIn(0f, 1f)
    val d = LocalDensity.current.density
    val filled by animateFloatAsState(progress, if (reduce) snap() else spring(.84f, 224f))
    var across by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val slide by animateFloatAsState(across, if (reduce || dragging) snap() else spring(.749f, 439f))
    val push by animateFloatAsState(transfer.push, if (reduce || dragging) snap() else spring(.749f, 439f))
    val opacity = remember { Animatable(1f) }
    var displayed by remember { mutableStateOf(book?.id) }
    LaunchedEffect(book?.id, reduce) {
        val previous = displayed
        displayed = book?.id
        if (reduce && previous != null && book != null && previous != book.id) {
            opacity.snapTo(.06f)
            opacity.animateTo(1f, tween(180))
        } else opacity.snapTo(1f)
    }
    val pageAlpha by animateFloatAsState(if (transfer.pages) 1f else .001f, tween(if (transfer.pages) 190 else 0))
    val tagAlpha by animateFloatAsState(if (transfer.translation) 1f else 0f, tween(if (transfer.translation) 320 else 0))
    val bar = if (p.sign == StoreSign.CUTOUT) 3 else 4
    val h = page * 1.42f
    val inset = if (pad) 19 else 23
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        StoreDesk(Modifier.matchParentSize())
        Box(Modifier.size((2 * page).dp, bar.dp).clip(RoundedCornerShape(50)).background(p.separator),
            contentAlignment = if (info.rtl) Alignment.CenterEnd else Alignment.CenterStart) {
            Spacer(Modifier.fillMaxHeight().fillMaxWidth(filled).background(p.ribbon))
        }
        Row(Modifier.offset(y = 18.dp).wrapContentHeight(Alignment.Top, unbounded = true).requiredSize((2 * page).dp, h.dp)
            .onGloballyPositioned {
                val origin = (it.positionInRoot() - transfer.root) / d
                transfer.destination = Rect(origin.x, origin.y, origin.x + page * 2, origin.y + h)
            }
            .graphicsLayer {
                alpha = if (reduce) opacity.value else pageAlpha
                translationX = slide * d
                translationY = if (reduce) 0f else -push * visible * d
                transformOrigin = TransformOrigin(.5f, 0f)
                scaleX = if (reduce) 1f else 1 + 1.23f * push
                scaleY = scaleX
            }
            .pointerInput(book?.id, reduce, h) {
                if (book == null) return@pointerInput
                var total = Offset.Zero
                var inside = false
                val tracker = VelocityTracker()
                fun reset() { dragging = false; across = 0f; transfer.push = 0f }
                detectDragGestures(onDragStart = {
                    total = Offset.Zero
                    tracker.resetTracking()
                    inside = it.x > 20.dp.toPx() && it.x < size.width - 20.dp.toPx()
                    dragging = inside
                }, onDragCancel = { reset() }, onDragEnd = {
                    val v = tracker.calculateVelocity()
                    val horizontal = abs(total.x) > abs(total.y)
                    val enter = !horizontal && (transfer.push > .15f || v.y < -650 * density)
                    reset()
                    if (inside && enter) open()
                    else if (inside && horizontal && (abs(total.x) > 87 * density || abs(v.x) > 650 * density))
                        swap(if (total.x < 0) 1 else -1)
                }) { change, distance ->
                    if (inside) {
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        total += distance
                        val horizontal = abs(total.x) > abs(total.y)
                        across = if (horizontal && !reduce) total.x * .6f / density else 0f
                        transfer.push = if (horizontal) 0f else (-total.y / density / h).coerceIn(0f, 1f)
                    }
                }
            }) {
            for (left in listOf(true, false)) {
                val original = left != info.rtl
                val share = if (original) progress else 1 - progress
                val layers = 2 + (5 * share).roundToInt()
                val sign = if (left) -1 else 1
                var confirmDelete by remember(book?.id, left) { mutableStateOf(false) }
                var menuVisible by remember(book?.id, left) { mutableStateOf(false) }
                Box(Modifier.size(page.dp, h.dp)
                    .then(if (original) Modifier.onGloballyPositioned { location(it.boundsInWindow()) } else Modifier)
                    .combinedClickable(enabled = !loading, onClick = if (book != null) open else add,
                        onLongClick = if (book != null) ({ menuVisible = true }) else null)
                    .semantics {
                        if (actions != null) customActions = listOf(
                            CustomAccessibilityAction("上一本") { swap(-1); true },
                            CustomAccessibilityAction("下一本") { swap(1); true }
                        ) + actions.spoken { confirmDelete = true }
                    }, contentAlignment = Alignment.TopCenter) {
                    if (actions != null && book != null) {
                        if (confirmDelete) BookDeletionConfirmation(book, actions.delete) { confirmDelete = false }
                        if (menuVisible) LibraryBookMenu(true, { menuVisible = false }, actions,
                            requestDelete = { confirmDelete = true }, title = book.title)
                    }
                    for (i in layers downTo 1) {
                        Spacer(Modifier.offset((sign * 1.15f * i).dp, (i * 1.15f).dp).matchParentSize()
                            .background(p.pageEdges[(i - 1) % p.pageEdges.size], RoundedCornerShape(JerreaderRadius.leaf)))
                    }
                    val stops = arrayOf(0f to Color.Black.copy(.17f), .035f to Color.Black.copy(.04f), .13f to Color.Transparent)
                    Spacer(Modifier.matchParentSize().clip(RoundedCornerShape(JerreaderRadius.leaf)).background(p.homePaper)
                        .background(Brush.horizontalGradient(*(if (left) stops.reversed().map { (f, c) -> 1f - f to c }.toTypedArray() else stops))))
                    Box(Modifier.offset(y = inset.dp).size((page - 30).dp, visible.dp), contentAlignment = Alignment.Center) {
                        if (original) {
                            if (book != null && info.source != null) {
                                Column(Modifier.fillMaxSize().testTag("home-quote")
                                    .clearAndSetSemantics { contentDescription = info.source },
                                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    info.crop?.let { crop(it, visible * .46f) }
                                    HomeQuotation(info.source, info.vertical && info.crop == null, pad, column)
                                }
                            } else if (!loading) {
                                Text(book?.title ?: "读到哪一句，这里就停在哪一句。", color = p.paperText,
                                    fontFamily = FontFamily.Serif, fontSize = if (pad) 25.sp else 18.sp,
                                    textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis)
                            }
                        } else if (!loading) {
                            DeskDetail(book, info, remaining, visible, pad, open, add, restore, filled, tagAlpha)
                        }
                    }
                    if (info.page != null) Text((info.page + if (original) 1 else 2).toString(),
                        Modifier.align(Alignment.BottomCenter).padding(12.dp), fontSize = 11.sp, color = p.paperSecondary)
                }
            }
        }
        if (book?.lastOpenedAtEpochMillis != null && progress < .995f) {
            DeskRibbon(progress, pad, visible, p.ribbon, open,
                Modifier.offset(x = if (info.rtl) 7.dp else (-7).dp, y = 12.dp).graphicsLayer { alpha = if (reduce) opacity.value else pageAlpha })
        }
    }
}

@Composable
private fun DeskRibbon(progress: Float, pad: Boolean, visible: Float, ink: Color,
                       open: () -> Unit, modifier: Modifier) {
    val reduce = LocalJerreaderReduceMotion.current
    val feedback = LocalHapticFeedback.current
    val length = visible * (.26f + .6f * progress)
    var drag by remember { mutableStateOf(Offset.Zero) }
    var release by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(release, reduce) {
        var tip = release ?: return@LaunchedEffect
        if (reduce) { drag = Offset.Zero; release = null; return@LaunchedEffect }
        var velocity = Offset.Zero
        val start = withFrameNanos { it }
        var tick = 0
        while (tick < 120) {
            val frame = withFrameNanos { ((it - start) * 120 / 1_000_000_000).toInt().coerceAtMost(120) }
            while (tick < frame) {
                velocity -= (tip * 260f + velocity * 16f) / 120f
                tip += velocity / 120f
                tick++
            }
            drag = tip
            if (velocity.getDistance() < .3f && tip.getDistance() < .2f) break
        }
        drag = Offset.Zero
        release = null
    }
    androidx.compose.foundation.Canvas(modifier.size(44.dp, max(44f, length).dp)
        .pointerInput(reduce) {
            var passed = false
            detectDragGestures(
                onDragStart = { release = null; drag = Offset.Zero; passed = false },
                onDragCancel = { passed = false; release = null; drag = Offset.Zero },
                onDragEnd = { if (passed) { drag = Offset.Zero; open() } else release = drag }
            ) { change, distance ->
                change.consume()
                drag += distance / density
                if (!passed && drag.y >= 48) {
                    passed = true
                    feedback.performHapticFeedback(HapticFeedbackType.Confirm)
                }
            }
        }) {
        val shift = if (reduce) Offset.Zero else drag
        val half = (if (pad) 7f else 4.5f) * density
        val path = Path()
        fun at(i: Int): Offset {
            val f = i / 11f
            return Offset(center.x + shift.x.coerceIn(-52f, 52f) * density * f * f,
                (length + shift.y.coerceIn(-12f, 74f)) * density * f)
        }
        path.moveTo(center.x - half, 0f)
        for (i in 1..11) { val pt = at(i); path.lineTo(pt.x - half, pt.y) }
        val tip = at(11)
        path.lineTo(tip.x, tip.y - half * 1.1f)
        for (i in 11 downTo 0) { val pt = at(i); path.lineTo(pt.x + half, pt.y) }
        path.close()
        drawPath(path, ink)
    }
}
