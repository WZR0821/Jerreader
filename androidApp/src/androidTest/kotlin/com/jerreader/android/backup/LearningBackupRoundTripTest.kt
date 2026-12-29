package com.jerreader.android.backup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfDocument
import androidx.documentfile.provider.DocumentFile
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.reader.ReaderRecordRepository
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.data.BookEntity
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.PersonalCardNote
import com.jerreader.android.data.ReadingAnnotationEntity
import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.android.data.SOURCE_COMIC
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.learning.EncounterInput
import com.jerreader.android.learning.LearningMediaStore
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.ReadingActivity
import com.jerreader.android.learning.ReadingDay
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.android.library.ImmutablePublicationStore
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.settings.AndroidAppSettingsStore
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.MARK_KNOWN
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.WordEncounterRules
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.library.LibraryBackupPolicy
import com.jerreader.shared.library.LibraryBackupScope
import com.jerreader.shared.translation.TranslationResult
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.7.0 spec 2.6: where a word was met, the pictures of those places and the
 * review state of saved sentences travel in the backup, follow their books to
 * the ids the books have after a restore, and old archives restore as before.
 */
class LearningBackupRoundTripTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var policyStore: BackupPolicyStore
    private lateinit var originalPolicy: LibraryBackupPolicy
    private lateinit var root: File
    private lateinit var publicationStore: ImmutablePublicationStore
    private val databases = mutableListOf<JerreaderDatabase>()
    private val archives = mutableListOf<File>()
    private val crop = ByteArray(2048) { (it * 7).toByte() }

    @Before fun setUp() {
        policyStore = BackupPolicyStore(context)
        originalPolicy = policyStore.policy.value
        root = File(context.cacheDir, "learning-backup-test-${System.nanoTime()}").apply { mkdirs() }
        publicationStore = ImmutablePublicationStore(context, File(root, "publications"))
    }

    @After fun tearDown() {
        policyStore.update { originalPolicy }
        databases.forEach { it.close() }
        archives.forEach { it.delete() }
        root.walkBottomUp().forEach { it.setWritable(true) }
        root.deleteRecursively()
    }

    private class Side(val database: JerreaderDatabase, val media: LearningMediaStore, val repository: LearningRecordRepository,
                       val service: LibraryBackupService)

    private fun side(name: String, store: ImmutablePublicationStore = publicationStore,
                     folder: BackupDirectoryStore = BackupDirectoryStore(context), disk: File? = null): Side {
        val database = (if (disk == null) Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java)
            else Room.databaseBuilder(context, JerreaderDatabase::class.java, disk.absolutePath)).allowMainThreadQueries().build()
        databases.add(database)
        val media = LearningMediaStore(File(root, "media-$name"))
        val repository = LearningRecordRepository(database.learningDao(), media = media)
        val service = LibraryBackupService(
            context = context, database = database, publicationStore = store,
            appSettings = AndroidAppSettingsStore(context), translationSettings = AndroidTranslationSettingsStore(context),
            directoryStore = folder, policyStore = policyStore, learningMedia = media
        )
        return Side(database, media, repository, service)
    }

    private fun word(surface: String, sentence: String?) = WordExplanation(surface, surface, "よみ", LanguageCode.JAPANESE,
        "名词", listOf("意思"), sentenceContext = sentence, providerIdentifier = "mock-offline")

    private val allScopes = LibraryBackupScope.entries.toSet()
    private val baseTime = 1_780_000_000_000L

    private fun vault(directory: File): Side {
        check(directory.mkdirs())
        val folder = object : BackupDirectoryStore(context) {
            override fun directory(): DocumentFile = DocumentFile.fromFile(directory)
        }
        policyStore.update {
            LibraryBackupPolicy(automaticEnabled = true, intervalDays = 1, retentionDays = 0,
                maximumBackupCount = 2, maximumTotalBytes = 0, automaticScopes = allScopes,
                lastAutomaticBackupAtEpochMillis = baseTime - 172_800_000L)
        }
        return side(directory.name, folder = folder)
    }

    private data class VaultSeed(val files: Map<String, String>, val review: WordReviewState)

    private suspend fun seedVault(source: Side): VaultSeed {
        val rows = listOf("epub", "pdf", "cbz").map { ext ->
            val file = publicationStore.resolvePublication("moon.$ext")
            file.parentFile!!.mkdirs()
            when (ext) {
                "epub" -> InstrumentationRegistry.getInstrumentation().context.assets.open("calibre-visual.epub")
                    .use { input -> file.outputStream().use { input.copyTo(it) } }
                "pdf" -> {
                    val doc = PdfDocument()
                    try {
                        val page = doc.startPage(PdfDocument.PageInfo.Builder(240, 320, 1).create())
                        page.canvas.drawColor(android.graphics.Color.BLUE)
                        doc.finishPage(page)
                        file.outputStream().use { doc.writeTo(it) }
                    } finally {
                        doc.close()
                    }
                }
                else -> ZipOutputStream(file.outputStream()).use { zip ->
                    for (n in 1..2) {
                        val page = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
                        page.eraseColor(if (n == 1) android.graphics.Color.RED else android.graphics.Color.GREEN)
                        zip.putNextEntry(ZipEntry("000$n.png"))
                        check(page.compress(Bitmap.CompressFormat.PNG, 100, zip))
                        zip.closeEntry()
                        page.recycle()
                    }
                }
            }
            BookEntity(id = ext, title = "月夜-$ext", author = null, language = "ja",
                publicationFileName = file.name, coverFileName = null, fingerprint = PublicationIntegrity.capture(file).sha256,
                fileSize = file.length(), publicationLastModified = file.lastModified(), importedAtEpochMillis = 1,
                lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null,
                sourceFormat = if (ext == "cbz") "comic" else ext)
        }
        source.database.bookDao().insertIgnoringExisting(rows)
        val reader = ReaderRecordRepository(source.database.readerRecordDao())
        val locator = """{"href":"p.xhtml","locations":{"position":1}}"""
        check(reader.toggleBookmark("epub|moon", "epub", "月夜", locator, "章", "月", 0.4))
        reader.saveAnnotation("epub", "月夜", locator, "月", "保留笔记", "yellow", "章", 0.4)
        val key = source.repository.recordLookup(word("月", "月が出た。"), "epub", "月夜", favorite = true).lookupKey
        val graded = checkNotNull(source.repository.gradeWord(key, ReviewGrade.KNOWN, baseTime, "epub"))
        // A correct answer advances the schedule. The manual mark is a separate action.
        assertNull(graded.mark)
        assertTrue(graded.answers.single().known)
        assertEquals("epub", graded.answers.single().bookId)
        assertEquals(baseTime, graded.answers.single().at)
        assertTrue(graded.dueAt > baseTime)
        assertEquals(graded, WordReviewCodec.decode(source.repository.lookupRecord(key)?.reviewJson))
        source.repository.setMark(key, MARK_KNOWN)
        val before = WordReviewCodec.decode(source.repository.lookupRecord(key)?.reviewJson)
        assertEquals(graded.copy(mark = MARK_KNOWN), before)
        logVault("SEED grade=known automaticMark=null manualMark=${before.mark} answers=${before.answers.size} due=${before.dueAt}")
        return VaultSeed(rows.associate { it.id to it.fingerprint }, before)
    }

    private suspend fun checkRestored(tag: String, archive: File, expected: VaultSeed, books: File? = null) {
        val store = ImmutablePublicationStore(context, File(root, "restore-$tag"))
        val target = side("check-$tag", store)
        assertTrue(target.database.bookDao().allBooks().isEmpty())
        if (books != null) target.service.restore(Uri.fromFile(books))
        target.service.restore(Uri.fromFile(archive))
        val actual = target.database.bookDao().allBooks().associate {
            it.id to PublicationIntegrity.capture(store.resolvePublication(it.publicationFileName)).sha256
        }
        assertEquals(expected.files, actual)
        assertEquals("epub", target.database.readerRecordDao().allBookmarks().single().bookId)
        assertEquals("保留笔记", target.database.readerRecordDao().allAnnotations().single().noteText)
        val saved = target.database.learningDao().allWords().single()
        assertEquals("月", saved.surfaceForm)
        val after = WordReviewCodec.decode(saved.reviewJson)
        assertEquals(MARK_KNOWN, after.mark)
        assertEquals(expected.review, after)
        logVault("REVIEW $tag mark=${after.mark} answers=${after.answers.size} due=${after.dueAt} state=unchanged")
        logVault("RESTORE $tag books=3 bookmarks=1 notes=1 words=1 reviews=1")
    }

    private fun logVault(message: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2,
            android.os.Bundle().apply { putString("vaultQA", message) })
    }

    @Test fun damagedBooksCannotPublishOrRetireGoodBackups() = runBlocking<Unit> {
        val directory = File(root, "damaged")
        val source = vault(directory)
        val expected = seedVault(source)
        val service = source.service
        val originals = (0..1).map { index ->
            val result = service.backup(allScopes, baseTime + index * 1000)
            File(directory, result.archiveName)
        }.associateWith { PublicationIntegrity.capture(it) }
        val previous = policyStore.policy.value.lastAutomaticBackupAtEpochMillis
        for (ext in listOf("cbz", "pdf", "epub")) {
            val path = publicationStore.resolvePublication("moon.$ext")
            val saved = path.readBytes()
            val time = path.lastModified()
            path.writeBytes(ByteArray(saved.size))
            check(path.setLastModified(time))
            val damaged = PublicationIntegrity.capture(path)
            for (round in 1..2) {
                val now = baseTime + round * 10000
                val manual = runCatching { service.backup(allScopes, now) }.exceptionOrNull()
                val automatic = runCatching { service.backupIfDue(now) }.exceptionOrNull()
                val message = "《月夜-$ext》未通过校验，本次没有生成备份。已有备份已保留。"
                assertTrue(manual is BackupFailure && automatic is BackupFailure)
                assertEquals(message, manual?.message)
                assertEquals(message, automatic?.message)
                assertEquals(message, policyStore.lastAutomaticError.value)
                assertEquals(previous, policyStore.policy.value.lastAutomaticBackupAtEpochMillis)
                assertTrue(policyStore.policy.value.isDue(now))
                assertEquals(originals.keys, directory.listFiles()!!.toSet())
                originals.values.forEach { assertTrue(PublicationIntegrity.isUnchanged(it)) }
                assertTrue(PublicationIntegrity.isUnchanged(damaged))
                logVault("DAMAGED $ext round=$round manual=failed automatic=failed due=true kept=2 $message")
            }
            path.writeBytes(saved)
            check(path.setLastModified(time))
        }
        for ((i, file) in originals.keys.withIndex()) checkRestored("good-$i", file, expected)
    }

    @Test fun aReadableManifestCannotMakeCorruptBooksCountAsProtection() = runBlocking<Unit> {
        val directory = File(root, "bad-survivor")
        val source = vault(directory)
        val expected = seedVault(source)
        val original = File(directory, source.service.backup(allScopes, baseTime).archiveName)
        val intact = PublicationIntegrity.capture(original)
        // Recompute every ZIP check value, but change the EPUB content.
        val bad = File(directory, "bad.jerbackup.zip")
        java.util.zip.ZipFile(original).use { zip ->
            ZipOutputStream(bad.outputStream()).use { output ->
                for (entry in zip.entries().asSequence()) {
                    val data = zip.getInputStream(entry).use { it.readBytes() }
                    output.putNextEntry(ZipEntry(entry.name))
                    output.write(when (entry.name) {
                        "manifest.json" -> JSONObject(String(data, Charsets.UTF_8))
                            .put("createdAt", baseTime + 1000).toString().toByteArray()
                        "library/publications/moon.epub" -> ByteArray(data.size)
                        else -> data
                    })
                    output.closeEntry()
                }
            }
        }
        assertEquals(2, source.service.listBackups().size)
        val result = source.service.backup(setOf(LibraryBackupScope.SETTINGS), baseTime + 2000)
        assertEquals(0, result.removedCount)
        assertEquals(1, result.protectedCount)
        assertTrue(PublicationIntegrity.isUnchanged(intact))
        assertEquals(3, source.service.listBackups().size)
        checkRestored("bad-survivor", original, expected)
        logVault("BAD-SURVIVOR manifest=readable zip=valid epub=changed removed=0")
    }

    private suspend fun retainedHistory(
        name: String, source: Side, redundant: Boolean, scopes: Set<LibraryBackupScope> = setOf(LibraryBackupScope.LEARNING),
        replace: suspend () -> Side
    ): Pair<File, File> {
        val directory = File(root, name)
        val old = File(directory, source.service.backup(scopes, baseTime).archiveName)
        val original = PublicationIntegrity.capture(old)
        val next = replace()
        val middle = next.service.backup(scopes, baseTime + 1000)
        assertEquals(0, middle.removedCount)
        assertTrue(PublicationIntegrity.isUnchanged(original))
        val result = next.service.backup(scopes, baseTime + 2000, automatic = true)
        val remaining = next.service.listBackups()
        val newest = File(directory, result.archiveName)
        assertEquals(name, if (redundant) 2 else 3, remaining.size)
        assertEquals(name, if (redundant) 1 else 0, result.removedCount)
        assertEquals(name, if (redundant) 0 else 1, result.protectedCount)
        assertTrue(File(directory, middle.archiveName).isFile && newest.isFile)
        assertEquals(!redundant, old.exists())
        if (old.exists()) assertTrue(PublicationIntegrity.isUnchanged(original))
        logVault("SAFE-COPY $name kept=${remaining.size} removed=${result.removedCount} protected=${result.protectedCount} old=${if (old.exists()) "unchanged" else "removed"} sha=${original.sha256}")
        return old to newest
    }

    private fun reinstalled(name: String) = side("reinstalled-$name", folder = object : BackupDirectoryStore(context) {
        override fun directory(): DocumentFile = DocumentFile.fromFile(File(root, name))
    })

    private suspend fun snapshot(source: Side, scopes: Set<LibraryBackupScope>): File {
        val archive = File.createTempFile("roundtrip-", ".jerbackup.zip", root)
        archive.outputStream().use { source.service.writeArchiveTo(it, scopes, baseTime) }
        return archive
    }

    private fun publication(format: String): File {
        val file = publicationStore.resolvePublication("reading.$format")
        file.parentFile!!.mkdirs()
        if (format == "epub") {
            InstrumentationRegistry.getInstrumentation().context.assets.open("calibre-visual.epub")
                .use { input -> file.outputStream().use { input.copyTo(it) } }
        } else {
            val doc = PdfDocument()
            try {
                for (i in 1..2) {
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(240, 320, i).create())
                    page.canvas.drawColor(android.graphics.Color.BLUE)
                    doc.finishPage(page)
                }
                file.outputStream().use { doc.writeTo(it) }
            } finally { doc.close() }
        }
        return file
    }

    @Test fun restoringNotesAndDailyTotalsAcrossEpubAndPdf() = runBlocking<Unit> {
        val source = side("two-formats")
        val mon = "2026-12-07"
        val tue = "2026-12-08"
        val dates = listOf(mapOf(mon to 3600.0), mapOf(mon to 600.0, tue to 2400.0),
            mapOf(tue to 2400.0), mapOf(mon to 3600.0))
        val labels = listOf("", "旧笔记", "补写的正文", "同刻另一段")
        val formats = listOf("epub", "pdf")
        val reader = source.database.readerRecordDao()
        for (format in formats) {
            val file = publication(format)
            val locator = """{"href":"$format","locations":{"position":2}}"""
            val book = BookEntity(id = format, title = format, author = null, language = "ja",
                publicationFileName = file.name, coverFileName = null, fingerprint = PublicationIntegrity.capture(file).sha256,
                fileSize = file.length(), publicationLastModified = file.lastModified(), importedAtEpochMillis = 1,
                lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null, sourceFormat = format)
            source.database.bookDao().insert(book)
            val key = com.jerreader.android.reader.annotationKey(book.id, locator, "月")
            reader.upsertAnnotation(ReadingAnnotationEntity("mark-$format", key, format, format, locator, "月", "",
                "yellow", "章", 0.42, baseTime, baseTime))
        }
        val files = dates.indices.map { i ->
            for (format in formats) {
                val daily = ReadingActivity(dates[i].mapValues { ReadingDay(it.value) })
                val total = if (i == 3) 12000.0 else dates[i].values.sum()
                source.database.bookDao().restoreReading(format, daily.encode(), total, null, 0.0, null, null)
                reader.updateAnnotation("mark-$format", labels[i], "yellow", baseTime + minOf(i, 2) * 1000L)
            }
            snapshot(source, setOf(LibraryBackupScope.LIBRARY, LibraryBackupScope.READING))
        }
        val pairs = listOf(listOf(0, 2), listOf(2, 0), listOf(1, 2), listOf(2, 1), listOf(0, 1), listOf(1, 0),
            listOf(2, 2), listOf(2, 3), listOf(3, 2))
        for ((i, pair) in pairs.withIndex()) {
            val target = side("notes-$i", ImmutablePublicationStore(context, File(root, "books-$i")))
            val days = mutableMapOf<String, Double>()
            var total = 0.0
            for ((step, index) in (pair + pair).withIndex()) {
                target.service.restore(Uri.fromFile(files[index]))
                for ((day, seconds) in dates[index]) days[day] = maxOf(seconds, days[day] ?: 0.0)
                total = maxOf(total, days.values.sum(), if (index == 3) 12000.0 else 0.0)
                val expected = when {
                    step == 0 -> labels[index]
                    3 in pair -> pair.joinToString("\n\n") { labels[it] }
                    else -> labels[pair.max()]
                }
                val books = target.database.bookDao().allBooks()
                val notes = target.database.readerRecordDao().allAnnotations()
                assertEquals(2, books.size)
                assertEquals(2, notes.size)
                for (book in books) {
                    val mark = notes.single { it.bookId == book.id }
                    assertEquals("mark-" + book.title, mark.id)
                    assertEquals(expected, mark.noteText)
                    assertEquals(total, book.totalReadingSeconds, 0.0)
                    assertEquals(days, ReadingActivity.decode(book.activityJson).days.mapValues { it.value.seconds })
                    val growth = com.jerreader.android.learning.ReadingGrowthSnapshot.create(listOf(book.activityJson),
                        emptyList(), java.time.LocalDate.parse(mon), book.id, java.time.ZoneOffset.UTC)
                    assertEquals(days.values.sum(), growth.seconds, 0.0)
                    logVault("MERGE-READ pair=$i step=$step type=${book.title} total=${book.totalReadingSeconds} " +
                        "growth=${growth.seconds} note=${mark.noteText.replace('\n', '|')}")
                }
            }
        }
    }

    @Test fun readingScopeRestoresReimportedEpubAndPdfAndKeepsNewerLocalProgress() = runBlocking<Unit> {
        val source = side("reading")
        val days = ReadingActivity(mapOf("2026-12-01" to ReadingDay(90.5, 2), "2026-12-02" to ReadingDay(100.0, 3)))
        val library = listOf("epub", "pdf").map { format ->
            val file = publication(format)
            val locator = """{"href":"$format","locations":{"position":2,"progression":0.42}}"""
            val book = BookEntity(id = format, title = format, author = null, language = "ja",
                publicationFileName = file.name, coverFileName = null, fingerprint = PublicationIntegrity.capture(file).sha256,
                fileSize = file.length(), publicationLastModified = file.lastModified(), importedAtEpochMillis = 1,
                lastOpenedAtEpochMillis = baseTime, locatorJson = locator, lastReadProgress = 0.42, sourceFormat = format,
                preferencesJson = """{"fontSize":1.25,"theme":"dark","format":"$format"}""",
                activityJson = days.encode(), totalReadingSeconds = 600.0)
            source.database.bookDao().insert(book)
            val dao = source.database.readerRecordDao()
            dao.insertBookmarksIgnoringExisting(listOf(ReadingBookmarkEntity("b-$format", "$format|page",
                format, format, locator, "章", "月", 0.42, baseTime)))
            dao.insertAnnotationsIgnoringExisting(listOf(ReadingAnnotationEntity("n-$format", "$format|page",
                format, format, locator, "月", "笔记-$format", "yellow", "章", 0.42, baseTime, baseTime)))
            book
        }
        val only = snapshot(source, setOf(LibraryBackupScope.READING))
        val full = snapshot(source, setOf(LibraryBackupScope.LIBRARY, LibraryBackupScope.READING))
        fun legacy(file: File) = java.util.zip.ZipFile(file).use { zip ->
            if (file == only) assertTrue(zip.entries().asSequence().none { it.name.startsWith("library/") })
            writeEntries(zip.entries().asSequence().map { entry ->
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                if (entry.name != "reading/records.json") entry.name to bytes else {
                    val json = JSONObject(String(bytes, Charsets.UTF_8))
                    val rows = json.getJSONArray("activity")
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONObject(i)
                        listOf("locatorJson", "lastReadProgress", "preferencesJson", "lastOpenedAtEpochMillis",
                            "totalReadingSeconds").forEach { assertTrue(row.has(it)); row.remove(it) }
                    }
                    entry.name to json.toString().toByteArray()
                }
            }.toList())
        }
        val cases = mapOf("reading" to only, "existing" to full, "local" to only, "legacy" to legacy(only),
            "legacy-full" to legacy(full))
        for ((tag, archive) in cases) {
            val store = ImmutablePublicationStore(context, File(root, "books-$tag"))
            val target = side("to-$tag", store)
            val db = target.database
            val fresh = tag == "reading"
            val local = tag == "local" || tag == "legacy"
            val current = ReadingActivity(mapOf("2026-12-02" to ReadingDay(15.0, 8), "2026-12-03" to ReadingDay(20.0, 1)))
            val originals = library.map { book ->
                val file = store.resolvePublication("local-" + book.publicationFileName)
                file.parentFile!!.mkdirs()
                publicationStore.resolvePublication(book.publicationFileName).copyTo(file)
                val before = PublicationIntegrity.capture(file)
                assertEquals(book.fingerprint, before.sha256)
                db.bookDao().insert(book.copy(id = "local-" + book.id, publicationFileName = file.name,
                    publicationLastModified = file.lastModified(), lastOpenedAtEpochMillis = if (fresh) null else baseTime + if (local) 5000 else -5000,
                    locatorJson = if (fresh) null else """{"href":"local"}""", preferencesJson = if (fresh) null else """{"fontSize":2}""",
                    lastReadProgress = if (fresh) 0.0 else 0.85, totalReadingSeconds = if (fresh) 0.0 else if (local) 700.0 else 80.0,
                    activityJson = if (fresh) null else current.encode()))
                before
            }
            for (pass in 1..2) {
                target.service.restore(Uri.fromFile(archive))
                assertEquals(2, db.bookDao().allBooks().size)
                val marks = db.readerRecordDao().allBookmarks()
                val notes = db.readerRecordDao().allAnnotations()
                assertEquals(2, marks.size)
                assertEquals(2, notes.size)
                for ((index, book) in library.withIndex()) {
                    val row = db.bookDao().findByFingerprint(book.fingerprint)!!
                    assertEquals("local-" + book.id, row.id)
                    assertEquals(if (local) """{"href":"local"}""" else book.locatorJson, row.locatorJson)
                    assertEquals(if (local) 0.85 else 0.42, row.lastReadProgress, 0.0)
                    assertEquals(if (local) baseTime + 5000 else baseTime, row.lastOpenedAtEpochMillis)
                    assertEquals(if (local) """{"fontSize":2}""" else book.preferencesJson, row.preferencesJson)
                    assertEquals(if (local) 700.0 else 600.0, row.totalReadingSeconds, 0.0)
                    val actual = ReadingActivity.decode(row.activityJson)
                    val expected = if (fresh) days else ReadingActivity(days.days + current.days +
                        ("2026-12-02" to ReadingDay(100.0, 8)))
                    assertEquals(expected, actual)
                    assertEquals(book.locatorJson, marks.single { it.bookId == row.id }.locatorJson)
                    assertEquals("笔记-${book.id}", notes.single { it.bookId == row.id }.noteText)
                    assertTrue(PublicationIntegrity.isUnchanged(originals[index]))
                    logVault("JOIN-READ $tag ${book.id} pass=$pass progress=${row.lastReadProgress} total=${row.totalReadingSeconds} days=${actual.days.size} marks=1 notes=1 unchanged=true")
                }
            }
        }
    }

    @Test fun pruningProtectsBookLookupCountWithTheSameEncounter() = runBlocking<Unit> {
        val independent = side("independent")
        val other = independent.repository.recordLookup(word("月", null), favorite = true)
        independent.database.learningDao().upsertWord(other.copy(lookupCount = 10,
            createdAtEpochMillis = baseTime + 100_000, lastLookedUpAtEpochMillis = baseTime + 109_000))
        val independentArchive = snapshot(independent, setOf(LibraryBackupScope.LEARNING))
        val book = BookEntity(id = "one", title = "月", author = null, language = "ja", publicationFileName = "moon.epub",
            coverFileName = null, fingerprint = "moon-file", fileSize = 0, publicationLastModified = 1,
            importedAtEpochMillis = 1, lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null)
        for (same in listOf(false, true)) {
            val tag = if (same) "linked-same" else "linked-less"
            val source = vault(File(root, tag))
            source.database.bookDao().insert(book)
            val word = source.repository.recordLookup(word("月", null), book.id, book.title, favorite = true)
            val dao = source.database.learningDao()
            dao.upsertWord(word.copy(lookupCount = 1, createdAtEpochMillis = baseTime, lastLookedUpAtEpochMillis = baseTime))
            source.repository.recordEncounter(word.lookupKey, EncounterInput(book.id, book.title, "月だ。", null))
            val place = dao.allEncounters().single()
            val twoCopies = policyStore.policy.value
            source.service.restore(Uri.fromFile(independentArchive))
            // Import adopts the independent archive's own retention policy. Set the two-copy
            // limit after import so the third archive really exercises pruning.
            val inherited = policyStore.policy.value.maximumBackupCount
            assertEquals(originalPolicy.maximumBackupCount, inherited)
            policyStore.update { twoCopies }
            assertEquals(2, policyStore.policy.value.maximumBackupCount)
            logVault("JOIN-POLICY $tag inherited=$inherited limit=${policyStore.policy.value.maximumBackupCount}")
            val linked = dao.allWords().single()
            assertEquals(11, linked.lookupCount)
            assertEquals(book.id, linked.sourceBookId)
            val pair = retainedHistory(tag, source, same) {
                // Nothing else, including the interval and the encounter, changes.
                if (!same) dao.upsertWord(linked.copy(lookupCount = 1))
                source
            }
            val target = side("to-$tag")
            target.database.bookDao().insert(book.copy(id = "new"))
            val saved = target.database.learningDao()
            for ((step, file) in listOf(pair.second, if (same) pair.second else pair.first, pair.second).withIndex()) {
                target.service.restore(Uri.fromFile(file))
                val result = saved.allWords().single()
                assertEquals("new", result.sourceBookId)
                assertEquals(if (!same && step == 0) 1 else 11, result.lookupCount)
                assertTrue(result.isInHistory)
                val kept = saved.allEncounters().single()
                assertEquals(place.id, kept.id)
                assertEquals("new", kept.bookId)
                assertEquals(1, kept.seenCount)
                logVault("JOIN-BOOK $tag step=$step count=${result.lookupCount} places=1")
            }
        }
    }

    @Test fun independentLookupThenFullSnapshotsAndComicSightings() = runBlocking<Unit> {
        val scopes = setOf(LibraryBackupScope.LEARNING)
        val a = side("first")
        val b = side("second")
        val first = a.repository.recordLookup(word("月", null), favorite = true)
        a.database.learningDao().upsertWord(first.copy(lookupCount = 1, createdAtEpochMillis = baseTime,
            lastLookedUpAtEpochMillis = baseTime))
        val files = mutableMapOf(0 to snapshot(a, scopes))
        val start = baseTime + 100_000L
        val next = b.repository.recordLookup(word("月", null), "comic", "漫画", favorite = true)
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLUE)
        val stream = java.io.ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream))
        bitmap.recycle()
        val jpeg = stream.toByteArray()
        val image = b.media.write(jpeg)
        val input = EncounterInput("comic", "漫画", "月だ。", "是月亮。", sourceKind = SOURCE_COMIC, pageIndex = 3, cropFileName = image)
        val dao = b.database.learningDao()
        var placeId = ""
        for (n in 1..12) {
            val place = b.repository.recordEncounter(next.lookupKey, input)
            if (n == 1) placeId = place.id
            if (n !in listOf(1, 10, 12)) continue
            assertEquals(n, place.seenCount)
            val last = start + (n - 1) * 1000L
            dao.upsertEncounter(place.copy(firstSeenAtEpochMillis = start, lastSeenAtEpochMillis = last))
            dao.upsertWord(next.copy(lookupCount = n, createdAtEpochMillis = start, lastLookedUpAtEpochMillis = last))
            files[n] = snapshot(b, scopes)
        }
        val orders = listOf(listOf(0, 1, 10, 12), listOf(12, 10, 1, 0), listOf(1, 0, 10, 12))
        for ((i, order) in orders.withIndex()) {
            var target = side("sequence-$i")
            var highest = 0
            var hasA = false
            var review: WordReviewState? = null
            for ((step, n) in (order + order).withIndex()) {
                target.service.restore(Uri.fromFile(files.getValue(n)))
                if (step == 0) {
                    review = checkNotNull(target.repository.gradeWord(first.lookupKey, ReviewGrade.KNOWN, baseTime + 500_000L))
                }
                if ((step == 1 && i != 1) || step == 3) {
                    val again = snapshot(target, scopes)
                    target = side("again-$i-$step")
                    repeat(2) { target.service.restore(Uri.fromFile(again)) }
                }
                highest = maxOf(highest, n)
                hasA = hasA || n == 0
                val saved = target.database.learningDao()
                val word = saved.allWords().single()
                assertEquals(highest + (if (hasA) 1 else 0), word.lookupCount)
                assertEquals(review, WordReviewCodec.decode(word.reviewJson))
                val places = saved.allEncounters()
                assertEquals(if (highest == 0) 0 else 1, places.size)
                if (highest > 0) {
                    val place = places.single()
                    assertEquals(placeId, place.id)
                    assertEquals(highest, place.seenCount)
                    assertEquals(start, place.firstSeenAtEpochMillis)
                    assertEquals(start + (highest - 1) * 1000L, place.lastSeenAtEpochMillis)
                    assertArrayEquals(jpeg, target.media.read(place.cropFileName))
                }
                val place = places.firstOrNull()
                logVault("MERGE-WORD order=$i step=$step input=$n total=${word.lookupCount} place=${place?.seenCount ?: 0} " +
                    "last=${place?.lastSeenAtEpochMillis ?: 0} answers=${review?.answers?.size} id=${place?.id ?: "-"}")
            }
        }
    }

    // Only the dedicated two-process test uses these stores. Room closes before
    // the process marker is consumed by the second instrumentation invocation.
    @Test fun learningThenLibraryReattachesEncounterAcrossBookIds() = runBlocking<Unit> {
        val source = side("book-source")
        val file = publication("epub")
        val book = BookEntity(id = "book-source", title = "月", author = null, language = "ja",
            publicationFileName = file.name, coverFileName = null, fingerprint = PublicationIntegrity.capture(file).sha256,
            fileSize = file.length(), publicationLastModified = file.lastModified(), importedAtEpochMillis = 1,
            lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null, sourceFormat = "epub")
        source.database.bookDao().insert(book)
        val word = source.repository.recordLookup(word("月", null), book.id, book.title, favorite = true)
        val input = EncounterInput(book.id, book.title, "月だ。", sourceKind = SOURCE_COMIC, pageIndex = 3)
        val original = source.repository.recordEncounter(word.lookupKey, input)
        val old = snapshot(source, setOf(LibraryBackupScope.LEARNING))
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 91, bytes))
        bitmap.recycle()
        val jpeg = bytes.toByteArray()
        val filled = input.copy(translation = "是月亮。", locatorJson = """{"href":"chapter.xhtml","type":"application/xhtml+xml"}""",
            regionJson = """{"x":0.1,"y":0.2,"width":0.3,"height":0.4}""", cropFileName = source.media.write(jpeg))
        val later = source.repository.recordEncounter(word.lookupKey, filled)
        assertEquals(filled.cropFileName, later.cropFileName)
        val full = snapshot(source, setOf(LibraryBackupScope.LIBRARY, LibraryBackupScope.READING, LibraryBackupScope.LEARNING))
        for (mode in listOf("direct", "reimport")) {
            val store = ImmutablePublicationStore(context, File(root, "books-$mode"))
            val target = side(mode, store)
            val dao = target.database.learningDao()
            target.service.restore(Uri.fromFile(old))
            assertTrue(target.database.bookDao().allBooks().isEmpty())
            assertEquals(1, dao.allEncounters().single().seenCount)
            assertNull(dao.allEncounters().single().locatorJson)
            val expected = if (mode == "direct") book.id else "reimported"
            if (mode == "reimport") {
                val copy = store.resolvePublication(file.name).apply { parentFile!!.mkdirs() }
                file.copyTo(copy)
                check(copy.setReadOnly())
                target.database.bookDao().insert(book.copy(id = expected, publicationLastModified = copy.lastModified()))
            }
            for (pass in 1..2) {
                target.service.restore(Uri.fromFile(full))
                assertEquals(expected, target.database.bookDao().allBooks().single().id)
                val saved = dao.allEncounters().single()
                assertEquals(original.id, saved.id)
                assertEquals(expected, saved.bookId)
                assertEquals(WordEncounterRules.key(word.lookupKey, expected, 3, input.sentence), saved.encounterKey)
                assertEquals(2, saved.seenCount)
                assertEquals(filled.translation, saved.translation)
                assertEquals(filled.locatorJson, saved.locatorJson)
                assertEquals(filled.regionJson, saved.regionJson)
                assertArrayEquals(jpeg, target.media.read(saved.cropFileName))
                logVault("BOOK-12 mode=$mode pass=$pass original=" + book.id + " actual=$expected seen=2 fields=ok jpeg=" + jpeg.size)
            }
        }
    }

    @Test fun threeIndependentPeriodsInEveryOrder() = runBlocking<Unit> {
        val scopes = setOf(LibraryBackupScope.LEARNING)
        val files = mutableMapOf<String, File>()
        for ((label, hour) in listOf("A" to 9, "B" to 12, "C" to 15)) {
            val source = side(label)
            val dao = source.database.learningDao()
            val start = 1_780_012_800_000L + hour * 3600_000L
            val lookup = source.repository.recordLookup(word("月", null), favorite = true)
            val place = source.repository.recordEncounter(lookup.lookupKey, EncounterInput(null, null, "月だ。"))
            for (n in if (label == "B") listOf(1, 10) else listOf(1)) {
                val end = start + (n - 1) * 1000L
                dao.upsertWord(lookup.copy(lookupCount = n, createdAtEpochMillis = start, lastLookedUpAtEpochMillis = end))
                dao.upsertEncounter(place.copy(seenCount = n, firstSeenAtEpochMillis = start, lastSeenAtEpochMillis = end))
                files[if (n == 1) label else "B10"] = snapshot(source, scopes)
            }
        }
        for (plan in listOf("ABC", "ACB", "BAC", "BCA", "CAB", "CBA")) {
            var db = side(plan)
            suspend fun verify(stage: String, count: Int) {
                val dao = db.database.learningDao()
                val lookup = dao.allWords().single()
                val place = dao.allEncounters().single()
                assertEquals(count, lookup.lookupCount)
                assertEquals(count, place.seenCount)
                val links = db.database.sessionDao()
                val periods = checkNotNull(links.value("restore/lookup/" + lookup.lookupKey))
                assertEquals(3, JSONArray(periods).length())
                assertEquals(periods, links.value("restore/seen/" + place.id))
                logVault("GAP-12 plan=$plan stage=$stage lookup=" + lookup.lookupCount + " seen=" + place.seenCount + " ranges=3")
            }
            for (pass in 1..2) {
                for ((i, label) in plan.withIndex()) {
                    db.service.restore(Uri.fromFile(files.getValue(label.toString())))
                    if (pass == 1 && i == 1 && plan.last() == 'B') {
                        val gap = snapshot(db, scopes)
                        db = side("$plan-gap")
                        db.service.restore(Uri.fromFile(gap))
                    }
                }
                verify("pass$pass", 3)
            }
            db.service.restore(Uri.fromFile(files.getValue("B10")))
            verify("grown", 12)
            val out = snapshot(db, scopes)
            db = side("$plan-fresh")
            db.service.restore(Uri.fromFile(out))
            verify("alone", 12)
            for (label in plan.map { it.toString() } + "B10") db.service.restore(Uri.fromFile(files.getValue(label)))
            verify("replay", 12)
        }
    }

    internal fun mergedSourcesIntoExistingHistoriesAndLaterFields(persistent: File) = runBlocking<Unit> {
        val scopes = setOf(LibraryBackupScope.LEARNING)
        val files = mutableMapOf<String, File>()
        val picture = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream()
        check(picture.compress(Bitmap.CompressFormat.JPEG, 91, bytes))
        picture.recycle()
        val jpeg = bytes.toByteArray()
        val locator = """{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.42}}"""
        val region = """{"x":0.1,"y":0.2,"width":0.3,"height":0.4}"""
        var review: WordReviewState? = null
        for (name in listOf("A", "B")) {
            val from = side("source-$name")
            val start = baseTime + if (name == "A") 0L else 100_000L
            val dao = from.database.learningDao()
            val lookup = from.repository.recordLookup(word("月", null), "comic", "漫画", favorite = true)
            if (name == "B") review = checkNotNull(from.repository.gradeWord(lookup.lookupKey, ReviewGrade.KNOWN, baseTime + 500_000L))
            var input = EncounterInput("comic", "漫画", "月だ。", sourceKind = SOURCE_COMIC, pageIndex = 3,
                cropFileName = from.media.write(jpeg))
            for (n in 1..10) {
                val place = from.repository.recordEncounter(lookup.lookupKey, input)
                assertEquals(n, place.seenCount)
                if (n !in listOf(1, 2, 10)) continue
                val stamp = start + (n - 1) * 1000L
                dao.upsertWord(dao.allWords().single().copy(lookupCount = n, createdAtEpochMillis = start,
                    lastLookedUpAtEpochMillis = stamp))
                dao.upsertEncounter(place.copy(firstSeenAtEpochMillis = start, lastSeenAtEpochMillis = stamp))
                if (n == 1) {
                    files[name + "1"] = snapshot(from, scopes)
                    input = input.copy(locatorJson = locator, translation = "是月亮。", surface = "月", regionJson = region)
                } else if (n == 2 && name == "B") {
                    // Use real second-lookup fields while holding the count fixed for this control.
                    dao.upsertEncounter(dao.allEncounters().single().copy(seenCount = 1, lastSeenAtEpochMillis = start))
                    dao.upsertWord(dao.allWords().single().copy(lookupCount = 1, lastLookedUpAtEpochMillis = start))
                    files["equal"] = snapshot(from, scopes)
                    dao.upsertEncounter(place.copy(firstSeenAtEpochMillis = start, lastSeenAtEpochMillis = stamp))
                }
            }
            files[name + "10"] = snapshot(from, scopes)
        }
        val join = side("join")
        for (label in listOf("A1", "B10")) join.service.restore(Uri.fromFile(files.getValue(label)))
        files["joined"] = snapshot(join, scopes)
        val plans = listOf(listOf("joined"), listOf("A1","joined"), listOf("B1","joined"), listOf("B10","joined"),
            listOf("A1","B1","A10"), listOf("A10","B1","A1"), listOf("B1","equal"), listOf("B1","B10"))
        for ((i, plan) in plans.withIndex()) {
            val disk = File(if (i < 4) persistent else root, "db-$i.sqlite")
            var target = side("read-$i", disk = disk)
            val expected = when (i) { 6 -> 1; 7 -> 10; else -> 11 }
            var id: String? = null
            for (stage in listOf("restore", "repeat", "reopen", "export", "replay")) {
                if (stage == "reopen") {
                    target.database.close()
                    target = side("read-$i", disk = disk)
                }
                if (stage == "export") {
                    val again = snapshot(target, scopes)
                    target.database.close()
                    target = side("fresh-$i")
                    target.service.restore(Uri.fromFile(again))
                }
                if (stage != "reopen" && stage != "export") for (label in plan) target.service.restore(Uri.fromFile(files.getValue(label)))
                val saved = target.database.learningDao()
                val word = saved.allWords().single()
                val place = saved.allEncounters().single()
                if (id == null) id = place.id
                assertEquals(id, place.id)
                assertEquals(expected, word.lookupCount)
                assertEquals(expected, place.seenCount)
                assertEquals(baseTime + (if (i >= 6) 100_000L else 0L), place.firstSeenAtEpochMillis)
                assertEquals(baseTime + (if (i in 4..6) 100_000L else 109_000L), place.lastSeenAtEpochMillis)
                assertEquals("是月亮。", place.translation)
                assertEquals("月", place.surface)
                assertEquals(locator, place.locatorJson)
                assertEquals(region, place.regionJson)
                assertArrayEquals(jpeg, target.media.read(place.cropFileName))
                assertEquals(review, WordReviewCodec.decode(word.reviewJson))
                logVault("SOURCE-11 plan=$i stage=$stage lookup=" + word.lookupCount + " seen=" + place.seenCount +
                    " last=" + place.lastSeenAtEpochMillis + " id=" + place.id + " fields=ok")
            }
        }
    }

    @Test fun restoreLookupSnapshotsInBothOrdersAndRepeat() = runBlocking<Unit> {
        val source = side("snapshots")
        val word = source.repository.recordLookup(word("月", null), favorite = true)
        val files = listOf(1, 10, 12).associateWith { count ->
            source.database.learningDao().upsertWord(word.copy(lookupCount = count, createdAtEpochMillis = baseTime,
                lastLookedUpAtEpochMillis = baseTime + (count - 1) * 1000L))
            snapshot(source, setOf(LibraryBackupScope.LEARNING))
        }
        for (order in listOf(listOf(1, 10, 12), listOf(12, 10, 1))) {
            val tag = if (order.first() == 1) "forward" else "reverse"
            val target = side(tag)
            var expected = 0
            for ((step, count) in (order + order).withIndex()) {
                target.service.restore(Uri.fromFile(files.getValue(count)))
                expected = maxOf(expected, count)
                val saved = target.database.learningDao().allWords().single()
                assertEquals(word.lookupKey, saved.lookupKey)
                assertEquals(expected, saved.lookupCount)
                assertEquals(baseTime, saved.createdAtEpochMillis)
                assertEquals(baseTime + (expected - 1) * 1000L, saved.lastLookedUpAtEpochMillis)
                assertTrue(saved.isInHistory)
                logVault("JOIN-LOOKUP $tag step=$step input=$count count=${saved.lookupCount} last=${(saved.lastLookedUpAtEpochMillis - baseTime) / 1000}")
            }
        }
        // A different start inside the local interval cannot be summed or treated as the same history.
        val ambiguous = side("ambiguous")
        ambiguous.database.learningDao().upsertWord(word.copy(lookupCount = 4, createdAtEpochMillis = baseTime - 1000,
            lastLookedUpAtEpochMillis = baseTime + 3000))
        ambiguous.service.restore(Uri.fromFile(files.getValue(12)))
        assertEquals(4, ambiguous.database.learningDao().allWords().single().lookupCount)
        assertEquals(12, ambiguous.database.sessionDao().receipt("lookup:${word.lookupKey}:$baseTime")?.pending)
        logVault("JOIN-OVERLAP count=4 pending=12")
    }

    @Test fun pruningKeepsDailyActivityAndTotal() = runBlocking<Unit> {
        val file = publicationStore.resolvePublication("daily.epub")
        file.parentFile!!.mkdirs()
        InstrumentationRegistry.getInstrumentation().context.assets.open("calibre-visual.epub")
            .use { input -> file.outputStream().use { input.copyTo(it) } }
        val hash = PublicationIntegrity.capture(file).sha256
        fun days(name: String) = ReadingActivity(mapOf(
            (if (name == "day-moved") "2026-12-03" else "2026-12-01") to
                ReadingDay(if (name == "day-time") 120.0 else 120.5, if (name == "day-queries") 3 else 4),
            "2026-12-02" to if (name == "day-grown") ReadingDay(90.0, 5) else ReadingDay(60.0, 1)
        ))
        fun total(name: String) = when (name) { "day-total" -> 500.0; "day-grown" -> 630.0; else -> 600.0 }
        suspend fun seed(target: Side, name: String): Side {
            target.database.bookDao().insert(BookEntity(id = "book-$name", title = "日历", author = null, language = "ja",
                publicationFileName = file.name, coverFileName = null, fingerprint = hash, fileSize = file.length(),
                publicationLastModified = file.lastModified(), importedAtEpochMillis = 1L, lastOpenedAtEpochMillis = null,
                locatorJson = null, preferencesJson = null, activityJson = days(name).encode(), totalReadingSeconds = total(name)))
            return target
        }
        for (name in listOf("day-moved", "day-time", "day-queries", "day-total", "day-same", "day-grown")) {
            val redundant = name in setOf("day-same", "day-grown")
            val source = seed(vault(File(root, name)), "old")
            val pair = retainedHistory(name, source, redundant, setOf(LibraryBackupScope.LIBRARY, LibraryBackupScope.READING)) {
                seed(reinstalled(name), name)
            }
            for (old in if (redundant) listOf(false) else listOf(true, false)) {
                val tag = name + if (old) "-old" else "-new"
                val store = ImmutablePublicationStore(context, File(root, "restore-$tag"))
                val target = side(tag, store)
                assertTrue(target.database.bookDao().allBooks().isEmpty())
                target.service.restore(Uri.fromFile(if (old) pair.first else pair.second))
                val book = target.database.bookDao().allBooks().single()
                assertEquals(hash, PublicationIntegrity.capture(store.resolvePublication(book.publicationFileName)).sha256)
                val actual = ReadingActivity.decode(book.activityJson)
                assertEquals(days(if (old) "old" else name), actual)
                assertEquals(total(if (old) "old" else name), book.totalReadingSeconds, 0.0)
                for ((day, row) in actual.days.toSortedMap()) {
                    logVault("SAFE-DAY $tag $day seconds=${row.seconds} queries=${row.queries} total=${book.totalReadingSeconds}")
                }
            }
        }
    }

    @Test fun pruningKeepsStandaloneLookupHistory() = runBlocking<Unit> {
        suspend fun seed(side: Side, name: String): WordLookupEntity {
            val term = word("月", null)
            val separate = name == "lookup-fresh" || name == "lookup-separate"
            val start = baseTime + if (separate) 100_000L else 0L
            val count = when (name) { "lookup-less", "lookup-fresh" -> 1; "lookup-grown" -> 12; else -> 10 }
            val elapsed = when (name) {
                "lookup-earlier" -> 8_000L
                "lookup-grown" -> 11_000L
                "lookup-fresh" -> 0L
                else -> 9_000L
            }
            val row = side.repository.recordLookup(term, favorite = true).copy(
                lookupCount = count, createdAtEpochMillis = start, lastLookedUpAtEpochMillis = start + elapsed,
                isInHistory = name != "lookup-hidden")
            side.database.learningDao().upsertWord(row)
            return row
        }
        for (name in listOf("lookup-fresh", "lookup-less", "lookup-separate", "lookup-hidden", "lookup-earlier", "lookup-same", "lookup-grown")) {
            val redundant = name in setOf("lookup-same", "lookup-grown")
            val source = vault(File(root, name))
            val next = reinstalled(name)
            val first = seed(source, "old")
            val second = seed(next, name)
            val pair = retainedHistory(name, source, redundant) { next }
            for (old in if (redundant) listOf(false) else listOf(true, false)) {
                val tag = name + if (old) "-old" else "-new"
                val target = side(tag)
                val dao = target.database.learningDao()
                assertTrue(dao.allWords().isEmpty())
                val expected = if (old) first else second
                for (pass in 1..2) {
                    target.service.restore(Uri.fromFile(if (old) pair.first else pair.second))
                    val saved = dao.allWords().single()
                    assertEquals(expected.lookupKey, saved.lookupKey)
                    assertTrue(saved.isFavorite)
                    assertNull(saved.sourceBookId)
                    assertNull(saved.reviewJson)
                    assertTrue(dao.allEncounters().isEmpty())
                    assertEquals(expected.lookupCount, saved.lookupCount)
                    assertEquals(expected.isInHistory, saved.isInHistory)
                    assertEquals(expected.createdAtEpochMillis, saved.createdAtEpochMillis)
                    assertEquals(expected.lastLookedUpAtEpochMillis, saved.lastLookedUpAtEpochMillis)
                    logVault("SAFE-WORD $tag pass=$pass count=${saved.lookupCount} visible=${saved.isInHistory} start=${saved.createdAtEpochMillis / 1000} last=${saved.lastLookedUpAtEpochMillis / 1000}")
                }
                if (name == "lookup-fresh" || name == "lookup-separate") {
                    for (pass in 1..2) {
                        target.service.restore(Uri.fromFile(if (old) pair.second else pair.first))
                        val merged = dao.allWords().single()
                        assertEquals(first.lookupCount + second.lookupCount, merged.lookupCount)
                        assertEquals(first.createdAtEpochMillis, merged.createdAtEpochMillis)
                        assertEquals(second.lastLookedUpAtEpochMillis, merged.lastLookedUpAtEpochMillis)
                        assertTrue(merged.isInHistory)
                        logVault("SAFE-MERGE $tag pass=$pass count=${merged.lookupCount} visible=${merged.isInHistory}")
                    }
                }
            }
        }
    }

    @Test fun pruningBindsComicCropsToTheirRecords() = runBlocking<Unit> {
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLUE)
        val stream = java.io.ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream))
        bitmap.recycle()
        val jpeg = stream.toByteArray()
        val damaged = jpeg.copyOf().apply { this[0] = this[0].toInt().inv().toByte() }
        assertTrue(!damaged.contentEquals(jpeg))
        for (kind in listOf("place", "favorite")) {
            for (action in listOf("missing", "changed", "same")) {
                val name = "$kind-$action"
                val source = vault(File(root, name))
                val file = source.media.write(jpeg)
                if (kind == "place") {
                    val key = source.repository.recordLookup(word("猫", null), "comic", "漫画", favorite = true).lookupKey
                    source.repository.recordEncounter(key, EncounterInput("comic", "漫画", "猫だ。", "是猫。",
                        sourceKind = SOURCE_COMIC, pageIndex = 3, cropFileName = file))
                    assertEquals(file, source.database.learningDao().allEncounters().single().cropFileName)
                } else {
                    val translation = TranslationResult("是猫。", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "mock")
                    source.repository.saveTranslationFavorite("猫だ。", translation, "comic", "漫画", """{"page":3}""",
                        sourceKind = SOURCE_COMIC, pageIndex = 3, cropFileName = file)
                    assertEquals(file, source.database.learningDao().allTranslationFavorites().single().cropFileName)
                }
                val pair = retainedHistory(name, source, action == "same") {
                    if (action == "missing") source.media.delete(file)
                    if (action == "changed") assertTrue(source.media.writeNamed(file, damaged))
                    source
                }
                for (old in if (action == "same") listOf(false) else listOf(true, false)) {
                    val tag = name + if (old) "-old" else "-new"
                    val target = side(tag)
                    val dao = target.database.learningDao()
                    assertTrue(!target.media.exists(file))
                    target.service.restore(Uri.fromFile(if (old) pair.first else pair.second))
                    val restored = if (kind == "place") {
                        val row = dao.allEncounters().single()
                        assertEquals("猫だ。", row.sentence)
                        assertEquals(3, row.pageIndex)
                        row.cropFileName
                    } else {
                        val row = dao.allTranslationFavorites().single()
                        assertEquals("是猫。", row.translatedText)
                        assertEquals(3, row.pageIndex)
                        row.cropFileName
                    }
                    val expected = if (old || action == "same") jpeg else if (action == "missing") null else damaged
                    assertEquals(if (expected == null) null else file, restored)
                    val bytes = target.media.read(file)
                    if (expected == null) assertNull(bytes) else assertArrayEquals(expected, bytes)
                    val hash = bytes?.let { digest(it) } ?: "none"
                    logVault("SAFE-CROP $tag bytes=${bytes?.size ?: 0} sha=$hash original=${digest(jpeg)}")
                    if (action == "same") continue
                    val review = if (kind == "place") {
                        target.repository.gradeWord(dao.allWords().single().lookupKey, ReviewGrade.KNOWN, baseTime)
                    } else {
                        target.repository.gradeFavorite(dao.allTranslationFavorites().single().favoriteKey, ReviewGrade.KNOWN, baseTime)
                    }
                    checkNotNull(review)
                    var repaired: String? = null
                    for (pass in 1..2) {
                        target.service.restore(Uri.fromFile(if (old) pair.second else pair.first))
                        val current = if (kind == "place") {
                            val place = dao.allEncounters().single()
                            assertEquals(1, place.seenCount)
                            assertEquals(review, WordReviewCodec.decode(dao.allWords().single().reviewJson))
                            place.cropFileName
                        } else {
                            val favorite = dao.allTranslationFavorites().single()
                            assertEquals(review, WordReviewCodec.decode(favorite.reviewJson))
                            favorite.cropFileName
                        }
                        val actual = checkNotNull(target.media.read(current))
                        assertArrayEquals(jpeg, actual)
                        if (repaired != null) assertEquals(repaired, current)
                        repaired = current
                        if (!old && action == "changed") {
                            assertTrue(current != file)
                            assertArrayEquals(damaged, target.media.read(file))
                        }
                        logVault("JOIN-CROP $tag pass=$pass sha=${digest(actual)} answers=${review.answers.size}")
                    }
                    if (action == "changed" && old) {
                        val red = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
                        red.eraseColor(android.graphics.Color.RED)
                        val buffer = java.io.ByteArrayOutputStream()
                        check(red.compress(Bitmap.CompressFormat.JPEG, 90, buffer))
                        red.recycle()
                        val local = buffer.toByteArray()
                        assertTrue(!jpeg.contentEquals(local))
                        check(target.media.writeNamed(file, local))
                        target.service.restore(Uri.fromFile(pair.first))
                        val kept = if (kind == "place") dao.allEncounters().single().cropFileName
                            else dao.allTranslationFavorites().single().cropFileName
                        assertEquals(file, kept)
                        assertArrayEquals(local, target.media.read(file))
                        logVault("JOIN-LOCAL $kind original=${digest(jpeg)} kept=${digest(local)}")
                    }
                }
            }
        }
    }

    @Test fun pruningMatchesEachBookAndRecordAcrossArchives() = runBlocking<Unit> {
        fun sample(name: String, color: Int): BookEntity {
            val file = publicationStore.resolvePublication(name)
            file.parentFile!!.mkdirs()
            val doc = PdfDocument()
            try {
                for (index in 1..2) {
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(240, 320, index).create())
                    page.canvas.drawColor(color)
                    doc.finishPage(page)
                }
                file.outputStream().use { doc.writeTo(it) }
            } finally {
                doc.close()
            }
            return BookEntity(id = "one", title = "同名", author = null, language = "ja",
                publicationFileName = file.name, coverFileName = null, fingerprint = PublicationIntegrity.capture(file).sha256,
                fileSize = file.length(), publicationLastModified = file.lastModified(), importedAtEpochMillis = 1,
                lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null, sourceFormat = "pdf")
        }
        val first = sample("a.pdf", android.graphics.Color.RED)
        val second = sample("b.pdf", android.graphics.Color.BLUE)
        assertTrue(first.fingerprint != second.fingerprint)
        suspend fun seed(source: Side, name: String, changed: Boolean) {
            val books = when {
                name == "other-owner" -> listOf(first, second.copy(id = "two"))
                changed && name == "other-book" -> listOf(second)
                else -> listOf(first)
            }
            source.database.bookDao().insertIgnoringExisting(books)
            val marks = changed && name == "other-marks"
            val page = if (marks) 2 else 1
            val locator = """{"href":"p","locations":{"position":$page}}"""
            val dao = source.database.readerRecordDao()
            dao.insertBookmarksIgnoringExisting(listOf(ReadingBookmarkEntity(
                "mark-$page", "one|$page", "one", "同名", locator, "章", "夜", 0.4, baseTime)))
            val owner = if (changed && name == "other-owner") "two" else "one"
            val note = if (marks || (changed && name == "edited-note")) "笔记乙" else "笔记甲"
            dao.insertAnnotationsIgnoringExisting(listOf(ReadingAnnotationEntity(
                "note-$page", "page", owner, "同名", locator, "夜", note, "yellow", "章", 0.4, baseTime, baseTime)))
            val term = if (changed && name == "other-word") "星" else "月"
            val key = source.repository.recordLookup(word(term, "夜。"), "one", "同名", favorite = true).lookupKey
            val grade = if (changed && name in setOf("other-word", "other-review")) ReviewGrade.UNKNOWN else ReviewGrade.KNOWN
            checkNotNull(source.repository.gradeWord(key, grade, baseTime, "one"))
        }
        suspend fun verify(tag: String, files: List<File>, source: Side) {
            val store = ImmutablePublicationStore(context, File(root, "restore-$tag"))
            val target = side("verify-$tag", store)
            assertTrue(target.database.bookDao().allBooks().isEmpty())
            for (file in files) target.service.restore(Uri.fromFile(file))
            val expected = source.database.bookDao().allBooks().associate { it.id to it.fingerprint }
            val recovered = target.database.bookDao().allBooks().associate {
                val hash = PublicationIntegrity.capture(store.resolvePublication(it.publicationFileName)).sha256
                assertEquals(it.fingerprint, hash)
                it.id to hash
            }
            assertEquals(expected, recovered)
            val old = source.database.readerRecordDao()
            val saved = target.database.readerRecordDao()
            assertEquals(old.allBookmarks().single(), saved.allBookmarks().single())
            assertEquals(old.allAnnotations().single(), saved.allAnnotations().single())
            val before = source.database.learningDao().allWords().single()
            val after = target.database.learningDao().allWords().single()
            assertEquals(before.lookupKey, after.lookupKey)
            assertEquals(before.sourceBookId, after.sourceBookId)
            assertEquals(before.surfaceForm, after.surfaceForm)
            val state = WordReviewCodec.decode(after.reviewJson)
            assertEquals(WordReviewCodec.decode(before.reviewJson), state)
            assertEquals("one", state.answers.single().bookId)
            logVault("COPY-QA restore=$tag books=${recovered.size} marks=1 notes=1 words=1 reviews=1 term=${after.surfaceForm} due=${state.dueAt / 1000}")
        }
        for (name in listOf("other-book", "other-marks", "edited-note", "other-word", "other-review", "other-owner", "split")) {
            val dir = File(root, name)
            val old = vault(dir)
            seed(old, name, false)
            val archive = File(dir, old.service.backup(allScopes, baseTime).archiveName)
            val before = PublicationIntegrity.capture(archive)
            val split = name == "split"
            val next = if (split) old else side("new-$name", folder = object : BackupDirectoryStore(context) {
                override fun directory(): DocumentFile = DocumentFile.fromFile(dir)
            }).also { seed(it, name, true) }
            val part = next.service.backup(if (split) setOf(LibraryBackupScope.LIBRARY) else allScopes, baseTime + 1000)
            assertEquals(0, part.removedCount)
            assertTrue(PublicationIntegrity.isUnchanged(before))
            val scope = if (split) setOf(LibraryBackupScope.READING, LibraryBackupScope.LEARNING) else allScopes
            val latest = next.service.backup(scope, baseTime + 2000, automatic = true)
            val remaining = next.service.listBackups()
            assertEquals(if (split) 2 else 3, remaining.size)
            assertEquals(if (split) 1 else 0, latest.removedCount)
            assertEquals(if (split) 0 else 1, latest.protectedCount)
            val last = File(dir, latest.archiveName)
            if (split) {
                assertTrue(!archive.exists())
                verify(name, listOf(File(dir, part.archiveName), last), old)
            } else {
                assertTrue(PublicationIntegrity.isUnchanged(before))
                verify("$name-old", listOf(archive), old)
                verify("$name-new", listOf(last), next)
            }
            logVault("COPY-QA case=$name limit=2 kept=${remaining.size} old=${if (split) "removed" else "unchanged"} sha=${before.sha256}")
        }
    }

    @Test fun scopeChangesPreserveLastRestorableRecords() = runBlocking<Unit> {
        val settings = setOf(LibraryBackupScope.SETTINGS)
        val library = setOf(LibraryBackupScope.LIBRARY)
        val records = setOf(LibraryBackupScope.READING, LibraryBackupScope.LEARNING)
        val cases = listOf("full-settings" to (allScopes to settings), "full-books" to (allScopes to library),
            "records-settings" to (records to settings))
        for ((name, pair) in cases) {
            val directory = File(root, name)
            val source = vault(directory)
            val expected = seedVault(source)
            val booksOnly = if (pair.first == records) File(root, "books.zip").also {
                source.service.writeArchiveTo(it.outputStream(), library)
            } else null
            val first = File(directory, source.service.backup(pair.first, baseTime).archiveName)
            val before = PublicationIntegrity.capture(first)
            for (i in 1..3) {
                val result = source.service.backup(pair.second, baseTime + i * 1000, automatic = i > 1)
                if (i >= 2) assertEquals(1, result.protectedCount)
                assertTrue(PublicationIntegrity.isUnchanged(before))
            }
            assertEquals(3, source.service.listBackups().size)
            logVault("SCOPE $name limit=2 kept=3 first=unchanged")
            checkRestored(name, first, expected, booksOnly)
        }
    }

    @Test fun cardNotesRemapAndKeepLocalEditsAndRemovalsAcrossThreeRestores() = runBlocking<Unit> {
        val source = side("notes").database
        val target = side("target").database
        val word = PersonalCardNote(true, "word", "词", "本", "旧")
        val sentence = PersonalCardNote(false, "old", "文", "本", "旧 #标签")
        for (note in listOf(word, sentence, word.copy(card = "demo|word"))) {
            source.sessionDao().save(com.jerreader.android.data.LearningLink(note.key, note.json().toString()))
        }
        val archive = LearningAIBackup.putInto(JSONObject(), source.learningAiDao(), source)
        assertEquals(2, archive.getJSONArray("cardNotes").length())
        suspend fun restore() {
            LearningAIBackup.restore(archive, target.learningAiDao(), mapOf("old" to "new"), database = target) { it }
        }
        restore()
        val links = target.sessionDao()
        assertEquals(null, links.value(sentence.key))
        val saved = links.cardNotes().single { it.key == "memo:sentence:new" }
        assertEquals(sentence.copy(card = "new"), PersonalCardNote.read(saved))
        val local = word.copy(text = "本机修改")
        links.save(com.jerreader.android.data.LearningLink(local.key, local.json().toString()))
        links.save(saved.copy(value = ""))
        restore()
        restore()
        assertEquals(listOf(local), links.cardNotes().mapNotNull { PersonalCardNote.read(it) })
        assertTrue(target.learningAiDao().allFsrsStates().isEmpty())
    }

    @Test fun detachedWordRestoresOnceWithoutRevivingHistory() = runBlocking<Unit> {
        val source = side("paused-word").database
        val target = side("resumed-word").database
        val from = LearningRecordRepository(source.learningDao(), database = source,
            fsrs = com.jerreader.android.learning.FsrsReviewService(source.learningAiDao()))
        val to = LearningRecordRepository(target.learningDao(), database = target)
        val explanation = word("食べる", "パンを食べる。")
        val key = from.recordLookup(explanation, "old", favorite = true).lookupKey
        val before = from.gradeWord(key, ReviewGrade.KNOWN, 1000, "old")!!
        from.removeFromHistory(key)
        from.setWordFavorite(key, false)
        assertEquals(null, from.lookupRecord(key))
        val archive = LearningAIBackup.putInto(JSONObject(), source.learningAiDao(), source)
        assertEquals(1, archive.getJSONArray("scheduleLinks").length())
        repeat(3) {
            LearningAIBackup.restore(archive, target.learningAiDao(), database = target) { if (it == "old") "new" else it }
        }
        assertEquals(null, to.lookupRecord(key))
        val row = to.recordLookup(explanation, "new")
        assertTrue(!row.isFavorite)
        to.setWordFavorite(key, true)
        val state = com.jerreader.android.learning.WordReviewCodec.decode(to.lookupRecord(key)?.reviewJson)
        assertEquals(before.answers.map { it.eventId }, state.answers.map { it.eventId })
        assertEquals("new", state.answers.single().bookId)
        assertEquals(before.dueAt, state.dueAt)
        assertEquals(1, target.learningAiDao().allFsrsStates().size)
        assertTrue(!LearningAIBackup.putInto(JSONObject(), target.learningAiDao(), target).has("scheduleLinks"))
    }

    @Test fun pauseSurvivesThreeRestoresIntoAnotherBookIdWithoutRevivingConsent() = runBlocking<Unit> {
        val source = side("paused").database
        val target = side("resumed").database
        val from = LearningRecordRepository(source.learningDao(), database = source,
            fsrs = com.jerreader.android.learning.FsrsReviewService(source.learningAiDao()))
        val to = LearningRecordRepository(target.learningDao(), database = target)
        val result = TranslationResult("对吗？", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "mock")
        val text = "そう？"
        val old = from.saveTranslationFavorite(text, result, "old", pageIndex = 4)
        val before = from.gradeFavorite(old, ReviewGrade.KNOWN, 1000)!!
        assertEquals(1, from.introducedToday(1000).sentences)
        from.deleteTranslationFavorite(old)
        assertEquals(1, from.introducedToday(1000).sentences)
        assertEquals(0, from.reviewCounts(nowMillis = 1000).newSentences)
        source.sessionDao().save(com.jerreader.android.data.LearningLink("attempt:test", "NOT_PORTABLE"))
        val archive = LearningAIBackup.putInto(JSONObject(), source.learningAiDao(), source)
        assertTrue(!archive.toString().contains("NOT_PORTABLE"))
        assertEquals(1, archive.getJSONArray("scheduleLinks").length())
        repeat(3) {
            LearningAIBackup.restore(archive, target.learningAiDao(), database = target) { if (it == "old") "new" else it }
        }
        assertTrue(target.learningDao().allTranslationFavorites().isEmpty())
        assertEquals(1, to.introducedToday(1000).sentences)
        val key = to.saveTranslationFavorite(text, result, "new", pageIndex = 4)
        assertEquals(1, to.introducedToday(1000).sentences)
        val after = com.jerreader.android.learning.WordReviewCodec.decode(target.learningDao().translationFavorite(key)?.reviewJson)
        assertEquals(1, target.learningAiDao().allFsrsStates().size)
        assertTrue(!before.answers.single().eventId.isNullOrEmpty())
        assertEquals(before.dueAt, after.dueAt)
        assertEquals(before.answers.map { it.eventId }, after.answers.map { it.eventId })
        assertEquals("new", after.answers.single().bookId)
        assertEquals(null, target.sessionDao().value("attempt:test"))
    }

    @Test fun favoriteUsesOneScheduleAcrossTranslationsButNotAcrossBooks() = runBlocking {
        val target = side("favorites")
        val db = target.database
        val records = LearningRecordRepository(db.learningDao(), database = db)
        val result = TranslationResult("你好", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "mock")
        val text = "こんにちは"
        val key = records.saveTranslationFavorite(text, result, "a")
        val changed = result.copy(translatedText = "您好", providerIdentifier = "mock-two")
        assertEquals(key, records.saveTranslationFavorite(text, changed, "a"))
        assertTrue(key != records.saveTranslationFavorite(text, changed, "b"))
        val state = WordReviewState(step = 2, dueAt = 1200L)
        records.saveFavoriteReview(key, state)
        records.deleteTranslationFavorite(key)
        assertTrue(!records.isTranslationFavorited(text, result, "a"))
        assertEquals(key, records.saveTranslationFavorite(text, result, "a"))
        assertEquals(state, com.jerreader.android.learning.WordReviewCodec.decode(db.learningDao().translationFavorite(key)?.reviewJson))
        assertEquals(2, db.learningDao().allTranslationFavorites().size)
        assertTrue(!records.isTranslationFavorited(text, changed))
        val standalone = records.saveTranslationFavorite(text, result)
        assertTrue(records.isTranslationFavorited(text, changed))
        assertEquals(standalone, records.saveTranslationFavorite(text, changed))
        assertEquals(3, db.learningDao().allTranslationFavorites().size)
    }

    @Test fun placesCropsAndSentenceReviewsSurviveABackupAndARestore() = runBlocking {
        val source = side("source")
        val key = LearningRecordRepository.wordKey(word("食べる", null))
        source.repository.recordLookup(word("食べる", "パンを食べる。"), "book-1", "小说", favorite = true,
            encounter = EncounterInput("book-1", "小说", "パンを食べる。", "吃面包", locatorJson = """{"href":"c1.xhtml"}""", surface = "食べる"))
        val cropName = source.media.write(crop)
        val comic = source.repository.recordEncounter(key, EncounterInput("comic-1", "漫画", "食べる？", "吃吗？",
            sourceKind = SOURCE_COMIC, isSoundEffect = true, surface = "食べる", pageIndex = 4,
            regionJson = """{"x":0.12,"y":0.3,"w":0.1,"h":0.25}""", cropFileName = cropName, locatorJson = """{"page":4}"""))
        source.repository.setMark(key, MARK_KNOWN)
        val favoriteCrop = source.media.write(crop.reversedArray())
        val result = TranslationResult("你好", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "mock")
        val favoriteKey = source.repository.saveTranslationFavorite("こんにちは", result, "comic-1", "漫画", """{"page":2}""",
            sourceKind = SOURCE_COMIC, pageIndex = 2, regionJson = """{"x":0.1,"y":0.1,"w":0.2,"h":0.2}""", cropFileName = favoriteCrop)
        val graded = source.repository.gradeFavorite(favoriteKey, ReviewGrade.KNOWN, 1_000)!!

        val archive = File(root, "learning.jerbackup.zip").also { archives.add(it) }
        archive.outputStream().use { source.service.writeArchiveTo(it, setOf(LibraryBackupScope.LEARNING), 5_000) }

        val target = side("target")
        val first = target.service.restore(Uri.fromFile(archive))
        assertEquals(2, first.encounters)
        assertEquals(1, first.translationFavorites)
        // A second restore of the same archive adds nothing and counts nothing twice.
        target.service.restore(Uri.fromFile(archive))

        val encounters = target.repository.encounters(key).associateBy { it.id }
        assertEquals(2, encounters.size)
        val restoredComic = encounters.getValue(comic.id)
        assertEquals(comic, restoredComic)
        assertEquals(1, restoredComic.seenCount)
        assertArrayEquals(crop, target.media.read(restoredComic.cropFileName))
        val book = encounters.values.single { it.sourceKind == "book" }
        assertEquals("パンを食べる。", book.sentence)
        assertEquals("吃面包", book.translation)
        assertEquals("食べる", book.surface)
        assertNull(book.cropFileName)

        val favorite = target.database.learningDao().translationFavorite(favoriteKey)!!
        assertEquals(SOURCE_COMIC, favorite.sourceKind)
        assertEquals(2, favorite.pageIndex)
        assertEquals("""{"x":0.1,"y":0.1,"w":0.2,"h":0.2}""", favorite.regionJson)
        assertEquals(graded, WordReviewCodec.decode(favorite.reviewJson))
        assertArrayEquals(crop.reversedArray(), target.media.read(favorite.cropFileName))
        assertEquals(MARK_KNOWN, WordReviewCodec.decode(target.database.learningDao().word(key)!!.reviewJson).mark)
    }

    @Test fun restoreFailureRollsBackLearningBeforeExplicitRetry() = runBlocking<Unit> {
        val source = side("from")
        val target = side("to")
        val translation = TranslationResult("例句", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "mock")
        source.repository.saveTranslationFavorite("雨が降る。", translation, null)
        val original = target.repository.saveTranslationFavorite("雪が降る。", translation, null)
        val line = com.jerreader.android.data.ReadSentenceEntity("id", "rain", null, null, "book", "card",
            "雨が降る。", "例句", "ja", "zh-Hans", "mock", null, null, null, null, 100, 100, 1, false, null)
        source.database.learningAiDao().insertSentenceIgnoringExisting(line)
        val archive = File(root, "rollback.jerbackup.zip").also { archives.add(it) }
        archive.outputStream().use { source.service.writeArchiveTo(it, setOf(LibraryBackupScope.LEARNING), 5000) }
        val hash = digest(archive.readBytes())
        val sql = target.database.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_restore BEFORE INSERT ON read_sentences BEGIN SELECT RAISE(ABORT, 'restore full'); END")
        try {
            val error = runCatching { target.service.restore(Uri.fromFile(archive)) }.exceptionOrNull()
            assertTrue(generateSequence(error) { it.cause }.any { it.message.orEmpty().contains("restore full") })
        } finally { sql.execSQL("DROP TRIGGER fail_restore") }
        val db = target.database
        assertEquals(original, db.learningDao().allTranslationFavorites().single().favoriteKey)
        assertTrue(db.learningAiDao().allSentences().isEmpty())
        target.service.restore(Uri.fromFile(archive))
        assertEquals(2, db.learningDao().allTranslationFavorites().size)
        assertEquals("雨が降る。", db.learningAiDao().allSentences().single().sourceText)
        assertEquals(hash, digest(archive.readBytes()))
    }

    @Test fun reimportRetainsOneFavoriteNoteAndScheduleAcrossThreeRestores() = runBlocking<Unit> {
        val target = side("target")
        val bytes = "the same comic".toByteArray()
        val fingerprint = digest(bytes)
        val local = publicationStore.resolvePublication("local.cbz").apply { parentFile!!.mkdirs(); writeBytes(bytes); setReadOnly() }
        val localBook = BookEntity(id = "local-id", title = "漫画", author = null, language = "ja", publicationFileName = "local.cbz",
            coverFileName = null, fingerprint = fingerprint, fileSize = local.length(), publicationLastModified = local.lastModified(),
            importedAtEpochMillis = 1, lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null, sourceFormat = "comic")
        val db = target.database
        val old = "removed-id"
        db.bookDao().insertIgnoringExisting(listOf(localBook.copy(id = old)))
        val records = LearningRecordRepository(db.learningDao(), database = db,
            fsrs = com.jerreader.android.learning.FsrsReviewService(db.learningAiDao()))
        val text = "今日は雨です。"
        val translation = TranslationResult("今天下雨。", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "mock")
        val key = records.saveTranslationFavorite(text, translation, old)
        records.gradeFavorite(key, ReviewGrade.KNOWN, 1000L)
        val note = PersonalCardNote(false, key, text, "漫画", "用户修改")
        db.sessionDao().save(com.jerreader.android.data.LearningLink(note.key, note.json().toString()))
        val line = com.jerreader.android.data.ReadSentenceEntity("line",
            com.jerreader.shared.learning.ReadSentenceRules.key(old, null, text), old, "漫画", "book", "card",
            text, "今天下雨。", "ja", "zh-Hans", "mock", null, null, null, null, 100, 100, 1, false, null)
        db.learningAiDao().insertSentenceIgnoringExisting(line)
        val archive = File(root, "orphan.jerbackup.zip").also { archives.add(it) }
        archive.outputStream().use { target.service.writeArchiveTo(it, setOf(LibraryBackupScope.LEARNING), 5000) }
        db.bookDao().deleteById(old)
        db.bookDao().insertIgnoringExisting(listOf(localBook))
        repeat(3) {
            target.service.restore(Uri.fromFile(archive))
            val kept = db.learningDao().allTranslationFavorites().single()
            assertEquals(key, kept.favoriteKey)
            assertEquals(localBook.id, kept.bookId)
            assertEquals(localBook.id, db.learningAiDao().allSentences().single().bookId)
            assertEquals(note, PersonalCardNote.read(db.sessionDao().cardNotes().single()))
            assertEquals(1, com.jerreader.android.learning.WordReviewCodec.decode(kept.reviewJson).answers.size)
            assertEquals(1, db.learningAiDao().allFsrsStates().size)
        }
        db.learningAiDao().deleteAllSentences()
        val rebuilt = target.service.restore(Uri.fromFile(archive))
        assertEquals(1, rebuilt.learningRows)
        assertTrue(!rebuilt.isEmpty)
        assertEquals(0, target.service.restore(Uri.fromFile(archive)).learningRows)
    }

    @Test fun placesFollowTheirBookToTheIdItHasHereAndMergeWithWhatIsThere() = runBlocking {
        val target = side("target")
        val bytes = "the same comic".toByteArray()
        val fingerprint = digest(bytes)
        val local = publicationStore.resolvePublication("local.cbz").apply { parentFile!!.mkdirs(); writeBytes(bytes); setReadOnly() }
        val localBook = BookEntity(id = "local-id", title = "漫画", author = null, language = "ja", publicationFileName = "local.cbz",
            coverFileName = null, fingerprint = fingerprint, fileSize = local.length(), publicationLastModified = local.lastModified(),
            importedAtEpochMillis = 1, lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null, sourceFormat = "comic")
        target.database.bookDao().insertIgnoringExisting(listOf(localBook))
        val key = "ja|食べる"
        target.repository.recordLookup(word("食べる", "x"), "local-id", "漫画", favorite = true)
        target.repository.recordEncounter(key, EncounterInput("local-id", "漫画", "食べる？", null, pageIndex = 1, sourceKind = SOURCE_COMIC))
        target.repository.recordEncounter(key, EncounterInput("local-id", "漫画", "食べる？", null, pageIndex = 1, sourceKind = SOURCE_COMIC))
        val original = target.database.learningDao().word(key)!!
        target.database.learningDao().upsertWord(original.copy(lookupCount = 2, createdAtEpochMillis = 100, lastLookedUpAtEpochMillis = 150))
        val archivedKey = WordEncounterRules.key(key, "archived-id", 1, "食べる？")
        val cropName = "12345678-1234-1234-1234-123456789012.jpg"
        val learning = JSONObject()
            .put("words", JSONArray().put(JSONObject().put("lookupKey", key).put("surfaceForm", "食べる").put("language", "ja")
                .put("lookupCount", 3).put("createdAtEpochMillis", 10).put("lastLookedUpAtEpochMillis", 50)
                .put("definitionsText", "吃").put("providerIdentifier", "p").put("sourceBookId", "archived-id").put("isFavorite", true)))
            .put("encounters", JSONArray()
                .put(encounterJson("e-merge", archivedKey, key, "archived-id", 1, "食べる？", 3, 10, 50, cropName))
                .put(encounterJson("e-new", WordEncounterRules.key(key, "archived-id", 2, "別の頁"), key, "archived-id", 2, "別の頁", 1, 20, 20, null)))
            .put("favorites", JSONArray().put(JSONObject().put("favoriteKey", "fav").put("sourceText", "原").put("translatedText", "译")
                .put("sourceLanguage", "ja").put("targetLanguage", "zh").put("providerIdentifier", "p").put("bookId", "archived-id")))
        val archive = writeEntries(listOf(
            "manifest.json" to manifest(),
            "library/books.json" to JSONObject().put("books", JSONArray().put(JSONObject().put("id", "archived-id").put("title", "漫画")
                .put("publicationFileName", "arch.cbz").put("fingerprint", fingerprint).put("sourceFingerprint", fingerprint)
                .put("fileSize", bytes.size.toLong()).put("publicationLastModified", 1_700_000_000_000).put("sourceFormat", "comic"))).toString().toByteArray(),
            "library/publications/arch.cbz" to bytes,
            "learning/records.json" to learning.toString().toByteArray(),
            "learning/media/$cropName" to crop
        ))

        repeat(3) {
            target.service.restore(Uri.fromFile(archive))
            assertEquals(5, target.repository.encounters(key).single { it.pageIndex == 1 }.seenCount)
            assertEquals(3, target.database.sessionDao().receipt("encounter:e-merge")?.applied)
            assertEquals(5, target.database.learningDao().word(key)!!.lookupCount)
            assertEquals(3, target.database.sessionDao().receipt("lookup:$key:10")?.applied)
        }

        val all = target.repository.encounters(key)
        assertEquals(2, all.size)
        assertTrue(all.all { it.bookId == "local-id" })
        val merged = all.single { it.pageIndex == 1 }
        assertEquals(5, merged.seenCount)
        assertEquals(10L, merged.firstSeenAtEpochMillis)
        assertTrue(merged.lastSeenAtEpochMillis >= 50)
        assertEquals(WordEncounterRules.key(key, "local-id", 1, "食べる？"), merged.encounterKey)
        assertEquals(cropName, merged.cropFileName)
        assertArrayEquals(crop, target.media.read(cropName))
        assertEquals("local-id", target.database.learningDao().translationFavorite("fav")!!.bookId)
        assertEquals("local-id", target.database.learningDao().word(key)!!.sourceBookId)
    }

    @Test fun anArchiveFromBefore270RestoresAsItWas() = runBlocking {
        val target = side("target")
        val learning = JSONObject()
            .put("words", JSONArray().put(JSONObject().put("lookupKey", "ja|書く").put("surfaceForm", "書く").put("language", "ja")
                .put("definitionsText", "写").put("providerIdentifier", "p").put("isFavorite", true).put("reviewJson", """{"step":1,"dueAt":5,"paused":false,"answers":[]}""")))
            .put("favorites", JSONArray().put(JSONObject().put("favoriteKey", "old").put("sourceText", "原").put("translatedText", "译")
                .put("sourceLanguage", "ja").put("targetLanguage", "zh").put("providerIdentifier", "p").put("bookId", "b").put("practiceJson", "{}")))
        val archive = writeEntries(listOf("manifest.json" to manifest(), "learning/records.json" to learning.toString().toByteArray()))

        val result = target.service.restore(Uri.fromFile(archive))

        assertEquals(1, result.words)
        assertEquals(0, result.encounters)
        val favorite = target.database.learningDao().translationFavorite("old")!!
        assertEquals("book", favorite.sourceKind)
        assertNull(favorite.reviewJson)
        assertNull(favorite.cropFileName)
        assertEquals("{}", favorite.practiceJson)
        assertEquals(WordReviewState(step = 1, dueAt = 5), WordReviewCodec.decode(target.database.learningDao().word("ja|書く")!!.reviewJson))
        assertNotNull(target.database.learningDao().word("ja|書く"))
    }

    private fun encounterJson(id: String, key: String, lookupKey: String, book: String, page: Int, sentence: String,
                              seen: Int, first: Long, last: Long, crop: String?) = JSONObject()
        .put("id", id).put("encounterKey", key).put("lookupKey", lookupKey).put("bookId", book).put("bookTitle", "漫画")
        .put("sourceKind", "comic").put("isSoundEffect", false).put("sentence", sentence).put("pageIndex", page)
        .put("regionJson", """{"x":0,"y":0,"w":1,"h":1}""").put("cropFileName", crop)
        .put("firstSeenAtEpochMillis", first).put("lastSeenAtEpochMillis", last).put("seenCount", seen)

    private fun manifest(): ByteArray = JSONObject().put("format", "jerreader.backup").put("formatVersion", 1)
        .put("createdAt", 100).put("scopes", JSONArray(listOf("LIBRARY", "LEARNING"))).toString().toByteArray()

    private fun digest(bytes: ByteArray): String {
        val file = File.createTempFile("learning-digest-", ".bin", context.cacheDir)
        return try { file.writeBytes(bytes); PublicationIntegrity.capture(file).sha256 } finally { file.delete() }
    }

    private fun writeEntries(entries: List<Pair<String, ByteArray>>): File {
        val file = File.createTempFile("learning-backup-", ".jerbackup.zip", context.cacheDir)
        archives.add(file)
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
        return file
    }
}
