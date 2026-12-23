package com.jerreader.shared.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import kotlin.math.cos

enum class StoreTitle(val label: String, val secondary: Boolean = false) {
    SHELF("书架"), LEARNING("学习"), SETTINGS("设置"),
    REVIEW("今天复习", true), ALL_NOVELS("全部小说", true), ALL_COMICS("全部漫画", true)
}

@Composable
fun StoreSignboard(title: StoreTitle, modifier: Modifier = Modifier) {
    val p = jerreaderPalette.store
    val solid = currentGlassLevel() == GlassLevel.Opaque
    val small = title.secondary
    val size = if (!small) p.letterSize else if (title == StoreTitle.REVIEW) p.reviewSize else p.allSize
    val gap = if (small) p.smallGap else p.gap
    val glyphs = storeGlyphs(p.asset)
    var large by remember { mutableStateOf(false) }
    val stand = p.sign == StoreSign.STAND
    val plaque = p.sign == StoreSign.INLAY
    val curtain = p.sign == StoreSign.CURTAIN
    val shape = if (stand) RoundedCornerShape(7.dp, 7.dp, if (small) 7.dp else 2.dp, if (small) 7.dp else 2.dp)
        else RoundedCornerShape(3.dp)
    val frame = when {
        !stand && !plaque -> Modifier
        else -> Modifier.height(if (stand) (if (small) 38.dp else 43.dp) else if (small) 36.dp else 35.dp)
            .clip(shape)
            .then(if (solid) Modifier.background(p.signFill.first().copy(alpha = 1f))
                  else Modifier.background(Brush.verticalGradient(p.signFill))
                      .then(if (plaque) Modifier.storeTexture("wood") else Modifier.drawWithCache {
                          val sheen = Brush.linearGradient(0.2f to Color.White.copy(alpha = 0.22f),
                              0.21f to Color.Transparent, 0.31f to Color.Transparent, 0.32f to Color.White.copy(alpha = 0.10f))
                          onDrawBehind { drawRect(sheen) }
                      }))
            .border(if (stand) 1.dp else 1.4.dp, p.edge, shape)
            .then(if (plaque) Modifier.padding(1.4.dp).border(0.5.dp, p.label.last(), shape) else Modifier)
            .padding(horizontal = if (small) 13.dp else if (stand) 15.dp else 14.dp)
    }
    Box(modifier.clearAndSetSemantics { contentDescription = title.label; heading() }
        .pointerInput(title) { detectTapGestures(onLongPress = { large = true }) }) {
        Row(frame, horizontalArrangement = Arrangement.spacedBy(gap.dp), verticalAlignment = Alignment.CenterVertically) {
            title.label.forEachIndexed { i, letter ->
                val path = remember(glyphs, letter) {
                    glyphs?.get(letter.toString())?.let { PathParser().parsePathString(it).toPath().also { path ->
                        path.fillType = PathFillType.NonZero
                    } }
                }
                val reduce = LocalJerreaderReduceMotion.current
                val angle = remember { Animatable(0f) }
                LaunchedEffect(curtain, reduce, solid) {
                    if (curtain && !reduce && !solid) {
                        angle.snapTo(1f)
                        angle.animateTo(0f, tween(StoreMotion.curtainMs.toInt(),
                            if (i % 2 == 0) 0 else StoreMotion.curtainAlternateDelayMs.toInt()))
                    } else angle.snapTo(0f)
                }
                val cell = if (!curtain) Modifier else Modifier.size((size * 1.55f).dp, (size * 1.86f).dp)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        rotationX = 11f * angle.value * cos((1 - angle.value) * 12f)
                    }.clip(RoundedCornerShape(bottomStart = 2.dp, bottomEnd = 2.dp))
                    .then(if (solid) Modifier.background(p.signFill.first()) else
                        Modifier.background(Brush.verticalGradient(p.signFill)).storeTexture("cloth"))
                Box(cell, contentAlignment = Alignment.Center) {
                    // Reserve the exact advance until the process-wide title file is ready.
                    if (glyphs == null) Spacer(Modifier.size(size.dp))
                    else if (path == null) Text(letter.toString(), color = p.letters.first(), fontSize = size.sp)
                    else Canvas(Modifier.size(size.dp)) {
                        val ink = if (solid) SolidColor(if (p.sign == StoreSign.CUTOUT) p.text else p.letters.first())
                            else Brush.verticalGradient(p.letters, endY = 1000f)
                        if (p.sign == StoreSign.CUTOUT && !solid) {
                            val factor = if (small) 0.5f else 1f
                            translate(4.dp.toPx() * factor, 6.dp.toPx() * factor) {
                                scale(this.size.width / 1000f, pivot = Offset.Zero) { drawPath(path, p.shadow) }
                            }
                        }
                        scale(this.size.width / 1000f, pivot = Offset.Zero) {
                            drawPath(path, ink)
                            if (p.strokeEm > 0) drawPath(path, ink, style = Stroke(width = p.strokeEm, join = StrokeJoin.Round))
                        }
                    }
                }
            }
        }
        if (stand && !small) {
            Box(Modifier.matchParentSize().offset(y = 3.dp).padding(horizontal = 9.dp)) {
                for (side in listOf(Alignment.BottomStart, Alignment.BottomEnd)) {
                    Box(Modifier.align(side).size(11.dp, 8.dp).clip(RoundedCornerShape(1.5.dp))
                        .then(if (solid) Modifier.background(p.frame) else Modifier.background(Brush.verticalGradient(p.rail))))
                }
            }
        }
        if (large) Popup(onDismissRequest = { large = false }) {
            Text(title.label, color = p.text, fontSize = 34.sp,
                modifier = Modifier.background(p.homePaper, RoundedCornerShape(12.dp)).padding(16.dp))
        }
    }
}

@Composable
fun StoreLintel(title: StoreTitle, modifier: Modifier = Modifier, home: Boolean = false, trailing: @Composable RowScope.() -> Unit = {}) {
    val p = jerreaderPalette.store
    val solid = currentGlassLevel() == GlassLevel.Opaque
    val height = 108.dp
    // The fade is limited to the 20 dp below the header. It doesn't move
    // the scroll origin or cause a second decode of the scene.
    Box(modifier.fillMaxWidth().height(height)) {
        Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).height(height + 20.dp)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val fade = Brush.verticalGradient(listOf(Color.Black, Color.Transparent),
                    startY = height.toPx(), endY = size.height)
                onDrawWithContent {
                    drawContent()
                    drawRect(fade, blendMode = BlendMode.DstIn)
                }
            }.clip(RectangleShape).storeScene(home = home, lintel = true))
        if (p.sign == StoreSign.INLAY) {
            Box(Modifier.fillMaxWidth().height(height - 10.dp).background(p.frame)
                .clip(RectangleShape).storeTexture("wood"))
        }
        Spacer(Modifier.fillMaxWidth().offset(y = height - if (p.sign == StoreSign.CURTAIN) 56.dp else p.railHeight.dp)
            .height(p.railHeight.dp).then(if (solid) Modifier.background(p.frame)
                else Modifier.background(Brush.verticalGradient(p.rail))))
        val drop = when (p.sign) {
            StoreSign.CURTAIN -> 54.dp
            StoreSign.INLAY -> 53.dp
            StoreSign.STAND -> 48.dp
            StoreSign.CUTOUT -> 43.dp
        }
        StoreSignboard(title, Modifier.offset(20.dp, height - drop))
        Row(Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically, content = trailing)
    }
}
