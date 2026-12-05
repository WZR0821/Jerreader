package com.jerreader.android.comic

import android.graphics.Bitmap
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.manga.MangaPixelRect
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.translation.MangaPageBlockTranslation
import com.jerreader.shared.translation.MangaPageTranslationInput
import com.jerreader.shared.translation.MangaPageTranslationResult
import com.jerreader.shared.translation.MockPageTranslationService
import com.jerreader.shared.translation.PageTranslationService
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.5.0 整页翻译's flow, without a device: the controller with a fake reader
 * around it, the offline mock service and the real store in a temporary
 * folder. Pictures are never drawn here (the fake has no page bitmap), so
 * what a page shows is read through its cards' translations.
 *
 * Covers what the review asked of both apps: a translated page whose record
 * went is read again and drawn from the store without a request (回看恢复);
 * 一直开着 stops on the second page failing the same way; edits translate on
 * their own only on a page translated in full, a block marked as not text
 * comes back from the store on 撤销; and the source language.
 */
class ComicPageTranslationControllerTest {
    private val root: File = Files.createTempDirectory("comic-page-controller").toFile()

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    // MARK: A page

    private fun read(text: String, language: MangaTextLanguage = MangaTextLanguage.JAPANESE) = MangaReadBlock(
        text = text,
        isEnclosed = true,
        isManual = false,
        isSoundEffect = false,
        bounds = ComicUnitRect(0.0, 0.0, 0.1, 0.1),
        textBounds = ComicUnitRect(0.0, 0.0, 0.1, 0.1),
        isVertical = true,
        language = language
    )

    private fun block(minX: Int, minY: Int, maxX: Int, maxY: Int, read: MangaReadBlock) = ComicPageScanBlock(
        bounds = ComicUnitRect(minX / 1000.0, minY / 1000.0, (maxX - minX + 1) / 1000.0, (maxY - minY + 1) / 1000.0),
        pixelBounds = MangaPixelRect(minX, minY, maxX, maxY),
        block = read
    )

    private val right = block(600, 50, 900, 300, read("今日はいい天気ですね"))
    private val left = block(100, 60, 400, 290, read("明日も晴れるといいな"))

    private fun page(number: Int, vararg blocks: ComicPageScanBlock) =
        ComicPageScan(number, "picture-$number", 1000, 1000, blocks.toList())

    // MARK: The reader around it

    /** The mock, counting pages and keeping what it was sent. */
    private class CountingService(val inner: MockPageTranslationService = MockPageTranslationService()) :
        PageTranslationService by inner {
        val inputs = mutableListOf<MangaPageTranslationInput>()

        override suspend fun translatePage(
            input: MangaPageTranslationInput,
            onPartial: ((List<MangaPageBlockTranslation>) -> Unit)?
        ): MangaPageTranslationResult {
            synchronized(inputs) { inputs += input }
            return inner.translatePage(input, onPartial)
        }

        override fun stopsContinuousTranslation(error: Throwable): Boolean = inner.stopsContinuousTranslation(error)

        val calls: Int get() = synchronized(inputs) { inputs.size }
    }

    private class FakeHost(
        override val store: ComicPageTranslationStore,
        override val persistScope: CoroutineScope,
        val service: CountingService
    ) : ComicPageTranslationController.Host {
        override val bookId = "8F0B1C6E-2D7A-4C1B-9E3F-00000000C0DE"
        override val bookTitle: String? = null
        override var currentPage = 0
        override val rightToLeft = true
        var fixed: LanguageCode? = null
        val notText = mutableSetOf<ComicUnitRect>()
        val corrections = mutableMapOf<ComicUnitRect, String>()
        val required = mutableListOf<Int>()
        val notices = mutableListOf<String>()

        override fun service(): PageTranslationService = service
        override fun identity(service: PageTranslationService): String = "fake-v1"
        override fun providerName(): String? = "Fake AI"
        override fun targetLanguage(): LanguageCode = LanguageCode.CHINESE_SIMPLIFIED
        override fun fixedSourceLanguage(): LanguageCode? = fixed
        override fun languageOf(block: MangaReadBlock, text: String): LanguageCode = block.language.translationLanguage
        override fun isNotText(page: Int, bounds: ComicUnitRect): Boolean = bounds in notText
        override fun correction(page: Int, bounds: ComicUnitRect, recognized: String): String? = corrections[bounds]
        override suspend fun pageBitmap(page: Int): Bitmap? = null
        override suspend fun pageFingerprint(page: Int): String? = null
        override fun requireText(page: Int) {
            required += page
        }
        override fun releaseText(page: Int) = Unit
        override fun showNotice(message: String, forMillis: Long) {
            notices += message
        }
    }

    private class Harness(scope: CoroutineScope, root: File, service: CountingService = CountingService()) {
        val store = ComicPageTranslationStore(root) { 1_800_000_000_000L }
        val host = FakeHost(store, scope, service)
        val controller = ComicPageTranslationController(scope, host)
        val service get() = host.service

        fun key(scan: ComicPageScan) =
            ComicPageTranslationKey(scan.fingerprint, LanguageCode.CHINESE_SIMPLIFIED, "fake-v1")

        fun translation(page: Int, block: ComicPageScanBlock): String? {
            val text = host.corrections[block.bounds] ?: checkNotNull(block.block).text
            return controller.translationFor(page, block.bounds, text)?.text
        }
    }

    /** The controller's work runs on the test's thread, outside its job, so nothing left waiting holds the test open. */
    private fun withController(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + Job())
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    private suspend fun waitUntil(what: String, condition: () -> Boolean) {
        try {
            withTimeout(5_000) {
                while (!condition()) delay(10)
            }
        } catch (timeout: Exception) {
            throw AssertionError("timed out waiting for $what", timeout)
        }
    }

    /** Lets work that should not happen have its chance to. */
    private suspend fun settle() = delay(150)

    /** 整页翻译 › 只翻这一页 (or 一直开着) on [scan], read at once. */
    private suspend fun Harness.translate(scan: ComicPageScan, keepsOn: Boolean = false) {
        host.currentPage = scan.page
        controller.pageSettled(scan.page)
        controller.request()
        waitUntil("the confirmation") { controller.confirmation != null }
        controller.confirm(keepsOn)
        controller.scanned(scan)
        waitUntil("page ${scan.page} to be done") { controller.progress == null }
    }

    // MARK: 回看恢复

    @Test
    fun aTranslatedPageWhoseRecordWentIsReadAgainAndShownWithoutARequest() = withController { scope ->
        val h = Harness(scope, root)
        val first = page(0, right, left)
        h.translate(first)
        assertEquals(1, h.service.calls)
        assertEquals(MockPageTranslationService.pageTranslationText(1), h.translation(0, right))
        waitUntil("the page to be kept") { h.store.translations(h.key(first), h.host.bookId).size == 2 }

        // Six more pages read push the first one's record out of memory.
        for (number in 1..7) {
            h.host.currentPage = number
            h.controller.pageSettled(number)
            h.controller.scanned(page(number))
        }
        assertNull("the record went", h.translation(0, right))

        // Back to it: read again, and drawn from what was kept.
        h.host.required.clear()
        h.host.currentPage = 0
        h.controller.pageSettled(0)
        assertEquals("the page is read again", listOf(0), h.host.required)
        h.controller.scanned(first)
        waitUntil("the kept translation") { h.translation(0, left) != null }
        assertEquals(MockPageTranslationService.pageTranslationText(1), h.translation(0, right))
        assertEquals(MockPageTranslationService.pageTranslationText(2), h.translation(0, left))
        settle()
        assertEquals("nothing is sent again", 1, h.service.calls)
        assertNull(h.controller.confirmation)
    }

    @Test
    fun aPageKeptOnDiskIsShownWithoutAsking() = withController { scope ->
        val h = Harness(scope, root)
        val first = page(0, right, left)
        h.translate(first)
        waitUntil("the page to be kept") { h.store.translations(h.key(first), h.host.bookId).size == 2 }

        // Another reading of the same book: nothing in memory, all on disk.
        val again = Harness(scope, root)
        again.host.currentPage = 0
        again.controller.pageSettled(0)
        again.controller.scanned(first)
        again.controller.request()
        waitUntil("the kept translation") { again.translation(0, right) != null }
        assertNull("no confirmation", again.controller.confirmation)
        assertEquals(0, again.service.calls)
    }

    // MARK: 一直开着 and when it stops

    @Test
    fun theSameFailureOnTwoPagesInARowStopsKeepingItOn() = withController { scope ->
        val h = Harness(scope, root)
        h.service.inner.failure = MockPageTranslationService.Failure.UNAVAILABLE
        h.translate(page(0, right), keepsOn = true)
        assertTrue("one failure leaves 一直开着 on", h.controller.continuous)
        assertNotNull("and offers 重试", h.controller.failure)

        h.host.currentPage = 1
        h.controller.pageSettled(1)
        h.controller.scanned(page(1, left))
        waitUntil("page 1 to fail") { h.controller.progress == null && h.service.calls == 2 }
        assertFalse("the same failure again stops it", h.controller.continuous)
        assertTrue(h.host.notices.any { it.startsWith("已停止整页翻译") })
    }

    @Test
    fun aLastingFailureStopsAtOnceAndThePressAgainTurnsItOff() = withController { scope ->
        val h = Harness(scope, root)
        h.service.inner.failure = MockPageTranslationService.Failure.USAGE_LIMIT
        h.translate(page(0, right), keepsOn = true)
        assertFalse(h.controller.continuous)
        assertNull("no 重试 for a lasting failure", h.controller.failure)

        // 一直开着 on, then 整页翻译 again: turned off, nothing asked.
        h.service.inner.failure = null
        h.translate(page(1, left), keepsOn = true)
        assertTrue(h.controller.continuous)
        h.controller.request()
        assertFalse(h.controller.continuous)
        assertNull(h.controller.confirmation)
        assertTrue(h.host.notices.contains(ComicPageTranslationPolicy.CONTINUOUS_CLOSED))
    }

    // MARK: Edits

    @Test
    fun aBlockMarkedAsNotTextComesBackFromTheStoreOnUndo() = withController { scope ->
        val h = Harness(scope, root)
        val first = page(0, right, left)
        h.translate(first)
        waitUntil("the page to be kept") { h.store.translations(h.key(first), h.host.bookId).size == 2 }

        h.host.notText += right.bounds
        h.controller.markedNotText(0)
        assertNull(h.translation(0, right))
        settle()
        assertEquals("the kept translation stays on disk", 2, h.store.translations(h.key(first), h.host.bookId).size)

        h.host.notText -= right.bounds
        h.controller.undidNotText(0, right.bounds)
        waitUntil("the block's translation back") { h.translation(0, right) != null }
        settle()
        assertEquals("brought back without a request", 1, h.service.calls)
    }

    @Test
    fun aCorrectionIsSentAloneOnAPageTranslatedInFull() = withController { scope ->
        val h = Harness(scope, root)
        h.translate(page(0, right, left))
        h.host.corrections[left.bounds] = "明日は雨が降るらしい"
        h.controller.corrected(0)
        waitUntil("the corrected block to be sent") { h.service.calls == 2 && h.controller.progress == null }
        assertEquals(listOf("明日は雨が降るらしい"), h.service.inputs.last().blocks.map { it.text })
        assertNotNull(h.translation(0, left))
        assertNotNull("the other block kept its own", h.translation(0, right))
    }

    @Test
    fun aStoppedPageSendsNothingOnItsOwnAfterAnEdit() = withController { scope ->
        // The answer streams slowly, so 停止 lands while it is on its way.
        val slow = CountingService(MockPageTranslationService(streams = true, pieceDelayMillis = 400))
        val h = Harness(scope, root, slow)
        val first = page(0, right, left)
        h.host.currentPage = 0
        h.controller.pageSettled(0)
        h.controller.request()
        waitUntil("the confirmation") { h.controller.confirmation != null }
        h.controller.confirm(keepsOn = false)
        h.controller.scanned(first)
        waitUntil("the request") { slow.calls == 1 }
        h.controller.stop()
        assertNull(h.controller.progress)
        assertNull("what was arriving is not kept", h.translation(0, right))

        h.host.corrections[left.bounds] = "明日は雨が降るらしい"
        h.controller.corrected(0)
        settle()
        assertEquals("a stopped page is not translated on its own", 1, slow.calls)
        assertNull(h.controller.progress)
    }

    // MARK: Source language

    @Test
    fun thePageIsSentFromWhatMostOfItIsInAndBlocksInTheTargetStay() = withController { scope ->
        val h = Harness(scope, root)
        val english = block(100, 400, 400, 500, read("Good morning", MangaTextLanguage.ENGLISH))
        val chinese = block(600, 400, 900, 500, read("早上好啊朋友们", MangaTextLanguage.CHINESE))
        h.translate(page(0, right, left, english, chinese))
        val sent = h.service.inputs.single()
        assertEquals(LanguageCode.JAPANESE, sent.sourceLanguage)
        assertFalse("a block already in the target language is not sent", sent.blocks.any { it.text == "早上好啊朋友们" })
        assertEquals(3, sent.blocks.size)

        // A source fixed in the settings is used as it is.
        val fixed = Harness(scope, root)
        fixed.host.fixed = LanguageCode.ENGLISH
        fixed.translate(page(5, right, english))
        assertEquals(LanguageCode.ENGLISH, fixed.service.inputs.single().sourceLanguage)
    }

    // MARK: The confirmation's hint (as iOS)

    @Test
    fun theConfirmationSaysThePageIsBeingReadThenWhatItCostsOrThatItCouldNotBeRead() = withController { scope ->
        val h = Harness(scope, root)
        h.host.currentPage = 0
        h.controller.pageSettled(0)
        h.controller.request()
        waitUntil("the confirmation") { h.controller.confirmation != null }
        val reading = checkNotNull(h.controller.confirmation)
        assertEquals(ComicPageTranslationPolicy.READING_HINT, reading.hint)
        assertTrue(reading.isReading)

        // Read: the plan takes the hint's place.
        h.controller.scanned(page(0, right, left))
        waitUntil("the plan") { h.controller.confirmation?.hint == null }
        val planned = checkNotNull(h.controller.confirmation)
        assertFalse(planned.isReading)
        assertTrue(planned.message, planned.message.contains("次请求"))
        h.controller.cancelConfirmation()

        // Could not be read: said so, and confirming reads it again.
        h.host.currentPage = 1
        h.controller.pageSettled(1)
        h.controller.request()
        waitUntil("the confirmation of page 1") { h.controller.confirmation?.page == 1 }
        h.controller.scanFailed(1)
        val unreadable = checkNotNull(h.controller.confirmation)
        assertEquals(ComicPageTranslationPolicy.UNREADABLE_HINT, unreadable.hint)
        assertFalse(unreadable.isReading)
        assertEquals(0, h.service.calls)
    }
}
