package com.jerreader.android.library.photoscan

import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.layout.Layout
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.scan.Pt
import com.jerreader.shared.scan.Quad
import com.jerreader.shared.scan.PhotoScanPage
import com.jerreader.shared.scan.PhotoScanRules
import com.jerreader.shared.ui.JerreaderAccent
import com.jerreader.shared.ui.JerreaderColors
import com.jerreader.shared.ui.JerreaderMenu
import com.jerreader.shared.ui.JerreaderMenuItem
import com.jerreader.shared.ui.LocalJerreaderColors
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.jerreaderColors
import kotlin.math.roundToInt

/**
 * 2.10.0 (A2): iOS holds this page in `.preferredColorScheme(.dark)`, so its accent is the dark mode's one
 * (海蓝 #8DBCE8, not #2C5D8F) whatever the app is set to. The dark counterpart of the colours in force.
 */
@Composable
private fun frameEditorColors(): JerreaderColors {
    val current = LocalJerreaderColors.current
    if (current.isDark) return current
    val accent = JerreaderAccent.entries.firstOrNull { jerreaderColors(it, dark = false).accent == current.accent }
        ?: JerreaderAccent.NATIVE
    return jerreaderColors(accent, dark = true)
}

/**
 * What 调整边框 needs for one page: the photo set upright as a bitmap and the frames in that bitmap's own
 * pixels (左上, 右上, 右下, 左下 as seen), and the way back to the photo's own corners for the page to be made again.
 */
class PhotoScanFrameInput(
    val bitmap: Bitmap,
    /** The frame the page was made from (the user's, else the automatic one). */
    val initialFrame: List<Offset>,
    /** The automatic frame: 自动. */
    val autoFrame: List<Offset>,
    val alternateFrame: List<Offset>? = null,
    /** The cloud's suggestion, when there is one: AI 建议. */
    val aiFrame: List<Offset>?,
    /** The quarter turns that put the photo upright here; the page is made again with it ([PhotoScanPage.uprightQuarters]). */
    val orientation: Int,
    /** The line on top: the reason the frame is unsure, or the usual hint. */
    val explanation: String,
    private val backToPhoto: (List<Offset>) -> Quad,
    /** UI-test fixture (debug builds): the magnifier starts up on the first corner, as a finger there would hold it. */
    val holdFirstCorner: Boolean = false
) {
    internal var draft: List<Offset> = initialFrame
    internal val history = androidx.compose.runtime.mutableStateListOf<List<Offset>>()

    fun toPhotoQuad(frame: List<Offset>): Quad = backToPhoto(frame)

    /** Nothing to free by hand: the bitmap goes with the last reference (recycling it under a frame still being drawn would crash). */
    fun release() = Unit

    companion object {
        /** Sets the page's photo upright with the session and expresses the frames in it. */
        suspend fun prepare(
            session: PhotoScanSession,
            page: PhotoScanPage,
            fakeAiFrame: Boolean = false,
            holdFirstCorner: Boolean = false
        ): PhotoScanFrameInput {
            val photo = checkNotNull(session.photo(page.photoId)) { "The photo is gone" }
            val upright = checkNotNull(session.uprightPhoto(page.photoId, page.uprightQuarters)) { "The photo cannot be opened" }
            val transform = upright.transform
            fun display(quad: Quad?): List<Offset>? = quad?.let { transform.toDisplay(it).corners.map { p -> Offset(p.x.toFloat(), p.y.toFloat()) } }
            val auto = checkNotNull(display(page.autoQuad))
            return PhotoScanFrameInput(
                bitmap = upright.bitmap,
                initialFrame = display(page.userQuad) ?: auto,
                autoFrame = auto,
                alternateFrame = if (session.pages.value.count { it.photoId == page.photoId } == 1)
                    display(photo.autoGuess.alternative) else null,
                aiFrame = display(page.aiQuad) ?: if (fakeAiFrame) {
                    // UI-test fixture: the automatic frame drawn 3% in towards its middle.
                    val middle = Offset(auto.map { it.x }.average().toFloat(), auto.map { it.y }.average().toFloat())
                    auto.map { Offset(middle.x + (it.x - middle.x) * 0.97f, middle.y + (it.y - middle.y) * 0.97f) }
                } else null,
                orientation = page.uprightQuarters,
                explanation = PhotoScanRules.frameCaption(photo, page),
                backToPhoto = { frame -> transform.fromDisplay(Quad(frame.map { Pt(it.x.toDouble(), it.y.toDouble()) })) },
                holdFirstCorner = holdFirstCorner
            )
        }
    }
}

private val HandleTouch = 44.dp
private val CornerDiameter = 22.dp
private val EdgeLength = 28.dp
private val EdgeThickness = 10.dp
private val MagnifierDiameter = 120.dp
private val MagnifierGap = 80.dp
private const val MAGNIFIER_ZOOM = 2.5f

private val CornerNames = listOf("左上角", "右上角", "右下角", "左下角")
private val EdgeNames = listOf("上边", "右边", "下边", "左边")

/** A handle being dragged: corners are 0–3, edges 4–7 (edge i is 4 + i). */
private fun Int.isCorner() = this in 0..3

/**
 * 调整边框 (2.10.0 R5): the photo set upright on black, the frame over it with a dimmed outside, four round
 * corner handles and four capsule edge handles, a magnifier while one is held, and the bottom bar.
 * Page id `library-photo-frame`. 完成 returns the frame in the bitmap's pixels.
 */
@Composable
fun PhotoScanFrameEditor(
    input: PhotoScanFrameInput,
    onCancel: () -> Unit,
    onDone: (List<Offset>) -> Unit
) {
    val colors = frameEditorColors()
    val imageSize = Size(input.bitmap.width.toFloat(), input.bitmap.height.toFloat())
    var frame by remember(input) { mutableStateOf(input.draft) }
    var selected by remember(input) { mutableStateOf(0) }
    var fit by remember(input) { mutableStateOf(input.draft) }
    fun commit(points: List<Offset>) {
        if (!QuadEditing.isUsable(points, imageSize)) return
        if (points != input.draft) {
            if (input.history.size >= 60) input.history.removeAt(0)
            input.history.add(input.draft)
            input.draft = points
        }
        frame = points
        fit = points
    }
    val inside = frame.map { QuadEditing.clampInside(it, imageSize) }
    val overflow = frame != inside
    fun moved(start: List<Offset>, handle: Int, change: Offset) =
        if (handle.isCorner()) QuadEditing.dragCorner(start, handle, start[handle] + change, imageSize)
        else QuadEditing.dragEdge(start, handle - 4, change, imageSize)
    val canvasDensity = LocalDensity.current.density
    var displayScale by remember(input) { mutableStateOf(1f) }
    fun nudge(handle: Int, direction: Offset): Boolean {
        selected = handle
        val step = moved(frame, handle, direction * (canvasDensity / displayScale))
        if (!QuadEditing.isUsable(step, imageSize)) return false
        commit(step)
        return true
    }
    var held by remember(input) { mutableStateOf<Int?>(if (input.holdFirstCorner) 0 else null) }
    val usable = QuadEditing.isUsable(frame, imageSize)
    val image = remember(input) { input.bitmap.asImageBitmap() }
    BackHandler(onBack = onCancel)
    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("library-photo-frame")
    ) {
        // iOS: .footnote (13 on 18), white 88%, at least 40 high, 16 in from the sides.
        Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            Text(
                when {
                    overflow -> "页面超出画面，可拖动虚线边框或收回画内"
                    input.alternateFrame != null -> "检测到两个边框，请比较后确认"
                    else -> input.explanation
                },
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = Color.White.copy(alpha = .88f),
                textAlign = TextAlign.Center
            )
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val density = LocalDensity.current
            val areaW = with(density) { maxWidth.toPx() }
            val areaH = with(density) { maxHeight.toPx() }
            val viewport = QuadEditing.viewport(imageSize, fit, Size(areaW, areaH), with(density) { 26.dp.toPx() })
            val (origin, scale) = viewport
            androidx.compose.runtime.SideEffect { displayScale = scale }
            fun toArea(p: Offset) = Offset(origin.x + p.x * scale, origin.y + p.y * scale)

            val currentFrame by rememberUpdatedState(frame)
            val handlePoints: List<Offset> =
                (0..3).map { frame[it] } + (0..3).map { QuadEditing.edgeMidpoint(frame, it) }

            val latestHandles by rememberUpdatedState(handlePoints)
            // Track in the parent's stationary coordinates. The handle itself
            // moves under the finger, so its local offsets are not a drag path.
            Box(Modifier.fillMaxSize().pointerInput(input, viewport) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val handle = latestHandles.indices.minByOrNull { i ->
                        (viewport.screen(latestHandles[i]) - down.position).getDistanceSquared()
                    } ?: return@awaitEachGesture
                    val difference = viewport.screen(latestHandles[handle]) - down.position
                    if (maxOf(kotlin.math.abs(difference.x), kotlin.math.abs(difference.y)) > 22.dp.toPx())
                        return@awaitEachGesture
                    down.consume()
                    val start = currentFrame
                    held = handle
                    selected = handle
                    var accepted = start
                    var released = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.size != 1) break
                            val change = event.changes.first()
                            if (change.id != down.id || change.isConsumed) break
                            change.consume()
                            val q = moved(start, handle, (change.position - down.position) / scale)
                            if (QuadEditing.isUsable(q, imageSize)) {
                                accepted = q
                                frame = q
                            }
                            if (!change.pressed) { released = true; break }
                        }
                    } finally {
                        held = null
                        if (released) commit(accepted) else frame = start
                    }
                }
            }) {
                Canvas(Modifier.fillMaxSize()) {
                    drawImage(
                        image,
                        dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
                        dstSize = IntSize((imageSize.width * scale).roundToInt(), (imageSize.height * scale).roundToInt())
                    )
                    val areaFrame = frame.map(::toArea)
                    // Outside the frame dimmed to 55% black.
                    val dim = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(origin, Size(imageSize.width * scale, imageSize.height * scale)))
                        moveTo(areaFrame[0].x, areaFrame[0].y)
                        for (i in 1..3) lineTo(areaFrame[i].x, areaFrame[i].y)
                        close()
                    }
                    drawPath(dim, Color.Black.copy(alpha = .55f))
                    val outline = Path().apply {
                        moveTo(areaFrame[0].x, areaFrame[0].y)
                        for (i in 1..3) lineTo(areaFrame[i].x, areaFrame[i].y)
                        close()
                    }
                    drawPath(outline, colors.accent, style = Stroke(2.dp.toPx(), pathEffect = if (overflow)
                        PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) else null))
                    // Edge capsules, then corners on top of them.
                    for (edge in 0..3) {
                        val mid = toArea(QuadEditing.edgeMidpoint(frame, edge))
                        // The capsule runs along the edge, in the screen's turn of it.
                        val angle = Math.toDegrees(
                            kotlin.math.atan2(
                                (areaFrame[(edge + 1) % 4] - areaFrame[edge]).y.toDouble(),
                                (areaFrame[(edge + 1) % 4] - areaFrame[edge]).x.toDouble()
                            )
                        ).toFloat()
                        rotate(angle, pivot = mid) {
                            val size = Size(EdgeLength.toPx(), EdgeThickness.toPx())
                            val topLeft = Offset(mid.x - size.width / 2f, mid.y - size.height / 2f)
                            drawRoundRect(Color.White, topLeft, size, CornerRadius(size.height / 2f))
                            drawRoundRect(if (selected == edge + 4) Color.Yellow else colors.accent, topLeft, size, CornerRadius(size.height / 2f), style = Stroke(2.dp.toPx()))
                        }
                    }
                    for (corner in 0..3) {
                        val center = areaFrame[corner]
                        drawCircle(Color.White, CornerDiameter.toPx() / 2f, center)
                        drawCircle(if (selected == corner) Color.Yellow else colors.accent, CornerDiameter.toPx() / 2f, center, style = Stroke(2.5.dp.toPx()))
                    }
                }

                // The touch targets: a 44 dp box on every handle, which is also what accessibility sees.
                for (handle in 0..7) {
                    val point = toArea(handlePoints[handle])
                    val half = with(density) { HandleTouch.toPx() } / 2f
                    Box(
                        Modifier
                            .offset { IntOffset((point.x - half).roundToInt(), (point.y - half).roundToInt()) }
                            .size(HandleTouch)
                            .testTag(if (handle.isCorner()) "photoFrame.corner.$handle" else "photoFrame.edge.${handle - 4}")
                            .semantics {
                                role = Role.Button
                                contentDescription = if (handle.isCorner()) "边框${CornerNames[handle]}" else "边框${EdgeNames[handle - 4]}"
                                onClick { selected = handle; true }
                                customActions = steps.map { (name, direction) ->
                                    CustomAccessibilityAction(name) { nudge(handle, direction) }
                                }
                            }
                    )
                }

                // The magnifier: 2.5 times, over the point being moved, above it or below when there is no room.
                held?.let { handle ->
                    val point = handlePoints[handle]
                    val finger = toArea(point)
                    val diameter = with(density) { MagnifierDiameter.toPx() }
                    val center = QuadEditing.magnifierCenter(finger, Size(areaW, areaH), diameter, with(density) { MagnifierGap.toPx() })
                    Canvas(
                        Modifier
                            .offset { IntOffset((center.x - diameter / 2f).roundToInt(), (center.y - diameter / 2f).roundToInt()) }
                            .size(MagnifierDiameter)
                            .testTag("photoFrame.magnifier")
                            .semantics { contentDescription = "放大镜" }
                    ) {
                        drawMagnifier(image, imageSize, point, frame, scale, colors.accent)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            FrameCommand("撤销", "撤销调框", input.history.isNotEmpty(), icon = JerreaderIcon.ARROW_UTURN_LEFT) {
                if (input.history.isNotEmpty()) {
                    input.draft = input.history.removeAt(input.history.lastIndex)
                    frame = input.draft
                    fit = frame
                }
            }
            FrameCommand("收回画内", "收回画内", overflow && QuadEditing.isUsable(inside, imageSize)) { commit(inside) }
            input.alternateFrame?.let { alt -> FrameCommand("备选框", "备选框") { commit(alt) } }
            Box(Modifier.size(width = 0.75.dp, height = 20.dp).background(Color.White.copy(alpha = .3f)))
            steps.forEachIndexed { i, (label, direction) ->
                FrameCommand(listOf("←", "↑", "↓", "→")[i], label, repeat = true) { nudge(selected, direction) }
            }
        }
        BottomBar(
            usable = usable,
            hasAi = input.aiFrame != null,
            onCancel = onCancel,
            onAuto = { commit(input.autoFrame) },
            onFull = { commit(QuadEditing.full(imageSize)) },
            onAi = { input.aiFrame?.let { commit(it) } },
            onDone = { onDone(frame) }
        )
    }
}

private fun DrawScope.drawMagnifier(
    image: androidx.compose.ui.graphics.ImageBitmap,
    imageSize: Size,
    point: Offset,
    frame: List<Offset>,
    pageScale: Float,
    accent: Color
) {
    val radius = size.width / 2f
    val center = Offset(radius, radius)
    // One image pixel is drawn 2.5 times the size it has on the page ([pageScale] screen pixels).
    val zoom = pageScale * MAGNIFIER_ZOOM
    val circle = Path().apply { addOval(Rect(center, radius)) }
    clipPath(circle) {
        drawRect(Color.Black)
        drawImage(
            image,
            dstOffset = IntOffset((center.x - point.x * zoom).roundToInt(), (center.y - point.y * zoom).roundToInt()),
            dstSize = IntSize((imageSize.width * zoom).roundToInt(), (imageSize.height * zoom).roundToInt())
        )
        val outline = Path().apply {
            val mapped = frame.map { Offset(center.x + (it.x - point.x) * zoom, center.y + (it.y - point.y) * zoom) }
            moveTo(mapped[0].x, mapped[0].y)
            for (i in 1..3) lineTo(mapped[i].x, mapped[i].y)
            close()
            // iOS marks each corner with a small ring on the line.
            for (corner in mapped) addOval(Rect(corner, 2.5.dp.toPx()))
        }
        drawPath(outline, accent, style = Stroke(2.dp.toPx()))
        // The cross-hair runs across the whole circle, 1 dp wide (iOS: 120 pt, 1 pt).
        val arm = radius
        drawLine(Color.White, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), 1.dp.toPx())
        drawLine(Color.White, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), 1.dp.toPx())
    }
    drawCircle(Color.White, radius - 1.dp.toPx(), center, style = Stroke(2.dp.toPx()))
}

@Composable
private fun BottomBar(
    usable: Boolean,
    hasAi: Boolean,
    onCancel: () -> Unit,
    onAuto: () -> Unit,
    onFull: () -> Unit,
    onAi: () -> Unit,
    onDone: () -> Unit
) {
    val colors = frameEditorColors()
    var menu by remember { mutableStateOf(false) }
    // iOS: ViewThatFits(取消 · 自动 整张 AI 建议 · 完成), the presets folding into a 调框 menu when their own
    // row does not fit between the two.
    Layout(
        content = {
            Text(
                "取消",
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onCancel)
                    .padding(horizontal = 4.dp, vertical = 10.dp)
                    .testTag("photoFrame.cancel")
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BarCapsule("自动", Color.White, "photoFrame.auto", onAuto)
                BarCapsule("整张", Color.White, "photoFrame.full", onFull)
                if (hasAi) BarCapsule("AI 建议", colors.accent, "photoFrame.ai", onAi)
            }
            Box {
                Text(
                    "调框",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { menu = true }
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                        .testTag("photoFrame.presets")
                )
                // The editor stays dark even when the rest of the app is light.
                androidx.compose.runtime.CompositionLocalProvider(LocalJerreaderColors provides colors) {
                    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(onSurface = colors.store.text)) {
                        JerreaderMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            listOfNotNull(
                                Triple("自动", "photoFrame.auto", onAuto),
                                Triple("整张", "photoFrame.full", onFull),
                                Triple("AI 建议", "photoFrame.ai", onAi).takeIf { hasAi }
                            ).forEach { (name, tag, action) ->
                                JerreaderMenuItem(
                                    text = name,
                                    onClick = { menu = false; action() },
                                    modifier = Modifier.testTag(tag)
                                )
                            }
                        }
                    }
                }
            }
            BarCapsule("完成", colors.accent, "photoFrame.done", onDone, filled = true, enabled = usable)
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp)
    ) { measurables, constraints ->
        val loose = androidx.compose.ui.unit.Constraints()
        val cancel = measurables[0].measure(loose)
        val row = measurables[1].measure(loose)
        val done = measurables[3].measure(loose)
        val gap = 8.dp.roundToPx()
        val fits = row.width <= constraints.maxWidth - cancel.width - done.width - 4 * gap
        val middle = if (fits) row else measurables[2].measure(loose)
        val height = maxOf(constraints.minHeight, cancel.height, middle.height, done.height)
        layout(constraints.maxWidth, height) {
            cancel.placeRelative(0, (height - cancel.height) / 2)
            val middleX = (cancel.width + constraints.maxWidth - done.width - middle.width) / 2
            middle.placeRelative(middleX, (height - middle.height) / 2)
            done.placeRelative(constraints.maxWidth - done.width, (height - done.height) / 2)
        }
    }
}

/**
 * iOS's bordered (a 14 % tint) and borderedProminent (filled accent) capsules. Kept tighter than the shared
 * JerreaderTintedButton, as tight as iOS draws them.
 */
@Composable
private fun BarCapsule(
    text: String,
    tint: Color,
    tag: String,
    onClick: () -> Unit,
    filled: Boolean = false,
    enabled: Boolean = true
) {
    val colors = frameEditorColors()
    val fill = if (filled) tint.copy(alpha = if (enabled) 1f else .4f) else tint.copy(alpha = .14f)
    // iOS's borderedProminent label is white on the (dark mode, light) accent.
    val content = if (filled) Color.White else tint
    Box(
        Modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (filled) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = content.copy(alpha = if (enabled) 1f else .6f),
            maxLines = 1
        )
    }
}

private val steps = listOf("左移" to Offset(-1f, 0f), "上移" to Offset(0f, -1f),
    "下移" to Offset(0f, 1f), "右移" to Offset(1f, 0f))

@Composable
private fun FrameCommand(
    label: String,
    name: String,
    enabled: Boolean = true,
    repeat: Boolean = false,
    icon: JerreaderIcon? = null,
    action: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(action)
    val press = if (!repeat) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = action)
    else Modifier.semantics { role = Role.Button; onClick { current(); true } }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val job = scope.launch {
                delay(420)
                while (true) { current(); delay(95) }
            }
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    if (!change.pressed) {
                        if (change.uptimeMillis - down.uptimeMillis < 420) current()
                        change.consume()
                        break
                    }
                }
            } finally { job.cancel() }
        }
    }
    Box(Modifier.then(press).semantics { contentDescription = name }.heightIn(min = 44.dp)
        .widthIn(min = if (repeat || icon != null) 42.dp else 0.dp).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center) {
        val ink = if (enabled) Color.White else Color.Gray
        if (icon != null) JerreaderGlyph(icon, ink, Modifier.size(17.dp))
        else Text(label, fontSize = if (repeat) 17.sp else 15.sp, color = ink)
    }
}
