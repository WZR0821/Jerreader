package com.jerreader.android.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlRootStyleNormalizerTest {

    @Test
    fun removesRootStyleAndLeavesEveryOtherByteAlone() {
        val source = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" style="font-size:1.136rem;" lang="zh-CN">
              <head><title>第一章</title></head>
              <body style="margin:0">
                <p style="color:red">正文不动。</p>
              </body>
            </html>
        """.trimIndent()

        assertEquals(
            source.replace(" style=\"font-size:1.136rem;\"", ""),
            sanitizeToString(source)
        )
    }

    @Test
    fun leavesExactlyOneRootStyleAfterReadiumsInjection() {
        val normalized = sanitizeToString(
            """<html style="font-size:1.136rem;"><body></body></html>"""
        )
        // The attribute Readium 3.4 inserts into <html> after reading settings.
        val served = normalized.replace("<html", "<html style=\"--USER__view: readium-paged-on;\"")
        assertEquals(1, Regex("""\bstyle\s*=""").findAll(served).count())
    }

    @Test
    fun removesEveryDuplicateRootStyle() {
        assertEquals(
            """<html xmlns="x">hi</html>""",
            sanitizeToString("""<html style="a" style='b' xmlns="x">hi</html>""")
        )
    }

    @Test
    fun isCaseInsensitive() {
        assertEquals(
            """<HTML LANG="en"><body></body></HTML>""",
            sanitizeToString("""<HTML STYLE="font-size:2em" LANG="en"><body></body></HTML>""")
        )
    }

    @Test
    fun keepsBodyAndInlineStyles() {
        assertEquals(
            """<html><body style="margin:0"><p style="color:red">x</p></body></html>""",
            sanitizeToString(
                """<html style="x"><body style="margin:0"><p style="color:red">x</p></body></html>"""
            )
        )
    }

    @Test
    fun returnsNullWhenThereIsNoRootStyle() {
        assertNull(HtmlRootStyleNormalizer.sanitize("""<html lang="en"><body></body></html>""".toByteArray()))
        assertNull(HtmlRootStyleNormalizer.sanitize("""<html data-style="x"><body></body></html>""".toByteArray()))
        assertNull(HtmlRootStyleNormalizer.sanitize("""<html><body style="x"></body></html>""".toByteArray()))
        assertNull(HtmlRootStyleNormalizer.sanitize("not html".toByteArray()))
    }

    @Test
    fun handlesQuotedGreaterThanInAttributes() {
        assertEquals(
            """<html title="a > b"><body></body></html>""",
            sanitizeToString("""<html title="a > b" style="x"><body></body></html>""")
        )
    }

    @Test
    fun handlesMultilineRootTag() {
        val source = "<html\n  xmlns=\"x\"\n  style=\"font-size:1em\"\n  lang=\"en\">\n<body></body></html>"
        val expected = "<html\n  xmlns=\"x\"\n  lang=\"en\">\n<body></body></html>"
        assertEquals(expected, sanitizeToString(source))
    }

    @Test
    fun skipsCommentsAndPrologBeforeTheRootTag() {
        val source = """<?xml version="1.0"?><!-- <html style="comment"> --><html style="x" lang="en"><body></body></html>"""
        assertEquals(
            """<?xml version="1.0"?><!-- <html style="comment"> --><html lang="en"><body></body></html>""",
            sanitizeToString(source)
        )
    }

    @Test
    fun preservesUtf8Bom() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val result = HtmlRootStyleNormalizer.sanitize(
            bom + """<html style="x"><body>正文</body></html>""".toByteArray()
        )!!

        assertTrue(result.take(3).toByteArray().contentEquals(bom))
        assertEquals(
            """<html><body>正文</body></html>""",
            result.copyOfRange(3, result.size).toString(Charsets.UTF_8)
        )
    }

    @Test
    fun supportsUtf16WithBom() {
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val body = """<html style="x"><body>正文</body></html>""".toByteArray(Charsets.UTF_16LE)
        val result = HtmlRootStyleNormalizer.sanitize(bom + body)!!

        assertTrue(result.take(2).toByteArray().contentEquals(bom))
        assertEquals(
            """<html><body>正文</body></html>""",
            String(result, 2, result.size - 2, Charsets.UTF_16LE)
        )
    }

    private fun sanitizeToString(source: String): String =
        HtmlRootStyleNormalizer.sanitize(source.toByteArray(Charsets.UTF_8))!!
            .toString(Charsets.UTF_8)
}
