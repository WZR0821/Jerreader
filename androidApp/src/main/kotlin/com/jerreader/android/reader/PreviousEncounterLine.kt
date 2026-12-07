package com.jerreader.android.reader

import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.shared.learning.WordEncounterRules

/**
 * 上次见 (2.7.0 spec 7.2), the line under a word card's translation: another
 * place the word was met (not the one just written for the card), its sentence
 * cut to [SNIPPET_LENGTH] characters, the book, and for a place with a crop the
 * crop's file name for a thumbnail. iOS `ReaderPreviousEncounter` is the same.
 * Only pure rules live here; [PreviousEncounterRow] draws it.
 */
data class PreviousEncounterLine(
    val lookupKey: String,
    val snippet: String,
    val bookTitle: String?,
    val cropFileName: String?
) {
    /** `上次见：「パンを食べる。」《书名》`; the quotes and the title only when there is something to quote. */
    val text: String
        get() = buildString {
            append("上次见：")
            if (snippet.isNotEmpty()) append('「').append(snippet).append('」')
            bookTitle?.takeIf { it.isNotBlank() }?.let { append('《').append(it).append('》') }
        }

    companion object {
        const val SNIPPET_LENGTH = 20

        /** The first [SNIPPET_LENGTH] characters of [sentence] on one line, with … when it was longer. */
        fun snippetOf(sentence: String?): String {
            val flat = sentence.orEmpty().replace(LINE_BREAKS, " ").trim()
            if (flat.isEmpty() || flat.codePointCount(0, flat.length) <= SNIPPET_LENGTH) return flat
            return flat.substring(0, flat.offsetByCodePoints(0, SNIPPET_LENGTH)) + "…"
        }

        /**
         * The encounter key of the place the card itself was met at, to skip it:
         * the same rule as the write ([WordEncounterRules.key]).
         */
        fun ownKey(lookupKey: String, bookId: String?, pageIndex: Int?, sentence: String?): String =
            WordEncounterRules.key(lookupKey, bookId, pageIndex, sentence)

        /**
         * The newest encounter whose key is not [ownEncounterKey] (null: no
         * place of the card's own is known, so every one is another).
         */
        fun pick(encounters: List<WordEncounterEntity>, ownEncounterKey: String?): WordEncounterEntity? =
            encounters
                .filter { it.encounterKey != ownEncounterKey }
                .maxByOrNull { it.lastSeenAtEpochMillis }

        fun of(encounter: WordEncounterEntity): PreviousEncounterLine = PreviousEncounterLine(
            lookupKey = encounter.lookupKey,
            snippet = snippetOf(encounter.sentence),
            bookTitle = encounter.bookTitle,
            cropFileName = encounter.cropFileName
        )

        /** The line for a card, or null when the word has no other place. */
        fun of(encounters: List<WordEncounterEntity>, ownEncounterKey: String?): PreviousEncounterLine? =
            pick(encounters, ownEncounterKey)?.let { of(it) }

        private val LINE_BREAKS = Regex("[\\r\\n]+")
    }
}
