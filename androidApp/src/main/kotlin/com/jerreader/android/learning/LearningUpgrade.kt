package com.jerreader.android.learning

import androidx.room.withTransaction
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.LearningLink
import com.jerreader.shared.domain.LanguageCode

internal fun languageTag(value: String): String =
    LanguageCode.entries.firstOrNull { it.name == value || it.tag == value }?.tag ?: value

/** All link writes and old-key moves share the same commit as the completion marker. */
internal suspend fun upgradeLearning(database: JerreaderDatabase) = database.withTransaction {
    val links = database.sessionDao()
    if (links.value("upgrade.v13") != null) return@withTransaction
    val ai = database.learningAiDao()
    val history = ai.allSentences().filter {
        it.origin == "card" && it.bookId != null && !it.unknownOrigin && it.providerIdentifier != "demo"
    }
    val bySource = history.groupBy { it.sourceText }
    var after = ""
    while (true) {
        val batch = database.translationCacheDao().translationsAfter(after, 250)
        if (batch.isEmpty()) break
        for (cache in batch) {
            for (row in bySource[cache.normalizedSourceText].orEmpty()) {
                if (row.sourceLanguage == languageTag(cache.sourceLanguage) &&
                    row.targetLanguage == languageTag(cache.targetLanguage) &&
                    row.providerIdentifier == cache.providerIdentifier && row.translatedText == cache.translatedText) {
                    links.save(LearningLink("cache:" + cache.cacheKey + ":" + row.sentenceKey, row.sentenceKey))
                }
            }
        }
        after = batch.last().cacheKey
    }
    reconcileIndependent(database)
    links.save(LearningLink("upgrade.v13", "done"))
}

// Run within the caller's transaction, including a later first favorite of an old independent card.
internal suspend fun reconcileIndependent(database: JerreaderDatabase, only: String? = null) {
    val links = database.sessionDao()
    val ai = database.learningAiDao()
    val oldRows = links.independent()
    if (oldRows.isEmpty()) return
    val learning = database.learningDao()
    val favorites = (if (only == null) learning.allTranslationFavorites() else listOfNotNull(learning.translationFavorite(only))).groupBy { it.sourceText }
    for (old in oldRows) {
        val source = ai.sentenceByKey(old.itemKey) ?: continue
        if (source.providerIdentifier == "demo" || source.origin == "page") continue
        val card = favorites[source.sourceText].orEmpty().singleOrNull {
            it.bookId == source.bookId && it.sourceLanguage == source.sourceLanguage &&
                (it.pageIndex == source.pageIndex || it.locatorJson != null && it.locatorJson == source.locatorJson)
        } ?: continue
        val key = card.favoriteKey
        links.save(LearningLink("legacy:" + old.itemKey, key))
        val previous = WordReviewCodec.decode(card.reviewJson)
        val returning = links.value("returning:$key") == old.itemKey
        if (ai.fsrsState("sentence|$key") == null && (previous.answers.isEmpty() || returning)) {
            ai.upsertFsrsState(old.copy(itemKind = "sentence", itemKey = key, stateKey = "sentence|$key"))
            if (old.lastReviewAtEpochMillis != null && old.reps > 0) {
                learning.updateFavoriteReview(key, WordReviewCodec.encode(previous.copy(
                    dueAt = old.dueAtEpochMillis, lastScheduledAt = old.lastReviewAtEpochMillis)))
            }
        } else {
            ai.upsertFsrsState(old.copy(itemKind = "archivedDirect", stateKey = "archivedDirect|" + old.itemKey))
        }
        if (returning) links.remove("returning:$key")
        ai.forgetReviewState(old.stateKey)
    }
}

internal suspend fun returnIndependent(database: JerreaderDatabase, favorite: String) {
    val links = database.sessionDao()
    val source = links.independentSource(favorite) ?: return
    val ai = database.learningAiDao()
    val row = ai.fsrsState("sentence|$favorite") ?: return
    if (ai.fsrsState("direct|$source") != null) return
    ai.upsertFsrsState(row.copy(itemKind = "direct", itemKey = source, stateKey = "direct|$source"))
    links.save(LearningLink("returning:$favorite", source))
    ai.forgetReviewState(row.stateKey)
}
