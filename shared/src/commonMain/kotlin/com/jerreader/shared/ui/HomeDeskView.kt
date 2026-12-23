package com.jerreader.shared.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
    pad: Boolean, open: () -> Unit, actions: LibraryBookActions?, add: () -> Unit, restore: () -> Unit, swap: (Int) -> Unit,
    location: (Rect) -> Unit, column: HomeColumnContent, crop: @Composable (String, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = jerreaderPalette.store
    val reduce = LocalJerreaderReduceMotion.current
    val progress = if (book?.lastOpenedAtEpochMillis == null) 0f else book.lastReadProgress.toFloat().coerceIn(0f, 1f)
    val filled by animateFloatAsState(progress, tween(if (reduce) 0 else 420))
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
            .pointerInput(book?.id) {
                var delta = Offset.Zero
                var inside = false
                detectDragGestures(onDragStart = {
                    delta = Offset.Zero
                    inside = it.x > 20.dp.toPx() && it.x < size.width - 20.dp.toPx()
                }, onDragEnd = {
                    if (inside && abs(delta.x) > max(32.dp.toPx(), abs(delta.y))) swap(if (delta.x < 0) 1 else -1)
                }) { change, distance ->
                    if (inside) { change.consume(); delta += distance }
                }
            }) {
            for (left in listOf(true, false)) {
                val original = left != info.rtl
                val share = if (original) progress else 1 - progress
                val layers = 2 + (5 * share).roundToInt()
                val sign = if (left) -1 else 1
                var menuVisible by remember(book?.id, left) { mutableStateOf(false) }
                Box(Modifier.size(page.dp, h.dp)
                    .then(if (original) Modifier.onGloballyPositioned { location(it.boundsInWindow()) } else Modifier)
                    .combinedClickable(enabled = !loading, onClick = if (book != null) open else add,
                        onLongClick = if (book != null) ({ menuVisible = true }) else null)
                    .semantics {
                        if (actions != null) customActions = listOf(
                            CustomAccessibilityAction("上一本") { swap(-1); true },
                            CustomAccessibilityAction("下一本") { swap(1); true }
                        ) + actions.spoken()
                    }, contentAlignment = Alignment.TopCenter) {
                    if (actions != null && menuVisible) LibraryBookMenu(true, { menuVisible = false }, actions)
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
                            DeskDetail(book, info, remaining, visible, pad, open, add, restore)
                        }
                    }
                    if (info.page != null) Text((info.page + if (original) 1 else 2).toString(),
                        Modifier.align(Alignment.BottomCenter).padding(12.dp), fontSize = 11.sp, color = p.paperSecondary)
                }
            }
        }
        if (book?.lastOpenedAtEpochMillis != null && progress < .995f) {
            Spacer(Modifier.offset(x = if (info.rtl) 6.dp else (-6).dp, y = 12.dp)
                .size(10.dp, min(visible * .42f, 72f).dp).background(p.ribbon))
        }
    }
}
