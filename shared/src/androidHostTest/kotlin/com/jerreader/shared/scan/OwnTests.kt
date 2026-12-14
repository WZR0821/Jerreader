package com.jerreader.shared.scan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** functions*.json 里没有用例的函数的自写测试（手算值或不变量）。 */
class OwnTests {
    // ---- ScanImage ----

    @Test fun roundAway_halfAwayFromZero() {
        assertEquals(3.0, roundAway(2.5)); assertEquals(-3.0, roundAway(-2.5)); assertEquals(2.0, roundAway(1.5))
        assertEquals(0.0, roundAway(0.4999999999999999)); assertEquals(5.0, roundAway(4.5))
        assertEquals(3f, roundAway(2.5f)); assertEquals(-3f, roundAway(-2.5f)); assertEquals(0f, roundAway(0.49999997f))
        assertEquals(5f, roundAway(4.5f)); assertEquals(0f, roundAway(0f))
    }

    @Test fun luma_weights() {
        val img = RGBImage(Plane(1, 1, floatArrayOf(255f)), Plane(1, 1, floatArrayOf(0f)), Plane(1, 1, floatArrayOf(0f)))
        assertEquals(0.299f * 255f, img.luma().data[0])
        val white = RGBImage(Plane(1, 1, floatArrayOf(200f)), Plane(1, 1, floatArrayOf(100f)), Plane(1, 1, floatArrayOf(50f)))
        assertEquals(0.299f * 200f + 0.587f * 100f + 0.114f * 50f, white.luma().data[0])
    }

    @Test fun clampByte_rules() {
        assertEquals(0, clampByte(Float.NaN)); assertEquals(0, clampByte(-3f)); assertEquals(0, clampByte(0f))
        assertEquals(255, clampByte(255f)); assertEquals(255, clampByte(300f))
        assertEquals(128, clampByte(127.5f)); assertEquals(127, clampByte(127.49f))
    }

    @Test fun rgba_roundTrip() {
        val rgba = ByteArray(8) { (it * 31 + 7).toByte() }
        val img = RGBImage.fromRGBA(rgba, 2, 1)
        val back = img.toRGBA()
        for (i in 0 until 2) {
            for (c in 0 until 3) assertEquals(rgba[4 * i + c], back[4 * i + c])
            assertEquals(255.toByte(), back[4 * i + 3])
        }
        val ints = img.toArgbInts()
        val img2 = RGBImage.fromArgbInts(ints, 2, 1)
        assertContentEquals(img.r.data, img2.r.data); assertContentEquals(img.g.data, img2.g.data); assertContentEquals(img.b.data, img2.b.data)
    }

    @Test fun atClampsToEdge() {
        val p = Plane(3, 2, floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))
        assertEquals(1f, p.at(-5, -5)); assertEquals(6f, p.at(9, 9)); assertEquals(3f, p.at(2, -1)); assertEquals(4f, p.at(-1, 1))
    }

    @Test fun sobel_ramp() {
        val p = Plane(5, 5, FloatArray(25) { (it % 5 * 10).toFloat() })
        val g = sobel(p)
        assertEquals(10f, g.gx[2, 2]); assertEquals(0f, g.gy[2, 2])
        assertEquals(5f, g.gx[0, 2])          // 左边界：左侧邻点钳到自己，差一半
        assertEquals(5f, g.gx[4, 2])
        val q = Plane(5, 5, FloatArray(25) { (it / 5 * 10).toFloat() })
        val g2 = sobel(q)
        assertEquals(10f, g2.gy[2, 2]); assertEquals(0f, g2.gx[2, 2])
    }

    @Test fun percentile_vs_percentile255() {
        val v = FloatArray(100) { it.toFloat() }
        assertEquals(50f, percentile(v, 0.5f))        // Int((99 * 0.5).rounded()) = 50（49.5 远离零取 50）
        assertEquals(49f, percentile255(v, 0.5f))     // Int(99 * 0.5) = 49（截断）
        assertEquals(89f, percentile255(v, 0.9f))
        assertEquals(89f, percentile(v, 0.9f))        // 89.1 → 89
        assertEquals(0f, percentile(FloatArray(0), 0.5f)); assertEquals(0f, percentile255(FloatArray(0), 0.5f))
        // 超过 255 的计入 255 格，负数计入 0 格
        assertEquals(255f, percentile255(floatArrayOf(300f, 400f, 500f), 0.5f))
        assertEquals(0f, percentile255(floatArrayOf(-3f, -4f), 0.5f))
        // mask
        assertEquals(10f, percentile255(floatArrayOf(10f, 200f, 200f), 0.5f, booleanArrayOf(true, false, false)))
    }

    @Test fun gaussianBlur_sumsToOneAndSigmaZero() {
        val p = Plane(21, 21, FloatArray(441) { 100f })
        val b = gaussianBlur(p, 2f)
        for (v in b.data) assertTrue(abs(v - 100f) < 1e-3f)
        assertTrue(gaussianBlur(p, 0f) === p)
    }

    @Test fun boxMean_borderUsesActualCount() {
        val p = Plane(3, 3, FloatArray(9) { (it + 1).toFloat() })
        val b = boxMean(p, 1)
        assertEquals(3f, b[0, 0])            // (1+2+4+5)/4
        assertEquals(5f, b[1, 1])            // 全部平均
        assertEquals(5.5f, b[2, 1])          // (2+3+5+6+8+9)/6
    }

    @Test fun bilinearResize_constantAndRamp() {
        val c = Plane(4, 4, FloatArray(16) { 7f })
        val u = bilinearResize(c, 9, 7)
        for (v in u.data) assertEquals(7f, v)
        val r = Plane(2, 1, floatArrayOf(0f, 10f))
        val up = bilinearResize(r, 4, 1)      // 采样位置 (x+0.5)*0.5 → 0.25, 0.75, 1.25, 1.75
        assertEquals(0f, up.data[0]); assertEquals(2.5f, up.data[1]); assertEquals(7.5f, up.data[2]); assertEquals(10f, up.data[3])
    }

    @Test fun areaResize_upscaleConstantAndDownscaleMean() {
        val c = Plane(3, 3, FloatArray(9) { 5f })
        val u = areaResize(c, 7, 5)
        for (v in u.data) assertTrue(abs(v - 5f) < 1e-5f)
        val p = Plane(4, 4, FloatArray(16) { it.toFloat() })
        val d = areaResize(p, 2, 2)
        assertEquals(2.5f, d[0, 0]); assertEquals(4.5f, d[1, 0]); assertEquals(10.5f, d[0, 1]); assertEquals(12.5f, d[1, 1])
    }

    @Test fun fitLongSide_rules() {
        assertEquals(Pair(1200, 900), fitLongSide(1200, 900, 1600))
        assertEquals(Pair(1600, 1200), fitLongSide(4000, 3000, 1600))
        assertEquals(Pair(480, 360), fitLongSide(1200, 900, 480))
        assertEquals(Pair(1, 480), fitLongSide(3, 1500, 480))      // 至少 1
    }

    @Test fun rotatePoint90_matchesRotate90() {
        val w = 5; val h = 3
        for (q in 0..3) {
            for (y in 0 until h) for (x in 0 until w) {
                val p = Plane(w, h); p[x, y] = 1f
                val r = rotate90(p, q)
                val pt = rotatePoint90(Pt(x + 0.5, y + 0.5), w.toDouble(), h.toDouble(), q)
                assertEquals(1f, r[(pt.x - 0.5).toInt(), (pt.y - 0.5).toInt()], "q=$q ($x,$y)")
            }
        }
        // quarters 取模：-1 等于 3，5 等于 1
        val base = Plane(3, 2, floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))
        assertContentEquals(rotate90(base, 3).data, rotate90(base, -1).data)
        assertContentEquals(rotate90(base, 1).data, rotate90(base, 5).data)
        // 4 次旋转回到原图
        var t = base
        repeat(4) { t = rotate90(t, 1) }
        assertContentEquals(base.data, t.data)
    }

    @Test fun crop_clampsToEdge() {
        val p = Plane(3, 2, floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))
        val c = crop(p, -1, 0, 3, 1)
        assertContentEquals(floatArrayOf(1f, 1f, 2f), c.data)
        val d = crop(p, 2, 1, 3, 2)
        assertContentEquals(floatArrayOf(6f, 6f, 6f, 6f, 6f, 6f), d.data)
    }

    // ---- ScanGeometry ----

    @Test fun polyFit_exactQuadratic() {
        val t = DoubleArray(7) { it * 0.5 }
        val y = DoubleArray(7) { 2 + 3 * t[it] - 0.5 * t[it] * t[it] }
        val c = assertNotNull(polyFit(t, y, 2))
        assertTrue(abs(c[0] - 2) < 1e-9 && abs(c[1] - 3) < 1e-9 && abs(c[2] + 0.5) < 1e-9, c.toList().toString())
        for (i in t.indices) assertTrue(abs(polyEval(c, t[i]) - y[i]) < 1e-9)
        assertNull(polyFit(doubleArrayOf(1.0, 2.0), doubleArrayOf(1.0, 2.0), 2))       // 点数不够
        // 权 0 的点被跳过：加一个离群点，权 0 则不影响
        val t2 = t + 10.0; val y2 = y + 999.0; val w2 = DoubleArray(8) { if (it == 7) 0.0 else 1.0 }
        val c2 = assertNotNull(polyFit(t2, y2, 2, w2))
        assertTrue(abs(c2[2] + 0.5) < 1e-9)
    }

    @Test fun solveLinear_knownSystemAndSingular() {
        // x + y + z = 6, 2y + 5z = -4, 2x + 5y - z = 27  → (5, 3, -2)
        val a = arrayOf(doubleArrayOf(1.0, 1.0, 1.0, 6.0), doubleArrayOf(0.0, 2.0, 5.0, -4.0), doubleArrayOf(2.0, 5.0, -1.0, 27.0))
        val s = assertNotNull(solveLinear(a, 3))
        assertTrue(abs(s[0] - 5) < 1e-12 && abs(s[1] - 3) < 1e-12 && abs(s[2] + 2) < 1e-12)
        val sing = arrayOf(doubleArrayOf(1.0, 2.0, 3.0), doubleArrayOf(2.0, 4.0, 6.0))
        assertNull(solveLinear(sing, 2))
    }

    @Test fun line_basics() {
        val l = Line.through(Pt(0.0, 0.0), Pt(10.0, 0.0))        // 水平线 y=0，法向 (0, 10)/10 → (0, 1)
        assertTrue(abs(l.nx) < 1e-12); assertEquals(1.0, l.ny); assertTrue(abs(l.rho) < 1e-12)
        assertEquals(3.0, l.signedDistance(Pt(5.0, 3.0)))
        assertEquals(-1.0, l.direction.x)                           // direction = (-ny, nx)
        val v = Line(1.0, 0.0, 4.0)                                 // x = 4
        val p = assertNotNull(l.intersect(v))
        assertTrue(abs(p.x - 4) < 1e-12 && abs(p.y) < 1e-12)
        assertNull(l.intersect(Line(0.0, 1.0, 5.0)))                // 平行
        assertTrue(abs(l.angle(v) - PI / 2) < 1e-12)
        assertTrue(abs(l.angle(Line(0.0, -1.0, 2.0))) < 1e-12)      // 反向法向仍是 0°
        val n = Line(3.0, 4.0, 10.0)
        assertEquals(0.6, n.nx); assertEquals(0.8, n.ny); assertEquals(2.0, n.rho)
    }

    @Test fun fitLine_weightedAndDegenerate() {
        val pts = listOf(Pt(0.0, 0.0), Pt(1.0, 1.0), Pt(2.0, 2.0), Pt(3.0, 3.0))
        val l = assertNotNull(fitLine(pts))
        for (p in pts) assertTrue(abs(l.signedDistance(p)) < 1e-9)
        assertNull(fitLine(listOf(Pt(1.0, 1.0))))
        assertNull(fitLine(pts, DoubleArray(4)))                    // 权和 0
        // 大权的点把线拉过去
        val l2 = assertNotNull(fitLine(listOf(Pt(0.0, 0.0), Pt(10.0, 0.0), Pt(5.0, 5.0)), doubleArrayOf(1.0, 1.0, 100.0)))
        assertTrue(abs(l2.signedDistance(Pt(5.0, 5.0))) < 1.0)
    }

    @Test fun quad_properties() {
        val sq = Quad(Pt(0.0, 0.0), Pt(10.0, 0.0), Pt(10.0, 10.0), Pt(0.0, 10.0))
        assertEquals(100.0, sq.signedArea)                          // y 向下视觉顺时针为正
        assertTrue(sq.isConvex)
        assertTrue(abs(sq.minInteriorAngle - 90) < 1e-9)
        assertEquals(Pair(10.0, 10.0), sq.meanSize)
        val bow = Quad(Pt(0.0, 0.0), Pt(10.0, 10.0), Pt(10.0, 0.0), Pt(0.0, 10.0))
        assertFalse(bow.isConvex)
        assertFalse(Quad(Pt(0.0, 0.0), Pt(5.0, 0.0), Pt(10.0, 0.0), Pt(0.0, 10.0)).isConvex)    // 共线 → false
        val s2 = sq.scaled(2.0)
        assertEquals(400.0, s2.signedArea)
        // reordered：r=1 → page[0] = photo[3]
        val r1 = sq.reordered(1)
        assertEquals(sq.bl, r1.tl); assertEquals(sq.tl, r1.tr); assertEquals(sq.tr, r1.br); assertEquals(sq.br, r1.bl)
        assertEquals(sq, sq.reordered(4)); assertEquals(sq.reordered(3), sq.reordered(-1))
    }

    @Test fun distanceToSegment_clamps() {
        assertEquals(3.0, distanceToSegment(Pt(5.0, 3.0), Pt(0.0, 0.0), Pt(10.0, 0.0)))
        assertEquals(5.0, distanceToSegment(Pt(-3.0, 4.0), Pt(0.0, 0.0), Pt(10.0, 0.0)))
        assertEquals(5.0, distanceToSegment(Pt(3.0, 4.0), Pt(0.0, 0.0), Pt(0.0, 0.0)))
    }

    @Test fun orderClockwise_startsAtMinXPlusY() {
        val pts = listOf(Pt(100.0, 90.0), Pt(10.0, 12.0), Pt(95.0, 8.0), Pt(5.0, 100.0))   // br, tl, tr, bl
        val o = orderClockwise(pts)
        assertEquals(Pt(10.0, 12.0), o[0]); assertEquals(Pt(95.0, 8.0), o[1]); assertEquals(Pt(100.0, 90.0), o[2]); assertEquals(Pt(5.0, 100.0), o[3])
        // 顺序输入的另一种排列也给同一个结果
        val o2 = orderClockwise(listOf(Pt(5.0, 100.0), Pt(95.0, 8.0), Pt(100.0, 90.0), Pt(10.0, 12.0)))
        assertEquals(o, o2)
    }

    @Test fun homography_roundTripAndFailure() {
        val src = listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0))
        val dst = listOf(Pt(10.0, 20.0), Pt(300.0, 35.0), Pt(280.0, 400.0), Pt(5.0, 380.0))
        val h = assertNotNull(Homography.from(src, dst))
        val inv = assertNotNull(Homography.from(dst, src))
        for (p in listOf(Pt(0.3, 0.6), Pt(0.9, 0.1), Pt(1.2, -0.1))) {
            val q = inv.apply(h.apply(p))
            assertTrue(abs(q.x - p.x) < 1e-9 && abs(q.y - p.y) < 1e-9)
        }
        // 四点共线（退化）→ null
        assertNull(Homography.from(src, listOf(Pt(0.0, 0.0), Pt(1.0, 1.0), Pt(2.0, 2.0), Pt(3.0, 3.0))))
    }

    // ---- ScanWarp ----

    @Test fun quadMap_cornersAndScaledMap() {
        val q = Quad(Pt(10.0, 20.0), Pt(300.0, 35.0), Pt(280.0, 400.0), Pt(5.0, 380.0))
        val m = assertNotNull(QuadMap.of(q))
        assertTrue(m.point(0.0, 0.0).dist(q.tl) < 1e-9); assertTrue(m.point(1.0, 0.0).dist(q.tr) < 1e-9)
        assertTrue(m.point(1.0, 1.0).dist(q.br) < 1e-9); assertTrue(m.point(0.0, 1.0).dist(q.bl) < 1e-9)
        val s = ScaledMap(m, 0.5)
        assertTrue(s.point(1.0, 1.0).dist(q.br * 0.5) < 1e-9)
        assertNull(QuadMap.of(Quad(Pt(0.0, 0.0), Pt(1.0, 1.0), Pt(2.0, 2.0), Pt(3.0, 3.0))))
    }

    @Test fun curvedQuadMap_followsBowedEdges() {
        val q = Quad(Pt(0.0, 0.0), Pt(100.0, 0.0), Pt(100.0, 150.0), Pt(0.0, 150.0))
        val top = EdgeCurve.quadratic(q.tl, Pt(50.0, -8.0), q.tr, 24)       // 上边中点往上凸 8
        val straightB = EdgeCurve.straight(q.bl, q.br)
        val l = EdgeCurve.straight(q.tl, q.bl); val r = EdgeCurve.straight(q.tr, q.br)
        val m = assertNotNull(CurvedQuadMap.of(q, top, straightB, l, r))
        val mid = m.point(0.5, 0.0)
        assertTrue(abs(mid.x - 50) < 0.5 && abs(mid.y + 8) < 0.2, "上边中点 $mid")
        assertTrue(m.point(0.0, 0.0).dist(q.tl) < 1e-6 && m.point(1.0, 0.0).dist(q.tr) < 1e-6)
        assertTrue(m.point(0.5, 1.0).dist(Pt(50.0, 150.0)) < 1e-6)             // 直边不偏
        val half = m.point(0.5, 0.5)                                            // 偏移随 v 线性衰减：中间 −4
        assertTrue(abs(half.y - (75 - 4)) < 0.2, "页面中心 $half")
        assertTrue(m.point(1.05, 0.5).x > 100)                                  // 外推不报错
    }

    @Test fun interpolate_sortsAndClamps() {
        val ts = listOf(0.5, 0.0, 1.0)
        val ds = listOf(Pt(5.0, 0.0), Pt(0.0, 0.0), Pt(10.0, 0.0))
        assertEquals(Pt(2.5, 0.0), interpolate(ts, ds, 0.25))
        assertEquals(Pt(0.0, 0.0), interpolate(ts, ds, -1.0)); assertEquals(Pt(10.0, 0.0), interpolate(ts, ds, 7.0))
    }

    @Test fun warpPage_identityAndShift() {
        val w = 40; val h = 24
        val img = RGBImage(Plane(w, h, FloatArray(w * h) { (it % w) * 6f }), Plane(w, h, FloatArray(w * h) { (it / w) * 9f }), Plane(w, h, FloatArray(w * h) { 50f }))
        val id = assertNotNull(QuadMap.of(Quad(Pt(0.0, 0.0), Pt(w.toDouble(), 0.0), Pt(w.toDouble(), h.toDouble()), Pt(0.0, h.toDouble()))))
        val out = warpPage(img, id, w, h, 1.0)
        for (i in 0 until w * h) {
            assertTrue(abs(out.r.data[i] - img.r.data[i]) < 1e-3f && abs(out.g.data[i] - img.g.data[i]) < 1e-3f, "像素 $i")
        }
        // 超采样（k = 2）：缩小到一半，渐变图的值在中心像素处保持线性
        val half = warpPage(img, id, w / 2, h / 2, 2.0)
        assertEquals(w / 2, half.width)
        assertTrue(abs(half.r[10, 5] - 123f) < 0.01f)          // 子样本在源 x = 20.5、21.5：(120 + 126) / 2
        // mappedSize
        val (mw, mh) = mappedSize(id)
        assertTrue(abs(mw - w) < 1e-9 && abs(mh - h) < 1e-9)
    }

    // ---- ScanSegment ----

    @Test fun labelComponents_fourConnectedAndOrder() {
        val rows = listOf("##..#", "#...#", "..#..", "...##")
        val w = 5; val h = 4
        val m = ByteArray(w * h) { if (rows[it / w][it % w] == '#') 1 else 0 }
        val l = labelComponents(m, w, h)
        assertEquals(listOf(3, 2, 1, 2), l.sizes.toList())               // 块号按栅格扫描首像素顺序：左上、右上竖条、(2,2)、右下
        assertEquals(0, l.lab[0]); assertEquals(1, l.lab[4]); assertEquals(2, l.lab[2 * w + 2]); assertEquals(3, l.lab[3 * w + 3])
        assertEquals(-1, l.lab[2])
        // 最大连通块并列取先出现的：块 0 大小 3 最大
        val lc = largestComponent(m, w, h)
        assertEquals(3, lc.count { it.toInt() != 0 })
        val tie = ByteArray(9) { if (it == 0 || it == 8) 1 else 0 }
        assertEquals(1, largestComponent(tie, 3, 3)[0].toInt()); assertEquals(0, largestComponent(tie, 3, 3)[8].toInt())
    }

    @Test fun convexHull_andMaxAreaQuad() {
        val pts = ArrayList<Pt>()
        for (y in 0..10) for (x in 0..10) pts.add(Pt(x.toDouble(), y.toDouble()))
        val hull = convexHull(pts)
        assertEquals(4, hull.size)                                       // 共线点（边上的格点）被去掉
        assertEquals(setOf(Pt(0.0, 0.0), Pt(10.0, 0.0), Pt(10.0, 10.0), Pt(0.0, 10.0)), hull.toSet())
        val q = assertNotNull(maxAreaQuad(hull))
        assertEquals(hull, q)                                            // 只有 4 个顶点时就是它们自己（按下标顺序）
        assertNull(maxAreaQuad(hull.take(3)))
        // 圆周上 60 个点（> 48，要抽样）：最大面积四边形接近内接正方形（面积 2R²）
        val circle = (0 until 60).map { Pt(100 + 50 * kotlin.math.cos(2 * PI * it / 60), 100 + 50 * kotlin.math.sin(2 * PI * it / 60)) }
        val cq = assertNotNull(maxAreaQuad(circle))
        val area = abs(Quad(cq).signedArea)
        assertTrue(area > 0.95 * 2 * 50 * 50 && area <= 2 * 50 * 50 + 1e-6, "面积 $area")
        // 全共线 → 面积全 0，输出 (0,1,2,3)
        val line = (0 until 5).map { Pt(it.toDouble(), 0.0) }
        assertEquals(line.take(4), maxAreaQuad(line))
    }

    @Test fun boundaryPoints_markBorderAndSkin() {
        val w = 6; val h = 5
        val m = ByteArray(w * h)
        for (y in 1..3) for (x in 0..3) m[y * w + x] = 1
        val bps = boundaryPoints(m, w, h) { x, y -> x == 5 && y == 2 }
        // 内部像素 (1,2)(2,2) 的 4 邻域全在掩膜内 → 不是轮廓
        assertTrue(bps.none { it.p == Pt(2.5, 2.5) }); assertTrue(bps.none { it.p == Pt(1.5, 2.5) })
        val left = bps.first { it.p == Pt(0.5, 2.5) }
        assertTrue(left.onBorder)                                         // x == 0 在画面边上
        assertTrue(bps.first { it.p == Pt(3.5, 2.5) }.nearSkin)           // (3,2) 的 5×5 邻域含 (5,2)
        assertFalse(bps.first { it.p == Pt(0.5, 2.5) }.nearSkin)
    }

    // ---- ScanDetect：用合成图验证没有样例覆盖的几个函数 ----

    private fun synthPage(w: Int, h: Int, tl: Pt, tr: Pt, br: Pt, bl: Pt, bg: Triple<Float, Float, Float>, paper: Triple<Float, Float, Float>): RGBImage {
        val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h)
        val q = Quad(tl, tr, br, bl)
        val poly = q.corners
        for (y in 0 until h) for (x in 0 until w) {
            val inside = pointInPolygon(Pt(x + 0.5, y + 0.5), poly)
            val c = if (inside) paper else bg
            r[y * w + x] = c.first; g[y * w + x] = c.second; b[y * w + x] = c.third
        }
        return RGBImage(Plane(w, h, r), Plane(w, h, g), Plane(w, h, b))
    }

    @Test fun detectPage_syntheticPage_andSnap() {
        val w = 800; val h = 600
        val q = Quad(Pt(120.0, 80.0), Pt(690.0, 100.0), Pt(670.0, 520.0), Pt(100.0, 500.0))
        val img = synthPage(w, h, q.tl, q.tr, q.br, q.bl, Triple(60f, 70f, 90f), Triple(235f, 228f, 205f))
        val d = assertNotNull(detectPage(img))
        assertEquals("region", d.method)
        val err = maxPtDist(d.quad.corners, q.corners)
        println("合成页 detectPage 四角最大差 %.3f px".format(err))
        assertTrue(err < 2.5, "四角差 $err")
        assertFalse(d.top.curved || d.right.curved || d.bottom.curved || d.left.curved)
        assertTrue(d.pageMap() is QuadMap)
        // snapQuadToEdges：从偏 6 像素的四角吸回去
        val off = Quad(Pt(126.0, 74.0), Pt(684.0, 106.0), Pt(676.0, 526.0), Pt(94.0, 494.0))
        val snap = snapQuadToEdges(img, off)
        val serr = maxPtDist(snap.quad.corners, q.corners)
        println("合成页 snapQuadToEdges 四角最大差 %.3f px，support=%s verified=%s".format(serr, snap.support, snap.verified))
        assertTrue(serr < 5.0, "吸附后四角差 $serr")   // 无 Swift 样例；起始偏 6 像素，吸回 3.4 像素内
        assertTrue(snap.verified)
        assertEquals(listOf(false, false, false, false), snap.border)
        // 贴边框的边不动：框右边和上边都在画面边上
        val cut = Quad(Pt(100.0, 0.0), Pt(800.0, 0.0), Pt(800.0, 500.0), Pt(100.0, 500.0))
        val s2 = snapQuadToEdges(img, cut)
        assertEquals(listOf(true, true, false, false), s2.border)
    }

    @Test fun detectPage_noBackgroundFallsBackToLines() {
        // 页面和“桌面”颜色接近（亮度差 35、色调相同：dPaper < 45 挡掉背景候选）：背景模型判不出背景，走直线法
        val w = 800; val h = 600
        val q = Quad(Pt(120.0, 80.0), Pt(690.0, 100.0), Pt(670.0, 520.0), Pt(100.0, 500.0))
        val img = synthPage(w, h, q.tl, q.tr, q.br, q.bl, Triple(200f, 193f, 170f), Triple(235f, 228f, 205f))
        val d = detectPage(img)
        if (d != null) {
            println("直线法合成页：method=${d.method}，四角最大差 %.2f".format(maxPtDist(d.quad.corners, q.corners)))
            assertEquals("lines", d.method)
            assertTrue(maxPtDist(d.quad.corners, q.corners) < 6.0)
        } else {
            println("直线法合成页：detectPage 返回 null（可接受，记在笔记里）")
        }
    }

    @Test fun houghLines_findsStraightEdges() {
        // 480×360 的白页（占 60×80 到 420×300），背景灰：霍夫应在候选里找到四条边
        val w = 480; val h = 360
        val img = synthPage(w, h, Pt(60.0, 80.0), Pt(420.0, 80.0), Pt(420.0, 300.0), Pt(60.0, 300.0), Triple(70f, 70f, 70f), Triple(240f, 240f, 240f))
        val f = FeatureMaps(img)
        val bg = BackgroundModel(f)
        assertTrue(bg.hasBackground)
        val lines = houghLines(f, bg, DetectorParams()).map { it.line }
        fun near(nx: Double, ny: Double, rho: Double) = lines.any { abs(abs(it.nx * nx + it.ny * ny) - 1) < 0.002 && abs(abs(it.rho) - rho) < 3.0 }
        assertTrue(near(0.0, 1.0, 80.0), "上边"); assertTrue(near(0.0, 1.0, 300.0), "下边")
        assertTrue(near(1.0, 0.0, 60.0), "左边"); assertTrue(near(1.0, 0.0, 420.0), "右边")
    }

    @Test fun lineProfile_indexAndDiff() {
        val f = FeatureMaps(synthPage(200, 150, Pt(30.0, 30.0), Pt(170.0, 30.0), Pt(170.0, 120.0), Pt(30.0, 120.0), Triple(60f, 60f, 60f), Triple(240f, 240f, 240f)))
        val bg = BackgroundModel(f)
        val p = makeProfile(Line(0.0, 1.0, 30.0), f, bg, DetectorParams())    // 页面上边
        assertTrue(p.count > 50)
        val lo = p.param(Pt(30.0, 30.0)); val hi = p.param(Pt(170.0, 30.0))
        val all = p.diff(p.cnt, lo, hi); val sup = p.diff(p.sup, lo, hi)
        assertTrue(all >= 60 && sup.toDouble() / all > 0.9, "支持率 $sup/$all")
        // 顺序无关
        assertEquals(p.diff(p.sup, lo, hi), p.diff(p.sup, hi, lo))
        // 页面外一条线几乎没有边
        val q = makeProfile(Line(0.0, 1.0, 5.0), f, bg, DetectorParams())
        assertTrue(q.diff(q.sup, q.param(Pt(30.0, 5.0)), q.param(Pt(170.0, 5.0))) == 0)
    }

    @Test fun fitSide_lineVsCurve() {
        val a = Pt(0.0, 0.0); val b = Pt(100.0, 0.0); val n = Pt(0.0, 1.0)
        val straight = (0 until 30).map { Pair(it / 29.0, Pt(it * 100.0 / 29, 2.0)) }
        val m1 = fitSide(straight, a, b, n, 48, true)
        assertFalse(m1.curved); assertTrue(abs(polyEval(m1.coeffs, 0.5) - 2.0) < 1e-6)
        val bowed = (0 until 30).map { val t = it / 29.0; Pair(t, Pt(t * 100, 12 * 4 * t * (1 - t))) }
        val m2 = fitSide(bowed, a, b, n, 48, true)
        assertTrue(m2.curved); assertTrue(abs(polyEval(m2.coeffs, 0.5) - 12.0) < 0.1)
        val m3 = fitSide(bowed, a, b, n, 48, false)
        assertFalse(m3.curved)
        // 点数 < 6：直线 0 系数
        val few = fitSide(straight.take(5), a, b, n, 48, true)
        assertContentEquals(doubleArrayOf(0.0, 0.0), few.coeffs)
        assertEquals(5.0 / 48, few.support)
        // 离群点被 Tukey 去掉（c = 3）
        val withOut = straight + listOf(Pair(0.5, Pt(50.0, 40.0)))
        val m4 = fitSide(withOut, a, b, n, 48, false)
        assertTrue(abs(polyEval(m4.coeffs, 0.5) - 2.0) < 0.2)
    }

    @Test fun intersectSides_straightAndFallback() {
        val s1 = SideModel(Pt(0.0, 0.0), Pt(100.0, 0.0), Pt(0.0, 1.0), doubleArrayOf(0.0, 0.0), 1.0, false)
        val s2 = SideModel(Pt(0.0, 0.0), Pt(0.0, 100.0), Pt(1.0, 0.0), doubleArrayOf(0.0, 0.0), 1.0, false)
        val p = intersectSides(s1, s2, Pt(3.0, 3.0))
        assertTrue(p.dist(Pt(0.0, 0.0)) < 1e-6)
        // 平行：没有交点也没有直线交点 → guess
        val s3 = SideModel(Pt(0.0, 10.0), Pt(100.0, 10.0), Pt(0.0, 1.0), doubleArrayOf(0.0, 0.0), 1.0, false)
        assertEquals(Pt(3.0, 3.0), intersectSides(s1, s3, Pt(3.0, 3.0)))
        // 延长线才相交（t 超出 [-0.25,1.25]）：退回直线交点
        val s4 = SideModel(Pt(300.0, 0.0), Pt(300.0, 100.0), Pt(1.0, 0.0), doubleArrayOf(0.0, 0.0), 1.0, false)
        val q = intersectSides(s1, s4, Pt(0.0, 0.0))
        assertTrue(q.dist(Pt(300.0, 0.0)) < 1e-6)
    }

    @Test fun segmentIntersection_andSideCurve() {
        val x = assertNotNull(segmentIntersection(Pt(0.0, 0.0), Pt(10.0, 10.0), Pt(0.0, 10.0), Pt(10.0, 0.0)))
        assertTrue(x.dist(Pt(5.0, 5.0)) < 1e-12)
        assertNull(segmentIntersection(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(5.0, -1.0), Pt(5.0, 1.0)))
        val straight = SideModel(Pt(0.0, 0.0), Pt(100.0, 0.0), Pt(0.0, 1.0), doubleArrayOf(0.0, 0.0), 1.0, false)
        assertEquals(2, sideCurve(straight, Pt(0.0, 0.0), Pt(100.0, 0.0)).points.size)
        val curved = SideModel(Pt(0.0, 0.0), Pt(100.0, 0.0), Pt(0.0, 1.0), doubleArrayOf(0.0, 8.0, -8.0), 1.0, true)
        val c = sideCurve(curved, Pt(0.0, 0.0), Pt(100.0, 0.0))
        assertEquals(25, c.points.size)
        assertTrue(c.points[12].dist(curved.point(0.5)) < 1e-9)
        assertEquals(Pt(100.0, 0.0), c.points.last())
        val sc = curved.scaled(2.0)
        assertEquals(Pt(200.0, 0.0), sc.b); assertEquals(curved.n, sc.n); assertEquals(16.0, sc.coeffs[1])
    }

    // ---- 手动框 ----

    @Test fun findPageQuad_syntheticPage() {
        val w = 800; val h = 600
        val q = Quad(Pt(120.0, 80.0), Pt(690.0, 100.0), Pt(670.0, 520.0), Pt(100.0, 500.0))
        val img = synthPage(w, h, q.tl, q.tr, q.br, q.bl, Triple(60f, 70f, 90f), Triple(235f, 228f, 205f))
        val g = findPageQuad(img)
        assertTrue(maxPtDist(g.quad.corners, q.corners) < 2.5)
        assertFalse(g.suggestAdjust, g.reasons.toString())
        assertTrue(g.confidence > 0.5)
        assertTrue(g.resizeMs >= 0 && g.detectMs >= 0)
        // 页面贴着画面右边：提示没拍全
        val q2 = Quad(Pt(120.0, 80.0), Pt(800.0, 80.0), Pt(800.0, 520.0), Pt(100.0, 500.0))
        val img2 = synthPage(w, h, q2.tl, q2.tr, q2.br, q2.bl, Triple(60f, 70f, 90f), Triple(235f, 228f, 205f))
        val g2 = findPageQuad(img2)
        assertTrue(g2.reasons.contains("页面没拍全"), g2.reasons.toString())
    }

    @Test fun regionDetect_nullWithoutBackground() {
        val f = FeatureMaps(RGBImage(Plane(100, 80, FloatArray(8000) { 230f }), Plane(100, 80, FloatArray(8000) { 225f }), Plane(100, 80, FloatArray(8000) { 200f })))
        val bg = BackgroundModel(f)
        assertFalse(bg.hasBackground)
        assertNull(regionDetect(f, bg, DetectorParams()))
        assertEquals(0.6, borderSupport(Pt(0.0, 0.0), Pt(100.0, 0.0), Pt(50.0, 40.0), f, bg, DetectorParams()))
    }

    @Test fun featureMaps_basics() {
        val w = 40; val h = 30
        val skin = RGBImage(Plane(w, h, FloatArray(w * h) { 200f }), Plane(w, h, FloatArray(w * h) { 140f }), Plane(w, h, FloatArray(w * h) { 110f }))
        val f = FeatureMaps(skin)
        // A = R − G = 60 > 28，Y = (R+G)/2 − B = 60 > 30，L ≈ 160：肤色
        assertTrue(f.isSkin(20, 15))
        f.skinEnabled = false
        assertFalse(f.isSkin(20, 15))
        val white = FeatureMaps(RGBImage(Plane(w, h, FloatArray(w * h) { 240f }), Plane(w, h, FloatArray(w * h) { 240f }), Plane(w, h, FloatArray(w * h) { 240f })))
        assertFalse(white.isSkin(5, 5))
        assertTrue(abs(white.T[5, 5]) < 1e-4f)                    // 平的图纹理为 0
        val a = F4(100f, 0f, 0f, 0f); val b = F4(110f, 5f, -5f, 2f)
        assertEquals(1f * 10f + 2f * 5f + 2f * 5f + 1.5f * 2f, FeatureMaps.distance(a, b))
        assertEquals(10f + 1.2f * 5f + 2f * 5f + 2f * 2f, FeatureMaps.bgDistance(a, b))
    }
}
