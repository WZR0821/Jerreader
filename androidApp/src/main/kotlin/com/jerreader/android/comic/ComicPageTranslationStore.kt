package com.jerreader.android.comic

import android.content.Context
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.MangaPageTranslationProtocol
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.floor
import org.json.JSONObject

// 2.5.0 整页翻译: what a comic page was translated into, kept so that a page
// read again costs nothing. Kept apart from the comic's learned state
// (ComicBookStateStore), which goes into backups: these are only a cache.
// iOS keeps the same in ComicPageTranslationStore.swift.

/**
 * Which translation of a page a file holds: the page's content (a fingerprint
 * the reader makes from the page image, not its number), the language it went
 * into, the service that answered and the protocol.
 */
data class ComicPageTranslationKey(
    val pageFingerprint: String,
    val targetLanguage: LanguageCode,
    /** `ConfiguredTranslationService.pageTranslationIdentity()` of the service that answered. */
    val providerVersion: String,
    val protocolVersion: String = MangaPageTranslationProtocol.VERSION
)

/** One block's translation; [source] is who translated it, [savedAtMillis] when. */
data class ComicPageTranslationEntry(val text: String, val source: String, val savedAtMillis: Long)

/**
 * The key of a block inside its page: where it is (its unit rectangle in
 * hundredths of the page) and a hash of its text after the reader's
 * corrections. Correcting a block's text gives it a new key, so only that
 * block is translated again; the others keep theirs.
 */
object ComicPageBlockKey {
    fun make(bounds: ComicUnitRect, text: String): String {
        val parts = listOf(bounds.x, bounds.y, bounds.width, bounds.height).map { value ->
            if (value.isNaN() || value.isInfinite()) "0" else floor(value * 100 + 0.5).toInt().toString()
        }
        val normalized = MangaPageTranslationProtocol.requestText(text)
        return parts.joinToString(",") + "#" + ComicPageTranslationStore.hexDigest(normalized, 8)
    }
}

/**
 * Every translated page of every comic: one JSON file per page and translation
 * (`<page>-<variant>.json`) under `filesDir/comic-page-translations/<book>/`.
 *
 * A file is written beside its place and renamed over it, so a page is either
 * its old or its new translation; a file that cannot be read is moved aside as
 * `.corrupt` and the page counts as untranslated. Work on one book is serial;
 * books do not wait for each other.
 */
class ComicPageTranslationStore(
    root: File,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    constructor(context: Context) : this(context.filesDir)

    private val directory = File(root, DIRECTORY_NAME)
    private val locks = HashMap<String, Any>()

    // Reading

    /** The page's translated blocks, by block key; empty when it has none. */
    fun translations(key: ComicPageTranslationKey, bookId: String): Map<String, ComicPageTranslationEntry> =
        withBook(bookId) { read(file(key, bookId), key)?.blocks.orEmpty() }

    /** How many bytes the book's translations take on disk. */
    fun byteCount(bookId: String): Long = withBook(bookId) {
        bookDirectory(bookId).listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    }

    // Saving

    /** Adds [texts] (block key → translation) to the page; a block it already had is replaced. False when nothing could be written. */
    fun save(texts: Map<String, String>, source: String, key: ComicPageTranslationKey, bookId: String): Boolean {
        if (texts.isEmpty()) return true
        return withBook(bookId) {
            val file = file(key, bookId)
            val page = read(file, key) ?: PageFile(key)
            val stamp = now()
            texts.forEach { (blockKey, text) -> page.blocks[blockKey] = ComicPageTranslationEntry(text, source, stamp) }
            write(page, file)
        }
    }

    /** Forgets the blocks under [blockKeys] in every translation of the page (every language and service), so they are translated again. */
    fun invalidate(blockKeys: Set<String>, pageFingerprint: String, bookId: String): Boolean {
        if (blockKeys.isEmpty()) return true
        return withBook(bookId) {
            val prefix = hexDigest(pageFingerprint, 16) + "-"
            var saved = true
            bookDirectory(bookId).listFiles()
                ?.filter { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".json") }
                ?.forEach { file ->
                    val page = decode(file) ?: return@forEach
                    val before = page.blocks.size
                    page.blocks.keys.removeAll(blockKeys)
                    if (page.blocks.size == before) return@forEach
                    if (page.blocks.isEmpty()) {
                        file.delete()
                    } else if (!write(page, file)) {
                        saved = false
                    }
                }
            saved
        }
    }

    // Books

    /** Forgets the book's translations, for a deleted book. */
    fun removeBook(bookId: String) {
        withBook(bookId) { bookDirectory(bookId).deleteRecursively() }
    }

    /**
     * Carries one book's translations over to another book ID (a book made
     * again under a new ID), then forgets the old one. Where both have a page,
     * the target's blocks win.
     */
    fun move(fromBookId: String, toBookId: String): Boolean {
        if (fromBookId.lowercase() == toBookId.lowercase()) return true
        return withBooks(fromBookId, toBookId) {
            val source = bookDirectory(fromBookId)
            val target = bookDirectory(toBookId)
            if (!source.isDirectory) return@withBooks true
            if (!target.exists()) {
                target.parentFile?.mkdirs()
                if (source.renameTo(target)) return@withBooks true
                target.mkdirs()
            }
            for (file in source.listFiles().orEmpty()) {
                if (!file.isFile || !file.name.endsWith(".json")) continue
                val destination = File(target, file.name)
                if (!destination.exists()) {
                    if (file.renameTo(destination)) continue
                    return@withBooks false
                }
                val incoming = decode(file) ?: continue
                val kept = decode(destination)
                if (kept == null) {
                    if (!write(incoming, destination)) return@withBooks false
                    continue
                }
                if (kept.identity != incoming.identity) continue
                incoming.blocks.forEach { (blockKey, entry) -> if (blockKey !in kept.blocks) kept.blocks[blockKey] = entry }
                if (!write(kept, destination)) return@withBooks false
            }
            source.deleteRecursively()
        }
    }

    // Files

    private class PageFile(
        val page: String,
        val target: String,
        val provider: String,
        val protocol: String,
        val blocks: MutableMap<String, ComicPageTranslationEntry> = LinkedHashMap()
    ) {
        constructor(key: ComicPageTranslationKey) :
            this(key.pageFingerprint, key.targetLanguage.tag, key.providerVersion, key.protocolVersion)

        val identity: List<String> get() = listOf(page, target, provider, protocol)

        fun matches(key: ComicPageTranslationKey): Boolean =
            page == key.pageFingerprint && target == key.targetLanguage.tag &&
                provider == key.providerVersion && protocol == key.protocolVersion

        fun toJson(): JSONObject {
            val entries = JSONObject()
            blocks.forEach { (blockKey, entry) ->
                entries.put(
                    blockKey,
                    JSONObject().put("text", entry.text).put("source", entry.source).put("savedAt", entry.savedAtMillis)
                )
            }
            return JSONObject()
                .put("version", FILE_VERSION)
                .put("page", page)
                .put("target", target)
                .put("provider", provider)
                .put("protocol", protocol)
                .put("blocks", entries)
        }

        companion object {
            fun fromJson(json: JSONObject): PageFile {
                val file = PageFile(
                    page = json.getString("page"),
                    target = json.getString("target"),
                    provider = json.getString("provider"),
                    protocol = json.getString("protocol")
                )
                val entries = json.getJSONObject("blocks")
                for (blockKey in entries.keys()) {
                    val entry = entries.getJSONObject(blockKey)
                    file.blocks[blockKey] = ComicPageTranslationEntry(
                        text = entry.getString("text"),
                        source = entry.getString("source"),
                        savedAtMillis = entry.getLong("savedAt")
                    )
                }
                return file
            }
        }
    }

    /** The page's file when it holds this translation; a file that cannot be read is moved aside. */
    private fun read(file: File, key: ComicPageTranslationKey): PageFile? {
        if (!file.isFile) return null
        val page = decode(file)
        if (page == null) {
            setAside(file)
            return null
        }
        return page.takeIf { it.matches(key) }
    }

    private fun decode(file: File): PageFile? =
        runCatching { PageFile.fromJson(JSONObject(file.readText(Charsets.UTF_8))) }.getOrNull()

    /** Keeps an unreadable file's bytes as `<file>.corrupt`, replacing an older copy. */
    private fun setAside(file: File) {
        val copy = File(file.path + ".corrupt")
        copy.delete()
        if (!file.renameTo(copy)) file.delete()
    }

    private fun write(page: PageFile, file: File): Boolean {
        val temporary = File(file.path + ".part")
        return try {
            file.parentFile?.let { parent ->
                if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return false
            }
            FileOutputStream(temporary).use { output ->
                output.write(page.toJson().toString().toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            // rename(2): the old file stays whole until the new one takes its name.
            if (temporary.renameTo(file)) {
                true
            } else {
                temporary.delete()
                false
            }
        } catch (error: Exception) {
            temporary.delete()
            false
        }
    }

    private fun file(key: ComicPageTranslationKey, bookId: String): File {
        val variant = listOf(key.targetLanguage.tag, key.providerVersion, key.protocolVersion).joinToString("\u001F")
        return File(bookDirectory(bookId), hexDigest(key.pageFingerprint, 16) + "-" + hexDigest(variant, 8) + ".json")
    }

    private fun bookDirectory(bookId: String) = File(directory, bookId.lowercase())

    // Serial work per book

    private fun lock(bookId: String): Any = synchronized(locks) { locks.getOrPut(bookId.lowercase()) { Any() } }

    private fun <T> withBook(bookId: String, work: () -> T): T = synchronized(lock(bookId)) { work() }

    /** Both books' locks, always taken in the same order. */
    private fun <T> withBooks(first: String, second: String, work: () -> T): T {
        val (a, b) = listOf(first.lowercase(), second.lowercase()).sorted()
        return synchronized(lock(a)) { synchronized(lock(b)) { work() } }
    }

    companion object {
        const val DIRECTORY_NAME = "comic-page-translations"
        private const val FILE_VERSION = 1

        fun hexDigest(text: String, bytes: Int): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .take(bytes)
                .joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }
}
