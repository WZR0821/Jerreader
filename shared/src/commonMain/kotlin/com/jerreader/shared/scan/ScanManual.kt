// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第一段）—— 手动调框（SPEC 6.4）。
// 对应 Swift: ScanManual.swift。
// - userDetection：用用户的四角代替自动找的框（手动四角始终为直边，曲面在成册编辑中单独调整），自动检测的肤色、主块掩膜和书缝边照留着。
// - findPageQuad：只找框、不出图（编辑页显示初始框用），给出四角、置信度、是否建议用户调框和原因。

package com.jerreader.shared.scan

import kotlin.math.max
import kotlin.time.TimeSource

/** 用户四角（工作图坐标，照片方位）→ PageDetection。base 是自动检测结果（可为 null），只借它的掩膜和书缝边。 */
fun userDetection(q: Quad, base: PageDetection?, workW: Int, workH: Int): PageDetection {
    val tol = 0.01 * max(workW, workH).toDouble()
    val W = workW.toDouble()
    val H = workH.toDouble()
    fun onFrame(a: Pt, b: Pt): Boolean =
        (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > W - tol && b.x > W - tol) || (a.y > H - tol && b.y > H - tol)
    fun side(a: Pt, b: Pt): SideFit = SideFit(EdgeCurve.straight(a, b), 1.0, onFrame(a, b), false)
    val c = q.corners
    // 上 c0→c1，右 c1→c2，下 c3→c2（左下到右下），左 c0→c3（左上到左下）
    val d = PageDetection(q, side(c[0], c[1]), side(c[1], c[2]), side(c[3], c[2]), side(c[0], c[3]),
        1.0, q, listOf(1.0, 1.0, 1.0, 1.0), 0.0)
    d.method = "user"
    if (base != null) {
        d.analysisSize = base.analysisSize
        d.bgMask = base.bgMask
        d.mainMask = base.mainMask
        d.skinMask = base.skinMask
        d.gutterSide = base.gutterSide
    }
    return d
}

class PageQuadGuess(
    /** 原图坐标、照片方位的四角（左上、右上、右下、左下）。 */
    val quad: Quad,
    /** 0–1：没贴画面边的各边精修有效点比例的最小值（四边都贴边时 1）。 */
    val confidence: Double,
    val suggestAdjust: Boolean,
    val reasons: List<String>,
    /** 缩工作图、找框各花的毫秒。 */
    val resizeMs: Double,
    val detectMs: Double,
    val alternative: Quad? = null,
    val chosenWorkLong: Int? = null,
    val aspectEstimate: Double? = null,
    // Requested only for the first automatic pass, consumed once.
    val prepared: PreparedPageDetection? = null,
)

/** Reuse the chosen scale's geometry on the same immutable batch photo.
 * Masks contain one bit per pixel. No working image or full-size mask survives
 * the analysis phase. The normal detector remains the fallback after a resize.
 */
class PreparedPageDetection internal constructor(
    private val width: Int, private val height: Int,
    private val workWidth: Int, private val workHeight: Int, detection: PageDetection
) {
    private class Bits(mask: ByteArray) {
        private val size = mask.size
        private val bytes = ByteArray((size + 7) / 8)
        init {
            for (i in mask.indices) if (mask[i].toInt() != 0) {
                val p = i shr 3
                bytes[p] = (bytes[p].toInt() or (1 shl (i and 7))).toByte()
            }
        }
        fun expand() = ByteArray(size) { ((bytes[it shr 3].toInt() ushr (it and 7)) and 1).toByte() }
    }

    private val geometry = PageDetection(
        detection.quad, detection.top, detection.right, detection.bottom, detection.left,
        detection.score, detection.coarse, detection.sideScores, detection.extensionPenalty
    ).also {
        it.method = detection.method
        it.gutterSide = detection.gutterSide
        it.analysisSize = detection.analysisSize
    }
    private var main: Bits? = Bits(detection.mainMask)
    private var skin: Bits? = Bits(detection.skinMask)

    internal fun take(src: RGBImage, ww: Int, wh: Int): PageDetection? {
        val paper = main ?: return null
        val fingers = skin ?: return null
        main = null
        skin = null
        if (src.width != width || src.height != height || ww != workWidth || wh != workHeight) return null
        // Do not attach expanded masks to the cached object held by the UI.
        return PageDetection(
            geometry.quad, geometry.top, geometry.right, geometry.bottom, geometry.left,
            geometry.score, geometry.coarse, geometry.sideScores, geometry.extensionPenalty
        ).also {
            it.method = geometry.method
            it.gutterSide = geometry.gutterSide
            it.analysisSize = geometry.analysisSize
            it.mainMask = paper.expand()
            it.skinMask = fingers.expand()
        }
    }
}

class QuadGuessParams {
    var minConfidence = 0.15
    /** 框内（四边各往里收 3%）肤色面积 / 框面积。 */
    var fingerInside = 0.003
}

private fun msSince(m: TimeSource.Monotonic.ValueTimeMark): Double = m.elapsedNow().inWholeNanoseconds / 1.0e6

/** 只找框、不出图。找不到页面时返回整张照片的框并建议调框。 */
fun findPageQuad(src: RGBImage, options: ScanOptions = ScanOptions(), params: QuadGuessParams = QuadGuessParams(), aspectOptions: ScanOptions? = null, prepareNext: Boolean = false): PageQuadGuess {
    var t0 = TimeSource.Monotonic.markNow()
    val (ww, wh) = fitLongSide(src.width, src.height, options.workLong)
    val work = src.map { areaResize(it, ww, wh) }
    val s = src.width.toDouble() / ww.toDouble()
    val resizeMs = msSince(t0)
    t0 = TimeSource.Monotonic.markNow()
    val d = detectPage(work, options.detector)
    if (d == null) {
        val W = src.width.toDouble()
        val H = src.height.toDouble()
        return PageQuadGuess(Quad(Pt(0.0, 0.0), Pt(W, 0.0), Pt(W, H), Pt(0.0, H)), 0.0, true, listOf("没找到页面"), resizeMs, msSince(t0))
    }
    val reasons = ArrayList<String>()
    val sides = listOf(d.top, d.right, d.bottom, d.left)
    var conf = 1.0
    var anyOpen = false
    for (sd in sides) {
        if (!sd.border) {
            if (!anyOpen || sd.support < conf) conf = sd.support
            anyOpen = true
        }
    }
    if (conf < params.minConfidence) reasons.add("四角置信度低")
    if (d.method == "lines") reasons.add("背景和纸颜色接近")
    // 手指：伸到页外的肤色块，在框内（四边往里收 3%）占的面积
    val (aw, ah) = d.analysisSize
    if (d.skinMask.isNotEmpty() && aw > 0) {
        val qs = d.quad.corners.map { Pt(it.x * aw.toDouble() / ww.toDouble(), it.y * ah.toDouble() / wh.toDouble()) }
        val sm = componentsOutside(d.skinMask, aw, ah, qs)
        var sx = 0.0
        var sy = 0.0
        for (p in qs) { sx += p.x; sy += p.y }
        val cx = sx / 4
        val cy = sy / 4
        val inner = qs.map { Pt(cx + 0.94 * (it.x - cx), cy + 0.94 * (it.y - cy)) }
        var n = 0
        var area = 0
        for (y in 0 until ah) {
            for (x in 0 until aw) {
                val p = Pt(x.toDouble() + 0.5, y.toDouble() + 0.5)
                if (!pointInPolygon(p, qs)) continue
                area += 1
                if (sm[y * aw + x].toInt() != 0 && pointInPolygon(p, inner)) n += 1
            }
        }
        if (area > 0 && n.toDouble() > params.fingerInside * area.toDouble()) reasons.add("手指压画面")
    }
    val tol = 0.01 * max(ww, wh).toDouble()
    val qc = d.quad.corners
    for (k in 0 until 4) {
        val a = qc[k]
        val b = qc[(k + 1) % 4]
        val onFrame = (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) ||
            (a.x > ww.toDouble() - tol && b.x > ww.toDouble() - tol) || (a.y > wh.toDouble() - tol && b.y > wh.toDouble() - tol)
        if (sides[k].border || onFrame) { reasons.add("页面没拍全"); break }
    }
    return PageQuadGuess(d.quad.scaled(s), conf, reasons.isNotEmpty(), reasons, resizeMs, msSince(t0),
        aspectEstimate = aspectOptions?.let { detectedPageAspect(src, d, s, it) },
        prepared = if (prepareNext) PreparedPageDetection(src.width, src.height, ww, wh, d) else null)
}

/** Compare scales sequentially, retaining only geometry. The caller enforces the heap budget. */
fun reviewQuad(src: RGBImage, options: ScanOptions, alternateLong: Int, prepareNext: Boolean = false): PageQuadGuess {
    val primary = findPageQuad(src, options, aspectOptions = options, prepareNext = prepareNext)
    val w = src.width.toDouble()
    val h = src.height.toDouble()
    fun area(q: Quad) = kotlin.math.abs(q.signedArea) / (w * h)
    fun excess(q: Quad) = q.corners.maxOf { p -> maxOf(0.0, -p.x/w, p.x/w - 1, -p.y/h, p.y/h - 1) }
    val overflow = excess(primary.quad)
    // When lines intersect far beyond the photo, nearby sampling scales
    // often pick the same spurious line. Use a coarser view of the page.
    val severe = overflow > 0.15
    val secondLong = if (severe) max(480, options.workLong * 2 / 3) else alternateLong
    if (secondLong == options.workLong || max(src.width, src.height) <= minOf(secondLong, options.workLong) ||
        area(primary.quad) <= 0.87 && overflow <= 0.09 && primary.confidence >= 0.08) return primary
    val alternate = ScanOptions().also {
        it.detector = options.detector
        it.workLong = secondLong
    }
    val other = findPageQuad(src, alternate, aspectOptions = options, prepareNext = prepareNext)
    if (!other.quad.isConvex || other.quad.minInteriorAngle < 28 ||
        area(other.quad) < max(0.32, area(primary.quad) * 0.58) ||
        (other.confidence <= 0 && (!severe || excess(other.quad) > 0.01)) ||
        "没找到页面" in other.reasons) return primary
    val delta = primary.quad.corners.zip(other.quad.corners).maxOf { (a, b) ->
        kotlin.math.hypot((a.x-b.x)/w, (a.y-b.y)/h)
    }
    if (delta <= 0.045) return primary
    fun rank(g: PageQuadGuess): Double = minOf(g.confidence, 0.5) - 2 * excess(g.quad) -
        5 * max(0.0, area(g.quad) - 0.82) - (if ("没找到页面" in g.reasons) 1.0 else 0.0)
    val switchScale = rank(other) > rank(primary) + 0.12
    val best = if (switchScale) other else primary
    return PageQuadGuess(best.quad, best.confidence, true, best.reasons + "有两个可能的边框，请确认",
        primary.resizeMs + other.resizeMs, primary.detectMs + other.detectMs,
        if (switchScale) primary.quad else other.quad, if (switchScale) secondLong else options.workLong, best.aspectEstimate, best.prepared)
}
