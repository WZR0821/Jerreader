package com.jerreader.android.library

import android.content.ContentValues
import android.graphics.Rect
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.MainActivity
import com.jerreader.android.test.AccessibilityDriver
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Test

/** Only use the isolated emulator. Never select any document other than the four created here. */
class SystemPublicationPickerTest {
    @Test fun multipleDocumentsAreValidatedAndSummarizedOnShelf() = runBlocking<Unit> {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        val runner = InstrumentationRegistry.getInstrumentation()
        val app = runner.targetContext.applicationContext as JerreaderApplication
        val graph = app.graph
        check(graph.repository.observeBooks().first().isEmpty())
        val resolver = app.contentResolver
        val driver = AccessibilityDriver(runner, "publication-picker")
        val token = "QA" + UUID.randomUUID().toString().take(5)
        val samples = listOf(
            "A.txt" to "样本.txt", "B.pdf" to "冒充.pdf", "C.txt" to "样本.txt", "D.pdf" to "样本.pdf"
        ).associate { (name, fixture) -> token + name to checkNotNull(ImportFixtures.sample(fixture)).bytes() }
        val digests = samples.values.map { bytes ->
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }.toSet()
        val created = mutableMapOf<String, Uri>()
        try {
            for ((name, bytes) in samples) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, if (name.endsWith(".txt")) "text/plain" else "application/pdf")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
                created[name] = uri
                checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                with(driver) {
                    fun AccessibilityNodeInfo.file(name: String) =
                        packageName.toString().endsWith(".documentsui") && text?.toString() == name
                    // DocumentsUI handles long presses on the document list itself.
                    // Its accessible title may have no long-clickable ancestor.
                    suspend fun selectFixture(name: String, hold: Boolean) {
                        check(name in created)
                        val node = waitForNode("QA document") { it.isVisibleToUser && it.file(name) }
                        val bounds = Rect().also { node.getBoundsInScreen(it) }
                        check(!bounds.isEmpty)
                        // Use the system touch tool. A synthetic MotionEvent with an
                        // unspecified tool type can be ignored by the document list.
                        val x = bounds.centerX()
                        val y = bounds.centerY()
                        val gesture = if (hold) "swipe $x $y $x $y 1100" else "tap $x $y"
                        val fd = runner.uiAutomation.executeShellCommand("input touchscreen $gesture")
                        ParcelFileDescriptor.AutoCloseInputStream(fd).use {
                            val output = it.bufferedReader().readText()
                            check(output.isBlank()) { output }
                        }
                        delay(450)
                    }
                    for (round in 1..2) {
                        val addBook = waitForNode("import button") { it.says("导入电子书") || it.says("导入漫画文件") }
                        click(if (addBook.says("导入漫画文件")) "导入漫画文件" else "导入电子书")
                        waitForNode("import types") { it.says("先选择文件格式") }
                        val tab = waitForNode("import tab") { it.says("小说") }
                        if (generateSequence(tab) { it.parent }.take(3).none { it.isSelected }) click("小说")
                        waitForNode("book import") { it.says("选择文档的传输方式") }
                        waitForNode("formats") { it.says("先选择文件格式") }
                        val method = if (round == 1) "选择文档" else "兼容模式"
                        val card = waitForNode(method) { it.says(method) }
                        card.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                        delay(350)
                        capture("batch-entry-$round")
                        click(method)
                        waitForNode("first QA document") { it.file(samples.keys.first()) }
                        capture("batch-files-$round")
                        samples.keys.forEachIndexed { index, name ->
                            selectFixture(name, hold = index == 0)
                            if (index == 0) capture("batch-first-$round")
                        }
                        capture("batch-selected-$round")
                        click("picker confirm") {
                            it.packageName.toString().contains("documentsui") &&
                                (it.says("打开") || it.says("选择") || it.says("Open") || it.says("OPEN") ||
                                    it.viewIdResourceName?.endsWith(":id/action_menu_select") == true)
                        }
                        waitForNode("summary") { it.says("导入完成") }
                        val counts = if (round == 1) "成功 2 本，重复 1 本，失败 1 本。" else "成功 0 本，重复 3 本，失败 1 本。"
                        waitForNode(counts) { it.mentions(counts) }
                        capture("batch-summary-$round")
                        click("好")
                        waitForNode("shelf visible") { it.says("全部小说") }
                        val books = graph.repository.observeBooks().first()
                        check(books.map { it.sourceFormat }.sorted() == listOf("pdf", "txt"))
                        check(books.all { it.sourceFingerprint in digests })
                        capture("batch-shelf-$round")
                    }
                    for ((name, uri) in created) {
                        check(checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }.contentEquals(samples.getValue(name)))
                    }
                }
            }
        } finally {
            created.values.forEach { resolver.delete(it, null, null) }
            for (book in graph.repository.observeBooks().first()) {
                if (book.sourceFingerprint in digests) graph.bookService.delete(book.id)
            }
        }
    }
}
