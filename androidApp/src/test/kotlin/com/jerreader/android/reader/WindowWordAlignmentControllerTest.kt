package com.jerreader.android.reader

import com.jerreader.android.translation.MockStructuredAI
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.TapWordUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowWordAlignmentControllerTest {
    private val source = "猫が魚を食べた"
    private val translation = "猫吃了鱼"

    private fun controller(
        ai: MockStructuredAI,
        isAi: Boolean = true,
        limit: Long? = null,
        used: Long = 0L,
        unit: suspend (Int) -> TapWordUnit? = { if (it == 0) TapWordUnit(0, 1, false) else if (it == 1) TapWordUnit(1, 2, true) else null }
    ) = WindowWordAlignmentController(
        scope = CoroutineScope(Dispatchers.Unconfined),
        source = source, translation = translation, sourceLanguage = LanguageCode.JAPANESE,
        isAiTranslation = isAi,
        unitAt = { _, _, offset -> TapWordResult(unit(offset), degraded = false) },
        ai = ai, glossOf = { _, _ -> "猫" }, dailyLimit = { limit }, tokensToday = { used }
    )

    @Test fun aTapWashesAtOnceAndTheAnswerWashesTheTranslation() = runBlocking {
        val ai = MockStructuredAI { "猫" }
        val c = controller(ai)
        c.onTap(0)
        assertEquals(listOf(0 until 1), c.sourceHighlights)
        assertTrue(c.waiting)
        delay(600)
        assertEquals(1, ai.textRequests.size)
        assertTrue(ai.textRequests[0].user.contains("【猫】が"))
        assertEquals(32, ai.textRequests[0].maxOutputTokens) // R6-RM-2: the limit and temperature 0 reach the request
        assertEquals(0.0, ai.textRequests[0].temperature)
        assertEquals(listOf(0 until 1), c.translationHighlights)
        assertEquals(false, c.waiting)
        c.onTap(0) // the same word again lets go
        assertEquals(emptyList<IntRange>(), c.sourceHighlights)
    }

    @Test fun aFunctionWordSendsNothingAndShowsTheLineOnce() = runBlocking {
        val ai = MockStructuredAI { "猫" }
        val c = controller(ai)
        c.onTap(1); delay(400)
        assertEquals(0, ai.textRequests.size)
        assertEquals("这个词在译文里没有单独对应", c.noCorrespondenceLine)
    }

    @Test fun revisingIgnoresTaps() = runBlocking {
        val ai = MockStructuredAI { "猫" }
        val c = controller(ai); c.revising = true
        c.onTap(0); delay(400)
        assertEquals(emptyList<IntRange>(), c.sourceHighlights); assertEquals(0, ai.textRequests.size)
    }

    @Test fun atTheDailyLimitOrWithoutAnAiTranslationTheDictionaryAnswers() = runBlocking {
        val ai = MockStructuredAI { "猫" }
        val atLimit = controller(ai, limit = 100, used = 100)
        atLimit.onTap(0); delay(600)
        assertEquals(0, ai.textRequests.size)
        assertEquals(listOf(0 until 1), atLimit.translationHighlights)
        val nonAi = controller(ai, isAi = false)
        nonAi.onTap(0); delay(100)
        assertEquals(0, ai.textRequests.size)
        assertEquals(listOf(0 until 1), nonAi.translationHighlights)
    }

    @Test fun slowSegmentationCannotReplaceNewerTap() = runBlocking {
        val ai = MockStructuredAI { "猫" }
        val first = kotlinx.coroutines.CompletableDeferred<Unit>()
        val c = controller(ai) { offset ->
            if (offset == 0) first.await()
            TapWordUnit(offset, offset + 1, offset == 1)
        }
        c.onTap(0)
        c.onTap(1)
        first.complete(Unit)
        delay(400)
        assertEquals(listOf(1 until 2), c.sourceHighlights)
        c.onTap(1)
        assertTrue(c.sourceHighlights.isEmpty())
        assertTrue(ai.textRequests.isEmpty())
    }

    @Test fun explicitCompareDoesNotEscalateOfflineTranslation() = runBlocking {
        val ai = MockStructuredAI { "猫" }
        val c = controller(ai, isAi = false)
        c.onCompare(0, 1)
        delay(400)
        assertEquals(listOf(0 until 1), c.translationHighlights)
        assertTrue(ai.textRequests.isEmpty())
    }
}
