package com.jerreader.android.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert

@Entity(tableName = "learning_receipts")
data class LearningReceipt(@PrimaryKey val key: String, val applied: Int, val pending: Int = 0)

@Entity(tableName = "learning_links")
data class LearningLink(@PrimaryKey val key: String, val value: String)

data class LearningAnswer(
    @androidx.room.Embedded val answer: QuizAnswerEntity,
    val type: String, val payloadJson: String, val status: String,
    val bookTitle: String?, val bookId: String?, val locator: String?, val page: Int?, val region: String?
)

data class OpenQuiz(
    val id: String, val scopeJson: String, val status: String, val questionCount: Int,
    val answered: Int, val feedback: Boolean
)

@Dao
interface LearningSessionDao {
    @Query("DELETE FROM word_lookup_records WHERE lookupKey=:key AND isInHistory=0")
    suspend fun undoQuizWord(key: String): Int

    @Query("SELECT * FROM translation_favorites WHERE sourceText=:text AND sourceLanguage=:language")
    suspend fun matchingQuizSentences(text: String, language: String): List<TranslationFavoriteEntity>

    @Query("SELECT `key` FROM learning_links WHERE `key` LIKE 'quizBlocked:%'")
    suspend fun blockedSources(): List<String>

    @Query("SELECT `key` FROM learning_links WHERE `key` LIKE 'quizBlocked:%'")
    fun observeBlockedSources(): kotlinx.coroutines.flow.Flow<List<String>>

    @Query("UPDATE quiz_questions SET payloadJson=:payload WHERE id=:id AND status='removed'")
    suspend fun markReported(id: String, payload: String)

    @Query("""
        SELECT g.id, g.scopeJson, g.status, g.questionCount,
            (SELECT COUNT(*) FROM quiz_questions q WHERE q.setId=g.id AND q.status='answered') AS answered,
            EXISTS(SELECT 1 FROM learning_links l WHERE l.key='feedback:' || g.id) AS feedback
        FROM quiz_sets g WHERE g.status IN ('ready','doing')
        ORDER BY (g.status='doing') DESC, g.createdAtEpochMillis DESC, g.id LIMIT 1
    """)
    fun openQuiz(): kotlinx.coroutines.flow.Flow<OpenQuiz?>

    @Query("DELETE FROM learning_links WHERE `key` LIKE 'cache:%'")
    suspend fun clearCacheLinks()

    @Query("""
        DELETE FROM learning_links WHERE
        ((`key` LIKE 'cache:%' OR `key` LIKE 'returning:%') AND
            (:book IS NULL OR value IN (SELECT sentenceKey FROM read_sentences WHERE bookId=:book))) OR
        (`key` LIKE 'legacy:%' AND
            (:book IS NULL OR substr(`key`,8) IN (SELECT sentenceKey FROM read_sentences WHERE bookId=:book)))
    """)
    suspend fun clearHistoryLinks(book: String?)

    @Query("""
        SELECT a.*, q.type, q.payloadJson, q.status,
            COALESCE(s.bookTitle, e.bookTitle, f.bookTitle) AS bookTitle,
            COALESCE(s.bookId, e.bookId, f.bookId) AS bookId,
            COALESCE(s.locatorJson, e.locatorJson, f.locatorJson) AS locator,
            COALESCE(s.pageIndex, e.pageIndex, f.pageIndex) AS page,
            COALESCE(s.regionJson, e.regionJson, f.regionJson) AS region
        FROM quiz_answers a JOIN quiz_questions q ON q.id=a.questionId AND q.setId=a.setId
        JOIN quiz_sets g ON g.id=q.setId
        LEFT JOIN read_sentences s ON s.sentenceKey=q.sentenceKey
        LEFT JOIN word_encounters e ON e.id=substr(q.sentenceKey,11) AND q.sentenceKey LIKE 'encounter:%'
        LEFT JOIN translation_favorites f ON f.favoriteKey=CASE
            WHEN q.sentenceKey LIKE 'favorite:%' THEN substr(q.sentenceKey,10)
            WHEN q.itemKey LIKE 'sentence|%' THEN substr(q.itemKey,10) END
        WHERE (g.scopeJson != :demoScope AND :resultSet IS NULL) OR g.id = :resultSet
        ORDER BY a.answeredAtEpochMillis, a.id
    """)
    // Only a particular session or result page can read its demo. Notes, history and statistics exclude demos.
    fun answers(demoScope: String, resultSet: String? = null): kotlinx.coroutines.flow.Flow<List<LearningAnswer>>

    @Query("SELECT * FROM quiz_sets WHERE status IN ('doing', 'ready', 'done') AND scopeJson != :demo ORDER BY createdAtEpochMillis DESC")
    fun history(demo: String): kotlinx.coroutines.flow.Flow<List<QuizSetEntity>>

    @Query("UPDATE quiz_answers SET explanationNote=:note WHERE id=:id")
    suspend fun editNote(id: String, note: String?): Int


    @Query("SELECT * FROM translation_cache WHERE serviceNamespace NOT LIKE '%|explain|%' AND providerIdentifier NOT IN ('local-dictionary','demo') AND length(trim(translatedText)) > 0 ORDER BY lastAccessedAtEpochMillis DESC, cacheKey")
    suspend fun translations(): List<TranslationCacheEntity>

    @Query("SELECT * FROM learning_receipts WHERE `key`=:key")
    suspend fun receipt(key: String): LearningReceipt?

    @Query("SELECT * FROM learning_links WHERE `key` LIKE 'memo:%' ORDER BY `key`")
    fun observeCardNotes(): kotlinx.coroutines.flow.Flow<List<LearningLink>>

    @Query("SELECT * FROM learning_links WHERE `key` LIKE 'memo:%'")
    suspend fun cardNotes(): List<LearningLink>

    @Query("UPDATE grammar_notes SET bookId=:target WHERE bookId=:old")
    suspend fun moveGrammarBook(old: String, target: String)

    @Query("UPDATE learning_item_sources SET sentenceKey=:target WHERE sentenceKey=:old")
    suspend fun moveItemSentence(old: String, target: String)

    @Query("UPDATE quiz_questions SET sentenceKey=:target WHERE sentenceKey=:old")
    suspend fun moveQuizSentence(old: String, target: String)

    @Query("UPDATE fsrs_states SET itemKey=:target, stateKey=itemKind||'|'||:target WHERE itemKey=:old AND itemKind IN ('direct','archivedDirect')")
    suspend fun moveDirectSentence(old: String, target: String)

    @Query("UPDATE learning_links SET value=:target WHERE value=:old AND (`key` LIKE 'returning:%' OR `key` LIKE 'cache:%')")
    suspend fun moveLinkedSentence(old: String, target: String)

    @Query("SELECT * FROM learning_receipts WHERE `key` GLOB 'lookup:*' AND applied > 0")
    suspend fun lookupReceipts(): List<LearningReceipt>
    @Query("SELECT * FROM learning_receipts WHERE `key` GLOB 'seen:*' AND applied > 0")
    suspend fun seenReceipts(): List<LearningReceipt>
    @Upsert suspend fun remember(receipt: LearningReceipt)

    @Query("SELECT * FROM fsrs_states WHERE itemKind='direct' ORDER BY updatedAtEpochMillis DESC")
    suspend fun independent(): List<FsrsStateEntity>

    @Query("SELECT s.sentenceKey FROM learning_links l JOIN read_sentences s ON l.`key`='legacy:'||s.sentenceKey WHERE l.value=:favorite ORDER BY s.lastReadAtEpochMillis DESC LIMIT 1")
    suspend fun independentSource(favorite: String): String?

    @Query("UPDATE quiz_sets SET status='doing', finishedAtEpochMillis=NULL WHERE id=:id AND status='done'")
    suspend fun keepFeedbackOpen(id: String)

    @Query("SELECT value FROM learning_links WHERE `key`=:key")
    suspend fun value(key: String): String?

    @Query("SELECT * FROM learning_links WHERE `key` GLOB 'restore/*'")
    suspend fun restoreLinks(): List<LearningLink>

    @Query("""SELECT * FROM learning_links WHERE `key` LIKE 'resume:%' OR `key` LIKE 'paused:%'
        OR `key` LIKE 'legacy:%' OR `key` LIKE 'returning:%' OR `key` LIKE 'pausedWord:%'""")
    suspend fun scheduleLinks(): List<LearningLink>

    // Only retired records with no live row contribute here. A second copy must never count twice.
    @Query("""SELECT * FROM learning_links l WHERE
        (l.`key` LIKE 'paused:%' AND NOT EXISTS
            (SELECT 1 FROM translation_favorites f WHERE f.favoriteKey=substr(l.`key`,8))) OR
        (l.`key` LIKE 'pausedWord:%' AND l.`key` NOT LIKE 'pausedWord:demo|%' AND NOT EXISTS
            (SELECT 1 FROM word_lookup_records w WHERE w.lookupKey=substr(l.`key`,12)))""")
    fun suspendedReviews(): kotlinx.coroutines.flow.Flow<List<LearningLink>>

    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun reserve(link: LearningLink): Long

    @Upsert suspend fun save(link: LearningLink)

    @Query("DELETE FROM word_lookup_records WHERE lookupKey LIKE 'demo|%' AND providerIdentifier='demo'")
    suspend fun clearDemoWords()

    @Query("DELETE FROM fsrs_states WHERE itemKind='word' AND itemKey LIKE 'demo|%'")
    suspend fun clearDemoWordProgress()

    @Query("DELETE FROM learning_links WHERE `key` LIKE 'pausedWord:demo|%'")
    suspend fun clearDemoPauses()

    @Query("DELETE FROM learning_links WHERE `key`=:key")
    suspend fun remove(key: String)
}

// Private text is kept outside all grammar, translation and quiz inputs.
internal data class PersonalCardNote(
    val word: Boolean, val card: String, val title: String, val book: String, val text: String = ""
) {
    val key get() = (if (word) "memo:word:" else "memo:sentence:") + card
    fun json(): org.json.JSONObject = org.json.JSONObject().put("word", word).put("card", card)
        .put("title", title).put("book", book).put("text", text)

    companion object {
        fun decode(obj: org.json.JSONObject): PersonalCardNote? = runCatching {
            PersonalCardNote(obj.getBoolean("word"), obj.getString("card"), obj.getString("title"),
                obj.getString("book"), obj.getString("text"))
        }.getOrNull()?.takeIf { it.text.isNotBlank() && it.card.isNotBlank() && !it.card.startsWith("demo|") }

        fun read(link: LearningLink): PersonalCardNote? = runCatching {
            decode(org.json.JSONObject(link.value))?.takeIf { it.key == link.key }
        }.getOrNull()
    }
}
