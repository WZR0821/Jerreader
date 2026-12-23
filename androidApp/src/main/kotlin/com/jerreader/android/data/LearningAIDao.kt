package com.jerreader.android.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

// A null book ID is a real group. A nullable scalar list can lose that
// group with Room adapters that omit null elements.
data class SentenceBookGroup(val bookId: String?)

/** The tables of Room 12 (2.10.0 R3 地基). Batch 1 reads and writes the sentences, the queue and the backup; the rest of the screens come in batch 2. */
@Dao
interface LearningAIDao {
    @Query("SELECT * FROM translation_cache WHERE serviceNamespace NOT LIKE '%|explain|%' AND providerIdentifier != 'local-dictionary' AND length(trim(translatedText)) > 0 ORDER BY lastAccessedAtEpochMillis DESC, cacheKey LIMIT 500")
    fun practiceCache(): Flow<List<TranslationCacheEntity>>

    @androidx.room.Transaction
    suspend fun submitQuiz(row: QuizAnswerEntity): QuizAnswerEntity {
        val questions = quizQuestionsOfSet(row.setId).filter { it.status != "removed" }
        require(questions.any { it.id == row.questionId } && quizSet(row.setId) != null)
        val existing = quizAnswersOfSet(row.setId)
        existing.firstOrNull { it.questionId == row.questionId }?.let { return it }
        check(insertQuizAnswersIgnoringExisting(listOf(row)).single() >= 0)
        updateQuizQuestionStatus(row.questionId, "answered")
        if (questions.all { q -> q.id == row.questionId || existing.any { it.questionId == q.id } }) {
            updateQuizSetStatus(row.setId, "done", row.answeredAtEpochMillis)
        }
        return row
    }

    @androidx.room.Transaction
    suspend fun reportQuiz(group: String, id: String, now: Long, undo: suspend () -> Unit) {
        val questions = quizQuestionsOfSet(group).filter { it.status != "removed" }
        if (questions.none { it.id == id }) return
        updateQuizQuestionStatus(id, "removed")
        updateQuestionCount(group, questions.size - 1)
        undo()
        val answered = quizAnswersOfSet(group).map { it.questionId }.toSet()
        if (questions.all { it.id == id || it.id in answered }) updateQuizSetStatus(group, "done", now)
    }

    @Query("DELETE FROM fsrs_states WHERE stateKey = :key")
    suspend fun forgetReviewState(key: String)

    @Query("SELECT * FROM read_sentences WHERE sentenceKey IN (SELECT sentenceKey FROM read_sentences WHERE translatedText != '' ORDER BY lastReadAtEpochMillis DESC, id LIMIT 5000) OR sentenceKey IN (SELECT itemKey FROM fsrs_states WHERE itemKind='direct') ORDER BY lastReadAtEpochMillis DESC, id")
    fun recentTranslations(): Flow<List<ReadSentenceEntity>>

    @Query("SELECT * FROM read_sentences WHERE bookId = :id AND origin != 'page' AND providerIdentifier != 'demo' " +
        "AND sourceText != '' AND translatedText != '' ORDER BY lastReadAtEpochMillis DESC, sentenceKey LIMIT 1")
    fun deskLine(id: String): Flow<ReadSentenceEntity?>

    @Query("SELECT * FROM fsrs_states WHERE itemKind = 'direct'")
    fun directStates(): Flow<List<FsrsStateEntity>>

    @Query("SELECT COUNT(*) FROM fsrs_states s INNER JOIN read_sentences r ON r.sentenceKey=s.itemKey WHERE s.itemKind='direct' AND s.dueAtEpochMillis <= :now")
    suspend fun dueDirectCount(now: Long): Int

    // 读过的句子

    @Query("SELECT * FROM read_sentences WHERE sentenceKey = :key LIMIT 1")
    suspend fun sentenceByKey(key: String): ReadSentenceEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSentenceIgnoringExisting(row: ReadSentenceEntity): Long

    @Query(
        "UPDATE read_sentences SET seenCount = seenCount + 1, lastReadAtEpochMillis = :at, " +
            "translatedText = :translatedText, providerIdentifier = :provider WHERE sentenceKey = :key"
    )
    suspend fun countSentenceSeen(key: String, at: Long, translatedText: String, provider: String): Int

    @Query("SELECT * FROM read_sentences")
    suspend fun allSentences(): List<ReadSentenceEntity>

    @Query("SELECT COUNT(*) FROM read_sentences")
    suspend fun sentenceCount(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSentencesIgnoringExisting(rows: List<ReadSentenceEntity>): List<Long>

    @Update
    suspend fun updateSentences(rows: List<ReadSentenceEntity>)

    // 读过的句子: 整理取材、上限清理（2.10.0 第二批）

    @Query(
        "SELECT * FROM read_sentences WHERE organizedAtEpochMillis IS NULL AND origin != 'page' AND providerIdentifier != 'demo' AND (:bookId IS NULL OR bookId = :bookId) " +
            "AND firstReadAtEpochMillis < :before ORDER BY firstReadAtEpochMillis, id LIMIT :limit"
    )
    suspend fun unorganizedSentences(bookId: String?, before: Long, limit: Int): List<ReadSentenceEntity>

    @Query(
        "SELECT COUNT(*) FROM read_sentences WHERE organizedAtEpochMillis IS NULL AND origin != 'page' AND providerIdentifier != 'demo' AND (:bookId IS NULL OR bookId = :bookId) " +
            "AND firstReadAtEpochMillis < :before"
    )
    suspend fun unorganizedSentenceCount(bookId: String?, before: Long): Int

    @Query("UPDATE read_sentences SET organizedAtEpochMillis = :at WHERE sentenceKey IN (:keys)")
    suspend fun markSentencesOrganized(keys: List<String>, at: Long): Int

    @Query("SELECT * FROM read_sentences WHERE sentenceKey IN (:keys)")
    suspend fun sentencesByKeys(keys: List<String>): List<ReadSentenceEntity>

    @Query("SELECT DISTINCT bookId FROM read_sentences")
    suspend fun sentenceBookGroups(): List<SentenceBookGroup>

    suspend fun sentenceBookIds(): List<String?> = sentenceBookGroups().map { it.bookId }

    @Query("SELECT COUNT(*) FROM read_sentences WHERE (bookId = :bookId OR (:bookId IS NULL AND bookId IS NULL))")
    suspend fun sentenceCountOfBook(bookId: String?): Int

    @Query(
        "SELECT sentenceKey FROM read_sentences WHERE (bookId = :bookId OR (:bookId IS NULL AND bookId IS NULL)) " +
            "AND sentenceKey NOT IN (SELECT sentenceKey FROM learning_item_sources) " +
            "AND sentenceKey NOT IN (SELECT sentenceKey FROM quiz_questions WHERE sentenceKey IS NOT NULL) " +
            "AND sentenceKey NOT IN (SELECT itemKey FROM fsrs_states WHERE itemKind = 'direct') " +
            "AND NOT EXISTS (SELECT 1 FROM translation_favorites f WHERE f.sourceText = read_sentences.sourceText AND f.bookId IS read_sentences.bookId) " +
            "ORDER BY lastReadAtEpochMillis ASC, id LIMIT :limit"
    )
    suspend fun oldestUnreferencedSentenceKeys(bookId: String?, limit: Int): List<String>

    @Query("DELETE FROM read_sentences WHERE sentenceKey IN (:keys)")
    suspend fun deleteSentencesByKeys(keys: List<String>): Int

    @Query("DELETE FROM read_sentences WHERE (bookId = :bookId OR (:bookId IS NULL AND bookId IS NULL))")
    suspend fun deleteSentencesOfBook(bookId: String?): Int

    @Query("DELETE FROM fsrs_states WHERE itemKind IN ('direct','archivedDirect') AND (:book IS NULL OR itemKey IN (SELECT sentenceKey FROM read_sentences WHERE bookId = :book))")
    suspend fun deleteDirectSchedules(book: String?)

    @Query("DELETE FROM read_sentences")
    suspend fun deleteAllSentences(): Int

    // 整理结果

    @Query("SELECT * FROM learning_items")
    suspend fun allItems(): List<LearningItemEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItemsIgnoringExisting(rows: List<LearningItemEntity>): List<Long>

    @Query("SELECT * FROM learning_items WHERE itemKey = :key LIMIT 1")
    suspend fun itemByKey(key: String): LearningItemEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItemIgnoringExisting(row: LearningItemEntity): Long

    @Update
    suspend fun updateItem(row: LearningItemEntity): Int

    @Query("SELECT * FROM learning_items WHERE status = :status ORDER BY updatedAtEpochMillis, id")
    suspend fun itemsByStatus(status: String): List<LearningItemEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItemSourceIgnoringExisting(row: LearningItemSourceEntity): Long

    @Query("SELECT * FROM learning_item_sources WHERE itemKey = :key ORDER BY createdAtEpochMillis, id")
    suspend fun sourcesOf(key: String): List<LearningItemSourceEntity>

    @Query("SELECT * FROM grammar_level_cache WHERE grammarKey = :key LIMIT 1")
    suspend fun grammarLevel(key: String): GrammarLevelCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGrammarLevel(row: GrammarLevelCacheEntity)

    @Query("SELECT questionHash FROM quiz_questions WHERE status = 'removed'")
    suspend fun removedQuestionHashes(): List<String>

    @Query("SELECT COUNT(*) FROM quiz_sets WHERE status IN ('preparing', 'doing', 'ready') AND createdAtEpochMillis >= :since")
    suspend fun openPreparedSetCount(since: Long): Int

    @Query("SELECT * FROM learning_item_sources")
    suspend fun allItemSources(): List<LearningItemSourceEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItemSourcesIgnoringExisting(rows: List<LearningItemSourceEntity>): List<Long>

    @Query("SELECT * FROM grammar_level_cache")
    suspend fun allGrammarLevels(): List<GrammarLevelCacheEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGrammarLevelsIgnoringExisting(rows: List<GrammarLevelCacheEntity>): List<Long>

    // 出题与作答

    @Query("SELECT * FROM quiz_sets")
    suspend fun allQuizSets(): List<QuizSetEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertQuizSetsIgnoringExisting(rows: List<QuizSetEntity>): List<Long>

    @Query("SELECT * FROM quiz_questions")
    suspend fun allQuizQuestions(): List<QuizQuestionEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertQuizQuestionsIgnoringExisting(rows: List<QuizQuestionEntity>): List<Long>

    @Query("SELECT * FROM quiz_answers")
    suspend fun allQuizAnswers(): List<QuizAnswerEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertQuizAnswersIgnoringExisting(rows: List<QuizAnswerEntity>): List<Long>

    // FSRS 状态

    @Query("SELECT * FROM fsrs_states")
    suspend fun allFsrsStates(): List<FsrsStateEntity>

    @Query("SELECT * FROM fsrs_states WHERE stateKey = :key LIMIT 1")
    suspend fun fsrsState(key: String): FsrsStateEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFsrsStatesIgnoringExisting(rows: List<FsrsStateEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFsrsState(row: FsrsStateEntity)

    // 后台任务队列

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTaskIgnoringExisting(row: LearningTaskEntity): Long

    @Query("SELECT * FROM learning_tasks WHERE id = :id LIMIT 1")
    suspend fun task(id: String): LearningTaskEntity?

    @Query("SELECT * FROM learning_tasks WHERE dedupeKey = :key LIMIT 1")
    suspend fun taskByDedupeKey(key: String): LearningTaskEntity?

    @Query("SELECT * FROM learning_tasks ORDER BY createdAtEpochMillis, id")
    suspend fun allTasks(): List<LearningTaskEntity>

    @Update
    suspend fun updateTask(row: LearningTaskEntity): Int

    @Query("DELETE FROM learning_tasks WHERE state IN ('succeeded', 'cancelled') AND updatedAtEpochMillis < :before")
    suspend fun pruneFinishedTasks(before: Long): Int

    // 界面批 (2.10.0 R3): the confirmation card, the quiz page and the notebook's source filter. Queries only; no table changes.

    @Query("SELECT * FROM learning_items WHERE status = :status ORDER BY updatedAtEpochMillis DESC, id")
    fun observeItemsByStatus(status: String): Flow<List<LearningItemEntity>>

    @Query("SELECT * FROM learning_items")
    fun observeAllItems(): Flow<List<LearningItemEntity>>

    @Query("SELECT * FROM learning_items WHERE itemKey IN (:keys)")
    suspend fun itemsByKeys(keys: List<String>): List<LearningItemEntity>

    @Query("SELECT * FROM quiz_sets WHERE id = :id LIMIT 1")
    suspend fun quizSet(id: String): QuizSetEntity?

    @Query("SELECT * FROM quiz_questions WHERE setId = :setId ORDER BY position")
    suspend fun quizQuestionsOfSet(setId: String): List<QuizQuestionEntity>

    @Query("SELECT * FROM quiz_answers WHERE setId = :setId ORDER BY answeredAtEpochMillis, id")
    suspend fun quizAnswersOfSet(setId: String): List<QuizAnswerEntity>

    /** The set prepared ahead for today's recommendation that nobody finished, newest first. */
    @Query("SELECT * FROM quiz_sets WHERE status IN ('ready', 'doing') AND createdAtEpochMillis >= :since ORDER BY (status='doing') DESC, createdAtEpochMillis DESC LIMIT 1")
    suspend fun preparedSetSince(since: Long): QuizSetEntity?

    // Clearing a demo can remove the prepared set without changing the suggested-item count.
    @Query("SELECT EXISTS(SELECT 1 FROM quiz_sets WHERE status IN ('ready', 'doing') AND createdAtEpochMillis >= :since)")
    fun observePreparedSetAvailable(since: Long): Flow<Boolean>

    /** The set a tap on 出题 made (not prepared ahead) since [since]. */
    @Query("SELECT * FROM quiz_sets WHERE prepared = 0 AND status IN ('ready', 'doing') AND createdAtEpochMillis >= :since ORDER BY createdAtEpochMillis DESC LIMIT 1")
    suspend fun manualSetSince(since: Long): QuizSetEntity?

    @Query("UPDATE quiz_sets SET questionCount = :count WHERE id = :id")
    suspend fun updateQuestionCount(id: String, count: Int)

    @Query("UPDATE quiz_sets SET status = :status, finishedAtEpochMillis = :finishedAt WHERE id = :id")
    suspend fun updateQuizSetStatus(id: String, status: String, finishedAt: Long?)

    @Query("UPDATE quiz_questions SET status = :status WHERE id = :id")
    suspend fun updateQuizQuestionStatus(id: String, status: String)

    @Query("UPDATE quiz_answers SET explanationText = :text, explanationNote = COALESCE(explanationNote, :note) WHERE id = :id AND questionId IN (SELECT id FROM quiz_questions WHERE status = 'answered')")
    suspend fun updateAnswerExplanation(id: String, text: String?, note: String?): Int

    // 第一组补齐 (2.10.0 R3): the word window's 中日同形异义 mark, the demo and the 语法点库. Queries only; no table changes.

    /** Whether the 整理 item of a notebook word says 中日同形异义 (null: no item has this lookup key). */
    @Query("SELECT isHomograph FROM learning_items WHERE lookupKey = :lookupKey LIMIT 1")
    suspend fun isHomographByLookupKey(lookupKey: String): Boolean?

    @Query("SELECT COUNT(*) FROM learning_items")
    suspend fun itemCount(): Int

    @Query("SELECT COUNT(*) FROM read_sentences WHERE providerIdentifier = 'demo'")
    suspend fun demoSentenceCount(): Int

    @Query("DELETE FROM learning_item_sources WHERE id = :id")
    suspend fun deleteSourceById(id: String): Int

    @Query("SELECT * FROM learning_item_sources WHERE sentenceKey = :key")
    suspend fun sourcesForSentence(key: String): List<LearningItemSourceEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM quiz_questions WHERE itemKey = :key AND setId NOT IN " +
        "(SELECT id FROM quiz_sets WHERE scopeJson = :demoScope))")
    suspend fun itemUsedOutsideDemo(key: String, demoScope: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM quiz_questions WHERE sentenceKey = :key AND setId NOT IN " +
        "(SELECT id FROM quiz_sets WHERE scopeJson = :demoScope))")
    suspend fun sentenceUsedOutsideDemo(key: String, demoScope: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM word_lookup_records WHERE lookupKey = :lookup AND isFavorite = 1)")
    suspend fun isFavoriteWord(lookup: String): Boolean

    @Query("DELETE FROM learning_items WHERE itemKey IN (:keys)")
    suspend fun deleteItemsByKeys(keys: List<String>): Int

    @Query("SELECT id FROM quiz_sets WHERE scopeJson = :scope")
    suspend fun quizSetIdsByScope(scope: String): List<String>

    @Query("DELETE FROM quiz_answers WHERE setId = :setId")
    suspend fun deleteQuizAnswersOfSet(setId: String): Int

    @Query("DELETE FROM quiz_questions WHERE setId = :setId")
    suspend fun deleteQuizQuestionsOfSet(setId: String): Int

    @Query("DELETE FROM quiz_sets WHERE id = :setId")
    suspend fun deleteQuizSet(setId: String): Int

    /** 语法点库: the grammar points the reader accepted, by name. */
    @Query("SELECT * FROM learning_items WHERE kind = 'grammar' AND status = 'accepted' ORDER BY canonical")
    fun observeAcceptedGrammar(): Flow<List<LearningItemEntity>>
}
