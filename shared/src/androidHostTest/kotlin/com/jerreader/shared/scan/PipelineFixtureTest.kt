package com.jerreader.shared.scan

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 整条链（scanPhoto，不带模型、识字用空接口、方向用 orientationOverride）：
 * - fx01–fx04 对 expected.json 的各项、expected-warp.png（enhanceOutput = false）和 expected-output.png；
 * - functions-manual.json 的 7 个场景 × 5 次运行（手动框、自动框）。
 * 样例里没有录好的 UVDoc 网格，所以这里全是“不带模型”的本地展平那一档。
 */
class PipelineFixtureTest {
    private val names = listOf("fx01-stripe-perspective", "fx02-dark-curved", "fx03-wood-shadow", "fx04-white-lowcontrast")

    @Test fun fx_endToEnd() {
        for (n in names) {
            val e = Fx.json("$n/expected.json")
            val src = Fx.loadPng(Fx.file("$n/input.png"))
            val o = ScanOptions().apply { orientationOverride = e.getInt("orientationQuarters"); focal35 = null }
            val res = runSuspend { scanPhoto(src, o) }
            val page = res.pages.first()
            assertEquals(e.getBoolean("flattened"), res.flattened, "$n flattened")
            assertEquals(e.getJSONArray("outputSize").ints().toList(), listOf(page.image.width, page.image.height), "$n outputSize")
            assertEquals(e.getDouble("paperLevel").toFloat(), page.enhance.paperLevel, "$n paperLevel")
            assertEquals(e.getDouble("blackPoint").toFloat(), page.enhance.blackPoint, "$n blackPoint")
            assertEquals(e.getBoolean("isGray"), page.isGray, "$n isGray")
            assertTrue(abs(e.getDouble("colorFraction") - page.enhance.colorFraction) <= 1e-3, "$n colorFraction ${page.enhance.colorFraction}")
            assertTrue(abs(e.getDouble("shadingRange") - page.enhance.shadingRange) <= 1e-3, "$n shadingRange ${page.enhance.shadingRange}")
            val exp = Fx.loadPng(Fx.file("$n/expected-output.png"))
            assertEquals(exp.width, page.image.width, "$n output 宽")
            assertEquals(exp.height, page.image.height, "$n output 高")
            val outDiff = meanAbsDiff(quantized(page.image), exp)

            // 矫正后、增强前（含边带填白、残块、手指填色）
            val o2 = ScanOptions().apply { orientationOverride = e.getInt("orientationQuarters"); focal35 = null; enhanceOutput = false }
            val raw = runSuspend { scanPhoto(src, o2) }.pages.first().image
            val expW = Fx.loadPng(Fx.file("$n/expected-warp.png"))
            assertEquals(expW.width, raw.width, "$n warp 宽")
            assertEquals(expW.height, raw.height, "$n warp 高")
            val warpDiff = meanAbsDiff(quantized(raw), expW)
            var maxWarp = 0f
            val q = quantized(raw)
            for (i in q.r.data.indices) maxWarp = max(maxWarp, max(abs(q.r.data[i] - expW.r.data[i]), max(abs(q.g.data[i] - expW.g.data[i]), abs(q.b.data[i] - expW.b.data[i]))))
            println("$n 整链：output 平均绝对差 %.4f（容差 2），warp 平均绝对差 %.4f（最大 %.0f），flattened=${res.flattened} paperLevel=${page.enhance.paperLevel} 提示=${res.quality.hints}"
                .format(outDiff, warpDiff, maxWarp))
            println("$n 耗时(ms，JVM 冷启动、含 JIT 预热)：" + res.timings.entries.joinToString { "${it.key}=${it.value.toInt()}" })
            assertTrue(outDiff <= 2.0, "$n output 平均绝对差 $outDiff")
            assertTrue(warpDiff <= 2.0, "$n warp 平均绝对差 $warpDiff")
        }
    }

    // ------------------------------------------------------------------ 手动框场景
    private val m = Fx.json("functions-manual.json")

    private fun scene(name: String): JSONObject {
        val arr = m.getJSONArray("scenes")
        for (i in 0 until arr.length()) if (arr.getJSONObject(i).getString("name") == name) return arr.getJSONObject(i)
        error("没有场景 $name")
    }

    private fun lumaMean(p: RGBImage, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        var s = 0.0; var n = 0
        for (y in y0 until y1) for (x in x0 until x1) { s += 0.299 * p.r[x, y] + 0.587 * p.g[x, y] + 0.114 * p.b[x, y]; n += 1 }
        return s / n
    }

    private fun checkScene(name: String) {
        val sc = scene(name)
        val src = Fx.loadPng(Fx.file(sc.getString("image")))
        val runs = sc.getJSONArray("runs")
        for (i in 0 until runs.length()) {
            val r = runs.getJSONObject(i)
            val label = r.getString("label")
            val o = ScanOptions().apply {
                workLong = sc.getInt("workLong"); orientationOverride = r.getInt("orientationQuarters"); focal35 = null
                if (label != "auto") userQuad = Quad(r.getJSONArray("userQuad").pts())
            }
            val res = runSuspend { scanPhoto(src, o) }
            val tag = "$name/$label"
            val page = res.pages.first().image
            assertEquals(r.getInt("pages"), res.pages.size, "$tag pages")
            assertEquals(r.getJSONArray("outputSize").ints().toList(), listOf(page.width, page.height), "$tag outputSize")
            assertEquals(r.getBoolean("deep"), res.deep, "$tag deep")
            assertEquals(r.getBoolean("flattened"), res.flattened, "$tag flattened")
            assertEquals(r.getBoolean("isGray"), res.pages.first().isGray, "$tag isGray")
            val q = r.getJSONObject("quality")
            assertEquals(q.getJSONArray("hints").strings(), res.quality.hints, "$tag hints")
            assertEquals(q.getBoolean("pageCutOff"), res.quality.pageCutOff, "$tag pageCutOff")
            assertEquals(q.getBoolean("fingerOverContent"), res.quality.fingerOverContent, "$tag fingerOverContent")
            assertEquals(q.getBoolean("lowContrastBackground"), res.quality.lowContrastBackground, "$tag lowContrastBackground")
            assertEquals(r.getString("detectionMethod"), res.detection?.method, "$tag detectionMethod")
            assertEquals(r.getInt("fingerInpainted"), res.fingerInpainted, "$tag fingerInpainted")
            assertTrue(abs(r.getDouble("fingerArea") - res.fingerArea) <= 0.01, "$tag fingerArea ${res.fingerArea}")
            assertTrue(abs(r.getDouble("fingerContentArea") - res.fingerContentArea) <= 0.01, "$tag fingerContentArea ${res.fingerContentArea}")
            // 输出页最外 2% 的亮度均值（上右下左）
            val th = max(1, (0.02 * page.height).toInt())
            val tw = max(1, (0.02 * page.width).toInt())
            val edges = doubleArrayOf(
                lumaMean(page, 0, 0, page.width, th), lumaMean(page, page.width - tw, 0, page.width, page.height),
                lumaMean(page, 0, page.height - th, page.width, page.height), lumaMean(page, 0, 0, tw, page.height))
            val ee = r.getJSONArray("edgeMean2pct").doubles()
            var worstEdge = 0.0
            for (k in 0 until 4) worstEdge = max(worstEdge, abs(edges[k] - ee[k]))
            val mm = page.means()
            val em = r.getJSONArray("means").doubles()
            var worstMean = 0.0
            for (k in 0 until 3) worstMean = max(worstMean, abs(mm[k] - em[k]))
            // 样例的 means 是 Swift 里 Float 顺序累加（reduce(0, +)）再除的，累加误差让它比精确均值低约 0.6；
            // Kotlin 用同样的 Float 顺序累加应几乎相等
            fun fsum(d: FloatArray): Double { var t = 0f; for (v in d) t += v; return t.toDouble() / d.size }
            val fm = doubleArrayOf(fsum(page.r.data), fsum(page.g.data), fsum(page.b.data))
            var worstFloorMean = 0.0
            for (k in 0 until 3) worstFloorMean = max(worstFloorMean, abs(fm[k] - em[k]))
            assertTrue(worstFloorMean <= 0.05, "$tag means（Float 累加口径）差 $worstFloorMean")
            assertTrue(worstEdge <= 1.0, "$tag edgeMean2pct 差 $worstEdge：${edges.toList()} vs ${ee.toList()}")
            assertTrue(worstMean <= 1.0, "$tag means 差 $worstMean")
            // 关键点
            val kp = r.getJSONArray("keypoints")
            var worstKp = 0.0
            for (k in 0 until kp.length()) {
                val e = kp.getJSONObject(k)
                val uv = e.getJSONArray("uv").doubles()
                val p = e.getJSONArray("p").doubles()
                worstKp = max(worstKp, res.pageMaps[0].point(uv[0], uv[1]).dist(Pt(p[0], p[1])))
            }
            assertTrue(worstKp <= 1.5, "$tag keypoints 差 $worstKp")
            // fillLog
            val fl = assertNotNull(res.fillLog)
            assertEquals(r.getJSONArray("fillLogSize").ints().toList(), listOf(fl.w, fl.h), "$tag fillLogSize")
            val frac = fl.mask.count { it }.toDouble() / fl.mask.size
            assertTrue(abs(r.getDouble("fillLogFrac") - frac) <= 0.01, "$tag fillLogFrac $frac vs ${r.getDouble("fillLogFrac")}")
            // 输出 60×80 个格子的中心回原图，不在用户框里的比例
            if (label != "auto") {
                val poly = Quad(r.getJSONArray("userQuad").pts()).corners
                var out = 0
                for (y in 0 until 80) for (x in 0 until 60) {
                    if (!pointInPolygon(res.pageMaps[0].point((x + 0.5) / 60, (y + 0.5) / 80), poly)) out += 1
                }
                assertTrue(abs(r.getDouble("outsideSourceFrac") - out / 4800.0) <= 0.01, "$tag outsideSourceFrac ${out / 4800.0}")
            }
            println("$tag OK 输出 ${page.width}x${page.height} 最外 2%% 亮度差 %.3f，均值差 %.3f，关键点差 %.4f px，提示=${res.quality.hints}".format(worstEdge, worstMean, worstKp))
        }
    }

    @Test fun scene_flat() = checkScene("flat")
    @Test fun scene_bowed() = checkScene("bowed")
    @Test fun scene_neighborStrip() = checkScene("neighbor-strip")
    @Test fun scene_lowContrast() = checkScene("low-contrast")
    @Test fun scene_noBackground() = checkScene("no-background")
    @Test fun scene_finger() = checkScene("finger")
    @Test fun scene_cutOff() = checkScene("cut-off")

    /** 两张 *-expected.png：user-shrink-2pct 的输出，逐像素平均绝对差 ≤ 2。 */
    @Test fun manual_expectedPngs() {
        for ((sceneName, file) in listOf("flat" to "manual-flat-shrink2-expected.png", "neighbor-strip" to "manual-neighbor-strip-shrink2-expected.png")) {
            val sc = scene(sceneName)
            val src = Fx.loadPng(Fx.file(sc.getString("image")))
            val runs = sc.getJSONArray("runs")
            var r: JSONObject? = null
            for (i in 0 until runs.length()) if (runs.getJSONObject(i).getString("label") == "user-shrink-2pct") r = runs.getJSONObject(i)
            val rr = assertNotNull(r)
            val o = ScanOptions().apply {
                workLong = sc.getInt("workLong"); orientationOverride = rr.getInt("orientationQuarters"); focal35 = null
                userQuad = Quad(rr.getJSONArray("userQuad").pts())
            }
            val page = runSuspend { scanPhoto(src, o) }.pages.first().image
            val exp = Fx.loadPng(Fx.file(file))
            assertEquals(exp.width, page.width, "$file 宽")
            assertEquals(exp.height, page.height, "$file 高")
            val d = meanAbsDiff(quantized(page), exp)
            println("$file 平均绝对差 %.4f（容差 2）".format(d))
            assertTrue(d <= 2.0, "$file 平均绝对差 $d")
        }
    }
}
