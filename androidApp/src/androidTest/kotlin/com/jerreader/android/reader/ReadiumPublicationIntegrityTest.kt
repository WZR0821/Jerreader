package com.jerreader.android.reader

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.test.createSyntheticEpub
import com.jerreader.shared.library.ReaderAppearance
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.ReaderTextOrientation
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.getOrElse

class ReadiumPublicationIntegrityTest {
    @Test
    fun readiumOpenAndCloseKeepEpubBytesAndModificationTimeUnchanged() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val publicationFile = File(context.cacheDir, "jerreader-immutable-fixture.epub")
        publicationFile.delete()
        createSyntheticEpub(publicationFile)
        publicationFile.setLastModified(1_700_000_000_000)
        val expected = PublicationIntegrity.capture(publicationFile)

        try {
            assertTrue("Spine metadata should use the ZIP directory",
                com.jerreader.android.library.SpineCache.pages(publicationFile) > 0)
            val readium = ReadiumEnvironment(context)
            val asset = readium.assetRetriever.retrieve(publicationFile).getOrElse { error ->
                throw AssertionError("Readium could not retrieve the EPUB: $error")
            }
            val publication = readium.publicationOpener.open(
                asset,
                allowUserInteraction = false
            ).getOrElse { error ->
                throw AssertionError("Readium could not open the EPUB: $error")
            }

            assertTrue(publication.conformsTo(Publication.Profile.EPUB))
            publication.close()

            assertTrue(
                "Readium changed the immutable EPUB bytes or modification time",
                PublicationIntegrity.isUnchanged(expected)
            )
        } finally {
            publicationFile.delete()
        }
    }

    @Test
    fun readerActivityRendersEpubAndKeepsItsInputImmutable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val publicationFile = File(context.cacheDir, "jerreader-navigator-fixture.epub")
        publicationFile.delete()
        createSyntheticEpub(publicationFile)
        publicationFile.setReadOnly()
        val expected = PublicationIntegrity.capture(publicationFile)
        val intent = Intent(context, ReaderActivity::class.java)
            .putExtra(ReaderActivity.EXTRA_PUBLICATION_PATH, expected.path)
            .putExtra(ReaderActivity.EXTRA_EXPECTED_SHA256, expected.sha256)
            .putExtra(ReaderActivity.EXTRA_EXPECTED_LAST_MODIFIED, expected.lastModified)

        try {
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                var navigatorReady = false
                for (attempt in 0 until 100) {
                    scenario.onActivity { activity ->
                        navigatorReady = activity.supportFragmentManager.fragments.any { fragment ->
                            fragment is EpubNavigatorFragment
                        }
                    }
                    if (navigatorReady) break
                    SystemClock.sleep(100)
                }
                assertTrue("ReaderActivity did not attach Readium's EPUB navigator", navigatorReady)
            }

            assertTrue(
                "ReaderActivity changed the immutable EPUB bytes or modification time",
                PublicationIntegrity.isUnchanged(expected)
            )
        } finally {
            publicationFile.setWritable(true)
            publicationFile.delete()
        }
    }

    @Test
    @OptIn(ExperimentalReadiumApi::class)
    fun wholeBodyTocLinkLandsOnFirstColumnOfChapter() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val file = File.createTempFile("body-link-", ".epub", context.cacheDir)
        try {
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            ZipInputStream(assets.open("calibre-visual.epub")).use { input ->
                ZipOutputStream(file.outputStream()).use { output ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        val bytes = input.readBytes()
                        val data = when (entry.name) {
                            // A, B, A forces a forward turn to track the spine
                            // position rather than finding the first matching URL.
                            "EPUB/package.opf" -> bytes.decodeToString()
                                .replace("</manifest>", """
                                    <item id="landmarks" href="landmarks.xhtml" media-type="application/xhtml+xml"/>
                                    <item id="hidden" href="hidden.xhtml" media-type="application/xhtml+xml"/>
                                    </manifest>""")
                                .replace("""<itemref idref="c2"/>""", """
                                    <itemref idref="landmarks"/><itemref idref="hidden"/>
                                    <itemref idref="landmarks"/><itemref idref="c2"/>""")
                                .encodeToByteArray()
                            "EPUB/nav.xhtml" -> bytes.decodeToString()
                                .replace("two.xhtml", "two.xhtml#chapter-body").encodeToByteArray()
                            "EPUB/two.xhtml" -> bytes.decodeToString()
                                .replace("<body>", """<body id="chapter-body">""").encodeToByteArray()
                            else -> bytes
                        }
                        output.putNextEntry(if (entry.name == "mimetype") entry else ZipEntry(entry.name))
                        output.write(data)
                        output.closeEntry()
                    }
                    for (name in listOf("landmarks", "hidden")) {
                        output.putNextEntry(ZipEntry("EPUB/$name.xhtml"))
                        output.write("""<html xmlns="http://www.w3.org/1999/xhtml" style="writing-mode:vertical-rl"><head><title>Landmarks</title></head>
                            <body><nav hidden=""><a href="two.xhtml">本文</a></nav></body></html>""".encodeToByteArray())
                        output.closeEntry()
                    }
                }
            }
            val original = PublicationIntegrity.capture(file)
            val book = graph.importService.importEpub(Uri.fromFile(file)).book
            try {
                val stored = PublicationIntegrity.capture(graph.publicationStore.resolvePublication(book.publicationFileName))
                val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
                ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                    awaitChapter(scenario, "第一章", ReaderTextOrientation.PUBLICATION, "open")
                    scenario.onActivity { assertTrue(it.navigateToChapter("toc-1")) }
                    val nav = awaitChapter(scenario, "第二章", ReaderTextOrientation.PUBLICATION, "contents link")
                    // Wait for the app's fragment alignment, not just DOM load.
                    val deadline = SystemClock.elapsedRealtime() + 12_000
                    var result: String?
                    do {
                        delay(100)
                        result = withContext(Dispatchers.Main) {
                            nav.evaluateJavascript("""
                                (() => {
                                   if (document.body.id !== 'chapter-body') return false;
                                   const p=window.__jrPages, r=document.querySelector('h1').getBoundingClientRect();
                                   return !!p && p.cuts.length>2 && p.index===0 && r.left>=0 && r.right<=innerWidth+1;
                                })()
                            """.trimIndent())
                        }
                        var finished = false
                        scenario.onActivity {
                            finished = !it.findViewById<android.view.View>(com.jerreader.android.R.id.reader_loading).isShown
                        }
                        if (finished && result == "true") break
                        check(SystemClock.elapsedRealtime() < deadline) { "Body fragment missed the chapter heading: $result" }
                    } while (true)
                    scenario.onActivity { it.turnPageForTesting(forward = false) }
                    awaitChapter(scenario, "第一章", ReaderTextOrientation.PUBLICATION, "previous page")
                    val endDeadline = SystemClock.elapsedRealtime() + 12_000
                    while (withContext(Dispatchers.Main) {
                            nav.evaluateJavascript("window.__jrPages?.index === window.__jrPages?.cuts.length - 1") != "true"
                        }) {
                        check(SystemClock.elapsedRealtime() < endDeadline) { "Previous chapter did not reach its last page" }
                        delay(100)
                    }
                    scenario.onActivity { it.turnPageForTesting(forward = true) }
                    awaitChapter(scenario, "第二章", ReaderTextOrientation.PUBLICATION, "next page")
                    // Unlike a backwards page turn, the previous-chapter
                    // command must skip hidden documents and land at the start.
                    for ((step, title) in listOf(-1 to "第一章", 1 to "第二章")) {
                        scenario.onActivity { it.goToAdjacentChapter(step) }
                        awaitChapter(scenario, title, ReaderTextOrientation.PUBLICATION, "chapter button $step")
                        val limit = SystemClock.elapsedRealtime() + 12_000
                        while (true) {
                            var ready = false
                            scenario.onActivity {
                                ready = !it.findViewById<android.view.View>(com.jerreader.android.R.id.reader_loading).isShown
                            }
                            if (ready && withContext(Dispatchers.Main) {
                                    nav.evaluateJavascript("window.__jrPages?.index === 0") == "true"
                                }) break
                            check(SystemClock.elapsedRealtime() < limit) { "Chapter button missed start of $title" }
                            delay(100)
                        }
                    }
                }
                assertTrue("Source changed", PublicationIntegrity.isUnchanged(original))
                assertTrue("Copy changed", PublicationIntegrity.isUnchanged(stored))
            } finally {
                graph.bookService.delete(book.id)
            }
        } finally {
            file.delete()
        }
    }

    /** PR #4. A navigator also attaches when the WebView only displays an XML error. */
    @Test
    @OptIn(ExperimentalReadiumApi::class)
    fun calibreChaptersRenderAcrossPageTurnsDirectionChangesAndReopen() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val file = File.createTempFile("calibre-root-", ".epub", context.cacheDir)
        val previousLayout = graph.appSettings.preferences.value.layoutMode
        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.IMMERSIVE)
            // Both phone readers use the same two-chapter Japanese EPUB for visual comparison.
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            assets.open("calibre-visual.epub").use { src ->
                file.outputStream().use { dest -> src.copyTo(dest) }
            }
            file.setLastModified(1_700_000_000_000)
            val evidence = File(context.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
            file.copyTo(File(evidence, "calibre-visual.epub"), overwrite = true)
            val original = PublicationIntegrity.capture(file)
            val book = graph.importService.importEpub(Uri.fromFile(file)).book
            try {
                val stored = PublicationIntegrity.capture(graph.publicationStore.resolvePublication(book.publicationFileName))
                val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
                ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                    awaitChapter(scenario, "第一章", ReaderTextOrientation.PUBLICATION)
                    capturePage(evidence, "vertical")
                    scenario.onActivity {
                        it.applyAppearance(it.currentAppearance.copy(orientation = ReaderTextOrientation.HORIZONTAL, scroll = false))
                    }
                    val nav = awaitChapter(scenario, "第一章", ReaderTextOrientation.HORIZONTAL)
                    capturePage(evidence, "horizontal")
                    val before = nav.currentLocator.value
                    scenario.onActivity { it.turnPageForTesting(forward = true) }
                    val deadline = SystemClock.elapsedRealtime() + 10_000
                    while (nav.currentLocator.value == before && SystemClock.elapsedRealtime() < deadline) delay(100)
                    assertTrue("No movement after page turn", nav.currentLocator.value != before)
                    scenario.onActivity { assertTrue(it.navigateToChapter("toc-1")) }
                    awaitChapter(scenario, "第二章", ReaderTextOrientation.HORIZONTAL)
                    // Do not wait for a locator event here. A direction change as soon as the
                    // second chapter appears used to reopen the first chapter.
                    for (direction in listOf(ReaderTextOrientation.VERTICAL, ReaderTextOrientation.PUBLICATION)) {
                        scenario.onActivity { it.applyAppearance(it.currentAppearance.copy(orientation = direction)) }
                        awaitChapter(scenario, "第二章", direction)
                    }
                    // Persistence is asynchronous. Verify the recorded state before a cold reopen.
                    val saveDeadline = SystemClock.elapsedRealtime() + 10_000
                    while (true) {
                        val saved = graph.repository.book(book.id)
                        val prefs = saved?.preferencesJson
                        if (saved?.locatorJson?.contains("two.xhtml") == true && prefs != null &&
                            decodeStoredReaderPreferences(prefs, ReaderAppearance()).appearance.orientation ==
                            ReaderTextOrientation.PUBLICATION
                        ) break
                        check(SystemClock.elapsedRealtime() < saveDeadline) { "Chapter two or its orientation was not saved" }
                        delay(100)
                    }
                }
                ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                    awaitChapter(scenario, "第二章", ReaderTextOrientation.PUBLICATION)
                }
                assertTrue("Original EPUB changed", PublicationIntegrity.isUnchanged(original))
                assertTrue("Imported EPUB changed", PublicationIntegrity.isUnchanged(stored))
            } finally {
                graph.bookService.delete(book.id)
            }
        } finally {
            graph.appSettings.updateLayoutMode(previousLayout)
            file.delete()
        }
    }

    private suspend fun capturePage(directory: File, mode: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        delay(850)
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(directory, "android-calibre-$mode.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }

    @OptIn(ExperimentalReadiumApi::class)
    private suspend fun awaitChapter(
        scenario: ActivityScenario<ReaderActivity>,
        title: String,
        orientation: ReaderTextOrientation,
        action: String = "render"
    ): EpubNavigatorFragment {
        val mode = if (orientation == ReaderTextOrientation.HORIZONTAL) "horizontal-tb" else "vertical-rl"
        val overrides = if (orientation == ReaderTextOrientation.PUBLICATION) 0 else 1
        val script = """
            (function() {
                if (document.querySelector('parsererror')) return 'XML error';
                if (document.readyState !== 'complete' || !document.body) return 'loading';
                const root = getComputedStyle(document.documentElement);
                const h = document.querySelector('h1');
                if (!h || h.textContent !== '$title' || !h.getClientRects().length) return 'wrong chapter: '+(h?.textContent || 'no heading')+' page '+window.__jrPages?.index;
                if (root.getPropertyValue('--book-marker').trim() !== 'calibre') return 'missing publisher style';
                if (!Array.from(document.querySelectorAll('head style')).some(s => s.textContent.includes('1.136rem')))
                    return 'missing publisher font size';
                if (document.querySelectorAll('#jerreader-writing-mode').length !== $overrides) return 'override count';
                return root.writingMode === '$mode' ? 'ok' : root.writingMode;
            })()
        """.trimIndent()
        var result: String? = null
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var navigator: EpubNavigatorFragment? = null
            scenario.onActivity {
                navigator = it.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>()
                    .firstOrNull { fragment -> fragment.view != null }
            }
            val nav = navigator
            if (nav != null) {
                result = withContext(Dispatchers.Main) { nav.evaluateJavascript(script) }?.trim('"')
                if (result == "ok") return nav
                if (result == "XML error") break
            }
            delay(100)
        }
        throw AssertionError("$action: $title ($orientation) did not render correctly: $result")
    }
}
