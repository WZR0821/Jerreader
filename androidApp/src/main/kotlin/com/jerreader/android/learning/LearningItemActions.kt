package com.jerreader.android.learning

import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.WordExplanation

/** One organised item with the sentence it was found in, for the confirmation card and its list. */
data class LearningSuggestion(
    val item: LearningItemEntity,
    val sentence: String?,
    val bookTitle: String?,
    val senseNote: String
)

/**
 * 整理结果的确认 (2.10.0 R3 界面批): a suggested item becomes accepted or dismissed. Accepting a word makes it a
 * notebook word (a WordLookup that is a favorite, so it joins the review) and writes its `lookupKey` back; accepting a
 * grammar point only changes the status. A dismissed item is never suggested again (the organiser skips it).
 * Pure over the DAO and the records repository, so the JVM tests run it on the fakes.
 */
class LearningItemActions(
    private val dao: LearningAIDao,
    private val records: LearningRecordRepository,
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun suggestions(items: List<LearningItemEntity>): List<LearningSuggestion> = items.map { item ->
        val source = dao.sourcesOf(item.itemKey).firstOrNull()
        val sentence = source?.let { dao.sentencesByKeys(listOf(it.sentenceKey)).firstOrNull() }
        LearningSuggestion(item, sentence?.sourceText, sentence?.bookTitle, source?.senseNote ?: item.meaning)
    }

    /** Accepts [item]; the stored item afterwards. */
    suspend fun accept(item: LearningItemEntity): LearningItemEntity {
        val current = dao.itemByKey(item.itemKey) ?: item
        val lookupKey = if (current.kind == "word") ensureLookup(current) else current.lookupKey
        val next = current.copy(status = "accepted", lookupKey = lookupKey ?: current.lookupKey, updatedAtEpochMillis = clock())
        dao.updateItem(next)
        return next
    }

    suspend fun acceptAll(items: List<LearningItemEntity>): Int {
        var count = 0
        for (item in items) { accept(item); count++ }
        return count
    }

    suspend fun dismiss(item: LearningItemEntity): LearningItemEntity {
        val current = dao.itemByKey(item.itemKey) ?: item
        val next = current.copy(status = "dismissed", updatedAtEpochMillis = clock())
        dao.updateItem(next)
        return next
    }

    suspend fun dismissAll(items: List<LearningItemEntity>) { items.forEach { dismiss(it) } }

    /**
     * The notebook word of a word item, made when there is none: a favorite WordLookup carrying the AI's meaning for the
     * sentence it was found in. A word the reader already has keeps its record (only marked favorite). Null for a grammar point.
     */
    suspend fun ensureLookup(item: LearningItemEntity): String? {
        if (item.kind != "word") return null
        item.lookupKey?.let { key -> if (records.lookupRecord(key) != null) return key }
        val language = LanguageCode.fromTag(item.language) ?: LanguageCode.JAPANESE
        val source = dao.sourcesOf(item.itemKey).firstOrNull()
        val sentence = source?.let { dao.sentencesByKeys(listOf(it.sentenceKey)).firstOrNull() }
        val explanation = WordExplanation(
            surfaceForm = item.surface, lemma = item.canonical, reading = item.reading, language = language, partOfSpeech = null,
            definitions = listOf(item.meaning), sentenceContext = sentence?.sourceText, providerIdentifier = "learning-ai"
        )
        val demo = item.itemKey.startsWith("demo|")
        val key = if (demo) records.demoFavorite(explanation, item.id) else LearningRecordRepository.wordKey(explanation)
        if (records.lookupRecord(key) != null) {
            records.setWordFavorite(key, true)
        } else {
            records.recordLookup(explanation, sentence?.bookId, sentence?.bookTitle, favorite = true, counted = false)
        }
        dao.itemByKey(item.itemKey)?.let { dao.updateItem(it.copy(lookupKey = key, updatedAtEpochMillis = clock())) }
        return key
    }

    companion object {
        /** `N3`, `N3 · AI 估` (a grammar point's or a word's level the list did not give), `CET4`; null when there is none. */
        fun levelText(item: LearningItemEntity): String? {
            val level = item.level ?: return null
            return if (item.levelSource == "ai") "$level · AI 估" else level
        }
    }
}
