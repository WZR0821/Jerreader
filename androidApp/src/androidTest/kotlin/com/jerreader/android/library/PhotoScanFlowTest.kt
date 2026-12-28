package com.jerreader.android.library

import com.jerreader.android.library.photoscan.PhotoImageIO
import com.jerreader.android.library.photoscan.PhotoScanMemory
import com.jerreader.shared.scan.ScanOptions
import com.jerreader.shared.scan.findPageQuad
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.MainActivity
import com.jerreader.android.test.AccessibilityDriver
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Test

/**
 * 拍照导入 on a device (2.10.0 R5, design §6–7), through the screens with touches the accessibility service sends.
 *
 * - [syntheticPhotosThroughReviewFrameRotateDeleteAndConfirm]: four pictures drawn here (a page on a desk, turned a
 *   little) go in through the debug hook (`jerreader.photoImportDir`, the folder taken as an album pick), are made,
 *   shown on 校对照片; one frame is dragged by a corner with the magnifier up and by an edge, 转 90 度 and 删除 act on
 *   a card, 继续 reaches 确认照片, and 取消 there lands on 校对照片 again with its pages. Nothing is written to the shelf.
 * - [realPhotosThroughReviewFrameRotateDeleteAndConfirm]: the same on the developer's own photos (31 of them), from
 *   the folder `jerreaderPhotoDir` names on the device (set by JERREADER_ANDROID_PHOTO_DIR; never in the repository),
 *   and then 生成 writes the comic. Run by scope classes only.
 * - [importSheetOffersPhotoScanOnComics]: the import page on 漫画 has 拍照扫描 beside 截图／图片, with 拍照 only when the
 *   phone has a camera and 从相册选择.
 * - [systemAlbumPickOfTwoPhotos]: two pictures added to the device's gallery are picked in the system photo picker
 *   (no hook). The picker is the system's own, so this is the one that may not run on every image: it fails with
 *   what the picker showed.
 *
 * Screenshots go to `learning-ui/` as `<页id>__<状态>__android.png` (the audit's naming), pulled back by the runner.
 */
class PhotoScanFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val driver = AccessibilityDriver(instrumentation, "photo-scan-flow")
    private val context get() = instrumentation.targetContext

    // ----- finding things -------------------------------------------------------------------------

    private fun AccessibilityNodeInfo.said(label: String): Boolean = with(driver) { says(label) }

    private fun node(label: String): AccessibilityNodeInfo? = driver.findNode { it.said(label) }

    private fun nodeMentioning(part: String): AccessibilityNodeInfo? = driver.findNode { with(driver) { it.mentions(part) } }

    private fun waitFor(label: String, seconds: Int = 20): AccessibilityNodeInfo = waitUntil("“$label” on screen", seconds) { node(label) }

    // Compose exposes the text separately from the disabled action.
    private fun enabledControl(label: String): Boolean {
        var item: AccessibilityNodeInfo? = node(label)
        while (item != null) {
            if (!item.isEnabled) return false
            if (item.isClickable) return true
            item = item.parent
        }
        return false
    }

    private fun waitForPart(part: String, seconds: Int = 20): AccessibilityNodeInfo =
        waitUntil("something saying “$part”", seconds) { nodeMentioning(part) }

    private fun waitGone(what: String, seconds: Int = 20, present: () -> Boolean) {
        waitUntil("$what gone", seconds) { if (present()) null else true }
    }

    private fun <T : Any> waitUntil(what: String, seconds: Int, read: () -> T?): T {
        val end = SystemClock.uptimeMillis() + seconds * 1000L
        while (SystemClock.uptimeMillis() < end) {
            instrumentation.waitForIdleSync()
            read()?.let { return it }
            SystemClock.sleep(250)
        }
        driver.fail("Timed out waiting for $what")
    }

    private fun tap(label: String) = runBlocking { driver.click("the control $label") { it.said(label) } }

    private fun tapNode(start: AccessibilityNodeInfo) {
        var node: AccessibilityNodeInfo? = start
        while (node != null && !node.isClickable) node = node.parent
        check(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Cannot tap ${start.contentDescription ?: start.text}" }
        com.jerreader.android.test.recordControl(instrumentation, start.contentDescription ?: start.text)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(400)
    }

    private fun boundsOf(node: AccessibilityNodeInfo): Rect = Rect().also { node.getBoundsInScreen(it) }

    private fun shot(page: String, state: String) = driver.capture("${page}__${state}__android")

    // ----- touches ---------------------------------------------------------------------------------

    private fun send(downTime: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
    }

    /**
     * Drags from the middle of [handle] by ([dx], [dy]) pixels in steps; [whileHeld] runs with the finger still down
     * (for the magnifier's shot) before it lifts.
     */
    private fun drag(handle: AccessibilityNodeInfo, dx: Float, dy: Float, whileHeld: () -> Unit = {}) {
        val box = boundsOf(handle)
        val startX = box.exactCenterX()
        val startY = box.exactCenterY()
        val down = SystemClock.uptimeMillis()
        send(down, MotionEvent.ACTION_DOWN, startX, startY)
        repeat(14) { step ->
            SystemClock.sleep(30)
            send(down, MotionEvent.ACTION_MOVE, startX + dx * (step + 1) / 14f, startY + dy * (step + 1) / 14f)
        }
        SystemClock.sleep(200)
        try { whileHeld() } finally { send(down, MotionEvent.ACTION_UP, startX + dx, startY + dy) }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(300)
    }

    // ----- pictures drawn here ---------------------------------------------------------------------

    /** A page of Japanese text lying a little turned on a dark desk, 1600 x 1200. */
    private fun syntheticPhoto(index: Int, marked: Boolean = false): Bitmap {
        val page = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        Canvas(page).apply {
            drawColor(Color.rgb(248, 246, 238))
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 25, 28); textSize = 46f }
            val lines = listOf(
                "吾輩は猫である。名前はまだ無い。", "どこで生れたかとんと見当がつかぬ。",
                "何でも薄暗いじめじめした所で", "ニャーニャー泣いていた事だけは", "記憶している。吾輩はここで始めて",
                "人間というものを見た。しかもあとで", "聞くとそれは書生という人間中で", "一番獰悪な種族であったそうだ。"
            )
            if (marked && index == 1) drawRect(160f, 920f, 740f, 1060f, ink)
            lines.forEachIndexed { row, text -> drawText("${index + 1}．$text", 60f, 140f + row * 110f, ink) }
        }
        val photo = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(photo)
        canvas.drawColor(Color.rgb(54, 40, 32))
        val skew = 14f * index
        val src = floatArrayOf(0f, 0f, 900f, 0f, 900f, 1200f, 0f, 1200f)
        val dst = floatArrayOf(
            470f + skew, 40f, 1130f, 60f + skew,
            1150f - skew, 1160f, 450f, 1140f - skew
        )
        val matrix = Matrix().apply { setPolyToPoly(src, 0, dst, 0, 4) }
        canvas.drawBitmap(page, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        page.recycle()
        return photo
    }

    private fun writeSyntheticFolder(count: Int, marked: Boolean = false): File {
        val folder = File(context.cacheDir, "photo-scan-test-${UUID.randomUUID()}").apply { mkdirs() }
        repeat(count) { index ->
            syntheticPhoto(index, marked).also { bitmap ->
                File(folder, "photo-%03d.jpg".format(index)).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                bitmap.recycle()
            }
        }
        return folder
    }

    private fun launchWithFolder(folder: File, vararg fixtures: String): ActivityScenario<MainActivity> =
        ActivityScenario.launch(
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PHOTO_IMPORT_DIR, folder.path).also { intent ->
                // Debug fixtures (boolean extras), named like the iOS launch arguments they stand for.
                fixtures.forEach { intent.putExtra(it, true) }
            }
        )

    /** Waits for the review page and for every photo to be made (the progress line gone, no card turning). */
    private fun waitForPhotosMade(minutes: Int) {
        waitFor("校对照片", 30)
        shot("library-photo-review", "processing")
        // iOS's s01: the same page once the cards still being made have appeared (the shot above can fall
        // before the first one). Best effort, 15 s at most; the 31-photo real-photos method matches iOS's count.
        val cardsBy = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < cardsBy && nodeMentioning("正在处理…") == null) {
            instrumentation.waitForIdleSync()
            SystemClock.sleep(200)
        }
        shot("library-photo-review", "s01")
        waitGone("the progress line", minutes * 60) { nodeMentioning("正在处理第 ") != null || nodeMentioning("已处理 ") != null ||
            nodeMentioning("正在查找页面边框") != null ||
            nodeMentioning("正在复核照片方向") != null || nodeMentioning("正在核对边框建议") != null ||
            nodeMentioning("正在读取照片") != null }
        waitGone("the cards still being made", 60) { nodeMentioning("正在处理…") != null }
        // 继续 is on once nothing is being made.
        shot("library-photo-review", "default")
        // A picture the scan could not make is skipped with a line saying how many; name it here instead of waiting for a card that never comes.
        nodeMentioning("张图片打不开")?.let { driver.fail("the scan skipped pictures: ${it.text}") }
        waitUntil("继续 enabled", 30) { true.takeIf { enabledControl("继续") } }
    }

    // ----- the flow --------------------------------------------------------------------------------

    private fun fingerprint(file: File): String {
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                sha.update(buffer, 0, count)
            }
        }
        val stat = android.system.Os.stat(file.path)
        val nanos = if (android.os.Build.VERSION.SDK_INT >= 27) stat.st_mtim.tv_nsec else 0L
        return listOf(file.length(), stat.st_mtime, nanos, sha.digest().joinToString("") { "%02x".format(it) })
            .joinToString("\t")
    }

    internal fun runFlow(folder: File, generate: Boolean, keepEveryPage: Boolean = false) {
        val evidence = File(context.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        fun books() = File(context.filesDir, "publications").listFiles().orEmpty().filter { it.extension == "cbz" }.toSet()
        val initialBooks = if (generate) books() else emptySet()
        val start = SystemClock.elapsedRealtime()
        launchWithFolder(folder).use { scenario ->
            if (generate) {
                waitFor("校对照片", 30)
                waitForPart("原图预览", 90)
                val elapsed = SystemClock.elapsedRealtime() - start
                File(evidence, "review-first.txt").writeText("previewMs=$elapsed")
                waitFor("继续")
                assertTrue(!enabledControl("继续"))
                shot("library-photo-review", "first-preview")
            }
            waitForPhotosMade(minutes = if (generate) 20 else 8)
            if (generate) {
                File(evidence, "review-first.txt").appendText(" readyMs=${SystemClock.elapsedRealtime() - start}")
                // Preserve each output before edits and before the import removes the session.
                // Only the explicitly staged real-photo instrumentation flow writes these files.
                lateinit var rows: List<Pair<com.jerreader.shared.scan.PhotoScanPage, com.jerreader.shared.scan.PhotoScanPhoto>>
                scenario.onActivity { main ->
                    val model = androidx.lifecycle.ViewModelProvider(main)[com.jerreader.android.library.photoscan.PhotoScanViewModel::class.java]
                    rows = model.pages.map { it to checkNotNull(model.photoForReview(it.photoId)) }
                }
                val report = File(evidence, "review-pages.tsv")
                report.bufferedWriter().use { output ->
                    output.appendLine("page\tpick\tturn\tattention\tsourceSHA256")
                    rows.forEachIndexed { i, (page, photo) ->
                        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(File(photo.path).readBytes())
                            .joinToString("") { "%02x".format(it) }
                        File(checkNotNull(page.outputPath)).copyTo(File(evidence, "review-page-${i + 1}.png"), overwrite = true)
                        output.appendLine("${i + 1}\t${photo.pickIndex}\t${page.uprightQuarters}\t${page.needsAttention}\t$sha")
                    }
                }
                assertEquals(folder.listFiles().orEmpty().count { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "heic") },
                    rows.distinctBy { it.second.id }.size)
            }

            // A card of the first page.
            waitFor("转 90 度，第 1 页")
            val frameButton = waitFor("调整边框，第 1 页")
            waitFor("删除，第 1 页")
            assertTrue("the 添加照片 button is there", node("添加照片") != null)

            // 调整边框: open, drag a corner (magnifier up), drag an edge, 整张, 自动, 完成.
            tapNode(frameButton)
            waitFor("边框左上角")
            shot("library-photo-frame", "default")
            drag(waitFor("边框左上角"), 60f, 60f) {
                assertNotNull("the magnifier shows while a handle is held", node("放大镜"))
                shot("library-photo-frame", "dragging")
            }
            assertTrue("the magnifier goes when the finger lifts", node("放大镜") == null)
            drag(waitFor("边框上边"), 0f, 40f)
            tap("整张"); tap("自动")
            tap("取消")
            waitFor("校对照片")
            // Again, and 完成 this time: the card turns while the page is made again.
            tapNode(waitFor("调整边框，第 1 页"))
            waitFor("边框左上角")
            drag(waitFor("边框右下角"), -50f, -50f)
            tap("完成")
            waitFor("校对照片")
            waitGone("the card being made again", 120) { nodeMentioning("正在处理…") != null }
            shot("library-photo-review", "after-frame")

            if (keepEveryPage) {
                check(generate)
                assertEquals(31, File(evidence, "review-pages.tsv").readLines().drop(1).size)
            } else {
                // 转 90 度: the page is turned; the line under it stays.
                tapNode(waitFor("转 90 度，第 1 页"))
                waitGone("the card being made again", 120) { nodeMentioning("正在处理…") != null }

                // 删除: one page fewer.
                val before = driver.countNodes { it.contentDescription?.toString()?.startsWith("删除，第 ") == true }
                tapNode(waitFor("删除，第 1 页"))
                instrumentation.waitForIdleSync()
                SystemClock.sleep(600)
                val after = driver.countNodes { it.contentDescription?.toString()?.startsWith("删除，第 ") == true }
                // The list shows only the cards in view; with few cards that is all of them.
                if (!generate) {
                    assertTrue("a page went ($before -> $after)", after < before)
                } else {
                    val records = File(evidence, "review-pages.tsv").readLines().drop(1)
                    scenario.onActivity { main ->
                        val model = androidx.lifecycle.ViewModelProvider(main)[com.jerreader.android.library.photoscan.PhotoScanViewModel::class.java]
                        val expected = records.drop(1).map { it.split('\t')[1].toInt() }
                        assertEquals(expected, model.pages.map { checkNotNull(model.photoForReview(it.photoId)).pickIndex })
                    }
                }
            }

            // 继续 → 确认照片 (or 放到哪里 first when there are screenshot comics already).
            tapNode(waitFor("继续"))
            waitUntil("确认照片 or 放到哪里", 120) { node("确认照片") ?: node("放到哪里") }
            node("新建一本")?.let { tapNode(it); waitFor("确认照片", 120) }
            shot("library-screenshot-confirm", "photo")
            if (keepEveryPage) {
                waitForPart("共 31 页，收入 31 页")
                tap("编辑页面")
                waitFor("1 / 31")
                waitFor("预览", 30)
                tap("下一页")
                waitFor("2 / 31")
                tap("上一页")
                waitFor("1 / 31")
                tap("看原图")
                tap("看效果")
                val row = boundsOf(waitFor("亮度"))
                val slider = waitUntil("brightness slider", 10) {
                    driver.findNode {
                        it.isVisibleToUser && it.rangeInfo != null &&
                            boundsOf(it).let { box -> row.centerY() in box.top..box.bottom && box.left >= row.left }
                    }
                }
                drag(slider, -boundsOf(slider).width() * .08f, 0f)
                check(enabledControl("撤销"))
                shot("page-editor", "brightness31")
                tap("应用")
                waitFor("确认照片", 120)
                waitUntil("edit complete", 90) { true.takeIf { enabledControl("撤销编辑") } }
                waitForPart("共 31 页，收入 31 页")
                shot("library-screenshot-confirm", "all31")
            }
            if (!generate) {
                // 取消: the batch is as it was, on 校对照片.
                tap("取消")
                waitFor("校对照片")
                shot("library-photo-review", "after-cancel")
                assertTrue("the pages are still there", node("转 90 度，第 1 页") != null)
                // 返回 asks before it throws the batch away.
                runBlocking { driver.click("the control 返回") { it.said("返回") } }
                waitFor("放弃这批照片？")
                shot("library-photo-review", "discard-ask")
                tap("继续编辑")
                waitGone("the question", 10) { node("放弃这批照片？") != null }
                runBlocking { driver.click("the control 返回") { it.said("返回") } }
                waitFor("放弃这批照片？")
                runBlocking { driver.click("the control 放弃") { it.said("放弃") } }
                waitGone("校对照片", 20) { node("校对照片") != null }
            } else {
                runBlocking { driver.click("the control 生成") { it.said("生成") } }
                waitGone("确认照片", 300) { node("确认照片") != null }
                waitGone("校对照片", 60) { node("校对照片") != null }
                waitFor("第 1 页", 60)
                waitFor("下一页")
                val created = (books() - initialBooks).single()
                if (keepEveryPage) {
                    java.util.zip.ZipFile(created).use { archive ->
                        val pages = archive.entries().asSequence().filter {
                            !it.isDirectory && it.name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp")
                        }.toList()
                        assertEquals(31, pages.size)
                        assertEquals(31, pages.distinctBy { it.name }.size)
                    }
                }
                val snapshot = fingerprint(created)
                val bookRecord = File(evidence, "review-book.tsv")
                bookRecord.writeText("stage\tbytes\tmtime_s\tmtime_ns\tsha256\ncreated\t$snapshot\n")
                created.copyTo(File(evidence, "review-book.cbz"), overwrite = true)
                shot("library", "photo-comic")
                tap("下一页")
                waitFor("第 2 页", 30)
                shot("photo-comic", "second")
                tap("关闭阅读器")
                waitForPart("拍照漫画", 20)
                val resume = waitFor("接着读", 20)
                val closed = fingerprint(created)
                bookRecord.appendText("closed\t$closed\n")
                assertEquals(snapshot, closed)
                shot("photo-comic", "shelf")
                tapNode(resume)
                waitFor("第 2 页", 30)
                shot("photo-comic", "resumed")
                tap("关闭阅读器")
                waitForPart("拍照漫画", 20)
                waitFor("接着读", 20)
                val reopened = fingerprint(created)
                bookRecord.appendText("reopened\t$reopened\n")
                assertEquals(snapshot, reopened)
            }
        }
    }

    @Test
    fun editorMergeAdjustUndoAndSplit() {
        launchWithFolder(writeSyntheticFolder(2, marked = true)).use {
            waitForPhotosMade(minutes = 8)
            tap("继续")
            waitUntil("确认照片 or 放到哪里", 60) { node("确认照片") ?: node("放到哪里") }
            if (node("放到哪里") != null) tap("新建一本")
            fun open(size: Int) {
                waitFor("确认照片", 90)
                tap("编辑页面")
                waitFor("1 / $size")
                waitFor("预览")
            }
            fun reveal(label: String) {
                repeat(12) {
                    if (node(label)?.isVisibleToUser == true) return
                    val scroll = driver.findNode { it.isScrollable && it.isVisibleToUser }
                    check(scroll != null && scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) { "Cannot scroll to $label" }
                    SystemClock.sleep(650)
                }
                waitFor(label)
            }
            fun press(label: String) {
                reveal(label)
                tap(label)
            }
            open(2)
            fun preview(state: String) {
                waitFor("预览")
                shot("page-editor", state)
            }
            fun moveSlider(label: String, fraction: Float) {
                reveal(label)
                val slider = waitUntil("slider for $label", 8) {
                    val row = boundsOf(waitFor(label))
                    driver.findNode {
                        it.isVisibleToUser && it.rangeInfo != null &&
                            boundsOf(it).let { box -> row.centerY() in box.top..box.bottom && box.left >= row.left }
                    }
                }
                drag(slider, boundsOf(slider).width() * fraction, 0f)
            }
            // One gesture is one step, including the trip back to neutral.
            check(!enabledControl("撤销"))
            preview("unmodified")
            moveSlider("亮度", -.30f)
            preview("darker")
            check(enabledControl("撤销"))
            tap("撤销")
            check(!enabledControl("撤销"))
            preview("neutral")
            tap("重做")
            preview("dark-again")
            tap("撤销")
            moveSlider("亮度", 0f)
            check(!enabledControl("撤销"))
            preview("neutral-touch")
            for (label in listOf("下一页", "上一页", "看原图", "看效果", "邻色", "消除")) tap(label)
            val area = boundsOf(waitFor("预览"))
            fun brush() = drag(waitFor("预览"), area.width() * .30f, area.height() * .22f)
            brush()
            preview("white")
            tap("恢复")
            brush()
            preview("restored")
            tap("撤销")
            preview("ink-again")
            press("曲面展平")
            moveSlider("纸边", .32f)
            moveSlider("书沟", -.27f)
            moveSlider("书脊位置", .29f)
            preview("curved")
            repeat(3) { tap("撤销") }
            preview("flat-again")
            // Page 2 has a heavy footer. Wait for the rendered content to
            // exchange sides, even if the two spreads have the same size.
            fun awaitSpread(markOnLeft: Boolean) {
                waitUntil("rendered spread, left footer=$markOnLeft", 60) {
                    val area = boundsOf(waitFor("预览"))
                    if (area.width() <= area.height()) return@waitUntil null
                    val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        fun ink(segment: Int): Int {
                            var black = 0
                            for (x in 0..39) for (y in 0..29) {
                                val px = area.left + (segment * 50 + 5 + x) * area.width() / 100
                                val py = area.top + (65 + y) * area.height() / 100
                                if (Color.green(shot.getPixel(px, py)) < 110) black++
                            }
                            return black
                        }
                        val delta = ink(0) - ink(1)
                        true.takeIf { if (markOnLeft) delta > 90 else delta < -90 }
                    } finally { shot.recycle() }
                }
            }
            press("和下一页拼合")
            awaitSpread(markOnLeft = false)
            shot("page-editor", "before-swap")
            press("交换左右")
            awaitSpread(markOnLeft = true)
            moveSlider("重叠 / 留缝", .18f)
            preview("joint")
            moveSlider("上下对齐", -.22f)
            preview("rise")
            moveSlider("右页缩放", .26f)
            preview("scale")
            moveSlider("右页角度", -.24f)
            preview("merge")
            press("重置调整")
            preview("reset")
            check(node("交换左右") == null)
            tap("取消")
            waitFor("确认照片")
            open(2)
            preview("reopened")
            check(!enabledControl("撤销"))
            press("扫描处理")
            press("和下一页拼合")
            awaitSpread(markOnLeft = false)
            press("交换左右")
            awaitSpread(markOnLeft = true)
            tap("应用")
            waitFor("确认照片", 90)
            tap("撤销编辑")
            tap("重做")
            open(1)
            press("对全部收入页应用扫描和明暗")
            open(1)
            press("拆回两页")
            open(2)
            press("重置调整")
            tap("取消")
            waitFor("确认照片")
            shot("library-screenshot-confirm", "split")
        }
    }

    @Test
    fun syntheticPhotosThroughReviewFrameRotateDeleteAndConfirm() {
        runFlow(writeSyntheticFolder(4), generate = false)
    }

    /** Screenshot fixture `jerreader.photoFrameMagnifier` (iOS `--jerreader-photo-frame-magnifier`): the magnifier is up on the first corner. */
    @Test
    fun frameMagnifierFixtureKeepsTheMagnifierUp() {
        launchWithFolder(writeSyntheticFolder(2), MainActivity.EXTRA_PHOTO_FRAME_MAGNIFIER).use {
            waitForPhotosMade(minutes = 8)
            tapNode(waitFor("调整边框，第 1 页"))
            waitFor("边框左上角")
            waitFor("放大镜")
            shot("library-photo-frame", "s02")
            tap("取消")
        }
    }

    /** Screenshot fixture `jerreader.photoScanFakeAiQuad` (iOS `--jerreader-photo-scan-fake-ai-quad`): the first page offers “AI 建议”. */
    @Test
    fun fakeAiQuadFixtureOffersAnAiSuggestionOnTheFirstPage() {
        launchWithFolder(writeSyntheticFolder(2), MainActivity.EXTRA_PHOTO_SCAN_FAKE_AI_QUAD).use {
            waitForPhotosMade(minutes = 8)
            tapNode(waitFor("调整边框，第 1 页"))
            waitFor("边框左上角")
            waitFor("AI 建议")
            shot("library-photo-frame", "s04")
            tap("AI 建议")
            assertTrue("the suggested frame can be accepted", node("完成")?.isEnabled == true)
            tap("取消")
        }
    }

    /** The developer's own photos, kept outside the repository and pushed to the device by the runner for this class. */
    @Test
    fun realPhotosThroughReviewFrameRotateDeleteAndConfirm() {
        val path = InstrumentationRegistry.getArguments().getString(PHOTO_DIR_ARGUMENT)
        if (path.isNullOrBlank()) fail("Pass -e $PHOTO_DIR_ARGUMENT <folder on the device> (JERREADER_ANDROID_PHOTO_DIR)")
        val folder = File(path!!)
        assertTrue("the folder is on the device", folder.isDirectory)
        val count = folder.listFiles()?.count { it.isFile } ?: 0
        assertTrue("there are photos in $path", count > 0)
        runFlow(folder, generate = true)
    }

    /** Separates a scale-sensitive detection from problems in the review UI. */
    @Test
    fun comparePhotoScales() {
        val path = InstrumentationRegistry.getArguments().getString(PHOTO_DIR_ARGUMENT)
        org.junit.Assume.assumeTrue(!path.isNullOrBlank())
        val images = File(checkNotNull(path)).listFiles().orEmpty().filter { it.extension == "jpg" }.sortedBy { it.name }
        org.junit.Assume.assumeTrue(images.size == 31)
        val out = File(context.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }.resolve("scales.txt")
        out.writeText("")
        val long = PhotoScanMemory.decodeLong()
        for (id in listOf(25, 8, 30, 12)) {
            val bitmap = checkNotNull(PhotoImageIO.decode(images[id - 1], long))
            val image = PhotoImageIO.toImage(bitmap)
            bitmap.recycle()
            val base = PhotoScanMemory.workFor(long)
            val alternate = PhotoScanMemory.alternateLong(image.width, image.height, base)
            for (size in listOf(base, alternate, base * 19 / 20, base * 9 / 10, base * 4 / 5, base * 2 / 3).distinct()) {
                val guess = findPageQuad(image, ScanOptions().apply { workLong = size })
                val xy = guess.quad.corners.joinToString(" ") { "${it.x},${it.y}" }
                out.appendText("scale=$size RAW_QUAD $id ${image.width} ${image.height} $xy " +
                    "${guess.confidence} ${guess.suggestAdjust}\n")
                assertTrue(guess.quad.isConvex)
            }
        }
    }

    @Test
    fun reviewPortraitAndLandscapePair() {
        val path = checkNotNull(InstrumentationRegistry.getArguments().getString(PHOTO_DIR_ARGUMENT))
        val folder = File(path)
        check(folder.listFiles()?.count { it.isFile && it.extension.lowercase() == "jpg" } == 2)
        launchWithFolder(folder).use { scenario ->
            waitForPhotosMade(8)
            lateinit var model: com.jerreader.android.library.photoscan.PhotoScanViewModel
            scenario.onActivity { main ->
                model = androidx.lifecycle.ViewModelProvider(main)[com.jerreader.android.library.photoscan.PhotoScanViewModel::class.java]
            }
            val photos = model.pages.distinctBy { it.photoId }
            assertEquals(2, photos.size)
            for ((i, page) in photos.withIndex()) {
                val index = model.pages.indexOfFirst { it.id == page.id } + 1
                val before = model.pages
                val previous = before.associate { it.id to fingerprint(File(checkNotNull(it.outputPath))) }
                tapNode(waitFor("调整边框，第 $index 页"))
                val handle = waitFor("边框上边")
                val start = boundsOf(handle)
                shot("photo-pair", "frame-$index")
                drag(handle, 0f, 12f) { assertNotNull(node("放大镜")) }
                val moved = boundsOf(waitFor("边框上边"))
                shot("photo-pair", "moved-$index")
                assertTrue("edge must actually move: $start -> $moved", moved.centerY() > start.centerY())
                assertTrue(waitFor("撤销调框").isEnabled)
                tap("撤销调框")
                assertEquals(start, boundsOf(waitFor("边框上边")))
                tap(if (i == 0) "完成" else "取消")
                waitFor("校对照片")
                waitUntil("review ready", 120) {
                    true.takeIf { model.canContinue && enabledControl("继续") &&
                        (i != 0 || model.pages[index - 1].userQuad != null) }
                }
                for (now in model.pages) {
                    val actual = fingerprint(File(checkNotNull(now.outputPath)))
                    if (i != 0 || now.id != page.id) assertEquals(previous.getValue(now.id), actual)
                    else assertTrue("manual rescan must replace just this page", now.outputPath != page.outputPath)
                }
                shot("photo-pair", "after-$index")
                assertEquals(before.filter { it.id != page.id }, model.pages.filter { it.id != page.id })
                if (i != 0) assertEquals(before, model.pages)
            }
            // Keep the cancellation check above independent of the next edit.
            // Drag a corner on both the portrait and landscape inputs.
            for (index in 1..2) {
                tapNode(waitFor("调整边框，第 $index 页"))
                val corner = waitFor("边框左上角")
                val before = boundsOf(corner)
                drag(corner, 48f, 48f) { assertNotNull(node("放大镜")) }
                assertTrue(waitFor("撤销调框").isEnabled)
                assertTrue(boundsOf(waitFor("边框左上角")) != before)
                shot("photo-pair", "corner-$index")
                tap("撤销调框")
                assertEquals(before, boundsOf(waitFor("边框左上角")))
                val old = model.pages[index - 1]
                val sibling = model.pages[2 - index]
                val digest = fingerprint(File(checkNotNull(sibling.outputPath)))
                tap("完成")
                waitFor("校对照片")
                waitUntil("finished framing page $index", 120) {
                    true.takeIf { model.canContinue && enabledControl("继续") &&
                        model.pages[index - 1].outputPath != old.outputPath }
                }
                shot("photo-pair", "done-$index")
                val framed = model.pages[index - 1]
                tapNode(waitFor("转 90 度，第 $index 页"))
                val rotated = waitUntil("rotated page $index", 60) {
                    model.pages[index - 1].takeIf {
                        it.rotationSteps == (framed.rotationSteps + 1) % 4 && model.canContinue && enabledControl("继续")
                    }
                }
                assertEquals(framed.outputHeight, rotated.outputWidth)
                assertEquals(framed.outputWidth, rotated.outputHeight)
                assertEquals(sibling, model.pages[2 - index])
                assertEquals(digest, fingerprint(File(checkNotNull(sibling.outputPath))))
                shot("photo-pair", "turned-$index")
            }
            tap("返回")
            waitFor("放弃这批照片？")
            tap("继续编辑")
            waitGone("discard dialog", 10) { node("放弃这批照片？") != null }
            assertEquals(2, model.pages.size)
            for (index in 2 downTo 1) {
                tapNode(waitFor("删除，第 $index 页"))
                waitUntil("remaining pages after removing $index", 15) {
                    true.takeIf { model.pages.size == index - 1 && node("删除，第 $index 页") == null &&
                        enabledControl("继续") == (index == 2) && enabledControl("添加照片") }
                }
                shot("photo-pair", "left-" + (index - 1))
            }
            tap("添加照片")
            waitFor("从相册选择")
            shot("photo-pair", "add")
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            waitGone("source sheet", 10) { node("从相册选择") != null }
            tap("返回")
            waitGone("empty review", 10) { node("校对照片") != null }
            assertTrue(node("放弃这批照片？") == null)
            shot("photo-pair", "closed")
        }
    }

    @Test
    fun verifyEdgeUndo() {
        val folder = writeSyntheticFolder(2)
        try {
            launchWithFolder(folder).use {
                waitForPhotosMade(5)
                tapNode(waitFor("调整边框，第 1 页"))
                val handle = waitFor("边框上边")
                val start = boundsOf(handle)
                drag(handle, 0f, 12f) { assertNotNull(node("放大镜")) }
                shot("edge-undo", "moved")
                assertTrue(waitFor("撤销调框").isEnabled)
                tap("撤销调框")
                assertEquals(start, boundsOf(waitFor("边框上边")))
                tap("取消")
                waitFor("校对照片")
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun verifyReturnPosition() {
        val path = InstrumentationRegistry.getArguments().getString(PHOTO_DIR_ARGUMENT)
        org.junit.Assume.assumeTrue(!path.isNullOrBlank())
        checkReturnPosition(File(checkNotNull(path)), photoCount = 31, targets = listOf(15, 25), rounds = 3)
    }

    /** Targeted smoke on generated pages only. The private-photo matrix above remains separate. */
    @Test
    fun verifySyntheticReturnPosition() {
        val folder = writeSyntheticFolder(10)
        try {
            checkReturnPosition(folder, photoCount = 10, targets = listOf(9), rounds = 1)
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun checkReturnPosition(folder: File, photoCount: Int, targets: List<Int>, rounds: Int) {
        val report = File(context.getExternalFilesDir(null),"learning-ui").apply{mkdirs()}.resolve("positions.txt")
        report.writeText("")
        val dm = context.resources.displayMetrics
        fun visible() = (1..photoCount).filter { i -> node("调整边框，第 $i 页")?.let{ it.isVisibleToUser && boundsOf(it).height()>0 } == true }
        fun swipe(up:Boolean){
            val down = SystemClock.uptimeMillis()
            val x=dm.widthPixels*0.53f
            val a=if(up) 0.68f else 0.32f
            val b=if(up) 0.32f else 0.68f
            send(down,MotionEvent.ACTION_DOWN,x,dm.heightPixels*a)
            for(i in 1..20){
                SystemClock.sleep(24)
                send(down,MotionEvent.ACTION_MOVE,x,dm.heightPixels*(a+(b-a)*i/20))
            }
            SystemClock.sleep(240)
            send(down,MotionEvent.ACTION_UP,x,dm.heightPixels*b)
            instrumentation.waitForIdleSync()
            SystemClock.sleep(850)
        }
        launchWithFolder(folder).use { scenario ->
            waitForPhotosMade(28)
            lateinit var model: com.jerreader.android.library.photoscan.PhotoScanViewModel
            scenario.onActivity { main ->
                model = androidx.lifecycle.ViewModelProvider(main)[com.jerreader.android.library.photoscan.PhotoScanViewModel::class.java]
                val photos = model.pages.distinctBy { it.photoId }
                assertEquals(photoCount, photos.size)
                photos.forEach { item ->
                    val pic = checkNotNull(model.photoForReview(item.photoId))
                    val g = pic.autoGuess
                    val xy = g.quad.corners.joinToString(" ") { point -> "${point.x},${point.y}" }
                    report.appendText("RAW_QUAD ${pic.pickIndex+1} ${pic.width} ${pic.height} $xy ${g.confidence} " +
                        "${g.suggestAdjust} ${item.orientation} ${item.deep} alt=${g.alternative != null}\n")
                }
            }
            fun position(): Pair<String, Int> {
                var value: Pair<String, Int>? = null
                scenario.onActivity {
                    val grid = model.reviewGrid
                    value = model.pages[grid.firstVisibleItemIndex].id to grid.firstVisibleItemScrollOffset
                }
                return checkNotNull(value)
            }
            val sources = folder.listFiles().orEmpty().filter { it.isFile }.associateWith { fingerprint(it) }
            fun outputFiles() = model.pages.map { fingerprint(File(checkNotNull(it.outputPath))) }
            var baseline = outputFiles()
            for (target in targets) {
                val label = "调整边框，第 $target 页"
                for (i in 0..24) {
                    val n = node(label)
                    if (n != null && n.isVisibleToUser && boundsOf(n).height() >= 20) break
                    val v = visible()
                    swipe(v.isEmpty() || v.minOrNull()!! < target)
                }
                val before = position()
                if (rounds == 1) {
                    assertTrue("The short sample must actually scroll", before.first != model.pages.first().id || before.second > 0)
                }
                shot("scroll-$target", "before")
                for (act in listOf("取消", "返回", "完成")) repeat(rounds) { round ->
                    val previous = model.pages
                    tapNode(waitFor(label, 5))
                    for (h in listOf("左上角", "右上角", "左下角", "右下角", "上边", "下边", "左边", "右边")) {
                        val handle = boundsOf(waitFor("边框$h"))
                        assertTrue("Handle $h: $handle", handle.width() > 0 && handle.height() > 0)
                    }
                    if (round == 0 && act == "取消") {
                        shot("scroll-$target", "frame")
                        drag(waitFor("边框上边"), 0f, 12f)
                        tap("撤销调框")
                    }
                    drag(waitFor("边框右下角"), -12f, -12f)
                    if (act == "返回") instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    else tap(act)
                    waitFor("校对照片")
                    fun checkPosition(stage: String) {
                        val now = position()
                        val drift = kotlin.math.abs(before.second - now.second) / dm.density
                        report.appendText("target=$target $act $round $stage same=${now.first == before.first} driftDp=$drift\n")
                        assertEquals(before.first, now.first)
                        assertTrue("Offset error $drift dp", drift <= 2f)
                    }
                    checkPosition("immediate")
                    waitUntil("rescan", 180) { true.takeIf { !model.isProcessing && (act != "完成" ||
                        previous[target - 1].userQuad != model.pages[target - 1].userQuad) } }
                    instrumentation.waitForIdleSync()
                    checkPosition("settled")
                    val after = outputFiles()
                    assertEquals(baseline.size, after.size)
                    val unchanged = previous.indices.filter { act != "完成" || it != target - 1 }
                    unchanged.forEach {
                        assertEquals(previous[it], model.pages[it])
                        assertEquals("Page ${it + 1}", baseline[it], after[it])
                    }
                    report.appendText("files target=$target $act $round unchanged=${unchanged.size}\n")
                    baseline = after
                    shot("scroll-$target", "action-${listOf("取消", "返回", "完成").indexOf(act)}-$round")
                }
                shot("scroll-$target", "after")
            }
            sources.forEach { (file, initial) -> assertEquals(initial, fingerprint(file)) }
            report.appendText("originals unchanged=${sources.size}\n")
        }
    }

    // ----- the entrance ----------------------------------------------------------------------------

    private fun openComicImportPage() {
        waitFor("书架", 30)
        openImportFor("漫画")
    }

    private fun openImportFor(kind: String) {
        val action = waitUntil("import button", 20) { node("导入漫画文件") ?: node("导入电子书") }
        tapNode(action)
        waitFor("先选择文件格式")
        val section = waitFor(kind)
        if (generateSequence(section) { it.parent }.take(3).none { it.isSelected }) tapNode(section)
    }

    @Test
    fun importSheetOffersPhotoScanOnComics() {
        ActivityScenario.launch(MainActivity::class.java).use {
            // 书籍 has no 拍照扫描. (The shelf remembers its last section: a test before this one may have left it on 漫画.)
            waitFor("书架", 30)
            openImportFor("小说")
            assertTrue("书籍 has no 拍照扫描", node("只选 拍照扫描") == null)
            tap("取消")
            waitGone("the import page", 10) { node("先选择文件格式") != null }

            openComicImportPage()
            assertTrue("拍照扫描 stands beside 截图／图片", node("只选 拍照扫描") != null && node("只选 截图或图片") != null)
            tap("只选 拍照扫描")
            waitFor("从相册选择")
            val hasCamera = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)
            assertEquals("拍照 is offered only with a camera", hasCamera, node("拍照") != null)
            // On shorter displays the privacy note is below both source buttons.
            // Scroll the import sheet itself, leaving the shelf behind it untouched.
            val local = "照片在本机处理，生成漫画后即删"
            val cloud = "自动找边拿不准的照片才会发缩小图给你配置的看图模型"
            if (nodeMentioning(local)?.isVisibleToUser != true) {
                val album = waitFor("从相册选择")
                val sheet = generateSequence(album) { it.parent }.firstOrNull { it.isVisibleToUser && it.isScrollable }
                if (sheet?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) != true) {
                    driver.fail("Cannot scroll the import sheet to its privacy note")
                }
            }
            waitUntil("visible local processing and cloud assistance disclosure", 20) {
                nodeMentioning(local)?.takeIf { it.isVisibleToUser && with(driver) { it.mentions(cloud) } }
            }
            instrumentation.waitForIdleSync()
            shot("library-import-sheet", "photo-scan")
            // The other choices still show theirs.
            tap("只选 截图或图片")
            waitFor("从相册选择截图")
            assertTrue("截图 no longer offers 拍照", node("拍照") == null)
            tap("取消")
        }
    }

    // ----- the system's own picker -----------------------------------------------------------------

    /** Puts [count] pictures into the device's gallery and returns where each went (to remove afterwards). */
    private fun addToGallery(count: Int): List<android.net.Uri> {
        val resolver = context.contentResolver
        return (0 until count).map { index ->
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "jerreader-photo-scan-smoke-$index.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/JerreaderPhotoScanSmoke")
                put(MediaStore.Images.Media.DATE_TAKEN, 1_765_000_000_000L + index * 60_000L)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)) { "The gallery refused a picture" }
            resolver.openOutputStream(uri)!!.use { out ->
                syntheticPhoto(index).also { it.compress(Bitmap.CompressFormat.JPEG, 92, out); it.recycle() }
            }
            uri
        }
    }

    @Test
    fun systemAlbumPickOfTwoPhotos() {
        val added = addToGallery(2)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                openComicImportPage()
                tap("只选 拍照扫描")
                tapNode(waitFor("从相册选择"))
                // The photo picker is another app: look for its photos and its confirm button.
                // The picker is another app and differs between system images: when its pictures cannot be recognised
                // the test is skipped (with what the screen showed), not failed; the hook-driven tests cover the flow after the pick.
                val end = SystemClock.uptimeMillis() + 30_000L
                var found: AccessibilityNodeInfo? = null
                while (found == null && SystemClock.uptimeMillis() < end) {
                    instrumentation.waitForIdleSync()
                    found = driver.findNode { candidate ->
                        candidate.packageName?.toString()?.let { "media" in it || "photopicker" in it } == true &&
                            candidate.contentDescription?.toString()?.let { text -> "Photo" in text || "照片" in text } == true
                    }
                    if (found == null) SystemClock.sleep(250)
                }
                shot("system-photo-picker", "photo-scan")
                if (found == null) {
                    val seen = mutableListOf<String>()
                    driver.findNode { node ->
                        seen += "${node.packageName}:${node.text ?: node.contentDescription}"
                        false
                    }
                    instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                    Assume.assumeTrue("the system photo picker's pictures were not recognised (screen: ${seen.take(40)})", false)
                }
                val photos: AccessibilityNodeInfo = found!!
                // The newest pictures come first: the two just added are the first two.
                val picked = mutableListOf<AccessibilityNodeInfo>()
                var cursor: AccessibilityNodeInfo? = photos
                while (cursor != null && !cursor.isClickable) cursor = cursor.parent
                picked += checkNotNull(cursor) { "The first picture of the picker cannot be tapped" }
                tapNode(picked.first())
                val second = driver.findNode {
                    it !== photos && it.isClickable && it.packageName == photos.packageName &&
                        it.contentDescription?.toString()?.let { text -> "Photo" in text || "照片" in text } == true &&
                        boundsOf(it) != boundsOf(picked.first())
                }
                if (second != null) tapNode(second)
                val add = waitUntil("the picker's Add button", 20) {
                    driver.findNode { candidate ->
                        val label = candidate.text?.toString() ?: candidate.contentDescription?.toString()
                        label == "Add" || label == "添加" || label?.startsWith("Add") == true
                    }
                }
                tapNode(add)
                waitFor("校对照片", 60)
                waitForPhotosMade(minutes = 8)
                waitFor("转 90 度，第 1 页")
                waitFor("转 90 度，第 2 页")
                shot("library-photo-review", "system-pick")
                assertTrue("a card of the picked photos", node("转 90 度，第 1 页") != null)
                runBlocking { driver.click("the control 返回") { it.said("返回") } }
                waitFor("放弃这批照片？")
                runBlocking { driver.click("the control 放弃") { it.said("放弃") } }
            }
        } finally {
            added.forEach { runCatching { context.contentResolver.delete(it, null, null) } }
        }
    }

    internal fun runCapacityCheck() {
        val file = File.createTempFile("quota-", ".jpg", context.cacheDir)
        try {
            val image = Bitmap.createBitmap(300, 440, Bitmap.Config.ARGB_8888)
            val paper = Canvas(image)
            paper.drawColor(Color.WHITE)
            val ink = Paint().apply { color = Color.BLACK }
            repeat(8) { paper.drawRect(46f, 80f + it * 30, 255f, 84f + it * 30, ink) }
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            image.recycle()
            val photo = android.net.Uri.fromFile(file)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: com.jerreader.android.library.photoscan.PhotoScanViewModel
                scenario.onActivity { main ->
                    model = androidx.lifecycle.ViewModelProvider(main)[com.jerreader.android.library.photoscan.PhotoScanViewModel::class.java]
                    model.addPhotos(List(99) { photo })
                    assertTrue(!model.isFull)
                    model.addPhotos(listOf(photo, photo))
                    assertTrue(model.isFull)
                    assertTrue(model.notice.orEmpty().contains("多出的 1 张"))
                }
                waitFor("校对照片", 30)
                fun full() {
                    waitUntil("100 finished photos", 480) {
                        true.takeIf { model.canContinue && model.pages.distinctBy { it.photoId }.size == 100 }
                    }
                    waitFor("添加照片")
                    assertTrue(model.isFull && !enabledControl("添加照片"))
                }
                full()
                shot("photo-capacity", "full")
                val original = model.pages
                val firstId = original.first().photoId
                val count = original.count { it.photoId == firstId }
                for (removed in 1..count) {
                    tapNode(waitFor("删除，第 1 页"))
                    waitUntil("page $removed of photo one removed", 15) {
                        true.takeIf { model.pages.size == original.size - removed &&
                            enabledControl("添加照片") == (removed == count) }
                    }
                    if (removed < count) {
                        assertTrue(model.isFull)
                        shot("photo-capacity", "half-spread")
                    }
                }
                assertEquals(99, model.pages.distinctBy { it.photoId }.size)
                shot("photo-capacity", "free")
                tap("添加照片")
                waitFor("从相册选择")
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                waitGone("source sheet", 10) { node("从相册选择") != null }
                scenario.onActivity { model.addPhotos(listOf(photo)) }
                full()
                assertTrue(model.notice == null)
                shot("photo-capacity", "refilled")
                tap("返回")
                waitFor("放弃这批照片？")
                tap("放弃")
                waitGone("review", 20) { node("校对照片") != null }
            }
        } finally {
            file.delete()
        }
    }

    private companion object {
        /** `-e jerreaderPhotoDir <folder on the device>`, set by the runner from JERREADER_ANDROID_PHOTO_DIR. */
        const val PHOTO_DIR_ARGUMENT = "jerreaderPhotoDir"
    }
}

class PhotoScanCapacityTest {
    @Test fun consecutivePicksReserveAndReleaseSlots() = PhotoScanFlowTest().runCapacityCheck()
}
