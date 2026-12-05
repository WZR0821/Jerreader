package com.jerreader.android.library

import com.jerreader.android.library.ComicEpubLayout.Issue
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 2.2.2 P1 导入完整性: the rules that turn an EPUB's spine documents into
 * comic pages, and that move what was kept onto a rebuilt comic. The same
 * cases and expectations as iOS `ComicEPUBImportTests.testMarkupRulesMatchAndroid`
 * and `testPageRemapMatchesPicturesByFingerprintAndOccurrence`.
 */
class ComicEpubLayoutTest {
    @Test
    fun markupRulesMatchIos() {
        val plain = ComicEpubLayout.analyzeMarkup(
            """<html><head><title>3</title><style>body{margin:0}</style></head><body><div style="text-align:center;top:0.0%;"><img src="a.jpg" alt="Page 3"/></div></body></html>"""
        )
        assertEquals(listOf("a.jpg"), plain.imageSources)
        assertEquals(0, plain.visibleTextLength)
        assertEquals(emptySet<Issue>(), plain.issues)

        val wrapped = ComicEpubLayout.analyzeMarkup(
            """<body><svg viewBox="0 0 1280 1825" preserveAspectRatio="xMidYMid meet"><image width="1280" height="1825" xlink:href="../image/i-001.jpg"/></svg></body>"""
        )
        assertEquals(listOf("../image/i-001.jpg"), wrapped.imageSources)
        assertEquals(emptySet<Issue>(), wrapped.issues)

        val cropped = ComicEpubLayout.analyzeMarkup(
            """<body><svg viewBox="0 0 640 1825"><image width="1280" height="1825" xlink:href="a.jpg"/></svg></body>"""
        )
        assertEquals(setOf(Issue.SVG_LAYOUT), cropped.issues)
        assertEquals(
            setOf(Issue.SVG_LAYOUT),
            ComicEpubLayout.analyzeMarkup(
                """<body><svg viewBox="0 0 10 10"><image width="10" height="10" preserveAspectRatio="xMidYMid slice" href="a.jpg"/></svg></body>"""
            ).issues
        )

        val several = ComicEpubLayout.analyzeMarkup("""<body><img src="1.png"/><img src="2.png"/><img src="1.png"/></body>""")
        assertEquals(listOf("1.png", "2.png", "1.png"), several.imageSources)
        assertEquals(emptySet<Issue>(), several.issues)

        assertEquals(
            setOf(Issue.POSITIONED_LAYOUT),
            ComicEpubLayout.analyzeMarkup("""<body><img src="1.png" style="float:left"/><img src="2.png"/></body>""").issues
        )
        // Positioning one whole picture loses nothing; cropping it does.
        assertEquals(
            emptySet<Issue>(),
            ComicEpubLayout.analyzeMarkup("""<body><img src="1.png" style="position:absolute;top:0;left:0;width:100%"/></body>""").issues
        )
        assertEquals(
            setOf(Issue.POSITIONED_LAYOUT),
            ComicEpubLayout.analyzeMarkup("""<body><img src="1.png" style="object-fit: cover"/></body>""").issues
        )
        assertEquals(
            emptySet<Issue>(),
            ComicEpubLayout.analyzeMarkup("""<body><p style="text-transform: uppercase"><img src="1.png"/></p></body>""").issues
        )

        val text = ComicEpubLayout.analyzeMarkup("""<body><p>あ</p><img src="1.png"/></body>""")
        assertEquals(1, text.visibleTextLength)
        assertEquals(setOf(Issue.VISIBLE_TEXT), text.issues)
        assertEquals(
            0,
            ComicEpubLayout.analyzeMarkup("<body>&#160;​<!-- 3 --><img src=\"1.png\"/></body>").visibleTextLength
        )
        assertEquals(
            setOf(Issue.UNSUPPORTED_MEDIA),
            ComicEpubLayout.analyzeMarkup("""<body><video src="a.mp4"></video></body>""").issues
        )

        assertEquals("jpg", ComicEpubLayout.imageExtension("image/jpeg", "x"))
        assertEquals("jpg", ComicEpubLayout.imageExtension(null, "a/B.JPEG?v=1"))
        assertEquals("tiff", ComicEpubLayout.imageExtension(null, "a/b.tif"))
        assertNull(ComicEpubLayout.imageExtension("image/svg+xml", "a.svg"))
        assertNull(ComicEpubLayout.imageExtension(null, "a.svg"))
    }

    @Test
    fun tellingAComicApartFromListingItsPages() {
        val single = ComicEpubLayout.Analysis(listOf(document(0, listOf("a.png")), document(1, listOf("a.png"))), isComplete = true)
        assertTrue(single.isAutomaticComic)
        assertEquals(listOf("a.png", "a.png"), single.comicPages().map { it.key })

        val multiple = ComicEpubLayout.Analysis(
            listOf(document(0, listOf("a.png", "b.png", "c.png")), document(1, listOf("d.png"))),
            isComplete = true
        )
        assertFalse(multiple.isAutomaticComic)
        assertEquals(listOf(0, 0, 0, 1), multiple.comicPages().map { it.spineIndex })
        assertEquals(listOf(0, 1, 2, 0), multiple.comicPages().map { it.order })

        val missing = ComicEpubLayout.Analysis(
            listOf(document(0, listOf("a.png")), document(1, listOf("x.png"), missing = true)),
            isComplete = true
        )
        assertFalse(missing.isAutomaticComic)
        try {
            missing.comicPages()
            fail("Expected the missing picture to be named")
        } catch (error: LibraryImportException.ComicLayoutUnsupported) {
            assertEquals(2, error.documentNumber)
            assertEquals("p1.xhtml", error.documentName)
            assertEquals(Issue.MISSING_IMAGE, error.issue)
        }

        val blank = ComicEpubLayout.Analysis(listOf(document(0, emptyList())), isComplete = true)
        assertFalse(blank.isAutomaticComic)
        try {
            blank.comicPages()
            fail("Expected a book without pictures to be refused")
        } catch (error: LibraryImportException) {
            assertEquals(LibraryImportException.NotImageComic, error)
        }

        // A normal import stops at the first document that is not one whole picture.
        assertTrue(ComicEpubLayout.stopsAfter(multiple.documents[0], ComicEpubLayout.Purpose.AUTOMATIC_DETECTION))
        assertFalse(ComicEpubLayout.stopsAfter(multiple.documents[0], ComicEpubLayout.Purpose.EXPLICIT_COMIC))
        assertFalse(ComicEpubLayout.Analysis(listOf(document(0, listOf("a.png"))), isComplete = false).isAutomaticComic)
    }

    @Test
    fun messagesMatchIosWordForWord() {
        assertEquals(
            "这本 EPUB 的第 2 个页面（page-2.xhtml）有文字正文，转成漫画会丢失或改变内容。可以选“用原版打开”，按原来的排版阅读。",
            LibraryImportException.ComicLayoutUnsupported(2, "page-2.xhtml", Issue.VISIBLE_TEXT).message
        )
        assertEquals(
            "第 1 个页面（page-1.xhtml）用 SVG 裁切或拼接画面",
            LibraryImportException.ComicLayoutUnsupported(1, "page-1.xhtml", Issue.SVG_LAYOUT).reason
        )
        assertEquals(
            "页数 3→4，可映射 4 条，无法映射 0 条。无法映射的阅读位置回到第一页、书签移除，原文修订与误标保留原页号。旧副本在切换成功后删除。",
            ComicRepairPlan.message(3, 4, 4, 0)
        )
        assertEquals("这本书的页数没有变化（共 4 页），无需修复。", ComicRepairException.UpToDate(4).message)
        assertEquals(
            "所选文件与这本书当初导入的 EPUB 不一致，请选择原来的 EPUB 文件。",
            ComicRepairException.DifferentSource.message
        )
        assertEquals(
            "《Leaky》现在共 4 页。",
            ComicRepairResult("Leaky", 4, stateSaved = true, oldCopyRemoved = true).message
        )
    }

    @Test
    fun pageRemapMatchesPicturesByFingerprintAndOccurrence() {
        assertEquals(listOf(0, 1, 3), ComicPageRemap.mapping(listOf("h1", "h2", "h4"), listOf("h1", "h2", "h3", "h4")))
        assertEquals(listOf(0, 2, 1), ComicPageRemap.mapping(listOf("a", "a", "b"), listOf("a", "b", "a", "a")))
        assertEquals(listOf(0, null, null), ComicPageRemap.mapping(listOf("a", "a", "x"), listOf("a")))

        // The comic reader's own locators, and older shapes it still reads.
        assertEquals(2, ComicPageRemap.pageIndex(comicLocator(2, 3), 3))
        assertEquals(1, ComicPageRemap.pageIndex("""{"locations":{"position":2}}""", 3))
        assertEquals(2, ComicPageRemap.pageIndex("""{"locations":{"fragments":["page=3"]}}""", 3))
        assertEquals(2, ComicPageRemap.pageIndex("""{"locations":{"totalProgression":1}}""", 3))
        assertNull(ComicPageRemap.pageIndex("not json", 3))

        val moved = JSONObject(ComicPageRemap.movedLocatorJson(comicLocator(2, 3), 3, 4))
        assertEquals(3, moved.getInt("page"))
        assertEquals("第 4 / 4 页", moved.getString("title"))
        assertEquals(1.0, moved.getDouble("totalProgression"), 0.0)
        assertEquals(4, moved.getJSONObject("locations").getInt("position"))
        assertEquals("page=4", moved.getJSONObject("locations").getJSONArray("fragments").getString(0))
        assertEquals(3, ComicPageRemap.pageIndex(moved.toString(), 4))
        assertEquals(1.0 / 3, ComicPageRemap.progress(1, 4), 1e-9)

        // Per-page state: a page the new copy cannot place keeps its number.
        val pages = mapOf(0 to listOf("m0"), 1 to listOf("m1a", "m1b"), 2 to listOf("m2"))
        val mapping = listOf(0, null, 3)
        assertEquals(mapOf(0 to listOf("m0"), 1 to listOf("m1a", "m1b"), 3 to listOf("m2")), ComicPageRemap.remapPages(pages, mapping))
        assertEquals(2 to 2, ComicPageRemap.count(pages, mapping))
    }

    private fun document(index: Int, paths: List<String>, missing: Boolean = false): ComicEpubLayout.Document =
        ComicEpubLayout.document(
            spineIndex = index,
            name = "p$index.xhtml",
            images = paths.map { path ->
                ComicEpubLayout.ImageReference(
                    source = path,
                    key = path,
                    fileExtension = ComicEpubLayout.imageExtension(null, path),
                    exists = !missing
                )
            },
            markup = ComicEpubLayout.MarkupAnalysis(paths, 0, emptySet())
        )

    private fun comicLocator(page: Int, count: Int): String =
        """{"href":"comic","type":"application/vnd.comicbook+zip","title":"第 ${page + 1} / $count 页",""" +
            """"locations":{"fragments":["page=${page + 1}"],"position":${page + 1},"progression":${page.toDouble() / (count - 1)},""" +
            """"totalProgression":${page.toDouble() / (count - 1)}},"page":$page,"totalProgression":${page.toDouble() / (count - 1)}}"""
}
