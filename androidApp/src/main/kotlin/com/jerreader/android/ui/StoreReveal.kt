package com.jerreader.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.jerreader.android.settings.AppThemeChoice
import com.jerreader.shared.ui.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.*

internal val LocalStoreChange = staticCompositionLocalOf<((AppThemeChoice, Offset) -> Unit)?> { null }

/** Capture one composited frame of the actual settings stack, including a
 * reveal in progress. Everything behind the aperture remains live. */
@Composable
internal fun StoreReveal(textured: Boolean, apply: (AppThemeChoice) -> Unit, content: @Composable () -> Unit) {
    val layer = rememberGraphicsLayer()
    var captured by remember { mutableStateOf<ImageBitmap?>(null) }
    var center by remember { mutableStateOf(Offset.Zero) }
    var accent by remember { mutableStateOf<StoreTheme?>(null) }
    val progress = remember { Animatable(0f) }
    val after = remember { Animatable(0f) }
    var reveal by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val size = LocalWindowInfo.current.containerSize
    val tablet = with(LocalDensity.current) { size.width.toDp().value >= 600 }
    val dark = jerreaderPalette.isDark
    val plain = jerreaderPalette.store.plain
    val reduced = LocalJerreaderReduceMotion.current
    var fadeOnly by remember { mutableStateOf(false) }
    val change: (AppThemeChoice, Offset) -> Unit = { choice, point ->
        // Into or out of 原生 is a plain fade (reduced already covers leaving it).
        val nativeChange = plain || choice.storefront == StoreTheme.NATIVE
        val fade = reduced || nativeChange
        reveal?.cancel()
        accent = null
        reveal = scope.launch {
            try {
                if (textured) prewarmStore(context.assets, choice, dark, size, tablet)
                ensureActive()
                val image = layer.toImageBitmap()
                ensureActive()
                fadeOnly = fade
                captured = image
                center = point
                progress.snapTo(0f)
                apply(choice)
                withFrameNanos { }
                progress.animateTo(1f, tween(if (nativeChange) 200 else if (fade) 180 else 880, easing = CubicBezierEasing(.42f, .04f, .22f, 1f)))
                captured = null
                if (!fade && textured) {
                    after.snapTo(0f)
                    accent = choice.storefront
                    after.animateTo(1f, tween(if (choice.storefront == StoreTheme.WISTERIA) 4300 else 2000))
                    accent = null
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { captured = null; accent = null; apply(choice) }
        }
    }
    CompositionLocalProvider(LocalStoreChange provides change) {
        Box(Modifier.fillMaxSize().drawWithContent {
            layer.record {
                this@drawWithContent.drawContent()
                captured?.let { image ->
                    if (fadeOnly) drawImage(image, alpha = 1f - progress.value)
                    else {
                        val end = hypot(max(center.x, this.size.width - center.x), max(center.y, this.size.height - center.y))
                        val radius = 20.dp.toPx() + progress.value * (end - 20.dp.toPx())
                        val hole = Path().apply { addOval(Rect(center, radius)) }
                        clipPath(hole, ClipOp.Difference) { drawImage(image) }
                    }
                }
                accent?.let { glint(it, center, after.value) }
            }
            drawLayer(layer)
        }) { content() }
    }
}

private fun DrawScope.glint(theme: StoreTheme, point: Offset, t: Float) {
    val alpha = sin(t * PI.toFloat()).coerceIn(0f, 1f)
    val width = size.width
    val height = size.height
    when (theme) {
        StoreTheme.LIBRARY -> {
            val radius = width * .37f
            val lamp = Brush.radialGradient(listOf(Color(0xffffd161).copy(alpha * .38f), Color.Transparent), point, radius)
            drawCircle(lamp, radius, point)
        }
        StoreTheme.WISTERIA -> repeat(11) { i ->
            val f = ((t - .022f * i) * 1.28f).coerceIn(0f, 1f)
            val p = Offset(width * ((i * 7 % 11 + 1) / 12f) + f * 53.dp.toPx(), height * f * .77f)
            rotate(f * 360, p) {
                drawOval(Color(0xffdfc1ff).copy(.85f * sin(f * PI.toFloat()).coerceIn(0f, 1f)),
                    p - Offset(4.dp.toPx(), 8.dp.toPx()), Size(9.dp.toPx(), 17.dp.toPx()))
            }
        }
        else -> {
            val x = width * (2 * t - .5f)
            rotate(if (theme == StoreTheme.CONCRETE) 34f else 13f, Offset(x, height / 2)) {
                drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha * .3f), Color.Transparent),
                    startX = x - width * .18f, endX = x + width * .18f),
                    Offset(x - width * .18f, -height * .3f), Size(width * .36f, height * 1.6f))
            }
        }
    }
}
