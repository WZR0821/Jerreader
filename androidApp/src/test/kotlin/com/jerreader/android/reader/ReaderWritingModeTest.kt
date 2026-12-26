package com.jerreader.android.reader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.10.0 (SPEC 2.1): the writing direction is written into every HTML
 * resource as Readium serves it, and the layout of a book is decided from its
 * markup and OPF when it opens. These are the byte-level and rule-level parts;
 * the real book is ReaderRealBookWritingModeTest.
 */
class ReaderWritingModeTest {
    @Test fun minchoIsOnlyAFallbackForTheExplicitSerifPreferenceOnJapanesePages() {
        val original = "<html><head></head><body>春の朝</body></html>"
        val data = original.toByteArray()
        val served = JapaneseSerif.fit(data)
        assertEquals(original, data.decodeToString())
        assertTrue(served.decodeToString().contains("local(\"Noto Serif CJK JP\")"))
        for (family in listOf("serif", "'serif'", "\"serif\"")) {
            for (gap in listOf("", " ")) {
                assertTrue(served.decodeToString().contains("--USER__fontFamily:$gap$family"))
            }
        }
        assertTrue(served.decodeToString().contains("--USER__fontFamily:JerreaderMincho,serif !important"))
        assertFalse(served.decodeToString().contains("sans-serif"))
        assertSame(served, JapaneseSerif.fit(served))
        val chinese = original.replace("春の朝", "春天的早晨").toByteArray()
        assertSame(chinese, JapaneseSerif.fit(chinese))
    }

    @Test fun quotedGenericSerifUsesTheLivePreferenceOnlyOnJapanesePages() {
        val rule = JapaneseSerif.normalizePreference
        assertTrue(rule.contains("getPropertyValue(fontKey)"))
        assertTrue(rule.contains("family === '\"serif\"'"))
        assertTrue(rule.contains("family === \"'serif'\""))
        assertTrue(rule.contains("JerreaderMincho, serif"))
        assertTrue(rule.contains("getPropertyPriority(fontKey)"))
        assertTrue(rule.contains("getElementById('jerreader-mincho')"))
        assertFalse(rule.contains("innerHTML"))
        assertFalse(rule.contains("sans-serif"))
    }

    private fun styleFor(mode: String): String =
        "<style id=\"${ReaderWritingModeCss.STYLE_ID}\">${ReaderWritingModeCss.css(mode)}</style>"

    private fun inject(html: String, mode: String?): String =
        String(ReaderWritingModeCss.inject(html.toByteArray(Charsets.UTF_8), mode), Charsets.UTF_8)

    @Test fun onlyCapsAnIsolatedConvertedTitleTable() {
        val head = "<html><head><title>test</title></head>"
        val body = """<body><div class="a kindle_outer"><div class="kindle_inner a">
            <table class="middle"><tr><td><br/>
            <div class="title a">表題</div><div class="creator">作者</div>
            </td></tr></table></div></div></body></html>"""
        val input = (head + body).toByteArray()
        val output = VerticalTitlePage.fit(input)
        assertTrue(output.decodeToString().contains("jerreader-title-fit"))
        assertTrue(output.decodeToString().endsWith(body))
        assertSame(output, VerticalTitlePage.fit(output))
        for (other in listOf(
            body.replace("creator", "paragraph"), body.replace("kindle_outer", "section"),
            body.replace("</body>", "<p>正文</p></body>"), body.replace("<br/>", "<img/>")
        )) {
            val bytes = (head + other).toByteArray()
            assertSame(bytes, VerticalTitlePage.fit(bytes))
        }
    }

    @Test fun fitsSingleImageCoversBeforeReadiumAddsItsViewport() {
        val head = """<html><head><meta name="calibre:cover" content="true"/></head>"""
        val body = """<body><div><svg viewBox="0 0 1200 1600"><image href="cover.jpg"/></svg></div></body></html>"""
        val input = (head + body).toByteArray()
        val fitted = SingleImageCover.fit(input)
        assertTrue(fitted.decodeToString().contains("min(90vw, 67.5vh)"))
        assertFalse(fitted.decodeToString().contains("position: fixed"))
        assertTrue(fitted.decodeToString().endsWith(body))
        assertSame(fitted, SingleImageCover.fit(fitted))
        val viewport = """<html><head><meta name="viewport" content="width=1442,height=2048"/></head>"""
        val typed = body.replace("<body>", """<body epub:type="cover">""")
        assertTrue(SingleImageCover.fit((viewport + typed).toByteArray()).decodeToString().contains("jerreader-cover-fit"))
        for (other in listOf(
            viewport + body, head + body.replace("<div>", "<div>caption"),
            head + body.replace("</svg>", "<text>title</text></svg>"),
            head + body.replace("1600", "0"), head + body.replace("</div>", "</div><div/>"),
            head + "<!--" + body + "-->", head + body.replace("1200", "0")
        )) {
            val bytes = other.toByteArray()
            assertSame(bytes, SingleImageCover.fit(bytes))
        }
    }

    // ---- inject ----

    @Test
    fun putsTheStyleRightAfterThePlainHeadTag() {
        val style = styleFor("horizontal")
        val html = "<html><head><title>t</title></head><body>x</body></html>"
        assertEquals(
            "<html><head>$style<title>t</title></head><body>x</body></html>",
            inject(html, "horizontal")
        )
    }

    @Test
    fun acceptsALanguageAttributeOnHead() {
        val style = styleFor("horizontal")
        val out = inject("<html><head lang=\"ja\"><title>t</title></head><body/></html>", "horizontal")
        assertEquals(
            "<html><head lang=\"ja\">$style<title>t</title></head><body/></html>",
            out
        )
    }

    @Test
    fun findsAnUppercaseHeadTag() {
        val style = styleFor("horizontal")
        val out = inject("<HTML><HEAD><TITLE>t</TITLE></HEAD><BODY></BODY></HTML>", "horizontal")
        assertEquals("<HTML><HEAD>$style<TITLE>t</TITLE></HEAD><BODY></BODY></HTML>", out)
    }

    @Test
    fun fallsBackToAfterTheHtmlTagWhenThereIsNoHead() {
        val style = styleFor("horizontal")
        val out = inject("<html lang=\"ja\"><body>x</body></html>", "horizontal")
        assertEquals("<html lang=\"ja\">$style<body>x</body></html>", out)
    }

    @Test
    fun anXhtmlDeclarationBeforeHtmlStaysFirst() {
        val style = styleFor("horizontal")
        val out = inject("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<html><body>x</body></html>", "horizontal")
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<html>$style<body>x</body></html>", out)
    }

    @Test
    fun returnsTheBytesUnchangedWhenThereIsNeitherHeadNorHtml() {
        val html = "<p>just a fragment</p>".toByteArray(Charsets.UTF_8)
        assertArrayEquals(html, ReaderWritingModeCss.inject(html, "horizontal"))
        assertArrayEquals(html, ReaderWritingModeCss.inject(html, "vertical"))
        assertNull(ReaderWritingModeCss.insertionOffset(html))
    }

    @Test
    fun returnsTheSameContentWhenTheModeIsNull() {
        val html = "<html><head></head><body>x</body></html>".toByteArray(Charsets.UTF_8)
        // 原书: nothing is injected, and no copy is made.
        assertSame(html, ReaderWritingModeCss.inject(html, null))
        assertSame(html, ReaderWritingModeCss.inject(html, "something-else"))
        assertEquals("", ReaderWritingModeCss.css(null))
    }

    @Test
    fun theOffsetIsJustPastTheClosingBracketOfHead() {
        val prefix = "<html><head lang=\"ja\">"
        val html = (prefix + "<title>t</title></head><body/></html>").toByteArray(Charsets.UTF_8)
        assertEquals(prefix.length, ReaderWritingModeCss.insertionOffset(html))
        val out = ReaderWritingModeCss.inject(html, "horizontal")
        val style = styleFor("horizontal").toByteArray(Charsets.US_ASCII)
        assertEquals(html.size + style.size, out.size)
        assertArrayEquals(html.copyOfRange(0, prefix.length), out.copyOfRange(0, prefix.length))
        assertArrayEquals(style, out.copyOfRange(prefix.length, prefix.length + style.size))
        assertArrayEquals(html.copyOfRange(prefix.length, html.size), out.copyOfRange(prefix.length + style.size, out.size))
    }

    @Test
    fun doesNotBreakUtf8JapaneseBytes() {
        val body = "吾輩は猫である。名前はまだ無い。😀 ＡＢＣ"
        val html = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html><head><title>題</title></head><body><p>$body</p></body></html>"
        val original = html.toByteArray(Charsets.UTF_8)
        val out = ReaderWritingModeCss.inject(original, "horizontal")
        val text = String(out, Charsets.UTF_8)
        assertFalse("the result is valid UTF-8", text.contains('�'))
        assertTrue(text.contains("<p>$body</p>"))
        assertTrue(text.contains("<title>題</title>"))
        // Removing the style gives the original back, byte for byte.
        val style = styleFor("horizontal").toByteArray(Charsets.US_ASCII)
        val offset = ReaderWritingModeCss.insertionOffset(original)!!
        val stripped = out.copyOfRange(0, offset) + out.copyOfRange(offset + style.size, out.size)
        assertArrayEquals(original, stripped)
    }

    @Test
    fun doesNotBreakShiftJisBytes() {
        val charset = charset("Shift_JIS")
        val html = "<html><head><title>題名</title></head><body><p>日本語の本文です。</p></body></html>"
        val original = html.toByteArray(charset)
        val out = ReaderWritingModeCss.inject(original, "horizontal")
        val text = String(out, charset)
        assertTrue(text.contains("<p>日本語の本文です。</p>"))
        assertTrue(text.contains("<title>題名</title>"))
        assertTrue(text.contains(styleFor("horizontal")))
    }

    @Test
    fun aHeaderElementIsNotTakenForHead() {
        val style = styleFor("horizontal")
        // No head at all: the style goes after <html>, not inside <header>.
        val noHead = "<html><body><header>top</header></body></html>"
        assertEquals("<html>$style<body><header>top</header></body></html>", inject(noHead, "horizontal"))
        // Only <header>, no <html>: nothing to anchor on, so unchanged.
        val onlyHeader = "<body><header>top</header></body>"
        assertEquals(onlyHeader, inject(onlyHeader, "horizontal"))
        // A <header> that comes before the real <head> does not catch the style.
        val both = "<html><header/><head><title>t</title></head><body/></html>"
        assertEquals("<html><header/><head>$style<title>t</title></head><body/></html>", inject(both, "horizontal"))
    }

    @Test
    fun theStyleCarriesItsIdAndTheForcedDirection() {
        val horizontal = inject("<html><head></head></html>", "horizontal")
        assertTrue(horizontal.contains("<style id=\"jerreader-writing-mode\">"))
        assertTrue(horizontal.contains("horizontal-tb"))
        assertFalse(horizontal.contains("vertical-rl"))
        val vertical = inject("<html><head></head></html>", "vertical")
        assertTrue(vertical.contains("vertical-rl"))
        assertFalse(vertical.contains("horizontal-tb"))
    }

    // ---- matches / isVertical ----

    @Test
    fun horizontalOnlyAcceptsHorizontalTb() {
        assertTrue(ReaderWritingModeCss.matches("horizontal", "horizontal-tb"))
        assertTrue(ReaderWritingModeCss.matches("horizontal", "  Horizontal-TB "))
        assertFalse(ReaderWritingModeCss.matches("horizontal", "vertical-rl"))
        assertFalse(ReaderWritingModeCss.matches("horizontal", "vertical-lr"))
        assertFalse(ReaderWritingModeCss.matches("horizontal", "sideways-rl"))
        assertFalse(ReaderWritingModeCss.matches("horizontal", ""))
        assertFalse(ReaderWritingModeCss.matches("horizontal", "tb-rl"))
    }

    @Test
    fun verticalAcceptsVerticalRlAndVerticalLr() {
        assertTrue(ReaderWritingModeCss.matches("vertical", "vertical-rl"))
        assertTrue(ReaderWritingModeCss.matches("vertical", "vertical-lr"))
        assertTrue(ReaderWritingModeCss.matches("vertical", " VERTICAL-RL "))
        assertFalse(ReaderWritingModeCss.matches("vertical", "horizontal-tb"))
        assertFalse(ReaderWritingModeCss.matches("vertical", ""))
    }

    @Test
    fun theBooksOwnDirectionAcceptsEverything() {
        for (computed in listOf("horizontal-tb", "vertical-rl", "vertical-lr", "sideways-rl", "", "nonsense")) {
            assertTrue(computed, ReaderWritingModeCss.matches(null, computed))
        }
    }

    @Test
    fun quotedValuesAreAcceptedAsEvaluateJavascriptReturnsThem() {
        assertTrue(ReaderWritingModeCss.matches("horizontal", "\"horizontal-tb\""))
        assertTrue(ReaderWritingModeCss.matches("vertical", "\"vertical-rl\""))
        assertTrue(ReaderWritingModeCss.matches("vertical", " \"vertical-lr\" "))
        assertFalse(ReaderWritingModeCss.matches("horizontal", "\"vertical-rl\""))
        assertTrue(ReaderWritingModeCss.isVertical("\"vertical-rl\""))
        assertFalse(ReaderWritingModeCss.isVertical("\"horizontal-tb\""))
    }

    @Test
    fun isVerticalRecognisesTheVerticalModes() {
        assertTrue(ReaderWritingModeCss.isVertical("vertical-rl"))
        assertTrue(ReaderWritingModeCss.isVertical("vertical-lr"))
        assertTrue(ReaderWritingModeCss.isVertical("sideways-rl"))
        assertTrue(ReaderWritingModeCss.isVertical("sideways-lr"))
        assertFalse(ReaderWritingModeCss.isVertical("horizontal-tb"))
        assertFalse(ReaderWritingModeCss.isVertical(""))
        assertFalse(ReaderWritingModeCss.isVertical("loading"))
    }

    // ---- ReaderPublicationLayoutDetector ----

    private fun detect(
        markup: List<String> = emptyList(),
        languages: List<String> = emptyList(),
        rightToLeft: Boolean = false
    ) = ReaderPublicationLayoutDetector.detect(markup, languages, rightToLeft)

    @Test
    fun aVerticalRlStylesheetMakesTheBookVerticalRightToLeft() {
        assertEquals(
            ReaderPublicationLayout.VERTICAL_RTL,
            detect(listOf("body { writing-mode: vertical-rl; }"))
        )
        assertEquals(
            ReaderPublicationLayout.VERTICAL_RTL,
            detect(listOf("html{WRITING-MODE:VERTICAL-RL}"), languages = listOf("en"))
        )
    }

    @Test
    fun theEpubAndWebkitPrefixedFormsCount() {
        assertEquals(
            ReaderPublicationLayout.VERTICAL_RTL,
            detect(listOf("body { -epub-writing-mode:vertical-rl; }"))
        )
        assertEquals(
            ReaderPublicationLayout.VERTICAL_RTL,
            detect(listOf("body { -webkit-writing-mode : vertical-rl }"))
        )
    }

    @Test
    fun theOldTbRlValueIsVerticalRightToLeft() {
        assertEquals(ReaderPublicationLayout.VERTICAL_RTL, detect(listOf("body { writing-mode: tb-rl; }")))
        assertEquals(ReaderPublicationLayout.VERTICAL_RTL, detect(listOf("body { -epub-writing-mode: tb-rl; }")))
    }

    @Test
    fun verticalLrIsVerticalLeftToRight() {
        assertEquals(ReaderPublicationLayout.VERTICAL_LTR, detect(listOf("body { writing-mode: vertical-lr; }")))
        assertEquals(ReaderPublicationLayout.VERTICAL_LTR, detect(listOf("body { -epub-writing-mode: tb-lr; }")))
    }

    @Test
    fun theStylesheetBeatsTheMetadata() {
        assertEquals(
            ReaderPublicationLayout.VERTICAL_RTL,
            detect(listOf("body { writing-mode: vertical-rl }"), languages = listOf("en"), rightToLeft = false)
        )
        assertEquals(
            ReaderPublicationLayout.VERTICAL_LTR,
            detect(listOf("body { writing-mode: vertical-lr }"), languages = listOf("ja"), rightToLeft = true)
        )
    }

    @Test
    fun aHorizontalWritingModeDoesNotMakeTheBookVertical() {
        assertEquals(
            ReaderPublicationLayout.HORIZONTAL_LTR,
            detect(listOf("body { writing-mode: horizontal-tb; }"), languages = listOf("ja"))
        )
    }

    @Test
    fun withoutAStylesheetJapaneseRightToLeftIsVertical() {
        assertEquals(
            ReaderPublicationLayout.VERTICAL_RTL,
            detect(listOf("<html><body>x</body></html>"), languages = listOf("ja"), rightToLeft = true)
        )
        assertEquals(
            ReaderPublicationLayout.VERTICAL_RTL,
            detect(languages = listOf("ja-JP"), rightToLeft = true)
        )
        assertEquals(
            ReaderPublicationLayout.VERTICAL_RTL,
            detect(languages = listOf("jpn"), rightToLeft = true)
        )
    }

    @Test
    fun withoutAStylesheetJapaneseLeftToRightIsHorizontal() {
        assertEquals(
            ReaderPublicationLayout.HORIZONTAL_LTR,
            detect(listOf("<html><body>x</body></html>"), languages = listOf("ja"), rightToLeft = false)
        )
    }

    @Test
    fun withoutAStylesheetANonJapaneseRightToLeftBookIsHorizontalRightToLeft() {
        assertEquals(
            ReaderPublicationLayout.HORIZONTAL_RTL,
            detect(languages = listOf("ar"), rightToLeft = true)
        )
        assertEquals(
            ReaderPublicationLayout.HORIZONTAL_RTL,
            detect(languages = emptyList(), rightToLeft = true)
        )
        assertEquals(ReaderPublicationLayout.HORIZONTAL_LTR, detect(languages = listOf("en"), rightToLeft = false))
    }

    @Test
    fun ourOwnInjectedStyleDoesNotMakeTheBookVertical() {
        val injected = "<html><head><style id=\"jerreader-writing-mode\">" +
            ReaderWritingModeCss.css("vertical") + "</style></head><body>x</body></html>"
        assertTrue(injected.contains("vertical-rl"))
        assertEquals(ReaderPublicationLayout.HORIZONTAL_LTR, detect(listOf(injected), languages = listOf("en")))
        assertEquals(
            ReaderPublicationLayout.HORIZONTAL_LTR,
            detect(listOf(injected), languages = listOf("ja"), rightToLeft = false)
        )
        // The book's own vertical style next to ours still counts.
        val own = "<html><head><style>body { writing-mode: vertical-rl }</style></head></html>"
        assertEquals(ReaderPublicationLayout.VERTICAL_RTL, detect(listOf(injected, own)))
    }

    @Test
    fun theLayoutFlagsFollowTheEnum() {
        assertTrue(ReaderPublicationLayout.VERTICAL_RTL.verticalText)
        assertTrue(ReaderPublicationLayout.VERTICAL_RTL.rightToLeft)
        assertTrue(ReaderPublicationLayout.VERTICAL_LTR.verticalText)
        assertFalse(ReaderPublicationLayout.VERTICAL_LTR.rightToLeft)
        assertFalse(ReaderPublicationLayout.HORIZONTAL_RTL.verticalText)
        assertTrue(ReaderPublicationLayout.HORIZONTAL_RTL.rightToLeft)
        assertFalse(ReaderPublicationLayout.HORIZONTAL_LTR.verticalText)
        assertFalse(ReaderPublicationLayout.HORIZONTAL_LTR.rightToLeft)
    }

    // ---- ReaderWritingModeInjection.isHtml ----

    @Test
    fun htmlResourcesAreRecognisedByExtension() {
        for (url in listOf(
            "OEBPS/ch1.xhtml", "ch1.html", "ch1.htm", "OEBPS/Text/CH1.XHTML",
            "ch1.xhtml?x=1", "ch1.xhtml#frag", "ch1.html?x=1#frag", "ch1.htm#a?b",
            "https://host/book/ch1.xhtml?cache=1"
        )) {
            assertTrue(url, ReaderWritingModeInjection.isHtml(url))
        }
    }

    @Test
    fun otherResourcesAreNotHtml() {
        for (url in listOf(
            "style.css", "cover.jpg", "image.png", "font.ttf", "content.opf", "toc.ncx",
            "script.js", "ch1.xhtml.css", "style.css?file=a.xhtml", "script.js#a.html", "html", "ch1.xhtmlx"
        )) {
            assertFalse(url, ReaderWritingModeInjection.isHtml(url))
        }
    }

    @Test
    fun theInjectionStartsWithTheBooksOwnDirection() {
        assertNull(ReaderWritingModeInjection().mode)
    }
}
