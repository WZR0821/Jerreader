package com.jerreader.android.reader

import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.shared.ai.WordCardRules
import com.jerreader.shared.learning.VocabularyStatusRules

/**
 * What the reader's word window adds to a found word (2.10.0 R3 第一组补齐, iOS `EPUBReaderViewModel.earlierSighting`
 * and `WordCardRules.isPreviousOffered`): the pure part, so JVM tests run it.
 */
internal object WordWindowExtras {
    private fun flat(text: String): String = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /** The latest sentence the word was met in other than [sentenceHere], if any. */
    fun otherSentence(encounters: List<WordEncounterEntity>, sentenceHere: String?): String? {
        val here = flat(sentenceHere.orEmpty())
        return encounters.sortedByDescending { it.lastSeenAtEpochMillis }
            .mapNotNull { it.sentence?.let(::flat) }
            .firstOrNull { it.isNotEmpty() && it != here }
    }

    /** The word's first meaning on its record. */
    fun firstMeaning(record: WordLookupEntity): String? =
        record.definitionsText.split(LearningRecordRepository.DEFINITION_SEPARATOR).firstOrNull { it.isNotBlank() }?.trim()

    /** `上次：意思 · 原句` for a word being learned that was met in another sentence; null otherwise. */
    fun previousLine(record: WordLookupEntity, encounters: List<WordEncounterEntity>, sentenceHere: String?): String? {
        val other = otherSentence(encounters, sentenceHere) ?: return null
        val status = VocabularyStatusRules.of(WordReviewCodec.decode(record.reviewJson)).storageId
        if (!WordCardRules.isPreviousOffered(record.isFavorite, status, hasOtherEncounter = true)) return null
        return WordCardRules.previousLine(firstMeaning(record), other)
    }
}
