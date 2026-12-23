package com.jerreader.android.learning

import com.jerreader.android.data.FsrsStateEntity
import com.jerreader.android.data.GrammarLevelCacheEntity
import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.LearningTaskEntity
import com.jerreader.android.data.QuizAnswerEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.data.SentenceBookGroup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** The Room 12 tables in memory, with the unique keys the schema has (an insert that finds one answers -1). */
internal class FakeLearningAIDao : LearningAIDao {
    val sentences = LinkedHashMap<String, ReadSentenceEntity>()
    val items = LinkedHashMap<String, LearningItemEntity>()
    val itemSources = LinkedHashMap<String, LearningItemSourceEntity>()
    val grammarLevels = LinkedHashMap<String, GrammarLevelCacheEntity>()
    val quizSets = LinkedHashMap<String, QuizSetEntity>()
    val quizQuestions = LinkedHashMap<String, QuizQuestionEntity>()
    val quizAnswers = LinkedHashMap<String, QuizAnswerEntity>()
    val fsrs = LinkedHashMap<String, FsrsStateEntity>()
    val tasks = LinkedHashMap<String, LearningTaskEntity>()

    override suspend fun sentenceByKey(key: String) = sentences.values.firstOrNull { it.sentenceKey == key }

    override suspend fun insertSentenceIgnoringExisting(row: ReadSentenceEntity): Long {
        if (sentences.containsKey(row.id) || sentences.values.any { it.sentenceKey == row.sentenceKey }) return -1L
        sentences[row.id] = row
        return sentences.size.toLong()
    }

    override suspend fun countSentenceSeen(key: String, at: Long, translatedText: String, provider: String): Int {
        val row = sentenceByKey(key) ?: return 0
        sentences[row.id] = row.copy(
            seenCount = row.seenCount + 1, lastReadAtEpochMillis = at, translatedText = translatedText, providerIdentifier = provider
        )
        return 1
    }

    override suspend fun allSentences() = sentences.values.toList()
    override suspend fun sentenceCount() = sentences.size

    override suspend fun insertSentencesIgnoringExisting(rows: List<ReadSentenceEntity>) = rows.map { insertSentenceIgnoringExisting(it) }

    override suspend fun updateSentences(rows: List<ReadSentenceEntity>) {
        rows.forEach { sentences[it.id] = it }
    }

    override suspend fun allItems() = items.values.toList()

    override suspend fun insertItemsIgnoringExisting(rows: List<LearningItemEntity>) = rows.map { row ->
        if (items.containsKey(row.id) || items.values.any { it.itemKey == row.itemKey }) -1L else { items[row.id] = row; 1L }
    }

    override suspend fun allItemSources() = itemSources.values.toList()

    override suspend fun insertItemSourcesIgnoringExisting(rows: List<LearningItemSourceEntity>) = rows.map { row ->
        if (itemSources.containsKey(row.id) || itemSources.values.any { it.itemKey == row.itemKey && it.sentenceKey == row.sentenceKey }) -1L
        else { itemSources[row.id] = row; 1L }
    }

    override suspend fun allGrammarLevels() = grammarLevels.values.toList()

    override suspend fun insertGrammarLevelsIgnoringExisting(rows: List<GrammarLevelCacheEntity>) = rows.map { row ->
        if (grammarLevels.containsKey(row.grammarKey)) -1L else { grammarLevels[row.grammarKey] = row; 1L }
    }

    override suspend fun allQuizSets() = quizSets.values.toList()

    override suspend fun insertQuizSetsIgnoringExisting(rows: List<QuizSetEntity>) = rows.map { row ->
        if (quizSets.containsKey(row.id)) -1L else { quizSets[row.id] = row; 1L }
    }

    override suspend fun allQuizQuestions() = quizQuestions.values.toList()

    override suspend fun insertQuizQuestionsIgnoringExisting(rows: List<QuizQuestionEntity>) = rows.map { row ->
        if (quizQuestions.containsKey(row.id)) -1L else { quizQuestions[row.id] = row; 1L }
    }

    override suspend fun allQuizAnswers() = quizAnswers.values.toList()

    override suspend fun insertQuizAnswersIgnoringExisting(rows: List<QuizAnswerEntity>) = rows.map { row ->
        if (quizAnswers.containsKey(row.id)) -1L else { quizAnswers[row.id] = row; 1L }
    }

    override suspend fun allFsrsStates() = fsrs.values.toList()
    override suspend fun fsrsState(key: String) = fsrs[key]

    override suspend fun insertFsrsStatesIgnoringExisting(rows: List<FsrsStateEntity>) = rows.map { row ->
        if (fsrs.containsKey(row.stateKey)) -1L else { fsrs[row.stateKey] = row; 1L }
    }

    override suspend fun upsertFsrsState(row: FsrsStateEntity) {
        fsrs[row.stateKey] = row
    }

    override suspend fun insertTaskIgnoringExisting(row: LearningTaskEntity): Long {
        if (tasks.containsKey(row.id) || tasks.values.any { it.dedupeKey == row.dedupeKey }) return -1L
        tasks[row.id] = row
        return 1L
    }

    override suspend fun task(id: String) = tasks[id]
    override suspend fun taskByDedupeKey(key: String) = tasks.values.firstOrNull { it.dedupeKey == key }
    override suspend fun allTasks() = tasks.values.sortedWith(compareBy({ it.createdAtEpochMillis }, { it.id }))

    override suspend fun updateTask(row: LearningTaskEntity): Int {
        if (!tasks.containsKey(row.id)) return 0
        tasks[row.id] = row
        return 1
    }

    override suspend fun pruneFinishedTasks(before: Long): Int {
        val gone = tasks.values.filter { (it.state == "succeeded" || it.state == "cancelled") && it.updatedAtEpochMillis < before }
        gone.forEach { tasks.remove(it.id) }
        return gone.size
    }

    // 第二批
    override suspend fun unorganizedSentences(bookId: String?, before: Long, limit: Int) = sentences.values
        .filter { it.organizedAtEpochMillis == null && (bookId == null || it.bookId == bookId) && it.firstReadAtEpochMillis < before }
        .sortedWith(compareBy({ it.firstReadAtEpochMillis }, { it.id })).take(limit)

    override suspend fun unorganizedSentenceCount(bookId: String?, before: Long) = unorganizedSentences(bookId, before, Int.MAX_VALUE).size

    override suspend fun markSentencesOrganized(keys: List<String>, at: Long): Int {
        var n = 0
        sentences.values.filter { it.sentenceKey in keys }.forEach { sentences[it.id] = it.copy(organizedAtEpochMillis = at); n++ }
        return n
    }

    override suspend fun sentencesByKeys(keys: List<String>) = sentences.values.filter { it.sentenceKey in keys }
    override suspend fun sentenceBookGroups() = sentences.values.map { SentenceBookGroup(it.bookId) }.distinct()
    override suspend fun sentenceCountOfBook(bookId: String?) = sentences.values.count { it.bookId == bookId }

    override suspend fun oldestUnreferencedSentenceKeys(bookId: String?, limit: Int) = sentences.values
        .filter { it.bookId == bookId && itemSources.values.none { s -> s.sentenceKey == it.sentenceKey } }
        .sortedWith(compareBy({ it.lastReadAtEpochMillis }, { it.id })).take(limit).map { it.sentenceKey }

    override suspend fun deleteSentencesByKeys(keys: List<String>): Int {
        val gone = sentences.values.filter { it.sentenceKey in keys }
        gone.forEach { sentences.remove(it.id) }
        return gone.size
    }

    override suspend fun deleteSentencesOfBook(bookId: String?): Int {
        val gone = sentences.values.filter { it.bookId == bookId }
        gone.forEach { sentences.remove(it.id) }
        return gone.size
    }

    override suspend fun deleteDirectSchedules(book: String?) {
        val keys = sentences.values.filter { it.bookId == book }.map { it.sentenceKey }.toSet()
        fsrs.values.removeAll { it.itemKind == "direct" && (book == null || it.itemKey in keys) }
    }

    override suspend fun deleteAllSentences(): Int = sentences.size.also { sentences.clear() }
    override suspend fun itemByKey(key: String) = items.values.firstOrNull { it.itemKey == key }

    override suspend fun insertItemIgnoringExisting(row: LearningItemEntity) = insertItemsIgnoringExisting(listOf(row)).first()

    override suspend fun updateItem(row: LearningItemEntity): Int {
        if (!items.containsKey(row.id)) return 0
        items[row.id] = row
        return 1
    }

    override suspend fun itemsByStatus(status: String) = items.values.filter { it.status == status }
        .sortedWith(compareBy({ it.updatedAtEpochMillis }, { it.id }))

    override suspend fun insertItemSourceIgnoringExisting(row: LearningItemSourceEntity) = insertItemSourcesIgnoringExisting(listOf(row)).first()

    override suspend fun sourcesOf(key: String) = itemSources.values.filter { it.itemKey == key }
        .sortedWith(compareBy({ it.createdAtEpochMillis }, { it.id }))

    override suspend fun grammarLevel(key: String) = grammarLevels[key]

    override suspend fun upsertGrammarLevel(row: GrammarLevelCacheEntity) {
        grammarLevels[row.grammarKey] = row
    }

    override suspend fun removedQuestionHashes() = quizQuestions.values.filter { it.status == "removed" }.map { it.questionHash }

    override suspend fun openPreparedSetCount(since: Long) =
        quizSets.values.count { it.prepared && it.status in listOf("preparing", "ready") && it.createdAtEpochMillis >= since }

    override fun observeItemsByStatus(status: String): Flow<List<LearningItemEntity>> =
        flowOf(items.values.filter { it.status == status }.sortedByDescending { it.updatedAtEpochMillis })

    override fun observeAllItems(): Flow<List<LearningItemEntity>> = flowOf(items.values.toList())
    override suspend fun itemsByKeys(keys: List<String>) = items.values.filter { it.itemKey in keys }
    override suspend fun quizSet(id: String) = quizSets.values.firstOrNull { it.id == id }
    override suspend fun quizQuestionsOfSet(setId: String) = quizQuestions.values.filter { it.setId == setId }.sortedBy { it.position }
    override suspend fun quizAnswersOfSet(setId: String) = quizAnswers.values.filter { it.setId == setId }.sortedBy { it.answeredAtEpochMillis }

    override suspend fun preparedSetSince(since: Long) = quizSets.values
        .filter { it.prepared && it.status in listOf("ready", "doing") && it.createdAtEpochMillis >= since }.maxByOrNull { it.createdAtEpochMillis }

    override fun observePreparedSetAvailable(since: Long) = flowOf(quizSets.values.any {
        it.prepared && it.status in listOf("ready", "doing") && it.createdAtEpochMillis >= since
    })

    override suspend fun manualSetSince(since: Long) = quizSets.values
        .filter { !it.prepared && it.status in listOf("ready", "doing") && it.createdAtEpochMillis >= since }.maxByOrNull { it.createdAtEpochMillis }

    override suspend fun updateQuestionCount(id: String, count: Int) {
        quizSets[id]?.let { quizSets[id] = it.copy(questionCount = count) }
    }

    override suspend fun updateQuizSetStatus(id: String, status: String, finishedAt: Long?) {
        quizSets[id]?.let { quizSets[id] = it.copy(status = status, finishedAtEpochMillis = finishedAt) }
    }

    override suspend fun updateQuizQuestionStatus(id: String, status: String) {
        quizQuestions[id]?.let { quizQuestions[id] = it.copy(status = status) }
    }

    override suspend fun updateAnswerExplanation(id: String, text: String?, note: String?): Int {
        val answer = quizAnswers[id] ?: return 0
        quizAnswers[id] = answer.copy(explanationText = text, explanationNote = note)
        return 1
    }
    override suspend fun forgetReviewState(key: String) { fsrs.remove(key) }
    override suspend fun dueDirectCount(now: Long) = 0
    override fun practiceCache() = flowOf(emptyList<com.jerreader.android.data.TranslationCacheEntity>())
    override fun recentTranslations() = flowOf(sentences.values.toList())
    override fun deskLine(id: String) = flowOf(sentences.values.asSequence()
        .filter { it.bookId == id && it.origin != "page" && it.providerIdentifier != "demo" &&
            it.sourceText.isNotEmpty() && it.translatedText.isNotEmpty() }
        .minWithOrNull(compareByDescending<ReadSentenceEntity> { it.lastReadAtEpochMillis }.thenBy { it.sentenceKey }))
    override fun directStates() = flowOf(fsrs.values.filter { it.itemKind == "direct" })

    override suspend fun isHomographByLookupKey(lookupKey: String) = items.values.firstOrNull { it.lookupKey == lookupKey }?.isHomograph
    override suspend fun itemCount() = items.size
    override suspend fun demoSentenceCount() = sentences.values.count { it.providerIdentifier == "demo" }

    override suspend fun deleteSourceById(id: String) = if (itemSources.remove(id) != null) 1 else 0
    override suspend fun sourcesForSentence(key: String) = itemSources.values.filter { it.sentenceKey == key }
    override suspend fun itemUsedOutsideDemo(key: String, demoScope: String) =
        quizQuestions.values.any { it.itemKey == key && quizSets[it.setId]?.scopeJson != demoScope }
    override suspend fun sentenceUsedOutsideDemo(key: String, demoScope: String) =
        quizQuestions.values.any { it.sentenceKey == key && quizSets[it.setId]?.scopeJson != demoScope }
    override suspend fun isFavoriteWord(lookup: String) = false

    override suspend fun deleteItemsByKeys(keys: List<String>): Int {
        val gone = items.values.filter { it.itemKey in keys }
        gone.forEach { items.remove(it.id) }
        return gone.size
    }

    override suspend fun quizSetIdsByScope(scope: String) = quizSets.values.filter { it.scopeJson == scope }.map { it.id }
    override suspend fun deleteQuizAnswersOfSet(setId: String) = quizAnswers.values.filter { it.setId == setId }.also { gone -> gone.forEach { quizAnswers.remove(it.id) } }.size
    override suspend fun deleteQuizQuestionsOfSet(setId: String) = quizQuestions.values.filter { it.setId == setId }.also { gone -> gone.forEach { quizQuestions.remove(it.id) } }.size
    override suspend fun deleteQuizSet(setId: String) = if (quizSets.remove(setId) != null) 1 else 0

    override fun observeAcceptedGrammar(): Flow<List<LearningItemEntity>> =
        flowOf(items.values.filter { it.kind == "grammar" && it.status == "accepted" }.sortedBy { it.canonical })
}
