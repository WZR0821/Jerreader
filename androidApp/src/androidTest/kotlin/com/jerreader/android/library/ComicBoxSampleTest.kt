package com.jerreader.android.library

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.comic.ComicBookStateStore
import com.jerreader.android.comic.ComicPageSource
import com.jerreader.android.comic.ComicUnitRect
import com.jerreader.android.comic.MangaPageTextReader
import com.jerreader.android.comic.MangaReadOutcome
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.RoomLibraryRepository
import com.jerreader.android.reader.ReadiumEnvironment
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.json.JSONArray
import org.readium.r2.shared.ExperimentalReadiumApi

@OptIn(ExperimentalReadiumApi::class)
class ComicBoxSampleTest {
    private fun normalized(s: String) =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).uppercase().filterNot { it.isWhitespace() }

    private fun alignment(reference: String, observed: String): String {
        val a = normalized(reference)
        val b = normalized(observed)
        val cost = IntArray(b.length + 1) { it }
        val common = IntArray(b.length + 1)
        for ((i, x) in a.withIndex()) {
            val previous = cost.copyOf()
            val matches = common.copyOf()
            cost[0] = i + 1
            for ((j, y) in b.withIndex()) {
                cost[j + 1] = minOf(previous[j + 1] + 1, cost[j] + 1, previous[j] + if (x == y) 0 else 1)
                common[j + 1] = if (x == y) matches[j] + 1 else maxOf(matches[j + 1], common[j])
            }
        }
        return "truth=${a.length} size=${b.length} edits=${cost.last()} matched=${common.last()}"
    }

    @Test
    fun inspect() = runBlocking {
        val folder = InstrumentationRegistry.getArguments().getString("jerreaderPhotoDir")
        org.junit.Assume.assumeTrue(folder == "/data/local/tmp/jerreader-photos")
        val shell = InstrumentationRegistry.getInstrumentation().uiAutomation
        val input = shell.executeShellCommand("cat $folder/samples.json")
        val plans = ParcelFileDescriptor.AutoCloseInputStream(input).bufferedReader().use { JSONArray(it.readText()) }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, JerreaderDatabase::class.java).build()
        val root = File(ctx.cacheDir, "corpus-test-" + UUID.randomUUID()).apply { mkdirs() }
        val store = ImmutablePublicationStore(ctx, root)
        val importer = LibraryImportService(
            store, ReadiumEnvironment(ctx), RoomLibraryRepository(db.bookDao()), ComicBookStateStore(ctx, root)
        )
        val output = File(ctx.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }.resolve("corpus.txt")
        output.writeText("")
        val failures = mutableListOf<Int>()
        for (id in 0..2) try {
            val name = "$id.cbz"
            val src = File(root, name)
            val fd = shell.executeShellCommand("cat $folder/books/$name")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { stream -> src.outputStream().use { stream.copyTo(it) } }
            val srcBefore = PublicationIntegrity.capture(src)
            val book = importer.importPublication(Uri.fromFile(src)).book
            val stored = store.resolvePublication(book.publicationFileName)
            val copyBefore = PublicationIntegrity.capture(stored)
            val reader = MangaPageTextReader(if (id == 1) "en" else "ja")
            try {
                ComicPageSource.open(stored).use { source ->
                    output.appendText("AUDIT_BOOK id=$id spine=${source.pageCount}\n")
                    for (z in 0 until plans.length()) {
                        val p = plans.getJSONArray(z)
                        if (p.getInt(0) != id) continue
                        val index = p.getInt(1)
                        val bmp = checkNotNull(source.bitmap(index - 1))
                        reader.prepare(index - 1, bmp)
                        val pts = p.getJSONArray(2)
                        for (n in 0 until pts.length()) {
                            val pt = pts.getJSONArray(n)
                            val start = android.os.SystemClock.elapsedRealtime()
                            val result = reader.read(index - 1, pt.getDouble(0), pt.getDouble(1))
                            val ms = android.os.SystemClock.elapsedRealtime() - start
                            val status = when (result) {
                                is MangaReadOutcome.Found -> {
                                    val v = normalized(result.block.text)
                                    val token = if (v.contains(pt.getString(2))) 1 else 0
                                    "found size=${v.length} token=$token vertical=${if (result.block.isVertical) 1 else 0}"
                                }
                                is MangaReadOutcome.Unreadable -> "unreadable"
                                MangaReadOutcome.PageFurniture -> "furniture"
                                MangaReadOutcome.Nothing -> "miss"
                            }
                            output.appendText("AUDIT_TAP id=$id page=$index at=${n + 1} outcome=$status ms=$ms\n")
                        }
                        for (n in 0 until pts.length()) {
                            val pt = pts.getJSONArray(n)
                            val corners = pt.getJSONArray(3)
                            val left = corners.getDouble(0)
                            val top = corners.getDouble(1)
                            val box = ComicUnitRect(left, top, corners.getDouble(2) - left, corners.getDouble(3) - top)
                            val start = android.os.SystemClock.elapsedRealtime()
                            val result = reader.read(index - 1, box, original = bmp)
                            val ms = android.os.SystemClock.elapsedRealtime() - start
                            val block = (result as? MangaReadOutcome.Found)?.block
                            if (block != null) check(block.bounds == box && block.isManual)
                            val stats = alignment(pt.getString(4), block?.text.orEmpty())
                            output.appendText("AUDIT_BOX id=$id page=$index at=${n + 1} $stats ms=$ms\n")
                        }
                    }
                }
            } finally {
                reader.close()
            }
            check(PublicationIntegrity.isUnchanged(srcBefore) && PublicationIntegrity.isUnchanged(copyBefore))
            output.appendText("AUDIT_CHECKED id=$id\n")
        } catch (e: Exception) {
            failures.add(id)
            output.appendText("AUDIT_ERROR id=$id error=${e.javaClass.simpleName} at=${e.stackTrace.firstOrNull()}\n")
        }
        db.close()
        root.deleteRecursively()
        check(failures.isEmpty()) { "Failed books $failures" }
        check(output.readLines().count { it.startsWith("AUDIT_TAP ") } == 26)
        check(output.readLines().count { it.startsWith("AUDIT_BOX ") } == 26)
    }
}
