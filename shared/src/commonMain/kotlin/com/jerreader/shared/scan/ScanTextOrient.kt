// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第二段）—— 判方向用的“竖排字重排成横排”和识字证据。
// 对应 Swift: ScanTextOrient.swift。系统识字（ML Kit 等）只在这里经 TextRecognizer 接口注入，核心不依赖任何识字库。
//
// 步骤（页面先缩到长边 1600）：
// 1. 墨：亮度 < 纸白 − 0.4 ×（纸白 − 黑点），纸白是曲面（estimatePaperWhite），黑点是全页 1% 分位。
// 2. 字号不定，按 6 个字号 m 各找一遍：组成块的长边在 [0.3m, 1.3m]。
// 3. 字块画成实心框，竖向膨胀 0.6m、横向 0.15m，连通块就是一列；高 ≥ 2.2 × 宽、≥ 2.5m、宽在 [0.45m, 1.6m]、
//    周围外扩半个字后亮像素 ≥ 50% 的算竖列；不同字号找到的重叠列留长的。
// 4. 每列按横向投影的空行切成字格，太扁的格并到邻格；每格缩放到同一高度，从左到右排成一行。
// 5. 最多 40 列，每列一行，行间留白，拼成一张图。

package com.jerreader.shared.scan

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

class RestackResult(
    /** 白底黑字的灰度图；没有竖列时 1×1。 */
    val image: Plane,
    val columns: Int,
)

private fun whitePlane(w: Int, h: Int): Plane = Plane(w, h, FloatArray(w * h) { 255f })

fun restackVerticalText(page: RGBImage, longSide: Int = 1600, maxColumns: Int = 40): RestackResult {
    val (w, h) = fitLongSide(page.width, page.height, longSide)
    val L = areaResize(page.luma(), w, h)
    val (Wp, _) = estimatePaperWhite(L)
    val ink = ByteArray(w * h)
    val bright = ByteArray(w * h)
    // 墨的门限按纸白和黑点之间取：低于 纸白 − 0.4 ×（纸白 − 黑点）。黑点 = 全页亮度 1% 分位。
    val black = percentile(L.data, 0.01f)
    for (i in 0 until w * h) {
        ink[i] = if (L.data[i] < Wp.data[i] - 0.4f * max(0f, Wp.data[i] - black)) 1 else 0
        bright[i] = if (L.data[i] > 0.8f * Wp.data[i]) 1 else 0
    }
    // 8 连通块
    val lab = IntArray(w * h) { -1 }
    val boxes = ArrayList<IntArray>()          // x0, y0, x1, y1
    val stack = IntArray(w * h)
    for (i in 0 until w * h) {
        if (ink[i].toInt() == 0 || lab[i] >= 0) continue
        val id = boxes.size
        val b = intArrayOf(i % w, i / w, i % w, i / w)
        var sp = 0
        lab[i] = id; stack[sp++] = i
        while (sp > 0) {
            val j = stack[--sp]
            val x = j % w
            val y = j / w
            b[0] = min(b[0], x); b[1] = min(b[1], y); b[2] = max(b[2], x); b[3] = max(b[3], y)
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val k = ny * w + nx
                    if (ink[k].toInt() != 0 && lab[k] < 0) { lab[k] = id; stack[sp++] = k }
                }
            }
        }
        boxes.add(b)
    }
    // 积分图：亮像素比例（判断列是不是在气泡、留白上）
    val bw1 = w + 1
    val integ = IntArray((w + 1) * (h + 1))
    for (y in 0 until h) {
        var row = 0
        for (x in 0 until w) {
            row += if (bright[y * w + x].toInt() != 0) 1 else 0
            integ[(y + 1) * bw1 + x + 1] = integ[y * bw1 + x + 1] + row
        }
    }
    fun brightFrac(x0: Int, y0: Int, x1: Int, y1: Int): Double {
        val a = max(0, x0)
        val b = max(0, y0)
        val c = min(w, x1 + 1)
        val d = min(h, y1 + 1)
        if (c <= a || d <= b) return 0.0
        val s = integ[d * bw1 + c] - integ[b * bw1 + c] - integ[d * bw1 + a] + integ[b * bw1 + a]
        return s.toDouble() / ((c - a) * (d - b)).toDouble()
    }
    val H = max(w, h).toDouble()
    // 多个字号分别找列
    val cols = ArrayList<IntArray>()          // x0, y0, x1, y1, 字高
    for (frac in doubleArrayOf(0.008, 0.012, 0.018, 0.027, 0.04, 0.06)) {
        val m = frac * H
        val glyph = boxes.filter { b ->
            val bw = (b[2] - b[0] + 1).toDouble()
            val bh = (b[3] - b[1] + 1).toDouble()
            max(bw, bh) >= 0.3 * m && bw <= 1.3 * m && bh <= 1.3 * m
        }
        if (glyph.size < 3) continue
        val medH = m.toInt()
        val fill = ByteArray(w * h)
        val dv = max(2, (0.6 * m).toInt())
        val dh = max(1, (0.15 * m).toInt())
        for (b in glyph) {
            for (y in max(0, b[1] - dv)..min(h - 1, b[3] + dv)) {
                for (x in max(0, b[0] - dh)..min(w - 1, b[2] + dh)) fill[y * w + x] = 1
            }
        }
        val cl = labelComponents(fill, w, h)
        val cb = Array(cl.sizes.size) { intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1) }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val l = cl.lab[y * w + x]
                if (l < 0) continue
                val b = cb[l]
                b[0] = min(b[0], x); b[1] = min(b[1], y); b[2] = max(b[2], x); b[3] = max(b[3], y)
            }
        }
        for (b in cb) {
            if (b[2] < 0) continue
            val x0 = b[0] + dh
            val x1 = b[2] - dh
            val y0 = b[1] + dv
            val y1 = b[3] - dv
            val cw = x1 - x0 + 1
            val ch = y1 - y0 + 1
            if (cw < 2 || ch < 2) continue
            if (!(ch.toDouble() >= 2.2 * cw.toDouble() && ch.toDouble() >= 2.5 * m && cw.toDouble() <= 1.6 * m && cw.toDouble() >= 0.45 * m)) continue
            // 列周围（外扩半个字）亮的占一半以上：字在气泡或留白上，不是画里的竖线
            val pad = (0.5 * m).toInt()
            if (brightFrac(x0 - pad, y0 - pad, x1 + pad, y1 + pad) < 0.5) continue
            // 和已有的列重叠就留下字格更多（更长）的
            var k = -1
            for (ci in cols.indices) {
                val o = cols[ci]
                if (min(o[2], x1) - max(o[0], x0) > 0 && min(o[3], y1) - max(o[1], y0) > 0) { k = ci; break }
            }
            if (k >= 0) {
                if ((cols[k][3] - cols[k][1]) < ch) cols[k] = intArrayOf(x0, y0, x1, y1, medH)
                continue
            }
            cols.add(intArrayOf(x0, y0, x1, y1, medH))
        }
    }
    if (cols.isEmpty()) return RestackResult(whitePlane(1, 1), 0)
    val sorted = cols.sortedByDescending { (it[3] - it[1]).toDouble() / it[4].toDouble() }
    val top = sorted.take(maxColumns)
    val cellH = 48
    val lines = ArrayList<Plane>()
    for (c in top) {
        val x0 = max(0, c[0] - 2)
        val x1 = min(w - 1, c[2] + 2)
        val cwid = x1 - x0 + 1
        val rows = BooleanArray(c[3] - c[1] + 1)
        for (y in c[1]..c[3]) {
            var any = false
            for (x in x0..x1) if (ink[y * w + x].toInt() != 0) { any = true; break }
            rows[y - c[1]] = any
        }
        val cells = ArrayList<IntArray>()
        var start = -1
        for (k in rows.indices) {
            val r = rows[k]
            if (r && start < 0) start = k
            if (!r && start >= 0) { cells.add(intArrayOf(start, k - 1)); start = -1 }
        }
        if (start >= 0) cells.add(intArrayOf(start, rows.size - 1))
        val merged = ArrayList<IntArray>()
        for (cell in cells) {
            val last = if (merged.isEmpty()) null else merged[merged.size - 1]
            if (last != null && (cell[1] - last[0] + 1).toDouble() <= 1.15 * cwid.toDouble() &&
                ((last[1] - last[0] + 1).toDouble() < 0.6 * cwid.toDouble() || (cell[1] - cell[0] + 1).toDouble() < 0.6 * cwid.toDouble())) {
                merged[merged.size - 1] = intArrayOf(last[0], cell[1])
            } else merged.add(cell)
        }
        if (merged.size < 2) continue
        val gap = cellH / 6
        val line = whitePlane(merged.size * (cellH + gap) + gap, cellH + 2 * gap)
        for ((k, cell) in merged.withIndex()) {
            val gy0 = c[1] + cell[0]
            val gy1 = c[1] + cell[1]
            val gh = gy1 - gy0 + 1
            val sc = cellH.toDouble() / max(gh, cwid).toDouble()
            val dw = max(1, (cwid.toDouble() * sc).toInt())
            val dhh = max(1, (gh.toDouble() * sc).toInt())
            val ox = gap + k * (cellH + gap) + (cellH - dw) / 2
            val oy = gap + (cellH - dhh) / 2
            // 缩小时先按比例取平均（避免锯齿）：每个目标像素取 k×k 个源点
            val ss = max(1, ceil(1 / sc).toInt())
            val scF = sc.toFloat()
            val ssF = ss.toFloat()
            for (yy in 0 until dhh) {
                for (xx in 0 until dw) {
                    var acc = 0f
                    for (sy in 0 until ss) {
                        for (sx in 0 until ss) {
                            val px = x0.toFloat() + (xx.toFloat() + (sx.toFloat() + 0.5f) / ssF) / scF
                            val py = gy0.toFloat() + (yy.toFloat() + (sy.toFloat() + 0.5f) / ssF) / scF
                            acc += L.sample(px, py) / max(1f, Wp.sample(px, py)) * 255f
                        }
                    }
                    line[ox + xx, oy + yy] = min(255f, max(0f, acc / (ss * ss).toFloat()))
                }
            }
        }
        lines.add(line)
    }
    if (lines.isEmpty()) return RestackResult(whitePlane(1, 1), 0)
    var maxW = 0
    var sumH = 0
    for (l in lines) { maxW = max(maxW, l.width); sumH += l.height }
    val outW = min(4000, maxW)
    val lineGap = cellH
    val out = whitePlane(outW, sumH + lineGap * (lines.size + 1))
    var y = lineGap
    for (l in lines) {
        for (yy in 0 until l.height) for (xx in 0 until min(outW, l.width)) out[xx, y + yy] = l[xx, yy]
        y += l.height + lineGap
    }
    return RestackResult(out, lines.size)
}

/**
 * 识字器对重排图的一条观测：字数和这行文字“从左往右”的方向在图上的横向分量（TR.x − TL.x，正 = 字是正的）。
 * Vision 会自动把倒置的横行转过来读，但观测的四角是按文字自身的方向给的：倒置的行 TR 在 TL 左边。
 */
class TextObservation(val kana: Int, val kanji: Int, val dirX: Double) {
    val weight: Double get() = kana.toDouble() + 0.6 * kanji.toDouble()
}

/**
 * 系统识字的注入接口（只判方向用）。输入是灰度 Plane（白底黑字，0–255）：要么是 restackVerticalText 的重排图，要么是整页亮度。
 * 实现方（安卓用 ML Kit 日文文字识别）返回每个文字行的假名数、汉字数、和这行字在图上从左往右的方向的横向分量符号。
 * 假名 U+3041–309F、U+30A0–30FF、U+31F0–31FF，汉字 U+4E00–9FFF、U+3400–4DBF。
 */
fun interface TextRecognizer {
    suspend fun read(page: Plane): List<TextObservation>
}

/** 不识字的实现：永远没有观测（orientationOverride 给定时用）。 */
object NoTextRecognizer : TextRecognizer {
    override suspend fun read(page: Plane): List<TextObservation> = emptyList()
}

class OrientationEvidence(val up: Double, val down: Double, val columns: Int)

/**
 * 对一个候选方向（页面已转好）：重排、识字，返回（正向字数，倒向字数，竖列数）。
 * restack = 是否做竖排重排读；direct = 是否整页直读横排。
 */
suspend fun orientationEvidence(
    page: RGBImage, restack: Boolean = true, direct: Boolean = true, read: TextRecognizer,
): OrientationEvidence {
    val r = if (restack) restackVerticalText(page) else RestackResult(whitePlane(1, 1), 0)
    var up = 0.0
    var down = 0.0
    if (r.columns > 0) {
        for (o in read.read(r.image)) {
            if (o.dirX > 0) up += o.weight else if (o.dirX < 0) down += o.weight
        }
    }
    // 横排字（横排的日文条漫、中文漫画、彩色网漫）：整页直接读，行方向同样看 dirX。
    if (!direct) return OrientationEvidence(up, down, r.columns)
    val (w, h) = fitLongSide(page.width, page.height, 1600)
    for (o in read.read(areaResize(page.luma(), w, h))) {
        if (o.dirX > 0) up += o.weight else if (o.dirX < 0) down += o.weight
    }
    return OrientationEvidence(up, down, r.columns)
}
