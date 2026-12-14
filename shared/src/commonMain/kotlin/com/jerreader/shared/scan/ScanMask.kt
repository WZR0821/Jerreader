// Jerreader 2.10.0 拍照扫描 Kotlin 移植 —— 掩膜小工具（Swift 里在 ScanFill.swift，findPageQuad 要用，所以第一段先写）。
// 第二段做 ScanFill 时不要重复定义这两个函数。

package com.jerreader.shared.scan

/** 射线法判点在多边形内，全 Double。严格不等号决定边上、顶点上的点，别改成 ≤。 */
fun pointInPolygon(p: Pt, poly: List<Pt>): Boolean {
    var inside = false
    var j = poly.size - 1
    for (i in poly.indices) {
        val a = poly[i]
        val b = poly[j]
        if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
        j = i
    }
    return inside
}

/** 掩膜里有像素落在多边形外（或在图像最外一圈格子上）的 4 邻接连通块（整块保留，输出 0/1）。块按行优先发现。 */
fun componentsOutside(mask: ByteArray, w: Int, h: Int, polygon: List<Pt>): ByteArray {
    val lab = IntArray(w * h) { -1 }
    val keep = ArrayList<Boolean>()
    val stack = IntArray(w * h)
    for (s0 in 0 until (w * h)) {
        if (mask[s0].toInt() == 0 || lab[s0] >= 0) continue
        val id = keep.size
        var outside = false
        var sp = 0
        lab[s0] = id
        stack[sp++] = s0
        while (sp > 0) {
            val i = stack[--sp]
            val x = i % w
            val y = i / w
            if (!outside && (x == 0 || y == 0 || x == w - 1 || y == h - 1 ||
                    !pointInPolygon(Pt(x.toDouble() + 0.5, y.toDouble() + 0.5), polygon))) outside = true
            val nb = intArrayOf(if (x > 0) i - 1 else -1, if (x < w - 1) i + 1 else -1, if (y > 0) i - w else -1, if (y < h - 1) i + w else -1)
            for (j in nb) {
                if (j >= 0 && mask[j].toInt() != 0 && lab[j] < 0) { lab[j] = id; stack[sp++] = j }
            }
        }
        keep.add(outside)
    }
    return ByteArray(w * h) { if (lab[it] >= 0 && keep[lab[it]]) 1 else 0 }
}
