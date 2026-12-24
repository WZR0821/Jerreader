package com.jerreader.shared.ai

/**
 * General structured-output call (SPEC 2.10.0 section 4 "地基"): send -> extract text -> extract strict JSON ->
 * structure check -> local check -> ONE format retry -> degrade. Pure logic; the HTTP call is the [StructuredTransport]
 * the host app implements (URL, headers, key, proxy, ChatGPT plan all live there), so one flow serves all four
 * API formats. Fixture: shared/parity/structured_call.json.
 */
enum class StructuredFormat(val id: String) {
    ChatCompletions("chatCompletions"),
    Responses("responses"),
    AnthropicMessages("anthropicMessages"),
    GeminiNative("geminiNative");

    companion object {
        fun fromId(id: String): StructuredFormat? = entries.firstOrNull { it.id == id }
    }
}

/** One request. [body] is the non-streaming JSON body subset; the transport adds URL, headers and the key. */
data class StructuredRequest(
    val format: StructuredFormat,
    val model: String,
    val system: String,
    val user: String,
    /** Ask the service for its JSON mode where the format has one (default off: the prompt asks for JSON). */
    val jsonMode: Boolean = false,
    /**
     * The output limit. Null = none sent, except Anthropic, which requires max_tokens and gets 4096. Chat
     * completions send max_tokens when set (same as iOS, R6-RM-2).
     */
    val maxOutputTokens: Int? = null,
    /** Chat completions send temperature when set (iOS: 点词对照 0, 讲一下 and 本句义 0.2; the structured tasks send none). */
    val temperature: Double? = null,
) {
    fun body(): JsonValue.Obj = when (format) {
        StructuredFormat.ChatCompletions -> {
            val f = linkedMapOf(
                "model" to JsonValue.Str(model),
                "stream" to JsonValue.Bool(false),
                "messages" to JsonValue.arr(
                    JsonValue.obj("role" to JsonValue.Str("system"), "content" to JsonValue.Str(system)),
                    JsonValue.obj("role" to JsonValue.Str("user"), "content" to JsonValue.Str(user)),
                ),
            )
            maxOutputTokens?.let { f["max_tokens"] = JsonValue.int(it.toLong()) }
            temperature?.let { f["temperature"] = JsonValue.Num(it.toString()) }
            if (jsonMode) f["response_format"] = JsonValue.obj("type" to JsonValue.Str("json_object"))
            JsonValue.Obj(f)
        }
        StructuredFormat.Responses -> {
            val f = linkedMapOf(
                "model" to JsonValue.Str(model),
                "stream" to JsonValue.Bool(false),
                "instructions" to JsonValue.Str(system),
                "input" to JsonValue.Str(user),
            )
            if (jsonMode) f["text"] = JsonValue.obj("format" to JsonValue.obj("type" to JsonValue.Str("json_object")))
            JsonValue.Obj(f)
        }
        StructuredFormat.AnthropicMessages -> JsonValue.Obj(
            linkedMapOf(
                "model" to JsonValue.Str(model),
                "stream" to JsonValue.Bool(false),
                "max_tokens" to JsonValue.int((maxOutputTokens ?: 4096).toLong()),
                "system" to JsonValue.Str(system),
                "messages" to JsonValue.arr(
                    JsonValue.obj("role" to JsonValue.Str("user"), "content" to JsonValue.Str(user)),
                ),
            ),
        )
        // The model name goes into the address, not the body; no "stream" field (generateContent is non-streaming).
        StructuredFormat.GeminiNative -> {
            val f = linkedMapOf(
                "systemInstruction" to JsonValue.obj("parts" to JsonValue.arr(JsonValue.obj("text" to JsonValue.Str(system)))),
                "contents" to JsonValue.arr(
                    JsonValue.obj("role" to JsonValue.Str("user"), "parts" to JsonValue.arr(JsonValue.obj("text" to JsonValue.Str(user)))),
                ),
            )
            if (jsonMode) f["generationConfig"] = JsonValue.obj("responseMimeType" to JsonValue.Str("application/json"))
            JsonValue.Obj(f)
        }
    }
}

sealed class StructuredTransportResult {
    /** An HTTP answer; [body] is the raw response text. Any non-2xx status counts as a failed request. */
    data class Response(val status: Int, val body: String) : StructuredTransportResult()

    /** Network error, timeout, cancelled by the user... (no retry). */
    data class Failure(val message: String = "") : StructuredTransportResult()
}

fun interface StructuredTransport {
    /** Must not throw for network problems (return [StructuredTransportResult.Failure]); coroutine cancellation may propagate. */
    suspend fun send(request: StructuredRequest): StructuredTransportResult
}

enum class RetryReason(val code: String, val text: String) {
    NotJson("notJSON", "不是有效的 JSON"),
    BadStructure("badStructure", "缺少必须的字段或字段类型不对"),
    NoValidItems("noValidItems", "内容在原文里找不到"),
}

enum class DegradedReason(val code: String) {
    RequestFailed("requestFailed"),
    NotJson("notJSON"),
    BadStructure("badStructure"),
    NoValidItems("noValidItems"),
}

enum class DropReason(val code: String) {
    SentenceOutOfRange("sentenceOutOfRange"),
    SurfaceNotInSentence("surfaceNotInSentence"),

    /** 2.10.0 R3 batch 2: an item whose parts fail the feature's local check (options, answer, order); not in the shared fixture. */
    InvalidItem("invalidItem"),
}

/** [index] = position in the model's array. */
data class DroppedItem(val index: Int, val reason: DropReason)

sealed class ValidationResult<out T> {
    /** Structure ok. Items that failed the local check are in [dropped]; an empty array from the model is valid. */
    data class Valid<T>(val items: List<T>, val dropped: List<DroppedItem>) : ValidationResult<T>()
    data class Invalid(val reason: RetryReason) : ValidationResult<Nothing>()
}

/** What a feature supplies: structure check plus local per-item check on the parsed top-level object. */
fun interface StructuredValidator<T> {
    fun validate(root: JsonValue.Obj): ValidationResult<T>

    /**
     * Optional: names the field the model most often gets wrong. Added to the retry message after a BadStructure
     * failure only (R6-RM-1); null = the generic reason alone.
     */
    val badStructureHint: String? get() = null
    fun recover(text: String): JsonValue.Obj? = null
}

enum class StructuredOutcome { Parsed, Degraded }

data class StructuredResult<T>(
    val outcome: StructuredOutcome,
    /** Requests actually sent (1 or 2); each leaves one usage record under the caller's feature id. */
    val requestCount: Int,
    val items: List<T>?,
    val dropped: List<DroppedItem>,
    val retryReason: RetryReason?,
    val degradedReason: DegradedReason?,
    /** The user message of the retry request, null if there was none. */
    val retryUserMessage: String?,
)

object StructuredCall {
    const val RETRY_SUFFIX_TEMPLATE: String = "\n\n上一次的回答不符合要求：{reason}。请只输出符合要求的 JSON，不要加说明。"

    fun retryUserMessage(user: String, reason: RetryReason, hint: String? = null): String {
        val text = if (reason == RetryReason.BadStructure && !hint.isNullOrEmpty()) "${reason.text}（$hint）" else reason.text
        return user + RETRY_SUFFIX_TEMPLATE.replace("{reason}", text)
    }

    /**
     * Runs the flow. [request] is the first request; the retry reuses its system message and format and adds the
     * suffix to the user message (no earlier answer is sent back).
     */
    suspend fun <T> run(
        transport: StructuredTransport,
        request: StructuredRequest,
        validator: StructuredValidator<T>,
        allowFormatRetry: Boolean = true,
    ): StructuredResult<T> {
        var current = request
        var firstReason: RetryReason? = null
        var retryMessage: String? = null
        var count = 0
        for (attempt in 0..1) {
            count++
            val answer = transport.send(current)
            if (answer !is StructuredTransportResult.Response || answer.status !in 200..299) {
                return degraded(count, firstReason, DegradedReason.RequestFailed, retryMessage)
            }
            val outcome = check(request.format, answer.body, validator)
            if (outcome is ValidationResult.Valid) {
                return StructuredResult(StructuredOutcome.Parsed, count, outcome.items, outcome.dropped, firstReason, null, retryMessage)
            }
            val reason = (outcome as ValidationResult.Invalid).reason
            if (!allowFormatRetry || attempt == 1) return degraded(count, firstReason, reason.toDegraded(), retryMessage)
            firstReason = reason
            retryMessage = retryUserMessage(request.user, reason, validator.badStructureHint)
            current = request.copy(user = retryMessage)
        }
        error("unreachable")
    }

    /** Steps 2-5 for one answer body: text, JSON, structure, local check. */
    fun <T> check(format: StructuredFormat, responseBody: String, validator: StructuredValidator<T>): ValidationResult<T> {
        val text = StructuredText.extract(format, StrictJson.parse(responseBody))
        val root = JsonExtractor.extractObject(text) ?: validator.recover(text) ?: return ValidationResult.Invalid(RetryReason.NotJson)
        return validator.validate(root)
    }

    private fun RetryReason.toDegraded(): DegradedReason = when (this) {
        RetryReason.NotJson -> DegradedReason.NotJson
        RetryReason.BadStructure -> DegradedReason.BadStructure
        RetryReason.NoValidItems -> DegradedReason.NoValidItems
    }

    private fun <T> degraded(count: Int, first: RetryReason?, why: DegradedReason, retryMessage: String?) =
        StructuredResult<T>(StructuredOutcome.Degraded, count, null, emptyList(), first, why, retryMessage)
}

/** Step 2: the answer text of each API format. An unreadable body gives "" (then notJSON). */
object StructuredText {
    fun extract(format: StructuredFormat, body: JsonValue?): String {
        val b = body as? JsonValue.Obj ?: return ""
        return when (format) {
            StructuredFormat.ChatCompletions ->
                (b.array("choices")?.firstOrNull() as? JsonValue.Obj)?.obj("message")?.string("content") ?: ""
            StructuredFormat.Responses -> {
                val shortcut = b.string("output_text")
                if (shortcut != null && shortcut.isNotBlank()) shortcut
                else buildString {
                    for (item in b.array("output").orEmpty()) {
                        for (part in (item as? JsonValue.Obj)?.array("content").orEmpty()) {
                            (part as? JsonValue.Obj)?.string("text")?.let { append(it) }
                        }
                    }
                }
            }
            StructuredFormat.AnthropicMessages -> buildString {
                for (part in b.array("content").orEmpty()) {
                    val o = part as? JsonValue.Obj ?: continue
                    val type = if (o["type"] == null) "text" else o.string("type")
                    if (type == "text") o.string("text")?.let { append(it) }
                }
            }
            StructuredFormat.GeminiNative -> buildString {
                for (cand in b.array("candidates").orEmpty()) {
                    val parts = (cand as? JsonValue.Obj)?.obj("content")?.array("parts").orEmpty()
                    for (part in parts) {
                        val o = part as? JsonValue.Obj ?: continue
                        if (isTruthy(o["thought"])) continue
                        o.string("text")?.let { append(it) }
                    }
                }
            }
        }
    }

    private fun isTruthy(v: JsonValue?): Boolean = when (v) {
        null, JsonValue.Null -> false
        is JsonValue.Bool -> v.value
        is JsonValue.Str -> v.value.isNotEmpty()
        is JsonValue.Num -> v.raw.toDoubleOrNull() != 0.0
        is JsonValue.Arr -> v.items.isNotEmpty()
        is JsonValue.Obj -> v.fields.isNotEmpty()
    }
}

/** Step 3: find the JSON object in the answer text and parse it strictly. */
object JsonExtractor {
    private const val BOM = '﻿'

    /** The candidate substring from the first { to the last } (after fence handling), only if it parses as an object. */
    fun extract(text: String): String? {
        var s = text.trim { it == ' ' || it == '\t' || it == '\r' || it == '\n' || it == BOM }
        val fence = s.indexOf("```")
        if (fence >= 0) {
            val after = s.substring(fence + 3)
            val end = after.indexOf("```")
            s = if (end >= 0) after.substring(0, end) else after
            val nl = s.indexOf('\n')
            if (nl >= 0) {
                val first = s.substring(0, nl).trim()
                if (first.isEmpty() || first.all { it.isLetterOrDigit() }) s = s.substring(nl + 1)
            }
        }
        val i = s.indexOf('{')
        val j = s.lastIndexOf('}')
        if (i < 0 || j < i) return null
        val cand = s.substring(i, j + 1)
        return if (StrictJson.parse(cand) is JsonValue.Obj) cand else null
    }

    fun extractObject(text: String): JsonValue.Obj? = extract(text)?.let { StrictJson.parse(it) as? JsonValue.Obj }
}

// ---------------------------------------------------------------------------------------------------------------
// Reference validator used by the fixture; real features add their own on the same plumbing.

data class TermItem(val sentence: Int, val surface: String, val reading: String?)

/** `{"terms":[{"sentence":int,"surface":str,"reading":str?}]}` against [sentences]. */
class TermsValidator(private val sentences: List<String>) : StructuredValidator<TermItem> {
    override fun validate(root: JsonValue.Obj): ValidationResult<TermItem> {
        val terms = root.array("terms") ?: return ValidationResult.Invalid(RetryReason.BadStructure)
        class Raw(val sentence: Long?, val surface: String, val reading: String?)
        val raws = ArrayList<Raw>(terms.size)
        for (t in terms) {
            val o = t as? JsonValue.Obj ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            val s = o["sentence"] as? JsonValue.Num ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            if (!s.isInteger) return ValidationResult.Invalid(RetryReason.BadStructure)
            val surface = o.string("surface")
            if (surface == null || surface.isBlank()) return ValidationResult.Invalid(RetryReason.BadStructure)
            val readingV = o["reading"]
            val reading = when (readingV) {
                null, JsonValue.Null -> null
                is JsonValue.Str -> readingV.value
                else -> return ValidationResult.Invalid(RetryReason.BadStructure)
            }
            raws.add(Raw(s.toLongSaturated(), surface, reading)) // saturated: a huge integer is simply out of range
        }
        val kept = ArrayList<TermItem>()
        val dropped = ArrayList<DroppedItem>()
        raws.forEachIndexed { i, r ->
            val n = r.sentence
            when {
                n == null || n < 0 || n >= sentences.size -> dropped.add(DroppedItem(i, DropReason.SentenceOutOfRange))
                !sentences[n.toInt()].contains(r.surface) -> dropped.add(DroppedItem(i, DropReason.SurfaceNotInSentence))
                else -> kept.add(TermItem(n.toInt(), r.surface, r.reading))
            }
        }
        if (raws.isNotEmpty() && kept.isEmpty()) return ValidationResult.Invalid(RetryReason.NoValidItems)
        return ValidationResult.Valid(kept, dropped)
    }
}
