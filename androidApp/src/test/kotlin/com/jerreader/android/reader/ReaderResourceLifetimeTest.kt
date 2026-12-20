package com.jerreader.android.reader

import com.jerreader.android.library.EpubArchiveCheck
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.shared.library.ImportFileCheck
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.readium.r2.shared.util.Try

class ReaderResourceLifetimeTest {
    @Test fun closeRejectsNewReadsAndWaitsForLastReader() = runBlocking {
        var releases = 0
        val gate = ReaderResourceLifetime { releases++ }
        val entered = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<Unit>()
        val first = async { gate.whileOpen { entered.complete(Unit); ready.await(); Try.success(7) } }
        entered.await()
        gate.close()
        assertEquals(0, releases)
        assertTrue(gate.whileOpen<Int> { error("late read") }.isFailure)
        assertNull(gate.acquire { 1 })
        ready.complete(Unit)
        assertEquals(7, first.await().getOrNull())
        gate.close()
        assertEquals(1, releases)
    }

    @Test fun failedReaderReleasesAndPropagates() {
        var releases = 0
        val gate = ReaderResourceLifetime { releases++ }
        val cause = runCatching { runBlocking { gate.whileOpen<Int> { gate.close(); error("archive failure") } } }
        assertEquals("archive failure", cause.exceptionOrNull()?.message)
        assertEquals(1, releases)
    }

    @Test fun completeZipOrOfficePackageIsNotADeferredEpub() {
        for (name in listOf("[Content_Types].xml", "word/document.xml", "cover.jpg")) {
            val bytes = java.io.ByteArrayOutputStream()
            ZipOutputStream(bytes).use { z ->
                z.putNextEntry(ZipEntry(name))
                z.write(kotlin.random.Random(42).nextBytes(if (name == "cover.jpg") 256 else 85000))
                z.closeEntry()
            }
            val head = bytes.toByteArray().take(ImportFileCheck.HEAD_BYTES).toByteArray()
            assertFalse(ImportFileCheck.mayHaveLateEpubContainer(head))
        }
    }

    @Test fun containerAfterCoverAndBrokenPackages() {
        val f = File.createTempFile("staged", ".epub")
        try {
            fun write(path: String, encoding: java.nio.charset.Charset = Charsets.UTF_8, invalid: Boolean = false) {
                ZipOutputStream(f.outputStream()).use { z ->
                    fun add(name: String, bytes: ByteArray) {
                        z.putNextEntry(ZipEntry(name))
                        z.write(bytes)
                        z.closeEntry()
                    }
                    add("item/standard.opf", "<package/>".toByteArray())
                    add("item/cover.jpg", kotlin.random.Random(42).nextBytes(850000))
                    val xml = if (invalid) "<oops>" else
                        """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="$path"/></rootfiles></container>"""
                    add("META-INF/container.xml", xml.toByteArray(encoding))
                }
            }
            for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16)) {
                write("item/standard.opf", charset)
                val head = ByteArray(ImportFileCheck.HEAD_BYTES)
                java.io.DataInputStream(f.inputStream()).use { it.readFully(head) }
                assertFalse(ImportFileCheck.matches("epub", head))
                assertTrue(ImportFileCheck.mayHaveLateEpubContainer(head))
                val initial = PublicationIntegrity.capture(f)
                assertTrue(EpubArchiveCheck.accepts(f))
                assertTrue(PublicationIntegrity.isUnchanged(initial))
            }
            for (name in listOf("missing.opf", "../item/standard.opf", "/item/standard.opf")) {
                write(name)
                assertFalse(EpubArchiveCheck.accepts(f))
            }
            write("item/standard.opf", invalid = true)
            assertFalse(EpubArchiveCheck.accepts(f))
            f.writeText("PK fake META-INF/container.xml")
            assertFalse(EpubArchiveCheck.accepts(f))
            val original = PublicationIntegrity.capture(f)
            f.appendText("changed")
            assertFalse(PublicationIntegrity.unchangedOrRemoved(original))
            assertTrue(f.delete())
            assertTrue(PublicationIntegrity.unchangedOrRemoved(original))
        } finally { f.delete() }
    }

    @Test fun pdfTitleUsesStrictCodePageAndOnlyRemovesPublishingSuffix() {
        val title = com.jerreader.android.library.pdfDisplayTitle("<8CBB91E390A28A4582CC8F94918A20566F6C2E362E696E6462>")
        check(title == "現代世界の諸相 Vol.6")
        check(com.jerreader.android.library.pdfDisplayTitle("A.indb 说明") == "A.indb 说明")
        check(com.jerreader.android.library.pdfDisplayTitle("<8CB>") == null)
    }
}
