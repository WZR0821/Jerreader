package com.jerreader.android.comic

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.TranslationResult

/**
 * The rules behind a comic card's 语言 row (2.9.0) that need no page or
 * recognizer, kept apart from [ComicReaderSession] so they can be tested.
 */
internal object ComicCardLanguages {
    /**
     * Whether a new source language reads the block again before it is
     * translated: only a block read off the page ([hasLocation]) that still
     * holds the recognizer's own text. A reading the reader revised or typed
     * is theirs, and is only translated from the new language.
     */
    fun readsAgain(
        sourceChanged: Boolean,
        hasLocation: Boolean,
        isRevised: Boolean,
        isManualEntry: Boolean,
        text: String
    ): Boolean = sourceChanged && hasLocation && !isRevised && !isManualEntry && text.isNotEmpty()

    /**
     * Where the block is read again: its text's own box (the balloon's when
     * that is not a usable place), a little wider each side so its ink is
     * inside whole, kept on the page.
     */
    fun readAgainRect(block: MangaReadBlock): ComicUnitRect {
        val box = if (block.textBounds.isPlausibleOnPage) block.textBounds else block.bounds
        val growX = box.width * READ_AGAIN_GROWTH
        val growY = box.height * READ_AGAIN_GROWTH
        val left = (box.x - growX).coerceIn(0.0, 1.0)
        val top = (box.y - growY).coerceIn(0.0, 1.0)
        val right = (box.x + box.width + growX).coerceIn(0.0, 1.0)
        val bottom = (box.y + box.height + growY).coerceIn(0.0, 1.0)
        return ComicUnitRect(left, top, right - left, bottom - top)
    }

    /** A book's language tag as a language the app translates from; null for none or another one. */
    fun languageOfTag(tag: String?): LanguageCode? {
        val lowered = tag?.trim()?.lowercase().orEmpty()
        return when {
            lowered.startsWith("ja") -> LanguageCode.JAPANESE
            lowered.startsWith("en") -> LanguageCode.ENGLISH
            lowered.startsWith("zh") -> LanguageCode.CHINESE_SIMPLIFIED
            else -> null
        }
    }

    /**
     * 本书都用这个源语言 changes the book's language tag, and a comic with no
     * reading direction of its own reads in the way its language says (日语
     * right to left, the others left to right). So when the book has no
     * direction of its own yet, the direction it reads in now ([effective])
     * is written down first, and turning the pages stays as it was. Null when
     * the book already has one.
     */
    fun directionToPin(state: ComicBookState, effective: ComicReadingDirection): ComicReadingDirection? =
        effective.takeIf { state.directionOverride == null }

    /** Who 'translated' a block that is already Chinese: no one (2.9.0). */
    const val ALREADY_CHINESE_PROVIDER = "already-chinese"

    /**
     * What the card of a block already in Chinese holds as its finished text
     * (2.9.0): the reading itself, from no service. Not from the cache, not an
     * AI answer, so nothing counts as usage.
     */
    fun alreadyChineseResult(text: String): TranslationResult = TranslationResult(
        translatedText = text,
        sourceLanguage = LanguageCode.CHINESE_SIMPLIFIED,
        targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
        providerIdentifier = ALREADY_CHINESE_PROVIDER,
        answerSource = AIAnswerSource(modelName = "", isAIModel = false)
    )

    /** Whether [result] is the finished text of [alreadyChineseResult]. */
    fun isAlreadyChinese(result: TranslationResult): Boolean = result.providerIdentifier == ALREADY_CHINESE_PROVIDER

    /** 0.06 of the box on each side. */
    private const val READ_AGAIN_GROWTH = 0.06
}
