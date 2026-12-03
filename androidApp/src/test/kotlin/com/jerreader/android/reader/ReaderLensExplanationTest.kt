package com.jerreader.android.reader

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.AIReadingLensMode
import com.jerreader.shared.translation.ContextExplanationRequest
import com.jerreader.shared.translation.ContextExplanationResult
import com.jerreader.shared.translation.ContextExplanationService
import com.jerreader.shared.translation.ReadingLensOptions
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.translation.TranslationService
import com.jerreader.shared.ui.AIReadingLensSheetState
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AI 阅读透镜 sheet's requests, offline, as iOS
 * `requestContextExplanation(lensMode:)`: it opens on 读懂这段 with the
 * translation's context, keeps each lens's answer, asks again on 重新生成,
 * and fails as iOS does without a model, on an empty answer and on a timeout.
 */
class ReaderLensExplanationTest {
    private val passage = ReaderLensExplanation.Passage(
        text = "彼は駅へ向かった。",
        context = "雨が降っていた。彼は駅へ向かった。",
        sourceLanguage = LanguageCode.JAPANESE
    )

    @Test fun opensOnComprehensionAndKeepsEachLensAnswer() = runBlocking<Unit> {
        val service = LensService()
        val lens = controller(service)
        lens.open(passage)
        assertEquals(AIReadingLensMode.COMPREHENSION, (lens.state.value as AIReadingLensSheetState.Loading).mode)
        val first = awaitSuccess(lens, AIReadingLensMode.COMPREHENSION)
        assertEquals("读懂这段：彼は駅へ向かった。", first.explanation)
        assertEquals("依据：当前选区 + 有限前后文 · 小说伴读 · 分步引导 · 防剧透", first.basis)
        assertEquals(passage.context, service.requests.single().contextText)

        // Another lens, then back: the kept answer is shown, not asked again.
        lens.select(AIReadingLensMode.GRAMMAR)
        awaitSuccess(lens, AIReadingLensMode.GRAMMAR)
        lens.select(AIReadingLensMode.COMPREHENSION)
        awaitSuccess(lens, AIReadingLensMode.COMPREHENSION)
        assertEquals(2, service.requests.size)

        // 重新生成 asks again past the kept answer.
        lens.retry()
        awaitSuccess(lens, AIReadingLensMode.COMPREHENSION)
        assertEquals(3, service.requests.size)

        lens.dismiss()
        assertNull(lens.state.value)
    }

    @Test fun withoutAModelItFailsBeforeAsking() = runBlocking<Unit> {
        val service = LensService()
        val lens = controller(service, configured = false)
        lens.open(passage)
        val failure = lens.state.value as AIReadingLensSheetState.Failure
        assertNull(failure.mode)
        assertFalse(failure.canRetry)
        assertEquals(ReaderLensExplanation.CONFIGURATION_MISSING_MESSAGE, failure.message)
        assertTrue(service.requests.isEmpty())
    }

    @Test fun anEmptyAnswerOrAnUnavailableServiceCanBeAskedAgain() = runBlocking<Unit> {
        val empty = controller(LensService(answer = { " " }))
        empty.open(passage)
        val blank = awaitFailure(empty)
        assertEquals(ReaderLensExplanation.EMPTY_RESPONSE_MESSAGE, blank.message)
        assertTrue(blank.canRetry)

        val down = controller(LensService(failure = TranslationFailure.ServiceUnavailable))
        down.open(passage, AIReadingLensMode.REFERENCE)
        val unavailable = awaitFailure(down)
        assertEquals(AIReadingLensMode.REFERENCE, unavailable.mode)
        assertEquals(ReaderLensExplanation.UNAVAILABLE_MESSAGE, unavailable.message)
        assertTrue(unavailable.canRetry)
    }

    @Test fun aRequestThatDoesNotAnswerTimesOut() = runBlocking<Unit> {
        val lens = controller(LensService(hangs = true), timeoutMillis = 50)
        lens.open(passage)
        val failure = awaitFailure(lens)
        assertEquals(ReaderLensExplanation.TIMED_OUT_MESSAGE, failure.message)
        assertTrue(failure.canRetry)
        lens.dismiss()
    }

    private fun CoroutineScope.controller(
        service: LensService,
        configured: Boolean = true,
        timeoutMillis: Long = 5_000
    ) = ReaderLensExplanation(
        scope = this,
        service = { service },
        isConfigured = { configured },
        lensOptions = { mode -> ReadingLensOptions(mode) },
        dispatcher = Dispatchers.Default,
        timeoutMillis = timeoutMillis
    )

    private suspend fun awaitSuccess(
        lens: ReaderLensExplanation,
        mode: AIReadingLensMode
    ): AIReadingLensSheetState.Success = withTimeout(5_000) {
        var found: AIReadingLensSheetState.Success? = null
        while (found == null) {
            found = (lens.state.value as? AIReadingLensSheetState.Success)?.takeIf { it.mode == mode }
            if (found == null) delay(10)
        }
        checkNotNull(found)
    }

    private suspend fun awaitFailure(lens: ReaderLensExplanation): AIReadingLensSheetState.Failure = withTimeout(5_000) {
        var found: AIReadingLensSheetState.Failure? = null
        while (found == null) {
            found = lens.state.value as? AIReadingLensSheetState.Failure
            if (found == null) delay(10)
        }
        checkNotNull(found)
    }

    private class LensService(
        private val answer: (ContextExplanationRequest) -> String = { "${it.lens?.mode?.title}：${it.focusedText}" },
        private val failure: Exception? = null,
        private val hangs: Boolean = false
    ) : TranslationService, ContextExplanationService {
        val requests: MutableList<ContextExplanationRequest> = Collections.synchronizedList(mutableListOf())

        override val identifier: String = "fake"

        override suspend fun translate(request: TranslationRequest): TranslationResult =
            TranslationResult(request.text, LanguageCode.JAPANESE, request.targetLanguage, identifier)

        override suspend fun explain(request: ContextExplanationRequest): ContextExplanationResult {
            requests += request
            failure?.let { throw it }
            if (hangs) awaitCancellation()
            return ContextExplanationResult(answer(request), identifier)
        }
    }
}
