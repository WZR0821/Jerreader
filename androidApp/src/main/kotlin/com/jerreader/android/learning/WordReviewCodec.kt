package com.jerreader.android.learning

import com.jerreader.shared.learning.ReviewAnswer
import com.jerreader.shared.learning.WordReviewState
import org.json.JSONArray
import org.json.JSONObject

object WordReviewCodec {
    fun decode(raw: String?): WordReviewState = runCatching {
        val json = JSONObject(raw ?: "{}")
        fun rows(name: String): List<ReviewAnswer> {
            val answers = json.optJSONArray(name) ?: return emptyList()
            return (0 until answers.length()).map {
                val item = answers.getJSONObject(it)
                fun field(key: String) = if (item.isNull(key)) null else item.getString(key).takeIf(String::isNotBlank)
                ReviewAnswer(item.getLong("at"), item.getBoolean("known"), field("bookId"),
                    field("grade"), field("quizAnswerId"), field("eventId"))
            }.takeLast(1000)
        }
        WordReviewState(json.optInt("step").coerceIn(0, 5), json.optLong("dueAt"),
            json.optBoolean("paused"), rows("answers"),
            if (json.isNull("mark")) null else json.optString("mark").takeIf { it.isNotEmpty() },
            if (json.isNull("lastScheduledAt")) null else json.optLong("lastScheduledAt"), rows("priorAnswers"))
    }.getOrDefault(WordReviewState())

    /** Merge only identifiable events. A legacy branch without IDs cannot be safely added. */
    fun restored(local: String?, incoming: String?, mapBook: (String?) -> String?): Pair<String?, Boolean> {
        if (incoming == null) return local to false
        val source = decode(incoming)
        fun mapped(row: ReviewAnswer) = row.copy(bookId = mapBook(row.bookId))
        val other = source.copy(answers = source.answers.map(::mapped), priorAnswers = source.priorAnswers.map(::mapped))
        if (local == null) return (if (other == source) incoming else encode(other)) to true
        val state = decode(local)
        val ids = state.history.mapNotNullTo(hashSetOf()) { it.eventId ?: it.quizAnswerId }
        fun unseen(row: ReviewAnswer) = (row.eventId ?: row.quizAnswerId)?.let(ids::add) == true
        val prior = other.priorAnswers.filter(::unseen)
        val added = other.answers.filter(::unseen)
        if (added.isEmpty() && prior.isEmpty()) return local to false
        val newer = (added.maxOfOrNull { it.at } ?: Long.MIN_VALUE) > (state.history.maxOfOrNull { it.at } ?: Long.MIN_VALUE)
        val base = if (newer) other else state
        return encode(base.copy(mark = state.mark, paused = state.paused,
            priorAnswers = (state.priorAnswers + prior).sortedBy { it.at }.takeLast(1000),
            answers = (state.answers + added).sortedBy { it.at }.takeLast(1000))) to newer
    }

    private fun encoded(rows: List<ReviewAnswer>) = JSONArray().apply {
        rows.forEach {
            put(JSONObject().put("at", it.at).put("known", it.known).put("bookId", it.bookId)
                .put("grade", it.reviewGrade).put("quizAnswerId", it.quizAnswerId).put("eventId", it.eventId))
        }
    }

    fun encode(state: WordReviewState): String = JSONObject()
        .put("lastScheduledAt", state.lastScheduledAt).put("step", state.step).put("dueAt", state.dueAt).put("paused", state.paused)
        .put("answers", encoded(state.answers)).put("priorAnswers", encoded(state.priorAnswers))
        .apply { state.mark?.let { put("mark", it) } }.toString()
}
