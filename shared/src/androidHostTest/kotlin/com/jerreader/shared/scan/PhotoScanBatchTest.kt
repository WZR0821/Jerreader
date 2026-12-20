package com.jerreader.shared.scan

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 2.10.0 R5：PhotoScanBatch.kt 的纯逻辑（排序、方向回填、提示文字、坐标换算、云端框核对、跨页切开后的初始框）。 */
class PhotoScanBatchTest {
    @Test fun printedEdgesRespectOrientationBindingAndMeshIntegrity() {
        val cols = UVDoc.gridW
        val rows = UVDoc.gridH
        val mesh = FloatArray(2 * cols * rows)
        for (i in 0 until cols * rows) {
            mesh[i] = (i % cols).toFloat() / (cols - 1) * 1.4f - 0.7f
            mesh[i + cols * rows] = (i / cols).toFloat() / (rows - 1) * 1.4f - 0.7f
        }
        for (q in 0..3) {
            val (w, h) = if (q % 2 == 0) 400 to 600 else 600 to 400
            val rect = IntRect(0, 0, w, h)
            val grid = GridMap(mesh.copyOf(), rect, q)
            fun image(tone: Float): RGBImage {
                val p = Plane(w, h, FloatArray(w * h) { tone })
                return RGBImage(p, p, p)
            }
            val gutter = (5 - q) % 4
            val paper = image(220f)
            val recovered = retainingPaper(grid, paper, gutter)
            // The outer crop is allowed to continue only over paper.
            // A strip of dark background just beyond the old margin must
            // keep the previous extent, not widen into the table.
            assertTrue(recovered.grid[0] < -0.97f)
            if (q == 0) {
                val shortMargin = image(220f)
                for (y in 0 until h) for (x in 0 until 13) shortMargin.g[x, y] = 25f
                val limited = retainingPaper(grid, shortMargin, gutter)
                assertTrue(limited.grid[0] in -0.94f..-0.92f)
            }
            assertEquals(mesh[cols - 1], recovered.grid[cols - 1])
            assertTrue(recovered.grid[cols * rows] < -0.80f && recovered.grid.last() > 0.80f)
            assertEquals(mesh[0], retainingPaper(grid, paper, -1).grid[0])
            assertTrue(retainingPaper(grid, image(50f), gutter).grid.contentEquals(mesh))
            val folded = mesh.copyOf().apply { this[cols + 1] = 0.2f }
            val bad = GridMap(folded, rect, q)
            assertTrue(retainingPaper(bad, paper, gutter).grid.contentEquals(folded))
            assertTrue(grid.grid.contentEquals(mesh))
            if (q == 0) {
                val strokes = image(220f)
                for (y in 105 until 180 step 8) for (dy in 0..3) for (x in 338..340) strokes.g[x, y + dy] = 10f
                val safe = retainingPaper(grid, strokes, gutter)
                assertTrue(safe.grid[cols - 1] in 0.73f..0.75f)
            }
        }
    }

    private fun guess(suggest: Boolean = false, reasons: List<String> = emptyList()) = PageQuadGuess(
        Quad(Pt(10.0, 10.0), Pt(90.0, 10.0), Pt(90.0, 190.0), Pt(10.0, 190.0)), 1.0, suggest, reasons, 0.0, 0.0
    )

    private fun photo(id: String, time: Long?, pick: Int, g: PageQuadGuess = guess(), aspect: Double? = 0.7) =
        PhotoScanPhoto(id, "/tmp/$id", time, pick, null, 100, 200, g, aspect)

    @Test fun exifTime_parsesAndOrders() {
        assertEquals(1796911387000L, PhotoScanRules.parseExifTime("2026:12:10 14:03:07"))
        assertEquals(951782400000L, PhotoScanRules.parseExifTime("2000:02:29 00:00:00"))
        assertEquals(1796911387070L, PhotoScanRules.parseExifTime("2026:12:10 14:03:07", "07"))
        assertEquals(1796911387500L, PhotoScanRules.parseExifTime("2026:12:10 14:03:07", "5"))
        assertNull(PhotoScanRules.parseExifTime(null))
        assertNull(PhotoScanRules.parseExifTime("garbage"))
        assertNull(PhotoScanRules.parseExifTime("2026:13:10 14:03:07"))
        assertNull(PhotoScanRules.parseExifTime("    :  :     :  :  "))
    }

    @Test fun sortOrder_timeOnlyWhenEveryPhotoHasOne() {
        // 全有拍摄时间：按时间，同时间按选取顺序
        val timed = listOf(photo("a", 300, 0), photo("b", 100, 1), photo("d", 100, 3), photo("f", 200, 5))
        assertEquals(listOf("b", "d", "f", "a"), PhotoScanRules.sortedPhotoIds(timed))
        // 有一张没有：整批按选取顺序（和 iOS 一样，不把没时间的排到后面）
        val mixed = listOf(photo("a", 300, 0), photo("b", 100, 1), photo("c", null, 2), photo("d", 100, 3), photo("e", null, 4), photo("f", 200, 5))
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), PhotoScanRules.sortedPhotoIds(mixed))
        assertEquals(emptyList(), PhotoScanRules.sortedPhotoIds(emptyList()))
        // 整批排好以后再加一张没有时间的：已排好的也改回选取顺序
        val first = listOf(photo("x", 200, 0), photo("y", 100, 1))
        assertEquals(listOf("y", "x"), PhotoScanRules.sortedPhotoIds(first))
        assertEquals(listOf("x", "y", "z"), PhotoScanRules.sortedPhotoIds(first + photo("z", null, 2)))
    }

    @Test fun batchOrder_followsTheSameRule() {
        val batch = PhotoScanBatch()
        batch.addPhoto(photo("b", 100, batch.takePickIndex()))
        batch.addPhoto(photo("a", 300, batch.takePickIndex()))
        assertEquals(listOf("b", "a"), batch.photos.map { it.id })
        batch.addPhoto(photo("c", null, batch.takePickIndex()))
        assertEquals(listOf("b", "a", "c"), batch.photos.map { it.id })
    }

    @Test fun progress_countsUpAndNeverGoesBack() {
        val total = 31
        val seen = ArrayList<PhotoScanProgress>()
        for (i in 0..total) seen.add(PhotoScanProgress.analyzing(i, total))
        // 找边阶段只显示已检查的照片数，不能提前计入完成数。
        assertTrue(seen.all { it.processed == 0 && it.analyzing && it.running })
        assertEquals("正在查找页面边框 31/31", seen.last().text)
        assertEquals("正在查找页面边框 3/31", seen[3].text)
        val first = PhotoScanProgress.scanning(0, total)
        assertEquals("正在处理第 1 张，共 31 张", first.text)
        assertEquals(0, first.processed)
        assertEquals(0.5f, first.fraction, 1e-6f)
        assertEquals("已处理 1/31", PhotoScanProgress.scanning(1, total).text)
        assertEquals("已处理 31/31", PhotoScanProgress.scanning(total, total).text)
        // 打不开 2 张：逐张处理从 2 数起，到 31 为止
        for (n in 2..total) seen.add(PhotoScanProgress.scanning(n, total))
        assertTrue(seen.zipWithNext().all { (a, b) -> b.processed >= a.processed && b.fraction >= a.fraction - 1e-6f })
        assertEquals("已处理 2/31", PhotoScanProgress.scanning(2, total).text)
        val checking = PhotoScanProgress.scanning(total, total).copy(check = PhotoScanProgress.Check.ORIENTATION)
        assertTrue(checking.running)
        assertEquals("正在复核照片方向…", checking.text)
        assertEquals("正在核对边框建议…", checking.copy(check = PhotoScanProgress.Check.SUGGESTIONS).text)
        assertNull(PhotoScanProgress.finished(total).check)
        assertEquals(0.5f, PhotoScanProgress.analyzing(total, total).fraction, 1e-6f)
        assertEquals(1f, PhotoScanProgress.scanning(total, total).fraction, 1e-6f)
        assertEquals(0f, PhotoScanProgress.analyzing(0, 0).fraction, 0f)
        val done = PhotoScanProgress.finished(total)
        assertFalse(done.running)
        assertEquals(1f, done.fraction, 0f)
    }

    @Test fun majority_andBackfillTargets() {
        fun v(q: Int, c: Boolean, s: Double) = PhotoScanOrientationVote(q, c, s)
        assertNull(PhotoScanRules.majorityOrientation(listOf(v(1, false, 0.0))))
        assertEquals(2, PhotoScanRules.majorityOrientation(listOf(v(2, true, 9.0), v(1, true, 9.0), v(2, true, 5.0))))
        // 并列取小号
        assertEquals(1, PhotoScanRules.majorityOrientation(listOf(v(2, true, 9.0), v(1, true, 9.0))))
        val votes = mapOf(
            "a" to v(0, true, 9.0), "b" to v(0, false, 0.0), "c" to v(1, false, 2.9), "d" to v(1, false, 3.0), "e" to v(0, false, 0.0),
        )
        val maj = PhotoScanRules.majorityOrientation(votes.values)
        assertEquals(0, maj)
        // b、e 已经是多数方向不用重跑；c 分 < 3 重跑；d 有弱证据（≥3）保留自己的判断
        assertEquals(listOf("c"), PhotoScanRules.backfillTargets(listOf("a", "b", "c", "d", "e"), votes, maj))
        assertEquals(emptyList(), PhotoScanRules.backfillTargets(listOf("c"), votes, null))
        // 只在候选里挑（旧批次的照片不重跑）
        assertEquals(emptyList(), PhotoScanRules.backfillTargets(listOf("a", "d"), votes, maj))
    }

    @Test fun batchAspect_needsThree() {
        val two = listOf(photo("a", 1, 0, aspect = 0.7), photo("b", 2, 1, aspect = 0.72))
        assertNull(PhotoScanRules.batchAspect(two))
        val four = two + listOf(photo("c", 3, 2, aspect = 0.71), photo("d", 4, 3, aspect = null))
        assertEquals(0.71, PhotoScanRules.batchAspect(four)!!, 1e-12)
    }

    @Test fun hints_orderDedupAndUserAdjusted() {
        val q = QualityReport().apply { pageCutOff = true; blurry = true; lowContrastBackground = true }
        val g = guess(true, listOf("背景和纸颜色接近", "页面没拍全", "手指压画面", "四角置信度低"))
        val h = PhotoScanRules.buildHints(q, g, doubtful = true, userAdjusted = false)
        // 质量提示在前（核心顺序），重复的原因不再加；方向存疑和没重复的原因接在后面
        assertEquals(q.hints + listOf(PhotoScanRules.HINT_DOUBTFUL, "手指挡住了部分画面，建议重拍", "四角不太确定，请确认边框"), h)
        // 用户调过框：框和方向相关的提示、原因都不留，糊还在
        assertEquals(listOf("照片有点糊，建议重拍"), PhotoScanRules.buildHints(q, g, doubtful = true, userAdjusted = true))
        // 核心已经给了方向存疑的提示就不重复
        val u = QualityReport().apply { orientationUnsure = true }
        assertEquals(1, PhotoScanRules.buildHints(u, guess(), doubtful = true, userAdjusted = false).size)
        assertEquals(emptyList(), PhotoScanRules.buildHints(QualityReport(), guess(), false, false))
    }

    @Test fun frameCaption_andDisplayHint() {
        val p = photo("a", 1, 0, guess(true, listOf("背景和纸颜色接近")))
        val page = PhotoScanRules.processingPlaceholder(p).copy(isProcessing = false, needsAttention = true, hints = listOf("x"))
        assertEquals("背景和纸颜色接近，请确认边框", PhotoScanRules.frameCaption(p, page))
        assertEquals(PhotoScanRules.CAPTION_DEFAULT, PhotoScanRules.frameCaption(p, page.copy(userQuad = p.autoGuess.quad)))
        val ok = photo("b", 1, 1)
        assertEquals(PhotoScanRules.CAPTION_DEFAULT, PhotoScanRules.frameCaption(ok, PhotoScanRules.processingPlaceholder(ok).copy(isProcessing = false)))
        assertEquals("x", page.displayHint)
        assertEquals("已自动矫正", page.copy(hints = emptyList(), needsAttention = false).displayHint)
        assertEquals(PhotoScanRules.pageId("b", 0), PhotoScanRules.processingPlaceholder(ok).id)
    }

    @Test fun uprightTransform_roundTripAndCorners() {
        val photo = Pt(30.0, 10.0)
        for (q in 0..3) for (scale in listOf(1.0, 0.5)) {
            val t = UprightTransform(100, 60, q, scale)
            assertEquals(if (q % 2 == 0) 100 else 60, t.uprightW)
            val d = t.toDisplay(photo)
            val back = t.fromDisplay(d)
            assertTrue(back.dist(photo) < 1e-9, "q=$q scale=$scale: $back")
            assertTrue(d.x in 0.0..t.displayWidth && d.y in 0.0..t.displayHeight)
        }
        // 照片左上角摆正后：转 1 次在右上，转 2 次在右下，转 3 次在左下
        assertEquals(Pt(60.0, 0.0), UprightTransform(100, 60, 1).toDisplay(Pt(0.0, 0.0)))
        assertEquals(Pt(100.0, 60.0), UprightTransform(100, 60, 2).toDisplay(Pt(0.0, 0.0)))
        assertEquals(Pt(0.0, 100.0), UprightTransform(100, 60, 3).toDisplay(Pt(0.0, 0.0)))
        // 框的换算：四角重新按显示方位排，往返不变，显示里是顺时针（有向面积为正）
        val box = Quad(Pt(10.0, 5.0), Pt(80.0, 8.0), Pt(85.0, 50.0), Pt(12.0, 52.0))
        for (q in 0..3) {
            val t = UprightTransform(100, 60, q, 0.5)
            val d = t.toDisplay(box)
            assertTrue(d.signedArea > 0, "q=$q")
            val back = t.fromDisplay(d)
            for (i in 0 until 4) assertTrue(back.corners[i].dist(box.corners[i]) < 1e-9, "q=$q 角 $i")
            // 显示里的左上角就是照片里转到左上的那个角：photo[i] = upright[(i+q)%4]
            assertTrue(d.corners[(0 + q) % 4].dist(t.toDisplay(box.tl)) < 1e-9)
        }
    }

    @Test fun aiQuad_checks() {
        val t0 = UprightTransform(100, 200, 0)
        val good = listOf(Pt(0.1, 0.1), Pt(0.9, 0.1), Pt(0.9, 0.9), Pt(0.1, 0.9))
        val q0 = assertNotNull(PhotoScanRules.validatedAiQuad(good, t0))
        assertEquals(Pt(10.0, 20.0), q0.tl); assertEquals(Pt(90.0, 180.0), q0.br)
        // 转 1 次：摆正图宽 200 高 100；换回照片坐标后和 toDisplay 互逆
        val t1 = UprightTransform(100, 200, 1)
        val q1 = assertNotNull(PhotoScanRules.validatedAiQuad(good, t1))
        val disp = t1.toDisplay(q1)
        assertEquals(0.1 * 200, disp.tl.x, 1e-9); assertEquals(0.1 * 100, disp.tl.y, 1e-9)
        assertEquals(0.9 * 200, disp.br.x, 1e-9); assertEquals(0.9 * 100, disp.br.y, 1e-9)
        // 不合格
        assertNull(PhotoScanRules.validatedAiQuad(good.take(3), t0))
        assertNull(PhotoScanRules.validatedAiQuad(listOf(Pt(0.4, 0.4), Pt(0.6, 0.4), Pt(0.6, 0.6), Pt(0.4, 0.6)), t0)) // 面积 4%
        assertNull(PhotoScanRules.validatedAiQuad(listOf(Pt(-0.05, 0.1), Pt(0.9, 0.1), Pt(0.9, 0.9), Pt(0.1, 0.9)), t0)) // 出图 5%
        // 这一层和 iOS 一样先排成顺时针再核对（逆时针或乱序的点，云端那一层已经丢掉了）：逆时针的合格框照样认，且从左上起
        val reversed = assertNotNull(PhotoScanRules.validatedAiQuad(good.reversed(), t0))
        assertEquals(q0, reversed)
        assertNotNull(PhotoScanRules.validatedAiQuad(listOf(Pt(0.1, 0.1), Pt(0.9, 0.9), Pt(0.9, 0.1), Pt(0.1, 0.9)), t0)) // 乱序的矩形排好就是矩形
        // 凹的（一个角落在另外三个围成的三角形里）不认
        assertNull(PhotoScanRules.validatedAiQuad(listOf(Pt(0.0, 0.0), Pt(0.9, 0.0), Pt(0.9, 0.9), Pt(0.8, 0.1)), t0))
        assertNull(PhotoScanRules.validatedAiQuad(listOf(Pt(Double.NaN, 0.1), good[1], good[2], good[3]), t0))
        // 出图不到 2% 的钳进图内
        val edge = assertNotNull(PhotoScanRules.validatedAiQuad(listOf(Pt(-0.01, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.01), Pt(0.0, 1.0)), t0))
        assertEquals(0.0, edge.tl.x, 1e-9); assertEquals(200.0, edge.br.y, 1e-9)
    }

    @Test fun frameAcceptable() {
        assertTrue(PhotoScanRules.frameIsAcceptable(Quad(Pt(0.0, 0.0), Pt(50.0, 0.0), Pt(50.0, 50.0), Pt(0.0, 50.0)), 100, 100))
        assertFalse(PhotoScanRules.frameIsAcceptable(Quad(Pt(0.0, 0.0), Pt(20.0, 0.0), Pt(20.0, 20.0), Pt(0.0, 20.0)), 100, 100)) // 4%
        assertFalse(PhotoScanRules.frameIsAcceptable(Quad(Pt(0.0, 0.0), Pt(50.0, 50.0), Pt(50.0, 0.0), Pt(0.0, 50.0)), 100, 100))
    }

    @Test fun kanaKanjiCount() {
        assertEquals(Pair(10, 3), PhotoScanRules.countKanaKanji("日本語はひらがなではない abc ー")) // 假名 9 个＋长音 1 个，汉字 3 个
        assertEquals(Pair(0, 0), PhotoScanRules.countKanaKanji("abc 123"))
    }

    @Test fun batch_state_flow() {
        val b = PhotoScanBatch()
        val p1 = photo("p1", 200, b.takePickIndex()); val p2 = photo("p2", 100, b.takePickIndex())
        b.addPhoto(p1); b.addPhoto(p2)
        b.setPhotoPages("p1", listOf(PhotoScanRules.processingPlaceholder(p1)))
        b.setPhotoPages("p2", listOf(PhotoScanRules.processingPlaceholder(p2).copy(id = "p2-0"), PhotoScanRules.processingPlaceholder(p2).copy(id = "p2-1", indexInPhoto = 1, needsAttention = true)))
        assertEquals(listOf("p2-0", "p2-1", "p1-0"), b.orderedPages().map { it.id })
        assertEquals(listOf("p2", "p1"), b.photos.map { it.id })
        assertEquals(1, b.attentionCount)
        assertNull(b.updatePage("nope") { it })
        assertEquals(true, b.updatePage("p1-0") { it.copy(needsAttention = true) }?.needsAttention)
        // 删一页：照片还有别的页就留着；最后一页删了照片也删
        assertNull(b.removePage("p2-0")!!.photo)
        assertEquals("p2", b.removePage("p2-1")!!.photo!!.id)
        assertNull(b.photo("p2"))
        assertNull(b.removePage("p2-1"))
        assertEquals(listOf("p1-0"), b.orderedPages().map { it.id })
        // 继续加的照片选取序号接着排
        assertEquals(2, b.takePickIndex())
        // 投票随照片删除
        b.recordVote("p1", PhotoScanOrientationVote(2, true, 9.0))
        assertEquals(2, b.majorityOrientation())
        b.removePage("p1-0")
        assertNull(b.majorityOrientation())
        assertTrue(b.isEmpty)
    }

    // 合成跨页：横页中间有暗谷（同 SecondPartOwnTests）。
    private fun spreadPhoto(): Pair<RGBImage, Quad> {
        val photo = solid(1400, 1000, 60f, 70f, 65f)
        photo.rect(100, 100, 1300, 900, floatArrayOf(240f, 238f, 230f))
        photo.rect(694, 100, 706, 900, floatArrayOf(150f, 150f, 150f))
        photo.rect(150, 200, 500, 210, floatArrayOf(20f, 20f, 20f)); photo.rect(900, 300, 1250, 310, floatArrayOf(20f, 20f, 20f))
        return Pair(photo, Quad(Pt(100.0, 100.0), Pt(1300.0, 100.0), Pt(1300.0, 900.0), Pt(100.0, 900.0)))
    }

    private fun centre(q: Quad): Pt = Pt(q.corners.sumOf { it.x } / 4, q.corners.sumOf { it.y } / 4)

    @Test fun pagesFromResult_splitPagesGetOwnFramesInPhotoCoordinates() {
        val (photoImg, box) = spreadPhoto()
        val g = PageQuadGuess(box, 1.0, false, emptyList(), 0.0, 0.0)
        val ph = PhotoScanPhoto("s", "/tmp/s", 5L, 0, null, photoImg.width, photoImg.height, g, 0.7)
        // 照片没转：右页在前
        val r0 = runSuspend { scanPhoto(photoImg, ScanOptions().apply { userQuad = box; orientationOverride = 0; rightToLeft = true }) }
        val pages0 = PhotoScanRules.pagesFromResult(ph, r0, listOf("/o/s-0.png", "/o/s-1.png"), rerunDoubtful = false)
        assertEquals(2, pages0.size)
        assertEquals(listOf("s-0", "s-1"), pages0.map { it.id })
        assertTrue(centre(pages0[0].autoQuad).x > 700 && centre(pages0[1].autoQuad).x < 700)
        assertEquals(0, pages0[0].orientation); assertEquals(0, pages0[0].uprightQuarters)
        assertEquals("/o/s-0.png", pages0[0].outputPath); assertFalse(pages0[0].isProcessing)
        // 照片顺时针转过一次（摆正要再转 3 次）：每页的框要落在转过的照片坐标里
        val rotated = rotate90(photoImg, 1)
        val rbox = Quad(box.corners.map { rotatePoint90(it, photoImg.width.toDouble(), photoImg.height.toDouble(), 1) }).reordered(1)
        val phR = PhotoScanPhoto("r", "/tmp/r", 5L, 0, null, rotated.width, rotated.height, PageQuadGuess(rbox, 1.0, false, emptyList(), 0.0, 0.0), 0.7)
        val rr = runSuspend { scanPhoto(rotated, ScanOptions().apply { userQuad = rbox; orientationOverride = 3; rightToLeft = true }) }
        val pagesR = PhotoScanRules.pagesFromResult(phR, rr, listOf("a", "b"), rerunDoubtful = true)
        assertEquals(2, pagesR.size)
        assertTrue(pagesR.all { it.orientationDoubtful && it.needsAttention && PhotoScanRules.HINT_DOUBTFUL in it.hints })
        for (i in 0 until 2) {
            val want = rotatePoint90(centre(pages0[i].autoQuad), photoImg.width.toDouble(), photoImg.height.toDouble(), 1)
            val got = centre(pagesR[i].autoQuad)
            assertTrue(got.dist(want) < 25.0, "页 $i：$got 对 $want")
            // 照片方位：左上角在最左上
            val c = pagesR[i].autoQuad
            assertTrue(c.tl.x + c.tl.y < c.br.x + c.br.y && c.tl.x < c.tr.x && c.tl.y < c.bl.y)
        }
    }

    @Test fun pageAfterRescan_dropsFramingHints() {
        val (photoImg, box) = spreadPhoto()
        val g = PageQuadGuess(box, 1.0, true, listOf("手指压画面"), 0.0, 0.0)
        val ph = PhotoScanPhoto("s", "/tmp/s", 5L, 0, null, photoImg.width, photoImg.height, g, 0.7)
        val r = runSuspend { scanPhoto(photoImg, ScanOptions().apply { userQuad = box; orientationOverride = 0; splitSpreads = false }) }
        val first = PhotoScanRules.pagesFromResult(ph, r, listOf("o"), rerunDoubtful = false).single()
        assertTrue(first.needsAttention && first.hints.contains("手指挡住了部分画面，建议重拍"))
        val after = PhotoScanRules.pageAfterRescan(first.copy(rotationSteps = 2, isProcessing = true), box, 3, r, "n")
        assertEquals(3, after.orientation); assertEquals(0, after.rotationSteps); assertEquals(3, after.uprightQuarters)
        assertEquals(box, after.userQuad); assertEquals("n", after.outputPath); assertFalse(after.isProcessing)
        assertFalse(after.orientationDoubtful)
        assertFalse(after.hints.contains("手指挡住了部分画面，建议重拍"))
        assertEquals(first.autoQuad, after.autoQuad)
    }

    @Test fun pagesFromResult_fixtureSinglePage() {
        val img = Fx.loadPng(Fx.file("fx03-wood-shadow/input.png"))
        val g = findPageQuad(img)
        val res = runSuspend { scanPhoto(img, ScanOptions().apply { orientationOverride = 0 }) }
        val ph = PhotoScanPhoto("f", "/tmp/f", null, 0, null, img.width, img.height, g, estimatePageAspect(img))
        val pages = PhotoScanRules.pagesFromResult(ph, res, res.pages.indices.map { "o$it" }, rerunDoubtful = false)
        assertEquals(res.pages.size, pages.size)
        if (pages.size == 1) assertEquals(g.quad, pages[0].autoQuad)
        assertEquals(res.pages[0].image.width, pages[0].outputWidth)
        assertEquals(res.deep, pages[0].deep)
        assertEquals(g.suggestAdjust || res.quality.hints.isNotEmpty(), pages[0].needsAttention)
        assertTrue(pages[0].outputSize == Pair(pages[0].outputWidth, pages[0].outputHeight))
        // 没找到页面的整张框
        assertTrue(abs(g.quad.signedArea) > 0)
    }
}
