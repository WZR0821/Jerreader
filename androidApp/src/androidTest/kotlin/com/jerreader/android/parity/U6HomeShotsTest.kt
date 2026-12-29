package com.jerreader.android.parity

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.jerreader.android.MainActivity
import com.jerreader.android.library.ImportFixtureRegistry
import com.jerreader.android.library.ImportFolderViewModel
import com.jerreader.android.library.ScreenshotComicImportViewModel
import com.jerreader.android.library.photoscan.PhotoScanViewModel
import com.jerreader.android.test.AccessibilityDriver
import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryShelfKind
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Test

/**
 * 3.0.0 U6 page-by-page screenshots: 首页、书架、导入、编辑、搜索 (H) and 截图成册、拍照扫描 (S).
 * iOS's twin is JerreaderUITests/U6HomeShotsUITests.swift: the same ids, short names and states.
 *
 * The system's file pickers are answered by an [Instrumentation.ActivityMonitor] with files of
 * [ImportFixtureRegistry]; everything after the pick is the app's own.
 */
class U6HomeShotsTest : U6ShotsCase() {
    private val nodes by lazy { AccessibilityDriver(instrumentation, "u6-home") }
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()

    @After
    fun clearFixtures() {
        monitors.forEach(instrumentation::removeMonitor)
        monitors.clear()
        ImportFixtureRegistry.samples = emptyList()
        ImportFixtureRegistry.tree = emptyList()
        listOf("u6-home-photos", "u6-home-photos-broken").forEach {
            File(instrumentation.targetContext.cacheDir, it).deleteRecursively()
        }
    }

    // ----- shelf -----------------------------------------------------------------------------------

    @Test
    fun home() = eachAppearance {
        launch()
        if (!waitFor("书架")) return@eachAppearance
        shot("H00", "home")
        if (tapStarting("月灯りの小径，")) {
            SystemClock.sleep(1_000)
            shot("H00", "home", "selected")
        }
    }

    @Test
    fun homeMenus() = eachAppearance {
        launch()
        if (tap("书架更多操作") && seen("首页更多菜单", "批量整理小说")) {
            shot("H01", "home-menu")
            back()
        }
        if (longPress("月灯りの小径") { findStarting("月灯りの小径，") } && waitFor("开始阅读")) {
            shot("H02", "long-press-menu")
            back()
        }
        val desk = longPress("桌面的书") {
            nodes.findNode { node -> node.isLongClickable && node.actionList.any { it.label?.toString() == "下一本" } }
        }
        if (desk && waitFor("开始阅读")) {
            shot("H02", "long-press-menu", "desk")
            back()
        }
    }

    @Test
    fun cardMenusAndDelete() = eachAppearance {
        launch()
        if (!openAll("全部小说")) return@eachAppearance
        val more = "月灯りの小径的更多操作"
        if (longPress("月灯りの小径 封面") { find("月灯りの小径，作者 北川 澄") } && waitFor("删除")) {
            shot("H03", "card-menu")
            back()
        }
        if (tap(more) && waitFor("删除")) {
            shot("H03", "card-menu", "more")
            if (tap("删除") && waitFor("删除本地副本")) {
                check(findStarting("将删除这本书的本地副本、封面、阅读进度、书签和划线笔记") != null)
                shot("H04", "delete-confirm")
                back()
            }
        }
        if (tap(more) && tap("删除") && tap("删除本地副本")) {
            SystemClock.sleep(1_500)
            shot("H18", "book-change-notice")
        }
        if (dark) return@eachAppearance
        // Only Android can be made to fail the write: a success says nothing on either side.
        launch {
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER u6_no_delete BEFORE DELETE ON books BEGIN SELECT RAISE(ABORT, 'u6'); END"
            )
        }
        if (openAll("全部小说") && tap(more) && tap("删除") && tap("删除本地副本") && waitFor("无法删除电子书")) {
            shot("H18", "book-change-notice", "failed")
        }
    }

    @Test
    fun allPageMenus() = eachAppearance {
        launch()
        if (openAll("全部小说")) {
            if (tap("书架更多操作") && seen("全部页菜单", "批量整理")) {
                shot("H05", "all-menu")
                back()
            }
            if (tap("排序方式")) {
                shot("H06", "sort-menu")
                back()
            }
            back()
        }
        if (openAll("全部漫画") && tap("书架更多操作") && seen("漫画全部页菜单", "批量整理")) {
            shot("H05", "all-menu", "comics")
            back()
        }
    }

    /** Focus and dismiss in the grid, then check the dock above the software keyboard. */
    @Test
    fun focusedSearchLayout() = eachAppearance {
        if (dark && !requested("H08", "dock-search", "results")) return@eachAppearance
        launch()
        if (!dark) {
            if (!openAll("全部小说")) return@eachAppearance
            scroll(-0.26f)
            if (!focusField("搜索框") || !waitFor("取消搜索")) return@eachAppearance
            shot("H07", "all-search", "keyboard")
            if (requested("H07", "all-search", "results")) {
                type("雨")
                shot("H07", "all-search", "results")
            }
            type("龘龘")
            shot("H07", "all-search", "empty")
            val restored = tap("取消搜索") && waitFor("返回书架")
            if (restored && (find("取消搜索") != null || !waitFor("排序方式"))) {
                miss("H07", "cancel did not restore the grid toolbar")
            }
            if (!restored || !tap("返回书架")) {
                val visible = mutableListOf<String>()
                nodes.findNode { node ->
                    if (node.isVisibleToUser && node.isClickable) {
                        (node.contentDescription ?: node.text)?.let { visible += it.toString().take(40) }
                    }
                    false
                }
                miss("H07", "after cancel: " + visible.take(24).joinToString())
                // This remains a failure. The dock check starts independently.
                launch()
            }
        }
        if (!tap("搜索书籍")) return@eachAppearance
        SystemClock.sleep(1_200)
        val title = soon(6) { find("在读") }
        val field = editable()
        if (title == null || field == null || !field.isFocused ||
            android.graphics.Rect().also(title::getBoundsInScreen).top < 0) {
            miss("底栏搜索", "在读 heading or focused field not visible")
        }
        shot("H08", "dock-search")
        type("雨")
        shot("H08", "dock-search", "results", darkToo = true)
        if (!dark) {
            type("龘龘")
            shot("H08", "dock-search", "empty")
        }
    }

    @Test
    fun allPageSearch() = eachAppearance {
        launch()
        if (!openAll("全部小说")) return@eachAppearance
        scroll(-0.26f)
        shot("H07", "all-search")
        if (!focusField("搜索框")) return@eachAppearance
        shot("H07", "all-search", "keyboard")
        type("雨")
        shot("H07", "all-search", "results")
        type("龘龘")
        shot("H07", "all-search", "empty")
    }

    @Test
    fun dockSearch() = eachAppearance {
        launch()
        if (!tap("搜索书籍")) return@eachAppearance
        SystemClock.sleep(800)
        shot("H08", "dock-search")
        if (!focusField("底栏搜索框")) return@eachAppearance
        type("雨")
        shot("H08", "dock-search", "results", darkToo = true)
        type("龘龘")
        shot("H08", "dock-search", "empty")
    }

    @Test
    fun emptyLibrary() = eachAppearance {
        answerFolderPicker()
        launch { database.openHelper.writableDatabase.execSQL("DELETE FROM books") }
        if (!waitFor("导入书籍")) return@eachAppearance
        shot("H09", "empty-library")
        if (tap("从备份恢复")) {
            SystemClock.sleep(1_500)
            shot("H09", "empty-library", "restore")
        }
    }

    // ----- import ----------------------------------------------------------------------------------

    @Test
    fun importSheet() = eachAppearance {
        launch()
        if (!tap("导入电子书") || !waitFor("只选 支持的全部格式")) return@eachAppearance
        shot("H10", "import")
        if (tap("漫画")) {
            shot("H10", "import", "comics")
            if (tap("只选 拍照扫描")) shot("H10", "import", "photo-scan")
            if (tap("只选 截图或图片")) shot("H10", "import", "screenshots")
            tap("小说")
        }
        if (tap("只看指定格式")) {
            shot("H10", "import", "folder-mode")
            tap("系统文件")
        }
        scroll()
        scroll()
        shot("H10a", "import-platform")
    }

    @Test
    fun importWrongFile() = eachAppearance {
        serve(sample("wrong-file.txt", "not a PDF".toByteArray()))
        launch()
        answerDocumentPicker(fileUri("wrong-file.txt"))
        if (tap("导入电子书") && tap("只选 PDF 文件") && waitFor("这不是 PDF 文件，请重新选择。")) {
            shot("H10b", "import-wrong-file")
        }
    }

    @Test
    fun folderBrowser() = eachAppearance {
        if (dark && selectedFrames.isNotEmpty() && !requested("H11", "folder", "default")) return@eachAppearance
        launch()
        if (openFolder(LibraryShelfKind.BOOKS)) {
            shot("H11", "folder")
            if (setSwitch("包含子文件夹", true) && reveal("8 子文件夹/夜の手紙.txt") != null) {
                shot("H11", "folder", "subfolders")
                if (selectedFrames.isNotEmpty()) return@eachAppearance
                if (find("包含子文件夹") == null) scroll(-0.45f)
                setSwitch("包含子文件夹", false)
            }
            if (tap("8 子文件夹") && waitFor("上一级")) {
                shot("H11", "folder", "subfolder")
                tap("上一级")
            }
            if (tap("9 空文件夹") && waitFor("这里没有所选格式的文件")) shot("H11", "folder", "empty")
        }
        // A remembered folder whose grant is gone.
        launch {
            appSettings.updateImportDirectoryMode(true)
            appSettings.updateImportFolderUri(treeUri().toString())
        }
        if (tap("导入电子书") && tap("浏览文件夹") && waitFor("原文件夹授权已失效，请重新选择文件夹。")) {
            shot("H11", "folder", "expired", darkToo = true)
        }
    }

    @Test
    fun importing() = eachAppearance {
        // The provider is slow to hand the file over, so the overlay stays up long enough to be taken.
        val long = longText()
        serve(ImportFixtureRegistry.Sample("05 长文章.txt", ImportFixtureRegistry.BINARY) {
            SystemClock.sleep(6_000)
            long
        })
        launch()
        answerDocumentPicker(fileUri("05 长文章.txt"))
        if (!tap("导入电子书") || !tap("选择文档")) return@eachAppearance
        if (soon(40) { findStarting("正在导入书籍") } != null) snap("H12", "importing")
        else miss("导入中遮罩", "not on screen")
        soon(60) { find("好") }
    }

    @Test
    fun batchImport() = eachAppearance {
        // iOS --jerreader-import-batch-ui-test hands these four over.
        val files = listOf(
            "清晨.txt" to "朝の風が吹いた。", "冒充.epub" to "invalid",
            "清晨副本.txt" to "朝の風が吹いた。", "黄昏.txt" to "夕陽が沈んだ。"
        )
        serve(*files.map { (name, text) -> sample(name, text.toByteArray()) }.toTypedArray())
        launch()
        answerDocumentPicker(*files.map { fileUri(it.first) }.toTypedArray())
        if (tap("导入电子书") && tap("选择文档") && waitFor("导入完成", 60)) shot("H13", "batch-result")
    }

    @Test
    fun importResults() = eachAppearance {
        launch()
        if (openFolder(LibraryShelfKind.BOOKS) && tap("01 雨上がりの駅.epub") && waitFor("导入成功", 40)) {
            shot("H14", "import-success")
        }
        launch()
        if (openFolder(LibraryShelfKind.BOOKS) && tap("02 坏文件.epub") && waitFor("无法导入文档", 40)) {
            shot("H15", "import-failure")
        }
    }

    @Test
    fun comicRefusal() = eachAppearance {
        launch()
        if (openAll("全部漫画") && openFolder(LibraryShelfKind.COMICS) && tap("01 雨上がりの駅.epub") &&
            waitFor("无法按漫画导入", 40)
        ) {
            shot("H16", "comic-refused")
        }
    }

    @Test
    fun regenerateConfirm() = eachAppearance {
        val source = asset("comic.epub")
        val old = asset("legacy.cbz")
        serve(sample("夏の画帖.epub", source))
        launch {
            // Same original EPUB. Only the two-page converted copy predates the fix.
            fun hash(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256")
                .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            val copy = publicationStore.resolvePublication("u6-legacy-converted.cbz")
            copy.parentFile?.mkdirs()
            check(copy.createNewFile())
            copy.writeBytes(old)
            database.bookDao().insert(com.jerreader.android.data.BookEntity(
                id = "00000000-0000-4000-8000-000000000099", title = "夏の画帖", author = "未知作者", language = "ja",
                publicationFileName = copy.name, coverFileName = null, fileSize = copy.length(),
                publicationLastModified = copy.lastModified(), importedAtEpochMillis = System.currentTimeMillis(),
                lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null,
                sourceFormat = com.jerreader.shared.domain.BookFormat.COMIC_SOURCE_FORMAT,
                fingerprint = hash(old), sourceFingerprint = hash(source)
            ))
        }
        if (!openAll("全部漫画")) return@eachAppearance
        answerDocumentPicker(fileUri("夏の画帖.epub"))
        if (tap("夏の画帖的更多操作") && tap("从原 EPUB 重新生成") && waitFor("从原 EPUB 重新生成？", 40)) {
            shot("H17", "regenerate-confirm")
            cancel()
        }
    }

    // ----- editing ---------------------------------------------------------------------------------

    @Test
    fun editBook() = eachAppearance {
        launch()
        val mixed = listOf("随笔", "教材", "小说", "あさ", "カメラ", "Apple", "Zebra", "第2卷", "第10卷")
            .sortedWith(com.jerreader.shared.library.LibraryNaturalOrder)
        val locale = java.util.Locale.getDefault()
        if (locale.language != "zh" || mixed != listOf("第2卷", "第10卷", "教材", "随笔", "小说", "Apple", "Zebra", "あさ", "カメラ")) {
            miss("书架自然排序", "$locale $mixed")
        }
        if (openEditor("月灯りの小径")) {
            shot("H19", "edit-book")
            if (!dark && requested("H19", "edit-book", "bottom")) {
                scroll()
                scroll()
                shot("H19", "edit-book", "bottom")
            }
            tap("取消")
        }
        if (requested("H19", "edit-book", "keyboard") && openEditor("月灯りの小径")) {
            if (focusField("书名输入框")) shot("H19", "edit-book", "keyboard")
            tap("取消")
        }
        if (openEditor("汉字与阅读 讲义")) {
            shot("H19", "edit-book", "pdf")
            if (setSwitch("按漫画阅读", true) && tap("保存")) {
                if (soon(10) { find("已移到漫画") } != null) snap("H21", "toast")
                else miss("提示条", "not on screen")
            }
        }
    }

    @Test
    fun batchEdit() = eachAppearance {
        if (dark && selectedFrames.isNotEmpty() && !requested("H20", "batch-edit", "default")) return@eachAppearance
        launch()
        if (!tap("书架更多操作") || !tapStarting("批量整理小说") || !waitFor("全选")) return@eachAppearance
        shot("H20", "batch-edit")
        if (tap("全选")) shot("H20", "batch-edit", "selected")
        if (setSwitch("修改文件夹", true) && setSwitch("追加标签", true)) {
            shot("H20", "batch-edit", "fields")
            if (focusField("批量整理输入框")) shot("H20", "batch-edit", "keyboard")
        }
    }

    // ----- 拍照扫描 ---------------------------------------------------------------------------------

    @Test
    fun photoReview() = eachAppearance {
        val photos = makePhotos(broken = false)
        if (!openReview(photos)) return@eachAppearance
        shot("S08", "photo-review")
        if (tap("添加照片") && waitFor("从相册选择")) {
            shot("S07", "add-photos")
            cancel()
        }
        if (tap("返回") && waitFor("放弃")) {
            shot("S09", "discard-photos")
            tap("继续编辑")
        }
    }

    @Test
    fun photoReviewStates() = eachAppearance {
        val photos = makePhotos(broken = true)
        launch()
        onActivity { ViewModelProvider(it)[PhotoScanViewModel::class.java].importDirectory(photos) }
        // On screen only until the first card is made: taken when it can be.
        if (soon(5) { findStarting("原图预览") } != null) snap("S08", "photo-review", "preview")
        if (!waitForPhotos()) return@eachAppearance
        if (seen("跳过图片的提示", "有 1 张图片打不开")) shot("S08", "photo-review", "skipped", darkToo = true)
        for (round in 0 until 3) if (!tap("删除，第 1 页")) break
        if (waitFor("还没有照片")) shot("S08", "photo-review", "empty")
    }

    @Test
    fun photoFrame() = frame(false)

    @Test fun photoFrameDark() = frame(true)

    @Test
    fun frameMenus() {
        frame(night = false, menuOnly = true)
        frame(night = true, menuOnly = true)
    }

    private fun frame(night: Boolean, menuOnly: Boolean = false) = eachAppearance(night) {
        val photos = makePhotos(broken = false)
        if (openReview(photos) && tap("调整边框，第 1 页") && waitFor("完成")) {
            if (!menuOnly) shot("S10", "frame-editor")
            if (menuOnly || !dark) {
                // Exercise the actual fit condition at a narrow activity width.
                // Keep the emulator display and other tasks untouched.
                onActivity { main ->
                    val content = main.findViewById<android.view.View>(android.R.id.content)
                    val width = (main.resources.displayMetrics.density * 248).toInt()
                    val inset = ((content.width - width) / 2).coerceAtLeast(0)
                    content.setPadding(inset, 0, inset, 0)
                    content.requestLayout()
                }
                instrumentation.waitForIdleSync()
                if (waitFor("调框") && tap("调框") && waitFor("整张")) {
                    shot("S10", "frame-editor", "menu", darkToo = true)
                    back()
                }
            }
        }
        if (!menuOnly && !dark && selectedFrames.isEmpty() && openReview(photos, magnifier = true) && tap("调整边框，第 1 页") && waitFor("放大镜")) {
            shot("S10", "frame-editor", "dragging")
        }
    }

    // ----- 截图成册 ---------------------------------------------------------------------------------

    @Test
    fun confirmAndEdit() = confirmPhotos(false)

    @Test fun confirmAndEditDark() = confirmPhotos(true)

    private fun confirmPhotos(night: Boolean) = eachAppearance(night) {
        if (!openReview(makePhotos(broken = false)) || !tap("继续") || !waitFor("确认照片", 90)) return@eachAppearance
        SystemClock.sleep(2_000)
        shot("S03", "confirm-pages")
        if ((selectedFrames.isEmpty() || requested("S06", "page-editor", "default")) &&
            tap("编辑页面") && waitFor("应用", 30)) {
            SystemClock.sleep(2_000)
            shot("S06", "page-editor")
            if (!dark) {
                scroll(0.3f)
                shot("S06", "page-editor", "bottom")
            }
            tap("取消")
        }
        scroll()
        shot("S03", "confirm-pages", "bottom")
        // The normal tap waits 600 ms and then for the main queue to idle.
        // The three real pages can be written and the reader opened in that gap.
        var generate = reveal("生成") ?: return@eachAppearance
        while (!generate.isClickable) {
            generate = generate.parent ?: return@eachAppearance miss("生成", "no clickable parent")
        }
        if (!generate.isEnabled || !generate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return@eachAppearance miss("生成", "could not tap")
        }
        if (soon(3) { find("正在生成漫画") } == null) {
            return@eachAppearance miss("S02 生成中", "finished before it could be taken")
        }
        snap("S02", "working")
    }

    /** 放到哪里 is asked only when a screenshot comic is on the shelf already: one is made of iOS's drawn pictures. */
    @Test
    fun targetChoice() = eachAppearance {
        val names = (0 until 4).map { "IMG_%04d.PNG".format(100 + it) }
        serve(*names.mapIndexed { index, name -> sample(name, screenshot(index)) }.toTypedArray())
        launch()
        onActivity { main ->
            ViewModelProvider(main)[ScreenshotComicImportViewModel::class.java].begin(names.map(::fileUri))
        }
        if (!waitFor("确认截图", 60)) return@eachAppearance
        if (focusField("书名")) type("截图漫画 UI 测试")
        if (!tap("生成") || !closeReader() || !waitFor("书架")) return@eachAppearance
        val photos = makePhotos(broken = false)
        onActivity { ViewModelProvider(it)[PhotoScanViewModel::class.java].importDirectory(photos) }
        if (waitForPhotos() && tap("继续") && waitFor("放到哪里", 60)) shot("S01", "choose-target")
    }

    @Test
    fun readFailure() = eachAppearance {
        serve(sample("u6-broken.png", "not a picture".toByteArray()))
        launch()
        onActivity { main ->
            ViewModelProvider(main)[ScreenshotComicImportViewModel::class.java].begin(listOf(fileUri("u6-broken.png")))
        }
        if (waitFor("好", 40)) shot("S04", "read-failed")
    }

    // ----- helpers ---------------------------------------------------------------------------------

    private fun openAll(row: String): Boolean = tap(row) && waitFor("排序方式")

    /** 编辑书籍信息 from the home shelf's long press menu. */
    private fun openEditor(title: String): Boolean =
        longPress(title) { findStarting("$title，") } && tap("编辑书籍信息") && waitFor("保存")

    private fun longPress(what: String, read: () -> AccessibilityNodeInfo?): Boolean {
        var node = reveal(what, read)
        while (node != null && !node.isLongClickable) node = node.parent
        if (node?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) != true) {
            miss(what, "could not long press")
            return false
        }
        SystemClock.sleep(700)
        return true
    }

    private fun soon(seconds: Int, read: () -> AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val end = SystemClock.uptimeMillis() + seconds * 1000L
        while (true) {
            read()?.let { return it }
            if (SystemClock.uptimeMillis() > end) return null
            SystemClock.sleep(150)
        }
    }

    /** Whether a text or control beginning so is on screen. */
    private fun seen(what: String, start: String): Boolean {
        if (soon(20) { findStarting(start) } != null) return true
        miss(what, "not on screen")
        return false
    }

    private fun editable(): AccessibilityNodeInfo? = nodes.findNode { it.isEditable && it.isVisibleToUser }

    /** Taps the first text field on the page, so that the keyboard comes up. */
    private fun focusField(what: String): Boolean {
        val field = soon(8, ::editable)
        if (field == null) {
            miss(what, "no text field")
            return false
        }
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        SystemClock.sleep(1_200)
        return true
    }

    private fun type(value: String) {
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        if (editable()?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments) != true) {
            miss(value, "could not type")
        }
        SystemClock.sleep(800)
    }

    /** A still frame without the base's wait for the screen to settle, for what is up only for a moment. */
    private fun snap(id: String, name: String, state: String = "default") {
        if (!requested(id, name, state)) return
        if (dark && state != "default") return
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return miss(id, "screenshot unavailable")
        val output = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        File(output, "$id-${name}__$state${if (dark) "-dark" else ""}__android.png")
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun resumed(): Collection<Activity> =
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)

    private fun onActivity(body: (MainActivity) -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching { body(resumed().filterIsInstance<MainActivity>().first()) }
        }
        checkNotNull(result).getOrThrow()
        instrumentation.waitForIdleSync()
    }

    /** A new comic opens in its reader by itself. */
    private fun closeReader(): Boolean {
        repeat(120) {
            var closed = false
            instrumentation.runOnMainSync {
                resumed().filter { it !is MainActivity }.forEach {
                    it.finish()
                    closed = true
                }
            }
            if (closed) {
                SystemClock.sleep(1_000)
                return true
            }
            SystemClock.sleep(500)
        }
        miss("阅读器", "never opened")
        return false
    }

    // ----- files -----------------------------------------------------------------------------------

    private fun asset(name: String): ByteArray = instrumentation.context.assets.open("u6-home/$name").readBytes()

    private fun longText(): ByteArray = "雨がやんで、町の灯りが一つずつともった。\n".repeat(60_000).toByteArray()

    private fun sample(name: String, bytes: ByteArray) =
        ImportFixtureRegistry.Sample(name, ImportFixtureRegistry.BINARY) { bytes }

    private fun serve(vararg samples: ImportFixtureRegistry.Sample) {
        ImportFixtureRegistry.samples = samples.toList()
    }

    private fun fileUri(name: String): Uri = Uri.Builder().scheme("content")
        .authority(ImportFixtureRegistry.AUTHORITY).appendPath("file").appendPath(name).build()

    private fun treeUri(): Uri =
        DocumentsContract.buildTreeDocumentUri(ImportFixtureRegistry.AUTHORITY, ImportFixtureRegistry.TREE_ROOT)

    /** The folder 只看指定格式 lists, the same names iOS writes; Android sorts files newest first. */
    private fun folderTree(): List<ImportFixtureRegistry.TreeEntry> {
        val long = longText()
        fun file(path: String, order: Int, bytes: ByteArray) =
            ImportFixtureRegistry.TreeEntry("root/$path", 1_780_000_000_000L + order * 60_000L) { bytes }
        return listOf(
            file("01 雨上がりの駅.epub", 9, asset("text.epub")),
            file("02 坏文件.epub", 8, asset("broken.epub")),
            file("03 讲义.pdf", 7, "%PDF-1.4\n%%EOF\n".toByteArray()),
            file("04 笔记.txt", 6, "雨がやんだ。\n駅を出た。\n".toByteArray()),
            file("05 长文章.txt", 5, long),
            file("06 夏の画帖.epub", 4, asset("comic.epub")),
            ImportFixtureRegistry.TreeEntry("root/8 子文件夹", 0),
            file("8 子文件夹/夜の手紙.txt", 1, "夜の手紙を書いた。\n".toByteArray()),
            ImportFixtureRegistry.TreeEntry("root/9 空文件夹", 0),
        )
    }

    /**
     * The + of the page on show, 只看指定格式, then the list of the fixture folder: what 浏览文件夹 opens once a folder
     * was granted, without the system's folder picker.
     */
    private fun openFolder(shelf: LibraryShelfKind): Boolean {
        ImportFixtureRegistry.tree = folderTree()
        if (!tap(if (shelf == LibraryShelfKind.BOOKS) "导入电子书" else "导入漫画文件")) return false
        if (!tap("只看指定格式")) return false
        onActivity { main ->
            ViewModelProvider(main)[ImportFolderViewModel::class.java]
                .open(treeUri(), LibraryImportRequest(shelf, LibraryImportChoice.ALL))
        }
        return waitFor("01 雨上がりの駅.epub")
    }

    private fun addPickerAnswer(filter: IntentFilter, resultCode: Int, data: Intent) {
        monitors.forEach(instrumentation::removeMonitor)
        monitors.clear()
        monitors += instrumentation.addMonitor(filter, Instrumentation.ActivityResult(resultCode, data), true)
    }

    /** The next document pickers answer with [uris] instead of opening. */
    private fun answerDocumentPicker(vararg uris: Uri) {
        val data = Intent()
        if (uris.size == 1) data.data = uris[0]
        else data.clipData = ClipData.newRawUri("", uris[0]).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        val filter = IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply { addDataType("*/*") }
        addPickerAnswer(filter, Activity.RESULT_OK, data)
    }

    /** The folder picker closes at once, as if cancelled. */
    private fun answerFolderPicker() =
        addPickerAnswer(IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE), Activity.RESULT_CANCELED, Intent())

    // ----- pictures --------------------------------------------------------------------------------

    private fun png(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().also {
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        bitmap.recycle()
    }.toByteArray()

    /** iOS `ScreenshotComicUITest.drawPicture`: bars top and bottom, a balloon of hollow squares. */
    private fun screenshot(index: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(750, 1_334, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val fill = Paint()
        fill.color = Color.rgb(235, 235, 235)
        canvas.drawRect(0f, 0f, 750f, 44f, fill)
        fill.color = Color.BLACK
        canvas.drawRect(30f + index * 6, 14f, 70f + index * 6, 30f, fill)
        fill.color = Color.rgb(217, 217, 217)
        canvas.drawRect(0f, 1_254f, 750f, 1_334f, fill)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.BLACK
            strokeWidth = 5f
        }
        val balloon = RectF(150f + index * 24, 300f, 570f + index * 24, 940f)
        canvas.drawOval(balloon, line)
        for (column in 0 until 2) for (row in 0 until 5) {
            val x = balloon.centerX() + 8 - column * 68
            val y = balloon.top + 180 + row * 56
            canvas.drawRect(x, y, x + 39, y + 39, line)
        }
        line.strokeWidth = 3f
        canvas.drawRect(20f, 80f + index * 10, 730f, 1_180f + index * 10, line)
        return png(bitmap)
    }

    /**
     * The pictures iOS draws too: a printed page lying a little askew on a dark desk, photo-001.jpg to 003, and with
     * [broken] a fourth that cannot be read.
     */
    private fun makePhotos(broken: Boolean): File {
        val folder = File(instrumentation.targetContext.cacheDir, "u6-home-photos${if (broken) "-broken" else ""}")
        folder.deleteRecursively()
        check(folder.mkdirs())
        for (index in 0 until 3) {
            val bitmap = Bitmap.createBitmap(1_200, 900, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.scale(0.75f, 0.75f)
            canvas.drawColor(Color.rgb(54, 40, 32))
            canvas.translate(800f, 600f)
            canvas.rotate(index * 3f - 4f)
            canvas.scale(0.85f, 0.85f)
            canvas.translate(-450f, -600f)
            canvas.drawRect(0f, 0f, 900f, 1_200f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(248, 246, 238) })
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(25, 25, 28)
                textSize = 46f
            }
            for (row in 0 until 8) {
                canvas.drawText("${index + 1}．吾輩は猫である。名前はまだ無い。", 60f, 140f + row * 110, ink)
            }
            File(folder, "photo-%03d.jpg".format(index + 1)).outputStream()
                .use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bitmap.recycle()
        }
        if (broken) File(folder, "photo-004.jpg").writeText("not a picture")
        return folder
    }

    private fun openReview(photos: File, magnifier: Boolean = false): Boolean {
        launch()
        onActivity { main ->
            val model = ViewModelProvider(main)[PhotoScanViewModel::class.java]
            model.fixtureMagnifierOnFirstCorner = magnifier
            model.importDirectory(photos)
        }
        return waitForPhotos()
    }

    /** 继续 is enabled once every photo is made into a page. */
    private fun waitForPhotos(): Boolean {
        if (!waitFor("校对照片", 30)) return false
        val ready = soon(115) {
            var node = find("继续")
            while (node != null && !node.isClickable) node = node.parent
            node?.takeIf { it.isEnabled }
        }
        if (ready == null) {
            miss("校对照片", "photos not ready")
            return false
        }
        SystemClock.sleep(1_000)
        return true
    }
}
