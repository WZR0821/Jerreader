package com.jerreader.shared.ui

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.WordAnalysis
import com.jerreader.shared.lexical.WordExplanation

/**
 * The word window's pure logic (2.10.0), after iOS `ReaderWordCard.swift`: what
 * the card says, which phase it is in, and the rule that one window counts one
 * lookup. The drawing is in [ReaderWordWindowCard].
 */
object ReaderWordWindowText {
    /** 词卡只用本地词典: nothing in the offline dictionaries, and the card does not go online. */
    const val NOT_FOUND = "本地词典里没有这个词"

    /** Something other than "the word is not in it" went wrong. */
    const val UNAVAILABLE = "词典暂时不可用"
}

/** Where the word window is: asking the local dictionary, answered, or nothing in it. */
enum class ReaderWordWindowPhase {
    LOADING,
    LOADED,
    NOT_FOUND;

    companion object {
        /**
         * A failure, and an answer with no meaning in it, are both 查不到; only
         * an answer with at least one meaning is [LOADED].
         */
        fun of(state: WordLookupCardState): ReaderWordWindowPhase = when (state) {
            is WordLookupCardState.Loading -> LOADING
            is WordLookupCardState.Failure -> NOT_FOUND
            is WordLookupCardState.Success ->
                if (ReaderWordWindowContent.coreMeanings(state.explanation).isEmpty()) NOT_FOUND else LOADED
        }
    }
}

/**
 * What a found word's card shows (iOS `ReaderWordCardContent`): the word (a
 * Japanese word in its dictionary form, any other as it was written), its
 * reading, its part of speech, and one or two meanings.
 */
data class ReaderWordWindowContent(
    val headword: String,
    val reading: String?,
    val partOfSpeech: String?,
    val meanings: List<String>
) {
    /** One meaning as it is; two numbered, one to a line. */
    val meaningsText: String
        get() = if (meanings.size <= 1) meanings.firstOrNull().orEmpty()
        else meanings.mapIndexed { index, meaning -> "${index + 1}. $meaning" }.joinToString("\n")

    companion object {
        /** A meaning longer than this is cut, with an ellipsis. */
        const val MEANING_LIMIT = 72

        /** The most meanings the card gives. */
        const val MEANING_COUNT = 2

        fun of(analysis: WordAnalysis, explanation: WordExplanation): ReaderWordWindowContent {
            val surface = explanation.surfaceForm.trim().ifEmpty { analysis.surfaceForm.trim() }
            val headword = if (explanation.language == LanguageCode.JAPANESE) {
                explanation.lemma?.trim()?.takeIf(String::isNotEmpty)
                    ?: analysis.lemma?.trim()?.takeIf(String::isNotEmpty)
                    ?: surface
            } else {
                surface
            }
            val reading = explanation.reading?.trim()
                ?.takeIf { it.isNotEmpty() && it != headword && it != surface }
            return ReaderWordWindowContent(
                headword = headword,
                reading = reading,
                partOfSpeech = explanation.partOfSpeech?.trim()?.takeIf(String::isNotEmpty),
                meanings = coreMeanings(explanation)
            )
        }

        /**
         * The first [MEANING_COUNT] different, non-empty definitions, each on
         * one line (line breaks become spaces) and cut at [MEANING_LIMIT].
         */
        fun coreMeanings(explanation: WordExplanation): List<String> {
            val seen = LinkedHashSet<String>()
            for (definition in explanation.definitions) {
                val line = definition.lines().map(String::trim).filter(String::isNotEmpty).joinToString(" ")
                if (line.isEmpty()) continue
                seen.add(if (line.length > MEANING_LIMIT) line.take(MEANING_LIMIT).trimEnd() + "…" else line)
                if (seen.size == MEANING_COUNT) break
            }
            return seen.toList()
        }
    }
}

/**
 * One window counts one lookup (iOS `ReaderWordWindowLedger`): the window
 * that found its word counts it once, however many times the state is
 * announced; a word the local dictionary does not have counts nothing,
 * because 详细 opens the full sheet, which counts it itself.
 */
class ReaderWordWindowLedger {
    private var counted: Long? = null

    /** True the first time a window in the [ReaderWordWindowPhase.LOADED] phase asks. */
    fun claimLookup(phase: ReaderWordWindowPhase, windowId: Long): Boolean {
        if (phase != ReaderWordWindowPhase.LOADED) return false
        if (counted == windowId) return false
        counted = windowId
        return true
    }

    /** Whether the window already counted its word, so the sheet 详细 opens must not count it again. */
    fun hasCounted(windowId: Long): Boolean = counted == windowId
}
