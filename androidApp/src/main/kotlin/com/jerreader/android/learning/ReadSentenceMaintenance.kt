package com.jerreader.android.learning

import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.LearningDao
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.data.TranslationCacheDao
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.ReadSentenceRules
import java.util.UUID

/**
 * 读过的句子 housekeeping (2.10.0 R3 第二批): 旧译文缓存补进来 (once, safe to run again), the cap of 5000 per book, and the clear
 * buttons (per book, all). The cap: the oldest sentences by `lastReadAt` that no 整理 result refers to go first
 * (notes/R3-schema.md 第 1 节).
 */
class ReadSentenceMaintenance(
    private val sentences: LearningAIDao,
    private val cache: TranslationCacheDao,
    private val learning: LearningDao,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString().lowercase() },
    private val links: com.jerreader.android.data.LearningSessionDao? = null
) {
    /**
     * Only cache translations missing from read history need a backfill row. A text that matches a saved translation
     * or a word's encounter takes that book (and place); the others are `unknownOrigin` and have no book. A sentence that
     * is there already (same key) is left alone, so running it again adds nothing. Returns how many were added.
     */
    suspend fun backfillFromTranslationCache(pageSize: Int = 500): Int {
        // Preserve every matched book and do not promote page-only text into a new unknown card.
        val existingTranslations = sentences.allSentences().mapTo(hashSetOf()) {
            listOf(it.sourceText, it.translatedText, it.sourceLanguage, it.targetLanguage, it.providerIdentifier)
        }
        val known = HashMap<String, Source>()
        val ambiguous = mutableSetOf<String>()
        fun remember(text: String, source: Source) {
            val old = known.putIfAbsent(text, source)
            if (old != null && old != source) ambiguous.add(text)
        }
        for (e in learning.allEncounters()) {
            val text = e.sentence?.let(ReadSentenceRules::storedText).orEmpty()
            if (text.isNotEmpty() && e.bookId != null) remember(text, Source(e.bookId, e.bookTitle, e.sourceKind, e.locatorJson, e.pageIndex))
        }
        for (f in learning.allTranslationFavorites()) {
            val text = ReadSentenceRules.storedText(f.sourceText)
            if (text.isNotEmpty() && f.bookId != null) remember(text, Source(f.bookId, f.bookTitle, f.sourceKind, f.locatorJson, f.pageIndex))
        }
        var added = 0
        var after = ""
        while (true) {
            val page = cache.translationsAfter(after, pageSize)
            if (page.isEmpty()) break
            after = page.last().cacheKey
            val rows = page.mapNotNull { row ->
                if (row.providerIdentifier == "local-dictionary" || row.serviceNamespace.contains("|explain|")) return@mapNotNull null
                val source = row.sourceLanguage.toLanguage() ?: return@mapNotNull null
                val target = row.targetLanguage.toLanguage() ?: return@mapNotNull null
                val text = ReadSentenceRules.storedText(row.normalizedSourceText)
                if (text.isEmpty() || row.translatedText.isBlank()) return@mapNotNull null
                if (listOf(text, row.translatedText, source.tag, target.tag, row.providerIdentifier) in existingTranslations)
                    return@mapNotNull null
                val place = known[text]?.takeUnless { text in ambiguous }
                // Not a book's own translation when the cache row is a page, a word card or a context-keyed explanation.
                val bookId = place?.bookId
                val pageIndex = place?.pageIndex?.takeIf { place.sourceKind == "comic" }
                ReadSentenceEntity(
                    id = newId(), sentenceKey = locatedSentenceKey(bookId, pageIndex, text, source.tag, target.tag, place?.locatorJson, null), bookId = bookId, bookTitle = place?.bookTitle,
                    sourceKind = place?.sourceKind ?: "book", origin = "backfill", sourceText = text, translatedText = row.translatedText,
                    sourceLanguage = source.tag, targetLanguage = target.tag, providerIdentifier = row.providerIdentifier,
                    locatorJson = place?.locatorJson, pageIndex = pageIndex, regionJson = null, cropFileName = null,
                    firstReadAtEpochMillis = row.createdAtEpochMillis, lastReadAtEpochMillis = row.lastAccessedAtEpochMillis,
                    seenCount = 1, unknownOrigin = place == null, organizedAtEpochMillis = null
                )
            }
            added += sentences.insertSentencesIgnoringExisting(rows).count { it >= 0L }
        }
        return added
    }

    private data class Source(val bookId: String?, val bookTitle: String?, val sourceKind: String, val locatorJson: String?, val pageIndex: Int?)

    private fun String.toLanguage(): LanguageCode? = LanguageCode.entries.firstOrNull { it.name == this || it.tag == this }

    /** Keeps at most [maxPerBook] sentences per book (and in the group without a book). Returns how many were removed. */
    suspend fun trimToLimit(maxPerBook: Int = MAX_PER_BOOK): Int {
        var removed = 0
        for (bookId in sentences.sentenceBookIds()) {
            val excess = sentences.sentenceCountOfBook(bookId) - maxPerBook
            if (excess <= 0) continue
            val keys = sentences.oldestUnreferencedSentenceKeys(bookId, excess)
            keys.chunked(CHUNK).forEach { removed += sentences.deleteSentencesByKeys(it) }
        }
        return removed
    }

    /** 清空 this book's sentences. */
    suspend fun clearBook(bookId: String): Int {
        links?.clearHistoryLinks(bookId)
        sentences.deleteDirectSchedules(bookId)
        return sentences.deleteSentencesOfBook(bookId)
    }

    /** 清空 all. */
    suspend fun clearAll(): Int {
        links?.clearHistoryLinks(null)
        sentences.deleteDirectSchedules(null)
        return sentences.deleteAllSentences()
    }

    companion object {
        const val MAX_PER_BOOK = 5000
        private const val CHUNK = 400
    }
}
