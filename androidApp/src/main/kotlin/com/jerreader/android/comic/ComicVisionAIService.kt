package com.jerreader.android.comic

import android.util.Base64
import com.jerreader.android.translation.AIAPIStyle
import com.jerreader.android.translation.AIRequestTuning
import com.jerreader.android.translation.DirectAIConfiguration
import com.jerreader.android.translation.usageTarget
import com.jerreader.android.translation.usageWire
import com.jerreader.android.usage.AIUsageMeter
import com.jerreader.android.usage.declaringAIFeature
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.AIUsageAccumulator
import com.jerreader.shared.domain.LanguageCode
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 让 AI 看图's answer, as iOS `ComicVisionAnswer`. */
data class ComicVisionAnswer(val source: String, val translation: String, val note: String?)

/** In iOS `ComicVisionError`'s words. */
sealed class ComicVisionException(message: String) : Exception(message) {
    data object NoModel : ComicVisionException("先在 设置 → 翻译与 AI 里接入一个 AI 模型，才能让 AI 看图。")
    data object UnsupportedProvider : ComicVisionException("ChatGPT 套餐和 AI 代理暂时不能看图。请换成填了 API Key 的模型再试。")
    data object InvalidConfiguration : ComicVisionException("AI 模型的地址、模型名或 API Key 不完整，请到设置里检查。")
    data object ImageRejected : ComicVisionException("这个模型没有接受图片，可能不支持看图。换一个能看图的模型再试。")
    data object NotFound : ComicVisionException("AI 接口地址或模型名称不存在（HTTP 404），请到设置里检查地址和模型名。")
    data object AuthenticationFailed : ComicVisionException("AI 服务拒绝了 API Key，请到设置里检查。")
    data object UnreadableAnswer : ComicVisionException("AI 的回答里没有读到文字，请重试。")
    data object Failed : ComicVisionException("AI 暂时没有回答，请稍后重试。")
}

/**
 * 让 AI 看图 (2.2.0), as iOS `ComicVisionAIService`: when the reader asks,
 * and only then, the picture of one block goes to the AI model they set up.
 * A whole page or volume is never sent.
 */
class ComicVisionAIService(
    private val configuration: DirectAIConfiguration,
    /** Counts the request (2.9.0); the app's own sink gets the record. */
    private val meter: AIUsageMeter = AIUsageMeter()
) {
    suspend fun read(
        imageJpeg: ByteArray,
        recognized: String?,
        context: String?,
        targetLanguage: LanguageCode
    ): ComicVisionAnswer = declaringAIFeature(AIFeature.VISION) { reading(imageJpeg, recognized, context, targetLanguage) }

    private suspend fun reading(
        imageJpeg: ByteArray,
        recognized: String?,
        context: String?,
        targetLanguage: LanguageCode
    ): ComicVisionAnswer = withContext(Dispatchers.IO) {
        if (configuration.kind.usesAccountSignIn) throw ComicVisionException.UnsupportedProvider
        if (!configuration.endpoint.startsWith("https://", ignoreCase = true) ||
            configuration.model.isBlank() || configuration.apiKey.isBlank()
        ) throw ComicVisionException.InvalidConfiguration
        val (system, question) = prompt(recognized, context, targetLanguage)
        val request = request(configuration, system, question, imageJpeg)
        val connection = try {
            (URL(request.first).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = TIMEOUT_MILLIS
                readTimeout = TIMEOUT_MILLIS
                doOutput = true
                request.second.forEach { (key, value) -> setRequestProperty(key, value) }
            }
        } catch (_: Exception) {
            throw ComicVisionException.Failed
        }
        try {
            // The picture is not text: the estimate counts the instructions and the question.
            meter.track(usageTarget(configuration), system + question) { counted ->
                connection.outputStream.use { it.write(request.third.toByteArray()) }
                val status = connection.responseCode
                // A refused request is a failure with no tokens, nothing estimated.
                if (status !in 200..299) counted.refused()
                when (status) {
                    in 200..299 -> Unit
                    401, 403 -> throw ComicVisionException.AuthenticationFailed
                    404 -> throw ComicVisionException.NotFound
                    400, 413, 415, 422 -> throw ComicVisionException.ImageRejected
                    else -> throw ComicVisionException.Failed
                }
                val body = connection.inputStream.use { it.readBytes() }.decodeToString()
                counted.transportSucceeded = true
                counted.usage = AIUsageAccumulator.ofBody(configuration.style.usageWire, body)
                val text = answerText(body, configuration.style) ?: throw ComicVisionException.UnreadableAnswer
                counted.received = { text }
                val answer = parse(text) ?: throw ComicVisionException.UnreadableAnswer
                counted.succeeded = true
                answer
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ComicVisionException) {
            throw error
        } catch (_: Exception) {
            throw ComicVisionException.Failed
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val TIMEOUT_MILLIS = 60_000

        fun canSendPictures(configuration: DirectAIConfiguration) = !configuration.kind.usesAccountSignIn

        /** iOS `LanguageCode.displayName`. */
        private fun languageName(language: LanguageCode) = when (language) {
            LanguageCode.CHINESE_SIMPLIFIED -> "简体中文"
            LanguageCode.ENGLISH -> "英语"
            LanguageCode.JAPANESE -> "日语"
        }

        fun prompt(recognized: String?, context: String?, targetLanguage: LanguageCode): Pair<String, String> {
            val system = "你是漫画翻译助手。图里是漫画的一块文字：对白气泡、旁白，或表示声音和动作的拟声词。" +
                "先照原样抄出图里的文字：日文竖排从右往左一列一列读，振假名（小字注音）不要抄。" +
                "再把它翻成${languageName(targetLanguage)}，口吻贴合漫画对白。" +
                "只输出一个 JSON 对象，不要输出别的文字：" +
                """{"source": "原文", "translation": "译文", "note": "拟声词、语气或双关的一句说明，没有就写空字符串"}"""
            val lines = mutableListOf("请看图里的文字。")
            if (!recognized.isNullOrEmpty()) lines += "本机识别的结果（可能有错，以图为准）：$recognized"
            if (!context.isNullOrEmpty()) lines += "前后的对白，只作参考，不要翻译：\n$context"
            return system to lines.joinToString("\n")
        }

        /** URL, headers and body of one whole (not streamed) request. */
        fun request(
            configuration: DirectAIConfiguration,
            system: String,
            question: String,
            imageJpeg: ByteArray
        ): Triple<String, Map<String, String>, String> {
            val image = Base64.encodeToString(imageJpeg, Base64.NO_WRAP)
            val dataUrl = "data:image/jpeg;base64,$image"
            val headers = mutableMapOf(
                "Content-Type" to "application/json; charset=utf-8",
                "Accept" to "application/json"
            )
            val body = when (configuration.style) {
                AIAPIStyle.RESPONSES -> {
                    headers["Authorization"] = "Bearer ${configuration.apiKey}"
                    JSONObject()
                        .put("model", configuration.wireModel)
                        .put("instructions", system)
                        .put("input", JSONArray().put(JSONObject()
                            .put("role", "user")
                            .put("content", JSONArray()
                                .put(JSONObject().put("type", "input_text").put("text", question))
                                .put(JSONObject().put("type", "input_image").put("image_url", dataUrl)))))
                }
                AIAPIStyle.CHAT_COMPLETIONS -> {
                    headers["Authorization"] = "Bearer ${configuration.apiKey}"
                    JSONObject()
                        .put("model", configuration.wireModel)
                        .put("messages", JSONArray()
                            .put(JSONObject().put("role", "system").put("content", system))
                            .put(JSONObject().put("role", "user").put("content", JSONArray()
                                .put(JSONObject().put("type", "text").put("text", question))
                                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", dataUrl))))))
                }
                AIAPIStyle.ANTHROPIC_MESSAGES -> {
                    headers["x-api-key"] = configuration.apiKey
                    headers["anthropic-version"] = "2023-06-01"
                    JSONObject()
                        .put("model", configuration.wireModel)
                        .put("max_tokens", AIRequestTuning.ANTHROPIC_OUTPUT_TOKENS)
                        .put("system", system)
                        .put("messages", JSONArray().put(JSONObject()
                            .put("role", "user")
                            .put("content", JSONArray()
                                .put(JSONObject().put("type", "image").put("source", JSONObject()
                                    .put("type", "base64").put("media_type", "image/jpeg").put("data", image)))
                                .put(JSONObject().put("type", "text").put("text", question)))))
                }
                AIAPIStyle.GEMINI_NATIVE -> {
                    headers["x-goog-api-key"] = configuration.apiKey
                    JSONObject()
                        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                        .put("contents", JSONArray().put(JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray()
                                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", image)))
                                .put(JSONObject().put("text", question)))))
                }
            }
            val url = if (configuration.style == AIAPIStyle.GEMINI_NATIVE) {
                val endpoint = configuration.endpoint
                val queryStart = endpoint.indexOf('?')
                val base = (if (queryStart >= 0) endpoint.substring(0, queryStart) else endpoint).trimEnd('/')
                val query = if (queryStart >= 0) endpoint.substring(queryStart) else ""
                "$base/models/${configuration.wireModel}:generateContent$query"
            } else {
                configuration.endpoint
            }
            return Triple(url, headers, body.toString())
        }

        /** The visible text of a whole answer; thinking is left out. */
        fun answerText(body: String, style: AIAPIStyle): String? {
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
            val parts = mutableListOf<String>()
            fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else List(length()) { optJSONObject(it) ?: JSONObject() }
            when (style) {
                AIAPIStyle.RESPONSES -> {
                    json.optString("output_text").takeIf { it.isNotEmpty() }?.let { return it }
                    json.optJSONArray("output").objects().forEach { item ->
                        val itemType = item.optString("type")
                        if (itemType.isNotEmpty() && itemType != "message") return@forEach
                        item.optJSONArray("content").objects().forEach { content ->
                            val contentType = content.optString("type")
                            if (contentType.isNotEmpty() && contentType != "output_text" && contentType != "text") {
                                return@forEach
                            }
                            content.optString("text").takeIf { it.isNotEmpty() }?.let(parts::add)
                        }
                    }
                }
                AIAPIStyle.CHAT_COMPLETIONS -> {
                    val message = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                    val content = message?.opt("content")
                    if (content is String) return content
                    (content as? JSONArray).objects().forEach { part ->
                        part.optString("text").takeIf { it.isNotEmpty() }?.let(parts::add)
                    }
                }
                AIAPIStyle.ANTHROPIC_MESSAGES -> json.optJSONArray("content").objects()
                    .filter { it.optString("type") == "text" }
                    .forEach { part -> part.optString("text").takeIf { it.isNotEmpty() }?.let(parts::add) }
                AIAPIStyle.GEMINI_NATIVE -> json.optJSONArray("candidates").objects().forEach { candidate ->
                    candidate.optJSONObject("content")?.optJSONArray("parts").objects()
                        .filter { !it.optBoolean("thought", false) }
                        .forEach { part -> part.optString("text").takeIf { it.isNotEmpty() }?.let(parts::add) }
                }
            }
            return parts.joinToString("").takeIf { it.isNotEmpty() }
        }

        /** The JSON the prompt asks for, fenced or not; plain words become the translation. */
        fun parse(answer: String): ComicVisionAnswer? {
            val trimmed = answer.trim()
            if (trimmed.isEmpty()) return null
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start in 0 until end) {
                runCatching { JSONObject(trimmed.substring(start, end + 1)) }.getOrNull()?.let { json ->
                    val translation = json.optString("translation").trim()
                    if (translation.isNotEmpty()) {
                        val note = json.optString("note").trim()
                        return ComicVisionAnswer(json.optString("source").trim(), translation, note.ifEmpty { null })
                    }
                }
            }
            return ComicVisionAnswer("", trimmed, null)
        }
    }
}
