package com.jerreader.android.lexical

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.LexicalLookupFailure
import com.jerreader.shared.lexical.LexicalLookupService
import com.jerreader.shared.lexical.WordExplanation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 2.10.0: the word window's dictionary is the offline ones only. A word they do not have is
 * ResultNotFound (the window says 本地词典里没有这个词), never a trip to the network.
 */
class LocalLexicalLookupServiceTest {
    private class Stub(private val answer: WordExplanation?) : LexicalLookupService {
        var calls = 0
        override suspend fun lookup(
            word: String, sentenceContext: String?, language: LanguageCode, candidates: List<String>
        ): WordExplanation {
            calls += 1
            return answer ?: throw LexicalLookupFailure.ResultNotFound
        }
    }

    private fun entry(provider: String) = WordExplanation(
        surfaceForm = "猫", lemma = null, reading = "ねこ", language = LanguageCode.JAPANESE,
        partOfSpeech = "名词", definitions = listOf("猫"), providerIdentifier = provider
    )

    private fun lookup(service: LexicalLookupService) =
        runBlocking { service.lookup("猫", null, LanguageCode.JAPANESE, emptyList()) }

    @Test
    fun theOfflinePackageAnswersFirst() {
        val offline = Stub(entry("offline"))
        val bundled = Stub(entry("bundled"))
        assertEquals("offline", lookup(LocalLexicalLookupService(offline, bundled)).providerIdentifier)
        assertEquals(0, bundled.calls)
    }

    @Test
    fun whenThePackageHasNothingTheBundledCoreAnswers() {
        val offline = Stub(null)
        val bundled = Stub(entry("bundled"))
        assertEquals("bundled", lookup(LocalLexicalLookupService(offline, bundled)).providerIdentifier)
        assertEquals(1, offline.calls)
        assertEquals(1, bundled.calls)
    }

    @Test
    fun aWordNeitherHasIsNotFoundAndNothingElseIsAsked() {
        val offline = Stub(null)
        val bundled = Stub(null)
        try {
            lookup(LocalLexicalLookupService(offline, bundled))
            fail("expected ResultNotFound")
        } catch (error: LexicalLookupFailure) {
            assertTrue(error is LexicalLookupFailure.ResultNotFound)
        }
        // The service has no online or AI collaborator to ask: only these two.
        assertEquals(1, offline.calls)
        assertEquals(1, bundled.calls)
    }
}
