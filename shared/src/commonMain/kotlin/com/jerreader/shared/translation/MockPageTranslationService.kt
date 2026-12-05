package com.jerreader.shared.translation

import kotlinx.coroutines.delay

/**
 * The offline 整页翻译 of tests and of mock mode (2.5.0), the same as iOS
 * `MockTranslationService.translatePage`: it goes through the real numbered
 * protocol, writing its answer as a model would, in [STREAM_PIECES] growing
 * pieces when [streams]. Every block's translation is
 * [pageTranslationText]; [missingNumbers] are left out (more than three in ten
 * of a request makes it 格式不符) and [failure] fails every page.
 */
class MockPageTranslationService(
    var missingNumbers: Set<Int> = emptySet(),
    var failure: Failure? = null,
    private val streams: Boolean = false,
    private val pieceDelayMillis: Long = 80
) : PageTranslationService {
    enum class Failure {
        /** Answers without numbers, twice: 格式不符. */
        FORMAT_MISMATCH,

        /** The ChatGPT plan's quota is used up, which stops continuous translation. */
        USAGE_LIMIT,

        /** A passing failure. */
        UNAVAILABLE
    }

    override fun pageTranslationPlan(input: MangaPageTranslationInput): MangaPageTranslationPlan =
        MangaPageTranslationProtocol.plan(input, MangaPageTranslationPlan.Mode.WHOLE_PAGE)

    override suspend fun translatePage(
        input: MangaPageTranslationInput,
        onPartial: ((List<MangaPageBlockTranslation>) -> Unit)?
    ): MangaPageTranslationResult {
        val left = missingNumbers
        val failing = failure
        return MangaPageTranslationRunner.run(input, onPartial) { request, onText ->
            when (failing) {
                Failure.USAGE_LIMIT -> throw TranslationFailure.ProviderRejected(USAGE_LIMIT_TEXT)
                Failure.UNAVAILABLE -> throw TranslationFailure.ServiceUnavailable
                Failure.FORMAT_MISMATCH -> return@run MangaPageBatchAnswer("Mock 没有按编号回答。")
                null -> Unit
            }
            val text = request.tags.mapNotNull { tag ->
                val number = request.blockNumberOfTag(tag) ?: return@mapNotNull null
                if (number in left) null else "[$tag] " + pageTranslationText(number)
            }.joinToString("\n")
            if (streams) {
                val size = maxOf(1, (text.length + STREAM_PIECES - 1) / STREAM_PIECES)
                var end = 0
                while (end < text.length) {
                    delay(pieceDelayMillis)
                    end = minOf(text.length, end + size)
                    onText(text.substring(0, end))
                }
            }
            MangaPageBatchAnswer(text)
        }.result(providerIdentifier = IDENTIFIER, providerVersion = "1.0")
    }

    override fun stopsContinuousTranslation(error: Throwable): Boolean =
        super.stopsContinuousTranslation(error) ||
            (error is TranslationFailure.ProviderRejected && error.detail == USAGE_LIMIT_TEXT)

    companion object {
        const val IDENTIFIER = "mock-v1"
        const val STREAM_PIECES = 4

        /** The text the app shows when the ChatGPT plan's quota is used up (ChatGPTPlanMessages.USAGE_LIMIT_TRANSLATION). */
        const val USAGE_LIMIT_TEXT =
            "ChatGPT 套餐的额度已用完，已暂停用它翻译。到 chatgpt.com/settings/usage 查看用量，或在设置里换一个模型。"

        /** A block's fixed translation, which UI tests look for. */
        fun pageTranslationText(number: Int): String = "Mock 译文 $number"
    }
}
