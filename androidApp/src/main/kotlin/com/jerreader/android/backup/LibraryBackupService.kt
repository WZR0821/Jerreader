package com.jerreader.android.backup

import androidx.core.net.toUri
import android.graphics.BitmapFactory
import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.comic.ComicStateBackup
import com.jerreader.android.comic.ComicStateBackupRecord
import com.jerreader.android.comic.ComicStateRestoreReport
import com.jerreader.android.data.BookEntity
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.ReadingAnnotationEntity
import com.jerreader.android.data.ReadingBookmarkEntity
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.android.learning.LearningMediaStore
import com.jerreader.android.library.ScreenshotComicRecord
import com.jerreader.android.library.ScreenshotComicStore
import com.jerreader.shared.learning.WordEncounterRules
import com.jerreader.shared.learning.LearningSessionRules
import com.jerreader.android.data.LearningReceipt
import com.jerreader.android.data.LearningLink
import com.jerreader.android.learning.GrammarNoteCodec
import com.jerreader.android.learning.ReadingActivity
import com.jerreader.android.learning.ReadingDay
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.library.ImmutablePublicationStore
import com.jerreader.android.settings.AndroidAppSettingsStore
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.shared.library.LibraryBackupArchiveInfo
import com.jerreader.shared.library.LibraryBackupPolicy
import com.jerreader.shared.library.LibraryBackupProfile
import com.jerreader.shared.library.LibraryBackupPruner
import com.jerreader.shared.library.LibraryBackupScope
import java.io.File
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.DigestOutputStream
import java.util.zip.ZipFile
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class BackupFailure(message: String) : Exception(message)

private fun requireArchiveFileName(name: String) {
    if (name.isBlank() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it == '\u0000' }) {
        throw BackupFailure("备份包含无效的书籍文件名，未恢复任何数据。")
    }
}

data class BackupResult(
    val archiveName: String,
    val sizeBytes: Long,
    val removedCount: Int,
    val isOverLimit: Boolean,
    val protectedCount: Int = 0
)

data class RestoreResult(
    val grammarNotes: Int = 0,
    val books: Int,
    val bookmarks: Int,
    val annotations: Int,
    val words: Int,
    val translationFavorites: Int,
    val restoredSettings: Boolean,
    val skippedExisting: Int,
    /** The regimen the archive carried, already applied. */
    val inheritedProfile: LibraryBackupProfile? = null,
    /** Set when the backup folder the archive named was taken over silently. */
    val adoptedFolderName: String? = null,
    /**
     * The folder the archive came from, when it could not be taken over: the
     * UI offers it to the user as a one-tap re-grant.
     */
    val suggestedFolderUri: Uri? = null,
    val suggestedFolderName: String? = null,
    /** What became of the comics' 改字, 误标 and directions (2.2.2); empty for a backup without them. */
    val comicStates: ComicStateRestoreReport = ComicStateRestoreReport(),
    /** Where words were met (2.7.0); 0 for a backup without them. */
    val screenshotFailures: Int = 0,
    val encounters: Int = 0,
    val learningRows: Int = 0
) {
    val attachmentWarning: String get() = if (screenshotFailures == 0) "" else " $screenshotFailures 份成册记录未恢复，请检查存储空间或备份后重新恢复。"
    val isEmpty: Boolean
        get() = grammarNotes == 0 && books == 0 && bookmarks == 0 && annotations == 0 &&
            words == 0 && translationFavorites == 0 && encounters == 0 && learningRows == 0 && !restoredSettings && comicStates.restoredBooks == 0
}

/**
 * Writes and reads Jerreader backup archives in a folder the user picked.
 *
 * The archive is a plain zip holding one JSON file per scope plus, for the
 * library scope, the publication and cover files themselves. API keys, proxy
 * credentials, the folder grant and the regenerable translation cache are
 * deliberately never written: a backup should be safe to keep in a shared
 * cloud folder.
 */
class LibraryBackupService(
    private val context: Context,
    private val database: JerreaderDatabase,
    private val publicationStore: ImmutablePublicationStore,
    private val appSettings: AndroidAppSettingsStore,
    private val translationSettings: AndroidTranslationSettingsStore,
    private val directoryStore: BackupDirectoryStore,
    private val policyStore: BackupPolicyStore,
    /** Where the comics' learned states are read and merged (2.2.2); null leaves them out. */
    private val comicStates: ComicBookStateStore? = null,
    /** Where the comic crops of encounters and saved translations live (2.7.0); null leaves them out. */
    private val learningMedia: LearningMediaStore? = null,
    /** 学习与 AI 和复习提醒的设置 (2.10.0), in the 设置 scope; null leaves them out. */
    private val learningAISettings: com.jerreader.android.learning.LearningAISettingsStore? = null,
    /** What 截图成册 and 拍照导入 kept for their comics (2.10.0); null leaves them out. */
    private val screenshotComics: ScreenshotComicStore? = null
) {
    /** One archive operation at a time: two writers would fight over pruning. */
    private val lock = Mutex()

    suspend fun backup(
        scopes: Set<LibraryBackupScope>,
        nowEpochMillis: Long = System.currentTimeMillis(),
        automatic: Boolean = false
    ): BackupResult = lock.withLock {
        withContext(Dispatchers.IO) {
            if (scopes.isEmpty()) throw BackupFailure("请至少选择一项要备份的内容。")
            val directory = directoryStore.directory()
                ?: throw BackupFailure("备份文件夹不可用，请重新选择文件夹。")

            // Named as on iOS; listing goes by the suffix alone, so older names still count.
            val name = archiveName(if (automatic) "自动备份" else "手动备份", nowEpochMillis)
            // RawDocumentFile appends the MIME extension unconditionally.
            val displayName = if (directory.uri.scheme == "file") name.removeSuffix(".zip") else name
            val target = directory.createFile("application/zip", displayName)
                ?: throw BackupFailure("备份文件没有生成成功，请重试。")

            val current = try {
                val written = MessageDigest.getInstance("SHA-256")
                context.contentResolver.openOutputStream(target.uri)?.use { output ->
                    ZipOutputStream(DigestOutputStream(output.buffered(), written)).use { zip ->
                        writeArchive(zip, scopes, nowEpochMillis)
                    }
                } ?: throw BackupFailure("备份文件没有生成成功，请重试。")
                // Verify what the provider returned after closing the writer.
                verifiedContents(target.uri, scopes, written.digest())
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                target.delete()
                throw cancel
            } catch (failure: BackupFailure) {
                target.delete()
                throw failure
            } catch (error: Exception) {
                target.delete()
                throw BackupFailure("备份写入或校验失败。已有备份已保留，请检查文件夹和可用空间。")
            }

            val plan = LibraryBackupPruner.plan(
                backups = listBackups(directory),
                policy = policyStore.policy.value,
                nowEpochMillis = nowEpochMillis
            )
            var deleted = 0
            var reclaimed = 0L
            var protectedCount = 0
            if (plan.removed.isNotEmpty()) {
                val entries = directory.listFiles().groupBy { it.name }
                val known = mutableMapOf<String, LibraryBackupPruner.Contents?>()
                for (item in plan.remaining + plan.removed) {
                    val file = entries[item.name]?.singleOrNull() ?: continue
                    known[item.name] = if (file.uri == target.uri) current else try {
                        verifiedContents(file.uri, item.scopes)
                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null // A manifest alone cannot authorize removing an older copy.
                    }
                }
                val allowed = LibraryBackupPruner.deletableIndices(
                    plan.remaining.map { known[it.name] }, plan.removed.map { known[it.name] }
                )
                protectedCount = plan.removed.size - allowed.size
                for (i in allowed) {
                    currentCoroutineContext().ensureActive()
                    val info = plan.removed[i]
                    val file = entries[info.name]?.singleOrNull() ?: continue
                    if (file.uri != target.uri && file.delete()) {
                        deleted++
                        reclaimed += info.sizeBytes
                    }
                }
            }
            val limit = policyStore.policy.value.maximumTotalBytes
            BackupResult(
                archiveName = target.name ?: name,
                sizeBytes = target.length(),
                removedCount = deleted,
                isOverLimit = limit > 0 && plan.remainingBytes + plan.reclaimedBytes - reclaimed > limit,
                protectedCount = protectedCount
            )
        }
    }

    /** Verify a closed provider document, including its ZIP directory. The
     * single private staging copy is discarded even on failed validation. */
    private fun verifiedContents(source: Uri, scopes: Set<LibraryBackupScope>, expected: ByteArray? = null): LibraryBackupPruner.Contents {
        val temp = File.createTempFile("verify-backup-", ".zip", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(source)?.use { input ->
                DigestOutputStream(temp.outputStream().buffered(), digest).use { input.copyTo(it) }
            } ?: throw BackupFailure("无法读回新备份。已有备份已保留。")
            if (expected != null && !digest.digest().contentEquals(expected)) {
                throw BackupFailure("写入的备份不完整。已有备份已保留。")
            }
            return ZipFile(temp).use { zip -> checkContents(zip, scopes) }
        } finally {
            temp.delete()
        }
    }

    private fun checkContents(zip: ZipFile, scopes: Set<LibraryBackupScope>): LibraryBackupPruner.Contents {
        val result = mutableSetOf<String>()
        val counters = mutableMapOf<String, MutableMap<String, Double>>()
        val names = mutableSetOf<String>()
        val chunks = ByteArray(64 * 1024)
        val files = mutableMapOf<String, String>()
        val records = mutableMapOf<String, JSONObject>()
        val metadata = setOf(ENTRY_MANIFEST, ENTRY_BOOKS, ENTRY_LEARNING, ENTRY_READING, ENTRY_SETTINGS)
        for (entry in zip.entries().asSequence()) {
            val name = entry.name
            check(names.add(name))
            for (prefix in listOf(DIRECTORY_PUBLICATIONS, DIRECTORY_COVERS, DIRECTORY_LEARNING_MEDIA)) {
                if (name.startsWith(prefix)) requireArchiveFileName(name.removePrefix(prefix))
            }
            val hash = if (name.startsWith(DIRECTORY_PUBLICATIONS) || name.startsWith(DIRECTORY_LEARNING_MEDIA))
                MessageDigest.getInstance("SHA-256") else null
            val data = if (name in metadata) ByteArrayOutputStream() else null
            val crc = CRC32()
            var total = 0L
            zip.getInputStream(entry).buffered().use { input ->
                while (true) {
                    val n = input.read(chunks)
                    if (n < 0) break
                    total += n
                    check(data == null || total <= 64L * 1024 * 1024)
                    crc.update(chunks, 0, n)
                    hash?.update(chunks, 0, n)
                    data?.write(chunks, 0, n)
                }
            }
            check(total == entry.size && crc.value == entry.crc)
            if (data != null) records[name] = JSONObject(data.toString("UTF-8"))
            if (hash != null) files[name] = hash.digest().joinToString("") { "%02x".format(it) }
        }
        val manifest = records.getValue(ENTRY_MANIFEST)
        check(manifest.getString("format") == ARCHIVE_FORMAT && manifest.getInt("formatVersion") in 1..ARCHIVE_VERSION)
        val held = manifest.getJSONArray("scopes")
        check(scopes.isNotEmpty() && (0 until held.length()).map { held.getString(it) }.toSet() == scopes.map { it.name }.toSet())
        fun JSONObject.rows(key: String): List<JSONObject> {
            val array = getJSONArray(key)
            return (0 until array.length()).map { array.getJSONObject(it) }
        }
        val booksById = mutableMapOf<String, String>()
        fun reference(id: String, fingerprint: String) {
            check(fingerprint.isNotEmpty())
            val previous = booksById.put(id, fingerprint)
            check(previous == null || previous == fingerprint)
        }
        for (entry in listOf(ENTRY_READING, ENTRY_LEARNING)) {
            records[entry]?.optJSONArray("bookRefs")?.toObjectList()?.forEach {
                reference(it.getString("id"), it.getString("fingerprint"))
            }
        }
        // A reference binds a record to its book but never proves a file exists.
        fun owner(id: String?): String = when (id) {
            null -> "detached"
            else -> booksById[id]?.let { "book:$it" } ?: "unresolved:$id"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        fun include(kind: String, bookId: String?, vararg fields: String?): String {
            val key = JSONArray().put(kind).put(owner(bookId))
            fields.forEach { key.put(it) }
            val hash = digest.digest(key.toString().toByteArray(Charsets.UTF_8))
            return android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP).also { result.add(it) }
        }
        // Both the library and reading entries can carry the same daily data.
        // Match restore's per-day maxima within this archive, never add snapshots.
        fun activity(fingerprint: String, raw: String?, total: Double = 0.0) {
            if (raw.isNullOrBlank() && total <= 0) return
            val values = counters.getOrPut("activity:$fingerprint") { mutableMapOf() }
            if (total > 0) values["total"] = maxOf(values["total"] ?: 0.0, total)
            for ((day, row) in ReadingActivity.decode(raw).days) {
                if (row.seconds > 0) values["$day:s"] = maxOf(values["$day:s"] ?: 0.0, row.seconds)
                if (row.queries > 0) values["$day:q"] = maxOf(values["$day:q"] ?: 0.0, row.queries.toDouble())
            }
        }
        fun position(row: JSONObject) {
            val fingerprint = row.getString("fingerprint")
            val time = row.optLong("lastOpenedAtEpochMillis").toDouble()
            for ((field, key) in listOf("locatorJson" to "positionAt", "preferencesJson" to "layoutAt")) {
                if (row.optStringOrNull(field).isNullOrBlank()) continue
                val values = counters.getOrPut("activity:$fingerprint") { mutableMapOf() }
                values[key] = maxOf(values[key] ?: 0.0, time)
            }
        }
        fun cropHash(row: JSONObject) = row.optStringOrNull("cropFileName")?.let { files[DIRECTORY_LEARNING_MEDIA + it] }
        fun review(data: String?, card: String, bookId: String?) {
            if (data == null) return
            val links = WordReviewCodec.decode(data).history.map { owner(it.bookId) }
            include("review", bookId, card, data, JSONArray(links).toString())
        }
        if (LibraryBackupScope.SETTINGS in scopes) records.getValue(ENTRY_SETTINGS)
        if (LibraryBackupScope.LIBRARY in scopes) {
            val books = records.getValue(ENTRY_BOOKS).rows("books").map(::bookEntity)
            for (book in books) {
                requireArchiveFileName(book.publicationFileName)
                book.coverFileName?.let(::requireArchiveFileName)
                if (files[DIRECTORY_PUBLICATIONS + book.publicationFileName] != book.fingerprint) {
                    throw BackupFailure("《${book.title}》未通过校验，本次没有生成备份。已有备份已保留。")
                }
                reference(book.id, book.fingerprint)
                result.add("book:" + book.fingerprint)
                if (LibraryBackupScope.READING in scopes) position(readingJson(book))
                activity(book.fingerprint, book.activityJson, book.totalReadingSeconds)
            }
        }
        if (LibraryBackupScope.READING in scopes) {
            val reading = records.getValue(ENTRY_READING)
            for (mark in reading.rows("bookmarks").map(::bookmarkEntity)) {
                include("bookmark", mark.bookId, mark.id, mark.locatorJson)
            }
            for (note in reading.rows("annotations").map(::annotationEntity)) {
                include("annotation", note.bookId, note.id, note.locatorJson, note.selectedText,
                    note.noteText, note.geometryJson)
            }
            for (row in reading.optJSONArray("activity").toObjectList()) {
                val fingerprint = row.getString("fingerprint")
                val daily = row.optStringOrNull("activityJson")
                if (!daily.isNullOrBlank()) result.add("progress:$fingerprint")
                activity(fingerprint, daily, row.optDouble("totalReadingSeconds", 0.0))
                position(row)
            }
        }
        if (LibraryBackupScope.LEARNING in scopes) {
            val learning = records.getValue(ENTRY_LEARNING)
            for (word in learning.rows("words").map(::wordEntity)) {
                val key = include("word", word.sourceBookId, word.lookupKey, word.surfaceForm, word.isFavorite.toString())
                // Android lookup receipts identify a history by its key and start time.
                val history = "lookup:$key:${word.createdAtEpochMillis}:${word.isInHistory}"
                counters[history] = mutableMapOf("count" to word.lookupCount.toDouble(),
                    "last" to word.lastLookedUpAtEpochMillis.toDouble())
                review(word.reviewJson, "word:" + word.lookupKey, word.sourceBookId)
            }
            for (row in learning.rows("favorites")) {
                val item = favoriteEntity(row)
                include("favorite", item.bookId, row.toString(), cropHash(row))
                review(item.reviewJson, "favorite:" + item.favoriteKey, item.bookId)
            }
            fun optional(key: String, decode: (JSONObject) -> Any) {
                if (!learning.has(key)) return
                for (row in learning.rows(key)) {
                    decode(row)
                    include(key, row.optStringOrNull("bookId"), row.toString(), cropHash(row))
                }
            }
            optional("grammarNotes", GrammarNoteCodec::decode)
            optional("encounters", ::encounterEntity)
            optional("cardNotes") { checkNotNull(com.jerreader.android.data.PersonalCardNote.decode(it)) }
            optional("scheduleLinks") { it.getString("card") }
            optional(LearningAIBackup.FSRS_STATES, LearningAIBackup::fsrs)
            optional(LearningAIBackup.READ_SENTENCES, LearningAIBackup::sentence)
            optional(LearningAIBackup.LEARNING_ITEMS, LearningAIBackup::item)
            optional(LearningAIBackup.LEARNING_ITEM_SOURCES, LearningAIBackup::source)
            optional(LearningAIBackup.GRAMMAR_LEVELS, LearningAIBackup::grammarLevel)
            optional(LearningAIBackup.QUIZ_SETS, LearningAIBackup::quizSet)
            optional(LearningAIBackup.QUIZ_QUESTIONS, LearningAIBackup::question)
            optional(LearningAIBackup.QUIZ_ANSWERS, LearningAIBackup::answer)
        }
        return LibraryBackupPruner.Contents(result, counters)
    }

    suspend fun listBackups(): List<LibraryBackupArchiveInfo> = withContext(Dispatchers.IO) {
        val directory = directoryStore.directory()
        if (directory == null && directoryStore.folder.value != null) {
            throw BackupFailure("备份文件夹授权已失效，请重新选择同一文件夹。")
        }
        if (directory == null) emptyList() else listBackups(directory)
    }

    suspend fun listBackupsInFolder(treeUri: Uri): List<LibraryBackupArchiveInfo> = withContext(Dispatchers.IO) {
        val directory = DocumentFile.fromTreeUri(context, treeUri)?.takeIf { it.isDirectory && it.canRead() }
            ?: throw BackupFailure("无法读取这个文件夹，请重新选择。")
        listBackups(directory)
    }

    suspend fun restoreFromFolder(treeUri: Uri, name: String): RestoreResult {
        val source = withContext(Dispatchers.IO) {
            DocumentFile.fromTreeUri(context, treeUri)?.findFile(name)?.uri
                ?: throw BackupFailure("所选备份已经不在这个文件夹里。")
        }
        val result = restoreSource(source, inheritDirectory = false)
        val adopted = runCatching { directoryStore.select(treeUri) }.getOrNull()
        return result.copy(adoptedFolderName = adopted?.displayName,
            suggestedFolderUri = if (adopted == null) treeUri else null,
            suggestedFolderName = if (adopted == null) "刚恢复的备份文件夹" else null)
    }

    suspend fun deleteBackup(name: String) = withContext(Dispatchers.IO) {
        val directory = directoryStore.directory()
            ?: throw BackupFailure("备份文件夹不可用，请重新选择文件夹。")
        val removed = directory.findFile(name)?.delete() ?: false
        if (!removed) throw BackupFailure("删除没有完成，请稍后重试。")
    }

    /** Runs an automatic backup when the schedule says one is due. */
    suspend fun backupIfDue(nowEpochMillis: Long = System.currentTimeMillis()): BackupResult? {
        val policy = policyStore.policy.value
        if (!policy.isDue(nowEpochMillis)) return null
        if (directoryStore.directory() == null) {
            policyStore.recordAutomaticFailure("请选择外部备份文件夹，自动备份才会开始。")
            return null
        }
        val result = try {
            backup(policy.automaticScopes, nowEpochMillis, automatic = true)
        } catch (cancel: kotlin.coroutines.cancellation.CancellationException) {
            throw cancel
        } catch (error: Exception) {
            // A platform message in English is not shown, as iOS shows its own words only.
            policyStore.recordAutomaticFailure(error.message?.takeIf { text -> text.any { it in '\u4e00'..'\u9fff' } }
                ?: "自动备份没有完成。")
            throw error
        }
        policyStore.recordAutomaticRun(nowEpochMillis)
        return result
    }

    suspend fun restore(source: Uri): RestoreResult = restoreSource(source, inheritDirectory = true)

    private suspend fun restoreSource(source: Uri, inheritDirectory: Boolean): RestoreResult = lock.withLock {
        withContext(Dispatchers.IO) {
            val stream = context.contentResolver.openInputStream(source)
                ?: throw BackupFailure("无法读取这个备份文件，请重新选择。")
            stream.use { readArchive(it, inheritDirectory) }
        }
    }

    /** Restores an archive that is already in the selected folder, by name. */
    suspend fun restore(archiveName: String): RestoreResult {
        val treeUri = directoryStore.folder.value?.treeUri
            ?: throw BackupFailure("备份文件夹不可用，请重新选择文件夹。")
        return restoreFromFolder(treeUri, archiveName)
    }

    // MARK: - Writing

    /** Writes one archive to [output] without the folder, the name or the pruning: what [backup] puts in a file. */
    internal suspend fun writeArchiveTo(
        output: java.io.OutputStream,
        scopes: Set<LibraryBackupScope>,
        nowEpochMillis: Long = System.currentTimeMillis()
    ) = withContext(Dispatchers.IO) {
        ZipOutputStream(output.buffered()).use { zip -> writeArchive(zip, scopes, nowEpochMillis) }
    }

    /**
     * 导出副本 (iOS `shareBackup`): copies the backup [name] in the backup folder, byte for byte, to [output].
     * Unlike [writeArchiveTo] it writes that very file, not a new archive of the current library.
     */
    internal suspend fun copyBackupTo(name: String, output: java.io.OutputStream) = withContext(Dispatchers.IO) {
        val directory = directoryStore.directory()
            ?: throw BackupFailure("备份文件夹不可用，请重新选择文件夹。")
        val source = directory.findFile(name)?.takeIf { it.isFile }
            ?: throw BackupFailure("这份备份已经不在当前文件夹里。")
        val input = context.contentResolver.openInputStream(source.uri)
            ?: throw BackupFailure("无法读取这份备份，请稍后重试。")
        input.use { it.copyTo(output) }
        output.flush()
    }

    private suspend fun writeArchive(
        zip: ZipOutputStream,
        scopes: Set<LibraryBackupScope>,
        nowEpochMillis: Long
    ) {
        val manifest = JSONObject()
            .put("format", ARCHIVE_FORMAT)
            .put("formatVersion", ARCHIVE_VERSION)
            .put("createdAt", nowEpochMillis)
            .put("appVersion", appVersionName())
            .put("scopes", JSONArray(scopes.map { it.name }))
            // Written whatever the scopes are: a reinstall needs the backup
            // regimen even when the user chose not to carry preferences over.
            .put("profile", profileJson())
        zip.writeJson(ENTRY_MANIFEST, manifest)

        if (LibraryBackupScope.LIBRARY in scopes) {
            val books = database.bookDao().allBooks()
            zip.writeJson(
                ENTRY_BOOKS,
                JSONObject()
                    .put("books", JSONArray(books.map(::bookJson)))
                    .apply {
                        // 2.10.0: optional; builds that do not know it ignore it.
                        val kept = screenshotComicsJson(books)
                        if (kept.length() > 0) put(KEY_SCREENSHOT_COMICS, kept)
                    }
            )
            books.forEach { book ->
                val publication = publicationStore.resolvePublication(book.publicationFileName)
                if (!publication.isFile) throw BackupFailure("书架中的「${book.title}」文件缺失，本次备份未生成。")
                if (PublicationIntegrity.capture(publication).sha256 != book.fingerprint) {
                    throw BackupFailure("《${book.title}》未通过校验，本次没有生成备份。已有备份已保留。")
                }
                zip.writeFile("$DIRECTORY_PUBLICATIONS${book.publicationFileName}", publication)
                book.coverFileName?.let { coverName ->
                    val cover = publicationStore.resolveCover(coverName)
                    if (cover.isFile) zip.writeFile("$DIRECTORY_COVERS$coverName", cover)
                }
            }
        }

        val links = database.sessionDao().restoreLinks().associate { it.key to it.value }
        val bookRefs = JSONArray(database.bookDao().allBooks().map { JSONObject().put("id", it.id).put("fingerprint", it.fingerprint) })
        if (LibraryBackupScope.READING in scopes) {
            val dao = database.readerRecordDao()
            zip.writeJson(
                ENTRY_READING,
                JSONObject()
                    .put("bookRefs", bookRefs)
                    .put("activity", JSONArray(database.bookDao().allBooks().map(::readingJson)))
                    .put("bookmarks", JSONArray(dao.allBookmarks().map(::bookmarkJson)))
                    .put("annotations", JSONArray(dao.allAnnotations().map { note ->
                        annotationJson(note).putOpt("noteSourceId", links["restore/note/" + note.id])
                    }))
            )
        }

        if (LibraryBackupScope.LEARNING in scopes) {
            val dao = database.learningDao()
            val favoriteRows = dao.allTranslationFavorites()
            val parts = sourceParts(database.sessionDao().lookupReceipts())
            val seen = sourceParts(database.sessionDao().seenReceipts())
            val encounterRows = dao.allEncounters()
            zip.writeJson(
                ENTRY_LEARNING,
                // 2.10.0: the learning-AI tables travel as optional arrays; an older reader ignores them.
                LearningAIBackup.putInto(
                    JSONObject()
                        .put("bookRefs", bookRefs).put("grammarNotes", JSONArray(dao.allGrammarNotes().map(GrammarNoteCodec::encode)))
                        .put("words", JSONArray(dao.allWords().filterNot { it.lookupKey.startsWith("demo|") }.map { word ->
                            wordJson(word).apply {
                                val confirmed = word.confirmedParts(parts[word.lookupKey])
                                if (confirmed.isNotEmpty()) {
                                    put("lookupParts", JSONObject(confirmed))
                                    links["restore/lookup/" + word.lookupKey]?.let { put("periods", JSONArray(it)) }
                                }
                            }
                        }))
                        .put("favorites", JSONArray(favoriteRows.map(::favoriteJson)))
                        .put("encounters", JSONArray(encounterRows.map { place ->
                            encounterJson(place).apply {
                                val confirmed = place.confirmedParts(seen[place.id])
                                if (confirmed.isNotEmpty()) {
                                    put("seenParts", JSONObject(confirmed))
                                    links["restore/seen/" + place.id]?.let { put("periods", JSONArray(it)) }
                                }
                            }
                        })),
                    database.learningAiDao(), database
                )
            )
            // Only the crops a record names; a name that is not a plain file name never reaches the archive.
            val store = learningMedia
            if (store != null) {
                (encounterRows.mapNotNull { it.cropFileName } + favoriteRows.mapNotNull { it.cropFileName })
                    .distinct()
                    .forEach { name ->
                        val file = store.file(name)?.takeIf { it.isFile } ?: return@forEach
                        zip.writeFile("$DIRECTORY_LEARNING_MEDIA$name", file)
                    }
            }
        }

        if (LibraryBackupScope.SETTINGS in scopes) {
            zip.writeJson(ENTRY_SETTINGS, settingsJson())
        }

        // 2.2.2: the comics' 改字, 误标 and directions, with the library or the
        // reading records. Its own versioned entry: older builds skip it.
        val states = comicStates
        if (states != null && (LibraryBackupScope.LIBRARY in scopes || LibraryBackupScope.READING in scopes)) {
            val records = database.bookDao().allBooks().mapNotNull { book ->
                states.backupState(book.id)?.let { state ->
                    ComicStateBackupRecord(
                        bookId = book.id.lowercase(),
                        fingerprint = book.fingerprint,
                        sourceFingerprint = book.sourceFingerprint.ifBlank { null },
                        title = book.title,
                        state = state
                    )
                }
            }
            if (records.isNotEmpty()) {
                zip.putNextEntry(ZipEntry(ComicStateBackup.ENTRY))
                zip.write(ComicStateBackup.encode(records, nowEpochMillis).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    /**
     * 截图成册 / 拍照导入 (2.10.0): each comic's kept record (page fingerprints,
     * bands, source), found again on restore by the book's content fingerprint.
     */
    private fun screenshotComicsJson(books: List<BookEntity>): JSONArray {
        val store = screenshotComics ?: return JSONArray()
        return JSONArray(books.mapNotNull { book ->
            store.record(book.id)?.let { record ->
                JSONObject()
                    .put("bookId", book.id.lowercase())
                    .put("fingerprint", book.fingerprint)
                    .put("record", record.toJson())
            }
        })
    }

    /**
     * Puts the archive's kept records beside the books they belong to (found
     * by fingerprint); a book that already has one here keeps its own, and a
     * record that cannot be read is left out without failing the restore.
     */
    private suspend fun restoreScreenshotComics(kept: JSONArray?): Int {
        if (kept == null) return 0
        val store = screenshotComics ?: return kept.length()
        var failures = 0
        for (index in 0 until kept.length()) {
            val item = kept.optJSONObject(index)
            val record = runCatching { ScreenshotComicRecord.fromJson(requireNotNull(item).getJSONObject("record")) }.getOrNull()
            val id = item?.optString("fingerprint")?.takeIf { it.isNotBlank() }?.let { database.bookDao().findByFingerprint(it)?.id }
            if (id == null || record == null || (store.record(id) == null && !store.save(id, record))) failures++
        }
        return failures
    }

    // MARK: - The regimen that travels with the archive

    private fun profileJson(): JSONObject {
        val folder = directoryStore.folder.value
        return backupProfileJson(
            LibraryBackupProfile(
                policy = policyStore.policy.value,
                // A label and a URI, never the grant itself.
                folderDisplayName = folder?.displayName,
                folderUri = folder?.treeUri?.toString()
            )
        )
    }

    /**
     * Continues backing up where the archive came from.
     *
     * Taking the folder over silently only works when this installation
     * already holds that grant. A folder from a previous installation or
     * another device has to be re-granted by the user, so it comes back as a
     * suggestion the backup centre can turn into a single confirmation.
     */
    private fun inheritFolder(
        profile: LibraryBackupProfile
    ): Triple<String?, Uri?, String?> {
        val raw = profile.folderUri ?: return Triple(null, null, null)
        val treeUri = runCatching { raw.toUri() }.getOrNull()
            ?: return Triple(null, null, null)
        val name = profile.folderDisplayName ?: treeUri.lastPathSegment ?: "备份文件夹"
        // Restoring a backup out of the folder already in use says nothing new.
        if (directoryStore.folder.value?.treeUri == treeUri) {
            return Triple(null, null, null)
        }
        directoryStore.adoptIfPermitted(treeUri)?.let {
            return Triple(it.displayName, null, null)
        }
        return Triple(null, treeUri, name)
    }

    // MARK: - Reading

    private fun readableCrop(file: File): Boolean {
        if (!file.isFile) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 640) {
                inSampleSize *= 2
            }
        }
        val decoded = BitmapFactory.decodeFile(file.path, options) ?: return false
        decoded.recycle()
        return true
    }

    private suspend fun readArchive(stream: InputStream, inheritDirectory: Boolean): RestoreResult {
        var manifestSeen = false
        var books = 0
        var bookmarks = 0
        var annotations = 0
        var words = 0
        var grammarNotes = 0
        var favorites = 0
        var encounterCount = 0
        var learningRows = 0
        var restoredSettings = false
        var skipped = 0
        var inheritedProfile: LibraryBackupProfile? = null
        var archiveCreatedAt = System.currentTimeMillis()

        // Publication bytes are staged first because a book row is worthless
        // without its file, and zip entries arrive in whatever order they were
        // written.
        val stagedFiles = mutableMapOf<String, File>()
        val stagedMedia = mutableMapOf<String, File>()
        val stagingDirectory = File(context.cacheDir, "backup-restore-${System.nanoTime()}")
        stagingDirectory.mkdirs()
        val createdFiles = mutableListOf<File>()
        var committed = false
        var comicStateText: String? = null
        var comicStateUnreadable = false
        var archiveBooks: List<BookEntity> = emptyList()
        var archiveScreenshotComics: JSONArray? = null

        try {
            var pendingReading: JSONObject? = null
            var pendingLearning: JSONObject? = null
            var pendingSettings: JSONObject? = null
            var pendingBooks: List<BookEntity> = emptyList()
            var pendingScreenshotComics: JSONArray? = null
            var pendingActivity: List<JSONObject> = emptyList()
            val entryNames = mutableSetOf<String>()
            ZipInputStream(stream.buffered()).use { zip ->
                var entry: ZipEntry? = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entryNames.add(name)) throw BackupFailure("备份中存在重复文件，未恢复任何数据。")
                    when {
                        name == ENTRY_MANIFEST -> {
                            val manifest = JSONObject(zip.readText())
                            if (manifest.optString("format") != ARCHIVE_FORMAT) {
                                throw BackupFailure("这个文件不是有效的 Jerreader 备份，或者已经损坏。")
                            }
                            if (manifest.optInt("formatVersion", 1) > ARCHIVE_VERSION) {
                                throw BackupFailure("这个备份来自更新版本的 Jerreader，请先升级 App。")
                            }
                            if (manifest.optInt("formatVersion", 1) < 1) {
                                throw BackupFailure("备份版本信息无效，未恢复任何数据。")
                            }
                            manifest.optLong("createdAt", 0L)
                                .takeIf { it > 0L }
                                ?.let { archiveCreatedAt = it }
                            inheritedProfile = parseBackupProfile(manifest)
                            manifestSeen = true
                        }

                        name == ENTRY_BOOKS -> {
                            val payload = JSONObject(zip.readText())
                            pendingBooks = payload
                                .optJSONArray("books")
                                .toObjectList()
                                .map(::bookEntity)
                            pendingScreenshotComics = payload.optJSONArray(KEY_SCREENSHOT_COMICS)
                        }

                        name == ENTRY_READING -> { pendingReading = JSONObject(zip.readText()) }
                        name == ENTRY_LEARNING -> { pendingLearning = JSONObject(zip.readText()) }
                        name == ENTRY_SETTINGS -> { pendingSettings = JSONObject(zip.readText()) }
                        // Optional (2.2.2): too large or unreadable is reported, never fatal.
                        name == ComicStateBackup.ENTRY -> {
                            comicStateText = runCatching { zip.readText(maxBytes = ComicStateBackup.MAX_BYTES) }.getOrNull()
                            comicStateUnreadable = comicStateText == null
                        }

                        name.startsWith(DIRECTORY_LEARNING_MEDIA) -> {
                            val mediaName = name.removePrefix(DIRECTORY_LEARNING_MEDIA)
                            requireArchiveFileName(mediaName)
                            val staged = File(stagingDirectory, "media-${stagedMedia.size}")
                            staged.outputStream().use { output -> zip.copyTo(output) }
                            stagedMedia[mediaName] = staged
                        }

                        name.startsWith(DIRECTORY_PUBLICATIONS) ||
                            name.startsWith(DIRECTORY_COVERS) -> {
                            val relativeName = name.removePrefix(DIRECTORY_PUBLICATIONS).removePrefix(DIRECTORY_COVERS)
                            requireArchiveFileName(relativeName)
                            val staged = File(stagingDirectory, "resource-${stagedFiles.size}")
                            staged.outputStream().use { output -> zip.copyTo(output) }
                            stagedFiles[name] = staged
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }

            if (!manifestSeen) {
                throw BackupFailure("这个文件不是有效的 Jerreader 备份，或者已经损坏。")
            }
            archiveBooks = pendingBooks
            archiveScreenshotComics = pendingScreenshotComics

            database.withTransaction {
                // Match the content before attaching any reader or learning record.
                val local = database.bookDao().allBooks()
                val byFingerprint = local.associateBy { it.fingerprint }
                val bookIdMap = mutableMapOf<String, String>()
                for (scope in listOfNotNull(pendingReading, pendingLearning)) {
                    for (ref in scope.optJSONArray("bookRefs").toObjectList()) {
                        val id = ref.getString("id")
                        val fingerprint = ref.getString("fingerprint")
                        val matched = byFingerprint[fingerprint]
                        if (matched != null) bookIdMap[id] = matched.id
                        else if (local.any { it.id == id }) throw BackupFailure("书籍标识冲突，未导入关联记录。")
                    }
                }
                for (book in pendingBooks) {
                    bookIdMap[book.id] = byFingerprint[book.fingerprint]?.id ?: book.id
                }
                fun mapped(bookId: String?) = bookId?.let { bookIdMap[it] ?: it }
                val origins = database.sessionDao().restoreLinks().associate { it.key to it.value }.toMutableMap()
                suspend fun link(key: String, value: String) {
                    if (origins.put(key, value) != value) database.sessionDao().save(LearningLink(key, value))
                }
                pendingReading?.let { payload ->
                    pendingActivity = payload.optJSONArray("activity").toObjectList()
                    val dao = database.readerRecordDao()
                    val bookmarkRows = payload.optJSONArray("bookmarks")
                        .toObjectList()
                        .map(::bookmarkEntity).map { row ->
                            val id = mapped(row.bookId)!!
                            val key = if (row.bookmarkKey.startsWith(row.bookId + "|") || row.bookmarkKey.startsWith(row.bookId + ":comic:"))
                                id + row.bookmarkKey.removePrefix(row.bookId) else row.bookmarkKey
                            row.copy(bookId = id, bookmarkKey = key)
                        }
                    val annotationJSON = payload.optJSONArray("annotations").toObjectList()
                    val annotationRows = annotationJSON.map(::annotationEntity).map { row ->
                            val id = mapped(row.bookId)!!
                            row.copy(bookId = id, annotationKey =
                                com.jerreader.android.reader.annotationKey(id, row.locatorJson, row.selectedText))
                        }
                    val insertedBookmarks = dao
                        .insertBookmarksIgnoringExisting(bookmarkRows)
                        .count { it >= 0 }
                    val books = annotationRows.mapTo(mutableSetOf()) { it.bookId }
                    val notes = if (books.isEmpty()) emptyList() else dao.allAnnotations()
                    val ids = notes.mapTo(mutableSetOf()) { it.id }
                    val atSelection = notes.filter { it.bookId in books }.associateBy {
                        com.jerreader.android.reader.annotationKey(it.bookId, it.locatorJson, it.selectedText)
                    }.toMutableMap()
                    var insertedAnnotations = 0
                    for ((index, row) in annotationRows.withIndex()) {
                        val source = annotationJSON[index].optStringOrNull("noteSourceId")?.takeIf { it.isNotBlank() } ?: row.id
                        val local = atSelection[row.annotationKey]
                        if (local == null) {
                            val note = if (row.id in ids) row.copy(id = java.util.UUID.randomUUID().toString()) else row
                            if (dao.insertAnnotationsIgnoringExisting(listOf(note)).single() < 0) continue
                            ids.add(note.id)
                            if (note.id != source) link("restore/note/" + note.id, source)
                            atSelection[row.annotationKey] = note
                        } else {
                            val dated = minOf(row.updatedAtEpochMillis, local.updatedAtEpochMillis) > 0
                            if (row.noteText.isBlank()) continue
                            // Keep independent notes intact, including when a merged backup is replayed.
                            val divider = "\n\n——\n\n"
                            val origin = "restore/note/" + local.id
                            val owner = origins[origin] ?: local.id
                            val saved = when {
                                local.noteText.isBlank() -> {
                                    if (owner != source) link(origin, source)
                                    local.copy(noteText = row.noteText, updatedAtEpochMillis = row.updatedAtEpochMillis)
                                }
                                owner != source || divider in local.noteText || divider in row.noteText -> {
                                    val versions = local.noteText.split(divider).toMutableList()
                                    for (text in row.noteText.split(divider)) if (text !in versions) versions.add(text)
                                    val joined = versions.joinToString(divider)
                                    if (joined == local.noteText) continue
                                    local.copy(noteText = joined)
                                }
                                dated && row.updatedAtEpochMillis > local.updatedAtEpochMillis ->
                                    local.copy(noteText = row.noteText, updatedAtEpochMillis = row.updatedAtEpochMillis)
                                !dated || row.updatedAtEpochMillis == local.updatedAtEpochMillis -> {
                                    // Unknown order: preserve both versions, without repeating either on replay.
                                    val a = "\n\n${local.noteText}\n\n"
                                    val b = "\n\n${row.noteText}\n\n"
                                    if (b in a) continue
                                    local.copy(noteText = if (a in b) row.noteText else local.noteText + "\n\n" + row.noteText)
                                }
                                else -> continue
                            }
                            dao.updateAnnotation(local.id, saved.noteText, local.color, saved.updatedAtEpochMillis)
                            atSelection[row.annotationKey] = saved
                        }
                        insertedAnnotations++
                    }
                    bookmarks = insertedBookmarks
                    annotations = insertedAnnotations
                    skipped += (bookmarkRows.size - insertedBookmarks) +
                        (annotationRows.size - insertedAnnotations)
                }
                pendingLearning?.let { payload ->
                    val dao = database.learningDao()
                    // A deleted book leaves its learning rows behind. If the same file was
                    // imported again, reconnect those rows before matching the archive.
                    val live = local.mapTo(hashSetOf()) { it.id }
                    val matches = byFingerprint.filterKeys { it.isNotBlank() }.values.mapTo(hashSetOf()) { it.id }
                    val moved = bookIdMap.filter { (old, target) ->
                        com.jerreader.shared.learning.LearningSessionRules.reconnect(old, target, old in live, target in matches)
                    }
                    if (moved.isNotEmpty()) LearningAIBackup.reconnectBooks(database, moved)
                    grammarNotes = dao.insertGrammarNotesIgnoringExisting(payload.optJSONArray("grammarNotes")
                        .toObjectList().map(GrammarNoteCodec::decode).map { it.copy(bookId = mapped(it.bookId)) }).count { it >= 0 }
                    val preferredStates = mutableSetOf<String>()
                    val protectedStates = mutableSetOf<String>()
                    fun review(key: String, local: String?, incoming: String?): String? {
                        val (data, newer) = WordReviewCodec.restored(local, incoming, ::mapped)
                        if (newer) preferredStates.add(key) else if (local != null) protectedStates.add(key)
                        return data
                    }
                    val ledger = database.sessionDao()
                    val parts = sourceParts(ledger.lookupReceipts())
                    val seen = sourceParts(ledger.seenReceipts()).toMutableMap()
                    suspend fun remember(prefix: String, owner: String, merged: Map<String, Int>, archive: Map<String, Int>) {
                        for ((id, n) in merged) if (id != owner) ledger.remember(LearningReceipt("$prefix:$id", n))
                        for ((id, n) in archive) if (id !in merged) {
                            val key = "$prefix:$id"
                            val prior = ledger.receipt(key)
                            if (n > (prior?.pending ?: 0)) ledger.remember(LearningReceipt(key, prior?.applied ?: 0, n))
                        }
                    }
                    suspend fun mergeCounts(key: String, local: Map<String, Int>, archive: Map<String, Int>,
                                            start: Long, end: Long, first: Long, last: Long,
                                            periods: JSONArray?): Map<String, Int> {
                        val stored = origins[key]?.let { runCatching { JSONArray(it) }.getOrNull() }
                        val a = LearningSessionRules.periods(stored?.ranges(), start, end, local.size)
                        val b = LearningSessionRules.periods(periods?.ranges(), first, last, archive.size)
                        val union = LearningSessionRules.unionPeriods(a + b)
                        val distinct = a.isNotEmpty() && b.isNotEmpty() && union.size == a.size + b.size
                        val joined = LearningSessionRules.mergeSources(local, archive, distinct)
                        if (joined.size > 1 && joined.keys.containsAll(archive.keys) && a.isNotEmpty() && b.isNotEmpty() &&
                            joined.values.sumOf { it.toLong() } <= Int.MAX_VALUE) {
                            link(key, JSONArray(union).toString())
                        }
                        return joined
                    }
                    suspend fun keepPeriods(key: String, raw: JSONArray?, first: Long, last: Long, sources: Int) {
                        if (sources <= 1 || raw == null) return
                        val periods = LearningSessionRules.periods(raw.ranges(), first, last, sources)
                        if (periods.size > 1) link(key, JSONArray(periods).toString())
                    }
                    val wordRows = payload.optJSONArray("words")
                        .toObjectList()
                        .map { json ->
                            val row = wordEntity(json)
                            val incoming = row.confirmedParts(json.parts("lookupParts"))
                            val source = row.createdAtEpochMillis.toString()
                            val archive = sources(source, row.lookupCount, incoming)
                            val prefix = "lookup:" + row.lookupKey
                            val existing = dao.word(row.lookupKey)
                            val data = review("word|" + row.lookupKey, existing?.reviewJson, row.reviewJson)
                            if (existing != null) {
                                var merged = existing.copy(reviewJson = data ?: existing.reviewJson)
                                // The earliest confirmed period is the implicit source on Android.
                                val owner = existing.createdAtEpochMillis.toString()
                                if (row.lookupCount > 0 && row.createdAtEpochMillis in 1..row.lastLookedUpAtEpochMillis &&
                                    (source == owner || (existing.isInHistory && row.isInHistory))) {
                                    val local = sources(owner, existing.lookupCount, existing.confirmedParts(parts[row.lookupKey]))
                                    val joined = mergeCounts("restore/lookup/" + row.lookupKey, local, archive,
                                        existing.createdAtEpochMillis, existing.lastLookedUpAtEpochMillis,
                                        row.createdAtEpochMillis, row.lastLookedUpAtEpochMillis, json.optJSONArray("periods"))
                                    val total = joined.values.sumOf { it.toLong() }
                                    if (total <= Int.MAX_VALUE) {
                                        val first = joined.keys.minOf { it.toLong() }
                                        remember(prefix, first.toString(), joined, archive)
                                        // Retain the receipt of an imported period even when it becomes the earliest.
                                        // confirmedParts excludes this implicit primary from exported contributions.
                                        if (first < existing.createdAtEpochMillis) {
                                            ledger.remember(LearningReceipt("$prefix:$first", joined.getValue(first.toString())))
                                        }
                                        if (archive.keys.any { it in joined }) merged = merged.copy(
                                            lookupCount = total.toInt(), createdAtEpochMillis = first,
                                            lastLookedUpAtEpochMillis = maxOf(existing.lastLookedUpAtEpochMillis, row.lastLookedUpAtEpochMillis))
                                    }
                                }
                                if (merged != existing) dao.upsertWord(merged)
                            } else {
                                remember(prefix, source, archive, archive)
                                keepPeriods("restore/lookup/" + row.lookupKey, json.optJSONArray("periods"),
                                    row.createdAtEpochMillis, row.lastLookedUpAtEpochMillis, archive.size)
                            }
                            row.copy(sourceBookId = mapped(row.sourceBookId), reviewJson = data)
                        }
                    val remapFavorites = mutableMapOf<String, String>()
                    val here = dao.allTranslationFavorites().associateBy { it.favoriteKey }.toMutableMap()
                    val favoriteRows = payload.optJSONArray("favorites").toObjectList().map(::favoriteEntity).map { old ->
                        val book = mapped(old.bookId)
                        val existing = here.values.firstOrNull { it.bookId == book && it.sourceLanguage == old.sourceLanguage &&
                            it.sourceText == old.sourceText && (it.sourceText.trim().length > 8 || it.pageIndex == old.pageIndex) }
                        val key = existing?.favoriteKey ?: if (old.favoriteKey !in here) old.favoriteKey else
                            com.jerreader.android.learning.LearningRecordRepository.cardKey(old.sourceText, old.sourceLanguage, book, old.pageIndex)
                        remapFavorites[old.favoriteKey] = key
                        val data = review("sentence|$key", existing?.reviewJson, old.reviewJson)
                        if (existing != null && data != existing.reviewJson && data != null) dao.updateFavoriteReview(key, data)
                        old.copy(bookId = book, favoriteKey = key, reviewJson = data).also { here[key] = it }
                    }
                    val archivedSeen = mutableMapOf<String, Map<String, Int>>()
                    val archivedPeriods = mutableMapOf<String, JSONArray>()
                    val encounterRows = payload.optJSONArray("encounters")
                        .toObjectList()
                        .map { json ->
                            val row = encounterEntity(json)
                            archivedSeen[row.id] = row.confirmedParts(json.parts("seenParts"))
                            json.optJSONArray("periods")?.let { archivedPeriods[row.id] = it }
                            row
                        }
                        .map {
                            val bookId = mapped(it.bookId)
                            it.copy(
                                bookId = bookId,
                                encounterKey = WordEncounterRules.key(it.lookupKey, bookId, it.pageIndex, it.sentence)
                            )
                        }
                    // A crop whose file the archive does not carry is dropped from its record.
                    fun withCrop(name: String?) = name?.takeIf { stagedMedia.containsKey(it) }
                    val checkedFavorites = favoriteRows.map { it.copy(cropFileName = withCrop(it.cropFileName)) }
                    val checkedEncounters = encounterRows.map { it.copy(cropFileName = withCrop(it.cropFileName)) }
                    val copied = mutableMapOf<String, String>()
                    fun restoreCrop(local: String?, name: String?): String? {
                        val source = stagedMedia[name ?: return local] ?: return local
                        val store = learningMedia ?: return local
                        val current = store.file(local)
                        if (current != null && (readableCrop(current) || !readableCrop(source))) return local
                        copied[name]?.let { return it }
                        var target = store.file(name) ?: return local
                        if (target.exists()) {
                            if (target.isFile && target.length() == source.length() &&
                                PublicationIntegrity.capture(target).sha256 == PublicationIntegrity.capture(source).sha256) return name
                            // Keep the original file intact, even if it is corrupt or referenced by another row.
                            target = store.file(java.util.UUID.randomUUID().toString() + ".jpg") ?: return local
                        }
                        target.parentFile?.mkdirs()
                        check(target.createNewFile())
                        createdFiles.add(target)
                        source.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
                        copied[name] = target.name
                        return target.name
                    }
                    val insertedWords = dao
                        .insertWordsIgnoringExisting(wordRows)
                        .count { it >= 0 }
                    val favoriteResults = dao.insertTranslationFavoritesIgnoringExisting(checkedFavorites)
                    val insertedFavorites = favoriteResults.count { it >= 0 }
                    checkedFavorites.forEachIndexed { i, incoming ->
                        if (incoming.cropFileName == null) return@forEachIndexed
                        val saved = dao.translationFavorite(incoming.favoriteKey) ?: return@forEachIndexed
                        val localName = if (favoriteResults[i] >= 0) null else saved.cropFileName
                        val crop = restoreCrop(localName, incoming.cropFileName)
                        if (crop != saved.cropFileName) dao.upsertTranslationFavorite(saved.copy(cropFileName = crop))
                    }
                    // The keys were worked out again for the ids the books have here; places that now
                    // share one key become one (counts added, times widened, empty fields filled), and
                    // one already in the database takes the archive's in the same way (spec 7.1.5).
                    var insertedEncounters = 0
                    checkedEncounters.distinctBy { it.id }.sortedBy { it.firstSeenAtEpochMillis }.forEach { incoming ->
                        val existing = dao.encounterByKey(incoming.encounterKey)
                        val count = incoming.seenCount.coerceAtLeast(1)
                        val archive = sources(incoming.id, count, archivedSeen[incoming.id].orEmpty())
                        if (existing == null) {
                            if (dao.insertEncountersIgnoringExisting(listOf(incoming.copy(seenCount = count))).first() >= 0) {
                                insertedEncounters++
                                remember("seen:" + incoming.id, incoming.id, archive, archive)
                                seen[incoming.id] = archive - incoming.id
                                keepPeriods("restore/seen/" + incoming.id, archivedPeriods[incoming.id],
                                    incoming.firstSeenAtEpochMillis, incoming.lastSeenAtEpochMillis, archive.size)
                            }
                        } else {
                            val prior = existing.confirmedParts(seen[existing.id]).toMutableMap()
                            // Legacy receipts were keyed only by the contributing encounter.
                            val legacy = "encounter:" + incoming.id
                            if (existing.id != incoming.id && incoming.id !in prior) {
                                val old = ledger.receipt(legacy)?.applied ?: 0
                                if (old in 1 until (existing.seenCount - prior.values.sum())) prior[incoming.id] = old
                            }
                            val local = sources(existing.id, existing.seenCount, prior)
                            val joined = mergeCounts("restore/seen/" + existing.id, local, archive,
                                existing.firstSeenAtEpochMillis, existing.lastSeenAtEpochMillis,
                                incoming.firstSeenAtEpochMillis, incoming.lastSeenAtEpochMillis, archivedPeriods[incoming.id])
                            val total = joined.values.sumOf { it.toLong() }
                            // A missing locator or translation can be filled even with unchanged counts.
                            var updated = mergeEncounters(existing, incoming)
                            if (total <= Int.MAX_VALUE) {
                                remember("seen:" + existing.id, existing.id, joined, archive)
                                seen[existing.id] = joined - existing.id
                                if (existing.id != incoming.id) joined[incoming.id]?.let { ledger.remember(LearningReceipt(legacy, it)) }
                                if (archive.keys.any { it in joined }) updated = updated.copy(seenCount = total.toInt(),
                                    firstSeenAtEpochMillis = minOf(existing.firstSeenAtEpochMillis, incoming.firstSeenAtEpochMillis),
                                    lastSeenAtEpochMillis = maxOf(existing.lastSeenAtEpochMillis, incoming.lastSeenAtEpochMillis))
                            }
                            if (updated != existing) {
                                dao.upsertEncounter(updated)
                                insertedEncounters++
                            }
                        }
                        // The same encounter can need an image even when its count is already complete.
                        if (incoming.cropFileName != null) {
                            val saved = dao.encounterByKey(incoming.encounterKey) ?: return@forEach
                            val crop = restoreCrop(existing?.cropFileName, incoming.cropFileName)
                            if (crop != saved.cropFileName) dao.upsertEncounter(saved.copy(cropFileName = crop))
                        }
                    }
                    // 2.10.0: the learning-AI arrays, when the archive has them (an older one has none).
                    val added = LearningAIBackup.restore(payload, database.learningAiDao(), remapFavorites, preferredStates, protectedStates, database, ::mapped)
                    learningRows = added.sentences + added.items + added.others
                    com.jerreader.android.learning.reconcileIndependent(database)
                    words = insertedWords
                    favorites = insertedFavorites
                    encounterCount = insertedEncounters
                    skipped += (wordRows.size - insertedWords) +
                        (favoriteRows.size - insertedFavorites) + maxOf(0, encounterRows.size - insertedEncounters)
                }
                if (pendingBooks.isNotEmpty()) {
                    val existing = database.bookDao().allBooks()
                    val restorable = mutableListOf<BookEntity>()
                    for (book in pendingBooks) {
                        requireArchiveFileName(book.publicationFileName)
                        book.coverFileName?.let(::requireArchiveFileName)
                        val source = stagedFiles["$DIRECTORY_PUBLICATIONS${book.publicationFileName}"]
                            ?: throw BackupFailure("备份缺少「${book.title}」的书籍文件，未恢复任何数据。")
                        val current = byFingerprint[book.fingerprint] ?: existing.firstOrNull { it.id == book.id ||
                            (book.sourceFingerprint.isNotBlank() && it.sourceFingerprint == book.sourceFingerprint) }
                        if (current != null && current.fingerprint != book.fingerprint) {
                            throw BackupFailure("备份中的书籍标识与本机文件冲突，未覆盖现有书籍。")
                        }
                        val targetBook = current ?: book
                        requireArchiveFileName(targetBook.publicationFileName)
                        targetBook.coverFileName?.let(::requireArchiveFileName)
                        val target = publicationStore.resolvePublication(targetBook.publicationFileName)
                        // Keep the original shelf row and its annotations. Never write
                        // over an existing input, even when its integrity check fails.
                        val damaged = current != null && target.isFile &&
                            (target.lastModified() != current.publicationLastModified ||
                                PublicationIntegrity.capture(target).sha256 != current.fingerprint)
                        if (!target.exists() || damaged) {
                            if (PublicationIntegrity.capture(source).sha256 != book.fingerprint) {
                                throw BackupFailure("备份中的书籍摘要不一致，未恢复任何数据。")
                            }
                            target.parentFile?.mkdirs()
                            val destination = if (damaged) publicationStore.resolvePublication(
                                "${java.util.UUID.randomUUID()}.${target.extension}"
                            ) else target
                            check(destination.createNewFile()) { "恢复目标已存在。" }
                            createdFiles.add(destination)
                            source.inputStream().use { input -> destination.outputStream().use { input.copyTo(it) } }
                            check(destination.setLastModified(targetBook.publicationLastModified))
                            check(destination.setReadOnly()) { "无法将恢复的书籍设为只读。" }
                            if (damaged) {
                                check(database.bookDao().replacePublication(
                                    targetBook.id, targetBook.publicationFileName, destination.name,
                                    targetBook.fingerprint, destination.length(), destination.lastModified(),
                                    targetBook.locatorJson, targetBook.lastReadProgress
                                ) == 1) { "书架记录已更改，请重新恢复。" }
                            }
                        } else if (current == null && PublicationIntegrity.capture(target).sha256 != book.fingerprint) {
                            throw BackupFailure("目标书籍文件已经存在，未覆盖本机文件。")
                        }
                        val coverName = targetBook.coverFileName
                        val coverSource = book.coverFileName?.let { stagedFiles["$DIRECTORY_COVERS$it"] }
                        if (coverName != null && coverSource != null) {
                            val targetCover = publicationStore.resolveCover(coverName)
                            if (!targetCover.exists()) {
                                targetCover.parentFile?.mkdirs()
                                createdFiles.add(targetCover)
                                coverSource.copyTo(targetCover, overwrite = false)
                            }
                        }
                        if (current == null) restorable.add(book)
                    }
                    val inserted = database.bookDao()
                        .insertIgnoringExisting(restorable)
                        .count { it >= 0 }
                    books = inserted
                    skipped += pendingBooks.size - inserted
                }
                // Older full backups kept location, layout and lifetime totals only in books.json.
                // Preserve local progress independently of the daily max merge, in the same transaction.
                val updated = mutableSetOf<String>()
                val bookDao = database.bookDao()
                suspend fun restoreReading(item: JSONObject) {
                    val book = bookDao.findByFingerprint(item.getString("fingerprint")) ?: return
                    val current = ReadingActivity.decode(book.activityJson).days
                    val saved = ReadingActivity.decode(item.optStringOrNull("activityJson")).days
                    val merged = (current.keys + saved.keys).associateWith { day ->
                        ReadingDay(maxOf(current[day]?.seconds ?: 0.0, saved[day]?.seconds ?: 0.0),
                            maxOf(current[day]?.queries ?: 0, saved[day]?.queries ?: 0))
                    }
                    val daily = merged.values.fold(0.0) { sum, day ->
                        (sum + day.seconds).takeIf { it.isFinite() } ?: sum
                    }
                    val total = maxOf(book.totalReadingSeconds, daily, item.optDouble("totalReadingSeconds", 0.0)
                        .takeIf { it.isFinite() } ?: 0.0)
                    val opened = item.optLong("lastOpenedAtEpochMillis").takeIf { it > 0 }
                    val newer = (opened ?: 0) > (book.lastOpenedAtEpochMillis ?: 0)
                    val locator = item.optStringOrNull("locatorJson")?.takeIf { it.isNotBlank() &&
                        (book.locatorJson.isNullOrBlank() || newer) }
                    val layout = item.optStringOrNull("preferencesJson")?.takeIf { it.isNotBlank() &&
                        (book.preferencesJson.isNullOrBlank() || newer) }
                    if (merged == current && total == book.totalReadingSeconds && locator == null && layout == null) return
                    val progress = if (locator == null) book.lastReadProgress else
                        item.optDouble("lastReadProgress", book.lastReadProgress).coerceIn(0.0, 1.0)
                    bookDao.restoreReading(book.id, if (merged == current) book.activityJson else ReadingActivity(merged).encode(),
                        total, locator ?: book.locatorJson, progress,
                        if (locator != null && newer) opened else book.lastOpenedAtEpochMillis, layout ?: book.preferencesJson)
                    if (book.fingerprint in byFingerprint) updated.add(book.fingerprint)
                }
                for (book in pendingBooks) {
                    if (book.fingerprint !in byFingerprint) continue
                    val row = if (pendingReading != null) readingJson(book) else JSONObject()
                        .put("fingerprint", book.fingerprint).put("activityJson", book.activityJson)
                        .put("totalReadingSeconds", book.totalReadingSeconds)
                    restoreReading(row)
                }
                for (item in pendingActivity) restoreReading(item)
                books += updated.size
                skipped -= pendingBooks.count { it.fingerprint in updated }
                pendingSettings?.let { applySettings(it); restoredSettings = true }
            }
            committed = true
        } finally {
            if (!committed) createdFiles.forEach { it.setWritable(true); it.delete() }
            stagingDirectory.deleteRecursively()
        }

        // After the books are in, so each record finds its book; a bad record
        // is reported and skipped, never failing the restore.
        val comicReport = restoreComicStates(comicStateText, comicStateUnreadable, archiveBooks)
        val screenshotFailures = restoreScreenshotComics(archiveScreenshotComics)

        // Applied only once the payload is in: a restore that threw halfway
        // must not leave the user with someone else's backup schedule.
        val profile = inheritedProfile
        var adoptedFolderName: String? = null
        var suggestedFolderUri: Uri? = null
        var suggestedFolderName: String? = null
        if (profile != null) {
            policyStore.applyInherited(profile, archiveCreatedAt)
            if (inheritDirectory) {
                val (adopted, suggestedUri, suggestedName) = inheritFolder(profile)
                adoptedFolderName = adopted
                suggestedFolderUri = suggestedUri
                suggestedFolderName = suggestedName
            }
        }

        return RestoreResult(
            grammarNotes = grammarNotes,
            books = books,
            bookmarks = bookmarks,
            annotations = annotations,
            words = words,
            translationFavorites = favorites,
            restoredSettings = restoredSettings,
            skippedExisting = skipped,
            inheritedProfile = profile,
            adoptedFolderName = adoptedFolderName,
            suggestedFolderUri = suggestedFolderUri,
            suggestedFolderName = suggestedFolderName,
            comicStates = comicReport,
            screenshotFailures = screenshotFailures,
            encounters = encounterCount,
            learningRows = learningRows
        )
    }

    /**
     * Merges the archive's comic records into the books they belong to,
     * found by content fingerprint (so a book restored under a new ID, or one
     * already here, gets its own records and a namesake does not).
     */
    private suspend fun restoreComicStates(
        text: String?,
        unreadable: Boolean,
        archiveBooks: List<BookEntity>
    ): ComicStateRestoreReport {
        val store = comicStates ?: return ComicStateRestoreReport()
        if (unreadable) return ComicStateRestoreReport(present = true, skipped = listOf("漫画记录无法读取"))
        val payload = text ?: return ComicStateRestoreReport()
        val decoded = ComicStateBackup.decode(payload)
        val dao = database.bookDao()
        val localIds = decoded.records.associateWith { record ->
            (dao.findByFingerprint(record.fingerprint)
                ?: record.sourceFingerprint?.let { dao.findBySourceFingerprint(it) })?.id
        }
        val archiveFingerprints = archiveBooks.associate { it.id.lowercase() to it.fingerprint }
        return ComicStateBackup.restore(decoded, archiveFingerprints, store) { localIds[it] }
    }

    // MARK: - Settings, minus every secret

    private fun settingsJson(): JSONObject {
        val app = appSettings.preferences.value
        val appearance = app.defaultReaderAppearance
        return JSONObject()
            .put("theme", app.theme.storageValue)
            .put("showReadingProgress", app.showReadingProgress)
            .put("topBarTransparency", app.topBarTransparency.toDouble())
            .put("bottomBarTransparency", app.bottomBarTransparency.toDouble())
            .put("japaneseFuriganaEnabled", app.japaneseFuriganaEnabled)
            .put("immersiveReading", app.immersiveReading)
            .put("layoutMode", app.layoutMode.storageValue)
            .put("growthEnabled", app.growthEnabled)
            .put("applyReaderDefaultsToExistingBooks", app.applyReaderDefaultsToExistingBooks)
            .put("verticalMargins", app.verticalMargins.toDouble())
            .put("appearanceMode", app.appearanceMode.storageValue)
            .put("backdropGlow", app.backdropGlow)
            .put("aiActionBarHidden", app.aiActionBarHidden)
            .put(
                "readerAppearance",
                JSONObject()
                    .put("fontScale", appearance.fontScale)
                    .put("theme", appearance.theme.name)
                    .put("scroll", appearance.scroll)
                    .put("font", appearance.font.name)
                    .put("lineHeight", appearance.lineHeight)
                    .put("paragraphSpacing", appearance.paragraphSpacing)
                    .put("pageMargins", appearance.pageMargins)
                    .put("orientation", appearance.orientation.name)
                    .put("customBackgroundHex", appearance.customBackgroundHex)
                    .put("customSelectionColorHex", appearance.customSelectionColorHex)
                    .put("pdfPaperModeEnabled", appearance.pdfPaperModeEnabled)
            )
            // Providers, addresses and models travel; API keys and the proxy
            // credential stay in the keystore on this device.
            .put("translation", translationSettings.backupJson())
            .also { learningAISettings?.backupInto(it) }
    }

    private fun applySettings(payload: JSONObject) {
        appSettings.restoreFromBackup(payload)
        payload.optJSONObject("translation")?.let(translationSettings::restoreFromBackup)
        learningAISettings?.restoreFromBackup(payload)
    }

    // MARK: - Archive listing

    private fun listBackups(directory: DocumentFile): List<LibraryBackupArchiveInfo> =
        directory.listFiles()
            .filter { it.isFile && it.name?.endsWith(ARCHIVE_SUFFIX) == true }
            .mapNotNull {
                inspectBackupArchive(it.uri, it.name.orEmpty(), it.lastModified(), it.length())
            }
            .sortedByDescending { it.createdAtEpochMillis }

    /** Read the first-entry manifest, which all Jerreader writers emit first.
     * File providers can replace mtimes when a backup is copied or downloaded;
     * use its recorded creation date to choose the newest backup. The restore
     * path still checks the entire ZIP and payload before changing the library.
     */
    internal fun inspectBackupArchive(source: Uri, name: String, lastModified: Long, size: Long): LibraryBackupArchiveInfo? =
        runCatching {
            context.contentResolver.openInputStream(source)?.use { stream ->
                ZipInputStream(stream.buffered()).use archive@{ zip ->
                    if (zip.nextEntry?.name != ENTRY_MANIFEST) return@archive null
                    val manifest = JSONObject(zip.readText(maxBytes = 2 * 1024 * 1024))
                    zip.closeEntry()
                    if (manifest.optString("format") != ARCHIVE_FORMAT ||
                        manifest.optInt("formatVersion", 1) !in 1..ARCHIVE_VERSION) return@archive null
                    val held = manifest.optJSONArray("scopes")
                    LibraryBackupArchiveInfo(
                        name, manifest.optLong("createdAt", lastModified).takeIf { it > 0 } ?: lastModified, size,
                        LibraryBackupScope.entries.filter { scope ->
                            (0 until (held?.length() ?: 0)).any { held?.optString(it) == scope.name }
                        }.toSet()
                    )
                }
            }
        }.getOrNull()

    private fun appVersionName(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty()

    companion object {
        /** iOS `<kind>-yyyyMMdd-HHmmss-XXXXXX`, with this app's own suffix. */
        fun archiveName(prefix: String, epochMillis: Long): String {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(java.util.Date(epochMillis))
            val tag = java.util.UUID.randomUUID().toString().take(6).uppercase()
            return "$prefix-$stamp-$tag$ARCHIVE_SUFFIX"
        }

        private const val ARCHIVE_FORMAT = "jerreader.backup"
        private const val ARCHIVE_VERSION = 1
        private const val ARCHIVE_SUFFIX = ".jerbackup.zip"
        private const val ENTRY_MANIFEST = "manifest.json"
        private const val ENTRY_BOOKS = "library/books.json"
        /** Optional key of [ENTRY_BOOKS] (2.10.0): the kept records of 截图成册 / 拍照导入 comics. */
        private const val KEY_SCREENSHOT_COMICS = "screenshotComics"
        private const val ENTRY_READING = "reading/records.json"
        private const val ENTRY_LEARNING = "learning/records.json"
        private const val ENTRY_SETTINGS = "settings/preferences.json"
        private const val DIRECTORY_PUBLICATIONS = "library/publications/"
        private const val DIRECTORY_COVERS = "library/covers/"
        private const val DIRECTORY_LEARNING_MEDIA = "learning/media/"
    }
}

// MARK: - The regimen that travels with the archive

internal fun backupProfileJson(profile: LibraryBackupProfile): JSONObject {
    val policy = profile.policy
    return JSONObject()
        .put("automaticEnabled", policy.automaticEnabled)
        .put("intervalDays", policy.intervalDays)
        .put("retentionDays", policy.retentionDays)
        .put("maximumBackupCount", policy.maximumBackupCount)
        .put("maximumTotalBytes", policy.maximumTotalBytes)
        .put("automaticScopes", JSONArray(policy.automaticScopes.map { it.name }))
        .put("folderDisplayName", profile.folderDisplayName)
        .put("folderUri", profile.folderUri)
}

/**
 * Reads the regimen out of a manifest, or null for archives written before
 * archives carried one. Anything this build cannot honour — a scope name it
 * does not know, an interval it no longer offers — falls back rather than
 * landing in the pickers as a row nothing can select.
 */
internal fun parseBackupProfile(manifest: JSONObject): LibraryBackupProfile? {
    val json = manifest.optJSONObject("profile") ?: return null
    val default = LibraryBackupPolicy()
    val scopes = json.optJSONArray("automaticScopes")
        ?.let { array -> (0 until array.length()).mapNotNull { array.optString(it) } }
        ?.mapNotNull { name -> LibraryBackupScope.entries.firstOrNull { it.name == name } }
        ?.toSet()
        .orEmpty()
    return LibraryBackupProfile(
        policy = LibraryBackupPolicy(
            automaticEnabled = json.optBoolean("automaticEnabled", default.automaticEnabled),
            intervalDays = json.optInt("intervalDays", default.intervalDays),
            retentionDays = json.optInt("retentionDays", default.retentionDays),
            maximumBackupCount = json.optInt("maximumBackupCount", default.maximumBackupCount),
            maximumTotalBytes = json.optLong("maximumTotalBytes", default.maximumTotalBytes),
            automaticScopes = scopes.ifEmpty { default.automaticScopes }
        ),
        folderDisplayName = json.optStringOrNull("folderDisplayName"),
        folderUri = json.optStringOrNull("folderUri")
    ).normalized()
}

// MARK: - Row mapping

private fun readingJson(book: BookEntity) = JSONObject()
    .put("fingerprint", book.fingerprint)
    .put("activityJson", book.activityJson)
    .put("totalReadingSeconds", book.totalReadingSeconds)
    .put("lastOpenedAtEpochMillis", book.lastOpenedAtEpochMillis)
    .put("locatorJson", book.locatorJson)
    .put("lastReadProgress", book.lastReadProgress)
    .put("preferencesJson", book.preferencesJson)

private fun bookJson(book: BookEntity) = JSONObject()
    .put("activityJson", book.activityJson)
    .put("id", book.id)
    .put("title", book.title)
    .put("author", book.author)
    .put("language", book.language)
    .put("publicationFileName", book.publicationFileName)
    .put("coverFileName", book.coverFileName)
    .put("fingerprint", book.fingerprint)
    .put("fileSize", book.fileSize)
    .put("publicationLastModified", book.publicationLastModified)
    .put("importedAtEpochMillis", book.importedAtEpochMillis)
    .put("lastOpenedAtEpochMillis", book.lastOpenedAtEpochMillis)
    .put("locatorJson", book.locatorJson)
    .put("preferencesJson", book.preferencesJson)
    .put("sourceFormat", book.sourceFormat)
    .put("sourceFingerprint", book.sourceFingerprint)
    .put("lastReadProgress", book.lastReadProgress)
    .put("totalReadingSeconds", book.totalReadingSeconds)
    .put("category", book.category)
    .put("series", book.series)
    .put("tagsText", book.tagsText)

private fun bookEntity(json: JSONObject) = BookEntity(
    activityJson = json.optStringOrNull("activityJson"),
    id = json.getString("id"),
    title = json.optString("title"),
    author = json.optStringOrNull("author"),
    language = json.optStringOrNull("language"),
    publicationFileName = json.optString("publicationFileName"),
    coverFileName = json.optStringOrNull("coverFileName"),
    fingerprint = json.optString("fingerprint"),
    fileSize = json.optLong("fileSize"),
    publicationLastModified = json.optLong("publicationLastModified"),
    importedAtEpochMillis = json.optLong("importedAtEpochMillis"),
    lastOpenedAtEpochMillis = if (json.isNull("lastOpenedAtEpochMillis")) {
        null
    } else {
        json.optLong("lastOpenedAtEpochMillis")
    },
    locatorJson = json.optStringOrNull("locatorJson"),
    preferencesJson = json.optStringOrNull("preferencesJson"),
    sourceFormat = json.optString("sourceFormat", "epub"),
    sourceFingerprint = json.optString("sourceFingerprint").ifBlank { json.optString("fingerprint") },
    lastReadProgress = json.optDouble("lastReadProgress", 0.0),
    totalReadingSeconds = json.optDouble("totalReadingSeconds", 0.0),
    category = json.optString("category"),
    series = json.optString("series"),
    tagsText = json.optString("tagsText")
)

private fun bookmarkJson(record: ReadingBookmarkEntity) = JSONObject()
    .put("id", record.id)
    .put("bookmarkKey", record.bookmarkKey)
    .put("bookId", record.bookId)
    .put("bookTitle", record.bookTitle)
    .put("locatorJson", record.locatorJson)
    .put("chapterTitle", record.chapterTitle)
    .put("excerpt", record.excerpt)
    .put("progress", record.progress)
    .put("createdAtEpochMillis", record.createdAtEpochMillis)

private fun bookmarkEntity(json: JSONObject) = ReadingBookmarkEntity(
    id = json.getString("id"),
    bookmarkKey = json.optString("bookmarkKey"),
    bookId = json.optString("bookId"),
    bookTitle = json.optString("bookTitle"),
    locatorJson = json.optString("locatorJson"),
    chapterTitle = json.optString("chapterTitle"),
    excerpt = json.optStringOrNull("excerpt"),
    progress = json.optDouble("progress", 0.0),
    createdAtEpochMillis = json.optLong("createdAtEpochMillis")
)

private fun annotationJson(record: ReadingAnnotationEntity) = JSONObject()
    .put("id", record.id)
    .put("annotationKey", record.annotationKey)
    .put("bookId", record.bookId)
    .put("bookTitle", record.bookTitle)
    .put("locatorJson", record.locatorJson)
    .put("selectedText", record.selectedText)
    .put("noteText", record.noteText)
    .put("color", record.color)
    .put("chapterTitle", record.chapterTitle)
    .put("progress", record.progress)
    .put("createdAtEpochMillis", record.createdAtEpochMillis)
    .put("updatedAtEpochMillis", record.updatedAtEpochMillis)
    .put("geometryJson", record.geometryJson)

private fun annotationEntity(json: JSONObject) = ReadingAnnotationEntity(
    id = json.getString("id"),
    annotationKey = json.optString("annotationKey"),
    bookId = json.optString("bookId"),
    bookTitle = json.optString("bookTitle"),
    locatorJson = json.optString("locatorJson"),
    selectedText = json.optString("selectedText"),
    noteText = json.optString("noteText"),
    color = json.optString("color"),
    chapterTitle = json.optString("chapterTitle"),
    progress = json.optDouble("progress", 0.0),
    createdAtEpochMillis = json.optLong("createdAtEpochMillis"),
    updatedAtEpochMillis = json.optLong("updatedAtEpochMillis"),
    geometryJson = json.optStringOrNull("geometryJson")
)

// Receipts for other periods are optional in backups. Keep the earliest period implicit.
private fun sourceParts(rows: List<LearningReceipt>) =
    rows.groupBy { it.key.substringAfter(':').substringBeforeLast(':') }
        .mapValues { (_, values) -> values.associate { it.key.substringAfterLast(':') to it.applied } }

private fun JSONArray.ranges(): List<List<Long>>? = runCatching {
    List(length()) { i ->
        val row = getJSONArray(i)
        require(row.length() == 2)
        listOf(row.getLong(0), row.getLong(1))
    }
}.getOrNull()

private fun JSONObject.parts(name: String) = optJSONObject(name)?.let { obj ->
    obj.keys().asSequence().associateWith { obj.optInt(it) }
}

private fun WordEncounterEntity.confirmedParts(parts: Map<String, Int>?): Map<String, Int> =
    parts?.takeIf { map -> map.all { (k, n) -> k.isNotBlank() && ':' !in k && k != id && n > 0 } &&
        map.values.sumOf { it.toLong() } < seenCount }.orEmpty()

private fun sources(owner: String, count: Int, parts: Map<String, Int>) = parts + (owner to (count - parts.values.sum()))

private fun WordLookupEntity.confirmedParts(parts: Map<String, Int>?): Map<String, Int> {
    val confirmed = parts.orEmpty().filterKeys {
        val start = it.toLongOrNull()
        start != null && start.toString() == it && start > createdAtEpochMillis && start <= lastLookedUpAtEpochMillis
    }
    return if (confirmed.values.all { it > 0 } && confirmed.values.sumOf { it.toLong() } < lookupCount)
        confirmed else emptyMap()
}

private fun wordJson(record: WordLookupEntity) = JSONObject()
    .put("lookupKey", record.lookupKey)
    .put("surfaceForm", record.surfaceForm)
    .put("lemma", record.lemma)
    .put("reading", record.reading)
    .put("language", record.language)
    .put("partOfSpeech", record.partOfSpeech)
    .put("definitionsText", record.definitionsText)
    .put("inflectionNote", record.inflectionNote)
    .put("usageNote", record.usageNote)
    .put("aiAnalysis", record.aiAnalysis)
    .put("aiProviderIdentifier", record.aiProviderIdentifier)
    .put("sentenceContext", record.sentenceContext)
    .put("sourceBookId", record.sourceBookId)
    .put("sourceBookTitle", record.sourceBookTitle)
    .put("providerIdentifier", record.providerIdentifier)
    .put("lookupCount", record.lookupCount)
    .put("createdAtEpochMillis", record.createdAtEpochMillis)
    .put("lastLookedUpAtEpochMillis", record.lastLookedUpAtEpochMillis)
    .put("isFavorite", record.isFavorite)
    .put("isInHistory", record.isInHistory)
    .put("reviewJson", record.reviewJson)

private fun wordEntity(json: JSONObject) = WordLookupEntity(
    lookupKey = json.getString("lookupKey"),
    surfaceForm = json.optString("surfaceForm"),
    lemma = json.optStringOrNull("lemma"),
    reading = json.optStringOrNull("reading"),
    language = json.optString("language"),
    partOfSpeech = json.optStringOrNull("partOfSpeech"),
    definitionsText = json.optString("definitionsText"),
    inflectionNote = json.optStringOrNull("inflectionNote"),
    usageNote = json.optStringOrNull("usageNote"),
    aiAnalysis = json.optStringOrNull("aiAnalysis"),
    aiProviderIdentifier = json.optStringOrNull("aiProviderIdentifier"),
    sentenceContext = json.optStringOrNull("sentenceContext"),
    sourceBookId = json.optStringOrNull("sourceBookId"),
    sourceBookTitle = json.optStringOrNull("sourceBookTitle"),
    providerIdentifier = json.optString("providerIdentifier"),
    lookupCount = json.optInt("lookupCount", 1),
    createdAtEpochMillis = json.optLong("createdAtEpochMillis"),
    lastLookedUpAtEpochMillis = json.optLong("lastLookedUpAtEpochMillis"),
    isFavorite = json.optBoolean("isFavorite"),
    isInHistory = json.optBoolean("isInHistory", true),
    reviewJson = json.optStringOrNull("reviewJson")
)

private fun favoriteJson(record: TranslationFavoriteEntity) = JSONObject()
    .put("practiceJson", record.practiceJson)
    .put("favoriteKey", record.favoriteKey)
    .put("sourceText", record.sourceText)
    .put("translatedText", record.translatedText)
    .put("sourceLanguage", record.sourceLanguage)
    .put("targetLanguage", record.targetLanguage)
    .put("providerIdentifier", record.providerIdentifier)
    .put("bookId", record.bookId)
    .put("bookTitle", record.bookTitle)
    .put("locatorJson", record.locatorJson)
    .put("createdAtEpochMillis", record.createdAtEpochMillis)
    .put("updatedAtEpochMillis", record.updatedAtEpochMillis)
    .put("reviewJson", record.reviewJson)
    .put("sourceKind", record.sourceKind)
    .put("pageIndex", record.pageIndex)
    .put("regionJson", record.regionJson)
    .put("cropFileName", record.cropFileName)

private fun encounterJson(record: WordEncounterEntity) = JSONObject()
    .put("id", record.id)
    .put("encounterKey", record.encounterKey)
    .put("lookupKey", record.lookupKey)
    .put("bookId", record.bookId)
    .put("bookTitle", record.bookTitle)
    .put("sourceKind", record.sourceKind)
    .put("isSoundEffect", record.isSoundEffect)
    .put("surface", record.surface)
    .put("sentence", record.sentence)
    .put("translation", record.translation)
    .put("locatorJson", record.locatorJson)
    .put("pageIndex", record.pageIndex)
    .put("regionJson", record.regionJson)
    .put("cropFileName", record.cropFileName)
    .put("firstSeenAtEpochMillis", record.firstSeenAtEpochMillis)
    .put("lastSeenAtEpochMillis", record.lastSeenAtEpochMillis)
    .put("seenCount", record.seenCount)

/** Counts and crops are reconciled separately from missing descriptive fields. */
private fun mergeEncounters(a: WordEncounterEntity, b: WordEncounterEntity) = a.copy(
    bookTitle = a.bookTitle?.takeUnless { it.isBlank() } ?: b.bookTitle,
    isSoundEffect = a.isSoundEffect || b.isSoundEffect,
    surface = a.surface?.takeUnless { it.isBlank() } ?: b.surface,
    sentence = a.sentence ?: b.sentence,
    translation = a.translation?.takeUnless { it.isBlank() } ?: b.translation,
    locatorJson = a.locatorJson?.takeUnless { it.isBlank() } ?: b.locatorJson,
    regionJson = a.regionJson?.takeUnless { it.isBlank() } ?: b.regionJson
)

private fun encounterEntity(json: JSONObject) = WordEncounterEntity(
    id = json.getString("id"),
    encounterKey = json.optString("encounterKey"),
    lookupKey = json.getString("lookupKey"),
    bookId = json.optStringOrNull("bookId"),
    bookTitle = json.optStringOrNull("bookTitle"),
    sourceKind = json.optStringOrNull("sourceKind") ?: "book",
    isSoundEffect = json.optBoolean("isSoundEffect"),
    surface = json.optStringOrNull("surface"),
    sentence = json.optStringOrNull("sentence"),
    translation = json.optStringOrNull("translation"),
    locatorJson = json.optStringOrNull("locatorJson"),
    pageIndex = if (json.isNull("pageIndex") || !json.has("pageIndex")) null else json.optInt("pageIndex"),
    regionJson = json.optStringOrNull("regionJson"),
    cropFileName = json.optStringOrNull("cropFileName"),
    firstSeenAtEpochMillis = json.optLong("firstSeenAtEpochMillis"),
    lastSeenAtEpochMillis = json.optLong("lastSeenAtEpochMillis"),
    seenCount = json.optInt("seenCount", 1)
)

private fun favoriteEntity(json: JSONObject) = TranslationFavoriteEntity(
    practiceJson = json.optStringOrNull("practiceJson"),
    favoriteKey = json.getString("favoriteKey"),
    sourceText = json.optString("sourceText"),
    translatedText = json.optString("translatedText"),
    sourceLanguage = json.optString("sourceLanguage"),
    targetLanguage = json.optString("targetLanguage"),
    providerIdentifier = json.optString("providerIdentifier"),
    bookId = json.optStringOrNull("bookId"),
    bookTitle = json.optStringOrNull("bookTitle"),
    locatorJson = json.optStringOrNull("locatorJson"),
    createdAtEpochMillis = json.optLong("createdAtEpochMillis"),
    updatedAtEpochMillis = json.optLong("updatedAtEpochMillis"),
    reviewJson = json.optStringOrNull("reviewJson"),
    sourceKind = json.optStringOrNull("sourceKind") ?: "book",
    pageIndex = if (json.isNull("pageIndex") || !json.has("pageIndex")) null else json.optInt("pageIndex"),
    regionJson = json.optStringOrNull("regionJson"),
    cropFileName = json.optStringOrNull("cropFileName")
)

// MARK: - Small helpers

private fun JSONObject.optStringOrNull(name: String): String? =
    if (isNull(name)) null else optString(name).takeIf(String::isNotEmpty)

private fun JSONArray?.toObjectList(): List<JSONObject> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull(::optJSONObject)
}

private fun ZipOutputStream.writeJson(name: String, payload: JSONObject) {
    putNextEntry(ZipEntry(name))
    write(payload.toString().toByteArray(Charsets.UTF_8))
    closeEntry()
}

private fun ZipOutputStream.writeFile(name: String, file: File) {
    putNextEntry(ZipEntry(name))
    file.inputStream().use { input -> input.copyTo(this) }
    closeEntry()
}

private fun ZipInputStream.readText(maxBytes: Int = Int.MAX_VALUE): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (output.size().toLong() + count > maxBytes) throw BackupFailure("备份中的数据超出可读取范围。")
        output.write(buffer, 0, count)
    }
    return output.toString(Charsets.UTF_8.name())
}
