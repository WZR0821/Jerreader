package com.jerreader.android.usage

import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.AIUsage
import com.jerreader.shared.translation.AIUsageRules
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/*
 * AI 用量计数 (2.9.0). The caller says what an AI request is for with
 * [AIUsageFeature] in its coroutine context; the code that sends the request
 * reads it, sends, and hands one [AIUsageRecord] to the [AIUsageSink]. A
 * request nobody labelled counts as 其他. Writing is the sink's business, in
 * the background: a failure there never reaches the translation.
 */

/** The coroutine context element that says which feature the requests below it belong to. */
class AIUsageFeature(val feature: AIFeature) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AIUsageFeature>
}

/**
 * Runs [block] with [feature] declared, unless an outer caller already
 * declared one: the outer caller knows better (a page translation asks for
 * one block at a time, and those blocks still belong to 整页翻译).
 */
suspend fun <T> declaringAIFeature(feature: AIFeature, block: suspend () -> T): T =
    if (currentCoroutineContext()[AIUsageFeature] != null) block() else withContext(AIUsageFeature(feature)) { block() }

/** Who a request goes to: the provider entry's id, the name shown for it, and the model. */
data class AIUsageTarget(val providerId: String, val providerName: String, val model: String)

/** One HTTP request that was sent, with what it cost; both sides are filled in. */
data class AIUsageRecord(
    val timeMillis: Long,
    val target: AIUsageTarget,
    val feature: AIFeature,
    val usage: AIUsage,
    val estimated: Boolean,
    val success: Boolean,
    val cancelled: Boolean = false,
    val transportSucceeded: Boolean = success,
    val contentReceived: Boolean = success
)

fun interface AIUsageSink {
    /** Takes the record and returns at once; it is written in the background. */
    fun record(record: AIUsageRecord)
}

/** What one request left behind while it ran, for the record written when it ends. */
class AIUsageAttempt {
    var transportSucceeded = false
    internal var sent = true

    /** Plan authentication can fail before a model request is sent. */
    fun awaitingCredentials() { sent = false }
    fun sending() { sent = true }

    /** What the provider said the answer cost; null while it has said nothing. */
    var usage: AIUsage? = null

    /** The text received so far (also of a stream that broke), for estimating the output. */
    var received: () -> String = { "" }

    /**
     * Set once a 2xx answer ended the way its format ends one: a whole answer,
     * and also one cut at a length limit (`finish_reason` length, Responses
     * `response.incomplete`, Anthropic `max_tokens`), whose text was received
     * and used. A stream that broke, timed out or was cancelled never sets it.
     */
    var succeeded: Boolean = false

    /** Writes the record of an earlier request of this attempt that the service refused; set by the meter. */
    internal var onEarlierRefusal: () -> Unit = {}

    /**
     * The service answered with a non-2xx status: no tokens, nothing
     * estimated (a rejected request is not billed; fixture `recording`).
     */
    fun refused() {
        usage = AIUsage(inputTokens = 0, outputTokens = 0)
    }

    /**
     * A request that was refused and then sent again within this attempt (the
     * ChatGPT plan's resend after a token refresh) is a record of its own:
     * one failure, no tokens, nothing estimated.
     */
    fun recordRefusedRequest() = onEarlierRefusal()
}

/**
 * Wraps each HTTP request. Success, failure and cancellation each leave one
 * record; a retry is a request of its own. A request answered from the local
 * cache never gets here.
 */
class AIUsageMeter(
    private val sink: () -> AIUsageSink? = { AIUsageRecording.sink },
    private val clock: () -> Long = System::currentTimeMillis
) {
    /**
     * Runs [block], one request to [target] whose input text (for the estimate)
     * is [inputText], and records it however [block] ends.
     */
    suspend fun <T> track(target: AIUsageTarget, inputText: String, block: suspend (AIUsageAttempt) -> T): T {
        val feature = currentCoroutineContext()[AIUsageFeature]?.feature ?: AIFeature.OTHER
        val attempt = AIUsageAttempt()
        currentCoroutineContext().ensureActive()
        var cancelled = false
        val started = clock()
        attempt.onEarlierRefusal = {
            try {
                sink()?.record(
                    AIUsageRecord(
                        started, target, feature, AIUsage(inputTokens = 0, outputTokens = 0),
                        estimated = false, success = false
                    )
                )
            } catch (_: Exception) {
                // Counting must never break a translation.
            }
        }
        try {
            return block(attempt)
        } catch (error: CancellationException) {
            cancelled = true
            throw error
        } finally {
            try {
                if (attempt.sent) sink()?.let { receiver ->
                    val text = runCatching { attempt.received() }.getOrDefault("")
                    val completion = AIUsageRules.complete(attempt.usage, inputText, text)
                    receiver.record(
                        AIUsageRecord(
                            started, target, feature, completion.usage, completion.estimated, attempt.succeeded && !cancelled,
                            cancelled, attempt.transportSucceeded || attempt.succeeded, text.isNotBlank()
                        )
                    )
                }
            } catch (_: Exception) {
                // Counting must never break a translation.
            }
        }
    }
}

/**
 * Where the app's own usage store is kept; set once by the application graph,
 * so the pages that show it and the code that fills it need no plumbing. Tests
 * that count requests put their own sink here.
 */
object AIUsageRecording {
    @Volatile
    var sink: AIUsageSink? = null

    /** The store the 用量 page reads; null where none is installed (a UI fixture). */
    @Volatile
    var repository: AIUsageRepository? = null

    /** DeepSeek's balance; null where none is installed. */
    @Volatile
    var balance: DeepSeekBalanceService? = null
}
