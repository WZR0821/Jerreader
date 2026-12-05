package com.jerreader.android.library

import com.jerreader.android.comic.ComicReadingDirection
import com.jerreader.shared.manga.ScreenshotBatchItem
import com.jerreader.shared.manga.ScreenshotBlankKind
import com.jerreader.shared.manga.ScreenshotBox
import com.jerreader.shared.manga.ScreenshotDuplicate
import com.jerreader.shared.manga.ScreenshotPiece
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Where added pictures go in a screenshot comic (2.6.0). */
enum class ScreenshotAppendPosition(val title: String) {
    END("加到末尾"),
    AFTER_CURRENT("插到当前页之后")
}

/** One page of the new copy when pictures are added: an old page kept as it is, or a new one. */
sealed interface ScreenshotPageSource {
    data class Old(val index: Int) : ScreenshotPageSource
    data class New(val index: Int) : ScreenshotPageSource
}

/** A language a screenshot comic can be read in, as the confirmation page offers it. */
data class ScreenshotComicLanguage(val code: String, val title: String)

/**
 * The plain rules of 截图成册 around the shared `ScreenshotComicRules`
 * (2.6.0): what the confirmation page starts with and says, and where pages
 * go when pictures are added. No Android types, so JVM tests run them.
 */
object ScreenshotComicPlanning {
    /** Most pictures one batch takes: each keeps about 1 MB of summary until the comic is written. */
    const val MAX_PICTURES = 100

    /** The ComicInfo.xml `<Notes>` of a screenshot comic, before an ID of its own. */
    const val NOTES_PREFIX = "Jerreader 截图漫画 "

    /** 日语 first: most comics read in Jerreader are Japanese. */
    val languages = listOf(
        ScreenshotComicLanguage("ja", "日语"),
        ScreenshotComicLanguage("zh", "中文"),
        ScreenshotComicLanguage("en", "英语")
    )

    const val DEFAULT_LANGUAGE = "ja"

    /** The three ways, in the confirmation page's and the reader's order. */
    val directions = listOf(
        ComicReadingDirection.RIGHT_TO_LEFT,
        ComicReadingDirection.LEFT_TO_RIGHT,
        ComicReadingDirection.WEBTOON
    )

    /** 截图漫画 yyyy-MM-dd, the day in [zone]. */
    fun defaultTitle(epochMillis: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val calendar = Calendar.getInstance(zone, Locale.ROOT).apply { timeInMillis = epochMillis }
        return String.format(
            Locale.ROOT,
            "截图漫画 %04d-%02d-%02d",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH)
        )
    }

    /** The title typed, or the default when it is blank. */
    fun title(typed: String, epochMillis: Long, zone: TimeZone = TimeZone.getDefault()): String =
        typed.trim().ifEmpty { defaultTitle(epochMillis, zone) }

    /**
     * The way the confirmation page starts with: 竖向条漫 when the batch
     * looks like one (`ScreenshotBatch.suggestWebtoon`), else by language
     * (right to left for Japanese).
     */
    fun suggestedDirection(suggestWebtoon: Boolean, language: String?): ComicReadingDirection =
        if (suggestWebtoon) ComicReadingDirection.WEBTOON else ComicReadingDirection.fallback(language)

    /** Black, blank and identical pictures start left out; everything else, similar ones too, goes in. */
    fun includedByDefault(item: ScreenshotBatchItem): Boolean = item.kept

    /** The short mark on a picture's tile; null for none. */
    fun mark(item: ScreenshotBatchItem): String? = when {
        item.blank == ScreenshotBlankKind.BLACK -> "黑屏"
        item.blank == ScreenshotBlankKind.SOLID -> "空白"
        item.duplicate == ScreenshotDuplicate.IDENTICAL -> "重复"
        item.duplicate == ScreenshotDuplicate.SIMILAR -> "疑似重复"
        else -> null
    }

    /** What the mark means, said once above the pictures. */
    fun explanation(item: ScreenshotBatchItem): String? = when {
        item.blank == ScreenshotBlankKind.BLACK -> "这张是黑屏，可能是禁止截图的 App"
        item.blank == ScreenshotBlankKind.SOLID -> "这张是空白图，没有内容"
        item.duplicate == ScreenshotDuplicate.IDENTICAL && item.duplicateOfExisting >= 0 ->
            "书里已有这一页（第 ${item.duplicateOfExisting + 1} 页）"
        item.duplicate == ScreenshotDuplicate.IDENTICAL -> "和前面一张完全相同"
        item.duplicate == ScreenshotDuplicate.SIMILAR && item.duplicateOfExisting >= 0 ->
            "疑似重复：和书里第 ${item.duplicateOfExisting + 1} 页很像"
        item.duplicate == ScreenshotDuplicate.SIMILAR -> "疑似重复：和前面一张很像"
        else -> null
    }

    /**
     * The lines above the grid: how many pictures go in and, per kind of
     * mark, how many and what was done with them.
     */
    fun summary(items: List<ScreenshotBatchItem>, included: List<Boolean>): List<String> {
        val lines = mutableListOf("共 ${items.size} 张，收入 ${included.count { it }} 张。长按拖动调整顺序，点一下切换收与不收。")
        val black = items.count { it.blank == ScreenshotBlankKind.BLACK }
        val solid = items.count { it.blank == ScreenshotBlankKind.SOLID }
        val identical = items.count { it.blank == ScreenshotBlankKind.NONE && it.duplicate == ScreenshotDuplicate.IDENTICAL }
        val similar = items.count { it.blank == ScreenshotBlankKind.NONE && it.duplicate == ScreenshotDuplicate.SIMILAR }
        if (black > 0) lines += "$black 张是黑屏，可能是禁止截图的 App，默认不收。"
        if (solid > 0) lines += "$solid 张是空白图，默认不收。"
        if (identical > 0) lines += "$identical 张与其他图片完全相同，已跳过。"
        if (similar > 0) lines += "$similar 张疑似重复，请自己决定收不收。"
        return lines
    }

    /** Where added pages start: after the last page, or after the page being read. */
    fun insertionIndex(position: ScreenshotAppendPosition, currentPage: Int, oldPageCount: Int): Int = when (position) {
        ScreenshotAppendPosition.END -> oldPageCount
        ScreenshotAppendPosition.AFTER_CURRENT -> (currentPage + 1).coerceIn(0, oldPageCount)
    }

    /** The new copy's pages: old pages before [insertAt], the new ones, then the rest of the old. */
    fun pageSources(oldPageCount: Int, newPageCount: Int, insertAt: Int): List<ScreenshotPageSource> {
        val at = insertAt.coerceIn(0, oldPageCount)
        return (0 until at).map { ScreenshotPageSource.Old(it) } +
            (0 until newPageCount).map { ScreenshotPageSource.New(it) } +
            (at until oldPageCount).map { ScreenshotPageSource.Old(it) }
    }

    /** For every old page, where it is in the new copy (old pages are copied as they are, so all are found). */
    fun oldPageMapping(oldPageCount: Int, newPageCount: Int, insertAt: Int): List<Int?> {
        val at = insertAt.coerceIn(0, oldPageCount)
        return List(oldPageCount) { page -> if (page < at) page else page + newPageCount }
    }

    /** Page layout: one page per picture, cut to its own box (indices into the chosen order). */
    fun pagePieces(boxes: List<ScreenshotBox>): List<List<ScreenshotPiece>> =
        boxes.mapIndexed { index, box -> listOf(ScreenshotPiece(index, box)) }

    /**
     * When a picture was taken, from EXIF's `DateTimeOriginal` (or
     * `DateTime`): "yyyy:MM:dd HH:mm:ss", in [offset] ("+09:00") when EXIF
     * gives one, else in [zone]. Null for anything else.
     */
    fun exifTime(value: String?, offset: String?, zone: TimeZone = TimeZone.getDefault()): Long? {
        val match = EXIF_TIME.matchEntire(value?.trim() ?: return null) ?: return null
        val (year, month, day, hour, minute, second) = match.destructured
        val parsedZone = offset?.trim()?.let { EXIF_OFFSET.matchEntire(it) }?.let { found ->
            TimeZone.getTimeZone("GMT" + found.value)
        } ?: zone
        val numbers = listOf(year, month, day, hour, minute, second).map { it.toIntOrNull() ?: return null }
        if (numbers[0] < 1970 || numbers[1] !in 1..12 || numbers[2] !in 1..31 ||
            numbers[3] !in 0..23 || numbers[4] !in 0..59 || numbers[5] !in 0..60
        ) return null
        return Calendar.getInstance(parsedZone, Locale.ROOT).apply {
            clear()
            set(numbers[0], numbers[1] - 1, numbers[2], numbers[3], numbers[4], numbers[5])
        }.timeInMillis
    }

    private val EXIF_TIME = Regex("""(\d{4}):(\d{2}):(\d{2}) (\d{2}):(\d{2}):(\d{2})""")
    private val EXIF_OFFSET = Regex("""[+-]\d{2}:\d{2}""")
}
