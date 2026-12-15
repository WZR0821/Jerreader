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
    private fun syntheticPhoto(index: Int): Bitmap {
        val page = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        Canvas(page).apply {
            drawColor(Color.rgb(248, 246, 238))
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 25, 28); textSize = 46f }
            val lines = listOf(
                "吾輩は猫である。名前はまだ無い。", "どこで生れたかとんと見当がつかぬ。",
                "何でも薄暗いじめじめした所で", "ニャーニャー泣いていた事だけは", "記憶している。吾輩はここで始めて",
                "人間というものを見た。しかもあとで", "聞くとそれは書生という人間中で", "一番獰悪な種族であったそうだ。"
            )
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

    private fun writeSyntheticFolder(count: Int): File {
        val folder = File(context.cacheDir, "photo-scan-test-${UUID.randomUUID()}").apply { mkdirs() }
        repeat(count) { index ->
            syntheticPhoto(index).also { bitmap ->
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
        waitGone("the progress line", minutes * 60) { nodeMentioning("正在处理 ") != null || nodeMentioning("正在读取照片") != null }
        waitGone("the cards still being made", 60) { nodeMentioning("正在处理…") != null }
        // 继续 is on once nothing is being made.
        shot("library-photo-review", "default")
        // A picture the scan could not make is skipped with a line saying how many; name it here instead of waiting for a card that never comes.
        nodeMentioning("张图片打不开")?.let { driver.fail("the scan skipped pictures: ${it.text}") }
        waitUntil("继续 enabled", 30) { node("继续")?.takeIf { it.isEnabled } }
    }

    // ----- the flow --------------------------------------------------------------------------------

    private fun runFlow(folder: File, generate: Boolean) {
        launchWithFolder(folder).use {
            waitForPhotosMade(minutes = if (generate) 20 else 8)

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
            if (!generate) assertTrue("a page went ($before -> $after)", after < before)

            // 继续 → 确认照片 (or 放到哪里 first when there are screenshot comics already).
            tapNode(waitFor("继续"))
            waitUntil("确认照片 or 放到哪里", 120) { node("确认照片") ?: node("放到哪里") }
            node("新建一本")?.let { tapNode(it); waitFor("确认照片", 120) }
            shot("library-screenshot-confirm", "photo")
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
                // The comic is written: it opens at its first page or sits on the shelf with the 拍照 tag
                // (the tag is a capsule under the author since R5, so “拍照漫画” no longer appears as one string).
                waitUntil("the new photo comic", 60) { nodeMentioning("拍照") ?: node("第 1 页") }
                shot("library", "photo-comic")
            }
        }
    }

    @Test
    fun editorMergeAdjustUndoAndSplit() {
        launchWithFolder(writeSyntheticFolder(2)).use {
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
            for (label in listOf("下一页", "上一页", "看原图", "看效果", "邻色", "恢复", "消除")) tap(label)
            drag(waitFor("预览"), 58f, 20f)
            tap("撤销")
            tap("重做")
            press("扫描处理")
            press("和下一页拼合")
            press("交换左右")
            reveal("右页角度")
            shot("page-editor", "merge")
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
                    previous.indices.filter { act != "完成" || it != target - 1 }.forEach {
                        assertEquals(previous[it], model.pages[it])
                    }
                }
                shot("scroll-$target", "after")
            }
        }
    }

    // ----- the entrance ----------------------------------------------------------------------------

    private fun openComicImportPage() {
        waitFor("书架", 30)
        // The shelf remembers which section was shown last (the test before this one may have left it on 漫画): the
        // selected segment has no tap action, so only tap 漫画 when it can be tapped.
        val section = waitFor("漫画")
        var control: AccessibilityNodeInfo? = section
        while (control != null && !control.isClickable) control = control.parent
        if (control != null) tapNode(section)
        // The comic shelf says 把下一本漫画放进来 while it is empty and 所有漫画 once an earlier test left a comic on it.
        waitUntil("the comic shelf", 20) { node("把下一本漫画放进来") ?: nodeMentioning("所有漫画") }
        tap("导入电子书")
        waitFor("先选择文件格式")
    }

    @Test
    fun importSheetOffersPhotoScanOnComics() {
        ActivityScenario.launch(MainActivity::class.java).use {
            // 书籍 has no 拍照扫描. (The shelf remembers its last section: a test before this one may have left it on 漫画.)
            waitFor("书架", 30)
            val books = waitFor("书籍")
            var control: AccessibilityNodeInfo? = books
            while (control != null && !control.isClickable) control = control.parent
            if (control != null) tapNode(books)
            tap("导入电子书"); waitFor("先选择文件格式")
            assertTrue("书籍 has no 拍照扫描", node("只选 拍照扫描") == null)
            tap("取消")
            waitGone("the import page", 10) { node("先选择文件格式") != null }

            openComicImportPage()
            assertTrue("拍照扫描 stands beside 截图／图片", node("只选 拍照扫描") != null && node("只选 截图或图片") != null)
            tap("只选 拍照扫描")
            waitFor("从相册选择")
            val hasCamera = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)
            assertEquals("拍照 is offered only with a camera", hasCamera, node("拍照") != null)
            waitForPart("照片在本机处理，生成漫画后即删")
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
                waitGone("the progress line", 8 * 60) { nodeMentioning("正在处理 ") != null || nodeMentioning("正在读取照片") != null }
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

    private companion object {
        /** `-e jerreaderPhotoDir <folder on the device>`, set by the runner from JERREADER_ANDROID_PHOTO_DIR. */
        const val PHOTO_DIR_ARGUMENT = "jerreaderPhotoDir"
    }
}
