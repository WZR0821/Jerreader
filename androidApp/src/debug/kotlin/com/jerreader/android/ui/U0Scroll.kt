package com.jerreader.android.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.jerreader.shared.ui.jerreaderCanvasBackground

/** A fixed distance per frame, warmed first, with both styles in both orders. */
@Composable
internal fun U0Scroll(results: (List<List<Long>>) -> Unit) {
    val context = LocalContext.current
    val photo = remember {
        context.assets.open("glass_scene_phone_light.jpg").use { checkNotNull(BitmapFactory.decodeStream(it)).asImageBitmap() }
    }
    val state = rememberLazyListState()
    var board by remember { mutableStateOf(false) }
    val step = with(LocalDensity.current) { 16.dp.toPx() }
    val glass = RoundedCornerShape(22.dp)
    val gradient = remember { Brush.linearGradient(0f to Color.White.copy(.72f), .48f to Color.White.copy(.42f), 1f to Color.White.copy(.58f)) }
    Box(Modifier.fillMaxSize()) {
        if (board) {
            Image(photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x6bf7fafa), Color(0x85f3f8f7)))))
        } else Box(Modifier.fillMaxSize().jerreaderCanvasBackground())
        LearningPage(state = state) {
            items(150) { index ->
                val row: @Composable ColumnScope.() -> Unit = {
                    Text("練習  ·  第 ${index + 1} 组")
                    Text("東京駅でコーヒーを飲みながら、本を読む。")
                    Text("在东京站边喝咖啡边看书。")
                }
                if (board) {
                    Column(Modifier.fillMaxWidth().shadow(5.dp, glass).background(gradient, glass)
                        .border(.5.dp, Color.White.copy(.95f), glass).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp), content = row)
                } else LearningCard(content = row)
            }
        }
    }
    LaunchedEffect(state) {
        val samples = mutableListOf<List<Long>>()
        for (next in listOf(false, true, true, false)) {
            board = next
            state.scrollToItem(0)
            repeat(24) { withFrameNanos { state.dispatchRawDelta(step) } }
            val offsets = mutableListOf<Long>()
            var last = withFrameNanos { it }
            repeat(120) {
                val frame = withFrameNanos {
                    state.dispatchRawDelta(step)
                    it
                }
                offsets += frame - last
                last = frame
            }
            check(state.firstVisibleItemIndex >= 8)
            samples += offsets
        }
        results(samples)
    }
}
