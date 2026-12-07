package com.jerreader.android.learning

import com.jerreader.android.data.LearningDao
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import java.lang.reflect.Proxy

/** An in-memory [LearningDao] for the repository's own rules; only what those rules call is answered. */
class FakeLearningDao {
    val words = LinkedHashMap<String, WordLookupEntity>()
    val favorites = LinkedHashMap<String, TranslationFavoriteEntity>()
    val encounters = LinkedHashMap<String, WordEncounterEntity>()

    val dao: LearningDao = Proxy.newProxyInstance(LearningDao::class.java.classLoader, arrayOf(LearningDao::class.java)) { _, method, args ->
        fun arg(i: Int) = args!![i]
        when (method.name) {
            "word" -> words[arg(0) as String]
            "allWords" -> words.values.toList()
            "upsertWord" -> { val r = arg(0) as WordLookupEntity; words[r.lookupKey] = r; Unit }
            "setWordFavorite" -> words[arg(0) as String]?.let { words[it.lookupKey] = it.copy(isFavorite = arg(1) as Boolean); 1 } ?: 0
            "removeOrphanedWords" -> { words.values.filter { !it.isFavorite && !it.isInHistory }.forEach { words.remove(it.lookupKey) }; Unit }
            "removeWordFromHistory" -> { words[arg(0) as String]?.let { words[it.lookupKey] = it.copy(isInHistory = false) }; Unit }
            "retainFavoritesOnlyInHistoryClear" -> { words.values.filter { it.isFavorite }.forEach { words[it.lookupKey] = it.copy(isInHistory = false) }; Unit }
            "deleteUnfavoritedWords" -> { words.values.filter { !it.isFavorite }.forEach { words.remove(it.lookupKey) }; Unit }
            "updateWordReview" -> { words[arg(0) as String]?.takeIf { it.isFavorite }?.let { words[it.lookupKey] = it.copy(reviewJson = arg(1) as String) }; Unit }
            "wordsBelongingToBook" -> words.values.filter { w ->
                w.sourceBookId == arg(0) || encounters.values.any { it.lookupKey == w.lookupKey && it.bookId == arg(0) }
            }
            "translationFavorite" -> favorites[arg(0) as String]
            "allTranslationFavorites" -> favorites.values.toList()
            "upsertTranslationFavorite" -> { val r = arg(0) as TranslationFavoriteEntity; favorites[r.favoriteKey] = r; Unit }
            "deleteTranslationFavorite" -> { favorites.remove(arg(0) as String); Unit }
            "updateFavoriteReview" -> favorites[arg(0) as String]?.let { favorites[it.favoriteKey] = it.copy(reviewJson = arg(1) as String); 1 } ?: 0
            "encounterByKey" -> encounters.values.firstOrNull { it.encounterKey == arg(0) }
            "encounterById" -> encounters[arg(0) as String]
            "upsertEncounter" -> { val r = arg(0) as WordEncounterEntity; encounters[r.id] = r; Unit }
            "encounters" -> encounters.values.filter { it.lookupKey == arg(0) }
                .sortedWith(compareByDescending<WordEncounterEntity> { it.lastSeenAtEpochMillis }.thenByDescending { it.id })
            "allEncounters" -> encounters.values.toList()
            "deleteEncounters" -> { (arg(0) as List<*>).forEach { encounters.remove(it as String) }; Unit }
            "deleteEncounter" -> { encounters.remove(arg(0) as String); Unit }
            "orphanEncounters" -> encounters.values.filter { it.lookupKey !in words.keys }
            "encounterCropReferences" -> encounters.values.count { it.cropFileName == arg(0) }
            "favoriteCropReferences" -> favorites.values.count { it.cropFileName == arg(0) }
            "insertEncountersIgnoringExisting" -> (arg(0) as List<*>).map { row ->
                row as WordEncounterEntity
                if (encounters.values.any { it.encounterKey == row.encounterKey } || encounters.containsKey(row.id)) -1L
                else { encounters[row.id] = row; 1L }
            }
            else -> error("Unexpected DAO call: ${method.name}")
        }
    } as LearningDao
}
