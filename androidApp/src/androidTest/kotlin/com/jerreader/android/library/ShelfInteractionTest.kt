package com.jerreader.android.library

import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.MainActivity
import com.jerreader.android.test.AccessibilityDriver
import com.jerreader.shared.library.LibraryImportOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Edit only books inserted here into an otherwise empty disposable shelf. */
class ShelfInteractionTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app get() = runner.targetContext.applicationContext as JerreaderApplication
    private val driver = AccessibilityDriver(runner, "shelf-edit")

    /** Record the actual MainActivity -> ReaderActivity handoff, using an
     * imported, immutable EPUB and the production Readium navigator. */
    @Test fun opensDeskThroughReaderActivity() = runBlocking<Unit> {
        val graph = app.graph
        check(graph.repository.observeBooks().first().isEmpty())
        ImportFixtures.install()
        val uri = Uri.parse("content://" + ImportFixtures.AUTHORITY + "/file/" + Uri.encode("样本.epub"))
        val added = graph.importService.importPublication(uri)
        check(added is LibraryImportOutcome.Imported)
        val volume = added.book
        val stored = graph.publicationStore.resolvePublication(volume.publicationFileName)
        val before = PublicationIntegrity.capture(stored)
        fun scale(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
            runner.uiAutomation.executeShellCommand("settings " + command)).bufferedReader().use { it.readText().trim() }
        val original = scale("get global animator_duration_scale")
        try {
            // Device validation disables this in the disposable QA overlay.
            // Enable property animations only for this recording.
            scale("put global animator_duration_scale 1")
            ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use {
                with(driver) {
                    waitForNode("home book") { it.says("开始读") }
                    capture("u3-before-reader")
                    for (phase in listOf("opening", "reopening")) {
                        val movie = com.jerreader.android.test.U0Movie("u3-" + phase, if (phase == "opening") 36 else 20)
                        try {
                            delay(1500)
                            // waitForMonitorWithTimeout unregisters the monitor. Each
                            // new Activity needs its own observer, including the reopen.
                            val monitor = runner.addMonitor(com.jerreader.android.reader.ReaderActivity::class.java.name, null, false)
                            val reader = try {
                                click("open the desk book") { it.says("接着读") || it.says("开始读") || it.says("打开") }
                                runner.waitForMonitorWithTimeout(monitor, 12000)
                                    as? com.jerreader.android.reader.ReaderActivity ?: fail("ReaderActivity missing for $phase")
                            } finally { runner.removeMonitor(monitor) }
                            try {
                                runner.runOnMainSync {
                                    val decor = reader.window.decorView as android.view.ViewGroup
                                    check((0 until decor.childCount).any {
                                        decor.getChildAt(it) is com.jerreader.android.ui.DeskTransition
                                    }) { "Missing desk overlay during $phase" }
                                }
                                kotlinx.coroutines.withTimeout(35000) {
                                    while (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                        reader.supportFragmentManager.fragments.any { fragment ->
                                            fragment is org.readium.r2.navigator.epub.EpubNavigatorFragment && fragment.view != null
                                        } && reader.findViewById<android.view.View>(com.jerreader.android.R.id.reader_loading)?.visibility ==
                                            android.view.View.GONE
                                    }) delay(100)
                                }
                                delay(900)
                                capture(if (phase == "opening") "u3-reader-ready" else "u3-reopen-ready")
                            } finally {
                                runner.runOnMainSync { reader.finish() }
                            }
                            waitForNode("desk restored") { it.says("接着读") || it.says("开始读") || it.says("打开") }
                            capture(if (phase == "opening") "u3-reader-closed" else "u3-reopen-closed")
                        } finally { movie.finish() }
                    }
                    exerciseEarlyReturns()
                }
            }
            check(PublicationIntegrity.isUnchanged(before))
        } finally {
            if (original == "null") scale("delete global animator_duration_scale")
            else if (original.toFloatOrNull() != null) scale("put global animator_duration_scale " + original)
            graph.bookService.delete(volume.id)
        }
    }

    private suspend fun exerciseEarlyReturns() = with(driver) {
        val lifecycle = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
        for (ms in listOf(100L, 200L, 400L)) {
            val requested = kotlinx.coroutines.CompletableDeferred<Pair<android.app.Activity, Boolean>>()
            val callback = androidx.test.runner.lifecycle.ActivityLifecycleCallback { activity, phase ->
                if (activity is com.jerreader.android.reader.ReaderActivity &&
                    phase == androidx.test.runner.lifecycle.Stage.RESUMED && !requested.isCompleted) {
                    val decor = activity.window.decorView as android.view.ViewGroup
                    decor.postDelayed({
                        val active = (0 until decor.childCount).any {
                            val layer = decor.getChildAt(it)
                            layer is com.jerreader.android.ui.DeskTransition && layer.visibility == android.view.View.VISIBLE
                        }
                        requested.complete(activity to active)
                        activity.finish()
                    }, ms)
                }
            }
            runner.runOnMainSync { lifecycle.addLifecycleCallback(callback) }
            try {
                click("desk primary") { it.says("接着读") || it.says("开始读") || it.says("打开") }
                val (activity, active) = kotlinx.coroutines.withTimeout(15000) { requested.await() }
                check(active) { "Expected the real page overlay at $ms ms" }
                kotlinx.coroutines.withTimeout(15000) {
                    while (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { activity.isDestroyed }) delay(50)
                }
                waitForNode("desk after $ms ms interruption") { it.says("接着读") || it.says("开始读") || it.says("打开") }
                capture("u3-close-$ms")
            } finally {
                runner.runOnMainSync { lifecycle.removeLifecycleCallback(callback) }
            }
        }
    }

    @Test fun shelvesApplyTagsAndDeleteOnlyAfterConfirmation() = runBlocking<Unit> {
        val graph = app.graph
        check(graph.repository.observeBooks().first().isEmpty()) { "This test requires a clean QA library." }
        ImportFixtures.install()
        val created = mutableListOf<String>()
        try {
            for (kind in listOf("txt", "cbz")) {
                val uri = Uri.parse("content://" + ImportFixtures.AUTHORITY + "/file/" + Uri.encode("样本.$kind"))
                val added = graph.importService.importPublication(uri)
                check(added is LibraryImportOutcome.Imported)
                created.add(added.book.id)
            }
            val intent = Intent(app, MainActivity::class.java)
            ActivityScenario.launch<MainActivity>(intent).use {
                for ((i, id) in created.withIndex()) with(driver) {
                    val comic = i == 1
                    val page = if (comic) "漫画" else "小说"
                    val book = checkNotNull(graph.repository.book(id))
                    val more = book.title + "的更多操作"
                    val tag = if (comic) "QAcomic" else "QAbook"
                    suspend fun see(label: String) = waitForNode(label) { it.says(label) }
                    suspend fun gone(label: String) = waitForGone(label) { it.says(label) }
                    suspend fun toggle(label: String, enabled: Boolean) {
                        // Text and switch have the same spoken label. The sheet
                        // also accepts a click, but only the switch changes state.
                        click(label) { it.contentDescription?.toString() == label }
                        val marker = when (label) {
                            "修改文件夹" -> "新文件夹；留空可移出文件夹"
                            "修改系列" -> "系列；留空可清除"
                            "修改语言" -> "语言"
                            else -> "标签，用逗号分隔"
                        }
                        if (enabled) see(marker) else gone(marker)
                    }
                    suspend fun enter(text: String) {
                        val field = waitForNode("editable field") { it.isEditable && it.isVisibleToUser }
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                        }
                        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
                        waitForNode("updated text") { it.isEditable && it.text?.toString() == text }
                        delay(400)
                    }
                    suspend fun batch() {
                        click("书架更多操作")
                        click("批量整理$page")
                        see("已选择 0 本")
                        click("全选")
                        see("已选择 1 本")
                        click("取消全选")
                        see("已选择 0 本")
                        click(book.title)
                        see("已选择 1 本")
                    }
                    see("书架更多操作")
                    click("全部$page")
                    see("返回书架")
                    see(more)
                    capture("shelf-$i-default")
                    click(more)
                    click("编辑书籍信息")
                    see("管理书籍")
                    click("取消")
                    gone("管理书籍")
                    batch()
                    for (field in listOf("修改文件夹", "修改系列", "修改语言")) {
                        toggle(field, true)
                        capture("shelf-$i-field-" + field)
                        toggle(field, false)
                    }
                    toggle("追加标签", true)
                    enter("discarded")
                    click("取消")
                    gone("批量整理")
                    check(graph.repository.book(id)?.tags == book.tags)
                    batch()
                    toggle("追加标签", true)
                    enter(tag)
                    capture("shelf-$i-before-apply")
                    click("应用")
                    gone("批量整理")
                    waitForState("one stored tag") { graph.repository.book(id)?.takeIf { b -> b.tags.count { it == tag } == 1 } }
                    // The grid reveals search when pulled down from the first row.
                    see("排序方式")
                    val area = Rect().also { runner.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
                    val x = area.centerX()
                    val from = area.top + area.height() * 27 / 100
                    val to = area.top + area.height() * 53 / 100
                    val swipe = runner.uiAutomation.executeShellCommand("input touchscreen swipe $x $from $x $to 420")
                    ParcelFileDescriptor.AutoCloseInputStream(swipe).bufferedReader().use { check(it.readText().isBlank()) }
                    val search = waitForNode("grid search") { it.isEditable && it.isVisibleToUser }
                    search.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    search.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    see("取消搜索")
                    enter("no-match-$tag")
                    gone(more)
                    enter(tag)
                    see(more)
                    capture("shelf-$i-search")
                    click("清除搜索")
                    gone("清除搜索")
                    click("取消搜索")
                    see("排序方式")
                    click(more)
                    click("删除")
                    see("删除《" + book.title + "》？")
                    runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    gone("删除《" + book.title + "》？")
                    see(more)
                    check(graph.repository.book(id) != null)
                    click(more)
                    click("删除")
                    see("删除《" + book.title + "》？")
                    capture("shelf-$i-delete")
                    click("删除本地副本")
                    waitForState("deleted test import") { true.takeIf { graph.repository.book(id) == null } }
                    gone(more)
                    click("返回书架")
                    see("全部$page")
                }
            }
        } finally {
            for (id in created) if (graph.repository.book(id) != null) graph.bookService.delete(id)
        }
    }
}
