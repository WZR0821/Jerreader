package com.jerreader.android.comic

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import com.jerreader.shared.ui.isSingleWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicArchiveAndStateTest {
    @Test
    fun pageEntriesUseNaturalPathSegmentOrderAndSkipHiddenFiles() {
        val temp = File.createTempFile("comic-natural-sort", ".cbz")
        try {
            FileOutputStream(temp).use { out ->
                ZipOutputStream(out).use { zip ->
                    listOf(
                        "vol1/page_10.jpg",
                        "vol1/page_2.jpg",
                        "vol1/page_1.jpg",
                        "__MACOSX/vol1/._page_1.jpg",
                        "vol1/.DS_Store",
                        "vol2/page_1.png",
                        "vol10/page_1.png",
                        "nested/ComicInfo.xml"
                    ).forEach { name ->
                        zip.putNextEntry(ZipEntry(name))
                        if (name.endsWith("ComicInfo.xml")) {
                            val xml = ComicArchive.infoXml(
                                title = "Natural Comic",
                                author = "Author",
                                language = "en",
                                direction = ComicReadingDirection.LEFT_TO_RIGHT,
                                pageCount = 5
                            )
                            zip.write(xml.toByteArray())
                        } else {
                            zip.write(byteArrayOf(1, 2, 3))
                        }
                        zip.closeEntry()
                    }
                }
            }

            ZipFile(temp).use { zip ->
                val entries = ComicArchive.pageEntries(zip)
                assertEquals(
                    listOf(
                        "vol1/page_1.jpg",
                        "vol1/page_2.jpg",
                        "vol1/page_10.jpg",
                        "vol2/page_1.png",
                        "vol10/page_1.png"
                    ),
                    entries
                )
                val info = ComicArchive.info(zip)
                assertEquals("Natural Comic", info.title)
                assertEquals("Author", info.writer)
                assertEquals("en", info.language)
                assertEquals(false, info.rightToLeft)
            }
        } finally {
            temp.delete()
        }
    }

    /** `<Manga>No</Manga>` is left to right even for a Japanese book; only no answer falls back to the language. */
    @Test
    fun declaredDirectionWinsOverLanguage() {
        fun cbzDirection(manga: String?, language: String?): ComicReadingDirection {
            val temp = File.createTempFile("comic-direction", ".cbz")
            try {
                FileOutputStream(temp).use { out ->
                    ZipOutputStream(out).use { zip ->
                        zip.putNextEntry(ZipEntry("001.jpg"))
                        zip.write(byteArrayOf(1, 2, 3))
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry("ComicInfo.xml"))
                        val lines = buildList {
                            add("<ComicInfo>")
                            add("  <Title>Direction</Title>")
                            language?.let { add("  <LanguageISO>$it</LanguageISO>") }
                            manga?.let { add("  <Manga>$it</Manga>") }
                            add("</ComicInfo>")
                        }
                        zip.write(lines.joinToString("\n").toByteArray())
                        zip.closeEntry()
                    }
                }
                return ComicArchive.open(temp).use { zip ->
                    val info = ComicArchive.info(zip)
                    ComicReadingDirection.resolved(info.rightToLeft, info.language)
                }
            } finally {
                temp.delete()
            }
        }

        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, cbzDirection("No", "ja"))
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, cbzDirection("No", null))
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, cbzDirection("YesAndRightToLeft", "en"))
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, cbzDirection("Yes", "en"))
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, cbzDirection(null, "ja"))
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, cbzDirection(null, null))
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, cbzDirection(null, "en"))
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, cbzDirection("Unknown", "zh"))

        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, ComicReadingDirection.resolved(true, "en"))
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, ComicReadingDirection.resolved(false, "ja"))
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, ComicReadingDirection.resolved(null, "ja-JP"))
    }

    /** A CBZ made from a MOBI/EPUB records its direction both ways, as iOS `ComicInfoXML.make`. */
    @Test
    fun generatedComicInfoRecordsBothDirections() {
        val ltr = ComicArchive.infoXml("T", null, "ja", ComicReadingDirection.LEFT_TO_RIGHT, 3)
        val rtl = ComicArchive.infoXml("T", null, "en", ComicReadingDirection.RIGHT_TO_LEFT, 3)
        assertTrue(ltr.contains("<Manga>No</Manga>"))
        assertTrue(rtl.contains("<Manga>YesAndRightToLeft</Manga>"))
        val temp = File.createTempFile("comic-generated", ".cbz")
        try {
            FileOutputStream(temp).use { out ->
                ZipOutputStream(out).use { zip ->
                    zip.putNextEntry(ZipEntry("0001.jpg"))
                    zip.write(byteArrayOf(1))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("ComicInfo.xml"))
                    zip.write(ltr.toByteArray())
                    zip.closeEntry()
                }
            }
            ComicArchive.open(temp).use { zip ->
                val info = ComicArchive.info(zip)
                assertEquals(false, info.rightToLeft)
                assertEquals(
                    ComicReadingDirection.LEFT_TO_RIGHT,
                    ComicReadingDirection.resolved(info.rightToLeft, info.language)
                )
            }
        } finally {
            temp.delete()
        }
    }

    /** A CBZ zipped on a Japanese Windows names its pages in Shift_JIS (MS932), without the UTF-8 flag. */
    @Test
    fun shiftJisNamedArchiveOpensWithMs932() {
        val ms932 = Charset.forName("MS932")
        val temp = File.createTempFile("comic-sjis", ".cbz")
        try {
            FileOutputStream(temp).use { out ->
                ZipOutputStream(out, ms932).use { zip ->
                    listOf("第1話/ページ10.jpg", "第1話/ページ2.jpg", "第1話/表紙.png").forEach { name ->
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(byteArrayOf(1, 2, 3))
                        zip.closeEntry()
                    }
                    zip.putNextEntry(ZipEntry("ComicInfo.xml"))
                    zip.write(ComicArchive.infoXml("日本語", null, "ja", ComicReadingDirection.RIGHT_TO_LEFT, 3).toByteArray())
                    zip.closeEntry()
                }
            }
            // The names are not UTF-8, which is what failed as 漫画无法读取.
            val utf8Failure = runCatching {
                ZipFile(temp).use { zip -> zip.entries().asSequence().map { it.name }.toList() }
            }.exceptionOrNull()
            assertTrue(utf8Failure is java.util.zip.ZipException || utf8Failure is IllegalArgumentException)

            ComicArchive.open(temp).use { zip ->
                assertEquals(
                    listOf("第1話/ページ2.jpg", "第1話/ページ10.jpg", "第1話/表紙.png"),
                    ComicArchive.pageEntries(zip)
                )
                assertEquals(true, ComicArchive.info(zip).rightToLeft)
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun utf8ArchiveStillOpensAsUtf8() {
        val temp = File.createTempFile("comic-utf8", ".cbz")
        try {
            FileOutputStream(temp).use { out ->
                ZipOutputStream(out).use { zip ->
                    zip.putNextEntry(ZipEntry("第1話/001.jpg"))
                    zip.write(byteArrayOf(1))
                    zip.closeEntry()
                }
            }
            ComicArchive.open(temp).use { zip ->
                assertEquals(listOf("第1話/001.jpg"), ComicArchive.pageEntries(zip))
                assertNull(ComicArchive.info(zip).rightToLeft)
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun unitRectContainsItsEdgesOnly() {
        val balloon = ComicUnitRect(0.10, 0.20, 0.30, 0.40)
        assertTrue(balloon.contains(0.10, 0.20))
        assertTrue(balloon.contains(0.25, 0.45))
        assertTrue(balloon.contains(0.40, 0.60))
        assertFalse(balloon.contains(0.05, 0.45))
        assertFalse(balloon.contains(0.25, 0.61))
    }

    @Test
    fun unitRectMatchesByIouAndRejectsWideManualBoxAroundSmallBalloon() {
        val balloon = ComicUnitRect(0.20, 0.30, 0.15, 0.20)
        val jittered = ComicUnitRect(0.205, 0.305, 0.148, 0.198)
        val wideBox = ComicUnitRect(0.05, 0.10, 0.60, 0.60)
        assertTrue(balloon.matches(jittered))
        assertFalse(balloon.matches(wideBox))
    }

    @Test
    fun bookStateTracksLearnedChanges() {
        val empty = ComicBookState()
        assertFalse(empty.hasLearnedChanges)
        val withNotText = empty.copy(notText = mapOf(0 to listOf(ComicUnitRect(0.1, 0.1, 0.2, 0.2))))
        assertTrue(withNotText.hasLearnedChanges)
    }

    @Test
    fun parsePageIndexReadsComicAndReadiumPdfLocators() {
        assertEquals(3, ComicReaderSession.parsePageIndex("""{"page":3}""", 18))
        val readiumPdf = """{"href":"publication.pdf","type":"application/pdf","locations":{"position":5,"fragments":["page=5"],"jerreaderPdfPositions":"readium-3.4"}}"""
        assertEquals(4, ComicReaderSession.parsePageIndex(readiumPdf, 18))
        val legacyPdf = """{"href":"publication.pdf","type":"application/pdf","locations":{"position":5}}"""
        assertEquals(3, ComicReaderSession.parsePageIndex(legacyPdf, 18))
        val fragmentOnly = """{"locations":{"fragments":["page=2"]}}"""
        assertEquals(1, ComicReaderSession.parsePageIndex(fragmentOnly, 18))
    }

    @Test
    fun comicVisionResponsesSkipsReasoningItems() {
        val body = """
            {
              "output": [
                {"type": "reasoning", "content": [{"type": "reasoning_text", "text": "internal thought"}]},
                {"type": "message", "content": [{"type": "output_text", "text": "{\"source\":\"はあ\",\"translation\":\"唉\",\"note\":\"\"}"}]}
              ]
            }
        """.trimIndent()
        val text = ComicVisionAIService.answerText(body, com.jerreader.android.translation.AIAPIStyle.RESPONSES)
        val parsed = text?.let(ComicVisionAIService::parse)
        assertEquals("はあ", parsed?.source)
        assertEquals("唉", parsed?.translation)
    }

    @Test
    fun singleWordMatchesIosVocabularyCandidatePolicy() {
        assertTrue("reader's".isSingleWord())
        assertTrue("café".isSingleWord())
        assertTrue("食べました".isSingleWord())
        assertTrue("结构".isSingleWord())
        assertFalse("日本の医療を背負っていくのは君達です".isSingleWord())
        assertFalse("This is a sentence.".isSingleWord())
        assertFalse("これは文です。".isSingleWord())
    }

    @Test
    fun speechAvailabilityMatchesIosDefaults() {
        assertFalse(com.jerreader.android.speech.SpeechFeatureAvailability.IS_ENABLED)
        assertTrue(com.jerreader.android.speech.SpeechFeatureAvailability.LEARNING_REVIEW_IS_ENABLED)
    }
}
