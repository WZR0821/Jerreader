package com.jerreader.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.library.LibraryBook
import kotlin.math.*

typealias HomeColumnContent = @Composable (String, Float, Color, Modifier) -> Unit

internal data class ShelfSlot(
    val book: LibraryBook, val art: SpineArt, val x: Float,
    val width: Float, val height: Float, val face: Boolean
) {
    val center get() = x + width / 2
    val end get() = x + width + if (face) 12f else 1.5f

    companion object {
        fun line(books: List<LibraryBook>, height: Float, covers: Boolean, art: Map<String, SpineArt>): List<ShelfSlot> {
            var cursor = 0f
            return books.map { book ->
                val value = art[book.id] ?: SpineArt.from(book.fingerprint)
                val (w, h) = SpineArt.size(book.sourceFormat.lowercase(), value.pages, height.toDouble())
                ShelfSlot(book, value, cursor, if (covers) h.toFloat() * .705f else w.toFloat(), h.toFloat(), covers)
                    .also { cursor = it.end }
            }
        }
    }
}

/** Use the same cached spine face and proportions in the learning cabinet. */
@Composable
fun CabinetSpine(book: LibraryBook, art: SpineArt, column: HomeColumnContent) {
    val slot = remember(book, art) { ShelfSlot.line(listOf(book), 110f, false, mapOf(book.id to art)).single() }
    Box(Modifier.requiredSize(slot.width.dp, slot.height.dp)) { SpinePlate(slot, column) }
}

/** The U0 projection. Both faces are the book's own and share a hinge. */
@Composable
internal fun BookBinding(slot: ShelfSlot, turn: Float, center: Float, y: Float,
                         column: HomeColumnContent, cover: @Composable (LibraryBook) -> Unit) {
    val angle = turn.coerceIn(0f, 1f) * PI.toFloat() / 2
    val spine = max(0f, cos(angle)) * slot.width
    val face = slot.height * .705f
    val left = center - (spine + face * sin(angle)) / 2
    val start = TransformOrigin(0f, .5f)
    if (turn < 1f) Box(Modifier.requiredSize(slot.width.dp, slot.height.dp).graphicsLayer {
        translationX = left.dp.toPx()
        translationY = y.dp.toPx()
        scaleX = spine / slot.width
        transformOrigin = start
    }) { SpinePlate(slot, column) }
    if (turn > 0f) Box(Modifier.requiredSize(face.dp, slot.height.dp).graphicsLayer {
        translationX = (left + max(0f, spine - .35f)).dp.toPx()
        translationY = y.dp.toPx()
        scaleX = sin(angle)
        transformOrigin = start
    }.jerreaderBookCover(RoundedCornerShape(JerreaderRadius.binding), elevated = false)) { cover(slot.book) }
}

@Composable
internal expect fun SpinePlate(slot: ShelfSlot, column: HomeColumnContent)

@Composable
internal fun VectorSpine(slot: ShelfSlot, column: HomeColumnContent) {
    val art = slot.art
    val title = slot.book.title
    val ink = Color(art.ink or 0xff000000.toInt())
    val size = if (slot.width < 20f) 10f else 11.5f
    val space = max(10f, slot.height - 45f)
    val finish = art.pages % 3
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(JerreaderRadius.spine)).background(Color(art.base or 0xff000000.toInt()))
        .drawWithCache {
            val shine = Brush.horizontalGradient(0f to Color.Black.copy(.38f),
                .13f to Color.White.copy(if (finish == 2) .28f else .11f),
                .27f to Color.Transparent, .73f to Color.Transparent, 1f to Color.Black.copy(.35f))
            val band = Color(art.band or 0xff000000.toInt())
            onDrawBehind {
                drawRect(shine)
                if (finish != 2) {
                    var y = 0f
                    while (y < this.size.height) {
                        drawLine(Color.White.copy(.08f), Offset(0f, y),
                            Offset(this.size.width, y + if (finish == 0) 0f else 3.dp.toPx()), .45.dp.toPx())
                        y += if (finish == 0) 2.dp.toPx() else 4.dp.toPx()
                    }
                }
                fun stripe(up: Int, height: Int) = drawRect(band, Offset(0f, this.size.height - up.dp.toPx()),
                    androidx.compose.ui.geometry.Size(this.size.width, height.dp.toPx()))
                stripe(20, 2)
                stripe(16, 6)
                stripe(8, 1)
            }
        }.padding(top = 15.dp), contentAlignment = Alignment.TopCenter) {
        if (title.none { it.code >= 0x2e80 }) {
            val fitted = (space / max(1f, title.length * .58f)).coerceIn(size * .8f, size)
            Text(title, modifier = Modifier.size(slot.width.dp, space.dp).layout { measurable, c ->
                val child = measurable.measure(Constraints.fixed(c.maxHeight, c.maxWidth))
                layout(c.maxWidth, c.maxHeight) {
                    child.placeWithLayer((c.maxWidth - child.width) / 2, (c.maxHeight - child.height) / 2) { rotationZ = 90f }
                }
            }, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Serif, fontSize = fitted.sp)
        } else {
            val fitted = (space / title.length.coerceAtLeast(1)).coerceIn(size * .8f, size)
            val n = max(1, (space / fitted).toInt())
            val label = if (title.length > n) title.take(n - 1).trimEnd { it.isHighSurrogate() } + "…" else title
            column(label, fitted, ink, Modifier.height(space.dp))
        }
    }
}
