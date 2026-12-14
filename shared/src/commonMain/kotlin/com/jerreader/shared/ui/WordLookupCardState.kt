package com.jerreader.shared.ui

import com.jerreader.shared.lexical.WordAnalysis
import com.jerreader.shared.lexical.WordExplanation

/**
 * What the reader's word window knows of a tapped word: asking the local
 * dictionary, answered, or failed. Drawn by [ReaderWordWindowCard]. (Until
 * 2.10.0 R2 this file held the old floating word card as well, which nothing
 * drew any more since the tap opened the word window.)
 */
sealed interface WordLookupCardState {
    val analysis: WordAnalysis

    data class Loading(override val analysis: WordAnalysis) : WordLookupCardState
    data class Success(
        override val analysis: WordAnalysis,
        val explanation: WordExplanation
    ) : WordLookupCardState
    data class Failure(
        override val analysis: WordAnalysis,
        val message: String
    ) : WordLookupCardState
}
