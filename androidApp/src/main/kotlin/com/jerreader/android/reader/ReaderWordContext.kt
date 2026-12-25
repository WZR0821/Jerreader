package com.jerreader.android.reader

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.ReaderSentenceSegmenter

internal object ReaderWordContext {
    /** Use the actual occurrence, even when the preceding sentence repeats the word. */
    fun sentence(before: String, word: String, after: String, language: LanguageCode?): String? {
        if (word.isBlank()) return null
        val left = before.substringAfterLast('\n').takeLast(120)
        val text = left + word + after.substringBefore('\n').take(120)
        val range = ReaderSentenceSegmenter.sentenceRange(text, left.length, language) ?: return word
        return text.substring(range).trim().takeIf { it.contains(word) } ?: word
    }
}
