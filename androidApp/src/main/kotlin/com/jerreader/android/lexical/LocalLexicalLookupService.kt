package com.jerreader.android.lexical

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.BundledLexicalLookupService
import com.jerreader.shared.lexical.LexicalLookupFailure
import com.jerreader.shared.lexical.LexicalLookupService
import com.jerreader.shared.lexical.WordExplanation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What the reader's word window asks (2.10.0): the offline dictionaries only,
 * the package of bundled and downloaded entries and then the small bundled
 * core, in the order [DefaultLexicalLookupService] tries them, but never the
 * online dictionary and never the AI fallback. A word they do not have
 * throws [LexicalLookupFailure.ResultNotFound], which the window shows as
 * 本地词典里没有这个词; 详细 opens the full lookup, which may go online.
 * iOS `OfflineFirstLexicalLookupService.localLookup`.
 */
class LocalLexicalLookupService(
    private val offline: LexicalLookupService,
    private val bundled: LexicalLookupService = BundledLexicalLookupService()
) : LexicalLookupService {
    override suspend fun lookup(
        word: String,
        sentenceContext: String?,
        language: LanguageCode,
        candidates: List<String>
    ): WordExplanation {
        currentCoroutineContext().ensureActive()
        try {
            val result = offline.lookup(word, sentenceContext, language, candidates)
            currentCoroutineContext().ensureActive()
            return result
        } catch (_: LexicalLookupFailure.ResultNotFound) {
            // Continue to the small bundled core.
        }
        currentCoroutineContext().ensureActive()
        val result = bundled.lookup(word, sentenceContext, language, candidates)
        currentCoroutineContext().ensureActive()
        return result
    }
}
