package com.jerreader.shared.parity

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.manga.MangaBlob
import com.jerreader.shared.manga.MangaCellShape
import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaLocateOutcome
import com.jerreader.shared.manga.MangaPageAnalysis
import com.jerreader.shared.manga.MangaPixelRect
import com.jerreader.shared.manga.MangaTextCrops
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextLocation
import com.jerreader.shared.manga.MangaTextLocator
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.manga.MangaTextRules
import com.jerreader.shared.manga.MangaTextSource
import com.jerreader.shared.manga.MobiByteRange
import com.jerreader.shared.manga.MobiComicExtractor
import java.io.File
import java.nio.charset.Charset
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs shared/parity/manga_text.json and shared/parity/mobi_comic.json against
 * the Kotlin comic rules (2.2.0), check for check the way the iOS host suite
 * `manga-text` (scripts/test_manga_text.swift) runs them against the Swift
 * rules: the same page rasterisation, the same assertions. Failures are
 * collected so one run lists every case that disagrees.
 */
class MangaTextParityTest {
    private companion object {
        /** SHA-256 of the 3413 simplified-only Han characters in code-point order (2.9.0; iOS has the same). */
        const val SIMPLIFIED_ONLY_SHA256 = "9659942e693e8601003d616d8e0c78e740c15d0f977d83cb7d1b279abe96a84f"
    }

    private class Checks(private val suite: String) {
        private var count = 0
        private val failures = ArrayList<String>()

        fun expect(condition: Boolean, message: () -> String) {
            count += 1
            if (!condition) failures.add(message())
        }

        fun finish() {
            println("$suite: ${count - failures.size} of $count checks passed")
            assertTrue(
                failures.isEmpty(),
                "$suite: ${failures.size} of $count checks failed:\n" + failures.joinToString("\n")
            )
        }
    }

    @Test
    fun mangaTextMatchesFixtures() {
        val root = fixture("manga_text.json")
        val checks = Checks("manga-text")

        // 2.9.0: shortPages are pages of the same kind, for the glyph size and short balloons.
        for (page in root.getJSONArray("pages").objects() + (root.optJSONArray("shortPages")?.objects() ?: emptyList())) {
            val name = page.getString("name")
            val lang = language(page.nullableString("language") ?: "japanese")
            val image = draw(page)
            val analysis = MangaPageAnalysis(image)
            var inverted: MangaPageAnalysis? = null
            for (tap in page.getJSONArray("taps").objects()) {
                val x = tap.getInt("x")
                val y = tap.getInt("y")
                val expected = tap.getJSONObject("expected")
                val dark = MangaTextLocator.isDark(image, x, y)
                val target = if (dark) {
                    inverted ?: MangaPageAnalysis(image.inverted()).also { inverted = it }
                } else {
                    analysis
                }
                val label = "$name tap ($x,$y)"
                when (
                    val outcome = MangaTextLocator.locate(
                        target,
                        x,
                        y,
                        isInverted = dark,
                        detectsFurigana = lang.detectsFurigana,
                        allowsVertical = lang.supportsVerticalText
                    )
                ) {
                    is MangaLocateOutcome.Text -> {
                        checkLocation(checks, outcome.location, expected, label)
                        checkSegments(checks, target, outcome.location, x, y, expected, lang, label)
                    }
                    is MangaLocateOutcome.NothingFound -> {
                        val localFound = if (!dark) {
                            MangaTextLocator.coloredBoxAnalysis(image, x, y, analysis.whiteThreshold)?.let { local ->
                                (MangaTextLocator.locate(
                                    local.analysis,
                                    local.tapX,
                                    local.tapY,
                                    isInverted = false,
                                    detectsFurigana = lang.detectsFurigana,
                                    allowsVertical = lang.supportsVerticalText
                                ) as? MangaLocateOutcome.Text)?.location
                            }
                        } else {
                            null
                        }
                        checkLocation(checks, localFound, expected, label)
                    }
                }
            }
            for (manual in page.optJSONArray("manual")?.objects() ?: emptyList()) {
                val values = manual.getJSONArray("rect").ints()
                val rect = MangaPixelRect(minX = values[0], minY = values[1], maxX = values[2], maxY = values[3])
                // As the reader does on a page that is not dark there (2.2.3):
                // a coloured caption is read on a locally stretched copy.
                val target = MangaTextLocator.manualTarget(
                    analysis,
                    rect,
                    detectsFurigana = lang.detectsFurigana,
                    allowsVertical = lang.supportsVerticalText
                )
                checkLocation(
                    checks,
                    target?.let { pageLocation(it.location, it.offsetX, it.offsetY) },
                    manual.getJSONObject("expected"),
                    "$name manual $values"
                )
            }
            val enclosed = MangaTextLocator.enclosedRegions(
                analysis,
                detectsFurigana = lang.detectsFurigana,
                allowsVertical = lang.supportsVerticalText
            )
            val enclosedCount = page.getInt("enclosedCount")
            checks.expect(enclosed.size == enclosedCount) {
                "$name: ${enclosed.size} enclosed regions, expected $enclosedCount"
            }
            // 2.6.0: the sources of `pageTextBlocks`, in order; optionally their glyph boxes and margin flags.
            val pageSources = page.optJSONArray("pageBlocks")?.strings()
            if (pageSources != null) {
                val blocks = MangaTextLocator.pageTextBlocks(
                    analysis,
                    detectsFurigana = lang.detectsFurigana,
                    allowsVertical = lang.supportsVerticalText
                )
                val found = blocks.map { it.source.rawValue }
                checks.expect(found == pageSources) { "$name: page blocks $found, expected $pageSources" }
                val margin = page.optJSONArray("pageMargin")?.booleans()
                if (margin != null) {
                    val foundMargin = MangaTextLocator.marginFurniture(analysis, blocks)
                    checks.expect(foundMargin == margin) { "$name: margin furniture $foundMargin, expected $margin" }
                }
                val boundsArray = page.optJSONArray("pageBlockBounds")
                if (boundsArray != null) {
                    val wanted = List(boundsArray.length()) { boundsArray.getJSONArray(it).ints() }
                    val boxes = blocks.map { listOf(it.textBounds.minX, it.textBounds.minY, it.textBounds.maxX, it.textBounds.maxY) }
                    checks.expect(boxes == wanted) { "$name: page block boxes $boxes, expected $wanted" }
                }
                // 2.9.0: which blocks are short balloons, and their glyph sizes.
                page.optJSONArray("pageShortBalloon")?.booleans()?.let { wantedShort ->
                    val foundShort = blocks.map { MangaTextLocator.isShortBalloon(analysis, it) }
                    checks.expect(foundShort == wantedShort) { "$name: short balloons $foundShort, expected $wantedShort" }
                }
                page.optJSONArray("pageGlyphSizes")?.let { sizes ->
                    val wantedSizes = List(sizes.length()) { sizes.getDouble(it) }
                    val foundSizes = blocks.map { it.layout.glyphSize }
                    checks.expect(foundSizes == wantedSizes) {
                        "$name: page block glyph sizes $foundSizes, expected $wantedSizes"
                    }
                }
            }
            val minimum = page.nullableInt("restackedWidthAtLeast")
            val first = enclosed.firstOrNull()
            if (minimum != null && first != null) {
                val restacked = MangaTextCrops.restackedVertical(analysis, first)
                checks.expect((restacked?.width ?: 0) >= minimum) { "$name: restacked width ${restacked?.width ?: 0}" }
                checks.expect((restacked?.height ?: Int.MAX_VALUE) < (restacked?.width ?: 0)) {
                    "$name: restacked line is not horizontal"
                }
            }
            val restackedSpec = page.optJSONObject("restacked")
            if (restackedSpec != null && first != null) {
                val restacked = MangaTextCrops.restackedVertical(analysis, first)
                checks.expect(restacked != null) { "$name: restacked is null" }
                if (restacked != null) {
                    restackedSpec.nullableInt("minWidth")?.let { minW ->
                        checks.expect(restacked.width >= minW) { "$name: restacked width ${restacked.width} < $minW" }
                    }
                    restackedSpec.nullableInt("minHeight")?.let { minH ->
                        checks.expect(restacked.height >= minH) { "$name: restacked height ${restacked.height} < $minH" }
                    }
                    val segments = restackedSegments(restacked)
                    for (seg in restackedSpec.optJSONArray("segments")?.objects() ?: emptyList()) {
                        val index = seg.getInt("index")
                        val wantW = seg.getInt("width")
                        val wantH = seg.getInt("height")
                        val belowCenter = seg.nullableBoolean("belowCenter") == true
                        checks.expect(index < segments.size) {
                            "$name: restacked segment $index missing (count ${segments.size})"
                        }
                        if (index < segments.size) {
                            val box = segments[index]
                            checks.expect(box.width == wantW && box.height == wantH) {
                                "$name: segment $index size ${box.width}x${box.height}, expected ${wantW}x$wantH"
                            }
                            if (belowCenter) {
                                checks.expect(box.centerY > restacked.height.toDouble() / 2.0 + 2.0) {
                                    "$name: segment $index centerY ${box.centerY} not below center ${restacked.height.toDouble() / 2.0}"
                                }
                            }
                        }
                    }
                }
            }
            // 2.5.0 §2: the shapes of the first block's character cells and
            // which of them are turned in the restacked line.
            val expectedCells = page.optJSONArray("cells")?.strings()
            if (expectedCells != null && first != null) {
                val cells = MangaTextCrops.verticalCells(analysis, first)
                val shapes = cells.map { it.shape.rawValue }
                checks.expect(shapes == expectedCells) { "$name: cells $shapes, expected $expectedCells" }
                val rotated = page.optJSONArray("cellsRotated")?.ints()
                if (rotated != null) {
                    val turned = cells.indices.filter { cells[it].rotates }
                    checks.expect(turned == rotated) { "$name: turned cells $turned, expected $rotated" }
                }
            }
            if (first != null) {
                checks.expect(MangaTextCrops.enclosed(analysis, first) != null) { "$name: no enclosed crop" }
            }
        }

        for (item in root.getJSONArray("tidy").objects()) {
            val input = item.getString("input")
            val want = item.getString("output")
            val output = MangaTextPolicy.tidy(input, language(item.getString("language")))
            checks.expect(output == want) { "tidy ${quoted(input)} → ${quoted(output)}, expected ${quoted(want)}" }
        }

        val shiftJIS = Charset.forName("Shift_JIS")
        for (item in root.getJSONArray("plausible").objects()) {
            val text = item.getString("text")
            val freeText = item.getBoolean("freeText")
            val languageName = item.getString("language")
            val verdict = MangaTextPolicy.isPlausible(
                text,
                freeText = freeText,
                language = language(languageName),
                encodableInShiftJIS = { character -> shiftJIS.newEncoder().canEncode(character) }
            )
            checks.expect(verdict == item.getBoolean("expected")) {
                "plausible ${quoted(text)} ($languageName, free $freeText) → $verdict"
            }
        }

        for (item in root.getJSONArray("soundEffect").objects()) {
            val text = item.getString("text")
            val sourceName = item.getString("source")
            val source = requireNotNull(MangaTextSource.fromRawValue(sourceName)) { "unknown source $sourceName" }
            val verdict = MangaTextPolicy.isSoundEffect(text, source, MangaTextLanguage.JAPANESE)
            checks.expect(verdict == item.getBoolean("expected")) { "sound effect $text ($sourceName) → $verdict" }
        }

        for (item in root.getJSONArray("lookupForm").objects()) {
            val text = item.getString("text")
            val want = item.getString("expected")
            val form = MangaTextPolicy.soundEffectLookupForm(text)
            checks.expect(form == want) { "lookup form $text → $form, expected $want" }
        }

        for (item in root.getJSONArray("repairedSoundEffect").objects()) {
            val text = item.getString("text")
            val want = item.getString("expected")
            val form = MangaTextPolicy.repairedSoundEffect(text)
            checks.expect(form == want) { "repaired $text → $form, expected $want" }
        }

        for (item in root.getJSONArray("furniture").objects()) {
            val text = item.getString("text")
            val values = item.getJSONArray("bounds").ints()
            val rect = MangaPixelRect(minX = values[0], minY = values[1], maxX = values[2], maxY = values[3])
            val verdict = MangaTextPolicy.isPageFurniture(
                text,
                bounds = rect,
                pageWidth = item.getInt("width"),
                pageHeight = item.getInt("height")
            )
            checks.expect(verdict == item.getBoolean("expected")) { "furniture $text $values → $verdict" }
        }

        for (item in root.optJSONArray("chapterHeading")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val verdict = MangaTextPolicy.isChapterHeading(text)
            checks.expect(verdict == item.getBoolean("expected")) { "chapter heading ${quoted(text)} → $verdict" }
        }

        for (item in root.getJSONArray("readingOrder").objects()) {
            val rectArrays = item.getJSONArray("rects")
            val rects = List(rectArrays.length()) { index ->
                val values = rectArrays.getJSONArray(index).ints()
                MangaPixelRect(minX = values[0], minY = values[1], maxX = values[2], maxY = values[3])
            }
            val rightToLeft = item.getBoolean("rightToLeft")
            val want = item.getJSONArray("expected").ints()
            val order = MangaTextPolicy.readingOrder(rects, rightToLeft)
            checks.expect(order == want) { "reading order $rects rtl $rightToLeft → $order, expected $want" }
        }

        for (item in root.getJSONArray("context").objects()) {
            val texts: List<String?> = item.getJSONArray("texts").strings()
            val index = item.getInt("index")
            val want = item.nullableString("expected")
            val context = MangaTextPolicy.context(around = index, texts = texts)
            checks.expect(context == want) { "context $texts @$index → ${context?.let(::quoted)}" }
        }

        for (item in root.getJSONArray("resolvedLanguage").objects()) {
            val bookLanguage = item.nullableString("bookLanguage")
            val recognized = item.getString("recognized")
            val want = item.getString("expected")
            val resolved = MangaTextLanguage.resolved(bookLanguage, recognized)
            checks.expect(resolved.rawValue == want) {
                "resolved ${bookLanguage?.let(::quoted)} ${quoted(recognized)} → ${resolved.rawValue}, expected $want"
            }
        }

        for (item in root.optJSONArray("shapeRepair")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val shapeNames = item.getJSONArray("shapes").strings()
            val shapes = shapeNames.map { requireNotNull(MangaCellShape.fromRawValue(it)) { "unknown shape $it" } }
            val want = item.getString("expected")
            val shapeLanguage = item.nullableString("language") ?: "japanese"
            val output = MangaTextPolicy.repairedByShapes(text, shapes, language(shapeLanguage))
            checks.expect(output == want) {
                "shape repair ${quoted(text)} $shapeNames → ${quoted(output)}, expected ${quoted(want)}"
            }
        }

        // 2.5.0 review: the shapes, then the context rules where no cell settled a character.
        for (item in root.optJSONArray("repair")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val shapeNames = item.getJSONArray("shapes").strings()
            val shapes = shapeNames.map { requireNotNull(MangaCellShape.fromRawValue(it)) { "unknown shape $it" } }
            val languageName = item.getString("language")
            val vertical = item.getBoolean("vertical")
            val want = item.getString("expected")
            val output = MangaTextPolicy.repaired(text, shapes, vertical = vertical, language = language(languageName))
            checks.expect(output == want) {
                "repair ${quoted(text)} $shapeNames ($languageName, vertical $vertical) → ${quoted(output)}, expected ${quoted(want)}"
            }
        }

        // 2.5.0 review: whether a whole-page reading is worth erasing and translating.
        for (item in root.optJSONArray("plausiblePage")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val tag = item.nullableString("language")
            val want = item.getBoolean("expected")
            val verdict = MangaTextPolicy.isPlausiblePageTextForTag(text, tag)
            checks.expect(verdict == want) { "page text ${quoted(text)} (${tag ?: "unknown"}) → $verdict" }
            val code = tag?.let { LanguageCode.fromTag(it) }
            if (tag == null || code != null) {
                checks.expect(MangaTextPolicy.isPlausiblePageText(text, code) == want) {
                    "page text ${quoted(text)} (LanguageCode $code) → ${!want}"
                }
            }
        }

        // 2.6.0: the size a page is analysed at (long side 2200).
        for (item in root.optJSONArray("analysisSize")?.objects() ?: emptyList()) {
            val width = item.getInt("width")
            val height = item.getInt("height")
            val want = item.getJSONArray("expected").ints()
            val size = MangaTextRules.analysisSize(width, height, maximumSide = 2_200)
            checks.expect(listOf(size.first, size.second) == want) {
                "analysis size ${width}x$height → ${size.first}x${size.second}, expected $want"
            }
        }

        for (item in root.optJSONArray("contextRepair")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val languageName = item.getString("language")
            val vertical = item.getBoolean("vertical")
            val want = item.getString("expected")
            val output = MangaTextPolicy.repairedByContext(text, vertical = vertical, language = language(languageName))
            checks.expect(output == want) {
                "context repair ${quoted(text)} ($languageName, vertical $vertical) → ${quoted(output)}, expected ${quoted(want)}"
            }
        }

        for (item in root.optJSONArray("completeness")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val expectedCount = item.getInt("expected")
            val want = item.getDouble("value")
            val value = MangaTextPolicy.completeness(text, expectedCount)
            checks.expect(kotlin.math.abs(value - want) < 0.001) {
                "completeness ${quoted(text)} / $expectedCount → $value, expected $want"
            }
        }

        // 2.9.0: one letter and marks, the script a reading points to, and the glyph size.
        for (item in root.optJSONArray("shortUtterance")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val tag = item.nullableString("language")
            val verdict = MangaTextPolicy.isShortUtterance(text, tag)
            checks.expect(verdict == item.getBoolean("expected")) {
                "short utterance ${quoted(text)} (${tag ?: "unknown"}) → $verdict"
            }
        }

        for (item in root.optJSONArray("plausiblePageShort")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val tag = item.nullableString("language")
            val short = item.getBoolean("shortBalloon")
            val verdict = MangaTextPolicy.isPlausiblePageTextForTag(text, tag, shortBalloon = short)
            checks.expect(verdict == item.getBoolean("expected")) {
                "page text ${quoted(text)} (${tag ?: "unknown"}, short balloon $short) → $verdict"
            }
        }

        for (item in root.optJSONArray("scriptLanguage")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val found = MangaTextPolicy.scriptLanguage(text)?.rawValue
            val want = item.nullableString("expected")
            checks.expect(found == want) { "script language ${quoted(text)} → ${found ?: "nil"}, expected ${want ?: "nil"}" }
        }

        for (item in root.optJSONArray("mayBeChinese")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val verdict = MangaTextPolicy.mayBeChinese(text)
            checks.expect(verdict == item.getBoolean("expected")) { "may be Chinese ${quoted(text)} → $verdict" }
        }

        for (item in root.optJSONArray("clearlyChinese")?.objects() ?: emptyList()) {
            val text = item.getString("text")
            val short = item.getBoolean("shortBalloon")
            val verdict = MangaTextPolicy.isClearlyChinese(text, shortBalloon = short)
            checks.expect(verdict == item.getBoolean("expected")) {
                "clearly Chinese ${quoted(text)} (short balloon $short) → $verdict"
            }
        }

        // The simplified-only table: count, every character, and the SHA-256 of the characters in code-point order.
        root.optJSONObject("simplifiedOnly")?.let { table ->
            val characters = table.getString("characters")
            val ours = MangaTextPolicy.simplifiedOnlyHanziText
            checks.expect(ours.codePointCount(0, ours.length) == table.getInt("count")) {
                "simplified-only hanzi: ${ours.codePointCount(0, ours.length)}, expected ${table.getInt("count")}"
            }
            checks.expect(ours == characters) { "simplified-only hanzi differ from the fixture" }
            checks.expect(MangaTextPolicy.simplifiedOnlyHanzi.size == table.getInt("count")) {
                "simplified-only set: ${MangaTextPolicy.simplifiedOnlyHanzi.size}"
            }
            val ordered = ours.codePoints().sorted().toArray()
            checks.expect(String(ordered, 0, ordered.size) == ours) { "simplified-only hanzi are not in code-point order" }
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(ours.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }
            checks.expect(hex == SIMPLIFIED_ONLY_SHA256) { "simplified-only SHA-256 $hex, expected $SIMPLIFIED_ONLY_SHA256" }
        }

        // The glyph size of a block's blobs, given as [minX, minY, maxX, maxY] (area is the box's).
        for (item in root.optJSONArray("glyphSize")?.objects() ?: emptyList()) {
            val name = item.getString("name")
            val boxes = item.getJSONArray("blobs")
            val blobs = List(boxes.length()) { index ->
                val box = boxes.getJSONArray(index).ints()
                MangaBlob(
                    area = (box[2] - box[0] + 1) * (box[3] - box[1] + 1),
                    minX = box[0], minY = box[1], maxX = box[2], maxY = box[3]
                )
            }
            val size = MangaTextLocator.glyphSize(blobs)
            val want = item.getDouble("expected")
            checks.expect(size == want) { "glyph size $name → $size, expected $want" }
        }

        checks.expect(MangaTextPolicy.prefersDictionaryLookup("ドドド", isSoundEffect = true, language = MangaTextLanguage.JAPANESE)) {
            "bare sfx prefers dictionary"
        }
        checks.expect(MangaTextPolicy.prefersDictionaryLookup("シャコーン", isSoundEffect = false, language = MangaTextLanguage.JAPANESE)) {
            "enclosed katakana sfx prefers dictionary"
        }
        checks.expect(!MangaTextPolicy.prefersDictionaryLookup("コーヒー！！", isSoundEffect = false, language = MangaTextLanguage.JAPANESE)) {
            "loanword without sfx pattern does not force dictionary"
        }
        checks.expect(!MangaTextPolicy.prefersDictionaryLookup("先生、急患です！", isSoundEffect = false, language = MangaTextLanguage.JAPANESE)) {
            "sentence dialogue does not prefer dictionary"
        }
        checks.expect(!MangaTextPolicy.prefersDictionaryLookup("BOOM!", isSoundEffect = true, language = MangaTextLanguage.ENGLISH)) {
            "english sfx uses translation"
        }

        checks.finish()
    }

    @Test
    fun mobiComicMatchesFixtures() {
        val root = fixture("mobi_comic.json")
        val checks = Checks("mobi-comic")
        val decoder = Base64.getDecoder()

        for (file in root.getJSONArray("files").objects()) {
            val name = file.getString("name")
            val expected = file.getJSONObject("expected")
            val wantError = expected.nullableString("error")
            val data = decoder.decode(file.getString("base64"))
            try {
                val comic = MobiComicExtractor.extract(data)
                checks.expect(wantError == null) { "$name: read, expected ${wantError ?: ""}" }
                expected.optJSONArray("pages")?.ints()?.let { pages ->
                    val actual = comic.pages.map { it.record }
                    checks.expect(actual == pages) { "$name: pages $actual, expected $pages" }
                }
                expected.optJSONArray("types")?.strings()?.let { types ->
                    val actual = comic.pages.map { it.type.rawValue }
                    checks.expect(actual == types) { "$name: types $actual" }
                }
                expected.nullableBoolean("orderFromText")?.let { fromText ->
                    checks.expect(comic.orderFromText == fromText) { "$name: order from text ${comic.orderFromText}" }
                }
                checks.expect(comic.rightToLeft == expected.nullableBoolean("rightToLeft")) {
                    "$name: rtl ${comic.rightToLeft}"
                }
                checks.expect(comic.title == expected.nullableString("title")) { "$name: title ${comic.title}" }
                checks.expect(comic.author == expected.nullableString("author")) { "$name: author ${comic.author}" }
                checks.expect(comic.language == expected.nullableString("language")) {
                    "$name: language ${comic.language}"
                }
                val firstPage = comic.pages.firstOrNull()
                if (firstPage != null) {
                    val image = MobiComicExtractor.imageData(data, firstPage)
                    checks.expect(MobiComicExtractor.imageType(image, MobiByteRange(0, image.size)) == firstPage.type) {
                        "$name: first image bytes"
                    }
                }
            } catch (failure: MobiComicExtractor.FailureException) {
                checks.expect(failure.failure.id == wantError) {
                    "$name: failed with ${failure.failure.id}, expected ${wantError ?: "success"}"
                }
            } catch (error: Exception) {
                checks.expect(false) { "$name: unexpected error $error" }
            }
        }

        for (item in root.getJSONArray("palmdoc").objects()) {
            val input = item.getString("input")
            val output = MobiComicExtractor.palmDOCDecompress(decoder.decode(input))
            checks.expect(output.contentEquals(decoder.decode(item.getString("output")))) {
                "palmdoc $input → ${output.decodeToString()}"
            }
        }

        for (item in root.getJSONArray("trailing").objects()) {
            val flags = item.getInt("flags")
            val want = item.getInt("size")
            val size = MobiComicExtractor.trailingEntriesSize(decoder.decode(item.getString("record")), flags)
            checks.expect(size == want) { "trailing flags $flags → $size, expected $want" }
        }

        checks.finish()
    }

    /** The selection segments of a located block (2.2.3 §7), as the reader makes them; reach one glyph. */
    private fun checkSegments(
        checks: Checks,
        analysis: MangaPageAnalysis,
        location: MangaTextLocation,
        x: Int,
        y: Int,
        expected: JSONObject,
        lang: MangaTextLanguage,
        label: String
    ) {
        if (!expected.has("segments") && !expected.has("segmentAt") && !expected.has("segmentRects")) return
        val segments = MangaTextLocator.selectionSegments(
            analysis, location, latin = lang == MangaTextLanguage.ENGLISH
        )
        if (expected.has("segments")) {
            val count = expected.getInt("segments")
            checks.expect(segments.size == count) { "$label: segments ${segments.size}, expected $count" }
        }
        if (expected.has("segmentAt")) {
            val index = expected.getInt("segmentAt")
            val actual = MangaTextLocator.segmentIndex(
                segments, x, y, reach = maxOf(location.layout.glyphSize, 8.0)
            )
            checks.expect(actual == index) { "$label: segment at point $actual, expected $index" }
        }
        expected.optJSONArray("segmentRects")?.let { rects ->
            val want = (0 until rects.length()).map { i ->
                val r = rects.getJSONArray(i)
                listOf(r.getInt(0), r.getInt(1), r.getInt(2), r.getInt(3))
            }
            val actual = segments.map { listOf(it.rect.minX, it.rect.minY, it.rect.maxX, it.rect.maxY) }
            checks.expect(actual == want) { "$label: segment rects $actual, expected $want" }
        }
    }

    private fun checkLocation(checks: Checks, location: MangaTextLocation?, expected: JSONObject, label: String) {
        val source = expected.getString("source")
        if (location == null) {
            checks.expect(source == "nothing") { "$label: found nothing, expected $source" }
            return
        }
        checks.expect(location.source.rawValue == source) { "$label: source ${location.source.rawValue}, expected $source" }
        expected.nullableBoolean("inverted")?.let { inverted ->
            checks.expect(location.isInverted == inverted) { "$label: inverted ${location.isInverted}" }
        }
        expected.nullableBoolean("vertical")?.let { vertical ->
            checks.expect(location.layout.isVertical == vertical) { "$label: vertical ${location.layout.isVertical}" }
        }
        expected.nullableInt("lines")?.let { lines ->
            checks.expect(location.layout.lineCount == lines) {
                "$label: lines ${location.layout.lineCount}, expected $lines"
            }
        }
        expected.nullableDouble("glyphSize")?.let { size ->
            checks.expect(location.layout.glyphSize == size) {
                "$label: glyph size ${location.layout.glyphSize}, expected $size"
            }
        }
        expected.nullableInt("furigana")?.let { furigana ->
            checks.expect(location.layout.furiganaIDs.size == furigana) {
                "$label: furigana ${location.layout.furiganaIDs.size}, expected $furigana"
            }
        }
        expected.nullableInt("glyphs")?.let { glyphs ->
            checks.expect(location.glyphIDs.size == glyphs) { "$label: glyphs ${location.glyphIDs.size}, expected $glyphs" }
        }
        expected.optJSONArray("textBounds")?.ints()?.let { bounds ->
            val actual = listOf(
                location.textBounds.minX, location.textBounds.minY,
                location.textBounds.maxX, location.textBounds.maxY
            )
            checks.expect(actual == bounds) { "$label: text bounds $actual, expected $bounds" }
        }
    }

    /** The page drawn from its shapes in order, exactly as scripts/test_manga_text.swift draws it. */
    private fun draw(page: JSONObject): MangaGrayImage {
        val width = page.getInt("width")
        val height = page.getInt("height")
        val image = MangaGrayImage(width = width, height = height, fill = page.getInt("background"))
        fun set(x: Int, y: Int, value: Int) {
            if (x < 0 || y < 0 || x >= width || y >= height) return
            image.pixels[y * width + x] = value.toByte()
        }
        for (shape in page.getJSONArray("shapes").objects()) {
            val value = shape.getInt("value")
            when (val kind = shape.getString("kind")) {
                "rect" -> {
                    val x0 = shape.getInt("x")
                    val y0 = shape.getInt("y")
                    for (y in y0 until y0 + shape.getInt("h")) {
                        for (x in x0 until x0 + shape.getInt("w")) set(x, y, value)
                    }
                }
                "frame" -> {
                    val x0 = shape.getInt("x")
                    val y0 = shape.getInt("y")
                    val w = shape.getInt("w")
                    val h = shape.getInt("h")
                    val t = shape.getInt("thickness")
                    for (y in y0 until y0 + h) {
                        for (x in x0 until x0 + w) {
                            if (x < x0 + t || x >= x0 + w - t || y < y0 + t || y >= y0 + h - t) {
                                set(x, y, value)
                            }
                        }
                    }
                }
                "ellipse", "ellipseRing" -> {
                    val cx = shape.getDouble("cx")
                    val cy = shape.getDouble("cy")
                    val rx = shape.getDouble("rx")
                    val ry = shape.getDouble("ry")
                    val t = (shape.nullableInt("thickness") ?: 0).toDouble()
                    for (y in (cy - ry).toInt() - 1..(cy + ry).toInt() + 1) {
                        for (x in (cx - rx).toInt() - 1..(cx + rx).toInt() + 1) {
                            val dx = x.toDouble() - cx
                            val dy = y.toDouble() - cy
                            val outer = (dx / rx) * (dx / rx) + (dy / ry) * (dy / ry)
                            if (!(outer <= 1)) continue
                            if (kind == "ellipse") {
                                set(x, y, value)
                            } else {
                                val inner = (dx / (rx - t)) * (dx / (rx - t)) + (dy / (ry - t)) * (dy / (ry - t))
                                if (inner > 1) set(x, y, value)
                            }
                        }
                    }
                }
                "dots" -> {
                    val x0 = shape.getInt("x")
                    val y0 = shape.getInt("y")
                    val spacing = shape.getInt("spacing")
                    for (y in y0 until y0 + shape.getInt("h") step spacing) {
                        for (x in x0 until x0 + shape.getInt("w") step spacing) {
                            set(x, y, value)
                            set(x + 1, y, value)
                            set(x, y + 1, value)
                            set(x + 1, y + 1, value)
                        }
                    }
                }
                else -> error("unknown shape $kind")
            }
        }
        return image
    }

    private fun restackedSegments(image: MangaGrayImage): List<MangaPixelRect> {
        val segments = ArrayList<MangaPixelRect>()
        var startX: Int? = null
        var minY = Int.MAX_VALUE
        var maxY = -1
        for (x in 0 until image.width) {
            var colMinY = Int.MAX_VALUE
            var colMaxY = -1
            for (y in 0 until image.height) {
                if (image[y * image.width + x] < 250) {
                    if (y < colMinY) colMinY = y
                    if (y > colMaxY) colMaxY = y
                }
            }
            if (colMaxY >= 0) {
                if (startX == null) {
                    startX = x
                    minY = colMinY
                    maxY = colMaxY
                } else {
                    if (colMinY < minY) minY = colMinY
                    if (colMaxY > maxY) maxY = colMaxY
                }
            } else if (startX != null) {
                segments.add(MangaPixelRect(minX = startX, minY = minY, maxX = x - 1, maxY = maxY))
                startX = null
            }
        }
        if (startX != null) {
            segments.add(MangaPixelRect(minX = startX, minY = minY, maxX = image.width - 1, maxY = maxY))
        }
        return segments
    }

    /** A location found on a locally stretched copy, moved back onto the page. */
    private fun pageLocation(location: MangaTextLocation, offsetX: Int, offsetY: Int): MangaTextLocation {
        fun moved(rect: MangaPixelRect) = MangaPixelRect(
            minX = rect.minX + offsetX, minY = rect.minY + offsetY,
            maxX = rect.maxX + offsetX, maxY = rect.maxY + offsetY
        )
        return location.copy(bounds = moved(location.bounds), textBounds = moved(location.textBounds))
    }

    private fun language(name: String): MangaTextLanguage =
        requireNotNull(MangaTextLanguage.fromRawValue(name)) { "unknown language $name" }

    /** Like Swift's debugDescription, enough to see line breaks in a failure. */
    private fun quoted(text: String): String = "\"" + text.replace("\n", "\\n") + "\""

    private fun JSONObject.nullableString(key: String): String? = if (isNull(key)) null else getString(key)

    private fun JSONObject.nullableInt(key: String): Int? = if (isNull(key)) null else getInt(key)

    private fun JSONObject.nullableDouble(key: String): Double? = if (isNull(key)) null else getDouble(key)

    private fun JSONObject.nullableBoolean(key: String): Boolean? = if (isNull(key)) null else getBoolean(key)

    private fun JSONArray.ints(): List<Int> = List(length()) { getInt(it) }

    private fun JSONArray.booleans(): List<Boolean> = List(length()) { getBoolean(it) }

    private fun fixture(name: String): JSONObject {
        // Gradle runs host tests from the module directory, but walk up so
        // the test also finds the files when run from the repository root.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, "parity/$name"), File(dir, "shared/parity/$name"))) {
                if (candidate.isFile) return JSONObject(candidate.readText())
            }
            dir = dir.parentFile
        }
        error("parity fixture $name not found above ${File("").absolutePath}")
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }
}
