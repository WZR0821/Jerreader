package com.jerreader.shared.scan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** functions.json 的 estimatePaperWhite，以及 functions-r5.json 里本段函数的用例。 */
class R5FixtureTest {
    private val r5 = Fx.json("functions-r5.json")

    @Test fun estimatePaperWhite_64x48() {
        val o = Fx.json("functions.json").getJSONObject("estimatePaperWhite_64x48")
        val grad = Plane(64, 48)
        for (y in 0 until 48) for (x in 0 until 64) {
            grad.data[y * 64 + x] = 200f + x.toFloat() * 0.5f - (if ((x / 8 + y / 8) % 3 == 0 && x % 8 < 2) 150f else 0f)
        }
        val (pw, level) = estimatePaperWhite(grad)
        assertEquals(o.getDouble("level").toFloat(), level, "level")
        val row = pw.data.copyOfRange(24 * 64, 25 * 64)
        val m = maxRelErr(row, o.getJSONArray("row24").doubles())
        println("estimatePaperWhite_64x48 level=$level 第 24 行最大相对误差 $m")
        assertTrue(m <= 1e-5, "相对误差 $m")
    }

    @Test fun uvCropRect_cases() {
        val arr = r5.getJSONArray("uvCropRect")
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            val im = c.getJSONArray("image").ints()
            val r = uvCropRect(Quad(c.getJSONArray("quad").pts()), im[0], im[1], c.getDouble("margin"))
            assertEquals(c.getJSONArray("rect").ints().toList(), listOf(r.x0, r.y0, r.w, r.h), "case $i")
        }
    }

    @Test fun uvModelInput_r5page() {
        val o = r5.getJSONObject("uvModelInput")
        val page = Fx.loadPng(Fx.file(o.getString("input")))
        val t = uvModelInput(page)
        assertEquals(o.getInt("count"), t.size)
        val n = UVDoc.inputW * UVDoc.inputH
        val sums = o.getJSONArray("channelSums").doubles()
        for (c in 0 until 3) {
            var s = 0f
            for (i in c * n until (c + 1) * n) s += t[i]
            assertTrue(relErr(s.toDouble(), sums[c]) <= 1e-3, "channelSum $c: $s vs ${sums[c]}")
        }
        val sm = o.getJSONArray("samples")
        for (i in 0 until sm.length()) {
            val e = sm.getJSONObject(i)
            assertTrue(relErr(t[e.getInt("index")].toDouble(), e.getDouble("value")) <= 1e-3, "sample ${e.getInt("index")}")
        }
    }

    /** 合成网格（和 FixturesR5.swift 一样）。 */
    private fun synthGrid(): FloatArray {
        val g = FloatArray(2 * UVDoc.gridW * UVDoc.gridH)
        for (j in 0 until UVDoc.gridH) for (i in 0 until UVDoc.gridW) {
            val k = j * UVDoc.gridW + i
            g[k] = (-0.9 + 1.8 * i.toDouble() / 30 + 0.05 * sin(PI * j.toDouble() / 44)).toFloat()
            g[UVDoc.gridW * UVDoc.gridH + k] = (-0.95 + 1.9 * j.toDouble() / 44 + 0.03 * sin(PI * i.toDouble() / 30)).toFloat()
        }
        return g
    }

    @Test fun gridMap_points() {
        val o = r5.getJSONObject("gridMap")
        val rr = o.getJSONArray("rect").ints()
        val rect = IntRect(rr[0], rr[1], rr[2], rr[3])
        val cases = o.getJSONArray("cases")
        var worst = 0.0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val m = GridMap(synthGrid(), rect, c.getInt("quarters"))
            val pts = c.getJSONArray("points")
            for (k in 0 until pts.length()) {
                val e = pts.getJSONObject(k)
                val uv = e.getJSONArray("uv").doubles()
                val p = e.getJSONArray("p").doubles()
                val got = m.point(uv[0], uv[1])
                worst = maxOf(worst, got.dist(Pt(p[0], p[1])))
            }
        }
        println("gridMap 24 点最大差 $worst px（容差 1e-3）")
        assertTrue(worst <= 1e-3, "最大差 $worst")
    }

    @Test fun warpGridMap_means_and_pixels() {
        val o = r5.getJSONObject("warpGridMap")
        val page = Fx.loadPng(Fx.file("r5-page.png"))
        val big = page.map { bilinearResize(it, 600, 840) }
        val rect = IntRect(40, 60, 500, 700)
        val wp = warpPage(big, GridMap(synthGrid(), rect, 0), 120, 170, 1.0)
        val means = o.getJSONArray("means").doubles()
        val got = wp.means()
        for (c in 0 until 3) assertTrue(abs(got[c] - means[c]) <= 0.5, "means $c ${got[c]} vs ${means[c]}")
        val px = o.getJSONArray("pixels")
        for (i in 0 until px.length()) {
            val e = px.getJSONObject(i)
            val xy = e.getJSONArray("xy").ints()
            val rgb = e.getJSONArray("rgb").doubles()
            val p = wp.px(xy[0], xy[1])
            for (c in 0 until 3) assertTrue(abs(p[c] - rgb[c]) <= 0.5, "pixel ${xy.toList()} $c ${p[c]} vs ${rgb[c]}")
        }
    }

    @Test fun shadowGain1D_columns() {
        val o = r5.getJSONObject("shadowGain1D")
        val L = Plane(200, 300, FloatArray(200 * 300) { 240f })
        for (y in 0 until 300) for (x in 0 until 30) L[x, y] = 150f + 90f * x.toFloat() / 30f
        var y = 40
        while (y < 260) { for (x in 60 until 140) L[x, y] = 30f; y += 9 }
        val W = Plane(200, 300, FloatArray(200 * 300) { 240f })
        val gain = shadowGain1D(L, W, 0)
        val arr = o.getJSONArray("gain")
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val x = e.getInt("x")
            assertTrue(relErr(gain[x].toDouble(), e.getDouble("g")) <= 1e-3, "x=$x ${gain[x]} vs ${e.getDouble("g")}")
        }
    }

    @Test fun projectMask_rows() {
        val o = r5.getJSONObject("projectMask")
        val mask = ByteArray(48 * 64)
        for (y in 20 until 40) for (x in 10 until 30) mask[y * 48 + x] = 1
        val qm = QuadMap.of(Quad(o.getJSONArray("quad").pts()))!!
        val src = o.getJSONArray("src").ints()
        val pm = projectMask(qm, 30, 40, mask, 48, 64, src[0], src[1])
        assertEquals(o.getInt("trueCount"), pm.count { it })
        assertEquals(o.getJSONArray("rows").strings(), maskRows(pm, 30, 40))
    }

    @Test fun growToFrame_and_offFrameMask() {
        val gmap = GridMap(synthGrid(), IntRect(0, 0, 600, 800), 0)
        val mm = ByteArray(60 * 80) { 1 }
        for (y in 0 until 80) for (x in 50 until 60) mm[y * 60 + x] = 0
        val ext = growToFrame(gmap, mm, 60, 80, 600, 800)
        val e = r5.getJSONObject("growToFrame").getJSONArray("ext").doubles()
        for (k in 0 until 4) assertTrue(abs(ext[k] - e[k]) <= 1e-6, "ext[$k] ${ext[k]} vs ${e[k]}")
        val off = offFrameMask(SubMap(gmap, -0.1, 1.0, 0.0, 1.0), 20, 10, 600, 800)
        assertEquals(r5.getJSONObject("offFrameMask").getJSONArray("rows").strings(), maskRows(off, 20, 10))
    }

    @Test fun dilateMask_rows() {
        val m = ByteArray(80)
        m[3 * 10 + 4] = 1; m[6 * 10 + 9] = 1
        val out = dilateMask(m, 10, 8, 1)
        val exp = r5.getJSONObject("dilateMask").getJSONArray("rows").strings()
        for (y in 0 until 8) assertEquals(exp[y], (0 until 10).joinToString("") { if (out[y * 10 + it].toInt() == 1) "1" else "0" }, "第 $y 行")
        // 半径 0 原样返回
        assertTrue(dilateMask(m, 10, 8, 0) === m)
    }

    @Test fun batchPageAspect_cases() {
        val arr = r5.getJSONArray("batchPageAspect")
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val r = batchPageAspect(e.getJSONArray("in").doubles().toList())
            val exp = e.getDouble("out")
            if (exp < 0) assertNull(r) else assertEquals(exp, r!!, 1e-12)
        }
    }

    @Test fun fillFingers_maskOnlyCases() {
        // 输入页（proceduralPage）没存成文件：只比只依赖掩膜的三项 filled / coversContent / residualFraction
        val arr = r5.getJSONArray("fillFingers")
        val fd = arrayOf<Double?>(null, null, null, 0.06)
        val skin1 = BooleanArray(400 * 560)
        for (y in 200 until 260) for (x in 0 until 18) skin1[y * 400 + x] = true
        val skin2 = skin1.copyOf()
        for (y in 300 until 360) for (x in 0 until 80) skin2[y * 400 + x] = true
        val inputs = listOf(skin1, skin2)
        for (i in 0 until 2) {
            val e = arr.getJSONObject(i)
            val page = solid(400, 560, 245f, 245f, 245f)
            val log = BooleanArray(400 * 560)
            val r = fillFingers(page, inputs[i], 400, 560, CropFraction.FULL, fd, fillLog = log)
            assertEquals(e.getInt("filled"), r.filled, "case $i filled")
            assertEquals(e.getBoolean("coversContent"), r.coversContent, "case $i coversContent")
            assertTrue(abs(e.getDouble("residualFraction") - r.residualFraction) <= 1e-9, "case $i residual ${r.residualFraction}")
        }
    }

    /**
     * trimFlattened：样例的输入页（CoreGraphics 画的 proceduralPage）没存成文件，这里自己画一页近似：
     * 浅灰底，四边各留约 41 像素白边，再画一圈 3 像素粗的外框，右边 x 576–599 涂深色（和样例同样的 notPage、gutterSide = 1）。
     * 近似页的结果和样例的 insets / reasons / guarded / frameDepth 恰好全部相同（见下）。
     */
    @Test fun trimFlattened_approximatePage() {
        val o = r5.getJSONObject("trimFlattened")
        val page = solid(600, 840, 247f, 247f, 247f)
        val ink = floatArrayOf(20f, 20f, 20f)
        page.rect(41, 41, 559, 44, ink); page.rect(41, 796, 559, 799, ink)
        page.rect(41, 41, 44, 799, ink); page.rect(556, 41, 559, 799, ink)
        page.rect(576, 0, 600, 840, floatArrayOf(60f, 50f, 45f))
        val (aw, ah) = fitLongSide(600, 840, 600)
        val np = BooleanArray(aw * ah)
        for (y in 0 until ah) for (x in (aw * 0.96).toInt() until aw) np[y * aw + x] = true
        val tr = trimFlattened(page, np, o.getInt("gutterSide"))
        val ei = o.getJSONArray("insets").doubles()
        val ef = o.getJSONArray("frameDepth").doubles()
        for (k in 0 until 4) {
            assertTrue(relErr(tr.insets[k], ei[k]) <= 1e-9, "insets[$k] ${tr.insets[k]} vs ${ei[k]}")
            assertTrue(relErr(tr.frameDepth[k] ?: -1.0, ef[k]) <= 1e-9, "frameDepth[$k] ${tr.frameDepth[k]} vs ${ef[k]}")
        }
        assertEquals(o.getJSONArray("reasons").strings(), tr.reasons.toList())
        assertEquals(o.getJSONArray("guarded").bools(), tr.guarded.toList())
    }
}
