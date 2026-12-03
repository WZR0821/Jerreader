package com.jerreader.android.comic

import com.jerreader.android.lexical.BundledJapaneseDictionary
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.LexicalLookupService
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.TranslationResult
import kotlinx.coroutines.CancellationException

/**
 * The local lookup a comic session is given for sound effects (2.2.2 §6.5):
 * the dictionaries on the device only, never Wiktionary or an AI service. A
 * miss is null, and the card then translates through the usual service.
 *
 * The ordinary lookup service keeps its whole chain (offline, bundled,
 * Wiktionary, then the AI explanation); only the comic sound branch is held to
 * this one, as iOS `startComicSoundLookupOrTranslate` queries its bundled
 * Japanese–Chinese lexicon only.
 */
fun interface ComicLocalLookup {
    /** The entry for Japanese [word], or null when the device's dictionaries have none. */
    suspend fun lookup(word: String, context: String?): WordExplanation?

    companion object {
        /**
         * Japanese through [dictionary] alone: in the app the offline package
         * store, whose Japanese path reads the bundled JMdict first (2.2.3),
         * then the bundled lexicon, and nothing on the network. Any failure
         * counts as a miss.
         */
        fun offline(dictionary: LexicalLookupService): ComicLocalLookup = object : ComicLocalLookup {
            override suspend fun lookup(word: String, context: String?): WordExplanation? =
                try {
                    dictionary.lookup(word, context, LanguageCode.JAPANESE)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // LexicalLookupFailure.ResultNotFound, or the lexicon failing to load.
                    null
                }
        }
    }
}

/** A sound effect the local dictionary knew: the card's body, the learning record and the card's result. */
internal data class ComicSoundLookupHit(
    val lookup: ComicSoundLookup,
    val explanation: WordExplanation,
    val result: TranslationResult
)

/**
 * The dictionary step of a comic sound-effect card, aligned with iOS
 * `startComicSoundLookupOrTranslate`: the reading in its lookup form goes to
 * the local dictionary only; a hit becomes the card (eyebrow 拟声词 · 词典,
 * source badge [SOURCE_BADGE], provider [PROVIDER_IDENTIFIER]); a miss is
 * null, and the card is translated as any other, under that service's name.
 */
internal object ComicSoundLookupFlow {
    const val PROVIDER_IDENTIFIER = "local-dictionary"
    const val SOURCE_BADGE = "本地词典"

    suspend fun lookUp(
        text: String,
        context: String?,
        targetLanguage: LanguageCode,
        local: ComicLocalLookup
    ): ComicSoundLookupHit? {
        val word = MangaTextPolicy.soundEffectLookupForm(text)
        if (word.isBlank()) return null
        val sentence = context ?: text
        val entry = local.lookup(word, sentence) ?: return null
        val definitions = definitions(entry)
        if (definitions.isEmpty()) return null
        val headword = entry.lemma?.takeIf(String::isNotBlank) ?: entry.surfaceForm
        val reading = entry.reading?.takeIf(String::isNotBlank)
        val explanation = entry.copy(reading = reading, definitions = definitions, sentenceContext = sentence)
        val summary = listOf(
            reading?.let { "$headword（$it）" } ?: headword,
            definitions.joinToString("\n") { "· $it" }
        ).joinToString("\n")
        return ComicSoundLookupHit(
            lookup = ComicSoundLookup(
                headword = headword,
                reading = reading,
                definitions = definitions,
                explanation = explanation
            ),
            explanation = explanation,
            result = TranslationResult(
                translatedText = summary,
                sourceLanguage = LanguageCode.JAPANESE,
                targetLanguage = targetLanguage,
                providerIdentifier = PROVIDER_IDENTIFIER,
                isFromCache = true,
                answerSource = AIAnswerSource(modelName = SOURCE_BADGE, isAIModel = false)
            )
        )
    }

    /**
     * A JMdict sense is already one line, "扑通扑通（thump-thump; bang-bang）":
     * splitting it on 「;」 would cut its English apart, so it is kept whole.
     */
    fun definitions(entry: WordExplanation): List<String> =
        if (entry.providerIdentifier == BundledJapaneseDictionary.PROVIDER_IDENTIFIER) {
            entry.definitions.map(String::trim).filter(String::isNotEmpty)
        } else {
            definitions(entry.definitions)
        }

    /** One definition a line, as iOS splits the lexicon's text on 「；」「;」 and line breaks. */
    fun definitions(raw: List<String>): List<String> = raw
        .flatMap { it.split('；', ';', '\n') }
        .map(String::trim)
        .filter(String::isNotEmpty)
}
