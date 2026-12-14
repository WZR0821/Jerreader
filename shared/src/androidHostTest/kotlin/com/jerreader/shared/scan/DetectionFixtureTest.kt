package com.jerreader.shared.scan

import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** fx01–fx04：分出页面的各项中间量（KOTLIN-PORT 5.1、5.2 第 2、3 步），以及 warpPage + 页面映射对 expected-warp.png。 */
class DetectionFixtureTest {
    private val names = listOf("fx01-stripe-perspective", "fx02-dark-curved", "fx03-wood-shadow", "fx04-white-lowcontrast")

    private class Case(val name: String, val e: JSONObject, val src: RGBImage, val det: PageDetection)

    private fun load(name: String): Case {
        val e = Fx.json("$name/expected.json")
        val src = Fx.loadPng(Fx.file("$name/input.png"))
        // 四个样例 workSize == inputSize，工作图就是原图
        val ws = e.getJSONArray("workSize").ints()
        assertEquals(ws[0], fitLongSide(src.width, src.height, 1600).first)
        assertEquals(ws[1], fitLongSide(src.width, src.height, 1600).second)
        val det = assertNotNull(detectPage(src), "$name 没找到页面")
        return Case(name, e, src, det)
    }

    @Test fun inputAndWorkSize() {
        for (n in names) {
            val e = Fx.json("$n/expected.json")
            val src = Fx.loadPng(Fx.file("$n/input.png"))
            assertEquals(e.getJSONArray("inputSize").ints().toList(), listOf(src.width, src.height), n)
            val (ww, wh) = fitLongSide(src.width, src.height, 1600)
            assertEquals(e.getJSONArray("workSize").ints().toList(), listOf(ww, wh), n)
        }
    }

    @Test fun detection_fields() {
        for (n in names) {
            val c = load(n)
            val e = c.e
            val d = c.det
            val a = e.getJSONArray("analysisSize").ints()
            assertEquals(a.toList(), listOf(d.analysisSize.first, d.analysisSize.second), "$n analysisSize")
            assertEquals(e.getString("method"), d.method, "$n method")
            assertEquals(e.getInt("gutterSide"), d.gutterSide, "$n gutterSide")
            val curved = listOf(d.top.curved, d.right.curved, d.bottom.curved, d.left.curved)
            assertEquals(e.getJSONArray("sidesCurved").bools(), curved, "$n sidesCurved")

            // hasBackground / skinBackground：照 Swift 生成样例的做法，对分析图重建背景模型
            val small = c.src.map { areaResize(it, a[0], a[1]) }
            val bgm = BackgroundModel(FeatureMaps(small))
            assertEquals(e.getBoolean("hasBackground"), bgm.hasBackground, "$n hasBackground")
            assertEquals(e.getBoolean("skinBackground"), bgm.skinBackground, "$n skinBackground")

            val coarseErr = maxPtDist(d.coarse.corners, e.getJSONArray("coarseCorners").pts())
            val cornerErr = maxPtDist(d.quad.corners, e.getJSONArray("corners").pts())
            val truthErr = maxPtDist(d.quad.corners, e.getJSONArray("truthCorners").pts())
            println("$n coarseCorners 最大差 %.4f px，corners 最大差 %.4f px（容差 2），对真值 %.2f px".format(coarseErr, cornerErr, truthErr))
            assertTrue(cornerErr <= 2.0, "$n corners 差 $cornerErr")
            assertTrue(coarseErr <= 0.5, "$n coarseCorners 差 $coarseErr")
        }
    }

    /**
     * 只验 warpPage + QuadMap/CurvedQuadMap（不含柱面展平，所以跳过 fx02）：
     * 工作图 = 原图（s = 1），outputSize 按 mappedSize、maxLong 3000，转正，再和 expected-warp.png 比。
     * expected-warp 是整条链的输出（含边带填白、残块填色，属第二段），所以四边附近允许有差，只比中心；全幅差只打印。
     */
    @Test fun warp_against_expectedWarp() {
        for (n in names) {
            if (n.startsWith("fx02")) continue
            val c = load(n)
            val map = assertNotNull(c.det.pageMap(), "$n pageMap")
            val (w, h) = mappedSize(map)
            val s = min(1.0, 3000.0 / max(w, h))
            val ow = max(16, roundAway(w * s).toInt())
            val oh = max(16, roundAway(h * s).toInt())
            val q = c.e.getInt("orientationQuarters")
            val page = rotate90(quantized(warpPage(c.src, map, ow, oh, 1 / s)), q)
            val exp = Fx.loadPng(Fx.file("$n/expected-warp.png"))
            assertEquals(exp.width, page.width, "$n warp 宽")
            assertEquals(exp.height, page.height, "$n warp 高")
            val full = meanAbsDiff(page, exp)
            val mx = (page.width * 0.2).toInt()
            val my = (page.height * 0.2).toInt()
            val inner = meanAbsDiff(page, exp, mx, my, page.width - mx, page.height - my)
            println("$n warp 尺寸 ${page.width}x${page.height}，全幅平均绝对差 %.4f，中心（各边内缩 20%%）%.4f".format(full, inner))
            assertTrue(inner <= 2.0, "$n 中心平均绝对差 $inner")
        }
    }
}
