package com.jerreader.android.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * Room 12 (2.10.0 R3 地基): nine new tables, nothing existing changes. Names, columns and meanings are
 * `notes/R3-schema.md` sections 1-9 (the iOS Schema V5 has the same tables); times are epoch milliseconds in
 * `xxxAtEpochMillis` columns, ids are lower-case UUID strings, every JSON column is TEXT. The migration
 * ([JerreaderDatabase.MIGRATION_11_12]) writes the statements Room writes into `12.json`; a unit test compares them.
 */

/** 读过的句子: one row per sentence the reader showed a translation for; seeing it again only counts. */
@Entity(
    tableName = "read_sentences",
    indices = [
        Index(value = ["sentenceKey"], unique = true),
        Index(value = ["bookId"]),
        Index(value = ["organizedAtEpochMillis", "firstReadAtEpochMillis"])
    ]
)
data class ReadSentenceEntity(
    @PrimaryKey val id: String,
    /** SHA-256 hex of `bookId|pageIndex|text` (see `ReadSentenceRules.key`). */
    val sentenceKey: String,
    val bookId: String?,
    val bookTitle: String?,
    /** `book` (also PDF) or `comic` (also a page translation's blocks). */
    val sourceKind: String,
    /** `card`, `page` or `backfill`. */
    val origin: String,
    val sourceText: String,
    val translatedText: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val providerIdentifier: String,
    val locatorJson: String?,
    val pageIndex: Int?,
    val regionJson: String?,
    val cropFileName: String?,
    val firstReadAtEpochMillis: Long,
    val lastReadAtEpochMillis: Long,
    val seenCount: Int,
    val unknownOrigin: Boolean,
    val organizedAtEpochMillis: Long?
)

/** 整理结果: a word or grammar point the AI found in read sentences. */
@Entity(
    tableName = "learning_items",
    indices = [
        Index(value = ["itemKey"], unique = true),
        Index(value = ["kind", "status"]),
        Index(value = ["kind", "level"])
    ]
)
data class LearningItemEntity(
    @PrimaryKey val id: String,
    /** `kind|language|canonical`. */
    val itemKey: String,
    /** `word` or `grammar`. */
    val kind: String,
    val language: String,
    val canonical: String,
    val surface: String,
    val reading: String?,
    val meaning: String,
    /** `N5`-`N1`, or an English exam tag; null when unknown. */
    val level: String?,
    /** `list`, `ai` or `user`. */
    val levelSource: String?,
    val dictConfirmed: Boolean,
    val isHomograph: Boolean,
    /** `suggested`, `accepted` or `dismissed`. */
    val status: String,
    val lookupKey: String?,
    val grammarNoteIdsJson: String?,
    val sourceCount: Int,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long
)

/** Where a [LearningItemEntity] was met: one sentence, with the fragment found in it. */
@Entity(
    tableName = "learning_item_sources",
    indices = [
        Index(value = ["itemKey", "sentenceKey"], unique = true),
        Index(value = ["sentenceKey"])
    ]
)
data class LearningItemSourceEntity(
    @PrimaryKey val id: String,
    val itemKey: String,
    val sentenceKey: String,
    val fragment: String,
    val senseNote: String,
    val createdAtEpochMillis: Long
)

/** The level the AI estimated for a grammar point, once; the reader's own change is never overwritten. */
@Entity(tableName = "grammar_level_cache")
data class GrammarLevelCacheEntity(
    @PrimaryKey val grammarKey: String,
    val level: String,
    /** `ai` or `user`. */
    val source: String,
    val model: String?,
    val estimatedAtEpochMillis: Long
)

/** One quiz set. */
@Entity(tableName = "quiz_sets")
data class QuizSetEntity(
    @PrimaryKey val id: String,
    val createdAtEpochMillis: Long,
    val scopeJson: String,
    /** `preparing`, `ready`, `doing`, `done` or `expired`. */
    val status: String,
    val questionCount: Int,
    val prepared: Boolean,
    val providerId: String?,
    val model: String?,
    val finishedAtEpochMillis: Long?
)

@Entity(
    tableName = "quiz_questions",
    indices = [Index(value = ["setId"]), Index(value = ["questionHash"])]
)
data class QuizQuestionEntity(
    @PrimaryKey val id: String,
    val setId: String,
    val position: Int,
    val type: String,
    val itemKey: String?,
    val sentenceKey: String?,
    val payloadJson: String,
    val questionHash: String,
    /** `pending`, `answered` or `removed`. */
    val status: String,
    val createdAtEpochMillis: Long
)

@Entity(
    tableName = "quiz_answers",
    indices = [Index(value = ["questionId"]), Index(value = ["setId"])]
)
data class QuizAnswerEntity(
    @PrimaryKey val id: String,
    val questionId: String,
    val setId: String,
    val answeredAtEpochMillis: Long,
    val correct: Boolean,
    val usedHint: Boolean,
    /** `unknown`, `fuzzy` or `known`. */
    val grade: String,
    val chosenJson: String?,
    val elapsedMs: Int?,
    val explanationText: String?,
    val explanationNote: String?
)

/** FSRS state of one word or saved sentence, apart from the old interval records, which stay as they are. */
@Entity(
    tableName = "fsrs_states",
    indices = [Index(value = ["itemKind", "dueAtEpochMillis"])]
)
data class FsrsStateEntity(
    /** `<itemKind>|<itemKey>`. */
    @PrimaryKey val stateKey: String,
    /** `word` (itemKey is the lookupKey), `sentence` (the favoriteKey) or `grammar` (itemKey is the learning item's key; 2.10.0 R3, added only). */
    val itemKind: String,
    val itemKey: String,
    /** `learning`, `review` or `relearning`. */
    val state: String,
    val step: Int?,
    val stability: Double?,
    val difficulty: Double?,
    val dueAtEpochMillis: Long,
    val lastReviewAtEpochMillis: Long?,
    val reps: Int,
    val lapses: Int,
    val migratedFromLegacy: Boolean,
    val updatedAtEpochMillis: Long
)

/** 后台任务队列: temporary; not part of a backup. */
@Entity(
    tableName = "learning_tasks",
    indices = [Index(value = ["dedupeKey"], unique = true)]
)
data class LearningTaskEntity(
    @PrimaryKey val id: String,
    /** `organize`, `quiz_prepare` or `grade`. */
    val kind: String,
    val dedupeKey: String,
    val payloadJson: String,
    /** An automatic task (kept to the daily limit); a manual one is false. */
    val auto: Boolean,
    /** `queued`, `running`, `succeeded`, `failed` or `cancelled`. */
    val state: String,
    val attempts: Int,
    val lastError: String?,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val startedAtEpochMillis: Long?,
    val finishedAtEpochMillis: Long?
)
