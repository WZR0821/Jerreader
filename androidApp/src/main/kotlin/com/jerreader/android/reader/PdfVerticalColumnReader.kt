package com.jerreader.android.reader

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import com.jerreader.android.comic.MangaPageTextReader
import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.pdf.PdfColumnRecognizer
import com.jerreader.shared.pdf.PdfOcrLine
import com.jerreader.shared.pdf.PdfVerticalColumnReading
import java.nio.charset.Charset
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * A vertical scanned page by columns (2.7.0 SPEC 3.2): one [lines] entry per
 * column, right to left, for `PdfOcrTextSelector`, and the page's [text]
 * (the columns joined in reading order). The reader's columns are rebuilt
 * from ML Kit's whole-page pass ([verticalOcrColumns]); [PdfVerticalColumnReader]
 * (each column read again) is not called by the reader.
 */
internal class PdfVerticalColumns(
    val lines: List<PdfOcrLine>,
    val text: String,
    val decision: PdfVerticalColumnReading.Decision,
    /** Which crop each column was read from, for the evaluation log (empty for rebuilt columns). */
    val tries: List<String>,
    /** Columns found; [lines] has fewer when a column read nothing (more when lines that are not vertical follow). */
    val columnCount: Int,
    /** Ruby characters left out of rebuilt columns, for the evaluation log. */
    val rubyDropped: Int = 0
)

/**
 * Not called by the reader (2.7.0 measured it on the emulator: slower than
 * ML Kit's own pass by 10 to 25 times and worse on taps; the reader rebuilds
 * ML Kit's pass instead, [verticalOcrColumns]). Kept as the Android twin of
 * iOS `PDFVerticalColumnReader` for comparison.
 *
 * 2.7.0 SPEC 3.2, Android: ML Kit's whole-page pass does not read vertical
 * Japanese on a scanned page. When that pass's lines are mostly vertical, or
 * it read little Japanese while the page's ink stands in columns, the page
 * is read again column by column the way comic text is read: the page's
 * contrast is stretched and the page straightened, its glyphs gathered into
 * columns with the comic page geometry (furigana marked and kept out), and
 * every column read twice at most from the page as printed. The crop
 * re-laid as one horizontal line (ML Kit reads rows) and the column's own
 * rectangle are tried in that order, the reading whose length is within 12 %
 * of the column's character cells winning, else the closest.
 *
 * The decisions and the geometry are shared code
 * ([PdfVerticalColumnReading], [PdfVerticalColumnGeometry]); this class adds
 * the bitmap, ML Kit, and the thread: it runs on `Dispatchers.Default`
 * (the caller's `ocrPage` already does) and a cancelled caller stops it
 * between columns, and mid-column at ML Kit's task. It keeps no state; the
 * page cache belongs to the controller's OCR cache.
 *
 * Differences from iOS `PDFVerticalColumnReader`: the crops are tried
 * restacked first (the comic reader's order for ML Kit, which reads rows),
 * with no second recognizer to fall back to, and columns are read one at a
 * time (ML Kit queues its work anyway).
 */
internal class PdfVerticalColumnReader(
    private val attempts: List<String> = PdfVerticalColumnReading.columnAttempts
) {
    private val shiftJis = Charset.forName("Shift_JIS")

    /**
     * The page as column lines, or null when it is not a vertical page (or
     * nothing could be read from its columns): the caller keeps ML Kit's own
     * lines then. [recognized] are those lines (top-left unit boxes);
     * [languageTag] the reader's or the book's language, null when unknown;
     * [recognizer] the ML Kit client for it (Japanese, or Chinese).
     */
    suspend fun read(
        bitmap: Bitmap,
        recognized: List<PdfOcrLine>,
        languageTag: String?,
        recognizer: TextRecognizer
    ): PdfVerticalColumns? {
        if (PdfVerticalColumnReading.textLanguage(languageTag) == null) return null
        // The cheap tests first: a horizontal page never reaches the pixels.
        val decision = PdfVerticalColumnReading.verticalDecision(recognized)
        if (!PdfVerticalColumnReading.shouldAnalyzePage(decision, recognized)) return null
        val gray = withContext(Dispatchers.Default) { MangaPageTextReader.analysisGray(bitmap) }
        val page = PdfVerticalColumnReading.read(
            page = gray,
            recognized = recognized,
            languageTag = languageTag,
            recognizer = MlKitColumnRecognizer(recognizer),
            encodable = { character -> shiftJis.newEncoder().canEncode(character) },
            attempts = attempts
        )
        if (page.decision == PdfVerticalColumnReading.Decision.HORIZONTAL) return null
        return PdfVerticalColumns(
            lines = page.lines,
            text = page.lines.joinToString("") { it.text },
            decision = page.decision,
            tries = page.tries,
            columnCount = page.columnCount
        )
    }

    /** ML Kit on a crop of one column. */
    private class MlKitColumnRecognizer(private val recognizer: TextRecognizer) : PdfColumnRecognizer {
        override suspend fun transcript(crop: MangaGrayImage, factor: Double, restacked: Boolean): String? {
            val bitmap = withContext(Dispatchers.Default) { MangaPageTextReader.bitmap(crop, factor) }
            val text = recognize(bitmap) ?: return null
            val lines = text.textBlocks.flatMap { it.lines }
            val boxes = lines.mapNotNull { line ->
                line.boundingBox?.let { ColumnLineBox(line.text, it.left, it.top, it.right, it.bottom) }
            }
            // Without every box there is no order to go by: ML Kit's own.
            if (boxes.size != lines.size) return lines.joinToString("\n") { it.text }
            return orderedColumnText(boxes, verticalHint = !restacked)
        }

        /** Null when ML Kit failed; [bitmap] is recycled once ML Kit has finished with it, even when cancelled. */
        private suspend fun recognize(bitmap: Bitmap): Text? = suspendCancellableCoroutine { continuation ->
            val task = try {
                recognizer.process(InputImage.fromBitmap(bitmap, 0))
            } catch (error: Throwable) {
                bitmap.recycle()
                if (continuation.isActive) continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            task
                .addOnSuccessListener { result -> if (continuation.isActive) continuation.resume(result) }
                .addOnFailureListener { if (continuation.isActive) continuation.resume(null) }
                .addOnCompleteListener { bitmap.recycle() }
        }
    }
}

/** The lines of an ML Kit page pass as [RecognizedLineBox]es, block by block, line by line; lines without a box are left out. */
internal fun Text.recognizedLineBoxes(): List<RecognizedLineBox> =
    textBlocks.flatMap { it.lines }.mapNotNull { line ->
        line.boundingBox?.let { RecognizedLineBox(line.text, it.left, it.top, it.right, it.bottom) }
    }
