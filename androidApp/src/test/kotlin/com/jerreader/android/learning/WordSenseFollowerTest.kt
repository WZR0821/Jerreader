package com.jerreader.android.learning

import com.jerreader.android.translation.StructuredAIPort
import com.jerreader.android.translation.StructuredAIRequest
import com.jerreader.android.translation.StructuredAIResponse
import com.jerreader.android.translation.StructuredModelChoice
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.LearningProactivity
import com.jerreader.shared.ai.SenseFollowRules
import com.jerreader.shared.translation.AIFeature
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 本句义 (2.10.0 R3 第一组补齐): one plain-text request with feature explain; none in 安静, past the cap, or with no AI. */
class WordSenseFollowerTest {
    private class RecordingAI(var answer: String? = "散步") : StructuredAIPort {
        data class Sent(val feature: AIFeature, val system: String, val user: String, val max: Int, val trigger: AITrigger, val model: StructuredModelChoice, val temperature: Double?)
        val sent = mutableListOf<Sent>()
        override suspend fun <T> run(request: StructuredAIRequest<T>): StructuredAIResponse<T> = error("a sense is plain text")
        override suspend fun runText(
            feature: AIFeature, system: String, user: String, maxOutputTokens: Int, trigger: AITrigger, model: StructuredModelChoice,
            temperature: Double?
        ): String? {
            sent += Sent(feature, system, user, maxOutputTokens, trigger, model, temperature)
            return answer
        }
    }

    private val sentence = "朝早く起きて、公園を散歩した。"

    private fun follower(
        ai: RecordingAI, proactivity: LearningProactivity = LearningProactivity.Normal, cap: Long? = 200_000L,
        configured: Boolean = true, used: Long = 0L
    ) = WordSenseFollower(ai, { proactivity }, { cap }, { configured }, { used }, { 0L })

    @Test fun consentCannotReviveARequestFromBeforeRevocation() = runBlocking {
        val ai = RecordingAI()
        var revision: Long? = null
        val follower = WordSenseFollower(ai, { LearningProactivity.Normal }, { 1000L }, { true }, { 0L }, { revision })
        assertNull(follower.follow("散歩", sentence))
        revision = 1L
        val expected = requireNotNull(follower.permission())
        revision = null
        assertNull(follower.follow("散歩", sentence, expected))
        revision = 3L
        assertNull(follower.follow("散歩", sentence, expected))
        assertEquals(0, ai.sent.size)
        assertEquals("散步", follower.follow("散歩", sentence))
        assertEquals(1, ai.sent.size)
        val revokeDuringUsageCheck = WordSenseFollower(ai, { LearningProactivity.Normal }, { 1000L }, { true },
            { revision = null; 0L }, { revision })
        assertNull(revokeDuringUsageCheck.follow("散歩", sentence))
        assertEquals(1, ai.sent.size)
    }

    @Test fun oneRequestWithFeatureExplainAnAutomaticTriggerAndTheLearningModel() = runBlocking {
        val ai = RecordingAI("「散步」\n（多余的一行）")
        assertEquals("散步", follower(ai).follow("散歩", sentence))
        assertEquals(1, ai.sent.size)
        val sent = ai.sent.single()
        assertEquals(AIFeature.EXPLAIN, sent.feature)
        assertEquals(AITrigger.Automatic, sent.trigger)
        assertEquals(StructuredModelChoice.Learning, sent.model)
        assertEquals(SenseFollowRules.SYSTEM, sent.system)
        assertEquals(SenseFollowRules.user("散歩", sentence), sent.user)
        assertEquals(60, sent.max)
        assertEquals(0.2, sent.temperature)
    }

    @Test fun quietSendsNothing() = runBlocking {
        val ai = RecordingAI()
        assertNull(follower(ai, proactivity = LearningProactivity.Quiet).follow("散歩", sentence))
        assertEquals(0, ai.sent.size)
    }

    @Test fun theDailyCapSendsNothingAndNoCapSendsAlways() = runBlocking {
        val ai = RecordingAI()
        assertNull(follower(ai, cap = 100_000L, used = 100_000L).follow("散歩", sentence))
        assertEquals(0, ai.sent.size)
        assertEquals("散步", follower(ai, cap = null, used = 9_999_999L).follow("散歩", sentence))
        assertEquals(1, ai.sent.size)
    }

    @Test fun noAiSendsNothing() = runBlocking {
        val ai = RecordingAI()
        assertNull(follower(ai, configured = false).follow("散歩", sentence))
        assertEquals(0, ai.sent.size)
    }

    @Test fun aFailedOrEmptyAnswerShowsNothing() = runBlocking {
        val ai = RecordingAI(null)
        assertNull(follower(ai).follow("散歩", sentence))
        ai.answer = "  「」 "
        assertNull(follower(ai).follow("散歩", sentence))
        assertEquals(2, ai.sent.size)
    }
}
