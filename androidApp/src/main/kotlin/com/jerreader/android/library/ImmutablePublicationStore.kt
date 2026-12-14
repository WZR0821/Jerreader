package com.jerreader.android.library

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.jerreader.shared.domain.BookFormat
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class StagedPublication(
    val displayName: String,
    val file: File,
    val snapshot: PublicationSnapshot
)

data class StoredPublication(
    val fileName: String,
    val snapshot: PublicationSnapshot
)

data class StagedDeletion(
    val directory: File,
    val publicationFileName: String?,
    val coverFileName: String?
)

class ImmutablePublicationStore(
    private val context: Context,
    private val rootDirectory: File = context.filesDir
) {
    private val publicationsDirectory = File(rootDirectory, "publications")
    private val stagingDirectory = File(rootDirectory, "publication-staging")
    private val coversDirectory = File(rootDirectory, "covers")

    /**
     * [maximumBytes] is the import limit for the picked file's format; a
     * larger file is refused before or while it is copied, and nothing of it
     * stays in staging.
     */
    fun copyToStaging(
        source: Uri,
        maximumBytes: (BookFormat) -> Long = { Long.MAX_VALUE },
        checkCancelled: () -> Unit = {}
    ): StagedPublication {
        val displayName = resolvedDisplayName(source)
        val format = requireNotNull(BookFormat.fromFileName(displayName)) {
            "仅支持 EPUB、PDF、DOCX、TXT 和 AZW3、MOBI、CBZ 漫画。"
        }
        val limit = maximumBytes(format)
        // A size the provider reports refuses the file without copying it;
        // the copy itself still counts, as a provider may not know or be wrong.
        sourceSize(source)?.let { size ->
            if (size > limit) throw LibraryImportException.FileTooLarge
        }

        stagingDirectory.apply {
            check(exists() || mkdirs()) { "无法创建出版物目录。" }
        }
        val stagedFile = File(
            stagingDirectory,
            "${UUID.randomUUID()}.${format.fileExtension}.part"
        )

        try {
            val input = checkNotNull(context.contentResolver.openInputStream(source)) {
                "无法读取所选文件。"
            }
            val snapshot = input.use { sourceStream ->
                PublicationIntegrity.copyAndCapture(sourceStream, stagedFile, checkCancelled, limit)
            }
            check(stagedFile.setReadOnly()) { "无法将出版物验证副本设为只读。" }

            return StagedPublication(
                displayName = displayName,
                file = stagedFile,
                snapshot = snapshot
            )
        } catch (error: Throwable) {
            stagedFile.setWritable(true)
            stagedFile.delete()
            throw error
        }
    }

    fun stageGeneratedEpub(displayName: String, bytes: ByteArray): StagedPublication {
        stagingDirectory.apply {
            check(exists() || mkdirs()) { "无法创建出版物目录。" }
        }
        val stagedFile = File(stagingDirectory, "${UUID.randomUUID()}.epub.part")
        try {
            FileOutputStream(stagedFile).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            check(stagedFile.setReadOnly()) { "无法将转换后的 EPUB 设为只读。" }
            return StagedPublication(
                displayName = displayName,
                file = stagedFile,
                snapshot = PublicationIntegrity.capture(stagedFile)
            )
        } catch (error: Throwable) {
            stagedFile.setWritable(true)
            stagedFile.delete()
            throw error
        }
    }

    /**
     * A file Jerreader made from the picked one (2.2.0: a comic's CBZ of its
     * pages), staged like a picked file. [write] fills the file it is given.
     */
    fun stageGeneratedFile(displayName: String, extension: String, write: (File) -> Unit): StagedPublication {
        stagingDirectory.apply {
            check(exists() || mkdirs()) { "无法创建出版物目录。" }
        }
        val stagedFile = File(stagingDirectory, "${UUID.randomUUID()}.$extension.part")
        try {
            write(stagedFile)
            check(stagedFile.setReadOnly()) { "无法将生成的副本设为只读。" }
            return StagedPublication(
                displayName = displayName,
                file = stagedFile,
                snapshot = PublicationIntegrity.capture(stagedFile)
            )
        } catch (error: Throwable) {
            stagedFile.setWritable(true)
            stagedFile.delete()
            throw error
        }
    }

    suspend fun stageGeneratedFileAsync(displayName: String, extension: String, write: suspend (File) -> Unit): StagedPublication {
        stagingDirectory.apply {
            check(exists() || mkdirs()) { "无法创建出版物目录。" }
        }
        val stagedFile = File(stagingDirectory, "${UUID.randomUUID()}.$extension.part")
        try {
            write(stagedFile)
            check(stagedFile.setReadOnly()) { "无法将生成的副本设为只读。" }
            return StagedPublication(
                displayName = displayName,
                file = stagedFile,
                snapshot = PublicationIntegrity.capture(stagedFile)
            )
        } catch (error: Throwable) {
            stagedFile.setWritable(true)
            stagedFile.delete()
            throw error
        }
    }

    fun commit(staged: StagedPublication, id: String): StoredPublication {
        publicationsDirectory.apply {
            check(exists() || mkdirs()) { "无法创建出版物目录。" }
        }
        require(PublicationIntegrity.isUnchanged(staged.snapshot)) {
            "EPUB 验证过程中发生了变化。"
        }
        val storedExtension = staged.file.name
            .substringBeforeLast(".part")
            .substringAfterLast('.')
            .lowercase()
        require(storedExtension == "epub" || storedExtension == "pdf" || storedExtension == "cbz") {
            "只有 EPUB、PDF 或漫画 CBZ 可进入书架。"
        }
        val destination = File(publicationsDirectory, "$id.$storedExtension")
        check(!destination.exists()) { "出版物目标已存在。" }
        check(staged.file.renameTo(destination)) { "无法保存出版物副本。" }
        if (!destination.setReadOnly()) {
            // A failed permission change must not leave a committed file behind
            // while the caller still believes the import failed.
            destination.setWritable(true)
            destination.delete()
            throw IllegalStateException("无法将出版物副本设为只读。")
        }
        return StoredPublication(
            fileName = destination.name,
            // Same-filesystem rename preserves the verified bytes and modification time.
            snapshot = staged.snapshot.copy(path = destination.absolutePath)
        )
    }

    fun discard(staged: StagedPublication) {
        staged.file.setWritable(true)
        staged.file.delete()
    }

    fun resolvePublication(fileName: String): File = File(publicationsDirectory, fileName)

    fun writeCover(bookId: String, bytes: ByteArray): String {
        coversDirectory.apply {
            check(exists() || mkdirs()) { "无法创建封面目录。" }
        }
        // A new immutable name makes Compose's image key change immediately and
        // avoids exposing a partially replaced file to another reader surface.
        val fileName = "$bookId-${UUID.randomUUID()}.jpg"
        val cover = File(coversDirectory, fileName)
        val temporary = File(coversDirectory, "$fileName.part")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            check(temporary.renameTo(cover)) { "无法保存封面。" }
        } catch (error: Throwable) {
            temporary.delete()
            cover.delete()
            throw error
        }
        return cover.name
    }

    fun resolveCover(fileName: String): File = File(coversDirectory, fileName)

    fun deletePublication(fileName: String): Boolean {
        val file = resolvePublication(fileName)
        if (!file.exists()) return true
        file.setWritable(true)
        return file.delete()
    }

    fun deleteCover(fileName: String?): Boolean {
        if (fileName == null) return true
        val file = resolveCover(fileName)
        return !file.exists() || file.delete()
    }

    /**
     * Moves both files out of their live locations before the database row is
     * removed. If the database operation fails, [restoreDeletion] can put them
     * back without ever leaving a row pointing at a missing publication.
     */
    fun stageDeletion(publicationFileName: String?, coverFileName: String?): StagedDeletion {
        val directory = File(
            rootDirectory,
            "publication-deletions/${UUID.randomUUID()}"
        )
        check(directory.mkdirs()) { "无法准备删除操作。" }
        var movedPublication: String? = null
        var movedCover: String? = null
        try {
            publicationFileName?.let { name ->
                val source = resolvePublication(name)
                if (source.exists()) {
                    check(source.renameTo(File(directory, name))) { "无法准备删除出版物。" }
                    movedPublication = name
                }
            }
            coverFileName?.let { name ->
                val source = resolveCover(name)
                if (source.exists()) {
                    check(source.renameTo(File(directory, name))) { "无法准备删除封面。" }
                    movedCover = name
                }
            }
            return StagedDeletion(directory, movedPublication, movedCover)
        } catch (error: Throwable) {
            restoreDeletion(
                StagedDeletion(directory, movedPublication, movedCover)
            )
            throw error
        }
    }

    fun finalizeDeletion(staged: StagedDeletion) {
        check(!staged.directory.exists() || staged.directory.deleteRecursively()) {
            "无法完成出版物清理。"
        }
    }

    fun restoreDeletion(staged: StagedDeletion) {
        staged.publicationFileName?.let { name ->
            val stagedFile = File(staged.directory, name)
            if (stagedFile.exists()) {
                val destination = resolvePublication(name)
                if (!destination.exists()) check(stagedFile.renameTo(destination)) {
                    "无法恢复出版物。"
                }
            }
        }
        staged.coverFileName?.let { name ->
            val stagedFile = File(staged.directory, name)
            if (stagedFile.exists()) {
                val destination = resolveCover(name)
                if (!destination.exists()) check(stagedFile.renameTo(destination)) {
                    "无法恢复封面。"
                }
            }
        }
        staged.directory.deleteRecursively()
    }

    /** Reclaims only our own abandoned deletion staging directories. */
    fun reclaimAbandonedDeletions(now: Long = System.currentTimeMillis()) {
        File(rootDirectory, "publication-deletions")
            .listFiles()
            ?.filter(File::isDirectory)
            ?.filter { now - it.lastModified() >= ABANDONED_DELETION_MIN_AGE_MILLIS }
            ?.forEach { it.deleteRecursively() }
    }

    /**
     * The picked file's name as the import goes by it: the provider's display
     * name, with an extension inferred from its MIME type when the name has
     * none Jerreader knows. Only asks the provider; the file is not opened.
     * The shelf checks it against the format chosen in the import sheet
     * (2.5.0) before anything is copied.
     */
    fun resolvedDisplayName(source: Uri): String {
        val displayName = sourceDisplayName(source)
        if (BookFormat.fromFileName(displayName) != null) return displayName
        val inferredExtension = when (context.contentResolver.getType(source)) {
            "application/epub+zip" -> "epub"
            "application/pdf" -> "pdf"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "text/plain" -> "txt"
            "application/vnd.amazon.mobi8-ebook" -> "azw3"
            "application/x-mobipocket-ebook" -> "mobi"
            "application/vnd.comicbook+zip", "application/x-cbz" -> "cbz"
            else -> null
        }
        return if (inferredExtension != null) "$displayName.$inferredExtension" else displayName
    }

    /**
     * The first [maximum] bytes of the picked file (2.10.0 §2.5), for the
     * check of what it really is. Reads the provider's stream only; nothing
     * is written, and the file is not touched.
     */
    fun readHead(source: Uri, maximum: Int): ByteArray {
        val input = checkNotNull(context.contentResolver.openInputStream(source)) { "无法读取所选文件。" }
        return input.use { stream ->
            val buffer = ByteArray(maximum)
            var filled = 0
            while (filled < maximum) {
                val count = stream.read(buffer, filled, maximum - filled)
                if (count < 0) break
                filled += count
            }
            if (filled == maximum) buffer else buffer.copyOf(filled)
        }
    }

    private fun sourceSize(source: Uri): Long? = runCatching {
        context.contentResolver.query(
            source,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index).takeIf { it >= 0 }
        }
    }.getOrNull() ?: source.takeIf { it.scheme == "file" }?.path?.let { path ->
        File(path).takeIf(File::isFile)?.length()
    }

    private fun sourceDisplayName(source: Uri): String {
        context.contentResolver.query(
            source,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    cursor.getString(index)?.takeIf(String::isNotBlank)?.let { return it }
                }
            }
        }
        return source.lastPathSegment?.substringAfterLast('/') ?: "publication"
    }

    private companion object {
        const val ABANDONED_DELETION_MIN_AGE_MILLIS = 24 * 60 * 60 * 1_000L
    }
}
