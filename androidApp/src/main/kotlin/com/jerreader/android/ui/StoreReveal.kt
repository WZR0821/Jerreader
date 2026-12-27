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
    val displayDensity = LocalDensity.current
    val tablet = with(displayDensity) { size.width.toDp().value >= 600 }
    // The nested layer's DrawScope may delegate density back to itself after
    // drawContent(). Resolve all dp dimensions outside the recording scope.
    val startRadius = with(displayDensity) { 20.dp.toPx() }
    val petalDrift = with(displayDensity) { 53.dp.toPx() }
    val petalOffset = with(displayDensity) { Offset(4.dp.toPx(), 8.dp.toPx()) }
    val petalSize = with(displayDensity) { Size(9.dp.toPx(), 17.dp.toPx()) }
    val dark = jerreaderPalette.isDark
    val reduced = LocalJerreaderReduceMotion.current
    val change: (AppThemeChoice, Offset) -> Unit = { choice, point ->
        reveal?.cancel()
        accent = null
        reveal = scope.launch {
            try {
                if (textured) prewarmStore(context.assets, choice, dark, size, tablet)
                ensureActive()
                val image = layer.toImageBitmap()
                ensureActive()
                captured = image
                center = point
                progress.snapTo(0f)
                apply(choice)
                withFrameNanos { }
                progress.animateTo(1f, tween(if (reduced) 180 else 880, easing = CubicBezierEasing(.42f, .04f, .22f, 1f)))
                captured = null
                // 原生 has no scene, so nothing drifts across it after the reveal.
                if (!reduced && textured && choice.storefront != StoreTheme.NATIVE) {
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
                    if (reduced) drawImage(image, alpha = 1f - progress.value)
                    else {
                        val end = hypot(max(center.x, this.size.width - center.x), max(center.y, this.size.height - center.y))
                        val radius = startRadius + progress.value * (end - startRadius)
                        val hole = Path().apply { addOval(Rect(center, radius)) }
                        clipPath(hole, ClipOp.Difference) { drawImage(image) }
                    }
                }
                accent?.let { glint(it, center, after.value, petalDrift, petalOffset, petalSize) }
            }
            drawLayer(layer)
        }) { content() }
    }
}

private fun DrawScope.glint(
    theme: StoreTheme, point: Offset, t: Float,
    petalDrift: Float, petalOffset: Offset, petalSize: Size
) {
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
            val p = Offset(width * ((i * 7 % 11 + 1) / 12f) + f * petalDrift, height * f * .77f)
            rotate(f * 360, p) {
                drawOval(Color(0xffdfc1ff).copy(.85f * sin(f * PI.toFloat()).coerceIn(0f, 1f)), p - petalOffset, petalSize)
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
