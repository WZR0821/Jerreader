package com.jerreader.android.translation

import androidx.room.withTransaction
import com.jerreader.android.data.TranslationCacheDao
import com.jerreader.android.data.TranslationCacheEntity
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import com.jerreader.shared.translation.ContextExplanationRequest
import com.jerreader.shared.translation.ContextExplanationResult
import com.jerreader.shared.translation.TranslationInputPolicy
import com.jerreader.shared.translation.ReaderTranslationContext
import java.security.MessageDigest
import java.text.Normalizer

class TranslationCacheRepository(
    private val dao: TranslationCacheDao,
    /** 翻译缓存上限 (2.10.0): the most rows kept, 0 = no limit; read at each trim. */
    private val maxEntries: () -> Int = { 0 },
    private val database: com.jerreader.android.data.JerreaderDatabase? = null,
    private val now: () -> Long = System::currentTimeMillis
) {
    private var writes = 0

    suspend fun entryCount(): Int = dao.count()

    /**
     * Removes the rows used longest ago until the cache is at 90% of [limit] (so the next writes do not trim again at once).
     * A [limit] of 0 or less keeps everything. Returns how many rows went.
     */
    suspend fun trimToLimit(limit: Int = maxEntries()): Int {
        if (limit <= 0) return 0
        val total = dao.count()
        if (total <= limit) return 0
        var remaining = total - (limit * 9 / 10)
        var removed = 0
        while (remaining > 0) {
            val keys = dao.oldestKeys(minOf(remaining, 400))
            if (keys.isEmpty()) break
            removed += dao.deleteKeys(keys)
            remaining -= keys.size
        }
        return removed
    }

    /** 清空翻译缓存 (the 讲解 rows too: they live in the same table). */
    suspend fun clear(): Int = database?.withTransaction {
        database.sessionDao().clearCacheLinks()
        dao.clear()
    } ?: dao.clear()

    suspend fun find(request: TranslationRequest, serviceNamespace: String): TranslationResult? {
        val key = key(request, serviceNamespace)
        val record = dao.cache(key) ?: return null
        if (!TranslationInputPolicy.isVisiblyNonEmpty(record.translatedText)) {
            dao.delete(key)
            return null
        }
        dao.touch(key, now())
        return TranslationResult(
            translatedText = record.translatedText,
            sourceLanguage = language(record.sourceLanguage) ?: return null,
            targetLanguage = language(record.targetLanguage) ?: return null,
            providerIdentifier = record.providerIdentifier,
            isFromCache = true
        )
    }

    suspend fun save(
        request: TranslationRequest,
        serviceNamespace: String,
        result: TranslationResult
    ) {
        val timestamp = now()
        if (++writes % TRIM_EVERY == 0) runCatching { trimToLimit() }
        dao.upsert(
            TranslationCacheEntity(
                cacheKey = key(request, serviceNamespace),
                normalizedSourceText = normalized(request.text),
                sourceLanguage = result.sourceLanguage.name,
                targetLanguage = result.targetLanguage.name,
                serviceNamespace = serviceNamespace,
                translatedText = result.translatedText,
                providerIdentifier = result.providerIdentifier,
                createdAtEpochMillis = timestamp,
                lastAccessedAtEpochMillis = timestamp
            )
        )
    }

    suspend fun findExplanation(
        request: ContextExplanationRequest,
        serviceNamespace: String
    ): ContextExplanationResult? {
        val synthetic = explanationRequest(request)
        val record = dao.cache(key(synthetic, serviceNamespace)) ?: return null
        if (!TranslationInputPolicy.isVisiblyNonEmpty(record.translatedText)) {
            dao.delete(record.cacheKey)
            return null
        }
        dao.touch(record.cacheKey, now())
        return ContextExplanationResult(record.translatedText, record.providerIdentifier)
    }

    suspend fun saveExplanation(
        request: ContextExplanationRequest,
        serviceNamespace: String,
        result: ContextExplanationResult
    ) {
        val synthetic = explanationRequest(request)
        val timestamp = now()
        dao.upsert(
            TranslationCacheEntity(
                cacheKey = key(synthetic, serviceNamespace),
                normalizedSourceText = normalized(synthetic.text),
                sourceLanguage = synthetic.sourceLanguage?.name ?: "AUTOMATIC",
                targetLanguage = synthetic.targetLanguage.name,
                serviceNamespace = serviceNamespace,
                translatedText = result.explanation,
                providerIdentifier = result.providerIdentifier,
                createdAtEpochMillis = timestamp,
                lastAccessedAtEpochMillis = timestamp
            )
        )
    }

    private fun explanationRequest(request: ContextExplanationRequest): TranslationRequest =
        TranslationRequest(
            text = buildString {
                // Each lens question, companion mode and hint level is its own answer.
                request.lens?.let { lens ->
                    append("lens-v1\u001F")
                    append(lens.mode.storageId).append('\u001F')
                    append(lens.companionMode.storageId).append('\u001F')
                    append(lens.assistLevel.storageId).append('\u001F')
                    append(lens.adaptiveInstruction.orEmpty()).append('\u001F')
                    append(lens.focusTerms.joinToString("\u001D"))
                    append("\u001E")
                }
                if (request.isWordLookup) {
                    append("word-lookup-v2\u001E")
                    append(request.dictionaryEntry.orEmpty().take(1_000))
                    append("\u001E")
                }
                append(request.focusedText.trim())
                request.contextText?.trim()?.takeIf(String::isNotBlank)?.let {
                    append("\u001E")
                    append(it.take(2_000))
                }
            },
            sourceLanguage = request.sourceLanguage,
            targetLanguage = LanguageCode.CHINESE_SIMPLIFIED
        )

    /**
     * The same sentence read with different context is its own entry (2.1.0),
     * the way iOS's `cacheKey` adds `context:` as one more part.
     */
    private fun key(request: TranslationRequest, namespace: String): String = sha256(
        (
            listOf(
                normalized(request.text),
                request.sourceLanguage?.name ?: "AUTOMATIC",
                request.targetLanguage.name,
                namespace
            ) + listOfNotNull(
                ReaderTranslationContext.meaningfulContext(request.context, request.text)?.let { "context:$it" }
            )
        ).joinToString("\u001F")
    )

    private fun normalized(text: String): String = Normalizer
        .normalize(text.trim(), Normalizer.Form.NFC)
        .replace(Regex("[\\t\\r\\n ]+"), " ")

    private fun language(raw: String): LanguageCode? =
        LanguageCode.entries.firstOrNull { it.name == raw }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.encodeToByteArray())
        .joinToString("") { byte -> "%02x".format(byte) }

    private companion object { const val TRIM_EVERY = 100 }
}
