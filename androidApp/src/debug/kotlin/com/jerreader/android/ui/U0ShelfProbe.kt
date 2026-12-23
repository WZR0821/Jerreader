package com.jerreader.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.*

class U0ShelfContact(val start: Float, val longPress: Long) {
    enum class Phase { Touching, Scrolling, Lifting, Choosing, Menu }
    var phase = Phase.Touching
        private set
    var slot = floor(start / 36).toInt()
        private set
    fun update(ms: Long, x: Float) {
        if (phase == Phase.Scrolling || phase == Phase.Menu) return
        val moved = abs(x - start) > 6
        if (phase == Phase.Touching && ms < 200) {
            if (moved) phase = Phase.Scrolling
            return
        }
        if (phase != Phase.Choosing && ms >= longPress) {
            phase = Phase.Menu
            return
        }
        if (moved) phase = Phase.Choosing
        else if (phase == Phase.Touching) phase = Phase.Lifting
        slot = floor(x / 36).toInt()
    }

    fun end(inside: Boolean, desk: Int): String = when {
        phase == Phase.Scrolling -> "scroll"
        phase == Phase.Menu -> "menu:$slot"
        !inside -> "cancel"
        slot == desk -> "open:$slot"
        else -> "draw:$slot"
    }
}

@Composable
internal fun U0Shelf() {
    val titles = remember { listOf("檸檬", "春と修羅", "こころ", "銀河鉄道の夜") }
    var result by remember { mutableStateOf("点书脊或按住挑书") }
    var active by remember { mutableIntStateOf(3) }
    var raised by remember { mutableStateOf<Int?>(null) }
    var menu by remember { mutableStateOf(false) }
    var position by remember { mutableFloatStateOf(0f) }
    var tilt by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val flight = remember { Animatable(0f) }
    var job by remember { mutableStateOf<Job?>(null) }
    fun draw(i: Int) {
        job?.cancel()
        job = scope.launch {
            flight.snapTo(0f)
            active = i
            flight.animateTo(.2f, tween(92))
            flight.animateTo(.8f, tween(138))
            flight.animateTo(1f, tween(230))
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(result)
        BoxWithConstraints(Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(400.dp)) {
            val width = maxWidth.value
            Box(Modifier.fillMaxWidth().height(180.dp).clipToBounds()
                .semantics { contentDescription = "试选书架" }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val contact = U0ShelfContact(down.position.x / density - position, viewConfiguration.longPressTimeoutMillis)
                        var last = down.position
                        var elapsed = 0L
                        while (true) {
                            val next = when (contact.phase) {
                                U0ShelfContact.Phase.Touching -> 200L
                                U0ShelfContact.Phase.Lifting -> contact.longPress
                                else -> null
                            }
                            val event = if (next == null) awaitPointerEvent()
                                else withTimeoutOrNull((next - elapsed).coerceAtLeast(1)) { awaitPointerEvent() }
                            val sample = event?.changes?.firstOrNull { it.id == down.id }
                            if (event != null && (sample == null || sample.isConsumed || event.changes.size > 1)) {
                                raised = null
                                tilt = 0f
                                break
                            }
                            elapsed = sample?.let { it.uptimeMillis - down.uptimeMillis } ?: checkNotNull(next)
                            val point = sample?.position ?: last
                            sample?.consume()
                            contact.update(elapsed, point.x / density - position)
                            val inside = point.x >= 0 && point.x < size.width && point.y >= 0 && point.y < size.height && contact.slot in 0..18
                            if (sample?.pressed == false || contact.phase == U0ShelfContact.Phase.Menu) {
                                raised = null
                                tilt = 0f
                                result = contact.end(inside, active)
                                if (result.startsWith("draw:")) draw(contact.slot)
                                if (result.startsWith("menu:")) menu = true
                                break
                            }
                            if (contact.phase == U0ShelfContact.Phase.Scrolling) {
                                val dx = (point.x - last.x) / density
                                position = (position + dx).coerceIn(min(0f, size.width / density - 682), 0f)
                                tilt = (-dx * .3f).coerceIn(-5f, 5f)
                            } else if (contact.phase != U0ShelfContact.Phase.Touching) {
                                raised = contact.slot.takeIf { inside }
                            }
                            last = point
                        }
                    }
                }) {
                repeat(19) { i ->
                    val lift = raised?.let { 15 * cos(min(4, abs(i - it)) * PI / 8) } ?: 0.0
                    val h = 156 - i % 3 * 7
                    if (active != i) Box(Modifier.offset((36 * i + position).dp, (180 - h - lift).dp)
                        .width(34.dp).height(h.dp)
                        .graphicsLayer { rotationZ = tilt; transformOrigin = TransformOrigin(.5f, 1f) }
                        .background(Color.hsv((i % 8) * 40f, .4f, .58f))
                        .background(Brush.horizontalGradient(listOf(Color.Black.copy(.25f), Color.White.copy(.12f), Color.Transparent, Color.Black.copy(.28f)))),
                        contentAlignment = Alignment.Center) {
                        U0Column(titles[i % 4], 11.5f, Color.White, Modifier.height(105.dp))
                    }
                }
            }
            Box(Modifier.offset(y = 180.dp).fillMaxWidth().height(8.dp).background(Color(0xff765546)))
            val progress = max(0f, (flight.value - .2f) / .8f)
            val turn = max(0f, (progress - .75f) * 4)
            val origin = active * 36 + 17 + position
            val y = 24 - 22 * min(1f, flight.value * 5) + 224 * progress
            U0Binding(turn, origin + (width / 2 - origin) * turn, y, titles[active % 4])
        }
        Button(onClick = { draw(3) }) { Text("抽书转面") }
        Box {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("打开") }, onClick = { result = "打开"; menu = false })
            }
        }
    }
}

@Composable
internal fun U0Binding(turn: Float, center: Float, y: Float, title: String = "銀河鉄道の夜") {
    val angle = turn * PI.toFloat() / 2
    val spine = max(0f, cos(angle)) * 34
    val left = center - (spine + 110 * sin(angle)) / 2
    val start = TransformOrigin(0f, .5f)
    Box(Modifier.width(34.dp).height(156.dp).graphicsLayer {
        translationX = left.dp.toPx()
        translationY = y.dp.toPx()
        scaleX = spine / 34
        transformOrigin = start
    }.background(Brush.horizontalGradient(listOf(Color.Black, Color(0xff108e89), Color.Black))),
        contentAlignment = Alignment.Center) {
        U0Column(title, 11.5f, Color.White, Modifier.height(118.dp))
    }
    Column(Modifier.width(110.dp).height(156.dp).graphicsLayer {
        translationX = (left + max(0f, spine - .35f)).dp.toPx()
        translationY = y.dp.toPx()
        scaleX = sin(angle)
        transformOrigin = start
    }.background(Brush.linearGradient(listOf(Color(0xff0f353a), Color(0xff16938a), Color(0xff104240)))),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
        Text("☾", color = Color.White, fontSize = 23.sp)
        Text(title, color = Color.White, fontSize = 14.sp)
        Text("宮沢賢治", color = Color.White, fontSize = 11.sp)
    }
}
