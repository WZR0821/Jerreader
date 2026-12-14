package com.jerreader.shared.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuizScopeTest {
    private val day = 86_400_000L
    private fun facts(kind: String = "word", level: String? = "N3", books: Set<String> = setOf("a"), seen: Long = 100 * day, favorite: Boolean = false, state: String = "new", due: Long? = null) =
        QuizScope.Facts(kind, level, books, seen, favorite, state, due)

    @Test fun nothingPickedIsTodaysRecommendation() {
        assertTrue(QuizScope().isRecommendation)
        assertFalse(QuizScope(kinds = listOf("word")).isRecommendation)
        assertTrue(QuizScope().admits(facts(), 100 * day))
    }

    @Test fun kindsAndLevelsNarrow() {
        val scope = QuizScope(kinds = listOf("grammar"), levels = listOf("N3", "N2"))
        assertFalse(scope.admits(facts(kind = "word"), 0))
        assertTrue(scope.admits(facts(kind = "grammar", level = "N2"), 0))
        assertFalse(scope.admits(facts(kind = "grammar", level = null), 0))
    }

    @Test fun sourcesBookRecentAndFavorites() {
        val now = 100 * day
        assertTrue(QuizScope("book", "a").admits(facts(books = setOf("a")), now))
        assertFalse(QuizScope("book", "a").admits(facts(books = setOf("b")), now))
        assertTrue(QuizScope("recent7").admits(facts(seen = now - 6 * day), now))
        assertFalse(QuizScope("recent7").admits(facts(seen = now - 8 * day), now))
        assertTrue(QuizScope("favorites").admits(facts(favorite = true), now))
        assertFalse(QuizScope("favorites").admits(facts(favorite = false), now))
    }

    @Test fun statesNewLearningDue() {
        val now = 100 * day
        assertTrue(QuizScope(states = listOf("new")).admits(facts(state = "new"), now))
        assertFalse(QuizScope(states = listOf("new")).admits(facts(state = "review", due = now + day), now))
        assertTrue(QuizScope(states = listOf("learning")).admits(facts(state = "relearning", due = now + day), now))
        assertTrue(QuizScope(states = listOf("due")).admits(facts(state = "review", due = now - 1), now))
        assertFalse(QuizScope(states = listOf("due")).admits(facts(state = "review", due = now + 1), now))
        assertEquals(false, QuizScope(states = listOf("due")).admits(facts(state = "new", due = now - 1), now))
    }
}
