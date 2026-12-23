package com.jerreader.android.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.text.vertical.compose.VerticalText
import androidx.text.vertical.compose.VerticalTextStyle
import com.jerreader.shared.ui.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class U0ProbeActivity : ComponentActivity() {
    companion object {
        val columns = listOf("「ちょっと待って！」", "東京駅で12分待つ。", "コーヒーとABCの本", "小さなバッグを持つ。")
    }
    @Volatile var scrollSamples: List<List<Long>> = emptyList()
    var onReveal: ((String, Float) -> Unit)? = null
    var projection by mutableFloatStateOf(0f)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scene = requireNotNull(intent.getStringExtra("scene"))
        setContent {
            JerreaderTheme(dark = false) {
                Box(Modifier.fillMaxSize().background(Color(0xffebe6d6)), contentAlignment = Alignment.Center) {
                    when (scene) {
                        "scroll" -> U0Scroll { scrollSamples = it }
                        "shelf" -> U0Shelf()
                        "angles" -> Box(Modifier.size(128.dp, 160.dp)) { U0Binding(projection, 64f, 2f) }
                        "home" -> U0Home { event, amount -> onReveal?.invoke(event, amount) }
                        else -> error("Unknown probe")
                    }
                }
            }
        }
    }
}

@Composable
internal fun U0Column(label: String, size: Float, color: Color, modifier: Modifier) {
    VerticalText(text = label, modifier = modifier,
        style = VerticalTextStyle(color = color, fontSize = size.sp, fontFamily = FontFamily.Serif,
            localeList = LocaleList("ja")), maxColumns = 1)
}

@Composable
private fun U0Home(report: (String, Float) -> Unit) {
    val layer = rememberGraphicsLayer()
    var captured by remember { mutableStateOf<ImageBitmap?>(null) }
    var center by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val progress = remember { Animatable(0f) }
    var dark by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val ink = if (dark) Color.White else Color(0xff162824)
    val bg = if (dark) listOf(Color(0xff3c407f), Color.Black) else listOf(Color(0xfff5ebd6), Color(0xffa3d4c2))
    val tint = if (dark) Color(0xff302f44) else Color(0xfffffcf0)
    var tab by remember { mutableStateOf("书架") }
    Box(Modifier.fillMaxSize().drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
        captured?.let {
            report("draw", progress.value)
            val end = kotlin.math.hypot(maxOf(center.x, size.width - center.x), maxOf(center.y, size.height - center.y))
            val radius = 20.dp.toPx() + progress.value * (end - 20.dp.toPx())
            val hole = Path().apply { addOval(Rect(center, radius)) }
            clipPath(hole, ClipOp.Difference) { drawImage(it) }
        }
    }) {
        JerreaderGlassScope {
            Box(Modifier.fillMaxSize().glassSource().background(Brush.linearGradient(bg)))
            Column(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                var chosen by remember { mutableIntStateOf(1) }
                Row(Modifier.fillMaxWidth().background(ink.copy(alpha = .12f), CircleShape).padding(4.dp)) {
                    listOf("今天", "词句本", "练习", "翻译").forEachIndexed { i, label ->
                        Box(Modifier.weight(1f).height(44.dp)
                            .then(if (chosen == i) Modifier.glassSurface(CircleShape, GlassRole.Pill, tint) else Modifier)
                            .clickable { chosen = i }, contentAlignment = Alignment.Center) {
                            Text(label, color = ink, fontSize = 15.sp, fontWeight = if (chosen == i) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        listOf(10f, 11.5f).forEach {
                            Box(Modifier.size(28.dp, 125.dp).background(Color(0xff194f47)).padding(top = 15.dp), contentAlignment = Alignment.TopCenter) {
                                U0Column("銀河鉄道の夜", it, Color.White, Modifier.height(105.dp))
                                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).fillMaxWidth().height(2.dp).background(Color(0x99ffdd00)))
                            }
                        }
                    }
                    Row(Modifier.background(Color(0xfffcf9ec), RoundedCornerShape(5.dp)).padding(18.dp)) {
                        U0ProbeActivity.columns.asReversed().forEach {
                            Box(Modifier.width((17 * 1.75).dp), contentAlignment = Alignment.TopCenter) {
                                Box(Modifier.size(23.dp, 190.dp).background(Color(0xffdee8d1), RoundedCornerShape(3.dp)).padding(vertical = 4.dp), contentAlignment = Alignment.TopCenter) {
                                    U0Column(it, 17f, Color(0xff1f332e), Modifier.height(182.dp))
                                }
                            }
                        }
                    }
                }
                Text("选中页面 · $tab", color = ink)
                Box(Modifier.size(52.dp, 72.dp)
                    .background(if (dark) Color(0xff167978) else Color(0xff363376), RoundedCornerShape(3.dp))
                    .semantics { contentDescription = "切换主题" }
                    .onGloballyPositioned { center = it.positionInRoot() + androidx.compose.ui.geometry.Offset(it.size.width / 2f, it.size.height / 2f) }
                    .clickable {
                        reveal?.cancel()
                        reveal = scope.launch {
                            report("capture", 0f)
                            captured = layer.toImageBitmap()
                            report("ready", 0f)
                            progress.snapTo(0f)
                            dark = !dark
                            progress.animateTo(1f, tween(880, easing = CubicBezierEasing(.42f, .04f, .22f, 1f)))
                            captured = null
                            report("end", 1f)
                        }
                    }, contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxSize().padding(5.dp).border(.7.dp, Color(0xfff0d7a7)))
                    Text(if (dark) "☀" else "☾", fontSize = 22.sp, color = Color.White)
                }
            }
            Box(Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 24.dp, bottom = 16.dp)
                .size(50.dp).glassSurface(CircleShape, GlassRole.Pill, tint)
                .semantics { contentDescription = "底栏圆珠" }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        tab = listOf("书架", "学习", "设置")[(change.position.x / 90.dp.toPx()).toInt().coerceIn(0, 2)]
                    }
                }, contentAlignment = Alignment.Center) {
                Text(tab, color = ink, fontSize = 13.sp)
            }
        }
    }
}
