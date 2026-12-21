package com.jerreader.shared.scan

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 第二段里没有 Swift 样例的函数：自写测试（只验证性质，不是和 Swift 对拍）。 */
class SecondPartOwnTests {

    // ------------------------------------------------------------------ 判方向
    private fun obs(kana: Int, dir: Double) = listOf(TextObservation(kana, 0, dir))

    @Test fun decideOrientation_branch1_restackEvidence() {
        // 竖排页（3 列，每列 10 个“字”）：重排有证据 → 只靠重排就定了
        val page = verticalTextPage(1200, 1600, columns = 3, glyphs = 10)
        val rs = restackVerticalText(page)
        assertEquals(3, rs.columns)
        var calls = 0
        val up = runSuspend { decideOrientation(page, 3) { calls += 1; obs(8, 1.0) } }
        assertEquals(0, up.quarters); assertTrue(up.confident); assertEquals(1, calls)
        assertEquals(8.0, up.scores[0]); assertEquals(0.0, up.scores[2])
        val down = runSuspend { decideOrientation(page, 3) { obs(8, -1.0) } }
        assertEquals(2, down.quarters); assertTrue(down.confident)
    }

    @Test fun decideOrientation_branch2_directRead() {
        val blank = solid(300, 400, 240f, 240f, 240f)       // 没有竖列，只有整页直读
        val r1 = runSuspend { decideOrientation(blank, 3) { obs(5, 1.0) } }          // hi = 5 ≥ 3 但 < 6：定了、不 confident
        assertEquals(0, r1.quarters); assertFalse(r1.confident)
        val r2 = runSuspend { decideOrientation(blank, 3) { obs(10, -1.0) } }
        assertEquals(2, r2.quarters); assertTrue(r2.confident)
        // 横页：a = 1
        val wide = solid(400, 300, 240f, 240f, 240f)
        val r3 = runSuspend { decideOrientation(wide, 3) { obs(10, 1.0) } }
        assertEquals(1, r3.quarters)
        val r4 = runSuspend { decideOrientation(wide, 3) { obs(10, -1.0) } }
        assertEquals(3, r4.quarters)
    }

    @Test fun decideOrientation_branch3_sideways_and_fallback() {
        val blank = solid(300, 400, 240f, 240f, 240f)
        // 只有横着的图（宽 > 高）才读得出字：先试的方向没证据，再试 a+1，证据打 0.6 折
        val r = runSuspend { decideOrientation(blank, 3) { p -> if (p.width > p.height) obs(10, 1.0) else emptyList() } }
        assertEquals(1, r.quarters)
        assertEquals(6.0, r.scores[1]!!, 1e-9); assertEquals(0.0, r.scores[3]!!, 1e-9)
        assertTrue(r.confident)
        val r2 = runSuspend { decideOrientation(blank, 3) { p -> if (p.width > p.height) obs(10, -1.0) else emptyList() } }
        assertEquals(3, r2.quarters)
        // 没有任何证据：用 fallback，不 confident
        val r3 = runSuspend { decideOrientation(blank, 2) { emptyList() } }
        assertEquals(2, r3.quarters); assertFalse(r3.confident)
        // 并列取小的：两个方向同分
        val r4 = runSuspend { decideOrientation(blank, 3) { p -> if (p.width > p.height) obs(10, 1.0) + obs(10, -1.0) else emptyList() } }
        assertEquals(1, r4.quarters); assertFalse(r4.confident)
    }

    @Test fun orientationEvidence_weightsAndZeroDir() {
        val blank = solid(100, 100, 240f, 240f, 240f)
        val e = runSuspend {
            orientationEvidence(blank, restack = false, direct = true) {
                listOf(TextObservation(3, 10, 2.0), TextObservation(1, 0, -5.0), TextObservation(100, 100, 0.0))
            }
        }
        assertEquals(3 + 6.0, e.up, 1e-9); assertEquals(1.0, e.down, 1e-9)
    }

    /** 画竖排“字”：每列 glyphs 个 14×14 的黑方块，纵向间隔 24。 */
    private fun verticalTextPage(w: Int, h: Int, columns: Int, glyphs: Int): RGBImage {
        val p = solid(w, h, 240f, 240f, 240f)
        val ink = floatArrayOf(20f, 20f, 20f)
        for (c in 0 until columns) {
            val x0 = 200 + c * 250
            for (g in 0 until glyphs) p.rect(x0, 200 + g * 24, x0 + 14, 200 + g * 24 + 14, ink)
        }
        return p
    }

    @Test fun restack_outputGeometry() {
        val page = verticalTextPage(1200, 1600, 3, 10)
        val r = restackVerticalText(page)
        assertEquals(3, r.columns)
        // 每列 10 格：行宽 10·(48+8)+8 = 568；高 = 3 行·(48+16) + 4 个 48 的间隔
        assertEquals(568, r.image.width)
        assertEquals(3 * 64 + 4 * 48, r.image.height)
        // 白底黑字：既有接近 255 的也有明显的暗点
        assertTrue(r.image.data.max() >= 250f); assertTrue(r.image.data.min() < 80f)
        // 空白页：没有竖列
        val e = restackVerticalText(solid(600, 800, 240f, 240f, 240f))
        assertEquals(0, e.columns); assertEquals(1, e.image.width); assertEquals(1, e.image.height)
        // 横排“字”（一行方块）不是竖列
        val h = solid(1200, 1600, 240f, 240f, 240f)
        for (g in 0 until 10) h.rect(200 + g * 24, 400, 214 + g * 24, 414, floatArrayOf(20f, 20f, 20f))
        assertEquals(0, restackVerticalText(h).columns)
    }

    // ------------------------------------------------------------------ 质量、跨页
    @Test fun assessQuality_blurDarkGlare() {
        val sharp = Plane(200, 200, FloatArray(200 * 200) { if ((it % 200 / 4) % 2 == 0) 240f else 30f })
        val qs = assessQuality(sharp)
        assertFalse(qs.blurry); assertFalse(qs.dark); assertFalse(qs.glare)
        val blurred = gaussianBlur(sharp, 6f)
        assertTrue(assessQuality(blurred).blurry)
        val dark = Plane(200, 200, FloatArray(200 * 200) { if ((it % 200 / 4) % 2 == 0) 80f else 10f })
        assertTrue(assessQuality(dark).dark)
        val glare = Plane(200, 200, FloatArray(200 * 200) { 255f })
        val qg = assessQuality(glare)
        assertTrue(qg.glare); assertTrue(qg.glareFraction > 0.9f)
        assertEquals(listOf("照片有点糊，建议重拍"), assessQuality(blurred).hints.filter { it.contains("糊") })
    }

    @Test fun findSpreadSplit_valleyAndDefault() {
        val w = 400; val h = 200
        val withValley = Plane(w, h, FloatArray(w * h) { val x = it % w; if (x in 216..222) 120f else 240f })
        val s = assertNotNull(findSpreadSplit(withValley))
        assertTrue(abs(s.x - 219) <= 2, "切点 ${s.x}"); assertTrue(s.depth >= 6f)
        val flat = Plane(w, h, FloatArray(w * h) { 240f })
        val f = assertNotNull(findSpreadSplit(flat))
        assertEquals(w / 2, f.x); assertTrue(f.depth < 6f)          // 宽页一定返回非 null：没有谷就在正中
        assertNull(findSpreadSplit(Plane(200, 300)))                 // 竖页
        assertNull(findSpreadSplit(Plane(229, 200)))                 // 229 < 200·1.15
        assertNotNull(findSpreadSplit(Plane(231, 200)))
    }

    // ------------------------------------------------------------------ 展平
    @Test fun focalPixels_formula() {
        assertEquals(26.0 / 43.27 * 5.0, focalPixels(3, 4, null), 1e-12)
        assertEquals(30.0 / 43.27 * 5.0, focalPixels(3, 4, 30.0), 1e-12)
    }

    @Test fun cylinderMap_flatPageIsIdentity() {
        // 直立的平页：母线等长，弧长和照片里量的一样，aspect = 宽/高，映射恒等
        val base = QuadMap.of(Quad(Pt(100.0, 100.0), Pt(500.0, 100.0), Pt(500.0, 700.0), Pt(100.0, 700.0)))!!
        val c = CylinderMap(base, 0, 1000.0, Pt(300.0, 400.0))
        assertEquals(400.0 / 600.0, c.aspect, 1e-9)
        for (u in listOf(0.0, 0.3, 1.0)) assertTrue(c.point(u, 0.5).dist(base.point(u, 0.5)) < 1e-6)
        val c1 = CylinderMap(base, 1, 1000.0, Pt(300.0, 400.0))
        assertEquals(400.0 / 600.0, c1.aspect, 1e-9)
        assertTrue(c1.point(0.5, 0.7).dist(base.point(0.5, 0.7)) < 1e-6)
    }

    @Test fun cylinderMap_tiltedFlatPageStaysIdentity() {
        // 平面倾斜（梯形）满足同一个针孔模型：单应本身已经是真实平面上的均匀参数，等弧长重采样后映射不变
        val base = QuadMap.of(Quad(Pt(100.0, 100.0), Pt(500.0, 200.0), Pt(500.0, 600.0), Pt(100.0, 700.0)))!!
        val c = CylinderMap(base, 0, 800.0, Pt(300.0, 400.0))
        for (u in listOf(0.1, 0.5, 0.9)) assertTrue(c.point(u, 0.5).dist(base.point(u, 0.5)) < 1e-3, "u=$u")
        assertTrue(c.aspect > 0 && c.stretch > 0)
    }

    @Test fun cylinderMap_bowedPageChangesParameterization() {
        // 上下边向外鼓：中间的母线最长，弧长比照片里直接量的长，映射不再是恒等
        val q = Quad(Pt(100.0, 100.0), Pt(500.0, 100.0), Pt(500.0, 700.0), Pt(100.0, 700.0))
        val top = EdgeCurve.quadratic(q.tl, Pt(300.0, 60.0), q.tr)
        val bottom = EdgeCurve.quadratic(q.bl, Pt(300.0, 740.0), q.br)
        val base = CurvedQuadMap.of(q, top, bottom, EdgeCurve.straight(q.tl, q.bl), EdgeCurve.straight(q.tr, q.br))!!
        val c = CylinderMap(base, 0, 800.0, Pt(300.0, 400.0))
        assertTrue(c.stretch > 1.0, "stretch ${c.stretch}")
        assertTrue(c.aspect > 0.2 && c.aspect < 2.0)
        // 两端不动、单调
        assertTrue(c.point(0.0, 0.5).dist(base.point(0.0, 0.5)) < 1e-6); assertTrue(c.point(1.0, 0.5).dist(base.point(1.0, 0.5)) < 1e-6)
        var prev = -1e9
        for (i in 0..20) { val x = c.point(i / 20.0, 0.5).x; assertTrue(x >= prev - 1e-9); prev = x }
    }

    @Test fun rotatedMap_matchesRotate90OfWarp() {
        val img = solid(300, 200, 0f, 0f, 0f)
        for (y in 0 until 200) for (x in 0 until 300) { img.r[x, y] = x.toFloat() * 0.8f; img.g[x, y] = y.toFloat(); img.b[x, y] = ((x + y) % 50).toFloat() }
        val map = QuadMap.of(Quad(Pt(20.0, 10.0), Pt(280.0, 30.0), Pt(270.0, 190.0), Pt(30.0, 180.0)))!!
        val w = 200; val h = 120
        val plain = warpPage(img, map, w, h, 1.0)
        for (q in 1..3) {
            val rot = rotate90(plain, q)
            val viaMap = warpPage(img, RotatedMap(map, q), rot.width, rot.height, 1.0)
            val d = meanAbsDiff(rot, viaMap)
            assertTrue(d < 1.5, "q=$q 平均绝对差 $d")
        }
    }

    // ------------------------------------------------------------------ UVDoc 前后处理
    private fun identityGrid(): FloatArray {
        val g = FloatArray(2 * UVDoc.gridW * UVDoc.gridH)
        for (j in 0 until UVDoc.gridH) for (i in 0 until UVDoc.gridW) {
            g[j * UVDoc.gridW + i] = -1f + 2f * i / 30f
            g[UVDoc.gridW * UVDoc.gridH + j * UVDoc.gridW + i] = -1f + 2f * j / 44f
        }
        return g
    }

    @Test fun gridMap_identityCoversBlockCenterToCenter() {
        val rect = IntRect(10, 20, 300, 400)
        val m = GridMap(identityGrid(), rect, 0)
        val p0 = m.point(0.0, 0.0); val p1 = m.point(1.0, 1.0)
        assertEquals(10.5, p0.x, 1e-4); assertEquals(20.5, p0.y, 1e-4)
        assertEquals(10 + 299.5, p1.x, 1e-4); assertEquals(20 + 399.5, p1.y, 1e-4)
        // 外推：u = -0.1 在 u = 0 的左边
        assertTrue(m.point(-0.1, 0.5).x < p0.x)
        // 个数不对要报错
        var failed = false
        try { GridMap(FloatArray(10), rect, 0) } catch (e: IllegalArgumentException) { failed = true }
        assertTrue(failed)
        // quarters 取模
        assertEquals(1, GridMap(identityGrid(), rect, 5).quarters)
        assertEquals(3, GridMap(identityGrid(), rect, -1).quarters)
    }

    @Test fun uvGridSane_rules() {
        val rect = IntRect(10, 20, 300, 400)
        assertTrue(uvGridSane(GridMap(identityGrid(), rect, 0)))
        val nan = identityGrid(); nan[5] = Float.NaN
        assertFalse(uvGridSane(GridMap(nan, rect, 0)))
        val big = identityGrid(); big[7] = 1.4f
        assertFalse(uvGridSane(GridMap(big, rect, 0)))
        val ok13 = identityGrid(); ok13[0] = -1.3f                   // 恰好 1.3 不算超
        assertTrue(uvGridSane(GridMap(ok13, rect, 0)))
        val tiny = identityGrid(); for (i in tiny.indices) tiny[i] *= 0.4f   // 面积 16% < 25%
        assertFalse(uvGridSane(GridMap(tiny, rect, 0)))
    }

    @Test fun croppedInputMatchesTheThreeImagePathExactly() {
        val src = solid(43, 53, 0f, 153f, 85f)
        for (i in src.r.data.indices) src.r.data[i] = (i % 251).toFloat()
        val mask = ByteArray(99) { if (it % 9 < 4) 1 else 0 }
        for (rect in listOf(IntRect(3, 5, 35, 39), IntRect(34, 44, 16, 16))) {
            for (q in 0..3) {
                val block = rotate90(src.map { crop(it, rect.x0, rect.y0, rect.w, rect.h) }, q)
                val ref = uvMaskBlock(block, rect, q, mask, 9, 11, src.width, src.height, 1)
                assertTrue(uvCroppedInput(src, rect, q, mask, 9, 11, 1).contentEquals(uvModelInput(ref)))
                assertTrue(uvCroppedInput(src, rect, q, ByteArray(0), 0, 0, 1).contentEquals(uvModelInput(block)))
            }
        }
    }

    @Test fun uvMaskBlock_paintsOutsideMask() {
        val block = solid(40, 60, 200f, 200f, 200f)
        val mask = ByteArray(10 * 15)
        for (y in 5 until 10) for (x in 3 until 8) mask[y * 10 + x] = 1
        val out = uvMaskBlock(block, IntRect(0, 0, 40, 60), 0, mask, 10, 15, 40, 60, 0)
        assertEquals(200f, out.r[16, 28])                // 掩膜内（格 (4,7)）不动
        assertEquals(40f, out.r[1, 1]); assertEquals(40f, out.b[39, 59])
        assertEquals(200f, block.r[1, 1], "输入不被改")
    }

    @Test fun fillMaskPaper_fillsMaskOnly() {
        val page = solid(40, 40, 240f, 238f, 230f)
        page.rect(0, 0, 10, 10, floatArrayOf(10f, 10f, 10f))
        val mask = BooleanArray(4 * 4); mask[0] = true            // 掩膜左上格 = 页面 (0..9, 0..9)
        fillMaskPaper(page, mask, 4, 4)
        assertEquals(listOf(240f, 238f, 230f), listOf(page.r[5, 5], page.g[5, 5], page.b[5, 5]))
        assertEquals(240f, page.r[20, 20])
        // 全黑页：没有“空”问题，纸色 = 黑
        val black = solid(10, 10, 0f, 0f, 0f); fillMaskPaper(black, BooleanArray(4) { true }, 2, 2); assertEquals(0f, black.r[3, 3])
    }

    // ------------------------------------------------------------------ 增强
    @Test fun enhance_grayInputUnchangedAndOutputGray() {
        val src = Fx.loadPng(Fx.file("fx01-stripe-perspective/expected-warp.png"))
        val before = src.r.data.copyOf()
        val (out, info) = enhancePage(src)
        assertContentEquals(before, src.r.data)                              // 输入不改
        assertTrue(info.isGray)
        assertContentEquals(out.r.data, out.g.data); assertContentEquals(out.r.data, out.b.data)
        assertEquals(src.width - 2 * roundAway(src.width * 0.006).toInt(), out.width)
    }

    @Test fun enhance_colorPageKeepsHue() {
        val p = solid(300, 400, 240f, 238f, 230f)
        p.rect(30, 30, 270, 370, floatArrayOf(200f, 60f, 60f))            // 大片红色：有色像素远超 15%
        val (out, info) = enhancePage(p)
        assertFalse(info.isGray)
        assertTrue(info.colorFraction > 0.15f)
        val cx = out.width / 2; val cy = out.height / 2
        assertTrue(out.r[cx, cy] > out.g[cx, cy] + 50f, "红色应保留")
        // 纸（边上）被拉成接近白
        assertTrue(out.g[2, 2] > 235f)
    }

    // ------------------------------------------------------------------ 整链
    @Test fun localPageMap_noDetectionInsets2pct_andFlattenSwitch() {
        val src = solid(1000, 800, 200f, 200f, 200f)
        val (m, c) = localPageMap(src, null, 1.0, ScanOptions())
        assertNull(c)
        assertTrue(m.point(0.0, 0.0).dist(Pt(20.0, 16.0)) < 1e-9); assertTrue(m.point(1.0, 1.0).dist(Pt(980.0, 784.0)) < 1e-9)
        // fx02 有柱面展平，flatten = false 时没有
        val fx = Fx.loadPng(Fx.file("fx02-dark-curved/input.png"))
        val det = assertNotNull(detectPage(fx))
        val (m2, c2) = localPageMap(fx, det, 1.0, ScanOptions())
        assertNotNull(c2); assertTrue(m2 === c2)
        val (_, c3) = localPageMap(fx, det, 1.0, ScanOptions().apply { flatten = false })
        assertNull(c3)
    }

    @Test fun estimatePageAspect_and_outputSize() {
        val src = Fx.loadPng(Fx.file("fx04-white-lowcontrast/input.png"))
        val a = assertNotNull(estimatePageAspect(src))
        val e = Fx.json("fx04-white-lowcontrast/expected.json").getJSONArray("outputSize").ints()
        val ex = minOf(e[0], e[1]).toDouble() / maxOf(e[0], e[1])
        assertTrue(abs(a - ex) < 0.02, "长宽比 $a vs 输出尺寸比 $ex")
        assertNull(estimatePageAspect(solid(300, 400, 128f, 128f, 128f)))
        // outputSize：长边 ≤ maxLong 时 sourceScale = 1；超过时缩
        val map = QuadMap.of(Quad(Pt(0.0, 0.0), Pt(4000.0, 0.0), Pt(4000.0, 2000.0), Pt(0.0, 2000.0)))!!
        val (w, h, s) = outputSize(map, null, 3000)
        assertEquals(3000, w); assertEquals(1500, h); assertEquals(4000.0 / 3000.0, s, 1e-12)
        val (w2, _, s2) = outputSize(map, null, 8000)
        assertEquals(4000, w2); assertEquals(1.0, s2, 1e-12)
        assertEquals(16, outputSize(QuadMap.of(Quad(Pt(0.0, 0.0), Pt(5.0, 0.0), Pt(5.0, 5.0), Pt(0.0, 5.0)))!!, null, 3000).first)
    }

    @Test fun bow_straightAndCurved() {
        assertEquals(0.0, bow(EdgeCurve.straight(Pt(0.0, 0.0), Pt(10.0, 0.0))))
        val c = EdgeCurve(listOf(Pt(0.0, 0.0), Pt(5.0, 3.0), Pt(10.0, 0.0)))
        assertEquals(3.0, bow(c), 1e-12)
    }

    /** 合成跨页：横页中间有暗谷。 */
    private fun spreadPhoto(): Pair<RGBImage, Quad> {
        val photo = solid(1400, 1000, 60f, 70f, 65f)
        photo.rect(100, 100, 1300, 900, floatArrayOf(240f, 238f, 230f))
        photo.rect(694, 100, 706, 900, floatArrayOf(150f, 150f, 150f))
        photo.rect(150, 200, 500, 210, floatArrayOf(20f, 20f, 20f)); photo.rect(900, 300, 1250, 310, floatArrayOf(20f, 20f, 20f))
        return Pair(photo, Quad(Pt(100.0, 100.0), Pt(1300.0, 100.0), Pt(1300.0, 900.0), Pt(100.0, 900.0)))
    }

    @Test fun preparedDetectionRetainsTheExactPagesAndIsConsumedOnce() {
        val (photo, _) = spreadPhoto()
        val options = ScanOptions().apply { orientationOverride = 0; workLong = 800 }
        val guess = reviewQuad(photo, options, alternateLong = 800, prepareNext = true)
        val prepared = assertNotNull(guess.prepared)
        val fresh = runSuspend { scanPhoto(photo, options) }
        options.preparedDetection = prepared
        val cached = runSuspend { scanPhoto(photo, options) }
        val d1 = assertNotNull(fresh.detection)
        val d2 = assertNotNull(cached.detection)
        assertTrue(d1.mainMask.contentEquals(d2.mainMask))
        assertTrue(d1.skinMask.contentEquals(d2.skinMask))
        assertEquals(fresh.spreadSplitX, cached.spreadSplitX)
        assertEquals(fresh.pages.size, cached.pages.size)
        for ((a, b) in fresh.pages.zip(cached.pages)) {
            assertTrue(a.image.r.data.contentEquals(b.image.r.data))
            assertTrue(a.image.g.data.contentEquals(b.image.g.data))
            assertTrue(a.image.b.data.contentEquals(b.image.b.data))
        }
        val (ww, wh) = fitLongSide(photo.width, photo.height, options.workLong)
        assertNull(prepared.take(photo, ww, wh))
        val resized = assertNotNull(reviewQuad(photo, options, alternateLong = 800, prepareNext = true).prepared)
        assertNull(resized.take(photo, ww - 1, wh))
    }

    @Test fun scanPhoto_spreadSplitOrder() {
        val (photo, q) = spreadPhoto()
        fun run(rtl: Boolean) = runSuspend {
            scanPhoto(photo, ScanOptions().apply { userQuad = q; orientationOverride = 0; rightToLeft = rtl })
        }
        val a = run(true)
        assertEquals(2, a.pages.size)
        val sx = assertNotNull(a.spreadSplitX)
        assertTrue(abs(sx - 600) <= 20, "切点 $sx（页宽 1200，谷在 600 附近）")
        // 右页在前：pageMaps[0] 的中心在照片右半
        assertTrue(a.pageMaps[0].point(0.5, 0.5).x > 700); assertTrue(a.pageMaps[1].point(0.5, 0.5).x < 700)
        val b = run(false)
        assertTrue(b.pageMaps[0].point(0.5, 0.5).x < 700)
        // 不切
        val c = runSuspend { scanPhoto(photo, ScanOptions().apply { userQuad = q; orientationOverride = 0; splitSpreads = false }) }
        assertEquals(1, c.pages.size); assertNull(c.spreadSplitX)
    }

    /** 假 UVDoc：在输入张量里找亮的页面外接框，输出把页面铺满整个网格。 */
    private fun fakeModel(calls: IntArray) = FlattenModel { t ->
        calls[0] += 1
        assertEquals(3 * UVDoc.inputW * UVDoc.inputH, t.size)
        val w = UVDoc.inputW; val h = UVDoc.inputH
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if (t[y * w + x] > 0.75f) { x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y) }
        val g = FloatArray(2 * UVDoc.gridW * UVDoc.gridH)
        for (j in 0 until UVDoc.gridH) for (i in 0 until UVDoc.gridW) {
            val tx = x0 + (x1 + 1 - x0) * i / 30f; val ty = y0 + (y1 + 1 - y0) * j / 44f
            g[j * UVDoc.gridW + i] = -1f + 2f * (tx - 0.5f) / (w - 1)
            g[UVDoc.gridW * UVDoc.gridH + j * UVDoc.gridW + i] = -1f + 2f * (ty - 0.5f) / (h - 1)
        }
        g
    }

    private fun pagePhoto(): RGBImage {
        val photo = solid(900, 1200, 60f, 70f, 65f)
        photo.rect(150, 100, 750, 1100, floatArrayOf(240f, 238f, 230f))
        photo.rect(200, 150, 700, 600, floatArrayOf(20f, 20f, 20f)); photo.rect(220, 170, 680, 580, floatArrayOf(235f, 235f, 235f))
        photo.rect(200, 650, 700, 1050, floatArrayOf(20f, 20f, 20f)); photo.rect(220, 670, 680, 1030, floatArrayOf(235f, 235f, 235f))
        return photo
    }

    @Test fun scanPhoto_deepPathWithFakeModel() {
        val photo = pagePhoto()
        val calls = intArrayOf(0)
        val o = ScanOptions().apply { orientationOverride = 0 }
        val deep = runSuspend { scanPhoto(photo, o, model = fakeModel(calls)) }
        val local = runSuspend { scanPhoto(photo, o) }
        assertEquals(1, calls[0]); assertTrue(deep.deep); assertFalse(local.deep)
        val d = deep.pages[0].image; val l = local.pages[0].image
        println("深度展平假模型：输出 ${d.width}x${d.height}，本地 ${l.width}x${l.height}")
        assertTrue(abs(d.width - l.width) <= 4 && abs(d.height - l.height) <= 4)
        // 同一页：假模型把页面铺满网格，输出应和本地展平几乎一样（页边在 1–2 像素内）
        if (d.width == l.width && d.height == l.height) {
            val dd = meanAbsDiff(d, l)
            println("深度展平假模型 vs 本地展平 平均绝对差 %.3f".format(dd))
            assertTrue(dd < 8.0, "平均绝对差 $dd")
        }
        val cx = d.width / 2
        assertTrue(d.r[cx, (d.height * 0.3).toInt()] > 200f)               // 画格里的亮底
        assertTrue(d.r[(d.width * 0.10).toInt(), (d.height * 0.3).toInt()] < 60f)   // 黑框
        // 模型返回 null / 个数不对 / NaN：退回本地，不报错
        for (bad in listOf<FloatArray?>(null, FloatArray(5), FloatArray(2790) { Float.NaN })) {
            val r = runSuspend { scanPhoto(photo, o, model = FlattenModel { bad }) }
            assertFalse(r.deep)
            assertEquals(l.width, r.pages[0].image.width)
        }
        // 没有 det（全灰图找不到页面）时不调用模型
        val flatCalls = intArrayOf(0)
        val none = runSuspend { scanPhoto(solid(300, 400, 128f, 128f, 128f), o, model = fakeModel(flatCalls)) }
        assertEquals(0, flatCalls[0]); assertFalse(none.deep)
    }

    @Test fun scanPhoto_pageAspectOptionUsedOnlyForPortraitDeep() {
        val photo = pagePhoto()
        val calls = intArrayOf(0)
        val base = ScanOptions().apply { orientationOverride = 0 }
        val a = runSuspend { scanPhoto(photo, base, model = fakeModel(calls)) }
        val o2 = ScanOptions().apply { orientationOverride = 0; pageAspect = 0.5 }
        val b = runSuspend { scanPhoto(photo, o2, model = fakeModel(calls)) }
        // pageAspect 0.5：长边不变，宽按 0.5
        val long = maxOf(a.pages[0].image.width, a.pages[0].image.height)
        assertTrue(b.pages[0].image.width < a.pages[0].image.width)
        assertTrue(abs(b.pages[0].image.width.toDouble() / b.pages[0].image.height - 0.5) < 0.03, "${b.pages[0].image.width}x${b.pages[0].image.height}")
        assertTrue(long > 900)
        // 不带模型时 pageAspect 不起作用
        val c = runSuspend { scanPhoto(photo, o2) }
        assertEquals(runSuspend { scanPhoto(photo, base) }.pages[0].image.width, c.pages[0].image.width)
    }

    @Test fun scanPhoto_unrecognizedOrientationIsFlaggedAndFallbackUsed() {
        val photo = pagePhoto()
        val r = runSuspend { scanPhoto(photo, ScanOptions(), orientationFallback = 2) }
        assertEquals(2, r.orientation.quarters)
        assertTrue(r.quality.orientationUnsure)
        assertTrue(r.quality.hints.contains("这页没认出字，方向是按同批其它页定的，请确认"))
        val given = runSuspend { scanPhoto(photo, ScanOptions().apply { orientationOverride = 0 }) }
        assertFalse(given.quality.orientationUnsure)
    }

    @Test fun scanPhoto_noPageFoundFallsBackAndHints() {
        val r = runSuspend { scanPhoto(solid(600, 800, 128f, 128f, 128f), ScanOptions().apply { orientationOverride = 0 }) }
        assertNull(r.detection)
        assertTrue(r.quality.lowContrastBackground)
        assertEquals(1, r.pages.size)
        assertFalse(r.quality.pageCutOff)
    }

    @Test fun scanPhoto_enhanceOffReturnsRawPage() {
        val photo = pagePhoto()
        val r = runSuspend { scanPhoto(photo, ScanOptions().apply { orientationOverride = 0; enhanceOutput = false }) }
        assertFalse(r.pages[0].isGray)
        val e = runSuspend { scanPhoto(photo, ScanOptions().apply { orientationOverride = 0 }) }
        assertEquals(r.pages[0].image.width - 2 * roundAway(r.pages[0].image.width * 0.006).toInt(), e.pages[0].image.width)
        assertEquals(r.pageMaps.size, 1)
    }
}
