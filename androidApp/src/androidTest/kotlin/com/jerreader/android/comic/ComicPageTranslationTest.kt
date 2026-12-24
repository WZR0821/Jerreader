package com.jerreader.android.comic

import com.jerreader.android.test.checkReaderPaper
import com.jerreader.android.ui.interfaceDensity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.AppGraph
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.translation.MangaPageBlockTranslation
import com.jerreader.shared.translation.MangaPageTranslationInput
import com.jerreader.shared.translation.MangaPageTranslationResult
import com.jerreader.shared.translation.MockPageTranslationService
import com.jerreader.shared.translation.PageTranslationService
import com.jerreader.shared.ui.TranslationCardState
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.5.0 整页翻译 on a device, offline with the mock page service, as iOS
 * `testWholePageTranslation`: a one-page comic with one English balloon is
 * opened; 整页翻译 on the top bar asks first (整页翻译这一页？); 只翻这一页
 * reads the page and draws the translation over the balloon (本页译文);
 * 原图／译文 switches the page back to its picture and to the translation
 * again; a tap on the balloon opens the usual card with the page's
 * translation, without asking the service again; opened again, the page,
 * kept on this device, is shown without asking. The book files are not
 * touched. A second test turns 本次阅读一直开着 on, stops a page on its way
 * with 停止 and turns 一直开着 off with the button.
 *
 * The bar, the dialog and the switch are tapped through accessibility, the way
 * TalkBack would; the balloon is tapped through the session, as the page view
 * sends taps. The page is read by the real recognizer and geometry: the
 * balloon is drawn large and plain so that it is found on any emulator.
 */
class ComicPageTranslationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val graph: AppGraph
        get() = (context.applicationContext as JerreaderApplication).graph

    @Test
    fun dragFromBoxButtonKeepsTheSelectedRectangleForTyping() = runBlocking {
        val original = graph.appSettings.preferences.value
        val source = File(context.cacheDir, "comic-manual-${UUID.randomUUID()}.cbz")
        createCbz(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            val intent = Intent(context, ComicReaderActivity::class.java)
                .putExtra(ComicReaderActivity.EXTRA_BOOK_ID, book.id)
            ActivityScenario.launch<ComicReaderActivity>(intent).use { scenario ->
                val session = waitForSession(scenario)
                val page = waitForNode("first page") { it.says("第 1 页") }
                val bounds = android.graphics.Rect().also { page.getBoundsInScreen(it) }
                // Tap in the blank band above the image, below the toolbar.
                // In the protected strip this must not act like a middle tap.
                val margin = 10f * context.interfaceDensity
                for ((side, x) in listOf("left" to bounds.left + margin, "right" to bounds.right - margin)) {
                    val down = SystemClock.uptimeMillis()
                    for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                        val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                            x, bounds.top + bounds.height() * 0.10f, 0)
                        try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                        delay(60)
                    }
                    delay(800)
                    captureReader("comic-edge-$side")
                    assertTrue(onMain { session.card == null && session.chromeVisible && session.currentPage == 0 })
                }
                click("框选识字")
                waitForNode("drag hint") { it.says("拖出一个框，只框住要翻的字。") }
                click("取消")
                waitFor("cancel", 50) { onMain { true.takeIf { !session.boxSelectionMode } } }
                click("框选识字")
                val scale = minOf(bounds.width() / 900f, bounds.height() / 1300f)
                val down = SystemClock.uptimeMillis()
                // Draw on the blank part below the balloon, from right to left.
                fun pointer(action: Int, fraction: Float) {
                    val x = bounds.exactCenterX() + scale * 900f * (0.24f - 0.44f * fraction)
                    val y = bounds.exactCenterY() + scale * 1300f * (0.08f + 0.1f * fraction)
                    val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                }
                pointer(android.view.MotionEvent.ACTION_DOWN, 0f)
                delay(45)
                pointer(android.view.MotionEvent.ACTION_MOVE, 0.5f)
                delay(45)
                pointer(android.view.MotionEvent.ACTION_UP, 1f)
                val missed = waitFor("manual entry for the original box", 180) { onMain { session.noticeTypingTarget } }
                assertEquals(0, missed.page)
                val r = missed.bounds
                assertEquals(0.30, r.x, 0.005)
                assertEquals(0.58, r.y, 0.005)
                assertEquals(0.44, r.width, 0.005)
                assertEquals(0.10, r.height, 0.005)
                waitForNode("manual typing") { it.says("手输") }
                captureReader("comic-manual-box__android")
            }
        } finally {
            graph.appSettings.updateLayoutMode(original.layoutMode)
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    @Test
    fun aPageTranslatedOnceSwitchesToItsPictureAndBackAndOpensACard() = runBlocking {
        val originalInterface = graph.appSettings.preferences.value
        val originalService = graph.pageTranslationService
        val source = File(context.cacheDir, "jerreader-page-translation-${UUID.randomUUID()}.cbz")
        createCbz(source, texture = true)
        source.setLastModified(1_700_900_000_000)
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        val stored = graph.publicationStore.resolvePublication(book.publicationFileName)
        val storedSnapshot = PublicationIntegrity.capture(stored)
        val service = CountingPageTranslationService(MockPageTranslationService())

        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            graph.pageTranslationService = service
            val intent = Intent(context, ComicReaderActivity::class.java)
                .putExtra(ComicReaderActivity.EXTRA_BOOK_ID, book.id)

            ActivityScenario.launch<ComicReaderActivity>(intent).use { scenario ->
                val session = waitForSession(scenario)
                waitFor("the comic to load", attempts = 100) {
                    when (val state = onMain { session.loadState }) {
                        is ComicLoadState.Failed -> fail("the comic did not open: ${state.message}")
                        is ComicLoadState.Ready -> true
                        ComicLoadState.Loading -> null
                    }
                }
                val translation = session.pageTranslation
                // A2 丁: the key page is the picture as it opens, 原图 with no translation yet and so no
                // 原图／译文 switch (iOS's reader-comic is that state); the translated page is shot below.
                captureReader("reader-comic__default__android")

                // 1. 整页翻译 asks first; nothing is sent while it does.
                click("整页翻译")
                waitForNode("整页翻译这一页？") { it.says("整页翻译这一页？") }
                waitForNode("只翻这一页") { it.says("只翻这一页") }
                waitForNode("本次阅读一直开着") { it.says("本次阅读一直开着") }
                assertEquals("nothing is sent before 只翻这一页", 0, service.calls)
                captureReader("android-comic-page-translation-sheet")

                // 2. 只翻这一页: the page is read and its balloon drawn translated.
                click("只翻这一页")
                waitForGone("整页翻译这一页？") { it.says("整页翻译这一页？") }
                assertFalse("只翻这一页 is not 一直开着", onMain { translation.continuous })
                waitFor("the page's translation", attempts = 900) {
                    onMain { session.notice }?.takeIf {
                        it == ComicPageTranslationController.NOTHING_TO_TRANSLATE ||
                            it == ComicPageTranslationController.SAME_LANGUAGE ||
                            it.startsWith("已停止整页翻译")
                    }?.let { fail("整页翻译 gave up: $it") }
                    if (onMain { translation.failure } != null) fail("整页翻译 failed: 这一页没翻成")
                    onMain { translation.tiles(0) }.takeIf { it.isNotEmpty() }
                }
                waitForNode("本页译文") { it.says("本页译文") }
                waitFor("the progress pill to go", attempts = 100) { if (onMain { translation.progress } == null) true else null }
                assertEquals("one page, one request", 1, service.calls)
                assertTrue(onMain { translation.showsTranslation(0) })
                captureReader("android-comic-page-translation")

                // 3. 原图／译文: the picture as it is, then the translation again.
                suspend fun switchBounds(): android.graphics.Rect {
                    val node = waitForNode("原图／译文") { it.says("原图／译文") }
                    return android.graphics.Rect().also { node.getBoundsInScreen(it) }
                }
                val translatedBounds = switchBounds()
                click("原图／译文")
                waitFor("原图", attempts = 50) { if (onMain { translation.showsTranslation(0) }) null else true }
                assertTrue(onMain { translation.tiles(0) }.isEmpty())
                assertTrue("the switch stays while the page has a translation", onMain { translation.hasTranslation(0) })
                waitForGone("本页译文 on 原图") { it.says("本页译文") }
                assertEquals("原译切换不应移动点击位置", translatedBounds, switchBounds())
                click("原图／译文")
                waitFor("译文", attempts = 50) { if (onMain { translation.showsTranslation(0) }) true else null }
                waitForNode("本页译文 again") { it.says("本页译文") }

                // 4. A tap on the balloon: the usual card, with the page's translation.
                val tile = onMain { translation.tiles(0) }.first()
                val centre = Offset(
                    (tile.unit.x + tile.unit.width / 2).toFloat(),
                    (tile.unit.y + tile.unit.height / 2).toFloat()
                )
                onMain { session.tap(0, centre, ComicTapZone.MIDDLE, SystemClock.uptimeMillis()) }
                val success = waitFor("the balloon's card", attempts = 150) {
                    onMain { session.card }?.translationState as? TranslationCardState.Success
                }
                assertEquals(MockPageTranslationService.pageTranslationText(1), success.result.translatedText)
                // Who translated the block, as the page's result says (2.5.0).
                assertEquals(MockPageTranslationService.IDENTIFIER, success.result.providerIdentifier)
                assertFalse(success.isStreaming)
                assertEquals("the card asks the page service nothing", 1, service.calls)
                // 2.10.0 (R1-窗口-2): the card is placed by the book window's ReaderWindowPlacement, as iOS places a
                // comic's card: 18 dp clear of the block, on the side with room, 16 dp from the screen's edges.
                val frame = waitFor("the card's placement", attempts = 100) { onMain { session.cardFrameForTesting } }
                val anchor = checkNotNull(onMain { session.cardAnchorForTesting }) { "the card was placed with no block" }
                val density = context.interfaceDensity
                val gapDp = (if (frame.bottom <= anchor.top) anchor.top - frame.bottom
                    else if (frame.top >= anchor.bottom) frame.top - anchor.bottom
                    else fail("the card covers the block: card=$frame block=$anchor")) / density
                assertTrue("the card's gap to the block is 18 dp, was $gapDp", kotlin.math.abs(gapDp - 18f) <= 1.5f)
                assertTrue("16 dp from the screen's edges: $frame",
                    frame.left >= 16f * density - 1f && frame.right <= context.resources.displayMetrics.widthPixels - 16f * density + 1f)
                assertTrue("the card is at most 320 dp wide, was ${frame.width() / density}", frame.width() <= 320f * density + 1f)
                captureReader("android-comic-page-translation-card")
                checkReaderPaper("comic", frame) {
                    assertEquals("A free strip fits the panel without moving the card",
                        frame, onMain { session.cardFrameForTesting })
                }
                com.jerreader.android.test.checkReaderCorners("comic") {
                    onMain { session.cardFrameForTesting }
                }
            }

            // 5. The comic opened again: the page is kept on this device, so
            // 整页翻译 shows it without asking and without a request.
            waitFor("the page's translation to be kept", attempts = 100) {
                if (graph.comicPageTranslations.byteCount(book.id) > 0) true else null
            }
            ActivityScenario.launch<ComicReaderActivity>(intent).use { scenario ->
                val session = waitForSession(scenario)
                waitFor("the comic to load again", attempts = 100) {
                    when (val state = onMain { session.loadState }) {
                        is ComicLoadState.Failed -> fail("the comic did not open: ${state.message}")
                        is ComicLoadState.Ready -> true
                        ComicLoadState.Loading -> null
                    }
                }
                val translation = session.pageTranslation
                click("整页翻译")
                waitFor("the kept translation", attempts = 600) {
                    if (onMain { translation.confirmation } != null) fail("整页翻译 asked about a page kept on this device")
                    if (onMain { translation.failure } != null) fail("整页翻译 failed: 这一页没翻成")
                    onMain { translation.tiles(0) }.takeIf { it.isNotEmpty() }
                }
                assertTrue(onMain { translation.showsTranslation(0) })
                assertEquals("a kept page sends nothing", 1, service.calls)
                assertTrue(findNode { it.says("整页翻译这一页？") } == null)
            }

            assertTrue("the picked file changed", PublicationIntegrity.isUnchanged(sourceSnapshot))
            assertTrue("the library copy changed", PublicationIntegrity.isUnchanged(storedSnapshot))
        } finally {
            graph.pageTranslationService = originalService
            graph.appSettings.updateLayoutMode(originalInterface.layoutMode)
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    /**
     * 本次阅读一直开着, then 停止 while the page is on its way, then 整页翻译
     * again, which turns 一直开着 off without asking (2.5.0, as iOS).
     */
    @Test
    fun stopEndsThePageAndThePressAgainTurnsKeepingItOnOff() = runBlocking {
        val originalInterface = graph.appSettings.preferences.value
        val originalService = graph.pageTranslationService
        val source = File(context.cacheDir, "jerreader-page-translation-${UUID.randomUUID()}.cbz")
        createCbz(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        // Slow pieces, so 停止 lands while the answer is on its way.
        val service = CountingPageTranslationService(MockPageTranslationService(streams = true, pieceDelayMillis = 3_000))

        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            graph.pageTranslationService = service
            val intent = Intent(context, ComicReaderActivity::class.java)
                .putExtra(ComicReaderActivity.EXTRA_BOOK_ID, book.id)

            ActivityScenario.launch<ComicReaderActivity>(intent).use { scenario ->
                val session = waitForSession(scenario)
                waitFor("the comic to load", attempts = 100) {
                    when (val state = onMain { session.loadState }) {
                        is ComicLoadState.Failed -> fail("the comic did not open: ${state.message}")
                        is ComicLoadState.Ready -> true
                        ComicLoadState.Loading -> null
                    }
                }
                val translation = session.pageTranslation

                click("整页翻译")
                waitForNode("本次阅读一直开着") { it.says("本次阅读一直开着") }
                click("本次阅读一直开着")
                assertTrue(onMain { translation.continuous })

                // 翻译中… with 停止: the page stops, nothing arriving is kept.
                waitFor("the request", attempts = 900) {
                    if (onMain { translation.failure } != null) fail("整页翻译 failed: 这一页没翻成")
                    if (service.calls > 0 && onMain { translation.progress } is ComicPageTranslationProgress.Translating) true else null
                }
                waitForNode("停止") { it.says("停止") }
                click("停止")
                waitFor("the pill to go", attempts = 50) { if (onMain { translation.progress } == null) true else null }
                assertTrue("停止 leaves the page as it is", onMain { translation.tiles(0) }.isEmpty())
                assertTrue("停止 is for this page only", onMain { translation.continuous })
                assertEquals(1, service.calls)

                // 整页翻译 again while 一直开着: turned off, nothing asked.
                click("整页翻译")
                waitFor("一直开着 to go", attempts = 50) { if (onMain { translation.continuous }) null else true }
                assertEquals(null, onMain { translation.confirmation })
                assertEquals(ComicPageTranslationPolicy.CONTINUOUS_CLOSED, onMain { session.notice })
                assertTrue(findNode { it.says("整页翻译这一页？") } == null)
                assertEquals("turning it off sends nothing", 1, service.calls)
                captureReader("android-comic-page-translation-stopped")
            }
        } finally {
            graph.pageTranslationService = originalService
            graph.appSettings.updateLayoutMode(originalInterface.layoutMode)
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    /** The mock, counting the pages it is asked to translate. */
    private class CountingPageTranslationService(
        private val inner: PageTranslationService
    ) : PageTranslationService by inner {
        @Volatile
        var calls = 0
            private set

        override suspend fun translatePage(
            input: MangaPageTranslationInput,
            onPartial: ((List<MangaPageBlockTranslation>) -> Unit)?
        ): MangaPageTranslationResult {
            calls += 1
            return inner.translatePage(input, onPartial)
        }

        override fun stopsContinuousTranslation(error: Throwable): Boolean = inner.stopsContinuousTranslation(error)
    }

    // MARK: The comic

    /** One page with one plain English balloon; the ComicInfo title makes every file a new book. */
    @Test
    fun cancelPaperTurnThenAdvanceAndGoBackOnePage() = runBlocking<Unit> {
        val prefs = context.getSharedPreferences("reader.surface", 0)
        val before = prefs.getInt("turnEffect", 1)
        val originalLayout = graph.appSettings.preferences.value.layoutMode
        val source = File(context.cacheDir, "turn-" + UUID.randomUUID() + ".cbz")
        createCbz(source, 3)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        try {
            prefs.edit().putInt("turnEffect", 2).apply()
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            val intent = Intent(context, ComicReaderActivity::class.java).putExtra(ComicReaderActivity.EXTRA_BOOK_ID, book.id)
            ActivityScenario.launch<ComicReaderActivity>(intent).use { scenario ->
                val session = waitForSession(scenario)
                val originalDirection = onMain { session.direction }
                onMain { session.chooseDirection(ComicReadingDirection.RIGHT_TO_LEFT) }
                try {
                    delay(700)
                    assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, onMain { session.direction })
                    com.jerreader.android.test.previewReaderRuler("comic", mirrored = true)
                    assertEquals(0, onMain { session.currentPage })
                } finally {
                    onMain { session.chooseDirection(originalDirection) }
                }
                delay(650)
                val page = waitForNode("first page") { it.says("第 1 页") }
                val bounds = android.graphics.Rect().also { page.getBoundsInScreen(it) }
                val down = SystemClock.uptimeMillis()
                fun touch(action: Int, x: Float) {
                    val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        bounds.left + x * bounds.width(), bounds.exactCenterY(), 0)
                    try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                }
                touch(android.view.MotionEvent.ACTION_DOWN, .75f)
                for (i in 1..8) {
                    delay(27)
                    touch(android.view.MotionEvent.ACTION_MOVE, .75f - i * .02f)
                }
                for (i in 7 downTo 0) {
                    delay(27)
                    touch(android.view.MotionEvent.ACTION_MOVE, .75f - i * .02f)
                }
                delay(120)
                touch(android.view.MotionEvent.ACTION_UP, .75f)
                delay(950)
                assertEquals(0, onMain { session.currentPage })
                captureReader("comic-curl-cancel__android")
                for ((target, action) in listOf(1 to "下一页", 2 to "下一页", 1 to "上一页", 0 to "上一页")) {
                    click(action)
                    waitFor("turn to $target", 110) {
                        onMain { true.takeIf { session.pageRequest == null && session.currentPage == target } }
                    }
                    delay(350)
                    assertEquals(target, onMain { session.currentPage })
                }
            }
        } finally {
            prefs.edit().putInt("turnEffect", before).apply()
            graph.appSettings.updateLayoutMode(originalLayout)
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    private fun createCbz(file: File, count: Int = 1, texture: Boolean = false) {
        ZipOutputStream(file.outputStream()).use { zip ->
            for (index in 1..count) {
                zip.putNextEntry(ZipEntry("page_0$index.png"))
                zip.write(balloonPage(texture))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("ComicInfo.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <ComicInfo><Title>整页翻译 ${UUID.randomUUID()}</Title><LanguageISO>en</LanguageISO><Manga>No</Manga></ComicInfo>
                """.trimIndent().encodeToByteArray()
            )
            zip.closeEntry()
        }
    }

    private fun balloonPage(texture: Boolean): ByteArray {
        val bitmap = Bitmap.createBitmap(900, 1300, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        if (texture) {
            // Printed screentone behind the card only. Different stripe
            // widths expose both weak and strong blur on the same image.
            val tone = Paint().apply { color = Color.rgb(65, 79, 94) }
            var x = 120f
            for (width in listOf(6f, 14f, 30f, 52f)) {
                val end = x + 152f
                while (x + width <= end) {
                    canvas.drawRect(x, 24f, x + width, 186f, tone)
                    canvas.drawRect(x, 662f, x + width, 824f, tone)
                    x += 2 * width
                }
                x = end + 12f
            }
        }
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
            color = Color.BLACK
        }
        canvas.drawOval(RectF(130f, 220f, 770f, 620f), outline)
        val lettering = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 66f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("HELLO THERE,", 450f, 400f, lettering)
        canvas.drawText("MY FRIEND!", 450f, 490f, lettering)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    // MARK: Waiting and tapping

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private fun waitForSession(scenario: ActivityScenario<ComicReaderActivity>): ComicReaderSession {
        repeat(100) {
            var session: ComicReaderSession? = null
            scenario.onActivity { session = it.sessionForTesting }
            session?.let { return it }
            SystemClock.sleep(100)
        }
        error("ComicReaderActivity did not start its session")
    }

    private suspend fun <T : Any> waitFor(what: String, attempts: Int, read: suspend () -> T?): T {
        repeat(attempts) {
            read()?.let { return it }
            delay(100)
        }
        fail("Timed out waiting for $what")
    }

    private fun AccessibilityNodeInfo.says(label: String): Boolean =
        text?.toString()?.lineSequence()?.any { it.trim() == label } == true ||
            contentDescription?.toString() == label

    private fun findNode(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (matches(node)) return node
            for (index in 0 until node.childCount) visit(node.getChild(index))?.let { return it }
            return null
        }
        return visit(instrumentation.uiAutomation.rootInActiveWindow)
    }

    private suspend fun waitForNode(what: String, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        repeat(100) {
            instrumentation.waitForIdleSync()
            findNode(matches)?.let { return it }
            delay(100)
        }
        fail("Not on screen: $what")
    }

    private suspend fun waitForGone(what: String, matches: (AccessibilityNodeInfo) -> Boolean) {
        repeat(100) {
            instrumentation.waitForIdleSync()
            if (findNode(matches) == null) return
            delay(100)
        }
        fail("Still on screen: $what")
    }

    /** Taps the control named [label] through accessibility. */
    private suspend fun click(label: String) {
        var node: AccessibilityNodeInfo? = waitForNode(label) { it.says(label) }
        while (node != null && !node.isClickable) node = node.parent
        check(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Could not tap $label" }
        com.jerreader.android.test.recordControl(instrumentation, label)
        delay(300)
    }

    /** Leaves the screen and the accessibility tree behind for the report, then fails. */
    private fun fail(message: String): Nothing {
        val nodes = mutableListOf<String>()
        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null) return
            nodes += "text=${node.text}; description=${node.contentDescription}; clickable=${node.isClickable}; visible=${node.isVisibleToUser}"
            for (index in 0 until node.childCount) collect(node.getChild(index))
        }
        runCatching {
            collect(instrumentation.uiAutomation.rootInActiveWindow)
            File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
                .resolve("comic-page-translation-accessibility.txt").writeText(nodes.joinToString("\n"))
            captureReader("android-comic-page-translation-failure")
        }
        error(message)
    }

    private fun captureReader(name: String) {
        instrumentation.waitForIdleSync()
        // An idle main thread is not a drawn frame: the emulator renders in
        // software, at 300 ms to over a second a frame.
        SystemClock.sleep(1_500)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        try {
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }
}
