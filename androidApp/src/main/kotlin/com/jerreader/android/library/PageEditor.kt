package com.jerreader.android.library

import android.graphics.*
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.jerreader.android.library.photoscan.PhotoImageIO
import com.jerreader.shared.learning.ReaderPracticeRules
import com.jerreader.shared.scan.*
import com.jerreader.shared.ui.SettingsSlider
import com.jerreader.shared.ui.JerreaderDisclosureChevron
import com.jerreader.shared.ui.JerreaderSegmentedPicker
import com.jerreader.shared.ui.JerreaderSheetDialog
import com.jerreader.shared.ui.JerreaderToggle
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.*

internal data class BrushRun(val points: List<Offset>, val radius: Float, val mode: Int, val onSource: Boolean = true)
internal data class EditPage(
    val light: Float = 0f, val contrast: Float = 1f, val scan: Boolean = false,
    val edge: Float = 0f, val gutter: Float = 0f, val spine: Float = .5f,
    val merge: Boolean = false, val swap: Boolean = false, val joint: Float = 0f, val rise: Float = 0f,
    val scale: Float = 1f, val angle: Float = 0f, val strokes: List<BrushRun> = emptyList()
) {
    fun mesh(w: Int, h: Int) = object : PageMap {
        override fun point(u: Double, v: Double): Pt {
            val x = u.coerceIn(0.0, 1.0)
            val y = v.coerceIn(0.0, 1.0)
            val d = (x - spine) / 0.18
            val fold = exp(-d * d)
            val wave = edge * 4 * x * (1 - x) + gutter * fold
            return Pt(w * (x + gutter * .35 * d * fold * 4 * x * (1 - x)), h * (y + wave * 4 * y * (1 - y)))
        }
    }

    suspend fun render(service: ScreenshotComicService, first: ScreenshotPick, second: ScreenshotPick?,
                       preview: Boolean, reviewed: Boolean = false): Bitmap =
        withContext(Dispatchers.Default) {
            suspend fun load(pick: ScreenshotPick): Bitmap {
                val bitmap = service.decodePicture(pick, if (preview) 1_600_000L else 9_000_000L)
                    ?: throw ScreenshotComicException.Unreadable(pick.fileName)
                val factor = (if (preview) 960f else 3600f) / max(bitmap.width, bitmap.height)
                if (factor >= 1f) return bitmap
                return Bitmap.createScaledBitmap(bitmap, max(1, (bitmap.width * factor).roundToInt()), max(1, (bitmap.height * factor).roundToInt()), true)
                    .also { if (it !== bitmap) bitmap.recycle() }
            }
            var image = load(first)
            // Ink drawn on the single original travels through the same
            // warp, scale, rotation and left/right swap as its source page.
            val originalInk = strokes.filter { it.onSource }
            if (originalInk.isNotEmpty()) image = paint(image, originalInk, 0f, 1f)
            if (scan || edge != 0f || gutter != 0f) {
                var rgb = PhotoImageIO.toImage(image)
                image.recycle()
                if (scan && reviewed) {
                    // Photo review has already chosen the four corners. A second
                    // detection on a white page can mistake the text for paper.
                    val params = EnhanceParams().apply { trimFraction = 0.0 }
                    rgb = enhancePage(rgb, params).first
                } else if (scan) {
                    val options = ScanOptions().apply { orientationOverride = 0; splitSpreads = false }
                    rgb = scanPhoto(rgb, options).pages.firstOrNull()?.image ?: error("扫描失败，已保留原图。")
                }
                if (edge != 0f || gutter != 0f) rgb = warpPage(rgb, mesh(rgb.width, rgb.height), rgb.width, rgb.height, 1.0)
                image = Bitmap.createBitmap(rgb.toArgbInts(), rgb.width, rgb.height, Bitmap.Config.ARGB_8888)
            }
            ensureActive()
            if (merge && second != null) {
                val original = image
                val other = try { load(second) } catch (e: Throwable) { image.recycle(); throw e }
                try {
                val left = if (swap) other else image
                val right = if (swap) image else other
                val h = left.height
                val h2 = max(1, (h * scale).roundToInt())
                val w2 = max(1, (right.width.toDouble() * h2 / right.height).roundToInt())
                val y = (rise * h).roundToInt()
                val w = ReaderPracticeRules.joinedWidth(left.width, w2, (joint * min(left.width, w2)).roundToInt())
                val height = max(h, h2 + y) - min(0, y)
                require(w in 1..16384 && w.toLong() * height <= 16_000_000) { "拼页尺寸过大，请调整缩放。" }
                image = Bitmap.createBitmap(w, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(image)
                canvas.drawColor(Color.WHITE)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(left, 0f, -min(0,y).toFloat(), paint)
                canvas.translate(w - w2 / 2f, max(0,y) + h2 / 2f)
                canvas.rotate(angle)
                canvas.drawBitmap(right, null, RectF(-w2/2f, -h2/2f, w2/2f, h2/2f), paint)
                } finally {
                    original.recycle()
                    other.recycle()
                }
            }
            paint(image, strokes.filterNot { it.onSource }, light, contrast)
        }

    private suspend fun paint(image: Bitmap, strokes: List<BrushRun>, light: Float, contrast: Float): Bitmap {
            if (light == 0f && contrast == 1f && strokes.isEmpty()) return image
            val w = image.width
            val h = image.height
            val pixels = IntArray(w*h)
            image.getPixels(pixels, 0, w, 0, 0, w, h)
            image.recycle()
            val lut = IntArray(256) { ((it - 128) * contrast + 128 + light * 255).roundToInt().coerceIn(0,255) }
            for (i in pixels.indices) {
                val p = pixels[i]
                pixels[i] = Color.rgb(lut[Color.red(p)], lut[Color.green(p)], lut[Color.blue(p)])
            }
            val base = if (strokes.isEmpty()) pixels else pixels.copyOf()
            for (stroke in strokes) {
                currentCoroutineContext().ensureActive()
                val r = max(1, (stroke.radius * min(w,h)).toInt())
                var last = stroke.points.firstOrNull() ?: continue
                for (point in stroke.points) {
                    val steps = max(1, ceil(hypot((last.x-point.x)*w, (last.y-point.y)*h) / r).toInt())
                    for (step in 1..steps) {
                        val p = last + (point-last) * (step.toFloat()/steps)
                        val x = (p.x*w).toInt().coerceIn(0, w-1)
                        val y = (p.y*h).toInt().coerceIn(0, h-1)
                        val sample = base[y*w + max(0,x-r-2)]
                        for (j in max(0,y-r)..min(h-1,y+r)) for (i in max(0,x-r)..min(w-1,x+r)) {
                            if ((i-x)*(i-x)+(j-y)*(j-y) > r*r) continue
                            val idx = j*w+i
                            pixels[idx] = when (stroke.mode) { 2 -> base[idx]; 1 -> sample; else -> Color.WHITE }
                        }
                    }
                    last = point
                }
            }
            return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        }
}

internal data class EditSnapshot(val analysis: ScreenshotAnalysis, val items: List<ScreenshotReviewItem>)
internal class EditSession {
    val previous = mutableStateListOf<EditSnapshot>()
    val following = mutableStateListOf<EditSnapshot>()
    val halves = mutableMapOf<Uri, List<Pair<ScreenshotPick, Boolean>>>()
    val files = mutableListOf<File>()
    fun close() {
        files.forEach { it.delete() }
        files.clear()
        (previous + following).forEach { it.analysis.release() }
        previous.clear(); following.clear(); halves.clear()
    }
}

@Composable
internal fun PageEditor(model: ScreenshotComicImportViewModel, close: () -> Unit) {
    val read = model.analysis ?: return
    var index by remember { mutableIntStateOf(0) }
    val rows = model.items.map { read.pictures[it.picture].pick to it.included }
    if (index !in rows.indices) return
    var draft by remember(index) { mutableStateOf(EditPage()) }
    val past = remember(index) { mutableStateListOf<EditPage>() }
    val future = remember(index) { mutableStateListOf<EditPage>() }
    var photo by remember(index) { mutableStateOf<Bitmap?>(null) }
    var comparing by remember(index) { mutableStateOf(false) }
    var problem by remember(index) { mutableStateOf("") }
    var mode by remember { mutableIntStateOf(0) }
    var radius by remember { mutableFloatStateOf(.018f) }
    var saving by remember { mutableStateOf(false) }
    var flattening by remember { mutableStateOf(false) }
    // Where the brush is while it paints, in the preview's own pixels.
    var touch by remember { mutableStateOf<Offset?>(null) }
    val scope = rememberCoroutineScope()
    val edits = model.edits
    val service = model.service
    val reviewed = model.source == ScreenshotComicSource.PHOTO
    val split = edits.halves[rows[index].first.uri]
    fun update(next: EditPage) {
        if (next == draft) return
        past.add(draft); future.clear()
        if (past.size > 60) past.removeAt(0)
        draft = next
    }
    LaunchedEffect(index, draft, comparing, saving) {
        if (saving) return@LaunchedEffect
        delay(120)
        try {
            photo = (if (comparing) EditPage() else draft).render(service, rows[index].first, rows.getOrNull(index+1)?.first, true, reviewed)
            problem = ""
        } catch (e: CancellationException) { throw e }
        catch (_: OutOfMemoryError) { problem = "图片过大，请先缩小。" }
        catch (e: Exception) { problem = e.message ?: "暂时无法预览。" }
    }
    fun applyChanges(all: Boolean = false, separate: Boolean = false) {
        if (saving) return
        saving = true
        scope.launch {
            val staged = mutableListOf<File>()
            val pairs = mutableMapOf<Uri, List<Pair<ScreenshotPick, Boolean>>>()
            try {
                val modified = rows.toMutableList()
                if (separate && split != null) {
                    modified.removeAt(index)
                    modified.addAll(index, split)
                } else {
                    val recipe = if (all) EditPage(light = draft.light, contrast = draft.contrast, scan = draft.scan) else draft
                    for (i in rows.indices) {
                        if (if (all) !rows[i].second else i != index) continue
                        val image = recipe.render(service, rows[i].first, rows.getOrNull(i+1)?.first, false, reviewed)
                        val tmp = File.createTempFile("jer-page-", ".png", service.editDir)
                        staged.add(tmp)
                        try {
                            withContext(Dispatchers.IO) { tmp.outputStream().buffered().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
                        } finally { image.recycle() }
                        val pick = rows[i].first.copy(uri = Uri.fromFile(tmp), rotation = 0)
                        modified[i] = pick to rows[i].second
                        edits.halves[rows[i].first.uri]?.let { pairs[pick.uri] = it }
                        if (recipe.merge && i+1 < rows.size) {
                            pairs[pick.uri] = listOf(rows[i], rows[i+1])
                            modified.removeAt(i+1)
                        }
                    }
                }
                if (!model.commitPages(modified)) return@launch
                edits.files.addAll(staged)
                staged.clear()
                edits.halves.putAll(pairs)
                close()
            } catch (e: CancellationException) { throw e }
            catch (_: OutOfMemoryError) { problem = "图片过大，已保留原图。" }
            catch (e: Exception) { problem = e.message ?: "编辑未保存。" }
            finally {
                staged.forEach { it.delete() }
                saving = false
            }
        }
    }
    JerreaderSheetDialog(
        title = "编辑页面",
        onDismiss = close,
        allowMedium = false,
        leadingLabel = "取消",
        actionLabel = "应用",
        onAction = { applyChanges() },
        actionEnabled = !saving,
        canDismiss = !saving
    ) {
        if (saving) Column(Modifier.fillMaxSize(), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Text("正在处理副本…")
        }
        else Column(Modifier.fillMaxSize().padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton({ index-- }, enabled = index > 0) { Text("上一页") }
                Text((index+1).toString() + " / " + rows.size)
                TextButton({ index++ }, enabled = index+1 < rows.size) { Text("下一页") }
            }
            // iOS: the picture at most 340 high, the controls under it; a spinner until it is drawn.
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 340.dp), contentAlignment = Alignment.Center) {
                if (photo == null) CircularProgressIndicator(Modifier.padding(24.dp))
                photo?.let { bitmap ->
                    val ratio = bitmap.width.toFloat() / bitmap.height
                    val w = minOf(maxWidth, maxHeight * ratio)
                    Box(Modifier.width(w).height(w / ratio)) {
                        Image(bitmap.asImageBitmap(), "预览", Modifier.fillMaxSize().pointerInput(mode, radius, comparing, draft) {
                            if (comparing) return@pointerInput
                            val points = mutableListOf<Offset>()
                            fun add(p: Offset) {
                                points.add(Offset((p.x / size.width).coerceIn(0f,1f), (p.y / size.height).coerceIn(0f,1f)))
                            }
                            detectDragGestures(onDragStart = { points.clear(); add(it); touch = it },
                                onDragEnd = {
                                    touch = null
                                    update(draft.copy(strokes = draft.strokes + BrushRun(points.toList(), radius, mode,
                                        onSource = !draft.merge && !draft.scan && draft.edge == 0f && draft.gutter == 0f)))
                                },
                                onDragCancel = { touch = null },
                                onDrag = { change, _ -> change.consume(); add(change.position); touch = change.position })
                        })
                        // The brush's ring under the finger, as wide as what it paints.
                        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                            touch?.let {
                                drawCircle(androidx.compose.ui.graphics.Color(0xFFFF9500), radius * size.minDimension,
                                    Offset(it.x.coerceIn(0f, size.width), it.y.coerceIn(0f, size.height)), style = Stroke(2.dp.toPx()))
                            }
                        }
                    }
                }
            }
            // iOS: 撤销 and 重做 at the start, 看原图 at the far end.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ future.add(draft); draft = past.removeAt(past.lastIndex) }, enabled = past.isNotEmpty()) { Text("撤销") }
                TextButton({ past.add(draft); draft = future.removeAt(future.lastIndex) }, enabled = future.isNotEmpty()) { Text("重做") }
                Spacer(Modifier.weight(1f))
                TextButton({ comparing = !comparing }) { Text(if (comparing) "看效果" else "看原图") }
            }
            if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                JerreaderSegmentedPicker(
                    options = listOf("消除", "邻色", "恢复").mapIndexed { i, name -> i to name },
                    selected = mode,
                    onSelect = { mode = it }
                )
                EditSlider("笔宽", radius, .003f..0.08f, showsValue = false) { radius = it }
                EditSlider("亮度", draft.light, -.4f..0.4f) { update(draft.copy(light = it)) }
                EditSlider("对比度", draft.contrast, .5f..1.8f) { update(draft.copy(contrast = it)) }
                EditToggle("扫描处理", draft.scan) { update(draft.copy(scan = it)) }
                TextButton({ applyChanges(all = true) }) { Text("对全部收入页应用扫描和明暗") }
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { flattening = !flattening },
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("曲面展平", Modifier.weight(1f))
                    JerreaderDisclosureChevron(flattening)
                }
                if (flattening) {
                    EditSlider("纸边", draft.edge, -.09f..0.09f) { update(draft.copy(edge = it)) }
                    EditSlider("书沟", draft.gutter, -.09f..0.09f) { update(draft.copy(gutter = it)) }
                    EditSlider("书脊位置", draft.spine, 0f..1f) { update(draft.copy(spine = it)) }
                }
                if (index+1 < rows.size) {
                    EditToggle("和下一页拼合", draft.merge) { update(draft.copy(merge = it)) }
                    if (draft.merge) {
                        TextButton({ update(draft.copy(swap = !draft.swap)) }) { Text("交换左右") }
                        EditSlider("重叠 / 留缝", draft.joint, -.2f..0.4f) { update(draft.copy(joint = it)) }
                        EditSlider("上下对齐", draft.rise, -.25f..0.25f) { update(draft.copy(rise = it)) }
                        EditSlider("右页缩放", draft.scale, .75f..1.25f) { update(draft.copy(scale = it)) }
                        EditSlider("右页角度", draft.angle, -6f..6f) { update(draft.copy(angle = it)) }
                    }
                }
                if (split != null) TextButton({ applyChanges(separate = true) }) { Text("拆回两页") }
                TextButton({ update(EditPage()) }) { Text("重置调整") }
            }
        }
    }
}

@Composable
private fun EditToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        JerreaderToggle(checked, onChange, label = label)
    }
}

@Composable
private fun EditSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, showsValue: Boolean = true,
                       onChange: (Float) -> Unit) {
    var sliding by remember { mutableStateOf<Float?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label)
        SettingsSlider(
            value = sliding ?: value, range = range, steps = 0, onValueChange = { sliding = it },
            accessibilityLabel = label, modifier = Modifier.weight(1f).testTag("edit-$label"),
            onValueChangeFinished = { sliding?.let(onChange); sliding = null }
        )
        if (showsValue) Text("%.2f".format(sliding ?: value))
    }
}
