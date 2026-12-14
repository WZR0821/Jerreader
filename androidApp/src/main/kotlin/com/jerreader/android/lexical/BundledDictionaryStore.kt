package com.jerreader.android.lexical

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.jerreader.shared.lexical.WordExplanation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * One SQLite dictionary shipped as an APK asset (`shared/dictionaries`). The
 * installed copy is named after the first 8 hex digits of its SHA-256, so a
 * new data file never reuses an old copy.
 */
class BundledDictionaryFile(
    val assetName: String,
    val stem: String,
    val sha256: String,
    val bytes: Long
) {
    val fileName: String get() = "$stem-${sha256.take(8)}.sqlite"

    companion object {
        /** ECDICT common words, MIT. */
        val ENGLISH = BundledDictionaryFile(
            "en-zh-ecdict.sqlite", "en-zh-ecdict",
            "ed6d3707d33ff106b9fbb02a07b7f3573fb8c615ec46853710840692209ba256", 8_335_360
        )

        /** JMdict common words with Chinese and English glosses, CC BY-SA 4.0. */
        val JAPANESE = BundledDictionaryFile(
            "ja-zh-jmdict.sqlite", "ja-zh-jmdict",
            "ee4c992a0d75622c57e39c31aee4802d92deb907ec1c7d401d2a06e10657b7cf", 5_517_312
        )
    }
}

/**
 * Copies a bundled dictionary out of the APK, where SQLite cannot open it:
 * into a temporary file, checked for size and SHA-256, then renamed. Older
 * versions and interrupted copies of the same dictionary are deleted.
 */
object BundledDictionaryInstaller {
    fun install(file: BundledDictionaryFile, directory: File, open: () -> InputStream): File {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create the dictionary directory" }
        val target = File(directory, file.fileName)
        directory.listFiles()?.forEach { other ->
            if (other.name.startsWith(file.stem + "-") && other.name != target.name) other.delete()
        }
        if (target.isFile && target.length() == file.bytes) return target
        target.delete()
        val temporary = File(directory, "${file.stem}-${UUID.randomUUID()}.tmp")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            open().use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        check(copied <= file.bytes) { "${file.assetName} is larger than expected" }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            check(copied == file.bytes && temporary.length() == file.bytes) { "${file.assetName} was not copied whole" }
            val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            check(hash == file.sha256) { "${file.assetName} does not match its checksum" }
            check(temporary.renameTo(target)) { "Cannot install ${file.assetName}" }
            return target
        } finally {
            temporary.delete()
        }
    }
}

/**
 * The bundled ECDICT and JMdict dictionaries (2.2.3): one read-only
 * connection each, opened on first use on an IO thread after the asset is
 * copied to `filesDir/dictionaries`. A dictionary that cannot be installed or
 * opened is left out quietly; its lookups return null and the caller moves on
 * to the next layer.
 */
class BundledDictionaryStore private constructor(context: Context) {
    private val assets = context.assets
    private val directory = File(context.filesDir, "dictionaries")

    private val english: SQLiteDatabase? by lazy { open(BundledDictionaryFile.ENGLISH) }
    private val japanese: SQLiteDatabase? by lazy { open(BundledDictionaryFile.JAPANESE) }

    private fun open(file: BundledDictionaryFile): SQLiteDatabase? = try {
        val installed = BundledDictionaryInstaller.install(file, directory) { assets.open(file.assetName) }
        SQLiteDatabase.openDatabase(
            installed.path,
            null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        )
    } catch (error: Exception) {
        Log.w(TAG, "Bundled dictionary ${file.assetName} is unavailable", error)
        null
    }

    /** ECDICT common words: [BundledEnglishDictionary.lookup], or null. */
    suspend fun lookupEnglish(word: String, sentenceContext: String?): WordExplanation? = withContext(Dispatchers.IO) {
        val database = english ?: return@withContext null
        try {
            BundledEnglishDictionary.lookup(SQLiteEnglishRows(database), word, sentenceContext)
        } catch (error: RuntimeException) {
            Log.w(TAG, "English bundled lookup failed", error)
            null
        }
    }

    /** JMdict common words: [BundledJapaneseDictionary.lookup], or null. */
    suspend fun lookupJapanese(
        word: String,
        sentenceContext: String?,
        candidates: List<String> = emptyList()
    ): WordExplanation? = withContext(Dispatchers.IO) {
        val database = japanese ?: return@withContext null
        try {
            BundledJapaneseDictionary.lookup(SQLiteJapaneseRows(database), word, sentenceContext, candidates)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Japanese bundled lookup failed", error)
            null
        }
    }

    /** The installed file for [file], for the device tests; null before first use. */
    fun installedFile(file: BundledDictionaryFile): File? =
        File(directory, file.fileName).takeIf(File::isFile)

    private class SQLiteEnglishRows(private val database: SQLiteDatabase) : BundledEnglishRows {
        override fun forms(form: String): List<Pair<Long, String>> =
            database.rawQuery("SELECT entry, kind FROM forms WHERE form = ? ORDER BY rowid", arrayOf(form)).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) }
            }

        override fun entryIds(key: String, limit: Int): List<Long> =
            database.rawQuery("SELECT id FROM entries WHERE key = ? ORDER BY rank, id LIMIT $limit", arrayOf(key)).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
            }

        override fun entry(id: Long): BundledEnglishRow? =
            database.rawQuery("SELECT id, word, phonetic, senses, tags FROM entries WHERE id = $id", null).use { cursor ->
                if (!cursor.moveToFirst()) null
                else BundledEnglishRow(
                    id = cursor.getLong(0),
                    word = cursor.getString(1),
                    phonetic = if (cursor.isNull(2)) null else cursor.getString(2),
                    senses = cursor.getString(3),
                    tags = if (cursor.isNull(4)) null else cursor.getString(4)
                )
            }
    }

    private class SQLiteJapaneseRows(private val database: SQLiteDatabase) : BundledJapaneseRows {
        // Ties on rank keep the table's order, which the build wrote most common first.
        override fun entryIds(key: String, limit: Int): List<Long> =
            database.rawQuery("SELECT entry FROM keys WHERE key = ? ORDER BY rank, rowid LIMIT $limit", arrayOf(key)).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
            }

        override fun entry(id: Long): BundledJapaneseRow? =
            database.rawQuery("SELECT id, kanji, readings, senses, common, uk FROM entries WHERE id = $id", null).use { cursor ->
                if (!cursor.moveToFirst()) null
                else BundledJapaneseRow(
                    id = cursor.getLong(0),
                    kanji = cursor.getString(1),
                    readings = cursor.getString(2),
                    senses = cursor.getString(3),
                    common = cursor.getInt(4) == 1,
                    uk = cursor.getInt(5) == 1
                )
            }
    }

    companion object {
        private const val TAG = "JerreaderDictionary"

        @Volatile private var instance: BundledDictionaryStore? = null

        /** The one store of the process, so each database is copied and opened once. */
        fun get(context: Context): BundledDictionaryStore =
            instance ?: synchronized(this) {
                instance ?: BundledDictionaryStore(context.applicationContext ?: context).also { instance = it }
            }
    }
}
