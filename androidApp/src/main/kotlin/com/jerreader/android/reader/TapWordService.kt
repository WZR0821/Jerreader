package com.jerreader.android.reader

import android.content.Context
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.TapWordLexicon
import com.jerreader.shared.lexical.TapWordSegmenter
import com.jerreader.shared.lexical.TapWordUnit
import java.text.Normalizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 点词切分 (2.10.0 R3): the tables (assets ja_lexicon.tsv and zh_words.txt, the same files as shared/data;
 * a test pins their hashes) are built once in the background, started by the app a few seconds after launch or by
 * the first translation window, whichever comes first. A tap that comes before they are ready waits up to
 * [waitMs]; after that this tap falls back to one character per unit (symbols as in the full rules) and the caller
 * only highlights it and sends no request. The interface for the window code is [unitAt].
 */
class TapWordService(
    private val context: Context,
    private val scope: CoroutineScope,
    private val waitMs: Long = 1500
) {
    private val ready = CompletableDeferred<TapWordSegmenter?>()
    private var started = false

    /** True once the tables are built. */
    @Volatile var isReady: Boolean = false
        private set

    @Volatile private var built: TapWordSegmenter? = null

    /** Starts the background build, once. Safe to call from anywhere, any number of times. */
    fun ensureStarted() {
        synchronized(this) {
            if (started) return
            started = true
        }
        scope.launch(Dispatchers.Default) {
            val segmenter = runCatching {
                val nfkc: (String) -> String = { Normalizer.normalize(it, Normalizer.Form.NFKC) }
                val lexicon = TapWordLexicon.parse(readAsset(JA_LEXICON_ASSET), nfkc)
                val zhWords = TapWordLexicon.parseWords(readAsset(ZH_WORDS_ASSET))
                TapWordSegmenter(lexicon, zhWords, nfkc)
            }.getOrNull()
            built = segmenter
            isReady = segmenter != null
            ready.complete(segmenter)
        }
    }

    /**
     * The unit a tap at [utf16Offset] selects, or null on white space: `(start, end, isFunction)` in UTF-16
     * offsets. A function unit (particle, punctuation, symbol, English article) sends no request. [language]
     * is `ja`, `en` or `zh`. When the tables are not ready within [waitMs] (or could not be built) the answer is
     * the single-character unit and [degraded] says so (highlight only, no request).
     */
    suspend fun unitAt(text: String, language: String, utf16Offset: Int): TapWordResult {
        ensureStarted()
        val segmenter = withTimeoutOrNull(waitMs) { ready.await() }
        return if (segmenter == null) {
            TapWordResult(TapWordSegmenter.singleCharacterUnitAt(text, utf16Offset), degraded = true)
        } else {
            TapWordResult(segmenter.unitAt(text, language, utf16Offset), degraded = false)
        }
    }

    suspend fun unitAt(text: String, language: LanguageCode, utf16Offset: Int): TapWordResult =
        unitAt(text, languageKey(language), utf16Offset)

    /** Whether the Japanese table has [word] whole; false while the tables are still being built. */
    fun isJapaneseHeadword(word: String): Boolean {
        ensureStarted()
        return built?.isJapaneseHeadword(word) == true
    }

    private fun readAsset(name: String): String =
        context.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    companion object {
        const val JA_LEXICON_ASSET = "ja_lexicon.tsv"
        const val ZH_WORDS_ASSET = "zh_words.txt"

        fun languageKey(language: LanguageCode): String = when (language) {
            LanguageCode.JAPANESE -> "ja"
            LanguageCode.ENGLISH -> "en"
            LanguageCode.CHINESE_SIMPLIFIED -> "zh"
        }
    }
}

/** [unit] is null on white space; [degraded] = the tables were not ready, the unit is one character and no request should follow. */
data class TapWordResult(val unit: TapWordUnit?, val degraded: Boolean)
