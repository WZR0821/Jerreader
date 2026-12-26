package com.jerreader.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.jerreader.shared.domain.LanguageCode

/**
 * A paragraph of the translate card (2.8.0): the translation
 * ([TranslationCardText]) and the plain reading in 原文
 * ([TranslationCardSourceReading]), 17sp on a 25.5 line in the text colour,
 * in [language]'s glyphs.
 *
 * Android draws it with a `TextView`: Compose's `Text` can only justify by
 * stretching spaces (`TextAlign.Justify` is `JUSTIFICATION_MODE_INTER_WORD`),
 * which does nothing for Chinese and Japanese, so the first line of a
 * paragraph stopped a character or two short of the right edge. A text that
 * is mostly Chinese, Japanese or Korean ([isMostlyCjkText]) breaks greedily,
 * so no line gives characters to the next, and, where the system can
 * (Android 15, API 35), is justified to both edges between characters, the
 * last line of a paragraph left natural; Latin text stays ragged-right with
 * the system's own breaking. The text is selectable: a long press selects
 * any part, and never starts the card's drag (only the header drags).
 * iOS does the same with a UIKit text view (`JerreaderParagraphText`).
 *
 * TalkBack reads [accessibilityText] (译文：…, 原文：…). A non-null
 * [inkDotAlpha] adds the streaming ink dot after the last character, drawn at
 * the opacity it returns each time it is read (the caller animates it); null
 * leaves it off. Reading a state in [inkDotAlpha] redraws the dot alone.
 */
/**
 * The card paragraph's base size and the dictionary's line height in sp. The translation and its
 * window use the same measured line height (`ReaderWindowPlacement.lineHeight`), so the number it
 * reads is this one and not an estimate.
 */
object CardBodyText {
    const val SIZE_SP = 17f
    const val LINE_HEIGHT_SP = 25.5f
    /** The 原文 reading's lines, as iOS sets them closer than the translation's. */
    const val READING_LINE_HEIGHT_SP = 23.5f
}

@Composable
internal expect fun CardParagraphText(
    text: String,
    language: LanguageCode?,
    accessibilityText: String,
    modifier: Modifier = Modifier,
    inkDotAlpha: (() -> Float)? = null,
    /**
     * 2.10.0 点词对照: UTF-16 ranges of [text] to wash in the accent colour (原文 and 译文 use the same one).
     * Android draws them; iOS (this framework's stand-in) ignores the four 点词对照 parameters.
     */
    highlights: List<IntRange> = emptyList(),
    /** A single tap on a character: its UTF-16 offset in [text] (the selection keeps working). Null leaves taps alone. */
    onTapOffset: ((Int) -> Unit)? = null,
    /** 对照 in the selection menu (after 拷贝、全选、翻译): the selected [start, end). Null adds no item. */
    onCompareSelection: ((Int, Int) -> Unit)? = null,
    lineHeightSp: Float = CardBodyText.LINE_HEIGHT_SP,
    /** Translation uses the scaled body font plus a fixed five-point gap. */
    isTranslation: Boolean = false
)

/**
 * Whether [text] is mostly Chinese, Japanese or Korean: it has at least one
 * kana, kanji or hangul character and no more Latin words than that many
 * ([cjk] >= words). A Latin word is a run of alphabetic characters that are
 * not CJK; a CJK character ends one, and digits, punctuation and spaces count
 * for nothing (they only end a word). So "DeepSeek 翻译的中文" and
 * 「日本語の文章に English が少し混ざる。」 are mostly CJK, "The word 猫 means
 * cat." and an English sentence are not, and neither is "2026 · 123".
 * iOS `ParagraphTextLayout` uses the same rule.
 */
fun isMostlyCjkText(text: String): Boolean {
    var cjk = 0
    var words = 0
    var inWord = false
    var index = 0
    while (index < text.length) {
        val first = text[index]
        var codePoint = first.code
        index += 1
        if (first.isHighSurrogate() && index < text.length && text[index].isLowSurrogate()) {
            codePoint = 0x10000 + ((first.code - 0xD800) shl 10) + (text[index].code - 0xDC00)
            index += 1
        }
        when {
            isCjkScalar(codePoint) -> {
                cjk += 1
                inWord = false
            }
            codePoint < 0x10000 && first.isLetter() -> {
                if (!inWord) words += 1
                inWord = true
            }
            else -> inWord = false
        }
    }
    return cjk > 0 && cjk >= words
}

private fun isCjkScalar(codePoint: Int): Boolean =
    codePoint in 0x3040..0x30FF || // hiragana, katakana, and their marks
        codePoint in 0x31F0..0x31FF || // katakana phonetic extensions
        codePoint in 0x3400..0x4DBF || // ideograph extension A
        codePoint in 0x4E00..0x9FFF || // ideographs
        codePoint in 0xF900..0xFAFF || // compatibility ideographs
        codePoint in 0xFF66..0xFF9F || // half-width katakana
        codePoint in 0xAC00..0xD7AF || // hangul syllables
        codePoint in 0x20000..0x3134F // ideograph extensions B and later
