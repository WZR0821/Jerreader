package com.jerreader.android.comic

import com.jerreader.android.lexical.BundledJapaneseDictionary
import com.jerreader.android.lexical.DefaultLexicalLookupService
import com.jerreader.android.lexical.ResilientLexicalLookupService
import com.jerreader.android.reader.TranslationCardStreaming
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.LexicalLookupFailure
import com.jerreader.shared.lexical.LexicalLookupService
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.ContextExplanationRequest
import com.jerreader.shared.translation.ContextExplanationResult
import com.jerreader.shared.translation.ContextExplanationService
import com.jerreader.shared.translation.MockTranslationService
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.translation.TranslationService
import com.jerreader.shared.ui.TranslationCardState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.2 §6.5: a comic sound effect is looked up in the device's dictionaries
 * only. Spies count every call to the online steps (Wiktionary, the AI
 * explanation); a miss is translated, here by the offline Mock.
 */
class ComicSoundLookupFlowTest {
    private class CountingLexicon(private val answer: (String) -> WordExplanation?) : LexicalLookupService {
        val words = mutableListOf<String>()

        override suspend fun lookup(
            word: String,
            sentenceContext: String?,
            language: LanguageCode,
            candidates: List<String>
        ): WordExplanation {
            words += word
            return answer(word) ?: throw LexicalLookupFailure.ResultNotFound
        }
    }

    private class CountingExplanation : ContextExplanationService {
        var calls = 0

        override suspend fun explain(request: ContextExplanationRequest): ContextExplanationResult {
            calls += 1
            return ContextExplanationResult(explanation = "AI 的解释", providerIdentifier = "ai-spy")
        }
    }

    private class CountingTranslation : TranslationService {
        private val mock = MockTranslationService()
        var calls = 0
        override val identifier: String get() = mock.identifier

        override suspend fun translate(request: TranslationRequest): TranslationResult {
            calls += 1
            return mock.translate(request)
        }
    }

    private val dokidoki = WordExplanation(
        surfaceForm = "ドキドキ",
        lemma = "ドキドキ",
        reading = "どきどき",
        language = LanguageCode.JAPANESE,
        partOfSpeech = "副词",
        definitions = listOf("心怦怦跳；忐忑不安"),
        usageNote = "Jerreader 基础词条 · 离线释义",
        providerIdentifier = "ja-zh-bundled-test"
    )

    @Test
    fun aLocalHitReachesNoOnlineService() = runBlocking {
        val offline = CountingLexicon { word -> dokidoki.copy(surfaceForm = word) }
        val wiktionary = CountingLexicon { null }
        val ai = CountingExplanation()
        val translation = CountingTranslation()

        val hit = ComicSoundLookupFlow.lookUp(
            text = "ドキドキ！",
            context = "ドキドキ！ 来た",
            targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
            local = ComicLocalLookup.offline(offline)
        )

        assertNotNull(hit)
        hit!!
        assertEquals(listOf(MangaTextPolicy.soundEffectLookupForm("ドキドキ！")), offline.words)
        assertEquals("Wiktionary", 0, wiktionary.words.size)
        assertEquals("AI explanation", 0, ai.calls)
        assertEquals("translation", 0, translation.calls)

        // Marked as the local dictionary's, as iOS marks it.
        assertEquals(ComicSoundLookupFlow.PROVIDER_IDENTIFIER, hit.result.providerIdentifier)
        assertEquals("local-dictionary", hit.result.providerIdentifier)
        assertEquals(AIAnswerSource(modelName = "本地词典", isAIModel = false), hit.result.answerSource)
        assertEquals(LanguageCode.JAPANESE, hit.result.sourceLanguage)
        assertEquals(LanguageCode.CHINESE_SIMPLIFIED, hit.result.targetLanguage)
        assertEquals(listOf("心怦怦跳", "忐忑不安"), hit.lookup.definitions)
        assertEquals("ドキドキ", hit.lookup.headword)
        assertEquals("どきどき", hit.lookup.reading)
        assertEquals("ドキドキ（どきどき）\n· 心怦怦跳\n· 忐忑不安", hit.result.translatedText)
        // The learning record keeps the sentence and the split definitions.
        assertEquals("ドキドキ！ 来た", hit.explanation.sentenceContext)
        assertEquals(hit.lookup.definitions, hit.explanation.definitions)
    }

    @Test
    fun aLocalMissIsTranslatedWithoutTouchingWiktionary() = runBlocking {
        val offline = CountingLexicon { null }
        val wiktionary = CountingLexicon { dokidoki }
        val ai = CountingExplanation()
        val translation = CountingTranslation()
        val text = "ゴゴゴゴ"

        val hit = ComicSoundLookupFlow.lookUp(
            text = text,
            context = null,
            targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
            local = ComicLocalLookup.offline(offline)
        )

        assertNull(hit)
        assertEquals(1, offline.words.size)
        assertEquals("Wiktionary", 0, wiktionary.words.size)
        assertEquals("AI explanation", 0, ai.calls)

        // The card then translates as any other card (ComicReaderSession.streamTranslation).
        val published = mutableListOf<TranslationCardState>()
        val state = TranslationCardStreaming.translate(
            request = TranslationRequest(
                text = text,
                sourceLanguage = LanguageCode.JAPANESE,
                targetLanguage = LanguageCode.CHINESE_SIMPLIFIED
            ),
            service = translation,
            isCurrent = { true },
            publish = { published += it },
            unavailableMessage = "暂时无法翻译"
        )
        assertTrue("translated: $state", state is TranslationCardState.Success)
        val success = state as TranslationCardState.Success
        assertEquals(1, translation.calls)
        // The card names the service that translated it, not the dictionary.
        assertEquals("mock-v1", success.result.providerIdentifier)
        assertNotEquals(ComicSoundLookupFlow.PROVIDER_IDENTIFIER, success.result.providerIdentifier)
        assertEquals("Wiktionary", 0, wiktionary.words.size)
        assertEquals("AI explanation", 0, ai.calls)
    }

    @Test
    fun aFailingOrEmptyLocalEntryCountsAsAMiss() = runBlocking {
        val broken = ComicLocalLookup.offline(CountingLexicon { throw IllegalStateException("lexicon not loaded") })
        assertNull(ComicSoundLookupFlow.lookUp("ドキドキ", null, LanguageCode.CHINESE_SIMPLIFIED, broken))

        val empty = ComicLocalLookup.offline(CountingLexicon { dokidoki.copy(definitions = listOf(" ；; ")) })
        assertNull(ComicSoundLookupFlow.lookUp("ドキドキ", null, LanguageCode.CHINESE_SIMPLIFIED, empty))

        assertEquals(
            listOf("甲", "乙", "丙", "丁"),
            ComicSoundLookupFlow.definitions(listOf("甲；乙;丙\n丁", " ", ""))
        )
    }

    /** 2.2.3: a JMdict sense is one line; its English is not cut at 「;」. */
    @Test
    fun aBundledJMdictHitKeepsEachSenseWhole() = runBlocking {
        val jmdict = WordExplanation(
            surfaceForm = "ドキドキ",
            lemma = "ドキドキ",
            reading = null,
            language = LanguageCode.JAPANESE,
            partOfSpeech = "副词",
            definitions = listOf(
                "扑通扑通（thump-thump; bang-bang; pit-a-pat）",
                "心跳加速（to beat fast (of one's heart); to throb; to pound）"
            ),
            usageNote = BundledJapaneseDictionary.USAGE_NOTE,
            providerIdentifier = BundledJapaneseDictionary.PROVIDER_IDENTIFIER
        )
        val offline = CountingLexicon { word -> jmdict.copy(surfaceForm = word) }

        val hit = ComicSoundLookupFlow.lookUp(
            text = "ドキドキ！",
            context = null,
            targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
            local = ComicLocalLookup.offline(offline)
        )

        assertNotNull(hit)
        hit!!
        assertEquals(jmdict.definitions, hit.lookup.definitions)
        assertEquals("ドキドキ", hit.lookup.headword)
        assertNull(hit.lookup.reading)
        assertEquals(
            "ドキドキ\n· 扑通扑通（thump-thump; bang-bang; pit-a-pat）\n· 心跳加速（to beat fast (of one's heart); to throb; to pound）",
            hit.result.translatedText
        )
        assertEquals(ComicSoundLookupFlow.PROVIDER_IDENTIFIER, hit.result.providerIdentifier)
    }

    /** The ordinary lookup service keeps its call order: offline, bundled, Wiktionary, then the AI. */
    @Test
    fun theOrdinaryLookupKeepsItsOnlineFallbacks() = runBlocking {
        val offline = CountingLexicon { null }
        val bundled = CountingLexicon { null }
        val wiktionary = CountingLexicon { null }
        val ai = CountingExplanation()
        val ordinary = ResilientLexicalLookupService(
            DefaultLexicalLookupService(offline = offline, bundled = bundled, remote = wiktionary),
            ai
        )

        val explained = ordinary.lookup("ゴゴゴゴ", "ゴゴゴゴ", LanguageCode.JAPANESE)

        assertEquals(1, offline.words.size)
        assertEquals(1, bundled.words.size)
        assertEquals(1, wiktionary.words.size)
        assertEquals(1, ai.calls)
        assertEquals("ai-spy", explained.providerIdentifier)
    }
}
