package com.jerreader.android.reader

import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/** Regression cases based on yumirong11-web's Jerreader PR #4. */
class HtmlRootStyleNormalizerTest {
    private fun normalize(html: String): String =
        HtmlRootStyleNormalizer.normalize(html.toByteArray()).decodeToString()

    // ReadiumCss.injectCssProperties inserts this attribute even if the book has one.
    private fun parseServedPage(html: String): org.w3c.dom.Document {
        val served = html.replaceFirst("<html", "<html style=\"--USER__view: readium-paged-on;\"")
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        parser.setErrorHandler(DefaultHandler())
        return parser.parse(ByteArrayInputStream(served.toByteArray()))
    }

    @Test
    fun calibreRootAndReadiumSettingsSurviveStrictXhtmlParsing() {
        val html = """<html xmlns="http://www.w3.org/1999/xhtml" style="font-size:1.136rem; writing-mode:vertical-rl; font-family:&quot;本明朝&quot;">
            <head><title>書名</title></head><body style="margin:0"><p style="color:red">第一章</p></body></html>"""
        assertThrows(SAXParseException::class.java) { parseServedPage(html) }
        val normalized = normalize(html)
        val doc = parseServedPage(normalized)
        assertEquals("--USER__view: readium-paged-on;", doc.documentElement.getAttribute("style"))
        assertEquals(""":root { font-size:1.136rem; writing-mode:vertical-rl; font-family:"本明朝" }""",
            doc.getElementsByTagName("style").item(0).textContent)
        assertEquals("第一章", doc.getElementsByTagName("p").item(0).textContent)
        assertTrue(normalized.endsWith(html.substringAfter("</head>")))
        assertEquals(normalized, normalize(normalized))
        assertEquals(ReaderPublicationLayout.VERTICAL_RTL,
            ReaderPublicationLayoutDetector.detect(listOf(normalized), emptyList(), false))
    }

    @Test
    fun noRootStyleIsAZeroCopyPassThrough() {
        for (html in listOf(
            """<html><head></head><body style="margin:0">ok</body></html>""",
            """<html lang="ja" data-style="color:red" title=" style='not an attribute' "></html>""",
            """<svg><html style="a:b"></html></svg>""",
            """<html style="unterminated>""",
            "plain text"
        )) {
            val bytes = html.toByteArray()
            assertSame(bytes, HtmlRootStyleNormalizer.normalize(bytes))
        }
    }

    @Test
    fun prologCommentsDoctypeAndQuotedDelimitersAreNotTags() {
        val prefix = """<?xml version="1.0"?><!DOCTYPE html [<!ENTITY title "a > b">]><!-- <html style="x:y"> -->"""
        val html = """$prefix<HTML title="a > b" data-style='untouched'
            STYLE = 'color:red' style="font-size:2em"><!--<head>--><HEAD title=">"></HEAD></HTML>"""
        assertEquals("""$prefix<HTML title="a > b" data-style='untouched'><!--<head>--><HEAD title=">"><style type="text/css">:root { color:red;font-size:2em }</style></HEAD></HTML>""",
            normalize(html))
    }

    @Test
    fun preservesEncodingsBomAndBodyBytes() {
        for ((charset, bom) in listOf(
            Charsets.UTF_8 to byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()),
            Charsets.UTF_16LE to byteArrayOf(-1, -2),
            Charsets.UTF_16BE to byteArrayOf(-2, -1),
            Charset.forName("Shift_JIS") to byteArrayOf()
        )) {
            val html = """<html style="font-family:明朝"><head></head><body>日本語の本文</body></html>"""
            val result = HtmlRootStyleNormalizer.normalize(bom + html.toByteArray(charset))
            val expected = """<html><head><style type="text/css">:root { font-family:明朝 }</style></head><body>日本語の本文</body></html>"""
            assertTrue(charset.name(), result.contentEquals(bom + expected.toByteArray(charset)))
        }
    }

    @Test
    fun valuesCannotTerminateTheStyleElementAndEmptyStylesAreRemoved() {
        val page = normalize("""<html style="--name:'</style><b>hi</b>'"><head></head><body/></html>""")
        assertFalse(page.contains("<b>"))
        assertEquals(1, parseServedPage(page).getElementsByTagName("style").length)
        assertEquals("<html><body/></html>", normalize("""<html style=" "><body/></html>"""))
    }

    @Test
    fun originalAndForcedDirectionsKeepThePublisherRule() {
        val source = """<html style="writing-mode:vertical-rl"><head></head><body>text</body></html>""".toByteArray()
        for (mode in listOf(null, "horizontal", "vertical", null)) {
            val served = ReaderWritingModeCss.inject(HtmlRootStyleNormalizer.normalize(source), mode)
            val doc = parseServedPage(served.decodeToString())
            val styles = doc.getElementsByTagName("style")
            assertEquals(if (mode == null) 1 else 2, styles.length)
            assertEquals(":root { writing-mode:vertical-rl }", styles.item(styles.length - 1).textContent)
            if (mode != null) assertEquals(ReaderWritingModeCss.css(mode), styles.item(0).textContent)
        }
    }

    @Test fun selfClosingHeadAndFakeTagsInCommentsKeepTheirEncoding() {
        val source = """<html style="color:red"><!-- <head> --><head data-a=">" /><body>日本語</body></html>"""
        for (encoding in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE, Charsets.UTF_8)) {
            val bytes = ("\uFEFF" + source).toByteArray(encoding)
            val served = ReaderWritingModeCss.inject(HtmlRootStyleNormalizer.normalize(bytes), "vertical")
            val text = String(served, encoding)
            assertTrue(text.contains("<!-- <head> -->"))
            assertTrue(text.contains("</style></head><body>日本語"))
            assertTrue(text.contains("color:red"))
            assertTrue(text.contains("vertical-rl"))
        }
    }
}
