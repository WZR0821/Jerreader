package com.jerreader.android.comic

import com.jerreader.shared.manga.MangaLanguageJudgement
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextPolicy

/**
 * Whether one block of a Japanese or untagged book is read again in Chinese
 * (2.9.0, the loop of iOS `MangaPageTextReader.read`), kept apart from the
 * reader so the rule is tested without ML Kit or a bitmap.
 *
 * What the Japanese model makes of a simplified Chinese balloon is kanji and
 * few kana (清向, 不孩是送的啊), so a first reading that [MangaTextPolicy.mayBeChinese]
 * is read again, from the same crop, with the Chinese model; the block is
 * judged Chinese only when that second reading is clearly Chinese
 * ([MangaTextPolicy.isClearlyChinese]), past the Shift_JIS check. Anything
 * else is judged as before from the first reading. A block is read again once
 * at most, whatever crops it is tried with: the time stays bounded.
 *
 * The other direction of iOS (kana in a Chinese book read again in Japanese)
 * is not here: Android reads a Chinese book with the Japanese model already,
 * so the first reading is that reading ([MangaPageTextReader.languageOf]).
 */
internal class MangaLanguageRereader(
    private val book: MangaTextLanguage,
    /** False when the reader asked for a language (the card's 语言 row): then it is read in that, not judged again. */
    private val enabled: Boolean = true,
    /** Whether the block is a short balloon; asked only when a second reading is made. */
    private val isShortBalloon: () -> Boolean
) {
    /** A second reading in Chinese, taken in place of the first. */
    class Rereading(
        val text: String,
        val language: MangaTextLanguage = MangaTextLanguage.CHINESE,
        val judgement: MangaLanguageJudgement = MangaLanguageJudgement.SCRIPT
    )

    private var readAgain = false

    /** How many second readings were made (0 or 1). */
    val rereads: Int get() = if (readAgain) 1 else 0

    /**
     * The Chinese reading to take in place of [first], or null to judge
     * [first] as usual. [readInChinese] reads the same crop with the Chinese
     * model; it is called at most once for the block.
     */
    suspend fun rereading(first: String, readInChinese: suspend () -> String?): Rereading? {
        if (!enabled || readAgain || book != MangaTextLanguage.JAPANESE || !MangaTextPolicy.mayBeChinese(first)) return null
        readAgain = true
        val again = readInChinese().orEmpty()
        return if (MangaTextPolicy.isClearlyChinese(again, shortBalloon = isShortBalloon())) Rereading(again) else null
    }
}
