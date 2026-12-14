package com.jerreader.android.learning

import com.jerreader.shared.ai.QuizScope
import org.json.JSONArray
import org.json.JSONObject

/** The task payload of 出题: `{"count":10,"prepared":false,"scope":{"source":..,"bookId":..,"kinds":[..],"levels":[..],"states":[..]}}`; no `scope` = today's recommendation. */
object QuizScopeJson {
    fun parse(payload: JSONObject): QuizScope? = payload.optJSONObject("scope")?.let(::parseScope)

    fun parseScope(json: JSONObject): QuizScope = QuizScope(
        source = json.optString("source").takeIf { it in SOURCES } ?: QuizScope.SOURCE_ALL,
        bookId = json.optString("bookId").takeIf { it.isNotEmpty() },
        kinds = strings(json.optJSONArray("kinds")),
        levels = strings(json.optJSONArray("levels")),
        states = strings(json.optJSONArray("states"))
    )

    fun toJson(scope: QuizScope): JSONObject = JSONObject().apply {
        put("source", scope.source)
        scope.bookId?.let { put("bookId", it) }
        put("kinds", JSONArray(scope.kinds))
        put("levels", JSONArray(scope.levels))
        put("states", JSONArray(scope.states))
    }

    fun payload(count: Int, scope: QuizScope?): String = JSONObject().apply {
        put("count", count)
        put("prepared", false)
        if (scope != null && !scope.isRecommendation) put("scope", toJson(scope))
    }.toString()

    private val SOURCES = setOf(QuizScope.SOURCE_ALL, QuizScope.SOURCE_BOOK, QuizScope.SOURCE_RECENT7, QuizScope.SOURCE_FAVORITES)

    private fun strings(array: JSONArray?): List<String> = array?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() } }.orEmpty()
}
