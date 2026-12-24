package com.jerreader.android.library

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.library.LibraryNaturalOrder
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryShelfPolicy

/** One entry of a folder, as the provider lists it. */
data class FolderEntry(
    val documentId: String,
    val name: String,
    val isDirectory: Boolean,
    /** Bytes, or -1 when the provider does not say. */
    val size: Long,
    /** Epoch milliseconds, or 0 when the provider does not say. */
    val modified: Long,
    val mimeType: String = ""
)

/** A file 从文件夹里找 offers: [documentId] is the provider's own id inside the chosen tree. */
data class FolderFile(
    val documentId: String,
    val name: String,
    /** Lower case, no dot. */
    val extension: String,
    val size: Long,
    val modified: Long,
    val directory: String = ""
)

data class FolderScan(
    val files: List<FolderFile>,
    /** The file or entry limit stopped the walk, so the list may be missing some. */
    val reachedLimit: Boolean,
    val directories: List<FolderEntry> = emptyList()
)

/**
 * 从文件夹里找 (2.10.0 §2.5): walks the folder the user granted, with its
 * subfolders, and keeps the files of the formats asked for, newest first.
 * The walk is breadth first and limited: six levels of subfolders, 2000
 * files, 50000 entries looked at (a phone's whole storage must not hang the
 * page). The walk itself ([collect]) takes the listing as a function so
 * tests can give it any tree; [scan] lists through the system's document
 * queries, one query per folder.
 */
object ImportFolderScanner {
    const val MAX_DEPTH = 6
    const val MAX_FILES = 2000
    const val MAX_ENTRIES = 50_000

    /** The extensions [request] takes that the importer can read, lower case. */
    fun extensionsFor(request: LibraryImportRequest): Set<String> =
        LibraryShelfPolicy.acceptedExtensions(request.choice, request.shelf)
            .filter { BookFormat.fromFileName("x.$it") != null }
            .toSet()

    fun collect(
        rootDocumentId: String,
        children: (documentId: String) -> List<FolderEntry>,
        extensions: Set<String>,
        maxDepth: Int = MAX_DEPTH,
        maxFiles: Int = MAX_FILES,
        maxEntries: Int = MAX_ENTRIES,
        checkCancelled: () -> Unit = {}
    ): FolderScan {
        val found = ArrayList<FolderFile>()
        val directories = mutableListOf<FolderEntry>()
        val path = mutableMapOf(rootDocumentId to "")
        val ids = mutableSetOf<String>()
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.addLast(rootDocumentId to 0)
        val visited = mutableSetOf<String>()
        var seen = 0
        var limited = false
        walk@ while (queue.isNotEmpty()) {
            val (folderId, depth) = queue.removeFirst()
            if (!visited.add(folderId)) continue
            checkCancelled()
            for (entry in children(folderId)) {
                seen += 1
                if (seen > maxEntries) {
                    limited = true
                    break@walk
                }
                // Hidden files and folders (.Trash, .thumbnails) hold nothing to read.
                if (entry.name.startsWith(".") || entry.name.startsWith("~$") || entry.name.endsWith("~")) continue
                if (!ids.add(entry.documentId) || entry.documentId == rootDocumentId) continue
                if (entry.isDirectory) {
                    if (depth == 0) directories.add(entry)
                    path[entry.documentId] = listOf(path[folderId].orEmpty(), entry.name).filter { it.isNotBlank() }.joinToString(" / ")
                    if (depth < maxDepth) queue.addLast(entry.documentId to depth + 1)
                    else if (maxDepth > 0) limited = true
                    continue
                }
                val extension = entry.name.substringAfterLast('.', missingDelimiterValue = "").lowercase()
                if (extension.isEmpty() || extension !in extensions) continue
                if (found.size >= maxFiles) {
                    limited = true
                    break@walk
                }
                found += FolderFile(entry.documentId, entry.name, extension, entry.size, entry.modified, path[folderId].orEmpty())
            }
        }
        found.sortWith(compareByDescending<FolderFile> { it.modified }.thenBy { it.name.lowercase() })
        return FolderScan(found, limited, directories.sortedBy { it.name.lowercase() })
    }

    /** The folder's name for the page's title line, or null when the provider does not say. */
    fun folderName(resolver: ContentResolver, treeUri: Uri): String? = runCatching {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
        resolver.query(
            documentUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

    /** Walks [treeUri] (a tree the user granted, or any provider's tree URI) through [resolver]. */
    fun scan(
        resolver: ContentResolver,
        treeUri: Uri,
        extensions: Set<String>,
        recursive: Boolean = true,
        child: String? = null,
        checkCancelled: () -> Unit = {}
    ): FolderScan = collect(
        rootDocumentId = child ?: DocumentsContract.getTreeDocumentId(treeUri),
        children = { documentId -> listChildren(resolver, treeUri, documentId) },
        extensions = extensions,
        maxDepth = if (recursive) MAX_DEPTH else 0,
        checkCancelled = checkCancelled
    )

    /** 选择整个文件夹 (截图成册): the pictures directly in [treeUri], by name; hidden files and subfolders are left alone. */
    fun pictures(resolver: ContentResolver, treeUri: Uri): List<Uri> =
        listChildren(resolver, treeUri, DocumentsContract.getTreeDocumentId(treeUri))
            .filter { !it.isDirectory && !it.name.startsWith(".") && it.mimeType.startsWith("image/") }
            .sortedWith(compareBy(LibraryNaturalOrder) { it.name })
            .map { DocumentsContract.buildDocumentUriUsingTree(treeUri, it.documentId) }

    /** The URI the importer reads [file] from. */
    fun fileUri(treeUri: Uri, file: FolderFile): Uri =
        DocumentsContract.buildDocumentUriUsingTree(treeUri, file.documentId)

    private fun listChildren(resolver: ContentResolver, treeUri: Uri, documentId: String): List<FolderEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val entries = ArrayList<FolderEntry>()
        run {
            resolver.query(childrenUri, columns, null, null, null)?.use { cursor ->
                while (entries.size <= MAX_ENTRIES && cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    entries += FolderEntry(
                        documentId = id,
                        name = name,
                        isDirectory = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                        size = if (cursor.isNull(4)) -1L else cursor.getLong(4),
                        modified = if (cursor.isNull(3)) 0L else cursor.getLong(3),
                        mimeType = cursor.getString(2).orEmpty()
                    )
                }
            } ?: throw SecurityException("无法读取此目录")
        }
        return entries
    }
}
