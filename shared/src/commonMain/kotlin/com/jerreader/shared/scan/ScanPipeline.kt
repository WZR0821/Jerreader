// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第二段）—— 处理链（读入后的全部步骤）和判方向。
// 对应 Swift: ScanPipeline.swift（ScanOptions 在 ScanOptions.kt，ScaledMap 在 ScanWarp.kt，第一段已写）。
//
// 顺序：工作图（长边 1600，面积平均缩小）→ 分出页面 → 映射（透视 + 弯边，弯得够明显再柱面展平）
// → 判方向（小图识字）→ 深度展平（有模型时）→ 重采样 → 转正 → 手动框硬边界 → 展平后二次裁边/边带填白/手指 → 跨页切分 → 质量提示 → 增强。
// 两个注入点：FlattenModel（深度展平模型推理，安卓 R5 用 ONNX Runtime 实现）、TextRecognizer（系统识字，只判方向用，见 ScanTextOrient.kt）。

package com.jerreader.shared.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.time.TimeSource

/**
 * 深度展平模型（UVDoc）的推理接口。核心不依赖任何推理库。
 * 输入：uvModelInput 的 FloatArray，长度 3·712·488 = 1 042 368，对应张量形状 [1, 3, 712, 488]（N、C、H、W），RGB，0–1。
 * 输出：grid2d，形状 [1, 2, 45, 31]，摊平成 2790 个 Float：先整个 x 平面、后整个 y 平面，每个平面 45 行 × 31 列，行优先；
 * 值在 [-1, 1] 左右，align_corners = True。输出若是 [1, 45, 31, 2]（通道在最后）要自己重排；不要转置、不要换 NHWC。
 * 失败返回 null（核心会退回本地展平）。
 */
fun interface FlattenModel {
    suspend fun infer(input: FloatArray): FloatArray?
}

class OrientationDecision(
    /** 矫正后的页面要顺时针转几个 90°。 */
    val quarters: Int,
    /** 四个方向的识字分（没识的为 null）。scores[q] = 支持“顺时针转 q 次”的字数。 */
    val scores: Array<Double?>,
    val confident: Boolean,
)

class ScanPage(val image: RGBImage, val isGray: Boolean, val enhance: EnhanceInfo)

/** 填过的像素（分析图尺寸 w×h，覆盖增强前的整页）和那时的页面映射。 */
class FillLog(val mask: BooleanArray, val w: Int, val h: Int, val map: PageMap)

class ScanResult(
    val detection: PageDetection?,
    /** 原图坐标、照片方位的映射（展平后的）。 */
    val map: PageMap?,
    val flattened: Boolean,
    val orientation: OrientationDecision,
    val pages: List<ScanPage>,
    val quality: QualityReport,
    val spreadSplitX: Int?,
    /** 毫秒。 */
    val timings: Map<String, Double>,
) {
    /** 每页输出到原图的映射（转正后页面坐标 → 原图连续坐标，含裁边）。 */
    var pageMaps: List<PageMap> = emptyList()
    /** 走了深度展平（UVDoc）。 */
    var deep = false
    /** 本地估的页面长宽比（宽/高，转正后），批内取中位数用。 */
    var aspectEstimate = 0.0
    var trim: TrimResult? = null
    /** 没填掉（压到画面）的贴边手指面积占页面的比例。 */
    var fingerArea = 0.0
    /** 边带填白线（上右下左）。 */
    var junkLines: Array<JunkLine?> = arrayOfNulls(4)
    var gutterClipped = false
    /** 压到画面的贴边肤色块总面积（页面比例）和其中扩散补平的块数。 */
    var fingerContentArea = 0.0
    var fingerInpainted = 0
    var fillLog: FillLog? = null
}

/**
 * 判方向（重排竖排字 + 读出的行方向）。
 * 1. 先按“单页是竖的”取让页面变竖的方向 a，重排、识字：正向字数 up、倒向字数 down。大的 ≥ 3 且 ≥ 小的 3 倍：定了。
 * 2. 不然再试 a+1（横过来的两种），证据打 0.6 折，四个方向里取分最高的。
 * 3. 最高分 < 3：没把握，用 fallback，校对页提示。
 */
suspend fun decideOrientation(page: RGBImage, fallback: Int = 0, read: TextRecognizer): OrientationDecision {
    val scores = arrayOfNulls<Double>(4)
    val a = if (page.width > page.height) 1 else 0
    // 先只用重排（竖排）证据；够决定（≥ 6 分且 3 倍于反向）就不再整页直读
    val pa = rotate90(page, a)
    val e0 = orientationEvidence(pa, restack = true, direct = false, read = read)
    if (max(e0.up, e0.down) >= 6 && max(e0.up, e0.down) >= 3 * min(e0.up, e0.down)) {
        scores[a] = e0.up
        scores[(a + 2) % 4] = e0.down
        return OrientationDecision(if (e0.up >= e0.down) a else (a + 2) % 4, scores, true)
    }
    val ed = orientationEvidence(pa, restack = false, direct = true, read = read)
    val up1 = e0.up + ed.up
    val down1 = e0.down + ed.down
    scores[a] = up1
    scores[(a + 2) % 4] = down1
    val hi = max(up1, down1)
    val lo = min(up1, down1)
    if (hi >= 3 && hi >= 3 * lo) {
        return OrientationDecision(if (up1 >= down1) a else (a + 2) % 4, scores, hi >= 6)
    }
    val b = (a + 1) % 4
    val e2 = orientationEvidence(rotate90(page, b), restack = true, direct = true, read = read)
    scores[b] = 0.6 * e2.up
    scores[(b + 2) % 4] = 0.6 * e2.down
    var bestQ = 0
    for (q in 1 until 4) if ((scores[q] ?: 0.0) > (scores[bestQ] ?: 0.0)) bestQ = q
    val sorted = scores.map { it ?: 0.0 }.sortedDescending()
    if (sorted[0] < 3) return OrientationDecision(fallback, scores, false)
    return OrientationDecision(bestQ, scores, sorted[0] >= 6 && sorted[0] >= 2 * sorted[1])
}

/** 弯边离弦的最大距离。 */
fun bow(c: EdgeCurve): Double {
    if (c.points.size <= 2) return 0.0
    val a = c.points.first()
    val b = c.points.last()
    var m = 0.0
    var first = true
    for (p in c.points) {
        val d = distanceToSegment(p, a, b)
        if (first || d > m) { m = d; first = false }
    }
    return m
}

/** 页面映射在原图上的输出尺寸（不放大，长边不超过 maxLong）及超采样比（= 1/s）：Triple(宽, 高, sourceScale)。 */
fun outputSize(m: PageMap, cylinder: CylinderMap?, maxLong: Int): Triple<Int, Int, Double> {
    var (w, h) = mappedSize(m)
    if (cylinder != null) {
        // 以最长的母线（离镜头最近的那条）为尺度
        val base = cylinder.base
        var href = 0.0
        for (i in 0..64) {
            val t = i.toDouble() / 64.0
            val len = if (cylinder.axis == 0) base.point(t, 0.0).dist(base.point(t, 1.0)) else base.point(0.0, t).dist(base.point(1.0, t))
            href = max(href, len)
        }
        if (cylinder.axis == 0) { h = href; w = href * cylinder.aspect } else { w = href; h = href / cylinder.aspect }
    }
    val s = min(1.0, maxLong.toDouble() / max(w, h))
    return Triple(max(16, roundAway(w * s).toInt()), max(16, roundAway(h * s).toInt()), 1 / s)
}

/** 网格是否可信：值都是有限数且绝对值 ≤ 1.3，映射出的页面轮廓（折线围成的面积）占裁块 ≥ 25%。没有查翻折。 */
fun uvGridSane(g: GridMap): Boolean {
    for (v in g.grid) if (v.isNaN() || v.isInfinite() || abs(v) > 1.3f) return false
    val o = ArrayList<Pt>()
    for (i in 0..40) o.add(g.point(i.toDouble() / 40.0, 0.0))
    for (i in 0..40) o.add(g.point(1.0, i.toDouble() / 40.0))
    for (i in 0..40) o.add(g.point(1.0 - i.toDouble() / 40.0, 1.0))
    for (i in 0..40) o.add(g.point(0.0, 1.0 - i.toDouble() / 40.0))
    var area = 0.0
    for (i in o.indices) {
        val a = o[i]
        val b = o[(i + 1) % o.size]
        area += a.x * b.y - b.x * a.y
    }
    area = abs(area) / 2
    return area >= 0.25 * (g.rect.w * g.rect.h).toDouble()
}

/** Check strips outside the UVDoc outline. The binding needs separate ink evidence. */
internal fun retainingPaper(grid: GridMap, source: RGBImage, gutter: Int): GridMap {
    val q = grid.quarters
    val w = source.width.toDouble()
    val h = source.height.toDouble()
    val width = if (q % 2 == 0) w else h
    val height = if (q % 2 == 0) h else w
    if (height <= width || width < 240) return grid
    val binding = if (gutter < 0) -1 else (gutter + q) % 4
    fun paper(x: Double, y: Double): Boolean {
        if (x < 0 || y < 0 || x >= width || y >= height) return false
        val p = rotatePoint90(Pt(x, y), width, height, (4 - q) % 4)
        val radius = max(1, (height / 540).toInt())
        var r = 0.0
        var g = 0.0
        var b = 0.0
        var g2 = 0.0
        for (dy in -radius..radius) for (dx in -radius..radius) {
            val i = p.x.toInt() + dx
            val j = p.y.toInt() + dy
            val green = source.g.at(i, j).toDouble()
            r += source.r.at(i, j)
            g += green
            b += source.b.at(i, j)
            g2 += green * green
        }
        val count = (2 * radius + 1) * (2 * radius + 1)
        val mean = g / count
        return mean > 123 && r - g < 37 * count && r - b >= -6 * count && g2 / count - mean * mean < 1225
    }
    fun upright(u: Double, v: Double) = rotatePoint90(grid.point(u, v), w, h, q)
    // Look for several short ink runs straddling the binding-side crop.
    fun bindingMargin(side: Int): Double {
        val sign = if (side == 3) -1.0 else 1.0
        var last = false
        var runs = 0
        var peak = 0
        var across = 0f
        for (i in 0 until 300) {
            val t = 0.02 + i * 0.96 / 299
            val p = upright(if (side == 3) 0.0 else 1.0, t)
            fun sample(offset: Int): Float {
                val r = rotatePoint90(Pt(p.x + offset * sign * width / 1000, p.y), width, height, (4 - q) % 4)
                return source.g.at(r.x.toInt(), r.y.toInt())
            }
            var outer = 0f
            var inner = 0f
            var center = 255f
            for (k in -8..0) inner = max(inner, sample(k))
            for (k in -3..3) center = min(center, sample(k))
            for (k in 9..24) outer = max(outer, sample(k))
            // A brightening beyond the spine suggests the opposite page.
            across += sample(12) + sample(20) - sample(-10) - sample(-6)
            val ink = inner >= 65 && outer >= 58 && center < min(70f, 0.6f * min(inner, outer))
            if (i % 50 == 0) runs = 0
            if (ink && !last) { runs++; peak = max(peak, runs) }
            last = ink
        }
        return if (peak >= 4 && across <= 2 * 300 * 3) 0.022 else 0.0
    }
    fun depth(side: Int): Double {
        if (side == binding) return if (side % 2 == 1) bindingMargin(side) else 0.0
        val vertical = side % 2 == 0
        if (!vertical && binding != (side + 2) % 4) return 0.0
        val edge = if (side == 0 || side == 3) 0.0 else 1.0
        val sign = if (edge == 0.0) -1.0 else 1.0
        val points = (1..19).map { k ->
            val t = k / 20.0
            if (vertical) upright(t, edge) else upright(edge, t)
        }
        fun votes(fraction: Double): Int {
            val dx = if (vertical) 0.0 else width * fraction * sign
            val dy = if (vertical) height * fraction * sign else 0.0
            return points.count { paper(it.x + dx, it.y + dy) }
        }
        if (!vertical) {
            if (votes(0.012) < 7 || votes(0.045) < 6 || votes(0.09) < 6) return 0.0
            // Some inferred meshes stop well inside a speech balloon. If
            // paper continues past the recovered edge, leave room for the
            // outer strokes and the final enhancement trim. Keep the usual
            // limit when the outer strip is dark or outside the source.
            return if (votes(0.125) >= 5) 0.145 else 0.115
        }
        if (votes(0.012) < 6 || votes(0.025) < 5) return 0.0
        return if (votes(0.045) >= 8) 0.065 else 0.029
    }
    val top = depth(0)
    val right = depth(1)
    val bottom = depth(2)
    val left = depth(3)
    if (top + bottom + left + right == 0.0) return grid
    val cols = UVDoc.gridW
    val rows = UVDoc.gridH
    val cw = if (q % 2 == 0) grid.rect.w else grid.rect.h
    val ch = if (q % 2 == 0) grid.rect.h else grid.rect.w
    // Interpolate both edge offsets to avoid collapsing cells near the image boundary.
    val across = Array(cols) { i ->
        val u = i.toDouble() / (cols - 1)
        min(top * height, max(0.0, upright(u, 0.0).y)) to
            min(bottom * height, max(0.0, height - upright(u, 1.0).y))
    }
    val adjusted = grid.grid.copyOf()
    for (y in 0 until rows) {
        val v = y.toDouble() / (rows - 1)
        val a = min(left * width, max(0.0, upright(0.0, v).x))
        val b = min(right * width, max(0.0, width - upright(1.0, v).x))
        for (x in 0 until cols) {
            val u = x.toDouble() / (cols - 1)
            val dx = u * b - (1 - u) * a
            val dy = v * across[x].second - (1 - v) * across[x].first
            adjusted[y * cols + x] += (2 * dx / (cw - 1)).toFloat()
            adjusted[rows * cols + y * cols + x] += (2 * dy / (ch - 1)).toFloat()
        }
    }
    fun node(i: Int) = Pt(adjusted[i].toDouble(), adjusted[i + rows * cols].toDouble())
    for (y in 0 until rows - 1) for (x in 0 until cols - 1) {
        val i = y * cols + x
        val a = node(i)
        val b = node(i + 1)
        val c = node(i + cols + 1)
        val d = node(i + cols)
        if (cross(b - a, d - a) <= 0 || cross(c - b, a - b) <= 0 ||
            cross(d - c, b - c) <= 0 || cross(a - d, c - d) <= 0) return grid
    }
    val proposed = GridMap(adjusted, grid.rect, q)
    return if (uvGridSane(proposed)) proposed else grid
}

/** 本地映射（照片方位）：透视 + 弯边，弯得够明显再柱面展平。det 为 null 时整张图内收 2%。workScale = 原图宽 / 工作图宽。 */
fun localPageMap(src: RGBImage, det: PageDetection?, workScale: Double, options: ScanOptions): Pair<PageMap, CylinderMap?> {
    var map: PageMap
    val m0 = det?.pageMap()
    if (det != null && m0 != null) {
        map = ScaledMap(m0, workScale)
    } else {
        // 没找到：整张图内收 2% 当页面
        val iw = src.width.toDouble()
        val ih = src.height.toDouble()
        map = QuadMap.of(Quad(Pt(0.02 * iw, 0.02 * ih), Pt(0.98 * iw, 0.02 * ih), Pt(0.98 * iw, 0.98 * ih), Pt(0.02 * iw, 0.98 * ih)))!!
    }
    // B 档：柱面展平
    var cylinder: CylinderMap? = null
    if (options.flatten && det != null) {
        val tb = max(bow(det.top.curve) / max(1.0, det.quad.tl.dist(det.quad.tr)), bow(det.bottom.curve) / max(1.0, det.quad.bl.dist(det.quad.br)))
        val lr = max(bow(det.left.curve) / max(1.0, det.quad.tl.dist(det.quad.bl)), bow(det.right.curve) / max(1.0, det.quad.tr.dist(det.quad.br)))
        // 书缝已知：书缝在上/下 → 左右两边弯 → 沿 v 展平（axis 1）；书缝在左/右 → 上下两边弯 → 沿 u 展平（axis 0）。
        var axis = if (tb >= lr) 0 else 1
        var bowNeeded = max(tb, lr)
        if (det.gutterSide == 0 || det.gutterSide == 2) { axis = 1; bowNeeded = lr }
        if (det.gutterSide == 1 || det.gutterSide == 3) { axis = 0; bowNeeded = tb }
        if (bowNeeded >= options.flattenMinBow) {
            val f = focalPixels(src.width, src.height, options.focal35)
            val c = CylinderMap(map, axis, f, Pt(src.width.toDouble() / 2, src.height.toDouble() / 2))
            // 估出来的长宽比离谱（> 2.2 或 < 0.45）就不展平，退回透视
            if (c.aspect > 0.45 && c.aspect < 2.2) { cylinder = c; map = c }
        }
    }
    return Pair(map, cylinder)
}

/**
 * 不识字、不跑模型，只估这张的页面长宽比（宽/高，取竖放：短边/长边）。批内导入先对每张调一次、取中位数，
 * 再作为 ScanOptions.pageAspect 传给 scanPhoto。找不到页面返回 null。
 */
fun estimatePageAspect(src: RGBImage, options: ScanOptions = ScanOptions()): Double? {
    val (ww, wh) = fitLongSide(src.width, src.height, options.workLong)
    val work = src.map { areaResize(it, ww, wh) }
    val det = detectPage(work, options.detector) ?: return null
    return detectedPageAspect(src, det, src.width.toDouble() / ww.toDouble(), options)
}

internal fun detectedPageAspect(src: RGBImage, det: PageDetection, scale: Double, options: ScanOptions): Double {
    val (m, c) = localPageMap(src, det, scale, options)
    val (w, h, _) = outputSize(m, c, options.maxOutputLong)
    return min(w, h).toDouble() / max(w, h).toDouble()
}

/** 批内长宽比：各张估计的中位数（只用 0.5–0.95 之间的）；不到 3 张返回 null。 */
fun batchPageAspect(estimates: List<Double>): Double? {
    val v = estimates.filter { it > 0.5 && it < 0.95 }.sorted()
    if (v.size < 3) return null
    return if (v.size % 2 == 1) v[v.size / 2] else (v[v.size / 2 - 1] + v[v.size / 2]) / 2
}

/** 一条边是不是被画面裁掉（两端点都靠同一条画面边，容差 1% 工作图长边）。和 userDetection 的 onFrame 同一个判法。 */
private fun edgeOnFrame(a: Pt, b: Pt, Wd: Double, Hd: Double, tol: Double): Boolean =
    (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > Wd - tol && b.x > Wd - tol) || (a.y > Hd - tol && b.y > Hd - tol)

/**
 * 整条处理链。src 是已按 EXIF 转正的原图。
 * - options.userQuad：手动调框（原图连续坐标、照片方位 tl,tr,br,bl）；给了就不用自动找的框，框是硬边界。
 * - options.orientationOverride：直接指定方向（转正后页面顺时针转几个 90°），给了就不识字。
 * - model：深度展平模型（null = 不带模型，走本地展平）；read：系统识字（只判方向用）。
 */
suspend fun scanPhoto(
    src: RGBImage,
    options: ScanOptions = ScanOptions(),
    orientationFallback: Int = 0,
    model: FlattenModel? = null,
    read: TextRecognizer = NoTextRecognizer,
): ScanResult {
    val timings = LinkedHashMap<String, Double>()
    var t0 = TimeSource.Monotonic.markNow()
    fun lap(k: String) {
        timings[k] = t0.elapsedNow().inWholeNanoseconds / 1.0e6
        t0 = TimeSource.Monotonic.markNow()
    }
    val (ww, wh) = fitLongSide(src.width, src.height, options.workLong)
    val work = src.map { areaResize(it, ww, wh) }
    lap("work")
    var detA = detectPage(work, options.detector)
    val s = src.width.toDouble() / ww.toDouble()
    val uq0 = options.userQuad
    if (uq0 != null) detA = userDetection(uq0.scaled(1 / s), detA, ww, wh)
    val det: PageDetection? = detA
    lap("detect")
    val (map, cylinder) = localPageMap(src, det, s, options)
    lap("map")
    // 判方向：用工作图重采样一张小图
    val (ow0, oh0, _) = outputSize(map, cylinder, options.orientationLong)
    val workMap = ScaledMap(map, 1 / s)
    val small = warpPage(work, workMap, ow0, oh0, 1.0)
    val quality = assessQuality(small.luma())
    quality.lowContrastBackground = det?.method == "lines" || det == null
    val ov = options.orientationOverride
    val orient: OrientationDecision = if (ov != null) {
        OrientationDecision(ov, arrayOfNulls(4), false)
    } else {
        decideOrientation(small, orientationFallback, read)
    }
    quality.orientationUnsure = ov == null && (orient.scores.filterNotNull().maxOrNull() ?: 0.0) < 3
    lap("orientation")
    // 本地估的长宽比（转正后 宽/高）和页面像素尺寸
    val (fw, fh, sc) = outputSize(map, cylinder, options.maxOutputLong)
    val aspectEst = if (orient.quarters % 2 == 0) fw.toDouble() / fh.toDouble() else fh.toDouble() / fw.toDouble()
    // 深度展平：外扩裁块 → 转正 → UVDoc → 网格映射
    var extendedPaper = false
    var recoveredBinding = false
    var deepMap: GridMap? = null
    if (model != null && options.deepFlatten && det != null) {
        val rect = uvCropRect(det.quad.scaled(s), src.width, src.height, options.cropMargin)
        var block = rotate90(src.map { crop(it, rect.x0, rect.y0, rect.w, rect.h) }, orient.quarters)
        if (options.maskCropBackground && det.mainMask.isNotEmpty()) {
            val (aw, ah) = det.analysisSize
            block = uvMaskBlock(block, rect, orient.quarters, det.mainMask, aw, ah, src.width, src.height,
                max(1, (0.015 * max(aw, ah).toDouble()).toInt()))
        }
        lap("crop")
        val g = model.infer(uvModelInput(block))
        if (g != null && g.size == 2 * UVDoc.gridW * UVDoc.gridH) {
            val gm = GridMap(g, rect, orient.quarters)
            if (uvGridSane(gm)) {
                deepMap = if (options.preservePrintedEdges && options.userQuad == null && !options.growCutOff) {
                    retainingPaper(gm, src, det.gutterSide)
                } else gm
                extendedPaper = deepMap !== gm
                val side = if (det.gutterSide < 0) -1 else (det.gutterSide + orient.quarters) % 4
                val x = if (side == 3) 0 else UVDoc.gridW - 1
                recoveredBinding = (side == 1 || side == 3) && deepMap.grid[x] != gm.grid[x]
            }
        }
        lap("model")
    }
    var page: RGBImage
    var upright: PageMap
    var cutOff = false
    val gmap = deepMap
    if (gmap != null) {
        var m: PageMap = gmap
        // 被画面裁掉的边往外长到画面边（默认关）
        if (options.growCutOff && det != null && det.mainMask.isNotEmpty()) {
            val (aw, ah) = det.analysisSize
            val allowed = BooleanArray(4)
            val sides = listOf(det.top, det.right, det.bottom, det.left)
            val Wd = work.width.toDouble()
            val Hd = work.height.toDouble()
            val tol = 0.02 * max(Wd, Hd)
            val qc = det.quad.corners
            for (k in 0 until 4) {
                val nearFrame = edgeOnFrame(qc[k], qc[(k + 1) % 4], Wd, Hd, tol)
                if (sides[k].border || nearFrame) allowed[(k + orient.quarters) % 4] = true
            }
            val ext = growToFrame(gmap, det.mainMask, aw, ah, src.width, src.height)
            for (k in 0 until 4) if (!allowed[k]) ext[k] = 0.0
            if (ext.any { it > 0 }) {
                m = SubMap(gmap, -ext[3], 1 + ext[1], -ext[0], 1 + ext[2])
                cutOff = true
            }
        }
        // 批内长宽比只给竖页、而且四边都在画面里的页用
        val aspect = (if (aspectEst < 1.1 && !cutOff) options.pageAspect else null) ?: aspectEst
        val long = max(fw, fh).toDouble()
        val ow = if (aspect <= 1) max(16, roundAway(long * aspect).toInt()) else long.toInt()
        val oh = if (aspect <= 1) long.toInt() else max(16, roundAway(long / aspect).toInt())
        page = warpPage(src, m, ow, oh, sc)
        upright = m
    } else {
        page = warpPage(src, map, fw, fh, sc)
        page = rotate90(page, orient.quarters)
        upright = RotatedMap(map, orient.quarters)
    }
    lap("warp")
    // 手动调框：框是硬边界。先把输出裁到“来源在框内”的外接矩形，再把框外的填纸白（软边）
    if (uq0 != null) {
        val poly = uq0.corners
        val (bw, bh) = fitLongSide(page.width, page.height, 400)
        var x0 = bw
        var y0 = bh
        var x1 = -1
        var y1 = -1
        for (y in 0 until bh) for (x in 0 until bw) {
            val p = upright.point((x.toDouble() + 0.5) / bw.toDouble(), (y.toDouble() + 0.5) / bh.toDouble())
            if (pointInPolygon(p, poly)) { x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
        }
        if (x1 >= x0 && y1 >= y0) {
            val u0 = x0.toDouble() / bw.toDouble()
            val u1 = (x1 + 1).toDouble() / bw.toDouble()
            val v0 = y0.toDouble() / bh.toDouble()
            val v1 = (y1 + 1).toDouble() / bh.toDouble()
            if (u0 > 0 || v0 > 0 || u1 < 1 || v1 < 1) {
                val px0 = (u0 * page.width.toDouble()).toInt()
                val py0 = (v0 * page.height.toDouble()).toInt()
                val pw = max(16, min(page.width - px0, (u1 * page.width.toDouble()).toInt() - px0))
                val ph = max(16, min(page.height - py0, (v1 * page.height.toDouble()).toInt() - py0))
                page = page.map { crop(it, px0, py0, pw, ph) }
                upright = SubMap(upright, u0, u1, v0, v1)
            }
            val (mw, mh) = fitLongSide(page.width, page.height, 400)
            val outside = BooleanArray(mw * mh)
            for (y in 0 until mh) for (x in 0 until mw) {
                outside[y * mw + x] = !pointInPolygon(upright.point((x.toDouble() + 0.5) / mw.toDouble(), (y.toDouble() + 0.5) / mh.toDouble()), poly)
            }
            if (outside.any { it }) fillMaskSoft(page, outside, mw, mh, paperColor(page))
        }
        lap("userQuad")
    }
    // 展平后二次裁边 + 边带填白 + 手指（压在白边上的用纸色填，压到画面的小块补平、大块出提示）
    var trimInfo: TrimResult? = null
    var fingerArea = 0.0
    var junkLines: Array<JunkLine?> = arrayOfNulls(4)
    var gutterClipped = false
    var fingerContentArea = 0.0
    var fingerInpainted = 0
    var fillLog: FillLog? = null
    if (options.postTrim) {
        val (tw, th) = fitLongSide(page.width, page.height, options.trim.analysisLong)
        var np: BooleanArray? = null
        var skin: BooleanArray? = null
        if (det != null && det.mainMask.isNotEmpty()) {
            val (aw, ah) = det.analysisSize
            val notMain = ByteArray(det.mainMask.size) { if (det.mainMask[it].toInt() == 0) 1 else 0 }
            val npm = projectMask(upright, tw, th, notMain, aw, ah, src.width, src.height, false)
            np = npm
            if (det.skinMask.isNotEmpty()) {
                // 手指是从画面外伸进来的：肤色块有一部分在检出的页面四边形以外
                val qs = det.quad.corners.map { Pt(it.x * aw.toDouble() / work.width.toDouble(), it.y * ah.toDouble() / work.height.toDouble()) }
                val sm = if (options.skinBorderOnly) componentsOutside(det.skinMask, aw, ah, qs) else det.skinMask
                val sk = projectMask(upright, tw, th, sm, aw, ah, src.width, src.height, false)
                skin = sk
                // 手指不作为裁边依据，只填白边上的
                for (i in 0 until tw * th) if (sk[i]) npm[i] = false
            }
        }
        val gs = if (det != null) (if (det.gutterSide >= 0) (det.gutterSide + orient.quarters) % 4 else -1) else -1
        val tr = trimFlattened(page, np, gs, options.trim)
        val W = page.width
        val H = page.height
        // 默认不裁（trimInsets / gutterTrim 都关）
        val ins = tr.insets.copyOf()
        if (!options.trimInsets) {
            for (k in 0 until 4) {
                val keep = if (gs >= 0) k == gs else ((k == 1 || k == 3) && tr.reasons[k] == "邻页谷")
                ins[k] = if (keep && options.gutterTrim) min(ins[k], options.gutterTrimMax) else 0.0
            }
        }
        val x0 = roundAway(ins[3] * W.toDouble()).toInt()
        val x1 = W - roundAway(ins[1] * W.toDouble()).toInt()
        val y0 = roundAway(ins[0] * H.toDouble()).toInt()
        val y1 = H - roundAway(ins[2] * H.toDouble()).toInt()
        if (x1 - x0 >= W / 2 && y1 - y0 >= H / 2 && (x0 > 0 || y0 > 0 || x1 < W || y1 < H)) {
            page = page.map { crop(it, x0, y0, x1 - x0, y1 - y0) }
            upright = SubMap(upright, x0.toDouble() / W.toDouble(), x1.toDouble() / W.toDouble(), y0.toDouble() / H.toDouble(), y1.toDouble() / H.toDouble())
        }
        // 手指：裁后页面上，贴边的肤色块
        val cropped = page.width < W || page.height < H
        val crop0 = if (cropped) CropFraction(x0.toDouble() / W.toDouble(), y0.toDouble() / H.toDouble(), (x1 - x0).toDouble() / W.toDouble(), (y1 - y0).toDouble() / H.toDouble())
        else CropFraction.FULL
        val log = BooleanArray(tw * th)
        if (uq0 != null) {
            for (y in 0 until th) for (x in 0 until tw) {
                if (!pointInPolygon(upright.point((x.toDouble() + 0.5) / tw.toDouble(), (y.toDouble() + 0.5) / th.toDouble()), uq0.corners)) log[y * tw + x] = true
            }
        }
        // 外框深度封顶（画里的横线被误检成外框，残块填色会填进画里）
        val fillFrame: Array<Double?> = Array(4) { k -> tr.frameDepth[k]?.let { min(it, options.fillFrameMax) } }
        // 白行取证的边带填白（垃圾条贯通整条边，内容不会）
        if (options.junkFill) {
            // 被画面裁掉的边上不许“外框当垃圾条”
            val cutPage = BooleanArray(4)
            if (det != null) {
                val Wd = work.width.toDouble()
                val Hd = work.height.toDouble()
                val tol = 0.01 * max(Wd, Hd)
                val qc = det.quad.corners
                val sd = listOf(det.top, det.right, det.bottom, det.left)
                for (k in 0 until 4) {
                    val onFrame = edgeOnFrame(qc[k], qc[(k + 1) % 4], Wd, Hd, tol)
                    if (sd[k].border || onFrame) cutPage[(k + orient.quarters) % 4] = true
                }
            }
            val jr = junkStripEvidence(page, fillFrame, BooleanArray(4) { !cutPage[it] }, options.junk)
            // Do not erase a panel border with recovered type alongside it.
            if (recoveredBinding && gs >= 0) jr.lines[gs] = null
            if (jr.lines.any { it != null }) {
                val filled = applyJunkFill(page, jr.lines, paperColor(page))
                for (y in 0 until th) for (x in 0 until tw) {
                    val py = min(page.height - 1, (y * page.height + page.height / 2) / th)
                    val px = min(page.width - 1, (x * page.width + page.width / 2) / tw)
                    if (filled[py * page.width + px]) log[y * tw + x] = true
                }
            }
            junkLines = jr.lines
            // 次选（默认关）：书沟一侧白行法没出手、本地检出了书沟边 → 来源落在书沟边外侧的填纸白
            if (options.gutterClip && gs >= 0 && jr.lines[gs] == null && det != null && det.gutterSide >= 0) {
                val tol = options.gutterClipTol * max(src.width, src.height).toDouble()
                val cm = gutterClipMask(upright, det.quad.scaled(s), det.gutterSide, gs, tw, th, tol, 0.12, tr.frameDepth[gs])
                if (cm.any { it }) {
                    fillMaskSoft(page, cm, tw, th, paperColor(page))
                    for (i in cm.indices) if (cm[i]) log[i] = true
                    gutterClipped = true
                }
            }
        }
        // 背景、邻页残条（主块以外、不是手指）：贴边、在画格线以外的块填纸色，不出提示
        if (np != null) {
            // A page number can occupy much less than 3% of a recovered margin.
            val inkLimit = if (extendedPaper) min(options.npMaxInk, 0.001) else options.npMaxInk
            fillFingers(page, np, tw, th, crop0, fillFrame, 0.0, options.noFrameFill, inkLimit, log)
        }
        if (skin != null) {
            val f = fillFingers(page, skin, tw, th, crop0, fillFrame, options.fingerInpaintMax, options.noFrameFill, null, log)
            if (f.coversContent) quality.fingerOverContent = true
            fingerArea = f.residualFraction
            fingerContentArea = f.contentArea
            fingerInpainted = f.inpainted
        }
        trimInfo = tr
        fillLog = FillLog(log, tw, th, upright)
    }
    // 来源在照片外的部分（被画面裁掉的页）填纸色（默认不会走到）
    if (cutOff) {
        val (tw, th) = fitLongSide(page.width, page.height, options.trim.analysisLong)
        val off = offFrameMask(upright, tw, th, src.width, src.height)
        if (off.any { it }) fillMaskPaper(page, off, tw, th)
    }
    // 页面贴着画面边框（被裁掉）就提示重拍
    if (det != null) {
        val Wd = work.width.toDouble()
        val Hd = work.height.toDouble()
        val tol = 0.01 * max(Wd, Hd)
        val qc = det.quad.corners
        val sides = listOf(det.top, det.right, det.bottom, det.left)
        for (k in 0 until 4) {
            if (sides[k].border || edgeOnFrame(qc[k], qc[(k + 1) % 4], Wd, Hd, tol)) quality.pageCutOff = true
        }
    }
    lap("trim")
    var pieces: List<RGBImage> = listOf(page)
    var pieceMaps: List<PageMap> = listOf(upright)
    var splitX: Int? = null
    val sp = if (options.splitSpreads) findSpreadSplit(page.luma()) else null
    if (sp != null) {
        val x = sp.x
        val left = page.map { crop(it, 0, 0, x, it.height) }
        val right = page.map { crop(it, x, 0, it.width - x, it.height) }
        val ux = x.toDouble() / page.width.toDouble()
        val lm = SubMap(upright, 0.0, ux, 0.0, 1.0)
        val rm = SubMap(upright, ux, 1.0, 0.0, 1.0)
        pieces = if (options.rightToLeft) listOf(right, left) else listOf(left, right)
        pieceMaps = if (options.rightToLeft) listOf(rm, lm) else listOf(lm, rm)
        splitX = x
    }
    val pages = ArrayList<ScanPage>()
    val maps = ArrayList<PageMap>()
    for ((k, p) in pieces.withIndex()) {
        if (options.enhanceOutput) {
            val (e, info) = enhancePage(p, options.enhance)
            pages.add(ScanPage(e, info.isGray, info))
            // 增强里的裁边（四边各内收 trimFraction，按像素取整）
            val tx = (p.width - e.width).toDouble() / 2 / p.width.toDouble()
            val ty = (p.height - e.height).toDouble() / 2 / p.height.toDouble()
            maps.add(SubMap(pieceMaps[k], tx, 1 - tx, ty, 1 - ty))
        } else {
            pages.add(ScanPage(p, false, EnhanceInfo()))
            maps.add(pieceMaps[k])
        }
    }
    lap("enhance")
    val result = ScanResult(det, map, cylinder != null, orient, pages, quality, splitX, timings)
    result.pageMaps = maps
    result.deep = deepMap != null
    result.aspectEstimate = aspectEst
    result.trim = trimInfo
    result.fingerArea = fingerArea
    result.junkLines = junkLines
    result.gutterClipped = gutterClipped
    result.fingerContentArea = fingerContentArea
    result.fingerInpainted = fingerInpainted
    if (fillLog == null) {
        val (tw, th) = fitLongSide(page.width, page.height, options.trim.analysisLong)
        fillLog = FillLog(BooleanArray(tw * th), tw, th, upright)
    }
    result.fillLog = fillLog
    return result
}
