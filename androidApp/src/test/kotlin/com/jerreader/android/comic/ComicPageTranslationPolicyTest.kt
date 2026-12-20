package com.jerreader.android.comic

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.library.ReaderOutlinePathCommand
import com.jerreader.shared.library.ReaderSelectionRect
import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaPixelRect
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.translation.MangaPageTranslationFailure
import com.jerreader.shared.translation.MangaPageTranslationPlan
import com.jerreader.shared.translation.MangaPageTranslationPolicy
import com.jerreader.shared.translation.TranslationFailure
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.5.0 整页翻译: which blocks of a page are sent and in what order, that a
 * page picture is always found under the same fingerprint, that correcting
 * one block forgets only its own translation, and when 「本次阅读一直开着」
 * gives up. Also the comic selection drawn as one outline.
 */
class ComicPageTranslationPolicyTest {
    // MARK: Fingerprint

    private fun page(width: Int = 320, height: Int = 480, fill: Int = 200): ByteArray =
        ByteArray(width * height) { fill.toByte() }

    @Test
    fun theSamePictureAlwaysHasTheSameFingerprint() {
        val pixels = page()
        val first = ComicPageTranslationPolicy.fingerprint(MangaGrayImage(320, 480, pixels.copyOf()))
        val second = ComicPageTranslationPolicy.fingerprint(MangaGrayImage(320, 480, pixels.copyOf()))
        assertEquals(first, second)
        assertEquals(32, first.length)
        assertTrue(first.all { it in '0'..'9' || it in 'a'..'f' })

        // One grey a shade off (a picture decoded again) leaves its cell's mean where it was.
        val noisy = pixels.copyOf().also { it[5 * 320 + 5] = 201.toByte() }
        assertEquals(first, ComicPageTranslationPolicy.fingerprint(MangaGrayImage(320, 480, noisy)))
    }

    @Test
    fun anotherPictureHasAnotherFingerprint() {
        val plain = ComicPageTranslationPolicy.fingerprint(MangaGrayImage(320, 480, page()))
        // A dark balloon outline drawn somewhere on it.
        val drawn = page().also { pixels ->
            for (y in 100 until 160) for (x in 40 until 140) pixels[y * 320 + x] = 20.toByte()
        }
        assertNotEquals(plain, ComicPageTranslationPolicy.fingerprint(MangaGrayImage(320, 480, drawn)))
        // A spread of the same grey is not the page.
        val spread = ComicPageTranslationPolicy.fingerprint(MangaGrayImage(480, 320, page(480, 320)))
        assertNotEquals(plain, spread)
    }

    // MARK: Which blocks

    private fun read(
        text: String,
        soundEffect: Boolean = false,
        vertical: Boolean = true,
        partial: Boolean = false,
        language: MangaTextLanguage = MangaTextLanguage.JAPANESE
    ) = MangaReadBlock(
        text = text,
        isEnclosed = true,
        isManual = false,
        isSoundEffect = soundEffect,
        bounds = ComicUnitRect(0.0, 0.0, 0.1, 0.1),
        textBounds = ComicUnitRect(0.0, 0.0, 0.1, 0.1),
        isVertical = vertical,
        language = language,
        isPartial = partial
    )

    /** A block on a 1000 x 1000 analysis page; its unit bounds follow its pixels. */
    private fun block(
        minX: Int,
        minY: Int,
        maxX: Int,
        maxY: Int,
        read: MangaReadBlock?,
        furniture: Boolean = false,
        inverted: Boolean = false
    ) = ComicPageScanBlock(
        bounds = ComicUnitRect(minX / 1000.0, minY / 1000.0, (maxX - minX + 1) / 1000.0, (maxY - minY + 1) / 1000.0),
        pixelBounds = MangaPixelRect(minX, minY, maxX, maxY),
        block = read,
        isFurniture = furniture,
        isInverted = inverted
    )

    private val right = block(600, 50, 900, 300, read("おはよう"))
    private val left = block(100, 60, 400, 290, read("げんきですか"))
    private val unread = block(450, 400, 550, 500, null)
    private val sound = block(700, 450, 950, 600, read("ドン", soundEffect = true))
    private val folio = block(480, 960, 520, 990, read("12"), furniture = true)
    private val blank = block(100, 450, 300, 600, read("  "))
    private val face = block(300, 650, 500, 800, read("ロロ"))
    private val caption = block(100, 850, 900, 940, read("そのころ", vertical = false), inverted = true)

    private val scan = ComicPageScan(
        page = 3,
        fingerprint = "page-a",
        analysisWidth = 1000,
        analysisHeight = 1000,
        blocks = listOf(right, left, unread, sound, folio, blank, face, caption)
    )

    /** Everything read counts as believable here; [theBelievableAreLeftAndPartialOnesOut] tests the filter. */
    private fun items(
        rightToLeft: Boolean = true,
        notText: Set<ComicUnitRect> = setOf(face.bounds),
        corrections: Map<ComicUnitRect, String> = emptyMap(),
        page: ComicPageScan = scan,
        isPlausible: (String, LanguageCode?) -> Boolean = { _, _ -> true }
    ) = ComicPageTranslationPolicy.items(
        page,
        rightToLeft = rightToLeft,
        isNotText = { bounds -> bounds in notText },
        correction = { bounds, _ -> corrections[bounds] },
        isPlausible = isPlausible
    )

    @Test
    fun onlyReadBalloonsAndCaptionsAreSentInReadingOrder() {
        val items = items()
        assertEquals(listOf("おはよう", "げんきですか", "そのころ"), items.map { it.text })
        assertEquals(listOf(1, 2, 3), items.map { it.number })
        assertEquals(listOf(0, 1, 7), items.map { it.scanIndex })
        assertEquals(listOf(false, false, true), items.map { it.isCaption })
        assertEquals(listOf(true, true, false), items.map { it.isVertical })

        // Left to right: the left balloon of the top row comes first.
        assertEquals(listOf("げんきですか", "おはよう", "そのころ"), items(rightToLeft = false).map { it.text })
        // Nothing marked as not text: what was read in the "face" is sent too.
        assertTrue(items(notText = emptySet()).any { it.text == "ロロ" })
    }

    @Test
    fun theBelievableAreLeftAndPartialOnesOut() {
        // 2.5.0: what the shared plausibility check refuses is not sent, nor a
        // block read only in part; a correction makes either count again.
        val partial = block(600, 650, 900, 800, read("ぜんぶよめ", partial = true))
        val page = ComicPageScan(3, "page-b", 1000, 1000, listOf(right, left, partial))
        val refused = items(notText = emptySet(), page = page, isPlausible = { text, _ -> text != "おはよう" })
        assertEquals(listOf("げんきですか"), refused.map { it.text })
        assertEquals(listOf(1), refused.map { it.number })
        val corrected = items(
            notText = emptySet(),
            page = page,
            corrections = mapOf(right.bounds to "おはよう！", partial.bounds to "ぜんぶよめた"),
            isPlausible = { text, _ -> text != "おはよう" }
        )
        assertEquals(setOf("おはよう！", "げんきですか", "ぜんぶよめた"), corrected.map { it.text }.toSet())

        // The masks for erasing are taken only for what is sent.
        assertFalse(ComicPageTranslationPolicy.isCandidate(read("ドン", soundEffect = true), false, null) { _, _ -> true })
        assertFalse(ComicPageTranslationPolicy.isCandidate(read("12"), true, null) { _, _ -> true })
        assertFalse(ComicPageTranslationPolicy.isCandidate(read("ぜん", partial = true), false, null) { _, _ -> true })
        assertTrue(ComicPageTranslationPolicy.isCandidate(read("ぜん", partial = true), false, "ぜんぶ") { _, _ -> false })
        assertFalse(ComicPageTranslationPolicy.isCandidate(null, false, "ぜんぶ") { _, _ -> true })
    }

    // MARK: Source language (2.5.0, as iOS)

    @Test
    fun theSourceIsTheFixedOneOrWhatMostBlocksAreIn() {
        val japanese = block(600, 50, 900, 300, read("おはよう"))
        val english = block(100, 60, 400, 290, read("HELLO", language = MangaTextLanguage.ENGLISH))
        val english2 = block(100, 400, 400, 500, read("THERE", language = MangaTextLanguage.ENGLISH))
        val chinese = block(600, 400, 900, 500, read("你好", language = MangaTextLanguage.CHINESE))
        val page = ComicPageScan(3, "page-c", 1000, 1000, listOf(japanese, english, english2, chinese))
        val all = items(notText = emptySet(), page = page)
        val target = LanguageCode.CHINESE_SIMPLIFIED
        assertEquals(LanguageCode.ENGLISH, ComicPageTranslationPolicy.sourceLanguage(null, all, target))
        // A source fixed in the settings wins.
        assertEquals(LanguageCode.JAPANESE, ComicPageTranslationPolicy.sourceLanguage(LanguageCode.JAPANESE, all, target))
        // A block already in the target language is skipped on its own, never sent.
        val pending = ComicPageTranslationPolicy.pending(all, emptySet(), target)
        assertEquals(setOf("おはよう", "HELLO", "THERE"), pending.map { it.text }.toSet())
        // Equal counts: the one that comes first in reading order.
        val tie = items(notText = emptySet(), page = ComicPageScan(3, "page-d", 1000, 1000, listOf(japanese, english)))
        assertEquals(LanguageCode.JAPANESE, ComicPageTranslationPolicy.sourceLanguage(null, tie, target))
        // Everything already in the target language: nothing to translate from.
        val onlyChinese = items(notText = emptySet(), page = ComicPageScan(3, "page-e", 1000, 1000, listOf(chinese)))
        assertEquals(null, ComicPageTranslationPolicy.sourceLanguage(null, onlyChinese, target))
    }

    @Test
    fun aCorrectionForgetsOnlyItsOwnBlock() {
        val before = items()
        val after = items(corrections = mapOf(left.bounds to "元気ですか"))
        assertEquals("元気ですか", after[1].text)
        assertEquals(before[0].key, after[0].key)
        assertEquals(before[2].key, after[2].key)
        assertEquals(setOf(before[1].key), ComicPageTranslationPolicy.staleKeys(before, after))
        // Only the corrected block is translated again.
        val translated = before.map { it.key }.toSet()
        assertEquals(listOf(after[1]), ComicPageTranslationPolicy.pending(after, translated))

        // Marking a block as not text forgets it and sends nothing new.
        val marked = items(notText = setOf(face.bounds, right.bounds))
        assertEquals(setOf(before[0].key), ComicPageTranslationPolicy.staleKeys(before, marked))
        assertTrue(ComicPageTranslationPolicy.pending(marked, translated).isEmpty())
        assertEquals(listOf(1, 2), marked.map { it.number })
    }

    @Test
    fun theStoreKeepsTheOtherBlocksOfACorrectedPage() {
        val root = Files.createTempDirectory("comic-page-policy").toFile()
        try {
            val store = ComicPageTranslationStore(root) { 1_800_000_000_000L }
            val book = "8F0B1C6E-2D7A-4C1B-9E3F-00000000B001"
            val key = ComicPageTranslationKey(
                pageFingerprint = scan.fingerprint,
                targetLanguage = com.jerreader.shared.domain.LanguageCode.CHINESE_SIMPLIFIED,
                providerVersion = "mock-v1"
            )
            val before = items()
            assertTrue(store.save(before.associate { it.key to "译 ${it.number}" }, "mock", key, book))
            val after = items(corrections = mapOf(left.bounds to "元気ですか"))
            assertTrue(store.invalidate(ComicPageTranslationPolicy.staleKeys(before, after), scan.fingerprint, book))
            val kept = store.translations(key, book).mapValues { it.value.text }
            assertEquals(mapOf(before[0].key to "译 1", before[2].key to "译 3"), kept)
            assertEquals(listOf(after[1]), ComicPageTranslationPolicy.pending(after, kept.keys))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun thePreviousPageGivesItsLastThreeBlocks() {
        val items = items(notText = emptySet())
        val translations = mapOf(items.last().key to "那时")
        val tail = ComicPageTranslationPolicy.tail(items, translations)
        assertEquals(3, tail.size)
        assertEquals(items.takeLast(3).map { it.text }, tail.map { it.text })
        assertEquals("那时", tail.last().translation)
        assertEquals(null, tail.first().translation)
    }

    // MARK: Words

    @Test
    fun theConfirmationSaysWhatIsSentAndWhatItCosts() {
        assertEquals(
            "用本机翻译这一页识别出的文字，不消耗 token。",
            ComicPageTranslationPolicy.confirmationMessage(null, null)
        )
        assertEquals(
            "会把这一页识别出的文字发给 DeepSeek，会消耗 AI 的 token；只发文字，不发图片。",
            ComicPageTranslationPolicy.confirmationMessage("DeepSeek", null)
        )
        val whole = MangaPageTranslationPlan(MangaPageTranslationPlan.Mode.WHOLE_PAGE, 1, 3, 42)
        assertEquals(
            "会把这一页识别出的文字发给 DeepSeek，会消耗 AI 的 token；只发文字，不发图片。约 42 字，1 次请求。",
            ComicPageTranslationPolicy.confirmationMessage("DeepSeek", whole)
        )
        val perBlock = MangaPageTranslationPlan(MangaPageTranslationPlan.Mode.PER_BLOCK, 5, 5, 60)
        assertEquals("共 5 段，会发 5 次请求", ComicPageTranslationPolicy.planLine(perBlock))
        assertEquals(
            "识字 2/5",
            ComicPageTranslationPolicy.progressLabel(ComicPageTranslationProgress.Reading(0, 2, 5))
        )
        assertEquals("翻译中…", ComicPageTranslationPolicy.progressLabel(ComicPageTranslationProgress.Translating(0)))
    }

    // MARK: 本次阅读一直开着

    // The rule is the same on iOS: a lasting failure stops at once; two pages
    // in a row failing in the same way (the shared failureCategory) stop too.

    private fun category(error: Throwable) = MangaPageTranslationPolicy.failureCategory(error)

    @Test
    fun theSameFailureOnTwoPagesInARowStops() {
        val tracker = ComicPageTranslationStopTracker()
        val unavailable = category(TranslationFailure.ServiceUnavailable)
        assertFalse(tracker.failed(4, unavailable, lasting = false))
        assertTrue(tracker.failed(5, unavailable, lasting = false))
    }

    @Test
    fun aRetryOfTheSamePageOrAnotherFailureDoesNotStop() {
        val tracker = ComicPageTranslationStopTracker()
        val unavailable = category(TranslationFailure.ServiceUnavailable)
        assertFalse(tracker.failed(4, unavailable, lasting = false))
        // 重试 on the same page.
        assertFalse(tracker.failed(4, unavailable, lasting = false))
        // Another failure on the next page.
        val format = category(MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.FORMAT_MISMATCH))
        assertNotEquals(unavailable, format)
        assertFalse(tracker.failed(5, format, lasting = false))
        // A page that translates in between clears the record.
        tracker.succeeded()
        assertFalse(tracker.failed(6, format, lasting = false))
        tracker.reset()
        assertFalse(tracker.failed(7, format, lasting = false))
    }

    @Test
    fun aLastingFailureStopsAtOnce() {
        val tracker = ComicPageTranslationStopTracker()
        val refused = TranslationFailure.ProviderRejected("401")
        assertTrue(tracker.failed(4, category(refused), lasting = true))
    }

    // MARK: Selection outline

    @Test
    fun aBalloonsColumnsAndTheirReadingsAreOneOutline() {
        val frame = ComicSelectionOutline.Frame(originX = 10.0, originY = 20.0, width = 1000.0, height = 1500.0)
        // Two columns of a vertical balloon, apart, of different lengths; a reading to the right of the first.
        val columns = listOf(
            ComicUnitRect(0.60, 0.10, 0.03, 0.12),
            ComicUnitRect(0.55, 0.10, 0.03, 0.08)
        )
        val readings = listOf(ComicUnitRect(0.635, 0.12, 0.012, 0.02))
        val commands = ComicSelectionOutline.commands(
            frame,
            columns,
            readings,
            vertical = true,
            glyphSize = 0.03
        )
        assertEquals(1, commands.count { it is ReaderOutlinePathCommand.MoveTo })
        assertEquals(1, commands.count { it == ReaderOutlinePathCommand.Close })
        val xs = commands.flatMap { command ->
            when (command) {
                is ReaderOutlinePathCommand.MoveTo -> listOf(command.x)
                is ReaderOutlinePathCommand.LineTo -> listOf(command.x)
                is ReaderOutlinePathCommand.CubicTo -> listOf(command.x1, command.x2, command.x)
                ReaderOutlinePathCommand.Close -> emptyList()
            }
        }
        // In view pixels, and taking in the reading.
        val readingRight = 10.0 + (0.635 + 0.012) * 1000.0
        assertTrue("outline ends at ${xs.max()}, reading at $readingRight", xs.max() >= readingRight)
        assertTrue(xs.min() <= 10.0 + 0.55 * 1000.0)

        // A sound effect: one box round its glyphs, readings left out.
        val boxed = ComicSelectionOutline.commands(
            frame,
            columns,
            readings,
            vertical = true,
            glyphSize = 0.03,
            boxed = true,
            boxBounds = ComicUnitRect(0.5, 0.5, 0.2, 0.1)
        )
        assertEquals(1, boxed.count { it is ReaderOutlinePathCommand.MoveTo })
        assertTrue(ComicSelectionOutline.commands(frame, emptyList(), emptyList(), vertical = true, glyphSize = 0.0).isEmpty())
    }

    // The two cases iOS `ComicSelectionShape` is checked on (2.5.0).

    @Test
    fun eachReadingGoesWithTheColumnNearestIt() {
        // Three columns of a vertical balloon in view pixels; a reading right of the middle one.
        val base = listOf(
            ReaderSelectionRect(300.0, 100.0, 30.0, 200.0),
            ReaderSelectionRect(250.0, 100.0, 30.0, 200.0),
            ReaderSelectionRect(200.0, 100.0, 30.0, 200.0)
        )
        val reading = ReaderSelectionRect(282.0, 150.0, 12.0, 30.0)
        assertEquals(1, ComicSelectionOutline.nearestLine(base, reading, vertical = true))
        // Horizontal lines: across the lines is up and down.
        val rows = listOf(ReaderSelectionRect(0.0, 0.0, 200.0, 30.0), ReaderSelectionRect(0.0, 50.0, 200.0, 30.0))
        assertEquals(1, ComicSelectionOutline.nearestLine(rows, ReaderSelectionRect(40.0, 40.0, 30.0, 10.0), vertical = false))
        // Equal distance: the first.
        assertEquals(0, ComicSelectionOutline.nearestLine(rows, ReaderSelectionRect(40.0, 34.0, 30.0, 12.0), vertical = false))

        // The outline takes the reading in without a glyph size: padded by the columns' own thickness.
        val frame = ComicSelectionOutline.Frame(0.0, 0.0, 1000.0, 1000.0)
        val commands = ComicSelectionOutline.commands(
            frame,
            lines = base.map { ComicUnitRect(it.x / 1000.0, it.y / 1000.0, it.width / 1000.0, it.height / 1000.0) },
            furigana = listOf(ComicUnitRect(0.282, 0.15, 0.012, 0.03)),
            vertical = true
        )
        assertEquals(1, commands.count { it is ReaderOutlinePathCommand.MoveTo })
    }

    @Test
    fun soundEffectsGetARoundedBoxPaddedAndRoundedWithinLimits() {
        // Short side 100: padding 6 (0.08 = 8, capped at 6), radius 10 (0.12 = 12, capped at 10).
        val large = ComicSelectionOutline.box(ReaderSelectionRect(100.0, 100.0, 300.0, 100.0))!!
        assertEquals(94.0, large.rect.x, 1e-9)
        assertEquals(112.0, large.rect.height, 1e-9)
        assertEquals(312.0, large.rect.width, 1e-9)
        assertEquals(10.0, large.radius, 1e-9)
        // Short side 20: padding 2 (1.6 raised to 2), radius 3 (2.4 raised to 3).
        val small = ComicSelectionOutline.box(ReaderSelectionRect(0.0, 0.0, 20.0, 60.0))!!
        assertEquals(2.0, -small.rect.x, 1e-9)
        assertEquals(3.0, small.radius, 1e-9)
        // Short side 50: padding 4, radius 6.
        val middle = ComicSelectionOutline.box(ReaderSelectionRect(0.0, 0.0, 50.0, 80.0))!!
        assertEquals(4.0, -middle.rect.x, 1e-9)
        assertEquals(6.0, middle.radius, 1e-9)
        assertEquals(null, ComicSelectionOutline.box(ReaderSelectionRect(0.0, 0.0, 0.0, 10.0)))

        // As drawing steps: one closed ring of four rounded corners.
        val commands = ComicSelectionOutline.commands(
            ComicSelectionOutline.Frame(0.0, 0.0, 1000.0, 1000.0),
            lines = emptyList(),
            furigana = emptyList(),
            vertical = true,
            boxed = true,
            boxBounds = ComicUnitRect(0.1, 0.1, 0.3, 0.1)
        )
        assertEquals(4, commands.count { it is ReaderOutlinePathCommand.CubicTo })
        assertEquals(1, commands.count { it == ReaderOutlinePathCommand.Close })
    }

    @Test
    fun manualCardUsesOnlyTheSmallestBalloonContainingTheSelection() {
        val crop = ComicUnitRect(0.4, 0.3, 0.2, 0.2)
        val ink = ComicUnitRect(0.42, 0.32, 0.14, 0.16)
        val balloon = ComicUnitRect(0.3, 0.2, 0.4, 0.4)
        val neighbour = ComicUnitRect(0.6, 0.1, 0.2, 0.2)
        val panel = ComicUnitRect(0.0, 0.0, 1.0, 0.85)
        val block = read("いつ？").copy(
            isManual = true, isEnclosed = false, bounds = crop, textBounds = ink, lines = listOf(ink)
        )
        val avoided = block.cardAvoidanceBounds(listOf(panel, neighbour, balloon))
        assertEquals(balloon.x, avoided.x, 1e-9)
        assertEquals(balloon.y, avoided.y, 1e-9)
        assertEquals(balloon.width, avoided.width, 1e-9)
        assertEquals(balloon.height, avoided.height, 1e-9)
        assertEquals(block.cardAvoidanceBounds(), block.cardAvoidanceBounds(listOf(neighbour)))
        assertEquals(crop, block.bounds)
        assertEquals(ink, block.textBounds)
    }

    @Test
    fun cardReservesBubbleAndAnyProtrudingReading() {
        val block = read("いつ？").copy(
            isEnclosed = true, bounds = ComicUnitRect(0.25, 0.1, 0.5, 0.45),
            lines = listOf(ComicUnitRect(0.5, 0.2, 0.15, 0.21)),
            furigana = listOf(ComicUnitRect(0.74, 0.22, 0.02, 0.03))
        )
        val area = block.cardAvoidanceBounds()
        assertEquals(0.25, area.x, 1e-9)
        assertEquals(0.76, area.x + area.width, 1e-9)
        assertEquals(0.45, area.height, 1e-9)
    }

    @Test
    fun aCardKeepsClearOfTheReadingsToo() {
        val block = read("かんじ").copy(
            lines = listOf(ComicUnitRect(0.5, 0.1, 0.03, 0.2)),
            furigana = listOf(ComicUnitRect(0.535, 0.12, 0.01, 0.03))
        )
        val bounds = ComicSelectionOutline.avoidBounds(block, block.highlightRects)!!
        assertEquals(0.545, bounds.x + bounds.width, 1e-9)
        assertEquals(0.5, bounds.x, 1e-9)
    }
}
