package com.jerreader.shared.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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

internal data class ShelfOrigin(val slot: ShelfSlot, val center: Offset)

@Composable
internal fun HomeShelfRow(
    kind: LibraryShelfKind, books: List<LibraryBook>, height: Float, enlarged: Boolean, top: Float,
    desk: String?, reveal: String?, scroll: MutableFloatState,
    choose: (LibraryBook, ShelfOrigin) -> Unit, open: (LibraryBook) -> Unit,
    actions: (LibraryBook, () -> Unit) -> LibraryBookActions, showAll: () -> Unit, add: () -> Unit,
    load: suspend (LibraryBook) -> SpineArt, column: HomeColumnContent, cover: @Composable (LibraryBook) -> Unit
) {
    val p = jerreaderPalette.store
    val reduce = LocalJerreaderReduceMotion.current
    val haptic = LocalHapticFeedback.current
    var raised by remember { mutableStateOf<Int?>(null) }
    var tilt by remember { mutableFloatStateOf(0f) }
    var flash by remember { mutableStateOf(false) }
    var art by remember(kind) { mutableStateOf(emptyMap<String, SpineArt>()) }
    val covers = enlarged || books.size < 8
    val floor = height + 34
    val caption = if (enlarged) 52f else 0f
    LaunchedEffect(books.map { Triple(it.id, it.fingerprint, it.coverFileName) }) {
        val ids = books.mapTo(hashSetOf()) { it.id }
        if (art.keys.any { it !in ids }) art = art.filterKeys { it in ids }
        val batch = mutableMapOf<String, SpineArt>()
        for ((offset, book) in books.withIndex()) {
            batch[book.id] = load(book)
            if (offset == 7 || batch.size == 48) {
                art = art + batch
                batch.clear()
            }
        }
        if (batch.isNotEmpty()) art = art + batch
    }
    val slots = remember(books, height, covers, art) { ShelfSlot.line(books, height, covers, art) }
    val ends = remember(slots) { slots.map { it.end } }
    val active = slots.indexOfFirst { it.book.id == desk }.takeIf { it >= 0 } ?: -2
    val selected by rememberUpdatedState(active)
    val onPick by rememberUpdatedState(choose)
    var menuId by remember(kind, books) { mutableStateOf<String?>(null) }
    val onOpen by rememberUpdatedState(open)
    BoxWithConstraints(Modifier.fillMaxWidth().height((height + 64 + caption).dp).clipToBounds()) {
        val width = maxWidth.value
        val left = min(0f, width - 44 - (ends.lastOrNull() ?: 0f))
        val x = 22f + scroll.floatValue.coerceIn(left, 0f)
        fun pick(i: Int) {
            val slot = slots[i]
            if (i == selected) onOpen(slot.book)
            else onPick(slot.book, ShelfOrigin(slot, Offset(22f + scroll.floatValue.coerceIn(left, 0f) + slot.center,
                top + floor - slot.height / 2)))
        }
        LaunchedEffect(reveal, width) {
            val slot = slots.firstOrNull { it.book.id == reveal } ?: return@LaunchedEffect
            scroll.floatValue = (width / 2 - slot.center - 22).coerceIn(left, 0f)
            flash = true
            try { delay(380) } finally { flash = false }
        }
        StoreShelf(Modifier.offset(y = (floor + caption).dp))
        if (flash) Spacer(Modifier.offset(y = (floor + caption).dp).fillMaxWidth().height(18.dp)
            .background(p.ribbon.copy(alpha = .32f)))
        if (books.isEmpty() || (books.size == 1 && books.first().id == desk)) {
            Box(Modifier.offset(22.dp, (34 + height * .16f).dp).size(94.dp, (height * .84f).dp)
                .storePanel(StorePanelKind.LABEL).clickable(onClick = add), contentAlignment = Alignment.Center) {
                Text("＋\n" + kind.importTitle, fontSize = 13.sp, color = p.shelfLabelText,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        } else {
            Box(Modifier.fillMaxWidth().height((floor + caption).dp)
                .semantics {
                    horizontalScrollAxisRange = ScrollAxisRange({ -scroll.floatValue }, { -left })
                    scrollBy { dx, _ -> scroll.floatValue = (scroll.floatValue - dx).coerceIn(left, 0f); true }
                }
                .pointerInput(slots, width, top, reduce) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val start = down.position.x / density
                        if (start <= 20 || start >= width - 20) return@awaitEachGesture
                        down.consume()
                        fun local(px: Float) = px / density - 22 - scroll.floatValue.coerceIn(left, 0f)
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
                                sample?.consume()
                                contact.update(elapsed, local(point.x))
                                val inside = point.x >= 0 && point.x < size.width && point.y >= 0 &&
                                    point.y < size.height && contact.slot in slots.indices
                                if (sample?.pressed == false || contact.phase == ShelfContact.Phase.Menu) {
                                    val action = contact.end(inside, selected)
                                    when (action.substringBefore(':')) {
                                        "draw", "open" -> pick(contact.slot)
                                        "menu" -> menuId = slots[contact.slot].book.id
                                    }
                                    break
                                }
                                if (contact.phase == ShelfContact.Phase.Scrolling) {
                                    val dx = (point.x - last.x) / density
                                    scroll.floatValue = (scroll.floatValue + dx).coerceIn(left, 0f)
                                    if (!reduce) tilt = (-dx * .3f).coerceIn(-5f, 5f)
                                } else if (contact.phase != ShelfContact.Phase.Touching) {
                                    if (inside && raised != contact.slot) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    raised = contact.slot.takeIf { inside }
                                }
                                last = point
                            }
                        } finally {
                            raised = null
                            tilt = 0f
                        }
                    }
                }) {
                slots.forEachIndexed { i, s ->
                    if (s.x + x >= width + 120 || s.end + x <= -120) return@forEachIndexed
                    key(s.book.id) {
                        val lift by animateFloatAsState(
                            raised?.let { (15 * cos(min(4, abs(i - it)) * PI / 8)).toFloat() } ?: 0f,
                            tween(if (reduce) 0 else 160))
                        val angle = if (reduce || s.face || enlarged) 0f else tilt + when (i) {
                            active + 1 -> -6f
                            slots.lastIndex -> 5f
                            else -> 0f
                        }
                        val operations = actions(s.book) { onOpen(s.book) }
                        Box(Modifier.offset((x + s.x).dp, (floor - s.height - lift).dp)
                            .size(s.width.dp, s.height.dp)
                            .testTag("home-book-" + s.book.id)
                            .clearAndSetSemantics {
                                role = Role.Button
                                val percent = (s.book.lastReadProgress.coerceIn(0.0, 1.0) * 100).roundToInt()
                                contentDescription = s.book.title + "，读到 " + percent + "%"
                                if (active == i) stateDescription = "已放到桌上"
                                onClick(if (active == i) "打开" else "放到桌上") { pick(i); true }
                                onLongClick("管理书籍") { menuId = s.book.id; true }
                                customActions = operations.spoken()
                            }.graphicsLayer {
                                rotationZ = angle
                                transformOrigin = TransformOrigin(.5f, 1f)
                            }) {
                            if (menuId == s.book.id) LibraryBookMenu(true, { menuId = null }, operations)
                            if (i != active) {
                                BookBinding(s, if (s.face) 1f else 0f, s.width / 2, 0f, column, cover)
                                val progress = s.book.lastReadProgress
                                if (!enlarged && s.book.lastOpenedAtEpochMillis != null && progress < .995) {
                                    val len = (6 + 12 * max(0.0, progress)).toFloat()
                                    Spacer(Modifier.align(Alignment.BottomCenter).offset(y = (len - 1).dp)
                                        .size(6.dp, len.dp).background(p.ribbon))
                                }
                                if (enlarged) Text(s.book.title, modifier = Modifier.offset(y = s.height.dp),
                                    color = p.text, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
