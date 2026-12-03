package com.jerreader.android.backup

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.comic.ComicBookState
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.comic.ComicCorrection
import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.android.comic.ComicStateBackup
import com.jerreader.android.comic.ComicStateBackupRecord
import com.jerreader.android.comic.ComicStateEditor
import com.jerreader.android.comic.ComicUnitRect
import com.jerreader.android.data.BookEntity
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.library.ImmutablePublicationStore
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.settings.AndroidAppSettingsStore
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.shared.library.LibraryBackupPolicy
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.2.2: the comics' 改字, 误标 and directions travel in a backup and come
 * back on the book with the same content, through the real service, Room and
 * archive on the device. Old archives without them and bad records never
 * fail a restore. The record format and merge rules alone are
 * `comic.ComicStateBackupTest`.
 */
class ComicStateBackupRestoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: JerreaderDatabase
    private lateinit var policyStore: BackupPolicyStore
    private lateinit var originalPolicy: LibraryBackupPolicy
    private lateinit var publicationStore: ImmutablePublicationStore
    private lateinit var root: File
    private lateinit var states: ComicBookStateStore
    private lateinit var service: LibraryBackupService
    private val archives = mutableListOf<File>()
    private val balloon = ComicUnitRect(0.2, 0.3, 0.15, 0.2)
    private val caption = ComicUnitRect(0.6, 0.1, 0.3, 0.08)

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        policyStore = BackupPolicyStore(context)
        originalPolicy = policyStore.policy.value
        root = File(context.cacheDir, "comic-backup-test-${System.nanoTime()}").apply { mkdirs() }
        publicationStore = ImmutablePublicationStore(context, root)
        states = ComicBookStateStore(File(root, "states"))
        service = LibraryBackupService(
            context = context,
            database = database,
            publicationStore = publicationStore,
            appSettings = AndroidAppSettingsStore(context),
            translationSettings = AndroidTranslationSettingsStore(context),
            directoryStore = BackupDirectoryStore(context),
            policyStore = policyStore,
            comicStates = states
        )
    }

    @After
    fun tearDown() {
        policyStore.update { originalPolicy }
        database.close()
        archives.forEach { it.delete() }
        root.walkBottomUp().forEach { it.setWritable(true) }
        root.deleteRecursively()
    }

    @Test
    fun anArchiveWithoutComicRecordsRestoresAsBefore() = runBlocking {
        val bytes = "an old comic".toByteArray()
        val archive = writeEntries(listOf(
            "manifest.json" to manifest(),
            "library/books.json" to booksJson(archiveBook("old-id", "旧书", "old.cbz", bytes)),
            "library/publications/old.cbz" to bytes
        ))

        val result = service.restore(Uri.fromFile(archive))

        assertEquals(1, result.books)
        assertFalse(result.comicStates.present)
        assertNull(result.comicStates.summary)
        assertFalse(states.state("old-id").hasLearnedChanges)
    }

    @Test
    fun recordsLandOnTheBookWithTheSameContentUnderItsLocalIdAndRepeatWithoutDuplicates() = runBlocking {
        val local = localBook("local-id", "漫画", "local.cbz", "the comic's bytes")
        val bytes = "the comic's bytes".toByteArray()
        val state = ComicBookState(
            directionOverride = ComicReadingDirection.LEFT_TO_RIGHT,
            notText = mapOf(3 to listOf(caption)),
            corrections = mapOf(2 to listOf(ComicCorrection(balloon, "猫", recognized = "ねこ", updatedAtMillis = 100)))
        )
        val archive = writeEntries(listOf(
            "manifest.json" to manifest(),
            "library/books.json" to booksJson(archiveBook("exported-id", "漫画", "exported.cbz", bytes)),
            "library/publications/exported.cbz" to bytes,
            ComicStateBackup.ENTRY to comicEntry(ComicStateBackupRecord("exported-id", local.fingerprint, null, "漫画", state))
        ))

        val first = service.restore(Uri.fromFile(archive))
        assertTrue(first.comicStates.present)
        assertEquals(1, first.comicStates.restoredBooks)
        assertTrue(first.comicStates.skipped.isEmpty())
        val restored = ComicBookStateStore(File(root, "states")).state(local.id)
        assertEquals("猫", restored.correction(2, balloon))
        assertTrue(restored.isNotText(3, caption))
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, restored.directionOverride)
        assertFalse("Nothing lands under the exported ID", states.state("exported-id").hasLearnedChanges)

        // The reader corrects the block again here, later than the backup.
        assertTrue(ComicStateEditor(local.id, states).correct(2, balloon, recognized = "猫", text = "ねこ").isSaved)

        val second = service.restore(Uri.fromFile(archive))
        assertEquals(0, second.comicStates.restoredBooks)
        assertEquals(1, second.comicStates.unchangedBooks)
        assertEquals(1, second.comicStates.keptLocal)
        val again = ComicBookStateStore(File(root, "states")).state(local.id)
        assertEquals(1, again.corrections[2]?.size)
        assertEquals("ねこ", again.correction(2, balloon))
        assertEquals(1, again.notText[3]?.size)
    }

    @Test
    fun badComicRecordsAreSkippedWithoutFailingTheRestore() = runBlocking {
        val bytes = "a comic in the archive".toByteArray()
        val fingerprint = sha256(bytes)
        val good = ComicBookState(notText = mapOf(1 to listOf(caption))).toJson()
        val books = JSONArray()
            .put(JSONObject().put("bookId", "archived-id").put("fingerprint", fingerprint).put("title", "漫画").put("state", good))
            .put(JSONObject().put("bookId", "archived-id").put("fingerprint", "another").put("title", "身份不符").put("state", good))
            .put(JSONObject().put("bookId", "missing").put("fingerprint", "missing-fp").put("title", "不在书架").put("state", good))
            .put(JSONObject().put("bookId", "x").put("fingerprint", fingerprint).put("title", "坏记录").put("state", "{"))
        val archive = writeEntries(listOf(
            "manifest.json" to manifest(),
            "library/books.json" to booksJson(archiveBook("archived-id", "漫画", "archived.cbz", bytes)),
            "library/publications/archived.cbz" to bytes,
            ComicStateBackup.ENTRY to JSONObject().put("formatVersion", 1).put("books", books).toString().toByteArray()
        ))

        val result = service.restore(Uri.fromFile(archive))

        assertEquals(1, result.books)
        assertEquals(1, result.comicStates.restoredBooks)
        assertEquals(3, result.comicStates.skipped.size)
        assertTrue(states.state("archived-id").isNotText(1, caption))

        val garbage = writeEntries(listOf(
            "manifest.json" to manifest(),
            ComicStateBackup.ENTRY to "not json at all".toByteArray()
        ))
        val unreadable = service.restore(Uri.fromFile(garbage))
        assertEquals(listOf("漫画记录无法读取"), unreadable.comicStates.skipped)
    }

    @Test
    fun namesakeBooksEachGetTheirOwnRecords() = runBlocking {
        val second = localBook("local-b", "同名", "b.cbz", "book b")
        val first = localBook("local-a", "同名", "a.cbz", "book a")
        fun corrected(text: String) =
            ComicBookState(corrections = mapOf(0 to listOf(ComicCorrection(balloon, text, recognized = "x"))))
        val archive = writeEntries(listOf(
            "manifest.json" to manifest(),
            ComicStateBackup.ENTRY to comicEntry(
                ComicStateBackupRecord("exported-a", first.fingerprint, null, "同名", corrected("甲")),
                ComicStateBackupRecord("exported-b", second.fingerprint, null, "同名", corrected("乙"))
            )
        ))

        val result = service.restore(Uri.fromFile(archive))

        assertEquals(2, result.comicStates.restoredBooks)
        assertEquals("甲", states.state(first.id).correction(0, balloon))
        assertEquals("乙", states.state(second.id).correction(0, balloon))
    }

    // MARK: Helpers

    private fun localBook(id: String, title: String, fileName: String, content: String): BookEntity {
        val file = publicationStore.resolvePublication(fileName).apply {
            parentFile!!.mkdirs()
            writeText(content)
            setReadOnly()
        }
        val snapshot = PublicationIntegrity.capture(file)
        val book = BookEntity(
            id = id, title = title, author = null, language = "ja",
            publicationFileName = fileName, coverFileName = null, fingerprint = snapshot.sha256,
            fileSize = file.length(), publicationLastModified = file.lastModified(), importedAtEpochMillis = 1,
            lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null, sourceFormat = "comic"
        )
        runBlocking { database.bookDao().insertIgnoringExisting(listOf(book)) }
        return book
    }

    private fun archiveBook(id: String, title: String, fileName: String, bytes: ByteArray): JSONObject {
        val fingerprint = sha256(bytes)
        return JSONObject().put("id", id).put("title", title).put("publicationFileName", fileName)
            .put("fingerprint", fingerprint).put("sourceFingerprint", fingerprint)
            .put("fileSize", bytes.size.toLong()).put("publicationLastModified", 1_700_000_000_000)
            .put("sourceFormat", "comic")
    }

    private fun booksJson(vararg books: JSONObject): ByteArray =
        JSONObject().put("books", JSONArray(books.toList())).toString().toByteArray()

    private fun comicEntry(vararg records: ComicStateBackupRecord): ByteArray =
        ComicStateBackup.encode(records.toList(), exportedAtMillis = 1).toByteArray()

    private fun manifest(): ByteArray = JSONObject().put("format", "jerreader.backup")
        .put("formatVersion", 1).put("createdAt", 100).put("scopes", JSONArray(listOf("LIBRARY", "READING")))
        .toString().toByteArray()

    private fun sha256(bytes: ByteArray): String {
        val file = File.createTempFile("comic-digest-", ".bin", context.cacheDir)
        return try {
            file.writeBytes(bytes)
            PublicationIntegrity.capture(file).sha256
        } finally {
            file.delete()
        }
    }

    private fun writeEntries(entries: List<Pair<String, ByteArray>>): File {
        val file = File.createTempFile("comic-backup-", ".jerbackup.zip", context.cacheDir)
        archives.add(file)
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
        return file
    }
}
