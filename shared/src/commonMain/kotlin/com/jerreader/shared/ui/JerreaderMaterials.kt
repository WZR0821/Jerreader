package com.jerreader.shared.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.roundToInt

/** 原生: a flat background and a system title. Shelves, cards and motion are the shared ones. */
val StorePalette.plain: Boolean get() = sign == StoreSign.PLAIN

@Composable internal expect fun storeImage(p: StorePalette, dark: Boolean, desk: Boolean, home: Boolean): ImageBitmap?
@Composable internal expect fun storeTile(name: String): ImageBitmap?
@Composable internal expect fun storeGlyphs(theme: String): Map<String, String>?

internal fun Modifier.storeScene(home: Boolean, desk: Boolean = false, lintel: Boolean = false): Modifier = composed {
    val colors = jerreaderPalette
    val p = colors.store
    val window = LocalWindowInfo.current.containerSize
    val image = if (LocalJerreaderBackdropGlow.current && currentGlassLevel() != GlassLevel.Opaque)
        storeImage(p, colors.isDark, desk, home) else null
    // The header displays the top of exactly the same crop, never a new aspect-fill.
    Modifier.drawWithCache {
        val h = if (lintel) window.height.toFloat() else size.height
        val w = if (lintel) window.width.toFloat() else size.width
        val scale = if (image == null) 1f else max(w / image.width, h / image.height)
        val sw = ((image?.width ?: 0) * scale).roundToInt()
        val sh = ((image?.height ?: 0) * scale).roundToInt()
        val offset = IntOffset(((w - sw) / 2).roundToInt(), ((h - sh) / 2).roundToInt())
        onDrawBehind {
            drawRect(colors.canvas)
            if (image != null && sw > 0 && sh > 0) drawImage(image, dstOffset = offset, dstSize = IntSize(sw, sh))
        }
    }.clip(RectangleShape)
}

fun Modifier.storeTexture(name: String, alpha: Float = 1f): Modifier = composed {
    val tile = if (currentGlassLevel() != GlassLevel.Opaque) storeTile(name) else null
    if (tile == null) Modifier else Modifier.drawWithCache {
        val step = IntSize(max(1, (tile.width * density / 3).roundToInt()), max(1, (tile.height * density / 3).roundToInt()))
        onDrawBehind {
            for (x in 0 until size.width.toInt() step step.width) {
                for (y in 0 until size.height.toInt() step step.height) {
                    drawImage(tile, dstOffset = IntOffset(x, y), dstSize = step, alpha = alpha)
                }
            }
        }
    }
}

enum class StorePanelKind { PANEL, HERO, TILE, LABEL, MAT, SECONDARY }

/** Cache the edge gradient and geometry independently of the moving content.
 * A panel never asks RenderNode to blur or to compute a live elevation. */
fun Modifier.storePanel(
    kind: StorePanelKind = StorePanelKind.PANEL,
    raised: Boolean = false,
    customShape: Shape? = null
): Modifier = composed {
    val p = jerreaderPalette.store
    val solid = currentGlassLevel() == GlassLevel.Opaque
    val radius = when (kind) {
        StorePanelKind.HERO -> p.radii.heroPanel
        StorePanelKind.TILE -> p.radii.settingsTile
        StorePanelKind.LABEL -> p.radii.shelfLabel
        StorePanelKind.MAT -> p.radii.bookMat
        StorePanelKind.SECONDARY -> p.radii.secondaryButton
        StorePanelKind.PANEL -> p.radii.panel
    }
    val frame = kind == StorePanelKind.HERO || kind == StorePanelKind.MAT
    val shape = customShape ?: RoundedCornerShape(radius.dp)
    val fill = when (kind) {
        StorePanelKind.LABEL -> p.label
        StorePanelKind.MAT -> p.mat
        else -> p.board
    }
    if (solid) {
        Modifier.background(if (kind == StorePanelKind.LABEL) p.label.first() else p.homePaper, shape)
            .border(2.dp, p.separator, shape)
    } else {
        val shade = if (kind == StorePanelKind.TILE || kind == StorePanelKind.SECONDARY) Modifier
        else Modifier.drawWithCache {
            val depth = (if (raised || frame) 12.dp else 7.dp).toPx()
            val inset = minOf(5.dp.toPx(), radius.dp.toPx(), size.width / 2)
            val y = size.height - 1.dp.toPx()
            val w = (size.width - 2 * inset).coerceAtLeast(0f)
            // Cached one-dp strips taper at both ends. No elevation or offscreen mask.
            val steps = if (raised || frame) 12 else 7
            val strips = List(steps) { i ->
                val color = p.shadow.copy(alpha = p.shadow.alpha * (1f - (i + .5f) / steps))
                Brush.horizontalGradient(0f to Color.Transparent, .065f to color, .935f to color,
                    1f to Color.Transparent, startX = inset, endX = inset + maxOf(1f, w))
            }
            val strip = Size(w, depth / steps)
            onDrawBehind {
                strips.forEachIndexed { i, brush -> drawRect(brush, Offset(inset, y + i * strip.height), strip) }
            }
        }
        shade.background(Brush.verticalGradient(fill), shape)
            .border(if (frame) 2.dp else 0.8.dp, if (frame) p.frame else p.edge, shape)
            .then(if (p.sign == StoreSign.INLAY && kind != StorePanelKind.TILE) Modifier.drawWithCache {
                val inset = 3.5.dp.toPx()
                val style = androidx.compose.ui.graphics.drawscope.Stroke(0.7.dp.toPx())
                onDrawBehind {
                    if (size.minDimension > 2 * inset) drawRoundRect(p.edge.copy(alpha = 0.75f),
                        Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset),
                        CornerRadius((radius.dp.toPx() - inset).coerceAtLeast(0f)), style = style)
                }
            } else Modifier)
            .then(if (p.texture.isNotEmpty() && (kind == StorePanelKind.PANEL || kind == StorePanelKind.HERO))
                Modifier.clip(shape).storeTexture(p.texture) else Modifier)
    }
}

/**
 * 遮罩卡 (导入中、正在生成): an opaque sheet of the theme's paper under the
 * board, so nothing behind the card reads through it. Goes before the card.
 */
fun Modifier.storeOpaqueBacking(): Modifier = composed {
    val p = jerreaderPalette.store
    Modifier.background(p.homePaper, RoundedCornerShape(p.radii.panel.dp))
}

@Composable
fun StoreGroupLabel(text: String, modifier: Modifier = Modifier) {
    val p = jerreaderPalette.store
    Box(modifier.storePanel(StorePanelKind.LABEL).heightIn(min = if (p.radii.shelfLabel == 0f) 20.dp else 22.dp)
        .padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
        Text(text, color = p.shelfLabelText, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

fun Modifier.storeButtonFill(): Modifier = composed {
    val p = jerreaderPalette.store
    val shape = RoundedCornerShape(p.radii.primaryButton.dp)
    val solid = currentGlassLevel() == GlassLevel.Opaque
    when {
        solid -> Modifier.background(p.button[p.button.size / 2], shape)
        p.button.size == 1 -> Modifier.background(p.button.first(), shape).drawWithCache {
            val inset = minOf(16.dp.toPx(), size.width / 2)
            onDrawBehind { drawLine(p.buttonEdge, Offset(inset, 0f), Offset(size.width - inset, 0f), 1.dp.toPx()) }
        }
        else -> {
            val stops = p.button.mapIndexed { i, color ->
                (when (i) { 0 -> 0f; p.button.lastIndex -> 1f; else -> p.buttonMiddle }) to color
            }.toTypedArray()
            Modifier.background(if (p.diagonal) Brush.linearGradient(*stops) else Brush.verticalGradient(*stops), shape)
                .border(if (p.button.size == 2) 0.6.dp else 1.dp, p.buttonEdge, shape)
        }
    }
}

@Composable
fun StoreShelf(modifier: Modifier = Modifier) {
    val p = jerreaderPalette.store
    val solid = currentGlassLevel() == GlassLevel.Opaque
    Box(modifier.fillMaxWidth().height(18.dp)) {
        val face = Modifier.fillMaxWidth().height(p.shelfHeight.dp).clip(RectangleShape)
        Box(if (solid) face.background(p.frame) else face.background(Brush.verticalGradient(p.shelf))
            .then(if (p.sign == StoreSign.INLAY || p.sign == StoreSign.CURTAIN) Modifier.storeTexture("wood") else Modifier))
        if (!solid && p.sign != StoreSign.CUTOUT && !p.plain) {
            Row(Modifier.fillMaxWidth().offset(y = (-9).dp).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween) {
                repeat(2) { Box(Modifier.size(if (p.sign == StoreSign.INLAY) 9.dp else 3.dp, 26.dp)
                    .background(p.frame, RoundedCornerShape(50))) }
            }
        }
    }
}

@Composable
fun StoreDesk(modifier: Modifier = Modifier) {
    val p = jerreaderPalette.store
    Box(modifier.clip(RectangleShape).storeScene(home = true, desk = true)) {
        Spacer(Modifier.fillMaxWidth().height(2.dp).background(p.edge))
    }
}

internal fun Modifier.storeLens(sampleBackdrop: Boolean = true): Modifier = composed {
    val p = jerreaderPalette.store
    val shape = RoundedCornerShape(p.radii.segmentLens.dp)
    if (currentGlassLevel() == GlassLevel.Opaque) Modifier.background(p.homePaper, shape).border(2.dp, p.accent, shape)
    else Modifier.glassSurface(shape, GlassRole.Track, p.homePaper, opacity = 0.55f, sampleBackdrop = sampleBackdrop)
        .background(p.lens, shape).border(0.8.dp, p.edge, shape)
        .then(if (p.sign == StoreSign.CUTOUT) Modifier.drawWithCache {
            onDrawBehind { drawRect(p.ribbon, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) }
        } else Modifier)
}

@Composable
fun StoreDock(collapsed: Boolean, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val p = jerreaderPalette.store
    val motion = spring<androidx.compose.ui.unit.Dp>(StoreMotion.dockDampingRatio, StoreMotion.dockStiffness)
    val w = if (collapsed) 50.dp else 272.dp
    val h = if (collapsed) 50.dp else 62.dp
    val reduce = LocalJerreaderReduceMotion.current
    val width by animateDpAsState(w, motion, label = "dock width")
    val height by animateDpAsState(h, motion, label = "dock height")
    val radius by animateDpAsState(if (collapsed) 25.dp else p.radii.dock.dp, motion, label = "dock corner")
    val shape = RoundedCornerShape(if (reduce) { if (collapsed) 25.dp else p.radii.dock.dp } else radius.coerceAtLeast(0.dp))
    Box(modifier.size(if (reduce) w else width.coerceAtLeast(1.dp), if (reduce) h else height.coerceAtLeast(1.dp))
        .glassSurface(shape, GlassRole.Track, p.homePaper, minimumFlatAlpha = .97f)
        .then(if (p.sign == StoreSign.INLAY) Modifier.background(
            p.homePaper.copy(alpha = if (jerreaderPalette.isDark) .46f else .66f),
            shape) else Modifier),
        contentAlignment = Alignment.Center, content = content)
}

/**
 * One row of a lazy list on a theme board (iOS `StoreGroupPanel`): the board runs on through
 * the rows, and only the [first] and [last] show its corners.
 */
@Composable
fun StorePanelSlice(
    first: Boolean,
    last: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val radius = jerreaderPalette.store.radii.panel.dp
    Box(modifier.fillMaxWidth().clipToBounds()) {
        Box(
            Modifier.matchParentSize().layout { measurable, constraints ->
                val above = if (first) 0 else radius.roundToPx()
                val below = if (last) 0 else radius.roundToPx()
                val height = constraints.maxHeight + above + below
                val board = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                layout(constraints.maxWidth, constraints.maxHeight) { board.place(0, -above) }
            }.storePanel()
        )
        content()
    }
}
