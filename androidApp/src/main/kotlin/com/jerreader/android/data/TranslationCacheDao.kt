package com.jerreader.android.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface TranslationCacheDao {
    @Query("SELECT * FROM translation_cache WHERE cacheKey = :key LIMIT 1")
    suspend fun cache(key: String): TranslationCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: TranslationCacheEntity)

    @Query(
        "UPDATE translation_cache SET lastAccessedAtEpochMillis = :accessedAt " +
            "WHERE cacheKey = :key"
    )
    suspend fun touch(key: String, accessedAt: Long)

    @Query("DELETE FROM translation_cache WHERE cacheKey = :key")
    suspend fun delete(key: String)

    /** 2.10.0: the translation rows (not the explanations) after [after], for the 读过的句子 backfill. */
    @Query(
        "SELECT * FROM translation_cache WHERE serviceNamespace NOT LIKE '%|explain|%' AND cacheKey > :after " +
            "ORDER BY cacheKey LIMIT :limit"
    )
    suspend fun translationsAfter(after: String, limit: Int): List<TranslationCacheEntity>

    @Query("SELECT COUNT(*) FROM translation_cache")
    suspend fun count(): Int

    /** The oldest [limit] rows by last use, for the size cap. */
    @Query("SELECT cacheKey FROM translation_cache ORDER BY lastAccessedAtEpochMillis ASC, cacheKey LIMIT :limit")
    suspend fun oldestKeys(limit: Int): List<String>

    @Query("DELETE FROM translation_cache WHERE cacheKey IN (:keys)")
    suspend fun deleteKeys(keys: List<String>): Int

    @Query("DELETE FROM translation_cache")
    suspend fun clear(): Int
}
