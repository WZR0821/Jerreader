package com.jerreader.shared.lexical

/**
 * 原文点词、译文同步高亮 (SPEC 2.10.0 section 4): the pure logic of "tap a word in the 原文 area, highlight the
 * matching piece of the translation". Standard library only. All offsets are UTF-16 code units (Kotlin String index),
 * start inclusive, end exclusive. Fixture: shared/parity/window_word_alignment.json.
 */
data class TextRange(val start: Int, val end: Int) {
    init { require(start in 0..end) { "bad range $start..$end" } }
    val length: Int get() = end - start
}

object AlignmentPrompt {
    /** System sentence, byte for byte (SPEC 4 省用量). Nothing else is sent as system text. */
    const val SYSTEM: String =
        "从译文中找出与原文【】内词语对应的部分，原样摘出；多段用|分隔；没有对应输出：无。原文是活用形或带助动词时，返回译文里对应的短语。只输出结果。"

    /** Request parameters (not part of the strings): plain text, no JSON mode, temperature 0, reasoning off. */
    const val MAX_OUTPUT_TOKENS: Int = 32
    const val TEMPERATURE: Double = 0.0

    /** The line shown under the 原文 area when there is no single counterpart. */
    const val NO_CORRESPONDENCE_LINE: String = "这个词在译文里没有单独对应"

    /**
     * User message: "译文：" + translation + "\n原文：" + source with 【 at [start] and 】 at [end].
     * Text already containing 【 or 】 is sent unchanged (no escaping).
     */
    fun userMessage(translation: String, source: String, start: Int, end: Int): String {
        require(start in 0..end && end <= source.length) { "range $start..$end outside the source" }
        return "译文：" + translation + "\n原文：" +
            source.substring(0, start) + "【" + source.substring(start, end) + "】" + source.substring(end)
    }

    fun userMessage(translation: String, source: String, range: TextRange): String =
        userMessage(translation, source, range.start, range.end)
}

/** Result of reading the model's reply. [ranges] are in the translation, sorted, merged, never empty when [correspondence]. */
data class AlignmentAnswer(val correspondence: Boolean, val ranges: List<TextRange>) {
    companion object { val NONE = AlignmentAnswer(false, emptyList()) }
}

object AlignmentAnswerParser {
    /**
     * - trimmed reply "无" or "无。" -> no correspondence (even if the translation contains 无);
     * - otherwise split on ASCII `|` only, trim, drop empty pieces; none left -> no correspondence;
     * - each piece is placed at its first occurrence at or after the end of the previous placed piece, else at its first
     *   occurrence anywhere; a piece found nowhere is DROPPED (decided 12-10: the found pieces still count);
     *   no piece found at all -> no correspondence;
     * - placed ranges are sorted by start and ranges that overlap or touch are merged.
     * No second request is ever made.
     */
    fun parse(reply: String, translation: String): AlignmentAnswer {
        val t = reply.trim()
        if (t == "无" || t == "无。") return AlignmentAnswer.NONE
        val pieces = t.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (pieces.isEmpty()) return AlignmentAnswer.NONE
        val placed = ArrayList<TextRange>()
        var cursor = 0
        for (p in pieces) {
            var i = translation.indexOf(p, cursor)
            if (i < 0) i = translation.indexOf(p, 0)
            if (i < 0) continue
            placed.add(TextRange(i, i + p.length))
            cursor = i + p.length
        }
        if (placed.isEmpty()) return AlignmentAnswer.NONE
        placed.sortWith(compareBy({ it.start }, { it.end }))
        val merged = ArrayList<TextRange>()
        for (r in placed) {
            val last = merged.lastOrNull()
            if (last != null && r.start <= last.end) merged[merged.size - 1] = TextRange(last.start, maxOf(last.end, r.end))
            else merged.add(r)
        }
        return AlignmentAnswer(true, merged)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Which taps send nothing

enum class TapKind {
    /** A tap on the 原文 text. */
    Tap,
    /** The 原文 area is in 修订 (revision) state: taps do nothing. */
    RevisionState,
    /** The translation is not an AI translation (system or on-device, offline, request failed): dictionary fallback only. */
    NonAiTranslation,
    /** The user long-pressed a selection and chose “对照”: the function-word rule does not apply. */
    Selection,
}

data class TapDecision(
    val ignoresTap: Boolean,
    val sendsRequest: Boolean,
    /** Show 这个词在译文里没有单独对应 right away (function word). For fallback the line depends on the match result. */
    val showsNoCorrespondenceLine: Boolean,
    val highlightsSource: Boolean,
    val usesFallback: Boolean,
)

object TapPolicy {
    /**
     * @param unitFound false when the tap hit no unit (white space) — then [unitIsFunctionWord] is ignored.
     * @param unitIsFunctionWord the recognised unit is a function word (single particle, punctuation, article ...).
     */
    fun decide(kind: TapKind, unitFound: Boolean, unitIsFunctionWord: Boolean): TapDecision {
        val nothing = TapDecision(ignoresTap = false, sendsRequest = false, showsNoCorrespondenceLine = false, highlightsSource = false, usesFallback = false)
        if (kind == TapKind.RevisionState) return nothing.copy(ignoresTap = true)
        if (!unitFound) return nothing
        if (kind == TapKind.Selection) return nothing.copy(sendsRequest = true, highlightsSource = true)
        if (unitIsFunctionWord) return nothing.copy(showsNoCorrespondenceLine = true, highlightsSource = true)
        if (kind == TapKind.NonAiTranslation) return nothing.copy(highlightsSource = true, usesFallback = true)
        return nothing.copy(sendsRequest = true, highlightsSource = true)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Dictionary fallback (no AI)

/** The built-in dictionary, as seen by the fallback: the Chinese gloss text of the first entry of a word's dictionary form. */
fun interface GlossSource {
    /** ja: ja-zh `zh` field; en: ecdict translation lines; null when the word has no entry. */
    fun entryZh(word: String, language: String): String?
}

data class FallbackResult(val candidates: List<String>, val matched: String?, val range: TextRange?) {
    val showsNoCorrespondenceLine: Boolean get() = matched == null
}

object DictionaryFallback {
    private val BRACKETS = Regex("[（(][^）)]*[）)]")
    private val SEPARATORS = charArrayOf('；', ';', '，', ',', '、', '/')
    private val SUB_SEPARATORS = charArrayOf('…', '～', '〜', '~')

    /**
     * Gloss candidates: delete text in （） or (); for English also delete leading part-of-speech tags (n. v. adj. ...);
     * split on ； ; ， , 、 / and newlines, then on … ～ 〜 ~; trim; drop empty and duplicates; discard candidates
     * shorter than 2 UTF-16 units unless every candidate is that short.
     */
    fun candidates(entryZh: String, language: String): List<String> {
        val s = BRACKETS.replace(entryZh, "")
        val out = LinkedHashSet<String>()
        for (rawLine in s.split('\n')) {
            val line = if (language == "en") stripPartOfSpeech(rawLine) else rawLine
            for (part in line.split(*SEPARATORS)) {
                for (frag in part.split(*SUB_SEPARATORS)) {
                    val g = frag.trim()
                    if (g.isNotEmpty()) out.add(g)
                }
            }
        }
        val all = out.toList()
        val long = all.filter { it.length >= 2 }
        return if (long.isNotEmpty()) long else all
    }

    /** Leading white space and any number of `[a-z]{1,6}.` tags (case-insensitive) each followed by white space. */
    private fun stripPartOfSpeech(line: String): String {
        var i = 0
        while (i < line.length && line[i].isWhitespace()) i++
        var pos = i
        var consumed = false
        while (true) {
            var j = pos
            while (j < line.length && (line[j] in 'A'..'Z' || line[j] in 'a'..'z')) j++
            val n = j - pos
            if (n in 1..6 && j < line.length && line[j] == '.') {
                j++
                while (j < line.length && line[j].isWhitespace()) j++
                pos = j
                consumed = true
            } else break
        }
        return if (consumed) line.substring(pos) else line.substring(i)
    }

    /**
     * Search the candidates longest first (equal length keep dictionary order) as exact substrings of [translation]; the
     * first candidate with any occurrence wins. With several occurrences take the one whose centre, as a fraction of the
     * translation length, is nearest to the centre of the tapped range as a fraction of the source length; a tie takes
     * the earlier one. No candidate occurs -> only the source word is highlighted and the hint line is shown.
     */
    fun match(entryZh: String, language: String, translation: String, source: String, start: Int, end: Int): FallbackResult {
        val cands = candidates(entryZh, language)
        val order = cands.indices.sortedWith(compareBy({ -cands[it].length }, { it }))
        val sourceLen = maxOf(source.length, 1).toLong()
        val translationLen = maxOf(translation.length, 1).toLong()
        for (i in order) {
            val g = cands[i]
            val n = g.length
            val occurrences = ArrayList<Int>()
            var k = 0
            while (true) {
                val j = translation.indexOf(g, k)
                if (j < 0) break
                occurrences.add(j)
                k = j + 1
            }
            if (occurrences.isNotEmpty()) {
                // exact integers: |(2j+n)/2/T - (start+end)/2/S| * 2*S*T = |(2j+n)*S - (start+end)*T|
                val best = occurrences.minWithOrNull(
                    compareBy<Int>({ kotlin.math.abs((2L * it + n) * sourceLen - (start.toLong() + end) * translationLen) }, { it }),
                )!!
                return FallbackResult(cands, g, TextRange(best, best + n))
            }
        }
        return FallbackResult(cands, null, null)
    }

    /** Same, taking the entry from the built-in dictionary by the tapped unit's dictionary form. */
    fun match(
        dictionary: GlossSource, dictionaryForm: String, language: String,
        translation: String, source: String, start: Int, end: Int,
    ): FallbackResult {
        val zh = dictionary.entryZh(dictionaryForm, language) ?: return FallbackResult(emptyList(), null, null)
        return match(zh, language, translation, source, start, end)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// 250 ms rule and the per-card cache

/** A request that goes out: the tapped [range] and the time it was (or is to be) sent. */
data class SentRequest(val range: TextRange, val atMs: Long)

/**
 * The tap timeline of one translation card: selection, the 250 ms debounce, the cache of answers, requests in flight.
 * Pure state; the host supplies the clock (any monotonic milliseconds) and the timer:
 *
 *  - [tap]: tapping the current selection again clears it; any other range becomes the selection. A cached range
 *    shows its stored answer at once and sends nothing; otherwise one request is scheduled [debounceMs] later,
 *    replacing a pending one (only the last tap is sent). A range whose request is in flight is not requested twice.
 *  - [tapEmpty]: clears the selection and the pending request.
 *  - [due]: call when the timer fires; returns the request to send now, or null. [nextDueMs] says when to fire.
 *  - A pending request whose time is <= the time of a [tap] or [tapEmpty] counts as ALREADY SENT: the call returns it
 *    in `sent` before applying the tap (a tap exactly 250 ms later does not replace it). The host must send it.
 *  - [response]: a sent request is never cancelled; its answer goes into the cache under the tapped range, whatever the
 *    selection is now. The answer is shown only if that range is the current selection ([selection]).
 *  - [requestFailed]: the request ended without an answer (nothing is cached, the range may be sent again by a later
 *    tap; the host uses the dictionary fallback for this one).
 *
 * A pending request is dropped as soon as the selection changes or clears. The cache key is the tapped source range.
 * Type [A] is whatever the host stores (the parsed answer, or a failure marker).
 */
class AlignmentSession<A>(val debounceMs: Long = DEBOUNCE_MS) {
    private val cache = LinkedHashMap<TextRange, A>()
    private val inFlight = HashSet<TextRange>()
    private var pending: SentRequest? = null
    private var hintShown = false

    var selection: TextRange? = null
        private set

    /** Cached answers in the order they arrived. */
    val cachedRanges: List<TextRange> get() = cache.keys.toList()
    fun cached(range: TextRange): A? = cache[range]
    fun isCached(range: TextRange): Boolean = cache.containsKey(range)
    fun isInFlight(range: TextRange): Boolean = range in inFlight

    sealed class TapResult<out T> {
        /** The selection was cleared (tap on the same range again). */
        object Cleared : TapResult<Nothing>()
        /** Selected; the answer is in the cache and shown at once. */
        data class SelectedCached<T>(val answer: T) : TapResult<T>()
        /** Selected; a request goes out at [sendAtMs] unless something happens before. */
        data class SelectedWaiting(val sendAtMs: Long) : TapResult<Nothing>()
        /** Selected; the request for this range is already in flight, wait for its answer. */
        object SelectedInFlight : TapResult<Nothing>()
    }

    /** [sent]: an earlier pending request that was due at or before [tap]'s time; send it (null in most cases). */
    data class TapOutcome<T>(val result: TapResult<T>, val sent: SentRequest?)

    private fun flushIfDue(nowMs: Long): SentRequest? {
        val p = pending ?: return null
        if (nowMs < p.atMs) return null
        pending = null
        inFlight.add(p.range)
        return p
    }

    fun tap(nowMs: Long, range: TextRange): TapOutcome<A> {
        val sent = flushIfDue(nowMs)
        pending = null
        if (selection == range) {
            selection = null
            return TapOutcome(TapResult.Cleared, sent)
        }
        selection = range
        if (cache.containsKey(range)) {
            @Suppress("UNCHECKED_CAST")
            return TapOutcome(TapResult.SelectedCached(cache[range] as A), sent)
        }
        if (range in inFlight) return TapOutcome(TapResult.SelectedInFlight, sent)
        val at = nowMs + debounceMs
        pending = SentRequest(range, at)
        return TapOutcome(TapResult.SelectedWaiting(at), sent)
    }

    /** Clears selection and pending request; returns a request that was already due at [nowMs] (see class comment). */
    fun tapEmpty(nowMs: Long): SentRequest? {
        val sent = flushIfDue(nowMs)
        pending = null
        selection = null
        return sent
    }

    /** When the timer should fire next, or null. */
    fun nextDueMs(): Long? = pending?.atMs

    /** The request to send now ([nowMs] >= its time), marked in flight; else null. */
    fun due(nowMs: Long): SentRequest? = flushIfDue(nowMs)

    fun response(range: TextRange, answer: A) {
        inFlight.remove(range)
        cache[range] = answer
    }

    fun requestFailed(range: TextRange) {
        inFlight.remove(range)
    }

    /** True the first time it is asked on this card: the small hint line under the 原文 area is shown once per card. */
    fun takeHint(): Boolean {
        if (hintShown) return false
        hintShown = true
        return true
    }

    companion object { const val DEBOUNCE_MS: Long = 250L }
}
