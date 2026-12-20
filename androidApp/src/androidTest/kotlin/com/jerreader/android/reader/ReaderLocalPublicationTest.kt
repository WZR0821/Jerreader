package com.jerreader.android.reader

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.shared.library.LibraryImportOutcome
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/** Three local EPUBs staged alongside the photos, never packed into either APK. */
@OptIn(ExperimentalReadiumApi::class)
class ReaderLocalPublicationTest {
    private fun modified(file: File): Pair<Long, Long> {
        val stat = android.system.Os.stat(file.path)
        return if (android.os.Build.VERSION.SDK_INT >= 27) {
            stat.st_mtim.tv_sec to stat.st_mtim.tv_nsec
        } else stat.st_mtime to 0L
    }

    // SVG covers can report DOM readiness while still blank. Fixed-layout
    // spreads do not necessarily expose a single JavaScript evaluation target.
    private fun sample(shot: Bitmap): IntArray = IntArray(48 * 56) { index ->
        val x = shot.width * (12 + (index % 48) * 2) / 120
        val y = shot.height * (20 + (index / 48) * 2) / 150
        val color = shot.getPixel(x, y)
        (Color.red(color) * 3 + Color.green(color) * 6 + Color.blue(color)) / 10
    }

    // The two local SVG covers are colored across most of their width.
    // Their clipped left strip alone can pass a contrast-only check.
    private fun coverColumns(shot: Bitmap): Int = (0 until 48).count { column ->
        val x = shot.width * (2 * column + 1) / 96
        (0 until 36).count { row ->
            val color = shot.getPixel(x, shot.height * (row + 7) / 50)
            minOf(Color.red(color), Color.green(color), Color.blue(color)) < 237
        } >= 4
    }

    // Both title pages have separate upper and lower text. A four-pixel
    // grid can miss thin vertical strokes after a change of reading mode.
    // Count all pixels in each band, excluding the central loading prompt.
    private fun titlePageHasInk(shot: Bitmap, bottomChromeTop: Int): Boolean {
        val left = shot.width * 3 / 10
        val width = shot.width * 4 / 10
        val strip = IntArray(width * 32)
        fun hasText(top: Int, bottom: Int): Boolean {
            var count = 0
            for (y in top until bottom step 32) {
                val rows = minOf(32, bottom - y)
                shot.getPixels(strip, 0, width, left, y, width, rows)
                for (index in 0 until width * rows) {
                    if (Color.green(strip[index]) < 180 && ++count >= 80 * 16) return true
                }
            }
            return false
        }
        return hasText(shot.height * 11 / 100, shot.height * 38 / 100) &&
            hasText(shot.height * 60 / 100, minOf(bottomChromeTop, shot.height * 94 / 100))
    }

    private fun save(shot: Bitmap, output: File) {
        output.outputStream().use { check(shot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun lateContainersRenderTurnCloseAndReopen() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("jerreaderPhotoDir") ==
            "/data/local/tmp/jerreader-photos")
        val runner = InstrumentationRegistry.getInstrumentation()
        val app = runner.targetContext.applicationContext as JerreaderApplication
        val graph = app.graph
        val dir = File(app.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        val report = File(dir, "reader-samples.tsv")
        report.writeText("sample\tpass\trole\tbytes\tmtime_s\tmtime_ns\tsha256\n")
        fun record(i: Int, pass: Int, role: String, file: File) {
            val value = PublicationIntegrity.capture(file)
            val (seconds, nanos) = modified(file)
            report.appendText(listOf(i, pass, role, value.byteCount, seconds, nanos, value.sha256).joinToString("\t") + "\n")
        }
        val geometry = File(dir, "reader-cover.tsv")
        geometry.writeText("sample\tpass\tstage\tms\tcoloredOf48\twidth\theight\tspine\tloading\n")
        val events = File(dir, "reader-lifecycle.tsv")
        events.writeText("sample\tevent\telapsedMs\tloading\tattached\tfileCheck\n")
        val failures = mutableListOf<String>()
        for (i in 1..3) {
            val source = File.createTempFile("reader-sample-", ".epub", app.cacheDir)
            try {
                val fd = runner.uiAutomation.executeShellCommand("cat /data/local/tmp/jerreader-photos/books/$i.epub")
                ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                    source.outputStream().use { input.copyTo(it) }
                }
                check(source.length() > 0)
                val original = PublicationIntegrity.capture(source)
                val time = modified(source)
                val uri = Uri.fromFile(source)
                check(graph.importService.contentMismatch(uri) == null)
                val added = graph.importService.importPublication(uri, keepsOriginalLayout = true)
                check(added is LibraryImportOutcome.Imported)
                val book = added.book
                try {
                    val file = graph.publicationStore.resolvePublication(book.publicationFileName)
                    val stored = PublicationIntegrity.capture(file)
                    val stamp = modified(file)
                    check(stored.sha256 == original.sha256)
                    check(graph.importService.importPublication(uri, keepsOriginalLayout = true)
                        is LibraryImportOutcome.AlreadyImported)
                    record(i, -1, "source", source)
                    record(i, -1, "stored", file)
                    fun open() = Intent(app, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
                    fun intact() {
                        check(PublicationIntegrity.isUnchanged(original) && time == modified(source))
                        check(PublicationIntegrity.isUnchanged(stored) && stamp == modified(file))
                    }
                    repeat(2) { pass ->
                        val intent = open()
                        ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                            val start = SystemClock.elapsedRealtime()
                            // The first turn leads to a mostly white title page in
                            // both reflowable books. Check the spine before judging ink.
                            val resources = when (i) {
                                1 -> listOf("titlepage.xhtml", "part0000.html")
                                2 -> listOf("p-cover.xhtml", "p-titlepage.xhtml")
                                else -> listOf("cover.html", "page-242126.html")
                            }
                            var current: EpubNavigatorFragment? = null
                            var spine = -1
                            var previous: IntArray? = null
                            var ready = false
                            var attached = false
                            var firstFrame = true
                            var loading = false
                            var bottomChromeTop = Int.MAX_VALUE
                            suspend fun captureCoverBounds() {
                                val bounds = withContext(Dispatchers.Main) {
                                    current?.evaluateJavascript("""
                                        (() => {
                                          const svg = document.querySelector('svg');
                                          if (!svg) return null;
                                          const r = svg.getBoundingClientRect();
                                          const style = getComputedStyle(svg);
                                          return [r.left,r.top,r.right,r.bottom,innerWidth,innerHeight,
                                            !!document.getElementById('jerreader-cover-fit'),style.position,
                                            style.width,style.height];
                                        })()
                                    """.trimIndent())
                                }
                                File(dir, "reader-svg-$i.txt").writeText(bounds.orEmpty())
                                val rect = org.json.JSONArray(bounds?.takeIf { it.startsWith("[") } ?: "[]")
                                if (rect.length() != 10 || rect.getDouble(0) < -1 || rect.getDouble(1) < -1 ||
                                    rect.getDouble(2) - rect.getDouble(0) < rect.getDouble(4) * 0.8 ||
                                    rect.getDouble(2) > rect.getDouble(4) + 1 || rect.getDouble(3) > rect.getDouble(5) + 1
                                ) failures += "Sample $i SVG outside viewport: $bounds"
                            }
                            while (!ready && SystemClock.elapsedRealtime() - start < 45_000) {
                                scenario.onActivity { activity ->
                                    val fragment = activity.supportFragmentManager.fragments
                                        .filterIsInstance<EpubNavigatorFragment>().firstOrNull { it.view?.isShown == true }
                                    current = fragment
                                    attached = fragment != null
                                    loading = activity.findViewById<android.view.View>(
                                        com.jerreader.android.R.id.reader_loading
                                    )?.isShown == true
                                    val chrome = activity.findViewById<android.view.View>(
                                        com.jerreader.android.R.id.reader_bottom_chrome
                                    )
                                    bottomChromeTop = if (chrome?.isShown == true && chrome.alpha > 0f) {
                                        IntArray(2).also { chrome.getLocationOnScreen(it) }[1]
                                    } else Int.MAX_VALUE
                                    val href = fragment?.currentLocator?.value?.href?.toString()
                                    spine = resources.indexOf(href?.substringBefore('#')?.substringAfterLast('/') ?: "")
                                }
                                if (attached) {
                                    val shot = checkNotNull(runner.uiAutomation.takeScreenshot())
                                    try {
                                        val pixels = sample(shot)
                                        val sorted = pixels.sorted()
                                        val columns = coverColumns(shot)
                                        val hasInk = !loading && spine == pass && when {
                                            i == 3 -> sorted[sorted.size * 99 / 100] - sorted[sorted.size / 100] > 30
                                            spine == 0 -> columns >= 36
                                            else -> titlePageHasInk(shot, bottomChromeTop)
                                        }
                                        val prior = previous
                                        ready = hasInk && prior != null &&
                                            pixels.indices.sumOf { kotlin.math.abs(pixels[it] - prior[it]) } < pixels.size
                                        if (ready && pass == 0 && i < 3) captureCoverBounds()
                                        if (firstFrame || ready) {
                                            val stage = if (ready) "visible" else "first"
                                            save(shot, File(dir, "reader-sample-$i-$pass-$stage.png"))
                                            val ms = SystemClock.elapsedRealtime() - start
                                            geometry.appendText(listOf(i, pass, stage, ms, columns, shot.width, shot.height, spine, loading).joinToString("\t") + "\n")
                                            firstFrame = false
                                        }
                                        previous = if (hasInk) pixels else null
                                    } finally { shot.recycle() }
                                }
                                if (!ready) delay(350)
                            }
                            if (!ready) {
                                if (pass == 0 && i < 3 && attached) captureCoverBounds()
                                val shot = checkNotNull(runner.uiAutomation.takeScreenshot())
                                try { save(shot, File(dir, "reader-sample-$i-$pass-timeout.png")) }
                                finally { shot.recycle() }
                                failures += "Sample $i did not paint on pass $pass, navigator attached=$attached, spine=$spine"
                            }
                            if (ready && pass == 1) {
                                val before = current?.currentLocator?.value?.href
                                checkNotNull(before)
                                val paused = SystemClock.elapsedRealtime()
                                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                                runner.waitForIdleSync()
                                scenario.onActivity { activity ->
                                    val fragment = activity.supportFragmentManager.fragments
                                        .filterIsInstance<EpubNavigatorFragment>().single { it.view?.isShown == true }
                                    check(fragment.currentLocator.value.href == before)
                                }
                                val shot = checkNotNull(runner.uiAutomation.takeScreenshot())
                                try { save(shot, File(dir, "reader-sample-$i-resumed.png")) }
                                finally { shot.recycle() }
                                intact()
                                events.appendText("$i\tresume\t${SystemClock.elapsedRealtime() - paused}\tfalse\ttrue\tintact\n")
                            }
                            // Exit with a turn outstanding to exercise the resource lifetime.
                            if (ready) scenario.onActivity { it.turnPageForTesting(forward = true) }
                        }
                        runner.waitForIdleSync()
                        record(i, pass, "source", source)
                        record(i, pass, "stored", file)
                        intact()
                    }
                    // Use only this test's new row. No sleeps between the three
                    // immediate exits. On the fourth exit wait for the navigator
                    // to attach, while the initial document is still loading.
                    if (i == 1) {
                        var sawLoading = false
                        repeat(4) { index ->
                            val start = SystemClock.elapsedRealtime()
                            var loading = false
                            var attached = false
                            var elapsed = 0L
                            ActivityScenario.launch<ReaderActivity>(open()).use { scenario ->
                                do {
                                    scenario.onActivity { activity ->
                                        attached = activity.supportFragmentManager.fragments.any { it is EpubNavigatorFragment }
                                        loading = activity.findViewById<android.view.View>(
                                            com.jerreader.android.R.id.reader_loading
                                        )?.isShown == true
                                    }
                                    elapsed = SystemClock.elapsedRealtime() - start
                                    if (index < 3 || attached || elapsed > 15_000) break
                                    delay(32)
                                } while (true)
                                sawLoading = sawLoading || (attached && loading)
                            }
                            events.appendText("$i\tclose-$index\t$elapsed\t$loading\t$attached\tpending\n")
                        }
                        runner.waitForIdleSync()
                        intact()
                        events.appendText("$i\trapid-check\t-\t-\t-\tintact\n")
                        if (!sawLoading) failures += "No observed exit during attached EPUB load"
                    }
                    // Delete only a disposable library copy after its last
                    // integrity check. Closing must not recreate the row.
                    if (i == 2) {
                        val start = SystemClock.elapsedRealtime()
                        ActivityScenario.launch<ReaderActivity>(open()).use { scenario ->
                            var attached = false
                            while (!attached && SystemClock.elapsedRealtime() - start < 20_000) {
                                scenario.onActivity { activity ->
                                    attached = activity.supportFragmentManager.fragments.any { it is EpubNavigatorFragment }
                                }
                                if (!attached) delay(100)
                            }
                            check(attached)
                            intact()
                            graph.bookService.delete(book.id)
                        }
                        runner.waitForIdleSync()
                        check(graph.repository.book(book.id) == null && !file.exists())
                        check(PublicationIntegrity.isUnchanged(original) && time == modified(source))
                        events.appendText("$i\tremove-and-close\t${SystemClock.elapsedRealtime() - start}\t-\ttrue\tsource-intact\n")
                    }
                } finally { graph.bookService.delete(book.id) }
            } finally { source.delete() }
        }
        check(failures.isEmpty()) { failures.joinToString() }
    }
}
