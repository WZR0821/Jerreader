package com.jerreader.android.reader

import com.jerreader.android.translation.AIStreamTimeoutException
import com.jerreader.android.translation.chatgptplan.ChatGPTPlanMessages
import com.jerreader.android.translation.streamAnswer
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.AIStreamingPolicy
import com.jerreader.shared.translation.StandaloneLanguageDetector
import com.jerreader.shared.translation.TranslationFailure
import com.jerreader.shared.translation.TranslationInputPolicy
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.translation.TranslationService
import com.jerreader.shared.translation.translateShowingPartials
import com.jerreader.shared.ui.TranslationCardState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The translation of a tap translation card, EPUB or PDF (2.1.0). The text
 * shows while the service writes it, as `Success(isStreaming = true)` states
 * of the same phase, so the card neither fades in again nor plays the success
 * haptic until the final state.
 */
internal object TranslationCardStreaming {
    const val QUIET_MESSAGE = "翻译等待时间过长，本次请求已停止。请检查网络后重试。"
    const val TOO_LONG_MESSAGE = "翻译超过 3 分钟仍未完成，请重试或更换翻译服务。"

    /** What a card says for [error]: iOS `ReaderTranslationDisplayError`, where it has the same case. */
    fun cardMessage(error: TranslationFailure): String? = when (error) {
        TranslationFailure.EmptyInput -> "请选择需要翻译的文字。"
        TranslationFailure.TextTooLong -> "所选段落过长，一次最多翻译 ${TranslationInputPolicy.MAXIMUM_TEXT_LENGTH} 个字符。" +
            "请切换到“点句”，或长按选择较短内容。"
        TranslationFailure.UnsupportedLanguage -> "当前文本语言暂不支持翻译。Jerreader 优先支持中文、英语和日语。"
        TranslationFailure.InvalidConfiguration -> "AI 翻译配置无效，请在阅读设置中检查服务商、API Key、模型和 HTTPS 地址。"
        TranslationFailure.ServiceUnavailable -> "AI 翻译服务暂时无法连接，请检查网络、模型或稍后重试。"
        else -> error.message
    }

    /**
     * Translates [request] and returns its final state. [publish] gets each
     * state only while [isCurrent] says the request is still the card's: a
     * closed card, or a card that moved on to another sentence, never gets a
     * late piece of this one. The translation may go 30 seconds without new
     * text (before the first, that is the whole wait it had before streaming)
     * and three minutes in all.
     */
    suspend fun translate(
        request: TranslationRequest,
        service: TranslationService,
        isCurrent: () -> Boolean,
        publish: (TranslationCardState) -> Unit,
        unavailableMessage: String,
        idleMillis: Long = AIStreamingPolicy.TRANSLATION_IDLE_MILLIS,
        totalMillis: Long = AIStreamingPolicy.TOTAL_MILLIS,
        intervalMillis: Long = AIStreamingPolicy.PARTIAL_INTERVAL_MILLIS,
        // The service reaches disk and the network — ML Kit blocks the
        // calling thread while it prepares a model — so it must not run on
        // the main dispatcher, or the reader stops answering input.
        dispatcher: CoroutineDispatcher = Dispatchers.IO
    ): TranslationCardState {
        val state = try {
            val result = streamAnswer(
                idleMillis = idleMillis,
                onPartial = { text ->
                    if (isCurrent()) {
                        publish(
                            TranslationCardState.Success(
                                sourceText = request.text,
                                result = partialResult(request, service, text),
                                isStreaming = true,
                                context = request.context
                            )
                        )
                    }
                },
                totalMillis = totalMillis,
                intervalMillis = intervalMillis
            ) { emit ->
                withContext(dispatcher) { service.translateShowingPartials(request, emit) }
            }
            // The chips under the card send the same context.
            TranslationCardState.Success(request.text, result, context = request.context)
        } catch (timeout: AIStreamTimeoutException) {
            TranslationCardState.Failure(request.text, if (timeout.wentQuiet) QUIET_MESSAGE else TOO_LONG_MESSAGE)
        } catch (error: CancellationException) {
            throw error
        } catch (error: TranslationFailure) {
            TranslationCardState.Failure(
                sourceText = request.text,
                message = cardMessage(error) ?: "翻译失败，请重试。",
                canRetry = !ChatGPTPlanMessages.isStop(error)
            )
        } catch (_: Exception) {
            TranslationCardState.Failure(request.text, unavailableMessage)
        }
        if (isCurrent()) publish(state)
        return state
    }

    /** The text so far, in the direction the request names; never cached, never saved. */
    private fun partialResult(request: TranslationRequest, service: TranslationService, text: String) = TranslationResult(
        translatedText = text,
        sourceLanguage = request.sourceLanguage
            ?: StandaloneLanguageDetector.detect(request.text)
            ?: LanguageCode.ENGLISH,
        targetLanguage = request.targetLanguage,
        providerIdentifier = service.identifier
    )
}
