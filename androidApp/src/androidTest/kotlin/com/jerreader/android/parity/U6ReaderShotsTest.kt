package com.jerreader.android.parity

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import com.github.barteksc.pdfviewer.PDFView
import com.jerreader.android.comic.ComicReaderActivity
import com.jerreader.android.reader.ReaderActivity
import com.jerreader.android.translation.AIProviderSettings
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderTapArbitration
import com.jerreader.shared.library.ReaderTextOrientation
import com.jerreader.shared.library.ReaderThemeOption
import com.jerreader.shared.translation.AIActionRequest
import com.jerreader.shared.translation.AIActionResult
import com.jerreader.shared.translation.AIReadingActionService
import com.jerreader.shared.translation.AIReadingLensMode
import com.jerreader.shared.translation.ContextExplanationRequest
import com.jerreader.shared.translation.ContextExplanationResult
import com.jerreader.shared.translation.MockPageTranslationService
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.translation.StreamingContextExplanationService
import com.jerreader.shared.translation.StreamingTranslationService
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.After
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.pdf.PdfNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

private const val FIRST = "春の朝"
private const val SECOND = "図書館の扉"

private enum class U6ReaderAnswer { NORMAL, LONG, LOADING, FAIL, CREDITED, INK }

/** The offline answers iOS's debug services give (shared/parity/u6-reader-books.json). */
private class U6ReaderService(private val fixture: JSONObject, private val answer: U6ReaderAnswer) :
    StreamingTranslationService, StreamingContextExplanationService, AIReadingActionService {
    override val identifier: String = "u6-reader"
    @Volatile var requestedText: String? = null
        private set

    private suspend fun gate() {
        if (answer == U6ReaderAnswer.LOADING) awaitCancellation()
        if (answer == U6ReaderAnswer.FAIL) throw TranslationFailure.ServiceUnavailable
    }

    private fun translationText(): String {
        val text = fixture.getString("translation")
        return if (answer != U6ReaderAnswer.LONG) text
        else text + fixture.getString("longSentence").repeat(fixture.getInt("longRepeat"))
    }

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        requestedText = request.text
        gate()
        return TranslationResult(
            translatedText = translationText(), sourceLanguage = request.sourceLanguage ?: LanguageCode.JAPANESE,
            targetLanguage = request.targetLanguage, providerIdentifier = identifier,
            answerSource = if (answer == U6ReaderAnswer.CREDITED)
                com.jerreader.shared.translation.AIAnswerSource("Mock", isAIModel = true) else null
        )
    }

    override suspend fun translateStreaming(request: TranslationRequest, onPartial: (String) -> Unit): TranslationResult {
        if (answer == U6ReaderAnswer.INK) {
            kotlinx.coroutines.delay(800)
            onPartial(translationText().take(13))
            kotlinx.coroutines.delay(320)
        }
        return translate(request)
    }

    override suspend fun explain(request: ContextExplanationRequest): ContextExplanationResult {
        gate()
        val key = when (request.lens?.mode) {
            AIReadingLensMode.COMPREHENSION -> "comprehension"
            AIReadingLensMode.REFERENCE -> "reference"
            else -> "grammar"
        }
        return ContextExplanationResult(
            explanation = fixture.getString(key).replace("%s", request.focusedText.trim()),
            providerIdentifier = identifier
        )
    }

    override suspend fun explainStreaming(request: ContextExplanationRequest, onPartial: (String) -> Unit) =
        explain(request)

    override suspend fun perform(request: AIActionRequest, onPartial: (String) -> Unit): AIActionResult {
        gate()
        return AIActionResult(translationText())
    }
}

/**
 * 3.0.0 U6 page-by-page pictures of the reader (the lists out/reader*&#47;清单.md, numbers with a D in front). iOS's twin is
 * JerreaderUITests/U6ReaderShotsUITests.swift; both open the books of shared/parity/u6-reader-books.json and take the
 * frames under the same names. The books are imported into the test's own graph; every answer is offline.
 */
@OptIn(ExperimentalReadiumApi::class)
class U6ReaderShotsTest : U6ShotsCase() {
    private enum class Book { TEXT, VERTICAL, LONG, COMIC, COMIC_CHINESE, PDF_TEXT, PDF_SCAN }

    private val fixture by lazy {
        JSONObject(instrumentation.context.assets.open("u6-reader-books.json").bufferedReader().readText())
    }
    private val automation get() = instrumentation.uiAutomation
    private val density get() = instrumentation.targetContext.resources.displayMetrics.density
    private val screen get() = instrumentation.targetContext.resources.displayMetrics
    private val sources get() = File(instrumentation.targetContext.cacheDir, "u6-reader-books").apply { mkdirs() }

    private var reader: ActivityScenario<ReaderActivity>? = null
    private var comic: ActivityScenario<ComicReaderActivity>? = null
    private var activity: ReaderActivity? = null
    private lateinit var answerService: U6ReaderService
    private val readerPrefs by lazy { instrumentation.targetContext.getSharedPreferences("reader.surface", 0) }
    private var originalEffect: Int? = null

    @org.junit.Before fun setStandardPageTurn() {
        originalEffect = readerPrefs.all["turnEffect"] as? Int
        readerPrefs.edit().putInt("turnEffect", 1).commit()
    }

    /** Runs before the base's restore, which closes the database these screens read. */
    @After
    fun closeReader() {
        try {
            leave()
            sources.deleteRecursively()
        } finally {
            val edit = readerPrefs.edit()
            originalEffect?.let { edit.putInt("turnEffect", it) } ?: edit.remove("turnEffect")
            edit.commit()
        }
    }

    private var onClosed: (() -> Unit)? = null

    private fun markUnchanged(source: File, stored: File) {
        fun stamp(file: File) = com.jerreader.android.library.PublicationIntegrity.capture(file) to
            if (android.os.Build.VERSION.SDK_INT >= 26) java.nio.file.Files.getLastModifiedTime(file.toPath()) else null
        val before = listOf(stamp(source), stamp(stored))
        onClosed = {
            check(before == listOf(stamp(source), stamp(stored))) { "书签或译文操作改写了原件或书库文件" }
            println("U6 publication unchanged: "+stored.extension+" "+before.last().first.sha256)
        }
    }

    private fun leave() {
        reader?.close()
        reader = null
        comic?.close()
        comic = null
        activity = null
        val verify = onClosed
        onClosed = null
        verify?.invoke()
    }

    // ----- opening ---------------------------------------------------------------------------------

    private fun open(
        book: Book, quick: Boolean = true, answer: U6ReaderAnswer = U6ReaderAnswer.NORMAL, keyless: Boolean = false, slowPages: Boolean = false,
        encounter: Boolean = false, models: Boolean = false, theme: String? = null, verifyImmutable: Boolean = theme != null
    ) {
        leave()
        var bookId = ""
        val source = write(book, encounter)
        launch {
            if (theme != null) appSettings.updateTheme(com.jerreader.android.settings.AppThemeChoice.valueOf(theme.uppercase()))
            if (models) translationSettings.updateProviderMode(com.jerreader.shared.translation.TranslationProviderMode.DIRECT_API)
            if (encounter) translationSettings.updateSourceChoice(
                com.jerreader.shared.translation.TranslationSourceChoice.JAPANESE
            )
            translationSettings.updateQuickTranslationEnabled(quick)
            translationSettings.updateQuickTranslationUnit(QuickTranslationUnit.SENTENCE)
            translationSettings.updateDisablesTapPageTurns(true)
            translationSettings.updateWindowOutsideTap(ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY)
            if (keyless) translationSettings.changeProviders { AIProviderSettings("", emptyList()) }
            appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            appSettings.updateReaderAppearance(
                appSettings.preferences.value.defaultReaderAppearance.copy(
                    theme = if (dark) ReaderThemeOption.DARK else ReaderThemeOption.LIGHT,
                    scroll = false,
                    orientation = if (book == Book.VERTICAL) ReaderTextOrientation.VERTICAL
                    else ReaderTextOrientation.PUBLICATION
                )
            )
            answerService = U6ReaderService(fixture, answer)
            translationService = answerService
            pageTranslationService = MockPageTranslationService(
                streams = slowPages, pieceDelayMillis = if (slowPages) 2_000L else 80L
            )
            val imported = importService.importPublication(Uri.fromFile(source)).book
            bookId = imported.id
            if (verifyImmutable) markUnchanged(source, publicationStore.resolvePublication(imported.publicationFileName))
        }
        val context = instrumentation.targetContext
        if (book == Book.COMIC || book == Book.COMIC_CHINESE) {
            comic = ActivityScenario.launch<ComicReaderActivity>(
                Intent(context, ComicReaderActivity::class.java).putExtra(ComicReaderActivity.EXTRA_BOOK_ID, bookId)
            )
            see("整页翻译", 30)
            SystemClock.sleep(3_000)
        } else {
            reader = ActivityScenario.launch<ReaderActivity>(
                Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, bookId)
            )
            see("阅读设置", 30)
            reader?.onActivity { activity = it }
            if (book == Book.PDF_TEXT || book == Book.PDF_SCAN) waitForPdf()
            // The page-turn protection window of the tap rules has to run out.
            SystemClock.sleep(3_000)
        }
    }

    private fun write(book: Book, encounter: Boolean): File = when (book) {
        Book.TEXT, Book.VERTICAL -> File(sources, fixture.getJSONObject("textBook").getString("file")).apply {
            val body = fixture.getJSONObject("textBook").getString("body")
            writeText(if (encounter) body.replace(SECOND, "図書館\n" + SECOND) else body)
        }
        Book.LONG -> {
            val row = fixture.getJSONObject("longBook")
            val head = row.getJSONArray("head").strings()
            val lines = (1..row.getInt("count")).map { row.getString("line").replace("%d", "$it") }
            File(sources, row.getString("file")).apply { writeText((head + lines).joinToString("\n\n")) }
        }
        Book.COMIC -> writeComic(fixture.getJSONObject("comic").getString("reading"))
        Book.COMIC_CHINESE -> writeComic(fixture.getJSONObject("comic").getString("chineseReading"))
        Book.PDF_TEXT -> writePdf(scanned = false)
        Book.PDF_SCAN -> writePdf(scanned = true)
    }

    /**
     * iOS's comic page: two balloons on white. iOS draws hollow squares and reads them with a scripted recognizer;
     * here the real one reads, so the same words are written where the squares are.
     */
    private fun writeComic(words: String): File {
        val spec = fixture.getJSONObject("comic")
        val bitmap = Bitmap.createBitmap(spec.getInt("width"), spec.getInt("height"), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            color = Color.BLACK
        }
        val balloons = spec.getJSONArray("balloons")
        for (index in 0 until balloons.length()) {
            val box = balloons.getJSONArray(index)
            val left = box.getDouble(0).toFloat()
            val top = box.getDouble(1).toFloat()
            canvas.drawOval(
                RectF(left, top, left + box.getDouble(2).toFloat(), top + box.getDouble(3).toFloat()), outline
            )
        }
        val cell = spec.getInt("cell")
        val lettering = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 44f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val columns = spec.getJSONArray("columns")
        for (index in 0 until columns.length()) {
            val at = columns.getJSONArray(index)
            words.forEachIndexed { row, character ->
                canvas.drawText(
                    character.toString(), at.getDouble(0).toFloat() + 22f, at.getDouble(1).toFloat() + row * cell + 38f, lettering
                )
            }
        }
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        val file = File(sources, spec.getString("file"))
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("page_01.png"))
            zip.write(png)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("ComicInfo.xml"))
            val title = spec.getString("file").substringBeforeLast('.')
            val language = if (words == spec.getString("chineseReading")) "zh" else "ja"
            zip.write(
                """<?xml version="1.0" encoding="utf-8"?><ComicInfo><Title>$title</Title><LanguageISO>$language</LanguageISO></ComicInfo>"""
                    .encodeToByteArray()
            )
            zip.closeEntry()
        }
        return file
    }

    private fun writePdf(scanned: Boolean): File {
        val spec = fixture.getJSONObject("pdf")
        val width = spec.getInt("width")
        val height = spec.getInt("height")
        val size = spec.getDouble("fontSize").toFloat()
        val lines = spec.getJSONArray("lines").strings()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = size
        }
        fun draw(canvas: Canvas) = lines.forEachIndexed { index, line ->
            // iOS places a line by its top, Android by its baseline.
            val baseline = spec.getDouble("top") + index * spec.getDouble("lineHeight") + size
            canvas.drawText(line, spec.getDouble("left").toFloat(), baseline.toFloat(), paint)
        }
        val folder = File(sources, if (scanned) "scan" else "text").apply { mkdirs() }
        val file = File(folder, spec.getString("file"))
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, 1).create())
            if (scanned) {
                val picture = Bitmap.createBitmap(width * 3, height * 3, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(picture)
                canvas.drawColor(Color.WHITE)
                canvas.scale(3f, 3f)
                draw(canvas)
                page.canvas.drawBitmap(picture, null, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
                picture.recycle()
            } else {
                draw(page.canvas)
            }
            document.finishPage(page)
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return file
    }

    // ----- finding in every window (cards, menus and pills are windows of their own) ---------------

    private fun nodes(): List<AccessibilityNodeInfo> {
        if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
        runCatching {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
        }
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            if (node.isVisibleToUser) found += node
            for (index in 0 until node.childCount) visit(node.getChild(index))
        }
        val roots = automation.windows.mapNotNull { it.root }
        if (roots.isEmpty()) visit(automation.rootInActiveWindow) else roots.forEach(::visit)
        return found
    }

    private fun AccessibilityNodeInfo.reads(label: String): Boolean =
        text?.toString()?.lineSequence()?.any { it.trim() == label } == true || contentDescription?.toString() == label

    private fun AccessibilityNodeInfo.begins(prefix: String): Boolean =
        text?.toString()?.startsWith(prefix) == true || contentDescription?.toString()?.startsWith(prefix) == true

    private fun poll(seconds: Int, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val end = SystemClock.uptimeMillis() + seconds * 1000L
        while (true) {
            instrumentation.waitForIdleSync()
            nodes().firstOrNull(matches)?.let { return it }
            if (SystemClock.uptimeMillis() > end) return null
            SystemClock.sleep(250)
        }
    }

    private fun see(label: String, seconds: Int = 10): AccessibilityNodeInfo? =
        poll(seconds) { it.reads(label) }.also { if (it == null) miss(label, "not on screen") }

    private fun there(label: String, seconds: Int = 3): Boolean = poll(seconds) { it.reads(label) } != null

    private fun click(node: AccessibilityNodeInfo, what: String): Boolean {
        var item: AccessibilityNodeInfo? = node
        while (item != null && !item.isClickable) item = item.parent
        if (item?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) {
            miss(what, "could not tap")
            return false
        }
        SystemClock.sleep(900)
        instrumentation.waitForIdleSync()
        return true
    }

    private fun press(label: String, seconds: Int = 8): Boolean = see(label, seconds)?.let { click(it, label) } == true

    private fun pressStarting(prefix: String, seconds: Int = 8): Boolean {
        val node = poll(seconds) { it.begins(prefix) && it.isClickable } ?: poll(1) { it.begins(prefix) }
        if (node == null) {
            miss(prefix, "not on screen")
            return false
        }
        return click(node, prefix)
    }

    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

    private fun type(value: String): Boolean {
        val field = poll(8) { it.isEditable }
        if (field == null) {
            miss("text field", "not on screen")
            return false
        }
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        SystemClock.sleep(800)
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        val editable = poll(3) { it.isEditable } ?: field
        if (!editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
            miss("text field", "could not type")
            return false
        }
        SystemClock.sleep(800)
        return true
    }

    /** The 搜索 beside the field, not the tab of the same name. */
    private fun submitSearch() {
        val field = poll(3) { it.isEditable } ?: return miss("search", "no field")
        val row = bounds(field).centerY()
        val button = nodes().firstOrNull {
            !it.isEditable && it.reads("搜索") && kotlin.math.abs(bounds(it).centerY() - row) < 30 * density
        } ?: return miss("search", "no button beside the field")
        click(button, "搜索")
    }

    // ----- touches ---------------------------------------------------------------------------------

    private fun touch(action: Int, point: PointF, down: Long) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
    }

    private fun tapAt(point: PointF, held: Long = 60) {
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, point, down)
        SystemClock.sleep(held)
        touch(MotionEvent.ACTION_UP, point, down)
        instrumentation.waitForIdleSync()
    }

    private fun longPressAt(point: PointF) = tapAt(point, held = 1_200)

    /** Puts a finger down at [from] and moves it to [to]; [during] runs before it lifts. */
    private fun drag(from: PointF, to: PointF, during: () -> Unit = {}) {
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, from, down)
        for (step in 1..12) {
            SystemClock.sleep(40)
            touch(MotionEvent.ACTION_MOVE, PointF(from.x + (to.x - from.x) * step / 12, from.y + (to.y - from.y) * step / 12), down)
        }
        SystemClock.sleep(350)
        during()
        touch(MotionEvent.ACTION_UP, to, down)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(900)
    }

    // ----- the EPUB page ---------------------------------------------------------------------------

    private fun navigator(activity: ReaderActivity): EpubNavigatorFragment? =
        activity.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().firstOrNull { it.view != null }

    private fun webView(activity: ReaderActivity): WebView? {
        val found = mutableListOf<WebView>()
        fun visit(view: View) {
            if (view is WebView) found += view
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        navigator(activity)?.publicationView?.let(::visit)
        val rect = Rect()
        return found.filter { it.isShown && it.getGlobalVisibleRect(rect) }
            .maxByOrNull { if (it.getGlobalVisibleRect(rect)) rect.width() * rect.height() else 0 }
    }

    /** The screen point of the character [offset] places into the first [needle] on the page. */
    private fun textPoint(needle: String, offset: Int): PointF? {
        val shown = activity ?: return null
        repeat(80) {
            val point = runBlocking {
                withContext(Dispatchers.Main) {
                    val script = """
                        (() => {
                          const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                          while (walker.nextNode()) {
                            const node = walker.currentNode;
                            if ('$needle' === '図書館' && node.data.trim() !== '図書館') continue;
                            const at = node.data.indexOf('$needle');
                            if (at < 0) continue;
                            const range = document.createRange();
                            range.setStart(node, at + $offset);
                            range.setEnd(node, at + $offset + 1);
                            const rect = range.getBoundingClientRect();
                            return JSON.stringify({x: rect.left + rect.width / 2, y: rect.top + rect.height / 2, w: innerWidth});
                          }
                          return null;
                        })()
                    """.trimIndent()
                    val raw = navigator(shown)?.evaluateJavascript(script) ?: return@withContext null
                    val value = if (raw == "null") null else JSONTokener(raw).nextValue()
                    val json = (value as? JSONObject) ?: (value as? String)?.let(::JSONObject) ?: return@withContext null
                    val page = webView(shown) ?: return@withContext null
                    val at = IntArray(2).also(page::getLocationOnScreen)
                    val scale = page.width / json.getDouble("w").toFloat()
                    PointF(at[0] + json.getDouble("x").toFloat() * scale, at[1] + json.getDouble("y").toFloat() * scale)
                }
            }
            if (point != null) return point
            SystemClock.sleep(100)
        }
        miss(needle, "not on the page")
        return null
    }

    // ----- windows ---------------------------------------------------------------------------------

    private fun openCard(needle: String = FIRST, offset: Int = 1, long: Boolean = false, settle: Long = 1_500): Boolean {
        for (step in listOf(0, 1, 3)) {
            val point = textPoint(needle, offset + step) ?: return false
            if (long) longPressAt(point) else tapAt(point)
            if (there("更多翻译操作", 8)) {
                SystemClock.sleep(settle)
                return true
            }
        }
        miss("translation window", "did not open")
        return false
    }

    private fun checkSentence(direction: String) {
        val expected = fixture.getJSONObject("textBook").getString("body")
            .substringAfter('\n').substringBefore('。') + "。"
        val actual = answerService.requestedText?.trim()
        if (actual != expected) miss(direction, "wrong sentence in offline request: $actual")
        if (direction.startsWith("D")) {
            recordCheck("sentence-" + direction.substringBefore(" ") + "-$dark", "matches=" + (actual == expected))
        }
    }

    // Compare glyph pixels, not just the requested CSS family. Generic serif
    // can fall back to sans-serif for all of the CJK characters in WebView.
    private fun probeFont(direction: String) {
        val shown = activity ?: return
        val script = """
            (() => {
              const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
              while (walker.nextNode()) {
                if (!walker.currentNode.data.includes('春の朝')) continue;
                const style = getComputedStyle(walker.currentNode.parentElement);
                const raster = family => {
                  const c = document.createElement('canvas');
                  c.width = 480; c.height = 80;
                  const g = c.getContext('2d');
                  g.font = '56px ' + family;
                  g.fillText('春の朝と図書館', 0, 60);
                  return c.toDataURL();
                };
                const actual = raster(style.fontFamily);
                return JSON.stringify({family:style.fontFamily, mode:style.writingMode,
                  preference:document.documentElement.style.getPropertyValue('--USER__fontFamily'),
                  computed:getComputedStyle(document.documentElement).getPropertyValue('--USER__fontFamily'),
                  style:!!document.getElementById('jerreader-mincho'),
                  equalsSans:actual === raster('sans-serif'), equalsSerif:actual === raster('serif')});
              }
              return null;
            })()
        """.trimIndent()
        val result = runBlocking { withContext(Dispatchers.Main) { navigator(shown)?.evaluateJavascript(script) } }
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        File(folder, "u6-font-$direction.txt").appendText("$result\n")
        val probe = result?.let { runCatching { JSONObject(JSONTokener(it).nextValue().toString()) }.getOrNull() }
        when {
            probe == null -> miss(direction, "no computed font")
            probe.optBoolean("equalsSans", true) -> miss(direction, "Japanese serif rendered as sans: $result")
        }
    }

    private fun openWord(word: String, needle: String, offset: Int): Boolean {
        val point = textPoint(needle, offset) ?: return false
        tapAt(point)
        if (there("发音", 8) && there(word, 5)) {
            SystemClock.sleep(1_500)
            return true
        }
        miss(word, "the word window did not open on it")
        return false
    }

    private fun closeWord() { press("关闭查词") }
    private fun closeCard() { press("关闭翻译") }
    private fun more() = press("更多翻译操作")
    private fun otherActions() = press("其他操作")
    private fun openNavigation() = press("目录与阅读导航") && see("完成") != null
    private fun openSettings() = press("阅读设置") && see("完成") != null

    /** Drags a half-height sheet up by its title. */
    private fun enlargeSheet(title: String) {
        val node = see(title) ?: return
        val from = PointF(screen.widthPixels / 2f, bounds(node).exactCenterY())
        drag(from, PointF(from.x, from.y - 450 * density))
    }

    /** One picture at once, for a state that does not last. */
    private fun quickShot(id: String, name: String, state: String = "default", darkToo: Boolean = false) {
        if (!requested(id, name, state)) return
        if (dark && state != "default" && !darkToo) return
        val bitmap = checkNotNull(automation.takeScreenshot())
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try {
            File(folder, "$id-${name}__$state${if (dark) "-dark" else ""}__android.png")
                .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
    }

    // ----- body pages ------------------------------------------------------------------------------

    /** Isolate the font check from the already verified sentence boundaries. */
    @Test
    fun japaneseSerif() = eachAppearance {
        open(Book.TEXT, verifyImmutable = true)
        probeFont("horizontal")
        shot("D00", "page-novel")
        open(Book.VERTICAL, verifyImmutable = true)
        probeFont("vertical")
        shot("D00", "page-vertical")
        leave()
    }

    @Test
    fun textPages() = eachAppearance {
        open(Book.TEXT)
        shot("D00", "page-novel")
        probeFont("horizontal")
        open(Book.VERTICAL)
        shot("D00", "page-vertical")
        probeFont("vertical")
        if (openCard()) {
            checkSentence("vertical")
            shot("D16", "card-vertical")
        }
    }

    @Test
    fun picturePages() = eachAppearance {
        open(Book.COMIC)
        shot("D00", "page-comic")
        open(Book.PDF_TEXT)
        shot("D00", "page-pdf")
    }

    // ----- the translation window ------------------------------------------------------------------

    @Test
    fun inkNative() {
        pageInk("native")
        otherBookmarkFormats()
    }

    @Test
    fun inkOcean() = pageInk("ocean")

    @Test
    fun inkAmber() = pageInk("amber")

    @Test
    fun inkWisteria() = pageInk("wisteria")

    @Test
    fun inkGraphite() = pageInk("graphite")

    private fun bookmarkFrame(variant: String) {
        if (!press("添加当前书签") || see("移除当前书签") == null) return
        SystemClock.sleep(2_100)
        shot("D00", "page-bookmark", variant, darkToo = true)
        if (press("移除当前书签")) see("添加当前书签")
        SystemClock.sleep(350)
    }

    private fun pageInk(theme: String) = eachAppearance {
        open(Book.TEXT, answer = U6ReaderAnswer.INK, theme = theme)
        bookmarkFrame("novel-$theme")
        reader?.onActivity { it.inkSampleForTesting = 0.5f }
        if (openCard(settle = 2_300)) {
            if (poll(10) { it.begins("译文：这是 Mock") || it.begins("这是 Mock") } == null) {
                miss("D24", "no translated paragraph")
            } else shot("D24", "ink", "half-$theme", darkToo = true)
        }
    }

    private fun otherBookmarkFormats() = eachAppearance(false) {
        open(Book.PDF_TEXT, theme = "native")
        bookmarkFrame("pdf-native")
        open(Book.COMIC, theme = "native")
        bookmarkFrame("comic-native")
    }

    @Test
    fun selectInkTwentyTimes() = eachAppearance(false) {
        open(Book.TEXT, answer = U6ReaderAnswer.INK, theme = "native")
        if (!openCard(settle = 2_300)) return@eachAppearance
        fun paragraph(v: View): android.widget.TextView? {
            if (v is android.widget.TextView && v.text.toString().contains("Mock 翻译结果") && v.isShown) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) paragraph(v.getChildAt(i))?.let { return it }
            return null
        }
        fun <T> read(block: (android.widget.TextView) -> T): T {
            var result: T? = null
            checkNotNull(reader).onActivity { result = block(checkNotNull(paragraph(it.window.decorView))) }
            return checkNotNull(result)
        }
        fun point(at: Int) = read { v ->
            val pos = IntArray(2).also { v.getLocationOnScreen(it) }
            val layout = v.layout
            val line = layout.getLineForOffset(at)
            PointF(pos[0] + v.totalPaddingLeft + (layout.getPrimaryHorizontal(at) + layout.getPrimaryHorizontal(at + 1)) / 2,
                pos[1] + v.totalPaddingTop + (layout.getLineBottom(line) + layout.getLineTop(line)) / 2f)
        }
        fun selection() = read { v -> kotlin.math.abs(v.selectionEnd - v.selectionStart) }
        val results = mutableListOf<String>()
        repeat(20) { i ->
            longPressAt(point(4))
            SystemClock.sleep(300)
            val selected = selection()
            results += "press " + (i + 1) + " selected " + selected
            recordCheck("ink-selection", results.joinToString("\n"))
            check(selected in 1 until read { it.text.length }) { "Not a partial selection: $selected" }
            tapAt(point(14))
            SystemClock.sleep(300)
            check(selection() == 0) { "The previous selection persisted" }
        }
    }

    @Test
    fun creditedTranslation() = eachAppearance {
        open(Book.TEXT, answer = U6ReaderAnswer.CREDITED)
        if (openCard() && more() && otherActions() && see("来源：Mock") != null) {
            shot("D19", "card-caption")
        }
    }

    @Test
    fun translationWindow() = eachAppearance {
        open(Book.TEXT)
        if (openCard()) {
            checkSentence("horizontal")
            shot("D16", "card")
            if (!dark && press("收藏译文")) shot("D16", "card", "favorite")
            if (more()) {
                shot("D17", "card-more")
                if (otherActions()) {
                    shot("D18", "card-other")
                    see("重新翻译")?.let {
                        val from = bounds(it)
                        val start = PointF(from.exactCenterX(), from.exactCenterY())
                        drag(start, PointF(start.x, start.y - 260 * density))
                    }
                    shot("D19", "card-caption")
                }
            }
            // A fresh window: the panel above may be scrolled.
            open(Book.TEXT)
            if (openCard() && more() && press("复制译文")) {
                quickShot("D04", "card-toast")
                closeCard()
            }
            if (openCard(SECOND, 1, long = true)) shot("D56", "long-press")
        }
    }

    @Test
    fun sourceSection() = eachAppearance {
        open(Book.TEXT)
        if (openCard() && press("原文")) {
            shot("D20", "card-source")
            if (!dark && pressStarting("注音")) shot("D20", "card-source", "furigana")
            if (pressStarting("源语言")) {
                shot("D21", "card-language")
                back()
            }
            if (pressStarting("原文修订")) {
                SystemClock.sleep(1_000)
                shot("D22", "card-revise")
            }
        }
    }

    /** Runs at the large system font (scripts/android_device_validation.py). */
    @Test
    fun readerLargeFontRevise() = eachAppearance {
        open(Book.TEXT)
        if (openCard()) {
            if (there("原文")) press("原文") else if (more()) press("展开原文")
            if (pressStarting("原文修订")) {
                SystemClock.sleep(1_000)
                shot("D23", "revise-dialog")
            }
        }
    }

    @Test
    fun cardFailureAndLoading() = eachAppearance {
        open(Book.TEXT, answer = U6ReaderAnswer.FAIL)
        if (openCard() && see("重新翻译", 20) != null) shot("D24", "card-failed")
        open(Book.TEXT, answer = U6ReaderAnswer.LOADING)
        if (openCard(settle = 0)) {
            quickShot("D24", "card-loading")
            if (!dark) {
                SystemClock.sleep(3_000)
                shot("D24", "card-loading", "explained")
            }
        }
    }

    private fun recordCheck(name: String, detail: String) {
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        File(folder, "u6-$name.txt").writeText(detail + "\n")
    }

    /** Use the current active corner. It may switch sides when the card crosses the centre. */
    @Test
    fun cardBounds() = eachAppearance(false) {
        open(Book.TEXT, answer = U6ReaderAnswer.LONG)
        if (!openCard()) return@eachAppearance
        fun handle() = poll(5) { it.contentDescription?.toString()?.contains("调整窗口大小") == true }?.let(::bounds)
        fun width() = poll(3) { it.begins("这是 Mock") }?.let { bounds(it).width() }
        fun sizeBy(x: Int, y: Int): Boolean {
            val rect = handle() ?: return false
            val direction = if (rect.centerX() > screen.widthPixels / 2) 1f else -1f
            val start = PointF(rect.exactCenterX(), rect.exactCenterY())
            drag(start, PointF((start.x + x * density * direction).coerceIn(4f, screen.widthPixels - 4f), start.y + y * density))
            return true
        }
        check(sizeBy(60, 110))
        val before = checkNotNull(handle())
        val wide = width()
        check(sizeBy(-130, -200))
        val after = checkNotNull(handle())
        val narrow = width()
        recordCheck("resize", "before=$before after=$after text-width=$wide->$narrow density=$density")
        shot("D26", "card-resize", "small")
        if (before.centerY() - after.centerY() < density * 40 ||
            (wide != null && narrow != null && wide - narrow < density * 40)) miss("D26", "corner did not shrink both axes")
    }

    @Test
    fun cardLongAndResize() = eachAppearance { resizeLongCard(includeSmall = true) }

    private fun resizeLongCard(includeSmall: Boolean) {
        open(Book.TEXT, answer = U6ReaderAnswer.LONG)
        if (openCard()) {
            checkSentence("D24-long and D26")
            shot("D24", "card-long")
            fun handle(): Rect? = poll(5) { it.contentDescription?.toString()?.contains("调整窗口大小") == true }
                ?.let(::bounds)
            val first = handle()
            if (first == null) {
                miss("resize handle", "not on screen")
            } else {
                val outward = if (first.centerX() > screen.widthPixels / 2) 1f else -1f
                val from = PointF(first.exactCenterX(), first.exactCenterY())
                drag(from, PointF(from.x + 60 * density * outward, from.y + 110 * density))
                shot("D26", "card-resize")
                if (includeSmall && !dark) handle()?.let {
                    val again = PointF(it.exactCenterX(), it.exactCenterY())
                    drag(again, PointF(again.x - 130 * density * outward, again.y - 200 * density))
                    shot("D26", "card-resize", "small")
                }
            }
        }
    }

    // ----- words -----------------------------------------------------------------------------------

    @Test
    fun lookupDefinition() = eachAppearance {
        val known = fixture.getJSONObject("words").getString("known")
        open(Book.TEXT, quick = false)
        if (openWord(known, SECOND, 1) && press("详细")) captureLookup()
    }

    private fun captureLookup() {
        if (see("复制词条", 40) == null) return
        val expected = fixture.getJSONObject("textBook").getString("body").substringAfter(SECOND).substringBefore("。")
        if (poll(4) { it.reads(SECOND + expected + "。") } == null) {
            miss("书中语境", "not the sentence containing $SECOND")
        }
        shot("D33", "lookup")
    }

    @Test
    fun wordWindow() = eachAppearance {
        val words = fixture.getJSONObject("words")
        val known = words.getString("known")
        open(Book.TEXT, quick = false)
        if (openWord(known, SECOND, 1)) {
            shot("D31", "word")
            if (press("更多操作")) {
                shot("D32", "word-more")
                back()
            }
            if (!there("发音", 1)) openWord(known, SECOND, 1)
            if (press("详细")) captureLookup()
        }
        if (dark) return@eachAppearance
        open(Book.TEXT, quick = false)
        val unknown = words.getString("unknown")
        textPoint("${unknown}は駅前", 0)?.let {
            tapAt(it)
            // A dictionary miss has a headword and a reason, no sound button.
            if (see("关闭查词") != null && see(unknown) != null &&
                see(com.jerreader.shared.ui.ReaderWordWindowText.NOT_FOUND) != null) {
                shot("D31", "word", "unknown")
            }
        }
    }

    @Test
    fun previousEncounter() = eachAppearance {
        val known = fixture.getJSONObject("words").getString("known")
        open(Book.TEXT, quick = false, encounter = true)
        if (openWord(known, "${known}へ", 1)) {
            if (there("加入生词本")) press("加入生词本")
            if (there("发音")) closeWord()
            if (openWord(known, SECOND, 1)) {
                shot("D25", "previous")
                closeWord()
            }
            // A WebView long press can select just 書. Tap the dedicated
            // single-word paragraph so all three encounters have the same key.
            graph.translationSettings.updateQuickTranslationEnabled(true)
            instrumentation.waitForIdleSync()
            SystemClock.sleep(800)
            if (!openCard(known, 1, settle = 2_500)) return@eachAppearance
            if (answerService.requestedText?.trim() != known) {
                miss("上次见", "unexpected request: ${answerService.requestedText}")
                return@eachAppearance
            }
            if (!more() || !otherActions()) return@eachAppearance
            val previous = poll(12) { it.begins("上次见") }
            if (previous == null) {
                miss("上次见", "no previous occurrence for $known")
                return@eachAppearance
            }
            shot("D25", "previous", "card")
            if (click(previous, "上次见") && see("词条详情") != null) {
                SystemClock.sleep(1_500)
                shot("D25", "previous", "detail", darkToo = true)
            }
        }
    }

    // ----- AI --------------------------------------------------------------------------------------

    // The following probes replace obsolete images. Each card must come
    // from the sentence after the heading, including the grammar sample.
    @Test
    fun sentenceMenuAndEditor() = eachAppearance {
        open(Book.TEXT)
        if (openCard()) {
            checkSentence("D17")
            if (!dark) press("收藏译文")
            if (more()) shot("D17", "card-more")
        }
        open(Book.TEXT)
        if (openCard()) {
            checkSentence("D22")
            if (press("原文") && pressStarting("原文修订")) {
                SystemClock.sleep(1_000)
                shot("D22", "card-revise")
            }
        }
    }

    @Test
    fun sourceRevisionInitialCaret() = eachAppearance(false) {
        open(Book.TEXT)
        if (!openCard()) return@eachAppearance
        checkSentence("D22")
        if (!press("原文") || !pressStarting("原文修订")) return@eachAppearance
        val sentence = checkNotNull(answerService.requestedText).trim()
        fun hasDraft(text: String) = poll(8) {
            it.isEditable && it.isFocused && it.text?.toString() == text
        } != null
        check(hasDraft(sentence)) { "D22: original sentence not focused" }
        // Real key event. No tap or setText, both can move the initial caret.
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_7)
        check(hasDraft(sentence + "7")) { "D22: input did not append to the sentence" }
        recordCheck("D22-caret", "initial caret: ${sentence}7")
    }

    @Test
    fun longSentenceAndResize() = eachAppearance { resizeLongCard(includeSmall = false) }

    @Test
    fun lookupAndGrammarWindows() = eachAppearance {
        val known = fixture.getJSONObject("words").getString("known")
        open(Book.TEXT, quick = false)
        if (openWord(known, SECOND, 1) && press("详细")) captureLookup()
        open(Book.TEXT)
        if (openCard()) {
            checkSentence("D42")
            if (more() && press("AI 解读") && press("日语语法", 20)) {
                SystemClock.sleep(1_500)
                if (!there("保存到语法知识库", 3)) enlargeSheet("AI 解读")
                if (tap("保存到语法知识库") && see("保存语法", 15) != null) shot("D42", "grammar-editor")
            }
        }
    }

    @Test
    fun comicSessionConfirmation() = eachAppearance(false) {
        open(Book.COMIC, slowPages = true)
        // The toolbar can be visible while the first page is still decoding.
        val deadline = SystemClock.uptimeMillis() + 45_000L
        var shown = false
        while (!shown && SystemClock.uptimeMillis() < deadline) {
            comic?.onActivity { shown = it.sessionForTesting?.pageShown == true }
            if (!shown) SystemClock.sleep(200)
        }
        if (!shown) {
            miss("D27", "comic first page did not become visible")
        } else if (press("整页翻译", 30) && see("本次阅读一直开着", 45) != null) {
            shot("D27", "page-translate-confirm")
            press("取消")
        }
    }

    @Test
    fun comicVisionRetry() = eachAppearance {
        open(Book.COMIC, keyless = true)
        if (tapBalloon() && more() && otherActions() && pressStarting("让 AI 看图")) {
            val retry = poll(15) { it.reads("重试") && bounds(it).height() >= 12 * density }
            if (retry == null) {
                miss("D30", "no retry button in the visible window")
            } else {
                val rect = bounds(retry)
                recordCheck("comic-retry-$dark", "visible retry=$rect screen=$screen")
                if (rect.bottom > screen.heightPixels || rect.height() < 12 * density) {
                    miss("D30", "retry clipped: $rect")
                }
                shot("D30", "comic-vision")
            }
        }
    }

    @Test
    fun aiReading() = eachAppearance {
        open(Book.TEXT)
        if (openCard() && more() && press("AI 解读")) {
            SystemClock.sleep(2_000)
            shot("D41", "ai-reading")
            val lenses = listOf(
                "读懂这段" to "comprehension", "语境词义" to "context", "省略与指代" to "reference", "日语语法" to "grammar"
            )
            for ((title, state) in lenses) {
                if (dark && state != "grammar") continue
                if (press(title)) {
                    SystemClock.sleep(1_500)
                    shot("D41", "ai-reading", state)
                }
            }
            if (!dark && press("按非虚构读")) shot("D41", "ai-reading", "nonfiction")
            if (!dark) {
                enlargeSheet("AI 解读")
                shot("D41", "ai-reading", "large")
            }
            if (tap("保存到语法知识库")) {
                SystemClock.sleep(1_000)
                shot("D42", "grammar-editor")
            }
        }
    }

    @Test
    fun aiReadingStates() = eachAppearance {
        if (!dark) {
            // The sentence has to be translated before 更多 offers AI 解读, so the answer changes afterwards.
            for ((answer, state) in listOf(U6ReaderAnswer.FAIL to "failed", U6ReaderAnswer.LOADING to "loading")) {
                open(Book.TEXT)
                if (openCard()) {
                    graph.translationService = U6ReaderService(fixture, answer)
                    if (more() && press("AI 解读")) {
                        SystemClock.sleep(2_000)
                        shot("D41", "ai-reading", state)
                    }
                }
            }
        }
        open(Book.TEXT, keyless = true)
        if (openCard() && more() && press("AI 解读")) {
            SystemClock.sleep(1_000)
            shot("D37", "ai-setup")
            if (!dark) {
                enlargeSheet("先接入一个 AI 模型")
                shot("D37", "ai-setup", "large")
            }
            if (press("填 API Key")) {
                SystemClock.sleep(1_000)
                shot("D38", "api-key")
            }
        }
    }

    // ----- navigation, bookmarks, notes ------------------------------------------------------------

    @Test
    fun navigationEmpty() = eachAppearance {
        open(Book.TEXT)
        if (openNavigation()) {
            shot("D09", "nav")
            shot("D10", "nav-contents")
            if (press("书签")) shot("D12", "nav-bookmarks")
            if (press("批注")) shot("D13", "nav-notes")
            if (!dark && press("目录")) {
                enlargeSheet("阅读导航")
                shot("D09", "nav", "large")
            }
        }
    }

    /** The row of a bookmark or a note: the one long clickable thing under the tabs. */
    private fun row(): Rect? {
        val tabs = see("批注") ?: return null
        val below = bounds(tabs).bottom
        val node = poll(5) {
            it.isClickable && bounds(it).top >= below && bounds(it).width() > screen.widthPixels * 0.7f &&
                bounds(it).height() < screen.heightPixels / 4
        }
        if (node == null) miss("list row", "not on screen")
        return node?.let(::bounds)
    }

    private fun swipe(row: Rect, left: Boolean) {
        val from = PointF(row.left + row.width() * (if (left) 0.8f else 0.2f), row.exactCenterY())
        drag(from, PointF(from.x + (if (left) -1 else 1) * row.width() * 0.3f, from.y))
    }

    /** Exercise only the revised swipe controls, without repeating the editor flow. */
    @Test
    fun navigationSwipeButtons() = eachAppearance(false) {
        open(Book.TEXT)
        val shown = checkNotNull(activity)
        val locator = runBlocking {
            withContext(Dispatchers.Main) { checkNotNull(navigator(shown)).currentLocator.value }
        }
        val bookId = checkNotNull(shown.intent.getStringExtra(ReaderActivity.EXTRA_BOOK_ID))
        val sample = fixture.getJSONObject("textBook")
        val title = sample.getString("file").substringBeforeLast('.')
        val quote = SECOND + sample.getString("body").substringAfter(SECOND).substringBefore("。") + "。"
        val first = locator.toJSON().toString()
        runBlocking {
            graph.readerRecords.toggleBookmark("u6-bookmark", bookId, title, first, title, null, 0.0)
            graph.readerRecords.saveAnnotation(
                bookId, title, first, quote, fixture.getString("note"),
                com.jerreader.shared.library.ReaderAnnotationColor.DEFAULT.id, title, 0.0
            )
        }
        captureNavigationRows()
    }

    @Test
    fun navigationRecords() = eachAppearance {
        open(Book.TEXT)
        press("添加当前书签")
        if (openCard(SECOND, 1, long = true) && more() &&
            (there("划线与笔记", 1) || otherActions()) && press("划线与笔记")) {
            SystemClock.sleep(1_500)
            shot("D15", "annotate")
            if (type(fixture.getString("note"))) {
                shot("D15", "annotate", "typed")
                if (!dark) {
                    enlargeSheet("划线与笔记")
                    shot("D15", "annotate", "large")
                }
            }
            press("保存")
            SystemClock.sleep(1_000)
            if (there("关闭翻译", 1)) closeCard()
            captureNavigationRows()
        }
    }

    private fun captureNavigationRows() {
        if (openNavigation()) {
            if (press("书签")) row()?.let { bookmark ->
                shot("D12", "nav-bookmarks", "item", darkToo = true)
                if (!dark) {
                    swipe(bookmark, left = true)
                    see("删除")
                    shot("D12", "nav-bookmarks", "swipe")
                    swipe(bookmark, left = false)
                }
            }
            if (press("批注")) row()?.let { note ->
                shot("D13", "nav-notes", "item", darkToo = true)
                if (!dark) {
                    swipe(note, left = true)
                    see("删除")
                    shot("D13", "nav-notes", "swipe-delete")
                    swipe(note, left = false)
                    swipe(note, left = false)
                    see("编辑")
                    shot("D13", "nav-notes", "swipe-edit")
                    if (!requested("D13", "nav-notes", "menu")) return
                    swipe(note, left = true)
                    longPressAt(PointF(note.exactCenterX(), note.exactCenterY()))
                    SystemClock.sleep(900)
                    shot("D13", "nav-notes", "menu")
                }
            }
        }
    }

    @Test
    fun navigationSearch() = captureSearch(checkKeyboard = false)

    @Test
    fun navigationSearchKeyboard() = captureSearch(checkKeyboard = true)

    private fun captureSearch(checkKeyboard: Boolean) = eachAppearance {
        open(Book.TEXT)
        if (openNavigation() && press("搜索")) {
            if (!checkKeyboard) shot("D11", "nav-search")
            if (type(fixture.getJSONObject("words").getString("known"))) {
                if (checkKeyboard) {
                    val title = see("阅读导航") ?: return@eachAppearance
                    if (bounds(title).top > screen.heightPixels / 4) {
                        miss("D11", "navigation remains at half height on focus")
                    }
                    see("搜索书中内容")
                }
                shot("D11", "nav-search", "keyboard")
                submitSearch()
                SystemClock.sleep(3_000)
                if (checkKeyboard && poll(10) { it.text?.contains("处匹配") == true } == null) {
                    miss("D11", "no search results above the keyboard")
                }
                shot("D11", "nav-search", "results", darkToo = true)
            }
            if (!dark) {
                if (type("zzzz")) {
                    submitSearch()
                    SystemClock.sleep(3_000)
                    if (checkKeyboard) see("没有找到匹配结果")
                    shot("D11", "nav-search", "none")
                }
                open(Book.LONG)
                if (openNavigation() && press("搜索") && type("lantern")) {
                    submitSearch()
                    SystemClock.sleep(4_000)
                    if (checkKeyboard) see("继续加载")
                    shot("D11", "nav-search", "more")
                }
            }
        }
    }

    @Test
    fun ruler() = eachAppearance {
        open(Book.LONG)
        fun pageFraction(): Double? = runBlocking {
            withContext(Dispatchers.Main) {
                activity?.let { navigator(it)?.currentLocator?.value?.locations?.progression }
            }
        }
        val slider = poll(20) { it.contentDescription?.toString()?.contains("快速调整阅读进度") == true }
        val start = pageFraction() ?: 0.0
        if (slider == null) {
            miss("ruler", "not on screen")
        } else {
            shot("D08", "ruler")
            val frame = bounds(slider)
            val y = frame.exactCenterY()
            drag(PointF(frame.left + 11 * density, y), PointF(frame.left + frame.width() * 0.62f, y)) {
                shot("D08", "ruler", "dragging")
            }
            val origin = poll(20) {
                it.text?.contains("回到原处") == true || it.contentDescription?.contains("回到原处") == true
            }
            val landed = pageFraction()
            if (origin == null || landed == null || landed <= start) {
                miss("回到原处", "start=$start landed=$landed visible=${origin != null}")
            } else {
                quickShot("D08", "ruler", "return", darkToo = true)
                if (!click(origin, "回到原处")) return@eachAppearance
                val deadline = SystemClock.uptimeMillis() + 15_000
                while (SystemClock.uptimeMillis() < deadline) {
                    val current = pageFraction()
                    if (current != null && kotlin.math.abs(current - start) < 0.001 &&
                        nodes().none { it.begins("回到原处") }) return@eachAppearance
                    SystemClock.sleep(250)
                }
                miss("回到原处", "did not return from $landed to $start, now ${pageFraction()}")
            }
        }
    }

    // ----- settings --------------------------------------------------------------------------------

    @Test
    fun settings() = eachAppearance {
        open(Book.TEXT)
        if (openSettings()) {
            shot("D43", "settings")
            val sections = listOf(
                Triple("阅读方式", "D44", "settings-mode"), Triple("阅读界面", "D45", "settings-interface"),
                Triple("阅读交互", "D46", "settings-interaction"), Triple("字体与字号", "D47", "settings-font"),
                Triple("版面", "D48", "settings-layout"), Triple("背景", "D49", "settings-background"),
                Triple("翻译", "D50", "settings-translation")
            )
            for ((title, id, name) in sections) if (section(title)) shot(id, name)
        }
    }

    @Test
    fun settingsMenus() {
        open(Book.TEXT)
        if (openSettings()) {
            if (section("字体与字号") && tap("字体")) {
                shot("D47", "settings-font", "menu")
                back()
            }
            if (section("背景") && tap("自定义背景颜色")) {
                SystemClock.sleep(1_000)
                shot("D49", "settings-background", "custom")
                if (tap("选择背景颜色")) {
                    SystemClock.sleep(1_500)
                    shot("D49", "settings-background", "picker")
                }
            }
        }
        open(Book.TEXT)
        if (openSettings() && section("翻译") && tap("窗口打开时点别处")) {
            shot("D50", "settings-translation", "outside-menu")
        }
    }

    private fun openTranslationPage(models: Boolean = false): Boolean {
        open(Book.TEXT, models = models)
        return openSettings() && tap("翻译与 AI")
    }

    private fun shootSubpages(vararg pages: Pair<String, String>) {
        for ((row, name) in pages) {
            if (!openTranslationPage(models = name == "settings-models")) continue
            // The 服务 picker has the very same value. Pick the later
            // navigation row, then verify an action unique to the destination.
            val entered = if (name != "settings-models") tap(row) else {
                val route = nodes().filter { it.reads(row) }.maxByOrNull { bounds(it).centerY() }
                route != null && click(route, row) && see("换模型") != null
            }
            if (entered) {
                SystemClock.sleep(1_000)
                shot("D52", name)
            } else miss(row, "destination not reached")
        }
    }

    @Test
    fun settingsPages() = eachAppearance {
        if (!openTranslationPage()) return@eachAppearance
        SystemClock.sleep(1_000)
        shot("D51", "settings-translation-page")
        if (!dark) {
            // The phone has under a quarter screen of scroll range. Stop
            // short of the bottom twice, then reveal the last rows in full.
            for (page in 2..4) {
                if (!scroll(if (page == 4) 0.17f else 0.07f)) {
                    miss("D51", "reached bottom before scroll-$page")
                    break
                }
                shot("D51", "settings-translation-page", "scroll-$page")
            }
        }
        // Use the page already on screen instead of importing and opening
        // the book a second time in each appearance.
        if (selectedFrames.isEmpty() || requested("D52", "settings-learning", "default")) {
            if (tap("学习与 AI") && waitFor("主动度")) shot("D52", "settings-learning")
        }
    }

    @Test
    fun settingsSubpages() = eachAppearance {
        shootSubpages("离线资源" to "settings-offline", "AI 大模型" to "settings-models")
    }

    // ----- comic -----------------------------------------------------------------------------------

    private val middle get() = PointF(screen.widthPixels / 2f, screen.heightPixels / 2f)

    private fun tapBalloon(): Boolean {
        tapAt(middle)
        if (there("更多翻译操作", 30)) {
            SystemClock.sleep(1_500)
            return true
        }
        miss("comic balloon", "no window")
        return false
    }

    @Test
    fun comicLookupEvidence() = eachAppearance {
        open(Book.COMIC, keyless = true)
        if (!tapBalloon()) return@eachAppearance
        val term = checkNotNull(answerService.requestedText).trim()
        val match = runBlocking(Dispatchers.IO) {
            try {
                graph.localLexicalLookupService.lookup(term, null, LanguageCode.JAPANESE, emptyList())
            } catch (_: com.jerreader.shared.lexical.LexicalLookupFailure.ResultNotFound) { null }
        }
        if (!more() || !otherActions() || see("重新翻译") == null) return@eachAppearance
        val adds = there("加入生词本", 2)
        recordCheck("comic-lookup-$dark", "request=[$term] entry=${match?.surfaceForm} lemma=${match?.lemma} action=$adds")
        if (adds != (match != null)) miss("D28", "offline lookup and menu disagree")
        shot("D28", "comic-card", "other", darkToo = true)
    }

    @Test
    fun comicWindow() = eachAppearance {
        open(Book.COMIC, keyless = true)
        if (tapBalloon()) {
            shot("D28", "comic-card")
            if (more() && otherActions()) {
                shot("D28", "comic-card", "other")
                if (pressStarting("让 AI 看图")) {
                    SystemClock.sleep(8_000)
                    shot("D30", "comic-vision")
                }
            }
            open(Book.COMIC)
            if (tapBalloon() && more() && otherActions() && pressStarting("这不是字")) {
                val undo = poll(5) { it.begins("撤销") }
                if (undo != null) {
                    quickShot("D06", "comic-notice")
                    click(undo, "撤销")
                } else {
                    miss("comic notice", "not on screen")
                }
            }
            if (press("框选识字")) shot("D05", "comic-progress")
        }
    }

    @Test
    fun comicNavigationAndSettings() = eachAppearance {
        open(Book.COMIC)
        if (press("书签列表") && see("完成") != null) {
            shot("D14", "comic-nav")
            press("完成")
        }
        if (openSettings()) {
            shot("D53", "comic-settings")
            if (section("所有漫画默认")) shot("D53", "comic-settings", "defaults")
        }
    }

    @Test
    fun pageSheetStops() = eachAppearance(false) {
        open(Book.COMIC, slowPages = true)
        val title = "整页翻译这一页？"
        if (!press("整页翻译", 30) || see("只翻这一页") == null) return@eachAppearance
        val before = bounds(checkNotNull(see(title))).top
        enlargeSheet(title)
        val after = bounds(checkNotNull(see(title))).top
        recordCheck("page-sheet", "title-y=$before->$after screen=${screen.heightPixels}")
        shot("D27", "page-translate-confirm", "large")
        if (before - after < screen.heightPixels / 4) miss("D27", "sheet did not expand")
        press("取消")
    }

    @Test
    fun comicPageTranslation() = eachAppearance {
        open(Book.COMIC, slowPages = true)
        if (press("整页翻译", 30) && see("只翻这一页") != null) {
            shot("D27", "page-translate-confirm")
            if (!dark) {
                enlargeSheet("整页翻译这一页？")
                shot("D27", "page-translate-confirm", "large")
            }
            press("只翻这一页")
            if (!dark) quickShot("D05", "comic-progress", "translating")
            if (see("原图／译文", 45) != null) {
                SystemClock.sleep(6_000)
                shot("D27", "page-translate-done")
            }
        }
    }

    @Test
    fun comicAlreadyChinese() = eachAppearance {
        open(Book.COMIC_CHINESE)
        // Centre the tap on ink. This balloon is shorter than the Japanese
        // one and its last character ends above the geometric centre.
        tapAt(PointF(middle.x, middle.y - screen.widthPixels * 0.05f))
        if (poll(40) { it.text?.toString() == "已是中文" } != null && answerService.requestedText == null) {
            shot("D24", "card-chinese")
        } else miss("中文气泡", "missing visible caption or unexpected translation: ${answerService.requestedText}")
    }

    // ----- PDF -------------------------------------------------------------------------------------

    private fun pdfView(): PDFView? {
        fun pagesIn(view: View): PDFView? {
            if (view is PDFView) return view
            if (view !is ViewGroup) return null
            for (index in 0 until view.childCount) pagesIn(view.getChildAt(index))?.let { return it }
            return null
        }
        return activity?.supportFragmentManager?.fragments?.filterIsInstance<PdfNavigatorFragment<*, *>>()
            ?.firstOrNull { it.view != null }?.publicationView?.let(::pagesIn)
    }

    private fun waitForPdf() {
        repeat(150) {
            var ready = false
            reader?.onActivity { ready = (pdfView()?.pageCount ?: 0) > 0 }
            if (ready) return
            SystemClock.sleep(100)
        }
        miss("PDF", "did not render")
    }

    /** The screen point near the start of line [line] of the first page. */
    private fun pdfPoint(line: Int): PointF? {
        val spec = fixture.getJSONObject("pdf")
        var point: PointF? = null
        reader?.onActivity {
            val view = pdfView() ?: return@onActivity
            val zoom = view.zoom
            val size = view.getPageSize(0)
            val at = IntArray(2).also(view::getLocationOnScreen)
            val x = (spec.getDouble("left") + 60) / spec.getDouble("width")
            val y = (spec.getDouble("top") + line * spec.getDouble("lineHeight") + spec.getDouble("fontSize") * 0.6) /
                spec.getDouble("height")
            point = PointF(
                at[0] + view.currentXOffset + (x * size.width * zoom).toFloat(),
                at[1] + view.currentYOffset + (y * size.height * zoom).toFloat()
            )
        }
        if (point == null) miss("PDF", "no page to touch")
        return point
    }

    @Test
    fun textPdf() = eachAppearance {
        open(Book.PDF_TEXT)
        if (openSettings()) {
            shot("D44", "settings-pdf")
            press("完成")
        }
    }

    @Test
    fun scannedPdf() = eachAppearance {
        open(Book.PDF_SCAN)
        pdfPoint(3)?.let {
            tapAt(it, held = 700)
            if (see("翻译", 5) != null) shot("D54", "pdf-menu")
        }
        open(Book.PDF_SCAN)
        pdfPoint(3)?.let {
            tapAt(it)
            if (there("正在识别本页文字…", 3)) quickShot("D55", "pdf-ocr")
            if (see("更多翻译操作", 40) != null) {
                SystemClock.sleep(1_500)
                shot("D55", "pdf-ocr", "card")
            }
        }
    }

    // ----- a book that cannot be opened ------------------------------------------------------------

    @Test
    fun openFailure() = eachAppearance {
        leave()
        // The seed's books are shelf records without files.
        launch()
        if (tapStarting("中日阅读练习") && see("返回书架", 30) != null) {
            check(findStarting("找不到这本书的本地副本。请保留书架记录") != null)
            shot("D02", "open-failed")
        }
        back()
    }
}
