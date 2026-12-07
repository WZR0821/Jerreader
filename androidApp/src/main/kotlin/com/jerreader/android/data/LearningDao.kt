package com.jerreader.android.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LearningDao {
    @Query("SELECT * FROM grammar_notes ORDER BY updatedAt DESC")
    fun observeGrammarNotes(): Flow<List<GrammarNoteEntity>>

    @Query("SELECT * FROM grammar_notes")
    suspend fun allGrammarNotes(): List<GrammarNoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGrammarNote(note: GrammarNoteEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGrammarNotesIgnoringExisting(notes: List<GrammarNoteEntity>): List<Long>

    @Query("DELETE FROM grammar_notes WHERE id = :id")
    suspend fun deleteGrammarNote(id: String)

    @Query("SELECT * FROM word_lookup_records ORDER BY lastLookedUpAtEpochMillis DESC")
    fun observeWords(): Flow<List<WordLookupEntity>>

    @Query("SELECT * FROM word_lookup_records WHERE lookupKey = :key LIMIT 1")
    suspend fun word(key: String): WordLookupEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWord(record: WordLookupEntity)

    @Query("UPDATE word_lookup_records SET isFavorite = :favorite WHERE lookupKey = :key")
    suspend fun setWordFavorite(key: String, favorite: Boolean): Int

    @Query("UPDATE word_lookup_records SET reviewJson = :json WHERE lookupKey = :key AND isFavorite = 1")
    suspend fun updateWordReview(key: String, json: String)

    @Query("UPDATE word_lookup_records SET aiAnalysis = :analysis, aiProviderIdentifier = :provider WHERE lookupKey = :key")
    suspend fun updateWordAnalysis(key: String, analysis: String, provider: String)

    @Query("UPDATE word_lookup_records SET aiAnalysis = :analysis, aiProviderIdentifier = :provider WHERE lookupKey = :key AND surfaceForm = :surface AND sentenceContext IS :context AND sourceBookId IS :bookId AND lastLookedUpAtEpochMillis = :revision AND definitionsText = :definitions AND reading IS :reading AND partOfSpeech IS :partOfSpeech")
    suspend fun updateContextualWordAnalysis(key: String, surface: String, context: String?, bookId: String?, revision: Long, definitions: String, reading: String?, partOfSpeech: String?, analysis: String, provider: String): Int

    @Query("UPDATE word_lookup_records SET isInHistory = 0 WHERE lookupKey = :key")
    suspend fun removeWordFromHistory(key: String)

    @Query("DELETE FROM word_lookup_records WHERE isFavorite = 0 AND isInHistory = 0")
    suspend fun removeOrphanedWords()

    @Query("UPDATE word_lookup_records SET isInHistory = 0 WHERE isFavorite = 1")
    suspend fun retainFavoritesOnlyInHistoryClear()

    @Query("DELETE FROM word_lookup_records WHERE isFavorite = 0")
    suspend fun deleteUnfavoritedWords()

    @Query("DELETE FROM word_lookup_records WHERE sourceBookId = :bookId")
    suspend fun deleteWordsByBookId(bookId: String)

    @Query("SELECT * FROM translation_favorites ORDER BY updatedAtEpochMillis DESC")
    fun observeTranslationFavorites(): Flow<List<TranslationFavoriteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTranslationFavorite(record: TranslationFavoriteEntity)

    @Query("SELECT * FROM translation_favorites WHERE favoriteKey = :key LIMIT 1")
    suspend fun translationFavorite(key: String): TranslationFavoriteEntity?

    @Query("UPDATE translation_favorites SET practiceJson = :json WHERE favoriteKey = :key")
    suspend fun updatePractice(key: String, json: String)

    @Query("DELETE FROM translation_favorites WHERE favoriteKey = :key")
    suspend fun deleteTranslationFavorite(key: String)

    @Query("DELETE FROM translation_favorites WHERE bookId = :bookId")
    suspend fun deleteTranslationFavoritesByBookId(bookId: String)

    @Query("SELECT * FROM word_lookup_records")
    suspend fun allWords(): List<WordLookupEntity>

    @Query("SELECT * FROM translation_favorites")
    suspend fun allTranslationFavorites(): List<TranslationFavoriteEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWordsIgnoringExisting(records: List<WordLookupEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTranslationFavoritesIgnoringExisting(
        records: List<TranslationFavoriteEntity>
    ): List<Long>

    @Query("UPDATE translation_favorites SET reviewJson = :json WHERE favoriteKey = :key")
    suspend fun updateFavoriteReview(key: String, json: String): Int

    // 2.7.0 encounters (word_encounters)

    @Query("SELECT * FROM word_encounters WHERE encounterKey = :key LIMIT 1")
    suspend fun encounterByKey(key: String): WordEncounterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEncounter(record: WordEncounterEntity)

    @Query("SELECT * FROM word_encounters WHERE lookupKey = :lookupKey ORDER BY lastSeenAtEpochMillis DESC, id DESC")
    suspend fun encounters(lookupKey: String): List<WordEncounterEntity>

    @Query("SELECT * FROM word_encounters ORDER BY lastSeenAtEpochMillis DESC, id DESC")
    fun observeEncounters(): Flow<List<WordEncounterEntity>>

    @Query("SELECT * FROM word_encounters")
    suspend fun allEncounters(): List<WordEncounterEntity>

    @Query("SELECT * FROM word_encounters WHERE id IN (:ids)")
    suspend fun encountersById(ids: List<String>): List<WordEncounterEntity>

    @Query("DELETE FROM word_encounters WHERE id IN (:ids)")
    suspend fun deleteEncounters(ids: List<String>)

    @Query("SELECT * FROM word_encounters WHERE lookupKey NOT IN (SELECT lookupKey FROM word_lookup_records)")
    suspend fun orphanEncounters(): List<WordEncounterEntity>

    @Query("SELECT COUNT(*) FROM word_encounters WHERE cropFileName = :name")
    suspend fun encounterCropReferences(name: String): Int

    @Query("SELECT COUNT(*) FROM translation_favorites WHERE cropFileName = :name")
    suspend fun favoriteCropReferences(name: String): Int

    @Query("SELECT * FROM word_lookup_records WHERE sourceBookId = :bookId OR lookupKey IN (SELECT lookupKey FROM word_encounters WHERE bookId = :bookId)")
    suspend fun wordsBelongingToBook(bookId: String): List<WordLookupEntity>

    @Query("SELECT * FROM word_encounters WHERE bookId = :bookId")
    suspend fun encountersOfBook(bookId: String): List<WordEncounterEntity>

    @Query("DELETE FROM word_encounters WHERE id = :id")
    suspend fun deleteEncounter(id: String)

    @Query("SELECT * FROM word_encounters WHERE id = :id LIMIT 1")
    suspend fun encounterById(id: String): WordEncounterEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEncountersIgnoringExisting(records: List<WordEncounterEntity>): List<Long>
}
