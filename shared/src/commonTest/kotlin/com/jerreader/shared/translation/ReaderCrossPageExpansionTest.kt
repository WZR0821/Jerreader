package com.jerreader.shared.translation

import com.jerreader.shared.domain.LanguageCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderCrossPageExpansionTest {
    /**
     * 2.5.0: the card's 更多 offers 扩展跨页句段 only for a sentence a page
     * edge seems to cut, as iOS
     * `testCrossPageExpansionIsOfferedOnlyForASentenceAPageEdgeCut`.
     */
    @Test
    fun crossPageExpansionIsOfferedOnlyForASentenceAPageEdgeCut() {
        val resolver = ReaderCrossPageTranslationResolver
        // Cut at the page's end: it stops without ending its sentence.
        assertTrue(resolver.touchesPageEdge("She read until", null, LanguageCode.ENGLISH))
        assertTrue(resolver.touchesPageEdge("彼女は家に", null, LanguageCode.JAPANESE))
        // Cut at the page's start: the text around it shows the sentence began earlier.
        assertTrue(
            resolver.touchesPageEdge(
                "帰りました。",
                "彼女は家に帰りました。それから本を開きました。",
                LanguageCode.JAPANESE
            )
        )
        // Whole sentences inside the page.
        assertFalse(
            resolver.touchesPageEdge(
                "She went home.",
                "The evening was quiet. She went home. Then she slept.",
                LanguageCode.ENGLISH
            )
        )
        assertFalse(resolver.touchesPageEdge("彼女は家に帰りました。", null, LanguageCode.JAPANESE))
        assertFalse(resolver.touchesPageEdge("「何だよ」", null, LanguageCode.JAPANESE))
        assertFalse(resolver.touchesPageEdge("He said \"Stop.\"", null, LanguageCode.ENGLISH))
        assertFalse(resolver.touchesPageEdge("  ", null, LanguageCode.ENGLISH))
    }

    /**
     * 2.5.0 review: a short page-end fragment is not a word, and a heading or
     * a line ending in 「――」「：」 is not cut by a page edge; iOS
     * `testCrossPageExpansionTellsFragmentsFromWordsAndHeadingsFromCuts`, the same cases.
     */
    @Test
    fun crossPageExpansionTellsFragmentsFromWordsAndHeadingsFromCuts() {
        val resolver = ReaderCrossPageTranslationResolver
        val words = listOf(
            "食べ物" to LanguageCode.JAPANESE,
            "話し合い" to LanguageCode.JAPANESE,
            "特に" to LanguageCode.JAPANESE,
            "東京" to LanguageCode.JAPANESE,
            "言って" to LanguageCode.JAPANESE,
            "一石二鸟" to LanguageCode.CHINESE_SIMPLIFIED,
            "reading" to LanguageCode.ENGLISH
        )
        words.forEach { (text, language) -> assertTrue(resolver.isSingleWord(text, language), "$text is a word") }
        val fragments = listOf(
            "彼はそう言って" to LanguageCode.JAPANESE,
            "彼女は家に" to LanguageCode.JAPANESE,
            "ゲームを" to LanguageCode.JAPANESE,
            "バスで" to LanguageCode.JAPANESE,
            "彼は" to LanguageCode.JAPANESE,
            "他这么说着" to LanguageCode.CHINESE_SIMPLIFIED,
            "She read" to LanguageCode.ENGLISH,
            "食べ物" to null
        )
        fragments.forEach { (text, language) -> assertFalse(resolver.isSingleWord(text, language), "$text is not a word") }
        // 「彼はそう言って」 at a page's end is offered; a word is not.
        assertTrue(resolver.offersExpansion("彼はそう言って", null, LanguageCode.JAPANESE))
        assertFalse(resolver.offersExpansion("食べ物", null, LanguageCode.JAPANESE))
        assertFalse(resolver.offersExpansion("彼女は家に帰りました。", null, LanguageCode.JAPANESE))

        // A line ending in a dash or a colon, and a heading, end where they are meant to.
        assertFalse(resolver.touchesPageEdge("そうか――", null, LanguageCode.JAPANESE))
        assertFalse(resolver.touchesPageEdge("そうか——", null, LanguageCode.CHINESE_SIMPLIFIED))
        assertFalse(resolver.touchesPageEdge("彼は振り返って言った：", null, LanguageCode.JAPANESE))
        assertFalse(resolver.touchesPageEdge("He said:", null, LanguageCode.ENGLISH))
        assertFalse(resolver.touchesPageEdge("第一章　旅立ち", "第一章 旅立ち 朝が来た。", LanguageCode.JAPANESE))
        assertFalse(resolver.touchesPageEdge("第3話 再会", null, LanguageCode.JAPANESE))
        assertFalse(resolver.touchesPageEdge("プロローグ", null, LanguageCode.JAPANESE))
        assertFalse(resolver.touchesPageEdge("Chapter 3", "Chapter 3 The rain had stopped.", LanguageCode.ENGLISH))
        assertFalse(resolver.touchesPageEdge("Part II", null, LanguageCode.ENGLISH))
        assertFalse(resolver.touchesPageEdge("十二", null, LanguageCode.JAPANESE))
        // Not headings: they still stop without ending their sentence.
        assertTrue(resolver.touchesPageEdge("第一に考えるべきは", null, LanguageCode.JAPANESE))
        assertTrue(resolver.touchesPageEdge("Chapters of my life were", null, LanguageCode.ENGLISH))
        assertTrue(resolver.touchesPageEdge("Part of the plan was", null, LanguageCode.ENGLISH))
        assertTrue(resolver.endsLine("（そうか――）"))
        assertFalse(resolver.endsLine("そうか"))
    }

    @Test
    fun expandsEnglishSentenceCutByPageBoundary() {
        val context = ReaderCrossPageContextBuilder.context(
            sourceText = "She read until",
            previousPageText = "The evening was quiet.",
            localContext = "The evening was quiet. She read until",
            nextPageText = "the rain stopped. Then she slept."
        )
        val expansion = ReaderCrossPageTranslationResolver.expansion(
            sourceText = "She read until",
            contextText = context,
            language = LanguageCode.ENGLISH
        )
        assertEquals("She read until the rain stopped.", expansion?.text)
    }

    @Test
    fun expandsJapaneseSentenceAcrossPages() {
        val context = ReaderCrossPageContextBuilder.context(
            sourceText = "彼女は家に",
            previousPageText = "雨が降っていた。",
            localContext = "雨が降っていた。彼女は家に",
            nextPageText = "帰りました。それから本を開きました。"
        )
        val expansion = ReaderCrossPageTranslationResolver.expansion(
            sourceText = "彼女は家に",
            contextText = context,
            language = LanguageCode.JAPANESE
        )
        // Only the sentence that actually contains the selection is completed;
        // the preceding sentence stays out of the request.
        assertEquals("彼女は家に帰りました。", expansion?.text)
    }

    @Test
    fun keepsQuotedJapaneseTerminatorWithItsQuotationParticle() {
        val range = ReaderSentenceSegmenter.sentenceRange(
            text = "「本当？」と彼は言った。次の話。",
            offset = 1,
            language = LanguageCode.JAPANESE
        )
        assertEquals("「本当？」と彼は言った。", range?.let { "「本当？」と彼は言った。次の話。".substring(it) })
    }

    /**
     * 2.5.0 §2: …… ―― and ー are not sentence ends, so the marks put back in
     * comic and scanned-PDF readings do not cut a sentence (iOS
     * `testQuickSentenceSegmentationKeepsEllipsesDashesAndLongVowels`).
     */
    @Test
    fun keepsEllipsesDashesAndLongVowelsInsideTheSentence() {
        val japanese = listOf(
            Triple("そんな……まさか。次の文。", "まさか", "そんな……まさか。"),
            Triple("そんな……。次の文。", "そんな", "そんな……。"),
            Triple("彼は――いや、私は行く。次の文。", "いや", "彼は――いや、私は行く。"),
            Triple("コーヒーを飲む。次の文。", "コーヒー", "コーヒーを飲む。"),
            Triple("すごーい！次の文。", "すごーい", "すごーい！"),
            Triple("あ……あの……ちょっと。次の文。", "あの", "あ……あの……ちょっと。"),
            Triple("待って...まだ。次の文。", "まだ", "待って...まだ。")
        )
        for ((text, target, sentence) in japanese) {
            val range = ReaderSentenceSegmenter.sentenceRange(text, text.indexOf(target), LanguageCode.JAPANESE)
            assertEquals(sentence, range?.let { text.substring(it) }, target)
        }
        val chinese = "他说……我不知道——真的。下一句。"
        val range = ReaderSentenceSegmenter.sentenceRange(
            chinese, chinese.indexOf("我不知道"), LanguageCode.CHINESE_SIMPLIFIED
        )
        assertEquals("他说……我不知道——真的。", range?.let { chinese.substring(it) })
    }

    @Test
    fun keepsAWholeSpokenLineTogetherWhenItContainsATerminator() {
        val text = "「何だよ、それ。手頃なあばらやって」敦也は翔太を見下ろした。"
        val range = ReaderSentenceSegmenter.sentenceRange(text, 3, LanguageCode.JAPANESE)
        assertEquals("「何だよ、それ。手頃なあばらやって」", range?.let { text.substring(it) })
    }

    @Test
    fun startsANewSentenceAfterTheSpokenLineEnds() {
        val text = "「何だよ、それ。手頃なあばらやって」敦也は翔太を見下ろした。"
        val range = ReaderSentenceSegmenter.sentenceRange(text, 20, LanguageCode.JAPANESE)
        assertEquals("敦也は翔太を見下ろした。", range?.let { text.substring(it) })
    }

    @Test
    fun keepsAQuotedTerminatorInsideTheSentenceThatReportsIt() {
        val text = "彼は「そうか。」と頷いた。次の話。"
        val range = ReaderSentenceSegmenter.sentenceRange(text, 0, LanguageCode.JAPANESE)
        assertEquals("彼は「そうか。」と頷いた。", range?.let { text.substring(it) })
    }

    @Test
    fun splitsSpokenLinesThatHaveNoTerminator() {
        val text = "「待てよ」「どういうことだ」敦也がいった。"
        val expected = mapOf("待て" to "「待てよ」", "どういう" to "「どういうことだ」", "敦也" to "敦也がいった。")
        for ((target, sentence) in expected) {
            val range = ReaderSentenceSegmenter.sentenceRange(text, text.indexOf(target), LanguageCode.JAPANESE)
            assertEquals(sentence, range?.let { text.substring(it) }, target)
        }
    }

    @Test
    fun keepsAQuoteUsedAsANounInItsSentence() {
        for (sentence in listOf("「待てよ」の一言で彼は止まった。", "最初の言葉は「待てよ」だった。")) {
            val text = sentence + "次の話。"
            val range = ReaderSentenceSegmenter.sentenceRange(text, text.indexOf("待て"), LanguageCode.JAPANESE)
            assertEquals(sentence, range?.let { text.substring(it) })
        }
    }

    @Test
    fun keepsTheMarkThatFollowsASpokenLine() {
        val text = "「待てよ」。敦也がいった。"
        val range = ReaderSentenceSegmenter.sentenceRange(text, 1, LanguageCode.JAPANESE)
        assertEquals("「待てよ」。", range?.let { text.substring(it) })
    }

    @Test
    fun startsANewSentenceAtAnAdverbAfterASpokenLine() {
        val text = "「待てよ」もう遅い。"
        val range = ReaderSentenceSegmenter.sentenceRange(text, text.indexOf("遅い"), LanguageCode.JAPANESE)
        assertEquals("もう遅い。", range?.let { text.substring(it) })
    }

    @Test
    fun stillSplitsWhenTheQuoteNeverCloses() {
        // A half-quoted paragraph must not collapse into a single sentence.
        val text = "「何だよ、それ。手頃なあばらやって"
        val range = ReaderSentenceSegmenter.sentenceRange(text, 3, LanguageCode.JAPANESE)
        assertEquals("「何だよ、それ。", range?.let { text.substring(it) })
    }

    @Test
    fun doesNotEndTheSentenceAtAClosingParenthesis() {
        val text = "これは（たぶん）本当だ。次の話。"
        val range = ReaderSentenceSegmenter.sentenceRange(text, 0, LanguageCode.JAPANESE)
        assertEquals("これは（たぶん）本当だ。", range?.let { text.substring(it) })
    }

    @Test
    fun doesNotSplitEnglishAbbreviationsOrDecimals() {
        val text = "J. K. Rowling wrote it in 3.14 days. Next sentence."
        val range = ReaderSentenceSegmenter.sentenceRange(text, 0, LanguageCode.ENGLISH)
        assertEquals("J. K. Rowling wrote it in 3.14 days.", range?.let { text.substring(it) })
    }

    @Test
    fun keepsEnglishQuotedTerminatorWithItsReportingClause() {
        val text = "\"Stop!\" he said. Then he left."
        val range = ReaderSentenceSegmenter.sentenceRange(text, 2, LanguageCode.ENGLISH)
        assertEquals("\"Stop!\" he said.", range?.let { text.substring(it) })
    }

    @Test
    fun stillBreaksWhenTheNextSentenceStartsAfterAQuote() {
        val text = "\"Stop!\" Then he left."
        val range = ReaderSentenceSegmenter.sentenceRange(text, 2, LanguageCode.ENGLISH)
        assertEquals("\"Stop!\"", range?.let { text.substring(it) })
    }

    @Test
    fun returnsNullWithoutTrustworthyContext() {
        assertNull(
            ReaderCrossPageTranslationResolver.expansion(
                sourceText = "She read until",
                contextText = "She read until",
                language = LanguageCode.ENGLISH
            )
        )
        assertNull(
            ReaderCrossPageContextBuilder.context(
                sourceText = "She read until",
                previousPageText = null,
                localContext = null,
                nextPageText = null
            )
        )
    }

    @Test
    fun refusesNeighbouringTextFromAnotherChapter() {
        val context = ReaderCrossPageContextBuilder.context(
            sourceText = "She read until",
            currentResourceIdentifier = "ch1.xhtml",
            currentChapterIdentifier = "chapter-1",
            previousPage = ReaderCrossPageTextFragment("ch1.xhtml", "chapter-1", "It rained."),
            localContext = "It rained. She read until",
            nextPage = ReaderCrossPageTextFragment("ch2.xhtml", "chapter-2", "A new chapter began.")
        )
        assertTrue(context != null && !context.contains("A new chapter began"))
    }
}
