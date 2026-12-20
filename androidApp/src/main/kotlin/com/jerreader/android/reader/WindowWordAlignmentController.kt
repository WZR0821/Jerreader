package com.jerreader.android.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jerreader.android.translation.StructuredAIPort
import com.jerreader.shared.ai.AIDailyLimitPolicy
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.AlignmentAnswer
import com.jerreader.shared.lexical.AlignmentAnswerParser
import com.jerreader.shared.lexical.AlignmentPrompt
import com.jerreader.shared.lexical.AlignmentSession
import com.jerreader.shared.lexical.DictionaryFallback
import com.jerreader.shared.lexical.SentRequest
import com.jerreader.shared.lexical.TapKind
import com.jerreader.shared.lexical.TapPolicy
import com.jerreader.shared.lexical.TextRange
import com.jerreader.shared.translation.AIFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 点词对照 for one translate card (2.10.0 SPEC 233–270): a tap on a word of 原文 washes it at once; 250 ms later one
 * plain-text question goes to the model ([AlignmentPrompt]), and the answer's pieces are washed in the same colour in
 * the translation, with a small spinner while it waits. A function word sends nothing and shows the line "这个词在译文里
 * 没有单独对应" (once per card); a translation that is not the AI's, a failed request or the day's limit use the
 * dictionary instead ([DictionaryFallback]); a unit not found within [segmentTimeoutMs] is only washed. While the
 * source is being revised ([revising]) taps do nothing. One instance per card: make a new one when the texts change.
 *
 * [source] is the reading exactly as the card shows it (normalised), so offsets from its text view are valid here.
 * Everything the controller needs from the app comes in as functions, so a test supplies a mock model.
 */
class WindowWordAlignmentController(
    private val scope: CoroutineScope,
    val source: String,
    val translation: String,
    private val sourceLanguage: LanguageCode,
    private val isAiTranslation: Boolean,
    private val unitAt: suspend (text: String, language: LanguageCode, offset: Int) -> TapWordResult?,
    private val ai: StructuredAIPort,
    /** The dictionary's Chinese gloss of a word, for the fallback; null when it has none. */
    private val glossOf: suspend (word: String, language: String) -> String?,
    private val dailyLimit: () -> Long?,
    private val tokensToday: suspend () -> Long,
    private val now: () -> Long = System::currentTimeMillis,
    private val segmentTimeoutMs: Long = 1500L
) {
    var sourceHighlights: List<IntRange> by mutableStateOf(emptyList())
        private set
    var translationHighlights: List<IntRange> by mutableStateOf(emptyList())
        private set
    var waiting: Boolean by mutableStateOf(false)
        private set
    var noCorrespondenceLine: String? by mutableStateOf(null)
        private set

    /** 修订 is open on this card: a tap does nothing. */
    private var sequence = 0L
    var revising: Boolean = false
        set(value) {
            if (value && !field) {
                sequence++
                clear()
            }
            field = value
        }

    /** How many questions this card sent to the model (a test reads it). */
    var requestsSent: Int = 0
        private set

    private val session = AlignmentSession<AlignmentAnswer>()
    private var selected: TextRange? = null
    private var dueJob: Job? = null

    /** A single tap at [offset] of [source]. */
    fun onTap(offset: Int) {
        if (TapPolicy.decide(if (revising) TapKind.RevisionState else TapKind.Tap, true, false).ignoresTap) return
        val issued = ++sequence
        dueJob?.cancel()
        scope.launch {
            val found = withTimeoutOrNull(segmentTimeoutMs) { unitAt(source, sourceLanguage, offset) }
            if (issued != sequence || revising) return@launch
            val unit = found?.unit
            if (unit == null || unit.end > source.length) {
                clear(); return@launch
            }
            val range = TextRange(unit.start, unit.end)
            val kind = if (isAiTranslation) TapKind.Tap else TapKind.NonAiTranslation
            val decision = TapPolicy.decide(kind, true, unit.isFunction)
            if (found.degraded && decision.sendsRequest) {
                // The segmentation could not finish in time: wash only.
                toggleOnly(range, null); return@launch
            }
            when {
                decision.sendsRequest -> tapSending(range)
                decision.showsNoCorrespondenceLine -> toggleOnly(range, hint = true)
                decision.usesFallback -> toggleOnly(range, null, fallback = true)
                else -> toggleOnly(range, null)
            }
        }
    }

    /** 对照 in the long-press menu: the selected [start, end) of [source]. */
    fun onCompare(start: Int, end: Int) {
        if (revising || start < 0 || end <= start || end > source.length) return
        val issued = ++sequence
        dueJob?.cancel()
        scope.launch {
            if (issued != sequence || revising) return@launch
            val range = TextRange(start, end)
            if (isAiTranslation) tapSending(range) else toggleOnly(range, null, fallback = true)
        }
    }

    private fun tapSending(range: TextRange) {
        dueJob?.cancel()
        val outcome = session.tap(now(), range)
        outcome.sent?.let { expired -> session.requestFailed(expired.range) }
        when (val result = outcome.result) {
            AlignmentSession.TapResult.Cleared -> clear(keepSession = true)
            is AlignmentSession.TapResult.SelectedCached -> show(range, result.answer)
            is AlignmentSession.TapResult.SelectedWaiting -> {
                selected = range
                sourceHighlights = listOf(range.start until range.end)
                translationHighlights = emptyList()
                noCorrespondenceLine = null
                waiting = true
                dueJob = scope.launch {
                    delay(AlignmentSession.DEBOUNCE_MS)
                    session.due(now())?.let { request -> scope.launch { send(request) } }
                }
            }
            AlignmentSession.TapResult.SelectedInFlight -> {
                selected = range
                sourceHighlights = listOf(range.start until range.end)
                translationHighlights = emptyList()
                waiting = true
            }
        }
    }

    private suspend fun send(request: SentRequest) {
        val range = request.range
        val used = tokensToday()
        if (revising || selected != range || !isAiTranslation) {
            session.requestFailed(range)
            return
        }
        if (!AIDailyLimitPolicy.tapWordAlignmentAllowed(dailyLimit(), used)) {
            session.requestFailed(range)
            fallback(range); return
        }
        requestsSent++
        val reply = ai.runText(
            feature = AIFeature.TRANSLATE,
            system = AlignmentPrompt.SYSTEM,
            user = AlignmentPrompt.userMessage(translation, source, range),
            maxOutputTokens = AlignmentPrompt.MAX_OUTPUT_TOKENS,
            trigger = AITrigger.Automatic,
            temperature = AlignmentPrompt.TEMPERATURE
        )
        if (reply == null) {
            session.requestFailed(range)
            fallback(range); return
        }
        val answer = AlignmentAnswerParser.parse(reply, translation)
        session.response(range, answer)
        if (selected == range) show(range, answer)
    }

    private fun show(range: TextRange, answer: AlignmentAnswer) {
        selected = range
        waiting = false
        sourceHighlights = listOf(range.start until range.end)
        translationHighlights = answer.ranges.map { it.start until it.end }
        noCorrespondenceLine = if (!answer.correspondence && session.takeHint()) AlignmentPrompt.NO_CORRESPONDENCE_LINE else null
    }

    /** The dictionary's guess in place of the model's answer. */
    private suspend fun fallback(range: TextRange) {
        if (selected != range) return
        val word = source.substring(range.start, range.end)
        val language = if (sourceLanguage == LanguageCode.ENGLISH) "en" else "ja"
        val issued = sequence
        val gloss = glossOf(word, language)
        if (issued != sequence || selected != range || revising) return
        val result = gloss?.let { DictionaryFallback.match(it, language, translation, source, range.start, range.end) }
        waiting = false
        sourceHighlights = listOf(range.start until range.end)
        translationHighlights = result?.range?.let { listOf(it.start until it.end) }.orEmpty()
        noCorrespondenceLine =
            if (result?.range == null && session.takeHint()) AlignmentPrompt.NO_CORRESPONDENCE_LINE else null
    }

    /** A tap that sends nothing: wash (or un-wash) the word; [fallback] asks the dictionary, [hint] shows the line. */
    private suspend fun toggleOnly(range: TextRange, hint: Boolean?, fallback: Boolean = false) {
        dueJob?.cancel()
        session.tapEmpty(now())?.let { session.requestFailed(it.range) }
        if (selected == range) {
            clear(); return
        }
        selected = range
        waiting = false
        sourceHighlights = listOf(range.start until range.end)
        translationHighlights = emptyList()
        noCorrespondenceLine = if (hint == true && session.takeHint()) AlignmentPrompt.NO_CORRESPONDENCE_LINE else null
        if (fallback) fallback(range)
    }

    private fun clear(keepSession: Boolean = false) {
        dueJob?.cancel()
        if (!keepSession) session.tapEmpty(now())
        selected = null
        waiting = false
        sourceHighlights = emptyList()
        translationHighlights = emptyList()
        noCorrespondenceLine = null
    }
}
