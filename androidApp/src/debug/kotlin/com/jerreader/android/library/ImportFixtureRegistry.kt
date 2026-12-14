package com.jerreader.android.library

import android.provider.DocumentsContract

/**
 * What [ImportFixtureProvider] serves (debug builds only, like the other
 * fixtures here; 2.10.0 §2.5). Empty until a test fills it in, so in a
 * debug build nobody runs tests on, the provider has nothing to give.
 *
 * The provider has to live in the app (a provider in the test APK runs in
 * its own process, which has no Kotlin runtime); the tests run in the app's
 * process, so they hand it their files here.
 */
object ImportFixtureRegistry {
    const val AUTHORITY = "com.jerreader.android.importfixtures"
    const val BINARY = "application/octet-stream"
    const val ZIP = "application/zip"
    const val TREE_ROOT = "root"
    val directoryType: String = DocumentsContract.Document.MIME_TYPE_DIR

    /** A file offered under [reportedType], on purpose not its official type. */
    class Sample(val name: String, val reportedType: String, val bytes: () -> ByteArray)

    /** An entry of the folder tree: [path] from the tree's root (the document id); [bytes] is null for a folder. */
    class TreeEntry(val path: String, val modified: Long, val bytes: (() -> ByteArray)? = null) {
        val isDirectory: Boolean get() = bytes == null
        val name: String get() = path.substringAfterLast('/')
        val parent: String get() = path.substringBeforeLast('/', "")
    }

    @Volatile var samples: List<Sample> = emptyList()
    @Volatile var tree: List<TreeEntry> = emptyList()

    fun sample(name: String): Sample? = samples.firstOrNull { it.name == name }

    fun treeEntry(documentId: String): TreeEntry? =
        if (documentId == TREE_ROOT) TreeEntry(TREE_ROOT, 0) else tree.firstOrNull { it.path == documentId }

    fun children(documentId: String): List<TreeEntry> = tree.filter { it.parent == documentId }
}
