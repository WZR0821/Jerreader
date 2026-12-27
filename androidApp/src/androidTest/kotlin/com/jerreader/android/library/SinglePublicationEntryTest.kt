package com.jerreader.android.library

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.MainActivity
import com.jerreader.android.comic.ComicReaderActivity
import com.jerreader.android.reader.ReaderActivity
import com.jerreader.android.test.AccessibilityDriver
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Test

/** Isolated emulator only. Select only the exact temporary name we just inserted. */
class SinglePublicationEntryTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app = runner.targetContext.applicationContext as JerreaderApplication
    private val graph = app.graph
    private val ui = AccessibilityDriver(runner, "single-entry")
    private val token = "QA" + UUID.randomUUID().toString().take(6)
    private val owned = mutableSetOf<String>()

    private fun digest(data: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private suspend fun withSample(fixture: String, content: suspend (String, Uri, String) -> Unit) {
        val bytes = checkNotNull(ImportFixtures.sample(fixture)).bytes()
        val ext = fixture.substringAfterLast('.')
        val name = "$token.$ext"
        val hash = digest(bytes)
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, when (ext) {
                "epub" -> "application/epub+zip"
                "pdf" -> "application/pdf"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "cbz" -> "application/vnd.comicbook+zip"
                else -> "text/plain"
            })
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
            fun snapshot(): Pair<String, Long> {
                val date = MediaStore.MediaColumns.DATE_MODIFIED
                val column = MediaStore.MediaColumns.DISPLAY_NAME
                val modified = checkNotNull(resolver.query(uri, arrayOf(column, date), null, null, null)).use {
                    check(it.moveToFirst())
                    check(it.getString(0) == name) { "Unexpected test file extension: " + it.getString(0).substringAfterLast('.') }
                    it.getLong(1)
                }
                return checkNotNull(resolver.openInputStream(uri)).use { digest(it.readBytes()) } to modified
            }
            val before = snapshot()
            check(before.first == hash)
            owned += hash
            val staging = File(app.filesDir, "publication-staging")
            fun pending() = staging.walkTopDown().filter { it.isFile }.map { it.relativeTo(staging).path }.toSet()
            val initial = pending()
            content(name, uri, hash)
            check(initial == pending())
            check(snapshot() == before)
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    private suspend fun pick(name: String, comic: Boolean, tag: String, cancel: Boolean = false) = with(ui) {
        val shelf = if (comic) "漫画" else "小说"
        val addBook = waitForNode("import button") { it.says("导入电子书") || it.says("导入漫画文件") }
        click(if (addBook.says("导入漫画文件")) "导入漫画文件" else "导入电子书")
        waitForNode("import types") { it.says("先选择文件格式") }
        val tab = waitForNode("import tab") { it.says(shelf) }
        if (generateSequence(tab) { it.parent }.take(3).none { it.isSelected }) click(shelf)
        val open = if (comic) "兼容模式" else "选择文档"
        val method = waitForNode("select") { it.says(open) }
        method.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
        delay(400)
        click(open)
        val item = waitForNode("temporary sample") {
            it.packageName.toString().endsWith(".documentsui") && it.text?.toString() == name && it.isVisibleToUser
        }
        capture("entry-$tag-system")
        if (cancel) {
            check(runner.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
            // DocumentsUI cancels only the picker. The format sheet stays
            // open so the user can change the method without starting over.
            waitForNode("return to import options") { it.says("先选择文件格式") }
            capture("entry-$tag-options")
            click("取消")
            waitForGone("import options") { it.says("先选择文件格式") }
            waitForNode("return to shelf") { it.says("导入电子书") }
            capture("entry-$tag-back")
        } else {
            val rect = Rect().also { item.getBoundsInScreen(it) }
            check(!rect.isEmpty)
            val fd = runner.uiAutomation.executeShellCommand("input touchscreen tap ${rect.centerX()} ${rect.centerY()}")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { check(it.bufferedReader().readText().isBlank()) }
        }
        Unit
    }

    private suspend fun pickedBook(name: String, tag: String, hash: String, format: String, count: Int) {
        val before = graph.repository.observeBooks().first()
        val existing = before.singleOrNull { it.sourceFingerprint == hash }
        check(before.size == count - if (existing == null) 1 else 0)
        val stored = existing?.let {
            PublicationIntegrity.capture(graph.publicationStore.resolvePublication(it.publicationFileName))
        }
        opened(tag, hash, format, count) { monitor ->
            pick(name, format == "comic", tag)
            with(ui) {
                val title = if (existing == null) "导入成功" else "无法导入文档"
                waitForNode("import result") { it.says(title) }
                val books = graph.repository.observeBooks().first()
                check(books.size == count)
                val book = books.single { it.sourceFingerprint == hash }
                check(book.sourceFormat == format)
                val message = if (existing == null) {
                    check(book.lastOpenedAtEpochMillis == null)
                    val kind = if (format == "comic") "漫画" else format.uppercase()
                    "《${book.title}》已作为 $kind 加入书架。"
                } else {
                    check(book.id == existing.id && book.publicationFileName == existing.publicationFileName)
                    check(PublicationIntegrity.isUnchanged(checkNotNull(stored)))
                    "这本电子书已经在书架中，无需重复导入。"
                }
                waitForNode("import result detail") { it.says(message) }
                capture("entry-$tag-notice")
                click("好")
                waitForGone("import result") { it.says(title) }
                // Files with the same name can share a title. Only the new copy is unread.
                fun spine(node: AccessibilityNodeInfo): Boolean {
                    val label = node.contentDescription?.toString() ?: return false
                    return label.startsWith(book.title + "，") &&
                        (existing != null || label.endsWith("，还没读")) && node.isClickable
                }
                // The only book goes straight to the desk. Its row shows the import
                // tile instead of a spine, including when it is the sole comic.
                if (count > 1) {
                    val binding = waitForNode("imported book on shelf", ::spine)
                    val onDesk = binding.actionList.any {
                        it.id == AccessibilityNodeInfo.ACTION_CLICK && it.label?.toString() == "打开"
                    }
                    if (!onDesk) click("put imported book on desk", ::spine)
                }
                waitForNode("imported title on desk") { it.isVisibleToUser && it.says(book.title) }
                fun ready(node: AccessibilityNodeInfo) = node.isVisibleToUser &&
                    (node.says("开始读") || (existing != null && (node.says("接着读") || node.says("打开"))))
                waitForNode("imported book ready to open", ::ready)
                check(monitor.hits == 0) { "Picking a file must not open the reader" }
                click("open imported book", ::ready)
            }
        }
    }

    private suspend fun opened(
        tag: String, hash: String, format: String, count: Int,
        enter: suspend (android.app.Instrumentation.ActivityMonitor) -> Unit
    ) {
        val comic = format == "comic"
        val target = if (comic) ComicReaderActivity::class.java else ReaderActivity::class.java
        val monitor = runner.addMonitor(target.name, null, false)
        try {
            enter(monitor)
            val reader: Activity = checkNotNull(runner.waitForMonitorWithTimeout(monitor, 35_000))
            check(target.isInstance(reader))
            val books = graph.repository.observeBooks().first()
            check(books.size == count)
            val book = books.single { it.sourceFingerprint == hash }
            check(book.sourceFormat == format && book.title.isNotBlank())
            val idKey = if (comic) ComicReaderActivity.EXTRA_BOOK_ID else ReaderActivity.EXTRA_BOOK_ID
            check(reader.intent.getStringExtra(idKey) == book.id)
            val original = PublicationIntegrity.capture(graph.publicationStore.resolvePublication(book.publicationFileName))
            check(original.sha256 == book.fingerprint)
            check(original.byteCount == book.fileSize)
            delay(3_500)
            ui.capture("entry-$tag-reader")
            check(!reader.isFinishing && !reader.isDestroyed)
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            ui.waitForNode("shelf") { with(ui) { it.says(if (comic) "导入漫画文件" else "导入电子书") } }
            ui.capture("entry-$tag-shelf")
            check(PublicationIntegrity.isUnchanged(original))
            check(graph.repository.observeBooks().first().map { it.id }.toSet() == books.map { it.id }.toSet())
            File(app.getExternalFilesDir(null), "learning-ui/entry-$tag.tsv").writeText(
                listOf(format, count, book.title, hash, original.sha256, original.lastModified, original.byteCount)
                    .joinToString("\t") + "\n"
            )
        } finally {
            runner.removeMonitor(monitor)
        }
    }

    private fun isolated(test: suspend (ActivityScenario<MainActivity>) -> Unit) = runBlocking<Unit> {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        check(graph.repository.observeBooks().first().isEmpty())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { test(it) }
        } finally {
            for (book in graph.repository.observeBooks().first()) {
                if (book.sourceFingerprint in owned) graph.bookService.delete(book.id)
            }
        }
    }

    @Test fun selectOneFileThenRepeatAndReuseItsName() = isolated {
        withSample("样本.epub") { name, _, hash ->
            pick(name, false, "cancel", cancel = true)
            check(graph.repository.observeBooks().first().isEmpty())
            pickedBook(name, "epub", hash, "epub", 1)
            pickedBook(name, "repeat", hash, "epub", 1)
        }
        for ((index, file) in listOf("新书.epub", "样本.pdf", "样本.txt", "样本.docx", "样本.cbz").withIndex()) {
            withSample(file) { name, _, hash ->
                val ext = file.substringAfterLast('.')
                val tag = if (index == 0) "same-name" else ext
                pickedBook(name, tag, hash, if (ext == "cbz") "comic" else ext, index + 2)
            }
        }
    }

    @Test fun viewIntentRejectsMislabeledZipAndReopensExistingFiles() = isolated { scenario ->
        fun handOver(uri: Uri) {
            scenario.onActivity { activity ->
                activity.startActivity(Intent(Intent.ACTION_VIEW, uri, activity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
        withSample("冒充.epub") { _, uri, _ ->
            handOver(uri)
            ui.waitForNode("import failure") { with(ui) { it.says("无法导入文档") } }
            ui.waitForNode("EPUB mismatch") { with(ui) { it.mentions("这不是 EPUB 文件") } }
            ui.capture("entry-view-invalid")
            check(graph.repository.observeBooks().first().isEmpty())
            ui.click("好")
            ui.waitForGone("import failure") { with(ui) { it.says("无法导入文档") } }
        }
        for ((index, ext) in listOf("epub", "pdf").withIndex()) {
            withSample("样本.$ext") { _, uri, hash ->
                opened("view-$ext", hash, ext, index + 1) { handOver(uri) }
                opened("view-$ext-repeat", hash, ext, index + 1) { handOver(uri) }
                // The URI is still valid. A recreated shelf must neither
                // reimport it nor navigate back into the reader.
                val unexpected = runner.addMonitor(ReaderActivity::class.java.name, null, false)
                try {
                    scenario.recreate()
                    ui.waitForNode("recreated shelf") { with(ui) { it.says("导入电子书") } }
                    check(runner.waitForMonitorWithTimeout(unexpected, 5000) == null)
                    check(graph.repository.observeBooks().first().size == index + 1)
                    ui.capture("entry-view-$ext-recreated")
                } finally {
                    runner.removeMonitor(unexpected)
                }
            }
        }
    }
}
