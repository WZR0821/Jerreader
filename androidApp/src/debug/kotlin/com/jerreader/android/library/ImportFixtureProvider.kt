package com.jerreader.android.library

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File

/**
 * Test-only provider (declared in the debug manifest, serving what [ImportFixtureRegistry] holds, 2.10.0 §2.5) that
 * hands the app files under the types a file manager or chat app really
 * reports: plain binary data and ZIP, never the official type.
 *
 *  - `content://AUTHORITY/file/<name>`: one [ImportFixtureRegistry] sample.
 *  - `content://AUTHORITY/tree/root/document/<id>[/children]`: a folder tree
 *    answering the queries of a document provider (`DocumentsContract`), so
 *    the folder list can be run on it without the system's folder picker.
 */
class ImportFixtureProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? {
        val segments = uri.pathSegments
        return when (segments.firstOrNull()) {
            "file" -> segments.getOrNull(1)?.let(ImportFixtureRegistry::sample)?.reportedType
            "tree" -> ImportFixtureRegistry.treeEntry(documentId(uri) ?: return null)?.let { entry ->
                if (entry.isDirectory) ImportFixtureRegistry.directoryType else ImportFixtureRegistry.BINARY
            }
            else -> null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val columns = projection ?: arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val cursor = MatrixCursor(columns)
        val segments = uri.pathSegments
        when (segments.firstOrNull()) {
            "file" -> {
                val sample = segments.getOrNull(1)?.let(ImportFixtureRegistry::sample) ?: return cursor
                cursor.addRow(columns.map { column ->
                    when (column) {
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME -> sample.name
                        DocumentsContract.Document.COLUMN_SIZE -> sample.bytes().size.toLong()
                        DocumentsContract.Document.COLUMN_MIME_TYPE -> sample.reportedType
                        else -> null
                    }
                })
            }
            "tree" -> {
                val id = documentId(uri) ?: return cursor
                val isChildren = segments.lastOrNull() == "children"
                val entries = if (isChildren) {
                    ImportFixtureRegistry.children(id)
                } else {
                    listOfNotNull(ImportFixtureRegistry.treeEntry(id))
                }
                for (entry in entries) {
                    cursor.addRow(columns.map { column ->
                        when (column) {
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID -> entry.path
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME -> entry.name
                            DocumentsContract.Document.COLUMN_MIME_TYPE ->
                                if (entry.isDirectory) ImportFixtureRegistry.directoryType else bytesType(entry)
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED -> entry.modified
                            DocumentsContract.Document.COLUMN_SIZE ->
                                if (entry.isDirectory) null else entry.bytes?.invoke()?.size?.toLong()
                            else -> null
                        }
                    })
                }
            }
        }
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val segments = uri.pathSegments
        val bytes = when (segments.firstOrNull()) {
            "file" -> segments.getOrNull(1)?.let(ImportFixtureRegistry::sample)?.bytes?.invoke()
            "tree" -> documentId(uri)?.let(ImportFixtureRegistry::treeEntry)?.bytes?.invoke()
            else -> null
        } ?: throw java.io.FileNotFoundException(uri.toString())
        // A reliable pipe reports a provider error after a valid prefix.
        // Keep the write below pipe capacity so openFile never needs a worker.
        if (uri.getQueryParameter("breakStream") == "1") {
            val (reader, writer) = ParcelFileDescriptor.createReliablePipe()
            try {
                val count = minOf(1024, bytes.size / 2)
                check(android.system.Os.write(writer.fileDescriptor, bytes, 0, count) == count)
                writer.closeWithError("Fixture transfer interrupted")
                return reader
            } catch (error: Throwable) {
                reader.close()
                writer.close()
                throw error
            }
        }
        val directory = File(checkNotNull(context).cacheDir, "import-fixtures").apply { mkdirs() }
        val file = File.createTempFile("served", ".bin", directory)
        file.writeBytes(bytes)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { file.delete() }
    }

    /** Every book in the tree is reported as plain binary data, as a cloud folder often does. */
    private fun bytesType(entry: ImportFixtureRegistry.TreeEntry): String = ImportFixtureRegistry.BINARY

    /** The document a `/tree/<tree>/document/<id>[/children]` URI names. */
    private fun documentId(uri: Uri): String? {
        val segments = uri.pathSegments
        val index = segments.indexOf("document")
        return if (index >= 0) segments.getOrNull(index + 1) else segments.getOrNull(1)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
