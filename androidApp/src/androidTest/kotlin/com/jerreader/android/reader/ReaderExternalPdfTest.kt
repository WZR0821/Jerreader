package com.jerreader.android.reader

import android.content.Intent
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.shared.library.LibraryImportOutcome
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.translation.MockTranslationService
import com.jerreader.shared.translation.QuickTranslationUnit
import com.jerreader.shared.ui.TranslationCardState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.readium.r2.shared.ExperimentalReadiumApi

/** Offline only. Neither the document nor its selected passages are part of the APK. */
@OptIn(ExperimentalReadiumApi::class)
class ReaderExternalPdfTest : PdfDeviceScenario() {
    private data class Target(val page: Int, val label: String, val x: Float, val y: Float, val left: Float, val right: Float)

    @Test fun externalPdfTitleColumnsAndReopen() = runBlocking<Unit> {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 27)
        assumeTrue(InstrumentationRegistry.getArguments().getString("jerreaderPhotoDir") ==
            "/data/local/tmp/jerreader-photos")
        val runner = InstrumentationRegistry.getInstrumentation()
        val app = runner.targetContext.applicationContext as JerreaderApplication
        val graph = app.graph
        val original = graph.translationService
        val preferences = graph.translationSettings.preferences.value
        val layout = graph.appSettings.preferences.value.layoutMode
        val sample = File.createTempFile("external-", ".pdf", app.cacheDir)
        val report = File(screenshotDirectory(), "external-pdf.tsv")
        report.writeText("event\tpage\tx\ty\tlines\tgeometry\tcard\tlength\tresult\n")
        val checks = File(screenshotDirectory(), "external-pdf-files.tsv")
        checks.writeText("stage\trole\tbytes\tseconds\tnanos\tsha256\n")
        fun snapshot(stage: String, role: String, file: File): String {
            val captured = PublicationIntegrity.capture(file)
            val stamp = if (android.os.Build.VERSION.SDK_INT >= 27) android.system.Os.stat(file.path).st_mtim
                else error("Nanosecond checks require API 27")
            val value = listOf(captured.byteCount, stamp.tv_sec, stamp.tv_nsec, captured.sha256).joinToString("\t")
            checks.appendText("$stage\t$role\t$value\n")
            return value
        }
        val issues = mutableListOf<String>()
        try {
            val fd = runner.uiAutomation.executeShellCommand("cat /data/local/tmp/jerreader-photos/books/shoso.pdf")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { stream ->
                sample.outputStream().use { stream.copyTo(it) }
            }
            check(sample.length() > 0)
            val before = snapshot("before", "source", sample)
            val result = graph.importService.importPublication(Uri.fromFile(sample))
            check(result is LibraryImportOutcome.Imported)
            val book = result.book
            try {
                val file = graph.publicationStore.resolvePublication(book.publicationFileName)
                val stored = snapshot("import", "stored", file)
                check(before.substringAfterLast('\t') == stored.substringAfterLast('\t'))
                check(book.title == "現代世界の諸相 Vol.6") { "Unexpected PDF metadata title" }
                graph.translationService = MockTranslationService()
                graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
                graph.translationSettings.updateQuickTranslationEnabled(true)
                graph.translationSettings.updateQuickTranslationUnit(QuickTranslationUnit.SENTENCE)
                var savedLocation: String? = null
                fun launch() = ActivityScenario.launch<ReaderActivity>(
                    Intent(app, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
                )
                fun unchanged(stage: String) {
                    check(snapshot(stage, "source", sample) == before)
                    check(snapshot(stage, "stored", file) == stored)
                }
                launch().use { scene ->
                    val activity = waitForPdf(scene, pages = 94)
                    delay(1_500)
                    capture("external-pdf-contents")
                    // Page coordinates were chosen on independently rendered pages.
                    for (target in listOf(
                        Target(8, "body", 0.35f, 0.276f, 0.08f, 0.94f),
                        Target(8, "magnified", 0.35f, 0.276f, 0.08f, 0.94f),
                        Target(9, "boundary", 0.35f, 0.13f, 0.08f, 0.91f),
                        Target(83, "left", 0.226f, 0.181f, 0.07f, 0.51f),
                        Target(83, "right", 0.664f, 0.181f, 0.49f, 0.92f),
                        Target(90, "names", 0.282f, 0.293f, 0.07f, 0.52f),
                        Target(90, "roles", 0.626f, 0.293f, 0.51f, 0.97f)
                    )) {
                        val index = target.page - 1
                        withContext(Dispatchers.Main) {
                            activity.dismissTranslationForTesting()
                            val view = checkNotNull(pdfView(activity))
                            if (target.label == "boundary") view.resetZoom()
                            view.jumpTo(index)
                        }
                        delay(2_000)
                        if (target.label == "magnified" || target.label == "boundary") {
                            withContext(Dispatchers.Main) {
                                val view = checkNotNull(pdfView(activity))
                                val rect = pageRect(activity, index)
                                if (target.label == "magnified") {
                                    view.zoomCenteredTo(1.45f, PointF(rect.centerX(), rect.top + rect.height() * target.y))
                                    check(view.zoom > 1.4f)
                                } else {
                                    view.moveTo(view.currentXOffset, view.currentYOffset + view.height * .58f - rect.top)
                                }
                                view.javaClass.getDeclaredMethod("loadPageByOffset").apply { isAccessible = true }.invoke(view)
                            }
                            delay(1500)
                        }
                        val (point, origin) = withContext(Dispatchers.Main) {
                            val rect = pageRect(activity, index)
                            val root = checkNotNull(navigator(activity)).publicationView
                            PointF(rect.left + rect.width() * target.x, rect.top + rect.height() * target.y) to
                                IntArray(2).also(root::getLocationOnScreen)
                        }
                        val name = "external-pdf-${target.page}-${target.label}"
                        capture("$name-before")
                        if (!hasInkNear(activity, point)) {
                            issues += "$name lacks text at tap"
                            continue
                        }
                        tapAt(point.x + origin[0], point.y + origin[1])
                        val start = SystemClock.elapsedRealtime()
                        while (SystemClock.elapsedRealtime() - start < 25_000) {
                            if (withContext(Dispatchers.Main) {
                                    val state = activity.currentTranslationState
                                    state is TranslationCardState.Success || state is TranslationCardState.Failure
                                }) break
                            delay(125)
                        }
                        delay(500)
                        capture(name)
                        val record = withContext(Dispatchers.Main) {
                            val state = activity.currentTranslationState as? TranslationCardState.Success
                            val controller = checkNotNull(activity.pdfTranslationControllerForTesting)
                            val lines = controller.selectionLineGeometry().orEmpty()
                            val card = activity.translationCardFrameForTesting
                            val count = state?.sourceText?.trim()?.length ?: 0
                            val error = when {
                                count == 0 || card == null -> "no-answer"
                                controller.selectionPageIndex() != index -> "wrong-page"
                                lines.isEmpty() -> "no-selection"
                                lines.any { it.left < target.left || it.right > target.right } -> "cross-column"
                                index == 7 && lines.size < 2 -> "short-selection"
                                index == 7 && lines.any { it.bottom > .317f } -> "second-paragraph"
                                index == 8 && lines.any { it.bottom > .18f } -> "wrong-paragraph"
                                activity.pdfSelectionRectsForTesting.any {
                                    val mapped = RectF(it)
                                    mapped.offset(origin[0].toFloat(), origin[1].toFloat())
                                    RectF.intersects(card, mapped)
                                } -> "covered"
                                else -> "ok"
                            }
                            if (error != "ok") issues += "$name $error"
                            listOf(target.label, target.page, target.x, target.y, lines.size,
                                controller.selectionGeometry(), card, count, error).joinToString("\t")
                        }
                        report.appendText(record + "\n")
                        if (target.label == "boundary" && record.endsWith("\tok")) {
                            val (card, locator) = withContext(Dispatchers.Main) {
                                activity.currentTranslationState as TranslationCardState.Success to
                                    checkNotNull(activity.translationLocatorForTesting)
                            }
                            graph.learningRecords.saveTranslationFavorite(
                                sourceText = card.sourceText, result = card.result, bookId = book.id,
                                bookTitle = book.title, locatorJson = locator
                            )
                            val saved = graph.database.learningDao().allTranslationFavorites().single { it.bookId == book.id }
                            savedLocation = checkNotNull(saved.locatorJson)
                            check(org.json.JSONObject(saved.locatorJson!!).getJSONObject("locations").getInt("position") == 9)
                            check(saved.sourceText == card.sourceText)
                        }
                    }
                    withContext(Dispatchers.Main) { activity.dismissTranslationForTesting() }
                    scene.moveToState(Lifecycle.State.CREATED)
                    scene.moveToState(Lifecycle.State.RESUMED)
                    delay(900)
                    capture("external-pdf-foreground")
                    check(withContext(Dispatchers.Main) { currentPage(activity) } == 89)
                }
                unchanged("exit")
                launch().use { scene ->
                    val activity = waitForPdf(scene, pages = 94)
                    delay(1_600)
                    capture("external-pdf-reopen")
                    check(withContext(Dispatchers.Main) { currentPage(activity) } == 89)
                }
                unchanged("reopen")
                val destination = Intent(app, ReaderActivity::class.java)
                    .putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
                    .putExtra(ReaderActivity.EXTRA_INITIAL_LOCATOR, checkNotNull(savedLocation) { issues.joinToString() })
                ActivityScenario.launch<ReaderActivity>(destination).use { scene ->
                    val activity = waitForPdf(scene, pages = 94)
                    delay(1800)
                    capture("external-pdf-favorite-return")
                    check(withContext(Dispatchers.Main) { currentPage(activity) } == 8)
                }
                unchanged("favorite-return")
                check(issues.isEmpty()) { issues.joinToString() }
            } finally {
                graph.bookService.delete(book.id)
            }
        } finally {
            graph.translationService = original
            graph.translationSettings.updateQuickTranslationEnabled(preferences.quickTranslationEnabled)
            graph.translationSettings.updateQuickTranslationUnit(preferences.quickTranslationUnit)
            graph.appSettings.updateLayoutMode(layout)
            sample.delete()
        }
    }
}
