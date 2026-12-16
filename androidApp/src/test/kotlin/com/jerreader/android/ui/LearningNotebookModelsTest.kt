package com.jerreader.android.ui

import com.jerreader.android.data.SOURCE_BOOK
import com.jerreader.android.data.SOURCE_COMIC
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.shared.learning.MARK_KNOWN
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.VocabularyStatus
import com.jerreader.shared.learning.WordReviewState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** 词句本 (2.7.0 spec 7.2): the filters, the counts, the shelf, the data and the export; mirrors iOS `LearningOverviewTests`. */
class LearningNotebookModelsTest {
    @Test fun comicOriginUsesSavedPageEvenAfterTheReaderMoved() {
        val fifth = """{"page":4}"""
        org.junit.Assert.assertEquals(fifth, learningComicLocator("""{"page":5}""", 4))
        org.junit.Assert.assertEquals(fifth, learningComicLocator(null, 4))
        org.junit.Assert.assertEquals(fifth, learningComicLocator(fifth, null))
        org.junit.Assert.assertTrue(notebookCanOpen("comic", null, setOf("comic"), 4))
        org.junit.Assert.assertFalse(notebookCanOpen("comic", null, emptySet(), 4))
    }

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val sep = LearningRecordRepository.DEFINITION_SEPARATOR

    private fun item(
        surface: String,
        status: VocabularyStatus,
        favorite: Boolean = true,
        history: Boolean = true,
        books: Set<String> = emptySet(),
        sound: Boolean = false,
        due: Boolean = false,
        activity: Long = 0
    ) = NotebookWordItem(
        lookupKey = "ja|$surface", surface = surface, reading = null, definition = "意味 $surface", status = status,
        isFavorite = favorite, isInHistory = history, lastLookedUpAt = now + activity, bookIds = books,
        hasSoundEffect = sound, bookCount = books.size, seenTotal = books.size, cropFileName = null, isDue = due,
        activityAt = now + activity, haystack = "$surface 意味 $surface"
    )

    private fun surfaces(items: List<NotebookWordItem>, query: NotebookWordQuery) =
        NotebookWordFilter.apply(items, query).map { it.surface }

    @Test fun wordFilterByStatusBarMenuAndBook() {
        val book = "b1"
        val other = "b2"
        val words = listOf(
            item("新", VocabularyStatus.NEW, books = setOf(book), activity = 5),
            item("学", VocabularyStatus.LEARNING, books = setOf(book), activity = 4),
            item("熟", VocabularyStatus.FAMILIAR, books = setOf(other), activity = 3),
            item("掌", VocabularyStatus.KNOWN, books = setOf(book, other), activity = 2),
            item("忽", VocabularyStatus.IGNORED, books = setOf(book), activity = 1),
            item("音", VocabularyStatus.NEW, books = setOf(other), sound = true, activity = 6),
            item("史", VocabularyStatus.NEW, favorite = false, activity = 7)
        )
        assertEquals("全部 leaves out 已忽略 and what is not collected", listOf("音", "新", "学", "熟", "掌"), surfaces(words, NotebookWordQuery()))
        assertEquals(listOf("音", "新"), surfaces(words, NotebookWordQuery(status = VocabularyStatus.NEW)))
        assertEquals(listOf("掌"), surfaces(words, NotebookWordQuery(status = VocabularyStatus.KNOWN)))
        assertEquals(listOf("忽"), surfaces(words, NotebookWordQuery(menu = NotebookWordMenuFilter.IGNORED)))
        assertEquals(listOf("音"), surfaces(words, NotebookWordQuery(menu = NotebookWordMenuFilter.SOUND_EFFECT)))
        assertEquals(
            "最近查过 is the history, newest first",
            listOf("史", "音", "新", "学", "熟", "掌", "忽"),
            surfaces(words, NotebookWordQuery(menu = NotebookWordMenuFilter.RECENT))
        )
        assertEquals(listOf("新", "学", "掌"), surfaces(words, NotebookWordQuery(bookId = book)))
        assertEquals(listOf("音"), surfaces(words, NotebookWordQuery(bookId = other, status = VocabularyStatus.NEW)))
        assertEquals(listOf("熟"), surfaces(words, NotebookWordQuery(search = "意味 熟")))
        assertEquals(emptyList<String>(), surfaces(words, NotebookWordQuery(search = "没有")))
        assertEquals("a blank search is no search", 5, surfaces(words, NotebookWordQuery(search = "  ")).size)
    }

    @Test fun soundEffectMenuAlsoFollowsTheStatusBar() {
        val words = listOf(
            item("甲", VocabularyStatus.NEW, sound = true, activity = 2),
            item("乙", VocabularyStatus.KNOWN, sound = true, activity = 1),
            item("丙", VocabularyStatus.IGNORED, sound = true, activity = 3)
        )
        assertEquals(listOf("甲", "乙"), surfaces(words, NotebookWordQuery(menu = NotebookWordMenuFilter.SOUND_EFFECT)))
        assertEquals(listOf("乙"), surfaces(words, NotebookWordQuery(status = VocabularyStatus.KNOWN, menu = NotebookWordMenuFilter.SOUND_EFFECT)))
    }

    @Test fun equalActivityKeepsAStableOrderByKey() {
        val words = listOf(item("b", VocabularyStatus.NEW), item("a", VocabularyStatus.NEW))
        assertEquals(listOf("a", "b"), surfaces(words, NotebookWordQuery()))
    }

    @Test fun statusCountsFollowTheBookAndOnlyCountTheNotebook() {
        val book = "b1"
        val words = listOf(
            item("a", VocabularyStatus.NEW, books = setOf(book)),
            item("b", VocabularyStatus.NEW),
            item("c", VocabularyStatus.KNOWN, books = setOf(book)),
            item("d", VocabularyStatus.IGNORED, books = setOf(book)),
            item("e", VocabularyStatus.LEARNING, favorite = false, books = setOf(book))
        )
        val all = NotebookWordFilter.statusCounts(words, null)
        assertEquals(2, all[VocabularyStatus.NEW])
        assertEquals(1, all[VocabularyStatus.KNOWN])
        assertNull("a word that is only in the history has no status", all[VocabularyStatus.LEARNING])
        val inBook = NotebookWordFilter.statusCounts(words, book)
        assertEquals(1, inBook[VocabularyStatus.NEW])
        assertEquals(1, inBook[VocabularyStatus.KNOWN])
    }

    private fun sentence(text: String, kind: String, bookId: String?, updatedAt: Long, due: Boolean = false, locator: String? = "{}") =
        NotebookSentenceItem(
            favoriteKey = "k-$text", sourceText = text, translatedText = "译 $text", bookId = bookId, bookTitle = "书",
            sourceKind = kind, cropFileName = if (kind == SOURCE_COMIC) "a.jpg" else null, locatorJson = locator,
            pageIndex = null, regionJson = null, isDue = due, updatedAt = updatedAt, haystack = "$text 译 $text 书"
        )

    @Test fun sentenceFilterBySourceBookAndSearch() {
        val items = listOf(
            sentence("本一", SOURCE_BOOK, "b1", 1),
            sentence("漫一", SOURCE_COMIC, "c1", 3),
            sentence("本二", SOURCE_BOOK, "b1", 2)
        )
        fun texts(bookId: String?, source: NotebookSentenceSource, search: String) =
            NotebookSentenceFilter.apply(items, bookId, source, search).map { it.sourceText }
        assertEquals(listOf("漫一", "本二", "本一"), texts(null, NotebookSentenceSource.ALL, ""))
        assertEquals(listOf("漫一"), texts(null, NotebookSentenceSource.COMIC, ""))
        assertEquals(listOf("本二", "本一"), texts(null, NotebookSentenceSource.BOOK, ""))
        assertEquals(listOf("本二"), texts("b1", NotebookSentenceSource.ALL, "二"))
        assertEquals(emptyList<String>(), texts("c1", NotebookSentenceSource.BOOK, ""))
    }

    @Test fun shelfListsBooksByRecentActivityWithTheSummaryLine() {
        val words = listOf(
            item("a", VocabularyStatus.LEARNING, books = setOf("b1"), due = true, activity = 10),
            item("b", VocabularyStatus.NEW, books = setOf("b1"), activity = 20),
            item("c", VocabularyStatus.NEW, books = setOf("c1"), activity = 30),
            item("x", VocabularyStatus.IGNORED, favorite = false, books = setOf("b1"), activity = 99),
            item("y", VocabularyStatus.NEW, books = setOf("gone"), activity = 40)
        )
        val sentences = listOf(sentence("s", SOURCE_BOOK, "b1", now + 5, due = true))
        val shelf = NotebookShelfBuilder.entries(words, sentences, mapOf("b1" to "书", "c1" to "漫画"))
        assertEquals(listOf("漫画", "书"), shelf.map { it.title })
        assertEquals(2, shelf[1].wordCount)
        assertEquals(1, shelf[1].sentenceCount)
        assertEquals(2, shelf[1].due)
        assertEquals("《书》 2 词 · 1 句 · 待复习 2", shelf[1].summaryLine)
        assertEquals(1, shelf[0].count)
    }

    @Test fun shelfOrderUsesTheTimeTheBookWasMetNotTheWordsLatestActivity() {
        val word = item("a", VocabularyStatus.NEW, books = setOf("b1", "c1"), activity = 50)
            .copy(bookActivity = mapOf("b1" to now + 10, "c1" to now + 50))
        val other = item("b", VocabularyStatus.NEW, books = setOf("b1"), activity = 30)
            .copy(bookActivity = mapOf("b1" to now + 30))
        val shelf = NotebookShelfBuilder.entries(listOf(word, other), emptyList(), mapOf("b1" to "甲", "c1" to "乙"))
        assertEquals(listOf("乙", "甲"), shelf.map { it.title })
        assertEquals(now + 30, shelf[1].activityAt)
    }

    @Test fun seenLineSaysHowManyBooksAndTimes() {
        assertEquals("在 2 本书里见过 5 次", learningSeenLine(bookCount = 2, seenTotal = 5))
        assertEquals("在 1 本书里见过 1 次", learningSeenLine(bookCount = 0, seenTotal = 1))
        assertNull(learningSeenLine(bookCount = 0, seenTotal = 0))
    }

    @Test fun sourceAccessNeedsABookOnTheShelfAndAKnownPlace() {
        val shelf = setOf("b1")
        assertTrue(notebookCanOpen("b1", "{}", shelf))
        assertFalse(notebookCanOpen("b1", null, shelf))
        assertFalse(notebookCanOpen("b1", "", shelf))
        assertFalse(notebookCanOpen("b1", "{}", emptySet()))
        assertFalse(notebookCanOpen(null, "{}", shelf))
    }

    // region data

    private fun word(
        key: String,
        surface: String,
        review: WordReviewState? = null,
        favorite: Boolean = true,
        history: Boolean = true,
        sourceBook: String? = null,
        sentenceContext: String? = null,
        lastLooked: Long = now
    ) = WordLookupEntity(
        lookupKey = key, surfaceForm = surface, lemma = null, reading = "よみ", language = "ja", partOfSpeech = null,
        definitionsText = "犹豫${sep}踌躇", inflectionNote = null, usageNote = null, aiAnalysis = null,
        aiProviderIdentifier = null, sentenceContext = sentenceContext, sourceBookId = sourceBook,
        sourceBookTitle = sourceBook?.let { "title-$it" }, providerIdentifier = "test", lookupCount = 1,
        createdAtEpochMillis = now - 5 * day, lastLookedUpAtEpochMillis = lastLooked, isFavorite = favorite,
        isInHistory = history, reviewJson = review?.let { WordReviewCodec.encode(it) }
    )

    private fun encounter(
        id: String, key: String, bookId: String?, title: String?, sentence: String?, lastSeen: Long,
        kind: String = SOURCE_BOOK, sound: Boolean = false, crop: String? = null, seen: Int = 1, surface: String? = null
    ) = WordEncounterEntity(
        id = id, encounterKey = "enc-$id", lookupKey = key, bookId = bookId, bookTitle = title, sourceKind = kind,
        isSoundEffect = sound, sentence = sentence, translation = null, locatorJson = "{}", pageIndex = null,
        regionJson = null, cropFileName = crop, firstSeenAtEpochMillis = lastSeen, lastSeenAtEpochMillis = lastSeen,
        seenCount = seen, surface = surface
    )

    @Test fun notebookDataCarriesStatusSourcesAndTheLatestCrop() {
        val known = word("ja|躊躇う", "躊躇う", review = WordReviewState(mark = MARK_KNOWN), sourceBook = "b1", lastLooked = now - day)
        val lookedUp = word("ja|図書館", "図書館", favorite = false, lastLooked = now)
        val gone = word("ja|消", "消", favorite = false, history = false)
        val encounters = listOf(
            encounter("e1", known.lookupKey, "b1", "本", "躊躇わず走った。", now - 2 * day, surface = "躊躇わ"),
            encounter("e2", known.lookupKey, "c1", "漫", "ためらう…", now - 3_600_000, kind = SOURCE_COMIC, sound = true, crop = "x.jpg", seen = 3)
        )
        val favorites = listOf(
            TranslationFavoriteEntity(
                favoriteKey = "f1", sourceText = "原文", translatedText = "译文", sourceLanguage = "ja", targetLanguage = "zh-Hans",
                providerIdentifier = "t", bookId = "c1", bookTitle = "漫", locatorJson = "{\"page\":2}", createdAtEpochMillis = now - day,
                updatedAtEpochMillis = now - 1_000, sourceKind = SOURCE_COMIC, pageIndex = 2, regionJson = "{}", cropFileName = "y.jpg"
            )
        )
        val data = buildNotebookData(listOf(known, lookedUp, gone), encounters, favorites, mapOf("b1" to "本", "c1" to "漫"), now)

        assertEquals("a word in neither the notebook nor the history is not listed", 2, data.words.size)
        val item = data.words.first { it.lookupKey == known.lookupKey }
        assertEquals(VocabularyStatus.KNOWN, item.status)
        assertEquals(2, item.bookCount)
        assertEquals(4, item.seenTotal)
        assertTrue(item.hasSoundEffect)
        assertEquals("the thumbnail follows the crop, not the kind of source", "x.jpg", item.cropFileName)
        assertEquals(setOf("b1", "c1"), item.bookIds)
        assertEquals("犹豫；踌躇", item.definition)
        assertTrue(item.haystack.contains("躊躇わず走った。"))
        val history = data.words.first { it.surface == "図書館" }
        assertFalse(history.isFavorite)
        assertTrue(history.isInHistory)
        assertEquals("the comic was met more recently", listOf("漫", "本"), data.shelf.map { it.title })
        assertEquals(1, data.shelf[0].sentenceCount)
        assertEquals("a sentence never answered is new, not due", 0, data.shelf[0].due)
        val filtered = NotebookWordFilter.apply(data.words, NotebookWordQuery(bookId = "c1", status = VocabularyStatus.KNOWN))
        assertEquals(listOf("躊躇う"), filtered.map { it.surface })
        assertEquals("the crop of a saved line", "y.jpg", data.sentences.single().cropFileName)
    }

    @Test fun anOldWordBelongsToItsSourceBookAndIsDueOnlyOnceAnswered() {
        val answered = WordReviewState().grade(ReviewGrade.UNKNOWN, now - day)
        val due = word("ja|古", "古", review = answered, sourceBook = "b1")
        val fresh = word("ja|新", "新", sourceBook = "b1")
        val data = buildNotebookData(listOf(due, fresh), emptyList(), emptyList(), mapOf("b1" to "本"), now)
        assertEquals(setOf("b1"), data.words.first { it.surface == "古" }.bookIds)
        assertTrue(data.words.first { it.surface == "古" }.isDue)
        assertFalse("a new word waits for the daily allowance", data.words.first { it.surface == "新" }.isDue)
        assertEquals("《本》 2 词 · 0 句 · 待复习 1", data.shelf.single().summaryLine)
        assertEquals(VocabularyStatus.LEARNING, data.words.first { it.surface == "古" }.status)
        assertEquals(VocabularyStatus.NEW, data.words.first { it.surface == "新" }.status)
    }

    @Test fun aWordWithoutEncountersHasNoSeenLine() {
        val data = buildNotebookData(listOf(word("ja|無", "無")), emptyList(), emptyList(), emptyMap(), now)
        val item = data.words.single()
        assertEquals(0, item.seenTotal)
        assertNull(learningSeenLine(item.bookCount, item.seenTotal))
    }

    @Test fun historyIsGroupedByTheDayOfTheLastLookup() {
        val zone = ZoneOffset.UTC
        val noon = LocalDate.of(2027, 1, 15).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        fun at(daysAgo: Long, hour: Long = 0) = noon - daysAgo * day + hour * 3_600_000
        val items = listOf(
            item("a", VocabularyStatus.NEW).copy(lastLookedUpAt = at(0, 1)),
            item("b", VocabularyStatus.NEW).copy(lastLookedUpAt = at(0)),
            item("c", VocabularyStatus.NEW).copy(lastLookedUpAt = at(1)),
            item("d", VocabularyStatus.NEW).copy(lastLookedUpAt = at(10)),
            item("e", VocabularyStatus.NEW).copy(lastLookedUpAt = at(400))
        )
        val days = notebookHistoryDays(items, noon, zone)
        assertEquals(listOf("今天", "昨天", "1月5日", "2025年12月11日"), days.map { it.title })
        assertEquals(listOf("a", "b"), days[0].items.map { it.surface })
        assertEquals("1月5日", notebookDayTitle(LocalDate.of(2027, 1, 5), LocalDate.of(2027, 1, 15)))
    }

    // endregion

    // region export

    @Test fun ankiFileIsTheIosFormat() {
        val entries = listOf(
            NotebookExportEntry("生词", "躊躇う", "犹豫；踌躇", "ためらう", "躊躇わず走った。", listOf("生词")),
            NotebookExportEntry("译文", "A & B\t1", "甲 <乙>\n丙", null, null, listOf("译文收藏"))
        )
        val text = NotebookExport.anki(entries)
        assertEquals(
            "#separator:tab\n#html:true\n#deck:Jerreader\n#columns:Front\tBack\tContext\tTags\n" +
                "躊躇う\t犹豫；踌躇<br>读音：ためらう\t躊躇わず走った。\tJerreader 生词 生词\n" +
                "A &amp; B 1\t甲 &lt;乙&gt;<br>丙\t\tJerreader 译文 译文收藏\n",
            text
        )
    }

    @Test fun ankiExportUsesTheBestEncountersSentenceAsContext() {
        val record = word("ja|躊躇う", "躊躇う", sentenceContext = "旧语境")
        val saved = TranslationFavoriteEntity(
            favoriteKey = "f", sourceText = "原文", translatedText = "译文", sourceLanguage = "ja", targetLanguage = "zh-Hans",
            providerIdentifier = "t", bookId = null, bookTitle = "书", locatorJson = null, createdAtEpochMillis = 1, updatedAtEpochMillis = 2
        )
        val withBest = NotebookExport.text(listOf(record), mapOf(record.lookupKey to "最佳出处的原句"), listOf(saved), NotebookExportFormat.ANKI_TSV)
        val lines = withBest.trimEnd('\n').split("\n")
        assertEquals(6, lines.size)
        assertEquals("#columns:Front\tBack\tContext\tTags", lines[3])
        assertEquals("躊躇う\t犹豫；踌躇<br>读音：よみ\t最佳出处的原句\tJerreader 生词 生词", lines[4])
        assertEquals("原文\t译文\t\tJerreader 译文 译文收藏", lines[5])
        // Without an encounter the old sentence is the context.
        val fallback = NotebookExport.text(listOf(record), emptyMap(), emptyList(), NotebookExportFormat.ANKI_TSV)
        assertTrue(fallback.contains("\t旧语境\t"))
    }

    @Test fun onlyNotebookWordsAreExported() {
        val kept = word("ja|a", "a")
        val historyOnly = word("ja|b", "b", favorite = false)
        val text = NotebookExport.text(listOf(kept, historyOnly), emptyMap(), emptyList(), NotebookExportFormat.CSV)
        assertTrue(text.contains("\"a\""))
        assertFalse(text.contains("\"b\""))
        assertTrue(text.startsWith("type,front,back,reading,context,book\n"))
    }

    @Test fun csvAndMarkdownKeepTheirLayoutWithTheBestContext() {
        val record = word("ja|躊躇う", "躊躇う", sourceBook = "b1")
        val csv = NotebookExport.text(listOf(record), mapOf(record.lookupKey to "原句"), emptyList(), NotebookExportFormat.CSV)
        assertEquals("type,front,back,reading,context,book\n\"word\",\"躊躇う\",\"犹豫；踌躇\",\"よみ\",\"原句\",\"title-b1\"\n", csv)
        val markdown = NotebookExport.text(listOf(record), mapOf(record.lookupKey to "原句"), emptyList(), NotebookExportFormat.MARKDOWN)
        assertTrue(markdown.contains("- 躊躇う：犹豫；踌躇\n  - 语境：原句\n"))
        assertNotNull(NotebookExportFormat.entries.firstOrNull { it.extension == "tsv" })
    }

    // endregion
}
