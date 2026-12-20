package com.jerreader.android.library

import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
                    val page = if (comic) "漫画" else "书籍"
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
                    // After deleting the last book its shelf has no section header.
                    // Select the tab first, then wait for the populated destination.
                    val tab = see(page)
                    if (generateSequence(tab) { it.parent }.take(3).none { it.isSelected }) click(page)
                    see("所有$page")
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
                    enter("no-match-$tag")
                    gone(more)
                    enter(tag)
                    see(more)
                    capture("shelf-$i-search")
                    click("清除搜索")
                    gone("清除搜索")
                    click(more)
                    click("删除")
                    see("删除《" + book.title + "》？")
                    click("取消")
                    see(more)
                    check(graph.repository.book(id) != null)
                    click(more)
                    click("删除")
                    see("删除《" + book.title + "》？")
                    capture("shelf-$i-delete")
                    click("删除")
                    waitForState("deleted test import") { true.takeIf { graph.repository.book(id) == null } }
                    gone(more)
                }
            }
        } finally {
            for (id in created) if (graph.repository.book(id) != null) graph.bookService.delete(id)
        }
    }
}
