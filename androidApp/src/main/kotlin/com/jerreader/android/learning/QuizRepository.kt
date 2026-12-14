package com.jerreader.android.learning

import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.QuizAnswerEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.translation.StructuredAIPort
import com.jerreader.android.translation.StructuredModelChoice
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.ReaderPracticeRules
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.review.Fsrs
import com.jerreader.shared.review.FsrsScheduler
import com.jerreader.shared.review.ReviewGrade as FsrsGrade
import com.jerreader.shared.translation.AIFeature
import java.util.UUID

/** A set opened for doing: the questions still to answer come first in their order. */
data class QuizSession(val set: QuizSetEntity, val questions: List<QuizQuestionEntity>, val answered: Set<String>)

/** 讲题 prompt (one question, plain text, short: the reader asked for it, so it costs a little). */
object QuizExplainPrompt {
    const val MAX_OUTPUT_TOKENS = 450
    const val SYSTEM = "你是语言老师。用中文三句内讲清这题为什么选这个；最后一行写一个好记的抓手，以“记：”开头。"
    fun user(prompt: String, sentence: String?, correct: String, chosen: String): String =
        buildString {
            append("题：").append(prompt)
            if (!sentence.isNullOrBlank()) append("\n句：").append(sentence)
            append("\n正确：").append(correct)
            append("\n我选：").append(chosen)
        }
}

/**
 * 做题 (2.10.0 R3 界面批): opens a set, writes each answer (`quiz_answers`) and enters it into the review: 答对＝认识，
 * 答错＝不认识，看了提示＝模糊. A word goes through [LearningRecordRepository.gradeWord] (FSRS and the old record), a grammar
 * point through an FSRS state of its own (itemKind `grammar`, itemKey = the learning item key). 题有问题 marks the
 * question `removed`, so the same stem is not made again (the hash is kept).
 */
class QuizRepository(
    private val dao: LearningAIDao,
    private val records: LearningRecordRepository,
    private val actions: LearningItemActions,
    private val scheduler: FsrsScheduler = FsrsScheduler(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun open(setId: String): QuizSession? {
        val set = dao.quizSet(setId) ?: return null
        val questions = dao.quizQuestionsOfSet(setId).filter { it.status != "removed" }
        val answered = dao.quizAnswersOfSet(setId).map { it.questionId }.toSet()
        if (set.status == "ready") dao.updateQuizSetStatus(setId, "doing", null)
        return QuizSession(set, questions, answered)
    }

    suspend fun answer(
        question: QuizQuestionEntity,
        correct: Boolean,
        usedHint: Boolean,
        chosen: String,
        elapsedMs: Int?
    ): QuizAnswerEntity {
        val now = clock()
        val grade = QuizResultRules.grade(correct, usedHint)
        val row = QuizAnswerEntity(
            id = UUID.randomUUID().toString().lowercase(), questionId = question.id, setId = question.setId, answeredAtEpochMillis = now,
            correct = correct, usedHint = usedHint, grade = grade, chosenJson = org.json.JSONObject.quote(chosen), elapsedMs = elapsedMs,
            explanationText = null, explanationNote = null
        )
        return dao.submitQuiz(row) { enterIntoReview(question.itemKey, grade, now, row.id) }
    }

    private suspend fun enterIntoReview(itemKey: String?, grade: String, now: Long, answerId: String) {
        val item = itemKey?.let { dao.itemByKey(it) } ?: return
        val review = when (grade) { "known" -> ReviewGrade.KNOWN; "fuzzy" -> ReviewGrade.FUZZY; else -> ReviewGrade.UNKNOWN }
        if (item.kind == "word") {
            val lookupKey = actions.ensureLookup(item) ?: return
            val state = checkNotNull(records.gradeWord(lookupKey, review, now))
            records.saveReview(lookupKey, state.copy(answers = state.answers.dropLast(1) +
                state.answers.last().copy(quizAnswerId = answerId, reviewGrade = review.name)))
        } else {
            val key = FsrsRows.key(GRAMMAR_KIND, item.itemKey)
            val stored = dao.fsrsState(key)
            val card = stored?.let(FsrsRows::card) ?: Fsrs.newCard(now)
            val next = scheduler.review(card, when (review) { ReviewGrade.KNOWN -> FsrsGrade.Known; ReviewGrade.FUZZY -> FsrsGrade.Fuzzy; else -> FsrsGrade.Unknown }, now)
            dao.upsertFsrsState(
                FsrsRows.row(
                    GRAMMAR_KIND, item.itemKey, next, (stored?.reps ?: 0) + 1,
                    (stored?.lapses ?: 0) + if (review == ReviewGrade.UNKNOWN) 1 else 0, stored?.migratedFromLegacy ?: false, now
                )
            )
        }
    }

    /** 题有问题: gone from the set now, and its stem is not made again. */
    suspend fun remove(question: QuizQuestionEntity) = dao.reportQuiz(question.setId, question.id, clock()) {
        val item = question.itemKey?.let { dao.itemByKey(it) } ?: return@reportQuiz
        val removed = dao.quizAnswersOfSet(question.setId).filter { it.questionId == question.id }
        if (removed.isEmpty()) return@reportQuiz
        if (item.kind == "word") {
            val key = item.lookupKey ?: return@reportQuiz
            val old = WordReviewCodec.decode(records.lookupRecord(key)?.reviewJson)
            val ids = removed.map { it.id }.toSet()
            if (old.answers.none { it.quizAnswerId in ids } || old.answers.any { it.reviewGrade == null }) return@reportQuiz
            var replay = WordReviewState()
            dao.forgetReviewState(FsrsRows.key(FsrsRows.WORD, key))
            val service = FsrsReviewService(dao)
            for (event in old.answers.filterNot { it.quizAnswerId in ids }) {
                replay = service.grade(FsrsRows.WORD, key, replay, ReviewGrade.valueOf(checkNotNull(event.reviewGrade)), event.at, event.bookId)
                replay = replay.copy(answers = replay.answers.dropLast(1) + event)
            }
            records.saveReview(key, replay.copy(paused = old.paused, mark = old.mark))
        } else {
            val stateKey = FsrsRows.key(GRAMMAR_KIND, item.itemKey)
            val valid = dao.allQuizQuestions().filter { it.status != "removed" && it.itemKey == item.itemKey }.map { it.id }.toSet()
            val kept = dao.allQuizAnswers().filter { it.questionId in valid }.sortedBy { it.answeredAtEpochMillis }
            if (dao.fsrsState(stateKey)?.reps == kept.size + removed.size) {
                dao.forgetReviewState(stateKey)
                for (event in kept) enterIntoReview(item.itemKey, event.grade, event.answeredAtEpochMillis, event.id)
            }
        }
    }

    suspend fun finish(setId: String): QuizSetResult {
        val questions = dao.quizQuestionsOfSet(setId).filter { it.status != "removed" }
        val byId = questions.associateBy { it.id }
        val rows = dao.quizAnswersOfSet(setId)
        val valid = ReaderPracticeRules.acceptedIndices(byId.keys, rows.map { it.questionId }).map { rows[it] }
        if (valid.size == questions.size && dao.quizSet(setId)?.status != "done") dao.updateQuizSetStatus(setId, "done", clock())
        return QuizResultRules.summarize(valid, { byId[it]?.itemKey }, questions.size)
    }

    suspend fun weakLabels(result: QuizSetResult): List<String> =
        dao.itemsByKeys(result.weakItemKeys).associateBy { it.itemKey }.let { found -> result.weakItemKeys.mapNotNull { found[it]?.canonical } }

    /** 讲一下: asks once, stores the text on the answer. Null when nothing could be asked or it failed. */
    suspend fun explain(ai: StructuredAIPort, answerId: String, view: QuizQuestionView, chosen: String): String? {
        val (sentence, correct) = when (view) {
            is QuizQuestionView.Choice -> view.sentence to view.correctText
            is QuizQuestionView.Order -> null to view.correctText
        }
        val text = ai.runText(
            AIFeature.QUIZ_EXPLAIN, QuizExplainPrompt.SYSTEM, QuizExplainPrompt.user(view.prompt, sentence, correct, chosen),
            QuizExplainPrompt.MAX_OUTPUT_TOKENS, AITrigger.Manual, StructuredModelChoice.Learning, 0.2 // temperature as iOS (LearningItemActions)
        ) ?: return null
        if (text.isBlank() || dao.updateAnswerExplanation(answerId, text, null) != 1) return null
        return text
    }

    /** 存成笔记: the hook line (or the whole text) is kept as the answer's note. */
    suspend fun saveNote(answerId: String, text: String) {
        val hook = text.lineSequence().lastOrNull { it.startsWith("记：") } ?: text
        check(dao.updateAnswerExplanation(answerId, text, hook) == 1)
    }

    companion object {
        const val GRAMMAR_KIND = "grammar"

        /** What an answer's `chosenJson` holds: the text chosen, written as a JSON string. */
        fun chosenText(row: QuizAnswerEntity): String =
            row.chosenJson?.let { json -> runCatching { org.json.JSONTokener(json).nextValue() as? String }.getOrNull() }.orEmpty()
    }
}
