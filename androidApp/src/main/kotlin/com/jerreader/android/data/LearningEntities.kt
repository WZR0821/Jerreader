package com.jerreader.android.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "word_lookup_records",
    indices = [
        Index(value = ["lastLookedUpAtEpochMillis"]),
        Index(value = ["sourceBookId"])
    ]
)
data class WordLookupEntity(
    @PrimaryKey val lookupKey: String,
    val surfaceForm: String,
    val lemma: String?,
    val reading: String?,
    val language: String,
    val partOfSpeech: String?,
    val definitionsText: String,
    val inflectionNote: String?,
    val usageNote: String?,
    val aiAnalysis: String?,
    val aiProviderIdentifier: String?,
    val sentenceContext: String?,
    val sourceBookId: String?,
    val sourceBookTitle: String?,
    val providerIdentifier: String,
    val lookupCount: Int,
    val createdAtEpochMillis: Long,
    val lastLookedUpAtEpochMillis: Long,
    val isFavorite: Boolean,
    val isInHistory: Boolean,
    val reviewJson: String? = null
)

@Entity(
    tableName = "translation_favorites",
    indices = [
        Index(value = ["updatedAtEpochMillis"]),
        Index(value = ["bookId"])
    ]
)
data class TranslationFavoriteEntity(
    @PrimaryKey val favoriteKey: String,
    val sourceText: String,
    val translatedText: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val providerIdentifier: String,
    val bookId: String?,
    val bookTitle: String?,
    val locatorJson: String?,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val practiceJson: String? = null,
    /** 2.7.0: same JSON as a word's review state (`WordReviewCodec`); null = never reviewed, which makes it new (7.1.3). */
    val reviewJson: String? = null,
    /** 2.7.0: `book` or `comic`. */
    @ColumnInfo(defaultValue = "'book'") val sourceKind: String = SOURCE_BOOK,
    val pageIndex: Int? = null,
    /** `{"x":0.12,"y":0.30,"w":0.10,"h":0.25}` relative to the whole page, top-left origin. */
    val regionJson: String? = null,
    /** File name under `filesDir/learning_media`. */
    val cropFileName: String? = null
)

const val SOURCE_BOOK = "book"
const val SOURCE_COMIC = "comic"

/**
 * One meeting of a word at one place in one book (2.7.0 spec 2.1). Meeting it
 * again at the same place only bumps [lastSeenAtEpochMillis] and [seenCount].
 */
@Entity(
    tableName = "word_encounters",
    indices = [
        Index(value = ["encounterKey"], unique = true),
        Index(value = ["lookupKey"]),
        Index(value = ["bookId"])
    ]
)
data class WordEncounterEntity(
    @PrimaryKey val id: String,
    val encounterKey: String,
    val lookupKey: String,
    val bookId: String?,
    val bookTitle: String?,
    val sourceKind: String,
    val isSoundEffect: Boolean,
    /** The word as written in [sentence] (not part of the key); the selected text when nothing better is known. */
    val sentence: String?,
    val translation: String?,
    val locatorJson: String?,
    val pageIndex: Int?,
    val regionJson: String?,
    val cropFileName: String?,
    val firstSeenAtEpochMillis: Long,
    val lastSeenAtEpochMillis: Long,
    val seenCount: Int,
    val surface: String? = null
)
