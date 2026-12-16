package com.jerreader.android.ui

import com.jerreader.android.data.SOURCE_BOOK
import com.jerreader.android.data.SOURCE_COMIC
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.shared.learning.VocabularyStatus
import com.jerreader.shared.learning.VocabularyStatusRules
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// 2.7.0 词句本 (docs/SPEC_2.7.0.md 7.2): the rules behind the list, the filters, the book shelf and the
// export, as pure values (no Compose, no Room) so they can be unit tested. They follow iOS
// `LearningOverview.swift` (NotebookWordItem, NotebookWordFilter, NotebookShelfBuilder, NotebookDataBuilder)
// rule for rule; ids are strings: a word's id is its lookupKey, a sentence's its favoriteKey, a book's its id.

/** One word of 词语, with what the list, the filters and the shelf read. */
data class NotebookWordItem(
    val lookupKey: String,
    val surface: String,
    val reading: String?,
    val definition: String,
    val status: VocabularyStatus,
    val isFavorite: Boolean,
    val isInHistory: Boolean,
    val lastLookedUpAt: Long,
    val bookIds: Set<String>,
    val hasSoundEffect: Boolean,
    val bookCount: Int,
    val seenTotal: Int,
    /** The latest crop among its encounters; the list branches on this, not on whether the source is a comic. */
    val cropFileName: String?,
    val isDue: Boolean,
    val activityAt: Long,
    val haystack: String,
    /** When it was last met in each book, for the shelf's order. */
    val bookActivity: Map<String, Long> = emptyMap(),
    /** 2.10.0: `N3` or `CET4` from the built-in lists (null: not on a list). */
    val levelLabel: String? = null,
    /** 2.10.0: the word came in through 整理 (an accepted AI suggestion). */
    val fromAI: Boolean = false,
    /** 2.10.0 R3: the word's 整理 item says 中日同形异义. */
    val isHomograph: Boolean = false
)

/** 来源 filter of 词语 (2.10.0): collected by hand, put in by 整理, or only looked up. */
enum class NotebookWordSource(val title: String) {
    ALL("全部"),
    FAVORITE("收藏"),
    AI("AI 整理"),
    LOOKED_UP("查过")
}

/** The level cycle of the filter menu: all, then Japanese levels, then English exams. */
val NOTEBOOK_LEVEL_CYCLE: List<String?> = listOf(null, "N5", "N4", "N3", "N2", "N1", "CET4", "CET6", "考研", "IELTS", "TOEFL", "GRE")

/** The menu on the right of 词语's status bar. */
enum class NotebookWordMenuFilter(val title: String) {
    NONE("全部"),
    IGNORED("已忽略"),
    RECENT("最近查过"),
    SOUND_EFFECT("拟声词")
}

data class NotebookWordQuery(
    val bookId: String? = null,
    /** One of the status bar's four; null is all (without 已忽略). */
    val status: VocabularyStatus? = null,
    val menu: NotebookWordMenuFilter = NotebookWordMenuFilter.NONE,
    val search: String = "",
    /** 2.10.0: `N3`, `CET4` ...; null = every level. */
    val level: String? = null,
    val source: NotebookWordSource = NotebookWordSource.ALL
)

object NotebookWordFilter {
    /**
     * The rows of 词语 for a query. 最近查过 lists the words in the lookup history, newest first; every
     * other view lists the notebook's words (collected, not 已忽略 unless asked for), the latest activity first.
     */
    fun apply(items: List<NotebookWordItem>, query: NotebookWordQuery): List<NotebookWordItem> {
        val term = query.search.trim()
        var result = items.filter { item ->
            if (query.bookId != null && query.bookId !in item.bookIds) return@filter false
            when (query.menu) {
                NotebookWordMenuFilter.RECENT -> item.isInHistory
                NotebookWordMenuFilter.IGNORED -> item.isFavorite && item.status == VocabularyStatus.IGNORED
                NotebookWordMenuFilter.SOUND_EFFECT ->
                    item.isFavorite && item.hasSoundEffect && item.status != VocabularyStatus.IGNORED &&
                        (query.status == null || item.status == query.status)
                NotebookWordMenuFilter.NONE ->
                    item.isFavorite && item.status != VocabularyStatus.IGNORED &&
                        (query.status == null || item.status == query.status)
            }
        }
        if (query.level != null) result = result.filter { it.levelLabel == query.level }
        result = when (query.source) {
            NotebookWordSource.ALL -> result
            NotebookWordSource.FAVORITE -> result.filter { it.isFavorite && !it.fromAI }
            NotebookWordSource.AI -> result.filter { it.fromAI }
            NotebookWordSource.LOOKED_UP -> result.filter { it.isInHistory }
        }
        if (term.isNotEmpty()) result = result.filter { it.haystack.contains(term, ignoreCase = true) }
        if (query.menu == NotebookWordMenuFilter.RECENT) {
            return result.sortedByDescending { it.lastLookedUpAt }
        }
        return result.sortedWith(compareByDescending<NotebookWordItem> { it.activityAt }.thenBy { it.lookupKey })
    }

    /**
     * The numbers on the status bar for a book (or all): the notebook's words by status. The bar shows the
     * four of [VocabularyStatus.NEW] to [VocabularyStatus.KNOWN]; 已忽略 has a count here but no tile.
     */
    fun statusCounts(items: List<NotebookWordItem>, bookId: String?): Map<VocabularyStatus, Int> {
        val counts = HashMap<VocabularyStatus, Int>()
        for (item in items) {
            if (!item.isFavorite) continue
            if (bookId != null && bookId !in item.bookIds) continue
            counts[item.status] = (counts[item.status] ?: 0) + 1
        }
        return counts
    }
}

/** How sentences of 句子与台词 are told apart (the 来源 menu). */
enum class NotebookSentenceSource(val title: String) {
    ALL("全部"),
    BOOK("小说原句"),
    COMIC("漫画台词")
}

data class NotebookSentenceItem(
    val favoriteKey: String,
    val sourceText: String,
    val translatedText: String,
    val bookId: String?,
    val bookTitle: String?,
    /** [SOURCE_BOOK] or [SOURCE_COMIC]. */
    val sourceKind: String,
    val cropFileName: String?,
    val locatorJson: String?,
    val pageIndex: Int?,
    val regionJson: String?,
    val isDue: Boolean,
    val updatedAt: Long,
    val haystack: String
)

object NotebookSentenceFilter {
    fun apply(
        items: List<NotebookSentenceItem>,
        bookId: String?,
        source: NotebookSentenceSource,
        search: String
    ): List<NotebookSentenceItem> {
        val term = search.trim()
        return items.filter { item ->
            if (bookId != null && item.bookId != bookId) return@filter false
            when (source) {
                NotebookSentenceSource.ALL -> Unit
                NotebookSentenceSource.BOOK -> if (item.sourceKind != SOURCE_BOOK) return@filter false
                NotebookSentenceSource.COMIC -> if (item.sourceKind != SOURCE_COMIC) return@filter false
            }
            term.isEmpty() || item.haystack.contains(term, ignoreCase = true)
        }.sortedByDescending { it.updatedAt }
    }
}

/** One cover of the shelf strip. */
data class NotebookShelfEntry(
    val bookId: String,
    val title: String,
    val wordCount: Int,
    val sentenceCount: Int,
    val due: Int,
    val activityAt: Long
) {
    val count: Int get() = wordCount + sentenceCount

    /** 《书名》 48 词 · 7 句 · 待复习 6 */
    val summaryLine: String get() = "《$title》 $wordCount 词 · $sentenceCount 句 · 待复习 $due"
}

object NotebookShelfBuilder {
    /**
     * The books that have words or sentences in the notebook, the most recent activity first. A word counts
     * for every book in [NotebookWordItem.bookIds] (an encounter there, or the old `sourceBookId`); books
     * not in [books] (gone from the shelf) are left out.
     */
    fun entries(
        words: List<NotebookWordItem>,
        sentences: List<NotebookSentenceItem>,
        books: Map<String, String>
    ): List<NotebookShelfEntry> {
        val result = HashMap<String, NotebookShelfEntry>()
        fun entry(id: String): NotebookShelfEntry? =
            result[id] ?: books[id]?.let { NotebookShelfEntry(id, it, 0, 0, 0, Long.MIN_VALUE) }
        for (word in words) {
            if (!word.isFavorite) continue
            for (id in word.bookIds) {
                val current = entry(id) ?: continue
                result[id] = current.copy(
                    wordCount = current.wordCount + 1,
                    due = current.due + if (word.isDue) 1 else 0,
                    activityAt = maxOf(current.activityAt, word.bookActivity[id] ?: word.activityAt)
                )
            }
        }
        for (sentence in sentences) {
            val id = sentence.bookId ?: continue
            val current = entry(id) ?: continue
            result[id] = current.copy(
                sentenceCount = current.sentenceCount + 1,
                due = current.due + if (sentence.isDue) 1 else 0,
                activityAt = maxOf(current.activityAt, sentence.updatedAt)
            )
        }
        return result.values.sortedWith(compareByDescending<NotebookShelfEntry> { it.activityAt }.thenBy { it.title })
    }
}

data class NotebookData(
    val words: List<NotebookWordItem> = emptyList(),
    val sentences: List<NotebookSentenceItem> = emptyList(),
    val shelf: List<NotebookShelfEntry> = emptyList()
)

/**
 * Everything 词句本 lists, worked out from the three tables and the book titles (iOS
 * `NotebookDataBuilder.build`). Words in the notebook or the lookup history are listed; a word's status comes
 * from [VocabularyStatusRules.of] over its decoded review state.
 */
fun buildNotebookData(
    words: List<WordLookupEntity>,
    encounters: List<WordEncounterEntity>,
    favorites: List<TranslationFavoriteEntity>,
    bookTitles: Map<String, String>,
    now: Long,
    /** lookupKey → level label, and the lookup keys that came in through 整理 (both from the learning items; empty = none known). */
    levels: Map<String, String> = emptyMap(),
    aiKeys: Set<String> = emptySet(),
    /** The lookup keys whose 整理 item says 中日同形异义 (2.10.0 R3). */
    homographKeys: Set<String> = emptySet()
): NotebookData {
    val byKey = encounters.groupBy { it.lookupKey }
    val wordItems = ArrayList<NotebookWordItem>()
    for (word in words) {
        if (!word.isFavorite && !word.isInHistory) continue
        val sources = byKey[word.lookupKey].orEmpty()
        val state = WordReviewCodec.decode(word.reviewJson)
        val bookIds = HashSet<String>()
        sources.mapNotNullTo(bookIds) { it.bookId }
        val metBooks = bookIds.size
        word.sourceBookId?.let(bookIds::add)
        val crop = sources.filter { it.cropFileName != null }.maxByOrNull { it.lastSeenAtEpochMillis }?.cropFileName
        val definitions = word.definitionsText.split(LearningRecordRepository.DEFINITION_SEPARATOR).filter(String::isNotBlank)
        val haystack = (
            listOfNotNull(word.surfaceForm, word.lemma, word.reading, word.sentenceContext) + definitions +
                sources.mapNotNull { it.bookTitle } + listOfNotNull(word.sourceBookTitle) +
                sources.mapNotNull { it.sentence }
            ).joinToString("\n")
        val activity = (listOf(word.lastLookedUpAtEpochMillis) + sources.map { it.lastSeenAtEpochMillis }).max()
        val bookActivity = HashMap<String, Long>()
        for (source in sources) {
            val id = source.bookId ?: continue
            bookActivity[id] = maxOf(bookActivity[id] ?: Long.MIN_VALUE, source.lastSeenAtEpochMillis)
        }
        word.sourceBookId?.let { legacy ->
            if (legacy !in bookActivity) bookActivity[legacy] = word.lastLookedUpAtEpochMillis
        }
        wordItems += NotebookWordItem(
            lookupKey = word.lookupKey,
            surface = word.surfaceForm,
            reading = word.surfaceReading,
            definition = definitions.joinToString("；"),
            status = VocabularyStatusRules.of(state),
            isFavorite = word.isFavorite,
            isInHistory = word.isInHistory,
            lastLookedUpAt = word.lastLookedUpAtEpochMillis,
            bookIds = bookIds,
            hasSoundEffect = sources.any { it.isSoundEffect },
            bookCount = metBooks,
            seenTotal = sources.sumOf { it.seenCount },
            cropFileName = crop,
            isDue = VocabularyStatusRules.isDue(state, now),
            activityAt = activity,
            haystack = haystack,
            bookActivity = bookActivity,
            levelLabel = levels[word.lookupKey],
            fromAI = word.lookupKey in aiKeys,
            isHomograph = word.lookupKey in homographKeys
        )
    }
    val sentenceItems = favorites.map { favorite ->
        NotebookSentenceItem(
            favoriteKey = favorite.favoriteKey,
            sourceText = favorite.sourceText,
            translatedText = favorite.translatedText,
            bookId = favorite.bookId,
            bookTitle = favorite.bookTitle,
            sourceKind = favorite.sourceKind,
            cropFileName = favorite.cropFileName,
            locatorJson = favorite.locatorJson,
            pageIndex = favorite.pageIndex,
            regionJson = favorite.regionJson,
            isDue = VocabularyStatusRules.isDue(WordReviewCodec.decode(favorite.reviewJson), now),
            updatedAt = favorite.updatedAtEpochMillis,
            haystack = listOf(favorite.sourceText, favorite.translatedText, favorite.bookTitle.orEmpty()).joinToString("\n")
        )
    }
    return NotebookData(wordItems, sentenceItems, NotebookShelfBuilder.entries(wordItems, sentenceItems, bookTitles))
}

/**
 * 回到原文 shows only when the book is still on the shelf and the place is known (SPEC 1.3): the book is in
 * [shelfIds] and the locator is not empty.
 */
fun notebookCanOpen(bookId: String?, locatorJson: String?, shelfIds: Set<String>, page: Int? = null): Boolean =
    bookId != null && bookId in shelfIds && (!locatorJson.isNullOrEmpty() || (page ?: -1) >= 0)

// region 最近查过

/** One day of 最近查过: a run of the newest-first words, by the day they were last looked up. */
class NotebookHistoryDay(val date: LocalDate, val title: String, val items: List<NotebookWordItem>)

/** Words already sorted newest first, grouped by their last-lookup day. */
fun notebookHistoryDays(
    items: List<NotebookWordItem>,
    nowMillis: Long,
    zone: ZoneId = ZoneId.systemDefault()
): List<NotebookHistoryDay> {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    fun dayOf(item: NotebookWordItem): LocalDate = Instant.ofEpochMilli(item.lastLookedUpAt).atZone(zone).toLocalDate()
    val days = ArrayList<NotebookHistoryDay>()
    var start = 0
    while (start < items.size) {
        val date = dayOf(items[start])
        var end = start + 1
        while (end < items.size && dayOf(items[end]) == date) end++
        days += NotebookHistoryDay(date, notebookDayTitle(date, today), items.subList(start, end))
        start = end
    }
    return days
}

/** 今天, 昨天, 11月3日, or 2025年11月3日 for an earlier year. */
fun notebookDayTitle(day: LocalDate, today: LocalDate): String = when {
    day == today -> "今天"
    day == today.minusDays(1) -> "昨天"
    day.year == today.year -> "${day.monthValue}月${day.dayOfMonth}日"
    else -> "${day.year}年${day.monthValue}月${day.dayOfMonth}日"
}

// endregion

// region 导出

enum class NotebookExportFormat(val title: String, val mimeType: String, val menuTitle: String, val extension: String) {
    CSV("CSV", "text/csv", "CSV 表格", "csv"),
    MARKDOWN("Markdown", "text/markdown", "Markdown 笔记", "md"),
    ANKI_TSV("Anki TSV", "text/tab-separated-values", "Anki 制卡文件", "tsv")
}

/** A row of the Anki file, as iOS `LearningExportEntry` has it. */
data class NotebookExportEntry(
    /** 生词 or 译文. */
    val kind: String,
    val front: String,
    val back: String,
    val reading: String?,
    val context: String?,
    val tags: List<String>
)

object NotebookExport {
    const val WORD_KIND = "生词"
    const val TRANSLATION_KIND = "译文"

    /**
     * The text of an export. [contexts] maps a word's lookupKey to the sentence of its best encounter
     * (`WordEncounterRules.best`); a word without one falls back to its old `sentenceContext`. Only the
     * words in the notebook are exported. CSV and Markdown keep the Android layout; the Anki file is the
     * iOS one (SPEC 1.1).
     */
    fun text(
        words: List<WordLookupEntity>,
        contexts: Map<String, String?>,
        translations: List<TranslationFavoriteEntity>,
        format: NotebookExportFormat
    ): String {
        val favorites = words.filter(WordLookupEntity::isFavorite)
        fun definitionsOf(record: WordLookupEntity) =
            record.definitionsText.replace(LearningRecordRepository.DEFINITION_SEPARATOR, "；")
        fun contextOf(record: WordLookupEntity) = contexts[record.lookupKey] ?: record.sentenceContext
        return when (format) {
            NotebookExportFormat.MARKDOWN -> buildString {
                appendLine("# Jerreader 学习记录")
                appendLine()
                appendLine("## 生词")
                favorites.forEach { record ->
                    appendLine("- ${record.lemma ?: record.surfaceForm}：${definitionsOf(record)}")
                    contextOf(record)?.let { appendLine("  - 语境：$it") }
                    record.aiAnalysis?.let { appendLine("  - AI 解析：$it") }
                }
                appendLine()
                appendLine("## 收藏译文")
                translations.forEach { record ->
                    appendLine("- 原文：${record.sourceText}")
                    appendLine("  - 译文：${record.translatedText}")
                }
            }
            NotebookExportFormat.CSV -> buildString {
                appendLine("type,front,back,reading,context,book")
                favorites.forEach { record ->
                    appendLine(
                        listOf(
                            "word",
                            record.lemma ?: record.surfaceForm,
                            definitionsOf(record),
                            record.surfaceReading.orEmpty(),
                            contextOf(record).orEmpty(),
                            record.sourceBookTitle.orEmpty()
                        ).joinToString(",", transform = ::csvField)
                    )
                }
                translations.forEach { record ->
                    appendLine(
                        listOf("translation", record.sourceText, record.translatedText, "", "", record.bookTitle.orEmpty())
                            .joinToString(",", transform = ::csvField)
                    )
                }
            }
            NotebookExportFormat.ANKI_TSV -> anki(
                favorites.map { record ->
                    NotebookExportEntry(
                        kind = WORD_KIND,
                        front = record.surfaceForm,
                        back = definitionsOf(record),
                        reading = record.surfaceReading?.takeIf(String::isNotBlank),
                        context = contextOf(record),
                        tags = listOf("生词")
                    )
                } + translations.map { record ->
                    NotebookExportEntry(
                        kind = TRANSLATION_KIND,
                        front = record.sourceText,
                        back = record.translatedText,
                        reading = null,
                        context = null,
                        tags = listOf("译文收藏")
                    )
                }
            )
        }
    }

    /** iOS `LearningExportService.anki`: four header lines, then `Front\tBack\tContext\tTags` per entry. */
    fun anki(entries: List<NotebookExportEntry>): String {
        val lines = ArrayList<String>()
        lines += "#separator:tab"
        lines += "#html:true"
        lines += "#deck:Jerreader"
        lines += "#columns:Front\tBack\tContext\tTags"
        for (entry in entries) {
            val back = listOfNotNull(entry.back, entry.reading?.let { "读音：$it" }).map(::htmlEscaped)
            lines += listOf(
                htmlEscaped(entry.front),
                back.joinToString("<br>"),
                htmlEscaped(entry.context.orEmpty()),
                ankiField((listOf("Jerreader", entry.kind) + entry.tags).joinToString(" "))
            ).joinToString("\t", transform = ::ankiField)
        }
        return lines.joinToString("\n") + "\n"
    }

    private fun csvField(value: String): String = "\"${value.replace("\"", "\"\"")}\""

    private fun htmlEscaped(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("\n", "<br>")

    private fun ankiField(value: String): String = value
        .replace("\t", " ")
        .replace("\r", "")
        .replace("\n", "<br>")
}

// endregion

internal val WordLookupEntity.surfaceReading: String?
    get() = com.jerreader.shared.learning.LearningSessionRules.faceReading(surfaceForm, lemma, reading)

internal val WordLookupEntity.reviewReading: String?
    get() = surfaceReading ?: reading?.takeIf { it.isNotBlank() && !lemma.isNullOrBlank() }?.let {
        "基本形 $lemma（$it）"
    }
