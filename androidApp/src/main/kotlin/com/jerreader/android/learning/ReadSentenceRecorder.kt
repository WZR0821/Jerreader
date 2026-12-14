package com.jerreader.android.learning

import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.ReadSentenceRules
import com.jerreader.shared.translation.ReadingOrigin
import com.jerreader.shared.translation.TranslationInputPolicy
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** What one shown translation tells the 读过的句子 record. */
data class ReadSentenceInput(
    val origin: ReadingOrigin,
    val sourceText: String,
    val translatedText: String,
    val sourceLanguage: LanguageCode,
    val targetLanguage: LanguageCode,
    val providerIdentifier: String
)

/**
 * 读过的句子 (2.10.0 R3 地基): one row for each sentence a translation was shown for. The translation cache's
 * service ([com.jerreader.android.translation.CachedTranslationService]) hands every shown translation of a reader
 * here; so does 整页翻译 for each block it translated. A sentence read again (same book, same place, same text)
 * only adds to `seenCount` and moves `lastReadAt`. [record] returns at once and writes in the background; a
 * failed write is dropped (reading must never break on it).
 */
class ReadSentenceRecorder(
    private val dao: LearningAIDao,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString().lowercase() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val enabled: () -> Boolean = { true },
    private val onComplete: suspend (ReadSentenceInput, String) -> Unit = { _, _ -> }
) {
    fun record(input: ReadSentenceInput) {
        if (!enabled()) return
        scope.launch { runCatching { write(input) } }
    }

    /** [record] for a translation card's request and its result; nothing when the request is not a reading. */
    fun record(request: TranslationRequest, result: TranslationResult) {
        val origin = request.reading ?: return
        if (!TranslationInputPolicy.isVisiblyNonEmpty(result.translatedText)) return
        record(
            ReadSentenceInput(
                origin = origin,
                sourceText = request.text,
                translatedText = result.translatedText,
                sourceLanguage = result.sourceLanguage,
                targetLanguage = result.targetLanguage,
                providerIdentifier = result.providerIdentifier
            )
        )
    }

    suspend fun write(input: ReadSentenceInput) {
        if (!enabled()) return
        val text = ReadSentenceRules.storedText(input.sourceText)
        if (text.isEmpty() || !TranslationInputPolicy.isVisiblyNonEmpty(input.translatedText)) return
        val origin = input.origin
        val key = locatedSentenceKey(origin.bookId, origin.pageIndex, text, input.sourceLanguage.tag, input.targetLanguage.tag, origin.locatorJson, origin.regionJson)
        val now = clock()
        val inserted = dao.insertSentenceIgnoringExisting(
            ReadSentenceEntity(
                id = newId(),
                sentenceKey = key,
                bookId = origin.bookId,
                bookTitle = origin.bookTitle,
                sourceKind = origin.sourceKind,
                origin = origin.origin,
                sourceText = text,
                translatedText = input.translatedText,
                sourceLanguage = input.sourceLanguage.tag,
                targetLanguage = input.targetLanguage.tag,
                providerIdentifier = input.providerIdentifier,
                locatorJson = origin.locatorJson,
                pageIndex = origin.pageIndex,
                regionJson = origin.regionJson,
                cropFileName = origin.cropFileName,
                firstReadAtEpochMillis = now,
                lastReadAtEpochMillis = now,
                seenCount = 1,
                unknownOrigin = origin.bookId == null,
                organizedAtEpochMillis = null
            )
        )
        if (inserted < 0L) {
            dao.countSentenceSeen(key, now, input.translatedText, input.providerIdentifier)
        }
        if (origin.origin == "card") onComplete(input, key)
    }
}

internal fun locatedSentenceKey(book: String?, page: Int?, text: String, source: String, target: String,
                                locator: String?, region: String?): String {
    val base = ReadSentenceRules.key(book, page, text)
    val place = if (page == null) locator.orEmpty() else ""
    if (place.isEmpty() && region.isNullOrEmpty() && source == "ja" && target == "zh-Hans") return base
    val identity = listOf(source, target, place, region.orEmpty()).joinToString("") { "${it.encodeToByteArray().size}:$it" }
    return ReadSentenceRules.key(base, null, java.util.Base64.getEncoder().encodeToString(identity.encodeToByteArray()))
}
