package com.jerreader.android.learning

import com.jerreader.android.data.SOURCE_COMIC
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.MARK_IGNORED
import com.jerreader.shared.learning.MARK_KNOWN
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.ReviewItemKind
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.lexical.WordExplanation
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The 2.7.0 data rules of [LearningRecordRepository] on an in-memory DAO and a temporary media folder. */
class EncounterRepositoryTest {
    private val day = 86_400_000L
    private val start = 1_780_000_000_000L
    private var clock = start
    private val store = FakeLearningDao()
    private lateinit var folder: File
    private lateinit var media: LearningMediaStore
    private lateinit var repository: LearningRecordRepository

    @Before fun setUp() {
        folder = File(System.getProperty("java.io.tmpdir"), "learning-media-test-${System.nanoTime()}")
        media = LearningMediaStore(folder)
        repository = LearningRecordRepository(store.dao, { clock }, media) { ZoneId.of("UTC") }
    }

    @After fun tearDown() { folder.deleteRecursively() }

    private fun word(surface: String = "食べる", context: String? = "パンを食べる。") =
        WordExplanation(surface, surface, "たべる", LanguageCode.JAPANESE, "动词", listOf("吃"),
            sentenceContext = context, providerIdentifier = "mock-offline")

    private fun place(sentence: String?, book: String? = "b1", crop: (suspend () -> String?)? = null, page: Int? = null) =
        EncounterInput(bookId = book, bookTitle = "书", sentence = sentence, translation = "吃", surface = "食べる",
            pageIndex = page, sourceKind = if (page != null) SOURCE_COMIC else "book", cropMaker = crop)

    @Test fun samePlaceBumpsTheCountAndFillsWhatWasEmpty() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word(), "b1", "书", encounter = place("パンを食べる。").copy(translation = null))
        clock += 1000
        repository.recordEncounter(key, place("パン を\n食べる。").copy(locatorJson = "{}"))
        val all = repository.encounters(key)
        assertEquals(1, all.size)
        assertEquals(2, all[0].seenCount)
        assertEquals("吃", all[0].translation)
        assertEquals("{}", all[0].locatorJson)
        assertEquals(start, all[0].firstSeenAtEpochMillis)
        assertEquals(start + 1000, all[0].lastSeenAtEpochMillis)
        repository.recordEncounter(key, place("パンを食べる。", book = "b2"))
        repository.recordEncounter(key, place("パンを食べる。", book = "b1", page = 3))
        val summary = repository.encounterSummary(key)
        assertEquals(3, repository.encounters(key).size)
        assertEquals(2, summary.books)
        assertEquals(4, summary.seen)
    }

    @Test fun thirtyPlacesAreKeptAndTheFirstOneStays() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word())
        repeat(35) { i ->
            clock += 1000
            repository.recordEncounter(key, place("文$i。"))
        }
        val all = repository.encounters(key)
        assertEquals(30, all.size)
        assertTrue(all.any { it.sentence == "文0。" })
        assertTrue(all.any { it.sentence == "文34。" })
        assertFalse(all.any { it.sentence == "文1。" })
    }

    @Test fun cropsAreMadeOnceAndDeletedWithTheirPlaces() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word(), favorite = true)
        var made = 0
        val maker: suspend () -> String? = { made++; media.write(byteArrayOf(1, 2, 3)) }
        val first = repository.recordEncounter(key, place("一。", page = 1, crop = maker))
        repository.recordEncounter(key, place("一。", page = 1, crop = maker))
        assertEquals(1, made)
        assertTrue(media.exists(first.cropFileName))
        assertNotNull(repository.cropFile(first.cropFileName))
        // A crop that cannot be made only costs the crop.
        val failed = repository.recordEncounter(key, place("二。", page = 2, crop = { error("no bitmap") }))
        assertNull(failed.cropFileName)
        assertEquals(2, repository.encounters(key).size)
        // Deleting one place takes its crop; a crop another record names stays.
        val other = media.write(byteArrayOf(9))
        store.favorites["f"] = favorite("f", crop = other)
        repository.recordEncounter(key, place("三。", page = 3).copy(cropFileName = other))
        repository.deleteEncounter(repository.encounters(key).first { it.sentence == "三。" }.id)
        assertTrue(media.exists(other))
        repository.deleteEncounter(first.id)
        assertFalse(media.exists(first.cropFileName))
        // Leaving the notebook and the history takes the rest.
        repository.setWordFavorite(key, false)
        repository.removeFromHistory(key)
        assertTrue(repository.encounters(key).isEmpty())
        assertTrue(media.exists(other))
        repository.deleteTranslationFavorite("f")
        assertFalse(media.exists(other))
    }

    @Test fun unfavouritingKeepsEncountersWhileTheWordIsStillInTheHistory() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word(), favorite = true, encounter = place("一。"))
        repository.setWordFavorite(key, false)
        assertEquals(1, repository.encounters(key).size)
        repository.clearHistory()
        assertEquals(0, repository.encounters(key).size)
    }

    @Test fun collectingAPlaceAddsItsCropOnce() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word(), encounter = place("一。", page = 4))
        assertNull(repository.encounters(key).single().cropFileName)
        var made = 0
        val maker: suspend () -> String? = { made++; media.write(byteArrayOf(7)) }
        repository.collectEncounterCrop(key, place("一。", page = 4, crop = maker))
        repository.collectEncounterCrop(key, place("一。", page = 4, crop = maker))
        assertEquals(1, made)
        assertEquals(1, repository.encounters(key).single().seenCount)
        assertNotNull(repository.encounters(key).single().cropFileName)
    }

    @Test fun marksTakeAWordOutOfReviewAndBackAgain() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word(), favorite = true)
        // A word nobody answered yet is new, not due.
        assertEquals(0, repository.dueWordCount())
        store.words[key] = store.words.getValue(key).copy(
            reviewJson = WordReviewCodec.encode(WordReviewState().grade(ReviewGrade.UNKNOWN, start - day)))
        assertEquals(1, repository.dueWordCount())
        repository.setMark(key, MARK_KNOWN)
        assertEquals(0, repository.dueWordCount())
        assertEquals(MARK_KNOWN, WordReviewCodec.decode(store.words.getValue(key).reviewJson).mark)
        repository.setMark(key, MARK_IGNORED)
        assertEquals(0, repository.dueWordCount())
        repository.clearMark(key)
        assertNull(WordReviewCodec.decode(store.words.getValue(key).reviewJson).mark)
        assertEquals(1, repository.dueWordCount())
    }

    @Test fun savedSentencesAreReviewedOnTheSameLadder() = runBlocking {
        store.favorites["f"] = favorite("f")
        assertEquals(0, repository.dueFavoriteCount())
        assertEquals(1, repository.reviewCounts().newSentences)
        val next = repository.gradeFavorite("f", ReviewGrade.KNOWN)!!
        assertEquals(1, next.step)
        assertEquals(start + day, next.dueAt)
        assertEquals(0, repository.dueFavoriteCount())
        clock += day
        assertEquals(1, repository.dueFavoriteCount())
        assertEquals(1, repository.dueFavoriteCount(bookId = "b1"))
        assertEquals(0, repository.dueFavoriteCount(bookId = "other"))
        assertNull(repository.gradeFavorite("missing", ReviewGrade.KNOWN))
    }

    @Test fun theDayAllowanceCountsFirstAnswersOfToday() = runBlocking {
        repeat(12) { i ->
            val key = "ja|語$i"
            store.words[key] = word("語$i").let {
                com.jerreader.android.data.WordLookupEntity(key, it.surfaceForm, it.lemma, it.reading, "ja", null, "x", null, null,
                    null, null, null, "b1", "书", "p", 1, i.toLong(), i.toLong(), true, true)
            }
        }
        assertEquals(10, repository.reviewSession().size)
        assertEquals(10, repository.reviewCounts().newWords)
        // Three first answers today leave seven; one answered yesterday does not count.
        listOf("ja|語0" to 0L, "ja|語1" to 0L, "ja|語2" to 0L, "ja|語3" to -day).forEach { (key, offset) ->
            store.words[key] = store.words.getValue(key).copy(
                reviewJson = WordReviewCodec.encode(WordReviewState().grade(ReviewGrade.KNOWN, start + offset)))
        }
        assertEquals(3, repository.introducedToday().words)
        val session = repository.reviewSession()
        assertEquals(7, session.count { it.isNew })
        assertTrue(session.all { it.kind == ReviewItemKind.WORD })
        // 练这本: only the book's items.
        assertEquals(0, repository.reviewSession(bookId = "nobody").size)
    }

    @Test fun aWordMetAgainOnALaterDayComesBackIntoReviewAndTheHintSaysSo() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word(), favorite = true)
        // Answered KNOWN twice: step 2.
        val state = WordReviewState().grade(ReviewGrade.KNOWN, start).grade(ReviewGrade.KNOWN, start)
        store.words[key] = store.words.getValue(key).copy(reviewJson = WordReviewCodec.encode(state))
        val sameDay = repository.recordCountedLookup(word(), "b1", "书")
        assertFalse(sameDay.relookupApplied)
        assertEquals(state.step, WordReviewCodec.decode(store.words.getValue(key).reviewJson).step)
        clock += 2 * day
        val later = repository.recordCountedLookup(word(), "b1", "书")
        assertTrue(later.relookupApplied)
        assertTrue(later.hint!!.endsWith("已排进今天的复习"))
        val after = WordReviewCodec.decode(store.words.getValue(key).reviewJson)
        assertEquals(state.step - 1, after.step)
        assertEquals(clock, after.dueAt)
        // The second lookup that day changes nothing.
        assertFalse(repository.recordCountedLookup(word(), "b1", "书").relookupApplied)
    }

    @Test fun theHintCarriesTheStatusOfANotebookWord() = runBlocking {
        repository.recordLookup(word(), favorite = true)
        clock += 1000
        val hint = repository.recordCountedLookup(word(), "b1", "书").hint
        assertTrue(hint!!, hint.endsWith(" · 新词"))
        val plain = LearningRecordRepository(FakeLearningDao().dao, { clock })
        assertFalse(plain.recordCountedLookup(word(), null, null).hint.orEmpty().contains("新词"))
    }

    @Test fun wordsBelongToTheBookOfTheirEncounters() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word(), "old", "旧", favorite = true, encounter = place("一。", book = "b1"))
        assertEquals(1, repository.wordsBelongingToBook("b1").size)
        assertEquals(1, repository.wordsBelongingToBook("old").size)
        assertEquals(0, repository.wordsBelongingToBook("b2").size)
        assertEquals(1, repository.bookLearningTotal("b1"))
        assertEquals("b1", repository.reviewCandidates().single().bookId)
        assertEquals("一。", repository.encounterSummary(key).best?.sentence)
    }

    @Test fun reviewCardsRotateThroughThePlaces() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word(), favorite = true)
        clock += 1; repository.recordEncounter(key, place("甲。"))
        clock += 1; repository.recordEncounter(key, place("乙。"))
        assertEquals("甲。", repository.reviewEncounter(key, answers = 0)?.sentence)
        assertEquals("乙。", repository.reviewEncounter(key, answers = 1)?.sentence)
        assertEquals("甲。", repository.reviewEncounter(key, answers = 2)?.sentence)
        assertNull(repository.reviewEncounter("ja|nothing", 0))
    }

    @Test fun backfillTurnsOldSentencesIntoPlacesOnce() = runBlocking {
        repository.recordLookup(word(context = "古い文。"), "comic-1", "漫画")
        repository.recordLookup(word("書く", null), "b1", "书")
        repository.backfillEncountersFromWords { it == "comic-1" }
        repository.backfillEncountersFromWords { it == "comic-1" }
        val made = repository.encounters(LearningRecordRepository.wordKey(word())).single()
        assertEquals(SOURCE_COMIC, made.sourceKind)
        assertEquals("古い文。", made.sentence)
        assertEquals(1, made.seenCount)
        assertEquals("comic-1", made.bookId)
        assertEquals(0, repository.encounters(LearningRecordRepository.wordKey(word("書く"))).size)
        assertEquals(1, store.encounters.size)
    }

    @Test fun theSentenceAroundAWordIsTheOneItIsIn() {
        val context = "彼は走った。パンを食べる。それから寝た。"
        assertEquals("パンを食べる。", LearningRecordRepository.sentenceAround("食べる", context, LanguageCode.JAPANESE))
        assertNull(LearningRecordRepository.sentenceAround("飲む", context, LanguageCode.JAPANESE))
        assertNull(LearningRecordRepository.sentenceAround("食べる", null, LanguageCode.JAPANESE))
    }

    private fun favorite(key: String, crop: String? = null) = TranslationFavoriteEntity(
        favoriteKey = key, sourceText = "原文", translatedText = "译文", sourceLanguage = "ja", targetLanguage = "zh-Hans",
        providerIdentifier = "mock", bookId = "b1", bookTitle = "书", locatorJson = null,
        createdAtEpochMillis = start, updatedAtEpochMillis = start, cropFileName = crop)
}
