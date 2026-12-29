package com.jerreader.android.reader

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import com.jerreader.android.data.ReadingAnnotationEntity
import com.jerreader.shared.library.ReaderLayoutMode
import com.jerreader.shared.library.LibraryBackupScope
import java.io.File
import kotlinx.coroutines.runBlocking
import android.graphics.PointF
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.LemmaConfidence
import com.jerreader.shared.lexical.WordAnalysis
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.lexical.WordSelectionSource
import com.jerreader.shared.library.ReaderTapArbitration.OutsideTapSetting
import com.jerreader.shared.translation.MockTranslationService
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationService
import com.jerreader.shared.ui.TranslationCardState
import com.jerreader.shared.ui.WordLookupCardState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

internal class CountingTapService : TranslationService {
    override val identifier = "uncached-marked-tap"
    val calls = AtomicInteger()
    override suspend fun translate(request: TranslationRequest) =
        MockTranslationService().also { calls.incrementAndGet() }.translate(request)
}

internal fun previousWordCard(meaning: String = "散步，步行") = WordLookupCardState.Success(
    WordAnalysis("散歩", "散歩", "散歩", listOf("散歩"), LanguageCode.JAPANESE,
        LemmaConfidence.EXACT, 0, 2, WordSelectionSource.SHORT_TAP, "散歩した。"),
    WordExplanation("散歩", "散歩", "さんぽ", LanguageCode.JAPANESE, "名词", listOf(meaning),
        providerIdentifier = "mock")
)

/** Real taps on the rendered mark. The prior card has an unrelated source and no cache. */
internal suspend fun checkMarkedTap(
    activity: ReaderActivity, label: String, service: CountingTapService, id: String,
    point: suspend () -> PointF, tap: (PointF) -> Unit
) {
    val settings = (activity.application as JerreaderApplication).graph.translationSettings
    val original = settings.preferences.value
    try {
        for (prior in listOf("none", "translation", "word", "close")) {
            val close = prior == "close"
            settings.updateWindowOutsideTap(if (close) OutsideTapSetting.CLOSE_ONLY else OutsideTapSetting.LOOKUP_NEW)
            settings.updateQuickTranslationEnabled(prior != "word")
            withContext(Dispatchers.Main) { activity.closeReaderWindow() }
            delay(550)
            val target = point()
            withContext(Dispatchers.Main) {
                when (prior) {
                    "none" -> Unit
                    "word" -> activity.showWordLookupForTesting(previousWordCard())
                    else -> activity.showTranslationForTesting(TranslationCardState.Loading("An unrelated sentence."))
                }
            }
            delay(750)
            withContext(Dispatchers.Main) {
                check(activity.isReaderWindowOpen() == (prior != "none"))
                if (prior != "none") {
                    val box = checkNotNull(activity.translationCardFrameForTesting)
                    if (box.contains(target.x, target.y)) {
                        val viewport = checkNotNull(activity.translationViewportForTesting)
                        val top = if (target.y < viewport.centerY()) viewport.bottom - box.height() else viewport.top
                        activity.dragTranslationCardForTesting(0f, top - box.top)
                    }
                }
            }
            delay(500)
            withContext(Dispatchers.Main) {
                if (prior != "none") check(!checkNotNull(activity.translationCardFrameForTesting).contains(target.x, target.y))
            }
            val before = service.calls.get()
            withContext(Dispatchers.Main) {
                check(!activity.annotationEditorVisibleForTesting && activity.annotationEditorForTesting == null)
            }
            tap(target)
            withTimeout(5000) {
                while (!withContext(Dispatchers.Main) { if (close) !activity.isReaderWindowOpen() else activity.annotationEditorForTesting != null })
                    delay(80)
            }
            delay(850)
            withContext(Dispatchers.Main) {
                check(activity.annotationEditorVisibleForTesting == !close) { "$label $prior: dialog visibility" }
                val opened = activity.annotationEditorForTesting?.second
                check(if (close) opened == null else opened == id) { "$label $prior: $opened != $id" }
                check(!activity.isReaderWindowOpen()) { "$label $prior: card under note" }
                check(service.calls.get() == before) { "$label $prior: translated a saved note" }
                if (!close) activity.dismissAnnotationEditorForTesting()
            }
            withTimeout(5_000) {
                while (withContext(Dispatchers.Main) {
                    activity.annotationEditorVisibleForTesting || activity.annotationEditorForTesting != null
                }) delay(80)
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("markedTap", "$label prior=$prior expected=$id editor=${!close} card=false requests=$before->${service.calls.get()}")
            })
        }
    } finally {
        settings.updateWindowOutsideTap(original.windowOutsideTap)
        settings.updateQuickTranslationEnabled(original.quickTranslationEnabled)
    }
}

// Select these two classes in order and in separate instrumentation processes.
// Running the ordinary reader suites in one process must not depend on a restart.
class RestoredNoteFirstLaunchTest {
    @Test fun mergedSourcesIntoExistingHistoriesAndLaterFields() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val folder = File(runner.targetContext.cacheDir, "restored-source-test").apply { check(mkdirs() || isDirectory) }
        val test = com.jerreader.android.backup.LearningBackupRoundTripTest()
        test.setUp()
        try { test.mergedSourcesIntoExistingHistoriesAndLaterFields(folder) } finally { test.tearDown() }
        val pid = android.os.Process.myPid()
        File(folder, "pid").writeText(pid.toString())
        runner.sendStatus(2, Bundle().apply { putString("history", "DISK-11 write pid=$pid") })
    }
    @Test fun emptyEpubNotesBA() = ReaderWindowTest().epubNote(false, "emptyBA")
    @Test fun emptyEpubNotesAB() = ReaderWindowTest().epubNote(false, "emptyAB")
    @Test fun emptyPdfNotesBA() = ReaderPdfTapTranslationTest().pdfNote(false, "emptyBA")
    @Test fun emptyPdfNotesAB() = ReaderPdfTapTranslationTest().pdfNote(false, "emptyAB")
    @Test fun independentEpubNotesAB() = ReaderWindowTest().epubNote(false, "AB")
    @Test fun independentEpubNotesBA() = ReaderWindowTest().epubNote(false, "BA")
    @Test fun independentPdfNotesAB() = ReaderPdfTapTranslationTest().pdfNote(false, "AB")
    @Test fun independentPdfNotesBA() = ReaderPdfTapTranslationTest().pdfNote(false, "BA")
    @Test fun restoredEpubNote() = ReaderWindowTest().epubNote(false)
    @Test fun restoredPdfNote() = ReaderPdfTapTranslationTest().pdfNote(false)
}

class RestoredNoteFreshProcessTest {
    @Test fun readRestoredSourcesInFreshProcess() = runBlocking<Unit> {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val folder = File(context.cacheDir, "restored-source-test")
        val before = File(folder, "pid").readText().toInt()
        val pid = android.os.Process.myPid()
        check(pid != before)
        for (i in 0..3) {
            val path = File(folder, "db-$i.sqlite")
            check(path.isFile)
            val db = androidx.room.Room.databaseBuilder(context,
                com.jerreader.android.data.JerreaderDatabase::class.java, path.absolutePath).build()
            try {
                val count = db.learningDao().allWords().single().lookupCount
                val seen = db.learningDao().allEncounters().single().seenCount
                check(count == 11 && seen == 11)
                runner.sendStatus(2, Bundle().apply {
                    putString("history", "DISK-11 read pid=$pid previous=$before plan=$i lookup=$count seen=$seen")
                })
            } finally { db.close() }
        }
        folder.deleteRecursively()
    }
    @Test fun emptyEpubNotesBA() = ReaderWindowTest().epubNote(true, "emptyBA")
    @Test fun emptyEpubNotesAB() = ReaderWindowTest().epubNote(true, "emptyAB")
    @Test fun emptyPdfNotesBA() = ReaderPdfTapTranslationTest().pdfNote(true, "emptyBA")
    @Test fun emptyPdfNotesAB() = ReaderPdfTapTranslationTest().pdfNote(true, "emptyAB")
    @Test fun independentEpubNotesAB() = ReaderWindowTest().epubNote(true, "AB")
    @Test fun independentEpubNotesBA() = ReaderWindowTest().epubNote(true, "BA")
    @Test fun independentPdfNotesAB() = ReaderPdfTapTranslationTest().pdfNote(true, "AB")
    @Test fun independentPdfNotesBA() = ReaderPdfTapTranslationTest().pdfNote(true, "BA")
    @Test fun restoredEpubNoteAfterRelaunch() = ReaderWindowTest().epubNote(true)
    @Test fun restoredPdfNoteAfterRelaunch() = ReaderPdfTapTranslationTest().pdfNote(true)
}

// Each format runs as two consecutive instrumentation invocations on the same temporary emulator.
// A different PID and the original annotation ID are required on the second tap.
internal fun restoredNoteScenario(
    format: String, afterRestart: Boolean, order: String?,
    create: (File) -> Unit, open: suspend (ActivityScenario<ReaderActivity>) -> ReaderActivity,
    save: suspend (ReaderActivity, String) -> ReadingAnnotationEntity,
    tap: suspend (ReaderActivity) -> Unit, capture: (String) -> Unit
) = runBlocking<Unit> {
    val runner = InstrumentationRegistry.getInstrumentation()
    val context = runner.targetContext
    val graph = (context.applicationContext as JerreaderApplication).graph
    val tag = if (order == null) format else "$format-$order"
    val empty = order?.startsWith("empty") == true
    val labels = if (order?.endsWith("BA") == true) listOf("乙的独立笔记", "甲的独立笔记") else listOf("甲的独立笔记", "乙的独立笔记")
    val expected = if (order == null) "补写的正文" else labels.joinToString("\n\n——\n\n")
    val marker = File(context.cacheDir, "restored-note-$tag.txt")
    val pid = android.os.Process.myPid()
    val previous = if (afterRestart) marker.readLines() else emptyList()
    val bookId = if (afterRestart) {
        check(previous[0].toInt() != pid) { "The second tap must be in a fresh app process" }
        previous[1]
    } else {
        val file = File.createTempFile("note-test-", ".$format", context.cacheDir)
        try {
            create(file)
            graph.importService.importPublication(Uri.fromFile(file)).book.id
        } finally { file.delete() }
    }
    val dao = graph.database.readerRecordDao()
    val oldService = graph.translationService
    val oldLayout = graph.appSettings.preferences.value.layoutMode
    val service = CountingTapService()
    try {
        graph.translationService = service
        graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
        val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK_ID, bookId)
        ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
            val activity = open(scenario)
            if (!afterRestart) {
                val note = save(activity, bookId)
                val folder = File(context.cacheDir, "restore-${note.id}").apply { mkdirs() }
                try {
                    val other = java.util.UUID.randomUUID().toString()
                    val ids = if (empty) listOf(note.id, other, note.id) else listOf(note.id, other)
                    val versions = when {
                        order == null -> listOf("", "旧笔记", "补写的正文")
                        empty -> listOf("") + labels
                        else -> labels
                    }
                    val archives = versions.mapIndexed { i, text ->
                        if (order == null) {
                            dao.updateAnnotation(note.id, text, note.color, note.updatedAtEpochMillis + 1000L * i)
                        } else {
                            dao.deleteAnnotation(if (i == 0) note.id else ids[i - 1])
                            val offset = when {
                                text.isEmpty() -> 0L
                                empty -> if (text.startsWith("乙")) 1000L else 2000L
                                else -> if (text.startsWith("甲")) 1000L else 2000L
                            }
                            val time = note.updatedAtEpochMillis + offset
                            dao.upsertAnnotation(note.copy(id = ids[i], noteText = text, updatedAtEpochMillis = time))
                        }
                        val file = File(folder, "$i.jerbackup.zip")
                        file.outputStream().use { graph.backupService.writeArchiveTo(it, setOf(LibraryBackupScope.READING)) }
                        file
                    }
                    dao.deleteAnnotation(if (order == null) note.id else ids.last())
                    for ((step, file) in (archives + archives).withIndex()) {
                        graph.backupService.restore(Uri.fromFile(file))
                        if (empty && (step == 1 || step == 5)) {
                            val row = dao.allAnnotations().single { it.bookId == bookId }
                            check(row.id == note.id && row.noteText == (if (step == 1) labels.first() else expected))
                            val zip = File(folder, "export-$step.jerbackup.zip")
                            zip.outputStream().use { graph.backupService.writeArchiveTo(it, setOf(LibraryBackupScope.READING)) }
                            java.util.zip.ZipFile(zip).use { archive ->
                                val json = archive.getInputStream(archive.getEntry("reading/records.json")).bufferedReader().use { it.readText() }
                                val all = org.json.JSONObject(json).getJSONArray("annotations")
                                check((0 until all.length()).map { all.getJSONObject(it) }.single { it.getString("id") == note.id }
                                    .getString("noteSourceId") == other)
                            }
                            dao.deleteAnnotation(note.id)
                            graph.backupService.restore(Uri.fromFile(zip))
                            check(dao.allAnnotations().single { it.bookId == bookId }.noteText == row.noteText)
                        }
                    }
                } finally { folder.deleteRecursively() }
                marker.writeText("$pid\n$bookId\n${note.id}")
            }
            val saved = dao.allAnnotations().single { it.bookId == bookId }
            check(saved.id == marker.readLines()[2] && saved.noteText == expected)
            delay(1800)
            tap(activity)
            val editor = withTimeout(8_000) {
                while (!withContext(Dispatchers.Main) { activity.annotationEditorVisibleForTesting }) delay(80)
                withContext(Dispatchers.Main) { checkNotNull(activity.annotationEditorForTesting) }
            }
            check(editor.second == saved.id && editor.third == saved.noteText && service.calls.get() == 0)
            val stage = if (afterRestart) "relaunch" else "restore"
            capture("note-$tag-$stage")
            runner.sendStatus(2, Bundle().apply {
                val record = if (order == null) "MERGE-TAP $format $stage pid=$pid id=" + editor.second +
                    " body=" + editor.third + " requests=0" else
                    (if (empty) "NOTE-12 " else "NOTE-11 ") + "$format $order $stage both=1 requests=0 pid=$pid id=" + editor.second
                putString("noteTap", record)
            })
            withContext(Dispatchers.Main) { activity.dismissAnnotationEditorForTesting() }
        }
        if (afterRestart) {
            graph.bookService.delete(bookId)
            marker.delete()
        }
    } finally {
        graph.translationService = oldService
        graph.appSettings.updateLayoutMode(oldLayout)
    }
}
