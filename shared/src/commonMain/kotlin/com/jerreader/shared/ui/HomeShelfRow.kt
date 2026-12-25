package com.jerreader.shared.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.library.LibraryShelfKind
import kotlinx.coroutines.delay
import kotlin.math.*

internal data class ShelfOrigin(val slot: ShelfSlot, val center: Offset, val rtl: Boolean = false)

@Composable
internal fun HomeShelfRow(
    kind: LibraryShelfKind, books: List<LibraryBook>, height: Float, enlarged: Boolean, top: Float,
    desk: String?, reveal: String?, scroll: MutableFloatState,
    transfer: HomeTransfer, rtl: Boolean, choose: (LibraryBook, ShelfOrigin) -> Unit, open: (LibraryBook) -> Unit,
    actions: (LibraryBook, () -> Unit) -> LibraryBookActions, showAll: () -> Unit, add: () -> Unit,
    load: suspend (LibraryBook) -> SpineArt, column: HomeColumnContent, cover: @Composable (LibraryBook) -> Unit
) {
    val p = jerreaderPalette.store
    val reduce = LocalJerreaderReduceMotion.current
    val haptic = LocalHapticFeedback.current
    var raised by remember { mutableStateOf<Int?>(null) }
    var targetTilt by remember { mutableFloatStateOf(0f) }
    val tilt by animateFloatAsState(targetTilt, spring(dampingRatio = .551f, stiffness = 150f))
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Float>()
    var fling by remember { mutableStateOf<Job?>(null) }
    var moving by remember { mutableStateOf(false) }
    var pending by remember(kind) { mutableStateOf(emptyMap<String, SpineArt>()) }
    var flash by remember { mutableStateOf(false) }
    var art by remember(kind) { mutableStateOf(emptyMap<String, SpineArt>()) }
    val covers = enlarged || books.size < 8
    val floor = height + 34
    val captionLine = 18.sp
    val caption = if (enlarged) with(LocalDensity.current) {
        2 * ceil(captionLine.toDp().value) + 6f
    } else 0f
    LaunchedEffect(books.map { Triple(it.id, it.fingerprint, it.coverFileName) }) {
        val ids = books.mapTo(hashSetOf()) { it.id }
        if (art.keys.any { it !in ids }) art = art.filterKeys { it in ids }
        pending = emptyMap()
        val batch = mutableMapOf<String, SpineArt>()
        for ((offset, book) in books.withIndex()) {
            batch[book.id] = load(book)
            if (offset == 7 || batch.size == 48) {
                if (offset == 7 && !moving) art = art + batch
                else pending = pending + batch
                batch.clear()
            }
        }
        if (batch.isNotEmpty()) {
            if (books.size < 8 && !moving) art = art + batch
            else pending = pending + batch
        }
    }
    val slots = remember(books, height, covers, art) { ShelfSlot.line(books, height, covers, art) }
    val ends = remember(slots) { slots.map { it.end } }
    val active = slots.indexOfFirst { it.book.id == desk }.takeIf { it >= 0 } ?: -2
    val selected by rememberUpdatedState(active)
    val onPick by rememberUpdatedState(choose)
    var menuId by remember(kind, books) { mutableStateOf<String?>(null) }
    val onOpen by rememberUpdatedState(open)
    var offset by remember { mutableStateOf(Offset(0f, top)) }
    val d = LocalDensity.current.density
    BoxWithConstraints(Modifier.fillMaxWidth().height((height + 64 + caption).dp).clipToBounds()
        .onGloballyPositioned { offset = (it.positionInRoot() - transfer.root) / d }
        .graphicsLayer {
            val push = if (reduce) 0f else transfer.push
            alpha = 1 - .64f * push
            scaleX = 1 - .08f * push
            scaleY = scaleX
        }) {
        val width = maxWidth.value
        val left = min(0f, width - 44 - (ends.lastOrNull() ?: 0f))
        val x = 22f + if (moving) scroll.floatValue else scroll.floatValue.coerceIn(left, 0f)
        LaunchedEffect(pending, moving, width, if (!moving && pending.isNotEmpty()) x else null) {
            if (moving || pending.isEmpty() || width <= 0) return@LaunchedEffect
            val anchor = slots.indexOfFirst { it.end + x > 0 }
            val held = slots.asSequence().filter { it.end + x > 0 && it.x + x < width }.map { it.book.id }.toSet()
            val ready = pending.filterKeys { it !in held }
            if (ready.isEmpty()) return@LaunchedEffect
            pending = pending.filterKeys { it in held }
            val updated = art + ready
            if (anchor >= 0) {
                val line = ShelfSlot.line(books, height, covers, updated)
                val lower = min(0f, width - 44 - line.last().end)
                scroll.floatValue = (x - 22f + slots[anchor].x - line[anchor].x).coerceIn(lower, 0f)
            }
            art = updated
        }
        fun halt() {
            fling?.cancel()
            fling = null
            targetTilt = 0f
            moving = false
        }
        fun coast(speed: Float, scale: Float) {
            fling?.cancel()
            moving = true
            fling = scope.launch {
                try {
                    val lower = left * scale
                    var releaseVelocity = speed.coerceIn(-6500 * scale, 6500 * scale)
                    if (left < 0 && scroll.floatValue in left..0f && abs(speed) > 5 * scale) {
                        AnimationState(scroll.floatValue * scale, releaseVelocity).animateDecay(decay) {
                            scroll.floatValue = value.coerceIn(lower - 48 * scale, 48 * scale) / scale
                            if (!reduce) targetTilt = (-this.velocity / (190 * scale)).coerceIn(-5f, 5f)
                            if (value !in lower..0f) {
                                releaseVelocity = this.velocity
                                cancelAnimation()
                            }
                        }
                    }
                    val from = scroll.floatValue
                    if (from !in left..0f) {
                        val to = from.coerceIn(left, 0f)
                        AnimationState(from, (releaseVelocity / scale).coerceIn(-800f, 800f))
                            .animateTo(to, spring(dampingRatio = .92f, stiffness = 340f)) {
                                scroll.floatValue = value
                                if (!reduce) targetTilt = (-this.velocity / 190).coerceIn(-5f, 5f)
                            }
                    }
                } finally {
                    if (isActive) {
                        moving = false
                        targetTilt = 0f
                    }
                }
            }
        }
        DisposableEffect(width, left, kind) { onDispose { halt() } }
        fun pick(i: Int) {
            val slot = slots[i]
            if (i == selected) onOpen(slot.book)
            else onPick(slot.book, ShelfOrigin(slot, offset + Offset(22f + scroll.floatValue.coerceIn(left, 0f) + slot.center,
                floor - slot.height / 2)))
        }
        SideEffect {
            val slot = slots.getOrNull(active)
            if (slot != null && slot.x + x < width && slot.end + x > 0) {
                transfer.parked[kind] = ShelfOrigin(slot, offset + Offset(x + slot.center, floor - slot.height / 2), rtl)
            } else transfer.parked.remove(kind)
        }
        DisposableEffect(kind) { onDispose { transfer.parked.remove(kind) } }
        LaunchedEffect(transfer.pending) {
            val target = transfer.pending ?: return@LaunchedEffect
            val i = slots.indexOfFirst { it.book.id == target }
            if (i < 0) return@LaunchedEffect
            halt()
            val slot = slots[i]
            if (slot.x + x < 0 || slot.end + x > width) {
                val to = (width / 2 - 22 - slot.center).coerceIn(left, 0f)
                if (reduce) scroll.floatValue = to
                else AnimationState(scroll.floatValue).animateTo(to, tween(220)) { scroll.floatValue = value }
            }
            if (transfer.pending == target) pick(i)
        }
        LaunchedEffect(reveal, width) {
            val slot = slots.firstOrNull { it.book.id == reveal } ?: return@LaunchedEffect
            halt()
            scroll.floatValue = (width / 2 - slot.center - 22).coerceIn(left, 0f)
            flash = true
            try { delay(380) } finally { flash = false }
        }
        StoreShelf(Modifier.offset(y = (floor + caption).dp))
        if (flash) Spacer(Modifier.offset(y = (floor + caption).dp).fillMaxWidth().height(18.dp)
            .background(p.ribbon.copy(alpha = .32f)))
        if (books.isEmpty() || (books.size == 1 && books.first().id == desk)) {
            // Dark: the label board stays pale in most themes, so the card is dark paper.
            val dark = jerreaderPalette.isDark
            val card = RoundedCornerShape(p.radii.shelfLabel.dp)
            Box(Modifier.offset(22.dp, (34 + height * .16f).dp).size(94.dp, (height * .84f).dp)
                .then(if (dark) Modifier.background(p.homePaper, card).border(1.dp, p.separator, card)
                    else Modifier.storePanel(StorePanelKind.LABEL))
                .clickable(onClick = add), contentAlignment = Alignment.Center) {
                val ink = if (dark) p.paperText else p.shelfLabelText
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(22.dp).border(1.5.dp, ink, androidx.compose.foundation.shape.CircleShape),
                        contentAlignment = Alignment.Center) {
                        JerreaderGlyph(JerreaderIcon.PLUS, ink, Modifier.size(13.dp))
                    }
                    Text(kind.importTitle, fontSize = 13.sp, color = ink,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        } else {
            Box(Modifier.fillMaxWidth().height((floor + caption).dp)
                .semantics {
                    horizontalScrollAxisRange = ScrollAxisRange({ -scroll.floatValue }, { -left })
                    scrollBy { dx, _ -> halt(); scroll.floatValue = (scroll.floatValue - dx).coerceIn(left, 0f); true }
                }
                .pointerInput(slots, width, top, reduce) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val start = down.position.x / density
                        if (start <= 20 || start >= width - 20) return@awaitEachGesture
                        down.consume()
                        transfer.pending = null
                        val caught = fling?.isActive == true
                        halt()
                        moving = true
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        var release = 0f
                        fun local(px: Float) = px / density - 22 - scroll.floatValue
                        val contact = ShelfContact(local(down.position.x), viewConfiguration.longPressTimeoutMillis, ends)
                        var last = down.position
                        var elapsed = 0L
                        try {
                            while (true) {
                                val next = when (contact.phase) {
                                    ShelfContact.Phase.Touching -> 200L
                                    ShelfContact.Phase.Lifting -> contact.longPress
                                    else -> null
                                }
                                val event = if (next == null) awaitPointerEvent()
                                    else withTimeoutOrNull((next - elapsed).coerceAtLeast(1)) { awaitPointerEvent() }
                                val sample = event?.changes?.firstOrNull { it.id == down.id }
                                if (event != null && (sample == null || sample.isConsumed || event.changes.size > 1)) break
                                elapsed = sample?.let { it.uptimeMillis - down.uptimeMillis } ?: checkNotNull(next)
                                val point = sample?.position ?: last
                                sample?.let { tracker.addPosition(it.uptimeMillis, it.position); it.consume() }
                                contact.update(elapsed, local(point.x))
                                val inside = point.x >= 0 && point.x < size.width && point.y >= 0 &&
                                    point.y < size.height && contact.slot in slots.indices
                                if (sample?.pressed == false || contact.phase == ShelfContact.Phase.Menu) {
                                    val action = if (caught && contact.phase == ShelfContact.Phase.Touching) "cancel"
                                        else contact.end(inside, selected)
                                    if (action == "scroll") release = tracker.calculateVelocity().x
                                    when (action.substringBefore(':')) {
                                        "draw", "open" -> pick(contact.slot)
                                        "menu" -> menuId = slots[contact.slot].book.id
                                    }
                                    break
                                }
                                if (contact.phase == ShelfContact.Phase.Scrolling) {
                                    val dx = (point.x - last.x) / density
                                    val outside = scroll.floatValue > 0 && dx > 0 || scroll.floatValue < left && dx < 0
                                    val amount = if (outside) dx * .3f else dx
                                    scroll.floatValue = (scroll.floatValue + amount).coerceIn(left - 72, 72f)
                                    if (!reduce) targetTilt = (-amount * .32f).coerceIn(-5f, 5f)
                                } else if (contact.phase != ShelfContact.Phase.Touching) {
                                    if (inside && raised != contact.slot) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    raised = contact.slot.takeIf { inside }
                                }
                                last = point
                            }
                        } finally {
                            raised = null
                            if (release != 0f || scroll.floatValue !in left..0f) coast(release, density)
                            else { moving = false; targetTilt = 0f }
                        }
                    }
                }) {
                val begin = ends.binarySearch(-x - width / 2).let { if (it < 0) -it - 1 else it }
                for (i in begin until slots.size) {
                    val s = slots[i]
                    if (s.x + x >= width * 1.5f) break
                    key(s.book.id) {
                        val lift by animateFloatAsState(
                            raised?.let { (15 * cos(min(4, abs(i - it)) * PI / 8)).toFloat() } ?: 0f,
                            tween(if (reduce) 0 else 160))
                        val angle = if (reduce || s.face || enlarged) 0f else tilt * (.85f + (i * 7 % 13) * .025f) + when (i) {
                            active + 1 -> -6f
                            slots.lastIndex -> 5f
                            else -> 0f
                        }
                        var confirmDelete by remember(s.book.id) { mutableStateOf(false) }
                        val operations = actions(s.book) { onOpen(s.book) }
                        Box(Modifier.offset((x + s.x).dp, (floor - s.height - lift).dp)
                            .size(s.width.dp, s.height.dp)
                            .testTag("home-book-" + s.book.id)
                            .clearAndSetSemantics {
                                role = Role.Button
                                val percent = (s.book.lastReadProgress.coerceIn(0.0, 1.0) * 100).roundToInt()
                                contentDescription = s.book.title + "，" + when {
                                    s.book.lastOpenedAtEpochMillis == null -> "还没读"
                                    s.book.lastReadProgress >= .995 -> "已读完"
                                    else -> "读到 " + percent + "%"
                                }
                                if (active == i) stateDescription = "已放到桌上"
                                onClick(if (active == i) "打开" else "放到桌上") { pick(i); true }
                                onLongClick("管理书籍") { menuId = s.book.id; true }
                                customActions = operations.spoken { confirmDelete = true }
                            }.graphicsLayer {
                                rotationZ = angle
                                transformOrigin = TransformOrigin(.5f, 1f)
                            }) {
                            if (confirmDelete) BookDeletionConfirmation(s.book, operations.delete) { confirmDelete = false }
                            if (menuId == s.book.id) LibraryBookMenu(true, { menuId = null }, operations,
                                requestDelete = { confirmDelete = true }, title = s.book.title)
                            if (i != active && transfer.hidden != s.book.id) {
                                BookBinding(s, if (s.face) 1f else 0f, s.width / 2, 0f, column, cover)
                                val progress = s.book.lastReadProgress
                                if (!enlarged && s.book.lastOpenedAtEpochMillis != null && progress < .995) {
                                    val len = (6 + 12 * max(0.0, progress)).toFloat()
                                    Spacer(Modifier.align(Alignment.BottomCenter).offset(y = (len - 1).dp)
                                        .size(6.dp, len.dp).background(p.ribbon))
                                }
                                if (enlarged) Text(s.book.title,
                                    modifier = Modifier.offset(y = s.height.dp).fillMaxWidth().requiredHeight(caption.dp),
                                    color = p.text, fontSize = 12.sp, lineHeight = captionLine,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        Box(Modifier.offset(22.dp, (floor + caption - 5).dp).height(44.dp)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = kind.title + "，" + books.size + " 本"
                onClick(kind.allItemsTitle) { showAll(); true }
            }
            .clickable(onClick = showAll), contentAlignment = Alignment.Center) {
            StoreGroupLabel(kind.title + "  " + books.size + "  ›")
        }
    }
}
