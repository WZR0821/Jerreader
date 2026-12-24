package com.jerreader.android.learning

import com.jerreader.shared.ai.QuizTextGate
import com.jerreader.shared.ai.StrictJson
import com.jerreader.shared.ai.JsonValue
import androidx.room.withTransaction
import com.jerreader.android.data.LearningLink
import com.jerreader.android.data.JerreaderDatabase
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
data class QuizSession(val set: QuizSetEntity, val questions: List<QuizQuestionEntity>, val answered: Set<String>, val feedback: QuizAnswerEntity? = null)

/** 讲题 prompt (one question, plain text, short: the reader asked for it, so it costs a little). */
object QuizExplainPrompt {
    const val MAX_OUTPUT_TOKENS = 450
    const val SYSTEM = "你是语言老师。用中文三句内讲清这题为什么选这个、我的选择错在哪；最后一行写一个好记的抓手，以“记：”开头。"
    fun user(prompt: String, sentence: String?, options: List<String>, correct: String, chosen: String): String =
        buildString {
            append("题：").append(prompt)
            if (!sentence.isNullOrBlank()) append("\n").append(sentence)
            append("\n选项：").append(options.joinToString(" / "))
            append("\n正确：").append(correct)
            append("\n我选的：").append(chosen)
        }
}

/** 练习只写答卷，正式评级才改排期。旧题撤销仍可按原事件回放。 */
class QuizRepository(
    private val dao: LearningAIDao,
    private val records: LearningRecordRepository,
    private val actions: LearningItemActions,
    private val scheduler: FsrsScheduler = FsrsScheduler(),
    private val database: JerreaderDatabase? = null,
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** Build the local retry from the saved questions. Never overwrite the original answer sheet. */
    suspend fun retryWrong(setId: String): String? {
        val db = database ?: return null
        return db.withTransaction {
            val set = dao.quizSet(setId) ?: return@withTransaction null
            val wrong = dao.quizAnswersOfSet(setId).distinctBy { it.questionId }
                .filterNot { it.correct }.map { it.questionId }.toSet()
            val id = UUID.randomUUID().toString()
            val now = clock()
            val blocked = db.sessionDao().blockedSources().toSet()
            val copies = mutableListOf<QuizQuestionEntity>()
            for (old in dao.quizQuestionsOfSet(setId)) {
                if (old.status == "removed" || old.id !in wrong) continue
                val payload = StrictJson.parse(old.payloadJson) as? JsonValue.Obj ?: continue
                val source = QuizTextGate.original(payload) ?: continue
                if (QuizTextGate.blockedKey(source) in blocked) continue
                val shuffled = com.jerreader.shared.learning.LearningLoop.retry(payload) ?: continue
                copies += old.copy(id = UUID.randomUUID().toString(), setId = id, position = copies.size,
                    payloadJson = shuffled.toJson(), status = "pending", createdAtEpochMillis = now)
            }
            if (copies.isEmpty()) return@withTransaction null
            val scope = if (set.scopeJson == DemoLearningSeed.DEMO_SCOPE_JSON) set.scopeJson else {
                db.sessionDao().save(LearningLink("quizRetry:$id", setId))
                val fields = (StrictJson.parse(set.scopeJson) as? JsonValue.Obj)?.fields.orEmpty()
                JsonValue.Obj(fields + mapOf("retryOf" to JsonValue.str(setId), "count" to JsonValue.int(copies.size.toLong()))).toJson()
            }
            check(dao.insertQuizSetsIgnoringExisting(listOf(
                QuizSetEntity(id, now, scope, "ready", copies.size, false, null, null, null)
            )).single() >= 0)
            check(dao.insertQuizQuestionsIgnoringExisting(copies).all { it >= 0 })
            id
        }
    }

    suspend fun open(setId: String): QuizSession? =
        if (database != null) database.withTransaction { load(setId) } else load(setId)

    private suspend fun load(setId: String): QuizSession? {
        var set = dao.quizSet(setId) ?: return null
        var questions = dao.quizQuestionsOfSet(setId).filter { it.status != "removed" }
        val rows = dao.quizAnswersOfSet(setId)
        if (set.status == "ready" && set.scopeJson != DemoLearningSeed.DEMO_SCOPE_JSON && rows.isEmpty() &&
            questions.all { it.status == "pending" }) {
            val blocked = database?.sessionDao()?.blockedSources().orEmpty().toSet()
            questions = questions.filter { question ->
                val payload = StrictJson.parse(question.payloadJson) as? JsonValue.Obj
                val source = payload?.let(QuizTextGate::original)
                val keep = payload != null && source != null && QuizTextGate.keepUnstarted(payload,
                    question.itemKey?.startsWith("word|") == true || question.itemKey?.startsWith("grammar|") == true ||
                        question.type == "grammar_choice" || question.type == "kanji_reading") &&
                    QuizTextGate.blockedKey(source) !in blocked
                if (!keep) dao.updateQuizQuestionStatus(question.id, "removed")
                keep
            }
            if (set.questionCount != questions.size) {
                dao.updateQuestionCount(setId, questions.size)
                set = set.copy(questionCount = questions.size)
            }
            if (questions.isEmpty()) {
                val now = clock()
                dao.updateQuizSetStatus(setId, "done", now)
                set = set.copy(status = "done", finishedAtEpochMillis = now)
            }
        }
        val answered = rows.map { it.questionId }.toSet()
        val marker = database?.sessionDao()?.value("feedback:$setId")
        val feedback = rows.firstOrNull { it.id == marker && set.status != "done" && questions.any { q -> q.id == it.questionId } }
        if (set.status == "ready") dao.updateQuizSetStatus(setId, "doing", null)
        return QuizSession(set, questions, answered, feedback)
    }

    suspend fun answer(
        question: QuizQuestionEntity,
        correct: Boolean,
        usedHint: Boolean,
        chosen: String,
        elapsedMs: Int?,
        waitForFeedback: Boolean = false
    ): QuizAnswerEntity {
        val now = clock()
        val grade = QuizResultRules.grade(correct, usedHint)
        val row = QuizAnswerEntity(
            id = UUID.randomUUID().toString().lowercase(), questionId = question.id, setId = question.setId, answeredAtEpochMillis = now,
            correct = correct, usedHint = usedHint, grade = grade, chosenJson = org.json.JSONObject.quote(chosen), elapsedMs = elapsedMs,
            explanationText = null, explanationNote = null
        )
        val db = database ?: return dao.submitQuiz(row)
        return db.withTransaction {
            val saved = dao.submitQuiz(row)
            if (row.id == saved.id && waitForFeedback) db.sessionDao().keepFeedbackOpen(row.setId)
            if (row.id == saved.id && dao.quizSet(row.setId)?.status != "done") {
                db.sessionDao().save(LearningLink("feedback:" + row.setId, saved.id))
            } else if (row.id == saved.id) acknowledge(row.setId)
            saved
        }
    }

    suspend fun acknowledge(setId: String) {
        val db = database ?: return
        db.withTransaction {
            db.sessionDao().remove("feedback:$setId")
            val valid = dao.quizQuestionsOfSet(setId).filter { it.status != "removed" }
            val answered = dao.quizAnswersOfSet(setId).map { it.questionId }.toSet()
            if (valid.all { it.id in answered } && dao.quizSet(setId)?.status == "doing") {
                dao.updateQuizSetStatus(setId, "done", clock())
            }
        }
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
        if (database != null && dao.quizSet(question.setId)?.scopeJson != DemoLearningSeed.DEMO_SCOPE_JSON) {
            val payload = StrictJson.parse(question.payloadJson) as? JsonValue.Obj
            val source = payload?.let(QuizTextGate::original)
            if (payload != null && source != null) {
                val session = database.sessionDao()
                session.save(LearningLink(QuizTextGate.blockedKey(source), "1"))
                session.markReported(question.id, JsonValue.Obj(payload.fields + ("reported" to JsonValue.bool(true))).toJson())
            }
        }
        val removed = dao.quizAnswersOfSet(question.setId).filter { it.questionId == question.id }
        if (removed.isEmpty()) return@reportQuiz
        database?.sessionDao()?.let { session ->
            val key = "feedback:" + question.setId
            val current = session.value(key)
            if (removed.any { it.id == current }) session.remove(key)
        }
        val item = question.itemKey?.let { dao.itemByKey(it) } ?: return@reportQuiz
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
            records.saveReview(key, replay.copy(paused = old.paused, mark = old.mark, priorAnswers = old.priorAnswers))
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
        val user = when (view) {
            is QuizQuestionView.Choice -> QuizExplainPrompt.user(view.prompt, view.sentence, view.options, view.correctText, chosen)
            // As iOS: an order question has no sentence and no options of its own.
            is QuizQuestionView.Order -> QuizExplainPrompt.user(view.prompt, null, emptyList(), view.correctText, chosen)
        }
        val text = ai.runText(
            AIFeature.QUIZ_EXPLAIN, QuizExplainPrompt.SYSTEM, user,
            QuizExplainPrompt.MAX_OUTPUT_TOKENS, AITrigger.Manual, StructuredModelChoice.Learning, 0.2 // temperature as iOS (LearningItemActions)
        ) ?: return null
        if (text.isBlank() || dao.updateAnswerExplanation(answerId, text, null) != 1) return null
        return text
    }

    /** 存成笔记: the hook line (or the whole text) is kept as the answer's note. */
    suspend fun saveNote(answerId: String, text: String) {
        check(dao.updateAnswerExplanation(answerId, text, text) == 1)
    }

    companion object {
        const val GRAMMAR_KIND = "grammar"

        /** What an answer's `chosenJson` holds: the text chosen, written as a JSON string. */
        fun chosenText(row: QuizAnswerEntity): String =
            row.chosenJson?.let { json -> runCatching { org.json.JSONTokener(json).nextValue() as? String }.getOrNull() }.orEmpty()
    }
}
