package com.jerreader.android.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jerreader.android.AppGraph
import com.jerreader.android.comic.ComicReaderActivity
import com.jerreader.android.library.BookCoverCache
import com.jerreader.android.library.coverSampleSize
import com.jerreader.android.reader.ReaderActivity
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.learning.VocabularyStatus
import com.jerreader.shared.ui.JerreaderGlyph
import com.jerreader.shared.ui.JerreaderIcon
import com.jerreader.shared.ui.JerreaderLearningChip
import com.jerreader.shared.ui.jerreaderPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// 2.7.0: what the learning screens share to go back into a book ("回到原文", "继续读"), to show a
// comic crop or a cover, and to mark a word inside its sentence. The iOS counterpart is
// LearningReaderLink.swift.

// MARK: - Going back into a book

/**
 * Test hook, null in the app. The debug-only `LearningUiFixtureActivity` sets it while it is open: its books
 * are not publications, so [openLearningSource] hands the request (book, place, balloon to outline) to this
 * instead of starting a reader that would fail. It answers like [openLearningSource]: false for a book that
 * is no longer on the shelf.
 */
@Volatile
var learningSourceOpener: (suspend (Context, AppGraph, String, String?, String?) -> Boolean)? = null

/**
 * Opens the reader at a place. A book opens in [ReaderActivity] at [locatorJson]; a comic opens in
 * [ComicReaderActivity] at the page [locatorJson] names and, with [flashRegionJson], outlines that
 * balloon for about a second. A null [locatorJson] opens where the reader left off.
 *
 * Returns false, and does nothing, when the book is no longer on the shelf. Call it from the main
 * thread (a composition scope): it starts the activity itself.
 */
suspend fun openLearningSource(
    context: Context,
    graph: AppGraph,
    bookId: String,
    locatorJson: String?,
    flashRegionJson: String? = null,
    pageIndex: Int? = null
): Boolean {
    learningSourceOpener?.let { return it(context, graph, bookId, locatorJson, flashRegionJson) }
    val source = graph.repository.book(bookId) ?: return false
    val intent = if (source.sourceFormat.equals(BookFormat.COMIC_SOURCE_FORMAT, ignoreCase = true)) {
        Intent(context, ComicReaderActivity::class.java)
            .putExtra(ComicReaderActivity.EXTRA_BOOK_ID, bookId)
            .apply {
                learningComicLocator(locatorJson, pageIndex)?.let { putExtra(ComicReaderActivity.EXTRA_INITIAL_LOCATOR, it) }
                if (flashRegionJson != null) putExtra(ComicReaderActivity.EXTRA_FLASH_REGION, flashRegionJson)
            }
    } else {
        // The reader picks its PDF or EPUB fragment factory from the declared format before it has
        // loaded the book; without it a PDF opened from here was restored as an EPUB.
        Intent(context, ReaderActivity::class.java)
            .putExtra(ReaderActivity.EXTRA_BOOK_ID, bookId)
            .putExtra(ReaderActivity.EXTRA_SOURCE_FORMAT, source.sourceFormat)
            .apply { if (locatorJson != null) putExtra(ReaderActivity.EXTRA_INITIAL_LOCATOR, locatorJson) }
    }
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
    return true
}

// Page indices in the learning tables and the comic reader are both zero-based.
internal fun learningComicLocator(locator: String?, pageIndex: Int?): String? =
    if (pageIndex != null && pageIndex >= 0) "{\"page\":$pageIndex}" else locator

// MARK: - Crops and covers

/** Decoded crops, shared across rows and screen revisits (crops are at most 640 on the long side). */
private object LearningCropCache {
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    suspend fun load(file: File): Bitmap? = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext null
        val key = "${file.absolutePath}:${file.lastModified()}:${file.length()}"
        cache.get(key)?.let { return@withContext it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = coverSampleSize(bounds.outWidth, bounds.outHeight, 800) }
        )
        decoded?.also { cache.put(key, it) }
    }
}

/**
 * A comic crop (`learning_media`) shown as an image. The whole crop at full width and at most
 * [maxHeight] tall, or with [thumbnail] the 44 dp rounded square of a row. A crop that is missing or
 * not decoded yet is a muted block.
 */
@Composable
fun LearningCropImage(
    graph: AppGraph,
    fileName: String?,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 180.dp,
    thumbnail: Boolean = false
) {
    val palette = jerreaderPalette
    val bitmap by produceState<Bitmap?>(null, fileName) {
        value = null
        val file = withContext(Dispatchers.IO) { graph.learningRecords.cropFile(fileName) }
        value = file?.let { LearningCropCache.load(it) }
    }
    val shape = RoundedCornerShape(if (thumbnail) 8.dp else 10.dp)
    val cap = maxHeight
    if (thumbnail) {
        Box(
            modifier
                .size(44.dp)
                .clip(shape)
                .background(palette.mutedSurface)
                .border(0.5.dp, palette.line, shape)
                .semantics { contentDescription = "裁图" }
        ) {
            bitmap?.let {
                Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
    } else {
        BoxWithConstraints(
            modifier.fillMaxWidth().semantics { contentDescription = "漫画裁图" },
            contentAlignment = Alignment.Center
        ) {
            val loaded = bitmap
            if (loaded != null) {
                val ratio = loaded.width.toFloat() / loaded.height.coerceAtLeast(1)
                val shownWidth = minOf(maxWidth, cap * ratio)
                Image(
                    loaded.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .width(shownWidth)
                        .aspectRatio(ratio)
                        .clip(shape)
                        .border(0.5.dp, palette.line, shape),
                    contentScale = ContentScale.Fit
                )
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(minOf(cap, 90.dp))
                        .clip(shape)
                        .background(palette.mutedSurface)
                )
            }
        }
    }
}

/**
 * A book's cover as a small image: [width] wide and 1.4 times that tall, with a muted block and a
 * book glyph while the cover is missing or loading.
 */
@Composable
fun LearningBookCover(
    graph: AppGraph,
    coverFileName: String?,
    modifier: Modifier = Modifier,
    width: Dp = 36.dp,
    /** The book itself: with no cover image the generated ink-wash cover is drawn, as iOS `LibraryBookCoverView` does. */
    book: com.jerreader.shared.library.LibraryBook? = null
) {
    val palette = jerreaderPalette
    val bitmap by produceState<Bitmap?>(null, coverFileName) {
        value = null
        value = coverFileName?.let { BookCoverCache.load(graph.publicationStore.resolveCover(it)) }
    }
    Box(
        modifier
            .size(width, width * 1.4f)
            .clip(RoundedCornerShape(5.dp))
            .background(palette.mutedSurface),
        contentAlignment = Alignment.Center
    ) {
        val cover = bitmap
        if (cover != null) {
            Image(cover.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (book != null) {
            com.jerreader.shared.ui.JerreaderBookPlaceholder(book)
        } else {
            JerreaderGlyph(JerreaderIcon.BOOK_CLOSED, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f), Modifier.size(width * 0.45f))
        }
    }
}

// MARK: - Status

/** The four states of the status bar, in its order (新词｜学习中｜熟悉｜已掌握). */
val learningStatusBarOrder: List<VocabularyStatus> = listOf(
    VocabularyStatus.NEW, VocabularyStatus.LEARNING, VocabularyStatus.FAMILIAR, VocabularyStatus.KNOWN
)

/**
 * The colours of a vocabulary status (SPEC §2.2): 已掌握 jade, 学习中 the accent, 熟悉 amber,
 * 新词 ink, 已忽略 grey.
 */
@Composable
fun VocabularyStatus.tint(): Color {
    val palette = jerreaderPalette
    return when (this) {
        VocabularyStatus.KNOWN -> palette.jade
        VocabularyStatus.LEARNING -> palette.accent
        VocabularyStatus.FAMILIAR -> palette.gold
        VocabularyStatus.NEW -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f)
        VocabularyStatus.IGNORED -> palette.secondaryText.copy(alpha = palette.secondaryText.alpha * 0.7f)
    }
}

/** The status as a small rounded label: its title on its own tint. */
@Composable
fun LearningStatusChip(status: VocabularyStatus, modifier: Modifier = Modifier) {
    JerreaderLearningChip(text = status.title, modifier = modifier, tint = status.tint())
}

// MARK: - Text

/** `在 X 本书里见过 Y 次`, or null when the word was never seen at a place (iOS `learningSeenLine`). */
fun learningSeenLine(bookCount: Int, seenTotal: Int): String? =
    if (seenTotal > 0) "在 ${maxOf(bookCount, 1)} 本书里见过 $seenTotal 次" else null

/** The ground colour of a word marked inside its sentence when the caller passes none. */
private val LearningHighlightFallback = Color(0xFF3B6EA8)

/**
 * The sentence with the word as written there ([surface]) on a tinted ground; with no surface, or
 * one the sentence does not hold, the word's own form in bold wherever it occurs (iOS
 * `LearningSentenceMarkup`). Pass the page's accent as [tint] to follow the theme.
 */
fun learningHighlighted(
    sentence: String,
    surface: String?,
    word: String,
    tint: Color = LearningHighlightFallback
): AnnotatedString {
    val written = surface?.trim().orEmpty()
    if (written.isNotEmpty()) {
        val start = sentence.indexOf(written)
        if (start >= 0) {
            return buildAnnotatedString {
                append(sentence)
                addStyle(SpanStyle(background = tint.copy(alpha = 0.22f)), start, start + written.length)
            }
        }
    }
    val needle = word.trim()
    return buildAnnotatedString {
        append(sentence)
        if (needle.isNotEmpty()) {
            var from = 0
            while (from < sentence.length) {
                val at = sentence.indexOf(needle, from)
                if (at < 0) break
                addStyle(SpanStyle(fontWeight = FontWeight.Bold), at, at + needle.length)
                from = at + needle.length
            }
        }
    }
}
