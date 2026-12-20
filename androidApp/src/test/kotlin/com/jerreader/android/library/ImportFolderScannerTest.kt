package com.jerreader.android.library

import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryShelfKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.10.0 §2.5: what 从文件夹里找 lists, how deep and how many, and in what order. */
class ImportFolderScannerTest {
    private class Tree {
        val children = LinkedHashMap<String, MutableList<FolderEntry>>()
        var listings = 0

        fun dir(parent: String, id: String, name: String = id) {
            children.getOrPut(parent) { mutableListOf() } += FolderEntry(id, name, true, -1, 0)
            children.getOrPut(id) { mutableListOf() }
        }

        fun file(parent: String, name: String, modified: Long = 0, size: Long = 10, id: String = "$parent/$name") {
            children.getOrPut(parent) { mutableListOf() } += FolderEntry(id, name, false, size, modified)
        }

        val listing: (String) -> List<FolderEntry> = { id ->
            listings += 1
            children[id].orEmpty()
        }
    }

    private val all = ImportFolderScanner.extensionsFor(LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.ALL))

    @Test fun foldersRemainNavigableWithRecursionOffAndDuplicateNamesAreDistinct() {
        val tree = Tree()
        tree.file("root", "same.PDF")
        tree.dir("root", "a", "A")
        tree.dir("a", "root", "cycle")
        tree.file("a", "same.PDF")
        tree.file("a", "photo.zip")
        tree.file("a", "empty.epub", size = 0)
        val flat = ImportFolderScanner.collect("root", tree.listing, setOf("pdf"), maxDepth = 0)
        assertEquals(listOf("A"), flat.directories.map { it.name })
        assertEquals(1, flat.files.size)
        val deep = ImportFolderScanner.collect("root", tree.listing, setOf("pdf"))
        assertEquals(setOf("", "A"), deep.files.map { it.directory }.toSet())
        assertEquals(2, deep.files.map { it.documentId }.distinct().size)
        assertEquals(3, tree.listings)
    }

    @Test fun extensionsFollowTheChosenFormatAndSection() {
        assertEquals(setOf("epub", "pdf", "docx", "txt"), all)
        assertEquals(setOf("pdf"), ImportFolderScanner.extensionsFor(LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.PDF)))
        assertEquals(
            setOf("epub", "pdf", "azw3", "mobi", "cbz"),
            ImportFolderScanner.extensionsFor(LibraryImportRequest(LibraryShelfKind.COMICS, LibraryImportChoice.ALL))
        )
        assertEquals(setOf("cbz"), ImportFolderScanner.extensionsFor(LibraryImportRequest(LibraryShelfKind.COMICS, LibraryImportChoice.CBZ)))
        // .text is accepted by the name check but the importer does not know it.
        assertEquals(setOf("txt"), ImportFolderScanner.extensionsFor(LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.TXT)))
    }

    @Test fun listsTheFormatsAskedForFromSubfoldersNewestFirst() {
        val tree = Tree()
        tree.file("root", "old.epub", modified = 100)
        tree.file("root", "photo.jpg", modified = 900)
        tree.file("root", "~\$notes.docx", modified = 901)
        tree.file("root", "notes.docx", modified = 300)
        tree.dir("root", "a")
        tree.file("a", "newest.PDF", modified = 500)
        tree.dir("a", "b")
        tree.file("b", "deep.txt", modified = 200)
        tree.file("b", "same-time-b.epub", modified = 400)
        tree.file("b", "Same-time-a.epub", modified = 400)
        tree.file("root", "noextension")
        tree.file("root", "archive.zip", modified = 800)

        val scan = ImportFolderScanner.collect("root", tree.listing, all)
        assertEquals(
            listOf("newest.PDF", "Same-time-a.epub", "same-time-b.epub", "notes.docx", "deep.txt", "old.epub"),
            scan.files.map { it.name }
        )
        assertEquals(listOf("pdf", "epub", "epub", "docx", "txt", "epub"), scan.files.map { it.extension })
        assertFalse(scan.reachedLimit)
    }

    @Test fun onlyTheChosenFormatIsListed() {
        val tree = Tree()
        tree.file("root", "a.epub", 1)
        tree.file("root", "b.pdf", 2)
        val pdfOnly = ImportFolderScanner.extensionsFor(LibraryImportRequest(LibraryShelfKind.BOOKS, LibraryImportChoice.PDF))
        assertEquals(listOf("b.pdf"), ImportFolderScanner.collect("root", tree.listing, pdfOnly).files.map { it.name })
    }

    @Test fun hiddenFoldersAndFilesAreSkipped() {
        val tree = Tree()
        tree.dir("root", ".Trash")
        tree.file(".Trash", "gone.epub")
        tree.file("root", ".hidden.epub")
        tree.file("root", "kept.epub")
        assertEquals(listOf("kept.epub"), ImportFolderScanner.collect("root", tree.listing, all).files.map { it.name })
    }

    @Test fun stopsSixFoldersDown() {
        val tree = Tree()
        var parent = "root"
        for (level in 1..8) {
            val id = "d$level"
            tree.dir(parent, id)
            tree.file(id, "level$level.epub")
            parent = id
        }
        tree.file("root", "level0.epub")
        val names = ImportFolderScanner.collect("root", tree.listing, all).files.map { it.name }.toSet()
        assertEquals((0..6).map { "level$it.epub" }.toSet(), names)
        assertTrue("level7.epub" !in names)
    }

    @Test fun stopsAtTheFileLimitAndSaysSo() {
        val tree = Tree()
        for (index in 0 until 2_005) tree.file("root", "book$index.epub", modified = index.toLong())
        val scan = ImportFolderScanner.collect("root", tree.listing, all)
        assertEquals(ImportFolderScanner.MAX_FILES, scan.files.size)
        assertTrue(scan.reachedLimit)

        val exact = Tree()
        for (index in 0 until 2_000) exact.file("root", "book$index.epub")
        val exactScan = ImportFolderScanner.collect("root", exact.listing, all)
        assertEquals(2_000, exactScan.files.size)
        assertFalse(exactScan.reachedLimit)
    }

    @Test fun stopsAtTheEntryLimitWithoutReadingEveryFolder() {
        val tree = Tree()
        for (folder in 0 until 40) {
            tree.dir("root", "f$folder")
            for (index in 0 until 100) tree.file("f$folder", "junk$index.bin")
        }
        val scan = ImportFolderScanner.collect("root", tree.listing, all, maxEntries = 500)
        assertTrue(scan.reachedLimit)
        assertTrue(tree.listings < 40)
    }

    @Test fun aCancelledWalkStops() {
        val tree = Tree()
        tree.dir("root", "a")
        var checks = 0
        try {
            ImportFolderScanner.collect("root", tree.listing, all, checkCancelled = {
                checks += 1
                if (checks == 2) throw IllegalStateException("cancelled")
            })
            org.junit.Assert.fail("the walk went on")
        } catch (expected: IllegalStateException) {
            assertEquals(2, checks)
        }
    }

    @Test fun sizeTextIsShortAndSaysNothingWhenUnknown() {
        assertEquals(null, folderFileSizeText(-1))
        assertEquals("512 B", folderFileSizeText(512))
        assertEquals("2 KB", folderFileSizeText(2048))
        assertEquals("3.5 MB", folderFileSizeText((3.5 * 1024 * 1024).toLong()))
    }
}
