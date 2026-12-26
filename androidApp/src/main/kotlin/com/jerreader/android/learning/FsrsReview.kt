package com.jerreader.android.learning

import com.jerreader.android.data.FsrsStateEntity
import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.LearningDao
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.review.Fsrs
import com.jerreader.shared.review.ReviewForecast
import com.jerreader.shared.review.FsrsCard
import com.jerreader.shared.review.FsrsScheduler
import com.jerreader.shared.review.FsrsState
import com.jerreader.shared.review.LegacyReviewConverter
import com.jerreader.shared.review.ReviewGrade as FsrsGrade

/** `fsrs_states` rows and [FsrsCard]s (notes/R3-schema.md 第 8 节). */
internal object FsrsRows {
    const val WORD = "word"
    const val SENTENCE = "sentence"

    /** 语法点 (2.10.0 R3): itemKey is the learning item key. */
    const val GRAMMAR = "grammar"

    fun key(kind: String, itemKey: String) = "$kind|$itemKey"

    fun card(row: FsrsStateEntity) = FsrsCard(
        state = when (row.state) { "review" -> FsrsState.Review; "relearning" -> FsrsState.Relearning; else -> FsrsState.Learning },
        step = row.step, stability = row.stability, difficulty = row.difficulty,
        dueMs = row.dueAtEpochMillis, lastReviewMs = row.lastReviewAtEpochMillis
    )

    fun row(kind: String, itemKey: String, card: FsrsCard, reps: Int, lapses: Int, migrated: Boolean, now: Long) = FsrsStateEntity(
        stateKey = key(kind, itemKey), itemKind = kind, itemKey = itemKey,
        state = when (card.state) { FsrsState.Review -> "review"; FsrsState.Relearning -> "relearning"; FsrsState.Learning -> "learning" },
        step = card.step, stability = card.stability, difficulty = card.difficulty, dueAtEpochMillis = card.dueMs,
        lastReviewAtEpochMillis = card.lastReviewMs, reps = reps, lapses = lapses, migratedFromLegacy = migrated, updatedAtEpochMillis = now
    )

    /** The old ladder record as an FSRS card, or null for one never answered (a new word). */
    fun legacyCard(state: WordReviewState): FsrsCard? =
        LegacyReviewConverter.convert(state.step, state.answers.size, state.answers.lastOrNull()?.at, state.dueAt.takeIf { it > 0L })

    fun unknownCount(state: WordReviewState) = state.answers.count { !it.known }
}

/**
 * 复习调度 on FSRS (2.10.0 R3 第二批; FSRS-6 default parameters, 10-minute learning and relearning step, no fuzz;
 * 不认识 = Again, 模糊 = Hard, 认识 = Good). The FSRS state is the truth for the next due time; the old review record
 * ([WordReviewState], `reviewJson`) is still written with the answer and the same due time, so everything that counts
 * what is due, new or known (今天页, the queue, backups of older shape) keeps reading one thing.
 */
class FsrsReviewService(
    private val dao: LearningAIDao,
    private val scheduler: FsrsScheduler = FsrsScheduler(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun startingCard(itemKind: String, key: String, legacy: WordReviewState): FsrsCard? {
        val stored = if (legacy.answers.isEmpty() && legacy.lastScheduledAt == null) null
            else dao.fsrsState(FsrsRows.key(itemKind, key))
        return stored?.let(FsrsRows::card) ?: FsrsRows.legacyCard(legacy)
    }

    /** Grades one answer; returns the review record to store (the ladder step and answers as before, due time from FSRS). */
    suspend fun grade(itemKind: String, itemKey: String, legacy: WordReviewState, grade: ReviewGrade, now: Long, bookId: String?, forecast: ReviewForecast? = null): WordReviewState {
        val ladder = legacy.grade(grade, now, bookId)
        // A record that was reset (no answers) starts again; otherwise the stored FSRS state, else the old record converted, else a new card.
        val stored = if (legacy.answers.isEmpty() && legacy.lastScheduledAt == null) null else dao.fsrsState(FsrsRows.key(itemKind, itemKey))
        val converted = if (stored == null) FsrsRows.legacyCard(legacy) else null
        val start = stored?.let(FsrsRows::card) ?: converted
        val rating = grade.rating()
        val next = forecast?.answer(rating, now) ?: scheduler.review(start ?: Fsrs.newCard(now), rating, now)
        val reps = (stored?.reps ?: legacy.answers.size) + 1
        val lapses = (stored?.lapses ?: FsrsRows.unknownCount(legacy)) + if (grade == ReviewGrade.UNKNOWN) 1 else 0
        val migrated = stored?.migratedFromLegacy ?: (converted != null)
        dao.upsertFsrsState(FsrsRows.row(itemKind, itemKey, next, reps, lapses, migrated, clock()))
        return ladder.copy(dueAt = next.dueMs, answers = ladder.answers.dropLast(1) + ladder.answers.last().copy(reviewGrade = grade.name, eventId = java.util.UUID.randomUUID().toString()))
    }
}

/**
 * 旧复习记录换算 (once at start-up, safe to run again): every word and saved sentence that was answered before and has no
 * FSRS state yet gets one, converted by [LegacyReviewConverter] (stability = the ladder days, due time unchanged).
 * The old `reviewJson` is left as it is.
 */
class LegacyReviewMigration(
    private val learning: LearningDao,
    private val dao: LearningAIDao,
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun run(): Int {
        val now = clock()
        val rows = ArrayList<FsrsStateEntity>()
        suspend fun consider(kind: String, key: String, reviewJson: String?) {
            val state = WordReviewCodec.decode(reviewJson)
            val card = FsrsRows.legacyCard(state) ?: return
            if (dao.fsrsState(FsrsRows.key(kind, key)) != null) return
            rows += FsrsRows.row(kind, key, card, state.answers.size, FsrsRows.unknownCount(state), migrated = true, now = now)
        }
        learning.allWords().forEach { consider(FsrsRows.WORD, it.lookupKey, it.reviewJson) }
        learning.allTranslationFavorites().forEach { consider(FsrsRows.SENTENCE, it.favoriteKey, it.reviewJson) }
        return dao.insertFsrsStatesIgnoringExisting(rows).count { it >= 0L }
    }
}

internal fun ReviewGrade.rating() = when (this) {
    ReviewGrade.UNKNOWN -> FsrsGrade.Unknown
    ReviewGrade.FUZZY -> FsrsGrade.Fuzzy
    ReviewGrade.KNOWN -> FsrsGrade.Known
}
